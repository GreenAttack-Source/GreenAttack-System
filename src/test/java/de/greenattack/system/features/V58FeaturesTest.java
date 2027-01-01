package de.greenattack.system.features;

import de.greenattack.system.features.itemsadder.ItemsAdderPackBuilder;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

final class V58FeaturesTest {

   // -------------------------------------------------------------------------
   // 1. Cookie Clicker Upgrades
   // -------------------------------------------------------------------------

   @Test
   void cookieUpgradeCostsAndMultipliersScaleCleanly() {
      assertEquals(25L, CookieClickerFeature.calculateUpgradeCost(25L, 1.55, 0));
      assertEquals(39L, CookieClickerFeature.calculateUpgradeCost(25L, 1.55, 1));
      assertTrue(CookieClickerFeature.calculateUpgradeCost(25L, 1.55, 10) > CookieClickerFeature.calculateUpgradeCost(25L, 1.55, 5));

      // Base 1 + 4*1 = 5; Mult 1 + 4*0.25 = 2.0 -> 10; Full combo (level 5 * 4% = +20%) -> 12; Prestige 2 (+100%) -> 24
      long perClick = CookieClickerFeature.calculateCookiesPerClick(
         1L, 4, 1L, 4, 0.25, 1.0, 5, 4.0, 25, 25, 2, 0.50
      );
      assertEquals(24L, perClick);

      // Auto-Bäckerei: level 5 * 2/s = 10/s * (1 + 2*0.50) = 20/s
      assertEquals(20L, CookieClickerFeature.calculateAutoCps(5, 2L, 2, 0.50));
      assertEquals(0L, CookieClickerFeature.calculateAutoCps(0, 2L, 3, 0.50));

      // Prestige requirement scaling
      assertEquals(1_000_000L, CookieClickerFeature.calculatePrestigeRequirement(1_000_000L, 2.5, 0));
      assertEquals(2_500_000L, CookieClickerFeature.calculatePrestigeRequirement(1_000_000L, 2.5, 1));

      List<String> adminSubs = CookieClickerFeature.completeAdminArgs(new String[]{"up"}, List.of());
      assertTrue(adminSubs.contains("upgrades"));
      List<String> resetSubs = CookieClickerFeature.completeAdminArgs(new String[]{"resetu"}, List.of());
      assertTrue(resetSubs.contains("resetupgrades"));
   }

   // -------------------------------------------------------------------------
   // 2. Bounty System & %pvp% Placeholder Priority
   // -------------------------------------------------------------------------

   @Test
   void bountyPlacementValidationAndAntiExploitClaims() {
      UUID alice = UUID.randomUUID();
      UUID bob = UUID.randomUUID();
      UUID charlie = UUID.randomUUID();

      // Minimum 2.5k enforced strictly
      assertEquals(
         BountyFeature.PlacementError.TOO_LOW,
         BountyFeature.validatePlacement(alice, bob, 2499.99, 2500.0, -1.0, true, false, -1, 0, 0L)
      );
      // Exactly 2.5k allowed, unlimited max & unlimited placed
      assertEquals(
         BountyFeature.PlacementError.OK,
         BountyFeature.validatePlacement(alice, bob, 2500.0, 2500.0, -1.0, true, false, -1, 99, 0L)
      );
      // Only 1 active bounty per target
      assertEquals(
         BountyFeature.PlacementError.ALREADY_ACTIVE,
         BountyFeature.validatePlacement(charlie, bob, 10_000.0, 2500.0, -1.0, true, true, -1, 0, 0L)
      );
      // Cannot bounty yourself
      assertEquals(
         BountyFeature.PlacementError.SELF_TARGET,
         BountyFeature.validatePlacement(alice, alice, 5000.0, 2500.0, -1.0, true, false, -1, 0, 0L)
      );
      // Target protection cooldown respected
      assertEquals(
         BountyFeature.PlacementError.TARGET_PROTECTED,
         BountyFeature.validatePlacement(alice, bob, 5000.0, 2500.0, -1.0, true, false, -1, 0, 60_000L)
      );

      // Claim decisions
      assertEquals(BountyFeature.ClaimDecision.ALLOW_CLAIM,
         BountyFeature.evaluateClaim(charlie, bob, alice, false, true, true, false));
      assertEquals(BountyFeature.ClaimDecision.IGNORE_NON_PVP,
         BountyFeature.evaluateClaim(null, bob, alice, false, true, true, false));
      assertEquals(BountyFeature.ClaimDecision.IGNORE_NON_PVP,
         BountyFeature.evaluateClaim(bob, bob, alice, false, true, true, false));
      assertEquals(BountyFeature.ClaimDecision.IGNORE_DUEL,
         BountyFeature.evaluateClaim(charlie, bob, alice, true, true, true, false));
      assertEquals(BountyFeature.ClaimDecision.BLOCKED_SETTER,
         BountyFeature.evaluateClaim(alice, bob, alice, false, true, true, false));
      assertEquals(BountyFeature.ClaimDecision.BLOCKED_CLAN,
         BountyFeature.evaluateClaim(charlie, bob, alice, false, true, true, true));

      // %pvp% placeholder formatting & priority
      String bountyTag = BountyFeature.formatPvpBountyPlaceholder("&6&l$ %amount_short%", 2500.0, "2.500 $");
      assertEquals("&6&l$ 2.5k", bountyTag);
      assertEquals("1.25m", BountyFeature.formatCompactAmount(1_250_000.0));

      assertEquals("&e&lIm Duel", PvpFeature.resolvePlaceholderText(true, bountyTag, true, "&e&lIm Duel", "&a&lPVP an", "&c&lPVP aus"));
      assertEquals("&6&l$ 2.5k", PvpFeature.resolvePlaceholderText(false, bountyTag, true, "&e&lIm Duel", "&a&lPVP an", "&c&lPVP aus"));
      assertEquals("&a&lPVP an", PvpFeature.resolvePlaceholderText(false, null, true, "&e&lIm Duel", "&a&lPVP an", "&c&lPVP aus"));
      assertEquals("&c&lPVP aus", PvpFeature.resolvePlaceholderText(false, null, false, "&e&lIm Duel", "&a&lPVP an", "&c&lPVP aus"));
   }

   // -------------------------------------------------------------------------
   // 3. Profil & ProfilAdmin
   // -------------------------------------------------------------------------

   @Test
   void profilSanitizesStatusAndEnforcesPrivacyRules() {
      assertEquals("Hallo Welt", ProfilFeature.sanitizeStatus("  &a&lHallo &cWelt\n", 64));
      assertEquals("12345678", ProfilFeature.sanitizeStatus("123456789012345", 8));

      assertTrue(ProfilFeature.canViewBalance(true, false, true));
      assertTrue(ProfilFeature.canViewBalance(false, true, true));
      assertFalse(ProfilFeature.canViewBalance(false, false, true));
      assertTrue(ProfilFeature.canViewBalance(false, false, false));

      assertTrue(ProfilFeature.canViewCrystals(true, false, false));
      assertTrue(ProfilFeature.canViewCrystals(false, true, false));
      assertFalse(ProfilFeature.canViewCrystals(false, false, false));
      assertTrue(ProfilFeature.canViewCrystals(false, false, true));

      // Zuletzt online ONLY when offline, never while online; timezone Europe/Berlin (+01:00 in winter)
      assertFalse(ProfilFeature.shouldShowLastSeen(true));
      assertTrue(ProfilFeature.shouldShowLastSeen(false));
      assertTrue(ProfilFeature.canViewPlaytime(true, false));
      assertTrue(ProfilFeature.canViewPlaytime(false, true));
      assertFalse(ProfilFeature.canViewPlaytime(false, false));
      // 2027-01-01T16:49:00Z -> 01.01.2027 17:49 in Europe/Berlin
      long utcEpochMs = java.time.Instant.parse("2027-01-01T16:49:00Z").toEpochMilli();
      assertEquals("01.01.2027 17:49", ProfilFeature.formatTimestamp(utcEpochMs, java.time.ZoneId.of("Europe/Berlin")));
      assertEquals("Unbekannt", ProfilFeature.formatTimestamp(0L, java.time.ZoneId.of("Europe/Berlin")));
   }

   // -------------------------------------------------------------------------
   // 4. Built-in ItemsAdder Content & Resource-Pack Builder
   // -------------------------------------------------------------------------

   @Test
   void itemsAdderStarterGenerationAndPackZipBuild(@TempDir Path tempDir) throws Exception {
      File contentsDir = tempDir.resolve("contents").toFile();
      File zipFile = tempDir.resolve("output/greenattack-pack.zip").toFile();

      ItemsAdderPackBuilder.ensureStarterContents(contentsDir);
      assertTrue(Files.isRegularFile(contentsDir.toPath().resolve("greenattack/items.yml")));
      assertTrue(Files.isRegularFile(contentsDir.toPath().resolve("greenattack/emojis.yml")));
      assertTrue(Files.isRegularFile(contentsDir.toPath().resolve("greenattack/textures/emerald_blade.png")));
      assertTrue(Files.isRegularFile(contentsDir.toPath().resolve("greenattack/textures/emoji_crown.png")));

      List<ItemsAdderPackBuilder.PackItemEntry> items = List.of(
         new ItemsAdderPackBuilder.PackItemEntry("greenattack", "emerald_blade", "ITEM", "DIAMOND_SWORD", "emerald_blade.png", ""),
         new ItemsAdderPackBuilder.PackItemEntry("greenattack", "ruby_ore", "BLOCK", "REDSTONE_ORE", "ruby_ore.png", ""),
         new ItemsAdderPackBuilder.PackItemEntry("greenattack", "royal_throne", "FURNITURE", "PAPER", "royal_throne.png", "")
      );
      List<ItemsAdderPackBuilder.PackEmojiEntry> emojis = List.of(
         new ItemsAdderPackBuilder.PackEmojiEntry("greenattack", "crown", ":crown:", '\uE100', "emoji_crown.png", 7, 9),
         new ItemsAdderPackBuilder.PackEmojiEntry("greenattack", "coin", ":coin:", '\uE101', "emoji_coin.png", 7, 9)
      );

      ItemsAdderPackBuilder.PackBuildResult res = ItemsAdderPackBuilder.buildPackZip(contentsDir, zipFile, items, emojis);
      assertTrue(zipFile.isFile());
      assertTrue(res.sizeBytes() > 500L);
      assertEquals(20, res.sha1Bytes().length);
      assertEquals(40, res.sha1Hex().length());

      Set<String> zipNames = new HashSet<>();
      try (ZipFile zf = new ZipFile(zipFile)) {
         var en = zf.entries();
         while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            zipNames.add(e.getName());
         }
      }
      assertTrue(zipNames.contains("pack.mcmeta"));
      assertTrue(zipNames.contains("assets/greenattack/items/emerald_blade.json"));
      assertTrue(zipNames.contains("assets/greenattack/models/item/emerald_blade.json"));
      assertTrue(zipNames.contains("assets/greenattack/textures/item/emerald_blade.png"));
      assertTrue(zipNames.contains("assets/greenattack/models/item/ruby_ore.json"));
      assertTrue(zipNames.contains("assets/greenattack/textures/font/crown.png"));
      assertTrue(zipNames.contains("assets/minecraft/font/default.json"));

      // Emoji shortcode replacement & yaw snapping
      String replaced = ItemsAdderPackBuilder.replaceEmojiShortcodes(
         "VIP :crown: hat :coin:!",
         Map.of(":crown:", '\uE100', ":coin:", '\uE101')
      );
      assertEquals("VIP \uE100 hat \uE101!", replaced);
      assertEquals(90.0f, ItemsAdderFeature.snapYawToCardinal(85.0f));
      assertEquals(0.0f, ItemsAdderFeature.snapYawToCardinal(355.0f));

      // Multi-page pagination (28 slots per page -> 60 entries = 3 pages: 28, 28, 4)
      assertEquals(1, ItemsAdderFeature.calculateTotalPages(0, 28));
      assertEquals(1, ItemsAdderFeature.calculateTotalPages(28, 28));
      assertEquals(2, ItemsAdderFeature.calculateTotalPages(29, 28));
      assertEquals(3, ItemsAdderFeature.calculateTotalPages(60, 28));
      List<Integer> sixty = java.util.stream.IntStream.range(0, 60).boxed().toList();
      assertEquals(28, ItemsAdderFeature.slicePage(sixty, 0, 28).size());
      assertEquals(28, ItemsAdderFeature.slicePage(sixty, 1, 28).size());
      assertEquals(4, ItemsAdderFeature.slicePage(sixty, 2, 28).size());
      assertEquals(56, ItemsAdderFeature.slicePage(sixty, 2, 28).get(0));
      assertEquals(4, ItemsAdderFeature.slicePage(sixty, 99, 28).size());

      // Auto-Host multipart, response parsing & SHA-1 cache helpers
      byte[] mp = ItemsAdderPackBuilder.buildMultipartUploadBody("BOUND123", "greenattack-pack.zip", new byte[]{1, 2, 3}, "");
      String mpStr = new String(mp, java.nio.charset.StandardCharsets.UTF_8);
      assertTrue(mpStr.contains("name=\"reqtype\""));
      assertTrue(mpStr.contains("fileupload"));
      assertTrue(mpStr.contains("filename=\"greenattack-pack.zip\""));
      assertEquals("https://files.catbox.moe/abc123.zip", ItemsAdderPackBuilder.parseAutoHostResponseUrl(" https://files.catbox.moe/abc123.zip \n"));
      assertEquals(
         "https://zip3.tempfilestorage.link/public/2027-01-01/id/greenattack-pack.zip",
         ItemsAdderPackBuilder.parseAutoHostResponseUrl("{\"fileName\":\"greenattack-pack.zip\",\"downloadLink\":\"https://zip3.tempfilestorage.link/public/2027-01-01/id/greenattack-pack.zip\",\"size\":6826266}")
      );
      assertNull(ItemsAdderPackBuilder.parseAutoHostResponseUrl("Error: invalid request"));
      assertTrue(ItemsAdderPackBuilder.shouldReuploadPack("", "", "abc123"));
      assertFalse(ItemsAdderPackBuilder.shouldReuploadPack("abc123", "https://files.catbox.moe/x.zip", "abc123"));
      assertTrue(ItemsAdderPackBuilder.shouldReuploadPack("abc123", "https://files.catbox.moe/x.zip", "def456"));
      assertTrue(ItemsAdderPackBuilder.shouldReuploadPack("abc123", "https://envs.sh/x.zip", 1000L, 2000L, "abc123"));
      assertFalse(ItemsAdderPackBuilder.shouldReuploadPack("abc123", "https://envs.sh/x.zip", 5000L, 2000L, "abc123"));
      assertTrue(ItemsAdderPackBuilder.isDirectBinaryContentType("application/zip"));
      assertTrue(ItemsAdderPackBuilder.isDirectBinaryContentType("application/octet-stream"));
      assertFalse(ItemsAdderPackBuilder.isDirectBinaryContentType("text/html; charset=utf-8"));
      assertFalse(ItemsAdderPackBuilder.shouldSendPackToPlayers(0, 0, "https://files.catbox.moe/x.zip"));
      assertTrue(ItemsAdderPackBuilder.shouldSendPackToPlayers(0, 0, 5, "https://files.catbox.moe/x.zip"));
      assertTrue(ItemsAdderPackBuilder.shouldSendPackToPlayers(1, 0, "https://files.catbox.moe/x.zip"));

      // Base editable pack folder + default.json font merging + ZIP extraction
      File basePackDir = tempDir.resolve("pack").toFile();
      Path baseFont = basePackDir.toPath().resolve("assets/minecraft/font/default.json");
      Files.createDirectories(baseFont.getParent());
      Files.writeString(baseFont, "{\"providers\":[{\"type\":\"bitmap\",\"file\":\"mypack:font/logo.png\",\"ascent\":10,\"height\":11,\"chars\":[\"\\uf821\"]}]}\n");
      Files.writeString(basePackDir.toPath().resolve("pack.mcmeta"), "{\"pack\":{\"min_format\":[97,1],\"max_format\":[97,1],\"description\":\"Custom\"}}\n");
      File mergedZip = tempDir.resolve("output/merged.zip").toFile();
      ItemsAdderPackBuilder.PackBuildResult mergedRes = ItemsAdderPackBuilder.buildPackZip(contentsDir, basePackDir, mergedZip, items, emojis);
      assertTrue(mergedZip.isFile());
      assertTrue(mergedRes.entryCount() >= 8);
      try (ZipFile zf = new ZipFile(mergedZip)) {
         String fontText = new String(zf.getInputStream(zf.getEntry("assets/minecraft/font/default.json")).readAllBytes());
         assertTrue(fontText.contains("mypack:font/logo.png"));
         assertTrue(fontText.contains("greenattack:font/crown.png"));
         String mcmetaText = new String(zf.getInputStream(zf.getEntry("pack.mcmeta")).readAllBytes());
         assertTrue(mcmetaText.contains("97"));
      }
      File extractedDir = tempDir.resolve("extracted").toFile();
      int extractedCount = ItemsAdderPackBuilder.extractPackZipToFolder(mergedZip, extractedDir);
      assertTrue(extractedCount >= 8);
      assertTrue(Files.isRegularFile(extractedDir.toPath().resolve("pack.mcmeta")));

      // Cross-Server Sync JSON serialization/deserialization
      String serialized = ItemsAdderFeature.serializeContentsFolderToJson(contentsDir);
      Map<String, String> deserialized = ItemsAdderFeature.deserializeContentsJson(serialized);
      assertTrue(deserialized.containsKey("greenattack/items.yml"));
      assertTrue(deserialized.containsKey("greenattack/emojis.yml"));
   }
}
