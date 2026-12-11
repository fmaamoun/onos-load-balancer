# Random

## Network topology

![Network topology for Random](topology.svg)

Solid links carry client traffic; dashed links identify the OpenFlow control connection and direct health-check links in the VM root network namespace.

The three backend data links are each configured at 100 Mbps. The client link is configured at 300 Mbps, matching the aggregate nominal backend link capacity. Random selection is independent of link bandwidth; each eligible backend has the same selection probability.

## Step 1 — Configure ONOS

Make sure ONOS is running, `org.loadbalancer` and `org.onosproject.openflow` are active, and `org.onosproject.fwd` and `org.onosproject.proxyarp` are inactive. Exit any previous Mininet scenario first.

Copy all commands from [config.txt](config.txt) into the ONOS CLI and press Enter if the last line is not executed. Verify the configuration with:

```text
config:list "(service.pid=org.loadbalancer.AppComponent)"
```

## Step 2 — Start the topology

From the repository root in an Ubuntu terminal:

```text
sudo mn -c
sudo python3 -m scenarios.random.topology
```

In the ONOS CLI, run `log:tail` and wait until h2, h3 and h4 are reported as `UP` for the current subnet (10.0.1.0/24). Press Ctrl+C to leave the log display.

## Step 3 — Run the experiment

Run the following in Mininet:

```text
h1 for i in $(seq 30); do curl --noproxy '*' -fsS --max-time 5 http://10.0.1.100:8000/; done | sort | uniq -c
```

Press Enter if the last pasted command is still waiting for input.

## Expected result

The counts for `h2`, `h3` and `h4` may vary between runs. They should add up to 30 if every request succeeds :

```text
10 h2 10.0.1.2
12 h3 10.0.1.3
8 h4 10.0.1.4
```

When finished, type `exit` in Mininet to stop the topology before starting another scenario.
