package de.greenattack.system.features.ah;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/** Basis aller Kistenmenüs im Auktionshaus & Orders. */
public abstract class AhMenu implements InventoryHolder {
   protected final GreenAttackSystemPlugin plugin;
   protected final AhMarket market;
   protected final Inventory inv;

   protected AhMenu(AhMarket market, int rows, String title) {
      this.plugin = market.plugin;
      this.market = market;
      this.inv = Bukkit.createInventory(this, rows * 9, AhMsg.c(title));
   }

   @Override
   public Inventory getInventory() {
      return this.inv;
   }

   public abstract void render(Player p);

   public abstract void click(Player p, int slot, ClickType type);

   public void open(Player p) {
      this.render(p);
      p.openInventory(this.inv);
   }

   protected void clickSound(Player p) {
      p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.2f);
   }

   protected void error(Player p, String message) {
      AhMsg.send(this.plugin, p, "<red>" + message);
      p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
   }

   protected boolean isAdmin(Player p) {
      String perm = this.market.cfg().getString("permissions.admin", "system.aktionshaus.admin");
      return this.plugin.hasSystemPermission(p, perm) || p.hasPermission("greenattack.markt.admin");
   }

   protected static ItemStack pane() {
      return AhMsg.item(Material.BLACK_STAINED_GLASS_PANE, " ");
   }

   /** Kopie des Items mit zusätzlichen Beschreibungszeilen darunter. */
   protected static ItemStack withLore(ItemStack base, String... extra) {
      ItemStack it = base.clone();
      it.editMeta(meta -> {
         List<Component> lore = meta.lore() == null ? new ArrayList<>() : new ArrayList<>(meta.lore());
         for (String s : extra) {
            if (s != null) {
               lore.add(AhMsg.plain(s));
            }
         }
         meta.lore(lore);
      });
      return it;
   }
}
