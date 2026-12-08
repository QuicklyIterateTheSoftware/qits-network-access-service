package eu.wohlben.qits.networkaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import eu.wohlben.qits.networkaccess.testdb.EmbeddedPg;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/**
 * V4 (qits-3503) on rows V3 left: a NODE becomes PLATFORM, every DEVICE MANUAL (the CLI claims its
 * own later), and the checks refuse a node that is not PLATFORM and a device that is.
 */
class PeerManagementMigrationTest {

  private static final String DATABASE = "networkaccess_v4_migration";

  @Test
  void existingPeersGetTheirManagement() throws SQLException {
    String url = EmbeddedPg.url(DATABASE);
    try (Connection db = DriverManager.getConnection(url, EmbeddedPg.USER, EmbeddedPg.PASSWORD);
        Statement sql = db.createStatement()) {
      sql.execute("drop schema public cascade; create schema public");
    }
    flyway(url, "3").migrate();
    try (Connection db = DriverManager.getConnection(url, EmbeddedPg.USER, EmbeddedPg.PASSWORD);
        Statement sql = db.createStatement()) {
      sql.execute(
          "insert into na_node (target_id, name, created_at) values"
              + " ('4f2d9c71-8a3e-4b5f-9d6c-7e8f9a0b1c2d', 'node-a', now())");
      sql.execute(
          "insert into na_peer (id, kind, name, public_key, tunnel_ip, owner_user_id, target_id,"
              + " status, created_at, created_by) values"
              + " ('00000000-0000-4000-8000-000000000001', 'NODE', 'node-a', 'k1', '100.96.0.11',"
              + " null, '4f2d9c71-8a3e-4b5f-9d6c-7e8f9a0b1c2d', 'ACTIVE', now(), 'system'),"
              + " ('00000000-0000-4000-8000-000000000002', 'DEVICE', 'laptop', 'k2', '100.96.0.12',"
              + " 'anna', null, 'ACTIVE', now(), 'anna'),"
              + " ('00000000-0000-4000-8000-000000000003', 'DEVICE', 'phone', 'k3', '100.96.0.13',"
              + " 'anna', null, 'REVOKED', now(), 'anna')");
    }
    flyway(url, "4").migrate();
    try (Connection db = DriverManager.getConnection(url, EmbeddedPg.USER, EmbeddedPg.PASSWORD);
        Statement sql = db.createStatement()) {
      Map<String, String> management = new HashMap<>();
      try (ResultSet rows = sql.executeQuery("select name, management from na_peer")) {
        while (rows.next()) {
          management.put(rows.getString(1), rows.getString(2));
        }
      }
      assertEquals(Map.of("node-a", "PLATFORM", "laptop", "MANUAL", "phone", "MANUAL"), management);
      assertThrows(
          SQLException.class,
          () -> sql.execute("update na_peer set management = 'CLI' where name = 'node-a'"));
      assertThrows(
          SQLException.class,
          () -> sql.execute("update na_peer set management = 'PLATFORM' where name = 'laptop'"));
      sql.execute("update na_peer set management = 'CLI' where name = 'laptop'");
    }
  }

  private static Flyway flyway(String url, String target) {
    return Flyway.configure()
        .dataSource(url, EmbeddedPg.USER, EmbeddedPg.PASSWORD)
        .locations("classpath:db/networkaccess/migration")
        .target(target)
        .load();
  }
}
