package de.greenattack.system.features;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import org.bukkit.Material;

/**
 * Reine Logik-Engine für tägliche & wöchentliche Quests ({@code /quests}, {@code /aufgaben}).
 */
public final class QuestEngine {

   private QuestEngine() {
   }

   public enum QuestScope {
      DAILY,
      WEEKLY
   }

   public enum QuestType {
      MINE_BLOCKS,
      KILL_MOBS,
      FISH_ITEMS,
      CRAFT_ITEMS,
      PARKOUR_JUMPS,
      DUEL_WINS,
      SELL_EARN,
      PLAYTIME_MINUTES;

      public static QuestType parse(String raw) {
         if (raw == null || raw.isBlank()) {
            return null;
         }
         try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
         } catch (IllegalArgumentException ignored) {
            return null;
         }
      }
   }

   public record QuestDef(
      String id,
      QuestScope scope,
      QuestType type,
      String title,
      Material icon,
      long target,
      Set<String> filterNames,
      double rewardMoney,
      long rewardCrystals,
      List<String> rewardCommands,
      List<String> lore
   ) {
      public boolean matchesFilter(String token) {
         if (this.filterNames == null || this.filterNames.isEmpty()) {
            return true;
         }
         if (token == null || token.isBlank()) {
            return false;
         }
         String norm = token.trim().toUpperCase(Locale.ROOT);
         for (String f : this.filterNames) {
            if (f.equals(norm) || (f.startsWith("*") && norm.endsWith(f.substring(1)))
               || (f.endsWith("*") && norm.startsWith(f.substring(0, f.length() - 1)))) {
               return true;
            }
         }
         return false;
      }
   }

   public static String currentPeriodId(ZonedDateTime now, QuestScope scope) {
      if (scope == QuestScope.WEEKLY) {
         int year = now.get(IsoFields.WEEK_BASED_YEAR);
         int week = now.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
         return String.format(Locale.ROOT, "%04d-W%02d", year, week);
      }
      return now.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE);
   }

   public static long secondsUntilReset(ZonedDateTime now, QuestScope scope) {
      ZonedDateTime next = (scope == QuestScope.WEEKLY)
         ? now.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).toLocalDate().atStartOfDay(now.getZone())
         : now.toLocalDate().plusDays(1).atStartOfDay(now.getZone());
      return Math.max(1L, Duration.between(now, next).getSeconds());
   }

   /** Deterministische Auswahl aktiver Quests für die Periode (identisch auf Lobby & Survival!). */
   public static List<QuestDef> pickActiveQuests(List<QuestDef> pool, String periodId, int salt, int count) {
      if (pool == null || pool.isEmpty() || count <= 0) {
         return List.of();
      }
      int safeCount = Math.min(pool.size(), Math.min(7, count));
      List<QuestDef> copy = new ArrayList<>(pool);
      long seed = 0x9E3779B97F4A7C15L ^ ((long) (periodId == null ? "" : periodId).hashCode() * 31L) ^ ((long) salt * 4999L);
      Collections.shuffle(copy, new Random(seed));
      return List.copyOf(copy.subList(0, safeCount));
   }

   public static String progressBar(long current, long target, int segments) {
      int len = Math.max(5, Math.min(20, segments));
      long safeTarget = Math.max(1L, target);
      long clamped = Math.max(0L, Math.min(safeTarget, current));
      int filled = (int) Math.round(((double) clamped / safeTarget) * len);
      int pct = (int) Math.min(100L, Math.round(((double) clamped / safeTarget) * 100.0));
      StringBuilder sb = new StringBuilder("&a");
      for (int i = 0; i < len; i++) {
         if (i == filled) {
            sb.append("&8");
         }
         sb.append('▌');
      }
      sb.append(" &f").append(pct).append('%');
      return sb.toString();
   }
}
