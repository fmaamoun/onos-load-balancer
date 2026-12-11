# Least Bandwidth

## Network topology

![Network topology for Least Bandwidth](topology.svg)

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
sudo python3 -m scenarios.least_bandwidth.topology
```

In the ONOS CLI, run `log:tail` and wait until ONOS reports `10.0.3.2` (b1) and `10.0.3.3` (b2) as `UP`. Press Ctrl+C to leave the log display.

## Step 3 — Run the experiment

Make sure `iperf` (iperf 2) is installed and previous iperf processes from this experiment have ended. Run the following in Mininet. The 30-second delay allows ONOS port statistics to update; run both checks during the same 120-second UDP flow.

```text
b1 timeout 180s iperf -s -u -p 8001 >/tmp/onos-iperf-b1.log 2>&1 &
b2 timeout 180s iperf -s -u -p 8001 >/tmp/onos-iperf-b2.log 2>&1 &
sh sleep 1
c2 iperf -c 10.0.3.100 -u -p 8001 -b 20M -t 120 >/tmp/onos-iperf-c2.log 2>&1 &
sh sleep 30
sh ovs-ofctl -O OpenFlow13 dump-flows s1 | grep 'tp_dst=8001'
c1 for i in $(seq 6); do curl --noproxy '*' -fsS --max-time 5 http://10.0.3.100:8000/; done
sh echo "End of experiment"
```

The first two lines start UDP receivers. Client `c2` sends background traffic at a requested 20 Mbps. The flow dump identifies the selected UDP backend, and the six HTTP requests test the new-flow selection.

The final `sh echo` marks the end of the experiment and ensures the preceding HTTP test line is submitted when pasting the block. Press Enter if the echo itself is still waiting for input.

## Expected result

If the dump shows multiple UDP rules, run the dump again and look for the rule whose packet count is increasing. Its actions should show a destination rewrite to `10.0.3.2` (b1) or `10.0.3.3` (b2). While that background flow is active, new HTTP connections should preferentially select the other server. Ideally, all six responses come from the less-loaded server. Either assignment is valid; record the actual output.

In this example, b1 receives the background UDP traffic.

```text
b2 10.0.3.3
b2 10.0.3.3
b2 10.0.3.3
b2 10.0.3.3
b2 10.0.3.3
b2 10.0.3.3
End of experiment
```

If the UDP flow is sent to b2 instead, the HTTP requests should preferentially select b1.

When finished, type `exit` in Mininet to stop the topology before starting another scenario.
