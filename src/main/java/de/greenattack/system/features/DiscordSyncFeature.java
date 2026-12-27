package de.greenattack.system.features;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.event.EventSubscription;
import net.luckperms.api.event.user.UserDataRecalculateEvent;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.NodeType;
import net.luckperms.api.node.types.InheritanceNode;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.scheduler.BukkitTask;

/**
 * Striktes One-Way LuckPerms -> Discord Sync-Modul über die externe GreenAttack Web-API.
 * Unterstützt PaperMC 1.21.11 bis 26.3 ohne NMS (Java 21 HttpClient + Gson + LuckPerms API 5.x + MiniMessage).
 */
public final class DiscordSyncFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {

    public static final String PERM_LINK = "system.discordsync.link";
    public static final String PERM_UNLINK = "system.discordsync.unlink";
    public static final String PERM_ADMIN = "greenattacklink.admin";
    public static final String PERM_ADMIN_ALT = "system.discordsync.admin";

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final Gson GSON = new Gson();
    private static final Pattern VERSION_PATTERN = Pattern.compile("^(\\d+)\\.(\\d+)(?:\\.(\\d+))?");
    private static final long DEBOUNCE_MILLIS = 2_000L;
    private static final long PERIODIC_REQUEST_DELAY_MILLIS = 200L;

    private final Map<UUID, Long> codeCooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, Long> syncWarnCooldowns = new ConcurrentHashMap<>();
    private final Set<UUID> knownLinkedUuids = ConcurrentHashMap.newKeySet();
    private final Map<UUID, ScheduledFuture<?>> pendingRecalcDebounces = new ConcurrentHashMap<>();
    private final File linkedCacheFile;

    private volatile boolean versionSupported;
    private volatile String detectedMcVersion = "";
    private volatile LuckPerms luckPerms;
    private volatile EventSubscription<UserDataRecalculateEvent> luckPermsSubscription;
    private volatile LinkApiClient apiClient;
    private volatile BukkitTask periodicSyncTask;

    private final ExecutorService httpExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "GreenAttack-DiscordSync-HTTP");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService debounceScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "GreenAttack-DiscordSync-Debounce");
        t.setDaemon(true);
        return t;
    });

    public record GroupSnapshot(String primaryGroup, List<String> groups) {}

    public record LinkCodeResponse(boolean ok, String code, int expiresInSeconds, String error, int statusCode) {}

    public record SimpleApiResponse(
            boolean ok,
            boolean changed,
            String error,
            int statusCode,
            Boolean linked,
            boolean relinkRequired,
            String reason
    ) {
        public SimpleApiResponse(boolean ok, boolean changed, String error, int statusCode) {
            this(ok, changed, error, statusCode, null, false, "");
        }
    }

    public record LinkedUsersResponse(boolean ok, List<UUID> uuids, String error, int statusCode) {}

    public DiscordSyncFeature(GreenAttackSystemPlugin plugin) {
        super(plugin, "discordsync");
        this.linkedCacheFile = this.featureFile("linked-cache.yml");
        this.detectedMcVersion = safeGetMinecraftVersion();
        this.versionSupported = isSupportedMinecraftVersion(this.detectedMcVersion);
        if (!this.versionSupported) {
            plugin.getLogger().severe("[DiscordSync] Nicht unterstützte Minecraft-Version: " + this.detectedMcVersion
                    + ". Erlaubt ist ausschließlich PaperMC 1.21.11 bis 26.3. DiscordSync wird deaktiviert.");
            return;
        }
        this.loadLinkedCache();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        initializeRuntime();
    }

    /**
     * Entscheidet, ob ein Spieler ingame vor einer unterbrochenen/fehlerhaften Discord-Synchronisation
     * gewarnt werden soll (ohne jemals Spieler zu nerven, die Discord noch nie verknüpft haben).
     */
    public static boolean shouldWarnPlayer(SimpleApiResponse res, boolean wasPreviouslyLinked) {
        if (res == null) {
            return wasPreviouslyLinked;
        }
        if (res.relinkRequired()) {
            return true;
        }
        String err = res.error() == null ? "" : res.error().trim().toLowerCase(Locale.ROOT);
        String reason = res.reason() == null ? "" : res.reason().trim().toLowerCase(Locale.ROOT);

        boolean explicitlyNotLinked = "not_linked".equals(err)
                || "unlinked".equals(err)
                || "not_linked".equals(reason)
                || "unlinked".equals(reason)
                || Boolean.FALSE.equals(res.linked());

        if (explicitlyNotLinked) {
            return wasPreviouslyLinked;
        }
        if (!res.ok()) {
            // Bei echten Sync-/Member-Fehlern (z. B. member_not_found, discord_error, http_4xx/5xx) immer warnen
            return true;
        }
        if (!reason.isEmpty() && (reason.contains("not_found")
                || reason.contains("missing")
                || reason.contains("fail")
                || reason.contains("error")
                || reason.contains("relink")
                || reason.contains("mismatch")
                || reason.contains("detach")
                || reason.contains("invalid"))) {
            return true;
        }
        return false;
    }

    /**
     * Prüft strikt, ob die Minecraft-Version zwischen 1.21.11 und einschließlich 26.3 liegt
     * (erlaubt: 1.21.11, 26.1, 26.1.1, 26.1.2, 26.2, 26.3; alles unter 1.21.11 und über 26.3 wird abgelehnt).
     */
    public static boolean isSupportedMinecraftVersion(String rawVersion) {
        if (rawVersion == null || rawVersion.isBlank()) return false;
        Matcher m = VERSION_PATTERN.matcher(rawVersion.trim());
        if (!m.find()) return false;
        int major = Integer.parseInt(m.group(1));
        int minor = Integer.parseInt(m.group(2));
        int patch = m.group(3) != null ? Integer.parseInt(m.group(3)) : 0;

        if (major == 1) {
            return minor == 21 && patch == 11;
        }
        if (major == 26) {
            if (minor == 1) return patch >= 0 && patch <= 2;
            if (minor == 2) return patch == 0;
            if (minor == 3) return patch == 0;
            return false;
        }
        return false;
    }

    public static String normalizeBaseUrl(String rawUrl) {
        if (rawUrl == null) return "";
        String trimmed = rawUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    public static GroupSnapshot normalizeGroups(String rawPrimary, Collection<String> rawGroups) {
        String primary = (rawPrimary == null || rawPrimary.isBlank())
                ? "default"
                : rawPrimary.trim().toLowerCase(Locale.ROOT);
        Set<String> deduped = new LinkedHashSet<>();
        if (rawGroups != null) {
            for (String g : rawGroups) {
                if (g != null && !g.isBlank()) {
                    deduped.add(g.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        deduped.add(primary);
        return new GroupSnapshot(primary, new ArrayList<>(deduped));
    }

    private String safeGetMinecraftVersion() {
        try {
            return Bukkit.getMinecraftVersion();
        } catch (Throwable ex) {
            return "";
        }
    }

    private void initializeRuntime() {
        stopRuntime();
        if (!this.versionSupported || !this.isEnabled()) {
            return;
        }

        String apiUrl = normalizeBaseUrl(this.config.getString("api-url", ""));
        String apiSecret = this.config.getString("api-secret", "");
        String serverName = this.config.getString("server-name", "smp");
        int timeoutSeconds = Math.max(1, Math.min(30, this.config.getInt("http-timeout-seconds", 5)));
        String pluginVersion = this.plugin.getDescription().getVersion();

        this.apiClient = new LinkApiClient(apiUrl, apiSecret, serverName, pluginVersion, timeoutSeconds, this.httpExecutor);

        this.luckPerms = resolveLuckPerms();
        if (this.luckPerms == null) {
            this.plugin.getLogger().severe("[DiscordSync] LuckPerms API wurde nicht gefunden! DiscordSync benötigt LuckPerms 5.x und bleibt inaktiv.");
            return;
        }

        if (!isApiConfigured()) {
            this.plugin.getLogger().warning("[DiscordSync] Bitte trage 'api-url' und 'api-secret' in features/discordsync/config.yml ein und führe /galink reload aus.");
        }

        // Trigger 1 (Echtzeit): LuckPerms UserDataRecalculateEvent – NUR wenn der Spieler auf DIESEM Server online ist
        this.luckPermsSubscription = this.luckPerms.getEventBus().subscribe(
                this.plugin,
                UserDataRecalculateEvent.class,
                this::onLuckPermsRecalculate
        );

        // Trigger 3 (Periodischer Hintergrund-Sync für Offline-Spieler & ablaufende temporäre Ränge): nur auf primary-sync-node
        boolean primaryNode = this.config.getBoolean("primary-sync-node", true);
        int intervalMinutes = Math.max(1, this.config.getInt("sync-interval-minutes", 15));
        if (primaryNode) {
            long periodTicks = intervalMinutes * 60L * 20L;
            this.periodicSyncTask = Bukkit.getScheduler().runTaskTimerAsynchronously(
                    this.plugin,
                    this::runPeriodicLinkedSync,
                    periodTicks,
                    periodTicks
            );
            this.plugin.getLogger().info("[DiscordSync] Aktiviert als Primary-Sync-Node (" + serverName + ", Intervall: " + intervalMinutes + " Min.).");
        } else {
            this.plugin.getLogger().info("[DiscordSync] Aktiviert als Secondary-Node (" + serverName + ", ohne periodischen Offline-Sync).");
        }
    }

    private void stopRuntime() {
        if (this.periodicSyncTask != null) {
            this.periodicSyncTask.cancel();
            this.periodicSyncTask = null;
        }
        if (this.luckPermsSubscription != null) {
            try {
                this.luckPermsSubscription.close();
            } catch (Throwable ignored) {}
            this.luckPermsSubscription = null;
        }
        for (ScheduledFuture<?> future : this.pendingRecalcDebounces.values()) {
            future.cancel(false);
        }
        this.pendingRecalcDebounces.clear();
    }

    public void reloadFeature() {
        this.reload();
        if (!this.versionSupported) return;
        this.initializeRuntime();
    }

    public void shutdownFeature() {
        stopRuntime();
        this.debounceScheduler.shutdownNow();
        this.httpExecutor.shutdown();
        try {
            this.httpExecutor.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private LuckPerms resolveLuckPerms() {
        try {
            RegisteredServiceProvider<LuckPerms> provider = Bukkit.getServicesManager().getRegistration(LuckPerms.class);
            if (provider != null && provider.getProvider() != null) {
                return provider.getProvider();
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private boolean isApiConfigured() {
        LinkApiClient client = this.apiClient;
        return client != null && client.isConfigured();
    }

    private boolean isFeatureOperational() {
        return this.versionSupported && this.isEnabled() && this.luckPerms != null && isApiConfigured();
    }

    // ------------------------------------------------------------------ LuckPerms Group Collection

    private GroupSnapshot extractGroups(User user) {
        if (user == null) {
            return new GroupSnapshot("default", List.of("default"));
        }
        String primary = user.getPrimaryGroup();
        List<String> names = new ArrayList<>();
        try {
            Collection<Group> inherited = user.getInheritedGroups(user.getQueryOptions());
            for (Group g : inherited) {
                if (g != null && g.getName() != null) {
                    names.add(g.getName());
                }
            }
        } catch (Throwable ignored) {}
        try {
            for (InheritanceNode node : user.getNodes(NodeType.INHERITANCE)) {
                if (node != null && node.getValue() && !node.hasExpired()) {
                    names.add(node.getGroupName());
                }
            }
        } catch (Throwable ignored) {}
        return normalizeGroups(primary, names);
    }

    private CompletableFuture<GroupSnapshot> loadGroupsAsync(UUID uuid) {
        LuckPerms lp = this.luckPerms;
        if (lp == null) {
            return CompletableFuture.completedFuture(new GroupSnapshot("default", List.of("default")));
        }
        User loaded = lp.getUserManager().getUser(uuid);
        if (loaded != null) {
            return CompletableFuture.completedFuture(extractGroups(loaded));
        }
        return lp.getUserManager().loadUser(uuid).thenApply(this::extractGroups);
    }

    // ------------------------------------------------------------------ Sync Triggers (1: Echtzeit, 2: Join, 3: Periodisch)

    private void onLuckPermsRecalculate(UserDataRecalculateEvent event) {
        if (!isFeatureOperational()) return;
        UUID uuid = event.getUser().getUniqueId();
        // WICHTIG: Nur senden, wenn der Spieler aktuell auf DIESEM Server online ist (keine Doppel-Syncs zwischen Lobby & SMP!)
        Player online = Bukkit.getPlayer(uuid);
        if (online == null || !online.isOnline()) return;

        final String playerName = online.getName();
        final GroupSnapshot snapshot = extractGroups(event.getUser());
        ScheduledFuture<?> prev = pendingRecalcDebounces.remove(uuid);
        if (prev != null) prev.cancel(false);

        ScheduledFuture<?> task = debounceScheduler.schedule(() -> {
            pendingRecalcDebounces.remove(uuid);
            if (!isFeatureOperational()) return;
            Player stillOnline = Bukkit.getPlayer(uuid);
            if (stillOnline == null || !stillOnline.isOnline()) return;
            User freshUser = this.luckPerms != null ? this.luckPerms.getUserManager().getUser(uuid) : null;
            GroupSnapshot finalSnap = freshUser != null ? extractGroups(freshUser) : snapshot;
            pushUserSyncAsync(uuid, playerName, finalSnap);
        }, DEBOUNCE_MILLIS, TimeUnit.MILLISECONDS);
        pendingRecalcDebounces.put(uuid, task);
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (!isFeatureOperational()) return;
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        Bukkit.getScheduler().runTaskLaterAsynchronously(this.plugin, () -> {
            if (!isFeatureOperational()) return;
            loadGroupsAsync(uuid).thenAccept(snap -> pushUserSyncAsync(uuid, name, snap))
                    .exceptionally(ex -> {
                        this.plugin.getLogger().warning("[DiscordSync] Join-Sync für " + name + " fehlgeschlagen: " + compactError(ex));
                        return null;
                    });
        }, 20L);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        ScheduledFuture<?> pending = pendingRecalcDebounces.remove(id);
        if (pending != null) pending.cancel(false);
        this.syncWarnCooldowns.remove(id);
    }

    private void runPeriodicLinkedSync() {
        if (!isFeatureOperational()) return;
        LinkApiClient client = this.apiClient;
        LuckPerms lp = this.luckPerms;
        if (client == null || lp == null) return;

        try {
            LinkedUsersResponse linked = client.fetchLinkedUuidsSync();
            if (!linked.ok()) {
                this.plugin.getLogger().warning("[DiscordSync] Periodischer Sync (GET /api/sync/linked) fehlgeschlagen: " + linked.error());
                return;
            }
            if (this.knownLinkedUuids.addAll(linked.uuids())) {
                this.saveLinkedCache();
            }
            for (UUID uuid : linked.uuids()) {
                if (!this.plugin.isEnabled() || !isFeatureOperational()) return;
                try {
                    User user = lp.getUserManager().loadUser(uuid).get(5, TimeUnit.SECONDS);
                    GroupSnapshot snap = extractGroups(user);
                    String name = resolvePlayerName(uuid, user);
                    SimpleApiResponse res = client.syncUserSync(uuid, name, snap.primaryGroup(), snap.groups());
                    if (!res.ok()) {
                        this.plugin.getLogger().warning("[DiscordSync] Offline-Sync für " + uuid + " fehlgeschlagen: " + res.error());
                    }
                } catch (Exception ex) {
                    this.plugin.getLogger().warning("[DiscordSync] Fehler beim Laden/Syncen von " + uuid + ": " + compactError(ex));
                }
                try {
                    Thread.sleep(PERIODIC_REQUEST_DELAY_MILLIS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        } catch (Exception ex) {
            this.plugin.getLogger().warning("[DiscordSync] Periodischer Hintergrund-Sync fehlgeschlagen: " + compactError(ex));
        }
    }

    private void pushUserSyncAsync(UUID uuid, String mcName, GroupSnapshot snapshot) {
        LinkApiClient client = this.apiClient;
        if (client == null || !client.isConfigured()) return;
        boolean wasKnownLinked = this.knownLinkedUuids.contains(uuid);
        client.syncUserAsync(uuid, mcName, snapshot.primaryGroup(), snapshot.groups())
                .thenAccept(res -> {
                    if (res != null && res.ok() && !Boolean.FALSE.equals(res.linked()) && (res.changed() || Boolean.TRUE.equals(res.linked()))) {
                        this.rememberLinked(uuid);
                    }
                    if (res == null || !res.ok()) {
                        this.plugin.getLogger().warning("[DiscordSync] POST /api/sync/user für " + mcName + " fehlgeschlagen: " + (res == null ? "null" : res.error()));
                    }
                    if (shouldWarnPlayer(res, wasKnownLinked)) {
                        this.warnPlayerSyncBroken(uuid, res);
                    }
                })
                .exceptionally(ex -> {
                    this.plugin.getLogger().warning("[DiscordSync] POST /api/sync/user für " + mcName + " Fehler: " + compactError(ex));
                    if (wasKnownLinked) {
                        this.warnPlayerSyncBroken(uuid, null);
                    }
                    return null;
                });
    }

    private void warnPlayerSyncBroken(UUID uuid, SimpleApiResponse res) {
        if (!this.isEnabled() || !this.config.getBoolean("warn-player-on-sync-issue", true)) {
            return;
        }
        long cooldownMs = Math.max(1L, this.config.getLong("warn-cooldown-minutes", 10L)) * 60_000L;
        long now = System.currentTimeMillis();
        Long lastWarn = this.syncWarnCooldowns.get(uuid);
        if (lastWarn != null && (now - lastWarn) < cooldownMs) {
            return;
        }
        this.syncWarnCooldowns.put(uuid, now);

        Bukkit.getScheduler().runTask(this.plugin, () -> {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !player.isOnline()) {
                return;
            }
            String rawPrefix = this.config.getString("messages.prefix",
                    "<gradient:#7dff5a:#00b34a><bold>GreenAttack</bold></gradient> <dark_gray>» <gray>");
            String line1 = this.config.getString("messages.sync-warning-line1",
                    "<yellow><bold>⚠</bold> Deine Discord-Synchronisation ist unterbrochen oder nicht mehr verbunden!");
            String detail = (res != null && res.error() != null && !res.error().isBlank() && !"not_linked".equalsIgnoreCase(res.error()))
                    ? " <dark_gray>(<gray>" + res.error() + "</gray>)" : "";
            player.sendMessage(MM.deserialize(rawPrefix).append(MM.deserialize(line1 + detail)));

            Component unlinkBtn = MM.deserialize("<red>[/unlink]</red>")
                    .clickEvent(ClickEvent.runCommand("/unlink"))
                    .hoverEvent(HoverEvent.showText(MM.deserialize("<red>Klicke zum Entkoppeln (/unlink)")));
            Component linkBtn = MM.deserialize("<green>[/link]</green>")
                    .clickEvent(ClickEvent.runCommand("/link"))
                    .hoverEvent(HoverEvent.showText(MM.deserialize("<green>Klicke zum neu Verknüpfen (/link)")));
            String line2Prefix = this.config.getString("messages.sync-warning-line2",
                    "<gray>Bitte kopple neu <dark_gray>(z. B. nach Discord-Namenswechsel)</dark_gray>: ");
            player.sendMessage(
                    MM.deserialize(rawPrefix)
                            .append(MM.deserialize(line2Prefix))
                            .append(unlinkBtn)
                            .append(MM.deserialize(" <gray>| "))
                            .append(linkBtn)
            );
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f, 0.9f);
        });
    }

    private void rememberLinked(UUID uuid) {
        if (uuid != null && this.knownLinkedUuids.add(uuid)) {
            this.saveLinkedCache();
        }
    }

    private void forgetLinked(UUID uuid) {
        if (uuid != null && this.knownLinkedUuids.remove(uuid)) {
            this.saveLinkedCache();
        }
    }

    private synchronized void loadLinkedCache() {
        this.knownLinkedUuids.clear();
        if (this.linkedCacheFile == null || !this.linkedCacheFile.isFile()) {
            return;
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(this.linkedCacheFile);
        for (String raw : yml.getStringList("linked-uuids")) {
            try {
                this.knownLinkedUuids.add(UUID.fromString(raw.trim()));
            } catch (Exception ignored) {
            }
        }
    }

    private synchronized void saveLinkedCache() {
        if (this.linkedCacheFile == null) {
            return;
        }
        YamlConfiguration yml = new YamlConfiguration();
        List<String> list = new ArrayList<>(this.knownLinkedUuids.size());
        for (UUID id : this.knownLinkedUuids) {
            list.add(id.toString());
        }
        list.sort(String::compareTo);
        yml.set("linked-uuids", list);
        try {
            File parent = this.linkedCacheFile.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            yml.save(this.linkedCacheFile);
        } catch (IOException ignored) {
        }
    }

    private String resolvePlayerName(UUID uuid, User lpUser) {
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) return online.getName();
        if (lpUser != null && lpUser.getUsername() != null && !lpUser.getUsername().isBlank()) {
            return lpUser.getUsername();
        }
        OfflinePlayer offline = Bukkit.getOfflinePlayer(uuid);
        if (offline.getName() != null && !offline.getName().isBlank()) {
            return offline.getName();
        }
        return uuid.toString();
    }

    // ------------------------------------------------------------------ Commands (/link, /verify, /unlink, /unverify, /galink)

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String cmd = command.getName().toLowerCase(Locale.ROOT);

        if ("galink".equals(cmd)) {
            return handleAdminCommand(sender, args);
        }

        if (!this.versionSupported || !this.isEnabled()) {
            sendMini(sender, "messages.api-error", "<red>Discord-Sync ist auf diesem Server deaktiviert.");
            return true;
        }

        if (!(sender instanceof Player player)) {
            sendMini(sender, "messages.player-only", "<red>Dieser Befehl kann nur von Spielern verwendet werden.");
            return true;
        }

        if ("link".equals(cmd)) {
            if (!this.hasFeaturePermission(player, PERM_LINK)) {
                sendMini(player, "messages.no-permission", "<red>Dazu hast du keine Berechtigung.");
                return true;
            }
            handleLinkCommand(player);
            return true;
        }

        if ("unlink".equals(cmd)) {
            if (!this.hasFeaturePermission(player, PERM_UNLINK)) {
                sendMini(player, "messages.no-permission", "<red>Dazu hast du keine Berechtigung.");
                return true;
            }
            handleUnlinkCommand(player);
            return true;
        }

        return true;
    }

    private void handleLinkCommand(Player player) {
        if (!isApiConfigured() || this.luckPerms == null) {
            sendMini(player, "messages.not-configured", "<red>Discord-Sync ist noch nicht konfiguriert.");
            return;
        }
        int cooldownSec = Math.max(0, this.config.getInt("code-cooldown-seconds", 60));
        UUID uuid = player.getUniqueId();
        long now = System.currentTimeMillis();
        Long last = codeCooldowns.get(uuid);
        if (cooldownSec > 0 && last != null) {
            long elapsedSec = (now - last) / 1000L;
            if (elapsedSec < cooldownSec) {
                long remaining = cooldownSec - elapsedSec;
                sendMini(player, "messages.cooldown",
                        "<red>Bitte warte noch <yellow><seconds/> Sekunden</yellow>.",
                        Placeholder.unparsed("seconds", Long.toString(remaining)));
                return;
            }
        }
        codeCooldowns.put(uuid, now);

        String mcName = player.getName();
        LinkApiClient client = this.apiClient;
        loadGroupsAsync(uuid).thenCompose(snap -> client.requestLinkCodeAsync(uuid, mcName, snap.primaryGroup(), snap.groups()))
                .whenComplete((res, ex) -> Bukkit.getScheduler().runTask(this.plugin, () -> {
                    if (!player.isOnline()) return;
                    if (ex != null || res == null) {
                        codeCooldowns.remove(uuid);
                        this.plugin.getLogger().warning("[DiscordSync] POST /api/link/code Fehler für " + mcName + ": " + compactError(ex));
                        sendMini(player, "messages.api-error", "<red>Die Sync-API ist aktuell nicht erreichbar.");
                        return;
                    }
                    if (!res.ok()) {
                        if ("already_linked".equalsIgnoreCase(res.error())) {
                            this.rememberLinked(uuid);
                            sendMini(player, "messages.already-linked", "<red>Dein Account ist bereits verknüpft.");
                        } else {
                            codeCooldowns.remove(uuid);
                            this.plugin.getLogger().warning("[DiscordSync] POST /api/link/code abgelehnt (" + res.statusCode() + "): " + res.error());
                            sendMini(player, "messages.api-error", "<red>Die Sync-API ist aktuell nicht erreichbar.");
                        }
                        return;
                    }
                    this.rememberLinked(uuid);
                    this.syncWarnCooldowns.remove(uuid);
                    int minutes = Math.max(1, (int) Math.round(res.expiresInSeconds() / 60.0));
                    String code = res.code();
                    Component msg = buildCodeCreatedComponent(code, minutes);
                    player.sendMessage(msg);
                }));
    }

    private void handleUnlinkCommand(Player player) {
        if (!isApiConfigured()) {
            sendMini(player, "messages.not-configured", "<red>Discord-Sync ist noch nicht konfiguriert.");
            return;
        }
        UUID uuid = player.getUniqueId();
        String mcName = player.getName();
        this.apiClient.requestUnlinkAsync(uuid).whenComplete((res, ex) -> Bukkit.getScheduler().runTask(this.plugin, () -> {
            if (!player.isOnline()) return;
            if (ex != null || res == null) {
                this.plugin.getLogger().warning("[DiscordSync] POST /api/link/unlink Fehler für " + mcName + ": " + compactError(ex));
                sendMini(player, "messages.api-error", "<red>Die Sync-API ist aktuell nicht erreichbar.");
                return;
            }
            if (!res.ok()) {
                if ("not_linked".equalsIgnoreCase(res.error())) {
                    this.forgetLinked(uuid);
                    sendMini(player, "messages.not-linked", "<red>Dein Account ist aktuell nicht verknüpft.");
                } else {
                    this.plugin.getLogger().warning("[DiscordSync] POST /api/link/unlink abgelehnt (" + res.statusCode() + "): " + res.error());
                    sendMini(player, "messages.api-error", "<red>Die Sync-API ist aktuell nicht erreichbar.");
                }
                return;
            }
            codeCooldowns.remove(uuid);
            this.syncWarnCooldowns.remove(uuid);
            this.forgetLinked(uuid);
            sendMini(player, "messages.unlinked", "<green>Deine Discord-Verknüpfung wurde aufgehoben.");
        }));
    }

    private boolean handleAdminCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission(PERM_ADMIN) && !sender.hasPermission(PERM_ADMIN_ALT)) {
            sendMini(sender, "messages.no-permission", "<red>Dazu hast du keine Berechtigung.");
            return true;
        }
        if (args.length == 0) {
            sendMiniRaw(sender, "<gray>Verwendung: <yellow>/galink <reload|sync [Spieler|all]|status>");
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("reload".equals(sub)) {
            reloadFeature();
            sendMini(sender, "messages.reloaded", "<green>DiscordSync-Konfiguration und Sync-Task wurden neu geladen.");
            return true;
        }
        if ("status".equals(sub)) {
            LinkApiClient client = this.apiClient;
            String url = client != null ? client.baseUrl() : "-";
            boolean primary = this.config.getBoolean("primary-sync-node", true);
            String serverName = this.config.getString("server-name", "smp");
            sendMiniRaw(sender, "<gray>Version: <white>" + this.detectedMcVersion
                    + " " + (this.versionSupported ? "<green>(OK)" : "<red>(NICHT UNTERSTÜTZT)")
                    + " <dark_gray>| <gray>LuckPerms: " + (this.luckPerms != null ? "<green>OK" : "<red>FEHLT")
                    + " <dark_gray>| <gray>API: " + (isApiConfigured() ? "<green>" + url : "<red>nicht konfiguriert")
                    + " <dark_gray>| <gray>Node: <yellow>" + serverName + " <dark_gray>(<white>primary=" + primary + "<dark_gray>)");
            return true;
        }
        if ("sync".equals(sub)) {
            if (!isFeatureOperational()) {
                sendMini(sender, "messages.not-configured", "<red>Discord-Sync ist nicht aktiv/konfiguriert.");
                return true;
            }
            if (args.length < 2 || "all".equalsIgnoreCase(args[1])) {
                Collection<? extends Player> online = Bukkit.getOnlinePlayers();
                for (Player p : online) {
                    loadGroupsAsync(p.getUniqueId()).thenAccept(snap -> pushUserSyncAsync(p.getUniqueId(), p.getName(), snap));
                }
                sendMiniRaw(sender, "<green>Sofort-Sync für <yellow>" + online.size() + " Online-Spieler</yellow> gestartet.");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target != null) {
                loadGroupsAsync(target.getUniqueId()).thenAccept(snap -> pushUserSyncAsync(target.getUniqueId(), target.getName(), snap));
                sendMiniRaw(sender, "<green>Sofort-Sync für <yellow>" + target.getName() + "</yellow> gestartet.");
                return true;
            }
            OfflinePlayer offline = Bukkit.getOfflinePlayer(args[1]);
            UUID uuid = offline.getUniqueId();
            String name = offline.getName() != null ? offline.getName() : args[1];
            loadGroupsAsync(uuid).thenAccept(snap -> pushUserSyncAsync(uuid, name, snap));
            sendMiniRaw(sender, "<green>Offline-Sync für <yellow>" + name + "</yellow> gestartet.");
            return true;
        }
        sendMiniRaw(sender, "<gray>Verwendung: <yellow>/galink <reload|sync [Spieler|all]|status>");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!"galink".equalsIgnoreCase(command.getName())) {
            return Collections.emptyList();
        }
        if (!sender.hasPermission(PERM_ADMIN) && !sender.hasPermission(PERM_ADMIN_ALT)) {
            return Collections.emptyList();
        }
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(List.of("reload", "sync", "status"));
            subs.removeIf(s -> !s.startsWith(args[0].toLowerCase(Locale.ROOT)));
            return subs;
        }
        if (args.length == 2 && "sync".equalsIgnoreCase(args[0])) {
            List<String> out = new ArrayList<>();
            if ("all".startsWith(args[1].toLowerCase(Locale.ROOT))) out.add("all");
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))) {
                    out.add(p.getName());
                }
            }
            return out;
        }
        return Collections.emptyList();
    }

    // ------------------------------------------------------------------ MiniMessage Formatting

    private Component buildCodeCreatedComponent(String code, int minutes) {
        String rawPrefix = this.config.getString("messages.prefix",
                "<gradient:#7dff5a:#00b34a><bold>GreenAttack</bold></gradient> <dark_gray>» <gray>");
        String template = this.config.getString("messages.code-created",
                "<green>Dein Verifizierungs-Code: <yellow><bold><code/></bold></yellow> <gray>(klicke zum Kopieren)<newline><gray>Gib auf Discord <aqua>/verify <code/></aqua> ein. Gültig für <yellow><minutes/> Minuten</yellow>.");
        String hoverTemplate = this.config.getString("messages.code-hover",
                "<yellow>Klicken, um <white><code/></white> zu kopieren");
        TagResolver resolvers = TagResolver.resolver(
                Placeholder.unparsed("code", code),
                Placeholder.unparsed("minutes", Integer.toString(minutes))
        );
        Component hover = MM.deserialize(hoverTemplate, resolvers);
        Component body = MM.deserialize(template, resolvers)
                .clickEvent(ClickEvent.copyToClipboard(code))
                .hoverEvent(HoverEvent.showText(hover));
        return MM.deserialize(rawPrefix).append(body);
    }

    private void sendMini(CommandSender sender, String path, String fallback, TagResolver... resolvers) {
        String rawPrefix = this.config.getString("messages.prefix",
                "<gradient:#7dff5a:#00b34a><bold>GreenAttack</bold></gradient> <dark_gray>» <gray>");
        String template = this.config.getString(path, fallback);
        TagResolver combined = resolvers.length == 0 ? TagResolver.empty() : TagResolver.resolver(resolvers);
        sender.sendMessage(MM.deserialize(rawPrefix).append(MM.deserialize(template, combined)));
    }

    private void sendMiniRaw(CommandSender sender, String miniBody) {
        String rawPrefix = this.config.getString("messages.prefix",
                "<gradient:#7dff5a:#00b34a><bold>GreenAttack</bold></gradient> <dark_gray>» <gray>");
        sender.sendMessage(MM.deserialize(rawPrefix).append(MM.deserialize(miniBody)));
    }

    private static String compactError(Throwable ex) {
        if (ex == null) return "Unbekannter Fehler";
        Throwable root = ex.getCause() != null ? ex.getCause() : ex;
        String msg = root.getMessage();
        return (msg == null || msg.isBlank()) ? root.getClass().getSimpleName() : msg;
    }

    // ------------------------------------------------------------------ Async HTTP API Client (Java 21 HttpClient + Gson)

    public static final class LinkApiClient {
        private final String baseUrl;
        private final String apiSecret;
        private final String userAgent;
        private final Duration timeout;
        private final Duration backgroundTimeout;
        private volatile HttpClient httpClient;

        public LinkApiClient(String baseUrl, String apiSecret, String serverName, String version, int timeoutSeconds, ExecutorService executor) {
            this.baseUrl = normalizeBaseUrl(baseUrl);
            this.apiSecret = apiSecret == null ? "" : apiSecret.trim();
            String safeServer = (serverName == null || serverName.isBlank()) ? "server" : serverName.trim();
            String safeVersion = (version == null || version.isBlank()) ? "5.6" : version.trim();
            this.userAgent = "GreenAttackLink/" + safeVersion + " (" + safeServer + ")";
            int clampedSec = Math.max(1, timeoutSeconds);
            this.timeout = Duration.ofSeconds(clampedSec);
            this.backgroundTimeout = Duration.ofSeconds(Math.max(10, clampedSec));
            this.httpClient = buildFreshHttpClient(this.timeout);
        }

        private static HttpClient buildFreshHttpClient(Duration connectTimeout) {
            // HTTP/1.1 vermeidet h2c-Upgrade-Stalls gegen Python/Flask-Server; kein eigener kleiner Executor gegen Deadlocks/Starvation.
            return HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(connectTimeout)
                    .build();
        }

        private HttpResponse<String> sendWithRetry(HttpRequest request) throws Exception {
            Exception lastException = null;
            for (int attempt = 1; attempt <= 2; attempt++) {
                try {
                    return this.httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                } catch (java.io.IOException ex) {
                    lastException = ex;
                    if (attempt < 2) {
                        // Frischen HTTP/1.1-Client anlegen, um tote Keep-Alive-Sockets nach 15 Min. Idle sofort zu verwerfen
                        this.httpClient = buildFreshHttpClient(this.backgroundTimeout);
                        try {
                            Thread.sleep(400L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw ex;
                        }
                    }
                }
            }
            throw lastException;
        }

        public String baseUrl() {
            return this.baseUrl;
        }

        public String userAgent() {
            return this.userAgent;
        }

        public boolean isConfigured() {
            return !this.baseUrl.isEmpty()
                    && (this.baseUrl.startsWith("http://") || this.baseUrl.startsWith("https://"))
                    && !this.apiSecret.isEmpty()
                    && !"CHANGE_ME_SECRET".equals(this.apiSecret);
        }

        public CompletableFuture<LinkCodeResponse> requestLinkCodeAsync(UUID uuid, String mcName, String primaryGroup, List<String> groups) {
            JsonObject payload = buildUserPayload(uuid, mcName, primaryGroup, groups);
            return sendPostAsync("/api/link/code", payload).thenApply(LinkApiClient::parseLinkCodeResponse);
        }

        public CompletableFuture<SimpleApiResponse> requestUnlinkAsync(UUID uuid) {
            JsonObject payload = new JsonObject();
            payload.addProperty("uuid", uuid.toString());
            return sendPostAsync("/api/link/unlink", payload).thenApply(LinkApiClient::parseSimpleResponse);
        }

        public CompletableFuture<SimpleApiResponse> syncUserAsync(UUID uuid, String mcName, String primaryGroup, List<String> groups) {
            JsonObject payload = buildUserPayload(uuid, mcName, primaryGroup, groups);
            return sendPostAsync("/api/sync/user", payload).thenApply(LinkApiClient::parseSimpleResponse);
        }

        public SimpleApiResponse syncUserSync(UUID uuid, String mcName, String primaryGroup, List<String> groups) throws Exception {
            JsonObject payload = buildUserPayload(uuid, mcName, primaryGroup, groups);
            HttpResponse<String> response = sendWithRetry(buildPostRequest("/api/sync/user", payload, this.backgroundTimeout));
            return parseSimpleResponse(response);
        }

        public LinkedUsersResponse fetchLinkedUuidsSync() throws Exception {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(this.baseUrl + "/api/sync/linked"))
                    .timeout(this.backgroundTimeout)
                    .header("Authorization", "Bearer " + this.apiSecret)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", this.userAgent)
                    .GET()
                    .build();
            HttpResponse<String> response = sendWithRetry(request);
            return parseLinkedUsersResponse(response);
        }

        private CompletableFuture<HttpResponse<String>> sendPostAsync(String path, JsonObject body) {
            HttpRequest request = buildPostRequest(path, body, this.timeout);
            return this.httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        }

        private HttpRequest buildPostRequest(String path, JsonObject body, Duration requestTimeout) {
            return HttpRequest.newBuilder()
                    .uri(URI.create(this.baseUrl + path))
                    .timeout(requestTimeout)
                    .header("Authorization", "Bearer " + this.apiSecret)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", this.userAgent)
                    .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)))
                    .build();
        }

        public static JsonObject buildUserPayload(UUID uuid, String mcName, String primaryGroup, List<String> groups) {
            GroupSnapshot normalized = normalizeGroups(primaryGroup, groups);
            JsonObject obj = new JsonObject();
            obj.addProperty("uuid", Objects.requireNonNull(uuid).toString());
            obj.addProperty("mc_name", mcName == null ? "" : mcName);
            obj.addProperty("primary_group", normalized.primaryGroup());
            JsonArray arr = new JsonArray();
            for (String g : normalized.groups()) arr.add(g);
            obj.add("groups", arr);
            return obj;
        }

        private static LinkCodeResponse parseLinkCodeResponse(HttpResponse<String> response) {
            int status = response.statusCode();
            JsonObject json = parseJsonObject(response.body());
            if (json == null) {
                return new LinkCodeResponse(false, "", 0, "invalid_json", status);
            }
            boolean ok = readBoolean(json, "ok", false);
            String code = readString(json, "code", "");
            int expiresIn = readInt(json, "expires_in", 300);
            String error = readString(json, "error", ok ? "" : "http_" + status);
            return new LinkCodeResponse(ok && !code.isEmpty(), code, expiresIn, error, status);
        }

        private static SimpleApiResponse parseSimpleResponse(HttpResponse<String> response) {
            int status = response.statusCode();
            JsonObject json = parseJsonObject(response.body());
            if (json == null) {
                return new SimpleApiResponse(false, false, "invalid_json", status);
            }
            boolean ok = readBoolean(json, "ok", false);
            boolean changed = readBoolean(json, "changed", false);
            String error = readString(json, "error", ok ? "" : "http_" + status);
            Boolean linked = json.has("linked") && json.get("linked").isJsonPrimitive()
                    ? readBoolean(json, "linked", true) : null;
            boolean relinkRequired = readBoolean(json, "relink_required", false);
            String reason = readString(json, "reason", readString(json, "warning", ""));
            return new SimpleApiResponse(ok, changed, error, status, linked, relinkRequired, reason);
        }

        private static LinkedUsersResponse parseLinkedUsersResponse(HttpResponse<String> response) {
            int status = response.statusCode();
            JsonObject json = parseJsonObject(response.body());
            if (json == null) {
                return new LinkedUsersResponse(false, List.of(), "invalid_json", status);
            }
            boolean ok = readBoolean(json, "ok", false);
            String error = readString(json, "error", ok ? "" : "http_" + status);
            List<UUID> uuids = new ArrayList<>();
            if (ok && json.has("uuids") && json.get("uuids").isJsonArray()) {
                for (JsonElement el : json.getAsJsonArray("uuids")) {
                    if (el != null && el.isJsonPrimitive()) {
                        try {
                            uuids.add(UUID.fromString(el.getAsString().trim()));
                        } catch (IllegalArgumentException ignored) {}
                    }
                }
            }
            return new LinkedUsersResponse(ok, uuids, error, status);
        }

        private static boolean readBoolean(JsonObject json, String key, boolean fallback) {
            if (!json.has(key)) return fallback;
            JsonElement el = json.get(key);
            if (el == null || !el.isJsonPrimitive()) return fallback;
            try {
                return el.getAsBoolean();
            } catch (Exception ignored) {
                return fallback;
            }
        }

        private static int readInt(JsonObject json, String key, int fallback) {
            if (!json.has(key)) return fallback;
            JsonElement el = json.get(key);
            if (el == null || !el.isJsonPrimitive()) return fallback;
            try {
                return el.getAsInt();
            } catch (Exception ignored) {
                return fallback;
            }
        }

        private static String readString(JsonObject json, String key, String fallback) {
            if (!json.has(key)) return fallback;
            JsonElement el = json.get(key);
            if (el == null || !el.isJsonPrimitive()) return fallback;
            try {
                return el.getAsString();
            } catch (Exception ignored) {
                return fallback;
            }
        }

        private static JsonObject parseJsonObject(String raw) {
            if (raw == null || raw.isBlank()) return null;
            try {
                JsonElement el = JsonParser.parseString(raw);
                return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
            } catch (Exception ignored) {
                return null;
            }
        }
    }
}
