# Weighted Round Robin

## Network topology

![Network topology for Weighted Round Robin](topology.svg)

Solid links carry client traffic. Dashed links identify the OpenFlow control connection and direct health-check links in the VM root network namespace.

## Step 1 — Configure ONOS

Make sure ONOS is running, `org.loadbalancer` and `org.onosproject.openflow` are active, and `org.onosproject.fwd` and `org.onosproject.proxyarp` are inactive. Exit any previous Mininet scenario first.

Copy all commands from [config.txt](config.txt) into the ONOS CLI and press Enter if the last line is not executed. Verify the configuration with:

```text
config:list "(service.pid=org.loadbalancer.AppComponent)"
```

## Step 2 — Start the topology

Mininet builds the network from [topology.py](topology.py). Launch it from the repository root in an Ubuntu terminal.

```text
sudo mn -c
sudo python3 -m scenarios.weighted_round_robin.topology
```

In the ONOS CLI, run `log:tail` and wait until ONOS reports `10.0.2.2` (b1), `10.0.2.3` (b2) and `10.0.2.4` (b3) as `UP`. Press Ctrl+C to leave the log display.

## Step 3 — Run the experiment

Run the following in Mininet:

```text
c1 for i in $(seq 6); do curl --noproxy '*' -fsS --max-time 5 http://10.0.2.100:8000/; done | sort | uniq -c
```

Press Enter if the last pasted command is still waiting for input.

## Expected result

With weights 3:2:1, all three backends healthy, and six new successful TCP connections from a fresh scenario, expect three responses from `b1`, two from `b2` and one from `b3`.

```text
3 b1 10.0.2.2
2 b2 10.0.2.3
1 b3 10.0.2.4
```

When finished, type `exit` in Mininet to stop the topology before starting another scenario.
