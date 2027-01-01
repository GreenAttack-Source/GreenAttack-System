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
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.GameMode;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

/**
 * Cookie Clicker Feature:
 * - Spieler klicken mit Linksklick auf registrierte Honigblöcke, um Cookies zu sammeln.
 * - Über jedem Honigblock schwebt ein personalisiertes Paper TextDisplay-Hologramm (ohne NMS).
 * - Vorbereitet für das Upgrade-System in v5.8.
 */
public final class CookieClickerFeature extends FeatureModule implements Listener, CommandExecutor, TabCompleter {

   public static final String ADMIN_PERMISSION = "system.cookieclicker.admin";
   public static final String USE_PERMISSION = "system.cookieclicker.use";

   private final File dataFile = this.featureFile("data.yml");
   private final NamespacedKey blockItemKey;
   private final Map<BlockKey, BlockKey> blocks = new ConcurrentHashMap<>();
   private final Map<UUID, PlayerCookieData> players = new ConcurrentHashMap<>();
   private final Map<UUID, ClickRateTracker> clickTrackers = new ConcurrentHashMap<>();
   private final Map<UUID, Map<BlockKey, TextDisplay>> playerHolograms = new ConcurrentHashMap<>();
   private final Map<UUID, Integer> comboCounters = new ConcurrentHashMap<>();
   private final Map<UUID, Long> lastComboTime = new ConcurrentHashMap<>();
   private final Map<UUID, Integer> lastHandledClickTick = new ConcurrentHashMap<>();

   private volatile boolean dirty;
   private BukkitTask hologramTask;
   private BukkitTask autoClickerTask;
   private BukkitTask saveTask;

   public CookieClickerFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "cookieclicker");
      this.blockItemKey = new NamespacedKey(plugin, "cookie_clicker_block_item");
      ConfigDefaults.merge(plugin, this.config, "features/cookieclicker/config.yml");
      if (this.migrateLegacyHologramLines()) {
         this.save();
      }
      this.loadData();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      this.startTasks();
   }

   public void reloadFeature() {
      this.reload();
      ConfigDefaults.merge(this.plugin, this.config, "features/cookieclicker/config.yml");
      if (this.migrateLegacyHologramLines()) {
         this.save();
      }
      this.clearAllHolograms();
      this.stopTasks();
      if (this.isEnabled()) {
         this.startTasks();
         this.refreshAllHolograms();
      }
   }

   private boolean migrateLegacyHologramLines() {
      List<String> lines = this.config.getStringList("hologram.lines");
      if (lines.isEmpty()) {
         return false;
      }
      boolean changed = false;
      List<String> updated = new ArrayList<>(lines.size());
      for (String line : lines) {
         String next = line;
         if (next.contains("Upgrades kommen in v5.6.4")
            || next.contains("Upgrades kommen in v5.7")
            || next.contains("Upgrades kommen in v5.8")) {
            next = "&e&l» Rechtsklick: Upgrades öffnen! «";
            changed = true;
         }
         updated.add(next);
      }
      if (changed) {
         this.config.set("hologram.lines", updated);
      }
      if ("&6&l🍪 Cookie Clicker &8— &eUpgrades".equals(this.config.getString("upgrades.gui-title", ""))) {
         this.config.set("upgrades.gui-title", "&6Cookie Upgrades");
         changed = true;
      }
      return changed;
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
      this.autoClickerTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this::tickAutoClickers, 20L, 20L);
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
      if (this.autoClickerTask != null) {
         this.autoClickerTask.cancel();
         this.autoClickerTask = null;
      }
      if (this.saveTask != null) {
         this.saveTask.cancel();
         this.saveTask = null;
      }
   }

   private void tickAutoClickers() {
      if (!this.isEnabled() || !this.areUpgradesEnabled() || !this.config.getBoolean("upgrades.auto-clicker.enabled", true)) {
         return;
      }
      for (Player player : Bukkit.getOnlinePlayers()) {
         long perSec = this.getAutoCookiesPerSecond(player.getUniqueId());
         if (perSec <= 0L) {
            continue;
         }
         PlayerCookieData data = this.players.computeIfAbsent(player.getUniqueId(), k -> new PlayerCookieData(player.getName()));
         data.lastName = player.getName();
         data.cookies = safeAdd(data.cookies, perSec);
         this.dirty = true;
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

   public boolean areUpgradesEnabled() {
      return this.config == null || this.config.getBoolean("upgrades.enabled", true);
   }

   public int getPrestigeLevel(UUID uuid) {
      if (uuid == null) {
         return 0;
      }
      PlayerCookieData data = this.players.get(uuid);
      return data == null ? 0 : Math.max(0, data.prestigeLevel);
   }

   public int getTotalUpgradeLevels(UUID uuid) {
      if (uuid == null) {
         return 0;
      }
      PlayerCookieData data = this.players.get(uuid);
      if (data == null) {
         return 0;
      }
      return Math.max(0, data.clickPowerLevel)
         + Math.max(0, data.multiplierLevel)
         + Math.max(0, data.autoClickerLevel)
         + Math.max(0, data.goldenCookieLevel)
         + Math.max(0, data.comboBoostLevel);
   }

   public long getAutoCookiesPerSecond(UUID uuid) {
      if (uuid == null || !this.areUpgradesEnabled() || !this.config.getBoolean("upgrades.auto-clicker.enabled", true)) {
         return 0L;
      }
      PlayerCookieData data = this.players.get(uuid);
      if (data == null || data.autoClickerLevel <= 0) {
         return 0L;
      }
      long perLevel = Math.max(1L, this.config.getLong("upgrades.auto-clicker.cookies-per-second-per-level", 2L));
      double prestigeBonus = Math.max(0.0, this.config.getDouble("upgrades.prestige.bonus-per-prestige", 0.50));
      return calculateAutoCps(data.autoClickerLevel, perLevel, data.prestigeLevel, prestigeBonus);
   }

   /** Berechnet den nächsten Upgrade-Preis (exponentiell skalierend, rein testbar). */
   public static long calculateUpgradeCost(long baseCost, double costMultiplier, int currentLevel) {
      long safeBase = Math.max(1L, baseCost);
      double safeMult = Math.max(1.0, costMultiplier);
      int lvl = Math.max(0, currentLevel);
      double raw = safeBase * Math.pow(safeMult, lvl);
      if (!Double.isFinite(raw) || raw >= Long.MAX_VALUE / 4.0) {
         return Long.MAX_VALUE / 4L;
      }
      return Math.max(1L, Math.round(raw));
   }

   /** Berechnet die Cookies pro Klick unter Einbezug aller Upgrades & Prestige. */
   public static long calculateCookiesPerClick(
      long baseCookies,
      int clickPowerLevel,
      long clickPowerBonusPerLevel,
      int multiplierLevel,
      double multiplierBonusPerLevel,
      double legacyMultiplier,
      int comboLevel,
      double comboBonusPctPerLevel,
      int comboStacks,
      int maxComboStacks,
      int prestigeLevel,
      double prestigeBonusPerLevel
   ) {
      long base = Math.max(1L, baseCookies) + Math.max(0L, (long) Math.max(0, clickPowerLevel) * Math.max(0L, clickPowerBonusPerLevel));
      double upgradeMult = 1.0 + Math.max(0, multiplierLevel) * Math.max(0.0, multiplierBonusPerLevel);
      double effMult = Math.max(upgradeMult, Math.max(1.0, legacyMultiplier));
      double comboMult = 1.0;
      if (comboLevel > 0 && comboStacks > 0 && comboBonusPctPerLevel > 0.0) {
         int cappedStacks = Math.min(Math.max(1, maxComboStacks), comboStacks);
         double frac = cappedStacks / (double) Math.max(1, maxComboStacks);
         comboMult = 1.0 + (comboLevel * comboBonusPctPerLevel / 100.0) * frac;
      }
      double prestigeMult = 1.0 + Math.max(0, prestigeLevel) * Math.max(0.0, prestigeBonusPerLevel);
      double total = base * effMult * comboMult * prestigeMult;
      if (!Double.isFinite(total) || total >= Long.MAX_VALUE / 4.0) {
         return Long.MAX_VALUE / 4L;
      }
      return Math.max(1L, Math.round(total));
   }

   public static long calculateAutoCps(int autoLevel, long cpsPerLevel, int prestigeLevel, double prestigeBonusPerLevel) {
      if (autoLevel <= 0 || cpsPerLevel <= 0L) {
         return 0L;
      }
      double prestigeMult = 1.0 + Math.max(0, prestigeLevel) * Math.max(0.0, prestigeBonusPerLevel);
      double total = (autoLevel * (double) cpsPerLevel) * prestigeMult;
      if (!Double.isFinite(total) || total >= Long.MAX_VALUE / 4.0) {
         return Long.MAX_VALUE / 4L;
      }
      return Math.max(1L, Math.round(total));
   }

   public static long calculatePrestigeRequirement(long baseRequired, double scalePerPrestige, int currentPrestige) {
      return calculateUpgradeCost(Math.max(1000L, baseRequired), Math.max(1.1, scalePerPrestige), Math.max(0, currentPrestige));
   }

   /** Cookies pro Klick (inkl. Klick-Stärke, Multiplikator, Combo-Boost & Prestige). */
   public long cookiesPerClick(UUID uuid) {
      return this.cookiesPerClickWithCombo(uuid, 0);
   }

   public long cookiesPerClickWithCombo(UUID uuid, int comboStacks) {
      long base = Math.max(1L, this.config.getLong("clicker.base-cookies-per-click", 1L));
      PlayerCookieData data = uuid == null ? null : this.players.get(uuid);
      if (data == null) {
         return base;
      }
      if (!this.areUpgradesEnabled()) {
         return Math.max(1L, Math.round(base * Math.max(1.0, data.multiplier)));
      }
      long cpBonus = Math.max(1L, this.config.getLong("upgrades.click-power.bonus-per-level", 1L));
      double mBonus = Math.max(0.0, this.config.getDouble("upgrades.multiplier.bonus-per-level", 0.25));
      double cBonusPct = Math.max(0.0, this.config.getDouble("upgrades.combo-boost.bonus-percent-per-level", 4.0));
      int maxCombo = Math.max(1, this.config.getInt("upgrades.combo-boost.max-combo-stacks", 25));
      double pBonus = Math.max(0.0, this.config.getDouble("upgrades.prestige.bonus-per-prestige", 0.50));
      return calculateCookiesPerClick(
         base,
         data.clickPowerLevel, cpBonus,
         data.multiplierLevel, mBonus, data.multiplier,
         data.comboBoostLevel, cBonusPct, comboStacks, maxCombo,
         data.prestigeLevel, pBonus
      );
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
      if (event.getHand() != EquipmentSlot.HAND) {
         return;
      }
      Action action = event.getAction();
      if (action != Action.LEFT_CLICK_BLOCK && action != Action.RIGHT_CLICK_BLOCK) {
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
      if (action == Action.RIGHT_CLICK_BLOCK) {
         if (!this.hasUsePermission(player)) {
            this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
            return;
         }
         if (!this.areUpgradesEnabled()) {
            this.sendPath(player, "messages.upgrades-disabled", "&cCookie-Upgrades sind derzeit deaktiviert.");
            return;
         }
         this.openUpgradeGui(player);
         return;
      }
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
      ClickRateTracker tracker = this.clickTrackers.computeIfAbsent(player.getUniqueId(), k -> new ClickRateTracker());
      tracker.recordClick(nowMs);

      long comboTimeout = Math.max(500L, this.config.getLong("upgrades.combo-boost.combo-timeout-ms", 1500L));
      int maxComboStacks = Math.max(1, this.config.getInt("upgrades.combo-boost.max-combo-stacks", 25));
      long prevCombo = this.lastComboTime.getOrDefault(player.getUniqueId(), 0L);
      int combo = (nowMs - prevCombo <= comboTimeout)
         ? Math.min(maxComboStacks, this.comboCounters.getOrDefault(player.getUniqueId(), 0) + 1)
         : 1;
      this.comboCounters.put(player.getUniqueId(), combo);
      this.lastComboTime.put(player.getUniqueId(), nowMs);

      // Award cookies (with upgrades & golden cookie proc!)
      PlayerCookieData data = this.players.computeIfAbsent(player.getUniqueId(), k -> new PlayerCookieData(player.getName()));
      data.lastName = player.getName();
      long gain = this.cookiesPerClickWithCombo(player.getUniqueId(), combo);
      boolean goldenProc = false;
      if (this.areUpgradesEnabled() && this.config.getBoolean("upgrades.golden-cookie.enabled", true) && data.goldenCookieLevel > 0) {
         double chancePct = Math.min(95.0, data.goldenCookieLevel * Math.max(0.1, this.config.getDouble("upgrades.golden-cookie.chance-percent-per-level", 2.0)));
         if (ThreadLocalRandom.current().nextDouble(100.0) < chancePct) {
            long goldMult = Math.max(2L, this.config.getLong("upgrades.golden-cookie.bonus-multiplier", 10L));
            gain = gain >= (Long.MAX_VALUE / goldMult) ? Long.MAX_VALUE / 4L : gain * goldMult;
            goldenProc = true;
         }
      }
      data.cookies = safeAdd(data.cookies, gain);
      data.totalClicks = safeAdd(data.totalClicks, 1L);
      this.dirty = true;

      double cps = tracker.currentCps(nowMs);
      this.playClickEffects(player, block.getLocation(), gain, data.cookies, cps, combo, goldenProc);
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
            color("&7inkl. personalisiertem Hologramm zu nutzen!"),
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
   public void onJoin(org.bukkit.event.player.PlayerJoinEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      UUID id = event.getPlayer().getUniqueId();
      String currentName = event.getPlayer().getName();
      if (currentName == null || currentName.isBlank()) {
         return;
      }
      PlayerCookieData data = this.players.get(id);
      if (data != null && !currentName.equals(data.lastName)) {
         data.lastName = currentName;
         this.saveDataNow();
      }
   }

   @EventHandler
   public void onQuit(PlayerQuitEvent event) {
      UUID id = event.getPlayer().getUniqueId();
      this.removePlayerHolograms(id);
      this.clickTrackers.remove(id);
      this.comboCounters.remove(id);
      this.lastComboTime.remove(id);
      this.lastHandledClickTick.remove(id);
   }

   private void playClickEffects(Player player, Location blockLoc, long gain, long totalCookies, double cps, int combo, boolean goldenProc) {
      if (this.config.getBoolean("clicker.sound.enabled", true)) {
         float vol = (float) this.config.getDouble("clicker.sound.volume", 0.65);
         float basePitch = (float) this.config.getDouble("clicker.sound.base-pitch", 1.0);
         float maxPitch = (float) this.config.getDouble("clicker.sound.max-pitch", 1.85);
         float pitch = Math.min(maxPitch, basePitch + (Math.min(20, combo) * 0.045f));
         if (goldenProc) {
            player.playSound(blockLoc.clone().add(0.5, 0.8, 0.5), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.55f);
         } else {
            Sound sound = this.resolveSound(this.config.getString("clicker.sound.name", "entity.item.pickup"));
            if (sound != null) {
               player.playSound(blockLoc.clone().add(0.5, 0.8, 0.5), sound, vol, pitch);
            }
         }
      }

      if (this.config.getBoolean("clicker.particles.enabled", true)) {
         Location center = blockLoc.clone().add(0.5, 1.05, 0.5);
         try {
            player.spawnParticle(Particle.ITEM, center, goldenProc ? 16 : 6, 0.25, 0.15, 0.25, 0.06, new ItemStack(goldenProc ? Material.GOLD_NUGGET : Material.COOKIE));
            player.spawnParticle(goldenProc ? Particle.TOTEM_OF_UNDYING : Particle.WAX_ON, center, goldenProc ? 18 : 4, 0.35, 0.25, 0.35, goldenProc ? 0.12 : 0.02);
         } catch (Throwable ignored) {
         }
      }

      if (this.config.getBoolean("clicker.actionbar.enabled", true)) {
         String raw = goldenProc
            ? this.config.getString("clicker.actionbar.golden-format", "&e&l✦ GOLDENER COOKIE! +%gain% &8│ &6Gesamt: &f&l%cookies%")
            : this.config.getString("clicker.actionbar.format", "&6&l🍪 +%gain% Cookie &8│ &eGesamt: &f&l%cookies% &8│ &7%cps% CPS");
         String formatted = raw
            .replace("%gain%", this.formatCookies(gain))
            .replace("%cookies%", this.formatCookies(totalCookies))
            .replace("%cps%", String.format(Locale.US, "%.1f", cps));
         player.sendActionBar(this.component(formatted));
      }
   }

   // -------------------------------------------------------------------------
   // Click Rate Tracker (nur für %cps%-Anzeige in Actionbar & Hologramm)
   // -------------------------------------------------------------------------

   public static final class ClickRateTracker {
      private final Deque<Long> recentClicks = new ArrayDeque<>(32);

      public void recordClick(long nowMs) {
         this.recentClicks.addLast(nowMs);
         while (!this.recentClicks.isEmpty() && nowMs - this.recentClicks.peekFirst() > 1000L) {
            this.recentClicks.removeFirst();
         }
      }

      public double currentCps(long nowMs) {
         while (!this.recentClicks.isEmpty() && nowMs - this.recentClicks.peekFirst() > 1000L) {
            this.recentClicks.removeFirst();
         }
         return this.recentClicks.size();
      }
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
      long perClick = this.cookiesPerClick(player.getUniqueId());
      long autoCps = this.getAutoCookiesPerSecond(player.getUniqueId());
      int prestige = this.getPrestigeLevel(player.getUniqueId());
      String prestigeBadge = prestige > 0 ? " &8• &d★P" + prestige : "";
      ClickRateTracker st = this.clickTrackers.get(player.getUniqueId());
      double cps = st == null ? 0.0 : st.currentCps(System.currentTimeMillis());

      Component result = Component.empty();
      for (int i = 0; i < lines.size(); i++) {
         String line = lines.get(i)
            .replace("%player%", player.getName())
            .replace("%cookies%", this.formatCookies(cookies))
            .replace("%clicks%", this.formatCookies(clicks))
            .replace("%rank%", Integer.toString(rank))
            .replace("%per_click%", this.formatCookies(perClick))
            .replace("%auto_cps%", this.formatCookies(autoCps))
            .replace("%prestige%", Integer.toString(prestige))
            .replace("%prestige_badge%", prestigeBadge)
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

      // /cookieclicker upgrades -> für alle Spieler zugänglich
      if (args.length >= 1 && (args[0].equalsIgnoreCase("upgrades") || args[0].equalsIgnoreCase("upgrade") || args[0].equalsIgnoreCase("shop"))) {
         if (!(sender instanceof Player player)) {
            this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
            return true;
         }
         if (!this.hasUsePermission(player)) {
            this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
            return true;
         }
         if (!this.areUpgradesEnabled()) {
            this.sendPath(player, "messages.upgrades-disabled", "&cCookie-Upgrades sind derzeit deaktiviert.");
            return true;
         }
         this.openUpgradeGui(player);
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
         case "resetupgrades" -> this.handleAdminResetUpgrades(sender, args);
         case "reload" -> {
            this.reloadFeature();
            this.sendPath(sender, "messages.reloaded", "&aCookie-Clicker Konfiguration wurde neu geladen.");
         }
         default -> {
            this.send(sender, "&6&lCookie Clicker Admin-Befehle:");
            this.send(sender, "&e/cookieclicker upgrades &8- &7Öffnet das Cookie-Upgrade-GUI");
            this.send(sender, "&e/cookieclicker giveblock [Spieler] [Menge] &8- &7Gibt einen platzierbaren Cookie-Clicker Honigblock");
            this.send(sender, "&e/cookieclicker set [here] &8- &7Registriert den angeschauten Honigblock (oder platziert einen)");
            this.send(sender, "&e/cookieclicker remove &8- &7Entfernt den angeschauten Cookie-Clicker Block");
            this.send(sender, "&e/cookieclicker list &8- &7Listet alle Cookie-Clicker Blöcke auf");
            this.send(sender, "&e/cookieclicker give <Spieler> <Menge> &8- &7Gibt einem Spieler Cookies");
            this.send(sender, "&e/cookieclicker setcookies <Spieler> <Menge> &8- &7Setzt die Cookies eines Spielers");
            this.send(sender, "&e/cookieclicker reset <Spieler> &8- &7Setzt Cookies & Upgrades eines Spielers auf 0");
            this.send(sender, "&e/cookieclicker resetupgrades <Spieler> &8- &7Setzt nur Upgrades & Prestige zurück");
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
      if (args.length >= 1 && (args[0].equalsIgnoreCase("upgrades") || args[0].equalsIgnoreCase("upgrade") || args[0].equalsIgnoreCase("shop"))) {
         if (!(sender instanceof Player player)) {
            this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
            return;
         }
         if (!this.hasUsePermission(player)) {
            this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
            return;
         }
         if (!this.areUpgradesEnabled()) {
            this.sendPath(player, "messages.upgrades-disabled", "&cCookie-Upgrades sind derzeit deaktiviert.");
            return;
         }
         this.openUpgradeGui(player);
         return;
      }

      if (args.length == 0) {
         if (!(sender instanceof Player player)) {
            this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
            return;
         }
         UUID id = player.getUniqueId();
         this.send(player, this.formattedText(
            "messages.cookies-self",
            "&6🍪 &7Du hast aktuell &e&l%cookies% Cookies &8(&7Klickwert: &f+%per_click% &8• &7Auto: &b+%auto_cps%/s &8• &7Rang: &e#%rank%&8).",
            "%cookies%", this.formatCookies(this.getCookies(id)),
            "%clicks%", this.formatCookies(this.getTotalClicks(id)),
            "%per_click%", this.formatCookies(this.cookiesPerClick(id)),
            "%auto_cps%", this.formatCookies(this.getAutoCookiesPerSecond(id)),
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
         "&6🍪 &e%player% &7hat aktuell &e&l%cookies% Cookies &8(&7Klickwert: &f+%per_click% &8• &7Auto: &b+%auto_cps%/s &8• &7Rang: &e#%rank%&8).",
         "%player%", name,
         "%cookies%", this.formatCookies(this.getCookies(id)),
         "%clicks%", this.formatCookies(this.getTotalClicks(id)),
         "%per_click%", this.formatCookies(this.cookiesPerClick(id)),
         "%auto_cps%", this.formatCookies(this.getAutoCookiesPerSecond(id)),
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
      data.multiplier = 1.0;
      data.clickPowerLevel = 0;
      data.multiplierLevel = 0;
      data.autoClickerLevel = 0;
      data.goldenCookieLevel = 0;
      data.comboBoostLevel = 0;
      data.prestigeLevel = 0;
      this.dirty = true;
      this.saveDataNow();
      this.send(sender, this.formattedText(
         "messages.admin-updated",
         "&aCookies von &e%player% &aauf &e%cookies% &agesetzt.",
         "%player%", name,
         "%cookies%", "0"
      ));
   }

   private void handleAdminResetUpgrades(CommandSender sender, String[] args) {
      if (args.length < 2) {
         this.send(sender, "&7Verwendung: &f/cookieclicker resetupgrades <Spieler>");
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
      data.multiplier = 1.0;
      data.clickPowerLevel = 0;
      data.multiplierLevel = 0;
      data.autoClickerLevel = 0;
      data.goldenCookieLevel = 0;
      data.comboBoostLevel = 0;
      data.prestigeLevel = 0;
      this.dirty = true;
      this.saveDataNow();
      this.send(sender, this.formattedText(
         "messages.admin-upgrades-reset",
         "&aAlle Cookie-Upgrades von &e%player% &awurden zurückgesetzt.",
         "%player%", name
      ));
   }

   // -------------------------------------------------------------------------
   // Cookie Upgrade GUI (Rechtsklick am Honigblock oder /cookies upgrades)
   // -------------------------------------------------------------------------

   private static final int UPGRADE_GUI_SIZE = 45;
   private static final int SLOT_INFO = 4;
   private static final int SLOT_CLICK_POWER = 11;
   private static final int SLOT_MULTIPLIER = 13;
   private static final int SLOT_AUTO_CLICKER = 15;
   private static final int SLOT_GOLDEN_COOKIE = 21;
   private static final int SLOT_COMBO_BOOST = 23;
   private static final int SLOT_PRESTIGE = 31;
   private static final int SLOT_CLOSE = 40;

   private static final class UpgradeGuiHolder implements InventoryHolder {
      private final UUID owner;
      private Inventory inventory;

      UpgradeGuiHolder(UUID owner) {
         this.owner = owner;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   @SuppressWarnings("deprecation")
   public void openUpgradeGui(Player player) {
      if (player == null) {
         return;
      }
      UpgradeGuiHolder holder = new UpgradeGuiHolder(player.getUniqueId());
      String title = color(this.config.getString("upgrades.gui-title", "&6Cookie Upgrades"));
      Inventory inv = Bukkit.createInventory(holder, UPGRADE_GUI_SIZE, title);
      holder.inventory = inv;
      this.renderUpgradeGui(player, inv);
      player.openInventory(inv);
   }

   @SuppressWarnings("deprecation")
   private void renderUpgradeGui(Player player, Inventory inv) {
      UUID id = player.getUniqueId();
      PlayerCookieData data = this.players.computeIfAbsent(id, k -> new PlayerCookieData(player.getName()));
      data.lastName = player.getName();

      ItemStack border = this.guiItem(Material.ORANGE_STAINED_GLASS_PANE, " ", List.of(), false);
      ItemStack filler = this.guiItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of(), false);
      for (int i = 0; i < UPGRADE_GUI_SIZE; i++) {
         int row = i / 9;
         int col = i % 9;
         inv.setItem(i, (row == 0 || row == 4 || col == 0 || col == 8) ? border : filler);
      }

      long cookies = data.cookies;
      long perClick = this.cookiesPerClick(id);
      long autoCps = this.getAutoCookiesPerSecond(id);
      double prestigeBonusPct = data.prestigeLevel * Math.max(0.0, this.config.getDouble("upgrades.prestige.bonus-per-prestige", 0.50)) * 100.0;

      // Info Header
      inv.setItem(SLOT_INFO, this.guiItem(
         Material.HONEY_BLOCK,
         "&6&l🍪 Dein Cookie-Status",
         List.of(
            "&8&m----------------------------",
            "&7Cookies: &e&l" + this.formatCookies(cookies),
            "&7Cookies pro Klick: &a+" + this.formatCookies(perClick),
            "&7Auto-Bäckerei: &b+" + this.formatCookies(autoCps) + "/s",
            "&7Prestige: &d★ Stufe " + data.prestigeLevel + " &8(+" + Math.round(prestigeBonusPct) + "%)",
            "&7Rang: &e#" + this.getRank(id) + " &8• &7Klicks: &f" + this.formatCookies(data.totalClicks),
            "&8&m----------------------------",
            "&7Tipp: &fShift+Klick &7kauft bis zu &e5 Stufen&7!"
         ),
         true
      ));

      // 1. Stärkere Klicks
      if (this.config.getBoolean("upgrades.click-power.enabled", true)) {
         int lvl = data.clickPowerLevel;
         int max = Math.max(1, this.config.getInt("upgrades.click-power.max-level", 50));
         long bonus = Math.max(1L, this.config.getLong("upgrades.click-power.bonus-per-level", 1L));
         long cost = calculateUpgradeCost(
            this.config.getLong("upgrades.click-power.base-cost", 25L),
            this.config.getDouble("upgrades.click-power.cost-multiplier", 1.55),
            lvl
         );
         inv.setItem(SLOT_CLICK_POWER, this.buildUpgradeCard(
            Material.COOKIE,
            "&6&lStärkere Klicks",
            lvl, max, cost, cookies,
            List.of(
               "&7Erhöht deine Basis-Cookies pro Klick.",
               "&7Aktuell: &a+" + this.formatCookies((long) lvl * bonus) + " Basis/Klick",
               "&7Nächste Stufe: &e+" + this.formatCookies(bonus) + " Basis/Klick"
            )
         ));
      }

      // 2. Cookie-Multiplikator
      if (this.config.getBoolean("upgrades.multiplier.enabled", true)) {
         int lvl = data.multiplierLevel;
         int max = Math.max(1, this.config.getInt("upgrades.multiplier.max-level", 30));
         double bonus = Math.max(0.05, this.config.getDouble("upgrades.multiplier.bonus-per-level", 0.25));
         long cost = calculateUpgradeCost(
            this.config.getLong("upgrades.multiplier.base-cost", 150L),
            this.config.getDouble("upgrades.multiplier.cost-multiplier", 1.85),
            lvl
         );
         double currentMult = 1.0 + lvl * bonus;
         inv.setItem(SLOT_MULTIPLIER, this.buildUpgradeCard(
            Material.EXPERIENCE_BOTTLE,
            "&a&lCookie-Multiplikator",
            lvl, max, cost, cookies,
            List.of(
               "&7Multipliziert deine gesammelten Klick-Cookies.",
               "&7Aktuell: &a" + String.format(Locale.GERMANY, "%.2fx", currentMult),
               "&7Nächste Stufe: &e+" + String.format(Locale.GERMANY, "%.2fx", bonus)
            )
         ));
      }

      // 3. Auto-Bäckerei (CPS)
      if (this.config.getBoolean("upgrades.auto-clicker.enabled", true)) {
         int lvl = data.autoClickerLevel;
         int max = Math.max(1, this.config.getInt("upgrades.auto-clicker.max-level", 50));
         long perLvl = Math.max(1L, this.config.getLong("upgrades.auto-clicker.cookies-per-second-per-level", 2L));
         long cost = calculateUpgradeCost(
            this.config.getLong("upgrades.auto-clicker.base-cost", 100L),
            this.config.getDouble("upgrades.auto-clicker.cost-multiplier", 1.65),
            lvl
         );
         inv.setItem(SLOT_AUTO_CLICKER, this.buildUpgradeCard(
            Material.FURNACE,
            "&b&lAuto-Bäckerei",
            lvl, max, cost, cookies,
            List.of(
               "&7Backt automatisch Cookies jede Sekunde,",
               "&7solange du online bist (skaliert mit Prestige).",
               "&7Aktuell: &b+" + this.formatCookies(autoCps) + " Cookies/s",
               "&7Nächste Stufe: &e+" + this.formatCookies(perLvl) + " Basis/s"
            )
         ));
      }

      // 4. Goldener Cookie
      if (this.config.getBoolean("upgrades.golden-cookie.enabled", true)) {
         int lvl = data.goldenCookieLevel;
         int max = Math.max(1, this.config.getInt("upgrades.golden-cookie.max-level", 20));
         double chancePerLvl = Math.max(0.1, this.config.getDouble("upgrades.golden-cookie.chance-percent-per-level", 2.0));
         long goldMult = Math.max(2L, this.config.getLong("upgrades.golden-cookie.bonus-multiplier", 10L));
         long cost = calculateUpgradeCost(
            this.config.getLong("upgrades.golden-cookie.base-cost", 250L),
            this.config.getDouble("upgrades.golden-cookie.cost-multiplier", 1.90),
            lvl
         );
         double curChance = Math.min(95.0, lvl * chancePerLvl);
         inv.setItem(SLOT_GOLDEN_COOKIE, this.buildUpgradeCard(
            Material.GOLD_INGOT,
            "&e&lGoldener Cookie",
            lvl, max, cost, cookies,
            List.of(
               "&7Chance pro Klick auf einen &eGoldenen Cookie",
               "&7mit &e&l" + goldMult + "x Bonus&7, Partikeln & Sound!",
               "&7Aktuelle Chance: &e" + String.format(Locale.GERMANY, "%.1f%%", curChance),
               "&7Nächste Stufe: &e+" + String.format(Locale.GERMANY, "%.1f%%", chancePerLvl)
            )
         ));
      }

      // 5. Combo-Boost
      if (this.config.getBoolean("upgrades.combo-boost.enabled", true)) {
         int lvl = data.comboBoostLevel;
         int max = Math.max(1, this.config.getInt("upgrades.combo-boost.max-level", 25));
         double pctPerLvl = Math.max(0.5, this.config.getDouble("upgrades.combo-boost.bonus-percent-per-level", 4.0));
         int maxStacks = Math.max(1, this.config.getInt("upgrades.combo-boost.max-combo-stacks", 25));
         long cost = calculateUpgradeCost(
            this.config.getLong("upgrades.combo-boost.base-cost", 200L),
            this.config.getDouble("upgrades.combo-boost.cost-multiplier", 1.75),
            lvl
         );
         inv.setItem(SLOT_COMBO_BOOST, this.buildUpgradeCard(
            Material.BLAZE_POWDER,
            "&c&lCombo-Boost",
            lvl, max, cost, cookies,
            List.of(
               "&7Schnelles Durchklicken baut bis zu &e" + maxStacks + "x Combo",
               "&7auf und erhöht deine Cookies pro Klick!",
               "&7Max. Bonus aktuell: &c+" + Math.round(lvl * pctPerLvl) + "%",
               "&7Nächste Stufe: &e+" + Math.round(pctPerLvl) + "% bei voller Combo"
            )
         ));
      }

      // 6. Prestige
      if (this.config.getBoolean("upgrades.prestige.enabled", true)) {
         int pLvl = data.prestigeLevel;
         int pMax = Math.max(1, this.config.getInt("upgrades.prestige.max-prestige", 50));
         double pBonus = Math.max(0.05, this.config.getDouble("upgrades.prestige.bonus-per-prestige", 0.50));
         long req = calculatePrestigeRequirement(
            this.config.getLong("upgrades.prestige.required-cookies", 1_000_000L),
            this.config.getDouble("upgrades.prestige.cost-scale-per-prestige", 2.5),
            pLvl
         );
         boolean maxed = pLvl >= pMax;
         boolean canAfford = !maxed && cookies >= req;
         List<String> lore = new ArrayList<>();
         lore.add("&7Setzt deine aktuellen Cookies & normalen");
         lore.add("&7Upgrades zurück für einen &dpermanenten Bonus&7!");
         lore.add("&8&m----------------------------");
         lore.add("&7Aktuelle Prestige-Stufe: &d★ " + pLvl + " &8/ &d" + pMax);
         lore.add("&7Dauerhafter Bonus: &d+" + Math.round(pLvl * pBonus * 100.0) + "% &7(Klick & Auto)");
         lore.add("&7Nächster Bonus: &d+" + Math.round((pLvl + 1) * pBonus * 100.0) + "%");
         lore.add("&8&m----------------------------");
         if (maxed) {
            lore.add("&d&l✔ MAXIMALES PRESTIGE ERREICHT!");
         } else {
            lore.add("&7Benötigt: &e&l" + this.formatCookies(req) + " Cookies");
            lore.add(canAfford
               ? "&a&l▸ Klicken für Prestige ★" + (pLvl + 1) + "!"
               : "&c✗ Dir fehlen " + this.formatCookies(req - cookies) + " Cookies");
         }
         inv.setItem(SLOT_PRESTIGE, this.guiItem(Material.NETHER_STAR, "&d&l✦ Prestige-Aufstieg", lore, canAfford || maxed));
      }

      inv.setItem(SLOT_CLOSE, this.guiItem(Material.BARRIER, "&c&lSchließen", List.of("&7Schließt das Upgrade-Menü."), false));
   }

   private ItemStack buildUpgradeCard(Material mat, String title, int level, int maxLevel, long cost, long currentCookies, List<String> details) {
      boolean maxed = level >= maxLevel;
      boolean affordable = !maxed && currentCookies >= cost;
      List<String> lore = new ArrayList<>(details);
      lore.add("&8&m----------------------------");
      lore.add("&7Stufe: &f&l" + level + " &8/ &7" + maxLevel);
      if (maxed) {
         lore.add("&a&l✔ MAXIMALSTUFE ERREICHT!");
      } else {
         lore.add("&7Preis: " + (affordable ? "&a&l" : "&c&l") + this.formatCookies(cost) + " Cookies");
         lore.add(affordable
            ? "&a▸ Linksklick: +1 Stufe &8│ &eShift: bis +5"
            : "&c✗ Dir fehlen " + this.formatCookies(cost - currentCookies) + " Cookies");
      }
      return this.guiItem(mat, title + " &8[&eLv. " + level + "&8]", lore, affordable || maxed);
   }

   @SuppressWarnings("deprecation")
   private ItemStack guiItem(Material mat, String name, List<String> lore, boolean glint) {
      ItemStack item = new ItemStack(mat);
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(color(name));
         if (lore != null && !lore.isEmpty()) {
            List<String> colored = new ArrayList<>(lore.size());
            for (String line : lore) {
               colored.add(color(line));
            }
            meta.setLore(colored);
         }
         if (glint) {
            meta.addEnchant(Enchantment.UNBREAKING, 1, true);
         }
         meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES);
         item.setItemMeta(meta);
      }
      return item;
   }

   @EventHandler(priority = EventPriority.HIGH)
   public void onUpgradeGuiClick(InventoryClickEvent event) {
      if (!(event.getInventory().getHolder() instanceof UpgradeGuiHolder holder)) {
         return;
      }
      event.setCancelled(true);
      if (!(event.getWhoClicked() instanceof Player player) || !player.getUniqueId().equals(holder.owner)) {
         return;
      }
      if (event.getClickedInventory() != event.getView().getTopInventory()) {
         return;
      }
      int slot = event.getRawSlot();
      if (slot == SLOT_CLOSE) {
         player.closeInventory();
         return;
      }
      int bulk = event.isShiftClick() ? 5 : 1;
      switch (slot) {
         case SLOT_CLICK_POWER -> this.tryBuyStandardUpgrade(player, "click-power", "Stärkere Klicks", bulk);
         case SLOT_MULTIPLIER -> this.tryBuyStandardUpgrade(player, "multiplier", "Cookie-Multiplikator", bulk);
         case SLOT_AUTO_CLICKER -> this.tryBuyStandardUpgrade(player, "auto-clicker", "Auto-Bäckerei", bulk);
         case SLOT_GOLDEN_COOKIE -> this.tryBuyStandardUpgrade(player, "golden-cookie", "Goldener Cookie", bulk);
         case SLOT_COMBO_BOOST -> this.tryBuyStandardUpgrade(player, "combo-boost", "Combo-Boost", bulk);
         case SLOT_PRESTIGE -> this.tryPrestige(player);
         default -> {
            return;
         }
      }
      this.renderUpgradeGui(player, event.getView().getTopInventory());
      this.refreshAllHolograms();
   }

   @EventHandler(priority = EventPriority.HIGH)
   public void onUpgradeGuiDrag(InventoryDragEvent event) {
      if (event.getInventory().getHolder() instanceof UpgradeGuiHolder) {
         event.setCancelled(true);
      }
   }

   private void tryBuyStandardUpgrade(Player player, String key, String displayName, int attempts) {
      String basePath = "upgrades." + key;
      if (!this.areUpgradesEnabled() || !this.config.getBoolean(basePath + ".enabled", true)) {
         return;
      }
      UUID id = player.getUniqueId();
      PlayerCookieData data = this.players.computeIfAbsent(id, k -> new PlayerCookieData(player.getName()));
      data.lastName = player.getName();
      int maxLevel = Math.max(1, this.config.getInt(basePath + ".max-level", 30));
      long baseCost = Math.max(1L, this.config.getLong(basePath + ".base-cost", 50L));
      double costMult = Math.max(1.05, this.config.getDouble(basePath + ".cost-multiplier", 1.6));

      int bought = 0;
      long totalSpent = 0L;
      for (int i = 0; i < Math.max(1, attempts); i++) {
         int cur = data.getUpgradeLevel(key);
         if (cur >= maxLevel) {
            if (bought == 0) {
               this.sendPath(player, "messages.upgrade-max", "&eDieses Upgrade ist bereits auf der Maximalstufe!");
               player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1.0f);
            }
            break;
         }
         long cost = calculateUpgradeCost(baseCost, costMult, cur);
         if (data.cookies < cost) {
            if (bought == 0) {
               this.send(player, this.formattedText(
                  "messages.upgrade-not-enough",
                  "&cNicht genug Cookies! Du brauchst &e%cost% Cookies &7(dir fehlen &c%missing%&7).",
                  "%cost%", this.formatCookies(cost),
                  "%missing%", this.formatCookies(cost - data.cookies)
               ));
               player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1.0f);
            }
            break;
         }
         data.cookies -= cost;
         data.setUpgradeLevel(key, cur + 1);
         totalSpent = safeAdd(totalSpent, cost);
         bought++;
      }

      if (bought > 0) {
         this.dirty = true;
         this.saveDataNow();
         player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.35f);
         this.send(player, this.formattedText(
            "messages.upgrade-bought",
            "&aUpgrade &e%upgrade% &aauf &fStufe %level% &aaufgewertet! &8(-%cost% Cookies)",
            "%upgrade%", displayName,
            "%level%", Integer.toString(data.getUpgradeLevel(key)),
            "%cost%", this.formatCookies(totalSpent)
         ));
      }
   }

   private void tryPrestige(Player player) {
      if (!this.areUpgradesEnabled() || !this.config.getBoolean("upgrades.prestige.enabled", true)) {
         return;
      }
      UUID id = player.getUniqueId();
      PlayerCookieData data = this.players.computeIfAbsent(id, k -> new PlayerCookieData(player.getName()));
      data.lastName = player.getName();
      int maxPrestige = Math.max(1, this.config.getInt("upgrades.prestige.max-prestige", 50));
      if (data.prestigeLevel >= maxPrestige) {
         this.sendPath(player, "messages.upgrade-max", "&eDieses Upgrade ist bereits auf der Maximalstufe!");
         player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1.0f);
         return;
      }
      long req = calculatePrestigeRequirement(
         this.config.getLong("upgrades.prestige.required-cookies", 1_000_000L),
         this.config.getDouble("upgrades.prestige.cost-scale-per-prestige", 2.5),
         data.prestigeLevel
      );
      if (data.cookies < req) {
         this.send(player, this.formattedText(
            "messages.prestige-not-enough",
            "&cFür Prestige &d%next% &cbenötigst du mindestens &e%cost% Cookies&c.",
            "%next%", Integer.toString(data.prestigeLevel + 1),
            "%cost%", this.formatCookies(req)
         ));
         player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1.0f);
         return;
      }
      data.cookies = 0L;
      data.clickPowerLevel = 0;
      data.multiplierLevel = 0;
      data.autoClickerLevel = 0;
      data.goldenCookieLevel = 0;
      data.comboBoostLevel = 0;
      data.multiplier = 1.0;
      data.prestigeLevel++;
      this.dirty = true;
      this.saveDataNow();
      double bonusPct = data.prestigeLevel * Math.max(0.05, this.config.getDouble("upgrades.prestige.bonus-per-prestige", 0.50)) * 100.0;
      player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.15f);
      this.send(player, this.formattedText(
         "messages.prestige-success",
         "&d&l✦ PRESTIGE %level%! &7Alle normalen Upgrades wurden zurückgesetzt — dein permanenter Bonus beträgt jetzt &d+%bonus%%&7!",
         "%level%", Integer.toString(data.prestigeLevel),
         "%bonus%", Long.toString(Math.round(bonusPct))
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
            List<String> suggestions = new ArrayList<>();
            if ("upgrades".startsWith(args[0].toLowerCase(Locale.ROOT))) {
               suggestions.add("upgrades");
            }
            suggestions.addAll(OfflinePlayerNames.suggest(sender, args[0]));
            return suggestions;
         }
         return List.of();
      }
      if (cmd.equals("cookietop")) {
         return List.of();
      }
      if (!PermissionUtil.hasSystemPermission(this.plugin, sender, ADMIN_PERMISSION)) {
         if (args.length == 1 && "upgrades".startsWith(args[0].toLowerCase(Locale.ROOT))) {
            return List.of("upgrades");
         }
         return List.of();
      }
      List<String> players = args.length == 2 ? OfflinePlayerNames.suggest(sender, args[1]) : List.of();
      return completeAdminArgs(args, players);
   }

   /** Reine, testbare Tab-Complete-Logik für /cookieclicker (/cc). */
   static List<String> completeAdminArgs(String[] args, List<String> playerSuggestions) {
      if (args == null || args.length == 0) {
         return List.of("upgrades", "giveblock", "block", "set", "remove", "list", "give", "setcookies", "reset", "resetupgrades", "reload");
      }
      if (args.length == 1) {
         return filterPrefix(List.of("upgrades", "giveblock", "block", "set", "remove", "list", "give", "setcookies", "reset", "resetupgrades", "reload"), args[0]);
      }
      String sub = args[0].toLowerCase(Locale.ROOT);
      if (args.length == 2) {
         if (sub.equals("set")) {
            return filterPrefix(List.of("here"), args[1]);
         }
         if (sub.equals("giveblock") || sub.equals("block") || sub.equals("item")
            || sub.equals("give") || sub.equals("setcookies") || sub.equals("reset") || sub.equals("resetupgrades")) {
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
      String trimmed = name.trim();
      Player online = Bukkit.getPlayerExact(trimmed);
      if (online != null) {
         return online;
      }
      try {
         return Bukkit.getOfflinePlayer(UUID.fromString(trimmed));
      } catch (IllegalArgumentException ignored) {
      }
      OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(trimmed);
      if (cached != null) {
         return cached;
      }
      for (Map.Entry<UUID, PlayerCookieData> e : this.players.entrySet()) {
         if (trimmed.equalsIgnoreCase(e.getValue().lastName)) {
            return Bukkit.getOfflinePlayer(e.getKey());
         }
      }
      return null;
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
                  data.clickPowerLevel = Math.max(0, pSec.getInt("upgrades.click-power", 0));
                  data.multiplierLevel = Math.max(0, pSec.getInt("upgrades.multiplier", 0));
                  data.autoClickerLevel = Math.max(0, pSec.getInt("upgrades.auto-clicker", 0));
                  data.goldenCookieLevel = Math.max(0, pSec.getInt("upgrades.golden-cookie", 0));
                  data.comboBoostLevel = Math.max(0, pSec.getInt("upgrades.combo-boost", 0));
                  data.prestigeLevel = Math.max(0, pSec.getInt("upgrades.prestige", 0));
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
         yaml.set(base + ".upgrades.click-power", d.clickPowerLevel);
         yaml.set(base + ".upgrades.multiplier", d.multiplierLevel);
         yaml.set(base + ".upgrades.auto-clicker", d.autoClickerLevel);
         yaml.set(base + ".upgrades.golden-cookie", d.goldenCookieLevel);
         yaml.set(base + ".upgrades.combo-boost", d.comboBoostLevel);
         yaml.set(base + ".upgrades.prestige", d.prestigeLevel);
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
      volatile int clickPowerLevel;
      volatile int multiplierLevel;
      volatile int autoClickerLevel;
      volatile int goldenCookieLevel;
      volatile int comboBoostLevel;
      volatile int prestigeLevel;

      PlayerCookieData(String lastName) {
         this.lastName = lastName == null ? "" : lastName;
      }

      int getUpgradeLevel(String key) {
         return switch (key) {
            case "click-power" -> this.clickPowerLevel;
            case "multiplier" -> this.multiplierLevel;
            case "auto-clicker" -> this.autoClickerLevel;
            case "golden-cookie" -> this.goldenCookieLevel;
            case "combo-boost" -> this.comboBoostLevel;
            case "prestige" -> this.prestigeLevel;
            default -> 0;
         };
      }

      void setUpgradeLevel(String key, int level) {
         int safe = Math.max(0, level);
         switch (key) {
            case "click-power" -> this.clickPowerLevel = safe;
            case "multiplier" -> this.multiplierLevel = safe;
            case "auto-clicker" -> this.autoClickerLevel = safe;
            case "golden-cookie" -> this.goldenCookieLevel = safe;
            case "combo-boost" -> this.comboBoostLevel = safe;
            case "prestige" -> this.prestigeLevel = safe;
            default -> {
            }
         }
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
