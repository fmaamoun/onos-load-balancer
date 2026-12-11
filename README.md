# ONOS Load Balancer

![ONOS 2.7.0](https://img.shields.io/badge/ONOS-2.7.0-006699?style=flat-square)
![Java 11](https://img.shields.io/badge/Java-11-ED8B00?style=flat-square&logo=openjdk&logoColor=white)
![Python 3](https://img.shields.io/badge/Python-3-3776AB?style=flat-square&logo=python&logoColor=white)
![OpenFlow 1.3](https://img.shields.io/badge/OpenFlow-1.3-5470A0?style=flat-square)
![Mininet](https://img.shields.io/badge/Emulation-Mininet-2E8B57?style=flat-square)
![Maven](https://img.shields.io/badge/Build-Maven-C71A36?style=flat-square&logo=apachemaven&logoColor=white)
![Load balancing strategies](https://img.shields.io/badge/Strategies-5-6F42C1?style=flat-square)
![DTU course 34359](https://img.shields.io/badge/DTU-34359%20SDN-990000?style=flat-square)

SDN-based server load balancing application developed for the **34359 Software Defined Networking course at DTU**.

The application uses ONOS and OpenFlow to distribute network flows across multiple backend servers through a single virtual IP address (VIP). It supports five load-balancing strategies, dynamic backend discovery and periodic TCP health checks.

## 1. Prerequisites

- DTU SDN Ubuntu virtual machine
- ONOS 2.7.0
- Java 11 and Maven
- Mininet and Open vSwitch
- Python 3 and curl
- iperf 2 (for the Least Bandwidth scenario)

## 2. Clone the repository

In an Ubuntu terminal:

```bash
cd ~/Desktop
git clone https://github.com/fmaamoun/onos-load-balancer.git
cd onos-load-balancer
```

## 3. Start ONOS

In Terminal 1:

```bash
cd ~/onos
bazel run onos-local -- clean
```

Keep this terminal running throughout the experiments.

## 4. Build and install the application

In Terminal 2:

```bash
cd ~/Desktop/onos-load-balancer
mvn -f onos-load-balancer/pom.xml clean package
```

Install the generated OAR file:

```bash
onos-app localhost install onos-load-balancer/target/onos-load-balancer-1.0-SNAPSHOT.oar
```

Open the ONOS CLI:

```bash
onos localhost
```

Configure the required applications in the ONOS CLI:

```text
app activate org.onosproject.openflow
app deactivate org.onosproject.fwd
app deactivate org.onosproject.proxyarp
app activate org.loadbalancer
```

## 5. Available scenarios

| Strategy | Description |
|---|---|
| [Round Robin](scenarios/round_robin/) | Alternates connections between servers. |
| [Random](scenarios/random/) | Selects a server randomly. |
| [Weighted Round Robin](scenarios/weighted_round_robin/) | Distributes connections according to configured weights. |
| [Least Bandwidth](scenarios/least_bandwidth/) | Selects the backend with the lowest measured switch-port traffic. |
| [Least Response Time](scenarios/least_response_time/) | Selects the backend with the shortest measured TCP connection time. |

Each scenario directory contains:

- `topology.py` — Mininet topology.
- `config.txt` — ONOS CLI configuration commands.
- `topology.svg` — Network topology diagram.
- `README.md` — Experiment instructions and expected results.

Each `topology.py` specifies the controller, switch DPID, IPv4 subnet, clients, backends and link settings. The shared Mininet generator uses the lower half of the subnet for data and allocates one /30 from the upper half to each backend for TCP health checks on port 8000. A backend’s optional delay applies to both its data and probe links.

Apply `config.txt` separately in the ONOS CLI. When editing a scenario, match the ONOS device ID and backend IPs to the switch and servers declared in `topology.py`. Choose an unused VIP in the data subnet.

## 6. Run an experiment

Select a scenario and follow its README to configure ONOS, launch the Mininet topology in Terminal 3 and run the experiment.

To switch scenarios, exit Mininet, apply the new configuration and launch the corresponding topology.

No recompilation, ONOS restart or manual `.cfg` file installation is required.

## 7. Create a custom scenario

The example uses two clients and four HTTP backends. Mininet reads the network definition in `topology.py`. You apply `config.txt` separately in the ONOS CLI. Neither file reads the other. When you change the switch DPID or a backend address, update both definitions.

### 7.1. Define the network topology

From the repository root, run `mkdir -p scenarios/custom`. Save the following as `scenarios/custom/topology.py`.

```python
from scenarios.network import run


def main():
    controller = {"name": "c0", "ip": "127.0.0.1", "port": 6653}
    switch = {"name": "s1", "dpid": "0000000000000006", "protocols": "OpenFlow13"}
    subnet = "10.0.5.0/24"

    clients = [
        {"name": "c1", "ip": "10.0.5.1", "bw": 200},
        {"name": "c2", "ip": "10.0.5.2", "bw": 200},
    ]
    backends = [
        {"name": "b1", "ip": "10.0.5.10", "bw": 100},
        {"name": "b2", "ip": "10.0.5.11", "bw": 100},
        {"name": "b3", "ip": "10.0.5.12", "bw": 100},
        {"name": "b4", "ip": "10.0.5.13", "bw": 100},
    ]
    run(controller=controller, switch=switch, subnet=subnet,
        clients=clients, backends=backends)


if __name__ == "__main__":
    main()
```

`bw` sets the link rate in Mbps. To emulate latency, add a field such as `"delay": "3ms"` to a host. For a backend, the generator applies that delay to both its switch link and its direct probe link.

### 7.2. Configure the ONOS application

Save the following as `scenarios/custom/config.txt`.

```text
config:edit org.loadbalancer.AppComponent
config:property-set deviceId of:0000000000000006
config:property-set vip 10.0.5.100
config:property-set vipMac 02:00:00:00:05:14
config:property-set backendIps 10.0.5.10,10.0.5.11,10.0.5.12,10.0.5.13
config:property-set flowTimeoutSeconds 30
config:property-set strategy WEIGHTED_ROUND_ROBIN
config:property-set backendWeights 10.0.5.10:4,10.0.5.11:3,10.0.5.12:2,10.0.5.13:1
config:update
```

| Property | Meaning |
|---|---|
| `deviceId` | Switch on which ONOS installs the flow rules. Use `of:` followed by the switch’s 16-digit hexadecimal DPID. |
| `vip` | Virtual IPv4 destination that clients contact. Choose an unused host address in the data subnet. |
| `vipMac` | Virtual MAC advertised in ARP replies for the VIP. Choose a unique, locally administered unicast MAC. |
| `backendIps` | Ordered, comma-separated list of backend **data** addresses. ONOS discovers the corresponding MAC addresses and switch ports. |
| `flowTimeoutSeconds` | Idle timeout for installed flow rules, from 1 to 65535 seconds. |
| `strategy` | Policy that selects a healthy backend for a new flow. |
| `backendWeights` | Comma-separated `IP:weight` entries for weighted round robin. Each entry must name a distinct configured backend and give a positive integer. An omitted backend has weight 1. |

### 7.3. Configuration constraints

- **Addressing.** Supply an IPv4 network address with prefix length /29 or shorter. Clients, backends and the VIP use unique host addresses in the lower half. For this example the data subnet is `10.0.5.0/25`, with usable addresses `10.0.5.1` through `10.0.5.126`. Leave the VIP unassigned in Mininet.
- **Probes.** Reserve the upper half (`10.0.5.128/25` here). Each backend consumes one /30, so this /24 can support up to 32 backends, subject to available data addresses. Mininet creates a direct link and a /32 route from the VM root namespace to each backend’s data IP. Run ONOS in that namespace so it can reach TCP port 8000.
- **Names and switch identity.** Give every node a unique name and keep `probe` reserved. Use short names such as `c1`, `b1` and `s1` so generated interface names fit Linux’s 15-character limit. Match `deviceId` to the switch and `backendIps` to its attached servers.
- **Policies and weights.** The accepted names are `ROUND_ROBIN`, `RANDOM`, `WEIGHTED_ROUND_ROBIN`, `LEAST_BANDWIDTH` and `LEAST_RESPONSE_TIME`. Only weighted round robin uses weights for selection. When reusing an ONOS configuration, replace any weight entries that refer to the previous backend pool. This example assigns 4:3:2:1 shares of new connections to four equal-bandwidth links.

### 7.4. Run the custom scenario

Complete sections 3 and 4 and exit any previous Mininet session. In the ONOS CLI, apply all commands from `scenarios/custom/config.txt`, then check the active settings.

```text
config:list "(service.pid=org.loadbalancer.AppComponent)"
```

From the repository root in an Ubuntu terminal, launch the topology.

```bash
sudo mn -c
sudo python3 -m scenarios.custom.topology
```

In the ONOS CLI, run `log:tail` and wait for `10.0.5.10` through `10.0.5.13` to be reported as `UP`. Use Ctrl+C to leave the logs. In Mininet, open ten fresh HTTP connections from `c1`.

```text
c1 for i in $(seq 10); do curl --noproxy '*' -fsS --max-time 5 http://10.0.5.100:8000/; done | sort | uniq -c
```

With a fresh rotation, all four backends healthy and no other VIP traffic, expect one complete weighted cycle.

```text
4 b1 10.0.5.10
3 b2 10.0.5.11
2 b3 10.0.5.12
1 b4 10.0.5.13
```

To test the second client, run `c2 curl --noproxy '*' -fsS --max-time 5 http://10.0.5.100:8000/` in Mininet. Type `exit` to stop the topology.
