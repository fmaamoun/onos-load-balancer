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
