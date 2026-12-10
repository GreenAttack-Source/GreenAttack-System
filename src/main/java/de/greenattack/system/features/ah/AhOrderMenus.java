package de.greenattack.system.features.ah;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

/** Die Order-Menüs: alle offenen Orders (hier liefern) und die eigenen (hier abbrechen). */
public final class AhOrderMenus {
   private AhOrderMenus() {
   }

   public enum Sort {
      PRICE_HIGH("Preis: absteigend"),
      PRICE_LOW("Preis: aufsteigend"),
      NEWEST("Neueste zuerst"),
      BIGGEST("Größte zuerst");

      public final String label;

      Sort(String label) {
         this.label = label;
      }

      public Sort next() {
         return values()[(this.ordinal() + 1) % values().length];
      }
   }

   public static final class Browse extends AhMenu {
      int page;
      Sort sort = Sort.PRICE_HIGH;
      final String query;
      private final long[] shown = new long[45];

      public Browse(AhMarket market, String query) {
         super(market, 6, "<dark_green>Orders" + (query == null || query.isBlank() ? "" : " <gray>- " + AhMsg.esc(query)));
         this.query = query == null || query.isBlank() ? null : query;
      }

      private List<AhStore.Order> filtered() {
         List<AhStore.Order> list = new ArrayList<>();
         long now = System.currentTimeMillis();
         for (AhStore.Order o : this.market.store.orders.values()) {
            if (o.remaining() > 0 && o.expires > now && AhMarket.matches(this.query, new ItemStack(o.material))) {
               list.add(o);
            }
         }
         Comparator<AhStore.Order> c = switch (this.sort) {
            case PRICE_HIGH -> Comparator.comparingDouble((AhStore.Order o) -> o.price).reversed();
            case PRICE_LOW -> Comparator.comparingDouble((AhStore.Order o) -> o.price);
            case NEWEST -> Comparator.comparingLong((AhStore.Order o) -> o.created).reversed();
            case BIGGEST -> Comparator.comparingInt((AhStore.Order o) -> o.remaining()).reversed();
         };
         list.sort(c);
         return list;
      }

      @Override
      public void render(Player p) {
         this.inv.clear();
         List<AhStore.Order> list = this.filtered();
         int pages = Math.max(1, (list.size() + 44) / 45);
         this.page = Math.max(0, Math.min(this.page, pages - 1));
         long now = System.currentTimeMillis();
         boolean admin = this.isAdmin(p);
         for (int i = 0; i < 45; i++) {
            int idx = this.page * 45 + i;
            this.shown[i] = 0L;
            if (idx >= list.size()) {
               continue;
            }
            AhStore.Order o = list.get(idx);
            this.shown[i] = o.id;
            boolean own = o.buyer.equals(p.getUniqueId());
            int have = AhTake.count(p, o.material);
            int canGive = Math.min(have, o.remaining());
            List<String> lore = new ArrayList<>();
            lore.add("<gray>Gesucht: <white>" + o.remaining() + " <dark_gray>(" + o.filled + "/" + o.amount + " geliefert)");
            lore.add("<gray>Stückpreis: <green>" + this.market.eco.fmt(o.price));
            lore.add("<gray>Käufer: <yellow>" + AhMsg.esc(o.buyerName));
            lore.add("<gray>Endet in: <white>" + AhMsg.duration(o.expires - now));
            lore.add("");
            if (own) {
               lore.add("<aqua>Deine Order - abbrechen unter 'Meine Orders'");
            } else if (canGive > 0) {
               lore.add("<green>Du hast " + have + " - klicken: " + canGive + " liefern für <white>" + this.market.eco.fmt(o.price * canGive));
            } else {
               lore.add("<red>Du hast keine (Shulkerkisten zählen mit)");
            }
            if (admin && !own) {
               lore.add("<red>Shift-Rechtsklick: Als Admin abbrechen");
            }
            ItemStack icon = AhMsg.item(o.material, "<gold>" + AhMsg.nice(o.material), lore.toArray(String[]::new));
            icon.setAmount(Math.max(1, Math.min(64, o.remaining())));
            this.inv.setItem(i, icon);
         }
         for (int i = 45; i < 54; i++) {
            this.inv.setItem(i, pane());
         }
         if (this.page > 0) {
            this.inv.setItem(45, AhMsg.item(Material.ARROW, "<yellow>Vorherige Seite", "<gray>Seite " + this.page + " / " + pages));
         }
         if (this.page < pages - 1) {
            this.inv.setItem(53, AhMsg.item(Material.ARROW, "<yellow>Nächste Seite", "<gray>Seite " + (this.page + 2) + " / " + pages));
         }
         this.inv.setItem(46, AhMsg.item(Material.HOPPER, "<gold>Sortierung", "<gray>Jetzt: <white>" + this.sort.label, "<yellow>Klicken zum Ändern"));
         this.inv.setItem(
            47,
            AhMsg.item(
               Material.OAK_SIGN,
               "<gold>Suche",
               this.query == null ? "<gray>Benutze <white>/order search \\<Text>" : "<gray>Gesucht: <white>" + AhMsg.esc(this.query),
               this.query == null ? "" : "<yellow>Klicken zum Zurücksetzen"
            )
         );
         this.inv.setItem(
            48,
            AhMsg.item(
               Material.WRITABLE_BOOK,
               "<green>Order erstellen",
               "<gray>/order create \\<Item|hand> \\<Menge> \\<Stückpreis>",
               "<gray>Das Geld bleibt reserviert, bis geliefert wird",
               "<gray>oder du die Order abbrichst."
            )
         );
         this.inv.setItem(
            49,
            AhMsg.item(
               Material.GOLD_INGOT,
               "<gold>Dein Konto",
               "<gray>Geld: <green>" + this.market.eco.fmt(this.market.eco.balance(p.getUniqueId())),
               "<gray>Deine Orders: <white>" + this.market.ordersOf(p.getUniqueId()) + "/" + this.market.maxOrders(p)
            )
         );
         this.inv.setItem(50, AhMsg.item(Material.CHEST, "<aqua>Meine Orders", "<gray>Abbrechen und Geld zurückbekommen"));
         int claims = this.market.claims(p.getUniqueId()).size();
         this.inv.setItem(51, AhMsg.item(Material.ENDER_CHEST, "<light_purple>Abholfach", claims == 0 ? "<gray>Nichts da" : "<yellow>" + claims + " Stapel warten"));
         this.inv.setItem(52, AhMsg.item(Material.GOLD_BLOCK, "<green>Auktionshaus", "<gray>Items, die Spieler verkaufen"));
      }

      @Override
      public void click(Player p, int slot, ClickType type) {
         if (slot < 45) {
            long id = this.shown[slot];
            if (id == 0L) {
               return;
            }
            AhStore.Order o = this.market.store.orders.get(id);
            if (o != null && type == ClickType.SHIFT_RIGHT && this.isAdmin(p) && !o.buyer.equals(p.getUniqueId())) {
               String err = this.market.cancelOrder(p.getUniqueId(), true, id);
               if (err != null) {
                  this.error(p, err);
               } else {
                  AhMsg.send(this.plugin, p, "<yellow>Order #" + id + " von " + AhMsg.esc(o.buyerName) + " wurde abgebrochen und erstattet.");
               }
               this.render(p);
               return;
            }
            String err = this.market.deliver(p, id);
            if (err != null) {
               this.error(p, err);
            } else {
               p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.2f);
            }
            this.render(p);
            return;
         }
         this.clickSound(p);
         switch (slot) {
            case 45 -> {
               this.page--;
               this.render(p);
            }
            case 53 -> {
               this.page++;
               this.render(p);
            }
            case 46 -> {
               this.sort = this.sort.next();
               this.render(p);
            }
            case 47 -> {
               if (this.query != null) {
                  new Browse(this.market, null).open(p);
               }
            }
            case 50 -> new Mine(this.market).open(p);
            case 51 -> new AhClaimMenu(this.market, this).open(p);
            case 52 -> new AhMenus.Browse(this.market, null).open(p);
            default -> {
            }
         }
      }
   }

   public static final class Mine extends AhMenu {
      private final long[] shown = new long[45];

      public Mine(AhMarket market) {
         super(market, 6, "<dark_green>Meine Orders");
      }

      @Override
      public void render(Player p) {
         this.inv.clear();
         long now = System.currentTimeMillis();
         List<AhStore.Order> list = this.market.orderList(p.getUniqueId());
         for (int i = 0; i < 45; i++) {
            this.shown[i] = 0L;
            if (i >= list.size()) {
               continue;
            }
            AhStore.Order o = list.get(i);
            this.shown[i] = o.id;
            this.inv.setItem(
               i,
               AhMsg.item(
                  o.material,
                  "<gold>" + AhMsg.nice(o.material),
                  "<gray>Geliefert: <white>" + o.filled + "/" + o.amount,
                  "<gray>Stückpreis: <green>" + this.market.eco.fmt(o.price),
                  "<gray>Noch reserviert: <green>" + this.market.eco.fmt(o.price * o.remaining()),
                  "<gray>Endet in: <white>" + AhMsg.duration(o.expires - now),
                  "",
                  "<yellow>Klicken: abbrechen und Geld zurückbekommen",
                  "<gray>(Gelieferte Items bleiben im Abholfach)"
               )
            );
         }
         for (int i = 45; i < 54; i++) {
            this.inv.setItem(i, pane());
         }
         this.inv.setItem(45, AhMsg.item(Material.ARROW, "<yellow>Zurück"));
         this.inv.setItem(49, AhMsg.item(Material.BOOK, "<gold>Deine Orders", "<gray>" + list.size() + "/" + this.market.maxOrders(p)));
      }

      @Override
      public void click(Player p, int slot, ClickType type) {
         if (slot == 45) {
            this.clickSound(p);
            new Browse(this.market, null).open(p);
            return;
         }
         if (slot >= 45 || this.shown[slot] == 0L) {
            return;
         }
         String err = this.market.cancelOrder(p.getUniqueId(), false, this.shown[slot]);
         if (err != null) {
            this.error(p, err);
         } else {
            AhMsg.send(this.plugin, p, "<green>Order abgebrochen, das reservierte Geld ist wieder auf deinem Konto.");
         }
         this.render(p);
      }
   }
}
