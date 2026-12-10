package org.loadbalancer;

// Felix uses these annotations to manage the component and inject its ONOS services.
import org.apache.felix.scr.annotations.Activate;
import org.apache.felix.scr.annotations.Component;
import org.apache.felix.scr.annotations.ConfigurationPolicy;
import org.apache.felix.scr.annotations.Deactivate;
import org.apache.felix.scr.annotations.Modified;
// Felix injects the ONOS services marked as mandatory references.
import org.apache.felix.scr.annotations.Property;
import org.apache.felix.scr.annotations.Reference;
import org.apache.felix.scr.annotations.ReferenceCardinality;
// ARP resolves addresses, while Ethernet and IPv4 carry the headers rewritten by the load balancer.
import org.onlab.packet.ARP;
import org.onlab.packet.Ethernet;
import org.onlab.packet.IPv4;
import org.onlab.packet.Ip4Address;
import org.onlab.packet.MacAddress;
// TCP and UDP expose the port numbers used to distinguish flows between the same hosts.
import org.onlab.packet.TCP;
import org.onlab.packet.TpPort;
import org.onlab.packet.UDP;
import org.onosproject.cfg.ComponentConfigService;
// ONOS identifies each application and models where hosts attach to the network.
import org.onosproject.core.ApplicationId;
import org.onosproject.core.CoreService;
import org.onosproject.net.ConnectPoint;
// Host lookups and packet output use ONOS device and port identifiers.
import org.onosproject.net.DeviceId;
import org.onosproject.net.Host;
import org.onosproject.net.PortNumber;
import org.onosproject.net.edge.EdgePortService;
// These builders turn packet matches and forwarding actions into switch rules.
import org.onosproject.net.flow.DefaultFlowRule;
import org.onosproject.net.flow.DefaultTrafficSelector;
import org.onosproject.net.flow.DefaultTrafficTreatment;
import org.onosproject.net.flow.FlowRule;
import org.onosproject.net.flow.FlowRuleOperations;
// The flow service installs the rules, and the host service supplies learned addresses.
import org.onosproject.net.flow.FlowRuleService;
import org.onosproject.net.flow.TrafficSelector;
import org.onosproject.net.flow.TrafficTreatment;
import org.onosproject.net.host.HostService;
// Packet I/O gives the controller the ingress location and lets it send a reply or a rewritten frame.
import org.onosproject.net.packet.DefaultOutboundPacket;
import org.onosproject.net.packet.PacketContext;
import org.onosproject.net.packet.PacketPriority;
// The packet service delivers intercepted traffic; port statistics supply the bandwidth measurement.
import org.onosproject.net.packet.PacketProcessor;
import org.onosproject.net.packet.PacketService;
import org.onosproject.net.statistic.PortStatisticsService;
// The processor logs its lifecycle and uses the backend selected for a flow.
import org.slf4j.Logger;
import org.loadbalancer.ServerDiscoveryAndSelection.Backend;

// Property maps supply runtime settings, and byte buffers carry serialized packet data.
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.Optional;
import java.util.function.ToLongFunction;

import static org.slf4j.LoggerFactory.getLogger;

// This component owns the virtual service address and installs NAT rules on the ingress switch.
@Component(immediate = true, policy = ConfigurationPolicy.REQUIRE)
public class AppComponent {
    @Property(name = "deviceId", value = "", label = "OpenFlow switch used as the load balancer")
    static final String DEVICE_ID = "deviceId";
    @Property(name = "vip", value = "", label = "Virtual IPv4 address")
    static final String VIP = "vip";
    @Property(name = "vipMac", value = "", label = "Virtual MAC address")
    static final String VIP_MAC = "vipMac";
    @Property(name = "flowTimeoutSeconds", value = "", label = "Flow idle timeout in seconds (1-65535)")
    static final String FLOW_TIMEOUT_SECONDS = "flowTimeoutSeconds";

    private static final TrafficSelector ARP_REQUESTS = DefaultTrafficSelector.builder()
            .matchEthType(Ethernet.TYPE_ARP).matchArpOp(ARP.OP_REQUEST).build();
    private TrafficSelector vipPackets;
    private LoadBalancingSettings active;

    // Keep the processor instance for removal and the application ID for flow cleanup.
    private final Logger log = getLogger(getClass());
    private final PacketProcessor processor = this::process;
    private ServerDiscoveryAndSelection servers;
    private ApplicationId appId;

    // The order of these addresses also determines how round-robin ties are resolved.
    @Property(name = "backendIps", value = "",
            label = "Comma-separated backend IPv4 addresses in selection order")
    static final String BACKEND_IPS = "backendIps";
    // Changing the policy affects the next backend selection.
    @Property(name = "strategy", value = "",
            label = "Backend selection: ROUND_ROBIN, RANDOM, WEIGHTED_ROUND_ROBIN, LEAST_BANDWIDTH or LEAST_RESPONSE_TIME")
    static final String STRATEGY = "strategy";
    // Weights are optional and are keyed by backend IP.
    @Property(name = "backendWeights", value = "",
            label = "Comma-separated IP:weight pairs for smooth weighted round robin (default weight 1)")
    static final String BACKEND_WEIGHTS = "backendWeights";
    private final ToLongFunction<Ip4Address> healthProbe;

    // ONOS uses the socket probe; tests can supply repeatable response times.
    public AppComponent() {
        this(ServerDiscoveryAndSelection::tcpResponseNanos);
    }

    AppComponent(ToLongFunction<Ip4Address> healthProbe) {
        this.healthProbe = healthProbe;
    }

    // PacketService handles individual frames and FlowRuleService programs subsequent traffic.
    @Reference(cardinality = ReferenceCardinality.MANDATORY_UNARY)
    protected PacketService packetService;

    @Reference(cardinality = ReferenceCardinality.MANDATORY_UNARY)
    protected FlowRuleService flowRuleService;

    // CoreService identifies the rule owner and HostService supplies the learned IP-to-MAC mappings.
    @Reference(cardinality = ReferenceCardinality.MANDATORY_UNARY)
    protected CoreService coreService;

    @Reference(cardinality = ReferenceCardinality.MANDATORY_UNARY)
    protected HostService hostService;

    // Discovery broadcasts only on edge ports. ConfigAdmin supplies the backend address list.
    @Reference(cardinality = ReferenceCardinality.MANDATORY_UNARY)
    protected EdgePortService edgePortService;

    // ONOS maintains recent rates for each switch port from its statistics polls.
    @Reference(cardinality = ReferenceCardinality.MANDATORY_UNARY)
    protected PortStatisticsService portStatisticsService;

    @Reference(cardinality = ReferenceCardinality.MANDATORY_UNARY)
    protected ComponentConfigService configService;

    @Activate
    protected synchronized void activate(Map<String, Object> properties) {
        LoadBalancingSettings config = LoadBalancingSettings.parse(properties);
        if (!config.isComplete()) {
            throw new IllegalArgumentException("Required settings: deviceId, vip, vipMac, flowTimeoutSeconds, backendIps, strategy");
        }
        appId = coreService.registerApplication("org.loadbalancer");
        configService.registerProperties(getClass());
        packetService.addProcessor(processor, PacketProcessor.director(2));
        applySettings(config);
    }

    @Modified
    protected synchronized void modified(Map<String, Object> properties) {
        LoadBalancingSettings config;
        try {
            config = LoadBalancingSettings.parse(properties);
        } catch (IllegalArgumentException e) {
            log.warn("Rejected load balancer configuration: {}", e.getMessage());
            return;
        }
        if (!config.isComplete()) {
            stopService();
            log.info("Waiting for deviceId, vip, vipMac, flowTimeoutSeconds, backendIps and strategy");
            return;
        }
        applySettings(config);
    }

    private void applySettings(LoadBalancingSettings config) {
        if (active != null && active.deviceId.equals(config.deviceId)
                && active.vip.equals(config.vip) && active.vipMac.equals(config.vipMac)) {
            servers.configure(config);
        } else {
            stopService();
            servers = new ServerDiscoveryAndSelection(hostService, packetService, edgePortService,
                    portStatisticsService, healthProbe);
            servers.start(config);
            vipPackets = DefaultTrafficSelector.builder()
                    .matchEthType(Ethernet.TYPE_IPV4).matchIPDst(config.vip.toIpPrefix()).build();
            packetService.requestPackets(ARP_REQUESTS, PacketPriority.REACTIVE, appId, Optional.of(config.deviceId));
            packetService.requestPackets(vipPackets, PacketPriority.REACTIVE, appId, Optional.of(config.deviceId));
        }
        active = config;
    }

    private void stopService() {
        if (active == null) {
            return;
        }
        packetService.cancelPackets(ARP_REQUESTS, PacketPriority.REACTIVE, appId, Optional.of(active.deviceId));
        packetService.cancelPackets(vipPackets, PacketPriority.REACTIVE, appId, Optional.of(active.deviceId));
        servers.shutdown();
        flowRuleService.removeFlowRulesById(appId);
        active = null;
    }

    @Deactivate
    protected synchronized void deactivate() {
        stopService();
        packetService.removeProcessor(processor);
        configService.unregisterProperties(getClass(), false);
        log.info("Stopped");
    }

    // Process each incoming frame only if it was parsed and is still available.
    private synchronized void process(PacketContext context) {
        Ethernet frame = context.inPacket().parsed();
        if (active == null || context.isHandled() || frame == null
                || !active.deviceId.equals(context.inPacket().receivedFrom().deviceId())) {
            return;
        }
        // Dispatch address resolution and IPv4 forwarding to their respective handlers.
        if (frame.getEtherType() == Ethernet.TYPE_ARP && frame.getPayload() instanceof ARP) {
            handleArp(context, frame, (ARP) frame.getPayload());
        } else if (frame.getEtherType() == Ethernet.TYPE_IPV4 && frame.getPayload() instanceof IPv4) {
            IPv4 ip = (IPv4) frame.getPayload();
            // A complete datagram is needed to rewrite and serialize the packet for the backend.
            if (ip.getDestinationAddress() == active.vip.toInt() && !ip.isTruncated()) {
                forwardToBackend(context, frame, ip);
            }
        }
    }

    // Proxy ARP handles requests that ask for the MAC address of an IPv4 target.
    private void handleArp(PacketContext context, Ethernet frame, ARP arp) {
        if (arp.getOpCode() != ARP.OP_REQUEST || arp.getProtocolType() != ARP.PROTO_TYPE_IP) {
            return;
        }
        Ip4Address target = Ip4Address.valueOf(arp.getTargetProtocolAddress());
        // The VIP has its own virtual MAC, so it needs no host lookup.
        MacAddress mac = active.vipMac;
        if (!active.vip.equals(target)) {
            mac = hostService.getHostsByIp(target).stream()
                    .filter(host -> host.vlan().toShort() == frame.getVlanID())
                    .map(Host::mac).findFirst().orElse(null);
            // Leave the request available to other ONOS processors while the target is unknown.
            if (mac == null) {
                return;
            }
        }
        // The request's ingress port gives us a return path even if ONOS has just seen the sender.
        ConnectPoint ingress = context.inPacket().receivedFrom();
        emit(ingress.deviceId(), ingress.port(), ARP.buildArpReply(target, mac, frame));
        context.block();
    }

    // Read the client address and switch port from the packet that triggered forwarding.
    private void forwardToBackend(PacketContext context, Ethernet frame, IPv4 ip) {
        ConnectPoint ingress = context.inPacket().receivedFrom();
        Ip4Address clientIp = Ip4Address.valueOf(ip.getSourceAddress());
        // Match the client as the source on requests and as the destination on replies.
        TrafficSelector.Builder forward = ipSelector(ip.getProtocol())
                .matchIPSrc(clientIp.toIpPrefix()).matchIPDst(active.vip.toIpPrefix());
        TrafficSelector.Builder reverse = ipSelector(ip.getProtocol()).matchIPDst(clientIp.toIpPrefix());
        // A TCP flow rule needs both ports from the decoded header.
        if (ip.getProtocol() == IPv4.PROTOCOL_TCP) {
            if (!(ip.getPayload() instanceof TCP)) {
                return;
            }
            // Read the client and service ports from the incoming segment.
            TCP tcp = (TCP) ip.getPayload();
            TpPort src = TpPort.tpPort(tcp.getSourcePort());
            TpPort dst = TpPort.tpPort(tcp.getDestinationPort());
            // Replies travel from the service port back to this client's source port.
            forward.matchTcpSrc(src).matchTcpDst(dst);
            reverse.matchTcpSrc(dst).matchTcpDst(src);
        } else if (ip.getProtocol() == IPv4.PROTOCOL_UDP) {
            if (!(ip.getPayload() instanceof UDP)) {
                // A UDP rule needs a decoded header to match the datagram's ports.
                return;
            }
            // UDP flow rules also match both transport ports.
            UDP udp = (UDP) ip.getPayload();
            TpPort src = TpPort.tpPort(udp.getSourcePort());
            TpPort dst = TpPort.tpPort(udp.getDestinationPort());
            // Swap the UDP ports for replies from the server.
            forward.matchUdpSrc(src).matchUdpDst(dst);
            reverse.matchUdpSrc(dst).matchUdpDst(src);
        }
        // Select once per packet handled here. The switch forwards later matches using the NAT rules.
        Backend backend = servers.next(ingress.deviceId());
        if (backend == null) {
            log.warn("No healthy backend available");
            return;
        }
        // Restrict the return rule to packets from the server chosen for this flow.
        reverse.matchIPSrc(backend.ip.toIpPrefix());

        // DNAT sends requests addressed to the VIP to the selected server.
        TrafficTreatment dnat = DefaultTrafficTreatment.builder()
                .setEthDst(backend.mac).setIpDst(backend.ip).setOutput(backend.location.port()).build();
        // SNAT makes replies come from the VIP and sends them to the client's MAC and ingress port.
        TrafficTreatment snat = DefaultTrafficTreatment.builder()
                .setIpSrc(active.vip).setEthSrc(active.vipMac).setEthDst(frame.getSourceMAC()).setOutput(ingress.port()).build();
        // Install DNAT first so a translated reply cannot trigger a client ACK before DNAT is ready.
        flowRuleService.apply(FlowRuleOperations.builder()
                .add(rule(ingress.deviceId(), forward.build(), dnat)).newStage()
                .add(rule(ingress.deviceId(), reverse.build(), snat)).build());

        // Flow installation is asynchronous. Send this packet with the same DNAT immediately.
        frame.setDestinationMACAddress(backend.mac);
        ip.setDestinationAddress(backend.ip.toInt());
        // TCP and UDP include the IP destination in their checksums. Recompute them on serialization.
        if (ip.getProtocol() == IPv4.PROTOCOL_TCP || ip.getProtocol() == IPv4.PROTOCOL_UDP) {
            ip.getPayload().resetChecksum();
        }
        // Refresh the IPv4 header checksum before emitting the rewritten frame.
        ip.resetChecksum();
        emit(backend.location.deviceId(), backend.location.port(), frame);
        context.block();
    }

    // OpenFlow transport-port matches require the Ethernet type and the IP protocol.
    private TrafficSelector.Builder ipSelector(byte protocol) {
        return DefaultTrafficSelector.builder().matchEthType(Ethernet.TYPE_IPV4).matchIPProtocol(protocol);
    }

    // Give the NAT rule precedence over the reactive packet request and allow it to expire when idle.
    private FlowRule rule(DeviceId device, TrafficSelector selector, TrafficTreatment treatment) {
        return DefaultFlowRule.builder().forDevice(device).fromApp(appId)
                .withSelector(selector).withTreatment(treatment)
                .withPriority(100).makeTemporary(active.flowTimeoutSeconds).build();
    }

    // The frame already contains the rewritten headers, so the packet-out only needs an output port.
    private void emit(DeviceId device, PortNumber port, Ethernet frame) {
        TrafficTreatment output = DefaultTrafficTreatment.builder().setOutput(port).build();
        packetService.emit(new DefaultOutboundPacket(device, output, ByteBuffer.wrap(frame.serialize())));
    }
}
