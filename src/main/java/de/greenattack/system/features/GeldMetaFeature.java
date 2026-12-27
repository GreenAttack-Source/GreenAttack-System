package de.greenattack.system.features;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

/**
 * Zeitlich begrenztes Geld-Meta-System für /markt und /sell mit konfigurierbarer Rotation,
 * Arbitrage-Schutz, Multi-Server-DB-Sync (inkl. Proxy-Sofort-Ping) und Discord-Webhook-Embed.
 */
public final class GeldMetaFeature extends FeatureModule implements CommandExecutor, TabCompleter, PluginMessageListener {

    public static final String DEFAULT_USE_PERMISSION = "system.geldmeta.use";
    public static final String DEFAULT_ADMIN_PERMISSION = "system.geldmeta.admin";
    public static final String PROXY_SUBCHANNEL = "GreenAttackGeldMeta";

    private static final Gson GSON = new Gson();
    private static final Random RANDOM = new Random();

    private final File stateFile;
    private final ExecutorService webhookExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "GreenAttack-GeldMeta-Discord");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService dbExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "GreenAttack-GeldMeta-DB");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean dbSyncInProgress = new AtomicBoolean(false);
    private final AtomicBoolean dbSyncQueued = new AtomicBoolean(false);

    private volatile String serverId = "";
    private volatile ActiveMeta activeMeta;
    private volatile long cooldownUntilMillis;
    private volatile boolean paused;
    private volatile String discordMessageId = "";
    private final List<Material> recentHistory = Collections.synchronizedList(new ArrayList<>());
    private volatile BukkitTask rotationTask;
    private volatile BukkitTask dbPollTask;

    private volatile MetaSyncStore dbStore;
    private volatile DbSettings currentDbSettings;
    private volatile boolean dbEnabled;
    private volatile boolean dbConnected;
    private volatile String dbLastError = "";
    private volatile String dbLastUpdatedBy = "";
    private volatile long dbClockOffsetMillis;
    private volatile long appliedDbVersion = -1L;
    private volatile boolean initialDbLoaded;
    private volatile boolean webhookOwner;
    private volatile boolean webhookBlockedByConflict;
    private volatile String webhookConflictOwner = "";
    private volatile String lastLoggedConflictOwner = "";

    public enum ArbitrageProtection {
        BLOCK_BUY,
        SCALE_BUY,
        CAP_BELOW_BUY;

        public static ArbitrageProtection parse(String raw) {
            if (raw == null) return BLOCK_BUY;
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "scale-buy", "scale_buy", "scale" -> SCALE_BUY;
                case "cap-below-buy", "cap_below_buy", "cap" -> CAP_BELOW_BUY;
                default -> BLOCK_BUY;
            };
        }
    }

    public record PoolEntry(Material material, double fixedMultiplier, int weight, String displayName) {}

    public record ActiveMeta(
            Material material,
            String displayName,
            double multiplier,
            long startedAtMillis,
            long endsAtMillis
    ) {
        public boolean isActiveAt(long nowMillis) {
            return this.material != null && this.multiplier > 1.0 && nowMillis < this.endsAtMillis;
        }

        public long remainingSeconds(long nowMillis) {
            return Math.max(0L, (this.endsAtMillis - nowMillis + 999L) / 1000L);
        }

        public long endsAtEpochSeconds() {
            return Math.max(0L, this.endsAtMillis / 1000L);
        }

        public long bonusPercent() {
            return Math.max(0L, Math.round((this.multiplier - 1.0) * 100.0));
        }

        public String formattedMultiplier() {
            return formatMultiplierValue(this.multiplier);
        }
    }

    public record WebhookResult(boolean ok, String messageId, int statusCode, String error) {}

    public record SyncedState(
            long version,
            ActiveMeta activeMeta,
            long cooldownUntilMillis,
            boolean paused,
            List<Material> recent,
            String discordMessageId,
            String updatedBy,
            long dbNowMillis
    ) {
        public SyncedState(
                long version,
                ActiveMeta activeMeta,
                long cooldownUntilMillis,
                boolean paused,
                List<Material> recent,
                String discordMessageId,
                String updatedBy
        ) {
            this(version, activeMeta, cooldownUntilMillis, paused, recent, discordMessageId, updatedBy, 0L);
        }
    }

    public record WebhookLockDecision(
            boolean granted,
            String ownerServerId,
            String ownerLabel,
            long lastSentVersion
    ) {}

    public record DbSettings(
            boolean enabled,
            boolean mariadb,
            String jdbcUrl,
            String user,
            String password,
            String tablePrefix,
            String driverClass,
            String displayTarget,
            int pollIntervalSeconds,
            long leaseTtlMillis
    ) {}

    public interface MetaSyncStore {
        SyncedState loadState() throws SQLException;
        boolean tryCompareAndSetState(long expectedVersion, SyncedState nextState) throws SQLException;
        long forceSetState(SyncedState nextState) throws SQLException;
        void updateDiscordMessageId(String messageId) throws SQLException;
        WebhookLockDecision tryAcquireOrRenewWebhookLock(String serverId, String serverLabel, String webhookHash, long nowMillis, long leaseTtlMillis) throws SQLException;
        void releaseWebhookLock(String serverId) throws SQLException;
        boolean tryClaimWebhookDelivery(String serverId, long version) throws SQLException;
    }

    public GeldMetaFeature(GreenAttackSystemPlugin plugin) {
        super(plugin, "geldmeta");
        this.stateFile = this.featureFile("state.yml");
        if (ConfigDefaults.merge(plugin, this.config, "features/geldmeta/config.yml")) {
            this.save();
        }
        this.loadState();
        this.ensureServerId();
        this.configureDatabase();
        this.plugin.getServer().getMessenger().registerIncomingPluginChannel(this.plugin, "BungeeCord", this);
        this.startScheduler();
    }

    public void reloadFeature() {
        this.reload();
        if (ConfigDefaults.merge(this.plugin, this.config, "features/geldmeta/config.yml")) {
            this.save();
        }
        this.stopScheduler();
        MetaSyncStore previousStore = this.dbStore;
        boolean wantsDb = this.isEnabled() && this.config.getBoolean("database.enabled", false);
        boolean wantsWebhook = this.isEnabled() && this.wantsLocalWebhook();
        if (previousStore != null && (!wantsDb || !wantsWebhook)) {
            this.dbExecutor.submit(() -> {
                try {
                    previousStore.releaseWebhookLock(this.serverId);
                } catch (Exception ignored) {}
            });
        }
        this.configureDatabase();
        if (this.isEnabled()) {
            this.startScheduler();
        }
    }

    public void shutdownFeature() {
        this.stopScheduler();
        try {
            this.plugin.getServer().getMessenger().unregisterIncomingPluginChannel(this.plugin, "BungeeCord", this);
        } catch (Throwable ignored) {}
        MetaSyncStore currentStore = this.dbStore;
        if (currentStore != null) {
            try {
                this.dbExecutor.submit(() -> {
                    try {
                        currentStore.releaseWebhookLock(this.serverId);
                    } catch (Exception ignored) {}
                }).get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {}
        }
        this.saveState();
        this.dbExecutor.shutdown();
        this.webhookExecutor.shutdown();
        try {
            this.dbExecutor.awaitTermination(2, TimeUnit.SECONDS);
            this.webhookExecutor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private void ensureServerId() {
        if (this.serverId == null || this.serverId.isBlank()) {
            this.serverId = UUID.randomUUID().toString();
            this.saveState();
        }
    }

    private String resolveServerLabel() {
        String configured = this.config.getString("database.server-name", "").trim();
        if (!configured.isEmpty()) {
            return configured.length() > 60 ? configured.substring(0, 60) : configured;
        }
        String id = this.serverId == null ? "server" : this.serverId;
        return "server-" + (id.length() > 8 ? id.substring(0, 8) : id);
    }

    private boolean wantsLocalWebhook() {
        if (!this.config.getBoolean("discord.enabled", false)) return false;
        String url = this.config.getString("discord.webhook-url", "").trim();
        return url.startsWith("http://") || url.startsWith("https://");
    }

    private void configureDatabase() {
        DbSettings settings = parseDbSettings(this.config);
        this.currentDbSettings = settings;
        this.dbEnabled = settings.enabled();
        this.dbConnected = false;
        this.dbLastError = "";
        this.dbLastUpdatedBy = "";
        this.dbClockOffsetMillis = 0L;
        this.initialDbLoaded = false;
        this.appliedDbVersion = -1L;
        this.webhookOwner = false;
        this.webhookBlockedByConflict = false;
        this.webhookConflictOwner = "";
        this.lastLoggedConflictOwner = "";

        if (!settings.enabled()) {
            this.dbStore = null;
            return;
        }
        if (settings.jdbcUrl().isEmpty()) {
            this.dbStore = null;
            this.dbLastError = "Ungültige Datenbank-Einstellungen (host/name oder jdbc-url fehlt).";
            this.plugin.getLogger().warning("[GeldMeta] " + this.dbLastError);
            return;
        }
        this.dbStore = new JdbcMetaSyncStore(settings);
        this.plugin.getLogger().info("[GeldMeta] Datenbank-Sync aktiviert (" + settings.displayTarget()
                + ", Tabelle: " + settings.tablePrefix() + "geldmeta_state"
                + ", Server-Label: " + this.resolveServerLabel() + ", Intervall: " + settings.pollIntervalSeconds() + "s).");
    }

    private long currentSyncedNowMillis() {
        long local = System.currentTimeMillis();
        return (this.dbEnabled && this.dbConnected) ? (local + this.dbClockOffsetMillis) : local;
    }

    private void startScheduler() {
        this.stopScheduler();
        if (!this.isEnabled()) return;
        if (this.dbEnabled && this.dbStore != null) {
            int pollSec = Math.max(1, Math.min(300, this.config.getInt("database.poll-interval-seconds", 1)));
            long periodTicks = pollSec * 20L;
            this.dbPollTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this::triggerDatabaseSyncTick, 20L, periodTicks);
        } else {
            // Lokaler Modus ohne DB: verzögerter Start (40 Ticks), damit MarketFeature & Economy vollständig bereit sind
            this.rotationTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this::tickRotationLocal, 40L, 20L);
        }
    }

    private void stopScheduler() {
        if (this.rotationTask != null) {
            this.rotationTask.cancel();
            this.rotationTask = null;
        }
        if (this.dbPollTask != null) {
            this.dbPollTask.cancel();
            this.dbPollTask = null;
        }
    }

    private void tickRotationLocal() {
        if (!this.isEnabled()) return;
        long now = System.currentTimeMillis();
        ActiveMeta current = this.activeMeta;
        if (current != null && current.isActiveAt(now)) {
            return;
        }
        if (current != null && !current.isActiveAt(now)) {
            int cooldownMin = Math.max(0, this.config.getInt("rotation.cooldown-minutes", 0));
            long cdEnd = computeCooldownEndMillis(current.endsAtMillis(), cooldownMin);
            this.activeMeta = null;
            if (isInCooldown(cdEnd, now)) {
                this.cooldownUntilMillis = cdEnd;
                this.saveState();
                this.broadcastMetaEnded(current, cdEnd);
                this.sendDiscordStoppedAsync(cdEnd);
                return;
            }
            this.cooldownUntilMillis = 0L;
            this.saveState();
        }
        if (isInCooldown(this.cooldownUntilMillis, now)) {
            return;
        }
        if (this.cooldownUntilMillis > 0L) {
            this.cooldownUntilMillis = 0L;
            this.saveState();
        }
        if (this.paused || !this.config.getBoolean("rotation.auto-rotate", true)) {
            return;
        }
        this.rotateRandomMeta(true);
    }

    private void triggerDatabaseSyncTick() {
        if (!this.isEnabled() || !this.dbEnabled) return;
        MetaSyncStore store = this.dbStore;
        if (store == null) return;
        if (!this.dbSyncInProgress.compareAndSet(false, true)) {
            // Merken, damit ein eingehender Proxy-Ping während eines laufenden Polls niemals verloren geht
            this.dbSyncQueued.set(true);
            return;
        }
        this.dbSyncQueued.set(false);

        // Pool-Kandidaten vorab auf dem Main-Thread sammeln, damit der DB-Thread niemals Bukkit-APIs blockiert
        final List<PoolEntry> poolSnapshot = this.buildPool();
        final boolean autoRotate = this.config.getBoolean("rotation.auto-rotate", true);
        final int durationMinutes = Math.max(1, this.config.getInt("rotation.duration-minutes", 60));
        final int cooldownMinutes = Math.max(0, this.config.getInt("rotation.cooldown-minutes", 0));
        final int avoidRepeat = Math.max(0, this.config.getInt("rotation.avoid-repeat-last", 3));
        final double minMult = this.config.getDouble("bonus.min-multiplier", 1.5);
        final double maxMult = this.config.getDouble("bonus.max-multiplier", 2.5);
        final double stepMult = this.config.getDouble("bonus.step", 0.25);
        final boolean wantsWebhook = this.wantsLocalWebhook();
        final String webhookHash = wantsWebhook ? sha256Hex(DiscordWebhookClient.normalizeWebhookUrl(this.config.getString("discord.webhook-url", ""))) : "";
        final String label = this.resolveServerLabel();
        final long leaseTtlMs = parseDbSettings(this.config).leaseTtlMillis();

        this.dbExecutor.submit(() -> {
            try {
                this.runDatabaseSyncCycle(
                        store, poolSnapshot, autoRotate, durationMinutes, cooldownMinutes, avoidRepeat,
                        minMult, maxMult, stepMult, wantsWebhook, webhookHash, label, leaseTtlMs
                );
            } finally {
                this.dbSyncInProgress.set(false);
                if (this.dbSyncQueued.compareAndSet(true, false) && this.plugin.isEnabled()) {
                    Bukkit.getScheduler().runTask(this.plugin, this::triggerDatabaseSyncTick);
                }
            }
        });
    }

    private void runDatabaseSyncCycle(
            MetaSyncStore store,
            List<PoolEntry> poolSnapshot,
            boolean autoRotate,
            int durationMinutes,
            int cooldownMinutes,
            int avoidRepeat,
            double minMult,
            double maxMult,
            double stepMult,
            boolean wantsWebhook,
            String webhookHash,
            String label,
            long leaseTtlMs
    ) {
        try {
            // 1. Gemeinsamen Meta-Zustand + zentrale DB-Uhrzeit laden
            SyncedState remote = store.loadState();
            this.dbConnected = true;
            this.dbLastError = "";
            this.dbLastUpdatedBy = remote.updatedBy() == null ? "" : remote.updatedBy();
            long localNow = System.currentTimeMillis();
            if (remote.dbNowMillis() > 0L) {
                this.dbClockOffsetMillis = remote.dbNowMillis() - localNow;
            }
            long now = remote.dbNowMillis() > 0L ? remote.dbNowMillis() : localNow;

            // 2. Webhook-Single-Owner-Lock prüfen / aktualisieren / freigeben (mit zentraler DB-Zeit)
            WebhookLockDecision lockDecision = null;
            if (wantsWebhook) {
                lockDecision = store.tryAcquireOrRenewWebhookLock(this.serverId, label, webhookHash, now, leaseTtlMs);
                if (lockDecision.granted()) {
                    this.webhookOwner = true;
                    this.webhookBlockedByConflict = false;
                    this.webhookConflictOwner = "";
                    this.lastLoggedConflictOwner = "";
                } else {
                    this.webhookOwner = false;
                    this.webhookBlockedByConflict = true;
                    this.webhookConflictOwner = lockDecision.ownerLabel();
                    if (!this.webhookConflictOwner.equals(this.lastLoggedConflictOwner)) {
                        this.lastLoggedConflictOwner = this.webhookConflictOwner;
                        this.plugin.getLogger().warning("[GeldMeta] Discord-Webhook BLOCKIERT! Auf Server '"
                                + this.webhookConflictOwner + "' ist bereits ein Geld-Meta-Webhook aktiv (discord.enabled: true). "
                                + "Bitte setze 'discord.enabled: false' auf einem der Server — pro Datenbank darf nur EIN Server den Webhook nutzen.");
                    }
                }
            } else {
                store.releaseWebhookLock(this.serverId);
                this.webhookOwner = false;
                this.webhookBlockedByConflict = false;
                this.webhookConflictOwner = "";
                this.lastLoggedConflictOwner = "";
            }

            boolean wasInitial = !this.initialDbLoaded;
            boolean stateDiffers = !Objects.equals(remote.activeMeta(), this.activeMeta)
                    || remote.paused() != this.paused
                    || remote.cooldownUntilMillis() != this.cooldownUntilMillis;
            boolean remoteChanged = remote.version() != this.appliedDbVersion || stateDiffers;
            if (remoteChanged || wasInitial) {
                this.applyRemoteStateLocally(remote, !wasInitial && remote.version() != this.appliedDbVersion, now);
            }

            // 3. Abgelaufene Meta -> ggf. atomar in Cooldown wechseln ODER nächste Meta ziehen
            ActiveMeta remoteActive = remote.activeMeta();
            boolean activeRunning = remoteActive != null && remoteActive.isActiveAt(now);
            if (!activeRunning && !remote.paused()) {
                if (remoteActive != null && !remoteActive.isActiveAt(now)) {
                    long cdEnd = computeCooldownEndMillis(remoteActive.endsAtMillis(), cooldownMinutes);
                    if (isInCooldown(cdEnd, now)) {
                        SyncedState cdCandidate = new SyncedState(
                                remote.version() + 1L, null, cdEnd, false, remote.recent(), remote.discordMessageId(), label, now
                        );
                        if (store.tryCompareAndSetState(remote.version(), cdCandidate)) {
                            remote = cdCandidate;
                            final ActiveMeta endedMeta = remoteActive;
                            this.applyRemoteStateLocally(remote, false, now);
                            this.sendProxySyncPingFromAsync(remote.version());
                            if (this.plugin.isEnabled()) {
                                Bukkit.getScheduler().runTask(this.plugin, () -> this.broadcastMetaEnded(endedMeta, cdEnd));
                            }
                        } else {
                            remote = store.loadState();
                            this.applyRemoteStateLocally(remote, true, remote.dbNowMillis() > 0L ? remote.dbNowMillis() : now);
                        }
                    }
                }

                // Nur rotieren, wenn kein Cooldown aktiv ist
                boolean inCooldownNow = isInCooldown(remote.cooldownUntilMillis(), now);
                ActiveMeta afterCdCheck = remote.activeMeta();
                boolean stillExpired = afterCdCheck == null || !afterCdCheck.isActiveAt(now);
                if (stillExpired && !inCooldownNow && autoRotate && !poolSnapshot.isEmpty()) {
                    PoolEntry chosen = pickNextCandidate(poolSnapshot, remote.recent(), avoidRepeat, RANDOM);
                    if (chosen != null) {
                        double mult = chosen.fixedMultiplier() > 1.0
                                ? chosen.fixedMultiplier()
                                : pickMultiplier(minMult, maxMult, stepMult, RANDOM);
                        long endsAt = now + durationMinutes * 60_000L;
                        ActiveMeta nextMeta = new ActiveMeta(chosen.material(), chosen.displayName(), mult, now, endsAt);
                        List<Material> updatedRecent = appendRecentCopy(remote.recent(), chosen.material(), Math.max(10, avoidRepeat + 2));
                        SyncedState candidate = new SyncedState(remote.version() + 1L, nextMeta, 0L, false, updatedRecent, remote.discordMessageId(), label, now);
                        if (store.tryCompareAndSetState(remote.version(), candidate)) {
                            remote = candidate;
                            this.applyRemoteStateLocally(remote, true, now);
                            this.sendProxySyncPingFromAsync(remote.version());
                        } else {
                            remote = store.loadState();
                            this.applyRemoteStateLocally(remote, true, remote.dbNowMillis() > 0L ? remote.dbNowMillis() : now);
                        }
                    }
                }
            }

            // 4. Falls DIESER Server der einzige aktive Webhook-Owner ist, noch nicht gesendete Version genau einmal senden
            if (this.webhookOwner && !this.webhookBlockedByConflict && remote.version() > 0) {
                long lastSent = lockDecision != null ? lockDecision.lastSentVersion() : 0L;
                if (remote.version() > lastSent && store.tryClaimWebhookDelivery(this.serverId, remote.version())) {
                    final SyncedState toNotify = remote;
                    final long notifyNow = now;
                    if (this.plugin.isEnabled()) {
                        Bukkit.getScheduler().runTask(this.plugin, () -> {
                            if (toNotify.paused() || toNotify.activeMeta() == null || !toNotify.activeMeta().isActiveAt(notifyNow)) {
                                this.sendDiscordStoppedAsync(toNotify.cooldownUntilMillis());
                            } else {
                                this.sendDiscordMetaAsync(toNotify.activeMeta());
                            }
                        });
                    }
                }
            }
        } catch (Exception ex) {
            this.dbConnected = false;
            String compact = ResilientJdbc.describeCompact(ex);
            if (!compact.equals(this.dbLastError)) {
                this.dbLastError = compact;
                this.plugin.getLogger().warning("[GeldMeta] Datenbank-Sync vorübergehend fehlgeschlagen: " + compact);
            }
        }
    }

    private void applyRemoteStateLocally(SyncedState remote, boolean broadcastIfActive, long nowMillis) {
        ActiveMeta previousActive = this.activeMeta;
        this.initialDbLoaded = true;
        this.appliedDbVersion = remote.version();
        this.paused = remote.paused();
        this.cooldownUntilMillis = remote.cooldownUntilMillis();
        if (remote.updatedBy() != null) {
            this.dbLastUpdatedBy = remote.updatedBy();
        }
        if (remote.discordMessageId() != null && !remote.discordMessageId().isBlank()) {
            this.discordMessageId = remote.discordMessageId();
        }
        synchronized (this.recentHistory) {
            this.recentHistory.clear();
            if (remote.recent() != null) {
                this.recentHistory.addAll(remote.recent());
            }
        }
        ActiveMeta meta = remote.activeMeta();
        if (meta != null && meta.isActiveAt(nowMillis) && !remote.paused()) {
            this.activeMeta = meta;
            if (broadcastIfActive && this.plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(this.plugin, () -> this.broadcastMetaStart(meta));
            }
        } else {
            this.activeMeta = null;
            if (broadcastIfActive && previousActive != null && isInCooldown(remote.cooldownUntilMillis(), nowMillis) && this.plugin.isEnabled()) {
                long cdEnd = remote.cooldownUntilMillis();
                Bukkit.getScheduler().runTask(this.plugin, () -> this.broadcastMetaEnded(previousActive, cdEnd));
            }
        }
        if (this.plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(this.plugin, () -> {
                this.saveState();
                this.refreshOpenMarketAndSellMenus();
            });
        }
    }

    private void refreshOpenMarketAndSellMenus() {
        MarketFeature market = this.plugin.getMarketFeature();
        if (market != null && market.isEnabled()) {
            market.refreshOpenMenus();
        }
        SellFeature sell = this.plugin.getSellFeature();
        if (sell != null && sell.isEnabled()) {
            sell.refreshOpenMenus();
        }
    }

    public static byte[] buildProxySyncForwardPayload(long version) {
        try {
            ByteArrayOutputStream innerBytes = new ByteArrayOutputStream();
            try (DataOutputStream inner = new DataOutputStream(innerBytes)) {
                inner.writeLong(version);
            }
            byte[] data = innerBytes.toByteArray();
            ByteArrayOutputStream outerBytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(outerBytes)) {
                out.writeUTF("Forward");
                out.writeUTF("ALL");
                out.writeUTF(PROXY_SUBCHANNEL);
                out.writeShort(data.length);
                out.write(data);
            }
            return outerBytes.toByteArray();
        } catch (IOException ex) {
            return new byte[0];
        }
    }

    private void sendProxySyncPingFromAsync(long version) {
        if (!this.plugin.isEnabled()) return;
        byte[] payload = buildProxySyncForwardPayload(version);
        if (payload.length == 0) return;
        Bukkit.getScheduler().runTask(this.plugin, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.sendPluginMessage(this.plugin, "BungeeCord", payload);
                break;
            }
        });
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!"BungeeCord".equals(channel) || message == null || message.length == 0) return;
        if (!this.isEnabled() || !this.dbEnabled) return;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            String subChannel = in.readUTF();
            if (!PROXY_SUBCHANNEL.equals(subChannel)) return;
            short len = in.readShort();
            if (len >= 8) {
                long remoteVersion = in.readLong();
                if (remoteVersion != this.appliedDbVersion) {
                    this.triggerDatabaseSyncTick();
                }
            } else {
                this.triggerDatabaseSyncTick();
            }
        } catch (IOException ignored) {}
    }

    private static List<Material> appendRecentCopy(List<Material> current, Material next, int maxKeep) {
        List<Material> copy = current == null ? new ArrayList<>() : new ArrayList<>(current);
        if (next != null) {
            copy.add(next);
        }
        while (copy.size() > maxKeep) {
            copy.remove(0);
        }
        return copy;
    }

    // ------------------------------------------------------------------ Public Integration API (Market & Sell)

    public ActiveMeta getActiveMeta() {
        if (!this.isEnabled()) return null;
        ActiveMeta current = this.activeMeta;
        if (current == null || !current.isActiveAt(this.currentSyncedNowMillis())) {
            return null;
        }
        return current;
    }

    public boolean isActiveForMarket(Material material) {
        if (material == null || !this.config.getBoolean("bonus.apply-to-market", true)) return false;
        ActiveMeta current = this.getActiveMeta();
        return current != null && current.material() == material;
    }

    public boolean isActiveForSell(Material material) {
        if (material == null || !this.config.getBoolean("bonus.apply-to-sell", true)) return false;
        ActiveMeta current = this.getActiveMeta();
        return current != null && current.material() == material;
    }

    public ArbitrageProtection getArbitrageProtection() {
        return ArbitrageProtection.parse(this.config.getString("bonus.arbitrage-protection", "block-buy"));
    }

    public boolean isBuyBlockedInMarket(Material material) {
        return this.isActiveForMarket(material) && this.getArbitrageProtection() == ArbitrageProtection.BLOCK_BUY;
    }

    public double getSellMultiplierForMarket(Material material) {
        if (!this.isActiveForMarket(material)) return 1.0;
        ActiveMeta current = this.getActiveMeta();
        return current == null ? 1.0 : current.multiplier();
    }

    public double getSellMultiplierForSell(Material material) {
        if (!this.isActiveForSell(material)) return 1.0;
        ActiveMeta current = this.getActiveMeta();
        return current == null ? 1.0 : current.multiplier();
    }

    public double getBuyMultiplierForMarket(Material material) {
        if (!this.isActiveForMarket(material)) return 1.0;
        if (this.getArbitrageProtection() != ArbitrageProtection.SCALE_BUY) return 1.0;
        ActiveMeta current = this.getActiveMeta();
        return current == null ? 1.0 : current.multiplier();
    }

    public boolean shouldShowInMarketHub() {
        return this.isEnabled() && this.config.getBoolean("broadcast.show-in-market-hub", true);
    }

    public int getMarketHubSlot() {
        int slot = this.config.getInt("broadcast.market-hub-slot", 4);
        return Math.max(0, Math.min(53, slot));
    }

    public String getBuyBlockedTemplate() {
        return this.config.getString(
                "messages.buy-blocked",
                "&c%item% ist aktuell die &6Geld-Meta &cund kann währenddessen im Markt nur verkauft, nicht gekauft werden."
        );
    }

    public String getBuyBlockedMessage(Material material) {
        String name = this.resolveDisplayName(material);
        return this.getBuyBlockedTemplate().replace("%item%", name);
    }

    public ItemStack buildMarketHubIcon(String normalPriceFormatted, String metaPriceFormatted) {
        long now = this.currentSyncedNowMillis();
        ActiveMeta meta = this.getActiveMeta();
        if (meta == null) {
            ItemStack item = new ItemStack(Material.CLOCK);
            ItemMeta im = item.getItemMeta();
            if (im != null) {
                if (isInCooldown(this.cooldownUntilMillis, now)) {
                    long remSec = Math.max(0L, (this.cooldownUntilMillis - now + 999L) / 1000L);
                    im.displayName(renderGuiLoreWithMaterial("&e&l⏳ Geld-Meta Cooldown", null));
                    im.lore(List.of(
                            renderGuiLoreWithMaterial("&7Aktuell ist keine Geld-Meta aktiv.", null),
                            renderGuiLoreWithMaterial("&7Nächste Geld-Meta in: &f" + formatDuration(remSec), null)
                    ));
                } else {
                    im.displayName(renderGuiLoreWithMaterial("&6&l✦ Geld-Meta", null));
                    im.lore(List.of(renderGuiLoreWithMaterial("&7Aktuell ist keine Geld-Meta aktiv.", null)));
                }
                item.setItemMeta(im);
            }
            return item;
        }
        ItemStack item = new ItemStack(meta.material());
        ItemMeta im = item.getItemMeta();
        if (im != null) {
            im.displayName(renderLegacyWithMaterial("&6&l✦ Geld-Meta: &e&l%item%", meta.material()).decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            lore.add(renderGuiLoreWithMaterial("&7Bonus: &a&l" + meta.formattedMultiplier() + "x &8(&a+" + meta.bonusPercent() + "%&8)", meta.material()));
            lore.add(renderGuiLoreWithMaterial("&7Verkaufspreis: &8&m" + normalPriceFormatted + "&r &8» &a&l" + metaPriceFormatted, meta.material()));
            lore.add(renderGuiLoreWithMaterial("&7Verbleibend: &f" + formatDuration(meta.remainingSeconds(now)), meta.material()));
            lore.add(Component.empty());
            lore.add(renderGuiLoreWithMaterial("&7Gilt in &a/markt &7und &a/sell&7!", meta.material()));
            if (this.getArbitrageProtection() == ArbitrageProtection.BLOCK_BUY) {
                lore.add(renderGuiLoreWithMaterial("&8(Kaufen während der Meta pausiert)", meta.material()));
            }
            im.lore(lore);
            im.addEnchant(Enchantment.UNBREAKING, 1, true);
            im.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES);
            item.setItemMeta(im);
        }
        return item;
    }

    // ------------------------------------------------------------------ Pure Calculation & Rotation Helpers

    public static double applySellMeta(
            double baseSellTotal,
            double metaMultiplier,
            double effectiveBuyTotal,
            ArbitrageProtection protection,
            int scale
    ) {
        if (baseSellTotal <= 0.0) return 0.0;
        double safeMult = Math.max(1.0, metaMultiplier);
        BigDecimal boosted = BigDecimal.valueOf(baseSellTotal)
                .multiply(BigDecimal.valueOf(safeMult))
                .setScale(scale, RoundingMode.DOWN);
        if (protection == ArbitrageProtection.CAP_BELOW_BUY && effectiveBuyTotal > 0.0) {
            BigDecimal step = BigDecimal.ONE.movePointLeft(Math.max(0, scale));
            BigDecimal cap = BigDecimal.valueOf(effectiveBuyTotal).subtract(step).max(BigDecimal.ZERO);
            if (boosted.compareTo(cap) > 0) {
                boosted = cap;
            }
        }
        return Math.max(0.0, boosted.doubleValue());
    }

    public static double applyBuyMeta(
            double baseBuyTotal,
            double metaMultiplier,
            ArbitrageProtection protection,
            int scale
    ) {
        if (baseBuyTotal <= 0.0) return 0.0;
        if (protection != ArbitrageProtection.SCALE_BUY || metaMultiplier <= 1.0) {
            return baseBuyTotal;
        }
        return BigDecimal.valueOf(baseBuyTotal)
                .multiply(BigDecimal.valueOf(metaMultiplier))
                .setScale(scale, RoundingMode.HALF_UP)
                .doubleValue();
    }

    public static PoolEntry pickNextCandidate(
            List<PoolEntry> pool,
            List<Material> recentHistory,
            int avoidRepeatLast,
            Random random
    ) {
        if (pool == null || pool.isEmpty()) return null;
        Random rng = random == null ? RANDOM : random;
        Set<Material> excluded = new HashSet<>();
        if (recentHistory != null && avoidRepeatLast > 0) {
            int start = Math.max(0, recentHistory.size() - avoidRepeatLast);
            for (int i = start; i < recentHistory.size(); i++) {
                excluded.add(recentHistory.get(i));
            }
        }
        List<PoolEntry> eligible = pool.stream().filter(e -> !excluded.contains(e.material())).toList();
        if (eligible.isEmpty()) {
            eligible = pool;
        }
        int totalWeight = 0;
        for (PoolEntry entry : eligible) {
            totalWeight += Math.max(1, entry.weight());
        }
        int roll = rng.nextInt(Math.max(1, totalWeight));
        int acc = 0;
        for (PoolEntry entry : eligible) {
            acc += Math.max(1, entry.weight());
            if (roll < acc) {
                return entry;
            }
        }
        return eligible.get(0);
    }

    public static double pickMultiplier(double min, double max, double step, Random random) {
        double safeMin = Math.max(1.0, min);
        double safeMax = Math.max(safeMin, max);
        double safeStep = step <= 0.0 ? 0.25 : step;
        int steps = (int) Math.floor((safeMax - safeMin) / safeStep + 1e-9);
        if (steps <= 0) {
            return BigDecimal.valueOf(safeMin).setScale(2, RoundingMode.HALF_UP).doubleValue();
        }
        Random rng = random == null ? RANDOM : random;
        int index = rng.nextInt(steps + 1);
        double value = Math.min(safeMax, safeMin + index * safeStep);
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    public static String formatMultiplierValue(double multiplier) {
        BigDecimal bd = BigDecimal.valueOf(multiplier).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
        if (bd.scale() <= 0) {
            return bd.setScale(1, RoundingMode.HALF_UP).toPlainString();
        }
        return bd.toPlainString();
    }

    public static long computeCooldownEndMillis(long metaEndsAtMillis, int cooldownMinutes) {
        if (cooldownMinutes <= 0 || metaEndsAtMillis <= 0L) {
            return 0L;
        }
        return metaEndsAtMillis + cooldownMinutes * 60_000L;
    }

    public static boolean isInCooldown(long cooldownUntilMillis, long nowMillis) {
        return cooldownUntilMillis > nowMillis;
    }

    public static String formatDuration(long totalSeconds) {
        long clamped = Math.max(0L, totalSeconds);
        long hours = clamped / 3600L;
        long minutes = (clamped % 3600L) / 60L;
        long seconds = clamped % 60L;
        if (hours > 0) {
            return hours + "h " + minutes + "m";
        }
        if (minutes > 0) {
            return minutes + "m " + seconds + "s";
        }
        return seconds + "s";
    }

    public static int parseHexColor(String hex, int fallback) {
        if (hex == null || hex.isBlank()) return fallback;
        String clean = hex.trim();
        if (clean.startsWith("#")) clean = clean.substring(1);
        if (clean.startsWith("0x") || clean.startsWith("0X")) clean = clean.substring(2);
        try {
            return Integer.parseInt(clean, 16) & 0xFFFFFF;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public static String prettifyMaterialName(Material material) {
        if (material == null) return "Unbekannt";
        String[] parts = material.name().toLowerCase(Locale.ROOT).split("_");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ Activation, Broadcast & Discord

    public boolean rotateRandomMeta(boolean announce) {
        List<PoolEntry> pool = this.buildPool();
        if (pool.isEmpty()) {
            this.plugin.getLogger().warning("[GeldMeta] Kein gültiges Material im Pool gefunden.");
            return false;
        }
        int avoid = Math.max(0, this.config.getInt("rotation.avoid-repeat-last", 3));
        PoolEntry chosen = pickNextCandidate(pool, this.recentHistory, avoid, RANDOM);
        if (chosen == null) return false;

        double mult = chosen.fixedMultiplier() > 1.0
                ? chosen.fixedMultiplier()
                : pickMultiplier(
                        this.config.getDouble("bonus.min-multiplier", 1.5),
                        this.config.getDouble("bonus.max-multiplier", 2.5),
                        this.config.getDouble("bonus.step", 0.25),
                        RANDOM
                );
        int minutes = Math.max(1, this.config.getInt("rotation.duration-minutes", 60));
        this.activateMeta(chosen.material(), chosen.displayName(), mult, minutes, announce);
        return true;
    }

    public void activateMeta(Material material, String customDisplayName, double multiplier, int durationMinutes, boolean announce) {
        Objects.requireNonNull(material, "material");
        double safeMult = BigDecimal.valueOf(Math.max(1.05, multiplier)).setScale(2, RoundingMode.HALF_UP).doubleValue();
        long now = this.currentSyncedNowMillis();
        long endsAt = now + Math.max(1, durationMinutes) * 60_000L;
        String displayName = (customDisplayName != null && !customDisplayName.isBlank())
                ? customDisplayName
                : this.resolveDisplayName(material);

        this.paused = false;
        this.cooldownUntilMillis = 0L;
        ActiveMeta meta = new ActiveMeta(material, displayName, safeMult, now, endsAt);
        this.activeMeta = meta;
        this.recordHistory(material);
        this.saveState();
        this.refreshOpenMarketAndSellMenus();

        MetaSyncStore store = this.dbStore;
        if (this.dbEnabled && store != null) {
            List<Material> recentCopy;
            synchronized (this.recentHistory) {
                recentCopy = new ArrayList<>(this.recentHistory);
            }
            String label = this.resolveServerLabel();
            SyncedState next = new SyncedState(0L, meta, 0L, false, recentCopy, this.discordMessageId, label, now);
            if (announce) {
                this.broadcastMetaStart(meta);
            }
            this.dbExecutor.submit(() -> {
                try {
                    long newVersion = store.forceSetState(next);
                    this.appliedDbVersion = newVersion;
                    this.initialDbLoaded = true;
                    this.dbConnected = true;
                    this.dbLastError = "";
                    this.dbLastUpdatedBy = label;
                    this.sendProxySyncPingFromAsync(newVersion);
                    if (announce && this.wantsLocalWebhook() && this.webhookOwner && !this.webhookBlockedByConflict) {
                        if (store.tryClaimWebhookDelivery(this.serverId, newVersion) && this.plugin.isEnabled()) {
                            Bukkit.getScheduler().runTask(this.plugin, () -> this.sendDiscordMetaAsync(meta));
                        }
                    }
                } catch (Exception ex) {
                    this.dbConnected = false;
                    this.dbLastError = ResilientJdbc.describeCompact(ex);
                    this.plugin.getLogger().warning("[GeldMeta] Konnte Geld-Meta nicht in Datenbank speichern: " + this.dbLastError);
                }
            });
            return;
        }

        if (announce) {
            this.broadcastMetaStart(meta);
            this.sendDiscordMetaAsync(meta);
        }
    }

    public List<PoolEntry> getAvailablePoolEntries() {
        return List.copyOf(this.buildPool());
    }

    /** Verlängert die aktuell laufende Geld-Meta um {@code extraMinutes} (z. B. aus dem Kristall-Shop). */
    public boolean extendActiveMeta(int extraMinutes, String triggeredBy) {
        ActiveMeta current = this.getActiveMeta();
        if (!this.isEnabled() || current == null || extraMinutes <= 0) {
            return false;
        }
        long now = this.currentSyncedNowMillis();
        long remainingMins = Math.max(1L, (current.remainingSeconds(now) + 59L) / 60L);
        int newTotalMins = (int) Math.min(1440L, remainingMins + extraMinutes);
        this.activateMeta(current.material(), current.displayName(), current.multiplier(), newTotalMins, false);
        String by = (triggeredBy == null || triggeredBy.isBlank()) ? "Ein Spieler" : triggeredBy.trim();
        for (Player online : Bukkit.getOnlinePlayers()) {
            this.send(online, "&6&l✦ GELD-META VERLÄNGERT! &e" + by + " &7hat die Geld-Meta (&6"
                    + current.displayName() + "&7) um &a+" + extraMinutes + " Min &7verlängert!");
        }
        if (!this.dbEnabled) {
            ActiveMeta updated = this.getActiveMeta();
            if (updated != null) {
                this.sendDiscordMetaAsync(updated);
            }
        }
        return true;
    }

    /** Erhöht den Multiplikator der aktuell laufenden Geld-Meta (z. B. +0.25x aus dem Kristall-Shop). */
    public boolean boostActiveMetaMultiplier(double deltaMultiplier, double maxCap, String triggeredBy) {
        ActiveMeta current = this.getActiveMeta();
        if (!this.isEnabled() || current == null || deltaMultiplier <= 0.0) {
            return false;
        }
        double nextMult = Math.min(maxCap, current.multiplier() + deltaMultiplier);
        if (nextMult <= current.multiplier() + 0.001) {
            return false;
        }
        long now = this.currentSyncedNowMillis();
        int remainingMins = (int) Math.max(1L, (current.remainingSeconds(now) + 59L) / 60L);
        this.activateMeta(current.material(), current.displayName(), nextMult, remainingMins, false);
        ActiveMeta updated = this.getActiveMeta();
        String by = (triggeredBy == null || triggeredBy.isBlank()) ? "Ein Spieler" : triggeredBy.trim();
        String multStr = updated != null ? updated.formattedMultiplier() + "x" : formatMultiplierValue(nextMult) + "x";
        for (Player online : Bukkit.getOnlinePlayers()) {
            this.send(online, "&6&l✦ GELD-META GEBOOSTET! &e" + by + " &7hat den Bonus für &6"
                    + current.displayName() + " &7auf &a&l" + multStr + " &7erhöht!");
        }
        if (!this.dbEnabled && updated != null) {
            this.sendDiscordMetaAsync(updated);
        }
        return true;
    }

    /** Startet sofort eine Wunsch-Geld-Meta für alle Spieler (z. B. aus dem Kristall-Shop). */
    public boolean startWishMeta(Material material, int durationMinutes, double multiplierOverride, String triggeredBy) {
        if (!this.isEnabled() || material == null || material.isAir()) {
            return false;
        }
        String customName = this.resolveDisplayName(material);
        double mult = multiplierOverride > 1.0 ? multiplierOverride : this.config.getDouble("bonus.max-multiplier", 2.0);
        int mins = durationMinutes > 0 ? durationMinutes : Math.max(1, this.config.getInt("rotation.duration-minutes", 45));
        this.activateMeta(material, customName, mult, mins, true);
        String by = (triggeredBy == null || triggeredBy.isBlank()) ? "Ein Spieler" : triggeredBy.trim();
        for (Player online : Bukkit.getOnlinePlayers()) {
            this.send(online, "&d&l✦ WUNSCH-GELD-META! &e" + by + " &7hat diese Geld-Meta im Kristall-Shop für &aALLE &7gezündet!");
        }
        return true;
    }

    public void stopMeta(boolean notifyDiscord) {
        this.activeMeta = null;
        this.cooldownUntilMillis = 0L;
        this.paused = true;
        this.saveState();
        this.refreshOpenMarketAndSellMenus();

        MetaSyncStore store = this.dbStore;
        if (this.dbEnabled && store != null) {
            List<Material> recentCopy;
            synchronized (this.recentHistory) {
                recentCopy = new ArrayList<>(this.recentHistory);
            }
            String label = this.resolveServerLabel();
            SyncedState next = new SyncedState(0L, null, 0L, true, recentCopy, this.discordMessageId, label, this.currentSyncedNowMillis());
            this.dbExecutor.submit(() -> {
                try {
                    long newVersion = store.forceSetState(next);
                    this.appliedDbVersion = newVersion;
                    this.initialDbLoaded = true;
                    this.dbConnected = true;
                    this.dbLastError = "";
                    this.dbLastUpdatedBy = label;
                    this.sendProxySyncPingFromAsync(newVersion);
                    if (notifyDiscord && this.wantsLocalWebhook() && this.webhookOwner && !this.webhookBlockedByConflict) {
                        if (store.tryClaimWebhookDelivery(this.serverId, newVersion) && this.plugin.isEnabled()) {
                            Bukkit.getScheduler().runTask(this.plugin, () -> this.sendDiscordStoppedAsync(0L));
                        }
                    }
                } catch (Exception ex) {
                    this.dbConnected = false;
                    this.dbLastError = ResilientJdbc.describeCompact(ex);
                    this.plugin.getLogger().warning("[GeldMeta] Konnte Stop-Status nicht in Datenbank speichern: " + this.dbLastError);
                }
            });
            return;
        }

        if (notifyDiscord) {
            this.sendDiscordStoppedAsync(0L);
        }
    }

    private List<PoolEntry> buildPool() {
        String mode = this.config.getString("rotation.pool-mode", "market").trim().toLowerCase(Locale.ROOT);
        Set<Material> blacklist = new HashSet<>();
        for (String name : this.config.getStringList("rotation.blacklist")) {
            Material m = Material.matchMaterial(name.trim());
            if (m != null) blacklist.add(m);
        }

        Map<Material, PoolEntry> customEntries = this.readCustomEntries();
        if ("custom".equals(mode)) {
            List<PoolEntry> out = new ArrayList<>();
            for (PoolEntry entry : customEntries.values()) {
                if (!blacklist.contains(entry.material())) {
                    out.add(entry);
                }
            }
            return out;
        }

        // pool-mode: "market" (mit Fallback auf custom-items, falls Market deaktiviert ist)
        MarketFeature market = this.plugin.getMarketFeature();
        List<PoolEntry> marketPool = new ArrayList<>();
        if (market != null && market.isEnabled()) {
            for (Material material : market.availableMaterials()) {
                if (material == null || blacklist.contains(material)) continue;
                PoolEntry custom = customEntries.get(material);
                String name = custom != null ? custom.displayName() : this.resolveDisplayName(material);
                int weight = custom != null ? custom.weight() : 10;
                marketPool.add(new PoolEntry(material, 0.0, weight, name));
            }
        }
        if (!marketPool.isEmpty()) {
            return marketPool;
        }
        return new ArrayList<>(customEntries.values());
    }

    private Map<Material, PoolEntry> readCustomEntries() {
        Map<Material, PoolEntry> result = new LinkedHashMap<>();
        ConfigurationSection section = this.config.getConfigurationSection("custom-items");
        if (section == null) return result;
        for (String key : section.getKeys(false)) {
            Material material = Material.matchMaterial(key.trim());
            if (material == null || material.isAir()) continue;
            ConfigurationSection entry = section.getConfigurationSection(key);
            if (entry != null) {
                double mult = entry.getDouble("multiplier", 0.0);
                int weight = Math.max(1, entry.getInt("weight", 10));
                String display = entry.getString("display-name", "");
                if (display == null || display.isBlank()) {
                    display = prettifyMaterialName(material);
                }
                result.put(material, new PoolEntry(material, mult, weight, display));
            } else {
                double mult = section.getDouble(key, 0.0);
                result.put(material, new PoolEntry(material, mult, 10, prettifyMaterialName(material)));
            }
        }
        return result;
    }

    public String resolveDisplayName(Material material) {
        if (material == null) return "Unbekannt";
        String custom = this.config.getString("custom-items." + material.name() + ".display-name", "");
        if (custom != null && !custom.isBlank()) {
            return custom;
        }
        return prettifyMaterialName(material);
    }

    private double[] resolveNormalAndMetaUnitPrices(ActiveMeta meta) {
        if (meta == null) return new double[]{0.0, 0.0};
        MarketFeature market = this.plugin.getMarketFeature();
        if (market != null && market.isEnabled() && market.hasOffer(meta.material())) {
            double normal = market.previewBaseUnitSellPrice(meta.material());
            double boosted = this.config.getBoolean("bonus.apply-to-market", true)
                    ? market.previewMarketUnitSellPrice(meta.material())
                    : market.previewUnitSellPrice(meta.material());
            return new double[]{normal, boosted};
        }
        SellFeature sell = this.plugin.getSellFeature();
        if (sell != null && sell.isEnabled()) {
            double normal = sell.previewBaseUnitPrice(meta.material());
            double boosted = sell.previewEffectiveUnitPrice(meta.material());
            return new double[]{normal, boosted};
        }
        return new double[]{0.0, 0.0};
    }

    private String formatMoney(double amount) {
        EconomyService economy = this.plugin.getEconomyService();
        return economy == null ? String.format(Locale.GERMANY, "%.2f", amount) : economy.format(amount);
    }

    private void broadcastMetaStart(ActiveMeta meta) {
        if (!this.config.getBoolean("broadcast.enabled", true)) return;
        double[] prices = this.resolveNormalAndMetaUnitPrices(meta);
        String normalStr = this.formatMoney(prices[0]);
        String metaStr = this.formatMoney(prices[1]);
        String remaining = formatDuration(meta.remainingSeconds(this.currentSyncedNowMillis()));

        List<String> lines = this.config.getStringList("broadcast.lines");
        if (lines.isEmpty()) {
            lines = List.of(
                    "&6&l✦ NEUE GELD-META: &e&l%item% &8(&a%multiplier%x &7/ &a+%percent%%&8) &7für &f%remaining%"
            );
        }
        String soundKey = resolveSoundKey(this.config.getString("broadcast.sound", "entity.experience_orb.pickup"));
        for (Player player : Bukkit.getOnlinePlayers()) {
            for (String line : lines) {
                String formatted = applyPlaceholdersKeepItem(line, meta, normalStr, metaStr, remaining);
                player.sendMessage(renderLegacyWithMaterial(formatted, meta.material()));
            }
            if (soundKey != null && !soundKey.isBlank()) {
                player.playSound(player.getLocation(), soundKey, 0.8f, 1.15f);
            }
        }
    }

    private void broadcastMetaEnded(ActiveMeta endedMeta, long cooldownUntilMillis) {
        if (!this.config.getBoolean("broadcast.enabled", true)) return;
        if (!this.config.getBoolean("broadcast.ended-enabled", true)) return;
        long remSec = Math.max(0L, (cooldownUntilMillis - this.currentSyncedNowMillis() + 999L) / 1000L);
        String remaining = formatDuration(remSec);
        List<String> lines = this.config.getStringList("broadcast.ended-lines");
        if (lines.isEmpty()) {
            lines = List.of("&e&l⏳ GELD-META BEENDET! &7Nächste Geld-Meta in &f%remaining%&7.");
        }
        Material mat = endedMeta == null ? null : endedMeta.material();
        for (Player player : Bukkit.getOnlinePlayers()) {
            for (String line : lines) {
                String formatted = line
                        .replace("%remaining%", remaining)
                        .replace("%cooldown%", remaining);
                player.sendMessage(renderLegacyWithMaterial(formatted, mat));
            }
        }
    }

    private static String resolveSoundKey(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.trim();
        if ("ENTITY_EXPERIENCE_ORB_PICKUP".equalsIgnoreCase(trimmed)) {
            return "entity.experience_orb.pickup";
        }
        NamespacedKey key = NamespacedKey.fromString(trimmed.toLowerCase(Locale.ROOT));
        if (key != null) {
            Sound sound = Registry.SOUNDS.get(key);
            if (sound != null) {
                return key.getKey();
            }
            return trimmed.toLowerCase(Locale.ROOT);
        }
        return null;
    }

    private static String applyPlaceholders(String template, ActiveMeta meta, String normalPrice, String metaPrice, String remaining) {
        return applyPlaceholders(template, meta, meta.displayName(), normalPrice, metaPrice, remaining);
    }

    private static String applyPlaceholders(String template, ActiveMeta meta, String itemLabel, String normalPrice, String metaPrice, String remaining) {
        return applyPlaceholdersKeepItem(template, meta, normalPrice, metaPrice, remaining)
                .replace("%item%", itemLabel == null || itemLabel.isBlank() ? meta.displayName() : itemLabel);
    }

    private String resolveDiscordLanguage() {
        return GermanMaterialNames.normalizeLanguage(this.config.getString("discord.language", "de"));
    }

    private String resolveDiscordItemName(ActiveMeta meta, String language) {
        if ("en".equals(language)) {
            return GermanMaterialNames.translate(meta.material(), "en");
        }
        String customDe = this.config.getString("custom-items." + meta.material().name() + ".display-name", "").trim();
        if (!customDe.isEmpty()) {
            return customDe;
        }
        return GermanMaterialNames.translate(meta.material(), "de");
    }

    static String localizeDefaultDiscordText(String configured, String defaultDe, String defaultEn, String language) {
        String value = configured == null ? "" : configured;
        if ("en".equals(language)) {
            if (value.isBlank() || value.equals(defaultDe)) {
                return defaultEn;
            }
            return value;
        }
        if (value.isBlank() || value.equals(defaultEn)) {
            return defaultDe;
        }
        return value;
    }

    private static String applyPlaceholdersKeepItem(String template, ActiveMeta meta, String normalPrice, String metaPrice, String remaining) {
        if (template == null) return "";
        return template
                .replace("%material%", meta.material().name())
                .replace("%material_lower%", meta.material().name().toLowerCase(Locale.ROOT))
                .replace("%multiplier%", meta.formattedMultiplier())
                .replace("%percent%", Long.toString(meta.bonusPercent()))
                .replace("%normal_price%", normalPrice)
                .replace("%meta_price%", metaPrice)
                .replace("%remaining%", remaining)
                .replace("%ends_unix%", Long.toString(meta.endsAtEpochSeconds()));
    }

    private void sendDiscordMetaAsync(ActiveMeta meta) {
        if (!this.wantsLocalWebhook()) return;
        if (this.dbEnabled && (!this.webhookOwner || this.webhookBlockedByConflict)) return;
        String webhookUrl = this.config.getString("discord.webhook-url", "").trim();
        if (webhookUrl.isEmpty()) return;

        double[] prices = this.resolveNormalAndMetaUnitPrices(meta);
        String normalStr = this.formatMoney(prices[0]);
        String metaStr = this.formatMoney(prices[1]);
        String remaining = formatDuration(meta.remainingSeconds(System.currentTimeMillis()));

        String lang = this.resolveDiscordLanguage();
        String itemName = this.resolveDiscordItemName(meta, lang);
        String mode = this.config.getString("discord.mode", "post").trim().toLowerCase(Locale.ROOT);
        int timeoutSec = Math.max(1, Math.min(30, this.config.getInt("discord.timeout-seconds", 5)));
        String username = localizeDefaultDiscordText(
                this.config.getString("discord.username", "GreenAttack Geld-Meta"),
                "GreenAttack Geld-Meta", "GreenAttack Money Meta", lang
        );
        String avatarUrl = this.config.getString("discord.avatar-url", "");
        String pingRoleId = this.config.getString("discord.ping-role-id", "");
        int colorInt = parseHexColor(this.config.getString("discord.embed.color", "#2ECC71"), 0x2ECC71);
        String rawTitle = localizeDefaultDiscordText(
                this.config.getString("discord.embed.title", "💰 Neue Geld-Meta aktiv!"),
                "💰 Neue Geld-Meta aktiv!", "💰 New Money Meta Active!", lang
        );
        String rawDesc = localizeDefaultDiscordText(
                this.config.getString("discord.embed.description", "Verkaufe jetzt **%item%** im `/markt` oder `/sell` für **%multiplier%x** (**+%percent%%**) mehr Geld!"),
                "Verkaufe jetzt **%item%** im `/markt` oder `/sell` für **%multiplier%x** (**+%percent%%**) mehr Geld!",
                "Sell **%item%** in `/markt` or `/sell` now for **%multiplier%x** (**+%percent%%**) more money!",
                lang
        );
        String rawFooter = localizeDefaultDiscordText(
                this.config.getString("discord.embed.footer", "GreenAttack-System • Geld-Meta"),
                "GreenAttack-System • Geld-Meta", "GreenAttack-System • Money Meta", lang
        );
        String title = applyPlaceholders(rawTitle, meta, itemName, normalStr, metaStr, remaining);
        String desc = applyPlaceholders(rawDesc, meta, itemName, normalStr, metaStr, remaining);
        String footer = applyPlaceholders(rawFooter, meta, itemName, normalStr, metaStr, remaining);
        String thumbnailUrl = applyPlaceholders(this.config.getString("discord.embed.thumbnail-url", ""), meta, itemName, normalStr, metaStr, remaining);

        JsonObject payload = DiscordWebhookClient.buildActiveMetaPayload(
                username, avatarUrl, pingRoleId, colorInt, title, desc, footer, thumbnailUrl,
                meta, itemName, normalStr, metaStr, lang
        );

        boolean editSingle = "edit-single".equals(mode);
        String existingId = this.discordMessageId;
        DiscordWebhookClient client = new DiscordWebhookClient(webhookUrl, timeoutSec, this.webhookExecutor);
        client.sendOrEditAsync(payload, editSingle, existingId).whenComplete((res, ex) -> {
            if (ex != null) {
                this.plugin.getLogger().warning("[GeldMeta] Discord-Webhook fehlgeschlagen: " + ex.getMessage());
                return;
            }
            if (res == null || !res.ok()) {
                this.plugin.getLogger().warning("[GeldMeta] Discord-Webhook abgelehnt (" + (res == null ? 0 : res.statusCode()) + "): " + (res == null ? "null" : res.error()));
                return;
            }
            if (editSingle && res.messageId() != null && !res.messageId().isBlank() && !res.messageId().equals(this.discordMessageId)) {
                this.discordMessageId = res.messageId();
                if (this.plugin.isEnabled()) {
                    Bukkit.getScheduler().runTask(this.plugin, this::saveState);
                }
                MetaSyncStore store = this.dbStore;
                if (this.dbEnabled && store != null) {
                    String savedMsgId = res.messageId();
                    this.dbExecutor.submit(() -> {
                        try {
                            store.updateDiscordMessageId(savedMsgId);
                        } catch (Exception ignored) {}
                    });
                }
            }
        });
    }

    private void sendDiscordStoppedAsync(long cooldownUntilMillis) {
        if (!this.wantsLocalWebhook()) return;
        if (this.dbEnabled && (!this.webhookOwner || this.webhookBlockedByConflict)) return;
        String webhookUrl = this.config.getString("discord.webhook-url", "").trim();
        if (webhookUrl.isEmpty()) return;

        String lang = this.resolveDiscordLanguage();
        String mode = this.config.getString("discord.mode", "post").trim().toLowerCase(Locale.ROOT);
        int timeoutSec = Math.max(1, Math.min(30, this.config.getInt("discord.timeout-seconds", 5)));
        String username = localizeDefaultDiscordText(
                this.config.getString("discord.username", "GreenAttack Geld-Meta"),
                "GreenAttack Geld-Meta", "GreenAttack Money Meta", lang
        );
        String avatarUrl = this.config.getString("discord.avatar-url", "");
        int colorInt = parseHexColor(this.config.getString("discord.embed.ended-color", "#95A5A6"), 0x95A5A6);
        String title = localizeDefaultDiscordText(
                this.config.getString("discord.embed.ended-title", "⏸️ Geld-Meta pausiert"),
                "⏸️ Geld-Meta pausiert", "⏸️ Money Meta Paused", lang
        );
        String desc = localizeDefaultDiscordText(
                this.config.getString("discord.embed.ended-description", "Aktuell ist keine Geld-Meta aktiv. Schau bald wieder vorbei!"),
                "Aktuell ist keine Geld-Meta aktiv. Schau bald wieder vorbei!",
                "No Money Meta is currently active. Check back soon!",
                lang
        );
        String footer = localizeDefaultDiscordText(
                this.config.getString("discord.embed.footer", "GreenAttack-System • Geld-Meta"),
                "GreenAttack-System • Geld-Meta", "GreenAttack-System • Money Meta", lang
        );

        JsonObject payload = DiscordWebhookClient.buildStoppedPayload(username, avatarUrl, colorInt, title, desc, footer, cooldownUntilMillis, lang);
        boolean editSingle = "edit-single".equals(mode);
        DiscordWebhookClient client = new DiscordWebhookClient(webhookUrl, timeoutSec, this.webhookExecutor);
        client.sendOrEditAsync(payload, editSingle, this.discordMessageId).whenComplete((res, ex) -> {
            if (ex != null || res == null || !res.ok()) {
                this.plugin.getLogger().warning("[GeldMeta] Discord-Stop-Embed fehlgeschlagen.");
                return;
            }
            if (editSingle && res.messageId() != null && !res.messageId().isBlank() && !res.messageId().equals(this.discordMessageId)) {
                this.discordMessageId = res.messageId();
                if (this.plugin.isEnabled()) {
                    Bukkit.getScheduler().runTask(this.plugin, this::saveState);
                }
                MetaSyncStore store = this.dbStore;
                if (this.dbEnabled && store != null) {
                    String savedMsgId = res.messageId();
                    this.dbExecutor.submit(() -> {
                        try {
                            store.updateDiscordMessageId(savedMsgId);
                        } catch (Exception ignored) {}
                    });
                }
            }
        });
    }

    // ------------------------------------------------------------------ Commands (/geldmeta, /meta)

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!this.isEnabled()) {
            this.sendPath(sender, "messages.disabled", "&cDas Geld-Meta-Feature ist derzeit deaktiviert.");
            return true;
        }
        String usePerm = this.config.getString("permissions.use", DEFAULT_USE_PERMISSION);
        String adminPerm = this.config.getString("permissions.admin", DEFAULT_ADMIN_PERMISSION);

        if (args.length == 0) {
            if (!this.hasFeaturePermission(sender, usePerm) && !this.hasFeaturePermission(sender, adminPerm)) {
                this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
                return true;
            }
            ActiveMeta meta = this.getActiveMeta();
            if (meta == null) {
                long now = this.currentSyncedNowMillis();
                if (isInCooldown(this.cooldownUntilMillis, now)) {
                    long remSec = Math.max(0L, (this.cooldownUntilMillis - now + 999L) / 1000L);
                    String msg = this.config.getString("messages.cooldown-active",
                            "&7Aktuell läuft der Geld-Meta-Cooldown. Nächste Geld-Meta in &f%remaining%&7.")
                            .replace("%remaining%", formatDuration(remSec));
                    this.send(sender, msg);
                    return true;
                }
                this.sendPath(sender, "messages.none-active", "&7Aktuell ist keine Geld-Meta aktiv.");
                return true;
            }
            double[] prices = this.resolveNormalAndMetaUnitPrices(meta);
            String normalStr = this.formatMoney(prices[0]);
            String metaStr = this.formatMoney(prices[1]);
            String remaining = formatDuration(meta.remainingSeconds(this.currentSyncedNowMillis()));
            List<String> lines = this.config.getStringList("messages.info");
            if (lines.isEmpty()) {
                lines = List.of(
                        "&6&l✦ Aktuelle Geld-Meta: &e&l%item% &8(&a%multiplier%x&8) &7- &f%remaining%"
                );
            }
            for (String line : lines) {
                this.sendWithMaterial(sender, applyPlaceholdersKeepItem(line, meta, normalStr, metaStr, remaining), meta.material());
            }
            return true;
        }

        if (!this.hasFeaturePermission(sender, adminPerm)) {
            this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("reload".equals(sub)) {
            this.reloadFeature();
            this.sendPath(sender, "messages.reloaded", "&aGeld-Meta-Konfiguration wurde neu geladen.");
            return true;
        }
        if ("sync".equals(sub)) {
            if (!this.dbEnabled || this.dbStore == null) {
                this.send(sender, "&eDatenbank-Sync ist auf diesem Server deaktiviert (&fdatabase.enabled: false&e).");
                return true;
            }
            this.triggerDatabaseSyncTick();
            this.send(sender, "&aSofort-Abgleich mit der Geld-Meta-Datenbank gestartet.");
            return true;
        }
        if ("status".equals(sub)) {
            long now = this.currentSyncedNowMillis();
            ActiveMeta meta = this.getActiveMeta();
            DbSettings settings = this.currentDbSettings;
            String dbInfo;
            if (!this.dbEnabled) {
                dbInfo = "&7Lokal (state.yml)";
            } else if (this.dbConnected) {
                String target = settings == null ? "" : (settings.displayTarget() + " / " + settings.tablePrefix() + "geldmeta_state");
                String by = this.dbLastUpdatedBy.isEmpty() ? "" : (", zuletzt von &f" + this.dbLastUpdatedBy);
                dbInfo = "&aVerbunden &8(&7v" + Math.max(0L, this.appliedDbVersion) + by + "&7, " + target + "&8)";
            } else {
                dbInfo = "&cFehler &8(" + (this.dbLastError.isEmpty() ? "nicht verbunden" : this.dbLastError) + "&8)";
            }
            String webhookInfo;
            if (!this.config.getBoolean("discord.enabled", false)) {
                webhookInfo = "&7Deaktiviert (&fdiscord.enabled: false&7)";
            } else if (!this.wantsLocalWebhook()) {
                webhookInfo = "&eAktiviert, aber keine gültige webhook-url";
            } else if (!this.dbEnabled) {
                webhookInfo = "&aAktiv &8(lokal)";
            } else if (this.webhookBlockedByConflict) {
                webhookInfo = "&cBLOCKIERT &8(bereits aktiv auf &e" + this.webhookConflictOwner + "&8)";
            } else if (this.webhookOwner) {
                webhookInfo = "&aAktiv &8(&aWebhook-Owner&8)";
            } else {
                webhookInfo = "&eWarte auf DB-Sync...";
            }
            this.send(sender, "&6&l✦ Geld-Meta Status &8(&7Server: &f" + this.resolveServerLabel() + "&8)");
            this.send(sender, "&7Datenbank: " + dbInfo);
            this.send(sender, "&7Discord-Webhook: " + webhookInfo);
            if (meta != null) {
                this.sendWithMaterial(
                        sender,
                        "&7Aktive Meta: &e%item% &8(&a" + meta.formattedMultiplier() + "x&7, &f"
                                + formatDuration(meta.remainingSeconds(now)) + "&8)",
                        meta.material()
                );
            } else if (isInCooldown(this.cooldownUntilMillis, now)) {
                long remSec = Math.max(0L, (this.cooldownUntilMillis - now + 999L) / 1000L);
                this.send(sender, "&7Aktive Meta: &eCooldown &8(&f" + formatDuration(remSec) + "&8)");
            } else {
                this.send(sender, "&7Aktive Meta: &8" + (this.paused ? "Pausiert" : "Keine"));
            }
            return true;
        }
        if ("next".equals(sub)) {
            if (!this.rotateRandomMeta(true)) {
                this.sendPath(sender, "messages.no-pool-items", "&cEs wurden keine gültigen Items im Geld-Meta-Pool gefunden.");
                return true;
            }
            ActiveMeta meta = this.getActiveMeta();
            int minutes = Math.max(1, this.config.getInt("rotation.duration-minutes", 60));
            if (meta != null) {
                this.sendWithMaterial(sender, this.config.getString("messages.rotated", "&aNeue Geld-Meta gestartet: &e%item% &8(&a%multiplier%x&7, &f%minutes% Min.&8)")
                        .replace("%multiplier%", meta.formattedMultiplier())
                        .replace("%minutes%", Integer.toString(minutes)), meta.material());
            }
            return true;
        }
        if ("stop".equals(sub)) {
            this.stopMeta(true);
            this.sendPath(sender, "messages.stopped", "&eDie aktuelle Geld-Meta wurde gestoppt und pausiert.");
            return true;
        }
        if ("set".equals(sub) && args.length >= 2) {
            Material material = Material.matchMaterial(args[1].trim());
            if (material == null || material.isAir()) {
                this.send(sender, this.config.getString("messages.invalid-material", "&cUnbekanntes Material: &f%material%")
                        .replace("%material%", args[1]));
                return true;
            }
            double mult = this.config.getDouble("bonus.max-multiplier", 2.0);
            if (args.length >= 3) {
                try {
                    mult = Double.parseDouble(args[2].replace(',', '.'));
                    if (mult <= 1.0) throw new NumberFormatException("<= 1");
                } catch (NumberFormatException ex) {
                    this.send(sender, this.config.getString("messages.invalid-number", "&cUngültiger Zahlenwert: &f%value%")
                            .replace("%value%", args[2]));
                    return true;
                }
            }
            int minutes = Math.max(1, this.config.getInt("rotation.duration-minutes", 60));
            if (args.length >= 4) {
                try {
                    minutes = Integer.parseInt(args[3]);
                    if (minutes <= 0) throw new NumberFormatException("<= 0");
                } catch (NumberFormatException ex) {
                    this.send(sender, this.config.getString("messages.invalid-number", "&cUngültiger Zahlenwert: &f%value%")
                            .replace("%value%", args[3]));
                    return true;
                }
            }
            this.activateMeta(material, null, mult, minutes, true);
            ActiveMeta meta = this.getActiveMeta();
            if (meta != null) {
                this.sendWithMaterial(sender, this.config.getString("messages.rotated", "&aNeue Geld-Meta gestartet: &e%item% &8(&a%multiplier%x&7, &f%minutes% Min.&8)")
                        .replace("%multiplier%", meta.formattedMultiplier())
                        .replace("%minutes%", Integer.toString(minutes)), meta.material());
            }
            return true;
        }

        this.sendPath(sender, "messages.usage", "&7Verwendung: &f/geldmeta &7oder &f/geldmeta <next|set <Material> [Multiplikator] [Minuten]|stop|sync|status|reload>");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!this.isEnabled()) return List.of();
        String adminPerm = this.config.getString("permissions.admin", DEFAULT_ADMIN_PERMISSION);
        if (!this.hasFeaturePermission(sender, adminPerm)) return List.of();

        if (args.length == 1) {
            String partial = args[0].toLowerCase(Locale.ROOT);
            return List.of("next", "set", "stop", "sync", "status", "reload").stream().filter(s -> s.startsWith(partial)).toList();
        }
        if (args.length == 2 && "set".equalsIgnoreCase(args[0])) {
            String partial = args[1].toUpperCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (PoolEntry entry : this.buildPool()) {
                String name = entry.material().name();
                if (name.startsWith(partial)) out.add(name);
            }
            if (out.isEmpty()) {
                for (Material m : Material.values()) {
                    if (!m.isAir() && m.isItem() && m.name().startsWith(partial)) {
                        out.add(m.name());
                        if (out.size() >= 30) break;
                    }
                }
            }
            return out;
        }
        if (args.length == 3 && "set".equalsIgnoreCase(args[0])) {
            return List.of("1.5", "2.0", "2.5", "3.0").stream().filter(v -> v.startsWith(args[2])).toList();
        }
        if (args.length == 4 && "set".equalsIgnoreCase(args[0])) {
            return List.of("15", "30", "60", "120").stream().filter(v -> v.startsWith(args[3])).toList();
        }
        return List.of();
    }

    // ------------------------------------------------------------------ State Persistence (state.yml)

    private void recordHistory(Material material) {
        this.recentHistory.add(material);
        int maxKeep = Math.max(10, this.config.getInt("rotation.avoid-repeat-last", 3) + 2);
        while (this.recentHistory.size() > maxKeep) {
            this.recentHistory.remove(0);
        }
    }

    private void loadState() {
        if (!this.stateFile.isFile()) return;
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(this.stateFile);
        this.serverId = yml.getString("server-id", "");
        this.paused = yml.getBoolean("paused", false);
        this.cooldownUntilMillis = Math.max(0L, yml.getLong("cooldown-until", 0L));
        this.discordMessageId = yml.getString("discord-message-id", "");
        this.recentHistory.clear();
        for (String name : yml.getStringList("recent")) {
            Material m = Material.matchMaterial(name);
            if (m != null) this.recentHistory.add(m);
        }
        String matName = yml.getString("active.material", "");
        if (matName != null && !matName.isBlank()) {
            Material m = Material.matchMaterial(matName);
            double mult = yml.getDouble("active.multiplier", 1.0);
            long started = yml.getLong("active.started-at", 0L);
            long ends = yml.getLong("active.ends-at", 0L);
            String display = yml.getString("active.display-name", this.resolveDisplayName(m));
            if (m != null && mult > 1.0 && ends > System.currentTimeMillis()) {
                this.activeMeta = new ActiveMeta(m, display, mult, started, ends);
            }
        }
    }

    private void saveState() {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("server-id", this.serverId == null ? "" : this.serverId);
        yml.set("paused", this.paused);
        yml.set("cooldown-until", this.cooldownUntilMillis);
        yml.set("discord-message-id", this.discordMessageId == null ? "" : this.discordMessageId);
        List<String> recentNames = new ArrayList<>();
        synchronized (this.recentHistory) {
            for (Material m : this.recentHistory) {
                recentNames.add(m.name());
            }
        }
        yml.set("recent", recentNames);
        ActiveMeta current = this.activeMeta;
        if (current != null && current.isActiveAt(System.currentTimeMillis())) {
            yml.set("active.material", current.material().name());
            yml.set("active.display-name", current.displayName());
            yml.set("active.multiplier", current.multiplier());
            yml.set("active.started-at", current.startedAtMillis());
            yml.set("active.ends-at", current.endsAtMillis());
        } else {
            yml.set("active", null);
        }
        try {
            File parent = this.stateFile.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            yml.save(this.stateFile);
        } catch (IOException ex) {
            this.plugin.getLogger().warning("[GeldMeta] Konnte state.yml nicht speichern: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ Async Discord Webhook Embed Client

    public static final class DiscordWebhookClient {
        private final String webhookUrl;
        private final Duration timeout;
        private final HttpClient httpClient;

        public DiscordWebhookClient(String webhookUrl, int timeoutSeconds, ExecutorService executor) {
            this.webhookUrl = normalizeWebhookUrl(webhookUrl);
            this.timeout = Duration.ofSeconds(Math.max(1, timeoutSeconds));
            HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(this.timeout);
            if (executor != null) {
                builder.executor(executor);
            }
            this.httpClient = builder.build();
        }

        public static String normalizeWebhookUrl(String raw) {
            if (raw == null) return "";
            String trimmed = raw.trim();
            while (trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            return trimmed;
        }

        public static JsonObject buildActiveMetaPayload(
                String username,
                String avatarUrl,
                String pingRoleId,
                int colorInt,
                String title,
                String description,
                String footer,
                String thumbnailUrl,
                ActiveMeta meta,
                String normalPrice,
                String metaPrice
        ) {
            return buildActiveMetaPayload(
                    username, avatarUrl, pingRoleId, colorInt, title, description, footer, thumbnailUrl,
                    meta, meta.displayName(), normalPrice, metaPrice, "de"
            );
        }

        public static JsonObject buildActiveMetaPayload(
                String username,
                String avatarUrl,
                String pingRoleId,
                int colorInt,
                String title,
                String description,
                String footer,
                String thumbnailUrl,
                ActiveMeta meta,
                String itemDisplayName,
                String normalPrice,
                String metaPrice,
                String language
        ) {
            boolean english = "en".equals(GermanMaterialNames.normalizeLanguage(language));
            String resolvedItem = (itemDisplayName == null || itemDisplayName.isBlank()) ? meta.displayName() : itemDisplayName;
            JsonObject root = new JsonObject();
            if (username != null && !username.isBlank()) root.addProperty("username", username.trim());
            if (avatarUrl != null && !avatarUrl.isBlank()) root.addProperty("avatar_url", avatarUrl.trim());
            if (pingRoleId != null && !pingRoleId.isBlank()) {
                String cleanRole = pingRoleId.trim();
                root.addProperty("content", "<@&" + cleanRole + ">");
                JsonObject allowed = new JsonObject();
                JsonArray roles = new JsonArray();
                roles.add(cleanRole);
                allowed.add("roles", roles);
                root.add("allowed_mentions", allowed);
            }

            JsonObject embed = new JsonObject();
            embed.addProperty("title", title);
            embed.addProperty("description", description);
            embed.addProperty("color", colorInt);
            embed.addProperty("timestamp", Instant.ofEpochMilli(meta.startedAtMillis()).toString());

            JsonArray fields = new JsonArray();
            fields.add(field("📦 Item / Block", "**" + resolvedItem + "**", true));
            fields.add(field("⚡ Bonus", "**" + meta.formattedMultiplier() + "x** (`+" + meta.bonusPercent() + "%`)", true));
            fields.add(field(english ? "💵 Sell Price" : "💵 Verkaufspreis", "~~" + normalPrice + "~~ → **" + metaPrice + "**", true));
            fields.add(field(english ? "⏳ Ends" : "⏳ Endet", "<t:" + meta.endsAtEpochSeconds() + ":R> (<t:" + meta.endsAtEpochSeconds() + ":t>)", false));
            embed.add("fields", fields);

            if (footer != null && !footer.isBlank()) {
                JsonObject footerObj = new JsonObject();
                footerObj.addProperty("text", footer);
                embed.add("footer", footerObj);
            }
            if (thumbnailUrl != null && !thumbnailUrl.isBlank()) {
                JsonObject thumb = new JsonObject();
                thumb.addProperty("url", thumbnailUrl.trim());
                embed.add("thumbnail", thumb);
            }

            JsonArray embeds = new JsonArray();
            embeds.add(embed);
            root.add("embeds", embeds);
            return root;
        }

        public static JsonObject buildStoppedPayload(
                String username,
                String avatarUrl,
                int colorInt,
                String title,
                String description,
                String footer,
                long cooldownUntilMillis
        ) {
            return buildStoppedPayload(username, avatarUrl, colorInt, title, description, footer, cooldownUntilMillis, "de");
        }

        public static JsonObject buildStoppedPayload(
                String username,
                String avatarUrl,
                int colorInt,
                String title,
                String description,
                String footer,
                long cooldownUntilMillis,
                String language
        ) {
            boolean english = "en".equals(GermanMaterialNames.normalizeLanguage(language));
            JsonObject root = new JsonObject();
            if (username != null && !username.isBlank()) root.addProperty("username", username.trim());
            if (avatarUrl != null && !avatarUrl.isBlank()) root.addProperty("avatar_url", avatarUrl.trim());

            JsonObject embed = new JsonObject();
            embed.addProperty("title", title);
            embed.addProperty("description", description);
            embed.addProperty("color", colorInt);
            embed.addProperty("timestamp", Instant.now().toString());
            if (cooldownUntilMillis > 0L) {
                long cdEpochSec = cooldownUntilMillis / 1000L;
                JsonArray fields = new JsonArray();
                fields.add(field(english ? "⏳ Next Money Meta" : "⏳ Nächste Geld-Meta", "<t:" + cdEpochSec + ":R> (<t:" + cdEpochSec + ":t>)", false));
                embed.add("fields", fields);
            }
            if (footer != null && !footer.isBlank()) {
                JsonObject footerObj = new JsonObject();
                footerObj.addProperty("text", footer);
                embed.add("footer", footerObj);
            }

            JsonArray embeds = new JsonArray();
            embeds.add(embed);
            root.add("embeds", embeds);
            return root;
        }

        private static JsonObject field(String name, String value, boolean inline) {
            JsonObject f = new JsonObject();
            f.addProperty("name", name);
            f.addProperty("value", value);
            f.addProperty("inline", inline);
            return f;
        }

        public CompletableFuture<WebhookResult> sendOrEditAsync(JsonObject payload, boolean editSingle, String existingMessageId) {
            if (this.webhookUrl.isEmpty() || (!this.webhookUrl.startsWith("http://") && !this.webhookUrl.startsWith("https://"))) {
                return CompletableFuture.completedFuture(new WebhookResult(false, "", 0, "invalid_webhook_url"));
            }
            if (editSingle && existingMessageId != null && !existingMessageId.isBlank()) {
                return patchMessageAsync(existingMessageId.trim(), payload).thenCompose(res -> {
                    if (res.ok()) {
                        return CompletableFuture.completedFuture(res);
                    }
                    // Nachricht gelöscht (404) -> neu posten mit ?wait=true
                    if (res.statusCode() == 404) {
                        return postMessageAsync(payload, true);
                    }
                    return CompletableFuture.completedFuture(res);
                });
            }
            return postMessageAsync(payload, editSingle);
        }

        private CompletableFuture<WebhookResult> postMessageAsync(JsonObject payload, boolean waitForId) {
            String target = waitForId
                    ? (this.webhookUrl.contains("?") ? this.webhookUrl + "&wait=true" : this.webhookUrl + "?wait=true")
                    : this.webhookUrl;
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(target))
                    .timeout(this.timeout)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "GreenAttack-System/5.4")
                    .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(payload)))
                    .build();
            return this.httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(DiscordWebhookClient::parseResponse);
        }

        private CompletableFuture<WebhookResult> patchMessageAsync(String messageId, JsonObject payload) {
            String base = this.webhookUrl;
            int queryIdx = base.indexOf('?');
            String baseNoQuery = queryIdx >= 0 ? base.substring(0, queryIdx) : base;
            String target = baseNoQuery + "/messages/" + messageId;
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(target))
                    .timeout(this.timeout)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "GreenAttack-System/5.4")
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(GSON.toJson(payload)))
                    .build();
            return this.httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(DiscordWebhookClient::parseResponse);
        }

        private static WebhookResult parseResponse(HttpResponse<String> response) {
            int status = response.statusCode();
            boolean ok = status >= 200 && status < 300;
            String messageId = "";
            String body = response.body();
            if (body != null && !body.isBlank()) {
                try {
                    JsonElement el = JsonParser.parseString(body);
                    if (el != null && el.isJsonObject()) {
                        JsonObject obj = el.getAsJsonObject();
                        if (obj.has("id") && obj.get("id").isJsonPrimitive()) {
                            messageId = obj.get("id").getAsString();
                        }
                    }
                } catch (Exception ignored) {}
            }
            return new WebhookResult(ok, messageId, status, ok ? "" : "http_" + status);
        }
    }

    // ------------------------------------------------------------------ Database Sync Store (MySQL / MariaDB + ResilientJdbc)

    public static DbSettings parseDbSettings(YamlConfiguration cfg) {
        boolean enabled = cfg != null && cfg.getBoolean("database.enabled", false);
        String rawType = cfg == null ? "mysql" : cfg.getString("database.type", "mysql").trim().toLowerCase(Locale.ROOT);
        String customUrl = cfg == null ? "" : cfg.getString("database.jdbc-url", "").trim();
        String host = cfg == null ? "localhost" : cfg.getString("database.host", "localhost").trim();
        int port = cfg == null ? 3306 : Math.max(1, Math.min(65535, cfg.getInt("database.port", 3306)));
        String dbName = cfg == null ? "greenattack" : cfg.getString("database.name", "greenattack").trim();
        String user = cfg == null ? "" : cfg.getString("database.user", "");
        String password = cfg == null ? "" : cfg.getString("database.password", "");
        String rawPrefix = cfg == null ? "ga_" : cfg.getString("database.table-prefix", "ga_");
        String prefix = rawPrefix == null ? "ga_" : rawPrefix.replaceAll("[^A-Za-z0-9_]", "");
        if (prefix.isEmpty()) prefix = "ga_";
        int pollSec = cfg == null ? 1 : Math.max(1, Math.min(300, cfg.getInt("database.poll-interval-seconds", 1)));
        long leaseTtlMs = Math.max(30_000L, pollSec * 4_000L);

        boolean mariadb;
        String jdbcUrl = "";
        String displayTarget = "";
        if (!customUrl.isEmpty()) {
            jdbcUrl = customUrl;
            mariadb = customUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:mariadb:");
            displayTarget = "(jdbc-url)";
        } else {
            mariadb = "mariadb".equals(rawType);
            if (!host.isEmpty() && !dbName.isEmpty()) {
                String base = (mariadb ? "jdbc:mariadb://" : "jdbc:mysql://") + host + ":" + port + "/" + dbName;
                jdbcUrl = base + (mariadb
                        ? "?connectTimeout=5000&socketTimeout=10000"
                        : "?connectTimeout=5000&socketTimeout=10000&characterEncoding=UTF-8");
                displayTarget = host + ":" + port + "/" + dbName;
            }
        }
        String driverClass = mariadb ? "org.mariadb.jdbc.Driver" : "com.mysql.cj.jdbc.Driver";
        return new DbSettings(enabled, mariadb, jdbcUrl, user, password, prefix, driverClass, displayTarget, pollSec, leaseTtlMs);
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception ex) {
            return Integer.toHexString(Objects.hashCode(input));
        }
    }

    private static String encodeRecentCsv(List<Material> recent) {
        if (recent == null || recent.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Material m : recent) {
            if (m == null) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(m.name());
        }
        return sb.toString();
    }

    private static List<Material> decodeRecentCsv(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        List<Material> out = new ArrayList<>();
        for (String part : csv.split(",")) {
            Material m = Material.matchMaterial(part.trim());
            if (m != null) out.add(m);
        }
        return out;
    }

    public static final class JdbcMetaSyncStore implements MetaSyncStore {
        private static final String LOCK_KEY = "primary_webhook";
        private final DbSettings settings;
        private final String stateTable;
        private final String lockTable;
        private volatile boolean tablesReady;

        public JdbcMetaSyncStore(DbSettings settings) {
            this.settings = Objects.requireNonNull(settings);
            this.stateTable = settings.tablePrefix() + "geldmeta_state";
            this.lockTable = settings.tablePrefix() + "geldmeta_webhook_lock";
        }

        private Connection openConnection() throws SQLException {
            try {
                Class.forName(this.settings.driverClass());
            } catch (ClassNotFoundException ex) {
                throw new SQLException("JDBC-Treiber nicht gefunden: " + this.settings.driverClass(), ex);
            }
            Connection conn = ResilientJdbc.getConnection(this.settings.jdbcUrl(), this.settings.user(), this.settings.password());
            if (!this.tablesReady) {
                try (Statement st = conn.createStatement()) {
                    st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + this.stateTable + "` ("
                            + "id TINYINT NOT NULL PRIMARY KEY,"
                            + "version BIGINT NOT NULL DEFAULT 0,"
                            + "material VARCHAR(64) NULL,"
                            + "display_name VARCHAR(128) NULL,"
                            + "multiplier DOUBLE NOT NULL DEFAULT 1.0,"
                            + "started_at BIGINT NOT NULL DEFAULT 0,"
                            + "ends_at BIGINT NOT NULL DEFAULT 0,"
                            + "cooldown_until BIGINT NOT NULL DEFAULT 0,"
                            + "paused TINYINT(1) NOT NULL DEFAULT 0,"
                            + "recent_csv TEXT NULL,"
                            + "discord_message_id VARCHAR(64) NULL,"
                            + "updated_by VARCHAR(64) NULL,"
                            + "updated_at BIGINT NOT NULL DEFAULT 0"
                            + ")");
                    // Bestehende v5.4.3-Tabellen nahtlos um cooldown_until erweitern
                    try {
                        st.executeUpdate("ALTER TABLE `" + this.stateTable + "` ADD COLUMN cooldown_until BIGINT NOT NULL DEFAULT 0");
                    } catch (SQLException ignored) {}
                    st.executeUpdate("INSERT IGNORE INTO `" + this.stateTable + "` (id, version) VALUES (1, 0)");
                    st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + this.lockTable + "` ("
                            + "lock_key VARCHAR(32) NOT NULL PRIMARY KEY,"
                            + "owner_server_id VARCHAR(64) NOT NULL,"
                            + "owner_label VARCHAR(64) NOT NULL,"
                            + "webhook_hash VARCHAR(64) NOT NULL,"
                            + "heartbeat_at BIGINT NOT NULL,"
                            + "last_sent_version BIGINT NOT NULL DEFAULT 0"
                            + ")");
                }
                this.tablesReady = true;
            }
            return conn;
        }

        @Override
        public SyncedState loadState() throws SQLException {
            try (Connection conn = openConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "SELECT version, material, display_name, multiplier, started_at, ends_at, cooldown_until, paused, recent_csv, discord_message_id, updated_by, "
                                 + "(UNIX_TIMESTAMP() * 1000) AS db_now "
                                 + "FROM `" + this.stateTable + "` WHERE id = 1");
                 ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new SyncedState(0L, null, 0L, false, List.of(), "", "", System.currentTimeMillis());
                }
                long version = rs.getLong("version");
                String matName = rs.getString("material");
                String displayName = rs.getString("display_name");
                double mult = rs.getDouble("multiplier");
                long startedAt = rs.getLong("started_at");
                long endsAt = rs.getLong("ends_at");
                long cooldownUntil = Math.max(0L, rs.getLong("cooldown_until"));
                boolean isPaused = rs.getBoolean("paused");
                List<Material> recent = decodeRecentCsv(rs.getString("recent_csv"));
                String msgId = rs.getString("discord_message_id");
                String updatedBy = rs.getString("updated_by");
                long dbNow = rs.getLong("db_now");
                if (dbNow <= 0L) dbNow = System.currentTimeMillis();

                ActiveMeta meta = null;
                if (matName != null && !matName.isBlank()) {
                    Material m = Material.matchMaterial(matName);
                    if (m != null && mult > 1.0 && endsAt > 0L) {
                        String safeDisplay = (displayName == null || displayName.isBlank()) ? prettifyMaterialName(m) : displayName;
                        meta = new ActiveMeta(m, safeDisplay, mult, startedAt, endsAt);
                    }
                }
                return new SyncedState(version, meta, cooldownUntil, isPaused, recent, msgId == null ? "" : msgId, updatedBy == null ? "" : updatedBy, dbNow);
            }
        }

        @Override
        public boolean tryCompareAndSetState(long expectedVersion, SyncedState nextState) throws SQLException {
            try (Connection conn = openConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "UPDATE `" + this.stateTable + "` SET version = version + 1, material = ?, display_name = ?, multiplier = ?, "
                                 + "started_at = ?, ends_at = ?, cooldown_until = ?, paused = ?, recent_csv = ?, updated_by = ?, updated_at = ? "
                                 + "WHERE id = 1 AND version = ?")) {
                bindStateParams(ps, nextState);
                ps.setLong(11, expectedVersion);
                return ps.executeUpdate() == 1;
            }
        }

        @Override
        public long forceSetState(SyncedState nextState) throws SQLException {
            try (Connection conn = openConnection()) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE `" + this.stateTable + "` SET version = version + 1, material = ?, display_name = ?, multiplier = ?, "
                                + "started_at = ?, ends_at = ?, cooldown_until = ?, paused = ?, recent_csv = ?, updated_by = ?, updated_at = ? "
                                + "WHERE id = 1")) {
                    bindStateParams(ps, nextState);
                    ps.executeUpdate();
                }
                try (PreparedStatement sel = conn.prepareStatement("SELECT version FROM `" + this.stateTable + "` WHERE id = 1");
                     ResultSet rs = sel.executeQuery()) {
                    return rs.next() ? rs.getLong("version") : 1L;
                }
            }
        }

        private static void bindStateParams(PreparedStatement ps, SyncedState nextState) throws SQLException {
            ActiveMeta meta = nextState.activeMeta();
            if (meta != null) {
                ps.setString(1, meta.material().name());
                ps.setString(2, meta.displayName());
                ps.setDouble(3, meta.multiplier());
                ps.setLong(4, meta.startedAtMillis());
                ps.setLong(5, meta.endsAtMillis());
            } else {
                ps.setString(1, null);
                ps.setString(2, null);
                ps.setDouble(3, 1.0);
                ps.setLong(4, 0L);
                ps.setLong(5, 0L);
            }
            ps.setLong(6, Math.max(0L, nextState.cooldownUntilMillis()));
            ps.setBoolean(7, nextState.paused());
            ps.setString(8, encodeRecentCsv(nextState.recent()));
            ps.setString(9, nextState.updatedBy() == null ? "" : nextState.updatedBy());
            ps.setLong(10, System.currentTimeMillis());
        }

        @Override
        public void updateDiscordMessageId(String messageId) throws SQLException {
            try (Connection conn = openConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "UPDATE `" + this.stateTable + "` SET discord_message_id = ? WHERE id = 1")) {
                ps.setString(1, messageId == null ? "" : messageId);
                ps.executeUpdate();
            }
        }

        @Override
        public WebhookLockDecision tryAcquireOrRenewWebhookLock(String serverId, String serverLabel, String webhookHash, long nowMillis, long leaseTtlMillis) throws SQLException {
            long staleBefore = nowMillis - Math.max(5_000L, leaseTtlMillis);
            try (Connection conn = openConnection()) {
                try (PreparedStatement upd = conn.prepareStatement(
                        "UPDATE `" + this.lockTable + "` SET owner_server_id = ?, owner_label = ?, webhook_hash = ?, heartbeat_at = ? "
                                + "WHERE lock_key = ? AND (owner_server_id = ? OR owner_server_id = '' OR heartbeat_at < ?)")) {
                    upd.setString(1, serverId);
                    upd.setString(2, serverLabel);
                    upd.setString(3, webhookHash);
                    upd.setLong(4, nowMillis);
                    upd.setString(5, LOCK_KEY);
                    upd.setString(6, serverId);
                    upd.setLong(7, staleBefore);
                    if (upd.executeUpdate() == 1) {
                        return readLockRow(conn, serverId);
                    }
                }
                try (PreparedStatement ins = conn.prepareStatement(
                        "INSERT IGNORE INTO `" + this.lockTable + "` (lock_key, owner_server_id, owner_label, webhook_hash, heartbeat_at, last_sent_version) "
                                + "VALUES (?, ?, ?, ?, ?, 0)")) {
                    ins.setString(1, LOCK_KEY);
                    ins.setString(2, serverId);
                    ins.setString(3, serverLabel);
                    ins.setString(4, webhookHash);
                    ins.setLong(5, nowMillis);
                    if (ins.executeUpdate() == 1) {
                        return new WebhookLockDecision(true, serverId, serverLabel, 0L);
                    }
                }
                return readLockRow(conn, serverId);
            }
        }

        private WebhookLockDecision readLockRow(Connection conn, String requesterId) throws SQLException {
            try (PreparedStatement sel = conn.prepareStatement(
                    "SELECT owner_server_id, owner_label, last_sent_version FROM `" + this.lockTable + "` WHERE lock_key = ?")) {
                sel.setString(1, LOCK_KEY);
                try (ResultSet rs = sel.executeQuery()) {
                    if (!rs.next()) {
                        return new WebhookLockDecision(false, "", "", 0L);
                    }
                    String ownerId = rs.getString("owner_server_id");
                    String ownerLabel = rs.getString("owner_label");
                    long lastSent = rs.getLong("last_sent_version");
                    return new WebhookLockDecision(requesterId.equals(ownerId), ownerId, ownerLabel, lastSent);
                }
            }
        }

        @Override
        public void releaseWebhookLock(String serverId) throws SQLException {
            // Niemals die Zeile loeschen, damit last_sent_version bei /plugman reload oder Neustarts erhalten bleibt!
            try (Connection conn = openConnection();
                 PreparedStatement upd = conn.prepareStatement(
                         "UPDATE `" + this.lockTable + "` SET owner_server_id = '', owner_label = '', heartbeat_at = 0 "
                                 + "WHERE lock_key = ? AND owner_server_id = ?")) {
                upd.setString(1, LOCK_KEY);
                upd.setString(2, serverId);
                upd.executeUpdate();
            }
        }

        @Override
        public boolean tryClaimWebhookDelivery(String serverId, long version) throws SQLException {
            try (Connection conn = openConnection();
                 PreparedStatement upd = conn.prepareStatement(
                         "UPDATE `" + this.lockTable + "` SET last_sent_version = ? "
                                 + "WHERE lock_key = ? AND owner_server_id = ? AND last_sent_version < ?")) {
                upd.setLong(1, version);
                upd.setString(2, LOCK_KEY);
                upd.setString(3, serverId);
                upd.setLong(4, version);
                return upd.executeUpdate() == 1;
            }
        }
    }

    /** Thread-sicherer In-Memory-Store mit identischer Semantik wie JdbcMetaSyncStore für Unit-Tests. */
    public static final class InMemoryMetaSyncStore implements MetaSyncStore {
        private SyncedState state = new SyncedState(0L, null, 0L, false, List.of(), "", "");
        private String lockOwnerId;
        private String lockOwnerLabel;
        private String lockWebhookHash;
        private long lockHeartbeatAt;
        private long lockLastSentVersion;

        @Override
        public synchronized SyncedState loadState() {
            return this.state;
        }

        @Override
        public synchronized boolean tryCompareAndSetState(long expectedVersion, SyncedState nextState) {
            if (this.state.version() != expectedVersion) {
                return false;
            }
            this.state = new SyncedState(
                    expectedVersion + 1L,
                    nextState.activeMeta(),
                    Math.max(0L, nextState.cooldownUntilMillis()),
                    nextState.paused(),
                    nextState.recent() == null ? List.of() : List.copyOf(nextState.recent()),
                    this.state.discordMessageId(),
                    nextState.updatedBy()
            );
            return true;
        }

        @Override
        public synchronized long forceSetState(SyncedState nextState) {
            long nextVersion = this.state.version() + 1L;
            this.state = new SyncedState(
                    nextVersion,
                    nextState.activeMeta(),
                    Math.max(0L, nextState.cooldownUntilMillis()),
                    nextState.paused(),
                    nextState.recent() == null ? List.of() : List.copyOf(nextState.recent()),
                    this.state.discordMessageId(),
                    nextState.updatedBy()
            );
            return nextVersion;
        }

        @Override
        public synchronized void updateDiscordMessageId(String messageId) {
            this.state = new SyncedState(
                    this.state.version(),
                    this.state.activeMeta(),
                    this.state.cooldownUntilMillis(),
                    this.state.paused(),
                    this.state.recent(),
                    messageId == null ? "" : messageId,
                    this.state.updatedBy()
            );
        }

        @Override
        public synchronized WebhookLockDecision tryAcquireOrRenewWebhookLock(String serverId, String serverLabel, String webhookHash, long nowMillis, long leaseTtlMillis) {
            long staleBefore = nowMillis - Math.max(5_000L, leaseTtlMillis);
            if (this.lockOwnerId == null || this.lockOwnerId.equals(serverId) || this.lockHeartbeatAt < staleBefore) {
                this.lockOwnerId = serverId;
                this.lockOwnerLabel = serverLabel;
                this.lockWebhookHash = webhookHash;
                this.lockHeartbeatAt = nowMillis;
                return new WebhookLockDecision(true, this.lockOwnerId, this.lockOwnerLabel, this.lockLastSentVersion);
            }
            return new WebhookLockDecision(false, this.lockOwnerId, this.lockOwnerLabel, this.lockLastSentVersion);
        }

        @Override
        public synchronized void releaseWebhookLock(String serverId) {
            if (this.lockOwnerId != null && this.lockOwnerId.equals(serverId)) {
                this.lockOwnerId = null;
                this.lockOwnerLabel = null;
                this.lockWebhookHash = null;
                this.lockHeartbeatAt = 0L;
            }
        }

        @Override
        public synchronized boolean tryClaimWebhookDelivery(String serverId, long version) {
            if (this.lockOwnerId != null && this.lockOwnerId.equals(serverId) && this.lockLastSentVersion < version) {
                this.lockLastSentVersion = version;
                return true;
            }
            return false;
        }
    }
}
