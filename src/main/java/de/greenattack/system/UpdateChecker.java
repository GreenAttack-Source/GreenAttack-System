package de.greenattack.system;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.scheduler.BukkitTask;

/**
 * Fest integrierter, asynchroner GitHub-Release-Update-Checker fuer GreenAttack-System.
 * Prueft ueber die GitHub-API mit automatischem Web-Redirect-Fallback (immun gegen API-Rate-Limits)
 * und informiert ausschliesslich Operatoren (OPs) sofort und genau einmal pro Server-Instanz.
 */
public final class UpdateChecker implements Listener {

    public static final String GITHUB_LATEST_RELEASE_API =
            "https://api.github.com/repos/GreenAttack-Source/GreenAttack-System/releases/latest";
    public static final String GITHUB_LATEST_RELEASE_WEB =
            "https://github.com/GreenAttack-Source/GreenAttack-System/releases/latest";
    public static final String GITHUB_REPO_BASE =
            "https://github.com/GreenAttack-Source/GreenAttack-System";

    private static final Pattern TAG_FROM_URL_PATTERN = Pattern.compile("/releases/tag/([^/?#]+)");
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final long CHECK_INTERVAL_TICKS = 15L * 60L * 20L; // alle 15 Minuten
    private static final long JOIN_RECHECK_COOLDOWN_MS = 60_000L; // max. 1x pro Minute bei Join nachpruefen

    private final GreenAttackSystemPlugin plugin;
    private final String currentVersion;
    private final String apiUrl;
    private final String webUrl;
    private final HttpClient apiHttpClient;
    private final HttpClient redirectProbeClient;
    private final ExecutorService executor;
    private final Map<UUID, String> notifiedVersionByPlayer = new ConcurrentHashMap<>();
    private final AtomicBoolean fetchInFlight = new AtomicBoolean(false);

    private volatile ReleaseInfo latestRelease;
    private volatile String lastConsoleLoggedVersion;
    private volatile long lastSuccessfulCheckMs;
    private volatile boolean warningLogged;
    private volatile BukkitTask periodicTask;

    public UpdateChecker(GreenAttackSystemPlugin plugin) {
        this(plugin, resolvePluginVersion(plugin), GITHUB_LATEST_RELEASE_API, GITHUB_LATEST_RELEASE_WEB);
    }

    /** Paket-interner Konstruktor fuer End-to-End HTTP-Tests gegen einen lokalen Testserver. */
    UpdateChecker(String currentVersion, String apiUrl, String webUrl) {
        this(null, normalizeVersion(currentVersion), apiUrl, webUrl);
    }

    private UpdateChecker(GreenAttackSystemPlugin plugin, String currentVersion, String apiUrl, String webUrl) {
        this.plugin = plugin;
        this.currentVersion = normalizeVersion(currentVersion);
        this.apiUrl = apiUrl;
        this.webUrl = webUrl;
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "GreenAttack-UpdateChecker");
            thread.setDaemon(true);
            return thread;
        });
        // WICHTIG: Niemals this.executor an HttpClient uebergeben (Single-Thread-Deadlock bei .send()!).
        this.apiHttpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.redirectProbeClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** Paket-interner Konstruktor fuer reine Logik-Unit-Tests ohne HTTP. */
    UpdateChecker(String currentVersion) {
        this.plugin = null;
        this.currentVersion = normalizeVersion(currentVersion);
        this.apiUrl = GITHUB_LATEST_RELEASE_API;
        this.webUrl = GITHUB_LATEST_RELEASE_WEB;
        this.executor = null;
        this.apiHttpClient = null;
        this.redirectProbeClient = null;
    }

    public void start() {
        this.cancelPeriodicTask();
        if (this.plugin == null) {
            return;
        }
        this.checkNowAsync();
        this.periodicTask = this.plugin.getServer().getScheduler().runTaskTimerAsynchronously(
                this.plugin,
                this::fetchLatestReleaseBlocking,
                CHECK_INTERVAL_TICKS,
                CHECK_INTERVAL_TICKS
        );
    }

    public void reload() {
        this.checkNowAsync();
    }

    public void shutdown() {
        this.cancelPeriodicTask();
        if (this.executor != null) {
            this.executor.shutdownNow();
        }
    }

    private void cancelPeriodicTask() {
        BukkitTask task = this.periodicTask;
        this.periodicTask = null;
        if (task != null) {
            try {
                task.cancel();
            } catch (Throwable ignored) {
            }
        }
    }

    public void checkNowAsync() {
        if (this.executor == null || this.executor.isShutdown()) {
            return;
        }
        this.executor.execute(this::fetchLatestReleaseBlocking);
    }

    private void fetchLatestReleaseBlocking() {
        if (this.apiHttpClient == null || !this.fetchInFlight.compareAndSet(false, true)) {
            return;
        }
        try {
            StringBuilder errors = new StringBuilder();
            ReleaseInfo found = this.fetchViaGitHubApi(errors);
            if (found == null) {
                found = this.fetchViaGitHubWebRedirect(errors);
            }
            if (found != null) {
                this.lastSuccessfulCheckMs = System.currentTimeMillis();
                this.warningLogged = false;
                this.applyReleaseInfo(found);
            } else if (this.plugin != null && !this.warningLogged) {
                this.warningLogged = true;
                String detail = errors.isEmpty() ? "" : " (" + errors + ")";
                this.plugin.getLogger().warning("[UpdateChecker] Konnte aktuelle GitHub-Version voruebergehend nicht abrufen" + detail + ".");
            }
        } finally {
            this.fetchInFlight.set(false);
        }
    }

    private ReleaseInfo fetchViaGitHubApi(StringBuilder errors) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(this.apiUrl))
                    .timeout(Duration.ofSeconds(8))
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "GreenAttack-System/" + this.currentVersion)
                    .GET()
                    .build();
            HttpResponse<String> response = this.apiHttpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                ReleaseInfo parsed = parseLatestReleaseJson(response.body());
                if (parsed != null) {
                    return parsed;
                }
                appendError(errors, "api:invalid_json");
            } else {
                appendError(errors, "api:HTTP_" + response.statusCode());
            }
        } catch (Throwable ex) {
            appendError(errors, "api:" + ex.getClass().getSimpleName() + (ex.getMessage() != null ? ":" + ex.getMessage() : ""));
        }
        return null;
    }

    /**
     * Fallback ueber https://github.com/.../releases/latest (302 Location -> /releases/tag/vX.Y).
     * Funktioniert auch auf geteilten Hosting-IPs, falls api.github.com HTTP 403 Rate-Limit liefert.
     */
    private ReleaseInfo fetchViaGitHubWebRedirect(StringBuilder errors) {
        if (this.redirectProbeClient == null) {
            return null;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(this.webUrl))
                    .timeout(Duration.ofSeconds(8))
                    .header("User-Agent", "GreenAttack-System/" + this.currentVersion)
                    .method("HEAD", HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<Void> response = this.redirectProbeClient.send(request, HttpResponse.BodyHandlers.discarding());
            Optional<String> location = response.headers().firstValue("location");
            if (location.isPresent()) {
                ReleaseInfo parsed = parseRedirectLocation(location.get());
                if (parsed != null) {
                    return parsed;
                }
            }
            // Falls HEAD nicht umgeleitet wurde, GET mit Redirect-Verfolgung pruefen
            HttpRequest getReq = HttpRequest.newBuilder(URI.create(this.webUrl))
                    .timeout(Duration.ofSeconds(8))
                    .header("User-Agent", "GreenAttack-System/" + this.currentVersion)
                    .GET()
                    .build();
            HttpResponse<Void> followed = this.apiHttpClient.send(getReq, HttpResponse.BodyHandlers.discarding());
            ReleaseInfo parsedGet = parseRedirectLocation(followed.uri().toString());
            if (parsedGet != null) {
                return parsedGet;
            }
            appendError(errors, "web:HTTP_" + followed.statusCode());
        } catch (Throwable ex) {
            appendError(errors, "web:" + ex.getClass().getSimpleName() + (ex.getMessage() != null ? ":" + ex.getMessage() : ""));
        }
        return null;
    }

    private static void appendError(StringBuilder sb, String entry) {
        if (sb == null || entry == null || entry.isBlank()) {
            return;
        }
        if (!sb.isEmpty()) {
            sb.append(", ");
        }
        sb.append(entry);
    }

    public static ReleaseInfo parseRedirectLocation(String locationUrl) {
        if (locationUrl == null || locationUrl.isBlank()) {
            return null;
        }
        Matcher matcher = TAG_FROM_URL_PATTERN.matcher(locationUrl.trim());
        if (!matcher.find()) {
            return null;
        }
        String rawTag = matcher.group(1).trim();
        String version = normalizeVersion(rawTag);
        if (version.isBlank()) {
            return null;
        }
        // Pre-Releases (z. B. v5.3-Beta) ueber Web-Redirect nicht melden
        if (version.contains("-")) {
            return null;
        }
        String releaseUrl = GITHUB_REPO_BASE + "/releases/tag/" + rawTag;
        String downloadUrl = GITHUB_REPO_BASE + "/releases/download/" + rawTag + "/GreenAttack-System-" + version + ".jar";
        return new ReleaseInfo(version, releaseUrl, downloadUrl);
    }

    void applyReleaseInfo(ReleaseInfo release) {
        if (release == null || release.version().isBlank()) {
            return;
        }
        this.latestRelease = release;
        if (!this.isUpdateAvailable()) {
            return;
        }
        if (this.plugin != null && !release.version().equals(this.lastConsoleLoggedVersion)) {
            this.lastConsoleLoggedVersion = release.version();
            this.plugin.getLogger().info("[UpdateChecker] Neue Version verfuegbar: v" + release.version()
                    + " (aktuell installiert: v" + this.currentVersion + ") -> " + release.downloadUrl());
        }
        if (this.plugin != null && this.plugin.isEnabled()) {
            this.plugin.getServer().getScheduler().runTask(this.plugin, () -> {
                for (Player online : this.plugin.getServer().getOnlinePlayers()) {
                    this.tryNotifyOperator(online);
                }
            });
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (this.plugin == null) {
            return;
        }
        Player player = event.getPlayer();
        if (!player.isOp()) {
            return;
        }
        if (this.isUpdateAvailable()) {
            // Sofort direkt beim Betreten senden (ohne Verzoegerung, genau einmal pro Server & Version)
            this.tryNotifyOperator(player);
            return;
        }
        // Falls noch kein Check erfolgreich war oder der letzte Check > 60s her ist, sofort asynchron nachpruefen
        long now = System.currentTimeMillis();
        if (this.lastSuccessfulCheckMs == 0L || (now - this.lastSuccessfulCheckMs) >= JOIN_RECHECK_COOLDOWN_MS) {
            this.checkNowAsync();
        }
    }

    /**
     * Sendet dem Spieler die Update-Meldung genau einmal pro Server-Instanz und Ziel-Version,
     * ausschliesslich wenn der Spieler Operator (OP) ist.
     */
    public boolean tryNotifyOperator(Player player) {
        if (player == null || !player.isOp()) {
            return false;
        }
        ReleaseInfo release = this.latestRelease;
        if (release == null || !isNewerVersion(release.version(), this.currentVersion)) {
            return false;
        }
        if (!this.claimNotificationOnce(player.getUniqueId(), release.version())) {
            return false;
        }
        player.sendMessage(buildOperatorNotification(this.currentVersion, release));
        return true;
    }

    boolean claimNotificationOnce(UUID playerId, String version) {
        if (playerId == null || version == null || version.isBlank()) {
            return false;
        }
        String normalized = normalizeVersion(version);
        String previous = this.notifiedVersionByPlayer.put(playerId, normalized);
        return !normalized.equals(previous);
    }

    public boolean isUpdateAvailable() {
        ReleaseInfo release = this.latestRelease;
        return release != null && isNewerVersion(release.version(), this.currentVersion);
    }

    public ReleaseInfo getLatestRelease() {
        return this.latestRelease;
    }

    public String getCurrentVersion() {
        return this.currentVersion;
    }

    public static Component buildOperatorNotification(String currentVersion, ReleaseInfo release) {
        String current = normalizeVersion(currentVersion);
        String latest = normalizeVersion(release.version());
        String downloadUrl = safeHttpUrl(release.downloadUrl(), GITHUB_LATEST_RELEASE_WEB);
        String releaseUrl = safeHttpUrl(release.releaseUrl(), GITHUB_LATEST_RELEASE_WEB);

        Component border = MINI_MESSAGE.deserialize("<dark_gray>▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬▬</dark_gray>");
        Component header = MINI_MESSAGE.deserialize(
                " <gradient:#16a34a:#4ade80><bold>GreenAttack-System</bold></gradient>"
                        + " <dark_gray>»</dark_gray> <color:#bef264><bold>Update verfügbar!</bold></color>"
        );
        Component versions = Component.text(" ")
                .append(MINI_MESSAGE.deserialize("<gray>Installiert:</gray> "))
                .append(MINI_MESSAGE.deserialize("<color:#f87171>v" + escapeMiniMessage(current) + "</color>"))
                .append(MINI_MESSAGE.deserialize(" <dark_gray>➜</dark_gray> <gray>Aktuell:</gray> "))
                .append(MINI_MESSAGE.deserialize("<color:#4ade80><bold>v" + escapeMiniMessage(latest) + "</bold></color>"));

        Component downloadBtn = MINI_MESSAGE.deserialize("<color:#4ade80><bold>[⬇ Direkt-Download]</bold></color>")
                .clickEvent(ClickEvent.openUrl(downloadUrl))
                .hoverEvent(HoverEvent.showText(
                        MINI_MESSAGE.deserialize("<color:#4ade80>Klicken für direkten JAR-Download</color>\n<gray>"
                                + escapeMiniMessage(downloadUrl) + "</gray>")
                ));

        Component releaseBtn = MINI_MESSAGE.deserialize("<color:#facc15><bold>[↗ GitHub Release]</bold></color>")
                .clickEvent(ClickEvent.openUrl(releaseUrl))
                .hoverEvent(HoverEvent.showText(
                        MINI_MESSAGE.deserialize("<color:#facc15>Release-Notes auf GitHub öffnen</color>\n<gray>"
                                + escapeMiniMessage(releaseUrl) + "</gray>")
                ));

        Component actions = Component.text(" ")
                .append(downloadBtn)
                .append(MINI_MESSAGE.deserialize("  <dark_gray>|</dark_gray>  "))
                .append(releaseBtn);

        return Component.empty()
                .append(border)
                .append(Component.newline())
                .append(header)
                .append(Component.newline())
                .append(versions)
                .append(Component.newline())
                .append(actions)
                .append(Component.newline())
                .append(border);
    }

    public static ReleaseInfo parseLatestReleaseJson(String jsonBody) {
        if (jsonBody == null || jsonBody.isBlank()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(jsonBody);
            if (!parsed.isJsonObject()) {
                return null;
            }
            JsonObject root = parsed.getAsJsonObject();
            if (getBoolean(root, "draft") || getBoolean(root, "prerelease")) {
                return null;
            }
            String tagName = getString(root, "tag_name");
            String version = normalizeVersion(tagName);
            if (version.isBlank()) {
                return null;
            }
            String releaseUrl = safeHttpUrl(getString(root, "html_url"), GITHUB_LATEST_RELEASE_WEB);
            String downloadUrl = findJarDownloadUrl(root);
            if (downloadUrl == null || downloadUrl.isBlank()) {
                downloadUrl = releaseUrl;
            }
            return new ReleaseInfo(version, releaseUrl, downloadUrl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String findJarDownloadUrl(JsonObject root) {
        JsonElement assetsEl = root.get("assets");
        if (assetsEl == null || !assetsEl.isJsonArray()) {
            return null;
        }
        JsonArray assets = assetsEl.getAsJsonArray();
        String fallbackJar = null;
        for (JsonElement element : assets) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject asset = element.getAsJsonObject();
            String name = getString(asset, "name");
            String url = safeHttpUrl(getString(asset, "browser_download_url"), null);
            if (name == null || url == null) {
                continue;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".jar") && !lower.endsWith("-sources.jar")) {
                if (lower.startsWith("greenattack-system")) {
                    return url;
                }
                if (fallbackJar == null) {
                    fallbackJar = url;
                }
            }
        }
        return fallbackJar;
    }

    public static boolean isNewerVersion(String candidate, String current) {
        return compareVersions(candidate, current) > 0;
    }

    public static int compareVersions(String a, String b) {
        String normA = normalizeVersion(a);
        String normB = normalizeVersion(b);
        if (normA.equalsIgnoreCase(normB)) {
            return 0;
        }
        if (normA.isBlank()) {
            return -1;
        }
        if (normB.isBlank()) {
            return 1;
        }

        int dashA = normA.indexOf('-');
        int dashB = normB.indexOf('-');
        String coreA = dashA >= 0 ? normA.substring(0, dashA) : normA;
        String coreB = dashB >= 0 ? normB.substring(0, dashB) : normB;
        String preA = dashA >= 0 ? normA.substring(dashA + 1) : "";
        String preB = dashB >= 0 ? normB.substring(dashB + 1) : "";

        String[] partsA = coreA.split("\\.");
        String[] partsB = coreB.split("\\.");
        int maxLen = Math.max(partsA.length, partsB.length);
        for (int i = 0; i < maxLen; i++) {
            int numA = i < partsA.length ? parseIntSafe(partsA[i]) : 0;
            int numB = i < partsB.length ? parseIntSafe(partsB[i]) : 0;
            if (numA != numB) {
                return Integer.compare(numA, numB);
            }
        }

        if (preA.isEmpty() && preB.isEmpty()) {
            return 0;
        }
        if (preA.isEmpty()) {
            return 1;
        }
        if (preB.isEmpty()) {
            return -1;
        }
        return preA.compareToIgnoreCase(preB);
    }

    public static String normalizeVersion(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() > 1 && (trimmed.charAt(0) == 'v' || trimmed.charAt(0) == 'V') && Character.isDigit(trimmed.charAt(1))) {
            trimmed = trimmed.substring(1);
        }
        return trimmed;
    }

    private static int parseIntSafe(String part) {
        if (part == null || part.isBlank()) {
            return 0;
        }
        String digits = part.replaceAll("[^0-9].*$", "");
        if (digits.isEmpty()) {
            return 0;
        }
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static String safeHttpUrl(String candidate, String fallback) {
        if (candidate == null) {
            return fallback;
        }
        String trimmed = candidate.trim();
        if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            return trimmed;
        }
        return fallback;
    }

    private static String escapeMiniMessage(String text) {
        return text == null ? "" : text.replace("<", "\\<");
    }

    private static String getString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : null;
    }

    private static boolean getBoolean(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsBoolean();
    }

    private static String resolvePluginVersion(GreenAttackSystemPlugin plugin) {
        try {
            String metaVersion = plugin.getPluginMeta().getVersion();
            if (metaVersion != null && !metaVersion.isBlank()) {
                return normalizeVersion(metaVersion);
            }
        } catch (Throwable ignored) {
        }
        try {
            return normalizeVersion(plugin.getDescription().getVersion());
        } catch (Throwable ignored) {
            return "0.0";
        }
    }

    public record ReleaseInfo(String version, String releaseUrl, String downloadUrl) {
    }
}
