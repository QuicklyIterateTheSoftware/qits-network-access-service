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
 * What each private edge last said about itself: one {@code na_private_edge} row per edge
 * application, written by one of two paths.
 *
 * <ul>
 *   <li>{@link #announce}: a {@code PrivateEdgeAnnounced} frame of {@code qits-edge-private}. The
 *       row is replaced only by a strictly newer frame by {@code occurredAt}, so a replay from the
 *       epoch, or an old frame arriving late, never rolls the endpoint back. A time ahead of this
 *       server's clock is taken as now, so a frame from the future cannot shut out later ones.
 *   <li>{@link #report}: {@code PUT /private-edges/{application}} (the gateway, qits-3259). Its time
 *       is this server's clock, never the caller's; the caller's {@code reportedAt} is only logged.
 * </ul>
 *
 * <p>{@link #remove} deletes a row ({@code DELETE /private-edges/{application}}): the rollback of the
 * gateway cutover removes the gateway's row, so configs render against the private edge again.
 *
 * <p>Each path writes every column, so a row never keeps a field the other path set: an
 * announcement clears {@code routed_cidrs}. Both refuse a value {@link EdgeFields} does not accept.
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
      UUID eventId) {

    /** Every problem with the announcement's values; empty when it may be stored. */
    public List<String> problems() {
      List<String> problems =
          new java.util.ArrayList<>(
              EdgeFields.problems(
                  publicKey, publicAddress, listenPort, tunnelAddress, tunnelCidr, dnsAddress, mtu,
                  domain));
      if (!PeerValidation.isName(application)) {
        problems.add("the application is not a DNS label");
      }
      return problems;
    }
  }

  /**
   * One report ({@code PUT /private-edges/{application}}), as the API read it. {@code routedCidrs}
   * and {@code reportedAt} may be null; {@code reportedAt} is information only.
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
   * Validates and stores {@code report} at this server's time.
   *
   * @throws NetworkAccessException 400 naming every field that is missing or wrong
   */
  @Transactional
  public void report(Report report) {
    List<String> problems =
        new java.util.ArrayList<>(
            EdgeFields.problems(
                report.publicKey(),
                report.publicAddress(),
                report.listenPort(),
                report.tunnelAddress(),
                report.tunnelCidr(),
                report.dnsAddress(),
                report.mtu(),
                report.domain()));
    if (!PeerValidation.isName(report.application())) {
      problems.add("the application is not a DNS label");
    }
    if (!problems.isEmpty()) {
      throw NetworkAccessException.badRequest(
          "the report is unusable: " + String.join("; ", problems));
    }
    List<String> routed = RoutedCidrs.validate(report.routedCidrs(), report.tunnelCidr());
    NaPrivateEdge edge = row(report.application());
    edge.publicKey = report.publicKey();
    edge.publicAddress = report.publicAddress();
    edge.listenPort = report.listenPort();
    edge.tunnelAddress = report.tunnelAddress();
    edge.tunnelCidr = report.tunnelCidr();
    edge.dnsAddress = report.dnsAddress();
    edge.mtu = report.mtu();
    edge.domain = report.domain();
    edge.routedCidrs = RoutedCidrs.column(routed);
    edge.announcedAt = now();
    edge.eventId = null;
    save(edge);
    LOG.infof(
        "the private edge %s reported %s:%d (its reportedAt %s), routing %s",
        edge.application,
        edge.publicAddress,
        edge.listenPort,
        report.reportedAt(),
        routed.isEmpty() ? "nothing beyond its address" : String.join(", ", routed));
  }

  /**
   * Stores {@code announcement} unless the row already holds one at least as new, or a value of it
   * is unusable (logged; the frame is settled unhandled). Its time is capped at now.
   *
   * @return whether the row was written
   */
  @Transactional
  public boolean announce(Announcement announcement) {
    List<String> problems = announcement.problems();
    if (!problems.isEmpty()) {
      LOG.warnf(
          "the announcement of %s (event %s) is unusable and not stored: %s",
          announcement.application(), announcement.eventId(), String.join("; ", problems));
      return false;
    }
    Instant now = now();
    Instant at =
        announcement.announcedAt().isAfter(now)
            ? now
            : announcement.announcedAt().truncatedTo(ChronoUnit.MICROS);
    NaPrivateEdge stored = NaPrivateEdge.findById(announcement.application());
    if (stored != null && !at.isAfter(stored.announcedAt)) {
      return false;
    }
    NaPrivateEdge edge = row(announcement.application());
    edge.publicKey = announcement.publicKey();
    edge.publicAddress = announcement.publicAddress();
    edge.listenPort = announcement.listenPort();
    edge.tunnelAddress = announcement.tunnelAddress();
    edge.tunnelCidr = announcement.tunnelCidr();
    edge.dnsAddress = announcement.dnsAddress();
    edge.mtu = announcement.mtu();
    edge.domain = announcement.domain();
    // An announcement names no routed networks: none survive from a report.
    edge.routedCidrs = null;
    edge.announcedAt = at;
    edge.eventId = announcement.eventId();
    save(edge);
    LOG.infof(
        "the private edge %s announced %s:%d (event %s)",
        edge.application,
        edge.publicAddress,
        edge.listenPort,
        edge.eventId);
    return true;
  }

  /**
   * Deletes {@code application}'s row. Configs and tunnel answers then render against the next row
   * {@link PeerRegistry#privateEdge} picks; an edge that announces again writes a new row.
   *
   * @return whether a row was deleted
   * @throws NetworkAccessException 400 when the application is not a DNS label
   */
  @Transactional
  public boolean remove(String application) {
    if (!PeerValidation.isName(application)) {
      throw NetworkAccessException.badRequest("the application is not a DNS label");
    }
    NaPrivateEdge edge = NaPrivateEdge.findById(application);
    if (edge == null) {
      return false;
    }
    edge.delete();
    LOG.infof(
        "the private edge %s (key %s, %s:%d) is deleted",
        application, edge.publicKey, edge.publicAddress, edge.listenPort);
    return true;
  }

  private static NaPrivateEdge row(String application) {
    NaPrivateEdge edge = NaPrivateEdge.findById(application);
    if (edge == null) {
      edge = new NaPrivateEdge();
      edge.application = application;
    }
    return edge;
  }

  private static void save(NaPrivateEdge edge) {
    if (!edge.isPersistent()) {
      edge.persist();
    }
  }

  private Instant now() {
    // Microseconds, which is what timestamptz keeps.
    return Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
  }
}
