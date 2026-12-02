package eu.wohlben.qits.networkaccess.idp;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import java.util.List;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * qits-idp's one door this service calls by REST client: {@code listUserSubjects}, {@code GET
 * /idp/api/user-subjects}, every account's {@code subject} (the {@code sub} of its tokens) and
 * {@code username}. The caller must hold {@code qits:system} (qits-2999): the bearer is this
 * service's own {@code qits} oidc client's ({@code system.SystemBearer}).
 *
 * <p>The address is {@code qits.network-access.idp.url} (scheme, host and port, no path); qits-idp
 * serves its own {@code /idp} segment. The pact row is {@code IdpPactTest.SUBJECTS}, in {@code
 * pacts/qits-network-access-service_qits-idp-service.json}.
 */
@Path("/idp/api")
@RegisterRestClient(configKey = "qits-idp")
public interface IdpUserSubjects {

  /** Hidden: smallrye-openapi would otherwise list this client's route as one this service serves. */
  @GET
  @Path("/user-subjects")
  @Operation(hidden = true)
  @Produces(MediaType.APPLICATION_JSON)
  List<SubjectView> listUserSubjects(@HeaderParam(HttpHeaders.AUTHORIZATION) String authorization);

  /** One account, narrowed to what the lookup reads; anything else qits-idp adds is ignored. */
  @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
  record SubjectView(String subject, String username) {}
}
