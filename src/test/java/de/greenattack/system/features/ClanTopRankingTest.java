package de.greenattack.system.features;

import de.greenattack.system.features.ClanModel.JoinMode;
import de.greenattack.system.features.ClanTopRanking.RankedClan;
import de.greenattack.system.features.ClanTopRanking.TopSortMode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ClanTopRankingTest {

   @Test
   void computesPowerScoreAcrossAllMetrics() {
      // 6 * 100 + 20 * 25 + 2 * 50 + floor(250_000 / 1000) = 600 + 500 + 100 + 250 = 1450
      assertEquals(1450L, ClanTopRanking.computePowerScore(6, 20, 2, 250_000.0));
      assertEquals(0L, ClanTopRanking.computePowerScore(-2, -1, -1, -500.0));
      assertEquals(100L, ClanTopRanking.computePowerScore(1, 0, 0, 999.99));
      assertEquals(101L, ClanTopRanking.computePowerScore(1, 0, 0, 1000.0));
   }

   @Test
   void sortsByAllFourCategoriesWithDeterministicTieBreaking() {
      RankedClan richSmall = clan("rich", "GoldCrew", "GOLD", "RichOwner", 2, 1, 5, 0, 5_000_000.0);
      RankedClan bigArmy = clan("army", "MegaClan", "MEGA", "ArmyOwner", 18, 8, 10, 2, 10_000.0);
      RankedClan landLords = clan("land", "Terra", "LAND", "LandOwner", 4, 2, 80, 1, 50_000.0);

      List<RankedClan> byBalance = ClanTopRanking.sortAndRank(List.of(bigArmy, landLords, richSmall), TopSortMode.BALANCE);
      assertEquals(List.of("rich", "land", "army"), byBalance.stream().map(RankedClan::clanKey).toList());
      assertEquals(1, byBalance.get(0).rank());
      assertEquals(2, byBalance.get(1).rank());
      assertEquals(3, byBalance.get(2).rank());

      List<RankedClan> byMembers = ClanTopRanking.sortAndRank(List.of(richSmall, landLords, bigArmy), TopSortMode.MEMBERS);
      assertEquals(List.of("army", "land", "rich"), byMembers.stream().map(RankedClan::clanKey).toList());

      List<RankedClan> byChunks = ClanTopRanking.sortAndRank(List.of(richSmall, bigArmy, landLords), TopSortMode.CHUNKS);
      assertEquals(List.of("land", "army", "rich"), byChunks.stream().map(RankedClan::clanKey).toList());

      // Score: rich=5325, land=2500, army=2160
      List<RankedClan> byScore = ClanTopRanking.sortAndRank(List.of(bigArmy, landLords, richSmall), TopSortMode.SCORE);
      assertEquals(List.of("rich", "land", "army"), byScore.stream().map(RankedClan::clanKey).toList());
   }

   @Test
   void parsesTopSortModesAndPlaceholdersForNpcPodiums() {
      assertEquals(TopSortMode.SCORE, TopSortMode.parse("macht"));
      assertEquals(TopSortMode.BALANCE, TopSortMode.parse("konto"));
      assertEquals(TopSortMode.MEMBERS, TopSortMode.parse("mitglieder"));
      assertEquals(TopSortMode.CHUNKS, TopSortMode.parse("chunks"));
      assertEquals(TopSortMode.SCORE, TopSortMode.parse(null));

      var q1 = ClanTopRanking.parseTopPlaceholder("top_1_owner");
      assertNotNull(q1);
      assertEquals(TopSortMode.SCORE, q1.mode());
      assertEquals(1, q1.rank());
      assertEquals("owner", q1.field());

      var q2 = ClanTopRanking.parseTopPlaceholder("top_konto_3_balance");
      assertNotNull(q2);
      assertEquals(TopSortMode.BALANCE, q2.mode());
      assertEquals(3, q2.rank());
      assertEquals("balance", q2.field());

      var q3 = ClanTopRanking.parseTopPlaceholder("top_2_tag_plain");
      assertNotNull(q3);
      assertEquals(TopSortMode.SCORE, q3.mode());
      assertEquals(2, q3.rank());
      assertEquals("tag_plain", q3.field());

      assertNull(ClanTopRanking.parseTopPlaceholder("tag"));
      assertNull(ClanTopRanking.parseTopPlaceholder("top_0_name"));

      List<RankedClan> ranked = ClanTopRanking.sortAndRank(
         List.of(clan("water", "TeamWater", "WATER", "AQUVEX_THUNDER", 6, 3, 15, 1, 120_000.0)),
         TopSortMode.SCORE
      );
      assertEquals("TeamWater", ClanTopRanking.resolveTopField(ranked, 1, "name"));
      assertEquals("WATER", ClanTopRanking.resolveTopField(ranked, 1, "tag_plain"));
      assertEquals("AQUVEX_THUNDER", ClanTopRanking.resolveTopField(ranked, 1, "owner"));
      assertEquals("6", ClanTopRanking.resolveTopField(ranked, 1, "members"));
      assertEquals("15", ClanTopRanking.resolveTopField(ranked, 1, "chunks"));
      assertEquals("---", ClanTopRanking.resolveTopField(ranked, 5, "owner"));
      assertEquals("0", ClanTopRanking.resolveTopField(ranked, 5, "members"));
   }

   private static RankedClan clan(String key, String name, String tag, String owner, int members, int online,
                                  int chunks, int subgroups, double balance) {
      long score = ClanTopRanking.computePowerScore(members, chunks, subgroups, balance);
      return new RankedClan(
         0, key, name, tag, "[" + tag + "]", UUID.nameUUIDFromBytes(owner.getBytes()), owner, true,
         members, online, chunks, subgroups, 1, balance, String.format("%.2f $", balance), score, 1700000000000L, JoinMode.OPEN
      );
   }
}
