package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.block.data.type.Bed;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.weather.ThunderChangeEvent;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.event.world.TimeSkipEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.scheduler.BukkitTask;

/**
 * Synchronisiert den Minecraft Tag-/Nacht-Zyklus und das Wetter in Echtzeit (Standard: Deutschland / Europe/Berlin).
 * Alles wird ausschließlich über features/realtime/config.yml konfiguriert (Reload via /greenattack reload).
 * Unterstützt weltweite Zeitzonen (serverweit & optional pro Spieler per Config) sowie das native
 * Paper-Bett-Menü ("Nur schlafen?" / "Offline gehen?") ohne Resourcepack.
 */
public final class RealTimeFeature extends FeatureModule implements Listener {
   public static final ZoneId DEFAULT_ZONE = ZoneId.of("Europe/Berlin");
   public static final double GERMANY_DEFAULT_LAT = 51.1657;
   public static final double GERMANY_DEFAULT_LON = 10.4515;
   private static final int WEATHER_HOLD_TICKS = 20 * 60 * 60; // 1 Stunde Stabilisierung zwischen Syncs
   private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
   private static final LegacyComponentSerializer LEGACY_SECTION = LegacyComponentSerializer.legacySection();
   private static final int NO_NIGHT_SKIP_SLEEP_PERCENT = 101;
   private static final int DEFAULT_SLEEP_PERCENT = 100;
   private static final Pattern WEATHER_CODE_PATTERN = Pattern.compile("\"current\"\\s*:\\s*\\{[^}]*\"weather_code\"\\s*:\\s*(-?\\d+)");
   private static final Pattern FALLBACK_WEATHER_CODE_PATTERN = Pattern.compile("\"weather_code\"\\s*:\\s*(-?\\d+)");
   private static final Pattern GEO_LAT_PATTERN = Pattern.compile("\"latitude\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)");
   private static final Pattern GEO_LON_PATTERN = Pattern.compile("\"longitude\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)");

   private static final Map<String, String> TIMEZONE_ALIASES = Map.ofEntries(
      Map.entry("deutschland", "Europe/Berlin"),
      Map.entry("germany", "Europe/Berlin"),
      Map.entry("de", "Europe/Berlin"),
      Map.entry("berlin", "Europe/Berlin"),
      Map.entry("cet", "Europe/Berlin"),
      Map.entry("cest", "Europe/Berlin"),
      Map.entry("mez", "Europe/Berlin"),
      Map.entry("mesz", "Europe/Berlin"),
      Map.entry("austria", "Europe/Vienna"),
      Map.entry("österreich", "Europe/Vienna"),
      Map.entry("oesterreich", "Europe/Vienna"),
      Map.entry("wien", "Europe/Vienna"),
      Map.entry("vienna", "Europe/Vienna"),
      Map.entry("switzerland", "Europe/Zurich"),
      Map.entry("schweiz", "Europe/Zurich"),
      Map.entry("zürich", "Europe/Zurich"),
      Map.entry("zurich", "Europe/Zurich"),
      Map.entry("uk", "Europe/London"),
      Map.entry("london", "Europe/London"),
      Map.entry("gmt", "Europe/London"),
      Map.entry("utc", "UTC"),
      Map.entry("usa", "America/New_York"),
      Map.entry("us", "America/New_York"),
      Map.entry("usa-east", "America/New_York"),
      Map.entry("us-east", "America/New_York"),
      Map.entry("est", "America/New_York"),
      Map.entry("edt", "America/New_York"),
      Map.entry("new_york", "America/New_York"),
      Map.entry("new-york", "America/New_York"),
      Map.entry("usa-central", "America/Chicago"),
      Map.entry("us-central", "America/Chicago"),
      Map.entry("cst", "America/Chicago"),
      Map.entry("cdt", "America/Chicago"),
      Map.entry("chicago", "America/Chicago"),
      Map.entry("usa-mountain", "America/Denver"),
      Map.entry("us-mountain", "America/Denver"),
      Map.entry("mst", "America/Denver"),
      Map.entry("mdt", "America/Denver"),
      Map.entry("denver", "America/Denver"),
      Map.entry("usa-west", "America/Los_Angeles"),
      Map.entry("us-west", "America/Los_Angeles"),
      Map.entry("pst", "America/Los_Angeles"),
      Map.entry("pdt", "America/Los_Angeles"),
      Map.entry("los_angeles", "America/Los_Angeles"),
      Map.entry("los-angeles", "America/Los_Angeles"),
      Map.entry("tokyo", "Asia/Tokyo"),
      Map.entry("japan", "Asia/Tokyo"),
      Map.entry("sydney", "Australia/Sydney"),
      Map.entry("australia", "Australia/Sydney")
   );

   public enum RealWeather {
      CLEAR,
      RAIN,
      THUNDER
   }

   private final HttpClient httpClient = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(5))
      .followRedirects(HttpClient.Redirect.NORMAL)
      .build();

   private volatile ZoneId serverZone = DEFAULT_ZONE;
   private volatile boolean syncTime = true;
   private volatile boolean syncWeather = true;
   private volatile Set<String> includedWorlds = Set.of();
   private volatile Set<String> excludedWorlds = Set.of("duel_arena");
   private volatile Map<String, ZoneId> playerTimezones = Map.of();
   private volatile double resolvedLat = GERMANY_DEFAULT_LAT;
   private volatile double resolvedLon = GERMANY_DEFAULT_LON;
   private volatile String resolvedLocationName = "Deutschland";
   private volatile RealWeather currentWeather = null;
   private volatile boolean applyingWeather = false;
   private final Set<UUID> customTimedPlayers = ConcurrentHashMap.newKeySet();
   private final Map<UUID, Long> confirmedSleepOnlyUntil = new ConcurrentHashMap<>();
   private BukkitTask timeSyncTask;
   private BukkitTask weatherSyncTask;

   public RealTimeFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "realtime");
      if (ConfigDefaults.merge(plugin, this.config, "features/realtime/config.yml")) {
         this.save();
      }
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      this.applySettingsAndStart();
   }

   public void reloadFeature() {
      this.stopTasks();
      this.reload();
      if (ConfigDefaults.merge(this.plugin, this.config, "features/realtime/config.yml")) {
         this.save();
      }
      if (!this.isEnabled()) {
         this.restoreDefaultsOnDisable();
         return;
      }
      this.applySettingsAndStart();
   }

   public void shutdownFeature() {
      this.stopTasks();
      this.resetAllCustomPlayerTimes();
   }

   private void stopTasks() {
      if (this.timeSyncTask != null) {
         this.timeSyncTask.cancel();
         this.timeSyncTask = null;
      }
      if (this.weatherSyncTask != null) {
         this.weatherSyncTask.cancel();
         this.weatherSyncTask = null;
      }
   }

   private void restoreDefaultsOnDisable() {
      this.resetAllCustomPlayerTimes();
      this.confirmedSleepOnlyUntil.clear();
      for (World world : Bukkit.getWorlds()) {
         if (this.isManagedWorld(world)) {
            this.setDaylightCycleRule(world, true);
            this.setWeatherCycleRule(world, true);
            this.setPlayersSleepingPercentageRule(world, DEFAULT_SLEEP_PERCENT);
         }
      }
   }

   private void resetAllCustomPlayerTimes() {
      for (UUID uuid : List.copyOf(this.customTimedPlayers)) {
         Player player = Bukkit.getPlayer(uuid);
         if (player != null && player.isOnline()) {
            player.resetPlayerTime();
         }
      }
      this.customTimedPlayers.clear();
   }

   private void applySettingsAndStart() {
      this.stopTasks();
      String rawZone = this.config.getString("timezone", "Europe/Berlin");
      ZoneId parsedZone = parseZoneId(rawZone);
      if (parsedZone == null) {
         this.plugin.getLogger().warning("RealTime: Ungültige Zeitzone '" + rawZone + "' in features/realtime/config.yml – verwende Europe/Berlin.");
         parsedZone = DEFAULT_ZONE;
      }
      this.serverZone = parsedZone;
      this.syncTime = this.config.getBoolean("sync-time", true);
      this.syncWeather = this.config.getBoolean("weather.enabled", true);

      Set<String> inc = new HashSet<>();
      for (String w : this.config.getStringList("worlds")) {
         if (w != null && !w.isBlank()) {
            inc.add(w.trim().toLowerCase(Locale.ROOT));
         }
      }
      this.includedWorlds = Set.copyOf(inc);

      Set<String> exc = new HashSet<>();
      for (String w : this.config.getStringList("excluded-worlds")) {
         if (w != null && !w.isBlank()) {
            exc.add(w.trim().toLowerCase(Locale.ROOT));
         }
      }
      this.excludedWorlds = Set.copyOf(exc);

      Map<String, ZoneId> pZones = new HashMap<>();
      ConfigurationSection pSec = this.config.getConfigurationSection("player-timezones");
      if (pSec != null) {
         for (String key : pSec.getKeys(false)) {
            String value = pSec.getString(key, "");
            ZoneId z = parseZoneId(value);
            if (z != null && !key.isBlank()) {
               pZones.put(key.trim().toLowerCase(Locale.ROOT), z);
            } else if (!key.isBlank()) {
               this.plugin.getLogger().warning("RealTime: Ungültige Spieler-Zeitzone für '" + key + "': '" + value + "'.");
            }
         }
      }
      this.playerTimezones = Map.copyOf(pZones);

      this.resolvedLocationName = this.config.getString("weather.location", "Deutschland").trim();
      this.resolvedLat = this.config.getDouble("weather.latitude", GERMANY_DEFAULT_LAT);
      this.resolvedLon = this.config.getDouble("weather.longitude", GERMANY_DEFAULT_LON);
      this.currentWeather = null;

      if (!this.isEnabled()) {
         this.restoreDefaultsOnDisable();
         return;
      }

      // GameRules sofort auf aktuell geladene Welten anwenden
      boolean preventNightSkip = this.syncTime && this.config.getBoolean("bed-menu.prevent-night-skip", true);
      for (World world : Bukkit.getWorlds()) {
         if (this.isManagedWorld(world)) {
            this.setDaylightCycleRule(world, !this.syncTime);
            this.setWeatherCycleRule(world, !this.syncWeather);
            this.setPlayersSleepingPercentageRule(world, preventNightSkip ? NO_NIGHT_SKIP_SLEEP_PERCENT : DEFAULT_SLEEP_PERCENT);
         }
      }

      // Zeit-Sync starten
      if (this.syncTime) {
         this.syncAllWorldsAndPlayersTime();
         long intervalTicks = Math.max(1, Math.min(60, this.config.getInt("time-sync-interval-seconds", 5))) * 20L;
         if (this.plugin.isEnabled()) {
            this.timeSyncTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this::syncAllWorldsAndPlayersTime, intervalTicks, intervalTicks);
         }
      } else {
         this.resetAllCustomPlayerTimes();
      }

      // Wetter-Sync starten (asynchron via Open-Meteo, kein API-Key nötig)
      if (this.syncWeather && this.plugin.isEnabled()) {
         long refreshTicks = Math.max(2, this.config.getInt("weather.refresh-minutes", 10)) * 60L * 20L;
         this.weatherSyncTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this.plugin, this::fetchAndApplyWeatherAsync, 20L, refreshTicks);
      }

      this.plugin.getLogger().info(
         "RealTime aktiv: Zeitzone=" + this.serverZone.getId()
            + ", Zeit-Sync=" + (this.syncTime ? "AN" : "AUS")
            + ", Wetter-Sync=" + (this.syncWeather ? "AN (" + this.resolvedLocationName + ")" : "AUS")
      );
   }

   // ------------------------------------------------------------------ Pure Helper Methods (Unit-Testable)

   /**
    * Löst eine IANA-Zeitzone (z. B. "Europe/Berlin", "America/New_York") oder praktische Kurzformen
    * (z. B. "Deutschland", "USA-East", "USA-West", "London") in eine {@link ZoneId} auf.
    */
   public static ZoneId parseZoneId(String raw) {
      if (raw == null || raw.isBlank()) {
         return null;
      }
      String trimmed = raw.trim();
      String aliased = TIMEZONE_ALIASES.get(trimmed.toLowerCase(Locale.ROOT));
      String candidate = aliased != null ? aliased : trimmed;
      try {
         return ZoneId.of(candidate);
      } catch (Exception ignored) {
         return null;
      }
   }

   /**
    * Rechnet eine echte lokale Uhrzeit linear in Minecraft-Daytime-Ticks (0..23999) um:
    * 06:00 = 0 (Sonnenaufgang), 12:00 = 6000 (Mittag), 18:00 = 12000 (Sonnenuntergang), 00:00 = 18000 (Mitternacht).
    */
   public static long localTimeToMinecraftTicks(LocalTime time) {
      if (time == null) {
         return 6000L;
      }
      int secondsOfDay = time.toSecondOfDay();
      int shifted = Math.floorMod(secondsOfDay - 6 * 3600, 86400);
      return Math.round((shifted * 24000.0) / 86400.0) % 24000L;
   }

   public static long currentTicksForZone(ZoneId zone) {
      ZoneId effective = zone == null ? DEFAULT_ZONE : zone;
      return localTimeToMinecraftTicks(ZonedDateTime.now(effective).toLocalTime());
   }

   /**
    * Ordnet Open-Meteo WMO-Wettercodes sauber den Minecraft-Wetterzuständen (CLEAR, RAIN, THUNDER) zu.
    */
   public static RealWeather mapWmoWeatherCode(int wmoCode) {
      if (wmoCode >= 95 && wmoCode <= 99) {
         return RealWeather.THUNDER;
      }
      if ((wmoCode >= 51 && wmoCode <= 67) || (wmoCode >= 71 && wmoCode <= 86)) {
         return RealWeather.RAIN;
      }
      return RealWeather.CLEAR;
   }

   /**
    * Extrahiert den aktuellen {@code weather_code} aus der Open-Meteo JSON-Antwort ohne externe JSON-Bibliothek.
    */
   public static Integer parseOpenMeteoWeatherCode(String json) {
      if (json == null || json.isBlank()) {
         return null;
      }
      Matcher m = WEATHER_CODE_PATTERN.matcher(json);
      if (m.find()) {
         try {
            return Integer.parseInt(m.group(1));
         } catch (NumberFormatException ignored) {
         }
      }
      Matcher fallback = FALLBACK_WEATHER_CODE_PATTERN.matcher(json);
      if (fallback.find()) {
         try {
            return Integer.parseInt(fallback.group(1));
         } catch (NumberFormatException ignored) {
         }
      }
      return null;
   }

   public static double[] parseOpenMeteoGeocoding(String json) {
      if (json == null || json.isBlank()) {
         return null;
      }
      Matcher latM = GEO_LAT_PATTERN.matcher(json);
      Matcher lonM = GEO_LON_PATTERN.matcher(json);
      if (latM.find() && lonM.find()) {
         try {
            return new double[] { Double.parseDouble(latM.group(1)), Double.parseDouble(lonM.group(1)) };
         } catch (NumberFormatException ignored) {
         }
      }
      return null;
   }

   // ------------------------------------------------------------------ World & Player Time Sync

   public boolean isManagedWorld(World world) {
      if (world == null || world.getEnvironment() != World.Environment.NORMAL) {
         return false;
      }
      DuelFeature duel = this.plugin.getDuelFeature();
      if (duel != null && duel.isDuelWorld(world)) {
         return false;
      }
      String name = world.getName().toLowerCase(Locale.ROOT);
      if (this.excludedWorlds.contains(name)) {
         return false;
      }
      if (!this.includedWorlds.isEmpty() && !this.includedWorlds.contains(name)) {
         return false;
      }
      return true;
   }

   private ZoneId resolvePlayerCustomZone(Player player) {
      if (player == null || this.playerTimezones.isEmpty()) {
         return null;
      }
      ZoneId byUuid = this.playerTimezones.get(player.getUniqueId().toString().toLowerCase(Locale.ROOT));
      if (byUuid != null) {
         return byUuid;
      }
      return this.playerTimezones.get(player.getName().toLowerCase(Locale.ROOT));
   }

   private void syncAllWorldsAndPlayersTime() {
      if (!this.isEnabled() || !this.syncTime) {
         return;
      }
      Instant now = Instant.now();
      long serverTicks = localTimeToMinecraftTicks(ZonedDateTime.ofInstant(now, this.serverZone).toLocalTime());
      for (World world : Bukkit.getWorlds()) {
         if (this.isManagedWorld(world)) {
            this.setDaylightCycleRule(world, false);
            if (world.getTime() != serverTicks) {
               long fullTime = world.getFullTime();
               long currentDayTime = Math.floorMod(fullTime, 24000L);
               long dayBase = fullTime - currentDayTime;
               // Bei Tageswechsel (z. B. 23990 -> 5) sauber den nächsten Ingame-Tag wählen, damit Mondphasen weiterlaufen
               if (currentDayTime > 20000L && serverTicks < 4000L) {
                  dayBase += 24000L;
               }
               world.setFullTime(Math.max(0L, dayBase + serverTicks));
            }
         }
      }
      for (Player player : Bukkit.getOnlinePlayers()) {
         this.syncPlayerPersonalTime(player, now);
      }
   }

   private void syncPlayerPersonalTime(Player player, Instant now) {
      if (player == null || !player.isOnline()) {
         return;
      }
      ZoneId customZone = this.resolvePlayerCustomZone(player);
      if (customZone != null && !customZone.equals(this.serverZone) && this.isManagedWorld(player.getWorld())) {
         long ticks = localTimeToMinecraftTicks(ZonedDateTime.ofInstant(now, customZone).toLocalTime());
         player.setPlayerTime(ticks, false);
         this.customTimedPlayers.add(player.getUniqueId());
      } else if (this.customTimedPlayers.remove(player.getUniqueId())) {
         player.resetPlayerTime();
      }
   }

   // ------------------------------------------------------------------ Async Real Weather (Open-Meteo)

   private void fetchAndApplyWeatherAsync() {
      if (!this.isEnabled() || !this.syncWeather) {
         return;
      }
      try {
         double lat = this.resolvedLat;
         double lon = this.resolvedLon;
         boolean autoGeocode = this.config.getBoolean("weather.auto-geocode", true);
         String locName = this.resolvedLocationName;
         if (autoGeocode && locName != null && !locName.isBlank()
            && !locName.equalsIgnoreCase("Deutschland")
            && !locName.equalsIgnoreCase("Germany")
            && Math.abs(lat - GERMANY_DEFAULT_LAT) < 0.0001
            && Math.abs(lon - GERMANY_DEFAULT_LON) < 0.0001) {
            String encoded = URLEncoder.encode(locName, StandardCharsets.UTF_8);
            URI geoUri = URI.create("https://geocoding-api.open-meteo.com/v1/search?name=" + encoded + "&count=1&language=de&format=json");
            HttpRequest geoReq = HttpRequest.newBuilder(geoUri)
               .timeout(Duration.ofSeconds(8))
               .header("User-Agent", "GreenAttack-System/5.0")
               .GET()
               .build();
            HttpResponse<String> geoRes = this.httpClient.send(geoReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (geoRes.statusCode() >= 200 && geoRes.statusCode() < 300) {
               double[] coords = parseOpenMeteoGeocoding(geoRes.body());
               if (coords != null) {
                  lat = coords[0];
                  lon = coords[1];
                  this.resolvedLat = lat;
                  this.resolvedLon = lon;
               }
            }
         }

         String url = String.format(
            Locale.ROOT,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=weather_code",
            lat,
            lon
         );
         HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(8))
            .header("User-Agent", "GreenAttack-System/5.0")
            .GET()
            .build();
         HttpResponse<String> response = this.httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
         if (response.statusCode() < 200 || response.statusCode() >= 300) {
            this.plugin.getLogger().warning("RealTime-Wetterabruf fehlgeschlagen (HTTP " + response.statusCode() + ").");
            return;
         }
         Integer wmoCode = parseOpenMeteoWeatherCode(response.body());
         if (wmoCode == null) {
            this.plugin.getLogger().warning("RealTime-Wetterantwort enthielt keinen gültigen weather_code.");
            return;
         }
         RealWeather nextWeather = mapWmoWeatherCode(wmoCode);
         RealWeather previous = this.currentWeather;
         this.currentWeather = nextWeather;
         if (this.config.getBoolean("weather.log-changes", true) && previous != nextWeather) {
            this.plugin.getLogger().info(
               "RealTime-Wetter aktualisiert (" + this.resolvedLocationName + ", WMO " + wmoCode + "): " + weatherLabel(nextWeather)
            );
         }
         if (this.plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(this.plugin, () -> this.applyWeatherToAllWorlds(nextWeather));
         }
      } catch (Exception ex) {
         this.plugin.getLogger().warning("RealTime-Wetter konnte nicht abgerufen werden: " + ex.getMessage());
      }
   }

   private void applyWeatherToAllWorlds(RealWeather weather) {
      if (!this.isEnabled() || !this.syncWeather || weather == null) {
         return;
      }
      this.applyingWeather = true;
      try {
         for (World world : Bukkit.getWorlds()) {
            if (this.isManagedWorld(world)) {
               this.setWeatherCycleRule(world, false);
               this.applyWeatherToWorld(world, weather);
            }
         }
      } finally {
         this.applyingWeather = false;
      }
   }

   private void applyWeatherToWorld(World world, RealWeather weather) {
      switch (weather) {
         case CLEAR -> {
            world.setStorm(false);
            world.setThundering(false);
            world.setClearWeatherDuration(WEATHER_HOLD_TICKS);
         }
         case RAIN -> {
            world.setStorm(true);
            world.setThundering(false);
            world.setWeatherDuration(WEATHER_HOLD_TICKS);
         }
         case THUNDER -> {
            world.setStorm(true);
            world.setThundering(true);
            world.setWeatherDuration(WEATHER_HOLD_TICKS);
            world.setThunderDuration(WEATHER_HOLD_TICKS);
         }
      }
   }

   private static String weatherLabel(RealWeather weather) {
      return switch (weather) {
         case CLEAR -> "Klar";
         case RAIN -> "Regen";
         case THUNDER -> "Gewitter";
      };
   }

   // ------------------------------------------------------------------ Events & Native Paper Bed Menu (ESC-Style Dialog)

   @EventHandler(priority = EventPriority.MONITOR)
   public void onWorldLoad(WorldLoadEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      World world = event.getWorld();
      if (!this.isManagedWorld(world)) {
         return;
      }
      if (this.syncTime) {
         this.setDaylightCycleRule(world, false);
         world.setTime(currentTicksForZone(this.serverZone));
         if (this.config.getBoolean("bed-menu.prevent-night-skip", true)) {
            this.setPlayersSleepingPercentageRule(world, NO_NIGHT_SKIP_SLEEP_PERCENT);
         }
      }
      if (this.syncWeather) {
         this.setWeatherCycleRule(world, false);
         RealWeather cached = this.currentWeather;
         if (cached != null) {
            this.applyingWeather = true;
            try {
               this.applyWeatherToWorld(world, cached);
            } finally {
               this.applyingWeather = false;
            }
         }
      }
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void onPlayerJoin(PlayerJoinEvent event) {
      if (this.isEnabled() && this.syncTime) {
         this.syncPlayerPersonalTime(event.getPlayer(), Instant.now());
      }
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
      if (this.isEnabled() && this.syncTime) {
         this.syncPlayerPersonalTime(event.getPlayer(), Instant.now());
      }
   }

   @EventHandler
   public void onPlayerQuit(PlayerQuitEvent event) {
      UUID id = event.getPlayer().getUniqueId();
      this.customTimedPlayers.remove(id);
      this.confirmedSleepOnlyUntil.remove(id);
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onWeatherChange(WeatherChangeEvent event) {
      if (!this.isEnabled() || !this.syncWeather || this.applyingWeather) {
         return;
      }
      if (this.currentWeather != null && this.isManagedWorld(event.getWorld())) {
         boolean expectedStorm = this.currentWeather != RealWeather.CLEAR;
         if (event.toWeatherState() != expectedStorm) {
            event.setCancelled(true);
         }
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onThunderChange(ThunderChangeEvent event) {
      if (!this.isEnabled() || !this.syncWeather || this.applyingWeather) {
         return;
      }
      if (this.currentWeather != null && this.isManagedWorld(event.getWorld())) {
         boolean expectedThunder = this.currentWeather == RealWeather.THUNDER;
         if (event.toThunderState() != expectedThunder) {
            event.setCancelled(true);
         }
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onTimeSkip(TimeSkipEvent event) {
      if (!this.isEnabled() || !this.syncTime) {
         return;
      }
      if (event.getSkipReason() == TimeSkipEvent.SkipReason.NIGHT_SKIP
         && this.config.getBoolean("bed-menu.prevent-night-skip", true)
         && this.isManagedWorld(event.getWorld())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onBedEnter(PlayerBedEnterEvent event) {
      if (!this.isEnabled() || event.getBedEnterResult() != PlayerBedEnterEvent.BedEnterResult.OK) {
         return;
      }
      Player player = event.getPlayer();
      if (!this.isManagedWorld(player.getWorld())) {
         return;
      }
      if (this.config.getBoolean("bed-menu.reset-insomnia", true)) {
         try {
            player.setStatistic(Statistic.TIME_SINCE_REST, 0);
         } catch (Throwable ignored) {
         }
      }
      if (!this.config.getBoolean("bed-menu.enabled", true)) {
         return;
      }

      // Falls der Spieler im Dialog bereits "Nur schlafen?" gewählt hat, jetzt ganz normal hinlegen lassen
      Long confirmedUntil = this.confirmedSleepOnlyUntil.remove(player.getUniqueId());
      if (confirmedUntil != null && System.currentTimeMillis() <= confirmedUntil) {
         return;
      }

      // Spawnpunkt sofort speichern und Hinlegen zunächst abfangen, damit der Dialog nicht durch
      // das Schließen des Vanilla-Bett-Screens ein automatisches Aufstehen (STOP_SLEEPING) auslöst.
      Location bedLocation = event.getBed().getLocation().clone();
      try {
         player.setRespawnLocation(bedLocation, false);
      } catch (Throwable ignored) {
      }
      event.setCancelled(true);
      this.openSleepChoiceDialog(player, bedLocation);
   }

   private void openSleepChoiceDialog(Player player, Location bedLocation) {
      try {
         Component title = LEGACY.deserialize(this.config.getString("bed-menu.title", "&e&lGute Nacht!"));
         Component description = LEGACY.deserialize(
            this.config.getString(
               "bed-menu.description",
               "&7Auf diesem Server läuft die &eEchtzeit&7.\n&7Dein Spawnpunkt wurde gespeichert – was möchtest du tun?"
            )
         );
         Component sleepLabel = LEGACY.deserialize(this.config.getString("bed-menu.sleep-only-button", "&aNur schlafen?"));
         Component sleepTooltip = LEGACY.deserialize(
            this.config.getString("bed-menu.sleep-only-tooltip", "&7Bleibe entspannt im Bett liegen (kein Nacht-Überspringen).")
         );
         Component offlineLabel = LEGACY.deserialize(this.config.getString("bed-menu.go-offline-button", "&cOffline gehen?"));
         Component offlineTooltip = LEGACY.deserialize(
            this.config.getString("bed-menu.go-offline-tooltip", "&7Trennt dich sicher vom Server – bis zum nächsten Mal!")
         );
         String sleepMessage = this.config.getString("bed-menu.sleep-only-message", "&aDu ruhst dich aus. Dein Spawnpunkt wurde gespeichert!");
         Component kickMessage = LEGACY.deserialize(
            this.config.getString(
               "bed-menu.go-offline-kick-message",
               "&a&lGute Nacht!\n&7Dein Spawnpunkt wurde gespeichert.\n&7Bis zum nächsten Mal auf &2GreenAttack&7!"
            )
         );

         ClickCallback.Options clickOptions = ClickCallback.Options.builder()
            .uses(1)
            .lifetime(Duration.ofMinutes(2))
            .build();

         ActionButton sleepOnlyButton = ActionButton.builder(sleepLabel)
            .tooltip(sleepTooltip)
            .width(150)
            .action(DialogAction.customClick((view, audience) -> Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
               if (!player.isOnline()) {
                  return;
               }
               if (this.config.getBoolean("bed-menu.reset-insomnia", true)) {
                  try {
                     player.setStatistic(Statistic.TIME_SINCE_REST, 0);
                  } catch (Throwable ignored) {
                  }
               }
               if (bedLocation != null
                  && bedLocation.getWorld() != null
                  && bedLocation.getWorld().equals(player.getWorld())
                  && bedLocation.getBlock().getBlockData() instanceof Bed) {
                  this.confirmedSleepOnlyUntil.put(player.getUniqueId(), System.currentTimeMillis() + 5000L);
                  player.sleep(bedLocation, true);
               }
               if (sleepMessage != null && !sleepMessage.isBlank()) {
                  this.send(player, sleepMessage);
               }
            }, 2L), clickOptions))
            .build();

         ActionButton goOfflineButton = ActionButton.builder(offlineLabel)
            .tooltip(offlineTooltip)
            .width(150)
            .action(DialogAction.customClick((view, audience) -> Bukkit.getScheduler().runTask(this.plugin, () -> {
               if (player.isOnline()) {
                  this.disconnectPlayerCompletely(player, kickMessage);
               }
            }), clickOptions))
            .build();

         Dialog dialog = Dialog.create(builder -> builder.empty()
            .base(DialogBase.builder(title)
               .canCloseWithEscape(true)
               .pause(false)
               .afterAction(DialogBase.DialogAfterAction.CLOSE)
               .body(List.of(DialogBody.plainMessage(description)))
               .build())
            .type(DialogType.confirmation(sleepOnlyButton, goOfflineButton))
         );
         player.showDialog(dialog);
      } catch (Throwable ex) {
         this.plugin.getLogger().warning("RealTime Bett-Menü (Dialog) konnte nicht geöffnet werden: " + ex.getMessage());
      }
   }

   /**
    * Trennt den Spieler komplett vom gesamten Proxy-Netzwerk (Velocity/BungeeCord via BungeeCord-Kanal {@code KickPlayer})
    * statt ihn nur auf die Lobby zurückzuschicken; für Standalone-Server ohne Proxy greift nach 10 Ticks {@link Player#kick(Component)}.
    */
   private void disconnectPlayerCompletely(Player player, Component kickMessage) {
      String legacyReason = LEGACY_SECTION.serialize(kickMessage);
      try {
         byte[] payload = buildProxyKickPayload(player.getName(), legacyReason);
         player.sendPluginMessage(this.plugin, "BungeeCord", payload);
      } catch (Throwable ignored) {
      }
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (player.isOnline()) {
            player.kick(kickMessage);
         }
      }, 10L);
   }

   public static byte[] buildProxyKickPayload(String playerName, String legacyReason) throws IOException {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (DataOutputStream out = new DataOutputStream(bytes)) {
         out.writeUTF("KickPlayer");
         out.writeUTF(playerName == null ? "" : playerName);
         out.writeUTF(legacyReason == null ? "" : legacyReason);
      }
      return bytes.toByteArray();
   }

   // ------------------------------------------------------------------ Paper 1.21.11 / 26.3 GameRule Helpers

   @SuppressWarnings({"unchecked", "deprecation", "removal"})
   private void setBoolGameRule(World world, boolean value, String modernField, String... names) {
      try {
         Class<?> rulesClass = Class.forName("org.bukkit.GameRules");
         Object rule = rulesClass.getField(modernField).get(null);
         if (rule instanceof GameRule<?> gr) {
            world.setGameRule((GameRule<Boolean>) gr, value);
            return;
         }
      } catch (Throwable ignored) {
      }
      for (String name : names) {
         try {
            GameRule<?> byName = GameRule.getByName(name);
            if (byName != null) {
               world.setGameRule((GameRule<Boolean>) byName, value);
               return;
            }
         } catch (Throwable ignored) {
         }
      }
   }

   @SuppressWarnings({"unchecked", "deprecation", "removal"})
   private void setIntGameRule(World world, int value, String modernField, String... names) {
      try {
         Class<?> rulesClass = Class.forName("org.bukkit.GameRules");
         Object rule = rulesClass.getField(modernField).get(null);
         if (rule instanceof GameRule<?> gr) {
            world.setGameRule((GameRule<Integer>) gr, value);
            return;
         }
      } catch (Throwable ignored) {
      }
      for (String name : names) {
         try {
            GameRule<?> byName = GameRule.getByName(name);
            if (byName != null) {
               world.setGameRule((GameRule<Integer>) byName, value);
               return;
            }
         } catch (Throwable ignored) {
         }
      }
   }

   private void setDaylightCycleRule(World world, boolean enabled) {
      this.setBoolGameRule(world, enabled, "ADVANCE_TIME", "advance_time", "doDaylightCycle");
   }

   private void setWeatherCycleRule(World world, boolean enabled) {
      this.setBoolGameRule(world, enabled, "ADVANCE_WEATHER", "advance_weather", "doWeatherCycle");
   }

   private void setPlayersSleepingPercentageRule(World world, int percentage) {
      this.setIntGameRule(world, percentage, "PLAYERS_SLEEPING_PERCENTAGE", "players_sleeping_percentage", "playersSleepingPercentage");
   }
}
