package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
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
import de.greenattack.system.features.ClanStorage.DbSettings;
import de.greenattack.system.features.ClanStorage.SqlClanStorage;
import de.greenattack.system.features.ClanStorage.YamlClanStorage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Clan-System mit Datenbank (MySQL/MariaDB): Rollen mit Gewichtung und Rechten, Clan-Homes (auch serverübergreifend),
 * Beitrittsmodus, Clan-Menü, Clan-Chat, Tag-Farben gegen Kristalle und LuckPerms-Tag-Suffix.
 */
public final class ClanFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   static final String ADMIN_PERMISSION = "system.clan.admin";
   static final String USE_PERMISSION = "system.clan.use";
   static final String CLAN_HOME_MOB_PERMISSION = "system.clan.home.mob";
   static final String CREATE_PERMISSION = "system.clan.create";
   static final String COLOR_PERMISSION = "system.clan.color";
   static final String DELETE_CONFIRM_BYPASS_PERMISSION = "clan.delete.confirm.bypass";
   private static final String VELOCITY_CONNECT_CHANNEL = "BungeeCord";
   private static final int CLAN_SUFFIX_PRIORITY = 0;
   private static final long DELETE_CONFIRM_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(60L);
   private static final long PENDING_HOME_TP_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(30L);
   private final Map<String, PendingAdminDisband> pendingAdminDisbands = new ConcurrentHashMap<>();

   static final Map<String, String> NAMED_COLORS = new java.util.LinkedHashMap<>();

   static {
      NAMED_COLORS.put("black", "0");
      NAMED_COLORS.put("dark_blue", "1");
      NAMED_COLORS.put("dark_green", "2");
      NAMED_COLORS.put("dark_aqua", "3");
      NAMED_COLORS.put("dark_red", "4");
      NAMED_COLORS.put("dark_purple", "5");
      NAMED_COLORS.put("gold", "6");
      NAMED_COLORS.put("gray", "7");
      NAMED_COLORS.put("dark_gray", "8");
      NAMED_COLORS.put("blue", "9");
      NAMED_COLORS.put("green", "a");
      NAMED_COLORS.put("aqua", "b");
      NAMED_COLORS.put("red", "c");
      NAMED_COLORS.put("pink", "d");
      NAMED_COLORS.put("light_purple", "d");
      NAMED_COLORS.put("yellow", "e");
      NAMED_COLORS.put("white", "f");
   }

   private static final long TRESOR_LEASE_MS = TimeUnit.SECONDS.toMillis(90L);
   private static final String PAPER_TRESOR_PREFIX = "PAPER_B64:";
   private final NamespacedKey tresorNavKey;
   private final ScheduledThreadPoolExecutor worker;
   private final Object storageLock = new Object();
   private final Map<UUID, Invite> invites = new ConcurrentHashMap<>();
   private final Map<UUID, Prompt> prompts = new ConcurrentHashMap<>();
   private final Map<UUID, PendingDeleteConfirmation> pendingDeleteConfirmations = new ConcurrentHashMap<>();
   private final Map<UUID, CompletableFuture<Void>> suffixUpdates = new ConcurrentHashMap<>();
   private final Map<UUID, Long> suffixRevisions = new ConcurrentHashMap<>();
   private final Map<TresorKey, TresorHolder> activeTresors = new ConcurrentHashMap<>();
   private ScheduledFuture<?> refreshFuture;
   private volatile boolean shuttingDown;
   private ClanStorage storage;
   private String storageSignature = "";
   private volatile DbSettings dbSettings;
   private volatile Defaults defaults = new Defaults(1000, 1, new LinkedHashSet<>(List.of("members_view", "roles_view", "home_use")));
   private volatile Snapshot snapshot = Snapshot.empty(this.defaults);
   private volatile String bracketColor = "§7";
   private volatile boolean chatListenerActive;
   private volatile boolean snapshotLoaded;
   private volatile long lastRefreshTriggerMillis;
   private volatile Map<String, Integer> remoteClanChunkCounts = Map.of();
   private volatile Map<String, Integer> lastPublishedLocalChunkCounts = null;
   private int refreshFailures;
   private Object placeholderExpansion;
   private ClanMenus menus;
   private ClanSubgroupManager subgroupManager;
   private boolean luckPermsWarningLogged;

   static final class Invite {
      final String clanKey;
      final String clanName;
      final String inviterName;
      final long expiresAt;

      Invite(String clanKey, String clanName, String inviterName, long expiresAt) {
         this.clanKey = clanKey;
         this.clanName = clanName;
         this.inviterName = inviterName;
         this.expiresAt = expiresAt;
      }
   }

   static final class Prompt {
      final String type;
      final String context;
      final long createdAt = System.currentTimeMillis();

      Prompt(String type, String context) {
         this.type = type;
         this.context = context;
      }
   }

   private record PendingDeleteConfirmation(String clanKey, long clanCreatedAt, long expiresAt) {
   }

   private record PendingAdminDisband(String clanKey, String clanName, long clanCreatedAt, long expiresAt) {
   }

   static final class Res {
      final String status;
      final String a;
      final String b;

      Res(String status, String a, String b) {
         this.status = status;
         this.a = a;
         this.b = b;
      }
   }

   private interface StorageTask<T> {
      T run(ClanStorage storage) throws Exception;
   }

   public ClanFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "clans");
      this.tresorNavKey = new NamespacedKey(plugin, "clan_tresor_nav");
      this.worker = new ScheduledThreadPoolExecutor(1, runnable -> {
         Thread thread = new Thread(runnable, "GreenAttack-Clans");
         thread.setDaemon(true);
         return thread;
      });
      this.worker.setKeepAliveTime(30L, TimeUnit.SECONDS);
      this.worker.allowCoreThreadTimeOut(true);

      try {
         boolean configChanged = ConfigDefaults.merge(plugin, this.config, "features/clans/config.yml");
         configChanged |= this.removeLegacyVerificationSettings();
         configChanged |= this.migrateLegacyColorMessages();
         if (configChanged) {
            this.save();
            plugin.getLogger().info("Clan-System: fehlende Einträge wurden in features/clans/config.yml ergänzt.");
         }
         for (String name : new String[] {"clan", "clanadmin"}) {
            PluginCommand command = plugin.getCommand(name);
            if (command == null) {
               plugin.getLogger().warning("Befehl /" + name + " fehlt in der plugin.yml, Clan-System ist unvollständig.");
            } else {
               command.setExecutor(this);
               command.setTabCompleter(this);
            }
         }

         this.subgroupManager = new ClanSubgroupManager(plugin, this.config.getBoolean("subgroups.enabled", true));
         this.applyConfig();
         int interval = Math.max(5, this.config.getInt("cache-refresh-seconds", 30));
         this.refreshFuture = this.worker.scheduleWithFixedDelay(this::refreshTask, 3L, interval, TimeUnit.SECONDS);
         this.registerListeners();
         this.registerPlaceholderExpansion();
      } catch (Throwable throwable) {
         plugin.getLogger().log(Level.SEVERE, "Clan-System konnte nicht vollständig gestartet werden", throwable);
      }
   }

   public void reloadFeature() {
      super.reload();
      if (this.subgroupManager != null) {
         this.subgroupManager.reloadConfig(this.config.getBoolean("subgroups.enabled", true));
      }
      if (this.migrateLegacyColorMessages()) {
         this.save();
      }
      this.applyConfig();
      if (!this.isEnabled()) {
         for (TresorHolder holder : new ArrayList<>(this.activeTresors.values())) {
            this.closeClanTresors(holder.clanKey, false);
         }
         if (this.subgroupManager != null) {
            this.subgroupManager.configureDatabase(null);
         }
         KontoFeature kontoDisabled = this.plugin.getKontoFeature();
         if (kontoDisabled != null) {
            kontoDisabled.configureClanDatabase(null);
         }
         this.unregisterPlaceholderExpansion();
      } else if (this.placeholderExpansion == null) {
         this.registerPlaceholderExpansion();
      }
      this.triggerAsyncRefresh(0L);
   }

   // ------------------------------------------------------------------ Start / Konfiguration

   public DbSettings getDatabaseSettings() {
      return this.isEnabled() ? this.dbSettings : null;
   }

   private void applyConfig() {
      this.dbSettings = DbSettings.fromConfig(this.config.getBoolean("database.enabled", false),
         this.config.getString("database.type", "mysql"),
         this.config.getString("database.jdbc-url", ""),
         this.config.getString("database.host", "localhost"),
         this.config.getInt("database.port", 3306),
         this.config.getString("database.name", ""),
         this.config.getString("database.user", ""),
         this.config.getString("database.password", ""),
         this.config.getString("database.table-prefix", "ga_"));
      this.bracketColor = color(this.config.getString("bracket-color", "&7"));
      if (this.subgroupManager != null) {
         this.subgroupManager.configureDatabase(this.dbSettings);
      }
      KontoFeature konto = this.plugin.getKontoFeature();
      if (konto != null) {
         konto.configureClanDatabase(this.isEnabled() ? this.dbSettings : null);
      }

      int ownerWeight = Math.max(10, this.config.getInt("owner-weight", 1000));
      int memberWeight = Math.max(0, Math.min(ownerWeight - 2, this.config.getInt("member-weight", 1)));
      Set<String> memberPermissions = new LinkedHashSet<>();
      for (String entry : this.config.getStringList("default-member-permissions")) {
         String key = entry == null ? "" : entry.trim().toLowerCase(Locale.ROOT);
         if (ClanModel.PERMISSIONS.contains(key)) {
            memberPermissions.add(key);
         }
      }
      this.defaults = new Defaults(ownerWeight, memberWeight, memberPermissions);
   }

   private boolean migrateLegacyColorMessages() {
      String colorDone = this.config.getString("messages.color-done");
      if (colorDone != null && (colorDone.contains("%cost% Kristalle") || colorDone.contains("%cost% kristalle"))) {
         this.config.set("messages.color-done", colorDone.replace("%cost% Kristalle", "%cost%").replace("%cost% kristalle", "%cost%"));
         return true;
      }
      return false;
   }

   private boolean removeLegacyVerificationSettings() {
      boolean changed = false;
      for (String path : new String[] {
         "unverify-on-tag-change", "messages.tag-unverified", "messages.unverified-done", "messages.unverified-notify",
         "messages.usage-unverify", "messages.usage-verify", "messages.verified-done", "messages.verified-no",
         "messages.verified-notify", "messages.verified-yes"
      }) {
         if (this.config.contains(path)) {
            this.config.set(path, null);
            changed = true;
         }
      }

      if (this.config.getString("messages.created", "").toLowerCase(Locale.ROOT).contains("verifiz")) {
         this.config.set("messages.created", "&aDer Clan &e%clan% &awurde gegründet. Dein Tag ist jetzt sichtbar. Öffne das Clan-Menü mit &f/clan&a.");
         changed = true;
      }
      if (this.config.getString("messages.created-notify", "").toLowerCase(Locale.ROOT).contains("verifiz")) {
         this.config.set("messages.created-notify", "&e%player% &7hat den Clan &e%clan% &7[%tag%] gegründet.");
         changed = true;
      }
      if (this.config.getString("messages.usage-admin", "").toLowerCase(Locale.ROOT).contains("verify")) {
         this.config.set("messages.usage-admin", "&7Verwendung: &f/clanadmin <disband <Clan> [confirm] | kick <Spieler> | settag <Clan> <Tag> | setcolor <Clan> <Farbe>>");
         changed = true;
      }
      if (this.config.getString("messages.info-status", "").contains("%status%")) {
         this.config.set("messages.info-status", "&7Gegründet: &f%created% &8| &7Beitritt: &f%mode%");
         changed = true;
      }
      return changed;
   }

   private ClanStorage currentStorage() {
      DbSettings db = this.dbSettings;
      Defaults current = this.defaults;
      String defaultsPart = "|" + current.ownerWeight + "|" + current.memberWeight + "|" + ClanModel.joinPermissions(current.memberPermissions);
      if (db == null) {
         File localFile = this.featureFile("clans.yml");
         String signature = "yaml|" + localFile.getAbsolutePath() + defaultsPart;
         synchronized (this.storageLock) {
            if (this.storage == null || !signature.equals(this.storageSignature)) {
               this.storage = new YamlClanStorage(localFile, current);
               this.storageSignature = signature;
               this.plugin.getLogger().info("Clan-System läuft lokal (features/clans/clans.yml). Für serverübergreifende Clans database.enabled in features/clans/config.yml aktivieren.");
            }
            return this.storage;
         }
      }
      String signature = db.signature() + defaultsPart;
      synchronized (this.storageLock) {
         if (this.storage == null || !signature.equals(this.storageSignature)) {
            this.storage = new SqlClanStorage(db, current);
            this.storageSignature = signature;
            this.plugin.getLogger().info("Clan-System nutzt die Datenbank " + db.describe() + ".");
         }
         return this.storage;
      }
   }

   private void refreshTask() {
      ClanStorage current = this.currentStorage();
      if (current == null) {
         return;
      }
      try {
         this.publishSnapshot(current.loadSnapshot());
         if (this.subgroupManager != null) {
            this.subgroupManager.syncFromDatabaseBlocking();
         }
         this.syncClanChunkCountsBlocking(current, false);
         if (this.refreshFailures >= 3) {
            this.plugin.getLogger().info("Clan-System: Datenbankverbindung wiederhergestellt.");
         }
         this.refreshFailures = 0;
      } catch (Exception exception) {
         this.refreshFailures++;
         if (ResilientJdbc.isTransientConnectionError(exception)) {
            if (this.refreshFailures == 3 || this.refreshFailures % 20 == 0) {
               this.plugin.getLogger().warning(
                  "Clan-System: Datenbank vorübergehend nicht erreichbar (" + ResilientJdbc.describeCompact(exception) + ") — Zwischenspeicher bleibt aktiv."
               );
            }
         } else if (this.refreshFailures == 1 || this.refreshFailures % 20 == 0) {
            this.plugin.getLogger().log(Level.WARNING, "Clan-System: Daten konnten nicht aus der Datenbank geladen werden", exception);
         }
      }
   }

   private void publishSnapshot(Snapshot updated) {
      this.snapshot = updated;
      this.snapshotLoaded = true;
      if (this.plugin.isEnabled()) {
         Bukkit.getScheduler().runTask(this.plugin, () -> {
            this.syncLuckPermsSuffixes(updated);
            ClaimFeature claimFeature = this.plugin.getClaimFeature();
            if (claimFeature != null && this.isEnabled()) {
               claimFeature.pruneOrphanClanChunks(updated.clans.keySet());
            }
            if (this.subgroupManager != null && this.isEnabled()) {
               this.subgroupManager.pruneOrphanClans(updated.clans.keySet());
            }
         });
      }
   }

   public String clanKeyOf(UUID playerId) {
      MemberData member = playerId == null ? null : this.snapshot.members.get(playerId);
      return member == null ? null : member.clanKey;
   }

   boolean isClanChunkSettingEnabled(String clanKey, String setting) {
      ClaimFeature claimFeature = this.plugin.getClaimFeature();
      return claimFeature != null && claimFeature.isClanSettingEnabled(clanKey, setting);
   }

   boolean toggleClanChunkSetting(String clanKey, String setting) {
      ClaimFeature claimFeature = this.plugin.getClaimFeature();
      return claimFeature != null && claimFeature.toggleClanSetting(clanKey, setting);
   }

   boolean setClanChunkSetting(String clanKey, String setting, boolean enabled) {
      ClaimFeature claimFeature = this.plugin.getClaimFeature();
      return claimFeature != null && claimFeature.setClanSetting(clanKey, setting, enabled);
   }

   private void triggerAsyncRefresh(long minIntervalMillis) {
      if (this.currentStorage() == null) {
         return;
      }
      long now = System.currentTimeMillis();
      if (now - this.lastRefreshTriggerMillis < minIntervalMillis) {
         return;
      }
      this.lastRefreshTriggerMillis = now;
      this.worker.execute(this::refreshTask);
   }

   private String resolveServerId() {
      String configured = this.config.getString("server-id", "");
      if (configured != null && !configured.trim().isEmpty()) {
         return configured.trim();
      }
      String dbConfigured = this.config.getString("database.server-id", "");
      if (dbConfigured != null && !dbConfigured.trim().isEmpty()) {
         return dbConfigured.trim();
      }
      TeleportFeature tp = this.plugin.getTeleportFeature();
      if (tp != null && !tp.getLocalServerId().isEmpty()) {
         return tp.getLocalServerId();
      }
      String homeServerId = this.plugin.getHomeDatabaseServerId();
      return homeServerId == null ? "" : homeServerId.trim();
   }

   void notifyLocalClanChunksChanged() {
      ClanStorage current = this.currentStorage();
      if (current == null || this.shuttingDown) {
         return;
      }
      this.worker.execute(() -> {
         try {
            this.syncClanChunkCountsBlocking(current, true);
         } catch (Exception ignored) {
         }
      });
   }

   private void syncClanChunkCountsBlocking(ClanStorage current, boolean forcePublish) throws Exception {
      if (current == null) {
         return;
      }
      String serverId = this.resolveServerId();
      if (serverId.isEmpty()) {
         serverId = "server-" + this.plugin.getServer().getPort();
      }
      ClaimFeature claimFeature = this.plugin.getClaimFeature();
      Map<String, Integer> localCounts = claimFeature == null ? Map.of() : claimFeature.snapshotTotalClanChunkCounts();
      if (forcePublish || this.lastPublishedLocalChunkCounts == null || !localCounts.equals(this.lastPublishedLocalChunkCounts)) {
         current.syncServerChunkCounts(serverId, localCounts);
         this.lastPublishedLocalChunkCounts = Map.copyOf(localCounts);
      }
      Map<String, Integer> remote = current.loadRemoteChunkCounts(serverId);
      this.remoteClanChunkCounts = remote == null ? Map.of() : Map.copyOf(remote);
   }

   void refreshHomesBefore(Player player, Runnable after) {
      if (this.currentStorage() == null) {
         this.finish(after);
         return;
      }
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         this.publishSnapshot(fresh);
         return fresh;
      }, fresh -> this.finish(after));
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void onPlayerJoin(PlayerJoinEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player player = event.getPlayer();
      UUID id = player.getUniqueId();
      String currentName = player.getName();
      if (this.snapshotLoaded) {
         if (this.reconcileLuckPermsSuffix(id, this.snapshot, false)) {
            this.save();
         }
      }
      ClanStorage current = this.currentStorage();
      if (current != null && currentName != null && !currentName.isBlank()) {
         this.worker.execute(() -> {
            try {
               if (current.updateMemberName(id, currentName)) {
                  this.publishSnapshot(current.loadSnapshot());
               }
            } catch (Exception ignored) {
            }
         });
      }
      this.triggerAsyncRefresh(1000L);
      this.checkPendingHomeTeleport(player);
   }

   @EventHandler
   public void onPlayerQuit(PlayerQuitEvent event) {
      UUID id = event.getPlayer().getUniqueId();
      this.invites.remove(id);
      this.prompts.remove(id);
      this.pendingDeleteConfirmations.remove(id);
      this.pendingAdminDisbands.remove(id.toString());
   }

   private void checkPendingHomeTeleport(Player player) {
      if (this.dbSettings == null || !this.isEnabled()) {
         return;
      }
      final ClanStorage current = this.currentStorage();
      final UUID id = player.getUniqueId();
      final String localServer = this.resolveServerId();
      this.worker.execute(() -> {
         try {
            PendingHomeTeleport pending = current.consumePendingTeleport(id, localServer);
            if (pending == null) {
               return;
            }
            Snapshot fresh = current.loadSnapshot();
            this.publishSnapshot(fresh);
            HomeData home = fresh.home(pending.clanKey(), pending.homeName());
            if (home == null) {
               return;
            }
            Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
               if (!player.isOnline()) {
                  return;
               }
               this.teleportToLocalHome(player, home);
               TeleportFeature teleportFeature = this.plugin.getTeleportFeature();
               if (teleportFeature != null) {
                  teleportFeature.deliverCrossServerMobsAsync(player, player.getLocation());
               }
            }, 2L);
         } catch (Exception exception) {
            if (ResilientJdbc.isTransientConnectionError(exception)) {
               this.plugin.getLogger().warning(
                  "Ausstehender Clan-Home-Teleport vorübergehend nicht abrufbar (" + ResilientJdbc.describeCompact(exception) + ")."
               );
            } else {
               this.plugin.getLogger().log(Level.WARNING, "Ausstehender Clan-Home-Teleport konnte nicht geladen werden", exception);
            }
         }
      });
   }

   private void syncLuckPermsSuffixes(Snapshot current) {
      Set<UUID> candidates = new LinkedHashSet<>();
      for (Player player : Bukkit.getOnlinePlayers()) {
         candidates.add(player.getUniqueId());
      }
      org.bukkit.configuration.ConfigurationSection applied = this.config.getConfigurationSection("luckperms-suffix.applied");
      if (applied != null) {
         for (String rawId : applied.getKeys(false)) {
            try {
               candidates.add(UUID.fromString(rawId));
            } catch (IllegalArgumentException ignored) {
               this.plugin.getLogger().warning("Ungültige UUID in luckperms-suffix.applied: " + rawId);
            }
         }
      }
      boolean anyChanged = false;
      for (UUID id : candidates) {
         anyChanged |= this.reconcileLuckPermsSuffix(id, current, true);
      }
      if (anyChanged) {
         this.save();
      }
   }

   private boolean reconcileLuckPermsSuffix(UUID playerId, Snapshot current, boolean deferSave) {
      if (!this.plugin.getServer().getPluginManager().isPluginEnabled("LuckPerms")) {
         if (this.config.getBoolean("luckperms-suffix.enabled", true) && !this.luckPermsWarningLogged) {
            this.plugin.getLogger().warning("Clan-Suffixe sind aktiviert, aber LuckPerms ist nicht verfügbar.");
            this.luckPermsWarningLogged = true;
         }
         return false;
      }

      String previous = this.config.getString("luckperms-suffix.applied." + playerId);
      String desired = null;
      MemberData member = current.members.get(playerId);
      ClanData clan = member == null ? null : current.clans.get(member.clanKey);
      if (this.isEnabled() && this.config.getBoolean("luckperms-suffix.enabled", true) && clan != null) {
         String format = this.config.getString("luckperms-suffix.format", " [%tag%]");
         String coloredTag = this.styledTag(clan) + "§r";
         String suffix = color(format.replace("%tag%", coloredTag));
         if (!suffix.isEmpty()) {
            desired = suffix;
         }
      }
      if (Objects.equals(previous, desired)) {
         return false;
      }

      String path = "luckperms-suffix.applied." + playerId;
      this.config.set(path, desired);
      if (!deferSave && !this.save()) {
         this.config.set(path, previous);
         this.plugin.getLogger().warning("Clan-Suffix für " + playerId + " wurde nicht geändert, weil die Clan-Konfiguration nicht gespeichert werden konnte.");
         return false;
      }
      this.queueLuckPermsSuffixUpdate(playerId, previous, desired);
      return true;
   }

   private void queueLuckPermsSuffixUpdate(UUID playerId, String previous, String desired) {
      long revision = this.suffixRevisions.merge(playerId, 1L, Long::sum);
      CompletableFuture<Void> earlier = this.suffixUpdates.get(playerId);
      CompletableFuture<Void> next = (earlier == null ? CompletableFuture.completedFuture(null) : earlier.handle((ignored, error) -> null))
         .thenCompose(ignored -> this.modifyLuckPermsSuffix(playerId, previous, desired));
      this.suffixUpdates.put(playerId, next);
      next.whenCompleteAsync((ignored, error) -> {
         if (!this.plugin.isEnabled()) {
            return;
         }
         Bukkit.getScheduler().runTask(this.plugin, () -> {
            this.suffixUpdates.remove(playerId, next);
            if (error != null && this.suffixRevisions.getOrDefault(playerId, 0L) == revision) {
               String path = "luckperms-suffix.applied." + playerId;
               this.config.set(path, previous);
               this.save();
               this.plugin.getLogger().log(Level.WARNING, "LuckPerms-Clan-Suffix konnte für " + playerId + " nicht aktualisiert werden.", error);
            }
         });
      });
   }

   private CompletableFuture<Void> modifyLuckPermsSuffix(UUID playerId, String previous, String desired) {
      try {
         Plugin luckPerms = this.plugin.getServer().getPluginManager().getPlugin("LuckPerms");
         if (luckPerms == null || !luckPerms.isEnabled()) {
            return CompletableFuture.failedFuture(new IllegalStateException("LuckPerms ist nicht aktiv."));
         }
         ClassLoader loader = luckPerms.getClass().getClassLoader();
         Class<?> providerClass = Class.forName("net.luckperms.api.LuckPermsProvider", true, loader);
         Object api = providerClass.getMethod("get").invoke(null);
         Class<?> apiClass = Class.forName("net.luckperms.api.LuckPerms", true, loader);
         Object userManager = apiClass.getMethod("getUserManager").invoke(api);
         Class<?> userManagerClass = Class.forName("net.luckperms.api.model.user.UserManager", true, loader);

         Consumer<Object> mutation = user -> {
            try {
               Class<?> holderClass = Class.forName("net.luckperms.api.model.PermissionHolder", true, loader);
               Object userData = holderClass.getMethod("data").invoke(user);
               Class<?> nodeMapClass = Class.forName("net.luckperms.api.model.data.NodeMap", true, loader);
               Class<?> nodeClass = Class.forName("net.luckperms.api.node.Node", true, loader);
               Class<?> suffixClass = Class.forName("net.luckperms.api.node.types.SuffixNode", true, loader);
               Class<?> builderClass = Class.forName("net.luckperms.api.node.NodeBuilder", true, loader);
               java.lang.reflect.Method build = builderClass.getMethod("build");
               if (previous != null && !previous.isEmpty()) {
                  Object builder = suffixClass.getMethod("builder", String.class, int.class).invoke(null, previous, CLAN_SUFFIX_PRIORITY);
                  nodeMapClass.getMethod("remove", nodeClass).invoke(userData, build.invoke(builder));
               }
               if (desired != null && !desired.isEmpty()) {
                  Object builder = suffixClass.getMethod("builder", String.class, int.class).invoke(null, desired, CLAN_SUFFIX_PRIORITY);
                  nodeMapClass.getMethod("add", nodeClass).invoke(userData, build.invoke(builder));
               }
            } catch (ReflectiveOperationException exception) {
               throw new IllegalStateException("LuckPerms-Suffix konnte nicht gesetzt werden.", exception);
            }
         };

         Object future = userManagerClass.getMethod("modifyUser", UUID.class, Consumer.class).invoke(userManager, playerId, mutation);
         if (future instanceof CompletableFuture<?> result) {
            @SuppressWarnings("unchecked")
            CompletableFuture<Void> typed = (CompletableFuture<Void>) result;
            return typed;
         }
         return CompletableFuture.failedFuture(new IllegalStateException("LuckPerms lieferte keinen asynchronen Speichervorgang."));
      } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
         return CompletableFuture.failedFuture(exception);
      }
   }

   private void registerListeners() {
      this.plugin.getServer().getPluginManager().registerEvents(this, this.plugin);
      try {
         this.plugin.getServer().getPluginManager().registerEvents(new ChatListener(this), this.plugin);
         this.chatListenerActive = true;
      } catch (Throwable throwable) {
         this.chatListenerActive = false;
         this.plugin.getLogger().warning("Clan-Chat-Umschalter und Chat-Eingaben im Menü nicht verfügbar (" + throwable + "). Alle Befehle funktionieren weiterhin.");
      }
      try {
         this.menus = new ClanMenus(this);
         this.plugin.getServer().getPluginManager().registerEvents(new ClanMenus.MenuListener(this), this.plugin);
      } catch (Throwable throwable) {
         this.menus = null;
         this.plugin.getLogger().warning("Das Clan-Menü ist nicht verfügbar (" + throwable + "). Alle Befehle funktionieren weiterhin.");
      }
   }

   private void registerPlaceholderExpansion() {
      if (!this.isEnabled() || !this.plugin.getConfig().getBoolean("placeholderapi.enabled", true) || !this.plugin.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
         return;
      }
      try {
         Class<?> expansionClass = Class.forName("de.greenattack.system.features.ClanPlaceholderExpansion", true, ClanFeature.class.getClassLoader());
         Object expansion = expansionClass.getConstructor(ClanFeature.class).newInstance(this);
         boolean registered = (Boolean) expansionClass.getMethod("register").invoke(expansion);
         if (registered) {
            this.placeholderExpansion = expansion;
            this.plugin.getLogger().info("Clan-Placeholder für PlaceholderAPI sind aktiv (%clan_tag%).");
         } else {
            this.plugin.getLogger().warning("Die Clan-Placeholder konnten nicht bei PlaceholderAPI registriert werden.");
         }
      } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
         this.plugin.getLogger().warning("Die Clan-Placeholder konnten nicht geladen werden: " + exception);
      }
   }

   private void unregisterPlaceholderExpansion() {
      if (this.placeholderExpansion != null) {
         try {
            this.placeholderExpansion.getClass().getMethod("unregister").invoke(this.placeholderExpansion);
         } catch (Throwable ignored) {
         } finally {
            this.placeholderExpansion = null;
         }
      }
   }

   // ------------------------------------------------------------------ Zugriff für Menü und Placeholder

   Snapshot snapshot() {
      return this.snapshot;
   }

   Defaults defaults() {
      return this.defaults;
   }

   boolean can(Player player, String permission) {
      MemberData member = this.snapshot.members.get(player.getUniqueId());
      return member != null && this.snapshot.can(member, permission);
   }

   int maxHomes() {
      return Math.max(0, this.config.getInt("max-homes", 3));
   }

   int maxChunks() {
      return Math.max(0, this.config.getInt("max-chunks", 0));
   }

   int tresorPages() {
      return Math.max(1, Math.min(10, this.config.getInt("tresor-pages", 3)));
   }

   int tresorPagesForClan(String clanKey) {
      int base = this.tresorPages();
      KristallShopFeature kshop = this.plugin.getKristallShopFeature();
      int extra = (kshop != null && clanKey != null) ? kshop.getExtraClanTresorPages(clanKey) : 0;
      return Math.max(1, Math.min(10, base + Math.max(0, extra)));
   }

   public String getPlayerClanKey(UUID playerId) {
      if (playerId == null) {
         return null;
      }
      MemberData member = this.snapshot.members.get(playerId);
      return member == null ? null : member.clanKey;
   }

   int countClanChunks(String clanKey) {
      if (clanKey == null || clanKey.isEmpty()) {
         return 0;
      }
      ClaimFeature claimFeature = this.plugin.getClaimFeature();
      int local = claimFeature == null ? 0 : claimFeature.countTotalClanChunks(clanKey);
      int remote = this.remoteClanChunkCounts.getOrDefault(clanKey, 0);
      return combineChunkCounts(local, remote);
   }

   static int combineChunkCounts(int local, int remote) {
      return Math.max(0, local) + Math.max(0, remote);
   }

   public boolean isPlayerInClan(UUID playerId, String clanKey) {
      if (playerId == null || clanKey == null || clanKey.isEmpty()) {
         return false;
      }
      MemberData member = this.snapshot.members.get(playerId);
      return member != null && clanKey.equals(member.clanKey);
   }

   public boolean hasClanPermission(UUID playerId, String clanKey, String permission) {
      if (playerId == null || clanKey == null || clanKey.isEmpty() || permission == null || permission.isEmpty()) {
         return false;
      }
      Snapshot current = this.snapshot;
      MemberData member = current.members.get(playerId);
      return member != null && clanKey.equals(member.clanKey) && current.can(member, permission);
   }

   public boolean canBuildInClanSubgroup(UUID playerId, String clanKey, String subgroupKey) {
      if (playerId == null || clanKey == null || clanKey.isEmpty() || subgroupKey == null || subgroupKey.isEmpty()) {
         return false;
      }
      Snapshot current = this.snapshot;
      MemberData member = current.members.get(playerId);
      if (member == null || !clanKey.equals(member.clanKey)) {
         return false;
      }
      boolean hasManage = current.can(member, "subgroups");
      if (hasManage) {
         return true;
      }
      if (this.subgroupManager == null) {
         return false;
      }
      ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clanKey, subgroupKey);
      return ClanSubgroupManager.canBuildInSubgroup(playerId, false, sub);
   }

   ClanSubgroupManager subgroups() {
      return this.subgroupManager;
   }

   boolean isSubgroupsEnabled() {
      return this.config.getBoolean("subgroups.enabled", true)
         && this.subgroupManager != null
         && this.subgroupManager.isEnabled();
   }

   public boolean isClanSubgroupSettingRawEnabled(String clanKey, String subgroupKey, String setting) {
      return this.isSubgroupsEnabled() && this.subgroupManager.isSubgroupSettingEnabled(clanKey, subgroupKey, setting);
   }

   boolean isEffectiveSubgroupSettingEnabled(String clanKey, String subgroupKey, String setting) {
      boolean mainOn = this.isClanChunkSettingEnabled(clanKey, setting);
      boolean subOn = this.isClanSubgroupSettingRawEnabled(clanKey, subgroupKey, setting);
      return ClanSubgroupManager.effectiveSetting(setting, mainOn, subOn);
   }

   boolean hasSubgroupPerm(Snapshot current, MemberData me, ClanSubgroupManager.SubgroupData sub, String subPerm) {
      if (me == null || sub == null || this.subgroupManager == null) {
         return false;
      }
      boolean hasMainSubgroups = current.can(me, "subgroups");
      String mappedMain = ClanSubgroupManager.mappedMainClanPermission(subPerm);
      boolean hasMappedMain = mappedMain.isEmpty() || current.can(me, mappedMain);
      return ClanSubgroupManager.hasSubgroupPermission(
         me.uuid,
         hasMainSubgroups,
         hasMappedMain,
         this.subgroupManager.strictMainClanPermissionCap(),
         sub,
         subPerm
      );
   }

   int subgroupActorWeight(Snapshot current, MemberData me, ClanSubgroupManager.SubgroupData sub) {
      if (me == null || sub == null) {
         return 0;
      }
      return ClanSubgroupManager.actorWeight(me.uuid, current.can(me, "subgroups"), sub);
   }

   int countSubgroupChunks(String clanKey, String subgroupKey) {
      ClaimFeature claimFeature = this.plugin.getClaimFeature();
      return claimFeature == null ? 0 : claimFeature.countSubgroupChunks(clanKey, subgroupKey);
   }

   void tellSub(CommandSender sender, String key, String fallback, String... pairs) {
      String text = this.subgroupManager == null ? fallback : this.subgroupManager.message(key, fallback);
      for (int i = 0; i + 1 < pairs.length; i += 2) {
         text = text.replace("%" + pairs[i] + "%", pairs[i + 1] == null ? "" : pairs[i + 1]);
      }
      this.send(sender, text);
   }

   void createSubgroupWithOwner(Player actor, String rawName, UUID ownerId) {
      if (!this.isSubgroupsEnabled()) {
         this.tellSub(actor, "disabled", "&cClan-Untergruppen sind derzeit deaktiviert.");
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null) {
         this.tell(actor, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      if (!current.can(me, "subgroups")) {
         this.tellSub(actor, "no-create-permission", "&cDu benötigst das Clan-Recht &e'Untergruppen verwalten'&c, um Untergruppen zu erstellen oder zu löschen.");
         return;
      }
      String validName = this.subgroupManager.validateName(rawName);
      if (validName == null) {
         this.tellSub(actor, "invalid-name", "&cDer Untergruppen-Name muss %min% bis %max% Zeichen lang sein.",
            "min", Integer.toString(this.subgroupManager.minNameLength()),
            "max", Integer.toString(this.subgroupManager.maxNameLength()));
         return;
      }
      int maxSub = this.subgroupManager.maxSubgroupsPerClan();
      if (maxSub > 0 && this.subgroupManager.listSubgroups(me.clanKey).size() >= maxSub) {
         this.tellSub(actor, "limit-reached", "&cDein Clan hat das Limit von &e%limit% &cUntergruppen erreicht.",
            "limit", Integer.toString(maxSub));
         return;
      }
      MemberData targetOwner = current.members.get(ownerId);
      if (targetOwner == null || !me.clanKey.equals(targetOwner.clanKey)) {
         this.tellSub(actor, "target-not-in-clan", "&cDieser Spieler ist nicht mehr in deinem Clan.");
         return;
      }
      ClanSubgroupManager.SubgroupData existingMembership = this.subgroupManager.findSubgroupOfPlayer(me.clanKey, ownerId);
      if (existingMembership != null) {
         this.tellSub(actor, "already-in-other-subgroup",
            "&c%player% ist bereits in der Untergruppe &e%subgroup%&c. Ein Spieler kann nur in einer Untergruppe sein.",
            "player", targetOwner.name, "subgroup", existingMembership.name);
         return;
      }
      ClanSubgroupManager.SubgroupData created = this.subgroupManager.createSubgroup(me.clanKey, validName, ownerId);
      if (created == null) {
         this.tellSub(actor, "already-exists", "&cEine Untergruppe mit dem Namen &e%name% &cexistiert in diesem Clan bereits.",
            "name", validName);
         return;
      }
      this.tellSub(actor, "created", "&aUntergruppe &e%name% &awurde erstellt und &f%owner% &aals Besitzer zugewiesen.",
         "name", created.name, "owner", targetOwner.name);
      Player onlineOwner = Bukkit.getPlayer(ownerId);
      if (onlineOwner != null && !ownerId.equals(actor.getUniqueId())) {
         this.send(onlineOwner, "&aDu wurdest als Besitzer der Clan-Untergruppe &e" + created.name + " &aeingetragen!");
      }
      if (this.menus != null) {
         this.menus.openSubgroupDetail(actor, created.key);
      }
   }

   void deleteSubgroup(Player actor, String subgroupKey) {
      if (!this.isSubgroupsEnabled()) {
         this.tellSub(actor, "disabled", "&cClan-Untergruppen sind derzeit deaktiviert.");
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null) {
         return;
      }
      ClanSubgroupManager.SubgroupData existing = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (existing == null) {
         return;
      }
      if (!ClanSubgroupManager.canDeleteSubgroup(actor.getUniqueId(), current.can(me, "subgroups"), existing)) {
         this.tellSub(actor, "no-delete-permission", "&cNur der Untergruppen-Besitzer, Clan-Owner oder Rollen mit &e'Untergruppen verwalten' &cdürfen diese Untergruppe löschen.");
         return;
      }
      ClanSubgroupManager.SubgroupData deleted = this.subgroupManager.deleteSubgroup(me.clanKey, subgroupKey);
      if (deleted == null) {
         return;
      }
      ClaimFeature claimFeature = this.plugin.getClaimFeature();
      if (claimFeature != null) {
         claimFeature.removeSubgroupChunks(me.clanKey, deleted.key);
      }
      this.tellSub(actor, "deleted", "&cUntergruppe &e%name% &cwurde gelöscht (alle zugehörigen Chunks wurden freigegeben).",
         "name", deleted.name);
      if (this.menus != null) {
         this.menus.openSubgroups(actor);
      }
   }

   void renameSubgroup(Player actor, String subgroupKey, String rawName) {
      if (!this.isSubgroupsEnabled()) {
         this.tellSub(actor, "disabled", "&cClan-Untergruppen sind derzeit deaktiviert.");
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null) {
         return;
      }
      ClanSubgroupManager.SubgroupData existing = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (existing == null) {
         return;
      }
      if (!this.hasSubgroupPerm(current, me, existing, "rename")) {
         this.tellSub(actor, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
         return;
      }
      String validName = this.subgroupManager.validateName(rawName);
      if (validName == null) {
         this.tellSub(actor, "invalid-name", "&cDer Untergruppen-Name muss %min% bis %max% Zeichen lang sein.",
            "min", Integer.toString(this.subgroupManager.minNameLength()),
            "max", Integer.toString(this.subgroupManager.maxNameLength()));
         if (this.menus != null) {
            this.menus.openSubgroupDetail(actor, existing.key);
         }
         return;
      }
      ClanSubgroupManager.RenameOutcome outcome = this.subgroupManager.renameSubgroup(me.clanKey, existing.key, validName);
      if (!outcome.success()) {
         if ("EXISTS".equals(outcome.reason())) {
            this.tellSub(actor, "already-exists", "&cEine Untergruppe mit dem Namen &e%name% &cexistiert in diesem Clan bereits.",
               "name", validName);
         }
         if (this.menus != null) {
            this.menus.openSubgroupDetail(actor, existing.key);
         }
         return;
      }
      ClaimFeature claimFeature = this.plugin.getClaimFeature();
      if (claimFeature != null) {
         claimFeature.renameSubgroupChunks(me.clanKey, existing.key, outcome.updated().key, outcome.updated().name);
      }
      this.tellSub(actor, "renamed", "&aUntergruppe wurde in &e%name% &aumbenannt.", "name", outcome.updated().name);
      if (this.menus != null) {
         this.menus.openSubgroupDetail(actor, outcome.updated().key);
      }
   }

   void setSubgroupOwner(Player actor, String subgroupKey, UUID newOwnerId) {
      if (!this.isSubgroupsEnabled()) {
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null) {
         return;
      }
      ClanSubgroupManager.SubgroupData existing = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (existing == null) {
         return;
      }
      if (!ClanSubgroupManager.canEditSubgroup(actor.getUniqueId(), current.can(me, "subgroups"), existing)) {
         this.tellSub(actor, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
         return;
      }
      MemberData target = current.members.get(newOwnerId);
      if (target == null || !me.clanKey.equals(target.clanKey)) {
         this.tellSub(actor, "target-not-in-clan", "&cDieser Spieler ist nicht mehr in deinem Clan.");
         return;
      }
      ClanSubgroupManager.SubgroupData otherSub = this.subgroupManager.findOtherSubgroupOfPlayer(me.clanKey, newOwnerId, existing.key);
      if (otherSub != null) {
         this.tellSub(actor, "already-in-other-subgroup",
            "&c%player% ist bereits in der Untergruppe &e%subgroup%&c. Ein Spieler kann nur in einer Untergruppe sein.",
            "player", target.name, "subgroup", otherSub.name);
         return;
      }
      if (this.subgroupManager.setOwner(me.clanKey, existing.key, newOwnerId)) {
         this.tellSub(actor, "owner-changed", "&aDer neue Besitzer von &e%name% &aist jetzt &f%owner%&a.",
            "name", existing.name, "owner", target.name);
         Player onlineTarget = Bukkit.getPlayer(newOwnerId);
         if (onlineTarget != null && !newOwnerId.equals(actor.getUniqueId())) {
            this.send(onlineTarget, "&aDu bist jetzt Besitzer der Clan-Untergruppe &e" + existing.name + "&a!");
         }
      }
      if (this.menus != null) {
         this.menus.openSubgroupDetail(actor, existing.key);
      }
   }

   void addSubgroupMember(Player actor, String subgroupKey, UUID memberId) {
      if (!this.isSubgroupsEnabled()) {
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null) {
         return;
      }
      ClanSubgroupManager.SubgroupData existing = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (existing == null) {
         return;
      }
      if (!this.hasSubgroupPerm(current, me, existing, "members_manage")) {
         this.tellSub(actor, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
         return;
      }
      MemberData target = current.members.get(memberId);
      if (target == null || !me.clanKey.equals(target.clanKey)) {
         this.tellSub(actor, "target-not-in-clan", "&cDieser Spieler ist nicht mehr in deinem Clan.");
         return;
      }
      int maxMem = this.subgroupManager.maxMembersPerSubgroup();
      if (maxMem > 0 && existing.members.size() >= maxMem) {
         this.tellSub(actor, "member-limit-reached", "&cDiese Untergruppe hat das Mitgliederlimit (&e%limit%&c) erreicht.",
            "limit", Integer.toString(maxMem));
         return;
      }
      ClanSubgroupManager.SubgroupData otherSub = this.subgroupManager.findOtherSubgroupOfPlayer(me.clanKey, memberId, existing.key);
      if (otherSub != null) {
         this.tellSub(actor, "already-in-other-subgroup",
            "&c%player% ist bereits in der Untergruppe &e%subgroup%&c. Ein Spieler kann nur in einer Untergruppe sein.",
            "player", target.name, "subgroup", otherSub.name);
         return;
      }
      if (!this.subgroupManager.addMember(me.clanKey, existing.key, memberId)) {
         this.tellSub(actor, "already-member", "&e%player% &cist bereits Mitglied oder Besitzer dieser Untergruppe.",
            "player", target.name);
         return;
      }
      this.tellSub(actor, "member-added", "&a&f%player% &awurde zur Untergruppe &e%name% &ahinzugefügt.",
         "player", target.name, "name", existing.name);
      Player onlineTarget = Bukkit.getPlayer(memberId);
      if (onlineTarget != null && !memberId.equals(actor.getUniqueId())) {
         this.send(onlineTarget, "&aDu wurdest zur Clan-Untergruppe &e" + existing.name + " &ahinzugefügt!");
      }
   }

   void removeSubgroupMember(Player actor, String subgroupKey, UUID memberId) {
      if (!this.isSubgroupsEnabled()) {
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null) {
         return;
      }
      ClanSubgroupManager.SubgroupData existing = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (existing == null) {
         return;
      }
      if (!this.hasSubgroupPerm(current, me, existing, "members_manage")) {
         this.tellSub(actor, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
         return;
      }
      int myWeight = this.subgroupActorWeight(current, me, existing);
      ClanSubgroupManager.SubgroupRole targetRole = existing.roleOf(memberId);
      if (targetRole != null && targetRole.weight >= myWeight) {
         this.tellSub(actor, "role-hierarchy", "&cDu kannst keine Rolle mit höherem oder gleichem Gewicht bearbeiten/vergeben.");
         return;
      }
      MemberData target = current.members.get(memberId);
      String targetName = target != null ? target.name : memberId.toString().substring(0, 8);
      if (this.subgroupManager.removeMember(me.clanKey, existing.key, memberId)) {
         this.tellSub(actor, "member-removed", "&c&f%player% &cwurde aus der Untergruppe &e%name% &centfernt.",
            "player", targetName, "name", existing.name);
      }
   }

   void claimSubgroupChunk(Player actor, String subgroupKey) {
      if (!this.isSubgroupsEnabled()) {
         this.tellSub(actor, "disabled", "&cClan-Untergruppen sind derzeit deaktiviert.");
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null) {
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (clan == null || sub == null) {
         return;
      }
      if (!this.hasSubgroupPerm(current, me, sub, "chunks")) {
         this.tellSub(actor, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
         return;
      }
      ClaimFeature claimFeature = this.plugin.getClaimFeature();
      if (claimFeature == null) {
         this.send(actor, "&cDas Claim-Feature ist nicht verfügbar.");
         return;
      }
      this.send(actor, claimFeature.claimSubgroupChunk(actor, clan.key, clan.name, sub.key, sub.name, this.subgroupManager.maxChunksPerSubgroup()));
   }

   void unclaimSubgroupChunk(Player actor, String subgroupKey) {
      if (!this.isSubgroupsEnabled()) {
         this.tellSub(actor, "disabled", "&cClan-Untergruppen sind derzeit deaktiviert.");
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null) {
         return;
      }
      ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null) {
         return;
      }
      if (!this.hasSubgroupPerm(current, me, sub, "chunks")) {
         this.tellSub(actor, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
         return;
      }
      ClaimFeature claimFeature = this.plugin.getClaimFeature();
      if (claimFeature == null) {
         this.send(actor, "&cDas Claim-Feature ist nicht verfügbar.");
         return;
      }
      this.send(actor, claimFeature.unclaimSubgroupChunk(actor, me.clanKey, sub.key, sub.name));
   }

   void toggleSubgroupSettingAction(Player actor, String subgroupKey, String settingKey, String settingLabel) {
      if (!this.isSubgroupsEnabled()) {
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null) {
         return;
      }
      ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null) {
         return;
      }
      if (!this.hasSubgroupPerm(current, me, sub, "settings")) {
         this.tellSub(actor, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
         return;
      }
      if (ClanSubgroupManager.settingDependsOnMainClan(settingKey) && !this.isClanChunkSettingEnabled(me.clanKey, settingKey)) {
         this.tellSub(actor, "setting-blocked-by-main",
            "&c%setting% ist im Haupt-Clan aktuell &cAUS&c. Aktiviere es zuerst in den Haupt-Clan-Einstellungen!",
            "setting", settingLabel);
         return;
      }
      boolean next = this.subgroupManager.toggleSubgroupSetting(me.clanKey, sub.key, settingKey);
      this.tellSub(actor, "setting-toggled",
         "&aUntergruppen-Einstellung &e%setting% &aauf %state% &agesetzt.",
         "setting", settingLabel, "state", next ? "&aAN" : "&cAUS");
   }

   void createSubgroupRoleAction(Player actor, String subgroupKey, String rawInput) {
      if (!this.isSubgroupsEnabled()) {
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null) {
         return;
      }
      ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null) {
         return;
      }
      if (!this.hasSubgroupPerm(current, me, sub, "roles_edit")) {
         this.tellSub(actor, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
         return;
      }
      String[] parts = rawInput == null ? new String[0] : rawInput.trim().split("\\s+");
      if (parts.length != 2 || !parts[1].matches("[0-9]{1,4}")) {
         this.tellSub(actor, "role-invalid-format", "&cFormat: &fName Gewicht &c(z. B. &fBauleiter 50&c, Gewicht zwischen 2 und 999).");
         if (this.menus != null) {
            this.menus.openSubgroupRoles(actor, sub.key);
         }
         return;
      }
      String roleName = ClanSubgroupManager.validateRoleName(parts[0]);
      int weight = Integer.parseInt(parts[1]);
      int myWeight = this.subgroupActorWeight(current, me, sub);
      if (roleName == null || weight <= ClanSubgroupManager.MEMBER_WEIGHT || weight >= ClanSubgroupManager.OWNER_WEIGHT) {
         this.tellSub(actor, "role-invalid-format", "&cFormat: &fName Gewicht &c(z. B. &fBauleiter 50&c, Gewicht zwischen 2 und 999).");
         if (this.menus != null) {
            this.menus.openSubgroupRoles(actor, sub.key);
         }
         return;
      }
      if (weight >= myWeight) {
         this.tellSub(actor, "role-hierarchy", "&cDu kannst keine Rolle mit höherem oder gleichem Gewicht bearbeiten/vergeben.");
         if (this.menus != null) {
            this.menus.openSubgroupRoles(actor, sub.key);
         }
         return;
      }
      int maxRoles = this.subgroupManager.maxRolesPerSubgroup();
      if (sub.customRoleCount() >= maxRoles) {
         this.tellSub(actor, "role-limit-reached", "&cDiese Untergruppe hat das Rollen-Limit (&e%limit%&c) erreicht.",
            "limit", Integer.toString(maxRoles));
         if (this.menus != null) {
            this.menus.openSubgroupRoles(actor, sub.key);
         }
         return;
      }
      ClanSubgroupManager.SubgroupRole created = this.subgroupManager.createRole(me.clanKey, sub.key, roleName, weight);
      if (created == null) {
         this.tellSub(actor, "role-exists", "&cEine Untergruppen-Rolle mit diesem Namen existiert bereits.");
      } else {
         this.tellSub(actor, "role-created", "&aUntergruppen-Rolle &e%role% &a(Gewicht &f%weight%&a) wurde erstellt.",
            "role", created.name, "weight", Integer.toString(created.weight));
      }
      if (this.menus != null) {
         this.menus.openSubgroupRoles(actor, sub.key);
      }
   }

   void deleteSubgroupRoleAction(Player actor, String subgroupKey, String roleKey) {
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null || !this.isSubgroupsEnabled()) {
         return;
      }
      ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null || !this.hasSubgroupPerm(current, me, sub, "roles_edit")) {
         this.tellSub(actor, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
         return;
      }
      ClanSubgroupManager.SubgroupRole role = sub.roles.get(ClanSubgroupManager.normalizeKey(roleKey));
      if (role == null || role.system) {
         return;
      }
      if (role.weight >= this.subgroupActorWeight(current, me, sub)) {
         this.tellSub(actor, "role-hierarchy", "&cDu kannst keine Rolle mit höherem oder gleichem Gewicht bearbeiten/vergeben.");
         return;
      }
      String rName = role.name;
      if (this.subgroupManager.deleteRole(me.clanKey, sub.key, role.key)) {
         this.tellSub(actor, "role-deleted", "&cUntergruppen-Rolle &e%role% &cwurde gelöscht.", "role", rName);
      }
   }

   void toggleSubgroupRolePermAction(Player actor, String subgroupKey, String roleKey, String perm) {
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null || !this.isSubgroupsEnabled()) {
         return;
      }
      ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null || !this.hasSubgroupPerm(current, me, sub, "roles_edit")) {
         this.tellSub(actor, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
         return;
      }
      ClanSubgroupManager.SubgroupRole role = sub.roles.get(ClanSubgroupManager.normalizeKey(roleKey));
      if (role == null || ClanSubgroupManager.ROLE_OWNER.equals(role.key)) {
         return;
      }
      if (role.weight >= this.subgroupActorWeight(current, me, sub)) {
         this.tellSub(actor, "role-hierarchy", "&cDu kannst keine Rolle mit höherem oder gleichem Gewicht bearbeiten/vergeben.");
         return;
      }
      this.subgroupManager.toggleRolePermission(me.clanKey, sub.key, role.key, perm);
   }

   void adjustSubgroupRoleWeightAction(Player actor, String subgroupKey, String roleKey, int delta) {
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null || !this.isSubgroupsEnabled()) {
         return;
      }
      ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null || !this.hasSubgroupPerm(current, me, sub, "roles_edit")) {
         this.tellSub(actor, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
         return;
      }
      int myWeight = this.subgroupActorWeight(current, me, sub);
      ClanSubgroupManager.SubgroupRole role = sub.roles.get(ClanSubgroupManager.normalizeKey(roleKey));
      if (role == null || role.system || role.weight >= myWeight) {
         return;
      }
      this.subgroupManager.adjustRoleWeight(me.clanKey, sub.key, role.key, delta, myWeight);
   }

   void assignSubgroupRoleAction(Player actor, String subgroupKey, UUID targetId, String roleKey) {
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(actor.getUniqueId());
      if (me == null || !this.isSubgroupsEnabled()) {
         return;
      }
      ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null || !this.hasSubgroupPerm(current, me, sub, "role_assign")) {
         this.tellSub(actor, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
         return;
      }
      int myWeight = this.subgroupActorWeight(current, me, sub);
      ClanSubgroupManager.SubgroupRole targetCurrentRole = sub.roleOf(targetId);
      ClanSubgroupManager.SubgroupRole nextRole = sub.roles.get(ClanSubgroupManager.normalizeKey(roleKey));
      if (nextRole == null || ClanSubgroupManager.ROLE_OWNER.equals(nextRole.key)
         || nextRole.weight >= myWeight
         || (targetCurrentRole != null && targetCurrentRole.weight >= myWeight)) {
         this.tellSub(actor, "role-hierarchy", "&cDu kannst keine Rolle mit höherem oder gleichem Gewicht bearbeiten/vergeben.");
         return;
      }
      if (this.subgroupManager.assignRole(me.clanKey, sub.key, targetId, nextRole.key)) {
         MemberData target = current.members.get(targetId);
         String targetName = target != null ? target.name : targetId.toString().substring(0, 8);
         this.tellSub(actor, "role-assigned", "&a&f%player% &ahat jetzt die Untergruppen-Rolle &e%role%&a.",
            "player", targetName, "role", nextRole.name);
         this.notifyPlayerWorldwide(
            targetId,
            "&aDeine Rolle in der Untergruppe &e" + sub.name + " &aist jetzt &e" + nextRole.name + " &8(von &f" + actor.getName() + "&8)&a."
         );
      }
   }

   boolean isMemberOnlineAnywhere(UUID uuid) {
      if (uuid == null) {
         return false;
      }
      if (Bukkit.getPlayer(uuid) != null) {
         return true;
      }
      TeleportFeature tp = this.plugin.getTeleportFeature();
      if (tp != null && tp.findCachedNetworkTarget(uuid) != null) {
         return true;
      }
      MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
      return bridge != null && bridge.isOnlineAnywhere(uuid);
   }

   String memberOnlineServerName(UUID uuid) {
      if (uuid == null) {
         return null;
      }
      if (Bukkit.getPlayer(uuid) != null) {
         String local = this.resolveServerId();
         if (!local.isEmpty()) {
            return local;
         }
         MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
         if (bridge != null) {
            String srv = bridge.getOnlineServerLabel(uuid);
            if (srv != null && !srv.isBlank()) {
               return srv.trim();
            }
         }
         return "";
      }
      TeleportFeature tp = this.plugin.getTeleportFeature();
      if (tp != null) {
         TeleportFeature.CachedNetworkTarget netTarget = tp.findCachedNetworkTarget(uuid);
         if (netTarget != null) {
            return netTarget.serverId() == null ? "" : netTarget.serverId().trim();
         }
      }
      MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
      if (bridge != null && bridge.isOnlineAnywhere(uuid)) {
         String srv = bridge.getOnlineServerLabel(uuid);
         return srv == null ? "" : srv.trim();
      }
      return null;
   }

   String memberOnlineStatusLabel(UUID uuid) {
      if (uuid == null) {
         return "&7Offline";
      }
      String server = this.memberOnlineServerName(uuid);
      if (server == null) {
         return "&7Offline";
      }
      return server.isBlank() ? "&aOnline" : "&aOnline &8(&e" + server + "&8)";
   }

   static String formatChatServerSuffix(boolean online, String serverName) {
      if (!online || serverName == null || serverName.isBlank()) {
         return "";
      }
      return " &8• &a" + serverName.trim();
   }

   static String formatMemberListEntry(boolean online, String name, String roleName, String serverName) {
      String safeName = name == null ? "?" : name;
      String safeRole = roleName == null ? "Mitglied" : roleName;
      if (!online) {
         return "&8● &f" + safeName + " &8(" + safeRole + ")";
      }
      if (serverName != null && !serverName.isBlank()) {
         return "&a● &f" + safeName + " &8(" + safeRole + ") &8• &a" + serverName.trim();
      }
      return "&a● &f" + safeName + " &8(" + safeRole + ")";
   }

   void notifyPlayerWorldwide(UUID targetUuid, String bodyMessage) {
      if (targetUuid == null || bodyMessage == null || bodyMessage.isBlank()) {
         return;
      }
      Player local = Bukkit.getPlayer(targetUuid);
      if (local != null && local.isOnline()) {
         this.send(local, bodyMessage);
         return;
      }
      MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
      if (bridge != null && bridge.isNetworkPresenceReady()) {
         bridge.sendPlayerMessageWorldwide(targetUuid, this.rawPrefix() + bodyMessage);
      }
   }

   public String formattedClanTag(String clanKey) {
      if (clanKey == null || clanKey.isEmpty()) {
         return "";
      }
      ClanData clan = this.snapshot.clans.get(clanKey);
      return clan == null ? "" : this.formatTag(clan);
   }

   public String getClanDisplayName(String clanKey) {
      if (clanKey == null || clanKey.isEmpty()) {
         return "";
      }
      ClanData clan = this.snapshot.clans.get(clanKey);
      return clan == null ? "" : clan.name;
   }

   public String getClanSubgroupOwnerName(String clanKey, String subgroupKey) {
      if (this.subgroupManager == null || clanKey == null || subgroupKey == null) {
         return "Keiner";
      }
      ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clanKey, subgroupKey);
      if (sub == null || sub.ownerId == null) {
         return "Keiner";
      }
      MemberData member = this.snapshot.members.get(sub.ownerId);
      if (member != null && member.name != null && !member.name.isBlank()) {
         return member.name;
      }
      org.bukkit.OfflinePlayer offline = Bukkit.getOfflinePlayer(sub.ownerId);
      return offline.getName() != null ? offline.getName() : sub.ownerId.toString().substring(0, 8);
   }

   public List<String> getClanSubgroupMemberNames(String clanKey, String subgroupKey) {
      if (this.subgroupManager == null || clanKey == null || subgroupKey == null) {
         return List.of();
      }
      ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clanKey, subgroupKey);
      if (sub == null || sub.members.isEmpty()) {
         return List.of();
      }
      List<String> names = new ArrayList<>();
      for (UUID mId : sub.members) {
         if (mId.equals(sub.ownerId)) {
            continue;
         }
         MemberData member = this.snapshot.members.get(mId);
         if (member != null && member.name != null && !member.name.isBlank()) {
            names.add(member.name);
         } else {
            org.bukkit.OfflinePlayer offline = Bukkit.getOfflinePlayer(mId);
            names.add(offline.getName() != null ? offline.getName() : mId.toString().substring(0, 8));
         }
      }
      names.sort(String.CASE_INSENSITIVE_ORDER);
      return names;
   }

   public List<String> getClanMemberNames(String clanKey) {
      if (clanKey == null || clanKey.isEmpty()) {
         return List.of();
      }
      Snapshot current = this.snapshot;
      List<MemberData> members = new ArrayList<>(current.membersOf(clanKey));
      members.sort(Comparator.<MemberData>comparingInt(member -> -current.weight(member))
         .thenComparing(member -> member.name.toLowerCase(Locale.ROOT)));
      List<String> names = new ArrayList<>(members.size());
      for (MemberData member : members) {
         if (member.name != null && !member.name.isBlank()) {
            names.add(member.name);
         }
      }
      return names;
   }

   double colorCost(String stored) {
      String path = isHexColor(stored) ? "color-cost-hex" : "color-cost-normal";
      Object configured = this.config.get(path, "free");
      String value = String.valueOf(configured).trim();
      if (value.equalsIgnoreCase("free")) {
         return 0D;
      }
      try {
         double amount = Double.parseDouble(value);
         if (Double.isFinite(amount)) {
            return Math.max(0D, amount);
         }
      } catch (NumberFormatException ignored) {
         // Ungueltige Konfiguration wird unten als kostenlos behandelt.
      }
      this.plugin.getLogger().warning("Ungueltiger Wert fuer features/clans/config.yml " + path + ": '" + value + "'. Verwende free.");
      return 0D;
   }

   String colorCostLabel(String stored) {
      double amount = this.colorCost(stored);
      if (amount <= 0D) {
         return "Kostenlos";
      }
      if (this.colorCurrency().equals("crystals")) {
         return Long.toString((long) Math.ceil(amount)) + " Kristalle";
      }
      EconomyService economy = this.plugin.getEconomyService();
      return economy == null ? this.formatCost(amount) + " Economy" : economy.format(amount);
   }

   private String colorCurrency() {
      String configured = this.config.getString("color-currency", "crystals");
      return "economy".equalsIgnoreCase(configured == null ? "" : configured.trim()) ? "economy" : "crystals";
   }

   String msg(String path, String fallback, String... pairs) {
      String text = color(this.config.getString(path, fallback));
      for (int index = 0; index + 1 < pairs.length; index += 2) {
         text = text.replace("%" + pairs[index] + "%", pairs[index + 1]);
      }
      return text;
   }

   void tell(CommandSender sender, String path, String fallback, String... pairs) {
      this.send(sender, this.msg(path, fallback, pairs));
   }

   String placeholder(UUID playerId, String parameter) {
      if (parameter == null || !this.isEnabled()) {
         return "";
      }
      ClanTopRanking.TopPlaceholderQuery topQuery = ClanTopRanking.parseTopPlaceholder(parameter);
      if (topQuery != null) {
         List<ClanTopRanking.RankedClan> ranked = this.rankedClans(topQuery.mode());
         return ClanTopRanking.resolveTopField(ranked, topQuery.rank(), topQuery.field());
      }
      if (playerId == null) {
         return "";
      }
      Snapshot current = this.snapshot;
      MemberData member = current.members.get(playerId);
      ClanData clan = member == null ? null : current.clans.get(member.clanKey);
      if (clan == null) {
         return "";
      }

      switch (parameter.toLowerCase(Locale.ROOT)) {
         case "tag":
            return this.formatTag(clan);
         case "tag_plain":
            return clan.tag.toUpperCase(Locale.ROOT);
         case "name":
            return clan.name;
         case "role":
            return current.role(clan.key, member.roleKey).name;
         case "members":
            return Integer.toString(current.membersOf(clan.key).size());
         case "online": {
            int onlineCount = 0;
            for (MemberData m : current.membersOf(clan.key)) {
               if (this.isMemberOnlineAnywhere(m.uuid)) {
                  onlineCount++;
               }
            }
            return Integer.toString(onlineCount);
         }
         case "rank": {
            List<ClanTopRanking.RankedClan> ranked = this.rankedClans(ClanTopRanking.TopSortMode.UPGRADES);
            for (ClanTopRanking.RankedClan rc : ranked) {
               if (rc.clanKey().equals(clan.key)) {
                  return Integer.toString(rc.rank());
               }
            }
            return "0";
         }
         case "upgrades":
         case "upgrade":
         case "level":
         case "score":
            return ClanTopRanking.formatInt(clan.upgradeLevel);
         case "upgrade_cost": {
            double next = this.nextUpgradeCost(clan.upgradeLevel);
            return next < 0.0 ? "MAX" : this.formatMoney(next);
         }
         default:
            return null;
      }
   }

   boolean isUpgradesEnabled() {
      return this.config == null || this.config.getBoolean("upgrades.enabled", true);
   }

   double upgradeBaseCost() {
      if (this.config == null) {
         return ClanTopRanking.DEFAULT_UPGRADE_BASE_COST;
      }
      double raw = this.config.getDouble("upgrades.base-cost", ClanTopRanking.DEFAULT_UPGRADE_BASE_COST);
      return (Double.isFinite(raw) && raw > 0.0) ? raw : ClanTopRanking.DEFAULT_UPGRADE_BASE_COST;
   }

   double upgradeMultiplier() {
      if (this.config == null) {
         return ClanTopRanking.DEFAULT_UPGRADE_MULTIPLIER;
      }
      double raw = this.config.getDouble("upgrades.multiplier", ClanTopRanking.DEFAULT_UPGRADE_MULTIPLIER);
      return (Double.isFinite(raw) && raw >= 1.0) ? raw : ClanTopRanking.DEFAULT_UPGRADE_MULTIPLIER;
   }

   double nextUpgradeCost(int currentLevel) {
      return ClanTopRanking.computeNextUpgradeCost(currentLevel, this.upgradeBaseCost(), this.upgradeMultiplier());
   }

   double totalUpgradeInvestment(int currentLevel) {
      return ClanTopRanking.computeTotalUpgradeInvestment(currentLevel, this.upgradeBaseCost(), this.upgradeMultiplier());
   }

   double playerEconomyBalance(Player player) {
      if (player == null) {
         return 0.0;
      }
      EconomyService economy = this.plugin.getEconomyService();
      return economy == null ? 0.0 : economy.balance(player);
   }

   void purchaseClanUpgrade(Player player, boolean useClanKonto) {
      if (player == null || !this.isEnabled()) {
         return;
      }
      if (!this.isUpgradesEnabled()) {
         this.send(player, "&cClan-Upgrades sind derzeit deaktiviert.");
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      if (clan == null) {
         this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }

      final int expectedLevel = Math.max(0, clan.upgradeLevel);
      final int targetLevel = expectedLevel + 1;
      final double cost = this.nextUpgradeCost(expectedLevel);
      if (cost <= 0.0) {
         this.send(player, "&cDie maximale darstellbare Upgrade-Stufe wurde erreicht.");
         return;
      }
      final String formattedCost = this.formatMoney(cost);
      final String clanKey = clan.key;
      final String clanTag = this.formatTag(clan);
      final String sourceLabel = useClanKonto ? "Clan-Konto" : "Eigenes Geld";

      if (useClanKonto) {
         if (!this.isClanKontoAvailable()) {
            this.tell(player, "messages.konto-disabled", "&cDas Clan-Konto ist derzeit deaktiviert.");
            return;
         }
         if (!current.can(me, "konto_withdraw")) {
            this.send(player, "&cDu hast im Clan kein Recht, Geld vom Clan-Konto auszugeben.");
            return;
         }
         KontoFeature konto = this.plugin.getKontoFeature();
         if (konto == null || !konto.spendFromClanKonto(clanKey, cost, player.getName(), "Clan-Upgrade #" + targetLevel)) {
            this.send(player, "&cDas Clan-Konto hat nicht genug Guthaben! Benötigt: &e" + formattedCost);
            return;
         }
      } else {
         EconomyService economy = this.plugin.getEconomyService();
         if (economy == null) {
            this.send(player, "&cEconomy ist derzeit nicht verfügbar.");
            return;
         }
         if (!economy.has(player, cost) || !economy.withdraw(player, cost)) {
            this.send(player, "&cDu hast nicht genug Geld! Benötigt: &e" + formattedCost);
            return;
         }
      }

      Runnable refund = () -> {
         if (useClanKonto) {
            KontoFeature konto = this.plugin.getKontoFeature();
            if (konto != null) {
               konto.refundToClanKonto(clanKey, cost, player.getName(), "Erstattung Clan-Upgrade #" + targetLevel);
            }
         } else {
            EconomyService economy = this.plugin.getEconomyService();
            if (economy != null) {
               economy.deposit(player, cost);
            }
         }
      };

      this.async(player, storage -> {
         int updated = storage.incrementUpgradeLevel(clanKey, expectedLevel);
         Snapshot fresh = storage.loadSnapshot();
         return new Object[] {updated, fresh};
      }, result -> {
         int updatedLevel = (Integer) result[0];
         Snapshot fresh = (Snapshot) result[1];
         if (fresh != null) {
            this.snapshot = fresh;
         }
         if (updatedLevel < 0) {
            refund.run();
            this.send(player, "&eEin anderes Clan-Mitglied hat gerade ein Upgrade gekauft – dein Betrag (&f" + formattedCost + "&e) wurde erstattet.");
            if (player.isOnline() && this.menus != null) {
               this.menus.openUpgrades(player);
            }
            return;
         }
         String announce = "&d&l✦ CLAN-UPGRADE! &e" + player.getName() + " &7hat &d&lUpgrade #" + updatedLevel
            + " &7für " + clanTag + " &7freigeschaltet &8(&a" + formattedCost + " &8| &7" + sourceLabel + "&8)!";
         Snapshot activeSnap = this.snapshot;
         for (MemberData member : activeSnap.membersOf(clanKey)) {
            Player online = Bukkit.getPlayer(member.uuid);
            if (online != null && online.isOnline()) {
               this.send(online, announce);
               try {
                  online.playSound(online.getLocation(), "minecraft:ui.toast.challenge_complete", 0.85F, 1.1F);
                  online.playSound(online.getLocation(), "minecraft:entity.player.levelup", 0.7F, 1.2F);
               } catch (Throwable ignored) {
               }
            }
         }
         if (player.isOnline() && this.menus != null) {
            this.menus.openUpgrades(player);
         }
      }, () -> {
         refund.run();
         if (player.isOnline() && this.menus != null) {
            this.menus.openUpgrades(player);
         }
      });
   }

   double clanKontoBalance(String clanKey) {
      KontoFeature konto = this.plugin.getKontoFeature();
      if (konto == null || !konto.isClanKontoEnabled()) {
         return 0.0;
      }
      return konto.getClanBalance(clanKey);
   }

   List<ClanTopRanking.RankedClan> rankedClans(ClanTopRanking.TopSortMode mode) {
      Snapshot current = this.snapshot;
      if (current == null || current.clans.isEmpty()) {
         return List.of();
      }
      boolean kontoEnabled = this.isClanKontoAvailable();
      boolean subEnabled = this.isSubgroupsEnabled();
      List<ClanTopRanking.RankedClan> raw = new ArrayList<>(current.clans.size());
      for (ClanData clan : current.clans.values()) {
         List<MemberData> members = current.membersOf(clan.key);
         UUID ownerUuid = null;
         String ownerName = "---";
         boolean ownerOnline = false;
         int onlineCount = 0;
         for (MemberData m : members) {
            boolean online = this.isMemberOnlineAnywhere(m.uuid);
            if (online) {
               onlineCount++;
            }
            if (ClanModel.OWNER.equals(m.roleKey)) {
               ownerUuid = m.uuid;
               ownerName = m.name;
               ownerOnline = online;
            }
         }
         if (ownerUuid == null && !members.isEmpty()) {
            MemberData first = members.get(0);
            ownerUuid = first.uuid;
            ownerName = first.name;
            ownerOnline = this.isMemberOnlineAnywhere(first.uuid);
         }
         int chunks = this.countClanChunks(clan.key);
         int subgroups = (subEnabled && this.subgroupManager != null)
            ? this.subgroupManager.listSubgroups(clan.key).size()
            : 0;
         int homes = current.homesOf(clan.key).size();
         double balance = kontoEnabled ? this.clanKontoBalance(clan.key) : 0.0;
         String balanceLabel = kontoEnabled ? this.clanKontoBalanceLabel(clan.key) : "0,00 $";
         raw.add(new ClanTopRanking.RankedClan(
            0,
            clan.key,
            clan.name,
            clan.tag.toUpperCase(Locale.ROOT),
            this.formatTag(clan),
            ownerUuid,
            ownerName,
            ownerOnline,
            members.size(),
            onlineCount,
            chunks,
            subgroups,
            homes,
            balance,
            balanceLabel,
            clan.upgradeLevel,
            clan.createdAt,
            clan.joinMode
         ));
      }
      return ClanTopRanking.sortAndRank(raw, mode);
   }

   String formatTag(ClanData clan) {
      return this.bracketColor + "[" + this.styledTag(clan) + this.bracketColor + "]§r";
   }

   private String styledTag(ClanData clan) {
      String tag = clan.tag.toUpperCase(Locale.ROOT);
      boolean bold = "bold".equals(clan.tagStyle);
      if (!isGradientColor(clan.color)) {
         return legacyColor(clan.color) + (bold ? "§l" : "") + tag;
      }

      StringBuilder result = new StringBuilder(tag.length() * 16);
      for (int index = 0; index < tag.length(); index++) {
         result.append(legacyHex(gradientColor(clan.color, index, tag.length())));
         if (bold) {
            result.append("§l");
         }
         result.append(tag.charAt(index));
      }
      return result.toString();
   }

   // ------------------------------------------------------------------ Befehle

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Clan-System ist derzeit deaktiviert.");
         return true;
      }

      switch (command.getName().toLowerCase(Locale.ROOT)) {
         case "clan":
            this.handleClan(sender, args);
            break;
         case "clanadmin":
            this.handleAdmin(sender, args);
            break;
         default:
            return false;
      }
      return true;
   }

   private void handleClan(CommandSender sender, String[] args) {
      if (!this.hasFeaturePermission(sender, USE_PERMISSION)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
         return;
      }
      if (args.length == 0) {
         if (sender instanceof Player player && this.menus != null) {
            this.menus.openMain(player);
         } else {
            this.sendHelp(sender);
         }
         return;
      }

      switch (args[0].toLowerCase(Locale.ROOT)) {
         case "help":
            this.sendHelp(sender);
            break;
         case "menu":
            if (sender instanceof Player player && this.menus != null) {
               this.menus.openMain(player);
            } else {
               this.sendHelp(sender);
            }
            break;
         case "create":
            this.handleCreate(sender, args);
            break;
         case "invite":
            this.handleInvite(sender, args);
            break;
         case "accept":
            this.handleAccept(sender);
            break;
         case "deny":
            this.handleDeny(sender);
            break;
         case "join":
            this.handleJoin(sender, args);
            break;
         case "leave":
            this.handleLeave(sender);
            break;
         case "delete":
            this.handleDelete(sender, args);
            break;
         case "confirm":
            this.handleDeleteConfirm(sender, args);
            break;
         case "info":
            this.handleInfo(sender, args);
            break;
         case "list":
            this.handleList(sender, false);
            break;
         case "top": {
            ClanTopRanking.TopSortMode sortMode = args.length >= 2
               ? ClanTopRanking.TopSortMode.parse(args[1])
               : ClanTopRanking.TopSortMode.UPGRADES;
            if (sender instanceof Player player && this.menus != null) {
               this.menus.openTop(player, sortMode, 1);
            } else {
               this.handleTopConsole(sender, sortMode);
            }
            break;
         }
         case "upgrade":
         case "upgrades": {
            Player player = this.requirePlayer(sender);
            if (player != null && this.menus != null) {
               if (!this.isUpgradesEnabled()) {
                  this.send(player, "&cClan-Upgrades sind derzeit deaktiviert.");
               } else {
                  this.menus.openUpgrades(player);
               }
            }
            break;
         }
         case "members":
            this.handleMembers(sender);
            break;
         case "kick": {
            Player player = this.requirePlayer(sender);
            if (player != null && this.requireArgs(sender, args, 2, "kick <Spieler>")) {
               this.kick(player, args[1], null);
            }
            break;
         }
         case "setrole":
         case "rolle": {
            Player player = this.requirePlayer(sender);
            if (player != null && this.requireArgs(sender, args, 3, "setrole <Spieler> <Rolle>")) {
               this.setRole(player, args[1], args[2], null);
            }
            break;
         }
         case "roles":
            this.handleRolesList(sender);
            break;
         case "role":
            this.handleRole(sender, args);
            break;
         case "color": {
            Player player = this.requirePlayer(sender);
            if (player != null && this.requireArgs(sender, args, 2, "color <Farbe | #RRGGBB | #RRGGBB:#RRGGBB>")) {
               String parsed = parseColor(args[1]);
               if (parsed == null) {
                  this.tell(sender, "messages.invalid-color", "&cErlaubt sind Farbnamen, #RRGGBB oder Verläufe wie #ff0000:#0000ff.");
               } else {
                  this.buyColor(player, parsed, null);
               }
            }
            break;
         }
         case "style": {
            Player player = this.requirePlayer(sender);
            if (player != null && this.requireArgs(sender, args, 2, "style <normal|bold>")) {
               this.setTagStyle(player, args[1], null);
            }
            break;
         }
         case "rename": {
            Player player = this.requirePlayer(sender);
            if (player != null && this.requireArgs(sender, args, 2, "rename <NeuerName>")) {
               this.renameClan(player, args[1], null);
            }
            break;
         }
         case "settag": {
            Player player = this.requirePlayer(sender);
            if (player != null && this.requireArgs(sender, args, 2, "settag <NeuerTag>")) {
               this.changeTag(player, args[1], null);
            }
            break;
         }
         case "settings":
            this.handleSettings(sender, args);
            break;
         case "sethome":
         case "seth": {
            Player player = this.requirePlayer(sender);
            if (player != null && this.requireArgs(sender, args, 2, "sethome|seth <Name>")) {
               this.setHome(player, args[1], null);
            }
            break;
         }
         case "delhome":
         case "delh": {
            Player player = this.requirePlayer(sender);
            if (player != null && this.requireArgs(sender, args, 2, "delhome|delh <Name>")) {
               this.deleteHome(player, args[1], null);
            }
            break;
         }
         case "home":
         case "h": {
            Player player = this.requirePlayer(sender);
            if (player != null) {
               if (args.length == 1) {
                  this.handleHomesList(sender);
               } else if (args.length == 2) {
                  this.teleportHome(player, args[1], false);
               } else if (args.length == 3 && args[2].equalsIgnoreCase("mob")) {
                  if (!this.hasFeaturePermission(player, CLAN_HOME_MOB_PERMISSION)) {
                     this.tell(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
                  } else {
                     this.teleportHome(player, args[1], true);
                  }
               } else {
                  this.tell(sender, "messages.usage-generic", "&7Verwendung: &f/clan %usage%", "usage", "home|h [Name] [mob]");
               }
            }
            break;
         }
         case "homes":
            this.handleHomesList(sender);
            break;
         case "chunk":
         case "chunks":
            this.handleChunk(sender, args);
            break;
         case "claim":
            this.handleChunk(sender, new String[] {"chunk", "claim"});
            break;
         case "unclaim":
            this.handleChunk(sender, new String[] {"chunk", "unclaim"});
            break;
         case "tresor":
            this.handleTresorCommand(sender, args);
            break;
         case "konto":
         case "bank": {
            Player player = this.requirePlayer(sender);
            if (player != null) {
               String[] subArgs = args.length > 1 ? Arrays.copyOfRange(args, 1, args.length) : new String[0];
               this.handleClanKonto(player, subArgs);
            }
            break;
         }
         case "untergruppe":
         case "subgroups": {
            Player player = this.requirePlayer(sender);
            if (player != null) {
               if (!this.isSubgroupsEnabled()) {
                  this.tellSub(player, "disabled", "&cClan-Untergruppen sind derzeit deaktiviert.");
               } else if (args.length == 1) {
                  if (this.menus != null) {
                     this.menus.openSubgroups(player);
                  }
               } else {
                  this.handlePlayerSubgroupCommand(player, args);
               }
            }
            break;
         }
         case "transfer": {
            Player player = this.requirePlayer(sender);
            if (player != null && this.requireArgs(sender, args, 2, "transfer <Spieler>")) {
               this.transfer(player, args[1]);
            }
            break;
         }
         default:
            this.sendHelp(sender);
            break;
      }
   }

   private boolean requireArgs(CommandSender sender, String[] args, int count, String usage) {
      if (args.length < count) {
         this.tell(sender, "messages.usage-generic", "&7Verwendung: &f/clan %usage%", "usage", usage);
         return false;
      }
      return true;
   }

   private void sendHelp(CommandSender sender) {
      this.send(sender, this.msg("messages.help-header", "&aClan-Befehle:"));
      List<String> custom = this.config.getStringList("messages.help");
      if (custom != null && !custom.isEmpty()) {
         for (String line : custom) {
            this.send(sender, color(line));
         }
         return;
      }
      for (String line : new String[] {
         "&f/clan &7- Clan-Menü", "&f/clan create <Name> <Tag> &7- Clan gründen", "&f/clan invite <Spieler> &7| &f/clan accept &7| &f/clan deny",
         "&f/clan join <Clan> &7- offenem Clan beitreten", "&f/clan leave &7- Clan verlassen (nicht als Owner)",
         "&f/clan delete &7- Löschbestätigung anfordern (nur Owner)", "&f/clan confirm &7- Clan endgültig löschen",
         "&f/clan info [Clan] &7| &f/clan members",
         "&f/clan list &7| &f/clan top [upgrades|konto|mitglieder|chunks] &7- Top-Clans GUI",
         "&f/clan upgrades &7- Clan-Upgrades kaufen (Start: 0, ab 250k)", "&f@clan <Nachricht> &7- Nachricht im Clan-Chat senden", "&f/clan kick <Spieler> &7| &f/clan setrole <Spieler> <Rolle>",
         "&f/clan roles &7| &f/clan role <create|delete|weight|perm|info> ...", "&f/clan home|h &7- Clan-Homes anzeigen | &f/clan home|h <Name> &7- teleportieren",
         "&f/clan sethome|seth <Name> &7| &f/clan delhome|delh <Name> &7| &f/clan homes",
         "&f/clan chunk <claim|unclaim|list> &7- Clan-Chunks verwalten",
         "&f/clan tresor [Seite] &7- Gemeinsamen Clan-Tresor öffnen",
         "&f/clan color <Farbe> &7| &f/clan style <normal|bold> &7| &f/clan rename <Name> &7| &f/clan settag <Tag>", "&f/clan settings join <invite|close|open>",
         "&f/clan transfer <Spieler>"}) {
         this.send(sender, color(line));
      }
   }

   // ------------------------------------------------------------------ Hilfsmethoden für Ergebnisse

   private Player requirePlayer(CommandSender sender) {
      if (sender instanceof Player player) {
         return player;
      }
      this.tell(sender, "messages.player-only", "&cDiesen Befehl kann nur ein Spieler verwenden.");
      return null;
   }

   /** Gemeinsame Fehlermeldungen. Liefert true, wenn der Status behandelt wurde. */
   private boolean commonError(CommandSender sender, Res result) {
      switch (result.status) {
         case "NOT_IN_CLAN":
            this.tell(sender, "messages.not-in-clan", "&cDu bist in keinem Clan.");
            return true;
         case "NO_RIGHTS":
            this.tell(sender, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
            return true;
         case "HIERARCHY":
            this.tell(sender, "messages.hierarchy", "&cDas geht nur mit Mitgliedern und Rollen, die unter deiner Rolle stehen.");
            return true;
         case "TARGET_NOT_FOUND":
            this.tell(sender, "messages.member-not-found", "&cIn deinem Clan gibt es keinen Spieler &e%player%&c.", "player", result.a);
            return true;
         case "SELF":
            this.tell(sender, "messages.action-self", "&cDas geht nicht mit dir selbst.");
            return true;
         case "UNKNOWN_ROLE":
            this.tell(sender, "messages.unknown-role", "&cDie Rolle &e%role% &cgibt es nicht.", "role", result.a);
            return true;
         case "UNKNOWN_CLAN":
            this.tell(sender, "messages.unknown-clan", "&cDen Clan &e%clan% &cgibt es nicht.", "clan", result.a);
            return true;
         default:
            return false;
      }
   }

   private static MemberData actorOf(Snapshot fresh, Player player) {
      return fresh.members.get(player.getUniqueId());
   }

   private void finish(Runnable after) {
      if (after != null) {
         after.run();
      }
   }

   private double chargeMoney(Player player, double cost, String failPath, String failText) {
      if (cost <= 0D) {
         return 0D;
      }
      EconomyService economy = this.plugin.getEconomyService();
      if (economy == null) {
         this.tell(player, "messages.economy-missing", "&cDas Wirtschaftssystem ist nicht verfügbar.");
         return -1D;
      }
      if (!economy.has(player, cost) || !economy.withdraw(player, cost)) {
         this.tell(player, failPath, failText, "cost", economy.format(cost));
         return -1D;
      }
      return cost;
   }

   private void refundMoney(Player player, double cost) {
      EconomyService economy = this.plugin.getEconomyService();
      if (cost > 0D && economy != null && !economy.deposit(player, cost)) {
         this.plugin.getLogger().severe("Erstattung von " + cost + " an " + player.getName() + " fehlgeschlagen. Bitte manuell prüfen.");
      }
   }

   double creationCost() {
      Object configured = this.config.get("create-cost", "free");
      String value = String.valueOf(configured).trim();
      if (value.equalsIgnoreCase("free")) {
         return 0D;
      }

      try {
         double cost = Double.parseDouble(value);
         if (Double.isFinite(cost)) {
            return Math.max(0D, cost);
         }
      } catch (NumberFormatException ignored) {
         // Use the default below when the config contains neither "free" nor a number.
      }

      this.plugin.getLogger().warning("Ungültiger Wert für features/clans/config.yml create-cost: '" + value + "'. Verwende free.");
      return 0D;
   }

   String creationCostLabel() {
      double cost = this.creationCost();
      if (cost == 0D) {
         return "Kostenlos";
      }
      EconomyService economy = this.plugin.getEconomyService();
      return economy == null ? Long.toString((long) cost) : economy.format(cost);
   }

   private String formatCost(double cost) {
      EconomyService economy = this.plugin.getEconomyService();
      if (economy != null) {
         return economy.format(cost);
      }
      return cost == (long) cost ? Long.toString((long) cost) : Double.toString(cost);
   }

   // ------------------------------------------------------------------ Erstellen

   private void handleCreate(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      if (!this.hasFeaturePermission(sender, CREATE_PERMISSION)) {
         this.tell(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
         return;
      }
      if (args.length != 3) {
         this.tell(sender, "messages.usage-create", "&7Verwendung: &f/clan create <Name> <Tag>");
         return;
      }

      int nameMin = Math.max(1, Math.min(24, this.config.getInt("name.min", 3)));
      int nameMax = Math.max(nameMin, Math.min(24, this.config.getInt("name.max", 16)));
      int tagMin = Math.max(1, Math.min(8, this.config.getInt("tag.min", 2)));
      int tagMax = Math.max(tagMin, Math.min(8, this.config.getInt("tag.max", 5)));
      String name = args[1];
      String tag = args[2].toUpperCase(Locale.ROOT);
      if (!name.matches("[A-Za-z0-9_-]{" + nameMin + "," + nameMax + "}")) {
         this.tell(sender, "messages.invalid-name", "&cDer Clan-Name darf nur Buchstaben, Zahlen, _ und - enthalten (%min% bis %max% Zeichen).",
            "min", Integer.toString(nameMin), "max", Integer.toString(nameMax));
         return;
      }
      if (!tag.matches("[A-Z0-9]{" + tagMin + "," + tagMax + "}")) {
         this.tell(sender, "messages.invalid-tag", "&cDer Tag darf nur Buchstaben und Zahlen enthalten (%min% bis %max% Zeichen).",
            "min", Integer.toString(tagMin), "max", Integer.toString(tagMax));
         return;
      }
      if (this.snapshot.members.containsKey(player.getUniqueId())) {
         this.tell(sender, "messages.already-in-clan", "&cDu bist bereits in einem Clan.");
         return;
      }

      final double cost = this.creationCost();
      EconomyService economy = this.plugin.getEconomyService();
      if (cost > 0D && economy == null) {
         this.tell(sender, "messages.economy-missing", "&cDas Wirtschaftssystem ist nicht verfügbar.");
         return;
      }
      if (cost > 0D && (!economy.has(player, cost) || !economy.withdraw(player, cost))) {
         this.tell(sender, "messages.not-enough-money", "&cDie Clan-Gründung kostet &e%cost%&c. Dir fehlt Geld.", "cost", economy.format(cost));
         return;
      }

      JoinMode mode = JoinMode.parse(this.config.getString("default-join-mode", "invite"));
      final UUID id = player.getUniqueId();
      final String playerName = player.getName();
      final ClanData data = new ClanData(name.toLowerCase(Locale.ROOT), name, tag, this.defaultColor(), "normal", System.currentTimeMillis(), mode);
      final Runnable refund = () -> this.refundMoney(player, cost);
      final String shownTag = tag;

      this.async(sender, storage -> {
         CreateResult result = storage.createClan(data, id, playerName, tag.toLowerCase(Locale.ROOT));
         if (result == CreateResult.OK) {
            this.publishSnapshot(storage.loadSnapshot());
         }
         return result;
      }, result -> {
         switch (result) {
            case OK:
               this.tell(sender, "messages.created", "&aDer Clan &e%clan% &awurde gegründet. Dein Tag wird sichtbar, sobald ein Admin den Clan verifiziert hat. Öffne das Clan-Menü mit &f/clan&a.",
                  "clan", name, "cost", this.formatCost(cost));
               this.notifyAdmins(this.msg("messages.created-notify", "&e%player% &7hat den Clan &e%clan% &7[%tag%] gegründet.",
                  "player", playerName, "clan", name, "tag", shownTag));
               break;
            case ALREADY_IN_CLAN:
               refund.run();
               this.tell(sender, "messages.already-in-clan", "&cDu bist bereits in einem Clan.");
               break;
            case TAG_TAKEN:
               refund.run();
               this.tell(sender, "messages.tag-taken", "&cDen Tag &e%tag% &cgibt es bereits. Du hast nichts bezahlt.", "tag", shownTag);
               break;
            default:
               refund.run();
               this.tell(sender, "messages.name-taken", "&cDen Clan &e%clan% &cgibt es bereits. Du hast nichts bezahlt.", "clan", name);
               break;
         }
      }, refund);
   }

   private String defaultColor() {
      String parsed = parseColor(this.config.getString("default-color", "pink"));
      return parsed == null ? "&d" : parsed;
   }

   private void notifyAdmins(String message) {
      for (Player online : Bukkit.getOnlinePlayers()) {
         if (this.hasFeaturePermission(online, ADMIN_PERMISSION)) {
            this.send(online, message);
         }
      }
   }

   // ------------------------------------------------------------------ Einladungen und Beitritt

   private void handleInvite(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      if (!this.requireArgs(sender, args, 2, "invite <Spieler>")) {
         return;
      }

      Snapshot current = this.snapshot;
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(sender, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      if (!current.can(me, "invite")) {
         this.tell(sender, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      if (clan == null) {
         this.tell(sender, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      if (clan.joinMode == JoinMode.CLOSED) {
         this.tell(sender, "messages.clan-closed", "&cDein Clan ist geschlossen. Ändere den Beitrittsmodus mit &f/clan settings joinmode invite&c.");
         return;
      }

      Player target = Bukkit.getPlayerExact(args[1]);
      if (target == null || !player.canSee(target)) {
         this.tell(sender, "messages.player-offline", "&cDer Spieler &e%player% &cist nicht online.", "player", args[1]);
         return;
      }
      if (target.getUniqueId().equals(player.getUniqueId())) {
         this.tell(sender, "messages.invite-self", "&cDu kannst dich nicht selbst einladen.");
         return;
      }
      if (current.members.containsKey(target.getUniqueId())) {
         this.tell(sender, "messages.target-in-clan", "&e%player% &cist bereits in einem Clan.", "player", target.getName());
         return;
      }
      if (current.membersOf(me.clanKey).size() >= this.config.getInt("max-members", 20)) {
         this.tell(sender, "messages.clan-full", "&cDein Clan ist voll.");
         return;
      }

      long seconds = Math.max(10, this.config.getInt("invite-expire-seconds", 60));
      this.invites.put(target.getUniqueId(), new Invite(me.clanKey, clan.name, player.getName(), System.currentTimeMillis() + seconds * 1000L));
      this.tell(sender, "messages.invite-sent", "&aDu hast &e%player% &ain den Clan eingeladen.", "player", target.getName());
      this.tell(target, "messages.invite-received", "&e%inviter% &7hat dich in den Clan &e%clan% &7eingeladen. &f/clan accept &7oder &f/clan deny &7(%seconds%s)",
         "inviter", player.getName(), "clan", clan.name, "seconds", Long.toString(seconds));
   }

   private Invite takeInvite(UUID id) {
      Invite invite = this.invites.remove(id);
      return invite == null || invite.expiresAt < System.currentTimeMillis() ? null : invite;
   }

   private void handleAccept(CommandSender sender) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      final Invite invite = this.takeInvite(player.getUniqueId());
      if (invite == null) {
         this.tell(sender, "messages.no-invite", "&cDu hast keine offene Einladung.");
         return;
      }
      this.joinClan(player, invite.clanKey, invite.clanName, false);
   }

   private void handleJoin(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null || !this.requireArgs(sender, args, 2, "join <Clan>")) {
         return;
      }
      this.joinClan(player, args[1].toLowerCase(Locale.ROOT), args[1], true);
   }

   void joinClan(Player player, String clanKey, String shownName, boolean mustBeOpen) {
      final UUID id = player.getUniqueId();
      final String playerName = player.getName();
      final int max = this.config.getInt("max-members", 20);
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         ClanData clan = fresh.clans.get(clanKey);
         if (clan == null) {
            return new Res("CLAN_GONE", shownName, "");
         }
         if (clan.joinMode == JoinMode.CLOSED) {
            return new Res("CLOSED", clan.name, "");
         }
         if (mustBeOpen && clan.joinMode != JoinMode.OPEN) {
            return new Res("NOT_OPEN", clan.name, "");
         }
         AddResult result = storage.addMember(clanKey, id, playerName, max);
         if (result == AddResult.OK) {
            this.publishSnapshot(storage.loadSnapshot());
         }
         return new Res(result.name(), clan.name, clanKey);
      }, result -> {
         switch (result.status) {
            case "OK":
               this.tell(player, "messages.joined", "&aDu bist dem Clan &e%clan% &abeigetreten.", "clan", result.a);
               this.sendToClan(result.b, this.msg("messages.joined-notify", "&e%player% &7ist dem Clan beigetreten.", "player", playerName), id);
               break;
            case "ALREADY_IN_CLAN":
               this.tell(player, "messages.already-in-clan", "&cDu bist bereits in einem Clan.");
               break;
            case "FULL":
               this.tell(player, "messages.clan-full", "&cDer Clan ist voll.");
               break;
            case "CLOSED":
               this.tell(player, "messages.clan-closed-join", "&cDer Clan &e%clan% &cist geschlossen.", "clan", result.a);
               break;
            case "NOT_OPEN":
               this.tell(player, "messages.clan-not-open", "&cDer Clan &e%clan% &cist nicht offen. Du brauchst eine Einladung.", "clan", result.a);
               break;
            default:
               this.tell(player, "messages.clan-gone", "&cDen Clan &e%clan% &cgibt es nicht (mehr).", "clan", result.a);
               break;
         }
      });
   }

   private void handleDeny(CommandSender sender) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      Invite invite = this.takeInvite(player.getUniqueId());
      if (invite == null) {
         this.tell(sender, "messages.no-invite", "&cDu hast keine offene Einladung.");
         return;
      }
      this.tell(sender, "messages.invite-denied", "&7Du hast die Einladung von &e%clan% &7abgelehnt.", "clan", invite.clanName);
      Player inviter = Bukkit.getPlayerExact(invite.inviterName);
      if (inviter != null) {
         this.tell(inviter, "messages.invite-denied-notify", "&e%player% &7hat deine Einladung abgelehnt.", "player", player.getName());
      }
   }

   // ------------------------------------------------------------------ Verlassen / Übergeben / Auflösen

   private void handleLeave(CommandSender sender) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      final UUID id = player.getUniqueId();
      final String playerName = player.getName();
      this.async(sender, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData me = fresh.members.get(id);
         if (me == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         ClanData clan = fresh.clans.get(me.clanKey);
         String clanName = clan == null ? me.clanKey : clan.name;
         if (ClanModel.OWNER.equals(me.roleKey)) {
            return new Res("OWNER_CANNOT_LEAVE", clanName, "");
         }
         storage.removeMember(id);
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("LEFT", clanName, me.clanKey);
      }, result -> {
         if (this.commonError(sender, result)) {
            return;
         }
         if (result.status.equals("OWNER_CANNOT_LEAVE")) {
            this.tell(sender, "messages.owner-delete-required",
               "&cDer Clan-Leader kann nicht austreten. Übertrage die Leitung mit &f/clan transfer <Spieler> &coder lösche den Clan mit &f/clan delete&c.");
            return;
         }
         this.closeTresorsForPlayer(id);
         if (this.subgroupManager != null) {
            this.subgroupManager.removePlayerFromClan(result.b, id);
         }
         this.tell(sender, "messages.left", "&aDu hast den Clan &e%clan% &averlassen.", "clan", result.a);
         this.sendToClan(result.b, this.msg("messages.left-notify", "&e%player% &7hat den Clan verlassen.", "player", playerName), id);
      });
   }

   void transfer(Player player, String targetName) {
      final UUID id = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData me = fresh.members.get(id);
         if (me == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         if (!ClanModel.OWNER.equals(me.roleKey)) {
            return new Res("NO_RIGHTS", "", "");
         }
         MemberData target = findMember(fresh, me.clanKey, targetName);
         if (target == null) {
            return new Res("TARGET_NOT_FOUND", targetName, "");
         }
         if (target.uuid.equals(id)) {
            return new Res("SELF", "", "");
         }
         storage.transferOwnership(me.clanKey, id, target.uuid);
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", target.name, me.clanKey);
      }, result -> {
         if (!this.commonError(player, result)) {
            this.tell(player, "messages.transfer-done", "&e%player% &aist jetzt der neue Owner. Du bist wieder Member.", "player", result.a);
            this.sendToClan(result.b, this.msg("messages.transfer-notify", "&e%player% &7ist jetzt der Owner des Clans.", "player", result.a), null);
         }
      });
   }

   private void handleDelete(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      MemberData me = this.snapshot.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(sender, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      if (!ClanModel.OWNER.equals(me.roleKey)) {
         this.tell(sender, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
         return;
      }

      UUID playerId = player.getUniqueId();
      if (args.length == 1) {
         ClanData clan = this.snapshot.clans.get(me.clanKey);
         if (clan == null) {
            this.tell(sender, "messages.clan-gone", "&cDen Clan &e%clan% &cgibt es nicht (mehr).", "clan", me.clanKey);
            return;
         }
         this.pendingDeleteConfirmations.put(playerId,
            new PendingDeleteConfirmation(me.clanKey, clan.createdAt, System.currentTimeMillis() + DELETE_CONFIRM_TIMEOUT_MILLIS));
         this.tell(sender, "messages.delete-confirm",
            "&cBist du wirklich sicher, dass du den Clan &e%clan% &clöschen möchtest? Bestätige innerhalb von 60 Sekunden mit &f/clan confirm&c.",
            "clan", clan == null ? me.clanKey : clan.name);
         return;
      }
      this.tell(sender, "messages.usage-generic", "&7Verwendung: &f/clan %usage%", "usage", "delete");
   }

   private void handleDeleteConfirm(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      if (args.length != 1) {
         this.tell(sender, "messages.usage-generic", "&7Verwendung: &f/clan %usage%", "usage", "confirm");
         return;
      }

      MemberData me = this.snapshot.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(sender, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      if (!ClanModel.OWNER.equals(me.roleKey)) {
         this.tell(sender, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
         return;
      }

      UUID playerId = player.getUniqueId();
      PendingDeleteConfirmation pending = this.pendingDeleteConfirmations.remove(playerId);
      ClanData currentClan = this.snapshot.clans.get(me.clanKey);
      boolean bypassExpiry = player.hasPermission(DELETE_CONFIRM_BYPASS_PERMISSION);
      if (pending == null || !pending.clanKey().equals(me.clanKey)
         || currentClan == null || currentClan.createdAt != pending.clanCreatedAt()
         || (!bypassExpiry && pending.expiresAt() <= System.currentTimeMillis())) {
         this.tell(sender, "messages.delete-confirm-expired", "&cEs gibt keine gültige Löschbestätigung. Starte mit &f/clan delete&c.");
         return;
      }
      this.disband(player, pending.clanKey(), pending.clanCreatedAt());
   }

   private void disband(Player player, String expectedClanKey, long expectedCreatedAt) {
      final UUID id = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData now = fresh.members.get(id);
         if (now == null || !ClanModel.OWNER.equals(now.roleKey) || !expectedClanKey.equals(now.clanKey)) {
            return new Res("DELETE_CONFIRM_INVALID", "", "");
         }
         ClanData clan = fresh.clans.get(now.clanKey);
         StringBuilder ids = new StringBuilder();
         List<UUID> removedMembers = storage.disbandOwnedClan(expectedClanKey, id, expectedCreatedAt);
         if (removedMembers == null) {
            return new Res("DELETE_CONFIRM_INVALID", "", "");
         }
         for (UUID memberId : removedMembers) {
            ids.append(memberId).append(',');
         }
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", clan == null ? now.clanKey : clan.name, ids.toString());
      }, result -> {
         if (result.status.equals("DELETE_CONFIRM_INVALID")) {
            this.tell(player, "messages.delete-confirm-expired", "&cEs gibt keine gültige Löschbestätigung. Starte mit &f/clan delete&c.");
            return;
         }
         if (this.commonError(player, result)) {
            return;
         }
         this.closeClanTresors(expectedClanKey, true);
         if (this.subgroupManager != null) {
            this.subgroupManager.removeClan(expectedClanKey);
         }
         ClaimFeature claimFeature = this.plugin.getClaimFeature();
         if (claimFeature != null) {
            claimFeature.removeClanChunks(expectedClanKey);
         }
         this.plugin.getLogger().info("Clan wurde nach bestaetigtem Owner-Befehl aufgeloest: clan=" + expectedClanKey + ", owner=" + player.getUniqueId() + " (" + player.getName() + ").");
         String message = this.msg("messages.deleted", "&aDer Clan &e%clan% &awurde gelöscht.", "clan", result.a);
         for (String part : result.b.split(",")) {
            if (!part.isEmpty()) {
               try {
                  UUID memberId = UUID.fromString(part);
                  Player online = Bukkit.getPlayer(memberId);
                  if (online != null) {
                     this.send(online, message);
                  }
               } catch (IllegalArgumentException ignored) {
                  // ignorieren
               }
            }
         }
      });
   }

   // ------------------------------------------------------------------ Info / Listen

   private void handleInfo(CommandSender sender, String[] args) {
      Snapshot current = this.snapshot;
      ClanData clan;
      if (args.length >= 2) {
         clan = current.clans.get(args[1].toLowerCase(Locale.ROOT));
      } else {
         Player player = this.requirePlayer(sender);
         if (player == null) {
            return;
         }
         MemberData me = current.members.get(player.getUniqueId());
         if (me == null) {
            this.tell(sender, "messages.not-in-clan-info", "&cDu bist in keinem Clan. Mit &f/clan info <Clan> &csiehst du andere Clans.");
            return;
         }
         clan = current.clans.get(me.clanKey);
      }
      if (clan == null) {
         this.tell(sender, "messages.unknown-clan", "&cDen Clan &e%clan% &cgibt es nicht.", "clan", args.length >= 2 ? args[1] : "");
         return;
      }
      this.sendInfo(sender, current, clan);
   }

   void sendInfo(CommandSender sender, Snapshot current, ClanData clan) {
      List<MemberData> members = new ArrayList<>(current.membersOf(clan.key));
      members.sort(Comparator.<MemberData>comparingInt(member -> -current.weight(member))
         .thenComparing(member -> member.name.toLowerCase(Locale.ROOT)));
      String owner = "-";
      int online = 0;
      List<String> formattedMembers = new ArrayList<>(members.size());
      List<String> plainMembers = new ArrayList<>(members.size());
      for (MemberData member : members) {
         boolean isOnline = this.isMemberOnlineAnywhere(member.uuid);
         if (isOnline) {
            online++;
         }
         if (ClanModel.OWNER.equals(member.roleKey)) {
            owner = member.name;
         }
         if (member.name != null && !member.name.isBlank()) {
            String srv = isOnline ? this.memberOnlineServerName(member.uuid) : null;
            String srvPart = (isOnline && srv != null && !srv.isBlank()) ? " &8(&a" + srv + "&8)" : "";
            formattedMembers.add((isOnline ? "&a" : "&7") + member.name + srvPart);
            plainMembers.add(member.name);
         }
      }
      String membersList = formattedMembers.isEmpty() ? "-" : String.join("&8, ", formattedMembers);
      String membersPlain = plainMembers.isEmpty() ? "-" : String.join(", ", plainMembers);
      String created = new SimpleDateFormat("dd.MM.yyyy").format(new Date(clan.createdAt));
      this.send(sender, this.msg("messages.info-header", "&aClan &e%clan% &7[%tag%&7]", "clan", clan.name, "tag", this.styledTag(clan)));
      this.send(sender, this.msg("messages.info-owner", "&7Owner: &f%owner%", "owner", owner));
      this.send(sender, this.msg("messages.info-status", "&7Gegründet: &f%created% &8| &7Beitritt: &f%mode%",
         "created", created, "mode", this.joinModeLabel(clan.joinMode)));
      this.send(sender, this.msg("messages.info-members", "&7Mitglieder (&f%online%&7/&f%count% &7online): &f%members%",
         "online", Integer.toString(online),
         "count", Integer.toString(members.size()),
         "members", membersList,
         "members_plain", membersPlain));
   }

   String joinModeLabel(JoinMode mode) {
      switch (mode) {
         case CLOSED:
            return this.msg("messages.mode-closed", "geschlossen");
         case OPEN:
            return this.msg("messages.mode-open", "offen");
         default:
            return this.msg("messages.mode-invite", "nur mit Einladung");
      }
   }

   private void handleMembers(CommandSender sender) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(sender, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      if (!current.can(me, "members_view")) {
         this.tell(sender, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
         return;
      }
      List<MemberData> members = new ArrayList<>(current.membersOf(me.clanKey));
      members.sort(Comparator.<MemberData>comparingInt(member -> -current.weight(member)).thenComparing(member -> member.name.toLowerCase(Locale.ROOT)));
      this.send(sender, this.msg("messages.members-header", "&aMitglieder von &e%clan%&a:", "clan", current.clans.get(me.clanKey).name));
      for (MemberData member : members) {
         boolean onlineNow = this.isMemberOnlineAnywhere(member.uuid);
         String srv = onlineNow ? this.memberOnlineServerName(member.uuid) : null;
         String srvTag = formatChatServerSuffix(onlineNow, srv);
         this.send(sender, this.msg("messages.members-line", "&8- %state%%player% &7(%role%)",
            "state", onlineNow ? "§a" : "§7", "player", member.name, "role", current.role(member.clanKey, member.roleKey).name) + srvTag);
      }
   }

   private void handleTopConsole(CommandSender sender, ClanTopRanking.TopSortMode mode) {
      List<ClanTopRanking.RankedClan> ranked = this.rankedClans(mode);
      if (ranked.isEmpty()) {
         this.tell(sender, "messages.list-empty", "&7Es gibt noch keine Clans.");
         return;
      }
      int limit = Math.max(1, Math.min(50, this.config.getInt("top-size", 10)));
      this.send(sender, "&6&lTop Clans &8(&e" + mode.label + "&8):");
      for (int i = 0; i < ranked.size() && i < limit; i++) {
         ClanTopRanking.RankedClan c = ranked.get(i);
         this.send(sender, "&8#" + c.rank() + " " + c.formattedTag() + " &e" + c.name()
            + " &8- &dLevel " + ClanTopRanking.formatInt(c.upgradeLevel())
            + " &8| &a" + c.balanceLabel()
            + " &8| &f" + c.members() + " Mitgl."
            + " &8| &b" + c.chunks() + " Chunks");
      }
   }

   private void handleList(CommandSender sender, boolean top) {
      Snapshot current = this.snapshot;
      List<ClanData> clans = new ArrayList<>(current.clans.values());
      if (clans.isEmpty()) {
         this.tell(sender, "messages.list-empty", "&7Es gibt noch keine Clans.");
         return;
      }
      clans.sort(Comparator.<ClanData>comparingInt(clan -> -current.membersOf(clan.key).size()).thenComparing(clan -> clan.key));
      int limit = Math.max(1, Math.min(50, this.config.getInt(top ? "top-size" : "list-size", top ? 10 : 30)));
      this.send(sender, this.msg(top ? "messages.top-header" : "messages.list-header", top ? "&aGrößte Clans:" : "&aAlle Clans:"));
      String line = this.msg("messages.list-line", "&8#%rank% &e%clan% &8- &f%count% &7Mitglieder &8(%mode%&8)");
      for (int index = 0; index < clans.size() && index < limit; index++) {
         ClanData clan = clans.get(index);
         this.send(sender, line.replace("%rank%", Integer.toString(index + 1)).replace("%clan%", clan.name)
            .replace("%count%", Integer.toString(current.membersOf(clan.key).size())).replace("%mode%", this.joinModeLabel(clan.joinMode)));
      }
   }

   // ------------------------------------------------------------------ Clan-Chat

   void handleAtClanChat(Player player, String message) {
      if (!this.isEnabled()) {
         this.sendPath(player, "messages.disabled", "&cDas Clan-System ist derzeit deaktiviert.");
         return;
      }
      if (!this.hasFeaturePermission(player, USE_PERMISSION)) {
         this.tell(player, "messages.no-permission", "&cDazu hast du keine Rechte.");
         return;
      }
      MemberData me = this.snapshot.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      String trimmed = message == null ? "" : message.trim();
      if (trimmed.isEmpty()) {
         this.tell(player, "messages.chat-usage", "&7Verwendung: &f@clan <Nachricht>");
         return;
      }
      this.deliverClanChat(player, trimmed);
   }

   void deliverClanChat(Player player, String rawMessage) {
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         return;
      }
      String text = rawMessage.replace("§", "");
      String template = this.config.getString("messages.chat-format", "&8[&dClan&8] &7%role% &f%player%&8: &f%message%");
      String safeToken = "\u0000CLAN_MSG\u0000";
      String clanRoleName = current.role(me.clanKey, me.roleKey).name;
      String subName = null;
      String subRoleName = null;
      if (this.isSubgroupsEnabled()) {
         ClanSubgroupManager.SubgroupData sub = this.subgroupManager.findSubgroupOfPlayer(me.clanKey, me.uuid);
         if (sub != null) {
            sub.ensureSystemRoles(this.subgroupManager.defaultMemberPermissions());
            subName = sub.name;
            ClanSubgroupManager.SubgroupRole sr = sub.roleOf(me.uuid);
            subRoleName = sr != null ? sr.name : "Mitglied";
         }
      }
      String rendered = ClanSubgroupManager.formatClanChatTemplate(template, clanRoleName, subName, subRoleName, player.getName(), safeToken);
      rendered = color(this.plugin.applyPlaceholders(player, rendered)).replace(safeToken, text);
      for (MemberData member : current.membersOf(me.clanKey)) {
         Player online = Bukkit.getPlayer(member.uuid);
         if (online != null) {
            online.sendMessage(rendered);
         }
      }
   }

   private void sendToClan(String clanKey, String message, UUID except) {
      for (MemberData member : this.snapshot.membersOf(clanKey)) {
         if (except != null && except.equals(member.uuid)) {
            continue;
         }
         Player online = Bukkit.getPlayer(member.uuid);
         if (online != null) {
            this.send(online, message);
         }
      }
   }

   boolean isChatToggled(UUID id) {
      return false;
   }

   void runSync(Runnable runnable) {
      this.sync(runnable);
   }

   // ------------------------------------------------------------------ Mitglieder verwalten

   void kick(Player player, String targetName, Runnable after) {
      final UUID actorId = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData actor = fresh.members.get(actorId);
         if (actor == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         if (!fresh.can(actor, "kick")) {
            return new Res("NO_RIGHTS", "", "");
         }
         MemberData target = findMember(fresh, actor.clanKey, targetName);
         if (target == null) {
            return new Res("TARGET_NOT_FOUND", targetName, "");
         }
         if (target.uuid.equals(actorId)) {
            return new Res("SELF", "", "");
         }
         if (fresh.weight(target) >= fresh.weight(actor)) {
            return new Res("HIERARCHY", "", "");
         }
         storage.removeMember(target.uuid);
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", target.name, target.uuid.toString() + "|" + actor.clanKey);
      }, result -> {
         if (!this.commonError(player, result)) {
            this.tell(player, "messages.kick-done", "&e%player% &awurde aus dem Clan geworfen.", "player", result.a);
            String[] kickParts = result.b.split("\\|", 2);
            UUID targetId = UUID.fromString(kickParts[0]);
            if (this.subgroupManager != null && kickParts.length > 1) {
               this.subgroupManager.removePlayerFromClan(kickParts[1], targetId);
            }
            this.closeTresorsForPlayer(targetId);
            Player online = Bukkit.getPlayer(targetId);
            if (online != null) {
               this.tell(online, "messages.kick-target", "&cDu wurdest aus dem Clan geworfen.");
            }
         }
         this.finish(after);
      });
   }

   void setRole(Player player, String targetName, String roleName, Runnable after) {
      final UUID actorId = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData actor = fresh.members.get(actorId);
         if (actor == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         if (!fresh.can(actor, "role_assign")) {
            return new Res("NO_RIGHTS", "", "");
         }
         MemberData target = findMember(fresh, actor.clanKey, targetName);
         if (target == null) {
            return new Res("TARGET_NOT_FOUND", targetName, "");
         }
         if (target.uuid.equals(actorId)) {
            return new Res("SELF", "", "");
         }
         RoleData role = fresh.roleByName(actor.clanKey, roleName);
         if (role == null) {
            return new Res("UNKNOWN_ROLE", roleName, "");
         }
         if (ClanModel.OWNER.equals(role.key)) {
            return new Res("OWNER_ROLE", "", "");
         }
         int weight = fresh.weight(actor);
         if (role.weight >= weight || fresh.weight(target) >= weight) {
            return new Res("HIERARCHY", "", "");
         }
         storage.setMemberRole(target.uuid, role.key);
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", target.name, role.name + "|" + target.uuid);
      }, result -> {
         if (result.status.equals("OWNER_ROLE")) {
            this.tell(player, "messages.owner-role", "&cDie Owner-Rolle gibst du mit &f/clan transfer <Spieler> &cab.");
         } else if (!this.commonError(player, result)) {
            String[] parts = result.b.split("\\|", 2);
            this.tell(player, "messages.setrole-done", "&e%player% &ahat jetzt die Rolle &e%role%&a.", "player", result.a, "role", parts[0]);
            UUID targetUuid = UUID.fromString(parts[1]);
            String targetMsg = this.msg("messages.setrole-target", "&aDeine Rolle im Clan ist jetzt &e%role%&a.", "role", parts[0]);
            this.notifyPlayerWorldwide(targetUuid, targetMsg);
         }
         this.finish(after);
      });
   }

   private static MemberData findMember(Snapshot fresh, String clanKey, String name) {
      if (fresh == null || clanKey == null || name == null || name.isBlank()) {
         return null;
      }
      UUID resolved = resolveKnownUuid(name);
      if (resolved != null) {
         MemberData byUuid = fresh.members.get(resolved);
         if (byUuid != null && clanKey.equals(byUuid.clanKey)) {
            return byUuid;
         }
      }
      for (MemberData member : fresh.membersOf(clanKey)) {
         if (member.name != null && member.name.equalsIgnoreCase(name)) {
            return member;
         }
      }
      return null;
   }

   private static UUID resolveKnownUuid(String raw) {
      if (raw == null || raw.isBlank()) {
         return null;
      }
      String trimmed = raw.trim();
      Player online = Bukkit.getPlayerExact(trimmed);
      if (online != null) {
         return online.getUniqueId();
      }
      try {
         return UUID.fromString(trimmed);
      } catch (IllegalArgumentException ignored) {
      }
      org.bukkit.OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(trimmed);
      return cached != null ? cached.getUniqueId() : null;
   }

   // ------------------------------------------------------------------ Rollen

   private void handleRolesList(CommandSender sender) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(sender, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      if (!current.can(me, "roles_view")) {
         this.tell(sender, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
         return;
      }
      this.send(sender, this.msg("messages.roles-header", "&aRollen deines Clans:"));
      for (RoleData role : current.rolesOf(me.clanKey)) {
         this.send(sender, this.msg("messages.roles-list-line", "&e%role% &7(Gewicht %weight%)",
            "role", role.name, "weight", Integer.toString(role.weight)));
      }
   }

   String permissionList(RoleData role) {
      if (ClanModel.OWNER.equals(role.key)) {
         return this.msg("messages.all-permissions", "alle Rechte");
      }
      List<String> labels = new ArrayList<>();
      for (String permission : ClanModel.PERMISSIONS) {
         if (role.permissions.contains(permission)) {
            labels.add(ClanModel.permissionLabel(permission));
         }
      }
      return labels.isEmpty() ? this.msg("messages.no-permissions", "keine Rechte") : String.join(", ", labels);
   }

   private void handleRole(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      if (args.length < 3) {
         this.tell(sender, "messages.usage-role", "&7Verwendung: &f/clan role <assign <Spieler> <Rolle> | create <Name> <Gewicht> | delete <Name> | weight <Name> <Gewicht> | perm <Name> <Recht> [on|off] | info <Name>>");
         return;
      }
      String sub = args[1].toLowerCase(Locale.ROOT);
      switch (sub) {
         case "assign":
         case "set":
         case "give": {
            if (args.length < 4) {
               this.tell(sender, "messages.usage-role-assign", "&7Verwendung: &f/clan role assign <Spieler> <Rolle> &8(oder &f/clan setrole <Spieler> <Rolle>&8)");
            } else {
               this.setRole(player, args[2], args[3], null);
            }
            break;
         }
         case "create":
         case "weight": {
            Integer weight = args.length >= 4 && args[3].matches("-?[0-9]{1,6}") ? Integer.valueOf(args[3]) : null;
            if (weight == null) {
               this.tell(sender, "messages.usage-role", "&7Verwendung: &f/clan role <assign <Spieler> <Rolle> | create <Name> <Gewicht> | delete <Name> | weight <Name> <Gewicht> | perm <Name> <Recht> [on|off] | info <Name>>");
            } else if (sub.equals("create")) {
               this.roleCreate(player, args[2], weight, null);
            } else {
               this.roleWeight(player, args[2], weight, null);
            }
            break;
         }
         case "delete":
            this.roleDelete(player, args[2], null);
            break;
         case "perm": {
            if (args.length < 4 || !ClanModel.PERMISSIONS.contains(args[3].toLowerCase(Locale.ROOT))) {
               this.tell(sender, "messages.invalid-permission", "&cUnbekanntes Recht. Möglich: &f%list%", "list", String.join(", ", ClanModel.PERMISSIONS));
               break;
            }
            Boolean enable = args.length >= 5 ? (args[4].equalsIgnoreCase("on") ? Boolean.TRUE : args[4].equalsIgnoreCase("off") ? Boolean.FALSE : null) : null;
            this.rolePerm(player, args[2], args[3].toLowerCase(Locale.ROOT), enable, null);
            break;
         }
         case "info": {
            Snapshot current = this.snapshot;
            MemberData me = current.members.get(player.getUniqueId());
            if (me == null) {
               this.tell(sender, "messages.not-in-clan", "&cDu bist in keinem Clan.");
            } else if (!current.can(me, "roles_view")) {
               this.tell(sender, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
            } else {
               RoleData role = current.roleByName(me.clanKey, args[2]);
               if (role == null) {
                  this.tell(sender, "messages.unknown-role", "&cDie Rolle &e%role% &cgibt es nicht.", "role", args[2]);
               } else {
                  this.send(sender, this.msg("messages.roles-line", "&e%role% &7(Gewicht %weight%) &8- &f%perms%",
                     "role", role.name, "weight", Integer.toString(role.weight), "perms", this.permissionList(role)));
               }
            }
            break;
         }
         default:
            // Direkt-Kurzform: /clan role <Spieler> <Rolle>
            if (args.length == 3) {
               this.setRole(player, args[1], args[2], null);
            } else {
               this.tell(sender, "messages.usage-role", "&7Verwendung: &f/clan role <assign <Spieler> <Rolle> | create <Name> <Gewicht> | delete <Name> | weight <Name> <Gewicht> | perm <Name> <Recht> [on|off] | info <Name>>");
            }
            break;
      }
   }

   void roleCreate(Player player, String roleName, int weight, Runnable after) {
      if (!roleName.matches("[A-Za-z0-9_-]{2,16}")) {
         this.tell(player, "messages.invalid-role-name", "&cRollennamen dürfen nur Buchstaben, Zahlen, _ und - enthalten (2 bis 16 Zeichen).");
         this.finish(after);
         return;
      }
      final int minWeight = this.defaults.memberWeight + 1;
      final int maxRoles = Math.max(1, this.config.getInt("max-roles", 10));
      final UUID actorId = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData actor = fresh.members.get(actorId);
         if (actor == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         if (!fresh.can(actor, "roles_edit")) {
            return new Res("NO_RIGHTS", "", "");
         }
         int actorWeight = fresh.weight(actor);
         if (weight < minWeight || weight >= actorWeight) {
            return new Res("BAD_WEIGHT", minWeight + "", (actorWeight - 1) + "");
         }
         RoleData role = new RoleData(roleName.toLowerCase(Locale.ROOT), roleName, weight, new LinkedHashSet<>(), false);
         RoleResult result = storage.createRole(actor.clanKey, role, maxRoles);
         if (result == RoleResult.OK) {
            this.publishSnapshot(storage.loadSnapshot());
         }
         return new Res(result.name(), roleName, Integer.toString(maxRoles));
      }, result -> {
         this.roleResult(player, result, "role-created", "&aDie Rolle &e%role% &awurde erstellt. Rechte vergibst du mit &f/clan role perm %role% <Recht> on&a.");
         this.finish(after);
      });
   }

   void roleDelete(Player player, String roleName, Runnable after) {
      final UUID actorId = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData actor = fresh.members.get(actorId);
         if (actor == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         if (!fresh.can(actor, "roles_edit")) {
            return new Res("NO_RIGHTS", "", "");
         }
         RoleData role = fresh.roleByName(actor.clanKey, roleName);
         if (role == null) {
            return new Res("UNKNOWN_ROLE", roleName, "");
         }
         if (role.system) {
            return new Res("SYSTEM_ROLE", role.name, "");
         }
         if (role.weight >= fresh.weight(actor)) {
            return new Res("HIERARCHY", "", "");
         }
         storage.deleteRole(actor.clanKey, role.key);
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", role.name, "");
      }, result -> {
         this.roleResult(player, result, "role-deleted", "&aDie Rolle &e%role% &awurde gelöscht. Ihre Mitglieder sind jetzt Member.");
         this.finish(after);
      });
   }

   void roleWeight(Player player, String roleName, int weight, Runnable after) {
      final int minWeight = this.defaults.memberWeight + 1;
      final UUID actorId = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData actor = fresh.members.get(actorId);
         if (actor == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         if (!fresh.can(actor, "roles_edit")) {
            return new Res("NO_RIGHTS", "", "");
         }
         RoleData role = fresh.roleByName(actor.clanKey, roleName);
         if (role == null) {
            return new Res("UNKNOWN_ROLE", roleName, "");
         }
         if (role.system) {
            return new Res("SYSTEM_ROLE", role.name, "");
         }
         int actorWeight = fresh.weight(actor);
         if (role.weight >= actorWeight) {
            return new Res("HIERARCHY", "", "");
         }
         if (weight < minWeight || weight >= actorWeight) {
            return new Res("BAD_WEIGHT", minWeight + "", (actorWeight - 1) + "");
         }
         storage.updateRole(actor.clanKey, role.key, weight, role.permissions);
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", role.name, Integer.toString(weight));
      }, result -> {
         this.roleResult(player, result, "role-weight-done", "&aDie Rolle &e%role% &ahat jetzt das Gewicht &e%value%&a.");
         this.finish(after);
      });
   }

   void rolePerm(Player player, String roleName, String permission, Boolean enable, Runnable after) {
      final UUID actorId = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData actor = fresh.members.get(actorId);
         if (actor == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         if (!fresh.can(actor, "roles_edit")) {
            return new Res("NO_RIGHTS", "", "");
         }
         RoleData role = fresh.roleByName(actor.clanKey, roleName);
         if (role == null) {
            return new Res("UNKNOWN_ROLE", roleName, "");
         }
         if (ClanModel.OWNER.equals(role.key)) {
            return new Res("OWNER_FIXED", role.name, "");
         }
         if (!ClanModel.OWNER.equals(actor.roleKey) && role.weight >= fresh.weight(actor)) {
            return new Res("HIERARCHY", "", "");
         }
         boolean turnOn = enable == null ? !role.permissions.contains(permission) : enable;
         if (turnOn && !fresh.can(actor, permission)) {
            return new Res("PERMISSION_LACKING", ClanModel.permissionLabel(permission), "");
         }
         Set<String> updated = new LinkedHashSet<>(role.permissions);
         if (turnOn) {
            updated.add(permission);
         } else {
            updated.remove(permission);
         }
         storage.updateRole(actor.clanKey, role.key, role.weight, updated);
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", role.name, ClanModel.permissionLabel(permission) + "|" + (turnOn ? "an" : "aus"));
      }, result -> {
         if (result.status.equals("OK")) {
            String[] parts = result.b.split("\\|", 2);
            this.tell(player, "messages.role-perm-done", "&aRecht &e%perm% &afür &e%role% &a: &f%state%", "perm", parts[0], "role", result.a, "state", parts[1]);
         } else {
            this.roleResult(player, result, "", "");
         }
         this.finish(after);
      });
   }

   private void roleResult(Player player, Res result, String okPath, String okText) {
      switch (result.status) {
         case "OK":
            this.tell(player, "messages." + okPath, okText, "role", result.a, "value", result.b);
            break;
         case "EXISTS":
            this.tell(player, "messages.role-exists", "&cEine Rolle mit diesem Namen gibt es schon.");
            break;
         case "LIMIT":
            this.tell(player, "messages.role-limit", "&cDein Clan kann höchstens %max% eigene Rollen haben.", "max", result.b);
            break;
         case "BAD_WEIGHT":
            this.tell(player, "messages.role-bad-weight", "&cDas Gewicht muss zwischen &e%min% &cund &e%max% &cliegen (unter deiner eigenen Rolle).", "min", result.a, "max", result.b);
            break;
         case "SYSTEM_ROLE":
            this.tell(player, "messages.role-system", "&cDie Rolle &e%role% &cist eine Standardrolle und kann so nicht geändert werden.", "role", result.a);
            break;
         case "OWNER_FIXED":
            this.tell(player, "messages.role-owner-fixed", "&cDie Owner-Rolle hat immer alle Rechte und kann nicht bearbeitet werden.");
            break;
         case "PERMISSION_LACKING":
            this.tell(player, "messages.role-perm-lacking", "&cDu kannst nur Rechte vergeben, die du selbst hast: &e%perm%", "perm", result.a);
            break;
         default:
            this.commonError(player, result);
            break;
      }
   }

   // ------------------------------------------------------------------ Farbe, Name, Tag, Einstellungen

   void buyColor(Player player, String parsed, Runnable after) {
      if (!this.hasFeaturePermission(player, COLOR_PERMISSION)) {
         this.tell(player, "messages.no-permission", "&cDazu hast du keine Rechte.");
         this.finish(after);
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         this.finish(after);
         return;
      }
      if (!current.can(me, "color")) {
         this.tell(player, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
         this.finish(after);
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      if (clan != null && clan.color.equalsIgnoreCase(parsed)) {
         this.tell(player, "messages.same-color", "&cDein Clan hat diese Farbe schon.");
         this.finish(after);
         return;
      }

      final double cost = this.colorCost(parsed);
      final String costLabel = this.colorCostLabel(parsed);
      final UUID id = player.getUniqueId();
      final Runnable refund;
      if (cost <= 0D) {
         refund = () -> {};
      } else if (this.colorCurrency().equals("crystals")) {
         KristallFeature kristall = this.plugin.getKristallFeature();
         if (kristall == null || !kristall.isEnabled()) {
            this.tell(player, "messages.kristall-missing", "&cDas Kristall-System ist nicht verfügbar.");
            this.finish(after);
            return;
         }
         final long crystalCost = (long) Math.ceil(cost);
         try {
            if (!kristall.withdrawBalance(id, crystalCost)) {
               this.tell(player, "messages.not-enough-color-currency", "&cDie Tag-Farbe kostet &e%cost%&c. Dein Kontostand: &e%balance%&c.",
                  "cost", costLabel, "balance", Long.toString(kristall.getBalance(id)) + " Kristalle");
               this.finish(after);
               return;
            }
         } catch (IOException exception) {
            this.plugin.getLogger().severe("Kristallabbuchung für " + player.getName() + " fehlgeschlagen: " + exception.getMessage());
            this.tell(player, "messages.kristall-save-failed", "&cDein Kristallkonto konnte nicht gespeichert werden.");
            this.finish(after);
            return;
         }
         refund = () -> {
            try {
               kristall.depositBalance(id, crystalCost);
            } catch (IOException exception) {
               this.plugin.getLogger().severe("Kristallerstattung für " + id + " fehlgeschlagen (" + crystalCost + "): " + exception.getMessage() + ". Bitte Konto manuell prüfen.");
            }
         };
      } else {
         EconomyService economy = this.plugin.getEconomyService();
         if (economy == null) {
            this.tell(player, "messages.economy-missing", "&cDas Wirtschaftssystem ist nicht verfügbar.");
            this.finish(after);
            return;
         }
         if (!economy.has(player, cost) || !economy.withdraw(player, cost)) {
            this.tell(player, "messages.not-enough-color-currency", "&cDie Tag-Farbe kostet &e%cost%&c. Dein Kontostand: &e%balance%&c.",
               "cost", costLabel, "balance", economy.format(economy.balance(player)));
            this.finish(after);
            return;
         }
         refund = () -> this.refundMoney(player, cost);
      }

      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData now = fresh.members.get(id);
         if (now == null || !fresh.can(now, "color")) {
            return new Res("NO_RIGHTS", "", "");
         }
         ClanData freshClan = fresh.clans.get(now.clanKey);
         if (freshClan == null) {
            return new Res("UNKNOWN_CLAN", now.clanKey, "");
         }
         if (freshClan.color.equalsIgnoreCase(parsed)) {
            return new Res("SAME", "", "");
         }
         storage.setColor(now.clanKey, parsed);
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", now.clanKey, "");
      }, result -> {
         if (result.status.equals("OK")) {
            String template = this.config.getString("messages.color-done", "&aDie Tag-Farbe wurde geändert. &7(%cost%)");
            template = template.replace("%cost% Kristalle", "%cost%").replace("%cost% kristalle", "%cost%");
            this.send(player, template.replace("%cost%", costLabel));
         } else if (result.status.equals("SAME")) {
            refund.run();
            this.tell(player, "messages.same-color", "&cDein Clan hat diese Farbe schon.");
         } else {
            refund.run();
            this.tell(player, "messages.no-rights", "&cDazu hast du im Clan keine Rechte. Die Kosten wurden erstattet.");
         }
         this.finish(after);
      }, () -> {
         refund.run();
         this.finish(after);
      });
   }

   void setTagStyle(Player player, String requestedStyle, Runnable after) {
      if (!this.hasFeaturePermission(player, COLOR_PERMISSION)) {
         this.tell(player, "messages.no-permission", "&cDazu hast du keine Rechte.");
         this.finish(after);
         return;
      }
      String style = requestedStyle.toLowerCase(Locale.ROOT);
      if (!style.equals("normal") && !style.equals("bold")) {
         this.tell(player, "messages.invalid-style", "&cDer Clan-Tag-Stil muss &enormal &coder &ebold &csein.");
         this.finish(after);
         return;
      }

      Snapshot current = this.snapshot;
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         this.finish(after);
         return;
      }
      if (!current.can(me, "color")) {
         this.tell(player, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
         this.finish(after);
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      if (clan != null && clan.tagStyle.equals(style)) {
         this.tell(player, "messages.same-style", "&cDein Clan nutzt diesen Tag-Stil bereits.");
         this.finish(after);
         return;
      }

      UUID id = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData now = fresh.members.get(id);
         if (now == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         if (!fresh.can(now, "color")) {
            return new Res("NO_RIGHTS", "", "");
         }
         ClanData freshClan = fresh.clans.get(now.clanKey);
         if (freshClan == null) {
            return new Res("UNKNOWN_CLAN", now.clanKey, "");
         }
         if (freshClan.tagStyle.equals(style)) {
            return new Res("SAME", style, "");
         }
         storage.setTagStyle(now.clanKey, style);
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", style, now.clanKey);
      }, result -> {
         switch (result.status) {
            case "OK":
               this.tell(player, "messages.style-done", "&aDer Clan-Tag-Stil ist jetzt &e%style%&a. Die Änderung ist kostenlos.", "style", result.a);
               this.sendToClan(result.b, this.msg("messages.style-notify", "&7Der Clan-Tag-Stil wurde kostenlos auf &e%style% &7gestellt.", "style", result.a), id);
               break;
            case "SAME":
               this.tell(player, "messages.same-style", "&cDein Clan nutzt diesen Tag-Stil bereits.");
               break;
            default:
               this.commonError(player, result);
               break;
         }
         this.finish(after);
      });
   }

   void renameClan(Player player, String newName, Runnable after) {
      int nameMin = Math.max(1, Math.min(24, this.config.getInt("name.min", 3)));
      int nameMax = Math.max(nameMin, Math.min(24, this.config.getInt("name.max", 16)));
      if (!newName.matches("[A-Za-z0-9_-]{" + nameMin + "," + nameMax + "}")) {
         this.tell(player, "messages.invalid-name", "&cDer Clan-Name darf nur Buchstaben, Zahlen, _ und - enthalten (%min% bis %max% Zeichen).",
            "min", Integer.toString(nameMin), "max", Integer.toString(nameMax));
         this.finish(after);
         return;
      }
      MemberData me = this.snapshot.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         this.finish(after);
         return;
      }
      if (!this.snapshot.can(me, "rename")) {
         this.tell(player, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
         this.finish(after);
         return;
      }

      double cost = this.chargeMoney(player, Math.max(0D, this.config.getDouble("rename-cost", 0D)), "messages.not-enough-money-rename", "&cDie Umbenennung kostet &e%cost%&c. Dir fehlt Geld.");
      if (cost < 0D) {
         this.finish(after);
         return;
      }
      this.closeClanTresors(me.clanKey, false);
      final double paid = cost;
      final UUID id = player.getUniqueId();
      final Runnable refund = () -> this.refundMoney(player, paid);
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData now = fresh.members.get(id);
         if (now == null || !fresh.can(now, "rename")) {
            return new Res("NO_RIGHTS", "", "");
         }
         ClanData currentClan = fresh.clans.get(now.clanKey);
         if (currentClan == null) {
            return new Res("UNKNOWN_CLAN", now.clanKey, "");
         }
         String oldKey = now.clanKey;
         String newKey = newName.toLowerCase(Locale.ROOT);
         if (currentClan.name.equals(newName)) {
            return new Res("SAME", newName, "");
         }
         if (!storage.renameClan(oldKey, newKey, newName)) {
            return new Res("NAME_TAKEN", newName, "");
         }
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", newName, oldKey + "|" + newKey);
      }, result -> {
         switch (result.status) {
            case "OK": {
               String[] keys = result.b.split("\\|", 2);
               String oldKey = keys[0];
               String newKey = keys.length > 1 ? keys[1] : oldKey;
               ClaimFeature claimFeature = this.plugin.getClaimFeature();
               if (claimFeature != null) {
                  claimFeature.renameClanChunks(oldKey, newKey, result.a);
               }
               if (this.subgroupManager != null) {
                  this.subgroupManager.renameClan(oldKey, newKey);
               }
               this.tell(player, "messages.rename-done", "&aDein Clan heißt jetzt &e%clan%&a.", "clan", result.a);
               this.sendToClan(newKey, this.msg("messages.rename-notify", "&7Der Clan heißt jetzt &e%clan%&7.", "clan", result.a), id);
               break;
            }
            case "NAME_TAKEN":
               refund.run();
               this.tell(player, "messages.name-taken-free", "&cDen Clan &e%clan% &cgibt es bereits.", "clan", result.a);
               break;
            case "SAME":
               refund.run();
               this.tell(player, "messages.same-name", "&cDein Clan heißt schon so.");
               break;
            default:
               refund.run();
               this.commonError(player, result);
               break;
         }
         this.finish(after);
      }, () -> {
         refund.run();
         this.finish(after);
      });
   }

   void changeTag(Player player, String rawTag, Runnable after) {
      int tagMin = Math.max(1, Math.min(8, this.config.getInt("tag.min", 2)));
      int tagMax = Math.max(tagMin, Math.min(8, this.config.getInt("tag.max", 5)));
      final String tag = rawTag.toUpperCase(Locale.ROOT);
      if (!tag.matches("[A-Z0-9]{" + tagMin + "," + tagMax + "}")) {
         this.tell(player, "messages.invalid-tag", "&cDer Tag darf nur Buchstaben und Zahlen enthalten (%min% bis %max% Zeichen).",
            "min", Integer.toString(tagMin), "max", Integer.toString(tagMax));
         this.finish(after);
         return;
      }
      final UUID id = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData now = fresh.members.get(id);
         if (now == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         if (!fresh.can(now, "tag")) {
            return new Res("NO_RIGHTS", "", "");
         }
         ClanData clan = fresh.clans.get(now.clanKey);
         if (clan == null) {
            return new Res("UNKNOWN_CLAN", now.clanKey, "");
         }
         if (clan.tag.equals(tag)) {
            return new Res("SAME", tag, "");
         }
         if (!storage.setTag(now.clanKey, tag, tag.toLowerCase(Locale.ROOT))) {
            return new Res("TAG_TAKEN", tag, "");
         }
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", tag, "");
      }, result -> {
         switch (result.status) {
            case "OK":
               this.tell(player, "messages.tag-done", "&aDer Tag deines Clans ist jetzt &e%tag%&a. Das war kostenlos.", "tag", result.a);
               break;
            case "TAG_TAKEN":
               this.tell(player, "messages.tag-taken-free", "&cDen Tag &e%tag% &cgibt es bereits.", "tag", result.a);
               break;
            case "SAME":
               this.tell(player, "messages.same-tag", "&cDein Clan hat diesen Tag schon.");
               break;
            default:
               this.commonError(player, result);
               break;
         }
         this.finish(after);
      });
   }

   private void handleSettings(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(sender, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      if (clan == null) {
         this.tell(sender, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      if (args.length < 2) {
         boolean pvpOn = this.isClanChunkSettingEnabled(clan.key, "pvp_member");
         boolean explOn = this.isClanChunkSettingEnabled(clan.key, "explosion");
         this.send(sender, "&6&lClan-Einstellungen &7(&r" + this.formatTag(clan) + "&7):");
         sender.sendMessage(color(" &8▪ &7Beitritt: &f" + this.joinModeLabel(clan.joinMode) + " &8(&f/clan settings join <invite|close|open>&8)"));
         sender.sendMessage(color(" &8▪ &7PvP Member: " + (pvpOn ? "&aAN" : "&cAUS") + " &8(&f/clan settings pvp <true|false>&8)"));
         sender.sendMessage(color(" &8▪ &7Explosionen: " + (explOn ? "&aAN" : "&cAUS") + " &8(&f/clan settings explosion <true|false>&8)"));
         return;
      }
      String key = args[1].toLowerCase(Locale.ROOT);
      if (key.equals("join") || key.equals("joinmode")) {
         JoinMode mode = args.length >= 3 ? JoinMode.parse(args[2]) : null;
         if (mode == null) {
            this.tell(sender, "messages.settings-joinmode", "&7Beitritt: &f%mode% &8| &7Ändern: &f/clan settings join <invite|close|open>",
               "mode", this.joinModeLabel(clan.joinMode));
            return;
         }
         this.setJoinMode(player, mode, null);
         return;
      }
      if (key.equals("pvp") || key.equals("pvp_member") || key.equals("pvpmember")
         || key.equals("explosion") || key.equals("explosions") || key.equals("tnt")) {
         String flag = (key.startsWith("pvp")) ? "pvp_member" : "explosion";
         String label = flag.equals("pvp_member") ? "PvP Member" : "Explosionen";
         String cmdName = flag.equals("pvp_member") ? "pvp" : "explosion";
         if (args.length < 3) {
            boolean cur = this.isClanChunkSettingEnabled(clan.key, flag);
            this.send(sender, "&7" + label + ": " + (cur ? "&aAN" : "&cAUS") + " &8| &7Ändern: &f/clan settings " + cmdName + " <true|false>");
            return;
         }
         if (!current.can(me, "settings")) {
            this.tell(sender, "messages.no-rights", "&cDafür hat deine Clan-Rolle keine Berechtigung.");
            return;
         }
         Boolean parsed = parseBooleanSettingValue(args[2]);
         if (parsed == null) {
            this.send(sender, "&7Verwendung: &f/clan settings " + cmdName + " <true|false>");
            return;
         }
         if (this.setClanChunkSetting(clan.key, flag, parsed)) {
            this.send(sender, "&aClan-Einstellung &e" + label + " &aauf " + (parsed ? "&aAN (true)" : "&cAUS (false)") + " &agesetzt.");
         } else {
            this.send(sender, "&cDas Claim-Feature ist nicht verfügbar.");
         }
         return;
      }
      this.send(sender, "&7Verwendung: &f/clan settings <join <invite|close|open> | pvp <true|false> | explosion <true|false>>");
   }

   static Boolean parseBooleanSettingValue(String raw) {
      if (raw == null) {
         return null;
      }
      return switch (raw.trim().toLowerCase(Locale.ROOT)) {
         case "true", "on", "an", "1", "yes", "ja" -> Boolean.TRUE;
         case "false", "off", "aus", "0", "no", "nein" -> Boolean.FALSE;
         default -> null;
      };
   }

   static List<String> completeClanSettingsArgs(String[] args) {
      if (args.length == 2) {
         return List.of("join", "explosion", "pvp");
      }
      if (args.length == 3) {
         String k = args[1].toLowerCase(Locale.ROOT);
         if (k.equals("join") || k.equals("joinmode")) {
            return List.of("invite", "close", "open");
         }
         if (k.equals("explosion") || k.equals("explosions") || k.equals("tnt")
            || k.equals("pvp") || k.equals("pvp_member") || k.equals("pvpmember")) {
            return List.of("true", "false");
         }
      }
      return List.of();
   }

   void setJoinMode(Player player, JoinMode mode, Runnable after) {
      final UUID id = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData now = fresh.members.get(id);
         if (now == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         if (!fresh.can(now, "settings")) {
            return new Res("NO_RIGHTS", "", "");
         }
         storage.setJoinMode(now.clanKey, mode);
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", mode.name(), "");
      }, result -> {
         if (!this.commonError(player, result)) {
            this.tell(player, "messages.joinmode-done", "&aBeitritt: &e%mode%", "mode", this.joinModeLabel(JoinMode.valueOf(result.a)));
         }
         this.finish(after);
      });
   }

   void setJoinModeAdmin(Player player, String clanKey, JoinMode mode, Runnable after) {
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         if (!fresh.clans.containsKey(clanKey)) {
            return new Res("CLAN_GONE", clanKey, "");
         }
         storage.setJoinMode(clanKey, mode);
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", mode.name(), "");
      }, result -> {
         if (!this.commonError(player, result)) {
            this.tell(player, "messages.joinmode-done", "&aBeitritt: &e%mode%", "mode", this.joinModeLabel(JoinMode.valueOf(result.a)));
         }
         this.finish(after);
      });
   }

   // ------------------------------------------------------------------ Clan-Homes

   private boolean validHomeName(String name) {
      return name != null && name.matches("[A-Za-z0-9_-]{1,16}");
   }

   void setHome(Player player, String name, Runnable after) {
      if (!this.validHomeName(name)) {
         this.tell(player, "messages.invalid-home-name", "&cHome-Namen dürfen nur Buchstaben, Zahlen, _ und - enthalten (1 bis 16 Zeichen).");
         this.finish(after);
         return;
      }
      Location location = player.getLocation();
      if (location == null || location.getWorld() == null) {
         this.finish(after);
         return;
      }
      final String serverId = this.resolveServerId();
      final int maxHomes = this.maxHomes();
      final UUID id = player.getUniqueId();
      final String playerName = player.getName();
      final String worldName = location.getWorld().getName();
      final double x = location.getX();
      final double y = location.getY();
      final double z = location.getZ();
      final float yaw = location.getYaw();
      final float pitch = location.getPitch();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData now = fresh.members.get(id);
         if (now == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         if (!fresh.can(now, "home_set")) {
            return new Res("NO_RIGHTS", "", "");
         }
         HomeResult result = storage.setHome(new HomeData(now.clanKey, name, serverId, worldName, x, y, z, yaw, pitch, playerName), maxHomes);
         if (result == HomeResult.OK) {
            this.publishSnapshot(storage.loadSnapshot());
         }
         return new Res(result.name(), name, Integer.toString(maxHomes));
      }, result -> {
         if (result.status.equals("OK")) {
            this.tell(player, "messages.home-set", "&aClan-Home &e%home% &agesetzt.", "home", result.a);
         } else if (result.status.equals("LIMIT")) {
            this.tell(player, "messages.home-limit", "&cDein Clan kann höchstens &e%max% &cHomes haben. Lösche erst eins mit &f/clan delhome <Name>&c.", "max", result.b);
         } else {
            this.commonError(player, result);
         }
         this.finish(after);
      });
   }

   void deleteHome(Player player, String name, Runnable after) {
      final UUID id = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         MemberData now = fresh.members.get(id);
         if (now == null) {
            return new Res("NOT_IN_CLAN", "", "");
         }
         if (!fresh.can(now, "home_set")) {
            return new Res("NO_RIGHTS", "", "");
         }
         HomeData home = fresh.home(now.clanKey, name);
         if (home == null) {
            return new Res("NO_HOME", name, "");
         }
         storage.deleteHome(now.clanKey, home.name);
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", home.name, "");
      }, result -> {
         if (result.status.equals("OK")) {
            this.tell(player, "messages.home-deleted", "&aClan-Home &e%home% &awurde gelöscht.", "home", result.a);
         } else if (result.status.equals("NO_HOME")) {
            this.tell(player, "messages.home-unknown", "&cEs gibt kein Clan-Home &e%home%&c.", "home", result.a);
         } else {
            this.commonError(player, result);
         }
         this.finish(after);
      });
   }

   void teleportHome(Player player, String name) {
      this.teleportHome(player, name, false);
   }

   void teleportHome(Player player, String name, boolean includeMobs) {
      if (name == null || name.isBlank()) {
         this.handleHomesList(player);
         return;
      }
      final UUID id = player.getUniqueId();
      final String localServer = this.resolveServerId();
      final boolean useDb = this.dbSettings != null;
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         this.publishSnapshot(fresh);
         MemberData me = fresh.members.get(id);
         if (me == null) {
            return new Object[] {"NOT_IN_CLAN", null};
         }
         if (!fresh.can(me, "home_use")) {
            return new Object[] {"NO_RIGHTS", null};
         }
         HomeData home = fresh.home(me.clanKey, name);
         if (home == null) {
            return new Object[] {"NO_HOME", null};
         }
         if (useDb && !home.serverId.isEmpty() && !localServer.isEmpty() && !home.serverId.equalsIgnoreCase(localServer)) {
            storage.savePendingTeleport(id, me.clanKey, home.name, home.serverId, System.currentTimeMillis() + PENDING_HOME_TP_TIMEOUT_MILLIS);
            return new Object[] {"REMOTE", home};
         }
         return new Object[] {"LOCAL", home};
      }, outcome -> {
         if (!player.isOnline()) {
            return;
         }
         String status = (String) outcome[0];
         HomeData home = (HomeData) outcome[1];
         switch (status) {
            case "NOT_IN_CLAN":
               this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
               return;
            case "NO_RIGHTS":
               this.tell(player, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
               return;
            case "NO_HOME":
               this.tell(player, "messages.home-unknown", "&cEs gibt kein Clan-Home &e%home%&c.", "home", name);
               return;
            case "REMOTE": {
               TeleportFeature teleportFeature = this.plugin.getTeleportFeature();
               boolean mobsStaged = false;
               if (includeMobs) {
                  if (teleportFeature != null) {
                     mobsStaged = teleportFeature.stageCrossServerMobs(player, home.serverId) == TeleportFeature.CrossServerMobStageResult.STAGED;
                  } else {
                     this.send(player, "&eHinweis: Das Teleportsystem ist deaktiviert — Mobs können nicht über Servergrenzen mitgenommen werden.");
                  }
               }
               if (this.dispatchServerSwitchCommand(player, home.serverId, home.name)) {
                  this.tell(player, "messages.home-remote", "&eVerbinde dich mit &6%server% &efür das Clan-Home &6%home%&e.", "server", home.serverId, "home", home.name);
               } else {
                  this.deletePendingTeleportAsync(id);
                  if (mobsStaged && teleportFeature != null) {
                     teleportFeature.cancelStagedCrossServerMobs(player, home.serverId);
                  }
                  this.tell(player, "messages.home-remote-failed", "&cDer Serverwechsel konnte nicht gestartet werden.");
               }
               return;
            }
            case "LOCAL":
               this.teleportToLocalHome(player, home, includeMobs);
               return;
            default:
               return;
         }
      });
   }

   private void deletePendingTeleportAsync(UUID playerId) {
      ClanStorage current = this.currentStorage();
      if (current == null || this.shuttingDown) {
         return;
      }
      try {
         this.worker.execute(() -> {
            try {
               current.deletePendingTeleport(playerId);
            } catch (Exception ignored) {
            }
         });
      } catch (RuntimeException ignored) {
      }
   }

   private void teleportToLocalHome(Player player, HomeData home) {
      this.teleportToLocalHome(player, home, false);
   }

   private void teleportToLocalHome(Player player, HomeData home, boolean includeMobs) {
      World world = Bukkit.getWorld(home.world);
      if (world == null && this.config.getBoolean("world-fallback", true)) {
         File worldDir = new File(Bukkit.getWorldContainer(), home.world);
         if (worldDir.isDirectory() && new File(worldDir, "level.dat").isFile()) {
            WorldCreator creator = new WorldCreator(home.world);
            if (new File(worldDir, "DIM-1").isDirectory() || home.world.endsWith("_nether")) {
               creator.environment(World.Environment.NETHER);
            } else if (new File(worldDir, "DIM1").isDirectory() || home.world.endsWith("_the_end")) {
               creator.environment(World.Environment.THE_END);
            }
            world = Bukkit.createWorld(creator);
         }
      }
      if (world == null) {
         this.tell(player, "messages.home-world-missing", "&cDie Welt dieses Homes ist gerade nicht verfügbar.");
         return;
      }
      Location destination = new Location(world, home.x, home.y, home.z, home.yaw, home.pitch);
      boolean ok = includeMobs
         ? MobTeleportUtil.teleportPlayerWithMobs(this.plugin, player, destination, msg -> this.send(player, msg))
         : player.teleport(destination);
      if (!ok) {
         this.tell(player, "messages.home-teleport-failed", "&cTeleportation zum Clan-Home wurde abgebrochen.");
         return;
      }
      this.tell(player, "messages.home-teleported", "&aDu wurdest zum Clan-Home &e%home% &ateleportiert.", "home", home.name);
   }

   private boolean dispatchServerSwitchCommand(Player player, String serverName, String homeName) {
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
               this.plugin.getLogger().warning("Konsolen-Befehl für Serverwechsel fehlgeschlagen (" + commandLine + "): " + exception.getMessage());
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
         this.plugin.getLogger().warning("Standard-Serverwechsel zu '" + serverName + "' fehlgeschlagen: " + exception.getMessage());
         return false;
      }
   }

   private void handleHomesList(CommandSender sender) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      final UUID id = player.getUniqueId();
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         this.publishSnapshot(fresh);
         return fresh;
      }, current -> {
         if (!player.isOnline()) {
            return;
         }
         MemberData me = current.members.get(id);
         if (me == null) {
            this.tell(sender, "messages.not-in-clan", "&cDu bist in keinem Clan.");
            return;
         }
         if (!current.can(me, "home_use")) {
            this.tell(sender, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
            return;
         }
         List<HomeData> homes = current.homesOf(me.clanKey);
         if (homes.isEmpty()) {
            this.tell(sender, "messages.homes-empty", "&7Dein Clan hat noch kein Home. Setze eins mit &f/clan sethome <Name>&7.");
            return;
         }
         this.send(sender, this.msg("messages.homes-header", "&aClan-Homes (%count%/%max%):", "count", Integer.toString(homes.size()), "max", Integer.toString(this.maxHomes())));
         for (HomeData home : homes) {
            this.send(sender, this.msg("messages.homes-line", "&8- &e%home% &7(%server%)", "home", home.name, "server", home.serverId.isEmpty() ? "lokal" : home.serverId));
         }
         this.tell(sender, "messages.homes-use", "&7Teleportiere mit &f/clan home <Name>&7.");
      });
   }

   // ------------------------------------------------------------------ Clan-Chunks

   private void handleChunk(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      ClaimFeature claimFeature = this.plugin.getClaimFeature();
      if (claimFeature == null || !claimFeature.isEnabled()) {
         this.send(player, "&cDas Claim-Feature ist derzeit nicht verfügbar.");
         return;
      }
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      if (clan == null) {
         this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      String sub = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "list";
      switch (sub) {
         case "claim": {
            if (!current.can(me, "chunks")) {
               this.tell(player, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
               return;
            }
            this.send(player, claimFeature.claimClanChunk(player, clan.key, clan.name, this.maxChunks()));
            break;
         }
         case "unclaim": {
            if (!current.can(me, "chunks")) {
               this.tell(player, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
               return;
            }
            this.send(player, claimFeature.unclaimClanChunk(player, clan.key));
            break;
         }
         case "tp":
         case "teleport": {
            if (args.length >= 3 && args[2].equalsIgnoreCase("set")) {
               if (!current.can(me, "chunks")) {
                  this.tell(player, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
                  return;
               }
               this.send(player, claimFeature.setClanChunkTeleport(player, clan.key));
               break;
            }
            int number = 1;
            if (args.length >= 3) {
               try {
                  number = Integer.parseInt(args[2]);
               } catch (NumberFormatException ignored) {
                  this.tell(player, "messages.usage-generic", "&7Verwendung: &f/clan %usage%", "usage", "chunk tp [Nr|set]");
                  return;
               }
            }
            this.send(player, claimFeature.teleportToClanChunk(player, clan.key, number));
            break;
         }
         case "list": {
            List<String> chunks = claimFeature.listClanChunks(clan.key);
            if (chunks.isEmpty()) {
               this.send(player, "&7Dein Clan hat noch keine gesicherten Chunks. Nutze &f/clan chunk claim&7.");
            } else {
               int max = this.maxChunks();
               String limitText = max <= 0 ? "∞" : Integer.toString(max);
               this.send(player, "&aClan-Chunks (&f" + chunks.size() + "&a/&f" + limitText + "&a): &7" + String.join("&8, &7", chunks));
            }
            break;
         }
         default:
            this.tell(player, "messages.usage-generic", "&7Verwendung: &f/clan %usage%", "usage", "chunk <claim|unclaim|list|tp [Nr]>");
            break;
      }
   }

   // ------------------------------------------------------------------ Clan-Tresor

   private static final String TRESOR_PAPER_PREFIX = "PAPER_B64:";

   private record TresorKey(String clanKey, int page) {
   }

   private static final class TresorHolder implements InventoryHolder {
      final String clanKey;
      final String clanName;
      final int page;
      final String leaseOwner;
      volatile boolean deleted;
      Inventory inventory;

      TresorHolder(String clanKey, String clanName, int page, String leaseOwner) {
         this.clanKey = clanKey;
         this.clanName = clanName;
         this.page = page;
         this.leaseOwner = leaseOwner;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private String tresorLeaseOwner() {
      String id = this.resolveServerId();
      if (id != null && !id.isBlank()) {
         return id;
      }
      return "local:" + Bukkit.getPort();
   }

   private boolean canAccessTresor(Player player, String clanKey) {
      if (!this.isEnabled() || player == null || !player.isOnline()) {
         return false;
      }
      if (this.hasFeaturePermission(player, ADMIN_PERMISSION)) {
         return true;
      }
      MemberData me = this.snapshot.members.get(player.getUniqueId());
      return me != null && me.clanKey.equals(clanKey);
   }

   private boolean isTresorNavItem(ItemStack item) {
      if (item == null || item.getType().isAir()) {
         return false;
      }
      ItemMeta meta = item.getItemMeta();
      return meta != null && meta.getPersistentDataContainer().has(this.tresorNavKey, PersistentDataType.BYTE);
   }

   private void closeTresorsForPlayer(UUID playerId) {
      Player online = Bukkit.getPlayer(playerId);
      if (online == null) {
         return;
      }
      if (online.getOpenInventory().getTopInventory().getHolder() instanceof TresorHolder) {
         online.closeInventory();
      }
   }

   private void closeClanTresors(String clanKey, boolean deleted) {
      if (clanKey == null) {
         return;
      }
      ClanStorage current = this.currentStorage();
      for (TresorHolder holder : new ArrayList<>(this.activeTresors.values())) {
         if (!clanKey.equals(holder.clanKey)) {
            continue;
         }
         if (deleted) {
            holder.deleted = true;
         }
         if (holder.inventory != null) {
            if (!deleted) {
               this.saveTresorAsync(holder, true);
            }
            for (org.bukkit.entity.HumanEntity viewer : new ArrayList<>(holder.inventory.getViewers())) {
               viewer.closeInventory();
            }
         }
         this.activeTresors.remove(new TresorKey(holder.clanKey, holder.page), holder);
         if (deleted && current != null && !this.shuttingDown) {
            try {
               this.worker.execute(() -> {
                  try {
                     current.releaseTresorLease(holder.clanKey, holder.page, holder.leaseOwner);
                  } catch (Exception ignored) {
                  }
               });
            } catch (RuntimeException ignored) {
            }
         }
      }
   }

   private void handleTresorCommand(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      int page = 1;
      if (args.length >= 2) {
         try {
            page = Integer.parseInt(args[1]);
         } catch (NumberFormatException ignored) {
            this.tell(player, "messages.usage-generic", "&7Verwendung: &f/clan %usage%", "usage", "tresor [1-" + this.tresorPages() + "]");
            return;
         }
      }
      this.openTresor(player, page);
   }

   void openMainMenu(Player player) {
      if (this.menus != null) {
         this.menus.openMain(player);
      }
   }

   boolean isClanKontoAvailable() {
      KontoFeature konto = this.plugin.getKontoFeature();
      return konto != null && konto.isClanKontoEnabled();
   }

   String clanKontoBalanceLabel(String clanKey) {
      KontoFeature konto = this.plugin.getKontoFeature();
      if (konto == null) {
         return "0.00$";
      }
      return konto.formatMoney(konto.getClanBalance(clanKey));
   }

   String formatMoney(double amount) {
      KontoFeature konto = this.plugin.getKontoFeature();
      return konto != null ? konto.formatMoney(amount) : String.format(Locale.GERMANY, "%.2f $", amount);
   }

   void openClanKonto(Player player) {
      this.handleClanKonto(player, new String[0]);
   }

   void handleClanKonto(Player player, String[] subArgs) {
      KontoFeature konto = this.plugin.getKontoFeature();
      if (konto == null || !konto.isClanKontoEnabled()) {
         this.tell(player, "messages.konto-disabled", "&cDas Clan-Konto ist derzeit deaktiviert.");
         return;
      }
      konto.handleClanKontoSubcommand(player, subArgs);
   }

   void openTresor(Player player, int page) {
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      if (clan == null) {
         this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      this.openTresorForClan(player, clan.key, clan.name, page);
   }

   private void openTresorForClan(Player player, String clanKey, String clanName, int page) {
      int maxPages = this.tresorPagesForClan(clanKey);
      if (page < 1 || page > maxPages) {
         player.playSound(player.getLocation(), "minecraft:entity.villager.no", 1.0F, 1.0F);
         this.send(player, "&cDer Clan-Tresor hat nur Seiten von &e1 &cbis &e" + maxPages + "&c.");
         return;
      }

      TresorKey key = new TresorKey(clanKey, page);
      TresorHolder existing = this.activeTresors.get(key);
      if (existing != null && !existing.deleted && existing.inventory != null) {
         this.refreshTresorNavigation(existing.inventory, page, maxPages);
         player.openInventory(existing.inventory);
         return;
      }

      final String leaseOwner = this.tresorLeaseOwner();
      this.async(player, storage -> {
         if (!storage.acquireTresorLease(clanKey, page, leaseOwner, TRESOR_LEASE_MS)) {
            return new Object[] {"LOCKED", null};
         }
         try {
            String raw = storage.loadTresorPage(clanKey, page);
            return new Object[] {"OK", raw};
         } catch (Exception exception) {
            try {
               storage.releaseTresorLease(clanKey, page, leaseOwner);
            } catch (Exception ignored) {
            }
            throw exception;
         }
      }, outcome -> {
         String status = (String) outcome[0];
         if ("LOCKED".equals(status)) {
            if (player.isOnline()) {
               this.send(player, "&cDiese Clan-Tresor-Seite wird gerade auf einem anderen Server verwendet.");
            }
            return;
         }
         if (!player.isOnline() || !this.canAccessTresor(player, clanKey)) {
            this.releaseTresorLeaseAsync(clanKey, page, leaseOwner);
            return;
         }
         TresorHolder active = this.activeTresors.get(key);
         if (active != null && !active.deleted && active.inventory != null) {
            this.refreshTresorNavigation(active.inventory, page, maxPages);
            player.openInventory(active.inventory);
            return;
         }
         String rawContents = (String) outcome[1];
         TresorHolder holder = new TresorHolder(clanKey, clanName, page, leaseOwner);
         Inventory inv = Bukkit.createInventory(holder, 54, color("&8Clan-Tresor &e" + clanName + " &7(" + page + "/" + maxPages + ")"));
         holder.inventory = inv;
         if (!this.deserializeTresorItems(inv, rawContents)) {
            this.releaseTresorLeaseAsync(clanKey, page, leaseOwner);
            this.send(player, "&cDiese Tresor-Seite konnte nicht sicher geladen werden. Bitte melde das einem Admin.");
            return;
         }
         this.refreshTresorNavigation(inv, page, maxPages);
         this.activeTresors.put(key, holder);
         if (player.openInventory(inv) == null) {
            this.activeTresors.remove(key, holder);
            this.releaseTresorLeaseAsync(clanKey, page, leaseOwner);
         }
      });
   }

   private void releaseTresorLeaseAsync(String clanKey, int page, String leaseOwner) {
      ClanStorage current = this.currentStorage();
      if (current == null || this.shuttingDown) {
         return;
      }
      try {
         this.worker.execute(() -> {
            try {
               current.releaseTresorLease(clanKey, page, leaseOwner);
            } catch (Exception ignored) {
            }
         });
      } catch (RuntimeException ignored) {
      }
   }

   private void refreshTresorNavigation(Inventory inv, int page, int maxPages) {
      ItemStack filler = this.tresorNavItem(Material.GRAY_STAINED_GLASS_PANE, " ", List.of());
      for (int slot = 45; slot < 54; slot++) {
         inv.setItem(slot, filler);
      }
      inv.setItem(45, this.tresorNavItem(Material.ARROW,
         page > 1 ? "&eVorherige Seite" : "&7Erste Seite",
         page > 1 ? List.of("&7Wechselt zu Seite &f" + (page - 1)) : List.of("&8Du bist bereits auf Seite 1.")));
      inv.setItem(48, this.tresorNavItem(Material.OAK_DOOR, "&aZurück zum Clan-Menü", List.of("&7Öffnet &f/clan&7.")));
      inv.setItem(49, this.tresorNavItem(Material.CHEST, "&6Clan-Tresor &7(Seite " + page + "/" + maxPages + ")",
         List.of("&7Gemeinsames Item-Lager deines Clans.", "&7Alle Änderungen werden automatisch gespeichert.")));
      inv.setItem(50, this.tresorNavItem(Material.BARRIER, "&cSchließen", List.of("&7Speichert und schließt den Tresor.")));
      inv.setItem(53, this.tresorNavItem(Material.ARROW,
         page < maxPages ? "&eNächste Seite" : "&7Letzte Seite",
         page < maxPages ? List.of("&7Wechselt zu Seite &f" + (page + 1)) : List.of("&8Du bist bereits auf der letzten Seite.")));
   }

   private ItemStack tresorNavItem(Material material, String name, List<String> loreLines) {
      ItemStack item = new ItemStack(material);
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(color(name));
         if (!loreLines.isEmpty()) {
            List<String> colored = new ArrayList<>();
            for (String line : loreLines) {
               colored.add(color(line));
            }
            meta.setLore(colored);
         }
         meta.getPersistentDataContainer().set(this.tresorNavKey, PersistentDataType.BYTE, (byte) 1);
         item.setItemMeta(meta);
      }
      return item;
   }

   @EventHandler(ignoreCancelled = true)
   public void onTresorClick(InventoryClickEvent event) {
      if (!(event.getView().getTopInventory().getHolder() instanceof TresorHolder holder)) {
         return;
      }
      if (!(event.getWhoClicked() instanceof Player player)) {
         event.setCancelled(true);
         return;
      }
      if (holder.deleted || !this.canAccessTresor(player, holder.clanKey)) {
         event.setCancelled(true);
         this.sync(player::closeInventory);
         return;
      }
      if (this.isTresorNavItem(event.getCurrentItem()) || this.isTresorNavItem(event.getCursor())) {
         event.setCancelled(true);
      }
      int rawSlot = event.getRawSlot();
      if (rawSlot >= 45 && rawSlot < 54) {
         event.setCancelled(true);
         int maxPages = this.tresorPagesForClan(holder.clanKey);
         if (rawSlot == 45) {
            if (holder.page > 1) {
               player.playSound(player.getLocation(), "minecraft:item.book.page_turn", 1.0F, 1.0F);
               int targetPage = holder.page - 1;
               this.sync(() -> this.openTresorForClan(player, holder.clanKey, holder.clanName, targetPage));
            } else {
               player.playSound(player.getLocation(), "minecraft:entity.villager.no", 1.0F, 1.0F);
            }
         } else if (rawSlot == 53) {
            if (holder.page < maxPages) {
               player.playSound(player.getLocation(), "minecraft:item.book.page_turn", 1.0F, 1.0F);
               int targetPage = holder.page + 1;
               this.sync(() -> this.openTresorForClan(player, holder.clanKey, holder.clanName, targetPage));
            } else {
               player.playSound(player.getLocation(), "minecraft:entity.villager.no", 1.0F, 1.0F);
            }
         } else if (rawSlot == 48) {
            this.sync(() -> {
               player.closeInventory();
               if (this.menus != null && player.isOnline()) {
                  this.menus.openMain(player);
               }
            });
         } else if (rawSlot == 50) {
            this.sync(player::closeInventory);
         }
         return;
      }
      if (event.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
         ItemStack cursor = event.getCursor();
         if (cursor != null && !cursor.getType().isAir()) {
            for (int slot = 45; slot < 54; slot++) {
               ItemStack nav = event.getView().getTopInventory().getItem(slot);
               if (nav != null && nav.isSimilar(cursor)) {
                  event.setCancelled(true);
                  return;
               }
            }
         }
      }
      if (!event.isCancelled()) {
         this.sync(() -> this.saveTresorAsync(holder, false));
      }
   }

   @EventHandler(ignoreCancelled = true)
   public void onTresorDrag(InventoryDragEvent event) {
      if (!(event.getView().getTopInventory().getHolder() instanceof TresorHolder holder)) {
         return;
      }
      if (!(event.getWhoClicked() instanceof Player player) || holder.deleted || !this.canAccessTresor(player, holder.clanKey)) {
         event.setCancelled(true);
         if (event.getWhoClicked() instanceof Player p) {
            this.sync(p::closeInventory);
         }
         return;
      }
      if (this.isTresorNavItem(event.getOldCursor()) || this.isTresorNavItem(event.getCursor())) {
         event.setCancelled(true);
         return;
      }
      for (int rawSlot : event.getRawSlots()) {
         if (rawSlot >= 45 && rawSlot < 54) {
            event.setCancelled(true);
            return;
         }
      }
      this.sync(() -> this.saveTresorAsync(holder, false));
   }

   @EventHandler
   public void onTresorClose(InventoryCloseEvent event) {
      if (!(event.getView().getTopInventory().getHolder() instanceof TresorHolder holder)) {
         return;
      }
      boolean lastViewer = holder.inventory == null || holder.inventory.getViewers().size() <= 1;
      if (lastViewer) {
         this.activeTresors.remove(new TresorKey(holder.clanKey, holder.page), holder);
      }
      if (!holder.deleted) {
         this.saveTresorAsync(holder, lastViewer);
      } else if (lastViewer) {
         this.releaseTresorLeaseAsync(holder.clanKey, holder.page, holder.leaseOwner);
      }
   }

   private void saveTresorAsync(TresorHolder holder, boolean releaseLease) {
      if (holder.deleted || holder.inventory == null || this.shuttingDown) {
         return;
      }
      final String serialized = this.serializeTresorItems(holder.inventory);
      final ClanStorage current = this.currentStorage();
      if (current == null) {
         return;
      }
      try {
         this.worker.execute(() -> {
            try {
               current.saveTresorPage(holder.clanKey, holder.page, serialized);
               if (releaseLease) {
                  current.releaseTresorLease(holder.clanKey, holder.page, holder.leaseOwner);
               } else {
                  current.acquireTresorLease(holder.clanKey, holder.page, holder.leaseOwner, TRESOR_LEASE_MS);
               }
            } catch (Exception exception) {
               this.plugin.getLogger().log(Level.WARNING, "Clan-Tresor (" + holder.clanKey + " Seite " + holder.page + ") konnte nicht gespeichert werden", exception);
            }
         });
      } catch (RuntimeException ignored) {
      }
   }

   public void shutdownFeature() {
      this.shuttingDown = true;
      ScheduledFuture<?> scheduled = this.refreshFuture;
      if (scheduled != null) {
         scheduled.cancel(false);
         this.refreshFuture = null;
      }
      if (this.subgroupManager != null) {
         this.subgroupManager.shutdown();
      }
      this.unregisterPlaceholderExpansion();
      ClanStorage current = this.currentStorage();
      for (TresorHolder holder : new ArrayList<>(this.activeTresors.values())) {
         if (holder.inventory != null) {
            String serialized = holder.deleted ? null : this.serializeTresorItems(holder.inventory);
            holder.deleted = true;
            for (org.bukkit.entity.HumanEntity viewer : new ArrayList<>(holder.inventory.getViewers())) {
               viewer.closeInventory();
            }
            if (current != null) {
               try {
                  if (serialized != null) {
                     current.saveTresorPage(holder.clanKey, holder.page, serialized);
                  }
                  current.releaseTresorLease(holder.clanKey, holder.page, holder.leaseOwner);
               } catch (Exception exception) {
                  this.plugin.getLogger().log(Level.WARNING, "Clan-Tresor konnte beim Beenden nicht gespeichert werden", exception);
               }
            }
         }
      }
      this.activeTresors.clear();
      this.worker.shutdown();
      try {
         if (!this.worker.awaitTermination(3L, TimeUnit.SECONDS)) {
            this.worker.shutdownNow();
         }
      } catch (InterruptedException interrupted) {
         Thread.currentThread().interrupt();
         this.worker.shutdownNow();
      }
   }

   private String serializeTresorItems(Inventory inventory) {
      ItemStack[] items = new ItemStack[45];
      boolean any = false;
      for (int slot = 0; slot < 45; slot++) {
         ItemStack item = inventory.getItem(slot);
         if (item != null && !item.getType().isAir() && !this.isTresorNavItem(item)) {
            items[slot] = item;
            any = true;
         }
      }
      if (!any) {
         return "";
      }
      try {
         byte[] bytes = ItemStack.serializeItemsAsBytes(items);
         return TRESOR_PAPER_PREFIX + Base64.getEncoder().encodeToString(bytes);
      } catch (RuntimeException exception) {
         this.plugin.getLogger().log(Level.WARNING, "Paper-Tresor-Serialisierung fehlgeschlagen, nutze YAML-Fallback", exception);
         YamlConfiguration yaml = new YamlConfiguration();
         for (int slot = 0; slot < 45; slot++) {
            if (items[slot] != null) {
               yaml.set("items." + slot, items[slot]);
            }
         }
         return yaml.saveToString();
      }
   }

   private boolean deserializeTresorItems(Inventory inventory, String rawContents) {
      if (rawContents == null || rawContents.isBlank()) {
         return true;
      }
      if (rawContents.startsWith(TRESOR_PAPER_PREFIX)) {
         try {
            byte[] bytes = Base64.getDecoder().decode(rawContents.substring(TRESOR_PAPER_PREFIX.length()));
            ItemStack[] items = ItemStack.deserializeItemsFromBytes(bytes);
            for (int slot = 0; slot < Math.min(45, items.length); slot++) {
               ItemStack item = items[slot];
               if (item != null && !item.getType().isAir() && !this.isTresorNavItem(item)) {
                  inventory.setItem(slot, item);
               }
            }
            return true;
         } catch (RuntimeException exception) {
            this.plugin.getLogger().log(Level.SEVERE, "Clan-Tresor konnte nicht aus Paper-Bytes geladen werden", exception);
            return false;
         }
      }
      YamlConfiguration yaml = new YamlConfiguration();
      try {
         yaml.loadFromString(rawContents);
      } catch (InvalidConfigurationException exception) {
         this.plugin.getLogger().log(Level.SEVERE, "Clan-Tresor YAML ist beschädigt", exception);
         return false;
      }
      org.bukkit.configuration.ConfigurationSection section = yaml.getConfigurationSection("items");
      if (section == null) {
         return true;
      }
      for (String key : section.getKeys(false)) {
         try {
            int slot = Integer.parseInt(key);
            if (slot >= 0 && slot < 45) {
               ItemStack item = section.getItemStack(key);
               if (item != null && !item.getType().isAir() && !this.isTresorNavItem(item)) {
                  inventory.setItem(slot, item);
               }
            }
         } catch (NumberFormatException ignored) {
         }
      }
      return true;
   }

   // ------------------------------------------------------------------ Admin

   private void handleAdmin(CommandSender sender, String[] args) {
      if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         this.tell(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
         return;
      }
      final String usage = "&7Verwendung: &f/clanadmin <disband <Clan> [confirm] | kick <Spieler> | settag <Clan> <Tag> | setcolor <Clan> <Farbe> | tresor <Clan> [Seite] | settings <Clan> | chunk <Clan> <claim|unclaim|tp|list|title> | home <Clan> [Home] | homes <Clan> | delhome <Clan> <Home> | konto <Clan> <info|set|give|take|history> | subgroup <Clan> <list|create|delete|rename|setowner|addmember|removemember|role|settings|chunk>>";
      if (args.length == 0) {
         this.tell(sender, "messages.usage-admin", usage);
         return;
      }

      final String sub = args[0].toLowerCase(Locale.ROOT);
      if (sub.equals("disband")) {
         this.handleAdminDisband(sender, args);
         return;
      }
      if (sub.equals("tresor")) {
         this.handleAdminTresor(sender, args);
         return;
      }
      if (sub.equals("settings")) {
         this.handleAdminSettings(sender, args);
         return;
      }
      if (sub.equals("chunk") || sub.equals("chunks")) {
         this.handleAdminChunk(sender, args);
         return;
      }
      if (sub.equals("home") || sub.equals("homes") || sub.equals("delhome")) {
         this.handleAdminHomes(sender, sub, args);
         return;
      }
      if (sub.equals("konto") || sub.equals("bank")) {
         this.handleAdminKonto(sender, args);
         return;
      }
      if (sub.equals("upgrade") || sub.equals("upgrades")) {
         this.handleAdminUpgrade(sender, args);
         return;
      }
      if (sub.equals("subgroup") || sub.equals("subgroups") || sub.equals("sub") || sub.equals("untergruppe") || sub.equals("untergruppen")) {
         this.handleAdminSubgroup(sender, args);
         return;
      }
      switch (sub) {
         case "kick":
         case "settag":
         case "setcolor":
            break;
         default:
            this.tell(sender, "messages.usage-admin", usage);
            return;
      }

      final boolean needsTwo = sub.equals("settag") || sub.equals("setcolor");
      if (args.length != (needsTwo ? 3 : 2)) {
         this.tell(sender, "messages.usage-admin", usage);
         return;
      }

      final String target = args[1];
      final String value = needsTwo ? args[2] : "";
      final String tagValue = value.toUpperCase(Locale.ROOT);
      String colorValue = null;
      if (sub.equals("settag")) {
         int tagMin = Math.max(1, Math.min(8, this.config.getInt("tag.min", 2)));
         int tagMax = Math.max(tagMin, Math.min(8, this.config.getInt("tag.max", 5)));
         if (!tagValue.matches("[A-Z0-9]{" + tagMin + "," + tagMax + "}")) {
            this.tell(sender, "messages.invalid-tag", "&cDer Tag darf nur Buchstaben und Zahlen enthalten (%min% bis %max% Zeichen).",
               "min", Integer.toString(tagMin), "max", Integer.toString(tagMax));
            return;
         }
      } else if (sub.equals("setcolor")) {
         colorValue = parseColor(value);
         if (colorValue == null) {
            this.tell(sender, "messages.invalid-color", "&cErlaubt sind Farbnamen, #RRGGBB oder Verläufe wie #ff0000:#0000ff.");
            return;
         }
      }
      final String parsedColor = colorValue;

      this.async(sender, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         if (sub.equals("kick")) {
            MemberData member = null;
            for (MemberData candidate : fresh.members.values()) {
               if (candidate.name.equalsIgnoreCase(target)) {
                  member = candidate;
               }
            }
            if (member == null) {
               return new Res("NO_MEMBER", target, "");
            }
            ClanData memberClan = fresh.clans.get(member.clanKey);
            boolean owner = ClanModel.OWNER.equals(member.roleKey);
            if (owner) {
               return new Res("IS_OWNER", member.name, "");
            }
            storage.removeMember(member.uuid);
            this.publishSnapshot(storage.loadSnapshot());
            return new Res("OK", member.name, (memberClan == null ? member.clanKey : memberClan.name) + "|" + member.uuid);
         }

         ClanData clan = fresh.clans.get(target.toLowerCase(Locale.ROOT));
         if (clan == null) {
            return new Res("UNKNOWN_CLAN", target, "");
         }
         switch (sub) {
            case "settag":
               if (!storage.setTag(clan.key, tagValue, tagValue.toLowerCase(Locale.ROOT))) {
                  return new Res("TAG_TAKEN", tagValue, "");
               }
               break;
            default:
               storage.setColor(clan.key, parsedColor);
               break;
         }
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", clan.name, sub.equals("settag") ? tagValue : value);
      }, result -> {
         switch (result.status) {
            case "NO_MEMBER":
               this.tell(sender, "messages.admin-no-member", "&cDer Spieler &e%player% &cist in keinem Clan.", "player", result.a);
               break;
            case "IS_OWNER":
               this.tell(sender, "messages.admin-is-owner", "&e%player% &cist Clan-Owner und kann nicht gekickt werden. Nutze zum Auflösen &f/clanadmin disband <Clan>&c und bestätige danach.", "player", result.a);
               break;
            case "TAG_TAKEN":
               this.tell(sender, "messages.tag-taken-free", "&cDen Tag &e%tag% &cgibt es bereits.", "tag", result.a);
               break;
            case "UNKNOWN_CLAN":
               this.tell(sender, "messages.unknown-clan", "&cDen Clan &e%clan% &cgibt es nicht.", "clan", result.a);
               break;
            default: {
               String shownValue = result.b;
               if (sub.equals("kick")) {
                  String[] parts = result.b.split("\\|", 2);
                  shownValue = parts[0];
                  if (parts.length > 1) {
                     try {
                        UUID kickedId = UUID.fromString(parts[1]);
                        this.closeTresorsForPlayer(kickedId);
                        Player online = Bukkit.getPlayer(kickedId);
                        if (online != null) {
                           this.tell(online, "messages.kick-target", "&cDu wurdest aus dem Clan geworfen.");
                        }
                     } catch (IllegalArgumentException ignored) {
                     }
                  }
               }
               String fallback = sub.equals("kick") ? "&e%player% &awurde aus dem Clan &e%value% &aentfernt."
                  : sub.equals("settag") ? "&aDer Tag von &e%clan% &awurde geändert: &f%value%" : "&aDie Tag-Farbe von &e%clan% &awurde geändert.";
               this.tell(sender, "messages.admin-" + sub, fallback, "clan", result.a, "player", result.a, "value", shownValue);
               break;
            }
         }
      });
   }

   private void handleAdminUpgrade(CommandSender sender, String[] args) {
      if (args.length < 3) {
         this.send(sender, "&7Verwendung: &f/clanadmin upgrade <Clan> <info|set <Stufe>|add <Stufen>|reset>");
         return;
      }
      ClanData clan = this.findClanByName(this.snapshot, args[1]);
      if (clan == null) {
         this.send(sender, "&cClan &e" + args[1] + " &cwurde nicht gefunden.");
         return;
      }
      String action = args[2].toLowerCase(Locale.ROOT);
      if (action.equals("info")) {
         double nextCost = this.nextUpgradeCost(clan.upgradeLevel);
         this.send(sender, "&dClan-Upgrades von " + this.formatTag(clan) + " &f" + clan.name
            + "&7: &dLevel " + clan.upgradeLevel + " &8(nächstes Upgrade: &e"
            + (nextCost < 0.0 ? "MAX" : this.formatMoney(nextCost)) + "&8)");
         return;
      }
      final int newLevel;
      if (action.equals("reset")) {
         newLevel = 0;
      } else if (action.equals("set") || action.equals("add")) {
         if (args.length < 4) {
            this.send(sender, "&7Verwendung: &f/clanadmin upgrade " + clan.name + " " + action + " <Zahl>");
            return;
         }
         int val;
         try {
            val = Integer.parseInt(args[3]);
         } catch (NumberFormatException ignored) {
            this.send(sender, "&cUngültige Zahl: &f" + args[3]);
            return;
         }
         if (val < 0) {
            this.send(sender, "&cDie Zahl darf nicht negativ sein.");
            return;
         }
         newLevel = action.equals("set") ? val : Math.max(0, clan.upgradeLevel + val);
      } else {
         this.send(sender, "&7Verwendung: &f/clanadmin upgrade <Clan> <info|set <Stufe>|add <Stufen>|reset>");
         return;
      }
      final String clanKey = clan.key;
      final String clanName = clan.name;
      this.async(sender, storage -> {
         storage.setUpgradeLevel(clanKey, newLevel);
         return storage.loadSnapshot();
      }, fresh -> {
         if (fresh != null) {
            this.snapshot = fresh;
         }
         this.send(sender, "&aUpgrade-Stufe von &e" + clanName + " &aauf &dLevel " + newLevel + " &agesetzt.");
      });
   }

   private void handleAdminKonto(CommandSender sender, String[] args) {
      KontoFeature konto = this.plugin.getKontoFeature();
      if (konto == null || !konto.isClanKontoEnabled()) {
         this.tell(sender, "messages.konto-disabled", "&cDas Clan-Konto ist derzeit deaktiviert.");
         return;
      }
      if (args.length < 2) {
         this.send(sender, "&7Verwendung: &f/clanadmin konto <Clan> <info|set <Betrag>|give <Betrag>|take <Betrag>|history>");
         return;
      }
      ClanData clan = this.findClanByName(this.snapshot, args[1]);
      if (clan == null) {
         this.tell(sender, "messages.unknown-clan", "&cDen Clan &e%clan% &cgibt es nicht.", "clan", args[1]);
         return;
      }
      String tag = this.formatTag(clan);
      String action = args.length >= 3 ? args[2].toLowerCase(Locale.ROOT) : "info";
      switch (action) {
         case "info" -> {
            double bal = konto.getClanBalance(clan.key);
            this.send(sender, "&6&lClan-Konto &r" + tag + " &8(&e" + clan.name + "&8)&6: &e&l" + konto.formatMoney(bal));
         }
         case "history", "verlauf" -> {
            Player player = this.requirePlayer(sender);
            if (player != null) {
               konto.openAdminClanHistoryGui(player, clan.key, tag + " &8(&e" + clan.name + "&8)");
            }
         }
         case "set", "give", "add", "take", "remove" -> {
            if (args.length < 4) {
               this.send(sender, "&7Verwendung: &f/clanadmin konto " + clan.name + " " + action + " <Betrag>");
               return;
            }
            double amt;
            try {
               amt = CompactAmountParser.parse(args[3]).doubleValue();
            } catch (Exception ex) {
               this.send(sender, "&cBitte gib einen gültigen Betrag an (z. B. 500, 10k, 1.5m).");
               return;
            }
            if (!Double.isFinite(amt) || amt < 0.0 || (!action.equals("set") && amt <= 0.0)) {
               this.send(sender, "&cBitte gib einen gültigen Betrag an.");
               return;
            }
            double updated;
            if (action.equals("set")) {
               updated = konto.adminSetClanBalance(clan.key, amt, sender.getName());
            } else if (action.equals("give") || action.equals("add")) {
               updated = konto.adminModifyClanBalance(clan.key, amt, sender.getName());
            } else {
               updated = konto.adminModifyClanBalance(clan.key, -amt, sender.getName());
            }
            if (updated < 0.0) {
               this.send(sender, "&cClan-Konto konnte nicht aktualisiert werden.");
               return;
            }
            this.send(sender, "&aClan-Konto von &r" + tag + " &8(&e" + clan.name + "&8) &aaktualisiert. Neuer Stand: &e&l" + konto.formatMoney(updated));
         }
         default -> this.send(sender, "&7Verwendung: &f/clanadmin konto <Clan> <info|set <Betrag>|give <Betrag>|take <Betrag>|history>");
      }
   }

   private void handleAdminSubgroup(CommandSender sender, String[] args) {
      if (this.subgroupManager == null) {
         this.send(sender, "&cDas Clan-Untergruppen-System ist nicht geladen.");
         return;
      }
      final String usage = "&7Verwendung: &f/clanadmin subgroup <Clan> <list|create <Name> <Besitzer>|delete <Sub>|rename <Sub> <Neu>|setowner <Sub> <Spieler>|addmember <Sub> <Spieler>|removemember <Sub> <Spieler>|role <Sub> <list|create|delete|assign>|settings <Sub> [pvp|explosion] [true|false]|chunk <Sub> <claim|unclaim|clear>>";
      if (args.length < 2) {
         this.send(sender, usage);
         return;
      }
      Snapshot current = this.snapshot;
      ClanData clan = this.findClanByName(current, args[1]);
      if (clan == null) {
         this.tell(sender, "messages.unknown-clan", "&cDen Clan &e%clan% &cgibt es nicht.", "clan", args[1]);
         return;
      }
      String tag = this.formatTag(clan);
      String action = args.length >= 3 ? args[2].toLowerCase(Locale.ROOT) : "list";
      switch (action) {
         case "list" -> {
            List<ClanSubgroupManager.SubgroupData> subs = this.subgroupManager.listSubgroups(clan.key);
            if (subs.isEmpty()) {
               this.send(sender, "&7Clan &r" + tag + " &8(&e" + clan.name + "&8) &7hat noch keine Untergruppen.");
               return;
            }
            this.send(sender, "&b&lUntergruppen von &r" + tag + " &8(&e" + clan.name + "&8, &f" + subs.size() + "&8):");
            for (ClanSubgroupManager.SubgroupData s : subs) {
               String ownerName = this.getClanSubgroupOwnerName(clan.key, s.key);
               int chunks = this.countSubgroupChunks(clan.key, s.key);
               boolean pvp = this.isEffectiveSubgroupSettingEnabled(clan.key, s.key, "pvp_member");
               boolean expl = this.isEffectiveSubgroupSettingEnabled(clan.key, s.key, "explosion");
               sender.sendMessage(color(" &8▪ &b" + s.name + " &8│ &7Besitzer: &6★ " + ownerName
                  + " &8│ &7Mitglieder: &f" + s.members.size() + " &8│ &7Rollen: &f" + s.roles.size()
                  + " &8│ &7Chunks: &f" + chunks + " &8│ &7PvP: " + (pvp ? "&aAN" : "&cAUS") + " &7Expl: " + (expl ? "&aAN" : "&cAUS")));
            }
         }
         case "create" -> {
            if (args.length < 5) {
               this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " create <Name> <Besitzer>");
               return;
            }
            String validName = this.subgroupManager.validateName(args[3]);
            if (validName == null) {
               this.tellSub(sender, "invalid-name", "&cDer Untergruppen-Name muss %min% bis %max% Zeichen lang sein.",
                  "min", Integer.toString(this.subgroupManager.minNameLength()),
                  "max", Integer.toString(this.subgroupManager.maxNameLength()));
               return;
            }
            MemberData targetOwner = this.findMemberInClan(current, clan.key, args[4]);
            if (targetOwner == null) {
               this.send(sender, "&cSpieler &e" + args[4] + " &cist kein Mitglied von &r" + tag + "&c.");
               return;
            }
            ClanSubgroupManager.SubgroupData existingMembership = this.subgroupManager.findSubgroupOfPlayer(clan.key, targetOwner.uuid);
            if (existingMembership != null) {
               this.tellSub(sender, "already-in-other-subgroup",
                  "&c%player% ist bereits in der Untergruppe &e%subgroup%&c. Ein Spieler kann nur in einer Untergruppe sein.",
                  "player", targetOwner.name, "subgroup", existingMembership.name);
               return;
            }
            ClanSubgroupManager.SubgroupData created = this.subgroupManager.createSubgroup(clan.key, validName, targetOwner.uuid);
            if (created == null) {
               this.tellSub(sender, "already-exists", "&cEine Untergruppe mit dem Namen &e%name% &cexistiert in diesem Clan bereits.", "name", validName);
               return;
            }
            this.send(sender, "&aUntergruppe &b" + created.name + " &afür &r" + tag + " &aerstellt (Besitzer: &f" + targetOwner.name + "&a).");
         }
         case "delete", "remove" -> {
            if (args.length < 4) {
               this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " delete <Untergruppe>");
               return;
            }
            ClanSubgroupManager.SubgroupData deleted = this.subgroupManager.deleteSubgroup(clan.key, args[3]);
            if (deleted == null) {
               this.send(sender, "&cUntergruppe &e" + args[3] + " &cwurde in &r" + tag + " &cnicht gefunden.");
               return;
            }
            ClaimFeature claimFeature = this.plugin.getClaimFeature();
            if (claimFeature != null) {
               claimFeature.removeSubgroupChunks(clan.key, deleted.key);
            }
            this.send(sender, "&cUntergruppe &b" + deleted.name + " &cin &r" + tag + " &cwurde administrativ gelöscht (alle Chunks freigegeben).");
         }
         case "rename" -> {
            if (args.length < 5) {
               this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " rename <Untergruppe> <NeuerName>");
               return;
            }
            ClanSubgroupManager.SubgroupData existing = this.subgroupManager.getSubgroup(clan.key, args[3]);
            if (existing == null) {
               this.send(sender, "&cUntergruppe &e" + args[3] + " &cwurde in &r" + tag + " &cnicht gefunden.");
               return;
            }
            String validName = this.subgroupManager.validateName(args[4]);
            if (validName == null) {
               this.tellSub(sender, "invalid-name", "&cDer Untergruppen-Name muss %min% bis %max% Zeichen lang sein.",
                  "min", Integer.toString(this.subgroupManager.minNameLength()),
                  "max", Integer.toString(this.subgroupManager.maxNameLength()));
               return;
            }
            ClanSubgroupManager.RenameOutcome outcome = this.subgroupManager.renameSubgroup(clan.key, existing.key, validName);
            if (!outcome.success()) {
               this.send(sender, "&cUntergruppe konnte nicht umbenannt werden (" + outcome.reason() + ").");
               return;
            }
            ClaimFeature claimFeature = this.plugin.getClaimFeature();
            if (claimFeature != null) {
               claimFeature.renameSubgroupChunks(clan.key, existing.key, outcome.updated().key, outcome.updated().name);
            }
            this.send(sender, "&aUntergruppe in &r" + tag + " &awurde in &b" + outcome.updated().name + " &aumbenannt.");
         }
         case "setowner" -> {
            if (args.length < 5) {
               this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " setowner <Untergruppe> <Spieler>");
               return;
            }
            ClanSubgroupManager.SubgroupData subData = this.subgroupManager.getSubgroup(clan.key, args[3]);
            if (subData == null) {
               this.send(sender, "&cUntergruppe &e" + args[3] + " &cnicht gefunden.");
               return;
            }
            MemberData target = this.findMemberInClan(current, clan.key, args[4]);
            if (target == null) {
               this.send(sender, "&cSpieler &e" + args[4] + " &cist kein Mitglied von &r" + tag + "&c.");
               return;
            }
            this.subgroupManager.setOwner(clan.key, subData.key, target.uuid);
            this.send(sender, "&aBesitzer von &b" + subData.name + " &7(&r" + tag + "&7) &aist jetzt &f" + target.name + "&a.");
         }
         case "addmember" -> {
            if (args.length < 5) {
               this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " addmember <Untergruppe> <Spieler>");
               return;
            }
            ClanSubgroupManager.SubgroupData subData = this.subgroupManager.getSubgroup(clan.key, args[3]);
            if (subData == null) {
               this.send(sender, "&cUntergruppe &e" + args[3] + " &cnicht gefunden.");
               return;
            }
            MemberData target = this.findMemberInClan(current, clan.key, args[4]);
            if (target == null) {
               this.send(sender, "&cSpieler &e" + args[4] + " &cist kein Mitglied von &r" + tag + "&c.");
               return;
            }
            if (!this.subgroupManager.addMember(clan.key, subData.key, target.uuid)) {
               this.send(sender, "&e" + target.name + " &cist bereits Mitglied oder Besitzer von &b" + subData.name + "&c.");
               return;
            }
            this.send(sender, "&a&f" + target.name + " &awurde zu &b" + subData.name + " &7(&r" + tag + "&7) &ahinzugefügt.");
         }
         case "removemember" -> {
            if (args.length < 5) {
               this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " removemember <Untergruppe> <Spieler>");
               return;
            }
            ClanSubgroupManager.SubgroupData subData = this.subgroupManager.getSubgroup(clan.key, args[3]);
            if (subData == null) {
               this.send(sender, "&cUntergruppe &e" + args[3] + " &cnicht gefunden.");
               return;
            }
            MemberData target = this.findMemberInClan(current, clan.key, args[4]);
            if (target == null || !this.subgroupManager.removeMember(clan.key, subData.key, target.uuid)) {
               this.send(sender, "&cSpieler &e" + args[4] + " &cist kein Mitglied von &b" + subData.name + "&c.");
               return;
            }
            this.send(sender, "&c&f" + target.name + " &cwurde aus &b" + subData.name + " &7(&r" + tag + "&7) &centfernt.");
         }
         case "role", "roles" -> {
            if (args.length < 4) {
               this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " role <Untergruppe> <list|create <Name> <Gewicht>|delete <Rolle>|assign <Spieler> <Rolle>>");
               return;
            }
            ClanSubgroupManager.SubgroupData subData = this.subgroupManager.getSubgroup(clan.key, args[3]);
            if (subData == null) {
               this.send(sender, "&cUntergruppe &e" + args[3] + " &cnicht gefunden.");
               return;
            }
            subData.ensureSystemRoles(this.subgroupManager.defaultMemberPermissions());
            String rAct = args.length >= 5 ? args[4].toLowerCase(Locale.ROOT) : "list";
            switch (rAct) {
               case "list" -> {
                  this.send(sender, "&d&lRollen in &b" + subData.name + " &7(&r" + tag + "&7):");
                  for (ClanSubgroupManager.SubgroupRole r : subData.sortedRoles()) {
                     String perms = r.key.equals(ClanSubgroupManager.ROLE_OWNER) ? "alle" : (r.permissions.isEmpty() ? "keine" : String.join(", ", r.permissions));
                     sender.sendMessage(color(" &8▪ &e" + r.name + " &8(Gewicht: &f" + r.weight + "&8) &7Rechte: &f" + perms));
                  }
               }
               case "create" -> {
                  if (args.length < 7 || !args[6].matches("[0-9]{1,4}")) {
                     this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " role " + subData.name + " create <Name> <Gewicht 2-999>");
                     return;
                  }
                  String rName = ClanSubgroupManager.validateRoleName(args[5]);
                  int weight = Integer.parseInt(args[6]);
                  if (rName == null || weight <= ClanSubgroupManager.MEMBER_WEIGHT || weight >= ClanSubgroupManager.OWNER_WEIGHT) {
                     this.send(sender, "&cUngültiger Rollenname oder Gewicht (2-999).");
                     return;
                  }
                  ClanSubgroupManager.SubgroupRole created = this.subgroupManager.createRole(clan.key, subData.key, rName, weight);
                  if (created == null) {
                     this.send(sender, "&cRolle &e" + rName + " &cexistiert bereits.");
                  } else {
                     this.send(sender, "&aUntergruppen-Rolle &e" + created.name + " &a(Gewicht &f" + created.weight + "&a) in &b" + subData.name + " &aerstellt.");
                  }
               }
               case "delete" -> {
                  if (args.length < 6) {
                     this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " role " + subData.name + " delete <Rolle>");
                     return;
                  }
                  if (!this.subgroupManager.deleteRole(clan.key, subData.key, args[5])) {
                     this.send(sender, "&cRolle &e" + args[5] + " &ckonnte nicht gelöscht werden (unbekannt oder Systemrolle).");
                  } else {
                     this.send(sender, "&cUntergruppen-Rolle &e" + args[5] + " &cin &b" + subData.name + " &cgelöscht.");
                  }
               }
               case "assign", "set" -> {
                  if (args.length < 7) {
                     this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " role " + subData.name + " assign <Spieler> <Rolle>");
                     return;
                  }
                  MemberData target = this.findMemberInClan(current, clan.key, args[5]);
                  if (target == null || !this.subgroupManager.assignRole(clan.key, subData.key, target.uuid, args[6])) {
                     this.send(sender, "&cRolle konnte nicht zugewiesen werden (Spieler muss Mitglied der Untergruppe und Rolle gültig sein).");
                  } else {
                     this.send(sender, "&a&f" + target.name + " &ahat jetzt die Rolle &e" + args[6] + " &ain &b" + subData.name + "&a.");
                  }
               }
               default -> this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " role " + subData.name + " <list|create|delete|assign>");
            }
         }
         case "settings", "setting" -> {
            if (args.length < 4) {
               this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " settings <Untergruppe> [pvp|explosion] [true|false]");
               return;
            }
            ClanSubgroupManager.SubgroupData subData = this.subgroupManager.getSubgroup(clan.key, args[3]);
            if (subData == null) {
               this.send(sender, "&cUntergruppe &e" + args[3] + " &cnicht gefunden.");
               return;
            }
            if (args.length == 4) {
               boolean mainPvp = this.isClanChunkSettingEnabled(clan.key, "pvp_member");
               this.send(sender, "&6&lSettings für &b" + subData.name + " &7(&r" + tag + "&7): "
                  + "&7PvP: " + (ClanSubgroupManager.effectiveSetting("pvp_member", mainPvp, subData.pvpMember) ? "&aAN" : "&cAUS")
                  + " &8(Haupt: " + (mainPvp ? "AN" : "AUS") + ", Sub: " + (subData.pvpMember ? "AN" : "AUS") + ") &8│ "
                  + "&7Explosion: " + (subData.explosion ? "&aAN" : "&cAUS")
                  + " &8(eigenständig)");
               return;
            }
            String sKey = switch (args[4].toLowerCase(Locale.ROOT)) {
               case "pvp", "pvp_member", "pvpmember" -> "pvp_member";
               case "explosion", "explosions", "tnt" -> "explosion";
               default -> "";
            };
            if (sKey.isEmpty()) {
               this.send(sender, "&cUnbekanntes Setting. Nutze &fpvp &coder &fexplosion&c.");
               return;
            }
            boolean next;
            if (args.length >= 6) {
               String val = args[5].toLowerCase(Locale.ROOT);
               boolean desired = val.equals("true") || val.equals("an") || val.equals("on") || val.equals("1");
               boolean cur = this.subgroupManager.isSubgroupSettingEnabled(clan.key, subData.key, sKey);
               next = (cur == desired) ? cur : this.subgroupManager.toggleSubgroupSetting(clan.key, subData.key, sKey);
            } else {
               next = this.subgroupManager.toggleSubgroupSetting(clan.key, subData.key, sKey);
            }
            boolean mainOn = this.isClanChunkSettingEnabled(clan.key, sKey);
            boolean eff = ClanSubgroupManager.effectiveSetting(sKey, mainOn, next);
            String extra = ClanSubgroupManager.settingDependsOnMainClan(sKey)
               ? " &8(Effektiv: " + (eff ? "&aAN" : "&cAUS") + "&8)"
               : " &8(unabhängig vom Haupt-Clan)";
            this.send(sender, "&aUntergruppen-Setting &e" + sKey + " &afür &b" + subData.name + " &aauf " + (next ? "&aAN" : "&cAUS")
               + " &agesetzt." + extra);
         }
         case "chunk", "chunks" -> {
            if (args.length < 5) {
               this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " chunk <Untergruppe> <claim|unclaim|clear>");
               return;
            }
            ClanSubgroupManager.SubgroupData subData = this.subgroupManager.getSubgroup(clan.key, args[3]);
            if (subData == null) {
               this.send(sender, "&cUntergruppe &e" + args[3] + " &cnicht gefunden.");
               return;
            }
            ClaimFeature claimFeature = this.plugin.getClaimFeature();
            if (claimFeature == null || !claimFeature.isEnabled()) {
               this.send(sender, "&cDas Claim-Feature ist nicht verfügbar.");
               return;
            }
            String cAct = args[4].toLowerCase(Locale.ROOT);
            switch (cAct) {
               case "claim" -> {
                  Player player = this.requirePlayer(sender);
                  if (player != null) {
                     this.send(player, claimFeature.claimSubgroupChunk(player, clan.key, clan.name, subData.key, subData.name, 0));
                  }
               }
               case "unclaim" -> {
                  Player player = this.requirePlayer(sender);
                  if (player != null) {
                     this.send(player, claimFeature.unclaimSubgroupChunk(player, clan.key, subData.key, subData.name));
                  }
               }
               case "clear" -> {
                  claimFeature.removeSubgroupChunks(clan.key, subData.key);
                  this.send(sender, "&cAlle Untergruppen-Chunks von &b" + subData.name + " &7(&r" + tag + "&7) &cwurden freigegeben.");
               }
               default -> this.send(sender, "&7Verwendung: &f/clanadmin subgroup " + clan.name + " chunk " + subData.name + " <claim|unclaim|clear>");
            }
         }
         default -> this.send(sender, usage);
      }
   }

   private MemberData findMemberInClan(Snapshot current, String clanKey, String name) {
      return findMember(current, clanKey, name);
   }

   static List<String> completeAdminSubgroupArgs(String[] args, List<String> subgroupNames, List<String> clanMemberNames, List<String> roleNames) {
      if (args == null || args.length < 3) {
         return List.of();
      }
      if (args.length == 3) {
         return List.of("list", "create", "delete", "rename", "setowner", "addmember", "removemember", "role", "settings", "chunk");
      }
      String act = args[2].toLowerCase(Locale.ROOT);
      if (args.length == 4) {
         if (act.equals("delete") || act.equals("remove") || act.equals("rename") || act.equals("setowner")
            || act.equals("addmember") || act.equals("removemember") || act.equals("role") || act.equals("roles")
            || act.equals("settings") || act.equals("setting") || act.equals("chunk") || act.equals("chunks")) {
            return subgroupNames == null ? List.of() : subgroupNames;
         }
         return List.of();
      }
      if (args.length == 5) {
         return switch (act) {
            case "create", "setowner", "addmember", "removemember" -> clanMemberNames == null ? List.of() : clanMemberNames;
            case "role", "roles" -> List.of("list", "create", "delete", "assign");
            case "settings", "setting" -> List.of("pvp", "explosion");
            case "chunk", "chunks" -> List.of("claim", "unclaim", "clear");
            default -> List.of();
         };
      }
      if (args.length == 6) {
         if (act.equals("settings") || act.equals("setting")) {
            return List.of("true", "false");
         }
         if (act.equals("role") || act.equals("roles")) {
            String rAct = args[4].toLowerCase(Locale.ROOT);
            if (rAct.equals("delete")) {
               return roleNames == null ? List.of() : roleNames;
            }
            if (rAct.equals("assign") || rAct.equals("set")) {
               return clanMemberNames == null ? List.of() : clanMemberNames;
            }
         }
      }
      if (args.length == 7 && (act.equals("role") || act.equals("roles"))) {
         String rAct = args[4].toLowerCase(Locale.ROOT);
         if (rAct.equals("assign") || rAct.equals("set")) {
            return roleNames == null ? List.of() : roleNames;
         }
         if (rAct.equals("create")) {
            return List.of("10", "25", "50", "100");
         }
      }
      return List.of();
   }

   private void handlePlayerSubgroupCommand(Player player, String[] args) {
      Snapshot current = this.snapshot;
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      if (clan == null) {
         this.tell(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }
      String action = args[1].toLowerCase(Locale.ROOT);
      String tag = this.formatTag(clan);
      ClanSubgroupManager.SubgroupData ownSub = this.subgroupManager.findSubgroupOfPlayer(clan.key, player.getUniqueId());
      args = resolvePlayerSubgroupArgs(args, ownSub == null ? null : ownSub.name, name -> this.subgroupManager.getSubgroup(clan.key, name) != null);

      switch (action) {
         case "menu", "gui" -> {
            if (this.menus == null) {
               return;
            }
            if (args.length >= 3) {
               ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clan.key, args[2]);
               if (sub == null) {
                  this.send(player, "&cUntergruppe &e" + args[2] + " &cnicht gefunden.");
                  return;
               }
               this.menus.openSubgroupDetail(player, sub.key);
            } else {
               this.menus.openSubgroups(player);
            }
         }
         case "list" -> {
            List<ClanSubgroupManager.SubgroupData> subs = this.subgroupManager.listSubgroups(clan.key);
            if (subs.isEmpty()) {
               this.send(player, "&7Dein Clan &r" + tag + " &7hat aktuell noch keine Untergruppen.");
               return;
            }
            this.send(player, "&b&lUntergruppen von &r" + tag + " &7(" + subs.size() + "):");
            for (ClanSubgroupManager.SubgroupData s : subs) {
               String ownerName = this.getClanSubgroupOwnerName(clan.key, s.key);
               int chunks = this.countSubgroupChunks(clan.key, s.key);
               player.sendMessage(color(" &8▪ &b" + s.name + " &8│ &7Besitzer: &e" + ownerName
                  + " &8│ &7Mitglieder: &f" + s.members.size() + " &8│ &7Chunks: &f" + chunks));
            }
         }
         case "info" -> {
            if (args.length < 3) {
               this.send(player, "&7Verwendung: &f/clan subgroups info <Untergruppe>");
               return;
            }
            ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clan.key, args[2]);
            if (sub == null) {
               this.send(player, "&cUntergruppe &e" + args[2] + " &cnicht gefunden.");
               return;
            }
            sub.ensureSystemRoles(this.subgroupManager.defaultMemberPermissions());
            String ownerName = this.getClanSubgroupOwnerName(clan.key, sub.key);
            int chunks = this.countSubgroupChunks(clan.key, sub.key);
            int maxChunks = this.subgroupManager.maxChunksPerSubgroup();
            boolean mainPvp = this.isClanChunkSettingEnabled(clan.key, "pvp_member");
            boolean effPvp = ClanSubgroupManager.effectiveSetting("pvp_member", mainPvp, sub.pvpMember);
            this.send(player, "&b&lUntergruppe &f" + sub.name + " &7(&r" + tag + "&7):");
            player.sendMessage(color(" &8▪ &7Besitzer: &e★ " + ownerName));
            player.sendMessage(color(" &8▪ &7Mitglieder: &f" + sub.members.size() + " &8│ &7Rollen: &f" + sub.roles.size()));
            player.sendMessage(color(" &8▪ &7Chunks: &f" + chunks + "&7/&f" + (maxChunks <= 0 ? "∞" : maxChunks)));
            player.sendMessage(color(" &8▪ &7PvP Member: " + (effPvp ? "&aAN" : "&cAUS")
               + " &8│ &7Explosionen: " + (sub.explosion ? "&aAN" : "&cAUS")));
         }
         case "create" -> {
            if (args.length < 3) {
               this.send(player, "&7Verwendung: &f/clan subgroups create <Name> [Besitzer]");
               return;
            }
            if (!current.can(me, "subgroups")) {
               this.tellSub(player, "no-create-permission", "&cDu benötigst das Clan-Recht &e'Untergruppen verwalten'&c, um Untergruppen zu erstellen oder zu löschen.");
               return;
            }
            String validName = this.subgroupManager.validateName(args[2]);
            if (validName == null) {
               this.tellSub(player, "invalid-name", "&cDer Untergruppen-Name muss %min% bis %max% Zeichen lang sein.",
                  "min", Integer.toString(this.subgroupManager.minNameLength()),
                  "max", Integer.toString(this.subgroupManager.maxNameLength()));
               return;
            }
            int maxSub = this.subgroupManager.maxSubgroupsPerClan();
            if (maxSub > 0 && this.subgroupManager.listSubgroups(clan.key).size() >= maxSub) {
               this.tellSub(player, "limit-reached", "&cDein Clan hat das Limit von &e%limit% &cUntergruppen erreicht.",
                  "limit", Integer.toString(maxSub));
               return;
            }
            MemberData targetOwner = args.length >= 4 ? this.findMemberInClan(current, clan.key, args[3]) : me;
            if (targetOwner == null) {
               this.tellSub(player, "target-not-in-clan", "&cDieser Spieler ist nicht mehr in deinem Clan.");
               return;
            }
            ClanSubgroupManager.SubgroupData existingSub = this.subgroupManager.findSubgroupOfPlayer(clan.key, targetOwner.uuid);
            if (existingSub != null) {
               this.tellSub(player, "already-in-other-subgroup",
                  "&c%player% ist bereits in der Untergruppe &e%subgroup%&c. Ein Spieler kann nur in einer Untergruppe sein.",
                  "player", targetOwner.name, "subgroup", existingSub.name);
               return;
            }
            ClanSubgroupManager.SubgroupData created = this.subgroupManager.createSubgroup(clan.key, validName, targetOwner.uuid);
            if (created == null) {
               this.tellSub(player, "already-exists", "&cEine Untergruppe mit dem Namen &e%name% &cexistiert in diesem Clan bereits.",
                  "name", validName);
               return;
            }
            this.tellSub(player, "created", "&aUntergruppe &e%name% &awurde erstellt und &f%owner% &aals Besitzer zugewiesen.",
               "name", created.name, "owner", targetOwner.name);
            Player onlineOwner = Bukkit.getPlayer(targetOwner.uuid);
            if (onlineOwner != null && !targetOwner.uuid.equals(player.getUniqueId())) {
               this.send(onlineOwner, "&aDu wurdest als Besitzer der Clan-Untergruppe &e" + created.name + " &aeingetragen!");
            }
         }
         case "delete", "remove-group" -> {
            if (args.length < 3) {
               this.send(player, "&7Verwendung: &f/clan subgroups delete <Untergruppe>");
               return;
            }
            ClanSubgroupManager.SubgroupData existing = this.subgroupManager.getSubgroup(clan.key, args[2]);
            if (existing == null) {
               this.send(player, "&cUntergruppe &e" + args[2] + " &cnicht gefunden.");
               return;
            }
            if (!ClanSubgroupManager.canDeleteSubgroup(player.getUniqueId(), current.can(me, "subgroups"), existing)) {
               this.tellSub(player, "no-delete-permission", "&cNur der Untergruppen-Besitzer, Clan-Owner oder Rollen mit &e'Untergruppen verwalten' &cdürfen diese Untergruppe löschen.");
               return;
            }
            ClanSubgroupManager.SubgroupData deleted = this.subgroupManager.deleteSubgroup(clan.key, existing.key);
            if (deleted != null) {
               ClaimFeature claimFeature = this.plugin.getClaimFeature();
               if (claimFeature != null) {
                  claimFeature.removeSubgroupChunks(clan.key, deleted.key);
               }
               this.tellSub(player, "deleted", "&cUntergruppe &e%name% &cwurde gelöscht (alle zugehörigen Chunks wurden freigegeben).",
                  "name", deleted.name);
            }
         }
         case "rename" -> {
            if (args.length < 4) {
               this.send(player, "&7Verwendung: &f/clan subgroups rename <Untergruppe> <NeuerName>");
               return;
            }
            ClanSubgroupManager.SubgroupData existing = this.subgroupManager.getSubgroup(clan.key, args[2]);
            if (existing == null) {
               this.send(player, "&cUntergruppe &e" + args[2] + " &cnicht gefunden.");
               return;
            }
            if (!this.hasSubgroupPerm(current, me, existing, "rename")) {
               this.tellSub(player, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
               return;
            }
            String validName = this.subgroupManager.validateName(args[3]);
            if (validName == null) {
               this.tellSub(player, "invalid-name", "&cDer Untergruppen-Name muss %min% bis %max% Zeichen lang sein.",
                  "min", Integer.toString(this.subgroupManager.minNameLength()),
                  "max", Integer.toString(this.subgroupManager.maxNameLength()));
               return;
            }
            ClanSubgroupManager.RenameOutcome outcome = this.subgroupManager.renameSubgroup(clan.key, existing.key, validName);
            if (!outcome.success()) {
               if ("EXISTS".equals(outcome.reason())) {
                  this.tellSub(player, "already-exists", "&cEine Untergruppe mit dem Namen &e%name% &cexistiert in diesem Clan bereits.",
                     "name", validName);
               }
               return;
            }
            ClaimFeature claimFeature = this.plugin.getClaimFeature();
            if (claimFeature != null) {
               claimFeature.renameSubgroupChunks(clan.key, existing.key, outcome.updated().key, outcome.updated().name);
            }
            this.tellSub(player, "renamed", "&aUntergruppe wurde in &e%name% &aumbenannt.", "name", outcome.updated().name);
         }
         case "setowner", "transfer" -> {
            if (args.length < 4) {
               this.send(player, "&7Verwendung: &f/clan subgroups setowner <Untergruppe> <Spieler>");
               return;
            }
            ClanSubgroupManager.SubgroupData existing = this.subgroupManager.getSubgroup(clan.key, args[2]);
            if (existing == null) {
               this.send(player, "&cUntergruppe &e" + args[2] + " &cnicht gefunden.");
               return;
            }
            if (!ClanSubgroupManager.canEditSubgroup(player.getUniqueId(), current.can(me, "subgroups"), existing)) {
               this.tellSub(player, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
               return;
            }
            MemberData target = this.findMemberInClan(current, clan.key, args[3]);
            if (target == null) {
               this.tellSub(player, "target-not-in-clan", "&cDieser Spieler ist nicht mehr in deinem Clan.");
               return;
            }
            ClanSubgroupManager.SubgroupData otherSub = this.subgroupManager.findOtherSubgroupOfPlayer(clan.key, target.uuid, existing.key);
            if (otherSub != null) {
               this.tellSub(player, "already-in-other-subgroup",
                  "&c%player% ist bereits in der Untergruppe &e%subgroup%&c. Ein Spieler kann nur in einer Untergruppe sein.",
                  "player", target.name, "subgroup", otherSub.name);
               return;
            }
            if (this.subgroupManager.setOwner(clan.key, existing.key, target.uuid)) {
               this.tellSub(player, "owner-changed", "&aDer neue Besitzer von &e%name% &aist jetzt &f%owner%&a.",
                  "name", existing.name, "owner", target.name);
               Player onlineTarget = Bukkit.getPlayer(target.uuid);
               if (onlineTarget != null && !target.uuid.equals(player.getUniqueId())) {
                  this.send(onlineTarget, "&aDu bist jetzt Besitzer der Clan-Untergruppe &e" + existing.name + "&a!");
               }
            }
         }
         case "members" -> {
            if (args.length < 3) {
               this.send(player, "&7Verwendung: &f/clan subgroups members <Untergruppe>");
               return;
            }
            ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clan.key, args[2]);
            if (sub == null) {
               this.send(player, "&cUntergruppe &e" + args[2] + " &cnicht gefunden.");
               return;
            }
            if (!this.hasSubgroupPerm(current, me, sub, "members_view")) {
               this.tellSub(player, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
               return;
            }
            sub.ensureSystemRoles(this.subgroupManager.defaultMemberPermissions());
            String ownerName = this.getClanSubgroupOwnerName(clan.key, sub.key);
            this.send(player, "&b&lMitglieder von &f" + sub.name + " &7(&r" + tag + "&7):");
            boolean ownerOnline = sub.ownerId != null && this.isMemberOnlineAnywhere(sub.ownerId);
            String ownerSrv = ownerOnline ? this.memberOnlineServerName(sub.ownerId) : null;
            player.sendMessage(color(" &8▪ &6★ " + (ownerOnline ? "&a" : "&7") + ownerName + " &8(&eBesitzer&8)" + formatChatServerSuffix(ownerOnline, ownerSrv)));
            if (sub.members.isEmpty()) {
               player.sendMessage(color(" &8▪ &7Keine weiteren Mitglieder."));
            } else {
               for (UUID mId : sub.members) {
                  MemberData md = current.members.get(mId);
                  String mName = md != null ? md.name : mId.toString().substring(0, 8);
                  ClanSubgroupManager.SubgroupRole role = sub.roleOf(mId);
                  String rName = role != null ? role.name : "Mitglied";
                  boolean mOnline = this.isMemberOnlineAnywhere(mId);
                  String mSrv = mOnline ? this.memberOnlineServerName(mId) : null;
                  player.sendMessage(color(" &8▪ " + (mOnline ? "&a" : "&7") + mName + " &8(&7" + rName + "&8)" + formatChatServerSuffix(mOnline, mSrv)));
               }
            }
         }
         case "add", "addmember", "invite" -> {
            if (args.length < 4) {
               this.send(player, "&7Verwendung: &f/clan subgroups add <Untergruppe> <Spieler>");
               return;
            }
            ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clan.key, args[2]);
            if (sub == null) {
               this.send(player, "&cUntergruppe &e" + args[2] + " &cnicht gefunden.");
               return;
            }
            MemberData target = this.findMemberInClan(current, clan.key, args[3]);
            if (target == null) {
               this.tellSub(player, "target-not-in-clan", "&cDieser Spieler ist nicht mehr in deinem Clan.");
               return;
            }
            this.addSubgroupMember(player, sub.key, target.uuid);
         }
         case "remove", "removemember", "kick" -> {
            if (args.length < 4) {
               this.send(player, "&7Verwendung: &f/clan subgroups remove <Untergruppe> <Spieler>");
               return;
            }
            ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clan.key, args[2]);
            if (sub == null) {
               this.send(player, "&cUntergruppe &e" + args[2] + " &cnicht gefunden.");
               return;
            }
            MemberData target = this.findMemberInClan(current, clan.key, args[3]);
            if (target == null || !sub.members.contains(target.uuid)) {
               this.send(player, "&cSpieler &e" + args[3] + " &cist kein Mitglied von &b" + sub.name + "&c.");
               return;
            }
            this.removeSubgroupMember(player, sub.key, target.uuid);
         }
         case "setrole" -> {
            if (args.length < 5) {
               this.send(player, "&7Verwendung: &f/clan subgroups setrole <Untergruppe> <Spieler> <Rolle>");
               return;
            }
            ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clan.key, args[2]);
            if (sub == null) {
               this.send(player, "&cUntergruppe &e" + args[2] + " &cnicht gefunden.");
               return;
            }
            MemberData target = this.findMemberInClan(current, clan.key, args[3]);
            if (target == null || !sub.members.contains(target.uuid)) {
               this.send(player, "&cSpieler &e" + args[3] + " &cist kein Mitglied von &b" + sub.name + "&c.");
               return;
            }
            this.assignSubgroupRoleAction(player, sub.key, target.uuid, args[4]);
         }
         case "roles" -> {
            if (args.length < 3) {
               this.send(player, "&7Verwendung: &f/clan subgroups roles <Untergruppe>");
               return;
            }
            ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clan.key, args[2]);
            if (sub == null) {
               this.send(player, "&cUntergruppe &e" + args[2] + " &cnicht gefunden.");
               return;
            }
            if (!this.hasSubgroupPerm(current, me, sub, "roles_view")) {
               this.tellSub(player, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
               return;
            }
            sub.ensureSystemRoles(this.subgroupManager.defaultMemberPermissions());
            this.send(player, "&d&lRollen in &b" + sub.name + " &7(&r" + tag + "&7):");
            for (ClanSubgroupManager.SubgroupRole r : sub.sortedRoles()) {
               String perms = r.key.equals(ClanSubgroupManager.ROLE_OWNER) ? "alle" : (r.permissions.isEmpty() ? "keine" : String.join(", ", r.permissions));
               player.sendMessage(color(" &8▪ &e" + r.name + " &8(Gewicht: &f" + r.weight + "&8) &7Rechte: &f" + perms));
            }
         }
         case "role" -> {
            if (args.length < 4) {
               this.send(player, "&7Verwendung: &f/clan subgroups role <Untergruppe> <list|create <Name> <Gewicht>|delete <Rolle>|info <Rolle>|weight <Rolle> <Gewicht>|perm <Rolle> <Recht> [on|off]|assign <Spieler> <Rolle>>");
               return;
            }
            ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clan.key, args[2]);
            if (sub == null) {
               this.send(player, "&cUntergruppe &e" + args[2] + " &cnicht gefunden.");
               return;
            }
            sub.ensureSystemRoles(this.subgroupManager.defaultMemberPermissions());
            String rAct = args[3].toLowerCase(Locale.ROOT);
            switch (rAct) {
               case "list" -> {
                  if (!this.hasSubgroupPerm(current, me, sub, "roles_view")) {
                     this.tellSub(player, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
                     return;
                  }
                  this.send(player, "&d&lRollen in &b" + sub.name + " &7(&r" + tag + "&7):");
                  for (ClanSubgroupManager.SubgroupRole r : sub.sortedRoles()) {
                     String perms = r.key.equals(ClanSubgroupManager.ROLE_OWNER) ? "alle" : (r.permissions.isEmpty() ? "keine" : String.join(", ", r.permissions));
                     player.sendMessage(color(" &8▪ &e" + r.name + " &8(Gewicht: &f" + r.weight + "&8) &7Rechte: &f" + perms));
                  }
               }
               case "info" -> {
                  if (!this.hasSubgroupPerm(current, me, sub, "roles_view")) {
                     this.tellSub(player, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
                     return;
                  }
                  if (args.length < 5) {
                     this.send(player, "&7Verwendung: &f/clan subgroups role " + sub.name + " info <Rolle>");
                     return;
                  }
                  ClanSubgroupManager.SubgroupRole r = sub.roles.get(ClanSubgroupManager.normalizeKey(args[4]));
                  if (r == null) {
                     this.send(player, "&cRolle &e" + args[4] + " &cnicht gefunden.");
                     return;
                  }
                  String perms = r.key.equals(ClanSubgroupManager.ROLE_OWNER) ? "alle" : (r.permissions.isEmpty() ? "keine" : String.join(", ", r.permissions));
                  this.send(player, "&d&lRolle &e" + r.name + " &7in &b" + sub.name + " &8(Gewicht: &f" + r.weight + "&8) &7Rechte: &f" + perms);
               }
               case "create" -> {
                  if (!this.hasSubgroupPerm(current, me, sub, "roles_edit")) {
                     this.tellSub(player, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
                     return;
                  }
                  if (args.length < 6 || !args[5].matches("[0-9]{1,4}")) {
                     this.send(player, "&7Verwendung: &f/clan subgroups role " + sub.name + " create <Name> <Gewicht 2-999>");
                     return;
                  }
                  String roleName = ClanSubgroupManager.validateRoleName(args[4]);
                  int weight = Integer.parseInt(args[5]);
                  int myWeight = this.subgroupActorWeight(current, me, sub);
                  if (roleName == null || weight <= ClanSubgroupManager.MEMBER_WEIGHT || weight >= ClanSubgroupManager.OWNER_WEIGHT) {
                     this.tellSub(player, "role-invalid-format", "&cFormat: &fName Gewicht &c(z. B. &fBauleiter 50&c, Gewicht zwischen 2 und 999).");
                     return;
                  }
                  if (weight >= myWeight) {
                     this.tellSub(player, "role-hierarchy", "&cDu kannst keine Rolle mit höherem oder gleichem Gewicht bearbeiten/vergeben.");
                     return;
                  }
                  int maxRoles = this.subgroupManager.maxRolesPerSubgroup();
                  if (sub.customRoleCount() >= maxRoles) {
                     this.tellSub(player, "role-limit-reached", "&cDiese Untergruppe hat das Rollen-Limit (&e%limit%&c) erreicht.",
                        "limit", Integer.toString(maxRoles));
                     return;
                  }
                  ClanSubgroupManager.SubgroupRole created = this.subgroupManager.createRole(clan.key, sub.key, roleName, weight);
                  if (created == null) {
                     this.tellSub(player, "role-exists", "&cEine Untergruppen-Rolle mit diesem Namen existiert bereits.");
                  } else {
                     this.tellSub(player, "role-created", "&aUntergruppen-Rolle &e%role% &a(Gewicht &f%weight%&a) wurde erstellt.",
                        "role", created.name, "weight", Integer.toString(created.weight));
                  }
               }
               case "delete" -> {
                  if (args.length < 5) {
                     this.send(player, "&7Verwendung: &f/clan subgroups role " + sub.name + " delete <Rolle>");
                     return;
                  }
                  ClanSubgroupManager.SubgroupRole existingRole = sub.roles.get(ClanSubgroupManager.normalizeKey(args[4]));
                  if (existingRole == null || existingRole.system) {
                     this.send(player, "&cRolle &e" + args[4] + " &ckann nicht gelöscht werden (unbekannt oder Systemrolle).");
                     return;
                  }
                  this.deleteSubgroupRoleAction(player, sub.key, existingRole.key);
               }
               case "weight" -> {
                  if (!this.hasSubgroupPerm(current, me, sub, "roles_edit")) {
                     this.tellSub(player, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
                     return;
                  }
                  if (args.length < 6 || !args[5].matches("[0-9]{1,4}")) {
                     this.send(player, "&7Verwendung: &f/clan subgroups role " + sub.name + " weight <Rolle> <Gewicht 2-999>");
                     return;
                  }
                  ClanSubgroupManager.SubgroupRole role = sub.roles.get(ClanSubgroupManager.normalizeKey(args[4]));
                  if (role == null || role.system) {
                     this.send(player, "&cRolle &e" + args[4] + " &cnicht gefunden oder Systemrolle.");
                     return;
                  }
                  int myWeight = this.subgroupActorWeight(current, me, sub);
                  int targetWeight = Integer.parseInt(args[5]);
                  if (role.weight >= myWeight || targetWeight >= myWeight) {
                     this.tellSub(player, "role-hierarchy", "&cDu kannst keine Rolle mit höherem oder gleichem Gewicht bearbeiten/vergeben.");
                     return;
                  }
                  if (this.subgroupManager.setRoleWeight(clan.key, sub.key, role.key, targetWeight, myWeight)) {
                     this.send(player, "&aGewicht der Rolle &e" + role.name + " &aauf &f" + targetWeight + " &agesetzt.");
                  } else {
                     this.send(player, "&cUngültiges Gewicht (erlaubt: 2 bis " + Math.min(ClanSubgroupManager.OWNER_WEIGHT - 1, myWeight - 1) + ").");
                  }
               }
               case "perm", "permission" -> {
                  if (!this.hasSubgroupPerm(current, me, sub, "roles_edit")) {
                     this.tellSub(player, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
                     return;
                  }
                  if (args.length < 6) {
                     this.send(player, "&7Verwendung: &f/clan subgroups role " + sub.name + " perm <Rolle> <Recht> [on|off]");
                     return;
                  }
                  ClanSubgroupManager.SubgroupRole role = sub.roles.get(ClanSubgroupManager.normalizeKey(args[4]));
                  if (role == null || ClanSubgroupManager.ROLE_OWNER.equals(role.key)) {
                     this.send(player, "&cRolle &e" + args[4] + " &ckann nicht bearbeitet werden.");
                     return;
                  }
                  if (role.weight >= this.subgroupActorWeight(current, me, sub)) {
                     this.tellSub(player, "role-hierarchy", "&cDu kannst keine Rolle mit höherem oder gleichem Gewicht bearbeiten/vergeben.");
                     return;
                  }
                  String perm = args[5].toLowerCase(Locale.ROOT);
                  if (!ClanSubgroupManager.SUBGROUP_PERMISSIONS.contains(perm)) {
                     this.send(player, "&cUnbekanntes Recht. Erlaubt: &f" + String.join(", ", ClanSubgroupManager.SUBGROUP_PERMISSIONS));
                     return;
                  }
                  boolean nextState;
                  if (args.length >= 7) {
                     String v = args[6].toLowerCase(Locale.ROOT);
                     boolean enable = v.equals("on") || v.equals("an") || v.equals("true") || v.equals("1");
                     this.subgroupManager.setRolePermission(clan.key, sub.key, role.key, perm, enable);
                     nextState = enable;
                  } else {
                     this.subgroupManager.toggleRolePermission(clan.key, sub.key, role.key, perm);
                     nextState = role.permissions.contains(perm);
                  }
                  this.send(player, "&aRecht &e" + perm + " &afür Rolle &e" + role.name + " &aauf " + (nextState ? "&aAN" : "&cAUS") + " &agesetzt.");
               }
               case "assign", "set" -> {
                  if (args.length < 6) {
                     this.send(player, "&7Verwendung: &f/clan subgroups role " + sub.name + " assign <Spieler> <Rolle>");
                     return;
                  }
                  MemberData target = this.findMemberInClan(current, clan.key, args[4]);
                  if (target == null || !sub.members.contains(target.uuid)) {
                     this.send(player, "&cSpieler &e" + args[4] + " &cist kein Mitglied von &b" + sub.name + "&c.");
                     return;
                  }
                  this.assignSubgroupRoleAction(player, sub.key, target.uuid, args[5]);
               }
               default -> this.send(player, "&7Verwendung: &f/clan subgroups role " + sub.name + " <list|create|delete|info|weight|perm|assign>");
            }
         }
         case "settings", "setting" -> {
            if (args.length < 3) {
               this.send(player, "&7Verwendung: &f/clan subgroups settings <Untergruppe> [pvp|explosion] [on|off]");
               return;
            }
            ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clan.key, args[2]);
            if (sub == null) {
               this.send(player, "&cUntergruppe &e" + args[2] + " &cnicht gefunden.");
               return;
            }
            if (args.length == 3) {
               boolean mainPvp = this.isClanChunkSettingEnabled(clan.key, "pvp_member");
               this.send(player, "&6&lSettings für &b" + sub.name + " &7(&r" + tag + "&7): "
                  + "&7PvP: " + (ClanSubgroupManager.effectiveSetting("pvp_member", mainPvp, sub.pvpMember) ? "&aAN" : "&cAUS")
                  + " &8(Haupt: " + (mainPvp ? "AN" : "AUS") + ", Sub: " + (sub.pvpMember ? "AN" : "AUS") + ") &8│ "
                  + "&7Explosionen: " + (sub.explosion ? "&aAN" : "&cAUS") + " &8(eigenständig)");
               return;
            }
            if (!this.hasSubgroupPerm(current, me, sub, "settings")) {
               this.tellSub(player, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
               return;
            }
            String sKey = switch (args[3].toLowerCase(Locale.ROOT)) {
               case "pvp", "pvp_member", "pvpmember" -> "pvp_member";
               case "explosion", "explosions", "tnt" -> "explosion";
               default -> "";
            };
            if (sKey.isEmpty()) {
               this.send(player, "&cUnbekanntes Setting. Nutze &fpvp &coder &fexplosion&c.");
               return;
            }
            String sLabel = sKey.equals("pvp_member") ? "PvP Member" : "Explosionen";
            if (ClanSubgroupManager.settingDependsOnMainClan(sKey) && !this.isClanChunkSettingEnabled(clan.key, sKey)) {
               this.tellSub(player, "setting-blocked-by-main",
                  "&c%setting% ist im Haupt-Clan aktuell &cAUS&c. Aktiviere es zuerst in den Haupt-Clan-Einstellungen!",
                  "setting", sLabel);
               return;
            }
            boolean next;
            if (args.length >= 5) {
               String val = args[4].toLowerCase(Locale.ROOT);
               boolean desired = val.equals("on") || val.equals("an") || val.equals("true") || val.equals("1");
               boolean cur = this.subgroupManager.isSubgroupSettingEnabled(clan.key, sub.key, sKey);
               next = (cur == desired) ? cur : this.subgroupManager.toggleSubgroupSetting(clan.key, sub.key, sKey);
            } else {
               next = this.subgroupManager.toggleSubgroupSetting(clan.key, sub.key, sKey);
            }
            this.tellSub(player, "setting-toggled",
               "&aUntergruppen-Einstellung &e%setting% &aauf %state% &agesetzt.",
               "setting", sLabel, "state", next ? "&aAN" : "&cAUS");
         }
         case "chunk", "chunks" -> {
            if (args.length < 4) {
               this.send(player, ownSub != null
                  ? "&7Verwendung: &f/clan untergruppe chunk <claim|unclaim|clear|info>"
                  : "&7Verwendung: &f/clan untergruppe chunk <Untergruppe> <claim|unclaim|clear|info>");
               return;
            }
            String subArg = args[2];
            String cAct = args[3].toLowerCase(Locale.ROOT);
            // Auch umgekehrte Reihenfolge erlauben (z. B. /clan subgroups chunk claim <Untergruppe>)
            if (this.subgroupManager.getSubgroup(clan.key, subArg) == null
               && (subArg.equalsIgnoreCase("claim") || subArg.equalsIgnoreCase("unclaim")
                  || subArg.equalsIgnoreCase("clear") || subArg.equalsIgnoreCase("info"))) {
               cAct = subArg.toLowerCase(Locale.ROOT);
               subArg = args[3];
            }
            ClanSubgroupManager.SubgroupData sub = this.subgroupManager.getSubgroup(clan.key, subArg);
            if (sub == null) {
               this.send(player, "&cUntergruppe &e" + subArg + " &cnicht gefunden.");
               return;
            }
            switch (cAct) {
               case "claim" -> this.claimSubgroupChunk(player, sub.key);
               case "unclaim" -> this.unclaimSubgroupChunk(player, sub.key);
               case "clear" -> {
                  if (!this.hasSubgroupPerm(current, me, sub, "chunks")) {
                     this.tellSub(player, "no-edit-permission", "&cDazu hast du in dieser Untergruppe keine Berechtigung.");
                     return;
                  }
                  ClaimFeature claims = this.plugin.getClaimFeature();
                  if (claims == null) {
                     this.send(player, "&cDas Claim-Feature ist nicht verfügbar.");
                     return;
                  }
                  int removed = this.countSubgroupChunks(clan.key, sub.key);
                  claims.removeSubgroupChunks(clan.key, sub.key);
                  this.send(player, "&c&f" + removed + " &cUntergruppen-Chunk(s) von &b" + sub.name + " &cfreigegeben.");
               }
               case "info", "list" -> {
                  int chunks = this.countSubgroupChunks(clan.key, sub.key);
                  int maxChunks = this.subgroupManager.maxChunksPerSubgroup();
                  this.send(player, "&b" + sub.name + " &7(&r" + tag + "&7) besitzt aktuell &f"
                     + chunks + "&7/&f" + (maxChunks <= 0 ? "∞" : maxChunks) + " &7Untergruppen-Chunks.");
               }
               default -> this.send(player, "&7Verwendung: &f/clan subgroups chunk " + sub.name + " <claim|unclaim|clear|info>");
            }
         }
         default -> {
            this.send(player, "&b&lClan-Untergruppen Befehle:");
            player.sendMessage(color(" &8▪ &f/clan untergruppe &8- &7Öffnet das Untergruppen-Menü"));
            player.sendMessage(color(" &8▪ &f/clan untergruppe <list|info|create|delete|rename|setowner>"));
            player.sendMessage(color(" &8▪ &f/clan untergruppe <members|add|remove|setrole> ..."));
            player.sendMessage(color(" &8▪ &f/clan untergruppe <roles|role> <list|create|delete|info|weight|perm|assign>"));
            player.sendMessage(color(" &8▪ &f/clan untergruppe settings [pvp|explosion] [on|off]"));
            player.sendMessage(color(" &8▪ &f/clan untergruppe chunk <claim|unclaim|clear|info>"));
         }
      }
   }

   private static boolean isSubActionTokenFor(String act, String token) {
      String lower = token == null ? "" : token.toLowerCase(Locale.ROOT);
      return switch (act) {
         case "chunk", "chunks" -> lower.equals("claim") || lower.equals("unclaim") || lower.equals("clear") || lower.equals("info") || lower.equals("list");
         case "settings", "setting" -> lower.equals("pvp") || lower.equals("pvp_member") || lower.equals("pvpmember")
            || lower.equals("explosion") || lower.equals("explosions") || lower.equals("tnt");
         case "role" -> lower.equals("list") || lower.equals("create") || lower.equals("delete") || lower.equals("info")
            || lower.equals("weight") || lower.equals("perm") || lower.equals("permission")
            || lower.equals("assign") || lower.equals("set");
         default -> false;
      };
   }

   private static boolean isSubgroupScopedSkipAction(String act) {
      return switch (act) {
         case "info", "rename", "setowner", "transfer", "members", "add", "addmember", "invite",
            "remove", "removemember", "kick", "setrole", "roles", "role", "settings", "setting",
            "chunk", "chunks" -> true;
         default -> false;
      };
   }

   private static String[] insertSubgroupName(String[] args, String subgroupName) {
      String[] shifted = new String[args.length + 1];
      shifted[0] = args[0];
      shifted[1] = args[1];
      shifted[2] = subgroupName;
      System.arraycopy(args, 2, shifted, 3, args.length - 2);
      return shifted;
   }

   /**
    * Da jeder Spieler nur in genau einer Untergruppe seines Clans sein kann, wird der Untergruppen-Name
    * automatisch eingesetzt/übersprungen, wenn der Spieler Mitglied einer Untergruppe ist und keinen
    * abweichenden Untergruppen-Namen explizit angegeben hat.
    */
   static String[] resolvePlayerSubgroupArgs(String[] args, String ownSubgroupName, java.util.function.Predicate<String> subgroupExists) {
      if (args == null || args.length < 2 || ownSubgroupName == null || ownSubgroupName.isBlank()) {
         return args;
      }
      String act = args[1].toLowerCase(Locale.ROOT);
      return switch (act) {
         case "info", "delete", "remove-group", "members", "roles" ->
            args.length == 2 ? insertSubgroupName(args, ownSubgroupName) : args;
         case "rename", "setowner", "transfer", "add", "addmember", "invite", "remove", "removemember", "kick" ->
            args.length == 3 ? insertSubgroupName(args, ownSubgroupName) : args;
         case "setrole" ->
            args.length == 4 ? insertSubgroupName(args, ownSubgroupName) : args;
         case "chunk", "chunks" -> {
            if (args.length == 3) {
               String third = args[2].toLowerCase(Locale.ROOT);
               if (third.equals("claim") || third.equals("unclaim") || third.equals("clear") || third.equals("info") || third.equals("list")
                  || subgroupExists == null || !subgroupExists.test(args[2])) {
                  yield insertSubgroupName(args, ownSubgroupName);
               }
            }
            yield args;
         }
         case "settings", "setting" -> {
            if (args.length == 2) {
               yield insertSubgroupName(args, ownSubgroupName);
            }
            String third = args[2].toLowerCase(Locale.ROOT);
            if (third.equals("pvp") || third.equals("pvp_member") || third.equals("pvpmember")
               || third.equals("explosion") || third.equals("explosions") || third.equals("tnt")
               || (args.length <= 4 && (subgroupExists == null || !subgroupExists.test(args[2])))) {
               yield insertSubgroupName(args, ownSubgroupName);
            }
            yield args;
         }
         case "role" -> {
            if (args.length >= 3) {
               String third = args[2].toLowerCase(Locale.ROOT);
               if (third.equals("list") || third.equals("create") || third.equals("delete") || third.equals("info")
                  || third.equals("weight") || third.equals("perm") || third.equals("permission")
                  || third.equals("assign") || third.equals("set")) {
                  yield insertSubgroupName(args, ownSubgroupName);
               }
            }
            yield args;
         }
         default -> args;
      };
   }

   static List<String> completePlayerSubgroupArgs(
      String[] args,
      List<String> subgroupNames,
      List<String> clanMembers,
      List<String> subMembers,
      List<String> allRoles,
      List<String> editableRoles,
      List<String> customRoles
   ) {
      return completePlayerSubgroupArgs(args, subgroupNames, clanMembers, subMembers, allRoles, editableRoles, customRoles, false);
   }

   static List<String> completePlayerSubgroupArgs(
      String[] args,
      List<String> subgroupNames,
      List<String> clanMembers,
      List<String> subMembers,
      List<String> allRoles,
      List<String> editableRoles,
      List<String> customRoles,
      boolean hasOwnSubgroup
   ) {
      if (args.length == 2) {
         return List.of("menu", "list", "info", "create", "delete", "rename", "setowner", "members", "add", "remove", "setrole", "roles", "role", "settings", "chunk", "chunks", "help");
      }
      String act = args[1].toLowerCase(Locale.ROOT);
      if (hasOwnSubgroup && args.length >= 3) {
         if (act.equals("delete")) {
            return (args.length == 3 && subgroupNames != null && subgroupNames.size() > 1) ? subgroupNames : List.of();
         }
         if (isSubgroupScopedSkipAction(act)) {
            boolean explicitSubTyped = args.length >= 4 && !isSubActionTokenFor(act, args[2]) && subgroupNames != null
               && subgroupNames.stream().anyMatch(n -> n != null && n.equalsIgnoreCase(args[2]));
            if (!explicitSubTyped) {
               String[] shifted = insertSubgroupName(args, "_own_");
               return completePlayerSubgroupArgs(shifted, subgroupNames, clanMembers, subMembers, allRoles, editableRoles, customRoles, false);
            }
         }
      }
      if (args.length == 3) {
         return switch (act) {
            case "menu", "gui", "info", "delete", "rename", "setowner", "transfer", "members", "add", "addmember", "invite",
               "remove", "removemember", "kick", "setrole", "roles", "role", "settings", "setting", "chunk", "chunks" -> subgroupNames;
            default -> List.of();
         };
      }
      if (args.length == 4) {
         return switch (act) {
            case "create", "setowner", "transfer", "add", "addmember", "invite" -> clanMembers;
            case "remove", "removemember", "kick", "setrole" -> subMembers;
            case "role" -> List.of("list", "create", "delete", "info", "weight", "perm", "assign");
            case "settings", "setting" -> List.of("pvp", "explosion");
            case "chunk", "chunks" -> List.of("claim", "unclaim", "clear", "info");
            default -> List.of();
         };
      }
      if (args.length == 5) {
         if (act.equals("setrole")) {
            return editableRoles;
         }
         if (act.equals("settings") || act.equals("setting")) {
            return List.of("on", "off");
         }
         if (act.equals("role")) {
            return switch (args[3].toLowerCase(Locale.ROOT)) {
               case "delete", "weight" -> customRoles;
               case "info" -> allRoles;
               case "perm", "permission" -> editableRoles;
               case "assign", "set" -> subMembers;
               default -> List.of();
            };
         }
         return List.of();
      }
      if (args.length == 6 && act.equals("role")) {
         return switch (args[3].toLowerCase(Locale.ROOT)) {
            case "create", "weight" -> List.of("10", "25", "50", "100");
            case "perm", "permission" -> ClanSubgroupManager.SUBGROUP_PERMISSIONS;
            case "assign", "set" -> editableRoles;
            default -> List.of();
         };
      }
      if (args.length == 7 && act.equals("role") && (args[3].equalsIgnoreCase("perm") || args[3].equalsIgnoreCase("permission"))) {
         return List.of("on", "off");
      }
      return List.of();
   }

   static List<String> completeAdminKontoArgs(String[] args) {
      if (args == null) {
         return List.of();
      }
      if (args.length == 3) {
         return List.of("info", "set", "give", "take", "history");
      }
      if (args.length == 4) {
         String act = args[2].toLowerCase(Locale.ROOT);
         if (act.equals("set") || act.equals("give") || act.equals("add") || act.equals("take") || act.equals("remove")) {
            return List.of("100", "1000", "10000", "1k", "10k", "100k");
         }
      }
      return List.of();
   }

   private void handleAdminDisband(CommandSender sender, String[] args) {
      String senderKey = sender instanceof Player player ? player.getUniqueId().toString() : "console:" + sender.getName();
      if (args.length == 2) {
         ClanData clan = null;
         for (ClanData candidate : this.snapshot.clans.values()) {
            if (candidate.name.equalsIgnoreCase(args[1]) || candidate.key.equalsIgnoreCase(args[1])) {
               clan = candidate;
               break;
            }
         }
         if (clan == null) {
            this.tell(sender, "messages.unknown-clan", "&cDen Clan &e%clan% &cgibt es nicht.", "clan", args[1]);
            return;
         }
         this.pendingAdminDisbands.put(senderKey, new PendingAdminDisband(clan.key, clan.name, clan.createdAt,
            System.currentTimeMillis() + DELETE_CONFIRM_TIMEOUT_MILLIS));
         this.tell(sender, "messages.admin-disband-confirm",
            "&cClan &e%clan% &cwird aufgelöst. Bestätige innerhalb von 60 Sekunden mit &f/clanadmin disband %clan% confirm&c.",
            "clan", clan.name);
         return;
      }
      if (args.length != 3 || !args[2].equalsIgnoreCase("confirm")) {
         this.tell(sender, "messages.usage-admin", "&7Verwendung: &f/clanadmin <disband <Clan> [confirm] | kick <Spieler> | settag <Clan> <Tag> | setcolor <Clan> <Farbe>>");
         return;
      }

      PendingAdminDisband pending = this.pendingAdminDisbands.remove(senderKey);
      if (pending == null || !pending.clanName().equalsIgnoreCase(args[1])
         || pending.expiresAt() <= System.currentTimeMillis()) {
         this.tell(sender, "messages.admin-disband-expired", "&cKeine aktive Auflösungsbestätigung. Starte mit &f/clanadmin disband <Clan>&c.");
         return;
      }
      this.async(sender, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         ClanData clan = fresh.clans.get(pending.clanKey());
         if (clan == null || clan.createdAt != pending.clanCreatedAt() || !clan.name.equalsIgnoreCase(pending.clanName())) {
            return new Res("UNKNOWN_CLAN", pending.clanName(), "");
         }
         if (!storage.disbandConfirmed(pending.clanKey(), pending.clanCreatedAt())) {
            return new Res("UNKNOWN_CLAN", pending.clanName(), "");
         }
         this.publishSnapshot(storage.loadSnapshot());
         return new Res("OK", clan.name, "");
      }, result -> {
         if (result.status.equals("OK")) {
            this.closeClanTresors(pending.clanKey(), true);
            if (this.subgroupManager != null) {
               this.subgroupManager.removeClan(pending.clanKey());
            }
            ClaimFeature claimFeature = this.plugin.getClaimFeature();
            if (claimFeature != null) {
               claimFeature.removeClanChunks(pending.clanKey());
            }
            this.plugin.getLogger().info("Clan wurde durch bestaetigten Admin-Befehl aufgeloest: clan=" + pending.clanKey() + ", ausgeloest von=" + sender.getName() + ".");
            this.tell(sender, "messages.admin-disband", "&aDer Clan &e%clan% &awurde aufgelöst.", "clan", result.a);
         } else if (result.status.equals("UNKNOWN_CLAN")) {
            this.tell(sender, "messages.unknown-clan", "&cDen Clan &e%clan% &cgibt es nicht mehr.", "clan", result.a);
         } else {
            this.commonError(sender, result);
         }
      });
   }

   String colorize(String text) {
      return color(text);
   }

   boolean hasInvite(UUID id) {
      Invite invite = this.invites.get(id);
      return invite != null && invite.expiresAt >= System.currentTimeMillis();
   }

   org.bukkit.configuration.file.YamlConfiguration config() {
      return this.config;
   }

   // ------------------------------------------------------------------ Eingaben im Chat (für das Menü)

   void startPrompt(Player player, String type, String context, String path, String fallback) {
      if (!this.chatListenerActive) {
         this.tell(player, "messages.prompt-unavailable", "&cDie Chat-Eingabe ist nicht verfügbar. Nutze den passenden Befehl, siehe &f/clan help&c.");
         return;
      }
      this.prompts.put(player.getUniqueId(), new Prompt(type, context));
      player.closeInventory();
      this.tell(player, path, fallback);
      this.tell(player, "messages.prompt-cancel", "&7Zum Abbrechen schreibe &fabbrechen&7.");
   }

   Prompt takePrompt(UUID id) {
      Prompt prompt = this.prompts.remove(id);
      return prompt == null || System.currentTimeMillis() - prompt.createdAt > 120000L ? null : prompt;
   }

   boolean hasPrompt(UUID id) {
      return this.chatListenerActive && this.prompts.containsKey(id);
   }

   void handlePrompt(Player player, String input, Prompt prompt) {
      if (!this.isEnabled() || !player.isOnline()) {
         return;
      }
      final String text = input.trim();
      if (text.equalsIgnoreCase("abbrechen") || text.equalsIgnoreCase("cancel")) {
         this.tell(player, "messages.prompt-cancelled", "&7Abgebrochen.");
         return;
      }
      final ClanMenus ui = this.menus;
      switch (prompt.type) {
         case "rename":
            this.renameClan(player, text, () -> this.reopen(ui, player, "main"));
            break;
         case "tag":
            this.changeTag(player, text, () -> this.reopen(ui, player, "main"));
            break;
         case "role-create": {
            String[] parts = text.split("\\s+");
            if (parts.length != 2 || !parts[1].matches("-?[0-9]{1,6}")) {
               this.tell(player, "messages.prompt-role-format", "&cFormat: &fName Gewicht &c(zum Beispiel &fsupporter 50&c). Starte im Menü neu.");
            } else {
               this.roleCreate(player, parts[0], Integer.parseInt(parts[1]), () -> this.reopen(ui, player, "roles"));
            }
            break;
         }
         case "home-set":
            this.setHome(player, text, () -> this.reopen(ui, player, "homes"));
            break;
         case "hex": {
            String parsed = parseColor(text);
            if (parsed == null) {
               this.tell(player, "messages.invalid-color", "&cErlaubt sind Farbnamen, #RRGGBB oder Verläufe wie #ff0000:#0000ff.");
            } else {
               this.buyColor(player, parsed, () -> this.reopen(ui, player, "colors"));
            }
            break;
         }
         case "subgroup-create": {
            if (!this.isSubgroupsEnabled()) {
               this.tellSub(player, "disabled", "&cClan-Untergruppen sind derzeit deaktiviert.");
               break;
            }
            String validName = this.subgroupManager.validateName(text);
            if (validName == null) {
               this.tellSub(player, "invalid-name", "&cDer Untergruppen-Name muss %min% bis %max% Zeichen lang sein.",
                  "min", Integer.toString(this.subgroupManager.minNameLength()),
                  "max", Integer.toString(this.subgroupManager.maxNameLength()));
               if (ui != null) {
                  ui.openSubgroups(player);
               }
               break;
            }
            MemberData me = this.snapshot.members.get(player.getUniqueId());
            if (me == null) {
               break;
            }
            if (this.subgroupManager.getSubgroup(me.clanKey, validName) != null) {
               this.tellSub(player, "already-exists", "&cEine Untergruppe mit dem Namen &e%name% &cexistiert in diesem Clan bereits.",
                  "name", validName);
               if (ui != null) {
                  ui.openSubgroups(player);
               }
               break;
            }
            if (ui != null) {
               ui.openSubgroupOwnerPicker(player, validName, null);
            }
            break;
         }
         case "subgroup-rename": {
            this.renameSubgroup(player, prompt.context, text);
            break;
         }
         case "subgroup-role-create": {
            this.createSubgroupRoleAction(player, prompt.context, text);
            break;
         }
         default:
            break;
      }
   }

   void reopen(ClanMenus ui, Player player, String menu) {
      if (ui == null) {
         return;
      }
      switch (menu) {
         case "roles":
            ui.openRoles(player);
            break;
         case "homes":
            ui.openHomes(player);
            break;
         case "colors":
            ui.openColors(player);
            break;
         case "members":
            ui.openMembers(player);
            break;
         case "settings":
            ui.openSettings(player);
            break;
         default:
            ui.openMain(player);
            break;
      }
   }

   private void handleAdminSettings(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      if (args.length < 2) {
         this.tell(sender, "messages.usage-admin", "&7Verwendung: &f/clanadmin settings <Clanname>");
         return;
      }
      ClanData clan = this.findClanByName(this.snapshot, args[1]);
      if (clan == null) {
         this.tell(sender, "messages.clan-not-found", "&cDer Clan &e%clan% &cwurde nicht gefunden.", "clan", args[1]);
         return;
      }
      this.menus.openChunkSettings(player, clan.key, false, true);
   }

   private void handleAdminTresor(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      if (args.length < 2 || args.length > 3) {
         this.send(player, "&7Verwendung: &f/clanadmin tresor <Clan> [Seite]");
         return;
      }
      ClanData clan = this.findClanByName(this.snapshot, args[1]);
      if (clan == null) {
         this.tell(player, "messages.clan-gone", "&cDen Clan &e%clan% &cgibt es nicht (mehr).", "clan", args[1]);
         return;
      }
      int page = 1;
      if (args.length == 3) {
         try {
            page = Integer.parseInt(args[2]);
         } catch (NumberFormatException ignored) {
            this.send(player, "&7Verwendung: &f/clanadmin tresor <Clan> [1-" + this.tresorPages() + "]");
            return;
         }
      }
      this.openTresorForClan(player, clan.key, clan.name, page);
   }

   private void handleAdminChunk(CommandSender sender, String[] args) {
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      ClaimFeature claimFeature = this.plugin.getClaimFeature();
      if (claimFeature == null || !claimFeature.isEnabled()) {
         this.send(player, "&cDas Claim-Feature ist derzeit nicht verfügbar.");
         return;
      }
      if (args.length >= 3 && !List.of("list", "title", "unclaim").contains(args[1].toLowerCase(Locale.ROOT))
         && List.of("claim", "unclaim", "tp", "list", "title").contains(args[2].toLowerCase(Locale.ROOT))) {
         ClanData target = this.findClanByName(this.snapshot, args[1]);
         if (target == null) {
            this.tell(player, "messages.clan-gone", "&cDen Clan &e%clan% &cgibt es nicht (mehr).", "clan", args[1]);
            return;
         }
         switch (args[2].toLowerCase(Locale.ROOT)) {
            case "claim":
               this.send(player, claimFeature.adminClaimClanChunk(player, target.key, target.name));
               break;
            case "unclaim":
               this.send(player, claimFeature.unclaimClanChunk(player, target.key));
               break;
            case "tp": {
               int number = 1;
               if (args.length >= 4) {
                  try {
                     number = Integer.parseInt(args[3]);
                  } catch (NumberFormatException ignored) {
                     this.send(player, "&7Verwendung: &f/clanadmin chunk <Clan> tp [Nr]");
                     return;
                  }
               }
               this.send(player, claimFeature.teleportToClanChunk(player, target.key, number));
               break;
            }
            case "list": {
               List<String> chunks = claimFeature.listClanChunks(target.key);
               if (chunks.isEmpty()) {
                  this.send(player, "&7Der Clan &e" + target.name + " &7hat keine gesicherten Chunks.");
               } else {
                  this.send(player, "&aClan-Chunks von &e" + target.name + " &a(&f" + chunks.size() + "&a): &7" + String.join("&8, &7", chunks));
               }
               break;
            }
            default: {
               if (args.length < 4) {
                  this.send(player, "&7Verwendung: &f/clanadmin chunk <Clan> title <Text|reset>");
                  return;
               }
               this.send(player, claimFeature.adminSetClanChunkTitle(player, String.join(" ", Arrays.copyOfRange(args, 3, args.length)).trim()));
               break;
            }
         }
         return;
      }
      if (args.length < 2) {
         this.send(player, "&7Verwendung: &f/clanadmin chunk <Clan> <claim | unclaim | tp [Nr] | list | title <Text|reset>>");
         return;
      }
      switch (args[1].toLowerCase(Locale.ROOT)) {
         case "unclaim":
            this.send(player, claimFeature.adminUnclaimClanChunk(player));
            break;
         case "title":
            if (args.length < 3) {
               this.send(player, "&7Verwendung: &f/clanadmin chunk title <Text|reset>");
               return;
            }
            String title = String.join(" ", Arrays.copyOfRange(args, 2, args.length)).trim();
            this.send(player, claimFeature.adminSetClanChunkTitle(player, title));
            break;
         case "list": {
            if (args.length != 3) {
               this.send(player, "&7Verwendung: &f/clanadmin chunk list <Clan>");
               return;
            }
            ClanData clan = this.findClanByName(this.snapshot, args[2]);
            if (clan == null) {
               this.tell(player, "messages.clan-gone", "&cDen Clan &e%clan% &cgibt es nicht (mehr).", "clan", args[2]);
               return;
            }
            List<String> chunks = claimFeature.listClanChunks(clan.key);
            if (chunks.isEmpty()) {
               this.send(player, "&7Der Clan &e" + clan.name + " &7hat keine gesicherten Chunks.");
            } else {
               this.send(player, "&aClan-Chunks von &e" + clan.name + " &a(&f" + chunks.size() + "&a): &7" + String.join("&8, &7", chunks));
            }
            break;
         }
         default:
            this.send(player, "&7Verwendung: &f/clanadmin chunk <unclaim | title <Text|reset> | list <Clan>>");
            break;
      }
   }

   private void handleAdminHomes(CommandSender sender, String sub, String[] args) {
      if (sub.equals("homes") || (sub.equals("home") && args.length == 2)) {
         if (args.length != 2) {
            this.send(sender, "&7Verwendung: &f/clanadmin homes <Clan>");
            return;
         }
         final String clanName = args[1];
         this.async(sender, storage -> {
            Snapshot fresh = storage.loadSnapshot();
            this.publishSnapshot(fresh);
            return fresh;
         }, current -> {
            ClanData clan = this.findClanByName(current, clanName);
            if (clan == null) {
               this.tell(sender, "messages.clan-gone", "&cDen Clan &e%clan% &cgibt es nicht (mehr).", "clan", clanName);
               return;
            }
            List<HomeData> homes = current.homesOf(clan.key);
            if (homes.isEmpty()) {
               this.send(sender, "&7Der Clan &e" + clan.name + " &7hat keine Clan-Homes.");
               return;
            }
            this.send(sender, "&aClan-Homes von &e" + clan.name + " &a(&f" + homes.size() + "&a/&f" + this.maxHomes() + "&a):");
            for (HomeData home : homes) {
               this.send(sender, "&8- &e" + home.name + " &7(" + (home.serverId.isEmpty() ? "lokal" : home.serverId) + ")");
            }
         });
         return;
      }

      if (sub.equals("delhome")) {
         if (args.length != 3) {
            this.send(sender, "&7Verwendung: &f/clanadmin delhome <Clan> <Home>");
            return;
         }
         final String clanName = args[1];
         final String homeName = args[2];
         this.async(sender, storage -> {
            Snapshot fresh = storage.loadSnapshot();
            ClanData clan = this.findClanByName(fresh, clanName);
            if (clan == null) {
               return new Res("NO_CLAN", clanName, "");
            }
            HomeData home = fresh.home(clan.key, homeName);
            if (home == null) {
               return new Res("NO_HOME", clan.name, homeName);
            }
            storage.deleteHome(clan.key, home.name);
            this.publishSnapshot(storage.loadSnapshot());
            return new Res("OK", clan.name, home.name);
         }, result -> {
            if (result.status.equals("OK")) {
               this.send(sender, "&aClan-Home &e" + result.b + " &avon Clan &e" + result.a + " &awurde gelöscht.");
            } else if (result.status.equals("NO_CLAN")) {
               this.tell(sender, "messages.clan-gone", "&cDen Clan &e%clan% &cgibt es nicht (mehr).", "clan", result.a);
            } else if (result.status.equals("NO_HOME")) {
               this.send(sender, "&cDer Clan &e" + result.a + " &chat kein Home &e" + result.b + "&c.");
            }
         });
         return;
      }

      // sub == "home" mit <Clan> <Home> -> Admin-Teleport
      Player player = this.requirePlayer(sender);
      if (player == null) {
         return;
      }
      if (args.length != 3) {
         this.send(player, "&7Verwendung: &f/clanadmin home <Clan> <Home>");
         return;
      }
      final String clanName = args[1];
      final String homeName = args[2];
      final UUID id = player.getUniqueId();
      final String localServer = this.resolveServerId();
      final boolean useDb = this.dbSettings != null;
      this.async(player, storage -> {
         Snapshot fresh = storage.loadSnapshot();
         this.publishSnapshot(fresh);
         ClanData clan = this.findClanByName(fresh, clanName);
         if (clan == null) {
            return new Object[] {"NO_CLAN", null};
         }
         HomeData home = fresh.home(clan.key, homeName);
         if (home == null) {
            return new Object[] {"NO_HOME", clan.name};
         }
         if (useDb && !home.serverId.isEmpty() && !localServer.isEmpty() && !home.serverId.equalsIgnoreCase(localServer)) {
            storage.savePendingTeleport(id, clan.key, home.name, home.serverId, System.currentTimeMillis() + PENDING_HOME_TP_TIMEOUT_MILLIS);
            return new Object[] {"REMOTE", home};
         }
         return new Object[] {"LOCAL", home};
      }, outcome -> {
         if (!player.isOnline()) {
            return;
         }
         String status = (String) outcome[0];
         switch (status) {
            case "NO_CLAN":
               this.tell(player, "messages.clan-gone", "&cDen Clan &e%clan% &cgibt es nicht (mehr).", "clan", clanName);
               return;
            case "NO_HOME":
               this.send(player, "&cDer Clan &e" + outcome[1] + " &chat kein Home &e" + homeName + "&c.");
               return;
            case "REMOTE": {
               HomeData home = (HomeData) outcome[1];
               if (this.dispatchServerSwitchCommand(player, home.serverId, home.name)) {
                  this.tell(player, "messages.home-remote", "&eVerbinde dich mit &6%server% &efür das Clan-Home &6%home%&e.", "server", home.serverId, "home", home.name);
               } else {
                  this.deletePendingTeleportAsync(id);
                  this.tell(player, "messages.home-remote-failed", "&cDer Serverwechsel konnte nicht gestartet werden.");
               }
               return;
            }
            case "LOCAL":
               this.teleportToLocalHome(player, (HomeData) outcome[1]);
               return;
            default:
               return;
         }
      });
   }

   public record ClanBankTarget(String clanKey, String clanName, String formattedTag) {
   }

   public ClanBankTarget findClanBankTarget(String input) {
      if (!this.isEnabled() || input == null || input.isBlank()) {
         return null;
      }
      ClanData clan = this.findClanByName(this.snapshot, input.trim());
      if (clan == null) {
         return null;
      }
      return new ClanBankTarget(clan.key, clan.name, this.formatTag(clan));
   }

   public List<String> listAllClanNames() {
      if (!this.isEnabled()) {
         return List.of();
      }
      List<String> names = new ArrayList<>();
      for (ClanData clan : this.snapshot.clans.values()) {
         if (clan != null && clan.name != null && !clan.name.isBlank()) {
            names.add(clan.name);
         }
      }
      names.sort(String.CASE_INSENSITIVE_ORDER);
      return names;
   }

   private ClanData findClanByName(Snapshot current, String input) {
      if (input == null || input.isBlank()) {
         return null;
      }
      ClanData exact = current.clans.get(input.toLowerCase(Locale.ROOT));
      if (exact != null) {
         return exact;
      }
      for (ClanData clan : current.clans.values()) {
         if (clan.name.equalsIgnoreCase(input) || clan.tag.equalsIgnoreCase(input)) {
            return clan;
         }
      }
      return null;
   }

   // ------------------------------------------------------------------ Tab-Completion

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      String name = command.getName().toLowerCase(Locale.ROOT);
      Snapshot current = this.snapshot;
      List<String> options = new ArrayList<>();
      String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);

      if (name.equals("clanadmin")) {
         if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
            return List.of();
         }
         if (args.length == 1) {
            options.addAll(Arrays.asList("disband", "kick", "settag", "setcolor", "tresor", "settings", "chunk", "home", "homes", "delhome", "konto", "upgrade", "subgroup"));
         } else if (args.length == 3 && (args[0].equalsIgnoreCase("upgrade") || args[0].equalsIgnoreCase("upgrades"))) {
            options.addAll(Arrays.asList("info", "set", "add", "reset"));
         } else if (args.length == 4 && (args[0].equalsIgnoreCase("upgrade") || args[0].equalsIgnoreCase("upgrades"))
            && (args[2].equalsIgnoreCase("set") || args[2].equalsIgnoreCase("add"))) {
            options.addAll(Arrays.asList("0", "1", "2", "5", "10"));
         } else if (args.length >= 3 && (args[0].equalsIgnoreCase("konto") || args[0].equalsIgnoreCase("bank"))) {
            options.addAll(completeAdminKontoArgs(args));
         } else if (args.length >= 3 && (args[0].equalsIgnoreCase("subgroup") || args[0].equalsIgnoreCase("subgroups")
            || args[0].equalsIgnoreCase("sub") || args[0].equalsIgnoreCase("untergruppe") || args[0].equalsIgnoreCase("untergruppen"))) {
            ClanData subClan = this.findClanByName(current, args[1]);
            List<String> subNames = new ArrayList<>();
            List<String> memNames = new ArrayList<>();
            List<String> roleNames = new ArrayList<>();
            if (subClan != null) {
               if (this.subgroupManager != null) {
                  for (ClanSubgroupManager.SubgroupData sd : this.subgroupManager.listSubgroups(subClan.key)) {
                     subNames.add(sd.name);
                  }
                  if (args.length >= 4) {
                     ClanSubgroupManager.SubgroupData selected = this.subgroupManager.getSubgroup(subClan.key, args[3]);
                     if (selected != null) {
                        for (ClanSubgroupManager.SubgroupRole r : selected.sortedRoles()) {
                           if (!ClanSubgroupManager.ROLE_OWNER.equals(r.key)) {
                              roleNames.add(r.name);
                           }
                        }
                     }
                  }
               }
               for (MemberData m : current.membersOf(subClan.key)) {
                  memNames.add(m.name);
               }
            }
            options.addAll(completeAdminSubgroupArgs(args, subNames, memNames, roleNames));
         } else if (args.length == 2 && args[0].equalsIgnoreCase("kick")) {
            for (MemberData member : current.members.values()) {
               options.add(member.name);
            }
         } else if (args.length == 2 && (args[0].equalsIgnoreCase("chunk") || args[0].equalsIgnoreCase("chunks"))) {
            options.addAll(Arrays.asList("unclaim", "title", "list"));
            for (ClanData clan : current.clans.values()) {
               options.add(clan.name);
            }
         } else if (args.length == 4 && (args[0].equalsIgnoreCase("chunk") || args[0].equalsIgnoreCase("chunks")) && args[2].equalsIgnoreCase("tp")) {
            ClaimFeature claims = this.plugin.getClaimFeature();
            ClanData tpClan = this.findClanByName(current, args[1]);
            if (claims != null && tpClan != null) {
               int count = claims.countClanChunkRegions(tpClan.key);
               for (int i = 1; i <= Math.min(count, 50); i++) {
                  options.add(Integer.toString(i));
               }
            }
         } else if (args.length == 3 && (args[0].equalsIgnoreCase("chunk") || args[0].equalsIgnoreCase("chunks"))
            && this.findClanByName(current, args[1]) != null) {
            options.addAll(Arrays.asList("claim", "unclaim", "tp", "list", "title"));
         } else if (args.length == 2) {
            for (ClanData clan : current.clans.values()) {
               options.add(clan.name);
            }
         } else if (args.length == 3 && args[0].equalsIgnoreCase("disband")) {
            String senderKey = sender instanceof Player player ? player.getUniqueId().toString() : "console:" + sender.getName();
            PendingAdminDisband pending = this.pendingAdminDisbands.get(senderKey);
            if (pending != null && pending.clanName().equalsIgnoreCase(args[1])
               && pending.expiresAt() > System.currentTimeMillis()) {
               options.add("confirm");
            }
         } else if (args.length == 3 && args[0].equalsIgnoreCase("setcolor")) {
            options.addAll(NAMED_COLORS.keySet());
         } else if (args.length == 3 && args[0].equalsIgnoreCase("tresor")) {
            int maxPages = this.tresorPages();
            for (int p = 1; p <= maxPages; p++) {
               options.add(Integer.toString(p));
            }
         } else if (args.length == 3 && (args[0].equalsIgnoreCase("chunk") || args[0].equalsIgnoreCase("chunks"))) {
            if (args[1].equalsIgnoreCase("title")) {
               options.add("reset");
            } else if (args[1].equalsIgnoreCase("list")) {
               for (ClanData clan : current.clans.values()) {
                  options.add(clan.name);
               }
            }
         } else if (args.length == 3 && (args[0].equalsIgnoreCase("home") || args[0].equalsIgnoreCase("delhome"))) {
            this.triggerAsyncRefresh(2000L);
            ClanData clan = this.findClanByName(current, args[1]);
            if (clan != null) {
               for (HomeData home : current.homesOf(clan.key)) {
                  options.add(home.name);
               }
            }
         }
      } else if (name.equals("clan") && sender instanceof Player player) {
         if (!this.hasFeaturePermission(player, USE_PERMISSION)) {
            return List.of();
         }
         MemberData me = current.members.get(player.getUniqueId());
         if (args.length == 1) {
            options.addAll(Arrays.asList("menu", "create", "invite", "accept", "deny", "join", "leave", "delete", "info", "list", "top", "upgrades", "upgrade", "members", "kick", "setrole", "roles",
               "role", "color", "style", "rename", "settag", "settings", "home", "h", "sethome", "seth", "delhome", "delh", "homes", "chunk", "chunks", "tresor", "konto", "untergruppe", "subgroups", "transfer", "help"));
            PendingDeleteConfirmation pending = this.pendingDeleteConfirmations.get(player.getUniqueId());
            if (me == null || !ClanModel.OWNER.equals(me.roleKey) || pending == null || !pending.clanKey().equals(me.clanKey)
               || (!player.hasPermission(DELETE_CONFIRM_BYPASS_PERMISSION) && pending.expiresAt() <= System.currentTimeMillis())) {
               options.remove("confirm");
            } else {
               options.add("confirm");
            }
         } else if (args.length >= 2 && (args[0].equalsIgnoreCase("untergruppe") || args[0].equalsIgnoreCase("subgroups"))) {
            if (me != null && this.isSubgroupsEnabled()) {
               List<String> subNames = new ArrayList<>();
               List<String> clanMembers = new ArrayList<>();
               List<String> subMembers = new ArrayList<>();
               List<String> allRoles = new ArrayList<>();
               List<String> editableRoles = new ArrayList<>();
               List<String> customRoles = new ArrayList<>();
               for (ClanSubgroupManager.SubgroupData sd : this.subgroupManager.listSubgroups(me.clanKey)) {
                  subNames.add(sd.name);
               }
               for (MemberData md : current.membersOf(me.clanKey)) {
                  clanMembers.add(md.name);
               }
               ClanSubgroupManager.SubgroupData ownSub = this.subgroupManager.findSubgroupOfPlayer(me.clanKey, player.getUniqueId());
               ClanSubgroupManager.SubgroupData targetSub = (args.length >= 3)
                  ? this.subgroupManager.getSubgroup(me.clanKey, args[2])
                  : null;
               if (targetSub == null) {
                  targetSub = ownSub;
               }
               if (targetSub != null) {
                  targetSub.ensureSystemRoles(this.subgroupManager.defaultMemberPermissions());
                  for (UUID mId : targetSub.members) {
                     MemberData md = current.members.get(mId);
                     if (md != null) {
                        subMembers.add(md.name);
                     }
                  }
                  for (ClanSubgroupManager.SubgroupRole r : targetSub.sortedRoles()) {
                     allRoles.add(r.name);
                     if (!ClanSubgroupManager.ROLE_OWNER.equals(r.key)) {
                        editableRoles.add(r.name);
                     }
                     if (!r.system) {
                        customRoles.add(r.name);
                     }
                  }
               }
               options.addAll(completePlayerSubgroupArgs(args, subNames, clanMembers, subMembers, allRoles, editableRoles, customRoles, ownSub != null));
            }
         } else if (args.length == 2) {
            switch (args[0].toLowerCase(Locale.ROOT)) {
               case "invite":
                  for (Player online : Bukkit.getOnlinePlayers()) {
                     if (!current.members.containsKey(online.getUniqueId()) && player.canSee(online)) {
                        options.add(online.getName());
                     }
                  }
                  break;
               case "setrole":
                  if (me != null) {
                     current.membersOf(me.clanKey).stream()
                        .filter(member -> !member.uuid.equals(player.getUniqueId()))
                        .sorted(Comparator.comparing((MemberData member) -> member.name, String.CASE_INSENSITIVE_ORDER))
                        .map(member -> member.name)
                        .forEach(options::add);
                  }
                  break;
               case "kick":
               case "transfer":
                  if (me != null) {
                     for (MemberData member : current.membersOf(me.clanKey)) {
                        if (!member.uuid.equals(player.getUniqueId())) {
                           options.add(member.name);
                        }
                     }
                  }
                  break;
               case "info":
               case "join":
                  for (ClanData clan : current.clans.values()) {
                     options.add(clan.name);
                  }
                  break;
               case "color":
                  options.addAll(NAMED_COLORS.keySet());
                  break;
               case "top":
                  options.addAll(Arrays.asList("upgrades", "konto", "mitglieder", "chunks"));
                  break;
               case "style":
                  options.addAll(Arrays.asList("normal", "bold"));
                  break;
               case "role":
                  options.addAll(Arrays.asList("assign", "set", "create", "delete", "weight", "perm", "info"));
                  if (me != null) {
                     for (MemberData member : current.membersOf(me.clanKey)) {
                        if (!member.uuid.equals(player.getUniqueId())) {
                           options.add(member.name);
                        }
                     }
                  }
                  break;
               case "rolle":
                  if (me != null) {
                     for (MemberData member : current.membersOf(me.clanKey)) {
                        if (!member.uuid.equals(player.getUniqueId())) {
                           options.add(member.name);
                        }
                     }
                  }
                  break;
               case "settings":
                  options.addAll(completeClanSettingsArgs(args));
                  break;
               case "home":
               case "h":
               case "delhome":
               case "delh":
                  this.triggerAsyncRefresh(2000L);
                  if (me != null) {
                     for (HomeData home : current.homesOf(me.clanKey)) {
                        options.add(home.name);
                     }
                  }
                  break;
               case "chunk":
               case "chunks":
                  options.addAll(Arrays.asList("claim", "unclaim", "list", "tp"));
                  break;
               case "tresor": {
                  int maxPages = this.tresorPages();
                  for (int p = 1; p <= maxPages; p++) {
                     options.add(Integer.toString(p));
                  }
                  break;
               }
               case "konto":
               case "bank":
                  options.addAll(Arrays.asList("einzahlen", "auszahlen", "info"));
                  break;
               default:
                  break;
            }
         } else if (args.length == 3) {
            String first = args[0].toLowerCase(Locale.ROOT);
            if ((first.equals("setrole") || first.equals("rolle")) && me != null) {
               for (RoleData role : current.rolesOf(me.clanKey)) {
                  if (!ClanModel.OWNER.equals(role.key)) {
                     options.add(role.name);
                  }
               }
            } else if (first.equals("role") && me != null && (args[1].equalsIgnoreCase("assign") || args[1].equalsIgnoreCase("set") || args[1].equalsIgnoreCase("give"))) {
               for (MemberData member : current.membersOf(me.clanKey)) {
                  if (!member.uuid.equals(player.getUniqueId())) {
                     options.add(member.name);
                  }
               }
            } else if (first.equals("role") && me != null && !args[1].equalsIgnoreCase("create")) {
               for (RoleData role : current.rolesOf(me.clanKey)) {
                  if (!ClanModel.OWNER.equals(role.key) || args[1].equalsIgnoreCase("info")) {
                     options.add(role.name);
                  }
               }
            } else if (first.equals("settings")) {
               options.addAll(completeClanSettingsArgs(args));
            } else if ((first.equals("chunk") || first.equals("chunks")) && args[1].equalsIgnoreCase("tp") && me != null) {
               if (current.can(me, "chunks")) {
                  options.add("set");
               }
               ClaimFeature claims = this.plugin.getClaimFeature();
               if (claims != null) {
                  int count = claims.countClanChunkRegions(me.clanKey);
                  for (int i = 1; i <= Math.min(count, 50); i++) {
                     options.add(Integer.toString(i));
                  }
               }
            } else if ((first.equals("home") || first.equals("h")) && me != null
               && this.hasFeaturePermission(player, CLAN_HOME_MOB_PERMISSION)) {
               options.add("mob");
            } else if ((first.equals("konto") || first.equals("bank"))
               && (args[1].equalsIgnoreCase("einzahlen") || args[1].equalsIgnoreCase("auszahlen"))) {
               options.addAll(Arrays.asList("100", "1000", "10000", "1k", "10k", "100k"));
            }
         } else if (args.length == 4 && args[0].equalsIgnoreCase("role") && args[1].equalsIgnoreCase("perm")) {
            options.addAll(ClanModel.PERMISSIONS);
         } else if (args.length == 4 && args[0].equalsIgnoreCase("role") && me != null
            && (args[1].equalsIgnoreCase("assign") || args[1].equalsIgnoreCase("set") || args[1].equalsIgnoreCase("give"))) {
            for (RoleData role : current.rolesOf(me.clanKey)) {
               if (!ClanModel.OWNER.equals(role.key)) {
                  options.add(role.name);
               }
            }
         } else if (args.length == 5 && args[0].equalsIgnoreCase("role") && args[1].equalsIgnoreCase("perm")) {
            options.addAll(Arrays.asList("on", "off"));
         }
      }

      List<String> result = new ArrayList<>();
      for (String option : options) {
         if (option.toLowerCase(Locale.ROOT).startsWith(prefix)) {
            result.add(option);
         }
      }
      return result;
   }

   // ------------------------------------------------------------------ Hilfsmethoden

   /** Liefert einen Farbcode oder Farbverlauf wie #ff0000:#0000ff normalisiert. */
   static String parseColor(String input) {
      if (input == null) {
         return null;
      }
      String value = input.trim().toLowerCase(Locale.ROOT);
      if (isHexColor(value) || value.matches("&[0-9a-f]")) {
         return value;
      }
      String code = NAMED_COLORS.get(value);
      return code == null ? null : "&" + code;
   }

   static String legacyColor(String stored) {
      if (stored != null && isHexColor(stored)) {
         String first = stored.split(":", 2)[0];
         return legacyHex(first);
      }
      if (stored != null && stored.matches("&[0-9a-fA-F]")) {
         return "§" + Character.toLowerCase(stored.charAt(1));
      }
      return "§d";
   }

   private static boolean isHexColor(String value) {
      return value != null && (value.matches("#[0-9a-fA-F]{6}") || isGradientColor(value));
   }

   private static boolean isGradientColor(String value) {
      return value != null && value.matches("#[0-9a-fA-F]{6}(?::#[0-9a-fA-F]{6}){1,4}");
   }

   private static String legacyHex(String hex) {
      StringBuilder builder = new StringBuilder("§x");
      for (char digit : hex.substring(1).toCharArray()) {
         builder.append('§').append(Character.toLowerCase(digit));
      }
      return builder.toString();
   }

   private static String legacyHex(int rgb) {
      return legacyHex(String.format(Locale.ROOT, "#%06x", rgb & 0xffffff));
   }

   private static int gradientColor(String gradient, int characterIndex, int textLength) {
      String[] stops = gradient.split(":");
      if (stops.length < 2 || textLength <= 1) {
         return Integer.parseInt(stops[0].substring(1), 16);
      }
      double progress = (double) characterIndex / (double) (textLength - 1) * (stops.length - 1);
      int segment = Math.min(stops.length - 2, (int) Math.floor(progress));
      double local = progress - segment;
      int start = Integer.parseInt(stops[segment].substring(1), 16);
      int end = Integer.parseInt(stops[segment + 1].substring(1), 16);
      int red = interpolateChannel(start >> 16 & 0xff, end >> 16 & 0xff, local);
      int green = interpolateChannel(start >> 8 & 0xff, end >> 8 & 0xff, local);
      int blue = interpolateChannel(start & 0xff, end & 0xff, local);
      return red << 16 | green << 8 | blue;
   }

   private static int interpolateChannel(int start, int end, double progress) {
      return (int) Math.round(start + (end - start) * progress);
   }

   private <T> void async(CommandSender sender, StorageTask<T> task, Consumer<T> done) {
      this.async(sender, task, done, null);
   }

   private <T> void async(CommandSender sender, StorageTask<T> task, Consumer<T> done, Runnable onError) {
      final ClanStorage current = this.currentStorage();
      this.worker.execute(() -> {
         final T result;
         try {
            result = task.run(current);
         } catch (Exception exception) {
            if (ResilientJdbc.isTransientConnectionError(exception)) {
               this.plugin.getLogger().warning("Clan-System: Datenbank vorübergehend nicht erreichbar (" + ResilientJdbc.describeCompact(exception) + ").");
            } else {
               this.plugin.getLogger().log(Level.WARNING, "Clan-System: Datenbankzugriff fehlgeschlagen", exception);
            }
            this.sync(() -> {
               if (onError != null) {
                  onError.run();
               }
               this.tell(sender, "messages.db-error", "&cDie Clan-Datenbank ist gerade nicht erreichbar. Es wurde nichts abgebucht. Bitte melde das einem Admin.");
            });
            return;
         }
         this.sync(() -> done.accept(result));
      });
   }

   private void sync(Runnable runnable) {
      try {
         Bukkit.getScheduler().runTask(this.plugin, runnable);
      } catch (RuntimeException exception) {
         // Plugin wird gerade beendet
      }
   }

   // ------------------------------------------------------------------ Chat-Listener

   public static final class ChatListener implements Listener {
      private final ClanFeature feature;

      ChatListener(ClanFeature feature) {
         this.feature = feature;
      }

      @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
      public void onChat(AsyncPlayerChatEvent event) {
         if (!this.feature.isEnabled()) {
            return;
         }
         final Player player = event.getPlayer();
         final String raw = event.getMessage();
         if (raw != null) {
            final String trimmed = raw.trim();
            if (trimmed.equalsIgnoreCase("@clan") || trimmed.toLowerCase(Locale.ROOT).startsWith("@clan ")) {
               event.setCancelled(true);
               final String body = trimmed.length() <= 5 ? "" : trimmed.substring(5).trim();
               this.feature.runSync(() -> this.feature.handleAtClanChat(player, body));
               return;
            }
         }
         final Prompt prompt = this.feature.hasPrompt(player.getUniqueId()) ? this.feature.takePrompt(player.getUniqueId()) : null;
         if (prompt != null) {
            event.setCancelled(true);
            final String text = raw == null ? "" : raw;
            this.feature.runSync(() -> this.feature.handlePrompt(player, text, prompt));
         }
      }
   }
}
