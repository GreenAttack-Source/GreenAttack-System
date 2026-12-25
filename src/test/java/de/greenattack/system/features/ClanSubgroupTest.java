package de.greenattack.system.features;

import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClanSubgroupTest {

   @Test
   void clanModelIncludesSubgroupsPermissionAndLabel() {
      assertTrue(ClanModel.PERMISSIONS.contains("subgroups"));
      assertEquals("Untergruppen verwalten", ClanModel.permissionLabel("subgroups"));

      Set<String> parsed = ClanModel.parsePermissions("chunks, subgroups, konto_withdraw");
      assertTrue(parsed.contains("subgroups"));
      assertEquals("chunks,subgroups,konto_withdraw", ClanModel.joinPermissions(parsed));
   }

   @Test
   void subgroupNameValidationAndNormalizationWork() {
      assertEquals("Bau Team", ClanSubgroupManager.validateName("&bBau   Team", 2, 20));
      assertEquals("bau_team", ClanSubgroupManager.normalizeKey("Bau Team"));
      assertEquals("Grün-Team_1", ClanSubgroupManager.validateName("Grün-Team_1", 2, 20));
      assertNull(ClanSubgroupManager.validateName("A", 2, 20));
      assertNull(ClanSubgroupManager.validateName("123456789012345678901", 2, 20));
      assertNull(ClanSubgroupManager.validateName("Bad$Name!", 2, 20));
   }

   @Test
   void subgroupEditAndBuildPermissionsMatchRules() {
      UUID subOwner = UUID.randomUUID();
      UUID subMember = UUID.randomUUID();
      UUID clanAdmin = UUID.randomUUID();
      UUID otherClanMember = UUID.randomUUID();

      var sub = new ClanSubgroupManager.SubgroupData("bauteam", "Bauteam", subOwner, 1000L);
      sub.members.add(subMember);

      // Bearbeiten: Besitzer ODER Rolle mit 'subgroups' (bzw. Clan-Owner)
      assertTrue(ClanSubgroupManager.canEditSubgroup(subOwner, false, sub));
      assertTrue(ClanSubgroupManager.canEditSubgroup(clanAdmin, true, sub));
      assertFalse(ClanSubgroupManager.canEditSubgroup(subMember, false, sub));
      assertFalse(ClanSubgroupManager.canEditSubgroup(otherClanMember, false, sub));

      // Bauen in Untergruppen-Chunks: Besitzer, Mitglied, 'subgroups'-Rolle / Clan-Owner
      assertTrue(ClanSubgroupManager.canBuildInSubgroup(subOwner, false, sub));
      assertTrue(ClanSubgroupManager.canBuildInSubgroup(subMember, false, sub));
      assertTrue(ClanSubgroupManager.canBuildInSubgroup(clanAdmin, true, sub));
      assertFalse(ClanSubgroupManager.canBuildInSubgroup(otherClanMember, false, sub));
   }

   @Test
   void subgroupChunkActionbarAndInfoFormattingIncludeClanAndSubgroupDetails() {
      assertEquals("[WATER] &8» &bBauteam", ClaimFeature.formatSubgroupOwnerLabel("[WATER]", "Bauteam"));
      assertEquals("[WATER]", ClaimFeature.formatSubgroupOwnerLabel("[WATER]", ""));

      var lines = ClaimFeature.formatSubgroupInfoLines("[WATER]", "TeamWater", "Bauteam", "AQUVEX_THUNDER", java.util.List.of("Cediber", "Alex"));
      assertEquals(3, lines.size());
      assertTrue(lines.get(1).contains("[WATER]"));
      assertFalse(lines.get(1).contains("TeamWater"));
      assertTrue(lines.get(1).contains("Bauteam"));
      assertTrue(lines.get(2).contains("AQUVEX_THUNDER"));
      assertTrue(lines.get(2).contains("Cediber, Alex"));

      var emptyMemberLines = ClaimFeature.formatSubgroupInfoLines("[WATER]", "TeamWater", "Bauteam", "AQUVEX_THUNDER", java.util.List.of());
      assertTrue(emptyMemberLines.get(2).contains("keine weiteren"));

      var playerLines = ClaimFeature.formatPlayerChunkInfoLines("AQUVEX_THUNDER", java.util.List.of("Cediber"));
      assertEquals(2, playerLines.size());
      assertTrue(playerLines.get(0).contains("Spieler-Chunk"));
      assertTrue(playerLines.get(1).contains("AQUVEX_THUNDER"));
      assertTrue(playerLines.get(1).contains("Cediber"));

      var clanLines = ClaimFeature.formatClanChunkInfoLines("[WATER]", "TeamWater", java.util.List.of("AQUVEX_THUNDER", "Cediber"));
      assertEquals(2, clanLines.size());
      assertTrue(clanLines.get(0).contains("Clan-Chunk"));
      assertTrue(clanLines.get(1).contains("[WATER]"));
      assertFalse(clanLines.get(1).contains("TeamWater"));
      assertTrue(clanLines.get(1).contains("AQUVEX_THUNDER, Cediber"));
   }

   @Test
   void subgroupSettingsRespectMainClanSettingsAndRolesEnforcePermissions() {
      // PvP Member: Haupt-Clan-Setting AUS sperrt Untergruppen-Setting immer!
      assertTrue(ClanSubgroupManager.settingDependsOnMainClan("pvp_member"));
      assertFalse(ClanSubgroupManager.effectiveSetting("pvp_member", false, true));
      assertFalse(ClanSubgroupManager.effectiveSetting("pvp_member", false, false));
      assertFalse(ClanSubgroupManager.effectiveSetting("pvp_member", true, false));
      assertTrue(ClanSubgroupManager.effectiveSetting("pvp_member", true, true));

      // Explosionen: unabhängig vom Haupt-Clan-Setting (eigenständig für Untergruppen-Chunks)
      assertFalse(ClanSubgroupManager.settingDependsOnMainClan("explosion"));
      assertTrue(ClanSubgroupManager.effectiveSetting("explosion", false, true));
      assertFalse(ClanSubgroupManager.effectiveSetting("explosion", true, false));
      assertFalse(ClanSubgroupManager.effectiveSetting("explosion", false, false));
      assertTrue(ClanSubgroupManager.effectiveSetting("explosion", true, true));

      // Untergruppen-Rollen-Validierung
      assertEquals("Bauleiter", ClanSubgroupManager.validateRoleName("&eBauleiter"));
      assertNull(ClanSubgroupManager.validateRoleName("owner"));
      assertNull(ClanSubgroupManager.validateRoleName("member"));
      assertNull(ClanSubgroupManager.validateRoleName("Besitzer"));

      // Rollen-Permissions inkl. optionalem Haupt-Clan-Cap
      UUID owner = UUID.randomUUID();
      UUID builder = UUID.randomUUID();
      UUID outsider = UUID.randomUUID();
      var sub = new ClanSubgroupManager.SubgroupData("bauteam", "Bauteam", owner, 1000L);
      sub.ensureSystemRoles(Set.of("members_view", "roles_view"));
      sub.roles.put("bauleiter", new ClanSubgroupManager.SubgroupRole("bauleiter", "Bauleiter", 50, Set.of("chunks", "roles_edit", "settings"), false));
      sub.members.add(builder);
      sub.memberRoles.put(builder, "bauleiter");

      // Besitzer hat immer alle Rechte
      assertTrue(ClanSubgroupManager.hasSubgroupPermission(owner, false, false, true, sub, "chunks"));
      assertTrue(ClanSubgroupManager.hasSubgroupPermission(owner, false, false, true, sub, "settings"));

      // Bauleiter ohne strict cap: darf chunks & roles_edit & settings
      assertTrue(ClanSubgroupManager.hasSubgroupPermission(builder, false, false, false, sub, "chunks"));
      assertTrue(ClanSubgroupManager.hasSubgroupPermission(builder, false, false, false, sub, "roles_edit"));
      assertFalse(ClanSubgroupManager.hasSubgroupPermission(builder, false, false, false, sub, "rename"));

      // Bauleiter mit strict cap: braucht passendes Haupt-Clan-Recht
      assertFalse(ClanSubgroupManager.hasSubgroupPermission(builder, false, false, true, sub, "chunks"));
      assertTrue(ClanSubgroupManager.hasSubgroupPermission(builder, false, true, true, sub, "chunks"));

      // Nicht-Mitglied ohne 'subgroups'-Recht hat keinen Zugriff
      assertFalse(ClanSubgroupManager.hasSubgroupPermission(outsider, false, true, false, sub, "chunks"));
      // Clan-Verwalter mit 'subgroups'-Recht darf immer
      assertTrue(ClanSubgroupManager.hasSubgroupPermission(outsider, true, false, true, sub, "chunks"));
   }

   @Test
   void clanAdminKontoAndSubgroupTabCompletionCoversAllNewActions() {
      var kontoActions = ClanFeature.completeAdminKontoArgs(new String[]{"konto", "TeamWater", ""});
      assertTrue(kontoActions.contains("info"));
      assertTrue(kontoActions.contains("set"));
      assertTrue(kontoActions.contains("give"));
      assertTrue(kontoActions.contains("take"));
      assertTrue(kontoActions.contains("history"));

      var kontoAmounts = ClanFeature.completeAdminKontoArgs(new String[]{"konto", "TeamWater", "set", ""});
      assertTrue(kontoAmounts.contains("1k"));

      var subActions = ClanFeature.completeAdminSubgroupArgs(new String[]{"subgroup", "TeamWater", ""}, java.util.List.of("Bauteam"), java.util.List.of("Tobia"), java.util.List.of("Bauleiter"));
      assertTrue(subActions.contains("list"));
      assertTrue(subActions.contains("create"));
      assertTrue(subActions.contains("delete"));
      assertTrue(subActions.contains("role"));
      assertTrue(subActions.contains("settings"));
      assertTrue(subActions.contains("chunk"));

      var subSettings = ClanFeature.completeAdminSubgroupArgs(new String[]{"subgroup", "TeamWater", "settings", "Bauteam", ""}, java.util.List.of("Bauteam"), java.util.List.of("Tobia"), java.util.List.of());
      assertEquals(java.util.List.of("pvp", "explosion"), subSettings);

      var subRoles = ClanFeature.completeAdminSubgroupArgs(new String[]{"subgroup", "TeamWater", "role", "Bauteam", "assign", "Tobia", ""}, java.util.List.of("Bauteam"), java.util.List.of("Tobia"), java.util.List.of("Bauleiter"));
      assertEquals(java.util.List.of("Bauleiter"), subRoles);
   }

   @Test
   void subgroupDatabaseYamlSerializationRoundTripsMembersAndRoles() {
      UUID owner = UUID.randomUUID();
      UUID memberA = UUID.randomUUID();
      UUID memberB = UUID.randomUUID();

      var src = new ClanSubgroupManager.SubgroupData("bauteam", "Bauteam", owner, 12345L);
      src.ensureSystemRoles(Set.of("members_view", "roles_view"));
      src.roles.put("bauleiter", new ClanSubgroupManager.SubgroupRole("bauleiter", "Bauleiter", 50, Set.of("chunks", "settings"), false));
      src.members.add(memberA);
      src.members.add(memberB);
      src.memberRoles.put(memberA, "bauleiter");
      src.memberRoles.put(memberB, ClanSubgroupManager.ROLE_MEMBER);

      String rolesYaml = ClanSubgroupManager.serializeRolesYaml(src);
      String membersYaml = ClanSubgroupManager.serializeMembersYaml(src);

      var dst = new ClanSubgroupManager.SubgroupData("bauteam", "Bauteam", owner, 12345L);
      ClanSubgroupManager.deserializeRolesYaml(rolesYaml, dst, Set.of("members_view", "roles_view"));
      ClanSubgroupManager.deserializeMembersYaml(membersYaml, dst);

      assertTrue(dst.roles.containsKey("bauleiter"));
      assertEquals(50, dst.roles.get("bauleiter").weight);
      assertTrue(dst.roles.get("bauleiter").permissions.contains("chunks"));
      assertTrue(dst.members.contains(memberA));
      assertTrue(dst.members.contains(memberB));
      assertEquals("bauleiter", dst.memberRoles.get(memberA));
      assertEquals(ClanSubgroupManager.ROLE_MEMBER, dst.memberRoles.get(memberB));
   }

   @Test
   void playerSubgroupTabCompletionCoversAllActionsChunksRolesAndSettings() {
      var subs = java.util.List.of("Bauteam", "PvP");
      var clanMems = java.util.List.of("Tobia", "Cediber");
      var subMems = java.util.List.of("Cediber");
      var allRoles = java.util.List.of("Besitzer", "Bauleiter", "Mitglied");
      var editableRoles = java.util.List.of("Bauleiter", "Mitglied");
      var customRoles = java.util.List.of("Bauleiter");

      var actions = ClanFeature.completePlayerSubgroupArgs(new String[]{"subgroups", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles);
      assertTrue(actions.contains("chunk"));
      assertTrue(actions.contains("roles"));
      assertTrue(actions.contains("role"));
      assertTrue(actions.contains("settings"));
      assertTrue(actions.contains("create"));
      assertTrue(actions.contains("delete"));

      var subPick = ClanFeature.completePlayerSubgroupArgs(new String[]{"untergruppe", "chunk", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles);
      assertEquals(subs, subPick);

      var chunkActs = ClanFeature.completePlayerSubgroupArgs(new String[]{"untergruppe", "chunk", "Bauteam", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles);
      assertEquals(java.util.List.of("claim", "unclaim", "clear", "info"), chunkActs);

      var roleActs = ClanFeature.completePlayerSubgroupArgs(new String[]{"subgroups", "role", "Bauteam", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles);
      assertTrue(roleActs.contains("create"));
      assertTrue(roleActs.contains("delete"));
      assertTrue(roleActs.contains("weight"));
      assertTrue(roleActs.contains("perm"));
      assertTrue(roleActs.contains("assign"));

      var rolePerms = ClanFeature.completePlayerSubgroupArgs(new String[]{"subgroups", "role", "Bauteam", "perm", "Bauleiter", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles);
      assertTrue(rolePerms.contains("chunks"));
      assertTrue(rolePerms.contains("settings"));

      var rolePermState = ClanFeature.completePlayerSubgroupArgs(new String[]{"subgroups", "role", "Bauteam", "perm", "Bauleiter", "chunks", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles);
      assertEquals(java.util.List.of("on", "off"), rolePermState);

      var settingsKeys = ClanFeature.completePlayerSubgroupArgs(new String[]{"subgroups", "settings", "Bauteam", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles);
      assertEquals(java.util.List.of("pvp", "explosion"), settingsKeys);

      // When player is already in a subgroup (1-subgroup rule), subgroup name is skipped in Tab-Complete & command resolution!
      assertEquals(java.util.List.of("claim", "unclaim", "clear", "info"),
         ClanFeature.completePlayerSubgroupArgs(new String[]{"untergruppe", "chunk", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles, true));
      assertEquals(java.util.List.of("pvp", "explosion"),
         ClanFeature.completePlayerSubgroupArgs(new String[]{"untergruppe", "settings", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles, true));
      assertEquals(java.util.List.of("on", "off"),
         ClanFeature.completePlayerSubgroupArgs(new String[]{"untergruppe", "settings", "pvp", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles, true));
      assertEquals(java.util.List.of("list", "create", "delete", "info", "weight", "perm", "assign"),
         ClanFeature.completePlayerSubgroupArgs(new String[]{"untergruppe", "role", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles, true));
      assertEquals(java.util.List.of("on", "off"),
         ClanFeature.completePlayerSubgroupArgs(new String[]{"untergruppe", "role", "perm", "Bauleiter", "chunks", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles, true));
      assertEquals(subMems,
         ClanFeature.completePlayerSubgroupArgs(new String[]{"untergruppe", "remove", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles, true));
      assertEquals(editableRoles,
         ClanFeature.completePlayerSubgroupArgs(new String[]{"untergruppe", "setrole", "Cediber", ""}, subs, clanMems, subMems, allRoles, editableRoles, customRoles, true));

      // Command arg resolution injects own subgroup automatically while preserving explicit subgroup names
      String[] resolvedChunk = ClanFeature.resolvePlayerSubgroupArgs(new String[]{"untergruppe", "chunk", "claim"}, "Test", n -> n.equalsIgnoreCase("Test"));
      assertEquals(java.util.List.of("untergruppe", "chunk", "Test", "claim"), java.util.List.of(resolvedChunk));

      String[] resolvedSettings = ClanFeature.resolvePlayerSubgroupArgs(new String[]{"untergruppe", "settings", "pvp", "on"}, "Test", n -> n.equalsIgnoreCase("Test"));
      assertEquals(java.util.List.of("untergruppe", "settings", "Test", "pvp", "on"), java.util.List.of(resolvedSettings));

      String[] resolvedRole = ClanFeature.resolvePlayerSubgroupArgs(new String[]{"untergruppe", "role", "create", "Bauleiter", "50"}, "Test", n -> n.equalsIgnoreCase("Test"));
      assertEquals(java.util.List.of("untergruppe", "role", "Test", "create", "Bauleiter", "50"), java.util.List.of(resolvedRole));

      String[] explicitOther = ClanFeature.resolvePlayerSubgroupArgs(new String[]{"untergruppe", "chunk", "Andere", "claim"}, "Test", n -> n.equalsIgnoreCase("Andere"));
      assertEquals(java.util.List.of("untergruppe", "chunk", "Andere", "claim"), java.util.List.of(explicitOther));
   }

   @Test
   void clanSettingsCommandCompletionAndBooleanParserSupportExplosionAndPvp() {
      var keys = ClanFeature.completeClanSettingsArgs(new String[]{"settings", ""});
      assertEquals(java.util.List.of("join", "explosion", "pvp"), keys);

      assertEquals(java.util.List.of("invite", "close", "open"),
         ClanFeature.completeClanSettingsArgs(new String[]{"settings", "join", ""}));
      assertEquals(java.util.List.of("true", "false"),
         ClanFeature.completeClanSettingsArgs(new String[]{"settings", "explosion", ""}));
      assertEquals(java.util.List.of("true", "false"),
         ClanFeature.completeClanSettingsArgs(new String[]{"settings", "pvp", ""}));

      assertEquals(Boolean.TRUE, ClanFeature.parseBooleanSettingValue("true"));
      assertEquals(Boolean.TRUE, ClanFeature.parseBooleanSettingValue("an"));
      assertEquals(Boolean.FALSE, ClanFeature.parseBooleanSettingValue("false"));
      assertEquals(Boolean.FALSE, ClanFeature.parseBooleanSettingValue("aus"));
      assertNull(ClanFeature.parseBooleanSettingValue("maybe"));
   }

   @Test
   void clanChatFormatIncludesSubgroupAndSubgroupRoleWhenPresent() {
      String template = "&8[&dClan&8] &7%role% &f%player%&8: &f%message%";
      String withoutSub = ClanSubgroupManager.formatClanChatTemplate(template, "Owner", null, null, "AQUVEX_THUNDER", "test");
      assertEquals("&8[&dClan&8] &7Owner &fAQUVEX_THUNDER&8: &ftest", withoutSub);

      String withSub = ClanSubgroupManager.formatClanChatTemplate(template, "Owner", "Test", "Besitzer", "AQUVEX_THUNDER", "test");
      assertEquals("&8[&dClan&8] &7Owner &8[&bTest&8] &7Besitzer &fAQUVEX_THUNDER&8: &ftest", withSub);
   }

   @Test
   void mobTeleportSpiralSearchAndLargeHitboxClearanceWork() {
      var spiral = MobTeleportUtil.generateSortedSpiralOffsets(5);
      assertFalse(spiral.isEmpty());
      assertEquals(0, spiral.get(0)[0]);
      assertEquals(0, spiral.get(0)[1]);
      int prevDistSq = -1;
      for (int[] o : spiral) {
         int distSq = o[0] * o[0] + o[1] * o[1];
         assertTrue(distSq >= prevDistSq, "Spiral offsets must be sorted nearest-first");
         prevDistSq = distSq;
      }

      // Large mob (e.g. Happy Ghast width=4.0, height=4.0) uses exact 4x4x4 hitbox clearance (not inflated 5x5x5)
      assertEquals(2.0, MobTeleportUtil.computeClearanceHalfWidth(4.0), 0.001);
      assertEquals(4.0, MobTeleportUtil.computeClearanceHeight(4.0), 0.001);
      assertTrue(MobTeleportUtil.isFlyingEntityTypeName("HAPPY_GHAST"));
      assertTrue(MobTeleportUtil.isFlyingEntityTypeName("GHAST"));
      assertFalse(MobTeleportUtil.isFlyingEntityTypeName("HORSE"));
      assertFalse(MobTeleportUtil.isFlyingEntityTypeName("CAMEL"));

      // Room blocked at x=1 -> fails clearance for box [-2..2], passes for small box [-1..0]
      assertFalse(MobTeleportUtil.isBoxClear(-2, 2, 64, 68, -2, 2, (x, y, z) -> x != 1));
      assertTrue(MobTeleportUtil.isBoxClear(-1, 0, 64, 65, -1, 0, (x, y, z) -> x != 1));

      // Zero-loss return server resolution when spawn fails on target server
      assertEquals("Survival", TeleportFeature.resolveReturnServer("Survival", "Lobby"));
      assertEquals("Lobby", TeleportFeature.resolveReturnServer("", "Lobby"));
      assertEquals("Lobby", TeleportFeature.resolveReturnServer("Lobby", "Lobby"));
   }

   @Test
   void crossServerMobTransferTargetFilterAndSerializedMobValidationWork() {
      assertTrue(MobTeleportUtil.isCrossServerMobTargetAllowed(true, java.util.List.of(), "survival"));
      assertTrue(MobTeleportUtil.isCrossServerMobTargetAllowed(true, java.util.List.of("lobby"), "survival"));
      assertFalse(MobTeleportUtil.isCrossServerMobTargetAllowed(true, java.util.List.of("Lobby"), "lobby"));
      assertFalse(MobTeleportUtil.isCrossServerMobTargetAllowed(false, java.util.List.of(), "survival"));
      assertFalse(MobTeleportUtil.isCrossServerMobTargetAllowed(true, java.util.List.of(), "  "));

      assertTrue(MobTeleportUtil.isAquaticEntityTypeName("OAK_BOAT"));
      assertTrue(MobTeleportUtil.isAquaticEntityTypeName("DOLPHIN"));
      assertFalse(MobTeleportUtil.isAquaticEntityTypeName("HORSE"));

      var veh = new MobTeleportUtil.SerializedMob(MobTeleportUtil.KIND_VEHICLE, "HAPPY_GHAST", 4.0, 4.0, "{id:\"minecraft:happy_ghast\"}", "survival");
      assertTrue(veh.isValid());
      assertTrue(veh.isVehicle());
      assertFalse(veh.isLeashed());

      var both = new MobTeleportUtil.SerializedMob(MobTeleportUtil.KIND_VEHICLE_LEASHED, "HORSE", 1.4, 1.6, "{id:\"minecraft:horse\"}", "survival");
      assertTrue(both.isValid());
      assertTrue(both.isVehicle());
      assertTrue(both.isLeashed());

      var leashed = new MobTeleportUtil.SerializedMob(MobTeleportUtil.KIND_LEASHED, "WOLF", 0.6, 0.85, "{id:\"minecraft:wolf\"}", "lobby");
      assertTrue(leashed.isValid());
      assertFalse(leashed.isVehicle());
      assertTrue(leashed.isLeashed());

      var invalid = new MobTeleportUtil.SerializedMob(MobTeleportUtil.KIND_LEASHED, "WOLF", 0.0, 0.85, "", "lobby");
      assertFalse(invalid.isValid());
   }
}
