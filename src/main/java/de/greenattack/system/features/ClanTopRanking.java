package de.greenattack.system.features;

import de.greenattack.system.features.ClanModel.JoinMode;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Sortier-, Punkte- und Placeholder-Logik für die Top-Clan-Rangliste (/clan top GUI & %clan_top_*%).
 * Vollständig unabhängig von Bukkit-Laufzeitklassen, damit alle Sortierungen und Platzhalter
 * direkt per JUnit-5 getestet werden können.
 */
final class ClanTopRanking {

   enum TopSortMode {
      SCORE("score", "Macht-Score", "Gesamtwertung aus Mitgliedern, Chunks, Untergruppen & Clan-Konto"),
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
            return SCORE;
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
            case "score":
            case "macht":
            case "power":
            case "gesamt":
            case "top":
            default:
               return SCORE;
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
      long score,
      long createdAt,
      JoinMode joinMode
   ) {
      RankedClan withRank(int newRank) {
         return new RankedClan(
            newRank, this.clanKey, this.name, this.tagPlain, this.formattedTag,
            this.ownerUuid, this.ownerName, this.ownerOnline, this.members, this.onlineMembers,
            this.chunks, this.subgroups, this.homes, this.balance, this.balanceLabel,
            this.score, this.createdAt, this.joinMode
         );
      }
   }

   record TopPlaceholderQuery(TopSortMode mode, int rank, String field) {
   }

   private ClanTopRanking() {
   }

   /**
    * Transparenter Clan-Macht-Score:
    * 100 Pkt. pro Mitglied + 25 Pkt. pro Chunk + 50 Pkt. pro Untergruppe + 1 Pkt. pro 1.000$ im Clan-Konto.
    */
   static long computePowerScore(int members, int chunks, int subgroups, double balance) {
      long memberPts = Math.max(0, members) * 100L;
      long chunkPts = Math.max(0, chunks) * 25L;
      long subPts = Math.max(0, subgroups) * 50L;
      long moneyPts = (balance > 0.0 && Double.isFinite(balance)) ? (long) Math.floor(balance / 1000.0) : 0L;
      return memberPts + chunkPts + subPts + moneyPts;
   }

   static List<RankedClan> sortAndRank(List<RankedClan> input, TopSortMode mode) {
      if (input == null || input.isEmpty()) {
         return List.of();
      }
      TopSortMode safeMode = mode == null ? TopSortMode.SCORE : mode;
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
         case SCORE:
         default:
            primary = Comparator.comparingLong(RankedClan::score).reversed();
            break;
      }
      copy.sort(primary
         .thenComparing(Comparator.comparingLong(RankedClan::score).reversed())
         .thenComparing(Comparator.comparingInt(RankedClan::members).reversed())
         .thenComparing(c -> c.name() == null ? "" : c.name().toLowerCase(Locale.ROOT)));

      List<RankedClan> ranked = new ArrayList<>(copy.size());
      for (int i = 0; i < copy.size(); i++) {
         ranked.add(copy.get(i).withRank(i + 1));
      }
      return ranked;
   }

   static String formatScore(long score) {
      return NumberFormat.getIntegerInstance(Locale.GERMANY).format(Math.max(0L, score));
   }

   /**
    * Parst Placeholder-Parameter wie:
    * - "top_1_name", "top_1_tag", "top_1_tag_plain", "top_1_owner", "top_1_balance", "top_1_members", "top_1_chunks", "top_1_score"
    * - "top_konto_1_owner", "top_members_2_tag", "top_chunks_3_chunks", "top_score_1_score"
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
         return new TopPlaceholderQuery(TopSortMode.SCORE, directRank, field);
      }

      // Form B: top_<category>_<rank>_<field>
      if (parts.length < 3) {
         return null;
      }
      int secondUnderscore = parts[2].indexOf('_');
      String rankToken;
      String field;
      if (secondUnderscore > 0) {
         rankToken = parts[1];
         field = parts[2];
      } else {
         rankToken = parts[1];
         field = parts[2];
      }
      Integer catRank = tryParseRank(rankToken);
      if (catRank == null) {
         return null;
      }
      TopSortMode mode = TopSortMode.parse(parts[0]);
      return new TopPlaceholderQuery(mode, catRank, field);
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
         case "score":
         case "macht":
            return entry == null ? "0" : formatScore(entry.score());
         default:
            return null;
      }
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
