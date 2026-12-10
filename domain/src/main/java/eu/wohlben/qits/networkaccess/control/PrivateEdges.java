package eu.wohlben.qits.networkaccess.control;

import eu.wohlben.qits.networkaccess.entity.NaPrivateEdge;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.jboss.logging.Logger;

/**
 * What each edge last reported about itself ({@code PUT /private-edges/{application}}): one {@code
 * na_private_edge} row per application. Today only the WireGuard gateway reports (qits-3259). The
 * time is this server's clock, never the caller's; the caller's {@code reportedAt} is only logged.
 * A report is refused when {@link EdgeFields} does not accept a value.
 *
 * <p>{@link #remove} deletes a row ({@code DELETE /private-edges/{application}}). The private edge
 * that once announced itself by event is retired (qits-3261): V5 deleted its rows.
 */
@ApplicationScoped
public class PrivateEdges {

  private static final Logger LOG = Logger.getLogger(PrivateEdges.class);

  Clock clock = Clock.systemUTC();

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
   * Deletes {@code application}'s row. Configs and tunnel answers then render against the next row
   * {@link PeerRegistry#privateEdge} picks; an edge that reports again writes a new row.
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
