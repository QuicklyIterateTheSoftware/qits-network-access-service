package eu.wohlben.qits.networkaccess.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;

import eu.wohlben.qits.networkaccess.support.Fixtures;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Once the gateway routes the overlay (qits-3259), every config and tunnel answer carries it, and
 * {@code configCurrent} names the peers that have not fetched such a config yet.
 */
@QuarkusTest
@TestSecurity(user = "the-admin", roles = "qits:admin")
class ConfigCurrentTest {

  static final String API = "/network-access/api";

  static final UUID DEVICE = UUID.fromString("7a8b9c0d-1e2f-4a3b-8c4d-5e6f7a8b9c0d");

  static final UUID TARGET = UUID.fromString("8b9c0d1e-2f3a-4b4c-9d5e-6f7a8b9c0d1e");

  static final UUID NODE_PEER = UUID.fromString("9c0d1e2f-3a4b-4c5d-8e6f-7a8b9c0d1e2f");

  @Inject Fixtures fixtures;

  @BeforeEach
  void arrange() {
    fixtures.clear();
    Fixtures.recordEvents();
    fixtures.edge();
    fixtures.device(DEVICE, "laptop", Fixtures.key(2), "100.96.0.10", "someone");
    fixtures.node(TARGET, "node-a", NODE_PEER, Fixtures.key(3), "100.96.0.11");
  }

  @Test
  void withoutRoutesEveryConfigIsCurrent() {
    given().get(API + "/peers/" + DEVICE).then().body("configCurrent", equalTo(true));
    given()
        .get(API + "/peers/" + DEVICE + "/config")
        .then()
        .body(containsString("AllowedIPs = 100.96.0.1/32\n"));
    given().get(API + "/peers/" + DEVICE).then().body("configCurrent", equalTo(true));
  }

  @Test
  void eachServedConfigMakesItsPeerCurrent() {
    fixtures.gateway();
    given().get(API + "/peers").then().body("configCurrent", equalTo(List.of(false, false)));
    given().get(API + "/nodes/" + TARGET).then().body("peer.configCurrent", equalTo(false));

    given()
        .get(API + "/peers/" + DEVICE + "/app-config")
        .then()
        .statusCode(200)
        .body(containsString("AllowedIPs = 100.96.0.1/32, 10.231.0.0/20\n"));
    given().get(API + "/peers/" + DEVICE).then().body("configCurrent", equalTo(true));
    given().get(API + "/nodes/" + TARGET).then().body("peer.configCurrent", equalTo(false));

    given()
        .get(API + "/peers/" + NODE_PEER + "/tunnel")
        .then()
        .body("edge.routedCidrs", equalTo(List.of("10.231.0.0/20")));
    given().get(API + "/nodes").then().body("[0].peer.configCurrent", equalTo(true));
  }
}
