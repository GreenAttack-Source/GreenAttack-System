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
   void computesDoublingUpgradeCostsFrom250kToInfinityWithOverflowGuard() {
      double base = ClanTopRanking.DEFAULT_UPGRADE_BASE_COST; // 250k
      double mult = ClanTopRanking.DEFAULT_UPGRADE_MULTIPLIER; // 2.0

      assertEquals(250_000.0, ClanTopRanking.computeNextUpgradeCost(0, base, mult), 0.001);
      assertEquals(500_000.0, ClanTopRanking.computeNextUpgradeCost(1, base, mult), 0.001);
      assertEquals(1_000_000.0, ClanTopRanking.computeNextUpgradeCost(2, base, mult), 0.001);
      assertEquals(2_000_000.0, ClanTopRanking.computeNextUpgradeCost(3, base, mult), 0.001);
      assertEquals(4_000_000.0, ClanTopRanking.computeNextUpgradeCost(4, base, mult), 0.001);
      assertEquals(128_000_000.0, ClanTopRanking.computeNextUpgradeCost(9, base, mult), 0.001);

      // Überlaufschutz für astronomisch hohe Stufen
      assertEquals(-1.0, ClanTopRanking.computeNextUpgradeCost(100, base, mult), 0.001);

      // Gesamtinvestition: Level 0 = 0, Level 1 = 250k, Level 2 = 750k, Level 3 = 1.75M
      assertEquals(0.0, ClanTopRanking.computeTotalUpgradeInvestment(0, base, mult), 0.001);
      assertEquals(250_000.0, ClanTopRanking.computeTotalUpgradeInvestment(1, base, mult), 0.001);
      assertEquals(750_000.0, ClanTopRanking.computeTotalUpgradeInvestment(2, base, mult), 0.001);
      assertEquals(1_750_000.0, ClanTopRanking.computeTotalUpgradeInvestment(3, base, mult), 0.001);
   }

   @Test
   void sortsByUpgradesAndAllOtherCategoriesWithDeterministicTieBreaking() {
      RankedClan richLowUpg = clan("rich", "GoldCrew", "GOLD", "RichOwner", 2, 1, 5, 0, 5_000_000.0, 2);
      RankedClan maxUpg = clan("upg", "UpgradeKings", "UPG", "KingOwner", 4, 2, 10, 1, 100_000.0, 6);
      RankedClan bigArmy = clan("army", "MegaClan", "MEGA", "ArmyOwner", 18, 8, 12, 2, 10_000.0, 2);
      RankedClan landLords = clan("land", "Terra", "LAND", "LandOwner", 4, 2, 80, 1, 50_000.0, 0);

      // Standard: Upgrades DESC -> bei Gleichstand (rich=2, army=2) entscheidet Clan-Konto (rich > army)!
      List<RankedClan> byUpgrades = ClanTopRanking.sortAndRank(List.of(landLords, bigArmy, richLowUpg, maxUpg), TopSortMode.UPGRADES);
      assertEquals(List.of("upg", "rich", "army", "land"), byUpgrades.stream().map(RankedClan::clanKey).toList());
      assertEquals(1, byUpgrades.get(0).rank());
      assertEquals(4, byUpgrades.get(3).rank());

      List<RankedClan> byBalance = ClanTopRanking.sortAndRank(List.of(bigArmy, landLords, richLowUpg, maxUpg), TopSortMode.BALANCE);
      assertEquals(List.of("rich", "upg", "land", "army"), byBalance.stream().map(RankedClan::clanKey).toList());

      List<RankedClan> byMembers = ClanTopRanking.sortAndRank(List.of(richLowUpg, landLords, bigArmy, maxUpg), TopSortMode.MEMBERS);
      assertEquals("army", byMembers.get(0).clanKey());

      List<RankedClan> byChunks = ClanTopRanking.sortAndRank(List.of(richLowUpg, bigArmy, landLords, maxUpg), TopSortMode.CHUNKS);
      assertEquals("land", byChunks.get(0).clanKey());
   }

   @Test
   void parsesTopSortModesAndPlaceholdersForNpcPodiums() {
      assertEquals(TopSortMode.UPGRADES, TopSortMode.parse("upgrades"));
      assertEquals(TopSortMode.UPGRADES, TopSortMode.parse("level"));
      assertEquals(TopSortMode.BALANCE, TopSortMode.parse("konto"));
      assertEquals(TopSortMode.MEMBERS, TopSortMode.parse("mitglieder"));
      assertEquals(TopSortMode.CHUNKS, TopSortMode.parse("chunks"));
      assertEquals(TopSortMode.UPGRADES, TopSortMode.parse(null));

      var q1 = ClanTopRanking.parseTopPlaceholder("top_1_upgrades");
      assertNotNull(q1);
      assertEquals(TopSortMode.UPGRADES, q1.mode());
      assertEquals(1, q1.rank());
      assertEquals("upgrades", q1.field());

      var q2 = ClanTopRanking.parseTopPlaceholder("top_konto_3_balance");
      assertNotNull(q2);
      assertEquals(TopSortMode.BALANCE, q2.mode());
      assertEquals(3, q2.rank());
      assertEquals("balance", q2.field());

      var q3 = ClanTopRanking.parseTopPlaceholder("top_2_tag_plain");
      assertNotNull(q3);
      assertEquals(TopSortMode.UPGRADES, q3.mode());
      assertEquals(2, q3.rank());
      assertEquals("tag_plain", q3.field());

      assertNull(ClanTopRanking.parseTopPlaceholder("tag"));
      assertNull(ClanTopRanking.parseTopPlaceholder("top_0_name"));

      List<RankedClan> ranked = ClanTopRanking.sortAndRank(
         List.of(clan("water", "TeamWater", "WATER", "AQUVEX_THUNDER", 6, 3, 15, 1, 120_000.0, 5)),
         TopSortMode.UPGRADES
      );
      assertEquals("TeamWater", ClanTopRanking.resolveTopField(ranked, 1, "name"));
      assertEquals("WATER", ClanTopRanking.resolveTopField(ranked, 1, "tag_plain"));
      assertEquals("AQUVEX_THUNDER", ClanTopRanking.resolveTopField(ranked, 1, "owner"));
      assertEquals("5", ClanTopRanking.resolveTopField(ranked, 1, "upgrades_raw"));
      String richShowcase = ClanTopRanking.resolveTopField(ranked, 1, "upgrades");
      assertTrue(richShowcase.contains("§x"), "Soll RGB-Hex-Farbverlauf enthalten");
      assertTrue(richShowcase.length() <= 200, "Muss unter dem Citizens-256-Zeichen-Limit bleiben, war " + richShowcase.length());
      String strippedShowcase = richShowcase.replaceAll("(?i)§x(§[0-9a-f]){6}|§[0-9a-fk-or]", "");
      assertEquals("1. Platz - [WATER] - ✦ 5 Upgrades", strippedShowcase);
      String strippedTitle = ClanTopRanking.resolveTopField(ranked, 1, "title").replaceAll("(?i)§x(§[0-9a-f]){6}|§[0-9a-fk-or]", "");
      assertEquals("1. Platz - [WATER]", strippedTitle);
      String strippedPlace = ClanTopRanking.resolveTopField(ranked, 1, "place").replaceAll("(?i)§x(§[0-9a-f]){6}|§[0-9a-fk-or]", "");
      assertEquals("1. Platz", strippedPlace);
      String strippedDisplay = ClanTopRanking.resolveTopField(ranked, 1, "display").replaceAll("(?i)§x(§[0-9a-f]){6}|§[0-9a-fk-or]", "");
      assertEquals("[WATER]", strippedDisplay);
      assertEquals("6", ClanTopRanking.resolveTopField(ranked, 1, "members"));
      assertEquals("15", ClanTopRanking.resolveTopField(ranked, 1, "chunks"));
      assertEquals("---", ClanTopRanking.resolveTopField(ranked, 5, "owner"));
      assertEquals("0", ClanTopRanking.resolveTopField(ranked, 5, "upgrades_raw"));
      String emptyTitle = ClanTopRanking.resolveTopField(ranked, 5, "title").replaceAll("(?i)§x(§[0-9a-f]){6}|§[0-9a-fk-or]", "");
      assertEquals("5. Platz - Freier Platz", emptyTitle);
      String emptyDisplay = ClanTopRanking.resolveTopField(ranked, 5, "display").replaceAll("(?i)§x(§[0-9a-f]){6}|§[0-9a-fk-or]", "");
      assertEquals("Freier Platz", emptyDisplay);
      String emptyShowcase = ClanTopRanking.resolveTopField(ranked, 5, "upgrades").replaceAll("(?i)§x(§[0-9a-f]){6}|§[0-9a-fk-or]", "");
      assertEquals("5. Platz - Freier Platz - ✦ 0 Upgrades", emptyShowcase);
   }

   private static RankedClan clan(String key, String name, String tag, String owner, int members, int online,
                                  int chunks, int subgroups, double balance, int upgradeLevel) {
      return new RankedClan(
         0, key, name, tag, "[" + tag + "]", UUID.nameUUIDFromBytes(owner.getBytes()), owner, true,
         members, online, chunks, subgroups, 1, balance, String.format("%.2f $", balance), upgradeLevel, 1700000000000L, JoinMode.OPEN
      );
   }
}
