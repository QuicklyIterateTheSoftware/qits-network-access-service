package eu.wohlben.qits.networkaccess.api;

import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.EdgeDto;
import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.EnrollRequest;
import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.ErrorBody;
import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.HandOverRequest;
import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.PeerDto;
import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.TunnelDto;
import eu.wohlben.qits.networkaccess.control.NetworkAccessException;
import eu.wohlben.qits.networkaccess.control.PeerRegistry;
import eu.wohlben.qits.networkaccess.control.PeerValidation;
import eu.wohlben.qits.networkaccess.entity.NaPeer;
import eu.wohlben.qits.networkaccess.entity.NaPrivateEdge;
import eu.wohlben.qits.networkaccess.entity.PeerManagement;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Locale;
import java.util.UUID;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.jboss.logging.Logger;

/**
 * The enrollment doors (qits-4229), for qits-onboarding only: it registers a device for an owner
 * when a person redeems an onboarding token, and later hands a PERSON token's device to the user
 * who registered with it.
 *
 * <p><b>Who may call.</b> {@code qits:system}, and the caller must be qits-onboarding's own service
 * client ({@code qits.network-access.onboarding-application}, default {@code qits-onboarding}),
 * acting for no one else ({@link ServiceClients}). Any other caller is 403.
 *
 * <p><b>The refusals carry a code</b> ({@code error}): {@code taken} (409) for a name or key in use
 * or a full pool, {@code no-edge} (503) while no edge has reported — try again later, unlike a 409
 * — and {@code not-enrolled} (409) for a hand-over of anything but an ACTIVE enrolled device.
 */
@Path("/enrollments")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@RolesAllowed(Roles.SYSTEM)
public class EnrollmentsResource {

  private static final Logger LOG = Logger.getLogger(EnrollmentsResource.class);

  /** The 403 of every caller but qits-onboarding's own client. */
  static final String ONLY_ONBOARDING = "only qits-onboarding enrolls peers";

  /** The code of the 503 an enrollment answers before any edge reported itself. */
  static final String NO_EDGE = "no-edge";

  @Inject PeerRegistry registry;

  @Inject SecurityIdentity identity;

  /** {@code QITS_ENVIRONMENT}: the prefix of every service client's id. */
  @ConfigProperty(name = "qits.network-access.environment")
  String environment;

  /** The application whose own service client may enroll. */
  @ConfigProperty(name = "qits.network-access.onboarding-application", defaultValue = "qits-onboarding")
  String onboardingApplication;

  @POST
  @Operation(
      operationId = "enrollPeer",
      summary =
          "qits-onboarding registers an ACTIVE device for an owner and gets its tunnel parameters")
  @APIResponse(
      responseCode = "201",
      description = "The new enrolled DEVICE's tunnel parameters, as GET /peers/{id}/tunnel",
      content = @Content(schema = @Schema(implementation = TunnelDto.class)))
  @APIResponse(responseCode = "400", description = "A bad owner, name, public key or management")
  @APIResponse(responseCode = "403", description = "The caller is not qits-onboarding's own client")
  @APIResponse(
      responseCode = "409",
      description = "error taken: a duplicate public key, a duplicate name, or a full address pool",
      content = @Content(schema = @Schema(implementation = ErrorBody.class)))
  @APIResponse(
      responseCode = "503",
      description = "error no-edge: no edge has reported itself",
      content = @Content(schema = @Schema(implementation = ErrorBody.class)))
  public Response enroll(EnrollRequest request) {
    String caller = onboarding();
    if (request == null) {
      throw NetworkAccessException.badRequest(
          "a body {ownerUserId, name, publicKey, management?} is required");
    }
    String owner = PeerValidation.owner(request.ownerUserId());
    PeerValidation.name(request.name());
    PeerValidation.publicKey(request.publicKey());
    PeerManagement management = management(request.management());
    NaPrivateEdge edge =
        registry
            .privateEdge()
            .orElseThrow(
                () ->
                    new NetworkAccessException(
                        NetworkAccessException.Kind.UNAVAILABLE,
                        NO_EDGE,
                        PeersResource.NO_EDGE));
    NaPeer peer;
    try {
      peer =
          registry.registerDevice(
              request.name(), request.publicKey(), management, owner, caller, true);
    } catch (NetworkAccessException refusal) {
      if (refusal.kind() == NetworkAccessException.Kind.CONFLICT) {
        throw refusal.withCode(PeerRegistry.TAKEN);
      }
      throw refusal;
    }
    registry.servedConfig(peer.id, edge);
    return Response.status(Response.Status.CREATED)
        .entity(new TunnelDto(peer.id, peer.tunnelIp, EdgeDto.of(edge)))
        .build();
  }

  @POST
  @Path("/{peerId}/owner")
  @Operation(
      operationId = "handOverPeer",
      summary = "qits-onboarding hands an enrolled device to its new owner")
  @APIResponse(responseCode = "200", description = "The peer, owned by ownerUserId")
  @APIResponse(responseCode = "400", description = "A bad owner")
  @APIResponse(responseCode = "403", description = "The caller is not qits-onboarding's own client")
  @APIResponse(
      responseCode = "409",
      description =
          "error not-enrolled: no ACTIVE device qits-onboarding enrolled; error taken: the new"
              + " owner already has an active peer of this name",
      content = @Content(schema = @Schema(implementation = ErrorBody.class)))
  public PeerDto handOver(@PathParam("peerId") UUID peerId, HandOverRequest request) {
    String caller = onboarding();
    if (request == null) {
      throw NetworkAccessException.badRequest("a body {ownerUserId} is required");
    }
    NaPeer peer = registry.handOver(peerId, request.ownerUserId(), caller);
    return PeerDto.of(peer, registry.privateEdge().orElse(null));
  }

  /** The caller's subject, when it is qits-onboarding's own client; a 403 otherwise. */
  private String onboarding() {
    String caller = Callers.subject(identity);
    if (!ServiceClients.isOwnClient(identity, environment, onboardingApplication)) {
      LOG.warnf("%s may not enroll peers", caller);
      throw NetworkAccessException.forbidden(ONLY_ONBOARDING);
    }
    return caller;
  }

  private static PeerManagement management(String value) {
    if (value == null || value.isBlank()) {
      return PeerManagement.MANUAL;
    }
    PeerManagement management;
    try {
      management = PeerManagement.valueOf(value.trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw NetworkAccessException.badRequest("unknown management " + value);
    }
    if (management == PeerManagement.PLATFORM) {
      throw NetworkAccessException.badRequest(
          "a device is managed by CLI or MANUAL, never PLATFORM");
    }
    return management;
  }
}
