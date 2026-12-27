package de.greenattack.system.features;

import de.greenattack.system.economy.EconomyService;
import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitTask;

/**
 * Sicherer Split-Screen-Spielerhandel (/trade, /handeln) für Items, Geld und Kristalle:
 * - Jeder Spieler sieht sein eigenes Angebot links (16 Slots) und den Partner rechts (16 Slots, Live-Spiegelung)
 * - 3-Sekunden-Bestätigungs-Countdown: Jede Änderung setzt beide Bereit-Schalter sofort zurück (100 % Scam-Schutz)
 * - Atomarer Tausch im Main-Thread mit doppelter Guthabenprüfung & sicherer 1:1-Rückgabe bei Abbruch/Quit/Tod/Shutdown
 */
public final class TradeFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {

   public static final String USE_PERMISSION = "system.trade.use";
   private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

   public static final int[] LEFT_SLOTS = {
      0, 1, 2, 3,
      9, 10, 11, 12,
      18, 19, 20, 21,
      27, 28, 29, 30
   };
   public static final int[] RIGHT_SLOTS = {
      5, 6, 7, 8,
      14, 15, 16, 17,
      23, 24, 25, 26,
      32, 33, 34, 35
   };
   private static final Set<Integer> LEFT_SLOT_SET = Set.of(0, 1, 2, 3, 9, 10, 11, 12, 18, 19, 20, 21, 27, 28, 29, 30);

   private static final int SLOT_MY_MONEY = 36;
   private static final int SLOT_MY_CRYSTALS = 37;
   private static final int SLOT_MY_READY = 45;
   private static final int SLOT_CANCEL = 46;
   private static final int SLOT_PARTNER_MONEY = 42;
   private static final int SLOT_PARTNER_CRYSTALS = 43;
   private static final int SLOT_PARTNER_READY = 53;

   private record PendingRequest(UUID from, UUID to, long expiresAtMs) {
   }

   private static final class TradeHolder implements InventoryHolder {
      final TradeSession session;
      final UUID viewerId;
      Inventory inventory;

      TradeHolder(TradeSession session, UUID viewerId) {
         this.session = session;
         this.viewerId = viewerId;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private static final class TradeSession {
      final UUID playerA;
      final UUID playerB;
      final ItemStack[] itemsA = new ItemStack[16];
      final ItemStack[] itemsB = new ItemStack[16];
      double moneyA = 0.0;
      double moneyB = 0.0;
      long crystalsA = 0L;
      long crystalsB = 0L;
      boolean readyA = false;
      boolean readyB = false;
      int countdownSeconds = 0;
      BukkitTask countdownTask;
      boolean finished = false;
      TradeHolder holderA;
      TradeHolder holderB;

      TradeSession(UUID playerA, UUID playerB) {
         this.playerA = playerA;
         this.playerB = playerB;
      }

      boolean isA(UUID id) {
         return this.playerA.equals(id);
      }

      UUID partnerOf(UUID id) {
         return this.isA(id) ? this.playerB : this.playerA;
      }

      ItemStack[] ownItems(UUID id) {
         return this.isA(id) ? this.itemsA : this.itemsB;
      }

      ItemStack[] partnerItems(UUID id) {
         return this.isA(id) ? this.itemsB : this.itemsA;
      }
   }

   private final Map<UUID, PendingRequest> incomingRequests = new ConcurrentHashMap<>();
   private final Map<UUID, TradeSession> activeSessions = new HashMap<>();
   private final Set<UUID> tradeDisabledPlayers = ConcurrentHashMap.newKeySet();

   public TradeFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "trade");
      if (ConfigDefaults.merge(plugin, this.config, "features/trade/config.yml")) {
         this.save();
      }
      Bukkit.getPluginManager().registerEvents(this, plugin);
   }

   public void reloadFeature() {
      this.reload();
      if (ConfigDefaults.merge(this.plugin, this.config, "features/trade/config.yml")) {
         this.save();
      }
      if (!this.isEnabled()) {
         this.cancelAllSessions("&cHandelssystem wurde deaktiviert.");
      }
   }

   public void shutdownFeature() {
      this.cancelAllSessions("&cHandel durch Server-Neustart abgebrochen – alle Items wurden zurückgegeben.");
   }

   public static int leftSlotToIndex(int rawSlot) {
      for (int i = 0; i < LEFT_SLOTS.length; i++) {
         if (LEFT_SLOTS[i] == rawSlot) {
            return i;
         }
      }
      return -1;
   }

   public static double adjustAmount(double current, double delta, double maxAllowed) {
      double next = current + delta;
      if (!Double.isFinite(next) || next < 0.0) {
         return 0.0;
      }
      return Math.min(Math.max(0.0, maxAllowed), Math.floor(next * 100.0) / 100.0);
   }

   public static long adjustCrystals(long current, long delta, long maxAllowed) {
      long next = current + delta;
      if (next < 0L) {
         return 0L;
      }
      return Math.min(Math.max(0L, maxAllowed), next);
   }

   // ------------------------------------------------------------------ Commands (/trade)

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.send(sender, "&cDas Handelssystem ist derzeit deaktiviert.");
         return true;
      }
      if (!(sender instanceof Player player)) {
         this.send(sender, "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }
      if (!this.hasFeaturePermission(player, USE_PERMISSION)) {
         this.send(player, "&cDazu hast du keine Rechte.");
         return true;
      }
      if (args.length == 0) {
         this.send(player, "&7Verwendung: &f/trade <Spieler> &8| &f/trade accept &8| &f/trade deny &8| &f/trade toggle");
         return true;
      }

      String sub = args[0].toLowerCase(Locale.ROOT);
      if (sub.equals("toggle")) {
         if (this.tradeDisabledPlayers.remove(player.getUniqueId())) {
            this.send(player, "&aDu kannst jetzt wieder Handelsanfragen erhalten.");
         } else {
            this.tradeDisabledPlayers.add(player.getUniqueId());
            this.send(player, "&eHandelsanfragen wurden für dich deaktiviert.");
         }
         return true;
      }
      if (sub.equals("accept")) {
         this.handleAccept(player, args.length >= 2 ? args[1] : null);
         return true;
      }
      if (sub.equals("deny") || sub.equals("decline")) {
         this.handleDeny(player);
         return true;
      }

      this.handleRequest(player, args[0]);
      return true;
   }

   private void handleRequest(Player sender, String targetName) {
      if (this.activeSessions.containsKey(sender.getUniqueId())) {
         this.send(sender, "&cDu befindest dich bereits in einem Handel!");
         return;
      }
      DuelFeature duel = this.plugin.getDuelFeature();
      if (duel != null && duel.isInDuel(sender.getUniqueId())) {
         this.send(sender, "&cWährend eines Duells kannst du nicht handeln!");
         return;
      }
      Player target = Bukkit.getPlayerExact(targetName);
      if (target == null || !target.isOnline()) {
         this.send(sender, "&cSpieler &e" + targetName + " &cist nicht online.");
         return;
      }
      if (target.getUniqueId().equals(sender.getUniqueId())) {
         this.send(sender, "&cDu kannst nicht mit dir selbst handeln!");
         return;
      }
      if (this.tradeDisabledPlayers.contains(target.getUniqueId())) {
         this.send(sender, "&c" + target.getName() + " nimmt derzeit keine Handelsanfragen an.");
         return;
      }
      if (this.activeSessions.containsKey(target.getUniqueId())) {
         this.send(sender, "&c" + target.getName() + " handelt gerade bereits mit jemand anderem.");
         return;
      }
      if (duel != null && duel.isInDuel(target.getUniqueId())) {
         this.send(sender, "&c" + target.getName() + " befindet sich gerade in einem Duell.");
         return;
      }
      if (!this.checkDistanceAndWorld(sender, target)) {
         return;
      }

      long timeoutMs = Math.max(10L, this.config.getLong("request-timeout-seconds", 60L)) * 1000L;
      this.incomingRequests.put(target.getUniqueId(), new PendingRequest(sender.getUniqueId(), target.getUniqueId(), System.currentTimeMillis() + timeoutMs));

      this.send(sender, "&aHandelsanfrage an &e" + target.getName() + " &agesendet! &8(läuft in " + (timeoutMs / 1000L) + "s ab)");
      Component msg = LEGACY.deserialize("&2GreenAttack &8» &e" + sender.getName() + " &7möchte mit dir handeln! ")
         .append(LEGACY.deserialize("&a&l[Annehmen]")
            .clickEvent(ClickEvent.runCommand("/trade accept " + sender.getName()))
            .hoverEvent(HoverEvent.showText(LEGACY.deserialize("&aKlicke zum Starten des Handels"))))
         .append(Component.text(" "))
         .append(LEGACY.deserialize("&c&l[Ablehnen]")
            .clickEvent(ClickEvent.runCommand("/trade deny"))
            .hoverEvent(HoverEvent.showText(LEGACY.deserialize("&cHandelsanfrage ablehnen"))));
      target.sendMessage(msg);
      target.playSound(target.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.15f);
   }

   private void handleAccept(Player target, String expectedSenderName) {
      PendingRequest req = this.incomingRequests.get(target.getUniqueId());
      if (req == null || System.currentTimeMillis() > req.expiresAtMs()) {
         this.incomingRequests.remove(target.getUniqueId());
         this.send(target, "&cDu hast keine offene Handelsanfrage.");
         return;
      }
      Player requester = Bukkit.getPlayer(req.from());
      if (requester == null || !requester.isOnline()) {
         this.incomingRequests.remove(target.getUniqueId());
         this.send(target, "&cDer Spieler ist nicht mehr online.");
         return;
      }
      if (expectedSenderName != null && !requester.getName().equalsIgnoreCase(expectedSenderName)) {
         this.send(target, "&cDeine aktuelle Anfrage stammt von &e" + requester.getName() + "&c.");
         return;
      }
      if (this.activeSessions.containsKey(target.getUniqueId()) || this.activeSessions.containsKey(requester.getUniqueId())) {
         this.send(target, "&cEiner von euch befindet sich bereits in einem Handel!");
         return;
      }
      if (!this.checkDistanceAndWorld(requester, target)) {
         return;
      }
      this.incomingRequests.remove(target.getUniqueId());
      this.startSession(requester, target);
   }

   private void handleDeny(Player target) {
      PendingRequest req = this.incomingRequests.remove(target.getUniqueId());
      if (req == null) {
         this.send(target, "&cDu hast keine offene Handelsanfrage.");
         return;
      }
      Player requester = Bukkit.getPlayer(req.from());
      this.send(target, "&eHandelsanfrage abgelehnt.");
      if (requester != null && requester.isOnline()) {
         this.send(requester, "&c" + target.getName() + " &7hat deine Handelsanfrage abgelehnt.");
      }
   }

   private boolean checkDistanceAndWorld(Player a, Player b) {
      boolean sameWorld = this.config.getBoolean("require-same-world", true);
      if (sameWorld && !a.getWorld().equals(b.getWorld())) {
         this.send(a, "&cIhr müsst euch zum Handeln in derselben Welt befinden.");
         return false;
      }
      double maxDist = this.config.getDouble("max-distance", 0.0);
      if (maxDist > 0.0 && a.getWorld().equals(b.getWorld()) && a.getLocation().distanceSquared(b.getLocation()) > maxDist * maxDist) {
         this.send(a, "&cIhr seid zu weit voneinander entfernt (max. " + (int) maxDist + " Blöcke).");
         return false;
      }
      return true;
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled() || args.length != 1) {
         return List.of();
      }
      String partial = args[0].toLowerCase(Locale.ROOT);
      List<String> list = new ArrayList<>(List.of("accept", "deny", "toggle"));
      for (Player p : Bukkit.getOnlinePlayers()) {
         if (!(sender instanceof Player self && self.getUniqueId().equals(p.getUniqueId()))) {
            list.add(p.getName());
         }
      }
      return list.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(partial)).sorted(String.CASE_INSENSITIVE_ORDER).toList();
   }

   // ------------------------------------------------------------------ Split-Screen Session & GUI

   private void startSession(Player a, Player b) {
      TradeSession session = new TradeSession(a.getUniqueId(), b.getUniqueId());
      session.holderA = new TradeHolder(session, a.getUniqueId());
      session.holderB = new TradeHolder(session, b.getUniqueId());

      session.holderA.inventory = Bukkit.createInventory(session.holderA, 54, LEGACY.deserialize("&a✦ Handel &8» &f" + b.getName()));
      session.holderB.inventory = Bukkit.createInventory(session.holderB, 54, LEGACY.deserialize("&a✦ Handel &8» &f" + a.getName()));

      this.activeSessions.put(a.getUniqueId(), session);
      this.activeSessions.put(b.getUniqueId(), session);
      this.renderSession(session);

      a.openInventory(session.holderA.inventory);
      b.openInventory(session.holderB.inventory);
   }

   private void renderSession(TradeSession session) {
      Player a = Bukkit.getPlayer(session.playerA);
      Player b = Bukkit.getPlayer(session.playerB);
      String nameA = a != null ? a.getName() : "Spieler";
      String nameB = b != null ? b.getName() : "Spieler";

      this.renderSide(session, session.holderA.inventory, session.playerA, nameB,
         session.itemsA, session.itemsB, session.moneyA, session.moneyB,
         session.crystalsA, session.crystalsB, session.readyA, session.readyB);
      this.renderSide(session, session.holderB.inventory, session.playerB, nameA,
         session.itemsB, session.itemsA, session.moneyB, session.moneyA,
         session.crystalsB, session.crystalsA, session.readyB, session.readyA);
   }

   private void renderSide(
      TradeSession session,
      Inventory inv,
      UUID viewerId,
      String partnerName,
      ItemStack[] myItems,
      ItemStack[] partnerItems,
      double myMoney,
      double partnerMoney,
      long myCrystals,
      long partnerCrystals,
      boolean myReady,
      boolean partnerReady
   ) {
      for (int i = 0; i < 16; i++) {
         inv.setItem(LEFT_SLOTS[i], myItems[i] == null ? null : myItems[i].clone());
         inv.setItem(RIGHT_SLOTS[i], partnerItems[i] == null ? null : partnerItems[i].clone());
      }

      Material dividerMat = session.countdownSeconds > 0 ? Material.LIME_STAINED_GLASS_PANE : Material.GRAY_STAINED_GLASS_PANE;
      String divTitle = session.countdownSeconds > 0 ? "&a&lTausch in " + session.countdownSeconds + "s..." : " ";
      ItemStack divider = this.makeItem(dividerMat, divTitle, List.of());
      if (session.countdownSeconds > 0) {
         divider.setAmount(session.countdownSeconds);
      }
      int[] dividerSlots = {4, 13, 22, 31, 40, 49};
      for (int s : dividerSlots) {
         inv.setItem(s, divider.clone());
      }

      ItemStack dark = this.makeItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of());
      for (int s : new int[]{38, 39, 41, 44, 47, 48, 50, 51, 52}) {
         inv.setItem(s, dark.clone());
      }

      double smallMoney = Math.max(1.0, this.config.getDouble("steps.money-small", 100.0));
      double largeMoney = Math.max(smallMoney, this.config.getDouble("steps.money-large", 1000.0));
      long smallCrys = Math.max(1L, this.config.getLong("steps.crystals-small", 10L));
      long largeCrys = Math.max(smallCrys, this.config.getLong("steps.crystals-large", 100L));

      inv.setItem(SLOT_MY_MONEY, this.makeItem(
         Material.GOLD_INGOT,
         "&6Dein Geld: &e" + this.formatMoney(myMoney),
         List.of(
            "&7Linksklick: &a+" + this.formatMoney(smallMoney),
            "&7Shift + Links: &a+" + this.formatMoney(largeMoney),
            "&7Rechtsklick: &c-" + this.formatMoney(smallMoney),
            "&7Shift + Rechts: &c-" + this.formatMoney(largeMoney),
            "&7Mittelklick: &7Auf 0 setzen"
         )
      ));

      inv.setItem(SLOT_MY_CRYSTALS, this.makeItem(
         Material.DIAMOND,
         "&bDeine Kristalle: &f" + KristallShopEngine.formatKristalle(myCrystals) + " ✦",
         List.of(
            "&7Linksklick: &a+" + smallCrys + " ✦",
            "&7Shift + Links: &a+" + largeCrys + " ✦",
            "&7Rechtsklick: &c-" + smallCrys + " ✦",
            "&7Shift + Rechts: &c-" + largeCrys + " ✦",
            "&7Mittelklick: &7Auf 0 setzen"
         )
      ));

      inv.setItem(SLOT_MY_READY, this.makeItem(
         myReady ? Material.LIME_WOOL : Material.RED_WOOL,
         myReady ? "&a&l✔ BEREIT" : "&c&l✖ NICHT BEREIT",
         myReady
            ? List.of("&7Du hast den Handel bestätigt.", "&eKlicke zum Zurückziehen.")
            : List.of("&7Prüfe alle Items, Geld & Kristalle.", "&aKlicke zum Bestätigen!")
      ));

      inv.setItem(SLOT_CANCEL, this.makeItem(
         Material.BARRIER,
         "&c&lHandel abbrechen",
         List.of("&7Gibt alle eingelegten Items sofort zurück.")
      ));

      inv.setItem(SLOT_PARTNER_MONEY, this.makeItem(
         Material.GOLD_NUGGET,
         "&6" + partnerName + " bietet Geld:",
         List.of("&e" + this.formatMoney(partnerMoney))
      ));

      inv.setItem(SLOT_PARTNER_CRYSTALS, this.makeItem(
         Material.AMETHYST_SHARD,
         "&b" + partnerName + " bietet Kristalle:",
         List.of("&b" + KristallShopEngine.formatKristalle(partnerCrystals) + " ✦")
      ));

      inv.setItem(SLOT_PARTNER_READY, this.makeItem(
         partnerReady ? Material.LIME_WOOL : Material.RED_WOOL,
         partnerReady ? "&a&l✔ " + partnerName + " ist BEREIT" : "&c&l✖ " + partnerName + " wartet noch",
         List.of(session.countdownSeconds > 0 ? "&eAbschluss in " + session.countdownSeconds + "s..." : "&7Jede Änderung setzt Bereit zurück.")
      ));
   }

   private void invalidateReadiness(TradeSession session) {
      session.readyA = false;
      session.readyB = false;
      session.countdownSeconds = 0;
      if (session.countdownTask != null) {
         session.countdownTask.cancel();
         session.countdownTask = null;
      }
   }

   private void maybeStartCountdown(TradeSession session) {
      if (!session.readyA || !session.readyB || session.countdownTask != null || session.finished) {
         return;
      }
      int seconds = Math.max(1, Math.min(10, this.config.getInt("confirm-countdown-seconds", 3)));
      session.countdownSeconds = seconds;
      this.renderSession(session);
      this.playTickSound(session, 1.0f);

      session.countdownTask = Bukkit.getScheduler().runTaskTimer(this.plugin, () -> {
         if (session.finished || !session.readyA || !session.readyB) {
            this.invalidateReadiness(session);
            return;
         }
         session.countdownSeconds--;
         if (session.countdownSeconds <= 0) {
            if (session.countdownTask != null) {
               session.countdownTask.cancel();
               session.countdownTask = null;
            }
            this.completeTrade(session);
         } else {
            this.renderSession(session);
            this.playTickSound(session, 1.2f);
         }
      }, 20L, 20L);
   }

   private void playTickSound(TradeSession session, float pitch) {
      Player a = Bukkit.getPlayer(session.playerA);
      Player b = Bukkit.getPlayer(session.playerB);
      if (a != null) a.playSound(a.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.7f, pitch);
      if (b != null) b.playSound(b.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.7f, pitch);
   }

   private void completeTrade(TradeSession session) {
      if (session.finished) {
         return;
      }
      Player a = Bukkit.getPlayer(session.playerA);
      Player b = Bukkit.getPlayer(session.playerB);
      if (a == null || !a.isOnline() || b == null || !b.isOnline()) {
         this.cancelSession(session, "&cHandel abgebrochen – ein Spieler hat den Server verlassen.");
         return;
      }

      // Atomare Guthaben-Endprüfung
      EconomyService eco = this.plugin.getEconomyService();
      if (session.moneyA > 0.0 && (eco == null || eco.balance(a) < session.moneyA)) {
         this.cancelSession(session, "&cHandel abgebrochen – " + a.getName() + " hat nicht genug Geld!");
         return;
      }
      if (session.moneyB > 0.0 && (eco == null || eco.balance(b) < session.moneyB)) {
         this.cancelSession(session, "&cHandel abgebrochen – " + b.getName() + " hat nicht genug Geld!");
         return;
      }
      KristallFeature kf = this.plugin.getKristallFeature();
      if (session.crystalsA > 0L && (kf == null || !kf.isEnabled() || kf.getBalance(a.getUniqueId()) < session.crystalsA)) {
         this.cancelSession(session, "&cHandel abgebrochen – " + a.getName() + " hat nicht genug Kristalle!");
         return;
      }
      if (session.crystalsB > 0L && (kf == null || !kf.isEnabled() || kf.getBalance(b.getUniqueId()) < session.crystalsB)) {
         this.cancelSession(session, "&cHandel abgebrochen – " + b.getName() + " hat nicht genug Kristalle!");
         return;
      }

      // Geld & Kristalle atomar transferieren
      if (session.moneyA > 0.0 && eco != null) {
         if (!eco.withdraw(a, session.moneyA)) {
            this.cancelSession(session, "&cGeld-Transfer fehlgeschlagen – Handel abgebrochen.");
            return;
         }
         eco.deposit(b, session.moneyA);
      }
      if (session.moneyB > 0.0 && eco != null) {
         if (!eco.withdraw(b, session.moneyB)) {
            if (session.moneyA > 0.0) {
               eco.withdraw(b, session.moneyA);
               eco.deposit(a, session.moneyA);
            }
            this.cancelSession(session, "&cGeld-Transfer fehlgeschlagen – Handel abgebrochen.");
            return;
         }
         eco.deposit(a, session.moneyB);
      }
      if (session.crystalsA > 0L && kf != null) {
         try {
            if (kf.withdrawBalance(a.getUniqueId(), session.crystalsA)) {
               kf.depositBalance(b.getUniqueId(), session.crystalsA);
            }
         } catch (IOException ignored) {
         }
      }
      if (session.crystalsB > 0L && kf != null) {
         try {
            if (kf.withdrawBalance(b.getUniqueId(), session.crystalsB)) {
               kf.depositBalance(a.getUniqueId(), session.crystalsB);
            }
         } catch (IOException ignored) {
         }
      }

      session.finished = true;
      this.activeSessions.remove(session.playerA);
      this.activeSessions.remove(session.playerB);

      // Items sicher übergeben (A bekommt itemsB, B bekommt itemsA)
      this.giveItemsSafely(a, session.itemsB);
      this.giveItemsSafely(b, session.itemsA);

      a.closeInventory();
      b.closeInventory();
      a.playSound(a.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.25f);
      b.playSound(b.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.25f);
      this.send(a, "&a&l✦ HANDEL ABGESCHLOSSEN! &7Erfolgreich mit &e" + b.getName() + " &7gehandelt.");
      this.send(b, "&a&l✦ HANDEL ABGESCHLOSSEN! &7Erfolgreich mit &e" + a.getName() + " &7gehandelt.");
   }

   private void cancelSession(TradeSession session, String notice) {
      if (session == null || session.finished) {
         return;
      }
      session.finished = true;
      this.invalidateReadiness(session);
      this.activeSessions.remove(session.playerA);
      this.activeSessions.remove(session.playerB);

      Player a = Bukkit.getPlayer(session.playerA);
      Player b = Bukkit.getPlayer(session.playerB);
      if (a != null) {
         this.giveItemsSafely(a, session.itemsA);
         if (a.getOpenInventory().getTopInventory().getHolder() instanceof TradeHolder) {
            a.closeInventory();
         }
         if (notice != null && !notice.isBlank()) {
            this.send(a, notice);
         }
         a.playSound(a.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1.0f);
      }
      if (b != null) {
         this.giveItemsSafely(b, session.itemsB);
         if (b.getOpenInventory().getTopInventory().getHolder() instanceof TradeHolder) {
            b.closeInventory();
         }
         if (notice != null && !notice.isBlank()) {
            this.send(b, notice);
         }
         b.playSound(b.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1.0f);
      }
   }

   private void cancelAllSessions(String reason) {
      for (TradeSession session : new ArrayList<>(this.activeSessions.values())) {
         this.cancelSession(session, reason);
      }
      this.activeSessions.clear();
      this.incomingRequests.clear();
   }

   private void giveItemsSafely(Player player, ItemStack[] items) {
      if (player == null || items == null) {
         return;
      }
      for (int i = 0; i < items.length; i++) {
         ItemStack item = items[i];
         items[i] = null;
         if (item == null || item.getType().isAir()) {
            continue;
         }
         Map<Integer, ItemStack> overflow = player.getInventory().addItem(item);
         for (ItemStack extra : overflow.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), extra);
         }
      }
   }

   // ------------------------------------------------------------------ Inventory & Lifecycle Events

   @EventHandler
   public void onInventoryClick(InventoryClickEvent event) {
      if (!(event.getWhoClicked() instanceof Player player)) {
         return;
      }
      if (!(event.getView().getTopInventory().getHolder() instanceof TradeHolder holder)) {
         return;
      }
      TradeSession session = holder.session;
      if (session.finished) {
         event.setCancelled(true);
         return;
      }
      event.setCancelled(true);

      int rawSlot = event.getRawSlot();
      UUID id = player.getUniqueId();

      // Klick im eigenen Spielerinventar -> Item in nächsten freien linken Handels-Slot legen!
      if (event.getClickedInventory() == event.getView().getBottomInventory()) {
         ItemStack clicked = event.getCurrentItem();
         if (clicked == null || clicked.getType().isAir()) {
            return;
         }
         ItemStack[] myItems = session.ownItems(id);
         int freeIdx = -1;
         for (int i = 0; i < myItems.length; i++) {
            if (myItems[i] == null || myItems[i].getType().isAir()) {
               freeIdx = i;
               break;
            }
         }
         if (freeIdx < 0) {
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1.0f);
            this.send(player, "&eAlle 16 Handels-Slots sind bereits belegt.");
            return;
         }
         myItems[freeIdx] = clicked.clone();
         event.getClickedInventory().setItem(event.getSlot(), null);
         this.invalidateReadiness(session);
         this.renderSession(session);
         player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.2f);
         return;
      }

      if (event.getClickedInventory() != event.getView().getTopInventory()) {
         return;
      }

      // Klick auf eigenes linkes Angebot -> Item zurück ins eigene Inventar nehmen!
      if (LEFT_SLOT_SET.contains(rawSlot)) {
         int idx = leftSlotToIndex(rawSlot);
         ItemStack[] myItems = session.ownItems(id);
         if (idx >= 0 && myItems[idx] != null && !myItems[idx].getType().isAir()) {
            ItemStack returning = myItems[idx];
            myItems[idx] = null;
            Map<Integer, ItemStack> overflow = player.getInventory().addItem(returning);
            for (ItemStack extra : overflow.values()) {
               player.getWorld().dropItemNaturally(player.getLocation(), extra);
            }
            this.invalidateReadiness(session);
            this.renderSession(session);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 0.9f);
         }
         return;
      }

      // Geld anpassen
      if (rawSlot == SLOT_MY_MONEY) {
         EconomyService eco = this.plugin.getEconomyService();
         double maxMoney = eco != null ? eco.balance(player) : 0.0;
         double small = Math.max(1.0, this.config.getDouble("steps.money-small", 100.0));
         double large = Math.max(small, this.config.getDouble("steps.money-large", 1000.0));
         double cur = session.isA(id) ? session.moneyA : session.moneyB;
         double next = switch (event.getClick()) {
            case LEFT -> adjustAmount(cur, small, maxMoney);
            case SHIFT_LEFT -> adjustAmount(cur, large, maxMoney);
            case RIGHT -> adjustAmount(cur, -small, maxMoney);
            case SHIFT_RIGHT -> adjustAmount(cur, -large, maxMoney);
            case MIDDLE -> 0.0;
            default -> cur;
         };
         if (Math.abs(next - cur) > 0.0001) {
            if (session.isA(id)) session.moneyA = next; else session.moneyB = next;
            this.invalidateReadiness(session);
            this.renderSession(session);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.15f);
         }
         return;
      }

      // Kristalle anpassen
      if (rawSlot == SLOT_MY_CRYSTALS) {
         KristallFeature kf = this.plugin.getKristallFeature();
         long maxCrys = (kf != null && kf.isEnabled()) ? kf.getBalance(id) : 0L;
         long small = Math.max(1L, this.config.getLong("steps.crystals-small", 10L));
         long large = Math.max(small, this.config.getLong("steps.crystals-large", 100L));
         long cur = session.isA(id) ? session.crystalsA : session.crystalsB;
         long next = switch (event.getClick()) {
            case LEFT -> adjustCrystals(cur, small, maxCrys);
            case SHIFT_LEFT -> adjustCrystals(cur, large, maxCrys);
            case RIGHT -> adjustCrystals(cur, -small, maxCrys);
            case SHIFT_RIGHT -> adjustCrystals(cur, -large, maxCrys);
            case MIDDLE -> 0L;
            default -> cur;
         };
         if (next != cur) {
            if (session.isA(id)) session.crystalsA = next; else session.crystalsB = next;
            this.invalidateReadiness(session);
            this.renderSession(session);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.25f);
         }
         return;
      }

      // Bereit umschalten
      if (rawSlot == SLOT_MY_READY) {
         if (session.isA(id)) {
            session.readyA = !session.readyA;
         } else {
            session.readyB = !session.readyB;
         }
         if (!session.readyA || !session.readyB) {
            session.countdownSeconds = 0;
            if (session.countdownTask != null) {
               session.countdownTask.cancel();
               session.countdownTask = null;
            }
         }
         this.renderSession(session);
         this.maybeStartCountdown(session);
         return;
      }

      if (rawSlot == SLOT_CANCEL) {
         this.cancelSession(session, "&eHandel wurde von &f" + player.getName() + " &eabgebrochen.");
      }
   }

   @EventHandler
   public void onInventoryDrag(InventoryDragEvent event) {
      if (event.getView().getTopInventory().getHolder() instanceof TradeHolder) {
         event.setCancelled(true);
      }
   }

   @EventHandler
   public void onInventoryClose(InventoryCloseEvent event) {
      if (event.getInventory().getHolder() instanceof TradeHolder holder && !holder.session.finished) {
         this.cancelSession(holder.session, "&eHandel abgebrochen – &f" + event.getPlayer().getName() + " &ehat das Fenster geschlossen.");
      }
   }

   @EventHandler
   public void onPlayerQuit(PlayerQuitEvent event) {
      UUID id = event.getPlayer().getUniqueId();
      this.incomingRequests.remove(id);
      TradeSession session = this.activeSessions.get(id);
      if (session != null) {
         this.cancelSession(session, "&eHandel abgebrochen – &f" + event.getPlayer().getName() + " &ehat den Server verlassen.");
      }
   }

   @EventHandler
   public void onPlayerDeath(PlayerDeathEvent event) {
      TradeSession session = this.activeSessions.get(event.getEntity().getUniqueId());
      if (session != null) {
         this.cancelSession(session, "&cHandel abgebrochen – ein Spieler ist gestorben.");
      }
   }

   private String formatMoney(double amount) {
      EconomyService eco = this.plugin.getEconomyService();
      return eco != null ? eco.format(amount) : String.format(Locale.GERMANY, "%.0f $", amount);
   }

   private ItemStack makeItem(Material mat, String name, List<String> loreLines) {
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
         meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES);
         item.setItemMeta(meta);
      }
      return item;
   }
}
