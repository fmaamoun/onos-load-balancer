package org.loadbalancer;

import org.onlab.packet.Ip4Address;
import org.loadbalancer.ServerDiscoveryAndSelection.Backend;

import java.util.List;
import java.util.function.ToLongFunction;

// The configured order breaks ties between equally busy server ports.
final class LeastBandwidthStrategy implements LoadBalancingStrategy {
    private final RoundRobinStrategy rotation;
    private final ToLongFunction<Backend> bandwidth;

    // Read bandwidth at selection time so a later flow can use a newer port sample.
    LeastBandwidthStrategy(List<Ip4Address> order, ToLongFunction<Backend> bandwidth) {
        this.rotation = new RoundRobinStrategy(order);
        this.bandwidth = bandwidth;
    }

    @Override
    public Backend select(List<Backend> eligible) {
        // Prefer the backend whose switch port currently carries the least traffic.
        return rotation.selectLowest(eligible, bandwidth);
    }
}
