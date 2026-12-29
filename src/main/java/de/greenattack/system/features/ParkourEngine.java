package de.greenattack.system.features;

import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.WeekFields;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Reine, Bukkit-unabhängige Kernlogik für das Endlos-Parkour-Feature:
 * - Dynamische Sprung-Generierung mit garantierter Vanilla-Machbarkeit, steigender Schwierigkeit & Bereichs-Lenkung
 * - Ranglisten-Sortierung (Gesamt-Rekord & Wochen-Rekord mit automatischem Montag-Reset)
 * - Saubere RGB-Gradient-Placeholder für Citizens-NPC-Podeste (ohne "#" & ohne Symbole im Titel)
 */
public final class ParkourEngine {

   public enum SortMode {
      BEST("gesamt", "Rekord (Gesamt)", "Höchster Endlos-Parkour-Rekord insgesamt"),
      WEEK("woche", "Diese Woche", "Höchster Endlos-Parkour-Rekord dieser Woche");

      public final String key;
      public final String label;
      public final String description;

      SortMode(String key, String label, String description) {
         this.key = key;
         this.label = label;
         this.description = description;
      }

      public static SortMode parse(String raw) {
         if (raw == null || raw.isBlank()) {
            return BEST;
         }
         switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "woche":
            case "week":
            case "weekly":
               return WEEK;
            default:
               return BEST;
         }
      }
   }

   public record BlockPos(int x, int y, int z) {
      public String key(String worldName) {
         return worldName + ":" + x + ":" + y + ":" + z;
      }
   }

   public record Bounds(int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
      public static Bounds normalized(int x1, int y1, int z1, int x2, int y2, int z2) {
         return new Bounds(
            Math.min(x1, x2), Math.max(x1, x2),
            Math.min(y1, y2), Math.max(y1, y2),
            Math.min(z1, z2), Math.max(z1, z2)
         );
      }

      public boolean contains(int x, int y, int z) {
         return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
      }

      public double centerX() {
         return (minX + maxX) * 0.5;
      }

      public double centerZ() {
         return (minZ + maxZ) * 0.5;
      }
   }

   public record ScoreEntry(
      UUID uuid,
      String name,
      int bestScore,
      int weekBest,
      String weekId,
      long totalJumps,
      long bestTimeMs,
      long updatedAt
   ) {
   }

   public record RankedEntry(
      int rank,
      UUID uuid,
      String name,
      int bestScore,
      int weekBest,
      long totalJumps,
      long bestTimeMs,
      long updatedAt
   ) {
      public RankedEntry withRank(int newRank) {
         return new RankedEntry(newRank, uuid, name, bestScore, weekBest, totalJumps, bestTimeMs, updatedAt);
      }
   }

   public record TopPlaceholderQuery(SortMode mode, int rank, String field) {
   }

   public record AirStart(BlockPos startBlock, BlockPos firstJump) {
   }

   public record DifficultyTier(
      int level,
      String name,
      String colorCode,
      double minDist,
      double maxDist,
      double targetDist,
      boolean allowDown,
      boolean preferHardAngles,
      String[] palette
   ) {
   }

   public static final int MAX_DIFFICULTY_LEVEL = 10;

   private static final DifficultyTier[] TIERS = {
      new DifficultyTier(1, "Anfänger", "§a", 2.0, 2.8, 2.3, false, false,
         new String[] {"LIME_CONCRETE", "MOSS_BLOCK", "LIME_WOOL", "LIME_STAINED_GLASS"}),
      new DifficultyTier(2, "Leicht", "§2", 2.3, 3.1, 2.7, false, false,
         new String[] {"EMERALD_BLOCK", "GREEN_CONCRETE", "BAMBOO_MOSAIC", "MELON"}),
      new DifficultyTier(3, "Normal", "§b", 2.6, 3.4, 3.0, true, false,
         new String[] {"LIGHT_BLUE_CONCRETE", "PRISMARINE_BRICKS", "SEA_LANTERN", "LIGHT_BLUE_WOOL"}),
      new DifficultyTier(4, "Fortgeschritten", "§3", 2.8, 3.6, 3.25, true, false,
         new String[] {"CYAN_CONCRETE", "DIAMOND_BLOCK", "WARPED_PLANKS", "DARK_PRISMARINE"}),
      new DifficultyTier(5, "Knifflig", "§e", 3.0, 3.85, 3.45, true, false,
         new String[] {"YELLOW_CONCRETE", "GOLD_BLOCK", "HONEYCOMB_BLOCK", "SPONGE"}),
      new DifficultyTier(6, "Schwer", "§6", 3.2, 4.0, 3.65, true, true,
         new String[] {"ORANGE_CONCRETE", "COPPER_BLOCK", "SMOOTH_RED_SANDSTONE", "PUMPKIN"}),
      new DifficultyTier(7, "Profi", "§d", 3.45, 4.15, 3.85, true, true,
         new String[] {"MAGENTA_CONCRETE", "PINK_CONCRETE", "PURPUR_BLOCK", "CHERRY_PLANKS"}),
      new DifficultyTier(8, "Experte", "§5", 3.65, 4.3, 4.0, true, true,
         new String[] {"PURPLE_CONCRETE", "AMETHYST_BLOCK", "CRYING_OBSIDIAN", "SHROOMLIGHT"}),
      new DifficultyTier(9, "Meister", "§c", 3.85, 4.42, 4.15, true, true,
         new String[] {"RED_CONCRETE", "REDSTONE_BLOCK", "RED_NETHER_BRICKS", "MAGMA_BLOCK"}),
      new DifficultyTier(10, "Legende", "§4§l", 4.0, 4.5, 4.3, true, true,
         new String[] {"NETHERITE_BLOCK", "GILDED_BLACKSTONE", "OBSIDIAN", "CRIMSON_HYPHAE"})
   };

   /** Liefert alle 10 Schwierigkeitsstufen (1..10) in Reihenfolge. */
   public static List<DifficultyTier> allTiers() {
      return List.of(TIERS);
   }

   /** Liefert eine feste Schwierigkeitsstufe anhand der Stufennummer (1..10). */
   public static DifficultyTier tierByLevel(int level) {
      int idx = Math.max(1, Math.min(MAX_DIFFICULTY_LEVEL, level)) - 1;
      return TIERS[idx];
   }

   /** Liefert die effektive Schwierigkeitsstufe: bei fixedLevel 1..10 fest, sonst dynamisch nach Score. */
   public static DifficultyTier resolveTier(int score, int fixedLevel) {
      return fixedLevel >= 1 && fixedLevel <= MAX_DIFFICULTY_LEVEL ? tierByLevel(fixedLevel) : tierForScore(score);
   }

   /** Liefert die passende Schwierigkeitsstufe (1 bis 10) anhand der erreichten Sprünge (jede Stufe dauert länger als die vorherige). */
   public static DifficultyTier tierForScore(int score) {
      int s = Math.max(0, score);
      if (s < 15) return TIERS[0];   // Stufe 1:  0..14  (15 Sprünge)
      if (s < 35) return TIERS[1];   // Stufe 2: 15..34  (+20 Sprünge)
      if (s < 60) return TIERS[2];   // Stufe 3: 35..59  (+25 Sprünge)
      if (s < 90) return TIERS[3];   // Stufe 4: 60..89  (+30 Sprünge)
      if (s < 125) return TIERS[4];  // Stufe 5: 90..124 (+35 Sprünge)
      if (s < 165) return TIERS[5];  // Stufe 6: 125..164 (+40 Sprünge)
      if (s < 210) return TIERS[6];  // Stufe 7: 165..209 (+45 Sprünge)
      if (s < 260) return TIERS[7];  // Stufe 8: 210..259 (+50 Sprünge)
      if (s < 315) return TIERS[8];  // Stufe 9: 260..314 (+55 Sprünge)
      return TIERS[9];               // Stufe 10: ab 315 Sprüngen
   }

   private ParkourEngine() {
   }

   /**
    * Sucht einen sicheren Start-Block mitten in freier Luft innerhalb von bounds, von dem aus
    * direkt ein garantierter erster Sprungblock innerhalb von bounds erreichbar ist.
    */
   public static AirStart pickAirStart(Bounds bounds, Predicate<BlockPos> isFreeWithHeadroom, Random rng) {
      return pickAirStart(bounds, 0, isFreeWithHeadroom, rng);
   }

   public static AirStart pickAirStart(Bounds bounds, int fixedDifficultyLevel,
                                       Predicate<BlockPos> isFreeWithHeadroom, Random rng) {
      if (bounds == null || isFreeWithHeadroom == null) {
         return null;
      }
      Random random = rng == null ? new Random() : rng;

      int spanX = Math.max(0, bounds.maxX() - bounds.minX());
      int spanY = Math.max(0, bounds.maxY() - bounds.minY());
      int spanZ = Math.max(0, bounds.maxZ() - bounds.minZ());

      int marginX = spanX >= 8 ? 3 : (spanX >= 4 ? 1 : 0);
      int marginZ = spanZ >= 8 ? 3 : (spanZ >= 4 ? 1 : 0);
      int prefMinX = bounds.minX() + marginX;
      int prefMaxX = bounds.maxX() - marginX;
      int prefMinZ = bounds.minZ() + marginZ;
      int prefMaxZ = bounds.maxZ() - marginZ;
      // Bevorzugt im unteren bis mittleren Bereich der Luftbox starten, damit nach oben genug Platz bleibt
      int prefMinY = bounds.minY() + Math.min(2, spanY / 4);
      int prefMaxY = Math.max(prefMinY, bounds.minY() + Math.max(1, (spanY * 2) / 3));

      // 1. Bevorzugter Innenbereich (Zufallsstichproben)
      for (int attempt = 0; attempt < 80; attempt++) {
         int x = prefMinX + (prefMaxX > prefMinX ? random.nextInt(prefMaxX - prefMinX + 1) : 0);
         int y = prefMinY + (prefMaxY > prefMinY ? random.nextInt(prefMaxY - prefMinY + 1) : 0);
         int z = prefMinZ + (prefMaxZ > prefMinZ ? random.nextInt(prefMaxZ - prefMinZ + 1) : 0);
         AirStart found = tryAirStartAt(new BlockPos(x, y, z), bounds, fixedDifficultyLevel, isFreeWithHeadroom, random);
         if (found != null) {
            return found;
         }
      }

      // 2. Gesamte Box (Zufallsstichproben)
      for (int attempt = 0; attempt < 100; attempt++) {
         int x = bounds.minX() + (spanX > 0 ? random.nextInt(spanX + 1) : 0);
         int y = bounds.minY() + (spanY > 0 ? random.nextInt(spanY + 1) : 0);
         int z = bounds.minZ() + (spanZ > 0 ? random.nextInt(spanZ + 1) : 0);
         AirStart found = tryAirStartAt(new BlockPos(x, y, z), bounds, fixedDifficultyLevel, isFreeWithHeadroom, random);
         if (found != null) {
            return found;
         }
      }

      // 3. Deterministischer Fallback-Scan (grobes Raster, dann fein)
      int stepX = Math.max(1, spanX / 12);
      int stepY = Math.max(1, spanY / 8);
      int stepZ = Math.max(1, spanZ / 12);
      for (int y = bounds.minY(); y <= bounds.maxY(); y += stepY) {
         for (int x = bounds.minX(); x <= bounds.maxX(); x += stepX) {
            for (int z = bounds.minZ(); z <= bounds.maxZ(); z += stepZ) {
               AirStart found = tryAirStartAt(new BlockPos(x, y, z), bounds, fixedDifficultyLevel, isFreeWithHeadroom, random);
               if (found != null) {
                  return found;
               }
            }
         }
      }
      return null;
   }

   private static AirStart tryAirStartAt(BlockPos startBlock, Bounds bounds, int fixedDifficultyLevel,
                                         Predicate<BlockPos> isFreeWithHeadroom, Random random) {
      if (!bounds.contains(startBlock.x(), startBlock.y(), startBlock.z())) {
         return null;
      }
      if (!isFreeWithHeadroom.test(startBlock)) {
         return null;
      }
      BlockPos firstJump = pickNextJump(
         startBlock,
         null,
         0,
         fixedDifficultyLevel,
         bounds,
         pos -> !pos.equals(startBlock) && isFreeWithHeadroom.test(pos),
         random
      );
      if (firstJump == null) {
         return null;
      }
      return new AirStart(startBlock, firstJump);
   }

   /**
    * Prüft, ob ein Sprung von current zu target im Vanilla-Minecraft (ohne Speed/JumpBoost) sauber machbar ist.
    */
   public static boolean isJumpable(BlockPos from, BlockPos to) {
      if (from == null || to == null) {
         return false;
      }
      int dx = to.x() - from.x();
      int dy = to.y() - from.y();
      int dz = to.z() - from.z();
      if (dy < -1 || dy > 1) {
         return false;
      }
      double horiz = Math.hypot(dx, dz);
      if (horiz < 2.0) {
         return false;
      }
      if (dy == 1) {
         return horiz <= 3.4;
      }
      if (dy == 0) {
         return horiz <= 4.15;
      }
      return horiz <= 4.5;
   }

   /**
    * Prüft, ob der 2. Vorschau-Block (preview) sauber liegt und dem Spieler auf current
    * beim Sprung zu next niemals vor der Nase oder im Sprungweg hängt.
    */
   public static boolean isSafePreviewBlock(BlockPos current, BlockPos next, BlockPos preview) {
      if (current == null || next == null || preview == null) {
         return true;
      }
      if (preview.equals(current) || preview.equals(next)) {
         return false;
      }
      // Mindestens 3.0 Blöcke horizontaler Abstand zum Block, auf dem der Spieler steht (kein Headhitter / nicht vor der Nase!)
      double distFromCurrent = Math.hypot(preview.x() - current.x(), preview.z() - current.z());
      if (distFromCurrent < 3.0) {
         return false;
      }
      // Prüfen, ob preview den Sprungkorridor zwischen current und next blockiert
      double vx = next.x() - current.x();
      double vz = next.z() - current.z();
      double segLenSq = vx * vx + vz * vz;
      if (segLenSq > 0.0001) {
         double t = ((preview.x() - current.x()) * vx + (preview.z() - current.z()) * vz) / segLenSq;
         if (t >= -0.15 && t <= 0.95) {
            double projX = current.x() + t * vx;
            double projZ = current.z() + t * vz;
            double perpDist = Math.hypot(preview.x() - projX, preview.z() - projZ);
            if (perpDist < 1.65) {
               return false;
            }
         }
      }
      return true;
   }

   /**
    * Wählt den nächsten dynamischen Parkour-Block innerhalb der Grenzen mit 5-stufig steigender Schwierigkeit
    * und sanfter Lenkung zur Mitte, damit ein Spieler nie in eine Ecke gedrängt wird.
    */
   public static BlockPos pickNextJump(BlockPos current, int currentScore, Bounds bounds,
                                       Predicate<BlockPos> isFreeWithHeadroom, Random rng) {
      return pickNextJump(current, null, currentScore, bounds, isFreeWithHeadroom, rng);
   }

   /**
    * Wie pickNextJump, berücksichtigt aber zusätzlich den vorherigen Block (previous),
    * sodass ein 2. Vorschau-Block weder vor der Nase des Spielers noch im Sprungweg spawnt
    * und der Parcours flüssig nach vorne/seitlich weiterläuft.
    */
   public static BlockPos pickNextJump(BlockPos current, BlockPos previous, int currentScore, Bounds bounds,
                                       Predicate<BlockPos> isFreeWithHeadroom, Random rng) {
      return pickNextJump(current, previous, currentScore, 0, bounds, isFreeWithHeadroom, rng);
   }

   public static BlockPos pickNextJump(BlockPos current, BlockPos previous, int currentScore, int fixedDifficultyLevel,
                                       Bounds bounds, Predicate<BlockPos> isFreeWithHeadroom, Random rng) {
      if (current == null || bounds == null || isFreeWithHeadroom == null) {
         return null;
      }
      Random random = rng == null ? new Random() : rng;

      // 10-stufige Schwierigkeit – fest gewählt (1..10) oder dynamisch nach erreichten Sprüngen
      DifficultyTier tier = resolveTier(currentScore, fixedDifficultyLevel);
      double minDist = tier.minDist();
      double maxDist = tier.maxDist();
      double targetDist = tier.targetDist();
      boolean allowDown = tier.allowDown();
      boolean preferHardAngles = tier.preferHardAngles();

      List<BlockPos> preferred = new ArrayList<>();
      List<BlockPos> secondary = new ArrayList<>();
      List<BlockPos> fallback = new ArrayList<>();

      double curDistToCenter = Math.hypot(current.x() - bounds.centerX(), current.z() - bounds.centerZ());
      boolean nearEdge = (current.x() - bounds.minX() <= 5) || (bounds.maxX() - current.x() <= 5)
         || (current.z() - bounds.minZ() <= 5) || (bounds.maxZ() - current.z() <= 5);

      double prevDirX = previous == null ? 0.0 : (current.x() - previous.x());
      double prevDirZ = previous == null ? 0.0 : (current.z() - previous.z());
      double prevDirLen = Math.hypot(prevDirX, prevDirZ);

      for (int dx = -4; dx <= 4; dx++) {
         for (int dz = -4; dz <= 4; dz++) {
            double h = Math.hypot(dx, dz);
            if (h < 2.0 || h > 4.5) {
               continue;
            }
            for (int dy = -1; dy <= 1; dy++) {
               if (!allowDown && dy < 0) {
                  continue;
               }
               int nx = current.x() + dx;
               int ny = current.y() + dy;
               int nz = current.z() + dz;
               if (!bounds.contains(nx, ny, nz)) {
                  continue;
               }
               BlockPos cand = new BlockPos(nx, ny, nz);
               if (!isJumpable(current, cand)) {
                  continue;
               }
               if (previous != null && !isSafePreviewBlock(previous, current, cand)) {
                  continue;
               }
               if (!isFreeWithHeadroom.test(cand)) {
                  continue;
               }
               // Bei +1 hoch gelten effektiv +0.55 Blöcke Schwierigkeit (ein 3-Block +1 Sprung ist schwer wie ein 3.55er flach)
               double effectiveDist = h + (dy == 1 ? 0.55 : (dy == -1 ? -0.25 : 0.0));
               boolean diagonal = dx != 0 && dz != 0;
               if (preferHardAngles && diagonal) {
                  effectiveDist += 0.15;
               }
               boolean inBand = effectiveDist >= minDist && h <= maxDist;
               boolean movesInward = !nearEdge || Math.hypot(nx - bounds.centerX(), nz - bounds.centerZ()) < curDistToCenter;
               boolean flowsForward = true;
               if (prevDirLen > 0.001) {
                  double dot = (dx * prevDirX + dz * prevDirZ) / (h * prevDirLen);
                  flowsForward = dot >= -0.15;
               }

               if (inBand && movesInward && flowsForward) {
                  preferred.add(cand);
               } else if (inBand && (movesInward || flowsForward)) {
                  secondary.add(cand);
               } else {
                  fallback.add(cand);
               }
            }
         }
      }

      if (!preferred.isEmpty()) {
         return preferred.get(random.nextInt(preferred.size()));
      }
      if (!secondary.isEmpty()) {
         return secondary.get(random.nextInt(secondary.size()));
      }
      if (!fallback.isEmpty()) {
         // Im Fallback gezielt die schwierigsten passenden Kandidaten bevorzugen statt zurück auf winzige 2er-Sprünge zu fallen
         fallback.sort(Comparator.comparingDouble(c -> {
            int ddx = c.x() - current.x();
            int ddy = c.y() - current.y();
            int ddz = c.z() - current.z();
            double eff = Math.hypot(ddx, ddz) + (ddy == 1 ? 0.55 : (ddy == -1 ? -0.25 : 0.0));
            return Math.abs(eff - targetDist);
         }));
         int topPool = Math.min(4, fallback.size());
         return fallback.get(random.nextInt(topPool));
      }
      return null;
   }

   /** Liefert den Material-Namen passend zur jeweiligen der 10 Schwierigkeitsstufen. */
   public static String pickBlockMaterialName(int nextJumpNumber, Random rng) {
      return pickBlockMaterialName(nextJumpNumber, 0, rng);
   }

   public static String pickBlockMaterialName(int nextJumpNumber, int fixedDifficultyLevel, Random rng) {
      Random random = rng == null ? new Random() : rng;
      String[] palette = resolveTier(nextJumpNumber, fixedDifficultyLevel).palette();
      return palette[random.nextInt(palette.length)];
   }

   public static String currentWeekId() {
      return weekIdFor(LocalDate.now(ZoneId.systemDefault()));
   }

   public static String weekIdFor(LocalDate date) {
      WeekFields iso = WeekFields.ISO;
      return String.format(Locale.ROOT, "%04d-W%02d", date.get(iso.weekBasedYear()), date.get(iso.weekOfWeekBasedYear()));
   }

   public static int effectiveWeekBest(ScoreEntry entry, String activeWeekId) {
      if (entry == null || activeWeekId == null) {
         return 0;
      }
      return activeWeekId.equals(entry.weekId()) ? Math.max(0, entry.weekBest()) : 0;
   }

   public static List<RankedEntry> sortAndRank(Collection<ScoreEntry> entries, SortMode mode, String activeWeekId) {
      if (entries == null || entries.isEmpty()) {
         return List.of();
      }
      SortMode safeMode = mode == null ? SortMode.BEST : mode;
      List<RankedEntry> list = new ArrayList<>();
      for (ScoreEntry e : entries) {
         if (e == null) {
            continue;
         }
         int best = Math.max(0, e.bestScore());
         int week = effectiveWeekBest(e, activeWeekId);
         int primaryVal = safeMode == SortMode.WEEK ? week : best;
         if (primaryVal <= 0) {
            continue;
         }
         list.add(new RankedEntry(
            0, e.uuid(), e.name() == null ? "Spieler" : e.name(),
            best, week, Math.max(0L, e.totalJumps()), Math.max(0L, e.bestTimeMs()), e.updatedAt()
         ));
      }

      Comparator<RankedEntry> primary = safeMode == SortMode.WEEK
         ? Comparator.comparingInt(RankedEntry::weekBest).reversed()
         : Comparator.comparingInt(RankedEntry::bestScore).reversed();
      // Berechnung: Mehr Sprünge gewinnen; bei gleicher Sprungzahl gewinnt die kürzere (schnellere) Zeit!
      Comparator<RankedEntry> fasterTime = Comparator.comparingLong(r -> r.bestTimeMs() > 0L ? r.bestTimeMs() : Long.MAX_VALUE);
      list.sort(primary
         .thenComparing(fasterTime)
         .thenComparing(Comparator.comparingInt(RankedEntry::bestScore).reversed())
         .thenComparing(Comparator.comparingLong(RankedEntry::totalJumps).reversed())
         .thenComparing(r -> r.name().toLowerCase(Locale.ROOT)));

      List<RankedEntry> out = new ArrayList<>(list.size());
      for (int i = 0; i < list.size(); i++) {
         out.add(list.get(i).withRank(i + 1));
      }
      return out;
   }

   public static String formatInt(long value) {
      return NumberFormat.getIntegerInstance(Locale.GERMANY).format(Math.max(0L, value));
   }

   public static String formatDurationMs(long ms) {
      long safe = Math.max(0L, ms);
      long totalTenths = safe / 100L;
      long tenths = totalTenths % 10L;
      long totalSec = totalTenths / 10L;
      long minutes = totalSec / 60L;
      long seconds = totalSec % 60L;
      return String.format(Locale.ROOT, "%02d:%02d.%d", minutes, seconds, tenths);
   }

   /**
    * Parst PlaceholderAPI-Parameter unter "parkour":
    * - "top_1_player" / "top_1_title" / "top_1_badge" / "top_1_full" / "top_1_score"
    * - "top_week_1_title" / "top_week_2_badge"
    */
   public static TopPlaceholderQuery parseTopPlaceholder(String parameter) {
      if (parameter == null) {
         return null;
      }
      String lower = parameter.trim().toLowerCase(Locale.ROOT);
      if (!lower.startsWith("top_")) {
         return null;
      }
      String rest = lower.substring(4);
      String[] parts = rest.split("_", 3);
      if (parts.length < 2) {
         return null;
      }
      Integer directRank = tryParseRank(parts[0]);
      if (directRank != null) {
         String field = parts.length == 2 ? parts[1] : parts[1] + "_" + parts[2];
         return new TopPlaceholderQuery(SortMode.BEST, directRank, field);
      }
      if (parts.length < 3) {
         return null;
      }
      Integer catRank = tryParseRank(parts[1]);
      if (catRank == null) {
         return null;
      }
      return new TopPlaceholderQuery(SortMode.parse(parts[0]), catRank, parts[2]);
   }

   public static String resolveTopField(List<RankedEntry> ranked, SortMode mode, int rank1Based, String field) {
      if (field == null || field.isBlank()) {
         return "";
      }
      RankedEntry entry = (ranked != null && rank1Based >= 1 && rank1Based <= ranked.size())
         ? ranked.get(rank1Based - 1) : null;
      int val = entry == null ? 0 : (mode == SortMode.WEEK ? entry.weekBest() : entry.bestScore());

      switch (field.toLowerCase(Locale.ROOT)) {
         case "player":
         case "owner":
         case "name":
            return entry == null ? "---" : entry.name();
         case "score":
         case "best":
         case "raw":
         case "jumps":
            return formatInt(val);
         case "week":
         case "woche":
            return entry == null ? "0" : formatInt(entry.weekBest());
         case "total":
            return entry == null ? "0" : formatInt(entry.totalJumps());
         case "time":
         case "zeit":
            return (entry == null || entry.bestTimeMs() <= 0L) ? "00:00.0" : formatDurationMs(entry.bestTimeMs());
         case "title":
            return formatRankTitle(entry, rank1Based);
         case "place":
         case "platz":
            return formatPlaceLabel(rank1Based);
         case "display":
         case "label":
            return formatPlayerDisplay(entry);
         case "badge":
            return formatJumpBadge(val);
         case "badge_time":
         case "badgetime":
            return formatJumpBadge(val, entry == null ? 0L : entry.bestTimeMs());
         case "full":
         case "podium":
         case "npc":
            return formatRankTitle(entry, rank1Based) + " " + formatJumpBadge(val);
         default:
            return null;
      }
   }

   /** Sauberer NPC-Titel ohne "#" und ohne Symbole/Sterne: "1. Platz - SpielerName" bzw. "5. Platz - Freier Platz". */
   public static String formatRankTitle(RankedEntry entry, int rank) {
      return formatPlaceLabel(rank) + " §8- " + formatPlayerDisplay(entry);
   }

   /** Nur der Spielername (oder "Freier Platz" wenn unbesetzt) – ideal für 3-Zeilen-NPCs unter %parkour_top_X_place%. */
   public static String formatPlayerDisplay(RankedEntry entry) {
      if (entry == null) {
         return "§7Freier Platz";
      }
      return "§f§l" + entry.name();
   }

   /** Klare Platz-Zeile im kompakten 2-Stufen-RGB-Verlauf ("1. Platz" .. "5. Platz", Citizens-256-Zeichen-sicher). */
   public static String formatPlaceLabel(int rank) {
      return ClanTopRanking.formatPlaceLabel(rank);
   }

   /** Kompaktes farbiges Sprung-Badge ohne Zeit ("✦ 196 Sprünge") – bricht in Citizens-NPC-Hologrammen niemals um! */
   public static String formatJumpBadge(int jumps) {
      int safe = Math.max(0, jumps);
      String num = formatInt(safe);
      String unit = safe == 1 ? "Sprung" : "Sprünge";
      if (safe >= 100) {
         return ClanTopRanking.rgbBold("#ff4d8d", "✦ ") + ClanTopRanking.rgbBold("#ffd166", num + " ") + ClanTopRanking.rgbBold("#56ccf2", unit) + "§r";
      } else if (safe >= 50) {
         return ClanTopRanking.rgbBold("#ff6bcb", "✦ ") + ClanTopRanking.rgbBold("#b388ff", num + " ") + ClanTopRanking.rgbBold("#56ccf2", unit) + "§r";
      } else if (safe >= 25) {
         return ClanTopRanking.rgbBold("#ffe259", "✦ ") + ClanTopRanking.rgbBold("#ffaa33", num + " ") + ClanTopRanking.rgbBold("#ff7b29", unit) + "§r";
      } else if (safe >= 1) {
         return ClanTopRanking.rgbBold("#7dff5a", "✦ ") + ClanTopRanking.rgbBold("#46f2da", num + " ") + ClanTopRanking.rgbBold("#60a5fa", unit) + "§r";
      }
      return ClanTopRanking.rgbBold("#cbd5e1", "✦ ") + ClanTopRanking.rgbBold("#94a3b8", num + " " + unit) + "§r";
   }

   /** Farbiges Sprung-Badge inkl. Zeit ("✦ 84 Sprünge | 01:02.4") für GUI-Lores & %parkour_top_X_badge_time%. */
   public static String formatJumpBadge(int jumps, long timeMs) {
      int safe = Math.max(0, jumps);
      String timeStr = timeMs > 0L ? formatDurationMs(timeMs) : "00:00.0";
      String jumpsPart = formatJumpBadge(safe).replace("§r", "");
      String timePart = safe > 0 && timeMs > 0L
         ? ClanTopRanking.rgbBold("#ffe259", timeStr) + "§r"
         : "§7" + timeStr + "§r";
      return jumpsPart + " §8| " + timePart;
   }

   /**
    * Erkennt jeden Fly-Befehl (inkl. Aliase und Plugin-Namespaces wie /essentials:fly oder /ga-system:fly),
    * damit /fly während eines Parkour-Laufs für alle Spieler – einschließlich Admins – vollständig blockiert wird.
    */
   public static boolean isFlyCommand(String rawMessage) {
      if (rawMessage == null) {
         return false;
      }
      String trimmed = rawMessage.trim();
      if (!trimmed.startsWith("/") || trimmed.length() < 2) {
         return false;
      }
      int spaceIdx = trimmed.indexOf(' ');
      String commandToken = (spaceIdx < 0 ? trimmed.substring(1) : trimmed.substring(1, spaceIdx))
         .toLowerCase(Locale.ROOT);
      int colonIdx = commandToken.lastIndexOf(':');
      String baseName = colonIdx >= 0 ? commandToken.substring(colonIdx + 1) : commandToken;
      return baseName.equals("fly") || baseName.equals("efly") || baseName.equals("flight");
   }

   /** Extrahiert bei "/fly <Spieler>" das erste Argument (Zielspieler), sonst null. */
   public static String extractFlyCommandTarget(String rawMessage) {
      if (!isFlyCommand(rawMessage)) {
         return null;
      }
      String[] parts = rawMessage.trim().split("\\s+");
      if (parts.length < 2 || parts[1].isBlank()) {
         return null;
      }
      return parts[1].trim();
   }

   public static final String DEFAULT_START_PLATE_MATERIAL = "POLISHED_BLACKSTONE_PRESSURE_PLATE";

   /** Normalisiert das konfigurierte Druckplatten-Material (Standard: POLISHED_BLACKSTONE_PRESSURE_PLATE). */
   public static String normalizeStartPlateMaterialName(String configured) {
      if (configured == null || configured.isBlank()) {
         return DEFAULT_START_PLATE_MATERIAL;
      }
      String norm = configured.trim().toUpperCase(Locale.ROOT);
      return norm.endsWith("_PRESSURE_PLATE") ? norm : DEFAULT_START_PLATE_MATERIAL;
   }

   /**
    * Verhindert das Starten eines neuen Parkour-Laufs mitten in einem aktiven Lauf,
    * damit der ursprüngliche Rückkehrpunkt (Startpunkt) nicht durch eine Luft-Position überschrieben wird.
    */
   public static boolean canStartNewRun(boolean alreadyInParkour) {
      return !alreadyInParkour;
   }

   /**
    * Wählt den Ziel-Rückkehrpunkt beim Beenden/Runterfallen:
    * - Start über Druckplatte + gesetzter Rückpunkt (/pk setreturn) -> nutzt den gesetzten Platten-Rückpunkt
    * - Start über Befehl (/pk / /parkour start) -> kehrt IMMER exakt zur Befehls-Position zurück
    */
   public static <T> T resolveReturnLocation(boolean startedFromPlate, T plateReturnLocation, T originLocation) {
      if (startedFromPlate && plateReturnLocation != null) {
         return plateReturnLocation;
      }
      return originLocation;
   }

   private static Integer tryParseRank(String token) {
      if (token == null || token.isEmpty()) {
         return null;
      }
      try {
         int v = Integer.parseInt(token);
         return (v >= 1 && v <= 50) ? v : null;
      } catch (NumberFormatException ignored) {
         return null;
      }
   }
}
