# Least Bandwidth

## Network topology

![Network topology for Least Bandwidth](topology.svg)

Solid links carry client traffic; dashed links identify the OpenFlow control connection and direct health-check links in the VM root network namespace.

All four data links (h1, load, h2 and h3) are configured at 100 Mbps each, giving an aggregate nominal link capacity of 200 Mbps on both sides of the switch. Equal backend link capacities make the measured port traffic rates directly comparable. The background UDP stream requests 20 Mbps, well below its 100 Mbps link capacity. This is a relative load test, not a saturation test.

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
sudo python3 -m scenarios.least_bandwidth.topology
```

In the ONOS CLI, run `log:tail` and wait until h2 and h3 are reported as `UP` for the current subnet (10.0.3.0/24). Press Ctrl+C to leave the log display.

## Step 3 — Run the experiment

Make sure `iperf` (iperf 2) is installed and previous iperf processes from this experiment have ended. Run the following in Mininet. The 30-second delay allows ONOS port statistics to update; run both checks during the same 120-second UDP flow.

```text
h2 timeout 180s iperf -s -u -p 8001 >/tmp/onos-iperf-h2.log 2>&1 &
h3 timeout 180s iperf -s -u -p 8001 >/tmp/onos-iperf-h3.log 2>&1 &
sh sleep 1
load iperf -c 10.0.3.100 -u -p 8001 -b 20M -t 120 >/tmp/onos-iperf-load.log 2>&1 &
sh sleep 30
sh ovs-ofctl -O OpenFlow13 dump-flows s1 | grep 'tp_dst=8001'
h1 for i in $(seq 6); do curl --noproxy '*' -fsS --max-time 5 http://10.0.3.100:8000/; done
sh echo "End of experiment"
```

The first two lines start UDP receivers; `load` sends background traffic at a requested 20 Mbps. The flow dump identifies the selected UDP backend, and the six HTTP requests test the new-flow selection.

The final `sh echo` marks the end of the experiment and ensures the preceding HTTP test line is submitted when pasting the block. Press Enter if the echo itself is still waiting for input.

## Expected result

The UDP rule should show a destination rewrite to `10.0.3.2` (h2) or `10.0.3.3` (h3). While that background flow is active, new HTTP connections should preferentially select the other server. Ideally, all six responses come from the less-loaded server. Either assignment is valid; record the actual output.

Example HTTP output while h2 receives the background UDP traffic:

```text
h3 10.0.3.3
h3 10.0.3.3
h3 10.0.3.3
h3 10.0.3.3
h3 10.0.3.3
h3 10.0.3.3
End of experiment
```

If the UDP flow is sent to h3 instead, the HTTP requests should preferentially select h2.

When finished, type `exit` in Mininet to stop the topology before starting another scenario.
