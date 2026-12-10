package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Lightweight movement and suspicious ore-mining checks. */
public final class AntiCheatFeature extends FeatureModule implements Listener {
   private static final String ALERT_PERMISSION = "system.anticheat.alerts";
   private static final String BYPASS_PERMISSION = "system.anticheat.bypass";
   private static final double DEFAULT_MAX_HORIZONTAL_STEP = 2.5D;
   private static final int DEFAULT_ALERT_THRESHOLD = 3;
   private static final double DEFAULT_CLUSTER_DISTANCE = 5.0D;
   private static final double DEFAULT_MAX_TARGET_DISTANCE = 6.0D;
   private static final long MOVEMENT_GRACE_MILLIS = 2500L;
   private static final long MOVEMENT_WARNING_COOLDOWN_MILLIS = 5000L;
   private static final long MOVEMENT_VIOLATION_WINDOW_MILLIS = 2000L;
   private static final double[][] ORE_SAMPLE_OFFSETS = {
      {0.5D, 0.5D, 0.5D},
      {0.5D, 0.99D, 0.5D},
      {0.5D, 0.01D, 0.5D},
      {0.99D, 0.5D, 0.5D},
      {0.01D, 0.5D, 0.5D},
      {0.5D, 0.5D, 0.99D},
      {0.5D, 0.5D, 0.01D}
   };
   private final Map<UUID, Deque<OreSuspicion>> recentOreSuspicions = new HashMap<>();
   private final Map<UUID, Long> lastAlertAt = new HashMap<>();
   private final Map<UUID, Long> movementGraceUntil = new HashMap<>();
   private final Map<UUID, Long> lastMoveViolationAt = new HashMap<>();
   private final Map<UUID, Integer> consecutiveMoveViolations = new HashMap<>();
   private final Map<UUID, Long> lastMoveWarningAt = new HashMap<>();

   public AntiCheatFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "anticheat");
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
   }

   private boolean isWorldDisabled(Player player) {
      List<String> disabled = this.config.getStringList("disabled-worlds");
      if (disabled.isEmpty()) {
         return false;
      }
      String name = player.getWorld().getName();
      for (String entry : disabled) {
         if (entry != null && name.equalsIgnoreCase(entry.trim())) {
            return true;
         }
      }
      return false;
   }

   private void grantMovementGrace(UUID playerId) {
      this.movementGraceUntil.put(playerId, System.currentTimeMillis() + MOVEMENT_GRACE_MILLIS);
      this.consecutiveMoveViolations.remove(playerId);
   }

   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onDamage(EntityDamageEvent event) {
      if (this.isEnabled() && event.getEntity() instanceof Player player) {
         this.grantMovementGrace(player.getUniqueId());
      }
   }

   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onVelocity(PlayerVelocityEvent event) {
      if (this.isEnabled()) {
         this.grantMovementGrace(event.getPlayer().getUniqueId());
      }
   }

   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onTeleport(PlayerTeleportEvent event) {
      if (this.isEnabled()) {
         this.grantMovementGrace(event.getPlayer().getUniqueId());
      }
   }

   @EventHandler(ignoreCancelled = true)
   public void onMove(PlayerMoveEvent event) {
      if (!this.isEnabled() || !this.config.getBoolean("movement.enabled", true)
            || event instanceof PlayerTeleportEvent) {
         return;
      }

      Player player = event.getPlayer();
      if (player.isOp() || this.hasFeaturePermission(player, BYPASS_PERMISSION)
            || player.isFlying() || player.getAllowFlight()
            || player.getGameMode() == GameMode.CREATIVE
            || player.getGameMode() == GameMode.SPECTATOR
            || player.isInsideVehicle() || player.isGliding() || player.isRiptiding()
            || this.isWorldDisabled(player)) {
         if (player.isGliding() || player.isRiptiding()) {
            this.grantMovementGrace(player.getUniqueId());
         }
         return;
      }

      long now = System.currentTimeMillis();
      Long graceUntil = this.movementGraceUntil.get(player.getUniqueId());
      if (graceUntil != null && now < graceUntil) {
         return;
      }

      Location from = event.getFrom();
      Location to = event.getTo();
      if (to == null || from.getWorld() == null || to.getWorld() == null
            || !from.getWorld().equals(to.getWorld())) {
         return;
      }

      // Falling, jumping and knockback change Y and must not count as fly evidence.
      double dx = to.getX() - from.getX();
      double dz = to.getZ() - from.getZ();
      double maxStep = Math.max(0.5D, this.config.getDouble("movement.max-horizontal-step", DEFAULT_MAX_HORIZONTAL_STEP));
      if (dx * dx + dz * dz > maxStep * maxStep) {
         UUID id = player.getUniqueId();
         long prevViolation = this.lastMoveViolationAt.getOrDefault(id, 0L);
         int count = (now - prevViolation <= MOVEMENT_VIOLATION_WINDOW_MILLIS)
            ? this.consecutiveMoveViolations.getOrDefault(id, 0) + 1
            : 1;
         this.lastMoveViolationAt.put(id, now);
         this.consecutiveMoveViolations.put(id, count);
         if (count >= 2 && now - this.lastMoveWarningAt.getOrDefault(id, 0L) >= MOVEMENT_WARNING_COOLDOWN_MILLIS) {
            this.lastMoveWarningAt.put(id, now);
            this.consecutiveMoveViolations.put(id, 0);
            this.send(player, this.config.getString("messages.movement-warning", "&c[AntiCheat] Ungewöhnlich schnelle Bewegung erkannt."));
            this.plugin.getLogger().warning("Ungewöhnlich große horizontale Bewegung bei " + player.getName() + ".");
         }
      }
   }

   @EventHandler(ignoreCancelled = true)
   public void onOreBreak(BlockBreakEvent event) {
      if (!this.isEnabled() || !this.config.getBoolean("xray.enabled", true)) {
         return;
      }

      Player player = event.getPlayer();
      if (player.isOp() || this.hasFeaturePermission(player, BYPASS_PERMISSION)
            || player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR
            || this.isWorldDisabled(player)
            || !isTrackedOre(event.getBlock().getType())) {
         return;
      }
      OneClickFeature oneClick = this.plugin.getOneClickFeature();
      if (oneClick != null && oneClick.isAntiCheatExempt(player.getUniqueId())) {
         return;
      }

      Block ore = event.getBlock();
      Location eye = player.getEyeLocation();
      if (eye.getWorld() == null || !eye.getWorld().equals(ore.getWorld())) {
         return;
      }
      double distance = eye.distance(ore.getLocation().add(0.5D, 0.5D, 0.5D));
      double maxTargetDistance = Math.max(1.0D, this.config.getDouble("xray.max-target-distance", DEFAULT_MAX_TARGET_DISTANCE));
      if (distance > maxTargetDistance) {
         return;
      }

      // Check multiple points on the ore block (center and all 6 faces) so legitimate corner/edge mining does not false-positive.
      if (hasLineOfSightToOre(eye, ore, maxTargetDistance)) {
         return;
      }

      recordSuspicion(player, ore);
   }

   private static boolean hasLineOfSightToOre(Location eye, Block ore, double maxTargetDistance) {
      RayTraceResult lookRay = ore.getWorld().rayTraceBlocks(
         eye, eye.getDirection(), maxTargetDistance + 0.5D, FluidCollisionMode.NEVER, true);
      if (lookRay == null || lookRay.getHitBlock() == null || sameBlock(lookRay.getHitBlock(), ore)) {
         return true;
      }
      Vector eyeVec = eye.toVector();
      for (double[] offset : ORE_SAMPLE_OFFSETS) {
         Vector target = new Vector(ore.getX() + offset[0], ore.getY() + offset[1], ore.getZ() + offset[2]);
         Vector dir = target.clone().subtract(eyeVec);
         double len = dir.length();
         if (len < 1.0E-4D) {
            return true;
         }
         RayTraceResult ray = ore.getWorld().rayTraceBlocks(
            eye, dir.normalize(), len + 0.25D, FluidCollisionMode.NEVER, true);
         if (ray == null || ray.getHitBlock() == null || sameBlock(ray.getHitBlock(), ore)) {
            return true;
         }
      }
      return false;
   }

   @EventHandler
   public void onQuit(PlayerQuitEvent event) {
      UUID id = event.getPlayer().getUniqueId();
      this.recentOreSuspicions.remove(id);
      this.lastAlertAt.remove(id);
      this.movementGraceUntil.remove(id);
      this.lastMoveViolationAt.remove(id);
      this.consecutiveMoveViolations.remove(id);
      this.lastMoveWarningAt.remove(id);
   }

   private void recordSuspicion(Player player, Block ore) {
      long now = System.currentTimeMillis();
      long windowMillis = Math.max(10L, this.config.getLong("xray.window-seconds", 600L)) * 1000L;
      double clusterDistance = Math.max(1.0D, this.config.getDouble("xray.cluster-distance-blocks", DEFAULT_CLUSTER_DISTANCE));
      double clusterDistanceSquared = clusterDistance * clusterDistance;
      Deque<OreSuspicion> points = this.recentOreSuspicions.computeIfAbsent(player.getUniqueId(), ignored -> new ArrayDeque<>());
      points.removeIf(point -> now - point.timestamp > windowMillis);

      UUID worldId = ore.getWorld().getUID();
      int ox = ore.getX();
      int oy = ore.getY();
      int oz = ore.getZ();
      for (OreSuspicion point : points) {
         if (point.world.equals(worldId) && point.distanceSquared(ox, oy, oz) <= clusterDistanceSquared) {
            return; // Several blocks from one vein count as one suspicious find.
         }
      }

      points.addLast(new OreSuspicion(worldId, ox, oy, oz, now));
      int threshold = Math.max(1, this.config.getInt("xray.alert-threshold", DEFAULT_ALERT_THRESHOLD));
      if (points.size() < threshold) {
         return;
      }

      long cooldownMillis = Math.max(0L, this.config.getLong("xray.alert-cooldown-seconds", 60L)) * 1000L;
      long lastAlert = this.lastAlertAt.getOrDefault(player.getUniqueId(), 0L);
      if (now - lastAlert < cooldownMillis) {
         return;
      }

      this.lastAlertAt.put(player.getUniqueId(), now);
      String message = this.text("messages.xray-alert",
            "&cX-Ray-Verdacht: &f%player% &7hat mehrere Erze ohne freie Sicht abgebaut (&e%count%&7 Funde).");
      message = message.replace("%player%", player.getName()).replace("%count%", Integer.toString(points.size()));
      for (Player online : this.plugin.getServer().getOnlinePlayers()) {
         if (online.isOp() || this.hasFeaturePermission(online, ALERT_PERMISSION)) {
            this.send(online, message);
         }
      }
      this.plugin.getLogger().warning("X-Ray-Verdacht bei " + player.getName() + ": " + points.size()
            + " voneinander entfernte Erzfunde ohne Sichtlinie innerhalb von "
            + this.config.getLong("xray.window-seconds", 600L) + " Sekunden.");
      points.clear();
   }

   private static boolean isTrackedOre(Material material) {
      return material.name().endsWith("_ORE") || material == Material.ANCIENT_DEBRIS;
   }

   private static boolean sameBlock(Block first, Block second) {
      return first.getWorld().equals(second.getWorld()) && first.getX() == second.getX()
            && first.getY() == second.getY() && first.getZ() == second.getZ();
   }

   public void reloadFeature() {
      this.reload();
      this.clearState();
   }

   public void shutdownFeature() {
      this.clearState();
   }

   private void clearState() {
      this.recentOreSuspicions.clear();
      this.lastAlertAt.clear();
      this.movementGraceUntil.clear();
      this.lastMoveViolationAt.clear();
      this.consecutiveMoveViolations.clear();
      this.lastMoveWarningAt.clear();
   }

   private record OreSuspicion(UUID world, int x, int y, int z, long timestamp) {
      double distanceSquared(int ox, int oy, int oz) {
         double dx = this.x - ox;
         double dy = this.y - oy;
         double dz = this.z - oz;
         return dx * dx + dy * dy + dz * dz;
      }
   }
}
