package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.*;

import de.greenattack.system.features.KristallShopEngine.ActiveBooster;
import de.greenattack.system.features.KristallShopEngine.BoosterType;
import de.greenattack.system.features.KristallShopEngine.RotatingOffer;
import de.greenattack.system.features.KristallShopEngine.RotationMode;
import de.greenattack.system.features.KristallShopEngine.UpgradeType;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

final class KristallShopEngineTest {

   @Test
   void upgradePricesScaleMonotonicallyAndNeverOverflow() {
      long lvl0 = KristallShopEngine.calculateUpgradePrice(350L, 1.45, 0);
      long lvl1 = KristallShopEngine.calculateUpgradePrice(350L, 1.45, 1);
      long lvl2 = KristallShopEngine.calculateUpgradePrice(350L, 1.45, 2);
      long lvl5 = KristallShopEngine.calculateUpgradePrice(350L, 1.45, 5);
      assertEquals(350L, lvl0);
      assertTrue(lvl1 > lvl0);
      assertTrue(lvl2 > lvl1);
      assertTrue(lvl5 > lvl2);

      long extreme = KristallShopEngine.calculateUpgradePrice(500L, 2.0, 500);
      assertEquals(1_000_000_000_000L, extreme);
   }

   @Test
   void boosterStackingExtendsDurationAndPreservesHigherMultiplier() {
      long t0 = 1_000_000L;
      ActiveBooster first = KristallShopEngine.stackBooster(null, BoosterType.GLOBAL_XP, 1.5, 30, "Alex", t0);
      assertTrue(first.isActiveAt(t0));
      assertEquals(1800L, first.remainingSeconds(t0));

      // Nach 10 Minuten stackt ein zweiter Spieler +30 Min mit 1.25x -> Dauer verlängert sich, 1.5x bleibt erhalten!
      long t1 = t0 + 10 * 60_000L;
      ActiveBooster stacked = KristallShopEngine.stackBooster(first, BoosterType.GLOBAL_XP, 1.25, 30, "Tobias", t1);
      assertEquals(1.5, stacked.multiplier(), 0.0001);
      assertEquals(50 * 60L, stacked.remainingSeconds(t1));
      assertEquals("Tobias", stacked.triggeredBy());
   }

   @Test
   void rotatingShopSelectionIsDeterministicAcrossServersAndChangesPerPeriod() {
      List<RotatingOffer> pool = List.of(
         new RotatingOffer("a", "A", Material.BEACON, 500, 1, Material.BEACON, 1, List.of(), List.of()),
         new RotatingOffer("b", "B", Material.TRIDENT, 500, 1, Material.TRIDENT, 1, List.of(), List.of()),
         new RotatingOffer("c", "C", Material.SHULKER_BOX, 350, 2, Material.SHULKER_BOX, 2, List.of(), List.of()),
         new RotatingOffer("d", "D", Material.SPONGE, 250, 2, Material.SPONGE, 16, List.of(), List.of()),
         new RotatingOffer("e", "E", Material.TOTEM_OF_UNDYING, 400, 2, Material.TOTEM_OF_UNDYING, 2, List.of(), List.of()),
         new RotatingOffer("f", "F", Material.EXPERIENCE_BOTTLE, 200, 3, Material.EXPERIENCE_BOTTLE, 64, List.of(), List.of())
      );

      List<RotatingOffer> lobby = KristallShopEngine.pickRotationOffers(pool, "2026-W52", 0, 4);
      List<RotatingOffer> survival = KristallShopEngine.pickRotationOffers(pool, "2026-W52", 0, 4);
      assertEquals(4, lobby.size());
      assertEquals(lobby, survival, "Lobby und Survival müssen dieselbe Rotation erhalten");

      List<RotatingOffer> rerolled = KristallShopEngine.pickRotationOffers(pool, "2026-W52", 1, 4);
      assertEquals(4, rerolled.size());
      assertNotEquals(lobby, rerolled, "Manuelles Reset-Salt muss neue Reihenfolge/Auswahl erzeugen");
   }

   @Test
   void periodIdsCountdownAndUpgradeKeysWork() {
      ZonedDateTime sun = ZonedDateTime.of(2026, 12, 27, 13, 0, 0, 0, ZoneId.of("Europe/Berlin"));
      assertEquals("2026-W52", KristallShopEngine.currentPeriodId(sun, RotationMode.WEEKLY));
      assertEquals("2026-12", KristallShopEngine.currentPeriodId(sun, RotationMode.MONTHLY));
      assertEquals(11 * 3600L, KristallShopEngine.secondsUntilNextPeriod(sun, RotationMode.WEEKLY));
      assertTrue(KristallShopEngine.secondsUntilNextPeriod(sun, RotationMode.MONTHLY) > 4 * 86_400L);

      assertEquals(UpgradeType.EXTRA_CHUNKS, UpgradeType.fromKey("chunks"));
      assertEquals(UpgradeType.EXTRA_HOMES, UpgradeType.fromKey("homes"));
      assertEquals(UpgradeType.EXTRA_AH_SLOTS, UpgradeType.fromKey("ah"));
      assertNull(UpgradeType.fromKey("bp"));
      assertNull(UpgradeType.fromKey("backpack"));
      assertEquals("1.5x", KristallShopEngine.formatMultiplier(1.5));
      assertEquals("1.25x", KristallShopEngine.formatMultiplier(1.25));

      assertTrue(ECFeature.isEcCommandMessage("/ec"));
      assertTrue(ECFeature.isEcCommandMessage("/ENDERCHEST"));
      assertTrue(ECFeature.isEcCommandMessage("/essentials:ec"));
      assertTrue(ECFeature.isEcCommandMessage("/ga ec"));
      assertFalse(ECFeature.isEcCommandMessage("/ecsee Steve"));
      assertFalse(ECFeature.isEcCommandMessage("/eco balance"));

      assertArrayEquals(new int[]{22}, KristallShopFeature.centeredUpgradeSlots(1));
      assertArrayEquals(new int[]{21, 23}, KristallShopFeature.centeredUpgradeSlots(2));
      assertArrayEquals(new int[]{20, 22, 24}, KristallShopFeature.centeredUpgradeSlots(3));
      assertArrayEquals(new int[]{20, 21, 23, 24}, KristallShopFeature.centeredUpgradeSlots(4));
   }
}
