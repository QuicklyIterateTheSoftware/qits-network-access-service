package eu.wohlben.qits.networkaccess.entity;

import eu.wohlben.qits.eventstream.Uncaused;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * What an edge reported through {@code PUT /private-edges/{application}} (the gateway, qits-3259):
 * its public key and endpoint, the tunnel network, its DNS address and the networks it routes. One
 * row per edge application, replaced by each report. Every rendered config and tunnel answer reads
 * it.
 *
 * <p><b>Uncaused</b>: a report has no event. {@code event_id} was the event of the retired private
 * edge's announcement; nothing writes it since qits-3261, and V5 deleted the rows that had one.
 */
@Entity
@Table(name = "na_private_edge")
@Uncaused
public class NaPrivateEdge extends PanacheEntityBase {

  @Id
  @Column(columnDefinition = "text")
  public String application;

  @Column(name = "public_key", nullable = false, columnDefinition = "text")
  public String publicKey;

  @Column(name = "public_address", nullable = false, columnDefinition = "text")
  public String publicAddress;

  @Column(name = "listen_port", nullable = false)
  public int listenPort;

  @Column(name = "tunnel_address", nullable = false, columnDefinition = "text")
  public String tunnelAddress;

  @Column(name = "tunnel_cidr", nullable = false, columnDefinition = "text")
  public String tunnelCidr;

  @Column(name = "dns_address", nullable = false, columnDefinition = "text")
  public String dnsAddress;

  @Column(nullable = false)
  public int mtu;

  @Column(nullable = false, columnDefinition = "text")
  public String domain;

  /**
   * The networks routed through this edge beyond its own address, as IPv4 CIDRs joined by commas
   * ({@code 10.231.0.0/20}); null when none. Read it through {@code RoutedCidrs}.
   */
  @Column(name = "routed_cidrs", columnDefinition = "text")
  public String routedCidrs;

  @Column(name = "announced_at", nullable = false)
  public Instant announcedAt;

  /** The event of a retired announcement; always null since qits-3261. */
  @Column(name = "event_id")
  public UUID eventId;
}
