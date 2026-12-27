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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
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
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

public final class SellFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   private static final String PERMISSION = "system.sell";
   private static final int INPUT_SLOTS = 45;
   private static final int MENU_SIZE = 54;
   private static final int BALANCE_SLOT = 45;
   private static final int GELD_META_SLOT = 47;
   private static final int SELL_SLOT = 49;
   private static final int CLOSE_SLOT = 53;
   private final NamespacedKey previewLinesKey;
   private volatile Set<Material> cachedProtectedMaterials = Set.of();

   public SellFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "sell");
      this.previewLinesKey = new NamespacedKey(plugin, "sell_preview_lines");
      this.mergeMissingDefaultPrices();
      this.refreshProtectedMaterialsCache();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
   }

   public void reloadFeature() {
      super.reload();
      this.refreshProtectedMaterialsCache();
      if (!this.isEnabled()) {
         this.shutdownFeature();
      }
   }

   private void refreshProtectedMaterialsCache() {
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

   private boolean isBlockedItem(ItemStack item) {
      if (item == null || item.getType().isAir()) {
         return false;
      }
      if (this.isProtected(item.getType()) || this.hasContainerContents(item)) {
         return true;
      }
      int decimalPlaces = Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));
      return !isSellableUnitValue(this.unitValue(item), decimalPlaces);
   }

   public static boolean isSellableUnitValue(BigDecimal unitValue, int decimalPlaces) {
      if (unitValue == null) {
         return false;
      }
      int scale = Math.max(0, Math.min(4, decimalPlaces));
      return unitValue.setScale(scale, RoundingMode.HALF_UP).signum() > 0;
   }

   private void rejectUnsellableItem(Player player, ItemStack item) {
      this.sendWithMaterial(
         player,
         this.config.getString("messages.protected-item", "&cDieses Item kann nicht verkauft werden."),
         item == null ? null : item.getType()
      );
      player.playSound(player.getLocation(), "entity.villager.no", 0.5f, 1.2f);
   }

   public void openFromMarket(Player player) {
      if (!this.isEnabled()) {
         this.sendPath(player, "messages.disabled", "&cDas Verkaufs-Feature ist deaktiviert.");
      } else if (!this.hasFeaturePermission(player, "system.sell")) {
         this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Rechte.");
      } else if (this.plugin.getEconomyService() == null) {
         this.sendPath(player, "messages.economy-unavailable", "&cDie Economy ist gerade nicht verfügbar.");
      } else {
         this.openMenu(player);
      }
   }

   private void mergeMissingDefaultPrices() {
      try (InputStream resource = this.plugin.getResource("features/sell/config.yml")) {
         if (resource != null) {
            YamlConfiguration defaults = YamlConfiguration.loadConfiguration(new InputStreamReader(resource, StandardCharsets.UTF_8));
            ConfigurationSection defaultPrices = defaults.getConfigurationSection("prices");
            boolean changed = false;
            if (!this.config.contains("price-multiplier")) {
               this.config.set("price-multiplier", defaults.getDouble("price-multiplier", 1.5));
               changed = true;
            }
            if (defaultPrices != null) {

               for (String material : defaultPrices.getKeys(false)) {
                  String path = "prices." + material;
                  if (!this.config.contains(path)) {
                     this.config.set(path, defaultPrices.get(path));
                     changed = true;
                  }
               }

            }
            if (changed && !this.save()) {
               this.plugin.getLogger().warning("Neue GreenAttack-Standardpreise konnten nicht in features/sell/config.yml übernommen werden.");
            }
         }
      } catch (IOException exception) {
         this.plugin.getLogger().warning("Sell-Standardpreise konnten nicht geladen werden: " + exception.getMessage());
      }
   }

   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Verkaufs-Feature ist deaktiviert.");
         return true;
      }

      if (sender instanceof Player player) {
         if (!this.hasFeaturePermission(player, "system.sell")) {
            this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Rechte.");
            return true;
         } else if (args.length != 0) {
            this.sendPath(player, "messages.usage", "&7Verwendung: &f/sell");
            return true;
         } else if (this.plugin.getEconomyService() == null) {
            this.sendPath(player, "messages.economy-unavailable", "&cDie Economy ist gerade nicht verfügbar.");
            return true;
         } else {
            this.openMenu(player);
            return true;
         }
      } else {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }
   }

   private void openMenu(Player player) {
      SellFeature.SellMenuHolder holder = new SellFeature.SellMenuHolder(player.getUniqueId());
      Inventory inventory = Bukkit.createInventory(holder, 54, this.text("gui.title", "&8Items verkaufen"));
      holder.inventory = inventory;
      Material fillerMaterial = this.material("gui.filler-material", Material.GRAY_STAINED_GLASS_PANE);
      ItemStack filler = this.named(new ItemStack(fillerMaterial), this.config.getString("gui.filler-name", " "));

      for (int slot = 45; slot < 54; slot++) {
         inventory.setItem(slot, filler);
      }

      EconomyService economy = this.plugin.getEconomyService();
      ItemStack balanceItem = new ItemStack(this.material("gui.balance-material", Material.GOLD_INGOT));
      ItemMeta balanceMeta = balanceItem.getItemMeta();
      if (balanceMeta != null) {
         balanceMeta.setDisplayName(this.text("gui.balance-name", "&6Kontostand"));
         List<String> balanceLore = this.config.getStringList("gui.balance-lore");
         if (balanceLore.isEmpty()) {
            balanceLore = List.of("&7Guthaben: &e%balance%");
         }

         balanceMeta.setLore(balanceLore.stream().map(line -> color(line.replace("%balance%", economy.format(economy.balance(player))))).toList());
         balanceItem.setItemMeta(balanceMeta);
      }

      inventory.setItem(45, balanceItem);
      inventory.setItem(
         49,
         this.configuredButton(
            "gui.sell-material",
            Material.EMERALD,
            "gui.sell-name",
            "&aItems verkaufen",
            "gui.sell-lore",
            List.of("&7Verkauft nur die Items aus den oberen Feldern.", "&eKlicken zum Verkaufen")
         )
      );
      inventory.setItem(
         53,
         this.configuredButton(
            "gui.close-material", Material.BARRIER, "gui.close-name", "&cAbbrechen", "gui.close-lore", List.of("&7Schließt ohne Verkauf und gibt Items zurück.")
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
         } else if (rawSlot < 45) {
            ItemStack cursor = event.getCursor();
            if (cursor != null && !cursor.getType().isAir() && this.isBlockedItem(cursor)) {
               event.setCancelled(true);
               this.rejectUnsellableItem(player, cursor);
            } else {
               if (event.getClick() == ClickType.NUMBER_KEY) {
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
            }
         } else if (rawSlot < 54) {
            event.setCancelled(true);
            if (rawSlot == 49) {
               if (this.sellDepositedItems(player, event.getView().getTopInventory(), false)) {
                  holder.handled = true;
                  player.closeInventory();
               }
            } else if (rawSlot == 53) {
               holder.cancelledByCloseButton = true;
               player.closeInventory();
            }
            return;
         } else {
            if (event.isShiftClick()) {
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
            if (rawSlot >= 45 && rawSlot < 54) {
               event.setCancelled(true);
               return;
            }

            if (rawSlot >= 0
               && rawSlot < 45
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
         boolean allowAutoSell = event.getReason() == InventoryCloseEvent.Reason.PLAYER;
         if (!holder.handled) {
            holder.handled = true;
            if (allowAutoSell && !holder.cancelledByCloseButton && holder.inventory != null) {
               this.sellDepositedItems(player, holder.inventory, true);
            }
         }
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

   private boolean sellDepositedItems(Player player, Inventory inventory, boolean silentIfEmpty) {
      if (this.isEnabled() && this.hasFeaturePermission(player, "system.sell")) {
         EconomyService economy = this.plugin.getEconomyService();
         if (economy == null) {
            if (!silentIfEmpty) {
               this.sendPath(player, "messages.economy-unavailable", "&cDie Economy ist gerade nicht verfügbar.");
            }
            return false;
         } else {
            Set<Material> protectedMaterials = this.protectedMaterials();
            int decimalPlaces = Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));
            SellFeature.SellEvaluation evaluation = this.evaluateDeposits(inventory, protectedMaterials, decimalPlaces);
            if (evaluation.sellItems().isEmpty() || evaluation.total().signum() <= 0) {
               if (!silentIfEmpty) {
                  this.sendPath(player, "messages.nothing-to-sell", "&eLege zuerst verkaufbare Items in die oberen Felder.");
               }
               return false;
            } else if (!economy.deposit(player, evaluation.total().doubleValue())) {
               this.sendPath(player, "messages.deposit-failed", "&cDer Betrag konnte nicht gutgeschrieben werden. Deine Items bleiben im Menü.");
               return false;
            } else {
               for (int slot : evaluation.sellItems().keySet()) {
                  inventory.setItem(slot, null);
               }

               MarketFeature market = this.plugin.getMarketFeature();
               if (market != null && !evaluation.marketSoldCounts().isEmpty()) {
                  market.recordExternalSales(evaluation.marketSoldCounts());
               }
               QuestFeature quests = this.plugin.getQuestFeature();
               if (quests != null) {
                  long earned = Math.round(evaluation.total().doubleValue());
                  if (earned > 0L) {
                     quests.recordProgress(player, QuestEngine.QuestType.SELL_EARN, earned);
                  }
               }

               this.send(
                  player,
                  this.config
                     .getString("messages.sold", "&aDu hast &e%items% Items &afür &e%amount% &averkauft.")
                     .replace("%items%", Integer.toString(evaluation.itemCount()))
                     .replace("%amount%", economy.format(evaluation.total().doubleValue()))
               );
               return true;
            }
         }
      } else {
         if (!silentIfEmpty) {
            this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Rechte.");
            player.closeInventory();
         }
         return false;
      }
   }

   private int insertIntoInput(Inventory inventory, ItemStack moving) {
      ItemStack cleanMoving = this.stripPreviewLore(moving.clone());
      int remaining = cleanMoving.getAmount();

      for (int slot = 0; slot < 45 && remaining > 0; slot++) {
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

      for (int slot = 0; slot < 45 && remaining > 0; slot++) {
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
            for (int slot = 0; slot < 45; slot++) {
               ItemStack item = inventory.getItem(slot);
               if (item != null && !item.getType().isAir()) {
                  inventory.setItem(slot, null);
                  ItemStack clean = this.stripPreviewLore(item.clone());
                  Map<Integer, ItemStack> leftovers = player.getInventory().addItem(new ItemStack[]{clean});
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
      int decimalPlaces = Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));

      for (int slot = 0; slot < 45; slot++) {
         ItemStack item = topInventory.getItem(slot);
         if (item != null && !item.getType().isAir()) {
            this.applyPreviewLore(item, economy, protectedMaterials, decimalPlaces);
            topInventory.setItem(slot, item);
         }
      }

      SellFeature.SellEvaluation evaluation = this.evaluateDeposits(topInventory, protectedMaterials, decimalPlaces);
      BigDecimal total = evaluation.total();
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

      total = total.setScale(decimalPlaces, RoundingMode.HALF_UP);
      ItemStack sellButton = this.configuredButton(
         "gui.sell-material",
         Material.EMERALD,
         "gui.sell-name",
         "&aItems verkaufen",
         "gui.sell-lore",
         List.of("&7Verkauft alle Items aus den oberen Feldern.", "&7Auch automatisch beim Schließen mit &fESC&7.", "&eKlicken zum Verkaufen")
      );
      ItemMeta meta = sellButton.getItemMeta();
      if (meta != null) {
         List<String> lore = meta.hasLore() && meta.getLore() != null ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
         lore.add(color("&7Aktueller Wert: &e" + economy.format(total.doubleValue()) + " &8(" + itemCount + " Items)"));
         KristallShopFeature kshop = this.plugin.getKristallShopFeature();
         if (kshop != null && kshop.getActiveSellMultiplier() > 1.0) {
            lore.add(color("&6&l✦ Globaler Sell-Booster aktiv: &e" + kshop.formatBoosterPlaceholder(KristallShopEngine.BoosterType.GLOBAL_SELL)));
         }
         meta.setLore(lore);
         sellButton.setItemMeta(meta);
      }
      topInventory.setItem(SELL_SLOT, sellButton);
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
      BigDecimal unitValue = (protectedMaterials.contains(item.getType()) || this.hasContainerContents(item)) ? BigDecimal.ZERO : this.unitValue(item);
      unitValue = unitValue.setScale(decimalPlaces, RoundingMode.HALF_UP);
      String rawLine;
      if (unitValue.signum() <= 0) {
         rawLine = this.config.getString("gui.item-unsellable-lore", "&cNicht verkaufbar");
      } else if (item.getMaxStackSize() > 1) {
         rawLine = this.config.getString("gui.item-price-unit-lore", "&7Verkaufswert: &e%price% &8/ Stk.")
            .replace("%price%", economy.format(unitValue.doubleValue()));
      } else {
         rawLine = this.config.getString("gui.item-price-lore", "&7Verkaufswert: &e%price%")
            .replace("%price%", economy.format(unitValue.doubleValue()));
      }

      List<Component> lore = meta.hasLore() && meta.lore() != null ? new ArrayList<>(meta.lore()) : new ArrayList<>();
      lore.add(renderGuiLoreWithMaterial(rawLine, item.getType()));
      int addedLines = 1;
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (unitValue.signum() > 0 && geldMeta != null && geldMeta.isActiveForSell(item.getType())) {
         GeldMetaFeature.ActiveMeta active = geldMeta.getActiveMeta();
         if (active != null) {
            lore.add(renderGuiLoreWithMaterial("&6&l✦ GELD-META &a&l" + active.formattedMultiplier() + "x &8(&a+" + active.bonusPercent() + "%&8)", item.getType()));
            addedLines++;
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

   private SellFeature.SellEvaluation evaluateDeposits(Inventory inventory, Set<Material> protectedMaterials, int decimalPlaces) {
      MarketFeature market = this.plugin.getMarketFeature();
      boolean useMarket = market != null && market.isEnabled();
      Map<Integer, ItemStack> sellItems = new LinkedHashMap<>();
      Map<Material, Integer> marketCounts = new LinkedHashMap<>();
      Map<Material, List<Map.Entry<Integer, ItemStack>>> marketSlotsByMaterial = new LinkedHashMap<>();
      BigDecimal total = BigDecimal.ZERO;
      int itemCount = 0;

      for (int slot = 0; slot < 45; slot++) {
         ItemStack item = inventory.getItem(slot);
         if (item != null && !item.getType().isAir() && !protectedMaterials.contains(item.getType()) && !this.hasContainerContents(item)) {
            Material material = item.getType();
            if (useMarket && market.hasOffer(material) && this.isFullDurability(item)) {
               marketCounts.merge(material, item.getAmount(), Integer::sum);
               marketSlotsByMaterial.computeIfAbsent(material, ignored -> new ArrayList<>()).add(Map.entry(slot, item));
            } else {
               BigDecimal value = this.stackValue(item);
               KristallShopFeature kshop = this.plugin.getKristallShopFeature();
               if (value.signum() > 0 && kshop != null && kshop.getActiveSellMultiplier() > 1.0) {
                  value = value.multiply(BigDecimal.valueOf(kshop.getActiveSellMultiplier())).setScale(decimalPlaces, RoundingMode.HALF_UP);
               }
               if (value.signum() > 0) {
                  sellItems.put(slot, item);
                  total = total.add(value);
                  itemCount += item.getAmount();
               }
            }
         }
      }

      Map<Material, Integer> marketSoldCounts = new LinkedHashMap<>();
      if (useMarket) {
         for (Map.Entry<Material, Integer> entry : marketCounts.entrySet()) {
            Material material = entry.getKey();
            int qty = entry.getValue();
            BigDecimal marketValue = this.safePrice(market.previewSellTotal(material, qty));
            if (marketValue.signum() > 0) {
               total = total.add(marketValue);
               itemCount += qty;
               marketSoldCounts.put(material, qty);
               for (Map.Entry<Integer, ItemStack> slotEntry : marketSlotsByMaterial.getOrDefault(material, List.of())) {
                  sellItems.put(slotEntry.getKey(), slotEntry.getValue());
               }
            }
         }
      }

      total = total.setScale(decimalPlaces, RoundingMode.HALF_UP);
      return new SellFeature.SellEvaluation(sellItems, marketSoldCounts, total, itemCount);
   }

   public double previewBaseUnitPrice(Material material) {
      if (!this.isEnabled() || material == null || material.isAir()) {
         return 0.0;
      }
      BigDecimal defaultPrice = this.safePrice(this.config.getDouble("default-price", 0.05));
      BigDecimal unitPrice = this.safePrice(this.config.getDouble("prices." + material.name(), defaultPrice.doubleValue()));
      if (unitPrice.signum() <= 0) {
         return 0.0;
      }
      BigDecimal multiplier = this.safePrice(this.config.getDouble("price-multiplier", 1.5));
      int decimalPlaces = Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));
      return unitPrice.multiply(multiplier).setScale(decimalPlaces, RoundingMode.HALF_UP).doubleValue();
   }

   public double previewEffectiveUnitPrice(Material material) {
      double base = this.previewBaseUnitPrice(material);
      if (base <= 0.0) {
         return 0.0;
      }
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta != null && geldMeta.isActiveForSell(material)) {
         int decimalPlaces = Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));
         return GeldMetaFeature.applySellMeta(base, geldMeta.getSellMultiplierForSell(material), 0.0, GeldMetaFeature.ArbitrageProtection.BLOCK_BUY, decimalPlaces);
      }
      return base;
   }

   private BigDecimal unitValue(ItemStack item) {
      MarketFeature market = this.plugin.getMarketFeature();
      if (market != null && market.isEnabled() && market.hasOffer(item.getType())) {
         BigDecimal marketUnit = this.safePrice(market.previewUnitSellPrice(item.getType()));
         if (marketUnit.signum() <= 0) {
            return BigDecimal.ZERO;
         }
         BigDecimal itemValue = marketUnit;
         if (item.getItemMeta() instanceof Damageable damageable && item.getType().getMaxDurability() > 0) {
            int maximumDamage = item.getType().getMaxDurability();
            int remainingDurability = Math.max(0, maximumDamage - damageable.getDamage());
            itemValue = itemValue.multiply(BigDecimal.valueOf(remainingDurability)).divide(BigDecimal.valueOf(maximumDamage), 8, RoundingMode.HALF_UP);
         }
         return itemValue.signum() > 0 ? itemValue : BigDecimal.ZERO;
      }

      BigDecimal defaultPrice = this.safePrice(this.config.getDouble("default-price", 0.05));
      BigDecimal unitPrice = this.safePrice(this.config.getDouble("prices." + item.getType().name(), defaultPrice.doubleValue()));
      if (unitPrice.signum() <= 0) {
         return BigDecimal.ZERO;
      }

      BigDecimal itemValue = unitPrice;
      if (item.getItemMeta() instanceof Damageable damageable && item.getType().getMaxDurability() > 0) {
         int maximumDamage = item.getType().getMaxDurability();
         int remainingDurability = Math.max(0, maximumDamage - damageable.getDamage());
         itemValue = itemValue.multiply(BigDecimal.valueOf(remainingDurability)).divide(BigDecimal.valueOf(maximumDamage), 8, RoundingMode.HALF_UP);
      }

      BigDecimal multiplier = this.safePrice(this.config.getDouble("price-multiplier", 1.5));
      itemValue = itemValue.multiply(multiplier);
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta != null && geldMeta.isActiveForSell(item.getType())) {
         itemValue = itemValue.multiply(BigDecimal.valueOf(geldMeta.getSellMultiplierForSell(item.getType())));
      }
      return itemValue.signum() > 0 ? itemValue : BigDecimal.ZERO;
   }

   private BigDecimal stackValue(ItemStack item) {
      MarketFeature market = this.plugin.getMarketFeature();
      if (market != null && market.isEnabled() && market.hasOffer(item.getType())) {
         return this.unitValue(item).multiply(BigDecimal.valueOf(item.getAmount()));
      }

      BigDecimal defaultPrice = this.safePrice(this.config.getDouble("default-price", 0.05));
      BigDecimal unitPrice = this.safePrice(this.config.getDouble("prices." + item.getType().name(), defaultPrice.doubleValue()));
      if (unitPrice.signum() <= 0) {
         return BigDecimal.ZERO;
      }

      BigDecimal itemValue = unitPrice.multiply(BigDecimal.valueOf(item.getAmount()));
      if (item.getItemMeta() instanceof Damageable damageable && item.getType().getMaxDurability() > 0) {
         int maximumDamage = item.getType().getMaxDurability();
         int remainingDurability = Math.max(0, maximumDamage - damageable.getDamage());
         itemValue = itemValue.multiply(BigDecimal.valueOf(remainingDurability)).divide(BigDecimal.valueOf(maximumDamage), 8, RoundingMode.HALF_UP);
      }

      BigDecimal multiplier = this.safePrice(this.config.getDouble("price-multiplier", 1.5));
      itemValue = itemValue.multiply(multiplier);
      GeldMetaFeature geldMeta = this.plugin.getGeldMetaFeature();
      if (geldMeta != null && geldMeta.isActiveForSell(item.getType())) {
         itemValue = itemValue.multiply(BigDecimal.valueOf(geldMeta.getSellMultiplierForSell(item.getType())));
      }
      return itemValue.signum() > 0 ? itemValue : BigDecimal.ZERO;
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

   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      return List.of();
   }

   private record SellEvaluation(Map<Integer, ItemStack> sellItems, Map<Material, Integer> marketSoldCounts, BigDecimal total, int itemCount) {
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

      public Inventory getInventory() {
         return this.inventory;
      }
   }
}
