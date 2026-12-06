package eu.wohlben.qits.networkaccess.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import eu.wohlben.qits.networkaccess.control.PrivateEdges;
import eu.wohlben.qits.networkaccess.support.Fixtures;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code PUT /private-edges/{application}} (qits-3259): the gateway reports itself, its row wins
 * over every edge's announcement however new, and a bad report is refused naming its fields.
 */
@QuarkusTest
@TestSecurity(user = "dev-qits-gateway", roles = "qits:system")
class PrivateEdgeReportTest {

  static final String API = "/network-access/api";

  static final String GATEWAY_KEY = Fixtures.key(77);

  static final UUID DEVICE = UUID.fromString("2b3c4d5e-6f70-4812-9a3b-4c5d6e7f8091");

  @Inject Fixtures fixtures;

  @Inject PrivateEdges edges;

  @BeforeEach
  void arrange() {
    fixtures.clear();
    Fixtures.recordEvents();
    fixtures.edge();
    fixtures.device(DEVICE, "laptop", Fixtures.key(3), "100.96.0.10", "someone");
  }

  static Map<String, Object> report(String reportedAt) {
    Map<String, Object> body = new HashMap<>();
    body.put("publicKey", GATEWAY_KEY);
    body.put("publicAddress", "46.224.171.34");
    body.put("listenPort", 47812);
    body.put("tunnelAddress", "100.96.0.1");
    body.put("tunnelCidr", "100.96.0.0/24");
    body.put("dnsAddress", "100.96.0.1");
    body.put("mtu", 1380);
    body.put("domain", "wohlben.eu");
    body.put("routedCidrs", List.of("10.231.0.0/20"));
    if (reportedAt != null) {
      body.put("reportedAt", reportedAt);
    }
    return body;
  }

  private void put(String application, Map<String, Object> body, int status) {
    given()
        .contentType(ContentType.JSON)
        .body(body)
        .put(API + "/private-edges/" + application)
        .then()
        .statusCode(status);
  }

  @Test
  void theGatewayRowWinsEvenAfterANewerEdgeAnnouncement() {
    put("qits-gateway", report("2026-12-01T10:00:00Z"), 204);
    // The edge announces later than the gateway reported.
    edges.announce(
        new PrivateEdges.Announcement(
            Fixtures.EDGE_APPLICATION,
            Fixtures.EDGE_PUBLIC_KEY,
            "46.224.171.33",
            47812,
            "100.96.0.1",
            "100.96.0.0/24",
            "100.96.0.1",
            1380,
            "wohlben.eu",
            Instant.parse("2026-12-05T10:00:00Z"),
            UUID.randomUUID()));

    given()
        .get(API + "/private-edge")
        .then()
        .statusCode(200)
        .body("application", equalTo("qits-gateway"))
        .body("publicKey", equalTo(GATEWAY_KEY))
        .body("routedCidrs", equalTo(List.of("10.231.0.0/20")));
    given()
        .get(API + "/peers/" + DEVICE + "/config")
        .then()
        .statusCode(200)
        .body(containsString("PublicKey = " + GATEWAY_KEY))
        .body(containsString("Endpoint = 46.224.171.34:47812"));
    given()
        .get(API + "/peers/" + DEVICE + "/tunnel")
        .then()
        .statusCode(200)
        .body("edge.publicKey", equalTo(GATEWAY_KEY))
        .body("edge.routedCidrs", equalTo(List.of("10.231.0.0/20")));
  }

  @Test
  void withoutAGatewayTheNewestAnnouncementWinsAndNamesNoRoutes() {
    put("qits-edge-other", withoutRoutes(report("2026-12-01T10:00:00Z")), 204);
    given()
        .get(API + "/private-edge")
        .then()
        .statusCode(200)
        .body("application", equalTo("qits-edge-other"))
        .body("routedCidrs", nullValue());
    given().get(API + "/peers/" + DEVICE + "/tunnel").then().body("edge.routedCidrs", nullValue());
  }

  @Test
  void anOlderReportIsKeptOutAndAnEqualOneReplaces() {
    put("qits-gateway", report("2026-12-01T10:00:00Z"), 204);
    Map<String, Object> older = report("2026-11-01T10:00:00Z");
    older.put("publicAddress", "203.0.113.9");
    put("qits-gateway", older, 204);
    given().get(API + "/private-edge").then().body("publicAddress", equalTo("46.224.171.34"));

    Map<String, Object> again = report("2026-12-01T10:00:00Z");
    again.put("publicAddress", "203.0.113.10");
    put("qits-gateway", again, 204);
    given().get(API + "/private-edge").then().body("publicAddress", equalTo("203.0.113.10"));

    // No reportedAt: the call's own time, newer than everything above.
    Map<String, Object> now = report(null);
    now.put("publicAddress", "203.0.113.11");
    put("qits-gateway", now, 204);
    given().get(API + "/private-edge").then().body("publicAddress", equalTo("203.0.113.11"));
  }

  @Test
  void aBadReportIs400NamingItsFields() {
    Map<String, Object> bad = report(null);
    bad.put("listenPort", 0);
    bad.put("dnsAddress", "10.0.0.1");
    bad.remove("publicKey");
    given()
        .contentType(ContentType.JSON)
        .body(bad)
        .put(API + "/private-edges/qits-gateway")
        .then()
        .statusCode(400)
        .body("message", containsString("listenPort"))
        .body("message", containsString("dnsAddress is outside tunnelCidr"))
        .body("message", containsString("publicKey"));

    Map<String, Object> overlap = report(null);
    overlap.put("routedCidrs", List.of("100.96.0.0/16"));
    given()
        .contentType(ContentType.JSON)
        .body(overlap)
        .put(API + "/private-edges/qits-gateway")
        .then()
        .statusCode(400)
        .body("message", containsString("overlaps the tunnel network"));

    Map<String, Object> notNetwork = report(null);
    notNetwork.put("routedCidrs", List.of("10.231.0.1/20"));
    put("qits-gateway", notNetwork, 400);
    put("Not_A_Label", report(null), 400);
    given().contentType(ContentType.JSON).put(API + "/private-edges/qits-gateway").then().statusCode(400);
    // Nothing was stored: the edge's announcement still answers.
    given().get(API + "/private-edge").then().body("application", equalTo(Fixtures.EDGE_APPLICATION));
  }

  @Test
  @TestSecurity(user = "the-admin", roles = "qits:admin")
  void onlyQitsSystemReports() {
    put("qits-gateway", report(null), 403);
  }

  @Test
  @TestSecurity(user = "an-agent", roles = "qits:agent")
  void theAgentIsRefused() {
    put("qits-gateway", report(null), 403);
  }

  private static Map<String, Object> withoutRoutes(Map<String, Object> body) {
    body.remove("routedCidrs");
    return body;
  }
}
