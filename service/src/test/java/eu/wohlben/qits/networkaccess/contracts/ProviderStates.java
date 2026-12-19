package eu.wohlben.qits.networkaccess.contracts;

import eu.wohlben.qits.networkaccess.support.Fixtures;
import io.quarkus.security.runtime.QuarkusPrincipal;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * <b>qits-network-access's provider states</b>: each one clears the store, stages what one consumer
 * situation needs and hands back its parameters. Two callers: {@link GoldenMasterRecordingTest}
 * runs a state before each operation that names it, and {@link ConsumerPactVerificationTest}'s
 * {@code @State} methods delegate here.
 *
 * <p>Every state starts from an empty store, so applying it twice is the same state, and the ids
 * it stages are fixed — the recording freezes them anyway ({@link Freezer}), but a fixed id keeps a
 * failing diff readable.
 */
@ApplicationScoped
public class ProviderStates {

  public static final String AN_ANNOUNCED_PRIVATE_EDGE = "an announced private edge";

  public static final String A_DEVICE_PEER = "a device peer behind an announced private edge";

  public static final String A_JOINED_NODE = "a joined node";

  public static final String A_DEVICE_PEER_BEHIND_THE_GATEWAY =
      "a device peer behind a gateway that routes the overlay";

  public static final String A_TARGET_TO_JOIN = "a target to join behind an announced private edge";

  /**
   * The same store as {@link #AN_ANNOUNCED_PRIVATE_EDGE}, for the qits CLI's registration of its
   * companion as a CLI connection (qits-3503): a state of its own, so its {@code createPeer} is
   * recorded with {@code management} beside the page's, which sends none.
   */
  public static final String A_WORKSTATION_TO_CONNECT =
      "a workstation to connect behind an announced private edge";

  /**
   * qits-onboarding's first call for a redeemed token (qits-4229): no peers yet behind the
   * announced edge, so an enrollment registers a device at the lowest free address.
   */
  public static final String A_DEVICE_TO_ENROLL = "a device to enroll behind an announced private edge";

  /**
   * A device qits-onboarding enrolled for {@code ENROLLED_OWNER}, ACTIVE at 100.96.0.10 (qits-4229):
   * it can be handed to the person who registered, and its name and key are taken.
   */
  public static final String AN_ENROLLED_DEVICE =
      "an enrolled device peer behind an announced private edge";

  /** No edge has reported itself: an enrollment is 503 {@code no-edge}, a retry later succeeds. */
  public static final String NO_EDGE_YET = "no private edge has reported itself";

  /**
   * The store of {@link #AN_ENROLLED_DEVICE}, asked by a service client other than qits-onboarding:
   * every enrollment door refuses it 403. A state of its own, so its refusals are recorded beside
   * qits-onboarding's answers.
   */
  public static final String AN_ENROLLED_DEVICE_FOR_ANOTHER_CLIENT =
      "an enrolled device peer asked about by a service client other than qits-onboarding";

  /** qits-onboarding's application: the one caller of the enrollment doors (qits-4229). */
  public static final String ONBOARDING = "qits-onboarding";

  /** A service client other than qits-onboarding's: refused by the enrollment doors. */
  public static final String ANOTHER_CLIENT = "qits-ci";

  /** The enrolled device's owner at enrollment: the person who minted the token. */
  public static final String ENROLLED_OWNER = "7c1d2e3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f";

  /** The person a hand-over names: the user who registered with the token. */
  public static final String NEW_OWNER = "8d2e3f4a-5b6c-4d7e-9f80-a1b2c3d4e5f6";

  static final UUID ENROLLED_PEER = UUID.fromString("5b4a3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d");

  /** Who the recordings call as, and who owns the staged device: the operator's own {@code sub}. */
  public static final String OPERATOR = "operator";

  static final UUID DEVICE_PEER = UUID.fromString("0e6b4f39-6f0e-4a55-9a1e-0c3a1e7c2a11");

  static final UUID NODE_TARGET = UUID.fromString("4f2d9c71-8a3e-4b5f-9d6c-7e8f9a0b1c2d");

  static final UUID JOINING_TARGET = UUID.fromString("6e5d4c3b-2a19-4f8e-b7d6-c5b4a3928170");

  static final UUID NODE_PEER = UUID.fromString("9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");

  /** The gateway's application: its report and peer poll are recorded as its own client. */
  public static final String GATEWAY = "qits-gateway";

  /**
   * {@code application}'s own service client in the suite's environment ({@code dev}): subject
   * {@code dev-<application>}, groups {@code qits:system} and {@code clients/<subject>}. Only that
   * caller may report the application's edge.
   */
  public static SecurityIdentity serviceClient(String application) {
    String subject = "dev-" + application;
    return QuarkusSecurityIdentity.builder()
        .setPrincipal(new QuarkusPrincipal(subject))
        .addRole("qits:system")
        .addRole("clients/" + subject)
        .build();
  }

  /** What a state hands back: its parameters, keys sorted, and no unique tokens. */
  public record Setup(Map<String, String> params) {
    public List<String> uniqueTokens() {
      return List.of();
    }
  }

  private final Map<String, Supplier<Setup>> states = new LinkedHashMap<>();

  @Inject Fixtures fixtures;

  public ProviderStates() {
    states.put(AN_ANNOUNCED_PRIVATE_EDGE, this::anAnnouncedPrivateEdge);
    states.put(A_DEVICE_PEER, this::aDevicePeer);
    states.put(A_JOINED_NODE, this::aJoinedNode);
    states.put(A_TARGET_TO_JOIN, this::aTargetToJoin);
    states.put(A_DEVICE_PEER_BEHIND_THE_GATEWAY, this::aDevicePeerBehindTheGateway);
    states.put(A_WORKSTATION_TO_CONNECT, this::anAnnouncedPrivateEdge);
    states.put(A_DEVICE_TO_ENROLL, this::aDeviceToEnroll);
    states.put(AN_ENROLLED_DEVICE, this::anEnrolledDevice);
    states.put(NO_EDGE_YET, this::noEdgeYet);
    states.put(AN_ENROLLED_DEVICE_FOR_ANOTHER_CLIENT, this::anEnrolledDevice);
  }

  public Set<String> names() {
    return Collections.unmodifiableSet(states.keySet());
  }

  public Setup setUp(String state) {
    Supplier<Setup> setup = states.get(state);
    if (setup == null) {
      throw new IllegalArgumentException(
          "No provider state '" + state + "' — this provider answers for " + states.keySet());
    }
    return setup.get();
  }

  public Map<String, String> params(String state) {
    return setUp(state).params();
  }

  /** The state's slug: lower-cased, every run of non-alphanumerics replaced by {@code -}. */
  public static String slug(String state) {
    return state.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
  }

  // --- the states ------------------------------------------------------------------------------

  /** No peers yet, and the private edge has announced itself: a device can be added. */
  private Setup anAnnouncedPrivateEdge() {
    fixtures.clear();
    fixtures.edge();
    Map<String, String> params = new TreeMap<>();
    params.put("publicKey", Fixtures.key(2));
    return new Setup(Collections.unmodifiableMap(params));
  }

  /** The operator's ACTIVE device at 100.96.0.10, behind the announced edge. */
  private Setup aDevicePeer() {
    fixtures.clear();
    fixtures.edge();
    fixtures.device(DEVICE_PEER, "laptop", Fixtures.key(3), "100.96.0.10", OPERATOR);
    Map<String, String> params = new TreeMap<>();
    params.put("peerId", DEVICE_PEER.toString());
    return new Setup(Collections.unmodifiableMap(params));
  }

  /** A target that joined as a node, with its ACTIVE NODE peer at 100.96.0.11. */
  private Setup aJoinedNode() {
    fixtures.clear();
    fixtures.edge();
    fixtures.node(NODE_TARGET, "node-a", NODE_PEER, Fixtures.key(4), "100.96.0.11");
    Map<String, String> params = new TreeMap<>();
    params.put("peerId", NODE_PEER.toString());
    params.put("targetId", NODE_TARGET.toString());
    return new Setup(Collections.unmodifiableMap(params));
  }

  /**
   * The target {@code targetId} has not joined yet, behind the announced edge: its join registers
   * its first NODE peer at the lowest free address.
   */
  private Setup aTargetToJoin() {
    fixtures.clear();
    fixtures.edge();
    Map<String, String> params = new TreeMap<>();
    params.put("targetId", JOINING_TARGET.toString());
    return new Setup(Collections.unmodifiableMap(params));
  }

  /**
   * The operator's ACTIVE device at 100.96.0.10, with the gateway's report routing {@code
   * 10.231.0.0/20} beside the edge's announcement (qits-3259). The device has not fetched a config
   * since, so its config is not current.
   */
  private Setup aDevicePeerBehindTheGateway() {
    fixtures.clear();
    fixtures.edge();
    fixtures.gateway();
    fixtures.device(DEVICE_PEER, "laptop", Fixtures.key(3), "100.96.0.10", OPERATOR);
    Map<String, String> params = new TreeMap<>();
    params.put("peerId", DEVICE_PEER.toString());
    return new Setup(Collections.unmodifiableMap(params));
  }

  /** The edge has reported and holds no peers; {@code ownerUserId} is the device's owner-to-be. */
  private Setup aDeviceToEnroll() {
    fixtures.clear();
    fixtures.edge();
    Map<String, String> params = new TreeMap<>();
    params.put("ownerUserId", ENROLLED_OWNER);
    params.put("publicKey", Fixtures.key(6));
    return new Setup(Collections.unmodifiableMap(params));
  }

  /** The enrolled device {@code peerId} named {@code phone}, owned by {@code ownerUserId}. */
  private Setup anEnrolledDevice() {
    fixtures.clear();
    fixtures.edge();
    fixtures.enrolledDevice(ENROLLED_PEER, "phone", Fixtures.key(6), "100.96.0.10", ENROLLED_OWNER);
    Map<String, String> params = new TreeMap<>();
    params.put("ownerUserId", ENROLLED_OWNER);
    params.put("peerId", ENROLLED_PEER.toString());
    params.put("publicKey", Fixtures.key(6));
    return new Setup(Collections.unmodifiableMap(params));
  }

  /** An empty store: no edge, no peers. */
  private Setup noEdgeYet() {
    fixtures.clear();
    Map<String, String> params = new TreeMap<>();
    params.put("ownerUserId", ENROLLED_OWNER);
    params.put("publicKey", Fixtures.key(6));
    return new Setup(Collections.unmodifiableMap(params));
  }
}
