package de.greenattack.system.features.ah;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Die Regeln für Auktionshaus, Orders (Kaufgesuche) und Abholfächer.
 * Alles läuft im Haupt-Thread, sodass kein Angebot und keine Order doppelt genutzt werden kann.
 */
public final class AhMarket {
   private static final String NO_ECO = "Gerade ist keine Wirtschaft verfügbar. Sag bitte einem Admin Bescheid.";

   public final GreenAttackSystemPlugin plugin;
   public final AhStore store;
   public final AhEco eco;
   private final Supplier<YamlConfiguration> configSupplier;

   public AhMarket(GreenAttackSystemPlugin plugin, AhStore store, AhEco eco, Supplier<YamlConfiguration> configSupplier) {
      this.plugin = plugin;
      this.store = store;
      this.eco = eco;
      this.configSupplier = configSupplier;
   }

   public YamlConfiguration cfg() {
      YamlConfiguration c = this.configSupplier.get();
      return c == null ? new YamlConfiguration() : c;
   }

   private boolean blacklisted(Material m, String path) {
      for (String s : this.cfg().getStringList(path)) {
         if (s != null && s.equalsIgnoreCase(m.name())) {
            return true;
         }
      }
      return false;
   }

   private static double round2(double v) {
      return AhEco.money(v).doubleValue();
   }

   // ---- Abholfächer -------------------------------------------------------------------------------------------------

   public void addClaim(UUID id, ItemStack item) {
      this.store.claims.computeIfAbsent(id, k -> new ArrayList<>()).add(item.clone());
      this.store.markDirty();
   }

   public List<ItemStack> claims(UUID id) {
      return this.store.claims.getOrDefault(id, List.of());
   }

   /** Ins Inventar, wenn der Spieler online ist und Platz hat, alles andere ins Abholfach. */
   public void give(UUID id, ItemStack item) {
      Player p = Bukkit.getPlayer(id);
      if (p == null) {
         this.addClaim(id, item);
         return;
      }
      for (ItemStack left : p.getInventory().addItem(item.clone()).values()) {
         this.addClaim(id, left);
      }
   }

   // ---- Auktionshaus -----------------------------------------------------------------------------------------------

   public int listings(UUID seller) {
      int n = 0;
      for (AhStore.Auction a : this.store.auctions.values()) {
         if (a.seller.equals(seller)) {
            n++;
         }
      }
      return n;
   }

   public boolean hasUnlimitedListings(Player p) {
      if (p == null) {
         return false;
      }
      int cfgMax = this.cfg().getInt("auction.max-listings", 10);
      return cfgMax <= 0
         || p.hasPermission("system.aktionshaus.listings.unlimited")
         || p.hasPermission("greenattack.markt.listings.unlimited");
   }

   /** system.aktionshaus.listings.<n> bzw. greenattack.markt.listings.<n> erhöhen das Limit (höchstes zählt) + Kristall-Shop-Upgrades. */
   public int maxListings(Player p) {
      if (this.hasUnlimitedListings(p)) {
         return Integer.MAX_VALUE;
      }
      int max = this.cfg().getInt("auction.max-listings", 10);
      for (int n = 100; n > max; n--) {
         if (p.hasPermission("system.aktionshaus.listings." + n) || p.hasPermission("greenattack.markt.listings." + n)) {
            max = n;
            break;
         }
      }
      de.greenattack.system.features.KristallShopFeature kshop = this.plugin.getKristallShopFeature();
      int extra = kshop != null ? kshop.getExtraAhSlots(p.getUniqueId()) : 0;
      return max + Math.max(0, extra);
   }

   /** system.aktionshaus.orders.<n> bzw. greenattack.markt.orders.<n> erhöhen das Limit (höchstes zählt). */
   public int maxOrders(Player p) {
      int max = this.cfg().getInt("order.max-orders", 5);
      for (int n = 100; n > max; n--) {
         if (p.hasPermission("system.aktionshaus.orders." + n) || p.hasPermission("greenattack.markt.orders." + n)) {
            return n;
         }
      }
      return max;
   }

   /** Gibt eine Fehlermeldung zurück oder null, wenn das Item eingestellt wurde. */
   public String list(Player p, double price) {
      ItemStack hand = p.getInventory().getItemInMainHand();
      if (hand == null || hand.getType().isAir()) {
         return "Halte das Item, das du verkaufen willst, in der Hand.";
      }
      if (this.blacklisted(hand.getType(), "auction.blacklist")) {
         return "Dieses Item kann nicht im Auktionshaus verkauft werden.";
      }
      double min = this.cfg().getDouble("auction.min-price", 1.0);
      double max = this.cfg().getDouble("auction.max-price", 1_000_000_000.0);
      price = round2(price);
      if (price < min) {
         return "Der Preis muss mindestens " + this.eco.fmt(min) + " sein.";
      }
      if (price > max) {
         return "Der Preis darf höchstens " + this.eco.fmt(max) + " sein.";
      }
      if (this.listings(p.getUniqueId()) >= this.maxListings(p)) {
         return "Du kannst höchstens " + this.maxListings(p) + " Angebote gleichzeitig haben.";
      }
      ItemStack copy = hand.clone();
      p.getInventory().setItemInMainHand(null);
      long now = System.currentTimeMillis();
      long id = this.store.newId();
      this.store.auctions.put(
         id,
         new AhStore.Auction(
            id,
            p.getUniqueId(),
            p.getName(),
            copy,
            price,
            now,
            now + this.cfg().getLong("auction.duration-hours", 48L) * 3_600_000L
         )
      );
      this.store.markDirty();
      return null;
   }

   public String buy(Player buyer, long id) {
      AhStore.Auction a = this.store.auctions.get(id);
      if (a == null) {
         return "Dieses Angebot gibt es nicht mehr.";
      }
      if (a.seller.equals(buyer.getUniqueId())) {
         return "Du kannst dein eigenes Angebot nicht kaufen. Zurückziehen geht unter 'Meine Angebote'.";
      }
      if (a.expires <= System.currentTimeMillis()) {
         return "Dieses Angebot ist abgelaufen.";
      }
      if (!this.eco.available()) {
         return NO_ECO;
      }
      BigDecimal price = AhEco.money(a.price);
      if (!this.eco.take(buyer.getUniqueId(), price)) {
         return "Du hast nicht genug Geld (du brauchst " + this.eco.fmt(price) + ").";
      }
      this.store.auctions.remove(id);
      BigDecimal fee = price
         .multiply(BigDecimal.valueOf(this.cfg().getDouble("auction.fee-percent", 5.0)))
         .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
      BigDecimal net = price.subtract(fee);
      this.eco.give(a.seller, net);
      this.give(buyer.getUniqueId(), a.item);
      this.store.markDirty();
      Player seller = Bukkit.getPlayer(a.seller);
      if (seller != null) {
         AhMsg.send(
            this.plugin,
            seller,
            "<yellow>" + AhMsg.esc(buyer.getName()) + "<green> hat " + a.item.getAmount() + "x " + AhMsg.nice(a.item.getType())
               + " für <white>" + this.eco.fmt(price) + " <green>gekauft <gray>(du bekommst " + this.eco.fmt(net) + ", Gebühr " + this.eco.fmt(fee) + ")"
         );
      }
      return null;
   }

   /** Der Besitzer (oder ein Admin) zieht ein Angebot zurück, das Item geht an den Besitzer. */
   public String cancelAuction(UUID actor, boolean admin, long id) {
      AhStore.Auction a = this.store.auctions.get(id);
      if (a == null) {
         return "Dieses Angebot gibt es nicht mehr.";
      }
      if (!a.seller.equals(actor) && !admin) {
         return "Das ist nicht dein Angebot.";
      }
      this.store.auctions.remove(id);
      this.give(a.seller, a.item);
      this.store.markDirty();
      return null;
   }

   public List<AhStore.Auction> auctionsOf(UUID seller) {
      List<AhStore.Auction> out = new ArrayList<>();
      for (AhStore.Auction a : this.store.auctions.values()) {
         if (a.seller.equals(seller)) {
            out.add(a);
         }
      }
      return out;
   }

   // ---- Orders ------------------------------------------------------------------------------------------------------

   public int ordersOf(UUID buyer) {
      int n = 0;
      for (AhStore.Order o : this.store.orders.values()) {
         if (o.buyer.equals(buyer)) {
            n++;
         }
      }
      return n;
   }

   public List<AhStore.Order> orderList(UUID buyer) {
      List<AhStore.Order> out = new ArrayList<>();
      for (AhStore.Order o : this.store.orders.values()) {
         if (o.buyer.equals(buyer)) {
            out.add(o);
         }
      }
      return out;
   }

   /** Das Geld für die gesamte Order wird sofort abgezogen und bis zur Lieferung oder zum Abbruch reserviert. */
   public String createOrder(Player p, Material mat, int amount, double price) {
      if (mat == null || !mat.isItem() || mat.isAir() || this.blacklisted(mat, "order.blacklist")) {
         return "Dieses Item kann nicht bestellt werden.";
      }
      int maxAmount = this.cfg().getInt("order.max-amount", 100000);
      if (amount < 1 || amount > maxAmount) {
         return "Die Menge muss zwischen 1 und " + maxAmount + " liegen.";
      }
      double min = this.cfg().getDouble("order.min-price", 0.01);
      double max = this.cfg().getDouble("order.max-price", 1_000_000.0);
      price = round2(price);
      if (price < min) {
         return "Der Stückpreis muss mindestens " + this.eco.fmt(min) + " sein.";
      }
      if (price > max) {
         return "Der Stückpreis darf höchstens " + this.eco.fmt(max) + " sein.";
      }
      if (this.ordersOf(p.getUniqueId()) >= this.maxOrders(p)) {
         return "Du kannst höchstens " + this.maxOrders(p) + " offene Orders haben.";
      }
      if (!this.eco.available()) {
         return NO_ECO;
      }
      BigDecimal total = AhEco.money(price).multiply(BigDecimal.valueOf(amount));
      if (!this.eco.take(p.getUniqueId(), total)) {
         return "Du hast nicht genug Geld (du brauchst " + this.eco.fmt(total) + ").";
      }
      long now = System.currentTimeMillis();
      long id = this.store.newId();
      this.store.orders.put(
         id,
         new AhStore.Order(
            id,
            p.getUniqueId(),
            p.getName(),
            mat,
            amount,
            0,
            price,
            now,
            now + this.cfg().getLong("order.duration-days", 7L) * 86_400_000L
         )
      );
      this.store.markDirty();
      return null;
   }

   /** Bricht eine Order ab und zahlt das noch reservierte Geld zurück. */
   public String cancelOrder(UUID actor, boolean admin, long id) {
      AhStore.Order o = this.store.orders.get(id);
      if (o == null) {
         return "Diese Order gibt es nicht mehr.";
      }
      if (!o.buyer.equals(actor) && !admin) {
         return "Das ist nicht deine Order.";
      }
      if (!this.eco.available()) {
         return NO_ECO;
      }
      this.store.orders.remove(id);
      this.eco.give(o.buyer, AhEco.money(o.price).multiply(BigDecimal.valueOf(o.remaining())));
      this.store.markDirty();
      return null;
   }

   /** Ein Spieler liefert Items aus Inventar und Shulkerkisten an eine Order. */
   public String deliver(Player p, long id) {
      AhStore.Order o = this.store.orders.get(id);
      if (o == null) {
         return "Diese Order gibt es nicht mehr.";
      }
      if (o.buyer.equals(p.getUniqueId())) {
         return "Du kannst nicht an deine eigene Order liefern.";
      }
      if (AhTake.count(p, o.material) <= 0) {
         return "Du hast kein unverändertes " + AhMsg.nice(o.material) + " (Items in Shulkerkisten zählen mit).";
      }
      if (!this.eco.available()) {
         return NO_ECO;
      }
      int taken = AhTake.take(p, o.material, o.remaining());
      if (taken <= 0) {
         return "Du hast kein unverändertes " + AhMsg.nice(o.material) + " (Items in Shulkerkisten zählen mit).";
      }
      BigDecimal net = this.applyFill(o, p.getUniqueId(), taken);
      AhMsg.send(
         this.plugin,
         p,
         "<green>Du hast " + taken + "x " + AhMsg.nice(o.material) + " geliefert und <white>" + this.eco.fmt(net) + " <green>bekommen."
      );
      return null;
   }

   private BigDecimal net(double unit, int qty) {
      BigDecimal gross = AhEco.money(unit).multiply(BigDecimal.valueOf(qty));
      BigDecimal fee = gross
         .multiply(BigDecimal.valueOf(this.cfg().getDouble("order.fee-percent", 0.0)))
         .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
      return gross.subtract(fee);
   }

   private BigDecimal applyFill(AhStore.Order o, UUID seller, int qty) {
      BigDecimal net = this.net(o.price, qty);
      o.filled += qty;
      this.eco.give(seller, net);
      for (ItemStack s : AhTake.stacks(o.material, qty)) {
         this.addClaim(o.buyer, s);
      }
      if (o.remaining() <= 0) {
         this.store.orders.remove(o.id);
      }
      this.store.markDirty();
      Player buyer = Bukkit.getPlayer(o.buyer);
      if (buyer != null) {
         String by = Bukkit.getOfflinePlayer(seller).getName();
         AhMsg.send(
            this.plugin,
            buyer,
            "<yellow>" + AhMsg.esc(by == null ? "Jemand" : by) + "<green> hat " + qty + "x " + AhMsg.nice(o.material)
               + " an deine Order geliefert (" + o.filled + "/" + o.amount + ")"
               + (o.remaining() <= 0 ? " <white>- vollständig!" : "")
               + " <gray>Abholen mit /order claim"
         );
      }
      return net;
   }

   // ---- Ablauf --------------------------------------------------------------------------------------------------------

   /** Abgelaufene Angebote kommen ins Abholfach, abgelaufene Orders zahlen das reservierte Geld zurück. */
   public void sweep() {
      long now = System.currentTimeMillis();
      boolean changed = false;
      for (AhStore.Auction a : new ArrayList<>(this.store.auctions.values())) {
         if (a.expires > now) {
            continue;
         }
         this.store.auctions.remove(a.id);
         this.addClaim(a.seller, a.item);
         changed = true;
         Player p = Bukkit.getPlayer(a.seller);
         if (p != null) {
            AhMsg.send(
               this.plugin,
               p,
               "<yellow>Dein Angebot " + a.item.getAmount() + "x " + AhMsg.nice(a.item.getType())
                  + " ist abgelaufen. Das Item liegt im Abholfach (/ah claim)."
            );
         }
      }
      for (AhStore.Order o : new ArrayList<>(this.store.orders.values())) {
         if (o.expires > now || !this.eco.available()) {
            continue;
         }
         this.store.orders.remove(o.id);
         BigDecimal back = AhEco.money(o.price).multiply(BigDecimal.valueOf(o.remaining()));
         this.eco.give(o.buyer, back);
         changed = true;
         Player p = Bukkit.getPlayer(o.buyer);
         if (p != null) {
            AhMsg.send(
               this.plugin,
               p,
               "<yellow>Deine Order für " + AhMsg.nice(o.material) + " ist abgelaufen. Du hast " + this.eco.fmt(back) + " zurückbekommen"
                  + (o.filled > 0 ? " (" + o.filled + " wurden geliefert, siehe /order claim)." : ".")
            );
         }
      }
      if (changed) {
         this.store.markDirty();
      }
   }

   // ---- Suche ---------------------------------------------------------------------------------------------------------

   public static boolean matches(String query, ItemStack item) {
      if (query == null || query.isBlank()) {
         return true;
      }
      if (item == null) {
         return false;
      }
      String q = query.toLowerCase(Locale.ROOT);
      if (item.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ').contains(q.replace('_', ' '))) {
         return true;
      }
      if (item.hasItemMeta() && item.getItemMeta().hasDisplayName() && item.getItemMeta().displayName() != null) {
         String name = PlainTextComponentSerializer.plainText().serialize(item.getItemMeta().displayName());
         return name.toLowerCase(Locale.ROOT).contains(q);
      }
      return false;
   }
}
