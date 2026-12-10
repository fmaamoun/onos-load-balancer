package org.loadbalancer;

// Build IPv4 ARP requests using the virtual service's IP and MAC.
import org.onlab.packet.ARP;
import org.onlab.packet.Ethernet;
import org.onlab.packet.Ip4Address;
import org.onlab.packet.IpAddress;
import org.onlab.packet.MacAddress;
// A connect point identifies the switch and port that lead to a learned host.
import org.onosproject.net.ConnectPoint;
import org.onosproject.net.DeviceId;
import org.onosproject.net.Host;
import org.onosproject.net.HostId;
import org.onosproject.net.edge.EdgePortService;
// Host events keep the learned addresses and attachment points current.
import org.onosproject.net.flow.DefaultTrafficTreatment;
import org.onosproject.net.host.HostEvent;
import org.onosproject.net.host.HostListener;
import org.onosproject.net.host.HostService;
// Packet output serves discovery, while port statistics serve the bandwidth policy.
import org.onosproject.net.packet.DefaultOutboundPacket;
import org.onosproject.net.packet.PacketService;
import org.onosproject.net.statistic.Load;
import org.onosproject.net.statistic.PortStatisticsService;
import org.slf4j.Logger;

// Open a bounded TCP connection to measure backend availability and handshake time.
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
// Index discovered backends by IP and retain a task handle for each configured address.
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
// Periodic tasks retry discovery and probe known servers independently.
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.ToLongFunction;

import static org.slf4j.LoggerFactory.getLogger;

// Discover servers, monitor their health and select an eligible server for each new flow.
final class ServerDiscoveryAndSelection {
    private static final int HEALTH_PORT = 8000;
    private static final int CONNECT_TIMEOUT_MS = 400;
    private static final int CHECK_PERIOD_SECONDS = 2;

    // Replacing a backend on a move also invalidates probes started at its old location.
    static final class Backend {
        final Ip4Address ip;
        final MacAddress mac;
        final ConnectPoint location;
        // Keep the ONOS host identity so a removal can be matched to the correct backend.
        final HostId owner;
        volatile boolean healthy;
        long responseTimeNanos = -1;

        // Capture this attachment point for both rule installation and port statistics.
        Backend(Ip4Address ip, Host host, ConnectPoint location) {
            this.ip = ip;
            this.owner = host.id();
            this.mac = host.mac();
            this.location = location;
        }
    }

    // Discovery needs the host inventory and the edge ports on which an ARP request can reach hosts.
    private final Logger log = getLogger(getClass());
    private final HostService hosts;
    private final PacketService packets;
    private final EdgePortService edges;
    // The two metric-based policies use port load and TCP handshake duration.
    private final PortStatisticsService portStatistics;
    private final ToLongFunction<Ip4Address> healthProbe;

    // The pool lock protects membership and selection. Network I/O runs outside that lock.
    private final HostListener listener = this::hostChanged;
    private final Map<Ip4Address, Backend> discovered = new HashMap<>();
    private LoadBalancingSettings config;
    private LoadBalancingStrategy strategy;

    // Each configured address has a periodic task, even while it is awaiting ARP discovery.
    private final Map<Ip4Address, ScheduledFuture<?>> checks = new HashMap<>();
    private final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);
    private boolean stopped;

    // Supply ONOS services and the probe used by the scheduled checks.
    ServerDiscoveryAndSelection(HostService hosts, PacketService packets, EdgePortService edges,
                PortStatisticsService portStatistics, ToLongFunction<Ip4Address> healthProbe) {
        this.hosts = hosts;
        this.packets = packets;
        this.edges = edges;
        // Discard cancelled tasks from the executor queue when addresses are removed.
        this.portStatistics = portStatistics;
        this.healthProbe = healthProbe;
        executor.setRemoveOnCancelPolicy(true);
    }

    synchronized void start(LoadBalancingSettings settings) {
        // Subscribe before taking the initial inventory so a new host cannot slip between the two.
        hosts.addListener(listener);
        configure(settings);
    }

    // Ignore configuration callbacks after shutdown has started.
    synchronized void configure(LoadBalancingSettings settings) {
        if (stopped) {
            return;
        }
        // A policy-only update takes effect at the next selection and keeps every existing probe.
        boolean membershipChanged = config == null || !config.addresses.equals(settings.addresses);
        if (config == null || !config.sameSelection(settings)) {
            strategy = settings.newStrategy(this::bandwidth);
        }
        // Publish the accepted settings even when the existing discovery jobs can be reused.
        config = settings;
        if (!membershipChanged) {
            return;
        }
        List<Ip4Address> addresses = config.addresses;
        // Keep the scheduled checks for addresses still in the list.
        checks.entrySet().removeIf(entry -> {
            if (addresses.contains(entry.getKey())) {
                return false;
            }
            // Let an in-flight check finish; its result must still match the discovered backend.
            entry.getValue().cancel(false);
            return true;
        });

        // Four 400 ms connection timeouts fit within one two-second probe interval per worker.
        executor.setCorePoolSize(Math.max(1, (addresses.size() + 3) / 4));
        for (Ip4Address ip : addresses) {
            checks.computeIfAbsent(ip, key -> executor.scheduleAtFixedRate(
                    () -> check(key), 0, CHECK_PERIOD_SECONDS, TimeUnit.SECONDS));
        }
        // Seed discovery from the ONOS inventory, including hosts learned before activation.
        discovered.keySet().retainAll(addresses);
        for (Host host : hosts.getHosts()) {
            learnHost(host);
        }
    }

    // An event already in transit can arrive after the component starts shutting down.
    private synchronized void hostChanged(HostEvent event) {
        if (stopped) {
            return;
        }
        Host host = event.subject();
        // A removal for an old MAC must not evict a replacement host now serving the same IP.
        switch (event.type()) {
            case HOST_REMOVED:
            case HOST_SUSPENDED:
                discovered.values().removeIf(b -> b.owner.equals(host.id()));
                break;
            // Handle address additions, moves and updates using the current host record.
            case HOST_ADDED:
            case HOST_UPDATED:
            case HOST_MOVED:
            case HOST_UNSUSPENDED:
                // Drop withdrawn IP addresses before learning the host's current ones.
                discovered.values().removeIf(b -> b.owner.equals(host.id()) && !host.ipAddresses().contains(b.ip));
                learnHost(host);
                break;
            default:
                break;
        }
    }

    // Suspended hosts and hosts without attachment points cannot receive a flow.
    private void learnHost(Host host) {
        if (host.suspended() || host.location() == null || !config.deviceId.equals(host.location().deviceId())) {
            discovered.values().removeIf(b -> b.owner.equals(host.id()));
            return;
        }
        // One host can advertise several addresses on the same switch port.
        ConnectPoint location = new ConnectPoint(host.location().deviceId(), host.location().port());
        for (IpAddress address : host.ipAddresses()) {
            if (!address.isIp4() || !checks.containsKey(address.getIp4Address())) {
                continue;
            }
            // Use the configured IPv4 address to find any previous discovery record.
            Ip4Address ip = address.getIp4Address();
            Backend backend = discovered.get(ip);
            // A changed host identity or attachment point needs a fresh successful probe.
            if (backend == null || !backend.owner.equals(host.id()) || !backend.location.equals(location)) {
                discovered.put(ip, new Backend(ip, host, location));
            }
        }
    }

    // Capture the backend to probe while holding the membership lock.
    private void check(Ip4Address ip) {
        try {
            Backend backend;
            LoadBalancingSettings settings;
            synchronized (this) {
                // The address may have been removed after this task was scheduled.
                if (!checks.containsKey(ip)) {
                    return;
                }
                // Keep this particular backend object to detect a move or replacement during the probe.
                settings = config;
                backend = discovered.get(ip);
            }
            // Keep looking for missing hosts as switches and edge ports become available.
            if (backend == null) {
                requestArp(ip, settings);
                return;
            }
            // Run the potentially blocking TCP connect outside the membership lock.
            long responseTime = healthProbe.applyAsLong(ip);
            boolean up = responseTime >= 0;
            synchronized (this) {
                // A late result must never revive a removed or replaced backend.
                if (discovered.get(ip) != backend) {
                    return;
                }
                // Refresh latency on each probe and log availability only when the state changes.
                backend.responseTimeNanos = responseTime;
                if (backend.healthy != up) {
                    backend.healthy = up;
                    log.info("Backend {} is {}", ip, up ? "UP" : "DOWN");
                }
            }
        } catch (RuntimeException e) {
            // A transient ONOS service failure must not cancel all future checks for this IP.
            log.debug("Could not check backend {}", ip, e);
        }
    }

    // Connect to the configured backend IP on the health-check port.
    static long tcpResponseNanos(Ip4Address ip) {
        InetSocketAddress endpoint = new InetSocketAddress(ip.toInetAddress(), HEALTH_PORT);
        try (Socket socket = new Socket()) {
            // Measure the handshake on the same connection used to establish backend health.
            long start = System.nanoTime();
            socket.connect(endpoint, CONNECT_TIMEOUT_MS);
            return System.nanoTime() - start;
        } catch (IOException | SecurityException e) {
            // A failed connection yields a negative measurement and takes the backend out of rotation.
            return -1;
        }
    }

    private long bandwidth(Backend backend) {
        // ONOS returns its latest port rate in bytes/s, or no load until enough samples exist.
        try {
            Load load = portStatistics.load(backend.location);
            return load != null && load.isValid() ? load.rate() : -1;
        } catch (RuntimeException e) {
            // An unavailable port statistic leaves bandwidth unknown while TCP health is still checked separately.
            log.debug("Port statistics unavailable for {}", backend.location, e);
            return -1;
        }
    }

    // Use the virtual IP as the sender so an unknown server can reply to discovery.
    private void requestArp(Ip4Address ip, LoadBalancingSettings settings) {
        byte[] request = ARP.buildArpRequest(settings.vipMac.toBytes(), settings.vip.toOctets(),
                ip.toOctets(), Ethernet.VLAN_UNTAGGED).serialize();
        for (ConnectPoint edge : edges.getEdgePoints(settings.deviceId)) {
            // Send each copy through its own edge port on the matching device.
            packets.emit(new DefaultOutboundPacket(edge.deviceId(),
                    DefaultTrafficTreatment.builder().setOutput(edge.port()).build(), ByteBuffer.wrap(request)));
        }
    }

    synchronized Backend next(DeviceId device) {
        // All policies see the same healthy, switch-local candidates in configured order.
        List<Backend> eligible = new ArrayList<>();
        for (Ip4Address ip : config.addresses) {
            Backend backend = discovered.get(ip);
            // Exclude unknown, down and remote servers before the selection strategy runs.
            if (backend != null && backend.healthy && backend.location.deviceId().equals(device)) {
                eligible.add(backend);
            }
        }
        // An empty candidate list tells the packet processor to skip NAT installation.
        return eligible.isEmpty() ? null : strategy.select(eligible);
    }

    // Clear membership under the lock so outstanding probes cannot restore a removed server.
    void shutdown() {
        synchronized (this) {
            stopped = true;
            discovered.clear();
            checks.clear();
        }
        // Detach the host listener and interrupt the periodic tasks.
        hosts.removeListener(listener);
        executor.shutdownNow();
        try {
            // Socket.connect is bounded even if it is already in progress during deactivation.
            executor.awaitTermination(CHECK_PERIOD_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
