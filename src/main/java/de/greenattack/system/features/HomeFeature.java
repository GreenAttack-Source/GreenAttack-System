package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

public final class HomeFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   private static final Pattern VALID_NAME = Pattern.compile("[A-Za-z0-9_-]{1,32}");
   private static final Pattern VALID_WORLD_NAME = Pattern.compile("[A-Za-z0-9_./-]{1,128}");
   private static final String VELOCITY_CONNECT_CHANNEL = "BungeeCord";
   private static final long PENDING_HOME_TP_TIMEOUT_MILLIS = 30_000L;
   private File homesFile = this.featureFile("homes.yml");
   private FileConfiguration homes;
   private final Map<UUID, List<String>> cachedHomeNames = new java.util.concurrent.ConcurrentHashMap<>();
   private final Map<UUID, Long> cachedHomeNamesAt = new java.util.concurrent.ConcurrentHashMap<>();
   private final java.util.concurrent.atomic.AtomicReference<List<String>> cachedOwnerNames = new java.util.concurrent.atomic.AtomicReference<>(List.of());
   private final java.util.concurrent.atomic.AtomicLong cachedOwnerNamesAt = new java.util.concurrent.atomic.AtomicLong(0L);
   private final java.util.concurrent.atomic.AtomicBoolean refreshingOwners = new java.util.concurrent.atomic.AtomicBoolean(false);
   private volatile boolean databaseRequested;
   private volatile boolean mysqlEnabled;
   private String jdbcUrl;
   private String databaseUser;
   private String databasePassword;
   private String databaseServerId;
   private String homesTable;

   public HomeFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "home");
      this.migrateLegacyHomes();
      this.homes = YamlConfiguration.loadConfiguration(this.homesFile);
      this.initializeDatabase();
      this.plugin.getServer().getPluginManager().registerEvents(this, this.plugin);
   }

   public void reloadFeature() {
      super.reload();
      this.homes = YamlConfiguration.loadConfiguration(this.homesFile);
      this.cachedHomeNames.clear();
      this.cachedHomeNamesAt.clear();
      this.cachedOwnerNames.set(List.of());
      this.cachedOwnerNamesAt.set(0L);
      this.initializeDatabase();
   }

   public void shutdownFeature() {
      this.mysqlEnabled = false;
      this.cachedHomeNames.clear();
      this.cachedHomeNamesAt.clear();
   }

   private void migrateLegacyHomes() {
      if (!this.homesFile.isFile()) {
         File pluginsFolder = this.plugin.getDataFolder().getParentFile();
         File legacyHomes = new File(new File(pluginsFolder, "Home"), "homes.yml");
         if (legacyHomes.isFile()) {
            try {
               Files.copy(legacyHomes.toPath(), this.homesFile.toPath());
               this.plugin.getLogger().info("Bestehende Home-Daten wurden nach features/home/homes.yml kopiert.");
            } catch (IOException exception) {
               this.plugin.getLogger().severe("Bestehende Home-Daten konnten nicht übernommen werden: " + exception.getMessage());
            }
         }
      }
   }

   private void initializeDatabase() {
      this.mysqlEnabled = false;
      this.ensureDatabaseDefaults();
      if (!this.isEnabled()) {
         this.databaseRequested = false;
         return;
      }

      this.databaseRequested = this.config.getBoolean("database.enabled", false);
      if (!this.databaseRequested) {
         this.plugin.getLogger().info("Home-Speicher läuft lokal. Für Homes zwischen Backends muss database.enabled auf allen Backends aktiviert sein.");
      } else {
         this.databaseServerId = this.config.getString("database.server-id", "").trim();
         this.databaseUser = this.config.getString("database.user", "").trim();
         this.databasePassword = this.config.getString("database.password", "");
         this.homesTable = this.config.getString("database.table-name", "greenattack_homes").trim();
         if (!this.homesTable.matches("[A-Za-z0-9_]{1,48}")) {
            this.plugin.getLogger().severe("Ungültiger Tabellenname in features/home/config.yml; MySQL-Home bleibt aus.");
         } else if (this.databaseServerId.isBlank()) {
            this.plugin.getLogger().severe("database.server-id fehlt in features/home/config.yml; trage dort exakt den Velocity-Servernamen ein.");
         } else if (this.databaseUser.isBlank()) {
            this.plugin.getLogger().severe("database.user fehlt in features/home/config.yml; MySQL-Home bleibt aus.");
         } else {
            this.jdbcUrl = this.config.getString("database.jdbc-url", "").trim();
            if (this.jdbcUrl.isEmpty()) {
               String host = this.config.getString("database.host", "").trim();
               String database = this.config.getString("database.name", "").trim();
               if (host.isEmpty() || database.isEmpty()) {
                  this.plugin.getLogger().severe("database.host und database.name fehlen in features/home/config.yml; MySQL-Home bleibt aus.");
                  return;
               }

               int port = Math.max(1, Math.min(65535, this.config.getInt("database.port", 3306)));
               int timeout = Math.max(1000, this.config.getInt("database.connection-timeout-ms", 3000));
               this.jdbcUrl = "jdbc:mysql://" + host + ":" + port + "/" + database + "?connectTimeout=" + timeout + "&socketTimeout=5000&autoReconnect=true";
            }

            try {
               Class.forName(this.jdbcUrl.startsWith("jdbc:mariadb:") ? "org.mariadb.jdbc.Driver" : "com.mysql.cj.jdbc.Driver");

               try (Connection connection = this.openDatabaseConnection()) {
                  this.createHomesTable(connection);
                  this.migrateLocalHomes(connection);
               }

               this.mysqlEnabled = true;
               this.plugin.getLogger().info("MySQL-Home ist bereit für Backend '" + this.databaseServerId + "' mit Tabelle '" + this.homesTable + "'.");
            } catch (Exception exception) {
               this.plugin.getLogger().severe("MySQL-Home konnte nicht gestartet werden: " + exception.getMessage());
               if (ResilientJdbc.isTransientConnectionError(exception) && this.plugin.isEnabled()) {
                  this.scheduleDatabaseRecovery();
               }
            }
         }
      }
   }

   private void ensureDatabaseDefaults() {
      boolean changed = false;
      Map<String, Object> defaults = Map.ofEntries(
         Map.entry("database.enabled", false),
         Map.entry("database.jdbc-url", ""),
         Map.entry("database.host", ""),
         Map.entry("database.port", 3306),
         Map.entry("database.name", ""),
         Map.entry("database.user", ""),
         Map.entry("database.password", ""),
         Map.entry("database.server-id", ""),
         Map.entry("database.table-name", "greenattack_homes"),
         Map.entry("database.connection-timeout-ms", 3000),
         Map.entry("world-fallback", true),
         Map.entry("server-switch-command", ""),
         Map.entry("messages.database-error", "&cDeine Homes sind gerade nicht verfügbar. Bitte versuche es später erneut."),
         Map.entry("messages.home-not-found", "&cHome &e%home% &cvon &e%player% &cwurde nicht gefunden."),
         Map.entry("messages.home-not-found-local", "&cHome &e%home% &cvon &e%player% &cwurde nicht gefunden."),
         Map.entry("messages.remote-home", "&eVerbinde dich mit &6%server% &efür dein Home..."),
         Map.entry("messages.list", "&aDeine Homes: &e%homes%")
      );

      for (Entry<String, Object> entry : defaults.entrySet()) {
         if (!this.config.contains(entry.getKey())) {
            this.config.set(entry.getKey(), entry.getValue());
            changed = true;
         }
      }

      String currentListMsg = this.config.getString("messages.list", "");
      if (currentListMsg.startsWith("&aDeine Homes: &e") && !currentListMsg.contains("%homes%")) {
         this.config.set("messages.list", "&aDeine Homes: &e%homes%");
         changed = true;
      }

      changed |= this.replaceLegacyMessage(
         "messages.database-error",
         "&cDie Home-Datenbank ist gerade nicht erreichbar. Bitte Admin informieren.",
         "&cDeine Homes sind gerade nicht verfügbar. Bitte versuche es später erneut."
      );
      changed |= this.replaceLegacyMessage(
         "messages.home-not-found",
         "&cHome &e%home% &cvon &e%player% &cwurde in der gemeinsamen Home-Datenbank nicht gefunden.",
         "&cHome &e%home% &cvon &e%player% &cwurde nicht gefunden."
      );
      changed |= this.replaceLegacyMessage(
         "messages.home-not-found-local",
         "&cHome &e%home% &cvon &e%player% &cwurde auf diesem Backend nicht gefunden. &7Für serverübergreifende Homes aktiviere database.enabled und nutze auf allen Backends dieselbe Datenbank und Tabelle.",
         "&cHome &e%home% &cvon &e%player% &cwurde nicht gefunden."
      );
      if (changed) {
         this.save();
      }
   }

   private boolean replaceLegacyMessage(String path, String previous, String replacement) {
      if (!this.config.getString(path, "").equals(previous)) {
         return false;
      }

      this.config.set(path, replacement);
      return true;
   }

   private void scheduleDatabaseRecovery() {
      Bukkit.getScheduler().runTaskLaterAsynchronously(this.plugin, () -> {
         if (!this.plugin.isEnabled() || !this.isEnabled() || !this.databaseRequested || this.mysqlEnabled) {
            return;
         }
         try (Connection connection = this.openDatabaseConnection()) {
            this.createHomesTable(connection);
            this.migrateLocalHomes(connection);
            this.mysqlEnabled = true;
            this.plugin.getLogger().info("MySQL-Home-Verbindung nachträglich hergestellt für Backend '" + this.databaseServerId + "'.");
         } catch (Exception ex) {
            if (ResilientJdbc.isTransientConnectionError(ex) && this.plugin.isEnabled()) {
               this.scheduleDatabaseRecovery();
            }
         }
      }, 300L);
   }

   private Connection openDatabaseConnection() throws SQLException {
      return ResilientJdbc.getConnection(this.jdbcUrl, this.databaseUser, this.databasePassword);
   }

   public Connection openSharedDatabaseConnection() throws SQLException {
      if (!this.mysqlEnabled) {
         throw new SQLException("Die gemeinsame Home-Datenbank ist nicht aktiviert oder nicht erreichbar.");
      } else {
         return this.openDatabaseConnection();
      }
   }

   public String getDatabaseServerId() {
      return this.databaseServerId == null ? "" : this.databaseServerId;
   }

   private void ensureDatabaseAvailable() {
      if (this.databaseRequested && !this.mysqlEnabled) {
         throw new HomeFeature.HomeStorageException(new SQLException("Die konfigurierte Datenbankverbindung ist nicht verfügbar."));
      }
   }

   private void createHomesTable(Connection connection) throws SQLException {
      String sql = "CREATE TABLE IF NOT EXISTS `"
         + this.homesTable
         + "` (`owner_uuid` CHAR(36) NOT NULL, `owner_name` VARCHAR(36) NOT NULL, `home_name` VARCHAR(32) NOT NULL, `server_id` VARCHAR(64) NOT NULL, `world_name` VARCHAR(128) NOT NULL, `x` DOUBLE NOT NULL, `y` DOUBLE NOT NULL, `z` DOUBLE NOT NULL, `yaw` FLOAT NOT NULL, `pitch` FLOAT NOT NULL, `updated_at` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP, PRIMARY KEY (`owner_uuid`, `home_name`), INDEX `idx_greenattack_home_owner_name` (`owner_name`)) ENGINE=InnoDB";
      String pendingSql = "CREATE TABLE IF NOT EXISTS `"
         + this.pendingTable()
         + "` (`player_uuid` CHAR(36) NOT NULL, `owner_uuid` CHAR(36) NOT NULL, `owner_name` VARCHAR(36) NOT NULL, `home_name` VARCHAR(32) NOT NULL, `target_server` VARCHAR(64) NOT NULL, `admin` TINYINT NOT NULL DEFAULT 0, `expires_at` BIGINT NOT NULL, PRIMARY KEY (`player_uuid`)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";

      try (Statement statement = connection.createStatement()) {
         statement.executeUpdate(sql);
         statement.executeUpdate(pendingSql);
         try {
            statement.executeUpdate("ALTER TABLE `" + this.homesTable + "` MODIFY COLUMN `owner_name` VARCHAR(36) NOT NULL");
         } catch (SQLException ignored) {
         }
         try {
            statement.executeUpdate("ALTER TABLE `" + this.pendingTable() + "` MODIFY COLUMN `owner_name` VARCHAR(36) NOT NULL");
         } catch (SQLException ignored) {
         }
      }
   }

   private String pendingTable() {
      return this.homesTable + "_pending_tp";
   }

   private void deletePendingTeleport(UUID playerId) {
      if (!this.mysqlEnabled) {
         return;
      }
      try (Connection connection = this.openDatabaseConnection();
           PreparedStatement del = connection.prepareStatement("DELETE FROM `" + this.pendingTable() + "` WHERE player_uuid=?")) {
         del.setString(1, playerId.toString());
         del.executeUpdate();
      } catch (SQLException ignored) {
      }
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void onPlayerJoin(PlayerJoinEvent event) {
      if (!this.mysqlEnabled || !this.isEnabled()) {
         return;
      }
      Player player = event.getPlayer();
      UUID playerId = player.getUniqueId();
      String currentName = clampOwnerName(player.getName());
      String localServer = this.databaseServerId;
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try (Connection conn = this.openDatabaseConnection();
              PreparedStatement upd = conn.prepareStatement(
                 "UPDATE " + this.homesTable + " SET owner_name=? WHERE owner_uuid=? AND (owner_name IS NULL OR owner_name<>?)")) {
            upd.setString(1, currentName);
            upd.setString(2, playerId.toString());
            upd.setString(3, currentName);
            upd.executeUpdate();
         } catch (Exception ignored) {
         }
         try {
            PendingHomeTeleport pending = this.consumePendingTeleport(playerId, localServer);
            if (pending == null) {
               return;
            }
            HomeFeature.HomeEntry entry = this.findHome(pending.ownerId(), pending.homeName());
            if (entry == null) {
               return;
            }
            Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
               if (!player.isOnline()) {
                  return;
               }
               this.teleportLocal(player, entry, pending.ownerName(), pending.homeName(), pending.admin());
               TeleportFeature teleportFeature = this.plugin.getTeleportFeature();
               if (teleportFeature != null) {
                  teleportFeature.deliverCrossServerMobsAsync(player, this.toLocation(entry));
               }
            }, 2L);
         } catch (Exception exception) {
            this.plugin.getLogger().warning("Ausstehender Home-Teleport konnte nicht ausgeführt werden: " + exception.getMessage());
         }
      });
   }

   private void savePendingTeleport(UUID playerId, UUID ownerId, String ownerName, String homeName, String targetServer, boolean admin) throws SQLException {
      String clampedOwner = clampOwnerName(ownerName == null ? ownerId.toString() : ownerName);
      try (Connection connection = this.openDatabaseConnection()) {
         connection.setAutoCommit(false);
         try {
            try (PreparedStatement delete = connection.prepareStatement(
               "DELETE FROM `" + this.pendingTable() + "` WHERE player_uuid=? OR expires_at < (UNIX_TIMESTAMP() * 1000)")) {
               delete.setString(1, playerId.toString());
               delete.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement(
               "INSERT INTO `" + this.pendingTable() + "` (player_uuid, owner_uuid, owner_name, home_name, target_server, admin, expires_at) VALUES (?,?,?,?,?,?, (UNIX_TIMESTAMP() * 1000) + ?)")) {
               insert.setString(1, playerId.toString());
               insert.setString(2, ownerId.toString());
               insert.setString(3, clampedOwner);
               insert.setString(4, homeName);
               insert.setString(5, targetServer);
               insert.setInt(6, admin ? 1 : 0);
               insert.setLong(7, PENDING_HOME_TP_TIMEOUT_MILLIS);
               insert.executeUpdate();
            }
            connection.commit();
         } catch (SQLException | RuntimeException exception) {
            connection.rollback();
            throw exception;
         }
      }
   }

   private PendingHomeTeleport consumePendingTeleport(UUID playerId, String localServer) throws SQLException {
      if (localServer == null || localServer.isBlank()) {
         return null;
      }
      try (Connection connection = this.openDatabaseConnection()) {
         connection.setAutoCommit(false);
         try {
            PendingHomeTeleport found = null;
            try (PreparedStatement select = connection.prepareStatement(
               "SELECT owner_uuid, owner_name, home_name, target_server, admin, (expires_at < (UNIX_TIMESTAMP() * 1000)) AS is_expired FROM `" + this.pendingTable() + "` WHERE player_uuid=? FOR UPDATE")) {
               select.setString(1, playerId.toString());
               try (ResultSet rows = select.executeQuery()) {
                  if (rows.next()) {
                     String rawOwner = rows.getString(1);
                     String ownerName = rows.getString(2);
                     String homeName = rows.getString(3);
                     String targetServer = rows.getString(4);
                     boolean admin = rows.getInt(5) != 0;
                     boolean expired = rows.getInt(6) != 0;
                     if (expired) {
                        try (PreparedStatement del = connection.prepareStatement("DELETE FROM `" + this.pendingTable() + "` WHERE player_uuid=?")) {
                           del.setString(1, playerId.toString());
                           del.executeUpdate();
                        }
                     } else if (targetServer != null && targetServer.equalsIgnoreCase(localServer)) {
                        try {
                           found = new PendingHomeTeleport(UUID.fromString(rawOwner), ownerName, homeName, targetServer, admin);
                        } catch (IllegalArgumentException ignored) {
                        }
                        try (PreparedStatement del = connection.prepareStatement("DELETE FROM `" + this.pendingTable() + "` WHERE player_uuid=?")) {
                           del.setString(1, playerId.toString());
                           del.executeUpdate();
                        }
                     }
                  }
               }
            }
            connection.commit();
            return found;
         } catch (SQLException | RuntimeException exception) {
            connection.rollback();
            throw exception;
         }
      }
   }

   private record PendingHomeTeleport(UUID ownerId, String ownerName, String homeName, String targetServer, boolean admin) {
   }

   private void migrateLocalHomes(Connection connection) throws SQLException, IOException {
      ConfigurationSection players = this.homes.getConfigurationSection("players");
      if (players != null && this.homesFile.isFile()) {
         String sql = "INSERT IGNORE INTO `"
            + this.homesTable
            + "` (`owner_uuid`,`owner_name`,`home_name`,`server_id`,`world_name`,`x`,`y`,`z`,`yaw`,`pitch`) VALUES (?,?,?,?,?,?,?,?,?,?)";
         int migrated = 0;

         try (PreparedStatement statement = connection.prepareStatement(sql)) {
            Iterator backup = players.getKeys(false).iterator();

            label75:
            while (true) {
               String uuidText;
               UUID uuid;
               while (true) {
                  if (!backup.hasNext()) {
                     statement.executeBatch();
                     break label75;
                  }

                  uuidText = (String)backup.next();

                  try {
                     uuid = UUID.fromString(uuidText);
                     break;
                  } catch (IllegalArgumentException ignored) {
                  }
               }

               OfflinePlayer owner = Bukkit.getOfflinePlayer(uuid);
               String ownerName = owner.getName() == null ? uuidText : owner.getName();
               ConfigurationSection locations = this.homes.getConfigurationSection("players." + uuidText + ".locations");
               if (locations != null) {
                  for (String homeName : locations.getKeys(false)) {
                     String normalized = this.normalize(homeName);
                     if (normalized == null) {
                        continue;
                     }
                     Location location = this.homes.getLocation("players." + uuidText + ".locations." + homeName);
                     if (location != null && location.getWorld() != null) {
                        bindHome(statement, uuid, ownerName, normalized, this.databaseServerId, location);
                        statement.addBatch();
                        migrated++;
                     }
                  }
               }
            }
         }

         if (migrated != 0) {
            String backupName = "homes.local-backup.yml";
            File backup = this.featureFile(backupName);
            if (backup.exists()) {
               backup = this.featureFile("homes.local-backup-" + System.currentTimeMillis() + ".yml");
            }

            Files.move(this.homesFile.toPath(), backup.toPath());
            this.plugin
               .getLogger()
               .info(migrated + " lokale Homes wurden in MySQL übernommen; die alte Datei liegt als " + backup.getName() + " im Home-Feature-Ordner.");
         }
      }
   }

   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Home-Feature ist deaktiviert.");
         return true;
      }

      if (sender instanceof Player player) {
         String permissionKey = switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "home" -> "home";
            case "sethome", "delhome", "renamehome" -> "set";
            case "homeadmin" -> "admin";
            default -> "home";
         };

         String fallbackPermission = switch (permissionKey) {
            case "set" -> "system.home.set";
            case "admin" -> "system.home.admin";
            default -> "system.home";
         };
         if (!this.checkPermission(player, permissionKey, fallbackPermission)) {
            return true;
         }

         try {
            return switch (command.getName().toLowerCase(Locale.ROOT)) {
               case "home" -> this.commandHome(player, args);
               case "sethome" -> this.setHome(player, args);
               case "delhome" -> this.deleteHome(player, args);
               case "renamehome" -> this.renameHome(player, args);
               case "homeadmin" -> this.commandAdmin(player, args);
               default -> true;
            };
         } catch (HomeFeature.HomeStorageException exception) {
            this.plugin.getLogger().warning("Home-Datenbankabfrage fehlgeschlagen: " + exception.getCause().getMessage());
            this.sendPath(player, "messages.database-error", "&cDeine Homes sind gerade nicht verfügbar. Bitte versuche es später erneut.");
            return true;
         }
      } else {
         this.sendHomeText(sender, "player-only", "&cDieser Befehl kann nur von Spielern verwendet werden.");
         return true;
      }
   }

   private boolean commandHome(Player player, String[] args) {
      if (args.length == 0) {
         List<String> names = this.getNames(player.getUniqueId());
         if (names.isEmpty()) {
            this.sendHomeText(player, "list-empty", "&eDu hast noch keine Homes. Setze eines mit /sethome.");
         } else {
            this.sendHomeText(player, "list", "&aDeine Homes: &e%homes%", Map.of("%homes%", String.join(", ", names)));
            this.sendHomeText(player, "list-usage", "&7Teleportieren: /home <name> [mob]");
         }

         return true;
      } else if (args.length == 2 && args[1].equalsIgnoreCase("mob")) {
         if (!this.checkPermission(player, "mob", "system.home.mob")) {
            return true;
         }
         return this.teleportHome(player, args[0], true);
      } else if (args.length >= 2) {
         return !this.checkPermission(player, "admin", "system.home.admin") ? true : this.adminTeleport(player, args);
      } else if (args.length != 1) {
         this.sendHomeText(player, "usage-home", "&eVerwendung: /home [name] [mob]");
         return true;
      } else {
         return this.teleportHome(player, args[0], false);
      }
   }

   private boolean commandAdmin(Player player, String[] args) {
      if (!this.checkPermission(player, "admin", "system.home.admin")) {
         return true;
      } else if (args.length == 0) {
         this.sendHomeText(player, "usage-homeadmin", "&eBenutzung: /homeadmin <spieler> [home] | /homeadmin set|remove <spieler> <home>");
         return true;
      } else if (args.length > 3) {
         this.sendHomeText(player, "usage-homeadmin-short", "&eBenutzung: /homeadmin [set|remove] <spieler> [home]");
         return true;
      } else {
         return this.adminTeleport(player, args);
      }
   }

   private boolean setHome(Player player, String[] args) {
      if (args.length > 1) {
         this.sendHomeText(player, "usage-sethome", "&eVerwendung: /sethome [name]");
         return true;
      }

      String name = this.normalize(args.length == 0 ? "home" : args[0]);
      if (name == null) {
         return this.invalidName(player);
      }

      this.ensureDatabaseAvailable();
      List<String> names = this.getNames(player.getUniqueId());
      int maximum = this.getMaxHomes(player);
      if (!names.contains(name) && names.size() >= maximum) {
         this.sendHomeText(player, "home-limit", "&cDu hast das Limit von &e%limit% &cHomes erreicht!", Map.of("%limit%", Integer.toString(maximum)));
         return true;
      }

      if (this.mysqlEnabled) {
         try (
            Connection connection = this.openDatabaseConnection();
            PreparedStatement statement = connection.prepareStatement(
               "INSERT INTO "
                  + this.homesTable
                  + " (owner_uuid,owner_name,home_name,server_id,world_name,x,y,z,yaw,pitch) VALUES (?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE owner_name=VALUES(owner_name),server_id=VALUES(server_id),world_name=VALUES(world_name),x=VALUES(x),y=VALUES(y),z=VALUES(z),yaw=VALUES(yaw),pitch=VALUES(pitch)"
            );
         ) {
            bindHome(statement, player.getUniqueId(), player.getName(), name, this.databaseServerId, player.getLocation());
            statement.executeUpdate();
         } catch (SQLException exception) {
            throw new HomeFeature.HomeStorageException(exception);
         }
      } else {
         this.homes.set(this.path(player, "locations." + name), player.getLocation());
         if (!names.contains(name)) {
            names.add(name);
         }

         this.homes.set(this.path(player, "list"), names);
         this.saveHomes();
      }

      this.sendHomeText(player, "home-set", "&aHome &e%home% &awurde gesetzt.", Map.of("%home%", name));
      return true;
   }

   private boolean teleportHome(Player player, String inputName, boolean includeMobs) {
      String name = this.normalize(inputName);
      return name == null ? this.invalidName(player) : this.teleportHome(player, player.getUniqueId(), player.getName(), name, false, includeMobs);
   }

   private boolean teleportHome(Player player, UUID ownerId, String ownerName, String name, boolean admin) {
      return this.teleportHome(player, ownerId, ownerName, name, admin, false);
   }

   private boolean teleportHome(Player player, UUID ownerId, String ownerName, String name, boolean admin, boolean includeMobs) {
      HomeFeature.HomeEntry entry = this.findHome(ownerId, name);
      if (entry == null) {
         String path = this.mysqlEnabled ? "messages.home-not-found" : "messages.home-not-found-local";
         String fallback = "&cHome &e%home% &cvon &e%player% &cwurde nicht gefunden.";
         this.sendHomeText(
            player, path.substring("messages.".length()), fallback, Map.of("%home%", name, "%player%", ownerName == null ? ownerId.toString() : ownerName)
         );
         return true;
      }

      if (this.mysqlEnabled && !entry.serverId().equalsIgnoreCase(this.databaseServerId)) {
         try {
            this.savePendingTeleport(player.getUniqueId(), ownerId, ownerName, name, entry.serverId(), admin);
         } catch (SQLException exception) {
            this.plugin.getLogger().warning("Ausstehender Home-Teleport konnte nicht gespeichert werden: " + exception.getMessage());
            this.sendHomeText(player, "database-error", "&cDeine Homes sind gerade nicht verfügbar. Bitte versuche es später erneut.");
            return true;
         }
         TeleportFeature teleportFeature = this.plugin.getTeleportFeature();
         boolean mobsStaged = false;
         if (includeMobs) {
            if (teleportFeature != null) {
               mobsStaged = teleportFeature.stageCrossServerMobs(player, entry.serverId()) == TeleportFeature.CrossServerMobStageResult.STAGED;
            } else {
               this.send(player, "&eHinweis: Das Teleportsystem ist deaktiviert — Mobs können nicht über Servergrenzen mitgenommen werden.");
            }
         }
         if (!this.dispatchServerSwitch(player, entry.serverId(), name)) {
            this.deletePendingTeleport(player.getUniqueId());
            if (mobsStaged && teleportFeature != null) {
               teleportFeature.cancelStagedCrossServerMobs(player, entry.serverId());
            }
            this.sendHomeText(player, "velocity-failed", "&cDer Serverwechsel konnte nicht gestartet werden.");
            return true;
         } else {
            this.send(
               player, this.config.getString("messages.remote-home", "&eVerbinde dich mit &6%server% &efür dein Home...").replace("%server%", entry.serverId())
            );
            return true;
         }
      } else {
         return this.teleportLocal(player, entry, ownerName, name, admin, includeMobs);
      }
   }

   private boolean teleportLocal(Player player, HomeFeature.HomeEntry entry, String ownerName, String name, boolean admin) {
      return this.teleportLocal(player, entry, ownerName, name, admin, false);
   }

   private boolean teleportLocal(Player player, HomeFeature.HomeEntry entry, String ownerName, String name, boolean admin, boolean includeMobs) {
      Location location = this.toLocation(entry);
      if (location == null) {
         this.sendHomeText(player, "world-unavailable", "&cDie Welt dieses Homes ist gerade nicht verfügbar.");
         return true;
      }

      boolean ok = includeMobs
         ? MobTeleportUtil.teleportPlayerWithMobs(this.plugin, player, location, msg -> this.send(player, msg))
         : player.teleport(location);
      if (!ok) {
         this.sendHomeText(player, "teleport-failed", "&cDer Teleport wurde abgebrochen.");
         return true;
      }
      if (admin) {
         this.sendHomeText(
            player, "teleport-admin-success", "&aDu wurdest zu &e%player%s &aHome &e%home% &ateleportiert.", Map.of("%player%", ownerName, "%home%", name)
         );
      } else {
         this.sendHomeText(player, "teleport-success", "&aDu wurdest zu deinem Home &e%home% &ateleportiert.", Map.of("%home%", name));
      }

      return true;
   }

   private boolean deleteHome(Player player, String[] args) {
      if (args.length > 1) {
         this.sendHomeText(player, "usage-delhome", "&eVerwendung: /delhome [name]");
         return true;
      }

      String name = this.normalize(args.length == 0 ? "home" : args[0]);
      if (name == null) {
         return this.invalidName(player);
      }

      this.ensureDatabaseAvailable();
      boolean removed;
      if (this.mysqlEnabled) {
         try (
            Connection connection = this.openDatabaseConnection();
            PreparedStatement statement = connection.prepareStatement("DELETE FROM " + this.homesTable + " WHERE owner_uuid=? AND home_name=?");
         ) {
            statement.setString(1, player.getUniqueId().toString());
            statement.setString(2, name);
            removed = statement.executeUpdate() > 0;
         } catch (SQLException exception) {
            throw new HomeFeature.HomeStorageException(exception);
         }
      } else {
         List<String> names = this.getNames(player.getUniqueId());
         removed = names.remove(name);
         if (removed) {
            this.homes.set(this.path(player, "locations." + name), null);
            this.homes.set(this.path(player, "list"), names);
            this.saveHomes();
         }
      }
      this.cachedHomeNames.remove(player.getUniqueId());
      this.cachedHomeNamesAt.remove(player.getUniqueId());

      if (!removed) {
         this.sendHomeText(player, "home-delete-not-found", "&cHome &e%home% &cexistiert nicht.", Map.of("%home%", name));
         return true;
      } else {
         this.sendHomeText(player, "home-deleted", "&aHome &e%home% &awurde gelöscht.", Map.of("%home%", name));
         return true;
      }
   }

   private boolean renameHome(Player player, String[] args) {
      if (args.length != 2) {
         this.sendHomeText(player, "usage-renamehome", "&eVerwendung: /renamehome <alt> <neu>");
         return true;
      }

      String oldName = this.normalize(args[0]);
      String newName = this.normalize(args[1]);
      if (oldName != null && newName != null) {
         this.ensureDatabaseAvailable();
         List<String> names = this.getNames(player.getUniqueId());
         if (!names.contains(oldName)) {
            this.sendHomeText(player, "home-rename-not-found", "&cHome &e%home% &cexistiert nicht.", Map.of("%home%", oldName));
            return true;
         }

         if (!oldName.equals(newName) && names.contains(newName)) {
            this.sendHomeText(player, "home-name-used", "&cEin Home mit dem Namen &e%home% &cexistiert bereits.", Map.of("%home%", newName));
            return true;
         }

         if (this.mysqlEnabled) {
            if (!oldName.equals(newName)) {
               try (
                  Connection connection = this.openDatabaseConnection();
                  PreparedStatement update = connection.prepareStatement(
                     "UPDATE `" + this.homesTable + "` SET `home_name`=?, `owner_name`=? WHERE `owner_uuid`=? AND `home_name`=?"
                  );
               ) {
                  update.setString(1, newName);
                  update.setString(2, clampOwnerName(player.getName()));
                  update.setString(3, player.getUniqueId().toString());
                  update.setString(4, oldName);
                  if (update.executeUpdate() == 0) {
                     this.sendHomeText(player, "home-rename-not-found", "&cHome &e%home% &cexistiert nicht.", Map.of("%home%", oldName));
                     return true;
                  }
               } catch (SQLException exception) {
                  if (exception.getErrorCode() == 1062) {
                     this.sendHomeText(player, "home-name-used", "&cEin Home mit dem Namen &e%home% &cexistiert bereits.", Map.of("%home%", newName));
                     return true;
                  }
                  throw new HomeFeature.HomeStorageException(exception);
               }
            }
         } else {
            Location location = this.homes.getLocation(this.path(player, "locations." + oldName));
            this.homes.set(this.path(player, "locations." + oldName), null);
            this.homes.set(this.path(player, "locations." + newName), location);
            names.remove(oldName);
            if (!names.contains(newName)) {
               names.add(newName);
            }

            this.homes.set(this.path(player, "list"), names);
            this.saveHomes();
         }
         this.cachedHomeNames.remove(player.getUniqueId());
         this.cachedHomeNamesAt.remove(player.getUniqueId());

         this.sendHomeText(player, "home-renamed", "&aHome &e%old% &awurde zu &e%new% &aumbenannt.", Map.of("%old%", oldName, "%new%", newName));
         return true;
      } else {
         return this.invalidName(player);
      }
   }

   private boolean adminTeleport(Player player, String[] args) {
      if (!this.checkPermission(player, "admin", "system.home.admin")) {
         return true;
      }

      if (args.length <= 0 || !args[0].equalsIgnoreCase("set") && !args[0].equalsIgnoreCase("remove")) {
         if (args.length >= 1 && args.length <= 2) {
            UUID ownerId = this.resolveOwnerId(args[0]);
            if (ownerId == null) {
               this.sendHomeText(player, "player-not-found", "&cDieser Spieler wurde nicht gefunden.");
               return true;
            } else {
               String name = this.normalize(args.length == 1 ? "home" : args[1]);
               return name == null ? this.invalidName(player) : this.teleportHome(player, ownerId, args[0], name, true);
            }
         } else {
            this.sendHomeText(player, "usage-homeadmin", "&eBenutzung: /homeadmin <spieler> [home] | /homeadmin set|remove <spieler> <home>");
            return true;
         }
      } else if (args.length != 3) {
         this.sendHomeText(
            player, "usage-homeadmin-action", "&eBenutzung: /homeadmin %action% <spieler> <home>", Map.of("%action%", args[0].toLowerCase(Locale.ROOT))
         );
         return true;
      } else {
         return args[0].equalsIgnoreCase("set") ? this.adminSetHome(player, args[1], args[2]) : this.adminRemoveHome(player, args[1], args[2]);
      }
   }

   private boolean adminSetHome(Player admin, String targetName, String inputHomeName) {
      String homeName = this.normalize(inputHomeName);
      if (homeName == null) {
         return this.invalidName(admin);
      }

      this.ensureDatabaseAvailable();
      UUID ownerId = this.resolveAdminOwnerId(targetName);
      if (ownerId == null) {
         this.sendHomeText(admin, "admin-player-not-found", "&cDer Spieler &e%player% &cwurde nicht gefunden.", Map.of("%player%", targetName));
         return true;
      }

      if (this.mysqlEnabled) {
         try (
            Connection connection = this.openDatabaseConnection();
            PreparedStatement statement = connection.prepareStatement(
               "INSERT INTO "
                  + this.homesTable
                  + " (owner_uuid,owner_name,home_name,server_id,world_name,x,y,z,yaw,pitch) VALUES (?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE owner_name=VALUES(owner_name),server_id=VALUES(server_id),world_name=VALUES(world_name),x=VALUES(x),y=VALUES(y),z=VALUES(z),yaw=VALUES(yaw),pitch=VALUES(pitch)"
            );
         ) {
            bindHome(statement, ownerId, targetName, homeName, this.databaseServerId, admin.getLocation());
            statement.executeUpdate();
         } catch (SQLException exception) {
            throw new HomeFeature.HomeStorageException(exception);
         }
      } else {
         List<String> names = this.getNames(ownerId);
         if (!names.contains(homeName)) {
            names.add(homeName);
         }

         this.homes.set("players." + ownerId + ".locations." + homeName, admin.getLocation());
         this.homes.set("players." + ownerId + ".list", names);
         this.saveHomes();
      }

      this.sendHomeText(
         admin, "admin-home-set", "&aHome &e%home% &afür &e%player% &awurde an deiner Position gesetzt.", Map.of("%home%", homeName, "%player%", targetName)
      );
      return true;
   }

   private boolean adminRemoveHome(Player admin, String targetName, String inputHomeName) {
      String homeName = this.normalize(inputHomeName);
      if (homeName == null) {
         return this.invalidName(admin);
      }

      this.ensureDatabaseAvailable();
      UUID ownerId = this.resolveAdminOwnerId(targetName);
      if (ownerId == null) {
         this.sendHomeText(admin, "admin-player-not-found", "&cDer Spieler &e%player% &cwurde nicht gefunden.", Map.of("%player%", targetName));
         return true;
      }

      boolean removed;
      if (this.mysqlEnabled) {
         try (
            Connection connection = this.openDatabaseConnection();
            PreparedStatement statement = connection.prepareStatement("DELETE FROM " + this.homesTable + " WHERE owner_uuid=? AND home_name=?");
         ) {
            statement.setString(1, ownerId.toString());
            statement.setString(2, homeName);
            removed = statement.executeUpdate() > 0;
         } catch (SQLException exception) {
            throw new HomeFeature.HomeStorageException(exception);
         }
      } else {
         List<String> names = this.getNames(ownerId);
         removed = names.remove(homeName);
         if (removed) {
            this.homes.set("players." + ownerId + ".locations." + homeName, null);
            this.homes.set("players." + ownerId + ".list", names);
            this.saveHomes();
         }
      }

      if (!removed) {
         this.sendHomeText(
            admin, "admin-home-not-found", "&cHome &e%home% &cvon &e%player% &cwurde nicht gefunden.", Map.of("%home%", homeName, "%player%", targetName)
         );
         return true;
      } else {
         this.sendHomeText(
            admin, "admin-home-removed", "&aHome &e%home% &avon &e%player% &awurde entfernt.", Map.of("%home%", homeName, "%player%", targetName)
         );
         return true;
      }
   }

   private UUID resolveAdminOwnerId(String value) {
      UUID ownerId = this.resolveOwnerId(value);
      if (ownerId != null) {
         return ownerId;
      }

      Player online = Bukkit.getPlayerExact(value);
      if (online != null) {
         return online.getUniqueId();
      }

      OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(value);
      return cached != null ? cached.getUniqueId() : null;
   }

   private boolean hasConfiguredPermissionSilent(Player player, String path, String fallback) {
      String permission = this.config.getString("permissions." + path, fallback);
      if (permission == null || permission.isBlank()) {
         permission = fallback;
      }
      return this.hasFeaturePermission(player, permission);
   }

   private List<String> getNamesNonBlocking(UUID ownerId) {
      if (!this.mysqlEnabled) {
         return new ArrayList<>(this.homes.getStringList("players." + ownerId + ".list"));
      }
      long now = System.currentTimeMillis();
      Long last = this.cachedHomeNamesAt.get(ownerId);
      if (last == null || now - last > 10_000L) {
         this.cachedHomeNamesAt.put(ownerId, now);
         Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
            try {
               this.cachedHomeNames.put(ownerId, this.getNames(ownerId));
            } catch (Exception ignored) {
            }
         });
      }
      return this.cachedHomeNames.getOrDefault(ownerId, List.of());
   }

   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      if (sender instanceof Player player) {
         String name = command.getName().toLowerCase(Locale.ROOT);
         try {
            if (name.equals("home") && args.length == 1) {
               if (!this.hasConfiguredPermissionSilent(player, "home", "system.home")) {
                  return List.of();
               }
               return this.prefix(this.getNamesNonBlocking(player.getUniqueId()), args[0]);
            }

            if (name.equals("home") && args.length == 2) {
               if (!this.hasConfiguredPermissionSilent(player, "mob", "system.home.mob")) {
                  return List.of();
               }
               return this.prefix(List.of("mob"), args[1]);
            }

            if ((name.equals("delhome") || name.equals("renamehome")) && args.length == 1) {
               if (!this.hasConfiguredPermissionSilent(player, "set", "system.home.set")) {
                  return List.of();
               }
               return this.prefix(this.getNamesNonBlocking(player.getUniqueId()), args[0]);
            }

            if (name.equals("sethome") && args.length == 1) {
               if (!this.hasConfiguredPermissionSilent(player, "set", "system.home.set")) {
                  return List.of();
               }
               return this.prefix(List.of("home"), args[0]);
            }

            if (name.equals("homeadmin")) {
               if (!this.hasConfiguredPermissionSilent(player, "admin", "system.home.admin")) {
                  return List.of();
               }
               if (args.length == 1) {
                  List<String> choices = new ArrayList<>(List.of("set", "remove"));
                  choices.addAll(this.adminPlayerNames(args[0]));
                  return this.prefix(choices, args[0]);
               }

               if (args.length == 2) {
                  if (!args[0].equalsIgnoreCase("set") && !args[0].equalsIgnoreCase("remove")) {
                     Player onlineTarget = Bukkit.getPlayerExact(args[0]);
                     UUID ownerId = onlineTarget != null ? onlineTarget.getUniqueId() : (this.mysqlEnabled ? null : this.resolveOwnerId(args[0]));
                     return ownerId == null ? List.of() : this.prefix(this.getNamesNonBlocking(ownerId), args[1]);
                  }

                  return this.adminPlayerNames(args[1]);
               }

               if (args.length == 3 && args[0].equalsIgnoreCase("remove")) {
                  Player onlineTarget = Bukkit.getPlayerExact(args[1]);
                  UUID ownerId = onlineTarget != null ? onlineTarget.getUniqueId() : (this.mysqlEnabled ? null : this.resolveAdminOwnerId(args[1]));
                  return ownerId == null ? List.of() : this.prefix(this.getNamesNonBlocking(ownerId), args[2]);
               }
            }
         } catch (HomeFeature.HomeStorageException exception) {
            this.plugin.getLogger().fine("Home-Tabvervollständigung nicht verfügbar: " + exception.getMessage());
         }

         return List.of();
      } else {
         return List.of();
      }
   }

   private List<String> adminPlayerNames(String partial) {
      TreeSet<String> candidates = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
      if (this.mysqlEnabled) {
         long now = System.currentTimeMillis();
         if (now - this.cachedOwnerNamesAt.get() > 30_000L && this.refreshingOwners.compareAndSet(false, true)) {
            Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
               try {
                  this.cachedOwnerNames.set(this.lookupOwnerNames(""));
                  this.cachedOwnerNamesAt.set(System.currentTimeMillis());
               } catch (Exception ignored) {
               } finally {
                  this.refreshingOwners.set(false);
               }
            });
         }
         candidates.addAll(this.cachedOwnerNames.get());
      }

      for (Player online : Bukkit.getOnlinePlayers()) {
         candidates.add(online.getName());
      }

      return this.prefix(new ArrayList<>(candidates), partial);
   }

   private List<String> getNames(UUID ownerId) {
      this.ensureDatabaseAvailable();
      if (!this.mysqlEnabled) {
         return new ArrayList<>(this.homes.getStringList("players." + ownerId + ".list"));
      }

      List<String> names = new ArrayList<>();

      try (
         Connection connection = this.openDatabaseConnection();
         PreparedStatement statement = connection.prepareStatement("SELECT home_name FROM " + this.homesTable + " WHERE owner_uuid=? ORDER BY home_name");
      ) {
         statement.setString(1, ownerId.toString());

         try (ResultSet result = statement.executeQuery()) {
            while (result.next()) {
               names.add(result.getString(1));
            }
         }

         return names;
      } catch (SQLException exception) {
         throw new HomeFeature.HomeStorageException(exception);
      }
   }

   private HomeFeature.HomeEntry findHome(UUID ownerId, String homeName) {
      this.ensureDatabaseAvailable();
      if (!this.mysqlEnabled) {
         Location location = this.homes.getLocation("players." + ownerId + ".locations." + homeName);
         if (location != null && location.getWorld() != null) {
            String ownerName = Bukkit.getOfflinePlayer(ownerId).getName();
            return fromLocation(
               ownerId, ownerName == null ? ownerId.toString() : ownerName, homeName, this.databaseServerId == null ? "" : this.databaseServerId, location
            );
         } else {
            return null;
         }
      } else {
         try (
            Connection connection = this.openDatabaseConnection();
            PreparedStatement statement = connection.prepareStatement(
               "SELECT owner_name,server_id,world_name,x,y,z,yaw,pitch FROM " + this.homesTable + " WHERE owner_uuid=? AND home_name=?"
            );
         ) {
            statement.setString(1, ownerId.toString());
            statement.setString(2, homeName);

            try (ResultSet result = statement.executeQuery()) {
               return !result.next()
                  ? null
                  : new HomeFeature.HomeEntry(
                     ownerId,
                     result.getString("owner_name"),
                     homeName,
                     result.getString("server_id"),
                     result.getString("world_name"),
                     result.getDouble("x"),
                     result.getDouble("y"),
                     result.getDouble("z"),
                     result.getFloat("yaw"),
                     result.getFloat("pitch")
                  );
            }
         } catch (SQLException exception) {
            throw new HomeFeature.HomeStorageException(exception);
         }
      }
   }

   private UUID resolveOwnerId(String value) {
      try {
         return UUID.fromString(value);
      } catch (IllegalArgumentException ignored) {
         if (this.mysqlEnabled) {
            Player online = Bukkit.getPlayerExact(value);
            if (online != null) {
               return online.getUniqueId();
            }
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(value);
            if (cached != null && cached.getUniqueId() != null) {
               return cached.getUniqueId();
            }
            try (
               Connection connection = this.openDatabaseConnection();
               PreparedStatement statement = connection.prepareStatement(
                  "SELECT owner_uuid FROM " + this.homesTable + " WHERE LOWER(owner_name)=LOWER(?) ORDER BY updated_at DESC LIMIT 1"
               );
            ) {
               statement.setString(1, value);

               try (ResultSet result = statement.executeQuery()) {
                  return result.next() ? UUID.fromString(result.getString(1)) : null;
               }
            } catch (SQLException exception) {
               throw new HomeFeature.HomeStorageException(exception);
            }
         } else {
            Player online = Bukkit.getPlayerExact(value);
            OfflinePlayer offline = (OfflinePlayer)(online == null ? Bukkit.getOfflinePlayer(value) : online);
            return online == null && !offline.hasPlayedBefore() ? null : offline.getUniqueId();
         }
      }
   }

   private List<String> lookupOwnerNames(String partial) {
      List<String> names = new ArrayList<>();

      try (
         Connection connection = this.openDatabaseConnection();
         PreparedStatement statement = connection.prepareStatement(
            "SELECT DISTINCT owner_name FROM " + this.homesTable + " WHERE owner_name LIKE ? ORDER BY owner_name LIMIT 50"
         );
      ) {
         statement.setString(1, partial + "%");

         try (ResultSet result = statement.executeQuery()) {
            while (result.next()) {
               names.add(result.getString(1));
            }
         }

         return names;
      } catch (SQLException exception) {
         throw new HomeFeature.HomeStorageException(exception);
      }
   }

   private static HomeFeature.HomeEntry fromLocation(UUID ownerId, String ownerName, String homeName, String serverId, Location location) {
      return new HomeFeature.HomeEntry(
         ownerId,
         ownerName,
         homeName,
         serverId,
         location.getWorld().getName(),
         location.getX(),
         location.getY(),
         location.getZ(),
         location.getYaw(),
         location.getPitch()
      );
   }

   private Location toLocation(HomeFeature.HomeEntry entry) {
      String worldName = entry.worldName();
      if (worldName == null || !VALID_WORLD_NAME.matcher(worldName).matches() || worldName.contains("..")) {
         return null;
      }
      World world = Bukkit.getWorld(worldName);
      if (world == null && this.config.getBoolean("world-fallback", true)) {
         File worldDir = new File(Bukkit.getWorldContainer(), worldName);
         if (worldDir.isDirectory() && new File(worldDir, "level.dat").isFile()) {
            WorldCreator creator = new WorldCreator(worldName);
            if (new File(worldDir, "DIM-1").isDirectory() || worldName.toLowerCase(Locale.ROOT).endsWith("_nether")) {
               creator.environment(World.Environment.NETHER);
            } else if (new File(worldDir, "DIM1").isDirectory() || worldName.toLowerCase(Locale.ROOT).endsWith("_the_end")) {
               creator.environment(World.Environment.THE_END);
            }
            world = Bukkit.createWorld(creator);
         }
      }

      return world == null ? null : new Location(world, entry.x(), entry.y(), entry.z(), entry.yaw(), entry.pitch());
   }

   private static String clampOwnerName(String ownerName) {
      if (ownerName == null) {
         return "";
      }
      return ownerName.length() > 36 ? ownerName.substring(0, 36) : ownerName;
   }

   private static void bindHome(PreparedStatement statement, UUID ownerId, String ownerName, String homeName, String serverId, Location location) throws SQLException {
      statement.setString(1, ownerId.toString());
      statement.setString(2, clampOwnerName(ownerName));
      statement.setString(3, homeName);
      statement.setString(4, serverId);
      statement.setString(5, location.getWorld().getName());
      statement.setDouble(6, location.getX());
      statement.setDouble(7, location.getY());
      statement.setDouble(8, location.getZ());
      statement.setFloat(9, location.getYaw());
      statement.setFloat(10, location.getPitch());
   }

   private boolean dispatchServerSwitch(Player player, String serverName, String homeName) {
      if (serverName == null || !serverName.matches("[A-Za-z0-9_-]{1,64}")) {
         return false;
      }
      String template = this.config.getString("server-switch-command", "");
      if (template != null && !template.isBlank()) {
         String commandLine = template.trim();
         if (commandLine.startsWith("/")) {
            commandLine = commandLine.substring(1).trim();
         }
         commandLine = commandLine
            .replace("%player%", player.getName())
            .replace("%server%", serverName)
            .replace("%home%", homeName == null ? "" : homeName);
         if (!commandLine.isEmpty()) {
            try {
               if (Bukkit.dispatchCommand(Bukkit.getConsoleSender(), commandLine)) {
                  return true;
               }
            } catch (RuntimeException exception) {
               this.plugin.getLogger().warning("Konsolen-Befehl für Home-Serverwechsel fehlgeschlagen (" + commandLine + "): " + exception.getMessage());
            }
         }
      }
      return this.sendBuiltInVelocityConnect(player, serverName);
   }

   private boolean sendBuiltInVelocityConnect(Player player, String serverName) {
      try {
         ByteArrayOutputStream bytes = new ByteArrayOutputStream();

         try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeUTF("Connect");
            output.writeUTF(serverName);
         }

         player.sendPluginMessage(this.plugin, VELOCITY_CONNECT_CHANNEL, bytes.toByteArray());
         return true;
      } catch (IOException | RuntimeException exception) {
         this.plugin.getLogger().warning("Standard-Serverwechsel für Home zu '" + serverName + "' fehlgeschlagen: " + exception.getMessage());
         return false;
      }
   }

   public boolean hasUnlimitedHomes(Player player) {
      if (player == null) {
         return false;
      }
      String permissionPrefix = this.config.getString("permissions.max-homes-prefix", "system.home.");
      return this.hasFeaturePermission(player, permissionPrefix + "unlimited")
         || this.hasFeaturePermission(player, "system.homes.unlimited");
   }

   public int getMaxHomeLimit(Player player) {
      return player == null ? 0 : this.getMaxHomes(player);
   }

   private int getMaxHomes(Player player) {
      if (this.hasUnlimitedHomes(player)) {
         return Integer.MAX_VALUE;
      }
      int maximum = 1;
      String permissionPrefix = this.config.getString("permissions.max-homes-prefix", "system.home.");

      for (int i = 1; i <= 100; i++) {
         if (this.hasFeaturePermission(player, permissionPrefix + i)) {
            maximum = i;
         }
      }

      KristallShopFeature kshop = this.plugin.getKristallShopFeature();
      int extra = kshop != null ? kshop.getExtraHomes(player.getUniqueId()) : 0;
      return maximum + Math.max(0, extra);
   }

   private boolean checkPermission(Player player, String path, String fallback) {
      String permission = this.config.getString("permissions." + path, fallback);
      if (permission == null || permission.isBlank()) {
         permission = fallback;
      }

      if (this.hasFeaturePermission(player, permission)) {
         return true;
      }

      this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
      return false;
   }

   private String path(OfflinePlayer player, String suffix) {
      return "players." + player.getUniqueId() + "." + suffix;
   }

   private void saveHomes() {
      try {
         this.homes.save(this.homesFile);
      } catch (IOException exception) {
         this.plugin.getLogger().severe("Die Home-Daten konnten nicht gespeichert werden: " + exception.getMessage());
      }
   }

   private OfflinePlayer resolveOwner(String value) {
      try {
         return Bukkit.getOfflinePlayer(UUID.fromString(value));
      } catch (IllegalArgumentException ignored) {
         Player online = Bukkit.getPlayerExact(value);
         return (OfflinePlayer)(online == null ? Bukkit.getOfflinePlayer(value) : online);
      }
   }

   private String safePlayerName(OfflinePlayer player) {
      String name = player.getName();
      return name == null ? player.getUniqueId().toString().substring(0, 8) : name;
   }

   private String normalize(String name) {
      return name != null && VALID_NAME.matcher(name).matches() ? name.toLowerCase(Locale.ROOT) : null;
   }

   private boolean invalidName(Player player) {
      this.sendHomeText(player, "invalid-name", "&cDer Home-Name darf nur Buchstaben, Zahlen, _ und - enthalten (1-32 Zeichen).");
      return true;
   }

   private void sendHomeText(CommandSender sender, String key, String fallback) {
      this.sendHomeText(sender, key, fallback, Map.of());
   }

   private void sendHomeText(CommandSender sender, String key, String fallback, Map<String, String> values) {
      String path = "messages." + key;
      String output = this.config.getString(path, fallback);

      for (Entry<String, String> entry : values.entrySet()) {
         output = output.replace(entry.getKey(), entry.getValue());
      }

      this.send(sender, output);
   }

   private String safeCommandName(String value) {
      return value != null && value.matches("[A-Za-z0-9_-]{1,36}") ? value : "unknown";
   }

   private List<String> prefix(List<String> values, String query) {
      String lower = query.toLowerCase(Locale.ROOT);
      return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(lower)).sorted(String.CASE_INSENSITIVE_ORDER).toList();
   }

   private record HomeEntry(
      UUID ownerId, String ownerName, String homeName, String serverId, String worldName, double x, double y, double z, float yaw, float pitch
   ) {
   }

   private static final class HomeStorageException extends RuntimeException {
      private HomeStorageException(Throwable cause) {
         super(cause);
      }
   }
}
