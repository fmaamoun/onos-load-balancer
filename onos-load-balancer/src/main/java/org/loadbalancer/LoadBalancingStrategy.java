package org.loadbalancer;

import org.loadbalancer.ServerDiscoveryAndSelection.Backend;

import java.util.List;

// Each policy chooses one backend for a new flow on the ingress switch.
interface LoadBalancingStrategy {
    // The pool supplies a nonempty list in configured order and serializes access to strategy state.
    Backend select(List<Backend> eligible);
}
