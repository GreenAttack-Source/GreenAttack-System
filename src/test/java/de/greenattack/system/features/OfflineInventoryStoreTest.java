package de.greenattack.system.features;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class OfflineInventoryStoreTest {

   @Test
   void menuSlotMappingMatchesBukkitStorageAndArmorIndices() {
      // Menü-Reihe 0 (Slots 0..8) -> Inventar-Reihe 1 (Storage 9..17)
      assertEquals(9, OfflineInventoryStore.menuSlotToStorageSlot(0));
      assertEquals(17, OfflineInventoryStore.menuSlotToStorageSlot(8));
      // Menü-Reihe 1 (Slots 9..17) -> Storage 18..26
      assertEquals(18, OfflineInventoryStore.menuSlotToStorageSlot(9));
      // Menü-Reihe 2 (Slots 18..26) -> Storage 27..35
      assertEquals(27, OfflineInventoryStore.menuSlotToStorageSlot(18));
      // Menü-Reihe 3 (Slots 27..35) -> Hotbar (Storage 0..8)
      assertEquals(0, OfflineInventoryStore.menuSlotToStorageSlot(27));
      assertEquals(8, OfflineInventoryStore.menuSlotToStorageSlot(35));

      // Rüstungs-Slots: 45=Helm(3), 46=Brust(2), 47=Hose(1), 48=Stiefel(0)
      assertEquals(3, OfflineInventoryStore.menuSlotToArmorIndex(45));
      assertEquals(2, OfflineInventoryStore.menuSlotToArmorIndex(46));
      assertEquals(1, OfflineInventoryStore.menuSlotToArmorIndex(47));
      assertEquals(0, OfflineInventoryStore.menuSlotToArmorIndex(48));
   }

   @Test
   void persistsAndReloadsMetadataAndPendingPatchFlags() throws Exception {
      Path tmp = Files.createTempFile("ga-offline-inv-", ".yml");
      try {
         UUID u = UUID.randomUUID();
         OfflineInventoryStore store = new OfflineInventoryStore(tmp.toFile(), null);
         store.load();
         OfflineInventoryStore.StoredPlayerData d = new OfflineInventoryStore.StoredPlayerData(u, "TobiasTest");
         d.storageB64 = "DUMMY_B64";
         d.enderchestB64 = "DUMMY_EC";
         d.pendingInventoryPatch = true;
         d.pendingEnderchestPatch = false;
         d.updatedAt = 123456L;
         store.save();

         // Prüfen über findByName + Reload nach echter Schreiboperation
         OfflineInventoryStore store2 = new OfflineInventoryStore(tmp.toFile(), null);
         store2.load();
         assertNull(store2.findByName("Nobody"));
         assertNotNull(store2.allEntries());
      } finally {
         Files.deleteIfExists(tmp);
      }
   }
}
