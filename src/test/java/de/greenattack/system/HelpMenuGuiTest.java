package de.greenattack.system;

import static org.junit.jupiter.api.Assertions.*;

import de.greenattack.system.GreenAttackSystemPlugin.PermissionCheckResult;
import de.greenattack.system.HelpMenuGui.Category;
import de.greenattack.system.HelpMenuGui.CommandEntry;
import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class HelpMenuGuiTest {

    @Test
    void pluginYmlRegistersGaAliasAndSystemHelpPermission() {
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(new File("src/main/resources/plugin.yml"));
        List<String> aliases = yml.getStringList("commands.greenattack.aliases");
        assertTrue(aliases.contains("ga"), "greenattack muss den Alias 'ga' besitzen: " + aliases);

        assertTrue(yml.isConfigurationSection("permissions.system.help") || yml.contains("permissions.system.help"),
                "system.help Permission fehlt in plugin.yml");
        assertEquals(true, yml.get("permissions.system.help.default"));
    }

    @Test
    void helpMenuCoversEverySinglePluginYmlCommandWithShortDescriptions() {
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(new File("src/main/resources/plugin.yml"));
        ConfigurationSection commandsSection = yml.getConfigurationSection("commands");
        assertNotNull(commandsSection);
        Set<String> pluginCommands = commandsSection.getKeys(false).stream()
                .map(k -> k.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());

        List<CommandEntry> entries = HelpMenuGui.buildStaticMetadataRegistry();
        Set<String> registeredKeys = new HashSet<>();
        for (CommandEntry entry : entries) {
            String key = entry.commandKey().toLowerCase(Locale.ROOT);
            assertTrue(registeredKeys.add(key), "Doppelter Help-Eintrag fuer Befehl: " + key);
            assertNotNull(entry.description(), "Beschreibung fehlt fuer: " + key);
            assertFalse(entry.description().isBlank(), "Beschreibung leer fuer: " + key);
            assertTrue(entry.description().length() <= 60,
                    "Beschreibung zu lang (" + entry.description().length() + " Zeichen) fuer /" + key + ": " + entry.description());
            assertNotNull(entry.icon(), "Icon fehlt fuer: " + key);
            assertNotNull(entry.category(), "Kategorie fehlt fuer: " + key);
            assertNotEquals(Category.ALL, entry.category(), "Befehl darf nicht direkt in ALL liegen: " + key);
        }

        Set<String> missing = new HashSet<>(pluginCommands);
        missing.removeAll(registeredKeys);
        assertTrue(missing.isEmpty(), "Folgende plugin.yml-Befehle fehlen im Help-GUI: " + missing);

        Set<String> extra = new HashSet<>(registeredKeys);
        extra.removeAll(pluginCommands);
        assertTrue(extra.isEmpty(), "Unbekannte Befehle im Help-GUI: " + extra);
    }

    @Test
    void respectsLuckPermsExplicitTrueAndFalseIncludingOpOverrides() {
        // 1. Explizites LP 'true' erlaubt Zugriff
        assertTrue(GreenAttackSystemPlugin.evaluateCommandPermissions(
                List.of("system.pay"),
                List.of(),
                p -> "system.pay".equals(p) ? PermissionCheckResult.EXPLICIT_TRUE : PermissionCheckResult.UNDEFINED,
                p -> false
        ));

        // 2. Explizites LP 'false' sperrt Zugriff SELBST WENN OP/system.admin effektiv true waere!
        assertFalse(GreenAttackSystemPlugin.evaluateCommandPermissions(
                List.of("system.fly.use"),
                List.of("system.fly.admin"),
                p -> "system.fly.use".equals(p) ? PermissionCheckResult.EXPLICIT_FALSE : PermissionCheckResult.UNDEFINED,
                p -> true
        ));

        // 3. Explizites LP 'false' auf default:true Befehl (/pvp) sperrt ihn sauber
        assertFalse(GreenAttackSystemPlugin.evaluateCommandPermissions(
                List.of("system.pvp"),
                List.of("system.pvp.admin"),
                p -> "system.pvp".equals(p) ? PermissionCheckResult.EXPLICIT_FALSE : PermissionCheckResult.UNDEFINED,
                p -> true
        ));

        // 4. Explizites LP 'false' auf Primaer-Node, aber explizites LP 'true' auf Admin-Node -> erlaubt
        assertTrue(GreenAttackSystemPlugin.evaluateCommandPermissions(
                List.of("system.pvp"),
                List.of("system.pvp.admin"),
                p -> Map.of(
                        "system.pvp", PermissionCheckResult.EXPLICIT_FALSE,
                        "system.pvp.admin", PermissionCheckResult.EXPLICIT_TRUE
                ).getOrDefault(p, PermissionCheckResult.UNDEFINED),
                p -> false
        ));

        // 5. UNDEFINED faellt auf effektive Rechte (z. B. OP / default:true / system.admin) zurueck
        assertTrue(GreenAttackSystemPlugin.evaluateCommandPermissions(
                List.of("system.sell"),
                List.of(),
                p -> PermissionCheckResult.UNDEFINED,
                p -> "system.sell".equals(p)
        ));
        assertFalse(GreenAttackSystemPlugin.evaluateCommandPermissions(
                List.of("system.eco"),
                List.of(),
                p -> PermissionCheckResult.UNDEFINED,
                p -> false
        ));
    }

    @Test
    void hidesEmptyCategoriesAndFiltersByCategoryOrKeyword() {
        HelpMenuGui gui = new HelpMenuGui();
        CommandEntry pay = new CommandEntry("pay", "pay", Category.ECONOMY, Material.SUNFLOWER,
                "Überweist Geld.", "/pay <Spieler> <Betrag>", List.of(), false, false, () -> true, s -> true);
        CommandEntry spawn = new CommandEntry("spawn", "spawn", Category.TELEPORT, Material.BEACON,
                "Zum Spawn.", "/spawn", List.of("espawn"), true, false, () -> true, s -> true);

        List<Category> tabs = gui.getAvailableCategories(List.of(pay, spawn));
        assertEquals(List.of(Category.ALL, Category.ECONOMY, Category.TELEPORT), tabs);
        assertFalse(tabs.contains(Category.ADMIN), "Leere Admin-Kategorie darf nicht angezeigt werden.");
        assertTrue(gui.getAvailableCategories(List.of()).isEmpty());

        assertEquals(Category.ECONOMY, Category.matchInput("wirtschaft"));
        assertEquals(Category.ADMIN, Category.matchInput("admin"));
        assertEquals(Category.TELEPORT, Category.matchInput("home"));

        List<CommandEntry> searchResult = HelpMenuGui.filterEntries(List.of(pay, spawn), Category.ALL, "espawn");
        assertEquals(1, searchResult.size());
        assertEquals("spawn", searchResult.get(0).commandKey());

        for (int n = 1; n <= 6; n++) {
            int[] slots = HelpMenuGui.computeCenteredTabSlots(n);
            assertEquals(n, slots.length);
            for (int slot : slots) {
                assertTrue(slot >= 1 && slot <= 7, "Tab-Slot ausserhalb Zeile 1: " + slot);
            }
        }
    }
}
