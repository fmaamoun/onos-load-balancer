"""Shared Mininet setup for the ONOS strategy examples."""

import subprocess
import sys
from ipaddress import IPv4Network
from pathlib import Path
from tempfile import TemporaryDirectory

from mininet.cli import CLI
from mininet.link import TCLink
from mininet.log import setLogLevel
from mininet.net import Mininet
from mininet.node import RemoteController


def run(topology_file, backend_links, *, second_client=False, client_bw=200, load_bw=200):
    config_file = Path(topology_file).with_name("config.txt")
    settings = {}
    for line in config_file.read_text().splitlines():
        command = line.split(maxsplit=2)
        if len(command) == 3 and command[0] == "config:property-set":
            settings[command[1]] = command[2]

    try:
        addresses = [ip.strip() for ip in settings["backendIps"].split(",")]
        device_id = settings["deviceId"]
    except KeyError as error:
        raise ValueError(f"{config_file}: missing property {error.args[0]}") from error

    if len(addresses) != len(backend_links):
        raise ValueError(f"{config_file}: each backend needs a link in topology.py")
    subnet = IPv4Network(settings["vip"] + "/24", strict=False)
    dpid = device_id.split(":")[1]

    setLogLevel("info")
    net = Mininet(controller=None, link=TCLink, ipBase=str(subnet))
    processes = []
    with TemporaryDirectory(prefix="onos-backends-") as directory:
        try:
            net.addController("c0", controller=RemoteController, ip="127.0.0.1", port=6653)
            switch = net.addSwitch("s1", dpid=dpid, protocols="OpenFlow13")
            client = net.addHost("h1", ip=f"{subnet[1]}/25")
            net.addLink(client, switch, bw=client_bw)
            if second_client:
                load_client = net.addHost("load", ip=f"{subnet[90]}/25")
                net.addLink(load_client, switch, bw=load_bw)

            # ONOS opens its health-check sockets in the machine's network namespace.
            probe = net.addHost("probe", inNamespace=False, ip=None)
            servers = []
            for index, (ip, link) in enumerate(zip(addresses, backend_links)):
                host = net.addHost(f"h{index + 2}", ip=f"{ip}/25")
                net.addLink(host, switch, **link)

                # One /30 for each probe link, from the upper half of the same /24.
                base = 128 + 4 * index
                gateway = str(subnet[base + 2])
                probe_link = net.addLink(
                    probe, host, params1={"ip": f"{subnet[base + 1]}/30"},
                    params2={"ip": f"{gateway}/30"}, delay=link.get("delay"),
                )
                servers.append((host, ip, gateway, probe_link.intf1.name))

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
