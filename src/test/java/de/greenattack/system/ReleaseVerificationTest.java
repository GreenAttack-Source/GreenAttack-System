package de.greenattack.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.greenattack.system.features.ClaimFeature;
import de.greenattack.system.features.CompactAmountParser;
import de.greenattack.system.features.DuelFeature;
import de.greenattack.system.features.RealTimeFeature;
import de.greenattack.system.features.ah.AhMsg;
import de.greenattack.system.features.EconomyFeature;
import de.greenattack.system.features.MarketFeature;
import de.greenattack.system.features.NewsFeature;
import de.greenattack.system.features.OneClickFeature;
import de.greenattack.system.features.ResilientJdbc;
import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

class ReleaseVerificationTest {

   @Test
   void compactAmountParserRejectsExploitsAndParsesValidAmounts() {
      assertEquals(0, new BigDecimal("100").compareTo(CompactAmountParser.parse("100")));
      assertEquals(0, new BigDecimal("1500").compareTo(CompactAmountParser.parse("1.5k")));
      assertEquals(0, new BigDecimal("2500000").compareTo(CompactAmountParser.parse("2,5m")));
      assertEquals(0, new BigDecimal("3000000000").compareTo(CompactAmountParser.parse("3b")));
      assertEquals(0, BigDecimal.ZERO.compareTo(CompactAmountParser.parse("0")));

      for (String invalid : List.of("1e-400", "1e99999999", "1E10", "-5", "+5", "abc", "", "   ", "123456789012345678901", "1.2.3")) {
         assertThrows(NumberFormatException.class, () -> CompactAmountParser.parse(invalid), "Expected rejection for: " + invalid);
      }
      assertThrows(NumberFormatException.class, () -> CompactAmountParser.parse(null));
   }

   @Test
   void marketPricingNeverAllowsBuySellArbitrage() {
      double[] basePrices = {0.5, 10.0, 100.0, 1250.5};
      long[] initialStocks = {10L, 64L, 500L, 1000L};
      double[] sellRatios = {0.55, 0.85, 1.0};
      int[] amounts = {1, 16, 64, 128, 500};

      for (double basePrice : basePrices) {
         for (long initialStock : initialStocks) {
            for (double sellRatio : sellRatios) {
               for (int amount : amounts) {
                  long startStock = initialStock;
                  int buyQty = (int) Math.min(amount, startStock);
                  double buyCost = MarketFeature.calculateBuyTotal(basePrice, initialStock, startStock, buyQty, 0.5, 2.0, 2);
                  long afterBuyStock = startStock - buyQty;
                  double sellReturn = MarketFeature.calculateSellTotal(basePrice, initialStock, afterBuyStock, buyQty, sellRatio, 0.5, 2.0, 2);
                  assertTrue(
                     sellReturn <= buyCost,
                     String.format(
                        "Arbitrage detected! base=%.2f init=%d qty=%d ratio=%.2f buy=%.2f sell=%.2f",
                        basePrice, initialStock, buyQty, sellRatio, buyCost, sellReturn
                     )
                  );
               }
            }
         }
      }
   }

   @Test
   void newsPaginationRespectsVisualLineLimitsAndParagraphBreaks() {
      List<String> entries = new ArrayList<>();
      for (int i = 1; i <= 10; i++) {
         entries.add("&7" + i + ". &rDies ist ein etwas längerer Neuigkeiten-Eintrag Nummer " + i + " für den Server.");
      }

      List<String> pages = NewsFeature.paginateBook("&a&lGreenAttack News:", entries, "\n\n", 100);
      assertNotNull(pages);
      assertTrue(pages.size() >= 3, "Long entries should paginate across multiple book pages, got " + pages.size());
      for (String page : pages) {
         assertTrue(NewsFeature.fitsOnBookPage(page), "Page exceeded Minecraft book limits: " + page);
         assertTrue(NewsFeature.estimateVisualLines(page) <= 14, "Page exceeded 14 visual lines");
      }

      assertNull(NewsFeature.paginateBook("&a&lHeader", entries, "\n\n", 1), "Should reject books exceeding maxPages");
   }

   @Test
   void allYamlResourcesParseCleanlyWithoutDuplicateKeys() throws IOException {
      Path resourcesRoot = Path.of("src", "main", "resources");
      assertTrue(Files.isDirectory(resourcesRoot), "Resources directory missing");

      LoaderOptions options = new LoaderOptions();
      options.setAllowDuplicateKeys(false);
      Yaml yaml = new Yaml(options);

      int yamlCount = 0;
      try (Stream<Path> files = Files.walk(resourcesRoot)) {
         List<Path> yamlFiles = files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".yml")).toList();
         assertFalse(yamlFiles.isEmpty(), "Expected YAML resource files");

         for (Path file : yamlFiles) {
            yamlCount++;
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
               Object parsed = yaml.load(reader);
               assertNotNull(parsed, "YAML file parsed to null: " + file);
               assertTrue(parsed instanceof Map<?, ?>, "Expected root map in YAML file: " + file);

               String normalized = file.toString().replace('\\', '/');
               if (normalized.contains("/features/") && normalized.endsWith("/config.yml")) {
                  Map<?, ?> map = (Map<?, ?>) parsed;
                  assertTrue(map.containsKey("enabled"), "Missing 'enabled' in " + file);
                  assertFalse(map.containsKey("prefix"), "Feature config must not define per-feature 'prefix' -> " + file);
               }
            }
         }
      }
      assertTrue(yamlCount >= 25, "Expected at least 25 YAML files, found " + yamlCount);
   }

   @Test
   void resilientJdbcSurvivesTemporaryDnsFailureUsingCachedIp() throws SQLException {
      String url = "jdbc:mysql://mysql.carrot.gay:3306/greenattack?connectTimeout=5000&socketTimeout=10000&characterEncoding=UTF-8";
      Map<String, String> ipCache = new HashMap<>();
      Connection dummyConn = (Connection) Proxy.newProxyInstance(
         Connection.class.getClassLoader(),
         new Class<?>[]{Connection.class},
         (proxy, method, args) -> null
      );
      List<String> openedUrls = new ArrayList<>();

      // 1) Initial healthy connection caches resolved IP
      Connection first = ResilientJdbc.getConnection(
         url,
         "root",
         "secret",
         ipCache,
         host -> "203.0.113.42",
         (u, user, pass) -> {
            openedUrls.add(u);
            return dummyConn;
         },
         new long[]{1L, 1L}
      );
      assertSame(dummyConn, first);
      assertEquals("203.0.113.42", ipCache.get("mysql.carrot.gay"));
      assertEquals(url, openedUrls.get(0));

      // 2) Simulated 06:32:57 DNS hiccup ("Temporary failure in name resolution") -> instant IP fallback!
      openedUrls.clear();
      Connection second = ResilientJdbc.getConnection(
         url,
         "root",
         "secret",
         ipCache,
         host -> {
            throw new UnknownHostException(host + ": Temporary failure in name resolution");
         },
         (u, user, pass) -> {
            openedUrls.add(u);
            if (u.contains("mysql.carrot.gay")) {
               throw new SQLException("Communications link failure", "08S01", new UnknownHostException("mysql.carrot.gay: Temporary failure in name resolution"));
            }
            return dummyConn;
         },
         new long[]{1L, 1L}
      );
      assertSame(dummyConn, second);
      assertEquals(1, openedUrls.size());
      assertTrue(openedUrls.get(0).startsWith("jdbc:mysql://203.0.113.42:3306/greenattack?"));
      assertTrue(openedUrls.get(0).contains("allowPublicKeyRetrieval=true"));
   }

   @Test
   void resilientJdbcRetriesTransientCommunicationsFailureButNotAuthFailure() throws SQLException {
      String url = "jdbc:mysql://db.example.net:3306/test";
      Connection dummyConn = (Connection) Proxy.newProxyInstance(
         Connection.class.getClassLoader(),
         new Class<?>[]{Connection.class},
         (proxy, method, args) -> null
      );

      AtomicInteger transientCalls = new AtomicInteger();
      Connection recovered = ResilientJdbc.getConnection(
         url,
         "u",
         "p",
         new HashMap<>(),
         host -> "198.51.100.7",
         (u, user, pass) -> {
            if (transientCalls.incrementAndGet() < 2) {
               throw new SQLException("Communications link failure", "08S01");
            }
            return dummyConn;
         },
         new long[]{1L, 1L}
      );
      assertSame(dummyConn, recovered);
      assertEquals(2, transientCalls.get());

      AtomicInteger authCalls = new AtomicInteger();
      assertThrows(SQLException.class, () -> ResilientJdbc.getConnection(
         url,
         "u",
         "wrong",
         new HashMap<>(),
         host -> "198.51.100.7",
         (u, user, pass) -> {
            authCalls.incrementAndGet();
            throw new SQLException("Access denied for user", "28000");
         },
         new long[]{1L, 1L}
      ));
      assertEquals(1, authCalls.get(), "Non-transient auth error must not be retried");

      SQLException wrappedDns = new SQLException(
         "Communications link failure\n\nThe last packet sent successfully...",
         "08S01",
         new UnknownHostException("mysql.carrot.gay: Temporary failure in name resolution")
      );
      assertTrue(ResilientJdbc.isTransientConnectionError(wrappedDns));
      assertEquals("UnknownHostException: mysql.carrot.gay: Temporary failure in name resolution", ResilientJdbc.describeCompact(wrappedDns));
      assertEquals(
         "jdbc:mysql://mysql.carrot.gay:3306/db?sslMode=VERIFY_IDENTITY",
         ResilientJdbc.replaceHostWithCachedIp("jdbc:mysql://mysql.carrot.gay:3306/db?sslMode=VERIFY_IDENTITY", "203.0.113.42")
      );
   }

   @Test
   void baltopRankingReflectsLiveOverlaidBalancesAndFiltersGhostZeroes() {
      UUID formerFirst = UUID.fromString("00000000-0000-4000-8000-000000000001");
      UUID realFirst = UUID.fromString("00000000-0000-4000-8000-000000000002");
      UUID realSecond = UUID.fromString("00000000-0000-4000-8000-000000000003");
      UUID zeroGhost = UUID.fromString("00000000-0000-4000-8000-000000000004");

      Map<UUID, Double> synced = new LinkedHashMap<>();
      // formerFirst used to have 500,000 locally, spent down to 1,250 on another server
      synced.put(formerFirst, 1250.0);
      synced.put(realFirst, 85000.556);
      synced.put(realSecond, 42000.0);
      synced.put(zeroGhost, 0.0);

      List<Map.Entry<UUID, Double>> ranked = EconomyFeature.rankTopBalances(synced, 5, 2);
      assertEquals(3, ranked.size(), "Zero ghost accounts must be excluded when positive balances exist");
      assertEquals(realFirst, ranked.get(0).getKey());
      assertEquals(85000.56, ranked.get(0).getValue(), 0.0001);
      assertEquals(realSecond, ranked.get(1).getKey());
      assertEquals(42000.00, ranked.get(1).getValue(), 0.0001);
      assertEquals(formerFirst, ranked.get(2).getKey());
      assertEquals(1250.00, ranked.get(2).getValue(), 0.0001);
   }

   @Test
   void pvpFeatureConfigHasExpectedKeepInventoryAndPlaceholderDefaults() throws IOException {
      Path pvpConfigPath = Path.of("src", "main", "resources", "features", "pvp", "config.yml");
      assertTrue(Files.isRegularFile(pvpConfigPath), "features/pvp/config.yml must exist");
      org.bukkit.configuration.file.YamlConfiguration cfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(pvpConfigPath.toFile());
      assertTrue(cfg.getBoolean("enabled"));
      assertFalse(cfg.contains("prefix"));
      assertEquals("&a&lPVP an", cfg.getString("PVP.An.Text"));
      assertFalse(cfg.getBoolean("PVP.An.Keep-Inventory"), "PVP An must default to Keep-Inventory: false (normal world rules)");
      assertEquals("&c&lPVP aus", cfg.getString("PVP.Aus.Text"));
      assertTrue(cfg.getBoolean("PVP.Aus.Keep-Inventory"), "PVP Aus must default to Keep-Inventory: true (only for this player)");
      assertEquals("&e&lIm Duel", cfg.getString("PVP.Duel.Text"));
      assertEquals("&e&lIm Duel", de.greenattack.system.features.PvpFeature.resolvePlaceholderText(true, false, "&e&lIm Duel", "&a&lPVP an", "&c&lPVP aus"));
      assertEquals("&e&lIm Duel", de.greenattack.system.features.PvpFeature.resolvePlaceholderText(true, true, "&e&lIm Duel", "&a&lPVP an", "&c&lPVP aus"));
      assertEquals("&a&lPVP an", de.greenattack.system.features.PvpFeature.resolvePlaceholderText(false, true, "&e&lIm Duel", "&a&lPVP an", "&c&lPVP aus"));
      assertEquals("&c&lPVP aus", de.greenattack.system.features.PvpFeature.resolvePlaceholderText(false, false, "&e&lIm Duel", "&a&lPVP an", "&c&lPVP aus"));
      assertFalse(cfg.getString("messages.toggled-on", "").toLowerCase().contains("keep"), "toggled-on must not mention Keep-Inventory");
      assertFalse(cfg.getString("messages.toggled-off", "").toLowerCase().contains("keep"), "toggled-off must not mention Keep-Inventory");
   }

   @Test
   void pvpPolicyCombinesPersonalPvpAndClanMemberSettingStrictly() {
      // Personal /pvp OFF blocks PvP everywhere, even if Clan PvP Member is ON
      assertFalse(ClaimFeature.shouldAllowPvp(false, true, true, true));
      assertFalse(ClaimFeature.shouldAllowPvp(true, false, true, true));
      assertFalse(ClaimFeature.shouldAllowPvp(false, false, false, false));

      // Same clan with PvP Member OFF blocks PvP even when both have /pvp ON
      assertFalse(ClaimFeature.shouldAllowPvp(true, true, true, false));

      // Allowed ONLY when both have /pvp ON and (if same clan) PvP Member is ON
      assertTrue(ClaimFeature.shouldAllowPvp(true, true, true, true));
      assertTrue(ClaimFeature.shouldAllowPvp(true, true, false, false));
      assertTrue(ClaimFeature.shouldAllowPvp(true, true, false, true));
   }

   @Test
   void veinMinerConfigAndMaterialMatchingWorkForLogsAndOres() {
      Path cfgPath = Path.of("src", "main", "resources", "features", "veinminer", "config.yml");
      assertTrue(Files.isRegularFile(cfgPath), "features/veinminer/config.yml must exist");
      org.bukkit.configuration.file.YamlConfiguration cfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(cfgPath.toFile());
      assertTrue(cfg.getBoolean("enabled"));
      assertFalse(cfg.contains("prefix"));
      assertTrue(cfg.getString("lore-line", "").contains("VeinMiner"));

      // Wood logs & stems for axe mode
      assertTrue(OneClickFeature.sameVeinBlock(true, Material.OAK_LOG, Material.OAK_LOG));
      assertTrue(OneClickFeature.sameVeinBlock(true, Material.SPRUCE_LOG, Material.SPRUCE_LOG));
      assertTrue(OneClickFeature.sameVeinBlock(true, Material.CHERRY_LOG, Material.CHERRY_LOG));
      assertTrue(OneClickFeature.sameVeinBlock(true, Material.CRIMSON_STEM, Material.CRIMSON_STEM));
      assertFalse(OneClickFeature.sameVeinBlock(true, Material.OAK_LOG, Material.BIRCH_LOG));
      assertFalse(OneClickFeature.sameVeinBlock(true, Material.OAK_LOG, Material.OAK_PLANKS));

      // Ores (including normal + deepslate pairs) for pickaxe mode
      assertTrue(OneClickFeature.sameVeinBlock(false, Material.DIAMOND_ORE, Material.DEEPSLATE_DIAMOND_ORE));
      assertTrue(OneClickFeature.sameVeinBlock(false, Material.IRON_ORE, Material.IRON_ORE));
      assertTrue(OneClickFeature.sameVeinBlock(false, Material.ANCIENT_DEBRIS, Material.ANCIENT_DEBRIS));
      assertFalse(OneClickFeature.sameVeinBlock(false, Material.DIAMOND_ORE, Material.IRON_ORE));
      assertFalse(OneClickFeature.sameVeinBlock(false, Material.STONE, Material.STONE));
   }

   @Test
   void smpMarketConfigHasTenValidCategoriesRealisticPricesAndNoDuplicateMaterials() {
      Path marketCfgPath = Path.of("src", "main", "resources", "features", "market", "config.yml");
      assertTrue(Files.isRegularFile(marketCfgPath), "features/market/config.yml must exist");
      org.bukkit.configuration.file.YamlConfiguration cfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(marketCfgPath.toFile());
      assertEquals(5, cfg.getInt("category-layout-version"));
      double sellRatio = cfg.getDouble("pricing.sell-ratio", 0.0);
      double minMult = cfg.getDouble("pricing.minimum-multiplier", 0.5);
      double maxMult = cfg.getDouble("pricing.maximum-multiplier", 2.0);
      assertTrue(sellRatio > 0.0 && sellRatio <= 0.40, "SMP sell-ratio should prevent bulk farm inflation: " + sellRatio);

      org.bukkit.configuration.ConfigurationSection categories = cfg.getConfigurationSection("categories");
      assertNotNull(categories);
      assertEquals(8, categories.getKeys(false).size(), "Adventure PvP SMP market must have 8 raw-material categories");

      java.util.Map<String, Double> basePrices = new HashMap<>();
      java.util.Map<String, Long> initialStocks = new HashMap<>();
      int totalItems = 0;
      for (String catId : categories.getKeys(false)) {
         org.bukkit.configuration.ConfigurationSection cat = categories.getConfigurationSection(catId);
         assertNotNull(cat);
         Material icon = Material.valueOf(cat.getString("icon", ""));
         assertNotNull(icon, "Invalid category icon in " + catId);
         assertFalse(icon == Material.AIR, "Category icon cannot be AIR in " + catId);

         org.bukkit.configuration.ConfigurationSection items = cat.getConfigurationSection("items");
         assertNotNull(items, "Category missing items: " + catId);
         assertTrue(items.getKeys(false).size() >= 15, "Category too small: " + catId);

         for (String matName : items.getKeys(false)) {
            Material mat = Material.valueOf(matName);
            assertNotNull(mat, "Invalid market Material: " + matName + " in " + catId);
            assertFalse(mat == Material.AIR, "Non-item market Material: " + matName);
            // Adventure PvP SMP rule: no tools, weapons, armor, or pre-crafted gear/blocks
            assertFalse(
               matName.endsWith("_SWORD") || matName.endsWith("_PICKAXE") || matName.endsWith("_AXE")
                  || matName.endsWith("_SHOVEL") || matName.endsWith("_HOE") || matName.endsWith("_PLANKS")
                  || matName.equals("MACE") || matName.equals("TRIDENT") || matName.equals("BOW")
                  || matName.equals("CROSSBOW") || matName.equals("SHIELD") || matName.equals("BEACON")
                  || matName.equals("ANVIL") || matName.equals("HOPPER") || matName.equals("SHULKER_BOX"),
               "Crafted item or tool must not be sold in raw-material Adventure SMP market: " + matName
            );
            assertNull(basePrices.put(mat.name(), items.getDouble(matName + ".base-price", -1.0)), "Duplicate market Material across categories: " + matName);
            initialStocks.put(mat.name(), items.getLong(matName + ".initial-stock", 1000L));
            double price = basePrices.get(mat.name());
            assertTrue(price >= 0.50, "SMP base-price too low for " + matName + ": " + price);
            totalItems++;
         }
      }
      assertTrue(totalItems >= 170, "Expected rich Adventure SMP raw-material catalog (>=170 items), got " + totalItems);

      // Verify rare & endgame relics have substantial SMP prestige value
      assertTrue(basePrices.get("DIAMOND") >= 500.0);
      assertTrue(basePrices.get("NETHERITE_SCRAP") >= 7000.0);
      assertTrue(basePrices.get("NETHER_STAR") >= 40000.0);
      assertTrue(basePrices.get("ELYTRA") >= 50000.0);
      assertTrue(basePrices.get("HEAVY_CORE") >= 80000.0);
      assertTrue(basePrices.get("DRAGON_EGG") >= 300000.0);

      // Verify VeinMiner / bulk spruce wood cannot print $10k in 10 seconds
      double spruce1000Sell = MarketFeature.calculateSellTotal(
         basePrices.get("SPRUCE_LOG"),
         initialStocks.get("SPRUCE_LOG"),
         initialStocks.get("SPRUCE_LOG"),
         1000,
         sellRatio,
         minMult,
         maxMult,
         2
      );
      assertTrue(spruce1000Sell < 1200.0, "1,000 SPRUCE_LOG sell payout still too high: " + spruce1000Sell);
      assertTrue(spruce1000Sell * 8.0 < basePrices.get("NETHERITE_SCRAP"), "Spruce wood must not easily buy Netherite Scrap");

      // Verify zero smithing-template duplication arbitrage
      assertTrue(basePrices.get("NETHERITE_UPGRADE_SMITHING_TEMPLATE") * sellRatio < 7.0 * basePrices.get("DIAMOND"));
      assertTrue(basePrices.get("SILENCE_ARMOR_TRIM_SMITHING_TEMPLATE") * sellRatio < 7.0 * basePrices.get("DIAMOND"));

      // Verify category hub slots stay framed inside rows 1-4 (never touching border rows 0/5 or columns 0/8)
      java.util.Set<Integer> seenHubSlots = new java.util.HashSet<>();
      for (int slot : MarketFeature.categoryHubSlots()) {
         int row = slot / 9;
         int col = slot % 9;
         assertTrue(row >= 1 && row <= 4 && col >= 1 && col <= 7, "Category hub slot must stay inside gray glass frame: " + slot);
         assertTrue(seenHubSlots.add(slot), "Duplicate category hub slot: " + slot);
      }
      assertTrue(seenHubSlots.size() >= 8, "Category hub must fit all 8 categories");

      // Verify offer product slots are inset inside the full gray glass pane border (4x7 = 28 slots)
      int[] gridSlots = MarketFeature.productGridSlots();
      assertEquals(28, gridSlots.length, "Inset offer grid must have 28 slots (4x7)");
      for (int slot : gridSlots) {
         int row = slot / 9;
         int col = slot % 9;
         assertTrue(row >= 1 && row <= 4 && col >= 1 && col <= 7, "Offer slot must not touch outer glass border: " + slot);
      }
   }

   @Test
   void claimTitleSuppressionIgnoresBedsAndDismountsButShowsRealClaimEntries() {
      // Paper DISMOUNT & EXIT_BED teleports must NEVER show Claim/Clan Title, Subtitle or ActionBar
      assertTrue(ClaimFeature.shouldSuppressTeleportTitle(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.DISMOUNT));
      assertTrue(ClaimFeature.shouldSuppressTeleportTitle(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.EXIT_BED));

      // Real teleports (commands, plugins, portals, pearls) must NOT be unconditionally suppressed
      assertFalse(ClaimFeature.shouldSuppressTeleportTitle(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.COMMAND));
      assertFalse(ClaimFeature.shouldSuppressTeleportTitle(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN));
      assertFalse(ClaimFeature.shouldSuppressTeleportTitle(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.ENDER_PEARL));
      assertFalse(ClaimFeature.shouldSuppressTeleportTitle(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.NETHER_PORTAL));
      assertFalse(ClaimFeature.shouldSuppressTeleportTitle(null));

      // Transition display logic:
      // Suppressed (bed leave / dismount window) -> never show
      assertFalse(ClaimFeature.shouldDisplayClaimTransition(false, false, false, true));
      // Same chunk or same connected claim/clan region -> never re-show
      assertFalse(ClaimFeature.shouldDisplayClaimTransition(true, false, false, false));
      assertFalse(ClaimFeature.shouldDisplayClaimTransition(false, true, false, false));
      assertFalse(ClaimFeature.shouldDisplayClaimTransition(true, true, false, false));
      // Entering a genuinely different claim/clan region -> show once
      assertTrue(ClaimFeature.shouldDisplayClaimTransition(false, false, false, false));

      // Title only shown when explicitly set on the claim/clan chunk
      assertEquals("", ClaimFeature.resolveClaimDisplayTitle("", "[WATER]"));
      assertEquals("", ClaimFeature.resolveClaimDisplayTitle("   ", "[WATER]"));
      assertEquals("", ClaimFeature.resolveClaimDisplayTitle(null, "[WATER]"));
      assertEquals("&bBasis von [WATER]", ClaimFeature.resolveClaimDisplayTitle("&bBasis von %owner%", "[WATER]"));

      // /chunk info shows Mitglieder for clan chunks and Vertraut for player chunks
      assertEquals(
         "&aClaim von &e[WATER]&a. Mitglieder: &fTobia, Alex",
         ClaimFeature.formatClaimInfoMessage("&aClaim von &e%owner%&a. Mitglieder: &f%members%", "[WATER]", List.of("Tobia", "Alex"))
      );
      assertEquals(
         "&aClaim von &eTobia&a. Vertraut: &fkeine",
         ClaimFeature.formatClaimInfoMessage("&aClaim von &e%owner%&a. Vertraut: &f%trusted%", "Tobia", List.of())
      );
   }

   @Test
   void duelFeatureConfigAndRulesMatchStandardAndKitSpecifications() {
      Path duelCfgPath = Path.of("src", "main", "resources", "features", "duel", "config.yml");
      assertTrue(Files.isRegularFile(duelCfgPath), "features/duel/config.yml must exist");
      org.bukkit.configuration.file.YamlConfiguration cfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(duelCfgPath.toFile());
      assertTrue(cfg.getBoolean("enabled"));
      assertFalse(cfg.contains("prefix"));
      assertEquals("duel_arena", cfg.getString("world-name"));
      assertFalse(cfg.getBoolean("database.enabled", true), "Duel kit database must default to false (uses kits.yml)");
      assertEquals("mysql", cfg.getString("database.type"));
      assertEquals("ga_", cfg.getString("database.table-prefix"));
      assertEquals("ga_duel_kits", DuelFeature.resolveKitTableName("ga_"));
      assertEquals("custom_duel_kits", DuelFeature.resolveKitTableName("custom_"));
      assertEquals("ga_duel_kits", DuelFeature.resolveKitTableName("bad; DROP TABLE"));
      assertEquals("system.duel.admin.setkit", cfg.getString("permissions.setkit"));
      assertEquals("system.duel.admin.delkit", cfg.getString("permissions.delkit"));
      assertEquals("system.duel.watch", cfg.getString("permissions.watch"));
      assertEquals("Alex-vs-Steve", DuelFeature.formatDuelMatchKey("Alex", "Steve"));
      assertTrue(DuelFeature.matchesDuelQuery("Alex-vs-Steve", "Alex", "Steve"));
      assertTrue(DuelFeature.matchesDuelQuery("Steve-gegen-Alex", "Alex", "Steve"));
      assertTrue(DuelFeature.matchesDuelQuery("Alex-Steve", "Alex", "Steve"));
      assertTrue(DuelFeature.matchesDuelQuery("alex gegen steve", "Alex", "Steve"));
      assertTrue(DuelFeature.matchesDuelQuery("Steve", "Alex", "Steve"));
      assertFalse(DuelFeature.matchesDuelQuery("Notch", "Alex", "Steve"));
      assertEquals("netherite", DuelFeature.normalizeKitKey("Netherite"));
      assertEquals("iron_1", DuelFeature.normalizeKitKey("iron_1"));
      assertNull(DuelFeature.normalizeKitKey("bad name!"));
      assertFalse(DuelFeature.shouldKeepInventoryOnDuelDeath(DuelFeature.DuelMode.STANDARD), "Standard duel must drop/lose loser items");
      assertTrue(DuelFeature.shouldKeepInventoryOnDuelDeath(DuelFeature.DuelMode.KIT), "Kit duel must protect & restore original items");
      assertTrue(DuelFeature.shouldAllowDuelPvpOverride(true));
      assertFalse(DuelFeature.shouldAllowDuelPvpOverride(false));
      // Disconnecting during a duel must NEVER leave the quitter in Spectator / postDuelStates
      assertFalse(DuelFeature.shouldEnterPostDuelSpectator(true, true, false));
      assertFalse(DuelFeature.shouldEnterPostDuelSpectator(true, true, true));
      assertTrue(DuelFeature.shouldEnterPostDuelSpectator(false, true, false));
      assertTrue(DuelFeature.shouldEnterPostDuelSpectator(false, false, true));

      // Custom duel outcome broadcast without vanilla death message / item name, and SMP death messages suppressed by default
      String broadcast = cfg.getString("messages.duel-broadcast", "");
      assertFalse(broadcast.isBlank(), "duel-broadcast must be configured");
      String formattedBroadcast = DuelFeature.formatDuelResultMessage(broadcast, "Alex", "Steve");
      assertTrue(formattedBroadcast.contains("Alex") && formattedBroadcast.contains("Steve"));
      assertFalse(formattedBroadcast.toLowerCase().contains("erschlagen"));
      assertFalse(formattedBroadcast.toLowerCase().contains("getötet"));
      org.bukkit.configuration.file.YamlConfiguration rootCfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
         Path.of("src", "main", "resources", "config.yml").toFile()
      );
      assertTrue(rootCfg.getBoolean("chat.suppress-death-messages", false), "SMP vanilla death messages must be suppressed by default");

      // Duel-Kit Migration (YAML <-> Datenbank)
      assertEquals(Boolean.TRUE, DuelFeature.parseMigrateDirection("yml-to-db"));
      assertEquals(Boolean.TRUE, DuelFeature.parseMigrateDirection("import"));
      assertEquals(Boolean.TRUE, DuelFeature.parseMigrateDirection("yml2db"));
      assertEquals(Boolean.FALSE, DuelFeature.parseMigrateDirection("db-to-yml"));
      assertEquals(Boolean.FALSE, DuelFeature.parseMigrateDirection("export"));
      assertEquals(Boolean.FALSE, DuelFeature.parseMigrateDirection("db2yml"));
      assertNull(DuelFeature.parseMigrateDirection("invalid"));
      assertNull(DuelFeature.parseMigrateDirection(""));
      assertFalse(cfg.getString("messages.migrate-yml-to-db-done", "").isBlank());
      assertFalse(cfg.getString("messages.migrate-db-to-yml-done", "").isBlank());
   }

   @Test
   void realTimeFeatureSyncsTimeWeatherAndNativeBedMenu() throws Exception {
      org.bukkit.configuration.file.YamlConfiguration cfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
         Path.of("src", "main", "resources", "features", "realtime", "config.yml").toFile()
      );
      assertTrue(cfg.getBoolean("enabled", false));
      assertEquals("Europe/Berlin", cfg.getString("timezone"));
      assertTrue(cfg.getBoolean("sync-time", false));
      assertTrue(cfg.getBoolean("weather.enabled", false));
      assertEquals("Deutschland", cfg.getString("weather.location"));
      assertTrue(cfg.getStringList("excluded-worlds").contains("duel_arena"));
      assertTrue(cfg.getBoolean("bed-menu.enabled", false));
      assertTrue(cfg.getString("bed-menu.sleep-only-button", "").contains("Nur schlafen"));
      assertTrue(cfg.getString("bed-menu.go-offline-button", "").contains("Offline gehen"));

      // Zeit-Umrechnung: 06:00 = 0, 12:00 = 6000, 18:00 = 12000, 00:00 = 18000
      assertEquals(0L, RealTimeFeature.localTimeToMinecraftTicks(java.time.LocalTime.of(6, 0)));
      assertEquals(6000L, RealTimeFeature.localTimeToMinecraftTicks(java.time.LocalTime.of(12, 0)));
      assertEquals(12000L, RealTimeFeature.localTimeToMinecraftTicks(java.time.LocalTime.of(18, 0)));
      assertEquals(18000L, RealTimeFeature.localTimeToMinecraftTicks(java.time.LocalTime.of(0, 0)));

      // Zeitzonen (Deutschland & weltweit inkl. USA)
      assertEquals(java.time.ZoneId.of("Europe/Berlin"), RealTimeFeature.parseZoneId("Europe/Berlin"));
      assertEquals(java.time.ZoneId.of("Europe/Berlin"), RealTimeFeature.parseZoneId("Deutschland"));
      assertEquals(java.time.ZoneId.of("America/New_York"), RealTimeFeature.parseZoneId("America/New_York"));
      assertEquals(java.time.ZoneId.of("America/Los_Angeles"), RealTimeFeature.parseZoneId("USA-West"));
      assertNull(RealTimeFeature.parseZoneId("Not/A_Timezone"));

      // Open-Meteo WMO-Wettercodes & JSON-Parsing
      assertEquals(RealTimeFeature.RealWeather.CLEAR, RealTimeFeature.mapWmoWeatherCode(0));
      assertEquals(RealTimeFeature.RealWeather.CLEAR, RealTimeFeature.mapWmoWeatherCode(3));
      assertEquals(RealTimeFeature.RealWeather.RAIN, RealTimeFeature.mapWmoWeatherCode(61));
      assertEquals(RealTimeFeature.RealWeather.RAIN, RealTimeFeature.mapWmoWeatherCode(73));
      assertEquals(RealTimeFeature.RealWeather.THUNDER, RealTimeFeature.mapWmoWeatherCode(95));
      assertEquals(63, RealTimeFeature.parseOpenMeteoWeatherCode("{\"current\":{\"time\":\"2026-12-09T19:00\",\"weather_code\":63}}"));
      double[] coords = RealTimeFeature.parseOpenMeteoGeocoding("{\"results\":[{\"name\":\"New York\",\"latitude\":40.71427,\"longitude\":-74.00597}]}");
      assertNotNull(coords);
      assertEquals(40.71427, coords[0], 0.0001);
      assertEquals(-74.00597, coords[1], 0.0001);

      // Proxy KickPlayer Payload (Velocity / BungeeCord kompletter Disconnect)
      byte[] payload = RealTimeFeature.buildProxyKickPayload("Steve", "§aGute Nacht!");
      try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(payload))) {
         assertEquals("KickPlayer", in.readUTF());
         assertEquals("Steve", in.readUTF());
         assertEquals("§aGute Nacht!", in.readUTF());
      }
   }

   @Test
   void portedAuctionHouseAndOrdersConfigAndParsingWork() {
      org.bukkit.configuration.file.YamlConfiguration cfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
         Path.of("src", "main", "resources", "features", "aktionshaus", "config.yml").toFile()
      );
      assertTrue(cfg.getBoolean("enabled", false));
      assertEquals(5.0, cfg.getDouble("auction.fee-percent"), 0.001);
      assertEquals(48L, cfg.getLong("auction.duration-hours"));
      assertEquals(10, cfg.getInt("auction.max-listings"));
      assertTrue(cfg.getStringList("auction.blacklist").contains("BEDROCK"));
      assertEquals(7L, cfg.getLong("order.duration-days"));
      assertEquals(5, cfg.getInt("order.max-orders"));
      assertTrue(cfg.getStringList("order.blacklist").contains("SPAWNER"));

      // Geld-Parser (DE/EN + Einheiten k/m/mio/mrd)
      assertEquals(4.5, AhMsg.parseMoney("4,5"), 0.001);
      assertEquals(1200.0, AhMsg.parseMoney("1.200"), 0.001);
      assertEquals(1200.5, AhMsg.parseMoney("1.200,50"), 0.001);
      assertEquals(2000.0, AhMsg.parseMoney("2k"), 0.001);
      assertEquals(1_500_000.0, AhMsg.parseMoney("1,5m"), 0.001);
      assertEquals(2_000_000.0, AhMsg.parseMoney("2mio"), 0.001);
      assertEquals(1_000_000_000.0, AhMsg.parseMoney("1mrd"), 0.001);
      assertEquals(-1.0, AhMsg.parseMoney("abc"), 0.001);
      assertEquals(-1.0, AhMsg.parseMoney("0"), 0.001);

      // Zeitformatierung
      assertEquals("2 T 0 Std", AhMsg.duration(48L * 3_600_000L));
      assertEquals("1 Std 30 Min", AhMsg.duration(90L * 60_000L));

      // plugin.yml registriert /aktionshaus (/ah, /auktionshaus) und /order (/orders, /bestellung)
      org.bukkit.configuration.file.YamlConfiguration pluginYml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
         Path.of("src", "main", "resources", "plugin.yml").toFile()
      );
      assertTrue(pluginYml.getStringList("commands.aktionshaus.aliases").contains("ah"));
      assertTrue(pluginYml.getStringList("commands.aktionshaus.aliases").contains("auktionshaus"));
      assertTrue(pluginYml.isConfigurationSection("commands.order"));
      assertTrue(pluginYml.getStringList("commands.order.aliases").contains("orders"));
   }
}
