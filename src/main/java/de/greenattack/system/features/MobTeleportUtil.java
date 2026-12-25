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
import org.bukkit.entity.EntitySnapshot;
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
   private static final int LARGE_MOB_MAX_RADIUS = 16;
   private static final ThreadLocal<Boolean> ALLOWING_RESTORE_SPAWN = ThreadLocal.withInitial(() -> Boolean.FALSE);

   private MobTeleportUtil() {
   }

   static boolean isRestoringCrossServerMob() {
      return Boolean.TRUE.equals(ALLOWING_RESTORE_SPAWN.get());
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

   static final String KIND_VEHICLE = "VEHICLE";
   static final String KIND_VEHICLE_LEASHED = "VEHICLE_LEASHED";
   static final String KIND_LEASHED = "LEASHED";

   record SerializedMob(String kind, String entityType, double width, double height, String snapshotNbt, String sourceServer) {
      boolean isVehicle() {
         return KIND_VEHICLE.equals(this.kind) || KIND_VEHICLE_LEASHED.equals(this.kind);
      }

      boolean isLeashed() {
         return KIND_LEASHED.equals(this.kind) || KIND_VEHICLE_LEASHED.equals(this.kind);
      }

      boolean isValid() {
         return this.kind != null && !this.kind.isBlank()
            && this.entityType != null && !this.entityType.isBlank()
            && this.snapshotNbt != null && !this.snapshotNbt.isBlank()
            && Double.isFinite(this.width) && this.width > 0.0
            && Double.isFinite(this.height) && this.height > 0.0;
      }
   }

   record PreparedCrossServerMobs(boolean wasRiding, Entity vehicle, List<Entity> leashed, List<Entity> serializedEntities, List<SerializedMob> serializedMobs) {
      boolean isEmpty() {
         return this.serializedMobs.isEmpty();
      }
   }

   /**
    * Bereitet Reittier und angeleinte Mobs verlustfrei für den Cross-Server-Transfer vor:
    * Steigt temporär ab und löst Spieler-Leinen, damit kein veraltetes Leash-/Passenger-NBT
    * mitgenommen wird. Die Entities bleiben noch lebendig und werden erst NACH erfolgreichem
    * DB-Commit per {@link #removePreparedMobsAfterCommit} entfernt (oder per {@link #restorePreparedMobsOnFailure}
    * wiederhergestellt).
    */
   static PreparedCrossServerMobs prepareForCrossServerTransfer(Player player, CapturedMobs captured, String sourceServer) {
      if (player == null || captured == null || captured.isEmpty()) {
         return new PreparedCrossServerMobs(false, null, List.of(), List.of(), List.of());
      }
      boolean wasRiding = captured.vehicle() != null && player.isInsideVehicle();
      if (wasRiding) {
         player.leaveVehicle();
      }
      for (Entity entity : captured.leashed()) {
         if (entity != null && entity.isValid()) {
            setLeashHolderSafe(entity, null);
         }
      }

      String safeSource = sourceServer == null ? "" : sourceServer;
      List<Entity> serializedEntities = new ArrayList<>();
      List<SerializedMob> serializedMobs = new ArrayList<>();
      UUID vehicleId = captured.vehicle() == null ? null : captured.vehicle().getUniqueId();
      boolean vehicleAlsoLeashed = false;
      if (vehicleId != null) {
         for (Entity e : captured.leashed()) {
            if (e != null && vehicleId.equals(e.getUniqueId())) {
               vehicleAlsoLeashed = true;
               break;
            }
         }
      }

      if (captured.vehicle() != null && captured.vehicle().isValid() && !captured.vehicle().isDead()) {
         SerializedMob sm = serializeEntity(
            captured.vehicle(),
            vehicleAlsoLeashed ? KIND_VEHICLE_LEASHED : KIND_VEHICLE,
            safeSource
         );
         if (sm != null) {
            serializedEntities.add(captured.vehicle());
            serializedMobs.add(sm);
         }
      }

      for (Entity entity : captured.leashed()) {
         if (entity == null || !entity.isValid() || entity.isDead()) {
            continue;
         }
         if (vehicleId != null && vehicleId.equals(entity.getUniqueId())) {
            continue;
         }
         SerializedMob sm = serializeEntity(entity, KIND_LEASHED, safeSource);
         if (sm != null) {
            serializedEntities.add(entity);
            serializedMobs.add(sm);
         }
      }

      return new PreparedCrossServerMobs(wasRiding, captured.vehicle(), captured.leashed(), serializedEntities, serializedMobs);
   }

   private static SerializedMob serializeEntity(Entity entity, String kind, String sourceServer) {
      try {
         EntitySnapshot snapshot = entity.createSnapshot();
         if (snapshot == null) {
            return null;
         }
         String nbt = snapshot.getAsString();
         if (nbt == null || nbt.isBlank()) {
            return null;
         }
         double width = Math.max(0.5, entity.getWidth());
         double height = Math.max(0.5, entity.getHeight());
         return new SerializedMob(kind, entity.getType().name(), width, height, nbt, sourceServer);
      } catch (RuntimeException ignored) {
         return null;
      }
   }

   /** Entfernt alle erfolgreich in der Datenbank gespeicherten Mobs auf dem Quell-Server (Anti-Dupe). */
   static void removePreparedMobsAfterCommit(PreparedCrossServerMobs prepared) {
      if (prepared == null) {
         return;
      }
      for (Entity entity : prepared.serializedEntities()) {
         if (entity != null && entity.isValid()) {
            setLeashHolderSafe(entity, null);
            entity.remove();
         }
      }
   }

   /** Stellt Reittier & Leinen wieder her, falls der DB-Transfer abgebrochen werden musste. */
   static void restorePreparedMobsOnFailure(Player player, PreparedCrossServerMobs prepared) {
      if (player == null || !player.isOnline() || prepared == null) {
         return;
      }
      if (prepared.wasRiding() && prepared.vehicle() != null && prepared.vehicle().isValid() && !prepared.vehicle().isDead()) {
         prepared.vehicle().addPassenger(player);
      }
      for (Entity entity : prepared.leashed()) {
         if (entity != null && entity.isValid() && !entity.isDead()) {
            setLeashHolderSafe(entity, player);
         }
      }
   }

   record SpawnCrossServerResult(int spawnedCount, List<SerializedMob> failedMobs) {
      boolean hasFailures() {
         return this.failedMobs != null && !this.failedMobs.isEmpty();
      }
   }

   /**
    * Spawnt aus der Datenbank abgerufene Cross-Server-Mobs hitboxesicher am Zielort,
    * setzt den Spieler wieder aufs Reittier und leint alle angeleinten Mobs erneut an.
    * Gibt alle fehlgeschlagenen Mobs zurück, damit sie verlustfrei an den Quell-Server
    * zurückgelegt werden können.
    */
   static SpawnCrossServerResult spawnCrossServerMobs(Plugin plugin, Player player, Location destination, List<SerializedMob> mobs, Consumer<String> feedbackSender) {
      if (mobs == null || mobs.isEmpty()) {
         return new SpawnCrossServerResult(0, List.of());
      }
      if (player == null || !player.isOnline() || destination == null || destination.getWorld() == null) {
         return new SpawnCrossServerResult(0, new ArrayList<>(mobs));
      }
      Location targetCopy = destination.clone();
      loadSurroundingChunks(targetCopy, 1);
      Set<Long> reservedCenters = new HashSet<>();
      List<SerializedMob> ordered = new ArrayList<>(mobs);
      ordered.sort(Comparator.comparingInt(m -> m.isVehicle() ? 0 : 1));

      int spawnedCount = 0;
      List<SerializedMob> failedMobs = new ArrayList<>();
      String sourceServer = "";

      for (SerializedMob mob : ordered) {
         if (mob == null || !mob.isValid()) {
            if (mob != null) {
               failedMobs.add(mob);
            }
            continue;
         }
         if (sourceServer.isEmpty() && mob.sourceServer() != null && !mob.sourceServer().isBlank()) {
            sourceServer = mob.sourceServer();
         }
         boolean flying = isFlyingEntityTypeName(mob.entityType());
         boolean aquatic = isAquaticEntityTypeName(mob.entityType());
         Location safeLoc = findNearestSafeMobSpot(targetCopy, mob.width(), mob.height(), flying, aquatic, reservedCenters);
         if (safeLoc == null) {
            // Beim Cross-Server-Transfer Fallback am Spieler (bei fliegenden Mobs +1 Block höher), damit kein Mob verloren geht
            safeLoc = targetCopy.clone();
            if (flying) {
               safeLoc.add(0.0, 1.0, 0.0);
            }
            safeLoc.setYaw(player.getLocation().getYaw());
            safeLoc.setPitch(0.0f);
         } else {
            safeLoc.setYaw(player.getLocation().getYaw());
            safeLoc.setPitch(0.0f);
         }

         loadSurroundingChunks(safeLoc, mob.width() >= 2.0 ? 1 : 0);

         try {
            Entity spawned;
            ALLOWING_RESTORE_SPAWN.set(Boolean.TRUE);
            try {
               EntitySnapshot snapshot = Bukkit.getEntityFactory().createEntitySnapshot(mob.snapshotNbt());
               spawned = snapshot.createEntity(safeLoc);
            } finally {
               ALLOWING_RESTORE_SPAWN.set(Boolean.FALSE);
            }
            if (spawned == null || !spawned.isValid()) {
               failedMobs.add(mob);
               if (plugin != null) {
                  plugin.getLogger().warning("[Mob-Teleport] Cross-Server-Mob (" + mob.entityType() + ") war nach createEntity ungültig bei "
                     + safeLoc.getWorld().getName() + " " + safeLoc.getBlockX() + "," + safeLoc.getBlockY() + "," + safeLoc.getBlockZ()
                     + " (spawned=" + (spawned != null) + ", chunkLoaded=" + safeLoc.getChunk().isLoaded() + ").");
               }
               continue;
            }
            spawnedCount++;
            reservedCenters.add(packBlockPos(safeLoc.getBlockX(), safeLoc.getBlockY(), safeLoc.getBlockZ()));

            if (mob.isVehicle()) {
               if (player.isOnline() && player.getWorld().equals(safeLoc.getWorld())
                  && player.getLocation().distanceSquared(safeLoc) <= 100.0) {
                  player.teleport(safeLoc);
                  spawned.addPassenger(player);
               }
            }
            if (mob.isLeashed() && player.isOnline() && spawned.getWorld().equals(player.getWorld())) {
               setLeashHolderSafe(spawned, player);
            }
         } catch (RuntimeException exception) {
            failedMobs.add(mob);
            if (plugin != null) {
               plugin.getLogger().warning("[Mob-Teleport] Cross-Server-Mob (" + mob.entityType() + ") konnte nicht gespawnt werden: " + exception.getMessage());
            }
         }
      }

      if (feedbackSender != null) {
         String fromSuffix = sourceServer.isEmpty() ? "" : " &avon &e" + sourceServer;
         if (spawnedCount > 0 && failedMobs.isEmpty()) {
            feedbackSender.accept("&a+ &e" + spawnedCount + " &aMob(s) wurden sicher" + fromSuffix + " &amitgebracht.");
         } else if (spawnedCount > 0) {
            feedbackSender.accept("&a+ &e" + spawnedCount + " &aMob(s)" + fromSuffix + " &amitgebracht &8(&e" + failedMobs.size() + " &ckonnten hier nicht spawnen — wurden sicher für die Rückkehr gespeichert&8).");
         } else if (!failedMobs.isEmpty()) {
            String returnHint = sourceServer.isEmpty() ? "deinem Quell-Server" : "&e" + sourceServer;
            feedbackSender.accept("&cDein(e) Mob(s) (&e" + failedMobs.size() + "&c) konnten auf diesem Server nicht gespawnt werden — sie wurden sicher für deine Rückkehr auf " + returnHint + " &cgespeichert!");
         }
      }
      return new SpawnCrossServerResult(spawnedCount, failedMobs);
   }

   private static void loadSurroundingChunks(Location center, int chunkRadius) {
      if (center == null || center.getWorld() == null) {
         return;
      }
      World world = center.getWorld();
      int cx = center.getBlockX() >> 4;
      int cz = center.getBlockZ() >> 4;
      for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
         for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
            world.getChunkAt(cx + dx, cz + dz).load(true);
         }
      }
   }

   /** Sucht im kleinstmöglichen Radius rund um center eine freie Position, in die die volle Hitbox des Mobs passt. */
   static Location findNearestSafeMobSpot(Location center, Entity entity, Set<Long> reservedCenters) {
      if (center == null || center.getWorld() == null || entity == null) {
         return null;
      }
      double width = Math.max(0.5, entity.getWidth());
      double height = Math.max(0.5, entity.getHeight());
      boolean flying = isFlyingMob(entity);
      boolean aquatic = (entity instanceof WaterMob) || (entity instanceof Boat) || isAquaticEntityTypeName(entity.getType().name());
      return findNearestSafeMobSpot(center, width, height, flying, aquatic, reservedCenters);
   }

   /** Hitbox-sichere Positionssuche anhand von Breite, Höhe und Mob-Typ (auch vor dem Spawn aus DB-Daten nutzbar). */
   static Location findNearestSafeMobSpot(Location center, double width, double height, boolean flying, boolean aquatic, Set<Long> reservedCenters) {
      if (center == null || center.getWorld() == null) {
         return null;
      }
      World world = center.getWorld();
      double safeWidth = Math.max(0.5, width);
      double safeHeight = Math.max(0.5, height);

      double halfW = computeClearanceHalfWidth(safeWidth);
      double fullH = computeClearanceHeight(safeHeight);
      int maxRadius = safeWidth >= 2.0 ? LARGE_MOB_MAX_RADIUS : DEFAULT_MAX_RADIUS;
      int[] yOffsets = flying
         ? new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, -1, -2}
         : new int[]{0, 1, -1, 2, -2, 3, -3, 4, -4};

      int baseX = center.getBlockX();
      int baseY = center.getBlockY();
      int baseZ = center.getBlockZ();
      int minWorldY = world.getMinHeight() + 1;
      int maxWorldY = world.getMaxHeight() - (int) Math.ceil(fullH) - 1;
      boolean evenLarge = safeWidth >= 2.0 && Math.abs(safeWidth - Math.rint(safeWidth)) < 0.05 && (((int) Math.rint(safeWidth)) % 2 == 0);

      List<int[]> spiral = generateSortedSpiralOffsets(maxRadius);
      for (int[] xz : spiral) {
         int cxBlock = baseX + xz[0];
         int czBlock = baseZ + xz[1];
         double cx = evenLarge ? cxBlock : (cxBlock + 0.5);
         double cz = evenLarge ? czBlock : (czBlock + 0.5);

         for (int dy : yOffsets) {
            int cyBlock = baseY + dy;
            if (cyBlock < minWorldY || cyBlock > maxWorldY) {
               continue;
            }
            if (reservedCenters != null && reservedCenters.contains(packBlockPos(cxBlock, cyBlock, czBlock))) {
               continue;
            }

            int minX = (int) Math.floor(cx - halfW + 0.01);
            int maxX = (int) Math.floor(cx + halfW - 0.01);
            int minZ = (int) Math.floor(cz - halfW + 0.01);
            int maxZ = (int) Math.floor(cz + halfW - 0.01);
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
      if (entityWidth >= 2.0) {
         // Große Mobs (z. B. Happy Ghast 4x4) exakt nach ihrer echten Hitbox prüfen (4x4 statt aufgeblasener 5x5)
         return entityWidth / 2.0;
      }
      return Math.max(0.35, entityWidth / 2.0) + 0.1;
   }

   static double computeClearanceHeight(double entityHeight) {
      if (entityHeight >= 2.0) {
         return entityHeight;
      }
      return Math.max(0.6, entityHeight) + 0.05;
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

   static boolean isAquaticEntityTypeName(String typeName) {
      if (typeName == null || typeName.isBlank()) {
         return false;
      }
      String upper = typeName.toUpperCase(Locale.ROOT);
      return upper.contains("BOAT")
         || upper.contains("RAFT")
         || upper.contains("SQUID")
         || upper.contains("GUARDIAN")
         || upper.equals("DOLPHIN")
         || upper.equals("TURTLE")
         || upper.equals("AXOLOTL")
         || upper.equals("COD")
         || upper.equals("SALMON")
         || upper.equals("PUFFERFISH")
         || upper.equals("TROPICAL_FISH")
         || upper.equals("TADPOLE")
         || upper.contains("NAUTILUS");
   }

   static boolean isCrossServerMobTargetAllowed(boolean enabled, List<String> blockedServers, String targetServer) {
      if (!enabled || targetServer == null || targetServer.isBlank()) {
         return false;
      }
      if (blockedServers == null || blockedServers.isEmpty()) {
         return true;
      }
      String trimmedTarget = targetServer.trim();
      for (String blocked : blockedServers) {
         if (blocked != null && blocked.trim().equalsIgnoreCase(trimmedTarget)) {
            return false;
         }
      }
      return true;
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
