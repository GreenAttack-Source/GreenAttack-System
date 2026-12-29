package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;

final class SpawnerBreakTest {

   @Test
   void featureToggleAndSilkTouchRulesWork() {
      // Feature aus -> niemals droppen
      assertFalse(SpawnerBreakFeature.shouldHandleBreak(false, true, true, true));
      // Ohne Behutsamkeit -> normaler Vanilla-Abbau (kein Drop)
      assertFalse(SpawnerBreakFeature.shouldHandleBreak(true, true, true, false));
      // Mit Behutsamkeit + Spitzhacke -> erlaubt
      assertTrue(SpawnerBreakFeature.shouldHandleBreak(true, true, true, true));
      // Mit Behutsamkeit ohne Spitzhacke: je nach require-pickaxe
      assertFalse(SpawnerBreakFeature.shouldHandleBreak(true, true, false, true));
      assertTrue(SpawnerBreakFeature.shouldHandleBreak(true, false, false, true));
   }

   @Test
   void customPermissionToggleWorksAsExpected() {
      Set<String> noPerms = Set.of();
      Set<String> customPerms = Set.of("mein.custom.spawner.break");

      // require-permission: false -> auch ohne Rechte erlaubt
      assertTrue(SpawnerBreakFeature.hasRequiredPermission(false, "mein.custom.spawner.break", noPerms::contains));

      // require-permission: true -> prüft exakt die frei konfigurierbare Permission
      assertFalse(SpawnerBreakFeature.hasRequiredPermission(true, "mein.custom.spawner.break", noPerms::contains));
      assertTrue(SpawnerBreakFeature.hasRequiredPermission(true, "mein.custom.spawner.break", customPerms::contains));
      assertFalse(SpawnerBreakFeature.hasRequiredPermission(true, "system.spawnerbreak", customPerms::contains));

      // Whitespace um die konfigurierte Permission wird sauber getrimmt
      assertTrue(SpawnerBreakFeature.hasRequiredPermission(true, "  mein.custom.spawner.break  ", customPerms::contains));
   }

   @Test
   void pickaxeDetectionAndGermanMobNamesWork() {
      assertTrue(SpawnerBreakFeature.isPickaxeMaterial(Material.NETHERITE_PICKAXE));
      assertTrue(SpawnerBreakFeature.isPickaxeMaterial(Material.DIAMOND_PICKAXE));
      assertTrue(SpawnerBreakFeature.isPickaxeMaterial(Material.IRON_PICKAXE));
      assertFalse(SpawnerBreakFeature.isPickaxeMaterial(Material.DIAMOND_SHOVEL));
      assertFalse(SpawnerBreakFeature.isPickaxeMaterial(Material.AIR));
      assertFalse(SpawnerBreakFeature.isPickaxeMaterial(null));

      assertEquals("Zombie", SpawnerBreakFeature.formatMobDisplayName(EntityType.ZOMBIE));
      assertEquals("Skelett", SpawnerBreakFeature.formatMobDisplayName(EntityType.SKELETON));
      assertEquals("Lohe", SpawnerBreakFeature.formatMobDisplayName(EntityType.BLAZE));
      assertEquals("Höhlenspinne", SpawnerBreakFeature.formatMobDisplayName(EntityType.CAVE_SPIDER));
      assertEquals("Leerer", SpawnerBreakFeature.formatMobDisplayName(null));
   }
}
