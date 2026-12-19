package eu.wohlben.qits.networkaccess.control;

import eu.wohlben.qits.eventstream.QitsEventBus;
import eu.wohlben.qits.id.Ids;
import eu.wohlben.qits.networkaccess.entity.NaNode;
import eu.wohlben.qits.networkaccess.entity.NaPeer;
import eu.wohlben.qits.networkaccess.entity.NaPrivateEdge;
import eu.wohlben.qits.networkaccess.entity.PeerKind;
import eu.wohlben.qits.networkaccess.entity.PeerManagement;
import eu.wohlben.qits.networkaccess.entity.PeerStatus;
import eu.wohlben.qits.networkaccess.entity.RevokeReason;
import eu.wohlben.qits.networkaccess.events.PeerRegistered;
import eu.wohlben.qits.networkaccess.events.PeerRevoked;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.panache.common.Sort;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * The peers: registration, revocation and the reads. Every registration and every revocation
 * publishes its event ({@link PeerRegistered}, {@link PeerRevoked}) through {@link QitsEventBus} in
 * the same transaction as the row, after the flush that proves the row is valid — so an insert the
 * database refuses publishes nothing.
 *
 * <p><b>The allocation retry.</b> {@link PeerAddresses#next()} picks the lowest free address in the
 * insert's transaction; a concurrent registration that picked the same one loses on {@code
 * na_peer_active_tunnel_ip} and is retried, in a new transaction, up to {@value #ATTEMPTS} times.
 * The other partial unique indexes are refusals, not races: a duplicate key or name is a 409.
 *
 * <p>Writes are logged at INFO with the caller's subject and the peer's id, never the key.
 */
@ApplicationScoped
public class PeerRegistry {

  private static final Logger LOG = Logger.getLogger(PeerRegistry.class);

  static final int ATTEMPTS = 5;

  static final String DUPLICATE_KEY = "an active peer already holds this publicKey";
  static final String DUPLICATE_NAME = "you already have an active peer of this name";

  /** The code of a 409 for a name, key or address already taken (qits-4229). */
  public static final String TAKEN = "taken";

  /** The code of a hand-over's 409 for a peer that is no ACTIVE enrolled device (qits-4229). */
  public static final String NOT_ENROLLED = "not-enrolled";

  /** The partial unique indexes of V1, by what a violation of each means. */
  private static final Map<String, String> REFUSALS =
      Map.of(
          "na_peer_active_public_key", DUPLICATE_KEY,
          "na_peer_active_owner_name", DUPLICATE_NAME);

  private static final String ADDRESS_INDEX = "na_peer_active_tunnel_ip";

  private static final String NODE_INDEX = "na_peer_active_node";

  @Inject PeerAddresses addresses;

  @Inject QitsEventBus bus;

  @Inject UserNames userNames;

  @Inject PeerChanges changes;

  Clock clock = Clock.systemUTC();

  // --- reads ----------------------------------------------------------------------------------

  /**
   * Peers, newest first, filtered by whichever of {@code kind}, {@code management}, {@code status}
   * and {@code owner} is non-null.
   */
  @Transactional
  public List<NaPeer> list(
      PeerKind kind, PeerManagement management, PeerStatus status, String owner) {
    List<String> where = new ArrayList<>();
    Map<String, Object> params = new java.util.HashMap<>();
    if (kind != null) {
      where.add("kind = :kind");
      params.put("kind", kind);
    }
    if (management != null) {
      where.add("management = :management");
      params.put("management", management);
    }
    if (status != null) {
      where.add("status = :status");
      params.put("status", status);
    }
    if (owner != null) {
      where.add("ownerUserId = :owner");
      params.put("owner", owner);
    }
    Sort newestFirst = Sort.descending("createdAt").and("id", Sort.Direction.Ascending);
    if (where.isEmpty()) {
      return NaPeer.findAll(newestFirst).list();
    }
    return NaPeer.<NaPeer>find(String.join(" and ", where), newestFirst, params).list();
  }

  /** One peer, or a 404. */
  @Transactional
  public NaPeer get(UUID id) {
    NaPeer peer = NaPeer.findById(id);
    if (peer == null) {
      throw NetworkAccessException.notFound("no peer " + id);
    }
    return peer;
  }

  /** Every node, by name. */
  @Transactional
  public List<NaNode> nodes() {
    return NaNode.findAll(Sort.ascending("name").and("targetId")).list();
  }

  /** One node, or a 404. */
  @Transactional
  public NaNode node(UUID targetId) {
    NaNode node = NaNode.findById(targetId);
    if (node == null) {
      throw NetworkAccessException.notFound("no node " + targetId);
    }
    return node;
  }

  /** The node's ACTIVE peer, if it has one. */
  @Transactional
  public Optional<NaPeer> activePeerOf(UUID targetId) {
    return NaPeer.<NaPeer>find(
            "targetId = ?1 and kind = ?2 and status = ?3",
            targetId,
            PeerKind.NODE,
            PeerStatus.ACTIVE)
        .firstResultOptional();
  }

  /** The application whose row wins over every other edge's: the WireGuard gateway (qits-3259). */
  public static final String GATEWAY = "qits-gateway";

  /**
   * The private edge configs and tunnel answers are rendered against: the {@value #GATEWAY} row
   * when the gateway has reported, however old it is, else the most recent report of another edge.
   * Empty until an edge has reported itself.
   */
  @Transactional
  public Optional<NaPrivateEdge> privateEdge() {
    NaPrivateEdge gateway = NaPrivateEdge.findById(GATEWAY);
    if (gateway != null) {
      return Optional.of(gateway);
    }
    return NaPrivateEdge.<NaPrivateEdge>findAll(
            Sort.descending("announcedAt").and("application"))
        .firstResultOptional();
  }

  /** The ACTIVE peers, by id, and their revision. */
  public record ActiveSet(String revision, List<NaPeer> peers) {}

  /**
   * The ACTIVE peers an edge must hold, by id, with their revision: a hash of every field the
   * answer carries, so two reads of the same set give the same revision on any replica.
   */
  @Transactional
  public ActiveSet activeSet() {
    List<NaPeer> peers =
        NaPeer.<NaPeer>find("status", Sort.ascending("id"), PeerStatus.ACTIVE).list();
    java.security.MessageDigest sha256;
    try {
      sha256 = java.security.MessageDigest.getInstance("SHA-256");
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    for (NaPeer peer : peers) {
      String line =
          peer.id + "|" + peer.kind + "|" + peer.name + "|" + peer.publicKey + "|" + peer.tunnelIp + "\n";
      sha256.update(line.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    String revision = java.util.HexFormat.of().formatHex(sha256.digest(), 0, 16);
    return new ActiveSet(revision, peers);
  }

  /**
   * Notes which routed networks a config served to {@code peerId} carried, so {@link
   * PeerConfig#current} can tell whether the peer must import again. Writes only on a change.
   */
  @Transactional
  public void servedConfig(UUID peerId, NaPrivateEdge edge) {
    NaPeer peer = NaPeer.findById(peerId);
    if (peer != null && !java.util.Objects.equals(peer.configRoutedCidrs, edge.routedCidrs)) {
      peer.configRoutedCidrs = edge.routedCidrs;
    }
  }

  // --- writes ---------------------------------------------------------------------------------

  /** {@link #registerDevice(String, String, PeerManagement, String, String)}, managed by hand. */
  public NaPeer registerDevice(String name, String publicKey, String owner, String caller) {
    return registerDevice(name, publicKey, PeerManagement.MANUAL, owner, caller);
  }

  /**
   * Registers a DEVICE peer owned by {@code owner} (the caller's {@code sub}), kept by {@code
   * management}: CLI or MANUAL (400 for PLATFORM, which only a node join makes). 400 for a bad name
   * or key, 409 for a duplicate key, a duplicate name among the owner's ACTIVE peers, or a full pool.
   * Must be called outside a transaction: each attempt runs in its own. The owner's name for the
   * event's {@code ownerName} is asked first, so no lookup runs inside a transaction.
   */
  public NaPeer registerDevice(
      String name, String publicKey, PeerManagement management, String owner, String caller) {
    return registerDevice(name, publicKey, management, owner, caller, false);
  }

  /**
   * {@link #registerDevice(String, String, PeerManagement, String, String)}, marked {@code
   * enrolled} when qits-onboarding registers it for {@code owner} (qits-4229): the same
   * validation, uniqueness, allocation and {@link PeerRegistered}.
   */
  public NaPeer registerDevice(
      String name,
      String publicKey,
      PeerManagement management,
      String owner,
      String caller,
      boolean enrolled) {
    String validName = PeerValidation.name(name);
    String validKey = PeerValidation.publicKey(publicKey);
    if (management == PeerManagement.PLATFORM) {
      throw NetworkAccessException.badRequest("a device is managed by CLI or MANUAL, never PLATFORM");
    }
    String ownerName = userNames.of(owner).orElse(null);
    for (int attempt = 1; ; attempt++) {
      try {
        NaPeer peer =
            QuarkusTransaction.requiringNew()
                .call(
                    () ->
                        insertDevice(
                            validName, validKey, management, owner, ownerName, caller, enrolled));
        LOG.infof(
            "%s %s the device peer %s as %s",
            caller,
            enrolled ? "enrolled" : "registered",
            peer.id,
            peer.tunnelIp);
        return peer;
      } catch (RuntimeException e) {
        String constraint = violatedConstraint(e);
        if (constraint == null) {
          throw e;
        }
        if (REFUSALS.containsKey(constraint)) {
          throw NetworkAccessException.conflict(REFUSALS.get(constraint));
        }
        if (!ADDRESS_INDEX.equals(constraint) || attempt >= ATTEMPTS) {
          throw e;
        }
        LOG.debugf("tunnel address race on attempt %d; retrying", attempt);
      }
    }
  }

  private NaPeer insertDevice(
      String name,
      String publicKey,
      PeerManagement management,
      String owner,
      String ownerName,
      String caller,
      boolean enrolled) {
    if (NaPeer.count("publicKey = ?1 and status = ?2", publicKey, PeerStatus.ACTIVE) > 0) {
      throw NetworkAccessException.conflict(DUPLICATE_KEY);
    }
    if (NaPeer.count(
            "ownerUserId = ?1 and name = ?2 and status = ?3", owner, name, PeerStatus.ACTIVE)
        > 0) {
      throw NetworkAccessException.conflict(DUPLICATE_NAME);
    }
    NaPeer peer = new NaPeer();
    peer.id = Ids.newId();
    peer.kind = PeerKind.DEVICE;
    peer.management = management;
    peer.name = name;
    peer.publicKey = publicKey;
    peer.tunnelIp = addresses.next();
    peer.ownerUserId = owner;
    peer.status = PeerStatus.ACTIVE;
    peer.createdAt = now();
    peer.createdBy = caller;
    peer.enrolled = enrolled;
    peer.persist();
    NaPeer.flush();
    bus.publish(registered(peer, ownerName, null));
    changes.afterCommit();
    return peer;
  }

  /**
   * The qits CLI claims a device it runs (qits-3503): a MANUAL device becomes a CLI connection, so
   * the lists stop asking a person to download its config. Idempotent on a CLI one. 404 for no such
   * peer, 403 for another person's device, 409 for a node or a revoked peer.
   */
  @Transactional
  public NaPeer claim(UUID id, String caller) {
    NaPeer peer = get(id);
    if (peer.kind != PeerKind.DEVICE) {
      throw NetworkAccessException.conflict("only a device can be a CLI connection");
    }
    if (!caller.equals(peer.ownerUserId)) {
      throw NetworkAccessException.forbidden("only the device's owner may claim it");
    }
    if (peer.status != PeerStatus.ACTIVE) {
      throw NetworkAccessException.conflict("the peer is revoked");
    }
    if (peer.management != PeerManagement.CLI) {
      peer.management = PeerManagement.CLI;
      LOG.infof("%s claimed the device peer %s as a CLI connection", caller, peer.id);
    }
    return peer;
  }

  /**
   * Hands an enrolled device to {@code owner} (qits-4229): qits-onboarding enrolled it for one
   * owner, and the person who redeemed the token has since registered at qits-idp. Only an ACTIVE
   * DEVICE with {@code enrolled} qualifies; anything else, an unknown id included, is a 409, so the
   * caller stops retrying. Idempotent on the same owner. A new owner already holding an ACTIVE peer
   * of this name is a 409 too. Publishes no event: the edge's peer set does not carry the owner.
   */
  @Transactional
  public NaPeer handOver(UUID id, String owner, String caller) {
    String validOwner = PeerValidation.owner(owner);
    NaPeer peer = NaPeer.findById(id);
    if (peer == null
        || peer.kind != PeerKind.DEVICE
        || peer.status != PeerStatus.ACTIVE
        || !peer.enrolled) {
      throw new NetworkAccessException(
          NetworkAccessException.Kind.CONFLICT,
          NOT_ENROLLED,
          "only an active device qits-onboarding enrolled can be handed over");
    }
    if (validOwner.equals(peer.ownerUserId)) {
      return peer;
    }
    if (NaPeer.count(
            "ownerUserId = ?1 and name = ?2 and status = ?3 and id <> ?4",
            validOwner,
            peer.name,
            PeerStatus.ACTIVE,
            peer.id)
        > 0) {
      throw new NetworkAccessException(
          NetworkAccessException.Kind.CONFLICT,
          TAKEN,
          "the new owner already has an active peer of this name");
    }
    String previous = peer.ownerUserId;
    peer.ownerUserId = validOwner;
    LOG.infof("%s handed the device peer %s from %s to %s", caller, peer.id, previous, validOwner);
    return peer;
  }

  /**
   * Revokes a peer, by hand ({@code REVOKED}) or for one of the event-driven reasons. Idempotent: a
   * peer already REVOKED is answered unchanged and publishes nothing.
   */
  @Transactional
  public NaPeer revoke(UUID id, String caller, RevokeReason reason) {
    NaPeer peer = get(id);
    if (peer.status == PeerStatus.REVOKED) {
      return peer;
    }
    markRevoked(peer, caller, reason);
    NaPeer.flush();
    bus.publish(revoked(peer));
    changes.afterCommit();
    LOG.infof("%s revoked the peer %s (%s)", caller, peer.id, reason);
    return peer;
  }

  /**
   * A target joins as a node (section 5 of the design): the node row is upserted under {@code
   * name}, and then
   *
   * <ul>
   *   <li>an ACTIVE peer of this node with this very key is answered unchanged — a re-run of the
   *       install line is idempotent;
   *   <li>otherwise the node's ACTIVE peer, if any, is revoked {@code REPLACED} (its {@code
   *       PeerRevoked} published first) and a new NODE peer is registered, keeping the node's last
   *       tunnel address when no ACTIVE peer holds it, else at the lowest free one.
   * </ul>
   *
   * <p>400 for a bad name or key, 409 for a key another ACTIVE peer holds or a full pool. Must be
   * called outside a transaction: each attempt runs in its own, and a concurrent join of the same
   * node or a race for an address is retried.
   */
  public NaPeer joinNode(UUID targetId, String name, String publicKey, String caller) {
    String validName = PeerValidation.name(name);
    String validKey = PeerValidation.publicKey(publicKey);
    for (int attempt = 1; ; attempt++) {
      try {
        NaPeer peer =
            QuarkusTransaction.requiringNew()
                .call(() -> insertNode(targetId, validName, validKey, caller));
        LOG.infof("%s joined the node %s as peer %s at %s", caller, targetId, peer.id, peer.tunnelIp);
        return peer;
      } catch (RuntimeException e) {
        String constraint = violatedConstraint(e);
        if (constraint == null) {
          throw e;
        }
        if ("na_peer_active_public_key".equals(constraint)) {
          throw NetworkAccessException.conflict(DUPLICATE_KEY);
        }
        boolean race = ADDRESS_INDEX.equals(constraint) || NODE_INDEX.equals(constraint);
        if (!race || attempt >= ATTEMPTS) {
          throw e;
        }
        LOG.debugf("node join race on %s, attempt %d; retrying", constraint, attempt);
      }
    }
  }

  private NaPeer insertNode(UUID targetId, String name, String publicKey, String caller) {
    Instant now = now();
    NaNode node = NaNode.findById(targetId);
    if (node == null) {
      node = new NaNode();
      node.targetId = targetId;
      node.createdAt = now;
      node.name = name;
      node.lastJoinedAt = now;
      node.persist();
    } else {
      node.name = name;
      node.lastJoinedAt = now;
      // A join is the node's own proof of life: an admin's repair join brings it back.
      node.deletedAt = null;
    }
    Optional<NaPeer> active = activePeerOf(targetId);
    if (active.isPresent() && active.get().publicKey.equals(publicKey)) {
      return active.get();
    }
    if (NaPeer.count("publicKey = ?1 and status = ?2", publicKey, PeerStatus.ACTIVE) > 0) {
      throw NetworkAccessException.conflict(DUPLICATE_KEY);
    }
    String kept = null;
    if (active.isPresent()) {
      NaPeer old = active.get();
      kept = old.tunnelIp;
      markRevoked(old, caller, RevokeReason.REPLACED);
      NaPeer.flush();
      bus.publish(revoked(old));
      LOG.infof("%s replaced the node %s's peer %s (REPLACED)", caller, targetId, old.id);
    } else {
      kept =
          NaPeer.<NaPeer>find(
                  "targetId = ?1 and kind = ?2",
                  Sort.descending("createdAt").and("id"),
                  targetId,
                  PeerKind.NODE)
              .firstResultOptional()
              .map(previous -> previous.tunnelIp)
              .orElse(null);
    }
    NaPeer peer = new NaPeer();
    peer.id = Ids.newId();
    peer.kind = PeerKind.NODE;
    peer.management = PeerManagement.PLATFORM;
    peer.name = name;
    peer.publicKey = publicKey;
    peer.tunnelIp = keepable(kept) ? kept : addresses.next();
    peer.targetId = targetId;
    peer.status = PeerStatus.ACTIVE;
    peer.createdAt = now;
    peer.createdBy = caller;
    peer.persist();
    NaPeer.flush();
    bus.publish(registered(peer, null, node.name));
    changes.afterCommit();
    return peer;
  }

  /** Whether a node's previous address may be handed to its new peer: in the pool and free. */
  private boolean keepable(String address) {
    return address != null
        && addresses.allocatable(address)
        && NaPeer.count("tunnelIp = ?1 and status = ?2", address, PeerStatus.ACTIVE) == 0;
  }

  /**
   * {@code UserDeleted}: every ACTIVE DEVICE peer {@code owner} holds is revoked {@code
   * USER_DELETED} by {@code by}. Idempotent — a replay finds nothing ACTIVE and publishes nothing.
   *
   * @return how many peers this call revoked
   */
  @Transactional
  public int revokeDevicesOf(String owner, String by) {
    List<NaPeer> peers =
        NaPeer.<NaPeer>find(
                "ownerUserId = ?1 and kind = ?2 and status = ?3",
                Sort.ascending("createdAt").and("id"),
                owner,
                PeerKind.DEVICE,
                PeerStatus.ACTIVE)
            .list();
    for (NaPeer peer : peers) {
      revoke(peer.id, by, RevokeReason.USER_DELETED);
    }
    return peers.size();
  }

  /**
   * {@code TargetDeleted}: the node's ACTIVE peer is revoked {@code NODE_DELETED} by {@code by},
   * and the node is marked deleted (the first deletion's time is kept). A target that never joined
   * has nothing here. Idempotent.
   *
   * @return whether the target is a node of this service
   */
  @Transactional
  public boolean nodeDeleted(UUID targetId, String by) {
    NaNode node = NaNode.findById(targetId);
    if (node == null) {
      return false;
    }
    if (node.deletedAt == null) {
      node.deletedAt = now();
    }
    activePeerOf(targetId).ifPresent(peer -> revoke(peer.id, by, RevokeReason.NODE_DELETED));
    return true;
  }

  // --- the events -----------------------------------------------------------------------------

  /** {@code ownerName} for a DEVICE, {@code targetName} for a NODE; each null on the other kind. */
  private PeerRegistered registered(NaPeer peer, String ownerName, String targetName) {
    return new PeerRegistered(
        Ids.newId(),
        peer.id,
        peer.kind.name(),
        peer.name,
        peer.publicKey,
        peer.tunnelIp,
        peer.kind == PeerKind.DEVICE ? peer.ownerUserId : null,
        peer.kind == PeerKind.NODE ? peer.targetId : null,
        peer.kind == PeerKind.DEVICE ? ownerName : null,
        peer.kind == PeerKind.NODE ? targetName : null,
        peer.createdAt);
  }

  private static PeerRevoked revoked(NaPeer peer) {
    return new PeerRevoked(
        Ids.newId(),
        peer.id,
        peer.kind.name(),
        peer.name,
        peer.publicKey,
        peer.tunnelIp,
        peer.revokeReason.name(),
        peer.revokedAt);
  }

  private void markRevoked(NaPeer peer, String caller, RevokeReason reason) {
    peer.status = PeerStatus.REVOKED;
    peer.revokedAt = now();
    peer.revokedBy = caller;
    peer.revokeReason = reason;
  }

  private Instant now() {
    // Microseconds, which is what timestamptz keeps: the answer and a later read agree.
    return Instant.now(clock).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
  }

  /** The unique index a failure violated, read off the postgres error; null for anything else. */
  static String violatedConstraint(Throwable failure) {
    for (Throwable t = failure; t != null; t = t.getCause()) {
      if (t instanceof org.hibernate.exception.ConstraintViolationException hibernate
          && hibernate.getConstraintName() != null) {
        return hibernate.getConstraintName();
      }
      if (t instanceof SQLException sql && "23505".equals(sql.getSQLState())) {
        String message = String.valueOf(sql.getMessage());
        for (String index : List.of(ADDRESS_INDEX, "na_peer_active_public_key", "na_peer_active_owner_name", "na_peer_active_node")) {
          if (message.contains(index)) {
            return index;
          }
        }
      }
      if (t.getCause() == t) {
        break;
      }
    }
    return null;
  }
}
