package eu.wohlben.qits.networkaccess.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.wohlben.qits.networkaccess.control.UserNames;
import eu.wohlben.qits.networkaccess.idp.IdpUserNames;
import eu.wohlben.qits.networkaccess.support.Fixtures;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code GET /private-edges/{application}/peers} (qits-3259): the ACTIVE set and its revision, and
 * the long poll that answers within a second of a change.
 */
@QuarkusTest
@TestSecurity(user = "dev-qits-gateway", roles = "qits:system")
class EdgePeersPollTest {

  static final String API = "/network-access/api";

  static final String PEERS = API + "/private-edges/qits-gateway/peers";

  static final UUID DEVICE = UUID.fromString("3c4d5e6f-7081-4923-8a4b-5c6d7e8f9012");

  static final UUID REVOKED = UUID.fromString("4d5e6f70-8192-4a34-9b5c-6d7e8f901234");

  static final UUID TARGET = UUID.fromString("5e6f7081-92a3-4b45-8c6d-7e8f90123456");

  static final UUID NODE_PEER = UUID.fromString("6f708192-a3b4-4c56-9d7e-8f9012345678");

  @Inject Fixtures fixtures;

  @BeforeEach
  void arrange() {
    fixtures.clear();
    Fixtures.recordEvents();
    QuarkusMock.installMockForType(
        new IdpUserNames() {
          @Override
          public Optional<String> of(String subject) {
            return Optional.empty();
          }
        },
        UserNames.class);
    fixtures.edge();
    fixtures.device(DEVICE, "laptop", Fixtures.key(2), "100.96.0.10", "someone");
    fixtures.device(REVOKED, "old", Fixtures.key(3), "100.96.0.12", "someone");
    fixtures.node(TARGET, "node-a", NODE_PEER, Fixtures.key(4), "100.96.0.11");
    given().post(API + "/peers/" + REVOKED + "/revoke").then().statusCode(200);
  }

  private static JsonPath poll(String query) {
    return given().get(PEERS + query).then().statusCode(200).extract().jsonPath();
  }

  @Test
  void theActiveSetByIdWithAStableRevision() {
    JsonPath first = poll("");
    given()
        .get(PEERS)
        .then()
        .body("peers", hasSize(2))
        .body("peers[0].peerId", equalTo(DEVICE.toString()))
        .body("peers[0].kind", equalTo("DEVICE"))
        .body("peers[0].name", equalTo("laptop"))
        .body("peers[0].publicKey", equalTo(Fixtures.key(2)))
        .body("peers[0].tunnelIp", equalTo("100.96.0.10"))
        .body("peers[1].peerId", equalTo(NODE_PEER.toString()))
        .body("peers[1].kind", equalTo("NODE"));
    assertEquals(first.getString("revision"), poll("").getString("revision"));
    assertEquals(32, first.getString("revision").length());
  }

  @Test
  void anUnchangedSetAnswersTheSameRevisionAfterTheWait() {
    String revision = poll("").getString("revision");
    long start = System.nanoTime();
    JsonPath again = poll("?after=" + revision + "&wait=600ms");
    long tookMs = (System.nanoTime() - start) / 1_000_000;
    assertEquals(revision, again.getString("revision"));
    assertTrue(tookMs >= 550, "answered after " + tookMs + " ms");
  }

  @Test
  void anOldRevisionAnswersAtOnce() {
    long start = System.nanoTime();
    JsonPath answer = poll("?after=not-the-current-one&wait=25s");
    assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 5000);
    assertEquals(2, answer.getList("peers").size());
  }

  @Test
  void aRegistrationReturnsToAWaitingPollWithinASecond() throws Exception {
    String revision = poll("").getString("revision");
    CompletableFuture<long[]> waiting =
        CompletableFuture.supplyAsync(
            () -> {
              JsonPath answer = poll("?after=" + revision + "&wait=25s");
              return new long[] {System.nanoTime(), answer.getList("peers").size()};
            });
    Thread.sleep(400);
    long registered =
        given()
            .contentType(ContentType.JSON)
            .body(Map.of("name", "phone", "publicKey", Fixtures.key(9)))
            .post(API + "/peers")
            .then()
            .statusCode(201)
            .extract()
            .response()
            .time();
    long answeredAt = System.nanoTime();
    long[] answer = waiting.get(5, TimeUnit.SECONDS);
    assertEquals(3, answer[1]);
    long lagMs = (answer[0] - answeredAt) / 1_000_000;
    assertTrue(lagMs < 1000, "the poll answered " + lagMs + " ms after the registration (" + registered + " ms)");
  }

  @Test
  void aRevocationWakesAWaitingPoll() throws Exception {
    String revision = poll("").getString("revision");
    CompletableFuture<JsonPath> waiting =
        CompletableFuture.supplyAsync(() -> poll("?after=" + revision + "&wait=25s"));
    Thread.sleep(300);
    given().post(API + "/peers/" + DEVICE + "/revoke").then().statusCode(200);
    JsonPath answer = waiting.get(2, TimeUnit.SECONDS);
    assertNotEquals(revision, answer.getString("revision"));
    assertEquals(1, answer.getList("peers").size());
  }

  @Test
  void aBadWaitOrApplicationIs400() {
    given().get(PEERS + "?wait=soon").then().statusCode(400);
    given().get(API + "/private-edges/Not_A_Label/peers").then().statusCode(400);
  }

  @Test
  void aLongWaitIsCutToThirtySeconds() {
    assertEquals(Duration.ofSeconds(30), PrivateEdgesResource.waitOf("120s"));
    assertEquals(Duration.ofSeconds(25), PrivateEdgesResource.waitOf("25s"));
    assertEquals(Duration.ofSeconds(25), PrivateEdgesResource.waitOf("25"));
    assertEquals(Duration.ofMillis(500), PrivateEdgesResource.waitOf("500ms"));
    assertEquals(Duration.ZERO, PrivateEdgesResource.waitOf(null));
  }

  @Test
  @TestSecurity(user = "the-admin", roles = "qits:admin")
  void onlyQitsSystemPolls() {
    given().get(PEERS).then().statusCode(403);
  }
}
