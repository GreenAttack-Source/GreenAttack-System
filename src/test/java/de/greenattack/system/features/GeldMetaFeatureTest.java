package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class GeldMetaFeatureTest {

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (this.server != null) {
            this.server.stop(0);
            this.server = null;
        }
    }

    @Test
    void defaultConfigHasSafeDefaultsAndNoPrivateUrls() {
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(
                Path.of("src", "main", "resources", "features", "geldmeta", "config.yml").toFile()
        );
        assertTrue(cfg.getBoolean("enabled", false));
        assertEquals("market", cfg.getString("rotation.pool-mode"));
        assertEquals(60, cfg.getInt("rotation.duration-minutes"));
        assertEquals(0, cfg.getInt("rotation.cooldown-minutes"));
        assertEquals("block-buy", cfg.getString("bonus.arbitrage-protection"));
        assertFalse(cfg.getBoolean("discord.enabled", true));
        assertEquals("", cfg.getString("discord.webhook-url"));
        assertEquals("post", cfg.getString("discord.mode"));
    }

    @Test
    void arbitrageProtectionPreventsInfiniteMoneyExploit() {
        // Normaler Verkaufspreis = 35.0, Normaler Kaufpreis = 100.0, Meta = 4.0x -> 140.0 > 100.0!
        double blockBuySell = GeldMetaFeature.applySellMeta(35.0, 4.0, 100.0, GeldMetaFeature.ArbitrageProtection.BLOCK_BUY, 2);
        assertEquals(140.0, blockBuySell, 0.001);

        // CAP_BELOW_BUY deckelt knapp unter dem Kaufpreis (99.99)
        double cappedSell = GeldMetaFeature.applySellMeta(35.0, 4.0, 100.0, GeldMetaFeature.ArbitrageProtection.CAP_BELOW_BUY, 2);
        assertEquals(99.99, cappedSell, 0.001);

        // SCALE_BUY erhöht den Kaufpreis proportional mit (400.0), sodass Verkauf (140.0) darunter bleibt
        double scaledBuy = GeldMetaFeature.applyBuyMeta(100.0, 4.0, GeldMetaFeature.ArbitrageProtection.SCALE_BUY, 2);
        assertEquals(400.0, scaledBuy, 0.001);
        assertTrue(blockBuySell < scaledBuy);

        // BLOCK_BUY lässt Kaufpreis unverändert (Kauf ist stattdessen im Markt blockiert)
        assertEquals(100.0, GeldMetaFeature.applyBuyMeta(100.0, 4.0, GeldMetaFeature.ArbitrageProtection.BLOCK_BUY, 2), 0.001);
    }

    @Test
    void rotationAvoidsRecentRepeatsAndRespectsStepMultiplier() {
        List<GeldMetaFeature.PoolEntry> pool = List.of(
                new GeldMetaFeature.PoolEntry(Material.DIAMOND, 2.0, 10, "Diamant"),
                new GeldMetaFeature.PoolEntry(Material.OAK_LOG, 2.5, 10, "Eichenstamm"),
                new GeldMetaFeature.PoolEntry(Material.SUGAR_CANE, 2.0, 10, "Zuckerrohr"),
                new GeldMetaFeature.PoolEntry(Material.COBBLESTONE, 3.0, 10, "Bruchstein")
        );
        List<Material> recent = List.of(Material.DIAMOND, Material.OAK_LOG, Material.SUGAR_CANE);
        Random rng = new Random(42L);
        for (int i = 0; i < 20; i++) {
            GeldMetaFeature.PoolEntry picked = GeldMetaFeature.pickNextCandidate(pool, recent, 3, rng);
            assertNotNull(picked);
            assertEquals(Material.COBBLESTONE, picked.material());
        }

        // Multiplikator mit Schrittweite 0.25 liegt immer im Bereich [1.5, 2.5]
        for (int i = 0; i < 50; i++) {
            double mult = GeldMetaFeature.pickMultiplier(1.5, 2.5, 0.25, rng);
            assertTrue(mult >= 1.5 && mult <= 2.5, "Out of range: " + mult);
            double steps = (mult - 1.5) / 0.25;
            assertEquals(Math.round(steps), steps, 1e-6);
        }

        assertEquals("2.0", GeldMetaFeature.formatMultiplierValue(2.0));
        assertEquals("2.25", GeldMetaFeature.formatMultiplierValue(2.25));
        assertEquals("1h 15m", GeldMetaFeature.formatDuration(4500L));
        assertEquals("5m 30s", GeldMetaFeature.formatDuration(330L));
        assertEquals(0x2ECC71, GeldMetaFeature.parseHexColor("#2ECC71", 0));
    }

    @Test
    void discordWebhookPostAndEditSingleWorkAgainstHttpServer() throws Exception {
        AtomicReference<String> lastMethod = new AtomicReference<>();
        AtomicReference<String> lastPath = new AtomicReference<>();
        AtomicReference<String> lastQuery = new AtomicReference<>();
        AtomicReference<String> lastBody = new AtomicReference<>();
        AtomicInteger patchCalls = new AtomicInteger();

        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/api/webhooks/123/token", exchange -> {
            lastMethod.set(exchange.getRequestMethod());
            lastPath.set(exchange.getRequestURI().getPath());
            lastQuery.set(exchange.getRequestURI().getQuery());
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if ("PATCH".equalsIgnoreCase(exchange.getRequestMethod())) {
                patchCalls.incrementAndGet();
                if (exchange.getRequestURI().getPath().endsWith("/messages/deleted-id")) {
                    respond(exchange, 404, "{\"message\": \"Unknown Message\"}");
                } else {
                    respond(exchange, 200, "{\"id\": \"msg-999\"}");
                }
            } else {
                respond(exchange, 200, "{\"id\": \"msg-999\"}");
            }
        });
        this.server.start();

        String webhookUrl = "http://127.0.0.1:" + this.server.getAddress().getPort() + "/api/webhooks/123/token";
        GeldMetaFeature.DiscordWebhookClient client = new GeldMetaFeature.DiscordWebhookClient(webhookUrl, 5, null);

        long now = 1_765_900_000_000L;
        GeldMetaFeature.ActiveMeta meta = new GeldMetaFeature.ActiveMeta(Material.DIAMOND, "Diamant", 2.5, now, now + 3_600_000L);
        JsonObject payload = GeldMetaFeature.DiscordWebhookClient.buildActiveMetaPayload(
                "GreenAttack Geld-Meta", "", "987654321", 0x2ECC71,
                "💰 Neue Geld-Meta aktiv!", "Verkaufe jetzt **Diamant** für **2.5x**!",
                "GreenAttack-System • Geld-Meta", "", meta, "210,00 $", "525,00 $"
        );

        // 1) post-Modus
        GeldMetaFeature.WebhookResult postRes = client.sendOrEditAsync(payload, false, "").get(5, TimeUnit.SECONDS);
        assertTrue(postRes.ok());
        assertEquals("POST", lastMethod.get());
        JsonObject sent = JsonParser.parseString(lastBody.get()).getAsJsonObject();
        assertEquals("<@&987654321>", sent.get("content").getAsString());
        JsonArray embeds = sent.getAsJsonArray("embeds");
        assertEquals(1, embeds.size());
        JsonObject embed = embeds.get(0).getAsJsonObject();
        assertEquals(0x2ECC71, embed.get("color").getAsInt());
        assertEquals(4, embed.getAsJsonArray("fields").size());
        assertTrue(embed.getAsJsonArray("fields").get(3).getAsJsonObject().get("value").getAsString().contains("<t:"));

        // 2) edit-single beim ersten Mal (ohne ID -> POST ?wait=true liefert msg-999)
        GeldMetaFeature.WebhookResult firstEdit = client.sendOrEditAsync(payload, true, "").get(5, TimeUnit.SECONDS);
        assertTrue(firstEdit.ok());
        assertEquals("msg-999", firstEdit.messageId());
        assertEquals("wait=true", lastQuery.get());

        // 3) edit-single mit vorhandener ID -> PATCH /messages/msg-999
        GeldMetaFeature.WebhookResult patched = client.sendOrEditAsync(payload, true, "msg-999").get(5, TimeUnit.SECONDS);
        assertTrue(patched.ok());
        assertEquals("PATCH", lastMethod.get());
        assertTrue(lastPath.get().endsWith("/messages/msg-999"));
        assertEquals(1, patchCalls.get());

        // 4) edit-single mit gelöschter Nachricht (404) -> automatischer Fallback auf POST ?wait=true
        GeldMetaFeature.WebhookResult recreated = client.sendOrEditAsync(payload, true, "deleted-id").get(5, TimeUnit.SECONDS);
        assertTrue(recreated.ok());
        assertEquals("POST", lastMethod.get());
        assertEquals("msg-999", recreated.messageId());
        assertNotEquals(1, patchCalls.get());
    }

    @Test
    void rendersItemsAndBlocksAsClientTranslatableComponents() {
        String oakKey = FeatureModule.translationKeyFor(Material.OAK_LOG);
        String diamondKey = FeatureModule.translationKeyFor(Material.DIAMOND);
        assertTrue(oakKey.endsWith(".minecraft.oak_log"), "Unexpected key: " + oakKey);
        assertTrue(diamondKey.endsWith(".minecraft.diamond"), "Unexpected key: " + diamondKey);

        Component chat = FeatureModule.renderLegacyWithMaterial("&aDu hast &e64x %item% &averkauft.", Material.OAK_LOG);
        assertTrue(containsTranslatableKey(chat, oakKey), "Expected " + oakKey + " in " + chat);

        Component lore = FeatureModule.renderGuiLoreWithMaterial("&6&l✦ Geld-Meta: &e&l%item%", Material.DIAMOND);
        assertEquals(TextDecoration.State.FALSE, lore.decoration(TextDecoration.ITALIC));
        assertTrue(containsTranslatableKey(lore, diamondKey), "Expected " + diamondKey + " in " + lore);
    }

    @Test
    void sellableUnitValueRejectsZeroNegativeAndRoundedZeroItems() {
        assertFalse(SellFeature.isSellableUnitValue(null, 2));
        assertFalse(SellFeature.isSellableUnitValue(java.math.BigDecimal.ZERO, 2));
        assertFalse(SellFeature.isSellableUnitValue(new java.math.BigDecimal("-1.50"), 2));
        assertFalse(SellFeature.isSellableUnitValue(new java.math.BigDecimal("0.004"), 2));
        assertTrue(SellFeature.isSellableUnitValue(new java.math.BigDecimal("0.005"), 2));
        assertTrue(SellFeature.isSellableUnitValue(new java.math.BigDecimal("0.05"), 2));
    }

    @Test
    void databaseSettingsSupportMysqlMariadbAndSafePrefixes() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("database.enabled", true);
        cfg.set("database.type", "mariadb");
        cfg.set("database.host", "db.example.local");
        cfg.set("database.port", 3307);
        cfg.set("database.name", "meta_db");
        cfg.set("database.table-prefix", "ga-meta;DROP TABLE");
        cfg.set("database.poll-interval-seconds", 5);

        GeldMetaFeature.DbSettings settings = GeldMetaFeature.parseDbSettings(cfg);
        assertTrue(settings.enabled());
        assertTrue(settings.mariadb());
        assertEquals("org.mariadb.jdbc.Driver", settings.driverClass());
        assertTrue(settings.jdbcUrl().startsWith("jdbc:mariadb://db.example.local:3307/meta_db"));
        assertEquals("gametaDROPTABLE", settings.tablePrefix());
        assertEquals(30_000L, settings.leaseTtlMillis());
        assertEquals(64, GeldMetaFeature.sha256Hex("https://discord.com/api/webhooks/1/abc").length());
    }

    @Test
    void sharedStorePreventsSplitRotationAndBlocksSecondServerWebhook() {
        GeldMetaFeature.InMemoryMetaSyncStore shared = new GeldMetaFeature.InMemoryMetaSyncStore();
        long now = 1_766_000_000_000L;
        long ttl = 30_000L;
        String hash = GeldMetaFeature.sha256Hex("https://discord.com/api/webhooks/123/secret");

        // 1) Zwei Server versuchen gleichzeitig bei Version 0 zu rotieren -> nur EINER gewinnt!
        GeldMetaFeature.ActiveMeta smpPick = new GeldMetaFeature.ActiveMeta(Material.DIAMOND, "Diamant", 2.0, now, now + 3_600_000L);
        GeldMetaFeature.ActiveMeta lobbyPick = new GeldMetaFeature.ActiveMeta(Material.OAK_LOG, "Eichenstamm", 2.5, now, now + 3_600_000L);
        assertTrue(shared.tryCompareAndSetState(0L, new GeldMetaFeature.SyncedState(1L, smpPick, 0L, false, List.of(Material.DIAMOND), "", "smp")));
        assertFalse(shared.tryCompareAndSetState(0L, new GeldMetaFeature.SyncedState(1L, lobbyPick, 0L, false, List.of(Material.OAK_LOG), "", "lobby")));

        GeldMetaFeature.SyncedState synced = shared.loadState();
        assertEquals(1L, synced.version());
        assertEquals(Material.DIAMOND, synced.activeMeta().material());

        // 2) Server "smp" aktiviert discord.enabled: true -> erhält Webhook-Lock
        GeldMetaFeature.WebhookLockDecision smpLock = shared.tryAcquireOrRenewWebhookLock("uuid-smp", "smp", hash, now, ttl);
        assertTrue(smpLock.granted());
        assertEquals("smp", smpLock.ownerLabel());

        // 3) Server "lobby" hat AUCH discord.enabled: true -> wird BLOCKIERT und erkennt Owner "smp"
        GeldMetaFeature.WebhookLockDecision lobbyLock = shared.tryAcquireOrRenewWebhookLock("uuid-lobby", "lobby", hash, now + 5_000L, ttl);
        assertFalse(lobbyLock.granted());
        assertEquals("smp", lobbyLock.ownerLabel());

        // 4) Zustellung für Version 1 darf nur genau EINMAL durch den Owner ("smp") erfolgen
        assertFalse(shared.tryClaimWebhookDelivery("uuid-lobby", 1L));
        assertTrue(shared.tryClaimWebhookDelivery("uuid-smp", 1L));
        assertFalse(shared.tryClaimWebhookDelivery("uuid-smp", 1L)); // kein Doppel-Post!

        // 5) "lobby" (z. B. mit discord.enabled: false) triggert /geldmeta next -> Version 2 in DB, "smp" liefert genau einmal aus
        long v2 = shared.forceSetState(new GeldMetaFeature.SyncedState(0L, lobbyPick, 0L, false, List.of(Material.DIAMOND, Material.OAK_LOG), "", "lobby"));
        assertEquals(2L, v2);
        assertFalse(shared.tryClaimWebhookDelivery("uuid-lobby", v2));
        assertTrue(shared.tryClaimWebhookDelivery("uuid-smp", v2));

        // 6) "smp" stellt auf discord.enabled: false um -> gibt Lock frei -> "lobby" kann sauber übernehmen
        shared.releaseWebhookLock("uuid-smp");
        GeldMetaFeature.WebhookLockDecision takeover = shared.tryAcquireOrRenewWebhookLock("uuid-lobby", "lobby", hash, now + 10_000L, ttl);
        assertTrue(takeover.granted());
        assertEquals("lobby", takeover.ownerLabel());

        // 7) Crash-Failover: wenn "lobby" > TTL keinen Heartbeat mehr sendet, darf "smp" übernehmen
        GeldMetaFeature.WebhookLockDecision crashFailover = shared.tryAcquireOrRenewWebhookLock("uuid-smp", "smp", hash, now + 10_000L + ttl + 1_000L, ttl);
        assertTrue(crashFailover.granted());
        assertEquals("smp", crashFailover.ownerLabel());
    }

    @Test
    void postMetaCooldownComputesSyncsAndRendersDiscordCountdown() {
        long metaEnds = 1_766_000_000_000L;
        assertEquals(0L, GeldMetaFeature.computeCooldownEndMillis(metaEnds, 0));
        long cdEnd = GeldMetaFeature.computeCooldownEndMillis(metaEnds, 15);
        assertEquals(metaEnds + 900_000L, cdEnd);
        assertTrue(GeldMetaFeature.isInCooldown(cdEnd, metaEnds + 1_000L));
        assertFalse(GeldMetaFeature.isInCooldown(cdEnd, cdEnd));
        assertFalse(GeldMetaFeature.isInCooldown(cdEnd, cdEnd + 1_000L));

        GeldMetaFeature.InMemoryMetaSyncStore store = new GeldMetaFeature.InMemoryMetaSyncStore();
        assertTrue(store.tryCompareAndSetState(0L, new GeldMetaFeature.SyncedState(1L, null, cdEnd, false, List.of(Material.DIAMOND), "", "smp")));
        GeldMetaFeature.SyncedState loaded = store.loadState();
        assertEquals(cdEnd, loaded.cooldownUntilMillis());
        assertEquals(null, loaded.activeMeta());

        JsonObject stoppedWithCd = GeldMetaFeature.DiscordWebhookClient.buildStoppedPayload(
                "GreenAttack Geld-Meta", "", 0x95A5A6, "⏳ Cooldown", "Pause", "Footer", cdEnd
        );
        JsonObject embed = stoppedWithCd.getAsJsonArray("embeds").get(0).getAsJsonObject();
        assertTrue(embed.has("fields"));
        String fieldVal = embed.getAsJsonArray("fields").get(0).getAsJsonObject().get("value").getAsString();
        assertTrue(fieldVal.contains("<t:" + (cdEnd / 1000L) + ":R>"), "Expected Discord relative timestamp in " + fieldVal);

        JsonObject stoppedNoCd = GeldMetaFeature.DiscordWebhookClient.buildStoppedPayload(
                "GreenAttack Geld-Meta", "", 0x95A5A6, "⏸️ Pausiert", "Pause", "Footer", 0L
        );
        assertFalse(stoppedNoCd.getAsJsonArray("embeds").get(0).getAsJsonObject().has("fields"));
    }

    @Test
    void proxySyncForwardPayloadEncodesBungeeCordAllSubchannelAndVersion() throws Exception {
        byte[] payload = GeldMetaFeature.buildProxySyncForwardPayload(42L);
        assertTrue(payload.length > 0);
        try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(payload))) {
            assertEquals("Forward", in.readUTF());
            assertEquals("ALL", in.readUTF());
            assertEquals(GeldMetaFeature.PROXY_SUBCHANNEL, in.readUTF());
            assertEquals(8, in.readShort());
            assertEquals(42L, in.readLong());
        }
    }

    @Test
    void webhookLockReleasePreservesLastSentVersionAcrossReloads() throws Exception {
        GeldMetaFeature.InMemoryMetaSyncStore store = new GeldMetaFeature.InMemoryMetaSyncStore();
        long now = System.currentTimeMillis();
        GeldMetaFeature.WebhookLockDecision acquired = store.tryAcquireOrRenewWebhookLock("smp-1", "SMP", "hash1", now, 90_000L);
        assertTrue(acquired.granted());
        assertEquals(0L, acquired.lastSentVersion());

        // Version 7 einmalig beanspruchen (wie beim Senden einer neuen Geld-Meta)
        assertTrue(store.tryClaimWebhookDelivery("smp-1", 7L));

        // PlugMan reload / Neustart -> releaseWebhookLock darf last_sent_version NICHT loeschen!
        store.releaseWebhookLock("smp-1");
        GeldMetaFeature.WebhookLockDecision reacquired = store.tryAcquireOrRenewWebhookLock("smp-1", "SMP", "hash1", now + 1000L, 90_000L);
        assertTrue(reacquired.granted());
        assertEquals(7L, reacquired.lastSentVersion());
        assertFalse(store.tryClaimWebhookDelivery("smp-1", 7L), "Dieselbe Version darf nach Reload nicht erneut gesendet werden.");
        assertTrue(store.tryClaimWebhookDelivery("smp-1", 8L), "Erst eine neue Version darf wieder gesendet werden.");

        // Sicherstellen, dass JdbcMetaSyncStore.releaseWebhookLock die Lock-Zeile per UPDATE freigibt und nicht per DELETE loescht
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/de/greenattack/system/features/GeldMetaFeature.java"
        ));
        int relIdx = source.indexOf("public void releaseWebhookLock(");
        assertTrue(relIdx > 0);
        String releaseBlock = source.substring(relIdx, Math.min(source.length(), relIdx + 500));
        assertFalse(releaseBlock.contains("DELETE FROM"), "releaseWebhookLock darf die Lock-Zeile nicht loeschen!");
        assertTrue(releaseBlock.contains("UPDATE `"), "releaseWebhookLock muss die Lock-Zeile per UPDATE freigeben.");
    }

    @Test
    void translatesAllMarketMaterialsToGermanAndSupportsDeEnWebhookPayloads() {
        org.bukkit.configuration.file.YamlConfiguration marketCfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                java.nio.file.Path.of("src", "main", "resources", "features", "market", "config.yml").toFile()
        );
        org.bukkit.configuration.ConfigurationSection categories = marketCfg.getConfigurationSection("categories");
        assertNotNull(categories);
        java.util.List<String> missingDe = new java.util.ArrayList<>();
        int checked = 0;
        for (String catId : categories.getKeys(false)) {
            org.bukkit.configuration.ConfigurationSection items = categories.getConfigurationSection(catId + ".items");
            if (items == null) continue;
            for (String matName : items.getKeys(false)) {
                checked++;
                if (!GermanMaterialNames.hasExplicitGermanName(matName)) {
                    missingDe.add(matName);
                }
            }
        }
        assertTrue(checked >= 170);
        assertTrue(missingDe.isEmpty(), "Fehlende deutsche Uebersetzungen fuer Markt-Materialien: " + missingDe);

        assertEquals("Fichtenstamm", GermanMaterialNames.translate(Material.SPRUCE_LOG, "de"));
        assertEquals("Spruce Log", GermanMaterialNames.translate(Material.SPRUCE_LOG, "en"));
        assertEquals("Bruchtiefenschiefer", GermanMaterialNames.translate(Material.COBBLED_DEEPSLATE, "de"));
        assertEquals("Cobbled Deepslate", GermanMaterialNames.translate(Material.COBBLED_DEEPSLATE, "en"));
        assertEquals("Eichenholzbretter", GermanMaterialNames.translate(Material.OAK_PLANKS, "de"));

        // Embed-Payload Deutsch vs Englisch pruefen
        long now = System.currentTimeMillis();
        GeldMetaFeature.ActiveMeta meta = new GeldMetaFeature.ActiveMeta(
                Material.SPRUCE_LOG, "Spruce Log", 2.0, now, now + 3_600_000L
        );

        JsonObject dePayload = GeldMetaFeature.DiscordWebhookClient.buildActiveMetaPayload(
                "GreenAttack Geld-Meta", "", "", 0x2ECC71,
                "💰 Neue Geld-Meta aktiv!", "Verkaufe jetzt **Fichtenstamm**!", "Footer", "",
                meta, "Fichtenstamm", "10,00 $", "20,00 $", "de"
        );
        JsonArray deFields = dePayload.getAsJsonArray("embeds").get(0).getAsJsonObject().getAsJsonArray("fields");
        assertEquals("**Fichtenstamm**", deFields.get(0).getAsJsonObject().get("value").getAsString());
        assertEquals("💵 Verkaufspreis", deFields.get(2).getAsJsonObject().get("name").getAsString());
        assertEquals("⏳ Endet", deFields.get(3).getAsJsonObject().get("name").getAsString());

        JsonObject enPayload = GeldMetaFeature.DiscordWebhookClient.buildActiveMetaPayload(
                "GreenAttack Money Meta", "", "", 0x2ECC71,
                "💰 New Money Meta Active!", "Sell **Spruce Log**!", "Footer", "",
                meta, "Spruce Log", "10,00 $", "20,00 $", "en"
        );
        JsonArray enFields = enPayload.getAsJsonArray("embeds").get(0).getAsJsonObject().getAsJsonArray("fields");
        assertEquals("**Spruce Log**", enFields.get(0).getAsJsonObject().get("value").getAsString());
        assertEquals("💵 Sell Price", enFields.get(2).getAsJsonObject().get("name").getAsString());
        assertEquals("⏳ Ends", enFields.get(3).getAsJsonObject().get("name").getAsString());

        JsonObject enStopped = GeldMetaFeature.DiscordWebhookClient.buildStoppedPayload(
                "GreenAttack Money Meta", "", 0x95A5A6, "⏸️ Money Meta Paused", "Pause", "Footer", now + 600_000L, "en"
        );
        assertEquals("⏳ Next Money Meta",
                enStopped.getAsJsonArray("embeds").get(0).getAsJsonObject().getAsJsonArray("fields").get(0).getAsJsonObject().get("name").getAsString());

        assertEquals("💰 New Money Meta Active!",
                GeldMetaFeature.localizeDefaultDiscordText("💰 Neue Geld-Meta aktiv!", "💰 Neue Geld-Meta aktiv!", "💰 New Money Meta Active!", "en"));
        assertEquals("Eigener Titel",
                GeldMetaFeature.localizeDefaultDiscordText("Eigener Titel", "💰 Neue Geld-Meta aktiv!", "💰 New Money Meta Active!", "en"));

        org.bukkit.configuration.file.YamlConfiguration gmCfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                java.nio.file.Path.of("src", "main", "resources", "features", "geldmeta", "config.yml").toFile()
        );
        assertEquals("de", gmCfg.getString("discord.language"));
    }

    private static boolean containsTranslatableKey(Component component, String expectedKey) {
        if (component instanceof TranslatableComponent tc && expectedKey.equals(tc.key())) {
            return true;
        }
        for (Component child : component.children()) {
            if (containsTranslatableKey(child, expectedKey)) {
                return true;
            }
        }
        return false;
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
