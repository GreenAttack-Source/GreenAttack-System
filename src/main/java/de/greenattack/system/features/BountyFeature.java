package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Comparator;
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
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.scheduler.BukkitTask;

/**
 * Kopfgeld-System (/bounty & /bountyadmin):
 * - Mindestbetrag 2.500 $ (2.5k), nach oben standardmäßig unbegrenzt
 * - Max. 1 aktives Kopfgeld pro Zielspieler, unbegrenzt viele Bounties setzbar
 * - Unterstützt Online- & Offline-Spieler als Ziel
 * - Erzwingt PvP AN bis zum echten PvP-Tod und ersetzt den %pvp%-Placeholder in TAB
 * - Anti-Exploit-Schutz gegen Selbstmord, Mob-Tode, Duell-Tode, Eigen-Claim & Clan-Claim
 */
public final class BountyFeature extends FeatureModule implements Listener, CommandExecutor, TabCompleter {

   public static final String USE_PERMISSION = "system.bounty.use";
   public static final String ADMIN_PERMISSION = "system.bounty.admin";

   private static final int GUI_SIZE = 54;
   private static final int[] CONTENT_SLOTS = {
      10, 11, 12, 13, 14, 15, 16,
      19, 20, 21, 22, 23, 24, 25,
      28, 29, 30, 31, 32, 33, 34,
      37, 38, 39, 40, 41, 42, 43
   };
   private static final int SLOT_PREV = 45;
   private static final int SLOT_INFO = 48;
   private static final int SLOT_CLOSE = 49;
   private static final int SLOT_TOP = 50;
   private static final int SLOT_NEXT = 53;

   private final File dataFile = this.featureFile("bounties.yml");
   private final Map<UUID, ActiveBounty> activeBounties = new ConcurrentHashMap<>();
   private final Map<UUID, HunterStats> hunterStats = new ConcurrentHashMap<>();
   private final Map<UUID, Long> targetProtectionUntilMs = new ConcurrentHashMap<>();
   private final Map<UUID, CombatTag> lastPvpAttacker = new ConcurrentHashMap<>();

   private volatile boolean dbEnabled;
   private volatile String dbTablePrefix = "ga_";
   private BukkitTask dbSyncTask;

   public BountyFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "bounty");
      ConfigDefaults.merge(plugin, this.config, "features/bounty/config.yml");
      this.migrateLegacyGuiTitle();
      this.refreshDbConfig();
      this.loadLocalData();
      if (this.dbEnabled) {
         this.initDatabaseSchema();
         this.pullFromDatabase();
      }
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      this.startTasks();
   }

   public void reloadFeature() {
      this.reload();
      ConfigDefaults.merge(this.plugin, this.config, "features/bounty/config.yml");
      this.migrateLegacyGuiTitle();
      this.stopTasks();
      this.refreshDbConfig();
      this.loadLocalData();
      if (this.dbEnabled) {
         this.initDatabaseSchema();
         this.pullFromDatabase();
      }
      this.startTasks();
      this.refreshAllPvpPlaceholders();
   }

   public void shutdownFeature() {
      this.stopTasks();
      this.saveLocalDataNow();
   }

   private void migrateLegacyGuiTitle() {
      String title = this.config.getString("gui.title", "");
      if (title != null && title.equals("&6&l☠ Kopfgelder &8— &eAktive Bounties")) {
         this.config.set("gui.title", "&6Kopfgelder &8(%page%/%pages%)");
         this.save();
      }
   }

   private void refreshDbConfig() {
      this.dbEnabled = this.config.getBoolean("database.enabled", false);
      String pref = this.config.getString("database.table-prefix", "ga_");
      this.dbTablePrefix = (pref == null || !pref.matches("[A-Za-z0-9_]+")) ? "ga_" : pref;
   }

   private void startTasks() {
      this.stopTasks();
      if (!this.isEnabled() || !this.dbEnabled) {
         return;
      }
      this.dbSyncTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this.plugin, this::pullFromDatabase, 100L, 100L);
   }

   private void stopTasks() {
      if (this.dbSyncTask != null) {
         this.dbSyncTask.cancel();
         this.dbSyncTask = null;
      }
   }

   // -------------------------------------------------------------------------
   // Public API (for PvpFeature, ProfilFeature, PlaceholderAPI)
   // -------------------------------------------------------------------------

   public boolean hasActiveBounty(UUID targetId) {
      return this.isEnabled() && targetId != null && this.activeBounties.containsKey(targetId);
   }

   public ActiveBounty getActiveBounty(UUID targetId) {
      return (targetId == null || !this.isEnabled()) ? null : this.activeBounties.get(targetId);
   }

   public double getActiveBountyAmount(UUID targetId) {
      ActiveBounty b = this.getActiveBounty(targetId);
      return b == null ? 0.0 : b.amount;
   }

   public int getActiveBountyCount() {
      return this.activeBounties.size();
   }

   public int getClaimedCount(UUID hunterId) {
      HunterStats stats = hunterId == null ? null : this.hunterStats.get(hunterId);
      return stats == null ? 0 : stats.claimedCount;
   }

   public double getTotalEarned(UUID hunterId) {
      HunterStats stats = hunterId == null ? null : this.hunterStats.get(hunterId);
      return stats == null ? 0.0 : stats.totalEarned;
   }

   public String getPvpPlaceholderText(UUID targetId) {
      ActiveBounty bounty = this.getActiveBounty(targetId);
      if (bounty == null) {
         return null;
      }
      String fmt = this.config.getString("settings.pvp-placeholder-format", "&6&l$ %amount_short%");
      return formatPvpBountyPlaceholder(fmt, bounty.amount, this.formatMoney(bounty.amount));
   }

   /** Reine, testbare Formatierung für den %pvp%-Placeholder bei aktivem Bounty. */
   public static String formatPvpBountyPlaceholder(String template, double amount, String formattedFull) {
      String tpl = (template == null || template.isBlank()) ? "&6&l$ %amount_short%" : template;
      return tpl
         .replace("%amount_short%", formatCompactAmount(amount))
         .replace("%amount%", formattedFull == null ? formatCompactAmount(amount) : formattedFull);
   }

   /** Formatiert Beträge kompakt (z. B. 2500 -> "2.5k", 1500000 -> "1.5m"). */
   public static String formatCompactAmount(double amount) {
      double safe = Math.max(0.0, amount);
      DecimalFormat df = new DecimalFormat("0.##", DecimalFormatSymbols.getInstance(Locale.US));
      if (safe >= 1_000_000_000.0) {
         return df.format(safe / 1_000_000_000.0) + "b";
      }
      if (safe >= 1_000_000.0) {
         return df.format(safe / 1_000_000.0) + "m";
      }
      if (safe >= 1_000.0) {
         return df.format(safe / 1_000.0) + "k";
      }
      return df.format(safe);
   }

   /** Reine, testbare Validierung für das Setzen eines Kopfgeldes. */
   public static PlacementError validatePlacement(
      UUID setterId,
      UUID targetId,
      double amount,
      double minAmount,
      double maxAmount,
      boolean singlePerTarget,
      boolean targetAlreadyHasBounty,
      int maxPlacedPerPlayer,
      int currentPlacedBySetter,
      long protectionRemainingMs
   ) {
      if (setterId != null && setterId.equals(targetId)) {
         return PlacementError.SELF_TARGET;
      }
      if (!Double.isFinite(amount) || amount <= 0.0) {
         return PlacementError.INVALID_AMOUNT;
      }
      if (amount + 1e-9 < Math.max(0.0, minAmount)) {
         return PlacementError.TOO_LOW;
      }
      if (maxAmount > 0.0 && amount - 1e-9 > maxAmount) {
         return PlacementError.TOO_HIGH;
      }
      if (singlePerTarget && targetAlreadyHasBounty) {
         return PlacementError.ALREADY_ACTIVE;
      }
      if (maxPlacedPerPlayer > 0 && currentPlacedBySetter >= maxPlacedPerPlayer) {
         return PlacementError.MAX_PLACED_REACHED;
      }
      if (protectionRemainingMs > 0L) {
         return PlacementError.TARGET_PROTECTED;
      }
      return PlacementError.OK;
   }

   /** Reine, testbare Prüfung, ob ein PvP-Kill ein Kopfgeld einlösen darf. */
   public static ClaimDecision evaluateClaim(
      UUID killerId,
      UUID victimId,
      UUID setterId,
      boolean inDuel,
      boolean preventSetterClaim,
      boolean preventClanClaim,
      boolean sameClan
   ) {
      if (killerId == null || victimId == null || killerId.equals(victimId)) {
         return ClaimDecision.IGNORE_NON_PVP;
      }
      if (inDuel) {
         return ClaimDecision.IGNORE_DUEL;
      }
      if (preventSetterClaim && setterId != null && setterId.equals(killerId)) {
         return ClaimDecision.BLOCKED_SETTER;
      }
      if (preventClanClaim && sameClan) {
         return ClaimDecision.BLOCKED_CLAN;
      }
      return ClaimDecision.ALLOW_CLAIM;
   }

   public enum PlacementError {
      OK,
      SELF_TARGET,
      INVALID_AMOUNT,
      TOO_LOW,
      TOO_HIGH,
      ALREADY_ACTIVE,
      MAX_PLACED_REACHED,
      TARGET_PROTECTED
   }

   public enum ClaimDecision {
      ALLOW_CLAIM,
      IGNORE_NON_PVP,
      IGNORE_DUEL,
      BLOCKED_SETTER,
      BLOCKED_CLAN
   }

   public String formatMoney(double amount) {
      EconomyService eco = this.plugin.getEconomyService();
      if (eco != null) {
         return eco.format(amount);
      }
      DecimalFormat df = new DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(Locale.GERMANY));
      return df.format(Math.max(0.0, amount)) + " $";
   }

   public String getPvpLockedMessage(UUID playerId) {
      double amount = this.getActiveBountyAmount(playerId);
      return this.formattedText(
         "messages.pvp-locked",
         "&cDu kannst PvP nicht ausschalten! Auf dir liegt ein Kopfgeld von &6&l%amount% &c— du wirst es erst los, wenn dich ein anderer Spieler im PvP besiegt.",
         "%amount%", this.formatMoney(amount)
      );
   }

   // -------------------------------------------------------------------------
   // Combat Tagging, Death Claim & Join Warning
   // -------------------------------------------------------------------------

   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onPvpHit(EntityDamageByEntityEvent event) {
      if (!this.isEnabled() || !(event.getEntity() instanceof Player victim)) {
         return;
      }
      Player attacker = resolvePlayerAttacker(event.getDamager());
      if (attacker == null || attacker.equals(victim)) {
         return;
      }
      this.lastPvpAttacker.put(victim.getUniqueId(), new CombatTag(attacker.getUniqueId(), attacker.getName(), System.currentTimeMillis()));
   }

   @EventHandler(priority = EventPriority.HIGH)
   public void onPlayerDeath(PlayerDeathEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player victim = event.getEntity();
      UUID victimId = victim.getUniqueId();
      ActiveBounty bounty = this.activeBounties.get(victimId);
      if (bounty == null) {
         this.lastPvpAttacker.remove(victimId);
         return;
      }

      DuelFeature duel = this.plugin.getDuelFeature();
      boolean inDuel = duel != null && duel.isEnabled() && duel.isInDuel(victimId);

      Player killer = victim.getKiller();
      UUID killerId = killer != null ? killer.getUniqueId() : null;
      String killerName = killer != null ? killer.getName() : null;

      if (killerId == null) {
         CombatTag tag = this.lastPvpAttacker.get(victimId);
         long windowMs = Math.max(1L, this.config.getLong("settings.combat-tag-seconds", 15L)) * 1000L;
         if (tag != null && (System.currentTimeMillis() - tag.timestampMs) <= windowMs) {
            killerId = tag.attackerId;
            killerName = tag.attackerName;
            killer = Bukkit.getPlayer(killerId);
         }
      }
      this.lastPvpAttacker.remove(victimId);

      boolean sameClan = false;
      ClanFeature clan = this.plugin.getClanFeature();
      if (clan != null && clan.isEnabled() && killerId != null) {
         String cVictim = clan.clanKeyOf(victimId);
         String cKiller = clan.clanKeyOf(killerId);
         sameClan = cVictim != null && cVictim.equalsIgnoreCase(cKiller);
      }

      ClaimDecision decision = evaluateClaim(
         killerId,
         victimId,
         bounty.setterId,
         inDuel,
         this.config.getBoolean("settings.prevent-setter-claim", true),
         this.config.getBoolean("settings.prevent-clan-claim", true),
         sameClan
      );

      if (decision == ClaimDecision.BLOCKED_SETTER) {
         if (killer != null && killer.isOnline()) {
            this.sendPath(killer, "messages.claim-blocked-self",
               "&eDu kannst dein eigenes gesetztes Kopfgeld nicht einsammeln — das Kopfgeld bleibt bestehen.");
         }
         return;
      }
      if (decision == ClaimDecision.BLOCKED_CLAN) {
         if (killer != null && killer.isOnline()) {
            this.send(killer, this.formattedText(
               "messages.claim-blocked-clan",
               "&eClan-Mitglieder können das Kopfgeld auf &c%target% &enicht kassieren — das Kopfgeld bleibt bestehen.",
               "%target%", victim.getName()
            ));
         }
         return;
      }
      if (decision != ClaimDecision.ALLOW_CLAIM) {
         // Selbstmord, Mob-Tod, Fallschaden ohne Kampf oder Duell -> Bounty bleibt bestehen!
         return;
      }

      // Echter PvP-Kill -> Bounty auszahlen & entfernen!
      ActiveBounty removed = this.activeBounties.remove(victimId);
      if (removed == null) {
         return;
      }
      long protectMin = Math.max(0L, this.config.getLong("settings.target-protection-minutes", 15L));
      if (protectMin > 0L) {
         this.targetProtectionUntilMs.put(victimId, System.currentTimeMillis() + protectMin * 60_000L);
      }

      String finalKillerName = killerName != null ? killerName : "Unbekannt";
      HunterStats stats = this.hunterStats.computeIfAbsent(killerId, k -> new HunterStats(finalKillerName));
      stats.lastName = finalKillerName;
      stats.claimedCount++;
      stats.totalEarned += removed.amount;

      EconomyService eco = this.plugin.getEconomyService();
      if (eco != null) {
         OfflinePlayer offKiller = killer != null ? killer : Bukkit.getOfflinePlayer(killerId);
         eco.deposit(offKiller, removed.amount);
      }

      this.saveLocalDataAsync();
      if (this.dbEnabled) {
         UUID finalKillerId = killerId;
         Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
            this.deleteBountyFromDb(victimId);
            this.upsertHunterStatsInDb(finalKillerId, stats);
         });
      }

      // PvP-Placeholder sofort aktualisieren (Spieler erhält seinen alten PvP-Status zurück!)
      this.refreshPvpPlaceholder(victimId);

      if (killer != null && killer.isOnline()) {
         killer.playSound(killer.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.2f);
      }
      if (this.config.getBoolean("settings.broadcast-claim", true)) {
         String msg = this.formattedText(
            "messages.broadcast-claim",
            "&6&l⚔ KOPFGELD KASSIERT &8» &a&l%killer% &7hat &c%target% &7besiegt und &6&l%amount% &7kassiert!",
            "%killer%", finalKillerName,
            "%target%", victim.getName(),
            "%amount%", this.formatMoney(removed.amount)
         );
         for (Player online : Bukkit.getOnlinePlayers()) {
            this.send(online, msg);
         }
      }
   }

   @EventHandler
   public void onPlayerJoin(PlayerJoinEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player player = event.getPlayer();
      UUID id = player.getUniqueId();
      ActiveBounty bounty = this.activeBounties.get(id);
      if (bounty != null) {
         bounty.targetName = player.getName();
         Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
            if (!player.isOnline() || !this.hasActiveBounty(id)) {
               return;
            }
            this.refreshPvpPlaceholder(id);
            player.playSound(player.getLocation(), Sound.ENTITY_WITHER_SPAWN, 0.45f, 1.4f);
            this.send(player, this.formattedText(
               "messages.target-hunted-notice",
               "&c&l☠ ACHTUNG! &7Auf dich liegt ein Kopfgeld von &6&l%amount% &7(&e%setter%&7)! Dein &cPvP ist bis zu deinem Tod im Kampf erzwungen&7.",
               "%amount%", this.formatMoney(bounty.amount),
               "%setter%", bounty.setterName
            ));
         }, 20L);
      }
   }

   private void refreshPvpPlaceholder(UUID playerId) {
      PvpFeature pvp = this.plugin.getPvpFeature();
      if (pvp != null && pvp.isEnabled()) {
         pvp.refreshPlaceholder(playerId);
      }
   }

   private void refreshAllPvpPlaceholders() {
      PvpFeature pvp = this.plugin.getPvpFeature();
      if (pvp != null && pvp.isEnabled()) {
         for (Player online : Bukkit.getOnlinePlayers()) {
            pvp.refreshPlaceholder(online.getUniqueId());
         }
      }
   }

   private static Player resolvePlayerAttacker(Entity damager) {
      if (damager instanceof Player p) {
         return p;
      }
      if (damager instanceof Projectile proj && proj.getShooter() instanceof Player p) {
         return p;
      }
      if (damager instanceof TNTPrimed tnt && tnt.getSource() instanceof Player p) {
         return p;
      }
      if (damager instanceof AreaEffectCloud cloud && cloud.getSource() instanceof Player p) {
         return p;
      }
      return null;
   }

   // -------------------------------------------------------------------------
   // Commands: /bounty & /bountyadmin
   // -------------------------------------------------------------------------

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Kopfgeld-System ist derzeit deaktiviert.");
         return true;
      }
      String cmd = command.getName().toLowerCase(Locale.ROOT);
      if (cmd.equals("bountyadmin")) {
         return this.handleAdminCommand(sender, args);
      }
      if (!this.hasFeaturePermission(sender, USE_PERMISSION) && !this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return true;
      }

      if (args.length == 0) {
         if (!(sender instanceof Player player)) {
            this.handleTop(sender);
            return true;
         }
         this.openBountyGui(player, 0);
         return true;
      }

      String sub = args[0].toLowerCase(Locale.ROOT);
      switch (sub) {
         case "set", "place", "add" -> this.handleSetBounty(sender, args);
         case "top", "leaderboard" -> this.handleTop(sender);
         case "info", "check" -> this.handleInfo(sender, args);
         case "gui", "list" -> {
            if (sender instanceof Player player) {
               this.openBountyGui(player, 0);
            } else {
               this.send(sender, "&6Aktive Kopfgelder: &e" + this.activeBounties.size());
            }
         }
         default -> {
            // Shortcut: /bounty <Spieler> <Betrag>
            if (args.length >= 2) {
               String[] shifted = new String[]{"set", args[0], args[1]};
               this.handleSetBounty(sender, shifted);
            } else {
               this.sendPath(sender, "messages.usage", "&7Verwendung: &f/bounty [set <Spieler> <Betrag>|info [Spieler]|top]");
            }
         }
      }
      return true;
   }

   private void handleSetBounty(CommandSender sender, String[] args) {
      if (!(sender instanceof Player setter)) {
         this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
         return;
      }
      if (args.length < 3) {
         this.send(setter, "&7Verwendung: &f/bounty set <Spieler> <Betrag> &8(Mindestens &e"
            + this.formatMoney(this.config.getDouble("settings.minimum-amount", 2500.0)) + "&8)");
         return;
      }

      TargetRef target = this.resolveTarget(args[1]);
      if (target == null) {
         this.send(setter, this.formattedText("messages.target-not-found", "&cSpieler &e%target% &cwurde nicht gefunden.", "%target%", args[1]));
         return;
      }

      boolean allowOffline = this.config.getBoolean("settings.allow-offline-targets", true);
      if (!allowOffline && !target.online) {
         this.sendPath(setter, "messages.target-offline-disallowed", "&cDu kannst aktuell nur Kopfgelder auf Online-Spieler setzen.");
         return;
      }

      double amount;
      try {
         BigDecimal parsed = CompactAmountParser.parse(args[2]);
         amount = parsed.doubleValue();
      } catch (Exception ex) {
         this.sendPath(setter, "messages.amount-invalid", "&cBitte gib einen gültigen Betrag an (z. B. &e2.5k&c, &e10k&c, &e5000&c).");
         return;
      }

      double min = Math.max(0.0, this.config.getDouble("settings.minimum-amount", 2500.0));
      double max = this.config.getDouble("settings.maximum-amount", -1.0);
      boolean singlePerTarget = this.config.getBoolean("settings.single-bounty-per-target", true);
      int maxPlaced = this.config.getInt("settings.max-active-placed-per-player", -1);
      int currentPlaced = 0;
      for (ActiveBounty b : this.activeBounties.values()) {
         if (setter.getUniqueId().equals(b.setterId)) {
            currentPlaced++;
         }
      }
      long protectRemaining = Math.max(0L, this.targetProtectionUntilMs.getOrDefault(target.uuid, 0L) - System.currentTimeMillis());

      PlacementError err = validatePlacement(
         setter.getUniqueId(),
         target.uuid,
         amount,
         min,
         max,
         singlePerTarget,
         this.activeBounties.containsKey(target.uuid),
         maxPlaced,
         currentPlaced,
         protectRemaining
      );

      switch (err) {
         case SELF_TARGET -> {
            this.sendPath(setter, "messages.cannot-target-self", "&cDu kannst kein Kopfgeld auf dich selbst setzen!");
            return;
         }
         case INVALID_AMOUNT -> {
            this.sendPath(setter, "messages.amount-invalid", "&cBitte gib einen gültigen Betrag an (z. B. &e2.5k&c, &e10k&c, &e5000&c).");
            return;
         }
         case TOO_LOW -> {
            this.send(setter, this.formattedText("messages.amount-too-low", "&cDas Mindest-Kopfgeld beträgt &e%min%&c! Weniger ist nicht erlaubt.", "%min%", this.formatMoney(min)));
            return;
         }
         case TOO_HIGH -> {
            this.send(setter, this.formattedText("messages.amount-too-high", "&cDas maximale Kopfgeld beträgt &e%max%&c.", "%max%", this.formatMoney(max)));
            return;
         }
         case ALREADY_ACTIVE -> {
            ActiveBounty existing = this.activeBounties.get(target.uuid);
            this.send(setter, this.formattedText(
               "messages.already-has-bounty",
               "&cAuf &e%target% &cliegt bereits ein aktives Kopfgeld von &6%amount%&c! Es kann immer nur ein Spieler gleichzeitig ein Kopfgeld setzen.",
               "%target%", target.name,
               "%amount%", this.formatMoney(existing == null ? 0.0 : existing.amount)
            ));
            return;
         }
         case MAX_PLACED_REACHED -> {
            this.sendPath(setter, "messages.max-placed-reached", "&cDu hast bereits das Maximum an gleichzeitig gesetzten Kopfgeldern erreicht.");
            return;
         }
         case TARGET_PROTECTED -> {
            this.send(setter, this.formattedText(
               "messages.target-protected",
               "&c&e%target% &chat noch Kopfgeld-Schutz für &e%time%&c.",
               "%target%", target.name,
               "%time%", formatDuration(protectRemaining)
            ));
            return;
         }
         case OK -> {
         }
      }

      EconomyService eco = this.plugin.getEconomyService();
      if (eco == null || !eco.has(setter, amount) || !eco.withdraw(setter, amount)) {
         this.send(setter, this.formattedText("messages.not-enough-money", "&cDu hast nicht genug Geld! Benötigt: &e%amount%&c.", "%amount%", this.formatMoney(amount)));
         return;
      }

      ActiveBounty bounty = new ActiveBounty(target.uuid, target.name, setter.getUniqueId(), setter.getName(), amount, System.currentTimeMillis());
      this.activeBounties.put(target.uuid, bounty);
      this.saveLocalDataAsync();
      if (this.dbEnabled) {
         Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> this.upsertBountyInDb(bounty));
      }

      this.refreshPvpPlaceholder(target.uuid);
      setter.playSound(setter.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.85f, 1.2f);
      this.send(setter, this.formattedText(
         "messages.set-success",
         "&aDu hast ein Kopfgeld von &6&l%amount% &aauf &e%target% &agesetzt!",
         "%amount%", this.formatMoney(amount),
         "%target%", target.name
      ));

      Player onlineTarget = Bukkit.getPlayer(target.uuid);
      if (onlineTarget != null && onlineTarget.isOnline()) {
         onlineTarget.playSound(onlineTarget.getLocation(), Sound.ENTITY_WITHER_SPAWN, 0.45f, 1.4f);
         this.send(onlineTarget, this.formattedText(
            "messages.target-hunted-notice",
            "&c&l☠ ACHTUNG! &7Auf dich wurde ein Kopfgeld von &6&l%amount% &7ausgesetzt (&e%setter%&7)! Dein &cPvP ist bis zu deinem Tod im Kampf erzwungen&7.",
            "%amount%", this.formatMoney(amount),
            "%setter%", setter.getName()
         ));
      }

      if (this.config.getBoolean("settings.broadcast-set", true)) {
         String bc = this.formattedText(
            "messages.broadcast-set",
            "&6&l☠ KOPFGELD &8» &e%setter% &7hat &6&l%amount% &7auf &c&l%target% &7ausgesetzt! &8(&cPvP erzwungen!&8)",
            "%setter%", setter.getName(),
            "%amount%", this.formatMoney(amount),
            "%target%", target.name
         );
         for (Player online : Bukkit.getOnlinePlayers()) {
            this.send(online, bc);
         }
      }
   }

   private void handleInfo(CommandSender sender, String[] args) {
      TargetRef target;
      if (args.length < 2) {
         if (!(sender instanceof Player p)) {
            this.send(sender, "&7Verwendung: &f/bounty info <Spieler>");
            return;
         }
         target = new TargetRef(p.getUniqueId(), p.getName(), true);
      } else {
         target = this.resolveTarget(args[1]);
         if (target == null) {
            this.send(sender, this.formattedText("messages.target-not-found", "&cSpieler &e%target% &cwurde nicht gefunden.", "%target%", args[1]));
            return;
         }
      }
      ActiveBounty bounty = this.activeBounties.get(target.uuid);
      if (bounty == null) {
         this.send(sender, this.formattedText("messages.no-bounty", "&7Auf &e%target% &7liegt aktuell kein Kopfgeld.", "%target%", target.name));
         return;
      }
      this.send(sender, this.formattedText(
         "messages.info-active",
         "&6☠ Kopfgeld auf &e%target%&7: &6&l%amount% &8(gesetzt von &f%setter%&8)",
         "%target%", bounty.targetName,
         "%amount%", this.formatMoney(bounty.amount),
         "%setter%", bounty.setterName
      ));
   }

   private void handleTop(CommandSender sender) {
      List<Map.Entry<UUID, HunterStats>> sorted = new ArrayList<>(this.hunterStats.entrySet());
      sorted.removeIf(e -> e.getValue().claimedCount <= 0);
      sorted.sort(Comparator.comparingDouble((Map.Entry<UUID, HunterStats> e) -> e.getValue().totalEarned).reversed());
      if (sorted.isEmpty()) {
         this.sendPath(sender, "messages.top-empty", "&7Es wurden bisher noch keine Kopfgelder kassiert.");
         return;
      }
      this.sendPath(sender, "messages.top-header", "&8&m------&r &6&l☠ TOP KOPFGELDJÄGER &8&m------");
      int limit = Math.min(10, sorted.size());
      for (int i = 0; i < limit; i++) {
         Map.Entry<UUID, HunterStats> entry = sorted.get(i);
         HunterStats s = entry.getValue();
         this.send(sender, this.formattedText(
            "messages.top-entry",
            "&e#%rank% &f%player% &8» &a%claims% Kills &8• &6&l%earned%",
            "%rank%", Integer.toString(i + 1),
            "%player%", s.lastName,
            "%claims%", Integer.toString(s.claimedCount),
            "%earned%", this.formatMoney(s.totalEarned)
         ));
      }
   }

   private boolean handleAdminCommand(CommandSender sender, String[] args) {
      if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return true;
      }
      String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
      switch (sub) {
         case "remove", "delete", "del" -> {
            if (args.length < 2) {
               this.send(sender, "&7Verwendung: &f/bountyadmin remove <Spieler>");
               return true;
            }
            TargetRef target = this.resolveTarget(args[1]);
            if (target == null || !this.activeBounties.containsKey(target.uuid)) {
               this.send(sender, this.formattedText("messages.no-bounty", "&7Auf &e%target% &7liegt aktuell kein Kopfgeld.", "%target%", args[1]));
               return true;
            }
            this.adminRemoveBounty(target.uuid, false);
            this.send(sender, this.formattedText("messages.admin-removed", "&aKopfgeld auf &e%target% &awurde entfernt.", "%target%", target.name));
         }
         case "refund" -> {
            if (args.length < 2) {
               this.send(sender, "&7Verwendung: &f/bountyadmin refund <Spieler>");
               return true;
            }
            TargetRef target = this.resolveTarget(args[1]);
            if (target == null || !this.activeBounties.containsKey(target.uuid)) {
               this.send(sender, this.formattedText("messages.no-bounty", "&7Auf &e%target% &7liegt aktuell kein Kopfgeld.", "%target%", args[1]));
               return true;
            }
            ActiveBounty removed = this.adminRemoveBounty(target.uuid, true);
            this.send(sender, this.formattedText(
               "messages.admin-refunded",
               "&aKopfgeld auf &e%target% &a(&6%amount%&a) wurde entfernt und an &e%setter% &aerstatttet.",
               "%target%", target.name,
               "%amount%", this.formatMoney(removed == null ? 0.0 : removed.amount),
               "%setter%", removed == null ? "?" : removed.setterName
            ));
         }
         case "clear" -> {
            int count = this.activeBounties.size();
            List<UUID> ids = new ArrayList<>(this.activeBounties.keySet());
            this.activeBounties.clear();
            this.targetProtectionUntilMs.clear();
            this.saveLocalDataAsync();
            if (this.dbEnabled) {
               Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
                  for (UUID id : ids) {
                     this.deleteBountyFromDb(id);
                  }
               });
            }
            for (UUID id : ids) {
               this.refreshPvpPlaceholder(id);
            }
            this.send(sender, this.formattedText("messages.admin-cleared", "&aAlle aktiven Kopfgelder (&e%count%&a) wurden entfernt.", "%count%", Integer.toString(count)));
         }
         case "reload" -> {
            this.reloadFeature();
            this.sendPath(sender, "messages.reloaded", "&aKopfgeld-Konfiguration wurde neu geladen.");
         }
         default -> {
            this.send(sender, "&6&lBounty Admin-Befehle:");
            this.send(sender, "&e/bountyadmin remove <Spieler> &8- &7Entfernt das aktive Kopfgeld ohne Erstattung");
            this.send(sender, "&e/bountyadmin refund <Spieler> &8- &7Entfernt das Kopfgeld & erstattet dem Setter");
            this.send(sender, "&e/bountyadmin clear &8- &7Entfernt alle aktiven Kopfgelder");
            this.send(sender, "&e/bountyadmin reload &8- &7Lädt die Kopfgeld-Config neu");
         }
      }
      return true;
   }

   public ActiveBounty adminRemoveBounty(UUID targetId, boolean refundSetter) {
      ActiveBounty removed = this.activeBounties.remove(targetId);
      if (removed == null) {
         return null;
      }
      if (refundSetter && removed.setterId != null) {
         EconomyService eco = this.plugin.getEconomyService();
         if (eco != null) {
            eco.deposit(Bukkit.getOfflinePlayer(removed.setterId), removed.amount);
         }
      }
      this.saveLocalDataAsync();
      if (this.dbEnabled) {
         Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> this.deleteBountyFromDb(targetId));
      }
      this.refreshPvpPlaceholder(targetId);
      return removed;
   }

   // -------------------------------------------------------------------------
   // 6-Reihen Bounty GUI
   // -------------------------------------------------------------------------

   private static final class BountyGuiHolder implements InventoryHolder {
      private final UUID viewer;
      private final int page;
      private Inventory inventory;

      BountyGuiHolder(UUID viewer, int page) {
         this.viewer = viewer;
         this.page = page;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   @SuppressWarnings("deprecation")
   public void openBountyGui(Player player, int page) {
      List<ActiveBounty> list = new ArrayList<>(this.activeBounties.values());
      list.sort(Comparator.comparingDouble((ActiveBounty b) -> b.amount).reversed());

      int perPage = CONTENT_SLOTS.length;
      int totalPages = Math.max(1, (list.size() + perPage - 1) / perPage);
      int safePage = Math.max(0, Math.min(page, totalPages - 1));

      BountyGuiHolder holder = new BountyGuiHolder(player.getUniqueId(), safePage);
      String title = color(this.config.getString("gui.title", "&6Kopfgelder &8(%page%/%pages%)")
         .replace("%page%", Integer.toString(safePage + 1))
         .replace("%pages%", Integer.toString(totalPages)));
      Inventory inv = Bukkit.createInventory(holder, GUI_SIZE, title);
      holder.inventory = inv;

      ItemStack border = this.guiItem(Material.RED_STAINED_GLASS_PANE, " ", List.of(), false);
      ItemStack filler = this.guiItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of(), false);
      for (int i = 0; i < GUI_SIZE; i++) {
         int row = i / 9;
         int col = i % 9;
         inv.setItem(i, (row == 0 || row == 5 || col == 0 || col == 8) ? border : filler);
      }

      if (list.isEmpty()) {
         inv.setItem(22, this.guiItem(
            Material.PAPER,
            "&7Keine aktiven Kopfgelder",
            List.of(
               "&7Momentan wird kein Spieler gejagt!",
               "&8&m----------------------------",
               "&7Setze das erste Kopfgeld mit:",
               "&e/bounty set <Spieler> <Betrag>",
               "&7Mindestbetrag: &6" + this.formatMoney(this.config.getDouble("settings.minimum-amount", 2500.0))
            ),
            false
         ));
      } else {
         int start = safePage * perPage;
         int end = Math.min(list.size(), start + perPage);
         MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
         for (int idx = start; idx < end; idx++) {
            ActiveBounty b = list.get(idx);
            int slot = CONTENT_SLOTS[idx - start];
            Player online = Bukkit.getPlayer(b.targetId);
            boolean onlineLocal = online != null && online.isOnline();
            boolean onlineNet = onlineLocal || (mpb != null && mpb.isOnlineAnywhere(b.targetId));
            String serverLabel = onlineNet
               ? (onlineLocal ? online.getWorld().getName() : (mpb != null ? mpb.getOnlineServerLabel(b.targetId) : "Online"))
               : "Offline";
            String statusLine = onlineNet ? "&a● Online &8(" + serverLabel + ")" : "&7● Offline";

            ItemStack skull = new ItemStack(Material.PLAYER_HEAD);
            ItemMeta rawMeta = skull.getItemMeta();
            if (rawMeta instanceof SkullMeta meta) {
               meta.setOwningPlayer(Bukkit.getOfflinePlayer(b.targetId));
               meta.setDisplayName(color("&c&l☠ " + b.targetName + " &8— &6&l" + this.formatMoney(b.amount)));
               meta.setLore(List.of(
                  color("&8&m----------------------------"),
                  color("&7Kopfgeld: &6&l" + this.formatMoney(b.amount)),
                  color("&7Ausgesetzt von: &e" + b.setterName),
                  color("&7Status: " + statusLine),
                  color("&7PvP: &c&lERZWUNGEN bis zum Tod!"),
                  color("&8&m----------------------------"),
                  color("&7Besiege &c" + b.targetName + " &7im PvP,"),
                  color("&7um das Kopfgeld einzusammeln!")
               ));
               skull.setItemMeta(meta);
            }
            inv.setItem(slot, skull);
         }
      }

      if (safePage > 0) {
         inv.setItem(SLOT_PREV, this.guiItem(Material.ARROW, "&e« Vorherige Seite", List.of("&7Seite " + safePage + "/" + totalPages), false));
      }
      if (safePage + 1 < totalPages) {
         inv.setItem(SLOT_NEXT, this.guiItem(Material.ARROW, "&eNächste Seite »", List.of("&7Seite " + (safePage + 2) + "/" + totalPages), false));
      }

      double min = this.config.getDouble("settings.minimum-amount", 2500.0);
      inv.setItem(SLOT_INFO, this.guiItem(
         Material.GOLD_INGOT,
         "&6&lKopfgeld-Info",
         List.of(
            "&7Aktive Kopfgelder: &e" + list.size(),
            "&7Mindestbetrag: &6" + this.formatMoney(min),
            "&7Dein Jäger-Konto: &a" + this.getClaimedCount(player.getUniqueId()) + " Kills &8(" + this.formatMoney(this.getTotalEarned(player.getUniqueId())) + ")",
            "&8&m----------------------------",
            "&7Setzen: &f/bounty set <Spieler> <Betrag>"
         ),
         true
      ));
      inv.setItem(SLOT_TOP, this.guiItem(
         Material.NETHER_STAR,
         "&e&lTop Kopfgeldjäger",
         List.of("&7Klicke für die Top 10 Jäger im Chat."),
         false
      ));
      inv.setItem(SLOT_CLOSE, this.guiItem(Material.BARRIER, "&c&lSchließen", List.of("&7Schließt das Kopfgeld-Menü."), false));

      player.openInventory(inv);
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
   public void onBountyGuiClick(InventoryClickEvent event) {
      if (!(event.getInventory().getHolder() instanceof BountyGuiHolder holder)) {
         return;
      }
      event.setCancelled(true);
      if (!(event.getWhoClicked() instanceof Player player) || !player.getUniqueId().equals(holder.viewer)) {
         return;
      }
      if (event.getClickedInventory() != event.getView().getTopInventory()) {
         return;
      }
      int slot = event.getRawSlot();
      if (slot == SLOT_CLOSE) {
         player.closeInventory();
      } else if (slot == SLOT_PREV && holder.page > 0) {
         this.openBountyGui(player, holder.page - 1);
      } else if (slot == SLOT_NEXT) {
         this.openBountyGui(player, holder.page + 1);
      } else if (slot == SLOT_TOP) {
         player.closeInventory();
         this.handleTop(player);
      }
   }

   @EventHandler(priority = EventPriority.HIGH)
   public void onBountyGuiDrag(InventoryDragEvent event) {
      if (event.getInventory().getHolder() instanceof BountyGuiHolder) {
         event.setCancelled(true);
      }
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      String cmd = command.getName().toLowerCase(Locale.ROOT);
      if (cmd.equals("bountyadmin")) {
         if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
            return List.of();
         }
         if (args.length == 1) {
            return filterPrefix(List.of("remove", "refund", "clear", "reload"), args[0]);
         }
         if (args.length == 2 && (args[0].equalsIgnoreCase("remove") || args[0].equalsIgnoreCase("refund"))) {
            List<String> hunted = new ArrayList<>();
            for (ActiveBounty b : this.activeBounties.values()) {
               hunted.add(b.targetName);
            }
            return filterPrefix(hunted, args[1]);
         }
         return List.of();
      }

      if (args.length == 1) {
         List<String> opts = new ArrayList<>(List.of("set", "info", "top", "gui"));
         opts.addAll(OfflinePlayerNames.suggest(sender, args[0]));
         return filterPrefix(opts, args[0]);
      }
      if (args.length == 2 && (args[0].equalsIgnoreCase("set") || args[0].equalsIgnoreCase("info"))) {
         return OfflinePlayerNames.suggest(sender, args[1]);
      }
      if (args.length == 3 && args[0].equalsIgnoreCase("set")) {
         return filterPrefix(List.of("2.5k", "5k", "10k", "25k", "50k", "100k"), args[2]);
      }
      return List.of();
   }

   // -------------------------------------------------------------------------
   // Player Lookup & Helpers
   // -------------------------------------------------------------------------

   private TargetRef resolveTarget(String input) {
      if (input == null || input.isBlank()) {
         return null;
      }
      String trimmed = input.trim();
      Player online = Bukkit.getPlayerExact(trimmed);
      if (online != null) {
         return new TargetRef(online.getUniqueId(), online.getName(), true);
      }
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (mpb != null) {
         var netOnline = mpb.findNetworkOnlineByName(trimmed);
         if (netOnline != null && netOnline.uuid() != null) {
            return new TargetRef(netOnline.uuid(), netOnline.name(), true);
         }
      }
      for (ActiveBounty b : this.activeBounties.values()) {
         if (trimmed.equalsIgnoreCase(b.targetName)) {
            return new TargetRef(b.targetId, b.targetName, false);
         }
      }
      OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(trimmed);
      if (cached != null && cached.getUniqueId() != null) {
         return new TargetRef(cached.getUniqueId(), cached.getName() != null ? cached.getName() : trimmed, false);
      }
      if (mpb != null) {
         UUID mpbId = mpb.resolveUuidByNameFromMpb(trimmed);
         if (mpbId != null) {
            String known = mpb.getCachedNetworkName(mpbId);
            return new TargetRef(mpbId, known != null ? known : trimmed, false);
         }
      }
      return null;
   }

   private static String formatDuration(long ms) {
      long totalSec = Math.max(1L, (ms + 999L) / 1000L);
      long min = totalSec / 60L;
      long sec = totalSec % 60L;
      if (min > 0L) {
         return min + "m " + sec + "s";
      }
      return sec + "s";
   }

   private static List<String> filterPrefix(List<String> options, String prefix) {
      String low = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
      List<String> out = new ArrayList<>();
      for (String opt : options) {
         if (opt != null && opt.toLowerCase(Locale.ROOT).startsWith(low)) {
            out.add(opt);
         }
      }
      return out;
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

   // -------------------------------------------------------------------------
   // Local YAML Persistence (features/bounty/bounties.yml)
   // -------------------------------------------------------------------------

   private synchronized void loadLocalData() {
      this.activeBounties.clear();
      this.hunterStats.clear();
      if (!this.dataFile.isFile()) {
         return;
      }
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(this.dataFile);
      ConfigurationSection bSec = yaml.getConfigurationSection("active");
      if (bSec != null) {
         for (String key : bSec.getKeys(false)) {
            try {
               UUID targetId = UUID.fromString(key);
               ConfigurationSection s = bSec.getConfigurationSection(key);
               if (s != null) {
                  String tName = s.getString("target-name", key.substring(0, 8));
                  UUID setterId = null;
                  String rawSetter = s.getString("setter-uuid", "");
                  if (rawSetter != null && !rawSetter.isBlank()) {
                     try {
                        setterId = UUID.fromString(rawSetter);
                     } catch (IllegalArgumentException ignored) {
                     }
                  }
                  String sName = s.getString("setter-name", "Unbekannt");
                  double amount = Math.max(0.0, s.getDouble("amount", 0.0));
                  long created = s.getLong("created-at", System.currentTimeMillis());
                  if (amount > 0.0) {
                     this.activeBounties.put(targetId, new ActiveBounty(targetId, tName, setterId, sName, amount, created));
                  }
               }
            } catch (IllegalArgumentException ignored) {
            }
         }
      }
      ConfigurationSection hSec = yaml.getConfigurationSection("stats");
      if (hSec != null) {
         for (String key : hSec.getKeys(false)) {
            try {
               UUID hunterId = UUID.fromString(key);
               ConfigurationSection s = hSec.getConfigurationSection(key);
               if (s != null) {
                  HunterStats hs = new HunterStats(s.getString("name", key.substring(0, 8)));
                  hs.claimedCount = Math.max(0, s.getInt("claims", 0));
                  hs.totalEarned = Math.max(0.0, s.getDouble("earned", 0.0));
                  this.hunterStats.put(hunterId, hs);
               }
            } catch (IllegalArgumentException ignored) {
            }
         }
      }
   }

   private void saveLocalDataAsync() {
      if (!this.plugin.isEnabled()) {
         this.saveLocalDataNow();
         return;
      }
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, this::saveLocalDataNow);
   }

   private synchronized void saveLocalDataNow() {
      YamlConfiguration yaml = new YamlConfiguration();
      for (ActiveBounty b : this.activeBounties.values()) {
         String base = "active." + b.targetId;
         yaml.set(base + ".target-name", b.targetName);
         yaml.set(base + ".setter-uuid", b.setterId == null ? "" : b.setterId.toString());
         yaml.set(base + ".setter-name", b.setterName);
         yaml.set(base + ".amount", b.amount);
         yaml.set(base + ".created-at", b.createdAtMs);
      }
      for (Map.Entry<UUID, HunterStats> e : this.hunterStats.entrySet()) {
         String base = "stats." + e.getKey();
         yaml.set(base + ".name", e.getValue().lastName);
         yaml.set(base + ".claims", e.getValue().claimedCount);
         yaml.set(base + ".earned", e.getValue().totalEarned);
      }

      Path target = this.dataFile.toPath();
      Path parent = target.getParent();
      Path temp = null;
      try {
         if (parent != null) {
            Files.createDirectories(parent);
         }
         temp = Files.createTempFile(parent, "bounties-", ".tmp");
         yaml.save(temp.toFile());
         try (FileChannel ch = FileChannel.open(temp, StandardOpenOption.WRITE)) {
            ch.force(true);
         } catch (IOException ignored) {
         }
         try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
         } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
         }
      } catch (IOException ex) {
         this.plugin.getLogger().warning("[Bounty] Daten konnten nicht gespeichert werden: " + ex.getMessage());
      } finally {
         if (temp != null) {
            try {
               Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
         }
      }
   }

   // -------------------------------------------------------------------------
   // Optional MySQL / MariaDB Sync
   // -------------------------------------------------------------------------

   private Connection openDbConnection() throws SQLException {
      String host = this.config.getString("database.host", "127.0.0.1");
      int port = this.config.getInt("database.port", 3306);
      String db = this.config.getString("database.database", "minecraft");
      String user = this.config.getString("database.username", "root");
      String pass = this.config.getString("database.password", "");
      boolean ssl = this.config.getBoolean("database.use-ssl", false);
      String url = "jdbc:mysql://" + host + ":" + port + "/" + db + "?useSSL=" + ssl + "&allowPublicKeyRetrieval=true&autoReconnect=true";
      return ResilientJdbc.getConnection(url, user, pass);
   }

   private void initDatabaseSchema() {
      try (Connection conn = this.openDbConnection(); Statement st = conn.createStatement()) {
         st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + this.dbTablePrefix + "bounties` ("
            + "`target_uuid` VARCHAR(36) PRIMARY KEY,"
            + "`target_name` VARCHAR(32) NOT NULL,"
            + "`setter_uuid` VARCHAR(36) NOT NULL,"
            + "`setter_name` VARCHAR(32) NOT NULL,"
            + "`amount` DOUBLE NOT NULL,"
            + "`created_at` BIGINT NOT NULL)");
         st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + this.dbTablePrefix + "bounty_stats` ("
            + "`hunter_uuid` VARCHAR(36) PRIMARY KEY,"
            + "`hunter_name` VARCHAR(32) NOT NULL,"
            + "`claims` INT NOT NULL DEFAULT 0,"
            + "`earned` DOUBLE NOT NULL DEFAULT 0)");
      } catch (SQLException ex) {
         this.plugin.getLogger().warning("[Bounty] DB-Schema konnte nicht erstellt werden: " + ex.getMessage());
      }
   }

   private void pullFromDatabase() {
      if (!this.dbEnabled) {
         return;
      }
      try (Connection conn = this.openDbConnection()) {
         Map<UUID, ActiveBounty> remoteBounties = new ConcurrentHashMap<>();
         try (PreparedStatement ps = conn.prepareStatement("SELECT target_uuid, target_name, setter_uuid, setter_name, amount, created_at FROM `" + this.dbTablePrefix + "bounties`");
              ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
               try {
                  UUID targetId = UUID.fromString(rs.getString(1));
                  String targetName = rs.getString(2);
                  UUID setterId = UUID.fromString(rs.getString(3));
                  String setterName = rs.getString(4);
                  double amount = rs.getDouble(5);
                  long created = rs.getLong(6);
                  remoteBounties.put(targetId, new ActiveBounty(targetId, targetName, setterId, setterName, amount, created));
               } catch (IllegalArgumentException ignored) {
               }
            }
         }
         this.activeBounties.clear();
         this.activeBounties.putAll(remoteBounties);

         try (PreparedStatement ps = conn.prepareStatement("SELECT hunter_uuid, hunter_name, claims, earned FROM `" + this.dbTablePrefix + "bounty_stats`");
              ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
               try {
                  UUID hunterId = UUID.fromString(rs.getString(1));
                  HunterStats hs = new HunterStats(rs.getString(2));
                  hs.claimedCount = rs.getInt(3);
                  hs.totalEarned = rs.getDouble(4);
                  this.hunterStats.put(hunterId, hs);
               } catch (IllegalArgumentException ignored) {
               }
            }
         }
         if (this.plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(this.plugin, this::refreshAllPvpPlaceholders);
         }
      } catch (SQLException ex) {
         this.plugin.getLogger().warning("[Bounty] DB-Sync fehlgeschlagen: " + ex.getMessage());
      }
   }

   private void upsertBountyInDb(ActiveBounty b) {
      try (Connection conn = this.openDbConnection();
           PreparedStatement ps = conn.prepareStatement(
              "REPLACE INTO `" + this.dbTablePrefix + "bounties` (target_uuid, target_name, setter_uuid, setter_name, amount, created_at) VALUES (?, ?, ?, ?, ?, ?)")) {
         ps.setString(1, b.targetId.toString());
         ps.setString(2, b.targetName);
         ps.setString(3, b.setterId == null ? "" : b.setterId.toString());
         ps.setString(4, b.setterName);
         ps.setDouble(5, b.amount);
         ps.setLong(6, b.createdAtMs);
         ps.executeUpdate();
      } catch (SQLException ex) {
         this.plugin.getLogger().warning("[Bounty] DB-Speichern fehlgeschlagen: " + ex.getMessage());
      }
   }

   private void deleteBountyFromDb(UUID targetId) {
      try (Connection conn = this.openDbConnection();
           PreparedStatement ps = conn.prepareStatement("DELETE FROM `" + this.dbTablePrefix + "bounties` WHERE target_uuid = ?")) {
         ps.setString(1, targetId.toString());
         ps.executeUpdate();
      } catch (SQLException ex) {
         this.plugin.getLogger().warning("[Bounty] DB-Löschen fehlgeschlagen: " + ex.getMessage());
      }
   }

   private void upsertHunterStatsInDb(UUID hunterId, HunterStats stats) {
      try (Connection conn = this.openDbConnection();
           PreparedStatement ps = conn.prepareStatement(
              "REPLACE INTO `" + this.dbTablePrefix + "bounty_stats` (hunter_uuid, hunter_name, claims, earned) VALUES (?, ?, ?, ?)")) {
         ps.setString(1, hunterId.toString());
         ps.setString(2, stats.lastName);
         ps.setInt(3, stats.claimedCount);
         ps.setDouble(4, stats.totalEarned);
         ps.executeUpdate();
      } catch (SQLException ex) {
         this.plugin.getLogger().warning("[Bounty] DB-Statistik-Update fehlgeschlagen: " + ex.getMessage());
      }
   }

   // -------------------------------------------------------------------------
   // Data Models
   // -------------------------------------------------------------------------

   public static final class ActiveBounty {
      public final UUID targetId;
      public volatile String targetName;
      public final UUID setterId;
      public final String setterName;
      public final double amount;
      public final long createdAtMs;

      public ActiveBounty(UUID targetId, String targetName, UUID setterId, String setterName, double amount, long createdAtMs) {
         this.targetId = targetId;
         this.targetName = targetName == null ? "?" : targetName;
         this.setterId = setterId;
         this.setterName = setterName == null ? "Unbekannt" : setterName;
         this.amount = amount;
         this.createdAtMs = createdAtMs;
      }
   }

   static final class HunterStats {
      volatile String lastName;
      volatile int claimedCount;
      volatile double totalEarned;

      HunterStats(String lastName) {
         this.lastName = lastName == null ? "?" : lastName;
      }
   }

   private record CombatTag(UUID attackerId, String attackerName, long timestampMs) {
   }

   private record TargetRef(UUID uuid, String name, boolean online) {
   }
}
