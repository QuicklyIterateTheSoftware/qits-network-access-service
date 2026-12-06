package eu.wohlben.qits.networkaccess.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class RoutedCidrsTest {

  static final String TUNNEL = "100.96.0.0/24";

  @Test
  void theColumnRoundTrips() {
    assertEquals(List.of(), RoutedCidrs.of(null));
    assertEquals(List.of(), RoutedCidrs.of(" "));
    assertNull(RoutedCidrs.column(List.of()));
    assertNull(RoutedCidrs.column(null));
    assertEquals("10.231.0.0/20,192.168.7.0/24", RoutedCidrs.column(List.of("10.231.0.0/20", "192.168.7.0/24")));
    assertEquals(List.of("10.231.0.0/20", "192.168.7.0/24"), RoutedCidrs.of("10.231.0.0/20,192.168.7.0/24"));
  }

  @Test
  void validNetworksPassInTheirOrder() {
    assertEquals(
        List.of("192.168.7.0/24", "10.231.0.0/20"),
        RoutedCidrs.validate(List.of("192.168.7.0/24", "10.231.0.0/20"), TUNNEL));
    assertEquals(List.of(), RoutedCidrs.validate(null, TUNNEL));
  }

  @Test
  void aBadOverlappingOrRepeatedNetworkIsRefused() {
    for (List<String> bad :
        List.of(
            List.of("10.231.0.1/20"),
            List.of("10.231.0.0"),
            List.of("10.231.0.0/7"),
            List.of("10.231.0.0/33"),
            List.of("fd00::/8"),
            List.of("100.96.0.0/16"),
            List.of("100.96.0.1/32"),
            List.of("10.231.0.0/20", "10.231.4.0/24"),
            List.of(" 10.231.0.0/20"),
            List.of("10.231.0.0/20\n"),
            List.of("+10.231.0.0/20"))) {
      NetworkAccessException e =
          assertThrows(NetworkAccessException.class, () -> RoutedCidrs.validate(bad, TUNNEL), bad::toString);
      assertTrue(e.getMessage().startsWith("routedCidrs: "), e.getMessage());
    }
  }
}
