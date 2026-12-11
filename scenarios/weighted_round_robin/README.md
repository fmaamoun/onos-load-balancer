# Weighted Round Robin

## Network topology

![Network topology for Weighted Round Robin](topology.svg)

Solid links carry client traffic; dashed links identify the OpenFlow control connection and direct health-check links in the VM root network namespace.

## Scenario rationale

Weighted Round Robin assigns new connections in proportion to statically configured weights. Here, the weights represent assumed differences in server processing capacity (e.g. CPU resources), not network link bandwidth.

| Backend | Illustrative CPU capacity | Backend link | Weight | Expected share |
|---|---:|---:|---:|---:|
| h2 (10.0.2.2) | 6 vCPU | 100 Mbps | 3 | 50% |
| h3 (10.0.2.3) | 4 vCPU | 100 Mbps | 2 | 33.3% |
| h4 (10.0.2.4) | 2 vCPU | 100 Mbps | 1 | 16.7% |

All three backend data links have the same bandwidth (100 Mbps each). The client data link is configured at 300 Mbps, matching their aggregate nominal bandwidth so that the client link does not impose a lower aggregate rate limit. The small sequential HTTP requests in this experiment do not saturate these links. The CPU values are illustrative design assumptions, not actual CPU allocations or measured processing rates in Mininet. ONOS reads the weights from `config.txt`; it does not measure CPU or RAM usage.

This experiment validates the distribution of new TCP connections according to the configured weights. It does not measure the performance benefits of heterogeneous server hardware.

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
sudo python3 -m scenarios.weighted_round_robin.topology
```

In the ONOS CLI, run `log:tail` and wait until h2, h3 and h4 are reported as `UP` for the current subnet (10.0.2.0/24). Press Ctrl+C to leave the log display.

## Step 3 — Run the experiment

Run the following in Mininet:

```text
h1 for i in $(seq 6); do curl --noproxy '*' -fsS --max-time 5 http://10.0.2.100:8000/; done | sort | uniq -c
```

Press Enter if the last pasted command is still waiting for input.

## Expected result

With weights 3:2:1, all three backends healthy, and six new successful TCP connections from a fresh scenario, the expected distribution is:

```text
3 h2 10.0.2.2
2 h3 10.0.2.3
1 h4 10.0.2.4
```

When finished, type `exit` in Mininet to stop the topology before starting another scenario.
