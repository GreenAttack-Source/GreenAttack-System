package de.greenattack.system.features;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.advancement.Advancement;
import org.bukkit.advancement.AdvancementProgress;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent.Result;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

public final class MySqlPlayerBridgeFeature extends FeatureModule implements Listener {
   private static final String PLAYER_INDEX_TABLE = "mpb_player_index";
   private static final String NETWORK_MESSAGES_TABLE = "ga_network_messages";
   private static final long PRESENCE_STALE_MS = 180_000L;
   private static final long MESSAGE_TTL_MS = 7L * 24L * 3600L * 1000L;
   private static final String LOCK_PREFIX = "gcplayer_";
   private static final long JOIN_LOCK_SECONDS = 5L;
   static final long SERVER_SWITCH_WAIT_MAX_MS = 6000L;
   static final long SERVER_SWITCH_STALE_MS = 15000L;
   private static final ThreadLocal<Boolean> APPLYING_SYNC = ThreadLocal.withInitial(() -> Boolean.FALSE);
   private final Gson gson = new Gson();
   private final Set<UUID> syncingPlayers = ConcurrentHashMap.newKeySet();
   private final Set<UUID> loadedPlayers = ConcurrentHashMap.newKeySet();
   private final Set<UUID> localOnlinePlayers = ConcurrentHashMap.newKeySet();
   private final Map<UUID, Double> cachedNetworkBalances = new ConcurrentHashMap<>();
   private final Map<UUID, String> cachedNetworkNames = new ConcurrentHashMap<>();
   private final Map<UUID, PendingMoneyPush> pendingMoneyPushes = new ConcurrentHashMap<>();
   private final Map<UUID, NetworkOnlinePlayer> networkOnlineCache = new ConcurrentHashMap<>();
   private volatile ExecutorService databaseExecutor;
   private volatile ExecutorService moneyQueryExecutor;
   private volatile ExecutorService networkMessagingExecutor;
   private volatile boolean databaseReady;
   private volatile boolean initializing;
   private volatile boolean stopping;
   private volatile boolean networkMoneySnapshotLoaded;
   private volatile boolean networkMoneyRefreshing;
   private volatile boolean networkPollRunning;
   private volatile long lastNetworkMoneyFetchMs;
   private volatile long lastPresenceFetchMs;
   private volatile long lastPresenceHeartbeatMs;
   private volatile long lastMessageCleanupMs;
   private BukkitTask periodicTask;
   private BukkitTask moneySyncTask;
   private BukkitTask networkPresenceTask;
   private CommandMap commandMap;
   private Command adminCommand;
   private MySqlPlayerBridgeFeature.ItemArrayCodec itemCodec;
   private String tableBase;

   public MySqlPlayerBridgeFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "mysqlplayerbridge");
      this.migrateRequestedNetworkSync();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      this.startFeature();
   }

   public void reloadFeature() {
      this.shutdownRuntime(true);
      this.reload();
      this.migrateRequestedNetworkSync();
      this.startFeature();
   }

   private void migrateRequestedNetworkSync() {
      if (!this.isEnabled()) {
         return;
      }
      boolean changed = false;
      if (!this.config.getBoolean("migrations.network-state-v1-applied", false)) {
         if (!this.config.contains("sync.inventory")) this.config.set("sync.inventory", true);
         if (!this.config.contains("sync.selected_hotbar_slot")) this.config.set("sync.selected_hotbar_slot", true);
         if (!this.config.contains("sync.amorSlots")) this.config.set("sync.amorSlots", true);
         if (!this.config.contains("sync.offhand")) this.config.set("sync.offhand", true);
         if (!this.config.contains("sync.vaultEconomy")) this.config.set("sync.vaultEconomy", true);
         this.config.set("migrations.network-state-v1-applied", true);
         changed = true;
      }
      if (!this.config.getBoolean("migrations.crystals-v1-applied", false)) {
         if (!this.config.contains("sync.kristall")) this.config.set("sync.kristall", true);
         this.config.set("migrations.crystals-v1-applied", true);
         changed = true;
      }
      if (!this.config.getBoolean("migrations.konto-v1-applied", false)) {
         if (!this.config.contains("sync.konto")) this.config.set("sync.konto", true);
         this.config.set("migrations.konto-v1-applied", true);
         changed = true;
      }
      if (!this.config.getBoolean("migrations.kristallshop-v1-applied", false)) {
         if (!this.config.contains("sync.kristallshop")) this.config.set("sync.kristallshop", true);
         this.config.set("migrations.kristallshop-v1-applied", true);
         changed = true;
      }
      if (!this.config.getBoolean("migrations.daily-quests-v1-applied", false)) {
         if (!this.config.contains("sync.daily")) this.config.set("sync.daily", true);
         if (!this.config.contains("sync.quests")) this.config.set("sync.quests", true);
         this.config.set("migrations.daily-quests-v1-applied", true);
         changed = true;
      }
      if (!this.config.getBoolean("migrations.parkour-v1-applied", false)) {
         if (!this.config.contains("sync.parkour")) this.config.set("sync.parkour", true);
         this.config.set("migrations.parkour-v1-applied", true);
         changed = true;
      }
      if (changed && this.save()) {
         this.plugin.getLogger().info("MySqlPlayerBridge: Netzwerk-Sync für Inventar, Rüstung, Nebenhand, Geld, Kristalle, Konto & Kristall-Shop ist konfiguriert.");
      }
   }

   public void shutdownFeature() {
      this.shutdownRuntime(true);
   }

   private void startFeature() {
      this.stopping = false;
      this.syncingPlayers.clear();
      this.loadedPlayers.clear();
      this.localOnlinePlayers.clear();
      this.pendingMoneyPushes.clear();
      this.networkMoneySnapshotLoaded = false;
      this.networkMoneyRefreshing = false;
      this.lastNetworkMoneyFetchMs = 0L;
      if (!this.isEnabled()) {
         return;
      }
      this.registerAdminCommand();
      boolean syncModulesEnabled = this.hasEnabledModule();
      boolean createMissingPlayerData = this.config.getBoolean("settings.create-missing-player-data", true);
      if (syncModulesEnabled || createMissingPlayerData) {
         this.tableBase = this.config.getString("database.main-table-name", "player_data").trim();
         if (!this.tableBase.matches("[A-Za-z0-9_]{1,42}")) {
            this.tableBase = "player_data";
            this.warn("Ungültiger MySqlPlayerBridge-Tabellenname; verwende player_data.");
         }

         if (this.usesItems()) {
            this.itemCodec = new MySqlPlayerBridgeFeature.ItemArrayCodec();
         }

         this.databaseExecutor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "GreenAttack-MySqlPlayerBridge");
            thread.setDaemon(true);
            return thread;
         });
         if (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.MONEY)) {
            this.moneyQueryExecutor = Executors.newSingleThreadExecutor(task -> {
               Thread thread = new Thread(task, "GreenAttack-BaltopSync");
               thread.setDaemon(true);
               return thread;
            });
         }
         this.networkMessagingExecutor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "GreenAttack-NetworkPresence");
            thread.setDaemon(true);
            return thread;
         });
         this.networkOnlineCache.clear();
         this.lastPresenceFetchMs = 0L;
         this.lastPresenceHeartbeatMs = 0L;
         this.networkPollRunning = false;
         this.initializeDatabase();
         for (Player online : Bukkit.getOnlinePlayers()) {
            this.loadedPlayers.add(online.getUniqueId());
            this.localOnlinePlayers.add(online.getUniqueId());
         }
         this.networkPresenceTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this::tickNetworkPresenceAndMessages, 40L, 40L);
         if (syncModulesEnabled) {
            long delaySeconds = Math.max(1L, this.config.getLong("syncTask.delay", 90L));
            this.periodicTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this::saveOnlinePlayers, delaySeconds * 20L, delaySeconds * 20L);
            if (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.MONEY)) {
               this.moneySyncTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this::tickMoneySync, 20L, 20L);
            }
         }
      }
   }

   private void initializeDatabase() {
      ExecutorService executor = this.databaseExecutor;
      if (executor != null && !this.initializing && !this.databaseReady && !this.stopping) {
         String url = this.jdbcUrl();
         String user = this.config.getString("database.user", "").trim();
         String password = this.config.getString("database.password", "");
         if (url != null && !user.isEmpty()) {
            this.initializing = true;
            executor.execute(() -> {
               try {
                  Class.forName(url.startsWith("jdbc:mariadb:") ? "org.mariadb.jdbc.Driver" : "com.mysql.cj.jdbc.Driver");

                  try (Connection connection = ResilientJdbc.getConnection(url, user, password)) {
                     this.createTables(connection);
                  }

                  this.databaseReady = true;
                  this.plugin.getLogger().info("MySqlPlayerBridge-Datenbank ist bereit; aktive Module: " + String.join(", ", this.enabledModuleNames()));
                  if (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.MONEY)) {
                     this.refreshNetworkMoneyCacheAsync(null);
                  }
                  if (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.KONTO)) {
                     KontoFeature konto = this.plugin.getKontoFeature();
                     if (konto != null) {
                        konto.onMpbDatabaseReady();
                     }
                  }
                  if (this.isKristallShopSyncActive()) {
                     KristallShopFeature kshop = this.plugin.getKristallShopFeature();
                     if (kshop != null) {
                        kshop.onMpbDatabaseReady();
                     }
                  }
                  if (this.isDailySyncActive()) {
                     DailyFeature daily = this.plugin.getDailyFeature();
                     if (daily != null) {
                        daily.onMpbDatabaseReady();
                     }
                  }
                  if (this.isQuestsSyncActive()) {
                     QuestFeature quests = this.plugin.getQuestFeature();
                     if (quests != null) {
                        quests.onMpbDatabaseReady();
                     }
                  }
                  if (this.isParkourSyncActive()) {
                     ParkourFeature parkour = this.plugin.getParkourFeature();
                     if (parkour != null) {
                        parkour.onMpbDatabaseReady();
                     }
                  }
               } catch (Exception exception) {
                  this.logBridgeError("Datenbankverbindung oder Tabellenerstellung fehlgeschlagen.", exception);
                  if (ResilientJdbc.isTransientConnectionError(exception) && !this.stopping && this.plugin.isEnabled()) {
                     Bukkit.getScheduler().runTaskLater(this.plugin, this::initializeDatabase, 300L);
                  }
               } finally {
                  this.initializing = false;
               }
            });
         } else {
            this.plugin.getLogger().warning("MySqlPlayerBridge ist aktiv, aber database.host/name/user sind noch nicht gesetzt.");
         }
      }
   }

   private String jdbcUrl() {
      String custom = this.config.getString("database.jdbc-url", "").trim();
      if (!custom.isEmpty()) {
         return custom;
      } else {
         String host = this.config.getString("database.host", "").trim();
         String database = this.config.getString("database.name", "").trim();
         if (!host.isEmpty() && !database.isEmpty()) {
            int port = Math.max(1, Math.min(65535, this.config.getInt("database.port", 3306)));
            int timeout = Math.max(1000, Math.min(30000, this.config.getInt("database.connection-timeout-ms", 3000)));
            return "jdbc:mysql://" + host + ":" + port + "/" + database + "?connectTimeout=" + timeout + "&socketTimeout=5000&autoReconnect=true";
         } else {
            return null;
         }
      }
   }

   private Connection openConnection() throws SQLException {
      String url = this.jdbcUrl();
      if (url == null) {
         throw new SQLException("Datenbankverbindung ist unvollständig konfiguriert.");
      } else {
         return ResilientJdbc.getConnection(url, this.config.getString("database.user", ""), this.config.getString("database.password", ""));
      }
   }

   public boolean isKontoSyncActive() {
      return this.isEnabled() && this.databaseReady && this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.KONTO);
   }

   public String getKontoTableName() {
      String base = this.tableBase == null || this.tableBase.isBlank() ? "player_data" : this.tableBase;
      return base + MySqlPlayerBridgeFeature.Module.KONTO.suffix;
   }

   public Connection openKontoConnection() throws SQLException {
      return this.openConnection();
   }

   public boolean isKristallShopSyncActive() {
      return this.isEnabled() && this.databaseReady && this.config.getBoolean("sync.kristallshop", true);
   }

   public boolean isDailySyncActive() {
      return this.isEnabled() && this.databaseReady && this.config.getBoolean("sync.daily", true);
   }

   public boolean isQuestsSyncActive() {
      return this.isEnabled() && this.databaseReady && this.config.getBoolean("sync.quests", true);
   }

   public boolean isParkourSyncActive() {
      return this.isEnabled() && this.databaseReady && this.config.getBoolean("sync.parkour", true);
   }

   public String getKristallShopTablePrefix() {
      String base = this.tableBase == null || this.tableBase.isBlank() ? "player_data" : this.tableBase;
      return base + "_";
   }

   public Connection openKristallShopConnection() throws SQLException {
      return this.openConnection();
   }

   public record OfflineMpbInventory(
      UUID uuid,
      String playerName,
      boolean onlineElsewhere,
      String onlineServerId,
      boolean hasInventory,
      ItemStack[] storage,
      ItemStack[] armor,
      ItemStack offhand,
      boolean hasEnderchest,
      ItemStack[] enderchest
   ) {
   }

   public boolean isInventorySyncActive() {
      return this.isEnabled() && this.databaseReady
         && (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.INVENTORY)
            || this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.ARMOR)
            || this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.OFFHAND));
   }

   public boolean isEnderchestSyncActive() {
      return this.isEnabled() && this.databaseReady && this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.ENDERCHEST);
   }

   public UUID resolveUuidByNameFromMpb(String playerName) {
      if (playerName == null || playerName.isBlank()) {
         return null;
      }
      String trimmed = playerName.trim();
      for (Map.Entry<UUID, String> e : this.cachedNetworkNames.entrySet()) {
         if (e.getValue() != null && e.getValue().equalsIgnoreCase(trimmed)) {
            return e.getKey();
         }
      }
      if (!this.isEnabled() || !this.databaseReady) {
         return null;
      }
      try (Connection conn = this.openConnection();
           PreparedStatement ps = conn.prepareStatement("SELECT `uuid` FROM `mpb_player_index` WHERE LOWER(`player_name`) = LOWER(?) ORDER BY CAST(`timestamp` AS UNSIGNED) DESC LIMIT 1")) {
         ps.setString(1, trimmed);
         try (ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
               String raw = rs.getString(1);
               if (raw != null && !raw.isBlank()) {
                  return UUID.fromString(raw.trim());
               }
            }
         }
      } catch (Exception ignored) {
      }
      return null;
   }

   public OfflineMpbInventory loadOfflineInventoryFromMpb(UUID uuid) {
      if (uuid == null || !this.isEnabled() || !this.databaseReady) {
         return null;
      }
      try (Connection conn = this.openConnection()) {
         String name = null;
         boolean online = false;
         String serverId = "";
         try (PreparedStatement ps = conn.prepareStatement("SELECT `player_name`, `online`, `server_id` FROM `mpb_player_index` WHERE `uuid` = ? LIMIT 1")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
               if (rs.next()) {
                  name = rs.getString(1);
                  online = rs.getBoolean(2);
                  serverId = rs.getString(3) == null ? "" : rs.getString(3);
               }
            }
         }

         boolean hasInv = false;
         ItemStack[] storage = new ItemStack[OfflineInventoryStore.STORAGE_SIZE];
         ItemStack[] armor = new ItemStack[OfflineInventoryStore.ARMOR_SIZE];
         ItemStack offhand = new ItemStack(Material.AIR);

         if (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.INVENTORY)) {
            String raw = this.readSingleColumn(conn, this.tableName(MySqlPlayerBridgeFeature.Module.INVENTORY), "inventory", uuid);
            if (raw != null) {
               storage = OfflineInventoryStore.resize(this.itemCodec.deserialize(raw), OfflineInventoryStore.STORAGE_SIZE);
               hasInv = true;
            }
         }
         if (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.ARMOR)) {
            String raw = this.readSingleColumn(conn, this.tableName(MySqlPlayerBridgeFeature.Module.ARMOR), "armor", uuid);
            if (raw != null) {
               armor = OfflineInventoryStore.resize(this.itemCodec.deserialize(raw), OfflineInventoryStore.ARMOR_SIZE);
               hasInv = true;
            }
         }
         if (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.OFFHAND)) {
            String raw = this.readSingleColumn(conn, this.tableName(MySqlPlayerBridgeFeature.Module.OFFHAND), "offhand", uuid);
            if (raw != null) {
               ItemStack[] arr = this.itemCodec.deserialize(raw);
               offhand = (arr.length > 0 && arr[0] != null) ? arr[0] : new ItemStack(Material.AIR);
               hasInv = true;
            }
         }

         boolean hasEc = false;
         ItemStack[] enderchest = new ItemStack[OfflineInventoryStore.ENDERCHEST_SIZE];
         if (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.ENDERCHEST)) {
            String raw = this.readSingleColumn(conn, this.tableName(MySqlPlayerBridgeFeature.Module.ENDERCHEST), "enderchest", uuid);
            if (raw != null) {
               enderchest = OfflineInventoryStore.resize(this.itemCodec.deserialize(raw), OfflineInventoryStore.ENDERCHEST_SIZE);
               hasEc = true;
            }
         }

         if (!hasInv && !hasEc) {
            return null;
         }
         boolean onlineElsewhere = online && !this.localOnlinePlayers.contains(uuid);
         return new OfflineMpbInventory(uuid, name, onlineElsewhere, serverId, hasInv, storage, armor, offhand, hasEc, enderchest);
      } catch (Exception ex) {
         this.logBridgeError("Offline-Inventar konnte nicht aus MPB geladen werden: " + uuid, ex);
         return null;
      }
   }

   public boolean saveOfflineInventoryToMpb(
      UUID uuid,
      ItemStack[] storage,
      ItemStack[] armor,
      ItemStack offhand,
      ItemStack[] enderchest,
      boolean saveInv,
      boolean saveEc
   ) {
      if (uuid == null || !this.isEnabled() || !this.databaseReady) {
         return false;
      }
      Connection conn = null;
      try {
         conn = this.acquirePlayerLock(uuid);
         try (PreparedStatement ps = conn.prepareStatement("SELECT `online` FROM `mpb_player_index` WHERE `uuid` = ? LIMIT 1")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
               if (rs.next() && rs.getBoolean(1) && !this.localOnlinePlayers.contains(uuid)) {
                  return false;
               }
            }
         }
         if (saveInv) {
            if (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.INVENTORY)) {
               this.upsertSingleColumn(conn, this.tableName(MySqlPlayerBridgeFeature.Module.INVENTORY), "inventory", uuid,
                  this.itemCodec.serialize(OfflineInventoryStore.resize(storage, OfflineInventoryStore.STORAGE_SIZE)));
            }
            if (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.ARMOR)) {
               this.upsertSingleColumn(conn, this.tableName(MySqlPlayerBridgeFeature.Module.ARMOR), "armor", uuid,
                  this.itemCodec.serialize(OfflineInventoryStore.resize(armor, OfflineInventoryStore.ARMOR_SIZE)));
            }
            if (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.OFFHAND)) {
               ItemStack safeOff = offhand == null ? new ItemStack(Material.AIR) : offhand;
               this.upsertSingleColumn(conn, this.tableName(MySqlPlayerBridgeFeature.Module.OFFHAND), "offhand", uuid,
                  this.itemCodec.serialize(new ItemStack[]{safeOff}));
            }
         }
         if (saveEc && this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.ENDERCHEST)) {
            this.upsertSingleColumn(conn, this.tableName(MySqlPlayerBridgeFeature.Module.ENDERCHEST), "enderchest", uuid,
               this.itemCodec.serialize(OfflineInventoryStore.resize(enderchest, OfflineInventoryStore.ENDERCHEST_SIZE)));
         }
         return true;
      } catch (Exception ex) {
         this.logBridgeError("Offline-Inventar konnte nicht in MPB gespeichert werden: " + uuid, ex);
         return false;
      } finally {
         if (conn != null) {
            this.releasePlayerLock(conn, uuid);
         }
      }
   }

   private String readSingleColumn(Connection conn, String table, String column, UUID uuid) throws SQLException {
      try (PreparedStatement ps = conn.prepareStatement("SELECT `" + column + "` FROM `" + table + "` WHERE `uuid` = ? LIMIT 1")) {
         ps.setString(1, uuid.toString());
         try (ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getString(1) : null;
         }
      }
   }

   private void upsertSingleColumn(Connection conn, String table, String column, UUID uuid, String value) throws SQLException {
      try (PreparedStatement ps = conn.prepareStatement(
         "INSERT INTO `" + table + "` (`uuid`, `" + column + "`) VALUES (?, ?) ON DUPLICATE KEY UPDATE `" + column + "` = VALUES(`" + column + "`)")) {
         ps.setString(1, uuid.toString());
         ps.setString(2, value);
         ps.executeUpdate();
      }
   }

   private void createTables(Connection connection) throws SQLException {
      try (Statement statement = connection.createStatement()) {
         statement.executeUpdate(
            "CREATE TABLE IF NOT EXISTS `mpb_player_index` (`uuid` VARCHAR(36) NOT NULL PRIMARY KEY, `player_name` VARCHAR(32), `timestamp` TEXT, `online` BOOLEAN, `server_id` TEXT) ENGINE=InnoDB"
         );
         statement.executeUpdate(
            "CREATE TABLE IF NOT EXISTS `" + NETWORK_MESSAGES_TABLE + "` ("
               + "`id` BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, "
               + "`target_uuid` VARCHAR(36) NOT NULL, "
               + "`action_type` VARCHAR(16) NOT NULL, "
               + "`payload` TEXT NOT NULL, "
               + "`money_delta` DOUBLE NOT NULL DEFAULT 0, "
               + "`created_at` BIGINT NOT NULL, "
               + "INDEX `idx_target` (`target_uuid`)"
               + ") ENGINE=InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci"
         );

         for (MySqlPlayerBridgeFeature.Module module : MySqlPlayerBridgeFeature.Module.values()) {
            if (this.isModuleEnabled(module)) {
               statement.executeUpdate(
                  "CREATE TABLE IF NOT EXISTS `" + this.tableName(module) + "` (`uuid` VARCHAR(36) NOT NULL PRIMARY KEY, " + module.columns + ") ENGINE=InnoDB"
               );
            }
         }
      }
   }

   private String tableName(MySqlPlayerBridgeFeature.Module module) {
      return this.tableBase + module.suffix;
   }

   private String lockName(UUID uuid) {
      return "gcplayer_" + uuid.toString().replace("-", "");
   }

   private Connection acquirePlayerLock(UUID uuid) throws SQLException {
      Connection connection = this.openConnection();

      try (PreparedStatement statement = connection.prepareStatement("SELECT GET_LOCK(?, ?)")) {
         statement.setString(1, this.lockName(uuid));
         statement.setLong(2, 5L);

         try (ResultSet result = statement.executeQuery()) {
            if (!result.next() || result.getInt(1) != 1) {
               throw new SQLException("Spielerdaten-Sperre konnte nicht rechtzeitig erworben werden.");
            }
         }

         return connection;
      } catch (SQLException exception) {
         this.closeQuietly(connection);
         throw exception;
      }
   }

   private void releasePlayerLock(Connection connection, UUID uuid) {
      if (connection != null) {
         try (PreparedStatement statement = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            statement.setString(1, this.lockName(uuid));
            statement.executeQuery().close();
         } catch (SQLException exception) {
            this.logBridgeError("Spielerdaten-Sperre konnte nicht freigegeben werden.", exception);
         } finally {
            this.closeQuietly(connection);
         }
      }
   }

   private void closeQuietly(Connection connection) {
      try {
         connection.close();
      } catch (SQLException var3) {
      }
   }

   private boolean playerIndexExists(Connection connection, UUID uuid) throws SQLException {
      try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM `mpb_player_index` WHERE `uuid`=? LIMIT 1")) {
         statement.setString(1, uuid.toString());

         try (ResultSet result = statement.executeQuery()) {
            return result.next();
         }
      }
   }

   private void updatePlayerIndex(Connection connection, UUID uuid, String playerName, boolean online) throws SQLException {
      String localServer = this.config.getString("settings.server-id", "").trim();
      if (online) {
         String sql = "INSERT INTO `mpb_player_index` (`uuid`,`player_name`,`timestamp`,`online`,`server_id`) VALUES (?,?,?,?,?) "
            + "ON DUPLICATE KEY UPDATE `player_name`=VALUES(`player_name`), `timestamp`=VALUES(`timestamp`), `online`=VALUES(`online`), `server_id`=VALUES(`server_id`)";
         try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, uuid.toString());
            statement.setString(2, playerName);
            statement.setString(3, Long.toString(System.currentTimeMillis()));
            statement.setBoolean(4, true);
            statement.setString(5, localServer);
            statement.executeUpdate();
         }
      } else {
         String sql = localServer.isEmpty()
            ? "UPDATE `mpb_player_index` SET `player_name`=?, `timestamp`=?, `online`=FALSE, `server_id`='' WHERE `uuid`=?"
            : "UPDATE `mpb_player_index` SET `player_name`=?, `timestamp`=?, `online`=FALSE, `server_id`='' WHERE `uuid`=? AND (`server_id`=? OR `server_id`='')";
         try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerName);
            statement.setString(2, Long.toString(System.currentTimeMillis()));
            statement.setString(3, uuid.toString());
            if (!localServer.isEmpty()) {
               statement.setString(4, localServer);
            }
            statement.executeUpdate();
         }
      }
   }

   private void upsert(Connection connection, MySqlPlayerBridgeFeature.Module module, UUID uuid, Map<String, Object> values) throws SQLException {
      if (!values.isEmpty()) {
         if (module == MySqlPlayerBridgeFeature.Module.KONTO) {
            String yaml = String.valueOf(values.getOrDefault("accounts_yaml", ""));
            long updatedAt = this.number(values.get("updated_at")).longValue();
            try (PreparedStatement statement = connection.prepareStatement(
               "INSERT INTO `" + this.tableName(module) + "` (`uuid`,`accounts_yaml`,`updated_at`) VALUES (?,?,?) "
                  + "ON DUPLICATE KEY UPDATE "
                  + "`accounts_yaml`=IF(VALUES(`updated_at`) >= `updated_at`, VALUES(`accounts_yaml`), `accounts_yaml`), "
                  + "`updated_at`=GREATEST(`updated_at`, VALUES(`updated_at`))"
            )) {
               statement.setString(1, uuid.toString());
               statement.setString(2, yaml);
               statement.setLong(3, updatedAt);
               statement.executeUpdate();
            }
            return;
         }
         List<String> columns = new ArrayList<>(values.keySet());
         StringBuilder sql = new StringBuilder("INSERT INTO `").append(this.tableName(module)).append("` (`uuid`");

         for (String column : columns) {
            sql.append(",`").append(column).append('`');
         }

         sql.append(") VALUES (");

         for (int i = 0; i <= columns.size(); i++) {
            if (i > 0) {
               sql.append(',');
            }

            sql.append('?');
         }

         sql.append(')');
         sql.append(" ON DUPLICATE KEY UPDATE ");

         for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
               sql.append(',');
            }

            sql.append('`').append(columns.get(i)).append("`=VALUES(`").append(columns.get(i)).append("`)");
         }

         try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            statement.setString(1, uuid.toString());

            for (int i = 0; i < columns.size(); i++) {
               statement.setObject(i + 2, values.get(columns.get(i)));
            }

            statement.executeUpdate();
         }
      }
   }

   private Map<MySqlPlayerBridgeFeature.Module, Map<String, Object>> loadPlayer(Connection connection, UUID uuid) throws SQLException {
      Map<MySqlPlayerBridgeFeature.Module, Map<String, Object>> snapshot = new EnumMap<>(MySqlPlayerBridgeFeature.Module.class);

      for (MySqlPlayerBridgeFeature.Module module : MySqlPlayerBridgeFeature.Module.values()) {
         if (this.isModuleEnabled(module)) {
            try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM `" + this.tableName(module) + "` WHERE `uuid`=? LIMIT 1")) {
               statement.setString(1, uuid.toString());

               try (ResultSet result = statement.executeQuery()) {
                  if (result.next()) {
                     Map<String, Object> row = new HashMap<>();

                     for (String column : module.columnNames) {
                        row.put(column, result.getObject(column));
                     }

                     snapshot.put(module, row);
                  }
               }
            }
         }
      }

      return snapshot;
   }

   private void saveSnapshot(Connection connection, MySqlPlayerBridgeFeature.PlayerSnapshot snapshot, boolean online) throws SQLException {
      this.updatePlayerIndex(connection, snapshot.uuid, snapshot.name, online);

      for (MySqlPlayerBridgeFeature.Module module : MySqlPlayerBridgeFeature.Module.values()) {
         Map<String, Object> values = snapshot.data.get(module);
         if (this.isModuleEnabled(module) && values != null) {
            this.upsert(connection, module, snapshot.uuid, values);
         }
      }
   }

   private void onPlayerJoin(Player player) {
      if (this.isEnabled()) {
         this.localOnlinePlayers.add(player.getUniqueId());
         if (this.hasEnabledModule() || this.config.getBoolean("settings.create-missing-player-data", true)) {
            UUID uuid = player.getUniqueId();
            this.loadedPlayers.remove(uuid);
            this.syncingPlayers.add(uuid);

            MySqlPlayerBridgeFeature.PlayerSnapshot joinSnapshot;
            try {
               joinSnapshot = this.captureSnapshot(player);
            } catch (Exception exception) {
               this.syncingPlayers.remove(uuid);
               this.handleSyncFailure(player, exception);
               return;
            }

            if (!this.databaseReady) {
               this.initializeDatabase();
               ExecutorService pendingExecutor = this.databaseExecutor;
               if (pendingExecutor != null && !pendingExecutor.isShutdown()) {
                  pendingExecutor.execute(
                     () -> {
                        if (player.isOnline() && this.databaseReady) {
                           this.syncOnJoin(player, joinSnapshot);
                        } else {
                           this.syncingPlayers.remove(uuid);
                           if (player.isOnline() && this.config.getBoolean("settings.kickPlayerOnSyncFail", true)) {
                              this.queueKick(
                                 player, "messages.database-not-ready", "&cDeine Daten können gerade nicht geladen werden. Bitte versuche es später erneut."
                              );
                           }
                        }
                     }
                  );
               } else {
                  this.syncingPlayers.remove(uuid);
               }
            } else {
               ExecutorService executor = this.databaseExecutor;
               if (executor != null && !executor.isShutdown()) {
                  executor.execute(() -> this.syncOnJoin(player, joinSnapshot));
               } else {
                  this.syncingPlayers.remove(uuid);
               }
            }
         }
      }
   }

   private boolean isMarkedOnlineOnOtherServerRecently(Connection connection, UUID uuid) throws SQLException {
      String localServer = this.config.getString("settings.server-id", "").trim();
      if (localServer.isEmpty()) {
         return false;
      }
      try (PreparedStatement stmt = connection.prepareStatement("SELECT `online`,`server_id`,`timestamp` FROM `mpb_player_index` WHERE `uuid`=? LIMIT 1")) {
         stmt.setString(1, uuid.toString());
         try (ResultSet rs = stmt.executeQuery()) {
            if (!rs.next()) {
               return false;
            }
            boolean online = rs.getBoolean("online");
            String otherServer = rs.getString("server_id");
            if (!online || otherServer == null || otherServer.isBlank() || otherServer.equalsIgnoreCase(localServer)) {
               return false;
            }
            long ts = 0L;
            try {
               ts = Long.parseLong(String.valueOf(rs.getObject("timestamp")));
            } catch (NumberFormatException ignored) {
            }
            return ts > 0L && (System.currentTimeMillis() - ts) < SERVER_SWITCH_STALE_MS;
         }
      }
   }

   private void syncOnJoin(Player player, MySqlPlayerBridgeFeature.PlayerSnapshot joinSnapshot) {
      UUID uuid = player.getUniqueId();
      long deadline = System.currentTimeMillis() + SERVER_SWITCH_WAIT_MAX_MS;

      while (true) {
         Connection connection = null;
         try {
            connection = this.acquirePlayerLock(uuid);
            if (this.isMarkedOnlineOnOtherServerRecently(connection, uuid) && System.currentTimeMillis() < deadline && player.isOnline()) {
               this.releasePlayerLock(connection, uuid);
               connection = null;
               try {
                  Thread.sleep(150L);
               } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                  this.syncingPlayers.remove(uuid);
                  return;
               }
               continue;
            }

            if (this.playerIndexExists(connection, uuid)) {
               Map<MySqlPlayerBridgeFeature.Module, Map<String, Object>> stored = this.loadPlayer(connection, uuid);
               for (MySqlPlayerBridgeFeature.Module module : MySqlPlayerBridgeFeature.Module.values()) {
                  Map<String, Object> values = joinSnapshot.data.get(module);
                  if (this.isModuleEnabled(module) && !stored.containsKey(module) && values != null) {
                     this.upsert(connection, module, uuid, values);
                     stored.put(module, values);
                  }
               }
               this.updatePlayerIndex(connection, uuid, player.getName(), true);
               String liveName = player.getName();
               if (liveName != null && !liveName.isBlank()) {
                  this.cachedNetworkNames.entrySet().removeIf(e -> !uuid.equals(e.getKey()) && liveName.equalsIgnoreCase(e.getValue()));
                  this.cachedNetworkNames.put(uuid, liveName);
               }
               this.releasePlayerLock(connection, uuid);
               connection = null;

               Bukkit.getScheduler().runTask(this.plugin, () -> {
                  try {
                     if (player.isOnline()) {
                        this.applySnapshot(player, stored);
                        this.loadedPlayers.add(uuid);
                     }
                  } catch (Exception exception) {
                     this.handleSyncFailure(player, exception);
                  } finally {
                     this.syncingPlayers.remove(uuid);
                  }
               });
               return;
            }

            if (!this.config.getBoolean("settings.no-entry-protection", false) || this.config.getBoolean("settings.create-missing-player-data", true)) {
               this.saveSnapshot(connection, joinSnapshot, true);
               this.releasePlayerLock(connection, uuid);
               connection = null;
               Bukkit.getScheduler().runTask(this.plugin, () -> {
                  this.syncingPlayers.remove(uuid);
                  if (player.isOnline()) {
                     this.loadedPlayers.add(uuid);
                     this.sendBridgeMessage(player, "messages.first-join", "&7Deine Spielerdaten wurden &aerstellt&7.");
                  }
               });
               return;
            }

            this.syncingPlayers.remove(uuid);
            this.queueKick(player, "messages.no-entry", "&cFür dich sind keine synchronisierten Spielerdaten vorhanden.");
            return;
         } catch (Exception exception) {
            this.syncingPlayers.remove(uuid);
            this.handleSyncFailure(player, exception);
            return;
         } finally {
            if (connection != null) {
               this.releasePlayerLock(connection, uuid);
            }
         }
      }
   }

   private void onPlayerQuit(Player player) {
      UUID uuid = player.getUniqueId();
      if (this.loadedPlayers.contains(uuid) && !this.syncingPlayers.contains(uuid) && this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.MONEY)) {
         EconomyService service = this.plugin.getEconomyService();
         if (service != null) {
            double finalBal = service.balance(player);
            if (Double.isFinite(finalBal)) {
               this.cachedNetworkBalances.put(uuid, finalBal);
               if (player.getName() != null && !player.getName().isBlank()) {
                  this.cachedNetworkNames.put(uuid, player.getName());
               }
            }
         }
      }
      this.localOnlinePlayers.remove(uuid);
      this.syncingPlayers.remove(uuid);
      boolean wasLoaded = this.loadedPlayers.remove(uuid);
      if (!wasLoaded || !this.databaseReady || !this.isEnabled()) {
         return;
      }
      ExecutorService executor = this.databaseExecutor;
      if (executor != null && !executor.isShutdown()) {
         Map<MySqlPlayerBridgeFeature.Module, Map<String, Object>> snapshot;
         try {
            snapshot = this.captureSnapshot(player).data;
         } catch (Exception exception) {
            this.logBridgeError("Spielerdaten konnten beim Verlassen nicht erfasst werden: " + player.getName(), exception);
            return;
         }

         String playerName = player.getName();
         executor.execute(() -> {
            Connection connection = null;
            try {
               connection = this.acquirePlayerLock(uuid);
               this.saveSnapshot(connection, new MySqlPlayerBridgeFeature.PlayerSnapshot(uuid, playerName, snapshot), false);
            } catch (Exception exception) {
               this.logBridgeError("Spielerdaten konnten beim Verlassen nicht gespeichert werden: " + playerName, exception);
            } finally {
               this.releasePlayerLock(connection, uuid);
            }
         });
      }
   }

   private void saveOnlinePlayers() {
      if (this.isEnabled() && this.hasEnabledModule()) {
         if (!this.databaseReady) {
            this.initializeDatabase();
         } else {
            ExecutorService executor = this.databaseExecutor;
            if (executor != null && !executor.isShutdown()) {
               for (Player player : Bukkit.getOnlinePlayers()) {
                  if (!this.loadedPlayers.contains(player.getUniqueId()) || this.syncingPlayers.contains(player.getUniqueId())) {
                     continue;
                  }
                  try {
                     MySqlPlayerBridgeFeature.PlayerSnapshot snapshot = this.captureSnapshot(player);
                     executor.execute(() -> {
                        Connection connection = null;
                        try {
                           connection = this.acquirePlayerLock(snapshot.uuid);
                           this.saveSnapshot(connection, snapshot, true);
                        } catch (Exception exception) {
                           this.handleSyncFailure(player, exception);
                        } finally {
                           this.releasePlayerLock(connection, snapshot.uuid);
                        }
                     });
                  } catch (Exception exception) {
                     this.handleSyncFailure(player, exception);
                  }
               }
            }
         }
      }
   }

   private MySqlPlayerBridgeFeature.PlayerSnapshot captureSnapshot(Player player) throws Exception {
      Map<MySqlPlayerBridgeFeature.Module, Map<String, Object>> data = new EnumMap<>(MySqlPlayerBridgeFeature.Module.class);

      for (MySqlPlayerBridgeFeature.Module module : MySqlPlayerBridgeFeature.Module.values()) {
         if (this.isModuleEnabled(module)) {
            Map<String, Object> row = switch (module) {
               case INVENTORY -> Map.of("inventory", this.itemCodec.serialize(player.getInventory().getStorageContents()));
               case SELECTED_HOTBAR_SLOT -> Map.of("slot", player.getInventory().getHeldItemSlot());
               case ENDERCHEST -> Map.of("enderchest", this.itemCodec.serialize(player.getEnderChest().getContents()));
               case ARMOR -> Map.of("armor", this.itemCodec.serialize(player.getInventory().getArmorContents()));
               case OFFHAND -> Map.of("offhand", this.itemCodec.serialize(new ItemStack[]{player.getInventory().getItemInOffHand()}));
               case LOCATION -> this.captureLocation(player);
               case GAMEMODE -> Map.of("gamemode", player.getGameMode().name());
               case EXP -> Map.of("exp_level", player.getLevel(), "exp", player.getExp());
               case HEALTH -> this.captureHealth(player);
               case SATURATION -> Map.of("saturation", player.getSaturation(), "food_level", player.getFoodLevel());
               case EFFECTS -> Map.of("effects", this.serializeEffects(player));
               case ADVANCEMENTS -> Map.of("advancements", this.serializeAdvancements(player));
               case STATISTICS -> Map.of("stats", this.serializeStatistics(player));
               case MONEY -> this.captureMoney(player);
               case KRISTALL -> this.captureKristall(player);
               case KONTO -> this.captureKonto(player);
            };
            data.put(module, row);
         }
      }

      return new MySqlPlayerBridgeFeature.PlayerSnapshot(player.getUniqueId(), player.getName(), data);
   }

   private Map<String, Object> captureKonto(Player player) {
      KontoFeature konto = this.plugin.getKontoFeature();
      if (konto == null) {
         return Map.of();
      }
      return konto.captureSyncedPlayerBank(player.getUniqueId());
   }

   private Map<String, Object> captureKristall(Player player) {
      KristallFeature kristall = this.plugin.getKristallFeature();
      if (kristall == null) {
         return Map.of();
      }
      return Map.of("crystals", kristall.getBalance(player.getUniqueId()));
   }

   private Map<String, Object> captureLocation(Player player) {
      Location location = player.getLocation();
      World world = location.getWorld();
      if (world == null) {
         return Map.of();
      }

      Map<String, Object> row = new LinkedHashMap<>();
      row.put("world", world.getName());
      row.put("x", location.getX());
      row.put("y", location.getY());
      row.put("z", location.getZ());
      row.put("yaw", location.getYaw());
      row.put("pitch", location.getPitch());
      return row;
   }

   private Map<String, Object> captureHealth(Player player) {
      AttributeInstance attribute = player.getAttribute(Attribute.MAX_HEALTH);
      double maxHealth = attribute == null ? 20.0 : attribute.getBaseValue();
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("health", player.getHealth());
      row.put("max_health", maxHealth);
      row.put("health_scaled", player.isHealthScaled());
      row.put("health_scale", player.getHealthScale());
      return row;
   }

   static Map<String, Object> captureMoneyValue(boolean providerEnabled, double balance) {
      if (!providerEnabled || !Double.isFinite(balance) || balance < 0.0) {
         return Map.of();
      }
      return Map.of("money", balance);
   }

   private Map<String, Object> captureMoney(Player player) {
      EconomyService service = this.plugin.getEconomyService();
      if (service instanceof de.greenattack.system.economy.GreenAttackEconomyService ga) {
         return captureMoneyValue(true, ga.localBalanceDirect(player.getUniqueId()));
      }
      if (service != null) {
         return captureMoneyValue(true, service.balance(player));
      }
      Economy economy = this.getEconomy();
      if (economy != null) {
         if (!economy.isEnabled()) {
            return Map.of();
         }
         return captureMoneyValue(true, economy.getBalance(player));
      }
      this.warn("Vault-/Economy-Modul ist aktiviert, aber kein Economy-Anbieter verfügbar.");
      return Map.of();
   }

   private void applySnapshot(Player player, Map<MySqlPlayerBridgeFeature.Module, Map<String, Object>> snapshot) throws Exception {
      for (MySqlPlayerBridgeFeature.Module module : MySqlPlayerBridgeFeature.Module.values()) {
         Map<String, Object> row = snapshot.get(module);
         if (row != null && !row.isEmpty()) {
            switch (module) {
               case INVENTORY:
                  player.getInventory().setStorageContents(this.itemCodec.deserialize(this.string(row, "inventory")));
                  break;
               case SELECTED_HOTBAR_SLOT:
                  int slot = this.number(row.get("slot")).intValue();
                  if (slot >= 0 && slot < 9) {
                     player.getInventory().setHeldItemSlot(slot);
                  }
                  break;
               case ENDERCHEST:
                  player.getEnderChest().setContents(this.itemCodec.deserialize(this.string(row, "enderchest")));
                  break;
               case ARMOR:
                  player.getInventory().setArmorContents(this.itemCodec.deserialize(this.string(row, "armor")));
                  break;
               case OFFHAND:
                  ItemStack[] offhand = this.itemCodec.deserialize(this.string(row, "offhand"));
                  player.getInventory().setItemInOffHand(offhand.length == 0 || offhand[0] == null ? new ItemStack(Material.AIR) : offhand[0]);
                  break;
               case LOCATION:
                  this.applyLocation(player, row);
                  break;
               case GAMEMODE:
                  this.applyGamemode(player, row);
                  break;
               case EXP:
                  float exp = this.number(row.get("exp")).floatValue();
                  if (!Float.isFinite(exp)) exp = 0.0F;
                  player.setExp(Math.max(0.0F, Math.min(1.0F, exp)));
                  player.setLevel(Math.max(0, this.number(row.get("exp_level")).intValue()));
                  break;
               case HEALTH:
                  this.applyHealth(player, row);
                  break;
               case SATURATION:
                  int food = Math.max(0, Math.min(20, this.number(row.get("food_level")).intValue()));
                  float sat = this.number(row.get("saturation")).floatValue();
                  if (!Float.isFinite(sat)) sat = 0.0F;
                  player.setFoodLevel(food);
                  player.setSaturation(Math.max(0.0F, Math.min(food, sat)));
                  break;
               case EFFECTS:
                  this.applyEffects(player, this.string(row, "effects"));
                  break;
               case ADVANCEMENTS:
                  this.applyAdvancements(player, this.string(row, "advancements"));
                  break;
               case STATISTICS:
                  this.applyStatistics(player, this.string(row, "stats"));
                  break;
               case MONEY:
                  Object rawMoney = row.get("money");
                  if (rawMoney != null) {
                     this.applyMoney(player, this.number(rawMoney).doubleValue());
                  }
                  break;
               case KRISTALL:
                  KristallFeature kristall = this.plugin.getKristallFeature();
                  if (kristall != null && row.containsKey("crystals")) {
                     kristall.applySyncedBalance(
                        player.getUniqueId(), Math.max(0L, this.number(row.get("crystals")).longValue())
                     );
                  }
                  break;
               case KONTO:
                  KontoFeature konto = this.plugin.getKontoFeature();
                  if (konto != null && row.containsKey("accounts_yaml")) {
                     konto.applySyncedPlayerBank(
                        player.getUniqueId(),
                        this.string(row, "accounts_yaml"),
                        this.number(row.get("updated_at")).longValue()
                     );
                  }
                  break;
            }
         }
      }
   }

   private void applyLocation(Player player, Map<String, Object> row) {
      World world = Bukkit.getWorld(this.string(row, "world"));
      if (world == null) {
         if (!this.config.getBoolean("settings.suppress-warnings", false)) {
            this.plugin.getLogger().warning("Player-Bridge: Welt '" + row.get("world") + "' ist auf diesem Server nicht geladen.");
         }
      } else {
         player.teleport(
            new Location(
               world,
               this.number(row.get("x")).doubleValue(),
               this.number(row.get("y")).doubleValue(),
               this.number(row.get("z")).doubleValue(),
               this.number(row.get("yaw")).floatValue(),
               this.number(row.get("pitch")).floatValue()
            )
         );
      }
   }

   private void applyGamemode(Player player, Map<String, Object> row) {
      try {
         player.setGameMode(GameMode.valueOf(this.string(row, "gamemode").toUpperCase(Locale.ROOT)));
      } catch (IllegalArgumentException ignored) {
         if (!this.config.getBoolean("settings.suppress-warnings", false)) {
            this.plugin.getLogger().warning("Player-Bridge: unbekannter Spielmodus in der Datenbank.");
         }
      }
   }

   private void applyHealth(Player player, Map<String, Object> row) {
      AttributeInstance attribute = player.getAttribute(Attribute.MAX_HEALTH);
      double maxHealth = Math.max(1.0, this.number(row.get("max_health")).doubleValue());
      if (attribute != null) {
         attribute.setBaseValue(maxHealth);
      }
      double effectiveMax = attribute == null ? maxHealth : Math.max(1.0, attribute.getValue());

      boolean scaled = this.bool(row.get("health_scaled"));
      player.setHealthScaled(scaled);
      if (scaled) {
         player.setHealthScale(Math.max(1.0, this.number(row.get("health_scale")).doubleValue()));
      }

      double rawHealth = this.number(row.get("health")).doubleValue();
      double safeHealth = !Double.isFinite(rawHealth) ? effectiveMax : Math.min(effectiveMax, Math.max(0.5, rawHealth));
      player.setHealth(safeHealth);
   }

   private void applyMoney(Player player, double amount) {
      if (this.stopping || !this.plugin.isEnabled() || !Double.isFinite(amount) || amount < 0.0) {
         return;
      }
      this.cachedNetworkBalances.put(player.getUniqueId(), amount);
      if (player.getName() != null && !player.getName().isBlank()) {
         this.cachedNetworkNames.put(player.getUniqueId(), player.getName());
      }
      APPLYING_SYNC.set(Boolean.TRUE);
      try {
         Economy economy = this.getEconomy();
         if (economy != null) {
            double current = economy.getBalance(player);
            if (amount <= 0.0 && current >= 1000.0) {
               this.plugin.getLogger().warning("[MySqlPlayerBridge] Hinweis: Guthaben von " + player.getName() + " wurde per DB-Sync von " + current + " auf " + amount + " gesetzt.");
            }
            if (amount > current) {
               economy.depositPlayer(player, amount - current);
            } else if (amount < current) {
               economy.withdrawPlayer(player, current - amount);
            }
            return;
         }
         EconomyService service = this.plugin.getEconomyService();
         if (service != null) {
            double current = service.balance(player);
            if (amount <= 0.0 && current >= 1000.0) {
               this.plugin.getLogger().warning("[MySqlPlayerBridge] Hinweis: Guthaben von " + player.getName() + " wurde per DB-Sync von " + current + " auf " + amount + " gesetzt.");
            }
            if (amount > current) {
               service.deposit(player, amount - current);
            } else if (amount < current) {
               service.withdraw(player, current - amount);
            }
         } else {
            this.warn("Vault-/Economy-Modul ist aktiviert, aber kein Economy-Anbieter verfügbar.");
         }
      } finally {
         APPLYING_SYNC.remove();
      }
   }

   public record NetworkOnlinePlayer(UUID uuid, String name, String serverId, boolean local) {
   }

   public boolean isNetworkPresenceReady() {
      return this.isEnabled() && this.databaseReady && !this.stopping;
   }

   public String localServerLabel() {
      String configured = this.config.getString("settings.server-id", "").trim();
      return configured.isEmpty() ? "Server" : configured;
   }

   /** Liefert alle aktuell weltweit (über alle verbundenen Server + lokal) online befindlichen Spieler. */
   public Map<UUID, NetworkOnlinePlayer> getNetworkOnlinePlayers() {
      Map<UUID, NetworkOnlinePlayer> merged = new LinkedHashMap<>();
      if (this.isNetworkPresenceReady()) {
         merged.putAll(this.networkOnlineCache);
      }
      String localServer = this.localServerLabel();
      for (Player p : Bukkit.getOnlinePlayers()) {
         merged.put(p.getUniqueId(), new NetworkOnlinePlayer(p.getUniqueId(), p.getName(), localServer, true));
      }
      return merged;
   }

   /** Prüft, ob der Spieler lokal ODER auf einem anderen Server im Netzwerk online ist. */
   public boolean isOnlineAnywhere(UUID uuid) {
      if (uuid == null) {
         return false;
      }
      if (Bukkit.getPlayer(uuid) != null) {
         return true;
      }
      return this.isNetworkPresenceReady() && this.networkOnlineCache.containsKey(uuid);
   }

   /** Liefert den Servernamen, auf dem der Spieler aktuell online ist (oder null, wenn offline). */
   public String getOnlineServerLabel(UUID uuid) {
      if (uuid == null) {
         return null;
      }
      if (Bukkit.getPlayer(uuid) != null) {
         return this.localServerLabel();
      }
      if (!this.isNetworkPresenceReady()) {
         return null;
      }
      NetworkOnlinePlayer remote = this.networkOnlineCache.get(uuid);
      if (remote == null) {
         return null;
      }
      return (remote.serverId() == null || remote.serverId().isBlank()) ? "Netzwerk" : remote.serverId();
   }

   /** Sucht einen online befindlichen Spieler lokal oder auf einem anderen Server anhand des Namens. */
   public NetworkOnlinePlayer findNetworkOnlineByName(String rawName) {
      if (rawName == null || rawName.isBlank()) {
         return null;
      }
      String trimmed = rawName.trim();
      Player local = Bukkit.getPlayerExact(trimmed);
      if (local != null && local.isOnline()) {
         return new NetworkOnlinePlayer(local.getUniqueId(), local.getName(), this.localServerLabel(), true);
      }
      if (this.isNetworkPresenceReady()) {
         for (NetworkOnlinePlayer p : this.networkOnlineCache.values()) {
            if (p.name() != null && p.name().equalsIgnoreCase(trimmed)) {
               return p;
            }
         }
      }
      return null;
   }

   /** Sendet eine formatierte Nachricht an genau diesen Spieler – sofort lokal oder weltweit über die DB-Queue. */
   public void sendPlayerMessageWorldwide(UUID targetUuid, String formattedLegacyMessage) {
      if (targetUuid == null || formattedLegacyMessage == null || formattedLegacyMessage.isBlank()) {
         return;
      }
      Player local = Bukkit.getPlayer(targetUuid);
      if (local != null && local.isOnline()) {
         Runnable deliver = () -> {
            if (local.isOnline()) {
               local.sendMessage(color(formattedLegacyMessage));
            }
         };
         if (Bukkit.isPrimaryThread()) {
            deliver.run();
         } else {
            Bukkit.getScheduler().runTask(this.plugin, deliver);
         }
         return;
      }
      this.enqueueNetworkMessageAsync(targetUuid, "MESSAGE", formattedLegacyMessage, 0.0);
   }

   /** Schreibt einem Spieler auf einem anderen Server atomar Geld gut und zeigt ihm dort sofort die Nachricht. */
   public void deliverCrossServerMoneyCredit(UUID targetUuid, double amount, String formattedLegacyMessage) {
      if (targetUuid == null || !Double.isFinite(amount) || amount <= 0.0) {
         return;
      }
      this.enqueueNetworkMessageAsync(targetUuid, "MONEY_CREDIT", formattedLegacyMessage == null ? "" : formattedLegacyMessage, amount);
   }

   private void enqueueNetworkMessageAsync(UUID targetUuid, String actionType, String payload, double moneyDelta) {
      if (!this.isNetworkPresenceReady()) {
         return;
      }
      ExecutorService exec = this.networkMessagingExecutor;
      if (exec == null || exec.isShutdown()) {
         return;
      }
      final long now = System.currentTimeMillis();
      exec.execute(() -> {
         try (Connection conn = this.openConnection();
              PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO `" + NETWORK_MESSAGES_TABLE + "` (`target_uuid`, `action_type`, `payload`, `money_delta`, `created_at`) VALUES (?, ?, ?, ?, ?)"
              )) {
            ps.setString(1, targetUuid.toString());
            ps.setString(2, actionType);
            ps.setString(3, payload);
            ps.setDouble(4, moneyDelta);
            ps.setLong(5, now);
            ps.executeUpdate();
         } catch (Exception ex) {
            this.logBridgeError("Weltweite Nachricht/Gutschrift konnte nicht gespeichert werden.", ex);
         }
      });
   }

   private void tickNetworkPresenceAndMessages() {
      if (!this.isNetworkPresenceReady() || this.networkPollRunning) {
         return;
      }
      ExecutorService exec = this.networkMessagingExecutor;
      if (exec == null || exec.isShutdown()) {
         return;
      }
      List<Map.Entry<UUID, String>> localSnapshot = new ArrayList<>();
      for (Player p : Bukkit.getOnlinePlayers()) {
         localSnapshot.add(Map.entry(p.getUniqueId(), p.getName()));
      }
      final String localServer = this.localServerLabel();
      final long now = System.currentTimeMillis();
      final boolean doHeartbeat = !localSnapshot.isEmpty() && (now - this.lastPresenceHeartbeatMs >= 25_000L);
      final boolean doPresenceFetch = (now - this.lastPresenceFetchMs >= 4_000L);
      final boolean doCleanup = (now - this.lastMessageCleanupMs >= 300_000L);

      this.networkPollRunning = true;
      exec.execute(() -> {
         try (Connection conn = this.openConnection()) {
            if (doHeartbeat) {
               this.lastPresenceHeartbeatMs = now;
               String nowStr = Long.toString(now);
               try (PreparedStatement ps = conn.prepareStatement(
                  "INSERT INTO `mpb_player_index` (`uuid`, `player_name`, `timestamp`, `online`, `server_id`) VALUES (?, ?, ?, TRUE, ?) "
                     + "ON DUPLICATE KEY UPDATE `player_name`=VALUES(`player_name`), `timestamp`=VALUES(`timestamp`), `online`=TRUE, `server_id`=VALUES(`server_id`)"
               )) {
                  for (Map.Entry<UUID, String> entry : localSnapshot) {
                     ps.setString(1, entry.getKey().toString());
                     ps.setString(2, entry.getValue());
                     ps.setString(3, nowStr);
                     ps.setString(4, localServer);
                     ps.addBatch();
                  }
                  ps.executeBatch();
               }
            }

            if (doPresenceFetch) {
               this.lastPresenceFetchMs = now;
               Map<UUID, NetworkOnlinePlayer> fresh = new LinkedHashMap<>();
               try (PreparedStatement ps = conn.prepareStatement(
                  "SELECT `uuid`, `player_name`, `server_id`, `timestamp` FROM `mpb_player_index` WHERE `online` = TRUE"
               );
                    ResultSet rs = ps.executeQuery()) {
                  while (rs.next()) {
                     String rawUuid = rs.getString(1);
                     if (rawUuid == null || rawUuid.isBlank()) continue;
                     UUID id;
                     try {
                        id = UUID.fromString(rawUuid.trim());
                     } catch (IllegalArgumentException ignored) {
                        continue;
                     }
                     String name = rs.getString(2);
                     String srv = rs.getString(3);
                     long ts = 0L;
                     try {
                        String rawTs = rs.getString(4);
                        if (rawTs != null && !rawTs.isBlank()) {
                           ts = Long.parseLong(rawTs.trim());
                        }
                     } catch (NumberFormatException ignored) {
                     }
                     boolean isLocalSrv = srv != null && srv.equalsIgnoreCase(localServer);
                     // Veraltete Einträge (z. B. nach Server-Crash) nach 3 Minuten ignorieren
                     if (ts > 0L && (now - ts) > PRESENCE_STALE_MS) {
                        continue;
                     }
                     if (!isLocalSrv) {
                        fresh.put(id, new NetworkOnlinePlayer(
                           id,
                           (name == null || name.isBlank()) ? id.toString().substring(0, 8) : name.trim(),
                           (srv == null || srv.isBlank()) ? "Netzwerk" : srv.trim(),
                           false
                        ));
                     }
                  }
               }
               this.networkOnlineCache.clear();
               this.networkOnlineCache.putAll(fresh);
            }

            if (!localSnapshot.isEmpty()) {
               StringBuilder inClause = new StringBuilder();
               for (int i = 0; i < localSnapshot.size(); i++) {
                  if (i > 0) inClause.append(',');
                  inClause.append('?');
               }
               List<PendingNetworkMessage> toDeliver = new ArrayList<>();
               try (PreparedStatement ps = conn.prepareStatement(
                  "SELECT `id`, `target_uuid`, `action_type`, `payload`, `money_delta` FROM `" + NETWORK_MESSAGES_TABLE
                     + "` WHERE `target_uuid` IN (" + inClause + ") ORDER BY `id` ASC LIMIT 50"
               )) {
                  for (int i = 0; i < localSnapshot.size(); i++) {
                     ps.setString(i + 1, localSnapshot.get(i).getKey().toString());
                  }
                  try (ResultSet rs = ps.executeQuery()) {
                     while (rs.next()) {
                        long id = rs.getLong(1);
                        UUID targetUuid = UUID.fromString(rs.getString(2));
                        String action = rs.getString(3);
                        String payload = rs.getString(4);
                        double delta = rs.getDouble(5);
                        toDeliver.add(new PendingNetworkMessage(id, targetUuid, action, payload, delta));
                     }
                  }
               }
               if (!toDeliver.isEmpty()) {
                  List<PendingNetworkMessage> claimed = new ArrayList<>();
                  try (PreparedStatement del = conn.prepareStatement("DELETE FROM `" + NETWORK_MESSAGES_TABLE + "` WHERE `id` = ?")) {
                     for (PendingNetworkMessage msg : toDeliver) {
                        del.setLong(1, msg.id());
                        if (del.executeUpdate() == 1) {
                           claimed.add(msg);
                        }
                     }
                  }
                  if (!claimed.isEmpty() && this.plugin.isEnabled()) {
                     Bukkit.getScheduler().runTask(this.plugin, () -> this.deliverClaimedNetworkMessages(claimed));
                  }
               }
            }

            if (doCleanup) {
               this.lastMessageCleanupMs = now;
               try (PreparedStatement delOld = conn.prepareStatement("DELETE FROM `" + NETWORK_MESSAGES_TABLE + "` WHERE `created_at` < ?")) {
                  delOld.setLong(1, now - MESSAGE_TTL_MS);
                  delOld.executeUpdate();
               }
            }
         } catch (Exception ex) {
            // Stille Toleranz bei kurzzeitigem DB-Hickup
         } finally {
            this.networkPollRunning = false;
         }
      });
   }

   private void deliverClaimedNetworkMessages(List<PendingNetworkMessage> claimed) {
      EconomyService economy = this.plugin.getEconomyService();
      for (PendingNetworkMessage msg : claimed) {
         Player online = Bukkit.getPlayer(msg.targetUuid());
         if (online == null || !online.isOnline()) {
            // Spieler ist exakt in diesem Tick gewechselt -> wieder einreihen, damit nichts verloren geht!
            this.enqueueNetworkMessageAsync(msg.targetUuid(), msg.actionType(), msg.payload(), msg.moneyDelta());
            continue;
         }
         if ("MONEY_CREDIT".equalsIgnoreCase(msg.actionType()) && msg.moneyDelta() > 0.0 && economy != null) {
            economy.deposit(online, msg.moneyDelta());
            if (msg.payload() != null && !msg.payload().isBlank()) {
               online.sendMessage(color(msg.payload()));
            }
            try {
               online.playSound(online.getLocation(), "entity.experience_orb.pickup", 0.75F, 1.25F);
            } catch (Throwable ignored) {
            }
         } else if (msg.payload() != null && !msg.payload().isBlank()) {
            online.sendMessage(color(msg.payload()));
            try {
               online.playSound(online.getLocation(), "block.note_block.chime", 0.65F, 1.3F);
            } catch (Throwable ignored) {
            }
         }
      }
   }

   private record PendingNetworkMessage(long id, UUID targetUuid, String actionType, String payload, double moneyDelta) {
   }

   public boolean isMoneySyncActive() {
      return this.isEnabled() && this.databaseReady && !this.stopping && this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.MONEY);
   }

   public boolean hasAuthoritativeMoneySnapshot() {
      return this.isMoneySyncActive() && this.networkMoneySnapshotLoaded;
   }

   public boolean isOnlineLocally(UUID uuid) {
      return uuid != null && this.localOnlinePlayers.contains(uuid);
   }

   public Double getCachedNetworkBalance(UUID uuid) {
      return uuid == null ? null : this.cachedNetworkBalances.get(uuid);
   }

   public String getCachedNetworkName(UUID uuid) {
      return uuid == null ? null : this.cachedNetworkNames.get(uuid);
   }

   static boolean shouldAcceptMoneyPush(boolean forceOverwrite, boolean syncing, boolean localOnline, boolean loaded) {
      if (forceOverwrite) {
         return true;
      }
      if (syncing) {
         return false;
      }
      return !localOnline || loaded;
   }

   public void notifyBalanceChanged(UUID uuid, String playerName, double newBalance, boolean forceOverwrite) {
      if (uuid == null || !Double.isFinite(newBalance) || Boolean.TRUE.equals(APPLYING_SYNC.get())) {
         return;
      }
      if (!this.isMoneySyncActive()) {
         return;
      }
      if (!shouldAcceptMoneyPush(forceOverwrite, this.syncingPlayers.contains(uuid), this.localOnlinePlayers.contains(uuid), this.loadedPlayers.contains(uuid))) {
         return;
      }
      this.cachedNetworkBalances.put(uuid, newBalance);
      if (playerName != null && !playerName.isBlank()) {
         this.cachedNetworkNames.put(uuid, playerName);
      }
      this.pendingMoneyPushes.compute(uuid, (id, prev) -> new PendingMoneyPush(
         (playerName != null && !playerName.isBlank()) ? playerName : (prev == null ? null : prev.playerName),
         newBalance,
         forceOverwrite || (prev != null && prev.forceOverwrite)
      ));
      if (forceOverwrite) {
         this.lastNetworkMoneyFetchMs = 0L;
      }
   }

   private void tickMoneySync() {
      if (!this.isMoneySyncActive()) {
         return;
      }
      if (!this.pendingMoneyPushes.isEmpty()) {
         ExecutorService executor = this.databaseExecutor;
         if (executor != null && !executor.isShutdown()) {
            executor.execute(this::flushPendingMoneyPushes);
         }
      }
      long now = System.currentTimeMillis();
      if (now - this.lastNetworkMoneyFetchMs >= 15000L && !this.networkMoneyRefreshing) {
         this.refreshNetworkMoneyCacheAsync(null);
      }
   }

   private boolean isMarkedOnlineOnOtherServerAnyTime(Connection connection, UUID uuid) throws SQLException {
      String localServer = this.config.getString("settings.server-id", "").trim();
      try (PreparedStatement stmt = connection.prepareStatement("SELECT `online`,`server_id`,`timestamp` FROM `mpb_player_index` WHERE `uuid`=? LIMIT 1")) {
         stmt.setString(1, uuid.toString());
         try (ResultSet rs = stmt.executeQuery()) {
            if (!rs.next() || !rs.getBoolean("online")) {
               return false;
            }
            String otherServer = rs.getString("server_id");
            if (!localServer.isEmpty() && otherServer != null && otherServer.equalsIgnoreCase(localServer)) {
               return false;
            }
            long ts = 0L;
            try {
               ts = Long.parseLong(String.valueOf(rs.getObject("timestamp")));
            } catch (NumberFormatException ignored) {
            }
            // Ignore crashed/stale server flags older than 5 minutes
            return ts <= 0L || (System.currentTimeMillis() - ts) < 300_000L;
         }
      }
   }

   private void flushPendingMoneyPushes() {
      this.flushPendingMoneyPushesInternal(false);
   }

   private void flushPendingMoneyPushesInternal(boolean duringShutdown) {
      boolean active = duringShutdown
         ? (this.isEnabled() && this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.MONEY))
         : this.isMoneySyncActive();
      if (!active || this.pendingMoneyPushes.isEmpty()) {
         return;
      }
      Map<UUID, PendingMoneyPush> batch = new LinkedHashMap<>();
      for (UUID key : new ArrayList<>(this.pendingMoneyPushes.keySet())) {
         PendingMoneyPush removed = this.pendingMoneyPushes.remove(key);
         if (removed != null) {
            batch.put(key, removed);
         }
      }
      if (batch.isEmpty()) {
         return;
      }
      try (Connection connection = this.openConnection()) {
         String moneyTable = this.tableName(MySqlPlayerBridgeFeature.Module.MONEY);
         String upsertMoney = "INSERT INTO `" + moneyTable + "` (`uuid`,`money`) VALUES (?,?) ON DUPLICATE KEY UPDATE `money`=VALUES(`money`)";
         String upsertName = "INSERT INTO `mpb_player_index` (`uuid`,`player_name`,`timestamp`,`online`,`server_id`) VALUES (?,?,?,FALSE,'') "
            + "ON DUPLICATE KEY UPDATE `player_name`=VALUES(`player_name`)";
         try (PreparedStatement moneyStmt = connection.prepareStatement(upsertMoney);
              PreparedStatement nameStmt = connection.prepareStatement(upsertName)) {
            String nowStr = Long.toString(System.currentTimeMillis());
            for (Map.Entry<UUID, PendingMoneyPush> entry : batch.entrySet()) {
               UUID uuid = entry.getKey();
               PendingMoneyPush push = entry.getValue();
               boolean safeToWrite = push.forceOverwrite
                  || this.localOnlinePlayers.contains(uuid)
                  || !this.isMarkedOnlineOnOtherServerAnyTime(connection, uuid);
               if (!safeToWrite) {
                  continue;
               }
               moneyStmt.setString(1, uuid.toString());
               moneyStmt.setDouble(2, push.balance);
               moneyStmt.executeUpdate();
               this.cachedNetworkBalances.put(uuid, push.balance);
               if (push.playerName != null && !push.playerName.isBlank()) {
                  nameStmt.setString(1, uuid.toString());
                  nameStmt.setString(2, push.playerName);
                  nameStmt.setString(3, nowStr);
                  nameStmt.executeUpdate();
                  this.cachedNetworkNames.put(uuid, push.playerName);
               }
            }
         }
      } catch (SQLException ex) {
         if (!ResilientJdbc.isTransientConnectionError(ex)) {
            this.logBridgeError("Kontostand-Sync konnte nicht in die Datenbank geschrieben werden.", ex);
         }
      }
   }

   public void fetchLiveBalancesForBaltop(java.util.function.Consumer<NetworkMoneySnapshot> callback) {
      if (!this.isMoneySyncActive()) {
         callback.accept(null);
         return;
      }
      if (!this.pendingMoneyPushes.isEmpty()) {
         ExecutorService dbExec = this.databaseExecutor;
         if (dbExec != null && !dbExec.isShutdown()) {
            dbExec.execute(this::flushPendingMoneyPushes);
         }
      }
      long now = System.currentTimeMillis();
      if (this.networkMoneySnapshotLoaded && (now - this.lastNetworkMoneyFetchMs) < 3000L) {
         callback.accept(this.buildLiveMergedSnapshotOnMainThread());
         return;
      }
      this.refreshNetworkMoneyCacheAsync(callback);
   }

   private void refreshNetworkMoneyCacheAsync(java.util.function.Consumer<NetworkMoneySnapshot> callback) {
      ExecutorService queryExec = this.moneyQueryExecutor;
      if (!this.isMoneySyncActive() || queryExec == null || queryExec.isShutdown()) {
         if (callback != null) {
            callback.accept(null);
         }
         return;
      }
      this.networkMoneyRefreshing = true;
      final String moneyTable = this.tableName(MySqlPlayerBridgeFeature.Module.MONEY);
      queryExec.execute(() -> {
         Map<UUID, Double> dbBalances = new LinkedHashMap<>();
         Map<UUID, String> dbNames = new LinkedHashMap<>();
         boolean ok = false;
         try (Connection connection = this.openConnection();
              PreparedStatement stmt = connection.prepareStatement(
                 "SELECT m.`uuid`, m.`money`, i.`player_name` FROM `" + moneyTable + "` m LEFT JOIN `mpb_player_index` i ON m.`uuid` = i.`uuid`"
              );
              ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
               String rawUuid = rs.getString(1);
               if (rawUuid == null || rawUuid.isBlank()) {
                  continue;
               }
               UUID uuid;
               try {
                  uuid = UUID.fromString(rawUuid.trim());
               } catch (IllegalArgumentException ignored) {
                  continue;
               }
               Object rawMoney = rs.getObject(2);
               if (rawMoney == null) {
                  continue;
               }
               double money = this.number(rawMoney).doubleValue();
               if (!Double.isFinite(money)) {
                  continue;
               }
               dbBalances.put(uuid, Math.max(0.0, money));
               String name = rs.getString(3);
               if (name != null && !name.isBlank()) {
                  dbNames.put(uuid, name);
               }
            }
            ok = true;
         } catch (SQLException ex) {
            if (!ResilientJdbc.isTransientConnectionError(ex)) {
               this.logBridgeError("Baltop-Kontostände konnten nicht abgefragt werden.", ex);
            }
         } finally {
            this.networkMoneyRefreshing = false;
         }

         if (!ok) {
            if (callback != null && this.plugin.isEnabled()) {
               try {
                  Bukkit.getScheduler().runTask(this.plugin, () -> {
                     if (this.plugin.isEnabled()) {
                        callback.accept(this.networkMoneySnapshotLoaded ? this.buildLiveMergedSnapshotOnMainThread() : null);
                     }
                  });
               } catch (RuntimeException ignored) {
               }
            }
            return;
         }

         // Merge DB snapshot into thread-safe caches while preserving pending pushes & local online players
         Set<UUID> keepKeys = ConcurrentHashMap.newKeySet();
         keepKeys.addAll(dbBalances.keySet());
         keepKeys.addAll(this.localOnlinePlayers);
         keepKeys.addAll(this.pendingMoneyPushes.keySet());
         for (Map.Entry<UUID, Double> e : dbBalances.entrySet()) {
            UUID id = e.getKey();
            if (!this.localOnlinePlayers.contains(id) && !this.pendingMoneyPushes.containsKey(id)) {
               this.cachedNetworkBalances.put(id, e.getValue());
            }
         }
         this.cachedNetworkBalances.keySet().removeIf(id -> !keepKeys.contains(id));
         this.cachedNetworkNames.putAll(dbNames);
         this.lastNetworkMoneyFetchMs = System.currentTimeMillis();
         this.networkMoneySnapshotLoaded = true;

         if (this.plugin.isEnabled()) {
            try {
               Bukkit.getScheduler().runTask(this.plugin, () -> {
                  if (!this.plugin.isEnabled()) {
                     return;
                  }
                  NetworkMoneySnapshot merged = this.buildLiveMergedSnapshotOnMainThread();
                  if (this.plugin.getEconomyService() instanceof de.greenattack.system.economy.GreenAttackEconomyService ga) {
                     Set<UUID> protectedLocal = new java.util.HashSet<>(this.localOnlinePlayers);
                     protectedLocal.addAll(this.syncingPlayers);
                     protectedLocal.addAll(this.pendingMoneyPushes.keySet());
                     ga.reconcileWithNetworkBalances(dbBalances, dbNames, protectedLocal);
                  }
                  if (callback != null) {
                     callback.accept(merged);
                  }
               });
            } catch (RuntimeException ignored) {
            }
         }
      });
   }

   private NetworkMoneySnapshot buildLiveMergedSnapshotOnMainThread() {
      Map<UUID, Double> mergedBalances = new LinkedHashMap<>(this.cachedNetworkBalances);
      Map<UUID, String> mergedNames = new LinkedHashMap<>(this.cachedNetworkNames);
      for (Map.Entry<UUID, PendingMoneyPush> entry : this.pendingMoneyPushes.entrySet()) {
         mergedBalances.put(entry.getKey(), entry.getValue().balance);
         if (entry.getValue().playerName != null && !entry.getValue().playerName.isBlank()) {
            mergedNames.put(entry.getKey(), entry.getValue().playerName);
         }
      }
      EconomyService service = this.plugin.getEconomyService();
      if (service != null) {
         for (Player online : Bukkit.getOnlinePlayers()) {
            UUID id = online.getUniqueId();
            if (this.syncingPlayers.contains(id)) {
               continue;
            }
            double live = service instanceof de.greenattack.system.economy.GreenAttackEconomyService ga
               ? ga.localBalanceDirect(id)
               : service.balance(online);
            if (Double.isFinite(live)) {
               mergedBalances.put(id, Math.max(0.0, live));
               this.cachedNetworkBalances.put(id, Math.max(0.0, live));
            }
            if (online.getName() != null && !online.getName().isBlank()) {
               mergedNames.put(id, online.getName());
               this.cachedNetworkNames.put(id, online.getName());
            }
         }
      }
      return new NetworkMoneySnapshot(mergedBalances, mergedNames);
   }

   private record PendingMoneyPush(String playerName, double balance, boolean forceOverwrite) {
   }

   public record NetworkMoneySnapshot(Map<UUID, Double> balances, Map<UUID, String> names) {
   }

   private String serializeEffects(Player player) {
      JsonArray effects = new JsonArray();

      for (PotionEffect effect : player.getActivePotionEffects()) {
         JsonObject value = new JsonObject();
         value.addProperty("type", effect.getType().getKey().toString());
         value.addProperty("duration", effect.getDuration());
         value.addProperty("amplifier", effect.getAmplifier());
         value.addProperty("ambient", effect.isAmbient());
         value.addProperty("particles", effect.hasParticles());
         value.addProperty("icon", effect.hasIcon());
         effects.add(value);
      }

      return this.encodeJson(effects);
   }

   @SuppressWarnings("deprecation")
   private void applyEffects(Player player, String encoded) {
      for (PotionEffect existing : new ArrayList<>(player.getActivePotionEffects())) {
         player.removePotionEffect(existing.getType());
      }
      for (JsonElement element : this.decodeJson(encoded)) {
         JsonObject value = element.getAsJsonObject();
         String rawType = value.get("type").getAsString();
         PotionEffectType type = null;
         NamespacedKey key = NamespacedKey.fromString(rawType.toLowerCase(Locale.ROOT));
         if (key != null) {
            type = Registry.EFFECT.get(key);
         }
         if (type == null) {
            type = PotionEffectType.getByName(rawType);
         }
         if (type != null) {
            player.addPotionEffect(
               new PotionEffect(
                  type,
                  value.get("duration").getAsInt(),
                  value.get("amplifier").getAsInt(),
                  value.get("ambient").getAsBoolean(),
                  value.get("particles").getAsBoolean(),
                  value.get("icon").getAsBoolean()
               )
            );
         }
      }
   }

   private String serializeAdvancements(Player player) {
      JsonArray values = new JsonArray();
      Iterator<Advancement> advancements = Bukkit.getServer().advancementIterator();

      while (advancements.hasNext()) {
         Advancement advancement = advancements.next();
         AdvancementProgress progress = player.getAdvancementProgress(advancement);
         if (progress.isDone() || !progress.getAwardedCriteria().isEmpty()) {
            JsonObject value = new JsonObject();
            value.addProperty("type", advancement.getKey().toString());
            value.addProperty("done", progress.isDone());
            value.addProperty("awardedCriteria", String.join(",", progress.getAwardedCriteria()));
            values.add(value);
         }
      }

      return this.encodeJson(values);
   }

   private void applyAdvancements(Player player, String encoded) {
      for (JsonElement element : this.decodeJson(encoded)) {
         JsonObject value = element.getAsJsonObject();
         String keyText = value.get("type").getAsString();
         NamespacedKey key = NamespacedKey.fromString(keyText);
         if (key != null) {
            Advancement advancement = Bukkit.getAdvancement(key);
            if (advancement != null) {
               AdvancementProgress progress = player.getAdvancementProgress(advancement);
               String criteria = value.has("awardedCriteria") ? value.get("awardedCriteria").getAsString() : "";
               if (!criteria.isBlank()) {
                  for (String criterion : criteria.split(",")) {
                     if ((criterion.isBlank() || !progress.getAwardedCriteria().contains(criterion)) && !criterion.isBlank()) {
                        progress.awardCriteria(criterion);
                     }
                  }
               }
            }
         }
      }
   }

   private String serializeStatistics(Player player) {
      JsonArray values = new JsonArray();

      for (Statistic statistic : Statistic.values()) {
         try {
            switch (statistic.getType()) {
               case UNTYPED:
                  this.addStatistic(values, statistic, null, player.getStatistic(statistic));
                  break;
               case BLOCK:
                  for (Material material : Material.values()) {
                     if (material.isBlock()) {
                        this.addStatistic(values, statistic, material.name(), player.getStatistic(statistic, material));
                     }
                  }
                  break;
               case ITEM:
                  for (Material material : Material.values()) {
                     if (material.isItem()) {
                        this.addStatistic(values, statistic, material.name(), player.getStatistic(statistic, material));
                     }
                  }
                  break;
               case ENTITY:
                  for (EntityType entity : EntityType.values()) {
                     try {
                        this.addStatistic(values, statistic, entity.name(), player.getStatistic(statistic, entity));
                     } catch (IllegalArgumentException var12) {
                     }
                  }
            }
         } catch (Exception var13) {
         }
      }

      return this.encodeJson(values);
   }

   private void addStatistic(JsonArray values, Statistic statistic, String subType, int amount) {
      if (amount != 0) {
         JsonObject value = new JsonObject();
         value.addProperty("type", statistic.name());
         if (subType != null) {
            value.addProperty("subType", subType);
         }

         value.addProperty("value", amount);
         values.add(value);
      }
   }

   private void applyStatistics(Player player, String encoded) {
      for (JsonElement element : this.decodeJson(encoded)) {
         JsonObject value = element.getAsJsonObject();

         Statistic statistic;
         try {
            statistic = Statistic.valueOf(value.get("type").getAsString());
         } catch (IllegalArgumentException exception) {
            continue;
         }

         int amount = value.get("value").getAsInt();

         try {
            switch (statistic.getType()) {
               case UNTYPED:
                  player.setStatistic(statistic, amount);
                  break;
               case BLOCK:
                  Material materialx = Material.matchMaterial(value.get("subType").getAsString());
                  if (materialx != null && materialx.isBlock()) {
                     player.setStatistic(statistic, materialx, amount);
                  }
                  break;
               case ITEM:
                  Material material = Material.matchMaterial(value.get("subType").getAsString());
                  if (material != null && material.isItem()) {
                     player.setStatistic(statistic, material, amount);
                  }
                  break;
               case ENTITY:
                  player.setStatistic(statistic, EntityType.valueOf(value.get("subType").getAsString()), amount);
            }
         } catch (Exception var9) {
         }
      }
   }

   private String encodeJson(JsonElement value) {
      return Base64.getEncoder().encodeToString(this.gson.toJson(value).getBytes(StandardCharsets.UTF_8));
   }

   private JsonArray decodeJson(String value) {
      JsonArray result = (JsonArray)this.gson.fromJson(new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8), JsonArray.class);
      return result == null ? new JsonArray() : result;
   }

   private Economy getEconomy() {
      RegisteredServiceProvider<Economy> registration = Bukkit.getServicesManager().getRegistration(Economy.class);
      return registration == null ? null : (Economy)registration.getProvider();
   }

   private void handleSyncFailure(Player player, Exception exception) {
      this.logBridgeError("Synchronisierung fehlgeschlagen für " + player.getName(), exception);
      if (this.config.getBoolean("settings.kickPlayerOnSyncFail", true)) {
         this.queueKick(player, "messages.sync-failed", "&cDie Synchronisierung ist fehlgeschlagen.");
      }
   }

   private void queueKick(Player player, String messagePath, String fallback) {
      Bukkit.getScheduler().runTask(this.plugin, () -> this.kick(player, messagePath, fallback));
   }

   private void kick(Player player, String messagePath, String fallback) {
      if (player.isOnline()) {
         player.kickPlayer(this.message(messagePath, fallback));
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onAsyncPreLogin(AsyncPlayerPreLoginEvent event) {
      if (this.isEnabled()
         && this.hasEnabledModule()
         && this.config.getBoolean("settings.no-entry-protection", false)
         && !this.config.getBoolean("settings.create-missing-player-data", true)) {
         if (this.databaseReady && this.databaseExecutor != null) {
            try (Connection connection = this.openConnection()) {
               if (!this.playerIndexExists(connection, event.getUniqueId())) {
                  event.disallow(Result.KICK_OTHER, this.message("messages.no-entry", "&cFür dich sind keine synchronisierten Daten vorhanden."));
               }
            } catch (Exception exception) {
               this.logBridgeError("No-Entry-Prüfung fehlgeschlagen.", exception);
               if (this.config.getBoolean("settings.kickPlayerOnSyncFail", true)) {
                  event.disallow(
                     Result.KICK_OTHER,
                     this.message("messages.database-not-ready", "&cDeine Daten können gerade nicht geladen werden. Bitte versuche es später erneut.")
                  );
               }
            }
         } else {
            if (this.config.getBoolean("settings.kickPlayerOnSyncFail", true)) {
               event.disallow(
                  Result.KICK_OTHER,
                  this.message("messages.database-not-ready", "&cDeine Daten können gerade nicht geladen werden. Bitte versuche es später erneut.")
               );
            }
         }
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onJoin(PlayerJoinEvent event) {
      this.onPlayerJoin(event.getPlayer());
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onQuit(PlayerQuitEvent event) {
      this.onPlayerQuit(event.getPlayer());
   }

   @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
   public void onDropWhileSyncing(PlayerDropItemEvent event) {
      if (this.syncingPlayers.contains(event.getPlayer().getUniqueId())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
   public void onClickWhileSyncing(InventoryClickEvent event) {
      if (this.syncingPlayers.contains(event.getWhoClicked().getUniqueId())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
   public void onDragWhileSyncing(InventoryDragEvent event) {
      if (this.syncingPlayers.contains(event.getWhoClicked().getUniqueId())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
   public void onPickupWhileSyncing(EntityPickupItemEvent event) {
      if (event.getEntity() instanceof Player player && this.syncingPlayers.contains(player.getUniqueId())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
   public void onInteractWhileSyncing(PlayerInteractEvent event) {
      if (this.syncingPlayers.contains(event.getPlayer().getUniqueId())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
   public void onSwapHandWhileSyncing(PlayerSwapHandItemsEvent event) {
      if (this.syncingPlayers.contains(event.getPlayer().getUniqueId())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onDeathWhileSyncing(PlayerDeathEvent event) {
      if (this.syncingPlayers.contains(event.getEntity().getUniqueId())) {
         event.setKeepInventory(true);
         event.getDrops().clear();
      }
   }

   private void registerAdminCommand() {
      String name = this.config.getString("settings.command-prefix", "mpb").toLowerCase(Locale.ROOT).trim();
      if (!name.matches("[a-z0-9_-]+")) {
         name = "mpb";
      }

      try {
         CommandMap map = this.plugin.getServer().getCommandMap();
         if (this.adminCommand != null && this.commandMap != null) {
            this.adminCommand.unregister(this.commandMap);
         }

         this.commandMap = map;
         this.adminCommand = new Command(name, "MySqlPlayerBridge-Verwaltung", "/" + name + " <sync|status> [Spieler|*]", List.of()) {
            public boolean execute(CommandSender sender, String label, String[] args) {
               return MySqlPlayerBridgeFeature.this.executeAdminCommand(sender, args, label);
            }

            public List<String> tabComplete(CommandSender sender, String alias, String[] args) {
               if (!MySqlPlayerBridgeFeature.this.isEnabled()
                  || !MySqlPlayerBridgeFeature.this.hasFeaturePermission(sender, MySqlPlayerBridgeFeature.this.config.getString("settings.admin-permission", "system.mysqlplayerbridge.admin"))) {
                  return List.of();
               }
               if (args.length == 1) {
                  return List.of("sync", "status").stream().filter(option -> option.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
               } else {
                  return args.length == 2 && args[0].equalsIgnoreCase("sync")
                     ? MySqlPlayerBridgeFeature.this.plugin
                        .getServer()
                        .getOnlinePlayers()
                        .stream()
                        .<String>map(Player::getName)
                        .filter(player -> player.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                        .toList()
                     : List.of();
               }
            }
         };
         this.commandMap.register(this.plugin.getName().toLowerCase(Locale.ROOT), this.adminCommand);
      } catch (RuntimeException exception) {
         this.warn("MySqlPlayerBridge-Verwaltungsbefehl konnte nicht registriert werden: " + exception.getMessage());
      }
   }

   private boolean executeAdminCommand(CommandSender sender, String[] args, String label) {
      if (!this.isEnabled()) {
         sender.sendMessage(this.message("messages.status-off", "&eDas Feature MySqlPlayerBridge ist deaktiviert."));
         return true;
      }
      if (!this.hasFeaturePermission(sender, this.config.getString("settings.admin-permission", "system.mysqlplayerbridge.admin"))) {
         sender.sendMessage(this.message("messages.no-permission", "&cDazu hast du keine Rechte."));
         return true;
      }

      if (args.length == 0) {
         sender.sendMessage(this.message("messages.command-usage", "&7Verwendung: &f/%command% <sync|status> [Spieler|*]").replace("%command%", label));
         return true;
      }

      if (args[0].equalsIgnoreCase("status")) {
         if (!this.isEnabled() || !this.hasEnabledModule()) {
            sender.sendMessage(this.message("messages.status-off", "&eKeine Module aktiviert."));
         } else if (this.databaseReady) {
            sender.sendMessage(
               this.message("messages.status-ready", "&aBridge bereit: %modules%").replace("%modules%", String.join(", ", this.enabledModuleNames()))
            );
         } else {
            sender.sendMessage(
               this.message("messages.database-not-ready", "&cDeine Daten können gerade nicht geladen werden. Bitte versuche es später erneut.")
            );
         }

         return true;
      } else if (args[0].equalsIgnoreCase("forcepush")) {
         // Notfall-Restore: schreibt das AKTUELLE Inventar (Storage, Rüstung, Nebenhand) eines lokal online Spielers
         // direkt in die Netzwerk-Datenbank – unabhängig davon, ob der Inventar-Sync auf diesem Server aktiv ist.
         if (args.length != 2) {
            sender.sendMessage(color("&7Verwendung: &f/" + label + " forcepush <Spieler>"));
            return true;
         }
         if (!this.databaseReady) {
            sender.sendMessage(this.message("messages.database-not-ready", "&cDeine Daten können gerade nicht geladen werden. Bitte versuche es später erneut."));
            this.initializeDatabase();
            return true;
         }
         Player target = Bukkit.getPlayerExact(args[1]);
         if (target == null) {
            sender.sendMessage(color("&cDer Spieler muss auf diesem Server online sein."));
            return true;
         }
         final UUID uuid = target.getUniqueId();
         final String invData;
         final String armorData;
         final String offData;
         try {
            invData = this.itemCodec.serialize(target.getInventory().getStorageContents());
            armorData = this.itemCodec.serialize(target.getInventory().getArmorContents());
            offData = this.itemCodec.serialize(new ItemStack[]{target.getInventory().getItemInOffHand()});
         } catch (Exception ex) {
            sender.sendMessage(color("&cInventar konnte nicht gelesen werden: &e" + ex.getMessage()));
            return true;
         }
         ExecutorService executor = this.databaseExecutor;
         if (executor == null || executor.isShutdown()) {
            sender.sendMessage(color("&cDatenbank-Executor ist nicht aktiv."));
            return true;
         }
         executor.execute(() -> {
            Connection connection = null;
            try {
               connection = this.acquirePlayerLock(uuid);
               this.upsertSingleColumn(connection, this.tableName(MySqlPlayerBridgeFeature.Module.INVENTORY), "inventory", uuid, invData);
               this.upsertSingleColumn(connection, this.tableName(MySqlPlayerBridgeFeature.Module.ARMOR), "armor", uuid, armorData);
               this.upsertSingleColumn(connection, this.tableName(MySqlPlayerBridgeFeature.Module.OFFHAND), "offhand", uuid, offData);
               this.plugin.getLogger().info("MySqlPlayerBridge: Inventar von " + target.getName() + " per forcepush in die Datenbank geschrieben.");
               Bukkit.getScheduler().runTask(this.plugin, () -> sender.sendMessage(color("&aInventar, Rüstung & Nebenhand von &e" + target.getName() + " &awurden in die Netzwerk-Datenbank geschrieben.")));
            } catch (Exception ex) {
               this.logBridgeError("forcepush fehlgeschlagen für " + uuid, ex);
               Bukkit.getScheduler().runTask(this.plugin, () -> sender.sendMessage(color("&cforcepush fehlgeschlagen: &e" + ex.getMessage())));
            } finally {
               this.releasePlayerLock(connection, uuid);
            }
         });
         sender.sendMessage(color("&7Schreibe Inventar von &e" + target.getName() + " &7in die Datenbank..."));
         return true;
      } else if (args[0].equalsIgnoreCase("restorecache")) {
         // Notfall-Restore: stellt ein gespeichertes Offline-Inventar aus features/inventory/offline-cache.yml
         // (Storage, Rüstung, Nebenhand) direkt in der Netzwerk-Datenbank wieder her – auch wenn der Spieler offline ist!
         if (args.length != 2) {
            sender.sendMessage(color("&7Verwendung: &f/" + label + " restorecache <Spieler|UUID>"));
            return true;
         }
         if (!this.databaseReady) {
            sender.sendMessage(this.message("messages.database-not-ready", "&cDeine Daten können gerade nicht geladen werden. Bitte versuche es später erneut."));
            this.initializeDatabase();
            return true;
         }
         java.io.File cacheFile = new java.io.File(new java.io.File(new java.io.File(this.plugin.getDataFolder(), "features"), "inventory"), "offline-cache.yml");
         if (!cacheFile.isFile()) {
            sender.sendMessage(color("&cKeine offline-cache.yml unter features/inventory/ gefunden."));
            return true;
         }
         OfflineInventoryStore store = new OfflineInventoryStore(cacheFile, this.plugin.getLogger());
         store.load();
         OfflineInventoryStore.StoredPlayerData cached = null;
         try {
            cached = store.get(UUID.fromString(args[1]));
         } catch (IllegalArgumentException ignored) {
            cached = store.findByName(args[1]);
         }
         if (cached == null || !cached.hasInventorySnapshot()) {
            sender.sendMessage(color("&cKein gespeichertes Inventar für &e" + args[1] + " &cin offline-cache.yml gefunden."));
            return true;
         }
         final UUID uuid = cached.uuid;
         final String resolvedName = (cached.playerName == null || cached.playerName.isBlank()) ? args[1] : cached.playerName;
         final ItemStack[] storage = OfflineInventoryStore.deserializeItems(cached.storageB64, OfflineInventoryStore.STORAGE_SIZE);
         final ItemStack[] armor = OfflineInventoryStore.deserializeItems(cached.armorB64, OfflineInventoryStore.ARMOR_SIZE);
         final ItemStack[] offArr = OfflineInventoryStore.deserializeItems(cached.offhandB64, 1);
         final ItemStack offhand = (offArr.length > 0 && offArr[0] != null) ? offArr[0] : new ItemStack(Material.AIR);

         int itemCount = 0;
         for (ItemStack it : storage) { if (it != null && !it.getType().isAir()) itemCount++; }
         int armorCount = 0;
         for (ItemStack it : armor) { if (it != null && !it.getType().isAir()) armorCount++; }
         final int finalItems = itemCount;
         final int finalArmor = armorCount;
         final boolean hasOff = !offhand.getType().isAir();

         final String invData;
         final String armorData;
         final String offData;
         try {
            invData = this.itemCodec.serialize(storage);
            armorData = this.itemCodec.serialize(armor);
            offData = this.itemCodec.serialize(new ItemStack[]{offhand});
         } catch (Exception ex) {
            sender.sendMessage(color("&cCache-Snapshot konnte nicht serialisiert werden: &e" + ex.getMessage()));
            return true;
         }

         ExecutorService executor = this.databaseExecutor;
         if (executor == null || executor.isShutdown()) {
            sender.sendMessage(color("&cDatenbank-Executor ist nicht aktiv."));
            return true;
         }
         executor.execute(() -> {
            Connection connection = null;
            try {
               connection = this.acquirePlayerLock(uuid);
               this.upsertSingleColumn(connection, this.tableName(MySqlPlayerBridgeFeature.Module.INVENTORY), "inventory", uuid, invData);
               this.upsertSingleColumn(connection, this.tableName(MySqlPlayerBridgeFeature.Module.ARMOR), "armor", uuid, armorData);
               this.upsertSingleColumn(connection, this.tableName(MySqlPlayerBridgeFeature.Module.OFFHAND), "offhand", uuid, offData);
               this.plugin.getLogger().info("MySqlPlayerBridge: Cache-Inventar von " + resolvedName + " (" + finalItems + " Items, " + finalArmor + " Rüstung) per restorecache in die DB geschrieben.");
               Bukkit.getScheduler().runTask(this.plugin, () -> {
                  Player online = Bukkit.getPlayer(uuid);
                  if (online != null && online.isOnline()) {
                     online.getInventory().setStorageContents(storage);
                     online.getInventory().setArmorContents(armor);
                     online.getInventory().setItemInOffHand(offhand);
                     online.updateInventory();
                  }
                  sender.sendMessage(color("&aInventar-Snapshot von &e" + resolvedName + " &a(&f" + finalItems + " Items, " + finalArmor + " Rüstung" + (hasOff ? ", 1 Nebenhand" : "") + "&a) wurde erfolgreich in die Netzwerk-Datenbank wiederhergestellt!"));
               });
            } catch (Exception ex) {
               this.logBridgeError("restorecache fehlgeschlagen für " + uuid, ex);
               Bukkit.getScheduler().runTask(this.plugin, () -> sender.sendMessage(color("&crestorecache fehlgeschlagen: &e" + ex.getMessage())));
            } finally {
               this.releasePlayerLock(connection, uuid);
            }
         });
         sender.sendMessage(color("&7Stelle gespeichertes Inventar von &e" + resolvedName + " &7aus offline-cache.yml in der Datenbank wieder her..."));
         return true;
      } else {
         if (!args[0].equalsIgnoreCase("sync") || args.length > 2) {
            sender.sendMessage(this.message("messages.command-usage", "&7Verwendung: &f/%command% <sync|status> [Spieler|*]").replace("%command%", label));
            return true;
         }

         if (!this.isEnabled() || !this.hasEnabledModule()) {
            sender.sendMessage(this.message("messages.status-off", "&eKeine Module aktiviert."));
            return true;
         }

         if (!this.databaseReady) {
            sender.sendMessage(
               this.message("messages.database-not-ready", "&cDeine Daten können gerade nicht geladen werden. Bitte versuche es später erneut.")
            );
            this.initializeDatabase();
            return true;
         }

         List<Player> targets;
         if (args.length != 1 && !args[1].equals("*")) {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
               sender.sendMessage(color("&cDer Spieler muss online sein."));
               return true;
            }

            targets = List.of(target);
         } else {
            targets = new ArrayList<>(Bukkit.getOnlinePlayers());
         }

         for (Player target : targets) {
            if (!this.loadedPlayers.contains(target.getUniqueId()) || this.syncingPlayers.contains(target.getUniqueId())) {
               continue;
            }
            MySqlPlayerBridgeFeature.PlayerSnapshot snapshot;
            try {
               snapshot = this.captureSnapshot(target);
            } catch (Exception exception) {
               this.handleSyncFailure(target, exception);
               continue;
            }

            ExecutorService executor = this.databaseExecutor;
            if (executor != null && !executor.isShutdown()) {
               executor.execute(() -> {
                  Connection connection = null;
                  try {
                     connection = this.acquirePlayerLock(snapshot.uuid);
                     this.saveSnapshot(connection, snapshot, true);
                  } catch (Exception exception) {
                     this.handleSyncFailure(target, exception);
                  } finally {
                     this.releasePlayerLock(connection, snapshot.uuid);
                  }
               });
            }
         }

         sender.sendMessage(this.message("messages.sync-started", "&aSynchronisierung gestartet."));
         return true;
      }
   }

   private boolean isModuleEnabled(MySqlPlayerBridgeFeature.Module module) {
      return this.config.getBoolean(module.configPath, false);
   }

   private boolean hasEnabledModule() {
      for (MySqlPlayerBridgeFeature.Module module : MySqlPlayerBridgeFeature.Module.values()) {
         if (this.isModuleEnabled(module)) {
            return true;
         }
      }

      return false;
   }

   private boolean usesItems() {
      return this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.INVENTORY)
         || this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.ARMOR)
         || this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.OFFHAND)
         || this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.ENDERCHEST);
   }

   private List<String> enabledModuleNames() {
      List<String> names = new ArrayList<>();

      for (MySqlPlayerBridgeFeature.Module module : MySqlPlayerBridgeFeature.Module.values()) {
         if (this.isModuleEnabled(module)) {
            names.add(module.displayName);
         }
      }

      return names;
   }

   private String message(String path, String fallback) {
      String configured = this.config.getString(path);
      return color(this.prefix() + (configured == null ? this.localizedFallback(path, fallback) : configured));
   }

   private void sendBridgeMessage(Player player, String path, String fallback) {
      if (player.isOnline()) {
         String configured = this.config.getString(path);
         String text = configured == null ? this.localizedFallback(path, fallback) : configured;
         player.sendMessage(color(this.prefix() + text));
      }
   }

   private String localizedFallback(String path, String german) {
      String language = this.config.getString("settings.language", "de-de").toLowerCase(Locale.ROOT);
      boolean english = language.startsWith("en");
      boolean chinese = language.startsWith("zh");
      if (!english && !chinese) {
         return german;
      }

      return switch (path) {
         case "messages.no-permission" -> english ? "&cYou do not have permission." : "&c你没有权限。";
         case "messages.database-not-ready" -> english ? "&cYour data is temporarily unavailable. Please try again later." : "&c你的数据暂时无法读取，请稍后重试。";
         case "messages.sync-started" -> english ? "&aSynchronization started." : "&a同步已开始。";
         case "messages.sync-failed" -> english ? "&cPlayer data could not be synchronized. Please contact an administrator." : "&c玩家数据同步失败，请联系管理员。";
         case "messages.no-entry" -> english ? "&cNo synchronized data exists for you yet." : "&c尚无你的同步数据。";
         case "messages.command-usage" -> english ? "&7Usage: &f/%command% <sync|status> [player|*]" : "&7用法：&f/%command% <sync|status> [玩家|*]";
         case "messages.status-ready" -> english ? "&aPlayer bridge ready. Enabled modules: &e%modules%" : "&a玩家数据桥已就绪。已启用模块：&e%modules%";
         case "messages.status-off" -> english ? "&eNo data modules are enabled." : "&e没有启用数据模块。";
         case "messages.sync-success" -> english ? "&aYour player data has been synchronized." : "&a你的玩家数据已同步。";
         case "messages.first-join" -> english ? "&7Your player data has been &acreated&7." : "&7已为你&a创建&7玩家数据。";
         default -> german;
      };
   }

   private String string(Map<String, Object> values, String key) {
      Object value = values.get(key);
      if (value == null) {
         throw new IllegalArgumentException("Fehlendes Datenbankfeld: " + key);
      } else {
         return String.valueOf(value);
      }
   }

   private Number number(Object value) {
      if (value instanceof Number number) {
         return number;
      } else if (value == null) {
         throw new IllegalArgumentException("Leeres numerisches Datenbankfeld.");
      } else {
         return Double.parseDouble(String.valueOf(value));
      }
   }

   private boolean bool(Object value) {
      if (value instanceof Boolean bool) {
         return bool;
      }
      if (value instanceof Number number) {
         return number.intValue() != 0;
      }
      String text = String.valueOf(value).trim();
      return text.equals("1") || Boolean.parseBoolean(text);
   }

   private void logBridgeError(String message, Throwable exception) {
      if (!this.config.getBoolean("settings.suppress-warnings", false)) {
         this.plugin
            .getLogger()
            .log(Level.WARNING, "[MySqlPlayerBridge] " + message + " " + exception.getClass().getSimpleName() + ": " + exception.getMessage());
      }
   }

   private void warn(String message) {
      if (!this.config.getBoolean("settings.suppress-warnings", false)) {
         this.plugin.getLogger().warning("[MySqlPlayerBridge] " + message);
      }
   }

   private void shutdownRuntime(boolean saveOnline) {
      this.stopping = true;
      boolean wasReady = this.databaseReady;
      this.databaseReady = false;
      if (this.periodicTask != null) {
         this.periodicTask.cancel();
         this.periodicTask = null;
      }
      if (this.moneySyncTask != null) {
         this.moneySyncTask.cancel();
         this.moneySyncTask = null;
      }
      if (this.networkPresenceTask != null) {
         this.networkPresenceTask.cancel();
         this.networkPresenceTask = null;
      }
      ExecutorService netExec = this.networkMessagingExecutor;
      if (netExec != null) {
         netExec.shutdownNow();
         this.networkMessagingExecutor = null;
      }
      this.networkOnlineCache.clear();
      ExecutorService queryExec = this.moneyQueryExecutor;
      if (queryExec != null) {
         queryExec.shutdownNow();
         this.moneyQueryExecutor = null;
      }

      if (this.adminCommand != null && this.commandMap != null) {
         this.adminCommand.unregister(this.commandMap);
         this.adminCommand = null;
      }

      ExecutorService executor = this.databaseExecutor;
      if (executor != null) {
         if (saveOnline && wasReady && this.hasEnabledModule()) {
            if (this.isModuleEnabled(MySqlPlayerBridgeFeature.Module.MONEY) && !this.pendingMoneyPushes.isEmpty()) {
               executor.execute(() -> this.flushPendingMoneyPushesInternal(true));
            }
            for (Player player : Bukkit.getOnlinePlayers()) {
               if (!this.loadedPlayers.contains(player.getUniqueId()) || this.syncingPlayers.contains(player.getUniqueId())) {
                  continue;
               }
               try {
                  MySqlPlayerBridgeFeature.PlayerSnapshot snapshot = this.captureSnapshot(player);
                  executor.execute(() -> {
                     Connection connection = null;
                     try {
                        connection = this.acquirePlayerLock(snapshot.uuid);
                        this.saveSnapshot(connection, snapshot, false);
                     } catch (Exception exception) {
                        this.logBridgeError("Abschlussspeicherung fehlgeschlagen für " + snapshot.name, exception);
                     } finally {
                        this.releasePlayerLock(connection, snapshot.uuid);
                     }
                  });
               } catch (Exception exception) {
                  this.logBridgeError("Abschlussspeicherung konnte nicht vorbereitet werden.", exception);
               }
            }
         }

         executor.shutdown();

         try {
            if (!executor.awaitTermination(10L, TimeUnit.SECONDS)) {
               executor.shutdownNow();
            }
         } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
         }

         this.databaseExecutor = null;
         this.initializing = false;
      }
      this.syncingPlayers.clear();
      this.loadedPlayers.clear();
   }

   private static final class ItemArrayCodec {
      private static final String PAPER_PREFIX = "PAPER_V1:";
      private final Method legacyFromNbt;
      private final Constructor<?> legacyContainerConstructor;

      private ItemArrayCodec() {
         Method fromNbt = null;
         Constructor<?> containerCtor = null;
         try {
            Plugin plugin = Bukkit.getPluginManager().getPlugin("NBTAPI");
            if (plugin != null && plugin.isEnabled()) {
               ClassLoader loader = plugin.getClass().getClassLoader();
               Class<?> nbtItem = Class.forName("de.tr7zw.nbtapi.NBTItem", true, loader);
               Class<?> nbtCompound = Class.forName("de.tr7zw.nbtapi.NBTCompound", true, loader);
               Class<?> nbtContainer = Class.forName("de.tr7zw.nbtapi.NBTContainer", true, loader);
               fromNbt = nbtItem.getDeclaredMethod("convertNBTtoItemArray", nbtCompound);
               containerCtor = nbtContainer.getConstructor(String.class);
            }
         } catch (Throwable ignored) {
         }
         this.legacyFromNbt = fromNbt;
         this.legacyContainerConstructor = containerCtor;
      }

      private String serialize(ItemStack[] items) {
         ItemStack[] safe = items == null ? new ItemStack[0] : items;
         byte[] bytes = ItemStack.serializeItemsAsBytes(safe);
         return PAPER_PREFIX + Base64.getEncoder().encodeToString(bytes);
      }

      private ItemStack[] deserialize(String value) throws Exception {
         if (value == null || value.isEmpty()) {
            return new ItemStack[0];
         }
         if (value.startsWith(PAPER_PREFIX)) {
            byte[] bytes = Base64.getDecoder().decode(value.substring(PAPER_PREFIX.length()));
            return ItemStack.deserializeItemsFromBytes(bytes);
         }
         if (this.legacyFromNbt != null && this.legacyContainerConstructor != null) {
            String decoded = new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
            Object container = this.legacyContainerConstructor.newInstance(decoded);
            return (ItemStack[])this.legacyFromNbt.invoke(null, container);
         }
         throw new IllegalStateException("Altes NBTAPI-Datenformat gefunden, aber NBTAPI ist nicht installiert.");
      }
   }

   private enum Module {
      INVENTORY("inventory", "_inventory", "inventory LONGTEXT", new String[]{"inventory"}, "Inventar"),
      SELECTED_HOTBAR_SLOT("selected_hotbar_slot", "_selected_hotbar_slot", "slot INT", new String[]{"slot"}, "Hotbar-Slot"),
      ENDERCHEST("enderChest", "_enderchest", "enderchest LONGTEXT", new String[]{"enderchest"}, "Endertruhe"),
      ARMOR("amorSlots", "_armor", "armor LONGTEXT", new String[]{"armor"}, "Rüstung"),
      OFFHAND("offhand", "_offhand", "offhand LONGTEXT", new String[]{"offhand"}, "Nebenhand"),
      LOCATION(
         "location",
         "_location",
         "world TEXT, x DOUBLE, y DOUBLE, z DOUBLE, yaw FLOAT, pitch FLOAT",
         new String[]{"world", "x", "y", "z", "yaw", "pitch"},
         "Standort"
      ),
      GAMEMODE("gamemode", "_gamemode", "gamemode TEXT", new String[]{"gamemode"}, "Spielmodus"),
      EXP("exp", "_exp", "exp_level INT, exp FLOAT", new String[]{"exp_level", "exp"}, "Erfahrung"),
      HEALTH(
         "health",
         "_health",
         "health DOUBLE, max_health DOUBLE, health_scaled BOOLEAN, health_scale DOUBLE",
         new String[]{"health", "max_health", "health_scaled", "health_scale"},
         "Leben"
      ),
      SATURATION("saturation", "_saturation", "saturation FLOAT, food_level INT", new String[]{"saturation", "food_level"}, "Hunger"),
      EFFECTS("effects", "_potion_effects", "effects LONGTEXT", new String[]{"effects"}, "Effekte"),
      ADVANCEMENTS("advancements", "_advancements", "advancements LONGTEXT", new String[]{"advancements"}, "Erfolge"),
      STATISTICS("statistics", "_stats", "stats LONGTEXT", new String[]{"stats"}, "Statistiken"),
      MONEY("vaultEconomy", "_money", "money DOUBLE", new String[]{"money"}, "Vault-Geld"),
      KRISTALL("kristall", "_kristall", "crystals BIGINT", new String[]{"crystals"}, "Kristalle"),
      KONTO("konto", "_konto", "accounts_yaml MEDIUMTEXT, updated_at BIGINT NOT NULL DEFAULT 0", new String[]{"accounts_yaml", "updated_at"}, "Konto-Bank");

      private final String configPath;
      private final String suffix;
      private final String columns;
      private final String[] columnNames;
      private final String displayName;

      Module(String configPath, String suffix, String columns, String[] columnNames, String displayName) {
         this.configPath = "sync." + configPath;
         this.suffix = suffix;
         this.columns = columns;
         this.columnNames = columnNames;
         this.displayName = displayName;
      }
   }

   private record PlayerSnapshot(UUID uuid, String name, Map<MySqlPlayerBridgeFeature.Module, Map<String, Object>> data) {
   }
}
