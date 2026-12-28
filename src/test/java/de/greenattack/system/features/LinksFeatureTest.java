package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.*;

import de.greenattack.system.features.LinksEngine.LinkEntry;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class LinksFeatureTest {

   @Test
   void defaultLinksConfigLoadsPreinstalledPlatformsAndNeverOverwritesUserCustomization() throws Exception {
      YamlConfiguration defaults;
      try (InputStream in = getClass().getClassLoader().getResourceAsStream("features/links/config.yml")) {
         assertNotNull(in, "features/links/config.yml muss als Ressource existieren");
         defaults = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
      }

      // 1. Frische Installation: alle vorinstallierten Links werden angelegt
      YamlConfiguration fresh = new YamlConfiguration();
      assertTrue(ConfigDefaults.mergeConfigurations(defaults, fresh, "links"));
      Set<String> freshKeys = fresh.getConfigurationSection("links").getKeys(false);
      assertTrue(freshKeys.containsAll(List.of("discord", "whatsapp", "wiki", "instagram", "facebook", "youtube", "tiktok", "website", "shop")));

      // 2. Benutzer hat eigene Links angepasst & unerwünschte Plattformen gelöscht (z. B. nur discord & wiki + eigener twitch-Link)
      YamlConfiguration custom = new YamlConfiguration();
      custom.set("enabled", true);
      custom.set("links.discord.enabled", true);
      custom.set("links.discord.name", "&9&lMein Discord");
      custom.set("links.discord.url", "https://discord.gg/mein-custom-link");
      custom.set("links.twitch.enabled", true);
      custom.set("links.twitch.name", "&5&lTwitch");
      custom.set("links.twitch.url", "https://twitch.tv/mein-kanal");

      ConfigDefaults.mergeConfigurations(defaults, custom, "links");

      // Fehlende globale Keys wurden sauber ergänzt, aber gelöschte Standard-Links dürfen NIE wiederkommen!
      assertEquals("CHAT", custom.getString("display-mode"));
      assertEquals(Set.of("discord", "twitch"), custom.getConfigurationSection("links").getKeys(false));
      assertEquals("https://discord.gg/mein-custom-link", custom.getString("links.discord.url"));
      assertFalse(custom.contains("links.facebook"), "Gelöschter Standard-Link facebook darf nicht zurückgeschrieben werden");
      assertFalse(custom.contains("links.whatsapp"), "Gelöschter Standard-Link whatsapp darf nicht zurückgeschrieben werden");
      assertFalse(custom.contains("links.instagram"), "Gelöschter Standard-Link instagram darf nicht zurückgeschrieben werden");
   }

   @Test
   void urlNormalizationAndDirectCommandMatchingProtectReservedCommands() {
      assertEquals("https://discord.gg/test", LinksEngine.normalizeUrl("https://discord.gg/test"));
      assertEquals("https://wiki.example.org", LinksEngine.normalizeUrl("wiki.example.org"));
      assertNull(LinksEngine.normalizeUrl("javascript:alert(1)"));
      assertNull(LinksEngine.normalizeUrl("not a url"));
      assertNull(LinksEngine.normalizeUrl(""));

      assertEquals("discord", LinksEngine.extractBareDirectCommand("/discord"));
      assertEquals("insta", LinksEngine.extractBareDirectCommand("/INSTA"));
      assertEquals("wa", LinksEngine.extractBareDirectCommand("/wa"));
      assertNull(LinksEngine.extractBareDirectCommand("/link"), "/link muss für Discord-Sync frei bleiben");
      assertNull(LinksEngine.extractBareDirectCommand("/unlink"), "/unlink muss für Discord-Sync frei bleiben");
      assertNull(LinksEngine.extractBareDirectCommand("/links"), "/links ist der Hauptbefehl");
      assertNull(LinksEngine.extractBareDirectCommand("/discord extra arg"), "Befehle mit Argumenten nicht abfangen");

      List<LinkEntry> entries = List.of(
         new LinkEntry("discord", true, "&9Discord", "https://discord.gg/abc", "", "AMETHYST_SHARD", List.of("dc"), true),
         new LinkEntry("instagram", true, "&dInstagram", "https://instagram.com/abc", "", "PINK_DYE", List.of("insta", "ig"), true),
         new LinkEntry("facebook", false, "&9Facebook", "https://facebook.com/abc", "", "LIGHT_BLUE_DYE", List.of("fb"), true)
      );

      assertEquals("discord", LinksEngine.findByQuery(entries, "dc", true, true).id());
      assertEquals("instagram", LinksEngine.findByQuery(entries, "insta", true, true).id());
      assertNull(LinksEngine.findByQuery(entries, "fb", true, true), "Deaktivierte Links dürfen nicht ausgelöst werden");
      assertEquals(2, LinksEngine.enabledLinks(entries).size());
   }
}
