package de.greenattack.system.features;

import de.greenattack.system.features.ClanModel.JoinMode;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Sortier-, Upgrade-Preis- und Placeholder-Logik für die Top-Clan-Rangliste (/clan top GUI,
 * /clan upgrades & %clan_top_*%). Vollständig unabhängig von Bukkit-Laufzeitklassen für JUnit-5.
 */
final class ClanTopRanking {

   static final double DEFAULT_UPGRADE_BASE_COST = 250_000.0;
   static final double DEFAULT_UPGRADE_MULTIPLIER = 2.0;
   static final double MAX_SAFE_UPGRADE_COST = 1.0e15;

   enum TopSortMode {
      UPGRADES("upgrades", "Upgrades", "Sortiert nach der höchsten Clan-Upgrade-Stufe"),
      BALANCE("konto", "Clan-Konto", "Sortiert nach dem höchsten Guthaben im Clan-Konto"),
      MEMBERS("mitglieder", "Mitglieder", "Sortiert nach den meisten Clan-Mitgliedern"),
      CHUNKS("chunks", "Clan-Chunks", "Sortiert nach den meisten gesicherten Clan-Chunks");

      final String key;
      final String label;
      final String description;

      TopSortMode(String key, String label, String description) {
         this.key = key;
         this.label = label;
         this.description = description;
      }

      static TopSortMode parse(String raw) {
         if (raw == null || raw.isBlank()) {
            return UPGRADES;
         }
         switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "konto":
            case "geld":
            case "money":
            case "balance":
            case "bank":
               return BALANCE;
            case "mitglieder":
            case "member":
            case "members":
            case "groesse":
            case "größe":
               return MEMBERS;
            case "chunks":
            case "chunk":
            case "land":
            case "gebiet":
               return CHUNKS;
            case "upgrades":
            case "upgrade":
            case "level":
            case "stufe":
            case "score":
            case "macht":
            case "top":
            default:
               return UPGRADES;
         }
      }
   }

   record RankedClan(
      int rank,
      String clanKey,
      String name,
      String tagPlain,
      String formattedTag,
      UUID ownerUuid,
      String ownerName,
      boolean ownerOnline,
      int members,
      int onlineMembers,
      int chunks,
      int subgroups,
      int homes,
      double balance,
      String balanceLabel,
      int upgradeLevel,
      long createdAt,
      JoinMode joinMode
   ) {
      RankedClan withRank(int newRank) {
         return new RankedClan(
            newRank, this.clanKey, this.name, this.tagPlain, this.formattedTag,
            this.ownerUuid, this.ownerName, this.ownerOnline, this.members, this.onlineMembers,
            this.chunks, this.subgroups, this.homes, this.balance, this.balanceLabel,
            this.upgradeLevel, this.createdAt, this.joinMode
         );
      }
   }

   record TopPlaceholderQuery(TopSortMode mode, int rank, String field) {
   }

   private ClanTopRanking() {
   }

   /**
    * Preis für das nächste Upgrade (currentLevel -> currentLevel + 1).
    * Standard: Upgrade #1 (Level 0->1) = 250.000 $, jede weitere Stufe verdoppelt sich (2x) bis ins Unendliche.
    * Gibt -1.0 zurück, falls der Preis das sichere Zahlenlimit (1e15) überschreitet.
    */
   static double computeNextUpgradeCost(int currentLevel, double baseCost, double multiplier) {
      int safeLevel = Math.max(0, currentLevel);
      double safeBase = (Double.isFinite(baseCost) && baseCost > 0.0) ? baseCost : DEFAULT_UPGRADE_BASE_COST;
      double safeMult = (Double.isFinite(multiplier) && multiplier >= 1.0) ? multiplier : DEFAULT_UPGRADE_MULTIPLIER;
      double raw = safeBase * Math.pow(safeMult, safeLevel);
      if (!Double.isFinite(raw) || raw > MAX_SAFE_UPGRADE_COST) {
         return -1.0;
      }
      return Math.rint(raw * 100.0) / 100.0;
   }

   /** Summe aller bisher für 0..currentLevel investierten Upgrade-Kosten. */
   static double computeTotalUpgradeInvestment(int currentLevel, double baseCost, double multiplier) {
      int safeLevel = Math.max(0, currentLevel);
      if (safeLevel == 0) {
         return 0.0;
      }
      double sum = 0.0;
      for (int i = 0; i < safeLevel; i++) {
         double step = computeNextUpgradeCost(i, baseCost, multiplier);
         if (step < 0.0 || !Double.isFinite(sum + step) || (sum + step) > MAX_SAFE_UPGRADE_COST * 10.0) {
            return MAX_SAFE_UPGRADE_COST * 10.0;
         }
         sum += step;
      }
      return Math.rint(sum * 100.0) / 100.0;
   }

   static List<RankedClan> sortAndRank(List<RankedClan> input, TopSortMode mode) {
      if (input == null || input.isEmpty()) {
         return List.of();
      }
      TopSortMode safeMode = mode == null ? TopSortMode.UPGRADES : mode;
      List<RankedClan> copy = new ArrayList<>(input);
      Comparator<RankedClan> primary;
      switch (safeMode) {
         case BALANCE:
            primary = Comparator.comparingDouble(RankedClan::balance).reversed();
            break;
         case MEMBERS:
            primary = Comparator.comparingInt(RankedClan::members).reversed()
               .thenComparing(Comparator.comparingInt(RankedClan::onlineMembers).reversed());
            break;
         case CHUNKS:
            primary = Comparator.comparingInt(RankedClan::chunks).reversed();
            break;
         case UPGRADES:
         default:
            primary = Comparator.comparingInt(RankedClan::upgradeLevel).reversed();
            break;
      }
      copy.sort(primary
         .thenComparing(Comparator.comparingInt(RankedClan::upgradeLevel).reversed())
         .thenComparing(Comparator.comparingDouble(RankedClan::balance).reversed())
         .thenComparing(Comparator.comparingInt(RankedClan::members).reversed())
         .thenComparing(Comparator.comparingInt(RankedClan::chunks).reversed())
         .thenComparing(c -> c.name() == null ? "" : c.name().toLowerCase(Locale.ROOT)));

      List<RankedClan> ranked = new ArrayList<>(copy.size());
      for (int i = 0; i < copy.size(); i++) {
         ranked.add(copy.get(i).withRank(i + 1));
      }
      return ranked;
   }

   static String formatInt(long value) {
      return NumberFormat.getIntegerInstance(Locale.GERMANY).format(Math.max(0L, value));
   }

   /**
    * Parst Placeholder-Parameter wie:
    * - "top_1_name", "top_1_tag", "top_1_tag_plain", "top_1_owner", "top_1_upgrades", "top_1_balance", "top_1_members", "top_1_chunks"
    * - "top_upgrades_1_owner", "top_konto_2_balance", "top_members_3_tag", "top_chunks_1_chunks"
    */
   static TopPlaceholderQuery parseTopPlaceholder(String parameter) {
      if (parameter == null) {
         return null;
      }
      String lower = parameter.trim().toLowerCase(Locale.ROOT);
      if (!lower.startsWith("top_")) {
         return null;
      }
      String rest = lower.substring(4);
      if (rest.isEmpty()) {
         return null;
      }
      String[] parts = rest.split("_", 3);
      if (parts.length < 2) {
         return null;
      }

      // Form A: top_<rank>_<field>
      Integer directRank = tryParseRank(parts[0]);
      if (directRank != null) {
         String field = parts.length == 2 ? parts[1] : parts[1] + "_" + parts[2];
         return new TopPlaceholderQuery(TopSortMode.UPGRADES, directRank, field);
      }

      // Form B: top_<category>_<rank>_<field>
      if (parts.length < 3) {
         return null;
      }
      Integer catRank = tryParseRank(parts[1]);
      if (catRank == null) {
         return null;
      }
      TopSortMode mode = TopSortMode.parse(parts[0]);
      return new TopPlaceholderQuery(mode, catRank, parts[2]);
   }

   static String resolveTopField(List<RankedClan> ranked, int rank1Based, String field) {
      if (field == null || field.isBlank()) {
         return "";
      }
      RankedClan entry = (ranked != null && rank1Based >= 1 && rank1Based <= ranked.size())
         ? ranked.get(rank1Based - 1)
         : null;
      switch (field.toLowerCase(Locale.ROOT)) {
         case "name":
            return entry == null ? "---" : entry.name();
         case "tag":
            return entry == null ? "---" : entry.formattedTag();
         case "tag_plain":
            return entry == null ? "---" : entry.tagPlain();
         case "owner":
            return entry == null || entry.ownerName() == null || entry.ownerName().isBlank() ? "---" : entry.ownerName();
         case "balance":
         case "konto":
            return entry == null ? "0,00 $" : entry.balanceLabel();
         case "members":
         case "mitglieder":
            return entry == null ? "0" : Integer.toString(entry.members());
         case "online":
            return entry == null ? "0" : Integer.toString(entry.onlineMembers());
         case "chunks":
            return entry == null ? "0" : Integer.toString(entry.chunks());
         case "subgroups":
         case "untergruppen":
            return entry == null ? "0" : Integer.toString(entry.subgroups());
         case "upgrades":
         case "upgrade":
         case "podium":
         case "npc":
            return formatTopUpgradeShowcase(entry, rank1Based);
         case "upgrades_raw":
         case "upgrade_raw":
         case "level":
         case "score":
         case "macht":
            return entry == null ? "0" : formatInt(entry.upgradeLevel());
         case "title":
            return formatTopRankTitle(entry, rank1Based);
         case "place":
         case "platz":
            return formatPlaceLabel(rank1Based);
         case "display":
         case "label":
            return formatClanDisplay(entry);
         case "badge":
            return formatUpgradeBadge(entry == null ? 0 : entry.upgradeLevel());
         default:
            return null;
      }
   }

   /**
    * Saubere RGB-Gradient-Anzeige für NPC-Podeste & Hologramme ohne unlesbare Symbole im Titel:
    * z. B. "1. Platz - [WATER] - ✦ 5 Upgrades" bzw. "5. Platz - Freier Platz - ✦ 0 Upgrades"
    */
   static String formatTopUpgradeShowcase(RankedClan entry, int rank1Based) {
      String titlePart = formatTopRankTitle(entry, rank1Based);
      String badge = formatUpgradeBadge(entry == null ? 0 : entry.upgradeLevel());
      return titlePart + " §8- " + badge;
   }

   /**
    * Reiner Rang-Titel ohne Symbole, ohne "#" und ohne Clan-Namen (nur Platz + Clan-Tag):
    * z. B. "1. Platz - [WATER]" bzw. "5. Platz - Freier Platz"
    */
   static String formatTopRankTitle(RankedClan entry, int rank1Based) {
      return formatPlaceLabel(rank1Based) + " §8- " + formatClanDisplay(entry);
   }

   /** Nur der farbige Clan-Tag (oder "Freier Platz" wenn unbesetzt) – ideal für 3-Zeilen-NPCs unter %..._place%. */
   static String formatClanDisplay(RankedClan entry) {
      if (entry == null) {
         return "§7Freier Platz";
      }
      return (entry.formattedTag() != null && !entry.formattedTag().isBlank()) ? entry.formattedTag() : "§f[" + entry.tagPlain() + "]";
   }

   /** Klare Platz-Zeile im kompakten 2-Stufen-RGB-Verlauf ("1. Platz" .. "5. Platz", Citizens-256-Zeichen-sicher). */
   static String formatPlaceLabel(int rank) {
      String num = rank + ".";
      if (rank == 1) {
         return rgbBold("#ffe259", num + " ") + rgbBold("#ffa751", "Platz") + "§r";
      }
      if (rank == 2) {
         return rgbBold("#e0f7ff", num + " ") + rgbBold("#7ad7ff", "Platz") + "§r";
      }
      if (rank == 3) {
         return rgbBold("#ffbe76", num + " ") + rgbBold("#e67e22", "Platz") + "§r";
      }
      if (rank <= 5) {
         return rgbBold("#a8ff78", num + " ") + rgbBold("#46f2da", "Platz") + "§r";
      }
      return "§7" + num + " Platz";
   }

   static String formatUpgradeBadge(int level) {
      int safe = Math.max(0, level);
      String num = formatInt(safe);
      String unit = safe == 1 ? "Upgrade" : "Upgrades";
      if (safe >= 10) {
         return rgbBold("#ff4d8d", "✦ ") + rgbBold("#ffd166", num + " ") + rgbBold("#56ccf2", unit) + "§r";
      }
      if (safe >= 5) {
         return rgbBold("#ff6bcb", "✦ ") + rgbBold("#b388ff", num + " ") + rgbBold("#56ccf2", unit) + "§r";
      }
      if (safe >= 1) {
         return rgbBold("#c084fc", "✦ ") + rgbBold("#60a5fa", num + " ") + rgbBold("#46f2da", unit) + "§r";
      }
      return rgbBold("#cbd5e1", "✦ ") + rgbBold("#94a3b8", num + " " + unit) + "§r";
   }

   static String rgbBold(String hex, String text) {
      if (text == null || text.isEmpty()) {
         return "";
      }
      String h = hex == null ? "ffffff" : hex.trim().replace("#", "");
      if (h.length() != 6) {
         h = "ffffff";
      }
      StringBuilder out = new StringBuilder(16 + text.length());
      out.append("§x");
      for (int i = 0; i < 6; i++) {
         out.append('§').append(Character.toLowerCase(h.charAt(i)));
      }
      out.append("§l").append(text);
      return out.toString();
   }

   static String hexGradient(String text, boolean bold, String... hexStops) {
      if (text == null || text.isEmpty()) {
         return "";
      }
      if (hexStops == null || hexStops.length == 0) {
         return (bold ? "§l" : "") + text;
      }
      int[][] rgb = new int[hexStops.length][3];
      for (int i = 0; i < hexStops.length; i++) {
         String h = hexStops[i] == null ? "ffffff" : hexStops[i].trim().replace("#", "");
         if (h.length() != 6) {
            h = "ffffff";
         }
         int val = Integer.parseInt(h, 16);
         rgb[i][0] = (val >> 16) & 0xFF;
         rgb[i][1] = (val >> 8) & 0xFF;
         rgb[i][2] = val & 0xFF;
      }
      int total = text.codePointCount(0, text.length());
      StringBuilder out = new StringBuilder(text.length() * 18);
      int idx = 0;
      for (int off = 0; off < text.length(); ) {
         int cp = text.codePointAt(off);
         off += Character.charCount(cp);
         if (Character.isWhitespace(cp)) {
            out.appendCodePoint(cp);
            idx++;
            continue;
         }
         double t = total <= 1 ? 0.0 : (double) idx / (total - 1);
         double scaled = t * (rgb.length - 1);
         int seg = rgb.length == 1 ? 0 : Math.min((int) scaled, rgb.length - 2);
         double frac = rgb.length == 1 ? 0.0 : scaled - seg;
         int r = rgb.length == 1 ? rgb[0][0] : (int) Math.round(rgb[seg][0] + (rgb[seg + 1][0] - rgb[seg][0]) * frac);
         int g = rgb.length == 1 ? rgb[0][1] : (int) Math.round(rgb[seg][1] + (rgb[seg + 1][1] - rgb[seg][1]) * frac);
         int b = rgb.length == 1 ? rgb[0][2] : (int) Math.round(rgb[seg][2] + (rgb[seg + 1][2] - rgb[seg][2]) * frac);
         String hex = String.format(Locale.ROOT, "%02x%02x%02x", r, g, b);
         out.append("§x");
         for (int c = 0; c < 6; c++) {
            out.append('§').append(hex.charAt(c));
         }
         if (bold) {
            out.append("§l");
         }
         out.appendCodePoint(cp);
         idx++;
      }
      return out.toString() + "§r";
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
