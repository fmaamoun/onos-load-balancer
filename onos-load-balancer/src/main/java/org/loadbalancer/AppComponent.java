package org.loadbalancer;

// Felix uses these annotations to manage the component and inject its ONOS services.
import org.apache.felix.scr.annotations.Activate;
import org.apache.felix.scr.annotations.Component;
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
import java.util.function.ToLongFunction;

import static org.slf4j.LoggerFactory.getLogger;

// This component owns the virtual service address and installs NAT rules on the ingress switch.
@Component(immediate = true)
public class AppComponent {
    static final Ip4Address VIP = Ip4Address.valueOf("10.0.0.100");
    static final MacAddress VIP_MAC = MacAddress.valueOf("00:00:00:00:00:14");
    private static final int FLOW_TIMEOUT_SECONDS = 30;
    // Request ARP queries and IPv4 packets addressed to the virtual service.
    private static final TrafficSelector ARP_REQUESTS = DefaultTrafficSelector.builder()
            .matchEthType(Ethernet.TYPE_ARP).matchArpOp(ARP.OP_REQUEST).build();
    private static final TrafficSelector VIP_PACKETS = DefaultTrafficSelector.builder()
            .matchEthType(Ethernet.TYPE_IPV4).matchIPDst(VIP.toIpPrefix()).build();

    // Keep the processor instance for removal and the application ID for flow cleanup.
    private final Logger log = getLogger(getClass());
    private final PacketProcessor processor = this::process;
    private ServerDiscoveryAndSelection servers;
    private ApplicationId appId;

    // The order of these addresses also determines how round-robin ties are resolved.
    @Property(name = "backendIps", value = "10.0.0.2,10.0.0.3,10.0.0.4",
            label = "Comma-separated backend IPv4 addresses in selection order")
    static final String BACKEND_IPS = "backendIps";
    // Changing the policy affects the next backend selection.
    @Property(name = "strategy", value = "ROUND_ROBIN",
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

    // Start server discovery and health checks when ONOS activates the application.
    @Activate
    protected void activate(Map<String, Object> properties) {
        LoadBalancingSettings config = LoadBalancingSettings.parse(properties);
        appId = coreService.registerApplication("org.loadbalancer");
        // Register the component settings before starting discovery with the validated configuration.
        configService.registerProperties(getClass());
        servers = new ServerDiscoveryAndSelection(hostService, packetService, edgePortService, portStatisticsService, healthProbe);
        servers.start(config);
        // Register the processor before asking switches to send ARP requests and VIP traffic.
        packetService.addProcessor(processor, PacketProcessor.director(2));
        packetService.requestPackets(ARP_REQUESTS, PacketPriority.REACTIVE, appId);
        packetService.requestPackets(VIP_PACKETS, PacketPriority.REACTIVE, appId);
        log.info("Started");
    }

    // Parse the whole setting before updating server selection so a typo preserves the running configuration.
    @Modified
    protected void modified(Map<String, Object> properties) {
        try {
            servers.configure(LoadBalancingSettings.parse(properties));
        // A malformed update leaves the current server list and selection policy active.
        } catch (IllegalArgumentException e) {
            log.warn("Rejected load balancer configuration: {}", e.getMessage());
        }
    }

    // Withdraw both packet requests before detaching the processor.
    @Deactivate
    protected void deactivate() {
        packetService.cancelPackets(ARP_REQUESTS, PacketPriority.REACTIVE, appId);
        packetService.cancelPackets(VIP_PACKETS, PacketPriority.REACTIVE, appId);
        // Detach the packet handler and stop discovery before releasing the configuration.
        packetService.removeProcessor(processor);
        servers.shutdown();
        configService.unregisterProperties(getClass(), false);
        // Remove the NAT rules installed under this application ID.
        flowRuleService.removeFlowRulesById(appId);
        log.info("Stopped");
    }

    // Process each incoming frame only if it was parsed and is still available.
    private void process(PacketContext context) {
        Ethernet frame = context.inPacket().parsed();
        if (context.isHandled() || frame == null) {
            return;
        }
        // Dispatch address resolution and IPv4 forwarding to their respective handlers.
        if (frame.getEtherType() == Ethernet.TYPE_ARP && frame.getPayload() instanceof ARP) {
            handleArp(context, frame, (ARP) frame.getPayload());
        } else if (frame.getEtherType() == Ethernet.TYPE_IPV4 && frame.getPayload() instanceof IPv4) {
            IPv4 ip = (IPv4) frame.getPayload();
            // A complete datagram is needed to rewrite and serialize the packet for the backend.
            if (ip.getDestinationAddress() == VIP.toInt() && !ip.isTruncated()) {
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
        MacAddress mac = VIP_MAC;
        if (!VIP.equals(target)) {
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
                .matchIPSrc(clientIp.toIpPrefix()).matchIPDst(VIP.toIpPrefix());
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
                .setIpSrc(VIP).setEthSrc(VIP_MAC).setEthDst(frame.getSourceMAC()).setOutput(ingress.port()).build();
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
                .withPriority(100).makeTemporary(FLOW_TIMEOUT_SECONDS).build();
    }

    // The frame already contains the rewritten headers, so the packet-out only needs an output port.
    private void emit(DeviceId device, PortNumber port, Ethernet frame) {
        TrafficTreatment output = DefaultTrafficTreatment.builder().setOutput(port).build();
        packetService.emit(new DefaultOutboundPacket(device, output, ByteBuffer.wrap(frame.serialize())));
    }
}
