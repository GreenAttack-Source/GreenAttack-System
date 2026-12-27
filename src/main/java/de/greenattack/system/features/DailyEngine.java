package de.greenattack.system.features;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.bukkit.Material;

/**
 * Reine Kalender-, Streak- und Belohnungs-Engine für {@code /daily} (100 % JUnit-5-testbar).
 */
public final class DailyEngine {

   public static final int DEFAULT_CYCLE_DAYS = 28;

   private DailyEngine() {
   }

   public record DailyReward(
      int day,
      String title,
      Material icon,
      double money,
      long crystals,
      List<String> commands,
      List<String> lore,
      boolean milestone
   ) {
   }

   public record PlayerDailyState(
      int streak,
      int bestStreak,
      int totalClaims,
      long lastClaimEpochDay
   ) {
      public static final PlayerDailyState EMPTY = new PlayerDailyState(0, 0, 0, Long.MIN_VALUE);
   }

   public static ZoneId resolveZone(String configured) {
      if (configured == null || configured.isBlank()) {
         return ZoneId.of("Europe/Berlin");
      }
      try {
         return ZoneId.of(configured.trim());
      } catch (Exception ignored) {
         return ZoneId.of("Europe/Berlin");
      }
   }

   public static long todayEpochDay(ZonedDateTime now) {
      return now.toLocalDate().toEpochDay();
   }

   public static boolean hasClaimedToday(PlayerDailyState state, long todayEpochDay) {
      return state != null && state.lastClaimEpochDay() == todayEpochDay;
   }

   /**
    * Berechnet die nächste Belohnungs-Stufe (1..cycleDays) für den heutigen Claim.
    * Bei fortgesetzter Serie steigt der Tag um +1 (nach cycleDays beginnt Zyklus wieder bei Tag 1).
    * Wurde mindestens (1 + graceDays) Tage verpasst, startet die Serie wieder bei Tag 1.
    */
   public static int computeNextDayInCycle(PlayerDailyState state, long todayEpochDay, int cycleDays, int graceDays) {
      int safeCycle = Math.max(1, Math.min(28, cycleDays));
      int safeGrace = Math.max(0, graceDays);
      if (state == null || state.lastClaimEpochDay() == Long.MIN_VALUE || state.streak() <= 0) {
         return 1;
      }
      long diff = todayEpochDay - state.lastClaimEpochDay();
      if (diff <= 0L) {
         return ((state.streak() - 1) % safeCycle) + 1;
      }
      if (diff <= 1L + safeGrace) {
         int nextStreak = state.streak() + 1;
         return ((nextStreak - 1) % safeCycle) + 1;
      }
      return 1;
   }

   /** Erzeugt den neuen Zustand nach erfolgreichem Claim am heutigen Tag. */
   public static PlayerDailyState applyClaim(PlayerDailyState previous, long todayEpochDay, int graceDays) {
      int safeGrace = Math.max(0, graceDays);
      PlayerDailyState prev = previous == null ? PlayerDailyState.EMPTY : previous;
      int nextStreak;
      if (prev.lastClaimEpochDay() == Long.MIN_VALUE || prev.streak() <= 0) {
         nextStreak = 1;
      } else {
         long diff = todayEpochDay - prev.lastClaimEpochDay();
         nextStreak = (diff >= 1L && diff <= 1L + safeGrace) ? (prev.streak() + 1) : 1;
      }
      int nextBest = Math.max(prev.bestStreak(), nextStreak);
      return new PlayerDailyState(nextStreak, nextBest, prev.totalClaims() + 1, todayEpochDay);
   }

   /** Berechnet die aktuelle sichtbare Serie (0, falls abgelaufen). */
   public static int effectiveCurrentStreak(PlayerDailyState state, long todayEpochDay, int graceDays) {
      if (state == null || state.lastClaimEpochDay() == Long.MIN_VALUE || state.streak() <= 0) {
         return 0;
      }
      long diff = todayEpochDay - state.lastClaimEpochDay();
      if (diff <= 1L + Math.max(0, graceDays)) {
         return state.streak();
      }
      return 0;
   }

   /** Sekunden bis zum Beginn des nächsten Kalendertages in der konfigurierten Zeitzone. */
   public static long secondsUntilTomorrow(ZonedDateTime now) {
      LocalDate tomorrow = now.toLocalDate().plusDays(1);
      ZonedDateTime nextMidnight = tomorrow.atStartOfDay(now.getZone());
      return Math.max(1L, Duration.between(now, nextMidnight).getSeconds());
   }
}
