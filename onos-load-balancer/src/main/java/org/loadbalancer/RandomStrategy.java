package org.loadbalancer;

import org.loadbalancer.ServerDiscoveryAndSelection.Backend;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

// Draw a fresh uniform index for each assignment.
final class RandomStrategy implements LoadBalancingStrategy {
    @Override
    public Backend select(List<Backend> eligible) {
        // Every eligible backend occupies exactly one index in the pool's list.
        return eligible.get(ThreadLocalRandom.current().nextInt(eligible.size()));
    }
}
