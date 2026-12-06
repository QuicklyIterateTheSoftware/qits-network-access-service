package eu.wohlben.qits.networkaccess.control;

import eu.wohlben.qits.networkaccess.entity.NaPrivateEdge;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The checks on what an edge says about itself, for every path that stores it (a report, a {@code
 * PrivateEdgeAnnounced} frame) and again before a config is rendered. Each value ends up in a
 * WireGuard config, some in a wg-quick {@code PostUp} shell line, so a value is refused unless it
 * has exactly the expected form. No value may hold whitespace, a control character, {@code ;},
 * {@code #}, {@code =} or a line break; the public key is the one exception for {@code =}, and it
 * is checked as strict base64 of 32 bytes instead.
 */
public final class EdgeFields {

  private EdgeFields() {}

  private static final Pattern LABEL = Pattern.compile("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?");

  private static final Pattern IPV4 = Pattern.compile("[0-9]{1,3}(\\.[0-9]{1,3}){3}");

  private static final Pattern IPV4_CIDR = Pattern.compile("[0-9]{1,3}(\\.[0-9]{1,3}){3}/[0-9]{1,2}");

  private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*");

  /** Whitespace, control characters, and the characters that end or split a config line. */
  private static final Pattern FORBIDDEN = Pattern.compile("[\\s\\p{Cntrl};#=]");

  /**
   * Every problem with these values; empty when all are usable. The routed CIDRs are checked by
   * {@link RoutedCidrs#validate}, which also normalises them, after this.
   */
  public static List<String> problems(
      String publicKey,
      String publicAddress,
      Integer listenPort,
      String tunnelAddress,
      String tunnelCidr,
      String dnsAddress,
      Integer mtu,
      String domain) {
    List<String> problems = new ArrayList<>();
    try {
      PeerValidation.publicKey(publicKey);
    } catch (NetworkAccessException e) {
      problems.add(e.getMessage());
    }
    if (!isHost(publicAddress)) {
      problems.add("publicAddress is not an IP address or a host name");
    }
    if (listenPort == null || listenPort < 1 || listenPort > 65535) {
      problems.add("listenPort is not a port");
    }
    if (mtu == null || mtu < 576 || mtu > 9000) {
      problems.add("mtu is not 576 to 9000");
    }
    if (!isDnsName(domain)) {
      problems.add("domain is not a DNS name");
    }
    TunnelNetwork tunnel = null;
    if (tunnelCidr != null && IPV4_CIDR.matcher(tunnelCidr).matches()) {
      try {
        tunnel = TunnelNetwork.parse(tunnelCidr, 1);
      } catch (IllegalArgumentException e) {
        // reported below
      }
    }
    if (tunnel == null) {
      problems.add("tunnelCidr is not an IPv4 network in CIDR form");
    }
    for (String[] field : new String[][] {{"tunnelAddress", tunnelAddress}, {"dnsAddress", dnsAddress}}) {
      Integer address = ipv4(field[1]);
      if (address == null) {
        problems.add(field[0] + " is not an IPv4 address");
      } else if (tunnel != null && !inside(tunnel, address)) {
        problems.add(field[0] + " is outside tunnelCidr");
      }
    }
    return problems;
  }

  /** The problems of a stored row, routed CIDRs included. */
  public static List<String> problems(NaPrivateEdge edge) {
    List<String> problems =
        new ArrayList<>(
            problems(
                edge.publicKey,
                edge.publicAddress,
                edge.listenPort,
                edge.tunnelAddress,
                edge.tunnelCidr,
                edge.dnsAddress,
                edge.mtu,
                edge.domain));
    if (problems.isEmpty()) {
      try {
        List<String> routed = RoutedCidrs.of(edge.routedCidrs);
        if (!RoutedCidrs.validate(routed, edge.tunnelCidr).equals(routed)) {
          problems.add("routedCidrs are not normalised");
        }
      } catch (NetworkAccessException e) {
        problems.add(e.getMessage());
      }
    }
    return problems;
  }

  /** Whether {@code value} holds a character no config value may hold. */
  public static boolean unsafe(String value) {
    return value == null || FORBIDDEN.matcher(value).find();
  }

  /** Labels of {@code [a-z0-9-]} joined by dots, at most 253 characters. */
  static boolean isDnsName(String value) {
    if (unsafe(value) || value.isEmpty() || value.length() > 253) {
      return false;
    }
    for (String label : value.split("\\.", -1)) {
      if (!LABEL.matcher(label).matches()) {
        return false;
      }
    }
    return true;
  }

  /** An IPv4 or IPv6 literal, or a host name (case ignored). */
  static boolean isHost(String value) {
    if (unsafe(value) || value.isEmpty()) {
      return false;
    }
    if (IPV4.matcher(value).matches()) {
      return ipv4(value) != null;
    }
    if (IPV6.matcher(value).matches()) {
      try {
        InetAddress.ofLiteral(value);
        return true;
      } catch (IllegalArgumentException e) {
        return false;
      }
    }
    return isDnsName(value.toLowerCase(java.util.Locale.ROOT));
  }

  /** The address of a strict dotted quad, or null. */
  static Integer ipv4(String value) {
    if (value == null || !IPV4.matcher(value).matches()) {
      return null;
    }
    try {
      return TunnelNetwork.parseAddress(value);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static boolean inside(TunnelNetwork tunnel, int address) {
    int mask = -1 << (32 - tunnel.prefix());
    return (address & mask) == tunnel.network();
  }
}
