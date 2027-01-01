package de.greenattack.system.features.itemsadder;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.GsonBuilder;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

/**
 * Automatischer Resource-Pack-Builder & Starter-Textur-Generator für das eingebaute
 * GreenAttack ItemsAdder-System (PaperMC 1.21.11 bis 26.3, ohne NMS).
 *
 * Erzeugt moderne 1.21.4+/26.3-kompatible:
 * - pack.mcmeta (supported_formats 46..99)
 * - assets/<namespace>/items/<id>.json (Item-Model-Definition für ItemMeta#setItemModel)
 * - assets/<namespace>/models/item/<id>.json (automatisch oder eigenes Blockbench-JSON)
 * - assets/<namespace>/textures/... (PNG-Texturen)
 * - assets/minecraft/font/default.json (Custom Bitmap-Font für Emojis, Icons & Rang-Badges)
 */
public final class ItemsAdderPackBuilder {

   private ItemsAdderPackBuilder() {
   }

   public record PackBuildResult(
      File zipFile,
      int entryCount,
      long sizeBytes,
      byte[] sha1Bytes,
      String sha1Hex
   ) {
   }

   public record PackItemEntry(
      String namespace,
      String id,
      String kind, // ITEM, BLOCK, FURNITURE
      String baseMaterial,
      String textureName,
      String customModelFile
   ) {
   }

   public record PackEmojiEntry(
      String namespace,
      String id,
      String shortcode,
      char codepoint,
      String textureName,
      int ascent,
      int height
   ) {
   }

   /** Erstellt Starter-Inhalte & prozedurale 16x16-PNG-Texturen beim allerersten Start (überschreibt nichts Bestehendes). */
   public static void ensureStarterContents(File contentsRoot) throws IOException {
      Path nsDir = contentsRoot.toPath().resolve("greenattack");
      Path texDir = nsDir.resolve("textures");
      Path modelDir = nsDir.resolve("models");
      Files.createDirectories(texDir);
      Files.createDirectories(modelDir);

      Path itemsYml = nsDir.resolve("items.yml");
      if (!Files.exists(itemsYml)) {
         Files.writeString(itemsYml, defaultStarterItemsYaml(), StandardCharsets.UTF_8);
      }
      Path emojisYml = nsDir.resolve("emojis.yml");
      if (!Files.exists(emojisYml)) {
         Files.writeString(emojisYml, defaultStarterEmojisYaml(), StandardCharsets.UTF_8);
      }

      // Starter-PNGs für Items, Blöcke, Möbel & Emojis (werden nur erzeugt, wenn sie noch nicht existieren)
      writePngIfMissing(texDir.resolve("emerald_blade.png"), drawSwordSprite(new Color(0x22C55E), new Color(0x86EFAC), new Color(0x92400E)));
      writePngIfMissing(texDir.resolve("ruby_pickaxe.png"), drawPickaxeSprite(new Color(0xEF4444), new Color(0xFCA5A5), new Color(0x78350F)));
      writePngIfMissing(texDir.resolve("crystal_apple.png"), drawAppleSprite(new Color(0x38BDF8), new Color(0xBAE6FD), new Color(0x22C55E)));
      writePngIfMissing(texDir.resolve("teleport_stone.png"), drawRuneStoneSprite(new Color(0x6366F1), new Color(0xC084FC)));
      writePngIfMissing(texDir.resolve("ruby_ore.png"), drawOreBlockSprite(new Color(0x6B7280), new Color(0xDC2626), new Color(0xFCA5A5)));
      writePngIfMissing(texDir.resolve("magic_lantern.png"), drawLanternBlockSprite(new Color(0x1E293B), new Color(0xFACC15), new Color(0xFEF08A)));
      writePngIfMissing(texDir.resolve("royal_throne.png"), drawChairSprite(new Color(0xB91C1C), new Color(0xF59E0B), new Color(0x78350F)));
      writePngIfMissing(texDir.resolve("oak_chair.png"), drawChairSprite(new Color(0xA16207), new Color(0xD97706), new Color(0x713F12)));

      writePngIfMissing(texDir.resolve("emoji_crown.png"), drawCrownIcon());
      writePngIfMissing(texDir.resolve("emoji_coin.png"), drawCoinIcon());
      writePngIfMissing(texDir.resolve("emoji_crystal.png"), drawDiamondIcon(new Color(0x06B6D4), new Color(0xA5F3FC)));
      writePngIfMissing(texDir.resolve("emoji_cookie.png"), drawCookieIcon());
      writePngIfMissing(texDir.resolve("emoji_bounty.png"), drawSkullIcon());
      writePngIfMissing(texDir.resolve("emoji_fire.png"), drawFireIcon());
      writePngIfMissing(texDir.resolve("emoji_star.png"), drawStarIcon());
      writePngIfMissing(texDir.resolve("emoji_heart.png"), drawHeartIcon());
   }

   /** Kompiliert Basis-Pack (pack/) + Custom-Items/Blöcke/Möbel/Emojis (contents/) sauber in ein .zip inkl. SHA-1. */
   public static PackBuildResult buildPackZip(
      File contentsRoot,
      File outputZipFile,
      List<PackItemEntry> items,
      List<PackEmojiEntry> emojis
   ) throws IOException {
      return buildPackZip(contentsRoot, null, outputZipFile, items, emojis);
   }

   /** Kompiliert das editierbare Basis-Resource-Pack (basePackRoot) zusammen mit allen Custom-Inhalten in ein fertiges .zip inkl. SHA-1. */
   public static PackBuildResult buildPackZip(
      File contentsRoot,
      File basePackRoot,
      File outputZipFile,
      List<PackItemEntry> items,
      List<PackEmojiEntry> emojis
   ) throws IOException {
      Map<String, byte[]> entries = new TreeMap<>();

      // 0. Alle Dateien aus dem direkt bearbeitbaren Basis-Resource-Pack (features/itemsadder/pack/) übernehmen
      if (basePackRoot != null && basePackRoot.isDirectory()) {
         Path basePath = basePackRoot.toPath();
         try (var walk = Files.walk(basePath)) {
            for (Path p : walk.toList()) {
               if (!Files.isRegularFile(p)) {
                  continue;
               }
               String rel = basePath.relativize(p).toString().replace('\\', '/');
               String low = rel.toLowerCase(Locale.ROOT);
               // Versehentlich verschachtelte .zip-Dateien oder macOS-Metadaten ignorieren
               if (low.endsWith(".zip") || low.startsWith("__macosx/") || low.endsWith(".ds_store")) {
                  continue;
               }
               entries.put(rel, Files.readAllBytes(p));
            }
         }
      }

      // Falls das Basis-Pack kein eigenes pack.mcmeta enthält, universelles 1.21.4-26.3 pack.mcmeta erzeugen
      entries.putIfAbsent("pack.mcmeta", generatePackMcmeta("GreenAttack Custom Resource Pack").getBytes(StandardCharsets.UTF_8));

      // 1. Items, Blöcke & Möbel
      for (PackItemEntry item : items) {
         String ns = sanitizeKey(item.namespace());
         String id = sanitizeKey(item.id());
         if (ns.isEmpty() || id.isEmpty()) {
            continue;
         }

         // Modern 1.21.4+ Item-Model-Definition
         String itemDefPath = "assets/" + ns + "/items/" + id + ".json";
         entries.put(itemDefPath, generateItemDefinitionJson(ns, id).getBytes(StandardCharsets.UTF_8));

         // Textur laden (aus contents/<ns>/textures/<texture>.png)
         String texFile = (item.textureName() == null || item.textureName().isBlank()) ? id + ".png" : item.textureName();
         if (!texFile.endsWith(".png")) {
            texFile = texFile + ".png";
         }
         Path texSource = contentsRoot.toPath().resolve(ns).resolve("textures").resolve(texFile);
         if (Files.isRegularFile(texSource)) {
            entries.put("assets/" + ns + "/textures/item/" + id + ".png", Files.readAllBytes(texSource));
         }

         // Benutzerdefiniertes Blockbench-Modell oder automatisches Modell
         byte[] customModelBytes = null;
         if (item.customModelFile() != null && !item.customModelFile().isBlank()) {
            String mFile = item.customModelFile().endsWith(".json") ? item.customModelFile() : item.customModelFile() + ".json";
            Path modelSource = contentsRoot.toPath().resolve(ns).resolve("models").resolve(mFile);
            if (Files.isRegularFile(modelSource)) {
               customModelBytes = Files.readAllBytes(modelSource);
            }
         }
         String modelTargetPath = "assets/" + ns + "/models/item/" + id + ".json";
         if (customModelBytes != null) {
            entries.put(modelTargetPath, customModelBytes);
         } else {
            entries.put(modelTargetPath, generateDefaultItemModelJson(ns, id, item.kind(), item.baseMaterial()).getBytes(StandardCharsets.UTF_8));
         }
      }

      // 2. Emojis, Icons & Rang-Badges -> assets/minecraft/font/default.json (mit bestehendem Basis-Pack sauber mergen!)
      List<PackEmojiEntry> validEmojis = new ArrayList<>();
      for (PackEmojiEntry emoji : emojis) {
         String ns = sanitizeKey(emoji.namespace());
         String id = sanitizeKey(emoji.id());
         if (ns.isEmpty() || id.isEmpty()) {
            continue;
         }
         String texFile = (emoji.textureName() == null || emoji.textureName().isBlank()) ? id + ".png" : emoji.textureName();
         if (!texFile.endsWith(".png")) {
            texFile = texFile + ".png";
         }
         Path texSource = contentsRoot.toPath().resolve(ns).resolve("textures").resolve(texFile);
         if (Files.isRegularFile(texSource)) {
            entries.put("assets/" + ns + "/textures/font/" + id + ".png", Files.readAllBytes(texSource));
            validEmojis.add(new PackEmojiEntry(ns, id, emoji.shortcode(), emoji.codepoint(), id + ".png", emoji.ascent(), emoji.height()));
         }
      }
      if (!validEmojis.isEmpty()) {
         validEmojis.sort(Comparator.comparingInt(e -> e.codepoint()));
         String generatedFont = generateFontJson(validEmojis);
         byte[] existingFont = entries.get("assets/minecraft/font/default.json");
         String finalFont = existingFont != null
            ? mergeFontJson(new String(existingFont, StandardCharsets.UTF_8), generatedFont)
            : generatedFont;
         entries.put("assets/minecraft/font/default.json", finalFont.getBytes(StandardCharsets.UTF_8));
      }

      // 3. Zusätzliche lose Texturen/Sounds aus contents/<ns>/extra/ übernehmen, falls vorhanden
      if (contentsRoot != null && contentsRoot.isDirectory()) {
         File[] nsDirs = contentsRoot.listFiles(File::isDirectory);
         if (nsDirs != null) {
            for (File nsDir : nsDirs) {
               Path extraAssets = nsDir.toPath().resolve("extra");
               if (Files.isDirectory(extraAssets)) {
                  try (var walk = Files.walk(extraAssets)) {
                     for (Path p : walk.toList()) {
                        if (Files.isRegularFile(p)) {
                           String rel = extraAssets.relativize(p).toString().replace('\\', '/');
                           entries.putIfAbsent(rel, Files.readAllBytes(p));
                        }
                     }
                  }
               }
            }
         }
      }

      // 4. Deterministische ZIP-Erstellung + SHA-1
      ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
      try (ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
         for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            ZipEntry ze = new ZipEntry(entry.getKey());
            ze.setTime(0L);
            zos.putNextEntry(ze);
            zos.write(entry.getValue());
            zos.closeEntry();
         }
      }

      byte[] zipBytes = baos.toByteArray();
      File parent = outputZipFile.getParentFile();
      if (parent != null && !parent.exists()) {
         parent.mkdirs();
      }
      Files.write(outputZipFile.toPath(), zipBytes);

      byte[] sha1 = computeSha1(zipBytes);
      String hex = toHex(sha1);
      return new PackBuildResult(outputZipFile, entries.size(), zipBytes.length, sha1, hex);
   }

   /** Entpackt eine hochgeladene Resource-Pack-.zip sicher (Zip-Slip-geschützt, ohne verschachtelte .zip-Dateien) in pack/. */
   public static int extractPackZipToFolder(File zipFile, File targetPackDir) throws IOException {
      Path targetRoot = targetPackDir.toPath().toAbsolutePath().normalize();
      Files.createDirectories(targetRoot);
      int extracted = 0;
      try (ZipFile zf = new ZipFile(zipFile, StandardCharsets.UTF_8)) {
         var en = zf.entries();
         while (en.hasMoreElements()) {
            ZipEntry entry = en.nextElement();
            if (entry.isDirectory()) {
               continue;
            }
            String name = entry.getName().replace('\\', '/');
            while (name.startsWith("/")) {
               name = name.substring(1);
            }
            String low = name.toLowerCase(Locale.ROOT);
            if (name.isBlank() || low.endsWith(".zip") || low.startsWith("__macosx/") || low.endsWith(".ds_store")) {
               continue;
            }
            Path resolved = targetRoot.resolve(name).normalize();
            if (!resolved.startsWith(targetRoot)) {
               continue; // Zip-Slip-Schutz
            }
            Files.createDirectories(resolved.getParent());
            try (var in = zf.getInputStream(entry)) {
               Files.write(resolved, in.readAllBytes());
            }
            extracted++;
         }
      }
      return extracted;
   }

   /** Zählt alle regulären Dateien (ohne verschachtelte .zip) im editierbaren Basis-Pack-Ordner. */
   public static int countBasePackFiles(File basePackRoot) {
      if (basePackRoot == null || !basePackRoot.isDirectory()) {
         return 0;
      }
      int count = 0;
      try (var walk = Files.walk(basePackRoot.toPath())) {
         for (Path p : walk.toList()) {
            if (Files.isRegularFile(p)) {
               String low = p.getFileName().toString().toLowerCase(Locale.ROOT);
               if (!low.endsWith(".zip") && !low.equals(".ds_store")) {
                  count++;
               }
            }
         }
      } catch (IOException ignored) {
      }
      return count;
   }

   /** Führt bestehende providers aus pack/assets/minecraft/font/default.json mit neu erzeugten Emoji-Providers zusammen. */
   public static String mergeFontJson(String existingJson, String additionalJson) {
      try {
         JsonObject baseObj = JsonParser.parseString(existingJson).getAsJsonObject();
         JsonObject addObj = JsonParser.parseString(additionalJson).getAsJsonObject();
         JsonArray merged = new JsonArray();
         if (baseObj.has("providers") && baseObj.get("providers").isJsonArray()) {
            for (JsonElement el : baseObj.getAsJsonArray("providers")) {
               merged.add(el);
            }
         }
         if (addObj.has("providers") && addObj.get("providers").isJsonArray()) {
            for (JsonElement el : addObj.getAsJsonArray("providers")) {
               merged.add(el);
            }
         }
         JsonObject out = new JsonObject();
         out.add("providers", merged);
         return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(out) + "\n";
      } catch (Throwable ex) {
         return existingJson;
      }
   }

   public static String generatePackMcmeta(String description) {
      String escaped = escapeJson(description == null ? "GreenAttack Custom Resource Pack" : description);
      return "{\n"
         + "  \"pack\": {\n"
         + "    \"pack_format\": 46,\n"
         + "    \"min_format\": 46,\n"
         + "    \"max_format\": 99,\n"
         + "    \"supported_formats\": {\n"
         + "      \"min_inclusive\": 46,\n"
         + "      \"max_inclusive\": 99\n"
         + "    },\n"
         + "    \"description\": \"" + escaped + "\"\n"
         + "  }\n"
         + "}\n";
   }

   public static String generateItemDefinitionJson(String namespace, String id) {
      return "{\n"
         + "  \"model\": {\n"
         + "    \"type\": \"minecraft:model\",\n"
         + "    \"model\": \"" + namespace + ":item/" + id + "\"\n"
         + "  }\n"
         + "}\n";
   }

   public static String generateDefaultItemModelJson(String namespace, String id, String kind, String baseMaterial) {
      String k = kind == null ? "ITEM" : kind.toUpperCase(Locale.ROOT);
      String mat = baseMaterial == null ? "" : baseMaterial.toUpperCase(Locale.ROOT);
      if ("BLOCK".equals(k)) {
         return "{\n"
            + "  \"parent\": \"minecraft:block/cube_all\",\n"
            + "  \"textures\": {\n"
            + "    \"all\": \"" + namespace + ":item/" + id + "\"\n"
            + "  }\n"
            + "}\n";
      }
      boolean handheld = mat.endsWith("_SWORD") || mat.endsWith("_PICKAXE") || mat.endsWith("_AXE")
         || mat.endsWith("_SHOVEL") || mat.endsWith("_HOE") || mat.equals("STICK") || mat.equals("MACE");
      String parent = handheld ? "minecraft:item/handheld" : "minecraft:item/generated";
      return "{\n"
         + "  \"parent\": \"" + parent + "\",\n"
         + "  \"textures\": {\n"
         + "    \"layer0\": \"" + namespace + ":item/" + id + "\"\n"
         + "  }\n"
         + "}\n";
   }

   public static String generateFontJson(List<PackEmojiEntry> emojis) {
      StringBuilder sb = new StringBuilder();
      sb.append("{\n  \"providers\": [\n");
      for (int i = 0; i < emojis.size(); i++) {
         PackEmojiEntry e = emojis.get(i);
         String unicodeEscape = String.format(Locale.ROOT, "\\u%04X", (int) e.codepoint());
         sb.append("    {\n")
            .append("      \"type\": \"bitmap\",\n")
            .append("      \"file\": \"").append(e.namespace()).append(":font/").append(e.id()).append(".png\",\n")
            .append("      \"ascent\": ").append(e.ascent()).append(",\n")
            .append("      \"height\": ").append(e.height()).append(",\n")
            .append("      \"chars\": [\"").append(unicodeEscape).append("\"]\n")
            .append("    }");
         if (i + 1 < emojis.size()) {
            sb.append(',');
         }
         sb.append('\n');
      }
      sb.append("  ]\n}\n");
      return sb.toString();
   }

   /** Ersetzt bekannte Emoji-Shortcodes (z. B. :crown:) durch die zugeordneten Unicode-Zeichen. */
   public static String replaceEmojiShortcodes(String input, Map<String, Character> shortcodeToChar) {
      if (input == null || input.isEmpty() || shortcodeToChar == null || shortcodeToChar.isEmpty() || !input.contains(":")) {
         return input;
      }
      String result = input;
      for (Map.Entry<String, Character> entry : shortcodeToChar.entrySet()) {
         String sc = entry.getKey();
         if (sc != null && !sc.isEmpty() && result.contains(sc)) {
            result = result.replace(sc, String.valueOf(entry.getValue()));
         }
      }
      return result;
   }

   public static String sanitizeKey(String raw) {
      if (raw == null) {
         return "";
      }
      return raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_");
   }

   public static byte[] computeSha1(byte[] data) {
      try {
         MessageDigest md = MessageDigest.getInstance("SHA-1");
         return md.digest(data);
      } catch (NoSuchAlgorithmException ex) {
         throw new IllegalStateException("SHA-1 nicht verfügbar", ex);
      }
   }

   public static String toHex(byte[] bytes) {
      StringBuilder sb = new StringBuilder(bytes.length * 2);
      for (byte b : bytes) {
         sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
      }
      return sb.toString();
   }

   /** Baut einen generischen RFC-7578 multipart/form-data Body (z. B. für catbox, litterbox, envs.sh). */
   public static byte[] buildMultipartUploadBody(String boundary, String fileFieldName, String fileName, byte[] fileBytes, Map<String, String> extraFields) throws IOException {
      ByteArrayOutputStream out = new ByteArrayOutputStream(fileBytes.length + 512);
      String crlf = "\r\n";
      if (extraFields != null) {
         for (Map.Entry<String, String> entry : extraFields.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isBlank()) {
               continue;
            }
            out.write(("--" + boundary + crlf).getBytes(StandardCharsets.UTF_8));
            out.write(("Content-Disposition: form-data; name=\"" + entry.getKey() + "\"" + crlf + crlf + entry.getValue().trim() + crlf).getBytes(StandardCharsets.UTF_8));
         }
      }
      out.write(("--" + boundary + crlf).getBytes(StandardCharsets.UTF_8));
      out.write(("Content-Disposition: form-data; name=\"" + fileFieldName + "\"; filename=\"" + fileName + "\"" + crlf).getBytes(StandardCharsets.UTF_8));
      out.write(("Content-Type: application/zip" + crlf + crlf).getBytes(StandardCharsets.UTF_8));
      out.write(fileBytes);
      out.write((crlf + "--" + boundary + "--" + crlf).getBytes(StandardCharsets.UTF_8));
      return out.toByteArray();
   }

   /** Baut einen RFC-7578 multipart/form-data Request-Body für den automatischen Resource-Pack-Upload (Catbox). */
   public static byte[] buildMultipartUploadBody(String boundary, String fileName, byte[] fileBytes, String userhash) throws IOException {
      Map<String, String> fields = new LinkedHashMap<>();
      fields.put("reqtype", "fileupload");
      if (userhash != null && !userhash.isBlank()) {
         fields.put("userhash", userhash.trim());
      }
      return buildMultipartUploadBody(boundary, "fileToUpload", fileName, fileBytes, fields);
   }

   /** Prüft, ob ein Auto-Host-Cache wegen SHA-1-Änderung ODER Ablaufzeit (TTL) neu hochgeladen werden muss. */
   public static boolean shouldReuploadPack(String cachedSha1, String cachedUrl, long cachedExpiresAtMs, long nowMs, String currentSha1) {
      if (currentSha1 == null || currentSha1.isBlank()) {
         return false;
      }
      if (cachedUrl == null || cachedUrl.isBlank()) {
         return true;
      }
      if (cachedExpiresAtMs > 0L && nowMs >= cachedExpiresAtMs) {
         return true;
      }
      return !currentSha1.equalsIgnoreCase(cachedSha1);
   }

   /** Prüft, ob ein HTTP Content-Type für einen direkten Minecraft-Resource-Pack-Download gültig ist (kein HTML!). */
   public static boolean isDirectBinaryContentType(String contentType) {
      if (contentType == null || contentType.isBlank()) {
         return true;
      }
      String low = contentType.toLowerCase(Locale.ROOT);
      return !low.contains("text/html") && !low.contains("application/xhtml");
   }

   /** Validiert die HTTP-Antwort des Auto-Hosts (Klartext-URL oder JSON mit downloadLink/url). */
   public static String parseAutoHostResponseUrl(String rawResponse) {
      if (rawResponse == null) {
         return null;
      }
      String trimmed = rawResponse.trim();
      if (trimmed.isEmpty()) {
         return null;
      }
      if ((trimmed.startsWith("https://") || trimmed.startsWith("http://")) && !trimmed.contains(" ") && !trimmed.contains("\n") && trimmed.length() <= 512) {
         return trimmed;
      }
      if (trimmed.startsWith("{")) {
         try {
            JsonObject obj = JsonParser.parseString(trimmed).getAsJsonObject();
            for (String key : List.of("downloadLink", "downloadLinkEncoded", "url")) {
               if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
                  String u = parseAutoHostResponseUrl(obj.get(key).getAsString());
                  if (u != null) {
                     return u;
                  }
               }
            }
            if (obj.has("data") && obj.get("data").isJsonObject()) {
               JsonObject data = obj.getAsJsonObject("data");
               for (String key : List.of("downloadLink", "url")) {
                  if (data.has(key) && data.get(key).isJsonPrimitive()) {
                     String u = parseAutoHostResponseUrl(data.get(key).getAsString());
                     if (u != null) {
                        return u;
                     }
                  }
               }
            }
         } catch (Throwable ignored) {
         }
      }
      return null;
   }

   /** Prüft, ob das gebaute Pack wegen geänderter SHA-1 neu hochgeladen werden muss. */
   public static boolean shouldReuploadPack(String cachedSha1, String cachedUrl, String currentSha1) {
      if (currentSha1 == null || currentSha1.isBlank()) {
         return false;
      }
      if (cachedUrl == null || cachedUrl.isBlank()) {
         return true;
      }
      return !currentSha1.equalsIgnoreCase(cachedSha1);
   }

   /** Verhindert das Senden eines komplett leeren Resource-Packs an Spieler. */
   public static boolean shouldSendPackToPlayers(int itemCount, int emojiCount, String activeUrl) {
      return shouldSendPackToPlayers(itemCount, emojiCount, 0, activeUrl);
   }

   public static boolean shouldSendPackToPlayers(int itemCount, int emojiCount, int basePackFileCount, String activeUrl) {
      return (itemCount > 0 || emojiCount > 0 || basePackFileCount > 0) && activeUrl != null && !activeUrl.isBlank();
   }

   private static String escapeJson(String s) {
      return s.replace("\\", "\\\\").replace("\"", "\\\"");
   }

   private static void writePngIfMissing(Path path, BufferedImage image) throws IOException {
      if (Files.exists(path)) {
         return;
      }
      Files.createDirectories(path.getParent());
      ImageIO.write(image, "PNG", path.toFile());
   }

   // -------------------------------------------------------------------------
   // Starter YAML Templates
   // -------------------------------------------------------------------------

   private static String defaultStarterItemsYaml() {
      return """
         # ============================================================
         # GreenAttack Starter Custom-Inhalte (Namespace: greenattack)
         # Unterstützte Typen: ITEM, BLOCK, FURNITURE
         # Nach Änderungen einfach /ia reload oder /ia zip ausführen!
         # ============================================================
         items:
           emerald_blade:
             type: ITEM
             display-name: "&2&lSmaragd-Klinge"
             material: DIAMOND_SWORD
             texture: "emerald_blade.png"
             unbreakable: false
             attack-damage: 8.5
             lore:
               - "&7Eine geschmiedete Klinge aus reinem Smaragd."
               - "&a✦ Custom-Waffe &8(GreenAttack)"
             enchantments:
               sharpness: 3
               unbreaking: 2
             recipe:
               type: SHAPED
               shape:
                 - " E "
                 - " E "
                 - " S "
               ingredients:
                 E: EMERALD_BLOCK
                 S: STICK

           ruby_pickaxe:
             type: ITEM
             display-name: "&c&lRubin-Spitzhacke"
             material: DIAMOND_PICKAXE
             texture: "ruby_pickaxe.png"
             lore:
               - "&7Bricht Stein und Erze mit feuriger Geschwindigkeit."
               - "&c✦ Custom-Werkzeug &8(GreenAttack)"
             enchantments:
               efficiency: 4
               unbreaking: 3
             recipe:
               type: SHAPED
               shape:
                 - "RRR"
                 - " S "
                 - " S "
               ingredients:
                 R: REDSTONE_BLOCK
                 S: STICK

           crystal_apple:
             type: ITEM
             display-name: "&b&lKristall-Apfel"
             material: GOLDEN_APPLE
             texture: "crystal_apple.png"
             lore:
               - "&7Rechtsklick: Stellt Leben wieder her & gibt Tempo II."
               - "&b✦ Verbrauchs-Item &8(10s Cooldown)"
             cooldown-seconds: 10
             consume-on-use: true
             right-click-actions:
               - "heal:8"
               - "potion:SPEED:160:1"
               - "sound:entity.player.levelup"
               - "message:&b✦ Der Kristall-Apfel gibt dir neue Energie!"
             recipe:
               type: SHAPELESS
               ingredients:
                 - APPLE
                 - AMETHYST_SHARD
                 - GOLD_INGOT

           teleport_stone:
             type: ITEM
             display-name: "&5&lHeimkehr-Stein"
             material: AMETHYST_SHARD
             texture: "teleport_stone.png"
             lore:
               - "&7Rechtsklick: Bringt dich sicher zurück zum &e/spawn&7."
               - "&5✦ Magisches Relikt &8(30s Cooldown)"
             cooldown-seconds: 30
             consume-on-use: false
             right-click-actions:
               - "sound:entity.enderman.teleport"
               - "command:spawn"

           ruby_ore:
             type: BLOCK
             display-name: "&c&lRubin-Erz"
             material: REDSTONE_ORE
             base-block: DEEPSLATE
             texture: "ruby_ore.png"
             lore:
               - "&7Platzierbarer Custom-Block mit eigener Textur."
               - "&7Abbauen droppt den Custom-Block sauber zurück."

           magic_lantern:
             type: BLOCK
             display-name: "&e&lMagische Laterne"
             material: SEA_LANTERN
             base-block: SEA_LANTERN
             texture: "magic_lantern.png"
             lore:
               - "&7Leuchtender Deko-Block für Basen und Städte."
             recipe:
               type: SHAPED
               shape:
                 - "GGG"
                 - "GLG"
                 - "GGG"
               ingredients:
                 G: GOLD_NUGGET
                 L: LANTERN

           royal_throne:
             type: FURNITURE
             display-name: "&6&lKöniglicher Thron"
             material: PAPER
             texture: "royal_throne.png"
             sittable: true
             seat-y-offset: 0.45
             display-scale: 1.35
             lore:
               - "&73D-Möbelstück zum Platzieren in deiner Basis."
               - "&e▸ Rechtsklick auf den Thron zum Hinsetzen!"

           oak_chair:
             type: FURNITURE
             display-name: "&e&lEichen-Stuhl"
             material: PAPER
             texture: "oak_chair.png"
             sittable: true
             seat-y-offset: 0.35
             display-scale: 1.1
             lore:
               - "&7Gemütlicher Holzstuhl zum Hinsetzen."
               - "&e▸ Rechtsklick zum Hinsetzen!"
             recipe:
               type: SHAPED
               shape:
                 - "P  "
                 - "PPP"
                 - "S S"
               ingredients:
                 P: OAK_PLANKS
                 S: STICK
         """;
   }

   private static String defaultStarterEmojisYaml() {
      return """
         # ============================================================
         # GreenAttack Custom Emojis, Icons & Rang-Badges
         # Nutzbar im Chat (z. B. :crown:) und per PlaceholderAPI
         # (%greenattack_emoji_crown% / %greenattack_ia_icon_crown%).
         # ============================================================
         emojis:
           crown:
             shortcode: ":crown:"
             texture: "emoji_crown.png"
             unicode: "E100"
             ascent: 7
             height: 9
           coin:
             shortcode: ":coin:"
             texture: "emoji_coin.png"
             unicode: "E101"
             ascent: 7
             height: 9
           crystal:
             shortcode: ":crystal:"
             texture: "emoji_crystal.png"
             unicode: "E102"
             ascent: 7
             height: 9
           cookie:
             shortcode: ":cookie:"
             texture: "emoji_cookie.png"
             unicode: "E103"
             ascent: 7
             height: 9
           bounty:
             shortcode: ":bounty:"
             texture: "emoji_bounty.png"
             unicode: "E104"
             ascent: 7
             height: 9
           fire:
             shortcode: ":fire:"
             texture: "emoji_fire.png"
             unicode: "E105"
             ascent: 7
             height: 9
           star:
             shortcode: ":star:"
             texture: "emoji_star.png"
             unicode: "E106"
             ascent: 7
             height: 9
           heart:
             shortcode: ":heart:"
             texture: "emoji_heart.png"
             unicode: "E107"
             ascent: 7
             height: 9
         """;
   }

   // -------------------------------------------------------------------------
   // Procedural Crisp 16x16 Pixel-Art Starter Textures (Zero External Assets!)
   // -------------------------------------------------------------------------

   private static BufferedImage blank16() {
      return new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
   }

   private static void px(BufferedImage img, int x, int y, Color c) {
      if (x >= 0 && x < 16 && y >= 0 && y < 16) {
         img.setRGB(x, y, c.getRGB());
      }
   }

   private static BufferedImage drawSwordSprite(Color blade, Color highlight, Color hilt) {
      BufferedImage img = blank16();
      for (int i = 0; i < 9; i++) {
         int x = 13 - i;
         int y = 2 + i;
         px(img, x, y, blade);
         px(img, x - 1, y, highlight);
         px(img, x, y + 1, blade.darker());
      }
      px(img, 14, 1, highlight);
      px(img, 13, 1, blade);
      px(img, 14, 2, blade);
      // Crossguard
      for (int i = -2; i <= 2; i++) {
         px(img, 4 + i, 11 + i, new Color(0xFACC15));
      }
      // Handle
      px(img, 3, 12, hilt);
      px(img, 2, 13, hilt);
      px(img, 1, 14, new Color(0xFACC15));
      return img;
   }

   private static BufferedImage drawPickaxeSprite(Color head, Color shine, Color handle) {
      BufferedImage img = blank16();
      for (int i = 0; i < 10; i++) {
         px(img, 2 + i, 13 - i, handle);
      }
      int[][] headPixels = {{5,2},{6,2},{7,2},{8,2},{9,2},{10,2},{11,3},{12,4},{12,5},{13,6},{13,7},{13,8},{12,9},{11,5},{10,4},{9,3},{8,3}};
      for (int[] p : headPixels) {
         px(img, p[0], p[1], head);
      }
      px(img, 8, 2, shine);
      px(img, 10, 3, shine);
      px(img, 12, 6, shine);
      return img;
   }

   private static BufferedImage drawAppleSprite(Color body, Color shine, Color leaf) {
      BufferedImage img = blank16();
      for (int y = 5; y <= 13; y++) {
         for (int x = 3; x <= 12; x++) {
            double dx = (x - 7.5) / 4.8;
            double dy = (y - 9.0) / 4.6;
            if (dx * dx + dy * dy <= 1.0) {
               px(img, x, y, (x < 7 && y < 9) ? shine : body);
            }
         }
      }
      px(img, 7, 3, new Color(0x78350F));
      px(img, 8, 4, new Color(0x78350F));
      px(img, 9, 3, leaf);
      px(img, 10, 3, leaf);
      px(img, 9, 2, leaf.brighter());
      return img;
   }

   private static BufferedImage drawRuneStoneSprite(Color base, Color glow) {
      BufferedImage img = blank16();
      for (int y = 2; y <= 13; y++) {
         for (int x = 4; x <= 11; x++) {
            if ((y == 2 || y == 13) && (x == 4 || x == 11)) {
               continue;
            }
            px(img, x, y, (x == 4 || x == 11 || y == 2 || y == 13) ? base.darker() : base);
         }
      }
      int[][] rune = {{7,4},{8,4},{6,5},{9,5},{7,6},{8,6},{7,7},{8,8},{6,9},{9,9},{7,10},{8,10},{7,11}};
      for (int[] p : rune) {
         px(img, p[0], p[1], glow);
      }
      return img;
   }

   private static BufferedImage drawOreBlockSprite(Color stone, Color gem, Color shine) {
      BufferedImage img = blank16();
      Graphics2D g = img.createGraphics();
      g.setColor(stone);
      g.fillRect(0, 0, 16, 16);
      g.dispose();
      for (int y = 0; y < 16; y++) {
         for (int x = 0; x < 16; x++) {
            if ((x * 7 + y * 13) % 5 == 0) {
               px(img, x, y, stone.darker());
            }
         }
      }
      int[][] gems = {{3,3},{4,3},{3,4},{10,2},{11,3},{10,3},{5,10},{6,10},{6,11},{11,11},{12,11},{11,12},{2,12}};
      for (int[] p : gems) {
         px(img, p[0], p[1], gem);
      }
      px(img, 3, 3, shine);
      px(img, 10, 2, shine);
      px(img, 5, 10, shine);
      return img;
   }

   private static BufferedImage drawLanternBlockSprite(Color frame, Color core, Color bright) {
      BufferedImage img = blank16();
      for (int y = 0; y < 16; y++) {
         for (int x = 0; x < 16; x++) {
            boolean border = x < 2 || x > 13 || y < 2 || y > 13 || x == 7 || x == 8 || y == 7 || y == 8;
            if (border) {
               px(img, x, y, frame);
            } else {
               boolean inner = x >= 4 && x <= 11 && y >= 4 && y <= 11;
               px(img, x, y, inner ? bright : core);
            }
         }
      }
      return img;
   }

   private static BufferedImage drawChairSprite(Color cushion, Color accent, Color wood) {
      BufferedImage img = blank16();
      // Backrest
      for (int y = 2; y <= 9; y++) {
         px(img, 4, y, wood);
         px(img, 11, y, wood);
         for (int x = 5; x <= 10; x++) {
            px(img, x, y, (y == 2 || y == 3) ? accent : cushion);
         }
      }
      // Seat
      for (int x = 3; x <= 12; x++) {
         px(img, x, 10, accent);
         px(img, x, 11, wood);
      }
      // Legs
      for (int y = 12; y <= 14; y++) {
         px(img, 4, y, wood);
         px(img, 11, y, wood);
      }
      return img;
   }

   private static BufferedImage drawCrownIcon() {
      BufferedImage img = blank16();
      Color gold = new Color(0xFACC15);
      Color dark = new Color(0xCA8A04);
      Color gem = new Color(0xEF4444);
      for (int x = 2; x <= 13; x++) {
         px(img, x, 11, dark);
         px(img, x, 10, gold);
         px(img, x, 9, gold);
      }
      for (int y = 5; y <= 9; y++) {
         px(img, 2, y, gold);
         px(img, 7, y - 1, gold);
         px(img, 8, y - 1, gold);
         px(img, 13, y, gold);
      }
      px(img, 4, 8, gold);
      px(img, 5, 7, gold);
      px(img, 10, 7, gold);
      px(img, 11, 8, gold);
      px(img, 7, 10, gem);
      px(img, 8, 10, gem);
      return img;
   }

   private static BufferedImage drawCoinIcon() {
      BufferedImage img = blank16();
      Color gold = new Color(0xFACC15);
      Color rim = new Color(0xD97706);
      Color shine = new Color(0xFEF08A);
      for (int y = 2; y <= 13; y++) {
         for (int x = 3; x <= 12; x++) {
            double dx = (x - 7.5) / 4.8;
            double dy = (y - 7.5) / 5.5;
            double d = dx * dx + dy * dy;
            if (d <= 1.0) {
               px(img, x, y, d > 0.7 ? rim : ((x < 7 && y < 7) ? shine : gold));
            }
         }
      }
      for (int y = 5; y <= 10; y++) {
         px(img, 7, y, rim);
         px(img, 8, y, rim);
      }
      return img;
   }

   private static BufferedImage drawDiamondIcon(Color main, Color shine) {
      BufferedImage img = blank16();
      for (int y = 2; y <= 13; y++) {
         int half = y <= 7 ? (y - 1) : (14 - y);
         for (int x = 7 - half; x <= 8 + half; x++) {
            px(img, x, y, (x <= 7 && y <= 7) ? shine : main);
         }
      }
      return img;
   }

   private static BufferedImage drawCookieIcon() {
      BufferedImage img = blank16();
      Color dough = new Color(0xD97706);
      Color edge = new Color(0x92400E);
      Color chip = new Color(0x451A03);
      for (int y = 2; y <= 13; y++) {
         for (int x = 2; x <= 13; x++) {
            double dx = x - 7.5;
            double dy = y - 7.5;
            double d = dx * dx + dy * dy;
            if (d <= 32.0) {
               px(img, x, y, d > 24.0 ? edge : dough);
            }
         }
      }
      int[][] chips = {{5,5},{10,5},{7,8},{5,10},{10,10},{8,4}};
      for (int[] c : chips) {
         px(img, c[0], c[1], chip);
      }
      return img;
   }

   private static BufferedImage drawSkullIcon() {
      BufferedImage img = blank16();
      Color bone = new Color(0xF3F4F6);
      Color shade = new Color(0x9CA3AF);
      Color eye = new Color(0x111827);
      for (int y = 3; y <= 11; y++) {
         for (int x = 3; x <= 12; x++) {
            if ((y == 3 || y == 11) && (x == 3 || x == 12)) {
               continue;
            }
            px(img, x, y, (y >= 10) ? shade : bone);
         }
      }
      for (int x = 5; x <= 10; x += 2) {
         px(img, x, 12, bone);
      }
      px(img, 5, 7, eye);
      px(img, 6, 7, eye);
      px(img, 9, 7, eye);
      px(img, 10, 7, eye);
      px(img, 7, 9, eye);
      px(img, 8, 9, eye);
      return img;
   }

   private static BufferedImage drawFireIcon() {
      BufferedImage img = blank16();
      Color red = new Color(0xEF4444);
      Color orange = new Color(0xF97316);
      Color yellow = new Color(0xFDE047);
      for (int y = 3; y <= 13; y++) {
         int w = Math.max(1, (y < 9 ? (y - 2) : (15 - y)));
         for (int x = 8 - w; x <= 7 + w; x++) {
            if (y >= 8 && Math.abs(x - 7.5) <= 2.0) {
               px(img, x, y, yellow);
            } else if (y >= 6 && Math.abs(x - 7.5) <= 3.5) {
               px(img, x, y, orange);
            } else {
               px(img, x, y, red);
            }
         }
      }
      return img;
   }

   private static BufferedImage drawStarIcon() {
      BufferedImage img = blank16();
      Color gold = new Color(0xFACC15);
      Color shine = new Color(0xFEF08A);
      for (int i = 2; i <= 13; i++) {
         px(img, 7, i, gold);
         px(img, 8, i, gold);
         px(img, i, 7, gold);
         px(img, i, 8, gold);
      }
      for (int d = -3; d <= 3; d++) {
         px(img, 7 + d, 7 + d, shine);
         px(img, 8 - d, 7 + d, shine);
      }
      return img;
   }

   private static BufferedImage drawHeartIcon() {
      BufferedImage img = blank16();
      Color red = new Color(0xEF4444);
      Color shine = new Color(0xFCA5A5);
      int[][] rows = {
         {4,5,10,11},
         {3,4,5,6,9,10,11,12},
         {3,4,5,6,7,8,9,10,11,12},
         {3,4,5,6,7,8,9,10,11,12},
         {4,5,6,7,8,9,10,11},
         {5,6,7,8,9,10},
         {6,7,8,9},
         {7,8}
      };
      for (int r = 0; r < rows.length; r++) {
         for (int x : rows[r]) {
            px(img, x, 4 + r, (r <= 2 && x <= 5) ? shine : red);
         }
      }
      return img;
   }
}
