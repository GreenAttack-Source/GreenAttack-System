package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class SpawnRegionProtectionTest {

   @Test
   void rescuesOnlyWhenFallingBelowRegionMinY() {
      double minY = 50.0;

      // Innerhalb der Region X/Z unter minY gefallen -> Rettung zum /spawn!
      assertTrue(SpawnRegionProtection.shouldRescueOnFall(49.9, minY, 0.0, true, true));
      assertTrue(SpawnRegionProtection.shouldRescueOnFall(45.0, minY, 0.0, false, true));

      // Direkt aus der Region durch die Untergrenze gefallen -> Rettung zum /spawn!
      assertTrue(SpawnRegionProtection.shouldRescueOnFall(49.5, minY, 0.0, true, false));

      // Nach oben aus der Region heraus (z. B. Y = 210 > maxY) -> KEIN Teleport!
      assertFalse(SpawnRegionProtection.shouldRescueOnFall(210.0, minY, 0.0, true, true));

      // Nach links / rechts / vorne / hinten aus der Region heraus (Y >= minY) -> KEIN Teleport!
      assertFalse(SpawnRegionProtection.shouldRescueOnFall(70.0, minY, 0.0, true, false));
      assertFalse(SpawnRegionProtection.shouldRescueOnFall(50.0, minY, 0.0, true, true));

      // Weit außerhalb der Region unter minY (z. B. Höhle in Survival-Welt) -> KEIN Teleport!
      assertFalse(SpawnRegionProtection.shouldRescueOnFall(20.0, minY, 0.0, false, false));
   }

   @Test
   void respectsConfiguredYOffsetAndDefaultRegionName() {
      assertFalse(SpawnRegionProtection.shouldRescueOnFall(48.5, 50.0, 2.0, true, true));
      assertTrue(SpawnRegionProtection.shouldRescueOnFall(47.9, 50.0, 2.0, true, true));
      // Negatives Offset wird sicher auf 0 geklemmt
      assertTrue(SpawnRegionProtection.shouldRescueOnFall(49.9, 50.0, -5.0, true, true));

      assertEquals("spawn", SpawnRegionProtection.normalizeRegionName(null));
      assertEquals("spawn", SpawnRegionProtection.normalizeRegionName("   "));
      assertEquals("spawn", SpawnRegionProtection.normalizeRegionName("spawn"));
      assertEquals("lobby_spawn", SpawnRegionProtection.normalizeRegionName("  lobby_spawn  "));
   }
}
