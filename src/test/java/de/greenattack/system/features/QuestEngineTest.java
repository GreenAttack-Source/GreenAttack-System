package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.*;

import de.greenattack.system.features.QuestEngine.QuestDef;
import de.greenattack.system.features.QuestEngine.QuestScope;
import de.greenattack.system.features.QuestEngine.QuestType;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

final class QuestEngineTest {

   @Test
   void wildcardFiltersAndDeterministicRotationWorkAcrossServers() {
      QuestDef oreQuest = new QuestDef("daily:ores", QuestScope.DAILY, QuestType.MINE_BLOCKS, "Erze",
         Material.DIAMOND_ORE, 40, Set.of("*_ORE"), 2500, 50, List.of(), List.of());
      assertTrue(oreQuest.matchesFilter("DIAMOND_ORE"));
      assertTrue(oreQuest.matchesFilter("DEEPSLATE_IRON_ORE"));
      assertFalse(oreQuest.matchesFilter("STONE"));

      List<QuestDef> pool = List.of(
         oreQuest,
         new QuestDef("daily:a", QuestScope.DAILY, QuestType.KILL_MOBS, "A", Material.IRON_SWORD, 10, Set.of(), 1000, 20, List.of(), List.of()),
         new QuestDef("daily:b", QuestScope.DAILY, QuestType.PARKOUR_JUMPS, "B", Material.FEATHER, 25, Set.of(), 1000, 20, List.of(), List.of()),
         new QuestDef("daily:c", QuestScope.DAILY, QuestType.FISH_ITEMS, "C", Material.FISHING_ROD, 10, Set.of(), 1000, 20, List.of(), List.of()),
         new QuestDef("daily:d", QuestScope.DAILY, QuestType.SELL_EARN, "D", Material.EMERALD, 5000, Set.of(), 1000, 20, List.of(), List.of())
      );

      List<QuestDef> lobby = QuestEngine.pickActiveQuests(pool, "2026-12-27", 0, 4);
      List<QuestDef> survival = QuestEngine.pickActiveQuests(pool, "2026-12-27", 0, 4);
      assertEquals(4, lobby.size());
      assertEquals(lobby, survival);

      ZonedDateTime now = ZonedDateTime.of(2026, 12, 27, 15, 0, 0, 0, ZoneId.of("Europe/Berlin"));
      assertEquals("2026-12-27", QuestEngine.currentPeriodId(now, QuestScope.DAILY));
      assertEquals("2026-W52", QuestEngine.currentPeriodId(now, QuestScope.WEEKLY));
      assertTrue(QuestEngine.progressBar(50, 100, 10).contains("50%"));
   }
}
