package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Spawner Break (features/spawnerbreak/config.yml):
 * - Ermöglicht das Abbauen von Mob-Spawnern mit Behutsamkeit (Silk Touch), sodass der Spawner normal droppt.
 * - Ein-/ausschaltbar über {@code enabled: true|false}.
 * - Optionaler Berechtigungsschutz ({@code require-permission: true|false}) mit frei konfigurierbarer Permission
 *   ({@code permission: "..."}).
 * - Bewahrt den genauen Mob-Typ per {@link BlockStateMeta} &amp; PersistentDataContainer und stellt ihn beim
 *   Platzieren auch für normale Survival-Spieler (ohne OP) zuverlässig wieder her.
 */
public final class SpawnerBreakFeature extends FeatureModule implements Listener {
   public static final String DEFAULT_PERMISSION = "system.spawnerbreak";
   private final NamespacedKey spawnerMobKey;

   public SpawnerBreakFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "spawnerbreak");
      if (ConfigDefaults.merge(plugin, this.config, "features/spawnerbreak/config.yml")) {
         this.save();
      }
      this.spawnerMobKey = new NamespacedKey(plugin, "spawner_break_mob");
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
   }

   public void reloadFeature() {
      this.reload();
      if (ConfigDefaults.merge(this.plugin, this.config, "features/spawnerbreak/config.yml")) {
         this.save();
      }
   }

   public boolean isPermissionRequired() {
      return this.config.getBoolean("require-permission", false);
   }

   public String getCustomPermission() {
      String raw = this.config.getString("permission", DEFAULT_PERMISSION);
      return raw == null ? "" : raw.trim();
   }

   public boolean isPickaxeRequired() {
      return this.config.getBoolean("require-pickaxe", true);
   }

   public boolean isPreserveMobType() {
      return this.config.getBoolean("preserve-mob-type", true);
   }

   public boolean isCancelWithoutPermission() {
      return this.config.getBoolean("cancel-without-permission", true);
   }

   public boolean isPreventXpDrop() {
      return this.config.getBoolean("prevent-xp-drop-on-silk-break", true);
   }

   // ------------------------------------------------------------------ Events

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onSpawnerBreak(BlockBreakEvent event) {
      if (!this.isEnabled()) {
         return;
      }

      Block block = event.getBlock();
      if (block.getType() != Material.SPAWNER) {
         return;
      }

      Player player = event.getPlayer();
      if (player.getGameMode() == GameMode.CREATIVE) {
         return;
      }

      ItemStack tool = player.getInventory().getItemInMainHand();
      boolean hasSilkTouch = tool != null && tool.getType() != Material.AIR
         && tool.containsEnchantment(Enchantment.SILK_TOUCH);
      boolean isPickaxe = tool != null && isPickaxeMaterial(tool.getType());

      if (!shouldHandleBreak(true, this.isPickaxeRequired(), isPickaxe, hasSilkTouch)) {
         return;
      }

      String permNode = this.getCustomPermission();
      if (!hasRequiredPermission(this.isPermissionRequired(), permNode, player::hasPermission)) {
         if (this.isCancelWithoutPermission()) {
            event.setCancelled(true);
         }
         String noPermMsg = this.config.getString(
            "messages.no-permission",
            "&cDu benötigst die Berechtigung &e%permission%&c, um Spawner mit Behutsamkeit abzubauen."
         );
         if (noPermMsg != null && !noPermMsg.isBlank()) {
            this.send(player, noPermMsg.replace("%permission%", permNode.isEmpty() ? DEFAULT_PERMISSION : permNode));
         }
         return;
      }

      EntityType mobType = null;
      if (this.isPreserveMobType() && block.getState() instanceof CreatureSpawner spawner) {
         mobType = spawner.getSpawnedType();
      }

      ItemStack spawnerDrop = this.createSpawnerItem(mobType);
      event.setDropItems(false);
      if (this.isPreventXpDrop()) {
         event.setExpToDrop(0);
      }

      block.getWorld().dropItemNaturally(block.getLocation().add(0.5, 0.5, 0.5), spawnerDrop);

      String brokenMsg = this.config.getString(
         "messages.broken",
         "&aDu hast einen &e%mob%-Spawner &amit Behutsamkeit abgebaut!"
      );
      if (brokenMsg != null && !brokenMsg.isBlank()) {
         this.send(player, brokenMsg.replace("%mob%", formatMobDisplayName(mobType)));
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onSpawnerPlace(BlockPlaceEvent event) {
      if (!this.isEnabled() || !this.isPreserveMobType()) {
         return;
      }

      Block placed = event.getBlockPlaced();
      if (placed.getType() != Material.SPAWNER) {
         return;
      }

      EntityType mobType = this.extractMobType(event.getItemInHand());
      if (mobType == null) {
         return;
      }

      if (placed.getState() instanceof CreatureSpawner spawner) {
         spawner.setSpawnedType(mobType);
         spawner.update(true, false);
      }
   }

   // ------------------------------------------------------------------ Item-Erstellung & Mob-Wiederherstellung

   private ItemStack createSpawnerItem(EntityType mobType) {
      ItemStack item = new ItemStack(Material.SPAWNER, 1);
      ItemMeta meta = item.getItemMeta();
      if (meta == null) {
         return item;
      }

      if (this.isPreserveMobType() && mobType != null) {
         if (meta instanceof BlockStateMeta blockStateMeta && blockStateMeta.getBlockState() instanceof CreatureSpawner spawnerState) {
            spawnerState.setSpawnedType(mobType);
            blockStateMeta.setBlockState(spawnerState);
         }
         meta.getPersistentDataContainer().set(this.spawnerMobKey, PersistentDataType.STRING, mobType.name());
         String mobLabel = formatMobDisplayName(mobType);
         meta.setDisplayName(color("&e" + mobLabel + " &7Spawner"));
         meta.setLore(List.of(color("&7Mob-Typ: &f" + mobLabel)));
      }

      item.setItemMeta(meta);
      return item;
   }

   private EntityType extractMobType(ItemStack item) {
      if (item == null || item.getType() != Material.SPAWNER || !item.hasItemMeta()) {
         return null;
      }
      ItemMeta meta = item.getItemMeta();
      if (meta == null) {
         return null;
      }
      String stored = meta.getPersistentDataContainer().get(this.spawnerMobKey, PersistentDataType.STRING);
      if (stored != null && !stored.isBlank()) {
         try {
            return EntityType.valueOf(stored.trim().toUpperCase(Locale.ROOT));
         } catch (IllegalArgumentException ignored) {
         }
      }
      if (meta instanceof BlockStateMeta blockStateMeta && blockStateMeta.hasBlockState()
         && blockStateMeta.getBlockState() instanceof CreatureSpawner spawnerState) {
         return spawnerState.getSpawnedType();
      }
      return null;
   }

   // ------------------------------------------------------------------ Reine, testbare Entscheidungslogik

   static boolean shouldHandleBreak(boolean featureEnabled, boolean requirePickaxe, boolean isPickaxe, boolean hasSilkTouch) {
      if (!featureEnabled || !hasSilkTouch) {
         return false;
      }
      return !requirePickaxe || isPickaxe;
   }

   static boolean hasRequiredPermission(boolean requirePermission, String configuredPermission, Predicate<String> permissionCheck) {
      if (!requirePermission) {
         return true;
      }
      if (configuredPermission == null || configuredPermission.isBlank()) {
         return true;
      }
      return permissionCheck != null && permissionCheck.test(configuredPermission.trim());
   }

   static boolean isPickaxeMaterial(Material material) {
      return material != null && material.name().endsWith("_PICKAXE");
   }

   static String formatMobDisplayName(EntityType type) {
      if (type == null) {
         return "Leerer";
      }
      return switch (type) {
         case ZOMBIE -> "Zombie";
         case SKELETON -> "Skelett";
         case SPIDER -> "Spinne";
         case CAVE_SPIDER -> "Höhlenspinne";
         case BLAZE -> "Lohe";
         case SILVERFISH -> "Silberfischchen";
         case MAGMA_CUBE -> "Magmawürfel";
         case PIG -> "Schwein";
         case COW -> "Kuh";
         case SHEEP -> "Schaf";
         case CHICKEN -> "Huhn";
         case CREEPER -> "Creeper";
         case ENDERMAN -> "Enderman";
         case WITCH -> "Hexe";
         case SLIME -> "Schleim";
         case GUARDIAN -> "Wächter";
         case IRON_GOLEM -> "Eisengolem";
         case ZOMBIFIED_PIGLIN -> "Zombifizierter Piglin";
         case WITHER_SKELETON -> "Witherskelett";
         case DROWNED -> "Ertrunkener";
         case HUSK -> "Wüstenzombie";
         case STRAY -> "Eiswanderer";
         case BOGGED -> "Sumpfskelett";
         case BREEZE -> "Böe";
         default -> {
            String[] words = type.name().toLowerCase(Locale.ROOT).split("_");
            StringBuilder sb = new StringBuilder();
            for (String w : words) {
               if (w.isEmpty()) continue;
               if (!sb.isEmpty()) sb.append(' ');
               sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
            }
            yield sb.isEmpty() ? "Mob" : sb.toString();
         }
      };
   }
}
