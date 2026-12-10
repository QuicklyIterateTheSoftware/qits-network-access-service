package eu.wohlben.qits.networkaccess.api;

import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.PrivateEdgeDto;
import eu.wohlben.qits.networkaccess.control.NetworkAccessException;
import eu.wohlben.qits.networkaccess.control.PeerRegistry;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** The edge configs are rendered against, as it last reported itself, or 404 until one has. */
@Path("/private-edge")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({
  Roles.ADMIN,
  Roles.ADMIN_AGENT,
  Roles.DESK_ADMIN,
  Roles.DESK,
  Roles.AGENT,
  Roles.SYSTEM
})
public class PrivateEdgeResource {

  @Inject PeerRegistry registry;

  @GET
  @Operation(operationId = "getPrivateEdge", summary = "The edge configs are rendered against")
  @APIResponse(responseCode = "200", description = "The edge")
  @APIResponse(responseCode = "404", description = "No edge has reported itself")
  public PrivateEdgeDto get() {
    return registry
        .privateEdge()
        .map(PrivateEdgeDto::of)
        .orElseThrow(() -> NetworkAccessException.notFound(PeersResource.NO_EDGE));
  }
}
