"""Shared Mininet setup for the ONOS strategy examples."""

import re
import subprocess
import sys
from ipaddress import IPv4Address, IPv4Network
from pathlib import Path
from tempfile import TemporaryDirectory

from mininet.cli import CLI
from mininet.link import TCIntf, TCLink
from mininet.log import setLogLevel
from mininet.net import Mininet
from mininet.node import RemoteController


def _validate_topology(controller, switch, subnet, clients, backends):
    network = IPv4Network(subnet)
    if network.prefixlen > 29:
        raise ValueError(f"{network} needs room for a data subnet and a /30 probe link")
    data_net, probe_net = network.subnets()
    if not backends or len(backends) > probe_net.num_addresses // 4:
        raise ValueError(f"Expected 1 to {probe_net.num_addresses // 4} backends in {network}")

    controller_ip = IPv4Address(controller["ip"])
    if controller_ip in probe_net:
        raise ValueError(f"Controller IP {controller_ip} overlaps the probe subnet {probe_net}")
    port = controller["port"]
    if type(port) is not int or not 1 <= port <= 65535:
        raise ValueError("Controller port must be an integer between 1 and 65535")
    if not re.fullmatch(r"[a-fA-F0-9]{16}", switch["dpid"]):
        raise ValueError("Switch DPID must contain 16 hexadecimal digits")
    if not re.fullmatch(r"OpenFlow1[0-5](,OpenFlow1[0-5])*", switch["protocols"]):
        raise ValueError("Expected an Open vSwitch OpenFlow protocol list")

    names = {"probe"}
    for node in (controller, switch, *clients, *backends):
        name = node["name"]
        if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_.-]*", name) or name in names:
            raise ValueError(f"Invalid, reserved or duplicate node name: {name!r}")
        names.add(name)

    addresses = {controller_ip}
    for host in (*clients, *backends):
        name = host["name"]
        ip = IPv4Address(host["ip"])
        if ip not in data_net or ip in (data_net.network_address, data_net.broadcast_address):
            raise ValueError(f"{name}: {ip} must be a usable host in {data_net} "
                             f"({probe_net} is reserved for probes)")
        if ip in addresses:
            raise ValueError(f"{name}: duplicate IPv4 address {ip}")
        addresses.add(ip)
        bw = host["bw"]
        if type(bw) not in (int, float) or not 0 < bw <= TCIntf.bwParamMax:
            raise ValueError(f"{name}: bandwidth must be in (0, {TCIntf.bwParamMax}] Mbps")
        delay = host.get("delay")
        if delay is not None and not re.fullmatch(r"[0-9]+(?:\.[0-9]+)?(?:us|ms|s)", str(delay)):
            raise ValueError(f"{name}: expected a link delay such as '3ms'")
        if len(f"{name}-eth1") > 15:
            raise ValueError(f"{name}: host interface name exceeds the Linux 15-character limit")

    if len(f"{switch['name']}-eth{len(clients) + len(backends)}") > 15:
        raise ValueError("Switch interface name exceeds the Linux 15-character limit")
    return data_net, probe_net


def run(*, controller, switch, subnet, clients, backends):
    """Attach hosts to one switch and give each backend a direct /30 probe link."""
    data_net, probe_net = _validate_topology(controller, switch, subnet, clients, backends)
    setLogLevel("info")
    net = Mininet(controller=None, link=TCLink, ipBase=str(subnet))
    processes = []
    with TemporaryDirectory(prefix="onos-backends-") as directory:
        try:
            net.addController(controller=RemoteController, **controller)
            datapath = net.addSwitch(**switch)

            def attach(spec):
                host = net.addHost(spec["name"], ip=f"{spec['ip']}/{data_net.prefixlen}")
                net.addLink(host, datapath, bw=spec["bw"], delay=spec.get("delay"))
                return host

            for client in clients:
                attach(client)

            # ONOS opens its probe sockets in the root network namespace.
            probe = net.addHost("probe", inNamespace=False, ip=None)
            servers = []
            for backend, link_net in zip(backends, probe_net.subnets(new_prefix=30)):
                host = attach(backend)
                gateway = str(link_net[2])
                probe_link = net.addLink(
                    probe, host, params1={"ip": f"{link_net[1]}/30"},
                    params2={"ip": f"{gateway}/30"}, delay=backend.get("delay"),
                )
                servers.append((host, backend["ip"], gateway, probe_link.intf1.name))

            net.start()
            for host, ip, gateway, interface in servers:
                subprocess.run(["ip", "route", "add", ip + "/32", "via", gateway,
                                "dev", interface], check=True)
                root = Path(directory, host.name)
                root.mkdir()
                (root / "index.html").write_text(f"{host.name} {ip}\n")
                (root / "1kb.zip").symlink_to(Path(__file__).resolve().parents[1] / "1kb.zip")
                processes.append(host.popen(
                    [sys.executable, "-m", "http.server", "8000", "--bind", ip],
                    cwd=str(root), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                ))
            CLI(net)
        finally:
            for process in processes:
                process.terminate()
            for process in processes:
                process.wait()
            net.stop()
