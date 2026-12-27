package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.features.KristallShopEngine.ActiveBooster;
import de.greenattack.system.features.KristallShopEngine.BoosterType;
import de.greenattack.system.features.KristallShopEngine.CrateOffer;
import de.greenattack.system.features.KristallShopEngine.RotatingOffer;
import de.greenattack.system.features.KristallShopEngine.RotationMode;
import de.greenattack.system.features.KristallShopEngine.UpgradeType;
import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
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
import org.bukkit.Sound;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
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
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitTask;

/**
 * GreenAttack Kristall-Shop (/kristallshop, /kshop, /cshop) & Mobiler Rucksack (/backpack, /bp):
 * - Tab 1: Komfort-Upgrades (+Chunks, +Homes, +AH-Slots, +Clan-Tresor-Seiten, +Rucksack-Reihen)
 * - Tab 2: Globale Server-Booster (XP, Sell, Geld-Meta verlängern/boosten/Wunsch-Meta) & seltene Crate-Keys (mit Wochenlimit)
 * - Tab 3: Rotierender Wochen-/Monatsshop (deterministisch synchron über alle Server)
 * - Mobiler Rucksack (1..6 Reihen = 9..54 Slots) mit nativer Paper-Byte-Serialisierung (ohne NMS) & optionalem MySQL-/MariaDB-Sync
 */
public final class KristallShopFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {

   public static final String USE_PERMISSION = "system.kristallshop.use";
   public static final String ADMIN_PERMISSION = "system.kristallshop.admin";
   public static final String BACKPACK_PERMISSION = "system.backpack.use";

   private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

   private static final int[] CRATE_SLOTS = {29, 30, 31, 32, 33, 38, 39, 40, 41, 42};
   private static final int[] WISH_ITEM_SLOTS = {
      10, 11, 12, 13, 14, 15, 16,
      19, 20, 21, 22, 23, 24, 25,
      28, 29, 30, 31, 32, 33, 34,
      37, 38, 39, 40, 41, 42, 43
   };

   public enum ShopTab {
      UPGRADES,
      BOOSTERS_KEYS,
      ROTATION
   }

   private static final class ShopHolder implements InventoryHolder {
      final ShopTab tab;
      final Map<Integer, Runnable> actions = new HashMap<>();
      Inventory inventory;

      ShopHolder(ShopTab tab) {
         this.tab = tab;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private static final class WishMetaHolder implements InventoryHolder {
      final int page;
      final Map<Integer, Material> slotMaterials = new HashMap<>();
      Inventory inventory;

      WishMetaHolder(int page) {
         this.page = page;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private static final class BackpackHolder implements InventoryHolder {
      final UUID ownerId;
      final int rows;
      Inventory inventory;

      BackpackHolder(UUID ownerId, int rows) {
         this.ownerId = ownerId;
         this.rows = rows;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private record DbCfg(
      String jdbcUrl,
      String user,
      String password,
      String host,
      String upgradesTable,
      String limitsTable,
      String boostersTable,
      String backpacksTable
   ) {
   }

   private final File dataFile;
   private final Map<String, Integer> upgradeLevels = new ConcurrentHashMap<>();
   private final Map<String, Integer> purchaseCounts = new ConcurrentHashMap<>();
   private final Map<BoosterType, ActiveBooster> activeBoosters = new ConcurrentHashMap<>();
   private final Map<UUID, String> backpackData = new ConcurrentHashMap<>();
   private final Map<UUID, BackpackHolder> openBackpacks = new ConcurrentHashMap<>();
   private final Object saveLock = new Object();

   private volatile int rotationSalt = 0;
   private volatile DbCfg dbCfg;
   private volatile boolean dbActive = false;
   private final ExecutorService dbExecutor = Executors.newSingleThreadExecutor(r -> {
      Thread t = new Thread(r, "greenattack-kristallshop-db");
      t.setDaemon(true);
      return t;
   });

   private BukkitTask boosterTickTask;
   private BukkitTask dbSyncTask;
   private BossBar boosterBossBar;

   public KristallShopFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "kristallshop");
      this.dataFile = this.featureFile("data.yml");
      if (ConfigDefaults.merge(plugin, this.config, "features/kristallshop/config.yml")) {
         this.save();
      }
      this.loadLocalData();
      this.configureDatabase();
      Bukkit.getPluginManager().registerEvents(this, plugin);
      this.startTasks();
   }

   public void reloadFeature() {
      this.reload();
      if (ConfigDefaults.merge(this.plugin, this.config, "features/kristallshop/config.yml")) {
         this.save();
      }
      this.saveAllOpenBackpacks();
      this.loadLocalData();
      this.configureDatabase();
      this.startTasks();
      this.updateBoosterBossBar();
   }

   public void shutdownFeature() {
      this.stopTasks();
      this.closeAndSaveAllBackpacks();
      this.saveLocalData();
      this.clearBossBar();
      this.dbExecutor.shutdown();
      try {
         this.dbExecutor.awaitTermination(3, TimeUnit.SECONDS);
      } catch (InterruptedException ignored) {
         Thread.currentThread().interrupt();
      }
   }

   // ------------------------------------------------------------------ Öffentliche API für andere Features & PAPI

   public int getExtraChunks(UUID playerId) {
      if (!this.isEnabled() || playerId == null || !this.isUpgradeEnabled(UpgradeType.EXTRA_CHUNKS)) {
         return 0;
      }
      return this.getPlayerUpgradeLevel(playerId, UpgradeType.EXTRA_CHUNKS);
   }

   public int getExtraHomes(UUID playerId) {
      if (!this.isEnabled() || playerId == null || !this.isUpgradeEnabled(UpgradeType.EXTRA_HOMES)) {
         return 0;
      }
      return this.getPlayerUpgradeLevel(playerId, UpgradeType.EXTRA_HOMES);
   }

   public int getExtraAhSlots(UUID playerId) {
      if (!this.isEnabled() || playerId == null || !this.isUpgradeEnabled(UpgradeType.EXTRA_AH_SLOTS)) {
         return 0;
      }
      return this.getPlayerUpgradeLevel(playerId, UpgradeType.EXTRA_AH_SLOTS);
   }

   public int getExtraClanTresorPages(String clanKey) {
      if (!this.isEnabled() || clanKey == null || clanKey.isBlank() || !this.isUpgradeEnabled(UpgradeType.EXTRA_CLAN_TRESOR_PAGES)) {
         return 0;
      }
      return Math.max(0, this.upgradeLevels.getOrDefault(clanUpgradeKey(clanKey), 0));
   }

   public int getBackpackRows(UUID playerId) {
      if (!this.isEnabled() || playerId == null || !this.isUpgradeEnabled(UpgradeType.BACKPACK_ROWS)) {
         return 0;
      }
      return Math.max(0, Math.min(6, this.getPlayerUpgradeLevel(playerId, UpgradeType.BACKPACK_ROWS)));
   }

   public ActiveBooster getActiveBooster(BoosterType type) {
      if (!this.isEnabled() || type == null) {
         return null;
      }
      ActiveBooster booster = this.activeBoosters.get(type);
      if (booster != null && booster.isActiveAt(System.currentTimeMillis())) {
         return booster;
      }
      return null;
   }

   public double getActiveXpMultiplier() {
      ActiveBooster b = this.getActiveBooster(BoosterType.GLOBAL_XP);
      return b == null ? 1.0 : b.multiplier();
   }

   public double getActiveSellMultiplier() {
      ActiveBooster b = this.getActiveBooster(BoosterType.GLOBAL_SELL);
      return b == null ? 1.0 : b.multiplier();
   }

   public String formatBoosterPlaceholder(BoosterType type) {
      ActiveBooster b = this.getActiveBooster(type);
      if (b == null) {
         return "Inaktiv";
      }
      return KristallShopEngine.formatMultiplier(b.multiplier()) + " (" + KristallShopEngine.formatDuration(b.remainingSeconds(System.currentTimeMillis())) + ")";
   }

   // ------------------------------------------------------------------ Commands (/kristallshop & /backpack)

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.send(sender, "&cDer Kristall-Shop ist derzeit deaktiviert.");
         return true;
      }
      String cmdName = command.getName().toLowerCase(Locale.ROOT);
      if (cmdName.equals("backpack")) {
         return this.handleBackpackCommand(sender, args);
      }
      return this.handleShopCommand(sender, args);
   }

   private boolean handleBackpackCommand(CommandSender sender, String[] args) {
      if (!(sender instanceof Player player)) {
         this.send(sender, "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }
      if (!this.config.getBoolean("backpack.enabled", true)) {
         this.send(player, "&cDer mobile Rucksack ist derzeit deaktiviert.");
         return true;
      }
      if (args.length >= 1 && this.hasFeaturePermission(player, ADMIN_PERMISSION)) {
         Player target = Bukkit.getPlayerExact(args[0]);
         if (target == null) {
            this.send(player, "&cSpieler &e" + args[0] + " &cist nicht online.");
            return true;
         }
         int rows = this.getBackpackRows(target.getUniqueId());
         if (rows <= 0) {
            this.send(player, "&e" + target.getName() + " &7hat noch keine Rucksack-Reihe freigeschaltet.");
            return true;
         }
         this.openBackpack(player, target.getUniqueId(), target.getName(), rows);
         return true;
      }
      if (!this.hasFeaturePermission(player, BACKPACK_PERMISSION) && !this.hasFeaturePermission(player, USE_PERMISSION)) {
         this.send(player, "&cDazu hast du keine Rechte.");
         return true;
      }
      if (this.isBackpackBlockedHere(player)) {
         this.send(player, "&cDein mobiler Rucksack ist hier derzeit gesperrt!");
         return true;
      }
      int rows = this.getBackpackRows(player.getUniqueId());
      if (rows <= 0) {
         this.send(player, "&eDu hast noch keinen mobilen Rucksack freigeschaltet! Kaufe dir deine erste Reihe im &b/kristallshop&e.");
         return true;
      }
      this.openBackpack(player, player.getUniqueId(), player.getName(), rows);
      return true;
   }

   private boolean handleShopCommand(CommandSender sender, String[] args) {
      if (args.length > 0) {
         String sub = args[0].toLowerCase(Locale.ROOT);
         if (sub.equals("reload")) {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            this.reloadFeature();
            this.send(sender, "&aKristall-Shop wurde neu geladen.");
            return true;
         }
         if (sub.equals("resetrotation") || sub.equals("rotate")) {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            this.rotationSalt++;
            this.saveLocalData();
            this.send(sender, "&aDer rotierende Kristall-Shop wurde sofort neu ausgelost!");
            return true;
         }
         if (sub.equals("setupgrade") || sub.equals("giveupgrade")) {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            if (args.length < 4) {
               this.send(sender, "&7Verwendung: &f/kshop setupgrade <Spieler> <chunks|homes|ah|backpack> <Stufe>");
               return true;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
               this.send(sender, "&cSpieler &e" + args[1] + " &cist nicht online.");
               return true;
            }
            UpgradeType type = UpgradeType.fromKey(args[2]);
            if (type == null || type == UpgradeType.EXTRA_CLAN_TRESOR_PAGES) {
               this.send(sender, "&cUnbekannter Upgrade-Typ. Nutze: &fchunks, homes, ah, backpack");
               return true;
            }
            int level;
            try {
               level = Math.max(0, Integer.parseInt(args[3]));
            } catch (NumberFormatException ex) {
               this.send(sender, "&cBitte gib eine gültige Zahl ein.");
               return true;
            }
            int max = this.getUpgradeMaxLevel(type);
            if (max > 0) {
               level = Math.min(max, level);
            }
            this.setPlayerUpgradeLevel(target.getUniqueId(), type, level);
            this.send(sender, "&aUpgrade &e" + type.displayName() + " &afür &f" + target.getName() + " &aauf Stufe &e" + level + " &agesetzt.");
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
      ShopTab tab = ShopTab.UPGRADES;
      if (args.length > 0) {
         String sub = args[0].toLowerCase(Locale.ROOT);
         if (sub.startsWith("boost") || sub.startsWith("key") || sub.startsWith("crate")) {
            tab = ShopTab.BOOSTERS_KEYS;
         } else if (sub.startsWith("rot") || sub.startsWith("woche") || sub.startsWith("monat")) {
            tab = ShopTab.ROTATION;
         }
      }
      this.openShopGui(player, tab);
      return true;
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      String partial = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
      if (command.getName().equalsIgnoreCase("backpack")) {
         if (args.length == 1 && this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
            return Bukkit.getOnlinePlayers().stream()
               .map(Player::getName)
               .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(partial))
               .sorted(String.CASE_INSENSITIVE_ORDER)
               .toList();
         }
         return List.of();
      }
      if (args.length == 1) {
         List<String> opts = new ArrayList<>(List.of("upgrades", "booster", "keys", "rotation"));
         if (this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
            opts.addAll(List.of("reload", "resetrotation", "setupgrade"));
         }
         return opts.stream().filter(s -> s.startsWith(partial)).toList();
      }
      if (args.length == 2 && (args[0].equalsIgnoreCase("setupgrade") || args[0].equalsIgnoreCase("giveupgrade"))
         && this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         return Bukkit.getOnlinePlayers().stream()
            .map(Player::getName)
            .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(partial))
            .sorted(String.CASE_INSENSITIVE_ORDER)
            .toList();
      }
      if (args.length == 3 && (args[0].equalsIgnoreCase("setupgrade") || args[0].equalsIgnoreCase("giveupgrade"))
         && this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         return List.of("chunks", "homes", "ah", "backpack").stream().filter(s -> s.startsWith(partial)).toList();
      }
      return List.of();
   }

   // ------------------------------------------------------------------ Haupt-GUI (/kristallshop)

   public void openShopGui(Player player, ShopTab tab) {
      ShopHolder holder = new ShopHolder(tab);
      String title = switch (tab) {
         case UPGRADES -> "&b&l✦ Kristall-Shop &8» &aKomfort-Upgrades";
         case BOOSTERS_KEYS -> "&b&l✦ Kristall-Shop &8» &6Booster & Keys";
         case ROTATION -> "&b&l✦ Kristall-Shop &8» &dRotierender Shop";
      };
      Inventory inv = Bukkit.createInventory(holder, 54, LEGACY.deserialize(title));
      holder.inventory = inv;

      this.fillBorder(inv);
      this.populateHeaderTabs(player, holder, inv, tab);

      switch (tab) {
         case UPGRADES -> this.populateUpgradesTab(player, holder, inv);
         case BOOSTERS_KEYS -> this.populateBoostersAndKeysTab(player, holder, inv);
         case ROTATION -> this.populateRotationTab(player, holder, inv);
      }

      inv.setItem(49, this.makeItem(Material.BARRIER, "&cSchließen", List.of("&7Schließt den Kristall-Shop."), false));
      holder.actions.put(49, player::closeInventory);

      player.openInventory(inv);
   }

   private void fillBorder(Inventory inv) {
      ItemStack dark = this.makeItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of(), false);
      ItemStack accent = this.makeItem(Material.CYAN_STAINED_GLASS_PANE, " ", List.of(), false);
      for (int i = 0; i < 54; i++) {
         int row = i / 9;
         int col = i % 9;
         if (row == 0 || row == 5 || col == 0 || col == 8) {
            inv.setItem(i, (i == 0 || i == 8 || i == 45 || i == 53) ? accent : dark);
         }
      }
   }

   private void populateHeaderTabs(Player player, ShopHolder holder, Inventory inv, ShopTab active) {
      inv.setItem(1, this.makeItem(
         Material.ANVIL,
         active == ShopTab.UPGRADES ? "&a&l✦ Komfort-Upgrades &8(Aktiv)" : "&aKomfort-Upgrades",
         List.of("&7+Chunks, +Homes, +AH-Slots,", "&7+Clan-Tresor & Mobiler Rucksack", "", "&eKlicke zum Wechseln"),
         active == ShopTab.UPGRADES
      ));
      holder.actions.put(1, () -> this.openShopGui(player, ShopTab.UPGRADES));

      inv.setItem(3, this.makeItem(
         Material.NETHER_STAR,
         active == ShopTab.BOOSTERS_KEYS ? "&6&l✦ Booster & Crate-Keys &8(Aktiv)" : "&6Booster & Crate-Keys",
         List.of("&7Serverweite XP-/Sell-/Geld-Meta-Booster", "&7& seltene Crate-Keys mit Wochenlimit", "", "&eKlicke zum Wechseln"),
         active == ShopTab.BOOSTERS_KEYS
      ));
      holder.actions.put(3, () -> this.openShopGui(player, ShopTab.BOOSTERS_KEYS));

      inv.setItem(5, this.makeItem(
         Material.CLOCK,
         active == ShopTab.ROTATION ? "&d&l✦ Rotierender Shop &8(Aktiv)" : "&dRotierender Shop",
         List.of("&7Automatisch wechselnde Sonderangebote", "&7(jede Woche / jeden Monat neu!)", "", "&eKlicke zum Wechseln"),
         active == ShopTab.ROTATION
      ));
      holder.actions.put(5, () -> this.openShopGui(player, ShopTab.ROTATION));

      long balance = this.getKristallBalance(player.getUniqueId());
      List<String> infoLore = new ArrayList<>();
      infoLore.add("&7Deine Kristalle: &b&l" + KristallShopEngine.formatKristalle(balance) + " ✦");
      infoLore.add("");
      infoLore.add("&7XP-Booster: &a" + this.formatBoosterPlaceholder(BoosterType.GLOBAL_XP));
      infoLore.add("&7Sell-Booster: &6" + this.formatBoosterPlaceholder(BoosterType.GLOBAL_SELL));
      infoLore.add("&7Rucksack: &e" + this.getBackpackRows(player.getUniqueId()) + "/6 Reihen");
      inv.setItem(7, this.makeItem(Material.DIAMOND, "&b&lDein Kristall-Stand", infoLore, true));
   }

   private void populateUpgradesTab(Player player, ShopHolder holder, Inventory inv) {
      long balance = this.getKristallBalance(player.getUniqueId());
      int[] slots = {20, 21, 22, 23, 24};
      UpgradeType[] types = UpgradeType.values();
      ClanFeature clanFeature = this.plugin.getClanFeature();
      String playerClanKey = clanFeature != null ? clanFeature.getPlayerClanKey(player.getUniqueId()) : null;

      for (int i = 0; i < types.length && i < slots.length; i++) {
         UpgradeType type = types[i];
         int slot = slots[i];
         if (!this.isUpgradeEnabled(type)) {
            inv.setItem(slot, this.makeItem(Material.GRAY_DYE, "&8Deaktiviert", List.of("&7Dieses Upgrade ist ausgeschaltet."), false));
            continue;
         }

         boolean isClanUpgrade = type == UpgradeType.EXTRA_CLAN_TRESOR_PAGES;
         int currentLevel = isClanUpgrade
            ? (playerClanKey == null ? 0 : this.getExtraClanTresorPages(playerClanKey))
            : this.getPlayerUpgradeLevel(player.getUniqueId(), type);
         int maxLevel = this.getUpgradeMaxLevel(type);
         boolean maxed = maxLevel > 0 && currentLevel >= maxLevel;
         long price = this.getUpgradeNextPrice(type, currentLevel);

         String name = this.config.getString("upgrades." + type.configKey() + ".name", "&a" + type.displayName());
         Material icon = this.readMaterial("upgrades." + type.configKey() + ".icon", type.defaultIcon());
         List<String> lore = new ArrayList<>(this.config.getStringList("upgrades." + type.configKey() + ".lore"));
         lore.add("");
         lore.add("&7Aktuelle Stufe: &e" + currentLevel + (maxLevel > 0 ? " &8/ &f" + maxLevel : " &8(∞ möglich)"));
         if (isClanUpgrade) {
            if (playerClanKey == null) {
               lore.add("&cDu bist derzeit in keinem Clan!");
            } else {
               String clanName = clanFeature.getClanDisplayName(playerClanKey);
               lore.add("&7Ziel-Clan: &d" + clanName);
            }
         }
         if (maxed) {
            lore.add("");
            lore.add("&a&l✔ MAXIMALE STUFE ERREICHT!");
         } else {
            lore.add("&7Nächster Preis: &b&l" + KristallShopEngine.formatKristalle(price) + " Kristalle");
            lore.add("");
            if (isClanUpgrade && playerClanKey == null) {
               lore.add("&cTritt zuerst einem Clan bei (/clan).");
            } else if (balance >= price) {
               lore.add("&a▶ Linksklick zum Kaufen!");
            } else {
               lore.add("&c✖ Dir fehlen &e" + KristallShopEngine.formatKristalle(price - balance) + " &cKristalle.");
            }
         }

         inv.setItem(slot, this.makeItem(icon, name, lore, maxed));
         holder.actions.put(slot, () -> this.buyUpgrade(player, type));
      }

      // Schnellzugriff: Mobiler Rucksack (/bp)
      int bpRows = this.getBackpackRows(player.getUniqueId());
      inv.setItem(39, this.makeItem(
         Material.CHEST,
         "&e&lMobiler Rucksack öffnen",
         bpRows > 0
            ? List.of("&7Größe: &e" + bpRows + " Reihen &8(" + (bpRows * 9) + " Slots)", "&7Auch jederzeit via &f/bp &7erreichbar.", "", "&a▶ Klicke zum Öffnen!")
            : List.of("&7Noch nicht freigeschaltet.", "&7Kaufe oben deine erste Rucksack-Reihe!"),
         bpRows > 0
      ));
      holder.actions.put(39, () -> {
         player.closeInventory();
         Bukkit.getScheduler().runTask(this.plugin, () -> this.handleBackpackCommand(player, new String[0]));
      });

      // Schnellzugriff: Extra-Bankkonten (/konto)
      KontoFeature konto = this.plugin.getKontoFeature();
      if (konto != null && konto.isEnabled()) {
         inv.setItem(41, this.makeItem(
            Material.GOLD_BLOCK,
            "&6&lWeitere Bankkonten (/konto)",
            List.of("&7Schalte zusätzliche Bankkonten #2–#4", "&7mit Geld oder Kristallen frei!", "", "&a▶ Klicke zum Öffnen von /konto"),
            false
         ));
         holder.actions.put(41, () -> {
            player.closeInventory();
            player.performCommand("konto");
         });
      }
   }

   private void populateBoostersAndKeysTab(Player player, ShopHolder holder, Inventory inv) {
      long balance = this.getKristallBalance(player.getUniqueId());
      long now = System.currentTimeMillis();

      // 1. Globaler XP-Booster (Slot 19)
      if (this.config.getBoolean("boosters.global-xp.enabled", true)) {
         long price = Math.max(1L, this.config.getLong("boosters.global-xp.price", 500L));
         double mult = this.config.getDouble("boosters.global-xp.multiplier", 1.5);
         int mins = Math.max(1, this.config.getInt("boosters.global-xp.duration-minutes", 30));
         ActiveBooster active = this.getActiveBooster(BoosterType.GLOBAL_XP);
         List<String> lore = new ArrayList<>();
         lore.add("&7Erhöht alle XP-Drops für &aALLE Spieler");
         lore.add("&7auf dem Server auf &a&l" + KristallShopEngine.formatMultiplier(mult) + " &7für &f" + mins + " Min&7!");
         lore.add("");
         if (active != null) {
            lore.add("&aAktiv: &f" + KristallShopEngine.formatMultiplier(active.multiplier()) + " &8(" + KristallShopEngine.formatDuration(active.remainingSeconds(now)) + ")");
            lore.add("&7Gezündet von: &e" + active.triggeredBy());
            lore.add("&7Ein weiterer Kauf verlängert die Zeit!");
         } else {
            lore.add("&7Status: &8Derzeit inaktiv");
         }
         lore.add("");
         lore.add("&7Preis: &b&l" + KristallShopEngine.formatKristalle(price) + " Kristalle");
         lore.add(balance >= price ? "&a▶ Klicke zum Zünden!" : "&c✖ Nicht genug Kristalle");
         inv.setItem(19, this.makeItem(
            this.readMaterial("boosters.global-xp.icon", Material.EXPERIENCE_BOTTLE),
            this.config.getString("boosters.global-xp.name", "&aGlobaler XP-Booster"),
            lore,
            active != null
         ));
         holder.actions.put(19, () -> this.buyGlobalBooster(player, BoosterType.GLOBAL_XP, price, mult, mins));
      }

      // 2. Globaler Sell-Booster (Slot 20)
      if (this.config.getBoolean("boosters.global-sell.enabled", true)) {
         long price = Math.max(1L, this.config.getLong("boosters.global-sell.price", 750L));
         double mult = this.config.getDouble("boosters.global-sell.multiplier", 1.25);
         int mins = Math.max(1, this.config.getInt("boosters.global-sell.duration-minutes", 30));
         ActiveBooster active = this.getActiveBooster(BoosterType.GLOBAL_SELL);
         List<String> lore = new ArrayList<>();
         lore.add("&7Erhöht Verkaufspreise in &f/sell &7& &f/markt");
         lore.add("&7für &6ALLE Spieler &7auf &6&l" + KristallShopEngine.formatMultiplier(mult) + " &7für &f" + mins + " Min&7!");
         lore.add("");
         if (active != null) {
            lore.add("&aAktiv: &f" + KristallShopEngine.formatMultiplier(active.multiplier()) + " &8(" + KristallShopEngine.formatDuration(active.remainingSeconds(now)) + ")");
            lore.add("&7Gezündet von: &e" + active.triggeredBy());
            lore.add("&7Ein weiterer Kauf verlängert die Zeit!");
         } else {
            lore.add("&7Status: &8Derzeit inaktiv");
         }
         lore.add("");
         lore.add("&7Preis: &b&l" + KristallShopEngine.formatKristalle(price) + " Kristalle");
         lore.add(balance >= price ? "&a▶ Klicke zum Zünden!" : "&c✖ Nicht genug Kristalle");
         inv.setItem(20, this.makeItem(
            this.readMaterial("boosters.global-sell.icon", Material.EMERALD),
            this.config.getString("boosters.global-sell.name", "&6Globaler Sell-Booster"),
            lore,
            active != null
         ));
         holder.actions.put(20, () -> this.buyGlobalBooster(player, BoosterType.GLOBAL_SELL, price, mult, mins));
      }

      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      GeldMetaFeature.ActiveMeta activeMeta = (geldMeta != null && geldMeta.isEnabled()) ? geldMeta.getActiveMeta() : null;

      // 3. Geld-Meta verlängern (Slot 21)
      if (this.config.getBoolean("boosters.geldmeta-extend.enabled", true)) {
         long price = Math.max(1L, this.config.getLong("boosters.geldmeta-extend.price", 400L));
         int extraMins = Math.max(1, this.config.getInt("boosters.geldmeta-extend.extra-minutes", 30));
         List<String> lore = new ArrayList<>();
         lore.add("&7Verlängert die aktuell laufende Geld-Meta");
         lore.add("&7für alle Spieler um &e+" + extraMins + " Minuten&7!");
         lore.add("");
         if (activeMeta != null) {
            lore.add("&7Aktiv: &6" + activeMeta.displayName() + " &8(" + activeMeta.formattedMultiplier() + "x)");
            lore.add("&7Restzeit: &f" + KristallShopEngine.formatDuration(activeMeta.remainingSeconds(now)));
         } else {
            lore.add("&cDerzeit läuft keine aktive Geld-Meta.");
         }
         lore.add("");
         lore.add("&7Preis: &b&l" + KristallShopEngine.formatKristalle(price) + " Kristalle");
         lore.add(activeMeta == null ? "&c✖ Erst verfügbar wenn Geld-Meta läuft" : (balance >= price ? "&a▶ Klicke zum Verlängern!" : "&c✖ Nicht genug Kristalle"));
         inv.setItem(21, this.makeItem(
            this.readMaterial("boosters.geldmeta-extend.icon", Material.CLOCK),
            this.config.getString("boosters.geldmeta-extend.name", "&eGeld-Meta +" + extraMins + " Min verlängern"),
            lore,
            activeMeta != null
         ));
         holder.actions.put(21, () -> this.buyGeldMetaExtend(player, price, extraMins));
      }

      // 4. Geld-Meta Multiplikator boosten (Slot 22)
      if (this.config.getBoolean("boosters.geldmeta-boost.enabled", true)) {
         long price = Math.max(1L, this.config.getLong("boosters.geldmeta-boost.price", 600L));
         double delta = Math.max(0.05, this.config.getDouble("boosters.geldmeta-boost.delta-multiplier", 0.25));
         double maxCap = Math.max(1.5, this.config.getDouble("boosters.geldmeta-boost.max-multiplier", 3.5));
         List<String> lore = new ArrayList<>();
         lore.add("&7Erhöht den Bonus der laufenden Geld-Meta");
         lore.add("&7sofort um &6+" + KristallShopEngine.formatMultiplier(delta) + " &8(max. " + KristallShopEngine.formatMultiplier(maxCap) + ")&7!");
         lore.add("");
         if (activeMeta != null) {
            lore.add("&7Aktiv: &6" + activeMeta.displayName() + " &8(" + activeMeta.formattedMultiplier() + "x)");
         } else {
            lore.add("&cDerzeit läuft keine aktive Geld-Meta.");
         }
         lore.add("");
         lore.add("&7Preis: &b&l" + KristallShopEngine.formatKristalle(price) + " Kristalle");
         lore.add(activeMeta == null ? "&c✖ Erst verfügbar wenn Geld-Meta läuft" : (balance >= price ? "&a▶ Klicke zum Boosten!" : "&c✖ Nicht genug Kristalle"));
         inv.setItem(22, this.makeItem(
            this.readMaterial("boosters.geldmeta-boost.icon", Material.BLAZE_POWDER),
            this.config.getString("boosters.geldmeta-boost.name", "&6Geld-Meta Multiplikator boosten"),
            lore,
            activeMeta != null
         ));
         holder.actions.put(22, () -> this.buyGeldMetaBoost(player, price, delta, maxCap));
      }

      // 5. Wunsch-Geld-Meta starten (Slot 23)
      if (this.config.getBoolean("boosters.geldmeta-wish.enabled", true)) {
         long price = Math.max(1L, this.config.getLong("boosters.geldmeta-wish.price", 1200L));
         int mins = Math.max(5, this.config.getInt("boosters.geldmeta-wish.duration-minutes", 45));
         double mult = Math.max(1.1, this.config.getDouble("boosters.geldmeta-wish.multiplier", 2.0));
         List<String> lore = new ArrayList<>();
         lore.add("&7Wähle selbst ein beliebiges Geld-Meta-Item");
         lore.add("&7und starte es sofort für &dALLE Spieler&7!");
         lore.add("&7Bonus: &6" + KristallShopEngine.formatMultiplier(mult) + " &8| &7Dauer: &f" + mins + " Min");
         lore.add("");
         lore.add("&7Preis: &b&l" + KristallShopEngine.formatKristalle(price) + " Kristalle");
         lore.add(balance >= price ? "&a▶ Klicke zur Item-Auswahl!" : "&c✖ Nicht genug Kristalle");
         inv.setItem(23, this.makeItem(
            this.readMaterial("boosters.geldmeta-wish.icon", Material.NETHER_STAR),
            this.config.getString("boosters.geldmeta-wish.name", "&dWunsch-Geld-Meta starten"),
            lore,
            true
         ));
         holder.actions.put(23, () -> this.openWishMetaGui(player, 0));
      }

      // Untere Reihe: Seltene Crate-Keys mit Wochenlimit
      if (this.config.getBoolean("crate-keys.enabled", true)) {
         List<CrateOffer> keys = this.loadCrateOffers();
         String weekId = KristallShopEngine.currentWeekId(this.currentZonedNow());
         for (int i = 0; i < keys.size() && i < CRATE_SLOTS.length; i++) {
            CrateOffer offer = keys.get(i);
            int slot = CRATE_SLOTS[i];
            int bought = this.getPurchaseCount(player.getUniqueId(), "crate:" + offer.id(), weekId);
            boolean reachedLimit = offer.weeklyLimit() > 0 && bought >= offer.weeklyLimit();

            List<String> lore = new ArrayList<>(offer.lore());
            lore.add("");
            if (offer.weeklyLimit() > 0) {
               lore.add("&7Wochenlimit: &e" + bought + " &8/ &f" + offer.weeklyLimit());
            } else {
               lore.add("&7Wochenlimit: &aUnbegrenzt");
            }
            lore.add("&7Preis: &b&l" + KristallShopEngine.formatKristalle(offer.price()) + " Kristalle");
            lore.add("");
            if (reachedLimit) {
               lore.add("&c✖ Wochenlimit erreicht (Montag Reset).");
            } else if (balance >= offer.price()) {
               lore.add("&a▶ Klicke zum Kaufen!");
            } else {
               lore.add("&c✖ Dir fehlen &e" + KristallShopEngine.formatKristalle(offer.price() - balance) + " &cKristalle.");
            }
            inv.setItem(slot, this.makeItem(offer.icon(), offer.displayName(), lore, !reachedLimit && offer.price() >= 1000L));
            holder.actions.put(slot, () -> this.buyCrateKey(player, offer));
         }
      }
   }

   private void populateRotationTab(Player player, ShopHolder holder, Inventory inv) {
      if (!this.config.getBoolean("rotating-shop.enabled", true)) {
         inv.setItem(22, this.makeItem(Material.BARRIER, "&cRotierender Shop deaktiviert", List.of(), false));
         return;
      }
      RotationMode mode = RotationMode.parse(this.config.getString("rotating-shop.mode", "WEEKLY"));
      ZonedDateTime nowZdt = this.currentZonedNow();
      String periodId = KristallShopEngine.currentPeriodId(nowZdt, mode);
      long secondsLeft = KristallShopEngine.secondsUntilNextPeriod(nowZdt, mode);
      int slotCount = Math.max(1, Math.min(5, this.config.getInt("rotating-shop.active-slots", 4)));

      List<RotatingOffer> pool = this.loadRotatingOffers();
      List<RotatingOffer> active = KristallShopEngine.pickRotationOffers(pool, periodId, this.rotationSalt, slotCount);

      inv.setItem(13, this.makeItem(
         Material.COMPASS,
         "&d&l✦ Rotierendes Angebot &8(" + (mode == RotationMode.MONTHLY ? "Monatlich" : "Wöchentlich") + ")",
         List.of(
            "&7Aktuelle Periode: &f" + periodId,
            "&7Nächster Wechsel in: &e" + KristallShopEngine.formatDuration(secondsLeft),
            "",
            "&7Alle Angebote wechseln automatisch!"
         ),
         true
      ));

      int[] displaySlots = switch (active.size()) {
         case 1 -> new int[] {31};
         case 2 -> new int[] {30, 32};
         case 3 -> new int[] {29, 31, 33};
         case 4 -> new int[] {29, 30, 32, 33};
         default -> new int[] {29, 30, 31, 32, 33};
      };

      long balance = this.getKristallBalance(player.getUniqueId());
      String limitPeriod = periodId + "#" + this.rotationSalt;
      for (int i = 0; i < active.size() && i < displaySlots.length; i++) {
         RotatingOffer offer = active.get(i);
         int slot = displaySlots[i];
         int bought = this.getPurchaseCount(player.getUniqueId(), "rot:" + offer.id(), limitPeriod);
         boolean maxed = offer.maxPurchases() > 0 && bought >= offer.maxPurchases();

         List<String> lore = new ArrayList<>(offer.lore());
         lore.add("");
         if (offer.maxPurchases() > 0) {
            lore.add("&7Limit (diese Rotation): &e" + bought + " &8/ &f" + offer.maxPurchases());
         }
         lore.add("&7Preis: &b&l" + KristallShopEngine.formatKristalle(offer.price()) + " Kristalle");
         lore.add("");
         if (maxed) {
            lore.add("&c✖ Bereits maximal gekauft in dieser Rotation.");
         } else if (balance >= offer.price()) {
            lore.add("&a▶ Klicke zum Kaufen!");
         } else {
            lore.add("&c✖ Dir fehlen &e" + KristallShopEngine.formatKristalle(offer.price() - balance) + " &cKristalle.");
         }
         inv.setItem(slot, this.makeItem(offer.icon(), offer.displayName(), lore, !maxed));
         holder.actions.put(slot, () -> this.buyRotatingOffer(player, offer, limitPeriod));
      }
   }

   // ------------------------------------------------------------------ Wunsch-Geld-Meta-GUI

   private void openWishMetaGui(Player player, int page) {
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta == null || !geldMeta.isEnabled()) {
         this.send(player, "&cDas Geld-Meta-Feature ist auf diesem Server derzeit deaktiviert.");
         return;
      }
      List<GeldMetaFeature.PoolEntry> pool = geldMeta.getAvailablePoolEntries();
      if (pool.isEmpty()) {
         this.send(player, "&cEs sind aktuell keine gültigen Geld-Meta-Items verfügbar.");
         return;
      }
      int perPage = WISH_ITEM_SLOTS.length;
      int totalPages = Math.max(1, (pool.size() + perPage - 1) / perPage);
      int safePage = Math.max(0, Math.min(totalPages - 1, page));
      long price = Math.max(1L, this.config.getLong("boosters.geldmeta-wish.price", 1200L));
      int mins = Math.max(5, this.config.getInt("boosters.geldmeta-wish.duration-minutes", 45));
      double mult = Math.max(1.1, this.config.getDouble("boosters.geldmeta-wish.multiplier", 2.0));

      WishMetaHolder holder = new WishMetaHolder(safePage);
      Inventory inv = Bukkit.createInventory(holder, 54, LEGACY.deserialize("&d&l✦ Wunsch-Geld-Meta &8(" + (safePage + 1) + "/" + totalPages + ")"));
      holder.inventory = inv;
      this.fillBorder(inv);

      int start = safePage * perPage;
      for (int i = 0; i < perPage && (start + i) < pool.size(); i++) {
         GeldMetaFeature.PoolEntry entry = pool.get(start + i);
         int slot = WISH_ITEM_SLOTS[i];
         String label = (entry.displayName() != null && !entry.displayName().isBlank())
            ? entry.displayName()
            : GermanMaterialNames.translate(entry.material(), "de");
         inv.setItem(slot, this.makeItem(
            entry.material(),
            "&6&l" + label,
            List.of(
               "&7Startet sofort diese Geld-Meta für &dALLE&7!",
               "&7Bonus: &6" + KristallShopEngine.formatMultiplier(mult) + " &8| &7Dauer: &f" + mins + " Min",
               "",
               "&7Preis: &b&l" + KristallShopEngine.formatKristalle(price) + " Kristalle",
               "&a▶ Klicke zum Starten!"
            ),
            false
         ));
         holder.slotMaterials.put(slot, entry.material());
      }

      if (safePage > 0) {
         inv.setItem(45, this.makeItem(Material.ARROW, "&e◀ Vorherige Seite", List.of(), false));
      }
      inv.setItem(49, this.makeItem(Material.BARRIER, "&cZurück zum Kristall-Shop", List.of(), false));
      if (safePage + 1 < totalPages) {
         inv.setItem(53, this.makeItem(Material.ARROW, "&eNächste Seite ▶", List.of(), false));
      }
      player.openInventory(inv);
   }

   // ------------------------------------------------------------------ Kauf-Logik

   private void buyUpgrade(Player player, UpgradeType type) {
      if (!this.isUpgradeEnabled(type)) {
         return;
      }
      boolean isClan = type == UpgradeType.EXTRA_CLAN_TRESOR_PAGES;
      String clanKey = null;
      if (isClan) {
         ClanFeature clanFeature = this.plugin.getClanFeature();
         clanKey = clanFeature != null ? clanFeature.getPlayerClanKey(player.getUniqueId()) : null;
         if (clanKey == null) {
            this.playError(player);
            this.send(player, "&cDu musst Mitglied eines Clans sein, um eine Extra-Clan-Tresor-Seite zu kaufen!");
            return;
         }
      }

      int current = isClan ? this.getExtraClanTresorPages(clanKey) : this.getPlayerUpgradeLevel(player.getUniqueId(), type);
      int max = this.getUpgradeMaxLevel(type);
      if (max > 0 && current >= max) {
         this.playError(player);
         this.send(player, "&eDieses Upgrade hat bereits die maximale Stufe erreicht!");
         return;
      }
      long price = this.getUpgradeNextPrice(type, current);
      if (!this.chargeKristalle(player, price)) {
         return;
      }

      int nextLevel = current + 1;
      if (isClan) {
         this.setClanTresorExtraPages(clanKey, nextLevel);
         this.send(player, "&a&l✦ UPGRADE GEKAUFT! &7Dein Clan besitzt jetzt &d+" + nextLevel + " Extra-Tresor-Seite(n) &8(-" + KristallShopEngine.formatKristalle(price) + " Kristalle)&7!");
      } else {
         this.setPlayerUpgradeLevel(player.getUniqueId(), type, nextLevel);
         this.send(player, "&a&l✦ UPGRADE GEKAUFT! &e" + type.displayName() + " &7ist jetzt auf Stufe &a" + nextLevel
            + " &8(-" + KristallShopEngine.formatKristalle(price) + " Kristalle)&7!");
         if (type == UpgradeType.BACKPACK_ROWS) {
            this.send(player, "&7Öffne deinen mobilen Rucksack jederzeit mit &f/backpack &7oder &f/bp&7!");
         }
      }
      this.playSuccess(player);
      this.openShopGui(player, ShopTab.UPGRADES);
   }

   private void buyGlobalBooster(Player player, BoosterType type, long price, double mult, int mins) {
      if (!this.chargeKristalle(player, price)) {
         return;
      }
      long now = System.currentTimeMillis();
      ActiveBooster merged = KristallShopEngine.stackBooster(this.activeBoosters.get(type), type, mult, mins, player.getName(), now);
      this.activeBoosters.put(type, merged);
      this.saveLocalData();
      this.pushBoosterToDb(merged);
      this.updateBoosterBossBar();

      String multStr = KristallShopEngine.formatMultiplier(merged.multiplier());
      String remStr = KristallShopEngine.formatDuration(merged.remainingSeconds(now));
      String broadcast = "&b&l✦ KRISTALL-BOOSTER! &e" + player.getName() + " &7hat einen &a&l" + type.displayName()
         + " &8(&e" + multStr + " &8| &f" + remStr + "&8) &7für &aALLE Spieler &7gezündet!";
      for (Player online : Bukkit.getOnlinePlayers()) {
         this.send(online, broadcast);
         online.playSound(online.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.75f, 1.2f);
      }
      this.openShopGui(player, ShopTab.BOOSTERS_KEYS);
   }

   private void buyGeldMetaExtend(Player player, long price, int extraMins) {
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta == null || !geldMeta.isEnabled() || geldMeta.getActiveMeta() == null) {
         this.playError(player);
         this.send(player, "&cDerzeit läuft keine aktive Geld-Meta zum Verlängern!");
         return;
      }
      if (!this.chargeKristalle(player, price)) {
         return;
      }
      if (!geldMeta.extendActiveMeta(extraMins, player.getName())) {
         this.refundKristalle(player, price);
         this.playError(player);
         this.send(player, "&cDie Geld-Meta konnte gerade nicht verlängert werden – deine Kristalle wurden erstattet.");
         return;
      }
      this.playSuccess(player);
      this.openShopGui(player, ShopTab.BOOSTERS_KEYS);
   }

   private void buyGeldMetaBoost(Player player, long price, double delta, double maxCap) {
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta == null || !geldMeta.isEnabled() || geldMeta.getActiveMeta() == null) {
         this.playError(player);
         this.send(player, "&cDerzeit läuft keine aktive Geld-Meta zum Boosten!");
         return;
      }
      if (geldMeta.getActiveMeta().multiplier() >= maxCap - 0.001) {
         this.playError(player);
         this.send(player, "&eDie aktuelle Geld-Meta hat bereits das Maximum von &6" + KristallShopEngine.formatMultiplier(maxCap) + " &eerreicht!");
         return;
      }
      if (!this.chargeKristalle(player, price)) {
         return;
      }
      if (!geldMeta.boostActiveMetaMultiplier(delta, maxCap, player.getName())) {
         this.refundKristalle(player, price);
         this.playError(player);
         this.send(player, "&cDer Multiplikator konnte nicht erhöht werden – deine Kristalle wurden erstattet.");
         return;
      }
      this.playSuccess(player);
      this.openShopGui(player, ShopTab.BOOSTERS_KEYS);
   }

   private void buyGeldMetaWish(Player player, Material material) {
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta == null || !geldMeta.isEnabled()) {
         this.playError(player);
         this.send(player, "&cDas Geld-Meta-Feature ist derzeit deaktiviert.");
         return;
      }
      long price = Math.max(1L, this.config.getLong("boosters.geldmeta-wish.price", 1200L));
      int mins = Math.max(5, this.config.getInt("boosters.geldmeta-wish.duration-minutes", 45));
      double mult = Math.max(1.1, this.config.getDouble("boosters.geldmeta-wish.multiplier", 2.0));
      if (!this.chargeKristalle(player, price)) {
         return;
      }
      if (!geldMeta.startWishMeta(material, mins, mult, player.getName())) {
         this.refundKristalle(player, price);
         this.playError(player);
         this.send(player, "&cDie Wunsch-Geld-Meta konnte nicht gestartet werden – deine Kristalle wurden erstattet.");
         return;
      }
      this.playSuccess(player);
      player.closeInventory();
   }

   private void buyCrateKey(Player player, CrateOffer offer) {
      String weekId = KristallShopEngine.currentWeekId(this.currentZonedNow());
      String limitKey = "crate:" + offer.id();
      int bought = this.getPurchaseCount(player.getUniqueId(), limitKey, weekId);
      if (offer.weeklyLimit() > 0 && bought >= offer.weeklyLimit()) {
         this.playError(player);
         this.send(player, "&cDu hast das Wochenlimit für &f" + offer.displayName() + " &cbereits erreicht!");
         return;
      }
      if (!this.chargeKristalle(player, offer.price())) {
         return;
      }
      this.incrementPurchaseCount(player.getUniqueId(), limitKey, weekId);
      if (offer.command() != null && !offer.command().isBlank()) {
         String cmd = offer.command().replace("%player%", player.getName());
         Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
      }
      this.playSuccess(player);
      this.send(player, "&a&l✦ KEY GEKAUFT! &7Du hast " + offer.displayName() + " &7für &b"
         + KristallShopEngine.formatKristalle(offer.price()) + " Kristalle &7erhalten!");
      this.openShopGui(player, ShopTab.BOOSTERS_KEYS);
   }

   private void buyRotatingOffer(Player player, RotatingOffer offer, String limitPeriod) {
      String limitKey = "rot:" + offer.id();
      int bought = this.getPurchaseCount(player.getUniqueId(), limitKey, limitPeriod);
      if (offer.maxPurchases() > 0 && bought >= offer.maxPurchases()) {
         this.playError(player);
         this.send(player, "&cDu hast dieses Angebot in dieser Rotation bereits maximal oft gekauft!");
         return;
      }
      if (!this.chargeKristalle(player, offer.price())) {
         return;
      }
      this.incrementPurchaseCount(player.getUniqueId(), limitKey, limitPeriod);

      if (offer.rewardMaterial() != null && !offer.rewardMaterial().isAir() && offer.rewardAmount() > 0) {
         ItemStack reward = new ItemStack(offer.rewardMaterial(), Math.min(64, offer.rewardAmount()));
         Map<Integer, ItemStack> overflow = player.getInventory().addItem(reward);
         for (ItemStack extra : overflow.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), extra);
         }
      }
      for (String rawCmd : offer.commands()) {
         if (rawCmd != null && !rawCmd.isBlank()) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), rawCmd.replace("%player%", player.getName()));
         }
      }
      this.playSuccess(player);
      this.send(player, "&a&l✦ GEKAUFT! &7Du hast " + offer.displayName() + " &7für &b"
         + KristallShopEngine.formatKristalle(offer.price()) + " Kristalle &7erhalten!");
      this.openShopGui(player, ShopTab.ROTATION);
   }

   // ------------------------------------------------------------------ Mobiler Rucksack (/backpack)

   private boolean isBackpackBlockedHere(Player player) {
      if (player == null) {
         return true;
      }
      String worldName = player.getWorld().getName();
      for (String blocked : this.config.getStringList("backpack.blocked-worlds")) {
         if (blocked != null && worldName.equalsIgnoreCase(blocked.trim())) {
            return true;
         }
      }
      if (this.config.getBoolean("backpack.block-in-duel", true)) {
         DuelFeature duel = this.plugin.getDuelFeature();
         if (duel != null && duel.isInDuel(player.getUniqueId())) {
            return true;
         }
      }
      return false;
   }

   private void openBackpack(Player viewer, UUID ownerId, String ownerName, int rows) {
      int safeRows = Math.max(1, Math.min(6, rows));
      BackpackHolder existing = this.openBackpacks.get(ownerId);
      if (existing != null && existing.inventory != null) {
         viewer.openInventory(existing.inventory);
         return;
      }
      BackpackHolder holder = new BackpackHolder(ownerId, safeRows);
      Inventory inv = Bukkit.createInventory(holder, safeRows * 9, LEGACY.deserialize("&e&l✦ Rucksack &8» &f" + ownerName + " &8(" + safeRows + "R)"));
      holder.inventory = inv;

      String encoded = this.backpackData.get(ownerId);
      if (encoded != null && !encoded.isBlank()) {
         this.deserializeIntoInventory(encoded, inv);
      }

      this.openBackpacks.put(ownerId, holder);
      viewer.openInventory(inv);
      viewer.playSound(viewer.getLocation(), Sound.BLOCK_CHEST_OPEN, 0.7f, 1.05f);
   }

   private void saveBackpackFromHolder(BackpackHolder holder) {
      if (holder == null || holder.inventory == null) {
         return;
      }
      String encoded = this.serializeInventory(holder.inventory);
      this.backpackData.put(holder.ownerId, encoded);
      this.saveLocalData();
      this.pushBackpackToDb(holder.ownerId, encoded);
   }

   private void saveAllOpenBackpacks() {
      for (BackpackHolder holder : new ArrayList<>(this.openBackpacks.values())) {
         this.saveBackpackFromHolder(holder);
      }
   }

   private void closeAndSaveAllBackpacks() {
      for (BackpackHolder holder : new ArrayList<>(this.openBackpacks.values())) {
         this.saveBackpackFromHolder(holder);
         if (holder.inventory != null) {
            for (org.bukkit.entity.HumanEntity viewer : new ArrayList<>(holder.inventory.getViewers())) {
               viewer.closeInventory();
            }
         }
         this.openBackpacks.remove(holder.ownerId);
      }
   }

   private String serializeInventory(Inventory inv) {
      StringBuilder sb = new StringBuilder();
      for (int slot = 0; slot < inv.getSize(); slot++) {
         ItemStack item = inv.getItem(slot);
         if (item == null || item.getType().isAir()) {
            continue;
         }
         try {
            byte[] bytes = item.serializeAsBytes();
            if (!sb.isEmpty()) {
               sb.append(';');
            }
            sb.append(slot).append(':').append(Base64.getEncoder().encodeToString(bytes));
         } catch (Throwable ex) {
            this.plugin.getLogger().warning("[KristallShop] Rucksack-Slot " + slot + " konnte nicht serialisiert werden: " + ex.getMessage());
         }
      }
      return sb.toString();
   }

   private void deserializeIntoInventory(String encoded, Inventory inv) {
      if (encoded == null || encoded.isBlank()) {
         return;
      }
      for (String entry : encoded.split(";")) {
         int colon = entry.indexOf(':');
         if (colon <= 0) {
            continue;
         }
         try {
            int slot = Integer.parseInt(entry.substring(0, colon));
            if (slot < 0 || slot >= inv.getSize()) {
               continue;
            }
            byte[] bytes = Base64.getDecoder().decode(entry.substring(colon + 1));
            ItemStack item = ItemStack.deserializeBytes(bytes);
            if (item != null && !item.getType().isAir()) {
               inv.setItem(slot, item);
            }
         } catch (Throwable ignored) {
         }
      }
   }

   // ------------------------------------------------------------------ Events (GUI, Backpack, XP-Booster, BossBar)

   @EventHandler
   public void onInventoryClick(InventoryClickEvent event) {
      if (!(event.getWhoClicked() instanceof Player player)) {
         return;
      }
      InventoryHolder top = event.getView().getTopInventory().getHolder();
      if (top instanceof ShopHolder holder) {
         event.setCancelled(true);
         if (event.getClickedInventory() == event.getView().getTopInventory()) {
            Runnable action = holder.actions.get(event.getSlot());
            if (action != null) {
               action.run();
            }
         }
         return;
      }
      if (top instanceof WishMetaHolder holder) {
         event.setCancelled(true);
         if (event.getClickedInventory() == event.getView().getTopInventory()) {
            int slot = event.getSlot();
            if (slot == 49) {
               this.openShopGui(player, ShopTab.BOOSTERS_KEYS);
            } else if (slot == 45 && holder.page > 0) {
               this.openWishMetaGui(player, holder.page - 1);
            } else if (slot == 53) {
               this.openWishMetaGui(player, holder.page + 1);
            } else {
               Material chosen = holder.slotMaterials.get(slot);
               if (chosen != null) {
                  this.buyGeldMetaWish(player, chosen);
               }
            }
         }
      }
   }

   @EventHandler
   public void onInventoryDrag(InventoryDragEvent event) {
      InventoryHolder top = event.getView().getTopInventory().getHolder();
      if (top instanceof ShopHolder || top instanceof WishMetaHolder) {
         event.setCancelled(true);
      }
   }

   @EventHandler
   public void onInventoryClose(InventoryCloseEvent event) {
      if (event.getInventory().getHolder() instanceof BackpackHolder holder) {
         this.saveBackpackFromHolder(holder);
         if (event.getInventory().getViewers().size() <= 1) {
            this.openBackpacks.remove(holder.ownerId);
         }
      }
   }

   @EventHandler
   public void onPlayerQuit(PlayerQuitEvent event) {
      Player player = event.getPlayer();
      if (this.boosterBossBar != null) {
         this.boosterBossBar.removePlayer(player);
      }
      BackpackHolder holder = this.openBackpacks.remove(player.getUniqueId());
      if (holder != null) {
         this.saveBackpackFromHolder(holder);
      }
   }

   @EventHandler
   public void onPlayerJoin(PlayerJoinEvent event) {
      if (this.isEnabled() && this.boosterBossBar != null && this.hasAnyActiveBooster()) {
         this.boosterBossBar.addPlayer(event.getPlayer());
      }
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onPlayerExpChange(PlayerExpChangeEvent event) {
      if (!this.isEnabled() || event.getAmount() <= 0) {
         return;
      }
      double mult = this.getActiveXpMultiplier();
      if (mult > 1.0) {
         int boosted = Math.max(event.getAmount(), (int) Math.round(event.getAmount() * mult));
         event.setAmount(boosted);
      }
   }

   // ------------------------------------------------------------------ Scheduler & BossBar

   private void startTasks() {
      this.stopTasks();
      if (!this.isEnabled() || !this.plugin.isEnabled()) {
         return;
      }
      this.boosterTickTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this::tickBoosters, 20L, 20L);
      if (this.dbActive && this.dbCfg != null) {
         long intervalSec = Math.max(5L, this.config.getLong("database.sync-interval-seconds", 15L));
         this.dbSyncTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this.plugin, this::syncFromDatabase, 40L, intervalSec * 20L);
      }
   }

   private void stopTasks() {
      if (this.boosterTickTask != null) {
         this.boosterTickTask.cancel();
         this.boosterTickTask = null;
      }
      if (this.dbSyncTask != null) {
         this.dbSyncTask.cancel();
         this.dbSyncTask = null;
      }
   }

   private void tickBoosters() {
      long now = System.currentTimeMillis();
      boolean changed = false;
      for (BoosterType type : BoosterType.values()) {
         ActiveBooster active = this.activeBoosters.get(type);
         if (active != null && !active.isActiveAt(now)) {
            this.activeBoosters.remove(type);
            changed = true;
            for (Player online : Bukkit.getOnlinePlayers()) {
               this.send(online, "&7Der &e" + type.displayName() + " &7ist abgelaufen.");
            }
         }
      }
      if (changed) {
         this.saveLocalData();
      }
      this.updateBoosterBossBar();
   }

   private boolean hasAnyActiveBooster() {
      return this.getActiveBooster(BoosterType.GLOBAL_XP) != null || this.getActiveBooster(BoosterType.GLOBAL_SELL) != null;
   }

   private void updateBoosterBossBar() {
      if (!this.isEnabled() || !this.config.getBoolean("boosters.show-bossbar", true)) {
         this.clearBossBar();
         return;
      }
      ActiveBooster xp = this.getActiveBooster(BoosterType.GLOBAL_XP);
      ActiveBooster sell = this.getActiveBooster(BoosterType.GLOBAL_SELL);
      if (xp == null && sell == null) {
         this.clearBossBar();
         return;
      }
      long now = System.currentTimeMillis();
      List<String> parts = new ArrayList<>();
      if (xp != null) {
         parts.add("§a§lXP " + KristallShopEngine.formatMultiplier(xp.multiplier()) + " §7(" + KristallShopEngine.formatDuration(xp.remainingSeconds(now)) + ")");
      }
      if (sell != null) {
         parts.add("§6§lSELL " + KristallShopEngine.formatMultiplier(sell.multiplier()) + " §7(" + KristallShopEngine.formatDuration(sell.remainingSeconds(now)) + ")");
      }
      String title = "§b§l✦ BOOSTER AKTIV §8| " + String.join(" §8• ", parts);

      if (this.boosterBossBar == null) {
         this.boosterBossBar = Bukkit.createBossBar(title, BarColor.BLUE, BarStyle.SOLID);
      } else {
         this.boosterBossBar.setTitle(title);
      }
      this.boosterBossBar.setProgress(1.0);
      for (Player online : Bukkit.getOnlinePlayers()) {
         if (!this.boosterBossBar.getPlayers().contains(online)) {
            this.boosterBossBar.addPlayer(online);
         }
      }
   }

   private void clearBossBar() {
      if (this.boosterBossBar != null) {
         this.boosterBossBar.removeAll();
         this.boosterBossBar = null;
      }
   }

   // ------------------------------------------------------------------ Kristall-Abbuchung & Config-Helfer

   private long getKristallBalance(UUID playerId) {
      KristallFeature kf = this.plugin.getKristallFeature();
      return (kf != null && kf.isEnabled()) ? kf.getBalance(playerId) : 0L;
   }

   private boolean chargeKristalle(Player player, long price) {
      KristallFeature kf = this.plugin.getKristallFeature();
      if (kf == null || !kf.isEnabled()) {
         this.playError(player);
         this.send(player, "&cDas Kristall-System ist derzeit deaktiviert.");
         return false;
      }
      long balance = kf.getBalance(player.getUniqueId());
      if (balance < price) {
         this.playError(player);
         this.send(player, "&cDu hast nicht genug Kristalle! Benötigt: &b" + KristallShopEngine.formatKristalle(price)
            + " &8(Dein Stand: &f" + KristallShopEngine.formatKristalle(balance) + "&8)");
         return false;
      }
      try {
         if (!kf.withdrawBalance(player.getUniqueId(), price)) {
            this.playError(player);
            this.send(player, "&cNicht genug Kristalle!");
            return false;
         }
         return true;
      } catch (IOException ex) {
         this.playError(player);
         this.send(player, "&cFehler beim Abbuchen der Kristalle: " + ex.getMessage());
         return false;
      }
   }

   private void refundKristalle(Player player, long amount) {
      KristallFeature kf = this.plugin.getKristallFeature();
      if (kf != null && kf.isEnabled() && amount > 0L) {
         try {
            kf.depositBalance(player.getUniqueId(), amount);
         } catch (IOException ignored) {
         }
      }
   }

   private boolean isUpgradeEnabled(UpgradeType type) {
      return this.config.getBoolean("upgrades." + type.configKey() + ".enabled", true);
   }

   private int getUpgradeMaxLevel(UpgradeType type) {
      return Math.max(0, this.config.getInt("upgrades." + type.configKey() + ".max-level", type.defaultMaxLevel()));
   }

   private long getUpgradeNextPrice(UpgradeType type, int currentLevel) {
      long base = Math.max(1L, this.config.getLong("upgrades." + type.configKey() + ".base-price", type.defaultBasePrice()));
      double mult = this.config.getDouble("upgrades." + type.configKey() + ".price-multiplier", type.defaultMultiplier());
      return KristallShopEngine.calculateUpgradePrice(base, mult, currentLevel);
   }

   private int getPlayerUpgradeLevel(UUID playerId, UpgradeType type) {
      return Math.max(0, this.upgradeLevels.getOrDefault(playerUpgradeKey(playerId, type), 0));
   }

   private void setPlayerUpgradeLevel(UUID playerId, UpgradeType type, int level) {
      String key = playerUpgradeKey(playerId, type);
      this.upgradeLevels.put(key, Math.max(0, level));
      this.saveLocalData();
      this.pushUpgradeToDb(key, Math.max(0, level));
   }

   private void setClanTresorExtraPages(String clanKey, int pages) {
      String key = clanUpgradeKey(clanKey);
      this.upgradeLevels.put(key, Math.max(0, pages));
      this.saveLocalData();
      this.pushUpgradeToDb(key, Math.max(0, pages));
   }

   private int getPurchaseCount(UUID playerId, String offerKey, String periodId) {
      return Math.max(0, this.purchaseCounts.getOrDefault(limitCompositeKey(playerId, offerKey, periodId), 0));
   }

   private void incrementPurchaseCount(UUID playerId, String offerKey, String periodId) {
      String key = limitCompositeKey(playerId, offerKey, periodId);
      int next = this.purchaseCounts.merge(key, 1, Integer::sum);
      this.saveLocalData();
      this.pushLimitToDb(key, next);
   }

   private List<CrateOffer> loadCrateOffers() {
      List<CrateOffer> result = new ArrayList<>();
      ConfigurationSection sec = this.config.getConfigurationSection("crate-keys.offers");
      if (sec == null) {
         return result;
      }
      for (String id : sec.getKeys(false)) {
         ConfigurationSection o = sec.getConfigurationSection(id);
         if (o == null) {
            continue;
         }
         String name = o.getString("name", "&b" + id);
         Material icon = this.readMaterial("crate-keys.offers." + id + ".icon", Material.TRIPWIRE_HOOK);
         long price = Math.max(1L, o.getLong("price", 250L));
         String cmd = o.getString("command", "");
         int weeklyLimit = Math.max(0, o.getInt("weekly-limit", 0));
         List<String> lore = o.getStringList("lore");
         result.add(new CrateOffer(id, name, icon, price, cmd, weeklyLimit, lore));
      }
      return result;
   }

   private List<RotatingOffer> loadRotatingOffers() {
      List<RotatingOffer> result = new ArrayList<>();
      ConfigurationSection sec = this.config.getConfigurationSection("rotating-shop.offers");
      if (sec == null) {
         return result;
      }
      for (String id : sec.getKeys(false)) {
         ConfigurationSection o = sec.getConfigurationSection(id);
         if (o == null) {
            continue;
         }
         String name = o.getString("name", "&d" + id);
         Material icon = this.readMaterial("rotating-shop.offers." + id + ".icon", Material.CHEST);
         long price = Math.max(1L, o.getLong("price", 300L));
         int maxPurchases = Math.max(0, o.getInt("max-purchases", 1));
         String itemMatRaw = o.getString("item-material", "");
         Material rewardMat = (itemMatRaw == null || itemMatRaw.isBlank()) ? null : Material.matchMaterial(itemMatRaw.trim());
         int amount = Math.max(0, o.getInt("item-amount", rewardMat != null ? 1 : 0));
         List<String> cmds = o.getStringList("commands");
         List<String> lore = o.getStringList("lore");
         result.add(new RotatingOffer(id, name, icon, price, maxPurchases, rewardMat, amount, cmds, lore));
      }
      return result;
   }

   private ZonedDateTime currentZonedNow() {
      return ZonedDateTime.now(KristallShopEngine.resolveZone(this.config.getString("rotating-shop.timezone", "Europe/Berlin")));
   }

   private Material readMaterial(String path, Material fallback) {
      String raw = this.config.getString(path, "");
      if (raw != null && !raw.isBlank()) {
         Material m = Material.matchMaterial(raw.trim());
         if (m != null && !m.isAir()) {
            return m;
         }
      }
      return fallback;
   }

   private ItemStack makeItem(Material material, String name, List<String> loreLines, boolean glint) {
      ItemStack item = new ItemStack(material == null || material.isAir() ? Material.STONE : material);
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

   private void playSuccess(Player player) {
      player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.85f, 1.25f);
   }

   private void playError(Player player) {
      player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
   }

   private static String playerUpgradeKey(UUID playerId, UpgradeType type) {
      return "p:" + playerId + ":" + type.configKey();
   }

   private static String clanUpgradeKey(String clanKey) {
      return "c:" + clanKey.toLowerCase(Locale.ROOT) + ":" + UpgradeType.EXTRA_CLAN_TRESOR_PAGES.configKey();
   }

   private static String limitCompositeKey(UUID playerId, String offerKey, String periodId) {
      return playerId + "|" + offerKey + "|" + periodId;
   }

   // ------------------------------------------------------------------ Lokale YAML-Speicherung

   private void loadLocalData() {
      synchronized (this.saveLock) {
         if (!this.dataFile.isFile()) {
            return;
         }
         YamlConfiguration yml = YamlConfiguration.loadConfiguration(this.dataFile);
         this.rotationSalt = yml.getInt("rotation-salt", 0);

         ConfigurationSection upSec = yml.getConfigurationSection("upgrades");
         if (upSec != null) {
            for (String k : upSec.getKeys(false)) {
               this.upgradeLevels.put(k, Math.max(0, upSec.getInt(k, 0)));
            }
         }
         ConfigurationSection limSec = yml.getConfigurationSection("limits");
         if (limSec != null) {
            for (String k : limSec.getKeys(false)) {
               this.purchaseCounts.put(k, Math.max(0, limSec.getInt(k, 0)));
            }
         }
         ConfigurationSection bSec = yml.getConfigurationSection("boosters");
         if (bSec != null) {
            long now = System.currentTimeMillis();
            for (BoosterType type : BoosterType.values()) {
               ConfigurationSection sub = bSec.getConfigurationSection(type.key());
               if (sub != null) {
                  long expires = sub.getLong("expires-at", 0L);
                  double mult = sub.getDouble("multiplier", 1.0);
                  long started = sub.getLong("started-at", now);
                  String by = sub.getString("triggered-by", "Server");
                  ActiveBooster b = new ActiveBooster(type, mult, started, expires, by);
                  if (b.isActiveAt(now)) {
                     this.activeBoosters.put(type, b);
                  }
               }
            }
         }
         ConfigurationSection bpSec = yml.getConfigurationSection("backpacks");
         if (bpSec != null) {
            for (String uuidStr : bpSec.getKeys(false)) {
               try {
                  UUID id = UUID.fromString(uuidStr);
                  String raw = bpSec.getString(uuidStr, "");
                  if (raw != null) {
                     this.backpackData.put(id, raw);
                  }
               } catch (IllegalArgumentException ignored) {
               }
            }
         }
      }
   }

   private void saveLocalData() {
      synchronized (this.saveLock) {
         YamlConfiguration yml = new YamlConfiguration();
         yml.set("rotation-salt", this.rotationSalt);
         for (Map.Entry<String, Integer> e : this.upgradeLevels.entrySet()) {
            yml.set("upgrades." + e.getKey(), e.getValue());
         }
         for (Map.Entry<String, Integer> e : this.purchaseCounts.entrySet()) {
            yml.set("limits." + e.getKey(), e.getValue());
         }
         long now = System.currentTimeMillis();
         for (Map.Entry<BoosterType, ActiveBooster> e : this.activeBoosters.entrySet()) {
            ActiveBooster b = e.getValue();
            if (b != null && b.isActiveAt(now)) {
               String p = "boosters." + e.getKey().key();
               yml.set(p + ".multiplier", b.multiplier());
               yml.set(p + ".started-at", b.startedAtMillis());
               yml.set(p + ".expires-at", b.expiresAtMillis());
               yml.set(p + ".triggered-by", b.triggeredBy());
            }
         }
         for (Map.Entry<UUID, String> e : this.backpackData.entrySet()) {
            yml.set("backpacks." + e.getKey(), e.getValue());
         }
         try {
            File parent = this.dataFile.getParentFile();
            if (parent != null && !parent.isDirectory()) {
               parent.mkdirs();
            }
            yml.save(this.dataFile);
         } catch (IOException ex) {
            this.plugin.getLogger().warning("[KristallShop] Konnte data.yml nicht speichern: " + ex.getMessage());
         }
      }
   }

   // ------------------------------------------------------------------ Optionaler MySQL-/MariaDB-Sync (ResilientJdbc)

   private void configureDatabase() {
      this.dbActive = false;
      this.dbCfg = null;
      if (!this.isEnabled() || !this.config.getBoolean("database.enabled", false)) {
         return;
      }
      String type = this.config.getString("database.type", "mysql").trim().toLowerCase(Locale.ROOT);
      String host = this.config.getString("database.host", "localhost").trim();
      int port = this.config.getInt("database.port", 3306);
      String dbName = this.config.getString("database.name", "greenattack").trim();
      String user = this.config.getString("database.user", "");
      String password = this.config.getString("database.password", "");
      String prefix = this.config.getString("database.table-prefix", "ga_").replaceAll("[^a-zA-Z0-9_]", "");
      if (prefix.isEmpty()) {
         prefix = "ga_";
      }
      String customUrl = this.config.getString("database.jdbc-url", "").trim();
      String url = !customUrl.isEmpty() ? customUrl
         : ("jdbc:" + (type.equals("mariadb") ? "mariadb" : "mysql") + "://" + host + ":" + port + "/" + dbName
            + "?useSSL=false&allowPublicKeyRetrieval=true&autoReconnect=true&characterEncoding=utf8");

      DbCfg cfg = new DbCfg(
         url, user, password, host,
         prefix + "kshop_upgrades",
         prefix + "kshop_limits",
         prefix + "kshop_boosters",
         prefix + "kshop_backpacks"
      );
      this.dbCfg = cfg;
      this.dbActive = true;
      this.dbExecutor.submit(() -> this.initDatabaseTablesAndSync(cfg));
   }

   private Connection openDb(DbCfg cfg) throws SQLException {
      return ResilientJdbc.getConnection(cfg.jdbcUrl(), cfg.user(), cfg.password());
   }

   private void initDatabaseTablesAndSync(DbCfg cfg) {
      try (Connection conn = this.openDb(cfg); Statement st = conn.createStatement()) {
         st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + cfg.upgradesTable() + "` ("
            + "`upgrade_key` VARCHAR(128) PRIMARY KEY, `level` INT NOT NULL, `updated_at` BIGINT NOT NULL)");
         st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + cfg.limitsTable() + "` ("
            + "`limit_key` VARCHAR(191) PRIMARY KEY, `count` INT NOT NULL, `updated_at` BIGINT NOT NULL)");
         st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + cfg.boostersTable() + "` ("
            + "`booster_type` VARCHAR(32) PRIMARY KEY, `multiplier` DOUBLE NOT NULL, `started_at` BIGINT NOT NULL, "
            + "`expires_at` BIGINT NOT NULL, `triggered_by` VARCHAR(64) NOT NULL)");
         st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + cfg.backpacksTable() + "` ("
            + "`player_uuid` VARCHAR(36) PRIMARY KEY, `contents` MEDIUMTEXT NOT NULL, `updated_at` BIGINT NOT NULL)");
         this.syncFromDatabaseInternal(conn, cfg);
      } catch (Exception ex) {
         this.plugin.getLogger().warning("[KristallShop] DB-Initialisierung fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
      }
   }

   private void syncFromDatabase() {
      DbCfg cfg = this.dbCfg;
      if (!this.dbActive || cfg == null) {
         return;
      }
      try (Connection conn = this.openDb(cfg)) {
         this.syncFromDatabaseInternal(conn, cfg);
      } catch (Exception ex) {
         this.plugin.getLogger().warning("[KristallShop] DB-Sync fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
      }
   }

   private void syncFromDatabaseInternal(Connection conn, DbCfg cfg) throws SQLException {
      try (Statement st = conn.createStatement()) {
         try (ResultSet rs = st.executeQuery("SELECT `upgrade_key`, `level` FROM `" + cfg.upgradesTable() + "`")) {
            while (rs.next()) {
               String k = rs.getString(1);
               int lvl = rs.getInt(2);
               this.upgradeLevels.merge(k, lvl, Math::max);
            }
         }
         try (ResultSet rs = st.executeQuery("SELECT `limit_key`, `count` FROM `" + cfg.limitsTable() + "`")) {
            while (rs.next()) {
               String k = rs.getString(1);
               int cnt = rs.getInt(2);
               this.purchaseCounts.merge(k, cnt, Math::max);
            }
         }
         long now = System.currentTimeMillis();
         try (ResultSet rs = st.executeQuery("SELECT `booster_type`, `multiplier`, `started_at`, `expires_at`, `triggered_by` FROM `" + cfg.boostersTable() + "`")) {
            while (rs.next()) {
               String typeKey = rs.getString(1);
               BoosterType type = typeKey.equalsIgnoreCase(BoosterType.GLOBAL_SELL.key()) ? BoosterType.GLOBAL_SELL : BoosterType.GLOBAL_XP;
               ActiveBooster dbBooster = new ActiveBooster(type, rs.getDouble(2), rs.getLong(3), rs.getLong(4), rs.getString(5));
               if (dbBooster.isActiveAt(now)) {
                  ActiveBooster cur = this.activeBoosters.get(type);
                  if (cur == null || dbBooster.expiresAtMillis() > cur.expiresAtMillis()) {
                     this.activeBoosters.put(type, dbBooster);
                  }
               }
            }
         }
         try (ResultSet rs = st.executeQuery("SELECT `player_uuid`, `contents` FROM `" + cfg.backpacksTable() + "`")) {
            while (rs.next()) {
               try {
                  UUID id = UUID.fromString(rs.getString(1));
                  if (!this.openBackpacks.containsKey(id)) {
                     this.backpackData.put(id, rs.getString(2));
                  }
               } catch (IllegalArgumentException ignored) {
               }
            }
         }
      }
   }

   private void pushUpgradeToDb(String key, int level) {
      DbCfg cfg = this.dbCfg;
      if (!this.dbActive || cfg == null) {
         return;
      }
      this.dbExecutor.submit(() -> {
         try (Connection conn = this.openDb(cfg);
              PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO `" + cfg.upgradesTable() + "` (`upgrade_key`, `level`, `updated_at`) VALUES (?, ?, ?) "
                    + "ON DUPLICATE KEY UPDATE `level`=VALUES(`level`), `updated_at`=VALUES(`updated_at`)")) {
            ps.setString(1, key);
            ps.setInt(2, level);
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
         } catch (Exception ex) {
            this.plugin.getLogger().warning("[KristallShop] DB-Upgrade-Write fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
      });
   }

   private void pushLimitToDb(String key, int count) {
      DbCfg cfg = this.dbCfg;
      if (!this.dbActive || cfg == null) {
         return;
      }
      this.dbExecutor.submit(() -> {
         try (Connection conn = this.openDb(cfg);
              PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO `" + cfg.limitsTable() + "` (`limit_key`, `count`, `updated_at`) VALUES (?, ?, ?) "
                    + "ON DUPLICATE KEY UPDATE `count`=GREATEST(`count`, VALUES(`count`)), `updated_at`=VALUES(`updated_at`)")) {
            ps.setString(1, key);
            ps.setInt(2, count);
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
         } catch (Exception ex) {
            this.plugin.getLogger().warning("[KristallShop] DB-Limit-Write fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
      });
   }

   private void pushBoosterToDb(ActiveBooster b) {
      DbCfg cfg = this.dbCfg;
      if (!this.dbActive || cfg == null || b == null) {
         return;
      }
      this.dbExecutor.submit(() -> {
         try (Connection conn = this.openDb(cfg);
              PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO `" + cfg.boostersTable() + "` (`booster_type`, `multiplier`, `started_at`, `expires_at`, `triggered_by`) "
                    + "VALUES (?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE `multiplier`=VALUES(`multiplier`), `started_at`=VALUES(`started_at`), "
                    + "`expires_at`=VALUES(`expires_at`), `triggered_by`=VALUES(`triggered_by`)")) {
            ps.setString(1, b.type().key());
            ps.setDouble(2, b.multiplier());
            ps.setLong(3, b.startedAtMillis());
            ps.setLong(4, b.expiresAtMillis());
            ps.setString(5, b.triggeredBy());
            ps.executeUpdate();
         } catch (Exception ex) {
            this.plugin.getLogger().warning("[KristallShop] DB-Booster-Write fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
      });
   }

   private void pushBackpackToDb(UUID ownerId, String encoded) {
      DbCfg cfg = this.dbCfg;
      if (!this.dbActive || cfg == null) {
         return;
      }
      this.dbExecutor.submit(() -> {
         try (Connection conn = this.openDb(cfg);
              PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO `" + cfg.backpacksTable() + "` (`player_uuid`, `contents`, `updated_at`) VALUES (?, ?, ?) "
                    + "ON DUPLICATE KEY UPDATE `contents`=VALUES(`contents`), `updated_at`=VALUES(`updated_at`)")) {
            ps.setString(1, ownerId.toString());
            ps.setString(2, encoded == null ? "" : encoded);
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
         } catch (Exception ex) {
            this.plugin.getLogger().warning("[KristallShop] DB-Backpack-Write fehlgeschlagen: " + ResilientJdbc.describeCompact(ex));
         }
      });
   }
}
