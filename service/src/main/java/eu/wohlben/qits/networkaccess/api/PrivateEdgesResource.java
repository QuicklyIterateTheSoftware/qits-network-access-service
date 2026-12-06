package eu.wohlben.qits.networkaccess.api;

import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.PrivateEdgeReport;
import eu.wohlben.qits.networkaccess.control.NetworkAccessException;
import eu.wohlben.qits.networkaccess.control.PrivateEdges;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.jboss.logging.Logger;

/**
 * The private edges as machines: an edge reports itself here instead of announcing on qits-events
 * (the WireGuard gateway, qits-3259, which takes no qits library). {@code qits:system} only: a
 * report changes every config this service renders.
 */
@Path("/private-edges")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed(Roles.SYSTEM)
public class PrivateEdgesResource {

  private static final Logger LOG = Logger.getLogger(PrivateEdgesResource.class);

  @Inject PrivateEdges edges;

  @Inject SecurityIdentity identity;

  @PUT
  @Path("/{application}")
  @Consumes(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "reportPrivateEdge",
      summary =
          "An edge reports its key, endpoint, tunnel and routed networks; a qits-gateway report"
              + " wins over every other edge")
  @APIResponse(responseCode = "204", description = "Stored, or older than the stored one")
  @APIResponse(responseCode = "400", description = "A field missing or wrong")
  public Response report(
      @PathParam("application") String application, PrivateEdgeReport report) {
    if (report == null) {
      throw NetworkAccessException.badRequest("a report body is required");
    }
    LOG.infof("%s reports the private edge %s", Callers.subject(identity), application);
    edges.report(
        new PrivateEdges.Report(
            application,
            report.publicKey(),
            report.publicAddress(),
            report.listenPort(),
            report.tunnelAddress(),
            report.tunnelCidr(),
            report.dnsAddress(),
            report.mtu(),
            report.domain(),
            report.routedCidrs(),
            report.reportedAt()));
    return Response.noContent().build();
  }
}
