package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.ShulkerBox;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

public final class SellFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   private static final String PERMISSION = "system.sell";
   private static final String ADMIN_PERMISSION = "system.sell.admin";
   private static final int CURRENT_SELL_CONFIG_VERSION = 2;
   private static final int INPUT_SLOTS = 45;
   private static final int MENU_SIZE = 54;
   private static final int BALANCE_SLOT = 45;
   private static final int QUICKFILL_SLOT = 46;
   private static final int GELD_META_SLOT = 47;
   private static final int SUMMARY_SLOT = 48;
   private static final int SELL_SLOT = 49;
   private static final int RETURN_ALL_SLOT = 51;
   private static final int CLOSE_SLOT = 53;

   private final NamespacedKey previewLinesKey;
   private final NamespacedKey crateIdKey;
   private final NamespacedKey crateTierKey;
   private final NamespacedKey crateChanceKey;
   private final NamespacedKey crateStackKey;
   private final NamespacedKey protectedCrateKeyTag;
   private final NamespacedKey protectedCrateStationTag;
   private final NamespacedKey protectedElevatorTag;

   private volatile Set<Material> cachedProtectedMaterials = Set.of();
   private volatile SellPricingEngine.CratePricingConfig cachedCrateConfig = SellPricingEngine.CratePricingConfig.defaults();
   private volatile SellPricingEngine.EnchantPricingConfig cachedEnchantConfig = SellPricingEngine.EnchantPricingConfig.defaults();

   public SellFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "sell");
      this.previewLinesKey = new NamespacedKey(plugin, "sell_preview_lines");
      this.crateIdKey = new NamespacedKey(SellPricingEngine.CRATE_PDC_NAMESPACE, SellPricingEngine.CRATE_ID_KEY);
      this.crateTierKey = new NamespacedKey(SellPricingEngine.CRATE_PDC_NAMESPACE, SellPricingEngine.CRATE_TIER_KEY);
      this.crateChanceKey = new NamespacedKey(SellPricingEngine.CRATE_PDC_NAMESPACE, SellPricingEngine.CRATE_CHANCE_KEY);
      this.crateStackKey = new NamespacedKey(SellPricingEngine.CRATE_PDC_NAMESPACE, SellPricingEngine.CRATE_STACK_KEY);
      this.protectedCrateKeyTag = new NamespacedKey(SellPricingEngine.CRATE_PDC_NAMESPACE, "kiste_schluessel");
      this.protectedCrateStationTag = new NamespacedKey(SellPricingEngine.CRATE_PDC_NAMESPACE, "kiste_station");
      this.protectedElevatorTag = new NamespacedKey(SellPricingEngine.CRATE_PDC_NAMESPACE, "elevator_item");
      this.upgradeOrMergeSellConfig();
      this.refreshCaches();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
   }

   public void reloadFeature() {
      super.reload();
      this.upgradeOrMergeSellConfig();
      this.refreshCaches();
      if (!this.isEnabled()) {
         this.shutdownFeature();
      } else {
         this.refreshOpenMenus();
      }
   }

   private void refreshCaches() {
      Set<Material> materials = new HashSet<>();
      for (String name : this.config.getStringList("protected-materials")) {
         Material material = Material.matchMaterial(name.trim());
         if (material != null) {
            materials.add(material);
         } else {
            this.plugin.getLogger().warning("Unbekanntes geschütztes Sell-Material in features/sell/config.yml: " + name);
         }
      }
      this.cachedProtectedMaterials = Set.copyOf(materials);

      SellPricingEngine.CratePricingConfig defCrate = SellPricingEngine.CratePricingConfig.defaults();
      Map<Integer, Double> tierBases = new LinkedHashMap<>(defCrate.tierBaseValues());
      ConfigurationSection tierSec = this.config.getConfigurationSection("crate-pricing.tier-base-values");
      if (tierSec != null) {
         for (int t = 1; t <= 5; t++) {
            if (tierSec.contains(Integer.toString(t))) {
               double val = tierSec.getDouble(Integer.toString(t), defCrate.baseForTier(t));
               if (Double.isFinite(val) && val > 0.0) {
                  tierBases.put(t, val);
               }
            }
         }
      }
      this.cachedCrateConfig = new SellPricingEngine.CratePricingConfig(
         this.config.getBoolean("crate-pricing.enabled", defCrate.enabled()),
         Map.copyOf(tierBases),
         this.config.getDouble("crate-pricing.reference-chance-percent", defCrate.referenceChancePercent()),
         this.config.getDouble("crate-pricing.chance-exponent", defCrate.chanceExponent()),
         this.config.getDouble("crate-pricing.min-rarity-multiplier", defCrate.minRarityMultiplier()),
         this.config.getDouble("crate-pricing.max-rarity-multiplier", defCrate.maxRarityMultiplier()),
         this.config.getDouble("crate-pricing.normal-item-blend-factor", defCrate.normalItemBlendFactor()),
         this.config.getDouble("crate-pricing.max-per-item-value", defCrate.maxPerItemValue()),
         Math.max(1, this.config.getInt("crate-pricing.legacy-stackable-divisor", defCrate.legacyStackableDivisor()))
      );

      SellPricingEngine.EnchantPricingConfig defEnch = SellPricingEngine.EnchantPricingConfig.defaults();
      this.cachedEnchantConfig = new SellPricingEngine.EnchantPricingConfig(
         this.config.getBoolean("enchantment-pricing.enabled", defEnch.enabled()),
         this.config.getDouble("enchantment-pricing.default-per-level", defEnch.defaultPerLevel()),
         this.config.getDouble("enchantment-pricing.book-factor", defEnch.bookFactor()),
         this.config.getDouble("enchantment-pricing.max-bonus-per-item", defEnch.maxBonusPerItem()),
         this.config.getDouble("enchantment-pricing.max-bonus-per-book", defEnch.maxBonusPerBook())
      );
   }

   private void upgradeOrMergeSellConfig() {
      try (InputStream resource = this.plugin.getResource("features/sell/config.yml")) {
         if (resource == null) {
            return;
         }
         YamlConfiguration defaults = YamlConfiguration.loadConfiguration(new InputStreamReader(resource, StandardCharsets.UTF_8));
         int currentVersion = this.config.getInt("sell-config-version", 1);
         boolean changed = false;

         if (currentVersion < CURRENT_SELL_CONFIG_VERSION) {
            // Upgrade von den alten v1-Mini-Preisen auf das faire, markt-abgestimmte v2-System
            this.config.set("sell-config-version", CURRENT_SELL_CONFIG_VERSION);
            this.config.set("default-price", defaults.getDouble("default-price", 0.50));
            this.config.set("price-multiplier", defaults.getDouble("price-multiplier", 1.0));
            ConfigurationSection defaultPrices = defaults.getConfigurationSection("prices");
            if (defaultPrices != null) {
               for (String material : defaultPrices.getKeys(false)) {
                  this.config.set("prices." + material, defaultPrices.get(material));
               }
            }
            for (String section : List.of("enchantment-pricing", "crate-pricing")) {
               if (defaults.isConfigurationSection(section) && !this.config.isConfigurationSection(section)) {
                  this.config.set(section, defaults.getConfigurationSection(section));
               }
            }
            changed = true;
            this.plugin.getLogger().info("Sell-Konfiguration automatisch auf das faire v2-Preissystem (Markt- & Crate-Anbindung) aktualisiert.");
         } else {
            if (!this.config.contains("price-multiplier")) {
               this.config.set("price-multiplier", defaults.getDouble("price-multiplier", 1.0));
               changed = true;
            }
            for (String section : List.of("enchantment-pricing", "crate-pricing")) {
               ConfigurationSection defSec = defaults.getConfigurationSection(section);
               if (defSec != null) {
                  for (String key : defSec.getKeys(true)) {
                     String full = section + "." + key;
                     if (!defSec.isConfigurationSection(key) && !this.config.contains(full)) {
                        this.config.set(full, defSec.get(key));
                        changed = true;
                     }
                  }
               }
            }
            ConfigurationSection defaultPrices = defaults.getConfigurationSection("prices");
            if (defaultPrices != null) {
               for (String material : defaultPrices.getKeys(false)) {
                  String path = "prices." + material;
                  if (!this.config.contains(path)) {
                     this.config.set(path, defaultPrices.get(material));
                     changed = true;
                  }
               }
            }
         }

         ConfigurationSection defMessages = defaults.getConfigurationSection("messages");
         if (defMessages != null) {
            for (String key : defMessages.getKeys(false)) {
               String path = "messages." + key;
               if (!this.config.contains(path)) {
                  this.config.set(path, defMessages.get(key));
                  changed = true;
               }
            }
         }

         if (changed && !this.save()) {
            this.plugin.getLogger().warning("Neue GreenAttack-Sell-Konfiguration konnte nicht gespeichert werden.");
         }
      } catch (IOException exception) {
         this.plugin.getLogger().warning("Sell-Standardpreise konnten nicht geladen werden: " + exception.getMessage());
      }
   }

   private boolean hasContainerContents(ItemStack item) {
      if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
         return false;
      }
      ItemMeta meta = item.getItemMeta();
      if (meta instanceof BlockStateMeta blockStateMeta && blockStateMeta.hasBlockState() && blockStateMeta.getBlockState() instanceof ShulkerBox shulkerBox) {
         for (ItemStack content : shulkerBox.getInventory().getContents()) {
            if (content != null && !content.getType().isAir()) {
               return true;
            }
         }
      }
      if (meta instanceof BundleMeta bundleMeta && bundleMeta.hasItems()) {
         return true;
      }
      return false;
   }

   private boolean isProtectedSpecialItem(ItemStack item) {
      if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
         return false;
      }
      ItemMeta meta = item.getItemMeta();
      if (meta == null) {
         return false;
      }
      PersistentDataContainer pdc = meta.getPersistentDataContainer();
      return pdc.has(this.protectedCrateKeyTag, PersistentDataType.STRING)
         || pdc.has(this.protectedCrateStationTag, PersistentDataType.STRING)
         || pdc.has(this.protectedElevatorTag, PersistentDataType.STRING);
   }

   private boolean isBlockedItem(ItemStack item) {
      if (item == null || item.getType().isAir()) {
         return false;
      }
      if (this.isProtected(item.getType()) || this.hasContainerContents(item) || this.isProtectedSpecialItem(item)) {
         return true;
      }
      int decimalPlaces = this.decimalPlaces();
      return !isSellableUnitValue(this.unitValue(item), decimalPlaces);
   }

   public static boolean isSellableUnitValue(BigDecimal unitValue, int decimalPlaces) {
      if (unitValue == null) {
         return false;
      }
      int scale = Math.max(0, Math.min(4, decimalPlaces));
      return unitValue.setScale(scale, RoundingMode.HALF_UP).signum() > 0;
   }

   private boolean isSafeForAutoBulkSell(ItemStack item) {
      if (item == null || item.getType().isAir()) {
         return false;
      }
      if (this.isBlockedItem(item)) {
         return false;
      }
      // Keine Werkzeuge, Waffen, Rüstungen, Elytren, Schilde, Bögen etc. automatisch verkaufen
      if (item.getType().getMaxDurability() > 0) {
         return false;
      }
      // Keine Shulkerkisten, Bundles, Totems, Beacons oder Einzel-Relikte automatisch verkaufen
      String name = item.getType().name();
      if (name.endsWith("_SHULKER_BOX") || name.equals("SHULKER_BOX") || name.equals("BUNDLE") || name.endsWith("_BUNDLE")
         || item.getType() == Material.TOTEM_OF_UNDYING || item.getType() == Material.BEACON
         || item.getType() == Material.DRAGON_EGG || item.getType() == Material.ENCHANTED_BOOK
         || item.getType() == Material.ENCHANTED_GOLDEN_APPLE) {
         return false;
      }
      // Keine Kisten-Items, verzauberten Items oder umbenannten Items im Bulk-Modus anfassen
      if (this.extractCrateInfo(item) != null) {
         return false;
      }
      if (item.hasItemMeta()) {
         ItemMeta meta = item.getItemMeta();
         if (meta != null) {
            if (meta.hasDisplayName() || meta.hasEnchants() || (meta instanceof EnchantmentStorageMeta esm && esm.hasStoredEnchants())) {
               return false;
            }
         }
      }
      return true;
   }

   private void rejectUnsellableItem(Player player, ItemStack item) {
      if (this.isProtectedSpecialItem(item)) {
         this.send(player, "&cKistenschlüssel, Kisten-Blöcke und Aufzugs-Items sind geschützt und können nicht verkauft werden.");
      } else {
         this.sendWithMaterial(
            player,
            this.config.getString("messages.protected-item", "&cDieses Item kann nicht verkauft werden."),
            item == null ? null : item.getType()
         );
      }
      player.playSound(player.getLocation(), "entity.villager.no", 0.5f, 1.2f);
   }

   public void openFromMarket(Player player) {
      if (!this.isEnabled()) {
         this.sendPath(player, "messages.disabled", "&cDas Verkaufs-Feature ist deaktiviert.");
      } else if (!this.hasFeaturePermission(player, PERMISSION)) {
         this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Rechte.");
      } else if (this.plugin.getEconomyService() == null) {
         this.sendPath(player, "messages.economy-unavailable", "&cDie Economy ist gerade nicht verfügbar.");
      } else {
         this.openMenu(player);
      }
   }

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Verkaufs-Feature ist deaktiviert.");
         return true;
      }

      if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
         if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION) && !sender.isOp()) {
            this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
            return true;
         }
         this.reloadFeature();
         this.sendPath(sender, "messages.reloaded", "&aDas Verkaufs-System wurde neu geladen.");
         return true;
      }

      if (!(sender instanceof Player player)) {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }

      if (!this.hasFeaturePermission(player, PERMISSION)) {
         this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Rechte.");
         return true;
      }

      if (this.plugin.getEconomyService() == null) {
         this.sendPath(player, "messages.economy-unavailable", "&cDie Economy ist gerade nicht verfügbar.");
         return true;
      }

      if (args.length == 0) {
         this.openMenu(player);
         return true;
      }

      String sub = args[0].toLowerCase(Locale.ROOT);
      return switch (sub) {
         case "hand" -> {
            this.handleSellHand(player);
            yield true;
         }
         case "all", "alles" -> {
            this.handleSellAll(player);
            yield true;
         }
         case "price", "preis", "worth", "wert", "info" -> {
            this.handleSellPriceCheck(player);
            yield true;
         }
         default -> {
            this.sendPath(player, "messages.usage", "&7Verwendung: &f/sell &8[&ehand&8|&eall&8|&epreis&8]");
            yield true;
         }
      };
   }

   private void handleSellPriceCheck(Player player) {
      ItemStack hand = player.getInventory().getItemInMainHand();
      if (hand == null || hand.getType().isAir()) {
         this.sendPath(player, "messages.hand-empty", "&eDu hältst kein Item in deiner Haupthand.");
         return;
      }
      ItemStack clean = this.stripPreviewLore(hand.clone());
      if (this.isProtected(clean.getType()) || this.hasContainerContents(clean) || this.isProtectedSpecialItem(clean)) {
         this.rejectUnsellableItem(player, clean);
         return;
      }
      EconomyService economy = this.plugin.getEconomyService();
      int places = this.decimalPlaces();
      SellPricingEngine.ItemPriceBreakdown breakdown = this.evaluateItemBreakdown(clean, places);
      if (breakdown.finalUnitValue().signum() <= 0) {
         this.rejectUnsellableItem(player, clean);
         return;
      }
      int amount = clean.getAmount();
      BigDecimal stackTotal = this.computeStackTotalForBreakdown(clean, breakdown, places);
      String itemLabel = this.friendlyItemName(clean);

      this.send(player, "&a&l✦ Preis-Analyse &8» &f" + amount + "x " + itemLabel);
      if (breakdown.usedMarketPrice()) {
         this.send(player, "&7Basiswert &8(Markt)&7: &e" + economy.format(breakdown.baseUnitValue().doubleValue()) + " &8/ Stk.");
      } else {
         this.send(player, "&7Basiswert: &e" + economy.format(breakdown.baseUnitValue().doubleValue()) + " &8/ Stk.");
      }
      if (breakdown.enchantBonusUnit().signum() > 0) {
         this.send(player, "&b✦ Verzauberungs-Bonus: &e+" + economy.format(breakdown.enchantBonusUnit().doubleValue()) + " &8/ Stk.");
      }
      if (breakdown.crateInfo() != null) {
         SellPricingEngine.CrateInfo ci = breakdown.crateInfo();
         SellPricingEngine.CrateRarity rarity = ci.rarity();
         String bonusPart = breakdown.crateBonusUnit().signum() > 0
            ? " &8(&e+" + economy.format(breakdown.crateBonusUnit().doubleValue()) + "&8)"
            : "";
         this.send(
            player,
            "&d✦ Kisten-Herkunft: &f" + ci.displayName() + " &8(Tier " + ci.tier() + " • &e"
               + SellPricingEngine.formatChancePercent(ci.chancePercent()) + " " + rarity.colorCode + rarity.label + "&8)" + bonusPart
         );
      }
      if (breakdown.geldMetaBonusUnit().signum() > 0) {
         this.send(player, "&6✦ Geld-Meta (" + String.format(Locale.US, "%.2f", breakdown.geldMetaMultiplier()) + "x): &e+" + economy.format(breakdown.geldMetaBonusUnit().doubleValue()));
      }
      if (breakdown.globalBoosterBonusUnit().signum() > 0) {
         this.send(player, "&6✦ Globaler Sell-Booster (" + String.format(Locale.US, "%.2f", breakdown.globalSellMultiplier()) + "x): &e+" + economy.format(breakdown.globalBoosterBonusUnit().doubleValue()));
      }
      this.send(
         player,
         "&aGesamtwert: &e&l" + economy.format(stackTotal.doubleValue())
            + (amount > 1 ? " &8(&7" + economy.format(breakdown.finalUnitValue().doubleValue()) + " / Stk.&8)" : "")
      );
   }

   private void handleSellHand(Player player) {
      ItemStack hand = player.getInventory().getItemInMainHand();
      if (hand == null || hand.getType().isAir()) {
         this.sendPath(player, "messages.hand-empty", "&eDu hältst kein Item in deiner Haupthand.");
         return;
      }
      ItemStack clean = this.stripPreviewLore(hand.clone());
      if (this.isBlockedItem(clean)) {
         this.rejectUnsellableItem(player, clean);
         return;
      }
      EconomyService economy = this.plugin.getEconomyService();
      int places = this.decimalPlaces();
      SellPricingEngine.ItemPriceBreakdown breakdown = this.evaluateItemBreakdown(clean, places);
      BigDecimal total = this.computeStackTotalForBreakdown(clean, breakdown, places);
      if (total.signum() <= 0) {
         this.rejectUnsellableItem(player, clean);
         return;
      }
      if (!economy.deposit(player, total.doubleValue())) {
         this.sendPath(player, "messages.deposit-failed", "&cDer Betrag konnte nicht gutgeschrieben werden.");
         return;
      }
      int soldAmount = clean.getAmount();
      String itemLabel = this.friendlyItemName(clean);
      player.getInventory().setItemInMainHand(null);

      MarketFeature market = this.plugin.getMarketFeature();
      if (market != null && market.isEnabled() && breakdown.usedMarketPrice() && breakdown.crateInfo() == null
         && breakdown.enchantBonusUnit().signum() == 0 && this.isFullDurability(clean)) {
         market.recordExternalSales(Map.of(clean.getType(), soldAmount));
      }
      this.recordQuestSellProgress(player, total);

      player.playSound(player.getLocation(), "entity.experience_orb.pickup", 0.7f, 1.3f);
      String crateTag = breakdown.crateInfo() != null
         ? " &8(&d" + breakdown.crateInfo().displayName() + " • " + SellPricingEngine.formatChancePercent(breakdown.crateInfo().chancePercent()) + "&8)"
         : "";
      this.send(player, "&aVerkauft: &e" + soldAmount + "x &f" + itemLabel + crateTag + " &afür &e&l" + economy.format(total.doubleValue()) + "&a!");
   }

   private void handleSellAll(Player player) {
      EconomyService economy = this.plugin.getEconomyService();
      int places = this.decimalPlaces();
      List<Integer> slotsToSell = new ArrayList<>();
      Map<Material, Integer> marketCounts = new LinkedHashMap<>();
      BigDecimal total = BigDecimal.ZERO;
      int itemCount = 0;
      int skippedProtected = 0;

      MarketFeature market = this.plugin.getMarketFeature();
      boolean useMarket = market != null && market.isEnabled();

      for (int slot = 0; slot < 36; slot++) {
         ItemStack raw = player.getInventory().getItem(slot);
         if (raw == null || raw.getType().isAir()) {
            continue;
         }
         ItemStack clean = this.stripPreviewLore(raw.clone());
         if (!this.isSafeForAutoBulkSell(clean)) {
            skippedProtected++;
            continue;
         }
         Material mat = clean.getType();
         if (useMarket && market.hasOffer(mat)) {
            marketCounts.merge(mat, clean.getAmount(), Integer::sum);
            slotsToSell.add(slot);
            itemCount += clean.getAmount();
         } else {
            SellPricingEngine.ItemPriceBreakdown bd = this.evaluateItemBreakdown(clean, places);
            BigDecimal stackVal = this.computeStackTotalForBreakdown(clean, bd, places);
            if (stackVal.signum() > 0) {
               total = total.add(stackVal);
               slotsToSell.add(slot);
               itemCount += clean.getAmount();
            }
         }
      }

      if (useMarket) {
         for (Map.Entry<Material, Integer> entry : marketCounts.entrySet()) {
            BigDecimal mVal = this.safePrice(market.previewSellTotal(entry.getKey(), entry.getValue()));
            if (mVal.signum() > 0) {
               total = total.add(mVal);
            }
         }
      }

      total = total.setScale(places, RoundingMode.HALF_UP);
      if (slotsToSell.isEmpty() || total.signum() <= 0) {
         this.sendPath(
            player,
            "messages.all-empty",
            "&eKeine normalen verkaufbaren Items im Inventar gefunden &8(Ausrüstung, benannte & Kisten-Items sind geschützt)."
         );
         return;
      }
      if (!economy.deposit(player, total.doubleValue())) {
         this.sendPath(player, "messages.deposit-failed", "&cDer Betrag konnte nicht gutgeschrieben werden.");
         return;
      }
      for (int slot : slotsToSell) {
         player.getInventory().setItem(slot, null);
      }
      if (useMarket && !marketCounts.isEmpty()) {
         market.recordExternalSales(marketCounts);
      }
      this.recordQuestSellProgress(player, total);

      player.playSound(player.getLocation(), "entity.experience_orb.pickup", 0.8f, 1.25f);
      String skippedHint = skippedProtected > 0 ? " &8(" + skippedProtected + " geschützte Stacks behalten)" : "";
      this.send(player, "&aSchnellverkauf: &e" + itemCount + " Items &afür &e&l" + economy.format(total.doubleValue()) + " &averkauft!" + skippedHint);
   }

   private void openMenu(Player player) {
      SellFeature.SellMenuHolder holder = new SellFeature.SellMenuHolder(player.getUniqueId());
      Inventory inventory = Bukkit.createInventory(holder, MENU_SIZE, this.text("gui.title", "&8✦ &aItems verkaufen"));
      holder.inventory = inventory;
      Material fillerMaterial = this.material("gui.filler-material", Material.GRAY_STAINED_GLASS_PANE);
      ItemStack filler = this.named(new ItemStack(fillerMaterial), this.config.getString("gui.filler-name", " "));

      for (int slot = INPUT_SLOTS; slot < MENU_SIZE; slot++) {
         inventory.setItem(slot, filler);
      }

      inventory.setItem(
         QUICKFILL_SLOT,
         this.createButton(
            Material.HOPPER,
            "&e&lSchnell einlegen",
            List.of(
               "&7Legt alle normalen Rohstoffe & Drops",
               "&7aus deinem Inventar oben ein.",
               "&8(Werkzeuge, Rüstung, benannte &",
               "&8Kisten-Items bleiben sicher geschützt!)",
               "",
               "&eKlicken zum Einlegen"
            )
         )
      );

      inventory.setItem(
         RETURN_ALL_SLOT,
         this.createButton(
            Material.CHEST,
            "&6Alles zurücklegen",
            List.of("&7Gibt alle oben eingelegten Items", "&7sofort zurück ins Inventar.", "", "&eKlicken zum Zurücklegen")
         )
      );

      inventory.setItem(
         CLOSE_SLOT,
         this.configuredButton(
            "gui.close-material",
            Material.BARRIER,
            "gui.close-name",
            "&cAbbrechen",
            "gui.close-lore",
            List.of("&7Schließt ohne Verkauf und gibt Items zurück.")
         )
      );
      player.openInventory(inventory);
      this.refreshSellView(player, inventory);
   }

   @EventHandler
   public void onSellMenuClick(InventoryClickEvent event) {
      if (event.getView().getTopInventory().getHolder() instanceof SellFeature.SellMenuHolder holder) {
         if (!(event.getWhoClicked() instanceof Player player) || !holder.owner.equals(player.getUniqueId())) {
            event.setCancelled(true);
            return;
         }
         if (!this.isEnabled() || !this.hasFeaturePermission(player, PERMISSION)) {
            event.setCancelled(true);
            holder.cancelledByCloseButton = true;
            player.closeInventory();
            return;
         }
         if (event.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
            event.setCancelled(true);
            return;
         }
         int rawSlot = event.getRawSlot();
         if (rawSlot < 0) {
            event.setCancelled(true);
         } else if (rawSlot < INPUT_SLOTS) {
            ItemStack cursor = event.getCursor();
            if (cursor != null && !cursor.getType().isAir() && this.isBlockedItem(cursor)) {
               event.setCancelled(true);
               this.rejectUnsellableItem(player, cursor);
            } else if (event.getClick() == ClickType.NUMBER_KEY) {
               int hotbarButton = event.getHotbarButton();
               ItemStack hotbarItem = hotbarButton >= 0 ? player.getInventory().getItem(hotbarButton) : null;
               if (hotbarItem != null && !hotbarItem.getType().isAir() && this.isBlockedItem(hotbarItem)) {
                  event.setCancelled(true);
                  this.rejectUnsellableItem(player, hotbarItem);
               }
            } else if (event.getClick() == ClickType.SWAP_OFFHAND) {
               ItemStack offhand = player.getInventory().getItemInOffHand();
               if (offhand != null && !offhand.getType().isAir() && this.isBlockedItem(offhand)) {
                  event.setCancelled(true);
                  this.rejectUnsellableItem(player, offhand);
               }
            }
         } else if (rawSlot < MENU_SIZE) {
            event.setCancelled(true);
            if (rawSlot == SELL_SLOT) {
               this.sellDepositedItems(player, event.getView().getTopInventory(), false);
               this.scheduleRefresh(player, event.getView().getTopInventory());
            } else if (rawSlot == QUICKFILL_SLOT) {
               int moved = this.quickFillNormalItems(player, event.getView().getTopInventory());
               if (moved > 0) {
                  player.playSound(player.getLocation(), "entity.item.pickup", 0.6f, 1.3f);
                  this.send(player, "&a" + moved + " normale Items eingelegt. &7Prüfe den Wert und klicke auf &aVerkaufen&7.");
               } else {
                  player.playSound(player.getLocation(), "entity.villager.no", 0.5f, 1.2f);
                  this.send(player, "&eKeine weiteren normalen Items zum Einlegen gefunden.");
               }
               this.scheduleRefresh(player, event.getView().getTopInventory());
            } else if (rawSlot == RETURN_ALL_SLOT) {
               int returned = this.returnDepositedWithoutClosing(player, event.getView().getTopInventory());
               if (returned > 0) {
                  player.playSound(player.getLocation(), "ui.button.click", 0.6f, 1.1f);
               }
               this.scheduleRefresh(player, event.getView().getTopInventory());
            } else if (rawSlot == CLOSE_SLOT) {
               holder.cancelledByCloseButton = true;
               player.closeInventory();
            }
            return;
         } else if (event.isShiftClick()) {
            event.setCancelled(true);
            ItemStack clicked = event.getCurrentItem();
            if (clicked == null || clicked.getType().isAir()) {
               return;
            }
            if (this.isBlockedItem(clicked)) {
               this.rejectUnsellableItem(player, clicked);
               return;
            }
            ItemStack moving = this.stripPreviewLore(clicked.clone());
            int remaining = this.insertIntoInput(event.getView().getTopInventory(), moving);
            if (remaining == clicked.getAmount()) {
               this.sendPath(player, "messages.menu-full", "&eIn den Einlagefeldern ist kein Platz mehr.");
               return;
            }
            if (remaining <= 0) {
               event.setCurrentItem(null);
            } else {
               clicked.setAmount(remaining);
               event.setCurrentItem(clicked);
            }
         }
         this.scheduleRefresh(player, event.getView().getTopInventory());
      }
   }

   @EventHandler
   public void onSellMenuDrag(InventoryDragEvent event) {
      if (event.getView().getTopInventory().getHolder() instanceof SellFeature.SellMenuHolder holder) {
         if (!(event.getWhoClicked() instanceof Player player) || !holder.owner.equals(player.getUniqueId())) {
            event.setCancelled(true);
            return;
         }
         if (!this.isEnabled() || !this.hasFeaturePermission(player, PERMISSION)) {
            event.setCancelled(true);
            holder.cancelledByCloseButton = true;
            player.closeInventory();
            return;
         }
         for (int rawSlot : event.getRawSlots()) {
            if (rawSlot >= INPUT_SLOTS && rawSlot < MENU_SIZE) {
               event.setCancelled(true);
               return;
            }
            if (rawSlot >= 0
               && rawSlot < INPUT_SLOTS
               && event.getOldCursor() != null
               && !event.getOldCursor().getType().isAir()
               && this.isBlockedItem(event.getOldCursor())) {
               event.setCancelled(true);
               this.rejectUnsellableItem(player, event.getOldCursor());
               return;
            }
         }
         this.scheduleRefresh(player, event.getView().getTopInventory());
      }
   }

   @EventHandler
   public void onSellMenuClose(InventoryCloseEvent event) {
      if (event.getView().getTopInventory().getHolder() instanceof SellFeature.SellMenuHolder holder && event.getPlayer() instanceof Player player) {
         // Beim Schließen wird niemals automatisch verkauft – eingelegte Items werden einfach sicher zurückgegeben.
         holder.handled = true;
         this.returnDepositedItems(player, holder);
         this.stripPlayerInventoryPreview(player);
         if (this.plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               if (player.isOnline() && !(player.getOpenInventory().getTopInventory().getHolder() instanceof SellFeature.SellMenuHolder)) {
                  this.stripPlayerInventoryPreview(player);
               }
            });
         }
      }
   }

   @EventHandler
   public void onPlayerDropItem(PlayerDropItemEvent event) {
      ItemStack dropped = event.getItemDrop().getItemStack();
      if (dropped != null && !dropped.getType().isAir()) {
         event.getItemDrop().setItemStack(this.stripPreviewLore(dropped.clone()));
      }
   }

   @EventHandler
   public void onPlayerDeath(PlayerDeathEvent event) {
      List<ItemStack> drops = event.getDrops();
      for (int i = 0; i < drops.size(); i++) {
         ItemStack drop = drops.get(i);
         if (drop != null && !drop.getType().isAir()) {
            drops.set(i, this.stripPreviewLore(drop.clone()));
         }
      }
      this.stripPlayerInventoryPreview(event.getEntity());
   }

   @EventHandler
   public void onPlayerQuit(PlayerQuitEvent event) {
      this.stripPlayerInventoryPreview(event.getPlayer());
   }

   private int quickFillNormalItems(Player player, Inventory topInventory) {
      int movedItems = 0;
      for (int slot = 0; slot < 36; slot++) {
         ItemStack raw = player.getInventory().getItem(slot);
         if (raw == null || raw.getType().isAir()) {
            continue;
         }
         ItemStack clean = this.stripPreviewLore(raw.clone());
         if (!this.isSafeForAutoBulkSell(clean)) {
            continue;
         }
         int before = clean.getAmount();
         int remaining = this.insertIntoInput(topInventory, clean);
         int moved = before - remaining;
         if (moved > 0) {
            movedItems += moved;
            if (remaining <= 0) {
               player.getInventory().setItem(slot, null);
            } else {
               raw.setAmount(remaining);
               player.getInventory().setItem(slot, raw);
            }
         }
      }
      return movedItems;
   }

   private int returnDepositedWithoutClosing(Player player, Inventory inventory) {
      int returned = 0;
      for (int slot = 0; slot < INPUT_SLOTS; slot++) {
         ItemStack item = inventory.getItem(slot);
         if (item != null && !item.getType().isAir()) {
            returned += item.getAmount();
            inventory.setItem(slot, null);
            ItemStack clean = this.stripPreviewLore(item.clone());
            Map<Integer, ItemStack> leftovers = player.getInventory().addItem(clean);
            leftovers.values().forEach(leftover -> player.getWorld().dropItemNaturally(player.getLocation(), leftover));
         }
      }
      return returned;
   }

   private boolean sellDepositedItems(Player player, Inventory inventory, boolean silentIfEmpty) {
      if (this.isEnabled() && this.hasFeaturePermission(player, PERMISSION)) {
         EconomyService economy = this.plugin.getEconomyService();
         if (economy == null) {
            if (!silentIfEmpty) {
               this.sendPath(player, "messages.economy-unavailable", "&cDie Economy ist gerade nicht verfügbar.");
            }
            return false;
         }
         Set<Material> protectedMaterials = this.protectedMaterials();
         int decimalPlaces = this.decimalPlaces();
         SellFeature.SellEvaluation evaluation = this.evaluateDeposits(inventory, protectedMaterials, decimalPlaces);
         if (evaluation.sellItems().isEmpty() || evaluation.total().signum() <= 0) {
            if (!silentIfEmpty) {
               this.sendPath(player, "messages.nothing-to-sell", "&eLege zuerst verkaufbare Items in die oberen Felder.");
            }
            return false;
         }
         if (!economy.deposit(player, evaluation.total().doubleValue())) {
            this.sendPath(player, "messages.deposit-failed", "&cDer Betrag konnte nicht gutgeschrieben werden. Deine Items bleiben im Menü.");
            return false;
         }

         for (int slot : evaluation.sellItems().keySet()) {
            inventory.setItem(slot, null);
         }

         MarketFeature market = this.plugin.getMarketFeature();
         if (market != null && !evaluation.marketSoldCounts().isEmpty()) {
            market.recordExternalSales(evaluation.marketSoldCounts());
         }
         this.recordQuestSellProgress(player, evaluation.total());

         player.playSound(player.getLocation(), "entity.experience_orb.pickup", 0.8f, 1.3f);
         String baseMsg = this.config
            .getString("messages.sold", "&aDu hast &e%items% Items &afür &e%amount% &averkauft.")
            .replace("%items%", Integer.toString(evaluation.itemCount()))
            .replace("%amount%", economy.format(evaluation.total().doubleValue()));

         List<String> bonusNotes = new ArrayList<>();
         if (evaluation.crateBonusTotal().signum() > 0) {
            bonusNotes.add("&d+" + economy.format(evaluation.crateBonusTotal().doubleValue()) + " Crate");
         }
         if (evaluation.enchantBonusTotal().signum() > 0) {
            bonusNotes.add("&b+" + economy.format(evaluation.enchantBonusTotal().doubleValue()) + " Verzauberung");
         }
         if (!bonusNotes.isEmpty()) {
            baseMsg += " &8(" + String.join("&8, ", bonusNotes) + "&8)";
         }
         this.send(player, baseMsg);
         return true;
      } else {
         if (!silentIfEmpty) {
            this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Rechte.");
            player.closeInventory();
         }
         return false;
      }
   }

   private void recordQuestSellProgress(Player player, BigDecimal total) {
      QuestFeature quests = this.plugin.getQuestFeature();
      if (quests != null && total != null) {
         long earned = Math.round(total.doubleValue());
         if (earned > 0L) {
            quests.recordProgress(player, QuestEngine.QuestType.SELL_EARN, earned);
         }
      }
   }

   private int insertIntoInput(Inventory inventory, ItemStack moving) {
      ItemStack cleanMoving = this.stripPreviewLore(moving.clone());
      int remaining = cleanMoving.getAmount();

      for (int slot = 0; slot < INPUT_SLOTS && remaining > 0; slot++) {
         ItemStack existing = inventory.getItem(slot);
         if (existing != null && !existing.getType().isAir()) {
            ItemStack cleanExisting = this.stripPreviewLore(existing.clone());
            if (cleanExisting.isSimilar(cleanMoving)) {
               int limit = Math.min(existing.getMaxStackSize(), inventory.getMaxStackSize());
               int add = Math.min(remaining, Math.max(0, limit - existing.getAmount()));
               if (add > 0) {
                  existing.setAmount(existing.getAmount() + add);
                  inventory.setItem(slot, existing);
                  remaining -= add;
               }
            }
         }
      }

      for (int slot = 0; slot < INPUT_SLOTS && remaining > 0; slot++) {
         ItemStack existing = inventory.getItem(slot);
         if (existing == null || existing.getType().isAir()) {
            int add = Math.min(remaining, cleanMoving.getMaxStackSize());
            ItemStack stack = cleanMoving.clone();
            stack.setAmount(add);
            inventory.setItem(slot, stack);
            remaining -= add;
         }
      }

      return remaining;
   }

   private void returnDepositedItems(Player player, SellFeature.SellMenuHolder holder) {
      if (!holder.itemsReturned) {
         holder.itemsReturned = true;
         Inventory inventory = holder.inventory;
         if (inventory != null) {
            for (int slot = 0; slot < INPUT_SLOTS; slot++) {
               ItemStack item = inventory.getItem(slot);
               if (item != null && !item.getType().isAir()) {
                  inventory.setItem(slot, null);
                  ItemStack clean = this.stripPreviewLore(item.clone());
                  Map<Integer, ItemStack> leftovers = player.getInventory().addItem(clean);
                  leftovers.values().forEach(leftover -> player.getWorld().dropItemNaturally(player.getLocation(), leftover));
               }
            }
         }
      }
   }

   public void shutdownFeature() {
      for (Player player : Bukkit.getOnlinePlayers()) {
         if (player.getOpenInventory().getTopInventory().getHolder() instanceof SellFeature.SellMenuHolder holder) {
            holder.cancelledByCloseButton = true;
            holder.handled = true;
            this.returnDepositedItems(player, holder);
            player.closeInventory();
         }
         this.stripPlayerInventoryPreview(player);
      }
   }

   private void scheduleRefresh(Player player, Inventory topInventory) {
      Bukkit.getScheduler().runTask(this.plugin, () -> this.refreshSellView(player, topInventory));
   }

   public void refreshOpenMenus() {
      if (!this.isEnabled()) {
         return;
      }
      for (Player player : Bukkit.getOnlinePlayers()) {
         Inventory top = player.getOpenInventory().getTopInventory();
         if (top.getHolder() instanceof SellFeature.SellMenuHolder) {
            this.refreshSellView(player, top);
         }
      }
   }

   private void refreshSellView(Player player, Inventory topInventory) {
      if (!player.isOnline() || !(player.getOpenInventory().getTopInventory().getHolder() instanceof SellFeature.SellMenuHolder)) {
         return;
      }
      EconomyService economy = this.plugin.getEconomyService();
      if (economy == null) {
         return;
      }
      Set<Material> protectedMaterials = this.protectedMaterials();
      int decimalPlaces = this.decimalPlaces();

      for (int slot = 0; slot < INPUT_SLOTS; slot++) {
         ItemStack item = topInventory.getItem(slot);
         if (item != null && !item.getType().isAir()) {
            this.applyPreviewLore(item, economy, protectedMaterials, decimalPlaces);
            topInventory.setItem(slot, item);
         }
      }

      SellFeature.SellEvaluation evaluation = this.evaluateDeposits(topInventory, protectedMaterials, decimalPlaces);
      BigDecimal total = evaluation.total().setScale(decimalPlaces, RoundingMode.HALF_UP);
      int itemCount = evaluation.itemCount();

      for (int slot = 0; slot < 36; slot++) {
         ItemStack item = player.getInventory().getItem(slot);
         if (item != null && !item.getType().isAir()) {
            this.applyPreviewLore(item, economy, protectedMaterials, decimalPlaces);
            player.getInventory().setItem(slot, item);
         }
      }
      ItemStack offhand = player.getInventory().getItemInOffHand();
      if (offhand != null && !offhand.getType().isAir()) {
         this.applyPreviewLore(offhand, economy, protectedMaterials, decimalPlaces);
         player.getInventory().setItemInOffHand(offhand);
      }

      // Slot 45: Live Kontostand
      ItemStack balanceItem = new ItemStack(this.material("gui.balance-material", Material.GOLD_INGOT));
      ItemMeta balanceMeta = balanceItem.getItemMeta();
      if (balanceMeta != null) {
         balanceMeta.setDisplayName(this.text("gui.balance-name", "&6Kontostand"));
         List<String> balanceLore = new ArrayList<>();
         List<String> cfgLore = this.config.getStringList("gui.balance-lore");
         if (cfgLore.isEmpty()) {
            cfgLore = List.of("&7Guthaben: &e%balance%");
         }
         for (String line : cfgLore) {
            balanceLore.add(color(line.replace("%balance%", economy.format(economy.balance(player)))));
         }
         balanceLore.add(color("&7Befehle: &f/sell hand &8| &f/sell all &8| &f/sell preis"));
         balanceMeta.setLore(balanceLore);
         balanceItem.setItemMeta(balanceMeta);
      }
      topInventory.setItem(BALANCE_SLOT, balanceItem);

      // Slot 48: Live Wert-Aufschlüsselung (Basis/Markt + Verzauberung + Crate-Chance-Bonus + Booster)
      List<String> breakdownLore = new ArrayList<>();
      breakdownLore.add("&7Eingelegte Items: &f" + itemCount);
      breakdownLore.add("&7Basis- & Marktwert: &e" + economy.format(evaluation.baseAndMarketTotal().doubleValue()));
      if (evaluation.enchantBonusTotal().signum() > 0) {
         breakdownLore.add("&b✦ Verzauberungs-Bonus: &e+" + economy.format(evaluation.enchantBonusTotal().doubleValue()));
      }
      if (evaluation.crateBonusTotal().signum() > 0) {
         breakdownLore.add("&d✦ Kisten-Seltenheits-Bonus: &e+" + economy.format(evaluation.crateBonusTotal().doubleValue())
            + " &8(" + evaluation.crateItemCount() + " Crate-Items)");
      } else if (evaluation.crateItemCount() > 0) {
         breakdownLore.add("&d✦ Kisten-Items erkannt: &f" + evaluation.crateItemCount());
      }
      KristallShopFeature kshop = this.plugin.getKristallShopFeature();
      if (kshop != null && kshop.getActiveSellMultiplier() > 1.0) {
         breakdownLore.add("&6✦ Globaler Sell-Booster: &e" + kshop.formatBoosterPlaceholder(KristallShopEngine.BoosterType.GLOBAL_SELL));
      }
      breakdownLore.add("");
      breakdownLore.add("&aGesamtauszahlung: &e&l" + economy.format(total.doubleValue()));
      topInventory.setItem(SUMMARY_SLOT, this.createButton(Material.PAPER, "&b&lWert-Aufschlüsselung", breakdownLore));

      // Slot 49: Verkaufen-Button mit Top-Positionen
      ItemStack sellButton = this.configuredButton(
         "gui.sell-material",
         Material.EMERALD,
         "gui.sell-name",
         "&a&lItems verkaufen",
         "gui.sell-lore",
         List.of(
            "&7Verkauft alle Items aus den oberen Feldern.",
            "&7Du bleibst dabei direkt im Menü.",
            "&8(Schließen gibt Items ohne Verkauf zurück)",
            "&e▶ Klicken zum Verkaufen"
         )
      );
      ItemMeta meta = sellButton.getItemMeta();
      if (meta != null) {
         List<String> lore = meta.hasLore() && meta.getLore() != null ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
         lore.removeIf(line -> line != null && line.toLowerCase(Locale.ROOT).contains("schließen mit") && line.toLowerCase(Locale.ROOT).contains("esc"));
         lore.add("");
         lore.add(color("&7Aktueller Wert: &e&l" + economy.format(total.doubleValue()) + " &8(" + itemCount + " Items)"));
         if (evaluation.crateItemCount() > 0) {
            lore.add(color("&d✦ Kisten-Verbindung aktiv: &f" + evaluation.crateItemCount() + " Kisten-Item(s) fair bewertet"));
         }
         if (!evaluation.topLines().isEmpty()) {
            lore.add(color("&8Top-Positionen:"));
            int shown = 0;
            for (String topLine : evaluation.topLines()) {
               if (shown++ >= 4) {
                  break;
               }
               lore.add(color(" &8• " + topLine));
            }
         }
         if (kshop != null && kshop.getActiveSellMultiplier() > 1.0) {
            lore.add(color("&6&l✦ Globaler Sell-Booster aktiv: &e" + kshop.formatBoosterPlaceholder(KristallShopEngine.BoosterType.GLOBAL_SELL)));
         }
         meta.setLore(lore);
         sellButton.setItemMeta(meta);
      }
      topInventory.setItem(SELL_SLOT, sellButton);

      // Slot 47: Geld-Meta Anzeige
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta != null && geldMeta.isEnabled() && geldMeta.getActiveMeta() != null) {
         GeldMetaFeature.ActiveMeta active = geldMeta.getActiveMeta();
         MarketFeature market = this.plugin.getMarketFeature();
         double normalVal;
         double metaVal;
         if (market != null && market.isEnabled() && market.hasOffer(active.material())) {
            normalVal = market.previewBaseUnitSellPrice(active.material());
            metaVal = market.previewUnitSellPrice(active.material());
         } else {
            normalVal = this.previewBaseUnitPrice(active.material());
            metaVal = this.previewEffectiveUnitPrice(active.material());
         }
         topInventory.setItem(GELD_META_SLOT, geldMeta.buildMarketHubIcon(economy.format(normalVal), economy.format(metaVal)));
      }
   }

   private void applyPreviewLore(ItemStack item, EconomyService economy, Set<Material> protectedMaterials, int decimalPlaces) {
      if (item == null || item.getType().isAir()) {
         return;
      }
      this.stripPreviewLore(item);
      ItemMeta meta = item.getItemMeta();
      if (meta == null) {
         return;
      }
      boolean blocked = protectedMaterials.contains(item.getType()) || this.hasContainerContents(item) || this.isProtectedSpecialItem(item);
      SellPricingEngine.ItemPriceBreakdown breakdown = blocked ? null : this.evaluateItemBreakdown(item, decimalPlaces);
      BigDecimal unitValue = breakdown != null ? breakdown.finalUnitValue() : BigDecimal.ZERO;

      List<Component> lore = meta.hasLore() && meta.lore() != null ? new ArrayList<>(meta.lore()) : new ArrayList<>();
      int addedLines = 0;

      if (unitValue.signum() <= 0) {
         String rawLine = this.isProtectedSpecialItem(item)
            ? "&cGeschütztes Spezial-Item"
            : this.config.getString("gui.item-unsellable-lore", "&cNicht verkaufbar");
         lore.add(renderGuiLoreWithMaterial(rawLine, item.getType()));
         addedLines++;
      } else {
         String rawLine;
         if (item.getMaxStackSize() > 1) {
            rawLine = this.config.getString("gui.item-price-unit-lore", "&7Verkaufswert: &e%price% &8/ Stk.")
               .replace("%price%", economy.format(unitValue.doubleValue()));
            if (item.getAmount() > 1) {
               BigDecimal stackTotal = this.computeStackTotalForBreakdown(item, breakdown, decimalPlaces);
               rawLine += " &8(&a" + economy.format(stackTotal.doubleValue()) + "&8)";
            }
         } else {
            rawLine = this.config.getString("gui.item-price-lore", "&7Verkaufswert: &e%price%")
               .replace("%price%", economy.format(unitValue.doubleValue()));
         }
         lore.add(renderGuiLoreWithMaterial(rawLine, item.getType()));
         addedLines++;

         if (breakdown.crateInfo() != null && this.cachedCrateConfig.enabled()) {
            SellPricingEngine.CrateInfo ci = breakdown.crateInfo();
            SellPricingEngine.CrateRarity rarity = ci.rarity();
            String crateLine = "&d✦ Kisten-Wert &8(&f" + ci.displayName() + " &8• &e"
               + SellPricingEngine.formatChancePercent(ci.chancePercent()) + " " + rarity.colorCode + rarity.label + "&8)";
            lore.add(renderGuiLoreWithMaterial(crateLine, item.getType()));
            addedLines++;
         }

         if (breakdown.enchantBonusUnit().signum() > 0) {
            lore.add(renderGuiLoreWithMaterial("&b✦ Verzauberungs-Bonus: &e+" + economy.format(breakdown.enchantBonusUnit().doubleValue()), item.getType()));
            addedLines++;
         }

         GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
         if (geldMeta != null && geldMeta.isActiveForSell(item.getType())) {
            GeldMetaFeature.ActiveMeta active = geldMeta.getActiveMeta();
            if (active != null) {
               lore.add(renderGuiLoreWithMaterial("&6&l✦ GELD-META &a&l" + active.formattedMultiplier() + "x &8(&a+" + active.bonusPercent() + "%&8)", item.getType()));
               addedLines++;
            }
         }
      }

      meta.lore(lore);
      meta.getPersistentDataContainer().set(this.previewLinesKey, PersistentDataType.INTEGER, addedLines);
      item.setItemMeta(meta);
   }

   private ItemStack stripPreviewLore(ItemStack item) {
      if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
         return item;
      }
      ItemMeta meta = item.getItemMeta();
      if (meta == null) {
         return item;
      }
      boolean modified = false;
      if (meta instanceof BundleMeta bundleMeta && bundleMeta.hasItems()) {
         List<ItemStack> cleaned = new ArrayList<>();
         boolean bundleChanged = false;
         for (ItemStack nested : bundleMeta.getItems()) {
            ItemStack copy = nested.clone();
            if (copy.hasItemMeta() && copy.getItemMeta() != null
               && copy.getItemMeta().getPersistentDataContainer().has(this.previewLinesKey, PersistentDataType.INTEGER)) {
               this.stripPreviewLore(copy);
               bundleChanged = true;
            }
            cleaned.add(copy);
         }
         if (bundleChanged) {
            bundleMeta.setItems(cleaned);
            modified = true;
         }
      }
      Integer added = meta.getPersistentDataContainer().get(this.previewLinesKey, PersistentDataType.INTEGER);
      if (added != null && added > 0) {
         if (meta.hasLore() && meta.lore() != null) {
            List<Component> lore = new ArrayList<>(meta.lore());
            int removeCount = Math.min(added, lore.size());
            if (removeCount >= lore.size()) {
               meta.lore(null);
            } else {
               meta.lore(new ArrayList<>(lore.subList(0, lore.size() - removeCount)));
            }
         }
         meta.getPersistentDataContainer().remove(this.previewLinesKey);
         modified = true;
      }
      if (modified) {
         item.setItemMeta(meta);
      }
      return item;
   }

   private void stripPlayerInventoryPreview(Player player) {
      for (int slot = 0; slot < player.getInventory().getSize(); slot++) {
         ItemStack item = player.getInventory().getItem(slot);
         if (item != null && !item.getType().isAir()) {
            player.getInventory().setItem(slot, this.stripPreviewLore(item.clone()));
         }
      }
      ItemStack offhand = player.getInventory().getItemInOffHand();
      if (offhand != null && !offhand.getType().isAir()) {
         player.getInventory().setItemInOffHand(this.stripPreviewLore(offhand.clone()));
      }
      ItemStack cursor = player.getItemOnCursor();
      if (cursor != null && !cursor.getType().isAir()) {
         player.setItemOnCursor(this.stripPreviewLore(cursor.clone()));
      }
   }

   private boolean isFullDurability(ItemStack item) {
      if (item == null || item.getType().getMaxDurability() <= 0) {
         return true;
      }
      return !(item.getItemMeta() instanceof Damageable damageable) || damageable.getDamage() <= 0;
   }

   private double durabilityFraction(ItemStack item) {
      if (item == null || item.getType().getMaxDurability() <= 0) {
         return 1.0;
      }
      if (!(item.getItemMeta() instanceof Damageable damageable)) {
         return 1.0;
      }
      int max = item.getType().getMaxDurability();
      int remaining = Math.max(0, max - damageable.getDamage());
      return (double) remaining / (double) max;
   }

   private Map<String, Integer> extractEnchantments(ItemStack item) {
      if (item == null || !item.hasItemMeta()) {
         return Map.of();
      }
      ItemMeta meta = item.getItemMeta();
      if (meta == null) {
         return Map.of();
      }
      Map<String, Integer> out = new LinkedHashMap<>();
      if (meta.hasEnchants()) {
         for (Map.Entry<Enchantment, Integer> e : meta.getEnchants().entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
               out.put(e.getKey().getKey().getKey(), e.getValue());
            }
         }
      }
      if (meta instanceof EnchantmentStorageMeta storage && storage.hasStoredEnchants()) {
         for (Map.Entry<Enchantment, Integer> e : storage.getStoredEnchants().entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
               out.merge(e.getKey().getKey().getKey(), e.getValue(), Math::max);
            }
         }
      }
      return out;
   }

   private SellPricingEngine.CrateInfo extractCrateInfo(ItemStack item) {
      if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
         return null;
      }
      ItemMeta meta = item.getItemMeta();
      if (meta == null) {
         return null;
      }
      PersistentDataContainer pdc = meta.getPersistentDataContainer();
      String pdcId = pdc.get(this.crateIdKey, PersistentDataType.STRING);
      if (pdcId != null && !pdcId.isBlank()) {
         Integer pdcTier = pdc.get(this.crateTierKey, PersistentDataType.INTEGER);
         Double pdcChance = pdc.get(this.crateChanceKey, PersistentDataType.DOUBLE);
         Integer pdcStack = pdc.get(this.crateStackKey, PersistentDataType.INTEGER);
         return SellPricingEngine.fromPdc(pdcId, pdcTier, pdcChance, pdcStack);
      }

      // Fallback: Legacy Crate-Items (vor dem PDC-Update gezogen) anhand ihrer Herkunfts-Lore erkennen
      if (meta.hasLore() && meta.lore() != null) {
         List<String> lines = new ArrayList<>();
         for (Component comp : meta.lore()) {
            if (comp != null) {
               lines.add(PlainTextComponentSerializer.plainText().serialize(comp));
            }
         }
         return SellPricingEngine.parseCrateInfoFromLore(lines, item.getMaxStackSize(), this.cachedCrateConfig.legacyStackableDivisor());
      }
      return null;
   }

   private SellPricingEngine.ItemPriceBreakdown evaluateItemBreakdown(ItemStack item, int decimalPlaces) {
      if (item == null || item.getType().isAir()) {
         return SellPricingEngine.evaluateUnit(BigDecimal.ZERO, false, 1.0, Map.of(), false, this.cachedEnchantConfig, null, this.cachedCrateConfig, 1.0, 1.0, decimalPlaces);
      }
      MarketFeature market = this.plugin.getMarketFeature();
      boolean hasMarketOffer = market != null && market.isEnabled() && market.hasOffer(item.getType());

      SellPricingEngine.CrateInfo crateInfo = this.extractCrateInfo(item);
      Map<String, Integer> enchants = this.extractEnchantments(item);
      boolean isBook = item.getType() == Material.ENCHANTED_BOOK;
      double durability = this.durabilityFraction(item);

      BigDecimal rawBase;
      double metaMult = 1.0;
      double globalMult = 1.0;

      KristallShopFeature kshop = this.plugin.getKristallShopFeature();
      double activeGlobalSell = (kshop != null && kshop.getActiveSellMultiplier() > 1.0) ? kshop.getActiveSellMultiplier() : 1.0;
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      double activeMeta = (geldMeta != null && geldMeta.isActiveForSell(item.getType())) ? geldMeta.getSellMultiplierForSell(item.getType()) : 1.0;

      if (hasMarketOffer && crateInfo == null && enchants.isEmpty()) {
         // Reguläres Markt-Item: Markt liefert bereits den arbitrage-sicheren Live-Verkaufspreis inkl. Geld-Meta & Sell-Booster
         rawBase = this.safePrice(market.previewUnitSellPrice(item.getType()));
         return SellPricingEngine.evaluateUnit(
            rawBase,
            true,
            durability,
            Map.of(),
            false,
            this.cachedEnchantConfig,
            null,
            this.cachedCrateConfig,
            1.0,
            1.0,
            decimalPlaces
         );
      }

      if (hasMarketOffer) {
         rawBase = this.safePrice(market.previewBaseUnitSellPrice(item.getType()));
      } else {
         BigDecimal defaultPrice = this.safePrice(this.config.getDouble("default-price", 0.50));
         BigDecimal unitPrice = this.safePrice(this.config.getDouble("prices." + item.getType().name(), defaultPrice.doubleValue()));
         BigDecimal multiplier = this.safePrice(this.config.getDouble("price-multiplier", 1.0));
         rawBase = unitPrice.multiply(multiplier);
      }
      metaMult = activeMeta;
      globalMult = activeGlobalSell;

      return SellPricingEngine.evaluateUnit(
         rawBase,
         hasMarketOffer,
         durability,
         enchants,
         isBook,
         this.cachedEnchantConfig,
         crateInfo,
         this.cachedCrateConfig,
         metaMult,
         globalMult,
         decimalPlaces
      );
   }

   private BigDecimal computeStackTotalForBreakdown(ItemStack item, SellPricingEngine.ItemPriceBreakdown breakdown, int decimalPlaces) {
      if (item == null || breakdown == null || breakdown.finalUnitValue().signum() <= 0) {
         return BigDecimal.ZERO;
      }
      MarketFeature market = this.plugin.getMarketFeature();
      if (market != null && market.isEnabled() && breakdown.usedMarketPrice() && breakdown.crateInfo() == null
         && breakdown.enchantBonusUnit().signum() == 0 && this.isFullDurability(item)) {
         return this.safePrice(market.previewSellTotal(item.getType(), item.getAmount())).setScale(decimalPlaces, RoundingMode.HALF_UP);
      }
      return breakdown.finalUnitValue().multiply(BigDecimal.valueOf(item.getAmount())).setScale(decimalPlaces, RoundingMode.HALF_UP);
   }

   private SellFeature.SellEvaluation evaluateDeposits(Inventory inventory, Set<Material> protectedMaterials, int decimalPlaces) {
      MarketFeature market = this.plugin.getMarketFeature();
      boolean useMarket = market != null && market.isEnabled();
      EconomyService economy = this.plugin.getEconomyService();

      Map<Integer, ItemStack> sellItems = new LinkedHashMap<>();
      Map<Material, Integer> marketCounts = new LinkedHashMap<>();
      Map<Material, List<Map.Entry<Integer, ItemStack>>> marketSlotsByMaterial = new LinkedHashMap<>();
      List<Map.Entry<String, BigDecimal>> itemEntries = new ArrayList<>();

      BigDecimal total = BigDecimal.ZERO;
      BigDecimal baseAndMarketTotal = BigDecimal.ZERO;
      BigDecimal enchantBonusTotal = BigDecimal.ZERO;
      BigDecimal crateBonusTotal = BigDecimal.ZERO;
      int itemCount = 0;
      int crateItemCount = 0;

      for (int slot = 0; slot < INPUT_SLOTS; slot++) {
         ItemStack item = inventory.getItem(slot);
         if (item == null || item.getType().isAir() || protectedMaterials.contains(item.getType())
            || this.hasContainerContents(item) || this.isProtectedSpecialItem(item)) {
            continue;
         }
         Material material = item.getType();
         SellPricingEngine.CrateInfo crateInfo = this.extractCrateInfo(item);
         Map<String, Integer> enchants = this.extractEnchantments(item);

         if (useMarket && market.hasOffer(material) && crateInfo == null && enchants.isEmpty() && this.isFullDurability(item)) {
            marketCounts.merge(material, item.getAmount(), Integer::sum);
            marketSlotsByMaterial.computeIfAbsent(material, ignored -> new ArrayList<>()).add(Map.entry(slot, item));
         } else {
            SellPricingEngine.ItemPriceBreakdown bd = this.evaluateItemBreakdown(item, decimalPlaces);
            BigDecimal stackVal = bd.finalUnitValue().multiply(BigDecimal.valueOf(item.getAmount())).setScale(decimalPlaces, RoundingMode.HALF_UP);
            if (stackVal.signum() > 0) {
               sellItems.put(slot, item);
               total = total.add(stackVal);
               baseAndMarketTotal = baseAndMarketTotal.add(bd.baseUnitValue().multiply(BigDecimal.valueOf(item.getAmount())));
               enchantBonusTotal = enchantBonusTotal.add(bd.enchantBonusUnit().multiply(BigDecimal.valueOf(item.getAmount())));
               crateBonusTotal = crateBonusTotal.add(bd.crateBonusUnit().multiply(BigDecimal.valueOf(item.getAmount())));
               itemCount += item.getAmount();
               if (crateInfo != null) {
                  crateItemCount += item.getAmount();
               }
               String formattedVal = economy != null ? economy.format(stackVal.doubleValue()) : stackVal.toPlainString();
               String tag = crateInfo != null ? " &d[" + crateInfo.displayName() + " " + SellPricingEngine.formatChancePercent(crateInfo.chancePercent()) + "]" : "";
               itemEntries.add(Map.entry("&f" + item.getAmount() + "x " + this.friendlyItemName(item) + tag + " &8→ &e" + formattedVal, stackVal));
            }
         }
      }

      Map<Material, Integer> marketSoldCounts = new LinkedHashMap<>();
      if (useMarket) {
         for (Map.Entry<Material, Integer> entry : marketCounts.entrySet()) {
            Material material = entry.getKey();
            int qty = entry.getValue();
            BigDecimal marketValue = this.safePrice(market.previewSellTotal(material, qty)).setScale(decimalPlaces, RoundingMode.HALF_UP);
            if (marketValue.signum() > 0) {
               total = total.add(marketValue);
               baseAndMarketTotal = baseAndMarketTotal.add(marketValue);
               itemCount += qty;
               marketSoldCounts.put(material, qty);
               for (Map.Entry<Integer, ItemStack> slotEntry : marketSlotsByMaterial.getOrDefault(material, List.of())) {
                  sellItems.put(slotEntry.getKey(), slotEntry.getValue());
               }
               String formattedVal = economy != null ? economy.format(marketValue.doubleValue()) : marketValue.toPlainString();
               itemEntries.add(Map.entry("&f" + qty + "x " + this.prettyMaterialName(material) + " &8→ &e" + formattedVal, marketValue));
            }
         }
      }

      itemEntries.sort(Comparator.comparing(Map.Entry<String, BigDecimal>::getValue).reversed());
      List<String> topLines = itemEntries.stream().limit(5).map(Map.Entry::getKey).toList();

      return new SellFeature.SellEvaluation(
         sellItems,
         marketSoldCounts,
         total.setScale(decimalPlaces, RoundingMode.HALF_UP),
         baseAndMarketTotal.setScale(decimalPlaces, RoundingMode.HALF_UP),
         enchantBonusTotal.setScale(decimalPlaces, RoundingMode.HALF_UP),
         crateBonusTotal.setScale(decimalPlaces, RoundingMode.HALF_UP),
         itemCount,
         crateItemCount,
         topLines
      );
   }

   public double previewBaseUnitPrice(Material material) {
      if (!this.isEnabled() || material == null || material.isAir()) {
         return 0.0;
      }
      BigDecimal defaultPrice = this.safePrice(this.config.getDouble("default-price", 0.50));
      BigDecimal unitPrice = this.safePrice(this.config.getDouble("prices." + material.name(), defaultPrice.doubleValue()));
      if (unitPrice.signum() <= 0) {
         return 0.0;
      }
      BigDecimal multiplier = this.safePrice(this.config.getDouble("price-multiplier", 1.0));
      return unitPrice.multiply(multiplier).setScale(this.decimalPlaces(), RoundingMode.HALF_UP).doubleValue();
   }

   public double previewEffectiveUnitPrice(Material material) {
      double base = this.previewBaseUnitPrice(material);
      if (base <= 0.0) {
         return 0.0;
      }
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta != null && geldMeta.isActiveForSell(material)) {
         return GeldMetaFeature.applySellMeta(base, geldMeta.getSellMultiplierForSell(material), 0.0, GeldMetaFeature.ArbitrageProtection.BLOCK_BUY, this.decimalPlaces());
      }
      return base;
   }

   private BigDecimal unitValue(ItemStack item) {
      return this.evaluateItemBreakdown(item, this.decimalPlaces()).finalUnitValue();
   }

   private int decimalPlaces() {
      return Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));
   }

   private String friendlyItemName(ItemStack item) {
      if (item == null) {
         return "Item";
      }
      if (item.hasItemMeta()) {
         ItemMeta meta = item.getItemMeta();
         if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
            String plain = PlainTextComponentSerializer.plainText().serialize(meta.displayName()).trim();
            if (!plain.isEmpty()) {
               return plain;
            }
         }
      }
      return this.prettyMaterialName(item.getType());
   }

   private String prettyMaterialName(Material material) {
      if (material == null) {
         return "Item";
      }
      String[] parts = material.name().toLowerCase(Locale.ROOT).split("_");
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < parts.length; i++) {
         if (parts[i].isEmpty()) {
            continue;
         }
         if (sb.length() > 0) {
            sb.append(' ');
         }
         sb.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));
      }
      return sb.toString();
   }

   private Set<Material> protectedMaterials() {
      return this.cachedProtectedMaterials;
   }

   private boolean isProtected(Material material) {
      return this.protectedMaterials().contains(material);
   }

   private Material material(String path, Material fallback) {
      Material parsed = Material.matchMaterial(this.config.getString(path, fallback.name()));
      return parsed == null || !parsed.isItem() || parsed.isAir() ? fallback : parsed;
   }

   private ItemStack createButton(Material material, String name, List<String> lore) {
      ItemStack item = new ItemStack(material);
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(color(name));
         meta.setLore(lore.stream().map(FeatureModule::color).toList());
         item.setItemMeta(meta);
      }
      return item;
   }

   private ItemStack configuredButton(
      String materialPath, Material fallbackMaterial, String namePath, String fallbackName, String lorePath, List<String> fallbackLore
   ) {
      ItemStack item = new ItemStack(this.material(materialPath, fallbackMaterial));
      ItemMeta meta = item.getItemMeta();
      if (meta == null) {
         return item;
      }

      meta.setDisplayName(this.text(namePath, fallbackName));
      List<String> lore = this.config.getStringList(lorePath);
      if (lore.isEmpty()) {
         lore = fallbackLore;
      }

      meta.setLore(lore.stream().map(FeatureModule::color).toList());
      item.setItemMeta(meta);
      return item;
   }

   private ItemStack named(ItemStack item, String name) {
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(color(name));
         item.setItemMeta(meta);
      }
      return item;
   }

   private BigDecimal safePrice(double price) {
      return Double.isFinite(price) && !(price < 0.0) ? BigDecimal.valueOf(price) : BigDecimal.ZERO;
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled() || !this.hasFeaturePermission(sender, PERMISSION)) {
         return List.of();
      }
      if (args.length == 1) {
         List<String> options = new ArrayList<>(List.of("hand", "all", "preis"));
         if (this.hasFeaturePermission(sender, ADMIN_PERMISSION) || sender.isOp()) {
            options.add("reload");
         }
         String prefix = args[0].toLowerCase(Locale.ROOT);
         return options.stream().filter(s -> s.startsWith(prefix)).toList();
      }
      return List.of();
   }

   private record SellEvaluation(
      Map<Integer, ItemStack> sellItems,
      Map<Material, Integer> marketSoldCounts,
      BigDecimal total,
      BigDecimal baseAndMarketTotal,
      BigDecimal enchantBonusTotal,
      BigDecimal crateBonusTotal,
      int itemCount,
      int crateItemCount,
      List<String> topLines
   ) {
   }

   private static final class SellMenuHolder implements InventoryHolder {
      private final UUID owner;
      private Inventory inventory;
      private boolean itemsReturned;
      private boolean handled;
      private boolean cancelledByCloseButton;

      private SellMenuHolder(UUID owner) {
         this.owner = owner;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }
}
