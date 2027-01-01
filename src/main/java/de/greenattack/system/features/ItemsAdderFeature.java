package de.greenattack.system.features;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.sun.net.httpserver.HttpServer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.bukkit.scheduler.BukkitTask;
import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.features.itemsadder.ItemsAdderPackBuilder;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Eingebautes GreenAttack ItemsAdder-System (/ia, /citems, /gaitems, /itemsadder):
 * - Custom Items, Waffen, Werkzeuge & Verbrauchsitems inkl. modernem Paper ItemModel (1.21.11-26.3, ohne NMS!)
 * - Custom Blöcke & 3D-Möbel inkl. Sitz-Funktion, korrekter Umgebungsbeleuchtung & Chunk-Claim-Schutz
 * - Custom Crafting-Rezepte (Shaped & Shapeless) + Ingame-Rezept-Vorschau-GUI
 * - Custom Emojis, Icons & Rang-Badges via Bitmap-Font (Chat-Ersetzung & PlaceholderAPI)
 * - Automatischer Resource-Pack-Builder (/ia zip) inkl. SHA-1 & optionalem Java-21 HTTP-Self-Host
 */
public final class ItemsAdderFeature extends FeatureModule implements Listener, CommandExecutor, TabCompleter {

   public static final String USE_PERMISSION = "system.itemsadder.use";
   public static final String EMOJI_PERMISSION = "system.itemsadder.emojis";
   public static final String ADMIN_PERMISSION = "system.itemsadder.admin";

   private static final int CATALOG_SIZE = 54;
   private static final int[] CATALOG_SLOTS = {
      10, 11, 12, 13, 14, 15, 16,
      19, 20, 21, 22, 23, 24, 25,
      28, 29, 30, 31, 32, 33, 34,
      37, 38, 39, 40, 41, 42, 43
   };
   private static final int SLOT_TAB_ALL = 1;
   private static final int SLOT_TAB_ITEMS = 2;
   private static final int SLOT_TAB_BLOCKS = 3;
   private static final int SLOT_TAB_FURNITURE = 4;
   private static final int SLOT_TAB_EMOJIS = 5;
   private static final int SLOT_ZIP_BTN = 7;

   private static final int SLOT_PREV = 45;
   private static final int SLOT_INFO = 48;
   private static final int SLOT_CLOSE = 49;
   private static final int SLOT_NEXT = 53;

   private final File contentsDir = this.featureFile("contents");
   private final File basePackDir = this.featureFile("pack");
   private final File importDir = this.featureFile("import");
   private final File outputDir = this.featureFile("output");
   private final File outputZipFile = new File(this.outputDir, "greenattack-pack.zip");
   private final File placedFile = this.featureFile("placed.yml");
   private final File packCacheFile = this.featureFile("pack-cache.yml");

   private final NamespacedKey itemIdKey;
   private final NamespacedKey seatMarkerKey;
   private final NamespacedKey displayMarkerKey;

   private final Map<String, CustomContentDef> items = new LinkedHashMap<>();
   private final Map<String, CustomEmojiDef> emojisById = new LinkedHashMap<>();
   private final Map<String, Character> emojiShortcodes = new LinkedHashMap<>();
   private final List<NamespacedKey> registeredRecipeKeys = new ArrayList<>();
   private final Map<BlockPos, PlacedCustomBlock> placedBlocks = new ConcurrentHashMap<>();
   private final Map<UUID, Long> itemUseCooldowns = new ConcurrentHashMap<>();
   private final Map<UUID, Long> lastBlockPlaceMs = new ConcurrentHashMap<>();
   private final Map<UUID, ArmorStand> activeSeats = new ConcurrentHashMap<>();

   private volatile ItemsAdderPackBuilder.PackBuildResult lastPackResult;
   private volatile int basePackFileCount;
   private volatile String cachedAutoHostSha1 = "";
   private volatile String cachedAutoHostUrl = "";
   private volatile long cachedAutoHostExpiresAtMs;
   private volatile boolean uploadInProgress;
   private volatile long lastSyncedRevision;
   private volatile String lastReplicaSyncError = "";
   private BukkitTask syncPollTask;
   private BukkitTask primaryRefreshTask;
   private HttpServer httpServer;

   public ItemsAdderFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "itemsadder");
      this.itemIdKey = new NamespacedKey(plugin, "ga_ia_item_id");
      this.seatMarkerKey = new NamespacedKey(plugin, "ga_ia_seat");
      this.displayMarkerKey = new NamespacedKey(plugin, "ga_ia_display");
      ConfigDefaults.merge(plugin, this.config, "features/itemsadder/config.yml");
      this.migrateLegacyConfig();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      if (this.isEnabled()) {
         this.initializeAll();
      }
   }

   public void reloadFeature() {
      this.reloadFeature(false, null);
   }

   public void reloadFeature(boolean pushToOnlinePlayers, CommandSender notifySender) {
      this.reload();
      ConfigDefaults.merge(this.plugin, this.config, "features/itemsadder/config.yml");
      this.migrateLegacyConfig();
      this.stopSyncTask();
      this.stopHttpServer();
      this.unregisterAllRecipes();
      this.removeAllSeats();
      this.items.clear();
      this.emojisById.clear();
      this.emojiShortcodes.clear();
      if (this.isEnabled()) {
         this.initializeAll(pushToOnlinePlayers, notifySender);
      }
   }

   private void migrateLegacyConfig() {
      boolean changed = false;
      String title = this.config.getString("gui.title", "");
      if (title != null && title.equals("&2&l✦ Custom-Katalog &8— &aItemsAdder")) {
         this.config.set("gui.title", "&2Custom-Katalog &8(%page%/%pages%)");
         changed = true;
      }
      String rTitle = this.config.getString("gui.recipe-title", "");
      if (rTitle != null && rTitle.equals("&6&l⚒ Rezept &8— &f%item%")) {
         this.config.set("gui.recipe-title", "&6Rezept &8— &f%item%");
         changed = true;
      }
      if (changed) {
         this.save();
      }
   }

   public void shutdownFeature() {
      this.stopSyncTask();
      this.stopHttpServer();
      this.unregisterAllRecipes();
      this.removeAllSeats();
      this.savePlacedBlocksNow();
   }

   private void initializeAll() {
      this.initializeAll(false, null);
   }

   private void initializeAll(boolean pushToOnlinePlayers, CommandSender notifySender) {
      if (!this.contentsDir.exists()) {
         this.contentsDir.mkdirs();
      }
      if (!this.basePackDir.exists()) {
         this.basePackDir.mkdirs();
      }
      if (!this.importDir.exists()) {
         this.importDir.mkdirs();
      }
      this.processPendingImports(notifySender);
      this.basePackFileCount = ItemsAdderPackBuilder.countBasePackFiles(this.basePackDir);
      this.loadPackCache();
      try {
         if (this.config.getBoolean("resource-pack.auto-generate-starters", false)) {
            ItemsAdderPackBuilder.ensureStarterContents(this.contentsDir);
         }
      } catch (IOException ex) {
         this.plugin.getLogger().warning("[ItemsAdder] Starter-Inhalte konnten nicht erzeugt werden: " + ex.getMessage());
      }

      this.loadAllContents();
      this.registerAllRecipes();
      this.loadPlacedBlocks();
      this.respawnMissingDisplays();
      this.startHttpServerIfConfigured();

      String syncRole = this.getSyncRole();
      if ("replica".equals(syncRole)) {
         this.initSyncSchemaAsync();
         this.startReplicaPollTask();
         this.pullSyncFromDatabaseAsync(pushToOnlinePlayers, notifySender);
      } else {
         if ("primary".equals(syncRole)) {
            this.initSyncSchemaAsync();
            this.startPrimaryRefreshTask();
         }
         if (this.config.getBoolean("resource-pack.auto-zip-on-startup", true)) {
            try {
               ItemsAdderPackBuilder.PackBuildResult res = this.rebuildPackZip();
               this.publishAndOptionallyPushPack(res, pushToOnlinePlayers, notifySender);
            } catch (IOException ex) {
               this.plugin.getLogger().warning("[ItemsAdder] Automatisches Pack-Build fehlgeschlagen: " + ex.getMessage());
            }
         } else {
            if ("primary".equals(syncRole)) {
               this.pushSyncToDatabaseAsync();
            }
            if (pushToOnlinePlayers && this.config.getBoolean("resource-pack.auto-apply-on-reload", true)) {
               this.pushPackToAllOnlinePlayers();
            }
         }
      }
   }

   // -------------------------------------------------------------------------
   // Public API (for PlaceholderAPI, Profil, External Features)
   // -------------------------------------------------------------------------

   public String getEmojiGlyph(String idOrShortcode) {
      if (!this.isEnabled() || idOrShortcode == null || idOrShortcode.isBlank()) {
         return "";
      }
      String norm = idOrShortcode.trim().toLowerCase(Locale.ROOT);
      CustomEmojiDef direct = this.emojisById.get(norm);
      if (direct != null) {
         return String.valueOf(direct.codepoint);
      }
      for (CustomEmojiDef def : this.emojisById.values()) {
         if (def.id.equalsIgnoreCase(norm) || def.fullId().equalsIgnoreCase(norm) || def.shortcode.equalsIgnoreCase(norm)) {
            return String.valueOf(def.codepoint);
         }
      }
      return "";
   }

   public String getCustomItemId(ItemStack item) {
      if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
         return null;
      }
      ItemMeta meta = item.getItemMeta();
      if (meta == null) {
         return null;
      }
      return meta.getPersistentDataContainer().get(this.itemIdKey, PersistentDataType.STRING);
   }

   public CustomContentDef getDefinition(String idInput) {
      if (idInput == null || idInput.isBlank()) {
         return null;
      }
      String low = idInput.trim().toLowerCase(Locale.ROOT);
      CustomContentDef exact = this.items.get(low);
      if (exact != null) {
         return exact;
      }
      if (!low.contains(":")) {
         for (CustomContentDef def : this.items.values()) {
            if (def.id.equalsIgnoreCase(low)) {
               return def;
            }
         }
      }
      return null;
   }

   public int getLoadedItemCount() {
      return this.items.size();
   }

   public int getLoadedEmojiCount() {
      return this.emojisById.size();
   }

   // -------------------------------------------------------------------------
   // Content Loading & ItemStack Creation
   // -------------------------------------------------------------------------

   private void loadAllContents() {
      this.items.clear();
      this.emojisById.clear();
      this.emojiShortcodes.clear();
      if (!this.contentsDir.isDirectory()) {
         return;
      }
      File[] nsDirs = this.contentsDir.listFiles(File::isDirectory);
      if (nsDirs == null) {
         return;
      }
      for (File nsDir : nsDirs) {
         String ns = ItemsAdderPackBuilder.sanitizeKey(nsDir.getName());
         if (ns.isEmpty()) {
            continue;
         }
         File itemsYml = new File(nsDir, "items.yml");
         if (itemsYml.isFile()) {
            this.loadItemsFromYaml(ns, itemsYml);
         }
         File emojisYml = new File(nsDir, "emojis.yml");
         if (emojisYml.isFile()) {
            this.loadEmojisFromYaml(ns, emojisYml);
         }
      }
      this.plugin.getLogger().info("[ItemsAdder] Geladen: " + this.items.size() + " Custom-Inhalte & " + this.emojisById.size() + " Emojis/Icons.");
   }

   private void loadItemsFromYaml(String namespace, File file) {
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
      ConfigurationSection sec = yaml.getConfigurationSection("items");
      if (sec == null) {
         return;
      }
      for (String rawId : sec.getKeys(false)) {
         ConfigurationSection s = sec.getConfigurationSection(rawId);
         if (s == null) {
            continue;
         }
         String id = ItemsAdderPackBuilder.sanitizeKey(rawId);
         String kind = s.getString("type", "ITEM").trim().toUpperCase(Locale.ROOT);
         if (!kind.equals("ITEM") && !kind.equals("BLOCK") && !kind.equals("FURNITURE")) {
            kind = "ITEM";
         }
         Material baseMat = Material.matchMaterial(s.getString("material", "PAPER").trim());
         if (baseMat == null || baseMat.isAir()) {
            baseMat = Material.PAPER;
         }
         Material placeBlock = Material.matchMaterial(s.getString("base-block", kind.equals("BLOCK") ? "STONE" : "BARRIER").trim());
         if (placeBlock == null || !placeBlock.isBlock()) {
            placeBlock = kind.equals("BLOCK") ? Material.STONE : Material.BARRIER;
         }

         String displayName = s.getString("display-name", "&f" + id);
         String texture = s.getString("texture", id + ".png");
         String modelFile = s.getString("model", "");
         List<String> lore = s.getStringList("lore");
         boolean unbreakable = s.getBoolean("unbreakable", false);
         double attackDamage = s.getDouble("attack-damage", -1.0);
         int cooldownSec = Math.max(0, s.getInt("cooldown-seconds", 0));
         boolean consumeOnUse = s.getBoolean("consume-on-use", false);
         List<String> actions = s.getStringList("right-click-actions");
         boolean sittable = s.getBoolean("sittable", false);
         double seatYOffset = s.getDouble("seat-y-offset", 0.4);
         float displayScale = (float) Math.max(0.25, Math.min(4.0, s.getDouble("display-scale", kind.equals("BLOCK") ? 1.005 : 1.0)));

         Map<String, Integer> enchants = new LinkedHashMap<>();
         ConfigurationSection eSec = s.getConfigurationSection("enchantments");
         if (eSec != null) {
            for (String eKey : eSec.getKeys(false)) {
               int lvl = Math.max(1, eSec.getInt(eKey, 1));
               enchants.put(eKey.toLowerCase(Locale.ROOT), lvl);
            }
         }

         RecipeDef recipe = parseRecipeDef(s.getConfigurationSection("recipe"));
         CustomContentDef def = new CustomContentDef(
            namespace, id, kind, baseMat, placeBlock, displayName, texture, modelFile, lore,
            unbreakable, attackDamage, cooldownSec, consumeOnUse, actions,
            sittable, seatYOffset, displayScale, enchants, recipe
         );
         this.items.put(def.fullId(), def);
      }
   }

   private static RecipeDef parseRecipeDef(ConfigurationSection rSec) {
      if (rSec == null) {
         return null;
      }
      String rType = rSec.getString("type", "SHAPED").trim().toUpperCase(Locale.ROOT);
      if ("SHAPELESS".equals(rType)) {
         List<String> ing = rSec.getStringList("ingredients");
         if (ing.isEmpty()) {
            return null;
         }
         return new RecipeDef(false, List.of(), Map.of(), ing);
      }
      List<String> shape = rSec.getStringList("shape");
      ConfigurationSection iSec = rSec.getConfigurationSection("ingredients");
      if (shape.isEmpty() || iSec == null) {
         return null;
      }
      Map<Character, String> map = new LinkedHashMap<>();
      for (String k : iSec.getKeys(false)) {
         if (k != null && !k.isEmpty()) {
            map.put(k.charAt(0), iSec.getString(k, "AIR"));
         }
      }
      return map.isEmpty() ? null : new RecipeDef(true, shape, map, List.of());
   }

   private void loadEmojisFromYaml(String namespace, File file) {
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
      ConfigurationSection sec = yaml.getConfigurationSection("emojis");
      if (sec == null) {
         return;
      }
      int autoCode = 0xE200;
      for (String rawId : sec.getKeys(false)) {
         ConfigurationSection s = sec.getConfigurationSection(rawId);
         if (s == null) {
            continue;
         }
         String id = ItemsAdderPackBuilder.sanitizeKey(rawId);
         String shortcode = s.getString("shortcode", ":" + id + ":").trim();
         String texture = s.getString("texture", id + ".png");
         int ascent = s.getInt("ascent", 7);
         int height = Math.max(4, Math.min(32, s.getInt("height", 9)));
         String rawHex = s.getString("unicode", "");
         char cp;
         try {
            cp = (char) Integer.parseInt(rawHex.replace("\\u", "").replace("0x", "").trim(), 16);
         } catch (Exception ex) {
            cp = (char) (autoCode++);
         }
         CustomEmojiDef def = new CustomEmojiDef(namespace, id, shortcode, cp, texture, ascent, height);
         this.emojisById.put(def.fullId(), def);
         if (!shortcode.isEmpty()) {
            this.emojiShortcodes.put(shortcode, cp);
         }
      }
   }

   @SuppressWarnings("deprecation")
   public ItemStack createItemStack(CustomContentDef def, int amount) {
      int safeAmount = Math.max(1, Math.min(64, amount));
      ItemStack stack = new ItemStack(def.baseMaterial, safeAmount);
      ItemMeta meta = stack.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(color(def.displayName));
         if (!def.lore.isEmpty()) {
            List<String> colored = new ArrayList<>(def.lore.size());
            for (String line : def.lore) {
               colored.add(color(line));
            }
            meta.setLore(colored);
         }
         if (def.unbreakable) {
            meta.setUnbreakable(true);
         }
         // Modernes Paper 1.21.4+/26.3 ItemModel nur setzen, wenn Pack aktiv oder explizit "always" (verhindert pink-schwarze Missing-Texturen!)
         if (this.shouldApplyCustomItemModel(def)) {
            try {
               meta.setItemModel(new NamespacedKey(def.namespace, def.id));
            } catch (Throwable ignored) {
            }
         }
         for (Map.Entry<String, Integer> ench : def.enchantments.entrySet()) {
            Enchantment e = Registry.ENCHANTMENT.get(NamespacedKey.minecraft(ench.getKey()));
            if (e != null) {
               meta.addEnchant(e, ench.getValue(), true);
            }
         }
         if (def.attackDamage > 0.0) {
            try {
               NamespacedKey modKey = new NamespacedKey(this.plugin, "ia_dmg_" + def.namespace + "_" + def.id);
               meta.addAttributeModifier(
                  Attribute.ATTACK_DAMAGE,
                  new AttributeModifier(modKey, def.attackDamage, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND)
               );
            } catch (Throwable ignored) {
            }
         }
         meta.getPersistentDataContainer().set(this.itemIdKey, PersistentDataType.STRING, def.fullId());
         stack.setItemMeta(meta);
      }
      return stack;
   }

   private boolean shouldApplyCustomItemModel(CustomContentDef def) {
      if (def == null) {
         return false;
      }
      boolean hasCustomVisual = (def.texture != null && !def.texture.isBlank()) || (def.modelFile != null && !def.modelFile.isBlank());
      if (!hasCustomVisual) {
         return false;
      }
      String mode = this.config == null ? "auto" : this.config.getString("resource-pack.apply-custom-models", "auto");
      if ("always".equalsIgnoreCase(mode)) {
         return true;
      }
      if ("never".equalsIgnoreCase(mode)) {
         return false;
      }
      return !this.resolveActivePackUrl().isBlank();
   }

   /** Reine, testbare Seitenberechnung für mehrseitige Katalog-Ansichten. */
   public static int calculateTotalPages(int totalEntries, int perPage) {
      int safePerPage = Math.max(1, perPage);
      return Math.max(1, (Math.max(0, totalEntries) + safePerPage - 1) / safePerPage);
   }

   /** Reine, testbare Seitenscheibe (0-basierte Seite). */
   public static <T> List<T> slicePage(List<T> all, int page, int perPage) {
      if (all == null || all.isEmpty()) {
         return List.of();
      }
      int safePerPage = Math.max(1, perPage);
      int totalPages = calculateTotalPages(all.size(), safePerPage);
      int safePage = Math.max(0, Math.min(page, totalPages - 1));
      int start = safePage * safePerPage;
      int end = Math.min(all.size(), start + safePerPage);
      return all.subList(start, end);
   }

   // -------------------------------------------------------------------------
   // Custom Crafting Recipes
   // -------------------------------------------------------------------------

   private void registerAllRecipes() {
      this.unregisterAllRecipes();
      for (CustomContentDef def : this.items.values()) {
         if (def.recipe == null) {
            continue;
         }
         NamespacedKey key = new NamespacedKey(this.plugin, "ia_recipe_" + def.namespace + "_" + def.id);
         try {
            Bukkit.removeRecipe(key);
         } catch (Throwable ignored) {
         }
         ItemStack result = this.createItemStack(def, 1);
         if (def.recipe.shaped) {
            ShapedRecipe recipe = new ShapedRecipe(key, result);
            recipe.shape(def.recipe.shape.toArray(new String[0]));
            boolean valid = true;
            for (Map.Entry<Character, String> ing : def.recipe.shapedIngredients.entrySet()) {
               Material m = Material.matchMaterial(ing.getValue());
               if (m == null || m.isAir()) {
                  valid = false;
                  break;
               }
               recipe.setIngredient(ing.getKey(), m);
            }
            if (valid && Bukkit.addRecipe(recipe)) {
               this.registeredRecipeKeys.add(key);
            }
         } else {
            ShapelessRecipe recipe = new ShapelessRecipe(key, result);
            boolean valid = true;
            for (String matName : def.recipe.shapelessIngredients) {
               Material m = Material.matchMaterial(matName);
               if (m == null || m.isAir()) {
                  valid = false;
                  break;
               }
               recipe.addIngredient(m);
            }
            if (valid && Bukkit.addRecipe(recipe)) {
               this.registeredRecipeKeys.add(key);
            }
         }
      }
   }

   private void unregisterAllRecipes() {
      for (NamespacedKey key : this.registeredRecipeKeys) {
         try {
            Bukkit.removeRecipe(key);
         } catch (Throwable ignored) {
         }
      }
      this.registeredRecipeKeys.clear();
   }

   // -------------------------------------------------------------------------
   // Resource Pack Builder & Optional Java-21 HTTP Self-Host
   // -------------------------------------------------------------------------

   private int processPendingImports(CommandSender notifySender) {
      if (!this.importDir.isDirectory()) {
         return 0;
      }
      File[] zips = this.importDir.listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".zip"));
      if (zips == null || zips.length == 0) {
         return 0;
      }
      int totalExtracted = 0;
      for (File zip : zips) {
         try {
            int extracted = ItemsAdderPackBuilder.extractPackZipToFolder(zip, this.basePackDir);
            totalExtracted += extracted;
            this.plugin.getLogger().info("[ItemsAdder] Resource-Pack '" + zip.getName() + "' erfolgreich nach features/itemsadder/pack/ entpackt (" + extracted + " Dateien).");
            if (notifySender != null) {
               this.send(notifySender, "&aResource-Pack &e" + zip.getName() + " &awurde nach &ffeatures/itemsadder/pack/ &aentpackt (&e" + extracted + " Dateien&a) und ist dort direkt bearbeitbar!");
            }
            // Import-ZIP nach erfolgreichem Entpacken entfernen, damit spätere Änderungen in pack/ niemals überschrieben werden!
            Files.deleteIfExists(zip.toPath());
         } catch (IOException ex) {
            this.plugin.getLogger().warning("[ItemsAdder] Import-ZIP '" + zip.getName() + "' konnte nicht entpackt werden: " + ex.getMessage());
         }
      }
      return totalExtracted;
   }

   public ItemsAdderPackBuilder.PackBuildResult rebuildPackZip() throws IOException {
      this.basePackFileCount = ItemsAdderPackBuilder.countBasePackFiles(this.basePackDir);
      List<ItemsAdderPackBuilder.PackItemEntry> packItems = new ArrayList<>();
      for (CustomContentDef d : this.items.values()) {
         packItems.add(new ItemsAdderPackBuilder.PackItemEntry(
            d.namespace, d.id, d.kind, d.baseMaterial.name(), d.texture, d.modelFile
         ));
      }
      List<ItemsAdderPackBuilder.PackEmojiEntry> packEmojis = new ArrayList<>();
      for (CustomEmojiDef e : this.emojisById.values()) {
         packEmojis.add(new ItemsAdderPackBuilder.PackEmojiEntry(
            e.namespace, e.id, e.shortcode, e.codepoint, e.texture, e.ascent, e.height
         ));
      }
      ItemsAdderPackBuilder.PackBuildResult result = ItemsAdderPackBuilder.buildPackZip(
         this.contentsDir, this.basePackDir, this.outputZipFile, packItems, packEmojis
      );
      this.lastPackResult = result;
      return result;
   }

   public String resolveActivePackUrl() {
      String external = this.config.getString("resource-pack.external-url", "");
      if (external != null && !external.isBlank()) {
         return external.trim();
      }
      if (this.config.getBoolean("resource-pack.self-host.enabled", false)) {
         String host = this.config.getString("resource-pack.self-host.public-host", "127.0.0.1").trim();
         int port = this.config.getInt("resource-pack.self-host.port", 8163);
         String path = this.config.getString("resource-pack.self-host.path", "/greenattack-pack.zip").trim();
         if (!path.startsWith("/")) {
            path = "/" + path;
         }
         String ver = this.lastPackResult != null ? ("?v=" + this.lastPackResult.sha1Hex().substring(0, 10)) : "";
         return "http://" + host + ":" + port + path + ver;
      }
      if (this.config.getBoolean("resource-pack.auto-host.enabled", true)
         && this.cachedAutoHostUrl != null && !this.cachedAutoHostUrl.isBlank()) {
         return this.cachedAutoHostUrl;
      }
      return "";
   }

   private boolean usesAutoHost() {
      String external = this.config.getString("resource-pack.external-url", "");
      if (external != null && !external.isBlank()) {
         return false;
      }
      if (this.config.getBoolean("resource-pack.self-host.enabled", false)) {
         return false;
      }
      return this.config.getBoolean("resource-pack.auto-host.enabled", true);
   }

   private void publishAndOptionallyPushPack(ItemsAdderPackBuilder.PackBuildResult res, boolean pushToOnline, CommandSender notifySender) {
      if (res == null) {
         return;
      }
      boolean hasContent = !this.items.isEmpty() || !this.emojisById.isEmpty() || this.basePackFileCount > 0;
      if (!hasContent) {
         return;
      }
      if (this.usesAutoHost() && ItemsAdderPackBuilder.shouldReuploadPack(this.cachedAutoHostSha1, this.cachedAutoHostUrl, this.cachedAutoHostExpiresAtMs, System.currentTimeMillis(), res.sha1Hex())) {
         if ("primary".equals(this.getSyncRole())) {
            this.pushSyncToDatabaseAsync();
         }
         this.uploadPackAsync(res, pushToOnline, notifySender);
      } else {
         if ("primary".equals(this.getSyncRole())) {
            this.pushSyncToDatabaseAsync();
         }
         if (pushToOnline && this.config.getBoolean("resource-pack.auto-apply-on-reload", true)) {
            this.pushPackToAllOnlinePlayers();
         }
      }
   }

   private void uploadPackAsync(ItemsAdderPackBuilder.PackBuildResult res, boolean pushToOnline, CommandSender notifySender) {
      if (!this.plugin.isEnabled() || this.uploadInProgress) {
         return;
      }
      this.uploadInProgress = true;
      if (notifySender != null) {
         this.send(notifySender, this.formattedText(
            "messages.autohost-uploading",
            "&7Lade neues Resource-Pack automatisch hoch (&e%size%&7)...",
            "%size%", formatBytes(res.sizeBytes())
         ));
      }
      String configuredEndpoint = this.config.getString("resource-pack.auto-host.endpoint", "https://catbox.moe/user/api.php").trim();
      String userhash = this.config.getString("resource-pack.auto-host.userhash", "").trim();
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try {
            byte[] zipBytes = Files.readAllBytes(res.zipFile().toPath());
            HttpClient client = HttpClient.newBuilder()
               .connectTimeout(Duration.ofSeconds(15))
               .followRedirects(HttpClient.Redirect.NORMAL)
               .build();

            record UploadTarget(String label, String url, String fileField, Map<String, String> fields, long ttlMs) {}
            List<UploadTarget> targets = new ArrayList<>();
            boolean isDefaultCatbox = configuredEndpoint == null || configuredEndpoint.isBlank()
               || configuredEndpoint.toLowerCase(Locale.ROOT).contains("catbox.moe");
            // 1. Benutzerdefinierter Custom-Endpoint hat Vorrang (falls vom Admin explizit geändert)
            if (!isDefaultCatbox) {
               targets.add(new UploadTarget("Custom-Host", configuredEndpoint, "file", Map.of(), 0L));
            }
            // 2. tmpfile.link (bis 100 MB, direkter Roh-ZIP-Download, akzeptiert Server-/Datacenter-IPs, automatischer Refresh alle 5 Tage!)
            targets.add(new UploadTarget("tmpfile.link", "https://tmpfile.link/api/upload", "file", Map.of(), 5L * 24L * 3600L * 1000L));
            // 3. Catbox (dauerhaft, falls nicht von Server-IP geblockt oder userhash konfiguriert)
            {
               String catUrl = (configuredEndpoint != null && !configuredEndpoint.isBlank() && isDefaultCatbox)
                  ? configuredEndpoint : "https://catbox.moe/user/api.php";
               Map<String, String> f = new LinkedHashMap<>();
               f.put("reqtype", "fileupload");
               if (!userhash.isBlank()) {
                  f.put("userhash", userhash);
               }
               targets.add(new UploadTarget("Catbox", catUrl, "fileToUpload", f, 0L));
            }
            // 4. envs.sh (direkter binärer Download bis 2 MiB, 20 Tage TTL)
            targets.add(new UploadTarget("envs.sh", "https://envs.sh", "file", Map.of(), 20L * 24L * 3600L * 1000L));
            // 5. Litterbox (72h direkter application/zip Download, automatischer Refresh nach 60h)
            targets.add(new UploadTarget("Litterbox", "https://litterbox.catbox.moe/resources/internals/api.php", "fileToUpload", Map.of("reqtype", "fileupload", "time", "72h"), 60L * 3600L * 1000L));

            String uploadedUrl = null;
            String usedProvider = "";
            long expiresAtMs = 0L;
            List<String> errors = new ArrayList<>();

            for (UploadTarget target : targets) {
               try {
                  String boundary = "----GreenAttackPack" + System.nanoTime();
                  byte[] body = ItemsAdderPackBuilder.buildMultipartUploadBody(boundary, target.fileField(), "greenattack-pack.zip", zipBytes, target.fields());
                  HttpRequest request = HttpRequest.newBuilder()
                     .uri(URI.create(target.url()))
                     .timeout(Duration.ofSeconds(60))
                     .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                     .header("User-Agent", "curl/8.5.0")
                     .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                     .build();
                  HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                  String candidate = (response.statusCode() >= 200 && response.statusCode() < 300)
                     ? ItemsAdderPackBuilder.parseAutoHostResponseUrl(response.body())
                     : null;
                  if (candidate == null) {
                     errors.add(target.label() + ": HTTP " + response.statusCode() + " " + (response.body() == null ? "" : response.body().trim()));
                     continue;
                  }
                  // Verifiziere per HEAD, dass echte ZIP-/Binärdaten und keine HTML-Seite geliefert werden!
                  HttpRequest headReq = HttpRequest.newBuilder()
                     .uri(URI.create(candidate))
                     .timeout(Duration.ofSeconds(12))
                     .header("User-Agent", "Minecraft-Java/1.21")
                     .method("HEAD", HttpRequest.BodyPublishers.noBody())
                     .build();
                  HttpResponse<Void> headRes = client.send(headReq, HttpResponse.BodyHandlers.discarding());
                  String ct = headRes.headers().firstValue("content-type").orElse("");
                  if (headRes.statusCode() >= 200 && headRes.statusCode() < 300 && ItemsAdderPackBuilder.isDirectBinaryContentType(ct)) {
                     uploadedUrl = candidate;
                     usedProvider = target.label();
                     expiresAtMs = target.ttlMs() > 0L ? (System.currentTimeMillis() + target.ttlMs()) : 0L;
                     break;
                  }
                  errors.add(target.label() + ": Kein direkter ZIP-Download (" + headRes.statusCode() + " " + ct + ")");
               } catch (Throwable t) {
                  errors.add(target.label() + ": " + t.getMessage());
               }
            }

            if (uploadedUrl == null) {
               throw new IOException(String.join(" | ", errors));
            }
            this.cachedAutoHostSha1 = res.sha1Hex();
            this.cachedAutoHostUrl = uploadedUrl;
            this.cachedAutoHostExpiresAtMs = expiresAtMs;
            this.savePackCache();
            if ("primary".equals(this.getSyncRole())) {
               this.pushSyncToDatabaseNow();
            }
            this.plugin.getLogger().info("[ItemsAdder] Resource-Pack automatisch gehostet via " + usedProvider + ": " + uploadedUrl + " (SHA-1: " + res.sha1Hex().substring(0, 12) + ")");

            if (this.plugin.isEnabled()) {
               String finalProvider = usedProvider;
               Bukkit.getScheduler().runTask(this.plugin, () -> {
                  if (notifySender != null) {
                     this.send(notifySender, this.formattedText(
                        "messages.autohost-ready",
                        "&aResource-Pack ist live (&e" + finalProvider + "&a)! &7Alle Online-Spieler erhalten das Update automatisch."
                     ));
                  }
                  if (pushToOnline || this.config.getBoolean("resource-pack.auto-apply-on-reload", true)) {
                     this.pushPackToAllOnlinePlayers();
                  }
               });
            }
         } catch (Throwable ex) {
            this.plugin.getLogger().warning("[ItemsAdder] Auto-Host Upload fehlgeschlagen: " + ex.getMessage());
            if (this.plugin.isEnabled() && notifySender != null) {
               Bukkit.getScheduler().runTask(this.plugin, () -> this.send(notifySender, this.formattedText(
                  "messages.autohost-failed",
                  "&cAuto-Host Upload fehlgeschlagen: &e%error%",
                  "%error%", ex.getMessage() == null ? "Unbekannter Fehler" : ex.getMessage()
               )));
            }
         } finally {
            this.uploadInProgress = false;
         }
      });
   }

   public int pushPackToAllOnlinePlayers() {
      String url = this.resolveActivePackUrl();
      if (!ItemsAdderPackBuilder.shouldSendPackToPlayers(this.items.size(), this.emojisById.size(), this.basePackFileCount, url)) {
         return 0;
      }
      int sent = 0;
      for (Player online : Bukkit.getOnlinePlayers()) {
         if (this.sendPackToPlayer(online)) {
            sent++;
         }
      }
      return sent;
   }

   private synchronized void loadPackCache() {
      if (!this.packCacheFile.isFile()) {
         return;
      }
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(this.packCacheFile);
      this.cachedAutoHostSha1 = yaml.getString("sha1", "");
      this.cachedAutoHostUrl = yaml.getString("url", "");
      this.cachedAutoHostExpiresAtMs = yaml.getLong("expires-at", 0L);
   }

   private synchronized void savePackCache() {
      YamlConfiguration yaml = new YamlConfiguration();
      yaml.set("sha1", this.cachedAutoHostSha1);
      yaml.set("url", this.cachedAutoHostUrl);
      yaml.set("expires-at", this.cachedAutoHostExpiresAtMs);
      yaml.set("updated-at", System.currentTimeMillis());
      try {
         File parent = this.packCacheFile.getParentFile();
         if (parent != null && !parent.exists()) {
            parent.mkdirs();
         }
         yaml.save(this.packCacheFile);
      } catch (IOException ignored) {
      }
   }

   private void startHttpServerIfConfigured() {
      this.stopHttpServer();
      if (!this.isEnabled() || !this.config.getBoolean("resource-pack.self-host.enabled", false)) {
         return;
      }
      String bindHost = this.config.getString("resource-pack.self-host.bind-host", "0.0.0.0").trim();
      int port = Math.max(1024, Math.min(65535, this.config.getInt("resource-pack.self-host.port", 8163)));
      String path = this.config.getString("resource-pack.self-host.path", "/greenattack-pack.zip").trim();
      if (!path.startsWith("/")) {
         path = "/" + path;
      }
      try {
         HttpServer server = HttpServer.create(new InetSocketAddress(bindHost, port), 0);
         server.createContext(path, exchange -> {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod()) && !"HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
               exchange.sendResponseHeaders(405, -1);
               exchange.close();
               return;
            }
            if (!this.outputZipFile.isFile()) {
               exchange.sendResponseHeaders(404, -1);
               exchange.close();
               return;
            }
            byte[] bytes = Files.readAllBytes(this.outputZipFile.toPath());
            exchange.getResponseHeaders().set("Content-Type", "application/zip");
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
            if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
               exchange.sendResponseHeaders(200, -1);
            } else {
               exchange.sendResponseHeaders(200, bytes.length);
               try (OutputStream os = exchange.getResponseBody()) {
                  os.write(bytes);
               }
            }
            exchange.close();
         });
         server.setExecutor(Executors.newFixedThreadPool(2));
         server.start();
         this.httpServer = server;
         this.plugin.getLogger().info("[ItemsAdder] Interner Resource-Pack-Server aktiv auf " + bindHost + ":" + port + path);
      } catch (IOException ex) {
         this.plugin.getLogger().warning("[ItemsAdder] Interner HTTP-Server konnte nicht gestartet werden (Port " + port + "): " + ex.getMessage());
      }
   }

   private void stopHttpServer() {
      if (this.httpServer != null) {
         try {
            this.httpServer.stop(0);
         } catch (Throwable ignored) {
         }
         this.httpServer = null;
      }
   }

   // -------------------------------------------------------------------------
   // Cross-Server MySQL/MariaDB Sync (Primary e.g. Lobby -> Replica e.g. SMP)
   // -------------------------------------------------------------------------

   public String getSyncRole() {
      if (this.config == null || !this.config.getBoolean("sync.enabled", true)) {
         return "standalone";
      }
      String raw = this.config.getString("sync.role", "standalone");
      if (raw == null) {
         return "standalone";
      }
      String low = raw.trim().toLowerCase(Locale.ROOT);
      if ("primary".equals(low) || "master".equals(low)) {
         return "primary";
      }
      if ("replica".equals(low) || "slave".equals(low) || "client".equals(low)) {
         return "replica";
      }
      return "standalone";
   }

   private String getSyncTableName() {
      String pref = this.config.getString("sync.table-prefix", "ga_");
      if (pref == null || !pref.matches("[A-Za-z0-9_]+")) {
         pref = "ga_";
      }
      return pref + "itemsadder_sync";
   }

   private Connection openSyncConnection() throws SQLException {
      if (this.config.getBoolean("sync.use-mpb-database", true)) {
         MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
         if (mpb != null) {
            try {
               return mpb.openKontoConnection();
            } catch (SQLException ignored) {
            }
         }
         HomeFeature home = this.plugin.getHomeFeature();
         if (home != null) {
            try {
               return home.openSharedDatabaseConnection();
            } catch (SQLException ignored) {
            }
         }
      }
      String host = this.config.getString("sync.database.host", "127.0.0.1");
      int port = this.config.getInt("sync.database.port", 3306);
      String db = this.config.getString("sync.database.database", "minecraft");
      String user = this.config.getString("sync.database.username", "root");
      String pass = this.config.getString("sync.database.password", "");
      boolean ssl = this.config.getBoolean("sync.database.use-ssl", false);
      String url = "jdbc:mysql://" + host + ":" + port + "/" + db + "?useSSL=" + ssl + "&allowPublicKeyRetrieval=true&autoReconnect=true";
      return ResilientJdbc.getConnection(url, user, pass);
   }

   private void initSyncSchemaAsync() {
      if (!this.plugin.isEnabled()) {
         return;
      }
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, this::ensureSyncSchemaNow);
   }

   private void ensureSyncSchemaNow() {
      try (Connection conn = this.openSyncConnection(); Statement st = conn.createStatement()) {
         st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + this.getSyncTableName() + "` ("
            + "`id` VARCHAR(32) PRIMARY KEY,"
            + "`revision` BIGINT NOT NULL DEFAULT 0,"
            + "`pack_url` VARCHAR(512) NOT NULL DEFAULT '',"
            + "`pack_sha1` VARCHAR(64) NOT NULL DEFAULT '',"
            + "`base_pack_files` INT NOT NULL DEFAULT 0,"
            + "`contents_json` LONGTEXT NOT NULL,"
            + "`updated_at` BIGINT NOT NULL DEFAULT 0)");
      } catch (SQLException ex) {
         this.plugin.getLogger().warning("[ItemsAdder-Sync] DB-Schema konnte nicht initialisiert werden: " + ex.getMessage());
      }
   }

   private void startReplicaPollTask() {
      this.stopSyncTask();
      if (!this.isEnabled() || !"replica".equals(this.getSyncRole())) {
         return;
      }
      long intervalTicks = Math.max(2L, this.config.getLong("sync.poll-interval-seconds", 5L)) * 20L;
      this.syncPollTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this.plugin, () -> this.pullSyncFromDatabaseNow(false, null), intervalTicks, intervalTicks);
   }

   private void startPrimaryRefreshTask() {
      if (this.primaryRefreshTask != null) {
         this.primaryRefreshTask.cancel();
         this.primaryRefreshTask = null;
      }
      if (!this.isEnabled() || !this.usesAutoHost()) {
         return;
      }
      // Prüft alle 6 Stunden im Hintergrund, ob der Auto-Host-Link vor Ablauf (z. B. 5 Tage bei tmpfile.link) erneuert werden muss
      long sixHoursTicks = 6L * 3600L * 20L;
      this.primaryRefreshTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this.plugin, () -> {
         ItemsAdderPackBuilder.PackBuildResult res = this.lastPackResult;
         if (res != null && res.zipFile().isFile() && this.usesAutoHost()
            && ItemsAdderPackBuilder.shouldReuploadPack(this.cachedAutoHostSha1, this.cachedAutoHostUrl, this.cachedAutoHostExpiresAtMs, System.currentTimeMillis(), res.sha1Hex())) {
            this.uploadPackAsync(res, false, null);
         }
      }, sixHoursTicks, sixHoursTicks);
   }

   private void stopSyncTask() {
      if (this.syncPollTask != null) {
         this.syncPollTask.cancel();
         this.syncPollTask = null;
      }
      if (this.primaryRefreshTask != null) {
         this.primaryRefreshTask.cancel();
         this.primaryRefreshTask = null;
      }
   }

   public static String serializeContentsFolderToJson(File contentsRoot) {
      Map<String, String> filesMap = new LinkedHashMap<>();
      if (contentsRoot != null && contentsRoot.isDirectory()) {
         File[] nsDirs = contentsRoot.listFiles(File::isDirectory);
         if (nsDirs != null) {
            for (File nsDir : nsDirs) {
               String ns = ItemsAdderPackBuilder.sanitizeKey(nsDir.getName());
               if (ns.isEmpty()) {
                  continue;
               }
               for (String fname : List.of("items.yml", "emojis.yml")) {
                  File f = new File(nsDir, fname);
                  if (f.isFile()) {
                     try {
                        filesMap.put(ns + "/" + fname, Files.readString(f.toPath()));
                     } catch (IOException ignored) {
                     }
                  }
               }
            }
         }
      }
      return new Gson().toJson(filesMap);
   }

   public static Map<String, String> deserializeContentsJson(String json) {
      if (json == null || json.isBlank()) {
         return Map.of();
      }
      try {
         Map<String, String> parsed = new Gson().fromJson(json, new TypeToken<Map<String, String>>() {}.getType());
         return parsed == null ? Map.of() : parsed;
      } catch (Throwable ex) {
         return Map.of();
      }
   }

   private void pushSyncToDatabaseAsync() {
      if (!this.plugin.isEnabled() || !"primary".equals(this.getSyncRole())) {
         return;
      }
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, this::pushSyncToDatabaseNow);
   }

   private void pushSyncToDatabaseNow() {
      if (!"primary".equals(this.getSyncRole())) {
         return;
      }
      this.ensureSyncSchemaNow();
      long rev = System.currentTimeMillis();
      String url = this.resolveActivePackUrl();
      String externalUrl = this.config.getString("resource-pack.external-url", "");
      String sha1 = (externalUrl != null && !externalUrl.isBlank())
         ? this.config.getString("resource-pack.external-sha1", "").trim()
         : (this.lastPackResult != null ? this.lastPackResult.sha1Hex() : this.cachedAutoHostSha1);
      String contentsJson = serializeContentsFolderToJson(this.contentsDir);
      try (Connection conn = this.openSyncConnection();
           PreparedStatement ps = conn.prepareStatement(
              "REPLACE INTO `" + this.getSyncTableName() + "` (id, revision, pack_url, pack_sha1, base_pack_files, contents_json, updated_at) VALUES ('main', ?, ?, ?, ?, ?, ?)")) {
         ps.setLong(1, rev);
         ps.setString(2, url == null ? "" : url);
         ps.setString(3, sha1 == null ? "" : sha1);
         ps.setInt(4, this.basePackFileCount);
         ps.setString(5, contentsJson);
         ps.setLong(6, rev);
         ps.executeUpdate();
         this.lastSyncedRevision = rev;
         this.plugin.getLogger().info("[ItemsAdder-Sync] Primary-Update in DB geschrieben (Revision " + rev + ", Pack-URL aktiv: " + (!url.isBlank()) + ").");
      } catch (SQLException ex) {
         this.plugin.getLogger().warning("[ItemsAdder-Sync] Primary-Push fehlgeschlagen: " + ex.getMessage());
      }
   }

   private void pullSyncFromDatabaseAsync(boolean forceApply, CommandSender notifySender) {
      if (!this.plugin.isEnabled()) {
         return;
      }
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> this.pullSyncFromDatabaseNow(forceApply, notifySender));
   }

   private void pullSyncFromDatabaseNow(boolean forceApply, CommandSender notifySender) {
      if (!"replica".equals(this.getSyncRole())) {
         return;
      }
      try (Connection conn = this.openSyncConnection();
           PreparedStatement ps = conn.prepareStatement(
              "SELECT revision, pack_url, pack_sha1, base_pack_files, contents_json FROM `" + this.getSyncTableName() + "` WHERE id = 'main'");
           ResultSet rs = ps.executeQuery()) {
         if (!rs.next()) {
            return;
         }
         long rev = rs.getLong(1);
         String remoteUrl = rs.getString(2);
         String remoteSha1 = rs.getString(3);
         int remoteBaseFiles = rs.getInt(4);
         String contentsJson = rs.getString(5);

         if (!forceApply && rev <= this.lastSyncedRevision && remoteSha1 != null && remoteSha1.equalsIgnoreCase(this.cachedAutoHostSha1)) {
            return;
         }

         boolean packChanged = remoteUrl != null && !remoteUrl.isBlank()
            && (!remoteUrl.equals(this.cachedAutoHostUrl) || (remoteSha1 != null && !remoteSha1.equalsIgnoreCase(this.cachedAutoHostSha1)));

         Map<String, String> remoteFiles = deserializeContentsJson(contentsJson);
         for (Map.Entry<String, String> entry : remoteFiles.entrySet()) {
            String rel = entry.getKey().replace('\\', '/');
            if (rel.contains("..") || (!rel.endsWith("/items.yml") && !rel.endsWith("/emojis.yml"))) {
               continue;
            }
            java.nio.file.Path target = this.contentsDir.toPath().resolve(rel).normalize();
            if (target.startsWith(this.contentsDir.toPath().normalize())) {
               Files.createDirectories(target.getParent());
               Files.writeString(target, entry.getValue() == null ? "" : entry.getValue());
            }
         }

         this.lastSyncedRevision = rev;
         this.basePackFileCount = Math.max(this.basePackFileCount, remoteBaseFiles);
         if (remoteUrl != null && !remoteUrl.isBlank()) {
            this.cachedAutoHostUrl = remoteUrl;
            this.cachedAutoHostSha1 = remoteSha1 == null ? "" : remoteSha1;
            this.savePackCache();
         }

         if (this.plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               this.unregisterAllRecipes();
               this.loadAllContents();
               this.registerAllRecipes();
               this.plugin.getLogger().info("[ItemsAdder-Sync] Replica synchronisiert (Revision " + rev + ", " + this.items.size() + " Items, " + this.emojisById.size() + " Emojis).");
               if (notifySender != null) {
                  this.send(notifySender, "&aSync von Primary erfolgreich übernommen! &8(&e" + this.items.size() + " Items &8• &b" + this.emojisById.size() + " Emojis&8)");
               }
               if ((packChanged || forceApply) && this.config.getBoolean("resource-pack.auto-apply-on-reload", true)) {
                  this.pushPackToAllOnlinePlayers();
               }
            });
         }
      } catch (Throwable ex) {
         String err = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
         if (!err.equals(this.lastReplicaSyncError)) {
            this.lastReplicaSyncError = err;
            this.plugin.getLogger().warning("[ItemsAdder-Sync] Replica-Pull fehlgeschlagen: " + err);
         }
      }
   }

   public boolean sendPackToPlayer(Player player) {
      String url = this.resolveActivePackUrl();
      if (url.isBlank()) {
         return false;
      }
      boolean required = this.config.getBoolean("resource-pack.required", false);
      Component prompt = LegacyComponentSerializer.legacySection().deserialize(
         color(this.config.getString("resource-pack.prompt", "&2GreenAttack &8» &7Lade das Custom-Resource-Pack!"))
      );
      String externalUrl = this.config.getString("resource-pack.external-url", "");
      String sha1Hex;
      byte[] sha1;
      if (externalUrl != null && !externalUrl.isBlank()) {
         sha1Hex = this.config.getString("resource-pack.external-sha1", "").trim();
         sha1 = parseHexBytes(sha1Hex);
      } else {
         sha1Hex = this.lastPackResult != null ? this.lastPackResult.sha1Hex() : this.cachedAutoHostSha1;
         sha1 = this.lastPackResult != null ? this.lastPackResult.sha1Bytes() : parseHexBytes(this.cachedAutoHostSha1);
      }
      try {
         if (sha1 != null && sha1.length == 20 && sha1Hex != null && !sha1Hex.isBlank()) {
            player.setResourcePack(UUID.nameUUIDFromBytes(("greenattack-ia-pack:" + sha1Hex).getBytes()), url, sha1, prompt, required);
         } else {
            player.setResourcePack(url, (byte[]) null, prompt, required);
         }
         return true;
      } catch (Throwable ex) {
         this.plugin.getLogger().warning("[ItemsAdder] Resource-Pack konnte nicht an " + player.getName() + " gesendet werden: " + ex.getMessage());
         return false;
      }
   }

   private static byte[] parseHexBytes(String hex) {
      if (hex == null || hex.length() != 40) {
         return null;
      }
      byte[] out = new byte[20];
      try {
         for (int i = 0; i < 20; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
         }
         return out;
      } catch (NumberFormatException ex) {
         return null;
      }
   }

   // -------------------------------------------------------------------------
   // Events: Join Pack, Chat Emojis, Custom Item Abilities, Custom Blocks & Furniture
   // -------------------------------------------------------------------------

   @EventHandler
   public void onPlayerJoin(PlayerJoinEvent event) {
      if (!this.isEnabled() || !this.config.getBoolean("resource-pack.send-on-join", true)) {
         return;
      }
      Player player = event.getPlayer();
      if (!ItemsAdderPackBuilder.shouldSendPackToPlayers(this.items.size(), this.emojisById.size(), this.basePackFileCount, this.resolveActivePackUrl())) {
         return;
      }
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (player.isOnline()) {
            this.sendPackToPlayer(player);
         }
      }, 20L);
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onAsyncChatEmojis(AsyncChatEvent event) {
      if (!this.isEnabled() || !this.config.getBoolean("emojis.chat-replacement", true) || this.emojiShortcodes.isEmpty()) {
         return;
      }
      Player player = event.getPlayer();
      if (this.plugin.isPermissionExplicitlyDenied(player, EMOJI_PERMISSION)) {
         return;
      }
      if (player.isPermissionSet(EMOJI_PERMISSION) && !player.hasPermission(EMOJI_PERMISSION)) {
         return;
      }
      Component msg = event.message();
      for (Map.Entry<String, Character> e : this.emojiShortcodes.entrySet()) {
         msg = msg.replaceText(TextReplacementConfig.builder()
            .matchLiteral(e.getKey())
            .replacement(Component.text(String.valueOf(e.getValue()), NamedTextColor.WHITE))
            .build());
      }
      event.message(msg);
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onCustomBlockPlace(BlockPlaceEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      String fullId = this.getCustomItemId(event.getItemInHand());
      if (fullId == null) {
         return;
      }
      CustomContentDef def = this.items.get(fullId);
      if (def == null) {
         return;
      }
      if (def.kind.equals("ITEM")) {
         // Verhindert, dass ein Custom-Item (z. B. BedWars-Dropper, Crates, Keys) als Vanilla-Block platziert wird
         event.setCancelled(true);
         return;
      }

      Player player = event.getPlayer();
      long now = System.currentTimeMillis();
      Long prevPlace = this.lastBlockPlaceMs.get(player.getUniqueId());
      if (prevPlace != null && (now - prevPlace) < 180L) {
         event.setCancelled(true);
         return;
      }
      this.lastBlockPlaceMs.put(player.getUniqueId(), now);

      Block placed = event.getBlockPlaced();
      BlockPos pos = BlockPos.fromBlock(placed);
      PlacedCustomBlock existing = this.placedBlocks.remove(pos);
      if (existing != null) {
         this.removeDisplayEntity(existing);
      }

      float yaw = snapYawToCardinal(player.getLocation().getYaw() + 180.0f);
      event.setCancelled(true);
      placed.setType(def.baseBlock, false);
      if (player.getGameMode() != org.bukkit.GameMode.CREATIVE) {
         ItemStack hand = event.getHand() == EquipmentSlot.OFF_HAND
            ? player.getInventory().getItemInOffHand()
            : player.getInventory().getItemInMainHand();
         if (hand != null && hand.getAmount() > 0) {
            hand.setAmount(hand.getAmount() - 1);
         }
      }

      UUID displayId = this.spawnBlockDisplay(placed, def, yaw);
      this.placedBlocks.put(pos, new PlacedCustomBlock(pos, def.fullId(), yaw, displayId));
      this.savePlacedBlocksAsync();
      player.playSound(placed.getLocation().add(0.5, 0.5, 0.5), Sound.BLOCK_STONE_PLACE, 0.8f, 1.1f);
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onCustomBlockBreak(BlockBreakEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Block block = event.getBlock();
      BlockPos pos = BlockPos.fromBlock(block);
      PlacedCustomBlock placed = this.placedBlocks.remove(pos);
      if (placed == null) {
         Location center = block.getLocation().add(0.5, 0.5, 0.5);
         for (Entity e : block.getWorld().getNearbyEntities(center, 0.55, 0.55, 0.55)) {
            if (e instanceof ItemDisplay && e.getPersistentDataContainer().has(this.displayMarkerKey, PersistentDataType.STRING)) {
               e.remove();
            }
         }
         return;
      }
      event.setDropItems(false);
      this.removeDisplayEntity(placed);
      this.savePlacedBlocksAsync();
      if (event.getPlayer().getGameMode() != org.bukkit.GameMode.CREATIVE) {
         CustomContentDef def = this.items.get(placed.customId);
         if (def != null) {
            block.getWorld().dropItemNaturally(block.getLocation().add(0.5, 0.5, 0.5), this.createItemStack(def, 1));
         }
      }
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onEntityExplode(EntityExplodeEvent event) {
      event.blockList().removeIf(b -> this.placedBlocks.containsKey(BlockPos.fromBlock(b)));
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onBlockExplode(BlockExplodeEvent event) {
      event.blockList().removeIf(b -> this.placedBlocks.containsKey(BlockPos.fromBlock(b)));
   }

   @EventHandler(priority = EventPriority.NORMAL)
   public void onPlayerInteract(PlayerInteractEvent event) {
      if (!this.isEnabled() || event.getHand() != EquipmentSlot.HAND) {
         return;
      }
      Player player = event.getPlayer();

      // 1. Rechtsklick auf platzierbares Möbelstück -> Hinsetzen!
      if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null
         && this.config.getBoolean("furniture.allow-sitting", true) && !player.isSneaking()) {
         Block clicked = event.getClickedBlock();
         PlacedCustomBlock placed = this.placedBlocks.get(BlockPos.fromBlock(clicked));
         if (placed != null) {
            CustomContentDef def = this.items.get(placed.customId);
            if (def != null && def.sittable) {
               event.setCancelled(true);
               this.sitPlayerOn(player, clicked, def, placed.yaw);
               return;
            }
         }
      }

      // 2. Rechtsklick mit Custom-Item -> Fähigkeiten ausführen!
      if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
         return;
      }
      ItemStack hand = event.getItem();
      String fullId = this.getCustomItemId(hand);
      if (fullId == null) {
         return;
      }
      CustomContentDef def = this.items.get(fullId);
      if (def == null) {
         return;
      }
      // Möbel/Blöcke auf Papier-Basis bei Rechtsklick auf Block selbst platzieren, da PAPER kein nativer Block ist!
      if ((def.kind.equals("FURNITURE") || def.kind.equals("BLOCK"))
         && !def.baseMaterial.isBlock()
         && event.getAction() == Action.RIGHT_CLICK_BLOCK
         && event.getClickedBlock() != null
         && event.getBlockFace() != null) {
         Block targetBlock = event.getClickedBlock().getRelative(event.getBlockFace());
         if (targetBlock.getType().isAir() || targetBlock.isReplaceable()) {
            BlockPlaceEvent placeEvent = new BlockPlaceEvent(
               targetBlock, targetBlock.getState(), event.getClickedBlock(), hand, player, true, EquipmentSlot.HAND
            );
            Bukkit.getPluginManager().callEvent(placeEvent);
            event.setCancelled(true);
         }
         return;
      }

      if (def.rightClickActions.isEmpty()) {
         return;
      }

      event.setCancelled(true);
      if (def.cooldownSeconds > 0) {
         long now = System.currentTimeMillis();
         UUID keyId = UUID.nameUUIDFromBytes((player.getUniqueId() + ":" + def.fullId()).getBytes());
         long until = this.itemUseCooldowns.getOrDefault(keyId, 0L);
         if (now < until) {
            long rem = Math.max(1L, (until - now + 999L) / 1000L);
            this.send(player, this.formattedText(
               "messages.cooldown",
               "&cBitte warte noch &e%seconds%s&c, bevor du &f%item% &cerneut benutzt.",
               "%seconds%", Long.toString(rem),
               "%item%", def.displayName
            ));
            return;
         }
         this.itemUseCooldowns.put(keyId, now + def.cooldownSeconds * 1000L);
      }

      for (String rawAction : def.rightClickActions) {
         this.executeAction(player, rawAction);
      }
      if (def.consumeOnUse && player.getGameMode() != org.bukkit.GameMode.CREATIVE && hand != null) {
         hand.setAmount(hand.getAmount() - 1);
      }
   }

   private void executeAction(Player player, String rawAction) {
      if (rawAction == null || rawAction.isBlank()) {
         return;
      }
      int idx = rawAction.indexOf(':');
      if (idx <= 0) {
         return;
      }
      String type = rawAction.substring(0, idx).trim().toLowerCase(Locale.ROOT);
      String val = rawAction.substring(idx + 1).trim();
      switch (type) {
         case "message" -> this.send(player, val.replace("%player%", player.getName()));
         case "command" -> player.performCommand(val.replace("%player%", player.getName()));
         case "console" -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), val.replace("%player%", player.getName()));
         case "heal" -> {
            try {
               double amount = Double.parseDouble(val);
               var attr = player.getAttribute(Attribute.MAX_HEALTH);
               double maxHp = attr != null ? attr.getValue() : 20.0;
               player.setHealth(Math.min(maxHp, player.getHealth() + amount));
            } catch (NumberFormatException ignored) {
            }
         }
         case "sound" -> {
            try {
               NamespacedKey k = val.contains(":") ? NamespacedKey.fromString(val.toLowerCase(Locale.ROOT)) : NamespacedKey.minecraft(val.toLowerCase(Locale.ROOT));
               Sound s = k != null ? Registry.SOUNDS.get(k) : null;
               if (s != null) {
                  player.playSound(player.getLocation(), s, 0.85f, 1.15f);
               }
            } catch (Throwable ignored) {
            }
         }
         case "potion" -> {
            String[] p = val.split(":");
            if (p.length >= 3) {
               PotionEffectType pet = Registry.POTION_EFFECT_TYPE.get(NamespacedKey.minecraft(p[0].toLowerCase(Locale.ROOT)));
               if (pet != null) {
                  try {
                     int dur = Integer.parseInt(p[1]);
                     int amp = Integer.parseInt(p[2]);
                     player.addPotionEffect(new PotionEffect(pet, Math.max(20, dur), Math.max(0, amp)));
                  } catch (NumberFormatException ignored) {
                  }
               }
            }
         }
         default -> {
         }
      }
   }

   private void sitPlayerOn(Player player, Block block, CustomContentDef def, float yaw) {
      this.removeSeatFor(player.getUniqueId());
      Location seatLoc = block.getLocation().add(0.5, def.seatYOffset, 0.5);
      seatLoc.setYaw(yaw);
      ArmorStand seat = block.getWorld().spawn(seatLoc, ArmorStand.class, as -> {
         as.setVisible(false);
         as.setInvisible(true);
         as.setGravity(false);
         as.setMarker(true);
         as.setSmall(true);
         as.setInvulnerable(true);
         as.setPersistent(false);
         as.getPersistentDataContainer().set(this.seatMarkerKey, PersistentDataType.BYTE, (byte) 1);
      });
      this.activeSeats.put(player.getUniqueId(), seat);
      seat.addPassenger(player);
   }

   @EventHandler
   public void onSeatDismount(EntityDismountEvent event) {
      if (event.getEntity() instanceof Player player && event.getDismounted() instanceof ArmorStand seat
         && seat.getPersistentDataContainer().has(this.seatMarkerKey, PersistentDataType.BYTE)) {
         this.activeSeats.remove(player.getUniqueId());
         Bukkit.getScheduler().runTask(this.plugin, () -> {
            if (seat.isValid()) {
               seat.remove();
            }
            if (player.isOnline()) {
               player.teleport(player.getLocation().add(0.0, 0.6, 0.0));
            }
         });
      }
   }

   @EventHandler
   public void onPlayerQuit(PlayerQuitEvent event) {
      this.removeSeatFor(event.getPlayer().getUniqueId());
   }

   private void removeSeatFor(UUID playerId) {
      ArmorStand seat = this.activeSeats.remove(playerId);
      if (seat != null && seat.isValid()) {
         seat.remove();
      }
   }

   private void removeAllSeats() {
      for (ArmorStand seat : this.activeSeats.values()) {
         if (seat != null && seat.isValid()) {
            seat.remove();
         }
      }
      this.activeSeats.clear();
   }

   private UUID spawnBlockDisplay(Block block, CustomContentDef def, float yaw) {
      Location center = block.getLocation().add(0.5, 0.5, 0.5);
      center.setYaw(yaw);
      ItemStack visual = this.createItemStack(def, 1);
      // Umgebungslicht von den umliegenden Luftblöcken sampeln, damit Displays auf soliden Blöcken nie schwarz wirken!
      int blockLight = 0;
      int skyLight = 15;
      for (int[] off : new int[][]{{0,1,0},{1,0,0},{-1,0,0},{0,0,1},{0,0,-1}}) {
         Block nb = block.getRelative(off[0], off[1], off[2]);
         blockLight = Math.max(blockLight, nb.getLightFromBlocks());
         skyLight = Math.max(skyLight, nb.getLightFromSky());
      }
      final Display.Brightness brightness = new Display.Brightness(Math.min(15, blockLight), Math.min(15, skyLight));
      ItemDisplay display = block.getWorld().spawn(center, ItemDisplay.class, d -> {
         d.setItemStack(visual);
         d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
         d.setTransformation(new Transformation(
            new Vector3f(0f, 0f, 0f),
            new AxisAngle4f(),
            new Vector3f(def.displayScale, def.displayScale, def.displayScale),
            new AxisAngle4f()
         ));
         d.setBrightness(brightness);
         d.setPersistent(true);
         d.getPersistentDataContainer().set(this.displayMarkerKey, PersistentDataType.STRING, def.fullId());
      });
      return display.getUniqueId();
   }

   private void removeDisplayEntity(PlacedCustomBlock placed) {
      if (placed.displayUuid != null) {
         Entity ent = Bukkit.getEntity(placed.displayUuid);
         if (ent != null && ent.isValid()) {
            ent.remove();
            return;
         }
      }
      World w = Bukkit.getWorld(placed.pos.world);
      if (w != null) {
         Location loc = new Location(w, placed.pos.x + 0.5, placed.pos.y + 0.5, placed.pos.z + 0.5);
         for (Entity e : w.getNearbyEntities(loc, 0.8, 0.8, 0.8)) {
            if (e instanceof ItemDisplay && e.getPersistentDataContainer().has(this.displayMarkerKey, PersistentDataType.STRING)) {
               e.remove();
            }
         }
      }
   }

   private void respawnMissingDisplays() {
      for (PlacedCustomBlock placed : this.placedBlocks.values()) {
         World w = Bukkit.getWorld(placed.pos.world);
         if (w == null || !w.isChunkLoaded(placed.pos.x >> 4, placed.pos.z >> 4)) {
            continue;
         }
         Entity existing = placed.displayUuid == null ? null : Bukkit.getEntity(placed.displayUuid);
         if (existing instanceof ItemDisplay id && id.isValid()) {
            if (id.getItemDisplayTransform() != ItemDisplay.ItemDisplayTransform.NONE) {
               id.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            }
         } else {
            CustomContentDef def = this.items.get(placed.customId);
            if (def != null) {
               placed.displayUuid = this.spawnBlockDisplay(w.getBlockAt(placed.pos.x, placed.pos.y, placed.pos.z), def, placed.yaw);
            }
         }
      }
   }

   public static float snapYawToCardinal(float yaw) {
      float normalized = ((yaw % 360.0f) + 360.0f) % 360.0f;
      return Math.round(normalized / 90.0f) * 90.0f % 360.0f;
   }

   // -------------------------------------------------------------------------
   // Commands: /ia (/citems, /gaitems, /itemsadder)
   // -------------------------------------------------------------------------

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas ItemsAdder-Feature ist derzeit deaktiviert.");
         return true;
      }

      if (args.length == 0) {
         if (!(sender instanceof Player player)) {
            this.send(sender, "&2GreenAttack ItemsAdder &8» &e" + this.items.size() + " Custom-Inhalte, " + this.emojisById.size() + " Emojis.");
            return true;
         }
         if (!this.hasUseAccess(player)) {
            this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
            return true;
         }
         this.openCatalogGui(player, CatalogTab.ALL, 0);
         return true;
      }

      String sub = args[0].toLowerCase(Locale.ROOT);
      switch (sub) {
         case "gui", "menu", "catalog" -> {
            if (!(sender instanceof Player player)) {
               this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
               return true;
            }
            if (!this.hasUseAccess(player)) {
               this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            this.openCatalogGui(player, CatalogTab.ALL, 0);
         }
         case "emojis", "icons" -> {
            if (!this.hasUseAccess(sender)) {
               this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            if (this.emojisById.isEmpty()) {
               this.send(sender, "&7Es sind aktuell keine Custom-Emojis geladen.");
               return true;
            }
            this.send(sender, "&2&lCustom Emojis & Icons (" + this.emojisById.size() + "):");
            for (CustomEmojiDef e : this.emojisById.values()) {
               this.sendEmojiInfoMessage(sender, e, false);
            }
         }
         case "list" -> {
            if (!this.hasUseAccess(sender)) {
               this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            this.send(sender, "&2&lCustom-Inhalte (" + this.items.size() + "):");
            for (CustomContentDef d : this.items.values()) {
               this.send(sender, "&a• &f" + d.fullId() + " &8[&e" + d.kind + "&8] &7— " + d.displayName);
            }
         }
         case "get" -> {
            if (!(sender instanceof Player player)) {
               this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
               return true;
            }
            if (!this.hasFeaturePermission(player, ADMIN_PERMISSION)) {
               this.sendPath(player, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            if (args.length < 2) {
               this.send(player, "&7Verwendung: &f/ia get <namespace:id> [Menge]");
               return true;
            }
            int amt = args.length >= 3 ? parsePositiveInt(args[2], 1) : 1;
            this.giveCustomItem(sender, player, args[1], amt);
         }
         case "give" -> {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            if (args.length < 3) {
               this.send(sender, "&7Verwendung: &f/ia give <Spieler> <namespace:id> [Menge]");
               return true;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
               this.send(sender, "&cSpieler &e" + args[1] + " &cist aktuell nicht online.");
               return true;
            }
            int amt = args.length >= 4 ? parsePositiveInt(args[3], 1) : 1;
            this.giveCustomItem(sender, target, args[2], amt);
         }
         case "zip", "pack", "build" -> {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            try {
               ItemsAdderPackBuilder.PackBuildResult res = this.rebuildPackZip();
               this.send(sender, this.formattedText(
                  "messages.zip-success",
                  "&aResource-Pack erfolgreich gebaut! &8(&e%entries% Dateien &8• &b%size% &8• &7SHA-1: &f%sha1%&8)",
                  "%entries%", Integer.toString(res.entryCount()),
                  "%size%", formatBytes(res.sizeBytes()),
                  "%sha1%", res.sha1Hex().substring(0, 12) + "..."
               ));
               this.publishAndOptionallyPushPack(res, true, sender);
            } catch (IOException ex) {
               this.send(sender, this.formattedText("messages.zip-failed", "&cResource-Pack konnte nicht erstellt werden: &e%error%", "%error%", ex.getMessage()));
            }
         }
         case "apply" -> {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION) && !(sender instanceof Player && args.length == 1 && this.hasUseAccess(sender))) {
               this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            if (this.resolveActivePackUrl().isBlank()) {
               this.sendPath(sender, "messages.pack-no-url", "&eKein Download-Link aktiv! Trage eine external-url ein oder aktiviere self-host.");
               return true;
            }
            if (args.length >= 2 && args[1].equalsIgnoreCase("all") && this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               int sent = 0;
               for (Player online : Bukkit.getOnlinePlayers()) {
                  if (this.sendPackToPlayer(online)) {
                     sent++;
                  }
               }
               this.send(sender, this.formattedText("messages.pack-sent", "&aResource-Pack wurde an &e%target% &agesendet!", "%target%", sent + " Spieler"));
            } else if (args.length >= 2 && this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               Player target = Bukkit.getPlayerExact(args[1]);
               if (target == null) {
                  this.send(sender, "&cSpieler &e" + args[1] + " &cist aktuell nicht online.");
                  return true;
               }
               this.sendPackToPlayer(target);
               this.send(sender, this.formattedText("messages.pack-sent", "&aResource-Pack wurde an &e%target% &agesendet!", "%target%", target.getName()));
            } else if (sender instanceof Player self) {
               this.sendPackToPlayer(self);
               this.send(sender, this.formattedText("messages.pack-sent", "&aResource-Pack wurde an &e%target% &agesendet!", "%target%", self.getName()));
            }
         }
         case "create" -> {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            this.handleCreateCommand(sender, args);
         }
         case "delete", "remove" -> {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            this.handleDeleteCommand(sender, args);
         }
         case "clear" -> {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            this.handleClearAllCommand(sender);
         }
         case "import" -> {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            int imported = this.processPendingImports(sender);
            if (imported == 0) {
               this.send(sender, "&7Lege eine Resource-Pack-.zip in &ffeatures/itemsadder/import/ &7ab und führe &e/ia import &7oder &e/ia reload &7aus.");
            } else {
               this.reloadFeature(true, sender);
            }
         }
         case "reload" -> {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            this.reloadFeature(true, sender);
            this.send(sender, this.formattedText(
               "messages.reloaded",
               "&aItemsAdder-Inhalte, Rezepte & Resource-Pack wurden neu geladen (&e%items% Items&a, &b%emojis% Emojis&a).",
               "%items%", Integer.toString(this.items.size()),
               "%emojis%", Integer.toString(this.emojisById.size())
            ));
         }
         default -> {
            this.send(sender, "&2&lGreenAttack ItemsAdder Befehle:");
            this.send(sender, "&e/ia &8- &7Öffnet das Custom-Katalog-GUI (Items, Blöcke, Möbel & Emojis)");
            this.send(sender, "&e/ia emojis &8- &7Listet alle verfügbaren Emojis & Platzhalter auf");
            this.send(sender, "&e/ia apply &8- &7Lädt das Custom-Resource-Pack herunter");
            if (this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.send(sender, "&e/ia create <item|block|furniture|emoji> <ns:id> [Material] &8- &7Erstellt einen neuen Eintrag");
               this.send(sender, "&e/ia delete <ns:id> &8- &7Löscht einen Custom-Eintrag");
               this.send(sender, "&e/ia clear &8- &7Leert alle Custom-Inhalte (komplett leerer Start)");
               this.send(sender, "&e/ia get <id> [Menge] &8- &7Gibt dir ein Custom-Item");
               this.send(sender, "&e/ia give <Spieler> <id> [Menge] &8- &7Gibt einem Spieler ein Custom-Item");
               this.send(sender, "&e/ia zip &8- &7Baut output/greenattack-pack.zip + SHA-1 neu");
               this.send(sender, "&e/ia apply <Spieler|all> &8- &7Sendet das Pack an Spieler");
               this.send(sender, "&e/ia reload &8- &7Lädt alle Inhalte, Rezepte & Pack neu");
            }
         }
      }
      return true;
   }

   private void handleCreateCommand(CommandSender sender, String[] args) {
      if (args.length < 3) {
         this.send(sender, "&7Verwendung: &f/ia create <item|block|furniture|emoji> <namespace:id> [Material]");
         return;
      }
      String kindArg = args[1].trim().toUpperCase(Locale.ROOT);
      if (!kindArg.equals("ITEM") && !kindArg.equals("BLOCK") && !kindArg.equals("FURNITURE") && !kindArg.equals("EMOJI")) {
         this.send(sender, "&cUngültiger Typ! Erlaubt: &eitem&c, &eblock&c, &efurniture&c, &eemoji");
         return;
      }
      String rawFull = args[2].trim().toLowerCase(Locale.ROOT);
      String ns = "custom";
      String id = rawFull;
      int colon = rawFull.indexOf(':');
      if (colon > 0 && colon + 1 < rawFull.length()) {
         ns = ItemsAdderPackBuilder.sanitizeKey(rawFull.substring(0, colon));
         id = ItemsAdderPackBuilder.sanitizeKey(rawFull.substring(colon + 1));
      } else {
         id = ItemsAdderPackBuilder.sanitizeKey(rawFull);
      }
      if (ns.isEmpty() || id.isEmpty()) {
         this.send(sender, "&cBitte gib eine gültige ID an (z. B. &ecustom:rubin_schwert&c).");
         return;
      }
      String fullId = ns + ":" + id;
      if (kindArg.equals("EMOJI")) {
         if (this.emojisById.containsKey(fullId)) {
            this.send(sender, this.formattedText("messages.already-exists", "&cCustom-Eintrag &e%id% &cexistiert bereits.", "%id%", fullId));
            return;
         }
         File nsDir = new File(this.contentsDir, ns);
         new File(nsDir, "textures").mkdirs();
         File emojisYml = new File(nsDir, "emojis.yml");
         YamlConfiguration yaml = emojisYml.isFile() ? YamlConfiguration.loadConfiguration(emojisYml) : new YamlConfiguration();
         int nextCode = 0xE100 + this.emojisById.size();
         String base = "emojis." + id;
         yaml.set(base + ".shortcode", ":" + id + ":");
         yaml.set(base + ".texture", id + ".png");
         yaml.set(base + ".unicode", String.format(Locale.ROOT, "%04X", nextCode));
         yaml.set(base + ".ascent", 7);
         yaml.set(base + ".height", 9);
         try {
            yaml.save(emojisYml);
            this.reloadFeature();
            this.send(sender, this.formattedText("messages.created", "&aNeues Custom-%kind% &f%id% &aerstellt! &7Konfiguration liegt in &fcontents/%ns%/&7.",
               "%kind%", "Emoji", "%id%", fullId, "%ns%", ns));
         } catch (IOException ex) {
            this.send(sender, "&cFehler beim Speichern: &e" + ex.getMessage());
         }
         return;
      }

      if (this.items.containsKey(fullId)) {
         this.send(sender, this.formattedText("messages.already-exists", "&cCustom-Eintrag &e%id% &cexistiert bereits.", "%id%", fullId));
         return;
      }
      Material mat = Material.PAPER;
      if (args.length >= 4) {
         Material parsed = Material.matchMaterial(args[3].trim());
         if (parsed != null && !parsed.isAir()) {
            mat = parsed;
         }
      } else if (sender instanceof Player p && !p.getInventory().getItemInMainHand().getType().isAir()) {
         mat = p.getInventory().getItemInMainHand().getType();
      } else if (kindArg.equals("BLOCK")) {
         mat = Material.STONE;
      }

      File nsDir = new File(this.contentsDir, ns);
      new File(nsDir, "textures").mkdirs();
      new File(nsDir, "models").mkdirs();
      File itemsYml = new File(nsDir, "items.yml");
      YamlConfiguration yaml = itemsYml.isFile() ? YamlConfiguration.loadConfiguration(itemsYml) : new YamlConfiguration();
      String base = "items." + id;
      yaml.set(base + ".type", kindArg);
      yaml.set(base + ".display-name", "&f" + id.replace('_', ' '));
      yaml.set(base + ".material", mat.name());
      yaml.set(base + ".texture", "");
      if (kindArg.equals("BLOCK")) {
         yaml.set(base + ".base-block", mat.isBlock() ? mat.name() : "STONE");
      } else if (kindArg.equals("FURNITURE")) {
         yaml.set(base + ".sittable", true);
         yaml.set(base + ".seat-y-offset", 0.4);
         yaml.set(base + ".display-scale", 1.1);
      }
      try {
         yaml.save(itemsYml);
         this.reloadFeature();
         this.send(sender, this.formattedText("messages.created", "&aNeues Custom-%kind% &f%id% &aerstellt! &7Konfiguration liegt in &fcontents/%ns%/&7.",
            "%kind%", kindArg, "%id%", fullId, "%ns%", ns));
      } catch (IOException ex) {
         this.send(sender, "&cFehler beim Speichern: &e" + ex.getMessage());
      }
   }

   private void handleDeleteCommand(CommandSender sender, String[] args) {
      if (args.length < 2) {
         this.send(sender, "&7Verwendung: &f/ia delete <namespace:id>");
         return;
      }
      String query = args[1].trim().toLowerCase(Locale.ROOT);
      CustomContentDef itemDef = this.getDefinition(query);
      if (itemDef != null) {
         File itemsYml = new File(new File(this.contentsDir, itemDef.namespace), "items.yml");
         if (itemsYml.isFile()) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(itemsYml);
            yaml.set("items." + itemDef.id, null);
            try {
               yaml.save(itemsYml);
            } catch (IOException ignored) {
            }
         }
         this.reloadFeature();
         this.send(sender, this.formattedText("messages.deleted", "&aCustom-Eintrag &e%id% &awurde gelöscht.", "%id%", itemDef.fullId()));
         return;
      }
      CustomEmojiDef emojiDef = this.emojisById.get(query);
      if (emojiDef == null) {
         for (CustomEmojiDef e : this.emojisById.values()) {
            if (e.id.equalsIgnoreCase(query)) {
               emojiDef = e;
               break;
            }
         }
      }
      if (emojiDef != null) {
         File emojisYml = new File(new File(this.contentsDir, emojiDef.namespace), "emojis.yml");
         if (emojisYml.isFile()) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(emojisYml);
            yaml.set("emojis." + emojiDef.id, null);
            try {
               yaml.save(emojisYml);
            } catch (IOException ignored) {
            }
         }
         this.reloadFeature();
         this.send(sender, this.formattedText("messages.deleted", "&aCustom-Eintrag &e%id% &awurde gelöscht.", "%id%", emojiDef.fullId()));
         return;
      }
      this.send(sender, this.formattedText("messages.item-not-found", "&cCustom-Item &e%id% &cwurde nicht gefunden.", "%id%", args[1]));
   }

   private void handleClearAllCommand(CommandSender sender) {
      int total = this.items.size() + this.emojisById.size();
      if (this.contentsDir.isDirectory()) {
         File[] nsDirs = this.contentsDir.listFiles(File::isDirectory);
         if (nsDirs != null) {
            for (File nsDir : nsDirs) {
               File iFile = new File(nsDir, "items.yml");
               if (iFile.isFile()) {
                  YamlConfiguration y = YamlConfiguration.loadConfiguration(iFile);
                  y.set("items", new LinkedHashMap<>());
                  try {
                     y.save(iFile);
                  } catch (IOException ignored) {
                  }
               }
               File eFile = new File(nsDir, "emojis.yml");
               if (eFile.isFile()) {
                  YamlConfiguration y = YamlConfiguration.loadConfiguration(eFile);
                  y.set("emojis", new LinkedHashMap<>());
                  try {
                     y.save(eFile);
                  } catch (IOException ignored) {
                  }
               }
            }
         }
      }
      this.reloadFeature();
      this.send(sender, this.formattedText("messages.cleared", "&aAlle Custom-Inhalte (&e%count%&a) wurden geleert.", "%count%", Integer.toString(total)));
   }

   private void giveCustomItem(CommandSender sender, Player target, String idInput, int amount) {
      CustomContentDef def = this.getDefinition(idInput);
      if (def == null) {
         this.send(sender, this.formattedText("messages.item-not-found", "&cCustom-Item &e%id% &cwurde nicht gefunden.", "%id%", idInput));
         return;
      }
      ItemStack item = this.createItemStack(def, amount);
      Map<Integer, ItemStack> overflow = target.getInventory().addItem(item);
      for (ItemStack extra : overflow.values()) {
         target.getWorld().dropItemNaturally(target.getLocation(), extra);
      }
      target.playSound(target.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.8f, 1.2f);
      this.send(sender, this.formattedText(
         "messages.item-given",
         "&aDu hast &e%player% &a%amount%x &f%item% &agegeben!",
         "%player%", target.getName(),
         "%amount%", Integer.toString(amount),
         "%item%", def.displayName
      ));
      if (!target.equals(sender)) {
         this.send(target, this.formattedText(
            "messages.item-received",
            "&aDu hast &e%amount%x &f%item% &aerhalten!",
            "%amount%", Integer.toString(amount),
            "%item%", def.displayName
         ));
      }
   }

   // -------------------------------------------------------------------------
   // 6-Reihen Katalog-GUI & 3x3 Rezept-Vorschau-GUI
   // -------------------------------------------------------------------------

   public enum CatalogTab {
      ALL("Alle"),
      ITEMS("Items"),
      BLOCKS("Blöcke"),
      FURNITURE("Möbel"),
      EMOJIS("Emojis");

      final String label;

      CatalogTab(String label) {
         this.label = label;
      }
   }

   private static final class CatalogGuiHolder implements InventoryHolder {
      private final UUID viewer;
      private final CatalogTab tab;
      private final int page;
      private final int totalPages;
      private final Map<Integer, String> slotToItemId = new HashMap<>();
      private final Map<Integer, String> slotToEmojiId = new HashMap<>();
      private Inventory inventory;

      CatalogGuiHolder(UUID viewer, CatalogTab tab, int page, int totalPages) {
         this.viewer = viewer;
         this.tab = tab;
         this.page = page;
         this.totalPages = Math.max(1, totalPages);
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private static final class RecipeGuiHolder implements InventoryHolder {
      private final UUID viewer;
      private final CatalogTab returnTab;
      private final int returnPage;
      private Inventory inventory;

      RecipeGuiHolder(UUID viewer, CatalogTab returnTab, int returnPage) {
         this.viewer = viewer;
         this.returnTab = returnTab;
         this.returnPage = returnPage;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   @SuppressWarnings("deprecation")
   public void openCatalogGui(Player player, CatalogTab tab, int page) {
      boolean isAdmin = this.hasFeaturePermission(player, ADMIN_PERMISSION);
      int perPage = CATALOG_SLOTS.length;

      List<CustomEmojiDef> emojiList = tab == CatalogTab.EMOJIS ? new ArrayList<>(this.emojisById.values()) : List.of();
      List<CustomContentDef> itemList = new ArrayList<>();
      if (tab != CatalogTab.EMOJIS) {
         for (CustomContentDef d : this.items.values()) {
            if (tab == CatalogTab.ALL
               || (tab == CatalogTab.ITEMS && d.kind.equals("ITEM"))
               || (tab == CatalogTab.BLOCKS && d.kind.equals("BLOCK"))
               || (tab == CatalogTab.FURNITURE && d.kind.equals("FURNITURE"))) {
               itemList.add(d);
            }
         }
      }

      int totalItems = tab == CatalogTab.EMOJIS ? emojiList.size() : itemList.size();
      int totalPages = calculateTotalPages(totalItems, perPage);
      int safePage = Math.max(0, Math.min(page, totalPages - 1));

      CatalogGuiHolder holder = new CatalogGuiHolder(player.getUniqueId(), tab, safePage, totalPages);
      String rawTitle = this.config.getString("gui.title", "&2Custom-Katalog &8(%page%/%pages%)")
         .replace("%page%", Integer.toString(safePage + 1))
         .replace("%pages%", Integer.toString(totalPages));
      Inventory inv = Bukkit.createInventory(holder, CATALOG_SIZE, color(rawTitle));
      holder.inventory = inv;

      ItemStack border = this.guiItem(Material.GREEN_STAINED_GLASS_PANE, " ", List.of(), false);
      ItemStack filler = this.guiItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of(), false);
      for (int i = 0; i < CATALOG_SIZE; i++) {
         int row = i / 9;
         int col = i % 9;
         inv.setItem(i, (row == 0 || row == 5 || col == 0 || col == 8) ? border : filler);
      }

      // Tabs
      inv.setItem(SLOT_TAB_ALL, this.guiItem(Material.NETHER_STAR, (tab == CatalogTab.ALL ? "&a&l▸ " : "&7") + "Alle Inhalte", List.of("&7Items, Blöcke & Möbel"), tab == CatalogTab.ALL));
      inv.setItem(SLOT_TAB_ITEMS, this.guiItem(Material.DIAMOND_SWORD, (tab == CatalogTab.ITEMS ? "&a&l▸ " : "&7") + "Custom Items", List.of("&7Waffen, Werkzeuge & Relikte"), tab == CatalogTab.ITEMS));
      inv.setItem(SLOT_TAB_BLOCKS, this.guiItem(Material.REDSTONE_ORE, (tab == CatalogTab.BLOCKS ? "&a&l▸ " : "&7") + "Custom Blöcke", List.of("&7Platzierbare Custom-Blöcke"), tab == CatalogTab.BLOCKS));
      inv.setItem(SLOT_TAB_FURNITURE, this.guiItem(Material.OAK_STAIRS, (tab == CatalogTab.FURNITURE ? "&a&l▸ " : "&7") + "3D-Möbel", List.of("&7Stühle, Throne & Deko"), tab == CatalogTab.FURNITURE));
      inv.setItem(SLOT_TAB_EMOJIS, this.guiItem(Material.NAME_TAG, (tab == CatalogTab.EMOJIS ? "&a&l▸ " : "&7") + "Emojis & Icons", List.of("&7Chat-Emojis & TAB-Badges"), tab == CatalogTab.EMOJIS));
      if (isAdmin) {
         inv.setItem(SLOT_ZIP_BTN, this.guiItem(Material.CHEST, "&e&lPack neu bauen (/ia zip)", List.of("&7Kompiliert greenattack-pack.zip", "&7und aktualisiert den SHA-1-Hash."), false));
      }

      if (totalItems == 0) {
         List<String> emptyLore = new ArrayList<>();
         emptyLore.add("&7In dieser Kategorie sind noch keine");
         emptyLore.add("&7eigenen Inhalte angelegt.");
         emptyLore.add("&8&m----------------------------");
         emptyLore.add("&eErstelle eigene Inhalte per Befehl:");
         emptyLore.add("&f/ia create item <ns:id> [Material]");
         emptyLore.add("&f/ia create block <ns:id> [Material]");
         emptyLore.add("&f/ia create furniture <ns:id>");
         emptyLore.add("&f/ia create emoji <ns:id>");
         emptyLore.add("&8&m----------------------------");
         emptyLore.add("&7Oder lege YAML & PNGs direkt unter");
         emptyLore.add("&fffeatures/itemsadder/contents/ &7ab".replace("fffeatures", "features"));
         emptyLore.add("&7und nutze &e/ia reload &7+ &e/ia zip&7!");
         inv.setItem(22, this.guiItem(Material.PAPER, "&7Katalog ist noch leer", emptyLore, false));
      } else if (tab == CatalogTab.EMOJIS) {
         List<CustomEmojiDef> pageSlice = slicePage(emojiList, safePage, perPage);
         for (int i = 0; i < pageSlice.size(); i++) {
            CustomEmojiDef e = pageSlice.get(i);
            int slot = CATALOG_SLOTS[i];
            holder.slotToEmojiId.put(slot, e.fullId());
            inv.setItem(slot, this.guiItem(
               Material.PAPER,
               "&e&l" + e.shortcode + " &8— &f" + e.codepoint,
               List.of(
                  "&8&m----------------------------",
                  "&7ID: &f" + e.fullId(),
                  "&7Chat-Code: &a" + e.shortcode,
                  "&7PAPI: &b%greenattack_emoji_" + e.id + "%",
                  "&8&m----------------------------",
                  "&e▸ Klicke für Chat-Vorschau"
               ),
               false
            ));
         }
      } else {
         List<CustomContentDef> pageSlice = slicePage(itemList, safePage, perPage);
         for (int i = 0; i < pageSlice.size(); i++) {
            CustomContentDef d = pageSlice.get(i);
            int slot = CATALOG_SLOTS[i];
            holder.slotToItemId.put(slot, d.fullId());
            ItemStack preview = this.createItemStack(d, 1);
            ItemMeta meta = preview.getItemMeta();
            if (meta != null) {
               List<String> lore = meta.hasLore() && meta.getLore() != null ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
               lore.add(color("&8&m----------------------------"));
               lore.add(color("&7ID: &f" + d.fullId() + " &8[&e" + d.kind + "&8]"));
               if (d.recipe != null) {
                  lore.add(color("&a✔ Craftbar (Rechtsklick: Rezept ansehen)"));
               }
               if (isAdmin) {
                  lore.add(color("&e▸ Linksklick: 1x holen &8│ &6Shift: 16x"));
               } else if (d.recipe != null) {
                  lore.add(color("&e▸ Klicke für Crafting-Rezept"));
               }
               meta.setLore(lore);
               preview.setItemMeta(meta);
            }
            inv.setItem(slot, preview);
         }
      }

      // Seiten-Navigation immer klar sichtbar
      if (safePage > 0) {
         inv.setItem(SLOT_PREV, this.guiItem(Material.ARROW, "&a« Vorherige Seite", List.of("&7Zurück zu Seite &e" + safePage + " &7von &e" + totalPages), true));
      } else {
         inv.setItem(SLOT_PREV, this.guiItem(Material.GRAY_DYE, "&8« Erste Seite", List.of("&7Du bist auf Seite &f1&7/&f" + totalPages), false));
      }
      if (safePage + 1 < totalPages) {
         inv.setItem(SLOT_NEXT, this.guiItem(Material.ARROW, "&aNächste Seite »", List.of("&7Weiter zu Seite &e" + (safePage + 2) + " &7von &e" + totalPages), true));
      } else {
         inv.setItem(SLOT_NEXT, this.guiItem(Material.GRAY_DYE, "&8Letzte Seite »", List.of("&7Du bist auf Seite &f" + (safePage + 1) + "&7/&f" + totalPages), false));
      }

      String packInfo = this.lastPackResult != null
         ? "&aBereit &8(" + this.lastPackResult.entryCount() + " Dateien, " + formatBytes(this.lastPackResult.sizeBytes()) + ")"
         : "&eNoch nicht gebaut (/ia zip)";
      inv.setItem(SLOT_INFO, this.guiItem(
         Material.BOOK,
         "&2&lItemsAdder-Status",
         List.of(
            "&7Seite: &f" + (safePage + 1) + " &8/ &f" + totalPages + " &8(" + totalItems + " Einträge)",
            "&7Sync-Rolle: &b" + this.getSyncRole(),
            "&7Basis-Pack (pack/): &e" + this.basePackFileCount + " Dateien",
            "&7Custom-Inhalte: &a" + this.items.size(),
            "&7Emojis & Icons: &b" + this.emojisById.size(),
            "&7Resource-Pack: " + packInfo,
            "&7Download aktiv: " + (this.resolveActivePackUrl().isBlank() ? "&cNein (Config)" : "&aJa (/ia apply)")
         ),
         false
      ));
      inv.setItem(SLOT_CLOSE, this.guiItem(Material.BARRIER, "&c&lSchließen", List.of("&7Schließt den Katalog."), false));

      player.openInventory(inv);
   }

   @SuppressWarnings("deprecation")
   private void openRecipePreviewGui(Player player, CustomContentDef def, CatalogTab returnTab, int returnPage) {
      RecipeGuiHolder holder = new RecipeGuiHolder(player.getUniqueId(), returnTab, returnPage);
      String title = color(this.config.getString("gui.recipe-title", "&6&l⚒ Rezept &8— &f%item%")
         .replace("%item%", def.displayName));
      Inventory inv = Bukkit.createInventory(holder, 45, title);
      holder.inventory = inv;

      ItemStack filler = this.guiItem(Material.GRAY_STAINED_GLASS_PANE, " ", List.of(), false);
      for (int i = 0; i < 45; i++) {
         inv.setItem(i, filler);
      }

      int[] gridSlots = {11, 12, 13, 20, 21, 22, 29, 30, 31};
      for (int s : gridSlots) {
         inv.setItem(s, null);
      }

      if (def.recipe != null) {
         if (def.recipe.shaped) {
            for (int r = 0; r < Math.min(3, def.recipe.shape.size()); r++) {
               String row = def.recipe.shape.get(r);
               for (int c = 0; c < Math.min(3, row.length()); c++) {
                  char ch = row.charAt(c);
                  String matName = def.recipe.shapedIngredients.get(ch);
                  Material m = matName == null ? null : Material.matchMaterial(matName);
                  if (m != null && !m.isAir()) {
                     inv.setItem(gridSlots[r * 3 + c], new ItemStack(m));
                  }
               }
            }
         } else {
            for (int i = 0; i < Math.min(9, def.recipe.shapelessIngredients.size()); i++) {
               Material m = Material.matchMaterial(def.recipe.shapelessIngredients.get(i));
               if (m != null && !m.isAir()) {
                  inv.setItem(gridSlots[i], new ItemStack(m));
               }
            }
         }
      }

      inv.setItem(23, this.guiItem(Material.CRAFTING_TABLE, "&a&lErgebnis »", List.of("&7Typ: &f" + (def.recipe != null && def.recipe.shaped ? "Geformt (Werkbank)" : "Formlos")), false));
      inv.setItem(25, this.createItemStack(def, 1));
      inv.setItem(40, this.guiItem(Material.ARROW, "&e« Zurück zum Katalog", List.of("&7Klicke zum Zurückkehren."), false));
      player.openInventory(inv);
   }

   @EventHandler(priority = EventPriority.HIGH)
   public void onCatalogGuiClick(InventoryClickEvent event) {
      InventoryHolder rawHolder = event.getInventory().getHolder();
      if (rawHolder instanceof RecipeGuiHolder rHolder) {
         event.setCancelled(true);
         if (event.getWhoClicked() instanceof Player player && event.getRawSlot() == 40) {
            this.openCatalogGui(player, rHolder.returnTab, rHolder.returnPage);
         }
         return;
      }
      if (!(rawHolder instanceof CatalogGuiHolder holder)) {
         return;
      }
      event.setCancelled(true);
      if (!(event.getWhoClicked() instanceof Player player) || !player.getUniqueId().equals(holder.viewer)) {
         return;
      }
      if (event.getClickedInventory() != event.getView().getTopInventory()) {
         return;
      }
      int slot = event.getRawSlot();
      switch (slot) {
         case SLOT_CLOSE -> {
            player.closeInventory();
            return;
         }
         case SLOT_TAB_ALL -> {
            this.openCatalogGui(player, CatalogTab.ALL, 0);
            return;
         }
         case SLOT_TAB_ITEMS -> {
            this.openCatalogGui(player, CatalogTab.ITEMS, 0);
            return;
         }
         case SLOT_TAB_BLOCKS -> {
            this.openCatalogGui(player, CatalogTab.BLOCKS, 0);
            return;
         }
         case SLOT_TAB_FURNITURE -> {
            this.openCatalogGui(player, CatalogTab.FURNITURE, 0);
            return;
         }
         case SLOT_TAB_EMOJIS -> {
            this.openCatalogGui(player, CatalogTab.EMOJIS, 0);
            return;
         }
         case SLOT_PREV -> {
            if (holder.page > 0) {
               player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
               this.openCatalogGui(player, holder.tab, holder.page - 1);
            }
            return;
         }
         case SLOT_NEXT -> {
            if (holder.page + 1 < holder.totalPages) {
               player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
               this.openCatalogGui(player, holder.tab, holder.page + 1);
            }
            return;
         }
         case SLOT_ZIP_BTN -> {
            if (this.hasFeaturePermission(player, ADMIN_PERMISSION)) {
               player.closeInventory();
               player.performCommand("ia zip");
            }
            return;
         }
         default -> {
         }
      }

      String emojiId = holder.slotToEmojiId.get(slot);
      if (emojiId != null) {
         CustomEmojiDef e = this.emojisById.get(emojiId);
         if (e != null) {
            this.sendEmojiInfoMessage(player, e, true);
         }
         return;
      }

      String itemId = holder.slotToItemId.get(slot);
      if (itemId != null) {
         CustomContentDef def = this.items.get(itemId);
         if (def == null) {
            return;
         }
         boolean isAdmin = this.hasFeaturePermission(player, ADMIN_PERMISSION);
         if (isAdmin && !event.isRightClick()) {
            int qty = event.isShiftClick() ? 16 : 1;
            this.giveCustomItem(player, player, def.fullId(), qty);
         } else if (def.recipe != null) {
            this.openRecipePreviewGui(player, def, holder.tab, holder.page);
         } else if (isAdmin) {
            this.giveCustomItem(player, player, def.fullId(), 1);
         }
      }
   }

   @EventHandler(priority = EventPriority.HIGH)
   public void onCatalogGuiDrag(InventoryDragEvent event) {
      InventoryHolder h = event.getInventory().getHolder();
      if (h instanceof CatalogGuiHolder || h instanceof RecipeGuiHolder) {
         event.setCancelled(true);
      }
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      boolean isAdmin = this.hasFeaturePermission(sender, ADMIN_PERMISSION);
      if (args.length == 1) {
         List<String> opts = new ArrayList<>(List.of("gui", "emojis", "list", "apply"));
         if (isAdmin) {
            opts.addAll(List.of("create", "delete", "clear", "import", "get", "give", "zip", "reload"));
         }
         return filterPrefix(opts, args[0]);
      }
      String sub = args[0].toLowerCase(Locale.ROOT);
      if (args.length == 2) {
         if (sub.equals("create") && isAdmin) {
            return filterPrefix(List.of("item", "block", "furniture", "emoji"), args[1]);
         }
         if ((sub.equals("get") || sub.equals("delete") || sub.equals("remove")) && isAdmin) {
            List<String> all = new ArrayList<>(this.items.keySet());
            if (!sub.equals("get")) {
               all.addAll(this.emojisById.keySet());
            }
            return filterPrefix(all, args[1]);
         }
         if ((sub.equals("give") || sub.equals("apply")) && isAdmin) {
            List<String> players = new ArrayList<>();
            if (sub.equals("apply")) {
               players.add("all");
            }
            for (Player p : Bukkit.getOnlinePlayers()) {
               players.add(p.getName());
            }
            return filterPrefix(players, args[1]);
         }
      }
      if (args.length == 3 && sub.equals("create") && isAdmin) {
         return filterPrefix(List.of("custom:mein_item", "custom:mein_block", "custom:mein_stuhl", "custom:mein_emoji"), args[2]);
      }
      if (args.length == 4 && sub.equals("create") && isAdmin && !args[1].equalsIgnoreCase("emoji")) {
         return filterPrefix(List.of("DIAMOND_SWORD", "DIAMOND_PICKAXE", "PAPER", "APPLE", "AMETHYST_SHARD", "STONE", "SEA_LANTERN"), args[3]);
      }
      if (args.length == 3 && sub.equals("give") && isAdmin) {
         return filterPrefix(new ArrayList<>(this.items.keySet()), args[2]);
      }
      if (args.length == 3 && sub.equals("get") && isAdmin) {
         return filterPrefix(List.of("1", "8", "16", "64"), args[2]);
      }
      if (args.length == 4 && sub.equals("give") && isAdmin) {
         return filterPrefix(List.of("1", "8", "16", "64"), args[3]);
      }
      return List.of();
   }

   // -------------------------------------------------------------------------
   // Persistence (features/itemsadder/placed.yml) & Helpers
   // -------------------------------------------------------------------------

   private synchronized void loadPlacedBlocks() {
      this.placedBlocks.clear();
      if (!this.placedFile.isFile()) {
         return;
      }
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(this.placedFile);
      ConfigurationSection sec = yaml.getConfigurationSection("placed");
      if (sec == null) {
         return;
      }
      for (String key : sec.getKeys(false)) {
         ConfigurationSection s = sec.getConfigurationSection(key);
         if (s == null) {
            continue;
         }
         BlockPos pos = BlockPos.parse(s.getString("pos", ""));
         String customId = s.getString("id", "");
         float yaw = (float) s.getDouble("yaw", 0.0);
         UUID displayId = null;
         String rawDisp = s.getString("display", "");
         if (rawDisp != null && !rawDisp.isBlank()) {
            try {
               displayId = UUID.fromString(rawDisp);
            } catch (IllegalArgumentException ignored) {
            }
         }
         if (pos != null && !customId.isBlank()) {
            this.placedBlocks.put(pos, new PlacedCustomBlock(pos, customId, yaw, displayId));
         }
      }
   }

   private void savePlacedBlocksAsync() {
      if (!this.plugin.isEnabled()) {
         this.savePlacedBlocksNow();
         return;
      }
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, this::savePlacedBlocksNow);
   }

   private synchronized void savePlacedBlocksNow() {
      YamlConfiguration yaml = new YamlConfiguration();
      int idx = 0;
      for (PlacedCustomBlock p : this.placedBlocks.values()) {
         String base = "placed.b" + (idx++);
         yaml.set(base + ".pos", p.pos.serialize());
         yaml.set(base + ".id", p.customId);
         yaml.set(base + ".yaw", p.yaw);
         yaml.set(base + ".display", p.displayUuid == null ? "" : p.displayUuid.toString());
      }
      try {
         File parent = this.placedFile.getParentFile();
         if (parent != null && !parent.exists()) {
            parent.mkdirs();
         }
         yaml.save(this.placedFile);
      } catch (IOException ex) {
         this.plugin.getLogger().warning("[ItemsAdder] Platzierte Blöcke konnten nicht gespeichert werden: " + ex.getMessage());
      }
   }

   private void sendEmojiInfoMessage(CommandSender sender, CustomEmojiDef e, boolean detailedPreview) {
      String papiLiteral = "%greenattack_emoji_" + e.id + "%";
      Component prefixComp = LegacyComponentSerializer.legacySection().deserialize(color(this.rawPrefix()));
      Component glyphComp = Component.text(String.valueOf(e.codepoint), NamedTextColor.WHITE);
      Component shortcodeComp = Component.text(e.shortcode, detailedPreview ? NamedTextColor.GREEN : NamedTextColor.YELLOW)
         .clickEvent(ClickEvent.copyToClipboard(e.shortcode))
         .hoverEvent(HoverEvent.showText(Component.text("Klicke zum Kopieren: " + e.shortcode, NamedTextColor.GRAY)));
      Component papiComp = Component.text(papiLiteral, detailedPreview ? NamedTextColor.AQUA : NamedTextColor.GRAY)
         .clickEvent(ClickEvent.copyToClipboard(papiLiteral))
         .hoverEvent(HoverEvent.showText(Component.text("Klicke zum Kopieren: " + papiLiteral, NamedTextColor.GRAY)));

      Component line;
      if (detailedPreview) {
         line = prefixComp
            .append(Component.text("Emoji-Vorschau: ", NamedTextColor.YELLOW))
            .append(glyphComp)
            .append(Component.text(" │ ", NamedTextColor.DARK_GRAY))
            .append(Component.text("Chat: ", NamedTextColor.GRAY))
            .append(shortcodeComp)
            .append(Component.text(" │ ", NamedTextColor.DARK_GRAY))
            .append(Component.text("PAPI: ", NamedTextColor.GRAY))
            .append(papiComp);
      } else {
         line = prefixComp
            .append(shortcodeComp)
            .append(Component.text(" » ", NamedTextColor.DARK_GRAY))
            .append(glyphComp)
            .append(Component.text(" (", NamedTextColor.DARK_GRAY))
            .append(papiComp)
            .append(Component.text(")", NamedTextColor.DARK_GRAY));
      }
      sender.sendMessage(line);
   }

   private boolean hasUseAccess(CommandSender sender) {
      if (this.plugin.isPermissionExplicitlyDenied(sender, USE_PERMISSION)) {
         return false;
      }
      if (this.hasFeaturePermission(sender, USE_PERMISSION) || this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         return true;
      }
      return !sender.isPermissionSet(USE_PERMISSION);
   }

   private static int parsePositiveInt(String raw, int fallback) {
      try {
         return Math.max(1, Math.min(64, Integer.parseInt(raw.trim())));
      } catch (NumberFormatException ex) {
         return fallback;
      }
   }

   private static String formatBytes(long bytes) {
      DecimalFormat df = new DecimalFormat("0.0", DecimalFormatSymbols.getInstance(Locale.US));
      if (bytes >= 1024L * 1024L) {
         return df.format(bytes / (1024.0 * 1024.0)) + " MB";
      }
      return df.format(Math.max(0.1, bytes / 1024.0)) + " KB";
   }

   @SuppressWarnings("deprecation")
   private ItemStack guiItem(Material mat, String name, List<String> lore, boolean glint) {
      ItemStack item = new ItemStack(mat);
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(color(name));
         if (lore != null && !lore.isEmpty()) {
            List<String> colored = new ArrayList<>(lore.size());
            for (String line : lore) {
               colored.add(color(line));
            }
            meta.setLore(colored);
         }
         if (glint) {
            meta.addEnchant(Enchantment.UNBREAKING, 1, true);
         }
         meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES);
         item.setItemMeta(meta);
      }
      return item;
   }

   private static List<String> filterPrefix(List<String> options, String prefix) {
      String low = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
      List<String> out = new ArrayList<>();
      for (String opt : options) {
         if (opt != null && opt.toLowerCase(Locale.ROOT).startsWith(low)) {
            out.add(opt);
         }
      }
      return out;
   }

   private String formattedText(String path, String fallback, String... replacements) {
      String text = this.config == null ? fallback : this.config.getString(path, fallback);
      if (text == null) {
         text = fallback == null ? "" : fallback;
      }
      for (int i = 0; i + 1 < replacements.length; i += 2) {
         if (replacements[i] != null) {
            text = text.replace(replacements[i], replacements[i + 1] == null ? "" : replacements[i + 1]);
         }
      }
      return text;
   }

   // -------------------------------------------------------------------------
   // Data Models
   // -------------------------------------------------------------------------

   public record RecipeDef(
      boolean shaped,
      List<String> shape,
      Map<Character, String> shapedIngredients,
      List<String> shapelessIngredients
   ) {
   }

   public static final class CustomContentDef {
      public final String namespace;
      public final String id;
      public final String kind;
      public final Material baseMaterial;
      public final Material baseBlock;
      public final String displayName;
      public final String texture;
      public final String modelFile;
      public final List<String> lore;
      public final boolean unbreakable;
      public final double attackDamage;
      public final int cooldownSeconds;
      public final boolean consumeOnUse;
      public final List<String> rightClickActions;
      public final boolean sittable;
      public final double seatYOffset;
      public final float displayScale;
      public final Map<String, Integer> enchantments;
      public final RecipeDef recipe;

      public CustomContentDef(
         String namespace, String id, String kind, Material baseMaterial, Material baseBlock,
         String displayName, String texture, String modelFile, List<String> lore,
         boolean unbreakable, double attackDamage, int cooldownSeconds, boolean consumeOnUse,
         List<String> rightClickActions, boolean sittable, double seatYOffset, float displayScale,
         Map<String, Integer> enchantments, RecipeDef recipe
      ) {
         this.namespace = namespace;
         this.id = id;
         this.kind = kind;
         this.baseMaterial = baseMaterial;
         this.baseBlock = baseBlock;
         this.displayName = displayName;
         this.texture = texture;
         this.modelFile = modelFile;
         this.lore = lore;
         this.unbreakable = unbreakable;
         this.attackDamage = attackDamage;
         this.cooldownSeconds = cooldownSeconds;
         this.consumeOnUse = consumeOnUse;
         this.rightClickActions = rightClickActions;
         this.sittable = sittable;
         this.seatYOffset = seatYOffset;
         this.displayScale = displayScale;
         this.enchantments = enchantments;
         this.recipe = recipe;
      }

      public String fullId() {
         return this.namespace + ":" + this.id;
      }
   }

   public record CustomEmojiDef(
      String namespace,
      String id,
      String shortcode,
      char codepoint,
      String texture,
      int ascent,
      int height
   ) {
      public String fullId() {
         return this.namespace + ":" + this.id;
      }
   }

   record BlockPos(String world, int x, int y, int z) {
      static BlockPos fromBlock(Block b) {
         return new BlockPos(b.getWorld().getName(), b.getX(), b.getY(), b.getZ());
      }

      String serialize() {
         return this.world + ";" + this.x + ";" + this.y + ";" + this.z;
      }

      static BlockPos parse(String raw) {
         if (raw == null || raw.isBlank()) {
            return null;
         }
         String[] p = raw.split(";");
         if (p.length != 4) {
            return null;
         }
         try {
            return new BlockPos(p[0], Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
         } catch (NumberFormatException ex) {
            return null;
         }
      }
   }

   static final class PlacedCustomBlock {
      final BlockPos pos;
      final String customId;
      final float yaw;
      volatile UUID displayUuid;

      PlacedCustomBlock(BlockPos pos, String customId, float yaw, UUID displayUuid) {
         this.pos = pos;
         this.customId = customId;
         this.yaw = yaw;
         this.displayUuid = displayUuid;
      }
   }
}
