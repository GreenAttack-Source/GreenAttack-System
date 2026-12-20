package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
import de.greenattack.system.features.ClanModel.ClanData;
import de.greenattack.system.features.ClanModel.MemberData;
import de.greenattack.system.features.ClanModel.Snapshot;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

/**
 * Konto & Clan-Konto Bank-System (v5.6.3):
 * - Standardmäßig besitzt jeder Spieler 1 Hauptkonto (= Economy-Guthaben).
 * - Bis zu 3 weitere Unterkonten können per Geld ODER Kristalle freigeschaltet werden.
 * - Vollständig zentriertes Premium-GUI (Einzahlen, Auszahlen, Umbuchen, Umbenennen, Icon, Verlauf).
 * - Direkte Clan-Konto Integration (/clan konto + Icon im /clan-GUI) mit Clan-Rollenrecht 'konto_withdraw'.
 */
public final class KontoFeature extends FeatureModule implements Listener, CommandExecutor, TabCompleter {

   public static final String USE_PERMISSION = "system.konto.use";
   public static final String ADMIN_PERMISSION = "system.konto.admin";
   public static final int MAX_EXTRA_SLOTS_CAP = 3;

   private static final DateTimeFormatter HISTORY_TIME = DateTimeFormatter.ofPattern("dd.MM. HH:mm");
   private static final List<Material> ICON_CHOICES = List.of(
      Material.EMERALD, Material.DIAMOND, Material.GOLD_INGOT, Material.NETHERITE_INGOT,
      Material.AMETHYST_SHARD, Material.NETHER_STAR, Material.CHEST,
      Material.EXPERIENCE_BOTTLE, Material.TOTEM_OF_UNDYING
   );

   private final File dataFile = this.featureFile("data.yml");
   private final Map<UUID, PlayerBank> playerBanks = new ConcurrentHashMap<>();
   private final Map<String, ClanBank> clanBanks = new ConcurrentHashMap<>();
   private final Map<UUID, ChatPrompt> activePrompts = new ConcurrentHashMap<>();

   public KontoFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "konto");
      ConfigDefaults.merge(plugin, this.config, "features/konto/config.yml");
      this.loadData();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
   }

   public void reloadFeature() {
      this.reload();
      ConfigDefaults.merge(this.plugin, this.config, "features/konto/config.yml");
   }

   public void shutdown() {
      this.activePrompts.clear();
      this.saveDataNow();
   }

   // -------------------------------------------------------------------------
   // Public API (for ClanMenus, ClanFeature, Placeholders, Tests)
   // -------------------------------------------------------------------------

   public boolean isClanKontoEnabled() {
      return this.isEnabled() && this.config.getBoolean("clan-konto.enabled", true);
   }

   public int getMaxExtraAccounts() {
      return Math.max(1, Math.min(MAX_EXTRA_SLOTS_CAP, this.config.getInt("accounts.max-extra-accounts", 3)));
   }

   public synchronized int getUnlockedExtraCount(UUID playerId) {
      PlayerBank bank = this.playerBanks.get(playerId);
      return bank == null ? 0 : bank.subAccounts.size();
   }

   public synchronized double getSubAccountsTotal(UUID playerId) {
      PlayerBank bank = this.playerBanks.get(playerId);
      if (bank == null) {
         return 0.0;
      }
      double sum = 0.0;
      for (SubAccount acc : bank.subAccounts.values()) {
         sum += Math.max(0.0, acc.balance);
      }
      return round2(sum);
   }

   public double getTotalNetWorth(OfflinePlayer player) {
      if (player == null) {
         return 0.0;
      }
      EconomyService eco = this.plugin.getEconomyService();
      double main = eco != null ? Math.max(0.0, eco.balance(player)) : 0.0;
      return round2(main + this.getSubAccountsTotal(player.getUniqueId()));
   }

   public synchronized double getClanBalance(String clanKey) {
      if (clanKey == null || clanKey.isBlank()) {
         return 0.0;
      }
      ClanBank bank = this.clanBanks.get(clanKey.toLowerCase(Locale.ROOT));
      return bank == null ? 0.0 : round2(Math.max(0.0, bank.balance));
   }

   public String formatMoney(double amount) {
      EconomyService eco = this.plugin.getEconomyService();
      if (eco != null) {
         return eco.format(round2(amount));
      }
      return String.format(Locale.US, "%,.2f$", round2(amount));
   }

   // -------------------------------------------------------------------------
   // Business Logic (Synchronized & Rollback-Safe)
   // -------------------------------------------------------------------------

   public record UnlockPrice(String defaultName, Material defaultIcon, double moneyCost, long kristallCost) {
      public boolean canBuyWithMoney() {
         return this.moneyCost > 0.0;
      }

      public boolean canBuyWithKristalle() {
         return this.kristallCost > 0L;
      }
   }

   public UnlockPrice getUnlockPrice(int slotNumber) {
      String base = "accounts.unlock.slot-" + slotNumber;
      String defName = switch (slotNumber) {
         case 2 -> "Sparkonto";
         case 3 -> "Handelskonto";
         case 4 -> "Tresor-Konto";
         default -> "Konto #" + slotNumber;
      };
      String defIconName = switch (slotNumber) {
         case 2 -> "EMERALD";
         case 3 -> "DIAMOND";
         case 4 -> "NETHERITE_INGOT";
         default -> "CHEST";
      };
      double defMoney = switch (slotNumber) {
         case 2 -> 25000.0;
         case 3 -> 100000.0;
         case 4 -> 250000.0;
         default -> 50000.0;
      };
      long defKristalle = switch (slotNumber) {
         case 2 -> 250L;
         case 3 -> 750L;
         case 4 -> 1500L;
         default -> 500L;
      };

      String name = this.config.getString(base + ".default-name", defName);
      Material icon = Material.matchMaterial(this.config.getString(base + ".default-icon", defIconName));
      if (icon == null || !icon.isItem()) {
         icon = Material.EMERALD;
      }
      double money = Math.max(0.0, this.config.getDouble(base + ".money", defMoney));
      long kristalle = Math.max(0L, this.config.getLong(base + ".kristalle", defKristalle));
      return new UnlockPrice(name == null || name.isBlank() ? defName : name, icon, round2(money), kristalle);
   }

   public synchronized boolean unlockAccountWithMoney(Player player, int slotNumber) {
      if (slotNumber < 2 || slotNumber > 1 + this.getMaxExtraAccounts()) {
         return false;
      }
      PlayerBank bank = this.playerBanks.computeIfAbsent(player.getUniqueId(), k -> new PlayerBank());
      if (bank.subAccounts.containsKey(slotNumber)) {
         return false;
      }
      UnlockPrice price = this.getUnlockPrice(slotNumber);
      if (!price.canBuyWithMoney()) {
         this.send(player, "&cDieses Konto kann aktuell nicht mit Geld freigeschaltet werden.");
         return false;
      }
      EconomyService eco = this.plugin.getEconomyService();
      if (eco == null || !eco.has(player, price.moneyCost)) {
         double bal = eco == null ? 0.0 : eco.balance(player);
         this.send(player, this.formattedText("messages.not-enough-money",
            "&cDu hast nicht genügend Guthaben auf deinem Hauptkonto (&e%balance%&c).",
            "%balance%", this.formatMoney(bal)));
         return false;
      }
      if (!eco.withdraw(player, price.moneyCost)) {
         this.send(player, "&cAbbuchung vom Hauptkonto fehlgeschlagen.");
         return false;
      }

      SubAccount created = new SubAccount(slotNumber, price.defaultName, price.defaultIcon, 0.0);
      created.addHistory(this.historyLine("Freigeschaltet für " + this.formatMoney(price.moneyCost)), this.maxHistory());
      bank.subAccounts.put(slotNumber, created);
      this.saveDataNow();

      player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.85f, 1.15f);
      this.send(player, this.formattedText("messages.unlocked-money",
         "&a&lKONTO FREIGESCHALTET! &7Du hast &e%account% &7für &e%cost% &7freigeschaltet!",
         "%account%", created.name,
         "%cost%", this.formatMoney(price.moneyCost)));
      return true;
   }

   public synchronized boolean unlockAccountWithKristalle(Player player, int slotNumber) {
      if (slotNumber < 2 || slotNumber > 1 + this.getMaxExtraAccounts()) {
         return false;
      }
      PlayerBank bank = this.playerBanks.computeIfAbsent(player.getUniqueId(), k -> new PlayerBank());
      if (bank.subAccounts.containsKey(slotNumber)) {
         return false;
      }
      UnlockPrice price = this.getUnlockPrice(slotNumber);
      if (!price.canBuyWithKristalle()) {
         this.send(player, "&cDieses Konto kann aktuell nicht mit Kristallen freigeschaltet werden.");
         return false;
      }
      KristallFeature kristall = this.plugin.getKristallFeature();
      if (kristall == null || !kristall.isEnabled()) {
         this.send(player, "&cDas Kristall-System ist derzeit nicht verfügbar.");
         return false;
      }
      long current = kristall.getBalance(player.getUniqueId());
      if (current < price.kristallCost) {
         this.send(player, this.formattedText("messages.not-enough-kristalle",
            "&cDu hast nicht genügend Kristalle (&e%kristalle%&c benötigt: &b%cost%&c).",
            "%kristalle%", Long.toString(current),
            "%cost%", Long.toString(price.kristallCost)));
         return false;
      }
      try {
         if (!kristall.withdrawBalance(player.getUniqueId(), price.kristallCost)) {
            this.send(player, "&cKristalle konnten nicht abgebucht werden.");
            return false;
         }
      } catch (IOException ex) {
         this.send(player, "&cFehler beim Abbuchen der Kristalle.");
         return false;
      }

      SubAccount created = new SubAccount(slotNumber, price.defaultName, price.defaultIcon, 0.0);
      created.addHistory(this.historyLine("Freigeschaltet für " + price.kristallCost + " Kristalle"), this.maxHistory());
      bank.subAccounts.put(slotNumber, created);
      this.saveDataNow();

      player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.85f, 1.25f);
      this.send(player, this.formattedText("messages.unlocked-kristalle",
         "&a&lKONTO FREIGESCHALTET! &7Du hast &e%account% &7für &b%cost% Kristalle &7freigeschaltet!",
         "%account%", created.name,
         "%cost%", Long.toString(price.kristallCost)));
      return true;
   }

   public synchronized boolean depositToSubAccount(Player player, int slotNumber, double rawAmount) {
      double amount = round2(rawAmount);
      double minTx = Math.max(0.01, this.config.getDouble("accounts.min-transaction-amount", 1.0));
      if (!Double.isFinite(amount) || amount < minTx) {
         this.sendPath(player, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an.");
         return false;
      }
      PlayerBank bank = this.playerBanks.get(player.getUniqueId());
      SubAccount acc = bank == null ? null : bank.subAccounts.get(slotNumber);
      if (acc == null) {
         return false;
      }
      double limit = this.config.getDouble("accounts.max-balance-per-account", 100000000000.0);
      if (limit > 0.0 && acc.balance + amount > limit) {
         this.send(player, this.formattedText("messages.max-balance-reached",
            "&cDas Konto-Limit von &e%limit% &cwürde überschritten werden.",
            "%limit%", this.formatMoney(limit)));
         return false;
      }

      EconomyService eco = this.plugin.getEconomyService();
      if (eco == null || !eco.has(player, amount)) {
         this.send(player, this.formattedText("messages.not-enough-money",
            "&cDu hast nicht genügend Guthaben auf deinem Hauptkonto (&e%balance%&c).",
            "%balance%", this.formatMoney(eco == null ? 0.0 : eco.balance(player))));
         return false;
      }
      if (!eco.withdraw(player, amount)) {
         return false;
      }

      acc.balance = round2(acc.balance + amount);
      acc.addHistory(this.historyLine("&a+" + this.formatMoney(amount) + " &7(Einzahlung)"), this.maxHistory());
      this.saveDataNow();

      player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.3f);
      this.send(player, this.formattedText("messages.deposited",
         "&aDu hast &e%amount% &aauf &f%account% &aeingezahlt. &7Neuer Stand: &e%balance%",
         "%amount%", this.formatMoney(amount),
         "%account%", acc.name,
         "%balance%", this.formatMoney(acc.balance)));
      return true;
   }

   public synchronized boolean withdrawFromSubAccount(Player player, int slotNumber, double rawAmount) {
      double amount = round2(rawAmount);
      double minTx = Math.max(0.01, this.config.getDouble("accounts.min-transaction-amount", 1.0));
      if (!Double.isFinite(amount) || amount < minTx) {
         this.sendPath(player, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an.");
         return false;
      }
      PlayerBank bank = this.playerBanks.get(player.getUniqueId());
      SubAccount acc = bank == null ? null : bank.subAccounts.get(slotNumber);
      if (acc == null) {
         return false;
      }
      if (acc.balance + 0.0001 < amount) {
         this.send(player, this.formattedText("messages.not-enough-account-money",
            "&cAuf diesem Konto sind nur &e%balance% &cverfügbar.",
            "%balance%", this.formatMoney(acc.balance)));
         return false;
      }

      EconomyService eco = this.plugin.getEconomyService();
      if (eco == null) {
         return false;
      }
      double oldBal = acc.balance;
      acc.balance = round2(Math.max(0.0, acc.balance - amount));
      if (!eco.deposit(player, amount)) {
         acc.balance = oldBal;
         return false;
      }

      acc.addHistory(this.historyLine("&c-" + this.formatMoney(amount) + " &7(Auszahlung)"), this.maxHistory());
      this.saveDataNow();

      player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 0.95f);
      this.send(player, this.formattedText("messages.withdrawn",
         "&aDu hast &e%amount% &avon &f%account% &aausgezahlt. &7Neuer Stand: &e%balance%",
         "%amount%", this.formatMoney(amount),
         "%account%", acc.name,
         "%balance%", this.formatMoney(acc.balance)));
      return true;
   }

   public synchronized boolean transferBetweenSubAccounts(Player player, int fromSlot, int toSlot, double rawAmount) {
      double amount = round2(rawAmount);
      double minTx = Math.max(0.01, this.config.getDouble("accounts.min-transaction-amount", 1.0));
      if (fromSlot == toSlot || !Double.isFinite(amount) || amount < minTx) {
         this.sendPath(player, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an.");
         return false;
      }
      PlayerBank bank = this.playerBanks.get(player.getUniqueId());
      if (bank == null) {
         return false;
      }
      SubAccount from = bank.subAccounts.get(fromSlot);
      SubAccount to = bank.subAccounts.get(toSlot);
      if (from == null || to == null) {
         return false;
      }
      if (from.balance + 0.0001 < amount) {
         this.send(player, this.formattedText("messages.not-enough-account-money",
            "&cAuf diesem Konto sind nur &e%balance% &cverfügbar.",
            "%balance%", this.formatMoney(from.balance)));
         return false;
      }
      double limit = this.config.getDouble("accounts.max-balance-per-account", 100000000000.0);
      if (limit > 0.0 && to.balance + amount > limit) {
         this.send(player, this.formattedText("messages.max-balance-reached",
            "&cDas Konto-Limit von &e%limit% &cwürde überschritten werden.",
            "%limit%", this.formatMoney(limit)));
         return false;
      }

      from.balance = round2(Math.max(0.0, from.balance - amount));
      to.balance = round2(to.balance + amount);
      from.addHistory(this.historyLine("&e-" + this.formatMoney(amount) + " &7→ " + to.name), this.maxHistory());
      to.addHistory(this.historyLine("&a+" + this.formatMoney(amount) + " &7← " + from.name), this.maxHistory());
      this.saveDataNow();

      player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.2f);
      this.send(player, this.formattedText("messages.transferred",
         "&aDu hast &e%amount% &avon &f%from% &anach &f%to% &aumgebucht.",
         "%amount%", this.formatMoney(amount),
         "%from%", from.name,
         "%to%", to.name));
      return true;
   }

   public synchronized boolean depositToClanKonto(Player player, double rawAmount) {
      if (!this.isClanKontoEnabled()) {
         this.sendPath(player, "messages.clan-konto-disabled", "&cDas Clan-Konto ist derzeit deaktiviert.");
         return false;
      }
      ClanContext ctx = this.resolveClanContext(player);
      if (ctx == null) {
         this.sendPath(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return false;
      }
      if (!this.config.getBoolean("clan-konto.members-can-deposit", true) && !ctx.canWithdraw) {
         this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return false;
      }

      double amount = round2(rawAmount);
      double minTx = Math.max(0.01, this.config.getDouble("accounts.min-transaction-amount", 1.0));
      if (!Double.isFinite(amount) || amount < minTx) {
         this.sendPath(player, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an.");
         return false;
      }

      ClanBank bank = this.clanBanks.computeIfAbsent(ctx.clanKey, k -> new ClanBank());
      double limit = this.config.getDouble("clan-konto.max-balance", 1000000000000.0);
      if (limit > 0.0 && bank.balance + amount > limit) {
         this.send(player, this.formattedText("messages.max-balance-reached",
            "&cDas Konto-Limit von &e%limit% &cwürde überschritten werden.",
            "%limit%", this.formatMoney(limit)));
         return false;
      }

      EconomyService eco = this.plugin.getEconomyService();
      if (eco == null || !eco.has(player, amount)) {
         this.send(player, this.formattedText("messages.not-enough-money",
            "&cDu hast nicht genügend Guthaben auf deinem Hauptkonto (&e%balance%&c).",
            "%balance%", this.formatMoney(eco == null ? 0.0 : eco.balance(player))));
         return false;
      }
      if (!eco.withdraw(player, amount)) {
         return false;
      }

      bank.balance = round2(bank.balance + amount);
      bank.addHistory(this.historyLine("&a+" + this.formatMoney(amount) + " &7von &f" + player.getName()), this.maxClanHistory());
      this.saveDataNow();

      player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.85f, 1.3f);
      this.send(player, this.formattedText("messages.clan-deposited",
         "&aDu hast &e%amount% &ain das Clan-Konto von &e%clan% &aeingezahlt. &7Stand: &e%balance%",
         "%amount%", this.formatMoney(amount),
         "%clan%", ctx.clanName,
         "%balance%", this.formatMoney(bank.balance)));
      return true;
   }

   public synchronized boolean withdrawFromClanKonto(Player player, double rawAmount) {
      if (!this.isClanKontoEnabled()) {
         this.sendPath(player, "messages.clan-konto-disabled", "&cDas Clan-Konto ist derzeit deaktiviert.");
         return false;
      }
      ClanContext ctx = this.resolveClanContext(player);
      if (ctx == null) {
         this.sendPath(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return false;
      }
      if (!ctx.canWithdraw) {
         this.sendPath(player, "messages.no-clan-withdraw-permission",
            "&cDeine Clan-Rolle hat kein Recht zum Auszahlen aus dem Clan-Konto (&e'Clan-Konto auszahlen'&c).");
         return false;
      }

      double amount = round2(rawAmount);
      double minTx = Math.max(0.01, this.config.getDouble("accounts.min-transaction-amount", 1.0));
      if (!Double.isFinite(amount) || amount < minTx) {
         this.sendPath(player, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an.");
         return false;
      }

      ClanBank bank = this.clanBanks.computeIfAbsent(ctx.clanKey, k -> new ClanBank());
      if (bank.balance + 0.0001 < amount) {
         this.send(player, this.formattedText("messages.not-enough-account-money",
            "&cAuf diesem Konto sind nur &e%balance% &cverfügbar.",
            "%balance%", this.formatMoney(bank.balance)));
         return false;
      }

      EconomyService eco = this.plugin.getEconomyService();
      if (eco == null) {
         return false;
      }
      double oldBal = bank.balance;
      bank.balance = round2(Math.max(0.0, bank.balance - amount));
      if (!eco.deposit(player, amount)) {
         bank.balance = oldBal;
         return false;
      }

      bank.addHistory(this.historyLine("&c-" + this.formatMoney(amount) + " &7durch &f" + player.getName()), this.maxClanHistory());
      this.saveDataNow();

      player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.85f, 0.95f);
      this.send(player, this.formattedText("messages.clan-withdrawn",
         "&aDu hast &e%amount% &aaus dem Clan-Konto von &e%clan% &aausgezahlt. &7Stand: &e%balance%",
         "%amount%", this.formatMoney(amount),
         "%clan%", ctx.clanName,
         "%balance%", this.formatMoney(bank.balance)));
      return true;
   }

   // -------------------------------------------------------------------------
   // Centered Premium Bank GUIs
   // -------------------------------------------------------------------------

   public void openMainBankGui(Player player) {
      if (!this.isEnabled()) {
         this.sendPath(player, "messages.disabled", "&cDas Konto-System ist derzeit deaktiviert.");
         return;
      }
      if (!this.hasUsePermission(player)) {
         this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return;
      }

      MenuHolder holder = this.createFramedMenu(45, "&8&l🏦 &6&lDEINE KONTEN &8&l🏦");
      EconomyService eco = this.plugin.getEconomyService();
      double mainBal = eco == null ? 0.0 : round2(eco.balance(player));
      double bankBal = this.getSubAccountsTotal(player.getUniqueId());
      double total = round2(mainBal + bankBal);
      KristallFeature kristall = this.plugin.getKristallFeature();
      long kristalle = kristall != null && kristall.isEnabled() ? kristall.getBalance(player.getUniqueId()) : 0L;
      int maxExtra = this.getMaxExtraAccounts();
      int unlocked = this.getUnlockedExtraCount(player.getUniqueId());

      // Top Center (Slot 4): Player Net Worth Summary
      this.put(holder, 4, this.playerHead(player, "&6&l" + player.getName() + "s Bank", List.of(
         "&8&m----------------------------",
         "&7Hauptkonto: &e&l" + this.formatMoney(mainBal),
         "&7Bank-Unterkonten: &a&l" + this.formatMoney(bankBal),
         "&7Gesamtvermögen: &6&l" + this.formatMoney(total),
         "&8&m----------------------------",
         "&7Freigeschaltet: &f" + (1 + unlocked) + "&7/&f" + (1 + maxExtra) + " Konten",
         "&7Deine Kristalle: &b&l" + kristalle + " ✦"
      )), null);

      // Row 3 (Centered Slots: 19, 21, 23, 25): Main Account + up to 3 Extra Accounts
      this.put(holder, 19, this.makeItem(Material.GOLD_INGOT, "&c&lKONTO &8(&eHauptkonto&8)", List.of(
         "&8&m------------------------",
         "&7Aktueller Stand:",
         "&f&l" + this.formatMoney(mainBal),
         "&8&m------------------------",
         "&7Dein aktives Haupt-Guthaben für",
         "&7/markt, /sell, /pay & Auktionshaus.",
         "",
         "&e★ Standardkonto &8(immer aktiv)"
      ), true), (p, click) -> {
         p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
         this.send(p, "&6&lHauptkonto: &f&l" + this.formatMoney(mainBal)
            + " &7│ Klicke rechts auf ein Unterkonto zum Ein- oder Auszahlen!");
      });

      int[] extraSlots = {21, 23, 25};
      PlayerBank bank = this.playerBanks.get(player.getUniqueId());
      for (int i = 0; i < extraSlots.length; i++) {
         int accountNum = i + 2; // 2, 3, 4
         int guiSlot = extraSlots[i];
         if (accountNum > 1 + maxExtra) {
            continue;
         }
         SubAccount sub = bank == null ? null : bank.subAccounts.get(accountNum);
         if (sub != null) {
            List<String> lore = new ArrayList<>();
            lore.add("&8&m------------------------");
            lore.add("&7Konto-Stand:");
            lore.add("&a&l" + this.formatMoney(sub.balance));
            lore.add("&8&m------------------------");
            if (!sub.history.isEmpty()) {
               lore.add("&7Letzte Buchung:");
               lore.add("&8• " + sub.history.get(sub.history.size() - 1));
               lore.add("");
            }
            lore.add("&a▸ Linksklick: &fVerwalten (Ein-/Auszahlen)");
            lore.add("&e▸ Rechtsklick: &fUmbenennen");
            this.put(holder, guiSlot, this.makeItem(sub.icon, "&a&l" + sub.name + " &8(#" + accountNum + ")", lore, false), (p, click) -> {
               if (click.isRightClick()) {
                  this.startRenamePrompt(p, accountNum);
               } else {
                  this.openSubAccountGui(p, accountNum);
               }
            });
         } else {
            UnlockPrice price = this.getUnlockPrice(accountNum);
            List<String> lore = new ArrayList<>();
            lore.add("&8&m------------------------");
            lore.add("&7Status: &c🔒 Gesperrt");
            lore.add("&7Standard-Name: &f" + price.defaultName);
            lore.add("&8&m------------------------");
            if (price.canBuyWithMoney()) {
               lore.add("&7Preis (Geld): &e" + this.formatMoney(price.moneyCost));
            }
            if (price.canBuyWithKristalle()) {
               lore.add("&7Preis (Kristalle): &b" + price.kristallCost + " ✦");
            }
            lore.add("");
            lore.add("&a▸ Klick zum Freischalten!");
            this.put(holder, guiSlot, this.makeItem(Material.IRON_BARS, "&c&l🔒 Konto #" + accountNum + " &8(Gesperrt)", lore, false),
               (p, click) -> this.openUnlockGui(p, accountNum));
         }
      }

      // Bottom Center Bar (39, 40, 41)
      ClanContext clanCtx = this.resolveClanContext(player);
      if (this.isClanKontoEnabled()) {
         if (clanCtx != null) {
            this.put(holder, 39, this.makeItem(Material.GOLDEN_HELMET, "&6&lClan-Konto &8(" + clanCtx.clanName + ")", List.of(
               "&7Clan-Guthaben: &e&l" + this.formatMoney(this.getClanBalance(clanCtx.clanKey)),
               "&7Gemeinsame Kasse deines Clans.",
               "",
               "&a▸ Klick zum Öffnen &8(/clan konto)"
            ), true), (p, click) -> this.openClanKontoGui(p));
         } else {
            this.put(holder, 39, this.makeItem(Material.IRON_HELMET, "&7Clan-Konto", List.of(
               "&7Du bist aktuell in keinem Clan.",
               "&8Tritt einem Clan bei oder gründe einen mit /clan."
            ), false), null);
         }
      }

      this.put(holder, 40, this.makeItem(Material.BARRIER, "&c&lSchließen", List.of("&7Menü schließen"), false),
         (p, click) -> p.closeInventory());

      this.put(holder, 41, this.makeItem(Material.BOOK, "&e&lBank-Info", List.of(
         "&7• Dein &eHauptkonto &7bleibt dein",
         "&7  normales Guthaben (Scoreboard).",
         "&7• Zusatzkonten schützen dein Geld",
         "&7  sauber getrennt (z. B. Sparkonto).",
         "&7• Nutze &f/clan konto &7für deinen Clan!"
      ), false), null);

      player.openInventory(holder.inventory);
   }

   private void openUnlockGui(Player player, int slotNumber) {
      UnlockPrice price = this.getUnlockPrice(slotNumber);
      MenuHolder holder = this.createFramedMenu(27, "&8&l🔓 Konto #" + slotNumber + " freischalten");

      EconomyService eco = this.plugin.getEconomyService();
      double bal = eco == null ? 0.0 : eco.balance(player);
      KristallFeature kristall = this.plugin.getKristallFeature();
      long kBal = kristall != null && kristall.isEnabled() ? kristall.getBalance(player.getUniqueId()) : 0L;

      if (price.canBuyWithMoney()) {
         boolean enough = bal >= price.moneyCost;
         this.put(holder, 11, this.makeItem(Material.GOLD_BLOCK, "&e&lMit Geld freischalten", List.of(
            "&7Kosten: &e&l" + this.formatMoney(price.moneyCost),
            "&7Dein Hauptkonto: " + (enough ? "&a" : "&c") + this.formatMoney(bal),
            "",
            enough ? "&a▸ Klick zum Kaufen!" : "&cNicht genügend Geld!"
         ), enough), (p, click) -> {
            if (this.unlockAccountWithMoney(p, slotNumber)) {
               this.openSubAccountGui(p, slotNumber);
            }
         });
      }

      this.put(holder, 13, this.makeItem(price.defaultIcon, "&a&l" + price.defaultName + " &8(#" + slotNumber + ")", List.of(
         "&7Neues persönliches Bank-Unterkonto:",
         "&7• Eigener Name & wählbares Icon",
         "&7• Einzahlen, Auszahlen & Umbuchen",
         "&7• Eigener Transaktionsverlauf"
      ), false), null);

      if (price.canBuyWithKristalle()) {
         boolean enough = kBal >= price.kristallCost;
         this.put(holder, 15, this.makeItem(Material.AMETHYST_SHARD, "&b&lMit Kristallen freischalten", List.of(
            "&7Kosten: &b&l" + price.kristallCost + " Kristalle ✦",
            "&7Deine Kristalle: " + (enough ? "&a" : "&c") + kBal + " ✦",
            "",
            enough ? "&a▸ Klick zum Kaufen!" : "&cNicht genügend Kristalle!"
         ), enough), (p, click) -> {
            if (this.unlockAccountWithKristalle(p, slotNumber)) {
               this.openSubAccountGui(p, slotNumber);
            }
         });
      }

      this.put(holder, 22, this.makeItem(Material.ARROW, "&7« Zurück", List.of("&7Zur Bank-Übersicht"), false),
         (p, click) -> this.openMainBankGui(p));

      player.openInventory(holder.inventory);
   }

   private void openSubAccountGui(Player player, int slotNumber) {
      PlayerBank bank = this.playerBanks.get(player.getUniqueId());
      SubAccount acc = bank == null ? null : bank.subAccounts.get(slotNumber);
      if (acc == null) {
         this.openMainBankGui(player);
         return;
      }

      EconomyService eco = this.plugin.getEconomyService();
      double mainBal = eco == null ? 0.0 : eco.balance(player);
      MenuHolder holder = this.createFramedMenu(45, "&8&l🏦 &a" + acc.name + " &8(#" + slotNumber + ")");

      // Top Center (Slot 4): Account Info
      this.put(holder, 4, this.makeItem(acc.icon, "&a&l" + acc.name + " &8(#" + slotNumber + ")", List.of(
         "&8&m------------------------",
         "&7Konto-Stand: &a&l" + this.formatMoney(acc.balance),
         "&7Hauptkonto: &e" + this.formatMoney(mainBal),
         "&8&m------------------------"
      ), true), null);

      // Centered Row 3 (Slots 20, 21, 22, 23, 24)
      this.put(holder, 20, this.makeItem(Material.LIME_DYE, "&a&lEinzahlen", List.of(
         "&7Vom Hauptkonto auf dieses Konto",
         "&7einzahlen (Schnellbeträge & Eigener Betrag).",
         "",
         "&a▸ Klick zum Einzahlen"
      ), false), (p, click) -> this.openAmountPickerGui(p, AmountMode.SUB_DEPOSIT, slotNumber, 0));

      this.put(holder, 21, this.makeItem(Material.RED_DYE, "&c&lAuszahlen", List.of(
         "&7Von diesem Konto zurück auf dein",
         "&7Hauptkonto auszahlen.",
         "",
         "&c▸ Klick zum Auszahlen"
      ), false), (p, click) -> this.openAmountPickerGui(p, AmountMode.SUB_WITHDRAW, slotNumber, 0));

      boolean hasOther = bank.subAccounts.size() > 1;
      this.put(holder, 22, this.makeItem(Material.ENDER_CHEST, "&b&lUmbuchen", List.of(
         "&7Geld direkt auf ein anderes deiner",
         "&7Unterkonten verschieben.",
         "",
         hasOther ? "&b▸ Klick zum Umbuchen" : "&8(Benötigt mind. 2 Unterkonten)"
      ), false), hasOther ? (p, click) -> this.openTransferTargetGui(p, slotNumber) : null);

      this.put(holder, 23, this.makeItem(Material.NAME_TAG, "&e&lUmbenennen", List.of(
         "&7Aktueller Name: &f" + acc.name,
         "&7Ändere den Namen per Chat-Eingabe.",
         "",
         "&e▸ Klick zum Umbenennen"
      ), false), (p, click) -> this.startRenamePrompt(p, slotNumber));

      this.put(holder, 24, this.makeItem(Material.PAINTING, "&d&lIcon ändern", List.of(
         "&7Wähle ein neues Symbol für dieses Konto.",
         "",
         "&d▸ Klick zur Auswahl"
      ), false), (p, click) -> this.openIconPickerGui(p, slotNumber));

      // Row 4 Center (Slot 31): Transaction History
      List<String> histLore = new ArrayList<>();
      histLore.add("&8&m----------------------------");
      if (acc.history.isEmpty()) {
         histLore.add("&7Noch keine Transaktionen vorhanden.");
      } else {
         List<String> rev = new ArrayList<>(acc.history);
         Collections.reverse(rev);
         for (int i = 0; i < Math.min(10, rev.size()); i++) {
            histLore.add("&8• " + rev.get(i));
         }
      }
      this.put(holder, 31, this.makeItem(Material.PAPER, "&f&lKonto-Verlauf", histLore, false), null);

      // Row 5 Center (Slot 40): Back
      this.put(holder, 40, this.makeItem(Material.ARROW, "&7« Zurück zur Bank", List.of(), false),
         (p, click) -> this.openMainBankGui(p));

      player.openInventory(holder.inventory);
   }

   private void openTransferTargetGui(Player player, int fromSlot) {
      PlayerBank bank = this.playerBanks.get(player.getUniqueId());
      if (bank == null) {
         this.openMainBankGui(player);
         return;
      }
      MenuHolder holder = this.createFramedMenu(27, "&8&l⇄ Zielkonto wählen");
      int[] slots = {11, 13, 15};
      int idx = 0;
      for (SubAccount target : bank.subAccounts.values()) {
         if (target.slotNumber == fromSlot || idx >= slots.length) {
            continue;
         }
         int targetSlot = target.slotNumber;
         this.put(holder, slots[idx++], this.makeItem(target.icon, "&a&l" + target.name + " &8(#" + targetSlot + ")", List.of(
            "&7Aktueller Stand: &e" + this.formatMoney(target.balance),
            "",
            "&b▸ Klick zum Umbuchen hierhin"
         ), false), (p, click) -> this.openAmountPickerGui(p, AmountMode.SUB_TRANSFER, fromSlot, targetSlot));
      }
      this.put(holder, 22, this.makeItem(Material.ARROW, "&7« Zurück", List.of(), false),
         (p, click) -> this.openSubAccountGui(p, fromSlot));
      player.openInventory(holder.inventory);
   }

   private void openIconPickerGui(Player player, int slotNumber) {
      MenuHolder holder = this.createFramedMenu(27, "&8&l🎨 Konto-Icon wählen");
      int[] slots = {9, 10, 11, 12, 13, 14, 15, 16, 17};
      for (int i = 0; i < ICON_CHOICES.size() && i < slots.length; i++) {
         Material mat = ICON_CHOICES.get(i);
         this.put(holder, slots[i], this.makeItem(mat, "&a" + mat.name().replace('_', ' '), List.of("&7Klick zum Auswählen"), false), (p, click) -> {
            synchronized (this) {
               PlayerBank b = this.playerBanks.get(p.getUniqueId());
               SubAccount a = b == null ? null : b.subAccounts.get(slotNumber);
               if (a != null) {
                  a.icon = mat;
                  this.saveDataNow();
                  p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.3f);
                  this.sendPath(p, "messages.icon-changed", "&aKonto-Icon wurde aktualisiert.");
               }
            }
            this.openSubAccountGui(p, slotNumber);
         });
      }
      this.put(holder, 22, this.makeItem(Material.ARROW, "&7« Zurück", List.of(), false),
         (p, click) -> this.openSubAccountGui(p, slotNumber));
      player.openInventory(holder.inventory);
   }

   /**
    * Öffnet das mittig zentrierte Clan-Konto GUI (/clan konto & Icon im /clan-Menü).
    */
   public void openClanKontoGui(Player player) {
      if (!this.isClanKontoEnabled()) {
         this.sendPath(player, "messages.clan-konto-disabled", "&cDas Clan-Konto ist derzeit deaktiviert.");
         return;
      }
      ClanContext ctx = this.resolveClanContext(player);
      if (ctx == null) {
         this.sendPath(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
         return;
      }

      EconomyService eco = this.plugin.getEconomyService();
      double mainBal = eco == null ? 0.0 : eco.balance(player);
      ClanBank bank = this.clanBanks.computeIfAbsent(ctx.clanKey, k -> new ClanBank());
      MenuHolder holder = this.createFramedMenu(45, "&8&l🏰 &6&lCLAN-KONTO: &e" + ctx.clanName);

      // Top Center (Slot 4): Clan Account Overview
      this.put(holder, 4, this.makeItem(Material.GOLD_BLOCK, "&6&lClan-Konto &8(" + ctx.clanName + ")", List.of(
         "&8&m----------------------------",
         "&7Clan-Guthaben: &e&l" + this.formatMoney(bank.balance),
         "&7Dein Hauptkonto: &f" + this.formatMoney(mainBal),
         "&8&m----------------------------",
         "&7Deine Clan-Rolle: &f" + ctx.roleName,
         "&7Auszahlen erlaubt: " + (ctx.canWithdraw ? "&aJa" : "&cNein &8(Clan-Rollenrecht)")
      ), true), null);

      // Centered Row 3 (Slots 20, 22, 24)
      boolean canDeposit = this.config.getBoolean("clan-konto.members-can-deposit", true) || ctx.canWithdraw;
      this.put(holder, 20, this.makeItem(Material.LIME_CONCRETE, "&a&lIn Clan-Kasse einzahlen", List.of(
         "&7Zahle Geld von deinem Hauptkonto",
         "&7in die gemeinsame Clan-Kasse ein.",
         "",
         canDeposit ? "&a▸ Klick zum Einzahlen" : "&cKein Recht zum Einzahlen"
      ), false), canDeposit ? (p, click) -> this.openAmountPickerGui(p, AmountMode.CLAN_DEPOSIT, 0, 0) : null);

      List<String> histLore = new ArrayList<>();
      histLore.add("&8&m----------------------------");
      if (bank.history.isEmpty()) {
         histLore.add("&7Noch keine Clan-Buchungen vorhanden.");
      } else {
         List<String> rev = new ArrayList<>(bank.history);
         Collections.reverse(rev);
         for (int i = 0; i < Math.min(12, rev.size()); i++) {
            histLore.add("&8• " + rev.get(i));
         }
      }
      this.put(holder, 22, this.makeItem(Material.PAPER, "&f&lClan-Konto Verlauf", histLore, false), null);

      this.put(holder, 24, this.makeItem(Material.RED_CONCRETE, "&c&lAus Clan-Kasse auszahlen", List.of(
         "&7Hebe Geld aus der Clan-Kasse",
         "&7auf dein Hauptkonto ab.",
         "",
         ctx.canWithdraw ? "&c▸ Klick zum Auszahlen" : "&cNur Rollen mit &e'Clan-Konto auszahlen'"
      ), false), ctx.canWithdraw ? (p, click) -> this.openAmountPickerGui(p, AmountMode.CLAN_WITHDRAW, 0, 0) : (p, click) -> {
         p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 0.9f);
         this.sendPath(p, "messages.no-clan-withdraw-permission",
            "&cDeine Clan-Rolle hat kein Recht zum Auszahlen aus dem Clan-Konto (&e'Clan-Konto auszahlen'&c).");
      });

      // Row 5 Centered Navigation (39, 40, 41)
      this.put(holder, 39, this.makeItem(Material.BOOK, "&e« Zum Clan-Menü", List.of("&7Öffnet /clan"), false), (p, click) -> {
         ClanFeature cf = this.plugin.getClanFeature();
         if (cf != null && cf.isEnabled()) {
            cf.openMainMenu(p);
         } else {
            p.closeInventory();
         }
      });
      this.put(holder, 40, this.makeItem(Material.BARRIER, "&c&lSchließen", List.of(), false), (p, click) -> p.closeInventory());
      this.put(holder, 41, this.makeItem(Material.GOLD_INGOT, "&aDeine Konten »", List.of("&7Öffnet /konto"), false),
         (p, click) -> this.openMainBankGui(p));

      player.openInventory(holder.inventory);
   }

   private enum AmountMode {
      SUB_DEPOSIT, SUB_WITHDRAW, SUB_TRANSFER, CLAN_DEPOSIT, CLAN_WITHDRAW
   }

   private void openAmountPickerGui(Player player, AmountMode mode, int slotA, int slotB) {
      double available = this.availableSourceBalance(player, mode, slotA);
      String title = switch (mode) {
         case SUB_DEPOSIT -> "&8&l➕ Betrag einzahlen";
         case SUB_WITHDRAW -> "&8&l➖ Betrag auszahlen";
         case SUB_TRANSFER -> "&8&l⇄ Betrag umbuchen";
         case CLAN_DEPOSIT -> "&8&l➕ In Clan-Kasse einzahlen";
         case CLAN_WITHDRAW -> "&8&l➖ Aus Clan-Kasse auszahlen";
      };

      MenuHolder holder = this.createFramedMenu(36, title);
      this.put(holder, 4, this.makeItem(Material.GOLD_INGOT, "&eVerfügbar: &f&l" + this.formatMoney(available), List.of(
         "&7Wähle einen Schnellbetrag oder",
         "&7klicke auf &eEigener Betrag&7."
      ), false), null);

      double[] presets = {100.0, 1000.0, 10000.0};
      int[] presetSlots = {10, 11, 12};
      for (int i = 0; i < presets.length; i++) {
         double amt = presets[i];
         this.put(holder, presetSlots[i], this.makeItem(Material.GOLD_NUGGET, "&e&l" + this.formatMoney(amt), List.of(
            "&7Klick für sofortige Buchung."
         ), false), (p, click) -> this.executeAmountAction(p, mode, slotA, slotB, amt));
      }

      double half = round2(available / 2.0);
      this.put(holder, 14, this.makeItem(Material.GOLD_INGOT, "&a&l50% &8(" + this.formatMoney(half) + ")", List.of(
         "&7Die Hälfte des verfügbaren Betrags."
      ), false), (p, click) -> this.executeAmountAction(p, mode, slotA, slotB, half));

      this.put(holder, 15, this.makeItem(Material.GOLD_BLOCK, "&6&lAlles &8(" + this.formatMoney(available) + ")", List.of(
         "&7Gesamtes verfügbares Guthaben."
      ), true), (p, click) -> this.executeAmountAction(p, mode, slotA, slotB, available));

      this.put(holder, 16, this.makeItem(Material.OAK_SIGN, "&b&lEigener Betrag", List.of(
         "&7Schreibe einen beliebigen Betrag",
         "&7in den Chat (z. B. &f2500&7, &f5k&7, &f1.5m&7)."
      ), false), (p, click) -> {
         p.closeInventory();
         this.activePrompts.put(p.getUniqueId(), new ChatPrompt(PromptKind.AMOUNT, mode, slotA, slotB, System.currentTimeMillis() + 45000L));
         this.sendPath(p, "messages.prompt-amount", "&aSchreibe den gewünschten Betrag in den Chat &7(z. B. &f500&7, &f10k&7, &f1.5m &7oder &cabbrechen&7).");
      });

      this.put(holder, 31, this.makeItem(Material.ARROW, "&7« Zurück", List.of(), false), (p, click) -> {
         if (mode == AmountMode.CLAN_DEPOSIT || mode == AmountMode.CLAN_WITHDRAW) {
            this.openClanKontoGui(p);
         } else {
            this.openSubAccountGui(p, slotA);
         }
      });

      player.openInventory(holder.inventory);
   }

   private double availableSourceBalance(Player player, AmountMode mode, int slotA) {
      EconomyService eco = this.plugin.getEconomyService();
      return switch (mode) {
         case SUB_DEPOSIT, CLAN_DEPOSIT -> eco == null ? 0.0 : round2(Math.max(0.0, eco.balance(player)));
         case SUB_WITHDRAW, SUB_TRANSFER -> {
            PlayerBank b = this.playerBanks.get(player.getUniqueId());
            SubAccount a = b == null ? null : b.subAccounts.get(slotA);
            yield a == null ? 0.0 : round2(Math.max(0.0, a.balance));
         }
         case CLAN_WITHDRAW -> {
            ClanContext ctx = this.resolveClanContext(player);
            yield ctx == null ? 0.0 : this.getClanBalance(ctx.clanKey);
         }
      };
   }

   private void executeAmountAction(Player player, AmountMode mode, int slotA, int slotB, double amount) {
      switch (mode) {
         case SUB_DEPOSIT -> {
            this.depositToSubAccount(player, slotA, amount);
            this.openSubAccountGui(player, slotA);
         }
         case SUB_WITHDRAW -> {
            this.withdrawFromSubAccount(player, slotA, amount);
            this.openSubAccountGui(player, slotA);
         }
         case SUB_TRANSFER -> {
            this.transferBetweenSubAccounts(player, slotA, slotB, amount);
            this.openSubAccountGui(player, slotA);
         }
         case CLAN_DEPOSIT -> {
            this.depositToClanKonto(player, amount);
            this.openClanKontoGui(player);
         }
         case CLAN_WITHDRAW -> {
            this.withdrawFromClanKonto(player, amount);
            this.openClanKontoGui(player);
         }
      }
   }

   private void startRenamePrompt(Player player, int slotNumber) {
      player.closeInventory();
      this.activePrompts.put(player.getUniqueId(), new ChatPrompt(PromptKind.RENAME, null, slotNumber, 0, System.currentTimeMillis() + 45000L));
      this.sendPath(player, "messages.prompt-rename", "&aSchreibe den neuen Kontonamen in den Chat &7(max. 24 Zeichen oder &cabbrechen&7).");
   }

   // -------------------------------------------------------------------------
   // Inventory & Chat Event Listeners
   // -------------------------------------------------------------------------

   @EventHandler(priority = EventPriority.HIGH)
   public void onInventoryClick(InventoryClickEvent event) {
      if (!(event.getInventory().getHolder() instanceof MenuHolder holder)) {
         return;
      }
      event.setCancelled(true);
      if (!(event.getWhoClicked() instanceof Player player)) {
         return;
      }
      if (event.getRawSlot() < 0 || event.getRawSlot() >= holder.inventory.getSize()) {
         return;
      }
      MenuAction action = holder.actions.get(event.getRawSlot());
      if (action != null) {
         action.run(player, event.getClick());
      }
   }

   @EventHandler(priority = EventPriority.HIGH)
   public void onInventoryDrag(InventoryDragEvent event) {
      if (event.getInventory().getHolder() instanceof MenuHolder) {
         event.setCancelled(true);
      }
   }

   @SuppressWarnings("deprecation")
   @EventHandler(priority = EventPriority.LOWEST)
   public void onChatPrompt(AsyncPlayerChatEvent event) {
      Player player = event.getPlayer();
      ChatPrompt prompt = this.activePrompts.get(player.getUniqueId());
      if (prompt == null) {
         return;
      }
      if (System.currentTimeMillis() > prompt.expiresAt) {
         this.activePrompts.remove(player.getUniqueId());
         return;
      }
      event.setCancelled(true);
      this.activePrompts.remove(player.getUniqueId());
      String raw = event.getMessage() == null ? "" : event.getMessage().trim();

      Bukkit.getScheduler().runTask(this.plugin, () -> {
         if (raw.equalsIgnoreCase("abbrechen") || raw.equalsIgnoreCase("cancel")) {
            this.sendPath(player, "messages.prompt-cancelled", "&7Eingabe abgebrochen.");
            if (prompt.mode == AmountMode.CLAN_DEPOSIT || prompt.mode == AmountMode.CLAN_WITHDRAW) {
               this.openClanKontoGui(player);
            } else {
               this.openSubAccountGui(player, prompt.slotA);
            }
            return;
         }

         if (prompt.kind == PromptKind.RENAME) {
            String clean = raw.replaceAll("[§&][0-9a-fk-orA-FK-OR]", "").trim();
            if (clean.isEmpty() || clean.length() > 24) {
               this.send(player, "&cDer Kontoname muss zwischen 1 und 24 Zeichen lang sein.");
               this.openSubAccountGui(player, prompt.slotA);
               return;
            }
            synchronized (this) {
               PlayerBank b = this.playerBanks.get(player.getUniqueId());
               SubAccount a = b == null ? null : b.subAccounts.get(prompt.slotA);
               if (a != null) {
                  a.name = clean;
                  this.saveDataNow();
                  this.send(player, this.formattedText("messages.renamed", "&aKonto wurde in &f%name% &aumbenannt.", "%name%", clean));
               }
            }
            this.openSubAccountGui(player, prompt.slotA);
            return;
         }

         // PromptKind.AMOUNT
         double amount;
         try {
            amount = CompactAmountParser.parse(raw).doubleValue();
         } catch (Exception ex) {
            this.sendPath(player, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an (z. B. 500, 2.5k, 1m).");
            this.openAmountPickerGui(player, prompt.mode, prompt.slotA, prompt.slotB);
            return;
         }
         this.executeAmountAction(player, prompt.mode, prompt.slotA, prompt.slotB, amount);
      });
   }

   @EventHandler
   public void onQuit(PlayerQuitEvent event) {
      this.activePrompts.remove(event.getPlayer().getUniqueId());
   }

   // -------------------------------------------------------------------------
   // Commands (/konto, /bank, /konten)
   // -------------------------------------------------------------------------

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Konto-System ist derzeit deaktiviert.");
         return true;
      }

      if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
         if (!PermissionUtil.hasSystemPermission(this.plugin, sender, ADMIN_PERMISSION)) {
            this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
            return true;
         }
         this.reloadFeature();
         this.sendPath(sender, "messages.reloaded", "&aKonto-Konfiguration wurde neu geladen.");
         return true;
      }

      if (!(sender instanceof Player player)) {
         this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
         return true;
      }

      if (!this.hasUsePermission(player)) {
         this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return true;
      }

      if (args.length == 0) {
         this.openMainBankGui(player);
         return true;
      }

      String sub = args[0].toLowerCase(Locale.ROOT);
      switch (sub) {
         case "clan" -> {
            String[] clanSub = args.length > 1 ? java.util.Arrays.copyOfRange(args, 1, args.length) : new String[0];
            this.handleClanKontoSubcommand(player, clanSub);
         }
         case "info" -> this.sendKontoSummary(player);
         case "einzahlen", "deposit" -> this.handleDirectSubTransaction(player, args, true);
         case "auszahlen", "withdraw" -> this.handleDirectSubTransaction(player, args, false);
         default -> this.openMainBankGui(player);
      }
      return true;
   }

   public void handleClanKontoSubcommand(Player player, String[] subArgs) {
      if (!this.isClanKontoEnabled()) {
         this.sendPath(player, "messages.clan-konto-disabled", "&cDas Clan-Konto ist derzeit deaktiviert.");
         return;
      }
      if (subArgs == null || subArgs.length == 0) {
         this.openClanKontoGui(player);
         return;
      }
      String action = subArgs[0].toLowerCase(Locale.ROOT);
      switch (action) {
         case "info" -> {
            ClanContext ctx = this.resolveClanContext(player);
            if (ctx == null) {
               this.sendPath(player, "messages.not-in-clan", "&cDu bist in keinem Clan.");
               return;
            }
            this.send(player, "&6&lClan-Konto (" + ctx.clanName + "): &e&l" + this.formatMoney(this.getClanBalance(ctx.clanKey))
               + " &8│ &7Auszahlen: " + (ctx.canWithdraw ? "&aErlaubt" : "&cNicht erlaubt"));
         }
         case "einzahlen", "deposit" -> {
            if (subArgs.length < 2) {
               this.send(player, "&7Verwendung: &f/clan konto einzahlen <Betrag>");
               return;
            }
            double amt = this.parseAmountOrZero(subArgs[1]);
            if (amt <= 0.0) {
               this.sendPath(player, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an (z. B. 500, 2.5k, 1m).");
               return;
            }
            this.depositToClanKonto(player, amt);
         }
         case "auszahlen", "withdraw" -> {
            if (subArgs.length < 2) {
               this.send(player, "&7Verwendung: &f/clan konto auszahlen <Betrag>");
               return;
            }
            double amt = this.parseAmountOrZero(subArgs[1]);
            if (amt <= 0.0) {
               this.sendPath(player, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an (z. B. 500, 2.5k, 1m).");
               return;
            }
            this.withdrawFromClanKonto(player, amt);
         }
         default -> this.openClanKontoGui(player);
      }
   }

   private void sendKontoSummary(Player player) {
      EconomyService eco = this.plugin.getEconomyService();
      double mainBal = eco == null ? 0.0 : eco.balance(player);
      double subTotal = this.getSubAccountsTotal(player.getUniqueId());
      this.send(player, "&6&lDeine Bank-Übersicht:");
      this.send(player, "&7• Hauptkonto: &e&l" + this.formatMoney(mainBal));
      PlayerBank bank = this.playerBanks.get(player.getUniqueId());
      if (bank != null) {
         for (SubAccount acc : bank.subAccounts.values()) {
            this.send(player, "&7• #" + acc.slotNumber + " " + acc.name + ": &a&l" + this.formatMoney(acc.balance));
         }
      }
      this.send(player, "&7• Gesamtvermögen: &6&l" + this.formatMoney(round2(mainBal + subTotal)));
   }

   private void handleDirectSubTransaction(Player player, String[] args, boolean deposit) {
      String cmdLabel = deposit ? "einzahlen" : "auszahlen";
      if (args.length < 3) {
         this.send(player, "&7Verwendung: &f/konto " + cmdLabel + " <Konto-Nr 2-" + (1 + this.getMaxExtraAccounts()) + "> <Betrag>");
         return;
      }
      int slot;
      try {
         slot = Integer.parseInt(args[1]);
      } catch (NumberFormatException ex) {
         this.send(player, "&cUngültige Konto-Nummer. Nutze 2 bis " + (1 + this.getMaxExtraAccounts()) + ".");
         return;
      }
      PlayerBank bank = this.playerBanks.get(player.getUniqueId());
      if (bank == null || !bank.subAccounts.containsKey(slot)) {
         this.send(player, "&cKonto #" + slot + " ist noch nicht freigeschaltet. Öffne &e/konto &czum Freischalten.");
         return;
      }
      double amt = this.parseAmountOrZero(args[2]);
      if (amt <= 0.0) {
         this.sendPath(player, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an (z. B. 500, 2.5k, 1m).");
         return;
      }
      if (deposit) {
         this.depositToSubAccount(player, slot, amt);
      } else {
         this.withdrawFromSubAccount(player, slot, amt);
      }
   }

   private double parseAmountOrZero(String raw) {
      try {
         return CompactAmountParser.parse(raw).doubleValue();
      } catch (Exception ex) {
         return 0.0;
      }
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      boolean isAdmin = PermissionUtil.hasSystemPermission(this.plugin, sender, ADMIN_PERMISSION);
      List<String> unlockedSlots = new ArrayList<>();
      if (sender instanceof Player player) {
         PlayerBank bank = this.playerBanks.get(player.getUniqueId());
         if (bank != null) {
            for (Integer slot : bank.subAccounts.keySet()) {
               unlockedSlots.add(Integer.toString(slot));
            }
         }
      }
      if (unlockedSlots.isEmpty()) {
         for (int i = 2; i <= 1 + this.getMaxExtraAccounts(); i++) {
            unlockedSlots.add(Integer.toString(i));
         }
      }
      return completeKontoArgs(args, isAdmin, unlockedSlots);
   }

   /** Reine, testbare Tab-Complete-Logik für /konto (/bank, /konten). */
   static List<String> completeKontoArgs(String[] args, boolean isAdmin, List<String> slotSuggestions) {
      if (args == null || args.length == 0) {
         return List.of("clan", "info", "einzahlen", "auszahlen");
      }
      if (args.length == 1) {
         List<String> opts = new ArrayList<>(List.of("clan", "info", "einzahlen", "auszahlen"));
         if (isAdmin) {
            opts.add("reload");
         }
         return filterPrefixKonto(opts, args[0]);
      }
      String first = args[0].toLowerCase(Locale.ROOT);
      if (args.length == 2) {
         if (first.equals("clan")) {
            return filterPrefixKonto(List.of("einzahlen", "auszahlen", "info"), args[1]);
         }
         if (first.equals("einzahlen") || first.equals("deposit") || first.equals("auszahlen") || first.equals("withdraw")) {
            return filterPrefixKonto(slotSuggestions == null ? List.of("2", "3", "4") : slotSuggestions, args[1]);
         }
      }
      if (args.length == 3) {
         if (first.equals("einzahlen") || first.equals("deposit") || first.equals("auszahlen") || first.equals("withdraw")) {
            return filterPrefixKonto(List.of("100", "1000", "10000", "1k", "10k", "100k"), args[2]);
         }
         if (first.equals("clan") && (args[1].equalsIgnoreCase("einzahlen") || args[1].equalsIgnoreCase("auszahlen"))) {
            return filterPrefixKonto(List.of("100", "1000", "10000", "1k", "10k", "100k"), args[2]);
         }
      }
      return List.of();
   }

   private static List<String> filterPrefixKonto(List<String> options, String prefix) {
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
   // Clan Bridge Helper
   // -------------------------------------------------------------------------

   private record ClanContext(String clanKey, String clanName, String roleName, boolean canWithdraw) {
   }

   private ClanContext resolveClanContext(Player player) {
      ClanFeature clanFeature = this.plugin.getClanFeature();
      if (clanFeature == null || !clanFeature.isEnabled()) {
         return null;
      }
      Snapshot snap = clanFeature.snapshot();
      if (snap == null) {
         return null;
      }
      MemberData me = snap.members.get(player.getUniqueId());
      if (me == null) {
         return null;
      }
      ClanData clan = snap.clans.get(me.clanKey);
      if (clan == null) {
         return null;
      }
      String roleName = snap.role(me.clanKey, me.roleKey).name;
      boolean canWithdraw = ClanModel.OWNER.equals(me.roleKey) || snap.can(me, "konto_withdraw");
      return new ClanContext(clan.key.toLowerCase(Locale.ROOT), clan.name, roleName, canWithdraw);
   }

   // -------------------------------------------------------------------------
   // Persistence (features/konto/data.yml)
   // -------------------------------------------------------------------------

   private synchronized void loadData() {
      this.playerBanks.clear();
      this.clanBanks.clear();
      if (!this.dataFile.isFile()) {
         return;
      }
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(this.dataFile);

      ConfigurationSection pSec = yaml.getConfigurationSection("players");
      if (pSec != null) {
         for (String uuidStr : pSec.getKeys(false)) {
            try {
               UUID uuid = UUID.fromString(uuidStr);
               ConfigurationSection accSec = pSec.getConfigurationSection(uuidStr + ".accounts");
               if (accSec == null) {
                  continue;
               }
               PlayerBank bank = new PlayerBank();
               for (String slotKey : accSec.getKeys(false)) {
                  try {
                     int slotNum = Integer.parseInt(slotKey);
                     ConfigurationSection item = accSec.getConfigurationSection(slotKey);
                     if (item == null) {
                        continue;
                     }
                     String name = item.getString("name", "Konto #" + slotNum);
                     Material icon = Material.matchMaterial(item.getString("icon", "EMERALD"));
                     if (icon == null || !icon.isItem()) {
                        icon = Material.EMERALD;
                     }
                     double bal = round2(Math.max(0.0, item.getDouble("balance", 0.0)));
                     SubAccount sub = new SubAccount(slotNum, name, icon, bal);
                     sub.history.addAll(item.getStringList("history"));
                     bank.subAccounts.put(slotNum, sub);
                  } catch (NumberFormatException ignored) {
                  }
               }
               this.playerBanks.put(uuid, bank);
            } catch (IllegalArgumentException ignored) {
            }
         }
      }

      ConfigurationSection cSec = yaml.getConfigurationSection("clans");
      if (cSec != null) {
         for (String clanKey : cSec.getKeys(false)) {
            ConfigurationSection item = cSec.getConfigurationSection(clanKey);
            if (item == null) {
               continue;
            }
            ClanBank cb = new ClanBank();
            cb.balance = round2(Math.max(0.0, item.getDouble("balance", 0.0)));
            cb.history.addAll(item.getStringList("history"));
            this.clanBanks.put(clanKey.toLowerCase(Locale.ROOT), cb);
         }
      }
   }

   private synchronized void saveDataNow() {
      YamlConfiguration yaml = new YamlConfiguration();
      for (Map.Entry<UUID, PlayerBank> entry : this.playerBanks.entrySet()) {
         String base = "players." + entry.getKey() + ".accounts";
         for (SubAccount sub : entry.getValue().subAccounts.values()) {
            String p = base + "." + sub.slotNumber;
            yaml.set(p + ".name", sub.name);
            yaml.set(p + ".icon", sub.icon.name());
            yaml.set(p + ".balance", round2(sub.balance));
            yaml.set(p + ".history", new ArrayList<>(sub.history));
         }
      }
      for (Map.Entry<String, ClanBank> entry : this.clanBanks.entrySet()) {
         String p = "clans." + entry.getKey();
         yaml.set(p + ".balance", round2(entry.getValue().balance));
         yaml.set(p + ".history", new ArrayList<>(entry.getValue().history));
      }
      try {
         File parent = this.dataFile.getParentFile();
         if (parent != null && !parent.exists()) {
            parent.mkdirs();
         }
         yaml.save(this.dataFile);
      } catch (IOException ex) {
         this.plugin.getLogger().severe("[Konto] Daten konnten nicht gespeichert werden: " + ex.getMessage());
      }
   }

   // -------------------------------------------------------------------------
   // GUI & Utility Helpers
   // -------------------------------------------------------------------------

   private boolean hasUsePermission(Player player) {
      if (player.isPermissionSet(USE_PERMISSION)) {
         return player.hasPermission(USE_PERMISSION);
      }
      return true;
   }

   private int maxHistory() {
      return Math.max(3, Math.min(30, this.config.getInt("accounts.max-history-entries", 12)));
   }

   private int maxClanHistory() {
      return Math.max(3, Math.min(30, this.config.getInt("clan-konto.max-history-entries", 15)));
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

   private String colorize(String value) {
      return color(value);
   }

   private String historyLine(String text) {
      return "&8[" + LocalDateTime.now().format(HISTORY_TIME) + "] " + text;
   }

   public static double round2(double value) {
      if (!Double.isFinite(value)) {
         return 0.0;
      }
      return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
   }

   @SuppressWarnings("deprecation")
   private MenuHolder createFramedMenu(int size, String title) {
      MenuHolder holder = new MenuHolder();
      Inventory inv = Bukkit.createInventory(holder, size, this.colorize(title));
      holder.inventory = inv;
      ItemStack border = this.makeItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of(), false);
      ItemStack inner = this.makeItem(Material.GRAY_STAINED_GLASS_PANE, " ", List.of(), false);
      int rows = size / 9;
      for (int slot = 0; slot < size; slot++) {
         int row = slot / 9;
         int col = slot % 9;
         boolean edge = row == 0 || row == rows - 1 || col == 0 || col == 8;
         inv.setItem(slot, edge ? border : inner);
      }
      return holder;
   }

   private void put(MenuHolder holder, int slot, ItemStack stack, MenuAction action) {
      holder.inventory.setItem(slot, stack);
      if (action != null) {
         holder.actions.put(slot, action);
      } else {
         holder.actions.remove(slot);
      }
   }

   @SuppressWarnings("deprecation")
   private ItemStack makeItem(Material mat, String name, List<String> lore, boolean glow) {
      ItemStack stack = new ItemStack(mat == null || !mat.isItem() ? Material.PAPER : mat);
      ItemMeta meta = stack.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(this.colorize(name));
         if (lore != null && !lore.isEmpty()) {
            List<String> colored = new ArrayList<>(lore.size());
            for (String line : lore) {
               colored.add(this.colorize(line));
            }
            meta.setLore(colored);
         }
         if (glow) {
            meta.addEnchant(Enchantment.UNBREAKING, 1, true);
         }
         meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES);
         stack.setItemMeta(meta);
      }
      return stack;
   }

   @SuppressWarnings("deprecation")
   private ItemStack playerHead(Player player, String name, List<String> lore) {
      ItemStack stack = this.makeItem(Material.PLAYER_HEAD, name, lore, false);
      ItemMeta meta = stack.getItemMeta();
      if (meta instanceof SkullMeta skull) {
         skull.setPlayerProfile(player.getPlayerProfile());
         stack.setItemMeta(skull);
      }
      return stack;
   }

   @FunctionalInterface
   private interface MenuAction {
      void run(Player player, ClickType click);
   }

   static final class MenuHolder implements InventoryHolder {
      final Map<Integer, MenuAction> actions = new HashMap<>();
      Inventory inventory;

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private enum PromptKind { AMOUNT, RENAME }

   private record ChatPrompt(PromptKind kind, AmountMode mode, int slotA, int slotB, long expiresAt) {
   }

   static final class PlayerBank {
      final Map<Integer, SubAccount> subAccounts = new LinkedHashMap<>();
   }

   static final class SubAccount {
      final int slotNumber;
      String name;
      Material icon;
      double balance;
      final List<String> history = new ArrayList<>();

      SubAccount(int slotNumber, String name, Material icon, double balance) {
         this.slotNumber = slotNumber;
         this.name = name;
         this.icon = icon;
         this.balance = balance;
      }

      void addHistory(String line, int maxEntries) {
         this.history.add(line);
         while (this.history.size() > maxEntries) {
            this.history.remove(0);
         }
      }
   }

   static final class ClanBank {
      double balance;
      final List<String> history = new ArrayList<>();

      void addHistory(String line, int maxEntries) {
         this.history.add(line);
         while (this.history.size() > maxEntries) {
            this.history.remove(0);
         }
      }
   }
}
