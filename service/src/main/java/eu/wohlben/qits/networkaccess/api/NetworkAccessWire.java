package eu.wohlben.qits.networkaccess.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import eu.wohlben.qits.networkaccess.control.PeerConfig;
import eu.wohlben.qits.networkaccess.control.RoutedCidrs;
import eu.wohlben.qits.networkaccess.entity.NaNode;
import eu.wohlben.qits.networkaccess.entity.NaPeer;
import eu.wohlben.qits.networkaccess.entity.NaPrivateEdge;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Every shape this API serves or reads, in one place, and each one registered for reflection in
 * {@link ApiWireReflection} (ApiWireReflectionTest walks this class's nested types).
 */
public final class NetworkAccessWire {

  private NetworkAccessWire() {}

  /**
   * {@code POST /peers}: a device's name, the public key it generated itself, and who keeps its
   * config current (qits-3503): {@code CLI} for the qits CLI's companion, {@code MANUAL} (the
   * default when absent) for a config a person downloads.
   */
  public record CreatePeerRequest(String name, String publicKey, String management) {}

  /**
   * {@code POST /nodes/{targetId}/join}: the node's name (its host name; qits-system's target name
   * wins when the registration check answers one) and the public key it generated itself.
   */
  public record JoinNodeRequest(String name, String publicKey) {}

  /**
   * One peer. {@code ownerUserId} is set for a DEVICE, {@code targetId} for a NODE. {@code
   * management} (qits-3503) says who keeps its config current: PLATFORM (a node's runner daemon),
   * CLI (the qits CLI) or MANUAL (a person, who downloads it again). {@code configCurrent}
   * (qits-3259) is false when the edge routes networks the peer's last served config did not carry:
   * the peer must import its config again to reach them.
   */
  public record PeerDto(
      UUID id,
      String kind,
      String management,
      String name,
      String publicKey,
      String tunnelIp,
      String ownerUserId,
      UUID targetId,
      String status,
      Instant createdAt,
      String createdBy,
      Instant revokedAt,
      String revokedBy,
      String revokeReason,
      boolean configCurrent) {

    static PeerDto of(NaPeer peer, NaPrivateEdge edge) {
      return new PeerDto(
          peer.id,
          peer.kind.name(),
          peer.management.name(),
          peer.name,
          peer.publicKey,
          peer.tunnelIp,
          peer.ownerUserId,
          peer.targetId,
          peer.status.name(),
          peer.createdAt,
          peer.createdBy,
          peer.revokedAt,
          peer.revokedBy,
          peer.revokeReason == null ? null : peer.revokeReason.name(),
          PeerConfig.current(peer.configRoutedCidrs, edge));
    }
  }

  /** A joined node, with its ACTIVE peer (null when it has none, e.g. after its target went). */
  public record NodeDto(
      UUID targetId,
      String name,
      Instant createdAt,
      Instant lastJoinedAt,
      Instant deletedAt,
      PeerDto peer) {

    static NodeDto of(NaNode node, NaPeer peer, NaPrivateEdge edge) {
      return new NodeDto(
          node.targetId,
          node.name,
          node.createdAt,
          node.lastJoinedAt,
          node.deletedAt,
          peer == null ? null : PeerDto.of(peer, edge));
    }
  }

  /**
   * The edge half of a tunnel answer: what a client needs to reach the private edge. {@code
   * routedCidrs} are the networks routed through it beyond {@code dnsAddress} (qits-3259); absent
   * while it routes none, so the answer is then the one older clients know.
   */
  public record EdgeDto(
      String publicKey,
      String publicAddress,
      int listenPort,
      String dnsAddress,
      String tunnelCidr,
      int mtu,
      String domain,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> routedCidrs) {

    static EdgeDto of(NaPrivateEdge edge) {
      return new EdgeDto(
          edge.publicKey,
          edge.publicAddress,
          edge.listenPort,
          edge.dnsAddress,
          edge.tunnelCidr,
          edge.mtu,
          edge.domain,
          RoutedCidrs.of(edge.routedCidrs));
    }
  }

  /**
   * {@code GET /peers/{id}/tunnel}, and the answer a node join gives (section 5): the companion's
   * and the node helper's input.
   */
  public record TunnelDto(UUID peerId, String tunnelIp, EdgeDto edge) {}

  /**
   * {@code GET /private-edge}: the report as it was stored. {@code routedCidrs} is
   * absent while the edge routes nothing beyond its address.
   */
  public record PrivateEdgeDto(
      String application,
      String publicKey,
      String publicAddress,
      int listenPort,
      String tunnelAddress,
      String tunnelCidr,
      String dnsAddress,
      int mtu,
      String domain,
      Instant announcedAt,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> routedCidrs) {

    static PrivateEdgeDto of(NaPrivateEdge edge) {
      return new PrivateEdgeDto(
          edge.application,
          edge.publicKey,
          edge.publicAddress,
          edge.listenPort,
          edge.tunnelAddress,
          edge.tunnelCidr,
          edge.dnsAddress,
          edge.mtu,
          edge.domain,
          edge.announcedAt,
          RoutedCidrs.of(edge.routedCidrs));
    }
  }

  /**
   * {@code PUT /private-edges/{application}}: what an edge reports about itself (the gateway,
   * qits-3259) — its key, endpoint and tunnel, the networks it routes beyond {@code
   * dnsAddress}, and when it reported (the call's time when absent).
   */
  public record PrivateEdgeReport(
      String publicKey,
      String publicAddress,
      Integer listenPort,
      String tunnelAddress,
      String tunnelCidr,
      String dnsAddress,
      Integer mtu,
      String domain,
      List<String> routedCidrs,
      Instant reportedAt) {}

  /**
   * {@code GET /companion}: how the CLI runs the companion — this service's own image, at exactly
   * this service's version, started with the companion's {@code entrypoint} as {@code user} (the
   * uid that owns the image's empty {@code /state}).
   */
  public record CompanionDto(String image, String version, String entrypoint, String user) {}

  /** One ACTIVE peer as an edge holds it: what a WireGuard device needs, and the flow log's labels. */
  public record EdgePeerDto(UUID peerId, String kind, String name, String publicKey, String tunnelIp) {

    static EdgePeerDto of(NaPeer peer) {
      return new EdgePeerDto(peer.id, peer.kind.name(), peer.name, peer.publicKey, peer.tunnelIp);
    }
  }

  /**
   * {@code GET /private-edges/{application}/peers}: every ACTIVE peer, by id, and the revision of
   * that set (a hash of it). Asked again with {@code after=<revision>}, the same revision means
   * nothing changed.
   */
  public record EdgePeersDto(String revision, List<EdgePeerDto> peers) {}

  /**
   * {@code POST /enrollments} (qits-4229): qits-onboarding registers a DEVICE for {@code
   * ownerUserId}. {@code management} is {@code MANUAL} (the default when absent) or {@code CLI}.
   */
  public record EnrollRequest(
      String ownerUserId, String name, String publicKey, String management) {}

  /** {@code POST /enrollments/{peerId}/owner} (qits-4229): the enrolled device's new owner. */
  public record HandOverRequest(String ownerUserId) {}

  /**
   * Every refusal's body. {@code error}, a machine-readable code, only where a caller must tell two
   * refusals of one status apart (qits-4229: {@code taken}, {@code no-edge}, {@code
   * not-enrolled}); absent otherwise.
   */
  public record ErrorBody(
      String message, @JsonInclude(JsonInclude.Include.NON_NULL) String error) {

    public ErrorBody(String message) {
      this(message, null);
    }
  }
}
