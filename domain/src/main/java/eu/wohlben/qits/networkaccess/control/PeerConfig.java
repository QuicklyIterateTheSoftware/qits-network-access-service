package eu.wohlben.qits.networkaccess.control;

import eu.wohlben.qits.networkaccess.entity.NaPeer;
import eu.wohlben.qits.networkaccess.entity.NaPrivateEdge;
import java.util.List;

/**
 * The WireGuard config of one peer, for clients outside the qits CLI, in two renderings.
 *
 * <ul>
 *   <li>{@link #render} is the {@code wg-quick} config, for Linux: split DNS through {@code
 *       resolvectl} in PostUp and PreDown.
 *   <li>{@link #renderApp} is the WireGuard apps' config (Android, iOS, macOS, Windows). The apps
 *       run no PostUp or PreDown, and Android and iOS refuse an interface key they do not know at
 *       import, so it carries neither, and a {@code DNS =} line instead.
 * </ul>
 *
 * <p>Five choices are deliberate:
 *
 * <ul>
 *   <li><b>No {@code DNS =} line in {@link #render}.</b> wg-quick would send every query to the
 *       tunnel resolver, and a Linux client has split DNS to keep the internet's names off the
 *       tunnel, so it is set with {@code resolvectl} in PostUp instead, for the zone alone.
 *   <li><b>A {@code DNS =} line in {@link #renderApp}.</b> The apps have no split DNS, and the
 *       tunnel resolver forwards a name outside the zone (qits-2262), so sending every query to it
 *       keeps the client on the internet.
 *   <li><b>{@code <PRIVATE_KEY>} is literal.</b> The service never sees a private key; the UI
 *       replaces the placeholder in the browser, and the node helper never reads this text.
 *   <li><b>{@code AllowedIPs} is the edge's address</b>, then the networks the edge routes
 *       (qits-3259, the gateway's {@code 10.231.0.0/20}); with none, the edge's address alone.
 *   <li><b>No {@code PersistentKeepalive}.</b> The private edge never starts a connection to a
 *       peer, so the client's own packets hold its NAT mapping open, and its first packet after a
 *       quiet spell handshakes again in one round trip; a keepalive would only wake a phone's
 *       radio every 25 s (qits-2398). The companion and the node helper keep theirs (see {@code
 *       wgipc.Keepalive}).
 * </ul>
 */
public final class PeerConfig {

  /** The placeholder the client replaces with its own key. */
  public static final String PRIVATE_KEY_PLACEHOLDER = "<PRIVATE_KEY>";

  private PeerConfig() {}

  /** The {@code wg-quick} config: split DNS in PostUp and PreDown, no {@code DNS =} line. */
  public static String render(NaPeer peer, NaPrivateEdge edge) {
    guard(peer, edge);
    return "# qits network access: "
        + peer.name
        + " ("
        + peer.id
        + "), "
        + peer.kind
        + "\n"
        + "# Linux: save as /etc/wireguard/qits.conf, then `wg-quick up qits`. Needs"
        + " systemd-resolved for split DNS.\n"
        + "[Interface]\n"
        + "PrivateKey = "
        + PRIVATE_KEY_PLACEHOLDER
        + "\n"
        + "Address = "
        + peer.tunnelIp
        + "/32\n"
        + "MTU = "
        + edge.mtu
        + "\n"
        + "PostUp = resolvectl dns %i "
        + edge.dnsAddress
        + "; resolvectl domain %i ~"
        + edge.domain
        + "\n"
        + "PreDown = resolvectl revert %i\n"
        + "\n"
        + "[Peer]\n"
        + "PublicKey = "
        + edge.publicKey
        + "\n"
        + "Endpoint = "
        + edge.publicAddress
        + ":"
        + edge.listenPort
        + "\n"
        + "AllowedIPs = "
        + allowedIps(edge)
        + "\n";
  }

  /** The WireGuard apps' config: a {@code DNS =} line, no PostUp or PreDown, no Linux hint. */
  public static String renderApp(NaPeer peer, NaPrivateEdge edge) {
    guard(peer, edge);
    return "# qits network access: "
        + peer.name
        + " ("
        + peer.id
        + "), "
        + peer.kind
        + "\n"
        + "[Interface]\n"
        + "PrivateKey = "
        + PRIVATE_KEY_PLACEHOLDER
        + "\n"
        + "Address = "
        + peer.tunnelIp
        + "/32\n"
        + "DNS = "
        + edge.dnsAddress
        + "\n"
        + "MTU = "
        + edge.mtu
        + "\n"
        + "\n"
        + "[Peer]\n"
        + "PublicKey = "
        + edge.publicKey
        + "\n"
        + "Endpoint = "
        + edge.publicAddress
        + ":"
        + edge.listenPort
        + "\n"
        + "AllowedIPs = "
        + allowedIps(edge)
        + "\n";
  }

  /**
   * The edge's address as a /32, then each network it routes (qits-3259). With none, the edge's
   * address alone, as every config before the gateway.
   */
  static String allowedIps(NaPrivateEdge edge) {
    StringBuilder out = new StringBuilder(edge.dnsAddress).append("/32");
    for (String cidr : RoutedCidrs.of(edge.routedCidrs)) {
      out.append(", ").append(cidr);
    }
    return out.toString();
  }

  /** Whether a config served with {@code served} routes is the one {@code edge} renders now. */
  public static boolean current(String served, NaPrivateEdge edge) {
    return RoutedCidrs.of(served).equals(edge == null ? java.util.List.of() : RoutedCidrs.of(edge.routedCidrs));
  }

  /**
   * The second guard (qits-3259): every stored value is checked again before it reaches a config,
   * where the domain and the DNS address stand in a wg-quick {@code PostUp} shell line. A row that
   * fails is 409, never rendered.
   */
  static void guard(NaPeer peer, NaPrivateEdge edge) {
    List<String> problems = EdgeFields.problems(edge);
    if (!problems.isEmpty()
        || !PeerValidation.isName(peer.name)
        || EdgeFields.ipv4(peer.tunnelIp) == null) {
      throw NetworkAccessException.conflict(
          "the stored private edge or peer is unusable; no config is rendered");
    }
  }
}
