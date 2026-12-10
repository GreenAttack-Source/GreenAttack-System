package de.greenattack.system.features.ah;

import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/** Alles, was auf einen Spieler wartet: gelieferte Order-Items, abgelaufene Angebote, Käufe ohne Inventarplatz. */
public final class AhClaimMenu extends AhMenu {
   private final AhMenu back;
   /** Der Auswerf-Knopf wurde einmal geklickt und wartet auf den zweiten Klick. */
   private boolean armed;

   public AhClaimMenu(AhMarket market, AhMenu back) {
      super(market, 6, "<dark_green>Abholfach");
      this.back = back;
   }

   @Override
   public void render(Player p) {
      this.inv.clear();
      List<ItemStack> list = this.market.claims(p.getUniqueId());
      for (int i = 0; i < 45 && i < list.size(); i++) {
         this.inv.setItem(i, withLore(list.get(i), "", "<yellow>Klicken zum Nehmen"));
      }
      for (int i = 45; i < 54; i++) {
         this.inv.setItem(i, pane());
      }
      this.inv.setItem(45, AhMsg.item(Material.ARROW, "<yellow>Zurück"));
      this.inv.setItem(49, AhMsg.item(Material.HOPPER, "<green>Alles nehmen, was passt", "<gray>" + list.size() + " Stapel warten"));
      if (!list.isEmpty()) {
         this.inv.setItem(
            47,
            this.armed
               ? AhMsg.item(
                  Material.TNT,
                  "<red><bold>Nochmal klicken: " + list.size() + " Stapel auswerfen",
                  "<gray>Stell dich dahin, wo du sie haben willst,",
                  "<gray>sie fliegen vor dir heraus."
               )
               : AhMsg.item(
                  Material.DROPPER,
                  "<gold>Alles vor dir auswerfen",
                  "<gray>Wenn dein Inventar zu voll ist:",
                  "<gray>alle Stapel werden vor dich geworfen.",
                  "<gray>60 Sekunden lang kannst nur du sie aufheben,",
                  "<gray>nach 5 Minuten verschwinden sie.",
                  "",
                  "<yellow>Klicken, dann zum Bestätigen nochmal"
               )
         );
      }
      if (list.size() > 45) {
         this.inv.setItem(53, AhMsg.item(Material.PAPER, "<gray>+" + (list.size() - 45) + " weitere", "<gray>Nimm welche, um den Rest zu sehen"));
      }
   }

   @Override
   public void click(Player p, int slot, ClickType type) {
      List<ItemStack> list = this.market.store.claims.get(p.getUniqueId());
      if (slot == 45) {
         this.clickSound(p);
         if (this.back != null) {
            this.back.open(p);
         } else {
            p.closeInventory();
         }
         return;
      }
      if (list == null || list.isEmpty()) {
         return;
      }
      if (slot == 47) {
         if (!this.armed) {
            this.armed = true;
            this.clickSound(p);
            this.render(p);
         } else {
            p.closeInventory();
            this.dropAll(p);
         }
         return;
      }
      this.armed = false;
      if (slot == 49) {
         boolean any = false;
         Iterator<ItemStack> iter = list.iterator();
         while (iter.hasNext()) {
            ItemStack it = iter.next();
            var left = p.getInventory().addItem(it.clone());
            if (left.isEmpty()) {
               iter.remove();
               any = true;
            } else {
               int rest = left.values().iterator().next().getAmount();
               if (rest < it.getAmount()) {
                  any = true;
               }
               it.setAmount(rest);
            }
         }
         if (list.isEmpty()) {
            this.market.store.claims.remove(p.getUniqueId());
         }
         if (!any) {
            this.error(p, "Dein Inventar ist voll.");
         } else {
            p.playSound(p.getLocation(), Sound.ENTITY_ITEM_PICKUP, 1f, 1.2f);
         }
         this.market.store.markDirty();
         this.render(p);
         return;
      }
      if (slot >= 45 || slot >= list.size()) {
         return;
      }
      ItemStack it = list.get(slot);
      var left = p.getInventory().addItem(it.clone());
      if (left.isEmpty()) {
         list.remove(slot);
         if (list.isEmpty()) {
            this.market.store.claims.remove(p.getUniqueId());
         }
         p.playSound(p.getLocation(), Sound.ENTITY_ITEM_PICKUP, 1f, 1.2f);
      } else {
         int rest = left.values().iterator().next().getAmount();
         if (rest == it.getAmount()) {
            this.error(p, "Dein Inventar ist voll.");
         } else {
            it.setAmount(rest);
         }
      }
      this.market.store.markDirty();
      this.render(p);
   }

   /**
    * Wirft alle wartenden Stapel gestaffelt vor den Spieler (8 pro Tick), mit 60 Sekunden Owner-Schutz.
    */
   private void dropAll(Player p) {
      UUID id = p.getUniqueId();
      List<ItemStack> list = this.market.store.claims.get(id);
      if (list == null || list.isEmpty()) {
         return;
      }
      AhMsg.send(this.plugin, p, "<yellow>" + list.size() + " Stapel werden vor dir ausgeworfen. 60 Sekunden lang kannst nur du sie aufheben.");
      Bukkit.getScheduler().runTaskTimer(this.plugin, task -> {
         Player online = Bukkit.getPlayer(id);
         List<ItemStack> rest = this.market.store.claims.get(id);
         if (online == null || !online.isOnline() || rest == null || rest.isEmpty()) {
            task.cancel();
            if (rest != null && rest.isEmpty()) {
               this.market.store.claims.remove(id);
            }
            this.market.store.markDirty();
            return;
         }
         Vector dir = online.getLocation().getDirection().setY(0);
         if (dir.lengthSquared() < 1.0E-4) {
            dir = new Vector(0, 0, 1);
         }
         dir.normalize();
         for (int n = 0; n < 8 && !rest.isEmpty(); n++) {
            ItemStack stack = rest.remove(0);
            Location at = online.getEyeLocation().add(dir.clone().multiply(0.6)).subtract(0, 0.3, 0);
            Item drop = online.getWorld().dropItem(at, stack);
            drop.setVelocity(dir.clone().multiply(0.3).setY(0.1));
            drop.setPickupDelay(30);
            drop.setThrower(id);
            drop.setOwner(id);
            Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
               if (drop.isValid()) {
                  drop.setOwner(null);
               }
            }, 1200L);
         }
         this.market.store.markDirty();
      }, 1L, 1L);
   }

   /** Erinnert den Spieler im Chat an wartende Items im Abholfach. */
   public static void notifyWaiting(AhMarket market, Player p, String command) {
      int n = market.claims(p.getUniqueId()).size();
      if (n > 0) {
         AhMsg.send(market.plugin, p, "<yellow>" + n + " Stapel warten in deinem Abholfach: <white>" + command);
      }
   }
}
