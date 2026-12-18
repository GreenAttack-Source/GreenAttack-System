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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
 * Asynchroner GitHub-Release-Update-Checker fuer GreenAttack-System.
 * Informiert ausschließlich Operatoren (OPs) beim Betreten dieses Servers einmalig,
 * wenn eine neuere stabile Version auf GitHub verfuegbar ist.
 */
public final class UpdateChecker implements Listener {

    public static final String GITHUB_LATEST_RELEASE_API =
            "https://api.github.com/repos/GreenAttack-Source/GreenAttack-System/releases/latest";
    public static final String GITHUB_RELEASES_FALLBACK_URL =
            "https://github.com/GreenAttack-Source/GreenAttack-System/releases/latest";

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final long JOIN_NOTIFY_DELAY_TICKS = 40L;
    private static final long CHECK_INTERVAL_TICKS = 360L * 60L * 20L;

    private final GreenAttackSystemPlugin plugin;
    private final String currentVersion;
    private final HttpClient httpClient;
    private final ExecutorService executor;
    private final Map<UUID, String> notifiedVersionByPlayer = new ConcurrentHashMap<>();

    private volatile ReleaseInfo latestRelease;
    private volatile String lastConsoleLoggedVersion;
    private volatile BukkitTask periodicTask;

    public UpdateChecker(GreenAttackSystemPlugin plugin) {
        this.plugin = plugin;
        this.currentVersion = resolvePluginVersion(plugin);
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "GreenAttack-UpdateChecker");
            thread.setDaemon(true);
            return thread;
        });
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .executor(this.executor)
                .build();
    }

    /**
     * Paket-interner Konstruktor fuer Unit-Tests ohne laufenden Paper-Server.
     */
    UpdateChecker(String currentVersion) {
        this.plugin = null;
        this.currentVersion = normalizeVersion(currentVersion);
        this.executor = null;
        this.httpClient = null;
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
        if (this.httpClient == null) {
            return;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(GITHUB_LATEST_RELEASE_API))
                    .timeout(Duration.ofSeconds(5))
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "GreenAttack-System/" + this.currentVersion)
                    .GET()
                    .build();
            HttpResponse<String> response = this.httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return;
            }
            ReleaseInfo parsed = parseLatestReleaseJson(response.body());
            if (parsed == null) {
                return;
            }
            this.applyReleaseInfo(parsed);
        } catch (Throwable ignored) {
            // Offline, Timeout oder Rate-Limit: stillschweigend ignorieren, niemals Server-Lag verursachen.
        }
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
            this.plugin.getLogger().info("Neue Version verfuegbar: v" + release.version()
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
        if (!this.isUpdateAvailable()) {
            return;
        }
        this.plugin.getServer().getScheduler().runTaskLater(this.plugin, () -> {
            if (player.isOnline()) {
                this.tryNotifyOperator(player);
            }
        }, JOIN_NOTIFY_DELAY_TICKS);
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
        String downloadUrl = safeHttpUrl(release.downloadUrl(), GITHUB_RELEASES_FALLBACK_URL);
        String releaseUrl = safeHttpUrl(release.releaseUrl(), GITHUB_RELEASES_FALLBACK_URL);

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
            String releaseUrl = safeHttpUrl(getString(root, "html_url"), GITHUB_RELEASES_FALLBACK_URL);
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

    /**
     * Vergleicht zwei semantische Versionen (z. B. "v5.5" vs "5.5.1" vs "5.6" vs "5.5-beta").
     * Gibt > 0 zurueck, wenn a neuer als b ist, < 0 wenn a aelter ist, 0 wenn gleich.
     */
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
