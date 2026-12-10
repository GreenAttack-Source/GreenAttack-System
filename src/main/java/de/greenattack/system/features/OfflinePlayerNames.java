package de.greenattack.system.features;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Gemeinsame Autocomplete-Hilfe: schlägt Spielernamen vor, auch wenn der Spieler offline ist
 * (zum Beispiel für /eco, /ka, /invsee, /ecsee, /codereset). Die Offline-Namensliste wird
 * asynchron im Hintergrund aktualisiert, damit der Main-Thread nie bei Tab-Complete blockiert.
 */
final class OfflinePlayerNames {
   private static final long REFRESH_MILLIS = 60_000L;
   private static final int MAX_SUGGESTIONS = 50;
   private static final AtomicReference<String[]> CACHE = new AtomicReference<>(new String[0]);
   private static final AtomicLong CACHE_TIME = new AtomicLong(0L);
   private static final AtomicBoolean REFRESHING = new AtomicBoolean(false);

   private OfflinePlayerNames() {
   }

   /** Namen aller Online- und Offline-Spieler, die mit prefix beginnen. */
   static List<String> suggest(String prefix) {
      return suggest(null, prefix);
   }

   /** Wie suggest(prefix), respektiert aber bei einem Player-Sender die Sichtbarkeit (Vanish). */
   static List<String> suggest(CommandSender sender, String prefix) {
      String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
      Map<String, String> merged = new LinkedHashMap<>();
      Player viewer = sender instanceof Player player ? player : null;
      for (Player online : Bukkit.getOnlinePlayers()) {
         if (viewer != null && !viewer.canSee(online)) {
            continue;
         }
         String name = online.getName();
         String nameLower = name.toLowerCase(Locale.ROOT);
         if (nameLower.startsWith(lower)) {
            merged.putIfAbsent(nameLower, name);
         }
      }
      for (String offline : offlineNames()) {
         String nameLower = offline.toLowerCase(Locale.ROOT);
         if (nameLower.startsWith(lower)) {
            merged.putIfAbsent(nameLower, offline);
         }
      }
      List<String> result = new ArrayList<>(merged.values());
      result.sort(String.CASE_INSENSITIVE_ORDER);
      return result.size() > MAX_SUGGESTIONS ? new ArrayList<>(result.subList(0, MAX_SUGGESTIONS)) : result;
   }

   private static String[] offlineNames() {
      long now = System.currentTimeMillis();
      long last = CACHE_TIME.get();
      if (now - last >= REFRESH_MILLIS && REFRESHING.compareAndSet(false, true)) {
         CompletableFuture.runAsync(() -> {
            try {
               OfflinePlayer[] offlinePlayers = Bukkit.getOfflinePlayers();
               Map<String, String> unique = new LinkedHashMap<>();
               for (OfflinePlayer offline : offlinePlayers) {
                  String name = offline.getName();
                  if (name != null && !name.isBlank()) {
                     unique.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
                  }
               }
               List<String> names = new ArrayList<>(unique.values());
               names.sort(String.CASE_INSENSITIVE_ORDER);
               CACHE.set(names.toArray(new String[0]));
               CACHE_TIME.set(System.currentTimeMillis());
            } catch (RuntimeException ignored) {
            } finally {
               REFRESHING.set(false);
            }
         });
      }
      return CACHE.get();
   }
}
