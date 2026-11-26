package org.loadbalancer;

import org.onlab.packet.Ip4Address;
import org.loadbalancer.ServerDiscoveryAndSelection.Backend;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

// Weights set the target shares; scores track which server is due another flow.
final class WeightedRoundRobinStrategy implements LoadBalancingStrategy {
    private final Map<Ip4Address, Integer> weights;
    private final Map<Ip4Address, Long> scores = new HashMap<>();

    WeightedRoundRobinStrategy(Map<Ip4Address, Integer> weights) {
        this.weights = weights;
    }

    // Compare only servers that discovery marked healthy on the ingress switch.
    @Override
    public Backend select(List<Backend> eligible) {
        Backend selected = eligible.get(0);
        // Use long totals because several valid integer weights can exceed the integer range.
        long highestScore = Long.MIN_VALUE;
        long totalWeight = 0;

        // Each eligible backend gains its weight. Configured order breaks ties.
        for (Backend backend : eligible) {
            int weight = weights.getOrDefault(backend.ip, 1);
            long score = scores.getOrDefault(backend.ip, 0L) + weight;
            scores.put(backend.ip, score);
            totalWeight += weight;
            // A strict comparison keeps the earlier server when two scores match.
            if (score > highestScore) {
                highestScore = score;
                selected = backend;
            }
        }

        // Charge the winner one assignment so other servers can catch up on subsequent flows.
        scores.put(selected.ip, highestScore - totalWeight);
        return selected;
    }
}
