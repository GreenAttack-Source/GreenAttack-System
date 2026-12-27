package de.greenattack.system.features;

import java.io.File;
import java.io.IOException;
import java.util.Base64;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * 100 % NMS-freier Offline-Speicher für Spieler-Inventare (Storage, Rüstung, Offhand) & Endertruhen.
 *
 * <p>Nutzt Papers native Byte-Serialisierung ({@link ItemStack#serializeItemsAsBytes(ItemStack[])}) und
 * merkt sich ausstehende Admin-Änderungen ({@code pendingInventoryPatch} / {@code pendingEnderchestPatch}),
 * damit Bearbeitungen über {@code /invsee} und {@code /ecsee} für Offline-Spieler beim nächsten Join
 * exakt und verlustfrei übernommen werden – auch ganz ohne OpenInv oder MySqlPlayerBridge.
 */
public final class OfflineInventoryStore {

   public static final int STORAGE_SIZE = 36;
   public static final int ARMOR_SIZE = 4;
   public static final int ENDERCHEST_SIZE = 27;

   public static final class StoredPlayerData {
      public final UUID uuid;
      public String playerName;
      public String storageB64;
      public String armorB64;
      public String offhandB64;
      public String enderchestB64;
      public long updatedAt;
      public boolean pendingInventoryPatch;
      public boolean pendingEnderchestPatch;

      public StoredPlayerData(UUID uuid, String playerName) {
         this.uuid = uuid;
         this.playerName = playerName == null ? "" : playerName;
      }

      public boolean hasInventorySnapshot() {
         return this.storageB64 != null && !this.storageB64.isBlank();
      }

      public boolean hasEnderchestSnapshot() {
         return this.enderchestB64 != null && !this.enderchestB64.isBlank();
      }
   }

   private final File file;
   private final Logger logger;
   private final Map<UUID, StoredPlayerData> entries = new ConcurrentHashMap<>();
   private final Object ioLock = new Object();

   public OfflineInventoryStore(File file, Logger logger) {
      this.file = file;
      this.logger = logger;
   }

   public void load() {
      synchronized (this.ioLock) {
         this.entries.clear();
         if (this.file == null || !this.file.isFile()) {
            return;
         }
         YamlConfiguration yml = YamlConfiguration.loadConfiguration(this.file);
         ConfigurationSection players = yml.getConfigurationSection("players");
         if (players == null) {
            return;
         }
         for (String uuidStr : players.getKeys(false)) {
            UUID uuid;
            try {
               uuid = UUID.fromString(uuidStr);
            } catch (IllegalArgumentException ignored) {
               continue;
            }
            ConfigurationSection sec = players.getConfigurationSection(uuidStr);
            if (sec == null) {
               continue;
            }
            StoredPlayerData data = new StoredPlayerData(uuid, sec.getString("name", ""));
            data.storageB64 = sec.getString("storage", "");
            data.armorB64 = sec.getString("armor", "");
            data.offhandB64 = sec.getString("offhand", "");
            data.enderchestB64 = sec.getString("enderchest", "");
            data.updatedAt = sec.getLong("updated-at", 0L);
            data.pendingInventoryPatch = sec.getBoolean("pending-inv-patch", false);
            data.pendingEnderchestPatch = sec.getBoolean("pending-ec-patch", false);
            this.entries.put(uuid, data);
         }
      }
   }

   public void save() {
      synchronized (this.ioLock) {
         if (this.file == null) {
            return;
         }
         YamlConfiguration yml = new YamlConfiguration();
         for (StoredPlayerData data : this.entries.values()) {
            String base = "players." + data.uuid;
            yml.set(base + ".name", data.playerName);
            yml.set(base + ".storage", data.storageB64 == null ? "" : data.storageB64);
            yml.set(base + ".armor", data.armorB64 == null ? "" : data.armorB64);
            yml.set(base + ".offhand", data.offhandB64 == null ? "" : data.offhandB64);
            yml.set(base + ".enderchest", data.enderchestB64 == null ? "" : data.enderchestB64);
            yml.set(base + ".updated-at", data.updatedAt);
            yml.set(base + ".pending-inv-patch", data.pendingInventoryPatch);
            yml.set(base + ".pending-ec-patch", data.pendingEnderchestPatch);
         }
         try {
            File parent = this.file.getParentFile();
            if (parent != null && !parent.isDirectory()) {
               parent.mkdirs();
            }
            yml.save(this.file);
         } catch (IOException ex) {
            if (this.logger != null) {
               this.logger.warning("[Inventory] Konnte offline-cache.yml nicht speichern: " + ex.getMessage());
            }
         }
      }
   }

   /** Erfasst einen aktuellen Snapshot eines Online-Spielers (überschreibt keine noch ausstehenden Admin-Patches). */
   public void captureOnlinePlayer(Player player, boolean saveNow) {
      if (player == null) {
         return;
      }
      UUID uuid = player.getUniqueId();
      StoredPlayerData data = this.entries.computeIfAbsent(uuid, id -> new StoredPlayerData(id, player.getName()));
      data.playerName = player.getName();
      if (!data.pendingInventoryPatch) {
         PlayerInventory inv = player.getInventory();
         data.storageB64 = serializeItems(resize(inv.getStorageContents(), STORAGE_SIZE));
         data.armorB64 = serializeItems(resize(inv.getArmorContents(), ARMOR_SIZE));
         data.offhandB64 = serializeItems(new ItemStack[]{inv.getItemInOffHand()});
      }
      if (!data.pendingEnderchestPatch) {
         data.enderchestB64 = serializeItems(resize(player.getEnderChest().getContents(), ENDERCHEST_SIZE));
      }
      data.updatedAt = System.currentTimeMillis();
      if (saveNow) {
         this.save();
      }
   }

   /** Speichert eine Admin-Bearbeitung eines Offline-Inventars und markiert sie als ausstehenden Patch. */
   public void saveOfflineInventoryEdit(UUID uuid, String playerName, ItemStack[] storage, ItemStack[] armor, ItemStack offhand, boolean markPendingPatch) {
      if (uuid == null) {
         return;
      }
      StoredPlayerData data = this.entries.computeIfAbsent(uuid, id -> new StoredPlayerData(id, playerName));
      if (playerName != null && !playerName.isBlank()) {
         data.playerName = playerName;
      }
      data.storageB64 = serializeItems(resize(storage, STORAGE_SIZE));
      data.armorB64 = serializeItems(resize(armor, ARMOR_SIZE));
      data.offhandB64 = serializeItems(new ItemStack[]{offhand == null ? new ItemStack(Material.AIR) : offhand.clone()});
      data.updatedAt = System.currentTimeMillis();
      data.pendingInventoryPatch = markPendingPatch;
      this.save();
   }

   /** Speichert eine Admin-Bearbeitung einer Offline-Endertruhe und markiert sie als ausstehenden Patch. */
   public void saveOfflineEnderchestEdit(UUID uuid, String playerName, ItemStack[] enderchest, boolean markPendingPatch) {
      if (uuid == null) {
         return;
      }
      StoredPlayerData data = this.entries.computeIfAbsent(uuid, id -> new StoredPlayerData(id, playerName));
      if (playerName != null && !playerName.isBlank()) {
         data.playerName = playerName;
      }
      data.enderchestB64 = serializeItems(resize(enderchest, ENDERCHEST_SIZE));
      data.updatedAt = System.currentTimeMillis();
      data.pendingEnderchestPatch = markPendingPatch;
      this.save();
   }

   /** Wendet ggf. ausstehende Offline-Admin-Änderungen beim Join des Spielers an. */
   public boolean applyPendingPatchesOnJoin(Player player) {
      if (player == null) {
         return false;
      }
      StoredPlayerData data = this.entries.get(player.getUniqueId());
      if (data == null || (!data.pendingInventoryPatch && !data.pendingEnderchestPatch)) {
         return false;
      }
      boolean applied = false;
      if (data.pendingInventoryPatch) {
         PlayerInventory inv = player.getInventory();
         inv.setStorageContents(deserializeItems(data.storageB64, STORAGE_SIZE));
         inv.setArmorContents(deserializeItems(data.armorB64, ARMOR_SIZE));
         ItemStack[] off = deserializeItems(data.offhandB64, 1);
         inv.setItemInOffHand(off.length > 0 && off[0] != null ? off[0] : new ItemStack(Material.AIR));
         data.pendingInventoryPatch = false;
         applied = true;
      }
      if (data.pendingEnderchestPatch) {
         player.getEnderChest().setContents(deserializeItems(data.enderchestB64, ENDERCHEST_SIZE));
         data.pendingEnderchestPatch = false;
         applied = true;
      }
      if (applied) {
         player.updateInventory();
         data.playerName = player.getName();
         data.updatedAt = System.currentTimeMillis();
         this.save();
      }
      return applied;
   }

   public StoredPlayerData get(UUID uuid) {
      return uuid == null ? null : this.entries.get(uuid);
   }

   public StoredPlayerData findByName(String playerName) {
      if (playerName == null || playerName.isBlank()) {
         return null;
      }
      String needle = playerName.trim().toLowerCase(Locale.ROOT);
      for (StoredPlayerData data : this.entries.values()) {
         if (data.playerName != null && data.playerName.toLowerCase(Locale.ROOT).equals(needle)) {
            return data;
         }
      }
      return null;
   }

   public Collection<StoredPlayerData> allEntries() {
      return this.entries.values();
   }

   /** Konvertiert einen /invsee-Menü-Slot (0..35) in den echten PlayerInventory-Storage-Slot (0..35). */
   public static int menuSlotToStorageSlot(int menuSlot) {
      int row = menuSlot / 9;
      int col = menuSlot % 9;
      return switch (row) {
         case 0 -> 9 + col;
         case 1 -> 18 + col;
         case 2 -> 27 + col;
         default -> col;
      };
   }

   /** Konvertiert einen /invsee-Rüstungs-Slot (45=Helm..48=Stiefel) in den Bukkit-Armor-Index (3=Helm..0=Stiefel). */
   public static int menuSlotToArmorIndex(int menuSlot) {
      return 48 - menuSlot;
   }

   public static ItemStack[] resize(ItemStack[] source, int targetLength) {
      ItemStack[] out = new ItemStack[targetLength];
      if (source != null) {
         int copy = Math.min(source.length, targetLength);
         for (int i = 0; i < copy; i++) {
            out[i] = source[i] == null ? null : source[i].clone();
         }
      }
      return out;
   }

   public static String serializeItems(ItemStack[] items) {
      ItemStack[] safe = items == null ? new ItemStack[0] : items;
      byte[] bytes = ItemStack.serializeItemsAsBytes(safe);
      return Base64.getEncoder().encodeToString(bytes);
   }

   public static ItemStack[] deserializeItems(String encoded, int expectedLength) {
      if (encoded == null || encoded.isBlank()) {
         return new ItemStack[expectedLength];
      }
      try {
         byte[] bytes = Base64.getDecoder().decode(encoded);
         ItemStack[] raw = ItemStack.deserializeItemsFromBytes(bytes);
         return resize(raw, expectedLength);
      } catch (Throwable ignored) {
         return new ItemStack[expectedLength];
      }
   }
}
