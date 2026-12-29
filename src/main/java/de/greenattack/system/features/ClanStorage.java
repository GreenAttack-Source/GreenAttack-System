package de.greenattack.system.features;

import de.greenattack.system.features.ClanModel.AddResult;
import de.greenattack.system.features.ClanModel.ClanData;
import de.greenattack.system.features.ClanModel.CreateResult;
import de.greenattack.system.features.ClanModel.Defaults;
import de.greenattack.system.features.ClanModel.HomeData;
import de.greenattack.system.features.ClanModel.HomeResult;
import de.greenattack.system.features.ClanModel.JoinMode;
import de.greenattack.system.features.ClanModel.MemberData;
import de.greenattack.system.features.ClanModel.PendingHomeTeleport;
import de.greenattack.system.features.ClanModel.RoleData;
import de.greenattack.system.features.ClanModel.RoleResult;
import de.greenattack.system.features.ClanModel.Snapshot;
import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Speicher des Clan-Systems. Alle Methoden blockieren und dürfen nur außerhalb des Server-Threads laufen. */
interface ClanStorage {
   Snapshot loadSnapshot() throws Exception;

   CreateResult createClan(ClanData clan, UUID leader, String leaderName, String tagKey) throws Exception;

   AddResult addMember(String clanKey, UUID uuid, String name, int maxMembers) throws Exception;

   boolean removeMember(UUID uuid) throws Exception;

   void setMemberRole(UUID uuid, String roleKey) throws Exception;

   boolean updateMemberName(UUID uuid, String name) throws Exception;

   void transferOwnership(String clanKey, UUID from, UUID to) throws Exception;

   /** Entfernt einen Clan nur, wenn der bestaetigende Spieler dort weiterhin Owner ist. */
   List<UUID> disbandOwnedClan(String clanKey, UUID owner, long createdAt) throws Exception;

   /** Loest den beim ersten Admin-Befehl bestaetigten Clan nur mit derselben Erstellungs-ID auf. */
   boolean disbandConfirmed(String clanKey, long createdAt) throws Exception;

   void setColor(String clanKey, String color) throws Exception;

   void setTagStyle(String clanKey, String style) throws Exception;

   /** false, wenn der Tag schon vergeben ist. */
   boolean setTag(String clanKey, String tag, String tagKey) throws Exception;

   /** false, wenn der neue Name schon vergeben ist. */
   boolean renameClan(String oldKey, String newKey, String newName) throws Exception;

   void setJoinMode(String clanKey, JoinMode mode) throws Exception;

   /** Erhoeht das Upgrade-Level atomar von expectedLevel auf expectedLevel + 1; gibt neues Level oder -1 bei Konflikt zurueck. */
   int incrementUpgradeLevel(String clanKey, int expectedLevel) throws Exception;

   /** Setzt das Upgrade-Level eines Clans direkt (z. B. per Admin-Befehl). */
   void setUpgradeLevel(String clanKey, int level) throws Exception;

   RoleResult createRole(String clanKey, RoleData role, int maxCustomRoles) throws Exception;

   void updateRole(String clanKey, String roleKey, int weight, Set<String> permissions) throws Exception;

   boolean deleteRole(String clanKey, String roleKey) throws Exception;

   HomeResult setHome(HomeData home, int maxHomes) throws Exception;

   boolean deleteHome(String clanKey, String name) throws Exception;

   void savePendingTeleport(UUID playerId, String clanKey, String homeName, String targetServer, long expiresAt) throws Exception;

   void deletePendingTeleport(UUID playerId) throws Exception;

   PendingHomeTeleport consumePendingTeleport(UUID playerId, String localServer) throws Exception;

   String loadTresorPage(String clanKey, int page) throws Exception;

   boolean acquireTresorLease(String clanKey, int page, String ownerServer, long leaseDurationMs) throws Exception;

   void releaseTresorLease(String clanKey, int page, String ownerServer) throws Exception;

   void saveTresorPage(String clanKey, int page, String contents) throws Exception;

   default void syncServerChunkCounts(String serverId, Map<String, Integer> localCounts) throws Exception {
   }

   default Map<String, Integer> loadRemoteChunkCounts(String excludeServerId) throws Exception {
      return Map.of();
   }

   /** Datenbank-Einstellungen aus features/clans/config.yml (Abschnitt database). */
   final class DbSettings {
      final String driverClass;
      final String url;
      final String user;
      final String password;
      final String prefix;
      final String shown;

      private DbSettings(String driverClass, String url, String user, String password, String prefix, String shown) {
         this.driverClass = driverClass;
         this.url = url;
         this.user = user;
         this.password = password;
         this.prefix = prefix;
         this.shown = shown;
      }

      static DbSettings fromConfig(boolean enabled, String type, String jdbcUrl, String host, int port, String name, String user, String password, String prefix) {
         if (!enabled) {
            return null;
         }
         boolean mariadb = type != null && type.trim().equalsIgnoreCase("mariadb");
         String cleanPrefix = prefix == null ? "" : prefix.trim();
         if (!cleanPrefix.matches("[A-Za-z0-9_]{0,32}")) {
            cleanPrefix = "ga_";
         }

         String url = jdbcUrl == null ? "" : jdbcUrl.trim();
         String shown = url;
         if (url.isEmpty()) {
            String cleanHost = host == null ? "" : host.trim();
            String cleanName = name == null ? "" : name.trim();
            int cleanPort = Math.max(1, Math.min(65535, port));
            if (!cleanHost.isEmpty() && !cleanName.isEmpty()) {
               String base = (mariadb ? "jdbc:mariadb://" : "jdbc:mysql://") + cleanHost + ":" + cleanPort + "/" + cleanName;
               url = base + (mariadb ? "?connectTimeout=5000&socketTimeout=10000" : "?connectTimeout=5000&socketTimeout=10000&characterEncoding=UTF-8");
               shown = cleanHost + ":" + cleanPort + "/" + cleanName;
            }
         } else {
            mariadb = url.startsWith("jdbc:mariadb:");
            shown = "(jdbc-url)";
         }

         String driver = mariadb ? "org.mariadb.jdbc.Driver" : "com.mysql.cj.jdbc.Driver";
         return new DbSettings(driver, url, user == null ? "" : user.trim(), password == null ? "" : password, cleanPrefix, shown);
      }

      String signature() {
         return this.url + "|" + this.user + "|" + this.password.hashCode() + "|" + this.prefix;
      }

      String describe() {
         return this.shown + " (Tabellen " + this.prefix + "clans, " + this.prefix + "clan_members, " + this.prefix + "clan_roles, " + this.prefix + "clan_homes)";
      }
   }

   interface SqlWork<T> {
      T run(Connection connection) throws SQLException;
   }

   /** MySQL/MariaDB. Jede Operation öffnet eine eigene Verbindung; Tabellen und Migrationen laufen automatisch. */
   final class SqlClanStorage implements ClanStorage {
      private final DbSettings settings;
      private final Defaults defaults;
      private final String clans;
      private final String members;
      private final String roles;
      private final String homes;
      private final String pendingTeleports;
      private final String tresor;
      private final String chunkCounts;
      private volatile boolean ready;

      SqlClanStorage(DbSettings settings, Defaults defaults) {
         this.settings = settings;
         this.defaults = defaults;
         this.clans = "`" + settings.prefix + "clans`";
         this.members = "`" + settings.prefix + "clan_members`";
         this.roles = "`" + settings.prefix + "clan_roles`";
         this.homes = "`" + settings.prefix + "clan_homes`";
         this.pendingTeleports = "`" + settings.prefix + "clan_pending_tp`";
         this.tresor = "`" + settings.prefix + "clan_tresor`";
         this.chunkCounts = "`" + settings.prefix + "clan_chunk_counts`";
      }

      private Connection connect() throws SQLException {
         if (this.settings.url.isEmpty() || this.settings.user.isEmpty()) {
            throw new SQLException("database.host/name/user sind in features/clans/config.yml noch nicht gesetzt.");
         }
         try {
            Class.forName(this.settings.driverClass);
         } catch (ClassNotFoundException exception) {
            throw new SQLException("JDBC-Treiber nicht gefunden: " + this.settings.driverClass, exception);
         }
         Connection connection = ResilientJdbc.getConnection(this.settings.url, this.settings.user, this.settings.password);
         if (!this.ready) {
            try {
               this.prepareTables(connection);
            } catch (SQLException exception) {
               connection.close();
               throw exception;
            }
            this.ready = true;
         }
         return connection;
      }

      private void prepareTables(Connection connection) throws SQLException {
         try (Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + this.clans + " ("
               + "clan_key VARCHAR(24) NOT NULL, clan_name VARCHAR(24) NOT NULL, tag VARCHAR(8) NOT NULL, tag_key VARCHAR(8) NOT NULL, "
               + "color VARCHAR(128) NOT NULL, tag_style VARCHAR(16) NOT NULL DEFAULT 'normal', created_at BIGINT NOT NULL, "
               + "join_mode VARCHAR(8) NOT NULL DEFAULT 'invite', upgrade_level INT NOT NULL DEFAULT 0, "
               + "PRIMARY KEY (clan_key), UNIQUE KEY uk_tag_key (tag_key)) DEFAULT CHARSET=utf8mb4");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + this.members + " ("
               + "player_uuid CHAR(36) NOT NULL, player_name VARCHAR(32) NOT NULL, clan_key VARCHAR(24) NOT NULL, "
               + "member_role VARCHAR(16) NOT NULL, joined_at BIGINT NOT NULL, PRIMARY KEY (player_uuid), "
               + "KEY idx_clan_key (clan_key), KEY idx_member_name (player_name)) DEFAULT CHARSET=utf8mb4");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + this.roles + " ("
               + "clan_key VARCHAR(24) NOT NULL, role_key VARCHAR(16) NOT NULL, role_name VARCHAR(16) NOT NULL, "
               + "weight INT NOT NULL, perms VARCHAR(255) NOT NULL, system_role TINYINT NOT NULL DEFAULT 0, "
               + "PRIMARY KEY (clan_key, role_key)) DEFAULT CHARSET=utf8mb4");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + this.homes + " ("
               + "clan_key VARCHAR(24) NOT NULL, home_name VARCHAR(16) NOT NULL, server_id VARCHAR(64) NOT NULL, "
               + "world VARCHAR(64) NOT NULL, x DOUBLE NOT NULL, y DOUBLE NOT NULL, z DOUBLE NOT NULL, "
               + "yaw FLOAT NOT NULL, pitch FLOAT NOT NULL, created_by VARCHAR(32) NOT NULL, "
               + "PRIMARY KEY (clan_key, home_name)) DEFAULT CHARSET=utf8mb4");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + this.pendingTeleports + " ("
               + "player_uuid CHAR(36) NOT NULL, clan_key VARCHAR(24) NOT NULL, home_name VARCHAR(16) NOT NULL, "
               + "target_server VARCHAR(64) NOT NULL, expires_at BIGINT NOT NULL, "
               + "PRIMARY KEY (player_uuid)) DEFAULT CHARSET=utf8mb4");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + this.tresor + " ("
               + "clan_key VARCHAR(24) NOT NULL, page INT NOT NULL, contents MEDIUMTEXT NOT NULL, "
               + "locked_by VARCHAR(64) NOT NULL DEFAULT '', locked_until BIGINT NOT NULL DEFAULT 0, "
               + "PRIMARY KEY (clan_key, page)) DEFAULT CHARSET=utf8mb4");
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + this.chunkCounts + " ("
               + "clan_key VARCHAR(24) NOT NULL, server_id VARCHAR(64) NOT NULL, chunk_count INT NOT NULL DEFAULT 0, "
               + "updated_at BIGINT NOT NULL, PRIMARY KEY (clan_key, server_id), KEY idx_chunk_server (server_id)) DEFAULT CHARSET=utf8mb4");

            // Migration von älteren Tabellen (vor Rollen/Beitrittsmodus/Tresor-Lease)
            try {
               statement.executeUpdate("ALTER TABLE " + this.clans + " ADD COLUMN join_mode VARCHAR(8) NOT NULL DEFAULT 'invite'");
            } catch (SQLException exception) {
               if (exception.getErrorCode() != 1060 && !"42S21".equals(exception.getSQLState())) {
                  throw exception;
               }
            }
            try {
               statement.executeUpdate("ALTER TABLE " + this.clans + " ADD COLUMN tag_style VARCHAR(16) NOT NULL DEFAULT 'normal'");
            } catch (SQLException exception) {
               if (exception.getErrorCode() != 1060 && !"42S21".equals(exception.getSQLState())) {
                  throw exception;
               }
            }
            try {
               statement.executeUpdate("ALTER TABLE " + this.clans + " ADD COLUMN upgrade_level INT NOT NULL DEFAULT 0");
            } catch (SQLException exception) {
               if (exception.getErrorCode() != 1060 && !"42S21".equals(exception.getSQLState())) {
                  throw exception;
               }
            }
            try {
               statement.executeUpdate("ALTER TABLE " + this.tresor + " ADD COLUMN locked_by VARCHAR(64) NOT NULL DEFAULT ''");
            } catch (SQLException exception) {
               if (exception.getErrorCode() != 1060 && !"42S21".equals(exception.getSQLState())) {
                  throw exception;
               }
            }
            try {
               statement.executeUpdate("ALTER TABLE " + this.tresor + " ADD COLUMN locked_until BIGINT NOT NULL DEFAULT 0");
            } catch (SQLException exception) {
               if (exception.getErrorCode() != 1060 && !"42S21".equals(exception.getSQLState())) {
                  throw exception;
               }
            }
            statement.executeUpdate("ALTER TABLE " + this.members + " MODIFY member_role VARCHAR(16) NOT NULL");
            statement.executeUpdate("ALTER TABLE " + this.clans + " MODIFY color VARCHAR(128) NOT NULL");
            statement.executeUpdate("UPDATE " + this.members + " SET member_role = 'owner' WHERE BINARY member_role = 'LEADER'");
            statement.executeUpdate("UPDATE " + this.members + " SET member_role = 'member' WHERE BINARY member_role IN ('MODERATOR', 'MEMBER')");
         }
         for (RoleData role : new RoleData[] {this.defaults.ownerRole(), this.defaults.memberRole()}) {
            try (PreparedStatement insert = connection.prepareStatement("INSERT IGNORE INTO " + this.roles
               + " (clan_key, role_key, role_name, weight, perms, system_role) SELECT clan_key, ?, ?, ?, ?, 1 FROM " + this.clans)) {
               insert.setString(1, role.key);
               insert.setString(2, role.name);
               insert.setInt(3, role.weight);
               insert.setString(4, ClanModel.joinPermissions(role.permissions));
               insert.executeUpdate();
            }
         }
      }

      private <T> T read(SqlWork<T> work) throws SQLException {
         return ResilientJdbc.executeWithRetry(() -> {
            try (Connection connection = this.connect()) {
               return work.run(connection);
            }
         });
      }

      private <T> T transaction(SqlWork<T> work) throws SQLException {
         try (Connection connection = this.connect()) {
            connection.setAutoCommit(false);
            try {
               T result = work.run(connection);
               connection.commit();
               return result;
            } catch (SQLException | RuntimeException exception) {
               try {
                  connection.rollback();
               } catch (SQLException rollbackEx) {
                  exception.addSuppressed(rollbackEx);
               }
               throw exception;
            }
         }
      }

      private static boolean isDuplicate(SQLException exception) {
         String state = exception.getSQLState();
         return exception.getErrorCode() == 1062 || (state != null && state.startsWith("23"));
      }

      private static int execute(Connection connection, String sql, Object... values) throws SQLException {
         try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
               Object value = values[index];
               if (value instanceof Integer number) {
                  statement.setInt(index + 1, number);
               } else if (value instanceof Long number) {
                  statement.setLong(index + 1, number);
               } else if (value instanceof Double number) {
                  statement.setDouble(index + 1, number);
               } else if (value instanceof Float number) {
                  statement.setFloat(index + 1, number);
               } else {
                  statement.setString(index + 1, String.valueOf(value));
               }
            }
            return statement.executeUpdate();
         }
      }

      private static boolean exists(Connection connection, String sql, Object... values) throws SQLException {
         try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
               Object value = values[index];
               if (value instanceof Long number) {
                  statement.setLong(index + 1, number);
               } else if (value instanceof Integer number) {
                  statement.setInt(index + 1, number);
               } else {
                  statement.setString(index + 1, String.valueOf(value));
               }
            }
            try (ResultSet rows = statement.executeQuery()) {
               return rows.next();
            }
         }
      }

      private static int count(Connection connection, String sql, String value) throws SQLException {
         try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, value);
            try (ResultSet rows = statement.executeQuery()) {
               return rows.next() ? rows.getInt(1) : 0;
            }
         }
      }

      @Override
      public Snapshot loadSnapshot() throws SQLException {
         return this.read(connection -> {
            Map<String, ClanData> clanMap = new LinkedHashMap<>();
            try (PreparedStatement statement = connection.prepareStatement("SELECT clan_key, clan_name, tag, color, tag_style, created_at, join_mode, upgrade_level FROM " + this.clans);
               ResultSet rows = statement.executeQuery()) {
               while (rows.next()) {
                  clanMap.put(rows.getString(1), new ClanData(rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4),
                     rows.getString(5), rows.getLong(6), JoinMode.parse(rows.getString(7)), rows.getInt(8)));
               }
            }
            List<String> roleClans = new ArrayList<>();
            List<RoleData> roleRows = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("SELECT clan_key, role_key, role_name, weight, perms, system_role FROM " + this.roles);
               ResultSet rows = statement.executeQuery()) {
               while (rows.next()) {
                  if (clanMap.containsKey(rows.getString(1))) {
                     roleClans.add(rows.getString(1));
                     roleRows.add(new RoleData(rows.getString(2), rows.getString(3), rows.getInt(4), ClanModel.parsePermissions(rows.getString(5)), rows.getInt(6) != 0));
                  }
               }
            }
            Map<UUID, MemberData> memberMap = new HashMap<>();
            try (PreparedStatement statement = connection.prepareStatement("SELECT player_uuid, player_name, clan_key, member_role, joined_at FROM " + this.members);
               ResultSet rows = statement.executeQuery()) {
               while (rows.next()) {
                  try {
                     UUID id = UUID.fromString(rows.getString(1));
                     if (clanMap.containsKey(rows.getString(3))) {
                        memberMap.put(id, new MemberData(id, rows.getString(2), rows.getString(3), rows.getString(4), rows.getLong(5)));
                     }
                  } catch (IllegalArgumentException ignored) {
                     // kaputte Zeile überspringen
                  }
               }
            }
            List<HomeData> homeRows = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("SELECT clan_key, home_name, server_id, world, x, y, z, yaw, pitch, created_by FROM " + this.homes);
               ResultSet rows = statement.executeQuery()) {
               while (rows.next()) {
                  if (clanMap.containsKey(rows.getString(1))) {
                     homeRows.add(new HomeData(rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4),
                        rows.getDouble(5), rows.getDouble(6), rows.getDouble(7), rows.getFloat(8), rows.getFloat(9), rows.getString(10)));
                  }
               }
            }
            return new Snapshot(clanMap, memberMap, roleClans, roleRows, homeRows, this.defaults);
         });
      }

      @Override
      public CreateResult createClan(ClanData clan, UUID leader, String leaderName, String tagKey) throws SQLException {
         try {
            return this.transaction(connection -> {
               if (exists(connection, "SELECT 1 FROM " + this.members + " WHERE player_uuid = ?", leader.toString())) {
                  return CreateResult.ALREADY_IN_CLAN;
               }
               if (exists(connection, "SELECT 1 FROM " + this.clans + " WHERE clan_key = ?", clan.key)) {
                  return CreateResult.NAME_TAKEN;
               }
               if (exists(connection, "SELECT 1 FROM " + this.clans + " WHERE tag_key = ?", tagKey)) {
                  return CreateResult.TAG_TAKEN;
               }
               execute(connection, "INSERT INTO " + this.clans + " (clan_key, clan_name, tag, tag_key, color, created_at, join_mode, upgrade_level) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                  clan.key, clan.name, clan.tag, tagKey, clan.color, clan.createdAt, clan.joinMode.key(), clan.upgradeLevel);
               for (RoleData role : new RoleData[] {this.defaults.ownerRole(), this.defaults.memberRole()}) {
                  execute(connection, "INSERT INTO " + this.roles + " (clan_key, role_key, role_name, weight, perms, system_role) VALUES (?, ?, ?, ?, ?, 1)",
                     clan.key, role.key, role.name, role.weight, ClanModel.joinPermissions(role.permissions));
               }
               execute(connection, "INSERT INTO " + this.members + " (player_uuid, player_name, clan_key, member_role, joined_at) VALUES (?, ?, ?, ?, ?)",
                  leader.toString(), leaderName, clan.key, ClanModel.OWNER, clan.createdAt);
               return CreateResult.OK;
            });
         } catch (SQLException exception) {
            if (isDuplicate(exception)) {
               String text = String.valueOf(exception.getMessage()).toLowerCase(Locale.ROOT);
               if (text.contains("uk_tag_key") || text.contains("tag_key")) {
                  return CreateResult.TAG_TAKEN;
               }
               if (text.contains("clan_members") || text.contains("player_uuid")) {
                  return CreateResult.ALREADY_IN_CLAN;
               }
               return CreateResult.NAME_TAKEN;
            }
            throw exception;
         }
      }

      @Override
      public AddResult addMember(String clanKey, UUID uuid, String name, int maxMembers) throws SQLException {
         try {
            return this.transaction(connection -> {
               if (!exists(connection, "SELECT 1 FROM " + this.clans + " WHERE clan_key = ? FOR UPDATE", clanKey)) {
                  return AddResult.NO_CLAN;
               }
               if (exists(connection, "SELECT 1 FROM " + this.members + " WHERE player_uuid = ?", uuid.toString())) {
                  return AddResult.ALREADY_IN_CLAN;
               }
               if (count(connection, "SELECT COUNT(*) FROM " + this.members + " WHERE clan_key = ?", clanKey) >= maxMembers) {
                  return AddResult.FULL;
               }
               execute(connection, "INSERT INTO " + this.members + " (player_uuid, player_name, clan_key, member_role, joined_at) VALUES (?, ?, ?, ?, ?)",
                  uuid.toString(), name, clanKey, ClanModel.MEMBER, System.currentTimeMillis());
               return AddResult.OK;
            });
         } catch (SQLException exception) {
            if (isDuplicate(exception)) {
               return AddResult.ALREADY_IN_CLAN;
            }
            throw exception;
         }
      }

      @Override
      public boolean removeMember(UUID uuid) throws SQLException {
         return this.read(connection -> execute(connection, "DELETE FROM " + this.members + " WHERE player_uuid = ?", uuid.toString()) > 0);
      }

      @Override
      public void setMemberRole(UUID uuid, String roleKey) throws SQLException {
         this.read(connection -> execute(connection, "UPDATE " + this.members + " SET member_role = ? WHERE player_uuid = ?", roleKey, uuid.toString()));
      }

      @Override
      public boolean updateMemberName(UUID uuid, String name) throws SQLException {
         if (uuid == null || name == null || name.isBlank()) {
            return false;
         }
         return this.read(connection -> execute(connection,
            "UPDATE " + this.members + " SET player_name = ? WHERE player_uuid = ? AND (player_name IS NULL OR player_name <> ?)",
            name, uuid.toString(), name) > 0);
      }

      @Override
      public void transferOwnership(String clanKey, UUID from, UUID to) throws SQLException {
         this.transaction(connection -> {
            execute(connection, "UPDATE " + this.members + " SET member_role = ? WHERE player_uuid = ? AND clan_key = ?", ClanModel.MEMBER, from.toString(), clanKey);
            execute(connection, "UPDATE " + this.members + " SET member_role = ? WHERE player_uuid = ? AND clan_key = ?", ClanModel.OWNER, to.toString(), clanKey);
            return Boolean.TRUE;
         });
      }

      @Override
      public List<UUID> disbandOwnedClan(String clanKey, UUID owner, long createdAt) throws SQLException {
         return this.transaction(connection -> {
            if (!exists(connection, "SELECT 1 FROM " + this.clans + " WHERE clan_key = ? AND created_at = ? FOR UPDATE", clanKey, createdAt)) {
               return null;
            }
            try (PreparedStatement statement = connection.prepareStatement("SELECT member_role FROM " + this.members
               + " WHERE player_uuid = ? AND clan_key = ? FOR UPDATE")) {
               statement.setString(1, owner.toString());
               statement.setString(2, clanKey);
               try (ResultSet rows = statement.executeQuery()) {
                  if (!rows.next() || !ClanModel.OWNER.equals(rows.getString(1))) {
                     return null;
                  }
               }
            }

            List<UUID> memberIds = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("SELECT player_uuid FROM " + this.members
               + " WHERE clan_key = ? FOR UPDATE")) {
               statement.setString(1, clanKey);
               try (ResultSet rows = statement.executeQuery()) {
                  while (rows.next()) {
                     try {
                        memberIds.add(UUID.fromString(rows.getString(1)));
                     } catch (IllegalArgumentException ignored) {
                        // Ungueltige UUIDs sollen die bestaetigte Clan-Loeschung nicht verhindern.
                     }
                  }
               }
            }

            execute(connection, "DELETE FROM " + this.pendingTeleports + " WHERE clan_key = ?", clanKey);
            execute(connection, "DELETE FROM " + this.chunkCounts + " WHERE clan_key = ?", clanKey);
            execute(connection, "DELETE FROM " + this.tresor + " WHERE clan_key = ?", clanKey);
            execute(connection, "DELETE FROM " + this.homes + " WHERE clan_key = ?", clanKey);
            execute(connection, "DELETE FROM " + this.roles + " WHERE clan_key = ?", clanKey);
            execute(connection, "DELETE FROM " + this.members + " WHERE clan_key = ?", clanKey);
            if (execute(connection, "DELETE FROM " + this.clans + " WHERE clan_key = ? AND created_at = ?", clanKey, createdAt) == 0) {
               return null;
            }
            return memberIds;
         });
      }

      @Override
      public boolean disbandConfirmed(String clanKey, long createdAt) throws SQLException {
         return this.transaction(connection -> {
            if (!exists(connection, "SELECT 1 FROM " + this.clans + " WHERE clan_key = ? AND created_at = ? FOR UPDATE", clanKey, createdAt)) {
               return false;
            }
            execute(connection, "DELETE FROM " + this.pendingTeleports + " WHERE clan_key = ?", clanKey);
            execute(connection, "DELETE FROM " + this.chunkCounts + " WHERE clan_key = ?", clanKey);
            execute(connection, "DELETE FROM " + this.tresor + " WHERE clan_key = ?", clanKey);
            execute(connection, "DELETE FROM " + this.homes + " WHERE clan_key = ?", clanKey);
            execute(connection, "DELETE FROM " + this.roles + " WHERE clan_key = ?", clanKey);
            execute(connection, "DELETE FROM " + this.members + " WHERE clan_key = ?", clanKey);
            return execute(connection, "DELETE FROM " + this.clans + " WHERE clan_key = ? AND created_at = ?", clanKey, createdAt) > 0;
         });
      }

      @Override
      public void setColor(String clanKey, String color) throws SQLException {
         this.read(connection -> execute(connection, "UPDATE " + this.clans + " SET color = ? WHERE clan_key = ?", color, clanKey));
      }

      @Override
      public void setTagStyle(String clanKey, String style) throws SQLException {
         this.read(connection -> execute(connection, "UPDATE " + this.clans + " SET tag_style = ? WHERE clan_key = ?", style, clanKey));
      }

      @Override
      public boolean setTag(String clanKey, String tag, String tagKey) throws SQLException {
         try {
            this.read(connection -> execute(connection, "UPDATE " + this.clans + " SET tag = ?, tag_key = ? WHERE clan_key = ?", tag, tagKey, clanKey));
            return true;
         } catch (SQLException exception) {
            if (isDuplicate(exception)) {
               return false;
            }
            throw exception;
         }
      }

      @Override
      public boolean renameClan(String oldKey, String newKey, String newName) throws SQLException {
         try {
            return this.transaction(connection -> {
               if (!exists(connection, "SELECT 1 FROM " + this.clans + " WHERE clan_key = ? FOR UPDATE", oldKey)) {
                  return false;
               }
               if (!oldKey.equals(newKey)) {
                  if (exists(connection, "SELECT 1 FROM " + this.clans + " WHERE clan_key = ?", newKey)) {
                     return false;
                  }
                  execute(connection, "UPDATE " + this.clans + " SET clan_key = ?, clan_name = ? WHERE clan_key = ?", newKey, newName, oldKey);
                  execute(connection, "UPDATE " + this.members + " SET clan_key = ? WHERE clan_key = ?", newKey, oldKey);
                  execute(connection, "UPDATE " + this.roles + " SET clan_key = ? WHERE clan_key = ?", newKey, oldKey);
                  execute(connection, "UPDATE " + this.homes + " SET clan_key = ? WHERE clan_key = ?", newKey, oldKey);
                  execute(connection, "UPDATE " + this.tresor + " SET clan_key = ? WHERE clan_key = ?", newKey, oldKey);
                  execute(connection, "UPDATE " + this.chunkCounts + " SET clan_key = ? WHERE clan_key = ?", newKey, oldKey);
                  execute(connection, "UPDATE " + this.pendingTeleports + " SET clan_key = ? WHERE clan_key = ?", newKey, oldKey);
               } else {
                  execute(connection, "UPDATE " + this.clans + " SET clan_name = ? WHERE clan_key = ?", newName, oldKey);
               }
               return true;
            });
         } catch (SQLException exception) {
            if (isDuplicate(exception)) {
               return false;
            }
            throw exception;
         }
      }

      @Override
      public void setJoinMode(String clanKey, JoinMode mode) throws SQLException {
         this.read(connection -> execute(connection, "UPDATE " + this.clans + " SET join_mode = ? WHERE clan_key = ?", mode.key(), clanKey));
      }

      @Override
      public int incrementUpgradeLevel(String clanKey, int expectedLevel) throws SQLException {
         int safeExpected = Math.max(0, expectedLevel);
         return this.read(connection -> {
            int updated = execute(connection,
               "UPDATE " + this.clans + " SET upgrade_level = upgrade_level + 1 WHERE clan_key = ? AND upgrade_level = ?",
               clanKey, safeExpected);
            return updated > 0 ? safeExpected + 1 : -1;
         });
      }

      @Override
      public void setUpgradeLevel(String clanKey, int level) throws SQLException {
         int safe = Math.max(0, level);
         this.read(connection -> execute(connection, "UPDATE " + this.clans + " SET upgrade_level = ? WHERE clan_key = ?", safe, clanKey));
      }

      @Override
      public RoleResult createRole(String clanKey, RoleData role, int maxCustomRoles) throws SQLException {
         try {
            return this.transaction(connection -> {
               if (!exists(connection, "SELECT 1 FROM " + this.clans + " WHERE clan_key = ? FOR UPDATE", clanKey)) {
                  return RoleResult.LIMIT;
               }
               if (exists(connection, "SELECT 1 FROM " + this.roles + " WHERE clan_key = ? AND role_key = ?", clanKey, role.key)) {
                  return RoleResult.EXISTS;
               }
               if (count(connection, "SELECT COUNT(*) FROM " + this.roles + " WHERE system_role = 0 AND clan_key = ?", clanKey) >= maxCustomRoles) {
                  return RoleResult.LIMIT;
               }
               execute(connection, "INSERT INTO " + this.roles + " (clan_key, role_key, role_name, weight, perms, system_role) VALUES (?, ?, ?, ?, ?, 0)",
                  clanKey, role.key, role.name, role.weight, ClanModel.joinPermissions(role.permissions));
               return RoleResult.OK;
            });
         } catch (SQLException exception) {
            if (isDuplicate(exception)) {
               return RoleResult.EXISTS;
            }
            throw exception;
         }
      }

      @Override
      public void updateRole(String clanKey, String roleKey, int weight, Set<String> permissions) throws SQLException {
         this.read(connection -> execute(connection, "UPDATE " + this.roles + " SET weight = ?, perms = ? WHERE clan_key = ? AND role_key = ?",
            weight, ClanModel.joinPermissions(permissions), clanKey, roleKey));
      }

      @Override
      public boolean deleteRole(String clanKey, String roleKey) throws SQLException {
         return this.transaction(connection -> {
            execute(connection, "UPDATE " + this.members + " SET member_role = ? WHERE clan_key = ? AND member_role = ?", ClanModel.MEMBER, clanKey, roleKey);
            return execute(connection, "DELETE FROM " + this.roles + " WHERE clan_key = ? AND role_key = ? AND system_role = 0", clanKey, roleKey) > 0;
         });
      }

      @Override
      public HomeResult setHome(HomeData home, int maxHomes) throws SQLException {
         return this.transaction(connection -> {
            if (!exists(connection, "SELECT 1 FROM " + this.clans + " WHERE clan_key = ? FOR UPDATE", home.clanKey)) {
               return HomeResult.LIMIT;
            }
            boolean replacing = exists(connection, "SELECT 1 FROM " + this.homes + " WHERE clan_key = ? AND home_name = ?", home.clanKey, home.name);
            if (!replacing && count(connection, "SELECT COUNT(*) FROM " + this.homes + " WHERE clan_key = ?", home.clanKey) >= maxHomes) {
               return HomeResult.LIMIT;
            }
            execute(connection, "DELETE FROM " + this.homes + " WHERE clan_key = ? AND home_name = ?", home.clanKey, home.name);
            execute(connection, "INSERT INTO " + this.homes + " (clan_key, home_name, server_id, world, x, y, z, yaw, pitch, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
               home.clanKey, home.name, home.serverId, home.world, home.x, home.y, home.z, home.yaw, home.pitch, home.createdBy);
            return HomeResult.OK;
         });
      }

      @Override
      public boolean deleteHome(String clanKey, String name) throws SQLException {
         return this.read(connection -> execute(connection, "DELETE FROM " + this.homes + " WHERE clan_key = ? AND home_name = ?", clanKey, name) > 0);
      }

      @Override
      public void savePendingTeleport(UUID playerId, String clanKey, String homeName, String targetServer, long expiresAt) throws SQLException {
         long ttl = Math.max(5000L, expiresAt - System.currentTimeMillis());
         this.transaction(connection -> {
            execute(connection, "DELETE FROM " + this.pendingTeleports + " WHERE player_uuid = ? OR expires_at < (UNIX_TIMESTAMP() * 1000)", playerId.toString());
            execute(connection, "INSERT INTO " + this.pendingTeleports + " (player_uuid, clan_key, home_name, target_server, expires_at) VALUES (?, ?, ?, ?, (UNIX_TIMESTAMP() * 1000) + ?)",
               playerId.toString(), clanKey, homeName, targetServer, ttl);
            return Boolean.TRUE;
         });
      }

      @Override
      public void deletePendingTeleport(UUID playerId) throws SQLException {
         this.read(connection -> execute(connection, "DELETE FROM " + this.pendingTeleports + " WHERE player_uuid = ?", playerId.toString()));
      }

      @Override
      public PendingHomeTeleport consumePendingTeleport(UUID playerId, String localServer) throws SQLException {
         if (localServer == null || localServer.isBlank()) {
            return null;
         }
         return this.transaction(connection -> {
            PendingHomeTeleport found = null;
            try (PreparedStatement statement = connection.prepareStatement(
               "SELECT clan_key, home_name, target_server, (expires_at < (UNIX_TIMESTAMP() * 1000)) AS is_expired FROM " + this.pendingTeleports + " WHERE player_uuid = ? FOR UPDATE")) {
               statement.setString(1, playerId.toString());
               try (ResultSet rows = statement.executeQuery()) {
                  if (rows.next()) {
                     String clanKey = rows.getString(1);
                     String homeName = rows.getString(2);
                     String targetServer = rows.getString(3);
                     boolean expired = rows.getInt(4) != 0;
                     if (expired) {
                        execute(connection, "DELETE FROM " + this.pendingTeleports + " WHERE player_uuid = ?", playerId.toString());
                     } else if (targetServer != null && targetServer.equalsIgnoreCase(localServer)) {
                        found = new PendingHomeTeleport(clanKey, homeName, targetServer);
                        execute(connection, "DELETE FROM " + this.pendingTeleports + " WHERE player_uuid = ?", playerId.toString());
                     }
                  }
               }
            }
            return found;
         });
      }

      @Override
      public String loadTresorPage(String clanKey, int page) throws SQLException {
         return this.read(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
               "SELECT contents FROM " + this.tresor + " WHERE clan_key = ? AND page = ?")) {
               statement.setString(1, clanKey);
               statement.setInt(2, page);
               try (ResultSet rows = statement.executeQuery()) {
                  return rows.next() ? rows.getString(1) : "";
               }
            }
         });
      }

      @Override
      public boolean acquireTresorLease(String clanKey, int page, String ownerServer, long leaseDurationMs) throws SQLException {
         String owner = (ownerServer == null || ownerServer.isBlank()) ? "local" : ownerServer;
         return this.transaction(connection -> {
            if (!exists(connection, "SELECT 1 FROM " + this.clans + " WHERE clan_key = ?", clanKey)) {
               return false;
            }
            execute(connection, "INSERT IGNORE INTO " + this.tresor + " (clan_key, page, contents, locked_by, locked_until) VALUES (?, ?, '', '', 0)", clanKey, page);
            try (PreparedStatement select = connection.prepareStatement(
               "SELECT locked_by, (locked_until > (UNIX_TIMESTAMP() * 1000)) AS is_locked FROM " + this.tresor + " WHERE clan_key = ? AND page = ? FOR UPDATE")) {
               select.setString(1, clanKey);
               select.setInt(2, page);
               try (ResultSet rows = select.executeQuery()) {
                  if (rows.next()) {
                     String currentOwner = rows.getString(1);
                     boolean active = rows.getInt(2) != 0;
                     if (active && currentOwner != null && !currentOwner.isEmpty() && !currentOwner.equalsIgnoreCase(owner)) {
                        return false;
                     }
                  }
               }
            }
            execute(connection, "UPDATE " + this.tresor + " SET locked_by = ?, locked_until = (UNIX_TIMESTAMP() * 1000) + ? WHERE clan_key = ? AND page = ?",
               owner, leaseDurationMs, clanKey, page);
            return true;
         });
      }

      @Override
      public void releaseTresorLease(String clanKey, int page, String ownerServer) throws SQLException {
         String owner = (ownerServer == null || ownerServer.isBlank()) ? "local" : ownerServer;
         this.read(connection -> execute(connection, "UPDATE " + this.tresor + " SET locked_by = '', locked_until = 0 WHERE clan_key = ? AND page = ? AND locked_by = ?",
            clanKey, page, owner));
      }

      @Override
      public void saveTresorPage(String clanKey, int page, String contents) throws SQLException {
         this.transaction(connection -> {
            if (!exists(connection, "SELECT 1 FROM " + this.clans + " WHERE clan_key = ?", clanKey)) {
               return Boolean.FALSE;
            }
            String safe = contents == null ? "" : contents;
            execute(connection,
               "INSERT INTO " + this.tresor + " (clan_key, page, contents) VALUES (?, ?, ?) ON DUPLICATE KEY UPDATE contents = VALUES(contents)",
               clanKey, page, safe);
            return Boolean.TRUE;
         });
      }

      @Override
      public void syncServerChunkCounts(String serverId, Map<String, Integer> localCounts) throws SQLException {
         if (serverId == null || serverId.isBlank()) {
            return;
         }
         String cleanServer = serverId.trim();
         if (cleanServer.length() > 64) {
            cleanServer = cleanServer.substring(0, 64);
         }
         final String finalServer = cleanServer;
         long now = System.currentTimeMillis();
         this.transaction(connection -> {
            execute(connection, "DELETE FROM " + this.chunkCounts + " WHERE server_id = ?", finalServer);
            if (localCounts != null && !localCounts.isEmpty()) {
               try (PreparedStatement insert = connection.prepareStatement(
                  "INSERT INTO " + this.chunkCounts + " (clan_key, server_id, chunk_count, updated_at) VALUES (?, ?, ?, ?)")) {
                  boolean hasBatch = false;
                  for (Map.Entry<String, Integer> entry : localCounts.entrySet()) {
                     String clanKey = entry.getKey();
                     int count = entry.getValue() == null ? 0 : entry.getValue();
                     if (clanKey == null || clanKey.isBlank() || count <= 0) {
                        continue;
                     }
                     insert.setString(1, clanKey);
                     insert.setString(2, finalServer);
                     insert.setInt(3, count);
                     insert.setLong(4, now);
                     insert.addBatch();
                     hasBatch = true;
                  }
                  if (hasBatch) {
                     insert.executeBatch();
                  }
               }
            }
            return Boolean.TRUE;
         });
      }

      @Override
      public Map<String, Integer> loadRemoteChunkCounts(String excludeServerId) throws SQLException {
         String cleanExclude = excludeServerId == null ? "" : excludeServerId.trim();
         return this.read(connection -> {
            Map<String, Integer> totals = new HashMap<>();
            String sql = cleanExclude.isEmpty()
               ? "SELECT clan_key, SUM(chunk_count) FROM " + this.chunkCounts + " GROUP BY clan_key"
               : "SELECT clan_key, SUM(chunk_count) FROM " + this.chunkCounts + " WHERE server_id <> ? GROUP BY clan_key";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
               if (!cleanExclude.isEmpty()) {
                  statement.setString(1, cleanExclude);
               }
               try (ResultSet rows = statement.executeQuery()) {
                  while (rows.next()) {
                     String clanKey = rows.getString(1);
                     int sum = Math.max(0, rows.getInt(2));
                     if (clanKey != null && !clanKey.isBlank() && sum > 0) {
                        totals.put(clanKey, sum);
                     }
                  }
               }
            }
            return totals;
         });
      }
   }

   /** Lokaler YAML-Speicher (features/clans/clans.yml), wenn database.enabled auf false steht. */
   final class YamlClanStorage implements ClanStorage {
      private final File file;
      private final Defaults defaults;

      YamlClanStorage(File file, Defaults defaults) {
         this.file = file;
         this.defaults = defaults;
      }

      private YamlConfiguration load() {
         return this.file.isFile() ? YamlConfiguration.loadConfiguration(this.file) : new YamlConfiguration();
      }

      private void save(YamlConfiguration yaml) throws IOException {
         File parent = this.file.getParentFile();
         if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Ordner konnte nicht erstellt werden: " + parent);
         }
         yaml.save(this.file);
      }

      private static String clanPath(String clanKey) {
         return "clans." + clanKey;
      }

      private static String memberPath(UUID uuid) {
         return "members." + uuid;
      }

      @Override
      public synchronized Snapshot loadSnapshot() {
         YamlConfiguration yaml = this.load();
         Map<String, ClanData> clanMap = new LinkedHashMap<>();
         List<String> roleClans = new ArrayList<>();
         List<RoleData> roleRows = new ArrayList<>();
         List<HomeData> homeRows = new ArrayList<>();

         ConfigurationSection clansSection = yaml.getConfigurationSection("clans");
         if (clansSection != null) {
            for (String clanKey : clansSection.getKeys(false)) {
               ConfigurationSection section = clansSection.getConfigurationSection(clanKey);
               if (section == null) {
                  continue;
               }
               clanMap.put(clanKey, new ClanData(
                  clanKey,
                  section.getString("name", clanKey),
                  section.getString("tag", ""),
                  section.getString("color", "pink"),
                  section.getString("tag-style", "normal"),
                  section.getLong("created-at", 0L),
                  JoinMode.parse(section.getString("join-mode", "invite")),
                  section.getInt("upgrade-level", 0)));

               ConfigurationSection rolesSection = section.getConfigurationSection("roles");
               if (rolesSection != null) {
                  for (String roleKey : rolesSection.getKeys(false)) {
                     ConfigurationSection roleSection = rolesSection.getConfigurationSection(roleKey);
                     if (roleSection == null) {
                        continue;
                     }
                     roleClans.add(clanKey);
                     roleRows.add(new RoleData(
                        roleKey,
                        roleSection.getString("name", roleKey),
                        roleSection.getInt("weight", 1),
                        ClanModel.parsePermissions(roleSection.getString("perms", "")),
                        roleSection.getBoolean("system", false)));
                  }
               }

               ConfigurationSection homesSection = section.getConfigurationSection("homes");
               if (homesSection != null) {
                  for (String homeKey : homesSection.getKeys(false)) {
                     ConfigurationSection homeSection = homesSection.getConfigurationSection(homeKey);
                     if (homeSection == null) {
                        continue;
                     }
                     homeRows.add(new HomeData(
                        clanKey,
                        homeSection.getString("name", homeKey),
                        homeSection.getString("server-id", ""),
                        homeSection.getString("world", ""),
                        homeSection.getDouble("x", 0.0),
                        homeSection.getDouble("y", 0.0),
                        homeSection.getDouble("z", 0.0),
                        (float) homeSection.getDouble("yaw", 0.0),
                        (float) homeSection.getDouble("pitch", 0.0),
                        homeSection.getString("created-by", "")));
                  }
               }
            }
         }

         Map<UUID, MemberData> memberMap = new HashMap<>();
         ConfigurationSection membersSection = yaml.getConfigurationSection("members");
         if (membersSection != null) {
            for (String rawId : membersSection.getKeys(false)) {
               ConfigurationSection section = membersSection.getConfigurationSection(rawId);
               if (section == null) {
                  continue;
               }
               try {
                  UUID id = UUID.fromString(rawId);
                  String clanKey = section.getString("clan-key", "");
                  if (clanMap.containsKey(clanKey)) {
                     memberMap.put(id, new MemberData(
                        id,
                        section.getString("name", rawId),
                        clanKey,
                        section.getString("role", ClanModel.MEMBER),
                        section.getLong("joined-at", 0L)));
                  }
               } catch (IllegalArgumentException ignored) {
                  // kaputte UUID überspringen
               }
            }
         }

         return new Snapshot(clanMap, memberMap, roleClans, roleRows, homeRows, this.defaults);
      }

      @Override
      public synchronized CreateResult createClan(ClanData clan, UUID leader, String leaderName, String tagKey) throws IOException {
         YamlConfiguration yaml = this.load();
         if (yaml.isConfigurationSection(memberPath(leader))) {
            return CreateResult.ALREADY_IN_CLAN;
         }
         if (yaml.isConfigurationSection(clanPath(clan.key))) {
            return CreateResult.NAME_TAKEN;
         }
         ConfigurationSection clansSection = yaml.getConfigurationSection("clans");
         if (clansSection != null) {
            for (String existingKey : clansSection.getKeys(false)) {
               if (tagKey.equalsIgnoreCase(clansSection.getString(existingKey + ".tag-key", ""))) {
                  return CreateResult.TAG_TAKEN;
               }
            }
         }

         String base = clanPath(clan.key);
         yaml.set(base + ".name", clan.name);
         yaml.set(base + ".tag", clan.tag);
         yaml.set(base + ".tag-key", tagKey);
         yaml.set(base + ".color", clan.color);
         yaml.set(base + ".tag-style", clan.tagStyle);
         yaml.set(base + ".created-at", clan.createdAt);
         yaml.set(base + ".join-mode", clan.joinMode.key());
         yaml.set(base + ".upgrade-level", clan.upgradeLevel);
         for (RoleData role : new RoleData[] {this.defaults.ownerRole(), this.defaults.memberRole()}) {
            String roleBase = base + ".roles." + role.key;
            yaml.set(roleBase + ".name", role.name);
            yaml.set(roleBase + ".weight", role.weight);
            yaml.set(roleBase + ".perms", ClanModel.joinPermissions(role.permissions));
            yaml.set(roleBase + ".system", true);
         }

         String mBase = memberPath(leader);
         yaml.set(mBase + ".name", leaderName);
         yaml.set(mBase + ".clan-key", clan.key);
         yaml.set(mBase + ".role", ClanModel.OWNER);
         yaml.set(mBase + ".joined-at", clan.createdAt);

         this.save(yaml);
         return CreateResult.OK;
      }

      @Override
      public synchronized AddResult addMember(String clanKey, UUID uuid, String name, int maxMembers) throws IOException {
         YamlConfiguration yaml = this.load();
         if (yaml.isConfigurationSection(memberPath(uuid))) {
            return AddResult.ALREADY_IN_CLAN;
         }
         if (!yaml.isConfigurationSection(clanPath(clanKey))) {
            return AddResult.NO_CLAN;
         }
         int count = 0;
         ConfigurationSection membersSection = yaml.getConfigurationSection("members");
         if (membersSection != null) {
            for (String rawId : membersSection.getKeys(false)) {
               if (clanKey.equals(membersSection.getString(rawId + ".clan-key"))) {
                  count++;
               }
            }
         }
         if (count >= maxMembers) {
            return AddResult.FULL;
         }

         String mBase = memberPath(uuid);
         yaml.set(mBase + ".name", name);
         yaml.set(mBase + ".clan-key", clanKey);
         yaml.set(mBase + ".role", ClanModel.MEMBER);
         yaml.set(mBase + ".joined-at", System.currentTimeMillis());
         this.save(yaml);
         return AddResult.OK;
      }

      @Override
      public synchronized boolean removeMember(UUID uuid) throws IOException {
         YamlConfiguration yaml = this.load();
         String path = memberPath(uuid);
         if (!yaml.isConfigurationSection(path)) {
            return false;
         }
         yaml.set(path, null);
         this.save(yaml);
         return true;
      }

      @Override
      public synchronized boolean updateMemberName(UUID uuid, String name) throws IOException {
         if (uuid == null || name == null || name.isBlank()) {
            return false;
         }
         YamlConfiguration yaml = this.load();
         String path = memberPath(uuid);
         if (!yaml.isConfigurationSection(path)) {
            return false;
         }
         String prev = yaml.getString(path + ".name", "");
         if (name.equals(prev)) {
            return false;
         }
         yaml.set(path + ".name", name);
         this.save(yaml);
         return true;
      }

      @Override
      public synchronized void setMemberRole(UUID uuid, String roleKey) throws IOException {
         YamlConfiguration yaml = this.load();
         String path = memberPath(uuid);
         if (yaml.isConfigurationSection(path)) {
            yaml.set(path + ".role", roleKey);
            this.save(yaml);
         }
      }

      @Override
      public synchronized void transferOwnership(String clanKey, UUID from, UUID to) throws IOException {
         YamlConfiguration yaml = this.load();
         String fromPath = memberPath(from);
         String toPath = memberPath(to);
         if (clanKey.equals(yaml.getString(fromPath + ".clan-key"))) {
            yaml.set(fromPath + ".role", ClanModel.MEMBER);
         }
         if (clanKey.equals(yaml.getString(toPath + ".clan-key"))) {
            yaml.set(toPath + ".role", ClanModel.OWNER);
         }
         this.save(yaml);
      }

      @Override
      public synchronized List<UUID> disbandOwnedClan(String clanKey, UUID owner, long createdAt) throws IOException {
         YamlConfiguration yaml = this.load();
         String base = clanPath(clanKey);
         if (!yaml.isConfigurationSection(base) || yaml.getLong(base + ".created-at", -1L) != createdAt) {
            return null;
         }
         String ownerPath = memberPath(owner);
         if (!clanKey.equals(yaml.getString(ownerPath + ".clan-key")) || !ClanModel.OWNER.equals(yaml.getString(ownerPath + ".role"))) {
            return null;
         }

         List<UUID> memberIds = new ArrayList<>();
         ConfigurationSection membersSection = yaml.getConfigurationSection("members");
         if (membersSection != null) {
            for (String rawId : new ArrayList<>(membersSection.getKeys(false))) {
               if (clanKey.equals(membersSection.getString(rawId + ".clan-key"))) {
                  try {
                     memberIds.add(UUID.fromString(rawId));
                  } catch (IllegalArgumentException ignored) {
                     // ignorieren
                  }
                  membersSection.set(rawId, null);
               }
            }
         }
         yaml.set(base, null);
         this.save(yaml);
         return memberIds;
      }

      @Override
      public synchronized boolean disbandConfirmed(String clanKey, long createdAt) throws IOException {
         YamlConfiguration yaml = this.load();
         String base = clanPath(clanKey);
         if (!yaml.isConfigurationSection(base) || yaml.getLong(base + ".created-at", -1L) != createdAt) {
            return false;
         }
         ConfigurationSection membersSection = yaml.getConfigurationSection("members");
         if (membersSection != null) {
            for (String rawId : new ArrayList<>(membersSection.getKeys(false))) {
               if (clanKey.equals(membersSection.getString(rawId + ".clan-key"))) {
                  membersSection.set(rawId, null);
               }
            }
         }
         yaml.set(base, null);
         this.save(yaml);
         return true;
      }

      @Override
      public synchronized void setColor(String clanKey, String color) throws IOException {
         YamlConfiguration yaml = this.load();
         if (yaml.isConfigurationSection(clanPath(clanKey))) {
            yaml.set(clanPath(clanKey) + ".color", color);
            this.save(yaml);
         }
      }

      @Override
      public synchronized void setTagStyle(String clanKey, String style) throws IOException {
         YamlConfiguration yaml = this.load();
         if (yaml.isConfigurationSection(clanPath(clanKey))) {
            yaml.set(clanPath(clanKey) + ".tag-style", style);
            this.save(yaml);
         }
      }

      @Override
      public synchronized boolean setTag(String clanKey, String tag, String tagKey) throws IOException {
         YamlConfiguration yaml = this.load();
         ConfigurationSection clansSection = yaml.getConfigurationSection("clans");
         if (clansSection != null) {
            for (String existingKey : clansSection.getKeys(false)) {
               if (!existingKey.equals(clanKey) && tagKey.equalsIgnoreCase(clansSection.getString(existingKey + ".tag-key", ""))) {
                  return false;
               }
            }
         }
         String base = clanPath(clanKey);
         if (!yaml.isConfigurationSection(base)) {
            return false;
         }
         yaml.set(base + ".tag", tag);
         yaml.set(base + ".tag-key", tagKey);
         this.save(yaml);
         return true;
      }

      @Override
      public synchronized boolean renameClan(String oldKey, String newKey, String newName) throws IOException {
         YamlConfiguration yaml = this.load();
         String oldBase = clanPath(oldKey);
         if (!yaml.isConfigurationSection(oldBase)) {
            return false;
         }
         if (!oldKey.equals(newKey)) {
            String newBase = clanPath(newKey);
            if (yaml.isConfigurationSection(newBase)) {
               return false;
            }
            Map<String, Object> copy = yaml.getConfigurationSection(oldBase).getValues(true);
            for (Map.Entry<String, Object> entry : copy.entrySet()) {
               if (!(entry.getValue() instanceof ConfigurationSection)) {
                  yaml.set(newBase + "." + entry.getKey(), entry.getValue());
               }
            }
            yaml.set(newBase + ".name", newName);
            yaml.set(oldBase, null);
            ConfigurationSection membersSection = yaml.getConfigurationSection("members");
            if (membersSection != null) {
               for (String rawId : membersSection.getKeys(false)) {
                  if (oldKey.equals(membersSection.getString(rawId + ".clan-key"))) {
                     membersSection.set(rawId + ".clan-key", newKey);
                  }
               }
            }
         } else {
            yaml.set(oldBase + ".name", newName);
         }
         this.save(yaml);
         return true;
      }

      @Override
      public synchronized void setJoinMode(String clanKey, JoinMode mode) throws IOException {
         YamlConfiguration yaml = this.load();
         if (yaml.isConfigurationSection(clanPath(clanKey))) {
            yaml.set(clanPath(clanKey) + ".join-mode", mode.key());
            this.save(yaml);
         }
      }

      @Override
      public synchronized int incrementUpgradeLevel(String clanKey, int expectedLevel) throws IOException {
         YamlConfiguration yaml = this.load();
         String path = clanPath(clanKey);
         if (!yaml.isConfigurationSection(path)) {
            return -1;
         }
         int current = Math.max(0, yaml.getInt(path + ".upgrade-level", 0));
         if (current != Math.max(0, expectedLevel)) {
            return -1;
         }
         int next = current + 1;
         yaml.set(path + ".upgrade-level", next);
         this.save(yaml);
         return next;
      }

      @Override
      public synchronized void setUpgradeLevel(String clanKey, int level) throws IOException {
         YamlConfiguration yaml = this.load();
         String path = clanPath(clanKey);
         if (yaml.isConfigurationSection(path)) {
            yaml.set(path + ".upgrade-level", Math.max(0, level));
            this.save(yaml);
         }
      }

      @Override
      public synchronized RoleResult createRole(String clanKey, RoleData role, int maxCustomRoles) throws IOException {
         YamlConfiguration yaml = this.load();
         String rolesBase = clanPath(clanKey) + ".roles";
         if (yaml.isConfigurationSection(rolesBase + "." + role.key)) {
            return RoleResult.EXISTS;
         }
         int customCount = 0;
         ConfigurationSection rolesSection = yaml.getConfigurationSection(rolesBase);
         if (rolesSection != null) {
            for (String key : rolesSection.getKeys(false)) {
               if (!rolesSection.getBoolean(key + ".system", false)) {
                  customCount++;
               }
            }
         }
         if (customCount >= maxCustomRoles) {
            return RoleResult.LIMIT;
         }
         String rolePath = rolesBase + "." + role.key;
         yaml.set(rolePath + ".name", role.name);
         yaml.set(rolePath + ".weight", role.weight);
         yaml.set(rolePath + ".perms", ClanModel.joinPermissions(role.permissions));
         yaml.set(rolePath + ".system", false);
         this.save(yaml);
         return RoleResult.OK;
      }

      @Override
      public synchronized void updateRole(String clanKey, String roleKey, int weight, Set<String> permissions) throws IOException {
         YamlConfiguration yaml = this.load();
         String rolePath = clanPath(clanKey) + ".roles." + roleKey;
         if (yaml.isConfigurationSection(rolePath)) {
            yaml.set(rolePath + ".weight", weight);
            yaml.set(rolePath + ".perms", ClanModel.joinPermissions(permissions));
            this.save(yaml);
         }
      }

      @Override
      public synchronized boolean deleteRole(String clanKey, String roleKey) throws IOException {
         YamlConfiguration yaml = this.load();
         String rolePath = clanPath(clanKey) + ".roles." + roleKey;
         if (!yaml.isConfigurationSection(rolePath) || yaml.getBoolean(rolePath + ".system", false)) {
            return false;
         }
         ConfigurationSection membersSection = yaml.getConfigurationSection("members");
         if (membersSection != null) {
            for (String rawId : membersSection.getKeys(false)) {
               if (clanKey.equals(membersSection.getString(rawId + ".clan-key"))
                  && roleKey.equals(membersSection.getString(rawId + ".role"))) {
                  membersSection.set(rawId + ".role", ClanModel.MEMBER);
               }
            }
         }
         yaml.set(rolePath, null);
         this.save(yaml);
         return true;
      }

      @Override
      public synchronized HomeResult setHome(HomeData home, int maxHomes) throws IOException {
         YamlConfiguration yaml = this.load();
         String homesBase = clanPath(home.clanKey) + ".homes";
         ConfigurationSection homesSection = yaml.getConfigurationSection(homesBase);
         String existingKey = null;
         int count = 0;
         if (homesSection != null) {
            for (String key : homesSection.getKeys(false)) {
               count++;
               String storedName = homesSection.getString(key + ".name", key);
               if (storedName.equalsIgnoreCase(home.name)) {
                  existingKey = key;
               }
            }
         }
         if (existingKey == null && count >= maxHomes) {
            return HomeResult.LIMIT;
         }
         if (existingKey != null && !existingKey.equals(home.name.toLowerCase(Locale.ROOT))) {
            yaml.set(homesBase + "." + existingKey, null);
         }
         String homePath = homesBase + "." + home.name.toLowerCase(Locale.ROOT);
         yaml.set(homePath + ".name", home.name);
         yaml.set(homePath + ".server-id", home.serverId);
         yaml.set(homePath + ".world", home.world);
         yaml.set(homePath + ".x", home.x);
         yaml.set(homePath + ".y", home.y);
         yaml.set(homePath + ".z", home.z);
         yaml.set(homePath + ".yaw", (double) home.yaw);
         yaml.set(homePath + ".pitch", (double) home.pitch);
         yaml.set(homePath + ".created-by", home.createdBy);
         this.save(yaml);
         return HomeResult.OK;
      }

      @Override
      public synchronized boolean deleteHome(String clanKey, String name) throws IOException {
         YamlConfiguration yaml = this.load();
         String homesBase = clanPath(clanKey) + ".homes";
         ConfigurationSection homesSection = yaml.getConfigurationSection(homesBase);
         if (homesSection == null) {
            return false;
         }
         for (String key : new ArrayList<>(homesSection.getKeys(false))) {
            String storedName = homesSection.getString(key + ".name", key);
            if (storedName.equalsIgnoreCase(name)) {
               homesSection.set(key, null);
               this.save(yaml);
               return true;
            }
         }
         return false;
      }

      @Override
      public void savePendingTeleport(UUID playerId, String clanKey, String homeName, String targetServer, long expiresAt) {
         // Lokaler Speicher benötigt keine serverübergreifenden Teleports.
      }

      @Override
      public void deletePendingTeleport(UUID playerId) {
      }

      @Override
      public PendingHomeTeleport consumePendingTeleport(UUID playerId, String localServer) {
         return null;
      }

      @Override
      public synchronized String loadTresorPage(String clanKey, int page) {
         YamlConfiguration yaml = this.load();
         return yaml.getString(clanPath(clanKey) + ".tresor." + page, "");
      }

      @Override
      public boolean acquireTresorLease(String clanKey, int page, String ownerServer, long leaseDurationMs) {
         return true;
      }

      @Override
      public void releaseTresorLease(String clanKey, int page, String ownerServer) {
      }

      @Override
      public synchronized void saveTresorPage(String clanKey, int page, String contents) throws IOException {
         YamlConfiguration yaml = this.load();
         if (!yaml.isConfigurationSection(clanPath(clanKey))) {
            return;
         }
         String path = clanPath(clanKey) + ".tresor." + page;
         yaml.set(path, (contents == null || contents.isEmpty()) ? null : contents);
         this.save(yaml);
      }
   }
}
