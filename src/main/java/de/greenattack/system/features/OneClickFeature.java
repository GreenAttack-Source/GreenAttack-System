package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

public final class OneClickFeature extends FeatureModule implements CommandExecutor, Listener {
   public static final String USE_PERMISSION = "system.veinminer";
   private static final int DEFAULT_MAX_BLOCKS = 128;
   private static final long ANTICHEAT_POST_GRACE_MILLIS = 1500L;
   private static final String DEFAULT_LORE_LINE = "&a✦ VeinMiner &7(Aktiv)";
   private final NamespacedKey toolModeKey;
   private final NamespacedKey loreMarkerKey;
   private final Set<UUID> processingPlayers = ConcurrentHashMap.newKeySet();
   private final Map<UUID, Long> antiCheatGraceUntil = new ConcurrentHashMap<>();

   public OneClickFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "veinminer");
      this.toolModeKey = new NamespacedKey(plugin, "one_klick_mode");
      this.loreMarkerKey = new NamespacedKey(plugin, "veinminer_lore");
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
   }

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cVeinMiner ist derzeit deaktiviert.");
         return true;
      }

      if (!this.hasFeaturePermission(sender, USE_PERMISSION)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
         return true;
      }

      if (!(sender instanceof Player player)) {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }

      if (args.length != 0) {
         this.sendPath(player, "messages.usage", "&7Verwendung: &f/veinminer");
         return true;
      }

      ItemStack held = player.getInventory().getItemInMainHand();
      ToolMode mode = supportedMode(held);
      if (mode == null) {
         this.sendPath(player, "messages.invalid-item", "&cHalte dafür eine Axt oder Spitzhacke in der Haupthand.");
         return true;
      }

      ItemMeta meta = held.getItemMeta();
      if (meta == null) {
         this.sendPath(player, "messages.invalid-item", "&cDieses Item kann nicht markiert werden.");
         return true;
      }

      if (this.readMode(held) != null) {
         this.disableOnMeta(meta);
         held.setItemMeta(meta);
         this.send(
            player,
            this.config.getString("messages.disabled-item", "&cVeinMiner wurde für deine gehaltene &e%type% &cdeaktiviert.")
               .replace("%type%", mode.displayName)
         );
         return true;
      }

      this.enableOnMeta(meta, mode);
      held.setItemMeta(meta);
      this.send(
         player,
         this.config.getString("messages.enabled", "&aVeinMiner wurde für deine gehaltene &e%type% &aaktiviert.")
            .replace("%type%", mode.displayName)
      );
      return true;
   }

   private void enableOnMeta(ItemMeta meta, ToolMode mode) {
      PersistentDataContainer pdc = meta.getPersistentDataContainer();
      String coloredLore = color(this.config.getString("lore-line", DEFAULT_LORE_LINE));
      pdc.set(this.toolModeKey, PersistentDataType.STRING, mode.key);
      pdc.set(this.loreMarkerKey, PersistentDataType.STRING, coloredLore);

      List<String> lore = meta.hasLore() && meta.getLore() != null ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
      removeVeinMinerLoreLines(lore, coloredLore, null);
      lore.add(coloredLore);
      meta.setLore(lore);
   }

   private void disableOnMeta(ItemMeta meta) {
      PersistentDataContainer pdc = meta.getPersistentDataContainer();
      String storedLore = pdc.get(this.loreMarkerKey, PersistentDataType.STRING);
      String configuredLore = color(this.config.getString("lore-line", DEFAULT_LORE_LINE));
      pdc.remove(this.toolModeKey);
      pdc.remove(this.loreMarkerKey);

      if (meta.hasLore() && meta.getLore() != null) {
         List<String> lore = new ArrayList<>(meta.getLore());
         removeVeinMinerLoreLines(lore, configuredLore, storedLore);
         meta.setLore(lore.isEmpty() ? null : lore);
      }
   }

   private static void removeVeinMinerLoreLines(List<String> lore, String configuredLore, String storedLore) {
      String configuredPlain = ChatColor.stripColor(configuredLore == null ? "" : configuredLore);
      String storedPlain = ChatColor.stripColor(storedLore == null ? "" : storedLore);
      lore.removeIf(line -> {
         if (line == null) {
            return false;
         }
         if (line.equals(configuredLore) || (storedLore != null && line.equals(storedLore))) {
            return true;
         }
         String plain = ChatColor.stripColor(line);
         if (plain == null) {
            return false;
         }
         return (!configuredPlain.isEmpty() && plain.equalsIgnoreCase(configuredPlain))
            || (!storedPlain.isEmpty() && plain.equalsIgnoreCase(storedPlain));
      });
   }

   public boolean isProcessing(UUID playerId) {
      return playerId != null && this.processingPlayers.contains(playerId);
   }

   /**
    * True während VeinMiner selbst verbundene Blöcke abbaut oder unmittelbar danach (kurzes Grace-Fenster),
    * damit VeinMiner keine Fehlalarme im AntiCheat auslöst, während AntiCheat normal aktiv bleibt.
    */
   public boolean isAntiCheatExempt(UUID playerId) {
      if (playerId == null) {
         return false;
      }
      if (this.processingPlayers.contains(playerId)) {
         return true;
      }
      Long until = this.antiCheatGraceUntil.get(playerId);
      if (until == null) {
         return false;
      }
      if (System.currentTimeMillis() <= until) {
         return true;
      }
      this.antiCheatGraceUntil.remove(playerId, until);
      return false;
   }

   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onBlockBreak(BlockBreakEvent event) {
      Player player = event.getPlayer();
      if (!this.isEnabled()
         || player.isSneaking()
         || this.processingPlayers.contains(player.getUniqueId())
         || !this.hasFeaturePermission(player, USE_PERMISSION)) {
         return;
      }
      ItemStack held = player.getInventory().getItemInMainHand();
      ToolMode mode = this.readMode(held);
      Material targetType = event.getBlock().getType();
      if (mode != null && matchesBlock(mode, targetType) && event.getBlock().isPreferredTool(held)) {
         World world = event.getBlock().getWorld();
         BlockPosition origin = new BlockPosition(event.getBlock().getX(), event.getBlock().getY(), event.getBlock().getZ());
         Bukkit.getScheduler().runTask(this.plugin, () -> this.breakConnectedBlocks(player, world, origin, targetType, mode));
      }
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onBlockDrop(BlockDropItemEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player player = event.getPlayer();
      if (!this.hasFeaturePermission(player, USE_PERMISSION)) {
         return;
      }
      ToolMode mode = this.readMode(player.getInventory().getItemInMainHand());
      if (mode != null && matchesBlock(mode, event.getBlockState().getType())) {
         for (Item drop : List.copyOf(event.getItems())) {
            if (drop.isValid()) {
               ItemStack stack = drop.getItemStack();
               HashMap<Integer, ItemStack> leftovers = player.getInventory().addItem(stack.clone());
               if (leftovers.isEmpty()) {
                  drop.remove();
               } else {
                  drop.setItemStack(leftovers.values().iterator().next());
               }
            }
         }
      }
   }

   @EventHandler
   public void onQuit(PlayerQuitEvent event) {
      UUID id = event.getPlayer().getUniqueId();
      this.processingPlayers.remove(id);
      this.antiCheatGraceUntil.remove(id);
   }

   private void breakConnectedBlocks(Player player, World world, BlockPosition origin, Material targetType, ToolMode mode) {
      if (!this.isEnabled()
         || !player.isOnline()
         || player.isDead()
         || player.getGameMode() == GameMode.SPECTATOR
         || !player.getWorld().equals(world)
         || !this.hasFeaturePermission(player, USE_PERMISSION)
         || this.readMode(player.getInventory().getItemInMainHand()) != mode) {
         return;
      }
      int maxBlocks = Math.max(1, Math.min(this.config.getInt("max-blocks-per-click", DEFAULT_MAX_BLOCKS), 2048));
      if (maxBlocks <= 1) {
         return;
      }
      List<BlockPosition> connected = findConnectedBlocks(world, origin, targetType, mode, maxBlocks - 1);
      if (connected.isEmpty()) {
         return;
      }
      UUID playerId = player.getUniqueId();
      this.processingPlayers.add(playerId);
      this.antiCheatGraceUntil.put(playerId, System.currentTimeMillis() + ANTICHEAT_POST_GRACE_MILLIS);

      try {
         for (BlockPosition position : connected) {
            ItemStack held = player.getInventory().getItemInMainHand();
            if (!this.isEnabled()
               || !player.isOnline()
               || player.isDead()
               || player.getGameMode() == GameMode.SPECTATOR
               || !player.getWorld().equals(world)
               || this.readMode(held) != mode) {
               break;
            }

            Block block = world.getBlockAt(position.x(), position.y(), position.z());
            if (sameVeinBlock(mode, targetType, block.getType()) && block.isPreferredTool(held)) {
               player.breakBlock(block);
            }
         }
      } finally {
         this.processingPlayers.remove(playerId);
         this.antiCheatGraceUntil.put(playerId, System.currentTimeMillis() + ANTICHEAT_POST_GRACE_MILLIS);
      }
   }

   private static List<BlockPosition> findConnectedBlocks(World world, BlockPosition origin, Material targetType, ToolMode mode, int limit) {
      List<BlockPosition> result = new ArrayList<>(Math.min(limit, 64));
      Set<BlockPosition> visited = new HashSet<>();
      visited.add(origin);
      Queue<BlockPosition> queue = new ArrayDeque<>();

      for (int dx = -1; dx <= 1; dx++) {
         for (int dy = -1; dy <= 1; dy++) {
            for (int dz = -1; dz <= 1; dz++) {
               if (dx != 0 || dy != 0 || dz != 0) {
                  queue.add(new BlockPosition(origin.x() + dx, origin.y() + dy, origin.z() + dz));
               }
            }
         }
      }

      while (!queue.isEmpty() && result.size() < limit) {
         BlockPosition position = queue.remove();
         if (visited.add(position)
            && world.isChunkLoaded(position.x() >> 4, position.z() >> 4)
            && sameVeinBlock(mode, targetType, world.getBlockAt(position.x(), position.y(), position.z()).getType())) {
            result.add(position);

            for (int dx = -1; dx <= 1; dx++) {
               for (int dy = -1; dy <= 1; dy++) {
                  for (int dz = -1; dz <= 1; dz++) {
                     if (dx != 0 || dy != 0 || dz != 0) {
                        queue.add(new BlockPosition(position.x() + dx, position.y() + dy, position.z() + dz));
                     }
                  }
               }
            }
         }
      }

      return result;
   }

   private ToolMode readMode(ItemStack item) {
      if (item != null && !item.getType().isAir() && item.hasItemMeta()) {
         String key = item.getItemMeta().getPersistentDataContainer().get(this.toolModeKey, PersistentDataType.STRING);
         if (key == null) {
            return null;
         }

         return switch (key) {
            case "axe" -> ToolMode.AXE;
            case "pickaxe" -> ToolMode.PICKAXE;
            default -> null;
         };
      }
      return null;
   }

   private static ToolMode supportedMode(ItemStack item) {
      if (item != null && !item.getType().isAir()) {
         String type = item.getType().name();
         if (type.endsWith("_PICKAXE")) {
            return ToolMode.PICKAXE;
         }
         if (type.endsWith("_AXE")) {
            return ToolMode.AXE;
         }
      }
      return null;
   }

   public static boolean isLogOrWoodMaterial(Material material) {
      if (material == null) {
         return false;
      }
      String name = material.name();
      return name.endsWith("_LOG")
         || name.endsWith("_WOOD")
         || name.endsWith("_STEM")
         || name.endsWith("_HYPHAE")
         || name.equals("MANGROVE_ROOTS");
   }

   public static boolean isOreMaterial(Material material) {
      if (material == null) {
         return false;
      }
      String name = material.name();
      return name.endsWith("_ORE") || name.equals("ANCIENT_DEBRIS");
   }

   static boolean matchesBlock(ToolMode mode, Material material) {
      if (mode == null || material == null) {
         return false;
      }
      return switch (mode) {
         case AXE -> isLogOrWoodMaterial(material);
         case PICKAXE -> isOreMaterial(material);
      };
   }

   public static boolean sameVeinBlock(boolean isAxe, Material originType, Material candidateType) {
      return sameVeinBlock(isAxe ? ToolMode.AXE : ToolMode.PICKAXE, originType, candidateType);
   }

   static boolean sameVeinBlock(ToolMode mode, Material originType, Material candidateType) {
      if (mode == null || originType == null || candidateType == null) {
         return false;
      }
      if (!matchesBlock(mode, originType) || !matchesBlock(mode, candidateType)) {
         return false;
      }
      if (originType == candidateType) {
         return true;
      }
      if (mode == ToolMode.PICKAXE) {
         return normalizeOreFamily(originType).equals(normalizeOreFamily(candidateType));
      }
      return false;
   }

   private static String normalizeOreFamily(Material material) {
      String name = material.name();
      if (name.startsWith("DEEPSLATE_")) {
         return name.substring("DEEPSLATE_".length());
      }
      return name;
   }

   private record BlockPosition(int x, int y, int z) {
   }

   enum ToolMode {
      AXE("axe", "Axt"),
      PICKAXE("pickaxe", "Spitzhacke");

      private final String key;
      private final String displayName;

      ToolMode(String key, String displayName) {
         this.key = key;
         this.displayName = displayName;
      }
   }
}
