package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.File;
import java.io.IOException;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.GameMode;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

/**
 * Cookie Clicker Feature (v5.6.3):
 * - Spieler klicken mit Linksklick auf registrierte Honigblöcke, um Cookies zu sammeln.
 * - Über jedem Honigblock schwebt ein personalisiertes Paper TextDisplay-Hologramm (ohne NMS).
 * - Starker Anti-AutoClicker-Schutz (CPS-Limit, Mindestintervall & Intervall-Konstanz-Erkennung).
 * - Vorbereitet für das Upgrade-System in v5.6.4.
 */
public final class CookieClickerFeature extends FeatureModule implements Listener, CommandExecutor, TabCompleter {

   public static final String ADMIN_PERMISSION = "system.cookieclicker.admin";
   public static final String USE_PERMISSION = "system.cookieclicker.use";
   public static final String ALERTS_PERMISSION = "system.cookieclicker.alerts";

   private final File dataFile = this.featureFile("data.yml");
   private final NamespacedKey blockItemKey;
   private final Map<BlockKey, BlockKey> blocks = new ConcurrentHashMap<>();
   private final Map<UUID, PlayerCookieData> players = new ConcurrentHashMap<>();
   private final Map<UUID, AutoClickerState> clickStates = new ConcurrentHashMap<>();
   private final Map<UUID, Map<BlockKey, TextDisplay>> playerHolograms = new ConcurrentHashMap<>();
   private final Map<UUID, Integer> comboCounters = new ConcurrentHashMap<>();
   private final Map<UUID, Long> lastComboTime = new ConcurrentHashMap<>();
   private final Map<UUID, Long> lastLockoutNotice = new ConcurrentHashMap<>();
   private final Map<UUID, Integer> lastHandledClickTick = new ConcurrentHashMap<>();

   private volatile boolean dirty;
   private BukkitTask hologramTask;
   private BukkitTask saveTask;

   public CookieClickerFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "cookieclicker");
      this.blockItemKey = new NamespacedKey(plugin, "cookie_clicker_block_item");
      ConfigDefaults.merge(plugin, this.config, "features/cookieclicker/config.yml");
      this.loadData();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      this.startTasks();
   }

   public void reloadFeature() {
      this.reload();
      ConfigDefaults.merge(this.plugin, this.config, "features/cookieclicker/config.yml");
      this.clearAllHolograms();
      this.stopTasks();
      if (this.isEnabled()) {
         this.startTasks();
         this.refreshAllHolograms();
      }
   }

   public void shutdown() {
      this.stopTasks();
      this.clearAllHolograms();
      this.saveDataNow();
   }

   private void startTasks() {
      this.stopTasks();
      if (!this.isEnabled()) {
         return;
      }
      this.hologramTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this::refreshAllHolograms, 20L, 40L);
      this.saveTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this.plugin, () -> {
         if (this.dirty) {
            this.saveDataNow();
         }
      }, 600L, 600L);
   }

   private void stopTasks() {
      if (this.hologramTask != null) {
         this.hologramTask.cancel();
         this.hologramTask = null;
      }
      if (this.saveTask != null) {
         this.saveTask.cancel();
         this.saveTask = null;
      }
   }

   // -------------------------------------------------------------------------
   // Public API (for Placeholders, Help, future v5.6.4 Upgrades)
   // -------------------------------------------------------------------------

   public long getCookies(UUID uuid) {
      if (uuid == null) {
         return 0L;
      }
      PlayerCookieData data = this.players.get(uuid);
      return data == null ? 0L : Math.max(0L, data.cookies);
   }

   public long getTotalClicks(UUID uuid) {
      if (uuid == null) {
         return 0L;
      }
      PlayerCookieData data = this.players.get(uuid);
      return data == null ? 0L : Math.max(0L, data.totalClicks);
   }

   public String formatCookies(long amount) {
      DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.GERMANY);
      DecimalFormat df = new DecimalFormat("#,##0", symbols);
      return df.format(Math.max(0L, amount));
   }

   public int getRank(UUID uuid) {
      if (uuid == null) {
         return 0;
      }
      long own = this.getCookies(uuid);
      if (own <= 0L) {
         return this.players.isEmpty() ? 1 : this.players.size() + 1;
      }
      int rank = 1;
      for (Map.Entry<UUID, PlayerCookieData> entry : this.players.entrySet()) {
         if (!entry.getKey().equals(uuid) && entry.getValue().cookies > own) {
            rank++;
         }
      }
      return rank;
   }

   /** Basis-Methode für Klickwert (vorbereitet für v5.6.4 Upgrades/Multiplikatoren). */
   public long cookiesPerClick(UUID uuid) {
      long base = Math.max(1L, this.config.getLong("clicker.base-cookies-per-click", 1L));
      PlayerCookieData data = this.players.get(uuid);
      double multiplier = data == null ? 1.0 : Math.max(1.0, data.multiplier);
      return Math.max(1L, Math.round(base * multiplier));
   }

   // -------------------------------------------------------------------------
   // Left-Click Interaction & Block Protection
   // -------------------------------------------------------------------------

   /** Liest den konfigurierten Cookie-Clicker-Blocktyp aus features/cookieclicker/config.yml (nur dort änderbar!). */
   public Material getConfiguredBlockMaterial() {
      String raw = this.config == null ? "HONEY_BLOCK" : this.config.getString("block.material", "HONEY_BLOCK");
      Material mat = raw == null ? null : Material.matchMaterial(raw.trim());
      return (mat != null && mat.isBlock() && !mat.isAir()) ? mat : Material.HONEY_BLOCK;
   }

   public boolean isAnyMatchingBlockEnabled() {
      return this.config == null || this.config.getBoolean("block.any-matching-block", true);
   }

   private boolean isCookieClickerBlock(Block block) {
      if (block == null) {
         return false;
      }
      Material targetMat = this.getConfiguredBlockMaterial();
      if (block.getType() != targetMat) {
         return false;
      }
      if (this.isAnyMatchingBlockEnabled()) {
         return true;
      }
      return this.blocks.containsKey(BlockKey.fromBlock(block));
   }

   @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
   public void onHoneyBlockClick(PlayerInteractEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      if (event.getHand() != EquipmentSlot.HAND || event.getAction() != Action.LEFT_CLICK_BLOCK) {
         return;
      }
      Block block = event.getClickedBlock();
      if (!this.isCookieClickerBlock(block)) {
         return;
      }
      BlockKey key = BlockKey.fromBlock(block);
      if (this.blocks.putIfAbsent(key, key) == null) {
         this.dirty = true;
      }

      Player player = event.getPlayer();
      event.setCancelled(true);
      event.setUseInteractedBlock(Event.Result.DENY);
      event.setUseItemInHand(Event.Result.DENY);
      this.resyncHoneyBlock(player, block);
      this.processCookieClickOncePerTick(player, block, key);
   }

   @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
   public void onHoneyBlockDamage(BlockDamageEvent event) {
      Block block = event.getBlock();
      if (!this.isCookieClickerBlock(block)) {
         return;
      }
      BlockKey key = BlockKey.fromBlock(block);
      if (this.blocks.putIfAbsent(key, key) == null) {
         this.dirty = true;
      }
      event.setCancelled(true);
      this.resyncHoneyBlock(event.getPlayer(), block);
      if (this.isEnabled()) {
         this.processCookieClickOncePerTick(event.getPlayer(), block, key);
      }
   }

   /**
    * Verhindert das Abbauen des Cookie-Clicker Blocks bei Linksklick (auch im Creative & Survival
    * trotz Härte 0.0 von Honigblöcken) und wertet einen ungefangenen Instant-Break als Cookie-Klick.
    */
   @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
   public void onBlockBreak(BlockBreakEvent event) {
      Block block = event.getBlock();
      if (!this.isCookieClickerBlock(block)) {
         return;
      }
      BlockKey key = BlockKey.fromBlock(block);
      if (this.blocks.putIfAbsent(key, key) == null) {
         this.dirty = true;
      }
      Player player = event.getPlayer();
      event.setCancelled(true);
      event.setDropItems(false);
      this.resyncHoneyBlock(player, block);
      if (this.isEnabled()) {
         this.processCookieClickOncePerTick(player, block, key);
      }
   }

   private void resyncHoneyBlock(Player player, Block block) {
      if (player == null || block == null) {
         return;
      }
      Location loc = block.getLocation();
      Material targetMat = this.getConfiguredBlockMaterial();
      try {
         player.sendBlockChange(loc, block.getBlockData());
         Bukkit.getScheduler().runTask(this.plugin, () -> {
            if (player.isOnline() && block.getType() == targetMat) {
               player.sendBlockChange(loc, block.getBlockData());
            }
         });
      } catch (Throwable ignored) {
      }
   }

   private void processCookieClickOncePerTick(Player player, Block block, BlockKey key) {
      int currentTick = Bukkit.getCurrentTick();
      Integer prevTick = this.lastHandledClickTick.put(player.getUniqueId(), currentTick);
      if (prevTick != null && prevTick == currentTick) {
         return;
      }

      if (!this.hasUsePermission(player)) {
         this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return;
      }

      long nowMs = System.currentTimeMillis();
      AutoClickerConfig acConfig = this.readAutoClickerConfig();
      AutoClickerState state = this.clickStates.computeIfAbsent(player.getUniqueId(), k -> new AutoClickerState());

      if (acConfig.enabled) {
         AutoClickerVerdict verdict = evaluateClick(state, nowMs, acConfig);
         if (verdict.blocked) {
            if (verdict.newlyFlagged) {
               this.handleAutoClickerDetected(player, verdict, acConfig);
            } else {
               this.notifyStillLockedOut(player, verdict.lockoutRemainingSeconds, nowMs);
            }
            return;
         }
      } else {
         state.recordTimestampOnly(nowMs);
      }

      // Valid click -> award cookies
      long gain = this.cookiesPerClick(player.getUniqueId());
      PlayerCookieData data = this.players.computeIfAbsent(player.getUniqueId(), k -> new PlayerCookieData(player.getName()));
      data.lastName = player.getName();
      data.cookies = safeAdd(data.cookies, gain);
      data.totalClicks = safeAdd(data.totalClicks, 1L);
      this.dirty = true;

      double cps = state.currentCps(nowMs);
      this.playClickEffects(player, block.getLocation(), gain, data.cookies, cps, nowMs);
      this.updateHologramForPlayer(player, key, block.getLocation());
   }

   /** Erstellt den platzierbaren Cookie-Clicker-Block (Blocktyp aus features/cookieclicker/config.yml). */
   @SuppressWarnings("deprecation")
   public ItemStack createCookieClickerBlockItem(int amount) {
      int safeAmount = Math.max(1, Math.min(64, amount));
      ItemStack stack = new ItemStack(this.getConfiguredBlockMaterial(), safeAmount);
      ItemMeta meta = stack.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(color("&6&l🍪 Cookie Clicker &8(Unzerstörbar)"));
         meta.setLore(List.of(
            color("&8&m----------------------------"),
            color("&7Platziere diesen Block in der Welt,"),
            color("&7um ihn &aautomatisch &7als Cookie Clicker"),
            color("&7inkl. Hologramm & Anti-AutoClicker zu nutzen!"),
            color("&8&m----------------------------"),
            color("&e▸ Linksklick: &fCookies sammeln (unzerstörbar!)"),
            color("&c▸ Entfernen (Admin): &f/cookieclicker remove")
         ));
         meta.addEnchant(Enchantment.UNBREAKING, 1, true);
         meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES);
         meta.getPersistentDataContainer().set(this.blockItemKey, PersistentDataType.BYTE, (byte) 1);
         stack.setItemMeta(meta);
      }
      return stack;
   }

   public boolean isCookieClickerBlockItem(ItemStack item) {
      if (item == null || item.getType() != this.getConfiguredBlockMaterial() || !item.hasItemMeta()) {
         return false;
      }
      ItemMeta meta = item.getItemMeta();
      return meta != null && meta.getPersistentDataContainer().has(this.blockItemKey, PersistentDataType.BYTE);
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onCookieBlockPlace(BlockPlaceEvent event) {
      Block placed = event.getBlockPlaced();
      Material targetMat = this.getConfiguredBlockMaterial();
      boolean isMarkedItem = this.isCookieClickerBlockItem(event.getItemInHand());
      if (!isMarkedItem && (!this.isAnyMatchingBlockEnabled() || placed.getType() != targetMat)) {
         return;
      }
      Player player = event.getPlayer();
      if (!this.isEnabled()) {
         if (isMarkedItem) {
            event.setCancelled(true);
            this.sendPath(player, "messages.disabled", "&cDer Cookie Clicker ist derzeit deaktiviert.");
         }
         return;
      }
      if (!PermissionUtil.hasSystemPermission(this.plugin, player, ADMIN_PERMISSION)) {
         event.setCancelled(true);
         this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return;
      }

      BlockKey key = BlockKey.fromBlock(placed);
      this.blocks.put(key, key);
      this.dirty = true;
      this.saveDataNow();
      Bukkit.getScheduler().runTask(this.plugin, this::refreshAllHolograms);
      player.playSound(placed.getLocation().add(0.5, 0.5, 0.5), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.35f);
      this.send(player, this.formattedText(
         "messages.block-placed",
         "&aCookie-Clicker Block bei &e%location% &aplatziert & automatisch verbunden!",
         "%location%", key.display()
      ));
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onEntityExplode(EntityExplodeEvent event) {
      event.blockList().removeIf(this::isCookieClickerBlock);
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onBlockExplode(BlockExplodeEvent event) {
      event.blockList().removeIf(this::isCookieClickerBlock);
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onPistonExtend(BlockPistonExtendEvent event) {
      for (Block b : event.getBlocks()) {
         if (this.isCookieClickerBlock(b)) {
            event.setCancelled(true);
            return;
         }
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onPistonRetract(BlockPistonRetractEvent event) {
      for (Block b : event.getBlocks()) {
         if (this.isCookieClickerBlock(b)) {
            event.setCancelled(true);
            return;
         }
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onBlockBurn(BlockBurnEvent event) {
      if (this.isCookieClickerBlock(event.getBlock())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onBlockFade(BlockFadeEvent event) {
      if (this.isCookieClickerBlock(event.getBlock())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onEntityChangeBlock(EntityChangeBlockEvent event) {
      if (this.isCookieClickerBlock(event.getBlock())) {
         event.setCancelled(true);
      }
   }

   @EventHandler
   public void onQuit(PlayerQuitEvent event) {
      UUID id = event.getPlayer().getUniqueId();
      this.removePlayerHolograms(id);
      this.clickStates.remove(id);
      this.comboCounters.remove(id);
      this.lastComboTime.remove(id);
      this.lastLockoutNotice.remove(id);
      this.lastHandledClickTick.remove(id);
   }

   private void playClickEffects(Player player, Location blockLoc, long gain, long totalCookies, double cps, long nowMs) {
      if (this.config.getBoolean("clicker.sound.enabled", true)) {
         long prev = this.lastComboTime.getOrDefault(player.getUniqueId(), 0L);
         int combo = (nowMs - prev <= 1200L) ? Math.min(20, this.comboCounters.getOrDefault(player.getUniqueId(), 0) + 1) : 0;
         this.comboCounters.put(player.getUniqueId(), combo);
         this.lastComboTime.put(player.getUniqueId(), nowMs);

         float vol = (float) this.config.getDouble("clicker.sound.volume", 0.65);
         float basePitch = (float) this.config.getDouble("clicker.sound.base-pitch", 1.0);
         float maxPitch = (float) this.config.getDouble("clicker.sound.max-pitch", 1.85);
         float pitch = Math.min(maxPitch, basePitch + (combo * 0.045f));
         Sound sound = this.resolveSound(this.config.getString("clicker.sound.name", "entity.item.pickup"));
         if (sound != null) {
            player.playSound(blockLoc.clone().add(0.5, 0.8, 0.5), sound, vol, pitch);
         }
      }

      if (this.config.getBoolean("clicker.particles.enabled", true)) {
         Location center = blockLoc.clone().add(0.5, 1.05, 0.5);
         try {
            player.spawnParticle(Particle.ITEM, center, 6, 0.25, 0.15, 0.25, 0.06, new ItemStack(Material.COOKIE));
            player.spawnParticle(Particle.WAX_ON, center, 4, 0.3, 0.2, 0.3, 0.02);
         } catch (Throwable ignored) {
         }
      }

      if (this.config.getBoolean("clicker.actionbar.enabled", true)) {
         String raw = this.config.getString("clicker.actionbar.format",
            "&6&l🍪 +%gain% Cookie &8│ &eGesamt: &f&l%cookies% &8│ &7%cps% CPS");
         String formatted = raw
            .replace("%gain%", this.formatCookies(gain))
            .replace("%cookies%", this.formatCookies(totalCookies))
            .replace("%cps%", String.format(Locale.US, "%.1f", cps));
         player.sendActionBar(this.component(formatted));
      }
   }

   private void handleAutoClickerDetected(Player player, AutoClickerVerdict verdict, AutoClickerConfig cfg) {
      String msg = this.formattedText(
         "messages.autoclicker-blocked",
         "&c&lAUTO-CLICKER ERKANNT! &7Deine Klicks wurden als Cheat blockiert (&c%reason%&7). Sperre: &e%seconds%s&7.",
         "%reason%", verdict.reason,
         "%seconds%", Long.toString(verdict.lockoutRemainingSeconds)
      );
      this.send(player, msg);
      player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 0.8f);
      this.lastLockoutNotice.put(player.getUniqueId(), System.currentTimeMillis());

      String alert = this.formattedText(
         "messages.staff-alert",
         "&4[Anti-AutoClicker] &e%player% &7wurde am Cookie Clicker blockiert &8(&c%reason% &8• &f%cps% CPS &8• &fσ=%stddev%ms&8)",
         "%player%", player.getName(),
         "%reason%", verdict.reason,
         "%cps%", String.format(Locale.US, "%.1f", verdict.cps),
         "%stddev%", String.format(Locale.US, "%.1f", verdict.stddevMs)
      );

      if (cfg.logToConsole) {
         this.plugin.getLogger().warning("[CookieClicker Anti-AutoClicker] " + player.getName()
            + " blockiert (" + verdict.reason + ", CPS=" + String.format(Locale.US, "%.1f", verdict.cps)
            + ", stddev=" + String.format(Locale.US, "%.1f", verdict.stddevMs) + "ms, Verstoß #" + verdict.violations + ")");
      }

      if (cfg.notifyStaff) {
         for (Player online : Bukkit.getOnlinePlayers()) {
            if (PermissionUtil.hasSystemPermission(this.plugin, online, ALERTS_PERMISSION)
               || PermissionUtil.hasSystemPermission(this.plugin, online, "system.anticheat.alerts")
               || PermissionUtil.hasSystemPermission(this.plugin, online, ADMIN_PERMISSION)) {
               this.send(online, alert);
            }
         }
      }

      if (cfg.punishAfterViolations > 0 && verdict.violations >= cfg.punishAfterViolations && !cfg.punishCommand.isBlank()) {
         String cmd = cfg.punishCommand.replace("%player%", player.getName());
         Bukkit.getScheduler().runTask(this.plugin, () -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
      }
   }

   private void notifyStillLockedOut(Player player, long remainingSeconds, long nowMs) {
      long last = this.lastLockoutNotice.getOrDefault(player.getUniqueId(), 0L);
      if (nowMs - last < 2000L) {
         return;
      }
      this.lastLockoutNotice.put(player.getUniqueId(), nowMs);
      this.send(player, this.formattedText(
         "messages.locked-out",
         "&cDu bist wegen Auto-Clicker-Verdachts noch &e%seconds%s &cfür den Cookie Clicker gesperrt.",
         "%seconds%", Long.toString(Math.max(1L, remainingSeconds))
      ));
   }

   // -------------------------------------------------------------------------
   // Anti-AutoClicker Core Engine (pure & unit-testable!)
   // -------------------------------------------------------------------------

   public record AutoClickerConfig(
      boolean enabled,
      int maxCps,
      long minIntervalMs,
      boolean consistencyEnabled,
      int sampleSize,
      double maxMeanIntervalMs,
      double minStddevMs,
      double maxTightClusterRatio,
      int lockoutSeconds,
      boolean escalateLockout,
      int maxLockoutSeconds,
      boolean notifyStaff,
      boolean logToConsole,
      int punishAfterViolations,
      String punishCommand
   ) {
      public static AutoClickerConfig defaults() {
         return new AutoClickerConfig(
            true, 14, 45L, true, 12, 230.0, 9.5, 0.85,
            15, true, 120, true, true, 0, ""
         );
      }
   }

   public record AutoClickerVerdict(
      boolean blocked,
      boolean newlyFlagged,
      String reason,
      double cps,
      double stddevMs,
      long lockoutRemainingSeconds,
      int violations
   ) {
      static AutoClickerVerdict allowed(double cps) {
         return new AutoClickerVerdict(false, false, "", cps, 0.0, 0L, 0);
      }
   }

   public static final class AutoClickerState {
      private final Deque<Long> recentClicks = new ArrayDeque<>(32);
      private final Deque<Long> recentIntervals = new ArrayDeque<>(32);
      private long lastClickMs = 0L;
      private long lockedUntilMs = 0L;
      private int violations = 0;

      void recordTimestampOnly(long nowMs) {
         this.recentClicks.addLast(nowMs);
         while (!this.recentClicks.isEmpty() && nowMs - this.recentClicks.peekFirst() > 1000L) {
            this.recentClicks.removeFirst();
         }
         this.lastClickMs = nowMs;
      }

      double currentCps(long nowMs) {
         while (!this.recentClicks.isEmpty() && nowMs - this.recentClicks.peekFirst() > 1000L) {
            this.recentClicks.removeFirst();
         }
         return this.recentClicks.size();
      }
   }

   /**
    * Evaluates a click timestamp against CPS limits, minimum click intervals, and
    * machine-like interval consistency (detects macro/auto-clickers even at 6-12 CPS).
    */
   public static AutoClickerVerdict evaluateClick(AutoClickerState state, long nowMs, AutoClickerConfig cfg) {
      if (state.lockedUntilMs > nowMs) {
         long remSec = (long) Math.ceil((state.lockedUntilMs - nowMs) / 1000.0);
         return new AutoClickerVerdict(true, false, "Gesperrt", state.currentCps(nowMs), 0.0, remSec, state.violations);
      }

      long interval = state.lastClickMs > 0L ? (nowMs - state.lastClickMs) : -1L;

      // 1) Sub-human burst interval check (ignoring duplicate packet timestamps <= 0)
      if (interval >= 0L && interval < cfg.minIntervalMs) {
         // Record timestamp so CPS also catches rapid bursts
         state.recentClicks.addLast(nowMs);
         while (!state.recentClicks.isEmpty() && nowMs - state.recentClicks.peekFirst() > 1000L) {
            state.recentClicks.removeFirst();
         }
         double cps = state.recentClicks.size();
         if (cps > cfg.maxCps || interval < Math.max(15L, cfg.minIntervalMs / 2L)) {
            return flagViolation(state, nowMs, cfg, "Unmenschliches Klick-Intervall (" + interval + "ms)", cps, 0.0);
         }
         // Drop single accidental double-click silently without awarding cookie
         return new AutoClickerVerdict(true, false, "Zu schnell", cps, 0.0, 0L, state.violations);
      }

      state.recentClicks.addLast(nowMs);
      while (!state.recentClicks.isEmpty() && nowMs - state.recentClicks.peekFirst() > 1000L) {
         state.recentClicks.removeFirst();
      }
      double cps = state.recentClicks.size();

      // Reset interval history if player paused clicking for > 1.5s
      if (interval > 1500L) {
         state.recentIntervals.clear();
      } else if (interval > 0L) {
         state.recentIntervals.addLast(interval);
         int maxSamples = Math.max(6, cfg.sampleSize);
         while (state.recentIntervals.size() > maxSamples) {
            state.recentIntervals.removeFirst();
         }
      }
      state.lastClickMs = nowMs;

      // 2) Max CPS check
      if (cps > cfg.maxCps) {
         return flagViolation(state, nowMs, cfg, "CPS-Limit überschritten (" + (int) cps + "/" + cfg.maxCps + " CPS)", cps, 0.0);
      }

      // 3) Robotic / Macro interval consistency check (catches steady 8-12 CPS auto-clickers!)
      if (cfg.consistencyEnabled && state.recentIntervals.size() >= Math.max(6, cfg.sampleSize)) {
         int n = state.recentIntervals.size();
         long[] arr = new long[n];
         int idx = 0;
         double sum = 0.0;
         for (long v : state.recentIntervals) {
            arr[idx++] = v;
            sum += v;
         }
         double mean = sum / n;
         if (mean <= cfg.maxMeanIntervalMs) {
            double variance = 0.0;
            for (long v : arr) {
               double diff = v - mean;
               variance += diff * diff;
            }
            double stddev = Math.sqrt(variance / n);

            Arrays.sort(arr);
            long median = arr[n / 2];
            int tightCount = 0;
            for (long v : arr) {
               if (Math.abs(v - median) <= 4L) {
                  tightCount++;
               }
            }
            double tightRatio = (double) tightCount / n;

            if (stddev <= cfg.minStddevMs || tightRatio >= cfg.maxTightClusterRatio) {
               state.recentIntervals.clear();
               return flagViolation(
                  state, nowMs, cfg,
                  "Konstantes Auto-Clicker-Muster",
                  Math.max(cps, 1000.0 / Math.max(1.0, mean)),
                  stddev
               );
            }
         }
      }

      return AutoClickerVerdict.allowed(cps);
   }

   private static AutoClickerVerdict flagViolation(
      AutoClickerState state,
      long nowMs,
      AutoClickerConfig cfg,
      String reason,
      double cps,
      double stddevMs
   ) {
      state.violations++;
      long lockoutSec = Math.max(1, cfg.lockoutSeconds);
      if (cfg.escalateLockout && state.violations > 1) {
         long factor = 1L << Math.min(4, state.violations - 1);
         lockoutSec = Math.min(Math.max(lockoutSec, cfg.maxLockoutSeconds), lockoutSec * factor);
      }
      state.lockedUntilMs = nowMs + (lockoutSec * 1000L);
      state.recentClicks.clear();
      state.recentIntervals.clear();
      return new AutoClickerVerdict(true, true, reason, cps, stddevMs, lockoutSec, state.violations);
   }

   private AutoClickerConfig readAutoClickerConfig() {
      return new AutoClickerConfig(
         this.config.getBoolean("anti-autoclicker.enabled", true),
         Math.max(4, this.config.getInt("anti-autoclicker.max-cps", 14)),
         Math.max(15L, this.config.getLong("anti-autoclicker.min-interval-ms", 45L)),
         this.config.getBoolean("anti-autoclicker.consistency-check.enabled", true),
         Math.max(6, this.config.getInt("anti-autoclicker.consistency-check.sample-size", 12)),
         Math.max(50.0, this.config.getDouble("anti-autoclicker.consistency-check.max-mean-interval-ms", 230.0)),
         Math.max(1.0, this.config.getDouble("anti-autoclicker.consistency-check.min-stddev-ms", 9.5)),
         Math.max(0.5, Math.min(1.0, this.config.getDouble("anti-autoclicker.consistency-check.max-tight-cluster-ratio", 0.85))),
         Math.max(1, this.config.getInt("anti-autoclicker.lockout-seconds", 15)),
         this.config.getBoolean("anti-autoclicker.escalate-lockout", true),
         Math.max(10, this.config.getInt("anti-autoclicker.max-lockout-seconds", 120)),
         this.config.getBoolean("anti-autoclicker.notify-staff", true),
         this.config.getBoolean("anti-autoclicker.log-to-console", true),
         Math.max(0, this.config.getInt("anti-autoclicker.punish-after-violations", 0)),
         this.config.getString("anti-autoclicker.punish-command", "")
      );
   }

   // -------------------------------------------------------------------------
   // Per-Player Paper TextDisplay Holograms (No NMS, Non-Persistent!)
   // -------------------------------------------------------------------------

   private void refreshAllHolograms() {
      if (!this.isEnabled() || !this.config.getBoolean("hologram.enabled", true)) {
         this.clearAllHolograms();
         return;
      }
      double viewDist = Math.max(4.0, this.config.getDouble("hologram.view-distance", 24.0));
      double viewDistSq = viewDist * viewDist;

      Set<UUID> onlineIds = new HashSet<>();
      for (Player player : Bukkit.getOnlinePlayers()) {
         onlineIds.add(player.getUniqueId());
         Location pLoc = player.getLocation();
         World pWorld = pLoc.getWorld();
         if (pWorld == null) {
            continue;
         }

         Map<BlockKey, TextDisplay> displays = this.playerHolograms.computeIfAbsent(player.getUniqueId(), k -> new HashMap<>());
         // Cleanup displays for blocks no longer registered or out of range
         Iterator<Map.Entry<BlockKey, TextDisplay>> it = displays.entrySet().iterator();
         while (it.hasNext()) {
            Map.Entry<BlockKey, TextDisplay> entry = it.next();
            BlockKey key = entry.getKey();
            TextDisplay td = entry.getValue();
            if (!this.blocks.containsKey(key) || td == null || !td.isValid() || !key.world.equals(pWorld.getName())) {
               if (td != null && td.isValid()) {
                  td.remove();
               }
               it.remove();
               continue;
            }
            double dx = (key.x + 0.5) - pLoc.getX();
            double dy = (key.y + 1.0) - pLoc.getY();
            double dz = (key.z + 0.5) - pLoc.getZ();
            if (dx * dx + dy * dy + dz * dz > viewDistSq) {
               td.remove();
               it.remove();
            }
         }

         for (BlockKey key : this.blocks.keySet()) {
            if (!key.world.equals(pWorld.getName())) {
               continue;
            }
            double dx = (key.x + 0.5) - pLoc.getX();
            double dy = (key.y + 1.0) - pLoc.getY();
            double dz = (key.z + 0.5) - pLoc.getZ();
            if (dx * dx + dy * dy + dz * dz > viewDistSq) {
               continue;
            }
            if (!pWorld.isChunkLoaded(key.x >> 4, key.z >> 4)) {
               continue;
            }
            Location blockLoc = new Location(pWorld, key.x, key.y, key.z);
            this.updateHologramForPlayer(player, key, blockLoc);
         }
      }

      // Remove holograms for any offline player
      for (UUID id : new ArrayList<>(this.playerHolograms.keySet())) {
         if (!onlineIds.contains(id)) {
            this.removePlayerHolograms(id);
         }
      }
   }

   private void updateHologramForPlayer(Player player, BlockKey key, Location blockLoc) {
      if (!this.config.getBoolean("hologram.enabled", true) || blockLoc.getWorld() == null) {
         return;
      }
      Map<BlockKey, TextDisplay> displays = this.playerHolograms.computeIfAbsent(player.getUniqueId(), k -> new HashMap<>());
      TextDisplay display = displays.get(key);
      double yOffset = this.config.getDouble("hologram.y-offset", 1.45);
      Location targetLoc = new Location(blockLoc.getWorld(), key.x + 0.5, key.y + yOffset, key.z + 0.5);

      if (display == null || !display.isValid()) {
         try {
            display = blockLoc.getWorld().spawn(targetLoc, TextDisplay.class, td -> {
               td.setPersistent(false);
               td.setVisibleByDefault(false);
               td.setBillboard(Display.Billboard.CENTER);
               td.setShadowed(true);
               td.setAlignment(TextDisplay.TextAlignment.CENTER);
               td.setLineWidth(260);
               Color bg = parseArgbColor(this.config.getString("hologram.background-argb", "B412141A"));
               if (bg != null) {
                  td.setBackgroundColor(bg);
               }
            });
            player.showEntity(this.plugin, display);
            displays.put(key, display);
         } catch (Throwable throwable) {
            return;
         }
      }

      display.text(this.buildHologramComponent(player));
   }

   private Component buildHologramComponent(Player player) {
      List<String> lines = this.config.getStringList("hologram.lines");
      if (lines.isEmpty()) {
         lines = List.of(
            "&6&l✦ COOKIE CLICKER ✦",
            "&eDeine Cookies: &f&l%cookies%",
            "&a&l» Linksklick auf den Honigblock! «"
         );
      }

      long cookies = this.getCookies(player.getUniqueId());
      long clicks = this.getTotalClicks(player.getUniqueId());
      int rank = this.getRank(player.getUniqueId());
      AutoClickerState st = this.clickStates.get(player.getUniqueId());
      double cps = st == null ? 0.0 : st.currentCps(System.currentTimeMillis());

      Component result = Component.empty();
      for (int i = 0; i < lines.size(); i++) {
         String line = lines.get(i)
            .replace("%player%", player.getName())
            .replace("%cookies%", this.formatCookies(cookies))
            .replace("%clicks%", this.formatCookies(clicks))
            .replace("%rank%", Integer.toString(rank))
            .replace("%cps%", String.format(Locale.US, "%.1f", cps));
         if (i > 0) {
            result = result.append(Component.newline());
         }
         result = result.append(this.component(line));
      }
      return result;
   }

   private void removePlayerHolograms(UUID playerId) {
      Map<BlockKey, TextDisplay> displays = this.playerHolograms.remove(playerId);
      if (displays != null) {
         for (TextDisplay td : displays.values()) {
            if (td != null && td.isValid()) {
               td.remove();
            }
         }
      }
   }

   private void removeBlockHolograms(BlockKey key) {
      for (Map<BlockKey, TextDisplay> displays : this.playerHolograms.values()) {
         TextDisplay td = displays.remove(key);
         if (td != null && td.isValid()) {
            td.remove();
         }
      }
   }

   private void clearAllHolograms() {
      for (UUID id : new ArrayList<>(this.playerHolograms.keySet())) {
         this.removePlayerHolograms(id);
      }
      this.playerHolograms.clear();
   }

   private static Color parseArgbColor(String hex) {
      if (hex == null || hex.isBlank()) {
         return Color.fromARGB(180, 18, 20, 26);
      }
      String clean = hex.trim().replace("#", "");
      try {
         if (clean.length() == 8) {
            int a = Integer.parseInt(clean.substring(0, 2), 16);
            int r = Integer.parseInt(clean.substring(2, 4), 16);
            int g = Integer.parseInt(clean.substring(4, 6), 16);
            int b = Integer.parseInt(clean.substring(6, 8), 16);
            return Color.fromARGB(a, r, g, b);
         }
         if (clean.length() == 6) {
            int r = Integer.parseInt(clean.substring(0, 2), 16);
            int g = Integer.parseInt(clean.substring(2, 4), 16);
            int b = Integer.parseInt(clean.substring(4, 6), 16);
            return Color.fromARGB(180, r, g, b);
         }
      } catch (NumberFormatException ignored) {
      }
      return Color.fromARGB(180, 18, 20, 26);
   }

   // -------------------------------------------------------------------------
   // Commands: /cookieclicker, /cookies, /cookietop
   // -------------------------------------------------------------------------

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDer Cookie Clicker ist derzeit deaktiviert.");
         return true;
      }

      String cmd = command.getName().toLowerCase(Locale.ROOT);
      if (cmd.equals("cookies")) {
         this.handleCookiesCommand(sender, args);
         return true;
      }
      if (cmd.equals("cookietop")) {
         this.handleCookieTop(sender);
         return true;
      }

      // /cookieclicker (admin management)
      if (!PermissionUtil.hasSystemPermission(this.plugin, sender, ADMIN_PERMISSION)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return true;
      }

      String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
      switch (sub) {
         case "giveblock", "block", "item" -> this.handleGiveBlock(sender, args);
         case "set" -> this.handleSetBlock(sender, args);
         case "remove", "del", "delete" -> this.handleRemoveBlock(sender);
         case "list" -> this.handleListBlocks(sender);
         case "give" -> this.handleAdminModifyCookies(sender, args, "give");
         case "setcookies" -> this.handleAdminModifyCookies(sender, args, "set");
         case "reset" -> this.handleAdminResetCookies(sender, args);
         case "reload" -> {
            this.reloadFeature();
            this.sendPath(sender, "messages.reloaded", "&aCookie-Clicker Konfiguration wurde neu geladen.");
         }
         default -> {
            this.send(sender, "&6&lCookie Clicker Admin-Befehle:");
            this.send(sender, "&e/cookieclicker giveblock [Spieler] [Menge] &8- &7Gibt einen platzierbaren Cookie-Clicker Honigblock");
            this.send(sender, "&e/cookieclicker set [here] &8- &7Registriert den angeschauten Honigblock (oder platziert einen)");
            this.send(sender, "&e/cookieclicker remove &8- &7Entfernt den angeschauten Cookie-Clicker Block");
            this.send(sender, "&e/cookieclicker list &8- &7Listet alle Cookie-Clicker Blöcke auf");
            this.send(sender, "&e/cookieclicker give <Spieler> <Menge> &8- &7Gibt einem Spieler Cookies");
            this.send(sender, "&e/cookieclicker setcookies <Spieler> <Menge> &8- &7Setzt die Cookies eines Spielers");
            this.send(sender, "&e/cookieclicker reset <Spieler> &8- &7Setzt Cookies eines Spielers auf 0");
            this.send(sender, "&e/cookieclicker reload &8- &7Lädt Konfiguration & Hologramme neu");
         }
      }
      return true;
   }

   private void handleGiveBlock(CommandSender sender, String[] args) {
      Player target;
      int amount = 1;
      if (args.length < 2) {
         if (!(sender instanceof Player self)) {
            this.send(sender, "&7Verwendung: &f/cookieclicker giveblock <Spieler> [Menge]");
            return;
         }
         target = self;
      } else {
         target = Bukkit.getPlayerExact(args[1]);
         if (target == null) {
            this.send(sender, "&cSpieler &e" + args[1] + " &cist aktuell nicht online.");
            return;
         }
         if (args.length >= 3) {
            try {
               amount = Math.max(1, Math.min(64, Integer.parseInt(args[2])));
            } catch (NumberFormatException ex) {
               this.send(sender, "&cBitte gib eine gültige Anzahl zwischen 1 und 64 an.");
               return;
            }
         }
      }

      ItemStack blockItem = this.createCookieClickerBlockItem(amount);
      Map<Integer, ItemStack> overflow = target.getInventory().addItem(blockItem);
      for (ItemStack extra : overflow.values()) {
         target.getWorld().dropItemNaturally(target.getLocation(), extra);
      }
      target.playSound(target.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.8f, 1.2f);
      this.send(sender, this.formattedText(
         "messages.block-given",
         "&aDu hast &e%player% &a%amount%x &6Cookie-Clicker Honigblock &agegeben! &7Einfach platzieren zum Verbinden.",
         "%player%", target.getName(),
         "%amount%", Integer.toString(amount)
      ));
      if (!target.equals(sender)) {
         this.send(target, "&aDu hast &e" + amount + "x &6Cookie-Clicker Honigblock &aerhalten! Platziere ihn, um ihn zu verbinden.");
      }
   }

   private void handleCookiesCommand(CommandSender sender, String[] args) {
      if (args.length == 0) {
         if (!(sender instanceof Player player)) {
            this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
            return;
         }
         UUID id = player.getUniqueId();
         this.send(player, this.formattedText(
            "messages.cookies-self",
            "&6🍪 &7Du hast aktuell &e&l%cookies% Cookies &8(&7Gesamt-Klicks: &f%clicks% &8• &7Rang: &e#%rank%&8).",
            "%cookies%", this.formatCookies(this.getCookies(id)),
            "%clicks%", this.formatCookies(this.getTotalClicks(id)),
            "%rank%", Integer.toString(this.getRank(id))
         ));
         return;
      }

      OfflinePlayer target = this.findPlayer(args[0]);
      if (target == null || target.getUniqueId() == null) {
         this.send(sender, "&cSpieler &e" + args[0] + " &cwurde nicht gefunden.");
         return;
      }
      UUID id = target.getUniqueId();
      String name = target.getName() != null ? target.getName() : args[0];
      this.send(sender, this.formattedText(
         "messages.cookies-other",
         "&6🍪 &e%player% &7hat aktuell &e&l%cookies% Cookies &8(&7Gesamt-Klicks: &f%clicks% &8• &7Rang: &e#%rank%&8).",
         "%player%", name,
         "%cookies%", this.formatCookies(this.getCookies(id)),
         "%clicks%", this.formatCookies(this.getTotalClicks(id)),
         "%rank%", Integer.toString(this.getRank(id))
      ));
   }

   private void handleCookieTop(CommandSender sender) {
      List<Map.Entry<UUID, PlayerCookieData>> sorted = new ArrayList<>(this.players.entrySet());
      sorted.removeIf(e -> e.getValue().cookies <= 0L);
      sorted.sort(Comparator.comparingLong((Map.Entry<UUID, PlayerCookieData> e) -> e.getValue().cookies).reversed());

      if (sorted.isEmpty()) {
         this.sendPath(sender, "messages.top-empty", "&7Es wurden noch keine Cookies gesammelt.");
         return;
      }

      this.sendPath(sender, "messages.top-header", "&8&m------&r &6&l🍪 COOKIE TOP 10 &8&m------");
      int limit = Math.min(10, sorted.size());
      for (int i = 0; i < limit; i++) {
         Map.Entry<UUID, PlayerCookieData> e = sorted.get(i);
         String name = e.getValue().lastName;
         if (name == null || name.isBlank()) {
            OfflinePlayer off = Bukkit.getOfflinePlayer(e.getKey());
            name = off.getName() != null ? off.getName() : e.getKey().toString().substring(0, 8);
         }
         this.send(sender, this.formattedText(
            "messages.top-entry",
            "&e#%rank% &f%player% &8» &6&l%cookies% Cookies",
            "%rank%", Integer.toString(i + 1),
            "%player%", name,
            "%cookies%", this.formatCookies(e.getValue().cookies)
         ));
      }
   }

   private void handleSetBlock(CommandSender sender, String[] args) {
      if (!(sender instanceof Player player)) {
         this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
         return;
      }

      Material targetMat = this.getConfiguredBlockMaterial();
      Block target;
      if (args.length >= 2 && args[1].equalsIgnoreCase("here")) {
         target = player.getLocation().getBlock();
         target.setType(targetMat);
      } else {
         target = player.getTargetBlockExact(6);
         if (target == null || target.getType() != targetMat) {
            this.sendPath(player, "messages.look-at-honey",
               "&cBitte schaue direkt auf einen &e" + targetMat.name() + " &c(oder nutze &f/cookieclicker giveblock &cbzw. &f/cookieclicker set here&c).");
            return;
         }
      }

      BlockKey key = BlockKey.fromBlock(target);
      if (this.blocks.putIfAbsent(key, key) != null) {
         this.sendPath(player, "messages.block-already-set", "&eDieser Honigblock ist bereits als Cookie Clicker registriert.");
         return;
      }
      this.dirty = true;
      this.saveDataNow();
      this.refreshAllHolograms();
      this.send(player, this.formattedText(
         "messages.block-set",
         "&aCookie-Clicker Honigblock bei &e%location% &aregistriert!",
         "%location%", key.display()
      ));
   }

   private void handleRemoveBlock(CommandSender sender) {
      if (!(sender instanceof Player player)) {
         this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
         return;
      }
      Block target = player.getTargetBlockExact(6);
      BlockKey removed = null;
      if (target != null) {
         BlockKey key = BlockKey.fromBlock(target);
         if (this.blocks.remove(key) != null) {
            removed = key;
         }
      }
      if (removed == null) {
         // Fallback: nearest registered block within 4 blocks
         Location pLoc = player.getLocation();
         double bestDist = 16.0;
         BlockKey best = null;
         for (BlockKey k : this.blocks.keySet()) {
            if (pLoc.getWorld() == null || !k.world.equals(pLoc.getWorld().getName())) {
               continue;
            }
            double d = Math.pow(k.x + 0.5 - pLoc.getX(), 2) + Math.pow(k.y + 0.5 - pLoc.getY(), 2) + Math.pow(k.z + 0.5 - pLoc.getZ(), 2);
            if (d <= bestDist) {
               bestDist = d;
               best = k;
            }
         }
         if (best != null && this.blocks.remove(best) != null) {
            removed = best;
         }
      }
      if (removed == null) {
         this.sendPath(player, "messages.block-not-found", "&cKein registrierter Cookie-Clicker Honigblock im Blickfeld gefunden.");
         return;
      }
      this.removeBlockHolograms(removed);
      // Auch den physischen Block sicher entfernen, da Cookie-Clicker-Blöcke sonst nicht abbaubar sind!
      World w = Bukkit.getWorld(removed.world);
      if (w != null) {
         Block phys = w.getBlockAt(removed.x, removed.y, removed.z);
         if (phys.getType() == this.getConfiguredBlockMaterial()) {
            phys.setType(Material.AIR);
         }
      }
      this.dirty = true;
      this.saveDataNow();
      this.send(player, this.formattedText(
         "messages.block-removed",
         "&aCookie-Clicker Honigblock bei &e%location% &awurde entfernt.",
         "%location%", removed.display()
      ));
   }

   private void handleListBlocks(CommandSender sender) {
      if (this.blocks.isEmpty()) {
         this.send(sender, "&7Es sind aktuell keine Cookie-Clicker Honigblöcke registriert.");
         return;
      }
      this.send(sender, "&6&lRegistrierte Cookie-Clicker Blöcke (" + this.blocks.size() + "):");
      int idx = 1;
      for (BlockKey key : this.blocks.keySet()) {
         this.send(sender, "&e#" + idx++ + " &f" + key.display());
      }
   }

   private void handleAdminModifyCookies(CommandSender sender, String[] args, String mode) {
      if (args.length < 3) {
         this.send(sender, "&7Verwendung: &f/cookieclicker " + (mode.equals("give") ? "give" : "setcookies") + " <Spieler> <Menge>");
         return;
      }
      OfflinePlayer target = this.findPlayer(args[1]);
      if (target == null || target.getUniqueId() == null) {
         this.send(sender, "&cSpieler &e" + args[1] + " &cwurde nicht gefunden.");
         return;
      }
      long amount;
      try {
         amount = CompactAmountParser.parse(args[2]).longValueExact();
      } catch (Exception ex) {
         this.send(sender, "&cBitte gib eine gültige Zahl an (z. B. 100, 1k, 10k).");
         return;
      }
      if (amount < 0L) {
         this.send(sender, "&cBetrag darf nicht negativ sein.");
         return;
      }
      UUID id = target.getUniqueId();
      String name = target.getName() != null ? target.getName() : args[1];
      PlayerCookieData data = this.players.computeIfAbsent(id, k -> new PlayerCookieData(name));
      data.lastName = name;
      data.cookies = mode.equals("give") ? safeAdd(data.cookies, amount) : amount;
      this.dirty = true;
      this.saveDataNow();
      this.send(sender, this.formattedText(
         "messages.admin-updated",
         "&aCookies von &e%player% &aauf &e%cookies% &agesetzt.",
         "%player%", name,
         "%cookies%", this.formatCookies(data.cookies)
      ));
   }

   private void handleAdminResetCookies(CommandSender sender, String[] args) {
      if (args.length < 2) {
         this.send(sender, "&7Verwendung: &f/cookieclicker reset <Spieler>");
         return;
      }
      OfflinePlayer target = this.findPlayer(args[1]);
      if (target == null || target.getUniqueId() == null) {
         this.send(sender, "&cSpieler &e" + args[1] + " &cwurde nicht gefunden.");
         return;
      }
      UUID id = target.getUniqueId();
      String name = target.getName() != null ? target.getName() : args[1];
      PlayerCookieData data = this.players.computeIfAbsent(id, k -> new PlayerCookieData(name));
      data.lastName = name;
      data.cookies = 0L;
      data.totalClicks = 0L;
      this.dirty = true;
      this.saveDataNow();
      this.send(sender, this.formattedText(
         "messages.admin-updated",
         "&aCookies von &e%player% &aauf &e%cookies% &agesetzt.",
         "%player%", name,
         "%cookies%", "0"
      ));
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      String cmd = command.getName().toLowerCase(Locale.ROOT);
      if (cmd.equals("cookies")) {
         if (args.length == 1) {
            return OfflinePlayerNames.suggest(sender, args[0]);
         }
         return List.of();
      }
      if (cmd.equals("cookietop")) {
         return List.of();
      }
      if (!PermissionUtil.hasSystemPermission(this.plugin, sender, ADMIN_PERMISSION)) {
         return List.of();
      }
      List<String> players = args.length == 2 ? OfflinePlayerNames.suggest(sender, args[1]) : List.of();
      return completeAdminArgs(args, players);
   }

   /** Reine, testbare Tab-Complete-Logik für /cookieclicker (/cc). */
   static List<String> completeAdminArgs(String[] args, List<String> playerSuggestions) {
      if (args == null || args.length == 0) {
         return List.of("giveblock", "block", "set", "remove", "list", "give", "setcookies", "reset", "reload");
      }
      if (args.length == 1) {
         return filterPrefix(List.of("giveblock", "block", "set", "remove", "list", "give", "setcookies", "reset", "reload"), args[0]);
      }
      String sub = args[0].toLowerCase(Locale.ROOT);
      if (args.length == 2) {
         if (sub.equals("set")) {
            return filterPrefix(List.of("here"), args[1]);
         }
         if (sub.equals("giveblock") || sub.equals("block") || sub.equals("item")
            || sub.equals("give") || sub.equals("setcookies") || sub.equals("reset")) {
            return filterPrefix(playerSuggestions == null ? List.of() : playerSuggestions, args[1]);
         }
      }
      if (args.length == 3) {
         if (sub.equals("giveblock") || sub.equals("block") || sub.equals("item")) {
            return filterPrefix(List.of("1", "2", "5", "10"), args[2]);
         }
         if (sub.equals("give") || sub.equals("setcookies")) {
            return filterPrefix(List.of("10", "100", "1000", "1k", "10k", "100k"), args[2]);
         }
      }
      return List.of();
   }

   private boolean hasUsePermission(Player player) {
      if (player.isPermissionSet(USE_PERMISSION)) {
         return player.hasPermission(USE_PERMISSION);
      }
      return true;
   }

   private OfflinePlayer findPlayer(String name) {
      if (name == null || name.isBlank()) {
         return null;
      }
      Player online = Bukkit.getPlayerExact(name);
      if (online != null) {
         return online;
      }
      for (Map.Entry<UUID, PlayerCookieData> e : this.players.entrySet()) {
         if (name.equalsIgnoreCase(e.getValue().lastName)) {
            return Bukkit.getOfflinePlayer(e.getKey());
         }
      }
      return Bukkit.getOfflinePlayerIfCached(name);
   }

   private static List<String> filterPrefix(List<String> options, String prefix) {
      String low = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
      List<String> out = new ArrayList<>();
      for (String opt : options) {
         if (opt.toLowerCase(Locale.ROOT).startsWith(low)) {
            out.add(opt);
         }
      }
      return out;
   }

   // -------------------------------------------------------------------------
   // Persistence (features/cookieclicker/data.yml)
   // -------------------------------------------------------------------------

   private synchronized void loadData() {
      this.blocks.clear();
      this.players.clear();
      if (!this.dataFile.isFile()) {
         return;
      }
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(this.dataFile);
      for (String raw : yaml.getStringList("blocks")) {
         BlockKey key = BlockKey.parse(raw);
         if (key != null) {
            this.blocks.put(key, key);
         }
      }
      ConfigurationSection sec = yaml.getConfigurationSection("players");
      if (sec != null) {
         for (String idStr : sec.getKeys(false)) {
            try {
               UUID uuid = UUID.fromString(idStr);
               ConfigurationSection pSec = sec.getConfigurationSection(idStr);
               if (pSec != null) {
                  PlayerCookieData data = new PlayerCookieData(pSec.getString("name", ""));
                  data.cookies = Math.max(0L, pSec.getLong("cookies", 0L));
                  data.totalClicks = Math.max(0L, pSec.getLong("total-clicks", 0L));
                  data.multiplier = Math.max(1.0, pSec.getDouble("multiplier", 1.0));
                  this.players.put(uuid, data);
               }
            } catch (IllegalArgumentException ignored) {
            }
         }
      }
   }

   private synchronized void saveDataNow() {
      this.dirty = false;
      YamlConfiguration yaml = new YamlConfiguration();
      List<String> serializedBlocks = new ArrayList<>();
      for (BlockKey key : this.blocks.keySet()) {
         serializedBlocks.add(key.serialize());
      }
      yaml.set("blocks", serializedBlocks);

      for (Map.Entry<UUID, PlayerCookieData> entry : this.players.entrySet()) {
         String base = "players." + entry.getKey();
         PlayerCookieData d = entry.getValue();
         yaml.set(base + ".name", d.lastName);
         yaml.set(base + ".cookies", d.cookies);
         yaml.set(base + ".total-clicks", d.totalClicks);
         yaml.set(base + ".multiplier", d.multiplier);
      }

      try {
         File parent = this.dataFile.getParentFile();
         if (parent != null && !parent.exists()) {
            parent.mkdirs();
         }
         yaml.save(this.dataFile);
      } catch (IOException ex) {
         this.plugin.getLogger().severe("[CookieClicker] Daten konnten nicht gespeichert werden: " + ex.getMessage());
      }
   }

   private Sound resolveSound(String raw) {
      if (raw == null || raw.isBlank()) {
         return Sound.ENTITY_ITEM_PICKUP;
      }
      String norm = raw.trim().toLowerCase(Locale.ROOT);
      NamespacedKey key = norm.contains(":") ? NamespacedKey.fromString(norm) : NamespacedKey.minecraft(norm);
      if (key != null) {
         Sound found = Registry.SOUNDS.get(key);
         if (found != null) {
            return found;
         }
      }
      return Sound.ENTITY_ITEM_PICKUP;
   }

   private String formattedText(String path, String fallback, String... replacements) {
      String text = this.config == null ? fallback : this.config.getString(path, fallback);
      if (text == null) {
         text = fallback == null ? "" : fallback;
      }
      for (int i = 0; i + 1 < replacements.length; i += 2) {
         if (replacements[i] != null) {
            text = text.replace(replacements[i], replacements[i + 1] == null ? "" : replacements[i + 1]);
         }
      }
      return text;
   }

   private Component component(String legacyText) {
      return net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection().deserialize(color(legacyText));
   }

   private static long safeAdd(long a, long b) {
      try {
         return Math.addExact(a, b);
      } catch (ArithmeticException ex) {
         return Long.MAX_VALUE;
      }
   }

   // -------------------------------------------------------------------------
   // Data Models
   // -------------------------------------------------------------------------

   static final class PlayerCookieData {
      volatile String lastName;
      volatile long cookies;
      volatile long totalClicks;
      volatile double multiplier = 1.0;

      PlayerCookieData(String lastName) {
         this.lastName = lastName == null ? "" : lastName;
      }
   }

   record BlockKey(String world, int x, int y, int z) {
      static BlockKey fromBlock(Block b) {
         return new BlockKey(b.getWorld().getName(), b.getX(), b.getY(), b.getZ());
      }

      String serialize() {
         return this.world + ";" + this.x + ";" + this.y + ";" + this.z;
      }

      String display() {
         return this.world + " (" + this.x + ", " + this.y + ", " + this.z + ")";
      }

      static BlockKey parse(String raw) {
         if (raw == null || raw.isBlank()) {
            return null;
         }
         String[] p = raw.split(";");
         if (p.length != 4) {
            return null;
         }
         try {
            return new BlockKey(p[0], Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
         } catch (NumberFormatException ex) {
            return null;
         }
      }
   }
}
