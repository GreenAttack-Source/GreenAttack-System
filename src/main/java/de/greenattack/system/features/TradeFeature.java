package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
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
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MenuType;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.view.AnvilView;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

/**
 * Sicherer Split-Screen-Spielerhandel (/trade, /handeln) für Items & Geld (ohne Kristalle):
 * - Jeder Spieler sieht sein eigenes Angebot links (16 Slots) und den Partner rechts (16 Slots, Live-Spiegelung)
 * - Freie Geldeingabe über ein Amboss-GUI mit komplett leerer Eingabezeile (wie /pay: 500, 1k, 2.5m, 1b, 0)
 * - Unterstützt Items vs. Items, Geld vs. Items, Geld vs. Geld sowie kombinierte Angebote (Items + Geld)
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
   private static final int SLOT_SORT = 37;
   private static final int SLOT_MY_READY = 45;
   private static final int SLOT_CANCEL = 46;
   private static final int SLOT_PARTNER_MONEY = 44;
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

      TradeHolder holderFor(UUID id) {
         return this.isA(id) ? this.holderA : this.holderB;
      }
   }

   private final NamespacedKey anvilDummyKey;
   private final File claimsFile;
   private final Map<UUID, PendingRequest> incomingRequests = new ConcurrentHashMap<>();
   private final Map<UUID, TradeSession> activeSessions = new HashMap<>();
   private final Map<UUID, List<ItemStack>> pendingClaims = new ConcurrentHashMap<>();
   private final Map<UUID, Inventory> moneyAnvils = new ConcurrentHashMap<>();
   private final Set<UUID> switchingToAnvil = ConcurrentHashMap.newKeySet();
   private final Set<UUID> returningFromAnvil = ConcurrentHashMap.newKeySet();
   private final Set<UUID> tradeDisabledPlayers = ConcurrentHashMap.newKeySet();

   public TradeFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "trade");
      this.anvilDummyKey = new NamespacedKey(plugin, "trade_anvil_dummy");
      this.claimsFile = this.featureFile("claims.yml");
      if (ConfigDefaults.merge(plugin, this.config, "features/trade/config.yml")) {
         this.save();
      }
      this.loadClaimsFromYaml();
      Bukkit.getPluginManager().registerEvents(this, plugin);
   }

   public void reloadFeature() {
      this.reload();
      if (ConfigDefaults.merge(this.plugin, this.config, "features/trade/config.yml")) {
         this.save();
      }
      this.loadClaimsFromYaml();
      if (!this.isEnabled()) {
         this.cancelAllSessions("&cHandelssystem wurde deaktiviert.");
      }
   }

   public void shutdownFeature() {
      this.cancelAllSessions("&cHandel durch Server-Neustart abgebrochen – alle Items wurden zurückgegeben.");
      this.saveClaimsToYaml();
   }

   public static int leftSlotToIndex(int rawSlot) {
      for (int i = 0; i < LEFT_SLOTS.length; i++) {
         if (LEFT_SLOTS[i] == rawSlot) {
            return i;
         }
      }
      return -1;
   }

   /** Berechnet die exakte Anzahl, die bei einem Rechtsklick auf einen Stapel (ohne Cursor-Item) aufgenommen wird (Hälfte aufgerundet). */
   public static int computeHalfPickup(int stackAmount) {
      return stackAmount <= 0 ? 0 : (stackAmount + 1) / 2;
   }

   /** Prüft, ob ein Drag-Event ausschließlich im eigenen unteren Inventar stattfindet und daher nativ erlaubt werden darf. */
   public static boolean isBottomOnlyDrag(Set<Integer> rawSlots, int topInventorySize) {
      if (rawSlots == null || rawSlots.isEmpty()) {
         return false;
      }
      for (int slot : rawSlots) {
         if (slot < topInventorySize) {
            return false;
         }
      }
      return true;
   }

   public static double adjustAmount(double current, double delta, double maxAllowed) {
      double next = current + delta;
      if (!Double.isFinite(next) || next < 0.0) {
         return 0.0;
      }
      return Math.min(Math.max(0.0, maxAllowed), Math.floor(next * 100.0) / 100.0);
   }

   /**
    * Parst eine Geldeingabe wie bei /pay (z. B. "0", "500", "1250.5", "1k", "2.5m", "1b", "1t").
    * Gibt Double.NaN bei ungültiger oder negativer Eingabe zurück.
    */
   public static double parseMoneyInput(String raw) {
      if (raw == null) {
         return Double.NaN;
      }
      String cleaned = raw.trim();
      while (!cleaned.isEmpty() && (cleaned.endsWith("$") || cleaned.endsWith("€") || Character.isWhitespace(cleaned.charAt(cleaned.length() - 1)))) {
         cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
      }
      if (cleaned.isEmpty() || cleaned.length() > 20) {
         return Double.NaN;
      }
      try {
         BigDecimal parsed;
         char last = Character.toLowerCase(cleaned.charAt(cleaned.length() - 1));
         if (last == 't') {
            String base = cleaned.substring(0, cleaned.length() - 1).trim();
            parsed = CompactAmountParser.parse(base).multiply(BigDecimal.valueOf(1_000_000_000_000L));
         } else {
            parsed = CompactAmountParser.parse(cleaned);
         }
         double val = parsed.doubleValue();
         if (!Double.isFinite(val) || val < 0.0) {
            return Double.NaN;
         }
         return Math.floor(val * 100.0) / 100.0;
      } catch (Exception ex) {
         return Double.NaN;
      }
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
         this.send(player, "&7Verwendung: &f/trade <Spieler> &8| &f/trade accept &8| &f/trade deny &8| &f/trade claim &8| &f/trade toggle");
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
      if (sub.equals("claim") || sub.equals("abholen") || sub.equals("collect") || sub.equals("items")) {
         this.handleClaim(player);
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
      String receivedTemplate = this.config.getString("messages.request-received", "&e%player% &amöchte mit dir handeln.");
      this.send(target, receivedTemplate.replace("%player%", sender.getName()));
      LegacyComponentSerializer section = LegacyComponentSerializer.legacySection();
      Component prefixComponent = section.deserialize(this.prefix());
      Component acceptButton = section.deserialize(color(this.config.getString("buttons.accept", "&a[Annehmen]")))
         .clickEvent(ClickEvent.runCommand("/trade accept " + sender.getName()))
         .hoverEvent(HoverEvent.showText(LEGACY.deserialize("&aKlicke zum Annehmen")));
      Component separator = section.deserialize(color(this.config.getString("button-separator", " &7| ")));
      Component denyButton = section.deserialize(color(this.config.getString("buttons.deny", "&c[Ablehnen]")))
         .clickEvent(ClickEvent.runCommand("/trade deny"))
         .hoverEvent(HoverEvent.showText(LEGACY.deserialize("&cKlicke zum Ablehnen")));
      target.sendMessage(prefixComponent.append(acceptButton).append(separator).append(denyButton));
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
      List<String> list = new ArrayList<>(List.of("accept", "deny", "claim", "toggle"));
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

      this.renderSide(session, session.holderA.inventory, a, session.playerB, nameB,
         session.itemsA, session.itemsB, session.moneyA, session.moneyB,
         session.readyA, session.readyB);
      this.renderSide(session, session.holderB.inventory, b, session.playerA, nameA,
         session.itemsB, session.itemsA, session.moneyB, session.moneyA,
         session.readyB, session.readyA);
   }

   private void renderSide(
      TradeSession session,
      Inventory inv,
      Player viewer,
      UUID partnerId,
      String partnerName,
      ItemStack[] myItems,
      ItemStack[] partnerItems,
      double myMoney,
      double partnerMoney,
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
      for (int s : new int[]{38, 39, 41, 42, 43, 47, 48, 50, 51, 52}) {
         inv.setItem(s, dark.clone());
      }

      inv.setItem(SLOT_SORT, this.makeItem(
         Material.HOPPER,
         "&b&l⇅ Sortieren & Stapeln",
         List.of(
            "&8────────────────────────",
            "&a▸ Linksklick: &fDeine Handels-Slots sortieren",
            "&b▸ Rechtsklick: &fDein Inventar sortieren",
            "",
            "&7Steuerung für einzelne Items:",
            "&f• Rechtsklick: &71 Item ablegen / Stapel halbieren",
            "&f• Shift + Rechtsklick: &71 Item direkt rein/raus",
            "&f• Shift + Linksklick: &7Ganzen Stapel rein/raus",
            "&8────────────────────────"
         )
      ));

      EconomyService eco = this.plugin.getEconomyService();
      double viewerBalance = (viewer != null && eco != null) ? eco.balance(viewer) : 0.0;
      boolean partnerTypingMoney = this.moneyAnvils.containsKey(partnerId);

      inv.setItem(SLOT_MY_MONEY, this.makeItem(
         Material.GOLD_INGOT,
         "&6&lDein Geld: &e" + this.formatMoney(myMoney),
         List.of(
            "&8────────────────────────",
            "&7Dein Guthaben: &f" + this.formatMoney(viewerBalance),
            "&7Aktuelles Gebot: &e" + this.formatMoney(myMoney),
            "",
            "&a▸ Linksklick: &fBetrag eingeben",
            "&8  (z. B. 500, 1k, 2.5m oder 0)",
            "&c▸ Rechtsklick: &7Auf 0 setzen",
            "&8────────────────────────"
         )
      ));

      inv.setItem(SLOT_MY_READY, this.makeItem(
         myReady ? Material.LIME_WOOL : Material.RED_WOOL,
         myReady ? "&a&l✔ BEREIT" : "&c&l✖ NICHT BEREIT",
         myReady
            ? List.of("&7Du hast den Handel bestätigt.", "&eKlicke zum Zurückziehen.")
            : List.of("&7Prüfe alle Items & dein Geldgebot.", "&aKlicke zum Bestätigen!")
      ));

      inv.setItem(SLOT_CANCEL, this.makeItem(
         Material.BARRIER,
         "&c&lHandel abbrechen",
         List.of("&7Gibt alle eingelegten Items sofort zurück.")
      ));

      List<String> partnerMoneyLore = new ArrayList<>();
      partnerMoneyLore.add("&8────────────────────────");
      partnerMoneyLore.add("&7Aktuelles Gebot: &e" + this.formatMoney(partnerMoney));
      if (partnerTypingMoney) {
         partnerMoneyLore.add("&e✎ Gibt gerade einen Geldbetrag ein...");
      }
      partnerMoneyLore.add("&8────────────────────────");

      inv.setItem(SLOT_PARTNER_MONEY, this.makeItem(
         Material.GOLD_NUGGET,
         "&6" + partnerName + " bietet Geld:",
         partnerMoneyLore
      ));

      inv.setItem(SLOT_PARTNER_READY, this.makeItem(
         partnerReady ? Material.LIME_WOOL : Material.RED_WOOL,
         partnerReady ? "&a&l✔ " + partnerName + " ist BEREIT" : "&c&l✖ " + partnerName + " wartet noch",
         List.of(session.countdownSeconds > 0
            ? "&eAbschluss in " + session.countdownSeconds + "s..."
            : (partnerTypingMoney ? "&e" + partnerName + " gibt gerade Geld ein..." : "&7Jede Änderung setzt Bereit zurück."))
      ));
   }

   // ------------------------------------------------------------------ Amboss-GUI für freie Geldeingabe

   private void openMoneyAnvil(Player player, TradeSession session) {
      this.returnCursorSafely(player);
      UUID id = player.getUniqueId();
      EconomyService eco = this.plugin.getEconomyService();
      double balance = eco != null ? eco.balance(player) : 0.0;

      this.invalidateReadiness(session);

      AnvilView view = MenuType.ANVIL.builder()
         .title(LEGACY.deserialize("&6✦ Geld anbieten &8(z. B. 1k)"))
         .checkReachable(false)
         .build(player);

      // Eingabezeile komplett leer halten (Component.empty() als Item-DisplayName in Slot 0)
      ItemStack blankInput = this.markAnvilDummy(this.makeEmptyNamedItem(
         Material.GOLD_INGOT,
         List.of(
            "&7Gib oben deinen Geldbetrag ein.",
            "&7Beispiele: &f500&7, &f1k&7, &f2.5m&7, &f0",
            "&7Dein Guthaben: &e" + this.formatMoney(balance)
         )
      ));
      view.setItem(0, blankInput);
      view.setRepairCost(0);

      this.switchingToAnvil.add(id);
      this.moneyAnvils.put(id, view.getTopInventory());
      try {
         player.openInventory(view);
      } finally {
         this.switchingToAnvil.remove(id);
      }
      this.renderSession(session);
   }

   private ItemStack markAnvilDummy(ItemStack item) {
      if (item == null) {
         return null;
      }
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.getPersistentDataContainer().set(this.anvilDummyKey, PersistentDataType.BYTE, (byte) 1);
         item.setItemMeta(meta);
      }
      return item;
   }

   private boolean isAnvilDummy(ItemStack item) {
      return item != null
         && item.hasItemMeta()
         && item.getItemMeta().getPersistentDataContainer().has(this.anvilDummyKey, PersistentDataType.BYTE);
   }

   private void clearAnvilSafely(Inventory anvil, Player player) {
      if (anvil != null) {
         for (int i = 0; i < anvil.getSize(); i++) {
            anvil.setItem(i, null);
         }
      }
      if (player != null) {
         this.purgeAnvilDummies(player);
         if (this.plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               if (player.isOnline()) {
                  this.purgeAnvilDummies(player);
               }
            });
         }
      }
   }

   private void purgeAnvilDummies(Player player) {
      if (this.isAnvilDummy(player.getItemOnCursor())) {
         player.setItemOnCursor(null);
      }
      PlayerInventory inv = player.getInventory();
      for (int i = 0; i < inv.getSize(); i++) {
         if (this.isAnvilDummy(inv.getItem(i))) {
            inv.setItem(i, null);
         }
      }
      if (this.isAnvilDummy(inv.getItemInOffHand())) {
         inv.setItemInOffHand(null);
      }
   }

   @EventHandler
   public void onMoneyAnvilPrepare(PrepareAnvilEvent event) {
      if (!(event.getView().getPlayer() instanceof Player player)) {
         return;
      }
      Inventory tracked = this.moneyAnvils.get(player.getUniqueId());
      if (tracked == null || event.getView().getTopInventory() != tracked) {
         return;
      }
      AnvilView view = event.getView();
      view.setRepairCost(0);
      String raw = view.getRenameText();
      if (raw == null || raw.isBlank()) {
         event.setResult(null);
         return;
      }

      EconomyService eco = this.plugin.getEconomyService();
      double balance = eco != null ? eco.balance(player) : 0.0;
      double parsed = parseMoneyInput(raw);
      if (Double.isNaN(parsed)) {
         event.setResult(this.markAnvilDummy(this.makeItem(
            Material.BARRIER,
            "&c&l✖ Ungültiger Betrag",
            List.of("&7Eingabe: &f" + raw.trim(), "&7Beispiele: &f500&7, &f1k&7, &f2.5m&7, &f0")
         )));
      } else if (parsed > balance) {
         event.setResult(this.markAnvilDummy(this.makeItem(
            Material.BARRIER,
            "&c&l✖ Nicht genug Geld!",
            List.of("&7Gewünscht: &c" + this.formatMoney(parsed), "&7Dein Guthaben: &e" + this.formatMoney(balance))
         )));
      } else {
         event.setResult(this.markAnvilDummy(this.makeItem(
            Material.EMERALD,
            "&a&l✔ Geld setzen: &e" + this.formatMoney(parsed),
            List.of(
               "&7Klicke zum Übernehmen in den Handel!",
               "&8(ESC = Zurück ohne Änderung)"
            )
         )));
      }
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
      if (this.moneyAnvils.containsKey(session.playerA) || this.moneyAnvils.containsKey(session.playerB)) {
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

      // Geld atomar transferieren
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

      session.finished = true;
      this.activeSessions.remove(session.playerA);
      this.activeSessions.remove(session.playerB);

      // Eventuell noch gehaltene Cursor-Items sicher zurücklegen
      this.returnCursorSafely(a);
      this.returnCursorSafely(b);

      // Items sicher übergeben (A bekommt itemsB, B bekommt itemsA)
      this.giveItemsSafely(a, session.itemsB);
      this.giveItemsSafely(b, session.itemsA);

      a.closeInventory();
      b.closeInventory();
      a.playSound(a.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.25f);
      b.playSound(b.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.25f);

      String moneySummaryA = this.buildMoneyReceipt(session.moneyA, session.moneyB);
      String moneySummaryB = this.buildMoneyReceipt(session.moneyB, session.moneyA);
      this.send(a, "&a&l✦ HANDEL ABGESCHLOSSEN! &7Erfolgreich mit &e" + b.getName() + " &7gehandelt." + moneySummaryA);
      this.send(b, "&a&l✦ HANDEL ABGESCHLOSSEN! &7Erfolgreich mit &e" + a.getName() + " &7gehandelt." + moneySummaryB);
   }

   private String buildMoneyReceipt(double paid, double received) {
      List<String> parts = new ArrayList<>();
      if (paid > 0.0) {
         parts.add("&c-" + this.formatMoney(paid));
      }
      if (received > 0.0) {
         parts.add("&a+" + this.formatMoney(received));
      }
      return parts.isEmpty() ? "" : " &8(" + String.join(" &8| ", parts) + "&8)";
   }

   private void cancelSession(TradeSession session, String notice) {
      if (session == null || session.finished) {
         return;
      }
      session.finished = true;
      this.invalidateReadiness(session);
      this.activeSessions.remove(session.playerA);
      this.activeSessions.remove(session.playerB);

      this.cleanupPlayerOnCancel(session.playerA, Bukkit.getPlayer(session.playerA), session.itemsA, notice);
      this.cleanupPlayerOnCancel(session.playerB, Bukkit.getPlayer(session.playerB), session.itemsB, notice);
   }

   private void cleanupPlayerOnCancel(UUID playerId, Player player, ItemStack[] returnItems, String notice) {
      this.switchingToAnvil.remove(playerId);
      this.returningFromAnvil.remove(playerId);
      if (player == null || !player.isOnline()) {
         this.storeAllInClaimBox(playerId, returnItems);
         this.moneyAnvils.remove(playerId);
         return;
      }
      Inventory trackedAnvil = this.moneyAnvils.remove(playerId);
      if (trackedAnvil != null) {
         this.clearAnvilSafely(trackedAnvil, player);
      }
      this.returnCursorSafely(player);
      this.giveItemsSafely(player, returnItems);

      Inventory top = player.getOpenInventory().getTopInventory();
      if (top.getHolder() instanceof TradeHolder || (trackedAnvil != null && top == trackedAnvil)) {
         player.closeInventory();
      }
      if (notice != null && !notice.isBlank()) {
         this.send(player, notice);
      }
      player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1.0f);
   }

   private void cancelAllSessions(String reason) {
      for (TradeSession session : new ArrayList<>(this.activeSessions.values())) {
         this.cancelSession(session, reason);
      }
      this.activeSessions.clear();
      this.moneyAnvils.clear();
      this.switchingToAnvil.clear();
      this.returningFromAnvil.clear();
      this.incomingRequests.clear();
   }

   private void giveItemsSafely(Player player, ItemStack[] items) {
      if (player == null || items == null) {
         return;
      }
      List<ItemStack> overflowItems = new ArrayList<>();
      for (int i = 0; i < items.length; i++) {
         ItemStack item = items[i];
         items[i] = null;
         if (item == null || item.getType().isAir()) {
            continue;
         }
         Map<Integer, ItemStack> overflow = player.getInventory().addItem(item);
         for (ItemStack extra : overflow.values()) {
            if (extra != null && !extra.getType().isAir()) {
               overflowItems.add(extra.clone());
            }
         }
      }
      if (!overflowItems.isEmpty()) {
         this.addToClaimBox(player.getUniqueId(), overflowItems);
         this.sendClaimNotice(player, overflowItems.size(), true);
      }
   }

   private void storeAllInClaimBox(UUID playerId, ItemStack[] items) {
      if (playerId == null || items == null) {
         return;
      }
      List<ItemStack> saved = new ArrayList<>();
      for (int i = 0; i < items.length; i++) {
         ItemStack item = items[i];
         items[i] = null;
         if (item != null && !item.getType().isAir()) {
            saved.add(item.clone());
         }
      }
      if (!saved.isEmpty()) {
         this.addToClaimBox(playerId, saved);
      }
   }

   private void addToClaimBox(UUID playerId, List<ItemStack> items) {
      if (playerId == null || items == null || items.isEmpty()) {
         return;
      }
      List<ItemStack> box = this.pendingClaims.computeIfAbsent(playerId, k -> new ArrayList<>());
      synchronized (box) {
         for (ItemStack item : items) {
            if (item != null && !item.getType().isAir()) {
               box.add(item.clone());
            }
         }
      }
      this.saveClaimsToYaml();
   }

   private void handleClaim(Player player) {
      UUID id = player.getUniqueId();
      List<ItemStack> box = this.pendingClaims.get(id);
      if (box == null) {
         this.send(player, "&7Du hast derzeit keine offenen Items im Trade-Abholfach.");
         return;
      }
      List<ItemStack> snapshot;
      synchronized (box) {
         if (box.isEmpty()) {
            this.pendingClaims.remove(id);
            this.send(player, "&7Du hast derzeit keine offenen Items im Trade-Abholfach.");
            return;
         }
         snapshot = new ArrayList<>(box);
         box.clear();
      }

      List<ItemStack> remaining = new ArrayList<>();
      int claimedStacks = 0;
      for (ItemStack stack : snapshot) {
         if (stack == null || stack.getType().isAir()) {
            continue;
         }
         Map<Integer, ItemStack> overflow = player.getInventory().addItem(stack.clone());
         if (overflow.isEmpty()) {
            claimedStacks++;
         } else {
            for (ItemStack left : overflow.values()) {
               if (left != null && !left.getType().isAir()) {
                  remaining.add(left.clone());
               }
            }
         }
      }

      if (remaining.isEmpty()) {
         this.pendingClaims.remove(id);
         this.saveClaimsToYaml();
         player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.9f, 1.2f);
         this.send(player, "&a&l✔ &aAlle &e" + claimedStacks + " Item-Stapel &aaus deinem Trade-Abholfach wurden ins Inventar gelegt!");
      } else {
         this.pendingClaims.put(id, remaining);
         this.saveClaimsToYaml();
         if (claimedStacks > 0) {
            player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.8f, 1.1f);
            this.send(player, "&e" + claimedStacks + " Item-Stapel abgeholt! &7Noch &f" + remaining.size()
               + " &7im Abholfach – mach Platz frei und nutze erneut &f/trade claim&7.");
         } else {
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.75f, 1.0f);
            this.send(player, "&cDein Inventar ist noch voll! &7Mach Platz frei und nutze &f/trade claim &8(&f"
               + remaining.size() + " Item-Stapel warten&8)&7.");
         }
      }
   }

   private void sendClaimNotice(Player player, int count, boolean fromFullInventory) {
      if (fromFullInventory) {
         this.send(player, "&eDein Inventar war voll! &f" + count + " Item-Stapel &7wurden sicher in deinem Abholfach gespeichert.");
      } else {
         this.send(player, "&eDu hast noch &f" + count + " Item-Stapel &eim Trade-Abholfach.");
      }
      LegacyComponentSerializer section = LegacyComponentSerializer.legacySection();
      Component prefixComponent = section.deserialize(this.prefix());
      Component claimButton = section.deserialize(color("&a[Items abholen]"))
         .clickEvent(ClickEvent.runCommand("/trade claim"))
         .hoverEvent(HoverEvent.showText(LEGACY.deserialize("&aKlicke um &f/trade claim &aauszuführen")));
      Component hint = section.deserialize(color(" &8(&f/trade claim&8)"));
      player.sendMessage(prefixComponent.append(claimButton).append(hint));
   }

   public int pendingClaimCount(UUID playerId) {
      List<ItemStack> box = playerId == null ? null : this.pendingClaims.get(playerId);
      if (box == null) {
         return 0;
      }
      synchronized (box) {
         return box.size();
      }
   }

   private void loadClaimsFromYaml() {
      this.pendingClaims.clear();
      if (!this.claimsFile.isFile()) {
         return;
      }
      YamlConfiguration yml = YamlConfiguration.loadConfiguration(this.claimsFile);
      ConfigurationSection sec = yml.getConfigurationSection("claims");
      if (sec == null) {
         return;
      }
      for (String rawUuid : sec.getKeys(false)) {
         try {
            UUID id = UUID.fromString(rawUuid);
            List<?> rawList = yml.getList("claims." + rawUuid);
            if (rawList == null || rawList.isEmpty()) {
               continue;
            }
            List<ItemStack> items = new ArrayList<>();
            for (Object entry : rawList) {
               if (entry instanceof ItemStack stack && !stack.getType().isAir()) {
                  items.add(stack.clone());
               }
            }
            if (!items.isEmpty()) {
               this.pendingClaims.put(id, items);
            }
         } catch (IllegalArgumentException ignored) {
         }
      }
   }

   private void saveClaimsToYaml() {
      YamlConfiguration yml = new YamlConfiguration();
      for (Map.Entry<UUID, List<ItemStack>> e : this.pendingClaims.entrySet()) {
         List<ItemStack> snapshot;
         synchronized (e.getValue()) {
            snapshot = new ArrayList<>(e.getValue());
         }
         if (!snapshot.isEmpty()) {
            yml.set("claims." + e.getKey(), snapshot);
         }
      }
      try {
         this.claimsFile.getParentFile().mkdirs();
         yml.save(this.claimsFile);
      } catch (IOException ex) {
         this.plugin.getLogger().warning("Konnte features/trade/claims.yml nicht speichern: " + ex.getMessage());
      }
   }

   // ------------------------------------------------------------------ Inventory & Lifecycle Events

   @EventHandler
   public void onInventoryClick(InventoryClickEvent event) {
      if (!(event.getWhoClicked() instanceof Player player)) {
         return;
      }
      UUID id = player.getUniqueId();
      Inventory top = event.getView().getTopInventory();

      // 1. Klick im Geldeingabe-Amboss-GUI
      Inventory trackedAnvil = this.moneyAnvils.get(id);
      if (trackedAnvil != null && top == trackedAnvil) {
         event.setCancelled(true);
         TradeSession session = this.activeSessions.get(id);
         if (session == null || session.finished) {
            this.moneyAnvils.remove(id, trackedAnvil);
            this.clearAnvilSafely(trackedAnvil, player);
            player.closeInventory();
            return;
         }
         if (event.getClickedInventory() == top && event.getRawSlot() == 2 && event.getView() instanceof AnvilView view) {
            String raw = view.getRenameText();
            double parsed = parseMoneyInput(raw);
            if (Double.isNaN(parsed)) {
               player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.75f, 1.0f);
               this.send(player, "&cUngültiger Betrag! &7Beispiele: &f500&7, &f1k&7, &f2.5m&7, &f0");
               return;
            }
            EconomyService eco = this.plugin.getEconomyService();
            double balance = eco != null ? eco.balance(player) : 0.0;
            if (parsed > balance) {
               player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.75f, 1.0f);
               this.send(player, "&cDu hast nicht genug Geld! &7Dein Guthaben: &e" + this.formatMoney(balance));
               return;
            }

            this.returningFromAnvil.add(id);
            this.moneyAnvils.remove(id, trackedAnvil);
            this.clearAnvilSafely(trackedAnvil, player);
            try {
               if (session.isA(id)) {
                  session.moneyA = parsed;
               } else {
                  session.moneyB = parsed;
               }
               this.invalidateReadiness(session);
               this.renderSession(session);
               player.openInventory(session.holderFor(id).inventory);
               player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.75f, 1.25f);
            } finally {
               this.returningFromAnvil.remove(id);
            }
         }
         return;
      }

      // 2. Klick im Split-Screen-Handels-GUI
      if (!(top.getHolder() instanceof TradeHolder holder)) {
         return;
      }
      TradeSession session = holder.session;
      if (session.finished) {
         event.setCancelled(true);
         return;
      }

      int rawSlot = event.getRawSlot();
      ClickType click = event.getClick();

      // Doppelklick (COLLECT_TO_CURSOR) immer blockieren, damit keine Partner- oder GUI-Items eingesaugt werden
      if (click == ClickType.DOUBLE_CLICK) {
         event.setCancelled(true);
         return;
      }

      // Klick im eigenen unteren Spielerinventar:
      // - Shift+Linksklick: ganzer Stapel direkt in die Handels-Slots
      // - Shift+Rechtsklick: genau 1 Item (z. B. 1 Brot) direkt in die Handels-Slots
      // - Normale Klicks (Links/Rechts/Zahlen/Tausch): nativ erlaubt zum Teilen & Sortieren im eigenen Inventar!
      if (event.getClickedInventory() == event.getView().getBottomInventory()) {
         if (click == ClickType.SHIFT_LEFT || click == ClickType.SHIFT_RIGHT) {
            event.setCancelled(true);
            ItemStack clicked = event.getCurrentItem();
            if (clicked == null || clicked.getType().isAir()) {
               return;
            }
            int wantToMove = click == ClickType.SHIFT_RIGHT ? 1 : clicked.getAmount();
            ItemStack[] myItems = session.ownItems(id);
            int moved = this.addAmountToOfferSlots(myItems, clicked, wantToMove);
            if (moved <= 0) {
               player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1.0f);
               this.send(player, "&eAlle 16 Handels-Slots sind bereits belegt.");
               return;
            }
            int remaining = clicked.getAmount() - moved;
            event.getClickedInventory().setItem(event.getSlot(), remaining <= 0 ? null : withAmount(clicked, remaining));
            this.invalidateReadiness(session);
            this.renderSession(session);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.2f);
            return;
         }
         // Normales Aufnehmen, Halbieren, 1 Item ablegen & Umsortieren im eigenen Inventar nativ erlauben!
         return;
      }

      event.setCancelled(true);

      if (event.getClickedInventory() != top) {
         return;
      }

      // Klick auf einen der eigenen 16 linken Handels-Slots:
      // Unterstützt einzelnes Ablegen (Rechtsklick = 1 Item), Halbieren, Tauschen/Sortieren, Hotbar-Swap & Shift-Rückgabe!
      if (LEFT_SLOT_SET.contains(rawSlot)) {
         int idx = leftSlotToIndex(rawSlot);
         if (idx < 0) {
            return;
         }
         ItemStack[] myItems = session.ownItems(id);
         ItemStack slotItem = myItems[idx];
         if (slotItem != null && slotItem.getType().isAir()) {
            slotItem = null;
         }
         ItemStack cursor = player.getItemOnCursor();
         if (cursor != null && cursor.getType().isAir()) {
            cursor = null;
         }

         boolean changed = false;

         if (click == ClickType.SHIFT_LEFT) {
            if (slotItem != null) {
               myItems[idx] = null;
               this.returnSingleStackToInventory(player, slotItem);
               changed = true;
            }
         } else if (click == ClickType.SHIFT_RIGHT) {
            if (slotItem != null) {
               ItemStack one = withAmount(slotItem, 1);
               int remain = slotItem.getAmount() - 1;
               myItems[idx] = remain <= 0 ? null : withAmount(slotItem, remain);
               this.returnSingleStackToInventory(player, one);
               changed = true;
            }
         } else if (click == ClickType.NUMBER_KEY) {
            int hotbar = event.getHotbarButton();
            if (hotbar >= 0 && hotbar < 9) {
               ItemStack hotbarItem = player.getInventory().getItem(hotbar);
               if (hotbarItem != null && hotbarItem.getType().isAir()) {
                  hotbarItem = null;
               }
               if (slotItem != null || hotbarItem != null) {
                  myItems[idx] = hotbarItem == null ? null : hotbarItem.clone();
                  player.getInventory().setItem(hotbar, slotItem == null ? null : slotItem.clone());
                  changed = true;
               }
            }
         } else if (click == ClickType.LEFT) {
            if (cursor == null) {
               if (slotItem != null) {
                  player.setItemOnCursor(slotItem.clone());
                  myItems[idx] = null;
                  changed = true;
               }
            } else if (slotItem == null) {
               myItems[idx] = cursor.clone();
               player.setItemOnCursor(null);
               changed = true;
            } else if (slotItem.isSimilar(cursor)) {
               int space = slotItem.getMaxStackSize() - slotItem.getAmount();
               if (space > 0) {
                  int add = Math.min(space, cursor.getAmount());
                  slotItem.setAmount(slotItem.getAmount() + add);
                  int rem = cursor.getAmount() - add;
                  player.setItemOnCursor(rem <= 0 ? null : withAmount(cursor, rem));
                  changed = true;
               }
            } else {
               myItems[idx] = cursor.clone();
               player.setItemOnCursor(slotItem.clone());
               changed = true;
            }
         } else if (click == ClickType.RIGHT) {
            if (cursor == null) {
               if (slotItem != null) {
                  int take = computeHalfPickup(slotItem.getAmount());
                  int stay = slotItem.getAmount() - take;
                  player.setItemOnCursor(withAmount(slotItem, take));
                  myItems[idx] = stay <= 0 ? null : withAmount(slotItem, stay);
                  changed = true;
               }
            } else if (slotItem == null) {
               myItems[idx] = withAmount(cursor, 1);
               int rem = cursor.getAmount() - 1;
               player.setItemOnCursor(rem <= 0 ? null : withAmount(cursor, rem));
               changed = true;
            } else if (slotItem.isSimilar(cursor)) {
               if (slotItem.getAmount() < slotItem.getMaxStackSize()) {
                  slotItem.setAmount(slotItem.getAmount() + 1);
                  int rem = cursor.getAmount() - 1;
                  player.setItemOnCursor(rem <= 0 ? null : withAmount(cursor, rem));
                  changed = true;
               }
            } else {
               myItems[idx] = cursor.clone();
               player.setItemOnCursor(slotItem.clone());
               changed = true;
            }
         }

         if (changed) {
            this.invalidateReadiness(session);
            this.renderSession(session);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.55f, 1.1f);
         }
         return;
      }

      // Sortieren & Stapeln: Linksklick = Handels-Slots, Rechtsklick = Eigenes Inventar (Slots 9..35)
      if (rawSlot == SLOT_SORT) {
         this.returnCursorSafely(player);
         if (click == ClickType.RIGHT || click == ClickType.SHIFT_RIGHT) {
            PlayerInventory pInv = player.getInventory();
            ItemStack[] mainSlots = new ItemStack[27];
            for (int i = 0; i < 27; i++) {
               mainSlots[i] = pInv.getItem(i + 9);
            }
            boolean sorted = this.sortAndCompactSlots(mainSlots);
            if (sorted) {
               for (int i = 0; i < 27; i++) {
                  pInv.setItem(i + 9, mainSlots[i]);
               }
               player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.65f, 1.35f);
            } else {
               player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.5f, 0.95f);
            }
            return;
         }
         ItemStack[] myItems = session.ownItems(id);
         if (this.sortAndCompactSlots(myItems)) {
            this.invalidateReadiness(session);
            this.renderSession(session);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.65f, 1.35f);
         } else {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.5f, 0.95f);
         }
         return;
      }

      // Geld über Amboss-GUI frei eingeben (Rechts-/Mittelklick setzt direkt auf 0)
      if (rawSlot == SLOT_MY_MONEY) {
         this.returnCursorSafely(player);
         if (click == ClickType.RIGHT || click == ClickType.SHIFT_RIGHT || click == ClickType.MIDDLE) {
            double cur = session.isA(id) ? session.moneyA : session.moneyB;
            if (cur > 0.0) {
               if (session.isA(id)) session.moneyA = 0.0; else session.moneyB = 0.0;
               this.invalidateReadiness(session);
               this.renderSession(session);
               player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 0.9f);
            }
            return;
         }
         player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
         this.openMoneyAnvil(player, session);
         return;
      }

      // Bereit umschalten
      if (rawSlot == SLOT_MY_READY) {
         this.returnCursorSafely(player);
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
         this.returnCursorSafely(player);
         this.cancelSession(session, "&eHandel wurde von &f" + player.getName() + " &eabgebrochen.");
      }
   }

   @EventHandler
   public void onInventoryDrag(InventoryDragEvent event) {
      Inventory top = event.getView().getTopInventory();
      if (top.getHolder() instanceof TradeHolder holder) {
         if (holder.session.finished || !isBottomOnlyDrag(event.getRawSlots(), top.getSize())) {
            event.setCancelled(true);
         }
         return;
      }
      if (event.getWhoClicked() instanceof Player player && top == this.moneyAnvils.get(player.getUniqueId())) {
         event.setCancelled(true);
      }
   }

   private static ItemStack withAmount(ItemStack template, int amount) {
      ItemStack copy = template.clone();
      copy.setAmount(amount);
      return copy;
   }

   private int addAmountToOfferSlots(ItemStack[] slots, ItemStack source, int maxToMove) {
      if (slots == null || source == null || source.getType().isAir() || maxToMove <= 0) {
         return 0;
      }
      int remaining = Math.min(maxToMove, source.getAmount());
      int maxStack = Math.max(1, source.getMaxStackSize());

      // 1. Zuerst in passende bestehende Stapel auffüllen
      for (int i = 0; i < slots.length && remaining > 0; i++) {
         ItemStack existing = slots[i];
         if (existing != null && !existing.getType().isAir() && existing.isSimilar(source)) {
            int space = maxStack - existing.getAmount();
            if (space > 0) {
               int add = Math.min(space, remaining);
               existing.setAmount(existing.getAmount() + add);
               remaining -= add;
            }
         }
      }

      // 2. Danach leere Handels-Slots befüllen
      for (int i = 0; i < slots.length && remaining > 0; i++) {
         if (slots[i] == null || slots[i].getType().isAir()) {
            int place = Math.min(maxStack, remaining);
            slots[i] = withAmount(source, place);
            remaining -= place;
         }
      }

      return Math.min(maxToMove, source.getAmount()) - remaining;
   }

   private boolean sortAndCompactSlots(ItemStack[] slots) {
      if (slots == null || slots.length == 0) {
         return false;
      }
      ItemStack[] before = new ItemStack[slots.length];
      for (int i = 0; i < slots.length; i++) {
         before[i] = (slots[i] == null || slots[i].getType().isAir()) ? null : slots[i].clone();
      }

      List<ItemStack> compacted = new ArrayList<>();
      for (ItemStack item : before) {
         if (item == null || item.getType().isAir()) {
            continue;
         }
         int remaining = item.getAmount();
         int maxStack = Math.max(1, item.getMaxStackSize());
         for (ItemStack existing : compacted) {
            if (remaining <= 0) {
               break;
            }
            if (existing.isSimilar(item)) {
               int space = maxStack - existing.getAmount();
               if (space > 0) {
                  int add = Math.min(space, remaining);
                  existing.setAmount(existing.getAmount() + add);
                  remaining -= add;
               }
            }
         }
         while (remaining > 0) {
            int put = Math.min(maxStack, remaining);
            compacted.add(withAmount(item, put));
            remaining -= put;
         }
      }

      compacted.sort(Comparator
         .comparing((ItemStack is) -> is.getType().name())
         .thenComparing(this::sortDisplayKey, String.CASE_INSENSITIVE_ORDER)
         .thenComparing(Comparator.comparingInt(ItemStack::getAmount).reversed()));

      for (int i = 0; i < slots.length; i++) {
         slots[i] = i < compacted.size() ? compacted.get(i) : null;
      }

      for (int i = 0; i < slots.length; i++) {
         ItemStack a = before[i];
         ItemStack b = slots[i];
         if (a == null && b == null) {
            continue;
         }
         if (a == null || b == null || !a.equals(b)) {
            return true;
         }
      }
      return false;
   }

   private String sortDisplayKey(ItemStack item) {
      if (item == null || !item.hasItemMeta()) {
         return "";
      }
      ItemMeta meta = item.getItemMeta();
      if (meta == null || !meta.hasDisplayName()) {
         return "";
      }
      Component comp = meta.displayName();
      return comp == null ? "" : LEGACY.serialize(comp);
   }

   private void returnCursorSafely(Player player) {
      if (player == null) {
         return;
      }
      ItemStack cursor = player.getItemOnCursor();
      if (cursor == null || cursor.getType().isAir()) {
         return;
      }
      player.setItemOnCursor(null);
      if (this.isAnvilDummy(cursor)) {
         return;
      }
      this.returnSingleStackToInventory(player, cursor);
   }

   private void returnSingleStackToInventory(Player player, ItemStack stack) {
      if (player == null || stack == null || stack.getType().isAir()) {
         return;
      }
      Map<Integer, ItemStack> overflow = player.getInventory().addItem(stack);
      if (!overflow.isEmpty()) {
         List<ItemStack> extras = new ArrayList<>();
         for (ItemStack extra : overflow.values()) {
            if (extra != null && !extra.getType().isAir()) {
               extras.add(extra.clone());
            }
         }
         if (!extras.isEmpty()) {
            this.addToClaimBox(player.getUniqueId(), extras);
            this.sendClaimNotice(player, extras.size(), true);
         }
      }
   }

   @EventHandler
   public void onAnvilDummyDrop(PlayerDropItemEvent event) {
      if (this.isAnvilDummy(event.getItemDrop().getItemStack())) {
         event.getItemDrop().remove();
         event.setCancelled(true);
      }
   }

   @EventHandler
   public void onInventoryClose(InventoryCloseEvent event) {
      if (!(event.getPlayer() instanceof Player player)) {
         return;
      }
      UUID id = player.getUniqueId();

      // 1. Amboss-GUI wurde per ESC geschlossen -> sauber zurück ins Handels-GUI wechseln!
      Inventory trackedAnvil = this.moneyAnvils.get(id);
      if (trackedAnvil != null && event.getView().getTopInventory() == trackedAnvil) {
         this.moneyAnvils.remove(id, trackedAnvil);
         this.clearAnvilSafely(trackedAnvil, player);
         if (!this.returningFromAnvil.contains(id)) {
            TradeSession session = this.activeSessions.get(id);
            if (session != null && !session.finished && this.plugin.isEnabled()) {
               Bukkit.getScheduler().runTask(this.plugin, () -> {
                  if (player.isOnline() && !session.finished && this.activeSessions.get(id) == session) {
                     this.renderSession(session);
                     player.openInventory(session.holderFor(id).inventory);
                  }
               });
            }
         }
         return;
      }

      // 2. Handels-GUI wurde geschlossen (nicht während Wechsel ins Amboss-GUI) -> Handel abbrechen
      if (event.getInventory().getHolder() instanceof TradeHolder holder && !holder.session.finished) {
         if (this.switchingToAnvil.contains(id)) {
            return;
         }
         this.cancelSession(holder.session, "&eHandel abgebrochen – &f" + player.getName() + " &ehat das Fenster geschlossen.");
      }
   }

   @EventHandler
   public void onPlayerJoin(PlayerJoinEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player player = event.getPlayer();
      int count = this.pendingClaimCount(player.getUniqueId());
      if (count > 0 && this.plugin.isEnabled()) {
         Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
            if (player.isOnline()) {
               int current = this.pendingClaimCount(player.getUniqueId());
               if (current > 0) {
                  this.sendClaimNotice(player, current, false);
               }
            }
         }, 40L);
      }
   }

   @EventHandler
   public void onPlayerQuit(PlayerQuitEvent event) {
      UUID id = event.getPlayer().getUniqueId();
      this.incomingRequests.remove(id);
      Inventory trackedAnvil = this.moneyAnvils.remove(id);
      if (trackedAnvil != null) {
         this.clearAnvilSafely(trackedAnvil, event.getPlayer());
      }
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

   private ItemStack makeEmptyNamedItem(Material mat, List<String> loreLines) {
      ItemStack item = new ItemStack(mat == null || mat.isAir() ? Material.GOLD_INGOT : mat);
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.displayName(Component.empty());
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
