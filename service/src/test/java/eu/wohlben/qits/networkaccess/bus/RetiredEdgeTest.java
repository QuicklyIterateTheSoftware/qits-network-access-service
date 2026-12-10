package eu.wohlben.qits.networkaccess.bus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import eu.wohlben.qits.eventstream.QitsDurableEventListener;
import eu.wohlben.qits.networkaccess.entity.NaPrivateEdge;
import eu.wohlben.qits.networkaccess.support.Fixtures;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The private edge is retired (qits-3261): nothing reads its {@code PrivateEdgeAnnounced} any more,
 * and V5 deletes the rows its announcements wrote, so no config can render against it. A row the
 * gateway reported stays.
 */
@QuarkusTest
class RetiredEdgeTest {

  @Inject Fixtures fixtures;

  @Inject @Any Instance<QitsDurableEventListener> listeners;

  @BeforeEach
  void clean() {
    fixtures.clear();
  }

  @Test
  void noListenerReadsThePrivateEdgesAnnouncement() {
    for (QitsDurableEventListener listener : listeners) {
      assertFalse(
          listener.signatures().contains("PrivateEdgeAnnounced"),
          listener.consumerId() + " still reads PrivateEdgeAnnounced");
    }
  }

  @Test
  void theMigrationDeletesTheAnnouncedRowsAndKeepsTheGateways() throws Exception {
    // The row an announcement wrote carries its event's id.
    fixtures.edge();
    QuarkusTransaction.requiringNew()
        .run(
            () ->
                NaPrivateEdge.<NaPrivateEdge>findById(Fixtures.EDGE_APPLICATION).eventId =
                    UUID.fromString("5d1c2a8e-3b7f-4c1d-9e2a-6f0b8c4d2e11"));
    fixtures.gateway();
    String sql;
    try (InputStream in =
        getClass()
            .getResourceAsStream("/db/networkaccess/migration/V5__retired_private_edge.sql")) {
      assertNotNull(in, "V5__retired_private_edge.sql");
      sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    String statements = sql.replaceAll("(?m)^--.*$", "");
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              for (String statement : statements.split(";")) {
                if (!statement.isBlank()) {
                  NaPrivateEdge.getEntityManager().createNativeQuery(statement).executeUpdate();
                }
              }
            });
    assertNull(
        QuarkusTransaction.requiringNew()
            .call(() -> NaPrivateEdge.findById(Fixtures.EDGE_APPLICATION)));
    NaPrivateEdge gateway =
        QuarkusTransaction.requiringNew().call(() -> NaPrivateEdge.findById("qits-gateway"));
    assertNotNull(gateway);
    assertEquals(Fixtures.GATEWAY_PUBLIC_KEY, gateway.publicKey);
  }
}
