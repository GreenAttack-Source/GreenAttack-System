package de.greenattack.system.features;

import java.text.NumberFormat;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.bukkit.Material;

/**
 * Reine Berechnungs- und Regel-Engine für den GreenAttack Kristall-Shop:
 * - Exponentiell/linear skalierende Upgrade-Preise (+Chunks, +Homes, +AH-Slots, +Clan-Tresor, +Rucksack-Reihen)
 * - Globale Server-Booster (XP & Sell) inkl. additiver Restzeit-Verlängerung
 * - Deterministische Wochen-/Monats-Rotation (identisch auf allen Servern eines Netzwerks)
 * - Wochenlimit-Perioden & kompakte Formatierung
 */
public final class KristallShopEngine {

   private KristallShopEngine() {
   }

   public enum UpgradeType {
      EXTRA_CHUNKS("extra-chunks", "Extra-Chunk-Claim", "+1 Chunk-Claim", Material.GRASS_BLOCK, 350L, 1.45, 0),
      EXTRA_HOMES("extra-homes", "Extra-Home-Slot", "+1 Home-Slot", Material.RED_BED, 300L, 1.50, 0),
      EXTRA_AH_SLOTS("extra-ah-slots", "Extra-Auktionshaus-Slot", "+1 AH-Angebot", Material.GOLD_INGOT, 250L, 1.45, 0),
      EXTRA_CLAN_TRESOR_PAGES("extra-clan-tresor", "Extra-Clan-Tresor-Seite", "+1 Tresor-Seite", Material.ENDER_CHEST, 800L, 1.65, 7),
      BACKPACK_ROWS("backpack-rows", "Mobiler Rucksack", "+1 Rucksack-Reihe", Material.CHEST, 450L, 1.60, 6);

      private final String configKey;
      private final String displayName;
      private final String shortBenefit;
      private final Material defaultIcon;
      private final long defaultBasePrice;
      private final double defaultMultiplier;
      private final int defaultMaxLevel;

      UpgradeType(String configKey, String displayName, String shortBenefit, Material defaultIcon,
                  long defaultBasePrice, double defaultMultiplier, int defaultMaxLevel) {
         this.configKey = configKey;
         this.displayName = displayName;
         this.shortBenefit = shortBenefit;
         this.defaultIcon = defaultIcon;
         this.defaultBasePrice = defaultBasePrice;
         this.defaultMultiplier = defaultMultiplier;
         this.defaultMaxLevel = defaultMaxLevel;
      }

      public String configKey() {
         return this.configKey;
      }

      public String displayName() {
         return this.displayName;
      }

      public String shortBenefit() {
         return this.shortBenefit;
      }

      public Material defaultIcon() {
         return this.defaultIcon;
      }

      public long defaultBasePrice() {
         return this.defaultBasePrice;
      }

      public double defaultMultiplier() {
         return this.defaultMultiplier;
      }

      public int defaultMaxLevel() {
         return this.defaultMaxLevel;
      }

      public static UpgradeType fromKey(String raw) {
         if (raw == null || raw.isBlank()) {
            return null;
         }
         String norm = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
         for (UpgradeType type : values()) {
            if (type.configKey.equals(norm) || type.name().toLowerCase(Locale.ROOT).replace('_', '-').equals(norm)) {
               return type;
            }
         }
         return switch (norm) {
            case "chunk", "chunks" -> EXTRA_CHUNKS;
            case "home", "homes" -> EXTRA_HOMES;
            case "ah", "auction", "listings" -> EXTRA_AH_SLOTS;
            case "tresor", "clan-tresor", "clantresor" -> EXTRA_CLAN_TRESOR_PAGES;
            case "bp", "backpack", "rucksack" -> BACKPACK_ROWS;
            default -> null;
         };
      }
   }

   public enum BoosterType {
      GLOBAL_XP("global-xp", "Globaler XP-Booster"),
      GLOBAL_SELL("global-sell", "Globaler Sell-Booster");

      private final String key;
      private final String displayName;

      BoosterType(String key, String displayName) {
         this.key = key;
         this.displayName = displayName;
      }

      public String key() {
         return this.key;
      }

      public String displayName() {
         return this.displayName;
      }
   }

   public enum RotationMode {
      WEEKLY,
      MONTHLY;

      public static RotationMode parse(String raw) {
         if (raw != null && raw.trim().equalsIgnoreCase("MONTHLY")) {
            return MONTHLY;
         }
         return WEEKLY;
      }
   }

   public record ActiveBooster(
      BoosterType type,
      double multiplier,
      long startedAtMillis,
      long expiresAtMillis,
      String triggeredBy
   ) {
      public boolean isActiveAt(long nowMillis) {
         return this.multiplier > 1.0 && nowMillis < this.expiresAtMillis;
      }

      public long remainingSeconds(long nowMillis) {
         if (nowMillis >= this.expiresAtMillis) {
            return 0L;
         }
         return Math.max(0L, (this.expiresAtMillis - nowMillis + 999L) / 1000L);
      }
   }

   public record CrateOffer(
      String id,
      String displayName,
      Material icon,
      long price,
      String command,
      int weeklyLimit,
      List<String> lore
   ) {
   }

   public record RotatingOffer(
      String id,
      String displayName,
      Material icon,
      long price,
      int maxPurchases,
      Material rewardMaterial,
      int rewardAmount,
      List<String> commands,
      List<String> lore
   ) {
   }

   /**
    * Berechnet den Kristallpreis für die nächste Upgrade-Stufe {@code currentLevel -> currentLevel + 1}.
    * Bei {@code multiplier <= 1.0} bleibt der Preis konstant auf {@code basePrice}.
    */
   public static long calculateUpgradePrice(long basePrice, double multiplier, int currentLevel) {
      long safeBase = Math.max(1L, basePrice);
      int safeLevel = Math.max(0, currentLevel);
      double safeMult = Double.isFinite(multiplier) && multiplier > 1.0 ? multiplier : 1.0;
      if (safeLevel == 0 || safeMult == 1.0) {
         return safeBase;
      }
      double scaled = safeBase * Math.pow(safeMult, safeLevel);
      if (!Double.isFinite(scaled) || scaled >= 1_000_000_000_000.0) {
         return 1_000_000_000_000L;
      }
      // Auf saubere 5er- oder 10er-Beträge ab 100 Kristallen runden, damit Preise im GUI schick aussehen
      long raw = Math.max(safeBase, Math.round(scaled));
      if (raw >= 1000L) {
         return Math.round(raw / 50.0) * 50L;
      }
      if (raw >= 100L) {
         return Math.round(raw / 10.0) * 10L;
      }
      return raw;
   }

   /**
    * Aktiviert oder verlängert einen globalen Booster additiv.
    * Läuft bereits ein Booster desselben Typs, wird die neue Dauer nahtlos an das Ende angehängt
    * und der höhere Multiplikator übernommen.
    */
   public static ActiveBooster stackBooster(
      ActiveBooster existing,
      BoosterType type,
      double multiplier,
      int durationMinutes,
      String triggeredBy,
      long nowMillis
   ) {
      double safeMult = Double.isFinite(multiplier) ? Math.max(1.05, Math.min(5.0, multiplier)) : 1.25;
      long addMs = Math.max(1, durationMinutes) * 60_000L;
      String safeBy = (triggeredBy == null || triggeredBy.isBlank()) ? "Server" : triggeredBy.trim();
      if (existing != null && existing.isActiveAt(nowMillis)) {
         double mergedMult = Math.max(existing.multiplier(), safeMult);
         long newEnd = existing.expiresAtMillis() + addMs;
         return new ActiveBooster(type, mergedMult, existing.startedAtMillis(), newEnd, safeBy);
      }
      return new ActiveBooster(type, safeMult, nowMillis, nowMillis + addMs, safeBy);
   }

   /** Liefert die aktuelle ISO-Kalenderwoche im Format {@code YYYY-Www} (z. B. {@code 2026-W52}). */
   public static String currentWeekId(ZonedDateTime now) {
      int weekYear = now.get(IsoFields.WEEK_BASED_YEAR);
      int week = now.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
      return String.format(Locale.ROOT, "%04d-W%02d", weekYear, week);
   }

   /** Liefert die aktuelle Rotations-ID ({@code YYYY-Www} bei WEEKLY oder {@code YYYY-MM} bei MONTHLY). */
   public static String currentPeriodId(ZonedDateTime now, RotationMode mode) {
      if (mode == RotationMode.MONTHLY) {
         return String.format(Locale.ROOT, "%04d-%02d", now.getYear(), now.getMonthValue());
      }
      return currentWeekId(now);
   }

   /** Berechnet die verbleibenden Sekunden bis zum Beginn der nächsten Woche bzw. des nächsten Monats. */
   public static long secondsUntilNextPeriod(ZonedDateTime now, RotationMode mode) {
      ZonedDateTime next;
      if (mode == RotationMode.MONTHLY) {
         next = now.plusMonths(1).withDayOfMonth(1).toLocalDate().atStartOfDay(now.getZone());
      } else {
         next = now.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).toLocalDate().atStartOfDay(now.getZone());
      }
      return Math.max(1L, Duration.between(now, next).getSeconds());
   }

   public static ZoneId resolveZone(String configuredZone) {
      if (configuredZone == null || configuredZone.isBlank()) {
         return ZoneId.of("Europe/Berlin");
      }
      try {
         return ZoneId.of(configuredZone.trim());
      } catch (Exception ignored) {
         return ZoneId.of("Europe/Berlin");
      }
   }

   /**
    * Wählt deterministisch {@code slotCount} Angebote aus dem Pool für die angegebene Rotations-ID
    * (optional inkl. manuellem {@code rotationSalt} für {@code /kshop resetrotation}).
    * Durch deterministisches Mischen zeigen alle Server eines Netzwerks exakt dieselbe Rotation.
    */
   public static List<RotatingOffer> pickRotationOffers(
      List<RotatingOffer> pool,
      String periodId,
      int rotationSalt,
      int slotCount
   ) {
      if (pool == null || pool.isEmpty() || slotCount <= 0) {
         return List.of();
      }
      int count = Math.min(pool.size(), Math.min(7, slotCount));
      List<RotatingOffer> copy = new ArrayList<>(pool);
      long seed = 0x5EED_C0FFEEL ^ ((long) (periodId == null ? "" : periodId).hashCode() * 31L) ^ ((long) rotationSalt * 7919L);
      Collections.shuffle(copy, new Random(seed));
      return List.copyOf(copy.subList(0, count));
   }

   /** Formatiert Kristallbeträge lesbar (z. B. {@code 1.250}). */
   public static String formatKristalle(long amount) {
      return NumberFormat.getIntegerInstance(Locale.GERMANY).format(Math.max(0L, amount));
   }

   /** Formatiert eine Dauer in Sekunden kompakt auf Deutsch (z. B. {@code 3T 12Std}, {@code 29m 45s}). */
   public static String formatDuration(long totalSeconds) {
      long s = Math.max(0L, totalSeconds);
      long days = s / 86_400L;
      long hours = (s % 86_400L) / 3_600L;
      long minutes = (s % 3_600L) / 60L;
      long secs = s % 60L;
      if (days > 0) {
         return days + "T " + hours + "Std";
      }
      if (hours > 0) {
         return hours + "Std " + minutes + "m";
      }
      if (minutes > 0) {
         return minutes + "m " + secs + "s";
      }
      return secs + "s";
   }

   public static String formatMultiplier(double multiplier) {
      double rounded = Math.round(multiplier * 100.0) / 100.0;
      if (Math.abs(rounded - Math.rint(rounded)) < 0.001) {
         return String.format(Locale.ROOT, "%.1fx", rounded);
      }
      if (Math.abs(rounded * 10.0 - Math.rint(rounded * 10.0)) < 0.001) {
         return String.format(Locale.ROOT, "%.1fx", rounded);
      }
      return String.format(Locale.ROOT, "%.2fx", rounded);
   }
}
