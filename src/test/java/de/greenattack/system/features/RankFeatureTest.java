package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.*;

import de.greenattack.system.features.RankFeature.RankUpgradeDecision;
import de.greenattack.system.features.RankFeature.UpgradeStatus;
import java.util.List;
import org.junit.jupiter.api.Test;

final class RankFeatureTest {

   private static final List<String> LADDER = List.of("kohle", "eisen", "gold", "diamond", "smaragd", "netherite");

   @Test
   void defaultOnlyPlayerGetsFirstRankWithoutRemovingDefault() {
      RankUpgradeDecision d = RankFeature.evaluateUpgrade(LADDER, List.of("default"), "eisen");
      assertEquals(UpgradeStatus.UPGRADE_ALLOWED, d.status());
      assertEquals(-1, d.currentHighestIndex());
      assertEquals(1, d.targetIndex());
      assertEquals("eisen", d.targetGroup());
      assertTrue(d.groupsToRemove().isEmpty(), "default darf niemals entfernt werden");
   }

   @Test
   void higherRankReplacesLowerManagedRankAndPreservesDefaultAndStaffGroups() {
      RankUpgradeDecision d = RankFeature.evaluateUpgrade(LADDER, List.of("default", "eisen", "team", "admin"), "netherite");
      assertEquals(UpgradeStatus.UPGRADE_ALLOWED, d.status());
      assertEquals(1, d.currentHighestIndex());
      assertEquals(5, d.targetIndex());
      assertEquals("netherite", d.targetGroup());
      assertEquals(List.of("eisen"), d.groupsToRemove(), "Nur der bisherige Rang (eisen) darf entfernt werden, nicht default/team/admin");
   }

   @Test
   void lowerOrSameRankIsBlockedAndCleansExistingDuplicates() {
      // Spieler hat smaragd, zieht eisen -> blockiert (kein Abstieg!)
      RankUpgradeDecision blocked = RankFeature.evaluateUpgrade(LADDER, List.of("default", "smaragd"), "eisen");
      assertEquals(UpgradeStatus.ALREADY_OWNED_OR_HIGHER, blocked.status());
      assertEquals(4, blocked.currentHighestIndex());
      assertTrue(blocked.groupsToRemove().isEmpty());

      // Spieler hat smaragd + eisen (altes Duplikat), zieht eisen -> blockiert & bereinigt eisen!
      RankUpgradeDecision dup = RankFeature.evaluateUpgrade(LADDER, List.of("default", "smaragd", "eisen", "supporter"), "eisen");
      assertEquals(UpgradeStatus.ALREADY_OWNED_OR_HIGHER, dup.status());
      assertEquals(4, dup.currentHighestIndex());
      assertEquals(List.of("eisen"), dup.groupsToRemove(), "Doppelter niedrigerer Rang muss bereinigt werden, smaragd/default/supporter bleiben");

      // Nach Admin-Entfernung von smaragd (nur noch default) -> eisen darf wieder gekauft/gezogen werden!
      RankUpgradeDecision afterAdminRemove = RankFeature.evaluateUpgrade(LADDER, List.of("default"), "eisen");
      assertEquals(UpgradeStatus.UPGRADE_ALLOWED, afterAdminRemove.status());
   }

   @Test
   void unknownOrDefaultTargetIsRejected() {
      assertEquals(UpgradeStatus.UNKNOWN_TARGET, RankFeature.evaluateUpgrade(LADDER, List.of("default"), "default").status());
      assertEquals(UpgradeStatus.UNKNOWN_TARGET, RankFeature.evaluateUpgrade(LADDER, List.of("default"), "admin").status());
   }

   @Test
   void configDefaultsMergeNeverReAddsDefaultExampleRanksWhenCustomRanksExist() {
      org.bukkit.configuration.file.YamlConfiguration defaults = new org.bukkit.configuration.file.YamlConfiguration();
      defaults.set("enforce-single-rank-on-join", true);
      defaults.set("messages.grant-success", "&aOK");
      defaults.set("ranks.natur.group", "natur");
      defaults.set("ranks.premium.group", "premium");
      defaults.set("ranks.titan.group", "titan");

      org.bukkit.configuration.file.YamlConfiguration userCfg = new org.bukkit.configuration.file.YamlConfiguration();
      userCfg.set("ranks.kohle.group", "kohle");
      userCfg.set("ranks.eisen.group", "eisen");

      boolean changed = ConfigDefaults.mergeConfigurations(defaults, userCfg, "ranks");
      assertTrue(changed, "Fehlende neue Optionen müssen weiterhin ergänzt werden");
      assertTrue(userCfg.getBoolean("enforce-single-rank-on-join"));
      assertEquals("&aOK", userCfg.getString("messages.grant-success"));
      assertTrue(userCfg.contains("ranks.kohle"));
      assertTrue(userCfg.contains("ranks.eisen"));
      assertFalse(userCfg.contains("ranks.natur"), "Standard-Rang natur darf nicht wieder hinzugefügt werden");
      assertFalse(userCfg.contains("ranks.premium"), "Standard-Rang premium darf nicht wieder hinzugefügt werden");
      assertFalse(userCfg.contains("ranks.titan"), "Standard-Rang titan darf nicht wieder hinzugefügt werden");

      // Bei komplett neuer/leerer Config (ohne ranks-Abschnitt) werden Standard-Ränge normal angelegt
      org.bukkit.configuration.file.YamlConfiguration freshCfg = new org.bukkit.configuration.file.YamlConfiguration();
      assertTrue(ConfigDefaults.mergeConfigurations(defaults, freshCfg, "ranks"));
      assertTrue(freshCfg.contains("ranks.natur"));
      assertTrue(freshCfg.contains("ranks.premium"));
      assertTrue(freshCfg.contains("ranks.titan"));
   }
}
