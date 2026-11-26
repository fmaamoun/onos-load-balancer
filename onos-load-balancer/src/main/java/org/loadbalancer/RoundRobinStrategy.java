package org.loadbalancer;

import org.onlab.packet.Ip4Address;
import org.loadbalancer.ServerDiscoveryAndSelection.Backend;

// Store configured positions separately from the list of currently eligible servers.
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToLongFunction;

// The cursor points just past the server chosen on the previous turn.
final class RoundRobinStrategy implements LoadBalancingStrategy {
    private final Map<Ip4Address, Integer> positions = new HashMap<>();
    private int nextPosition;

    // Index the addresses once when the strategy is created.
    RoundRobinStrategy(List<Ip4Address> order) {
        for (int i = 0; i < order.size(); i++) {
            positions.put(order.get(i), i);
        }
    }

    @Override
    public Backend select(List<Backend> eligible) {
        // Track the cursor in configured order so health changes do not renumber the rotation.
        Backend selected = eligible.get(0);
        for (Backend backend : eligible) {
            if (positions.get(backend.ip) >= nextPosition) {
                // The first eligible backend at or beyond the cursor gets this turn.
                selected = backend;
                break;
            }
        }
        // If the scan wrapped, advance from the selected backend's actual position.
        nextPosition = positions.get(selected.ip) + 1;
        return selected;
    }

    // Rotate among the lowest measured values, falling back to the full list if none are known.
    Backend selectLowest(List<Backend> eligible, ToLongFunction<Backend> measure) {
        long minimum = Long.MAX_VALUE;
        List<Backend> best = new ArrayList<>();
        for (Backend backend : eligible) {
            long value = measure.applyAsLong(backend);
            // Zero is a valid measurement. A negative value means that no sample is available.
            if (value < 0 || value > minimum) {
                continue;
            }
            // A lower reading replaces all previous candidates. Equal readings share the next turn.
            if (value < minimum) {
                best.clear();
                minimum = value;
            }
            best.add(backend);
        }
        return select(best.isEmpty() ? eligible : best);
    }
}
