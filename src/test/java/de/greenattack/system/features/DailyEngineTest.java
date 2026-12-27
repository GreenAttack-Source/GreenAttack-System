package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.*;

import de.greenattack.system.features.DailyEngine.PlayerDailyState;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

final class DailyEngineTest {

   @Test
   void streakAdvancesConsecutivelyResetsOnMissAndWrapsCycle() {
      long day1 = 20_000L;
      PlayerDailyState s0 = PlayerDailyState.EMPTY;
      assertFalse(DailyEngine.hasClaimedToday(s0, day1));
      assertEquals(1, DailyEngine.computeNextDayInCycle(s0, day1, 28, 0));

      PlayerDailyState s1 = DailyEngine.applyClaim(s0, day1, 0);
      assertEquals(1, s1.streak());
      assertEquals(1, s1.totalClaims());
      assertTrue(DailyEngine.hasClaimedToday(s1, day1));

      // Nächster Tag -> Streak 2
      assertEquals(2, DailyEngine.computeNextDayInCycle(s1, day1 + 1, 28, 0));
      PlayerDailyState s2 = DailyEngine.applyClaim(s1, day1 + 1, 0);
      assertEquals(2, s2.streak());
      assertEquals(2, s2.bestStreak());

      // Tag verpasst (day1 + 3 bei graceDays = 0) -> Neustart bei Tag 1
      assertEquals(1, DailyEngine.computeNextDayInCycle(s2, day1 + 3, 28, 0));
      assertEquals(0, DailyEngine.effectiveCurrentStreak(s2, day1 + 3, 0));
      PlayerDailyState sReset = DailyEngine.applyClaim(s2, day1 + 3, 0);
      assertEquals(1, sReset.streak());
      assertEquals(2, sReset.bestStreak());

      // Zyklus-Wrap: Tag 28 -> Tag 1 im 28-Tage-Kalender
      PlayerDailyState s28 = new PlayerDailyState(28, 28, 28, day1);
      assertEquals(1, DailyEngine.computeNextDayInCycle(s28, day1 + 1, 28, 0));
   }

   @Test
   void calculatesCountdownUntilMidnight() {
      ZonedDateTime t = ZonedDateTime.of(2026, 12, 27, 23, 0, 0, 0, ZoneId.of("Europe/Berlin"));
      assertEquals(3600L, DailyEngine.secondsUntilTomorrow(t));
   }
}
