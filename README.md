# ONOS Load Balancer

ONOS routes each new connection to a virtual IP (VIP) to a backend that passes a TCP health check on port `8000`. Each [scenario](scenarios/) has its own Mininet topology (`topology.py`) and Karaf configuration (`org.loadbalancer.AppComponent.cfg`).

| Scenario | VIP | Expected behavior |
|---|---|---|
| [round_robin](scenarios/round_robin/) | `10.0.0.100` | Connections alternate between two backends. |
| [random](scenarios/random/) | `10.0.1.100` | ONOS picks one of three backends at random for each connection. |
| [weighted_round_robin](scenarios/weighted_round_robin/) | `10.0.2.100` | In each six-connection cycle, `h2` receives three connections, `h3` two, and `h4` one. |
| [least_bandwidth](scenarios/least_bandwidth/) | `10.0.3.100` | ONOS selects the backend with the least traffic on its switch port. Use the second client, `load`, to generate traffic. |
| [least_response_time](scenarios/least_response_time/) | `10.0.4.100` | ONOS selects the backend with the fastest TCP handshake. The link delays are 3, 15, and 50 ms. |

## Install the app

Use Java 11, Maven, and ONOS 2.7.0 on the same Linux machine as Mininet and Open vSwitch. Start ONOS, then run these commands from the repository root. Set `ONOS_HOME` to your installation path.

```bash
export ONOS_HOME=/opt/onos
export KARAF_ETC="$ONOS_HOME/apache-karaf-4.2.9/etc"
mvn -f onos-load-balancer/pom.xml clean package
"$ONOS_HOME/bin/onos-app" 127.0.0.1 install onos-load-balancer/target/onos-load-balancer-1.0-SNAPSHOT.oar
"$ONOS_HOME/bin/onos-app" 127.0.0.1 activate org.onosproject.openflow
```

## Run a scenario

```bash
SCENARIO=weighted_round_robin
cp "scenarios/$SCENARIO/org.loadbalancer.AppComponent.cfg" "$KARAF_ETC/"
"$ONOS_HOME/bin/onos-app" 127.0.0.1 activate org.loadbalancer
sudo python3 -m "scenarios.$SCENARIO.topology"
```

Give ONOS a few seconds to discover the backends, then send six requests from the Mininet client to the scenario’s VIP. Each response identifies the backend that served it.

```text
mininet> h1 for i in 1 2 3 4 5 6; do curl -fsS --max-time 3 http://10.0.2.100:8000/; done
```

To switch scenarios, leave Mininet with `exit`, change `SCENARIO`, and repeat the launch commands. Karaf reloads the `.cfg` file automatically. Use the matching VIP from the table when testing.
