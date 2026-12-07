package eu.wohlben.qits.networkaccess.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import eu.wohlben.qits.networkaccess.entity.NaPrivateEdge;
import eu.wohlben.qits.networkaccess.support.Fixtures;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code DELETE /private-edges/{application}} (qits-3259): the rollback of the gateway cutover
 * deletes the gateway's row, and configs render with the private edge's key again. Only {@code
 * qits:admin} and {@code qits:system} may.
 */
@QuarkusTest
class PrivateEdgeDeleteTest {

  static final String API = "/network-access/api";

  static final UUID DEVICE = UUID.fromString("4d5e6f70-8192-4a3b-9c4d-5e6f70819203");

  @Inject Fixtures fixtures;

  @BeforeEach
  void arrange() {
    fixtures.clear();
    Fixtures.recordEvents();
    fixtures.edge();
    fixtures.gateway();
    fixtures.device(DEVICE, "laptop", Fixtures.key(3), "100.96.0.10", "someone");
  }

  @Test
  @TestSecurity(user = "the-admin", roles = "qits:admin")
  void deletingTheGatewayRendersConfigsWithTheEdgesKeyAgain() {
    given()
        .get(API + "/peers/" + DEVICE + "/config")
        .then()
        .body(containsString("PublicKey = " + Fixtures.GATEWAY_PUBLIC_KEY));

    given().delete(API + "/private-edges/qits-gateway").then().statusCode(204);

    given()
        .get(API + "/private-edge")
        .then()
        .statusCode(200)
        .body("application", equalTo(Fixtures.EDGE_APPLICATION))
        .body("routedCidrs", nullValue());
    given()
        .get(API + "/peers/" + DEVICE + "/config")
        .then()
        .statusCode(200)
        .body(containsString("PublicKey = " + Fixtures.EDGE_PUBLIC_KEY))
        .body(not(containsString("10.231.0.0/20")));
    given().get(API + "/peers/" + DEVICE + "/tunnel").then().body("edge.publicKey", equalTo(Fixtures.EDGE_PUBLIC_KEY));
    assertNotNull(
        QuarkusTransaction.requiringNew()
            .call(() -> NaPrivateEdge.findById(Fixtures.EDGE_APPLICATION)));
  }

  @Test
  @TestSecurity(user = "dev-qits-system", roles = "qits:system")
  void systemDeletesAndASecondDeleteIs404() {
    given().delete(API + "/private-edges/qits-gateway").then().statusCode(204);
    given()
        .delete(API + "/private-edges/qits-gateway")
        .then()
        .statusCode(404)
        .body("message", equalTo("no private edge qits-gateway"));
  }

  @Test
  @TestSecurity(user = "the-admin", roles = "qits:admin")
  void aBadApplicationIs400() {
    given().delete(API + "/private-edges/Not_A_Label").then().statusCode(400);
  }

  @Test
  @TestSecurity(user = "the-admin-agent", roles = "qits:admin-agent")
  void theAdminAgentIsRefused() {
    refused();
  }

  @Test
  @TestSecurity(user = "the-desk-admin", roles = "qits:desk-admin")
  void theDeskAdminIsRefused() {
    refused();
  }

  @Test
  @TestSecurity(user = "the-desk", roles = "qits:desk")
  void theDeskIsRefused() {
    refused();
  }

  private void refused() {
    given().delete(API + "/private-edges/qits-gateway").then().statusCode(403);
    given().get(API + "/private-edge").then().body("application", equalTo("qits-gateway"));
  }
}
