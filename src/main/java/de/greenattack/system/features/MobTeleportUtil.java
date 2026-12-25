package de.greenattack.system.features;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.WaterMob;
import org.bukkit.plugin.Plugin;

/**
 * Sicherer Mob-Teleport für gerittene und angeleinte Mobs (ohne NMS, PaperMC 1.21.11 – 26.3).
 * Berücksichtigt die echte Hitbox-Breite und -Höhe (auch für große Mobs wie Happy Ghast, Kamel,
 * Pferd, Ravager, Sniffer oder Boote) und sucht im nächstmöglichen freien Radius rund um das Ziel.
 */
final class MobTeleportUtil {

   private static final double LEASH_CAPTURE_RADIUS = 16.0;
   private static final int DEFAULT_MAX_RADIUS = 10;
   private static final int LARGE_MOB_MAX_RADIUS = 14;

   private MobTeleportUtil() {
   }

   @FunctionalInterface
   interface BlockPassablePredicate {
      boolean isPassable(int x, int y, int z);
   }

   record CapturedMobs(Entity vehicle, List<Entity> leashed) {
      boolean isEmpty() {
         return this.vehicle == null && this.leashed.isEmpty();
      }

      int totalCount() {
         int count = this.vehicle == null ? 0 : 1;
         for (Entity e : this.leashed) {
            if (this.vehicle == null || !e.getUniqueId().equals(this.vehicle.getUniqueId())) {
               count++;
            }
         }
         return count;
      }
   }

   /** Erfasst das aktuelle Reittier sowie alle direkt vom Spieler angeleinten Mobs im Umkreis. */
   static CapturedMobs capturePlayerMobs(Player player) {
      if (player == null || !player.isOnline()) {
         return new CapturedMobs(null, List.of());
      }
      Entity vehicle = player.getVehicle();
      if (vehicle instanceof Player || (vehicle != null && (!vehicle.isValid() || vehicle.isDead()))) {
         vehicle = null;
      }

      Map<UUID, Entity> leashedById = new LinkedHashMap<>();
      for (Entity nearby : player.getNearbyEntities(LEASH_CAPTURE_RADIUS, LEASH_CAPTURE_RADIUS, LEASH_CAPTURE_RADIUS)) {
         if (nearby instanceof Player || !nearby.isValid() || nearby.isDead()) {
            continue;
         }
         Entity holder = getLeashHolderSafe(nearby);
         if (holder != null && holder.getUniqueId().equals(player.getUniqueId())) {
            leashedById.put(nearby.getUniqueId(), nearby);
         }
      }
      return new CapturedMobs(vehicle, new ArrayList<>(leashedById.values()));
   }

   private static Entity getLeashHolderSafe(Entity entity) {
      if (entity instanceof LivingEntity living) {
         return living.isLeashed() ? living.getLeashHolder() : null;
      }
      // Fallback für nicht-lebende anleinbare Entities (z. B. Boote in neueren Paper-Versionen)
      try {
         Object isLeashed = entity.getClass().getMethod("isLeashed").invoke(entity);
         if (Boolean.TRUE.equals(isLeashed)) {
            Object holder = entity.getClass().getMethod("getLeashHolder").invoke(entity);
            return holder instanceof Entity e ? e : null;
         }
      } catch (ReflectiveOperationException | IllegalStateException ignored) {
      }
      return null;
   }

   private static void setLeashHolderSafe(Entity entity, Entity holder) {
      if (entity instanceof LivingEntity living) {
         living.setLeashHolder(holder);
         return;
      }
      try {
         entity.getClass().getMethod("setLeashHolder", Entity.class).invoke(entity, holder);
      } catch (ReflectiveOperationException | IllegalStateException ignored) {
      }
   }

   /**
    * Teleportiert den Spieler zum Ziel und nimmt Reittier + angeleinte Mobs hitboxesicher mit.
    * Gibt true zurück, wenn der Spieler-Teleport erfolgreich war.
    */
   static boolean teleportPlayerWithMobs(Plugin plugin, Player player, Location destination, Consumer<String> feedbackSender) {
      if (player == null || destination == null || destination.getWorld() == null) {
         return false;
      }
      CapturedMobs captured = capturePlayerMobs(player);
      if (captured.isEmpty()) {
         return player.teleport(destination);
      }

      // Vor dem Spieler-Teleport sicher absteigen & Leinen vorübergehend lösen (dropt in Paper keine Leine)
      boolean wasRiding = captured.vehicle() != null && player.isInsideVehicle();
      if (wasRiding) {
         player.leaveVehicle();
      }
      for (Entity entity : captured.leashed()) {
         setLeashHolderSafe(entity, null);
      }

      if (!player.teleport(destination)) {
         // Teleport abgebrochen -> Leinen & Reittier direkt wiederherstellen
         if (wasRiding && captured.vehicle().isValid()) {
            captured.vehicle().addPassenger(player);
         }
         for (Entity entity : captured.leashed()) {
            if (entity.isValid()) {
               setLeashHolderSafe(entity, player);
            }
         }
         return false;
      }

      Location targetCopy = destination.clone();
      Bukkit.getScheduler().runTaskLater(plugin, () -> {
         if (!player.isOnline() || targetCopy.getWorld() == null) {
            return;
         }
         targetCopy.getChunk().load();
         Set<Long> reservedCenters = new HashSet<>();
         int moved = 0;
         int skipped = 0;
         UUID vehicleId = captured.vehicle() == null ? null : captured.vehicle().getUniqueId();

         // 1) Reittier zuerst möglichst nah platzieren und Spieler wieder aufsteigen lassen
         if (captured.vehicle() != null && captured.vehicle().isValid() && !captured.vehicle().isDead()) {
            Entity veh = captured.vehicle();
            Location safeVehLoc = findNearestSafeMobSpot(targetCopy, veh, reservedCenters);
            if (safeVehLoc != null) {
               safeVehLoc.setYaw(player.getLocation().getYaw());
               safeVehLoc.setPitch(0.0f);
               if (veh.teleport(safeVehLoc)) {
                  moved++;
                  reservedCenters.add(packBlockPos(safeVehLoc.getBlockX(), safeVehLoc.getBlockY(), safeVehLoc.getBlockZ()));
                  if (wasRiding && player.getWorld().equals(safeVehLoc.getWorld())
                     && player.getLocation().distanceSquared(safeVehLoc) <= 64.0) {
                     player.teleport(safeVehLoc);
                     veh.addPassenger(player);
                  }
               } else {
                  skipped++;
               }
            } else {
               skipped++;
            }
         }

         // 2) Alle angeleinten Mobs entsprechend ihrer Hitbox-Größe so nah wie möglich platzieren & wieder anleinen
         for (Entity entity : captured.leashed()) {
            if (!entity.isValid() || entity.isDead()) {
               continue;
            }
            if (vehicleId != null && vehicleId.equals(entity.getUniqueId())) {
               if (entity.getWorld().equals(player.getWorld())) {
                  setLeashHolderSafe(entity, player);
               }
               continue;
            }
            Location safeLoc = findNearestSafeMobSpot(targetCopy, entity, reservedCenters);
            if (safeLoc != null && entity.teleport(safeLoc)) {
               moved++;
               reservedCenters.add(packBlockPos(safeLoc.getBlockX(), safeLoc.getBlockY(), safeLoc.getBlockZ()));
               setLeashHolderSafe(entity, player);
            } else {
               skipped++;
               // Konnte mangels Platz nicht sicher mitkommen -> Leine bleibt sauber gelöst, Mob bleibt am sicheren Ursprungsort
            }
         }

         if (feedbackSender != null) {
            if (moved > 0 && skipped == 0) {
               feedbackSender.accept("&a+ &e" + moved + " &aMob(s) wurden sicher mitteleportiert.");
            } else if (moved > 0) {
               feedbackSender.accept("&a+ &e" + moved + " &aMob(s) mitteleportiert &8(&e" + skipped + " &cMob(s) hatten keinen Platz und blieben sicher zurück&8).");
            } else if (skipped > 0) {
               feedbackSender.accept("&cKein ausreichend großer freier Platz am Zielort für deine Mobs (&e" + skipped + "&c) gefunden — sie blieben sicher zurück.");
            }
         }
      }, 2L);

      return true;
   }

   /** Sucht im kleinstmöglichen Radius rund um center eine freie Position, in die die volle Hitbox des Mobs passt. */
   static Location findNearestSafeMobSpot(Location center, Entity entity, Set<Long> reservedCenters) {
      if (center == null || center.getWorld() == null || entity == null) {
         return null;
      }
      World world = center.getWorld();
      double width = Math.max(0.5, entity.getWidth());
      double height = Math.max(0.5, entity.getHeight());
      boolean flying = isFlyingMob(entity);
      boolean aquatic = (entity instanceof WaterMob) || (entity instanceof Boat);

      double halfW = computeClearanceHalfWidth(width);
      double fullH = computeClearanceHeight(height);
      int maxRadius = width >= 2.0 ? LARGE_MOB_MAX_RADIUS : DEFAULT_MAX_RADIUS;
      int[] yOffsets = flying
         ? new int[]{1, 2, 0, 3, 4, -1, 5, 6, -2}
         : new int[]{0, 1, -1, 2, -2, 3, -3, 4, -4};

      int baseX = center.getBlockX();
      int baseY = center.getBlockY();
      int baseZ = center.getBlockZ();
      int minWorldY = world.getMinHeight() + 1;
      int maxWorldY = world.getMaxHeight() - (int) Math.ceil(fullH) - 1;

      List<int[]> spiral = generateSortedSpiralOffsets(maxRadius);
      for (int[] xz : spiral) {
         int cxBlock = baseX + xz[0];
         int czBlock = baseZ + xz[1];
         double cx = cxBlock + 0.5;
         double cz = czBlock + 0.5;

         for (int dy : yOffsets) {
            int cyBlock = baseY + dy;
            if (cyBlock < minWorldY || cyBlock > maxWorldY) {
               continue;
            }
            if (reservedCenters != null && reservedCenters.contains(packBlockPos(cxBlock, cyBlock, czBlock))) {
               continue;
            }

            int minX = (int) Math.floor(cx - halfW);
            int maxX = (int) Math.floor(cx + halfW);
            int minZ = (int) Math.floor(cz - halfW);
            int maxZ = (int) Math.floor(cz + halfW);
            int maxY = cyBlock + Math.max(0, (int) Math.ceil(fullH) - 1);

            if (!isBoxClear(minX, maxX, cyBlock, maxY, minZ, maxZ, (bx, by, bz) -> isPassableBlock(world.getBlockAt(bx, by, bz), aquatic))) {
               continue;
            }

            if (!flying && !hasSafeSupportBelow(world, minX, maxX, cyBlock - 1, minZ, maxZ, aquatic)) {
               continue;
            }

            return new Location(world, cx, cyBlock, cz, center.getYaw(), 0.0f);
         }
      }
      return null;
   }

   static double computeClearanceHalfWidth(double entityWidth) {
      return Math.max(0.35, entityWidth / 2.0) + 0.15;
   }

   static double computeClearanceHeight(double entityHeight) {
      return Math.max(0.6, entityHeight) + 0.1;
   }

   static boolean isBoxClear(int minX, int maxX, int minY, int maxY, int minZ, int maxZ, BlockPassablePredicate predicate) {
      for (int x = minX; x <= maxX; x++) {
         for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
               if (!predicate.isPassable(x, y, z)) {
                  return false;
               }
            }
         }
      }
      return true;
   }

   static List<int[]> generateSortedSpiralOffsets(int maxRadius) {
      int r = Math.max(0, maxRadius);
      List<int[]> offsets = new ArrayList<>((2 * r + 1) * (2 * r + 1));
      for (int dx = -r; dx <= r; dx++) {
         for (int dz = -r; dz <= r; dz++) {
            if (dx * dx + dz * dz <= r * r + r) {
               offsets.add(new int[]{dx, dz});
            }
         }
      }
      offsets.sort(Comparator
         .comparingInt((int[] o) -> o[0] * o[0] + o[1] * o[1])
         .thenComparingInt(o -> Math.abs(o[0]) + Math.abs(o[1])));
      return offsets;
   }

   static boolean isFlyingMob(Entity entity) {
      if (entity == null) {
         return false;
      }
      return isFlyingEntityTypeName(entity.getType().name());
   }

   static boolean isFlyingEntityTypeName(String typeName) {
      if (typeName == null || typeName.isBlank()) {
         return false;
      }
      String upper = typeName.toUpperCase(Locale.ROOT);
      return upper.contains("GHAST")
         || upper.equals("PHANTOM")
         || upper.equals("ALLAY")
         || upper.equals("BAT")
         || upper.equals("BEE")
         || upper.equals("PARROT")
         || upper.equals("BLAZE")
         || upper.equals("VEX")
         || upper.equals("BREEZE")
         || upper.equals("WITHER")
         || upper.equals("ENDER_DRAGON");
   }

   private static boolean isPassableBlock(Block block, boolean allowWater) {
      Material type = block.getType();
      if (type.isAir()) {
         return true;
      }
      if (type == Material.WATER) {
         return allowWater || !block.isSolid();
      }
      if (isHazardMaterial(type)) {
         return false;
      }
      return !type.isSolid();
   }

   private static boolean hasSafeSupportBelow(World world, int minX, int maxX, int floorY, int minZ, int maxZ, boolean aquatic) {
      boolean hasSupport = false;
      for (int x = minX; x <= maxX; x++) {
         for (int z = minZ; z <= maxZ; z++) {
            Material mat = world.getBlockAt(x, floorY, z).getType();
            if (isHazardMaterial(mat)) {
               return false;
            }
            if (mat.isSolid() || (aquatic && mat == Material.WATER)) {
               hasSupport = true;
            }
         }
      }
      return hasSupport;
   }

   private static boolean isHazardMaterial(Material mat) {
      return mat == Material.LAVA
         || mat == Material.FIRE
         || mat == Material.SOUL_FIRE
         || mat == Material.CACTUS
         || mat == Material.MAGMA_BLOCK
         || mat == Material.SWEET_BERRY_BUSH
         || mat == Material.POWDER_SNOW
         || mat == Material.WITHER_ROSE
         || mat == Material.CAMPFIRE
         || mat == Material.SOUL_CAMPFIRE;
   }

   private static long packBlockPos(int x, int y, int z) {
      return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
   }
}
