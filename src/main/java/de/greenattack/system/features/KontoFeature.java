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
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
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
import org.bukkit.scheduler.BukkitTask;

/**
 * Konto & Clan-Konto Bank-System:
 * - Alle Konten (inkl. Konto #1) sind vom normalen Bargeld (Economy & Tab) getrennt.
 * - Konto #1 ist für jeden Spieler immer kostenlos freigeschaltet, umbenennbar & mit beliebig vielen Spielern teilbar.
 * - Bis zu 3 weitere Konten (Konto #2-#4) können per Geld ODER Kristalle freigeschaltet werden.
 * - Vollständig zentriertes Premium-GUI (Einzahlen, Auszahlen, Umbuchen, Umbenennen, alle Minecraft-Items als Icon, Mitglieder add/remove, Geteilte Konten, paginierter Verlauf).
 * - Direkte Clan-Konto Integration (/clan konto + Icon im /clan-GUI) mit Clan-Rollenrecht 'konto_withdraw'.
 */
public final class KontoFeature extends FeatureModule implements Listener, CommandExecutor, TabCompleter {

   public static final String USE_PERMISSION = "system.konto.use";
   public static final String ADMIN_PERMISSION = "system.konto.admin";
   public static final int MAX_EXTRA_SLOTS_CAP = 3;

   static final DateTimeFormatter HISTORY_TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy | HH:mm");
   private static volatile List<Material> cachedAllIcons;

   static List<Material> allSelectableIcons() {
      List<Material> existing = cachedAllIcons;
      if (existing != null) {
         return existing;
      }
      List<Material> list = new ArrayList<>();
      for (Material mat : Material.values()) {
         if (mat != null && mat.isItem() && !mat.isAir() && !mat.isLegacy()) {
            list.add(mat);
         }
      }
      list.sort(java.util.Comparator.comparing(Enum::name));
      List<Material> immutable = List.copyOf(list);
      cachedAllIcons = immutable;
      return immutable;
   }

   private final File dataFile = this.featureFile("data.yml");
   private final Map<UUID, PlayerBank> playerBanks = new ConcurrentHashMap<>();
   private final Map<String, ClanBank> clanBanks = new ConcurrentHashMap<>();
   private final Map<UUID, ChatPrompt> activePrompts = new ConcurrentHashMap<>();
   private final ExecutorService dbExecutor = Executors.newSingleThreadExecutor(task -> {
      Thread t = new Thread(task, "GreenAttack-Konto-DB");
      t.setDaemon(true);
      return t;
   });
   private volatile ClanStorage.DbSettings clanDbSettings;
   private volatile long lastMpbSyncMs = 0L;
   private volatile long lastClanSyncMs = 0L;
   private BukkitTask periodicSyncTask;

   public KontoFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "konto");
      ConfigDefaults.merge(plugin, this.config, "features/konto/config.yml");
      this.loadData();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      this.bindExternalDatabases();
      this.periodicSyncTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::pollRemoteDatabases, 160L, 160L);
   }

   public void reloadFeature() {
      this.reload();
      ConfigDefaults.merge(this.plugin, this.config, "features/konto/config.yml");
      this.bindExternalDatabases();
   }

   public void shutdown() {
      this.activePrompts.clear();
      if (this.periodicSyncTask != null) {
         this.periodicSyncTask.cancel();
         this.periodicSyncTask = null;
      }
      this.dbExecutor.shutdown();
      try {
         if (!this.dbExecutor.awaitTermination(5L, TimeUnit.SECONDS)) {
            this.dbExecutor.shutdownNow();
         }
      } catch (InterruptedException ex) {
         Thread.currentThread().interrupt();
         this.dbExecutor.shutdownNow();
      }
      this.saveDataNow();
   }

   private void bindExternalDatabases() {
      ClanFeature cf = this.plugin.getClanFeature();
      if (cf != null) {
         this.configureClanDatabase(cf.getDatabaseSettings());
      }
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (mpb != null && mpb.isKontoSyncActive()) {
         this.onMpbDatabaseReady();
      }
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

   public int getMaxMembersPerAccount() {
      return 0; // Unbegrenzt viele Mitglieder pro Konto
   }

   public static boolean isPrimarySlotFree(int slotNumber) {
      return slotNumber == 1;
   }

   public static boolean canAccessAccount(UUID ownerId, UUID actorId, Map<UUID, String> members) {
      if (ownerId == null || actorId == null) {
         return false;
      }
      if (ownerId.equals(actorId)) {
         return true;
      }
      return members != null && members.containsKey(actorId);
   }

   public static String validateAccountName(String raw) {
      if (raw == null) {
         return null;
      }
      String clean = raw.replaceAll("[§&][0-9a-fk-orA-FK-OR]", "").trim();
      if (clean.isEmpty() || clean.length() > 24) {
         return null;
      }
      return clean;
   }

   private synchronized SubAccount ensurePrimaryAccount(UUID playerId) {
      PlayerBank bank = this.playerBanks.computeIfAbsent(playerId, k -> new PlayerBank());
      SubAccount primary = bank.subAccounts.get(1);
      if (primary == null) {
         String defName = this.config.getString("accounts.default-slot-1.default-name", "Haupt-Konto");
         if (defName == null || defName.isBlank()) {
            defName = "Haupt-Konto";
         }
         Material defIcon = Material.matchMaterial(this.config.getString("accounts.default-slot-1.default-icon", "GOLD_INGOT"));
         if (defIcon == null || !defIcon.isItem()) {
            defIcon = Material.GOLD_INGOT;
         }
         primary = new SubAccount(1, defName, defIcon, 0.0);
         bank.subAccounts.put(1, primary);
      }
      return primary;
   }

   public synchronized int getUnlockedExtraCount(UUID playerId) {
      PlayerBank bank = this.playerBanks.get(playerId);
      if (bank == null) {
         return 0;
      }
      int count = 0;
      for (Integer slot : bank.subAccounts.keySet()) {
         if (slot != null && slot >= 2) {
            count++;
         }
      }
      return count;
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

   public synchronized double adminSetClanBalance(String clanKey, double rawAmount, String actorName) {
      if (clanKey == null || clanKey.isBlank() || !Double.isFinite(rawAmount) || rawAmount < 0.0) {
         return -1.0;
      }
      String key = clanKey.toLowerCase(Locale.ROOT);
      this.refreshSingleClanBankFromDb(key);
      ClanBank bank = this.clanBanks.computeIfAbsent(key, k -> new ClanBank());
      double prev = bank.balance;
      double next = round2(Math.max(0.0, rawAmount));
      bank.balance = next;
      String sign = next >= prev ? "&a+" + this.formatMoney(next - prev) : "&c-" + this.formatMoney(prev - next);
      bank.addHistory(this.historyLine(sign + " &7(Admin-Set: &f" + this.formatMoney(next) + " &7durch &e" + actorName + "&7)"), this.maxClanHistory());
      this.markClanBankDirtyAndSync(key, bank);
      return next;
   }

   public synchronized double adminModifyClanBalance(String clanKey, double rawDelta, String actorName) {
      if (clanKey == null || clanKey.isBlank() || !Double.isFinite(rawDelta) || rawDelta == 0.0) {
         return -1.0;
      }
      String key = clanKey.toLowerCase(Locale.ROOT);
      this.refreshSingleClanBankFromDb(key);
      ClanBank bank = this.clanBanks.computeIfAbsent(key, k -> new ClanBank());
      double next = round2(Math.max(0.0, bank.balance + rawDelta));
      double actualDelta = round2(next - bank.balance);
      bank.balance = next;
      String sign = actualDelta >= 0.0 ? "&a+" + this.formatMoney(actualDelta) : "&c-" + this.formatMoney(Math.abs(actualDelta));
      bank.addHistory(this.historyLine(sign + " &7(Admin durch &e" + actorName + "&7)"), this.maxClanHistory());
      this.markClanBankDirtyAndSync(key, bank);
      return next;
   }

   /** Bucht einen festen Betrag atomar vom Clan-Konto ab (z. B. fuer Clan-Upgrades). */
   public synchronized boolean spendFromClanKonto(String clanKey, double rawAmount, String actorName, String reason) {
      if (!this.isClanKontoEnabled() || clanKey == null || clanKey.isBlank() || !Double.isFinite(rawAmount) || rawAmount <= 0.0) {
         return false;
      }
      String key = clanKey.toLowerCase(Locale.ROOT);
      this.refreshSingleClanBankFromDb(key);
      ClanBank bank = this.clanBanks.computeIfAbsent(key, k -> new ClanBank());
      double cost = round2(rawAmount);
      if (bank.balance + 0.0001 < cost) {
         return false;
      }
      bank.balance = round2(Math.max(0.0, bank.balance - cost));
      String note = (reason == null || reason.isBlank()) ? "Ausgabe" : reason;
      bank.addHistory(this.historyLine("&c-" + this.formatMoney(cost) + " &7(" + note + " durch &e" + actorName + "&7)"), this.maxClanHistory());
      this.markClanBankDirtyAndSync(key, bank);
      return true;
   }

   /** Erstattet einen zuvor abgebuchten Betrag bei einem Speicherfehler verlustfrei aufs Clan-Konto zurueck. */
   public synchronized void refundToClanKonto(String clanKey, double rawAmount, String actorName, String reason) {
      if (!this.isClanKontoEnabled() || clanKey == null || clanKey.isBlank() || !Double.isFinite(rawAmount) || rawAmount <= 0.0) {
         return;
      }
      String key = clanKey.toLowerCase(Locale.ROOT);
      this.refreshSingleClanBankFromDb(key);
      ClanBank bank = this.clanBanks.computeIfAbsent(key, k -> new ClanBank());
      double amount = round2(rawAmount);
      bank.balance = round2(bank.balance + amount);
      String note = (reason == null || reason.isBlank()) ? "Rückerstattung" : reason;
      bank.addHistory(this.historyLine("&a+" + this.formatMoney(amount) + " &7(" + note + " für &e" + actorName + "&7)"), this.maxClanHistory());
      this.markClanBankDirtyAndSync(key, bank);
   }

   public void openAdminClanHistoryGui(Player admin, String clanKey, String clanLabel) {
      if (admin == null || clanKey == null || clanKey.isBlank()) {
         return;
      }
      String key = clanKey.toLowerCase(Locale.ROOT);
      this.refreshSingleClanBankFromDb(key);
      ClanBank bank = this.clanBanks.computeIfAbsent(key, k -> new ClanBank());
      this.openHistoryGui(admin, clanLabel == null || clanLabel.isBlank() ? clanKey : clanLabel, bank.history, 0, admin::closeInventory);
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
      this.refreshSinglePlayerBankFromMpb(player.getUniqueId());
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
      this.markPlayerBankDirtyAndSync(player.getUniqueId(), bank);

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
      this.refreshSinglePlayerBankFromMpb(player.getUniqueId());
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
      this.markPlayerBankDirtyAndSync(player.getUniqueId(), bank);

      player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.85f, 1.25f);
      this.send(player, this.formattedText("messages.unlocked-kristalle",
         "&a&lKONTO FREIGESCHALTET! &7Du hast &e%account% &7für &b%cost% Kristalle &7freigeschaltet!",
         "%account%", created.name,
         "%cost%", Long.toString(price.kristallCost)));
      return true;
   }

   public synchronized boolean depositToSubAccount(Player player, int slotNumber, double rawAmount) {
      return this.depositToAccount(player, player.getUniqueId(), slotNumber, rawAmount);
   }

   public synchronized boolean depositToAccount(Player actor, UUID ownerId, int slotNumber, double rawAmount) {
      double amount = round2(rawAmount);
      double minTx = Math.max(0.01, this.config.getDouble("accounts.min-transaction-amount", 1.0));
      if (!Double.isFinite(amount) || amount < minTx) {
         this.sendPath(actor, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an.");
         return false;
      }
      this.refreshSinglePlayerBankFromMpb(ownerId);
      if (slotNumber == 1) {
         this.ensurePrimaryAccount(ownerId);
      }
      PlayerBank bank = this.playerBanks.get(ownerId);
      SubAccount acc = bank == null ? null : bank.subAccounts.get(slotNumber);
      if (acc == null || !canAccessAccount(ownerId, actor.getUniqueId(), acc.members)) {
         this.sendPath(actor, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return false;
      }
      double limit = this.config.getDouble("accounts.max-balance-per-account", 100000000000.0);
      if (limit > 0.0 && acc.balance + amount > limit) {
         this.send(actor, this.formattedText("messages.max-balance-reached",
            "&cDas Konto-Limit von &e%limit% &cwürde überschritten werden.",
            "%limit%", this.formatMoney(limit)));
         return false;
      }

      EconomyService eco = this.plugin.getEconomyService();
      if (eco == null || !eco.has(actor, amount)) {
         this.send(actor, this.formattedText("messages.not-enough-money",
            "&cDu hast nicht genügend Bargeld (&e%balance%&c).",
            "%balance%", this.formatMoney(eco == null ? 0.0 : eco.balance(actor))));
         return false;
      }
      if (!eco.withdraw(actor, amount)) {
         return false;
      }

      acc.balance = round2(acc.balance + amount);
      boolean isOwner = ownerId.equals(actor.getUniqueId());
      acc.addHistory(this.historyLine("&a+" + this.formatMoney(amount) + (isOwner ? " &7(Einzahlung)" : " &7(Einzahlung von &f" + actor.getName() + "&7)")), this.maxHistory());
      this.markPlayerBankDirtyAndSync(ownerId, bank);

      actor.playSound(actor.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.3f);
      this.send(actor, this.formattedText("messages.deposited",
         "&aDu hast &e%amount% &aauf &f%account% &aeingezahlt. &7Neuer Stand: &e%balance%",
         "%amount%", this.formatMoney(amount),
         "%account%", acc.name,
         "%balance%", this.formatMoney(acc.balance)));
      return true;
   }

   public synchronized boolean withdrawFromSubAccount(Player player, int slotNumber, double rawAmount) {
      return this.withdrawFromAccount(player, player.getUniqueId(), slotNumber, rawAmount);
   }

   public synchronized boolean withdrawFromAccount(Player actor, UUID ownerId, int slotNumber, double rawAmount) {
      double amount = round2(rawAmount);
      double minTx = Math.max(0.01, this.config.getDouble("accounts.min-transaction-amount", 1.0));
      if (!Double.isFinite(amount) || amount < minTx) {
         this.sendPath(actor, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an.");
         return false;
      }
      this.refreshSinglePlayerBankFromMpb(ownerId);
      if (slotNumber == 1) {
         this.ensurePrimaryAccount(ownerId);
      }
      PlayerBank bank = this.playerBanks.get(ownerId);
      SubAccount acc = bank == null ? null : bank.subAccounts.get(slotNumber);
      if (acc == null || !canAccessAccount(ownerId, actor.getUniqueId(), acc.members)) {
         this.sendPath(actor, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return false;
      }
      if (acc.balance + 0.0001 < amount) {
         this.send(actor, this.formattedText("messages.not-enough-account-money",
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
      if (!eco.deposit(actor, amount)) {
         acc.balance = oldBal;
         return false;
      }

      boolean isOwner = ownerId.equals(actor.getUniqueId());
      acc.addHistory(this.historyLine("&c-" + this.formatMoney(amount) + (isOwner ? " &7(Auszahlung)" : " &7(Auszahlung durch &f" + actor.getName() + "&7)")), this.maxHistory());
      this.markPlayerBankDirtyAndSync(ownerId, bank);

      actor.playSound(actor.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 0.95f);
      this.send(actor, this.formattedText("messages.withdrawn",
         "&aDu hast &e%amount% &avon &f%account% &aausgezahlt. &7Neuer Stand: &e%balance%",
         "%amount%", this.formatMoney(amount),
         "%account%", acc.name,
         "%balance%", this.formatMoney(acc.balance)));
      return true;
   }

   public synchronized boolean addAccountMember(Player owner, int slotNumber, OfflinePlayer target) {
      if (slotNumber == 1) {
         this.ensurePrimaryAccount(owner.getUniqueId());
      }
      PlayerBank bank = this.playerBanks.get(owner.getUniqueId());
      SubAccount acc = bank == null ? null : bank.subAccounts.get(slotNumber);
      if (acc == null) {
         return false;
      }
      if (target == null || target.getUniqueId() == null) {
         this.send(owner, this.formattedText("messages.member-not-found",
            "&cSpieler &e%player% &cwurde nicht gefunden (muss mindestens einmal auf dem Server gewesen sein).",
            "%player%", "?"));
         return false;
      }
      UUID targetId = target.getUniqueId();
      String targetName = target.getName() != null ? target.getName() : targetId.toString().substring(0, 8);
      if (targetId.equals(owner.getUniqueId())) {
         this.sendPath(owner, "messages.member-self-error", "&cDu kannst dich nicht selbst als Mitglied hinzufügen.");
         return false;
      }
      if (acc.members.containsKey(targetId)) {
         this.send(owner, this.formattedText("messages.member-already-added",
            "&e%player% &chat bereits Zugriff auf dieses Konto.",
            "%player%", targetName));
         return false;
      }
      acc.members.put(targetId, targetName);
      acc.addHistory(this.historyLine("&b+Mitglied: &f" + targetName), this.maxHistory());
      this.markPlayerBankDirtyAndSync(owner.getUniqueId(), bank);
      owner.playSound(owner.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.35f);
      this.send(owner, this.formattedText("messages.member-added",
         "&aSpieler &e%player% &awurde zu &f%account% &ahinzugefügt.",
         "%player%", targetName,
         "%account%", acc.name));
      if (target.isOnline() && target.getPlayer() != null) {
         this.send(target.getPlayer(), "&a&lKONTO GETEILT! &e" + owner.getName() + " &7hat dich zu Konto &f" + acc.name
            + " &7hinzugefügt (&e/konto &7→ &bGeteilte Konten&7).");
      }
      return true;
   }

   public synchronized boolean removeAccountMember(Player owner, int slotNumber, UUID targetId) {
      PlayerBank bank = this.playerBanks.get(owner.getUniqueId());
      SubAccount acc = bank == null ? null : bank.subAccounts.get(slotNumber);
      if (acc == null || targetId == null || !acc.members.containsKey(targetId)) {
         return false;
      }
      String removedName = acc.members.remove(targetId);
      acc.addHistory(this.historyLine("&c-Mitglied: &f" + removedName), this.maxHistory());
      this.markPlayerBankDirtyAndSync(owner.getUniqueId(), bank);
      owner.playSound(owner.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 0.85f);
      this.send(owner, this.formattedText("messages.member-removed",
         "&cSpieler &e%player% &cwurde aus &f%account% &centfernt.",
         "%player%", removedName,
         "%account%", acc.name));
      Player targetOnline = Bukkit.getPlayer(targetId);
      if (targetOnline != null && targetOnline.isOnline()) {
         this.send(targetOnline, "&cDein Zugriff auf das geteilte Konto &f" + acc.name + " &cvon &e" + owner.getName() + " &cwurde entfernt.");
      }
      return true;
   }

   private record SharedAccountRef(UUID ownerId, String ownerName, SubAccount account) {
   }

   private synchronized List<SharedAccountRef> getSharedAccountsFor(UUID viewerId) {
      List<SharedAccountRef> out = new ArrayList<>();
      for (Map.Entry<UUID, PlayerBank> entry : this.playerBanks.entrySet()) {
         UUID ownerId = entry.getKey();
         if (ownerId.equals(viewerId)) {
            continue;
         }
         OfflinePlayer ownerOffline = Bukkit.getOfflinePlayer(ownerId);
         String ownerName = ownerOffline.getName() != null ? ownerOffline.getName() : ownerId.toString().substring(0, 8);
         for (SubAccount acc : entry.getValue().subAccounts.values()) {
            if (acc.members.containsKey(viewerId)) {
               out.add(new SharedAccountRef(ownerId, ownerName, acc));
            }
         }
      }
      return out;
   }

   public synchronized boolean transferBetweenSubAccounts(Player player, int fromSlot, int toSlot, double rawAmount) {
      double amount = round2(rawAmount);
      double minTx = Math.max(0.01, this.config.getDouble("accounts.min-transaction-amount", 1.0));
      if (fromSlot == toSlot || !Double.isFinite(amount) || amount < minTx) {
         this.sendPath(player, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an.");
         return false;
      }
      this.refreshSinglePlayerBankFromMpb(player.getUniqueId());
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
      this.markPlayerBankDirtyAndSync(player.getUniqueId(), bank);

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

      this.refreshSingleClanBankFromDb(ctx.clanKey);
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
      this.markClanBankDirtyAndSync(ctx.clanKey, bank);

      player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.85f, 1.3f);
      this.send(player, this.formattedText("messages.clan-deposited",
         "&aDu hast &e%amount% &ain das Clan-Konto von &r%clan% &aeingezahlt. &7Stand: &e%balance%",
         "%amount%", this.formatMoney(amount),
         "%clan%", ctx.clanTag,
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

      this.refreshSingleClanBankFromDb(ctx.clanKey);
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
      this.markClanBankDirtyAndSync(ctx.clanKey, bank);

      player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.85f, 0.95f);
      this.send(player, this.formattedText("messages.clan-withdrawn",
         "&aDu hast &e%amount% &aaus dem Clan-Konto von &r%clan% &aausgezahlt. &7Stand: &e%balance%",
         "%amount%", this.formatMoney(amount),
         "%clan%", ctx.clanTag,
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

      this.refreshSinglePlayerBankFromMpb(player.getUniqueId());
      MenuHolder holder = this.createFramedMenu(45, "&8&l🏦 &6&lDEINE KONTEN &8&l🏦");
      EconomyService eco = this.plugin.getEconomyService();
      double walletBal = eco == null ? 0.0 : round2(eco.balance(player));
      SubAccount primary = this.ensurePrimaryAccount(player.getUniqueId());
      double bankBal = this.getSubAccountsTotal(player.getUniqueId());
      double total = round2(walletBal + bankBal);
      KristallFeature kristall = this.plugin.getKristallFeature();
      long kristalle = kristall != null && kristall.isEnabled() ? kristall.getBalance(player.getUniqueId()) : 0L;
      int maxExtra = this.getMaxExtraAccounts();
      int unlocked = this.getUnlockedExtraCount(player.getUniqueId());
      List<SharedAccountRef> shared = this.getSharedAccountsFor(player.getUniqueId());

      // Top Center (Slot 4): Player Net Worth Summary
      this.put(holder, 4, this.playerHead(player, "&6&l" + player.getName() + "s Bank", List.of(
         "&8&m----------------------------",
         "&7Bargeld (Economy & Tab): &e&l" + this.formatMoney(walletBal),
         "&7Bank-Konten: &a&l" + this.formatMoney(bankBal),
         "&7Gesamtvermögen: &6&l" + this.formatMoney(total),
         "&8&m----------------------------",
         "&7Freigeschaltet: &f" + (1 + unlocked) + "&7/&f" + (1 + maxExtra) + " Konten",
         "&7Deine Kristalle: &b&l" + kristalle + " ✦"
      )), null);

      // Row 3 (Centered Slots: 19, 21, 23, 25): Konto #1 (always free) + up to 3 Extra Accounts
      List<String> primaryLore = new ArrayList<>();
      primaryLore.add("&8&m------------------------");
      primaryLore.add("&7Konto-Stand:");
      primaryLore.add("&a&l" + this.formatMoney(primary.balance));
      primaryLore.add("&8&m------------------------");
      primaryLore.add("&7Mitglieder: &b" + primary.members.size() + " Spieler");
      if (!primary.history.isEmpty()) {
         primaryLore.add("&7Letzte Buchung:");
         primaryLore.add("&8• " + primary.history.get(primary.history.size() - 1));
      }
      primaryLore.add("");
      primaryLore.add("&e★ Standard Konto #1");
      primaryLore.add("&a▸ Linksklick: &fVerwalten & Mitglieder");
      primaryLore.add("&e▸ Rechtsklick: &fUmbenennen");
      this.put(holder, 19, this.makeItem(primary.icon, "&a&l" + primary.name + " &8(#1)", primaryLore, true), (p, click) -> {
         if (click.isRightClick()) {
            this.startRenamePrompt(p, 1);
         } else {
            this.openSubAccountGui(p, p.getUniqueId(), 1);
         }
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
            lore.add("&7Mitglieder: &b" + sub.members.size() + " Spieler");
            if (!sub.history.isEmpty()) {
               lore.add("&7Letzte Buchung:");
               lore.add("&8• " + sub.history.get(sub.history.size() - 1));
            }
            lore.add("");
            lore.add("&a▸ Linksklick: &fVerwalten & Mitglieder");
            lore.add("&e▸ Rechtsklick: &fUmbenennen");
            this.put(holder, guiSlot, this.makeItem(sub.icon, "&a&l" + sub.name + " &8(#" + accountNum + ")", lore, false), (p, click) -> {
               if (click.isRightClick()) {
                  this.startRenamePrompt(p, accountNum);
               } else {
                  this.openSubAccountGui(p, p.getUniqueId(), accountNum);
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

      // Bottom Center Bar (38, 39, 40, 41, 42)
      ClanContext clanCtx = this.resolveClanContext(player);
      if (this.isClanKontoEnabled()) {
         if (clanCtx != null) {
            this.put(holder, 38, this.makeItem(Material.GOLDEN_HELMET, "&6&lClan-Konto &r" + clanCtx.clanTag, List.of(
               "&7Clan-Guthaben: &e&l" + this.formatMoney(this.getClanBalance(clanCtx.clanKey)),
               "&7Gemeinsame Kasse deines Clans.",
               "",
               "&a▸ Klick zum Öffnen &8(/clan konto)"
            ), true), (p, click) -> this.openClanKontoGui(p));
         } else {
            this.put(holder, 38, this.makeItem(Material.IRON_HELMET, "&7Clan-Konto", List.of(
               "&7Du bist aktuell in keinem Clan.",
               "&8Tritt einem Clan bei oder gründe einen mit /clan."
            ), false), null);
         }
      }

      this.put(holder, 39, this.makeItem(Material.CHEST_MINECART, "&b&lGeteilte Konten &8(" + shared.size() + ")", List.of(
         "&7Konten anderer Spieler, zu denen",
         "&7du als Mitglied hinzugefügt wurdest.",
         "",
         shared.isEmpty() ? "&8Aktuell keine geteilten Konten." : "&b▸ Klick zum Öffnen (" + shared.size() + ")"
      ), !shared.isEmpty()), (p, click) -> this.openSharedAccountsGui(p));

      this.put(holder, 40, this.makeItem(Material.BARRIER, "&c&lSchließen", List.of("&7Menü schließen"), false),
         (p, click) -> p.closeInventory());

      this.put(holder, 41, this.makeItem(Material.BOOK, "&e&lBank-Info", List.of(
         "&7• Alle Konten (#1-#4) sind separat",
         "&7  vom normalen Bargeld (Economy & Tab).",
         "&7• Standard Konto #1 ist kostenlos,",
         "&7  umbenennbar & mit Spielern teilbar!",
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
      this.openSubAccountGui(player, player.getUniqueId(), slotNumber);
   }

   private void openSubAccountGui(Player viewer, UUID ownerId, int slotNumber) {
      this.refreshSinglePlayerBankFromMpb(ownerId);
      if (slotNumber == 1) {
         this.ensurePrimaryAccount(ownerId);
      }
      PlayerBank bank = this.playerBanks.get(ownerId);
      SubAccount acc = bank == null ? null : bank.subAccounts.get(slotNumber);
      if (acc == null || !canAccessAccount(ownerId, viewer.getUniqueId(), acc.members)) {
         this.openMainBankGui(viewer);
         return;
      }

      boolean isOwner = ownerId.equals(viewer.getUniqueId());
      EconomyService eco = this.plugin.getEconomyService();
      double walletBal = eco == null ? 0.0 : eco.balance(viewer);
      String ownerLabel = isOwner ? viewer.getName() : (Bukkit.getOfflinePlayer(ownerId).getName() != null ? Bukkit.getOfflinePlayer(ownerId).getName() : "Spieler");
      MenuHolder holder = this.createFramedMenu(45, "&8&l🏦 &a" + acc.name + " &8(#" + slotNumber + ")");

      // Top Center (Slot 4): Account Info
      List<String> headerLore = new ArrayList<>();
      headerLore.add("&8&m------------------------");
      headerLore.add("&7Konto-Stand: &a&l" + this.formatMoney(acc.balance));
      headerLore.add("&7Dein Bargeld (Economy & Tab): &e" + this.formatMoney(walletBal));
      if (!isOwner) {
         headerLore.add("&7Inhaber: &f" + ownerLabel);
      } else {
         headerLore.add("&7Mitglieder: &b" + acc.members.size() + " Spieler");
      }
      headerLore.add("&8&m------------------------");
      this.put(holder, 4, this.makeItem(acc.icon, "&a&l" + acc.name + " &8(#" + slotNumber + ")", headerLore, true), null);

      List<String> histBtnLore = List.of(
         "&8&m------------------------",
         "&7Gespeicherte Buchungen: &f" + acc.history.size(),
         "&7Neueste oben links, älteste unten rechts.",
         "&8&m------------------------",
         "&a▸ Klick zum Öffnen des Verlaufs-GUI"
      );
      Runnable openHist = () -> this.openHistoryGui(
         viewer,
         acc.name,
         acc.history,
         0,
         () -> this.openSubAccountGui(viewer, ownerId, slotNumber)
      );

      if (isOwner) {
         // Centered Row 3 (Slots 20, 21, 22, 23, 24)
         this.put(holder, 20, this.makeItem(Material.LIME_DYE, "&a&lEinzahlen", List.of(
            "&7Von deinem Bargeld (Economy & Tab) auf",
            "&7dieses Konto einzahlen.",
            "",
            "&a▸ Klick zum Einzahlen"
         ), false), (p, click) -> this.openAmountPickerGui(p, AmountMode.SUB_DEPOSIT, ownerId, slotNumber, 0));

         this.put(holder, 21, this.makeItem(Material.RED_DYE, "&c&lAuszahlen", List.of(
            "&7Von diesem Konto zurück auf dein",
            "&7Bargeld (Economy & Tab) auszahlen.",
            "",
            "&c▸ Klick zum Auszahlen"
         ), false), (p, click) -> this.openAmountPickerGui(p, AmountMode.SUB_WITHDRAW, ownerId, slotNumber, 0));

         boolean hasOther = bank.subAccounts.size() > 1;
         this.put(holder, 22, this.makeItem(Material.ENDER_CHEST, "&b&lUmbuchen", List.of(
            "&7Geld direkt auf ein anderes deiner",
            "&7Konten verschieben.",
            "",
            hasOther ? "&b▸ Klick zum Umbuchen" : "&8(Benötigt mind. 2 Konten)"
         ), false), hasOther ? (p, click) -> this.openTransferTargetGui(p, slotNumber) : null);

         this.put(holder, 23, this.makeItem(Material.NAME_TAG, "&e&lUmbenennen", List.of(
            "&7Aktueller Name: &f" + acc.name,
            "&7Ändere den Namen per Chat-Eingabe.",
            "",
            "&e▸ Klick zum Umbenennen"
         ), false), (p, click) -> this.startRenamePrompt(p, slotNumber));

         this.put(holder, 24, this.makeItem(Material.PAINTING, "&d&lIcon ändern", List.of(
            "&7Wähle ein beliebiges Minecraft-Item",
            "&7als Symbol für dieses Konto.",
            "",
            "&d▸ Klick zur Auswahl"
         ), false), (p, click) -> this.openIconPickerGui(p, slotNumber, 0, ""));

         // Row 4 Centered (Slots 30, 32): Members Management & History GUI
         this.put(holder, 30, this.playerHead(viewer, "&b&lMitglieder verwalten &8(" + acc.members.size() + ")", List.of(
            "&7Füge beliebig viele Spieler hinzu",
            "&7oder entferne sie direkt im GUI.",
            "&7Mitglieder können ein- & auszahlen.",
            "",
            "&b▸ Klick zum Verwalten"
         )), (p, click) -> this.openMembersGui(p, slotNumber, 0));

         this.put(holder, 32, this.makeItem(Material.BOOK, "&f&lKonto-Verlauf &8(" + acc.history.size() + ")", histBtnLore, false),
            (p, click) -> openHist.run());

         // Row 5 Center (Slot 40): Back
         this.put(holder, 40, this.makeItem(Material.ARROW, "&7« Zurück zur Bank", List.of(), false),
            (p, click) -> this.openMainBankGui(p));
      } else {
         // Shared-Member View (Centered Slots 20, 22, 24)
         this.put(holder, 20, this.makeItem(Material.LIME_DYE, "&a&lEinzahlen", List.of(
            "&7Von deinem Bargeld (Economy & Tab) auf",
            "&7dieses geteilte Konto einzahlen.",
            "",
            "&a▸ Klick zum Einzahlen"
         ), false), (p, click) -> this.openAmountPickerGui(p, AmountMode.SUB_DEPOSIT, ownerId, slotNumber, 0));

         this.put(holder, 22, this.makeItem(Material.BOOK, "&f&lKonto-Verlauf &8(" + acc.history.size() + ")", histBtnLore, false),
            (p, click) -> openHist.run());

         this.put(holder, 24, this.makeItem(Material.RED_DYE, "&c&lAuszahlen", List.of(
            "&7Von diesem geteilten Konto auf dein",
            "&7Bargeld (Economy & Tab) auszahlen.",
            "",
            "&c▸ Klick zum Auszahlen"
         ), false), (p, click) -> this.openAmountPickerGui(p, AmountMode.SUB_WITHDRAW, ownerId, slotNumber, 0));

         this.put(holder, 40, this.makeItem(Material.ARROW, "&7« Zurück zu Geteilte Konten", List.of(), false),
            (p, click) -> this.openSharedAccountsGui(p, 0));
      }

      viewer.openInventory(holder.inventory);
   }

   private void openMembersGui(Player owner, int slotNumber) {
      this.openMembersGui(owner, slotNumber, 0);
   }

   private void openMembersGui(Player owner, int slotNumber, int requestedPage) {
      if (slotNumber == 1) {
         this.ensurePrimaryAccount(owner.getUniqueId());
      }
      PlayerBank bank = this.playerBanks.get(owner.getUniqueId());
      SubAccount acc = bank == null ? null : bank.subAccounts.get(slotNumber);
      if (acc == null) {
         this.openMainBankGui(owner);
         return;
      }

      List<Map.Entry<UUID, String>> allMembers = new ArrayList<>(acc.members.entrySet());
      int pageSize = HISTORY_GUI_SLOTS.length; // 28 pro Seite
      int totalPages = Math.max(1, (allMembers.size() + pageSize - 1) / pageSize);
      int page = Math.max(0, Math.min(requestedPage, totalPages - 1));

      MenuHolder holder = this.createFramedMenu(54, "&8&l👥 Mitglieder: &b" + acc.name + " &8(" + (page + 1) + "/" + totalPages + ")");
      this.put(holder, 4, this.makeItem(acc.icon, "&b&lMitglieder von " + acc.name, List.of(
         "&7Aktuelle Mitglieder: &f" + allMembers.size() + " &8(unbegrenzt)",
         "&7Seite: &f" + (page + 1) + " &7/ &f" + totalPages,
         "&7Klicke auf einen Spielerkopf, um",
         "&7ihn sofort aus dem Konto zu entfernen."
      ), true), null);

      if (allMembers.isEmpty()) {
         this.put(holder, 22, this.makeItem(Material.LIGHT_GRAY_STAINED_GLASS_PANE, "&7Noch keine Mitglieder", List.of(
            "&7Nutze unten &a+ Spieler hinzufügen",
            "&7oder &bOnline-Spieler auswählen&7."
         ), false), null);
      } else {
         int start = page * pageSize;
         int end = Math.min(allMembers.size(), start + pageSize);
         for (int i = start; i < end; i++) {
            Map.Entry<UUID, String> entry = allMembers.get(i);
            UUID memberId = entry.getKey();
            String memberName = entry.getValue();
            Player onlineMember = Bukkit.getPlayer(memberId);
            boolean online = onlineMember != null && onlineMember.isOnline();
            String displayName = online ? onlineMember.getName() : memberName;
            ItemStack head = this.offlinePlayerHead(memberId, "&e&l" + displayName, List.of(
               "&7Status: " + (online ? "&aOnline" : "&7Offline"),
               "&7Zugriff: &fEinzahlen & Auszahlen",
               "",
               "&c▸ Klick zum Entfernen"
            ));
            final int currentPage = page;
            this.put(holder, HISTORY_GUI_SLOTS[i - start], head, (p, click) -> {
               this.removeAccountMember(p, slotNumber, memberId);
               this.openMembersGui(p, slotNumber, currentPage);
            });
         }
      }

      // Bottom Navigation Bar (Row 6)
      if (page > 0) {
         int prevPage = page - 1;
         this.put(holder, 45, this.makeItem(Material.ARROW, "&a« Vorherige Seite &8(" + (prevPage + 1) + "/" + totalPages + ")", List.of(), false), (p, click) -> {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
            this.openMembersGui(p, slotNumber, prevPage);
         });
      }

      this.put(holder, 48, this.makeItem(Material.LIME_CONCRETE, "&a&l+ Spieler hinzufügen &8(Chat)", List.of(
         "&7Gib einen beliebigen Spielernamen",
         "&7im Chat ein (auch Offline-Spieler).",
         "",
         "&a▸ Klick zum Eingeben"
      ), false), (p, click) -> this.startAddMemberPrompt(p, slotNumber));

      this.put(holder, 49, this.makeItem(Material.BARRIER, "&c« Zurück zum Konto", List.of(), false),
         (p, click) -> this.openSubAccountGui(p, p.getUniqueId(), slotNumber));

      this.put(holder, 50, this.makeItem(Material.COMPASS, "&b&lOnline-Spieler auswählen", List.of(
         "&7Wähle einen aktuell online befindlichen",
         "&7Spieler direkt mit 1 Klick im GUI aus.",
         "",
         "&b▸ Klick zum Auswählen"
      ), false), (p, click) -> this.openOnlineMemberPickerGui(p, slotNumber, 0));

      if (page < totalPages - 1) {
         int nextPage = page + 1;
         this.put(holder, 53, this.makeItem(Material.ARROW, "&eNächste Seite » &8(" + (nextPage + 1) + "/" + totalPages + ")", List.of(), false), (p, click) -> {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.95f);
            this.openMembersGui(p, slotNumber, nextPage);
         });
      }

      owner.openInventory(holder.inventory);
   }

   private void openOnlineMemberPickerGui(Player owner, int slotNumber, int requestedPage) {
      PlayerBank bank = this.playerBanks.get(owner.getUniqueId());
      SubAccount acc = bank == null ? null : bank.subAccounts.get(slotNumber);
      if (acc == null) {
         this.openMainBankGui(owner);
         return;
      }

      List<Player> candidates = new ArrayList<>();
      for (Player online : Bukkit.getOnlinePlayers()) {
         if (!online.getUniqueId().equals(owner.getUniqueId()) && !acc.members.containsKey(online.getUniqueId())) {
            candidates.add(online);
         }
      }
      int pageSize = HISTORY_GUI_SLOTS.length;
      int totalPages = Math.max(1, (candidates.size() + pageSize - 1) / pageSize);
      int page = Math.max(0, Math.min(requestedPage, totalPages - 1));

      MenuHolder holder = this.createFramedMenu(54, "&8&l➕ Online-Spieler &8(" + (page + 1) + "/" + totalPages + ")");
      if (candidates.isEmpty()) {
         this.put(holder, 22, this.makeItem(Material.BARRIER, "&7Keine weiteren Online-Spieler", List.of(
            "&7Alle anderen Online-Spieler sind bereits",
            "&7Mitglied oder es ist niemand sonst online.",
            "&7Nutze &a+ Spieler hinzufügen (Chat) &7für Offline-Spieler."
         ), false), null);
      } else {
         int start = page * pageSize;
         int end = Math.min(candidates.size(), start + pageSize);
         for (int i = start; i < end; i++) {
            Player online = candidates.get(i);
            this.put(holder, HISTORY_GUI_SLOTS[i - start], this.playerHead(online, "&a&l" + online.getName(), List.of(
               "&7Status: &aOnline",
               "",
               "&a▸ Klick zum Hinzufügen zu &f" + acc.name
            )), (p, click) -> {
               this.addAccountMember(p, slotNumber, online);
               this.openMembersGui(p, slotNumber, 0);
            });
         }
      }

      if (page > 0) {
         int prevPage = page - 1;
         this.put(holder, 48, this.makeItem(Material.ARROW, "&a« Vorherige Seite &8(" + (prevPage + 1) + "/" + totalPages + ")", List.of(), false), (p, click) -> {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
            this.openOnlineMemberPickerGui(p, slotNumber, prevPage);
         });
      }
      this.put(holder, 49, this.makeItem(Material.BARRIER, "&c« Zurück zu Mitglieder", List.of(), false),
         (p, click) -> this.openMembersGui(p, slotNumber, 0));
      if (page < totalPages - 1) {
         int nextPage = page + 1;
         this.put(holder, 50, this.makeItem(Material.ARROW, "&eNächste Seite » &8(" + (nextPage + 1) + "/" + totalPages + ")", List.of(), false), (p, click) -> {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.95f);
            this.openOnlineMemberPickerGui(p, slotNumber, nextPage);
         });
      }
      owner.openInventory(holder.inventory);
   }

   private void openSharedAccountsGui(Player viewer) {
      this.openSharedAccountsGui(viewer, 0);
   }

   private void openSharedAccountsGui(Player viewer, int requestedPage) {
      List<SharedAccountRef> shared = this.getSharedAccountsFor(viewer.getUniqueId());
      int pageSize = HISTORY_GUI_SLOTS.length; // 28 pro Seite
      int totalPages = Math.max(1, (shared.size() + pageSize - 1) / pageSize);
      int page = Math.max(0, Math.min(requestedPage, totalPages - 1));

      MenuHolder holder = this.createFramedMenu(54, "&8&l🤝 &b&lGETEILTE KONTEN &8(" + (page + 1) + "/" + totalPages + ")");
      this.put(holder, 4, this.makeItem(Material.CHEST_MINECART, "&b&lGeteilte Konten &8(" + shared.size() + ")", List.of(
         "&7Hier siehst du alle Konten anderer",
         "&7Spieler, auf die du Zugriff hast.",
         "&7Seite: &f" + (page + 1) + " &7/ &f" + totalPages
      ), !shared.isEmpty()), null);

      if (shared.isEmpty()) {
         this.put(holder, 22, this.makeItem(Material.LIGHT_GRAY_STAINED_GLASS_PANE, "&7Keine geteilten Konten", List.of(
            "&7Sobald dich jemand zu seinem Konto",
            "&7hinzufügt, erscheint es direkt hier."
         ), false), null);
      } else {
         int start = page * pageSize;
         int end = Math.min(shared.size(), start + pageSize);
         for (int i = start; i < end; i++) {
            SharedAccountRef ref = shared.get(i);
            this.put(holder, HISTORY_GUI_SLOTS[i - start], this.makeItem(ref.account.icon, "&b&l" + ref.account.name + " &8(#" + ref.account.slotNumber + ")", List.of(
               "&8&m------------------------",
               "&7Inhaber: &e" + ref.ownerName,
               "&7Konto-Stand: &a&l" + this.formatMoney(ref.account.balance),
               "&8&m------------------------",
               "&a▸ Klick zum Öffnen (Ein-/Auszahlen)"
            ), false), (p, click) -> this.openSubAccountGui(p, ref.ownerId, ref.account.slotNumber));
         }
      }

      if (page > 0) {
         int prevPage = page - 1;
         this.put(holder, 48, this.makeItem(Material.ARROW, "&a« Vorherige Seite &8(" + (prevPage + 1) + "/" + totalPages + ")", List.of(), false), (p, click) -> {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
            this.openSharedAccountsGui(p, prevPage);
         });
      }
      this.put(holder, 49, this.makeItem(Material.BARRIER, "&c« Zurück zur Bank", List.of(), false),
         (p, click) -> this.openMainBankGui(p));
      if (page < totalPages - 1) {
         int nextPage = page + 1;
         this.put(holder, 50, this.makeItem(Material.ARROW, "&eNächste Seite » &8(" + (nextPage + 1) + "/" + totalPages + ")", List.of(), false), (p, click) -> {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.95f);
            this.openSharedAccountsGui(p, nextPage);
         });
      }
      viewer.openInventory(holder.inventory);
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

   static List<Material> filterIconMaterials(List<Material> candidates, String searchFilter) {
      if (candidates == null || candidates.isEmpty()) {
         return List.of();
      }
      String filterLower = searchFilter == null ? "" : searchFilter.trim().toLowerCase(Locale.ROOT);
      if (filterLower.isEmpty()) {
         return candidates;
      }
      List<Material> matches = new ArrayList<>();
      for (Material m : candidates) {
         if (m == null) {
            continue;
         }
         String key = m.name().toLowerCase(Locale.ROOT);
         if (key.contains(filterLower) || key.replace('_', ' ').contains(filterLower)) {
            matches.add(m);
         }
      }
      return matches;
   }

   private void openIconPickerGui(Player player, int slotNumber, int requestedPage, String searchFilter) {
      String filter = searchFilter == null ? "" : searchFilter.trim();
      List<Material> matches = filterIconMaterials(allSelectableIcons(), filter);

      int pageSize = 36; // Slots 9..44 (4 volle Reihen à 9 Items)
      int totalPages = Math.max(1, (matches.size() + pageSize - 1) / pageSize);
      int page = Math.max(0, Math.min(requestedPage, totalPages - 1));

      MenuHolder holder = this.createFramedMenu(54, "&8&l🎨 Konto-Icon wählen &8(" + (page + 1) + "/" + totalPages + ")");
      List<String> infoLore = new ArrayList<>();
      infoLore.add("&7Verfügbare Items: &f" + matches.size());
      infoLore.add("&7Seite: &f" + (page + 1) + " &7/ &f" + totalPages);
      if (!filter.isEmpty()) {
         infoLore.add("&7Aktiver Filter: &e" + filter);
      }
      infoLore.add("&8Blättere, suche per Chat oder nutze");
      infoLore.add("&8direkt das Item in deiner Hand!");
      this.put(holder, 4, this.makeItem(Material.PAINTING, "&d&lAlle Minecraft-Items", infoLore, false), null);

      // Clear inner 4 rows (9..44) before placing items
      ItemStack emptyPane = this.makeItem(Material.GRAY_STAINED_GLASS_PANE, " ", List.of(), false);
      for (int s = 9; s < 45; s++) {
         this.put(holder, s, emptyPane, null);
      }

      if (matches.isEmpty()) {
         this.put(holder, 22, this.makeItem(Material.BARRIER, "&cKeine Items gefunden", List.of(
            "&7Kein Item passt zu &e'" + filter + "'&7.",
            "&7Klicke unten auf &eSuchen (Rechtsklick) &7zum Zurücksetzen."
         ), false), null);
      } else {
         int start = page * pageSize;
         int end = Math.min(matches.size(), start + pageSize);
         for (int i = start; i < end; i++) {
            Material mat = matches.get(i);
            this.put(holder, 9 + (i - start), this.makeItem(mat, "&a" + mat.name().replace('_', ' '), List.of(
               "&7Klick zum Auswählen als Konto-Icon"
            ), false), (p, click) -> this.applyAccountIcon(p, slotNumber, mat));
         }
      }

      // Bottom Navigation Bar (Row 6)
      if (page >= 10) {
         int jumpBack = page - 10;
         this.put(holder, 45, this.makeItem(Material.SPECTRAL_ARROW, "&a«« -10 Seiten &8(" + (jumpBack + 1) + "/" + totalPages + ")", List.of(), false), (p, click) -> {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
            this.openIconPickerGui(p, slotNumber, jumpBack, filter);
         });
      }
      if (page > 0) {
         int prevPage = page - 1;
         this.put(holder, 46, this.makeItem(Material.ARROW, "&a« Vorherige Seite &8(" + (prevPage + 1) + "/" + totalPages + ")", List.of(), false), (p, click) -> {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
            this.openIconPickerGui(p, slotNumber, prevPage, filter);
         });
      }

      this.put(holder, 48, this.makeItem(Material.OAK_SIGN, "&e&l🔍 Suchen" + (filter.isEmpty() ? "" : " &8(" + filter + ")"), List.of(
         "&7Suche nach einem Item-Namen (englisch,",
         "&7z. B. &fdiamond&7, &fsword&7, &fbanner&7).",
         "",
         "&e▸ Linksklick: &fSuchbegriff eingeben",
         filter.isEmpty() ? "" : "&c▸ Rechtsklick: &fFilter zurücksetzen"
      ), !filter.isEmpty()), (p, click) -> {
         if (click.isRightClick() && !filter.isEmpty()) {
            this.openIconPickerGui(p, slotNumber, 0, "");
         } else {
            p.closeInventory();
            this.activePrompts.put(p.getUniqueId(), new ChatPrompt(PromptKind.ICON_SEARCH, null, p.getUniqueId(), slotNumber, 0, System.currentTimeMillis() + 45000L));
            this.send(p, "&aSchreibe einen Suchbegriff für das Konto-Icon in den Chat &7(z. B. &fdiamond&7, &fbanner&7, &fall &7oder &cabbrechen&7).");
         }
      });

      this.put(holder, 49, this.makeItem(Material.BARRIER, "&c« Zurück zum Konto", List.of(), false),
         (p, click) -> this.openSubAccountGui(p, slotNumber));

      ItemStack inHand = player.getInventory().getItemInMainHand();
      boolean validHand = inHand != null && !inHand.getType().isAir() && inHand.getType().isItem();
      this.put(holder, 50, this.makeItem(validHand ? inHand.getType() : Material.HOPPER, "&b&l✋ Item in deiner Hand nutzen", List.of(
         validHand ? "&7Aktuell in Hand: &f" + inHand.getType().name().replace('_', ' ') : "&7Halte ein beliebiges Item in der Hand,",
         validHand ? "&a▸ Klick zum direkten Übernehmen!" : "&7um es sofort als Icon zu übernehmen."
      ), validHand), validHand ? (p, click) -> this.applyAccountIcon(p, slotNumber, inHand.getType()) : null);

      if (page < totalPages - 1) {
         int nextPage = page + 1;
         this.put(holder, 52, this.makeItem(Material.ARROW, "&eNächste Seite » &8(" + (nextPage + 1) + "/" + totalPages + ")", List.of(), false), (p, click) -> {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.95f);
            this.openIconPickerGui(p, slotNumber, nextPage, filter);
         });
      }
      if (page + 10 < totalPages) {
         int jumpFwd = page + 10;
         this.put(holder, 53, this.makeItem(Material.SPECTRAL_ARROW, "&e+10 Seiten »» &8(" + (jumpFwd + 1) + "/" + totalPages + ")", List.of(), false), (p, click) -> {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.9f);
            this.openIconPickerGui(p, slotNumber, jumpFwd, filter);
         });
      }

      player.openInventory(holder.inventory);
   }

   private void applyAccountIcon(Player player, int slotNumber, Material mat) {
      if (mat == null || !mat.isItem() || mat.isAir()) {
         return;
      }
      synchronized (this) {
         if (slotNumber == 1) {
            this.ensurePrimaryAccount(player.getUniqueId());
         }
         PlayerBank b = this.playerBanks.get(player.getUniqueId());
         SubAccount a = b == null ? null : b.subAccounts.get(slotNumber);
         if (a != null) {
            a.icon = mat;
            this.markPlayerBankDirtyAndSync(player.getUniqueId(), b);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.3f);
            this.sendPath(player, "messages.icon-changed", "&aKonto-Icon wurde aktualisiert.");
         }
      }
      this.openSubAccountGui(player, slotNumber);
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
      this.refreshSingleClanBankFromDb(ctx.clanKey);
      ClanBank bank = this.clanBanks.computeIfAbsent(ctx.clanKey, k -> new ClanBank());
      MenuHolder holder = this.createFramedMenu(45, "&8&l🏰 &6&lCLAN-KONTO: &r" + ctx.clanTag);

      // Top Center (Slot 4): Clan Account Overview
      this.put(holder, 4, this.makeItem(Material.GOLD_BLOCK, "&6&lClan-Konto &r" + ctx.clanTag, List.of(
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

      this.put(holder, 22, this.makeItem(Material.BOOK, "&f&lClan-Konto Verlauf &8(" + bank.history.size() + ")", List.of(
         "&8&m------------------------",
         "&7Gespeicherte Buchungen: &f" + bank.history.size(),
         "&7Neueste oben links, älteste unten rechts.",
         "&8&m------------------------",
         "&a▸ Klick zum Öffnen des Verlaufs-GUI"
      ), false), (p, click) -> this.openHistoryGui(
         p,
         ctx.clanTag,
         bank.history,
         0,
         () -> this.openClanKontoGui(p)
      ));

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
      this.openAmountPickerGui(player, mode, player.getUniqueId(), slotA, slotB);
   }

   private void openAmountPickerGui(Player player, AmountMode mode, UUID ownerId, int slotA, int slotB) {
      UUID effectiveOwner = ownerId == null ? player.getUniqueId() : ownerId;
      double available = this.availableSourceBalance(player, effectiveOwner, mode, slotA);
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
         ), false), (p, click) -> this.executeAmountAction(p, mode, effectiveOwner, slotA, slotB, amt));
      }

      double half = round2(available / 2.0);
      this.put(holder, 14, this.makeItem(Material.GOLD_INGOT, "&a&l50% &8(" + this.formatMoney(half) + ")", List.of(
         "&7Die Hälfte des verfügbaren Betrags."
      ), false), (p, click) -> this.executeAmountAction(p, mode, effectiveOwner, slotA, slotB, half));

      this.put(holder, 15, this.makeItem(Material.GOLD_BLOCK, "&6&lAlles &8(" + this.formatMoney(available) + ")", List.of(
         "&7Gesamtes verfügbares Guthaben."
      ), true), (p, click) -> this.executeAmountAction(p, mode, effectiveOwner, slotA, slotB, available));

      this.put(holder, 16, this.makeItem(Material.OAK_SIGN, "&b&lEigener Betrag", List.of(
         "&7Schreibe einen beliebigen Betrag",
         "&7in den Chat (z. B. &f2500&7, &f5k&7, &f1.5m&7)."
      ), false), (p, click) -> {
         p.closeInventory();
         this.activePrompts.put(p.getUniqueId(), new ChatPrompt(PromptKind.AMOUNT, mode, effectiveOwner, slotA, slotB, System.currentTimeMillis() + 45000L));
         this.sendPath(p, "messages.prompt-amount", "&aSchreibe den gewünschten Betrag in den Chat &7(z. B. &f500&7, &f10k&7, &f1.5m &7oder &cabbrechen&7).");
      });

      this.put(holder, 31, this.makeItem(Material.ARROW, "&7« Zurück", List.of(), false), (p, click) -> {
         if (mode == AmountMode.CLAN_DEPOSIT || mode == AmountMode.CLAN_WITHDRAW) {
            this.openClanKontoGui(p);
         } else {
            this.openSubAccountGui(p, effectiveOwner, slotA);
         }
      });

      player.openInventory(holder.inventory);
   }

   private double availableSourceBalance(Player player, UUID ownerId, AmountMode mode, int slotA) {
      EconomyService eco = this.plugin.getEconomyService();
      return switch (mode) {
         case SUB_DEPOSIT, CLAN_DEPOSIT -> eco == null ? 0.0 : round2(Math.max(0.0, eco.balance(player)));
         case SUB_WITHDRAW, SUB_TRANSFER -> {
            PlayerBank b = this.playerBanks.get(ownerId);
            SubAccount a = b == null ? null : b.subAccounts.get(slotA);
            yield a == null ? 0.0 : round2(Math.max(0.0, a.balance));
         }
         case CLAN_WITHDRAW -> {
            ClanContext ctx = this.resolveClanContext(player);
            yield ctx == null ? 0.0 : this.getClanBalance(ctx.clanKey);
         }
      };
   }

   private void executeAmountAction(Player player, AmountMode mode, UUID ownerId, int slotA, int slotB, double amount) {
      UUID effectiveOwner = ownerId == null ? player.getUniqueId() : ownerId;
      switch (mode) {
         case SUB_DEPOSIT -> {
            this.depositToAccount(player, effectiveOwner, slotA, amount);
            this.openSubAccountGui(player, effectiveOwner, slotA);
         }
         case SUB_WITHDRAW -> {
            this.withdrawFromAccount(player, effectiveOwner, slotA, amount);
            this.openSubAccountGui(player, effectiveOwner, slotA);
         }
         case SUB_TRANSFER -> {
            this.transferBetweenSubAccounts(player, slotA, slotB, amount);
            this.openSubAccountGui(player, player.getUniqueId(), slotA);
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
      this.activePrompts.put(player.getUniqueId(), new ChatPrompt(PromptKind.RENAME, null, player.getUniqueId(), slotNumber, 0, System.currentTimeMillis() + 45000L));
      this.sendPath(player, "messages.prompt-rename", "&aSchreibe den neuen Kontonamen in den Chat &7(max. 24 Zeichen oder &cabbrechen&7).");
   }

   private void startAddMemberPrompt(Player owner, int slotNumber) {
      owner.closeInventory();
      this.activePrompts.put(owner.getUniqueId(), new ChatPrompt(PromptKind.ADD_MEMBER, null, owner.getUniqueId(), slotNumber, 0, System.currentTimeMillis() + 45000L));
      this.sendPath(owner, "messages.prompt-member", "&aSchreibe den Spielernamen zum Hinzufügen in den Chat &7(oder &cabbrechen&7).");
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
            if (prompt.kind == PromptKind.ADD_MEMBER) {
               this.openMembersGui(player, prompt.slotA, 0);
            } else if (prompt.kind == PromptKind.ICON_SEARCH) {
               this.openIconPickerGui(player, prompt.slotA, 0, "");
            } else if (prompt.mode == AmountMode.CLAN_DEPOSIT || prompt.mode == AmountMode.CLAN_WITHDRAW) {
               this.openClanKontoGui(player);
            } else {
               this.openSubAccountGui(player, prompt.ownerId, prompt.slotA);
            }
            return;
         }

         if (prompt.kind == PromptKind.ICON_SEARCH) {
            String query = (raw.equalsIgnoreCase("all") || raw.equalsIgnoreCase("alle") || raw.equalsIgnoreCase("reset")) ? "" : raw;
            this.openIconPickerGui(player, prompt.slotA, 0, query);
            return;
         }

         if (prompt.kind == PromptKind.ADD_MEMBER) {
            Player exactOnline = Bukkit.getPlayerExact(raw);
            OfflinePlayer target = exactOnline;
            if (target == null) {
               OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(raw);
               if (cached != null && (cached.hasPlayedBefore() || cached.isOnline())) {
                  target = cached;
               }
            }
            if (target == null) {
               this.send(player, this.formattedText("messages.member-not-found",
                  "&cSpieler &e%player% &cwurde nicht gefunden (muss mindestens einmal auf dem Server gewesen sein).",
                  "%player%", raw));
            } else {
               this.addAccountMember(player, prompt.slotA, target);
            }
            this.openMembersGui(player, prompt.slotA);
            return;
         }

         if (prompt.kind == PromptKind.RENAME) {
            String clean = validateAccountName(raw);
            if (clean == null) {
               this.send(player, "&cDer Kontoname muss zwischen 1 und 24 Zeichen lang sein.");
               this.openSubAccountGui(player, player.getUniqueId(), prompt.slotA);
               return;
            }
            synchronized (this) {
               if (prompt.slotA == 1) {
                  this.ensurePrimaryAccount(player.getUniqueId());
               }
               PlayerBank b = this.playerBanks.get(player.getUniqueId());
               SubAccount a = b == null ? null : b.subAccounts.get(prompt.slotA);
               if (a != null) {
                  a.name = clean;
                  this.markPlayerBankDirtyAndSync(player.getUniqueId(), b);
                  this.send(player, this.formattedText("messages.renamed", "&aKonto wurde in &f%name% &aumbenannt.", "%name%", clean));
               }
            }
            this.openSubAccountGui(player, player.getUniqueId(), prompt.slotA);
            return;
         }

         // PromptKind.AMOUNT
         double amount;
         try {
            amount = CompactAmountParser.parse(raw).doubleValue();
         } catch (Exception ex) {
            this.sendPath(player, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag größer als 0 an (z. B. 500, 2.5k, 1m).");
            this.openAmountPickerGui(player, prompt.mode, prompt.ownerId, prompt.slotA, prompt.slotB);
            return;
         }
         this.executeAmountAction(player, prompt.mode, prompt.ownerId, prompt.slotA, prompt.slotB, amount);
      });
   }

   @EventHandler
   public void onPlayerJoin(org.bukkit.event.player.PlayerJoinEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      UUID id = event.getPlayer().getUniqueId();
      String currentName = event.getPlayer().getName();
      if (currentName == null || currentName.isBlank()) {
         return;
      }
      synchronized (this) {
         for (Map.Entry<UUID, PlayerBank> bankEntry : this.playerBanks.entrySet()) {
            PlayerBank bank = bankEntry.getValue();
            boolean changed = false;
            for (SubAccount acc : bank.subAccounts.values()) {
               if (acc.members.containsKey(id) && !currentName.equals(acc.members.get(id))) {
                  acc.members.put(id, currentName);
                  changed = true;
               }
            }
            if (changed) {
               this.markPlayerBankDirtyAndSync(bankEntry.getKey(), bank);
            }
         }
      }
   }

   @EventHandler
   public void onQuit(PlayerQuitEvent event) {
      this.activePrompts.remove(event.getPlayer().getUniqueId());
   }

   // -------------------------------------------------------------------------
   // Commands (/konto, /bank, /konten, /bankadmin, /kontoadmin)
   // -------------------------------------------------------------------------

   static final List<String> BANKADMIN_PLAYER_ACTIONS = List.of(
      "info", "gui", "set", "give", "take", "reset", "unlock", "lock",
      "rename", "icon", "members", "addmember", "removemember", "history", "clearhistory"
   );

   static final List<String> BANKADMIN_CLAN_ACTIONS = List.of(
      "info", "set", "give", "take", "reset", "history", "clearhistory"
   );

   private static final java.util.Set<String> BANKADMIN_PLAYER_ONLY_ACTIONS = java.util.Set.of(
      "gui", "open", "unlock", "lock", "rename", "icon", "members", "addmember", "removemember"
   );

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Konto-System ist derzeit deaktiviert.");
         return true;
      }

      if (command != null && command.getName().equalsIgnoreCase("bankadmin")) {
         return this.handleBankAdminCommand(sender, args);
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
            this.send(player, "&6&lClan-Konto &r" + ctx.clanTag + "&6: &e&l" + this.formatMoney(this.getClanBalance(ctx.clanKey))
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
      double walletBal = eco == null ? 0.0 : eco.balance(player);
      this.ensurePrimaryAccount(player.getUniqueId());
      double bankTotal = this.getSubAccountsTotal(player.getUniqueId());
      this.send(player, "&6&lDeine Bank-Übersicht:");
      this.send(player, "&7• Bargeld (Economy & Tab): &e&l" + this.formatMoney(walletBal));
      PlayerBank bank = this.playerBanks.get(player.getUniqueId());
      if (bank != null) {
         for (SubAccount acc : bank.subAccounts.values()) {
            this.send(player, "&7• #" + acc.slotNumber + " " + acc.name + ": &a&l" + this.formatMoney(acc.balance)
               + (acc.members.isEmpty() ? "" : " &8(" + acc.members.size() + " Mitglieder)"));
         }
      }
      this.send(player, "&7• Gesamtvermögen: &6&l" + this.formatMoney(round2(walletBal + bankTotal)));
   }

   private void handleDirectSubTransaction(Player player, String[] args, boolean deposit) {
      String cmdLabel = deposit ? "einzahlen" : "auszahlen";
      if (args.length < 3) {
         this.send(player, "&7Verwendung: &f/konto " + cmdLabel + " <Konto-Nr 1-" + (1 + this.getMaxExtraAccounts()) + "> <Betrag>");
         return;
      }
      int slot;
      try {
         slot = Integer.parseInt(args[1]);
      } catch (NumberFormatException ex) {
         this.send(player, "&cUngültige Konto-Nummer. Nutze 1 bis " + (1 + this.getMaxExtraAccounts()) + ".");
         return;
      }
      if (slot == 1) {
         this.ensurePrimaryAccount(player.getUniqueId());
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

   private boolean isClanBankAdminAvailable() {
      ClanFeature cf = this.plugin.getClanFeature();
      return cf != null && cf.isEnabled() && this.isClanKontoEnabled();
   }

   private boolean handleBankAdminCommand(CommandSender sender, String[] args) {
      if (!PermissionUtil.hasSystemPermission(this.plugin, sender, ADMIN_PERMISSION)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return true;
      }
      if (args == null || args.length == 0 || args[0].equalsIgnoreCase("help")) {
         this.sendBankAdminHelp(sender);
         return true;
      }
      String first = args[0];
      if (first.equalsIgnoreCase("reload")) {
         this.reloadFeature();
         this.sendPath(sender, "messages.reloaded", "&aKonto-Konfiguration wurde neu geladen.");
         return true;
      }
      if (first.equalsIgnoreCase("sync")) {
         this.bindExternalDatabases();
         Bukkit.getScheduler().runTaskAsynchronously(this.plugin, this::pollRemoteDatabases);
         this.send(sender, "&aDatenbank-Synchronisation für &e/konto &aund &e/clan konto &awurde angestoßen.");
         return true;
      }

      boolean clanAvail = this.isClanBankAdminAvailable();
      ClanFeature cf = this.plugin.getClanFeature();

      // Explizite Präfixe clan:<Name> oder player:<Name>
      if (first.regionMatches(true, 0, "clan:", 0, 5)) {
         if (!clanAvail || cf == null) {
            this.send(sender, "&cDas Clan-Konto-System ist derzeit nicht aktiv.");
            return true;
         }
         String clanQuery = first.substring(5).trim();
         ClanFeature.ClanBankTarget clanTarget = cf.findClanBankTarget(clanQuery);
         if (clanTarget == null) {
            this.send(sender, "&cClan &e" + clanQuery + " &cwurde nicht gefunden.");
            return true;
         }
         return this.handleBankAdminClan(sender, clanTarget, args);
      }

      boolean forcePlayer = first.regionMatches(true, 0, "player:", 0, 7);
      String query = forcePlayer ? first.substring(7).trim() : first.trim();

      OfflinePlayer resolvedPlayer = this.resolveAdminOfflinePlayer(query);
      ClanFeature.ClanBankTarget resolvedClan = (!forcePlayer && clanAvail && cf != null) ? cf.findClanBankTarget(query) : null;

      if (resolvedPlayer != null && resolvedClan != null) {
         // Bei Namensgleichheit entscheidet die gewählte Aktion (oder Online-Spieler > Clan)
         String nextAct = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "";
         if (BANKADMIN_PLAYER_ONLY_ACTIONS.contains(nextAct) || resolvedPlayer.isOnline()) {
            return this.handleBankAdminPlayer(sender, resolvedPlayer, args);
         }
         return this.handleBankAdminClan(sender, resolvedClan, args);
      }
      if (resolvedClan != null) {
         return this.handleBankAdminClan(sender, resolvedClan, args);
      }
      if (resolvedPlayer != null) {
         return this.handleBankAdminPlayer(sender, resolvedPlayer, args);
      }

      this.send(sender, clanAvail
         ? "&cKein Spieler oder Clan mit dem Namen &e" + query + " &cgefunden."
         : "&cSpieler &e" + query + " &cwurde nicht gefunden (muss mindestens einmal auf dem Server gewesen sein).");
      return true;
   }

   private void sendBankAdminHelp(CommandSender sender) {
      boolean clanAvail = this.isClanBankAdminAvailable();
      this.send(sender, "&6&lBankAdmin-Befehle &8(/bankadmin):");
      sender.sendMessage(this.colorize(" &8▪ &f/bankadmin <Spieler> <info|gui>"));
      sender.sendMessage(this.colorize(" &8▪ &f/bankadmin <Spieler> <set|give|take> <Slot 1-" + (1 + this.getMaxExtraAccounts()) + "> <Betrag>"));
      sender.sendMessage(this.colorize(" &8▪ &f/bankadmin <Spieler> reset [Slot|all]"));
      sender.sendMessage(this.colorize(" &8▪ &f/bankadmin <Spieler> <unlock|lock> <Slot 2-" + (1 + this.getMaxExtraAccounts()) + "> [force]"));
      sender.sendMessage(this.colorize(" &8▪ &f/bankadmin <Spieler> <rename|icon> <Slot> <Wert>"));
      sender.sendMessage(this.colorize(" &8▪ &f/bankadmin <Spieler> <members|addmember|removemember> <Slot> [Spieler]"));
      sender.sendMessage(this.colorize(" &8▪ &f/bankadmin <Spieler> <history|clearhistory> <Slot>"));
      if (clanAvail) {
         sender.sendMessage(this.colorize(" &8▪ &e/bankadmin <ClanName> <info|set|give|take|reset|history|clearhistory> [Betrag]"));
      }
      sender.sendMessage(this.colorize(" &8▪ &f/bankadmin <reload|sync>"));
   }

   private OfflinePlayer resolveAdminOfflinePlayer(String rawName) {
      if (rawName == null || rawName.isBlank()) {
         return null;
      }
      Player exactOnline = Bukkit.getPlayerExact(rawName);
      if (exactOnline != null) {
         return exactOnline;
      }
      try {
         UUID uid = UUID.fromString(rawName);
         OfflinePlayer byId = Bukkit.getOfflinePlayer(uid);
         if (byId.hasPlayedBefore() || byId.isOnline() || this.playerBanks.containsKey(uid)) {
            return byId;
         }
      } catch (IllegalArgumentException ignored) {
      }
      OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(rawName);
      if (cached != null && (cached.hasPlayedBefore() || cached.isOnline() || this.playerBanks.containsKey(cached.getUniqueId()))) {
         return cached;
      }
      for (UUID uid : this.playerBanks.keySet()) {
         OfflinePlayer op = Bukkit.getOfflinePlayer(uid);
         if (op.getName() != null && op.getName().equalsIgnoreCase(rawName)) {
            return op;
         }
      }
      return null;
   }

   private boolean handleBankAdminClan(CommandSender sender, ClanFeature.ClanBankTarget clan, String[] args) {
      this.refreshSingleClanBankFromDb(clan.clanKey());
      String action = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "info";
      String label = clan.formattedTag() + " &8(&e" + clan.clanName() + "&8)";

      switch (action) {
         case "info" -> {
            ClanBank bank = this.clanBanks.get(clan.clanKey().toLowerCase(Locale.ROOT));
            double bal = bank == null ? 0.0 : round2(Math.max(0.0, bank.balance));
            int histCount = bank == null ? 0 : bank.history.size();
            this.send(sender, "&6&lClan-Konto " + label + "&6:");
            sender.sendMessage(this.colorize(" &8▪ &7Guthaben: &e&l" + this.formatMoney(bal)));
            sender.sendMessage(this.colorize(" &8▪ &7Verlaufseinträge: &f" + histCount));
            if (bank != null && !bank.history.isEmpty()) {
               sender.sendMessage(this.colorize(" &8▪ &7Letzte Buchung: " + bank.history.get(bank.history.size() - 1)));
            }
            return true;
         }
         case "set", "give", "add", "take", "remove" -> {
            if (args.length < 3) {
               this.send(sender, "&7Verwendung: &f/bankadmin " + clan.clanName() + " " + action + " <Betrag>");
               return true;
            }
            double amt;
            try {
               amt = CompactAmountParser.parse(args[2]).doubleValue();
            } catch (Exception ex) {
               this.sendPath(sender, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag an (z. B. 500, 10k, 1.5m).");
               return true;
            }
            if (!Double.isFinite(amt) || amt < 0.0 || (!action.equals("set") && amt <= 0.0)) {
               this.sendPath(sender, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag an.");
               return true;
            }
            double updated;
            if (action.equals("set")) {
               updated = this.adminSetClanBalance(clan.clanKey(), amt, sender.getName());
            } else if (action.equals("give") || action.equals("add")) {
               updated = this.adminModifyClanBalance(clan.clanKey(), amt, sender.getName());
            } else {
               updated = this.adminModifyClanBalance(clan.clanKey(), -amt, sender.getName());
            }
            if (updated < 0.0) {
               this.send(sender, "&cClan-Konto konnte nicht aktualisiert werden.");
               return true;
            }
            this.send(sender, "&aClan-Konto von " + label + " &aaktualisiert. Neuer Stand: &e&l" + this.formatMoney(updated));
            return true;
         }
         case "reset" -> {
            double updated = this.adminSetClanBalance(clan.clanKey(), 0.0, sender.getName());
            if (updated < 0.0) {
               this.send(sender, "&cClan-Konto konnte nicht zurückgesetzt werden.");
               return true;
            }
            this.send(sender, "&aClan-Konto von " + label + " &awurde auf &e" + this.formatMoney(0.0) + " &azurückgesetzt.");
            return true;
         }
         case "history", "verlauf" -> {
            if (sender instanceof Player adminPlayer) {
               this.openAdminClanHistoryGui(adminPlayer, clan.clanKey(), clan.formattedTag());
            } else {
               ClanBank bank = this.clanBanks.get(clan.clanKey().toLowerCase(Locale.ROOT));
               List<String> hist = bank == null ? List.of() : bank.history;
               this.send(sender, "&6&lClan-Konto Verlauf " + label + " &8(" + hist.size() + " Einträge):");
               int start = Math.max(0, hist.size() - 15);
               for (int i = hist.size() - 1; i >= start; i--) {
                  sender.sendMessage(this.colorize(" &8• " + hist.get(i)));
               }
            }
            return true;
         }
         case "clearhistory" -> {
            synchronized (this) {
               ClanBank bank = this.clanBanks.computeIfAbsent(clan.clanKey().toLowerCase(Locale.ROOT), k -> new ClanBank());
               int count = bank.history.size();
               bank.history.clear();
               this.markClanBankDirtyAndSync(clan.clanKey(), bank);
               this.send(sender, "&aVerlauf von " + label + " &ageleert &8(" + count + " Einträge entfernt)&a.");
            }
            return true;
         }
         default -> {
            this.send(sender, "&7Verwendung: &f/bankadmin " + clan.clanName() + " <info|set|give|take|reset|history|clearhistory> [Betrag]");
            return true;
         }
      }
   }

   private boolean handleBankAdminPlayer(CommandSender sender, OfflinePlayer target, String[] args) {
      UUID targetId = target.getUniqueId();
      String targetName = target.getName() != null ? target.getName() : targetId.toString().substring(0, 8);
      this.refreshSinglePlayerBankFromMpb(targetId);
      int maxSlot = 1 + this.getMaxExtraAccounts();
      String action = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "info";

      switch (action) {
         case "info" -> {
            EconomyService eco = this.plugin.getEconomyService();
            double wallet = eco == null ? 0.0 : round2(eco.balance(target));
            synchronized (this) {
               this.ensurePrimaryAccount(targetId);
               PlayerBank bank = this.playerBanks.get(targetId);
               double bankTotal = this.getSubAccountsTotal(targetId);
               this.send(sender, "&6&lBank-Übersicht von &e" + targetName + "&6:");
               sender.sendMessage(this.colorize(" &8▪ &7Bargeld (Economy & Tab): &e&l" + this.formatMoney(wallet)));
               if (bank != null) {
                  for (SubAccount acc : bank.subAccounts.values()) {
                     String memberNote = acc.members.isEmpty() ? "" : " &8│ &7Mitglieder: &b" + String.join(", ", acc.members.values());
                     sender.sendMessage(this.colorize(" &8▪ &f#" + acc.slotNumber + " " + acc.name
                        + " &8[&7" + acc.icon.name() + "&8]: &a&l" + this.formatMoney(acc.balance) + memberNote));
                  }
               }
               sender.sendMessage(this.colorize(" &8▪ &7Bank-Konten Gesamt: &a&l" + this.formatMoney(bankTotal)
                  + " &8│ &7Gesamtvermögen: &6&l" + this.formatMoney(round2(wallet + bankTotal))));
            }
            return true;
         }
         case "gui", "open" -> {
            if (!(sender instanceof Player adminPlayer)) {
               this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
               return true;
            }
            this.openAdminPlayerBankGui(adminPlayer, targetId, targetName);
            return true;
         }
         case "set", "give", "add", "take", "remove" -> {
            if (args.length < 4) {
               this.send(sender, "&7Verwendung: &f/bankadmin " + targetName + " " + action + " <Slot 1-" + maxSlot + "> <Betrag>");
               return true;
            }
            Integer slot = this.parseAdminSlot(sender, args[2], 1, maxSlot);
            if (slot == null) {
               return true;
            }
            double amt;
            try {
               amt = CompactAmountParser.parse(args[3]).doubleValue();
            } catch (Exception ex) {
               this.sendPath(sender, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag an (z. B. 500, 10k, 1.5m).");
               return true;
            }
            if (!Double.isFinite(amt) || amt < 0.0 || (!action.equals("set") && amt <= 0.0)) {
               this.sendPath(sender, "messages.invalid-amount", "&cBitte gib einen gültigen Betrag an.");
               return true;
            }
            synchronized (this) {
               if (slot == 1) {
                  this.ensurePrimaryAccount(targetId);
               }
               PlayerBank bank = this.playerBanks.get(targetId);
               SubAccount acc = bank == null ? null : bank.subAccounts.get(slot);
               if (acc == null) {
                  this.send(sender, "&c" + targetName + " hat Konto #" + slot + " nicht freigeschaltet. Nutze &f/bankadmin " + targetName + " unlock " + slot + "&c.");
                  return true;
               }
               double prev = acc.balance;
               double next;
               if (action.equals("set")) {
                  next = round2(Math.max(0.0, amt));
                  double diff = round2(next - prev);
                  String sign = diff >= 0.0 ? "&a+" + this.formatMoney(diff) : "&c-" + this.formatMoney(Math.abs(diff));
                  acc.balance = next;
                  acc.addHistory(this.historyLine(sign + " &7(Admin-Set: &f" + this.formatMoney(next) + " &7durch &e" + sender.getName() + "&7)"), this.maxHistory());
               } else if (action.equals("give") || action.equals("add")) {
                  next = round2(acc.balance + amt);
                  acc.balance = next;
                  acc.addHistory(this.historyLine("&a+" + this.formatMoney(amt) + " &7(Admin durch &e" + sender.getName() + "&7)"), this.maxHistory());
               } else {
                  next = round2(Math.max(0.0, acc.balance - amt));
                  double actual = round2(prev - next);
                  acc.balance = next;
                  acc.addHistory(this.historyLine("&c-" + this.formatMoney(actual) + " &7(Admin durch &e" + sender.getName() + "&7)"), this.maxHistory());
               }
               this.markPlayerBankDirtyAndSync(targetId, bank);
               this.send(sender, "&aKonto &f#" + slot + " (" + acc.name + ") &avon &e" + targetName + " &aaktualisiert. Neuer Stand: &e&l" + this.formatMoney(next));
            }
            return true;
         }
         case "reset" -> {
            String slotArg = args.length >= 3 ? args[2] : "all";
            synchronized (this) {
               this.ensurePrimaryAccount(targetId);
               PlayerBank bank = this.playerBanks.get(targetId);
               if (slotArg.equalsIgnoreCase("all")) {
                  int count = 0;
                  for (SubAccount acc : bank.subAccounts.values()) {
                     double prev = acc.balance;
                     acc.balance = 0.0;
                     acc.addHistory(this.historyLine("&c-" + this.formatMoney(prev) + " &7(Admin-Reset durch &e" + sender.getName() + "&7)"), this.maxHistory());
                     count++;
                  }
                  this.markPlayerBankDirtyAndSync(targetId, bank);
                  this.send(sender, "&aAlle &e" + count + " &aBank-Konten von &e" + targetName + " &awurden auf &e" + this.formatMoney(0.0) + " &azurückgesetzt.");
                  return true;
               }
               Integer slot = this.parseAdminSlot(sender, slotArg, 1, maxSlot);
               if (slot == null) {
                  return true;
               }
               SubAccount acc = bank.subAccounts.get(slot);
               if (acc == null) {
                  this.send(sender, "&c" + targetName + " hat Konto #" + slot + " nicht freigeschaltet.");
                  return true;
               }
               double prev = acc.balance;
               acc.balance = 0.0;
               acc.addHistory(this.historyLine("&c-" + this.formatMoney(prev) + " &7(Admin-Reset durch &e" + sender.getName() + "&7)"), this.maxHistory());
               this.markPlayerBankDirtyAndSync(targetId, bank);
               this.send(sender, "&aKonto &f#" + slot + " (" + acc.name + ") &avon &e" + targetName + " &awurde auf &e" + this.formatMoney(0.0) + " &azurückgesetzt.");
            }
            return true;
         }
         case "unlock" -> {
            if (args.length < 3) {
               this.send(sender, "&7Verwendung: &f/bankadmin " + targetName + " unlock <Slot 2-" + maxSlot + ">");
               return true;
            }
            Integer slot = this.parseAdminSlot(sender, args[2], 2, maxSlot);
            if (slot == null) {
               return true;
            }
            synchronized (this) {
               this.ensurePrimaryAccount(targetId);
               PlayerBank bank = this.playerBanks.get(targetId);
               if (bank.subAccounts.containsKey(slot)) {
                  this.send(sender, "&e" + targetName + " &chat Konto #" + slot + " bereits freigeschaltet.");
                  return true;
               }
               UnlockPrice price = this.getUnlockPrice(slot);
               SubAccount created = new SubAccount(slot, price.defaultName(), price.defaultIcon(), 0.0);
               created.addHistory(this.historyLine("&aFreigeschaltet durch Admin &e" + sender.getName()), this.maxHistory());
               bank.subAccounts.put(slot, created);
               this.markPlayerBankDirtyAndSync(targetId, bank);
               this.send(sender, "&aKonto &f#" + slot + " (" + created.name + ") &awurde für &e" + targetName + " &akostenlos freigeschaltet.");
            }
            return true;
         }
         case "lock" -> {
            if (args.length < 3) {
               this.send(sender, "&7Verwendung: &f/bankadmin " + targetName + " lock <Slot 2-" + maxSlot + "> [force]");
               return true;
            }
            Integer slot = this.parseAdminSlot(sender, args[2], 2, maxSlot);
            if (slot == null) {
               return true;
            }
            boolean force = args.length >= 4 && args[3].equalsIgnoreCase("force");
            synchronized (this) {
               PlayerBank bank = this.playerBanks.get(targetId);
               SubAccount acc = bank == null ? null : bank.subAccounts.get(slot);
               if (acc == null) {
                  this.send(sender, "&c" + targetName + " hat Konto #" + slot + " nicht freigeschaltet.");
                  return true;
               }
               if (acc.balance > 0.0 && !force) {
                  this.send(sender, "&cAuf Konto #" + slot + " liegen noch &e" + this.formatMoney(acc.balance)
                     + "&c! Nutze &f/bankadmin " + targetName + " lock " + slot + " force &czum endgültigen Sperren.");
                  return true;
               }
               bank.subAccounts.remove(slot);
               this.markPlayerBankDirtyAndSync(targetId, bank);
               this.send(sender, "&cKonto &f#" + slot + " (" + acc.name + ") &cvon &e" + targetName + " &cwurde gesperrt/entfernt.");
            }
            return true;
         }
         case "rename" -> {
            if (args.length < 4) {
               this.send(sender, "&7Verwendung: &f/bankadmin " + targetName + " rename <Slot 1-" + maxSlot + "> <NeuerName>");
               return true;
            }
            Integer slot = this.parseAdminSlot(sender, args[2], 1, maxSlot);
            if (slot == null) {
               return true;
            }
            String rawNewName = String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length));
            String clean = validateAccountName(rawNewName);
            if (clean == null) {
               this.send(sender, "&cDer Kontoname muss zwischen 1 und 24 Zeichen lang sein.");
               return true;
            }
            synchronized (this) {
               if (slot == 1) {
                  this.ensurePrimaryAccount(targetId);
               }
               PlayerBank bank = this.playerBanks.get(targetId);
               SubAccount acc = bank == null ? null : bank.subAccounts.get(slot);
               if (acc == null) {
                  this.send(sender, "&c" + targetName + " hat Konto #" + slot + " nicht freigeschaltet.");
                  return true;
               }
               acc.name = clean;
               this.markPlayerBankDirtyAndSync(targetId, bank);
               this.send(sender, "&aKonto #" + slot + " von &e" + targetName + " &awurde in &f" + clean + " &aumbenannt.");
            }
            return true;
         }
         case "icon" -> {
            if (args.length < 4) {
               this.send(sender, "&7Verwendung: &f/bankadmin " + targetName + " icon <Slot 1-" + maxSlot + "> <Material>");
               return true;
            }
            Integer slot = this.parseAdminSlot(sender, args[2], 1, maxSlot);
            if (slot == null) {
               return true;
            }
            Material mat = safeMatchIconMaterial(args[3].toUpperCase(Locale.ROOT), null);
            if (mat == null) {
               this.send(sender, "&cUngültiges Item-Material: &e" + args[3]);
               return true;
            }
            synchronized (this) {
               if (slot == 1) {
                  this.ensurePrimaryAccount(targetId);
               }
               PlayerBank bank = this.playerBanks.get(targetId);
               SubAccount acc = bank == null ? null : bank.subAccounts.get(slot);
               if (acc == null) {
                  this.send(sender, "&c" + targetName + " hat Konto #" + slot + " nicht freigeschaltet.");
                  return true;
               }
               acc.icon = mat;
               this.markPlayerBankDirtyAndSync(targetId, bank);
               this.send(sender, "&aIcon von Konto #" + slot + " (&e" + targetName + "&a) auf &f" + mat.name() + " &agesetzt.");
            }
            return true;
         }
         case "members" -> {
            if (args.length < 3) {
               this.send(sender, "&7Verwendung: &f/bankadmin " + targetName + " members <Slot 1-" + maxSlot + ">");
               return true;
            }
            Integer slot = this.parseAdminSlot(sender, args[2], 1, maxSlot);
            if (slot == null) {
               return true;
            }
            synchronized (this) {
               if (slot == 1) {
                  this.ensurePrimaryAccount(targetId);
               }
               PlayerBank bank = this.playerBanks.get(targetId);
               SubAccount acc = bank == null ? null : bank.subAccounts.get(slot);
               if (acc == null) {
                  this.send(sender, "&c" + targetName + " hat Konto #" + slot + " nicht freigeschaltet.");
                  return true;
               }
               if (acc.members.isEmpty()) {
                  this.send(sender, "&7Konto &f#" + slot + " (" + acc.name + ") &7von &e" + targetName + " &7hat keine hinzugefügten Mitglieder.");
               } else {
                  this.send(sender, "&bMitglieder von &f#" + slot + " (" + acc.name + ") &7(&e" + targetName + "&7, " + acc.members.size() + "): &f"
                     + String.join(", ", acc.members.values()));
               }
            }
            return true;
         }
         case "addmember" -> {
            if (args.length < 4) {
               this.send(sender, "&7Verwendung: &f/bankadmin " + targetName + " addmember <Slot 1-" + maxSlot + "> <Mitglied>");
               return true;
            }
            Integer slot = this.parseAdminSlot(sender, args[2], 1, maxSlot);
            if (slot == null) {
               return true;
            }
            OfflinePlayer member = this.resolveAdminOfflinePlayer(args[3]);
            if (member == null || member.getUniqueId() == null) {
               this.send(sender, "&cSpieler &e" + args[3] + " &cwurde nicht gefunden.");
               return true;
            }
            if (member.getUniqueId().equals(targetId)) {
               this.send(sender, "&cDer Kontoinhaber kann nicht zusätzlich als Mitglied hinzugefügt werden.");
               return true;
            }
            String mName = member.getName() != null ? member.getName() : member.getUniqueId().toString().substring(0, 8);
            synchronized (this) {
               if (slot == 1) {
                  this.ensurePrimaryAccount(targetId);
               }
               PlayerBank bank = this.playerBanks.get(targetId);
               SubAccount acc = bank == null ? null : bank.subAccounts.get(slot);
               if (acc == null) {
                  this.send(sender, "&c" + targetName + " hat Konto #" + slot + " nicht freigeschaltet.");
                  return true;
               }
               if (acc.members.containsKey(member.getUniqueId())) {
                  this.send(sender, "&e" + mName + " &chat bereits Zugriff auf Konto #" + slot + " von &e" + targetName + "&c.");
                  return true;
               }
               acc.members.put(member.getUniqueId(), mName);
               acc.addHistory(this.historyLine("&b+Mitglied: &f" + mName + " &7(Admin: &e" + sender.getName() + "&7)"), this.maxHistory());
               this.markPlayerBankDirtyAndSync(targetId, bank);
               this.send(sender, "&aSpieler &e" + mName + " &awurde zu Konto #" + slot + " (&f" + acc.name + "&a) von &e" + targetName + " &ahinzugefügt.");
            }
            return true;
         }
         case "removemember" -> {
            if (args.length < 4) {
               this.send(sender, "&7Verwendung: &f/bankadmin " + targetName + " removemember <Slot 1-" + maxSlot + "> <Mitglied>");
               return true;
            }
            Integer slot = this.parseAdminSlot(sender, args[2], 1, maxSlot);
            if (slot == null) {
               return true;
            }
            synchronized (this) {
               PlayerBank bank = this.playerBanks.get(targetId);
               SubAccount acc = bank == null ? null : bank.subAccounts.get(slot);
               if (acc == null) {
                  this.send(sender, "&c" + targetName + " hat Konto #" + slot + " nicht freigeschaltet.");
                  return true;
               }
               UUID foundId = null;
               String foundName = null;
               OfflinePlayer resolvedTarget = this.resolveAdminOfflinePlayer(args[3]);
               if (resolvedTarget != null && acc.members.containsKey(resolvedTarget.getUniqueId())) {
                  foundId = resolvedTarget.getUniqueId();
                  foundName = acc.members.get(foundId);
               }
               if (foundId == null) {
                  for (Map.Entry<UUID, String> e : acc.members.entrySet()) {
                     if (e.getValue().equalsIgnoreCase(args[3]) || e.getKey().toString().equalsIgnoreCase(args[3])) {
                        foundId = e.getKey();
                        foundName = e.getValue();
                        break;
                     }
                  }
               }
               if (foundId == null) {
                  this.send(sender, "&cSpieler &e" + args[3] + " &cist kein Mitglied von Konto #" + slot + " (&e" + targetName + "&c).");
                  return true;
               }
               acc.members.remove(foundId);
               acc.addHistory(this.historyLine("&c-Mitglied: &f" + foundName + " &7(Admin: &e" + sender.getName() + "&7)"), this.maxHistory());
               this.markPlayerBankDirtyAndSync(targetId, bank);
               this.send(sender, "&cSpieler &e" + foundName + " &cwurde aus Konto #" + slot + " (&f" + acc.name + "&c) von &e" + targetName + " &centfernt.");
            }
            return true;
         }
         case "history", "verlauf" -> {
            int slot = 1;
            if (args.length >= 3) {
               Integer parsed = this.parseAdminSlot(sender, args[2], 1, maxSlot);
               if (parsed == null) {
                  return true;
               }
               slot = parsed;
            }
            synchronized (this) {
               if (slot == 1) {
                  this.ensurePrimaryAccount(targetId);
               }
               PlayerBank bank = this.playerBanks.get(targetId);
               SubAccount acc = bank == null ? null : bank.subAccounts.get(slot);
               if (acc == null) {
                  this.send(sender, "&c" + targetName + " hat Konto #" + slot + " nicht freigeschaltet.");
                  return true;
               }
               if (sender instanceof Player adminPlayer) {
                  this.openHistoryGui(adminPlayer, targetName + " #" + slot + " (" + acc.name + ")", acc.history, 0,
                     () -> this.openAdminPlayerBankGui(adminPlayer, targetId, targetName));
               } else {
                  this.send(sender, "&6&lVerlauf von &e" + targetName + " &f#" + slot + " (" + acc.name + ") &8(" + acc.history.size() + "):");
                  int start = Math.max(0, acc.history.size() - 15);
                  for (int i = acc.history.size() - 1; i >= start; i--) {
                     sender.sendMessage(this.colorize(" &8• " + acc.history.get(i)));
                  }
               }
            }
            return true;
         }
         case "clearhistory" -> {
            if (args.length < 3) {
               this.send(sender, "&7Verwendung: &f/bankadmin " + targetName + " clearhistory <Slot 1-" + maxSlot + ">");
               return true;
            }
            Integer slot = this.parseAdminSlot(sender, args[2], 1, maxSlot);
            if (slot == null) {
               return true;
            }
            synchronized (this) {
               if (slot == 1) {
                  this.ensurePrimaryAccount(targetId);
               }
               PlayerBank bank = this.playerBanks.get(targetId);
               SubAccount acc = bank == null ? null : bank.subAccounts.get(slot);
               if (acc == null) {
                  this.send(sender, "&c" + targetName + " hat Konto #" + slot + " nicht freigeschaltet.");
                  return true;
               }
               int count = acc.history.size();
               acc.history.clear();
               this.markPlayerBankDirtyAndSync(targetId, bank);
               this.send(sender, "&aVerlauf von Konto #" + slot + " (&e" + targetName + "&a) geleert &8(" + count + " Einträge entfernt)&a.");
            }
            return true;
         }
         default -> {
            this.send(sender, "&7Verwendung: &f/bankadmin " + targetName + " <info|gui|set|give|take|reset|unlock|lock|rename|icon|members|addmember|removemember|history|clearhistory>");
            return true;
         }
      }
   }

   private Integer parseAdminSlot(CommandSender sender, String raw, int minSlot, int maxSlot) {
      try {
         int slot = Integer.parseInt(raw);
         if (slot < minSlot || slot > maxSlot) {
            this.send(sender, "&cUngültige Konto-Nummer. Erlaubt: &e" + minSlot + " &cbis &e" + maxSlot + "&c.");
            return null;
         }
         return slot;
      } catch (NumberFormatException ex) {
         this.send(sender, "&cUngültige Konto-Nummer. Erlaubt: &e" + minSlot + " &cbis &e" + maxSlot + "&c.");
         return null;
      }
   }

   private void openAdminPlayerBankGui(Player admin, UUID targetId, String targetName) {
      this.refreshSinglePlayerBankFromMpb(targetId);
      OfflinePlayer offlineTarget = Bukkit.getOfflinePlayer(targetId);
      EconomyService eco = this.plugin.getEconomyService();
      double walletBal = eco == null ? 0.0 : round2(eco.balance(offlineTarget));
      SubAccount primary = this.ensurePrimaryAccount(targetId);
      double bankTotal = this.getSubAccountsTotal(targetId);
      int maxExtra = this.getMaxExtraAccounts();

      MenuHolder holder = this.createFramedMenu(45, "&8&l🛡 &6&lBANK-ADMIN: &e" + targetName);
      this.put(holder, 4, this.offlinePlayerHead(targetId, "&6&l" + targetName + " &8(Admin-Ansicht)", List.of(
         "&8&m----------------------------",
         "&7Bargeld (Economy & Tab): &e&l" + this.formatMoney(walletBal),
         "&7Bank-Konten Gesamt: &a&l" + this.formatMoney(bankTotal),
         "&7Gesamtvermögen: &6&l" + this.formatMoney(round2(walletBal + bankTotal)),
         "&8&m----------------------------",
         "&7Klicke auf ein Konto für den Verlauf."
      )), null);

      int[] guiSlots = {19, 21, 23, 25};
      PlayerBank bank = this.playerBanks.get(targetId);
      for (int i = 0; i < guiSlots.length; i++) {
         int accNum = i + 1;
         if (accNum > 1 + maxExtra) {
            continue;
         }
         SubAccount sub = accNum == 1 ? primary : (bank == null ? null : bank.subAccounts.get(accNum));
         if (sub != null) {
            List<String> lore = new ArrayList<>();
            lore.add("&8&m------------------------");
            lore.add("&7Guthaben: &a&l" + this.formatMoney(sub.balance));
            lore.add("&7Mitglieder: &b" + sub.members.size()
               + (sub.members.isEmpty() ? "" : " &8(" + String.join(", ", sub.members.values()) + ")"));
            lore.add("&7Verlaufseinträge: &f" + sub.history.size());
            if (!sub.history.isEmpty()) {
               lore.add("&7Letzte Buchung:");
               lore.add("&8• " + sub.history.get(sub.history.size() - 1));
            }
            lore.add("&8&m------------------------");
            lore.add("&a▸ Klick: &fVerlauf öffnen");
            int finalAccNum = accNum;
            this.put(holder, guiSlots[i], this.makeItem(sub.icon, "&a&l" + sub.name + " &8(#" + accNum + ")", lore, accNum == 1), (p, click) -> {
               p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
               this.openHistoryGui(p, targetName + " #" + finalAccNum + " (" + sub.name + ")", sub.history, 0,
                  () -> this.openAdminPlayerBankGui(p, targetId, targetName));
            });
         } else {
            this.put(holder, guiSlots[i], this.makeItem(Material.GRAY_DYE, "&7Konto #" + accNum + " &8(Gesperrt)", List.of(
               "&7Noch nicht freigeschaltet.",
               "&7Freischalten: &f/bankadmin " + targetName + " unlock " + accNum
            ), false), null);
         }
      }

      this.put(holder, 40, this.makeItem(Material.BARRIER, "&c&lSchließen", List.of(), false), (p, click) -> p.closeInventory());
      admin.openInventory(holder.inventory);
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      boolean isAdmin = PermissionUtil.hasSystemPermission(this.plugin, sender, ADMIN_PERMISSION);
      if (command != null && command.getName().equalsIgnoreCase("bankadmin")) {
         if (!isAdmin) {
            return List.of();
         }
         return this.completeBankAdminLive(args);
      }
      List<String> unlockedSlots = new ArrayList<>();
      if (sender instanceof Player player) {
         this.ensurePrimaryAccount(player.getUniqueId());
         PlayerBank bank = this.playerBanks.get(player.getUniqueId());
         if (bank != null) {
            for (Integer slot : bank.subAccounts.keySet()) {
               unlockedSlots.add(Integer.toString(slot));
            }
         }
      }
      if (unlockedSlots.isEmpty()) {
         for (int i = 1; i <= 1 + this.getMaxExtraAccounts(); i++) {
            unlockedSlots.add(Integer.toString(i));
         }
      }
      return completeKontoArgs(args, isAdmin, unlockedSlots);
   }

   private List<String> completeBankAdminLive(String[] args) {
      boolean clanAvail = this.isClanBankAdminAvailable();
      ClanFeature cf = this.plugin.getClanFeature();

      java.util.LinkedHashSet<String> playerNames = new java.util.LinkedHashSet<>();
      for (Player online : Bukkit.getOnlinePlayers()) {
         playerNames.add(online.getName());
      }
      for (UUID uid : this.playerBanks.keySet()) {
         OfflinePlayer op = Bukkit.getOfflinePlayer(uid);
         if (op.getName() != null && !op.getName().isBlank()) {
            playerNames.add(op.getName());
         }
      }
      int offlineAdded = 0;
      for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
         if (op != null && op.getName() != null && !op.getName().isBlank()) {
            playerNames.add(op.getName());
            if (++offlineAdded >= 200) {
               break;
            }
         }
      }
      List<String> clanNames = (clanAvail && cf != null) ? cf.listAllClanNames() : List.of();

      boolean targetIsClan = false;
      List<String> unlockedSlots = new ArrayList<>();
      List<String> lockedExtraSlots = new ArrayList<>();
      List<String> slotMemberNames = new ArrayList<>();
      int maxSlot = 1 + this.getMaxExtraAccounts();

      if (args != null && args.length >= 2) {
         String first = args[0];
         if (first.regionMatches(true, 0, "clan:", 0, 5)) {
            targetIsClan = clanAvail;
         } else if (!first.regionMatches(true, 0, "player:", 0, 7)) {
            OfflinePlayer pMatch = this.resolveAdminOfflinePlayer(first);
            ClanFeature.ClanBankTarget cMatch = (clanAvail && cf != null) ? cf.findClanBankTarget(first) : null;
            targetIsClan = cMatch != null && (pMatch == null || !pMatch.isOnline());
            if (!targetIsClan && pMatch != null) {
               this.ensurePrimaryAccount(pMatch.getUniqueId());
               PlayerBank pb = this.playerBanks.get(pMatch.getUniqueId());
               for (int s = 1; s <= maxSlot; s++) {
                  if (pb != null && pb.subAccounts.containsKey(s)) {
                     unlockedSlots.add(Integer.toString(s));
                  } else if (s >= 2) {
                     lockedExtraSlots.add(Integer.toString(s));
                  }
               }
               if (args.length >= 4 && pb != null) {
                  try {
                     int slotNum = Integer.parseInt(args[2]);
                     SubAccount sa = pb.subAccounts.get(slotNum);
                     if (sa != null) {
                        slotMemberNames.addAll(sa.members.values());
                     }
                  } catch (NumberFormatException ignored) {
                  }
               }
            }
         }
      }

      if (unlockedSlots.isEmpty()) {
         unlockedSlots.add("1");
      }
      if (lockedExtraSlots.isEmpty()) {
         for (int s = 2; s <= maxSlot; s++) {
            lockedExtraSlots.add(Integer.toString(s));
         }
      }

      List<String> iconNames = (args != null && args.length == 4 && args[1].equalsIgnoreCase("icon"))
         ? allSelectableIcons().stream().map(Enum::name).toList()
         : List.of();

      return completeBankAdminArgs(
         args,
         new ArrayList<>(playerNames),
         clanNames,
         clanAvail,
         targetIsClan,
         unlockedSlots,
         lockedExtraSlots,
         slotMemberNames,
         iconNames
      );
   }

   /** Reine, testbare Tab-Complete-Logik für /bankadmin (/kontoadmin). */
   static List<String> completeBankAdminArgs(
      String[] args,
      List<String> playerNames,
      List<String> clanNames,
      boolean clanEnabled,
      boolean targetIsClan,
      List<String> unlockedSlots,
      List<String> lockedExtraSlots,
      List<String> slotMemberNames,
      List<String> iconMaterialNames
   ) {
      if (args == null || args.length == 0) {
         return List.of("help", "reload", "sync");
      }
      if (args.length == 1) {
         java.util.LinkedHashSet<String> opts = new java.util.LinkedHashSet<>();
         if (playerNames != null) {
            opts.addAll(playerNames);
         }
         if (clanEnabled && clanNames != null) {
            opts.addAll(clanNames);
         }
         opts.add("reload");
         opts.add("sync");
         opts.add("help");
         return filterPrefixKonto(new ArrayList<>(opts), args[0]);
      }
      String first = args[0].toLowerCase(Locale.ROOT);
      if (first.equals("reload") || first.equals("sync") || first.equals("help")) {
         return List.of();
      }
      if (args.length == 2) {
         return filterPrefixKonto(targetIsClan ? BANKADMIN_CLAN_ACTIONS : BANKADMIN_PLAYER_ACTIONS, args[1]);
      }
      String act = args[1].toLowerCase(Locale.ROOT);
      if (targetIsClan) {
         if (args.length == 3 && (act.equals("set") || act.equals("give") || act.equals("add") || act.equals("take") || act.equals("remove"))) {
            return filterPrefixKonto(List.of("100", "1000", "10000", "1k", "10k", "100k", "1m"), args[2]);
         }
         return List.of();
      }
      // Player target completions
      if (args.length == 3) {
         return switch (act) {
            case "set", "give", "add", "take", "remove", "rename", "icon", "members", "addmember", "removemember", "history", "verlauf", "clearhistory" ->
               filterPrefixKonto(unlockedSlots == null || unlockedSlots.isEmpty() ? List.of("1") : unlockedSlots, args[2]);
            case "reset" -> {
               List<String> opts = new ArrayList<>();
               opts.add("all");
               if (unlockedSlots != null) {
                  opts.addAll(unlockedSlots);
               }
               yield filterPrefixKonto(opts, args[2]);
            }
            case "unlock" -> filterPrefixKonto(lockedExtraSlots == null ? List.of("2", "3", "4") : lockedExtraSlots, args[2]);
            case "lock" -> {
               List<String> extraUnlocked = new ArrayList<>();
               if (unlockedSlots != null) {
                  for (String s : unlockedSlots) {
                     if (!s.equals("1")) {
                        extraUnlocked.add(s);
                     }
                  }
               }
               yield filterPrefixKonto(extraUnlocked, args[2]);
            }
            default -> List.of();
         };
      }
      if (args.length == 4) {
         return switch (act) {
            case "set", "give", "add", "take", "remove" ->
               filterPrefixKonto(List.of("100", "1000", "10000", "1k", "10k", "100k", "1m"), args[3]);
            case "lock" -> filterPrefixKonto(List.of("force"), args[3]);
            case "addmember" -> filterPrefixKonto(playerNames == null ? List.of() : playerNames, args[3]);
            case "removemember" -> filterPrefixKonto(slotMemberNames == null ? List.of() : slotMemberNames, args[3]);
            case "icon" -> {
               List<String> matches = filterPrefixKonto(iconMaterialNames == null ? List.of() : iconMaterialNames, args[3]);
               yield matches.size() > 50 ? matches.subList(0, 50) : matches;
            }
            default -> List.of();
         };
      }
      return List.of();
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
            return filterPrefixKonto(slotSuggestions == null ? List.of("1", "2", "3", "4") : slotSuggestions, args[1]);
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

   private record ClanContext(String clanKey, String clanName, String clanTag, String roleName, boolean canWithdraw) {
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
      String formattedTag = clanFeature.formatTag(clan);
      String tagOnly = (formattedTag != null && !formattedTag.isBlank())
         ? formattedTag
         : "&e" + clan.name;
      return new ClanContext(clan.key.toLowerCase(Locale.ROOT), clan.name, tagOnly, roleName, canWithdraw);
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
                     ConfigurationSection memSec = item.getConfigurationSection("members");
                     if (memSec != null) {
                        for (String mUuidStr : memSec.getKeys(false)) {
                           try {
                              UUID mId = UUID.fromString(mUuidStr);
                              String mName = memSec.getString(mUuidStr, mUuidStr.substring(0, 8));
                              sub.members.put(mId, mName);
                           } catch (IllegalArgumentException ignored) {
                           }
                        }
                     }
                     bank.subAccounts.put(slotNum, sub);
                  } catch (NumberFormatException ignored) {
                  }
               }
               long loadedUpdatedAt = pSec.getLong(uuidStr + ".updatedAt", 0L);
               if (loadedUpdatedAt <= 0L && hasMeaningfulPlayerBankData(bank)) {
                  loadedUpdatedAt = System.currentTimeMillis();
               }
               bank.updatedAt = loadedUpdatedAt;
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
            long loadedUpdatedAt = item.getLong("updatedAt", 0L);
            if (loadedUpdatedAt <= 0L && hasMeaningfulClanBankData(cb)) {
               loadedUpdatedAt = System.currentTimeMillis();
            }
            cb.updatedAt = loadedUpdatedAt;
            this.clanBanks.put(clanKey.toLowerCase(Locale.ROOT), cb);
         }
      }
   }

   private synchronized void saveDataNow() {
      YamlConfiguration yaml = new YamlConfiguration();
      for (Map.Entry<UUID, PlayerBank> entry : this.playerBanks.entrySet()) {
         yaml.set("players." + entry.getKey() + ".updatedAt", entry.getValue().updatedAt);
         String base = "players." + entry.getKey() + ".accounts";
         for (SubAccount sub : entry.getValue().subAccounts.values()) {
            String p = base + "." + sub.slotNumber;
            yaml.set(p + ".name", sub.name);
            yaml.set(p + ".icon", sub.icon.name());
            yaml.set(p + ".balance", round2(sub.balance));
            yaml.set(p + ".history", new ArrayList<>(sub.history));
            if (!sub.members.isEmpty()) {
               for (Map.Entry<UUID, String> m : sub.members.entrySet()) {
                  yaml.set(p + ".members." + m.getKey(), m.getValue());
               }
            }
         }
      }
      for (Map.Entry<String, ClanBank> entry : this.clanBanks.entrySet()) {
         String p = "clans." + entry.getKey();
         yaml.set(p + ".balance", round2(entry.getValue().balance));
         yaml.set(p + ".history", new ArrayList<>(entry.getValue().history));
         yaml.set(p + ".updatedAt", entry.getValue().updatedAt);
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
   // Cross-Server MySQL/MariaDB Sync
   // - /konto via MySqlPlayerBridge (<tableBase>_konto)
   // - /clan konto via ClanFeature (<prefix>clan_konto)
   // -------------------------------------------------------------------------

   static boolean hasMeaningfulPlayerBankData(PlayerBank bank) {
      if (bank == null || bank.subAccounts.isEmpty()) {
         return false;
      }
      for (SubAccount acc : bank.subAccounts.values()) {
         if (acc == null) {
            continue;
         }
         if (acc.slotNumber >= 2 || acc.balance > 0.0 || !acc.members.isEmpty() || !acc.history.isEmpty()) {
            return true;
         }
         if (acc.name != null && !acc.name.equals("Haupt-Konto") && !acc.name.equals("Konto #1")) {
            return true;
         }
         if (acc.icon != null && acc.icon != Material.GOLD_INGOT) {
            return true;
         }
      }
      return false;
   }

   static boolean hasMeaningfulClanBankData(ClanBank bank) {
      return bank != null && (bank.balance > 0.0 || !bank.history.isEmpty());
   }

   static boolean shouldApplyIncomingPlayerBank(PlayerBank existing, PlayerBank incoming) {
      if (incoming == null) {
         return false;
      }
      if (existing == null) {
         return true;
      }
      if (incoming.updatedAt > existing.updatedAt) {
         return true;
      }
      if (incoming.updatedAt == existing.updatedAt && !hasMeaningfulPlayerBankData(existing) && hasMeaningfulPlayerBankData(incoming)) {
         return true;
      }
      return !hasMeaningfulPlayerBankData(existing) && incoming.updatedAt > 0L;
   }

   static boolean shouldApplyIncomingClanBank(ClanBank existing, ClanBank incoming) {
      if (incoming == null) {
         return false;
      }
      if (existing == null) {
         return true;
      }
      if (incoming.updatedAt > existing.updatedAt) {
         return true;
      }
      return incoming.updatedAt == existing.updatedAt && !hasMeaningfulClanBankData(existing) && hasMeaningfulClanBankData(incoming);
   }

   private static Material safeMatchIconMaterial(String name, Material fallback) {
      Material mat = name == null ? null : Material.matchMaterial(name);
      if (mat == null || mat == Material.AIR || mat == Material.CAVE_AIR || mat == Material.VOID_AIR || mat.isLegacy()) {
         return fallback;
      }
      if (Bukkit.getServer() == null) {
         return mat;
      }
      return (!mat.isAir() && mat.isItem()) ? mat : fallback;
   }

   static String serializePlayerBankYaml(PlayerBank bank) {
      YamlConfiguration yaml = new YamlConfiguration();
      if (bank != null) {
         for (SubAccount sub : bank.subAccounts.values()) {
            String p = "accounts." + sub.slotNumber;
            yaml.set(p + ".name", sub.name);
            yaml.set(p + ".icon", sub.icon == null ? Material.GOLD_INGOT.name() : sub.icon.name());
            yaml.set(p + ".balance", round2(sub.balance));
            yaml.set(p + ".history", new ArrayList<>(sub.history));
            if (!sub.members.isEmpty()) {
               for (Map.Entry<UUID, String> m : sub.members.entrySet()) {
                  yaml.set(p + ".members." + m.getKey(), m.getValue());
               }
            }
         }
      }
      return yaml.saveToString();
   }

   static PlayerBank deserializePlayerBankYaml(String rawYaml, long updatedAt) {
      PlayerBank bank = new PlayerBank();
      bank.updatedAt = Math.max(0L, updatedAt);
      if (rawYaml == null || rawYaml.isBlank()) {
         return bank;
      }
      YamlConfiguration yaml = new YamlConfiguration();
      try {
         yaml.loadFromString(rawYaml);
      } catch (InvalidConfigurationException ignored) {
         return bank;
      }
      ConfigurationSection accSec = yaml.getConfigurationSection("accounts");
      if (accSec == null) {
         return bank;
      }
      for (String slotKey : accSec.getKeys(false)) {
         try {
            int slotNum = Integer.parseInt(slotKey);
            ConfigurationSection item = accSec.getConfigurationSection(slotKey);
            if (item == null) {
               continue;
            }
            String name = item.getString("name", "Konto #" + slotNum);
            Material icon = safeMatchIconMaterial(item.getString("icon", "GOLD_INGOT"), Material.GOLD_INGOT);
            double bal = round2(Math.max(0.0, item.getDouble("balance", 0.0)));
            SubAccount sub = new SubAccount(slotNum, name, icon, bal);
            sub.history.addAll(item.getStringList("history"));
            ConfigurationSection memSec = item.getConfigurationSection("members");
            if (memSec != null) {
               for (String mUuidStr : memSec.getKeys(false)) {
                  try {
                     UUID mId = UUID.fromString(mUuidStr);
                     String mName = memSec.getString(mUuidStr, mUuidStr.substring(0, 8));
                     sub.members.put(mId, mName);
                  } catch (IllegalArgumentException ignored) {
                  }
               }
            }
            bank.subAccounts.put(slotNum, sub);
         } catch (NumberFormatException ignored) {
         }
      }
      return bank;
   }

   static String serializeClanHistoryYaml(List<String> history) {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.set("history", history == null ? List.of() : new ArrayList<>(history));
      return yaml.saveToString();
   }

   static List<String> deserializeClanHistoryYaml(String rawYaml) {
      if (rawYaml == null || rawYaml.isBlank()) {
         return new ArrayList<>();
      }
      YamlConfiguration yaml = new YamlConfiguration();
      try {
         yaml.loadFromString(rawYaml);
         return new ArrayList<>(yaml.getStringList("history"));
      } catch (InvalidConfigurationException ignored) {
         return new ArrayList<>();
      }
   }

   public synchronized Map<String, Object> captureSyncedPlayerBank(UUID playerId) {
      if (playerId == null) {
         return Map.of();
      }
      PlayerBank bank = this.playerBanks.get(playerId);
      if (bank == null || (!hasMeaningfulPlayerBankData(bank) && bank.updatedAt <= 0L)) {
         return Map.of();
      }
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("accounts_yaml", serializePlayerBankYaml(bank));
      row.put("updated_at", bank.updatedAt);
      return row;
   }

   public synchronized void applySyncedPlayerBank(UUID playerId, String accountsYaml, long updatedAt) {
      if (playerId == null || accountsYaml == null || accountsYaml.isBlank()) {
         return;
      }
      PlayerBank incoming = deserializePlayerBankYaml(accountsYaml, updatedAt);
      if (incoming.subAccounts.isEmpty()) {
         return;
      }
      PlayerBank existing = this.playerBanks.get(playerId);
      if (shouldApplyIncomingPlayerBank(existing, incoming)) {
         this.playerBanks.put(playerId, incoming);
         this.saveDataNow();
      }
   }

   public void onMpbDatabaseReady() {
      this.lastMpbSyncMs = 0L;
      if (this.dbExecutor.isShutdown()) {
         return;
      }
      this.dbExecutor.execute(this::initializeAndSyncMpbKonto);
   }

   private void initializeAndSyncMpbKonto() {
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (mpb == null || !mpb.isKontoSyncActive()) {
         return;
      }
      String table = mpb.getKontoTableName();
      try {
         ResilientJdbc.executeWithRetry(() -> {
            try (Connection conn = mpb.openKontoConnection()) {
               try (Statement st = conn.createStatement()) {
                  st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + table + "` (`uuid` VARCHAR(36) NOT NULL PRIMARY KEY, `accounts_yaml` MEDIUMTEXT, `updated_at` BIGINT NOT NULL DEFAULT 0) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
                  try {
                     st.executeUpdate("ALTER TABLE `" + table + "` ADD COLUMN `updated_at` BIGINT NOT NULL DEFAULT 0");
                  } catch (SQLException ignored) {
                  }
               }

               // Bestehende lokale /konto-Daten verlustfrei migrieren (ohne neuere DB-Einträge zu überschreiben)
               Map<UUID, String> localYaml = new LinkedHashMap<>();
               Map<UUID, Long> localTs = new LinkedHashMap<>();
               synchronized (this) {
                  for (Map.Entry<UUID, PlayerBank> entry : this.playerBanks.entrySet()) {
                     if (hasMeaningfulPlayerBankData(entry.getValue())) {
                        long ts = entry.getValue().updatedAt > 0L ? entry.getValue().updatedAt : System.currentTimeMillis();
                        entry.getValue().updatedAt = ts;
                        localYaml.put(entry.getKey(), serializePlayerBankYaml(entry.getValue()));
                        localTs.put(entry.getKey(), ts);
                     }
                  }
               }
               if (!localYaml.isEmpty()) {
                  String upsertSql = "INSERT INTO `" + table + "` (`uuid`,`accounts_yaml`,`updated_at`) VALUES (?,?,?) "
                     + "ON DUPLICATE KEY UPDATE "
                     + "`accounts_yaml`=IF(VALUES(`updated_at`) > `updated_at`, VALUES(`accounts_yaml`), `accounts_yaml`), "
                     + "`updated_at`=GREATEST(`updated_at`, VALUES(`updated_at`))";
                  try (PreparedStatement ps = conn.prepareStatement(upsertSql)) {
                     for (Map.Entry<UUID, String> e : localYaml.entrySet()) {
                        ps.setString(1, e.getKey().toString());
                        ps.setString(2, e.getValue());
                        ps.setLong(3, localTs.get(e.getKey()));
                        ps.addBatch();
                     }
                     ps.executeBatch();
                  }
               }

               // Alle Konten aus MPB-DB laden (inkl. Geteilte Konten anderer Spieler)
               long maxTs = 0L;
               boolean changed = false;
               try (PreparedStatement sel = conn.prepareStatement("SELECT `uuid`,`accounts_yaml`,`updated_at` FROM `" + table + "`");
                    ResultSet rs = sel.executeQuery()) {
                  synchronized (this) {
                     while (rs.next()) {
                        try {
                           UUID uid = UUID.fromString(rs.getString(1));
                           String yaml = rs.getString(2);
                           long ts = rs.getLong(3);
                           if (ts > maxTs) {
                              maxTs = ts;
                           }
                           if (yaml == null || yaml.isBlank()) {
                              continue;
                           }
                           PlayerBank incoming = deserializePlayerBankYaml(yaml, ts);
                           if (!incoming.subAccounts.isEmpty() && shouldApplyIncomingPlayerBank(this.playerBanks.get(uid), incoming)) {
                              this.playerBanks.put(uid, incoming);
                              changed = true;
                           }
                        } catch (IllegalArgumentException ignored) {
                        }
                     }
                     if (changed) {
                        this.saveDataNow();
                     }
                  }
               }
               this.lastMpbSyncMs = maxTs;
            }
            return null;
         });
         this.plugin.getLogger().info("[Konto] /konto MySQL-Sync via MySqlPlayerBridge (`" + table + "`) aktiv.");
      } catch (Exception ex) {
         this.plugin.getLogger().warning("[Konto] /konto MySQL-Sync konnte nicht initialisiert werden: " + ResilientJdbc.describeCompact(ex));
      }
   }

   private void markPlayerBankDirtyAndSync(UUID ownerId, PlayerBank bank) {
      if (ownerId == null || bank == null) {
         return;
      }
      long nextTs = Math.max(bank.updatedAt + 1L, System.currentTimeMillis());
      bank.updatedAt = nextTs;
      this.saveDataNow();
      String yaml = serializePlayerBankYaml(bank);
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (mpb == null || !mpb.isKontoSyncActive()) {
         return;
      }
      // Sofort direkt in MPB-DB schreiben, damit Serverwechsel unmittelbar danach den neuen Stand sieht
      if (!this.pushPlayerBankToMpbDirect(mpb, ownerId, yaml, nextTs) && !this.dbExecutor.isShutdown()) {
         this.dbExecutor.execute(() -> this.pushPlayerBankToMpbDirect(mpb, ownerId, yaml, nextTs));
      }
   }

   private boolean pushPlayerBankToMpbDirect(MySqlPlayerBridgeFeature mpb, UUID ownerId, String yaml, long updatedAt) {
      String table = mpb.getKontoTableName();
      String sql = "INSERT INTO `" + table + "` (`uuid`,`accounts_yaml`,`updated_at`) VALUES (?,?,?) "
         + "ON DUPLICATE KEY UPDATE "
         + "`accounts_yaml`=IF(VALUES(`updated_at`) >= `updated_at`, VALUES(`accounts_yaml`), `accounts_yaml`), "
         + "`updated_at`=GREATEST(`updated_at`, VALUES(`updated_at`))";
      try (Connection conn = mpb.openKontoConnection();
           PreparedStatement ps = conn.prepareStatement(sql)) {
         ps.setString(1, ownerId.toString());
         ps.setString(2, yaml);
         ps.setLong(3, updatedAt);
         ps.executeUpdate();
         if (updatedAt > this.lastMpbSyncMs) {
            this.lastMpbSyncMs = updatedAt;
         }
         return true;
      } catch (SQLException ex) {
         this.plugin.getLogger().warning("[Konto] /konto-Änderung konnte nicht direkt synchronisiert werden: " + ResilientJdbc.describeCompact(ex));
         return false;
      }
   }

   private void refreshSinglePlayerBankFromMpb(UUID ownerId) {
      if (ownerId == null) {
         return;
      }
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (mpb == null || !mpb.isKontoSyncActive()) {
         return;
      }
      String table = mpb.getKontoTableName();
      try (Connection conn = mpb.openKontoConnection();
           PreparedStatement ps = conn.prepareStatement("SELECT `accounts_yaml`,`updated_at` FROM `" + table + "` WHERE `uuid`=? LIMIT 1")) {
         ps.setString(1, ownerId.toString());
         try (ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
               String yaml = rs.getString(1);
               long ts = rs.getLong(2);
               if (yaml != null && !yaml.isBlank()) {
                  PlayerBank incoming = deserializePlayerBankYaml(yaml, ts);
                  synchronized (this) {
                     if (!incoming.subAccounts.isEmpty() && shouldApplyIncomingPlayerBank(this.playerBanks.get(ownerId), incoming)) {
                        this.playerBanks.put(ownerId, incoming);
                        this.saveDataNow();
                     }
                  }
               }
            }
         }
      } catch (SQLException ignored) {
      }
   }

   public void configureClanDatabase(ClanStorage.DbSettings settings) {
      this.clanDbSettings = settings;
      this.lastClanSyncMs = 0L;
      if (settings == null || this.dbExecutor.isShutdown()) {
         return;
      }
      this.dbExecutor.execute(() -> this.initializeAndSyncClanKonto(settings));
   }

   private String clanKontoTableName(ClanStorage.DbSettings settings) {
      return settings.prefix + "clan_konto";
   }

   private Connection openClanDbConnection(ClanStorage.DbSettings settings) throws SQLException {
      try {
         Class.forName(settings.driverClass);
      } catch (ClassNotFoundException ex) {
         throw new SQLException("JDBC-Treiber nicht gefunden: " + settings.driverClass, ex);
      }
      return ResilientJdbc.getConnection(settings.url, settings.user, settings.password);
   }

   private void initializeAndSyncClanKonto(ClanStorage.DbSettings settings) {
      String table = this.clanKontoTableName(settings);
      try {
         ResilientJdbc.executeWithRetry(() -> {
            try (Connection conn = this.openClanDbConnection(settings)) {
               try (Statement st = conn.createStatement()) {
                  st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + table + "` ("
                     + "`clan_key` VARCHAR(64) NOT NULL PRIMARY KEY, "
                     + "`balance` DOUBLE NOT NULL DEFAULT 0.0, "
                     + "`history_yaml` MEDIUMTEXT NOT NULL, "
                     + "`updated_at` BIGINT NOT NULL DEFAULT 0"
                     + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
               }

               // Bestehende lokale Clan-Konten verlustfrei migrieren
               Map<String, ClanBank> localCopy = new LinkedHashMap<>();
               synchronized (this) {
                  for (Map.Entry<String, ClanBank> entry : this.clanBanks.entrySet()) {
                     if (hasMeaningfulClanBankData(entry.getValue())) {
                        long ts = entry.getValue().updatedAt > 0L ? entry.getValue().updatedAt : System.currentTimeMillis();
                        entry.getValue().updatedAt = ts;
                        ClanBank snap = new ClanBank();
                        snap.balance = entry.getValue().balance;
                        snap.history.addAll(entry.getValue().history);
                        snap.updatedAt = ts;
                        localCopy.put(entry.getKey(), snap);
                     }
                  }
               }
               if (!localCopy.isEmpty()) {
                  String insertSql = "INSERT INTO `" + table + "` (`clan_key`,`balance`,`history_yaml`,`updated_at`) VALUES (?,?,?,?) "
                     + "ON DUPLICATE KEY UPDATE "
                     + "`balance`=IF(VALUES(`updated_at`) > `updated_at`, VALUES(`balance`), `balance`), "
                     + "`history_yaml`=IF(VALUES(`updated_at`) > `updated_at`, VALUES(`history_yaml`), `history_yaml`), "
                     + "`updated_at`=GREATEST(`updated_at`, VALUES(`updated_at`))";
                  try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                     for (Map.Entry<String, ClanBank> e : localCopy.entrySet()) {
                        ps.setString(1, e.getKey());
                        ps.setDouble(2, round2(e.getValue().balance));
                        ps.setString(3, serializeClanHistoryYaml(e.getValue().history));
                        ps.setLong(4, e.getValue().updatedAt);
                        ps.addBatch();
                     }
                     ps.executeBatch();
                  }
               }

               long maxTs = 0L;
               boolean changed = false;
               try (PreparedStatement sel = conn.prepareStatement("SELECT `clan_key`,`balance`,`history_yaml`,`updated_at` FROM `" + table + "`");
                    ResultSet rs = sel.executeQuery()) {
                  synchronized (this) {
                     while (rs.next()) {
                        String cKey = rs.getString(1);
                        if (cKey == null || cKey.isBlank()) {
                           continue;
                        }
                        String normKey = cKey.toLowerCase(Locale.ROOT);
                        long ts = rs.getLong(4);
                        if (ts > maxTs) {
                           maxTs = ts;
                        }
                        ClanBank incoming = new ClanBank();
                        incoming.balance = round2(Math.max(0.0, rs.getDouble(2)));
                        incoming.history.addAll(deserializeClanHistoryYaml(rs.getString(3)));
                        incoming.updatedAt = ts;
                        if (shouldApplyIncomingClanBank(this.clanBanks.get(normKey), incoming)) {
                           this.clanBanks.put(normKey, incoming);
                           changed = true;
                        }
                     }
                     if (changed) {
                        this.saveDataNow();
                     }
                  }
               }
               this.lastClanSyncMs = maxTs;
            }
            return null;
         });
         this.plugin.getLogger().info("[Konto] Clan-Konto MySQL-Sync via Clan-Datenbank (`" + table + "`) aktiv.");
      } catch (Exception ex) {
         this.plugin.getLogger().warning("[Konto] Clan-Konto MySQL-Sync konnte nicht initialisiert werden: " + ResilientJdbc.describeCompact(ex));
      }
   }

   private void markClanBankDirtyAndSync(String clanKey, ClanBank bank) {
      if (clanKey == null || clanKey.isBlank() || bank == null) {
         return;
      }
      String normKey = clanKey.toLowerCase(Locale.ROOT);
      long nextTs = Math.max(bank.updatedAt + 1L, System.currentTimeMillis());
      bank.updatedAt = nextTs;
      this.saveDataNow();
      ClanStorage.DbSettings settings = this.clanDbSettings;
      if (settings == null) {
         return;
      }
      double bal = round2(bank.balance);
      String histYaml = serializeClanHistoryYaml(bank.history);
      if (!this.pushClanBankToDbDirect(settings, normKey, bal, histYaml, nextTs) && !this.dbExecutor.isShutdown()) {
         this.dbExecutor.execute(() -> this.pushClanBankToDbDirect(settings, normKey, bal, histYaml, nextTs));
      }
   }

   private boolean pushClanBankToDbDirect(ClanStorage.DbSettings settings, String clanKey, double balance, String historyYaml, long updatedAt) {
      String table = this.clanKontoTableName(settings);
      String sql = "INSERT INTO `" + table + "` (`clan_key`,`balance`,`history_yaml`,`updated_at`) VALUES (?,?,?,?) "
         + "ON DUPLICATE KEY UPDATE "
         + "`balance`=IF(VALUES(`updated_at`) >= `updated_at`, VALUES(`balance`), `balance`), "
         + "`history_yaml`=IF(VALUES(`updated_at`) >= `updated_at`, VALUES(`history_yaml`), `history_yaml`), "
         + "`updated_at`=GREATEST(`updated_at`, VALUES(`updated_at`))";
      try (Connection conn = this.openClanDbConnection(settings);
           PreparedStatement ps = conn.prepareStatement(sql)) {
         ps.setString(1, clanKey);
         ps.setDouble(2, balance);
         ps.setString(3, historyYaml);
         ps.setLong(4, updatedAt);
         ps.executeUpdate();
         if (updatedAt > this.lastClanSyncMs) {
            this.lastClanSyncMs = updatedAt;
         }
         return true;
      } catch (SQLException ex) {
         this.plugin.getLogger().warning("[Konto] Clan-Konto-Änderung konnte nicht direkt synchronisiert werden: " + ResilientJdbc.describeCompact(ex));
         return false;
      }
   }

   private void refreshSingleClanBankFromDb(String clanKey) {
      ClanStorage.DbSettings settings = this.clanDbSettings;
      if (settings == null || clanKey == null || clanKey.isBlank()) {
         return;
      }
      String normKey = clanKey.toLowerCase(Locale.ROOT);
      String table = this.clanKontoTableName(settings);
      try (Connection conn = this.openClanDbConnection(settings);
           PreparedStatement ps = conn.prepareStatement("SELECT `balance`,`history_yaml`,`updated_at` FROM `" + table + "` WHERE `clan_key`=? LIMIT 1")) {
         ps.setString(1, normKey);
         try (ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
               ClanBank incoming = new ClanBank();
               incoming.balance = round2(Math.max(0.0, rs.getDouble(1)));
               incoming.history.addAll(deserializeClanHistoryYaml(rs.getString(2)));
               incoming.updatedAt = rs.getLong(3);
               synchronized (this) {
                  if (shouldApplyIncomingClanBank(this.clanBanks.get(normKey), incoming)) {
                     this.clanBanks.put(normKey, incoming);
                     this.saveDataNow();
                  }
               }
            }
         }
      } catch (SQLException ignored) {
      }
   }

   private void pollRemoteDatabases() {
      if (!this.isEnabled()) {
         return;
      }
      // 1) Inkrementelles Polling für /konto (z. B. Geteilte Konten & parallele Änderungen)
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (mpb != null && mpb.isKontoSyncActive()) {
         String table = mpb.getKontoTableName();
         long since = this.lastMpbSyncMs;
         try (Connection conn = mpb.openKontoConnection();
              PreparedStatement ps = conn.prepareStatement("SELECT `uuid`,`accounts_yaml`,`updated_at` FROM `" + table + "` WHERE `updated_at` > ?")) {
            ps.setLong(1, since);
            try (ResultSet rs = ps.executeQuery()) {
               long maxTs = since;
               boolean changed = false;
               synchronized (this) {
                  while (rs.next()) {
                     try {
                        UUID uid = UUID.fromString(rs.getString(1));
                        String yaml = rs.getString(2);
                        long ts = rs.getLong(3);
                        if (ts > maxTs) {
                           maxTs = ts;
                        }
                        if (yaml == null || yaml.isBlank()) {
                           continue;
                        }
                        PlayerBank incoming = deserializePlayerBankYaml(yaml, ts);
                        if (!incoming.subAccounts.isEmpty() && shouldApplyIncomingPlayerBank(this.playerBanks.get(uid), incoming)) {
                           this.playerBanks.put(uid, incoming);
                           changed = true;
                        }
                     } catch (IllegalArgumentException ignored) {
                     }
                  }
                  if (changed) {
                     this.saveDataNow();
                  }
               }
               this.lastMpbSyncMs = maxTs;
            }
         } catch (SQLException ignored) {
         }
      }

      // 2) Inkrementelles Polling für /clan konto (hält /clan GUI-Anzeige live aktuell)
      ClanStorage.DbSettings settings = this.clanDbSettings;
      if (settings != null) {
         String table = this.clanKontoTableName(settings);
         long since = this.lastClanSyncMs;
         try (Connection conn = this.openClanDbConnection(settings);
              PreparedStatement ps = conn.prepareStatement("SELECT `clan_key`,`balance`,`history_yaml`,`updated_at` FROM `" + table + "` WHERE `updated_at` > ?")) {
            ps.setLong(1, since);
            try (ResultSet rs = ps.executeQuery()) {
               long maxTs = since;
               boolean changed = false;
               synchronized (this) {
                  while (rs.next()) {
                     String cKey = rs.getString(1);
                     if (cKey == null || cKey.isBlank()) {
                        continue;
                     }
                     String normKey = cKey.toLowerCase(Locale.ROOT);
                     long ts = rs.getLong(4);
                     if (ts > maxTs) {
                        maxTs = ts;
                     }
                     ClanBank incoming = new ClanBank();
                     incoming.balance = round2(Math.max(0.0, rs.getDouble(2)));
                     incoming.history.addAll(deserializeClanHistoryYaml(rs.getString(3)));
                     incoming.updatedAt = ts;
                     if (shouldApplyIncomingClanBank(this.clanBanks.get(normKey), incoming)) {
                        this.clanBanks.put(normKey, incoming);
                        changed = true;
                     }
                  }
                  if (changed) {
                     this.saveDataNow();
                  }
               }
               this.lastClanSyncMs = maxTs;
            }
         } catch (SQLException ignored) {
         }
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

   private static final int[] HISTORY_GUI_SLOTS = {
      10, 11, 12, 13, 14, 15, 16,
      19, 20, 21, 22, 23, 24, 25,
      28, 29, 30, 31, 32, 33, 34,
      37, 38, 39, 40, 41, 42, 43
   };

   public record HistoryVisual(Material material, boolean glow, String categoryLabel) {
   }

   /**
    * Klassifiziert einen Verlaufseintrag für das paginierte Verlaufs-GUI:
    * - Kleinere Hinzufügung -> EMERALD, größere Hinzufügung -> EMERALD_BLOCK (Glow)
    * - Kleinerer Abzug -> REDSTONE, größerer Abzug -> REDSTONE_BLOCK (Glow)
    */
   public static HistoryVisual classifyHistoryEntry(String rawLine, double largeThreshold) {
      String stripped = rawLine == null ? "" : rawLine.replaceAll("[§&][0-9a-fk-orA-FK-OR]", "").trim();
      String body = stripped;
      int bracketEnd = stripped.indexOf(']');
      if (stripped.startsWith("[") && bracketEnd > 0 && bracketEnd + 1 < stripped.length()) {
         body = stripped.substring(bracketEnd + 1).trim();
      }
      if (body.startsWith("+Mitglied")) {
         return new HistoryVisual(Material.LIME_DYE, false, "&aMitglied hinzugefügt");
      }
      if (body.startsWith("-Mitglied")) {
         return new HistoryVisual(Material.ORANGE_DYE, false, "&cMitglied entfernt");
      }
      double threshold = largeThreshold <= 0.0 ? 10000.0 : largeThreshold;
      if (body.startsWith("+")) {
         double amt = extractFirstNumber(body.substring(1));
         if (amt >= threshold) {
            return new HistoryVisual(Material.EMERALD_BLOCK, true, "&a&lGroße Einzahlung");
         }
         return new HistoryVisual(Material.EMERALD, false, "&aEinzahlung");
      }
      if (body.startsWith("-")) {
         double amt = extractFirstNumber(body.substring(1));
         if (amt >= threshold) {
            return new HistoryVisual(Material.REDSTONE_BLOCK, true, "&c&lGroße Auszahlung");
         }
         return new HistoryVisual(Material.REDSTONE, false, "&cAuszahlung");
      }
      return new HistoryVisual(Material.GOLD_INGOT, false, "&eKonto-Ereignis");
   }

   static double extractFirstNumber(String text) {
      if (text == null || text.isBlank()) {
         return 0.0;
      }
      StringBuilder token = new StringBuilder();
      boolean started = false;
      for (int i = 0; i < text.length(); i++) {
         char c = text.charAt(i);
         if ((c >= '0' && c <= '9') || (started && (c == '.' || c == ','))) {
            token.append(c);
            started = true;
         } else if (started) {
            break;
         }
      }
      String num = token.toString();
      if (num.isEmpty()) {
         return 0.0;
      }
      int lastDot = num.lastIndexOf('.');
      int lastComma = num.lastIndexOf(',');
      if (lastComma > lastDot) {
         // German format e.g. 25.000,50 -> 25000.50
         num = num.replace(".", "").replace(',', '.');
      } else if (lastDot > lastComma) {
         // US format e.g. 25,000.50 -> 25000.50
         num = num.replace(",", "");
      } else {
         num = num.replace(",", "");
      }
      try {
         double val = Double.parseDouble(num);
         return Double.isFinite(val) ? Math.max(0.0, val) : 0.0;
      } catch (NumberFormatException ex) {
         return 0.0;
      }
   }

   private void openHistoryGui(Player viewer, String accountLabel, List<String> rawHistory, int requestedPage, Runnable onBack) {
      List<String> newestFirst = new ArrayList<>(rawHistory == null ? List.of() : rawHistory);
      Collections.reverse(newestFirst);
      int pageSize = HISTORY_GUI_SLOTS.length; // 28 entries per page (top-left newest -> bottom-right oldest)
      int totalPages = Math.max(1, (newestFirst.size() + pageSize - 1) / pageSize);
      int page = Math.max(0, Math.min(requestedPage, totalPages - 1));
      double largeThreshold = this.historyLargeThreshold();

      MenuHolder holder = this.createFramedMenu(54, "&8&l📜 Verlauf: &f" + accountLabel + " &8(" + (page + 1) + "/" + totalPages + ")");
      this.put(holder, 4, this.makeItem(Material.BOOK, "&e&lVerlauf: &f" + accountLabel, List.of(
         "&7Einträge gesamt: &f" + newestFirst.size(),
         "&7Seite: &f" + (page + 1) + " &7/ &f" + totalPages,
         "&8&m------------------------",
         "&a● Smaragd &7= Einzahlung (< " + this.formatMoney(largeThreshold) + ")",
         "&a■ Smaragdblock &7= Große Einzahlung (≥ " + this.formatMoney(largeThreshold) + ")",
         "&c● Redstone &7= Abzug (< " + this.formatMoney(largeThreshold) + ")",
         "&c■ Redstone-Block &7= Großer Abzug (≥ " + this.formatMoney(largeThreshold) + ")",
         "&8Oben links = Neueste │ Unten rechts = Älteste"
      ), false), null);

      if (newestFirst.isEmpty()) {
         this.put(holder, 22, this.makeItem(Material.LIGHT_GRAY_STAINED_GLASS_PANE, "&7Noch keine Transaktionen", List.of(
            "&7Sobald Geld ein- oder ausgezahlt wird,",
            "&7erscheint hier der komplette Verlauf."
         ), false), null);
      } else {
         int start = page * pageSize;
         int end = Math.min(newestFirst.size(), start + pageSize);
         for (int i = start; i < end; i++) {
            String line = newestFirst.get(i);
            HistoryVisual vis = classifyHistoryEntry(line, largeThreshold);
            String stripped = line.replaceAll("[§&][0-9a-fk-orA-FK-OR]", "").trim();
            String timeStr = "";
            String detail = line;
            int closeIdx = stripped.indexOf(']');
            if (stripped.startsWith("[") && closeIdx > 1) {
               timeStr = stripped.substring(1, closeIdx);
               int rawClose = line.indexOf(']');
               if (rawClose > 0 && rawClose + 1 < line.length()) {
                  detail = line.substring(rawClose + 1).trim();
               }
            }
            List<String> lore = new ArrayList<>();
            lore.add("&8&m------------------------");
            lore.add("&7Buchung: " + detail);
            if (!timeStr.isEmpty()) {
               lore.add("&7Zeitpunkt: &f" + timeStr);
            }
            lore.add("&7Eintrag: &8#" + (i + 1) + " von " + newestFirst.size());
            this.put(holder, HISTORY_GUI_SLOTS[i - start], this.makeItem(vis.material, vis.categoryLabel, lore, vis.glow), null);
         }
      }

      // Bottom Navigation Bar (Row 6: 48 = Previous/Newer, 49 = Back, 50 = Next/Older)
      if (page > 0) {
         int prevPage = page - 1;
         this.put(holder, 48, this.makeItem(Material.ARROW, "&a« Vorherige Seite &8(" + (prevPage + 1) + "/" + totalPages + ")", List.of(
            "&7Zeigt neuere Buchungen an."
         ), false), (p, click) -> {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
            this.openHistoryGui(p, accountLabel, rawHistory, prevPage, onBack);
         });
      }

      this.put(holder, 49, this.makeItem(Material.BARRIER, "&c« Zurück", List.of(
         "&7Zurück zum Konto"
      ), false), (p, click) -> onBack.run());

      if (page < totalPages - 1) {
         int nextPage = page + 1;
         this.put(holder, 50, this.makeItem(Material.ARROW, "&eNächste Seite » &8(" + (nextPage + 1) + "/" + totalPages + ")", List.of(
            "&7Zeigt ältere Buchungen an."
         ), false), (p, click) -> {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.95f);
            this.openHistoryGui(p, accountLabel, rawHistory, nextPage, onBack);
         });
      }

      viewer.openInventory(holder.inventory);
   }

   private double historyLargeThreshold() {
      return Math.max(1.0, this.config.getDouble("accounts.history-large-threshold", 10000.0));
   }

   private int maxHistory() {
      return Math.max(10, Math.min(500, this.config.getInt("accounts.max-history-entries", 100)));
   }

   private int maxClanHistory() {
      return Math.max(10, Math.min(500, this.config.getInt("clan-konto.max-history-entries", 100)));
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

   @SuppressWarnings("deprecation")
   private ItemStack offlinePlayerHead(UUID uuid, String name, List<String> lore) {
      ItemStack stack = this.makeItem(Material.PLAYER_HEAD, name, lore, false);
      ItemMeta meta = stack.getItemMeta();
      if (meta instanceof SkullMeta skull && uuid != null) {
         Player online = Bukkit.getPlayer(uuid);
         if (online != null) {
            skull.setPlayerProfile(online.getPlayerProfile());
         } else {
            skull.setOwningPlayer(Bukkit.getOfflinePlayer(uuid));
         }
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

   private enum PromptKind { AMOUNT, RENAME, ADD_MEMBER, ICON_SEARCH }

   private record ChatPrompt(PromptKind kind, AmountMode mode, UUID ownerId, int slotA, int slotB, long expiresAt) {
   }

   static final class PlayerBank {
      final Map<Integer, SubAccount> subAccounts = new LinkedHashMap<>();
      long updatedAt;
   }

   static final class SubAccount {
      final int slotNumber;
      String name;
      Material icon;
      double balance;
      final List<String> history = new ArrayList<>();
      final Map<UUID, String> members = new LinkedHashMap<>();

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
      long updatedAt;

      void addHistory(String line, int maxEntries) {
         this.history.add(line);
         while (this.history.size() > maxEntries) {
            this.history.remove(0);
         }
      }
   }
}
