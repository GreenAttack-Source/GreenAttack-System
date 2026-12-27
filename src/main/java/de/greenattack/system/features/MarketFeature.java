package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MenuType;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.view.AnvilView;
import org.bukkit.persistence.PersistentDataType;

public final class MarketFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   private static final int[] CATEGORY_HUB_SLOTS = {
      10, 12, 14, 16,
      28, 30, 32, 34,
      11, 13, 15, 29, 31, 33,
      20, 21, 22, 23, 24
   };
   private static final int[] PRODUCT_SLOTS = {
      10, 11, 12, 13, 14, 15, 16,
      19, 20, 21, 22, 23, 24, 25,
      28, 29, 30, 31, 32, 33, 34,
      37, 38, 39, 40, 41, 42, 43
   };
   private static final int CURRENT_CATEGORY_LAYOUT_VERSION = 5;
   private static final int MENU_SIZE = 54;
   private static final int PAGE_SIZE = PRODUCT_SLOTS.length;
   private static final int BACK_SLOT = 45;
   private static final int SEARCH_SLOT = 47;
   private static final int PREVIOUS_SLOT = 48;
   private static final int BALANCE_SLOT = 49;
   private static final int NEXT_SLOT = 50;
   private static final int MAIN_SELL_SLOT = 51;
   private static final int CATEGORY_SELL_SLOT = 53;
   private final File stockFile;
   private final SellFeature sellFeature;
   private final NamespacedKey searchDummyKey;
   private final Map<UUID, Inventory> searchAnvils = new ConcurrentHashMap<>();
   private volatile Map<Material, MarketFeature.Offer> offersByMaterial = Map.of();
   private YamlConfiguration stock;

   public MarketFeature(GreenAttackSystemPlugin plugin, SellFeature sellFeature) {
      super(plugin, "market");
      this.sellFeature = sellFeature;
      this.searchDummyKey = new NamespacedKey(plugin, "market_search_dummy");
      this.stockFile = this.featureFile("stock.yml");
      this.migrateCategoryLayout();
      this.brightenLegacySearchTitles();
      this.rebuildOfferCache();
      this.loadStock();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
   }

   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDer Markt ist derzeit geschlossen.");
         return true;
      }

      if (args.length > 0) {
         if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!this.isAdmin(sender)) {
               return true;
            }

            this.reloadFeature();
            this.sendPath(sender, "messages.reloaded", "&aDer Markt wurde neu geladen.");
            return true;
         } else if ((args.length == 1 || args.length == 2) && args[0].equalsIgnoreCase("reset")) {
            if (!this.isAdmin(sender)) {
               return true;
            }

            this.resetStock(sender, args.length == 2 ? args[1] : null);
            return true;
         } else {
            this.sendPath(sender, "messages.usage", "&7Verwendung: &f/markt &7oder &f/markt <reload|reset [Kategorie]>");
            return true;
         }
      } else if (sender instanceof Player player) {
         if (!this.hasUsePermission(player)) {
            return true;
         } else if (this.plugin.getEconomyService() == null) {
            this.sendPath(player, "messages.economy-unavailable", "&cDer Markt ist momentan nicht verfügbar.");
            return true;
         } else {
            this.openMainMenu(player);
            return true;
         }
      } else {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }
   }

   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled() || !this.hasFeaturePermission(sender, this.config.getString("permissions.admin", "system.market.admin"))) {
         return List.of();
      } else if (args.length == 1) {
         return List.of("reload", "reset").stream().filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
      } else if (args.length == 2 && args[0].equalsIgnoreCase("reset")) {
         String partial = args[1].toLowerCase(Locale.ROOT);
         return this.categories().stream().map(MarketFeature.Category::id).filter(id -> id.toLowerCase(Locale.ROOT).startsWith(partial)).toList();
      } else {
         return List.of();
      }
   }

   public void reloadFeature() {
      this.reload();
      this.migrateCategoryLayout();
      this.brightenLegacySearchTitles();
      this.rebuildOfferCache();
      this.loadStock();
   }

   public void refreshOpenMenus() {
      if (!this.isEnabled()) {
         return;
      }
      for (Player player : Bukkit.getOnlinePlayers()) {
         Inventory top = player.getOpenInventory().getTopInventory();
         if (top.getHolder() instanceof MarketFeature.MarketHolder holder) {
            if (holder.mainMenu) {
               this.openMainMenu(player);
            } else if (holder.searchQuery != null && !holder.searchQuery.isBlank()) {
               this.openSearchResults(player, holder.searchQuery, holder.page);
            } else {
               this.openCategory(player, holder.categoryId, holder.page);
            }
         }
      }
   }

   private void rebuildOfferCache() {
      Map<Material, MarketFeature.Offer> lookup = new HashMap<>();
      for (MarketFeature.Category category : this.categories()) {
         for (MarketFeature.Offer offer : category.offers()) {
            lookup.putIfAbsent(offer.material(), offer);
         }
      }
      this.offersByMaterial = Map.copyOf(lookup);
   }

   public boolean hasOffer(Material material) {
      return this.isEnabled() && material != null && this.offersByMaterial.containsKey(material);
   }

   public List<Material> availableMaterials() {
      List<Material> materials = new ArrayList<>();
      for (MarketFeature.Category category : this.categories()) {
         for (MarketFeature.Offer offer : category.offers()) {
            if (!materials.contains(offer.material())) {
               materials.add(offer.material());
            }
         }
      }
      return materials;
   }

   public double previewBaseUnitSellPrice(Material material) {
      if (!this.isEnabled() || material == null) {
         return 0.0;
      }
      MarketFeature.Offer offer = this.offersByMaterial.get(material);
      if (offer == null) {
         return 0.0;
      }
      return this.baseSellTotal(offer, this.getStock(offer), 1);
   }

   public double previewMarketUnitSellPrice(Material material) {
      if (!this.isEnabled() || material == null) {
         return 0.0;
      }
      MarketFeature.Offer offer = this.offersByMaterial.get(material);
      if (offer == null) {
         return 0.0;
      }
      return this.sellTotal(offer, this.getStock(offer), 1);
   }

   public double previewUnitSellPrice(Material material) {
      if (!this.isEnabled() || material == null) {
         return 0.0;
      }
      MarketFeature.Offer offer = this.offersByMaterial.get(material);
      if (offer == null) {
         return 0.0;
      }
      return this.sellTotalForContext(offer, this.getStock(offer), 1, true);
   }

   public double previewSellTotal(Material material, int amount) {
      if (!this.isEnabled() || material == null || amount <= 0) {
         return 0.0;
      }
      MarketFeature.Offer offer = this.offersByMaterial.get(material);
      if (offer == null) {
         return 0.0;
      }
      return this.sellTotalForContext(offer, this.getStock(offer), amount, true);
   }

   public void recordExternalSales(Map<Material, Integer> soldAmounts) {
      if (!this.isEnabled() || soldAmounts == null || soldAmounts.isEmpty()) {
         return;
      }
      boolean changed = false;
      for (Entry<Material, Integer> entry : soldAmounts.entrySet()) {
         Material material = entry.getKey();
         int amount = entry.getValue() == null ? 0 : entry.getValue();
         if (material == null || amount <= 0) {
            continue;
         }
         MarketFeature.Offer offer = this.offersByMaterial.get(material);
         if (offer == null) {
            continue;
         }
         long currentStock = this.getStock(offer);
         long updatedStock = currentStock > Long.MAX_VALUE - amount ? Long.MAX_VALUE : currentStock + amount;
         this.setStock(offer, updatedStock);
         changed = true;
      }
      if (changed) {
         this.saveStock();
      }
   }

   private void brightenLegacySearchTitles() {
      boolean changed = false;
      String searchTitle = this.config.getString("gui.search-results-title", "");
      if (searchTitle != null && (searchTitle.contains("&7Suche:") || searchTitle.contains("&fSuche:"))) {
         this.config.set("gui.search-results-title", "&2Markt &8» &eSuche: %query% &8(&e%page%&8/&e%pages%&8)");
         changed = true;
      }
      String catTitle = this.config.getString("gui.category-title", "");
      if (catTitle != null && (catTitle.equals("&2Markt &8» &7%category% &8(%page%/%pages%)")
         || catTitle.equals("&2Markt &8» &f%category% &8(&f%page%&7/&f%pages%&8)"))) {
         this.config.set("gui.category-title", "&2Markt &8» &e%category% &8(&e%page%&8/&e%pages%&8)");
         changed = true;
      }
      String anvilTitle = this.config.getString("gui.search-title", "");
      if (anvilTitle != null && (anvilTitle.equals("&2GreenAttack-Markt &8» &7Suche")
         || anvilTitle.equals("&2GreenAttack-Markt &8» &fSuche"))) {
         this.config.set("gui.search-title", "&2GreenAttack-Markt &8» &eSuche");
         changed = true;
      }
      if (changed) {
         this.save();
      }
   }

   private boolean isAdmin(CommandSender sender) {
      if (this.hasFeaturePermission(sender, this.config.getString("permissions.admin", "system.market.admin"))) {
         return true;
      }

      this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
      return false;
   }

   private boolean hasUsePermission(Player player) {
      if (this.hasFeaturePermission(player, this.config.getString("permissions.use", "system.market.use"))) {
         return true;
      }

      this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
      return false;
   }

   private List<MarketFeature.Category> categories() {
      ConfigurationSection section = this.config.getConfigurationSection("categories");
      if (section == null) {
         return List.of();
      }

      List<MarketFeature.Category> result = new ArrayList<>();

      for (String id : section.getKeys(false)) {
         ConfigurationSection category = section.getConfigurationSection(id);
         if (category != null && category.getBoolean("enabled", true)) {
            Material icon = Material.matchMaterial(category.getString("icon", "CHEST"));
            if (icon == null || !icon.isItem()) {
               icon = Material.CHEST;
            }

            ConfigurationSection itemSection = category.getConfigurationSection("items");
            List<MarketFeature.Offer> offers = new ArrayList<>();
            if (itemSection != null) {
               for (String materialName : itemSection.getKeys(false)) {
                  Material material = Material.matchMaterial(materialName);
                  ConfigurationSection itemConfig = itemSection.getConfigurationSection(materialName);
                  if (material != null && material.isItem() && !material.isAir() && itemConfig != null) {
                     double basePrice = itemConfig.getDouble("base-price", -1.0);
                     if (Double.isFinite(basePrice) && !(basePrice <= 0.0)) {
                        long initialStock = Math.max(0L, itemConfig.getLong("initial-stock", 1000L));
                        double sellRatio = itemConfig.getDouble("sell-ratio", this.config.getDouble("pricing.sell-ratio", 0.55));
                        sellRatio = Math.max(0.0, Math.min(1.0, sellRatio));
                        String displayName = itemConfig.getString("name", "&e" + titleCase(material.name()));
                        offers.add(new MarketFeature.Offer(id, material, basePrice, initialStock, sellRatio, displayName));
                     }
                  }
               }
            }

            if (!offers.isEmpty()) {
               result.add(
                  new MarketFeature.Category(id, category.getString("name", "&a" + titleCase(id)), icon, category.getInt("order", result.size()), offers)
               );
            }
         }
      }

      result.sort(Comparator.comparingInt(MarketFeature.Category::order));
      return result;
   }

   private void openMainMenu(Player player) {
      List<MarketFeature.Category> available = this.categories();
      if (available.isEmpty()) {
         this.sendPath(player, "messages.no-categories", "&cDer Markt hat derzeit keine Kategorien.");
         return;
      }

      MarketFeature.MarketHolder holder = new MarketFeature.MarketHolder(true, "", 0, 1, "");
      String title = this.config.getString("gui.main-title", "&2Markt &8» &eKategorien");
      Inventory inventory = Bukkit.createInventory(holder, MENU_SIZE, color(title));
      holder.inventory = inventory;
      this.fill(inventory);

      for (Entry<Integer, MarketFeature.Category> entry : this.categoryHubSlots(available).entrySet()) {
         holder.categoriesBySlot.put(entry.getKey(), entry.getValue());
         inventory.setItem(entry.getKey(), this.categoryIcon(entry.getValue()));
      }

      inventory.setItem(
         SEARCH_SLOT,
         this.named(
            Material.OAK_SIGN,
            this.config.getString("gui.search-name", "&eItems suchen"),
            List.of(this.config.getString("gui.search-lore", "&7Klicke, um den Suchtext einzugeben."))
         )
      );
      inventory.setItem(BALANCE_SLOT, this.balanceIcon(player));
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta != null && geldMeta.shouldShowInMarketHub()) {
         GeldMetaFeature.ActiveMeta active = geldMeta.getActiveMeta();
         String normalStr = "-";
         String metaStr = "-";
         if (active != null) {
            if (this.hasOffer(active.material())) {
               normalStr = this.formatMoney(this.previewBaseUnitSellPrice(active.material()));
               metaStr = this.formatMoney(this.previewMarketUnitSellPrice(active.material()));
            } else if (this.sellFeature != null && this.sellFeature.isEnabled()) {
               normalStr = this.formatMoney(this.sellFeature.previewBaseUnitPrice(active.material()));
               metaStr = this.formatMoney(this.sellFeature.previewEffectiveUnitPrice(active.material()));
            }
         }
         inventory.setItem(geldMeta.getMarketHubSlot(), geldMeta.buildMarketHubIcon(normalStr, metaStr));
      }
      if (this.sellFeature != null && this.sellFeature.isEnabled()) {
         inventory.setItem(
            MAIN_SELL_SLOT,
            this.named(
               Material.BELL,
               this.config.getString("gui.sell-name", "&eZum Verkauf"),
               List.of(this.config.getString("gui.sell-lore", "&7Öffnet das Verkaufsmenü."))
            )
         );
      }

      player.openInventory(inventory);
   }

   public static int[] categoryHubSlots() {
      return CATEGORY_HUB_SLOTS.clone();
   }

   public static int[] productGridSlots() {
      return PRODUCT_SLOTS.clone();
   }

   private Map<Integer, MarketFeature.Category> categoryHubSlots(List<MarketFeature.Category> categories) {
      Map<Integer, MarketFeature.Category> slots = new LinkedHashMap<>();

      for (int index = 0; index < Math.min(CATEGORY_HUB_SLOTS.length, categories.size()); index++) {
         slots.put(CATEGORY_HUB_SLOTS[index], categories.get(index));
      }

      return slots;
   }

   private ItemStack categoryIcon(MarketFeature.Category category) {
      List<String> lore = new ArrayList<>();
      lore.add("&7Angebote: &e" + category.offers().size());
      lore.add("");
      lore.add(this.config.getString("gui.category-click", "&eKlicke, um diese Kategorie zu öffnen."));
      return this.named(category.icon(), category.name(), lore);
   }

   private void openCategory(Player player, String categoryId, int page) {
      this.openCategory(player, categoryId, page, "");
   }

   private void openCategory(Player player, String categoryId, int page, String searchQuery) {
      boolean isSearch = searchQuery != null && !searchQuery.isBlank();
      MarketFeature.Category category = isSearch
         ? null
         : this.categories().stream().filter(value -> value.id().equalsIgnoreCase(categoryId)).findFirst().orElse(null);
      if (!isSearch && category == null) {
         this.openMainMenu(player);
         return;
      }

      List<MarketFeature.Offer> visibleOffers = isSearch ? this.allSearchOffers(searchQuery) : category.offers();
      int pages = Math.max(1, (visibleOffers.size() + PAGE_SIZE - 1) / PAGE_SIZE);
      int safePage = Math.max(0, Math.min(page, pages - 1));
      MarketFeature.MarketHolder holder = new MarketFeature.MarketHolder(false, category == null ? "" : category.id(), safePage, pages, searchQuery);
      String title = isSearch
         ? this.config.getString("gui.search-results-title", "&2Markt &8» &eSuche: %query% &8(&e%page%&8/&e%pages%&8)")
         : this.config.getString("gui.category-title", "&2Markt &8» &e%category% &8(&e%page%&8/&e%pages%&8)");
      title = title.replace("%category%", category == null ? "" : category.name())
         .replace("%query%", searchQuery == null ? "" : searchQuery)
         .replace("%page%", Integer.toString(safePage + 1))
         .replace("%pages%", Integer.toString(pages));
      Inventory inventory = Bukkit.createInventory(holder, MENU_SIZE, color(title));
      holder.inventory = inventory;
      this.fillBorderFrame(inventory);

      int start = safePage * PAGE_SIZE;
      for (int index = 0; index < PAGE_SIZE && start + index < visibleOffers.size(); index++) {
         int slot = PRODUCT_SLOTS[index];
         MarketFeature.Offer offer = visibleOffers.get(start + index);
         holder.offersBySlot.put(slot, offer);
         inventory.setItem(slot, this.offerIcon(offer));
      }

      inventory.setItem(
         BACK_SLOT,
         this.named(
            Material.DARK_OAK_DOOR,
            this.config.getString("gui.back-name", "&c← Zurück"),
            List.of(this.config.getString("gui.back-lore", "&7Zurück zur Kategorie-Übersicht."))
         )
      );
      inventory.setItem(
         SEARCH_SLOT,
         this.named(
            Material.OAK_SIGN,
            this.config.getString("gui.search-name", "&eItems suchen"),
            List.of(this.config.getString("gui.search-lore", "&7Klicke, um den Suchtext einzugeben."))
         )
      );
      inventory.setItem(BALANCE_SLOT, this.balanceIcon(player));
      if (safePage > 0) {
         inventory.setItem(PREVIOUS_SLOT, this.named(Material.ARROW, this.config.getString("gui.previous-name", "&e← Vorherige Seite"), List.of()));
      }
      if (safePage + 1 < pages) {
         inventory.setItem(NEXT_SLOT, this.named(Material.ARROW, this.config.getString("gui.next-name", "&eNächste Seite →"), List.of()));
      }
      if (this.sellFeature != null && this.sellFeature.isEnabled()) {
         inventory.setItem(
            CATEGORY_SELL_SLOT,
            this.named(
               Material.BELL,
               this.config.getString("gui.sell-name", "&eZum Verkauf"),
               List.of(this.config.getString("gui.sell-lore", "&7Öffnet das Verkaufsmenü."))
            )
         );
      }

      player.openInventory(inventory);
   }

   private int productSlot(int index) {
      return index / 7 * 9 + 1 + index % 7;
   }

   private List<MarketFeature.Offer> offersFor(MarketFeature.Category category, String searchQuery) {
      return searchQuery != null && !searchQuery.isBlank() ? this.allSearchOffers(searchQuery) : category.offers();
   }

   private List<MarketFeature.Offer> allSearchOffers(String searchQuery) {
      if (searchQuery != null && !searchQuery.isBlank()) {
         String query = searchQuery.toLowerCase(Locale.ROOT);
         GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
         return this.categories()
            .stream()
            .flatMap(category -> category.offers().stream())
            .filter(
               offer -> offer.material().name().toLowerCase(Locale.ROOT).contains(query)
                  || plainName(offer.material()).toLowerCase(Locale.ROOT).contains(query)
                  || stripColors(offer.displayName()).toLowerCase(Locale.ROOT).contains(query)
                  || (geldMeta != null && geldMeta.resolveDisplayName(offer.material()).toLowerCase(Locale.ROOT).contains(query))
                  || this.valueName(offer.categoryId()).toLowerCase(Locale.ROOT).contains(query)
            )
            .toList();
      } else {
         return List.of();
      }
   }

   private String valueName(String categoryId) {
      return this.categories()
         .stream()
         .filter(category -> category.id().equalsIgnoreCase(categoryId))
         .map(category -> stripColors(category.name()))
         .findFirst()
         .orElse(categoryId);
   }

   private static String stripColors(String value) {
      return value == null ? "" : value.replaceAll("(?i)&[0-9A-FK-ORX]", "").replaceAll("(?i)§[0-9A-FK-ORX]", "");
   }

   private ItemStack offerIcon(MarketFeature.Offer offer) {
      long currentStock = this.getStock(offer);
      double buyPrice = this.unitBuyPrice(offer, currentStock);
      double sellPrice = this.sellTotal(offer, currentStock, 1);
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      boolean metaActive = geldMeta != null && geldMeta.isActiveForMarket(offer.material());
      boolean buyBlocked = geldMeta != null && geldMeta.isBuyBlockedInMarket(offer.material());
      List<String> lore = this.config.getStringList("gui.offer-lore");
      if (lore.isEmpty()) {
         lore = List.of(
            "&7Kaufpreis: &a%buy% &7pro Stück",
            "&7Verkaufspreis: &c%sell% &7pro Stück",
            "&7Marktbestand: &e%stock%",
            "",
            "&aLinksklick: 1 kaufen",
            "&aShift + Linksklick: Stack kaufen",
            "&cRechtsklick: 1 verkaufen",
            "&cShift + Rechtsklick: alle verkaufen"
         );
      }

      List<Component> formattedLore = new ArrayList<>();
      if (metaActive) {
         GeldMetaFeature.ActiveMeta active = geldMeta.getActiveMeta();
         if (active != null) {
            formattedLore.add(renderGuiLoreWithMaterial("&6&l✦ GELD-META AKTIV! &8(&a&l" + active.formattedMultiplier() + "x &7/ &a+" + active.bonusPercent() + "%&8)", offer.material()));
            formattedLore.add(renderGuiLoreWithMaterial("&7Restzeit: &f" + GeldMetaFeature.formatDuration(active.remainingSeconds(System.currentTimeMillis())), offer.material()));
            formattedLore.add(Component.empty());
         }
      }
      for (String line : lore) {
         if (buyBlocked && line.contains("%buy%")) {
            formattedLore.add(renderGuiLoreWithMaterial("&7Kaufpreis: &8Pausiert (Geld-Meta)", offer.material()));
            continue;
         }
         String substituted = line
            .replace("%buy%", this.formatMoney(buyPrice))
            .replace("%sell%", this.formatMoney(sellPrice))
            .replace("%stock%", Long.toString(currentStock));
         formattedLore.add(renderGuiLoreWithMaterial(substituted, offer.material()));
      }
      ItemStack icon = new ItemStack(offer.material());
      ItemMeta meta = icon.getItemMeta();
      if (meta != null) {
         meta.displayName(translatableMaterial(offer.material()).color(NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false));
         meta.lore(formattedLore);
         if (metaActive) {
            meta.addEnchant(Enchantment.UNBREAKING, 1, true);
            meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
         }
         icon.setItemMeta(meta);
      }
      return icon;
   }

   private ItemStack balanceIcon(Player player) {
      EconomyService economy = this.plugin.getEconomyService();
      double balance = economy == null ? 0.0 : economy.balance(player);
      return this.named(
         Material.EMERALD,
         this.config.getString("gui.balance-name", "&aDein Kontostand"),
         List.of(this.config.getString("gui.balance-lore", "&7Guthaben: &e%balance%").replace("%balance%", this.formatMoney(balance)))
      );
   }

   private void fill(Inventory inventory) {
      ItemStack filler = this.named(Material.GRAY_STAINED_GLASS_PANE, "&7 ", List.of());

      for (int slot = 0; slot < inventory.getSize(); slot++) {
         inventory.setItem(slot, filler.clone());
      }
   }

   private void fillBorderFrame(Inventory inventory) {
      ItemStack filler = this.named(Material.GRAY_STAINED_GLASS_PANE, "&7 ", List.of());

      for (int slot = 0; slot < inventory.getSize(); slot++) {
         int row = slot / 9;
         int col = slot % 9;
         if (row == 0 || row == 5 || col == 0 || col == 8) {
            inventory.setItem(slot, filler.clone());
         }
      }
   }

   private ItemStack named(Material material, String name, List<String> lore) {
      ItemStack item = new ItemStack(material);
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(color(name));
         meta.setLore(lore.stream().map(FeatureModule::color).toList());
         item.setItemMeta(meta);
      }

      return item;
   }

   private ItemStack markSearchDummy(ItemStack item) {
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.getPersistentDataContainer().set(this.searchDummyKey, PersistentDataType.BYTE, (byte) 1);
         item.setItemMeta(meta);
      }
      return item;
   }

   private boolean isSearchDummy(ItemStack item) {
      return item != null
         && !item.getType().isAir()
         && item.hasItemMeta()
         && item.getItemMeta().getPersistentDataContainer().has(this.searchDummyKey, PersistentDataType.BYTE);
   }

   private void clearAnvilSafely(Inventory anvil, Player player) {
      if (anvil != null) {
         for (int i = 0; i < anvil.getSize(); i++) {
            anvil.setItem(i, null);
         }
      }
      if (player != null) {
         this.purgeDummyItems(player);
         if (this.plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               if (player.isOnline()) {
                  this.purgeDummyItems(player);
               }
            });
         }
      }
   }

   private void purgeDummyItems(Player player) {
      if (this.isSearchDummy(player.getItemOnCursor())) {
         player.setItemOnCursor(null);
      }
      PlayerInventory inv = player.getInventory();
      for (int i = 0; i < inv.getSize(); i++) {
         if (this.isSearchDummy(inv.getItem(i))) {
            inv.setItem(i, null);
         }
      }
      if (this.isSearchDummy(inv.getItemInOffHand())) {
         inv.setItemInOffHand(null);
      }
   }

   private void openSearchMenu(Player player) {
      String title = color(this.config.getString("gui.search-title", "&2GreenAttack-Markt &8» &eSuche"));
      AnvilView view = MenuType.ANVIL.builder()
         .title(LegacyComponentSerializer.legacySection().deserialize(title))
         .checkReachable(false)
         .build(player);
      ItemStack dummy = this.markSearchDummy(
         this.named(Material.PAPER, this.config.getString("gui.search-placeholder", "&7Suchbegriff eingeben"), List.of())
      );
      view.setItem(0, dummy);
      view.setRepairCost(0);
      this.searchAnvils.put(player.getUniqueId(), view.getTopInventory());
      player.openInventory(view);
   }

   @EventHandler
   public void onSearchAnvilPrepare(PrepareAnvilEvent event) {
      if (!(event.getView().getPlayer() instanceof Player player)) {
         return;
      }
      Inventory tracked = this.searchAnvils.get(player.getUniqueId());
      if (tracked != null && event.getView().getTopInventory() == tracked) {
         AnvilView view = event.getView();
         String query = view.getRenameText();
         if (query != null && !query.isBlank()) {
            ItemStack result = new ItemStack(Material.PAPER);
            ItemMeta meta = result.getItemMeta();
            if (meta != null) {
               meta.setDisplayName(color(this.config.getString("gui.search-result-name", "&aSuche: &f%query%").replace("%query%", query)));
               result.setItemMeta(meta);
            }

            event.setResult(this.markSearchDummy(result));
            view.setRepairCost(0);
         } else {
            event.setResult(null);
         }
      }
   }

   @EventHandler
   public void onSearchClose(InventoryCloseEvent event) {
      if (event.getPlayer() instanceof Player player) {
         Inventory tracked = this.searchAnvils.get(player.getUniqueId());
         if (tracked != null && event.getView().getTopInventory() == tracked) {
            this.searchAnvils.remove(player.getUniqueId(), tracked);
            this.clearAnvilSafely(tracked, player);
         }
      }
   }

   @EventHandler
   public void onSearchDummyDrop(PlayerDropItemEvent event) {
      if (this.isSearchDummy(event.getItemDrop().getItemStack())) {
         event.getItemDrop().remove();
         event.setCancelled(true);
      }
   }

   @EventHandler
   public void onMarketQuit(PlayerQuitEvent event) {
      Inventory tracked = this.searchAnvils.remove(event.getPlayer().getUniqueId());
      if (tracked != null) {
         this.clearAnvilSafely(tracked, event.getPlayer());
      }
   }

   @EventHandler
   public void onMarketClick(InventoryClickEvent event) {
      Inventory top = event.getView().getTopInventory();
      if (event.getWhoClicked() instanceof Player searchPlayer && top == this.searchAnvils.get(searchPlayer.getUniqueId())) {
         event.setCancelled(true);
         if (!this.isEnabled() || !this.hasUsePermission(searchPlayer)) {
            this.searchAnvils.remove(searchPlayer.getUniqueId());
            this.clearAnvilSafely(top, searchPlayer);
            searchPlayer.closeInventory();
            return;
         }
         if (event.getClickedInventory() == top && event.getRawSlot() == 2 && event.getView() instanceof AnvilView view) {
            String query = view.getRenameText() == null ? "" : view.getRenameText().trim();
            String placeholder = stripColors(this.config.getString("gui.search-placeholder", "Suchbegriff eingeben"));
            this.searchAnvils.remove(searchPlayer.getUniqueId());
            this.clearAnvilSafely(top, searchPlayer);
            if (!query.isBlank() && !query.equalsIgnoreCase(placeholder)) {
               this.openSearchResults(searchPlayer, query, 0);
            } else {
               this.openMainMenu(searchPlayer);
            }
         }
      } else if (top.getHolder() instanceof MarketFeature.MarketHolder holder) {
         event.setCancelled(true);
         if (!this.isEnabled()) {
            if (event.getWhoClicked() instanceof Player player) {
               this.sendPath(player, "messages.disabled", "&cDer Markt ist derzeit geschlossen.");
               player.closeInventory();
            }
         } else if (event.getWhoClicked() instanceof Player player && event.getClickedInventory() == top) {
            if (!this.hasUsePermission(player)) {
               player.closeInventory();
            } else {
               int slot = event.getRawSlot();
               if (holder.mainMenu) {
                  if (slot == SEARCH_SLOT) {
                     this.openSearchMenu(player);
                  } else if (slot == MAIN_SELL_SLOT) {
                     if (this.sellFeature != null && this.sellFeature.isEnabled()) {
                        this.sellFeature.openFromMarket(player);
                     } else {
                        this.sendPath(player, "messages.sell-unavailable", "&cDas Verkaufsmenü ist derzeit nicht verfügbar.");
                     }
                  } else {
                     GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
                     if (geldMeta != null && geldMeta.shouldShowInMarketHub() && slot == geldMeta.getMarketHubSlot()) {
                        GeldMetaFeature.ActiveMeta active = geldMeta.getActiveMeta();
                        if (active != null) {
                           MarketFeature.Offer metaOffer = this.offersByMaterial.get(active.material());
                           if (metaOffer != null) {
                              this.openCategory(player, metaOffer.categoryId(), 0);
                              return;
                           }
                        }
                     }
                     MarketFeature.Category selectedCategory = holder.categoriesBySlot.get(slot);
                     if (selectedCategory != null) {
                        this.openCategory(player, selectedCategory.id(), 0);
                     }
                  }
               } else if (slot == BACK_SLOT) {
                  this.openMainMenu(player);
               } else if (slot == CATEGORY_SELL_SLOT) {
                  if (this.sellFeature != null && this.sellFeature.isEnabled()) {
                     this.sellFeature.openFromMarket(player);
                  } else {
                     this.sendPath(player, "messages.sell-unavailable", "&cDas Verkaufsmenü ist derzeit nicht verfügbar.");
                  }
               } else if (slot == SEARCH_SLOT) {
                  this.openSearchMenu(player);
               } else if (slot == PREVIOUS_SLOT && holder.page > 0) {
                  if (holder.searchQuery.isBlank()) {
                     this.openCategory(player, holder.categoryId, holder.page - 1);
                  } else {
                     this.openSearchResults(player, holder.searchQuery, holder.page - 1);
                  }
               } else if (slot == NEXT_SLOT && holder.page + 1 < holder.totalPages) {
                  if (holder.searchQuery.isBlank()) {
                     this.openCategory(player, holder.categoryId, holder.page + 1);
                  } else {
                     this.openSearchResults(player, holder.searchQuery, holder.page + 1);
                  }
               } else if (holder.offersBySlot.containsKey(slot)) {
                  MarketFeature.Offer offer = holder.offersBySlot.get(slot);
                  if (offer != null) {
                     int requested = event.isShiftClick() ? (event.isLeftClick() ? offer.material().getMaxStackSize() : Integer.MAX_VALUE) : 1;
                     if (event.isLeftClick()) {
                        this.buy(player, offer, requested);
                     } else if (event.isRightClick()) {
                        this.sell(player, offer, requested);
                     }

                     if (holder.searchQuery.isBlank()) {
                        this.openCategory(player, holder.categoryId, holder.page);
                     } else {
                        this.openSearchResults(player, holder.searchQuery, holder.page);
                     }
                  }
               }
            }
         }
      }
   }

   private void openSearchResults(Player player, String query, int page) {
      this.openCategory(player, "", page, query);
   }

   private boolean isProductSlot(int slot) {
      int row = slot / 9;
      int column = slot % 9;
      return row < 5 && column >= 1 && column <= 7;
   }

   private int productIndex(int slot) {
      return slot / 9 * 7 + slot % 9 - 1;
   }

   @EventHandler
   public void onMarketDrag(InventoryDragEvent event) {
      Inventory top = event.getView().getTopInventory();
      if (top.getHolder() instanceof MarketFeature.MarketHolder) {
         event.setCancelled(true);
         return;
      }
      if (event.getWhoClicked() instanceof Player player && top == this.searchAnvils.get(player.getUniqueId())) {
         event.setCancelled(true);
      }
   }

   private void buy(Player player, MarketFeature.Offer offer, int requested) {
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta != null && geldMeta.isBuyBlockedInMarket(offer.material())) {
         this.sendWithMaterial(player, geldMeta.getBuyBlockedTemplate(), offer.material());
         return;
      }
      EconomyService economy = this.plugin.getEconomyService();
      if (economy == null) {
         this.sendPath(player, "messages.economy-unavailable", "&cDer Markt ist momentan nicht verfügbar.");
      } else {
         long currentStock = this.getStock(offer);
         if (currentStock <= 0L) {
            this.sendWithMaterial(player, this.config.getString("messages.out-of-stock", "&c%item% ist momentan ausverkauft."), offer.material());
         } else {
            int capacity = this.inventoryCapacity(player.getInventory(), offer.material());
            int amount = (int)Math.min(Math.min(requested, currentStock), capacity);
            if (amount <= 0) {
               this.sendPath(player, "messages.inventory-full", "&cIn deinem Inventar ist kein Platz für dieses Item.");
            } else {
               double total = this.buyTotal(offer, currentStock, amount);
               if (!economy.has(player, total)) {
                  this.send(
                     player,
                     this.text("messages.not-enough-money", "&cDafür reicht dein Guthaben nicht. Preis: &e%price%").replace("%price%", this.formatMoney(total))
                  );
               } else if (!economy.withdraw(player, total)) {
                  this.sendPath(player, "messages.transaction-failed", "&cDer Handel ist fehlgeschlagen. Bitte versuche es erneut.");
               } else {
                  int delivered = this.addItemsToInventory(player.getInventory(), offer.material(), amount);
                  double paid = delivered <= 0 ? 0.0 : this.buyTotal(offer, currentStock, delivered);
                  if (delivered < amount) {
                     double refund = this.roundMoney(Math.max(0.0, total - paid));
                     if (refund > 0.0 && !economy.deposit(player, refund)) {
                        this.plugin.getLogger().severe("Markt konnte einen Teilbetrag an " + player.getName() + " nicht erstatten.");
                     }
                  }

                  if (delivered <= 0) {
                     this.sendPath(player, "messages.inventory-full", "&cIn deinem Inventar ist kein Platz für dieses Item.");
                  } else {
                     this.setStock(offer, Math.max(0L, currentStock - delivered));
                     this.saveStock();
                     this.sendWithMaterial(
                        player,
                        this.config.getString("messages.bought", "&aDu hast &e%amount%x %item% &afür &e%price% &agekauft.")
                           .replace("%amount%", Integer.toString(delivered))
                           .replace("%price%", this.formatMoney(paid)),
                        offer.material()
                     );
                  }
               }
            }
         }
      }
   }

   private void sell(Player player, MarketFeature.Offer offer, int requested) {
      EconomyService economy = this.plugin.getEconomyService();
      if (economy == null) {
         this.sendPath(player, "messages.economy-unavailable", "&cDer Markt ist momentan nicht verfügbar.");
      } else {
         ItemStack template = new ItemStack(offer.material());
         int available = this.countPlainItems(player.getInventory(), template);
         int amount = Math.min(requested, available);
         if (amount <= 0) {
            this.sendWithMaterial(player, this.config.getString("messages.no-items", "&cDu hast keine normalen %item% zum Verkaufen."), offer.material());
         } else {
            long currentStock = this.getStock(offer);
            double total = this.sellTotal(offer, currentStock, amount);
            if (!this.removePlainItems(player.getInventory(), template, amount)) {
               this.sendPath(player, "messages.transaction-failed", "&cDer Handel ist fehlgeschlagen. Bitte versuche es erneut.");
            } else if (!economy.deposit(player, total)) {
               this.restoreItems(player, template, amount);
               this.sendPath(player, "messages.transaction-failed", "&cDer Handel ist fehlgeschlagen. Deine Items wurden zurückgegeben.");
            } else {
               long updatedStock = currentStock > Long.MAX_VALUE - amount ? Long.MAX_VALUE : currentStock + amount;
               this.setStock(offer, updatedStock);
               this.saveStock();
               QuestFeature quests = this.plugin.getQuestFeature();
               if (quests != null && Math.round(total) > 0L) {
                  quests.recordProgress(player, QuestEngine.QuestType.SELL_EARN, Math.round(total));
               }
               this.sendWithMaterial(
                  player,
                  this.config.getString("messages.sold", "&aDu hast &e%amount%x %item% &afür &e%price% &averkauft.")
                     .replace("%amount%", Integer.toString(amount))
                     .replace("%price%", this.formatMoney(total)),
                  offer.material()
               );
            }
         }
      }
   }

   private int addItemsToInventory(PlayerInventory inventory, Material material, int amount) {
      int maxStack = Math.max(1, material.getMaxStackSize());
      int remaining = amount;
      int delivered = 0;
      while (remaining > 0) {
         int chunk = Math.min(maxStack, remaining);
         Map<Integer, ItemStack> overflow = inventory.addItem(new ItemStack[]{new ItemStack(material, chunk)});
         int overflowCount = overflow.values().stream().mapToInt(ItemStack::getAmount).sum();
         int added = chunk - overflowCount;
         delivered += added;
         remaining -= chunk;
         if (overflowCount > 0) {
            break;
         }
      }
      return delivered;
   }

   private int inventoryCapacity(PlayerInventory inventory, Material material) {
      ItemStack template = new ItemStack(material);
      int capacity = 0;

      for (ItemStack item : inventory.getStorageContents()) {
         if (item == null || item.getType().isAir()) {
            capacity += material.getMaxStackSize();
         } else if (item.isSimilar(template)) {
            capacity += Math.max(0, material.getMaxStackSize() - item.getAmount());
         }
      }

      return capacity;
   }

   private int countPlainItems(PlayerInventory inventory, ItemStack template) {
      int amount = 0;

      for (ItemStack item : inventory.getStorageContents()) {
         if (item != null && item.isSimilar(template)) {
            amount += item.getAmount();
         }
      }

      return amount;
   }

   private boolean removePlainItems(PlayerInventory inventory, ItemStack template, int requested) {
      if (this.countPlainItems(inventory, template) < requested) {
         return false;
      }
      ItemStack[] contents = inventory.getStorageContents();
      int remaining = requested;

      for (int slot = 0; slot < contents.length && remaining > 0; slot++) {
         ItemStack item = contents[slot];
         if (item != null && item.isSimilar(template)) {
            int removed = Math.min(remaining, item.getAmount());
            int left = item.getAmount() - removed;
            if (left <= 0) {
               contents[slot] = null;
            } else {
               ItemStack copy = item.clone();
               copy.setAmount(left);
               contents[slot] = copy;
            }

            remaining -= removed;
         }
      }

      if (remaining > 0) {
         return false;
      }

      inventory.setStorageContents(contents);
      return true;
   }

   private void restoreItems(Player player, ItemStack template, int amount) {
      int maxStack = Math.max(1, template.getType().getMaxStackSize());
      int remaining = amount;
      while (remaining > 0) {
         int chunk = Math.min(maxStack, remaining);
         Map<Integer, ItemStack> overflow = player.getInventory().addItem(new ItemStack[]{new ItemStack(template.getType(), chunk)});
         for (ItemStack item : overflow.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), item);
         }
         remaining -= chunk;
      }
   }

   private double buyTotal(MarketFeature.Offer offer, long currentStock, int amount) {
      double min = Math.max(0.01, this.config.getDouble("pricing.minimum-multiplier", 0.5));
      double max = Math.max(min, this.config.getDouble("pricing.maximum-multiplier", 2.0));
      int places = Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));
      double baseBuy = calculateBuyTotal(offer.basePrice(), offer.initialStock(), currentStock, amount, min, max, places);
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta != null && geldMeta.isActiveForMarket(offer.material())) {
         return GeldMetaFeature.applyBuyMeta(baseBuy, geldMeta.getBuyMultiplierForMarket(offer.material()), geldMeta.getArbitrageProtection(), places);
      }
      return baseBuy;
   }

   private double baseSellTotal(MarketFeature.Offer offer, long currentStock, int amount) {
      double min = Math.max(0.01, this.config.getDouble("pricing.minimum-multiplier", 0.5));
      double max = Math.max(min, this.config.getDouble("pricing.maximum-multiplier", 2.0));
      int places = Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));
      return calculateSellTotal(offer.basePrice(), offer.initialStock(), currentStock, amount, offer.sellRatio(), min, max, places);
   }

   private double sellTotal(MarketFeature.Offer offer, long currentStock, int amount) {
      return this.sellTotalForContext(offer, currentStock, amount, false);
   }

   private double sellTotalForContext(MarketFeature.Offer offer, long currentStock, int amount, boolean fromSellGui) {
      int places = Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));
      double baseSell = this.baseSellTotal(offer, currentStock, amount);
      double effectiveBuy = this.buyTotal(offer, currentStock, amount);
      double result = baseSell;

      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta != null) {
         boolean apply = fromSellGui ? geldMeta.isActiveForSell(offer.material()) : geldMeta.isActiveForMarket(offer.material());
         if (apply) {
            double mult = fromSellGui ? geldMeta.getSellMultiplierForSell(offer.material()) : geldMeta.getSellMultiplierForMarket(offer.material());
            result = GeldMetaFeature.applySellMeta(result, mult, effectiveBuy, geldMeta.getArbitrageProtection(), places);
         }
      }

      KristallShopFeature kshop = this.plugin.getKristallShopFeature();
      if (kshop != null) {
         double sellBoost = kshop.getActiveSellMultiplier();
         if (sellBoost > 1.0) {
            result = GeldMetaFeature.applySellMeta(result, sellBoost, effectiveBuy, GeldMetaFeature.ArbitrageProtection.CAP_BELOW_BUY, places);
         }
      }
      return result;
   }

   public static double calculateUnitBuyPrice(double basePrice, long initialStock, long stockLevel, double minMultiplier, double maxMultiplier, int scale) {
      double target = Math.max(1.0, (double) initialStock);
      double multiplier = 1.0 + (target - Math.max(0L, stockLevel)) / target;
      multiplier = Math.max(minMultiplier, Math.min(maxMultiplier, multiplier));
      return BigDecimal.valueOf(basePrice * multiplier).setScale(scale, RoundingMode.HALF_UP).doubleValue();
   }

   public static double calculateBuyTotal(double basePrice, long initialStock, long currentStock, int amount, double minMultiplier, double maxMultiplier, int scale) {
      if (amount <= 0) {
         return 0.0;
      }
      BigDecimal sum = BigDecimal.ZERO;
      for (int i = 0; i < amount; i++) {
         long stockAtUnit = Math.max(0L, currentStock - i);
         double unit = calculateUnitBuyPrice(basePrice, initialStock, stockAtUnit, minMultiplier, maxMultiplier, scale);
         sum = sum.add(BigDecimal.valueOf(unit));
      }
      return sum.setScale(scale, RoundingMode.HALF_UP).doubleValue();
   }

   public static double calculateSellTotal(double basePrice, long initialStock, long currentStock, int amount, double sellRatio, double minMultiplier, double maxMultiplier, int scale) {
      if (amount <= 0 || sellRatio <= 0.0) {
         return 0.0;
      }
      double clampedRatio = Math.max(0.0, Math.min(1.0, sellRatio));
      BigDecimal ratio = BigDecimal.valueOf(clampedRatio);
      BigDecimal sum = BigDecimal.ZERO;
      for (int i = 0; i < amount; i++) {
         long stockAtUnit = currentStock >= Long.MAX_VALUE - (i + 1L) ? Long.MAX_VALUE : currentStock + i + 1L;
         double buyUnit = calculateUnitBuyPrice(basePrice, initialStock, stockAtUnit, minMultiplier, maxMultiplier, scale);
         BigDecimal sellUnit = BigDecimal.valueOf(buyUnit).multiply(ratio).setScale(scale, RoundingMode.DOWN);
         sum = sum.add(sellUnit);
      }
      return sum.setScale(scale, RoundingMode.DOWN).doubleValue();
   }

   private double unitBuyPrice(MarketFeature.Offer offer, long currentStock) {
      double min = Math.max(0.01, this.config.getDouble("pricing.minimum-multiplier", 0.5));
      double max = Math.max(min, this.config.getDouble("pricing.maximum-multiplier", 2.0));
      int places = Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));
      double baseBuy = calculateUnitBuyPrice(offer.basePrice(), offer.initialStock(), currentStock, min, max, places);
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta != null && geldMeta.isActiveForMarket(offer.material())) {
         return GeldMetaFeature.applyBuyMeta(baseBuy, geldMeta.getBuyMultiplierForMarket(offer.material()), geldMeta.getArbitrageProtection(), places);
      }
      return baseBuy;
   }

   private double roundMoney(double amount) {
      int places = Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));
      return BigDecimal.valueOf(amount).setScale(places, RoundingMode.HALF_UP).doubleValue();
   }

   private String formatMoney(double amount) {
      EconomyService economy = this.plugin.getEconomyService();
      return economy == null ? String.format(Locale.GERMANY, "%.2f", amount) : economy.format(amount);
   }

   private long getStock(MarketFeature.Offer offer) {
      return Math.max(0L, this.stock.getLong(this.stockPath(offer), offer.initialStock()));
   }

   private void setStock(MarketFeature.Offer offer, long amount) {
      this.stock.set(this.stockPath(offer), Math.max(0L, amount));
   }

   private String stockPath(MarketFeature.Offer offer) {
      return "stock." + offer.categoryId() + "." + offer.material().name();
   }

   private void loadStock() {
      this.stock = this.stockFile.isFile() ? YamlConfiguration.loadConfiguration(this.stockFile) : new YamlConfiguration();
      boolean changed = false;
      ConfigurationSection oldStock = this.stock.getConfigurationSection("stock");
      if (oldStock != null) {
         for (String oldCategoryId : oldStock.getKeys(false)) {
            ConfigurationSection oldCategory = oldStock.getConfigurationSection(oldCategoryId);
            if (oldCategory != null) {
               for (String materialName : oldCategory.getKeys(false)) {
                  Material material = Material.matchMaterial(materialName);
                  if (material != null && material != Material.GOLD_BLOCK) {
                     MarketFeature.Offer target = this.categories()
                        .stream()
                        .flatMap(categoryx -> categoryx.offers().stream())
                        .filter(offer -> offer.material() == material)
                        .findFirst()
                        .orElse(null);
                     if (target != null) {
                        String newPath = this.stockPath(target);
                        String oldPath = "stock." + oldCategoryId + "." + materialName;
                        if (!this.stock.contains(newPath)) {
                           this.stock.set(newPath, this.stock.getLong(oldPath));
                           changed = true;
                        }
                     }
                  }
               }
            }
         }
      }

      for (MarketFeature.Category category : this.categories()) {
         for (MarketFeature.Offer offer : category.offers()) {
            if (!this.stock.contains(this.stockPath(offer))) {
               this.setStock(offer, offer.initialStock());
               changed = true;
            }
         }
      }

      if (changed || !this.stockFile.isFile()) {
         this.saveStock();
      }
   }

   private void saveStock() {
      try {
         File parent = this.stockFile.getParentFile();
         if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Marktordner konnte nicht erstellt werden.");
         }

         this.stock.save(this.stockFile);
      } catch (IOException exception) {
         this.plugin.getLogger().severe("Dynamischer Marktbestand konnte nicht gespeichert werden: " + exception.getMessage());
      }
   }

   private void resetStock(CommandSender sender, String categoryId) {
      List<MarketFeature.Category> available = this.categories();
      if (categoryId != null) {
         MarketFeature.Category category = available.stream().filter(value -> value.id().equalsIgnoreCase(categoryId)).findFirst().orElse(null);
         if (category == null) {
            this.send(sender, this.text("messages.category-not-found", "&cKategorie &e%category% &cwurde nicht gefunden.").replace("%category%", categoryId));
            return;
         }

         this.resetCategory(category);
         this.send(
            sender,
            this.text("messages.stock-reset-category", "&aDer Marktbestand der Kategorie &e%category% &awurde zurückgesetzt.")
               .replace("%category%", category.name())
         );
      } else {
         for (MarketFeature.Category category : available) {
            this.resetCategory(category);
         }

         this.sendPath(sender, "messages.stock-reset", "&aDer gesamte Marktbestand wurde zurückgesetzt.");
      }

      this.saveStock();
   }

   private void resetCategory(MarketFeature.Category category) {
      for (MarketFeature.Offer offer : category.offers()) {
         this.setStock(offer, offer.initialStock());
      }
   }

   private void migrateCategoryLayout() {
      if (this.config.getInt("category-layout-version", 0) < CURRENT_CATEGORY_LAYOUT_VERSION) {
         try (InputStream resource = this.plugin.getResource("features/market/config.yml")) {
            if (resource != null) {
               YamlConfiguration defaults = YamlConfiguration.loadConfiguration(new InputStreamReader(resource, StandardCharsets.UTF_8));
               ConfigurationSection defaultCategories = defaults.getConfigurationSection("categories");
               ConfigurationSection defaultPricing = defaults.getConfigurationSection("pricing");
               if (defaultCategories != null) {
                  this.config.set("categories", this.copySection(defaultCategories));
                  if (defaultPricing != null) {
                     this.config.set("pricing", this.copySection(defaultPricing));
                  }
                  String defaultCat = defaults.getString("gui.default-category", "ores");
                  this.config.set("gui.default-category", defaultCat);
                  this.config.set("category-layout-version", CURRENT_CATEGORY_LAYOUT_VERSION);
                  if (!this.save()) {
                     this.plugin.getLogger().warning("Die Markt-Kategorien konnten nicht migriert werden.");
                  }
                  if (this.stockFile != null && this.stockFile.isFile()) {
                     this.stockFile.delete();
                  }
               }
            }
         } catch (IOException exception) {
            this.plugin.getLogger().warning("Die Markt-Kategorien konnten nicht migriert werden: " + exception.getMessage());
         }
      }
   }

   private String categoryFor(Material material) {
      String name = material.name();
      if (material == Material.BEACON
         || name.contains("ELYTRA")
         || name.contains("TOTEM")
         || name.contains("SHULKER")
         || name.contains("NETHERITE")
         || name.contains("DRAGON_EGG")
         || name.contains("ENCHANTED_GOLDEN_APPLE")) {
         return "special";
      }

      if (!name.endsWith("_LOG")
         && !name.endsWith("_WOOD")
         && !name.endsWith("_PLANKS")
         && !name.endsWith("_LEAVES")
         && !name.endsWith("_SAPLING")
         && !name.contains("BAMBOO")
         && !name.equals("STICK")) {
         if (Set.of(
               "WHEAT",
               "CARROT",
               "POTATO",
               "SUGAR_CANE",
               "CACTUS",
               "PUMPKIN",
               "MELON_SLICE",
               "NETHER_WART",
               "BREAD",
               "COOKED_BEEF",
               "COOKED_PORKCHOP",
               "COOKED_CHICKEN",
               "BAKED_POTATO",
               "GOLDEN_CARROT",
               "APPLE",
               "COOKED_COD",
               "BEETROOT",
               "BEEF",
               "PORKCHOP",
               "CHICKEN",
               "COD",
               "SALMON",
               "SWEET_BERRIES",
               "GLOW_BERRIES"
            )
            .contains(name)) {
            return "food";
         } else if (Set.of(
               "ROTTEN_FLESH",
               "BONE",
               "STRING",
               "GUNPOWDER",
               "ENDER_PEARL",
               "SLIME_BALL",
               "LEATHER",
               "FEATHER",
               "BLAZE_ROD",
               "GHAST_TEAR",
               "SPIDER_EYE",
               "PHANTOM_MEMBRANE",
               "MAGMA_CREAM",
               "ARROW",
               "SPECTRAL_ARROW",
               "TIPPED_ARROW",
               "IRON_SWORD",
               "DIAMOND_SWORD",
               "NETHERITE_SWORD",
               "SHIELD",
               "BOW",
               "CROSSBOW",
               "TRIDENT",
               "MACE"
            )
            .contains(name)) {
            return "combat";
         } else {
            return Set.of(
                     "REDSTONE",
                     "REPEATER",
                     "COMPARATOR",
                     "PISTON",
                     "OBSERVER",
                     "HOPPER",
                     "REDSTONE_LAMP",
                     "NETHERRACK",
                     "QUARTZ",
                     "GLOWSTONE_DUST",
                     "SOUL_SAND",
                     "CHORUS_FRUIT",
                     "PRISMARINE_SHARD",
                     "PRISMARINE_CRYSTALS",
                     "ENDER_CHEST",
                     "CHEST",
                     "BARREL",
                     "HAY_BLOCK",
                     "BRICKS",
                     "GLASS"
                  )
                  .contains(name)
               ? "misc"
               : "mining";
         }
      } else {
         return "wood";
      }
   }

   private Map<String, Object> copySection(ConfigurationSection section) {
      Map<String, Object> copied = new LinkedHashMap<>();

      for (String key : section.getKeys(false)) {
         ConfigurationSection child = section.getConfigurationSection(key);
         copied.put(key, child == null ? section.get(key) : this.copySection(child));
      }

      return copied;
   }

   private static String titleCase(String input) {
      String[] words = input.toLowerCase(Locale.ROOT).replace('_', ' ').replace('-', ' ').split("\\s+");
      StringBuilder result = new StringBuilder();

      for (String word : words) {
         if (!word.isBlank()) {
            if (!result.isEmpty()) {
               result.append(' ');
            }

            result.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
         }
      }

      return result.toString();
   }

   private static String plainName(Material material) {
      return titleCase(material.name());
   }

   private record Category(String id, String name, Material icon, int order, List<MarketFeature.Offer> offers) {
   }

   private static final class MarketHolder implements InventoryHolder {
      private final boolean mainMenu;
      private final String categoryId;
      private final int page;
      private final int totalPages;
      private final String searchQuery;
      private final Map<Integer, MarketFeature.Category> categoriesBySlot = new HashMap<>();
      private final Map<Integer, MarketFeature.Offer> offersBySlot = new HashMap<>();
      private Inventory inventory;

      private MarketHolder(boolean mainMenu, String categoryId, int page, int totalPages, String searchQuery) {
         this.mainMenu = mainMenu;
         this.categoryId = categoryId == null ? "" : categoryId;
         this.page = page;
         this.totalPages = Math.max(1, totalPages);
         this.searchQuery = searchQuery == null ? "" : searchQuery;
      }

      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private record Offer(String categoryId, Material material, double basePrice, long initialStock, double sellRatio, String displayName) {
   }
}
