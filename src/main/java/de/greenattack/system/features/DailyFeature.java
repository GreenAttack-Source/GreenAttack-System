package de.greenattack.system.features;

import de.greenattack.system.economy.EconomyService;
import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.features.DailyEngine.DailyReward;
import de.greenattack.system.features.DailyEngine.PlayerDailyState;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Tägliche Belohnungen & Login-Streak (/daily, /belohnung, /streak):
 * - 6-Reihen-28-Tage-Kalender-GUI (4 Wochen × 7 Tage mit Meilensteinen an Tag 7, 14, 21, 28)
 * - Automatischer MySqlPlayerBridge (MPB)-Sync für Lobby & Survival + lokales YAML-Backup (data.yml)
 * - Frei konfigurierbare Geld-, Kristall- und Befehlsbelohnungen in features/daily/config.yml
 */
public final class DailyFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {

   public static final String USE_PERMISSION = "system.daily.use";
   public static final String ADMIN_PERMISSION = "system.daily.admin";

   private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
   private static final int[] CALENDAR_SLOTS = {
      10, 11, 12, 13, 14, 15, 16,
      19, 20, 21, 22, 23, 24, 25,
      28, 29, 30, 31, 32, 33, 34,
      37, 38, 39, 40, 41, 42, 43
   };

   private static final class DailyHolder implements InventoryHolder {
      final Map<Integer, Runnable> actions = new HashMap<>();
      Inventory inventory;

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private final File dataFile;
   private final Map<UUID, PlayerDailyState> states = new ConcurrentHashMap<>();
   private final Object ioLock = new Object();
   private final ExecutorService dbExecutor = Executors.newSingleThreadExecutor(r -> {
      Thread t = new Thread(r, "greenattack-daily-db");
      t.setDaemon(true);
      return t;
   });
   private volatile boolean dbActive = false;
   private volatile String dbTable = "player_data_daily";

   public DailyFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "daily");
      this.dataFile = this.featureFile("data.yml");
      if (ConfigDefaults.merge(plugin, this.config, "features/daily/config.yml", "milestones")) {
         this.save();
      }
      this.loadLocalData();
      this.configureMpbDatabase();
      Bukkit.getPluginManager().registerEvents(this, plugin);
   }

   public void reloadFeature() {
      this.reload();
      if (ConfigDefaults.merge(this.plugin, this.config, "features/daily/config.yml", "milestones")) {
         this.save();
      }
      this.loadLocalData();
      this.configureMpbDatabase();
   }

   public void shutdownFeature() {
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

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.send(sender, "&cDie täglichen Belohnungen sind derzeit deaktiviert.");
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
            this.send(sender, "&aDaily-System wurde neu geladen.");
            return true;
         }
         if (sub.equals("reset")) {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            if (args.length < 2) {
               this.send(sender, "&7Verwendung: &f/daily reset <Spieler>");
               return true;
            }
            UUID targetId = this.resolveUuid(args[1]);
            if (targetId == null) {
               this.send(sender, "&cSpieler &e" + args[1] + " &cwurde nicht gefunden.");
               return true;
            }
            this.states.put(targetId, PlayerDailyState.EMPTY);
            this.saveLocalData();
            this.pushStateToDb(targetId, PlayerDailyState.EMPTY);
            this.send(sender, "&aDaily-Streak für &e" + args[1] + " &awurde zurückgesetzt.");
            return true;
         }
         if (sub.equals("setstreak")) {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            if (args.length < 3) {
               this.send(sender, "&7Verwendung: &f/daily setstreak <Spieler> <Tage>");
               return true;
            }
            UUID targetId = this.resolveUuid(args[1]);
            if (targetId == null) {
               this.send(sender, "&cSpieler &e" + args[1] + " &cwurde nicht gefunden.");
               return true;
            }
            int days;
            try {
               days = Math.max(0, Integer.parseInt(args[2]));
            } catch (NumberFormatException ex) {
               this.send(sender, "&cBitte gib eine gültige Zahl ein.");
               return true;
            }
            PlayerDailyState cur = this.states.getOrDefault(targetId, PlayerDailyState.EMPTY);
            long yesterday = DailyEngine.todayEpochDay(this.nowZoned()) - 1L;
            PlayerDailyState updated = new PlayerDailyState(days, Math.max(cur.bestStreak(), days), cur.totalClaims(), days > 0 ? yesterday : Long.MIN_VALUE);
            this.states.put(targetId, updated);
            this.saveLocalData();
            this.pushStateToDb(targetId, updated);
            this.send(sender, "&aDaily-Streak für &e" + args[1] + " &aauf &e" + days + " Tage &agesetzt (heute abholbar).");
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
      this.openCalendarGui(player);
      return true;
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled() || !this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         return List.of();
      }
      String partial = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
      if (args.length == 1) {
         return List.of("reload", "reset", "setstreak").stream().filter(s -> s.startsWith(partial)).toList();
      }
      if (args.length == 2 && (args[0].equalsIgnoreCase("reset") || args[0].equalsIgnoreCase("setstreak"))) {
         return Bukkit.getOnlinePlayers().stream()
            .map(Player::getName)
            .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(partial))
            .sorted(String.CASE_INSENSITIVE_ORDER)
            .toList();
      }
      return List.of();
   }

   public void openCalendarGui(Player player) {
      DailyHolder holder = new DailyHolder();
      Inventory inv = Bukkit.createInventory(holder, 54, LEGACY.deserialize("&a✦ Tägliche Belohnungen"));
      holder.inventory = inv;

      ItemStack dark = this.makeItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of(), false);
      ItemStack accent = this.makeItem(Material.LIME_STAINED_GLASS_PANE, " ", List.of(), false);
      for (int i = 0; i < 54; i++) {
         int r = i / 9;
         int c = i % 9;
         if (r == 0 || r == 5 || c == 0 || c == 8) {
            inv.setItem(i, (i == 0 || i == 8 || i == 45 || i == 53) ? accent : dark);
         }
      }

      ZonedDateTime now = this.nowZoned();
      long today = DailyEngine.todayEpochDay(now);
      int cycleDays = this.cycleDays();
      int graceDays = this.graceDays();
      PlayerDailyState state = this.states.getOrDefault(player.getUniqueId(), PlayerDailyState.EMPTY);
      boolean claimedToday = DailyEngine.hasClaimedToday(state, today);
      int effectiveStreak = DailyEngine.effectiveCurrentStreak(state, today, graceDays);
      int todayCycleDay = DailyEngine.computeNextDayInCycle(state, today, cycleDays, graceDays);
      int completedInCurrentCycle = claimedToday
         ? ((Math.max(1, effectiveStreak) - 1) % cycleDays) + 1
         : (effectiveStreak > 0 ? ((effectiveStreak - 1) % cycleDays) + 1 : 0);
      if (!claimedToday && completedInCurrentCycle >= cycleDays) {
         completedInCurrentCycle = 0;
      }

      long secondsLeft = DailyEngine.secondsUntilTomorrow(now);
      List<String> infoLore = new ArrayList<>();
      infoLore.add("&7Aktuelle Serie: &a&l" + effectiveStreak + " Tage");
      infoLore.add("&7Beste Serie: &e" + state.bestStreak() + " Tage");
      infoLore.add("&7Gesamt abgeholt: &f" + state.totalClaims() + "x");
      infoLore.add("");
      if (claimedToday) {
         infoLore.add("&a✔ Heutige Belohnung bereits abgeholt!");
         infoLore.add("&7Nächste Belohnung in: &e" + KristallShopEngine.formatDuration(secondsLeft));
      } else {
         infoLore.add("&e★ Tag " + todayCycleDay + " ist heute abholbar!");
         infoLore.add("&7Klicke unten auf deinen leuchtenden Tag.");
      }
      inv.setItem(4, this.makeItem(Material.NETHER_STAR, "&a&l✦ Deine Login-Streak", infoLore, !claimedToday));

      Map<Integer, DailyReward> rewards = this.loadRewards(cycleDays);
      for (int day = 1; day <= cycleDays && day <= CALENDAR_SLOTS.length; day++) {
         int slot = CALENDAR_SLOTS[day - 1];
         DailyReward reward = rewards.get(day);
         boolean isDone = day <= completedInCurrentCycle;
         boolean isTodayClaimable = !claimedToday && day == todayCycleDay;

         List<String> lore = new ArrayList<>();
         if (reward.money() > 0.0) {
            lore.add("&7Geld: &e+" + this.formatMoney(reward.money()));
         }
         if (reward.crystals() > 0L) {
            lore.add("&7Kristalle: &b+" + KristallShopEngine.formatKristalle(reward.crystals()) + " ✦");
         }
         for (String line : reward.lore()) {
            lore.add(line);
         }
         lore.add("");

         Material icon;
         String itemTitle;
         boolean glint;
         if (isDone) {
            icon = Material.LIME_STAINED_GLASS_PANE;
            itemTitle = "&a✔ Tag " + day + (reward.milestone() ? " &8(&6Meilenstein&8)" : "");
            lore.add("&aBereits abgeholt!");
            glint = false;
         } else if (isTodayClaimable) {
            icon = reward.milestone() ? Material.NETHER_STAR : Material.CHEST_MINECART;
            itemTitle = "&e&l★ Tag " + day + " – JETZT ABHOLEN!";
            lore.add("&a▶ Linksklick zum Abholen!");
            glint = true;
            final DailyReward toClaim = reward;
            holder.actions.put(slot, () -> this.claimToday(player, toClaim));
         } else {
            icon = reward.icon();
            itemTitle = (reward.milestone() ? "&6&l✦ Tag " + day + " (Meilenstein)" : "&7Tag " + day);
            lore.add("&8Noch gesperrt");
            glint = reward.milestone();
         }

         ItemStack stack = this.makeItem(icon, itemTitle, lore, glint);
         stack.setAmount(Math.max(1, Math.min(64, day)));
         inv.setItem(slot, stack);
      }

      inv.setItem(49, this.makeItem(Material.BARRIER, "&cSchließen", List.of("&7Schließt das Kalender-Menü."), false));
      holder.actions.put(49, player::closeInventory);
      player.openInventory(inv);
   }

   private void claimToday(Player player, DailyReward reward) {
      ZonedDateTime now = this.nowZoned();
      long today = DailyEngine.todayEpochDay(now);
      PlayerDailyState current = this.states.getOrDefault(player.getUniqueId(), PlayerDailyState.EMPTY);
      if (DailyEngine.hasClaimedToday(current, today)) {
         player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
         this.send(player, "&eDu hast deine heutige Belohnung bereits abgeholt!");
         this.openCalendarGui(player);
         return;
      }

      PlayerDailyState next = DailyEngine.applyClaim(current, today, this.graceDays());
      this.states.put(player.getUniqueId(), next);
      this.saveLocalData();
      this.pushStateToDb(player.getUniqueId(), next);

      List<String> summary = new ArrayList<>();
      if (reward.money() > 0.0) {
         EconomyService eco = this.plugin.getEconomyService();
         if (eco != null && eco.deposit(player, reward.money())) {
            summary.add("&e+" + this.formatMoney(reward.money()));
         }
      }
      if (reward.crystals() > 0L) {
         KristallFeature kf = this.plugin.getKristallFeature();
         if (kf != null && kf.isEnabled()) {
            try {
               kf.depositBalance(player.getUniqueId(), reward.crystals());
               summary.add("&b+" + KristallShopEngine.formatKristalle(reward.crystals()) + " Kristalle");
            } catch (IOException ignored) {
            }
         }
      }
      for (String rawCmd : reward.commands()) {
         if (rawCmd != null && !rawCmd.isBlank()) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), rawCmd.replace("%player%", player.getName()));
         }
      }

      player.playSound(player.getLocation(), reward.milestone() ? Sound.UI_TOAST_CHALLENGE_COMPLETE : Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.15f);
      String rewardText = summary.isEmpty() ? "&aSonderbelohnung" : String.join(" &8& ", summary);
      this.send(player, "&a&l✦ DAILY ABGEHOLT! &7Tag &e" + reward.day() + " &8(Serie: &a" + next.streak() + " Tage&8) &8» " + rewardText);
      this.openCalendarGui(player);
   }

   @EventHandler
   public void onInventoryClick(InventoryClickEvent event) {
      if (!(event.getWhoClicked() instanceof Player)) {
         return;
      }
      if (event.getView().getTopInventory().getHolder() instanceof DailyHolder holder) {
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
      if (event.getView().getTopInventory().getHolder() instanceof DailyHolder) {
         event.setCancelled(true);
      }
   }

   @EventHandler
   public void onPlayerJoin(PlayerJoinEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player player = event.getPlayer();
      UUID id = player.getUniqueId();
      if (this.dbActive) {
         this.dbExecutor.submit(() -> {
            this.loadSingleFromDb(id);
            this.scheduleJoinReminder(id);
         });
      } else {
         this.scheduleJoinReminder(id);
      }
   }

   private void scheduleJoinReminder(UUID playerId) {
      if (!this.config.getBoolean("remind-on-join", true)) {
         return;
      }
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         Player p = Bukkit.getPlayer(playerId);
         if (p == null || !p.isOnline() || !this.isEnabled() || !this.hasFeaturePermission(p, USE_PERMISSION)) {
            return;
         }
         long today = DailyEngine.todayEpochDay(this.nowZoned());
         PlayerDailyState state = this.states.getOrDefault(playerId, PlayerDailyState.EMPTY);
         if (!DailyEngine.hasClaimedToday(state, today)) {
            int day = DailyEngine.computeNextDayInCycle(state, today, this.cycleDays(), this.graceDays());
            this.send(p, "&a✦ Deine tägliche Belohnung (&eTag " + day + "&a) wartet! Öffne &f/daily &azum Abholen.");
         }
      }, 60L);
   }

   // ------------------------------------------------------------------ Config, YAML & MPB-DB

   private int cycleDays() {
      return Math.max(7, Math.min(28, this.config.getInt("cycle-days", DailyEngine.DEFAULT_CYCLE_DAYS)));
   }

   private int graceDays() {
      return Math.max(0, this.config.getInt("grace-days", 0));
   }

   private ZonedDateTime nowZoned() {
      return ZonedDateTime.now(DailyEngine.resolveZone(this.config.getString("timezone", "Europe/Berlin")));
   }

   private Map<Integer, DailyReward> loadRewards(int cycleDays) {
      Map<Integer, DailyReward> map = new LinkedHashMap<>();
      double baseMoney = Math.max(0.0, this.config.getDouble("scaling.base-money", 100.0));
      double moneyStep = Math.max(0.0, this.config.getDouble("scaling.money-per-day", 25.0));
      long baseCrystals = Math.max(0L, this.config.getLong("scaling.base-crystals", 5L));
      long crystalStep = Math.max(0L, this.config.getLong("scaling.crystals-per-day", 1L));

      for (int day = 1; day <= cycleDays; day++) {
         boolean milestone = (day % 7 == 0);
         ConfigurationSection sec = this.config.getConfigurationSection("days." + day);
         if (sec != null) {
            String title = sec.getString("title", "Tag " + day);
            Material icon = Material.matchMaterial(sec.getString("icon", milestone ? "DIAMOND" : "CHEST"));
            if (icon == null || icon.isAir()) {
               icon = milestone ? Material.DIAMOND : Material.CHEST;
            }
            double money = sec.getDouble("money", baseMoney + (day - 1) * moneyStep);
            long crystals = sec.getLong("crystals", baseCrystals + (day - 1) * crystalStep);
            List<String> cmds = sec.getStringList("commands");
            List<String> lore = sec.getStringList("lore");
            map.put(day, new DailyReward(day, title, icon, money, crystals, cmds, lore, sec.getBoolean("milestone", milestone)));
         } else {
            double money = baseMoney + (day - 1) * moneyStep + (milestone ? 2500.0 * (day / 7) : 0.0);
            long crystals = baseCrystals + (day - 1) * crystalStep + (milestone ? 50L * (day / 7) : 0L);
            Material icon = milestone ? (day == 28 ? Material.NETHER_STAR : Material.DIAMOND) : Material.GRAY_STAINED_GLASS_PANE;
            List<String> lore = milestone ? List.of("&6★ Wochen-Meilenstein-Bonus!") : List.of();
            map.put(day, new DailyReward(day, "Tag " + day, icon, money, crystals, List.of(), lore, milestone));
         }
      }
      return map;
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

   private void loadLocalData() {
      synchronized (this.ioLock) {
         if (!this.dataFile.isFile()) {
            return;
         }
         YamlConfiguration yml = YamlConfiguration.loadConfiguration(this.dataFile);
         ConfigurationSection players = yml.getConfigurationSection("players");
         if (players == null) {
            return;
         }
         for (String uuidStr : players.getKeys(false)) {
            try {
               UUID id = UUID.fromString(uuidStr);
               ConfigurationSection s = players.getConfigurationSection(uuidStr);
               if (s != null) {
                  this.states.put(id, new PlayerDailyState(
                     s.getInt("streak", 0),
                     s.getInt("best-streak", 0),
                     s.getInt("total-claims", 0),
                     s.getLong("last-claim-day", Long.MIN_VALUE)
                  ));
               }
            } catch (IllegalArgumentException ignored) {
            }
         }
      }
   }

   private void saveLocalData() {
      synchronized (this.ioLock) {
         YamlConfiguration yml = new YamlConfiguration();
         for (Map.Entry<UUID, PlayerDailyState> e : this.states.entrySet()) {
            String base = "players." + e.getKey();
            PlayerDailyState s = e.getValue();
            yml.set(base + ".streak", s.streak());
            yml.set(base + ".best-streak", s.bestStreak());
            yml.set(base + ".total-claims", s.totalClaims());
            yml.set(base + ".last-claim-day", s.lastClaimEpochDay());
         }
         try {
            File parent = this.dataFile.getParentFile();
            if (parent != null && !parent.isDirectory()) {
               parent.mkdirs();
            }
            yml.save(this.dataFile);
         } catch (IOException ex) {
            this.plugin.getLogger().warning("[Daily] Konnte data.yml nicht speichern: " + ex.getMessage());
         }
      }
   }

   private void configureMpbDatabase() {
      this.dbActive = false;
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (mpb == null || !mpb.isDailySyncActive()) {
         return;
      }
      String prefix = mpb.getKristallShopTablePrefix().replaceAll("[^a-zA-Z0-9_]", "");
      if (prefix.isEmpty()) {
         prefix = "player_data_";
      }
      this.dbTable = prefix + "daily";
      this.dbActive = true;
      this.dbExecutor.submit(() -> {
         try (Connection conn = mpb.openKristallShopConnection(); Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + this.dbTable + "` ("
               + "`uuid` VARCHAR(36) PRIMARY KEY, `streak` INT NOT NULL, `best_streak` INT NOT NULL, "
               + "`total_claims` INT NOT NULL, `last_claim_day` BIGINT NOT NULL)");
            try (ResultSet rs = st.executeQuery("SELECT `uuid`, `streak`, `best_streak`, `total_claims`, `last_claim_day` FROM `" + this.dbTable + "`")) {
               while (rs.next()) {
                  try {
                     UUID id = UUID.fromString(rs.getString(1));
                     this.states.put(id, new PlayerDailyState(rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getLong(5)));
                  } catch (IllegalArgumentException ignored) {
                  }
               }
            }
         } catch (Exception ex) {
            this.plugin.getLogger().warning("[Daily] MPB-DB-Init fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
      });
   }

   private void loadSingleFromDb(UUID playerId) {
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (!this.dbActive || mpb == null) {
         return;
      }
      try (Connection conn = mpb.openKristallShopConnection();
           PreparedStatement ps = conn.prepareStatement("SELECT `streak`, `best_streak`, `total_claims`, `last_claim_day` FROM `" + this.dbTable + "` WHERE `uuid` = ?")) {
         ps.setString(1, playerId.toString());
         try (ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
               this.states.put(playerId, new PlayerDailyState(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getLong(4)));
            }
         }
      } catch (SQLException ignored) {
      }
   }

   private void pushStateToDb(UUID playerId, PlayerDailyState state) {
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (!this.dbActive || mpb == null) {
         return;
      }
      this.dbExecutor.submit(() -> {
         try (Connection conn = mpb.openKristallShopConnection();
              PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO `" + this.dbTable + "` (`uuid`, `streak`, `best_streak`, `total_claims`, `last_claim_day`) VALUES (?, ?, ?, ?, ?) "
                    + "ON DUPLICATE KEY UPDATE `streak`=VALUES(`streak`), `best_streak`=VALUES(`best_streak`), "
                    + "`total_claims`=VALUES(`total_claims`), `last_claim_day`=VALUES(`last_claim_day`)")) {
            ps.setString(1, playerId.toString());
            ps.setInt(2, state.streak());
            ps.setInt(3, state.bestStreak());
            ps.setInt(4, state.totalClaims());
            ps.setLong(5, state.lastClaimEpochDay());
            ps.executeUpdate();
         } catch (Exception ex) {
            this.plugin.getLogger().warning("[Daily] MPB-DB-Write fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
      });
   }
}
