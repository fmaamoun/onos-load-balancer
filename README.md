# ONOS Load Balancer

The load balancer distributes new TCP flows addressed to the virtual IP (VIP) `10.0.0.100` across healthy backends on the same switch. The Mininet demo includes one client (`h1`), one OpenFlow 1.3 switch (`s1`), and two backends (`h2` and `h3`).

## 1. Install and activate the load balancer

This example assumes ONOS 2.7.0 and Mininet run on the same Linux machine, with the ONOS `bin` directory on your `PATH`. If an older version of the load balancer already handles the same VIP, deactivate it in ONOS before activating this version.

From the repository root, run the following commands in a Linux terminal to build the application with Java 11 and Maven, activate the OpenFlow provider, and install the application. The `install!` command activates the application immediately. [ONOS app command reference](https://github.com/opennetworkinglab/onos/blob/2.7.0/tools/package/runtime/bin/onos-app)

```bash
mvn -f onos-load-balancer/pom.xml clean package
onos-app 127.0.0.1 activate org.onosproject.openflow
onos-app 127.0.0.1 'install!' onos-load-balancer/target/onos-load-balancer-1.0-SNAPSHOT.oar
onos 127.0.0.1
```

The last command opens the **ONOS CLI**. Run these commands there to select the two demo backends and use the default strategy.

```text
cfg set org.loadbalancer.AppComponent backendIps 10.0.0.2,10.0.0.3
cfg set org.loadbalancer.AppComponent strategy ROUND_ROBIN
cfg get org.loadbalancer.AppComponent
```

## 2. Choose a strategy in ONOS

Run the command for the strategy you want. The change applies to **new flows**. Existing flow rules stay in effect until they expire. [ONOS configuration command reference](https://github.com/opennetworkinglab/onos/blob/2.7.0/cli/src/main/java/org/onosproject/cli/cfg/ComponentConfigCommand.java)

| Strategy | How it selects a backend | ONOS CLI command |
|---|---|---|
| Round robin (default) | Selects each eligible backend in turn. | `cfg set org.loadbalancer.AppComponent strategy ROUND_ROBIN` |
| Random | Gives each eligible backend an equal chance of selection. | `cfg set org.loadbalancer.AppComponent strategy RANDOM` |
| Weighted round robin | Spreads selections across backends in proportion to their weights using smooth weighted round robin. | `cfg set org.loadbalancer.AppComponent strategy WEIGHTED_ROUND_ROBIN` |
| Least bandwidth | Selects the backend whose switch port has the lowest measured traffic rate. | `cfg set org.loadbalancer.AppComponent strategy LEAST_BANDWIDTH` |
| Least response time | Selects the backend with the shortest connection time in its latest TCP health check on port 8000. | `cfg set org.loadbalancer.AppComponent strategy LEAST_RESPONSE_TIME` |

**Two-backend example.** To send two new flows to `h2` for every one sent to `h3` over time, set the weights and enable weighted round robin.

```text
cfg set org.loadbalancer.AppComponent backendWeights 10.0.0.2:2,10.0.0.3:1
cfg set org.loadbalancer.AppComponent strategy WEIGHTED_ROUND_ROBIN
```

**Three-backend example.** If you add `10.0.0.4` to the same switch, the following configuration assigns 50% of new flows to `10.0.0.2` and 25% each to `10.0.0.3` and `10.0.0.4` while all three backends are healthy.

```text
cfg set org.loadbalancer.AppComponent backendIps 10.0.0.2,10.0.0.3,10.0.0.4
cfg set org.loadbalancer.AppComponent backendWeights 10.0.0.2:2,10.0.0.3:1,10.0.0.4:1
cfg set org.loadbalancer.AppComponent strategy WEIGHTED_ROUND_ROBIN
```

By default, `backendIps` contains the three IPv4 addresses above, and each backend has a weight of 1. Each weight must be a positive integer associated with a configured IP address. Before removing a backend from `backendIps`, remove its entry from `backendWeights` if it has one. If an update contains an invalid value, the load balancer keeps its last valid configuration.

## 3. Run the demo and check the flow distribution

In a second Linux terminal, run `sudo python3 lb-topo.py` from the repository root. The script connects `s1` to ONOS at `127.0.0.1:6653` and opens the **Mininet CLI**. Start an HTTP server on each backend so both serve the repository's `1kb.zip` file.

```text
h2 python3 -u -m http.server 8000 >/tmp/lb-h2.log 2>&1 &
h3 python3 -u -m http.server 8000 >/tmp/lb-h3.log 2>&1 &
```

Every two seconds, ONOS checks backend health by opening a TCP connection from the controller. If the ONOS machine has no route to the Mininet hosts, run the following commands once in the **Mininet CLI**. They add a management link from the machine's network namespace to each backend. Client traffic from `h1` to the VIP still goes through `s1`.

```text
py net.addHost('mgmt', inNamespace=False)
py net.addLink(mgmt, h2, params1={'ip':'192.0.2.1/30'}, params2={'ip':'192.0.2.2/30'})
py net.addLink(mgmt, h3, params1={'ip':'192.0.2.5/30'}, params2={'ip':'192.0.2.6/30'})
mgmt ip route add 10.0.0.2/32 via 192.0.2.2
mgmt ip route add 10.0.0.3/32 via 192.0.2.6
```

Wait for `Backend 10.0.0.2 is UP` and `Backend 10.0.0.3 is UP` in the ONOS logs. Then run the following commands in the **Mininet CLI** to open twelve separate connections to the VIP and count the downloads on each backend. With fresh logs and the two-backend weighted configuration above, expect **8** downloads on `h2` and **4** on `h3`.

```text
h1 sh -c 'for i in $(seq 1 12); do curl -fsS -o /dev/null http://10.0.0.100:8000/1kb.zip || break; done'
h2 grep -c 'GET /1kb.zip' /tmp/lb-h2.log
h3 grep -c 'GET /1kb.zip' /tmp/lb-h3.log
```

You can also use `paralell_req.py` as a test client. With the Python package `grequests` installed, run `h1 python3 paralell_req.py` in Mininet. The script sends one request to the VIP by default. Add entries to its URL list to send concurrent requests.
