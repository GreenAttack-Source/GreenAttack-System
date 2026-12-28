package de.greenattack.system.features;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reine, plattformunabhängige Preis- & Bewertungs-Engine für {@link SellFeature}.
 *
 * <p>Verbindet drei faire Säulen zu einem transparenten Verkaufspreis:
 * <ol>
 *   <li>Markt- oder Konfig-Basiswert (inkl. Haltbarkeits-Skalierung &amp; Arbitrage-Schutz),</li>
 *   <li>Verzauberungs-Bonus für echte verzauberte Ausrüstung &amp; Bücher (mit fairem Cap),</li>
 *   <li>Kisten-Bewertung direkt gekoppelt an Kisten-Stufe (Tier 1–5) &amp; echte Gewinn-Chance (%)
 *       aus PDC-Tags (GreenAttack-Aushilfe) oder Legacy-Herkunfts-Lore.</li>
 * </ol>
 */
public final class SellPricingEngine {

   public static final String CRATE_PDC_NAMESPACE = "greenattack";
   public static final String CRATE_ID_KEY = "crate_id";
   public static final String CRATE_TIER_KEY = "crate_tier";
   public static final String CRATE_CHANCE_KEY = "crate_chance";
   public static final String CRATE_STACK_KEY = "crate_stack_amount";

   private static final Pattern RATE_PATTERN = Pattern.compile("(?i)(?:rate|chance)\\s*(?:»|:)\\s*(\\d+(?:[.,]\\d+)?)\\s*%");
   private static final Pattern ORIGIN_CRATE_PATTERN = Pattern.compile("(?i)(?:kiste\\s*»|gezogen\\s+aus:)\\s*(.+)");

   private static final Map<String, Integer> KNOWN_CRATE_TIERS = buildKnownCrateTiers();
   private static final Map<String, String> KNOWN_CRATE_DISPLAY_NAMES = buildKnownCrateDisplayNames();
   private static final Map<String, Double> DEFAULT_ENCHANT_VALUES = buildDefaultEnchantValues();

   private SellPricingEngine() {
   }

   public record CrateInfo(
      String crateId,
      String displayName,
      int tier,
      double chancePercent,
      int originalStackAmount,
      boolean fromPdc
   ) {
      public CrateRarity rarity() {
         return CrateRarity.fromChance(this.chancePercent);
      }
   }

   public enum CrateRarity {
      MYTHIC("MYTHISCH", "&d&l", 1.0),
      LEGENDARY("LEGENDÄR", "&6&l", 5.0),
      EPIC("EPISCH", "&5&l", 15.0),
      RARE("SELTEN", "&b&l", 40.0),
      COMMON("NORMAL", "&7", 100.0);

      public final String label;
      public final String colorCode;
      public final double maxChance;

      CrateRarity(String label, String colorCode, double maxChance) {
         this.label = label;
         this.colorCode = colorCode;
         this.maxChance = maxChance;
      }

      public static CrateRarity fromChance(double chancePercent) {
         double eff = normalizeChance(chancePercent);
         if (eff <= 1.0) {
            return MYTHIC;
         }
         if (eff <= 5.0) {
            return LEGENDARY;
         }
         if (eff <= 15.0) {
            return EPIC;
         }
         if (eff <= 40.0) {
            return RARE;
         }
         return COMMON;
      }
   }

   public record CratePricingConfig(
      boolean enabled,
      Map<Integer, Double> tierBaseValues,
      double referenceChancePercent,
      double chanceExponent,
      double minRarityMultiplier,
      double maxRarityMultiplier,
      double normalItemBlendFactor,
      double maxPerItemValue,
      int legacyStackableDivisor
   ) {
      public static CratePricingConfig defaults() {
         Map<Integer, Double> tiers = new LinkedHashMap<>();
         tiers.put(1, 1200.0);
         tiers.put(2, 1800.0);
         tiers.put(3, 3200.0);
         tiers.put(4, 6000.0);
         tiers.put(5, 11000.0);
         return new CratePricingConfig(
            true,
            Collections.unmodifiableMap(tiers),
            15.0,
            0.72,
            0.35,
            16.0,
            0.25,
            250000.0,
            16
         );
      }

      public double baseForTier(int tier) {
         int clamped = Math.max(1, Math.min(5, tier));
         Double exact = this.tierBaseValues.get(clamped);
         if (exact != null && Double.isFinite(exact) && exact > 0.0) {
            return exact;
         }
         return switch (clamped) {
            case 1 -> 1200.0;
            case 2 -> 1800.0;
            case 3 -> 3200.0;
            case 4 -> 6000.0;
            default -> 11000.0;
         };
      }
   }

   public record EnchantPricingConfig(
      boolean enabled,
      double defaultPerLevel,
      double bookFactor,
      double maxBonusPerItem,
      double maxBonusPerBook
   ) {
      public static EnchantPricingConfig defaults() {
         return new EnchantPricingConfig(true, 180.0, 0.75, 8000.0, 6000.0);
      }
   }

   public record ItemPriceBreakdown(
      BigDecimal baseUnitValue,
      BigDecimal enchantBonusUnit,
      BigDecimal crateUnitValue,
      BigDecimal crateBonusUnit,
      BigDecimal geldMetaBonusUnit,
      BigDecimal globalBoosterBonusUnit,
      BigDecimal finalUnitValue,
      CrateInfo crateInfo,
      boolean usedMarketPrice,
      double geldMetaMultiplier,
      double globalSellMultiplier
   ) {
      public boolean isCrateValued() {
         return this.crateInfo != null && this.crateUnitValue.signum() > 0;
      }
   }

   private static Map<String, Integer> buildKnownCrateTiers() {
      Map<String, Integer> map = new LinkedHashMap<>();
      // Tier 1
      map.put("plushie", 1);
      map.put("plueschtier", 1);
      map.put("plüschtier", 1);
      // Tier 2
      map.put("frostbite", 2);
      map.put("frost", 2);
      map.put("home", 2);
      map.put("zuhause", 2);
      map.put("garden", 2);
      map.put("garten", 2);
      map.put("medieval", 2);
      map.put("mittelalter", 2);
      map.put("modern", 2);
      // Tier 3
      map.put("harvest", 3);
      map.put("ernte", 3);
      map.put("skins", 3);
      map.put("waffen", 3);
      map.put("support", 3);
      map.put("helfer", 3);
      map.put("verdant", 3);
      map.put("wald", 3);
      map.put("tidal", 3);
      map.put("ozean", 3);
      map.put("inferno", 3);
      // Tier 4
      map.put("forge", 4);
      map.put("schmiede", 4);
      map.put("warden", 4);
      map.put("waerter", 4);
      map.put("wärter", 4);
      map.put("tempest", 4);
      map.put("sturm", 4);
      map.put("phantom", 4);
      // Tier 5
      map.put("astral", 5);
      return Collections.unmodifiableMap(map);
   }

   private static Map<String, String> buildKnownCrateDisplayNames() {
      Map<String, String> map = new LinkedHashMap<>();
      map.put("plushie", "Plüschtier");
      map.put("plueschtier", "Plüschtier");
      map.put("plüschtier", "Plüschtier");
      map.put("frostbite", "Frost");
      map.put("frost", "Frost");
      map.put("home", "Zuhause");
      map.put("zuhause", "Zuhause");
      map.put("garden", "Garten");
      map.put("garten", "Garten");
      map.put("medieval", "Mittelalter");
      map.put("mittelalter", "Mittelalter");
      map.put("modern", "Modern");
      map.put("harvest", "Ernte");
      map.put("ernte", "Ernte");
      map.put("skins", "Waffen");
      map.put("waffen", "Waffen");
      map.put("support", "Helfer");
      map.put("helfer", "Helfer");
      map.put("verdant", "Wald");
      map.put("wald", "Wald");
      map.put("tidal", "Ozean");
      map.put("ozean", "Ozean");
      map.put("inferno", "Inferno");
      map.put("forge", "Schmiede");
      map.put("schmiede", "Schmiede");
      map.put("warden", "Wärter");
      map.put("waerter", "Wärter");
      map.put("wärter", "Wärter");
      map.put("tempest", "Sturm");
      map.put("sturm", "Sturm");
      map.put("phantom", "Phantom");
      map.put("astral", "Astral");
      return Collections.unmodifiableMap(map);
   }

   private static Map<String, Double> buildDefaultEnchantValues() {
      Map<String, Double> map = new LinkedHashMap<>();
      // Seltene / Schatz-Verzauberungen
      map.put("mending", 1200.0);
      map.put("swift_sneak", 900.0);
      map.put("wind_burst", 1100.0);
      map.put("soul_speed", 650.0);
      map.put("silk_touch", 650.0);
      map.put("fortune", 450.0);
      map.put("looting", 450.0);
      map.put("infinity", 600.0);
      map.put("channeling", 550.0);
      map.put("frost_walker", 400.0);
      map.put("density", 420.0);
      map.put("breach", 450.0);
      // Kampf-, Rüstungs- & Werkzeug-Verzauberungen
      map.put("protection", 260.0);
      map.put("sharpness", 260.0);
      map.put("efficiency", 240.0);
      map.put("unbreaking", 260.0);
      map.put("power", 240.0);
      map.put("feather_falling", 250.0);
      map.put("thorns", 260.0);
      map.put("fire_aspect", 300.0);
      map.put("flame", 350.0);
      map.put("riptide", 320.0);
      map.put("loyalty", 280.0);
      map.put("impaling", 240.0);
      map.put("respiration", 220.0);
      map.put("aqua_affinity", 320.0);
      map.put("depth_strider", 260.0);
      map.put("sweeping_edge", 260.0);
      map.put("quick_charge", 240.0);
      map.put("multishot", 380.0);
      map.put("piercing", 180.0);
      map.put("luck_of_the_sea", 220.0);
      map.put("lure", 220.0);
      map.put("smite", 180.0);
      map.put("bane_of_arthropods", 120.0);
      map.put("knockback", 180.0);
      map.put("punch", 200.0);
      map.put("fire_protection", 180.0);
      map.put("blast_protection", 180.0);
      map.put("projectile_protection", 180.0);
      // Flüche geben keinen Bonus
      map.put("binding_curse", 0.0);
      map.put("vanishing_curse", 0.0);
      return Collections.unmodifiableMap(map);
   }

   public static double normalizeChance(double chancePercent) {
      if (!Double.isFinite(chancePercent) || chancePercent <= 0.0) {
         return 100.0;
      }
      return Math.max(0.05, Math.min(100.0, chancePercent));
   }

   public static int resolveCrateTier(String crateNameOrId) {
      if (crateNameOrId == null || crateNameOrId.isBlank()) {
         return 2;
      }
      String cleaned = foldCrateToken(crateNameOrId);
      Integer direct = KNOWN_CRATE_TIERS.get(cleaned);
      if (direct != null) {
         return direct;
      }
      for (Map.Entry<String, Integer> entry : KNOWN_CRATE_TIERS.entrySet()) {
         if (cleaned.contains(entry.getKey())) {
            return entry.getValue();
         }
      }
      return 2;
   }

   public static String resolveCrateDisplayName(String crateNameOrId) {
      if (crateNameOrId == null || crateNameOrId.isBlank()) {
         return "Kiste";
      }
      String cleaned = foldCrateToken(crateNameOrId);
      String direct = KNOWN_CRATE_DISPLAY_NAMES.get(cleaned);
      if (direct != null) {
         return direct;
      }
      for (Map.Entry<String, String> entry : KNOWN_CRATE_DISPLAY_NAMES.entrySet()) {
         if (cleaned.contains(entry.getKey())) {
            return entry.getValue();
         }
      }
      String trimmed = crateNameOrId.trim();
      return trimmed.isEmpty() ? "Kiste" : trimmed;
   }

   private static String foldCrateToken(String raw) {
      if (raw == null) {
         return "";
      }
      String s = stripColorCodes(raw)
         .toLowerCase(Locale.ROOT)
         .replace("kiste", "")
         .replace("crate", "")
         .replace("ä", "ae")
         .replace("ö", "oe")
         .replace("ü", "ue")
         .replace("ß", "ss")
         .replaceAll("[^a-z0-9]", "");
      return s.trim();
   }

   public static String stripColorCodes(String input) {
      if (input == null || input.isEmpty()) {
         return "";
      }
      return input.replaceAll("(?i)[§&]x(?:[§&][0-9a-f]){6}", "")
         .replaceAll("(?i)[§&][0-9a-fk-or]", "")
         .trim();
   }

   /**
    * Erzeugt eine {@link CrateInfo} direkt aus fälschungssicheren PDC-Daten (GreenAttack-Aushilfe).
    */
   public static CrateInfo fromPdc(String crateId, Integer crateTier, Double chancePercent, Integer stackAmount) {
      if (crateId == null || crateId.isBlank()) {
         return null;
      }
      double effChance = (chancePercent != null && Double.isFinite(chancePercent) && chancePercent > 0.0)
         ? normalizeChance(chancePercent)
         : 100.0;
      int tier = (crateTier != null && crateTier >= 1 && crateTier <= 5)
         ? crateTier
         : resolveCrateTier(crateId);
      int stack = (stackAmount != null && stackAmount >= 1) ? Math.min(64, stackAmount) : 1;
      return new CrateInfo(crateId.trim().toLowerCase(Locale.ROOT), resolveCrateDisplayName(crateId), tier, effChance, stack, true);
   }

   /**
    * Fallback-Parser für bereits früher gezogene Kisten-Items (ohne PDC-Tag), anhand der Herkunfts-Lore
    * ({@code ┃ Kiste » ...} und {@code ┃ Rate » X% ◆ ... ◆}).
    */
   public static CrateInfo parseCrateInfoFromLore(List<String> plainOrLegacyLoreLines, int itemMaxStackSize, int legacyStackableDivisor) {
      if (plainOrLegacyLoreLines == null || plainOrLegacyLoreLines.isEmpty()) {
         return null;
      }
      String foundCrateRaw = null;
      Double foundRate = null;
      for (String rawLine : plainOrLegacyLoreLines) {
         if (rawLine == null || rawLine.isBlank()) {
            continue;
         }
         String plain = stripColorCodes(rawLine).replaceFirst("^[┃|✦★•▪\\s]+", "").trim();
         if (foundCrateRaw == null) {
            Matcher mOrigin = ORIGIN_CRATE_PATTERN.matcher(plain);
            if (mOrigin.find()) {
               foundCrateRaw = mOrigin.group(1).trim();
            }
         }
         if (foundRate == null) {
            Matcher mRate = RATE_PATTERN.matcher(plain);
            if (mRate.find()) {
               String num = mRate.group(1).replace(',', '.');
               try {
                  double parsed = Double.parseDouble(num);
                  if (Double.isFinite(parsed) && parsed > 0.0) {
                     foundRate = normalizeChance(parsed);
                  }
               } catch (NumberFormatException ignored) {
               }
            }
         }
      }
      if (foundCrateRaw == null && foundRate == null) {
         return null;
      }
      String safeRaw = foundCrateRaw != null ? foundCrateRaw : "kiste";
      String id = foldCrateToken(safeRaw);
      if (id.isEmpty()) {
         id = "crate";
      }
      int tier = resolveCrateTier(safeRaw);
      double chance = foundRate != null ? foundRate : 25.0;
      int stackDiv = itemMaxStackSize > 1 ? Math.max(1, Math.min(itemMaxStackSize, Math.max(1, legacyStackableDivisor))) : 1;
      return new CrateInfo(id, resolveCrateDisplayName(safeRaw), tier, chance, stackDiv, false);
   }

   /**
    * Berechnet den fairen Verzauberungs-Bonus pro Einzel-Item.
    */
   public static BigDecimal calculateEnchantmentBonus(Map<String, Integer> enchantmentsByKey, boolean isEnchantedBook, EnchantPricingConfig config) {
      if (config == null || !config.enabled() || enchantmentsByKey == null || enchantmentsByKey.isEmpty()) {
         return BigDecimal.ZERO;
      }
      double sum = 0.0;
      for (Map.Entry<String, Integer> entry : enchantmentsByKey.entrySet()) {
         if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) {
            continue;
         }
         String key = entry.getKey().trim().toLowerCase(Locale.ROOT);
         int colon = key.indexOf(':');
         if (colon >= 0 && colon + 1 < key.length()) {
            key = key.substring(colon + 1);
         }
         double perLevel = DEFAULT_ENCHANT_VALUES.getOrDefault(key, config.defaultPerLevel());
         if (perLevel <= 0.0) {
            continue;
         }
         int level = Math.min(10, entry.getValue());
         // Leicht überproportionale Wertung höherer Stufen (z. B. Schutz IV > 4x Schutz I)
         double levelScale = level <= 1 ? 1.0 : level * (1.0 + (level - 1) * 0.12);
         sum += perLevel * levelScale;
      }
      if (isEnchantedBook) {
         sum *= Math.max(0.1, config.bookFactor());
      }
      double cap = isEnchantedBook ? config.maxBonusPerBook() : config.maxBonusPerItem();
      if (cap > 0.0) {
         sum = Math.min(sum, cap);
      }
      if (!Double.isFinite(sum) || sum <= 0.0) {
         return BigDecimal.ZERO;
      }
      return BigDecimal.valueOf(sum).setScale(2, RoundingMode.HALF_UP);
   }

   /**
    * Berechnet den gesamten fairen Crate-Wert eines einzelnen Ziehungs-Gewinns (vor Teilung durch die ursprüngliche Stack-Größe).
    */
   public static double calculateCrateDropTotalValue(int crateTier, double chancePercent, CratePricingConfig config) {
      if (config == null || !config.enabled()) {
         return 0.0;
      }
      double tierBase = config.baseForTier(crateTier);
      double effChance = normalizeChance(chancePercent);
      double ref = Math.max(1.0, config.referenceChancePercent());
      double exp = Math.max(0.1, Math.min(2.0, config.chanceExponent()));
      double rawMult = Math.pow(ref / effChance, exp);
      double clampedMult = Math.max(config.minRarityMultiplier(), Math.min(config.maxRarityMultiplier(), rawMult));
      double value = tierBase * clampedMult;
      if (config.maxPerItemValue() > 0.0) {
         value = Math.min(value, config.maxPerItemValue());
      }
      return Double.isFinite(value) && value > 0.0 ? value : 0.0;
   }

   /**
    * Vollständige, transparente Einzelstück-Preisberechnung inkl. Haltbarkeit, Verzauberungen,
    * Crate-Tier &amp; Drop-Chance, Geld-Meta und Globalem Sell-Booster.
    */
   public static ItemPriceBreakdown evaluateUnit(
      BigDecimal rawBaseUnitPrice,
      boolean usedMarketPrice,
      double durabilityFraction,
      Map<String, Integer> enchantmentsByKey,
      boolean isEnchantedBook,
      EnchantPricingConfig enchantConfig,
      CrateInfo crateInfo,
      CratePricingConfig crateConfig,
      double geldMetaMultiplier,
      double globalSellMultiplier,
      int decimalPlaces
   ) {
      int scale = Math.max(0, Math.min(4, decimalPlaces));
      BigDecimal base = (rawBaseUnitPrice != null && rawBaseUnitPrice.signum() > 0) ? rawBaseUnitPrice : BigDecimal.ZERO;
      double clampedDurability = Math.max(0.0, Math.min(1.0, Double.isFinite(durabilityFraction) ? durabilityFraction : 1.0));
      if (clampedDurability < 1.0 && base.signum() > 0) {
         base = base.multiply(BigDecimal.valueOf(clampedDurability));
      }

      BigDecimal enchantBonus = calculateEnchantmentBonus(enchantmentsByKey, isEnchantedBook, enchantConfig);
      if (clampedDurability < 1.0 && enchantBonus.signum() > 0) {
         // Beschädigte Ausrüstung behält mindestens 35% des Verzauberungswerts (fair für gebrauchte Kisten-Items)
         double enchDurability = 0.35 + 0.65 * clampedDurability;
         enchantBonus = enchantBonus.multiply(BigDecimal.valueOf(enchDurability));
      }

      BigDecimal normalTotal = base.add(enchantBonus);

      BigDecimal crateUnitValue = BigDecimal.ZERO;
      BigDecimal crateBonus = BigDecimal.ZERO;
      BigDecimal effectivePreBoost = normalTotal;

      if (crateInfo != null && crateConfig != null && crateConfig.enabled()) {
         double dropTotal = calculateCrateDropTotalValue(crateInfo.tier(), crateInfo.chancePercent(), crateConfig);
         int stackDiv = Math.max(1, crateInfo.originalStackAmount());
         double perUnitCrate = dropTotal / stackDiv;
         if (clampedDurability < 1.0) {
            perUnitCrate *= (0.50 + 0.50 * clampedDurability);
         }
         BigDecimal crateFloor = BigDecimal.valueOf(perUnitCrate);
         BigDecimal blended = crateFloor.add(normalTotal.multiply(BigDecimal.valueOf(Math.max(0.0, crateConfig.normalItemBlendFactor()))));
         if (crateConfig.maxPerItemValue() > 0.0) {
            BigDecimal cap = BigDecimal.valueOf(crateConfig.maxPerItemValue());
            if (blended.compareTo(cap) > 0) {
               blended = cap;
            }
         }
         if (blended.compareTo(normalTotal) > 0) {
            crateUnitValue = blended;
            crateBonus = blended.subtract(normalTotal);
            effectivePreBoost = blended;
         } else {
            crateUnitValue = normalTotal;
         }
      }

      double safeMeta = (Double.isFinite(geldMetaMultiplier) && geldMetaMultiplier > 1.0) ? geldMetaMultiplier : 1.0;
      BigDecimal metaBonus = BigDecimal.ZERO;
      BigDecimal afterMeta = effectivePreBoost;
      // Geld-Meta gilt auf den normalen/Markt-Wert (bei Marktpreisen ist Geld-Meta ggf. schon enthalten, dann safeMeta == 1.0)
      if (safeMeta > 1.0 && effectivePreBoost.signum() > 0) {
         BigDecimal multiplied = effectivePreBoost.multiply(BigDecimal.valueOf(safeMeta));
         metaBonus = multiplied.subtract(effectivePreBoost);
         afterMeta = multiplied;
      }

      double safeGlobal = (Double.isFinite(globalSellMultiplier) && globalSellMultiplier > 1.0) ? globalSellMultiplier : 1.0;
      BigDecimal globalBonus = BigDecimal.ZERO;
      BigDecimal finalUnit = afterMeta;
      if (safeGlobal > 1.0 && afterMeta.signum() > 0) {
         BigDecimal multiplied = afterMeta.multiply(BigDecimal.valueOf(safeGlobal));
         globalBonus = multiplied.subtract(afterMeta);
         finalUnit = multiplied;
      }

      return new ItemPriceBreakdown(
         base.setScale(scale, RoundingMode.HALF_UP),
         enchantBonus.setScale(scale, RoundingMode.HALF_UP),
         crateUnitValue.setScale(scale, RoundingMode.HALF_UP),
         crateBonus.setScale(scale, RoundingMode.HALF_UP),
         metaBonus.setScale(scale, RoundingMode.HALF_UP),
         globalBonus.setScale(scale, RoundingMode.HALF_UP),
         finalUnit.setScale(scale, RoundingMode.HALF_UP),
         crateInfo,
         usedMarketPrice,
         safeMeta,
         safeGlobal
      );
   }

   public static String formatChancePercent(double chancePercent) {
      double eff = normalizeChance(chancePercent);
      double rounded = Math.round(eff * 100.0) / 100.0;
      if (Math.abs(rounded - Math.rint(rounded)) < 0.0001) {
         return Long.toString(Math.round(rounded)) + "%";
      }
      return String.format(Locale.US, "%.2f", rounded).replaceAll("0+$", "").replaceAll("\\.$", "") + "%";
   }
}
