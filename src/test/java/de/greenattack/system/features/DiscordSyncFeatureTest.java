package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class DiscordSyncFeatureTest {

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (this.server != null) {
            this.server.stop(0);
            this.server = null;
        }
    }

    @Test
    void supportsExactlyPaperMc1_21_11Through26_3() {
        for (String supported : List.of("1.21.11", "26.1", "26.1.1", "26.1.2", "26.2", "26.3", "26.3-rc1")) {
            assertTrue(DiscordSyncFeature.isSupportedMinecraftVersion(supported), "Expected supported: " + supported);
        }
        for (String unsupported : List.of("1.20.4", "1.21.4", "1.21.10", "1.21.12", "1.22.0", "26.0", "26.1.3", "26.2.1", "26.3.1", "26.4", "27.0", "", "  ")) {
            assertFalse(DiscordSyncFeature.isSupportedMinecraftVersion(unsupported), "Expected unsupported: " + unsupported);
        }
        assertFalse(DiscordSyncFeature.isSupportedMinecraftVersion(null));
    }

    @Test
    void normalizesBaseUrlAndGroupsWithMultiRanks() {
        assertEquals("https://api.example.com", DiscordSyncFeature.normalizeBaseUrl("  https://api.example.com///  "));
        assertEquals("", DiscordSyncFeature.normalizeBaseUrl(null));

        DiscordSyncFeature.GroupSnapshot snap = DiscordSyncFeature.normalizeGroups(
                " VIP ",
                List.of("Supporter", "vip", "default", "", "  SUPPORTER  ")
        );
        assertEquals("vip", snap.primaryGroup());
        assertEquals(List.of("supporter", "vip", "default"), snap.groups());

        DiscordSyncFeature.GroupSnapshot fallback = DiscordSyncFeature.normalizeGroups(null, List.of("builder"));
        assertEquals("default", fallback.primaryGroup());
        assertEquals(List.of("builder", "default"), fallback.groups());
    }

    @Test
    void validatesConfigurationGuards() {
        assertFalse(new DiscordSyncFeature.LinkApiClient("https://api.example.com", "CHANGE_ME_SECRET", "smp", "5.3", 5, null).isConfigured());
        assertFalse(new DiscordSyncFeature.LinkApiClient("", "my-secret", "smp", "5.3", 5, null).isConfigured());
        assertFalse(new DiscordSyncFeature.LinkApiClient("ftp://example.com", "my-secret", "smp", "5.3", 5, null).isConfigured());
        assertTrue(new DiscordSyncFeature.LinkApiClient("https://api.example.com/", "my-secret", "smp", "5.3", 5, null).isConfigured());
    }

    @Test
    void warnsLinkedPlayersOnSyncErrorsAndNeverSpamsUnlinkedPlayers() {
        // Normaler erfolgreicher Sync -> keine Warnung
        assertFalse(DiscordSyncFeature.shouldWarnPlayer(
                new DiscordSyncFeature.SimpleApiResponse(true, true, "", 200, true, false, ""), true));
        // Nie verknüpfter Spieler bekommt not_linked -> KEIN Spam
        assertFalse(DiscordSyncFeature.shouldWarnPlayer(
                new DiscordSyncFeature.SimpleApiResponse(false, false, "not_linked", 200, false, false, ""), false));
        // Zuvor verknüpfter Spieler verliert Verbindung (not_linked / linked=false) -> WARNUNG!
        assertTrue(DiscordSyncFeature.shouldWarnPlayer(
                new DiscordSyncFeature.SimpleApiResponse(false, false, "not_linked", 200, false, false, ""), true));
        assertTrue(DiscordSyncFeature.shouldWarnPlayer(
                new DiscordSyncFeature.SimpleApiResponse(true, false, "", 200, false, false, ""), true));
        // Echter Sync-/Discord-Fehler (z. B. member_not_found / relink_required / reason=member_not_found) -> WARNUNG!
        assertTrue(DiscordSyncFeature.shouldWarnPlayer(
                new DiscordSyncFeature.SimpleApiResponse(false, false, "member_not_found", 404), false));
        assertTrue(DiscordSyncFeature.shouldWarnPlayer(
                new DiscordSyncFeature.SimpleApiResponse(true, false, "", 200, true, true, ""), false));
        assertTrue(DiscordSyncFeature.shouldWarnPlayer(
                new DiscordSyncFeature.SimpleApiResponse(true, false, "", 200, true, false, "discord_member_not_found"), false));
    }

    @Test
    void sendsExactApiContractForAllFourEndpoints() throws Exception {
        AtomicReference<String> lastAuth = new AtomicReference<>();
        AtomicReference<String> lastContentType = new AtomicReference<>();
        AtomicReference<String> lastUserAgent = new AtomicReference<>();
        AtomicReference<String> lastBody = new AtomicReference<>();

        UUID playerUuid = UUID.fromString("11111111-2222-3333-4444-555555555555");
        UUID secondUuid = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");

        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/api/link/code", exchange -> {
            capture(exchange, lastAuth, lastContentType, lastUserAgent, lastBody);
            JsonObject req = JsonParser.parseString(lastBody.get()).getAsJsonObject();
            if ("AlreadyLinkedPlayer".equals(req.get("mc_name").getAsString())) {
                respondJson(exchange, 200, "{\"ok\": false, \"error\": \"already_linked\"}");
            } else {
                respondJson(exchange, 200, "{\"ok\": true, \"code\": \"K7P2XM\", \"expires_in\": 300}");
            }
        });
        this.server.createContext("/api/link/unlink", exchange -> {
            capture(exchange, lastAuth, lastContentType, lastUserAgent, lastBody);
            JsonObject req = JsonParser.parseString(lastBody.get()).getAsJsonObject();
            if (secondUuid.toString().equals(req.get("uuid").getAsString())) {
                respondJson(exchange, 200, "{\"ok\": false, \"error\": \"not_linked\"}");
            } else {
                respondJson(exchange, 200, "{\"ok\": true}");
            }
        });
        this.server.createContext("/api/sync/user", exchange -> {
            capture(exchange, lastAuth, lastContentType, lastUserAgent, lastBody);
            respondJson(exchange, 200, "{\"ok\": true, \"changed\": true}");
        });
        this.server.createContext("/api/sync/linked", exchange -> {
            capture(exchange, lastAuth, lastContentType, lastUserAgent, lastBody);
            respondJson(exchange, 200, "{\"ok\": true, \"uuids\": [\"" + playerUuid + "\", \"not-a-uuid\", \"" + secondUuid + "\"]}");
        });
        this.server.start();

        String baseUrl = "http://127.0.0.1:" + this.server.getAddress().getPort() + "/";
        DiscordSyncFeature.LinkApiClient client = new DiscordSyncFeature.LinkApiClient(
                baseUrl, "TOP_SECRET_123", "smp", "5.3", 5, null
        );

        // 1) POST /api/link/code (success)
        DiscordSyncFeature.LinkCodeResponse codeOk = client
                .requestLinkCodeAsync(playerUuid, "Aquvex", "VIP", List.of("VIP", "Supporter", "default"))
                .get(5, TimeUnit.SECONDS);
        assertTrue(codeOk.ok());
        assertEquals("K7P2XM", codeOk.code());
        assertEquals(300, codeOk.expiresInSeconds());
        assertEquals("Bearer TOP_SECRET_123", lastAuth.get());
        assertEquals("application/json", lastContentType.get());
        assertEquals("GreenAttackLink/5.3 (smp)", lastUserAgent.get());
        JsonObject codePayload = JsonParser.parseString(lastBody.get()).getAsJsonObject();
        assertEquals(playerUuid.toString(), codePayload.get("uuid").getAsString());
        assertEquals("Aquvex", codePayload.get("mc_name").getAsString());
        assertEquals("vip", codePayload.get("primary_group").getAsString());
        JsonArray groups = codePayload.getAsJsonArray("groups");
        assertEquals(3, groups.size());
        assertEquals("vip", groups.get(0).getAsString());
        assertEquals("supporter", groups.get(1).getAsString());
        assertEquals("default", groups.get(2).getAsString());

        // 1b) POST /api/link/code (already_linked)
        DiscordSyncFeature.LinkCodeResponse alreadyLinked = client
                .requestLinkCodeAsync(playerUuid, "AlreadyLinkedPlayer", "default", List.of("default"))
                .get(5, TimeUnit.SECONDS);
        assertFalse(alreadyLinked.ok());
        assertEquals("already_linked", alreadyLinked.error());

        // 2) POST /api/link/unlink (ok + not_linked)
        DiscordSyncFeature.SimpleApiResponse unlinkOk = client.requestUnlinkAsync(playerUuid).get(5, TimeUnit.SECONDS);
        assertTrue(unlinkOk.ok());
        JsonObject unlinkPayload = JsonParser.parseString(lastBody.get()).getAsJsonObject();
        assertEquals(playerUuid.toString(), unlinkPayload.get("uuid").getAsString());

        DiscordSyncFeature.SimpleApiResponse unlinkNotLinked = client.requestUnlinkAsync(secondUuid).get(5, TimeUnit.SECONDS);
        assertFalse(unlinkNotLinked.ok());
        assertEquals("not_linked", unlinkNotLinked.error());

        // 3) POST /api/sync/user
        DiscordSyncFeature.SimpleApiResponse syncOk = client
                .syncUserAsync(playerUuid, "Aquvex", "supporter", List.of("vip", "supporter", "default"))
                .get(5, TimeUnit.SECONDS);
        assertTrue(syncOk.ok());
        assertTrue(syncOk.changed());
        JsonObject syncPayload = JsonParser.parseString(lastBody.get()).getAsJsonObject();
        assertEquals("supporter", syncPayload.get("primary_group").getAsString());
        assertNotNull(syncPayload.getAsJsonArray("groups"));

        // 4) GET /api/sync/linked
        DiscordSyncFeature.LinkedUsersResponse linked = client.fetchLinkedUuidsSync();
        assertTrue(linked.ok());
        assertEquals(List.of(playerUuid, secondUuid), linked.uuids());
        assertEquals("Bearer TOP_SECRET_123", lastAuth.get());
        assertEquals("GreenAttackLink/5.3 (smp)", lastUserAgent.get());
    }

    @Test
    void handlesServerErrorsAndInvalidJsonGracefully() throws Exception {
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/api/sync/user", exchange -> respondJson(exchange, 500, "<html>502 Bad Gateway</html>"));
        this.server.createContext("/api/sync/linked", exchange -> respondJson(exchange, 401, "{\"ok\": false, \"error\": \"unauthorized\"}"));
        this.server.start();

        String baseUrl = "http://127.0.0.1:" + this.server.getAddress().getPort();
        DiscordSyncFeature.LinkApiClient client = new DiscordSyncFeature.LinkApiClient(
                baseUrl, "BAD_SECRET", "lobby", "5.3", 5, null
        );

        DiscordSyncFeature.SimpleApiResponse syncErr = client
                .syncUserSync(UUID.randomUUID(), "Test", "default", List.of("default"));
        assertFalse(syncErr.ok());
        assertEquals(500, syncErr.statusCode());
        assertEquals("invalid_json", syncErr.error());

        DiscordSyncFeature.LinkedUsersResponse linkedErr = client.fetchLinkedUuidsSync();
        assertFalse(linkedErr.ok());
        assertEquals(401, linkedErr.statusCode());
        assertEquals("unauthorized", linkedErr.error());
        assertTrue(linkedErr.uuids().isEmpty());
    }

    @Test
    void retriesPeriodicLinkedSyncAutomaticallyAfterDroppedConnection() throws Exception {
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
        UUID linkedId = UUID.randomUUID();

        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/api/sync/linked", exchange -> {
            int n = attempts.incrementAndGet();
            if (n == 1) {
                // Erster Versuch simuliert abgebrochene Keep-Alive-Verbindung -> sofort schliessen
                exchange.close();
                return;
            }
            respondJson(exchange, 200, "{\"ok\": true, \"uuids\": [\"" + linkedId + "\"]}");
        });
        this.server.start();

        String baseUrl = "http://127.0.0.1:" + this.server.getAddress().getPort();
        DiscordSyncFeature.LinkApiClient client = new DiscordSyncFeature.LinkApiClient(
                baseUrl, "SECRET", "smp", "5.6.2", 5, null
        );

        DiscordSyncFeature.LinkedUsersResponse res = client.fetchLinkedUuidsSync();
        assertTrue(res.ok(), "Periodic sync should succeed on automatic retry after stale connection drop");
        assertEquals(List.of(linkedId), res.uuids());
        assertEquals(2, attempts.get());
    }

    private static void capture(
            HttpExchange exchange,
            AtomicReference<String> auth,
            AtomicReference<String> contentType,
            AtomicReference<String> userAgent,
            AtomicReference<String> body
    ) throws IOException {
        auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
        contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
        userAgent.set(exchange.getRequestHeaders().getFirst("User-Agent"));
        body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    }

    private static void respondJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
