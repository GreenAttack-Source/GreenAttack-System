package de.greenattack.system.features.ah;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

/** Die Menüs des Auktionshauses: Stöbern, Kauf bestätigen, Meine Angebote. */
public final class AhMenus {
   private AhMenus() {
   }

   public enum Sort {
      NEWEST("Neueste zuerst"),
      PRICE_LOW("Preis: aufsteigend"),
      PRICE_HIGH("Preis: absteigend"),
      ENDING("Endet bald");

      public final String label;

      Sort(String label) {
         this.label = label;
      }

      public Sort next() {
         return values()[(this.ordinal() + 1) % values().length];
      }
   }

   public enum Cat {
      ALL("Alles", Material.NETHER_STAR),
      TOOLS("Werkzeuge und Waffen", Material.DIAMOND_SWORD),
      ARMOR("Rüstung", Material.DIAMOND_CHESTPLATE),
      BLOCKS("Blöcke", Material.GRASS_BLOCK),
      FOOD("Essen", Material.COOKED_BEEF),
      OTHER("Sonstiges", Material.ENDER_PEARL);

      public final String label;
      public final Material icon;

      Cat(String label, Material icon) {
         this.label = label;
         this.icon = icon;
      }

      public Cat next() {
         return values()[(this.ordinal() + 1) % values().length];
      }

      public boolean test(ItemStack it) {
         if (it == null) {
            return false;
         }
         String n = it.getType().name();
         boolean tools = n.endsWith("_SWORD") || n.endsWith("_AXE") || n.endsWith("_PICKAXE") || n.endsWith("_SHOVEL") || n.endsWith("_HOE")
            || n.equals("BOW") || n.equals("CROSSBOW") || n.equals("TRIDENT") || n.equals("MACE") || n.equals("FISHING_ROD") || n.equals("SHEARS");
         boolean armor = n.endsWith("_HELMET") || n.endsWith("_CHESTPLATE") || n.endsWith("_LEGGINGS") || n.endsWith("_BOOTS")
            || n.equals("ELYTRA") || n.equals("SHIELD") || n.equals("TURTLE_HELMET");
         return switch (this) {
            case ALL -> true;
            case TOOLS -> tools;
            case ARMOR -> armor;
            case BLOCKS -> it.getType().isBlock() && !tools && !armor;
            case FOOD -> it.getType().isEdible();
            case OTHER -> !tools && !armor && !it.getType().isBlock() && !it.getType().isEdible();
         };
      }
   }

   // ---- Stöbern -------------------------------------------------------------------------------------------------------

   public static final class Browse extends AhMenu {
      int page;
      Sort sort = Sort.NEWEST;
      Cat cat = Cat.ALL;
      final String query;
      private final long[] shown = new long[45];

      public Browse(AhMarket market, String query) {
         super(market, 6, "<dark_green>Auktionshaus" + (query == null || query.isBlank() ? "" : " <gray>- " + AhMsg.esc(query)));
         this.query = query == null || query.isBlank() ? null : query;
      }

      private List<AhStore.Auction> filtered() {
         List<AhStore.Auction> list = new ArrayList<>();
         for (AhStore.Auction a : this.market.store.auctions.values()) {
            if (this.cat.test(a.item) && AhMarket.matches(this.query, a.item)) {
               list.add(a);
            }
         }
         Comparator<AhStore.Auction> c = switch (this.sort) {
            case NEWEST -> Comparator.comparingLong((AhStore.Auction a) -> a.created).reversed();
            case PRICE_LOW -> Comparator.comparingDouble((AhStore.Auction a) -> a.price / Math.max(1, a.item.getAmount()));
            case PRICE_HIGH -> Comparator.comparingDouble((AhStore.Auction a) -> a.price / Math.max(1, a.item.getAmount())).reversed();
            case ENDING -> Comparator.comparingLong((AhStore.Auction a) -> a.expires);
         };
         list.sort(c);
         return list;
      }

      @Override
      public void render(Player p) {
         this.inv.clear();
         List<AhStore.Auction> list = this.filtered();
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
            AhStore.Auction a = list.get(idx);
            this.shown[i] = a.id;
            boolean own = a.seller.equals(p.getUniqueId());
            this.inv.setItem(
               i,
               withLore(
                  a.item,
                  "",
                  "<gray>Preis: <green>" + this.market.eco.fmt(a.price)
                     + (a.item.getAmount() > 1 ? " <dark_gray>(" + this.market.eco.fmt(a.price / a.item.getAmount()) + " pro Stück)" : ""),
                  "<gray>Verkäufer: <yellow>" + AhMsg.esc(a.sellerName),
                  "<gray>Endet in: <white>" + AhMsg.duration(a.expires - now),
                  "",
                  own ? "<aqua>Dein Angebot - zurückziehen unter 'Meine Angebote'" : "<yellow>Klicken zum Kaufen",
                  admin && !own ? "<red>Shift-Rechtsklick: Als Admin entfernen" : null
               )
            );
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
         this.inv.setItem(47, AhMsg.item(this.cat.icon, "<gold>Kategorie", "<gray>Jetzt: <white>" + this.cat.label, "<yellow>Klicken zum Ändern"));
         this.inv.setItem(
            48,
            AhMsg.item(
               Material.OAK_SIGN,
               "<gold>Suche",
               this.query == null ? "<gray>Benutze <white>/ah search \\<Text>" : "<gray>Gesucht: <white>" + AhMsg.esc(this.query),
               this.query == null ? "" : "<yellow>Klicken zum Zurücksetzen"
            )
         );
         this.inv.setItem(
            49,
            AhMsg.item(
               Material.GOLD_INGOT,
               "<gold>Dein Konto",
               "<gray>Geld: <green>" + this.market.eco.fmt(this.market.eco.balance(p.getUniqueId())),
               "<gray>Deine Angebote: <white>" + this.market.listings(p.getUniqueId()) + "/"
                  + (this.market.hasUnlimitedListings(p) ? "∞" : Integer.toString(this.market.maxListings(p))),
               "",
               "<gray>Item in der Hand verkaufen:",
               "<white>/ah sell \\<Preis>"
            )
         );
         this.inv.setItem(50, AhMsg.item(Material.CHEST, "<aqua>Meine Angebote", "<gray>Zurückziehen und Items zurückholen"));
         int claims = this.market.claims(p.getUniqueId()).size();
         this.inv.setItem(51, AhMsg.item(Material.ENDER_CHEST, "<light_purple>Abholfach", claims == 0 ? "<gray>Nichts da" : "<yellow>" + claims + " Stapel warten"));
         this.inv.setItem(52, AhMsg.item(Material.WRITABLE_BOOK, "<green>Orders", "<gray>Items, die Spieler suchen"));
      }

      @Override
      public void click(Player p, int slot, ClickType type) {
         if (slot < 45) {
            long id = this.shown[slot];
            AhStore.Auction a = id == 0L ? null : this.market.store.auctions.get(id);
            if (a == null) {
               return;
            }
            if (type == ClickType.SHIFT_RIGHT && this.isAdmin(p) && !a.seller.equals(p.getUniqueId())) {
               String err = this.market.cancelAuction(p.getUniqueId(), true, id);
               if (err != null) {
                  this.error(p, err);
               } else {
                  AhMsg.send(this.plugin, p, "<yellow>Angebot #" + id + " von " + AhMsg.esc(a.sellerName) + " wurde entfernt und zurückgegeben.");
               }
               this.render(p);
               return;
            }
            if (a.seller.equals(p.getUniqueId())) {
               this.error(p, "Das ist dein eigenes Angebot. Zurückziehen geht unter 'Meine Angebote'.");
               return;
            }
            this.clickSound(p);
            new Confirm(this.market, this, id).open(p);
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
               this.cat = this.cat.next();
               this.page = 0;
               this.render(p);
            }
            case 48 -> {
               if (this.query != null) {
                  new Browse(this.market, null).open(p);
               }
            }
            case 50 -> new Mine(this.market).open(p);
            case 51 -> new AhClaimMenu(this.market, this).open(p);
            case 52 -> new AhOrderMenus.Browse(this.market, null).open(p);
            default -> {
            }
         }
      }
   }

   // ---- Kauf bestätigen --------------------------------------------------------------------------------------------

   public static final class Confirm extends AhMenu {
      private final Browse back;
      private final long id;

      public Confirm(AhMarket market, Browse back, long id) {
         super(market, 3, "<dark_green>Kauf bestätigen");
         this.back = back;
         this.id = id;
      }

      @Override
      public void render(Player p) {
         this.inv.clear();
         for (int i = 0; i < 27; i++) {
            this.inv.setItem(i, pane());
         }
         AhStore.Auction a = this.market.store.auctions.get(this.id);
         if (a == null) {
            this.inv.setItem(13, AhMsg.item(Material.BARRIER, "<red>Nicht mehr verfügbar"));
            this.inv.setItem(15, AhMsg.item(Material.ARROW, "<yellow>Zurück"));
            return;
         }
         this.inv.setItem(
            13,
            withLore(a.item, "", "<gray>Preis: <green>" + this.market.eco.fmt(a.price), "<gray>Verkäufer: <yellow>" + AhMsg.esc(a.sellerName))
         );
         this.inv.setItem(
            11,
            AhMsg.item(
               Material.LIME_CONCRETE,
               "<green><bold>Für " + this.market.eco.fmt(a.price) + " kaufen",
               "<gray>Dein Geld: <white>" + this.market.eco.fmt(this.market.eco.balance(p.getUniqueId()))
            )
         );
         this.inv.setItem(15, AhMsg.item(Material.RED_CONCRETE, "<red><bold>Abbrechen"));
      }

      @Override
      public void click(Player p, int slot, ClickType type) {
         if (slot == 11 && this.market.store.auctions.containsKey(this.id)) {
            String err = this.market.buy(p, this.id);
            if (err != null) {
               this.error(p, err);
            } else {
               p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.2f);
               AhMsg.send(this.plugin, p, "<green>Gekauft!");
            }
            this.back.open(p);
         } else if (slot == 15 || slot == 11) {
            this.clickSound(p);
            this.back.open(p);
         }
      }
   }

   // ---- Meine Angebote ---------------------------------------------------------------------------------------------------

   public static final class Mine extends AhMenu {
      private final long[] shown = new long[45];

      public Mine(AhMarket market) {
         super(market, 6, "<dark_green>Meine Angebote");
      }

      @Override
      public void render(Player p) {
         this.inv.clear();
         long now = System.currentTimeMillis();
         List<AhStore.Auction> list = this.market.auctionsOf(p.getUniqueId());
         for (int i = 0; i < 45; i++) {
            this.shown[i] = 0L;
            if (i >= list.size()) {
               continue;
            }
            AhStore.Auction a = list.get(i);
            this.shown[i] = a.id;
            this.inv.setItem(
               i,
               withLore(
                  a.item,
                  "",
                  "<gray>Preis: <green>" + this.market.eco.fmt(a.price),
                  "<gray>Endet in: <white>" + AhMsg.duration(a.expires - now),
                  "",
                  "<yellow>Klicken zum Zurückziehen"
               )
            );
         }
         for (int i = 45; i < 54; i++) {
            this.inv.setItem(i, pane());
         }
         this.inv.setItem(45, AhMsg.item(Material.ARROW, "<yellow>Zurück"));
         this.inv.setItem(49, AhMsg.item(Material.BOOK, "<gold>Deine Angebote",
            "<gray>" + list.size() + "/" + (this.market.hasUnlimitedListings(p) ? "∞" : Integer.toString(this.market.maxListings(p)))));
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
         String err = this.market.cancelAuction(p.getUniqueId(), false, this.shown[slot]);
         if (err != null) {
            this.error(p, err);
         } else {
            AhMsg.send(this.plugin, p, "<green>Angebot zurückgezogen. Das Item ist wieder bei dir (oder im Abholfach).");
         }
         this.render(p);
      }
   }
}
