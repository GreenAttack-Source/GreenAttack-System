package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Verwaltung von Clan-Untergruppen inkl. eigener Konfiguration (features/clans/subgroups.yml),
 * eigener Untergruppen-Rollen, Untergruppen-Rechte, Untergruppen-Settings (PvP / Explosionen)
 * und persistenter Datenspeicherung (features/clans/subgroups-data.yml).
 */
final class ClanSubgroupManager {

   static final String ROLE_OWNER = "owner";
   static final String ROLE_MEMBER = "member";
   static final int OWNER_WEIGHT = 1000;
   static final int MEMBER_WEIGHT = 1;

   static final List<String> SUBGROUP_PERMISSIONS = List.of(
      "members_view",
      "members_manage",
      "roles_view",
      "roles_edit",
      "role_assign",
      "chunks",
      "rename",
      "settings"
   );

   private static final Pattern ALLOWED_NAME_CHARS = Pattern.compile("^[A-Za-z0-9ÄÖÜäöüß _-]+$");
   private static final Pattern ALLOWED_ROLE_CHARS = Pattern.compile("^[A-Za-z0-9ÄÖÜäöüß_-]{2,16}$");

   private final GreenAttackSystemPlugin plugin;
   private final File configFile;
   private final File dataFile;
   private YamlConfiguration config;
   private final Map<String, Map<String, SubgroupData>> clans = new LinkedHashMap<>();
   private volatile ClanStorage.DbSettings dbSettings;
   private volatile boolean dbTableReady;
   private final ExecutorService dbExecutor;

   ClanSubgroupManager(GreenAttackSystemPlugin plugin, boolean mainClanSubgroupsEnabled) {
      this.plugin = plugin;
      File clanDir = new File(plugin.getDataFolder(), "features/clans");
      this.configFile = new File(clanDir, "subgroups.yml");
      this.dataFile = new File(clanDir, "subgroups-data.yml");
      this.dbExecutor = Executors.newSingleThreadExecutor(task -> {
         Thread t = new Thread(task, "GreenAttack-ClanSubgroups-DB");
         t.setDaemon(true);
         return t;
      });
      this.reloadConfig(mainClanSubgroupsEnabled);
      this.loadData();
   }

   void configureDatabase(ClanStorage.DbSettings settings) {
      this.dbSettings = settings;
      this.dbTableReady = false;
      if (settings == null) {
         return;
      }
      if (!this.dbExecutor.isShutdown()) {
         this.dbExecutor.execute(() -> this.initializeAndMigrateDatabase(settings));
      }
   }

   void shutdown() {
      this.dbExecutor.shutdown();
      try {
         if (!this.dbExecutor.awaitTermination(5L, TimeUnit.SECONDS)) {
            this.dbExecutor.shutdownNow();
         }
      } catch (InterruptedException ex) {
         Thread.currentThread().interrupt();
         this.dbExecutor.shutdownNow();
      }
   }

   private String tableName(ClanStorage.DbSettings settings) {
      return settings.prefix + "clan_subgroups";
   }

   private Connection openConnection(ClanStorage.DbSettings settings) throws SQLException {
      try {
         Class.forName(settings.driverClass);
      } catch (ClassNotFoundException ex) {
         throw new SQLException("JDBC-Treiber nicht gefunden: " + settings.driverClass, ex);
      }
      return ResilientJdbc.getConnection(settings.url, settings.user, settings.password);
   }

   private void ensureTable(Connection connection, ClanStorage.DbSettings settings) throws SQLException {
      String table = this.tableName(settings);
      try (Statement stmt = connection.createStatement()) {
         stmt.executeUpdate("CREATE TABLE IF NOT EXISTS `" + table + "` ("
            + "`clan_key` VARCHAR(24) NOT NULL, "
            + "`subgroup_key` VARCHAR(32) NOT NULL, "
            + "`subgroup_name` VARCHAR(32) NOT NULL, "
            + "`owner_uuid` VARCHAR(36) NOT NULL DEFAULT '', "
            + "`pvp_member` TINYINT(1) NOT NULL DEFAULT 0, "
            + "`explosion` TINYINT(1) NOT NULL DEFAULT 0, "
            + "`members_yaml` MEDIUMTEXT NOT NULL, "
            + "`roles_yaml` MEDIUMTEXT NOT NULL, "
            + "`created_at` BIGINT NOT NULL DEFAULT 0, "
            + "`updated_at` BIGINT NOT NULL DEFAULT 0, "
            + "PRIMARY KEY (`clan_key`, `subgroup_key`)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
      }
      this.dbTableReady = true;
   }

   private void initializeAndMigrateDatabase(ClanStorage.DbSettings settings) {
      try {
         ResilientJdbc.executeWithRetry(() -> {
            try (Connection conn = this.openConnection(settings)) {
               this.ensureTable(conn, settings);
               // Bestehende lokale Untergruppen (z. B. aus subgroups-data.yml) verlustfrei per INSERT IGNORE übernehmen
               Map<String, List<SubgroupData>> localSnapshot = this.snapshotAllForMigration();
               if (!localSnapshot.isEmpty()) {
                  String table = this.tableName(settings);
                  String insertIgnore = "INSERT IGNORE INTO `" + table + "` "
                     + "(`clan_key`,`subgroup_key`,`subgroup_name`,`owner_uuid`,`pvp_member`,`explosion`,`members_yaml`,`roles_yaml`,`created_at`,`updated_at`) "
                     + "VALUES (?,?,?,?,?,?,?,?,?,?)";
                  try (PreparedStatement ps = conn.prepareStatement(insertIgnore)) {
                     long now = System.currentTimeMillis();
                     for (Map.Entry<String, List<SubgroupData>> entry : localSnapshot.entrySet()) {
                        for (SubgroupData sub : entry.getValue()) {
                           ps.setString(1, entry.getKey());
                           ps.setString(2, sub.key);
                           ps.setString(3, sub.name);
                           ps.setString(4, sub.ownerId == null ? "" : sub.ownerId.toString());
                           ps.setInt(5, sub.pvpMember ? 1 : 0);
                           ps.setInt(6, sub.explosion ? 1 : 0);
                           ps.setString(7, serializeMembersYaml(sub));
                           ps.setString(8, serializeRolesYaml(sub));
                           ps.setLong(9, sub.createdAt);
                           ps.setLong(10, now);
                           ps.addBatch();
                        }
                     }
                     ps.executeBatch();
                  }
               }
            }
            return null;
         });
         int loaded = this.syncFromDatabaseDirect();
         this.plugin.getLogger().info("[Clan-Untergruppen] MySQL-Sync aktiv (Tabelle: " + this.tableName(settings) + ", " + loaded + " Untergruppen synchronisiert).");
      } catch (Exception ex) {
         this.plugin.getLogger().warning("[Clan-Untergruppen] MySQL-Sync konnte beim Start nicht initialisiert werden: " + ResilientJdbc.describeCompact(ex));
      }
   }

   private synchronized Map<String, List<SubgroupData>> snapshotAllForMigration() {
      Map<String, List<SubgroupData>> copy = new LinkedHashMap<>();
      for (Map.Entry<String, Map<String, SubgroupData>> entry : this.clans.entrySet()) {
         copy.put(entry.getKey(), new ArrayList<>(entry.getValue().values()));
      }
      return copy;
   }

   int syncFromDatabaseBlocking() {
      ClanStorage.DbSettings settings = this.dbSettings;
      if (settings == null || this.dbExecutor.isShutdown()) {
         return 0;
      }
      try {
         return this.dbExecutor.submit(this::syncFromDatabaseDirect).get(8L, TimeUnit.SECONDS);
      } catch (InterruptedException ex) {
         Thread.currentThread().interrupt();
         return -1;
      } catch (Exception ex) {
         return -1;
      }
   }

   private int syncFromDatabaseDirect() {
      ClanStorage.DbSettings settings = this.dbSettings;
      if (settings == null) {
         return 0;
      }
      try {
         Map<String, Map<String, SubgroupData>> fresh = ResilientJdbc.executeWithRetry(() -> {
            Map<String, Map<String, SubgroupData>> loaded = new LinkedHashMap<>();
            Set<String> defMemberPerms = this.defaultMemberPermissions();
            try (Connection conn = this.openConnection(settings)) {
               if (!this.dbTableReady) {
                  this.ensureTable(conn, settings);
               }
               String sql = "SELECT `clan_key`,`subgroup_key`,`subgroup_name`,`owner_uuid`,`pvp_member`,`explosion`,`members_yaml`,`roles_yaml`,`created_at` FROM `"
                  + this.tableName(settings) + "` ORDER BY `created_at` ASC";
               try (PreparedStatement ps = conn.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
                  while (rs.next()) {
                     String cKey = rs.getString(1);
                     String sKey = normalizeKey(rs.getString(2));
                     if (cKey == null || cKey.isBlank() || sKey.isEmpty()) {
                        continue;
                     }
                     String sName = rs.getString(3);
                     String rawOwner = rs.getString(4);
                     UUID ownerId = null;
                     if (rawOwner != null && !rawOwner.isBlank()) {
                        try {
                           ownerId = UUID.fromString(rawOwner.trim());
                        } catch (IllegalArgumentException ignored) {
                        }
                     }
                     SubgroupData data = new SubgroupData(sKey, (sName == null || sName.isBlank()) ? sKey : sName, ownerId, rs.getLong(9));
                     data.pvpMember = rs.getInt(5) != 0;
                     data.explosion = rs.getInt(6) != 0;
                     deserializeRolesYaml(rs.getString(8), data, defMemberPerms);
                     deserializeMembersYaml(rs.getString(7), data);
                     loaded.computeIfAbsent(cKey.toLowerCase(Locale.ROOT), k -> new LinkedHashMap<>()).put(sKey, data);
                  }
               }
            }
            return loaded;
         });
         int total = 0;
         synchronized (this) {
            this.clans.clear();
            this.clans.putAll(fresh);
            for (Map<String, SubgroupData> m : this.clans.values()) {
               total += m.size();
            }
            this.saveData();
         }
         return total;
      } catch (Exception ex) {
         if (!ResilientJdbc.isTransientConnectionError(ex)) {
            this.plugin.getLogger().warning("[Clan-Untergruppen] Datenbank-Sync fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
         return -1;
      }
   }

   void triggerAsyncSync() {
      this.triggerAsyncSync(null);
   }

   void triggerAsyncSync(Runnable onSyncedMainThread) {
      ClanStorage.DbSettings settings = this.dbSettings;
      if (settings != null && !this.dbExecutor.isShutdown()) {
         this.dbExecutor.execute(() -> {
            int res = this.syncFromDatabaseDirect();
            if (res >= 0 && onSyncedMainThread != null && this.plugin.isEnabled()) {
               org.bukkit.Bukkit.getScheduler().runTask(this.plugin, onSyncedMainThread);
            }
         });
      }
   }

   private void pushUpsertAsync(String clanKey, SubgroupData sub) {
      ClanStorage.DbSettings settings = this.dbSettings;
      if (settings == null || sub == null || this.dbExecutor.isShutdown()) {
         return;
      }
      final String cKey = clanKey.toLowerCase(Locale.ROOT);
      final String sKey = sub.key;
      final String sName = sub.name;
      final String ownerStr = sub.ownerId == null ? "" : sub.ownerId.toString();
      final int pvp = sub.pvpMember ? 1 : 0;
      final int expl = sub.explosion ? 1 : 0;
      final String membersYaml = serializeMembersYaml(sub);
      final String rolesYaml = serializeRolesYaml(sub);
      final long createdAt = sub.createdAt;
      final long updatedAt = System.currentTimeMillis();
      this.dbExecutor.execute(() -> {
         try {
            ResilientJdbc.executeWithRetry(() -> {
               try (Connection conn = this.openConnection(settings)) {
                  if (!this.dbTableReady) {
                     this.ensureTable(conn, settings);
                  }
                  String sql = "INSERT INTO `" + this.tableName(settings) + "` "
                     + "(`clan_key`,`subgroup_key`,`subgroup_name`,`owner_uuid`,`pvp_member`,`explosion`,`members_yaml`,`roles_yaml`,`created_at`,`updated_at`) "
                     + "VALUES (?,?,?,?,?,?,?,?,?,?) "
                     + "ON DUPLICATE KEY UPDATE `subgroup_name`=VALUES(`subgroup_name`), `owner_uuid`=VALUES(`owner_uuid`), "
                     + "`pvp_member`=VALUES(`pvp_member`), `explosion`=VALUES(`explosion`), "
                     + "`members_yaml`=VALUES(`members_yaml`), `roles_yaml`=VALUES(`roles_yaml`), `updated_at`=VALUES(`updated_at`)";
                  try (PreparedStatement ps = conn.prepareStatement(sql)) {
                     ps.setString(1, cKey);
                     ps.setString(2, sKey);
                     ps.setString(3, sName);
                     ps.setString(4, ownerStr);
                     ps.setInt(5, pvp);
                     ps.setInt(6, expl);
                     ps.setString(7, membersYaml);
                     ps.setString(8, rolesYaml);
                     ps.setLong(9, createdAt);
                     ps.setLong(10, updatedAt);
                     ps.executeUpdate();
                  }
               }
               return null;
            });
         } catch (Exception ex) {
            this.plugin.getLogger().warning("[Clan-Untergruppen] Speichern in Datenbank fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
      });
   }

   private void pushDeleteAsync(String clanKey, String subgroupKey) {
      ClanStorage.DbSettings settings = this.dbSettings;
      if (settings == null || this.dbExecutor.isShutdown()) {
         return;
      }
      final String cKey = clanKey.toLowerCase(Locale.ROOT);
      final String sKey = normalizeKey(subgroupKey);
      this.dbExecutor.execute(() -> {
         try {
            ResilientJdbc.executeWithRetry(() -> {
               try (Connection conn = this.openConnection(settings)) {
                  if (!this.dbTableReady) {
                     this.ensureTable(conn, settings);
                  }
                  try (PreparedStatement ps = conn.prepareStatement("DELETE FROM `" + this.tableName(settings) + "` WHERE `clan_key`=? AND `subgroup_key`=?")) {
                     ps.setString(1, cKey);
                     ps.setString(2, sKey);
                     ps.executeUpdate();
                  }
               }
               return null;
            });
         } catch (Exception ex) {
            this.plugin.getLogger().warning("[Clan-Untergruppen] Löschen in Datenbank fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
      });
   }

   private void pushDeleteClanAsync(String clanKey) {
      ClanStorage.DbSettings settings = this.dbSettings;
      if (settings == null || this.dbExecutor.isShutdown()) {
         return;
      }
      final String cKey = clanKey.toLowerCase(Locale.ROOT);
      this.dbExecutor.execute(() -> {
         try {
            ResilientJdbc.executeWithRetry(() -> {
               try (Connection conn = this.openConnection(settings)) {
                  if (!this.dbTableReady) {
                     this.ensureTable(conn, settings);
                  }
                  try (PreparedStatement ps = conn.prepareStatement("DELETE FROM `" + this.tableName(settings) + "` WHERE `clan_key`=?")) {
                     ps.setString(1, cKey);
                     ps.executeUpdate();
                  }
               }
               return null;
            });
         } catch (Exception ex) {
            this.plugin.getLogger().warning("[Clan-Untergruppen] Clan-Bereinigung in Datenbank fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
      });
   }

   private void pushRenameClanAsync(String oldClanKey, String newClanKey) {
      ClanStorage.DbSettings settings = this.dbSettings;
      if (settings == null || this.dbExecutor.isShutdown()) {
         return;
      }
      final String oldK = oldClanKey.toLowerCase(Locale.ROOT);
      final String newK = newClanKey.toLowerCase(Locale.ROOT);
      this.dbExecutor.execute(() -> {
         try {
            ResilientJdbc.executeWithRetry(() -> {
               try (Connection conn = this.openConnection(settings)) {
                  if (!this.dbTableReady) {
                     this.ensureTable(conn, settings);
                  }
                  try (PreparedStatement ps = conn.prepareStatement("UPDATE `" + this.tableName(settings) + "` SET `clan_key`=? WHERE `clan_key`=?")) {
                     ps.setString(1, newK);
                     ps.setString(2, oldK);
                     ps.executeUpdate();
                  }
               }
               return null;
            });
         } catch (Exception ex) {
            this.plugin.getLogger().warning("[Clan-Untergruppen] Clan-Umbenennung in Datenbank fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
      });
   }

   static String serializeMembersYaml(SubgroupData sub) {
      YamlConfiguration yaml = new YamlConfiguration();
      List<String> list = new ArrayList<>();
      for (UUID id : sub.members) {
         list.add(id.toString());
      }
      yaml.set("members", list);
      for (Map.Entry<UUID, String> entry : sub.memberRoles.entrySet()) {
         if (sub.members.contains(entry.getKey())) {
            yaml.set("member-roles." + entry.getKey(), entry.getValue());
         }
      }
      return yaml.saveToString();
   }

   static void deserializeMembersYaml(String raw, SubgroupData data) {
      if (raw == null || raw.isBlank()) {
         return;
      }
      YamlConfiguration yaml = new YamlConfiguration();
      try {
         yaml.loadFromString(raw);
      } catch (InvalidConfigurationException ignored) {
         return;
      }
      for (String mStr : yaml.getStringList("members")) {
         try {
            UUID id = UUID.fromString(mStr.trim());
            if (!id.equals(data.ownerId)) {
               data.members.add(id);
            }
         } catch (IllegalArgumentException ignored) {
         }
      }
      ConfigurationSection mr = yaml.getConfigurationSection("member-roles");
      if (mr != null) {
         for (String uuidStr : mr.getKeys(false)) {
            try {
               UUID id = UUID.fromString(uuidStr.trim());
               String assigned = normalizeKey(mr.getString(uuidStr, ROLE_MEMBER));
               if (data.members.contains(id) && data.roles.containsKey(assigned) && !ROLE_OWNER.equals(assigned)) {
                  data.memberRoles.put(id, assigned);
               }
            } catch (IllegalArgumentException ignored) {
            }
         }
      }
      for (UUID id : data.members) {
         data.memberRoles.putIfAbsent(id, ROLE_MEMBER);
      }
   }

   static String serializeRolesYaml(SubgroupData sub) {
      YamlConfiguration yaml = new YamlConfiguration();
      for (SubgroupRole role : sub.roles.values()) {
         String base = "roles." + role.key;
         yaml.set(base + ".name", role.name);
         yaml.set(base + ".weight", role.weight);
         yaml.set(base + ".system", role.system);
         yaml.set(base + ".permissions", new ArrayList<>(role.permissions));
      }
      return yaml.saveToString();
   }

   static void deserializeRolesYaml(String raw, SubgroupData data, Set<String> defMemberPerms) {
      if (raw != null && !raw.isBlank()) {
         YamlConfiguration yaml = new YamlConfiguration();
         try {
            yaml.loadFromString(raw);
            ConfigurationSection rolesSec = yaml.getConfigurationSection("roles");
            if (rolesSec != null) {
               for (String rKey : rolesSec.getKeys(false)) {
                  ConfigurationSection rs = rolesSec.getConfigurationSection(rKey);
                  if (rs == null) {
                     continue;
                  }
                  String normKey = normalizeKey(rKey);
                  String rName = rs.getString("name", rKey);
                  int weight = rs.getInt("weight", MEMBER_WEIGHT);
                  boolean system = rs.getBoolean("system", ROLE_OWNER.equals(normKey) || ROLE_MEMBER.equals(normKey));
                  Set<String> perms = new LinkedHashSet<>();
                  for (String p : rs.getStringList("permissions")) {
                     String low = p == null ? "" : p.trim().toLowerCase(Locale.ROOT);
                     if (SUBGROUP_PERMISSIONS.contains(low)) {
                        perms.add(low);
                     }
                  }
                  data.roles.put(normKey, new SubgroupRole(normKey, rName, weight, perms, system));
               }
            }
         } catch (InvalidConfigurationException ignored) {
         }
      }
      data.ensureSystemRoles(defMemberPerms);
   }

   synchronized void reloadConfig(boolean mainClanSubgroupsEnabled) {
      File parent = this.configFile.getParentFile();
      if (parent != null && !parent.exists()) {
         parent.mkdirs();
      }
      if (!this.configFile.isFile()) {
         if (!mainClanSubgroupsEnabled) {
            this.config = new YamlConfiguration();
            this.config.set("enabled", false);
            return;
         }
         try (var in = this.plugin.getResource("features/clans/subgroups.yml")) {
            if (in != null) {
               Files.copy(in, this.configFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
         } catch (IOException ex) {
            this.plugin.getLogger().warning("[Clan-Untergruppen] Standard-Config konnte nicht kopiert werden: " + ex.getMessage());
         }
      }
      this.config = YamlConfiguration.loadConfiguration(this.configFile);
      ConfigDefaults.merge(this.plugin, this.config, "features/clans/subgroups.yml");
      try {
         this.config.save(this.configFile);
      } catch (IOException ex) {
         this.plugin.getLogger().warning("[Clan-Untergruppen] subgroups.yml konnte nicht gespeichert werden: " + ex.getMessage());
      }
   }

   boolean isEnabled() {
      return this.config != null && this.config.getBoolean("enabled", true);
   }

   int maxSubgroupsPerClan() {
      return Math.max(0, Math.min(21, this.config.getInt("max-subgroups-per-clan", 5)));
   }

   int maxChunksPerSubgroup() {
      return Math.max(0, this.config.getInt("max-chunks-per-subgroup", 10));
   }

   int maxMembersPerSubgroup() {
      return Math.max(0, Math.min(21, this.config.getInt("max-members-per-subgroup", 15)));
   }

   int maxRolesPerSubgroup() {
      return Math.max(1, Math.min(20, this.config.getInt("max-roles-per-subgroup", 8)));
   }

   boolean strictMainClanPermissionCap() {
      return this.config != null && this.config.getBoolean("strict-main-clan-permission-cap", false);
   }

   boolean defaultPvpMember() {
      return this.config != null && this.config.getBoolean("default-settings.pvp-member", false);
   }

   boolean defaultExplosion() {
      return this.config != null && this.config.getBoolean("default-settings.explosion", false);
   }

   Set<String> defaultMemberPermissions() {
      Set<String> perms = new LinkedHashSet<>();
      if (this.config != null) {
         for (String raw : this.config.getStringList("default-member-permissions")) {
            String key = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if (SUBGROUP_PERMISSIONS.contains(key)) {
               perms.add(key);
            }
         }
      }
      if (perms.isEmpty()) {
         perms.add("members_view");
         perms.add("roles_view");
      }
      return perms;
   }

   int minNameLength() {
      return Math.max(1, Math.min(16, this.config.getInt("min-name-length", 2)));
   }

   int maxNameLength() {
      return Math.max(this.minNameLength(), Math.min(32, this.config.getInt("max-name-length", 20)));
   }

   String defaultIconName() {
      String raw = this.config == null ? "CYAN_BANNER" : this.config.getString("default-icon", "CYAN_BANNER");
      Material mat = raw == null ? null : Material.matchMaterial(raw.trim().toUpperCase(Locale.ROOT));
      return (mat != null && mat.isItem()) ? mat.name() : "CYAN_BANNER";
   }

   String message(String key, String fallback) {
      if (this.config == null) {
         return fallback;
      }
      return this.config.getString("messages." + key, fallback);
   }

   static String permissionLabel(String perm) {
      return switch (perm) {
         case "members_view" -> "Mitglieder anzeigen";
         case "members_manage" -> "Mitglieder verwalten";
         case "roles_view" -> "Rollen ansehen";
         case "roles_edit" -> "Rollen erstellen/bearbeiten";
         case "role_assign" -> "Rollen vergeben";
         case "chunks" -> "Untergruppen-Chunks";
         case "rename" -> "Untergruppe umbenennen";
         case "settings" -> "Einstellungen (PvP/Expl.)";
         default -> perm;
      };
   }

   /** Zuordnung von Untergruppen-Permission zur entsprechenden Haupt-Clan-Permission (für strict-main-clan-permission-cap). */
   static String mappedMainClanPermission(String subPerm) {
      if (subPerm == null) {
         return "";
      }
      return switch (subPerm.toLowerCase(Locale.ROOT)) {
         case "members_view" -> "members_view";
         case "members_manage" -> "invite";
         case "roles_view" -> "roles_view";
         case "roles_edit" -> "roles_edit";
         case "role_assign" -> "role_assign";
         case "chunks" -> "chunks";
         case "rename" -> "rename";
         case "settings" -> "settings";
         default -> "";
      };
   }

   /** Prüft, ob ein Untergruppen-Setting vom Haupt-Clan-Setting abhängt (PvP Member: ja, Explosionen: nein/eigenständig). */
   static boolean settingDependsOnMainClan(String setting) {
      if (setting == null) {
         return true;
      }
      return switch (setting.toLowerCase(Locale.ROOT)) {
         case "explosion", "explosions", "tnt" -> false;
         default -> true;
      };
   }

   /** Effektives Setting einer Untergruppe: PvP Member achtet auf Haupt-Clan (AUS sperrt); Explosionen gelten eigenständig. */
   static boolean effectiveSetting(String setting, boolean mainClanEnabled, boolean subgroupEnabled) {
      return settingDependsOnMainClan(setting) ? (mainClanEnabled && subgroupEnabled) : subgroupEnabled;
   }

   /** Rückwärtskompatible Überladung für hauptabhängige Settings (z. B. PvP Member). */
   static boolean effectiveSetting(boolean mainClanEnabled, boolean subgroupEnabled) {
      return mainClanEnabled && subgroupEnabled;
   }

   static String normalizeKey(String name) {
      if (name == null) {
         return "";
      }
      return name.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "_");
   }

   static String validateName(String raw, int minLen, int maxLen) {
      if (raw == null) {
         return null;
      }
      String clean = raw.replaceAll("[§&][0-9a-fk-orA-FK-OR]", "").trim().replaceAll("\\s+", " ");
      if (clean.length() < minLen || clean.length() > maxLen) {
         return null;
      }
      if (!ALLOWED_NAME_CHARS.matcher(clean).matches()) {
         return null;
      }
      return clean;
   }

   static String validateRoleName(String raw) {
      if (raw == null) {
         return null;
      }
      String clean = raw.replaceAll("[§&][0-9a-fk-orA-FK-OR]", "").trim();
      if (!ALLOWED_ROLE_CHARS.matcher(clean).matches()) {
         return null;
      }
      String low = clean.toLowerCase(Locale.ROOT);
      if (low.equals(ROLE_OWNER) || low.equals(ROLE_MEMBER) || low.equals("besitzer") || low.equals("mitglied")) {
         return null;
      }
      return clean;
   }

   String validateName(String raw) {
      return validateName(raw, this.minNameLength(), this.maxNameLength());
   }

   static boolean canEditSubgroup(UUID actorId, boolean hasSubgroupsPermission, SubgroupData subgroup) {
      if (actorId == null || subgroup == null) {
         return false;
      }
      if (hasSubgroupsPermission) {
         return true;
      }
      return actorId.equals(subgroup.ownerId);
   }

   /** Nur Besitzer, Clan-Owner oder Rollen mit Haupt-Clan-Permission 'subgroups' dürfen eine Untergruppe löschen. */
   static boolean canDeleteSubgroup(UUID actorId, boolean hasSubgroupsPermission, SubgroupData subgroup) {
      return canEditSubgroup(actorId, hasSubgroupsPermission, subgroup);
   }

   /**
    * Prüft, ob ein Spieler eine bestimmte Untergruppen-Permission besitzt:
    * - Untergruppen-Besitzer, Clan-Owner & 'subgroups'-Rolle besitzen sie immer.
    * - Untergruppen-Mitglieder besitzen sie über ihre Untergruppen-Rolle (bei strictMainCap zusätzlich durch Haupt-Clan-Recht begrenzt).
    */
   static boolean hasSubgroupPermission(
      UUID actorId,
      boolean hasMainSubgroupsPerm,
      boolean hasMappedMainPerm,
      boolean strictMainCap,
      SubgroupData subgroup,
      String permission
   ) {
      if (actorId == null || subgroup == null || permission == null || permission.isEmpty()) {
         return false;
      }
      if (hasMainSubgroupsPerm || actorId.equals(subgroup.ownerId)) {
         return true;
      }
      if (!subgroup.members.contains(actorId)) {
         return false;
      }
      SubgroupRole role = subgroup.roleOf(actorId);
      if (role == null || !role.permissions.contains(permission)) {
         return false;
      }
      return !strictMainCap || hasMappedMainPerm;
   }

   static int actorWeight(UUID actorId, boolean hasMainSubgroupsPerm, SubgroupData subgroup) {
      if (actorId == null || subgroup == null) {
         return 0;
      }
      if (hasMainSubgroupsPerm || actorId.equals(subgroup.ownerId)) {
         return OWNER_WEIGHT;
      }
      if (!subgroup.members.contains(actorId)) {
         return 0;
      }
      SubgroupRole role = subgroup.roleOf(actorId);
      return role == null ? MEMBER_WEIGHT : role.weight;
   }

   static boolean canBuildInSubgroup(UUID actorId, boolean hasSubgroupsPermission, SubgroupData subgroup) {
      if (actorId == null || subgroup == null) {
         return false;
      }
      if (hasSubgroupsPermission || actorId.equals(subgroup.ownerId)) {
         return true;
      }
      return subgroup.members.contains(actorId);
   }

   /**
    * Formatiert eine @clan-Chatnachricht:
    * - Ohne Untergruppe: [Clan] <clan_role> <Spieler>: <Nachricht>
    * - Mit Untergruppe:  [Clan] <clan_role> [<Untergruppe>] <subgroup_role> <Spieler>: <Nachricht>
    */
   static String formatClanChatTemplate(
      String template,
      String clanRoleName,
      String subgroupName,
      String subgroupRoleName,
      String playerName,
      String messageToken
   ) {
      String base = (template == null || template.isBlank())
         ? "&8[&dClan&8] &7%role% &f%player%&8: &f%message%"
         : template;
      String safeClanRole = clanRoleName == null ? "" : clanRoleName;
      String safeSub = subgroupName == null ? "" : subgroupName.trim();
      String safeSubRole = (subgroupRoleName == null || subgroupRoleName.isBlank()) ? "Mitglied" : subgroupRoleName.trim();

      boolean hasSub = !safeSub.isEmpty();
      String subSegment = hasSub ? (" &8[&b" + safeSub + "&8] &7" + safeSubRole) : "";
      String result;
      if (base.contains("%subgroup%") || base.contains("%subgroup_role%")) {
         result = base
            .replace("%role%", safeClanRole)
            .replace("%subgroup%", hasSub ? safeSub : "")
            .replace("%subgroup_role%", hasSub ? safeSubRole : "");
      } else if (base.contains("%role%")) {
         result = base.replace("%role%", safeClanRole + subSegment);
      } else {
         result = base + subSegment;
      }
      return result
         .replace("%player%", playerName == null ? "" : playerName)
         .replace("%message%", messageToken == null ? "" : messageToken);
   }

   synchronized SubgroupData findSubgroupOfPlayer(String clanKey, UUID playerId) {
      return this.findOtherSubgroupOfPlayer(clanKey, playerId, null);
   }

   synchronized SubgroupData findOtherSubgroupOfPlayer(String clanKey, UUID playerId, String excludedSubgroupKey) {
      if (clanKey == null || clanKey.isBlank() || playerId == null) {
         return null;
      }
      Map<String, SubgroupData> map = this.clans.get(clanKey.toLowerCase(Locale.ROOT));
      if (map == null || map.isEmpty()) {
         return null;
      }
      String excluded = excludedSubgroupKey == null ? "" : normalizeKey(excludedSubgroupKey);
      for (SubgroupData sub : map.values()) {
         if (!excluded.isEmpty() && excluded.equals(sub.key)) {
            continue;
         }
         if (playerId.equals(sub.ownerId) || sub.members.contains(playerId)) {
            return sub;
         }
      }
      return null;
   }

   synchronized List<SubgroupData> listSubgroups(String clanKey) {
      if (clanKey == null || clanKey.isBlank()) {
         return List.of();
      }
      Map<String, SubgroupData> map = this.clans.get(clanKey.toLowerCase(Locale.ROOT));
      if (map == null || map.isEmpty()) {
         return List.of();
      }
      return new ArrayList<>(map.values());
   }

   synchronized SubgroupData getSubgroup(String clanKey, String subgroupKey) {
      if (clanKey == null || subgroupKey == null) {
         return null;
      }
      Map<String, SubgroupData> map = this.clans.get(clanKey.toLowerCase(Locale.ROOT));
      return map == null ? null : map.get(normalizeKey(subgroupKey));
   }

   synchronized boolean isSubgroupSettingEnabled(String clanKey, String subgroupKey, String setting) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || setting == null) {
         return false;
      }
      return switch (setting.toLowerCase(Locale.ROOT)) {
         case "pvp_member", "pvpmember" -> sub.pvpMember;
         case "explosion" -> sub.explosion;
         default -> false;
      };
   }

   synchronized boolean toggleSubgroupSetting(String clanKey, String subgroupKey, String setting) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || setting == null) {
         return false;
      }
      boolean next;
      switch (setting.toLowerCase(Locale.ROOT)) {
         case "pvp_member", "pvpmember" -> {
            sub.pvpMember = !sub.pvpMember;
            next = sub.pvpMember;
         }
         case "explosion" -> {
            sub.explosion = !sub.explosion;
            next = sub.explosion;
         }
         default -> {
            return false;
         }
      }
      this.saveData();
      this.pushUpsertAsync(clanKey, sub);
      return next;
   }

   synchronized SubgroupData createSubgroup(String clanKey, String name, UUID ownerId) {
      String cKey = clanKey.toLowerCase(Locale.ROOT);
      String sKey = normalizeKey(name);
      if (sKey.isEmpty()) {
         return null;
      }
      if (ownerId != null && this.findSubgroupOfPlayer(cKey, ownerId) != null) {
         return null;
      }
      Map<String, SubgroupData> map = this.clans.computeIfAbsent(cKey, k -> new LinkedHashMap<>());
      if (map.containsKey(sKey)) {
         return null;
      }
      SubgroupData created = new SubgroupData(sKey, name, ownerId, System.currentTimeMillis());
      created.pvpMember = this.defaultPvpMember();
      created.explosion = this.defaultExplosion();
      created.ensureSystemRoles(this.defaultMemberPermissions());
      map.put(sKey, created);
      this.saveData();
      this.pushUpsertAsync(cKey, created);
      return created;
   }

   synchronized SubgroupData deleteSubgroup(String clanKey, String subgroupKey) {
      if (clanKey == null || subgroupKey == null) {
         return null;
      }
      String cKey = clanKey.toLowerCase(Locale.ROOT);
      Map<String, SubgroupData> map = this.clans.get(cKey);
      if (map == null) {
         return null;
      }
      SubgroupData removed = map.remove(normalizeKey(subgroupKey));
      if (removed != null) {
         if (map.isEmpty()) {
            this.clans.remove(cKey);
         }
         this.saveData();
         this.pushDeleteAsync(cKey, removed.key);
      }
      return removed;
   }

   synchronized RenameOutcome renameSubgroup(String clanKey, String oldSubKey, String newName) {
      String cKey = clanKey.toLowerCase(Locale.ROOT);
      Map<String, SubgroupData> map = this.clans.get(cKey);
      if (map == null) {
         return new RenameOutcome(false, null, "NOT_FOUND");
      }
      String oldKey = normalizeKey(oldSubKey);
      SubgroupData existing = map.get(oldKey);
      if (existing == null) {
         return new RenameOutcome(false, null, "NOT_FOUND");
      }
      String newKey = normalizeKey(newName);
      if (newKey.isEmpty()) {
         return new RenameOutcome(false, null, "INVALID");
      }
      if (!newKey.equals(oldKey) && map.containsKey(newKey)) {
         return new RenameOutcome(false, null, "EXISTS");
      }
      SubgroupData updated = new SubgroupData(newKey, newName, existing.ownerId, existing.createdAt);
      updated.members.addAll(existing.members);
      updated.memberRoles.putAll(existing.memberRoles);
      updated.roles.putAll(existing.roles);
      updated.pvpMember = existing.pvpMember;
      updated.explosion = existing.explosion;
      updated.ensureSystemRoles(this.defaultMemberPermissions());
      map.remove(oldKey);
      map.put(newKey, updated);
      this.saveData();
      if (!newKey.equals(oldKey)) {
         this.pushDeleteAsync(cKey, oldKey);
      }
      this.pushUpsertAsync(cKey, updated);
      return new RenameOutcome(true, updated, "OK");
   }

   synchronized boolean setOwner(String clanKey, String subgroupKey, UUID newOwnerId) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || newOwnerId == null) {
         return false;
      }
      if (this.findOtherSubgroupOfPlayer(clanKey, newOwnerId, sub.key) != null) {
         return false;
      }
      UUID previousOwner = sub.ownerId;
      sub.ownerId = newOwnerId;
      sub.members.remove(newOwnerId);
      sub.memberRoles.remove(newOwnerId);
      if (previousOwner != null && !previousOwner.equals(newOwnerId)) {
         sub.members.add(previousOwner);
         sub.memberRoles.put(previousOwner, ROLE_MEMBER);
      }
      this.saveData();
      this.pushUpsertAsync(clanKey, sub);
      return true;
   }

   synchronized boolean addMember(String clanKey, String subgroupKey, UUID memberId) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || memberId == null) {
         return false;
      }
      if (memberId.equals(sub.ownerId) || sub.members.contains(memberId)) {
         return false;
      }
      if (this.findOtherSubgroupOfPlayer(clanKey, memberId, sub.key) != null) {
         return false;
      }
      sub.members.add(memberId);
      sub.memberRoles.put(memberId, ROLE_MEMBER);
      this.saveData();
      this.pushUpsertAsync(clanKey, sub);
      return true;
   }

   synchronized boolean removeMember(String clanKey, String subgroupKey, UUID memberId) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || memberId == null) {
         return false;
      }
      if (!sub.members.remove(memberId)) {
         return false;
      }
      sub.memberRoles.remove(memberId);
      this.saveData();
      this.pushUpsertAsync(clanKey, sub);
      return true;
   }

   // ------------------------------------------------------------------ Untergruppen-Rollen

   synchronized SubgroupRole createRole(String clanKey, String subgroupKey, String roleName, int weight) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null) {
         return null;
      }
      sub.ensureSystemRoles(this.defaultMemberPermissions());
      String rKey = normalizeKey(roleName);
      if (rKey.isEmpty() || sub.roles.containsKey(rKey)) {
         return null;
      }
      int safeWeight = Math.max(MEMBER_WEIGHT + 1, Math.min(OWNER_WEIGHT - 1, weight));
      SubgroupRole role = new SubgroupRole(rKey, roleName, safeWeight, new LinkedHashSet<>(this.defaultMemberPermissions()), false);
      sub.roles.put(rKey, role);
      this.saveData();
      this.pushUpsertAsync(clanKey, sub);
      return role;
   }

   synchronized boolean deleteRole(String clanKey, String subgroupKey, String roleKey) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || roleKey == null) {
         return false;
      }
      String rKey = normalizeKey(roleKey);
      SubgroupRole role = sub.roles.get(rKey);
      if (role == null || role.system) {
         return false;
      }
      sub.roles.remove(rKey);
      for (Map.Entry<UUID, String> entry : sub.memberRoles.entrySet()) {
         if (rKey.equals(entry.getValue())) {
            entry.setValue(ROLE_MEMBER);
         }
      }
      this.saveData();
      this.pushUpsertAsync(clanKey, sub);
      return true;
   }

   synchronized boolean toggleRolePermission(String clanKey, String subgroupKey, String roleKey, String perm) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || roleKey == null || perm == null || !SUBGROUP_PERMISSIONS.contains(perm)) {
         return false;
      }
      sub.ensureSystemRoles(this.defaultMemberPermissions());
      SubgroupRole role = sub.roles.get(normalizeKey(roleKey));
      if (role == null || ROLE_OWNER.equals(role.key)) {
         return false;
      }
      if (role.permissions.contains(perm)) {
         role.permissions.remove(perm);
      } else {
         role.permissions.add(perm);
      }
      this.saveData();
      this.pushUpsertAsync(clanKey, sub);
      return true;
   }

   synchronized boolean setRolePermission(String clanKey, String subgroupKey, String roleKey, String perm, boolean enabled) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || roleKey == null || perm == null || !SUBGROUP_PERMISSIONS.contains(perm)) {
         return false;
      }
      sub.ensureSystemRoles(this.defaultMemberPermissions());
      SubgroupRole role = sub.roles.get(normalizeKey(roleKey));
      if (role == null || ROLE_OWNER.equals(role.key)) {
         return false;
      }
      if (enabled) {
         role.permissions.add(perm);
      } else {
         role.permissions.remove(perm);
      }
      this.saveData();
      this.pushUpsertAsync(clanKey, sub);
      return true;
   }

   synchronized boolean setRoleWeight(String clanKey, String subgroupKey, String roleKey, int targetWeight, int actorMaxWeight) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || roleKey == null) {
         return false;
      }
      SubgroupRole role = sub.roles.get(normalizeKey(roleKey));
      if (role == null || role.system) {
         return false;
      }
      int maxAllowed = Math.min(OWNER_WEIGHT - 1, actorMaxWeight - 1);
      if (targetWeight <= MEMBER_WEIGHT || targetWeight > maxAllowed) {
         return false;
      }
      role.weight = targetWeight;
      this.saveData();
      this.pushUpsertAsync(clanKey, sub);
      return true;
   }

   synchronized boolean adjustRoleWeight(String clanKey, String subgroupKey, String roleKey, int delta, int actorMaxWeight) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || roleKey == null) {
         return false;
      }
      SubgroupRole role = sub.roles.get(normalizeKey(roleKey));
      if (role == null || role.system) {
         return false;
      }
      int maxAllowed = Math.min(OWNER_WEIGHT - 1, actorMaxWeight - 1);
      int next = Math.max(MEMBER_WEIGHT + 1, Math.min(maxAllowed, role.weight + delta));
      if (next == role.weight) {
         return false;
      }
      role.weight = next;
      this.saveData();
      this.pushUpsertAsync(clanKey, sub);
      return true;
   }

   synchronized boolean assignRole(String clanKey, String subgroupKey, UUID memberId, String roleKey) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || memberId == null || !sub.members.contains(memberId)) {
         return false;
      }
      sub.ensureSystemRoles(this.defaultMemberPermissions());
      String rKey = normalizeKey(roleKey);
      SubgroupRole role = sub.roles.get(rKey);
      if (role == null || ROLE_OWNER.equals(role.key)) {
         return false;
      }
      sub.memberRoles.put(memberId, role.key);
      this.saveData();
      this.pushUpsertAsync(clanKey, sub);
      return true;
   }

   // ------------------------------------------------------------------ Clan-Lifecycle-Hooks

   synchronized void removePlayerFromClan(String clanKey, UUID playerId) {
      if (clanKey == null || playerId == null) {
         return;
      }
      String cKey = clanKey.toLowerCase(Locale.ROOT);
      Map<String, SubgroupData> map = this.clans.get(cKey);
      if (map == null || map.isEmpty()) {
         return;
      }
      boolean changed = false;
      for (SubgroupData sub : map.values()) {
         boolean subChanged = false;
         if (sub.members.remove(playerId)) {
            sub.memberRoles.remove(playerId);
            subChanged = true;
         }
         if (playerId.equals(sub.ownerId)) {
            if (!sub.members.isEmpty()) {
               UUID nextOwner = sub.members.iterator().next();
               sub.members.remove(nextOwner);
               sub.memberRoles.remove(nextOwner);
               sub.ownerId = nextOwner;
            } else {
               sub.ownerId = null;
            }
            subChanged = true;
         }
         if (subChanged) {
            changed = true;
            this.pushUpsertAsync(cKey, sub);
         }
      }
      if (changed) {
         this.saveData();
      }
   }

   synchronized void removeClan(String clanKey) {
      if (clanKey == null || clanKey.isBlank()) {
         return;
      }
      String cKey = clanKey.toLowerCase(Locale.ROOT);
      this.pushDeleteClanAsync(cKey);
      if (this.clans.remove(cKey) != null) {
         this.saveData();
      }
   }

   synchronized void renameClan(String oldClanKey, String newClanKey) {
      if (oldClanKey == null || newClanKey == null) {
         return;
      }
      String oldK = oldClanKey.toLowerCase(Locale.ROOT);
      String newK = newClanKey.toLowerCase(Locale.ROOT);
      if (oldK.equals(newK)) {
         return;
      }
      this.pushRenameClanAsync(oldK, newK);
      Map<String, SubgroupData> existing = this.clans.remove(oldK);
      if (existing != null) {
         this.clans.put(newK, existing);
         this.saveData();
      }
   }

   synchronized void pruneOrphanClans(Set<String> validClanKeys) {
      if (validClanKeys == null) {
         return;
      }
      Set<String> lower = new LinkedHashSet<>();
      for (String k : validClanKeys) {
         if (k != null) {
            lower.add(k.toLowerCase(Locale.ROOT));
         }
      }
      List<String> toRemove = new ArrayList<>();
      for (String k : this.clans.keySet()) {
         if (!lower.contains(k)) {
            toRemove.add(k);
         }
      }
      if (!toRemove.isEmpty()) {
         for (String k : toRemove) {
            this.clans.remove(k);
            this.pushDeleteClanAsync(k);
         }
         this.saveData();
      }
   }

   private synchronized void loadData() {
      this.clans.clear();
      if (!this.dataFile.isFile()) {
         return;
      }
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(this.dataFile);
      ConfigurationSection clansSec = yaml.getConfigurationSection("clans");
      if (clansSec == null) {
         return;
      }
      Set<String> defMemberPerms = this.defaultMemberPermissions();
      for (String clanKey : clansSec.getKeys(false)) {
         ConfigurationSection clanSec = clansSec.getConfigurationSection(clanKey);
         if (clanSec == null) {
            continue;
         }
         Map<String, SubgroupData> map = new LinkedHashMap<>();
         for (String subKey : clanSec.getKeys(false)) {
            ConfigurationSection s = clanSec.getConfigurationSection(subKey);
            if (s == null) {
               continue;
            }
            String name = s.getString("name", subKey);
            UUID ownerId = null;
            String rawOwner = s.getString("owner", "");
            if (rawOwner != null && !rawOwner.isBlank()) {
               try {
                  ownerId = UUID.fromString(rawOwner.trim());
               } catch (IllegalArgumentException ignored) {
               }
            }
            long createdAt = s.getLong("created-at", 0L);
            String normalized = normalizeKey(subKey);
            SubgroupData data = new SubgroupData(normalized, name, ownerId, createdAt);
            data.pvpMember = s.getBoolean("settings.pvp-member", this.defaultPvpMember());
            data.explosion = s.getBoolean("settings.explosion", this.defaultExplosion());

            ConfigurationSection rolesSec = s.getConfigurationSection("roles");
            if (rolesSec != null) {
               for (String rKey : rolesSec.getKeys(false)) {
                  ConfigurationSection rs = rolesSec.getConfigurationSection(rKey);
                  if (rs == null) {
                     continue;
                  }
                  String normRKey = normalizeKey(rKey);
                  String rName = rs.getString("name", rKey);
                  int weight = rs.getInt("weight", MEMBER_WEIGHT);
                  boolean system = rs.getBoolean("system", ROLE_OWNER.equals(normRKey) || ROLE_MEMBER.equals(normRKey));
                  Set<String> perms = new LinkedHashSet<>();
                  for (String p : rs.getStringList("permissions")) {
                     String low = p == null ? "" : p.trim().toLowerCase(Locale.ROOT);
                     if (SUBGROUP_PERMISSIONS.contains(low)) {
                        perms.add(low);
                     }
                  }
                  data.roles.put(normRKey, new SubgroupRole(normRKey, rName, weight, perms, system));
               }
            }
            data.ensureSystemRoles(defMemberPerms);

            for (String mStr : s.getStringList("members")) {
               try {
                  UUID mId = UUID.fromString(mStr.trim());
                  if (!mId.equals(ownerId)) {
                     data.members.add(mId);
                  }
               } catch (IllegalArgumentException ignored) {
               }
            }
            ConfigurationSection mrSec = s.getConfigurationSection("member-roles");
            if (mrSec != null) {
               for (String uuidStr : mrSec.getKeys(false)) {
                  try {
                     UUID mId = UUID.fromString(uuidStr.trim());
                     String assigned = normalizeKey(mrSec.getString(uuidStr, ROLE_MEMBER));
                     if (data.members.contains(mId) && data.roles.containsKey(assigned) && !ROLE_OWNER.equals(assigned)) {
                        data.memberRoles.put(mId, assigned);
                     }
                  } catch (IllegalArgumentException ignored) {
                  }
               }
            }
            for (UUID mId : data.members) {
               data.memberRoles.putIfAbsent(mId, ROLE_MEMBER);
            }
            map.put(normalized, data);
         }
         if (!map.isEmpty()) {
            this.clans.put(clanKey.toLowerCase(Locale.ROOT), map);
         }
      }
   }

   synchronized void saveData() {
      YamlConfiguration yaml = new YamlConfiguration();
      for (Map.Entry<String, Map<String, SubgroupData>> clanEntry : this.clans.entrySet()) {
         for (SubgroupData sub : clanEntry.getValue().values()) {
            String base = "clans." + clanEntry.getKey() + "." + sub.key;
            yaml.set(base + ".name", sub.name);
            yaml.set(base + ".owner", sub.ownerId == null ? "" : sub.ownerId.toString());
            yaml.set(base + ".settings.pvp-member", sub.pvpMember);
            yaml.set(base + ".settings.explosion", sub.explosion);
            List<String> memberStrings = new ArrayList<>();
            for (UUID mId : sub.members) {
               memberStrings.add(mId.toString());
            }
            yaml.set(base + ".members", memberStrings);
            for (Map.Entry<UUID, String> mr : sub.memberRoles.entrySet()) {
               if (sub.members.contains(mr.getKey())) {
                  yaml.set(base + ".member-roles." + mr.getKey(), mr.getValue());
               }
            }
            for (SubgroupRole role : sub.roles.values()) {
               String rBase = base + ".roles." + role.key;
               yaml.set(rBase + ".name", role.name);
               yaml.set(rBase + ".weight", role.weight);
               yaml.set(rBase + ".system", role.system);
               yaml.set(rBase + ".permissions", new ArrayList<>(role.permissions));
            }
            yaml.set(base + ".created-at", sub.createdAt);
         }
      }
      Path target = this.dataFile.toPath();
      Path temp = null;
      try {
         Path parent = target.getParent();
         if (parent != null) {
            Files.createDirectories(parent);
         }
         temp = Files.createTempFile(parent, "subgroups-data-", ".tmp");
         yaml.save(temp.toFile());
         try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
         } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
         }
      } catch (IOException ex) {
         this.plugin.getLogger().severe("[Clan-Untergruppen] subgroups-data.yml konnte nicht gespeichert werden: " + ex.getMessage());
      } finally {
         if (temp != null) {
            try {
               Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
         }
      }
   }

   record RenameOutcome(boolean success, SubgroupData updated, String reason) {
   }

   static final class SubgroupRole {
      final String key;
      final String name;
      int weight;
      final Set<String> permissions;
      final boolean system;

      SubgroupRole(String key, String name, int weight, Collection<String> permissions, boolean system) {
         this.key = key;
         this.name = name;
         this.weight = weight;
         this.permissions = new LinkedHashSet<>(permissions == null ? List.of() : permissions);
         this.system = system;
      }
   }

   static final class SubgroupData {
      final String key;
      final String name;
      UUID ownerId;
      final long createdAt;
      boolean pvpMember = false;
      boolean explosion = false;
      final Set<UUID> members = new LinkedHashSet<>();
      final Map<UUID, String> memberRoles = new LinkedHashMap<>();
      final Map<String, SubgroupRole> roles = new LinkedHashMap<>();

      SubgroupData(String key, String name, UUID ownerId, long createdAt) {
         this.key = key;
         this.name = name;
         this.ownerId = ownerId;
         this.createdAt = createdAt;
      }

      void ensureSystemRoles(Set<String> defaultMemberPerms) {
         this.roles.computeIfAbsent(ROLE_OWNER, k -> new SubgroupRole(ROLE_OWNER, "Besitzer", OWNER_WEIGHT, SUBGROUP_PERMISSIONS, true));
         this.roles.computeIfAbsent(ROLE_MEMBER, k -> new SubgroupRole(ROLE_MEMBER, "Mitglied", MEMBER_WEIGHT, defaultMemberPerms, true));
      }

      List<SubgroupRole> sortedRoles() {
         List<SubgroupRole> list = new ArrayList<>(this.roles.values());
         list.sort(Comparator.comparingInt((SubgroupRole r) -> r.weight).reversed().thenComparing(r -> r.name, String.CASE_INSENSITIVE_ORDER));
         return list;
      }

      int customRoleCount() {
         int count = 0;
         for (SubgroupRole role : this.roles.values()) {
            if (!role.system) {
               count++;
            }
         }
         return count;
      }

      SubgroupRole roleOf(UUID playerId) {
         if (playerId == null) {
            return null;
         }
         if (playerId.equals(this.ownerId)) {
            return this.roles.get(ROLE_OWNER);
         }
         String rKey = this.memberRoles.getOrDefault(playerId, ROLE_MEMBER);
         SubgroupRole role = this.roles.get(rKey);
         return role != null ? role : this.roles.get(ROLE_MEMBER);
      }

      Set<UUID> allMemberIdsView() {
         Set<UUID> all = new LinkedHashSet<>();
         if (this.ownerId != null) {
            all.add(this.ownerId);
         }
         all.addAll(this.members);
         return Collections.unmodifiableSet(all);
      }
   }
}
