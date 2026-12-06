package eu.wohlben.qits.networkaccess.control;

import eu.wohlben.qits.networkaccess.entity.NaPrivateEdge;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * What each private edge last announced about itself ({@code PrivateEdgeAnnounced}, published by
 * {@code qits-edge-private}), or reported through {@code PUT /private-edges/{application}} (the
 * gateway, qits-3259): one {@code na_private_edge} row per edge application, replaced only by a
 * strictly newer announcement or report. The newest by the frame's {@code occurredAt} (a report's
 * {@code reportedAt}) wins, so a replay from the epoch, or an old frame arriving late, never rolls
 * the endpoint back.
 */
@ApplicationScoped
public class PrivateEdges {

  private static final Logger LOG = Logger.getLogger(PrivateEdges.class);

  Clock clock = Clock.systemUTC();

  /** One announcement, as the consumer decoded it; every field is required. */
  public record Announcement(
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
      UUID eventId) {}

  /**
   * One report ({@code PUT /private-edges/{application}}), as the API read it. {@code routedCidrs}
   * and {@code reportedAt} may be null: none routed, and the time of the call.
   */
  public record Report(
      String application,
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
   * Validates and stores {@code report}, unless the row already holds an announcement or report
   * newer than it. A report equal in time to the stored one replaces it, so the gateway may repeat
   * itself.
   *
   * @return whether the row was written
   * @throws NetworkAccessException 400 naming every field that is missing or wrong
   */
  @Transactional
  public boolean report(Report report) {
    List<String> routed = validate(report);
    Instant at =
        (report.reportedAt() == null ? Instant.now(clock) : report.reportedAt())
            .truncatedTo(ChronoUnit.MICROS);
    NaPrivateEdge edge = NaPrivateEdge.findById(report.application());
    if (edge != null && edge.announcedAt.isAfter(at)) {
      LOG.infof(
          "the private edge %s reported for %s, older than its stored %s; kept the stored one",
          report.application(), at, edge.announcedAt);
      return false;
    }
    boolean fresh = edge == null;
    if (fresh) {
      edge = new NaPrivateEdge();
      edge.application = report.application();
    }
    edge.publicKey = report.publicKey();
    edge.publicAddress = report.publicAddress().trim();
    edge.listenPort = report.listenPort();
    edge.tunnelAddress = report.tunnelAddress().trim();
    edge.tunnelCidr = report.tunnelCidr().trim();
    edge.dnsAddress = report.dnsAddress().trim();
    edge.mtu = report.mtu();
    edge.domain = report.domain().trim();
    edge.routedCidrs = RoutedCidrs.column(routed);
    edge.announcedAt = at;
    edge.eventId = null;
    if (fresh) {
      edge.persist();
    }
    LOG.infof(
        "the private edge %s reported %s:%d, routing %s",
        edge.application,
        edge.publicAddress,
        edge.listenPort,
        routed.isEmpty() ? "nothing beyond its address" : String.join(", ", routed));
    return true;
  }

  /** Every field of a report checked; the routed CIDRs normalised. */
  private static List<String> validate(Report r) {
    List<String> problems = new java.util.ArrayList<>();
    if (!PeerValidation.isName(r.application())) {
      problems.add("the application is not a DNS label");
    }
    try {
      PeerValidation.publicKey(r.publicKey());
    } catch (NetworkAccessException e) {
      problems.add("publicKey: " + e.getMessage());
    }
    if (blank(r.publicAddress())) {
      problems.add("no publicAddress");
    }
    if (r.listenPort() == null || r.listenPort() < 1 || r.listenPort() > 65535) {
      problems.add("listenPort is not a port");
    }
    if (r.mtu() == null || r.mtu() < 576 || r.mtu() > 9000) {
      problems.add("mtu is not 576 to 9000");
    }
    if (blank(r.domain())) {
      problems.add("no domain");
    }
    TunnelNetwork tunnel = null;
    try {
      tunnel = TunnelNetwork.parse(String.valueOf(r.tunnelCidr()), 1);
    } catch (IllegalArgumentException e) {
      problems.add("tunnelCidr is not an IPv4 network in CIDR form");
    }
    for (String[] field :
        new String[][] {{"tunnelAddress", r.tunnelAddress()}, {"dnsAddress", r.dnsAddress()}}) {
      try {
        int address = TunnelNetwork.parseAddress(String.valueOf(field[1]));
        if (tunnel != null && !inside(tunnel, address)) {
          problems.add(field[0] + " is outside tunnelCidr");
        }
      } catch (IllegalArgumentException e) {
        problems.add(field[0] + " is not an IPv4 address");
      }
    }
    if (!problems.isEmpty()) {
      throw NetworkAccessException.badRequest(
          "the report is unusable: " + String.join("; ", problems));
    }
    return RoutedCidrs.validate(r.routedCidrs(), tunnel.cidr());
  }

  private static boolean inside(TunnelNetwork tunnel, int address) {
    int mask = -1 << (32 - tunnel.prefix());
    return (address & mask) == tunnel.network();
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }

  /**
   * Stores {@code announcement} unless the row already holds one at least as new.
   *
   * @return whether the row was written
   */
  @Transactional
  public boolean announce(Announcement announcement) {
    NaPrivateEdge edge = NaPrivateEdge.findById(announcement.application());
    if (edge != null && !announcement.announcedAt().isAfter(edge.announcedAt)) {
      return false;
    }
    boolean fresh = edge == null;
    if (fresh) {
      edge = new NaPrivateEdge();
      edge.application = announcement.application();
    }
    edge.publicKey = announcement.publicKey();
    edge.publicAddress = announcement.publicAddress();
    edge.listenPort = announcement.listenPort();
    edge.tunnelAddress = announcement.tunnelAddress();
    edge.tunnelCidr = announcement.tunnelCidr();
    edge.dnsAddress = announcement.dnsAddress();
    edge.mtu = announcement.mtu();
    edge.domain = announcement.domain();
    edge.announcedAt = announcement.announcedAt();
    edge.eventId = announcement.eventId();
    if (fresh) {
      edge.persist();
    }
    LOG.infof(
        "the private edge %s announced %s:%d (event %s)",
        edge.application,
        edge.publicAddress,
        edge.listenPort,
        edge.eventId);
    return true;
  }
}
