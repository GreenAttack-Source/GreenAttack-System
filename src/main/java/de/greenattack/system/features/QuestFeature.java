package de.greenattack.system.features;

import de.greenattack.system.economy.EconomyService;
import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.features.QuestEngine.QuestDef;
import de.greenattack.system.features.QuestEngine.QuestScope;
import de.greenattack.system.features.QuestEngine.QuestType;
import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitTask;

/**
 * Tägliche & Wöchentliche Quests (/quests, /quest, /aufgaben):
 * - 6-Reihen-2-Tab-GUI (Tägliche & Wöchentliche Aufgaben mit Fortschrittsbalken & 1-Klick-Belohnung)
 * - Direkte Hooks in Parkour, Duell, /markt & /sell sowie Minecraft-Mining, Mobs, Angeln, Crafting & Spielzeit
 * - Automatischer MySqlPlayerBridge (MPB)-Sync für Lobby & Survival + lokales YAML-Backup (data.yml)
 */
public final class QuestFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {

   public static final String USE_PERMISSION = "system.quests.use";
   public static final String ADMIN_PERMISSION = "system.quests.admin";

   private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

   private static final class QuestHolder implements InventoryHolder {
      final QuestScope tab;
      final Map<Integer, Runnable> actions = new HashMap<>();
      Inventory inventory;

      QuestHolder(QuestScope tab) {
         this.tab = tab;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private final File dataFile;
   private final Map<String, Long> progressMap = new ConcurrentHashMap<>();
   private final Set<String> claimedSet = ConcurrentHashMap.newKeySet();
   private final Object ioLock = new Object();
   private final ExecutorService dbExecutor = Executors.newSingleThreadExecutor(r -> {
      Thread t = new Thread(r, "greenattack-quests-db");
      t.setDaemon(true);
      return t;
   });

   private volatile int rerollSalt = 0;
   private volatile boolean dbActive = false;
   private volatile String dbTable = "player_data_quests";
   private BukkitTask playtimeTask;

   public QuestFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "quests");
      this.dataFile = this.featureFile("data.yml");
      if (ConfigDefaults.merge(plugin, this.config, "features/quests/config.yml", "daily-pool", "weekly-pool")) {
         this.save();
      }
      this.loadLocalData();
      this.configureMpbDatabase();
      Bukkit.getPluginManager().registerEvents(this, plugin);
      this.startPlaytimeTask();
   }

   public void reloadFeature() {
      this.reload();
      if (ConfigDefaults.merge(this.plugin, this.config, "features/quests/config.yml", "daily-pool", "weekly-pool")) {
         this.save();
      }
      this.loadLocalData();
      this.configureMpbDatabase();
      this.startPlaytimeTask();
   }

   public void shutdownFeature() {
      if (this.playtimeTask != null) {
         this.playtimeTask.cancel();
         this.playtimeTask = null;
      }
      this.saveLocalData();
      this.dbExecutor.shutdown();
      try {
         this.dbExecutor.awaitTermination(3, TimeUnit.SECONDS);
      } catch (InterruptedException ignored) {
         Thread.currentThread().interrupt();
      }
   }

   public void onMpbDatabaseReady() {
      if (this.isEnabled()) {
         this.configureMpbDatabase();
      }
   }

   private void startPlaytimeTask() {
      if (this.playtimeTask != null) {
         this.playtimeTask.cancel();
         this.playtimeTask = null;
      }
      if (!this.isEnabled() || !this.plugin.isEnabled()) {
         return;
      }
      this.playtimeTask = Bukkit.getScheduler().runTaskTimer(this.plugin, () -> {
         if (!this.isEnabled()) {
            return;
         }
         for (Player online : Bukkit.getOnlinePlayers()) {
            this.recordProgress(online, QuestType.PLAYTIME_MINUTES, null, 1L);
         }
      }, 20L * 60L, 20L * 60L);
   }

   // ------------------------------------------------------------------ Öffentliche Progress-Hook-API

   public void recordProgress(Player player, QuestType type, long delta) {
      this.recordProgress(player, type, null, delta);
   }

   public void recordProgress(Player player, QuestType type, String filterToken, long delta) {
      if (!this.isEnabled() || player == null || type == null || delta <= 0L) {
         return;
      }
      ZonedDateTime now = this.nowZoned();
      boolean anyChanged = false;
      for (QuestScope scope : QuestScope.values()) {
         String periodId = QuestEngine.currentPeriodId(now, scope);
         List<QuestDef> active = this.getActiveQuests(scope, periodId);
         for (QuestDef q : active) {
            if (q.type() != type || !q.matchesFilter(filterToken)) {
               continue;
            }
            String key = progressKey(player.getUniqueId(), q.id(), periodId);
            if (this.claimedSet.contains(key)) {
               continue;
            }
            long prev = this.progressMap.getOrDefault(key, 0L);
            if (prev >= q.target()) {
               continue;
            }
            long next = Math.min(q.target(), prev + delta);
            this.progressMap.put(key, next);
            anyChanged = true;
            this.pushProgressToDb(key, next, false);

            if (prev < q.target() && next >= q.target()) {
               player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.3f);
               this.send(player, "&a&l✦ QUEST ABGESCHLOSSEN! &e" + q.title() + " &8» &7Hol dir deine Belohnung mit &f/quests&7!");
            }
         }
      }
      if (anyChanged) {
         this.saveLocalData();
      }
   }

   // ------------------------------------------------------------------ Commands (/quests)

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.send(sender, "&cDas Quest-System ist derzeit deaktiviert.");
         return true;
      }
      if (args.length > 0) {
         String sub = args[0].toLowerCase(Locale.ROOT);
         if (sub.equals("reload")) {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            this.reloadFeature();
            this.send(sender, "&aQuests wurden neu geladen.");
            return true;
         }
         if (sub.equals("reroll")) {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            this.rerollSalt++;
            this.saveLocalData();
            this.send(sender, "&aDie aktiven Quests wurden sofort neu ausgelost!");
            return true;
         }
         if (sub.equals("reset")) {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            if (args.length < 2) {
               this.send(sender, "&7Verwendung: &f/quests reset <Spieler>");
               return true;
            }
            UUID targetId = this.resolveUuid(args[1]);
            if (targetId == null) {
               this.send(sender, "&cSpieler &e" + args[1] + " &cwurde nicht gefunden.");
               return true;
            }
            String prefix = targetId + "|";
            this.progressMap.keySet().removeIf(k -> k.startsWith(prefix));
            this.claimedSet.removeIf(k -> k.startsWith(prefix));
            this.saveLocalData();
            this.deletePlayerFromDb(targetId);
            this.send(sender, "&aQuest-Fortschritt für &e" + args[1] + " &awurde zurückgesetzt.");
            return true;
         }
      }

      if (!(sender instanceof Player player)) {
         this.send(sender, "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }
      if (!this.hasFeaturePermission(player, USE_PERMISSION)) {
         this.send(player, "&cDazu hast du keine Rechte.");
         return true;
      }
      QuestScope tab = (args.length > 0 && args[0].toLowerCase(Locale.ROOT).startsWith("w")) ? QuestScope.WEEKLY : QuestScope.DAILY;
      this.openQuestsGui(player, tab);
      return true;
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      String partial = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
      if (args.length == 1) {
         List<String> opts = new ArrayList<>(List.of("daily", "weekly"));
         if (this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
            opts.addAll(List.of("reload", "reroll", "reset"));
         }
         return opts.stream().filter(s -> s.startsWith(partial)).toList();
      }
      if (args.length == 2 && args[0].equalsIgnoreCase("reset") && this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         return Bukkit.getOnlinePlayers().stream()
            .map(Player::getName)
            .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(partial))
            .sorted(String.CASE_INSENSITIVE_ORDER)
            .toList();
      }
      return List.of();
   }

   // ------------------------------------------------------------------ GUI (/quests)

   public void openQuestsGui(Player player, QuestScope tab) {
      QuestHolder holder = new QuestHolder(tab);
      String title = tab == QuestScope.DAILY ? "&a✦ Quests &8» &eTäglich" : "&a✦ Quests &8» &dWöchentlich";
      Inventory inv = Bukkit.createInventory(holder, 54, LEGACY.deserialize(title));
      holder.inventory = inv;

      ItemStack dark = this.makeItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of(), false);
      ItemStack accent = this.makeItem(Material.LIGHT_BLUE_STAINED_GLASS_PANE, " ", List.of(), false);
      for (int i = 0; i < 54; i++) {
         int r = i / 9;
         int c = i % 9;
         if (r == 0 || r == 5 || c == 0 || c == 8) {
            inv.setItem(i, (i == 0 || i == 8 || i == 45 || i == 53) ? accent : dark);
         }
      }

      ZonedDateTime now = this.nowZoned();
      long dailyLeft = QuestEngine.secondsUntilReset(now, QuestScope.DAILY);
      long weeklyLeft = QuestEngine.secondsUntilReset(now, QuestScope.WEEKLY);

      inv.setItem(2, this.makeItem(
         Material.SUNFLOWER,
         tab == QuestScope.DAILY ? "&e&l✦ Tägliche Quests &8(Aktiv)" : "&eTägliche Quests",
         List.of("&7Wechseln jeden Tag um 00:00 Uhr.", "&7Nächster Reset in: &f" + KristallShopEngine.formatDuration(dailyLeft), "", "&a▶ Klicke zum Anzeigen"),
         tab == QuestScope.DAILY
      ));
      holder.actions.put(2, () -> this.openQuestsGui(player, QuestScope.DAILY));

      inv.setItem(6, this.makeItem(
         Material.NETHER_STAR,
         tab == QuestScope.WEEKLY ? "&d&l✦ Wöchentliche Quests &8(Aktiv)" : "&dWöchentliche Quests",
         List.of("&7Große Aufgaben mit extra viel Geld!", "&7Nächster Reset in: &f" + KristallShopEngine.formatDuration(weeklyLeft), "", "&a▶ Klicke zum Anzeigen"),
         tab == QuestScope.WEEKLY
      ));
      holder.actions.put(6, () -> this.openQuestsGui(player, QuestScope.WEEKLY));

      String periodId = QuestEngine.currentPeriodId(now, tab);
      List<QuestDef> active = this.getActiveQuests(tab, periodId);
      int[] slots = centeredRowSlots(active.size(), 18);

      for (int i = 0; i < active.size() && i < slots.length; i++) {
         QuestDef q = active.get(i);
         int slot = slots[i];
         String key = progressKey(player.getUniqueId(), q.id(), periodId);
         long cur = this.progressMap.getOrDefault(key, 0L);
         boolean claimed = this.claimedSet.contains(key);
         boolean completed = cur >= q.target();

         List<String> lore = new ArrayList<>(q.lore());
         lore.add("");
         lore.add("&7Fortschritt: &f" + KristallShopEngine.formatKristalle(cur) + " &8/ &e" + KristallShopEngine.formatKristalle(q.target()));
         lore.add(QuestEngine.progressBar(cur, q.target(), 12));
         lore.add("");
         lore.add("&7Belohnung:");
         if (q.rewardMoney() > 0.0) {
            lore.add("  &8• &e+" + this.formatMoney(q.rewardMoney()));
         }
         lore.add("");

         Material icon;
         String itemTitle;
         boolean glint;
         if (claimed) {
            icon = Material.LIME_DYE;
            itemTitle = "&a✔ " + q.title();
            lore.add("&aBelohnung bereits abgeholt!");
            glint = false;
         } else if (completed) {
            icon = Material.CHEST_MINECART;
            itemTitle = "&e&l★ " + q.title() + " &a(FERTIG!)";
            lore.add("&a▶ Linksklick zum Abholen!");
            glint = true;
            final QuestDef claimable = q;
            holder.actions.put(slot, () -> this.claimQuest(player, claimable, periodId, tab));
         } else {
            icon = q.icon();
            itemTitle = "&f&l" + q.title();
            lore.add("&7Noch in Arbeit...");
            glint = false;
         }
         inv.setItem(slot, this.makeItem(icon, itemTitle, lore, glint));
      }

      inv.setItem(49, this.makeItem(Material.BARRIER, "&cSchließen", List.of("&7Schließt das Quest-Menü."), false));
      holder.actions.put(49, player::closeInventory);
      player.openInventory(inv);
   }

   private void claimQuest(Player player, QuestDef quest, String periodId, QuestScope tab) {
      String key = progressKey(player.getUniqueId(), quest.id(), periodId);
      if (this.claimedSet.contains(key)) {
         this.openQuestsGui(player, tab);
         return;
      }
      long cur = this.progressMap.getOrDefault(key, 0L);
      if (cur < quest.target()) {
         player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
         this.openQuestsGui(player, tab);
         return;
      }
      this.claimedSet.add(key);
      this.saveLocalData();
      this.pushProgressToDb(key, cur, true);

      List<String> parts = new ArrayList<>();
      if (quest.rewardMoney() > 0.0) {
         long roundedAmount = Math.max(1L, Math.round(quest.rewardMoney()));
         Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "eco give " + player.getName() + " " + roundedAmount);
         parts.add("&e+" + this.formatMoney(roundedAmount));
      }
      for (String cmd : quest.rewardCommands()) {
         if (cmd != null && !cmd.isBlank()) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.replace("%player%", player.getName()));
         }
      }
      player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.15f);
      String rewardText = parts.isEmpty() ? "&aBelohnung erhalten" : String.join(" &8& ", parts);
      this.send(player, "&a&l✦ QUEST-BELOHNUNG! &e" + quest.title() + " &8» " + rewardText);
      this.openQuestsGui(player, tab);
   }

   private static int[] centeredRowSlots(int count, int rowStart) {
      return switch (Math.max(0, count)) {
         case 0 -> new int[0];
         case 1 -> new int[] {rowStart + 4};
         case 2 -> new int[] {rowStart + 3, rowStart + 5};
         case 3 -> new int[] {rowStart + 2, rowStart + 4, rowStart + 6};
         case 4 -> new int[] {rowStart + 2, rowStart + 3, rowStart + 5, rowStart + 6};
         case 5 -> new int[] {rowStart + 2, rowStart + 3, rowStart + 4, rowStart + 5, rowStart + 6};
         default -> new int[] {rowStart + 1, rowStart + 2, rowStart + 3, rowStart + 4, rowStart + 5, rowStart + 6, rowStart + 7};
      };
   }

   // ------------------------------------------------------------------ Minecraft-Events

   @EventHandler
   public void onInventoryClick(InventoryClickEvent event) {
      if (!(event.getWhoClicked() instanceof Player)) {
         return;
      }
      if (event.getView().getTopInventory().getHolder() instanceof QuestHolder holder) {
         event.setCancelled(true);
         if (event.getClickedInventory() == event.getView().getTopInventory()) {
            Runnable action = holder.actions.get(event.getSlot());
            if (action != null) {
               action.run();
            }
         }
      }
   }

   @EventHandler
   public void onInventoryDrag(InventoryDragEvent event) {
      if (event.getView().getTopInventory().getHolder() instanceof QuestHolder) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onBlockBreak(BlockBreakEvent event) {
      this.recordProgress(event.getPlayer(), QuestType.MINE_BLOCKS, event.getBlock().getType().name(), 1L);
   }

   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onEntityDeath(EntityDeathEvent event) {
      Player killer = event.getEntity().getKiller();
      if (killer != null) {
         this.recordProgress(killer, QuestType.KILL_MOBS, event.getEntityType().name(), 1L);
      }
   }

   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onFish(PlayerFishEvent event) {
      if (event.getState() == PlayerFishEvent.State.CAUGHT_FISH) {
         this.recordProgress(event.getPlayer(), QuestType.FISH_ITEMS, null, 1L);
      }
   }

   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onCraft(CraftItemEvent event) {
      if (event.getWhoClicked() instanceof Player player && event.getCurrentItem() != null) {
         int amt = Math.max(1, event.getCurrentItem().getAmount());
         this.recordProgress(player, QuestType.CRAFT_ITEMS, event.getCurrentItem().getType().name(), amt);
      }
   }

   @EventHandler
   public void onPlayerJoin(PlayerJoinEvent event) {
      if (this.isEnabled() && this.dbActive) {
         UUID id = event.getPlayer().getUniqueId();
         this.dbExecutor.submit(() -> this.loadPlayerFromDb(id));
      }
   }

   // ------------------------------------------------------------------ Config, YAML & MPB-DB

   private List<QuestDef> getActiveQuests(QuestScope scope, String periodId) {
      String sectionPath = scope == QuestScope.WEEKLY ? "weekly.pool" : "daily.pool";
      int count = Math.max(1, Math.min(7, this.config.getInt(scope == QuestScope.WEEKLY ? "weekly.active-count" : "daily.active-count",
         scope == QuestScope.WEEKLY ? 3 : 4)));
      List<QuestDef> pool = new ArrayList<>();
      ConfigurationSection sec = this.config.getConfigurationSection(sectionPath);
      if (sec == null) {
         return List.of();
      }
      for (String id : sec.getKeys(false)) {
         ConfigurationSection q = sec.getConfigurationSection(id);
         if (q == null) {
            continue;
         }
         QuestType type = QuestType.parse(q.getString("type", ""));
         if (type == null) {
            continue;
         }
         String title = q.getString("title", id);
         Material icon = Material.matchMaterial(q.getString("icon", "PAPER"));
         if (icon == null || icon.isAir()) {
            icon = Material.PAPER;
         }
         long target = Math.max(1L, q.getLong("target", 10L));
         Set<String> filters = new HashSet<>();
         for (String f : q.getStringList("filter")) {
            if (f != null && !f.isBlank()) {
               filters.add(f.trim().toUpperCase(Locale.ROOT));
            }
         }
         double money = Math.max(0.0, q.getDouble("reward.money", 0.0));
         long crystals = Math.max(0L, q.getLong("reward.crystals", 0L));
         List<String> cmds = q.getStringList("reward.commands");
         List<String> lore = q.getStringList("lore");
         pool.add(new QuestDef(scope.name().toLowerCase(Locale.ROOT) + ":" + id, scope, type, title, icon, target, filters, money, crystals, cmds, lore));
      }
      return QuestEngine.pickActiveQuests(pool, periodId, this.rerollSalt, count);
   }

   private ZonedDateTime nowZoned() {
      return ZonedDateTime.now(DailyEngine.resolveZone(this.config.getString("timezone", "Europe/Berlin")));
   }

   private String formatMoney(double amount) {
      EconomyService eco = this.plugin.getEconomyService();
      return eco != null ? eco.format(amount) : String.format(Locale.GERMANY, "%.0f $", amount);
   }

   private UUID resolveUuid(String rawName) {
      Player online = Bukkit.getPlayerExact(rawName);
      if (online != null) {
         return online.getUniqueId();
      }
      OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(rawName);
      return cached != null ? cached.getUniqueId() : null;
   }

   private ItemStack makeItem(Material mat, String name, List<String> loreLines, boolean glint) {
      ItemStack item = new ItemStack(mat == null || mat.isAir() ? Material.STONE : mat);
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.displayName(LEGACY.deserialize(name == null ? "" : name).decoration(TextDecoration.ITALIC, false));
         if (loreLines != null && !loreLines.isEmpty()) {
            List<Component> lore = new ArrayList<>(loreLines.size());
            for (String line : loreLines) {
               lore.add(LEGACY.deserialize(line == null ? "" : line).decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
         }
         if (glint) {
            meta.addEnchant(Enchantment.UNBREAKING, 1, true);
         }
         meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES);
         item.setItemMeta(meta);
      }
      return item;
   }

   private static String progressKey(UUID playerId, String questId, String periodId) {
      return playerId + "|" + questId + "|" + periodId;
   }

   private void loadLocalData() {
      synchronized (this.ioLock) {
         if (!this.dataFile.isFile()) {
            return;
         }
         YamlConfiguration yml = YamlConfiguration.loadConfiguration(this.dataFile);
         this.rerollSalt = yml.getInt("reroll-salt", 0);
         ConfigurationSection prog = yml.getConfigurationSection("progress");
         if (prog != null) {
            for (String k : prog.getKeys(false)) {
               this.progressMap.put(k, Math.max(0L, prog.getLong(k, 0L)));
            }
         }
         for (String c : yml.getStringList("claimed")) {
            if (c != null && !c.isBlank()) {
               this.claimedSet.add(c);
            }
         }
      }
   }

   private void saveLocalData() {
      synchronized (this.ioLock) {
         YamlConfiguration yml = new YamlConfiguration();
         yml.set("reroll-salt", this.rerollSalt);
         for (Map.Entry<String, Long> e : this.progressMap.entrySet()) {
            yml.set("progress." + e.getKey(), e.getValue());
         }
         yml.set("claimed", new ArrayList<>(this.claimedSet));
         try {
            File parent = this.dataFile.getParentFile();
            if (parent != null && !parent.isDirectory()) {
               parent.mkdirs();
            }
            yml.save(this.dataFile);
         } catch (IOException ex) {
            this.plugin.getLogger().warning("[Quests] Konnte data.yml nicht speichern: " + ex.getMessage());
         }
      }
   }

   private void configureMpbDatabase() {
      this.dbActive = false;
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (mpb == null || !mpb.isQuestsSyncActive()) {
         return;
      }
      String prefix = mpb.getKristallShopTablePrefix().replaceAll("[^a-zA-Z0-9_]", "");
      if (prefix.isEmpty()) {
         prefix = "player_data_";
      }
      this.dbTable = prefix + "quests";
      this.dbActive = true;
      this.dbExecutor.submit(() -> {
         try (Connection conn = mpb.openKristallShopConnection(); Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + this.dbTable + "` ("
               + "`quest_key` VARCHAR(191) PRIMARY KEY, `progress` BIGINT NOT NULL, `claimed` TINYINT(1) NOT NULL DEFAULT 0)");
            try (ResultSet rs = st.executeQuery("SELECT `quest_key`, `progress`, `claimed` FROM `" + this.dbTable + "`")) {
               while (rs.next()) {
                  String k = rs.getString(1);
                  long p = rs.getLong(2);
                  boolean cl = rs.getBoolean(3);
                  this.progressMap.merge(k, p, Math::max);
                  if (cl) {
                     this.claimedSet.add(k);
                  }
               }
            }
         } catch (Exception ex) {
            this.plugin.getLogger().warning("[Quests] MPB-DB-Init fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
      });
   }

   private void loadPlayerFromDb(UUID playerId) {
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (!this.dbActive || mpb == null) {
         return;
      }
      try (Connection conn = mpb.openKristallShopConnection();
           PreparedStatement ps = conn.prepareStatement("SELECT `quest_key`, `progress`, `claimed` FROM `" + this.dbTable + "` WHERE `quest_key` LIKE ?")) {
         ps.setString(1, playerId + "|%");
         try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
               String k = rs.getString(1);
               this.progressMap.merge(k, rs.getLong(2), Math::max);
               if (rs.getBoolean(3)) {
                  this.claimedSet.add(k);
               }
            }
         }
      } catch (SQLException ignored) {
      }
   }

   private void pushProgressToDb(String key, long progress, boolean claimed) {
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (!this.dbActive || mpb == null) {
         return;
      }
      this.dbExecutor.submit(() -> {
         try (Connection conn = mpb.openKristallShopConnection();
              PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO `" + this.dbTable + "` (`quest_key`, `progress`, `claimed`) VALUES (?, ?, ?) "
                    + "ON DUPLICATE KEY UPDATE `progress`=GREATEST(`progress`, VALUES(`progress`)), `claimed`=GREATEST(`claimed`, VALUES(`claimed`))")) {
            ps.setString(1, key);
            ps.setLong(2, progress);
            ps.setBoolean(3, claimed);
            ps.executeUpdate();
         } catch (Exception ex) {
            this.plugin.getLogger().warning("[Quests] MPB-DB-Write fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
      });
   }

   private void deletePlayerFromDb(UUID playerId) {
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (!this.dbActive || mpb == null) {
         return;
      }
      this.dbExecutor.submit(() -> {
         try (Connection conn = mpb.openKristallShopConnection();
              PreparedStatement ps = conn.prepareStatement("DELETE FROM `" + this.dbTable + "` WHERE `quest_key` LIKE ?")) {
            ps.setString(1, playerId + "|%");
            ps.executeUpdate();
         } catch (SQLException ignored) {
         }
      });
   }
}
