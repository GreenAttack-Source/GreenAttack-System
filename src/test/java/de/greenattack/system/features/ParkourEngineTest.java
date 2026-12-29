package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.*;

import de.greenattack.system.features.ParkourEngine.BlockPos;
import de.greenattack.system.features.ParkourEngine.Bounds;
import de.greenattack.system.features.ParkourEngine.RankedEntry;
import de.greenattack.system.features.ParkourEngine.ScoreEntry;
import de.greenattack.system.features.ParkourEngine.SortMode;
import de.greenattack.system.features.ParkourEngine.TopPlaceholderQuery;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class ParkourEngineTest {

   @Test
   void jumpabilityRespectsMinecraftJumpPhysics() {
      BlockPos o = new BlockPos(0, 64, 0);
      assertTrue(ParkourEngine.isJumpable(o, new BlockPos(3, 64, 0)));
      assertTrue(ParkourEngine.isJumpable(o, new BlockPos(4, 64, 0)));
      assertFalse(ParkourEngine.isJumpable(o, new BlockPos(5, 64, 0)));

      assertTrue(ParkourEngine.isJumpable(o, new BlockPos(3, 65, 0)));
      assertTrue(ParkourEngine.isJumpable(o, new BlockPos(2, 65, 2)));
      assertFalse(ParkourEngine.isJumpable(o, new BlockPos(4, 65, 0)));

      assertTrue(ParkourEngine.isJumpable(o, new BlockPos(4, 63, 1)));
      assertFalse(ParkourEngine.isJumpable(o, new BlockPos(5, 63, 0)));

      assertFalse(ParkourEngine.isJumpable(o, new BlockPos(1, 64, 0)));
      assertFalse(ParkourEngine.isJumpable(o, new BlockPos(0, 65, 0)));
      assertFalse(ParkourEngine.isJumpable(o, new BlockPos(2, 66, 0)));
   }

   @Test
   void endlessChainOf80JumpsStaysInsideBoundsAndIsJumpable() {
      Bounds bounds = Bounds.normalized(-12, 60, -12, 12, 78, 12);
      Random rng = new Random(42L);
      BlockPos current = new BlockPos(0, 65, 0);
      Set<BlockPos> obstacles = new HashSet<>();
      obstacles.add(new BlockPos(3, 65, 0));
      obstacles.add(new BlockPos(-3, 66, 1));

      for (int score = 0; score < 80; score++) {
         BlockPos next = ParkourEngine.pickNextJump(current, score, bounds, pos -> !obstacles.contains(pos), rng);
         assertNotNull(next, "Sprung " + score + " darf nicht fehlschlagen");
         assertTrue(bounds.contains(next.x(), next.y(), next.z()), "Block muss im 3D-Bereich liegen: " + next);
         assertFalse(obstacles.contains(next), "Hindernis darf nicht überschrieben werden");
         assertTrue(ParkourEngine.isJumpable(current, next),
            "Sprung muss machbar sein: " + current + " -> " + next);
         current = next;
      }
   }

   @Test
   void boundsEdgeSteersBackInside() {
      Bounds bounds = Bounds.normalized(0, 64, 0, 10, 72, 10);
      Random rng = new Random(1337L);
      BlockPos corner = new BlockPos(0, 64, 0);
      BlockPos next = ParkourEngine.pickNextJump(corner, 5, bounds, pos -> true, rng);
      assertNotNull(next);
      assertTrue(bounds.contains(next.x(), next.y(), next.z()));
      assertTrue(next.x() >= 0 && next.y() >= 64 && next.z() >= 0);
   }

   @Test
   void pickAirStartFindsAirBlockAndJumpableFirstTargetInsideArea() {
      Bounds airBox = Bounds.normalized(238, 188, 260, 280, 210, 301);
      Random rng = new Random(99L);
      ParkourEngine.AirStart start = ParkourEngine.pickAirStart(airBox, pos -> true, rng);
      assertNotNull(start, "Muss freien Luft-Startblock + 1. Sprungblock im Bereich finden");
      assertTrue(airBox.contains(start.startBlock().x(), start.startBlock().y(), start.startBlock().z()));
      assertTrue(airBox.contains(start.firstJump().x(), start.firstJump().y(), start.firstJump().z()));
      assertNotEquals(start.startBlock(), start.firstJump());
      assertTrue(ParkourEngine.isJumpable(start.startBlock(), start.firstJump()));
   }

   @Test
   void previewBlockNeverSpawnsInFrontOfPlayersNoseAndDifficultyScalesUp() {
      Bounds airBox = Bounds.normalized(-20, 60, -20, 20, 85, 20);
      Random rng = new Random(2026L);
      BlockPos current = new BlockPos(0, 70, 0);
      BlockPos next = ParkourEngine.pickNextJump(current, null, 0, airBox, pos -> true, rng);
      assertNotNull(next);

      double earlyDistSum = 0.0;
      int earlyCount = 0;
      double lateDistSum = 0.0;
      int lateCount = 0;

      for (int score = 0; score < 210; score++) {
         BlockPos preview = ParkourEngine.pickNextJump(next, current, score + 1, airBox, pos -> true, rng);
         assertNotNull(preview, "Vorschau-Block bei Sprung " + score + " darf nicht null sein");
         assertTrue(ParkourEngine.isSafePreviewBlock(current, next, preview),
            "Vorschau-Block darf nie vor der Nase oder im Sprungweg liegen: cur=" + current + " next=" + next + " prev=" + preview);
         double distFromPlayer = Math.hypot(preview.x() - current.x(), preview.z() - current.z());
         assertTrue(distFromPlayer >= 3.0, "Mindestabstand 3.0 vom Spielerblock verletzt: " + distFromPlayer);

         double jumpDist = Math.hypot(preview.x() - next.x(), preview.z() - next.z())
            + (preview.y() - next.y() == 1 ? 0.55 : 0.0);
         if (score < 14) {
            earlyDistSum += jumpDist;
            earlyCount++;
         } else if (score >= 165) {
            lateDistSum += jumpDist;
            lateCount++;
         }
         current = next;
         next = preview;
      }

      double avgEarly = earlyDistSum / earlyCount;
      double avgLate = lateDistSum / lateCount;
      assertTrue(avgLate > avgEarly + 0.8,
         "Späte Sprünge müssen deutlich schwerer sein als frühe: early=" + avgEarly + " late=" + avgLate);
   }

   @Test
   void allTenDifficultyTiersScaleMonotonicallyAndHaveNoIce() {
      int[] checkpoints = {0, 15, 35, 60, 90, 125, 165, 210, 260, 315};
      double prevMin = 0.0;
      double prevTarget = 0.0;
      for (int i = 0; i < checkpoints.length; i++) {
         ParkourEngine.DifficultyTier tier = ParkourEngine.tierForScore(checkpoints[i]);
         assertEquals(i + 1, tier.level(), "Erwartete Stufe " + (i + 1) + " bei Sprung " + checkpoints[i]);
         assertTrue(tier.minDist() > prevMin, "minDist muss bei jeder Stufe steigen");
         assertTrue(tier.targetDist() > prevTarget, "targetDist muss bei jeder Stufe steigen");
         assertTrue(tier.palette() != null && tier.palette().length >= 3, "Jede Stufe braucht Block-Palette");
         for (String blockName : tier.palette()) {
            assertFalse(blockName.toUpperCase(java.util.Locale.ROOT).contains("ICE"), "Kein rutschiges Eis im Parkour: " + blockName);
         }
         prevMin = tier.minDist();
         prevTarget = tier.targetDist();
      }
      assertEquals(10, ParkourEngine.tierForScore(500).level());
      assertEquals(10, ParkourEngine.allTiers().size());
      assertEquals(7, ParkourEngine.resolveTier(0, 7).level(), "Feste Stufe 7 muss direkt Stufe 7 liefern");
      assertEquals(1, ParkourEngine.resolveTier(0, 0).level(), "Dynamisch (0) bei Score 0 muss Stufe 1 liefern");
   }

   @Test
   void rankingSortsBestAndWeeklyWithIsoWeekReset() {
      UUID a = UUID.randomUUID();
      UUID b = UUID.randomUUID();
      UUID c = UUID.randomUUID();
      String thisWeek = "2026-W52";
      String oldWeek = "2026-W51";

      List<ScoreEntry> entries = List.of(
         new ScoreEntry(a, "Alpha", 42, 42, oldWeek, 120, 45_000L, 1000L),
         new ScoreEntry(b, "Bravo", 88, 30, thisWeek, 300, 91_000L, 2000L),
         new ScoreEntry(c, "Charlie", 15, 55, thisWeek, 80, 18_000L, 3000L)
      );

      List<RankedEntry> best = ParkourEngine.sortAndRank(entries, SortMode.BEST, thisWeek);
      assertEquals(3, best.size());
      assertEquals("Bravo", best.get(0).name());
      assertEquals(1, best.get(0).rank());
      assertEquals("Alpha", best.get(1).name());
      assertEquals(0, best.get(1).weekBest(), "Vorwochen-Score muss in neuer Woche 0 sein");
      assertEquals("Charlie", best.get(2).name());

      List<RankedEntry> week = ParkourEngine.sortAndRank(entries, SortMode.WEEK, thisWeek);
      assertEquals(2, week.size(), "Nur Spieler mit Wochen-Score > 0 erscheinen im Wochen-Ranking");
      assertEquals("Charlie", week.get(0).name());
      assertEquals(55, week.get(0).weekBest());
      assertEquals("Bravo", week.get(1).name());
      assertEquals(30, week.get(1).weekBest());

      // Bei gleicher Sprungzahl gewinnt die schnellere Zeit (0ms ohne Messung landet dahinter)
      List<ScoreEntry> tied = List.of(
         new ScoreEntry(UUID.randomUUID(), "Slow", 50, 50, thisWeek, 50, 48_500L, 1000L),
         new ScoreEntry(UUID.randomUUID(), "NoTime", 50, 50, thisWeek, 50, 0L, 1000L),
         new ScoreEntry(UUID.randomUUID(), "Fast", 50, 50, thisWeek, 50, 31_200L, 1000L)
      );
      List<RankedEntry> tiedRanked = ParkourEngine.sortAndRank(tied, SortMode.BEST, thisWeek);
      assertEquals(List.of("Fast", "Slow", "NoTime"), tiedRanked.stream().map(RankedEntry::name).toList());
   }

   @Test
   void npcPlaceholdersUseCleanFormatWithoutHashOrTitleStars() {
      UUID u1 = UUID.randomUUID();
      List<RankedEntry> ranked = List.of(
         new RankedEntry(1, u1, "AQUVEX_THUNDER", 84, 41, 420L, 62_000L, 1000L)
      );

      TopPlaceholderQuery qTitle = ParkourEngine.parseTopPlaceholder("top_1_title");
      assertNotNull(qTitle);
      assertEquals(SortMode.BEST, qTitle.mode());
      assertEquals(1, qTitle.rank());
      assertEquals("title", qTitle.field());

      String place1 = stripColors(ParkourEngine.resolveTopField(ranked, SortMode.BEST, 1, "place"));
      assertEquals("1. Platz", place1);
      String display1 = stripColors(ParkourEngine.resolveTopField(ranked, SortMode.BEST, 1, "display"));
      assertEquals("AQUVEX_THUNDER", display1);

      String fullRaw = ParkourEngine.resolveTopField(ranked, SortMode.BEST, 1, "full");
      assertTrue(fullRaw.length() <= 240, "Parkour _full muss unter dem Citizens-256-Zeichen-Limit bleiben, war " + fullRaw.length());
      String title1 = stripColors(ParkourEngine.resolveTopField(ranked, SortMode.BEST, 1, "title"));
      assertEquals("1. Platz - AQUVEX_THUNDER", title1);
      assertFalse(title1.contains("#"));
      assertFalse(title1.contains("✦"));

      String badge1 = stripColors(ParkourEngine.resolveTopField(ranked, SortMode.BEST, 1, "badge"));
      assertEquals("✦ 84 Sprünge", badge1);
      String badgeTime1 = stripColors(ParkourEngine.resolveTopField(ranked, SortMode.BEST, 1, "badge_time"));
      assertEquals("✦ 84 Sprünge | 01:02.0", badgeTime1);
      assertEquals("01:02.0", ParkourEngine.resolveTopField(ranked, SortMode.BEST, 1, "time"));

      String emptyTitle = stripColors(ParkourEngine.resolveTopField(ranked, SortMode.BEST, 5, "title"));
      assertEquals("5. Platz - Freier Platz", emptyTitle);
      assertFalse(emptyTitle.contains("✦"));
      assertFalse(emptyTitle.contains("#"));
      assertEquals("5. Platz", stripColors(ParkourEngine.resolveTopField(ranked, SortMode.BEST, 5, "place")));
      assertEquals("Freier Platz", stripColors(ParkourEngine.resolveTopField(ranked, SortMode.BEST, 5, "display")));

      String emptyBadge = stripColors(ParkourEngine.resolveTopField(ranked, SortMode.BEST, 5, "badge"));
      assertEquals("✦ 0 Sprünge", emptyBadge);
      assertEquals("✦ 0 Sprünge | 00:00.0", stripColors(ParkourEngine.resolveTopField(ranked, SortMode.BEST, 5, "badge_time")));
      assertEquals("00:00.0", ParkourEngine.resolveTopField(ranked, SortMode.BEST, 5, "time"));

      TopPlaceholderQuery qWeek = ParkourEngine.parseTopPlaceholder("top_week_1_player");
      assertNotNull(qWeek);
      assertEquals(SortMode.WEEK, qWeek.mode());
      assertEquals("AQUVEX_THUNDER", ParkourEngine.resolveTopField(ranked, SortMode.WEEK, 1, "player"));
      assertEquals("41", ParkourEngine.resolveTopField(ranked, SortMode.WEEK, 1, "score"));
   }

   @Test
   void flyCommandDetectionCoversPlainAliasesAndNamespaces() {
      assertTrue(ParkourEngine.isFlyCommand("/fly"));
      assertTrue(ParkourEngine.isFlyCommand("  /FLY  "));
      assertTrue(ParkourEngine.isFlyCommand("/fly AdminUser"));
      assertTrue(ParkourEngine.isFlyCommand("/greenattack-system:fly"));
      assertTrue(ParkourEngine.isFlyCommand("/ga-system:fly TestPlayer"));
      assertTrue(ParkourEngine.isFlyCommand("/essentials:fly TestPlayer"));
      assertTrue(ParkourEngine.isFlyCommand("/efly"));
      assertTrue(ParkourEngine.isFlyCommand("/cmi:flight SomeAdmin"));

      assertFalse(ParkourEngine.isFlyCommand("/flyspeed 2"));
      assertFalse(ParkourEngine.isFlyCommand("/flying"));
      assertFalse(ParkourEngine.isFlyCommand("/parkour start"));
      assertFalse(ParkourEngine.isFlyCommand("fly"));
      assertFalse(ParkourEngine.isFlyCommand(""));
      assertFalse(ParkourEngine.isFlyCommand(null));

      assertNull(ParkourEngine.extractFlyCommandTarget("/fly"));
      assertEquals("AdminUser", ParkourEngine.extractFlyCommandTarget("/fly AdminUser"));
      assertEquals("TestPlayer", ParkourEngine.extractFlyCommandTarget("/essentials:fly   TestPlayer  on"));
      assertNull(ParkourEngine.extractFlyCommandTarget("/tp AdminUser"));
   }

   @Test
   void startPlateDefaultMaterialAndPlateOnlyReturnPointResolution() {
      assertEquals("POLISHED_BLACKSTONE_PRESSURE_PLATE", ParkourEngine.DEFAULT_START_PLATE_MATERIAL);
      assertEquals("POLISHED_BLACKSTONE_PRESSURE_PLATE", ParkourEngine.normalizeStartPlateMaterialName(null));
      assertEquals("POLISHED_BLACKSTONE_PRESSURE_PLATE", ParkourEngine.normalizeStartPlateMaterialName("   "));
      assertEquals("POLISHED_BLACKSTONE_PRESSURE_PLATE", ParkourEngine.normalizeStartPlateMaterialName("STONE"));
      assertEquals("POLISHED_BLACKSTONE_PRESSURE_PLATE", ParkourEngine.normalizeStartPlateMaterialName("polished_blackstone_pressure_plate"));
      assertEquals("STONE_PRESSURE_PLATE", ParkourEngine.normalizeStartPlateMaterialName("  stone_pressure_plate "));

      // Druckplatten-Start nutzt den gesetzten Rückpunkt, falls vorhanden
      assertEquals("PLATE_RETURN", ParkourEngine.resolveReturnLocation(true, "PLATE_RETURN", "PLATE_POS"));
      // Druckplatten-Start ohne gesetzten Rückpunkt fällt auf die Platten-Position zurück
      assertEquals("PLATE_POS", ParkourEngine.resolveReturnLocation(true, null, "PLATE_POS"));
      // Befehls-Start (/pk / /parkour start) ignoriert den Platten-Rückpunkt IMMER und kehrt zur Befehls-Position zurück
      assertEquals("CMD_ORIGIN", ParkourEngine.resolveReturnLocation(false, "PLATE_RETURN", "CMD_ORIGIN"));
      assertEquals("CMD_ORIGIN", ParkourEngine.resolveReturnLocation(false, null, "CMD_ORIGIN"));

      // Mitten im laufenden Parkour darf kein neuer Parkour gestartet werden (schützt den ursprünglichen Rückkehrpunkt)
      assertTrue(ParkourEngine.canStartNewRun(false));
      assertFalse(ParkourEngine.canStartNewRun(true));

      // Nur Normal-Parkour (fixedDifficultyLevel == 0) wird gewertet; Stufen 1–10 sind reines Training
      assertTrue(ParkourFeature.isRankedRun(0), "Normal-Parkour muss gewertet werden");
      for (int lvl = 1; lvl <= ParkourEngine.MAX_DIFFICULTY_LEVEL; lvl++) {
         assertFalse(ParkourFeature.isRankedRun(lvl), "Trainings-Stufe " + lvl + " darf nicht gewertet werden");
      }
   }

   private static String stripColors(String s) {
      if (s == null) return "";
      return s.replaceAll("§x(§[0-9A-Fa-f]){6}", "").replaceAll("§[0-9A-Fa-fk-orK-OR]", "");
   }
}
