package eu.wohlben.qits.networkaccess.api;

import eu.wohlben.qits.auth.WorkloadPrincipal;
import io.quarkus.security.identity.SecurityIdentity;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.eclipse.microprofile.jwt.JsonWebToken;

/**
 * Whether the caller is one application's own service client: token subject {@code
 * <environment>-<application>} with its {@code clients/<subject>} group, read with qits-auth-core's
 * {@link WorkloadPrincipal}, and acting for no one else — a token carrying an {@code act} claim (an
 * exchanged one) never is. The private edges' report (qits-3259) and the enrollment doors
 * (qits-4229) admit only such a caller.
 */
final class ServiceClients {

  private ServiceClients() {}

  static boolean isOwnClient(SecurityIdentity identity, String environment, String application) {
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
}
