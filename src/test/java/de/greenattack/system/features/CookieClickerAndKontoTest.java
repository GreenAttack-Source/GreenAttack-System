package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.greenattack.system.features.CookieClickerFeature.BlockKey;
import de.greenattack.system.features.CookieClickerFeature.ClickRateTracker;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CookieClickerAndKontoTest {

   @Test
   void clickRateTrackerCountsCpsWithoutBlockingAnySpeed() {
      ClickRateTracker tracker = new ClickRateTracker();
      long now = 10_000L;
      for (int i = 0; i < 20; i++) {
         now += 40L;
         tracker.recordClick(now);
      }
      assertEquals(20.0, tracker.currentCps(now), 0.001);
      // After 1.5 seconds of inactivity, sliding window clears to 0 CPS
      assertEquals(0.0, tracker.currentCps(now + 1500L), 0.001);
   }

   @Test
   void blockKeyRoundTripSerialization() {
      BlockKey key = new BlockKey("world_lobby", -42, 68, 129);
      BlockKey parsed = BlockKey.parse(key.serialize());
      assertEquals(key, parsed);
      assertNull(BlockKey.parse("invalid;only;three"));
      assertNull(BlockKey.parse("world;notanint;1;2"));
   }

   @Test
   void kontoRoundingAndClanWithdrawPermissionAreConsistent() {
      assertEquals(12.35, KontoFeature.round2(12.345), 0.0001);
      assertEquals(0.0, KontoFeature.round2(Double.NaN), 0.0001);
      assertEquals(0.0, KontoFeature.round2(Double.POSITIVE_INFINITY), 0.0001);

      assertTrue(ClanModel.PERMISSIONS.contains("konto_withdraw"), "ClanModel must include konto_withdraw permission");
      assertEquals("Clan-Konto auszahlen", ClanModel.permissionLabel("konto_withdraw"));

      Set<String> parsed = ClanModel.parsePermissions("members_view, konto_withdraw, unknown_perm");
      assertTrue(parsed.contains("konto_withdraw"));
      assertTrue(parsed.contains("members_view"));
      assertFalse(parsed.contains("unknown_perm"));
      assertEquals("members_view,konto_withdraw", ClanModel.joinPermissions(parsed));
   }

   @Test
   void tabCompletionCoversCookieClickerGiveblockAndKontoCommands() {
      var ccRoot = CookieClickerFeature.completeAdminArgs(new String[]{""}, java.util.List.of("Tobia", "Alex"));
      assertTrue(ccRoot.contains("giveblock"));
      assertTrue(ccRoot.contains("block"));
      assertTrue(ccRoot.contains("set"));
      assertTrue(ccRoot.contains("remove"));

      var ccGiveBlockPlayers = CookieClickerFeature.completeAdminArgs(new String[]{"giveblock", "to"}, java.util.List.of("Tobia", "Alex"));
      assertEquals(java.util.List.of("Tobia"), ccGiveBlockPlayers);

      var ccGiveBlockAmounts = CookieClickerFeature.completeAdminArgs(new String[]{"giveblock", "Tobia", ""}, java.util.List.of("Tobia"));
      assertTrue(ccGiveBlockAmounts.contains("1"));

      var kontoUser = KontoFeature.completeKontoArgs(new String[]{""}, false, java.util.List.of("2", "3"));
      assertTrue(kontoUser.contains("clan"));
      assertTrue(kontoUser.contains("einzahlen"));
      assertTrue(kontoUser.contains("auszahlen"));
      assertFalse(kontoUser.contains("reload"));

      var kontoAdmin = KontoFeature.completeKontoArgs(new String[]{"re"}, true, java.util.List.of("2"));
      assertEquals(java.util.List.of("reload"), kontoAdmin);

      var kontoSlots = KontoFeature.completeKontoArgs(new String[]{"einzahlen", ""}, false, java.util.List.of("2", "3"));
      assertEquals(java.util.List.of("2", "3"), kontoSlots);

      var kontoClanSubs = KontoFeature.completeKontoArgs(new String[]{"clan", ""}, false, java.util.List.of("1", "2"));
      assertTrue(kontoClanSubs.contains("einzahlen"));
      assertTrue(kontoClanSubs.contains("auszahlen"));

      var defaultSlots = KontoFeature.completeKontoArgs(new String[]{"einzahlen", ""}, false, null);
      assertEquals(java.util.List.of("1", "2", "3", "4"), defaultSlots);
   }

   @Test
   void kontoPrimaryAccountIsFreeRenameableAndSupportsMemberAccess() {
      assertTrue(KontoFeature.isPrimarySlotFree(1));
      assertFalse(KontoFeature.isPrimarySlotFree(2));
      assertFalse(KontoFeature.isPrimarySlotFree(3));

      assertEquals("Mein Tresor", KontoFeature.validateAccountName("&aMein Tresor"));
      assertNull(KontoFeature.validateAccountName("   "));
      assertNull(KontoFeature.validateAccountName("1234567890123456789012345"));

      java.util.UUID owner = java.util.UUID.randomUUID();
      java.util.UUID friend = java.util.UUID.randomUUID();
      java.util.UUID stranger = java.util.UUID.randomUUID();
      java.util.Map<java.util.UUID, String> members = new java.util.LinkedHashMap<>();
      members.put(friend, "Alex");

      assertTrue(KontoFeature.canAccessAccount(owner, owner, members));
      assertTrue(KontoFeature.canAccessAccount(owner, friend, members));
      assertFalse(KontoFeature.canAccessAccount(owner, stranger, members));
      assertFalse(KontoFeature.canAccessAccount(owner, null, members));
   }

   @Test
   void kontoHistoryClassifierMapsAmountsToEmeraldAndRedstoneItemsAndBlocks() {
      var smallIn = KontoFeature.classifyHistoryEntry("&8[20.12. 19:30] &a+500,00 $ &7(Einzahlung)", 10000.0);
      assertEquals(org.bukkit.Material.EMERALD, smallIn.material());
      assertFalse(smallIn.glow());

      var largeIn = KontoFeature.classifyHistoryEntry("&8[20.12. 19:30] &a+25.000,00 $ &7(Einzahlung)", 10000.0);
      assertEquals(org.bukkit.Material.EMERALD_BLOCK, largeIn.material());
      assertTrue(largeIn.glow());

      var smallOut = KontoFeature.classifyHistoryEntry("&8[20.12. 19:30] &c-250,00 $ &7(Auszahlung)", 10000.0);
      assertEquals(org.bukkit.Material.REDSTONE, smallOut.material());
      assertFalse(smallOut.glow());

      var largeOut = KontoFeature.classifyHistoryEntry("&8[20.12. 19:30] &c-15,000.50$ &7(Auszahlung)", 10000.0);
      assertEquals(org.bukkit.Material.REDSTONE_BLOCK, largeOut.material());
      assertTrue(largeOut.glow());

      var memberAdd = KontoFeature.classifyHistoryEntry("&8[20.12. 19:30] &b+Mitglied: &fAlex", 10000.0);
      assertEquals(org.bukkit.Material.LIME_DYE, memberAdd.material());

      var memberRem = KontoFeature.classifyHistoryEntry("&8[25.12.2026 | 11:58] &c-Mitglied: &fAlex", 10000.0);
      assertEquals(org.bukkit.Material.ORANGE_DYE, memberRem.material());

      var newDateDeposit = KontoFeature.classifyHistoryEntry("&8[25.12.2026 | 11:58] &a+100,00 $ &7von &fAQUVEX_THUNDER", 10000.0);
      assertEquals(org.bukkit.Material.EMERALD, newDateDeposit.material());

      String formattedNow = java.time.LocalDateTime.of(2026, 12, 25, 11, 58).format(KontoFeature.HISTORY_TIME);
      assertEquals("25.12.2026 | 11:58", formattedNow);

      var sample = java.util.List.of(
         org.bukkit.Material.DIAMOND,
         org.bukkit.Material.NETHERITE_SWORD,
         org.bukkit.Material.GOLD_INGOT,
         org.bukkit.Material.EMERALD_BLOCK
      );
      assertEquals(4, KontoFeature.filterIconMaterials(sample, "").size());
      assertEquals(java.util.List.of(org.bukkit.Material.NETHERITE_SWORD), KontoFeature.filterIconMaterials(sample, "sword"));
      assertEquals(java.util.List.of(org.bukkit.Material.EMERALD_BLOCK), KontoFeature.filterIconMaterials(sample, "emerald block"));
   }

   @Test
   void kontoAndClanKontoMySqlYamlSerializationAndConflictResolutionWork() {
      var friendId = java.util.UUID.randomUUID();
      var bank = new KontoFeature.PlayerBank();
      bank.updatedAt = 2000L;
      var slot1 = new KontoFeature.SubAccount(1, "Mein Tresor", org.bukkit.Material.DIAMOND, 12345.67);
      slot1.members.put(friendId, "Cediber");
      slot1.history.add("&8[25.12.2026 | 13:30] &a+12.345,67 $ &7(Einzahlung)");
      bank.subAccounts.put(1, slot1);

      var slot2 = new KontoFeature.SubAccount(2, "Sparkonto", org.bukkit.Material.EMERALD, 500.0);
      bank.subAccounts.put(2, slot2);

      String yaml = KontoFeature.serializePlayerBankYaml(bank);
      var restored = KontoFeature.deserializePlayerBankYaml(yaml, 2000L);
      assertEquals(2, restored.subAccounts.size());
      assertEquals("Mein Tresor", restored.subAccounts.get(1).name);
      assertEquals(org.bukkit.Material.DIAMOND, restored.subAccounts.get(1).icon);
      assertEquals(12345.67, restored.subAccounts.get(1).balance, 0.001);
      assertEquals("Cediber", restored.subAccounts.get(1).members.get(friendId));
      assertEquals(1, restored.subAccounts.get(1).history.size());
      assertEquals(500.0, restored.subAccounts.get(2).balance, 0.001);

      // Newer incoming timestamp wins; older stale incoming cannot overwrite newer data
      var older = new KontoFeature.PlayerBank();
      older.updatedAt = 1000L;
      older.subAccounts.put(1, new KontoFeature.SubAccount(1, "Alt", org.bukkit.Material.GOLD_INGOT, 10.0));
      assertFalse(KontoFeature.shouldApplyIncomingPlayerBank(restored, older));
      assertTrue(KontoFeature.shouldApplyIncomingPlayerBank(older, restored));

      // Empty default bank on a fresh server must never beat meaningful bank data
      var emptyDefault = new KontoFeature.PlayerBank();
      emptyDefault.updatedAt = 0L;
      emptyDefault.subAccounts.put(1, new KontoFeature.SubAccount(1, "Haupt-Konto", org.bukkit.Material.GOLD_INGOT, 0.0));
      assertFalse(KontoFeature.hasMeaningfulPlayerBankData(emptyDefault));
      assertTrue(KontoFeature.hasMeaningfulPlayerBankData(restored));
      assertTrue(KontoFeature.shouldApplyIncomingPlayerBank(emptyDefault, restored));

      // Clan-Konto history YAML round-trip & conflict resolution
      var clanHist = java.util.List.of(
         "&8[25.12.2026 | 13:20] &a+5.000,00 $ &7von &fTobia",
         "&8[25.12.2026 | 13:25] &c-1.000,00 $ &7durch &fTobia"
      );
      String clanYaml = KontoFeature.serializeClanHistoryYaml(clanHist);
      assertEquals(clanHist, KontoFeature.deserializeClanHistoryYaml(clanYaml));

      var cbOld = new KontoFeature.ClanBank();
      cbOld.balance = 100.0;
      cbOld.updatedAt = 1000L;
      var cbNew = new KontoFeature.ClanBank();
      cbNew.balance = 4000.0;
      cbNew.updatedAt = 2000L;
      assertTrue(KontoFeature.shouldApplyIncomingClanBank(cbOld, cbNew));
      assertFalse(KontoFeature.shouldApplyIncomingClanBank(cbNew, cbOld));
   }

   @Test
   void bankAdminTabCompletionSupportsBothPlayersAndClansWhenActive() {
      var players = java.util.List.of("Tobia", "Cediber");
      var clans = java.util.List.of("TeamWater", "GreenGang");
      var unlocked = java.util.List.of("1", "2");
      var locked = java.util.List.of("3", "4");
      var members = java.util.List.of("Cediber");
      var icons = java.util.List.of("DIAMOND", "DIAMOND_BLOCK", "GOLD_INGOT");

      // Arg 1 with Clan enabled: contains both players & clans + admin actions
      var arg1WithClan = KontoFeature.completeBankAdminArgs(new String[]{""}, players, clans, true, false, unlocked, locked, members, icons);
      assertTrue(arg1WithClan.contains("Tobia"));
      assertTrue(arg1WithClan.contains("TeamWater"));
      assertTrue(arg1WithClan.contains("reload"));
      assertTrue(arg1WithClan.contains("sync"));

      // Arg 1 with Clan disabled: contains players, NO clans
      var arg1NoClan = KontoFeature.completeBankAdminArgs(new String[]{""}, players, clans, false, false, unlocked, locked, members, icons);
      assertTrue(arg1NoClan.contains("Tobia"));
      assertFalse(arg1NoClan.contains("TeamWater"));

      // Arg 2 after Player -> full player admin commands
      var playerActs = KontoFeature.completeBankAdminArgs(new String[]{"Tobia", ""}, players, clans, true, false, unlocked, locked, members, icons);
      assertTrue(playerActs.contains("info"));
      assertTrue(playerActs.contains("gui"));
      assertTrue(playerActs.contains("set"));
      assertTrue(playerActs.contains("give"));
      assertTrue(playerActs.contains("take"));
      assertTrue(playerActs.contains("reset"));
      assertTrue(playerActs.contains("unlock"));
      assertTrue(playerActs.contains("lock"));
      assertTrue(playerActs.contains("rename"));
      assertTrue(playerActs.contains("icon"));
      assertTrue(playerActs.contains("addmember"));
      assertTrue(playerActs.contains("removemember"));
      assertTrue(playerActs.contains("history"));
      assertTrue(playerActs.contains("clearhistory"));

      // Arg 2 after Clan -> full clan admin commands
      var clanActs = KontoFeature.completeBankAdminArgs(new String[]{"TeamWater", ""}, players, clans, true, true, unlocked, locked, members, icons);
      assertEquals(KontoFeature.BANKADMIN_CLAN_ACTIONS, clanActs);

      // Arg 3 & 4 for Player & Clan
      assertEquals(java.util.List.of("1", "2"),
         KontoFeature.completeBankAdminArgs(new String[]{"Tobia", "set", ""}, players, clans, true, false, unlocked, locked, members, icons));
      assertEquals(java.util.List.of("3", "4"),
         KontoFeature.completeBankAdminArgs(new String[]{"Tobia", "unlock", ""}, players, clans, true, false, unlocked, locked, members, icons));
      assertEquals(java.util.List.of("2"),
         KontoFeature.completeBankAdminArgs(new String[]{"Tobia", "lock", ""}, players, clans, true, false, unlocked, locked, members, icons));
      assertEquals(java.util.List.of("force"),
         KontoFeature.completeBankAdminArgs(new String[]{"Tobia", "lock", "2", ""}, players, clans, true, false, unlocked, locked, members, icons));
      assertEquals(java.util.List.of("Cediber"),
         KontoFeature.completeBankAdminArgs(new String[]{"Tobia", "removemember", "1", ""}, players, clans, true, false, unlocked, locked, members, icons));
      assertEquals(java.util.List.of("DIAMOND", "DIAMOND_BLOCK"),
         KontoFeature.completeBankAdminArgs(new String[]{"Tobia", "icon", "1", "dia"}, players, clans, true, false, unlocked, locked, members, icons));
      assertTrue(KontoFeature.completeBankAdminArgs(new String[]{"TeamWater", "give", ""}, players, clans, true, true, unlocked, locked, members, icons).contains("10k"));
   }
}
