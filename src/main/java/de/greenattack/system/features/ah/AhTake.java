package de.greenattack.system.features.ah;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.block.ShulkerBox;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;

/**
 * Zählt und entnimmt unveränderte Items eines Materials aus dem Spielerinventar inklusive enthaltener Shulkerkisten.
 * Nur unveränderte Items zählen (kein eigener Name, keine Lore, keine Verzauberungen, kein Schaden).
 */
public final class AhTake {
   private AhTake() {
   }

   public static boolean plain(ItemStack it, Material mat) {
      return it != null && it.getType() == mat && !it.hasItemMeta();
   }

   private static ShulkerBox box(ItemStack it) {
      if (it == null || !it.getType().name().endsWith("SHULKER_BOX") || !(it.getItemMeta() instanceof BlockStateMeta bsm)) {
         return null;
      }
      return bsm.getBlockState() instanceof ShulkerBox sb ? sb : null;
   }

   public static int count(Player p, Material mat) {
      int n = 0;
      for (ItemStack it : p.getInventory().getStorageContents()) {
         if (plain(it, mat)) {
            n += it.getAmount();
         }
         ShulkerBox sb = box(it);
         if (sb != null) {
            for (ItemStack in : sb.getInventory().getContents()) {
               if (plain(in, mat)) {
                  n += in.getAmount();
               }
            }
         }
      }
      return n;
   }

   /** Entnimmt bis zu {@code max} Items und gibt die entnommene Anzahl zurück. */
   public static int take(Player p, Material mat, int max) {
      int removed = 0;
      Inventory inv = p.getInventory();
      for (int i = 0; i < 36 && removed < max; i++) {
         ItemStack it = inv.getItem(i);
         if (!plain(it, mat)) {
            continue;
         }
         int t = Math.min(it.getAmount(), max - removed);
         removed += t;
         if (t >= it.getAmount()) {
            inv.setItem(i, null);
         } else {
            it.setAmount(it.getAmount() - t);
         }
      }
      for (int i = 0; i < 36 && removed < max; i++) {
         ItemStack it = inv.getItem(i);
         ShulkerBox sb = box(it);
         if (sb == null) {
            continue;
         }
         Inventory in = sb.getInventory();
         boolean changed = false;
         for (int j = 0; j < in.getSize() && removed < max; j++) {
            ItemStack s = in.getItem(j);
            if (!plain(s, mat)) {
               continue;
            }
            int t = Math.min(s.getAmount(), max - removed);
            removed += t;
            changed = true;
            if (t >= s.getAmount()) {
               in.setItem(j, null);
            } else {
               s.setAmount(s.getAmount() - t);
            }
         }
         if (changed) {
            BlockStateMeta bsm = (BlockStateMeta) it.getItemMeta();
            bsm.setBlockState(sb);
            it.setItemMeta(bsm);
            inv.setItem(i, it);
         }
      }
      return removed;
   }

   /** Teilt eine Menge in Stacks der maximalen Stackgröße des Materials auf. */
   public static List<ItemStack> stacks(Material mat, int amount) {
      List<ItemStack> out = new ArrayList<>();
      int max = Math.max(1, mat.getMaxStackSize());
      while (amount > 0) {
         int n = Math.min(max, amount);
         out.add(new ItemStack(mat, n));
         amount -= n;
      }
      return out;
   }
}
