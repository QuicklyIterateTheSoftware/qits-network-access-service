package eu.wohlben.qits.networkaccess.contracts.consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import eu.wohlben.qits.networkaccess.idp.IdpUserNames;
import eu.wohlben.qits.networkaccess.idp.IdpUserSubjects;
import eu.wohlben.qits.networkaccess.system.SystemBearer;
import io.quarkus.rest.client.reactive.QuarkusRestClientBuilder;
import io.quarkus.test.junit.QuarkusTest;
import java.net.URI;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * <b>The people's names</b> (qits-2958): {@link IdpPactTest#SUBJECTS}, {@code GET
 * /idp/api/user-subjects} with this service's own {@code qits:system} bearer, driven through the
 * real {@link IdpUserNames} over the real generated {@link IdpUserSubjects} client against a pact
 * mock server. The recorded person's subject resolves to the recorded username.
 *
 * <p>The row and the pact file live in {@link IdpPactTest}. {@code @QuarkusTest} because the
 * reactive REST client is built only inside a running application.
 */
@QuarkusTest
class IdpUserSubjectsPactTest {

  @Test
  void aDevicesOwnerIsNamedByTheirUsername() {
    IdpPactTest.PACT.run(
        IdpPactTest.SUBJECTS,
        (url, recorded) -> {
          JsonNode person =
              IdpPactTest.IDP
                  .json(IdpPactTest.SUBJECTS.state(), IdpPactTest.SUBJECTS.operationId())
                  .get(0);
          IdpUserSubjects client =
              QuarkusRestClientBuilder.newBuilder()
                  .baseUri(URI.create(url))
                  .build(IdpUserSubjects.class);
          String authorization = recorded.params().get("authorization");
          IdpUserNames names =
              IdpUserNames.over(client, bearer(authorization), Clock.systemUTC());
          assertEquals(
              Optional.of(person.path("username").asText()),
              names.of(person.path("subject").asText()));
        });
  }

  private static SystemBearer bearer(String authorization) {
    return new SystemBearer() {
      @Override
      public Optional<String> authorization() {
        return Optional.of(authorization);
      }
    };
  }
}
