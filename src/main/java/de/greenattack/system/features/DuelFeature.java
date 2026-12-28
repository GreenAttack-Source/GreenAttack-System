package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.scheduler.BukkitTask;

/**
 * 1v1 Duel-System in einer eigenen flachen, kreaturenfreien Tag-Welt ohne Regen.
 * Unterstützt Standard-Modus (eigene Items, Keep-Inventory AUS -> Verlierer verliert Items)
 * und Kit-Modus (Admin-Kit via /dueladmin kit set, ursprüngliches Inventar wird nach dem Duel wiederhergestellt).
 */
public final class DuelFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   public static final String USE_PERMISSION = "system.duel";
   public static final String WATCH_PERMISSION = "system.duel.watch";
   public static final String ADMIN_PERMISSION = "system.duel.admin";
   public static final String SETKIT_PERMISSION = "system.duel.admin.setkit";
   public static final String DELKIT_PERMISSION = "system.duel.admin.delkit";
   private static final int STORAGE_SIZE = 36;
   private static final int ARMOR_SIZE = 4;
   private static final int ARENA_SPACING = 512;
   private static final int ARENA_FLOOR_Y = 64;
   private static final int ARENA_WALL_HEIGHT = 12;
   private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();
   private static final Set<String> ALLOWED_COMMANDS_IN_DUEL = Set.of("duel", "msg", "r", "reply", "tell", "w", "whisper");

   private final File kitsFile;
   private final File legacyKitFile;
   private final File backupsDir;
   private volatile YamlConfiguration kitConfig = new YamlConfiguration();
   private volatile ClanStorage.DbSettings dbSettings;
   private volatile String kitTableName = "ga_duel_kits";
   private volatile BukkitTask dbSyncTask;
   private final AtomicBoolean migrationInProgress = new AtomicBoolean(false);

   // targetUuid -> pending invite
   private final Map<UUID, DuelInvite> pendingInvites = new ConcurrentHashMap<>();
   // playerUuid -> active match
   private final Map<UUID, ActiveDuel> activeDuels = new ConcurrentHashMap<>();
   // allocated arena indices
   private final Set<Integer> usedArenaIndices = ConcurrentHashMap.newKeySet();
   // players awaiting respawn handling (respawn in arena as SPECTATOR with defeat title)
   private final Map<UUID, PendingRespawn> pendingRespawns = new ConcurrentHashMap<>();
   // players in the 5-second post-duel victory/spectator phase before returning to pre-duel location
   private final Map<UUID, PostDuelState> postDuelStates = new ConcurrentHashMap<>();
   // spectators watching an active duel (/duel watch & /duel unwatch)
   private final Map<UUID, SpectatorState> activeSpectators = new ConcurrentHashMap<>();

   public DuelFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "duel");
      this.kitsFile = this.featureFile("kits.yml");
      this.legacyKitFile = this.featureFile("kit.yml");
      this.backupsDir = this.featureFile("backups");
      if (ConfigDefaults.merge(plugin, this.config, "features/duel/config.yml")) {
         this.save();
      }
      this.configureKitStorageAndLoad();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      Bukkit.getScheduler().runTask(plugin, () -> {
         if (this.isEnabled()) {
            this.ensureDuelWorld();
         }
      });
      Bukkit.getScheduler().runTaskTimer(plugin, this::tickMaintenance, 20L, 20L);
   }

   public void reloadFeature() {
      this.reload();
      if (ConfigDefaults.merge(this.plugin, this.config, "features/duel/config.yml")) {
         this.save();
      }
      this.configureKitStorageAndLoad();
      if (this.isEnabled()) {
         this.ensureDuelWorld();
      }
   }

   public void shutdownFeature() {
      this.stopDbSyncTask();
      for (SpectatorState spec : new ArrayList<>(this.activeSpectators.values())) {
         this.endSpectatingFor(spec.spectatorId, false, false);
      }
      this.activeSpectators.clear();
      for (PostDuelState state : new ArrayList<>(this.postDuelStates.values())) {
         this.completePostDuelFor(state, true);
      }
      this.postDuelStates.clear();

      Set<ActiveDuel> unique = new HashSet<>(this.activeDuels.values());
      for (ActiveDuel duel : unique) {
         this.abortDuelOnShutdown(duel);
      }
      this.activeDuels.clear();
      this.usedArenaIndices.clear();
      this.pendingInvites.clear();
      this.pendingRespawns.clear();
   }

   private void refreshPvpPlaceholder(UUID... playerIds) {
      PvpFeature pvp = this.plugin.getPvpFeature();
      if (pvp == null) {
         return;
      }
      for (UUID id : playerIds) {
         if (id != null) {
            pvp.refreshPlaceholder(id);
         }
      }
   }

   public static String resolveKitTableName(String tablePrefix) {
      String clean = tablePrefix == null ? "" : tablePrefix.trim();
      if (!clean.matches("[A-Za-z0-9_]{0,32}")) {
         clean = "ga_";
      }
      return clean + "duel_kits";
   }

   /**
    * Parst die Migrationsrichtung für Duel-Kits:
    * {@code Boolean.TRUE} = YAML (kits.yml) -> Datenbank,
    * {@code Boolean.FALSE} = Datenbank -> YAML (kits.yml),
    * {@code null} = ungültige Angabe.
    */
   public static Boolean parseMigrateDirection(String raw) {
      if (raw == null || raw.isBlank()) {
         return null;
      }
      return switch (raw.trim().toLowerCase(Locale.ROOT)) {
         case "yml-to-db", "yml2db", "yaml-to-db", "yaml2db", "to-db", "import" -> Boolean.TRUE;
         case "db-to-yml", "db2yml", "db-to-yaml", "db2yaml", "to-yml", "export" -> Boolean.FALSE;
         default -> null;
      };
   }

   // ------------------------------------------------------------------ Public hooks for PvpFeature & ClaimFeature

   public boolean isInDuel(UUID playerId) {
      return playerId != null && (this.activeDuels.containsKey(playerId) || this.postDuelStates.containsKey(playerId));
   }

   /** Striktes Flugverbot für alle aktiven Duell-Kämpfer (inkl. Admins & OPs; Zuschauer im Spectator-Modus bleiben ausgenommen). */
   public boolean isFlyBlockedFor(Player player) {
      if (player == null) {
         return false;
      }
      UUID id = player.getUniqueId();
      if (this.activeDuels.containsKey(id)) {
         return true;
      }
      return this.postDuelStates.containsKey(id) && player.getGameMode() != GameMode.SPECTATOR;
   }

   private void disableFlightImmediately(Player player) {
      if (player == null || !player.isOnline()) {
         return;
      }
      if (player.isFlying()) {
         player.setFlying(false);
         player.setFallDistance(0.0F);
      }
      if (player.getAllowFlight()) {
         player.setAllowFlight(false);
      }
   }

   public boolean isSpectatingDuel(UUID playerId) {
      return playerId != null && this.activeSpectators.containsKey(playerId);
   }

   public boolean areInSameActiveDuel(UUID a, UUID b) {
      if (a == null || b == null || a.equals(b)) {
         return false;
      }
      ActiveDuel duelA = this.activeDuels.get(a);
      return duelA != null && duelA == this.activeDuels.get(b) && duelA.fighting;
   }

   public boolean isDuelWorld(World world) {
      return world != null && world.getName().equalsIgnoreCase(this.duelWorldName());
   }

   public boolean hasSavedKit() {
      return !this.listKitIds().isEmpty();
   }

   public boolean hasSavedKit(String kitName) {
      String key = normalizeKitKey(kitName);
      return key != null && this.kitConfig != null && this.kitConfig.isConfigurationSection("kits." + key);
   }

   public List<String> listKitIds() {
      if (this.kitConfig == null) {
         return List.of();
      }
      ConfigurationSection sec = this.kitConfig.getConfigurationSection("kits");
      if (sec == null) {
         return List.of();
      }
      List<String> keys = new ArrayList<>(sec.getKeys(false));
      keys.sort(String.CASE_INSENSITIVE_ORDER);
      return keys;
   }

   public String kitDisplayName(String kitKey) {
      if (kitKey == null || this.kitConfig == null) {
         return "Kit";
      }
      return this.kitConfig.getString("kits." + kitKey + ".display-name", kitKey);
   }

   public static String normalizeKitKey(String raw) {
      if (raw == null) {
         return null;
      }
      String trimmed = raw.trim();
      if (trimmed.isEmpty() || trimmed.length() > 32 || !trimmed.matches("[A-Za-z0-9_-]+")) {
         return null;
      }
      return trimmed.toLowerCase(Locale.ROOT);
   }

   public static boolean shouldKeepInventoryOnDuelDeath(DuelMode mode) {
      return mode == DuelMode.KIT;
   }

   public static boolean shouldAllowDuelPvpOverride(boolean inSameActiveDuel) {
      return inSameActiveDuel;
   }

   public static boolean shouldEnterPostDuelSpectator(boolean loserDisconnected, boolean loserOnline, boolean viaDeathEvent) {
      return !loserDisconnected && (loserOnline || viaDeathEvent);
   }

   public static String formatDuelResultMessage(String template, String winnerName, String loserName) {
      return (template == null ? "" : template)
         .replace("%winner%", winnerName == null ? "" : winnerName)
         .replace("%loser%", loserName == null ? "" : loserName);
   }

   public static String formatDuelMatchKey(String player1Name, String player2Name) {
      String p1 = player1Name == null ? "Spieler1" : player1Name.trim();
      String p2 = player2Name == null ? "Spieler2" : player2Name.trim();
      return p1 + "-vs-" + p2;
   }

   public static boolean matchesDuelQuery(String rawQuery, String player1Name, String player2Name) {
      if (rawQuery == null || rawQuery.isBlank() || player1Name == null || player2Name == null) {
         return false;
      }
      String query = rawQuery.trim().toLowerCase(Locale.ROOT);
      String p1 = player1Name.trim().toLowerCase(Locale.ROOT);
      String p2 = player2Name.trim().toLowerCase(Locale.ROOT);
      if (query.equals(p1) || query.equals(p2)) {
         return true;
      }
      String normalized = query
         .replaceAll("\\s*[-_]?\\s*(?:vs\\.?|gegen)\\s*[-_]?\\s*", "-")
         .replaceAll("\\s+", "-");
      return normalized.equals(p1 + "-" + p2) || normalized.equals(p2 + "-" + p1);
   }

   // ------------------------------------------------------------------ Commands

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Duel-System ist derzeit deaktiviert.");
         return true;
      }
      if (command.getName().equalsIgnoreCase("dueladmin")) {
         return this.handleAdminCommand(sender, args);
      }
      return this.handlePlayerCommand(sender, args);
   }

   private boolean handleAdminCommand(CommandSender sender, String[] args) {
      String adminPerm = this.config.getString("permissions.admin", ADMIN_PERMISSION);
      String setKitPerm = this.config.getString("permissions.setkit", SETKIT_PERMISSION);
      String delKitPerm = this.config.getString("permissions.delkit", DELKIT_PERMISSION);

      boolean canAdmin = this.hasFeaturePermission(sender, adminPerm);
      boolean canSetKit = canAdmin || this.hasFeaturePermission(sender, setKitPerm);
      boolean canDelKit = canAdmin || this.hasFeaturePermission(sender, delKitPerm);

      if (!canAdmin && !canSetKit && !canDelKit) {
         this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
         return true;
      }
      if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
         if (!canAdmin) {
            this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
            return true;
         }
         this.reloadFeature();
         this.sendPath(sender, "messages.reloaded", "&aDuel-Konfiguration wurde neu geladen.");
         return true;
      }
      if (args.length >= 1 && args[0].equalsIgnoreCase("setkit")) {
         if (!canSetKit) {
            this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
            return true;
         }
         if (!(sender instanceof Player player)) {
            this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
            return true;
         }
         if (args.length != 2) {
            this.send(player, "&7Verwendung: &f/dueladmin setkit <Kitname>");
            return true;
         }
         this.saveKitFromPlayer(player, args[1]);
         return true;
      }
      if (args.length >= 1 && args[0].equalsIgnoreCase("delkit")) {
         if (!canDelKit) {
            this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
            return true;
         }
         if (args.length != 2) {
            this.send(sender, "&7Verwendung: &f/dueladmin delkit <Kitname>");
            return true;
         }
         this.deleteKitByName(sender, args[1]);
         return true;
      }
      if (args.length >= 1 && (args[0].equalsIgnoreCase("migrate") || args[0].equalsIgnoreCase("import") || args[0].equalsIgnoreCase("export"))) {
         if (!canAdmin) {
            this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
            return true;
         }
         Boolean ymlToDb;
         boolean replace = false;
         if (args[0].equalsIgnoreCase("import")) {
            ymlToDb = Boolean.TRUE;
            if (args.length == 2 && (args[1].equalsIgnoreCase("replace") || args[1].equalsIgnoreCase("ersetzen"))) {
               replace = true;
            } else if (args.length > 1) {
               this.sendPath(sender, "messages.migrate-usage", "&7Verwendung: &f/dueladmin migrate <yml-to-db|db-to-yml> [replace]");
               return true;
            }
         } else if (args[0].equalsIgnoreCase("export")) {
            ymlToDb = Boolean.FALSE;
            if (args.length > 1) {
               this.sendPath(sender, "messages.migrate-usage", "&7Verwendung: &f/dueladmin migrate <yml-to-db|db-to-yml> [replace]");
               return true;
            }
         } else {
            if (args.length < 2 || args.length > 3) {
               this.sendPath(sender, "messages.migrate-usage", "&7Verwendung: &f/dueladmin migrate <yml-to-db|db-to-yml> [replace]");
               return true;
            }
            ymlToDb = parseMigrateDirection(args[1]);
            if (ymlToDb == null) {
               this.sendPath(sender, "messages.migrate-usage", "&7Verwendung: &f/dueladmin migrate <yml-to-db|db-to-yml> [replace]");
               return true;
            }
            if (args.length == 3) {
               if (Boolean.TRUE.equals(ymlToDb) && (args[2].equalsIgnoreCase("replace") || args[2].equalsIgnoreCase("ersetzen"))) {
                  replace = true;
               } else {
                  this.sendPath(sender, "messages.migrate-usage", "&7Verwendung: &f/dueladmin migrate <yml-to-db|db-to-yml> [replace]");
                  return true;
               }
            }
         }
         if (Boolean.TRUE.equals(ymlToDb)) {
            this.migrateKitsYamlToDatabase(sender, replace);
         } else {
            this.migrateKitsDatabaseToYaml(sender);
         }
         return true;
      }
      this.sendPath(sender, "messages.admin-usage", "&7Verwendung: &f/dueladmin <setkit <Kitname> | delkit <Kitname> | migrate <yml-to-db|db-to-yml> [replace] | reload>");
      return true;
   }

   private boolean handlePlayerCommand(CommandSender sender, String[] args) {
      if (!(sender instanceof Player player)) {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }
      if (args.length >= 1) {
         String sub = args[0].toLowerCase(Locale.ROOT);
         if (sub.equals("watch") || sub.equals("zuschauen") || sub.equals("spectate")) {
            String watchPerm = this.config.getString("permissions.watch", WATCH_PERMISSION);
            if (!this.hasFeaturePermission(player, watchPerm) && !this.hasFeaturePermission(player, this.config.getString("permissions.admin", ADMIN_PERMISSION))) {
               this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
               return true;
            }
            String query = args.length >= 2 ? String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)).trim() : "";
            this.handleWatch(player, query);
            return true;
         }
         if (sub.equals("unwatch") || sub.equals("verlassen")) {
            String watchPerm = this.config.getString("permissions.watch", WATCH_PERMISSION);
            if (!this.isSpectatingDuel(player.getUniqueId())
               && !this.hasFeaturePermission(player, watchPerm)
               && !this.hasFeaturePermission(player, this.config.getString("permissions.admin", ADMIN_PERMISSION))) {
               this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
               return true;
            }
            this.handleUnwatch(player);
            return true;
         }
      }

      if (!this.hasFeaturePermission(sender, this.config.getString("permissions.use", USE_PERMISSION))) {
         this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
         return true;
      }
      if (args.length == 0) {
         this.sendPath(player, "messages.usage", "&7Verwendung: &f/duel <Spieler> &7oder &f/duel <accept|deny|leave|watch|unwatch>");
         return true;
      }

      String sub = args[0].toLowerCase(Locale.ROOT);
      if (sub.equals("accept") || sub.equals("annehmen")) {
         if (this.isSpectatingDuel(player.getUniqueId())) {
            this.sendPath(player, "messages.watch-leave-first", "&cVerlasse zuerst den Zuschauer-Modus mit &e/duel unwatch&c.");
            return true;
         }
         this.handleAccept(player, args.length >= 2 ? args[1] : null);
         return true;
      }
      if (sub.equals("deny") || sub.equals("ablehnen")) {
         this.handleDeny(player, args.length >= 2 ? args[1] : null);
         return true;
      }
      if (sub.equals("leave") || sub.equals("aufgeben") || sub.equals("quit")) {
         this.handleForfeit(player);
         return true;
      }

      if (args.length != 1) {
         this.sendPath(player, "messages.usage", "&7Verwendung: &f/duel <Spieler> &7oder &f/duel <accept|deny|leave|watch|unwatch>");
         return true;
      }

      if (this.isSpectatingDuel(player.getUniqueId())) {
         this.sendPath(player, "messages.watch-leave-first", "&cVerlasse zuerst den Zuschauer-Modus mit &e/duel unwatch&c.");
         return true;
      }
      if (this.isInDuel(player.getUniqueId())) {
         this.sendPath(player, "messages.already-in-duel", "&cDu befindest dich bereits in einem aktiven Duel.");
         return true;
      }

      Player target = Bukkit.getPlayerExact(args[0]);
      if (target == null || !target.isOnline() || !player.canSee(target)) {
         this.send(player, this.text("messages.player-not-found", "&cSpieler &e%player% &cist nicht online.").replace("%player%", args[0]));
         return true;
      }
      if (target.getUniqueId().equals(player.getUniqueId())) {
         this.sendPath(player, "messages.cannot-duel-self", "&cDu kannst dich nicht selbst zu einem Duel herausfordern.");
         return true;
      }
      if (this.isInDuel(target.getUniqueId())) {
         this.send(player, this.text("messages.target-in-duel", "&e%player% &cbefindet sich bereits in einem aktiven Duel.").replace("%player%", target.getName()));
         return true;
      }

      this.openModeSelectionGui(player, target);
      return true;
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      if (command.getName().equalsIgnoreCase("dueladmin")) {
         String adminPerm = this.config.getString("permissions.admin", ADMIN_PERMISSION);
         String setKitPerm = this.config.getString("permissions.setkit", SETKIT_PERMISSION);
         String delKitPerm = this.config.getString("permissions.delkit", DELKIT_PERMISSION);
         boolean canAdmin = this.hasFeaturePermission(sender, adminPerm);
         boolean canSetKit = canAdmin || this.hasFeaturePermission(sender, setKitPerm);
         boolean canDelKit = canAdmin || this.hasFeaturePermission(sender, delKitPerm);
         if (!canAdmin && !canSetKit && !canDelKit) {
            return List.of();
         }
         if (args.length == 1) {
            List<String> subs = new ArrayList<>();
            if (canSetKit) subs.add("setkit");
            if (canDelKit) subs.add("delkit");
            if (canAdmin) {
               subs.add("migrate");
               subs.add("import");
               subs.add("export");
               subs.add("reload");
            }
            return filterPrefix(subs, args[0]);
         }
         if (args.length == 2 && args[0].equalsIgnoreCase("delkit") && canDelKit) {
            List<String> names = new ArrayList<>();
            for (String key : this.listKitIds()) {
               names.add(this.kitDisplayName(key));
            }
            return filterPrefix(names, args[1]);
         }
         if (args.length == 2 && args[0].equalsIgnoreCase("migrate") && canAdmin) {
            return filterPrefix(List.of("yml-to-db", "db-to-yml"), args[1]);
         }
         if (args.length == 2 && args[0].equalsIgnoreCase("import") && canAdmin) {
            return filterPrefix(List.of("replace"), args[1]);
         }
         if (args.length == 3 && args[0].equalsIgnoreCase("migrate") && canAdmin && Boolean.TRUE.equals(parseMigrateDirection(args[1]))) {
            return filterPrefix(List.of("replace"), args[2]);
         }
         return List.of();
      }
      boolean canUse = this.hasFeaturePermission(sender, this.config.getString("permissions.use", USE_PERMISSION));
      boolean canWatch = this.hasFeaturePermission(sender, this.config.getString("permissions.watch", WATCH_PERMISSION))
         || this.hasFeaturePermission(sender, this.config.getString("permissions.admin", ADMIN_PERMISSION));
      if (!canUse && !canWatch) {
         return List.of();
      }
      if (args.length == 1) {
         List<String> options = new ArrayList<>();
         if (canUse) {
            options.addAll(List.of("accept", "deny", "leave"));
         }
         if (canWatch) {
            options.add("watch");
            options.add("unwatch");
         }
         if (canUse) {
            for (Player online : Bukkit.getOnlinePlayers()) {
               if (!(sender instanceof Player p) || (!p.equals(online) && p.canSee(online))) {
                  options.add(online.getName());
               }
            }
         }
         return filterPrefix(options, args[0]);
      }
      if (args.length == 2 && args[0].equalsIgnoreCase("watch") && canWatch) {
         List<String> matches = new ArrayList<>();
         for (ActiveDuel duel : this.listActiveDuelsUnique()) {
            matches.add(formatDuelMatchKey(duel.snapshot1.playerName, duel.snapshot2.playerName));
         }
         return filterPrefix(matches, args[1]);
      }
      return List.of();
   }

   private static List<String> filterPrefix(List<String> options, String partial) {
      String lower = partial == null ? "" : partial.toLowerCase(Locale.ROOT);
      return options.stream().filter(opt -> opt.toLowerCase(Locale.ROOT).startsWith(lower)).toList();
   }

   // ------------------------------------------------------------------ Mode Selection GUI

   private void openModeSelectionGui(Player challenger, Player target) {
      DuelGuiHolder holder = new DuelGuiHolder(target.getUniqueId(), target.getName());
      Inventory inv = Bukkit.createInventory(holder, 27, color("&8Duel gegen &e" + target.getName()));
      holder.inventory = inv;

      ItemStack filler = createItem(Material.GRAY_STAINED_GLASS_PANE, "&7 ", List.of());
      for (int i = 0; i < 27; i++) {
         inv.setItem(i, filler);
      }

      inv.setItem(11, createItem(
         Material.DIAMOND_SWORD,
         "&c&lStandard-Duel &7(Eigene Items)",
         List.of(
            "&7Du kämpfst mit deinen aktuell",
            "&7gefarmten Items & Rüstung.",
            "",
            "&a✔ Keep-Inventory: JA &8(wählbar)",
            "&c⚠ Keep-Inventory: NEIN &8(wählbar)",
            "&7Shulker-Kisten können platziert",
            "&7& geöffnet werden!",
            "",
            "&eKlicke zur Auswahl"
         )
      ));

      List<String> kits = this.listKitIds();
      boolean kitReady = !kits.isEmpty();
      inv.setItem(15, createItem(
         kitReady ? Material.NETHERITE_CHESTPLATE : Material.BARRIER,
         kitReady ? "&a&lKit-Duel &7(" + kits.size() + (kits.size() == 1 ? " Kit" : " Kits") + ")" : "&c&lKit-Duel &7(Nicht eingerichtet)",
         kitReady
            ? List.of(
               "&7Beide Spieler erhalten ein",
               "&7gespeichertes Server-Duel-Kit.",
               "",
               "&a✔ Deine eigenen Items bleiben sicher!",
               "&7Nach dem Duel bekommst du alles zurück.",
               "",
               kits.size() == 1
                  ? "&eKlicke zum Herausfordern &7(" + this.kitDisplayName(kits.getFirst()) + ")"
                  : "&eKlicke zur Kit-Auswahl"
            )
            : List.of(
               "&cNoch kein Duel-Kit gespeichert.",
               "&7Ein Admin muss zuerst",
               "&e/dueladmin setkit <Kitname> &7ausführen."
            )
      ));

      inv.setItem(22, createItem(Material.RED_STAINED_GLASS_PANE, "&cAbbrechen", List.of("&7Schließt dieses Menü.")));
      challenger.openInventory(inv);
   }

   private void openStandardModeSelectionGui(Player challenger, UUID targetUuid, String targetName) {
      DuelStandardGuiHolder holder = new DuelStandardGuiHolder(targetUuid, targetName);
      Inventory inv = Bukkit.createInventory(holder, 27, color("&8Standard-Duel &8» &e" + targetName));
      holder.inventory = inv;

      ItemStack filler = createItem(Material.GRAY_STAINED_GLASS_PANE, "&7 ", List.of());
      for (int i = 0; i < 27; i++) {
         inv.setItem(i, filler);
      }

      inv.setItem(11, createItem(
         Material.TOTEM_OF_UNDYING,
         "&a&lKeep-Inventory: JA",
         List.of(
            "&7Kämpfe mit deinen eigenen Items,",
            "&7aber &aohne Verlustrisiko&7!",
            "",
            "&a✔ Beide bekommen nach dem Kampf",
            "&a  ihre eigenen Items komplett zurück",
            "&7  (genau wie im Kit-Modus).",
            "&7✔ Shulker-Kisten platzier- & öffenbar",
            "&7✔ Arena wird danach sauber gecleart",
            "",
            "&eKlicke zum Herausfordern"
         )
      ));

      inv.setItem(15, createItem(
         Material.NETHERITE_SWORD,
         "&c&lKeep-Inventory: NEIN",
         List.of(
            "&7Echter Risiko-Kampf mit eigenen Items!",
            "",
            "&c⚠ Der Verlierer verliert seine Items!",
            "&7Der Gewinner kann den Loot einsammeln.",
            "&7✔ Shulker-Kisten platzier- & öffenbar",
            "&7✔ Arena wird danach sauber gecleart",
            "",
            "&eKlicke zum Herausfordern"
         )
      ));

      inv.setItem(22, createItem(Material.ARROW, "&e← Zurück", List.of("&7Zurück zur Modus-Auswahl.")));
      challenger.openInventory(inv);
   }

   private void openKitSelectionGui(Player challenger, UUID targetUuid, String targetName) {
      List<String> kits = this.listKitIds();
      if (kits.isEmpty()) {
         this.sendPath(challenger, "messages.kit-not-set", "&cEs wurde noch kein Duel-Kit gespeichert. Ein Admin muss zuerst &e/dueladmin setkit <Kitname> &causführen.");
         challenger.closeInventory();
         return;
      }
      int rows = kits.size() <= 7 ? 3 : (kits.size() <= 14 ? 4 : 5);
      int size = rows * 9;
      DuelKitGuiHolder holder = new DuelKitGuiHolder(targetUuid, targetName);
      Inventory inv = Bukkit.createInventory(holder, size, color("&8Duel-Kit wählen &8» &e" + targetName));
      holder.inventory = inv;

      ItemStack filler = createItem(Material.GRAY_STAINED_GLASS_PANE, "&7 ", List.of());
      for (int i = 0; i < size; i++) {
         inv.setItem(i, filler);
      }

      int idx = 0;
      for (int row = 1; row < rows - 1 && idx < kits.size(); row++) {
         for (int col = 1; col <= 7 && idx < kits.size(); col++) {
            int slot = row * 9 + col;
            String kitKey = kits.get(idx++);
            String display = this.kitDisplayName(kitKey);
            Material icon = this.kitIcon(kitKey);
            int itemCount = this.countKitItems(kitKey);
            holder.kitsBySlot.put(slot, kitKey);
            inv.setItem(slot, createItem(
               icon,
               "&a&l" + display,
               List.of(
                  "&7Enthaltene Items: &e" + itemCount,
                  "&a✔ Eigene Items bleiben sicher!",
                  "",
                  "&eKlicke zum Herausfordern"
               )
            ));
         }
      }

      int backSlot = size - 5;
      holder.backSlot = backSlot;
      inv.setItem(backSlot, createItem(Material.ARROW, "&e← Zurück", List.of("&7Zurück zur Modus-Auswahl.")));
      challenger.openInventory(inv);
   }

   @EventHandler
   public void onGuiClick(InventoryClickEvent event) {
      Inventory top = event.getView().getTopInventory();
      if (top.getHolder() instanceof DuelStandardGuiHolder stdHolder) {
         event.setCancelled(true);
         if (!(event.getWhoClicked() instanceof Player challenger) || event.getClickedInventory() != top) {
            return;
         }
         int slot = event.getRawSlot();
         if (slot == 22) {
            Player target = Bukkit.getPlayer(stdHolder.targetUuid);
            if (target != null && target.isOnline()) {
               this.openModeSelectionGui(challenger, target);
            } else {
               challenger.closeInventory();
            }
            return;
         }
         if (slot != 11 && slot != 15) {
            return;
         }
         challenger.closeInventory();
         Player target = Bukkit.getPlayer(stdHolder.targetUuid);
         if (target == null || !target.isOnline()) {
            this.send(challenger, this.text("messages.player-not-found", "&cSpieler &e%player% &cist nicht online.").replace("%player%", stdHolder.targetName));
            return;
         }
         if (this.isInDuel(challenger.getUniqueId()) || this.isInDuel(target.getUniqueId())) {
            this.sendPath(challenger, "messages.already-in-duel", "&cEiner der Spieler befindet sich bereits in einem aktiven Duel.");
            return;
         }
         DuelMode chosen = slot == 11 ? DuelMode.STANDARD_KEEP : DuelMode.STANDARD;
         this.sendInvite(challenger, target, chosen, null);
         return;
      }

      if (top.getHolder() instanceof DuelKitGuiHolder kitHolder) {
         event.setCancelled(true);
         if (!(event.getWhoClicked() instanceof Player challenger) || event.getClickedInventory() != top) {
            return;
         }
         int slot = event.getRawSlot();
         if (slot == kitHolder.backSlot) {
            Player target = Bukkit.getPlayer(kitHolder.targetUuid);
            if (target != null && target.isOnline()) {
               this.openModeSelectionGui(challenger, target);
            } else {
               challenger.closeInventory();
            }
            return;
         }
         String kitKey = kitHolder.kitsBySlot.get(slot);
         if (kitKey == null) {
            return;
         }
         challenger.closeInventory();
         Player target = Bukkit.getPlayer(kitHolder.targetUuid);
         if (target == null || !target.isOnline()) {
            this.send(challenger, this.text("messages.player-not-found", "&cSpieler &e%player% &cist nicht online.").replace("%player%", kitHolder.targetName));
            return;
         }
         if (!this.hasSavedKit(kitKey)) {
            this.sendPath(challenger, "messages.kit-not-set", "&cDieses Duel-Kit existiert nicht mehr.");
            return;
         }
         if (this.isInDuel(challenger.getUniqueId()) || this.isInDuel(target.getUniqueId())) {
            this.sendPath(challenger, "messages.already-in-duel", "&cEiner der Spieler befindet sich bereits in einem aktiven Duel.");
            return;
         }
         this.sendInvite(challenger, target, DuelMode.KIT, kitKey);
         return;
      }

      if (!(top.getHolder() instanceof DuelGuiHolder holder)) {
         return;
      }
      event.setCancelled(true);
      if (!(event.getWhoClicked() instanceof Player challenger) || event.getClickedInventory() != top) {
         return;
      }
      int slot = event.getRawSlot();
      if (slot == 22) {
         challenger.closeInventory();
         return;
      }
      if (slot == 11) {
         this.openStandardModeSelectionGui(challenger, holder.targetUuid, holder.targetName);
         return;
      }
      if (slot == 15) {
         List<String> kits = this.listKitIds();
         if (kits.isEmpty()) {
            this.sendPath(challenger, "messages.kit-not-set", "&cEs wurde noch kein Duel-Kit gespeichert. Ein Admin muss zuerst &e/dueladmin setkit <Kitname> &causführen.");
            challenger.closeInventory();
            return;
         }
         if (kits.size() == 1) {
            challenger.closeInventory();
            Player target = Bukkit.getPlayer(holder.targetUuid);
            if (target == null || !target.isOnline()) {
               this.send(challenger, this.text("messages.player-not-found", "&cSpieler &e%player% &cist nicht online.").replace("%player%", holder.targetName));
               return;
            }
            if (this.isInDuel(challenger.getUniqueId()) || this.isInDuel(target.getUniqueId())) {
               this.sendPath(challenger, "messages.already-in-duel", "&cEiner der Spieler befindet sich bereits in einem aktiven Duel.");
               return;
            }
            this.sendInvite(challenger, target, DuelMode.KIT, kits.getFirst());
         } else {
            this.openKitSelectionGui(challenger, holder.targetUuid, holder.targetName);
         }
      }
   }

   @EventHandler
   public void onGuiDrag(InventoryDragEvent event) {
      InventoryHolder holder = event.getView().getTopInventory().getHolder();
      if (holder instanceof DuelGuiHolder || holder instanceof DuelKitGuiHolder || holder instanceof DuelStandardGuiHolder) {
         event.setCancelled(true);
      }
   }

   // ------------------------------------------------------------------ Invites

   private void sendInvite(Player challenger, Player target, DuelMode mode, String kitKey) {
      long timeoutSec = Math.max(10L, this.config.getLong("invite-timeout-seconds", 60L));
      DuelInvite invite = new DuelInvite(
         challenger.getUniqueId(),
         challenger.getName(),
         target.getUniqueId(),
         target.getName(),
         mode,
         kitKey,
         System.currentTimeMillis() + timeoutSec * 1000L
      );
      this.pendingInvites.put(target.getUniqueId(), invite);

      String modeLabel = mode == DuelMode.KIT && kitKey != null
         ? "Kit: " + this.kitDisplayName(kitKey)
         : mode.displayName;

      this.send(
         challenger,
         this.text("messages.invite-sent", "&aDuel-Anfrage (&e%mode%&a) an &e%player% &agesendet.")
            .replace("%mode%", modeLabel)
            .replace("%player%", target.getName())
      );

      String modeWarning;
      if (mode == DuelMode.STANDARD) {
         modeWarning = "&cStandard-PvP (Eigene Items — &c&lKeep-Inventory: NEIN / Items verlieren!&c)";
      } else if (mode == DuelMode.STANDARD_KEEP) {
         modeWarning = "&aStandard-PvP (Eigene Items — &a&lKeep-Inventory: JA &7— Items bleiben sicher!&a)";
      } else {
         modeWarning = "&aKit-Modus &e(" + this.kitDisplayName(kitKey) + ") &7— eigene Items bleiben sicher";
      }
      this.send(target, "&e" + challenger.getName() + " &7fordert dich zu einem Duel heraus! Modus: " + modeWarning);

      Component prefixComp = LEGACY.deserialize(this.prefix());
      Component acceptBtn = LEGACY.deserialize(color("&a&l[Annehmen]"))
         .clickEvent(ClickEvent.runCommand("/duel accept " + challenger.getName()))
         .hoverEvent(HoverEvent.showText(LEGACY.deserialize(color("&aKlicke, um das Duel anzunehmen"))));
      Component sep = LEGACY.deserialize(color(" &8| "));
      Component denyBtn = LEGACY.deserialize(color("&c&l[Ablehnen]"))
         .clickEvent(ClickEvent.runCommand("/duel deny " + challenger.getName()))
         .hoverEvent(HoverEvent.showText(LEGACY.deserialize(color("&cKlicke, um das Duel abzulehnen"))));
      target.sendMessage(prefixComp.append(acceptBtn).append(sep).append(denyBtn));
   }

   private void handleAccept(Player target, String expectedChallenger) {
      DuelInvite invite = this.pendingInvites.get(target.getUniqueId());
      if (invite == null || System.currentTimeMillis() > invite.expiresAt) {
         this.pendingInvites.remove(target.getUniqueId());
         this.sendPath(target, "messages.no-pending-invite", "&cDu hast keine offene Duel-Anfrage.");
         return;
      }
      if (expectedChallenger != null && !invite.challengerName.equalsIgnoreCase(expectedChallenger)) {
         this.sendPath(target, "messages.no-pending-invite", "&cDu hast keine offene Duel-Anfrage von diesem Spieler.");
         return;
      }
      this.pendingInvites.remove(target.getUniqueId());
      Player challenger = Bukkit.getPlayer(invite.challengerUuid);
      if (challenger == null || !challenger.isOnline()) {
         this.send(target, this.text("messages.player-not-found", "&cSpieler &e%player% &cist nicht online.").replace("%player%", invite.challengerName));
         return;
      }
      if (this.isInDuel(challenger.getUniqueId()) || this.isInDuel(target.getUniqueId())) {
         this.sendPath(target, "messages.already-in-duel", "&cEiner der Spieler befindet sich bereits in einem aktiven Duel.");
         return;
      }
      if (invite.mode == DuelMode.KIT && !this.hasSavedKit(invite.kitKey)) {
         this.sendPath(target, "messages.kit-not-set", "&cDieses Duel-Kit existiert nicht mehr.");
         return;
      }
      this.startDuel(challenger, target, invite.mode, invite.kitKey);
   }

   private void handleDeny(Player target, String expectedChallenger) {
      DuelInvite invite = this.pendingInvites.get(target.getUniqueId());
      if (invite == null || (expectedChallenger != null && !invite.challengerName.equalsIgnoreCase(expectedChallenger))) {
         this.sendPath(target, "messages.no-pending-invite", "&cDu hast keine offene Duel-Anfrage.");
         return;
      }
      this.pendingInvites.remove(target.getUniqueId());
      this.send(target, this.text("messages.invite-denied-target", "&eDu hast die Duel-Anfrage von &f%player% &eabgelehnt.").replace("%player%", invite.challengerName));
      Player challenger = Bukkit.getPlayer(invite.challengerUuid);
      if (challenger != null && challenger.isOnline()) {
         this.send(challenger, this.text("messages.invite-denied-challenger", "&c%player% &chat deine Duel-Anfrage abgelehnt.").replace("%player%", target.getName()));
      }
   }

   private void handleForfeit(Player quitter) {
      ActiveDuel duel = this.activeDuels.get(quitter.getUniqueId());
      if (duel == null) {
         this.sendPath(quitter, "messages.not-in-duel", "&cDu befindest dich aktuell in keinem Duel.");
         return;
      }
      UUID winnerId = duel.opponentOf(quitter.getUniqueId());
      this.finishDuel(duel, winnerId, quitter.getUniqueId(), true, false, false);
   }

   // ------------------------------------------------------------------ Spectator Mode (/duel watch & /duel unwatch)

   private List<ActiveDuel> listActiveDuelsUnique() {
      Set<ActiveDuel> unique = new java.util.LinkedHashSet<>(this.activeDuels.values());
      unique.removeIf(d -> d == null || d.finished);
      return new ArrayList<>(unique);
   }

   private ActiveDuel findActiveDuelByQuery(String query) {
      for (ActiveDuel duel : this.listActiveDuelsUnique()) {
         if (matchesDuelQuery(query, duel.snapshot1.playerName, duel.snapshot2.playerName)) {
            return duel;
         }
      }
      return null;
   }

   private void handleWatch(Player spectator, String rawQuery) {
      if (this.isInDuel(spectator.getUniqueId())) {
         this.sendPath(spectator, "messages.watch-already-in-duel", "&cDu kannst während deines eigenen Duels nicht zuschauen.");
         return;
      }
      List<ActiveDuel> running = this.listActiveDuelsUnique();
      if (running.isEmpty()) {
         this.sendPath(spectator, "messages.watch-no-active", "&7Aktuell läuft kein aktives Duell zum Zuschauen.");
         return;
      }
      if (rawQuery == null || rawQuery.isBlank()) {
         this.send(spectator, "&aLaufende Duelle &7(klicke zum Zuschauen):");
         for (ActiveDuel duel : running) {
            String key = formatDuelMatchKey(duel.snapshot1.playerName, duel.snapshot2.playerName);
            Component line = LEGACY.deserialize(color(this.rawPrefix() + "&e" + duel.snapshot1.playerName + " &7vs &e" + duel.snapshot2.playerName + " "))
               .append(
                  LEGACY.deserialize(color("&b&l[Zuschauen]"))
                     .clickEvent(ClickEvent.runCommand("/duel watch " + key))
                     .hoverEvent(HoverEvent.showText(LEGACY.deserialize(color("&aKlicke: &f/duel watch " + key))))
               );
            spectator.sendMessage(line);
         }
         return;
      }

      ActiveDuel targetDuel = this.findActiveDuelByQuery(rawQuery);
      if (targetDuel == null) {
         this.send(
            spectator,
            this.text("messages.watch-not-found", "&cKein aktives Duell für &e%query% &cgefunden.").replace("%query%", rawQuery)
         );
         return;
      }

      World duelWorld = this.ensureDuelWorld();
      if (duelWorld == null) {
         this.send(spectator, "&cDie Duel-Welt konnte nicht geladen werden.");
         return;
      }

      SpectatorState existing = this.activeSpectators.get(spectator.getUniqueId());
      PlayerSnapshot preWatchSnap = existing != null ? existing.snapshot : PlayerSnapshot.capture(spectator);
      if (existing == null) {
         this.saveReturnOnlyBackup(spectator.getUniqueId(), preWatchSnap);
      }

      SpectatorState state = new SpectatorState(spectator.getUniqueId(), targetDuel, preWatchSnap);
      this.activeSpectators.put(spectator.getUniqueId(), state);

      Location center = new Location(duelWorld, targetDuel.centerX + 0.5, ARENA_FLOOR_Y + 4.0, targetDuel.centerZ + 0.5, 0.0F, 25.0F);
      spectator.closeInventory();
      if (spectator.getGameMode() == GameMode.SPECTATOR) {
         spectator.setSpectatorTarget(null);
      }
      spectator.setGameMode(GameMode.SPECTATOR);
      spectator.teleport(center);

      String startedMsg = this.text(
         "messages.watch-started",
         "&aDu schaust jetzt dem Duell &e%player1% &7vs &e%player2% &aim Spectator-Modus zu. Verlassen mit &f/duel unwatch&a."
      )
         .replace("%player1%", targetDuel.snapshot1.playerName)
         .replace("%player2%", targetDuel.snapshot2.playerName);
      Component msg = LEGACY.deserialize(color(this.rawPrefix() + startedMsg + " "))
         .append(
            LEGACY.deserialize(color("&c&l[Verlassen]"))
               .clickEvent(ClickEvent.runCommand("/duel unwatch"))
               .hoverEvent(HoverEvent.showText(LEGACY.deserialize(color("&cKlicke: &f/duel unwatch"))))
         );
      spectator.sendMessage(msg);
   }

   private void handleUnwatch(Player spectator) {
      if (!this.endSpectatingFor(spectator.getUniqueId(), true, false)) {
         this.sendPath(spectator, "messages.not-watching", "&cDu schaust aktuell keinem Duell zu.");
      }
   }

   private boolean endSpectatingFor(UUID spectatorId, boolean notifyLeft, boolean notifyDuelEnded) {
      SpectatorState state = this.activeSpectators.remove(spectatorId);
      if (state == null) {
         return false;
      }
      Player spectator = Bukkit.getPlayer(spectatorId);
      if (spectator != null && spectator.isOnline()) {
         if (spectator.getGameMode() == GameMode.SPECTATOR) {
            spectator.setSpectatorTarget(null);
         }
         this.restoreBasicStateAndTeleport(spectator, state.snapshot);
         this.deleteBackup(spectatorId);
         if (notifyDuelEnded) {
            this.sendPath(spectator, "messages.watch-duel-ended", "&7Das beobachtete Duell ist beendet. Du wurdest zurückteleportiert.");
         } else if (notifyLeft) {
            this.sendPath(spectator, "messages.watch-ended", "&7Du hast den Zuschauer-Modus verlassen und wurdest zurückteleportiert.");
         }
      } else {
         this.saveReturnOnlyBackup(spectatorId, state.snapshot);
      }
      return true;
   }

   private void endSpectatorsForDuel(ActiveDuel duel, boolean notifyDuelEnded) {
      if (duel == null) {
         return;
      }
      for (SpectatorState state : new ArrayList<>(this.activeSpectators.values())) {
         if (state.duel == duel) {
            this.endSpectatingFor(state.spectatorId, false, notifyDuelEnded);
         }
      }
   }

   // ------------------------------------------------------------------ Duel Lifecycle & Flat Arena World

   private String duelWorldName() {
      String configured = this.config.getString("world-name", "duel_arena");
      return (configured == null || configured.isBlank()) ? "duel_arena" : configured.trim();
   }

   private World ensureDuelWorld() {
      String name = this.duelWorldName();
      World world = Bukkit.getWorld(name);
      if (world == null) {
         WorldCreator creator = new WorldCreator(name);
         creator.environment(World.Environment.NORMAL);
         creator.type(WorldType.FLAT);
         creator.generateStructures(false);
         creator.generator(new DuelFlatChunkGenerator());
         world = creator.createWorld();
      }
      if (world != null) {
         applyDuelWorldRules(world);
      }
      return world;
   }

   private static void applyDuelWorldRules(World world) {
      world.setTime(6000L);
      world.setStorm(false);
      world.setThundering(false);
      world.setWeatherDuration(Integer.MAX_VALUE);
      world.setClearWeatherDuration(Integer.MAX_VALUE);
      world.setPVP(true);
      world.setSpawnFlags(false, false);
      setBoolGameRule(world, false, "doDaylightCycle", "advance_time");
      setBoolGameRule(world, false, "doWeatherCycle", "advance_weather");
      setBoolGameRule(world, false, "doMobSpawning", "spawn_mobs");
      setBoolGameRule(world, false, "doFireTick", "fire_spread_radius_around_player");
      setBoolGameRule(world, false, "mobGriefing", "mob_griefing");
      setBoolGameRule(world, false, "announceAdvancements", "show_advancement_messages");
      setBoolGameRule(world, false, "keepInventory", "keep_inventory");
      setBoolGameRule(world, true, "doImmediateRespawn", "immediate_respawn");
      for (Entity entity : world.getEntities()) {
         if (!(entity instanceof Player) && !(entity instanceof Item)) {
            entity.remove();
         }
      }
   }

   @SuppressWarnings({"unchecked", "deprecation"})
   private static void setBoolGameRule(World world, boolean value, String... names) {
      for (String name : names) {
         try {
            GameRule<?> rule = GameRule.getByName(name);
            if (rule != null && rule.getType() == Boolean.class) {
               Boolean current = world.getGameRuleValue((GameRule<Boolean>) rule);
               if (current == null || current != value) {
                  world.setGameRule((GameRule<Boolean>) rule, value);
               }
               return;
            }
         } catch (Throwable ignored) {
         }
         try {
            Object reg = org.bukkit.Registry.class.getField("GAME_RULE").get(null);
            if (reg != null) {
               Object key = org.bukkit.NamespacedKey.minecraft(name.toLowerCase(Locale.ROOT));
               Object ruleObj = reg.getClass().getMethod("get", org.bukkit.NamespacedKey.class).invoke(reg, key);
               if (ruleObj instanceof GameRule<?> rule && rule.getType() == Boolean.class) {
                  Boolean current = world.getGameRuleValue((GameRule<Boolean>) rule);
                  if (current == null || current != value) {
                     world.setGameRule((GameRule<Boolean>) rule, value);
                  }
                  return;
               }
            }
         } catch (Throwable ignored) {
         }
      }
   }

   private int allocateArenaIndex() {
      int idx = 0;
      while (!this.usedArenaIndices.add(idx)) {
         idx++;
      }
      return idx;
   }

   private void buildArenaPlatform(World world, int centerX, int centerZ, int radius) {
      // Clear leftover entities inside the arena box
      for (Entity entity : world.getEntities()) {
         if (entity instanceof Player) {
            continue;
         }
         Location loc = entity.getLocation();
         if (Math.abs(loc.getBlockX() - centerX) <= radius + 4 && Math.abs(loc.getBlockZ() - centerZ) <= radius + 4) {
            entity.remove();
         }
      }
      int minX = centerX - radius;
      int maxX = centerX + radius;
      int minZ = centerZ - radius;
      int maxZ = centerZ + radius;

      for (int x = minX; x <= maxX; x++) {
         for (int z = minZ; z <= maxZ; z++) {
            boolean border = (x == minX || x == maxX || z == minZ || z == maxZ);
            Block floor = world.getBlockAt(x, ARENA_FLOOR_Y, z);
            if (border) {
               floor.setType(Material.POLISHED_DEEPSLATE, false);
               world.getBlockAt(x, ARENA_FLOOR_Y + 1, z).setType(Material.QUARTZ_BRICKS, false);
               world.getBlockAt(x, ARENA_FLOOR_Y + 2, z).setType(Material.QUARTZ_SLAB, false);
               for (int y = ARENA_FLOOR_Y + 3; y <= ARENA_FLOOR_Y + ARENA_WALL_HEIGHT; y++) {
                  world.getBlockAt(x, y, z).setType(Material.BARRIER, false);
               }
            } else {
               boolean checker = ((x + z) & 1) == 0;
               floor.setType(checker ? Material.SMOOTH_STONE : Material.STONE_BRICKS, false);
               for (int y = ARENA_FLOOR_Y + 1; y <= ARENA_FLOOR_Y + ARENA_WALL_HEIGHT; y++) {
                  Block b = world.getBlockAt(x, y, z);
                  if (!b.getType().isAir()) {
                     b.setType(Material.AIR, false);
                  }
               }
            }
         }
      }
   }

   private void startDuel(Player p1, Player p2, DuelMode mode, String kitKey) {
      World duelWorld = this.ensureDuelWorld();
      if (duelWorld == null) {
         this.send(p1, "&cDie Duel-Welt konnte nicht erstellt werden.");
         this.send(p2, "&cDie Duel-Welt konnte nicht erstellt werden.");
         return;
      }
      int arenaIndex = this.allocateArenaIndex();
      int centerX = arenaIndex * ARENA_SPACING;
      int centerZ = 0;
      int radius = Math.max(12, Math.min(40, this.config.getInt("arena-radius", 22)));
      this.buildArenaPlatform(duelWorld, centerX, centerZ, radius);

      int spawnOffset = Math.max(6, radius - 6);
      Location spawn1 = new Location(duelWorld, centerX - spawnOffset + 0.5, ARENA_FLOOR_Y + 1.0, centerZ + 0.5, -90.0F, 0.0F);
      Location spawn2 = new Location(duelWorld, centerX + spawnOffset + 0.5, ARENA_FLOOR_Y + 1.0, centerZ + 0.5, 90.0F, 0.0F);

      PlayerSnapshot snap1 = PlayerSnapshot.capture(p1);
      PlayerSnapshot snap2 = PlayerSnapshot.capture(p2);

      if (mode.restoresInventoryOnEnd()) {
         this.saveBackupToDisk(p1.getUniqueId(), snap1);
         this.saveBackupToDisk(p2.getUniqueId(), snap2);
      } else {
         this.saveReturnOnlyBackup(p1.getUniqueId(), snap1);
         this.saveReturnOnlyBackup(p2.getUniqueId(), snap2);
      }

      ActiveDuel duel = new ActiveDuel(arenaIndex, centerX, centerZ, radius, mode, p1.getUniqueId(), p2.getUniqueId(), snap1, snap2);
      this.activeDuels.put(p1.getUniqueId(), duel);
      this.activeDuels.put(p2.getUniqueId(), duel);
      this.refreshPvpPlaceholder(p1.getUniqueId(), p2.getUniqueId());

      this.preparePlayerForDuel(p1, spawn1, mode, kitKey);
      this.preparePlayerForDuel(p2, spawn2, mode, kitKey);

      String modeLabel = mode == DuelMode.KIT && kitKey != null
         ? "Kit: " + this.kitDisplayName(kitKey)
         : mode.displayName;
      this.send(p1, this.text("messages.duel-started", "&a&lDUEL GESTARTET! &7Modus: &e%mode% &8| &7Gegner: &f%opponent%")
         .replace("%mode%", modeLabel).replace("%opponent%", p2.getName()));
      this.send(p2, this.text("messages.duel-started", "&a&lDUEL GESTARTET! &7Modus: &e%mode% &8| &7Gegner: &f%opponent%")
         .replace("%mode%", modeLabel).replace("%opponent%", p1.getName()));

      int countdownSeconds = Math.max(0, Math.min(10, this.config.getInt("countdown-seconds", 3)));
      if (countdownSeconds == 0) {
         duel.fighting = true;
         announceFightStart(p1, p2);
         return;
      }

      final int[] remaining = {countdownSeconds};
      duel.countdownTask = Bukkit.getScheduler().runTaskTimer(this.plugin, () -> {
         if (duel.finished) {
            if (duel.countdownTask != null) {
               duel.countdownTask.cancel();
            }
            return;
         }
         Player a = Bukkit.getPlayer(duel.player1);
         Player b = Bukkit.getPlayer(duel.player2);
         if (a == null || b == null || !a.isOnline() || !b.isOnline()) {
            if (duel.countdownTask != null) {
               duel.countdownTask.cancel();
            }
            return;
         }
         int sec = remaining[0]--;
         if (sec > 0) {
            String title = color("&e&l" + sec);
            String sub = color("&7Duel startet gleich...");
            a.sendTitle(title, sub, 2, 16, 4);
            b.sendTitle(title, sub, 2, 16, 4);
            a.playSound(a.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1.0F, 1.0F);
            b.playSound(b.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1.0F, 1.0F);
         } else {
            duel.fighting = true;
            if (duel.countdownTask != null) {
               duel.countdownTask.cancel();
            }
            announceFightStart(a, b);
         }
      }, 0L, 20L);
   }

   private static void announceFightStart(Player a, Player b) {
      String title = color("&a&lKAMPF!");
      String sub = color("&7Viel Erfolg!");
      a.sendTitle(title, sub, 2, 20, 6);
      b.sendTitle(title, sub, 2, 20, 6);
      a.playSound(a.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 0.7F, 1.2F);
      b.playSound(b.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 0.7F, 1.2F);
   }

   private void preparePlayerForDuel(Player player, Location arenaSpawn, DuelMode mode, String kitKey) {
      player.closeInventory();
      player.leaveVehicle();
      player.setGameMode(GameMode.SURVIVAL);
      player.setAllowFlight(false);
      player.setFlying(false);
      player.setFireTicks(0);
      player.setFallDistance(0.0F);
      for (PotionEffect effect : new ArrayList<>(player.getActivePotionEffects())) {
         player.removePotionEffect(effect.getType());
      }
      double maxHp = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH) != null
         ? player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH).getValue()
         : 20.0;
      player.setHealth(maxHp);
      player.setFoodLevel(20);
      player.setSaturation(20.0F);
      player.setExhaustion(0.0F);

      if (mode == DuelMode.KIT && kitKey != null) {
         this.applySavedKit(player, kitKey);
      }
      player.teleport(arenaSpawn);
      this.disableFlightImmediately(player);
      player.updateInventory();
      // Nach Weltwechsel nochmals Flugrechte entfernen (greift auch bei OPs & externen Fly-Plugins)
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (player.isOnline() && this.isFlyBlockedFor(player)) {
            this.disableFlightImmediately(player);
         }
      }, 1L);
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (player.isOnline() && this.isFlyBlockedFor(player)) {
            this.disableFlightImmediately(player);
         }
      }, 5L);
   }

   private void finishDuel(ActiveDuel duel, UUID winnerId, UUID loserId, boolean loserForfeitedOrQuit, boolean loserDisconnected, boolean viaDeathEvent) {
      if (duel.finished) {
         return;
      }
      duel.finished = true;
      duel.fighting = false;
      if (duel.countdownTask != null) {
         duel.countdownTask.cancel();
      }
      this.activeDuels.remove(duel.player1, duel);
      this.activeDuels.remove(duel.player2, duel);

      Player winner = Bukkit.getPlayer(winnerId);
      Player loser = Bukkit.getPlayer(loserId);
      if (winner != null) {
         QuestFeature quests = this.plugin.getQuestFeature();
         if (quests != null) {
            quests.recordProgress(winner, QuestEngine.QuestType.DUEL_WINS, 1L);
         }
      }
      PlayerSnapshot winnerSnap = duel.snapshotOf(winnerId);
      PlayerSnapshot loserSnap = duel.snapshotOf(loserId);

      String winnerName = winner != null ? winner.getName() : winnerSnap.playerName;
      String loserName = loser != null ? loser.getName() : loserSnap.playerName;
      int postSeconds = Math.max(1, Math.min(30, this.config.getInt("standard-loot-seconds", 5)));
      World duelWorld = Bukkit.getWorld(this.duelWorldName());
      Location spectateLoc = (loser != null && loser.getWorld() != null && this.isDuelWorld(loser.getWorld()))
         ? loser.getLocation().clone().add(0.0, 1.5, 0.0)
         : (duelWorld != null ? new Location(duelWorld, duel.centerX + 0.5, ARENA_FLOOR_Y + 3.0, duel.centerZ + 0.5) : null);

      boolean restoreKit = duel.mode.restoresInventoryOnEnd();
      boolean loserStaysOnline = shouldEnterPostDuelSpectator(loserDisconnected, loser != null && loser.isOnline(), viaDeathEvent);

      // Eigene Duell-Ergebnis-Nachricht (ohne Standard-Todesmeldung & ohne Item-Namen)
      String broadcastTemplate = this.config.getString(
         "messages.duel-broadcast",
         "&a%winner% &7hat das Duell gewonnen &8• &c%loser% &7hat das Duell verloren."
      );
      if (broadcastTemplate != null && !broadcastTemplate.isBlank()) {
         String resultLine = formatDuelResultMessage(broadcastTemplate, winnerName, loserName);
         boolean serverWide = this.config.getBoolean("broadcast-result-serverwide", true);
         for (Player online : Bukkit.getOnlinePlayers()) {
            boolean isParticipant = online.getUniqueId().equals(winnerId) || online.getUniqueId().equals(loserId);
            if (serverWide || isParticipant || this.isDuelWorld(online.getWorld())) {
               this.send(online, resultLine);
            }
         }
      }

      // Announce victory title to winner
      if (winner != null && winner.isOnline()) {
         winner.setFireTicks(0);
         winner.sendTitle(
            color("&a&lDU HAST GEWONNEN!"),
            color("&7Gegner: &e" + loserName + " &8| &7Rückkehr in &e" + postSeconds + "s"),
            4, postSeconds * 20, 10
         );
         winner.playSound(winner.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9F, 1.0F);
         if (!restoreKit) {
            this.send(winner, this.text("messages.standard-loot-hint", "&eDu hast &f%seconds% Sekunden &eZeit, die Items von &f%loser% &eaufzusammeln!")
               .replace("%seconds%", Integer.toString(postSeconds))
               .replace("%loser%", loserName));
         }
      }

      if (!restoreKit && loserForfeitedOrQuit && loser != null) {
         // Standard Mode forfeit/disconnect: drop loser's items naturally in arena & clear inventory
         Location dropLoc = loser.getLocation();
         World world = dropLoc.getWorld();
         if (world != null) {
            for (ItemStack item : loser.getInventory().getStorageContents()) {
               if (!isEmpty(item)) {
                  world.dropItemNaturally(dropLoc, item.clone());
               }
            }
            for (ItemStack item : loser.getInventory().getArmorContents()) {
               if (!isEmpty(item)) {
                  world.dropItemNaturally(dropLoc, item.clone());
               }
            }
            ItemStack offhand = loser.getInventory().getItemInOffHand();
            if (!isEmpty(offhand)) {
               world.dropItemNaturally(dropLoc, offhand.clone());
            }
         }
         loser.getInventory().clear();
         loser.getInventory().setArmorContents(new ItemStack[ARMOR_SIZE]);
         loser.getInventory().setItemInOffHand(new ItemStack(Material.AIR));
         loser.updateInventory();
      } else if (restoreKit && loserDisconnected && loser != null) {
         // Kit Mode disconnect: immediately clear duel kit items; disk backup restores original items & location on rejoin
         loser.getInventory().clear();
         loser.getInventory().setArmorContents(new ItemStack[ARMOR_SIZE]);
         loser.getInventory().setItemInOffHand(new ItemStack(Material.AIR));
      }

      // Put online loser into Spectator (gmsp) + defeat title during the 5s post-duel window;
      // for disconnected players, guarantee immediate backup on disk so next join returns them directly to pre-duel location
      if (viaDeathEvent && !loserDisconnected && loser != null) {
         this.pendingRespawns.put(loserId, new PendingRespawn(spectateLoc, loserSnap, winnerName, postSeconds));
      } else if (loserStaysOnline && loser != null) {
         loser.setFireTicks(0);
         loser.setGameMode(GameMode.SPECTATOR);
         if (spectateLoc != null && spectateLoc.getWorld() != null) {
            loser.teleport(spectateLoc);
         }
         loser.sendTitle(
            color("&c&lDU HAST VERLOREN!"),
            color("&7Sieger: &e" + winnerName + " &8| &7Rückkehr in &e" + postSeconds + "s"),
            4, postSeconds * 20, 10
         );
         loser.playSound(loser.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.9F, 0.9F);
      } else {
         if (loser != null) {
            loser.setFireTicks(0);
            loser.setGameMode(loserSnap.gameMode);
         }
         if (restoreKit) {
            this.saveBackupToDisk(loserId, loserSnap);
         } else {
            this.saveReturnOnlyBackup(loserId, loserSnap);
         }
      }

      // Track online participants for the synchronized 5-second return
      PostDuelState winnerState = (winner != null && winner.isOnline())
         ? new PostDuelState(winnerId, winnerSnap, restoreKit, duel.mode, duel.centerX, duel.centerZ, duel.radius, duel.placedBlocks)
         : null;
      PostDuelState loserState = loserStaysOnline
         ? new PostDuelState(loserId, loserSnap, restoreKit, duel.mode, duel.centerX, duel.centerZ, duel.radius, duel.placedBlocks)
         : null;

      if (winnerState != null) {
         this.postDuelStates.put(winnerId, winnerState);
      }
      if (loserState != null) {
         this.postDuelStates.put(loserId, loserState);
      }
      this.refreshPvpPlaceholder(winnerId, loserId);

      BukkitTask returnTask = Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (winnerState != null) {
            this.completePostDuelFor(winnerState, false);
         }
         if (loserState != null) {
            this.completePostDuelFor(loserState, false);
         }
         this.releaseArenaLater(duel, 10L);
      }, postSeconds * 20L);

      if (winnerState != null) {
         winnerState.returnTask = returnTask;
      }
      if (loserState != null) {
         loserState.returnTask = returnTask;
      }
   }

   private void completePostDuelFor(PostDuelState state, boolean cancelTask) {
      if (state == null || !this.postDuelStates.remove(state.playerId, state)) {
         return;
      }
      this.pendingRespawns.remove(state.playerId);
      this.refreshPvpPlaceholder(state.playerId);
      if (cancelTask && state.returnTask != null) {
         state.returnTask.cancel();
      }
      Player player = Bukkit.getPlayer(state.playerId);
      if (player != null && player.isOnline()) {
         if (state.restoreKitItems) {
            this.restoreKitSnapshotAndTeleport(player, state.snapshot);
         } else {
            this.restoreBasicStateAndTeleport(player, state.snapshot);
         }
         this.deleteBackup(state.playerId);
      } else if (!state.restoreKitItems) {
         this.saveReturnOnlyBackup(state.playerId, state.snapshot);
      }
   }

   private void clearArenaPlacedBlocks(World w, ActiveDuel duel) {
      if (w == null || duel == null) {
         return;
      }
      for (ArenaBlockPos pos : new ArrayList<>(duel.placedBlocks)) {
         Block b = w.getBlockAt(pos.x(), pos.y(), pos.z());
         if (b.getState() instanceof org.bukkit.block.Container container) {
            container.getInventory().clear();
         }
         b.setType(Material.AIR, false);
      }
      duel.placedBlocks.clear();
   }

   private void releaseArenaLater(ActiveDuel duel, long delayTicks) {
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         this.endSpectatorsForDuel(duel, true);
         World w = Bukkit.getWorld(this.duelWorldName());
         if (w != null) {
            this.clearArenaPlacedBlocks(w, duel);
            this.buildArenaPlatform(w, duel.centerX, duel.centerZ, duel.radius);
            for (Entity entity : w.getEntities()) {
               if (entity instanceof Player) {
                  continue;
               }
               Location loc = entity.getLocation();
               if (Math.abs(loc.getBlockX() - duel.centerX) <= duel.radius + 4
                  && Math.abs(loc.getBlockZ() - duel.centerZ) <= duel.radius + 4) {
                  entity.remove();
               }
            }
         }
         this.usedArenaIndices.remove(duel.arenaIndex);
      }, delayTicks);
   }

   private void abortDuelOnShutdown(ActiveDuel duel) {
      if (duel.finished) {
         return;
      }
      duel.finished = true;
      duel.fighting = false;
      if (duel.countdownTask != null) {
         duel.countdownTask.cancel();
      }
      this.endSpectatorsForDuel(duel, true);
      World w = Bukkit.getWorld(this.duelWorldName());
      if (w != null) {
         this.clearArenaPlacedBlocks(w, duel);
      }
      for (UUID id : List.of(duel.player1, duel.player2)) {
         Player player = Bukkit.getPlayer(id);
         PlayerSnapshot snap = duel.snapshotOf(id);
         if (player != null && player.isOnline()) {
            if (duel.mode.restoresInventoryOnEnd()) {
               this.restoreKitSnapshotAndTeleport(player, snap);
            } else {
               this.restoreBasicStateAndTeleport(player, snap);
            }
            this.deleteBackup(id);
         }
         this.refreshPvpPlaceholder(id);
      }
   }

   private void restoreKitSnapshotAndTeleport(Player player, PlayerSnapshot snap) {
      player.closeInventory();
      player.setFireTicks(0);
      player.setFallDistance(0.0F);
      for (PotionEffect effect : new ArrayList<>(player.getActivePotionEffects())) {
         player.removePotionEffect(effect.getType());
      }
      player.getInventory().clear();
      player.getInventory().setStorageContents(cloneArray(snap.storage, STORAGE_SIZE));
      player.getInventory().setArmorContents(cloneArray(snap.armor, ARMOR_SIZE));
      player.getInventory().setItemInOffHand(snap.offhand == null ? new ItemStack(Material.AIR) : snap.offhand.clone());
      player.setLevel(snap.level);
      player.setExp(Math.max(0.0F, Math.min(1.0F, snap.exp)));
      double maxHp = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH) != null
         ? player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH).getValue()
         : 20.0;
      player.setHealth(Math.max(1.0, Math.min(maxHp, snap.health)));
      player.setFoodLevel(Math.max(0, Math.min(20, snap.foodLevel)));
      player.setSaturation(snap.saturation);
      for (PotionEffect effect : snap.effects) {
         player.addPotionEffect(effect);
      }
      player.setGameMode(snap.gameMode);
      player.setAllowFlight(snap.allowFlight);
      if (snap.allowFlight && snap.wasFlying) {
         player.setFlying(true);
      }
      safeTeleport(player, snap.returnLocation);
      player.updateInventory();
      this.sendPath(player, "messages.kit-restored", "&aDein ursprüngliches Inventar wurde vollständig wiederhergestellt.");
   }

   private void restoreBasicStateAndTeleport(Player player, PlayerSnapshot snap) {
      this.restoreBasicStateAndTeleport(player, snap, snap.returnLocation);
   }

   private void restoreBasicStateAndTeleport(Player player, PlayerSnapshot snap, Location returnLoc) {
      player.setFireTicks(0);
      player.setFallDistance(0.0F);
      player.setGameMode(snap.gameMode);
      player.setAllowFlight(snap.allowFlight);
      if (snap.allowFlight && snap.wasFlying) {
         player.setFlying(true);
      }
      safeTeleport(player, returnLoc != null ? returnLoc : snap.returnLocation);
   }

   private static void safeTeleport(Player player, Location location) {
      if (location != null && location.getWorld() != null) {
         player.teleport(location);
      } else if (!Bukkit.getWorlds().isEmpty()) {
         player.teleport(Bukkit.getWorlds().getFirst().getSpawnLocation());
      }
   }

   // ------------------------------------------------------------------ Event Handlers (World, Combat, Drop, Death, Quit)

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onDuelDamage(EntityDamageByEntityEvent event) {
      if (!(event.getEntity() instanceof Player victim)) {
         return;
      }
      ActiveDuel victimDuel = this.activeDuels.get(victim.getUniqueId());
      Player attacker = resolvePlayerAttacker(event.getDamager());
      if (victimDuel != null) {
         if (attacker == null || !victimDuel.contains(attacker.getUniqueId()) || !victimDuel.fighting) {
            event.setCancelled(true);
         }
         return;
      }
      if (attacker != null && this.activeDuels.containsKey(attacker.getUniqueId())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onCountdownDamage(EntityDamageEvent event) {
      if (event.getEntity() instanceof Player player) {
         ActiveDuel duel = this.activeDuels.get(player.getUniqueId());
         if (duel != null && !duel.fighting) {
            event.setCancelled(true);
         } else if (this.postDuelStates.containsKey(player.getUniqueId())) {
            event.setCancelled(true);
         }
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onDuelDeath(PlayerDeathEvent event) {
      Player loser = event.getEntity();
      ActiveDuel duel = this.activeDuels.get(loser.getUniqueId());
      if (duel == null) {
         return;
      }
      event.deathMessage(null);
      event.setDeathMessage(null);
      if (duel.mode.restoresInventoryOnEnd()) {
         event.setKeepInventory(true);
         event.setKeepLevel(true);
         event.getDrops().clear();
         event.setDroppedExp(0);
      } else {
         // Standard Mode (Keep-Inventory: NEIN) -> Verlierer verliert seine Items!
         event.setKeepInventory(false);
         event.setKeepLevel(false);
      }
      UUID winnerId = duel.opponentOf(loser.getUniqueId());
      this.finishDuel(duel, winnerId, loser.getUniqueId(), false, false, true);
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onDuelRespawn(PlayerRespawnEvent event) {
      Player player = event.getPlayer();
      PendingRespawn pending = this.pendingRespawns.remove(player.getUniqueId());
      if (pending == null) {
         return;
      }
      if (pending.spectateLocation != null && pending.spectateLocation.getWorld() != null) {
         event.setRespawnLocation(pending.spectateLocation);
      }
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (!player.isOnline()) {
            return;
         }
         // Only set SPECTATOR if still inside the 5-second post-duel window
         if (this.postDuelStates.containsKey(player.getUniqueId())) {
            player.setFireTicks(0);
            player.setGameMode(GameMode.SPECTATOR);
            player.sendTitle(
               color("&c&lDU HAST VERLOREN!"),
               color("&7Sieger: &e" + pending.winnerName + " &8| &7Rückkehr in &e" + pending.postSeconds + "s"),
               4, pending.postSeconds * 20, 10
            );
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.9F, 0.9F);
         }
      }, 1L);
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onDropItem(PlayerDropItemEvent event) {
      Player player = event.getPlayer();
      if (this.activeDuels.containsKey(player.getUniqueId())) {
         event.setCancelled(true);
         this.sendPath(player, "messages.drop-blocked", "&cDu kannst während eines Duels keine Items droppen.");
         return;
      }
      PostDuelState post = this.postDuelStates.get(player.getUniqueId());
      if (post != null && post.mode.restoresInventoryOnEnd()) {
         event.setCancelled(true);
      }
   }

   private static boolean isAllowedDuelPlaceableBlock(Material material) {
      if (material == null) {
         return false;
      }
      return org.bukkit.Tag.SHULKER_BOXES.isTagged(material);
   }

   private static boolean isInsideArenaInterior(Block block, int centerX, int centerZ, int radius) {
      if (block == null) {
         return false;
      }
      int x = block.getX();
      int y = block.getY();
      int z = block.getZ();
      return Math.abs(x - centerX) < radius
         && Math.abs(z - centerZ) < radius
         && y > ARENA_FLOOR_Y
         && y < ARENA_FLOOR_Y + ARENA_WALL_HEIGHT;
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onDuelWorldBlockBreak(BlockBreakEvent event) {
      Player player = event.getPlayer();
      Block block = event.getBlock();
      ArenaBlockPos pos = new ArenaBlockPos(block.getX(), block.getY(), block.getZ());

      ActiveDuel duel = this.activeDuels.get(player.getUniqueId());
      if (duel != null && this.isDuelWorld(block.getWorld()) && duel.placedBlocks.contains(pos)) {
         duel.placedBlocks.remove(pos);
         return;
      }
      PostDuelState post = this.postDuelStates.get(player.getUniqueId());
      if (post != null && post.mode == DuelMode.STANDARD && this.isDuelWorld(block.getWorld()) && post.placedBlocks.contains(pos)) {
         post.placedBlocks.remove(pos);
         return;
      }
      if (this.isDuelWorld(block.getWorld()) && !this.hasFeaturePermission(player, this.config.getString("permissions.admin", ADMIN_PERMISSION))) {
         event.setCancelled(true);
      } else if (this.isInDuel(player.getUniqueId())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onDuelWorldBlockPlace(BlockPlaceEvent event) {
      Player player = event.getPlayer();
      Block block = event.getBlockPlaced();
      ActiveDuel duel = this.activeDuels.get(player.getUniqueId());
      if (duel != null && this.isDuelWorld(block.getWorld())
         && isAllowedDuelPlaceableBlock(block.getType())
         && isInsideArenaInterior(block, duel.centerX, duel.centerZ, duel.radius)) {
         duel.placedBlocks.add(new ArenaBlockPos(block.getX(), block.getY(), block.getZ()));
         return;
      }
      if (this.isDuelWorld(block.getWorld()) && !this.hasFeaturePermission(player, this.config.getString("permissions.admin", ADMIN_PERMISSION))) {
         event.setCancelled(true);
      } else if (this.isInDuel(player.getUniqueId())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onDuelWorldExplode(EntityExplodeEvent event) {
      if (this.isDuelWorld(event.getLocation().getWorld())) {
         event.blockList().clear();
      }
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onDuelWorldCreatureSpawn(CreatureSpawnEvent event) {
      if (this.isDuelWorld(event.getLocation().getWorld())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onDuelWorldWeather(WeatherChangeEvent event) {
      if (this.isDuelWorld(event.getWorld()) && event.toWeatherState()) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onDuelMoveBounds(PlayerMoveEvent event) {
      Player player = event.getPlayer();
      if (event.getTo() == null) {
         return;
      }
      int centerX;
      int centerZ;
      int radius;
      boolean spectatorBounds = false;
      ActiveDuel duel = this.activeDuels.get(player.getUniqueId());
      if (duel != null) {
         centerX = duel.centerX;
         centerZ = duel.centerZ;
         radius = duel.radius;
      } else {
         PostDuelState post = this.postDuelStates.get(player.getUniqueId());
         if (post != null) {
            centerX = post.centerX;
            centerZ = post.centerZ;
            radius = post.radius;
         } else {
            SpectatorState spec = this.activeSpectators.get(player.getUniqueId());
            if (spec == null) {
               return;
            }
            centerX = spec.duel.centerX;
            centerZ = spec.duel.centerZ;
            radius = spec.duel.radius + 6;
            spectatorBounds = true;
         }
      }
      Location to = event.getTo();
      if (!this.isDuelWorld(to.getWorld())) {
         return;
      }
      if (this.isFlyBlockedFor(player) && (player.isFlying() || player.getAllowFlight())) {
         this.disableFlightImmediately(player);
      }
      double maxDist = radius - 0.5;
      double maxY = spectatorBounds ? ARENA_FLOOR_Y + 32.0 : Double.MAX_VALUE;
      if (Math.abs(to.getX() - centerX) > maxDist || Math.abs(to.getZ() - centerZ) > maxDist || to.getY() < ARENA_FLOOR_Y - 2 || to.getY() > maxY) {
         double clampedX = Math.max(centerX - maxDist + 1.0, Math.min(centerX + maxDist - 1.0, to.getX()));
         double clampedZ = Math.max(centerZ - maxDist + 1.0, Math.min(centerZ + maxDist - 1.0, to.getZ()));
         double clampedY = Math.max(ARENA_FLOOR_Y + 1.0, Math.min(maxY - 0.5, to.getY()));
         event.setTo(new Location(to.getWorld(), clampedX, clampedY, clampedZ, to.getYaw(), to.getPitch()));
      }
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onDuelEnderPearl(PlayerTeleportEvent event) {
      Player player = event.getPlayer();
      if (event.getCause() == PlayerTeleportEvent.TeleportCause.SPECTATE) {
         if (this.isSpectatingDuel(player.getUniqueId()) || this.postDuelStates.containsKey(player.getUniqueId())) {
            event.setCancelled(true);
         }
         return;
      }
      if (event.getCause() != PlayerTeleportEvent.TeleportCause.ENDER_PEARL) {
         return;
      }
      ActiveDuel duel = this.activeDuels.get(player.getUniqueId());
      if (duel == null || event.getTo() == null) {
         return;
      }
      Location to = event.getTo();
      double maxDist = duel.radius - 1.0;
      if (!this.isDuelWorld(to.getWorld()) || Math.abs(to.getX() - duel.centerX) > maxDist || Math.abs(to.getZ() - duel.centerZ) > maxDist) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
   public void onDuelToggleFlight(PlayerToggleFlightEvent event) {
      Player player = event.getPlayer();
      if (!this.isFlyBlockedFor(player)) {
         return;
      }
      event.setCancelled(true);
      this.disableFlightImmediately(player);
      this.sendPath(player, "messages.fly-blocked", "&cFliegen ist während eines Duells für alle Spieler (auch Admins/OPs) verboten!");
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onDuelCommand(PlayerCommandPreprocessEvent event) {
      Player player = event.getPlayer();
      boolean inDuel = this.isInDuel(player.getUniqueId());
      boolean spectating = this.isSpectatingDuel(player.getUniqueId());
      if (!inDuel && !spectating) {
         return;
      }
      String msg = event.getMessage().trim();
      if (!msg.startsWith("/")) {
         return;
      }
      String cmd = msg.substring(1).split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
      int colon = cmd.indexOf(':');
      if (colon >= 0) {
         cmd = cmd.substring(colon + 1);
      }
      if (!ALLOWED_COMMANDS_IN_DUEL.contains(cmd)) {
         event.setCancelled(true);
         if (spectating) {
            this.sendPath(player, "messages.watch-command-blocked", "&cDieser Befehl ist im Zuschauer-Modus gesperrt. Nutze &e/duel unwatch &czum Verlassen.");
         } else {
            this.sendPath(player, "messages.command-blocked", "&cDieser Befehl ist während eines Duels gesperrt. Nutze &e/duel leave &czum Aufgeben.");
         }
      }
   }

   @EventHandler
   public void onPlayerQuit(PlayerQuitEvent event) {
      Player player = event.getPlayer();
      UUID id = player.getUniqueId();
      this.pendingInvites.remove(id);
      this.pendingRespawns.remove(id);

      SpectatorState spec = this.activeSpectators.remove(id);
      if (spec != null) {
         if (player.getGameMode() == GameMode.SPECTATOR) {
            player.setSpectatorTarget(null);
         }
         player.setGameMode(spec.snapshot.gameMode);
         this.saveReturnOnlyBackup(id, spec.snapshot);
      }

      PostDuelState post = this.postDuelStates.remove(id);
      if (post != null) {
         if (post.restoreKitItems) {
            player.getInventory().clear();
            player.getInventory().setArmorContents(new ItemStack[ARMOR_SIZE]);
            player.getInventory().setItemInOffHand(new ItemStack(Material.AIR));
            this.saveBackupToDisk(id, post.snapshot);
         } else {
            this.saveReturnOnlyBackup(id, post.snapshot);
         }
         player.setGameMode(post.snapshot.gameMode);
      }

      ActiveDuel duel = this.activeDuels.get(id);
      if (duel != null) {
         UUID winnerId = duel.opponentOf(id);
         this.finishDuel(duel, winnerId, id, true, true, false);
      }
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void onPlayerJoin(PlayerJoinEvent event) {
      Player player = event.getPlayer();
      File backupFile = this.backupFileFor(player.getUniqueId());
      if (backupFile.isFile()) {
         Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
            if (!player.isOnline() || !backupFile.isFile()) {
               return;
            }
            YamlConfiguration data = YamlConfiguration.loadConfiguration(backupFile);
            boolean restoreItems = data.getBoolean("restore-items", true);
            PlayerSnapshot snap = PlayerSnapshot.fromYaml(data, player.getName());
            if (restoreItems) {
               this.restoreKitSnapshotAndTeleport(player, snap);
            } else {
               this.restoreBasicStateAndTeleport(player, snap);
            }
            this.deleteBackup(player.getUniqueId());
            this.refreshPvpPlaceholder(player.getUniqueId());
         }, 2L);
         return;
      }

      // Safety-Net: falls ein Spieler ohne Backup und ohne aktives Duel in der duel_arena-Welt joint,
      // sofort sicher zum Hauptwelt-Spawn zurückbringen.
      if (this.isDuelWorld(player.getWorld()) && !this.isInDuel(player.getUniqueId())) {
         Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
            if (!player.isOnline() || !this.isDuelWorld(player.getWorld()) || this.isInDuel(player.getUniqueId())) {
               return;
            }
            World fallback = Bukkit.getWorlds().stream().filter(w -> !this.isDuelWorld(w)).findFirst().orElse(null);
            if (fallback != null) {
               if (player.getGameMode() == GameMode.SPECTATOR) {
                  player.setGameMode(GameMode.SURVIVAL);
               }
               player.teleport(fallback.getSpawnLocation());
            }
            this.refreshPvpPlaceholder(player.getUniqueId());
         }, 2L);
      }
   }

   private void tickMaintenance() {
      long now = System.currentTimeMillis();
      Iterator<Map.Entry<UUID, DuelInvite>> it = this.pendingInvites.entrySet().iterator();
      while (it.hasNext()) {
         Map.Entry<UUID, DuelInvite> entry = it.next();
         DuelInvite inv = entry.getValue();
         if (now > inv.expiresAt) {
            it.remove();
            Player c = Bukkit.getPlayer(inv.challengerUuid);
            if (c != null && c.isOnline()) {
               this.send(c, this.text("messages.invite-expired", "&7Deine Duel-Anfrage mit &e%player% &7ist abgelaufen.").replace("%player%", inv.targetName));
            }
         }
      }
      World duelWorld = Bukkit.getWorld(this.duelWorldName());
      if (duelWorld != null) {
         if (duelWorld.getTime() != 6000L) {
            duelWorld.setTime(6000L);
         }
         if (duelWorld.hasStorm() || duelWorld.isThundering()) {
            duelWorld.setStorm(false);
            duelWorld.setThundering(false);
         }
         setBoolGameRule(duelWorld, true, "doImmediateRespawn", "immediate_respawn");
      }
   }

   // ------------------------------------------------------------------ Kit Persistence (features/duel/kits.yml oder MySQL/MariaDB)

   private void stopDbSyncTask() {
      BukkitTask task = this.dbSyncTask;
      this.dbSyncTask = null;
      if (task != null) {
         task.cancel();
      }
   }

   private ClanStorage.DbSettings resolveConfiguredDbSettings(boolean forceEnabled) {
      boolean dbEnabled = forceEnabled || this.config.getBoolean("database.enabled", false);
      ClanStorage.DbSettings settings = ClanStorage.DbSettings.fromConfig(
         dbEnabled,
         this.config.getString("database.type", "mysql"),
         this.config.getString("database.jdbc-url", ""),
         this.config.getString("database.host", "localhost"),
         this.config.getInt("database.port", 3306),
         this.config.getString("database.name", "greenattack"),
         this.config.getString("database.user", ""),
         this.config.getString("database.password", ""),
         this.config.getString("database.table-prefix", "ga_")
      );
      if (settings != null && (settings.url == null || settings.url.isBlank())) {
         return null;
      }
      return settings;
   }

   private void configureKitStorageAndLoad() {
      this.stopDbSyncTask();
      boolean dbEnabled = this.config.getBoolean("database.enabled", false);
      ClanStorage.DbSettings settings = this.resolveConfiguredDbSettings(false);
      if (dbEnabled && settings == null) {
         this.plugin.getLogger().warning("Duel-Datenbank ist aktiviert, aber unvollständig konfiguriert. Verwende stattdessen features/duel/kits.yml.");
      }
      this.dbSettings = settings;
      this.kitTableName = resolveKitTableName(this.config.getString("database.table-prefix", "ga_"));

      if (settings == null) {
         this.loadKitsFromYaml();
         return;
      }

      if (this.kitsFile.isFile() && this.legacyKitFile.isFile()) {
         this.legacyKitFile.delete();
      }

      // Datenbank-Modus (MySQL / MariaDB): Tabelle anlegen & Kits asynchron laden + regelmäßig synchronisieren
      final ClanStorage.DbSettings activeDb = settings;
      final String table = this.kitTableName;
      this.loadKitsFromDatabaseAsync(activeDb, table, true);
      int syncSec = Math.max(5, this.config.getInt("database.sync-interval-seconds", 30));
      if (this.plugin.isEnabled()) {
         this.dbSyncTask = Bukkit.getScheduler().runTaskTimerAsynchronously(
            this.plugin,
            () -> this.loadKitsFromDatabaseSync(activeDb, table, false),
            syncSec * 20L,
            syncSec * 20L
         );
      }
   }

   private Connection openKitDbConnection(ClanStorage.DbSettings settings) throws SQLException {
      try {
         Class.forName(settings.driverClass);
      } catch (ClassNotFoundException ex) {
         throw new SQLException("JDBC-Treiber nicht gefunden: " + settings.driverClass, ex);
      }
      return ResilientJdbc.getConnection(settings.url, settings.user, settings.password);
   }

   private void ensureKitTable(Connection connection, String table) throws SQLException {
      String ddl = "CREATE TABLE IF NOT EXISTS `" + table + "` ("
         + "kit_key VARCHAR(64) NOT NULL PRIMARY KEY, "
         + "display_name VARCHAR(64) NOT NULL, "
         + "icon VARCHAR(64) NOT NULL, "
         + "kit_yaml LONGTEXT NOT NULL, "
         + "updated_by VARCHAR(64) NOT NULL, "
         + "updated_at BIGINT NOT NULL"
         + ") CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci";
      try (Statement st = connection.createStatement()) {
         st.executeUpdate(ddl);
      }
   }

   private void loadKitsFromDatabaseAsync(ClanStorage.DbSettings settings, String table, boolean logLoaded) {
      if (!this.plugin.isEnabled()) {
         this.loadKitsFromDatabaseSync(settings, table, logLoaded);
         return;
      }
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> this.loadKitsFromDatabaseSync(settings, table, logLoaded));
   }

   private void loadKitsFromDatabaseSync(ClanStorage.DbSettings settings, String table, boolean logLoaded) {
      try {
         YamlConfiguration loaded = ResilientJdbc.executeWithRetry(() -> {
            try (Connection conn = this.openKitDbConnection(settings)) {
               this.ensureKitTable(conn, table);
               YamlConfiguration target = new YamlConfiguration();
               String sql = "SELECT kit_key, display_name, icon, kit_yaml FROM `" + table + "` ORDER BY kit_key ASC";
               try (PreparedStatement ps = conn.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
                  while (rs.next()) {
                     String key = rs.getString("kit_key");
                     String display = rs.getString("display_name");
                     String icon = rs.getString("icon");
                     String kitYaml = rs.getString("kit_yaml");
                     mergeSingleKitFromYaml(target, key, display, icon, kitYaml);
                  }
               }
               return target;
            }
         });
         if (this.dbSettings == settings) {
            this.kitConfig = loaded;
            if (logLoaded) {
               int count = loaded.isConfigurationSection("kits") ? loaded.getConfigurationSection("kits").getKeys(false).size() : 0;
               this.plugin.getLogger().info("Duel-Kits aus Datenbank geladen (" + settings.shown + ", Tabelle " + table + ", " + count + " Kits).");
            }
         }
      } catch (SQLException ex) {
         this.plugin.getLogger().warning("Duel-Kits konnten nicht aus der Datenbank geladen werden: " + ResilientJdbc.describeCompact(ex));
      }
   }

   private static String serializeSingleKitToYaml(YamlConfiguration source, String kitKey) {
      YamlConfiguration single = new YamlConfiguration();
      ConfigurationSection sec = source.getConfigurationSection("kits." + kitKey);
      if (sec != null) {
         for (String key : sec.getKeys(true)) {
            if (!sec.isConfigurationSection(key)) {
               single.set(key, sec.get(key));
            }
         }
      }
      return single.saveToString();
   }

   private static void mergeSingleKitFromYaml(YamlConfiguration target, String kitKey, String displayName, String icon, String kitYaml) {
      String normalized = normalizeKitKey(kitKey);
      if (normalized == null) {
         return;
      }
      YamlConfiguration parsed = new YamlConfiguration();
      if (kitYaml != null && !kitYaml.isBlank()) {
         try {
            parsed.loadFromString(kitYaml);
         } catch (Exception ignored) {
            return;
         }
      }
      String base = "kits." + normalized;
      for (String key : parsed.getKeys(true)) {
         if (!parsed.isConfigurationSection(key)) {
            target.set(base + "." + key, parsed.get(key));
         }
      }
      if (displayName != null && !displayName.isBlank()) {
         target.set(base + ".display-name", displayName);
      }
      if (icon != null && !icon.isBlank()) {
         target.set(base + ".icon", icon);
      }
   }

   private YamlConfiguration readKitsFromYamlFile(boolean[] changedOut) {
      boolean migratedFromLegacyFile = false;
      File sourceFile = this.kitsFile;
      if (!this.kitsFile.isFile() && this.legacyKitFile.isFile()) {
         sourceFile = this.legacyKitFile;
         migratedFromLegacyFile = true;
      }
      YamlConfiguration loaded = sourceFile.isFile() ? YamlConfiguration.loadConfiguration(sourceFile) : new YamlConfiguration();
      boolean changed = migratedFromLegacyFile;
      // Legacy-Migration: altes Einzel-Kit unter "kit.*" automatisch nach "kits.default.*" übernehmen
      if (loaded.getBoolean("kit.ready", false) && !loaded.isConfigurationSection("kits.default")) {
         ConfigurationSection legacy = loaded.getConfigurationSection("kit");
         if (legacy != null) {
            loaded.set("kits.default.display-name", "Standard-Kit");
            loaded.set("kits.default.icon", "NETHERITE_CHESTPLATE");
            for (int slot = 0; slot < STORAGE_SIZE; slot++) {
               loaded.set("kits.default.inventory." + slot, cloneIfPresent(legacy.getItemStack("inventory." + slot)));
            }
            for (int slot = 0; slot < ARMOR_SIZE; slot++) {
               loaded.set("kits.default.armor." + slot, cloneIfPresent(legacy.getItemStack("armor." + slot)));
            }
            loaded.set("kits.default.offhand", cloneIfPresent(legacy.getItemStack("offhand")));
            loaded.set("kit", null);
            changed = true;
         }
      }
      if (changedOut != null && changedOut.length > 0) {
         changedOut[0] = changed;
      }
      return loaded;
   }

   private void loadKitsFromYaml() {
      boolean[] changedOut = new boolean[1];
      YamlConfiguration loaded = this.readKitsFromYamlFile(changedOut);
      this.kitConfig = loaded;
      if (changedOut[0]) {
         this.saveKitsYamlFile(loaded);
      }
      if (this.kitsFile.isFile() && this.legacyKitFile.isFile()) {
         if (this.legacyKitFile.delete()) {
            this.plugin.getLogger().info("Veraltete features/duel/kit.yml wurde nach Migration auf kits.yml entfernt.");
         }
      }
   }

   private boolean saveKitsYamlFile() {
      return this.saveKitsYamlFile(this.kitConfig);
   }

   private boolean saveKitsYamlFile(YamlConfiguration yaml) {
      try {
         File parent = this.kitsFile.getParentFile();
         if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Ordner konnte nicht erstellt werden: " + parent);
         }
         (yaml == null ? new YamlConfiguration() : yaml).save(this.kitsFile);
         return true;
      } catch (IOException ex) {
         this.plugin.getLogger().severe("Duel-Kits konnten nicht in kits.yml gespeichert werden: " + ex.getMessage());
         return false;
      }
   }

   private static String clampDbString(String value, int maxLen, String fallback) {
      String clean = (value == null || value.isBlank()) ? fallback : value.trim();
      return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
   }

   private record KitDbRecord(String kitKey, String displayName, String iconName, String kitYaml, String updatedBy, long updatedAt) {}

   private void migrateKitsYamlToDatabase(CommandSender sender, boolean replace) {
      ClanStorage.DbSettings targetDb = this.resolveConfiguredDbSettings(true);
      if (targetDb == null) {
         this.sendPath(sender, "messages.migrate-db-not-configured", "&cIn &efeatures/duel/config.yml &cist keine gültige Datenbank konfiguriert.");
         return;
      }
      if (!this.migrationInProgress.compareAndSet(false, true)) {
         this.sendPath(sender, "messages.migrate-already-running", "&eEine Duel-Kit-Migration läuft bereits. Bitte warte einen Moment.");
         return;
      }
      String table = resolveKitTableName(this.config.getString("database.table-prefix", "ga_"));
      String actor = clampDbString(sender == null ? "CONSOLE" : sender.getName(), 64, "CONSOLE");
      long now = System.currentTimeMillis();

      YamlConfiguration yamlSource = this.readKitsFromYamlFile(null);
      ConfigurationSection kitsSection = yamlSource.getConfigurationSection("kits");
      List<KitDbRecord> records = new ArrayList<>();
      if (kitsSection != null) {
         for (String rawKey : kitsSection.getKeys(false)) {
            String kitKey = normalizeKitKey(rawKey);
            if (kitKey == null || !kitsSection.isConfigurationSection(rawKey)) {
               continue;
            }
            ConfigurationSection sec = kitsSection.getConfigurationSection(rawKey);
            if (sec == null) {
               continue;
            }
            String displayName = clampDbString(sec.getString("display-name", rawKey), 64, kitKey);
            String iconName = clampDbString(sec.getString("icon", "NETHERITE_CHESTPLATE"), 64, "NETHERITE_CHESTPLATE");
            String updatedBy = clampDbString(sec.getString("updated-by", actor), 64, actor);
            long updatedAt = sec.getLong("updated-at", now);
            String kitYaml = serializeSingleKitToYaml(yamlSource, rawKey);
            records.add(new KitDbRecord(kitKey, displayName, iconName, kitYaml, updatedBy, updatedAt));
         }
      }
      if (records.isEmpty()) {
         this.migrationInProgress.set(false);
         this.sendPath(sender, "messages.migrate-yml-empty", "&cIn &efeatures/duel/kits.yml &cwurden keine Duel-Kits zum Importieren gefunden.");
         return;
      }

      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try {
            ResilientJdbc.executeWithRetry(() -> {
               try (Connection conn = this.openKitDbConnection(targetDb)) {
                  this.ensureKitTable(conn, table);
                  boolean prevAutoCommit = conn.getAutoCommit();
                  conn.setAutoCommit(false);
                  try {
                     if (replace) {
                        try (Statement clearSt = conn.createStatement()) {
                           clearSt.executeUpdate("DELETE FROM `" + table + "`");
                        }
                     }
                     String sql = "INSERT INTO `" + table + "` (kit_key, display_name, icon, kit_yaml, updated_by, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE display_name = VALUES(display_name), icon = VALUES(icon), "
                        + "kit_yaml = VALUES(kit_yaml), updated_by = VALUES(updated_by), updated_at = VALUES(updated_at)";
                     try (PreparedStatement ps = conn.prepareStatement(sql)) {
                        for (KitDbRecord rec : records) {
                           ps.setString(1, rec.kitKey);
                           ps.setString(2, rec.displayName);
                           ps.setString(3, rec.iconName);
                           ps.setString(4, rec.kitYaml);
                           ps.setString(5, rec.updatedBy);
                           ps.setLong(6, rec.updatedAt);
                           ps.addBatch();
                        }
                        ps.executeBatch();
                     }
                     conn.commit();
                  } catch (SQLException ex) {
                     try {
                        conn.rollback();
                     } catch (SQLException ignored) {
                     }
                     throw ex;
                  } finally {
                     try {
                        conn.setAutoCommit(prevAutoCommit);
                     } catch (SQLException ignored) {
                     }
                  }
               }
               return null;
            });

            ClanStorage.DbSettings activeDb = this.dbSettings;
            if (activeDb != null) {
               this.loadKitsFromDatabaseSync(activeDb, this.kitTableName, false);
            }
            if (this.kitsFile.isFile() && this.legacyKitFile.isFile()) {
               this.legacyKitFile.delete();
            }
            int importedCount = records.size();
            this.plugin.getLogger().info("Duel-Kits Migration (yml -> db): " + importedCount + " Kit(s) in Tabelle " + table + (replace ? " (ersetzt)" : "") + " importiert.");
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               String path = replace ? "messages.migrate-yml-to-db-replaced" : "messages.migrate-yml-to-db-done";
               String fallback = replace
                  ? "&a%count% Duel-Kit(s) wurden aus &ekits.yml &ain die Datenbank (&f%table%&a) importiert &7(alte DB-Kits ersetzt)&a."
                  : "&a%count% Duel-Kit(s) wurden aus &ekits.yml &ain die Datenbank (&f%table%&a) importiert.";
               this.send(sender, this.text(path, fallback).replace("%count%", String.valueOf(importedCount)).replace("%table%", table));
            });
         } catch (SQLException ex) {
            String err = ResilientJdbc.describeCompact(ex);
            this.plugin.getLogger().severe("Duel-Kits Migration (yml -> db) fehlgeschlagen: " + err);
            Bukkit.getScheduler().runTask(this.plugin, () -> this.send(
               sender,
               this.text("messages.migrate-failed", "&cDuel-Kit-Migration fehlgeschlagen: &f%error%").replace("%error%", err)
            ));
         } finally {
            this.migrationInProgress.set(false);
         }
      });
   }

   private void migrateKitsDatabaseToYaml(CommandSender sender) {
      ClanStorage.DbSettings targetDb = this.resolveConfiguredDbSettings(true);
      if (targetDb == null) {
         this.sendPath(sender, "messages.migrate-db-not-configured", "&cIn &efeatures/duel/config.yml &cist keine gültige Datenbank konfiguriert.");
         return;
      }
      if (!this.migrationInProgress.compareAndSet(false, true)) {
         this.sendPath(sender, "messages.migrate-already-running", "&eEine Duel-Kit-Migration läuft bereits. Bitte warte einen Moment.");
         return;
      }
      String table = resolveKitTableName(this.config.getString("database.table-prefix", "ga_"));

      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try {
            YamlConfiguration exported = ResilientJdbc.executeWithRetry(() -> {
               try (Connection conn = this.openKitDbConnection(targetDb)) {
                  this.ensureKitTable(conn, table);
                  YamlConfiguration target = new YamlConfiguration();
                  String sql = "SELECT kit_key, display_name, icon, kit_yaml, updated_by, updated_at FROM `" + table + "` ORDER BY kit_key ASC";
                  try (PreparedStatement ps = conn.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
                     while (rs.next()) {
                        String key = rs.getString("kit_key");
                        String display = rs.getString("display_name");
                        String icon = rs.getString("icon");
                        String kitYaml = rs.getString("kit_yaml");
                        String updatedBy = rs.getString("updated_by");
                        long updatedAt = rs.getLong("updated_at");
                        mergeSingleKitFromYaml(target, key, display, icon, kitYaml);
                        String normalized = normalizeKitKey(key);
                        if (normalized != null) {
                           if (updatedBy != null && !updatedBy.isBlank() && !target.contains("kits." + normalized + ".updated-by")) {
                              target.set("kits." + normalized + ".updated-by", updatedBy);
                           }
                           if (updatedAt > 0L && !target.contains("kits." + normalized + ".updated-at")) {
                              target.set("kits." + normalized + ".updated-at", updatedAt);
                           }
                        }
                     }
                  }
                  return target;
               }
            });

            ConfigurationSection sec = exported.getConfigurationSection("kits");
            int exportedCount = sec == null ? 0 : sec.getKeys(false).size();
            if (exportedCount == 0) {
               Bukkit.getScheduler().runTask(this.plugin, () -> this.send(
                  sender,
                  this.text("messages.migrate-db-empty", "&cIn der Datenbank-Tabelle &e%table% &cwurden keine Duel-Kits zum Exportieren gefunden.")
                     .replace("%table%", table)
               ));
               return;
            }
            if (!this.saveKitsYamlFile(exported)) {
               Bukkit.getScheduler().runTask(this.plugin, () -> this.send(
                  sender,
                  this.text("messages.migrate-failed", "&cDuel-Kit-Migration fehlgeschlagen: &f%error%")
                     .replace("%error%", "kits.yml konnte nicht geschrieben werden.")
               ));
               return;
            }
            if (this.kitsFile.isFile() && this.legacyKitFile.isFile()) {
               this.legacyKitFile.delete();
            }
            if (this.dbSettings == null) {
               this.kitConfig = exported;
            }
            this.plugin.getLogger().info("Duel-Kits Migration (db -> yml): " + exportedCount + " Kit(s) aus Tabelle " + table + " nach features/duel/kits.yml exportiert.");
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               this.send(
                  sender,
                  this.text("messages.migrate-db-to-yml-done", "&a%count% Duel-Kit(s) wurden aus der Datenbank (&f%table%&a) nach &ekits.yml &aexportiert.")
                     .replace("%count%", String.valueOf(exportedCount))
                     .replace("%table%", table)
               );
               this.sendPath(
                  sender,
                  "messages.migrate-db-to-yml-hint",
                  "&7Du kannst &ekits.yml &7jetzt bearbeiten und mit &f/dueladmin migrate yml-to-db &7wieder in die Datenbank importieren."
               );
            });
         } catch (SQLException ex) {
            String err = ResilientJdbc.describeCompact(ex);
            this.plugin.getLogger().severe("Duel-Kits Migration (db -> yml) fehlgeschlagen: " + err);
            Bukkit.getScheduler().runTask(this.plugin, () -> this.send(
               sender,
               this.text("messages.migrate-failed", "&cDuel-Kit-Migration fehlgeschlagen: &f%error%").replace("%error%", err)
            ));
         } finally {
            this.migrationInProgress.set(false);
         }
      });
   }

   private void saveKitFromPlayer(Player player, String rawName) {
      String kitKey = normalizeKitKey(rawName);
      if (kitKey == null) {
         this.sendPath(player, "messages.kit-invalid-name", "&cUngültiger Kitname. Erlaubt sind Buchstaben, Zahlen, _ und - (1–32 Zeichen).");
         return;
      }
      String displayName = rawName.trim();
      String iconName = pickKitIcon(player).name();
      String updatedBy = player.getName();
      long updatedAt = System.currentTimeMillis();
      String base = "kits." + kitKey;
      YamlConfiguration targetConfig = this.kitConfig == null ? new YamlConfiguration() : this.kitConfig;
      targetConfig.set(base, null);
      ItemStack[] storage = player.getInventory().getStorageContents();
      for (int slot = 0; slot < STORAGE_SIZE; slot++) {
         targetConfig.set(base + ".inventory." + slot, cloneIfPresent(storage[slot]));
      }
      ItemStack[] armor = player.getInventory().getArmorContents();
      for (int slot = 0; slot < ARMOR_SIZE; slot++) {
         targetConfig.set(base + ".armor." + slot, cloneIfPresent(armor[slot]));
      }
      ItemStack offhand = cloneIfPresent(player.getInventory().getItemInOffHand());
      targetConfig.set(base + ".offhand", offhand);
      targetConfig.set(base + ".display-name", displayName);
      targetConfig.set(base + ".icon", iconName);
      targetConfig.set(base + ".updated-by", updatedBy);
      targetConfig.set(base + ".updated-at", updatedAt);
      this.kitConfig = targetConfig;

      ClanStorage.DbSettings activeDb = this.dbSettings;
      if (activeDb == null) {
         if (!this.saveKitsYamlFile()) {
            this.send(player, "&cDas Duel-Kit konnte nicht gespeichert werden.");
            return;
         }
         this.send(
            player,
            this.text("messages.kit-saved", "&aDein Inventar inklusive Rüstung und Off-Hand wurde als Duel-Kit &e%kit% &agespeichert.")
               .replace("%kit%", displayName)
         );
         return;
      }

      String kitYaml = serializeSingleKitToYaml(targetConfig, kitKey);
      String table = this.kitTableName;
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try {
            ResilientJdbc.executeWithRetry(() -> {
               try (Connection conn = this.openKitDbConnection(activeDb)) {
                  this.ensureKitTable(conn, table);
                  String sql = "INSERT INTO `" + table + "` (kit_key, display_name, icon, kit_yaml, updated_by, updated_at) "
                     + "VALUES (?, ?, ?, ?, ?, ?) "
                     + "ON DUPLICATE KEY UPDATE display_name = VALUES(display_name), icon = VALUES(icon), "
                     + "kit_yaml = VALUES(kit_yaml), updated_by = VALUES(updated_by), updated_at = VALUES(updated_at)";
                  try (PreparedStatement ps = conn.prepareStatement(sql)) {
                     ps.setString(1, kitKey);
                     ps.setString(2, displayName);
                     ps.setString(3, iconName);
                     ps.setString(4, kitYaml);
                     ps.setString(5, updatedBy);
                     ps.setLong(6, updatedAt);
                     ps.executeUpdate();
                  }
               }
               return null;
            });
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               if (player.isOnline()) {
                  this.send(
                     player,
                     this.text("messages.kit-saved", "&aDein Inventar inklusive Rüstung und Off-Hand wurde als Duel-Kit &e%kit% &agespeichert.")
                        .replace("%kit%", displayName)
                  );
               }
            });
         } catch (SQLException ex) {
            this.plugin.getLogger().severe("Duel-Kit '" + kitKey + "' konnte nicht in der Datenbank gespeichert werden: " + ResilientJdbc.describeCompact(ex));
            this.loadKitsFromDatabaseSync(activeDb, table, false);
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               if (player.isOnline()) {
                  this.send(player, "&cDas Duel-Kit konnte nicht in der Datenbank gespeichert werden.");
               }
            });
         }
      });
   }

   private void deleteKitByName(CommandSender sender, String rawName) {
      String kitKey = normalizeKitKey(rawName);
      if (kitKey == null || !this.hasSavedKit(kitKey)) {
         this.send(
            sender,
            this.text("messages.kit-not-found", "&cDuel-Kit &e%kit% &cwurde nicht gefunden.")
               .replace("%kit%", rawName == null ? "" : rawName)
         );
         return;
      }
      String displayName = this.kitDisplayName(kitKey);
      this.kitConfig.set("kits." + kitKey, null);

      ClanStorage.DbSettings activeDb = this.dbSettings;
      if (activeDb == null) {
         if (!this.saveKitsYamlFile()) {
            this.send(sender, "&cDas Duel-Kit konnte nicht gelöscht werden.");
            return;
         }
         this.send(
            sender,
            this.text("messages.kit-deleted", "&eDas Duel-Kit &f%kit% &ewurde gelöscht.")
               .replace("%kit%", displayName)
         );
         return;
      }

      String table = this.kitTableName;
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try {
            ResilientJdbc.executeWithRetry(() -> {
               try (Connection conn = this.openKitDbConnection(activeDb)) {
                  this.ensureKitTable(conn, table);
                  try (PreparedStatement ps = conn.prepareStatement("DELETE FROM `" + table + "` WHERE kit_key = ?")) {
                     ps.setString(1, kitKey);
                     ps.executeUpdate();
                  }
               }
               return null;
            });
            Bukkit.getScheduler().runTask(this.plugin, () -> this.send(
               sender,
               this.text("messages.kit-deleted", "&eDas Duel-Kit &f%kit% &ewurde gelöscht.")
                  .replace("%kit%", displayName)
            ));
         } catch (SQLException ex) {
            this.plugin.getLogger().severe("Duel-Kit '" + kitKey + "' konnte nicht aus der Datenbank gelöscht werden: " + ResilientJdbc.describeCompact(ex));
            this.loadKitsFromDatabaseSync(activeDb, table, false);
            Bukkit.getScheduler().runTask(this.plugin, () -> this.send(sender, "&cDas Duel-Kit konnte nicht aus der Datenbank gelöscht werden."));
         }
      });
   }

   private static Material pickKitIcon(Player player) {
      ItemStack main = player.getInventory().getItemInMainHand();
      if (!isEmpty(main)) {
         return main.getType();
      }
      ItemStack chest = player.getInventory().getChestplate();
      if (!isEmpty(chest)) {
         return chest.getType();
      }
      for (ItemStack item : player.getInventory().getStorageContents()) {
         if (!isEmpty(item)) {
            return item.getType();
         }
      }
      return Material.NETHERITE_CHESTPLATE;
   }

   private Material kitIcon(String kitKey) {
      String raw = this.kitConfig == null ? null : this.kitConfig.getString("kits." + kitKey + ".icon", "NETHERITE_CHESTPLATE");
      Material mat = raw == null ? null : Material.matchMaterial(raw);
      return (mat == null || mat.isAir() || !mat.isItem()) ? Material.NETHERITE_CHESTPLATE : mat;
   }

   private int countKitItems(String kitKey) {
      if (this.kitConfig == null) {
         return 0;
      }
      String base = "kits." + kitKey;
      int count = 0;
      for (int slot = 0; slot < STORAGE_SIZE; slot++) {
         if (!isEmpty(this.kitConfig.getItemStack(base + ".inventory." + slot))) {
            count++;
         }
      }
      for (int slot = 0; slot < ARMOR_SIZE; slot++) {
         if (!isEmpty(this.kitConfig.getItemStack(base + ".armor." + slot))) {
            count++;
         }
      }
      if (!isEmpty(this.kitConfig.getItemStack(base + ".offhand"))) {
         count++;
      }
      return count;
   }

   private void applySavedKit(Player player, String kitKey) {
      String base = "kits." + kitKey;
      ItemStack[] storage = new ItemStack[STORAGE_SIZE];
      for (int slot = 0; slot < STORAGE_SIZE; slot++) {
         storage[slot] = cloneIfPresent(this.kitConfig.getItemStack(base + ".inventory." + slot));
      }
      ItemStack[] armor = new ItemStack[ARMOR_SIZE];
      for (int slot = 0; slot < ARMOR_SIZE; slot++) {
         armor[slot] = cloneIfPresent(this.kitConfig.getItemStack(base + ".armor." + slot));
      }
      ItemStack offhand = cloneIfPresent(this.kitConfig.getItemStack(base + ".offhand"));
      player.getInventory().clear();
      player.getInventory().setStorageContents(storage);
      player.getInventory().setArmorContents(armor);
      player.getInventory().setItemInOffHand(offhand == null ? new ItemStack(Material.AIR) : offhand);
      player.updateInventory();
   }

   // ------------------------------------------------------------------ Crash-Safe Backups (features/duel/backups/)

   private File backupFileFor(UUID playerId) {
      return new File(this.backupsDir, playerId.toString() + ".yml");
   }

   private void saveBackupToDisk(UUID playerId, PlayerSnapshot snap) {
      this.writeBackupYaml(playerId, snap, true);
   }

   private void saveReturnOnlyBackup(UUID playerId, PlayerSnapshot snap) {
      this.writeBackupYaml(playerId, snap, false);
   }

   private void writeBackupYaml(UUID playerId, PlayerSnapshot snap, boolean includeItems) {
      try {
         if (!this.backupsDir.isDirectory() && !this.backupsDir.mkdirs()) {
            return;
         }
         YamlConfiguration data = new YamlConfiguration();
         data.set("restore-items", includeItems);
         snap.writeToYaml(data, includeItems);
         data.save(this.backupFileFor(playerId));
      } catch (IOException ex) {
         this.plugin.getLogger().warning("Duel-Backup für " + playerId + " konnte nicht gespeichert werden: " + ex.getMessage());
      }
   }

   private void deleteBackup(UUID playerId) {
      File file = this.backupFileFor(playerId);
      if (file.isFile()) {
         file.delete();
      }
   }

   // ------------------------------------------------------------------ Utilities & Inner Types

   private static Player resolvePlayerAttacker(Entity damager) {
      if (damager instanceof Player player) {
         return player;
      }
      if (damager instanceof Projectile proj && proj.getShooter() instanceof Player shooter) {
         return shooter;
      }
      if (damager instanceof org.bukkit.entity.TNTPrimed tnt && tnt.getSource() instanceof Player source) {
         return source;
      }
      if (damager instanceof org.bukkit.entity.AreaEffectCloud cloud && cloud.getSource() instanceof Player source) {
         return source;
      }
      return null;
   }

   private static boolean isEmpty(ItemStack item) {
      return item == null || item.getType().isAir();
   }

   private static ItemStack cloneIfPresent(ItemStack item) {
      return isEmpty(item) ? null : item.clone();
   }

   private static ItemStack[] cloneArray(ItemStack[] source, int size) {
      ItemStack[] out = new ItemStack[size];
      if (source != null) {
         for (int i = 0; i < Math.min(size, source.length); i++) {
            out[i] = cloneIfPresent(source[i]);
         }
      }
      return out;
   }

   private static ItemStack createItem(Material material, String name, List<String> lore) {
      ItemStack stack = new ItemStack(material);
      ItemMeta meta = stack.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(color(name));
         meta.setLore(lore.stream().map(FeatureModule::color).toList());
         stack.setItemMeta(meta);
      }
      return stack;
   }

   public enum DuelMode {
      STANDARD("Standard (Items verlieren)"),
      STANDARD_KEEP("Standard (Keep-Inventory)"),
      KIT("Kit-Modus");

      final String displayName;

      DuelMode(String displayName) {
         this.displayName = displayName;
      }

      boolean restoresInventoryOnEnd() {
         return this == KIT || this == STANDARD_KEEP;
      }
   }

   private record ArenaBlockPos(int x, int y, int z) {
   }

   private record DuelInvite(
      UUID challengerUuid,
      String challengerName,
      UUID targetUuid,
      String targetName,
      DuelMode mode,
      String kitKey,
      long expiresAt
   ) {
   }

   private static final class ActiveDuel {
      final int arenaIndex;
      final int centerX;
      final int centerZ;
      final int radius;
      final DuelMode mode;
      final UUID player1;
      final UUID player2;
      final PlayerSnapshot snapshot1;
      final PlayerSnapshot snapshot2;
      final Set<ArenaBlockPos> placedBlocks = ConcurrentHashMap.newKeySet();
      volatile boolean fighting = false;
      volatile boolean finished = false;
      BukkitTask countdownTask;

      ActiveDuel(int arenaIndex, int centerX, int centerZ, int radius, DuelMode mode,
                 UUID player1, UUID player2, PlayerSnapshot snapshot1, PlayerSnapshot snapshot2) {
         this.arenaIndex = arenaIndex;
         this.centerX = centerX;
         this.centerZ = centerZ;
         this.radius = radius;
         this.mode = mode;
         this.player1 = player1;
         this.player2 = player2;
         this.snapshot1 = snapshot1;
         this.snapshot2 = snapshot2;
      }

      boolean contains(UUID id) {
         return this.player1.equals(id) || this.player2.equals(id);
      }

      UUID opponentOf(UUID id) {
         return this.player1.equals(id) ? this.player2 : this.player1;
      }

      PlayerSnapshot snapshotOf(UUID id) {
         return this.player1.equals(id) ? this.snapshot1 : this.snapshot2;
      }
   }

   private record SpectatorState(UUID spectatorId, ActiveDuel duel, PlayerSnapshot snapshot) {
   }

   private record PendingRespawn(Location spectateLocation, PlayerSnapshot snapshot, String winnerName, int postSeconds) {
   }

   private static final class PostDuelState {
      final UUID playerId;
      final PlayerSnapshot snapshot;
      final boolean restoreKitItems;
      final DuelMode mode;
      final int centerX;
      final int centerZ;
      final int radius;
      final Set<ArenaBlockPos> placedBlocks;
      BukkitTask returnTask;

      PostDuelState(UUID playerId, PlayerSnapshot snapshot, boolean restoreKitItems, DuelMode mode, int centerX, int centerZ, int radius, Set<ArenaBlockPos> placedBlocks) {
         this.playerId = playerId;
         this.snapshot = snapshot;
         this.restoreKitItems = restoreKitItems;
         this.mode = mode;
         this.centerX = centerX;
         this.centerZ = centerZ;
         this.radius = radius;
         this.placedBlocks = placedBlocks;
      }
   }

   private static final class PlayerSnapshot {
      final String playerName;
      final Location returnLocation;
      final ItemStack[] storage;
      final ItemStack[] armor;
      final ItemStack offhand;
      final int level;
      final float exp;
      final double health;
      final int foodLevel;
      final float saturation;
      final List<PotionEffect> effects;
      final GameMode gameMode;
      final boolean allowFlight;
      final boolean wasFlying;

      PlayerSnapshot(
         String playerName,
         Location returnLocation,
         ItemStack[] storage,
         ItemStack[] armor,
         ItemStack offhand,
         int level,
         float exp,
         double health,
         int foodLevel,
         float saturation,
         Collection<PotionEffect> effects,
         GameMode gameMode,
         boolean allowFlight,
         boolean wasFlying
      ) {
         this.playerName = playerName;
         this.returnLocation = returnLocation;
         this.storage = storage;
         this.armor = armor;
         this.offhand = offhand;
         this.level = level;
         this.exp = exp;
         this.health = health;
         this.foodLevel = foodLevel;
         this.saturation = saturation;
         this.effects = new ArrayList<>(effects);
         this.gameMode = gameMode;
         this.allowFlight = allowFlight;
         this.wasFlying = wasFlying;
      }

      static PlayerSnapshot capture(Player player) {
         return new PlayerSnapshot(
            player.getName(),
            player.getLocation().clone(),
            cloneArray(player.getInventory().getStorageContents(), STORAGE_SIZE),
            cloneArray(player.getInventory().getArmorContents(), ARMOR_SIZE),
            cloneIfPresent(player.getInventory().getItemInOffHand()),
            player.getLevel(),
            player.getExp(),
            player.getHealth(),
            player.getFoodLevel(),
            player.getSaturation(),
            player.getActivePotionEffects(),
            player.getGameMode(),
            player.getAllowFlight(),
            player.isFlying()
         );
      }

      void writeToYaml(YamlConfiguration data, boolean includeItems) {
         if (this.returnLocation != null && this.returnLocation.getWorld() != null) {
            data.set("return.world", this.returnLocation.getWorld().getName());
            data.set("return.x", this.returnLocation.getX());
            data.set("return.y", this.returnLocation.getY());
            data.set("return.z", this.returnLocation.getZ());
            data.set("return.yaw", this.returnLocation.getYaw());
            data.set("return.pitch", this.returnLocation.getPitch());
         }
         data.set("gamemode", this.gameMode.name());
         data.set("allow-flight", this.allowFlight);
         data.set("was-flying", this.wasFlying);
         if (includeItems) {
            for (int i = 0; i < STORAGE_SIZE; i++) {
               data.set("inventory." + i, cloneIfPresent(this.storage[i]));
            }
            for (int i = 0; i < ARMOR_SIZE; i++) {
               data.set("armor." + i, cloneIfPresent(this.armor[i]));
            }
            data.set("offhand", cloneIfPresent(this.offhand));
            data.set("level", this.level);
            data.set("exp", this.exp);
            data.set("health", this.health);
            data.set("food", this.foodLevel);
            data.set("saturation", this.saturation);
         }
      }

      static PlayerSnapshot fromYaml(YamlConfiguration data, String playerName) {
         Location ret = null;
         String worldName = data.getString("return.world");
         if (worldName != null) {
            World world = Bukkit.getWorld(worldName);
            if (world != null) {
               ret = new Location(
                  world,
                  data.getDouble("return.x"),
                  data.getDouble("return.y"),
                  data.getDouble("return.z"),
                  (float) data.getDouble("return.yaw"),
                  (float) data.getDouble("return.pitch")
               );
            }
         }
         ItemStack[] storage = new ItemStack[STORAGE_SIZE];
         for (int i = 0; i < STORAGE_SIZE; i++) {
            storage[i] = cloneIfPresent(data.getItemStack("inventory." + i));
         }
         ItemStack[] armor = new ItemStack[ARMOR_SIZE];
         for (int i = 0; i < ARMOR_SIZE; i++) {
            armor[i] = cloneIfPresent(data.getItemStack("armor." + i));
         }
         ItemStack offhand = cloneIfPresent(data.getItemStack("offhand"));
         GameMode gm = GameMode.SURVIVAL;
         try {
            gm = GameMode.valueOf(data.getString("gamemode", "SURVIVAL"));
         } catch (IllegalArgumentException ignored) {
         }
         return new PlayerSnapshot(
            playerName,
            ret,
            storage,
            armor,
            offhand,
            data.getInt("level", 0),
            (float) data.getDouble("exp", 0.0),
            data.getDouble("health", 20.0),
            data.getInt("food", 20),
            (float) data.getDouble("saturation", 5.0),
            List.of(),
            gm,
            data.getBoolean("allow-flight", false),
            data.getBoolean("was-flying", false)
         );
      }
   }

   private static final class DuelGuiHolder implements InventoryHolder {
      final UUID targetUuid;
      final String targetName;
      Inventory inventory;

      DuelGuiHolder(UUID targetUuid, String targetName) {
         this.targetUuid = targetUuid;
         this.targetName = targetName;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private static final class DuelStandardGuiHolder implements InventoryHolder {
      final UUID targetUuid;
      final String targetName;
      Inventory inventory;

      DuelStandardGuiHolder(UUID targetUuid, String targetName) {
         this.targetUuid = targetUuid;
         this.targetName = targetName;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private static final class DuelKitGuiHolder implements InventoryHolder {
      final UUID targetUuid;
      final String targetName;
      final Map<Integer, String> kitsBySlot = new HashMap<>();
      int backSlot = -1;
      Inventory inventory;

      DuelKitGuiHolder(UUID targetUuid, String targetName) {
         this.targetUuid = targetUuid;
         this.targetName = targetName;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   /** Erzeugt eine komplett flache Welt ohne Strukturen, Bäume oder Höhlen (Oberfläche bei Y=64). */
   private static final class DuelFlatChunkGenerator extends ChunkGenerator {
      @Override
      public void generateNoise(WorldInfo worldInfo, Random random, int chunkX, int chunkZ, ChunkData chunkData) {
         int minY = worldInfo.getMinHeight();
         for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
               chunkData.setBlock(x, minY, z, Material.BEDROCK);
               for (int y = minY + 1; y < ARENA_FLOOR_Y - 1; y++) {
                  chunkData.setBlock(x, y, z, Material.STONE);
               }
               chunkData.setBlock(x, ARENA_FLOOR_Y - 1, z, Material.DIRT);
               chunkData.setBlock(x, ARENA_FLOOR_Y, z, Material.GRASS_BLOCK);
            }
         }
      }
   }
}
