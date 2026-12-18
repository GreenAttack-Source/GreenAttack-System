package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

public abstract class FeatureModule {
   public static final String DEFAULT_PREFIX = "&2GreenAttack-System &8» &7";
   protected final GreenAttackSystemPlugin plugin;
   private final String featureName;
   private final String resourcePath;
   private final File featureFolder;
   private final File configFile;
   protected volatile YamlConfiguration config;
   private volatile String lastReloadError;

   protected FeatureModule(GreenAttackSystemPlugin plugin, String featureName) {
      if (featureName != null && featureName.matches("[A-Za-z0-9_-]+")) {
         this.plugin = plugin;
         this.featureName = featureName;
         this.resourcePath = "features/" + featureName + "/config.yml";
         this.featureFolder = new File(new File(plugin.getDataFolder(), "features"), featureName);
         this.configFile = new File(this.featureFolder, "config.yml");
         this.reload();
      } else {
         throw new IllegalArgumentException("Ungültiger Feature-Ordnername: " + featureName);
      }
   }

   public final void reload() {
      if (!this.featureFolder.isDirectory() && !this.featureFolder.mkdirs()) {
         this.plugin.getLogger().severe("Feature-Ordner konnte nicht erstellt werden: " + this.featureFolder);
      }

      File legacyConfig = new File(new File(this.plugin.getDataFolder(), "features"), this.featureName + ".yml");
      if (!this.configFile.exists() && legacyConfig.isFile()) {
         try {
            Files.move(legacyConfig.toPath(), this.configFile.toPath());
            this.plugin
               .getLogger()
               .info("Alte Konfiguration für Feature '" + this.featureName + "' nach features/" + this.featureName + "/config.yml verschoben.");
         } catch (IOException exception) {
            this.plugin
               .getLogger()
               .severe("Alte Konfiguration für Feature '" + this.featureName + "' konnte nicht verschoben werden: " + exception.getMessage());
         }
      }

      if (!this.configFile.exists()) {
         if (legacyConfig.isFile()) {
            this.plugin
               .getLogger()
               .warning(
                  "Die alte Konfiguration für Feature '" + this.featureName + "' wurde nicht verschoben. Die Standardkonfiguration wird separat angelegt."
               );
         }

         try {
            this.plugin.saveResource(this.resourcePath, false);
         } catch (IllegalArgumentException exception) {
            this.plugin.getLogger().severe("Standardkonfiguration fehlt im Plugin-JAR: " + this.resourcePath);
         }
      }

      this.lastReloadError = null;
      if (!this.configFile.isFile()) {
         this.config = new YamlConfiguration();
      } else {
         YamlConfiguration parsed = new YamlConfiguration();
         try {
            parsed.load(this.configFile);
            this.config = parsed;
            this.cleanupLegacyFeaturePrefixSettings();
         } catch (IOException | InvalidConfigurationException exception) {
            this.lastReloadError = "features/" + this.featureName + "/config.yml: " + exception.getMessage();
            this.plugin.getLogger().severe("Ungültige YAML-Konfiguration in features/" + this.featureName + "/config.yml: " + exception.getMessage());
            if (this.config == null) {
               this.config = new YamlConfiguration();
            }
         }
      }
   }

   public final String getLastReloadError() {
      return this.lastReloadError;
   }

   public final String getFeatureName() {
      return this.featureName;
   }

   public final String getConfigString(String path, String fallback) {
      YamlConfiguration cfg = this.config;
      if (cfg == null || path == null || path.isBlank()) {
         return fallback;
      }
      String val = cfg.getString(path, fallback);
      return (val == null || val.isBlank()) ? fallback : val;
   }

   private void cleanupLegacyFeaturePrefixSettings() {
      boolean changed = false;
      if (this.config.contains("prefix")) {
         this.config.set("prefix", null);
         changed = true;
      }
      if (this.config.contains("feature-prefix")) {
         this.config.set("feature-prefix", null);
         changed = true;
      }
      if (this.config.isString("text")) {
         this.config.set("text", null);
         changed = true;
      }
      if (!"discordsync".equals(this.featureName) && this.config.contains("messages.prefix")) {
         this.config.set("messages.prefix", null);
         changed = true;
      }
      if (changed) {
         this.save();
      }
   }

   protected final File featureFile(String relativePath) {
      Path root = this.featureFolder.toPath().toAbsolutePath().normalize();
      Path resolved = root.resolve(relativePath).normalize();
      if (!resolved.startsWith(root)) {
         throw new IllegalArgumentException("Dateipfad liegt außerhalb des Feature-Ordners.");
      } else {
         return resolved.toFile();
      }
   }

   public final boolean isEnabled() {
      return this.config.getBoolean("enabled", true);
   }

   protected final String text(String path, String fallback) {
      return color(this.configuredText(path, fallback));
   }

   protected final String rawPluginPrefix() {
      return this.plugin.getConfig().getString("messages.prefix", DEFAULT_PREFIX);
   }

   protected final String rawPrefix() {
      return this.rawPluginPrefix();
   }

   protected final String prefix() {
      return color(this.rawPrefix());
   }

   protected final void send(CommandSender sender, String message) {
      String raw = message == null ? "" : message;
      String effectivePrefix = this.rawPrefix();
      String output = raw.contains("{plugin_prefix}")
         ? raw.replace("{plugin_prefix}", effectivePrefix)
         : effectivePrefix + raw;
      if (sender instanceof Player player) {
         output = this.plugin.applyPlaceholders(player, output);
      } else {
         output = output.replace("{plugin_prefix}", this.rawPluginPrefix());
      }

      sender.sendMessage(color(output));
   }

   protected final boolean hasFeaturePermission(CommandSender sender, String permission) {
      if (!this.isEnabled()) {
         return false;
      }
      return this.plugin.hasSystemPermission(sender, permission);
   }

   protected final void sendPath(CommandSender sender, String path, String fallback) {
      this.send(sender, this.configuredText(path, fallback));
   }

   private String configuredText(String path, String fallback) {
      YamlConfiguration current = this.config;
      if (current == null) {
         return fallback;
      }
      return current.getString(path, fallback);
   }

   protected final boolean save() {
      try {
         if (!this.featureFolder.isDirectory() && !this.featureFolder.mkdirs()) {
            throw new IOException("Feature-Ordner konnte nicht erstellt werden.");
         }

         this.config.save(this.configFile);
         return true;
      } catch (IOException exception) {
         this.plugin.getLogger().severe("Konnte Feature-Konfiguration " + this.configFile + " nicht speichern: " + exception.getMessage());
         return false;
      }
   }

   protected final void sendWithMaterial(CommandSender sender, String message, Material material) {
      String raw = message == null ? "" : message;
      String effectivePrefix = this.rawPrefix();
      String output = raw.contains("{plugin_prefix}")
         ? raw.replace("{plugin_prefix}", effectivePrefix)
         : effectivePrefix + raw;
      if (sender instanceof Player player) {
         output = this.plugin.applyPlaceholders(player, output);
      } else {
         output = output.replace("{plugin_prefix}", this.rawPluginPrefix());
      }
      sender.sendMessage(renderLegacyWithMaterial(output, material));
   }

   public static String translationKeyFor(Material material) {
      if (material == null) {
         return "item.minecraft.air";
      }
      try {
         String key = material.translationKey();
         if (key != null && !key.isBlank()) {
            return key;
         }
      } catch (Throwable ignored) {
      }
      boolean block = false;
      try {
         block = material.isBlock();
      } catch (Throwable ignored) {
      }
      return (block ? "block.minecraft." : "item.minecraft.") + material.name().toLowerCase(Locale.ROOT);
   }

   public static Component translatableMaterial(Material material) {
      return Component.translatable(translationKeyFor(material));
   }

   public static Component renderLegacyWithMaterial(String legacyTemplate, Material material) {
      Component base = LegacyComponentSerializer.legacySection().deserialize(color(legacyTemplate));
      if (material == null) {
         return base;
      }
      return base.replaceText(
         TextReplacementConfig.builder()
            .matchLiteral("%item%")
            .replacement(translatableMaterial(material))
            .build()
      );
   }

   public static Component renderGuiLoreWithMaterial(String legacyTemplate, Material material) {
      return renderLegacyWithMaterial(legacyTemplate, material).decoration(TextDecoration.ITALIC, false);
   }

   protected static String color(String value) {
      return ChatColor.translateAlternateColorCodes('&', value == null ? "" : value);
   }
}
