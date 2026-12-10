package org.loadbalancer;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.onlab.packet.ARP;
import org.onlab.packet.Ethernet;
import org.onlab.packet.IPv4;
import org.onlab.packet.Ip4Address;
import org.onlab.packet.IpAddress;
import org.onlab.packet.MacAddress;
import org.onlab.packet.TCP;
import org.onlab.packet.TpPort;
import org.onlab.packet.VlanId;
import org.onosproject.cfg.ComponentConfigAdapter;
import org.onosproject.core.ApplicationId;
import org.onosproject.core.CoreServiceAdapter;
import org.onosproject.core.DefaultApplicationId;
import org.onosproject.net.ConnectPoint;
import org.onosproject.net.DefaultHost;
import org.onosproject.net.DeviceId;
import org.onosproject.net.Host;
import org.onosproject.net.HostId;
import org.onosproject.net.HostLocation;
import org.onosproject.net.PortNumber;
import org.onosproject.net.edge.EdgePortServiceAdapter;
import org.onosproject.net.flow.DefaultTrafficSelector;
import org.onosproject.net.flow.DefaultTrafficTreatment;
import org.onosproject.net.flow.FlowRule;
import org.onosproject.net.flow.FlowRuleOperations;
import org.onosproject.net.flow.FlowRuleServiceAdapter;
import org.onosproject.net.flow.TrafficSelector;
import org.onosproject.net.flow.TrafficTreatment;
import org.onosproject.net.host.HostServiceAdapter;
import org.onosproject.net.host.HostEvent;
import org.onosproject.net.host.HostListener;
import org.onosproject.net.packet.DefaultInboundPacket;
import org.onosproject.net.packet.DefaultPacketContext;
import org.onosproject.net.packet.OutboundPacket;
import org.onosproject.net.packet.PacketContext;
import org.onosproject.net.packet.PacketPriority;
import org.onosproject.net.packet.PacketProcessor;
import org.onosproject.net.packet.PacketServiceAdapter;
import org.onosproject.net.provider.ProviderId;
import org.onosproject.net.statistic.DefaultLoad;
import org.onosproject.net.statistic.Load;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class AppComponentTest {
    private static final Ip4Address VIP = Ip4Address.valueOf("10.0.0.100");
    private static final MacAddress VIP_MAC = MacAddress.valueOf("00:00:00:00:00:14");
    private static final Ip4Address CLIENT = Ip4Address.valueOf("192.0.2.41");
    private static final MacAddress CLIENT_MAC = MacAddress.valueOf("02:00:00:00:00:41");
    private static final Ip4Address PEER = Ip4Address.valueOf("192.0.2.52");
    private static final MacAddress PEER_MAC = MacAddress.valueOf("02:00:00:00:00:52");
    private static final ConnectPoint IN = ConnectPoint.deviceConnectPoint("of:0000000000000008/9");
    private static final ConnectPoint OTHER_EDGE = ConnectPoint.deviceConnectPoint("of:0000000000000009/6");
    private static final String BACKENDS = "10.0.0.2,10.0.0.3,10.0.0.4";

    private final Map<Ip4Address, Long> responseTimes = new ConcurrentHashMap<>();
    private final Map<ConnectPoint, Load> portLoads = new HashMap<>();
    private final AppComponent app = new AppComponent(ip -> responseTimes.getOrDefault(ip, -1L));
    private final List<Host> hosts = new CopyOnWriteArrayList<>();
    private HostListener listener;
    private final List<FlowRule> rules = new ArrayList<>();
    private final List<OutboundPacket> emitted = new CopyOnWriteArrayList<>();
    private final Set<TrafficSelector> requests = new HashSet<>();
    private PacketProcessor processor;

    @Before
    public void setUp() throws Exception {
        app.configService = new ComponentConfigAdapter();
        app.portStatisticsService = portLoads::get;
        app.edgePortService = new EdgePortServiceAdapter() {
            @Override
            public Iterable<ConnectPoint> getEdgePoints(DeviceId device) {
                assertEquals(IN.deviceId(), device);
                return Collections.singletonList(IN);
            }
        };
        for (int i = 2; i <= 4; i++) {
            Ip4Address ip = Ip4Address.valueOf("10.0.0." + i);
            hosts.add(host(ip, "02:00:00:00:00:0" + i, i + 10));
            responseTimes.put(ip, TimeUnit.MILLISECONDS.toNanos(i));
        }
        app.coreService = new CoreServiceAdapter() {
            @Override
            public ApplicationId registerApplication(String name) {
                return new DefaultApplicationId(1, name);
            }
        };
        app.packetService = new PacketServiceAdapter() {
            @Override
            public void addProcessor(PacketProcessor registered, int priority) {
                processor = registered;
            }

            @Override
            public void requestPackets(TrafficSelector selector, PacketPriority priority, ApplicationId appId, Optional<DeviceId> device) {
                assertEquals(Optional.of(IN.deviceId()), device);
                assertTrue(requests.add(selector));
            }

            @Override
            public void cancelPackets(TrafficSelector selector, PacketPriority priority, ApplicationId appId, Optional<DeviceId> device) {
                assertEquals(Optional.of(IN.deviceId()), device);
                assertTrue(requests.remove(selector));
            }

            @Override
            public void emit(OutboundPacket packet) {
                emitted.add(packet);
            }
        };
        app.flowRuleService = new FlowRuleServiceAdapter() {
            @Override
            public void removeFlowRulesById(ApplicationId owner) {
                rules.clear();
            }

            @Override
            public void apply(FlowRuleOperations installed) {
                installed.stages().forEach(stage -> stage.forEach(op -> rules.add(op.rule())));
            }
        };
        app.hostService = new HostServiceAdapter() {
            @Override
            public void addListener(HostListener registered) {
                listener = registered;
            }

            @Override
            public void removeListener(HostListener registered) {
                assertSame(listener, registered);
                listener = null;
            }

            @Override
            public Iterable<Host> getHosts() {
                return hosts;
            }

            @Override
            public Set<Host> getHostsByIp(IpAddress ip) {
                if (!PEER.equals(ip)) {
                    return Collections.emptySet();
                }
                Host peer = new DefaultHost(ProviderId.NONE, HostId.hostId(PEER_MAC), PEER_MAC, VlanId.NONE,
                        new HostLocation(IN.deviceId(), PortNumber.portNumber(7), 0), Collections.singleton(ip));
                return Collections.singleton(peer);
            }
        };
        app.activate(withBackends(BACKENDS));
        // H4 is checked last in the initial round. Start each test at the next turn, H2.
        awaitOutputPort(14);
        emitted.clear();
        rules.clear();
    }

    private Host host(Ip4Address ip, String mac, int port) {
        MacAddress address = MacAddress.valueOf(mac);
        return new DefaultHost(ProviderId.NONE, HostId.hostId(address), address, VlanId.NONE,
                new HostLocation(IN.deviceId(), PortNumber.portNumber(port), 0), Collections.singleton(ip));
    }

    private void awaitOutputPort(int port) throws Exception {
        awaitOutputPort(IN, port);
    }

    private void awaitOutputPort(ConnectPoint ingress, int port) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do {
            if (receive(tcp(CLIENT, 51000, VIP, VIP_MAC, 2, 100), ingress).isHandled()
                    && output(PortNumber.portNumber(port)).equals(emitted.get(emitted.size() - 1).treatment())) {
                return;
            }
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        fail("No packet forwarded to port " + port);
    }

    @After
    public void tearDown() {
        app.deactivate();
        assertNull(listener);
    }

    @Test
    public void arpRepliesUseTheTargetIpAndIngressPort() throws Exception {
        assertArpReply(VIP, VIP_MAC);
        assertArpReply(PEER, PEER_MAC);
        assertFalse(receive(arp(Ip4Address.valueOf("192.0.2.99"))).isHandled());
        assertFalse(receive(ARP.buildArpReply(VIP, VIP_MAC, arp(VIP))).isHandled());
        assertEquals(2, emitted.size());
    }

    private void assertArpReply(Ip4Address target, MacAddress mac) throws Exception {
        assertTrue(receive(arp(target)).isHandled());
        OutboundPacket reply = emitted.get(emitted.size() - 1);
        assertEquals(IN.deviceId(), reply.sendThrough());
        assertEquals(output(IN.port()), reply.treatment());
        Ethernet frame = parse(reply.data().array());
        ARP arp = (ARP) frame.getPayload();
        assertEquals(ARP.OP_REPLY, arp.getOpCode());
        assertEquals(CLIENT_MAC, frame.getDestinationMAC());
        assertEquals(mac, frame.getSourceMAC());
        assertArrayEquals(target.toOctets(), arp.getSenderProtocolAddress());
        assertArrayEquals(mac.toBytes(), arp.getSenderHardwareAddress());
    }

    private Ethernet arp(Ip4Address target) {
        return ARP.buildArpRequest(CLIENT_MAC.toBytes(), CLIENT.toOctets(), target.toOctets(), Ethernet.VLAN_UNTAGGED);
    }

    @Test
    public void firstSynIsEmittedWithValidChecksumsAndBothNatRules() throws Exception {
        int srcPort = 49152;
        Ip4Address backend = Ip4Address.valueOf("10.0.0.2");
        MacAddress backendMac = MacAddress.valueOf("02:00:00:00:00:02");
        PortNumber backendPort = PortNumber.portNumber(12);

        assertTrue(receive(tcp(CLIENT, srcPort, VIP, VIP_MAC, 2, 12345)).isHandled());
        assertEquals(1, emitted.size());
        OutboundPacket syn = emitted.get(0);
        assertEquals(IN.deviceId(), syn.sendThrough());
        assertEquals(output(backendPort), syn.treatment());
        // A fresh serialization computes both checksums using the backend destination.
        assertArrayEquals(tcp(CLIENT, srcPort, backend, backendMac, 2, 12345).serialize(), syn.data().array());

        assertEquals(2, rules.size());
        assertEquals(selector(CLIENT, VIP, srcPort, 443), rules.get(0).selector());
        assertRule(selector(CLIENT, VIP, srcPort, 443), DefaultTrafficTreatment.builder()
                .setEthDst(backendMac).setIpDst(backend).setOutput(backendPort).build());
        assertRule(selector(backend, CLIENT, 443, srcPort), DefaultTrafficTreatment.builder()
                .setIpSrc(VIP).setEthSrc(VIP_MAC).setEthDst(CLIENT_MAC).setOutput(IN.port()).build());
    }

    private TrafficSelector selector(Ip4Address src, Ip4Address dst, int srcPort, int dstPort) {
        return DefaultTrafficSelector.builder().matchEthType(Ethernet.TYPE_IPV4).matchIPProtocol(IPv4.PROTOCOL_TCP)
                .matchIPSrc(src.toIpPrefix()).matchIPDst(dst.toIpPrefix())
                .matchTcpSrc(TpPort.tpPort(srcPort)).matchTcpDst(TpPort.tpPort(dstPort)).build();
    }

    private void assertRule(TrafficSelector selector, TrafficTreatment treatment) {
        FlowRule rule = rules.stream().filter(r -> selector.equals(r.selector())).findFirst().get();
        assertEquals(IN.deviceId(), rule.deviceId());
        assertEquals(treatment, rule.treatment());
        assertEquals(30, rule.timeout());
        assertFalse(rule.isPermanent());
    }

    @Test
    public void tcpPacketInsForTheSameFlowAlternateBackends() throws Exception {
        int port = 50000;
        assertBackend(12, CLIENT, port, 2, 100);
        assertBackend(13, CLIENT, port, 2, 100);
        assertBackend(14, CLIENT, port, 16, 101);
        assertBackend(12, CLIENT, port, 16, 102);
    }

    private Map<String, Object> withBackends(String addresses) {
        Map<String, Object> settings = policy("ROUND_ROBIN", "");
        settings.put("backendIps", addresses);
        return settings;
    }

    private Map<String, Object> policy(String strategy, String weights) {
        Map<String, Object> config = new HashMap<>();
        config.put("backendIps", BACKENDS);
        config.put("deviceId", IN.deviceId().toString());
        config.put("vip", VIP.toString());
        config.put("vipMac", VIP_MAC.toString());
        config.put("flowTimeoutSeconds", "30");
        config.put("strategy", strategy);
        config.put("backendWeights", weights);
        return config;
    }

    @Test
    public void leastBandwidthUsesCurrentRatesAndRotatesTies() throws Exception {
        ConnectPoint h2 = new ConnectPoint(IN.deviceId(), PortNumber.portNumber(12));
        ConnectPoint h3 = new ConnectPoint(IN.deviceId(), PortNumber.portNumber(13));
        ConnectPoint h4 = new ConnectPoint(IN.deviceId(), PortNumber.portNumber(14));
        app.modified(policy("LEAST_BANDWIDTH", ""));
        // Missing and invalid samples fall back to the configured rotation.
        portLoads.put(h2, new DefaultLoad());
        assertBackend(12, CLIENT, 52000, 2, 100);
        assertBackend(13, CLIENT, 52001, 2, 100);
        // H3 has a valid idle sample. H4 has more traffic and H2 has no valid rate yet.
        portLoads.put(h3, new DefaultLoad(1000, 1000, 1));
        portLoads.put(h4, new DefaultLoad(200, 50, 1));
        assertBackend(13, CLIENT, 52002, 2, 100);
        portLoads.put(h2, new DefaultLoad(5000, 5000, 1));
        assertBackend(12, CLIENT, 52003, 2, 100);
        assertBackend(13, CLIENT, 52004, 2, 100);
        portLoads.put(h2, new DefaultLoad(6000, 5000, 1));
        portLoads.put(h3, new DefaultLoad(3000, 1000, 1));
        assertBackend(14, CLIENT, 52005, 2, 100);
    }

    @Test
    public void leastResponseTimeTracksTheLatestSuccessfulHandshake() throws Exception {
        app.modified(policy("LEAST_RESPONSE_TIME", ""));
        assertBackend(12, CLIENT, 52000, 2, 100);
        // H4 becomes faster while all servers remain healthy.
        responseTimes.put(Ip4Address.valueOf("10.0.0.4"), TimeUnit.MILLISECONDS.toNanos(1));
        awaitOutputPort(14);
        assertBackend(14, CLIENT, 52001, 2, 100);
    }

    @Test
    public void smoothWeightsDistributeDistinctFlowsAndDefaultToOne() throws Exception {
        app.modified(policy("WEIGHTED_ROUND_ROBIN", "10.0.0.2:2"));
        int[] cycle = {12, 13, 14, 12};
        // Check the order as well as the 200/100/100 totals. Every source port starts a new flow.
        for (int i = 0; i < 400; i++) {
            assertBackend(cycle[i % cycle.length], CLIENT, 52000 + i, 2, 100);
        }
        assertEquals(800, rules.size());
        app.modified(policy("ROUND_ROBIN", ""));
        assertEquals(800, rules.size());
        for (int i = 0; i < 6; i++) {
            assertBackend(12 + i % 3, CLIENT, 52500 + i, 2, 100);
        }
    }

    @Test
    public void activationUsesConfiguredWeightsBeforeAnyUpdate() throws Exception {
        app.deactivate();
        app.activate(policy("WEIGHTED_ROUND_ROBIN", "10.0.0.2:2"));
        awaitOutputPort(14);
        emitted.clear();
        for (int i = 0; i < 40; i++) {
            assertTrue(receive(tcp(CLIENT, 52000 + i, VIP, VIP_MAC, 2, 100)).isHandled());
        }
        for (int port = 12; port <= 14; port++) {
            TrafficTreatment expected = output(PortNumber.portNumber(port));
            assertEquals(port == 12 ? 20 : 10,
                    emitted.stream().filter(packet -> expected.equals(packet.treatment())).count());
        }
    }

    @Test
    public void invalidUpdatesPreserveTheActivePolicyAndItsPosition() throws Exception {
        app.modified(policy("WEIGHTED_ROUND_ROBIN", "10.0.0.2:2"));
        assertBackend(12, CLIENT, 52000, 2, 100);
        // Any partial update here would reset the rotation or remove H3 from the pool.
        Map<String, Object> unknown = policy("HASH", "");
        unknown.put("backendIps", "10.0.0.2");
        app.modified(unknown);
        Map<String, Object> malformed = policy("RANDOM", "");
        malformed.put("backendIps", "10.0.0.2,2001:db8::1");
        app.modified(malformed);
        for (String value : Arrays.asList("10.0.0.2:0", "10.0.0.2:-1", "10.0.0.2:1.5", "10.0.0.2:",
                "10.0.0.2:2147483648", "10.0.0.2", "10.0.0.99:1", "bad-ip:1", "10.0.0.2:1,10.0.0.2:2")) {
            app.modified(policy("RANDOM", value));
        }
        assertBackend(13, CLIENT, 52001, 2, 100);
        assertBackend(14, CLIENT, 52002, 2, 100);
        assertBackend(12, CLIENT, 52003, 2, 100);
    }

    @Test
    public void weightedSelectionHandlesTotalsBeyondAnInteger() throws Exception {
        Map<String, Object> config = policy("WEIGHTED_ROUND_ROBIN", "10.0.0.2:2147483647,10.0.0.3:2147483647");
        config.put("backendIps", "10.0.0.2,10.0.0.3");
        app.modified(config);
        for (int i = 0; i < 6; i++) {
            assertBackend(12 + i % 2, CLIENT, 52000 + i, 2, 100);
        }
    }

    @Test
    public void allStrategiesExcludeRemoteAndUnavailableBackends() throws Exception {
        app.modified(withBackends("10.0.0.3"));
        responseTimes.remove(Ip4Address.valueOf("10.0.0.3"));
        awaitNoBackend();
        Host local = hosts.get(2);
        Host remote = new DefaultHost(ProviderId.NONE, local.id(), local.mac(), VlanId.NONE,
                new HostLocation(OTHER_EDGE, 0), local.ipAddresses());
        hosts.set(2, remote);
        listener.event(new HostEvent(HostEvent.Type.HOST_MOVED, remote, local));
        app.modified(withBackends(BACKENDS));
        // H4 is healthy on the other switch, while H3 still fails its TCP probe.
        assertFalse(receive(tcp(CLIENT, 51000, VIP, VIP_MAC, 2, 100), OTHER_EDGE).isHandled());
        assertFalse(receive(arp(VIP), OTHER_EDGE).isHandled());
        awaitOutputPort(12);
        for (String mode : Arrays.asList("ROUND_ROBIN", "RANDOM", "WEIGHTED_ROUND_ROBIN",
                "LEAST_BANDWIDTH", "LEAST_RESPONSE_TIME")) {
            app.modified(policy(mode, "10.0.0.3:500,10.0.0.4:500"));
            for (int i = 0; i < 8; i++) {
                assertBackend(12, CLIENT, 53000 + i, 2, 100);
            }
        }
    }

    private void assertBackend(int expectedPort, Ip4Address client, int port, int flags, int sequence)
            throws Exception {
        assertTrue(receive(tcp(client, port, VIP, VIP_MAC, flags, sequence)).isHandled());
        assertEquals(output(PortNumber.portNumber(expectedPort)), emitted.get(emitted.size() - 1).treatment());
    }

    @Test
    public void failedProbeExcludesBackendUntilItRecovers() throws Exception {
        Ip4Address first = Ip4Address.valueOf("10.0.0.2");
        app.modified(withBackends(first.toString()));
        responseTimes.remove(first);

        // Let the periodic probe observe the outage, then verify the no-backend packet path.
        awaitNoBackend();
        emitted.clear();
        rules.clear();
        assertFalse(receive(tcp(CLIENT, 51501, VIP, VIP_MAC, 2, 100)).isHandled());
        assertTrue(emitted.isEmpty());
        assertTrue(rules.isEmpty());

        // H3 can serve new flows while H2 is down. H2 rejoins after a successful probe.
        app.modified(withBackends("10.0.0.2,10.0.0.3"));
        awaitOutputPort(13);
        assertBackend(13, CLIENT, 51502, 2, 100);
        responseTimes.put(first, TimeUnit.MILLISECONDS.toNanos(2));
        awaitOutputPort(12);
    }

    private void awaitNoBackend() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (receive(tcp(CLIENT, 51500, VIP, VIP_MAC, 2, 100)).isHandled()) {
            assertTrue("Backend still eligible after failed probes", System.nanoTime() < deadline);
            Thread.sleep(40);
        }
    }

    @Test
    public void unknownAddressIsProbedOnSelectedSwitchAndFollowsHostEvents() throws Exception {
        Ip4Address ip = Ip4Address.valueOf("192.0.2.80");
        app.modified(withBackends(ip.toString()));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (emitted.isEmpty()) {
            assertTrue("Missing ARP discovery requests", System.nanoTime() < deadline);
            Thread.sleep(20);
        }
        OutboundPacket out = emitted.get(0);
        ARP request = (ARP) parse(out.data().array()).getPayload();
        assertEquals(ARP.OP_REQUEST, request.getOpCode());
        assertArrayEquals(ip.toOctets(), request.getTargetProtocolAddress());
        assertEquals(IN.deviceId(), out.sendThrough());
        assertEquals(output(IN.port()), out.treatment());

        Host learned = host(ip, "02:00:00:00:08:00", 21);
        responseTimes.put(ip, TimeUnit.MILLISECONDS.toNanos(1));
        hosts.add(learned);
        listener.event(new HostEvent(HostEvent.Type.HOST_ADDED, learned));
        awaitOutputPort(21);

        // A new attachment point takes effect even though the configured IP stays the same.
        Host moved = host(ip, learned.mac().toString(), 24);
        hosts.set(hosts.indexOf(learned), moved);
        listener.event(new HostEvent(HostEvent.Type.HOST_UPDATED, moved, learned));
        awaitOutputPort(24);

        hosts.remove(moved);
        listener.event(new HostEvent(HostEvent.Type.HOST_REMOVED, moved));
        int count = rules.size();
        assertFalse(receive(tcp(CLIENT, 51503, VIP, VIP_MAC, 2, 100)).isHandled());
        assertEquals(count, rules.size());
    }

    @Test
    public void rejectsIncompleteStartupAndWithdrawsServiceWhenCleared() throws Exception {
        app.deactivate();
        Map<String, Object> settings = policy("ROUND_ROBIN", "");
        for (String key : Arrays.asList("deviceId", "vipMac", "backendIps", "vip", "flowTimeoutSeconds", "strategy")) {
            Map<String, Object> incomplete = new HashMap<>(settings);
            incomplete.remove(key);
            try {
                app.activate(incomplete);
                fail("Activated without " + key);
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains(key));
            }
            assertNull(listener);
            assertTrue(requests.isEmpty());
        }
        app.activate(settings);
        assertEquals(2, requests.size());
        assertArpReply(VIP, VIP_MAC);
        awaitOutputPort(12);
        settings.put("backendIps", "");
        app.modified(settings);
        assertNull(listener);
        assertTrue(requests.isEmpty());
        assertTrue(rules.isEmpty());
        assertFalse(receive(arp(VIP)).isHandled());
    }

    @Test
    public void changesVirtualAddressMacAndTimeoutAndRejectsInvalidUpdate() throws Exception {
        Map<String, Object> settings = withBackends("10.0.0.2");
        Ip4Address newVip = Ip4Address.valueOf("192.0.2.200");
        MacAddress newMac = MacAddress.valueOf("02:00:00:00:01:02");
        settings.put("vip", newVip.toString());
        settings.put("vipMac", newMac.toString());
        settings.put("flowTimeoutSeconds", "73");
        app.modified(settings);
        assertTrue(requests.contains(DefaultTrafficSelector.builder()
                .matchEthType(Ethernet.TYPE_IPV4).matchIPDst(newVip.toIpPrefix()).build()));
        assertEquals(2, requests.size());
        assertFalse(receive(tcp(CLIENT, 51000, VIP, VIP_MAC, 2, 100)).isHandled());
        assertArpReply(newVip, newMac);
        settings.put("flowTimeoutSeconds", "0");
        app.modified(settings);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!receive(tcp(CLIENT, 51000, newVip, newMac, 2, 100)).isHandled()) {
            assertTrue(System.nanoTime() < deadline);
            Thread.sleep(20);
        }
        assertEquals(2, rules.size());
        assertEquals(73, rules.get(0).timeout());
        assertEquals(selector(CLIENT, newVip, 51000, 443), rules.get(0).selector());
        assertEquals(DefaultTrafficTreatment.builder().setIpSrc(newVip).setEthSrc(newMac)
                .setEthDst(CLIENT_MAC).setOutput(IN.port()).build(), rules.get(1).treatment());
    }

    @Test
    public void ignoresTcpForOtherDestinations() throws Exception {
        assertFalse(receive(tcp(CLIENT, 50000, PEER, PEER_MAC, 2, 100)).isHandled());
        assertTrue(emitted.isEmpty());
        assertTrue(rules.isEmpty());
    }

    private Ethernet tcp(Ip4Address src, int port, Ip4Address dst, MacAddress dstMac, int flags, int seq) {
        TCP tcp = new TCP().setSourcePort(port).setDestinationPort(443).setFlags((short) flags).setSequence(seq);
        IPv4 ip = new IPv4().setSourceAddress(src.toInt()).setDestinationAddress(dst.toInt())
                .setProtocol(IPv4.PROTOCOL_TCP).setTtl((byte) 64);
        ip.setPayload(tcp);
        Ethernet frame = new Ethernet().setSourceMACAddress(CLIENT_MAC).setDestinationMACAddress(dstMac)
                .setEtherType(Ethernet.TYPE_IPV4);
        frame.setPayload(ip);
        return frame;
    }

    private PacketContext receive(Ethernet frame) throws Exception {
        return receive(frame, IN);
    }

    private PacketContext receive(Ethernet frame, ConnectPoint ingress) throws Exception {
        byte[] bytes = frame.serialize();
        DefaultInboundPacket in = new DefaultInboundPacket(ingress, parse(bytes), ByteBuffer.wrap(bytes));
        PacketContext context = new DefaultPacketContext(0, in, null, false) {
            @Override
            public void send() {
                fail("Expected the processor to emit the rewritten packet");
            }
        };
        processor.process(context);
        return context;
    }

    private Ethernet parse(byte[] bytes) throws Exception {
        return Ethernet.deserializer().deserialize(bytes, 0, bytes.length);
    }

    private TrafficTreatment output(PortNumber port) {
        return DefaultTrafficTreatment.builder().setOutput(port).build();
    }
}
