package de.greenattack.system;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class UpdateCheckerTest {

    @Test
    void comparesSemanticVersionsAccurately() {
        assertTrue(UpdateChecker.isNewerVersion("v5.5.1", "5.5"));
        assertTrue(UpdateChecker.isNewerVersion("5.6", "5.5"));
        assertTrue(UpdateChecker.isNewerVersion("v5.10", "5.9"));
        assertTrue(UpdateChecker.isNewerVersion("6.0", "5.9.9"));
        assertTrue(UpdateChecker.isNewerVersion("5.5", "5.5-Beta"));

        assertFalse(UpdateChecker.isNewerVersion("v5.5", "5.5"));
        assertFalse(UpdateChecker.isNewerVersion("5.5.0", "5.5"));
        assertFalse(UpdateChecker.isNewerVersion("5.4.5", "5.5"));
        assertFalse(UpdateChecker.isNewerVersion("5.5-Beta", "5.5"));
    }

    @Test
    void parsesGitHubLatestReleaseAndSelectsJarDownloadUrl() {
        String json = """
                {
                  "tag_name": "v5.6",
                  "draft": false,
                  "prerelease": false,
                  "html_url": "https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.6",
                  "assets": [
                    {
                      "name": "GreenAttack-System-5.6-sources.zip",
                      "browser_download_url": "https://github.com/GreenAttack-Source/GreenAttack-System/releases/download/v5.6/GreenAttack-System-5.6-sources.zip"
                    },
                    {
                      "name": "GreenAttack-System-5.6.jar",
                      "browser_download_url": "https://github.com/GreenAttack-Source/GreenAttack-System/releases/download/v5.6/GreenAttack-System-5.6.jar"
                    }
                  ]
                }
                """;
        UpdateChecker.ReleaseInfo info = UpdateChecker.parseLatestReleaseJson(json);
        assertNotNull(info);
        assertEquals("5.6", info.version());
        assertEquals("https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.6", info.releaseUrl());
        assertEquals(
                "https://github.com/GreenAttack-Source/GreenAttack-System/releases/download/v5.6/GreenAttack-System-5.6.jar",
                info.downloadUrl()
        );
    }

    @Test
    void ignoresDraftsAndPrereleasesAndFallsBackWhenNoJarAsset() {
        String prerelease = """
                { "tag_name": "v5.6-Beta", "draft": false, "prerelease": true, "html_url": "https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.6-Beta" }
                """;
        assertNull(UpdateChecker.parseLatestReleaseJson(prerelease));

        String draft = """
                { "tag_name": "v5.6", "draft": true, "prerelease": false, "html_url": "https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.6" }
                """;
        assertNull(UpdateChecker.parseLatestReleaseJson(draft));

        String noAssets = """
                { "tag_name": "v5.6", "draft": false, "prerelease": false, "html_url": "https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.6", "assets": [] }
                """;
        UpdateChecker.ReleaseInfo fallback = UpdateChecker.parseLatestReleaseJson(noAssets);
        assertNotNull(fallback);
        assertEquals(fallback.releaseUrl(), fallback.downloadUrl());
    }

    @Test
    void parsesGitHubWebRedirectFallbackWhenApiIsRateLimited() {
        UpdateChecker.ReleaseInfo info = UpdateChecker.parseRedirectLocation(
                "https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.6"
        );
        assertNotNull(info);
        assertEquals("5.6", info.version());
        assertEquals("https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.6", info.releaseUrl());
        assertEquals(
                "https://github.com/GreenAttack-Source/GreenAttack-System/releases/download/v5.6/GreenAttack-System-5.6.jar",
                info.downloadUrl()
        );

        assertNull(UpdateChecker.parseRedirectLocation(
                "https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.7-Beta"
        ));
        assertNull(UpdateChecker.parseRedirectLocation("https://github.com/GreenAttack-Source/GreenAttack-System/releases"));
    }

    @Test
    void notifiesOnlyOperatorsAndOnlyOncePerVersionOnThisServer() {
        UpdateChecker checker = new UpdateChecker("5.5");
        checker.applyReleaseInfo(new UpdateChecker.ReleaseInfo(
                "5.6",
                "https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.6",
                "https://github.com/GreenAttack-Source/GreenAttack-System/releases/download/v5.6/GreenAttack-System-5.6.jar"
        ));
        assertTrue(checker.isUpdateAvailable());

        List<Component> nonOpMessages = new ArrayList<>();
        Player normalPlayer = mockPlayer(UUID.randomUUID(), false, nonOpMessages);
        assertFalse(checker.tryNotifyOperator(normalPlayer));
        assertTrue(nonOpMessages.isEmpty(), "Nicht-Operatoren duerfen niemals eine Update-Info sehen.");

        List<Component> opMessages = new ArrayList<>();
        UUID opId = UUID.randomUUID();
        Player opPlayer = mockPlayer(opId, true, opMessages);

        // Erster Join auf diesem Server -> genau einmal benachrichtigen
        assertTrue(checker.tryNotifyOperator(opPlayer));
        assertEquals(1, opMessages.size());

        // Erneuter Join auf demselben Server -> NICHT erneut senden!
        assertFalse(checker.tryNotifyOperator(opPlayer));
        assertEquals(1, opMessages.size());

        // Erst bei einer noch neueren Version (5.7) wieder einmalig benachrichtigen
        checker.applyReleaseInfo(new UpdateChecker.ReleaseInfo(
                "5.7",
                "https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.7",
                "https://github.com/GreenAttack-Source/GreenAttack-System/releases/download/v5.7/GreenAttack-System-5.7.jar"
        ));
        assertTrue(checker.tryNotifyOperator(opPlayer));
        assertEquals(2, opMessages.size());
        assertFalse(checker.tryNotifyOperator(opPlayer));
        assertEquals(2, opMessages.size());
    }

    @Test
    void rendersCustomGreenAttackNotificationWithClickableDownloadAndReleaseLinks() {
        UpdateChecker.ReleaseInfo release = new UpdateChecker.ReleaseInfo(
                "5.6",
                "https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.6",
                "https://github.com/GreenAttack-Source/GreenAttack-System/releases/download/v5.6/GreenAttack-System-5.6.jar"
        );
        Component message = UpdateChecker.buildOperatorNotification("5.5", release);
        String plain = PlainTextComponentSerializer.plainText().serialize(message);

        assertTrue(plain.contains("GreenAttack-System"), plain);
        assertTrue(plain.contains("Update verfügbar!"), plain);
        assertTrue(plain.contains("v5.5"), plain);
        assertTrue(plain.contains("v5.6"), plain);
        assertTrue(plain.contains("Direkt-Download"), plain);
        assertTrue(plain.contains("GitHub Release"), plain);

        List<String> clickUrls = new ArrayList<>();
        collectClickUrls(message, clickUrls);
        assertTrue(clickUrls.contains(release.downloadUrl()), "Direkt-Download-URL fehlt: " + clickUrls);
        assertTrue(clickUrls.contains(release.releaseUrl()), "Release-URL fehlt: " + clickUrls);
    }

    @Test
    void asyncFetchWorksWithoutExecutorDeadlockForApiAndRedirectFallback() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            int port = server.getAddress().getPort();
            server.createContext("/api-ok", exchange -> {
                byte[] body = """
                        {
                          "tag_name": "v5.7",
                          "draft": false,
                          "prerelease": false,
                          "html_url": "https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.7",
                          "assets": [
                            {
                              "name": "GreenAttack-System-5.7.jar",
                              "browser_download_url": "https://github.com/GreenAttack-Source/GreenAttack-System/releases/download/v5.7/GreenAttack-System-5.7.jar"
                            }
                          ]
                        }
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.createContext("/api-403", exchange -> {
                byte[] body = "{\"message\":\"API rate limit exceeded\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(403, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.createContext("/web-latest", exchange -> {
                exchange.getResponseHeaders().set(
                        "Location",
                        "https://github.com/GreenAttack-Source/GreenAttack-System/releases/tag/v5.8"
                );
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
            server.start();

            // 1. Primaerer API-Pfad (darf NICHT im Single-Thread-Executor deadloocken!)
            UpdateChecker apiChecker = new UpdateChecker("5.6", "http://127.0.0.1:" + port + "/api-ok", "http://127.0.0.1:" + port + "/web-latest");
            try {
                apiChecker.checkNowAsync();
                waitUntil(() -> apiChecker.getLatestRelease() != null, 3000L);
                assertTrue(apiChecker.isUpdateAvailable());
                assertEquals("5.7", apiChecker.getLatestRelease().version());
            } finally {
                apiChecker.shutdown();
            }

            // 2. HTTP-403 Rate-Limit -> automatischer Web-Redirect-Fallback
            UpdateChecker fallbackChecker = new UpdateChecker("5.6", "http://127.0.0.1:" + port + "/api-403", "http://127.0.0.1:" + port + "/web-latest");
            try {
                fallbackChecker.checkNowAsync();
                waitUntil(() -> fallbackChecker.getLatestRelease() != null, 3000L);
                assertTrue(fallbackChecker.isUpdateAvailable());
                assertEquals("5.8", fallbackChecker.getLatestRelease().version());
                assertEquals(
                        "https://github.com/GreenAttack-Source/GreenAttack-System/releases/download/v5.8/GreenAttack-System-5.8.jar",
                        fallbackChecker.getLatestRelease().downloadUrl()
                );
            } finally {
                fallbackChecker.shutdown();
            }
        } finally {
            server.stop(0);
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(25L);
        }
    }

    private static void collectClickUrls(Component component, List<String> urls) {
        if (component.clickEvent() != null && component.clickEvent().action() == ClickEvent.Action.OPEN_URL) {
            urls.add(component.clickEvent().value());
        }
        for (Component child : component.children()) {
            collectClickUrls(child, urls);
        }
    }

    private static Player mockPlayer(UUID uuid, boolean op, List<Component> inbox) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] { Player.class },
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getUniqueId".equals(name)) {
                        return uuid;
                    }
                    if ("isOp".equals(name)) {
                        return op;
                    }
                    if ("isOnline".equals(name)) {
                        return true;
                    }
                    if ("sendMessage".equals(name) && args != null && args.length == 1 && args[0] instanceof Component component) {
                        inbox.add(component);
                        return null;
                    }
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) {
                        return false;
                    }
                    if (ret == int.class) {
                        return 0;
                    }
                    if (ret == long.class) {
                        return 0L;
                    }
                    return null;
                }
        );
    }
}
