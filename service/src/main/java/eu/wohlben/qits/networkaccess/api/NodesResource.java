package eu.wohlben.qits.networkaccess.api;

import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.EdgeDto;
import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.JoinNodeRequest;
import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.NodeDto;
import eu.wohlben.qits.networkaccess.api.NetworkAccessWire.TunnelDto;
import eu.wohlben.qits.networkaccess.control.NetworkAccessException;
import eu.wohlben.qits.networkaccess.control.PeerRegistry;
import eu.wohlben.qits.networkaccess.control.PeerValidation;
import eu.wohlben.qits.networkaccess.entity.NaNode;
import eu.wohlben.qits.networkaccess.entity.NaPeer;
import eu.wohlben.qits.networkaccess.entity.NaPrivateEdge;
import eu.wohlben.qits.networkaccess.system.RegistrationCheck;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Request;
import jakarta.ws.rs.core.Response;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.jboss.logging.Logger;

/**
 * The nodes: the ones that joined the tunnel, each with its ACTIVE peer; the join itself; and the
 * helper binary a node's install line downloads to make it (section 5 of the design).
 *
 * <p><b>The join</b> admits two kinds of caller. A node's registration token ({@code
 * qits:target-runner-registration}) is checked against qits-system ({@link RegistrationCheck}):
 * only the token of THIS target may join it, and qits-system's target name is the node's name. The
 * write set skips the check — an operator's repair — and names the node by the body.
 *
 * <p><b>The helper</b> answers with its SHA-256 as the {@code ETag} and this service's version in
 * {@value #VERSION_HEADER}, and a matching {@code If-None-Match} with 304 (qits-2385). A joined
 * node's system runner asks with its own bearer ({@code qits:target-runner}) every few minutes,
 * naming the digest of the binary its host runs, and installs the answer when it differs.
 *
 * <p><b>The tunnel answer</b> ({@code GET /nodes/{targetId}/tunnel}) admits the read set, this
 * target's registration token (checked as the join), and this target's system runner: a {@code
 * qits:target-runner} bearer whose idp claims name this target, {@code context_kind} {@value
 * #RUNNER_KIND} and {@code context_id} the target's id. qits-idp states both on every token of a
 * commissioned client; a token without {@code context_id}, or acting for another ({@code act}), is
 * 403.
 */
@Path("/nodes")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({
  Roles.ADMIN,
  Roles.ADMIN_AGENT,
  Roles.DESK_ADMIN,
  Roles.DESK,
  Roles.AGENT,
  Roles.SYSTEM
})
public class NodesResource {

  private static final Logger LOG = Logger.getLogger(NodesResource.class);

  @Inject PeerRegistry registry;

  @Inject RegistrationCheck registrations;

  @Inject SecurityIdentity identity;

  /** The response header that names this service's version beside the helper's digest. */
  public static final String VERSION_HEADER = "X-Qits-Version";

  /** Where the image keeps the static {@code qits-node-tunnel} built from {@code access-client/}. */
  @ConfigProperty(name = "qits.network-access.node-tunnel.path")
  String nodeTunnel;

  /** The pom version, which a release stamps with the released calver. */
  @ConfigProperty(name = "quarkus.application.version")
  String version;

  /** The helper's SHA-256, read once: the image's file never changes under a running process. */
  private volatile String nodeTunnelDigest;

  @GET
  @Operation(operationId = "getNodes", summary = "The joined nodes, with their active peers")
  @APIResponse(responseCode = "200", description = "The nodes, by name")
  public List<NodeDto> list() {
    NaPrivateEdge edge = registry.privateEdge().orElse(null);
    return registry.nodes().stream().map(node -> dto(node, edge)).toList();
  }

  @GET
  @Path("/{targetId}")
  @Operation(operationId = "getNode", summary = "One joined node, with its active peer")
  @APIResponse(responseCode = "200", description = "The node")
  @APIResponse(responseCode = "404", description = "No such node")
  public NodeDto get(@PathParam("targetId") UUID targetId) {
    return dto(registry.node(targetId), registry.privateEdge().orElse(null));
  }

  @POST
  @Path("/{targetId}/join")
  @Consumes(MediaType.APPLICATION_JSON)
  @RolesAllowed({
    Roles.ADMIN,
    Roles.ADMIN_AGENT,
    Roles.DESK_ADMIN,
    Roles.DESK,
    Roles.SYSTEM,
    Roles.TARGET_RUNNER_REGISTRATION
  })
  @Operation(
      operationId = "joinNode",
      summary =
          "Join a qits-system target as a node: register its peer, or answer the one it has under"
              + " this key")
  @APIResponse(responseCode = "200", description = "The node's tunnel parameters")
  @APIResponse(responseCode = "400", description = "A bad name or public key")
  @APIResponse(
      responseCode = "403",
      description = "A registration token that is not this target's")
  @APIResponse(
      responseCode = "409",
      description =
          "No private edge has announced itself, a key another active peer holds, or a full pool")
  @APIResponse(responseCode = "503", description = "qits-system could not be asked")
  public TunnelDto join(@PathParam("targetId") UUID targetId, JoinNodeRequest request) {
    if (request == null) {
      throw NetworkAccessException.badRequest("a body {name, publicKey} is required");
    }
    String caller = Callers.subject(identity);
    String name = request.name();
    if (Roles.WRITE.stream().noneMatch(identity::hasRole)) {
      String targetName = registrations.targetName(targetId, caller);
      // qits-system's name for the target is the node's, when it is a DNS label (its own rule
      // allows a 64th character and a trailing dash, which a peer name does not).
      if (PeerValidation.isName(targetName)) {
        name = targetName;
      }
    } else {
      LOG.infof("%s joins the node %s without a registration check (write set)", caller, targetId);
    }
    // Refused before anything is written: a node joined behind no edge could not use the answer.
    NaPrivateEdge edge =
        registry.privateEdge().orElseThrow(() -> NetworkAccessException.conflict(PeersResource.NO_EDGE));
    NaPeer peer = registry.joinNode(targetId, name, request.publicKey(), caller);
    registry.servedConfig(peer.id, edge);
    return new TunnelDto(peer.id, peer.tunnelIp, EdgeDto.of(edge));
  }

  @GET
  @Path("/{targetId}/tunnel")
  @RolesAllowed({
    Roles.ADMIN,
    Roles.ADMIN_AGENT,
    Roles.DESK_ADMIN,
    Roles.DESK,
    Roles.AGENT,
    Roles.SYSTEM,
    Roles.TARGET_RUNNER_REGISTRATION,
    Roles.TARGET_RUNNER
  })
  @Operation(
      operationId = "getNodeTunnelAnswer",
      summary =
          "The node's tunnel parameters, as its join answered them, for its tunnel.json to follow")
  @APIResponse(responseCode = "200", description = "The tunnel parameters")
  @APIResponse(
      responseCode = "403",
      description = "A registration token or a runner's bearer that is not this target's")
  @APIResponse(responseCode = "404", description = "No such node, or it has no active peer")
  @APIResponse(responseCode = "409", description = "No private edge has announced itself")
  @APIResponse(responseCode = "503", description = "qits-system could not be asked")
  public TunnelDto tunnel(@PathParam("targetId") UUID targetId) {
    if (READ.stream().noneMatch(identity::hasRole)) {
      if (identity.hasRole(Roles.TARGET_RUNNER_REGISTRATION)) {
        // The same check as the join: only this target's token reads its answer.
        registrations.targetName(targetId, Callers.subject(identity));
      } else if (!isRunnerOf(targetId)) {
        LOG.warnf(
            "%s may not read node %s's tunnel answer: its token names another target, or none",
            Callers.subject(identity), targetId);
        throw NetworkAccessException.forbidden(RUNNER_REFUSED);
      }
    }
    registry.node(targetId);
    NaPeer peer =
        registry
            .activePeerOf(targetId)
            .orElseThrow(() -> NetworkAccessException.notFound("node " + targetId + " has no active peer"));
    NaPrivateEdge edge =
        registry.privateEdge().orElseThrow(() -> NetworkAccessException.conflict(PeersResource.NO_EDGE));
    registry.servedConfig(peer.id, edge);
    return new TunnelDto(peer.id, peer.tunnelIp, EdgeDto.of(edge));
  }

  /** The idp's {@code context_kind} of a target's system runner client (qits-system). */
  static final String RUNNER_KIND = "target-runner";

  static final String RUNNER_REFUSED = "not this target's runner";

  /**
   * Whether the caller is {@code targetId}'s own system runner, by its idp claims: {@code
   * context_kind} {@value #RUNNER_KIND} and {@code context_id} the target's id, acting for no one.
   */
  private boolean isRunnerOf(UUID targetId) {
    if (!identity.hasRole(Roles.TARGET_RUNNER)
        || !(identity.getPrincipal() instanceof JsonWebToken jwt)
        || jwt.containsClaim("act")) {
      return false;
    }
    return RUNNER_KIND.equals(claim(jwt, "context_kind"))
        && targetId.toString().equals(claim(jwt, "context_id"));
  }

  private static String claim(JsonWebToken jwt, String name) {
    Object value = jwt.getClaim(name);
    if (value instanceof jakarta.json.JsonString json) {
      return json.getString();
    }
    return value == null ? null : value.toString();
  }

  /** The read set: callers that read every node anyway, so no target check applies. */
  private static final java.util.Set<String> READ =
      java.util.Set.of(
          Roles.ADMIN, Roles.ADMIN_AGENT, Roles.DESK_ADMIN, Roles.DESK, Roles.AGENT, Roles.SYSTEM);

  @GET
  @Path("/qits-node-tunnel")
  @Produces(MediaType.APPLICATION_OCTET_STREAM)
  @RolesAllowed({
    Roles.ADMIN,
    Roles.ADMIN_AGENT,
    Roles.DESK_ADMIN,
    Roles.DESK,
    Roles.AGENT,
    Roles.SYSTEM,
    Roles.TARGET_RUNNER_REGISTRATION,
    Roles.TARGET_RUNNER
  })
  @Operation(
      operationId = "getNodeTunnel",
      summary =
          "The static qits-node-tunnel helper a node's install line runs to join, and its system"
              + " runner keeps current")
  @APIResponse(
      responseCode = "200",
      description = "The binary; its SHA-256 is the ETag, this service's version is X-Qits-Version")
  @APIResponse(responseCode = "304", description = "The If-None-Match digest is the served one")
  @APIResponse(responseCode = "404", description = "This image carries no helper")
  public Response nodeTunnel(@Context Request request) {
    File binary = new File(nodeTunnel);
    if (!binary.isFile()) {
      throw NetworkAccessException.notFound("this image carries no qits-node-tunnel");
    }
    EntityTag tag = new EntityTag(digest(binary));
    Response.ResponseBuilder unchanged = request.evaluatePreconditions(tag);
    if (unchanged != null) {
      return unchanged.header(VERSION_HEADER, version).build();
    }
    return Response.ok(binary, MediaType.APPLICATION_OCTET_STREAM_TYPE)
        .tag(tag)
        .header(VERSION_HEADER, version)
        .header("Content-Disposition", "attachment; filename=\"qits-node-tunnel\"")
        .build();
  }

  /** The helper's SHA-256 in lower-case hex, computed on the first ask. */
  private String digest(File binary) {
    String known = nodeTunnelDigest;
    if (known != null) {
      return known;
    }
    try (InputStream in = Files.newInputStream(binary.toPath())) {
      MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
      byte[] buffer = new byte[64 * 1024];
      for (int read; (read = in.read(buffer)) > 0; ) {
        sha256.update(buffer, 0, read);
      }
      known = HexFormat.of().formatHex(sha256.digest());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    nodeTunnelDigest = known;
    return known;
  }

  private NodeDto dto(NaNode node, NaPrivateEdge edge) {
    return NodeDto.of(node, registry.activePeerOf(node.targetId).orElse(null), edge);
  }
}
