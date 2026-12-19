package eu.wohlben.qits.networkaccess.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.oneOf;

import eu.wohlben.qits.networkaccess.support.Fixtures;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The design page's role matrix, door by door: no door answers an anonymous caller (401), every
 * read admits {@code qits:agent}, the writes (add a device, claim, revoke, join a node) refuse it
 * (403) and admit each role of the write set. The registration token's two doors are in {@code
 * NodeJoinTest}. Each test names exactly one role, so the identity holds that role and nothing else.
 */
@QuarkusTest
class RoleMatrixTest {

  static final String API = "/network-access/api";

  static final UUID PEER = UUID.fromString("3a4b5c6d-7e8f-4a0b-9c1d-2e3f4a5b6c7d");

  static final UUID TARGET = UUID.fromString("8b9c0d1e-2f3a-4b4c-8d5e-6f7a8b9c0d1e");

  /** A target that has not joined: the write set's join of it registers its first peer. */
  static final UUID NEW_TARGET = UUID.fromString("1c2d3e4f-5a6b-4c7d-8e9f-0a1b2c3d4e5f");

  static final String JOIN = API + "/nodes/" + NEW_TARGET + "/join";

  /** Every read door, as method and path. */
  static final List<String[]> READS =
      List.of(
          new String[] {"GET", API + "/peers"},
          new String[] {"GET", API + "/peers/" + PEER},
          new String[] {"GET", API + "/peers/" + PEER + "/config"},
          new String[] {"GET", API + "/peers/" + PEER + "/app-config"},
          new String[] {"GET", API + "/peers/" + PEER + "/tunnel"},
          new String[] {"GET", API + "/nodes"},
          new String[] {"GET", API + "/nodes/" + TARGET},
          new String[] {"GET", API + "/nodes/" + TARGET + "/tunnel"},
          new String[] {"GET", API + "/nodes/qits-node-tunnel"},
          new String[] {"GET", API + "/companion"},
          new String[] {"GET", API + "/private-edge"});

  @Inject Fixtures fixtures;

  @BeforeEach
  void arrange() {
    fixtures.clear();
    Fixtures.recordEvents();
    fixtures.edge();
    fixtures.device(PEER, "laptop", Fixtures.key(2), "100.96.0.10", "someone");
    fixtures.node(TARGET, "node-a", UUID.randomUUID(), Fixtures.key(3), "100.96.0.11");
  }

  @Test
  void noDoorAnswersAnAnonymousCaller() {
    for (String[] door : READS) {
      given().request(door[0], door[1]).then().statusCode(401);
    }
    given()
        .contentType(ContentType.JSON)
        .body(Map.of("name", "x", "publicKey", Fixtures.key(9)))
        .post(API + "/peers")
        .then()
        .statusCode(401);
    given().post(API + "/peers/" + PEER + "/revoke").then().statusCode(401);
    given().post(API + "/peers/" + PEER + "/claim").then().statusCode(401);
    given()
        .contentType(ContentType.JSON)
        .body(Map.of("name", "node-b", "publicKey", Fixtures.key(10)))
        .post(JOIN)
        .then()
        .statusCode(401);
    given()
        .contentType(ContentType.JSON)
        .body(PrivateEdgeReportTest.report(null))
        .put(API + "/private-edges/qits-gateway")
        .then()
        .statusCode(401);
    given().get(API + "/private-edges/qits-gateway/peers").then().statusCode(401);
    given().delete(API + "/private-edges/qits-gateway").then().statusCode(401);
    given()
        .contentType(ContentType.JSON)
        .body(Map.of("ownerUserId", "someone", "name", "x", "publicKey", Fixtures.key(9)))
        .post(API + "/enrollments")
        .then()
        .statusCode(401);
    given()
        .contentType(ContentType.JSON)
        .body(Map.of("ownerUserId", "someone"))
        .post(API + "/enrollments/" + PEER + "/owner")
        .then()
        .statusCode(401);
  }

  @Test
  @TestSecurity(user = "an-agent", roles = "qits:agent")
  void theAgentReadsEveryDoor() {
    for (String[] door : READS) {
      given().request(door[0], door[1]).then().statusCode(200);
    }
  }

  @Test
  @TestSecurity(user = "an-agent", roles = "qits:agent")
  void theAgentIsRefusedEveryWrite() {
    given()
        .contentType(ContentType.JSON)
        .body(Map.of("name", "x", "publicKey", Fixtures.key(9)))
        .post(API + "/peers")
        .then()
        .statusCode(403);
    given().post(API + "/peers/" + PEER + "/revoke").then().statusCode(403);
    given().post(API + "/peers/" + PEER + "/claim").then().statusCode(403);
    given()
        .contentType(ContentType.JSON)
        .body(Map.of("name", "node-b", "publicKey", Fixtures.key(10)))
        .post(JOIN)
        .then()
        .statusCode(403);
    given().delete(API + "/private-edges/qits-edge-private").then().statusCode(403);
    given()
        .contentType(ContentType.JSON)
        .body(Map.of("ownerUserId", "someone", "name", "x", "publicKey", Fixtures.key(9)))
        .post(API + "/enrollments")
        .then()
        .statusCode(403);
  }

  @Test
  @TestSecurity(user = "a-stranger", roles = "qits:something-else")
  void aRoleOutsideBothSetsIsRefusedEverywhere() {
    for (String[] door : READS) {
      given().request(door[0], door[1]).then().statusCode(403);
    }
    given()
        .contentType(ContentType.JSON)
        .body(Map.of("name", "node-b", "publicKey", Fixtures.key(10)))
        .post(JOIN)
        .then()
        .statusCode(403);
  }

  @Test
  @TestSecurity(user = "the-admin", roles = "qits:admin")
  void adminWrites() {
    writes();
  }

  @Test
  @TestSecurity(user = "the-admin-agent", roles = "qits:admin-agent")
  void adminAgentWrites() {
    writes();
  }

  @Test
  @TestSecurity(user = "the-desk-admin", roles = "qits:desk-admin")
  void deskAdminWrites() {
    writes();
  }

  @Test
  @TestSecurity(user = "the-desk", roles = "qits:desk")
  void deskWrites() {
    writes();
  }

  @Test
  @TestSecurity(user = "dev-qits-system", roles = "qits:system")
  void systemWrites() {
    writes();
  }

  private void writes() {
    String own =
        given()
            .contentType(ContentType.JSON)
            .body(Map.of("name", "x", "publicKey", Fixtures.key(9)))
            .post(API + "/peers")
            .then()
            .statusCode(201)
            .extract()
            .path("id");
    // A claim is the owner's: the caller's own device.
    given().post(API + "/peers/" + own + "/claim").then().statusCode(200);
    given().post(API + "/peers/" + PEER + "/revoke").then().statusCode(200);
    // The write set joins without asking qits-system (an operator's repair).
    given()
        .contentType(ContentType.JSON)
        .body(Map.of("name", "node-b", "publicKey", Fixtures.key(10)))
        .post(JOIN)
        .then()
        .statusCode(200);
    // Reads stay open to the write set too.
    given().get(API + "/peers").then().statusCode(not(oneOf(401, 403)));
  }
}
