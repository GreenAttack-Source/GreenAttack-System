package de.greenattack.system;

import de.greenattack.system.features.AktionshausFeature;
import de.greenattack.system.features.BountyFeature;
import de.greenattack.system.features.CookieClickerFeature;
import de.greenattack.system.features.DiscordSyncFeature;
import de.greenattack.system.features.FeatureModule;
import de.greenattack.system.features.GeldMetaFeature;
import de.greenattack.system.features.DailyFeature;
import de.greenattack.system.features.ItemsAdderFeature;
import de.greenattack.system.features.LinksFeature;
import de.greenattack.system.features.KontoFeature;
import de.greenattack.system.features.KristallShopFeature;
import de.greenattack.system.features.ParkourFeature;
import de.greenattack.system.features.ProfilFeature;
import de.greenattack.system.features.QuestFeature;
import de.greenattack.system.features.TradeFeature;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Modernes 6-Reihen-Hilfemenue (/ga help & /greenattack help) fuer GreenAttack-System.
 * Zeigt ausschliesslich aktivierte Befehle an, fuer die der Spieler tatsaechlich Rechte besitzt
 * (inkl. strikter LuckPerms true/false Auswertung).
 */
public final class HelpMenuGui implements Listener {

    public static final String HELP_PERMISSION = "system.help";
    private static final int INVENTORY_SIZE = 54;
    private static final int[] CONTENT_SLOTS = {
            10, 11, 12, 13, 14, 15, 16,
            19, 20, 21, 22, 23, 24, 25,
            28, 29, 30, 31, 32, 33, 34,
            37, 38, 39, 40, 41, 42, 43
    };
    private static final int[] SIDE_BORDER_SLOTS = { 9, 17, 18, 26, 27, 35, 36, 44 };
    private static final int SLOT_PREV = 45;
    private static final int SLOT_INFO = 48;
    private static final int SLOT_CLOSE = 49;
    private static final int SLOT_FILTER = 50;
    private static final int SLOT_NEXT = 53;

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final GreenAttackSystemPlugin plugin;
    private final List<CommandEntry> entries;

    public HelpMenuGui(GreenAttackSystemPlugin plugin) {
        this.plugin = plugin;
        this.entries = this.buildRegistry();
    }

    /** Paket-interner Konstruktor fuer Unit-Tests ohne laufenden Paper-Server. */
    HelpMenuGui() {
        this.plugin = null;
        this.entries = buildStaticMetadataRegistry();
    }

    public enum Category {
        ALL("alle", "Alle Befehle", Material.NETHER_STAR, "#4ade80", "Alle deine freigeschalteten Befehle."),
        ECONOMY("wirtschaft", "Wirtschaft & Markt", Material.EMERALD, "#34d399", "Geld, Markt, Verkauf, Auktionshaus & Ränge."),
        CLAIMS_PVP("gebiete", "Gebiete, PvP & Clans", Material.DIAMOND_SWORD, "#38bdf8", "Chunk-Claims, Clans, PvP & 1v1-Duelle."),
        TELEPORT("teleport", "Teleport & Homes", Material.ENDER_PEARL, "#a78bfa", "Spawn, RTP, Homes & TPA-Teleports."),
        UTILITY("komfort", "Komfort & Extras", Material.ENDER_CHEST, "#2dd4bf", "Endertruhe, Chat, Spielzeit, Codes & Discord."),
        ADMIN("admin", "Admin & Team", Material.COMMAND_BLOCK, "#facc15", "Server-Verwaltung & Team-Werkzeuge.");

        private final String key;
        private final String displayName;
        private final Material icon;
        private final String accentHex;
        private final String shortInfo;

        Category(String key, String displayName, Material icon, String accentHex, String shortInfo) {
            this.key = key;
            this.displayName = displayName;
            this.icon = icon;
            this.accentHex = accentHex;
            this.shortInfo = shortInfo;
        }

        public String key() {
            return this.key;
        }

        public String displayName() {
            return this.displayName;
        }

        public Material icon() {
            return this.icon;
        }

        public String accentHex() {
            return this.accentHex;
        }

        public String shortInfo() {
            return this.shortInfo;
        }

        public static Category matchInput(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            String lower = raw.trim().toLowerCase(Locale.ROOT);
            for (Category cat : values()) {
                if (cat.key.equals(lower) || cat.displayName.toLowerCase(Locale.ROOT).startsWith(lower)) {
                    return cat;
                }
            }
            return switch (lower) {
                case "eco", "economy", "markt", "market", "geld", "shop" -> ECONOMY;
                case "pvp", "clan", "clans", "chunk", "chunks", "claim", "duel" -> CLAIMS_PVP;
                case "tp", "tpa", "home", "homes", "spawn", "rtp" -> TELEPORT;
                case "extra", "extras", "utility", "discord", "codes" -> UTILITY;
                case "team", "mod", "moderation", "staff" -> ADMIN;
                default -> null;
            };
        }
    }

    public record CommandEntry(
            String commandKey,
            String displayLabel,
            Category category,
            Material icon,
            String description,
            String usage,
            List<String> aliases,
            boolean directExecutable,
            boolean adminStyle,
            BooleanSupplier enabledCheck,
            Predicate<CommandSender> accessCheck
    ) {
        public boolean isEnabled() {
            return this.enabledCheck == null || this.enabledCheck.getAsBoolean();
        }

        public boolean canUse(CommandSender sender) {
            return this.isEnabled() && (this.accessCheck == null || this.accessCheck.test(sender));
        }

        public boolean matchesSearch(String query) {
            if (query == null || query.isBlank()) {
                return true;
            }
            String q = query.trim().toLowerCase(Locale.ROOT);
            if (this.commandKey.toLowerCase(Locale.ROOT).contains(q)
                    || this.displayLabel.toLowerCase(Locale.ROOT).contains(q)
                    || this.description.toLowerCase(Locale.ROOT).contains(q)
                    || this.usage.toLowerCase(Locale.ROOT).contains(q)
                    || this.category.key().contains(q)
                    || this.category.displayName().toLowerCase(Locale.ROOT).contains(q)) {
                return true;
            }
            for (String alias : this.aliases) {
                if (alias.toLowerCase(Locale.ROOT).contains(q)) {
                    return true;
                }
            }
            return false;
        }
    }

    public boolean canOpenHelp(CommandSender sender) {
        if (sender == null) {
            return false;
        }
        if (this.plugin != null && this.plugin.isPermissionExplicitlyDenied(sender, HELP_PERMISSION)) {
            return false;
        }
        return true;
    }

    public List<CommandEntry> getAccessibleEntries(CommandSender sender) {
        List<CommandEntry> result = new ArrayList<>();
        for (CommandEntry entry : this.entries) {
            if (entry.canUse(sender)) {
                result.add(entry);
            }
        }
        return result;
    }

    public List<Category> getAvailableCategories(List<CommandEntry> accessible) {
        List<Category> cats = new ArrayList<>();
        if (accessible == null || accessible.isEmpty()) {
            return cats;
        }
        cats.add(Category.ALL);
        for (Category cat : Category.values()) {
            if (cat == Category.ALL) {
                continue;
            }
            for (CommandEntry entry : accessible) {
                if (entry.category() == cat) {
                    cats.add(cat);
                    break;
                }
            }
        }
        return cats;
    }

    public List<String> getTabSuggestions(CommandSender sender, String partial) {
        if (!this.canOpenHelp(sender)) {
            return List.of();
        }
        String lower = partial == null ? "" : partial.toLowerCase(Locale.ROOT);
        List<CommandEntry> accessible = this.getAccessibleEntries(sender);
        List<String> out = new ArrayList<>();
        for (Category cat : this.getAvailableCategories(accessible)) {
            if (cat.key().startsWith(lower)) {
                out.add(cat.key());
            }
        }
        return out;
    }

    public void open(CommandSender sender, String rawFilter) {
        if (!this.canOpenHelp(sender)) {
            sender.sendMessage(MM.deserialize("<color:#16a34a>GreenAttack-System</color> <dark_gray>»</dark_gray> <red>Dazu hast du keine Berechtigung.</red>"));
            return;
        }
        Category matchedCategory = Category.matchInput(rawFilter);
        String searchQuery = (matchedCategory == null && rawFilter != null && !rawFilter.isBlank()) ? rawFilter.trim() : null;
        Category initialCategory = matchedCategory != null ? matchedCategory : Category.ALL;

        if (sender instanceof Player player) {
            this.openGui(player, initialCategory, 0, searchQuery);
        } else {
            this.sendConsoleHelp(sender, initialCategory, searchQuery);
        }
    }

    public void openGui(Player player, Category category, int page, String searchQuery) {
        List<CommandEntry> accessible = this.getAccessibleEntries(player);
        if (accessible.isEmpty()) {
            player.sendMessage(MM.deserialize(
                    "<gradient:#16a34a:#4ade80><bold>GreenAttack-System</bold></gradient> <dark_gray>»</dark_gray> "
                            + "<gray>Für dich sind aktuell keine Befehle freigeschaltet.</gray>"
            ));
            return;
        }

        List<Category> visibleCategories = this.getAvailableCategories(accessible);
        Category activeCategory = visibleCategories.contains(category) ? category : Category.ALL;
        List<CommandEntry> filtered = filterEntries(accessible, activeCategory, searchQuery);

        int pageSize = CONTENT_SLOTS.length;
        int totalPages = Math.max(1, (int) Math.ceil(filtered.size() / (double) pageSize));
        int safePage = Math.max(0, Math.min(page, totalPages - 1));

        String titleSuffix = searchQuery != null
                ? "<color:#facc15>Suche: " + escapeMm(searchQuery) + "</color>"
                : "<color:" + activeCategory.accentHex() + ">" + escapeMm(activeCategory.displayName()) + "</color>";
        Component title = MM.deserialize(
                "<gradient:#16a34a:#4ade80><bold>✦ GreenAttack</bold></gradient> <dark_gray>»</dark_gray> "
                        + titleSuffix
                        + (totalPages > 1 ? " <dark_gray>(" + (safePage + 1) + "/" + totalPages + ")</dark_gray>" : "")
        );

        HelpMenuHolder holder = new HelpMenuHolder(activeCategory, safePage, totalPages, searchQuery, visibleCategories);
        Inventory inv = Bukkit.createInventory(holder, INVENTORY_SIZE, title);
        holder.setInventory(inv);

        // 1. Rahmen (Kopf- & Fusszeile + Seitenrahmen)
        ItemStack topGlass = makeFiller(Material.GRAY_STAINED_GLASS_PANE);
        ItemStack sideGlass = makeFiller(Material.BLACK_STAINED_GLASS_PANE);
        ItemStack footerGlass = makeFiller(Material.GRAY_STAINED_GLASS_PANE);
        for (int i = 0; i < 9; i++) {
            inv.setItem(i, topGlass);
        }
        for (int slot : SIDE_BORDER_SLOTS) {
            inv.setItem(slot, sideGlass);
        }
        for (int i = 45; i < 54; i++) {
            inv.setItem(i, footerGlass);
        }

        // 2. Zentrierte Kategorie-Tabs in Zeile 1 (nur Kategorien mit >= 1 freigeschaltetem Befehl!)
        int[] tabSlots = computeCenteredTabSlots(visibleCategories.size());
        for (int i = 0; i < visibleCategories.size() && i < tabSlots.length; i++) {
            Category tab = visibleCategories.get(i);
            int count = countCategory(accessible, tab);
            boolean selected = (tab == activeCategory && searchQuery == null);
            inv.setItem(tabSlots[i], buildCategoryTab(tab, count, selected));
            holder.tabSlotToCategory.put(tabSlots[i], tab);
        }

        // 3. Befehle im 4x7 Showcase-Raster
        if (filtered.isEmpty()) {
            inv.setItem(22, buildEmptySearchItem(searchQuery));
        } else {
            int start = safePage * pageSize;
            int end = Math.min(filtered.size(), start + pageSize);
            for (int idx = start; idx < end; idx++) {
                CommandEntry entry = filtered.get(idx);
                int slot = CONTENT_SLOTS[idx - start];
                inv.setItem(slot, buildCommandItem(entry));
                holder.contentSlotToEntry.put(slot, entry);
            }
        }

        // 4. Navigations- & Info-Leiste in Zeile 6
        if (safePage > 0) {
            inv.setItem(SLOT_PREV, buildNavArrow(false, safePage, totalPages));
        }
        if (safePage + 1 < totalPages) {
            inv.setItem(SLOT_NEXT, buildNavArrow(true, safePage, totalPages));
        }
        inv.setItem(SLOT_INFO, buildInfoItem(accessible.size(), filtered.size(), safePage + 1, totalPages));
        inv.setItem(SLOT_CLOSE, buildCloseItem());
        inv.setItem(SLOT_FILTER, buildFilterInfoItem(searchQuery));

        player.openInventory(inv);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof HelpMenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot == SLOT_CLOSE) {
            playUiClick(player, 0.9f);
            player.closeInventory();
            return;
        }
        if (slot == SLOT_PREV && holder.page > 0) {
            playUiClick(player, 1.15f);
            this.openGui(player, holder.category, holder.page - 1, holder.searchQuery);
            return;
        }
        if (slot == SLOT_NEXT && holder.page + 1 < holder.totalPages) {
            playUiClick(player, 1.15f);
            this.openGui(player, holder.category, holder.page + 1, holder.searchQuery);
            return;
        }
        if (slot == SLOT_FILTER && holder.searchQuery != null) {
            playUiClick(player, 1.0f);
            this.openGui(player, Category.ALL, 0, null);
            return;
        }
        Category clickedTab = holder.tabSlotToCategory.get(slot);
        if (clickedTab != null) {
            playUiClick(player, 1.25f);
            this.openGui(player, clickedTab, 0, null);
            return;
        }
        CommandEntry clickedEntry = holder.contentSlotToEntry.get(slot);
        if (clickedEntry != null) {
            if (!clickedEntry.canUse(player)) {
                playUiClick(player, 0.6f);
                this.openGui(player, holder.category, holder.page, holder.searchQuery);
                return;
            }
            boolean leftClick = event.getClick() == ClickType.LEFT || event.getClick() == ClickType.SHIFT_LEFT;
            player.closeInventory();
            if (clickedEntry.directExecutable() && leftClick) {
                playUiClick(player, 1.35f);
                String cmdToRun = clickedEntry.displayLabel();
                if (this.plugin != null) {
                    this.plugin.getServer().getScheduler().runTask(this.plugin, () -> {
                        if (player.isOnline()) {
                            player.performCommand(cmdToRun);
                        }
                    });
                }
            } else {
                playUiClick(player, 1.1f);
                String suggest = "/" + clickedEntry.displayLabel() + (clickedEntry.directExecutable() ? "" : " ");
                Component msg = Component.empty()
                        .append(MM.deserialize("<gradient:#16a34a:#4ade80><bold>GreenAttack</bold></gradient> <dark_gray>»</dark_gray> "))
                        .append(MM.deserialize("<color:#4ade80><bold>[▸ " + escapeMm(clickedEntry.usage()) + "]</bold></color>")
                                .clickEvent(ClickEvent.suggestCommand(suggest))
                                .hoverEvent(HoverEvent.showText(MM.deserialize(
                                        "<color:#4ade80>Klicken, um den Befehl in den Chat einzufügen</color>\n<gray>"
                                                + escapeMm(clickedEntry.description()) + "</gray>"
                                ))))
                        .append(MM.deserialize(" <dark_gray>—</dark_gray> <gray>" + escapeMm(clickedEntry.description()) + "</gray>"));
                player.sendMessage(msg);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof HelpMenuHolder) {
            event.setCancelled(true);
        }
    }

    private void sendConsoleHelp(CommandSender sender, Category category, String searchQuery) {
        List<CommandEntry> accessible = this.getAccessibleEntries(sender);
        List<CommandEntry> filtered = filterEntries(accessible, category, searchQuery);
        sender.sendMessage(MM.deserialize(
                "<gradient:#16a34a:#4ade80><bold>GreenAttack-System</bold></gradient> <dark_gray>»</dark_gray> "
                        + "<gray>Befehle (" + filtered.size() + "):</gray>"
        ));
        for (CommandEntry entry : filtered) {
            sender.sendMessage(MM.deserialize(
                    " <color:#4ade80>" + escapeMm(entry.usage()) + "</color> <dark_gray>—</dark_gray> <gray>"
                            + escapeMm(entry.description()) + "</gray>"
            ));
        }
    }

    private ItemStack buildCategoryTab(Category tab, int count, boolean selected) {
        ItemStack stack = new ItemStack(tab.icon());
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            String titleMm = selected
                    ? "<color:" + tab.accentHex() + "><bold>✦ " + escapeMm(tab.displayName()) + "</bold></color>"
                    : "<gray>" + escapeMm(tab.displayName()) + "</gray>";
            meta.displayName(noItalic(MM.deserialize(titleMm)));
            List<Component> lore = new ArrayList<>();
            lore.add(noItalic(MM.deserialize("<gray>" + escapeMm(tab.shortInfo()) + "</gray>")));
            lore.add(Component.empty());
            lore.add(noItalic(MM.deserialize("<dark_gray>▸</dark_gray> <gray>Verfügbar:</gray> <color:" + tab.accentHex() + "><bold>" + count + "</bold></color>")));
            if (selected) {
                lore.add(noItalic(MM.deserialize("<color:#4ade80>✔ Aktiv ausgewählt</color>")));
                applyGlint(meta);
            } else {
                lore.add(noItalic(MM.deserialize("<color:#a3e635>▸ Klick zum Filtern</color>")));
            }
            meta.lore(lore);
            hideItemNoise(meta);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack buildCommandItem(CommandEntry entry) {
        ItemStack stack = new ItemStack(entry.icon());
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            String color = entry.adminStyle() ? "#facc15" : "#4ade80";
            meta.displayName(noItalic(MM.deserialize("<color:" + color + "><bold>/" + escapeMm(entry.displayLabel()) + "</bold></color>")));

            List<Component> lore = new ArrayList<>();
            lore.add(noItalic(MM.deserialize("<white>" + escapeMm(entry.description()) + "</white>")));
            lore.add(Component.empty());
            lore.add(noItalic(MM.deserialize("<dark_gray>▸</dark_gray> <gray>Nutzung:</gray> <color:#e2e8f0>" + escapeMm(entry.usage()) + "</color>")));

            if (!entry.aliases().isEmpty()) {
                String aliasJoined = String.join(", ", entry.aliases().stream().map(a -> "/" + a).toList());
                lore.add(noItalic(MM.deserialize("<dark_gray>▸</dark_gray> <gray>Aliase:</gray> <color:#a3e635>" + escapeMm(aliasJoined) + "</color>")));
            }
            lore.add(noItalic(MM.deserialize("<dark_gray>▸</dark_gray> <gray>Kurz-Prefix:</gray> <color:#86efac>/ga-system:" + escapeMm(entry.displayLabel()) + "</color>")));
            lore.add(Component.empty());
            if (entry.directExecutable()) {
                lore.add(noItalic(MM.deserialize("<color:#4ade80>▸ Linksklick:</color> <gray>Direkt ausführen</gray>")));
                lore.add(noItalic(MM.deserialize("<color:#facc15>▸ Rechtsklick:</color> <gray>In Chat einfügen</gray>")));
            } else {
                lore.add(noItalic(MM.deserialize("<color:#4ade80>▸ Klick:</color> <gray>In Chat einfügen</gray>")));
            }

            meta.lore(lore);
            hideItemNoise(meta);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack buildNavArrow(boolean next, int currentPage, int totalPages) {
        ItemStack stack = new ItemStack(Material.ARROW);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            int target = next ? currentPage + 2 : currentPage;
            meta.displayName(noItalic(MM.deserialize(
                    next ? "<color:#4ade80><bold>Nächste Seite ▸</bold></color>" : "<color:#4ade80><bold>◂ Vorherige Seite</bold></color>"
            )));
            meta.lore(List.of(noItalic(MM.deserialize("<gray>Wechselt zu Seite <white>" + target + "</white> von <white>" + totalPages + "</white>.</gray>"))));
            hideItemNoise(meta);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack buildInfoItem(int totalAccessible, int shownInView, int pageOneBased, int totalPages) {
        String version = this.plugin != null && this.plugin.getUpdateChecker() != null
                ? this.plugin.getUpdateChecker().getCurrentVersion()
                : "5.6";
        ItemStack stack = new ItemStack(Material.BOOK);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(noItalic(MM.deserialize("<gradient:#16a34a:#4ade80><bold>GreenAttack-System v" + escapeMm(version) + "</bold></gradient>")));
            meta.lore(List.of(
                    noItalic(MM.deserialize("<dark_gray>▸</dark_gray> <gray>Freigeschaltet:</gray> <color:#4ade80><bold>" + totalAccessible + " Befehle</bold></color>")),
                    noItalic(MM.deserialize("<dark_gray>▸</dark_gray> <gray>In dieser Ansicht:</gray> <white>" + shownInView + "</white>")),
                    noItalic(MM.deserialize("<dark_gray>▸</dark_gray> <gray>Seite:</gray> <white>" + pageOneBased + " / " + totalPages + "</white>")),
                    Component.empty(),
                    noItalic(MM.deserialize("<gray>Kürzel:</gray> <color:#a3e635>/ga</color> <dark_gray>&</dark_gray> <color:#a3e635>/ga-system:<befehl></color>"))
            ));
            applyGlint(meta);
            hideItemNoise(meta);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack buildCloseItem() {
        ItemStack stack = new ItemStack(Material.BARRIER);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(noItalic(MM.deserialize("<color:#f87171><bold>✖ Schließen</bold></color>")));
            meta.lore(List.of(noItalic(MM.deserialize("<gray>Schließt das Hilfemenü.</gray>"))));
            hideItemNoise(meta);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack buildFilterInfoItem(String searchQuery) {
        ItemStack stack = new ItemStack(searchQuery != null ? Material.NAME_TAG : Material.SPYGLASS);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            if (searchQuery != null) {
                meta.displayName(noItalic(MM.deserialize("<color:#facc15><bold>Suche aktiv:</bold></color> <white>" + escapeMm(searchQuery) + "</white>")));
                meta.lore(List.of(
                        noItalic(MM.deserialize("<gray>Zeigt nur passende Befehle.</gray>")),
                        Component.empty(),
                        noItalic(MM.deserialize("<color:#f87171>▸ Klick zum Zurücksetzen</color>"))
                ));
                applyGlint(meta);
            } else {
                meta.displayName(noItalic(MM.deserialize("<color:#38bdf8><bold>Schnellsuche</bold></color>")));
                meta.lore(List.of(
                        noItalic(MM.deserialize("<gray>Nutze <color:#a3e635>/ga help <Suchwort></color></gray>")),
                        noItalic(MM.deserialize("<gray>oder wähle oben eine Kategorie.</gray>"))
                ));
            }
            hideItemNoise(meta);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack buildEmptySearchItem(String searchQuery) {
        ItemStack stack = new ItemStack(Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(noItalic(MM.deserialize("<color:#f87171><bold>Keine Treffer</bold></color>")));
            meta.lore(List.of(
                    noItalic(MM.deserialize("<gray>Kein freigeschalteter Befehl passt zu</gray>")),
                    noItalic(MM.deserialize("<white>\"" + escapeMm(searchQuery == null ? "" : searchQuery) + "\"</white><gray>.</gray>"))
            ));
            hideItemNoise(meta);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static ItemStack makeFiller(Material material) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.empty());
            try {
                meta.setHideTooltip(true);
            } catch (Throwable ignored) {
            }
            hideItemNoise(meta);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static void applyGlint(ItemMeta meta) {
        try {
            meta.setEnchantmentGlintOverride(true);
        } catch (Throwable ignored) {
        }
    }

    private static void hideItemNoise(ItemMeta meta) {
        for (ItemFlag flag : ItemFlag.values()) {
            try {
                meta.addItemFlags(flag);
            } catch (Throwable ignored) {
            }
        }
    }

    private static Component noItalic(Component component) {
        return component.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    private static void playUiClick(Player player, float pitch) {
        try {
            Sound sound = Registry.SOUNDS.get(NamespacedKey.minecraft("ui.button.click"));
            if (sound != null) {
                player.playSound(player.getLocation(), sound, 0.45f, pitch);
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            player.playSound(player.getLocation(), "minecraft:ui.button.click", 0.45f, pitch);
        } catch (Throwable ignored) {
        }
    }

    static List<CommandEntry> filterEntries(List<CommandEntry> source, Category category, String searchQuery) {
        List<CommandEntry> out = new ArrayList<>();
        for (CommandEntry entry : source) {
            if (category != Category.ALL && entry.category() != category) {
                continue;
            }
            if (!entry.matchesSearch(searchQuery)) {
                continue;
            }
            out.add(entry);
        }
        out.sort(Comparator.comparingInt((CommandEntry e) -> e.category().ordinal())
                .thenComparing(CommandEntry::adminStyle)
                .thenComparing(e -> e.displayLabel().toLowerCase(Locale.ROOT)));
        return out;
    }

    static int countCategory(List<CommandEntry> accessible, Category cat) {
        if (cat == Category.ALL) {
            return accessible.size();
        }
        int c = 0;
        for (CommandEntry entry : accessible) {
            if (entry.category() == cat) {
                c++;
            }
        }
        return c;
    }

    static int[] computeCenteredTabSlots(int count) {
        return switch (count) {
            case 0 -> new int[0];
            case 1 -> new int[] { 4 };
            case 2 -> new int[] { 3, 5 };
            case 3 -> new int[] { 2, 4, 6 };
            case 4 -> new int[] { 2, 3, 5, 6 };
            case 5 -> new int[] { 2, 3, 4, 5, 6 };
            case 6 -> new int[] { 1, 2, 3, 5, 6, 7 };
            default -> new int[] { 1, 2, 3, 4, 5, 6, 7 };
        };
    }

    private static String escapeMm(String raw) {
        return raw == null ? "" : raw.replace("<", "\\<");
    }

    private boolean isFeatureEnabled(FeatureModule feature) {
        return feature != null && feature.isEnabled();
    }

    private Predicate<CommandSender> perm(String primary, String... extra) {
        List<String> primaries = List.of(primary);
        List<String> extras = extra == null ? List.of() : List.of(extra);
        return sender -> this.plugin != null && this.plugin.canUseCommandPermissions(sender, primaries, extras);
    }

    private Predicate<CommandSender> anyPerm(List<String> primaries, List<String> extras) {
        return sender -> this.plugin != null && this.plugin.canUseCommandPermissions(sender, primaries, extras);
    }

    private Predicate<CommandSender> cfgPerm(Supplier<FeatureModule> featureSupplier, String path, String fallback, String... extraFallbacks) {
        return sender -> {
            if (this.plugin == null) {
                return false;
            }
            FeatureModule feature = featureSupplier != null ? featureSupplier.get() : null;
            String configured = feature != null ? feature.getConfigString(path, fallback) : fallback;
            List<String> extras = extraFallbacks == null ? List.of() : List.of(extraFallbacks);
            return this.plugin.canUseCommandPermissions(sender, List.of(configured), extras);
        };
    }

    private List<CommandEntry> buildRegistry() {
        List<CommandEntry> list = new ArrayList<>();

        // ==================== WIRTSCHAFT & MARKT ====================
        list.add(new CommandEntry("balance", "bal", Category.ECONOMY, Material.GOLD_NUGGET,
                "Zeigt dein aktuelles Guthaben.", "/bal [Spieler]", List.of("balance"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getEconomyFeature()),
                perm("system.eco.balance", "system.eco")));

        list.add(new CommandEntry("balancetop", "baltop", Category.ECONOMY, Material.GOLDEN_HELMET,
                "Zeigt die reichsten Spieler.", "/baltop", List.of("balancetop"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getEconomyFeature()),
                perm("system.eco.balance", "system.eco")));

        list.add(new CommandEntry("pay", "pay", Category.ECONOMY, Material.SUNFLOWER,
                "Überweist Geld weltweit an einen Spieler.", "/pay <Spieler> <Betrag>", List.of(), false, false,
                () -> this.isFeatureEnabled(this.plugin.getPayFeature()),
                perm("system.pay")));

        list.add(new CommandEntry("payall", "payall", Category.ECONOMY, Material.GOLD_BLOCK,
                "Überweist jedem Online-Spieler weltweit Geld.", "/payall <Betrag>", List.of(), false, false,
                () -> this.isFeatureEnabled(this.plugin.getPayFeature()),
                perm("system.payall")));

        list.add(new CommandEntry("payinfo", "payinfo", Category.ECONOMY, Material.PAPER,
                "Zeigt letzte Geld-Überweisungen.", "/payinfo [Anzahl]", List.of(), true, true,
                () -> this.isFeatureEnabled(this.plugin.getPayFeature()),
                perm("system.pay.admin")));

        list.add(new CommandEntry("sell", "sell", Category.ECONOMY, Material.GOLD_INGOT,
                "Verkauft Items (GUI, hand, all, preis).", "/sell [hand|all|preis]", List.of(), true, false,
                () -> this.isFeatureEnabled(this.plugin.getSellFeature()),
                perm("system.sell")));

        list.add(new CommandEntry("market", "markt", Category.ECONOMY, Material.EMERALD,
                "Öffnet den dynamischen SMP-Markt.", "/markt", List.of("market"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getMarketFeature()),
                cfgPerm(() -> this.plugin.getMarketFeature(), "permissions.use", "system.market.use", "system.market.admin")));

        list.add(new CommandEntry("geldmeta", "geldmeta", Category.ECONOMY, Material.EXPERIENCE_BOTTLE,
                "Zeigt den aktiven Verkaufs-Bonus.", "/geldmeta", List.of("meta"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getGeldMetaFeature()),
                cfgPerm(() -> this.plugin.getGeldMetaFeature(), "permissions.use", GeldMetaFeature.DEFAULT_USE_PERMISSION, GeldMetaFeature.DEFAULT_ADMIN_PERMISSION)));

        list.add(new CommandEntry("aktionshaus", "ah", Category.ECONOMY, Material.CHEST,
                "Öffnet das Spieler-Auktionshaus.", "/ah [sell <Preis>|mine|claim]", List.of("aktionshaus", "auktionshaus"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getAktionshausFeature()),
                sender -> {
                    AktionshausFeature ah = this.plugin.getAktionshausFeature();
                    return ah != null && ah.canPlayerUse(sender);
                }));

        list.add(new CommandEntry("order", "order", Category.ECONOMY, Material.WRITABLE_BOOK,
                "Öffnet & erstellt Item-Kaufgesuche.", "/order [create|mine|claim]", List.of("orders", "bestellung"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getAktionshausFeature()),
                sender -> {
                    AktionshausFeature ah = this.plugin.getAktionshausFeature();
                    return ah != null && ah.canPlayerUse(sender);
                }));

        list.add(new CommandEntry("rank", "rank", Category.ECONOMY, Material.NETHER_STAR,
                "Öffnet den Kristall-Rangmarkt.", "/rank", List.of("ränge"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getRankFeature()),
                cfgPerm(() -> this.plugin.getRankFeature(), "permissions.use", "system.rank.use", "system.rank")));

        list.add(new CommandEntry("eco", "eco", Category.ECONOMY, Material.EMERALD_BLOCK,
                "Verwaltet Spielerguthaben (Admin).", "/eco <give|take|set|reset> <Spieler>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getEconomyFeature()),
                perm("system.eco")));

        list.add(new CommandEntry("kristall", "kristall", Category.ECONOMY, Material.DIAMOND,
                "Verwaltet Kristall-Konten (Admin).", "/kristall <give|set|take|reset> <Spieler>", List.of("ka", "kristalle"), false, true,
                () -> this.isFeatureEnabled(this.plugin.getKristallFeature()),
                cfgPerm(() -> this.plugin.getKristallFeature(), "permissions.admin", "system.kristall.admin")));

        list.add(new CommandEntry("kristallshop", "kristallshop", Category.ECONOMY, Material.NETHER_STAR,
                "Öffnet den Kristall-Shop (Upgrades, Booster & Keys).", "/kristallshop [upgrades|booster|rotation]", List.of("kshop", "cshop"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getKristallShopFeature()),
                perm(KristallShopFeature.USE_PERMISSION)));

        list.add(new CommandEntry("daily", "daily", Category.UTILITY, Material.SUNFLOWER,
                "Tägliche Belohnungen & 28-Tage-Login-Streak.", "/daily", List.of("belohnung", "streak"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getDailyFeature()),
                perm(DailyFeature.USE_PERMISSION)));

        list.add(new CommandEntry("quests", "quests", Category.UTILITY, Material.WRITABLE_BOOK,
                "Tägliche & wöchentliche Quests für Geld-Belohnungen.", "/quests [daily|weekly]", List.of("quest", "aufgaben"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getQuestFeature()),
                perm(QuestFeature.USE_PERMISSION)));

        list.add(new CommandEntry("trade", "trade", Category.ECONOMY, Material.EMERALD,
                "Sicherer Spieler-Handel für Items & Geld.", "/trade <Spieler|accept|deny|claim|toggle>", List.of("handeln"), false, false,
                () -> this.isFeatureEnabled(this.plugin.getTradeFeature()),
                perm(TradeFeature.USE_PERMISSION)));

        list.add(new CommandEntry("links", "links", Category.UTILITY, Material.COMPASS,
                "Zeigt klickbare Server- & Social-Links.", "/links [gui|<Name>]", List.of("social", "socials"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getLinksFeature()),
                perm(LinksFeature.USE_PERMISSION)));

        // ==================== GEBIETE, PVP & CLANS ====================
        list.add(new CommandEntry("chunk", "chunk", Category.CLAIMS_PVP, Material.GRASS_BLOCK,
                "Sichert & verwaltet deine Chunks.", "/chunk [claim|unclaim|trust|tp|list]", List.of("claim", "claims", "land"), false, false,
                () -> this.isFeatureEnabled(this.plugin.getClaimFeature()),
                cfgPerm(() -> this.plugin.getClaimFeature(), "permissions.use", "claim.use", "system.claim.use", "claim.admin")));

        list.add(new CommandEntry("chunkadmin", "chunkadmin", Category.CLAIMS_PVP, Material.BEDROCK,
                "Admin-Verwaltung fremder Chunks.", "/chunkadmin <unclaim|settings|tp|ban>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getClaimFeature()),
                anyPerm(List.of("claim.admin", "claim.admin.unclaim", "claim.admin.settings.title", "claim.admin.ban", "system.claim.admin"), List.of())));

        list.add(new CommandEntry("clan", "clan", Category.CLAIMS_PVP, Material.WHITE_BANNER,
                "Clan-Menü, /clan top GUI & Clan-Chat.", "/clan", List.of(), true, false,
                () -> this.isFeatureEnabled(this.plugin.getClanFeature()),
                perm("system.clan.use", "system.clan.admin")));

        list.add(new CommandEntry("clanadmin", "clanadmin", Category.CLAIMS_PVP, Material.RED_BANNER,
                "Verwaltet alle Clans als Admin.", "/clanadmin <disband|kick|tresor|settings>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getClanFeature()),
                perm("system.clan.admin")));

        list.add(new CommandEntry("pvp", "pvp", Category.CLAIMS_PVP, Material.IRON_SWORD,
                "Schaltet dein persönliches PvP um.", "/pvp [an|aus]", List.of(), true, false,
                () -> this.isFeatureEnabled(this.plugin.getPvpFeature()),
                perm("system.pvp", "system.pvp.admin")));

        list.add(new CommandEntry("bounty", "bounty", Category.CLAIMS_PVP, Material.WITHER_SKELETON_SKULL,
                "Kopfgeld-GUI, Kopfgeld ab 2.5k setzen & Top-Jäger.", "/bounty [set <Spieler> <Betrag>|info|top]", List.of("kopfgeld", "bounties"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getBountyFeature()),
                perm(BountyFeature.USE_PERMISSION, BountyFeature.ADMIN_PERMISSION)));

        list.add(new CommandEntry("bountyadmin", "bountyadmin", Category.CLAIMS_PVP, Material.SKELETON_SKULL,
                "Admin-Verwaltung aktiver Kopfgelder.", "/bountyadmin <remove|refund|clear|reload>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getBountyFeature()),
                perm(BountyFeature.ADMIN_PERMISSION)));

        list.add(new CommandEntry("duel", "duel", Category.CLAIMS_PVP, Material.DIAMOND_SWORD,
                "Fordert zu einem 1v1-Duell heraus.", "/duel <Spieler|watch|accept|leave>", List.of(), false, false,
                () -> this.isFeatureEnabled(this.plugin.getDuelFeature()),
                anyPerm(List.of("system.duel", "system.duel.watch"), List.of("system.duel.admin"))));

        list.add(new CommandEntry("dueladmin", "dueladmin", Category.CLAIMS_PVP, Material.NETHERITE_SWORD,
                "Verwaltet Duel-Kits & Arena-Config.", "/dueladmin <setkit|delkit|import|export>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getDuelFeature()),
                anyPerm(List.of("system.duel.admin", "system.duel.admin.setkit", "system.duel.admin.delkit"), List.of())));

        // ==================== TELEPORT & HOMES ====================
        list.add(new CommandEntry("spawn", "spawn", Category.TELEPORT, Material.BEACON,
                "Teleportiert dich zum Server-Spawn.", "/spawn", List.of("espawn"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getSpawnFeature()),
                perm("system.spawn", "system.spawn.admin")));

        list.add(new CommandEntry("rtp", "rtp", Category.TELEPORT, Material.COMPASS,
                "Zufälliger sicherer Teleport.", "/rtp", List.of(), true, false,
                () -> this.isFeatureEnabled(this.plugin.getRtpFeature()),
                cfgPerm(() -> this.plugin.getRtpFeature(), "permissions.use", "system.rtp")));

        list.add(new CommandEntry("home", "home", Category.TELEPORT, Material.RED_BED,
                "Teleportiert zu einem deiner Homes.", "/home [Name]", List.of("h"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getHomeFeature()),
                cfgPerm(() -> this.plugin.getHomeFeature(), "permissions.home", "system.home", "system.home.admin")));

        list.add(new CommandEntry("sethome", "sethome", Category.TELEPORT, Material.LIME_BED,
                "Speichert einen neuen Home-Punkt.", "/sethome [Name]", List.of("seth"), false, false,
                () -> this.isFeatureEnabled(this.plugin.getHomeFeature()),
                cfgPerm(() -> this.plugin.getHomeFeature(), "permissions.sethome", "system.home.set", "system.home.admin")));

        list.add(new CommandEntry("delhome", "delhome", Category.TELEPORT, Material.BLACK_BED,
                "Löscht eines deiner Homes.", "/delhome <Name>", List.of("delh"), false, false,
                () -> this.isFeatureEnabled(this.plugin.getHomeFeature()),
                cfgPerm(() -> this.plugin.getHomeFeature(), "permissions.home", "system.home", "system.home.admin")));

        list.add(new CommandEntry("renamehome", "renamehome", Category.TELEPORT, Material.NAME_TAG,
                "Benennt eines deiner Homes um.", "/renamehome <Alt> <Neu>", List.of("rh"), false, false,
                () -> this.isFeatureEnabled(this.plugin.getHomeFeature()),
                cfgPerm(() -> this.plugin.getHomeFeature(), "permissions.home", "system.home", "system.home.admin")));

        list.add(new CommandEntry("tpa", "tpa", Category.TELEPORT, Material.ENDER_PEARL,
                "Sendet eine Teleport-Anfrage.", "/tpa <Spieler>", List.of(), false, false,
                () -> this.isFeatureEnabled(this.plugin.getTeleportFeature()),
                cfgPerm(() -> this.plugin.getTeleportFeature(), "permissions.request", "system.tpa")));

        list.add(new CommandEntry("tpaaccept", "tpaaccept", Category.TELEPORT, Material.LIME_DYE,
                "Nimmt eine TPA-Anfrage an.", "/tpaaccept", List.of(), true, false,
                () -> this.isFeatureEnabled(this.plugin.getTeleportFeature()),
                cfgPerm(() -> this.plugin.getTeleportFeature(), "permissions.request", "system.tpa")));

        list.add(new CommandEntry("tpacancel", "tpacancel", Category.TELEPORT, Material.RED_DYE,
                "Lehnt eine TPA-Anfrage ab.", "/tpacancel", List.of(), true, false,
                () -> this.isFeatureEnabled(this.plugin.getTeleportFeature()),
                cfgPerm(() -> this.plugin.getTeleportFeature(), "permissions.request", "system.tpa")));

        list.add(new CommandEntry("tpaauto", "tpaauto", Category.TELEPORT, Material.REPEATER,
                "Auto-Annehmen für TPA umschalten.", "/tpaauto", List.of(), true, false,
                () -> this.isFeatureEnabled(this.plugin.getTeleportFeature()),
                cfgPerm(() -> this.plugin.getTeleportFeature(), "permissions.auto", "system.tpa.auto")));

        list.add(new CommandEntry("tpahere", "tpahere", Category.TELEPORT, Material.ENDER_EYE,
                "Fragt einen Spieler zu dir an.", "/tpahere <Spieler>", List.of("tpah"), false, false,
                () -> this.isFeatureEnabled(this.plugin.getTeleportFeature()),
                cfgPerm(() -> this.plugin.getTeleportFeature(), "permissions.request-here", "system.tpa.here")));

        list.add(new CommandEntry("tp", "tp", Category.TELEPORT, Material.CHORUS_FRUIT,
                "Teleportiert direkt zu einem Spieler.", "/tp <Spieler> [Ziel]", List.of("gatp"), false, true,
                () -> this.isFeatureEnabled(this.plugin.getTeleportFeature()),
                cfgPerm(() -> this.plugin.getTeleportFeature(), "permissions.teleport", "system.tp")));

        list.add(new CommandEntry("tphere", "tphere", Category.TELEPORT, Material.LEAD,
                "Teleportiert einen Spieler zu dir.", "/tphere <Spieler>", List.of("tph"), false, true,
                () -> this.isFeatureEnabled(this.plugin.getTeleportFeature()),
                cfgPerm(() -> this.plugin.getTeleportFeature(), "permissions.teleport-here", "system.tp.here")));

        list.add(new CommandEntry("tpalookup", "tpalookup", Category.TELEPORT, Material.SPYGLASS,
                "Zeigt letzte TPA-/TP-Teleports.", "/tpalookup", List.of(), true, true,
                () -> this.isFeatureEnabled(this.plugin.getTeleportFeature()),
                cfgPerm(() -> this.plugin.getTeleportFeature(), "permissions.admin", "system.tpa.admin")));

        list.add(new CommandEntry("homeadmin", "homeadmin", Category.TELEPORT, Material.ORANGE_BED,
                "Verwaltet fremde Spieler-Homes.", "/homeadmin [set|remove] <Spieler>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getHomeFeature()),
                cfgPerm(() -> this.plugin.getHomeFeature(), "permissions.admin", "system.home.admin")));

        list.add(new CommandEntry("setspawn", "setspawn", Category.TELEPORT, Material.RESPAWN_ANCHOR,
                "Setzt Standard- oder Gruppenspawn.", "/setspawn [Gruppe|Spieler]", List.of("esetspawn"), false, true,
                () -> this.isFeatureEnabled(this.plugin.getSpawnFeature()),
                anyPerm(List.of("system.spawn.set", "system.spawn.set.group", "system.spawn.admin"), List.of())));

        list.add(new CommandEntry("haupt-world", "haupt-world", Category.TELEPORT, Material.FILLED_MAP,
                "Legt Hauptwelt für Neustart fest.", "/haupt-world", List.of(), false, true,
                () -> true,
                perm("system.admin")));

        // ==================== KOMFORT & EXTRAS ====================
        list.add(new CommandEntry("ec", "ec", Category.UTILITY, Material.ENDER_CHEST,
                "Öffnet deine mobile Endertruhe.", "/ec", List.of(), true, false,
                () -> this.isFeatureEnabled(this.plugin.getEcFeature()),
                cfgPerm(() -> this.plugin.getEcFeature(), "permissions.ec", "system.ec")));

        list.add(new CommandEntry("msg", "msg", Category.UTILITY, Material.OAK_SIGN,
                "Sendet eine private Nachricht.", "/msg <Spieler> <Nachricht>", List.of("tell", "w", "whisper"), false, false,
                () -> this.isFeatureEnabled(this.plugin.getMsgFeature()),
                cfgPerm(() -> this.plugin.getMsgFeature(), "permissions.use", "system.msg.use")));

        list.add(new CommandEntry("r", "r", Category.UTILITY, Material.FEATHER,
                "Antwortet auf die letzte /msg.", "/r <Nachricht>", List.of("reply"), false, false,
                () -> this.isFeatureEnabled(this.plugin.getMsgFeature()),
                cfgPerm(() -> this.plugin.getMsgFeature(), "permissions.use", "system.msg.use")));

        list.add(new CommandEntry("playtime", "playtime", Category.UTILITY, Material.CLOCK,
                "Zeigt deine aktive Spielzeit.", "/playtime", List.of("pt"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getPlaytimeFeature()),
                cfgPerm(() -> this.plugin.getPlaytimeFeature(), "permissions.use", "system.playtime.use", "system.playtime.admin")));

        list.add(new CommandEntry("code", "code", Category.UTILITY, Material.TRIPWIRE_HOOK,
                "Löst einen Belohnungscode ein.", "/code <Code>", List.of(), false, false,
                () -> this.isFeatureEnabled(this.plugin.getCodeFeature()),
                perm("system.code.use", "system.code.admin")));

        list.add(new CommandEntry("codetop", "codetop", Category.UTILITY, Material.GOLDEN_APPLE,
                "Zeigt die beliebtesten Codes.", "/codetop", List.of(), true, false,
                () -> this.isFeatureEnabled(this.plugin.getCodeFeature()),
                perm("system.code.top", "system.code.admin")));

        list.add(new CommandEntry("news", "news", Category.UTILITY, Material.BOOK,
                "Öffnet das Server-Neuigkeiten-Buch.", "/news", List.of("updates"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getNewsFeature()),
                cfgPerm(() -> this.plugin.getNewsFeature(), "permissions.view", "system.news.view")));

        list.add(new CommandEntry("isign", "isign", Category.UTILITY, Material.INK_SAC,
                "Signiert das Item in deiner Hand.", "/isign [Spieler]", List.of(), false, false,
                () -> this.isFeatureEnabled(this.plugin.getIsignFeature()),
                cfgPerm(() -> this.plugin.getIsignFeature(), "permissions.use", "system.isign", "system.isign.admin")));

        list.add(new CommandEntry("veinminer", "veinminer", Category.UTILITY, Material.DIAMOND_PICKAXE,
                "Schaltet VeinMiner am Werkzeug um.", "/veinminer", List.of(), true, false,
                () -> this.isFeatureEnabled(this.plugin.getOneClickFeature()),
                perm("system.veinminer")));

        list.add(new CommandEntry("fly", "fly", Category.UTILITY, Material.ELYTRA,
                "Schaltet Fliegen für dich um.", "/fly [Spieler]", List.of(), true, false,
                () -> this.isFeatureEnabled(this.plugin.getFlyFeature()),
                anyPerm(List.of("system.fly.use", "system.fly"), List.of("system.fly.admin"))));

        list.add(new CommandEntry("link", "link", Category.UTILITY, Material.AMETHYST_SHARD,
                "Verknüpft deinen Discord-Account.", "/link", List.of("verify"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getDiscordSyncFeature()),
                perm(DiscordSyncFeature.PERM_LINK)));

        list.add(new CommandEntry("unlink", "unlink", Category.UTILITY, Material.SHEARS,
                "Trennt deine Discord-Verknüpfung.", "/unlink", List.of("unverify"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getDiscordSyncFeature()),
                perm(DiscordSyncFeature.PERM_UNLINK)));

        list.add(new CommandEntry("konto", "konto", Category.ECONOMY, Material.GOLD_BLOCK,
                "Öffnet dein Bank-GUI (Konten & Clan-Konto).", "/konto [clan]", List.of("bank", "konten"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getKontoFeature()),
                perm(KontoFeature.USE_PERMISSION)));

        list.add(new CommandEntry("bankadmin", "bankadmin", Category.ECONOMY, Material.NETHERITE_BLOCK,
                "Verwaltet Spieler- & Clan-Konten als Admin.", "/bankadmin <Spieler|Clan> <Aktion>", List.of("kontoadmin"), false, true,
                () -> this.isFeatureEnabled(this.plugin.getKontoFeature()),
                perm(KontoFeature.ADMIN_PERMISSION)));

        list.add(new CommandEntry("cookies", "cookies", Category.UTILITY, Material.COOKIE,
                "Zeigt Cookies, Rang & öffnet /cookies upgrades.", "/cookies [upgrades|Spieler]", List.of("cookie"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getCookieClickerFeature()),
                perm(CookieClickerFeature.USE_PERMISSION)));

        list.add(new CommandEntry("profil", "profil", Category.UTILITY, Material.PLAYER_HEAD,
                "Öffnet Spielerprofile inkl. Stats & 1-Klick-Aktionen.", "/profil [Spieler|status|privacy]", List.of("profile", "spieler"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getProfilFeature()),
                perm(ProfilFeature.USE_PERMISSION, ProfilFeature.ADMIN_PERMISSION)));

        list.add(new CommandEntry("itemsadder", "ia", Category.UTILITY, Material.AMETHYST_CLUSTER,
                "Custom Items, Blöcke, 3D-Möbel, Emojis & Resource-Pack.", "/ia [gui|emojis|list|apply]", List.of("citems", "gaitems", "itemsadder"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getItemsAdderFeature()),
                perm(ItemsAdderFeature.USE_PERMISSION, ItemsAdderFeature.ADMIN_PERMISSION)));

        list.add(new CommandEntry("cookietop", "cookietop", Category.UTILITY, Material.HONEY_BLOCK,
                "Zeigt die Top 10 Cookie-Sammler.", "/cookietop", List.of(), true, false,
                () -> this.isFeatureEnabled(this.plugin.getCookieClickerFeature()),
                perm(CookieClickerFeature.USE_PERMISSION)));

        list.add(new CommandEntry("parkour", "parkour", Category.UTILITY, Material.FEATHER,
                "Startet den Endlos-Parkour & öffnet /parkour top.", "/parkour [start|leave|top|stats]", List.of("pk"), true, false,
                () -> this.isFeatureEnabled(this.plugin.getParkourFeature()),
                perm(ParkourFeature.USE_PERMISSION)));

        // ==================== ADMIN & TEAM ====================
        list.add(new CommandEntry("greenattack", "ga", Category.ADMIN, Material.EMERALD_ORE,
                "Hilfemenü, Reload & Server-Slots.", "/ga <help|reload|slots <Anzahl>>", List.of("greenattack"), false, true,
                () -> true,
                perm("system.admin")));

        list.add(new CommandEntry("slots", "slots", Category.ADMIN, Material.PLAYER_HEAD,
                "Ändert das Spielerlimit live.", "/slots <Anzahl>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getAdminFeature()),
                perm("system.admin")));

        list.add(new CommandEntry("reset-death", "reset-death", Category.ADMIN, Material.SKELETON_SKULL,
                "Setzt Spielertode auf 0 zurück.", "/reset-death <Spieler>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getAdminFeature()),
                cfgPerm(() -> this.plugin.getAdminFeature(), "permissions.reset-death", "system.resetdeath", "system.admin")));

        list.add(new CommandEntry("gamemode", "gm", Category.ADMIN, Material.NETHERITE_HELMET,
                "Ändert deinen oder fremde Spielmodi.", "/gm <0|1|2|3> [Spieler]", List.of("gamemode", "gms", "gmc", "gma", "gmsp"), false, true,
                () -> this.isFeatureEnabled(this.plugin.getGamemodeFeature()),
                anyPerm(List.of("system.gamemode", "system.gamemode.survival", "system.gamemode.creative",
                        "system.gamemode.adventure", "system.gamemode.spectator"), List.of("system.gamemode.admin"))));

        list.add(new CommandEntry("invsee", "invsee", Category.ADMIN, Material.SHULKER_BOX,
                "Öffnet fremde Spieler-Inventare.", "/invsee <Spieler>", List.of("inv"), false, true,
                () -> this.isFeatureEnabled(this.plugin.getInventoryFeature()),
                cfgPerm(() -> this.plugin.getInventoryFeature(), "permissions.invsee", "system.invsee")));

        list.add(new CommandEntry("ecsee", "ecsee", Category.ADMIN, Material.CRYING_OBSIDIAN,
                "Öffnet fremde Endertruhen.", "/ecsee <Spieler>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getInventoryFeature()),
                cfgPerm(() -> this.plugin.getInventoryFeature(), "permissions.ecsee", "system.ecsee")));

        list.add(new CommandEntry("msglogs", "msglogs", Category.ADMIN, Material.LECTERN,
                "Zeigt gespeicherte /msg-Protokolle.", "/msglogs [Seite]", List.of(), true, true,
                () -> this.isFeatureEnabled(this.plugin.getMsgFeature()),
                cfgPerm(() -> this.plugin.getMsgFeature(), "permissions.see", "system.msg.see")));

        list.add(new CommandEntry("db", "db", Category.ADMIN, Material.BARREL,
                "Öffnet die zentrale Item-Datenbank.", "/db [hand]", List.of(), true, true,
                () -> this.isFeatureEnabled(this.plugin.getItemDatabaseFeature()),
                cfgPerm(() -> this.plugin.getItemDatabaseFeature(), "permissions.use", "system.db.use", "system.db.admin")));

        list.add(new CommandEntry("kit", "kit", Category.ADMIN, Material.IRON_CHESTPLATE,
                "Speichert das Starterkit neu.", "/kit set", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getKitFeature()),
                perm("system.kit.admin")));

        list.add(new CommandEntry("newsconfig", "newsconfig", Category.ADMIN, Material.WRITABLE_BOOK,
                "Bearbeitet Server-Neuigkeiten.", "/newsconfig <add|delete|clear>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getNewsFeature()),
                cfgPerm(() -> this.plugin.getNewsFeature(), "permissions.config", "system.news.config")));

        list.add(new CommandEntry("monitoring", "monitoring", Category.ADMIN, Material.REDSTONE_TORCH,
                "Actionbar-Monitoring (Ping/TPS/RAM).", "/monitoring [off|reset]", List.of("mon"), true, true,
                () -> this.isFeatureEnabled(this.plugin.getMonitoringFeature()),
                cfgPerm(() -> this.plugin.getMonitoringFeature(), "permissions.use", "system.monitoring.use", "system.monitoring.admin")));

        list.add(new CommandEntry("performance", "performance", Category.ADMIN, Material.REDSTONE,
                "Schaltet den Performance-Modus um.", "/performance", List.of("perf"), true, true,
                () -> this.isFeatureEnabled(this.plugin.getMonitoringFeature()),
                cfgPerm(() -> this.plugin.getMonitoringFeature(), "permissions.admin", "system.monitoring.admin")));

        list.add(new CommandEntry("codecreate", "codecreate", Category.ADMIN, Material.ANVIL,
                "Erstellt einen Belohnungscode.", "/codecreate <Code> [Befehl]", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getCodeFeature()),
                perm("system.code.admin")));

        list.add(new CommandEntry("codeconfig", "codeconfig", Category.ADMIN, Material.SMITHING_TABLE,
                "Ändert Belohnungen eines Codes.", "/codeconfig <Code> <add|remove|set>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getCodeFeature()),
                perm("system.code.admin")));

        list.add(new CommandEntry("codedelete", "codedelete", Category.ADMIN, Material.TNT,
                "Löscht einen Belohnungscode.", "/codedelete <Code>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getCodeFeature()),
                perm("system.code.admin")));

        list.add(new CommandEntry("codereset", "codereset", Category.ADMIN, Material.MILK_BUCKET,
                "Setzt eingelösten Code zurück.", "/codereset <Spieler>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getCodeFeature()),
                perm("system.code.admin")));

        list.add(new CommandEntry("customcmd", "customcmd", Category.ADMIN, Material.COMMAND_BLOCK,
                "Verwaltet eigene Custom-Befehle.", "/customcmd <list|create|delete|reload>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getCustomCommandsFeature()),
                perm("system.customcmd.admin")));

        list.add(new CommandEntry("galink", "galink", Category.ADMIN, Material.COMPARATOR,
                "Verwaltet Discord-Sync (Reload/Sync).", "/galink <reload|sync|status>", List.of(), false, true,
                () -> this.isFeatureEnabled(this.plugin.getDiscordSyncFeature()),
                anyPerm(List.of(DiscordSyncFeature.PERM_ADMIN, DiscordSyncFeature.PERM_ADMIN_ALT), List.of())));

        list.add(new CommandEntry("cookieclicker", "cookieclicker", Category.ADMIN, Material.HONEYCOMB,
                "Verwaltet Cookie-Clicker Honigblöcke & Cookies.", "/cookieclicker <giveblock|set|remove|list|give|reload>", List.of("cc"), false, true,
                () -> this.isFeatureEnabled(this.plugin.getCookieClickerFeature()),
                perm(CookieClickerFeature.ADMIN_PERMISSION)));

        list.add(new CommandEntry("parkouradmin", "parkouradmin", Category.ADMIN, Material.GOLDEN_BOOTS,
                "Verwaltet Parkour-Bereich, Platten, Entfernen & Scores.", "/parkouradmin <giveplate|setarea|setstart|remove|info>", List.of("pkadmin"), false, true,
                () -> this.isFeatureEnabled(this.plugin.getParkourFeature()),
                perm(ParkourFeature.ADMIN_PERMISSION)));

        list.add(new CommandEntry("profiladmin", "profiladmin", Category.ADMIN, Material.COMMAND_BLOCK_MINECART,
                "Admin-Profil-GUI inkl. privater Werte & 1-Klick-Tools.", "/profiladmin <Spieler|info|status|privacy>", List.of("profileadmin"), false, true,
                () -> this.isFeatureEnabled(this.plugin.getProfilFeature()),
                perm(ProfilFeature.ADMIN_PERMISSION)));

        return List.copyOf(list);
    }

    /** Statische Metadaten-Liste fuer reine Unit-Tests ohne laufenden Paper-Server. */
    static List<CommandEntry> buildStaticMetadataRegistry() {
        HelpMenuGui dummy = new HelpMenuGui((GreenAttackSystemPlugin) null);
        return dummy.entries;
    }

    List<CommandEntry> getAllEntries() {
        return this.entries;
    }

    static final class HelpMenuHolder implements InventoryHolder {
        final Category category;
        final int page;
        final int totalPages;
        final String searchQuery;
        final List<Category> visibleCategories;
        final Map<Integer, Category> tabSlotToCategory = new LinkedHashMap<>();
        final Map<Integer, CommandEntry> contentSlotToEntry = new LinkedHashMap<>();
        private Inventory inventory;

        HelpMenuHolder(Category category, int page, int totalPages, String searchQuery, List<Category> visibleCategories) {
            this.category = category;
            this.page = page;
            this.totalPages = totalPages;
            this.searchQuery = searchQuery;
            this.visibleCategories = visibleCategories;
        }

        void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return this.inventory;
        }
    }
}
