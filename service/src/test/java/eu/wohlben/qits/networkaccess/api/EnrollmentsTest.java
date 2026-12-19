package eu.wohlben.qits.networkaccess.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.wohlben.qits.networkaccess.entity.NaPeer;
import eu.wohlben.qits.networkaccess.entity.PeerKind;
import eu.wohlben.qits.networkaccess.entity.PeerManagement;
import eu.wohlben.qits.networkaccess.entity.PeerStatus;
import eu.wohlben.qits.networkaccess.events.PeerRegistered;
import eu.wohlben.qits.eventstream.QitsEvent;
import eu.wohlben.qits.networkaccess.support.Fixtures;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.quarkus.test.security.oidc.Claim;
import io.quarkus.test.security.oidc.OidcSecurity;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The enrollment doors (qits-4229): only qits-onboarding's own service client may call them; an
 * enrollment registers an ACTIVE enrolled DEVICE for the owner it names and answers its tunnel
 * parameters, 409 {@code taken} for a name, key or address in use, 503 {@code no-edge} before any
 * edge reported; a hand-over moves an enrolled device to a new owner, and 409s anything else.
 */
@QuarkusTest
@TestSecurity(user = EnrollmentsTest.ONBOARDING, roles = {"qits:system", "clients/" + EnrollmentsTest.ONBOARDING})
class EnrollmentsTest {

  static final String API = "/network-access/api";

  /** qits-onboarding's own service client in the suite's environment ({@code dev}). */
  static final String ONBOARDING = "dev-qits-onboarding";

  static final String OWNER = "7c1d2e3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f";

  static final String NEW_OWNER = "8d2e3f4a-5b6c-4d7e-9f80-a1b2c3d4e5f6";

  static final UUID DEVICE = UUID.fromString("2b3c4d5e-6f70-4812-9a3b-4c5d6e7f8091");

  static final UUID ENROLLED = UUID.fromString("3c4d5e6f-7081-4923-8b4c-5d6e7f809102");

  @Inject Fixtures fixtures;

  private List<QitsEvent> events;

  @BeforeEach
  void arrange() {
    fixtures.clear();
    events = Fixtures.recordEvents();
    fixtures.edge();
  }

  static Map<String, Object> enrollment(String name, String key) {
    Map<String, Object> body = new HashMap<>();
    body.put("ownerUserId", OWNER);
    body.put("name", name);
    body.put("publicKey", key);
    return body;
  }

  private static ValidatableResponse enroll(Map<String, Object> body) {
    return given().contentType(ContentType.JSON).body(body).post(API + "/enrollments").then();
  }

  private static ValidatableResponse handOver(UUID peer, String owner) {
    Map<String, Object> body = new HashMap<>();
    body.put("ownerUserId", owner);
    return given()
        .contentType(ContentType.JSON)
        .body(body)
        .post(API + "/enrollments/" + peer + "/owner")
        .then();
  }

  private static NaPeer peer(UUID id) {
    return QuarkusTransaction.requiringNew().call(() -> NaPeer.<NaPeer>findById(id));
  }

  // --- the enrollment ---------------------------------------------------------------------------

  @Test
  void anEnrollmentRegistersAnEnrolledDeviceForTheOwnerAndAnswersItsTunnel() {
    String id =
        enroll(enrollment("phone", Fixtures.key(6)))
            .statusCode(201)
            .body("tunnelIp", equalTo("100.96.0.10"))
            .body("edge.publicKey", equalTo(Fixtures.EDGE_PUBLIC_KEY))
            .body("edge.listenPort", equalTo(47812))
            .extract()
            .path("peerId");
    NaPeer peer = peer(UUID.fromString(id));
    assertEquals(PeerKind.DEVICE, peer.kind);
    assertEquals(PeerStatus.ACTIVE, peer.status);
    assertEquals(PeerManagement.MANUAL, peer.management);
    assertEquals(OWNER, peer.ownerUserId);
    assertEquals(ONBOARDING, peer.createdBy);
    assertTrue(peer.enrolled);
    List<PeerRegistered> registered = Fixtures.of(events, PeerRegistered.class);
    assertEquals(1, registered.size());
    assertEquals(OWNER, registered.get(0).ownerUserId());
    // The same answer as the tunnel read.
    given()
        .get(API + "/peers/" + id + "/tunnel")
        .then()
        .statusCode(200)
        .body("tunnelIp", equalTo("100.96.0.10"));
  }

  @Test
  void aCliManagementIsKeptAndPlatformIsRefused() {
    Map<String, Object> cli = enrollment("workstation", Fixtures.key(6));
    cli.put("management", "CLI");
    String id = enroll(cli).statusCode(201).extract().path("peerId");
    assertEquals(PeerManagement.CLI, peer(UUID.fromString(id)).management);

    Map<String, Object> platform = enrollment("server", Fixtures.key(7));
    platform.put("management", "PLATFORM");
    enroll(platform).statusCode(400);
    Map<String, Object> unknown = enrollment("server", Fixtures.key(7));
    unknown.put("management", "SOMETIMES");
    enroll(unknown).statusCode(400);
  }

  @Test
  void aBadOwnerNameOrKeyIs400() {
    Map<String, Object> noOwner = enrollment("phone", Fixtures.key(6));
    noOwner.remove("ownerUserId");
    enroll(noOwner).statusCode(400).body("message", equalTo(
        "ownerUserId must be a user or client id: letters, digits and . _ : @ -, at most 128"));
    Map<String, Object> blankOwner = enrollment("phone", Fixtures.key(6));
    blankOwner.put("ownerUserId", "a b");
    enroll(blankOwner).statusCode(400);
    enroll(enrollment("Not_A_Label", Fixtures.key(6))).statusCode(400);
    enroll(enrollment("phone", "short")).statusCode(400);
    given().contentType(ContentType.JSON).post(API + "/enrollments").then().statusCode(400);
    assertTrue(Fixtures.of(events, PeerRegistered.class).isEmpty());
  }

  @Test
  void aTakenKeyOrNameIs409Taken() {
    fixtures.device(DEVICE, "laptop", Fixtures.key(3), "100.96.0.10", OWNER);
    enroll(enrollment("phone", Fixtures.key(3)))
        .statusCode(409)
        .body("error", equalTo("taken"));
    enroll(enrollment("laptop", Fixtures.key(6)))
        .statusCode(409)
        .body("error", equalTo("taken"));
  }

  @Test
  void aFullPoolIs409Taken() {
    fixtures.fillPool(245, "someone");
    enroll(enrollment("phone", Fixtures.key(6)))
        .statusCode(409)
        .body("error", equalTo("taken"));
  }

  @Test
  void beforeAnyEdgeReportedAnEnrollmentIs503NoEdgeAndRegistersNothing() {
    fixtures.clear();
    enroll(enrollment("phone", Fixtures.key(6)))
        .statusCode(503)
        .body("error", equalTo("no-edge"));
    assertTrue(Fixtures.of(events, PeerRegistered.class).isEmpty());
  }

  @Test
  void anOtherRefusalCarriesNoCode() {
    given()
        .get(API + "/peers/" + UUID.randomUUID())
        .then()
        .statusCode(404)
        .body("$", not(hasKey("error")));
  }

  // --- the hand-over ----------------------------------------------------------------------------

  @Test
  void anEnrolledDeviceIsHandedToItsNewOwner() {
    fixtures.enrolledDevice(ENROLLED, "phone", Fixtures.key(6), "100.96.0.10", OWNER);
    handOver(ENROLLED, NEW_OWNER)
        .statusCode(200)
        .body("id", equalTo(ENROLLED.toString()))
        .body("ownerUserId", equalTo(NEW_OWNER))
        .body("status", equalTo("ACTIVE"));
    assertEquals(NEW_OWNER, peer(ENROLLED).ownerUserId);
    // Idempotent, and no event.
    handOver(ENROLLED, NEW_OWNER).statusCode(200).body("ownerUserId", equalTo(NEW_OWNER));
    assertTrue(events.isEmpty(), "published " + events);
  }

  @Test
  void anythingButAnActiveEnrolledDeviceIs409NotEnrolled() {
    fixtures.device(DEVICE, "laptop", Fixtures.key(3), "100.96.0.10", OWNER);
    handOver(DEVICE, NEW_OWNER).statusCode(409).body("error", equalTo("not-enrolled"));

    fixtures.enrolledDevice(ENROLLED, "phone", Fixtures.key(6), "100.96.0.11", OWNER);
    given().post(API + "/peers/" + ENROLLED + "/revoke").then().statusCode(200);
    handOver(ENROLLED, NEW_OWNER).statusCode(409).body("error", equalTo("not-enrolled"));

    UUID node = UUID.randomUUID();
    fixtures.node(UUID.randomUUID(), "node-a", node, Fixtures.key(4), "100.96.0.12");
    handOver(node, NEW_OWNER).statusCode(409);
    handOver(UUID.randomUUID(), NEW_OWNER).statusCode(409);
    assertEquals(OWNER, peer(DEVICE).ownerUserId);
  }

  @Test
  void aNewOwnerHoldingThatNameIs409TakenAndABadOwner400() {
    fixtures.enrolledDevice(ENROLLED, "phone", Fixtures.key(6), "100.96.0.10", OWNER);
    fixtures.device(DEVICE, "phone", Fixtures.key(3), "100.96.0.11", NEW_OWNER);
    handOver(ENROLLED, NEW_OWNER).statusCode(409).body("error", equalTo("taken"));
    handOver(ENROLLED, " ").statusCode(400);
    handOver(ENROLLED, null).statusCode(400);
    assertEquals(OWNER, peer(ENROLLED).ownerUserId);
  }

  // --- who may call -----------------------------------------------------------------------------

  private void everyDoorRefuses() {
    fixtures.enrolledDevice(ENROLLED, "phone", Fixtures.key(6), "100.96.0.10", OWNER);
    enroll(enrollment("tablet", Fixtures.key(7)))
        .statusCode(403)
        .body("message", equalTo("only qits-onboarding enrolls peers"));
    handOver(ENROLLED, NEW_OWNER)
        .statusCode(403)
        .body("message", equalTo("only qits-onboarding enrolls peers"));
    assertEquals(OWNER, peer(ENROLLED).ownerUserId);
    assertTrue(Fixtures.of(events, PeerRegistered.class).isEmpty());
  }

  @Test
  @TestSecurity(user = "dev-qits-ci", roles = {"qits:system", "clients/dev-qits-ci"})
  void anotherServiceClientIsRefused() {
    everyDoorRefuses();
  }

  @Test
  @TestSecurity(user = ONBOARDING, roles = "qits:system")
  void withoutItsOwnClientGroupTheCallerIsNoServiceClient() {
    everyDoorRefuses();
  }

  @Test
  @TestSecurity(user = ONBOARDING, roles = {"qits:system", "clients/" + ONBOARDING})
  @OidcSecurity(
      claims = {
        @Claim(key = "sub", value = ONBOARDING),
        @Claim(key = "act", value = "{\"sub\":\"dev-qits-ci\"}")
      })
  void anExchangedTokenIsRefused() {
    everyDoorRefuses();
  }

  @Test
  @TestSecurity(user = ONBOARDING, roles = {"qits:system", "clients/" + ONBOARDING})
  @OidcSecurity(claims = @Claim(key = "sub", value = ONBOARDING))
  void qitsOnboardingsOwnTokenEnrolls() {
    enroll(enrollment("phone", Fixtures.key(6))).statusCode(201);
  }

  @Test
  @TestSecurity(user = "the-admin", roles = "qits:admin")
  void onlyQitsSystemIsAdmitted() {
    enroll(enrollment("phone", Fixtures.key(6))).statusCode(403);
    handOver(ENROLLED, NEW_OWNER).statusCode(403);
  }
}
