package de.greenattack.system.features;

import com.destroystokyo.paper.profile.PlayerProfile;
import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.features.ParkourEngine.AirStart;
import de.greenattack.system.features.ParkourEngine.BlockPos;
import de.greenattack.system.features.ParkourEngine.Bounds;
import de.greenattack.system.features.ParkourEngine.RankedEntry;
import de.greenattack.system.features.ParkourEngine.ScoreEntry;
import de.greenattack.system.features.ParkourEngine.SortMode;
import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

/**
 * Endlos-Parkour-Feature für GreenAttack-System:
 * - Dynamisch generierte Sprünge (ausschließlich in Luft mit 2 Blöcken Kopffreiheit, 100 % rückstandsfrei)
 * - Live-Actionbar, steigende Schwierigkeit & Farb-Themes, Sound/Partikel-Effekte, Anti-Fly/Teleport-Fairness
 * - Lokale YAML-Speicherung (features/parkour/scores.yml) + optionaler MySQL-/MariaDB-Sync (ResilientJdbc)
 * - 6-Reihen-/parkour top Podium-GUI & saubere Citizens-NPC-Placeholder (%parkour_top_<1-50>_*%)
 */
public final class ParkourFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {

   public static final String USE_PERMISSION = "system.parkour.use";
   public static final String ADMIN_PERMISSION = "system.parkour.admin";
   private static final String START_HOLO_TAG = "greenattack_parkour_holo";
   private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();

   private static final int[] PODIUM_SLOTS = {13, 11, 15, 20, 24};
   private static final int[] PAGE1_LIST_SLOTS = {
      28, 29, 30, 31, 32, 33, 34,
      37, 38, 39, 40, 41, 42, 43
   };
   private static final int[] NEXT_PAGE_SLOTS = {
      10, 11, 12, 13, 14, 15, 16,
      19, 20, 21, 22, 23, 24, 25,
      28, 29, 30, 31, 32, 33, 34,
      37, 38, 39, 40, 41, 42, 43
   };

   private static final class ActiveRun {
      final UUID playerId;
      final String worldName;
      final boolean prevAllowFlight;
      final int initialBest;
      final int fixedDifficultyLevel; // 0 = Normal (Dynamisch 1->10, gewertet), 1..10 = Training (feste Stufe, NICHT gewertet)
      final Location returnLocation;

      boolean isTraining() {
         return this.fixedDifficultyLevel > 0;
      }
      final boolean startedFromPlate;
      long timerStartedAtMs;
      long lastJumpAtMs;
      BlockPos currentBlock;
      boolean currentTemporary;
      BlockPos nextBlock;
      BlockPos previewBlock;
      int score;
      boolean announcedNewRecord;
      boolean internalTeleport;

      ActiveRun(UUID playerId, String worldName, boolean prevAllowFlight,
                int initialBest, int fixedDifficultyLevel, Location returnLocation, boolean startedFromPlate,
                BlockPos currentBlock, boolean currentTemporary, BlockPos nextBlock, BlockPos previewBlock) {
         this.playerId = playerId;
         this.worldName = worldName;
         this.prevAllowFlight = prevAllowFlight;
         this.initialBest = initialBest;
         this.fixedDifficultyLevel = fixedDifficultyLevel;
         this.returnLocation = returnLocation;
         this.startedFromPlate = startedFromPlate;
         this.timerStartedAtMs = 0L;
         this.lastJumpAtMs = 0L;
         this.currentBlock = currentBlock;
         this.currentTemporary = currentTemporary;
         this.nextBlock = nextBlock;
         this.previewBlock = previewBlock;
      }
   }

   private record AreaContext(World world, Bounds bounds) {
   }

   private static final class TopHolder implements InventoryHolder {
      final Map<Integer, Runnable> actions = new HashMap<>();
      Inventory inventory;

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private record DbCfg(String table, int syncSeconds) {
      boolean valid() {
         return table != null && !table.isBlank();
      }
   }

   private final File scoresFile;
   private final NamespacedKey startPlateKey;
   private final Map<UUID, ScoreEntry> scores = new ConcurrentHashMap<>();
   private final Map<UUID, ActiveRun> activeRuns = new ConcurrentHashMap<>();
   private final Map<String, UUID> activeBlockOwners = new ConcurrentHashMap<>();
   private final Set<String> startPlateKeys = ConcurrentHashMap.newKeySet();
   private final Set<UUID> waitingToLeavePlate = ConcurrentHashMap.newKeySet();
   private final Map<UUID, Long> restartCooldowns = new ConcurrentHashMap<>();
   private final Map<UUID, PlayerProfile> profileCache = new ConcurrentHashMap<>();
   private final ExecutorService dbExecutor = Executors.newSingleThreadExecutor(r -> {
      Thread t = new Thread(r, "GreenAttack-Parkour-DB");
      t.setDaemon(true);
      return t;
   });

   private volatile DbCfg dbCfg;
   private volatile boolean dbActive;
   private final Map<String, TextDisplay> startHologramsByKey = new ConcurrentHashMap<>();
   private BukkitTask tickTask;
   private BukkitTask dbSyncTask;
   private BukkitTask hologramWatchdogTask;
   private Object placeholderExpansion;

   public ParkourFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "parkour");
      this.scoresFile = this.featureFile("scores.yml");
      this.startPlateKey = new NamespacedKey(plugin, "parkour_start_plate");
      Bukkit.getPluginManager().registerEvents(this, plugin);
      this.reloadFeature();
   }

   public void reloadFeature() {
      this.reload();
      boolean changed = ConfigDefaults.merge(this.plugin, this.config, "features/parkour/config.yml");
      if (this.config.contains("database")) {
         this.config.set("database", null);
         changed = true;
      }
      if (changed) {
         this.save();
      }

      this.endAllActiveRuns(false);
      this.stopTasks();
      this.removeStartHolograms();
      this.loadStartPlatesFromConfig();

      if (!this.isEnabled()) {
         this.unregisterPlaceholderExpansion();
         return;
      }

      this.loadAllFromYaml();
      this.bindDatabaseAndSync();

      this.tickTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this::tickActiveRuns, 2L, 2L);
      this.hologramWatchdogTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this::ensureStartHolograms, 20L, 60L);
      this.registerPlaceholderExpansion();
   }

   public void onMpbDatabaseReady() {
      if (!this.isEnabled() || !this.plugin.isEnabled()) {
         return;
      }
      Bukkit.getScheduler().runTask(this.plugin, () -> {
         if (this.isEnabled() && this.plugin.isEnabled()) {
            this.bindDatabaseAndSync();
         }
      });
   }

   private void bindDatabaseAndSync() {
      if (this.dbSyncTask != null) {
         this.dbSyncTask.cancel();
         this.dbSyncTask = null;
      }
      this.dbCfg = this.readDbConfig();
      this.dbActive = this.dbCfg != null && this.dbCfg.valid();
      if (this.dbActive) {
         final DbCfg activeDb = this.dbCfg;
         this.dbExecutor.submit(() -> this.loadAllFromDb(activeDb, true));
         long periodTicks = Math.max(5, activeDb.syncSeconds()) * 20L;
         this.dbSyncTask = Bukkit.getScheduler().runTaskTimer(this.plugin, () -> {
            if (this.dbActive && this.dbCfg == activeDb) {
               this.dbExecutor.submit(() -> this.loadAllFromDb(activeDb, false));
            }
         }, periodTicks, periodTicks);
      }
   }

   public void shutdown() {
      this.endAllActiveRuns(false);
      this.stopTasks();
      this.removeStartHolograms();
      this.unregisterPlaceholderExpansion();
      if (!this.dbActive) {
         this.saveAllToYaml();
      }
      this.dbExecutor.shutdown();
      try {
         this.dbExecutor.awaitTermination(3, TimeUnit.SECONDS);
      } catch (InterruptedException ignored) {
         Thread.currentThread().interrupt();
      }
   }

   private void stopTasks() {
      if (this.tickTask != null) {
         this.tickTask.cancel();
         this.tickTask = null;
      }
      if (this.dbSyncTask != null) {
         this.dbSyncTask.cancel();
         this.dbSyncTask = null;
      }
      if (this.hologramWatchdogTask != null) {
         this.hologramWatchdogTask.cancel();
         this.hologramWatchdogTask = null;
      }
   }

   private void registerPlaceholderExpansion() {
      if (this.placeholderExpansion != null) {
         return;
      }
      if (!this.plugin.getConfig().getBoolean("placeholderapi.enabled", true)
         || !Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
         return;
      }
      try {
         Class<?> cls = Class.forName("de.greenattack.system.features.ParkourPlaceholderExpansion", true, ParkourFeature.class.getClassLoader());
         Object exp = cls.getConstructor(ParkourFeature.class).newInstance(this);
         if (Boolean.TRUE.equals(cls.getMethod("register").invoke(exp))) {
            this.placeholderExpansion = exp;
         }
      } catch (Throwable ex) {
         this.plugin.getLogger().warning("Parkour-PlaceholderAPI konnte nicht registriert werden: " + ex.getMessage());
      }
   }

   private void unregisterPlaceholderExpansion() {
      if (this.placeholderExpansion != null) {
         try {
            this.placeholderExpansion.getClass().getMethod("unregister").invoke(this.placeholderExpansion);
         } catch (Throwable ignored) {
         }
         this.placeholderExpansion = null;
      }
   }

   // ------------------------------------------------------------------ PlaceholderAPI

   public String placeholder(UUID playerId, String parameter) {
      if (parameter == null || !this.isEnabled()) {
         return "";
      }
      ParkourEngine.TopPlaceholderQuery topQuery = ParkourEngine.parseTopPlaceholder(parameter);
      if (topQuery != null) {
         List<RankedEntry> ranked = this.getRanked(topQuery.mode());
         return ParkourEngine.resolveTopField(ranked, topQuery.mode(), topQuery.rank(), topQuery.field());
      }
      if (playerId == null) {
         return "";
      }
      String weekId = ParkourEngine.currentWeekId();
      ScoreEntry entry = this.scores.get(playerId);
      switch (parameter.toLowerCase(Locale.ROOT)) {
         case "best":
         case "record":
         case "rekord":
            return ParkourEngine.formatInt(entry == null ? 0 : entry.bestScore());
         case "week_best":
         case "week":
            return ParkourEngine.formatInt(ParkourEngine.effectiveWeekBest(entry, weekId));
         case "current": {
            ActiveRun run = this.activeRuns.get(playerId);
            return ParkourEngine.formatInt(run == null ? 0 : run.score);
         }
         case "total_jumps":
         case "total":
            return ParkourEngine.formatInt(entry == null ? 0L : entry.totalJumps());
         case "best_time":
         case "time":
         case "zeit":
            return (entry == null || entry.bestTimeMs() <= 0L) ? "00:00.0" : ParkourEngine.formatDurationMs(entry.bestTimeMs());
         case "rank": {
            int r = this.getRank(playerId, SortMode.BEST);
            return r > 0 ? Integer.toString(r) : "-";
         }
         default:
            return null;
      }
   }

   // ------------------------------------------------------------------ Startpunkt, Bereich & Hologramm

   private Location getStartLocation() {
      return this.readConfiguredLocation("start");
   }

   private Location getPlateReturnLocation() {
      return this.readConfiguredLocation("plate-return");
   }

   private Location readConfiguredLocation(String path) {
      if (this.config == null) {
         return null;
      }
      String worldName = this.config.getString(path + ".world", "");
      if (worldName == null || worldName.isBlank()) {
         return null;
      }
      World world = Bukkit.getWorld(worldName);
      if (world == null) {
         return null;
      }
      double x = this.config.getDouble(path + ".x", 0.0);
      double y = this.config.getDouble(path + ".y", 64.0);
      double z = this.config.getDouble(path + ".z", 0.0);
      float yaw = (float) this.config.getDouble(path + ".yaw", 0.0);
      float pitch = (float) this.config.getDouble(path + ".pitch", 0.0);
      return new Location(world, x, y, z, yaw, pitch);
   }

   private void savePlateReturnLocation(Location loc) {
      if (loc == null || loc.getWorld() == null) {
         return;
      }
      this.config.set("plate-return.world", loc.getWorld().getName());
      this.config.set("plate-return.x", loc.getX());
      this.config.set("plate-return.y", loc.getY());
      this.config.set("plate-return.z", loc.getZ());
      this.config.set("plate-return.yaw", (double) loc.getYaw());
      this.config.set("plate-return.pitch", (double) loc.getPitch());
      this.save();
   }

   private void clearPlateReturnLocation() {
      this.config.set("plate-return.world", "");
      this.save();
   }

   private Material getStartPlateMaterial() {
      String raw = this.config == null
         ? ParkourEngine.DEFAULT_START_PLATE_MATERIAL
         : this.config.getString("start-plate.material", ParkourEngine.DEFAULT_START_PLATE_MATERIAL);
      String normalized = ParkourEngine.normalizeStartPlateMaterialName(raw);
      Material mat = Material.matchMaterial(normalized);
      if (mat == null || !mat.isBlock() || !mat.isItem()) {
         return Material.POLISHED_BLACKSTONE_PRESSURE_PLATE;
      }
      return mat;
   }

   private boolean isRemovablePlateMaterial(Material mat) {
      if (mat == null) {
         return false;
      }
      return mat == this.getStartPlateMaterial()
         || mat == Material.POLISHED_BLACKSTONE_PRESSURE_PLATE
         || mat == Material.LIGHT_WEIGHTED_PRESSURE_PLATE
         || mat.name().endsWith("_PRESSURE_PLATE");
   }

   private AreaContext resolveAreaContext(Location fallbackOrigin) {
      if (this.config != null && this.config.getBoolean("area.enabled", false)) {
         String w1 = this.config.getString("area.pos1.world", "");
         String w2 = this.config.getString("area.pos2.world", "");
         if (!w1.isBlank() && w1.equalsIgnoreCase(w2)) {
            World world = Bukkit.getWorld(w1);
            if (world != null) {
               int x1 = this.config.getInt("area.pos1.x", 0);
               int y1 = this.config.getInt("area.pos1.y", 64);
               int z1 = this.config.getInt("area.pos1.z", 0);
               int x2 = this.config.getInt("area.pos2.x", 0);
               int y2 = this.config.getInt("area.pos2.y", 64);
               int z2 = this.config.getInt("area.pos2.z", 0);
               return new AreaContext(world, Bounds.normalized(x1, y1, z1, x2, y2, z2));
            }
         }
      }
      Location anchor = this.getStartLocation();
      if (anchor == null) {
         anchor = fallbackOrigin;
      }
      if (anchor == null || anchor.getWorld() == null) {
         return null;
      }
      int radius = Math.max(8, this.config == null ? 35 : this.config.getInt("area.default-radius", 35));
      int minYOff = this.config == null ? 4 : this.config.getInt("area.min-y-offset", 4);
      int maxYOff = this.config == null ? 28 : this.config.getInt("area.max-y-offset", 28);
      World w = anchor.getWorld();
      int minY = Math.max(w.getMinHeight() + 2, anchor.getBlockY() + minYOff);
      int maxY = Math.min(w.getMaxHeight() - 4, anchor.getBlockY() + Math.max(minYOff + 4, maxYOff));
      return new AreaContext(w, Bounds.normalized(
         anchor.getBlockX() - radius, minY, anchor.getBlockZ() - radius,
         anchor.getBlockX() + radius, maxY, anchor.getBlockZ() + radius
      ));
   }

   private void loadStartPlatesFromConfig() {
      this.startPlateKeys.clear();
      if (this.config == null) {
         return;
      }
      for (String raw : this.config.getStringList("start-plates")) {
         if (raw != null && !raw.isBlank()) {
            this.startPlateKeys.add(raw.trim());
         }
      }
   }

   private void saveStartPlatesToConfig() {
      List<String> sorted = new ArrayList<>(this.startPlateKeys);
      sorted.sort(String::compareToIgnoreCase);
      this.config.set("start-plates", sorted);
      this.save();
   }

   private ItemStack createStartPlateItem(int amount) {
      int safeAmt = Math.max(1, Math.min(64, amount));
      ItemStack item = new ItemStack(this.getStartPlateMaterial(), safeAmt);
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.setDisplayName("§6§l✦ Parkour-Start-Druckplatte ✦");
         meta.setLore(List.of(
            "§8§m────────────────────────",
            "§7Platziere diese Druckplatte,",
            "§7um einen Endlos-Parkour-Start zu erstellen.",
            "",
            "§a▸ Betreten öffnet die Schwierigkeits-Auswahl!",
            "§8Rückpunkt (nur Platte): §f/pk setreturn",
            "§8Abbauen (Admin) entfernt den Startpunkt.",
            "§8§m────────────────────────"
         ));
         meta.setEnchantmentGlintOverride(true);
         meta.getPersistentDataContainer().set(this.startPlateKey, PersistentDataType.BYTE, (byte) 1);
         item.setItemMeta(meta);
      }
      return item;
   }

   private boolean isStartPlateItem(ItemStack item) {
      if (item == null || !this.isRemovablePlateMaterial(item.getType())) {
         return false;
      }
      ItemMeta meta = item.getItemMeta();
      return meta != null && meta.getPersistentDataContainer().has(this.startPlateKey, PersistentDataType.BYTE);
   }

   private boolean isRegisteredPlateBlock(Block block) {
      if (block == null) {
         return false;
      }
      return this.startPlateKeys.contains(new BlockPos(block.getX(), block.getY(), block.getZ()).key(block.getWorld().getName()));
   }

   private Location parsePlateKeyLocation(String key) {
      if (key == null || key.isBlank()) {
         return null;
      }
      String[] parts = key.split(":");
      if (parts.length != 4) {
         return null;
      }
      World w = Bukkit.getWorld(parts[0]);
      if (w == null) {
         return null;
      }
      try {
         int x = Integer.parseInt(parts[1]);
         int y = Integer.parseInt(parts[2]);
         int z = Integer.parseInt(parts[3]);
         return new Location(w, x + 0.5, y, z + 0.5);
      } catch (NumberFormatException ex) {
         return null;
      }
   }

   private void spawnStartHolograms() {
      this.removeStartHolograms();
      this.ensureStartHolograms();
   }

   private void ensureStartHolograms() {
      if (!this.isEnabled() || this.config == null || !this.config.getBoolean("start-hologram.enabled", true)) {
         this.removeStartHolograms();
         return;
      }
      double offset = this.config.getDouble("start-hologram.height-offset", 1.75);
      String title = ClanTopRanking.hexGradient("✦ ENDLOS-PARKOUR ✦", true, "#7dff5a", "#46f2da", "#56ccf2");

      Map<String, Location> expectedLocs = new HashMap<>();
      Map<String, String> expectedTexts = new HashMap<>();

      for (String key : new ArrayList<>(this.startPlateKeys)) {
         Location plateLoc = this.parsePlateKeyLocation(key);
         if (plateLoc != null && plateLoc.getWorld() != null) {
            expectedLocs.put(key, plateLoc);
            expectedTexts.put(key, title + "\n§eBetrete die Druckplatte zum Starten!\n§8Befehl: §a/parkour §8| Top: §e/parkour top");
         }
      }

      Location start = this.getStartLocation();
      if (start != null && start.getWorld() != null) {
         String startKey = new BlockPos(start.getBlockX(), start.getBlockY(), start.getBlockZ()).key(start.getWorld().getName());
         if (!expectedLocs.containsKey(startKey)) {
            expectedLocs.put(startKey, start);
            expectedTexts.put(startKey, title + "\n§7Betrete den Start oder nutze §a/parkour\n§8Top-Liste: §e/parkour top");
         }
      }

      // Nicht mehr konfigurierte Hologramme sauber entfernen
      for (String existingKey : new ArrayList<>(this.startHologramsByKey.keySet())) {
         if (!expectedLocs.containsKey(existingKey)) {
            TextDisplay old = this.startHologramsByKey.remove(existingKey);
            if (old != null && old.isValid()) {
               old.remove();
            }
         }
      }

      // Fehlende oder durch Chunk-Unload entfernte Hologramme automatisch neu spawnen (ohne entladene Chunks zu laden)
      for (Map.Entry<String, Location> entry : expectedLocs.entrySet()) {
         String key = entry.getKey();
         Location base = entry.getValue();
         World world = base.getWorld();
         if (world == null || !world.isChunkLoaded(base.getBlockX() >> 4, base.getBlockZ() >> 4)) {
            continue;
         }
         TextDisplay current = this.startHologramsByKey.get(key);
         if (current != null && current.isValid() && !current.isDead()) {
            continue;
         }
         TextDisplay spawned = this.spawnHologramAt(base, offset, expectedTexts.get(key));
         if (spawned != null) {
            this.startHologramsByKey.put(key, spawned);
         }
      }
   }

   @EventHandler
   public void onChunkLoad(ChunkLoadEvent event) {
      if (!this.isEnabled() || this.config == null || !this.config.getBoolean("start-hologram.enabled", true)) {
         return;
      }
      String worldName = event.getWorld().getName();
      int cx = event.getChunk().getX();
      int cz = event.getChunk().getZ();
      boolean matches = false;
      for (String key : this.startPlateKeys) {
         Location loc = this.parsePlateKeyLocation(key);
         if (loc != null && loc.getWorld() != null && loc.getWorld().getName().equals(worldName)
            && (loc.getBlockX() >> 4) == cx && (loc.getBlockZ() >> 4) == cz) {
            matches = true;
            break;
         }
      }
      if (!matches) {
         Location start = this.getStartLocation();
         if (start != null && start.getWorld() != null && start.getWorld().getName().equals(worldName)
            && (start.getBlockX() >> 4) == cx && (start.getBlockZ() >> 4) == cz) {
            matches = true;
         }
      }
      if (matches) {
         Bukkit.getScheduler().runTaskLater(this.plugin, this::ensureStartHolograms, 2L);
      }
   }

   private TextDisplay spawnHologramAt(Location base, double offset, String legacyLines) {
      for (Entity e : base.getWorld().getNearbyEntities(base, 2.5, 4.5, 2.5)) {
         if (e.getScoreboardTags().contains(START_HOLO_TAG)) {
            e.remove();
         }
      }
      Location holoLoc = new Location(base.getWorld(), base.getBlockX() + 0.5, base.getBlockY() + offset, base.getBlockZ() + 0.5);
      try {
         TextDisplay display = (TextDisplay) base.getWorld().spawnEntity(holoLoc, EntityType.TEXT_DISPLAY);
         display.setPersistent(false);
         display.addScoreboardTag(START_HOLO_TAG);
         display.setBillboard(Display.Billboard.CENTER);
         display.setShadowed(true);
         display.setSeeThrough(false);
         display.setLineWidth(300);
         display.setBackgroundColor(Color.fromARGB(130, 12, 16, 26));
         display.text(LEGACY.deserialize(legacyLines));
         return display;
      } catch (Throwable ignored) {
         return null;
      }
   }

   private void removeStartHolograms() {
      for (TextDisplay display : this.startHologramsByKey.values()) {
         if (display != null && display.isValid()) {
            display.remove();
         }
      }
      this.startHologramsByKey.clear();
   }

   // ------------------------------------------------------------------ Endlos-Parkour Lauf-Engine

   public boolean isInParkour(UUID playerId) {
      return playerId != null && this.activeRuns.containsKey(playerId);
   }

   private boolean blockStartIfAlreadyRunning(Player player) {
      if (player == null || ParkourEngine.canStartNewRun(this.activeRuns.containsKey(player.getUniqueId()))) {
         return false;
      }
      if (this.config == null || this.config.getBoolean("gameplay.sounds", true)) {
         player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1.0f);
      }
      this.send(player, "&cDu bist bereits in einem laufenden Parkour! &7Beende ihn zuerst mit &f/parkour leave&7.");
      return true;
   }

   private void startRun(Player player, Location returnLocOverride, int rawFixedDifficultyLevel) {
      this.startRun(player, returnLocOverride, rawFixedDifficultyLevel, false);
   }

   private void startRun(Player player, Location returnLocOverride, int rawFixedDifficultyLevel, boolean startedFromPlate) {
      if (player == null || !player.isOnline()) {
         return;
      }
      if (this.blockStartIfAlreadyRunning(player)) {
         return;
      }
      int fixedLevel = (rawFixedDifficultyLevel >= 1 && rawFixedDifficultyLevel <= ParkourEngine.MAX_DIFFICULTY_LEVEL)
         ? rawFixedDifficultyLevel : 0;

      boolean hasCustomArea = this.config != null && this.config.getBoolean("area.enabled", false);
      Location configuredStart = this.getStartLocation();
      if (!hasCustomArea && configuredStart == null && this.startPlateKeys.isEmpty()) {
         this.send(player, "&cDer Parkour-Luftbereich ist noch nicht eingerichtet! &8(Admin: &f/parkouradmin setarea pos1 &8& &fpos2&8)");
         return;
      }

      AreaContext area = this.resolveAreaContext(player.getLocation());
      if (area == null || area.world() == null) {
         this.send(player, "&cDie Parkour-Welt ist derzeit nicht geladen! Prüfe &f/parkouradmin info&c.");
         return;
      }

      World world = area.world();
      UUID selfId = player.getUniqueId();
      // Bevorzugt weit weg (min. 6 Blöcke) von aktiven Blöcken anderer Spieler starten, damit sich Bahnen nie vermischen!
      AirStart airStart = ParkourEngine.pickAirStart(
         area.bounds(), fixedLevel, pos -> this.isFreeWithHeadroomFor(world, pos, selfId, 6.0), ThreadLocalRandom.current()
      );
      if (airStart == null) {
         airStart = ParkourEngine.pickAirStart(
            area.bounds(), fixedLevel, pos -> this.isFreeWithHeadroomFor(world, pos, selfId, 4.8), ThreadLocalRandom.current()
         );
      }
      if (airStart == null) {
         this.send(player, "&cIm Parkour-Luftbereich wurde kein freier Platz gefunden! Prüfe &f/parkouradmin setarea&c.");
         return;
      }

      boolean prevFly = player.getAllowFlight();
      if (this.isFlyBlockedInParkour()) {
         this.enforceNoFlight(player);
      } else if (player.isGliding()) {
         player.setGliding(false);
      }

      BlockPos startBlock = airStart.startBlock();
      BlockPos firstJump = airStart.firstJump();
      this.placeSpecificParkourBlock(world, startBlock, Material.GOLD_BLOCK, selfId);
      this.placeParkourBlock(world, firstJump, 1, fixedLevel, selfId);

      // Zweiten Sprungblock direkt als 2-Blöcke-Vorschau vorausplanen (nie vor der Nase & mit Abstand zu anderen Spielern!)
      BlockPos secondJump = ParkourEngine.pickNextJump(
         firstJump, startBlock, 1, fixedLevel, area.bounds(), pos -> this.isFreeWithHeadroomFor(world, pos, selfId, 6.0), ThreadLocalRandom.current()
      );
      if (secondJump == null) {
         secondJump = ParkourEngine.pickNextJump(
            firstJump, startBlock, 1, fixedLevel, area.bounds(), pos -> this.isFreeWithHeadroomFor(world, pos, selfId, 4.8), ThreadLocalRandom.current()
         );
      }
      if (secondJump != null) {
         this.placeParkourBlock(world, secondJump, 2, fixedLevel, selfId);
      }

      Location returnLoc = returnLocOverride != null ? returnLocOverride.clone() : player.getLocation().clone();

      int bestBefore = this.getBestScore(player.getUniqueId());
      ActiveRun run = new ActiveRun(
         player.getUniqueId(), world.getName(), prevFly, bestBefore, fixedLevel,
         returnLoc, startedFromPlate, startBlock, true, firstJump, secondJump
      );
      this.activeRuns.put(player.getUniqueId(), run);

      Location tp = new Location(world, startBlock.x() + 0.5, startBlock.y() + 1.0, startBlock.z() + 0.5);
      double dx = (firstJump.x() + 0.5) - tp.getX();
      double dz = (firstJump.z() + 0.5) - tp.getZ();
      float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
      tp.setYaw(yaw);
      tp.setPitch(10.0f);
      run.internalTeleport = true;
      player.setFallDistance(0.0f);
      player.teleport(tp);
      run.internalTeleport = false;
      if (this.isFlyBlockedInParkour()) {
         this.enforceNoFlight(player);
         this.plugin.getServer().getScheduler().runTask(this.plugin, () -> {
            if (player.isOnline() && this.isFlyBlockedFor(player)) {
               this.enforceNoFlight(player);
            }
         });
      }

      if (this.config.getBoolean("gameplay.sounds", true)) {
         player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.2f);
      }
      if (this.config.getBoolean("gameplay.particles", true)) {
         player.spawnParticle(Particle.HAPPY_VILLAGER, new Location(world, firstJump.x() + 0.5, firstJump.y() + 1.15, firstJump.z() + 0.5), 8, 0.25, 0.15, 0.25, 0.0);
      }
      ParkourEngine.DifficultyTier startTier = ParkourEngine.resolveTier(0, fixedLevel);
      if (run.isTraining()) {
         this.sendActionBar(player, "§b§l✦ TRAINING GESTARTET! §8| " + startTier.colorCode() + "Stufe " + fixedLevel + "/10 §8(§7nicht gewertet§8)");
         this.send(player, "&bParkour-Training gestartet! &8[" + startTier.colorCode() + "Stufe " + fixedLevel + "/10 ("
            + startTier.name() + ") &8| &7Übungsmodus – nicht gewertet&8] &7/parkour leave zum Beenden.");
      } else {
         this.sendActionBar(player, "§a§l✦ PARKOUR GESTARTET! §8| §7Rekord: §e" + ParkourEngine.formatInt(bestBefore));
         this.send(player, "&aNormaler Parkour gestartet! &8[&aDynamisch (Stufe 1 → 10)&8] &7Timer startet bei Sprung 1 – &f/parkour leave &7zum Beenden.");
      }
   }

   private void advanceJump(Player player, ActiveRun run, boolean skippedToPreview) {
      World world = Bukkit.getWorld(run.worldName);
      if (world == null) {
         this.endRun(player, false, false, null);
         return;
      }

      // Vorherigen temporären Block (inkl. Luft-Startblock!) sofort rückstandsfrei entfernen
      if (run.currentTemporary && run.currentBlock != null) {
         this.clearParkourBlock(world, run.currentBlock);
      }

      int prevTierLevel = ParkourEngine.resolveTier(run.score, run.fixedDifficultyLevel).level();
      if (skippedToPreview && run.previewBlock != null) {
         if (run.nextBlock != null) {
            this.clearParkourBlock(world, run.nextBlock);
         }
         run.currentBlock = run.previewBlock;
         run.nextBlock = null;
         run.previewBlock = null;
         run.currentTemporary = true;
         run.score++;
      } else {
         run.currentBlock = run.nextBlock;
         run.nextBlock = run.previewBlock;
         run.previewBlock = null;
         run.currentTemporary = true;
         run.score++;
      }
      long jumpNow = System.currentTimeMillis();
      if (run.timerStartedAtMs == 0L) {
         run.timerStartedAtMs = jumpNow;
      }
      run.lastJumpAtMs = jumpNow;
      if (!run.isTraining()) {
         QuestFeature quests = this.plugin.getQuestFeature();
         if (quests != null) {
            quests.recordProgress(player, QuestEngine.QuestType.PARKOUR_JUMPS, 1L);
         }
      }

      AreaContext area = this.resolveAreaContext(run.returnLocation);
      Bounds bounds = (area != null && area.world().equals(world))
         ? area.bounds()
         : Bounds.normalized(
            run.currentBlock.x() - 30, Math.max(world.getMinHeight() + 2, run.currentBlock.y() - 5), run.currentBlock.z() - 30,
            run.currentBlock.x() + 30, Math.min(world.getMaxHeight() - 4, run.currentBlock.y() + 25), run.currentBlock.z() + 30);

      // 1. Nächsten Zielblock sicherstellen (falls nicht bereits aus Vorschau aufgerückt)
      UUID selfId = player.getUniqueId();
      if (run.nextBlock == null) {
         BlockPos next = ParkourEngine.pickNextJump(run.currentBlock, null, run.score, run.fixedDifficultyLevel, bounds, pos -> this.isFreeWithHeadroomFor(world, pos, selfId, 6.0), ThreadLocalRandom.current());
         if (next == null) {
            next = ParkourEngine.pickNextJump(run.currentBlock, null, run.score, run.fixedDifficultyLevel, bounds, pos -> this.isFreeWithHeadroomFor(world, pos, selfId, 4.8), ThreadLocalRandom.current());
         }
         if (next == null) {
            this.endRun(player, true, true, "&eKein weiterer freier Block im Bereich – starker Lauf!");
            return;
         }
         run.nextBlock = next;
         this.placeParkourBlock(world, next, run.score + 1, run.fixedDifficultyLevel, selfId);
      }

      // 2. Übernächsten Vorschau-Block (2 Blöcke voraus) sicher mit Abstand zu currentBlock & anderen Spielern spawnen
      BlockPos nextPreview = ParkourEngine.pickNextJump(run.nextBlock, run.currentBlock, run.score + 1, run.fixedDifficultyLevel, bounds, pos -> this.isFreeWithHeadroomFor(world, pos, selfId, 6.0), ThreadLocalRandom.current());
      if (nextPreview == null) {
         nextPreview = ParkourEngine.pickNextJump(run.nextBlock, run.currentBlock, run.score + 1, run.fixedDifficultyLevel, bounds, pos -> this.isFreeWithHeadroomFor(world, pos, selfId, 4.8), ThreadLocalRandom.current());
      }
      if (nextPreview != null) {
         run.previewBlock = nextPreview;
         this.placeParkourBlock(world, nextPreview, run.score + 2, run.fixedDifficultyLevel, selfId);
      }

      ParkourEngine.DifficultyTier newTier = ParkourEngine.resolveTier(run.score, run.fixedDifficultyLevel);
      boolean tierUp = !run.isTraining() && newTier.level() > prevTierLevel;
      boolean isNewBest = !run.isTraining() && run.score > run.initialBest;
      if (this.config.getBoolean("gameplay.sounds", true)) {
         float pitch = Math.min(2.0f, 0.7f + (run.score % 12) * 0.1f);
         player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.75f, pitch);
         if (tierUp) {
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.75f, 1.0f + newTier.level() * 0.08f);
         }
      }
      if (this.config.getBoolean("gameplay.particles", true)) {
         Location nextCenter = new Location(world, run.nextBlock.x() + 0.5, run.nextBlock.y() + 1.15, run.nextBlock.z() + 0.5);
         player.spawnParticle(Particle.HAPPY_VILLAGER, nextCenter, 6, 0.25, 0.15, 0.25, 0.0);
         if (tierUp) {
            player.spawnParticle(Particle.END_ROD, player.getLocation().clone().add(0, 1.0, 0), 16, 0.45, 0.45, 0.45, 0.05);
         }
      }
      if (tierUp) {
         this.send(player, "&a&l⬆ STUFE " + newTier.level() + "/" + ParkourEngine.MAX_DIFFICULTY_LEVEL
            + " ERREICHT! &8» " + newTier.colorCode() + newTier.name());
      }

      if (isNewBest && !run.announcedNewRecord && run.initialBest > 0) {
         run.announcedNewRecord = true;
         if (this.config.getBoolean("gameplay.sounds", true)) {
            player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.85f, 1.15f);
         }
         this.send(player, "&6&l★ NEUER PERSÖNLICHER REKORD! &e" + run.score + " Sprünge &8(alt: " + run.initialBest + ")");
      }

      this.updateRunActionBar(player, run);
   }

   private void endRun(Player player, boolean teleportToStart, boolean announceSummary, String customNotice) {
      if (player == null) {
         return;
      }
      ActiveRun run = this.activeRuns.remove(player.getUniqueId());
      if (run == null) {
         return;
      }

      World world = Bukkit.getWorld(run.worldName);
      if (world != null) {
         this.clearRunBlocks(world, run);
      }

      if (player.isOnline()) {
         if (this.config.getBoolean("gameplay.block-fly", true) && run.prevAllowFlight) {
            player.setAllowFlight(true);
         }
         player.setFallDistance(0.0f);
      }

      long durationMs = (run.score > 0 && run.timerStartedAtMs > 0L)
         ? Math.max(100L, run.lastJumpAtMs - run.timerStartedAtMs) : 0L;
      boolean beatRecord = false;
      if (!run.isTraining() && run.score > 0) {
         beatRecord = this.recordCompletedRun(player.getUniqueId(), player.getName(), run.score, durationMs);
      }

      long cooldownMs = Math.max(300L, this.config == null ? 1500L : this.config.getLong("gameplay.restart-cooldown-ms", 1500L));
      this.restartCooldowns.put(player.getUniqueId(), System.currentTimeMillis() + cooldownMs);

      if (teleportToStart && player.isOnline()) {
         Location returnLoc = ParkourEngine.resolveReturnLocation(
            run.startedFromPlate,
            this.getPlateReturnLocation(),
            run.returnLocation
         );
         if (returnLoc == null) {
            returnLoc = this.getStartLocation();
         }
         if (returnLoc != null && returnLoc.getWorld() != null) {
            player.setFallDistance(0.0f);
            player.teleport(returnLoc);
            if (this.isRegisteredPlateBlock(returnLoc.getBlock())) {
               this.waitingToLeavePlate.add(player.getUniqueId());
            } else {
               this.waitingToLeavePlate.remove(player.getUniqueId());
            }
         }
      }

      if (announceSummary && player.isOnline()) {
         if (customNotice != null && !customNotice.isBlank()) {
            this.send(player, customNotice);
         }
         if (run.isTraining()) {
            ParkourEngine.DifficultyTier trainTier = ParkourEngine.resolveTier(run.score, run.fixedDifficultyLevel);
            if (this.config.getBoolean("gameplay.sounds", true)) {
               player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.65f, 1.0f);
            }
            this.send(player, "&bTraining beendet! &7Sprünge: &f" + run.score + " &8| &7Stufe: " + trainTier.colorCode()
               + run.fixedDifficultyLevel + "/" + ParkourEngine.MAX_DIFFICULTY_LEVEL
               + " &8| &7Zeit: &b" + ParkourEngine.formatDurationMs(durationMs) + " &8(&7Übungsmodus – nicht gewertet&8)");
         } else {
            int best = this.getBestScore(player.getUniqueId());
            if (beatRecord) {
               if (this.config.getBoolean("gameplay.sounds", true)) {
                  player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.1f);
               }
               this.send(player, "&6&l★ NEUER REKORD! &e" + run.score + " Sprünge &8| &7Zeit: &b"
                  + ParkourEngine.formatDurationMs(durationMs));
            } else {
               if (this.config.getBoolean("gameplay.sounds", true)) {
                  player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.65f, 1.0f);
               }
               this.send(player, "&cParkour beendet! &7Sprünge: &f" + run.score + " &8| &7Dein Rekord: &e" + best
                  + " &8| &7Zeit: &b" + ParkourEngine.formatDurationMs(durationMs));
            }
         }
         this.sendActionBar(player, "");
      }
   }

   private void endAllActiveRuns(boolean notify) {
      for (UUID id : new ArrayList<>(this.activeRuns.keySet())) {
         Player p = Bukkit.getPlayer(id);
         if (p != null) {
            this.endRun(p, false, notify, null);
         } else {
            ActiveRun run = this.activeRuns.remove(id);
            if (run != null) {
               World w = Bukkit.getWorld(run.worldName);
               if (w != null) {
                  this.clearRunBlocks(w, run);
               }
            }
         }
      }
      this.activeBlockOwners.clear();
   }

   private void tickActiveRuns() {
      if (this.activeRuns.isEmpty()) {
         return;
      }
      this.expelIntrudersFromParkourBlocks();
      double fallThreshold = this.config == null ? 3.5 : Math.max(1.5, this.config.getDouble("gameplay.fall-threshold", 3.5));
      for (Map.Entry<UUID, ActiveRun> e : new ArrayList<>(this.activeRuns.entrySet())) {
         Player p = Bukkit.getPlayer(e.getKey());
         ActiveRun run = e.getValue();
         if (p == null || !p.isOnline()) {
            this.activeRuns.remove(e.getKey());
            World w = Bukkit.getWorld(run.worldName);
            if (w != null) {
               this.clearRunBlocks(w, run);
            }
            continue;
         }
         if (!p.getWorld().getName().equals(run.worldName)) {
            this.endRun(p, false, false, null);
            continue;
         }
         if (this.isFlyBlockedInParkour() && (p.isFlying() || p.getAllowFlight())) {
            this.enforceNoFlight(p);
         }
         if (this.isStandingOn(p, p.getLocation(), run.nextBlock)) {
            this.advanceJump(p, run, false);
            continue;
         }
         if (run.previewBlock != null && this.isStandingOn(p, p.getLocation(), run.previewBlock)) {
            this.advanceJump(p, run, true);
            continue;
         }
         if (p.getLocation().getY() < run.currentBlock.y() - fallThreshold) {
            this.endRun(p, true, true, null);
            continue;
         }
         this.updateRunActionBar(p, run);
      }
   }

   private void updateRunActionBar(Player player, ActiveRun run) {
      long elapsed = run.timerStartedAtMs > 0L ? (System.currentTimeMillis() - run.timerStartedAtMs) : 0L;
      ParkourEngine.DifficultyTier tier = ParkourEngine.resolveTier(run.score, run.fixedDifficultyLevel);
      String tierLabel = tier.colorCode() + "Stufe " + tier.level() + "/" + ParkourEngine.MAX_DIFFICULTY_LEVEL;
      if (run.isTraining()) {
         this.sendActionBar(player, "§b§lTRAINING §8| §aSprünge: §f§l" + run.score + " §8| " + tierLabel
            + " §8| §b" + ParkourEngine.formatDurationMs(elapsed));
         return;
      }
      int displayedBest = Math.max(run.initialBest, run.score);
      String msg = (run.score > run.initialBest && run.score > 0)
         ? "§6§l★ REKORD! §e" + run.score + " §8| " + tierLabel + " §8| §b" + ParkourEngine.formatDurationMs(elapsed)
         : "§a✦ Sprünge: §f§l" + run.score + " §8| " + tierLabel + " §8| §eRekord: §f" + displayedBest + " §8| §b" + ParkourEngine.formatDurationMs(elapsed);
      this.sendActionBar(player, msg);
   }

   private void sendActionBar(Player player, String legacyText) {
      try {
         player.sendActionBar(LEGACY.deserialize(legacyText == null ? "" : legacyText));
      } catch (Throwable ignored) {
      }
   }

   private boolean isFreeWithHeadroomFor(World world, BlockPos pos, UUID selfId, double minDistFromOthers) {
      if (world == null || pos == null) {
         return false;
      }
      String worldName = world.getName();
      if (this.activeBlockOwners.containsKey(pos.key(worldName))) {
         return false;
      }
      // Abstand zu allen aktiven Blöcken anderer Spieler erzwingen, damit sich Parcours nie vermischen!
      if (minDistFromOthers > 0.0 && this.isTooCloseToOtherPlayerRun(worldName, pos, selfId, minDistFromOthers)) {
         return false;
      }
      Block base = world.getBlockAt(pos.x(), pos.y(), pos.z());
      if (!base.getType().isAir()) {
         return false;
      }
      Block head1 = world.getBlockAt(pos.x(), pos.y() + 1, pos.z());
      Block head2 = world.getBlockAt(pos.x(), pos.y() + 2, pos.z());
      return head1.getType().isAir() && head2.getType().isAir();
   }

   private boolean isTooCloseToOtherPlayerRun(String worldName, BlockPos candidate, UUID selfId, double minHorizDist) {
      double minSq = minHorizDist * minHorizDist;
      for (ActiveRun other : this.activeRuns.values()) {
         if (other == null || other.playerId.equals(selfId) || !worldName.equals(other.worldName)) {
            continue;
         }
         if (isWithinHorizontalRadius(candidate, other.currentBlock, minSq)
            || isWithinHorizontalRadius(candidate, other.nextBlock, minSq)
            || isWithinHorizontalRadius(candidate, other.previewBlock, minSq)) {
            return true;
         }
      }
      return false;
   }

   private static boolean isWithinHorizontalRadius(BlockPos a, BlockPos b, double minDistSq) {
      if (a == null || b == null) {
         return false;
      }
      if (Math.abs(a.y() - b.y()) > 5) {
         return false;
      }
      double dx = a.x() - b.x();
      double dz = a.z() - b.z();
      return (dx * dx + dz * dz) < minDistSq;
   }

   private void placeParkourBlock(World world, BlockPos pos, int jumpNum, int fixedDifficultyLevel, UUID ownerId) {
      String matName = ParkourEngine.pickBlockMaterialName(jumpNum, fixedDifficultyLevel, ThreadLocalRandom.current());
      Material mat = Material.matchMaterial(matName);
      if (mat == null || !mat.isBlock()) {
         mat = Material.LIME_CONCRETE;
      }
      this.placeSpecificParkourBlock(world, pos, mat, ownerId);
   }

   private void placeSpecificParkourBlock(World world, BlockPos pos, Material mat, UUID ownerId) {
      Block b = world.getBlockAt(pos.x(), pos.y(), pos.z());
      b.setType(mat, false);
      this.activeBlockOwners.put(pos.key(world.getName()), ownerId);
   }

   private void clearRunBlocks(World world, ActiveRun run) {
      if (world == null || run == null) {
         return;
      }
      if (run.currentTemporary && run.currentBlock != null) {
         this.clearParkourBlock(world, run.currentBlock);
      }
      if (run.nextBlock != null) {
         this.clearParkourBlock(world, run.nextBlock);
      }
      if (run.previewBlock != null) {
         this.clearParkourBlock(world, run.previewBlock);
      }
   }

   private void clearParkourBlock(World world, BlockPos pos) {
      String key = pos.key(world.getName());
      if (this.activeBlockOwners.remove(key) != null) {
         world.getBlockAt(pos.x(), pos.y(), pos.z()).setType(Material.AIR, false);
      }
   }

   private boolean isStandingOn(Player player, Location loc, BlockPos target) {
      if (player == null || loc == null || target == null) {
         return false;
      }
      double x = loc.getX();
      double y = loc.getY();
      double z = loc.getZ();
      // Spieler-Hitbox hat exakt 0.30 Breite; Block-Oberkante liegt exakt auf target.y() + 1.0
      if (x < target.x() - 0.30 || x > target.x() + 1.30
         || z < target.z() - 0.30 || z > target.z() + 1.30) {
         return false;
      }
      double dy = y - (target.y() + 1.0);
      if (dy < -0.04 || dy > 0.08) {
         return false;
      }
      // Nicht zählen während der Spieler noch nach oben springt (erst beim echten Aufsetzen auf dem Block!)
      if (player.getVelocity().getY() > 0.08) {
         return false;
      }
      return player.isOnGround() || Math.abs(dy) <= 0.03;
   }

   // ------------------------------------------------------------------ Events (Movement, Fairness, Block-Schutz)

   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onMove(PlayerMoveEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player player = event.getPlayer();
      Location to = event.getTo();
      if (to == null) {
         return;
      }

      // Fremde Spieler dürfen niemals auf oder durch aktive Parkour-Blöcke anderer Spieler laufen
      if (this.isIntrudingOnForeignParkourBlock(player.getUniqueId(), to)) {
         Location safeBelow = this.findSafeLocationBelow(to);
         if (safeBelow != null) {
            event.setTo(safeBelow);
            player.setFallDistance(0.0f);
            this.send(player, "&eFremde Parkour-Blöcke sind geschützt – du wurdest sicher nach unten teleportiert.");
         }
         return;
      }

      ActiveRun run = this.activeRuns.get(player.getUniqueId());
      if (run != null) {
         if (this.isStandingOn(player, to, run.nextBlock)) {
            this.advanceJump(player, run, false);
         } else if (run.previewBlock != null && this.isStandingOn(player, to, run.previewBlock)) {
            this.advanceJump(player, run, true);
         } else {
            double fallThreshold = this.config == null ? 3.5 : Math.max(1.5, this.config.getDouble("gameplay.fall-threshold", 3.5));
            if (to.getY() < run.currentBlock.y() - fallThreshold) {
               this.endRun(player, true, true, null);
            }
         }
         return;
      }

      // Prüfen ob Spieler noch auf Druckplatte/Startpunkt steht nach Rückkehr
      Block feetBlock = to.getBlock();
      boolean onPlate = this.isRegisteredPlateBlock(feetBlock);
      Location start = this.getStartLocation();
      boolean onStartPoint = start != null && start.getWorld().equals(to.getWorld())
         && to.getBlockX() == start.getBlockX()
         && Math.abs(to.getY() - start.getY()) <= 0.6
         && to.getBlockZ() == start.getBlockZ();

      if (!onPlate && !onStartPoint) {
         this.waitingToLeavePlate.remove(player.getUniqueId());
         return;
      }
      if (this.waitingToLeavePlate.contains(player.getUniqueId())) {
         return;
      }

      // Automatische Schwierigkeits-Auswahl (identisch zu /pk start) beim Betreten einer Start-Druckplatte
      if ((onPlate || (this.config != null && this.config.getBoolean("start-hologram.step-to-start", true) && onStartPoint))) {
         this.triggerPlateDifficultyGui(player, to);
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onCreatureSpawnNearParkour(org.bukkit.event.entity.CreatureSpawnEvent event) {
      if (!this.isEnabled() || this.activeRuns.isEmpty()) {
         return;
      }
      Location loc = event.getLocation();
      if (loc.getWorld() == null) {
         return;
      }
      if (this.isNearAnyActiveParkourBlock(loc.getWorld().getName(), loc, 4.0)) {
         event.setCancelled(true);
      }
   }

   private boolean isNearAnyActiveParkourBlock(String worldName, Location loc, double horizRadius) {
      if (worldName == null || loc == null) {
         return false;
      }
      double rSq = horizRadius * horizRadius;
      for (ActiveRun run : this.activeRuns.values()) {
         if (run == null || !worldName.equals(run.worldName)) {
            continue;
         }
         if (isNearBlock(loc, run.currentBlock, rSq, 3.0)
            || isNearBlock(loc, run.nextBlock, rSq, 3.0)
            || isNearBlock(loc, run.previewBlock, rSq, 3.0)) {
            return true;
         }
      }
      return false;
   }

   private static boolean isNearBlock(Location loc, BlockPos pos, double horizSq, double maxDy) {
      if (loc == null || pos == null) {
         return false;
      }
      double dx = loc.getX() - (pos.x() + 0.5);
      double dz = loc.getZ() - (pos.z() + 0.5);
      double dy = Math.abs(loc.getY() - (pos.y() + 1.0));
      return (dx * dx + dz * dz) <= horizSq && dy <= maxDy;
   }

   private boolean isIntrudingOnForeignParkourBlock(UUID playerId, Location loc) {
      if (this.activeBlockOwners.isEmpty() || loc == null || loc.getWorld() == null) {
         return false;
      }
      String worldName = loc.getWorld().getName();
      int bx = loc.getBlockX();
      int by = loc.getBlockY();
      int bz = loc.getBlockZ();
      // Prüft Block direkt unter den Füßen, auf Fußhöhe und Kopfhöhe sowie 1-Block-Umgebung
      for (int dx = -1; dx <= 1; dx++) {
         for (int dz = -1; dz <= 1; dz++) {
            for (int dy = -1; dy <= 1; dy++) {
               BlockPos p = new BlockPos(bx + dx, by + dy, bz + dz);
               UUID owner = this.activeBlockOwners.get(p.key(worldName));
               if (owner != null && !owner.equals(playerId)) {
                  double distX = Math.abs(loc.getX() - (p.x() + 0.5));
                  double distZ = Math.abs(loc.getZ() - (p.z() + 0.5));
                  double yRel = loc.getY() - p.y();
                  if (distX <= 1.05 && distZ <= 1.05 && yRel >= -0.3 && yRel <= 2.2) {
                     return true;
                  }
               }
            }
         }
      }
      return false;
   }

   private void expelIntrudersFromParkourBlocks() {
      if (this.activeBlockOwners.isEmpty()) {
         return;
      }
      for (ActiveRun run : new ArrayList<>(this.activeRuns.values())) {
         if (run == null) {
            continue;
         }
         World world = Bukkit.getWorld(run.worldName);
         if (world == null) {
            continue;
         }
         for (BlockPos pos : new BlockPos[] {run.currentBlock, run.nextBlock, run.previewBlock}) {
            if (pos == null) {
               continue;
            }
            Location center = new Location(world, pos.x() + 0.5, pos.y() + 1.2, pos.z() + 0.5);
            for (Entity entity : world.getNearbyEntities(center, 1.35, 1.8, 1.35)) {
               if (entity instanceof Player other) {
                  if (other.getUniqueId().equals(run.playerId) || other.getGameMode() == GameMode.SPECTATOR) {
                     continue;
                  }
                  if (this.activeRuns.containsKey(other.getUniqueId())) {
                     continue;
                  }
                  Location safeBelow = this.findSafeLocationBelow(other.getLocation());
                  if (safeBelow != null) {
                     other.teleport(safeBelow);
                     other.setFallDistance(0.0f);
                     this.send(other, "&eFremde Parkour-Blöcke sind geschützt – du wurdest sicher nach unten teleportiert.");
                  }
               } else if (entity instanceof org.bukkit.entity.LivingEntity living
                  && !(entity instanceof org.bukkit.entity.ArmorStand)) {
                  Location safeBelow = this.findSafeLocationBelow(living.getLocation());
                  if (safeBelow != null) {
                     living.teleport(safeBelow);
                     living.setFallDistance(0.0f);
                  } else {
                     living.remove();
                  }
               }
            }
         }
      }
   }

   private Location findSafeLocationBelow(Location from) {
      if (from == null || from.getWorld() == null) {
         return null;
      }
      World world = from.getWorld();
      int bx = from.getBlockX();
      int bz = from.getBlockZ();
      int minY = world.getMinHeight();
      String worldName = world.getName();
      for (int y = from.getBlockY() - 2; y >= minY; y--) {
         Block ground = world.getBlockAt(bx, y, bz);
         if (ground.getType().isSolid() && !this.activeBlockOwners.containsKey(new BlockPos(bx, y, bz).key(worldName))) {
            Block head1 = world.getBlockAt(bx, y + 1, bz);
            Block head2 = world.getBlockAt(bx, y + 2, bz);
            if (!head1.getType().isSolid() && !head2.getType().isSolid()) {
               return new Location(world, bx + 0.5, y + 1.0, bz + 0.5, from.getYaw(), from.getPitch());
            }
         }
      }
      Location plateRet = this.getPlateReturnLocation();
      if (plateRet != null && plateRet.getWorld() != null) {
         return plateRet.clone();
      }
      return world.getSpawnLocation().clone();
   }

   private void triggerPlateDifficultyGui(Player player, Location plateStepLoc) {
      if (!this.isEnabled() || player == null || !player.isOnline()) {
         return;
      }
      UUID id = player.getUniqueId();
      if (this.activeRuns.containsKey(id)
         || this.waitingToLeavePlate.contains(id)
         || !this.hasFeaturePermission(player, USE_PERMISSION)
         || player.getGameMode() == GameMode.SPECTATOR) {
         return;
      }
      if (player.getOpenInventory().getTopInventory().getHolder() instanceof TopHolder) {
         return;
      }
      long now = System.currentTimeMillis();
      long until = this.restartCooldowns.getOrDefault(id, 0L);
      if (now < until) {
         return;
      }
      this.waitingToLeavePlate.add(id);
      if (this.config == null || this.config.getBoolean("gameplay.sounds", true)) {
         player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
      }
      Location origin = plateStepLoc != null ? plateStepLoc.clone() : player.getLocation().clone();
      this.openDifficultyGui(player, origin, true);
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onToggleFlight(PlayerToggleFlightEvent event) {
      Player p = event.getPlayer();
      if (this.isFlyBlockedFor(p)) {
         event.setCancelled(true);
         this.enforceNoFlight(p);
         this.send(p, "&cFliegen ist während des Parkours komplett deaktiviert!");
      }
   }

   @EventHandler(ignoreCancelled = true)
   public void onGlide(EntityToggleGlideEvent event) {
      if (event.getEntity() instanceof Player p && event.isGliding() && this.activeRuns.containsKey(p.getUniqueId())) {
         event.setCancelled(true);
         this.endRun(p, false, true, "&cElytra ist während des Parkours nicht erlaubt!");
      }
   }

   @EventHandler(ignoreCancelled = true)
   public void onTeleport(PlayerTeleportEvent event) {
      Player p = event.getPlayer();
      ActiveRun run = this.activeRuns.get(p.getUniqueId());
      if (run == null || run.internalTeleport) {
         return;
      }
      if (this.config != null && this.config.getBoolean("gameplay.block-teleports", true)) {
         this.endRun(p, false, true, "&eParkour durch Teleport beendet.");
      }
   }

   @EventHandler(ignoreCancelled = true)
   public void onInteract(PlayerInteractEvent event) {
      Player p = event.getPlayer();
      if (event.getAction() == Action.PHYSICAL && event.getClickedBlock() != null && this.isRegisteredPlateBlock(event.getClickedBlock())) {
         this.triggerPlateDifficultyGui(p, p.getLocation());
         return;
      }
      if (!this.activeRuns.containsKey(p.getUniqueId())) {
         return;
      }
      ItemStack item = event.getItem();
      if (item == null) {
         return;
      }
      Material m = item.getType();
      if (m == Material.ENDER_PEARL || m == Material.CHORUS_FRUIT || m == Material.WIND_CHARGE || m == Material.FIREWORK_ROCKET) {
         event.setCancelled(true);
         this.send(p, "&cDieses Item ist während des Parkours gesperrt!");
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onBlockPlace(BlockPlaceEvent event) {
      if (!this.isStartPlateItem(event.getItemInHand())) {
         return;
      }
      Player p = event.getPlayer();
      if (!this.hasFeaturePermission(p, ADMIN_PERMISSION)) {
         event.setCancelled(true);
         this.send(p, "&cNur Admins dürfen Parkour-Start-Druckplatten platzieren.");
         return;
      }
      Block b = event.getBlockPlaced();
      String key = new BlockPos(b.getX(), b.getY(), b.getZ()).key(b.getWorld().getName());
      this.startPlateKeys.add(key);
      this.saveStartPlatesToConfig();
      this.spawnStartHolograms();
      this.send(p, "&aParkour-Start-Druckplatte registriert auf &f" + b.getWorld().getName()
         + " &8(" + b.getX() + ", " + b.getY() + ", " + b.getZ() + ")&a! &7(Rückpunkt für Platte optional: &f/pk setreturn&7)");
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onItemDrop(PlayerDropItemEvent event) {
      Player p = event.getPlayer();
      if (this.activeRuns.containsKey(p.getUniqueId())
         && (this.config == null || this.config.getBoolean("gameplay.block-item-drop", true))) {
         event.setCancelled(true);
         this.send(p, "&cDu kannst während des Parkours keine Items droppen!");
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onCommandDuringRun(PlayerCommandPreprocessEvent event) {
      Player p = event.getPlayer();
      String rawMsg = event.getMessage();
      if (this.isFlyBlockedInParkour() && ParkourEngine.isFlyCommand(rawMsg)) {
         if (this.activeRuns.containsKey(p.getUniqueId())) {
            event.setCancelled(true);
            this.enforceNoFlight(p);
            this.send(p, "&c/fly ist während des Parkours komplett deaktiviert! &7(Beende zuerst mit &f/parkour leave&7)");
            return;
         }
         String targetName = ParkourEngine.extractFlyCommandTarget(rawMsg);
         if (targetName != null) {
            Player target = Bukkit.getPlayerExact(targetName);
            if (target != null && this.activeRuns.containsKey(target.getUniqueId())) {
               event.setCancelled(true);
               this.enforceNoFlight(target);
               this.send(p, "&c/fly ist für &e" + target.getName() + " &cwährend des Parkours komplett deaktiviert!");
               return;
            }
         }
      }
      if (!this.activeRuns.containsKey(p.getUniqueId())) {
         return;
      }
      String lower = rawMsg.trim().toLowerCase(Locale.ROOT);
      if (lower.startsWith("/tp") || lower.startsWith("/home") || lower.startsWith("/h ")
         || lower.startsWith("/spawn") || lower.startsWith("/rtp")) {
         this.endRun(p, false, true, "&eParkour durch Befehl beendet.");
      }
   }

   public boolean isInParkour(Player player) {
      return player != null && this.isInParkour(player.getUniqueId());
   }

   public boolean isFlyBlockedInParkour() {
      return this.config == null || this.config.getBoolean("gameplay.block-fly", true);
   }

   public boolean isFlyBlockedFor(Player player) {
      return this.isEnabled() && this.isFlyBlockedInParkour() && this.isInParkour(player);
   }

   private void enforceNoFlight(Player player) {
      if (player == null) {
         return;
      }
      if (player.isFlying()) {
         player.setFlying(false);
         player.setFallDistance(0.0f);
      }
      if (player.getAllowFlight()) {
         player.setAllowFlight(false);
      }
      if (player.isGliding()) {
         player.setGliding(false);
      }
   }

   @EventHandler
   public void onGameMode(PlayerGameModeChangeEvent event) {
      if ((event.getNewGameMode() == GameMode.CREATIVE || event.getNewGameMode() == GameMode.SPECTATOR)
         && this.activeRuns.containsKey(event.getPlayer().getUniqueId())) {
         this.endRun(event.getPlayer(), false, true, "&eParkour durch Spielmodus-Wechsel beendet.");
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onParkourDamage(EntityDamageEvent event) {
      if (!(event.getEntity() instanceof Player p)) {
         return;
      }
      boolean blockDamage = this.config == null || this.config.getBoolean("gameplay.block-damage", true);
      if (this.activeRuns.containsKey(p.getUniqueId())) {
         if (blockDamage || event.getCause() == EntityDamageEvent.DamageCause.FALL) {
            event.setCancelled(true);
            p.setFallDistance(0.0f);
            if (p.getFireTicks() > 0) {
               p.setFireTicks(0);
            }
            if (event.getCause() == EntityDamageEvent.DamageCause.VOID) {
               this.endRun(p, true, true, null);
            }
         }
         return;
      }
      long until = this.restartCooldowns.getOrDefault(p.getUniqueId(), 0L);
      if (System.currentTimeMillis() < until + 500L) {
         EntityDamageEvent.DamageCause cause = event.getCause();
         if (cause == EntityDamageEvent.DamageCause.FALL
            || cause == EntityDamageEvent.DamageCause.HOT_FLOOR
            || cause == EntityDamageEvent.DamageCause.FIRE
            || cause == EntityDamageEvent.DamageCause.FIRE_TICK) {
            event.setCancelled(true);
            p.setFallDistance(0.0f);
            if (p.getFireTicks() > 0) {
               p.setFireTicks(0);
            }
         }
      }
   }

   @EventHandler
   public void onJoin(org.bukkit.event.player.PlayerJoinEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player player = event.getPlayer();
      UUID id = player.getUniqueId();
      String currentName = player.getName();
      if (currentName == null || currentName.isBlank()) {
         return;
      }
      this.profileCache.put(id, player.getPlayerProfile());
      ScoreEntry existing = this.scores.get(id);
      if (existing != null && !currentName.equals(existing.name())) {
         ScoreEntry renamed = new ScoreEntry(
            existing.uuid(), currentName, existing.bestScore(), existing.weekBest(),
            existing.weekId(), existing.totalJumps(), existing.bestTimeMs(), existing.updatedAt()
         );
         this.scores.put(id, renamed);
         if (this.dbActive && this.dbCfg != null) {
            final DbCfg activeDb = this.dbCfg;
            this.dbExecutor.submit(() -> {
               try (Connection c = this.openDb(activeDb)) {
                  this.ensureDbTable(c, activeDb.table());
                  try (PreparedStatement ps = c.prepareStatement(
                     "UPDATE `" + activeDb.table() + "` SET player_name = ? WHERE player_uuid = ?")) {
                     ps.setString(1, currentName);
                     ps.setString(2, id.toString());
                     ps.executeUpdate();
                  }
               } catch (Exception ex) {
                  this.plugin.getLogger().warning("Parkour DB-Namensupdate fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
               }
            });
         } else {
            this.saveAllToYaml();
         }
      }
   }

   @EventHandler
   public void onQuit(PlayerQuitEvent event) {
      this.endRun(event.getPlayer(), false, false, null);
      this.restartCooldowns.remove(event.getPlayer().getUniqueId());
      this.waitingToLeavePlate.remove(event.getPlayer().getUniqueId());
   }

   @EventHandler
   public void onDeath(PlayerDeathEvent event) {
      this.endRun(event.getEntity(), false, false, null);
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onBlockBreak(BlockBreakEvent event) {
      Block b = event.getBlock();
      String key = new BlockPos(b.getX(), b.getY(), b.getZ()).key(b.getWorld().getName());
      if (this.activeBlockOwners.containsKey(key)) {
         event.setCancelled(true);
         return;
      }
      if (this.startPlateKeys.contains(key)) {
         Player p = event.getPlayer();
         if (!this.hasFeaturePermission(p, ADMIN_PERMISSION)) {
            event.setCancelled(true);
            this.send(p, "&cDu kannst diese Parkour-Start-Druckplatte nicht abbauen.");
            return;
         }
         this.startPlateKeys.remove(key);
         this.saveStartPlatesToConfig();
         this.spawnStartHolograms();
         this.send(p, "&eParkour-Start-Druckplatte entfernt.");
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onBlockExplode(BlockExplodeEvent event) {
      event.blockList().removeIf(b -> {
         String k = new BlockPos(b.getX(), b.getY(), b.getZ()).key(b.getWorld().getName());
         return this.activeBlockOwners.containsKey(k) || this.startPlateKeys.contains(k);
      });
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onEntityExplode(EntityExplodeEvent event) {
      event.blockList().removeIf(b -> {
         String k = new BlockPos(b.getX(), b.getY(), b.getZ()).key(b.getWorld().getName());
         return this.activeBlockOwners.containsKey(k) || this.startPlateKeys.contains(k);
      });
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onPistonExtend(BlockPistonExtendEvent event) {
      for (Block b : event.getBlocks()) {
         String k = new BlockPos(b.getX(), b.getY(), b.getZ()).key(b.getWorld().getName());
         if (this.activeBlockOwners.containsKey(k) || this.startPlateKeys.contains(k)) {
            event.setCancelled(true);
            return;
         }
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onPistonRetract(BlockPistonRetractEvent event) {
      for (Block b : event.getBlocks()) {
         String k = new BlockPos(b.getX(), b.getY(), b.getZ()).key(b.getWorld().getName());
         if (this.activeBlockOwners.containsKey(k) || this.startPlateKeys.contains(k)) {
            event.setCancelled(true);
            return;
         }
      }
   }

   // ------------------------------------------------------------------ Highscore-Daten (YAML & MySQL)

   public int getBestScore(UUID playerId) {
      ScoreEntry e = playerId == null ? null : this.scores.get(playerId);
      return e == null ? 0 : e.bestScore();
   }

   public List<RankedEntry> getRanked(SortMode mode) {
      return ParkourEngine.sortAndRank(this.scores.values(), mode, ParkourEngine.currentWeekId());
   }

   public int getRank(UUID playerId, SortMode mode) {
      if (playerId == null) {
         return 0;
      }
      for (RankedEntry re : this.getRanked(mode)) {
         if (playerId.equals(re.uuid())) {
            return re.rank();
         }
      }
      return 0;
   }

   private boolean recordCompletedRun(UUID playerId, String playerName, int runScore, long durationMs) {
      String safeName = (playerName == null || playerName.isBlank()) ? "Spieler" : playerName.trim();
      String weekId = ParkourEngine.currentWeekId();
      long now = System.currentTimeMillis();
      boolean[] beatBest = {false};

      ScoreEntry updated = this.scores.compute(playerId, (id, cur) -> {
         int prevBest = cur == null ? 0 : cur.bestScore();
         int prevWeek = ParkourEngine.effectiveWeekBest(cur, weekId);
         long prevTotal = cur == null ? 0L : cur.totalJumps();
         long prevBestTime = cur == null ? 0L : cur.bestTimeMs();

         int nextBest = Math.max(prevBest, runScore);
         boolean fasterSameScore = runScore == prevBest && runScore > 0 && durationMs > 0L
            && (prevBestTime <= 0L || durationMs < prevBestTime);
         if (runScore > prevBest || fasterSameScore) {
            beatBest[0] = true;
         }
         int nextWeek = Math.max(prevWeek, runScore);
         long nextBestTime = (runScore > prevBest || fasterSameScore) ? durationMs : prevBestTime;
         return new ScoreEntry(id, safeName, nextBest, nextWeek, weekId, prevTotal + runScore, nextBestTime, now);
      });

      if (this.dbActive && this.dbCfg != null) {
         final DbCfg activeDb = this.dbCfg;
         this.dbExecutor.submit(() -> {
            try {
               this.upsertRunInDb(activeDb, playerId, safeName, runScore, weekId, durationMs, now);
            } catch (Exception ex) {
               this.plugin.getLogger().warning("Parkour DB-Speichern fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
            }
         });
      } else {
         this.saveAllToYaml();
      }
      return beatBest[0];
   }

   private void adminSetScore(UUID playerId, String playerName, int newScore) {
      int safeScore = Math.max(0, newScore);
      String safeName = (playerName == null || playerName.isBlank()) ? "Spieler" : playerName.trim();
      String weekId = ParkourEngine.currentWeekId();
      long now = System.currentTimeMillis();

      ScoreEntry updated = this.scores.compute(playerId, (id, cur) -> {
         if (safeScore == 0) {
            return new ScoreEntry(id, safeName, 0, 0, weekId, 0L, 0L, now);
         }
         long prevTotal = cur == null ? safeScore : Math.max(cur.totalJumps(), safeScore);
         return new ScoreEntry(id, safeName, safeScore, safeScore, weekId, prevTotal, 0L, now);
      });

      if (this.dbActive && this.dbCfg != null) {
         final DbCfg activeDb = this.dbCfg;
         this.dbExecutor.submit(() -> {
            try {
               this.overwriteScoreInDb(activeDb, updated);
            } catch (Exception ex) {
               this.plugin.getLogger().warning("Parkour DB-Update fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
            }
         });
      } else {
         this.saveAllToYaml();
      }
   }

   private void adminDeleteScore(UUID playerId) {
      this.scores.remove(playerId);
      if (this.dbActive && this.dbCfg != null) {
         final DbCfg activeDb = this.dbCfg;
         this.dbExecutor.submit(() -> {
            try (Connection c = this.openDb(activeDb)) {
               this.ensureDbTable(c, activeDb.table());
               try (PreparedStatement ps = c.prepareStatement("DELETE FROM `" + activeDb.table() + "` WHERE player_uuid = ?")) {
                  ps.setString(1, playerId.toString());
                  ps.executeUpdate();
               }
            } catch (Exception ex) {
               this.plugin.getLogger().warning("Parkour DB-Löschen fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
            }
         });
      } else {
         this.saveAllToYaml();
      }
   }

   private void adminResetAll() {
      this.scores.clear();
      if (this.dbActive && this.dbCfg != null) {
         final DbCfg activeDb = this.dbCfg;
         this.dbExecutor.submit(() -> {
            try (Connection c = this.openDb(activeDb); Statement st = c.createStatement()) {
               this.ensureDbTable(c, activeDb.table());
               st.executeUpdate("DELETE FROM `" + activeDb.table() + "`");
            } catch (Exception ex) {
               this.plugin.getLogger().warning("Parkour DB-Reset fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
            }
         });
      } else {
         this.saveAllToYaml();
      }
   }

   private DbCfg readDbConfig() {
      // Datenbank-Synchronisation läuft ausschließlich über MySqlPlayerBridge (sync.parkour: true)
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (mpb != null && mpb.isParkourSyncActive()) {
         String prefix = mpb.getKristallShopTablePrefix().replaceAll("[^A-Za-z0-9_]", "");
         if (prefix.isEmpty()) prefix = "player_data_";
         String table = prefix.endsWith("_") ? prefix + "parkour_scores" : prefix + "_parkour_scores";
         int syncSec = Math.max(5, this.config == null ? 20 : this.config.getInt("sync-interval-seconds", 20));
         return new DbCfg(table, syncSec);
      }
      return null;
   }

   private Connection openDb(DbCfg cfg) throws SQLException {
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (mpb == null || !mpb.isParkourSyncActive()) {
         throw new SQLException("MySqlPlayerBridge-Datenbank ist derzeit nicht bereit.");
      }
      return mpb.openKristallShopConnection();
   }

   private void ensureDbTable(Connection conn, String table) throws SQLException {
      try (Statement st = conn.createStatement()) {
         st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + table + "` ("
            + "player_uuid VARCHAR(36) NOT NULL PRIMARY KEY, "
            + "player_name VARCHAR(32) NOT NULL, "
            + "best_score INT NOT NULL DEFAULT 0, "
            + "week_best INT NOT NULL DEFAULT 0, "
            + "week_id VARCHAR(16) NOT NULL DEFAULT '', "
            + "total_jumps BIGINT NOT NULL DEFAULT 0, "
            + "best_time_ms BIGINT NOT NULL DEFAULT 0, "
            + "updated_at BIGINT NOT NULL DEFAULT 0"
            + ") DEFAULT CHARSET=utf8mb4");
      }
   }

   private void loadAllFromDb(DbCfg cfg, boolean migrateLocalIfEmpty) {
      try (Connection conn = this.openDb(cfg)) {
         this.ensureDbTable(conn, cfg.table());
         Map<UUID, ScoreEntry> loaded = new HashMap<>();
         try (PreparedStatement ps = conn.prepareStatement(
            "SELECT player_uuid, player_name, best_score, week_best, week_id, total_jumps, best_time_ms, updated_at FROM `" + cfg.table() + "`");
              ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
               try {
                  UUID id = UUID.fromString(rs.getString(1));
                  loaded.put(id, new ScoreEntry(
                     id, rs.getString(2), Math.max(0, rs.getInt(3)), Math.max(0, rs.getInt(4)),
                     rs.getString(5) == null ? "" : rs.getString(5),
                     Math.max(0L, rs.getLong(6)), Math.max(0L, rs.getLong(7)), rs.getLong(8)
                  ));
               } catch (IllegalArgumentException ignored) {
               }
            }
         }
         if (loaded.isEmpty() && migrateLocalIfEmpty && !this.scores.isEmpty()) {
            for (ScoreEntry local : new ArrayList<>(this.scores.values())) {
               try {
                  this.overwriteScoreInDb(cfg, local);
               } catch (Exception ignored) {
               }
            }
            return;
         }
         this.scores.clear();
         this.scores.putAll(loaded);
      } catch (Exception ex) {
         this.plugin.getLogger().warning("Parkour DB-Sync fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
      }
   }

   private void upsertRunInDb(DbCfg cfg, UUID id, String name, int score, String weekId, long durationMs, long now) throws SQLException {
      try (Connection conn = this.openDb(cfg)) {
         this.ensureDbTable(conn, cfg.table());
         String sql = "INSERT INTO `" + cfg.table() + "` (player_uuid, player_name, best_score, week_best, week_id, total_jumps, best_time_ms, updated_at) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) "
            + "ON DUPLICATE KEY UPDATE "
            + "player_name = VALUES(player_name), "
            + "best_time_ms = IF(VALUES(best_score) > best_score OR (VALUES(best_score) = best_score AND VALUES(best_time_ms) > 0 AND (best_time_ms <= 0 OR VALUES(best_time_ms) < best_time_ms)), VALUES(best_time_ms), best_time_ms), "
            + "best_score = GREATEST(best_score, VALUES(best_score)), "
            + "week_best = IF(week_id = VALUES(week_id), GREATEST(week_best, VALUES(week_best)), VALUES(week_best)), "
            + "week_id = VALUES(week_id), "
            + "total_jumps = total_jumps + VALUES(total_jumps), "
            + "updated_at = VALUES(updated_at)";
         try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, id.toString());
            ps.setString(2, name);
            ps.setInt(3, score);
            ps.setInt(4, score);
            ps.setString(5, weekId);
            ps.setLong(6, score);
            ps.setLong(7, durationMs);
            ps.setLong(8, now);
            ps.executeUpdate();
         }
      }
   }

   private void overwriteScoreInDb(DbCfg cfg, ScoreEntry entry) throws SQLException {
      try (Connection conn = this.openDb(cfg)) {
         this.ensureDbTable(conn, cfg.table());
         String sql = "INSERT INTO `" + cfg.table() + "` (player_uuid, player_name, best_score, week_best, week_id, total_jumps, best_time_ms, updated_at) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) "
            + "ON DUPLICATE KEY UPDATE player_name = VALUES(player_name), best_score = VALUES(best_score), "
            + "week_best = VALUES(week_best), week_id = VALUES(week_id), total_jumps = VALUES(total_jumps), "
            + "best_time_ms = VALUES(best_time_ms), updated_at = VALUES(updated_at)";
         try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, entry.uuid().toString());
            ps.setString(2, entry.name());
            ps.setInt(3, entry.bestScore());
            ps.setInt(4, entry.weekBest());
            ps.setString(5, entry.weekId());
            ps.setLong(6, entry.totalJumps());
            ps.setLong(7, entry.bestTimeMs());
            ps.setLong(8, entry.updatedAt());
            ps.executeUpdate();
         }
      }
   }

   private void loadAllFromYaml() {
      this.scores.clear();
      if (!this.scoresFile.isFile()) {
         return;
      }
      YamlConfiguration yml = YamlConfiguration.loadConfiguration(this.scoresFile);
      ConfigurationSection sec = yml.getConfigurationSection("players");
      if (sec == null) {
         return;
      }
      for (String key : sec.getKeys(false)) {
         try {
            UUID id = UUID.fromString(key);
            String base = "players." + key + ".";
            this.scores.put(id, new ScoreEntry(
               id,
               yml.getString(base + "name", "Spieler"),
               Math.max(0, yml.getInt(base + "best", 0)),
               Math.max(0, yml.getInt(base + "week-best", 0)),
               yml.getString(base + "week-id", ""),
               Math.max(0L, yml.getLong(base + "total-jumps", 0L)),
               Math.max(0L, yml.getLong(base + "best-time-ms", 0L)),
               yml.getLong(base + "updated-at", 0L)
            ));
         } catch (IllegalArgumentException ignored) {
         }
      }
   }

   private void saveAllToYaml() {
      YamlConfiguration yml = new YamlConfiguration();
      for (ScoreEntry e : this.scores.values()) {
         String base = "players." + e.uuid() + ".";
         yml.set(base + "name", e.name());
         yml.set(base + "best", e.bestScore());
         yml.set(base + "week-best", e.weekBest());
         yml.set(base + "week-id", e.weekId());
         yml.set(base + "total-jumps", e.totalJumps());
         yml.set(base + "best-time-ms", e.bestTimeMs());
         yml.set(base + "updated-at", e.updatedAt());
      }
      try {
         this.scoresFile.getParentFile().mkdirs();
         yml.save(this.scoresFile);
      } catch (IOException ex) {
         this.plugin.getLogger().warning("Konnte features/parkour/scores.yml nicht speichern: " + ex.getMessage());
      }
   }

   // ------------------------------------------------------------------ 6-Reihen /parkour top Podium-GUI

   private void openTopGui(Player player, SortMode rawMode, int rawPage) {
      SortMode mode = rawMode == null ? SortMode.BEST : rawMode;
      List<RankedEntry> ranked = this.getRanked(mode);

      int page1Cap = PODIUM_SLOTS.length + PAGE1_LIST_SLOTS.length;
      int nextCap = NEXT_PAGE_SLOTS.length;
      int maxPages = ranked.size() <= page1Cap ? 1 : 1 + (int) Math.ceil((ranked.size() - page1Cap) / (double) nextCap);
      int page = Math.max(1, Math.min(rawPage, maxPages));

      TopHolder holder = new TopHolder();
      String shortMode = mode == SortMode.WEEK ? "Woche" : "Gesamt";
      Inventory inv = Bukkit.createInventory(holder, 54, "§8✦ §a§lParkour Top §8» §e" + shortMode);
      holder.inventory = inv;

      ItemStack darkPane = guiItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of(), false);
      ItemStack greenPane = guiItem(Material.LIME_STAINED_GLASS_PANE, " ", List.of(), false);
      for (int i = 0; i < 54; i++) inv.setItem(i, darkPane);
      inv.setItem(3, greenPane);
      inv.setItem(5, greenPane);

      RankedEntry ownEntry = null;
      RankedEntry aboveOwn = null;
      long totalServerJumps = 0L;
      for (int i = 0; i < ranked.size(); i++) {
         RankedEntry re = ranked.get(i);
         totalServerJumps += re.totalJumps();
         if (player.getUniqueId().equals(re.uuid())) {
            ownEntry = re;
            if (i > 0) aboveOwn = ranked.get(i - 1);
         }
      }

      List<String> headerLore = new ArrayList<>(List.of(
         "§8§m────────────────────────",
         "§7Sortierung: §e§l" + mode.label,
         "§7§o" + mode.description,
         "",
         "§7Spieler im Ranking: §f" + ranked.size(),
         "§7Sprünge gesamt (Server): §a" + ParkourEngine.formatInt(totalServerJumps),
         "§7Seite: §f" + page + "§8/§f" + maxPages,
         "§8§m────────────────────────"
      ));
      if (ownEntry != null) {
         headerLore.add("§a★ Dein Rang: §e§l" + ownEntry.rank() + ". Platz §8von §f" + ranked.size());
         headerLore.add("§7Rekord: §a" + ParkourEngine.formatInt(ownEntry.bestScore())
            + " §8| §7Woche: §b" + ParkourEngine.formatInt(ownEntry.weekBest())
            + " §8| §7Gesamt: §f" + ParkourEngine.formatInt(ownEntry.totalJumps()));
      } else {
         headerLore.add("§7Du hast noch keinen Rekord aufgestellt.");
         headerLore.add("§7Starte mit §a/parkour §7und hol dir Platz 1!");
      }
      inv.setItem(4, guiItem(Material.NETHER_STAR, "§a§l✦ ENDLOS-PARKOUR TOP ✦", headerLore, true));

      if (ranked.isEmpty()) {
         inv.setItem(22, guiItem(Material.BARRIER, "§cNoch keine Rekorde", List.of(
            "§7Starte als Erster mit §a/parkour",
            "§7und sichere dir den §61. Platz§7!"), false));
      } else if (page == 1) {
         inv.setItem(12, guiItem(Material.YELLOW_STAINED_GLASS_PANE, "§61. Platz", List.of(), false));
         inv.setItem(14, guiItem(Material.YELLOW_STAINED_GLASS_PANE, "§61. Platz", List.of(), false));
         inv.setItem(10, guiItem(Material.LIGHT_BLUE_STAINED_GLASS_PANE, "§b2. Platz", List.of(), false));
         inv.setItem(16, guiItem(Material.ORANGE_STAINED_GLASS_PANE, "§63. Platz", List.of(), false));

         for (int i = 0; i < PODIUM_SLOTS.length; i++) {
            int slot = PODIUM_SLOTS[i];
            if (i < ranked.size()) {
               inv.setItem(slot, this.buildHead(ranked.get(i), mode, i == 0));
            } else {
               inv.setItem(slot, guiItem(Material.LIGHT_GRAY_STAINED_GLASS_PANE, "§8" + (i + 1) + ". Freier Platz", List.of(
                  "§7Noch kein Spieler auf diesem Podestplatz.",
                  "§7Spiele §a/parkour §7und hol dir den Platz!"), false));
            }
         }

         List<String> trophyLore = new ArrayList<>();
         trophyLore.add("§8§m────────────────────────");
         for (int i = 0; i < Math.min(3, ranked.size()); i++) {
            RankedEntry top = ranked.get(i);
            int val = mode == SortMode.WEEK ? top.weekBest() : top.bestScore();
            String timeSuffix = top.bestTimeMs() > 0L ? " §8| §e" + ParkourEngine.formatDurationMs(top.bestTimeMs()) : "";
            trophyLore.add(rankColor(top.rank()) + top.rank() + ". §f" + top.name() + " §8» §a" + ParkourEngine.formatInt(val) + " Sprünge" + timeSuffix);
         }
         trophyLore.add("§8§m────────────────────────");
         if (ownEntry != null) {
            if (ownEntry.rank() == 1) {
               trophyLore.add("§6§l★ Du bist der Parkour-Champion!");
            } else if (aboveOwn != null) {
               int myVal = mode == SortMode.WEEK ? ownEntry.weekBest() : ownEntry.bestScore();
               int aboveVal = mode == SortMode.WEEK ? aboveOwn.weekBest() : aboveOwn.bestScore();
               int diff = Math.max(1, aboveVal - myVal + (aboveVal == myVal ? 1 : 0));
               trophyLore.add("§7Nächstes Ziel: §e" + aboveOwn.rank() + ". §f" + aboveOwn.name());
               trophyLore.add("§7Abstand: §a+" + ParkourEngine.formatInt(diff) + (diff == 1 ? " Sprung" : " Sprünge"));
            }
         } else {
            trophyLore.add("§7Klicke unten auf §aParkour starten§7!");
         }
         inv.setItem(22, guiItem(Material.GOLD_BLOCK, "§6§l✦ TOP-3 PODIUM ✦", trophyLore, true));

         for (int i = 0; i < PAGE1_LIST_SLOTS.length; i++) {
            int idx = PODIUM_SLOTS.length + i;
            if (idx >= ranked.size()) break;
            inv.setItem(PAGE1_LIST_SLOTS[i], this.buildHead(ranked.get(idx), mode, false));
         }
      } else {
         int startIdx = page1Cap + (page - 2) * nextCap;
         for (int i = 0; i < NEXT_PAGE_SLOTS.length; i++) {
            int idx = startIdx + i;
            if (idx >= ranked.size()) break;
            inv.setItem(NEXT_PAGE_SLOTS[i], this.buildHead(ranked.get(idx), mode, false));
         }
      }

      if (page > 1) {
         int prev = page - 1;
         putGui(holder, 45, guiItem(Material.ARROW, "§e« Vorherige Seite", List.of("§7Zur Seite §f" + prev + "§8/§f" + maxPages), false), () -> {
            player.playSound(player.getLocation(), Sound.ITEM_BOOK_PAGE_TURN, 0.7f, 1.0f);
            this.openTopGui(player, mode, prev);
         });
      }

      this.putSortBtn(holder, 48, Material.FEATHER, SortMode.BEST, mode, player);
      boolean alreadyRunning = this.activeRuns.containsKey(player.getUniqueId());
      putGui(holder, 49, guiItem(
         alreadyRunning ? Material.GRAY_DYE : Material.LIME_DYE,
         alreadyRunning ? "§c§lParkour läuft bereits" : "§a§lParkour starten",
         alreadyRunning
            ? List.of("§cDu bist bereits in einem aktiven Parkour!", "§7Beende ihn zuerst mit §f/parkour leave§7.")
            : List.of("§7Öffnet die Modus-Auswahl", "§7(Normal starten oder Training)!"),
         !alreadyRunning
      ), () -> {
         if (this.blockStartIfAlreadyRunning(player)) {
            player.closeInventory();
            return;
         }
         player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
         this.openDifficultyGui(player, player.getLocation().clone(), false);
      });
      this.putSortBtn(holder, 50, Material.CLOCK, SortMode.WEEK, mode, player);
      putGui(holder, 52, guiItem(Material.BARRIER, "§cSchließen", List.of(), false), player::closeInventory);

      if (page < maxPages) {
         int next = page + 1;
         putGui(holder, 53, guiItem(Material.ARROW, "§eNächste Seite »", List.of("§7Zur Seite §f" + next + "§8/§f" + maxPages), false), () -> {
            player.playSound(player.getLocation(), Sound.ITEM_BOOK_PAGE_TURN, 0.7f, 1.0f);
            this.openTopGui(player, mode, next);
         });
      }

      player.openInventory(inv);
   }

   // ------------------------------------------------------------------ 2-Stufen Start-GUI (/pk start): Modus -> Training (1–10)

   private static final int[] TRAINING_TIER_SLOTS = {
      11, 12, 13, 14, 15,
      20, 21, 22, 23, 24
   };

   /** Gibt true zurück, wenn ein Lauf für Rekorde, Rangliste (/pk top) & Quests gewertet wird (nur Normal-Parkour). */
   public static boolean isRankedRun(int fixedDifficultyLevel) {
      return fixedDifficultyLevel <= 0;
   }

   /** 1. GUI beim /pk start & Start-Druckplatte: Links "Normal starten", Rechts "Training" (öffnet Stufen 1–10). */
   private void openDifficultyGui(Player player, Location returnLocOverride, boolean startedFromPlate) {
      if (this.blockStartIfAlreadyRunning(player)) {
         return;
      }
      TopHolder holder = new TopHolder();
      Inventory inv = Bukkit.createInventory(holder, 27, "§8✦ §a§lParkour §8» §fModus");
      holder.inventory = inv;

      ItemStack darkPane = guiItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of(), false);
      for (int i = 0; i < 27; i++) inv.setItem(i, darkPane);

      ScoreEntry own = this.scores.get(player.getUniqueId());
      int best = own == null ? 0 : own.bestScore();
      String bestTime = (own == null || own.bestTimeMs() <= 0L) ? "00:00.0" : ParkourEngine.formatDurationMs(own.bestTimeMs());

      // Mitte Links (Slot 11): Normaler Endlos-Parkour (gewertet)
      putGui(holder, 11, guiItem(Material.NETHER_STAR, "§a§l✦ Normal starten", List.of(
         "§8§m────────────────────────────",
         "§7Startet den echten Endlos-Parkour!",
         "§7Schwierigkeit steigt automatisch",
         "§7von §aStufe 1 §7bis §4§lStufe 10§7.",
         "",
         "§a✔ Zählt für Rekorde & /pk top",
         "§a✔ Zählt für Wochen-Bestenliste & Quests",
         "§7Dein Rekord: §a" + ParkourEngine.formatInt(best) + " Sprünge §8| §e" + bestTime,
         "§8§m────────────────────────────",
         "§a§l▶ Klicken zum Starten!"
      ), true), () -> {
         player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.75f, 1.3f);
         player.closeInventory();
         this.startRun(player, returnLocOverride, 0, startedFromPlate);
      });

      // Mitte Rechts (Slot 15): Training (öffnet 2. GUI mit Stufen 1–10, nicht gewertet)
      putGui(holder, 15, guiItem(Material.TARGET, "§b§l✦ Training", List.of(
         "§8§m────────────────────────────",
         "§7Übe gezielt jede einzelne",
         "§7Schwierigkeitsstufe (§a1 §7bis §4§l10§7)!",
         "",
         "§e✖ Zählt NICHT für Rekorde & /pk top",
         "§e✖ Zählt NICHT für Quests & Statistiken",
         "§7Perfekt zum Üben & Aufwärmen.",
         "§8§m────────────────────────────",
         "§b§l▶ Klicken für Stufen 1–10"
      ), false), () -> {
         player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.75f, 1.2f);
         this.openTrainingDifficultyGui(player, returnLocOverride, startedFromPlate);
      });

      putGui(holder, 21, guiItem(Material.GOLD_BLOCK, "§6§lTop-Rangliste", List.of("§7Öffnet das §e/parkour top §7Podium-GUI"), false), () -> {
         player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
         this.openTopGui(player, SortMode.BEST, 1);
      });

      putGui(holder, 23, guiItem(Material.BARRIER, "§cSchließen", List.of(), false), player::closeInventory);

      player.openInventory(inv);
   }

   /** 2. GUI: Trainings-Stufen 1 bis 10 (reines Training – zählt nicht für Rekorde/Rangliste/Quests). */
   private void openTrainingDifficultyGui(Player player, Location returnLocOverride, boolean startedFromPlate) {
      if (this.blockStartIfAlreadyRunning(player)) {
         return;
      }
      TopHolder holder = new TopHolder();
      Inventory inv = Bukkit.createInventory(holder, 45, "§8✦ §b§lTraining §8» §eStufe 1–10");
      holder.inventory = inv;

      ItemStack darkPane = guiItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of(), false);
      for (int i = 0; i < 45; i++) inv.setItem(i, darkPane);

      inv.setItem(4, guiItem(Material.TARGET, "§b§l✦ Parkour-Training", List.of(
         "§7Wähle eine feste Stufe (§a1 §7– §4§l10§7) zum Üben.",
         "§eHinweis: Trainings-Läufe zählen nicht",
         "§efür Rekorde, /pk top oder Quests."
      ), true));

      List<ParkourEngine.DifficultyTier> tiers = ParkourEngine.allTiers();
      for (int i = 0; i < tiers.size() && i < TRAINING_TIER_SLOTS.length; i++) {
         ParkourEngine.DifficultyTier tier = tiers.get(i);
         int level = tier.level();
         Material iconMat = Material.matchMaterial(tier.palette()[0]);
         if (iconMat == null || !iconMat.isItem()) iconMat = Material.LIME_CONCRETE;
         String distText = String.format(Locale.GERMANY, "%.1f – %.1f Blöcke", tier.minDist(), tier.maxDist());
         String verticalInfo = tier.allowDown()
            ? (tier.preferHardAngles() ? "§eHoch, runter & knackige Diagonalen" : "§bFlach, hoch & runter")
            : "§aFlach & +1 hoch (einsteigerfreundlich)";
         ItemStack btn = guiItem(iconMat, tier.colorCode() + "§lStufe " + level + " §8» " + tier.colorCode() + tier.name(), List.of(
            "§8§m────────────────────────",
            "§7Modus: §bTraining (Stufe " + level + "/10)",
            "§7Sprungweite: §f" + distText,
            "§7Sprung-Art: " + verticalInfo,
            "§e✖ Nicht gewertet (reines Training)",
            "§8§m────────────────────────",
            "§b▸ Klick für Training auf Stufe " + level
         ), level == ParkourEngine.MAX_DIFFICULTY_LEVEL);
         putGui(holder, TRAINING_TIER_SLOTS[i], btn, () -> {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.0f + level * 0.08f);
            player.closeInventory();
            this.startRun(player, returnLocOverride, level, startedFromPlate);
         });
      }

      putGui(holder, 39, guiItem(Material.ARROW, "§e« Zurück", List.of("§7Zurück zur Auswahl (Normal / Training)"), false), () -> {
         player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
         this.openDifficultyGui(player, returnLocOverride, startedFromPlate);
      });

      putGui(holder, 41, guiItem(Material.BARRIER, "§cSchließen", List.of(), false), player::closeInventory);

      player.openInventory(inv);
   }

   private void putSortBtn(TopHolder holder, int slot, Material mat, SortMode target, SortMode active, Player player) {
      boolean selected = target == active;
      ItemStack icon = guiItem(mat, (selected ? "§a§l" : "§e") + target.label, List.of(
         "§7" + target.description,
         "",
         selected ? "§a✔ Aktuelle Sortierung" : "§e▸ Klick zum Sortieren"
      ), selected);
      putGui(holder, slot, icon, selected ? null : () -> {
         player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.25f);
         this.openTopGui(player, target, 1);
      });
   }

   private ItemStack buildHead(RankedEntry re, SortMode mode, boolean glint) {
      int activeVal = mode == SortMode.WEEK ? re.weekBest() : re.bestScore();
      List<String> lore = new ArrayList<>(List.of(
         "§8§m────────────────────────",
         "§7Rekord (Gesamt): §a§l" + ParkourEngine.formatInt(re.bestScore()) + " Sprünge",
         "§7Diese Woche: §b" + ParkourEngine.formatInt(re.weekBest()) + " Sprünge",
         "§7Sprünge gesamt: §f" + ParkourEngine.formatInt(re.totalJumps())
      ));
      if (re.bestTimeMs() > 0L) {
         lore.add("§7Rekord-Zeit: §e" + ParkourEngine.formatDurationMs(re.bestTimeMs()));
      }
      lore.add("§8§m────────────────────────");
      lore.add(ParkourEngine.formatJumpBadge(activeVal, re.bestTimeMs()));

      ItemStack stack = guiItem(Material.PLAYER_HEAD, ParkourEngine.formatRankTitle(re, re.rank()), lore, glint);
      ItemMeta meta = stack.getItemMeta();
      if (meta instanceof SkullMeta skull && re.uuid() != null) {
         Player onlineP = Bukkit.getPlayer(re.uuid());
         if (onlineP != null) {
            skull.setPlayerProfile(onlineP.getPlayerProfile());
            this.profileCache.put(re.uuid(), onlineP.getPlayerProfile());
         } else {
            PlayerProfile cached = this.profileCache.get(re.uuid());
            if (cached != null) {
               skull.setPlayerProfile(cached);
            } else {
               PlayerProfile prof = Bukkit.createProfile(re.uuid(), re.name());
               skull.setPlayerProfile(prof);
               prof.update().thenAccept(updated -> {
                  if (updated != null && updated.hasTextures()) {
                     this.profileCache.put(re.uuid(), updated);
                  }
               });
            }
         }
         stack.setItemMeta(skull);
      }
      return stack;
   }

   private static void putGui(TopHolder holder, int slot, ItemStack stack, Runnable action) {
      holder.inventory.setItem(slot, stack);
      if (action != null) {
         holder.actions.put(slot, action);
      }
   }

   private static ItemStack guiItem(Material mat, String name, List<String> lore, boolean glint) {
      ItemStack stack = new ItemStack(mat);
      ItemMeta meta = stack.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(name);
         if (lore != null && !lore.isEmpty()) meta.setLore(lore);
         if (glint) meta.setEnchantmentGlintOverride(true);
         stack.setItemMeta(meta);
      }
      return stack;
   }

   private static String rankColor(int rank) {
      if (rank == 1) return "§6§l";
      if (rank == 2) return "§b§l";
      if (rank == 3) return "§6";
      if (rank <= 5) return "§a";
      return "§7";
   }

   @EventHandler
   public void onTopClick(InventoryClickEvent event) {
      if (!(event.getView().getTopInventory().getHolder() instanceof TopHolder holder)) {
         return;
      }
      event.setCancelled(true);
      if (event.getClickedInventory() == null || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
         return;
      }
      Runnable action = holder.actions.get(event.getRawSlot());
      if (action != null) {
         action.run();
      }
   }

   @EventHandler
   public void onTopDrag(InventoryDragEvent event) {
      if (event.getView().getTopInventory().getHolder() instanceof TopHolder) {
         event.setCancelled(true);
      }
   }

   // ------------------------------------------------------------------ Befehle & Tab-Complete

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.send(sender, "&cDas Parkour-System ist derzeit deaktiviert.");
         return true;
      }
      String cmd = command.getName().toLowerCase(Locale.ROOT);
      if (cmd.equals("parkouradmin")) {
         this.handleAdmin(sender, args);
         return true;
      }
      if (!this.hasFeaturePermission(sender, USE_PERMISSION) && !this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         this.send(sender, "&cDazu hast du keine Rechte.");
         return true;
      }

      String sub = args.length == 0 ? "start" : args[0].toLowerCase(Locale.ROOT);
      switch (sub) {
         case "start":
         case "join":
         case "play": {
            if (!(sender instanceof Player p)) {
               this.send(sender, "&cNur Spieler können Parkour starten.");
               return true;
            }
            if (this.blockStartIfAlreadyRunning(p)) {
               return true;
            }
            if (args.length >= 2) {
               String arg = args[1].trim().toLowerCase(Locale.ROOT);
               if (arg.equals("normal") || arg.equals("auto") || arg.equals("dynamisch") || arg.equals("dynamic")) {
                  this.startRun(p, p.getLocation().clone(), 0, false);
                  return true;
               }
               if (arg.equals("training") || arg.equals("train") || arg.equals("uebung")) {
                  this.openTrainingDifficultyGui(p, p.getLocation().clone(), false);
                  return true;
               }
               try {
                  int lvl = Integer.parseInt(arg);
                  if (lvl < 1 || lvl > ParkourEngine.MAX_DIFFICULTY_LEVEL) {
                     this.send(p, "&cBitte wähle &fnormal&c, &ftraining &coder eine Trainings-Stufe zwischen &f1 &cund &f" + ParkourEngine.MAX_DIFFICULTY_LEVEL + "&c.");
                     return true;
                  }
                  this.startRun(p, p.getLocation().clone(), lvl, false);
                  return true;
               } catch (NumberFormatException ex) {
                  this.send(p, "&cUngültiger Modus: &f" + args[1] + " &8(normal, training oder 1-" + ParkourEngine.MAX_DIFFICULTY_LEVEL + ")");
                  return true;
               }
            }
            this.openDifficultyGui(p, p.getLocation().clone(), false);
            return true;
         }
         case "setstart": {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            this.giveStartPlate(sender, args);
            return true;
         }
         case "setreturn":
         case "setrueckpunkt":
         case "setrückpunkt":
         case "setback":
         case "setexit": {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            this.handleSetPlateReturn(sender);
            return true;
         }
         case "removereturn":
         case "delreturn":
         case "clearreturn":
         case "removerueckpunkt":
         case "removerückpunkt": {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            this.clearPlateReturnLocation();
            this.send(sender, "&aParkour-Rückpunkt (für Druckplatten-Starts) wurde entfernt.");
            return true;
         }
         case "leave":
         case "stop":
         case "quit": {
            if (!(sender instanceof Player p)) {
               this.send(sender, "&cNur Spieler können Parkour verlassen.");
               return true;
            }
            if (!this.activeRuns.containsKey(p.getUniqueId())) {
               this.send(p, "&7Du bist derzeit in keinem Parkour-Lauf.");
            } else {
               this.endRun(p, true, true, "&eDu hast den Parkour verlassen.");
            }
            return true;
         }
         case "top": {
            SortMode mode = args.length >= 2 ? SortMode.parse(args[1]) : SortMode.BEST;
            if (sender instanceof Player p) {
               this.openTopGui(p, mode, 1);
            } else {
               List<RankedEntry> ranked = this.getRanked(mode);
               this.send(sender, "&a&lParkour-Rangliste &8(&e" + mode.label + "&8):");
               if (ranked.isEmpty()) {
                  this.send(sender, "&7Noch keine Rekorde.");
               } else {
                  for (int i = 0; i < Math.min(10, ranked.size()); i++) {
                     RankedEntry re = ranked.get(i);
                     int val = mode == SortMode.WEEK ? re.weekBest() : re.bestScore();
                     this.send(sender, "&e" + re.rank() + ". &f" + re.name() + " &8- &a" + ParkourEngine.formatInt(val) + " Sprünge");
                  }
               }
            }
            return true;
         }
         case "stats": {
            OfflinePlayer target;
            if (args.length >= 2) {
               target = Bukkit.getPlayerExact(args[1]);
               if (target == null) target = Bukkit.getOfflinePlayer(args[1]);
            } else if (sender instanceof Player p) {
               target = p;
            } else {
               this.send(sender, "&7Verwendung: &f/parkour stats <Spieler>");
               return true;
            }
            ScoreEntry entry = this.scores.get(target.getUniqueId());
            String tName = target.getName() != null ? target.getName() : (args.length >= 2 ? args[1] : "Spieler");
            int best = entry == null ? 0 : entry.bestScore();
            int week = ParkourEngine.effectiveWeekBest(entry, ParkourEngine.currentWeekId());
            long total = entry == null ? 0L : entry.totalJumps();
            int rank = this.getRank(target.getUniqueId(), SortMode.BEST);
            this.send(sender, "&a&lParkour-Statistik von &f" + tName + "&8:");
            this.send(sender, "&7Rekord (Gesamt): &a" + ParkourEngine.formatInt(best) + " Sprünge &8| &7Rang: &e" + (rank > 0 ? rank + "." : "-"));
            this.send(sender, "&7Diese Woche: &b" + ParkourEngine.formatInt(week) + " Sprünge &8| &7Sprünge gesamt: &f" + ParkourEngine.formatInt(total));
            return true;
         }
         default:
            this.send(sender, "&7Verwendung: &f/parkour <start|leave|top [gesamt|woche]|stats [Spieler]>"
               + (this.hasFeaturePermission(sender, ADMIN_PERMISSION) ? " &8| &7Admin: &fsetstart, setreturn, removereturn" : ""));
            return true;
      }
   }

   private void giveStartPlate(CommandSender sender, String[] args) {
      Player target;
      int amount = 1;
      if (args.length >= 2) {
         target = Bukkit.getPlayerExact(args[1]);
         if (target == null) {
            try {
               amount = Integer.parseInt(args[1]);
               target = sender instanceof Player p ? p : null;
            } catch (NumberFormatException ex) {
               this.send(sender, "&cSpieler nicht online: &f" + args[1]);
               return;
            }
         } else if (args.length >= 3) {
            try {
               amount = Integer.parseInt(args[2]);
            } catch (NumberFormatException ex) {
               this.send(sender, "&cUngültige Menge: &f" + args[2]);
               return;
            }
         }
      } else if (sender instanceof Player p) {
         target = p;
      } else {
         this.send(sender, "&7Verwendung: &f/parkour setstart <Spieler> [Menge]");
         return;
      }
      if (target == null) {
         this.send(sender, "&7Verwendung: &f/parkour setstart <Spieler> [Menge]");
         return;
      }
      amount = Math.max(1, Math.min(64, amount));
      Material plateMat = this.getStartPlateMaterial();
      ItemStack plate = this.createStartPlateItem(amount);
      Map<Integer, ItemStack> leftover = target.getInventory().addItem(plate);
      for (ItemStack drop : leftover.values()) {
         target.getWorld().dropItemNaturally(target.getLocation(), drop);
      }
      this.send(sender, "&aDu hast &e" + target.getName() + " &6" + amount + "x Parkour-Start-Druckplatte &8(&f"
         + plateMat.name().toLowerCase(Locale.ROOT) + "&8) &agegeben! &7Einfach platzieren – Betreten öffnet die Modus-Auswahl (Normal / Training).");
   }

   private void handleSetPlateReturn(CommandSender sender) {
      if (!(sender instanceof Player p)) {
         this.send(sender, "&cNur Spieler können den Parkour-Rückpunkt setzen.");
         return;
      }
      Location loc = p.getLocation();
      this.savePlateReturnLocation(loc);
      this.send(p, "&aParkour-Rückpunkt (nur für Druckplatten-Starts) gesetzt auf &f" + loc.getWorld().getName()
         + " &8(" + loc.getBlockX() + ", " + loc.getBlockY() + ", " + loc.getBlockZ() + ")&a! "
         + "&7Bei &f/pk &7oder &f/parkour start &7kehrt man weiterhin exakt zur Befehls-Position zurück.");
   }

   private void handleAdmin(CommandSender sender, String[] args) {
      if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         this.send(sender, "&cDazu hast du keine Rechte.");
         return;
      }
      if (args.length == 0) {
         this.send(sender, "&7Verwendung: &f/parkouradmin <setstart|giveplate|setreturn|setarea|remove <start|return|area|plate|score|all>|setscore|reset|info|reload>");
         return;
      }
      String sub = args[0].toLowerCase(Locale.ROOT);
      switch (sub) {
         case "giveplate":
         case "giveplatte":
         case "plate":
         case "druckplatte":
         case "setstart": {
            this.giveStartPlate(sender, args);
            return;
         }
         case "setreturn":
         case "setrueckpunkt":
         case "setrückpunkt":
         case "setback":
         case "setexit": {
            this.handleSetPlateReturn(sender);
            return;
         }
         case "setarea": {
            if (args.length < 2) {
               this.send(sender, "&7Verwendung: &f/parkouradmin setarea <pos1|pos2|clear>");
               return;
            }
            String mode = args[1].toLowerCase(Locale.ROOT);
            if (mode.equals("clear")) {
               this.config.set("area.enabled", false);
               this.save();
               this.send(sender, "&aEigener Parkour-Bereich entfernt (Standard-Radius um Startpunkt aktiv).");
               return;
            }
            if (!(sender instanceof Player p)) {
               this.send(sender, "&cNur Spieler können Bereichspunkte setzen.");
               return;
            }
            if (!mode.equals("pos1") && !mode.equals("pos2")) {
               this.send(sender, "&7Verwendung: &f/parkouradmin setarea <pos1|pos2|clear>");
               return;
            }
            Location loc = p.getLocation();
            this.config.set("area." + mode + ".world", loc.getWorld().getName());
            this.config.set("area." + mode + ".x", loc.getBlockX());
            this.config.set("area." + mode + ".y", loc.getBlockY());
            this.config.set("area." + mode + ".z", loc.getBlockZ());
            boolean bothSet = !this.config.getString("area.pos1.world", "").isBlank()
               && !this.config.getString("area.pos2.world", "").isBlank();
            this.config.set("area.enabled", bothSet);
            this.save();
            this.send(p, "&aParkour-Bereich &e" + mode.toUpperCase(Locale.ROOT) + " &agesetzt auf &f"
               + loc.getBlockX() + ", " + loc.getBlockY() + ", " + loc.getBlockZ()
               + (bothSet ? " &8(&aBereich aktiv&8)" : " &8(&7setze noch den zweiten Punkt&8)"));
            return;
         }
         case "setscore": {
            if (args.length < 3) {
               this.send(sender, "&7Verwendung: &f/parkouradmin setscore <Spieler> <Sprünge>");
               return;
            }
            int score;
            try {
               score = Integer.parseInt(args[2]);
            } catch (NumberFormatException ex) {
               this.send(sender, "&cUngültige Zahl: &f" + args[2]);
               return;
            }
            if (score < 0) {
               this.send(sender, "&cDie Zahl darf nicht negativ sein.");
               return;
            }
            OfflinePlayer target = Bukkit.getPlayerExact(args[1]);
            if (target == null) target = Bukkit.getOfflinePlayer(args[1]);
            String tName = target.getName() != null ? target.getName() : args[1];
            this.adminSetScore(target.getUniqueId(), tName, score);
            this.send(sender, "&aParkour-Rekord von &e" + tName + " &agesetzt auf &a" + score + " Sprünge&a.");
            return;
         }
         case "remove":
         case "delete":
         case "clear": {
            this.handleAdminRemove(sender, args);
            return;
         }
         case "reset": {
            if (args.length < 2) {
               this.send(sender, "&7Verwendung: &f/parkouradmin reset <Spieler|all>");
               return;
            }
            if (args[1].equalsIgnoreCase("all")) {
               this.adminResetAll();
               this.send(sender, "&aAlle Parkour-Rekorde wurden zurückgesetzt.");
               return;
            }
            OfflinePlayer target = Bukkit.getPlayerExact(args[1]);
            if (target == null) target = Bukkit.getOfflinePlayer(args[1]);
            String tName = target.getName() != null ? target.getName() : args[1];
            this.adminDeleteScore(target.getUniqueId());
            this.send(sender, "&aParkour-Rekord von &e" + tName + " &agelöscht.");
            return;
         }
         case "info": {
            Location start = this.getStartLocation();
            Location plateReturn = this.getPlateReturnLocation();
            this.send(sender, "&a&lParkour-Status:");
            if (this.config.getBoolean("area.enabled", false)) {
               this.send(sender, "&7Luft-Bereich: &aAktiv &8(" + this.config.getString("area.pos1.world", "?") + ": "
                  + this.config.getInt("area.pos1.x") + "," + this.config.getInt("area.pos1.y") + "," + this.config.getInt("area.pos1.z")
                  + " bis " + this.config.getInt("area.pos2.x") + "," + this.config.getInt("area.pos2.y") + "," + this.config.getInt("area.pos2.z") + ")");
            } else {
               this.send(sender, "&7Luft-Bereich: &7Standard-Radius (" + this.config.getInt("area.default-radius", 35) + " Blöcke)");
            }
            this.send(sender, "&7Start-Druckplatten &8(&f" + this.getStartPlateMaterial().name().toLowerCase(Locale.ROOT) + "&8)&7: &6" + this.startPlateKeys.size());
            this.send(sender, "&7Platten-Rückpunkt (/pk setreturn): " + (plateReturn == null
               ? "&7Nicht gesetzt (Druckplatten-Position)"
               : "&f" + plateReturn.getWorld().getName() + " (" + plateReturn.getBlockX() + ", " + plateReturn.getBlockY() + ", " + plateReturn.getBlockZ() + ")"));
            if (start != null) {
               this.send(sender, "&7Legacy-Startpunkt: &f" + start.getWorld().getName()
                  + " (" + start.getBlockX() + ", " + start.getBlockY() + ", " + start.getBlockZ() + ")");
            }
            this.send(sender, "&7Speicher: " + (this.dbActive && this.dbCfg != null
               ? "&aMySqlPlayerBridge &8(" + this.dbCfg.table() + ")"
               : "&7Lokal (scores.yml)"));
            this.send(sender, "&7Aktive Läufe: &e" + this.activeRuns.size() + " &8| &7Spieler mit Rekord: &f" + this.scores.size());
            return;
         }
         case "reload": {
            this.reloadFeature();
            this.send(sender, "&aParkour-Konfiguration neu geladen.");
            return;
         }
         default:
            this.send(sender, "&7Verwendung: &f/parkouradmin <setstart|giveplate|setreturn|setarea|remove <start|return|area|plate|score|all>|setscore|reset|info|reload>");
      }
   }

   private void handleAdminRemove(CommandSender sender, String[] args) {
      if (args.length < 2) {
         this.send(sender, "&7Verwendung: &f/parkouradmin remove <start|return|area|plate [here|all|Koordinaten]|score <Spieler|all>|all>");
         return;
      }
      String target = args[1].toLowerCase(Locale.ROOT);
      switch (target) {
         case "return":
         case "rueckpunkt":
         case "rückpunkt":
         case "back":
         case "exit": {
            this.clearPlateReturnLocation();
            this.send(sender, "&aParkour-Rückpunkt (für Druckplatten-Starts) wurde entfernt.");
            return;
         }
         case "start":
         case "startpunkt": {
            this.config.set("start.world", "");
            this.save();
            this.spawnStartHolograms();
            this.send(sender, "&aParkour-Startpunkt wurde entfernt.");
            return;
         }
         case "area":
         case "bereich": {
            this.config.set("area.enabled", false);
            this.config.set("area.pos1.world", "");
            this.config.set("area.pos2.world", "");
            this.save();
            this.send(sender, "&aParkour-Luftbereich (POS1 & POS2) wurde entfernt.");
            return;
         }
         case "plate":
         case "platte":
         case "plates":
         case "platten": {
            String mode = args.length >= 3 ? args[2] : "here";
            if (mode.equalsIgnoreCase("all") || mode.equalsIgnoreCase("alle")) {
               int count = this.startPlateKeys.size();
               for (String key : new ArrayList<>(this.startPlateKeys)) {
                  Location loc = this.parsePlateKeyLocation(key);
                  if (loc != null && this.isRemovablePlateMaterial(loc.getBlock().getType())) {
                     loc.getBlock().setType(Material.AIR, false);
                  }
               }
               this.startPlateKeys.clear();
               this.saveStartPlatesToConfig();
               this.spawnStartHolograms();
               this.send(sender, "&aAlle &6" + count + " &aParkour-Start-Druckplatten wurden entfernt.");
               return;
            }
            if (this.startPlateKeys.contains(mode)) {
               this.removePlateByKey(mode);
               this.send(sender, "&aParkour-Start-Druckplatte &f" + mode + " &awurde entfernt.");
               return;
            }
            if (!(sender instanceof Player p)) {
               this.send(sender, "&7Verwendung: &f/parkouradmin remove plate <all|Welt:X:Y:Z>");
               return;
            }
            String foundKey = this.findNearestPlateKey(p);
            if (foundKey == null) {
               this.send(p, "&cKeine registrierte Start-Druckplatte an deiner Position oder im Blickfeld gefunden. &8(Alle löschen: &f/pkadmin remove plate all&8)");
               return;
            }
            this.removePlateByKey(foundKey);
            this.send(p, "&aParkour-Start-Druckplatte &f" + foundKey + " &awurde entfernt.");
            return;
         }
         case "score":
         case "rekord":
         case "scores": {
            if (args.length < 3) {
               this.send(sender, "&7Verwendung: &f/parkouradmin remove score <Spieler|all>");
               return;
            }
            if (args[2].equalsIgnoreCase("all") || args[2].equalsIgnoreCase("alle")) {
               this.adminResetAll();
               this.send(sender, "&aAlle Parkour-Rekorde wurden vollständig gelöscht.");
               return;
            }
            OfflinePlayer op = Bukkit.getPlayerExact(args[2]);
            if (op == null) op = Bukkit.getOfflinePlayer(args[2]);
            String tName = op.getName() != null ? op.getName() : args[2];
            this.adminDeleteScore(op.getUniqueId());
            this.send(sender, "&aParkour-Rekord von &e" + tName + " &awurde gelöscht.");
            return;
         }
         case "all":
         case "alle": {
            int plates = this.startPlateKeys.size();
            for (String key : new ArrayList<>(this.startPlateKeys)) {
               Location loc = this.parsePlateKeyLocation(key);
               if (loc != null && this.isRemovablePlateMaterial(loc.getBlock().getType())) {
                  loc.getBlock().setType(Material.AIR, false);
               }
            }
            this.startPlateKeys.clear();
            this.config.set("start-plates", List.of());
            this.config.set("start.world", "");
            this.config.set("plate-return.world", "");
            this.config.set("area.enabled", false);
            this.config.set("area.pos1.world", "");
            this.config.set("area.pos2.world", "");
            this.save();
            this.spawnStartHolograms();
            this.send(sender, "&aStartpunkt, Rückpunkt, Luftbereich (POS1/POS2) und &6" + plates + " &aStart-Druckplatte(n) wurden entfernt. &8(Highscores bleiben erhalten.)");
            return;
         }
         default:
            this.send(sender, "&7Verwendung: &f/parkouradmin remove <start|return|area|plate [here|all|Koordinaten]|score <Spieler|all>|all>");
      }
   }

   private void removePlateByKey(String key) {
      this.startPlateKeys.remove(key);
      Location loc = this.parsePlateKeyLocation(key);
      if (loc != null && this.isRemovablePlateMaterial(loc.getBlock().getType())) {
         loc.getBlock().setType(Material.AIR, false);
      }
      this.saveStartPlatesToConfig();
      this.spawnStartHolograms();
   }

   private String findNearestPlateKey(Player player) {
      Block feet = player.getLocation().getBlock();
      String feetKey = new BlockPos(feet.getX(), feet.getY(), feet.getZ()).key(feet.getWorld().getName());
      if (this.startPlateKeys.contains(feetKey)) {
         return feetKey;
      }
      Block target = player.getTargetBlockExact(6);
      if (target != null) {
         String targetKey = new BlockPos(target.getX(), target.getY(), target.getZ()).key(target.getWorld().getName());
         if (this.startPlateKeys.contains(targetKey)) {
            return targetKey;
         }
      }
      String bestKey = null;
      double bestDistSq = 25.0; // max 5 Blöcke Radius
      Location pLoc = player.getLocation();
      for (String key : this.startPlateKeys) {
         Location loc = this.parsePlateKeyLocation(key);
         if (loc != null && loc.getWorld().equals(pLoc.getWorld())) {
            double dSq = loc.distanceSquared(pLoc);
            if (dSq <= bestDistSq) {
               bestDistSq = dSq;
               bestKey = key;
            }
         }
      }
      return bestKey;
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      String cmd = command.getName().toLowerCase(Locale.ROOT);
      String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
      List<String> out = new ArrayList<>();
      if (cmd.equals("parkouradmin")) {
         if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
            return List.of();
         }
         if (args.length == 1) {
            out.addAll(Arrays.asList("setstart", "giveplate", "setreturn", "setarea", "remove", "setscore", "reset", "info", "reload"));
         } else if (args.length == 2 && args[0].equalsIgnoreCase("setarea")) {
            out.addAll(Arrays.asList("pos1", "pos2", "clear"));
         } else if (args.length == 2 && (args[0].equalsIgnoreCase("remove") || args[0].equalsIgnoreCase("delete") || args[0].equalsIgnoreCase("clear"))) {
            out.addAll(Arrays.asList("start", "return", "area", "plate", "score", "all"));
         } else if (args.length == 3 && (args[0].equalsIgnoreCase("remove") || args[0].equalsIgnoreCase("delete") || args[0].equalsIgnoreCase("clear"))) {
            String sub = args[1].toLowerCase(Locale.ROOT);
            if (sub.equals("plate") || sub.equals("platte") || sub.equals("plates")) {
               out.add("here");
               out.add("all");
               out.addAll(this.startPlateKeys);
            } else if (sub.equals("score") || sub.equals("rekord") || sub.equals("scores")) {
               out.add("all");
               for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
            }
         } else if (args.length == 2 && (args[0].equalsIgnoreCase("giveplate") || args[0].equalsIgnoreCase("giveplatte") || args[0].equalsIgnoreCase("setstart"))) {
            for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
         } else if (args.length == 2 && (args[0].equalsIgnoreCase("setscore") || args[0].equalsIgnoreCase("reset"))) {
            if (args[0].equalsIgnoreCase("reset")) out.add("all");
            for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
         } else if (args.length == 3 && args[0].equalsIgnoreCase("setscore")) {
            out.addAll(Arrays.asList("10", "25", "50", "100"));
         }
      } else {
         boolean hasUse = this.hasFeaturePermission(sender, USE_PERMISSION);
         boolean hasAdmin = this.hasFeaturePermission(sender, ADMIN_PERMISSION);
         if (!hasUse && !hasAdmin) {
            return List.of();
         }
         if (args.length == 1) {
            if (hasUse) {
               out.addAll(Arrays.asList("start", "leave", "top", "stats"));
            }
            if (hasAdmin) {
               out.addAll(Arrays.asList("setstart", "setreturn", "removereturn"));
            }
         } else if (args.length == 2 && (args[0].equalsIgnoreCase("start") || args[0].equalsIgnoreCase("join") || args[0].equalsIgnoreCase("play"))) {
            out.add("normal");
            out.add("training");
            for (int lvl = 1; lvl <= ParkourEngine.MAX_DIFFICULTY_LEVEL; lvl++) {
               out.add(Integer.toString(lvl));
            }
         } else if (args.length == 2 && args[0].equalsIgnoreCase("setstart") && this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
            for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
         } else if (args.length == 2 && args[0].equalsIgnoreCase("top")) {
            out.addAll(Arrays.asList("gesamt", "woche"));
         } else if (args.length == 2 && args[0].equalsIgnoreCase("stats")) {
            for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
         }
      }
      out.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(prefix));
      return out;
   }
}
