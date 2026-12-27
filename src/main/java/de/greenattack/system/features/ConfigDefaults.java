package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Ergänzt eine bereits vorhandene Feature-Config um Einträge, die in der mitgelieferten Standard-Config
 * stehen, in der Datei aber fehlen (zum Beispiel nach einem Update). Vorhandene Werte werden nie verändert,
 * und benutzerdefinierte Listen-/Map-Abschnitte (z. B. "ranks") werden nicht mit Beispiel-Einträgen aufgefüllt,
 * sobald der Abschnitt bereits existiert.
 */
final class ConfigDefaults {
   private ConfigDefaults() {
   }

   /** Liefert true, wenn etwas ergänzt wurde; der Aufrufer speichert dann die Config. */
   static boolean merge(GreenAttackSystemPlugin plugin, YamlConfiguration target, String resourcePath, String... userManagedSections) {
      try (InputStream input = plugin.getResource(resourcePath)) {
         if (input == null) {
            return false;
         }
         YamlConfiguration defaults = YamlConfiguration.loadConfiguration(new InputStreamReader(input, StandardCharsets.UTF_8));
         return mergeConfigurations(defaults, target, userManagedSections);
      } catch (Throwable throwable) {
         plugin.getLogger().log(Level.WARNING, "Standardwerte für " + resourcePath + " konnten nicht ergänzt werden", throwable);
         return false;
      }
   }

   static boolean mergeConfigurations(YamlConfiguration defaults, YamlConfiguration target, String... userManagedSections) {
      if (defaults == null || target == null) {
         return false;
      }
      Set<String> skipExistingSections = new HashSet<>();
      if (userManagedSections != null) {
         for (String section : userManagedSections) {
            if (section != null && !section.isBlank() && target.contains(section, true)) {
               skipExistingSections.add(section.trim());
            }
         }
      }

      boolean changed = false;
      for (String key : defaults.getKeys(true)) {
         if (isInsideSkippedSection(key, skipExistingSections)) {
            continue;
         }
         if (target.contains(key, true)) {
            continue;
         }
         if (defaults.isConfigurationSection(key)) {
            target.createSection(key);
         } else {
            target.set(key, defaults.get(key));
         }
         copyComments(defaults, target, key);
         changed = true;
      }
      return changed;
   }

   private static boolean isInsideSkippedSection(String key, Set<String> skippedSections) {
      if (skippedSections.isEmpty() || key == null) {
         return false;
      }
      for (String section : skippedSections) {
         if (key.equals(section) || key.startsWith(section + ".")) {
            return true;
         }
      }
      return false;
   }

   private static void copyComments(YamlConfiguration from, YamlConfiguration to, String key) {
      try {
         List<String> block = from.getComments(key);
         if (block != null && !block.isEmpty()) {
            to.setComments(key, block);
         }
         List<String> inline = from.getInlineComments(key);
         if (inline != null && !inline.isEmpty()) {
            to.setInlineComments(key, inline);
         }
      } catch (Throwable ignored) {
         // Kommentare sind nur Zierde (ältere Server-API)
      }
   }
}
