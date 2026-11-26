package org.loadbalancer;

import org.onlab.packet.Ip4Address;
import org.loadbalancer.ServerDiscoveryAndSelection.Backend;

import java.util.List;

// Servers with equal handshake times take turns in configured order.
final class LeastResponseTimeStrategy implements LoadBalancingStrategy {
    private final RoundRobinStrategy rotation;

    LeastResponseTimeStrategy(List<Ip4Address> order) {
        this.rotation = new RoundRobinStrategy(order);
    }

    // The periodic health check stores the latency on each eligible backend.
    @Override
    public Backend select(List<Backend> eligible) {
        // Compare the durations of the latest successful TCP handshakes.
        return rotation.selectLowest(eligible, backend -> backend.responseTimeNanos);
    }
}
