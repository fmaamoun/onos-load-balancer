# Least Response Time

## Network topology

![Network topology for Least Response Time](topology.svg)

Solid links carry client traffic; dashed links identify the OpenFlow control connection and direct health-check links in the VM root network namespace.

The three backend data links are each configured at 100 Mbps, and the client link at 300 Mbps to match their aggregate nominal capacity. The configured one-way delays (3, 15 and 50 ms for h2, h3 and h4) are applied to both data and direct probe links. Equal backend data link capacities isolate the configured delay difference; the policy compares TCP connection establishment times rather than full HTTP response times.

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
sudo python3 -m scenarios.least_response_time.topology
```

In the ONOS CLI, run `log:tail` and wait until h2, h3 and h4 are reported as `UP` for the current subnet (10.0.4.0/24). Press Ctrl+C to leave the log display.

## Step 3 — Run the experiment

Run the following in Mininet:

```text
h1 for i in $(seq 6); do curl --noproxy '*' -fsS --max-time 5 http://10.0.4.100:8000/; done
```

Press Enter if the last pasted command is still waiting for input.

## Expected result

All six responses should ideally come from `h2` (`10.0.4.2`), the backend with the smallest configured link delay :

```text
h2 10.0.4.2
h2 10.0.4.2
h2 10.0.4.2
h2 10.0.4.2
h2 10.0.4.2
h2 10.0.4.2
```

When finished, type `exit` in Mininet to stop the topology before starting another scenario.
