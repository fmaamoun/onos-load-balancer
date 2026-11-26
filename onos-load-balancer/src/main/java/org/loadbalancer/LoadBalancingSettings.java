package org.loadbalancer;

import org.onlab.packet.Ip4Address;
import org.loadbalancer.ServerDiscoveryAndSelection.Backend;

// Collections keep a stable address order and associate weights with IPs.
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
// Only the bandwidth policy needs a function that reads live port statistics.
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToLongFunction;

// Validate the server addresses, weights and selection policy together before applying them.
final class LoadBalancingSettings {
    private enum Mode { ROUND_ROBIN, RANDOM, WEIGHTED_ROUND_ROBIN, LEAST_BANDWIDTH, LEAST_RESPONSE_TIME }

    final List<Ip4Address> addresses;
    private final Mode mode;
    private final Map<Ip4Address, Integer> weights;

    // Keep the validated settings read-only while switches use them for new flows.
    private LoadBalancingSettings(Set<Ip4Address> addresses, Mode mode, Map<Ip4Address, Integer> weights) {
        this.addresses = Collections.unmodifiableList(new ArrayList<>(addresses));
        this.mode = mode;
        this.weights = Collections.unmodifiableMap(weights);
    }

    static LoadBalancingSettings parse(Map<String, Object> properties) {
        // Declarative Services supplies the declared default backendIps on activation.
        String ips = setting(properties, AppComponent.BACKEND_IPS, null);
        Set<Ip4Address> addresses = new LinkedHashSet<>();
        if (!ips.isEmpty()) {
            // Preserve the configured order and collapse repeated addresses.
            for (String ip : ips.split(",", -1)) {
                addresses.add(ipv4(ip));
            }
        }

        // Resolve the strategy name before validating its weight entries.
        String name = setting(properties, AppComponent.STRATEGY, "ROUND_ROBIN");
        Mode mode;
        try {
            mode = Mode.valueOf(name);
        } catch (IllegalArgumentException e) {
            // Report the name that prevented the new settings from being applied.
            throw new IllegalArgumentException("Unknown strategy '" + name + "'");
        }
        Map<Ip4Address, Integer> weights = parseWeights(setting(properties, AppComponent.BACKEND_WEIGHTS, ""), addresses);
        return new LoadBalancingSettings(addresses, mode, weights);
    }

    // ONOS component properties arrive in a map; these three settings expect text.
    private static String setting(Map<String, Object> properties, String key, String fallback) {
        Object value = properties.getOrDefault(key, fallback);
        if (!(value instanceof String)) {
            throw new IllegalArgumentException(key + " must be a string");
        }
        return ((String) value).trim();
    }

    // All configured backends must have IPv4 addresses because the NAT rules match IPv4.
    private static Ip4Address ipv4(String token) {
        String address = token.trim();
        if (address.contains(":")) {
            throw new IllegalArgumentException("Expected an IPv4 address, got '" + address + "'");
        }
        // Use the packet library's IPv4 parser to validate the address octets.
        return Ip4Address.valueOf(address);
    }

    private static Map<Ip4Address, Integer> parseWeights(String setting, Set<Ip4Address> addresses) {
        // An empty weight map lets weighted round robin use its default of one.
        Map<Ip4Address, Integer> weights = new HashMap<>();
        if (setting.isEmpty()) {
            return weights;
        }
        // Keep empty fields when splitting so an incomplete entry is rejected.
        for (String entry : setting.split(",", -1)) {
            String[] parts = entry.split(":", -1);
            if (parts.length != 2) {
                throw new IllegalArgumentException("Expected IP:weight, got '" + entry + "'");
            }
            // Each weight must refer to one distinct address in the configured server list.
            Ip4Address ip = ipv4(parts[0]);
            if (!addresses.contains(ip) || weights.containsKey(ip)) {
                throw new IllegalArgumentException("Unknown or repeated backend in backendWeights: " + ip);
            }

            // Parse the weight as an integer before checking its range.
            int weight;
            try {
                weight = Integer.parseInt(parts[1].trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid integer weight for " + ip + ": " + parts[1]);
            }
            // A configured weight must give its backend a positive share of flows.
            if (weight <= 0) {
                throw new IllegalArgumentException("Weight must be positive for " + ip);
            }
            weights.put(ip, weight);
        }
        return weights;
    }

    // Preserve the current selection state when a settings update cannot affect the rotation.
    boolean sameSelection(LoadBalancingSettings other) {
        return mode == other.mode && addresses.equals(other.addresses)
                && (mode != Mode.WEIGHTED_ROUND_ROBIN || weights.equals(other.weights));
    }

    // Create the selected policy with the inputs it needs for future flows.
    LoadBalancingStrategy newStrategy(ToLongFunction<Backend> bandwidth) {
        switch (mode) {
            case ROUND_ROBIN:
                return new RoundRobinStrategy(addresses);
            // Uniform random selection needs only the eligible list supplied for each flow.
            case RANDOM:
                return new RandomStrategy();
            case WEIGHTED_ROUND_ROBIN:
                return new WeightedRoundRobinStrategy(weights);
            // Break ties in configured order when several servers have the same lowest measurement.
            case LEAST_BANDWIDTH:
                return new LeastBandwidthStrategy(addresses, bandwidth);
            case LEAST_RESPONSE_TIME:
                return new LeastResponseTimeStrategy(addresses);
            // Every supported configuration mode must have a corresponding strategy.
            default:
                throw new AssertionError(mode);
        }
    }
}
