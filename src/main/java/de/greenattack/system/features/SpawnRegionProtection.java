package de.greenattack.system.features;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

/**
 * WorldGuard-basierter Region-Spawn-Schutz (ohne harte WorldGuard-Compile-Abhängigkeit & ohne NMS).
 *
 * <p>Schützt Spieler in Sky-Lobbys / Air-Worlds, indem beim Herausfallen <b>nach unten</b>
 * (unterhalb von {@code minY} der konfigurierten WorldGuard-Region, Standard: {@code "spawn"})
 * automatisch ein sicherer Rückteleport zum {@code /spawn} ausgelöst wird.
 * Das Verlassen nach oben, links, rechts, vorne oder hinten bleibt vollständig unberührt.
 */
public final class SpawnRegionProtection {

   public static final String DEFAULT_REGION_NAME = "spawn";

   private SpawnRegionProtection() {
   }

   public record RegionEvaluation(
      String regionName,
      int minY,
      int maxY,
      boolean fromInsideRegion,
      boolean toHorizontallyInsideRegion
   ) {
   }

   /** Normalisiert den konfigurierten WorldGuard-Regionsnamen (Fallback auf {@code "spawn"}). */
   public static String normalizeRegionName(String configured) {
      if (configured == null || configured.isBlank()) {
         return DEFAULT_REGION_NAME;
      }
      return configured.trim();
   }

   /**
    * Reine Geometrie-Prüfung: Soll der Spieler zum Spawn gerettet werden?
    *
    * <p>Löst <b>ausschließlich</b> beim Fallen nach unten ({@code toY < regionMinY - yOffset}) aus,
    * sofern sich der Spieler horizontal innerhalb der Region befindet oder unmittelbar aus der Region
    * durch deren Untergrenze gefallen ist. Verlassen nach oben, links, rechts, vorne oder hinten
    * sowie Aufenthalt unterhalb von {@code minY} weit außerhalb der Region liefern immer {@code false}.
    */
   public static boolean shouldRescueOnFall(
      double toY,
      double regionMinY,
      double yOffset,
      boolean fromInsideRegion,
      boolean toHorizontallyInsideRegion
   ) {
      double safeOffset = Double.isFinite(yOffset) ? Math.max(0.0, yOffset) : 0.0;
      double triggerY = regionMinY - safeOffset;
      if (toY >= triggerY) {
         return false;
      }
      return toHorizontallyInsideRegion || fromInsideRegion;
   }

   /**
    * Prüft per Reflection gegen die laufende WorldGuard-7-API, ob die konfigurierte Region
    * in der Zielwelt existiert und liefert {@code minY}, {@code maxY} sowie die Positionsprüfung.
    * Gibt {@link Optional#empty()} zurück, wenn WorldGuard nicht installiert/aktiv ist oder die Region fehlt.
    */
   public static Optional<RegionEvaluation> evaluateWorldGuardRegion(
      World world,
      String regionName,
      Location from,
      Location to
   ) {
      if (world == null || to == null) {
         return Optional.empty();
      }
      Plugin wgPlugin = Bukkit.getPluginManager().getPlugin("WorldGuard");
      if (wgPlugin == null || !wgPlugin.isEnabled()) {
         return Optional.empty();
      }
      String normalized = normalizeRegionName(regionName);
      try {
         ClassLoader loader = wgPlugin.getClass().getClassLoader();
         Class<?> worldGuardClass = Class.forName("com.sk89q.worldguard.WorldGuard", true, loader);
         Object wgInstance = worldGuardClass.getMethod("getInstance").invoke(null);
         Object platform = wgInstance.getClass().getMethod("getPlatform").invoke(wgInstance);
         Object container = platform.getClass().getMethod("getRegionContainer").invoke(platform);

         Class<?> bukkitAdapterClass = Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter", true, loader);
         Object weWorld = bukkitAdapterClass.getMethod("adapt", World.class).invoke(null, world);
         if (weWorld == null) {
            return Optional.empty();
         }

         Object regionManager = invokeSingleArg(container, "get", weWorld);
         if (regionManager == null) {
            return Optional.empty();
         }

         Object region = invokeSingleArg(regionManager, "getRegion", normalized);
         if (region == null) {
            String lower = normalized.toLowerCase(Locale.ROOT);
            if (!lower.equals(normalized)) {
               region = invokeSingleArg(regionManager, "getRegion", lower);
            }
         }
         if (region == null) {
            return Optional.empty();
         }

         Object minPoint = region.getClass().getMethod("getMinimumPoint").invoke(region);
         Object maxPoint = region.getClass().getMethod("getMaximumPoint").invoke(region);
         int minY = readBlockVectorY(minPoint);
         int maxY = readBlockVectorY(maxPoint);

         boolean toHorizInside = containsPoint(region, to.getBlockX(), minY, to.getBlockZ());
         boolean fromInside = false;
         if (from != null && from.getWorld() != null && from.getWorld().equals(world)) {
            fromInside = containsPoint(region, from.getBlockX(), from.getBlockY(), from.getBlockZ());
         }

         return Optional.of(new RegionEvaluation(normalized, minY, maxY, fromInside, toHorizInside));
      } catch (Throwable ignored) {
         return Optional.empty();
      }
   }

   private static Object invokeSingleArg(Object target, String methodName, Object arg) throws ReflectiveOperationException {
      if (target == null || arg == null) {
         return null;
      }
      for (Method m : target.getClass().getMethods()) {
         if (m.getName().equals(methodName) && m.getParameterCount() == 1
            && m.getParameterTypes()[0].isAssignableFrom(arg.getClass())) {
            return m.invoke(target, arg);
         }
      }
      throw new NoSuchMethodException(target.getClass().getName() + "#" + methodName + "(" + arg.getClass().getName() + ")");
   }

   private static int readBlockVectorY(Object blockVector) throws ReflectiveOperationException {
      if (blockVector == null) {
         throw new IllegalArgumentException("BlockVector3 is null");
      }
      Class<?> cls = blockVector.getClass();
      try {
         return ((Number) cls.getMethod("y").invoke(blockVector)).intValue();
      } catch (NoSuchMethodException ignored) {
         return ((Number) cls.getMethod("getBlockY").invoke(blockVector)).intValue();
      }
   }

   private static boolean containsPoint(Object region, int x, int y, int z) throws ReflectiveOperationException {
      Method m = region.getClass().getMethod("contains", int.class, int.class, int.class);
      Object res = m.invoke(region, x, y, z);
      return Boolean.TRUE.equals(res);
   }
}
