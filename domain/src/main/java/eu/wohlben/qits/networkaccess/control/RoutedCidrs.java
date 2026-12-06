package eu.wohlben.qits.networkaccess.control;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The networks an edge routes to peers beyond its own address (qits-3259): IPv4 CIDRs such as
 * {@code 10.231.0.0/20}. Stored as one text column, joined by commas; none is null.
 */
public final class RoutedCidrs {

  private RoutedCidrs() {}

  /** The stored column as a list; empty for null or blank. */
  public static List<String> of(String column) {
    if (column == null || column.isBlank()) {
      return List.of();
    }
    return Arrays.stream(column.split(",")).filter(s -> !s.isEmpty()).toList();
  }

  /** The list as the stored column; null for none. */
  public static String column(List<String> cidrs) {
    return cidrs == null || cidrs.isEmpty() ? null : String.join(",", cidrs);
  }

  /**
   * Validates reported CIDRs and answers them normalised, in the order given. Each must be an IPv4
   * network address with a prefix of /8 to /32, none may repeat, and none may overlap the tunnel
   * network: peers reach the tunnel network through it already.
   *
   * @throws NetworkAccessException 400 naming every problem
   */
  public static List<String> validate(List<String> cidrs, String tunnelCidr) {
    if (cidrs == null || cidrs.isEmpty()) {
      return List.of();
    }
    long[] tunnel = parse(tunnelCidr);
    List<String> problems = new ArrayList<>();
    List<String> out = new ArrayList<>();
    List<long[]> seen = new ArrayList<>();
    for (String cidr : cidrs) {
      long[] net = parse(cidr);
      if (net == null) {
        problems.add(cidr + " is not an IPv4 network in CIDR form (/8 to /32)");
        continue;
      }
      if (tunnel != null && overlaps(net, tunnel)) {
        problems.add(cidr + " overlaps the tunnel network " + tunnelCidr);
        continue;
      }
      if (seen.stream().anyMatch(other -> overlaps(net, other))) {
        problems.add(cidr + " overlaps another routed network");
        continue;
      }
      seen.add(net);
      out.add(TunnelNetwork.format((int) net[0]) + "/" + net[1]);
    }
    if (!problems.isEmpty()) {
      throw NetworkAccessException.badRequest("routedCidrs: " + String.join("; ", problems));
    }
    return List.copyOf(out);
  }

  /** {network, prefix}, or null when {@code cidr} is no IPv4 network address with /8 to /32. */
  static long[] parse(String cidr) {
    if (cidr == null) {
      return null;
    }
    if (!cidr.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}/[0-9]{1,2}")) {
      return null;
    }
    String[] parts = cidr.split("/", -1);
    if (parts.length != 2) {
      return null;
    }
    int prefix = Integer.parseInt(parts[1]);
    if (prefix < 8 || prefix > 32) {
      return null;
    }
    long address;
    try {
      address = TunnelNetwork.parseAddress(parts[0]) & 0xffffffffL;
    } catch (IllegalArgumentException e) {
      return null;
    }
    if ((address & ~mask(prefix)) != 0) {
      return null;
    }
    return new long[] {address, prefix};
  }

  private static boolean overlaps(long[] a, long[] b) {
    long shorter = mask((int) Math.min(a[1], b[1]));
    return (a[0] & shorter) == (b[0] & shorter);
  }

  private static long mask(int prefix) {
    return (0xffffffffL << (32 - prefix)) & 0xffffffffL;
  }
}
