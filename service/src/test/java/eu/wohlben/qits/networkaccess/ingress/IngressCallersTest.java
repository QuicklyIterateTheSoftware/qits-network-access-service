package eu.wohlben.qits.networkaccess.ingress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * qits-network-access' callers through the gate (qits-3260), on 8080 (where the edge and the wire
 * alias land) and on 443 (where they land after the cutover), each in the credential form its code
 * sends:
 *
 * <ul>
 *   <li>qits-gateway's peer follower ({@code GET /private-edges/{application}/peers}, a long poll
 *       of up to 30 s): its client-credentials JWT ({@code qits:system}).
 *   <li>qits-bootstrap's host join and qits-system's join ({@code POST /nodes/{targetId}/join}): a
 *       {@code qits:system} JWT, over the wire alias.
 *   <li>A node's install line and qits-node-tunnel ({@code GET /nodes/qits-node-tunnel}, {@code
 *       POST …/join}): the target's registration {@code qits_tok_}.
 *   <li>The system runner ({@code GET /nodes/{targetId}/tunnel}): its target-runner JWT.
 *   <li>The landing app ({@code network-access.operations.ts}): a person's JWT with CORS.
 *   <li>The {@code qits} CLI and its MCP service: a person's JWT, or a {@code qits_tok_}.
 *   <li>A signed-in browser on swagger-ui ({@code api-docs}), with the {@code qits-session} cookie.
 *   <li>The deployer's probe: health, with no credential.
 * </ul>
 *
 * <p>A route's own answer (a 404 for a target that is not there) proves the gate and the role check
 * let the request through: neither is a 401 or a 403.
 */
@QuarkusTest
@TestProfile(DirectIngressProfile.class)
class IngressCallersTest extends IngressCallers {

  private static final String API = "/network-access/api";

  private static void routeAnswered(Answer answer, boolean ssl) {
    assertNotEquals(401, answer.status(), port(ssl) + ": " + answer.text());
    assertNotEquals(403, answer.status(), port(ssl) + ": " + answer.text());
    assertTrue(answer.status() < 500, port(ssl) + ": " + answer.status() + " " + answer.text());
  }

  @Test
  void theGatewaysLongPollPassesTheGate() throws Exception {
    for (boolean ssl : PORTS) {
      Map<String, String> gateway = bearer(jwt("qits:system"));
      Answer first = send(ssl, HttpMethod.GET, API + "/private-edges/qits-gateway/peers", gateway);
      assertEquals(200, first.status(), port(ssl) + ": " + first.text());
      String revision = new JsonObject(first.text()).getValue("revision").toString();
      long started = System.nanoTime();
      Answer waited =
          send(
              ssl,
              HttpMethod.GET,
              API + "/private-edges/qits-gateway/peers?after=" + revision + "&wait=1s",
              gateway);
      assertEquals(200, waited.status(), port(ssl) + ": " + waited.text());
      assertTrue(System.nanoTime() - started >= 900_000_000L, "the route held the request");
    }
  }

  @Test
  void aSystemJoinReachesTheRoute() throws Exception {
    byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
    for (boolean ssl : PORTS) {
      Answer answer =
          send(
              ssl,
              HttpMethod.POST,
              API + "/nodes/" + UUID.randomUUID() + "/join",
              with(bearer(jwt("qits:system")), "Content-Type", "application/json"),
              body);
      routeAnswered(answer, ssl);
    }
  }

  @Test
  void aNodesRegistrationTokenFetchesTheHelper() throws Exception {
    stubIntrospection("qits:target-runner-registration");
    for (boolean ssl : PORTS) {
      Answer answer =
          send(ssl, HttpMethod.GET, API + "/nodes/qits-node-tunnel", bearer("qits_tok_reg-0001"));
      routeAnswered(answer, ssl);
    }
  }

  @Test
  void theSystemRunnerReadsItsTunnelAnswer() throws Exception {
    for (boolean ssl : PORTS) {
      Answer answer =
          send(
              ssl,
              HttpMethod.GET,
              API + "/nodes/" + UUID.randomUUID() + "/tunnel",
              bearer(jwt("qits:target-runner")));
      // The route's own refusal: the runner's subject is no runner of this random target.
      assertEquals(403, answer.status(), port(ssl));
      assertTrue(answer.text().contains("not this target's runner"), answer.text());
    }
  }

  @Test
  void theLandingPageReadsThePeersWithAPersonsJwt() throws Exception {
    for (boolean ssl : PORTS) {
      Answer preflight =
          send(
              ssl,
              HttpMethod.OPTIONS,
              API + "/peers",
              headers(
                  "Origin", LANDING,
                  "Access-Control-Request-Method", "GET",
                  "Access-Control-Request-Headers", "authorization"));
      assertEquals(204, preflight.status(), port(ssl));
      Answer read =
          send(
              ssl,
              HttpMethod.GET,
              API + "/peers",
              with(bearer(jwt("qits:admin")), "Origin", LANDING));
      assertEquals(200, read.status(), port(ssl) + ": " + read.text());
      assertEquals(LANDING, read.headers().get("Access-Control-Allow-Origin"), port(ssl));
    }
  }

  @Test
  void theCliReadsWithACommissionedToken() throws Exception {
    stubIntrospection("qits:agent");
    for (boolean ssl : PORTS) {
      Answer read = send(ssl, HttpMethod.GET, API + "/peers", bearer("qits_tok_agent-0001"));
      assertEquals(200, read.status(), port(ssl) + ": " + read.text());
    }
  }

  @Test
  void aSignedInBrowserReadsSwaggerWithItsCookie() throws Exception {
    stubSession();
    for (boolean ssl : PORTS) {
      Map<String, String> cookie = headers("Cookie", SESSION);
      assertEquals(200, send(ssl, HttpMethod.GET, "/network-access/q/openapi", cookie).status());
      assertEquals(
          200, send(ssl, HttpMethod.GET, "/network-access/q/swagger-ui/", cookie).status());
      assertEquals(401, send(ssl, HttpMethod.GET, API + "/peers", cookie).status(), port(ssl));
    }
  }

  @Test
  void onlyHealthIsAnonymous() throws Exception {
    for (boolean ssl : PORTS) {
      assertEquals(
          200,
          send(ssl, HttpMethod.GET, "/network-access/q/health/ready", Map.of()).status(),
          port(ssl));
      assertEquals(401, send(ssl, HttpMethod.GET, API + "/peers", Map.of()).status(), port(ssl));
      assertEquals(
          401,
          send(ssl, HttpMethod.GET, API + "/nodes/qits-node-tunnel", Map.of()).status(),
          port(ssl));
    }
  }

  @Test
  void aTlsRequestForAnotherNameIs421() throws Exception {
    assertEquals(
        421,
        send(
                true,
                HttpMethod.GET,
                "/network-access/q/health/ready",
                Map.of(),
                null,
                "mirror.qits.example.test")
            .status());
  }
}
