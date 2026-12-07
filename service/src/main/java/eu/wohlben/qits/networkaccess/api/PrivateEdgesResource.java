package eu.wohlben.qits.networkaccess.api;

import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.EdgePeerDto;
import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.EdgePeersDto;
import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.PrivateEdgeReport;
import eu.wohlben.qits.networkaccess.control.NetworkAccessException;
import eu.wohlben.qits.networkaccess.control.PeerChanges;
import eu.wohlben.qits.networkaccess.control.PeerRegistry;
import eu.wohlben.qits.networkaccess.control.PeerValidation;
import eu.wohlben.qits.networkaccess.control.PrivateEdges;
import eu.wohlben.qits.auth.WorkloadPrincipal;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jboss.logging.Logger;

/**
 * The private edges as machines (the WireGuard gateway, qits-3259, which takes no qits library): an
 * edge reports itself here instead of announcing on qits-events, and long-polls the peers it must
 * hold instead of consuming {@code PeerRegistered} and {@code PeerRevoked}. {@code qits:system}
 * only: a report changes every config this service renders.
 *
 * <p><b>A report speaks for its own application only.</b> The caller must be that application's
 * own service client: token subject {@code <environment>-<application>}, read with qits-auth-core's
 * {@link WorkloadPrincipal} as {@code application:<application>}. The application comes from the
 * path, so there is no list of clients to configure. Another {@code qits:system} caller, and any
 * exchanged token ({@code act} claim), is 403.
 *
 * <p><b>The delete</b> removes an edge's row: the rollback of the gateway cutover deletes the
 * {@code qits-gateway} row, so configs render with the private edge's key again. {@code qits:admin}
 * and {@code qits:system}.
 */
@Path("/private-edges")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed(Roles.SYSTEM)
public class PrivateEdgesResource {

  private static final Logger LOG = Logger.getLogger(PrivateEdgesResource.class);

  /** The longest a peer poll waits; a longer {@code wait} is cut to it. */
  static final Duration MAX_WAIT = Duration.ofSeconds(30);

  /**
   * How long a waiting poll sleeps between reads at most: a change another replica made, which no
   * signal here announces, is seen within this.
   */
  static final Duration RECHECK = Duration.ofSeconds(1);

  private static final Pattern WAIT = Pattern.compile("([0-9]{1,6})(ms|s)?");

  @Inject PrivateEdges edges;

  @Inject PeerRegistry registry;

  @Inject PeerChanges changes;

  @Inject SecurityIdentity identity;

  /** {@code QITS_ENVIRONMENT}: the prefix of every service client's id. */
  @ConfigProperty(name = "qits.network-access.environment")
  String environment;

  @PUT
  @Path("/{application}")
  @Consumes(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "reportPrivateEdge",
      summary =
          "An edge reports its key, endpoint, tunnel and routed networks; a qits-gateway report"
              + " wins over every other edge")
  @APIResponse(responseCode = "204", description = "Stored")
  @APIResponse(responseCode = "400", description = "A field missing or wrong")
  @APIResponse(
      responseCode = "403",
      description = "The caller is not the application's own service client, or acts for another")
  public Response report(
      @PathParam("application") String application, PrivateEdgeReport report) {
    String caller = Callers.subject(identity);
    if (!reportsForItself(application)) {
      LOG.warnf("%s may not report the private edge %s", caller, application);
      throw NetworkAccessException.forbidden(
          "only the application's own service client reports it");
    }
    if (report == null) {
      throw NetworkAccessException.badRequest("a report body is required");
    }
    LOG.infof("%s reports the private edge %s", caller, application);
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

  @DELETE
  @Path("/{application}")
  @RolesAllowed({Roles.ADMIN, Roles.SYSTEM})
  @Operation(
      operationId = "deletePrivateEdge",
      summary =
          "Delete an edge's row; configs then render against the remaining edge (the rollback of"
              + " the gateway cutover deletes qits-gateway)")
  @APIResponse(responseCode = "204", description = "Deleted")
  @APIResponse(responseCode = "400", description = "The application is not a DNS label")
  @APIResponse(responseCode = "404", description = "No row for this application")
  public Response delete(@PathParam("application") String application) {
    String caller = Callers.subject(identity);
    if (!edges.remove(application)) {
      throw NetworkAccessException.notFound("no private edge " + application);
    }
    LOG.infof("%s deleted the private edge %s", caller, application);
    return Response.noContent().build();
  }

  /** Whether the caller is {@code application}'s own service client, acting for no one else. */
  private boolean reportsForItself(String application) {
    Map<String, Object> claims = new HashMap<>();
    Set<String> groups = new LinkedHashSet<>(identity.getRoles());
    if (identity.getPrincipal() instanceof JsonWebToken jwt) {
      if (jwt.containsClaim("act")) {
        return false;
      }
      for (String name : jwt.getClaimNames()) {
        claims.put(name, jwt.getClaim(name));
      }
      if (jwt.getGroups() != null) {
        groups.addAll(jwt.getGroups());
      }
    }
    claims.putIfAbsent("sub", Callers.subject(identity));
    claims.put("groups", groups);
    return application.equals(WorkloadPrincipal.fromClaims(claims, environment).application());
  }

  @GET
  @Path("/{application}/peers")
  @Operation(
      operationId = "getEdgePeers",
      summary =
          "The ACTIVE peers an edge must hold, and their revision; with after=<revision>, waits up"
              + " to wait (at most 30s) for the set to change")
  @APIResponse(
      responseCode = "200",
      description = "The peers and their revision; the same revision after the wait is no change")
  @APIResponse(responseCode = "400", description = "A bad application or wait")
  public EdgePeersDto peers(
      @PathParam("application") String application,
      @QueryParam("after") String after,
      @QueryParam("wait") String wait)
      throws InterruptedException {
    if (!PeerValidation.isName(application)) {
      throw NetworkAccessException.badRequest("the application is not a DNS label");
    }
    long deadline = System.nanoTime() + waitOf(wait).toNanos();
    while (true) {
      long seen = changes.count();
      PeerRegistry.ActiveSet set = registry.activeSet();
      long left = deadline - System.nanoTime();
      if (after == null || after.isBlank() || !after.equals(set.revision()) || left <= 0) {
        return new EdgePeersDto(
            set.revision(), set.peers().stream().map(EdgePeerDto::of).toList());
      }
      changes.await(seen, Duration.ofNanos(Math.min(left, RECHECK.toNanos())));
    }
  }

  /** {@code 25s}, {@code 500ms} or plain seconds; none is no wait; above {@link #MAX_WAIT} is cut. */
  static Duration waitOf(String wait) {
    if (wait == null || wait.isBlank()) {
      return Duration.ZERO;
    }
    Matcher m = WAIT.matcher(wait.trim());
    if (!m.matches()) {
      throw NetworkAccessException.badRequest("wait must be like 25s or 500ms");
    }
    long value = Long.parseLong(m.group(1));
    Duration asked = "ms".equals(m.group(2)) ? Duration.ofMillis(value) : Duration.ofSeconds(value);
    return asked.compareTo(MAX_WAIT) > 0 ? MAX_WAIT : asked;
  }
}
