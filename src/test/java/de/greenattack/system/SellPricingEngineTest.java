package de.greenattack.system;

import static org.junit.jupiter.api.Assertions.*;

import de.greenattack.system.features.SellPricingEngine;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class SellPricingEngineTest {

   @Test
   void rarerChanceAndHigherCrateTierAlwaysPayMore() {
      SellPricingEngine.CratePricingConfig cfg = SellPricingEngine.CratePricingConfig.defaults();

      double commonTier1 = SellPricingEngine.calculateCrateDropTotalValue(1, 30.0, cfg);
      double rareTier1 = SellPricingEngine.calculateCrateDropTotalValue(1, 5.0, cfg);
      double mythicTier1 = SellPricingEngine.calculateCrateDropTotalValue(1, 1.0, cfg);
      assertTrue(commonTier1 > 0.0);
      assertTrue(rareTier1 > commonTier1, "Seltenere Rate muss mehr wert sein");
      assertTrue(mythicTier1 > rareTier1, "Mythische Rate muss mehr wert sein als legendäre");

      double astralRare = SellPricingEngine.calculateCrateDropTotalValue(5, 2.0, cfg);
      double wardenRare = SellPricingEngine.calculateCrateDropTotalValue(4, 2.0, cfg);
      double infernoRare = SellPricingEngine.calculateCrateDropTotalValue(3, 2.0, cfg);
      assertTrue(astralRare > wardenRare, "Astral-Kiste muss höher bewerten als Wärter-Kiste");
      assertTrue(wardenRare > infernoRare, "Legendäre Kiste muss höher bewerten als Epische");
   }

   @Test
   void crateStackAmountPrevents64xExploit() {
      SellPricingEngine.CratePricingConfig crateCfg = SellPricingEngine.CratePricingConfig.defaults();
      SellPricingEngine.EnchantPricingConfig enchCfg = SellPricingEngine.EnchantPricingConfig.defaults();

      SellPricingEngine.CrateInfo singleDrop = SellPricingEngine.fromPdc("astral", 5, 2.0, 1);
      SellPricingEngine.CrateInfo stack16Drop = SellPricingEngine.fromPdc("astral", 5, 2.0, 16);

      var singleBd = SellPricingEngine.evaluateUnit(BigDecimal.valueOf(10.0), false, 1.0, Map.of(), false, enchCfg, singleDrop, crateCfg, 1.0, 1.0, 2);
      var stackUnitBd = SellPricingEngine.evaluateUnit(BigDecimal.valueOf(10.0), false, 1.0, Map.of(), false, enchCfg, stack16Drop, crateCfg, 1.0, 1.0, 2);

      BigDecimal stack16Total = stackUnitBd.finalUnitValue().multiply(BigDecimal.valueOf(16));
      assertTrue(stackUnitBd.finalUnitValue().compareTo(singleBd.finalUnitValue()) < 0, "Einzelstück aus 16er Stack darf nicht vollen Einzel-Drop-Wert haben");
      // Gesamtwert der 16 Items bleibt fair im Bereich des einzelnen Drops
      assertTrue(stack16Total.doubleValue() <= singleBd.finalUnitValue().doubleValue() * 1.15);
   }

   @Test
   void legacyCrateOriginLoreIsParsedAccurately() {
      List<String> legacyLore = List.of(
         "§7Ein kosmisches Relikt",
         "",
         "§8━━━ ✦ Crate-Gewinn ✦ ━━━",
         "┃ Kiste » ✦ Astral Kiste",
         "┃ Rate » 1.5%  ◆ LEGENDÄR ◆",
         "┃ Gezogen » Tester • 28.12.2026"
      );
      SellPricingEngine.CrateInfo info = SellPricingEngine.parseCrateInfoFromLore(legacyLore, 1, 16);
      assertNotNull(info);
      assertEquals(5, info.tier());
      assertEquals("Astral", info.displayName());
      assertEquals(1.5, info.chancePercent(), 0.001);
      assertEquals(1, info.originalStackAmount());
      assertEquals(SellPricingEngine.CrateRarity.LEGENDARY, info.rarity());
      assertFalse(info.fromPdc());
   }

   @Test
   void enchantmentBonusRewardsStrongGearAndRespectsCap() {
      SellPricingEngine.EnchantPricingConfig cfg = SellPricingEngine.EnchantPricingConfig.defaults();
      BigDecimal basic = SellPricingEngine.calculateEnchantmentBonus(Map.of("unbreaking", 3), false, cfg);
      BigDecimal godSword = SellPricingEngine.calculateEnchantmentBonus(
         Map.of("sharpness", 5, "looting", 3, "fire_aspect", 2, "sweeping_edge", 3, "unbreaking", 3, "mending", 1),
         false,
         cfg
      );
      BigDecimal curseOnly = SellPricingEngine.calculateEnchantmentBonus(Map.of("vanishing_curse", 1, "binding_curse", 1), false, cfg);

      assertTrue(basic.doubleValue() > 500.0);
      assertTrue(godSword.compareTo(basic) > 0);
      assertTrue(godSword.doubleValue() <= cfg.maxBonusPerItem());
      assertEquals(0, curseOnly.signum());
   }

   @Test
   void defaultSellPricesHaveNoArbitrageAgainstMarketMinimumBuyPrices() {
      YamlConfiguration sellCfg = loadResourceYaml("features/sell/config.yml");
      YamlConfiguration marketCfg = loadResourceYaml("features/market/config.yml");
      assertNotNull(sellCfg);
      assertNotNull(marketCfg);

      double sellMult = sellCfg.getDouble("price-multiplier", 1.0);
      double minMarketMult = marketCfg.getDouble("pricing.minimum-multiplier", 0.50);

      // Prüfe zentrale Markt-Materialien: Verkaufspreis in sell/config.yml darf NIEMALS den Mindest-Kaufpreis im /markt übersteigen!
      ConfigurationSection categories = marketCfg.getConfigurationSection("categories");
      assertNotNull(categories);
      for (String cat : categories.getKeys(false)) {
         ConfigurationSection items = categories.getConfigurationSection(cat + ".items");
         if (items == null) {
            continue;
         }
         for (String mat : items.getKeys(false)) {
            if (!sellCfg.contains("prices." + mat)) {
               continue;
            }
            double marketBaseBuy = items.getDouble(mat + ".base-price", 0.0);
            double minMarketBuy = marketBaseBuy * minMarketMult;
            double sellPrice = sellCfg.getDouble("prices." + mat, 0.0) * sellMult;
            assertTrue(
               sellPrice <= minMarketBuy + 0.001,
               "Arbitrage-Risiko bei " + mat + ": sell=" + sellPrice + " > minMarketBuy=" + minMarketBuy
            );
         }
      }

      // Prüfe zentrale gecraftete Blöcke & Items gegen 0.50x Markt-Rohstoff-Einkaufspreis
      assertTrue(sellCfg.getDouble("prices.DIAMOND_BLOCK") * sellMult <= 9 * 600.0 * minMarketMult);
      assertTrue(sellCfg.getDouble("prices.NETHERITE_INGOT") * sellMult <= (4 * 8000.0 + 4 * 24.0) * minMarketMult);
      assertTrue(sellCfg.getDouble("prices.NETHERITE_BLOCK") * sellMult <= 9 * (4 * 8000.0 + 4 * 24.0) * minMarketMult);
      assertTrue(sellCfg.getDouble("prices.BEACON") * sellMult <= 45000.0 * minMarketMult);
      assertTrue(sellCfg.getDouble("prices.SHULKER_BOX") * sellMult <= 2 * 3500.0 * minMarketMult);
      assertTrue(sellCfg.getDouble("prices.MACE") * sellMult <= (85000.0 + 320.0) * minMarketMult);
      assertTrue(sellCfg.getDouble("prices.EMERALD_BLOCK") * sellMult <= 9 * 75.0 * minMarketMult);
      assertTrue(sellCfg.getDouble("prices.GOLD_BLOCK") * sellMult <= 9 * 24.0 * minMarketMult);
      assertTrue(sellCfg.getDouble("prices.IRON_BLOCK") * sellMult <= 9 * 14.0 * minMarketMult);
   }

   private static YamlConfiguration loadResourceYaml(String path) {
      try (InputStream in = SellPricingEngineTest.class.getClassLoader().getResourceAsStream(path)) {
         assertNotNull(in, "Resource fehlt: " + path);
         return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
      } catch (Exception ex) {
         fail(ex);
         return null;
      }
   }
}
