package eu.wohlben.qits.networkaccess.api;

import static io.restassured.RestAssured.given;

import eu.wohlben.qits.networkaccess.stories.access.DeviceAccessIT;
import io.quarkus.test.junit.QuarkusIntegrationTest;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

/**
 * The surface as the <em>packaged artifact</em> serves it. The management page is in
 * qits-landing-app, so this service serves the API and nothing at {@code /}.
 *
 * <p>It runs under {@link DeviceAccessIT}'s profile on purpose: the same launch, the OIDC tenant on
 * against the mock idp, so the 401 is asserted against the shipped validation and not against a
 * process with the gate off.
 */
@QuarkusIntegrationTest
@TestProfile(DeviceAccessIT.PackagedWithMockIdp.class)
public class PackagedSurfaceIT {

  /** The API refuses a call with no bearer. */
  @Test
  public void theApiRefusesACallWithoutABearer() {
    given().when().get("/network-access/api/peers").then().statusCode(401);
  }

  /** A path no route serves is a 404, on the machine prefixes and at the root alike. */
  @Test
  public void anUnknownPathIsA404() {
    given().when().get("/network-access/api/nope").then().statusCode(404);
    given().when().get("/network-access/q/nope").then().statusCode(404);
    given().when().get("/").then().statusCode(404);
    given().when().get("/auth/callback").then().statusCode(404);
  }
}
