# Random

## Network topology

![Network topology for Random](topology.svg)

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
sudo python3 -m scenarios.random.topology
```

In the ONOS CLI, run `log:tail` and wait until ONOS reports `10.0.1.2` (b1), `10.0.1.3` (b2) and `10.0.1.4` (b3) as `UP`. Press Ctrl+C to leave the log display.

## Step 3 — Run the experiment

Run the following in Mininet:

```text
c1 for i in $(seq 30); do curl --noproxy '*' -fsS --max-time 5 http://10.0.1.100:8000/; done | sort | uniq -c
```

Press Enter if the last pasted command is still waiting for input.

## Expected result

The counts for `b1`, `b2` and `b3` may vary between runs. They should add up to 30 if every request succeeds.

```text
10 b1 10.0.1.2
12 b2 10.0.1.3
8 b3 10.0.1.4
```

When finished, type `exit` in Mininet to stop the topology before starting another scenario.
