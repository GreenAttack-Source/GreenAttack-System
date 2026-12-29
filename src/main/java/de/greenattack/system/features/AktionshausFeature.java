package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.features.ah.AhClaimMenu;
import de.greenattack.system.features.ah.AhEco;
import de.greenattack.system.features.ah.AhMarket;
import de.greenattack.system.features.ah.AhMenu;
import de.greenattack.system.features.ah.AhMenus;
import de.greenattack.system.features.ah.AhMsg;
import de.greenattack.system.features.ah.AhOrderMenus;
import de.greenattack.system.features.ah.AhStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

/**
 * Auktionshaus (/ah, /aktionshaus, /auktionshaus) und Orders (/order, /orders, /bestellung),
 * GreenAttack-System Auktionshaus- und Order-Modul, direkt an die GreenAttack-System-Economy angebunden.
 */
public final class AktionshausFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   private final AhStore store;
   private final AhEco eco;
   private final AhMarket market;
   private BukkitTask sweepTask;
   private BukkitTask saveTask;

   public AktionshausFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "aktionshaus");
      if (ConfigDefaults.merge(plugin, this.config, "features/aktionshaus/config.yml")) {
         this.save();
      }
      this.store = new AhStore(plugin, this.featureFile("markt-daten.yml"));
      this.store.load();
      if (this.store.migrateLegacyStorage(this.config)) {
         this.save();
         this.store.saveNow();
      }
      this.eco = new AhEco(plugin);
      this.market = new AhMarket(plugin, this.store, this.eco, () -> this.config);

      Bukkit.getPluginManager().registerEvents(this, plugin);
      this.startTasks();
      plugin.getLogger().info(
         "Auktionshaus & Orders bereit: " + this.store.auctions.size() + " Angebote, " + this.store.orders.size() + " Orders."
      );
   }

   private void startTasks() {
      this.stopTasks();
      if (!this.isEnabled() || !this.plugin.isEnabled()) {
         return;
      }
      this.sweepTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this.market::sweep, 20L * 10L, 20L * 30L);
      this.saveTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this.store::flushIfDirty, 20L * 5L, 20L * 5L);
   }

   private void stopTasks() {
      if (this.sweepTask != null) {
         this.sweepTask.cancel();
         this.sweepTask = null;
      }
      if (this.saveTask != null) {
         this.saveTask.cancel();
         this.saveTask = null;
      }
   }

   public boolean hasUnlimitedListings(Player player) {
      return this.market != null && this.market.hasUnlimitedListings(player);
   }

   public int getMaxListings(Player player) {
      return (this.market == null || player == null) ? 0 : this.market.maxListings(player);
   }

   public void reloadFeature() {
      this.reload();
      if (ConfigDefaults.merge(this.plugin, this.config, "features/aktionshaus/config.yml")) {
         this.save();
      }
      if (!this.isEnabled()) {
         this.stopTasks();
         this.closeAllMenus();
         this.store.saveNow();
      } else {
         this.startTasks();
      }
   }

   public void shutdownFeature() {
      this.stopTasks();
      this.closeAllMenus();
      this.store.saveNow();
   }

   private void closeAllMenus() {
      for (Player p : Bukkit.getOnlinePlayers()) {
         if (p.getOpenInventory().getTopInventory().getHolder() instanceof AhMenu) {
            p.closeInventory();
         }
      }
   }

   private boolean hasAdminPermission(CommandSender sender) {
      String perm = this.config.getString("permissions.admin", "system.aktionshaus.admin");
      return this.hasFeaturePermission(sender, perm) || sender.hasPermission("greenattack.markt.admin");
   }

   public boolean canPlayerUse(CommandSender sender) {
      if (sender == null) {
         return false;
      }
      String perm = this.config.getString("permissions.use", "system.aktionshaus.use");
      if (this.plugin.isPermissionExplicitlyDenied(sender, perm)) {
         return false;
      }
      if (!this.config.getBoolean("require-permission", false)) {
         return true;
      }
      return this.hasFeaturePermission(sender, perm) || sender.hasPermission("greenattack.markt.use") || this.hasAdminPermission(sender);
   }

   private boolean hasUsePermission(Player player) {
      return this.canPlayerUse(player);
   }

   // ------------------------------------------------------------------ Commands (/ah & /order)

   @Override
   public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
      if (!this.isEnabled()) {
         AhMsg.send(this.plugin, sender, "<red>Das Auktionshaus ist derzeit deaktiviert.");
         return true;
      }
      String sub = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
      boolean orders = cmd.getName().equalsIgnoreCase("order");
      if (sub.equals("reload") && this.hasAdminPermission(sender)) {
         this.reloadFeature();
         AhMsg.send(this.plugin, sender, "<green>Auktionshaus & Orders wurden neu geladen.");
         return true;
      }
      if (!(sender instanceof Player p)) {
         sender.sendMessage("Nur Spieler können das benutzen.");
         return true;
      }
      if (!this.hasUsePermission(p)) {
         AhMsg.send(this.plugin, p, "<red>Das darfst du nicht.");
         return true;
      }
      switch (sub) {
         case "" -> {
            if (orders) {
               new AhOrderMenus.Browse(this.market, null).open(p);
            } else {
               new AhMenus.Browse(this.market, null).open(p);
            }
         }
         case "search", "suche" -> {
            String q = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim();
            if (q.isEmpty()) {
               AhMsg.send(this.plugin, p, "<red>Benutzung: /" + label + " search \\<Text>");
            } else if (orders) {
               new AhOrderMenus.Browse(this.market, q).open(p);
            } else {
               new AhMenus.Browse(this.market, q).open(p);
            }
         }
         case "mine", "my", "meine" -> {
            if (orders) {
               new AhOrderMenus.Mine(this.market).open(p);
            } else {
               new AhMenus.Mine(this.market).open(p);
            }
         }
         case "claim", "abholen" -> new AhClaimMenu(this.market, null).open(p);
         case "help", "?", "hilfe" -> this.help(p, orders);
         case "sell", "verkaufen" -> {
            if (orders) {
               this.help(p, true);
               return true;
            }
            this.sell(p, args);
         }
         case "create", "new", "erstellen" -> {
            if (!orders) {
               this.help(p, false);
               return true;
            }
            this.create(p, args);
         }
         case "order", "orders" -> new AhOrderMenus.Browse(this.market, null).open(p);
         default -> this.help(p, orders);
      }
      return true;
   }

   private void sell(Player p, String[] args) {
      double price = AhMsg.parseMoney(args.length > 1 ? args[1] : "");
      if (price <= 0.0) {
         AhMsg.send(this.plugin, p, "<red>Benutzung: /ah sell \\<Preis>  <gray>(das Item in deiner Hand, der ganze Stapel, zum Gesamtpreis)");
         return;
      }
      ItemStack hand = p.getInventory().getItemInMainHand();
      String what = hand.getType().isAir() ? "" : hand.getAmount() + "x " + AhMsg.nice(hand.getType());
      String err = this.market.list(p, price);
      if (err != null) {
         AhMsg.send(this.plugin, p, "<red>" + err);
         return;
      }
      AhMsg.send(
         this.plugin,
         p,
         "<green>" + what + " für <white>" + this.eco.fmt(price) + " <green>eingestellt. Läuft "
            + this.config.getLong("auction.duration-hours", 48L) + " Stunden. Gebühr beim Verkauf: "
            + this.config.getDouble("auction.fee-percent", 5.0) + " %."
      );
   }

   private void create(Player p, String[] args) {
      if (args.length < 4) {
         AhMsg.send(this.plugin, p, "<red>Benutzung: /order create \\<Item|hand> \\<Menge> \\<Stückpreis>");
         return;
      }
      Material mat = args[1].equalsIgnoreCase("hand")
         ? p.getInventory().getItemInMainHand().getType()
         : Material.matchMaterial(args[1]);
      if (mat == null || mat.isAir()) {
         AhMsg.send(this.plugin, p, "<red>Unbekanntes Item. Benutze die Item-ID (zum Beispiel sugar_cane) oder halte das Item und schreib 'hand'.");
         return;
      }
      int amount;
      try {
         amount = Integer.parseInt(args[2].replace(",", "").replace(".", ""));
      } catch (NumberFormatException ex) {
         AhMsg.send(this.plugin, p, "<red>Die Menge muss eine ganze Zahl sein.");
         return;
      }
      double price = AhMsg.parseMoney(args[3]);
      if (price <= 0.0) {
         AhMsg.send(this.plugin, p, "<red>Der Preis muss eine Zahl wie 4,5 sein (Preis für EIN Item).");
         return;
      }
      String err = this.market.createOrder(p, mat, amount, price);
      if (err != null) {
         AhMsg.send(this.plugin, p, "<red>" + err);
         return;
      }
      AhMsg.send(
         this.plugin,
         p,
         "<green>Order erstellt: <white>" + amount + "x " + AhMsg.nice(mat) + " <green>für <white>" + this.eco.fmt(price)
            + " <green>pro Stück. <gray>" + this.eco.fmt(price * amount) + " sind reserviert. Andere Spieler können jetzt liefern."
      );
   }

   private void help(Player p, boolean orders) {
      if (orders) {
         AhMsg.send(this.plugin, p, "<gold>Orders");
         AhMsg.send(this.plugin, p, "<yellow>/order <gray>- alle Orders, anklicken zum Liefern");
         AhMsg.send(this.plugin, p, "<yellow>/order create \\<Item|hand> \\<Menge> \\<Stückpreis> <gray>- Items suchen (Geld wird reserviert)");
         AhMsg.send(this.plugin, p, "<yellow>/order mine <gray>- deine Orders, Abbrechen gibt Geld zurück");
         AhMsg.send(this.plugin, p, "<yellow>/order claim <gray>- gelieferte Items abholen");
         AhMsg.send(this.plugin, p, "<yellow>/order search \\<Text>");
      } else {
         AhMsg.send(this.plugin, p, "<gold>Auktionshaus");
         AhMsg.send(this.plugin, p, "<yellow>/ah <gray>- stöbern und kaufen");
         AhMsg.send(this.plugin, p, "<yellow>/ah sell \\<Preis> <gray>- Item in der Hand verkaufen (Preis für den ganzen Stapel)");
         AhMsg.send(this.plugin, p, "<yellow>/ah mine <gray>- deine Angebote");
         AhMsg.send(this.plugin, p, "<yellow>/ah claim <gray>- abgelaufene Items und Käufe ohne Platz abholen");
         AhMsg.send(this.plugin, p, "<yellow>/ah search \\<Text>");
      }
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      List<String> out = new ArrayList<>();
      boolean orders = cmd.getName().equalsIgnoreCase("order");
      if (args.length == 1) {
         out.addAll(orders ? List.of("create", "mine", "claim", "search", "help") : List.of("sell", "mine", "claim", "search", "help"));
         if (this.hasAdminPermission(sender)) {
            out.add("reload");
         }
      } else if (args.length == 2 && orders && (args[0].equalsIgnoreCase("create") || args[0].equalsIgnoreCase("new"))) {
         out.add("hand");
         String prefix = args[1].toLowerCase(Locale.ROOT);
         for (Material m : Material.values()) {
            if (m.isItem() && !m.isAir() && !m.name().startsWith("LEGACY_") && m.name().toLowerCase(Locale.ROOT).startsWith(prefix)) {
               out.add(m.name().toLowerCase(Locale.ROOT));
            }
            if (out.size() > 60) {
               break;
            }
         }
      }
      String prefix = args.length > 0 ? args[args.length - 1].toLowerCase(Locale.ROOT) : "";
      out.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(prefix));
      return out;
   }

   // ------------------------------------------------------------------ GUI & Join Listeners

   @EventHandler(priority = EventPriority.HIGH)
   public void onInventoryClick(InventoryClickEvent e) {
      if (!(e.getView().getTopInventory().getHolder() instanceof AhMenu menu)) {
         return;
      }
      e.setCancelled(true);
      if (!(e.getWhoClicked() instanceof Player p)) {
         return;
      }
      if (!this.isEnabled()) {
         p.closeInventory();
         return;
      }
      if (e.getClickedInventory() != e.getView().getTopInventory()) {
         return;
      }
      menu.click(p, e.getSlot(), e.getClick());
   }

   @EventHandler(priority = EventPriority.HIGH)
   public void onInventoryDrag(InventoryDragEvent e) {
      if (e.getView().getTopInventory().getHolder() instanceof AhMenu) {
         e.setCancelled(true);
      }
   }

   @EventHandler
   public void onPlayerJoin(PlayerJoinEvent e) {
      if (!this.isEnabled()) {
         return;
      }
      Player p = e.getPlayer();
      java.util.UUID id = p.getUniqueId();
      String currentName = p.getName();
      if (this.store != null && currentName != null && !currentName.isBlank()) {
         boolean changed = false;
         for (AhStore.Auction a : this.store.auctions.values()) {
            if (id.equals(a.seller) && !currentName.equals(a.sellerName)) {
               a.sellerName = currentName;
               changed = true;
            }
         }
         for (AhStore.Order o : this.store.orders.values()) {
            if (id.equals(o.buyer) && !currentName.equals(o.buyerName)) {
               o.buyerName = currentName;
               changed = true;
            }
         }
         if (changed) {
            this.store.markDirty();
         }
      }
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (this.isEnabled() && p.isOnline()) {
            AhClaimMenu.notifyWaiting(this.market, p, "/ah claim");
         }
      }, 60L);
   }
}
