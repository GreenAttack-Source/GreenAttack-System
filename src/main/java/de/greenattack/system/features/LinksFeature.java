package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.features.LinksEngine.LinkEntry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * GreenAttack Links-Feature (/links, /social, /socials + direkte Kurz-Befehle wie /discord, /whatsapp, /wiki, /insta, /facebook):
 * - Vorinstallierte Social-/Community-Links in features/links/config.yml als Start-Vorlage
 * - "links" ist als userManagedSection geschützt -> geänderte oder gelöschte Einträge werden NIE nach Reload/Neustart zurückgeschrieben!
 * - Klickbare Chat-Links (ClickEvent.openUrl + Hover), optionales /links gui und Ingame-Admin-Befehle
 */
public final class LinksFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {

   public static final String USE_PERMISSION = "system.links.use";
   public static final String ADMIN_PERMISSION = "system.links.admin";

   private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

   private static final class LinksGuiHolder implements InventoryHolder {
      final Map<Integer, LinkEntry> slotLinks = new HashMap<>();
      Inventory inventory;

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private final Map<String, LinkEntry> links = new LinkedHashMap<>();

   public LinksFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "links");
      if (ConfigDefaults.merge(plugin, this.config, "features/links/config.yml", "links")) {
         this.save();
      }
      this.loadLinksFromConfig();
      Bukkit.getPluginManager().registerEvents(this, plugin);
   }

   public void reloadFeature() {
      this.reload();
      if (ConfigDefaults.merge(this.plugin, this.config, "features/links/config.yml", "links")) {
         this.save();
      }
      this.loadLinksFromConfig();
   }

   public List<LinkEntry> getAllLinks() {
      return new ArrayList<>(this.links.values());
   }

   public List<LinkEntry> getEnabledLinks() {
      return LinksEngine.enabledLinks(this.links.values());
   }

   private void loadLinksFromConfig() {
      this.links.clear();
      ConfigurationSection sec = this.config.getConfigurationSection("links");
      if (sec == null) {
         return;
      }
      for (String rawKey : sec.getKeys(false)) {
         ConfigurationSection entrySec = sec.getConfigurationSection(rawKey);
         if (entrySec == null) {
            continue;
         }
         String id = LinksEngine.normalizeId(rawKey);
         if (id.isEmpty()) {
            continue;
         }
         boolean enabled = entrySec.getBoolean("enabled", true);
         String name = entrySec.getString("name", "&b&l" + capitalize(id));
         String rawUrl = entrySec.getString("url", "");
         String normalizedUrl = LinksEngine.normalizeUrl(rawUrl);
         String url = normalizedUrl != null ? normalizedUrl : rawUrl.trim();
         String description = entrySec.getString("description", "");
         String iconName = entrySec.getString("icon", "PAPER");
         List<String> rawAliases = entrySec.getStringList("aliases");
         List<String> cleanAliases = new ArrayList<>();
         for (String a : rawAliases) {
            String norm = LinksEngine.normalizeId(a);
            if (!norm.isEmpty() && !norm.equals(id) && !cleanAliases.contains(norm)) {
               cleanAliases.add(norm);
            }
         }
         boolean directCmd = entrySec.getBoolean("direct-command", true);
         this.links.put(id, new LinkEntry(id, enabled, name, url, description, iconName, List.copyOf(cleanAliases), directCmd));
      }
   }

   // ------------------------------------------------------------------ Dynamische Direktbefehle (/discord, /whatsapp, /wiki, /insta, ...)

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onDirectLinkCommand(PlayerCommandPreprocessEvent event) {
      if (!this.isEnabled() || !this.config.getBoolean("direct-commands", true)) {
         return;
      }
      String bareCmd = LinksEngine.extractBareDirectCommand(event.getMessage());
      if (bareCmd == null) {
         return;
      }
      LinkEntry matched = LinksEngine.findByQuery(this.links.values(), bareCmd, true, true);
      if (matched == null) {
         return;
      }
      Player player = event.getPlayer();
      if (!this.hasFeaturePermission(player, USE_PERMISSION) && !this.hasFeaturePermission(player, ADMIN_PERMISSION)) {
         return;
      }
      event.setCancelled(true);
      this.sendSingleLink(player, matched);
   }

   // ------------------------------------------------------------------ Hauptbefehl (/links, /social, /socials)

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.send(sender, "&cDas Links-Feature ist derzeit deaktiviert.");
         return true;
      }
      boolean hasUse = this.hasFeaturePermission(sender, USE_PERMISSION);
      boolean hasAdmin = this.hasFeaturePermission(sender, ADMIN_PERMISSION);
      if (!hasUse && !hasAdmin) {
         this.send(sender, "&cDazu hast du keine Rechte.");
         return true;
      }

      if (args.length == 0) {
         String mode = this.config.getString("display-mode", "CHAT").trim().toUpperCase(Locale.ROOT);
         if (mode.equals("GUI") && sender instanceof Player p) {
            this.openLinksGui(p);
         } else {
            this.sendAllLinksChat(sender);
            if (mode.equals("BOTH") && sender instanceof Player) {
               this.send(sender, "&7Tipp: Mit &e/links gui &7öffnest du alle Links als Menü.");
            }
         }
         return true;
      }

      String sub = args[0].toLowerCase(Locale.ROOT);
      switch (sub) {
         case "gui", "menu", "menü" -> {
            if (!(sender instanceof Player p)) {
               this.sendAllLinksChat(sender);
               return true;
            }
            this.openLinksGui(p);
            return true;
         }
         case "reload" -> {
            if (!hasAdmin) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            this.reloadFeature();
            this.send(sender, "&aLinks-Konfiguration neu geladen (&f" + this.getEnabledLinks().size()
               + " &aaktive Links von &f" + this.links.size() + " &agesamt).");
            return true;
         }
         case "list", "liste" -> {
            if (!hasAdmin) {
               this.sendAllLinksChat(sender);
               return true;
            }
            this.send(sender, "&a&lKonfigurierte Links &8(&f" + this.links.size() + "&8):");
            if (this.links.isEmpty()) {
               this.send(sender, "&7Keine Links konfiguriert. Nutze &f/links add <id> <url> [Name]&7.");
            } else {
               for (LinkEntry entry : this.links.values()) {
                  String state = entry.enabled() ? "&aAN" : "&cAUS";
                  String aliasStr = entry.aliases().isEmpty() ? "" : " &8(Aliase: &7/" + String.join(", /", entry.aliases()) + "&8)";
                  this.send(sender, "&8[" + state + "&8] &e" + entry.id() + " &8» &f" + entry.url() + aliasStr);
               }
            }
            return true;
         }
         case "set", "seturl" -> {
            if (!hasAdmin) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            this.handleAdminSet(sender, args);
            return true;
         }
         case "add", "create" -> {
            if (!hasAdmin) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            this.handleAdminAdd(sender, args);
            return true;
         }
         case "remove", "delete", "del" -> {
            if (!hasAdmin) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            this.handleAdminRemove(sender, args);
            return true;
         }
         case "toggle" -> {
            if (!hasAdmin) {
               this.send(sender, "&cDazu hast du keine Rechte.");
               return true;
            }
            this.handleAdminToggle(sender, args);
            return true;
         }
         default -> {
            LinkEntry matched = LinksEngine.findByQuery(this.links.values(), sub, true, false);
            if (matched != null) {
               this.sendSingleLink(sender, matched);
               return true;
            }
            this.send(sender, "&cUnbekannter Link: &f" + args[0] + " &7(Übersicht: &e/links&7)");
            return true;
         }
      }
   }

   private void handleAdminSet(CommandSender sender, String[] args) {
      if (args.length < 3) {
         this.send(sender, "&7Verwendung: &f/links set <id> <url>");
         return;
      }
      String id = LinksEngine.normalizeId(args[1]);
      if (!this.links.containsKey(id)) {
         this.send(sender, "&cLink &f" + id + " &cexistiert nicht. Erstelle ihn mit &f/links add " + id + " <url> [Name]&c.");
         return;
      }
      String url = LinksEngine.normalizeUrl(args[2]);
      if (url == null) {
         this.send(sender, "&cUngültige URL: &f" + args[2] + " &8(Beispiel: https://discord.gg/dein-server)");
         return;
      }
      this.config.set("links." + id + ".url", url);
      this.save();
      this.loadLinksFromConfig();
      this.send(sender, "&aURL für &e" + id + " &agesetzt auf: &f" + url);
   }

   private void handleAdminAdd(CommandSender sender, String[] args) {
      if (args.length < 3) {
         this.send(sender, "&7Verwendung: &f/links add <id> <url> [Anzeigename]");
         return;
      }
      String id = LinksEngine.normalizeId(args[1]);
      if (id.isEmpty()) {
         this.send(sender, "&cUngültige Link-ID. Erlaubt sind Buchstaben, Ziffern, - und _.");
         return;
      }
      String url = LinksEngine.normalizeUrl(args[2]);
      if (url == null) {
         this.send(sender, "&cUngültige URL: &f" + args[2] + " &8(Beispiel: https://example.com)");
         return;
      }
      String displayName;
      if (args.length >= 4) {
         StringBuilder sb = new StringBuilder();
         for (int i = 3; i < args.length; i++) {
            if (i > 3) sb.append(' ');
            sb.append(args[i]);
         }
         displayName = sb.toString();
      } else {
         displayName = "&b&l" + capitalize(id);
      }

      String base = "links." + id + ".";
      this.config.set(base + "enabled", true);
      this.config.set(base + "name", displayName);
      this.config.set(base + "url", url);
      if (!this.config.contains(base + "description")) {
         this.config.set(base + "description", "&7Öffne unseren " + stripAmp(displayName) + "-Link!");
      }
      if (!this.config.contains(base + "icon")) {
         this.config.set(base + "icon", "PAPER");
      }
      if (!this.config.contains(base + "aliases")) {
         this.config.set(base + "aliases", List.of());
      }
      this.config.set(base + "direct-command", !LinksEngine.isReservedDirectCommand(id));
      this.save();
      this.loadLinksFromConfig();
      this.send(sender, "&aLink &e" + id + " &agespeichert (&f" + url + "&a)!"
         + (!LinksEngine.isReservedDirectCommand(id) ? " &7Direkt erreichbar über &e/" + id : ""));
   }

   private void handleAdminRemove(CommandSender sender, String[] args) {
      if (args.length < 2) {
         this.send(sender, "&7Verwendung: &f/links remove <id>");
         return;
      }
      String id = LinksEngine.normalizeId(args[1]);
      if (!this.config.contains("links." + id)) {
         this.send(sender, "&cLink &f" + id + " &cwurde nicht gefunden.");
         return;
      }
      this.config.set("links." + id, null);
      if (!this.config.contains("links")) {
         this.config.createSection("links");
      }
      this.save();
      this.loadLinksFromConfig();
      this.send(sender, "&aLink &e" + id + " &adauerhaft entfernt.");
   }

   private void handleAdminToggle(CommandSender sender, String[] args) {
      if (args.length < 2) {
         this.send(sender, "&7Verwendung: &f/links toggle <id>");
         return;
      }
      String id = LinksEngine.normalizeId(args[1]);
      LinkEntry current = this.links.get(id);
      if (current == null) {
         this.send(sender, "&cLink &f" + id + " &cwurde nicht gefunden.");
         return;
      }
      boolean next = !current.enabled();
      this.config.set("links." + id + ".enabled", next);
      this.save();
      this.loadLinksFromConfig();
      this.send(sender, "&aLink &e" + id + " &aist jetzt " + (next ? "&aaktiviert" : "&cdeaktiviert") + "&a.");
   }

   // ------------------------------------------------------------------ Klickbare Chat-Ausgabe & GUI

   private void sendAllLinksChat(CommandSender sender) {
      List<LinkEntry> active = this.getEnabledLinks();
      if (active.isEmpty()) {
         this.send(sender, "&7Es sind derzeit keine Links eingerichtet.");
         return;
      }
      String header = this.config.getString("header", "&8&m────────────&r &a&l✦ UNSERE LINKS ✦ &8&m────────────");
      String footer = this.config.getString("footer", "&8&m──────────────────────────────────────────");
      if (!header.isBlank()) {
         sender.sendMessage(LEGACY.deserialize(header));
      }
      for (LinkEntry entry : active) {
         sender.sendMessage(this.buildClickableLinkComponent(entry, false));
      }
      if (!footer.isBlank()) {
         sender.sendMessage(LEGACY.deserialize(footer));
      }
      if (sender instanceof Player p) {
         p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.5f, 1.25f);
      }
   }

   private void sendSingleLink(CommandSender sender, LinkEntry entry) {
      sender.sendMessage(this.buildClickableLinkComponent(entry, true));
      if (entry.description() != null && !entry.description().isBlank()) {
         this.send(sender, entry.description());
      }
      if (sender instanceof Player p) {
         p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.55f, 1.25f);
      }
   }

   private Component buildClickableLinkComponent(LinkEntry entry, boolean withPrefix) {
      String buttonText = this.config.getString("click-button-text", "&b&l[Link öffnen ↗]");
      String hoverRaw = this.config.getString(
         "click-hover-text",
         "&aKlicke, um &f{name} &aim Browser zu öffnen!\n&7URL: &e{url}"
      ).replace("{name}", stripAmp(entry.name())).replace("{url}", entry.url());

      Component button = LEGACY.deserialize(buttonText)
         .clickEvent(ClickEvent.openUrl(entry.url()))
         .hoverEvent(HoverEvent.showText(LEGACY.deserialize(hoverRaw)));

      String lead = withPrefix
         ? this.rawPrefix() + entry.name() + " &8» &7" + entry.url() + " "
         : " &8▪ " + entry.name() + " &8» &7" + entry.url() + " ";
      return LEGACY.deserialize(lead).append(button);
   }

   private void openLinksGui(Player player) {
      List<LinkEntry> active = this.getEnabledLinks();
      if (active.isEmpty()) {
         this.send(player, "&7Es sind derzeit keine Links eingerichtet.");
         return;
      }
      int rows = active.size() <= 7 ? 3 : (active.size() <= 14 ? 4 : 5);
      LinksGuiHolder holder = new LinksGuiHolder();
      String title = this.config.getString("gui-title", "&8✦ &a&lUnsere Links &8» &eKlicke für Link");
      Inventory inv = Bukkit.createInventory(holder, rows * 9, LEGACY.deserialize(title));
      holder.inventory = inv;

      ItemStack dark = makeGuiItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of(), false);
      ItemStack accent = makeGuiItem(Material.LIME_STAINED_GLASS_PANE, " ", List.of(), false);
      int size = rows * 9;
      for (int i = 0; i < size; i++) {
         int r = i / 9;
         int c = i % 9;
         if (r == 0 || r == rows - 1 || c == 0 || c == 8) {
            boolean corner = (r == 0 || r == rows - 1) && (c == 0 || c == 8);
            inv.setItem(i, corner ? accent : dark);
         }
      }

      List<Integer> innerSlots = new ArrayList<>();
      for (int r = 1; r < rows - 1; r++) {
         for (int c = 1; c <= 7; c++) {
            innerSlots.add(r * 9 + c);
         }
      }

      for (int i = 0; i < active.size() && i < innerSlots.size(); i++) {
         LinkEntry entry = active.get(i);
         int slot = innerSlots.get(i);
         Material mat = Material.matchMaterial(entry.iconName() == null ? "PAPER" : entry.iconName().trim().toUpperCase(Locale.ROOT));
         if (mat == null || !mat.isItem()) {
            mat = Material.PAPER;
         }
         List<String> lore = new ArrayList<>();
         lore.add("&8&m────────────────────────");
         if (entry.description() != null && !entry.description().isBlank()) {
            lore.add(entry.description());
            lore.add("");
         }
         lore.add("&7URL: &e" + entry.url());
         if (entry.directCommand() && !LinksEngine.isReservedDirectCommand(entry.id())) {
            lore.add("&7Befehl: &f/" + entry.id());
         }
         lore.add("&8&m────────────────────────");
         lore.add("&a▶ Klicke für den Link im Chat!");

         inv.setItem(slot, makeGuiItem(mat, entry.name(), lore, false));
         holder.slotLinks.put(slot, entry);
      }

      inv.setItem(size - 5, makeGuiItem(Material.BARRIER, "&cSchließen", List.of(), false));
      player.openInventory(inv);
   }

   @EventHandler
   public void onLinksGuiClick(InventoryClickEvent event) {
      if (!(event.getView().getTopInventory().getHolder() instanceof LinksGuiHolder holder)) {
         return;
      }
      event.setCancelled(true);
      if (!(event.getWhoClicked() instanceof Player player)) {
         return;
      }
      if (event.getClickedInventory() == null || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
         return;
      }
      int rawSlot = event.getRawSlot();
      if (rawSlot == event.getView().getTopInventory().getSize() - 5) {
         player.closeInventory();
         return;
      }
      LinkEntry clicked = holder.slotLinks.get(rawSlot);
      if (clicked != null) {
         player.closeInventory();
         this.sendSingleLink(player, clicked);
      }
   }

   @EventHandler
   public void onLinksGuiDrag(InventoryDragEvent event) {
      if (event.getView().getTopInventory().getHolder() instanceof LinksGuiHolder) {
         event.setCancelled(true);
      }
   }

   // ------------------------------------------------------------------ Tab-Complete

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      boolean hasUse = this.hasFeaturePermission(sender, USE_PERMISSION);
      boolean hasAdmin = this.hasFeaturePermission(sender, ADMIN_PERMISSION);
      if (!hasUse && !hasAdmin) {
         return List.of();
      }
      String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
      List<String> out = new ArrayList<>();
      if (args.length == 1) {
         out.add("gui");
         for (LinkEntry entry : this.getEnabledLinks()) {
            out.add(entry.id());
         }
         if (hasAdmin) {
            out.addAll(List.of("set", "add", "remove", "toggle", "list", "reload"));
         }
      } else if (args.length == 2 && hasAdmin) {
         String sub = args[0].toLowerCase(Locale.ROOT);
         if (sub.equals("set") || sub.equals("seturl") || sub.equals("remove") || sub.equals("delete") || sub.equals("del") || sub.equals("toggle")) {
            out.addAll(this.links.keySet());
         }
      } else if (args.length == 3 && hasAdmin) {
         String sub = args[0].toLowerCase(Locale.ROOT);
         if (sub.equals("set") || sub.equals("seturl") || sub.equals("add") || sub.equals("create")) {
            out.add("https://");
         }
      }
      out.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(prefix));
      return out;
   }

   // ------------------------------------------------------------------ Helfer

   private static String capitalize(String s) {
      if (s == null || s.isEmpty()) return "";
      return Character.toUpperCase(s.charAt(0)) + s.substring(1);
   }

   private static String stripAmp(String text) {
      if (text == null) return "";
      return text.replaceAll("&[0-9a-fk-orA-FK-OR]", "");
   }

   private static ItemStack makeGuiItem(Material mat, String name, List<String> lore, boolean glint) {
      ItemStack stack = new ItemStack(mat);
      ItemMeta meta = stack.getItemMeta();
      if (meta != null) {
         meta.displayName(LEGACY.deserialize(name));
         if (lore != null && !lore.isEmpty()) {
            List<Component> comps = new ArrayList<>(lore.size());
            for (String line : lore) {
               comps.add(LEGACY.deserialize(line));
            }
            meta.lore(comps);
         }
         if (glint) {
            meta.setEnchantmentGlintOverride(true);
         }
         stack.setItemMeta(meta);
      }
      return stack;
   }
}
