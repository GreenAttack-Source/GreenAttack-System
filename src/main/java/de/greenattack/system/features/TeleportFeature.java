package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

public final class TeleportFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener, PluginMessageListener {
   private static final DateTimeFormatter LOOKUP_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
   private final Map<UUID, TeleportFeature.TeleportRequest> requestsByReceiver = new HashMap<>();
   private final Set<UUID> autoAccept = new HashSet<>();
   private final Map<UUID, String> knownOnlineNames = new ConcurrentHashMap<>();
   private final Map<String, TeleportFeature.NetworkPlayer> proxyPlayersByName = new ConcurrentHashMap<>();
   private final Map<UUID, TeleportFeature.NetworkPlayer> proxyPlayersById = new ConcurrentHashMap<>();
   private final Set<UUID> proxyPendingReceivers = ConcurrentHashMap.newKeySet();
   private final Map<UUID, Long> notifiedRequestCreatedAt = new ConcurrentHashMap<>();
   private final Map<String, Long> dispatchedTransferTokens = new ConcurrentHashMap<>();
   private final Set<UUID> deliveringCrossServerMobs = ConcurrentHashMap.newKeySet();
   private final Map<String, TeleportFeature.NetworkPlayer> cachedDbPlayersByName = new ConcurrentHashMap<>();
   private final Map<UUID, TeleportFeature.NetworkPlayer> cachedDbPlayersById = new ConcurrentHashMap<>();
   private volatile boolean databaseRequested;
   private volatile boolean mysqlEnabled;
   private String jdbcUrl;
   private String databaseUser;
   private String databasePassword;
   private String serverId;
   private BukkitTask presenceTask;
   private BukkitTask crossServerPollTask;
   private BukkitTask proxyPlayerListTask;
   private volatile long proxySnapshotAt;
   private static final String VELOCITY_HOME_CHANNEL = "greenattack:home_connect";

   public TeleportFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "teleportsystem");
      this.normalizePermissionSettings();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, "greenattack:home_connect");
      plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, "greenattack:home_connect", this);
      this.proxyPlayerListTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> this.requestProxyPlayerList(), 20L, 100L);
      this.initializeDatabase();
   }

   public enum CrossServerMobStageResult {
      NO_MOBS,
      STAGED,
      BLOCKED_OR_FAILED
   }

   public record CachedNetworkTarget(UUID uuid, String name, String serverId) {
   }

   public boolean hasActiveProxyCompanion() {
      return this.hasFreshProxySnapshot();
   }

   public CachedNetworkTarget findCachedNetworkTarget(String name) {
      if (name == null || name.isBlank()) {
         return null;
      }
      String lower = name.toLowerCase(Locale.ROOT);
      TeleportFeature.NetworkPlayer found = this.hasFreshProxySnapshot()
         ? this.proxyPlayersByName.get(lower)
         : this.cachedDbPlayersByName.get(lower);
      return found == null ? null : new CachedNetworkTarget(found.uuid(), found.name(), found.serverId());
   }

   public CachedNetworkTarget findCachedNetworkTarget(UUID uuid) {
      if (uuid == null) {
         return null;
      }
      TeleportFeature.NetworkPlayer found = this.hasFreshProxySnapshot()
         ? this.proxyPlayersById.get(uuid)
         : this.cachedDbPlayersById.get(uuid);
      return found == null ? null : new CachedNetworkTarget(found.uuid(), found.name(), found.serverId());
   }

   public String getLocalServerId() {
      return this.serverId == null ? "" : this.serverId.trim();
   }

   public void reloadFeature() {
      this.reload();
      this.normalizePermissionSettings();
      this.initializeDatabase();
   }

   private void normalizePermissionSettings() {
      boolean changed = false;
      changed |= this.addDefault("permissions.request", "system.tpa");
      changed |= this.addDefault("permissions.request-mob", "system.tpa.mob");
      changed |= this.addDefault("permissions.request-here", "system.tpa.here");
      changed |= this.addDefault("permissions.auto", "system.tpa.auto");
      changed |= this.addDefault("permissions.admin", "system.tpa.admin");
      changed |= this.addDefault("permissions.teleport", "system.tp");
      changed |= this.addDefault("permissions.teleport-mob", "system.tp.mob");
      changed |= this.addDefault("permissions.teleport-here", "system.tp.here");
      changed |= this.addDefault("lookup.history-size", 100);
      changed |= this.addDefault("lookup.display-entries", 10);
      changed |= this.addDefault("mob-teleport.cross-server-enabled", true);
      changed |= this.addDefault("mob-teleport.blocked-servers", List.of());
      changed |= this.addDefault("mob-teleport.transfer-expire-seconds", 86400);
      changed |= this.addDefault("database.enabled", false);
      changed |= this.addDefault("database.jdbc-url", "");
      changed |= this.addDefault("database.host", "");
      changed |= this.addDefault("database.port", 3306);
      changed |= this.addDefault("database.name", "");
      changed |= this.addDefault("database.user", "");
      changed |= this.addDefault("database.password", "");
      changed |= this.addDefault("database.server-id", "");
      changed |= this.addDefault("database.connection-timeout-ms", 3000);
      changed |= this.replaceLegacyMessage("messages.usage-accept", "&7Verwendung: &f/tpaccept", "&7Verwendung: &f/tpaaccept");
      changed |= this.replaceLegacyMessage("messages.usage-accept", "&7Verwendung: &f/tpa accept", "&7Verwendung: &f/tpaaccept");
      changed |= this.replaceLegacyMessage("messages.usage-cancel", "&7Verwendung: &f/tpa cancel", "&7Verwendung: &f/tpacancel");
      changed |= this.replaceLegacyMessage("messages.usage-auto", "&7Verwendung: &f/tpauto", "&7Verwendung: &f/tpaauto");
      changed |= this.replaceLegacyMessage("messages.usage-auto", "&7Verwendung: &f/tpa auto", "&7Verwendung: &f/tpaauto");
      changed |= this.replaceLegacyMessage("messages.lookup-usage", "&7Verwendung: &f/tpa lookup", "&7Verwendung: &f/tpalookup");
      changed |= this.replaceLegacyMessage(
         "messages.database-error",
         "&cDie Teleport-Datenbank ist nicht erreichbar. Bitte Admin informieren.",
         "&cDie Teleport-Anfrage ist gerade nicht verfügbar. Bitte versuche es später erneut."
      );
      String oldHerePermission = this.config.getString("permissions.teleport-here", "");
      if (oldHerePermission.equalsIgnoreCase("system.tphere") || oldHerePermission.equalsIgnoreCase("system.tp")) {
         this.config.set("permissions.teleport-here", "system.tp.here");
         changed = true;
      }

      if (changed) {
         this.save();
      }
   }

   private void initializeDatabase() {
      if (this.presenceTask != null) {
         this.presenceTask.cancel();
         this.presenceTask = null;
      }
      if (this.crossServerPollTask != null) {
         this.crossServerPollTask.cancel();
         this.crossServerPollTask = null;
      }

      this.mysqlEnabled = false;
      this.cachedDbPlayersByName.clear();
      this.cachedDbPlayersById.clear();
      if (!this.isEnabled()) {
         this.databaseRequested = false;
         return;
      }
      this.databaseRequested = this.config.getBoolean("database.enabled", false);
      if (this.databaseRequested) {
         this.serverId = this.config.getString("database.server-id", "").trim();
         this.databaseUser = this.config.getString("database.user", "").trim();
         this.databasePassword = this.config.getString("database.password", "");
         if (!this.serverId.isBlank() && this.serverId.matches("[A-Za-z0-9_-]{1,64}") && !this.databaseUser.isBlank()) {
            this.jdbcUrl = this.config.getString("database.jdbc-url", "").trim();
            if (this.jdbcUrl.isEmpty()) {
               String host = this.config.getString("database.host", "").trim();
               String database = this.config.getString("database.name", "").trim();
               if (host.isEmpty() || database.isEmpty()) {
                  this.plugin.getLogger().severe("TPA/TP-Datenbank benötigt database.host und database.name.");
                  return;
               }

               int port = Math.max(1, Math.min(65535, this.config.getInt("database.port", 3306)));
               int timeout = Math.max(1000, Math.min(30000, this.config.getInt("database.connection-timeout-ms", 3000)));
               this.jdbcUrl = "jdbc:mysql://" + host + ":" + port + "/" + database + "?connectTimeout=" + timeout + "&socketTimeout=5000&autoReconnect=true";
            }

            try {
               Class.forName(this.jdbcUrl.startsWith("jdbc:mariadb:") ? "org.mariadb.jdbc.Driver" : "com.mysql.cj.jdbc.Driver");

               try (Connection connection = this.openDatabaseConnection()) {
                  this.createTeleportTables(connection);

                  try (PreparedStatement clear = connection.prepareStatement("UPDATE greenattack_network_players SET is_online=FALSE WHERE server_id=?")) {
                     clear.setString(1, this.serverId);
                     clear.executeUpdate();
                  }
               }

               this.mysqlEnabled = true;

               for (Player online : Bukkit.getOnlinePlayers()) {
                  this.knownOnlineNames.put(online.getUniqueId(), online.getName());
                  this.updatePresence(online.getUniqueId(), online.getName(), true);
               }

               this.presenceTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this.plugin, this::refreshPresence, 600L, 600L);
               this.crossServerPollTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this.plugin, this::pollCrossServerEvents, 30L, 30L);
               this.plugin.getLogger().info("Serverübergreifende TPA/TP-Datenbank ist bereit für Backend '" + this.serverId + "'.");
            } catch (Exception exception) {
               this.plugin.getLogger().severe("TPA/TP-Datenbank konnte nicht gestartet werden: " + ResilientJdbc.describeCompact(exception));
               if (this.plugin.isEnabled()) {
                  this.scheduleTeleportDbRecovery();
               }
            }
         } else {
            this.plugin.getLogger().severe("TPA/TP-Datenbank benötigt database.server-id und database.user in features/teleportsystem/config.yml.");
         }
      }
   }

   private void scheduleTeleportDbRecovery() {
      Bukkit.getScheduler().runTaskLaterAsynchronously(this.plugin, () -> {
         if (!this.plugin.isEnabled() || !this.isEnabled() || this.mysqlEnabled || this.jdbcUrl == null) {
            return;
         }
         try (Connection connection = this.openDatabaseConnection()) {
            this.createTeleportTables(connection);
            try (PreparedStatement clear = connection.prepareStatement("UPDATE greenattack_network_players SET is_online=FALSE WHERE server_id=?")) {
               clear.setString(1, this.serverId);
               clear.executeUpdate();
            }
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               if (!this.plugin.isEnabled() || !this.isEnabled() || this.mysqlEnabled) {
                  return;
               }
               this.mysqlEnabled = true;
               for (Player online : Bukkit.getOnlinePlayers()) {
                  this.knownOnlineNames.put(online.getUniqueId(), online.getName());
                  this.updatePresence(online.getUniqueId(), online.getName(), true);
               }
               if (this.presenceTask != null) this.presenceTask.cancel();
               if (this.crossServerPollTask != null) this.crossServerPollTask.cancel();
               this.presenceTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this.plugin, this::refreshPresence, 600L, 600L);
               this.crossServerPollTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this.plugin, this::pollCrossServerEvents, 30L, 30L);
               this.plugin.getLogger().info("Serverübergreifende TPA/TP-Datenbank nachträglich bereit für Backend '" + this.serverId + "'.");
            });
         } catch (Exception ex) {
            if (this.plugin.isEnabled()) {
               this.scheduleTeleportDbRecovery();
            }
         }
      }, 300L);
   }

   private Connection openDatabaseConnection() throws SQLException {
      return ResilientJdbc.getConnection(this.jdbcUrl, this.databaseUser, this.databasePassword);
   }

   private void createTeleportTables(Connection connection) throws SQLException {
      try (Statement statement = connection.createStatement()) {
         statement.executeUpdate(
            "CREATE TABLE IF NOT EXISTS greenattack_network_players (player_uuid CHAR(36) NOT NULL PRIMARY KEY, player_name VARCHAR(32) NOT NULL, server_id VARCHAR(64) NOT NULL, is_online BOOLEAN NOT NULL, last_seen BIGINT NOT NULL, INDEX idx_ga_network_name (player_name), INDEX idx_ga_network_online (is_online,last_seen)) ENGINE=InnoDB"
         );
         statement.executeUpdate(
            "CREATE TABLE IF NOT EXISTS greenattack_tpa_requests (receiver_uuid CHAR(36) NOT NULL PRIMARY KEY, requester_uuid CHAR(36) NOT NULL, requester_name VARCHAR(32) NOT NULL, receiver_name VARCHAR(32) NOT NULL, requester_server VARCHAR(64) NOT NULL, here BOOLEAN NOT NULL, include_mobs BOOLEAN NOT NULL DEFAULT FALSE, created_at BIGINT NOT NULL, expires_at BIGINT NOT NULL) ENGINE=InnoDB"
         );
         try {
            statement.executeUpdate("ALTER TABLE greenattack_tpa_requests ADD COLUMN include_mobs BOOLEAN NOT NULL DEFAULT FALSE");
         } catch (SQLException ignored) {
         }
         statement.executeUpdate(
            "CREATE TABLE IF NOT EXISTS greenattack_tpa_auto (player_uuid CHAR(36) NOT NULL PRIMARY KEY, enabled BOOLEAN NOT NULL) ENGINE=InnoDB"
         );
         statement.executeUpdate(
            "CREATE TABLE IF NOT EXISTS greenattack_teleport_history (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, event_time BIGINT NOT NULL, player_name VARCHAR(32) NOT NULL, by_name VARCHAR(32) NOT NULL, target_name VARCHAR(32) NOT NULL, teleport_type VARCHAR(32) NOT NULL, INDEX idx_ga_tp_history_time (event_time)) ENGINE=InnoDB"
         );
         statement.executeUpdate(
            "CREATE TABLE IF NOT EXISTS greenattack_tp_transfers (token CHAR(36) NOT NULL PRIMARY KEY, mover_uuid CHAR(36) NOT NULL, destination_uuid CHAR(36) NOT NULL, destination_server VARCHAR(64) NOT NULL DEFAULT '', actor_name VARCHAR(32) NOT NULL, teleport_type VARCHAR(32) NOT NULL, include_mobs BOOLEAN NOT NULL DEFAULT FALSE, expires_at BIGINT NOT NULL) ENGINE=InnoDB"
         );
         try {
            statement.executeUpdate("ALTER TABLE greenattack_tp_transfers ADD COLUMN destination_server VARCHAR(64) NOT NULL DEFAULT ''");
         } catch (SQLException ignored) {
         }
         try {
            statement.executeUpdate("ALTER TABLE greenattack_tp_transfers ADD COLUMN include_mobs BOOLEAN NOT NULL DEFAULT FALSE");
         } catch (SQLException ignored) {
         }
         statement.executeUpdate(
            "CREATE TABLE IF NOT EXISTS greenattack_mob_transfers (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, player_uuid CHAR(36) NOT NULL, target_server VARCHAR(64) NOT NULL, source_server VARCHAR(64) NOT NULL, mob_kind VARCHAR(32) NOT NULL, entity_type VARCHAR(64) NOT NULL, entity_width DOUBLE NOT NULL, entity_height DOUBLE NOT NULL, snapshot_nbt MEDIUMTEXT NOT NULL, created_at BIGINT NOT NULL, expires_at BIGINT NOT NULL, INDEX idx_ga_mob_transfer_player (player_uuid,target_server,expires_at)) ENGINE=InnoDB"
         );
      }
   }

   /**
    * Serialisiert Reittier & angeleinte Mobs eines Spielers in einer atomaren DB-Transaktion
    * und entfernt sie erst NACH erfolgreichem Commit (dupe-sicher, ohne NMS).
    * Kann von /tp, /tpa, /home und /clan home genutzt werden.
    */
   public CrossServerMobStageResult stageCrossServerMobs(Player player, String targetServer) {
      if (player == null || !player.isOnline()) {
         return CrossServerMobStageResult.NO_MOBS;
      }
      MobTeleportUtil.CapturedMobs captured = MobTeleportUtil.capturePlayerMobs(player);
      if (captured.isEmpty()) {
         this.send(player, "&7Hinweis: Du reitest oder leinst aktuell keinen Mob an — normaler Teleport wird ausgeführt.");
         return CrossServerMobStageResult.NO_MOBS;
      }

      boolean crossEnabled = this.config.getBoolean("mob-teleport.cross-server-enabled", true);
      List<String> blockedServers = this.config.getStringList("mob-teleport.blocked-servers");
      if (!MobTeleportUtil.isCrossServerMobTargetAllowed(crossEnabled, blockedServers, targetServer)) {
         this.send(player, "&eHinweis: Serverübergreifender Mob-Teleport nach &6" + (targetServer == null ? "?" : targetServer) + " &eist deaktiviert — deine Mobs bleiben sicher zurück.");
         return CrossServerMobStageResult.BLOCKED_OR_FAILED;
      }
      if (!this.mysqlEnabled) {
         this.send(player, "&eHinweis: Die Teleport-Datenbank ist nicht verbunden — deine Mobs bleiben sicher auf diesem Server.");
         return CrossServerMobStageResult.BLOCKED_OR_FAILED;
      }

      String sourceServer = this.serverId == null ? "" : this.serverId;
      MobTeleportUtil.PreparedCrossServerMobs prepared = MobTeleportUtil.prepareForCrossServerTransfer(player, captured, sourceServer);
      if (prepared.isEmpty()) {
         MobTeleportUtil.restorePreparedMobsOnFailure(player, prepared);
         this.send(player, "&cDeine Mobs konnten für den Serverwechsel nicht gespeichert werden und blieben sicher zurück.");
         return CrossServerMobStageResult.BLOCKED_OR_FAILED;
      }

      long expireMillis = Math.max(300L, Math.min(604800L, this.config.getLong("mob-teleport.transfer-expire-seconds", 86400L))) * 1000L;
      try (Connection connection = this.openDatabaseConnection()) {
         connection.setAutoCommit(false);
         try {
            try (PreparedStatement cleanup = connection.prepareStatement(
               "DELETE FROM greenattack_mob_transfers WHERE expires_at < (UNIX_TIMESTAMP() * 1000)"
            )) {
               cleanup.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement(
               "INSERT INTO greenattack_mob_transfers (player_uuid,target_server,source_server,mob_kind,entity_type,entity_width,entity_height,snapshot_nbt,created_at,expires_at) "
                  + "VALUES (?,?,?,?,?,?,?,?,UNIX_TIMESTAMP()*1000,(UNIX_TIMESTAMP()*1000) + ?)"
            )) {
               for (MobTeleportUtil.SerializedMob mob : prepared.serializedMobs()) {
                  insert.setString(1, player.getUniqueId().toString());
                  insert.setString(2, targetServer.trim());
                  insert.setString(3, sourceServer);
                  insert.setString(4, mob.kind());
                  insert.setString(5, mob.entityType());
                  insert.setDouble(6, mob.width());
                  insert.setDouble(7, mob.height());
                  insert.setString(8, mob.snapshotNbt());
                  insert.setLong(9, expireMillis);
                  insert.addBatch();
               }
               insert.executeBatch();
            }
            connection.commit();
         } catch (SQLException | RuntimeException exception) {
            try {
               connection.rollback();
            } catch (SQLException ignored) {
            }
            MobTeleportUtil.restorePreparedMobsOnFailure(player, prepared);
            this.plugin.getLogger().warning("Cross-Server-Mobs konnten nicht in die Datenbank geschrieben werden: " + exception.getMessage());
            this.send(player, "&cFehler beim Speichern deiner Mobs in der Datenbank — sie blieben sicher zurück.");
            return CrossServerMobStageResult.BLOCKED_OR_FAILED;
         }
      } catch (SQLException exception) {
         MobTeleportUtil.restorePreparedMobsOnFailure(player, prepared);
         this.plugin.getLogger().warning("Datenbankverbindung für Cross-Server-Mobs fehlgeschlagen: " + exception.getMessage());
         this.send(player, "&cDie Teleport-Datenbank ist gerade nicht erreichbar — deine Mobs blieben sicher zurück.");
         return CrossServerMobStageResult.BLOCKED_OR_FAILED;
      }

      // Erst NACH erfolgreichem DB-Commit auf dem Quell-Server entfernen (Anti-Dupe!)
      MobTeleportUtil.removePreparedMobsAfterCommit(prepared);
      this.plugin.getLogger().info("[Mob-Teleport] " + player.getName() + ": " + prepared.serializedMobs().size()
         + " Mob(s) von '" + sourceServer + "' für Zielserver '" + targetServer.trim() + "' gespeichert.");
      this.send(player, "&a+ &e" + prepared.serializedMobs().size() + " &aMob(s) werden über die Datenbank nach &e" + targetServer.trim() + " &amitgenommen...");
      return CrossServerMobStageResult.STAGED;
   }

   /**
    * Holt soeben gestagte Mobs sofort aus der DB zurück und spawnt sie wieder beim Spieler,
    * falls der Proxy-Serverwechsel unmittelbar fehlgeschlagen ist.
    */
   public void cancelStagedCrossServerMobs(Player player, String targetServer) {
      if (player == null || !player.isOnline() || !this.mysqlEnabled || targetServer == null || targetServer.isBlank()) {
         return;
      }
      UUID playerId = player.getUniqueId();
      String localSource = this.serverId == null ? "" : this.serverId;
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         List<MobTeleportUtil.SerializedMob> reclaimed = this.claimMobTransfersFromDb(playerId, targetServer.trim(), localSource);
         if (reclaimed.isEmpty()) {
            return;
         }
         Bukkit.getScheduler().runTask(this.plugin, () -> {
            Player online = Bukkit.getPlayer(playerId);
            if (online != null && online.isOnline()) {
               MobTeleportUtil.spawnCrossServerMobs(this.plugin, online, online.getLocation(), reclaimed, msg -> this.send(online, msg));
            }
         });
      });
   }

   /**
    * Ruft wartende Cross-Server-Mobs für diesen Server atomar (SELECT ... FOR UPDATE + DELETE + COMMIT)
    * aus der DB ab und spawnt sie am Zielort des Spielers.
    */
   public void deliverCrossServerMobsAsync(Player player, Location arrivalLocation) {
      if (player == null || !this.isEnabled() || !this.mysqlEnabled || this.serverId == null || this.serverId.isBlank()) {
         return;
      }
      UUID playerId = player.getUniqueId();
      if (!this.deliveringCrossServerMobs.add(playerId)) {
         return;
      }
      Location fixedArrival = arrivalLocation == null ? null : arrivalLocation.clone();
      String localTargetServer = this.serverId;
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try {
            List<MobTeleportUtil.SerializedMob> claimed = this.claimMobTransfersFromDb(playerId, localTargetServer, null);
            if (claimed.isEmpty()) {
               // Falls ein früherer Serverwechsel von DIESEM Server fehlgeschlagen/abgebrochen ist (> 10s her)
               // und der Spieler zurück auf dem Quell-Server ist, Mobs automatisch hier wiederherstellen!
               List<MobTeleportUtil.SerializedMob> abandoned = this.claimAbandonedSourceMobsFromDb(playerId, localTargetServer);
               if (abandoned.isEmpty()) {
                  return;
               }
               Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
                  Player online = Bukkit.getPlayer(playerId);
                  if (online == null || !online.isOnline()) {
                     this.requeueFailedMobsAsync(playerId, abandoned, localTargetServer);
                     return;
                  }
                  MobTeleportUtil.SpawnCrossServerResult res = MobTeleportUtil.spawnCrossServerMobs(
                     this.plugin, online, online.getLocation(), abandoned, msg -> this.send(online, msg)
                  );
                  if (res.spawnedCount() > 0) {
                     this.send(online, "&eDein vorheriger Serverwechsel wurde abgebrochen — &a" + res.spawnedCount() + " &eMob(s) wurden sicher auf &6" + localTargetServer + " &ewiederhergestellt!");
                  }
                  if (res.hasFailures()) {
                     this.requeueFailedMobsAsync(playerId, res.failedMobs(), localTargetServer);
                  }
               }, 2L);
               return;
            }
            Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
               Player online = Bukkit.getPlayer(playerId);
               if (online == null || !online.isOnline()) {
                  // Spieler während der 2 Ticks offline -> verlustfrei zurück in DB für Rückkehr/erneuten Join!
                  this.requeueFailedMobsAsync(playerId, claimed, localTargetServer);
                  return;
               }
               Location spawnCenter = (fixedArrival != null && fixedArrival.getWorld() != null && fixedArrival.getWorld().equals(online.getWorld()))
                  ? fixedArrival
                  : online.getLocation();
               MobTeleportUtil.SpawnCrossServerResult res = MobTeleportUtil.spawnCrossServerMobs(
                  this.plugin, online, spawnCenter, claimed, msg -> this.send(online, msg)
               );
               this.plugin.getLogger().info("[Mob-Teleport] " + online.getName() + ": " + res.spawnedCount() + "/" + claimed.size()
                  + " Mob(s) aus Datenbank auf '" + localTargetServer + "' gespawnt.");
               if (res.hasFailures()) {
                  this.requeueFailedMobsAsync(playerId, res.failedMobs(), localTargetServer);
               }
            }, 2L);
         } finally {
            this.deliveringCrossServerMobs.remove(playerId);
         }
      });
   }

   static String resolveReturnServer(String originalSourceServer, String failedTargetServer) {
      if (originalSourceServer != null && !originalSourceServer.isBlank()
         && !originalSourceServer.equalsIgnoreCase(failedTargetServer == null ? "" : failedTargetServer)) {
         return originalSourceServer.trim();
      }
      return failedTargetServer == null ? "" : failedTargetServer.trim();
   }

   private void requeueFailedMobsAsync(UUID playerId, List<MobTeleportUtil.SerializedMob> failedMobs, String failedTargetServer) {
      if (playerId == null || failedMobs == null || failedMobs.isEmpty() || !this.mysqlEnabled) {
         return;
      }
      long sevenDaysMs = 7L * 24L * 3600L * 1000L;
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try (Connection connection = this.openDatabaseConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement insert = connection.prepareStatement(
               "INSERT INTO greenattack_mob_transfers (player_uuid,target_server,source_server,mob_kind,entity_type,entity_width,entity_height,snapshot_nbt,created_at,expires_at) "
                  + "VALUES (?,?,?,?,?,?,?,?,UNIX_TIMESTAMP()*1000,(UNIX_TIMESTAMP()*1000) + ?)"
            )) {
               for (MobTeleportUtil.SerializedMob mob : failedMobs) {
                  String returnTarget = resolveReturnServer(mob.sourceServer(), failedTargetServer);
                  insert.setString(1, playerId.toString());
                  insert.setString(2, returnTarget);
                  insert.setString(3, failedTargetServer == null ? "" : failedTargetServer);
                  insert.setString(4, mob.kind());
                  insert.setString(5, mob.entityType());
                  insert.setDouble(6, mob.width());
                  insert.setDouble(7, mob.height());
                  insert.setString(8, mob.snapshotNbt());
                  insert.setLong(9, sevenDaysMs);
                  insert.addBatch();
               }
               insert.executeBatch();
               connection.commit();
               this.plugin.getLogger().warning("[Mob-Teleport] " + failedMobs.size() + " fehlgeschlagene(s) Mob(s) von " + playerId
                  + " wurden verlustfrei für Rückkehr zurück in greenattack_mob_transfers gespeichert.");
            } catch (SQLException | RuntimeException exception) {
               try {
                  connection.rollback();
               } catch (SQLException ignored) {
               }
               this.plugin.getLogger().severe("[Mob-Teleport] Rücksicherung fehlgeschlagener Mobs fehlgeschlagen: " + exception.getMessage());
            }
         } catch (SQLException exception) {
            this.plugin.getLogger().severe("[Mob-Teleport] DB-Verbindung für Rücksicherung fehlgeschlagen: " + exception.getMessage());
         }
      });
   }

   private List<MobTeleportUtil.SerializedMob> claimAbandonedSourceMobsFromDb(UUID playerId, String localSourceServer) {
      if (!this.mysqlEnabled || localSourceServer == null || localSourceServer.isBlank()) {
         return List.of();
      }
      List<MobTeleportUtil.SerializedMob> result = new ArrayList<>();
      List<Long> claimedIds = new ArrayList<>();
      try (Connection connection = this.openDatabaseConnection()) {
         connection.setAutoCommit(false);
         try {
            String sql = "SELECT id,source_server,mob_kind,entity_type,entity_width,entity_height,snapshot_nbt FROM greenattack_mob_transfers "
               + "WHERE player_uuid=? AND LOWER(source_server)=LOWER(?) AND LOWER(target_server)<>LOWER(?) "
               + "AND created_at <= (UNIX_TIMESTAMP()*1000 - 10000) AND expires_at >= (UNIX_TIMESTAMP()*1000) ORDER BY id ASC FOR UPDATE";
            try (PreparedStatement select = connection.prepareStatement(sql)) {
               select.setString(1, playerId.toString());
               select.setString(2, localSourceServer);
               select.setString(3, localSourceServer);
               try (ResultSet rs = select.executeQuery()) {
                  while (rs.next()) {
                     claimedIds.add(rs.getLong("id"));
                     result.add(new MobTeleportUtil.SerializedMob(
                        rs.getString("mob_kind"),
                        rs.getString("entity_type"),
                        rs.getDouble("entity_width"),
                        rs.getDouble("entity_height"),
                        rs.getString("snapshot_nbt"),
                        rs.getString("source_server")
                     ));
                  }
               }
            }
            if (!claimedIds.isEmpty()) {
               StringBuilder placeholders = new StringBuilder();
               for (int i = 0; i < claimedIds.size(); i++) {
                  if (i > 0) {
                     placeholders.append(',');
                  }
                  placeholders.append('?');
               }
               try (PreparedStatement del = connection.prepareStatement("DELETE FROM greenattack_mob_transfers WHERE id IN (" + placeholders + ")")) {
                  for (int i = 0; i < claimedIds.size(); i++) {
                     del.setLong(i + 1, claimedIds.get(i));
                  }
                  del.executeUpdate();
               }
            }
            connection.commit();
         } catch (SQLException | RuntimeException exception) {
            try {
               connection.rollback();
            } catch (SQLException ignored) {
            }
            return List.of();
         }
      } catch (SQLException exception) {
         return List.of();
      }
      return result;
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onCrossServerMobRestoreSpawn(CreatureSpawnEvent event) {
      if (MobTeleportUtil.isRestoringCrossServerMob() && event.isCancelled()) {
         event.setCancelled(false);
      }
   }

   private List<MobTeleportUtil.SerializedMob> claimMobTransfersFromDb(UUID playerId, String targetServer, String requiredSourceServer) {
      if (!this.mysqlEnabled || targetServer == null || targetServer.isBlank()) {
         return List.of();
      }
      List<MobTeleportUtil.SerializedMob> result = new ArrayList<>();
      List<Long> claimedIds = new ArrayList<>();
      try (Connection connection = this.openDatabaseConnection()) {
         connection.setAutoCommit(false);
         try {
            String sql = requiredSourceServer == null
               ? "SELECT id,source_server,mob_kind,entity_type,entity_width,entity_height,snapshot_nbt FROM greenattack_mob_transfers "
                  + "WHERE player_uuid=? AND LOWER(target_server)=LOWER(?) AND expires_at >= (UNIX_TIMESTAMP()*1000) ORDER BY id ASC FOR UPDATE"
               : "SELECT id,source_server,mob_kind,entity_type,entity_width,entity_height,snapshot_nbt FROM greenattack_mob_transfers "
                  + "WHERE player_uuid=? AND LOWER(target_server)=LOWER(?) AND LOWER(source_server)=LOWER(?) AND expires_at >= (UNIX_TIMESTAMP()*1000) ORDER BY id ASC FOR UPDATE";
            try (PreparedStatement select = connection.prepareStatement(sql)) {
               select.setString(1, playerId.toString());
               select.setString(2, targetServer);
               if (requiredSourceServer != null) {
                  select.setString(3, requiredSourceServer);
               }
               try (ResultSet rs = select.executeQuery()) {
                  while (rs.next()) {
                     claimedIds.add(rs.getLong("id"));
                     result.add(new MobTeleportUtil.SerializedMob(
                        rs.getString("mob_kind"),
                        rs.getString("entity_type"),
                        rs.getDouble("entity_width"),
                        rs.getDouble("entity_height"),
                        rs.getString("snapshot_nbt"),
                        rs.getString("source_server")
                     ));
                  }
               }
            }
            if (!claimedIds.isEmpty()) {
               StringBuilder placeholders = new StringBuilder();
               for (int i = 0; i < claimedIds.size(); i++) {
                  if (i > 0) {
                     placeholders.append(',');
                  }
                  placeholders.append('?');
               }
               try (PreparedStatement del = connection.prepareStatement("DELETE FROM greenattack_mob_transfers WHERE id IN (" + placeholders + ")")) {
                  for (int i = 0; i < claimedIds.size(); i++) {
                     del.setLong(i + 1, claimedIds.get(i));
                  }
                  del.executeUpdate();
               }
            }
            connection.commit();
         } catch (SQLException | RuntimeException exception) {
            try {
               connection.rollback();
            } catch (SQLException ignored) {
            }
            this.plugin.getLogger().warning("Cross-Server-Mobs konnten nicht aus der Datenbank geladen werden: " + exception.getMessage());
            return List.of();
         }
      } catch (SQLException exception) {
         this.plugin.getLogger().warning("Datenbankverbindung beim Laden von Cross-Server-Mobs fehlgeschlagen: " + exception.getMessage());
         return List.of();
      }
      return result;
   }

   private void ensureDatabaseAvailable() {
      if (this.databaseRequested && !this.mysqlEnabled) {
         throw new TeleportFeature.TeleportStorageException(new SQLException("Die konfigurierte Datenbank ist nicht verfügbar."));
      }
   }

   private void refreshPresence() {
      if (this.mysqlEnabled && !this.knownOnlineNames.isEmpty()) {
         try (
            Connection connection = this.openDatabaseConnection();
            PreparedStatement statement = connection.prepareStatement(
               "INSERT INTO greenattack_network_players (player_uuid,player_name,server_id,is_online,last_seen) VALUES (?,?,?,TRUE,UNIX_TIMESTAMP()*1000) "
                  + "ON DUPLICATE KEY UPDATE player_name=VALUES(player_name),server_id=VALUES(server_id),is_online=TRUE,last_seen=UNIX_TIMESTAMP()*1000"
            );
         ) {
            for (Entry<UUID, String> entry : this.knownOnlineNames.entrySet()) {
               statement.setString(1, entry.getKey().toString());
               statement.setString(2, entry.getValue());
               statement.setString(3, this.serverId);
               statement.addBatch();
            }

            statement.executeBatch();
         } catch (SQLException exception) {
            this.plugin.getLogger().warning("Netzwerk-Spielerstatus konnte nicht aktualisiert werden: " + exception.getMessage());
         }
      }
   }

   private void updatePresence(UUID playerId, String playerName, boolean online) {
      if (this.mysqlEnabled) {
         try (
            Connection connection = this.openDatabaseConnection();
            PreparedStatement statement = connection.prepareStatement(
               "INSERT INTO greenattack_network_players (player_uuid,player_name,server_id,is_online,last_seen) VALUES (?,?,?,?,UNIX_TIMESTAMP()*1000) ON DUPLICATE KEY UPDATE player_name=VALUES(player_name),server_id=VALUES(server_id),is_online=VALUES(is_online),last_seen=UNIX_TIMESTAMP()*1000"
            );
         ) {
            statement.setString(1, playerId.toString());
            statement.setString(2, playerName);
            statement.setString(3, this.serverId);
            statement.setBoolean(4, online);
            statement.executeUpdate();
         } catch (SQLException exception) {
            this.plugin.getLogger().warning("Netzwerk-Spielerstatus konnte nicht gespeichert werden: " + exception.getMessage());
         }
      }
   }

   private void markPresenceOffline(UUID playerId) {
      if (this.mysqlEnabled) {
         try (
            Connection connection = this.openDatabaseConnection();
            PreparedStatement statement = connection.prepareStatement(
               "UPDATE greenattack_network_players SET is_online=FALSE,last_seen=UNIX_TIMESTAMP()*1000 WHERE player_uuid=? AND server_id=?"
            );
         ) {
            statement.setString(1, playerId.toString());
            statement.setString(2, this.serverId);
            statement.executeUpdate();
         } catch (SQLException exception) {
            this.plugin.getLogger().warning("Spielerstatus konnte beim Verlassen nicht aktualisiert werden: " + exception.getMessage());
         }
      }
   }

   public void shutdownFeature() {
      if (this.presenceTask != null) {
         this.presenceTask.cancel();
         this.presenceTask = null;
      }
      if (this.crossServerPollTask != null) {
         this.crossServerPollTask.cancel();
         this.crossServerPollTask = null;
      }

      if (this.proxyPlayerListTask != null) {
         this.proxyPlayerListTask.cancel();
         this.proxyPlayerListTask = null;
      }

      if (this.mysqlEnabled && this.serverId != null && !this.serverId.isBlank()) {
         try (Connection connection = this.openDatabaseConnection();
              PreparedStatement clear = connection.prepareStatement("UPDATE greenattack_network_players SET is_online=FALSE WHERE server_id=?")) {
            clear.setString(1, this.serverId);
            clear.executeUpdate();
         } catch (SQLException ignored) {
         }
      }

      this.plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(this.plugin, "greenattack:home_connect");
      this.plugin.getServer().getMessenger().unregisterIncomingPluginChannel(this.plugin, "greenattack:home_connect", this);
      this.mysqlEnabled = false;
      this.cachedDbPlayersByName.clear();
      this.cachedDbPlayersById.clear();
   }

   private boolean addDefault(String path, Object value) {
      if (this.config.contains(path)) {
         return false;
      }

      this.config.set(path, value);
      return true;
   }

   private boolean replaceLegacyMessage(String path, String previous, String replacement) {
      if (!this.config.getString(path, "").equals(previous)) {
         return false;
      }

      this.config.set(path, replacement);
      return true;
   }

   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDieses Feature ist deaktiviert.");
         return true;
      }

      try {
         String name = command.getName().toLowerCase(Locale.ROOT);

         return switch (name) {
            case "tpa" -> this.handleTpa(sender, args);
            case "tpaaccept" -> this.accept(sender, args);
            case "tpacancel" -> this.deny(sender, args);
            case "tpaauto" -> this.toggleAutoAccept(sender, args);
            case "tpalookup" -> this.lookup(sender, args);
            case "tpahere" -> this.requestTeleport(sender, args, true);
            case "tphere" -> this.teleportHere(sender, args);
            case "tp", "gatp" -> this.teleport(sender, args);
            default -> false;
         };
      } catch (TeleportFeature.TeleportStorageException exception) {
         Throwable cause = exception.getCause();
         this.plugin.getLogger().warning("TPA/TP-Datenbankfehler: " + (cause == null ? exception.getMessage() : cause.getMessage()));
         this.sendPath(sender, "messages.database-error", "&cDie Teleport-Anfrage ist gerade nicht verfügbar. Bitte versuche es später erneut.");
         return true;
      }
   }

   private boolean handleTpa(CommandSender sender, String[] args) {
      if (args.length == 1 && args[0].equalsIgnoreCase("__notify")) {
         if (!this.hasPermission(sender, "permissions.request", "system.tpa")) {
            return true;
         }
         return this.notifyPendingRequest(sender);
      }
      return this.requestTeleport(sender, args, false);
   }

   private boolean requestTeleport(CommandSender sender, String[] args, boolean here) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return true;
      }

      String permissionPath = here ? "permissions.request-here" : "permissions.request";
      String permissionDefault = here ? "system.tpa.here" : "system.tpa";
      if (!this.hasPermission(sender, permissionPath, permissionDefault)) {
         return true;
      }

      boolean includeMobs = false;
      if (args.length == 2 && args[1].equalsIgnoreCase("mob")) {
         if (!this.hasPermission(sender, "permissions.request-mob", "system.tpa.mob")) {
            return true;
         }
         includeMobs = true;
      } else if (args.length != 1) {
         this.sendPath(
            sender, here ? "messages.usage-tpahere" : "messages.usage-tpa", here ? "&7Verwendung: &f/tpahere <Spieler> [mob]" : "&7Verwendung: &f/tpa <Spieler> [mob]"
         );
         return true;
      }

      this.ensureDatabaseAvailable();
      if (this.mysqlEnabled) {
         return this.createNetworkRequest(player, args[0], here, includeMobs);
      }

      Player target = Bukkit.getPlayerExact(args[0]);
      if (target != null && !player.canSee(target)) {
         target = null;
      }
      if (target == null) {
         if (this.hasFreshProxySnapshot()) {
            TeleportFeature.NetworkPlayer networkTarget = this.findNetworkPlayer(args[0]);
            if (networkTarget != null) {
               if (networkTarget.uuid().equals(player.getUniqueId())) {
                  this.sendPath(sender, "messages.cannot-target-self", "&cDu kannst dich nicht selbst auswählen.");
                  return true;
               }
               if (includeMobs) {
                  this.send(player, "&eHinweis: Mobs können nur innerhalb desselben Servers mitteleportiert werden.");
               }
               if (!this.sendProxyTpaRequest(player, networkTarget.name(), here, false)) {
                  this.sendPath(player, "messages.teleport-failed", "&cDie Anfrage konnte nicht an Velocity gesendet werden.");
               }
               return true;
            }
         }
         this.sendPath(player, "messages.player-not-found", "&cDieser Spieler ist nicht online.");
         return true;
      }

      if (target.equals(player)) {
         this.sendPath(sender, "messages.cannot-target-self", "&cDu kannst dich nicht selbst auswählen.");
         return true;
      }

      if (this.hasFreshProxySnapshot() && !includeMobs) {
         if (!this.sendProxyTpaRequest(player, target.getName(), here, this.autoAccept.contains(target.getUniqueId()))) {
            this.sendPath(player, "messages.teleport-failed", "&cDie Anfrage konnte nicht an Velocity gesendet werden.");
         }
         return true;
      }

      // Lokaler Modus (oder gleicher Server mit mob-Flag)
      if (this.autoAccept.contains(target.getUniqueId())) {
         Player teleported = here ? target : player;
         Player destination = here ? player : target;
         if (!this.performTeleport(teleported, destination, player.getName(), here ? "TPA-HERE (AUTO)" : "TPA (AUTO)", includeMobs)) {
            this.sendPath(player, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
         } else {
            this.sendPath(player, "messages.teleported", "&aTeleportiert.");
            this.send(
               target,
               here
                  ? "&aDu wurdest automatisch zu &e" + player.getName() + " &ateleportiert."
                  : "&e" + player.getName() + " &ahat sich zu dir teleportiert."
            );
         }
         return true;
      }

      long timeoutMillis = Math.max(0L, this.config.getLong("request.expires-seconds", 0L)) * 1000L;
      this.requestsByReceiver.put(target.getUniqueId(), new TeleportFeature.TeleportRequest(player.getUniqueId(), target.getUniqueId(), here, includeMobs, System.currentTimeMillis(), timeoutMillis));
      this.send(player, this.config.getString("messages.request-sent", "&aTeleport-Anfrage an &e%player% &agesendet.").replace("%player%", target.getName()) + (includeMobs ? " &8(&a+ Mobs&8)" : ""));
      this.showRequestToTarget(target, player.getName(), here, includeMobs);
      return true;
   }

   private boolean createNetworkRequest(Player requester, String targetInput, boolean here, boolean includeMobs) {
      TeleportFeature.NetworkPlayer target = this.findNetworkPlayer(targetInput);
      if (target == null) {
         this.sendPath(requester, "messages.player-not-found", "&cDieser Spieler ist nicht online.");
         return true;
      }

      if (target.uuid().equals(requester.getUniqueId())) {
         this.sendPath(requester, "messages.cannot-target-self", "&cDu kannst dich nicht selbst auswählen.");
         return true;
      }

      long now = System.currentTimeMillis();
      long timeout = Math.max(0L, this.config.getLong("request.expires-seconds", 0L)) * 1000L;
      boolean automaticallyAccepted = this.isAutoAccepted(target.uuid());
      if (automaticallyAccepted) {
         Player localTarget = Bukkit.getPlayer(target.uuid());
         if (localTarget != null) {
            Player teleported = here ? localTarget : requester;
            Player destination = here ? requester : localTarget;
            if (!this.performTeleport(teleported, destination, requester.getName(), here ? "TPA-HERE (AUTO)" : "TPA (AUTO)", includeMobs)) {
               this.sendPath(requester, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
            } else {
               this.sendPath(requester, "messages.teleported", "&aTeleportiert.");
               this.send(
                  localTarget,
                  here
                     ? "&aDu wurdest automatisch zu &e" + requester.getName() + " &ateleportiert."
                     : "&e" + requester.getName() + " &ahat sich zu dir teleportiert."
               );
            }

            return true;
         } else {
            UUID mover = here ? target.uuid() : requester.getUniqueId();
            UUID destination = here ? requester.getUniqueId() : target.uuid();
            String type = here ? "TPA-HERE (AUTO)" : "TPA (AUTO)";
            String destinationServer = here ? this.serverId : target.serverId();
            if (!this.createNetworkTransfer(requester, mover, destination, requester.getName(), type, destinationServer, includeMobs)) {
               this.sendPath(requester, "messages.teleport-failed", "&cDer Serverwechsel für den Teleport ist fehlgeschlagen.");
            } else {
               this.sendPath(requester, "messages.teleported", "&aTeleport wird ausgeführt.");
            }

            return true;
         }
      } else {
         try (
            Connection connection = this.openDatabaseConnection();
            PreparedStatement statement = connection.prepareStatement(
               "INSERT INTO greenattack_tpa_requests (receiver_uuid,requester_uuid,requester_name,receiver_name,requester_server,here,include_mobs,created_at,expires_at) "
                  + "VALUES (?,?,?,?,?,?,?,UNIX_TIMESTAMP()*1000, CASE WHEN ? = 0 THEN 0 ELSE (UNIX_TIMESTAMP()*1000 + ?) END) "
                  + "ON DUPLICATE KEY UPDATE requester_uuid=VALUES(requester_uuid),requester_name=VALUES(requester_name),receiver_name=VALUES(receiver_name),requester_server=VALUES(requester_server),here=VALUES(here),include_mobs=VALUES(include_mobs),created_at=VALUES(created_at),expires_at=VALUES(expires_at)"
            );
         ) {
            statement.setString(1, target.uuid().toString());
            statement.setString(2, requester.getUniqueId().toString());
            statement.setString(3, requester.getName());
            statement.setString(4, target.name());
            statement.setString(5, this.serverId);
            statement.setBoolean(6, here);
            statement.setBoolean(7, includeMobs);
            statement.setLong(8, timeout);
            statement.setLong(9, timeout);
            statement.executeUpdate();
         } catch (SQLException exception) {
            throw new TeleportFeature.TeleportStorageException(exception);
         }

         this.send(requester, this.config.getString("messages.request-sent", "&aTeleport-Anfrage an &e%player% &agesendet.").replace("%player%", target.name()) + (includeMobs ? " &8(&a+ Mobs&8)" : ""));
         Player localTarget = Bukkit.getPlayer(target.uuid());
         if (localTarget != null) {
            this.notifiedRequestCreatedAt.put(localTarget.getUniqueId(), now);
            this.showRequestToTarget(localTarget, requester.getName(), here, includeMobs);
         }

         return true;
      }
   }

   private void showRequestToTarget(Player receiver, String requesterName, boolean here) {
      this.showRequestToTarget(receiver, requesterName, here, false);
   }

   private void showRequestToTarget(Player receiver, String requesterName, boolean here, boolean includeMobs) {
      String received = this.config
         .getString(
            here ? "messages.request-here-received" : "messages.request-received",
            here ? "&e%player% &amöchte dich zu sich teleportieren." : "&e%player% &amöchte sich zu dir teleportieren."
         );
      this.send(receiver, received.replace("%player%", requesterName) + (includeMobs ? " &8(&a+ Mobs&8)" : ""));
      this.sendActions(receiver);
   }

   private boolean notifyPendingRequest(CommandSender sender) {
      if (sender instanceof Player receiver && this.mysqlEnabled) {
         TeleportFeature.NetworkTeleportRequest request = this.readNetworkRequest(receiver.getUniqueId());
         if (request == null) {
            return true;
         } else if (request.expired()) {
            this.deleteNetworkRequest(receiver.getUniqueId());
            this.sendPath(receiver, "messages.request-expired", "&cDiese Teleport-Anfrage ist abgelaufen.");
            return true;
         } else {
            this.showRequestToTarget(receiver, request.requesterName(), request.here(), request.includeMobs());
            return true;
         }
      } else {
         return true;
      }
   }

   private boolean acceptNetworkRequest(Player receiver) {
      TeleportFeature.NetworkTeleportRequest request = this.readNetworkRequest(receiver.getUniqueId());
      if (request == null) {
         this.sendPath(receiver, "messages.no-request", "&cDu hast keine offene Teleport-Anfrage.");
         return true;
      }

      if (request.expired()) {
         this.deleteNetworkRequest(receiver.getUniqueId());
         this.sendPath(receiver, "messages.request-expired", "&cDiese Teleport-Anfrage ist abgelaufen.");
         return true;
      }

      TeleportFeature.NetworkPlayer requester = this.findNetworkPlayer(request.requesterUuid().toString());
      if (requester == null) {
         this.deleteNetworkRequest(receiver.getUniqueId());
         this.sendPath(receiver, "messages.player-not-found", "&cDieser Spieler ist nicht online.");
         return true;
      }

      Player localRequester = Bukkit.getPlayer(request.requesterUuid());
      if (localRequester == null) {
         UUID moverId = request.here() ? receiver.getUniqueId() : requester.uuid();
         UUID destinationId = request.here() ? requester.uuid() : receiver.getUniqueId();
         String destinationServer = request.here() ? requester.serverId() : this.serverId;
         String teleportType = request.here() ? "TPA-HERE" : "TPA";
         if (!this.createNetworkTransfer(receiver, moverId, destinationId, receiver.getName(), teleportType, destinationServer, request.includeMobs())) {
            this.sendPath(receiver, "messages.teleport-failed", "&cDer Serverwechsel für den Teleport ist fehlgeschlagen.");
            return true;
         } else {
            this.deleteNetworkRequest(receiver.getUniqueId());
            this.send(
               receiver,
               this.config.getString("messages.request-accepted", "&aTeleport-Anfrage von &e%player% &aangenommen.").replace("%player%", requester.name())
            );
            return true;
         }
      } else {
         this.deleteNetworkRequest(receiver.getUniqueId());
         Player teleported = request.here() ? receiver : localRequester;
         Player destination = request.here() ? localRequester : receiver;
         if (!this.performTeleport(teleported, destination, receiver.getName(), request.here() ? "TPA-HERE" : "TPA", request.includeMobs())) {
            this.sendPath(receiver, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
            return true;
         } else {
            this.send(
               receiver,
               this.config
                  .getString("messages.request-accepted", "&aTeleport-Anfrage von &e%player% &aangenommen.")
                  .replace("%player%", localRequester.getName())
            );
            this.send(
               localRequester,
               this.config
                  .getString("messages.request-accepted-by", "&e%player% &ahat deine Teleport-Anfrage angenommen.")
                  .replace("%player%", receiver.getName())
            );
            return true;
         }
      }
   }

   private boolean denyNetworkRequest(Player receiver) {
      TeleportFeature.NetworkTeleportRequest request = this.readNetworkRequest(receiver.getUniqueId());
      if (request == null) {
         this.sendPath(receiver, "messages.no-request", "&cDu hast keine offene Teleport-Anfrage.");
         return true;
      } else {
         this.deleteNetworkRequest(receiver.getUniqueId());
         this.send(
            receiver,
            this.config.getString("messages.request-denied", "&cTeleport-Anfrage von &e%player% &cabgelehnt.").replace("%player%", request.requesterName())
         );
         Player localRequester = Bukkit.getPlayer(request.requesterUuid());
         if (localRequester != null && localRequester.isOnline()) {
            this.send(
               localRequester,
               this.config.getString("messages.request-denied-by", "&e%player% &chat deine Teleport-Anfrage abgelehnt.").replace("%player%", receiver.getName())
            );
         }
         return true;
      }
   }

   private TeleportFeature.NetworkPlayer findNetworkPlayer(String input) {
      UUID uuid = null;

      try {
         uuid = UUID.fromString(input);
      } catch (IllegalArgumentException var15) {
      }

      if (this.hasFreshProxySnapshot()) {
         return uuid == null ? this.proxyPlayersByName.get(input.toLowerCase(Locale.ROOT)) : this.proxyPlayersById.get(uuid);
      }

      Player localPlayer = uuid == null ? Bukkit.getPlayerExact(input) : Bukkit.getPlayer(uuid);
      if (localPlayer != null) {
         return new TeleportFeature.NetworkPlayer(localPlayer.getUniqueId(), localPlayer.getName(), this.serverId == null ? "" : this.serverId);
      }

      if (!this.mysqlEnabled) {
         return null;
      }

      String sql = uuid == null
         ? "SELECT player_uuid,player_name,server_id FROM greenattack_network_players WHERE is_online=TRUE AND last_seen>=(UNIX_TIMESTAMP()*1000 - 120000) AND LOWER(player_name)=LOWER(?) LIMIT 1"
         : "SELECT player_uuid,player_name,server_id FROM greenattack_network_players WHERE is_online=TRUE AND last_seen>=(UNIX_TIMESTAMP()*1000 - 120000) AND player_uuid=? LIMIT 1";

      try (
         Connection connection = this.openDatabaseConnection();
         PreparedStatement statement = connection.prepareStatement(sql);
      ) {
         statement.setString(1, uuid == null ? input : uuid.toString());

         try (ResultSet result = statement.executeQuery()) {
            return result.next() ? new TeleportFeature.NetworkPlayer(UUID.fromString(result.getString(1)), result.getString(2), result.getString(3)) : null;
         }
      } catch (SQLException exception) {
         throw new TeleportFeature.TeleportStorageException(exception);
      }
   }

   private TeleportFeature.NetworkTeleportRequest readNetworkRequest(UUID receiverId) {
      try (
         Connection connection = this.openDatabaseConnection();
         PreparedStatement statement = connection.prepareStatement(
            "SELECT requester_uuid,requester_name,requester_server,here,include_mobs,created_at,expires_at FROM greenattack_tpa_requests WHERE receiver_uuid=?"
         );
      ) {
         statement.setString(1, receiverId.toString());

         try (ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
               return null;
            }

            long expiresAt = result.getLong("expires_at");
            return new TeleportFeature.NetworkTeleportRequest(
               UUID.fromString(result.getString("requester_uuid")),
               result.getString("requester_name"),
               result.getString("requester_server"),
               result.getBoolean("here"),
               result.getBoolean("include_mobs"),
               result.getLong("created_at"),
               expiresAt
            );
         }
      } catch (SQLException exception) {
         throw new TeleportFeature.TeleportStorageException(exception);
      }
   }

   private void deleteNetworkRequest(UUID receiverId) {
      try (
         Connection connection = this.openDatabaseConnection();
         PreparedStatement statement = connection.prepareStatement("DELETE FROM greenattack_tpa_requests WHERE receiver_uuid=?");
      ) {
         statement.setString(1, receiverId.toString());
         statement.executeUpdate();
      } catch (SQLException exception) {
         throw new TeleportFeature.TeleportStorageException(exception);
      }
   }

   private boolean isAutoAccepted(UUID playerId) {
      if (!this.mysqlEnabled) {
         return this.autoAccept.contains(playerId);
      }

      try (
         Connection connection = this.openDatabaseConnection();
         PreparedStatement statement = connection.prepareStatement("SELECT enabled FROM greenattack_tpa_auto WHERE player_uuid=?");
      ) {
         statement.setString(1, playerId.toString());

         try (ResultSet result = statement.executeQuery()) {
            return result.next() && result.getBoolean(1);
         }
      } catch (SQLException exception) {
         throw new TeleportFeature.TeleportStorageException(exception);
      }
   }

   private void setAutoAccepted(UUID playerId, boolean enabled) {
      if (!this.mysqlEnabled) {
         if (enabled) {
            this.autoAccept.add(playerId);
         } else {
            this.autoAccept.remove(playerId);
         }
      } else {
         try (
            Connection connection = this.openDatabaseConnection();
            PreparedStatement statement = connection.prepareStatement(
               "INSERT INTO greenattack_tpa_auto (player_uuid,enabled) VALUES (?,?) ON DUPLICATE KEY UPDATE enabled=VALUES(enabled)"
            );
         ) {
            statement.setString(1, playerId.toString());
            statement.setBoolean(2, enabled);
            statement.executeUpdate();
         } catch (SQLException exception) {
            throw new TeleportFeature.TeleportStorageException(exception);
         }
      }
   }

   private boolean createNetworkTransfer(Player actor, UUID moverId, UUID destinationId, String actorName, String type, String destinationServer) {
      return this.createNetworkTransfer(actor, moverId, destinationId, actorName, type, destinationServer, false);
   }

   private boolean createNetworkTransfer(Player actor, UUID moverId, UUID destinationId, String actorName, String type, String destinationServer, boolean includeMobs) {
      if (destinationServer == null || destinationServer.isBlank()) {
         return false;
      }
      UUID token = UUID.randomUUID();

      try (Connection connection = this.openDatabaseConnection()) {
         try (PreparedStatement delPrev = connection.prepareStatement("DELETE FROM greenattack_tp_transfers WHERE mover_uuid=?")) {
            delPrev.setString(1, moverId.toString());
            delPrev.executeUpdate();
         }
         try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO greenattack_tp_transfers (token,mover_uuid,destination_uuid,destination_server,actor_name,teleport_type,include_mobs,expires_at) VALUES (?,?,?,?,?,?,?,UNIX_TIMESTAMP()*1000 + 60000)"
         )) {
            statement.setString(1, token.toString());
            statement.setString(2, moverId.toString());
            statement.setString(3, destinationId.toString());
            statement.setString(4, destinationServer);
            statement.setString(5, actorName);
            statement.setString(6, type);
            statement.setBoolean(7, includeMobs);
            statement.executeUpdate();
         }
      } catch (SQLException exception) {
         throw new TeleportFeature.TeleportStorageException(exception);
      }

      Player localMover = Bukkit.getPlayer(moverId);
      if (localMover != null) {
         if (destinationServer.equalsIgnoreCase(this.serverId)) {
            this.deleteNetworkTransfer(token);
            Player localDest = Bukkit.getPlayer(destinationId);
            return localDest != null && this.performTeleport(localMover, localDest, actorName, type, includeMobs);
         }
         boolean mobsStaged = includeMobs && this.stageCrossServerMobs(localMover, destinationServer) == CrossServerMobStageResult.STAGED;
         this.dispatchedTransferTokens.put(token.toString(), System.currentTimeMillis());
         this.send(localMover, "&aVerbinde zu &e" + destinationServer + " &afür den Teleport...");
         if (this.sendBungeeConnect(localMover, destinationServer)) {
            return true;
         }
         this.deleteNetworkTransfer(token);
         if (mobsStaged) {
            this.cancelStagedCrossServerMobs(localMover, destinationServer);
         }
         return false;
      }

      // Der Zielspieler befindet sich auf einem anderen Backend-Server: dessen Poll-Task übernimmt den Connect/Teleport.
      return true;
   }

   private boolean sendBungeeConnect(Player player, String targetServer) {
      if (player == null || !player.isOnline() || targetServer == null || targetServer.isBlank()) {
         return false;
      }
      try {
         ByteArrayOutputStream bytes = new ByteArrayOutputStream();
         try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeUTF("Connect");
            output.writeUTF(targetServer);
         }
         player.sendPluginMessage(this.plugin, "BungeeCord", bytes.toByteArray());
         return true;
      } catch (IOException | RuntimeException exception) {
         this.plugin.getLogger().warning("BungeeCord-Connect zu '" + targetServer + "' fehlgeschlagen: " + exception.getMessage());
         return false;
      }
   }

   private void pollCrossServerEvents() {
      if (!this.isEnabled() || !this.mysqlEnabled) {
         return;
      }
      long now = System.currentTimeMillis();
      this.dispatchedTransferTokens.entrySet().removeIf(entry -> now - entry.getValue() > 120_000L);
      try (Connection connection = this.openDatabaseConnection()) {
         // 1. Online-Netzwerkspieler asynchron cachen (für non-blocking Tab-Complete und /msg)
         Map<String, TeleportFeature.NetworkPlayer> refreshedByName = new HashMap<>();
         Map<UUID, TeleportFeature.NetworkPlayer> refreshedById = new HashMap<>();
         try (PreparedStatement onlineStmt = connection.prepareStatement(
            "SELECT player_uuid,player_name,server_id FROM greenattack_network_players WHERE is_online=TRUE AND last_seen>=(UNIX_TIMESTAMP()*1000 - 120000)"
         ); ResultSet rs = onlineStmt.executeQuery()) {
            while (rs.next()) {
               try {
                  UUID uid = UUID.fromString(rs.getString(1));
                  String pname = rs.getString(2);
                  String sid = rs.getString(3);
                  TeleportFeature.NetworkPlayer np = new TeleportFeature.NetworkPlayer(uid, pname, sid);
                  refreshedByName.put(pname.toLowerCase(Locale.ROOT), np);
                  refreshedById.put(uid, np);
               } catch (IllegalArgumentException ignored) {
               }
            }
         }
         this.cachedDbPlayersByName.keySet().retainAll(refreshedByName.keySet());
         this.cachedDbPlayersByName.putAll(refreshedByName);
         this.cachedDbPlayersById.keySet().retainAll(refreshedById.keySet());
         this.cachedDbPlayersById.putAll(refreshedById);

         // 2. Abgelaufene Zeilen aufräumen
         try (Statement cleanup = connection.createStatement()) {
            cleanup.executeUpdate("DELETE FROM greenattack_tp_transfers WHERE expires_at < (UNIX_TIMESTAMP()*1000)");
            cleanup.executeUpdate("DELETE FROM greenattack_tpa_requests WHERE expires_at > 0 AND expires_at < (UNIX_TIMESTAMP()*1000)");
            cleanup.executeUpdate("DELETE FROM greenattack_mob_transfers WHERE expires_at < (UNIX_TIMESTAMP()*1000)");
         } catch (SQLException ignored) {
         }

         if (this.knownOnlineNames.isEmpty()) {
            return;
         }

         // 3. Ausstehende Transfers (sowohl Serverwechsel als auch Remote-ausgelöste lokale Teleports!)
         try (PreparedStatement transferStmt = connection.prepareStatement(
            "SELECT token,mover_uuid,destination_uuid,destination_server,actor_name,teleport_type,include_mobs FROM greenattack_tp_transfers WHERE expires_at >= (UNIX_TIMESTAMP()*1000) AND destination_server <> ''"
         ); ResultSet rs = transferStmt.executeQuery()) {
            while (rs.next()) {
               String token = rs.getString("token");
               UUID moverUuid = UUID.fromString(rs.getString("mover_uuid"));
               if (!this.knownOnlineNames.containsKey(moverUuid)) {
                  continue;
               }
               UUID destUuid = UUID.fromString(rs.getString("destination_uuid"));
               String destServer = rs.getString("destination_server");
               String actorName = rs.getString("actor_name");
               String tpType = rs.getString("teleport_type");
               boolean includeMobs = rs.getBoolean("include_mobs");

               if (this.serverId != null && destServer.equalsIgnoreCase(this.serverId)) {
                  // Beide Spieler sind bereits auf diesem Server (z.B. /tp Alice Bob von anderem Backend ausgelöst)
                  if (this.dispatchedTransferTokens.putIfAbsent(token, now) == null) {
                     try (PreparedStatement del = connection.prepareStatement("DELETE FROM greenattack_tp_transfers WHERE token=?")) {
                        del.setString(1, token);
                        del.executeUpdate();
                     }
                     Bukkit.getScheduler().runTask(this.plugin, () -> {
                        Player mover = Bukkit.getPlayer(moverUuid);
                        Player destination = Bukkit.getPlayer(destUuid);
                        if (mover != null && mover.isOnline() && destination != null && destination.isOnline()) {
                           if (this.performTeleport(mover, destination, actorName, tpType, includeMobs)) {
                              this.sendPath(mover, "messages.teleported", "&aTeleportiert.");
                           }
                        }
                     });
                  }
               } else if (this.dispatchedTransferTokens.putIfAbsent(token, now) == null) {
                  Bukkit.getScheduler().runTask(this.plugin, () -> {
                     Player mover = Bukkit.getPlayer(moverUuid);
                     if (mover != null && mover.isOnline()) {
                        boolean mobsStaged = includeMobs && this.stageCrossServerMobs(mover, destServer) == CrossServerMobStageResult.STAGED;
                        this.send(mover, "&aVerbinde zu &e" + destServer + " &afür den Teleport...");
                        if (!this.sendBungeeConnect(mover, destServer) && mobsStaged) {
                           this.cancelStagedCrossServerMobs(mover, destServer);
                        }
                     }
                  });
               }
            }
         }

         // 4. Offene TPA-Benachrichtigungen für lokal verbundene Empfänger
         try (PreparedStatement reqStmt = connection.prepareStatement(
            "SELECT receiver_uuid,requester_name,here,include_mobs,created_at,expires_at FROM greenattack_tpa_requests WHERE expires_at=0 OR expires_at >= (UNIX_TIMESTAMP()*1000)"
         ); ResultSet rs = reqStmt.executeQuery()) {
            while (rs.next()) {
               UUID receiverUuid = UUID.fromString(rs.getString("receiver_uuid"));
               if (!this.knownOnlineNames.containsKey(receiverUuid)) {
                  continue;
               }
               long createdAt = rs.getLong("created_at");
               Long lastNotified = this.notifiedRequestCreatedAt.get(receiverUuid);
               if (lastNotified != null && lastNotified.longValue() == createdAt) {
                  continue;
               }
               this.notifiedRequestCreatedAt.put(receiverUuid, createdAt);
               String requesterName = rs.getString("requester_name");
               boolean here = rs.getBoolean("here");
               boolean includeMobs = rs.getBoolean("include_mobs");
               Bukkit.getScheduler().runTask(this.plugin, () -> {
                  Player receiver = Bukkit.getPlayer(receiverUuid);
                  if (receiver != null && receiver.isOnline()) {
                     this.showRequestToTarget(receiver, requesterName, here, includeMobs);
                  }
               });
            }
         }
      } catch (SQLException exception) {
         this.plugin.getLogger().fine("Cross-Server-Teleport-Abfrage fehlgeschlagen: " + exception.getMessage());
      }
   }

   private void checkPendingTransferOnJoin(UUID playerId) {
      if (!this.isEnabled() || !this.mysqlEnabled) {
         return;
      }
      String foundToken = null;
      UUID destinationId = null;
      String actorName = null;
      String type = null;
      try (Connection connection = this.openDatabaseConnection()) {
         try (PreparedStatement stmt = connection.prepareStatement(
            "SELECT token,destination_uuid,actor_name,teleport_type FROM greenattack_tp_transfers WHERE mover_uuid=? AND expires_at >= (UNIX_TIMESTAMP()*1000) AND (destination_server='' OR LOWER(destination_server)=LOWER(?)) ORDER BY expires_at DESC LIMIT 1"
         )) {
            stmt.setString(1, playerId.toString());
            stmt.setString(2, this.serverId == null ? "" : this.serverId);
            try (ResultSet rs = stmt.executeQuery()) {
               if (rs.next()) {
                  foundToken = rs.getString("token");
                  destinationId = UUID.fromString(rs.getString("destination_uuid"));
                  actorName = rs.getString("actor_name");
                  type = rs.getString("teleport_type");
               }
            }
         }
         if (foundToken != null) {
            try (PreparedStatement del = connection.prepareStatement("DELETE FROM greenattack_tp_transfers WHERE token=?")) {
               del.setString(1, foundToken);
               del.executeUpdate();
            }
            this.dispatchedTransferTokens.remove(foundToken);
         }
      } catch (SQLException exception) {
         this.plugin.getLogger().warning("Ausstehender Cross-Server-Teleport konnte beim Join nicht geladen werden: " + exception.getMessage());
         return;
      }

      if (foundToken != null && destinationId != null) {
         final UUID finalDestId = destinationId;
         final String finalActor = actorName;
         final String finalType = type;
         Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
            Player mover = Bukkit.getPlayer(playerId);
            if (mover == null || !mover.isOnline()) {
               return;
            }
            Player destination = Bukkit.getPlayer(finalDestId);
            if (destination == null || !destination.isOnline()) {
               this.sendPath(mover, "messages.player-not-found", "&cDer Zielspieler ist nicht mehr auf diesem Server.");
               return;
            }
            if (!this.performTeleport(mover, destination, finalActor, finalType)) {
               this.sendPath(mover, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
            } else {
               this.sendPath(mover, "messages.teleported", "&aTeleportiert.");
               this.deliverCrossServerMobsAsync(mover, destination.getLocation());
            }
         }, 10L);
      }
   }

   private boolean requestNetworkConnect(Player actor, UUID moverId, String targetServer, String command) {
      if (targetServer != null && targetServer.matches("[A-Za-z0-9_-]{1,64}")) {
         try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();

            try (DataOutputStream output = new DataOutputStream(bytes)) {
               output.writeUTF("connect");
               output.writeUTF(actor.getUniqueId().toString());
               output.writeUTF(moverId.toString());
               output.writeUTF(targetServer);
               output.writeUTF(command);
            }

            actor.sendPluginMessage(this.plugin, "greenattack:home_connect", bytes.toByteArray());
            return true;
         } catch (IOException exception) {
            this.plugin.getLogger().warning("Velocity-Transfernachricht konnte nicht erstellt werden: " + exception.getMessage());
            return false;
         }
      } else {
         return false;
      }
   }

   private boolean finishNetworkTransfer(CommandSender sender, String tokenText) {
      if (sender instanceof Player mover) {
         UUID token;
         try {
            token = UUID.fromString(tokenText);
         } catch (IllegalArgumentException exception) {
            return true;
         }

         UUID destinationId;
         String actorName;
         String type;
         try (
            Connection connection = this.openDatabaseConnection();
            PreparedStatement statement = connection.prepareStatement(
               "SELECT destination_uuid,actor_name,teleport_type,expires_at FROM greenattack_tp_transfers WHERE token=? AND mover_uuid=?"
            );
         ) {
            statement.setString(1, token.toString());
            statement.setString(2, mover.getUniqueId().toString());

            try (ResultSet result = statement.executeQuery()) {
               if (!result.next()) {
                  return true;
               }

               if (result.getLong("expires_at") < System.currentTimeMillis()) {
                  this.deleteNetworkTransfer(token);
                  this.sendPath(mover, "messages.teleport-failed", "&cDer Teleport ist abgelaufen.");
                  return true;
               }

               destinationId = UUID.fromString(result.getString("destination_uuid"));
               actorName = result.getString("actor_name");
               type = result.getString("teleport_type");
            }
         } catch (SQLException exception) {
            throw new TeleportFeature.TeleportStorageException(exception);
         }

         Player destination = Bukkit.getPlayer(destinationId);
         if (destination == null) {
            this.deleteNetworkTransfer(token);
            this.sendPath(mover, "messages.player-not-found", "&cDer Zielspieler ist nicht mehr auf diesem Server.");
            return true;
         } else {
            this.deleteNetworkTransfer(token);
            if (!this.performTeleport(mover, destination, actorName, type)) {
               this.sendPath(mover, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
               return true;
            } else {
               this.sendPath(mover, "messages.teleported", "&aTeleportiert.");
               this.deliverCrossServerMobsAsync(mover, destination.getLocation());
               return true;
            }
         }
      } else {
         return true;
      }
   }

   private void deleteNetworkTransfer(UUID token) {
      try (
         Connection connection = this.openDatabaseConnection();
         PreparedStatement statement = connection.prepareStatement("DELETE FROM greenattack_tp_transfers WHERE token=?");
      ) {
         statement.setString(1, token.toString());
         statement.executeUpdate();
      } catch (SQLException exception) {
         throw new TeleportFeature.TeleportStorageException(exception);
      }
   }

   private boolean networkTeleportHere(Player executor, String targetName) {
      TeleportFeature.NetworkPlayer target = this.findNetworkPlayer(targetName);
      if (target == null) {
         this.sendPath(executor, "messages.player-not-found", "&cDieser Spieler ist nicht online.");
         return true;
      }

      Player localTarget = Bukkit.getPlayer(target.uuid());
      if (localTarget != null) {
         if (!this.performTeleport(localTarget, executor, executor.getName(), "TP-HERE")) {
            this.sendPath(executor, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
         } else {
            this.send(localTarget, this.config.getString("messages.teleported", "&aTeleportiert."));
            this.send(
               executor,
               this.config.getString("messages.teleport-here-success", "&e%player% &awurde zu dir teleportiert.").replace("%player%", localTarget.getName())
            );
         }

         return true;
      } else {
         if (!this.createNetworkTransfer(executor, target.uuid(), executor.getUniqueId(), executor.getName(), "TP-HERE", this.serverId)) {
            this.sendPath(executor, "messages.teleport-failed", "&cDer Serverwechsel für den Teleport ist fehlgeschlagen.");
         } else {
            this.send(
               executor, this.config.getString("messages.teleport-here-success", "&e%player% &awurde zu dir teleportiert.").replace("%player%", target.name())
            );
         }

         return true;
      }
   }

   private boolean networkTeleport(CommandSender sender, String[] args, boolean includeMobs) {
      if (args.length == 1) {
         if (sender instanceof Player executor) {
            TeleportFeature.NetworkPlayer target = this.findNetworkPlayer(args[0]);
            if (target == null) {
               this.sendPath(sender, "messages.player-not-found", "&cDieser Spieler ist nicht online.");
               return true;
            }

            Player localTarget = Bukkit.getPlayer(target.uuid());
            if (localTarget != null) {
               if (!this.performTeleport(executor, localTarget, executor.getName(), "TP", includeMobs)) {
                  this.sendPath(sender, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
               } else {
                  this.sendPath(executor, "messages.teleported", "&aTeleportiert.");
               }

               return true;
            } else {
               if (!this.createNetworkTransfer(executor, executor.getUniqueId(), target.uuid(), executor.getName(), "TP", target.serverId(), includeMobs)) {
                  this.sendPath(executor, "messages.teleport-failed", "&cDer Serverwechsel für den Teleport ist fehlgeschlagen.");
               }

               return true;
            }
         } else {
            this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
            return true;
         }
      } else {
         TeleportFeature.NetworkPlayer first = this.findNetworkPlayer(args[0]);
         TeleportFeature.NetworkPlayer second = this.findNetworkPlayer(args[1]);
         if (first != null && second != null) {
            Player localFirst = Bukkit.getPlayer(first.uuid());
            Player localSecond = Bukkit.getPlayer(second.uuid());
            if (localFirst != null && localSecond != null) {
               if (!this.performTeleport(localFirst, localSecond, sender.getName(), "TP", includeMobs)) {
                  this.sendPath(sender, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
               } else {
                  this.send(
                     sender,
                     this.config
                        .getString("messages.teleport-success", "&e%player% &awurde zu &e%target% &ateleportiert.")
                        .replace("%player%", localFirst.getName())
                        .replace("%target%", localSecond.getName())
                  );
                  this.send(localFirst, this.config.getString("messages.teleported", "&aTeleportiert."));
               }

               return true;
            } else {
               Player actor = sender instanceof Player p ? p : null;
               String destinationServer = second.serverId();
               if (!this.createNetworkTransfer(actor, first.uuid(), second.uuid(), sender.getName(), "TP", destinationServer, includeMobs)) {
                  this.sendPath(sender, "messages.teleport-failed", "&cDer Serverwechsel für den Teleport ist fehlgeschlagen.");
               } else {
                  this.send(
                     sender,
                     this.config
                        .getString("messages.teleport-success", "&e%player% &awurde zu &e%target% &ateleportiert.")
                        .replace("%player%", first.name())
                        .replace("%target%", second.name())
                  );
               }

               return true;
            }
         } else {
            this.sendPath(sender, "messages.player-not-found", "&cDieser Spieler ist nicht online.");
            return true;
         }
      }
   }

   private void sendActions(Player receiver) {
      LegacyComponentSerializer legacy = LegacyComponentSerializer.legacySection();
      Component prefixComponent = legacy.deserialize(this.prefix());
      Component acceptButton = legacy.deserialize(color(this.config.getString("buttons.accept", "&a[Annehmen]")))
         .clickEvent(ClickEvent.runCommand("/tpaaccept"));
      Component separator = legacy.deserialize(color(this.config.getString("button-separator", " &7| ")));
      Component denyButton = legacy.deserialize(color(this.config.getString("buttons.deny", "&c[Ablehnen]")))
         .clickEvent(ClickEvent.runCommand("/tpacancel"));
      receiver.sendMessage(prefixComponent.append(acceptButton).append(separator).append(denyButton));
   }

   private boolean accept(CommandSender sender, String[] args) {
      Player receiver = this.requirePlayer(sender);
      if (receiver == null) {
         return true;
      } else if (!this.hasPermission(sender, "permissions.request", "system.tpa")) {
         return true;
      } else if (args.length != 0) {
         this.sendPath(sender, "messages.usage-accept", "&7Verwendung: &f/tpaaccept");
         return true;
      } else if (this.proxyPendingReceivers.remove(receiver.getUniqueId())) {
         this.sendProxyTpaControl(receiver, "tpa-accept");
         return true;
      } else {
         this.ensureDatabaseAvailable();
         if (this.mysqlEnabled) {
            return this.acceptNetworkRequest(receiver);
         } else {
            TeleportFeature.TeleportRequest request = this.requestsByReceiver.remove(receiver.getUniqueId());
            if (request == null) {
               if (this.hasFreshProxySnapshot()) {
                  this.sendProxyTpaControl(receiver, "tpa-accept");
               } else {
                  this.sendPath(receiver, "messages.no-request", "&cDu hast keine offene Teleport-Anfrage.");
               }
               return true;
            } else if (request.isExpired()) {
               this.sendPath(sender, "messages.request-expired", "&cDiese Teleport-Anfrage ist abgelaufen.");
               return true;
            } else {
               Player requester = Bukkit.getPlayer(request.requester());
               if (requester == null) {
                  this.sendPath(sender, "messages.player-not-found", "&cDieser Spieler ist nicht online.");
                  return true;
               } else {
                  Player teleported = request.here() ? receiver : requester;
                  Player destination = request.here() ? requester : receiver;
                  if (!this.performTeleport(teleported, destination, receiver.getName(), request.here() ? "TPA-HERE" : "TPA", request.includeMobs())) {
                     this.sendPath(receiver, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
                     return true;
                  } else {
                     this.send(
                        receiver,
                        this.config
                           .getString("messages.request-accepted", "&aTeleport-Anfrage von &e%player% &aangenommen.")
                           .replace("%player%", requester.getName())
                     );
                     this.send(
                        requester,
                        this.config
                           .getString("messages.request-accepted-by", "&e%player% &ahat deine Teleport-Anfrage angenommen.")
                           .replace("%player%", receiver.getName())
                     );
                     return true;
                  }
               }
            }
         }
      }
   }

   private boolean deny(CommandSender sender, String[] args) {
      Player receiver = this.requirePlayer(sender);
      if (receiver == null) {
         return true;
      }

      if (!this.hasPermission(sender, "permissions.request", "system.tpa")) {
         return true;
      }

      if (args.length != 0) {
         this.sendPath(sender, "messages.usage-cancel", "&7Verwendung: &f/tpacancel");
         return true;
      }

      if (this.proxyPendingReceivers.remove(receiver.getUniqueId())) {
         this.sendProxyTpaControl(receiver, "tpa-deny");
         return true;
      }

      this.ensureDatabaseAvailable();
      if (this.mysqlEnabled) {
         return this.denyNetworkRequest(receiver);
      }

      TeleportFeature.TeleportRequest request = this.requestsByReceiver.remove(receiver.getUniqueId());
      if (request == null) {
         if (this.hasFreshProxySnapshot()) {
            this.sendProxyTpaControl(receiver, "tpa-deny");
         } else {
            this.sendPath(receiver, "messages.no-request", "&cDu hast keine offene Teleport-Anfrage.");
         }
         return true;
      }

      Player requester = Bukkit.getPlayer(request.requester());
      this.send(
         receiver,
         this.config
            .getString("messages.request-denied", "&cTeleport-Anfrage von &e%player% &cabgelehnt.")
            .replace("%player%", requester == null ? "?" : requester.getName())
      );
      if (requester != null) {
         this.send(
            requester,
            this.config.getString("messages.request-denied-by", "&e%player% &chat deine Teleport-Anfrage abgelehnt.").replace("%player%", receiver.getName())
         );
      }

      return true;
   }

   private boolean toggleAutoAccept(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return true;
      }

      if (!this.hasPermission(sender, "permissions.auto", "system.tpa.auto")) {
         return true;
      }

      if (args.length != 0) {
         this.sendPath(sender, "messages.usage-auto", "&7Verwendung: &f/tpaauto");
         return true;
      }

      this.ensureDatabaseAvailable();
      if (this.mysqlEnabled) {
         boolean enabled = !this.isAutoAccepted(player.getUniqueId());
         this.setAutoAccepted(player.getUniqueId(), enabled);
         this.sendProxyTpaAuto(player, enabled);
         this.sendPath(
            sender,
            enabled ? "messages.auto-enabled" : "messages.auto-disabled",
            enabled ? "&aAutomatisches Annehmen von TPA-Anfragen ist aktiviert." : "&cAutomatisches Annehmen von TPA-Anfragen ist deaktiviert."
         );
         return true;
      }

      boolean enabled;
      if (this.autoAccept.remove(player.getUniqueId())) {
         enabled = false;
         this.sendPath(sender, "messages.auto-disabled", "&cAutomatisches Annehmen von TPA-Anfragen ist deaktiviert.");
      } else {
         this.autoAccept.add(player.getUniqueId());
         enabled = true;
         this.sendPath(sender, "messages.auto-enabled", "&aAutomatisches Annehmen von TPA-Anfragen ist aktiviert.");
      }

      this.sendProxyTpaAuto(player, enabled);
      return true;
   }

   private boolean lookup(CommandSender sender, String[] args) {
      if (!this.hasPermission(sender, "permissions.admin", "system.tpa.admin")) {
         return true;
      }

      if (args.length != 0) {
         this.sendPath(sender, "messages.lookup-usage", "&7Verwendung: &f/tpalookup");
         return true;
      }

      this.ensureDatabaseAvailable();
      if (this.mysqlEnabled) {
         return this.showNetworkLookup(sender);
      }

      List<Map<?, ?>> history = this.config.getMapList("storage.teleport-history");
      if (history.isEmpty()) {
         this.sendPath(sender, "messages.lookup-empty", "&7Es wurden noch keine Teleports gespeichert.");
         return true;
      }

      this.sendPath(sender, "messages.lookup-header", "&6Letzte Teleports:");
      int maxEntries = Math.max(1, this.config.getInt("lookup.display-entries", 10));
      int shown = 0;

      for (Map<?, ?> entry : history) {
         if (shown >= maxEntries) {
            break;
         }

         long time = readLong(entry.get("time"), 0L);
         String timeText = time > 0L ? LOOKUP_TIME_FORMAT.format(Instant.ofEpochMilli(time)) : "?";
         this.send(
            sender,
            replace(
               this.config.getString("messages.lookup-entry", "&7[%time%] &e%player% &7wurde von &e%by% &7zu &e%target% &7teleportiert &8(%type%)"),
               "%time%",
               timeText,
               "%player%",
               readString(entry.get("player")),
               "%by%",
               readString(entry.get("by")),
               "%target%",
               readString(entry.get("target")),
               "%type%",
               readString(entry.get("type"))
            )
         );
         shown++;
      }

      return true;
   }

   private boolean performTeleport(Player teleported, Player destination, String by, String type) {
      return this.performTeleport(teleported, destination, by, type, false);
   }

   private boolean performTeleport(Player teleported, Player destination, String by, String type, boolean includeMobs) {
      boolean ok = includeMobs
         ? MobTeleportUtil.teleportPlayerWithMobs(this.plugin, teleported, destination.getLocation(), msg -> this.send(teleported, msg))
         : teleported.teleport(destination);
      if (!ok) {
         return false;
      }

      this.recordTeleport(teleported.getName(), by, destination.getName(), includeMobs ? (type + "+MOB") : type);
      return true;
   }

   private void recordTeleport(String teleported, String by, String target, String type) {
      if (this.mysqlEnabled) {
         long now = System.currentTimeMillis();
         Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
            if (!this.mysqlEnabled) {
               return;
            }
            try (
               Connection connection = this.openDatabaseConnection();
               PreparedStatement statement = connection.prepareStatement(
                  "INSERT INTO greenattack_teleport_history (event_time,player_name,by_name,target_name,teleport_type) VALUES (?,?,?,?,?)"
               );
            ) {
               statement.setLong(1, now);
               statement.setString(2, teleported);
               statement.setString(3, by);
               statement.setString(4, target);
               statement.setString(5, type);
               statement.executeUpdate();
            } catch (SQLException exception) {
               this.plugin.getLogger().warning("Teleport-Verlauf konnte nicht in MySQL gespeichert werden: " + exception.getMessage());
            }
         });
      } else {
         List<Map<?, ?>> previous = this.config.getMapList("storage.teleport-history");
         List<Map<String, Object>> history = new ArrayList<>();
         Map<String, Object> latest = new LinkedHashMap<>();
         latest.put("time", System.currentTimeMillis());
         latest.put("player", teleported);
         latest.put("by", by);
         latest.put("target", target);
         latest.put("type", type);
         history.add(latest);
         int maxHistory = Math.max(1, this.config.getInt("lookup.history-size", 100));

         for (Map<?, ?> entry : previous) {
            if (history.size() >= maxHistory) {
               break;
            }

            Map<String, Object> copy = new LinkedHashMap<>();

            for (Entry<?, ?> field : entry.entrySet()) {
               if (field.getKey() instanceof String key) {
                  copy.put(key, field.getValue());
               }
            }

            history.add(copy);
         }

         this.config.set("storage.teleport-history", history);
         this.save();
      }
   }

   private boolean showNetworkLookup(CommandSender sender) {
      int limit = Math.max(1, Math.min(100, this.config.getInt("lookup.display-entries", 10)));
      List<Map<String, Object>> entries = new ArrayList<>();

      try (
         Connection connection = this.openDatabaseConnection();
         PreparedStatement statement = connection.prepareStatement(
            "SELECT event_time,player_name,by_name,target_name,teleport_type FROM greenattack_teleport_history ORDER BY event_time DESC LIMIT ?"
         );
      ) {
         statement.setInt(1, limit);

         try (ResultSet result = statement.executeQuery()) {
            while (result.next()) {
               Map<String, Object> entry = new LinkedHashMap<>();
               entry.put("time", result.getLong("event_time"));
               entry.put("player", result.getString("player_name"));
               entry.put("by", result.getString("by_name"));
               entry.put("target", result.getString("target_name"));
               entry.put("type", result.getString("teleport_type"));
               entries.add(entry);
            }
         }
      } catch (SQLException exception) {
         throw new TeleportFeature.TeleportStorageException(exception);
      }

      if (entries.isEmpty()) {
         this.sendPath(sender, "messages.lookup-empty", "&7Es wurden noch keine Teleports gespeichert.");
         return true;
      }

      this.sendPath(sender, "messages.lookup-header", "&6Letzte Teleports:");

      for (Map<String, Object> entry : entries) {
         this.send(
            sender,
            replace(
               this.config.getString("messages.lookup-entry", "&7[%time%] &e%player% &7wurde von &e%by% &7zu &e%target% &7teleportiert &8(%type%)"),
               "%time%",
               LOOKUP_TIME_FORMAT.format(Instant.ofEpochMilli(readLong(entry.get("time"), 0L))),
               "%player%",
               readString(entry.get("player")),
               "%by%",
               readString(entry.get("by")),
               "%target%",
               readString(entry.get("target")),
               "%type%",
               readString(entry.get("type"))
            )
         );
      }

      return true;
   }

   private static long readLong(Object value, long fallback) {
      if (value instanceof Number number) {
         return number.longValue();
      } else if (value instanceof String text) {
         try {
            return Long.parseLong(text);
         } catch (NumberFormatException ignored) {
            return fallback;
         }
      } else {
         return fallback;
      }
   }

   private static String readString(Object value) {
      return value == null ? "?" : String.valueOf(value);
   }

   private static String replace(String text, String... replacements) {
      String result = text == null ? "" : text;

      for (int index = 0; index + 1 < replacements.length; index += 2) {
         result = result.replace(replacements[index], replacements[index + 1]);
      }

      return result;
   }

   private boolean teleportHere(CommandSender sender, String[] args) {
      if (!this.hasPermission(sender, "permissions.teleport-here", "system.tp.here")) {
         return true;
      }

      if (args.length != 1) {
         this.sendPath(sender, "messages.usage-tphere", "&7Verwendung: &f/tphere <Spieler>");
         return true;
      }

      this.ensureDatabaseAvailable();
      if (this.mysqlEnabled) {
         if (sender instanceof Player executor) {
            return this.networkTeleportHere(executor, args[0]);
         } else {
            this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
            return true;
         }
      } else {
         Player target = Bukkit.getPlayerExact(args[0]);
         if (target == null) {
            TeleportFeature.NetworkPlayer proxyTarget = this.findNetworkPlayer(args[0]);
            if (proxyTarget != null && sender instanceof Player executor) {
               if (this.sendProxyTeleport(executor, proxyTarget.uuid(), executor.getUniqueId(), "TP-HERE")) {
                  this.send(
                     executor,
                     this.config.getString("messages.teleport-here-success", "&e%player% &awurde zu dir teleportiert.").replace("%player%", proxyTarget.name())
                  );
               } else {
                  this.sendPath(sender, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
               }

               return true;
            } else {
               this.sendPath(sender, "messages.player-not-found", "&cDieser Spieler ist nicht online.");
               return true;
            }
         } else if (sender instanceof Player executor) {
            if (!this.performTeleport(target, executor, executor.getName(), "TP-HERE")) {
               this.sendPath(sender, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
               return true;
            } else {
               this.send(target, this.config.getString("messages.teleported", "&aTeleportiert."));
               this.send(
                  executor,
                  this.config.getString("messages.teleport-here-success", "&e%player% &awurde zu dir teleportiert.").replace("%player%", target.getName())
               );
               return true;
            }
         } else {
            this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
            return true;
         }
      }
   }

   private boolean teleport(CommandSender sender, String[] args) {
      if (this.mysqlEnabled && args.length == 2 && args[0].equalsIgnoreCase("__finish")) {
         return this.finishNetworkTransfer(sender, args[1]);
      }

      if (!this.hasPermission(sender, "permissions.teleport", "system.tp")) {
         return true;
      }

      boolean includeMobs = false;
      String[] effectiveArgs = args;
      if (args.length >= 2 && args[args.length - 1].equalsIgnoreCase("mob")) {
         if (!this.hasPermission(sender, "permissions.teleport-mob", "system.tp.mob")) {
            return true;
         }
         includeMobs = true;
         effectiveArgs = java.util.Arrays.copyOf(args, args.length - 1);
      }

      if (effectiveArgs.length >= 1 && effectiveArgs.length <= 2) {
         this.ensureDatabaseAvailable();
         if (this.mysqlEnabled) {
            return this.networkTeleport(sender, effectiveArgs, includeMobs);
         }

         Player first = Bukkit.getPlayerExact(effectiveArgs[0]);
         Player second = effectiveArgs.length == 2 ? Bukkit.getPlayerExact(effectiveArgs[1]) : null;
         if (effectiveArgs.length == 1) {
            if (first == null) {
               TeleportFeature.NetworkPlayer proxyTarget = this.findNetworkPlayer(effectiveArgs[0]);
               if (proxyTarget == null) {
                  this.sendPath(sender, "messages.player-not-found", "&cDieser Spieler ist nicht online.");
                  return true;
               }

               if (sender instanceof Player executor) {
                  if (includeMobs) {
                     this.send(executor, "&eHinweis: Mobs können nur innerhalb desselben Servers mitteleportiert werden.");
                  }
                  if (!this.sendProxyTeleport(executor, executor.getUniqueId(), proxyTarget.uuid(), "TP")) {
                     this.sendPath(sender, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
                  }

                  return true;
               }

               this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
               return true;
            }

            if (!(sender instanceof Player executor)) {
               this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
               return true;
            }

            if (!this.performTeleport(executor, first, executor.getName(), "TP", includeMobs)) {
               this.sendPath(sender, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
               return true;
            }

            this.send(executor, this.config.getString("messages.teleported", "&aTeleportiert."));
         } else {
            if (first == null || second == null) {
               TeleportFeature.NetworkPlayer proxyFirst = this.findNetworkPlayer(effectiveArgs[0]);
               TeleportFeature.NetworkPlayer proxySecond = this.findNetworkPlayer(effectiveArgs[1]);
               if (proxyFirst != null && proxySecond != null) {
                  if (sender instanceof Player executor) {
                     if (includeMobs) {
                        this.send(executor, "&eHinweis: Mobs können nur innerhalb desselben Servers mitteleportiert werden.");
                     }
                     if (!this.sendProxyTeleport(executor, proxyFirst.uuid(), proxySecond.uuid(), "TP")) {
                        this.sendPath(sender, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
                     }

                     return true;
                  }

                  this.sendPath(sender, "messages.player-only", "&cServerübergreifende Teleports müssen von einem Spieler ausgelöst werden.");
                  return true;
               }

               this.sendPath(sender, "messages.player-not-found", "&cDieser Spieler ist nicht online.");
               return true;
            }

            if (!this.performTeleport(first, second, sender.getName(), "TP", includeMobs)) {
               this.sendPath(sender, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
               return true;
            }

            this.send(
               sender,
               this.config
                  .getString("messages.teleport-success", "&e%player% &awurde zu &e%target% &ateleportiert.")
                  .replace("%player%", first.getName())
                  .replace("%target%", second.getName())
            );
            this.send(first, this.config.getString("messages.teleported", "&aTeleportiert."));
         }

         return true;
      } else {
         this.sendPath(sender, "messages.usage-tp", "&7Verwendung: &f/tp <Spieler> [Zielspieler] [mob]");
         return true;
      }
   }

   private boolean hasPermission(CommandSender sender, String configPath, String fallback) {
      String configuredPermission = this.config.getString(configPath, fallback);
      if (this.hasFeaturePermission(sender, configuredPermission)) {
         return true;
      }

      this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
      return false;
   }

   private Player requirePlayer(CommandSender sender) {
      if (sender instanceof Player player) {
         return player;
      } else {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         return null;
      }
   }

   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }

      if (sender instanceof Player player && !this.hasFreshProxySnapshot()) {
         this.requestProxyPlayerList(player);
      }

      String commandName = command.getName().toLowerCase(Locale.ROOT);
      String partial = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
      if (commandName.equals("tpa")) {
         if (args.length <= 1 && this.hasConfiguredPermission(sender, "permissions.request", "system.tpa")) {
            return this.onlineNetworkNamesForCompletion(sender, partial, true);
         }
         if (args.length == 2 && this.hasConfiguredPermission(sender, "permissions.request-mob", "system.tpa.mob")) {
            return this.matching(List.of("mob"), partial);
         }
         return List.of();
      }
      if (commandName.equals("tpahere") && args.length == 2 && this.hasConfiguredPermission(sender, "permissions.request-mob", "system.tpa.mob")) {
         return this.matching(List.of("mob"), partial);
      }
      if ((commandName.equals("tp") || commandName.equals("gatp")) && args.length == 3
         && !args[1].equalsIgnoreCase("mob")
         && this.hasConfiguredPermission(sender, "permissions.teleport-mob", "system.tp.mob")) {
         return this.matching(List.of("mob"), partial);
      }

      int playerArgument = switch (commandName) {
         case "tpahere" -> 1;
         case "tphere" -> 1;
         case "tp", "gatp" -> args.length <= 2 ? args.length : -1;
         default -> -1;
      };
      if (args.length == playerArgument && playerArgument >= 1) {
         String permission = switch (commandName) {
            case "tpahere" -> this.config.getString("permissions.request-here", "system.tpa.here");
            case "tphere" -> this.config.getString("permissions.teleport-here", "system.tp.here");
            default -> this.config.getString("permissions.teleport", "system.tp");
         };
         if (!this.hasFeaturePermission(sender, permission)) {
            return List.of();
         }
         List<String> list = new ArrayList<>(this.onlineNetworkNamesForCompletion(sender, partial, false));
         if ((commandName.equals("tp") || commandName.equals("gatp")) && args.length == 2
            && this.hasConfiguredPermission(sender, "permissions.teleport-mob", "system.tp.mob")
            && "mob".startsWith(partial)) {
            list.add("mob");
         }
         return list;
      } else {
         return List.of();
      }
   }

   private boolean hasConfiguredPermission(CommandSender sender, String configPath, String fallback) {
      return this.hasFeaturePermission(sender, this.config.getString(configPath, fallback));
   }

   private List<String> onlineNames(CommandSender sender, boolean excludeSender) {
      Map<String, String> namesByLowercase = new LinkedHashMap<>();
      long snapshotAge = this.proxySnapshotAt == 0L ? Long.MAX_VALUE : System.currentTimeMillis() - this.proxySnapshotAt;
      if (snapshotAge <= 60000L) {
         this.proxyPlayersByName.values().forEach(networkPlayer -> namesByLowercase.put(networkPlayer.name().toLowerCase(Locale.ROOT), networkPlayer.name()));
      } else if (this.mysqlEnabled) {
         this.cachedDbPlayersByName.values().forEach(networkPlayer -> namesByLowercase.put(networkPlayer.name().toLowerCase(Locale.ROOT), networkPlayer.name()));
      }

      Player viewer = sender instanceof Player p ? p : null;
      for (Player online : Bukkit.getOnlinePlayers()) {
         if (viewer != null && !viewer.canSee(online)) {
            namesByLowercase.remove(online.getName().toLowerCase(Locale.ROOT));
         } else {
            namesByLowercase.put(online.getName().toLowerCase(Locale.ROOT), online.getName());
         }
      }
      if (excludeSender && viewer != null) {
         namesByLowercase.remove(viewer.getName().toLowerCase(Locale.ROOT));
      }

      return namesByLowercase.values().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
   }

   public List<String> onlineNetworkNamesForCompletion(CommandSender sender, String partial) {
      return this.onlineNetworkNamesForCompletion(sender, partial, false);
   }

   public boolean sendProxyMessageRequest(Player sender, String targetName, String message, String sentLine,
                                          String receivedLine, String notFoundLine, String selfLine) {
      if (targetName == null || !targetName.matches("[A-Za-z0-9_]{1,16}") || message == null || message.length() > 256) {
         return false;
      }
      return this.sendProxyPacket(sender, output -> {
         output.writeUTF("msg-request");
         output.writeUTF(targetName);
         output.writeUTF(message);
         output.writeUTF(sentLine);
         output.writeUTF(receivedLine);
         output.writeUTF(notFoundLine);
         output.writeUTF(selfLine);
      });
   }

   public List<String> onlineNetworkNamesForCompletion(CommandSender sender, String partial, boolean excludeSender) {
      if (sender instanceof Player player && !this.hasFreshProxySnapshot()) {
         this.requestProxyPlayerList(player);
      }

      String prefix = partial == null ? "" : partial.toLowerCase(Locale.ROOT);
      return this.matching(this.onlineNames(sender, excludeSender), prefix);
   }

   private List<String> matching(List<String> candidates, String partial) {
      return candidates.stream().filter(candidate -> candidate.toLowerCase(Locale.ROOT).startsWith(partial)).toList();
   }

   @EventHandler
   public void onJoin(PlayerJoinEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player player = event.getPlayer();
      UUID playerId = player.getUniqueId();
      String playerName = player.getName();
      this.knownOnlineNames.put(playerId, playerName);
      if (this.mysqlEnabled) {
         Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
            this.updatePresence(playerId, playerName, true);
            try {
               boolean auto = this.isAutoAccepted(playerId);
               Bukkit.getScheduler().runTask(this.plugin, () -> {
                  if (player.isOnline()) {
                     this.sendProxyTpaAuto(player, auto);
                  }
               });
            } catch (TeleportFeature.TeleportStorageException ignored) {
            }
         });
         Bukkit.getScheduler().runTaskLaterAsynchronously(this.plugin, () -> this.checkPendingTransferOnJoin(playerId), 5L);
         Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
            Player online = Bukkit.getPlayer(playerId);
            if (online != null && online.isOnline()) {
               this.deliverCrossServerMobsAsync(online, null);
            }
         }, 35L);
      }

      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (player.isOnline() && this.isEnabled()) {
            this.requestProxyPlayerList(player);
         }
      }, 1L);
   }

   @EventHandler
   public void onQuit(PlayerQuitEvent event) {
      UUID quitId = event.getPlayer().getUniqueId();
      this.knownOnlineNames.remove(quitId);
      this.notifiedRequestCreatedAt.remove(quitId);
      if (this.mysqlEnabled) {
         Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> this.markPresenceOffline(quitId));
      }
      this.autoAccept.remove(quitId);
      if (!this.mysqlEnabled) {
         this.requestsByReceiver.remove(quitId);
         this.requestsByReceiver.entrySet().removeIf(entry -> entry.getValue().requester().equals(quitId));
      }
   }

   public void onPluginMessageReceived(String channel, Player carrier, byte[] message) {
      if (!this.isEnabled() || !"greenattack:home_connect".equals(channel)) {
         return;
      }
      {
         try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(message))) {
            String action = input.readUTF();
            switch (action) {
               case "players":
                  int count = input.readInt();
                  if (count < 0 || count > 10000 || input.available() == 0 && count > 0) {
                     return;
                  } else {
                     Map<String, TeleportFeature.NetworkPlayer> names = new ConcurrentHashMap<>();
                     Map<UUID, TeleportFeature.NetworkPlayer> ids = new ConcurrentHashMap<>();

                     for (int i = 0; i < count; i++) {
                        UUID uuid = new UUID(input.readLong(), input.readLong());
                        String name = input.readUTF();
                        String onlineServer = input.readUTF();
                        if (!name.matches("[A-Za-z0-9_]{1,16}") || !onlineServer.matches("[A-Za-z0-9_.-]{1,64}")) {
                           return;
                        }

                        TeleportFeature.NetworkPlayer player = new TeleportFeature.NetworkPlayer(uuid, name, onlineServer);
                        names.put(name.toLowerCase(Locale.ROOT), player);
                        ids.put(uuid, player);
                     }

                     if (input.available() == 0) {
                        this.proxyPlayersByName.clear();
                        this.proxyPlayersByName.putAll(names);
                        this.proxyPlayersById.clear();
                        this.proxyPlayersById.putAll(ids);
                        this.proxySnapshotAt = System.currentTimeMillis();
                        return;
                     }

                     return;
                  }
               case "tpa-notify":
                  String requesterName = input.readUTF();
                  boolean here = input.readBoolean();
                  if (input.available() == 0 && requesterName.matches("[A-Za-z0-9_]{1,16}")) {
                     this.proxyPendingReceivers.add(carrier.getUniqueId());
                     this.showRequestToTarget(carrier, requesterName, here);
                     return;
                  }

                  return;
               case "tpa-status":
                  String status = input.readUTF();
                  String value = input.readUTF();
                  if (input.available() == 0) {
                     this.handleProxyTpaStatus(carrier, status, value);
                  }

                  return;
               case "msg-log":
                  UUID messageSenderId = UUID.fromString(input.readUTF());
                  String messageSenderName = input.readUTF();
                  UUID messageTargetId = UUID.fromString(input.readUTF());
                  String messageTargetName = input.readUTF();
                  String messageText = input.readUTF();
                  if (input.available() == 0
                     && carrier.getUniqueId().equals(messageSenderId)
                     && messageSenderName.matches("[A-Za-z0-9_]{1,16}")
                     && messageTargetName.matches("[A-Za-z0-9_]{1,16}")
                     && messageText.length() <= 256
                     && !messageSenderId.equals(messageTargetId)
                     && this.plugin.getMsgFeature() != null) {
                     this.plugin.getMsgFeature().handleProxyMessageLog(
                        carrier, messageSenderId, messageSenderName, messageTargetId, messageTargetName, messageText
                     );
                  }
                  return;
               case "teleport-status":
                  String teleportStatus = input.readUTF();
                  if (input.available() == 0 && teleportStatus.equals("teleport-started")) {
                     this.send(carrier, "&aDer Teleport wird ausgeführt.");
                  }

                  return;
               case "teleport-execute":
                  UUID moverId = UUID.fromString(input.readUTF());
                  UUID destinationId = UUID.fromString(input.readUTF());
                  String actorName = input.readUTF();
                  String type = input.readUTF();
                  if (input.available() == 0
                     && carrier.getUniqueId().equals(moverId)
                     && actorName.matches("[A-Za-z0-9_]{1,16}")
                     && List.of("TP", "TP-HERE", "TPA", "TPA-HERE").contains(type)) {
                     Bukkit.getScheduler().runTask(this.plugin, () -> {
                        Player destination = Bukkit.getPlayer(destinationId);
                        if (destination == null) {
                           this.sendPath(carrier, "messages.player-not-found", "&cDer Zielspieler ist nicht mehr auf diesem Server.");
                        } else if (!this.performTeleport(carrier, destination, actorName, type)) {
                           this.sendPath(carrier, "messages.teleport-failed", "&cDer Teleport ist fehlgeschlagen.");
                        } else {
                           this.sendPath(carrier, "messages.teleported", "&aTeleportiert.");
                        }
                     });
                     return;
                  }

                  return;
            }
         } catch (IOException | IllegalArgumentException exception) {
            this.plugin.getLogger().fine("Ungültige Proxy-Spielerliste wurde ignoriert: " + exception.getMessage());
         }
      }
   }

   private void handleProxyTpaStatus(Player player, String status, String value) {
      switch (status) {
         case "request-sent":
            this.send(player, this.config.getString("messages.request-sent", "&aTeleport-Anfrage an &e%player% &agesendet.").replace("%player%", value));
            break;
         case "request-accepted":
            this.send(player, this.config.getString("messages.request-accepted", "&aTeleport-Anfrage von &e%player% &aangenommen.").replace("%player%", value));
            break;
         case "request-accepted-by":
            this.send(
               player, this.config.getString("messages.request-accepted-by", "&e%player% &ahat deine Teleport-Anfrage angenommen.").replace("%player%", value)
            );
            break;
         case "request-denied":
            this.proxyPendingReceivers.remove(player.getUniqueId());
            this.send(player, this.config.getString("messages.request-denied", "&cTeleport-Anfrage von &e%player% &cabgelehnt.").replace("%player%", value));
            break;
         case "request-denied-by":
            this.send(
               player, this.config.getString("messages.request-denied-by", "&e%player% &chat deine Teleport-Anfrage abgelehnt.").replace("%player%", value)
            );
            break;
         case "no-request":
            this.proxyPendingReceivers.remove(player.getUniqueId());
            this.sendPath(player, "messages.no-request", "&cDu hast keine offene Teleport-Anfrage.");
            break;
         case "request-expired":
            this.proxyPendingReceivers.remove(player.getUniqueId());
            this.sendPath(player, "messages.request-expired", "&cDiese Teleport-Anfrage ist abgelaufen.");
            break;
         case "player-not-found":
            this.sendPath(player, "messages.player-not-found", "&cDieser Spieler ist nicht online.");
            break;
         case "cannot-target-self":
            this.sendPath(player, "messages.cannot-target-self", "&cDu kannst dich nicht selbst auswählen.");
            break;
         case "auto-enabled":
            this.sendPath(player, "messages.auto-enabled", "&aAutomatisches Annehmen von TPA-Anfragen ist aktiviert.");
            break;
         case "auto-disabled":
            this.sendPath(player, "messages.auto-disabled", "&cAutomatisches Annehmen von TPA-Anfragen ist deaktiviert.");
      }
   }

   private boolean hasFreshProxySnapshot() {
      return this.proxySnapshotAt > 0L && System.currentTimeMillis() - this.proxySnapshotAt <= 15000L;
   }

   private void requestProxyPlayerList() {
      if (!this.isEnabled()) {
         return;
      }
      Player carrier = (Player)Bukkit.getOnlinePlayers().stream().findFirst().orElse(null);
      if (carrier != null) {
         this.requestProxyPlayerList(carrier);
      }
   }

   private void requestProxyPlayerList(Player carrier) {
      if (!this.isEnabled() || carrier == null || !carrier.isOnline()) {
         return;
      }
      try {
         ByteArrayOutputStream bytes = new ByteArrayOutputStream();

         try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeUTF("players");
         }

         carrier.sendPluginMessage(this.plugin, "greenattack:home_connect", bytes.toByteArray());
      } catch (IOException | RuntimeException exception) {
         this.plugin.getLogger().fine("Proxy-Spielerliste konnte nicht angefragt werden: " + exception.getMessage());
      }
   }

   private boolean sendProxyTpaRequest(Player requester, String targetName, boolean here, boolean autoAcceptEnabled) {
      long timeoutMillis = Math.max(0L, this.config.getLong("request.expires-seconds", 0L)) * 1000L;
      return this.sendProxyPacket(requester, output -> {
         output.writeUTF("tpa-request");
         output.writeUTF(targetName);
         output.writeBoolean(here);
         output.writeLong(timeoutMillis);
         output.writeBoolean(autoAcceptEnabled);
      });
   }

   private boolean sendProxyTpaControl(Player player, String action) {
      return this.sendProxyPacket(player, output -> output.writeUTF(action));
   }

   private boolean sendProxyTpaAuto(Player player, boolean enabled) {
      return this.sendProxyPacket(player, output -> {
         output.writeUTF("tpa-auto");
         output.writeBoolean(enabled);
      });
   }

   private boolean sendProxyTeleport(Player actor, UUID moverId, UUID destinationId, String type) {
      return this.sendProxyPacket(actor, output -> {
         output.writeUTF("teleport");
         output.writeUTF(actor.getUniqueId().toString());
         output.writeUTF(moverId.toString());
         output.writeUTF(destinationId.toString());
         output.writeUTF(type);
      });
   }

   private boolean sendProxyPacket(Player carrier, TeleportFeature.ProxyPacketWriter writer) {
      try {
         ByteArrayOutputStream bytes = new ByteArrayOutputStream();

         try (DataOutputStream output = new DataOutputStream(bytes)) {
            writer.write(output);
         }

         carrier.sendPluginMessage(this.plugin, "greenattack:home_connect", bytes.toByteArray());
         return true;
      } catch (IOException | RuntimeException exception) {
         this.plugin.getLogger().warning("Velocity-Nachricht konnte nicht erstellt werden: " + exception.getMessage());
         return false;
      }
   }

   private record NetworkPlayer(UUID uuid, String name, String serverId) {
   }

   private record NetworkTeleportRequest(UUID requesterUuid, String requesterName, String requesterServer, boolean here, boolean includeMobs, long createdAt, long expiresAt) {
      private boolean expired() {
         return this.expiresAt > 0L && System.currentTimeMillis() >= this.expiresAt;
      }
   }

   @FunctionalInterface
   private interface ProxyPacketWriter {
      void write(DataOutputStream var1) throws IOException;
   }

   private record TeleportRequest(UUID requester, UUID receiver, boolean here, boolean includeMobs, long createdAt, long timeoutMillis) {
      private boolean isExpired() {
         return this.timeoutMillis > 0L && System.currentTimeMillis() - this.createdAt >= this.timeoutMillis;
      }
   }

   private static final class TeleportStorageException extends RuntimeException {
      private TeleportStorageException(Throwable cause) {
         super(cause);
      }
   }
}
