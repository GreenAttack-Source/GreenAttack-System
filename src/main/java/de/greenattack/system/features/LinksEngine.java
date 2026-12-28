package de.greenattack.system.features;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Reine, vollständig unit-testbare Logik für das Links-Feature:
 * - Normalisierung & Validierung von Link-IDs und Web-URLs
 * - Auflösung von Direktbefehlen (/discord, /dc, /whatsapp, /wiki, /insta, /facebook, ...)
 * - Schutz reservierter System-Befehle (z. B. /link & /unlink für Discord-Sync)
 */
public final class LinksEngine {

   /** Befehle, die niemals als dynamischer Link-Direktbefehl abgefangen werden dürfen. */
   private static final Set<String> RESERVED_COMMANDS = Set.of(
      "link", "unlink", "verify", "unverify", "galink",
      "links", "social", "socials",
      "ga", "greenattack", "help", "reload", "stop", "restart",
      "spawn", "home", "sethome", "delhome", "tp", "tpa", "msg", "r",
      "pay", "eco", "bal", "balance", "market", "markt", "sell", "ah", "order",
      "clan", "chunk", "claim", "rank", "kristall", "kristallshop", "bp", "backpack",
      "daily", "quests", "trade", "parkour", "pk", "duel", "pvp", "konto", "bank",
      "fly", "gm", "gamemode", "invsee", "ecsee", "ec", "news", "code"
   );

   public record LinkEntry(
      String id,
      boolean enabled,
      String name,
      String url,
      String description,
      String iconName,
      List<String> aliases,
      boolean directCommand
   ) {
   }

   private LinksEngine() {
   }

   /** Bereinigt eine Link-ID auf Kleinbuchstaben, Ziffern, Bindestrich und Unterstrich. */
   public static String normalizeId(String raw) {
      if (raw == null) {
         return "";
      }
      return raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "");
   }

   /** Normalisiert eine URL (ergänzt https:// falls kein Protokoll angegeben) und lehnt unsichere Schemata ab. */
   public static String normalizeUrl(String raw) {
      if (raw == null) {
         return null;
      }
      String trimmed = raw.trim();
      if (trimmed.isEmpty() || trimmed.contains(" ")) {
         return null;
      }
      String lower = trimmed.toLowerCase(Locale.ROOT);
      if (lower.startsWith("http://") || lower.startsWith("https://")) {
         return trimmed.length() > 8 ? trimmed : null;
      }
      if (lower.contains("://") || lower.startsWith("javascript:") || lower.startsWith("file:")) {
         return null;
      }
      if (!trimmed.contains(".")) {
         return null;
      }
      return "https://" + trimmed;
   }

   /** Prüft ob ein Direktbefehl-Name reserviert ist und niemals gekapert werden darf. */
   public static boolean isReservedDirectCommand(String rawCommandName) {
      String norm = normalizeId(rawCommandName);
      return norm.isEmpty() || RESERVED_COMMANDS.contains(norm);
   }

   /**
    * Extrahiert den Basis-Befehlsnamen (ohne führendes "/" und ohne Argumente) aus einer Chat-Befehlszeile.
    * Gibt null zurück, wenn Argumente mitgegeben wurden (damit z. B. "/wiki etwas" nicht andere Plugins stört,
    * wenn es nur um einen reinen Link-Aufruf geht) oder wenn der Befehl ungültig ist.
    */
   public static String extractBareDirectCommand(String rawMessage) {
      if (rawMessage == null) {
         return null;
      }
      String trimmed = rawMessage.trim();
      if (!trimmed.startsWith("/") || trimmed.length() < 2) {
         return null;
      }
      // Keine Befehle mit Argumenten oder Plugin-Namespaces abfangen
      if (trimmed.indexOf(' ') >= 0 || trimmed.indexOf(':') >= 0) {
         return null;
      }
      String token = normalizeId(trimmed.substring(1));
      if (token.isEmpty() || isReservedDirectCommand(token)) {
         return null;
      }
      return token;
   }

   /** Findet den passenden aktiven Link per ID oder Alias (case-insensitive). */
   public static LinkEntry findByQuery(Collection<LinkEntry> entries, String query, boolean requireEnabled, boolean requireDirectCommand) {
      if (entries == null || query == null || query.isBlank()) {
         return null;
      }
      String norm = normalizeId(query);
      if (norm.isEmpty()) {
         return null;
      }
      for (LinkEntry entry : entries) {
         if (entry == null) continue;
         if (requireEnabled && !entry.enabled()) continue;
         if (requireDirectCommand && !entry.directCommand()) continue;
         if (norm.equals(normalizeId(entry.id()))) {
            return entry;
         }
         if (entry.aliases() != null) {
            for (String alias : entry.aliases()) {
               if (norm.equals(normalizeId(alias))) {
                  return entry;
               }
            }
         }
      }
      return null;
   }

   /** Liefert alle aktivierten Links in Konfigurationsreihenfolge. */
   public static List<LinkEntry> enabledLinks(Collection<LinkEntry> entries) {
      if (entries == null || entries.isEmpty()) {
         return List.of();
      }
      List<LinkEntry> out = new ArrayList<>();
      for (LinkEntry e : entries) {
         if (e != null && e.enabled() && e.url() != null && !e.url().isBlank()) {
            out.add(e);
         }
      }
      return out;
   }
}
