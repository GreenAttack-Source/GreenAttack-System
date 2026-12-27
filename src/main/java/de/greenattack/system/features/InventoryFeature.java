package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.scheduler.BukkitTask;

public final class InventoryFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   private static final String VANISHED_METADATA = "vanished";
   private final Set<UUID> vanishedPlayers = ConcurrentHashMap.newKeySet();
   private final Map<UUID, InventoryFeature.Inspection> inspections = new HashMap<>();
   private final Map<UUID, Set<Integer>> pendingInspectionChanges = new HashMap<>();
   private final Map<UUID, PermissionAttachment> tabVanishPermissionOverrides = new HashMap<>();
   private final OfflineInventoryStore offlineStore;
   private final ExecutorService offlineIoExecutor = Executors.newSingleThreadExecutor(r -> {
      Thread t = new Thread(r, "greenattack-invsee-offline");
      t.setDaemon(true);
      return t;
   });
   private BukkitTask periodicSnapshotTask;

   public InventoryFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "inventory");
      this.offlineStore = new OfflineInventoryStore(this.featureFile("offline-cache.yml"), plugin.getLogger());
      this.offlineStore.load();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      this.startSnapshotTask();
      for (Player online : Bukkit.getOnlinePlayers()) {
         this.offlineStore.captureOnlinePlayer(online, false);
      }
      if (!Bukkit.getOnlinePlayers().isEmpty()) {
         this.offlineStore.save();
      }
   }

   private void startSnapshotTask() {
      if (this.periodicSnapshotTask != null) {
         this.periodicSnapshotTask.cancel();
         this.periodicSnapshotTask = null;
      }
      if (!this.isEnabled() || !this.plugin.isEnabled()) {
         return;
      }
      // Alle 2 Minuten automatisch einen aktuellen Offline-Snapshot aller Online-Spieler sichern
      this.periodicSnapshotTask = Bukkit.getScheduler().runTaskTimer(this.plugin, () -> {
         if (!this.isEnabled() || Bukkit.getOnlinePlayers().isEmpty()) {
            return;
         }
         for (Player online : Bukkit.getOnlinePlayers()) {
            this.offlineStore.captureOnlinePlayer(online, false);
         }
         this.offlineStore.save();
      }, 20L * 120L, 20L * 120L);
   }

   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDieses Feature ist deaktiviert.");
         return true;
      }

      return switch (command.getName().toLowerCase(Locale.ROOT)) {
         case "vanish" -> this.toggleVanish(sender, args);
         case "invsee" -> this.inspectInventory(sender, args, false);
         case "ecsee" -> this.inspectInventory(sender, args, true);
         default -> false;
      };
   }

   private boolean toggleVanish(CommandSender sender, String[] args) {
      if (!this.hasVanishUsePermission(sender)) {
         this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
         return true;
      }

      if (sender instanceof Player player) {
         if (args.length != 0) {
            this.sendPath(player, "messages.usage-vanish", "&7Verwendung: &f/vanish");
            return true;
         }

         boolean nowVanished;
         if (this.vanishedPlayers.remove(player.getUniqueId())) {
            nowVanished = false;
            player.removeMetadata("vanished", this.plugin);

            for (Player viewer : Bukkit.getOnlinePlayers()) {
               if (viewer != player) {
                  viewer.showPlayer(this.plugin, player);
               }
            }

            this.refreshTabVanishPermissions();
            this.sendPath(player, "messages.vanish-off", "&aDu bist wieder sichtbar.");
         } else {
            nowVanished = true;
            this.vanishedPlayers.add(player.getUniqueId());
            player.setMetadata("vanished", new FixedMetadataValue(this.plugin, true));
            this.hideFromUnauthorizedViewers(player);
            this.refreshTabVanishPermissions();
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               if (player.isOnline() && this.vanishedPlayers.contains(player.getUniqueId())) {
                  this.hideFromUnauthorizedViewers(player);
               }
            });
            this.sendPath(player, "messages.vanish-on", "&aDu bist jetzt unsichtbar.");
         }

         this.plugin.getLogger().fine(player.getName() + (nowVanished ? " ist unsichtbar." : " ist wieder sichtbar."));
         return true;
      } else {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onVanishCommand(PlayerCommandPreprocessEvent event) {
      if (this.isEnabled()) {
         String message = event.getMessage();
         if (message != null && message.length() >= 2 && message.charAt(0) == '/') {
            String[] parts = message.substring(1).trim().split("\\s+");
            String label = parts[0].toLowerCase(Locale.ROOT);
            if (label.equals("vanish") || label.equals("v")) {
               event.setCancelled(true);
               this.toggleVanish(event.getPlayer(), Arrays.copyOfRange(parts, 1, parts.length));
            }
         }
      }
   }

   private boolean inspectInventory(CommandSender sender, String[] args, boolean enderChest) {
      String permissionPath = enderChest ? "permissions.ecsee" : "permissions.invsee";
      String permission = enderChest ? "system.ecsee" : "system.invsee";
      if (!this.hasPermission(sender, permissionPath, permission)) {
         this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
         return true;
      }

      if (!(sender instanceof Player viewer)) {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }

      if (args.length != 1) {
         this.sendPath(
            viewer,
            enderChest ? "messages.usage-ecsee" : "messages.usage-invsee",
            enderChest ? "&7Verwendung: &f/ecsee <Spieler>" : "&7Verwendung: &f/invsee <Spieler>"
         );
         return true;
      }

      boolean wantsModify = this.hasPermission(
         viewer,
         enderChest ? "permissions.ecsee-modify" : "permissions.invsee-modify",
         enderChest ? "system.ecsee.modify" : "system.invsee.modify"
      );

      // 1. Online-Spieler direkt live öffnen
      Player target = Bukkit.getOnlinePlayers().stream().filter(online -> online.getName().equalsIgnoreCase(args[0])).findFirst().orElse(null);
      if (target != null && (!this.vanishedPlayers.contains(target.getUniqueId()) || this.canSeeVanished(viewer))) {
         if (!enderChest && target.getUniqueId().equals(viewer.getUniqueId())) {
            this.sendPath(viewer, "messages.cannot-inspect-self", "&cDu kannst dein eigenes Inventar nicht mit /invsee bearbeiten.");
            return true;
         }
         if (enderChest && wantsModify) {
            viewer.openInventory(target.getEnderChest());
            String message = this.config.getString("messages.ecsee-opened", "&aDu siehst jetzt die Endertruhe von &e%player%&a.");
            this.send(viewer, message.replace("%player%", target.getName()));
            return true;
         }
         if (wantsModify && this.isAlreadyBeingEditedByOther(viewer.getUniqueId(), target.getUniqueId(), enderChest)) {
            this.sendPath(viewer, "messages.already-being-edited", "&cDieses Inventar wird bereits von einem anderen Teammitglied bearbeitet.");
            return true;
         }
         Inventory inventory = this.createOnlineInspectionMenu(target, enderChest);
         viewer.openInventory(inventory);
         this.inspections.put(
            viewer.getUniqueId(),
            new InventoryFeature.Inspection(target.getUniqueId(), target.getName(), enderChest, inventory, wantsModify, false, false, null, null, null, null)
         );
         String message = this.config
            .getString(
               enderChest ? "messages.ecsee-opened" : "messages.invsee-opened",
               enderChest ? "&aDu siehst jetzt die Endertruhe von &e%player%&a." : "&aDu siehst jetzt das Inventar von &e%player%&a."
            );
         this.send(viewer, message.replace("%player%", target.getName()));
         return true;
      }

      // 2. Offline-Spieler asynchron aus MPB & lokalem OfflineInventoryStore laden!
      String requestedName = args[0].trim();
      this.openOfflineInspectionAsync(viewer, requestedName, enderChest, wantsModify);
      return true;
   }

   private boolean isAlreadyBeingEditedByOther(UUID viewerId, UUID targetId, boolean enderChest) {
      for (Entry<UUID, InventoryFeature.Inspection> existing : this.inspections.entrySet()) {
         if (!existing.getKey().equals(viewerId)
            && existing.getValue().target().equals(targetId)
            && existing.getValue().enderChest() == enderChest
            && existing.getValue().modifiable()) {
            return true;
         }
      }
      return false;
   }

   private void openOfflineInspectionAsync(Player viewer, String requestedName, boolean enderChest, boolean wantsModify) {
      UUID viewerId = viewer.getUniqueId();
      OfflineInventoryStore.StoredPlayerData localByName = this.offlineStore.findByName(requestedName);
      OfflinePlayer cachedOffline = Bukkit.getOfflinePlayerIfCached(requestedName);
      UUID initialUuid = localByName != null ? localByName.uuid : (cachedOffline != null ? cachedOffline.getUniqueId() : null);
      String initialName = localByName != null && !localByName.playerName.isBlank()
         ? localByName.playerName
         : (cachedOffline != null && cachedOffline.getName() != null ? cachedOffline.getName() : requestedName);

      this.offlineIoExecutor.submit(() -> {
         MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
         UUID resolvedUuid = initialUuid;
         String resolvedName = initialName;

         if (resolvedUuid == null && mpb != null) {
            resolvedUuid = mpb.resolveUuidByNameFromMpb(requestedName);
         }

         if (resolvedUuid == null) {
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               Player v = Bukkit.getPlayer(viewerId);
               if (v != null && v.isOnline()) {
                  this.send(v, "&cSpieler &e" + requestedName + " &cwurde weder online noch in den Offline-Daten gefunden.");
               }
            });
            return;
         }

         OfflineInventoryStore.StoredPlayerData localData = this.offlineStore.get(resolvedUuid);
         if (localData != null && localData.playerName != null && !localData.playerName.isBlank()) {
            resolvedName = localData.playerName;
         }

         MySqlPlayerBridgeFeature.OfflineMpbInventory mpbInv = null;
         if (mpb != null && ((enderChest && mpb.isEnderchestSyncActive()) || (!enderChest && mpb.isInventorySyncActive()))) {
            mpbInv = mpb.loadOfflineInventoryFromMpb(resolvedUuid);
            if (mpbInv != null && mpbInv.playerName() != null && !mpbInv.playerName().isBlank()) {
               resolvedName = mpbInv.playerName();
            }
         }

         boolean useMpb = mpbInv != null && (enderChest ? mpbInv.hasEnderchest() : mpbInv.hasInventory());
         boolean useLocal = localData != null && (enderChest ? localData.hasEnderchestSnapshot() : localData.hasInventorySnapshot());
         // Falls lokal ein noch nicht angewendeter Pending-Patch vorliegt und kein MPB aktiv ist, lokalen Stand bevorzugen
         boolean localHasPending = localData != null && (enderChest ? localData.pendingEnderchestPatch : localData.pendingInventoryPatch);

         ItemStack[] storage = new ItemStack[OfflineInventoryStore.STORAGE_SIZE];
         ItemStack[] armor = new ItemStack[OfflineInventoryStore.ARMOR_SIZE];
         ItemStack[] offhand = new ItemStack[]{new ItemStack(Material.AIR)};
         ItemStack[] enderchest = new ItemStack[OfflineInventoryStore.ENDERCHEST_SIZE];
         boolean onlineElsewhere = false;
         String onlineServer = "";
         String sourceLabel;

         if (useMpb && !localHasPending) {
            storage = OfflineInventoryStore.resize(mpbInv.storage(), OfflineInventoryStore.STORAGE_SIZE);
            armor = OfflineInventoryStore.resize(mpbInv.armor(), OfflineInventoryStore.ARMOR_SIZE);
            offhand = new ItemStack[]{mpbInv.offhand() == null ? new ItemStack(Material.AIR) : mpbInv.offhand().clone()};
            enderchest = OfflineInventoryStore.resize(mpbInv.enderchest(), OfflineInventoryStore.ENDERCHEST_SIZE);
            onlineElsewhere = mpbInv.onlineElsewhere();
            onlineServer = mpbInv.onlineServerId();
            sourceLabel = "MySqlPlayerBridge";
         } else if (useLocal) {
            storage = OfflineInventoryStore.deserializeItems(localData.storageB64, OfflineInventoryStore.STORAGE_SIZE);
            armor = OfflineInventoryStore.deserializeItems(localData.armorB64, OfflineInventoryStore.ARMOR_SIZE);
            offhand = OfflineInventoryStore.deserializeItems(localData.offhandB64, 1);
            enderchest = OfflineInventoryStore.deserializeItems(localData.enderchestB64, OfflineInventoryStore.ENDERCHEST_SIZE);
            if (mpbInv != null && mpbInv.onlineElsewhere()) {
               onlineElsewhere = true;
               onlineServer = mpbInv.onlineServerId();
            }
            sourceLabel = "Lokal-Snapshot";
         } else {
            final String missingName = resolvedName;
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               Player v = Bukkit.getPlayer(viewerId);
               if (v != null && v.isOnline()) {
                  this.send(v, "&eFür &f" + missingName + " &eliegt noch kein Offline-Stand für "
                     + (enderChest ? "die Endertruhe" : "das Inventar")
                     + " vor &8(Spieler muss einmal gejoint/verlassen haben oder per MPB synchronisiert sein)&e.");
               }
            });
            return;
         }

         final UUID finalUuid = resolvedUuid;
         final String finalName = resolvedName;
         final boolean finalMpbBacked = useMpb;
         final boolean finalOnlineElsewhere = onlineElsewhere;
         final String finalOnlineServer = onlineServer;
         final String finalSource = sourceLabel;
         final ItemStack[] finalStorage = storage;
         final ItemStack[] finalArmor = armor;
         final ItemStack[] finalOffhand = offhand;
         final ItemStack[] finalEc = enderchest;

         Bukkit.getScheduler().runTask(this.plugin, () -> {
            Player v = Bukkit.getPlayer(viewerId);
            if (v == null || !v.isOnline() || !this.isEnabled()) {
               return;
            }
            // Falls Zielspieler während des asynchronen Ladens gerade online gekommen ist -> direkt live öffnen!
            Player nowOnline = Bukkit.getPlayer(finalUuid);
            if (nowOnline != null && nowOnline.isOnline()) {
               this.inspectInventory(v, new String[]{nowOnline.getName()}, enderChest);
               return;
            }

            boolean effectiveModify = wantsModify && !finalOnlineElsewhere;
            if (effectiveModify && this.isAlreadyBeingEditedByOther(viewerId, finalUuid, enderChest)) {
               this.sendPath(v, "messages.already-being-edited", "&cDieses Inventar wird bereits von einem anderen Teammitglied bearbeitet.");
               return;
            }

            Inventory menu = this.createOfflineInspectionMenu(finalName, enderChest, finalStorage, finalArmor, finalOffhand[0], finalEc);
            v.openInventory(menu);
            this.inspections.put(
               viewerId,
               new InventoryFeature.Inspection(
                  finalUuid, finalName, enderChest, menu, effectiveModify, true, finalMpbBacked,
                  finalStorage, finalArmor, finalOffhand, finalEc
               )
            );
            String modeTag = effectiveModify ? "&aBearbeitbar" : "&7Nur Lesen";
            this.send(v, "&aOffline-" + (enderChest ? "Endertruhe" : "Inventar") + " von &e" + finalName
               + " &ageöffnet &8(" + modeTag + " &8| &f" + finalSource + "&8)&a.");
            if (finalOnlineElsewhere) {
               String srv = (finalOnlineServer == null || finalOnlineServer.isBlank()) ? "anderem Server" : finalOnlineServer;
               this.send(v, "&eHinweis: &f" + finalName + " &eist gerade auf &f" + srv + " &eonline – Bearbeitung gesperrt, um Item-Verlust zu vermeiden.");
            }
         });
      });
   }

   private Inventory createOnlineInspectionMenu(Player target, boolean enderChest) {
      String titlePath = enderChest ? "gui.ecsee-title" : "gui.invsee-title";
      String titleDefault = enderChest ? "&8Endertruhe: &e%player%" : "&8Player: &e%player%";
      int size = enderChest ? 45 : 54;
      String title = color(this.config.getString(titlePath, titleDefault).replace("%player%", target.getName()));
      Inventory menu = Bukkit.createInventory(null, size, title);
      this.refreshInspectionMenu(menu, target, enderChest);
      return menu;
   }

   private Inventory createOfflineInspectionMenu(
      String targetName,
      boolean enderChest,
      ItemStack[] storage,
      ItemStack[] armor,
      ItemStack offhand,
      ItemStack[] enderchest
   ) {
      int size = enderChest ? 45 : 54;
      String title = color((enderChest ? "&8[Offline EC] &e" : "&8[Offline] &e") + targetName);
      Inventory menu = Bukkit.createInventory(null, size, title);
      this.fillMenuContents(menu, targetName, enderChest, storage, armor, offhand, enderchest);
      return menu;
   }

   private void refreshInspectionMenu(Inventory menu, Player target, boolean enderChest) {
      PlayerInventory pinv = target.getInventory();
      this.fillMenuContents(
         menu,
         target.getName(),
         enderChest,
         pinv.getStorageContents(),
         pinv.getArmorContents(),
         pinv.getItemInOffHand(),
         target.getEnderChest().getContents()
      );
   }

   private void fillMenuContents(
      Inventory menu,
      String targetName,
      boolean enderChest,
      ItemStack[] storage,
      ItemStack[] armor,
      ItemStack offhand,
      ItemStack[] enderchest
   ) {
      ItemStack filler = this.namedItem(Material.BLACK_STAINED_GLASS_PANE, " ");
      if (enderChest) {
         ItemStack[] safeEc = OfflineInventoryStore.resize(enderchest, OfflineInventoryStore.ENDERCHEST_SIZE);
         for (int slot = 0; slot < 27; slot++) {
            menu.setItem(slot, this.cloneItem(safeEc[slot]));
         }
         for (int slot = 27; slot < menu.getSize() - 1; slot++) {
            menu.setItem(slot, filler.clone());
         }
         ItemStack clearButton = this.namedItem(Material.BARRIER, this.config.getString("gui.clear-ecsee-name", "&c&lENDERTRUHE LEEREN"));
         this.setClearLore(clearButton, targetName);
         menu.setItem(menu.getSize() - 1, clearButton);
      } else {
         ItemStack[] safeStorage = OfflineInventoryStore.resize(storage, OfflineInventoryStore.STORAGE_SIZE);
         ItemStack[] safeArmor = OfflineInventoryStore.resize(armor, OfflineInventoryStore.ARMOR_SIZE);
         for (int menuSlot = 0; menuSlot < 36; menuSlot++) {
            int storageSlot = OfflineInventoryStore.menuSlotToStorageSlot(menuSlot);
            menu.setItem(menuSlot, this.cloneItem(safeStorage[storageSlot]));
         }
         for (int slot = 36; slot <= 44; slot++) {
            menu.setItem(slot, filler.clone());
         }
         menu.setItem(45, this.cloneItem(safeArmor[3]));
         menu.setItem(46, this.cloneItem(safeArmor[2]));
         menu.setItem(47, this.cloneItem(safeArmor[1]));
         menu.setItem(48, this.cloneItem(safeArmor[0]));
         menu.setItem(49, null);
         menu.setItem(50, this.cloneItem(offhand));
         menu.setItem(51, filler.clone());
         menu.setItem(52, filler.clone());
         ItemStack clearButton = this.namedItem(Material.BARRIER, this.config.getString("gui.clear-inventory-name", "&c&lINVENTAR LÖSCHEN"));
         this.setClearLore(clearButton, targetName);
         menu.setItem(53, clearButton);
      }
   }

   private void setClearLore(ItemStack item, String targetName) {
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.setLore(List.of(color("&7Löscht den Inhalt von &e" + targetName)));
         item.setItemMeta(meta);
      }
   }

   private ItemStack namedItem(Material material, String name) {
      ItemStack item = new ItemStack(material);
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(color(name));
         item.setItemMeta(meta);
      }
      return item;
   }

   private ItemStack cloneItem(ItemStack item) {
      return item == null ? null : item.clone();
   }

   private boolean canModifyInventory(Player viewer, InventoryFeature.Inspection inspection) {
      if (!this.isEnabled() || !inspection.modifiable()) {
         return false;
      }
      String permissionPath = inspection.enderChest() ? "permissions.ecsee-modify" : "permissions.invsee-modify";
      String permission = inspection.enderChest() ? "system.ecsee.modify" : "system.invsee.modify";
      return this.hasPermission(viewer, permissionPath, permission);
   }

   private boolean isEditableInspectionSlot(InventoryFeature.Inspection inspection, int slot) {
      return inspection.enderChest() ? slot >= 0 && slot < 27 : slot >= 0 && slot < 36 || slot >= 45 && slot <= 48 || slot == 50;
   }

   private void scheduleInvseeSync(Player viewer, InventoryFeature.Inspection inspection) {
      Bukkit.getScheduler().runTask(this.plugin, () -> {
         if (this.inspections.get(viewer.getUniqueId()) == inspection) {
            Set<Integer> changedSlots = this.pendingInspectionChanges.remove(viewer.getUniqueId());
            if (changedSlots != null && !changedSlots.isEmpty()) {
               if (inspection.offline()) {
                  this.applyOfflineInspectionMenu(inspection, changedSlots, false);
               } else {
                  Player target = Bukkit.getPlayer(inspection.target());
                  if (target != null && target.isOnline()) {
                     this.applyOnlineInspectionMenu(inspection, target, changedSlots);
                     target.updateInventory();
                  }
               }
            }
         }
      });
   }

   private void applyOnlineInspectionMenu(InventoryFeature.Inspection inspection, Player target, Set<Integer> changedSlots) {
      Inventory menu = inspection.inventory();
      if (inspection.enderChest()) {
         ItemStack[] contents = target.getEnderChest().getContents();
         for (int slot : changedSlots) {
            if (slot >= 0 && slot < 27) {
               contents[slot] = this.cloneItem(menu.getItem(slot));
            }
         }
         target.getEnderChest().setContents(contents);
         this.refreshInspectionMenu(menu, target, true);
      } else {
         PlayerInventory playerInventory = target.getInventory();
         ItemStack[] storage = playerInventory.getStorageContents();
         ItemStack[] armor = playerInventory.getArmorContents();
         boolean storageChanged = false;
         boolean armorChanged = false;

         for (int menuSlot : changedSlots) {
            if (menuSlot >= 0 && menuSlot < menu.getSize()) {
               if (menuSlot >= 45 && menuSlot <= 48) {
                  armor[OfflineInventoryStore.menuSlotToArmorIndex(menuSlot)] = this.cloneItem(menu.getItem(menuSlot));
                  armorChanged = true;
               } else if (menuSlot == 50) {
                  playerInventory.setItemInOffHand(this.cloneItem(menu.getItem(menuSlot)));
               } else if (menuSlot < 36) {
                  storage[OfflineInventoryStore.menuSlotToStorageSlot(menuSlot)] = this.cloneItem(menu.getItem(menuSlot));
                  storageChanged = true;
               }
            }
         }
         if (storageChanged) {
            playerInventory.setStorageContents(storage);
         }
         if (armorChanged) {
            playerInventory.setArmorContents(armor);
         }
         this.refreshInspectionMenu(menu, target, false);
      }
   }

   private void applyOfflineInspectionMenu(InventoryFeature.Inspection inspection, Set<Integer> changedSlots, boolean flushNow) {
      Inventory menu = inspection.inventory();
      if (inspection.enderChest()) {
         ItemStack[] ec = inspection.offlineEnderchest();
         if (ec == null) {
            return;
         }
         for (int slot : changedSlots) {
            if (slot >= 0 && slot < 27) {
               ec[slot] = this.cloneItem(menu.getItem(slot));
            }
         }
         this.persistOfflineState(inspection, flushNow);
      } else {
         ItemStack[] storage = inspection.offlineStorage();
         ItemStack[] armor = inspection.offlineArmor();
         ItemStack[] offhand = inspection.offlineOffhand();
         if (storage == null || armor == null || offhand == null) {
            return;
         }
         for (int menuSlot : changedSlots) {
            if (menuSlot >= 0 && menuSlot < menu.getSize()) {
               if (menuSlot >= 45 && menuSlot <= 48) {
                  armor[OfflineInventoryStore.menuSlotToArmorIndex(menuSlot)] = this.cloneItem(menu.getItem(menuSlot));
               } else if (menuSlot == 50) {
                  ItemStack item = this.cloneItem(menu.getItem(menuSlot));
                  offhand[0] = item == null ? new ItemStack(Material.AIR) : item;
               } else if (menuSlot < 36) {
                  storage[OfflineInventoryStore.menuSlotToStorageSlot(menuSlot)] = this.cloneItem(menu.getItem(menuSlot));
               }
            }
         }
         this.persistOfflineState(inspection, flushNow);
      }
   }

   private void persistOfflineState(InventoryFeature.Inspection inspection, boolean pushToMpb) {
      // Falls der Zielspieler inzwischen online ist -> direkt live anwenden statt offline parken!
      Player nowOnline = Bukkit.getPlayer(inspection.target());
      if (nowOnline != null && nowOnline.isOnline()) {
         if (inspection.enderChest() && inspection.offlineEnderchest() != null) {
            nowOnline.getEnderChest().setContents(OfflineInventoryStore.resize(inspection.offlineEnderchest(), OfflineInventoryStore.ENDERCHEST_SIZE));
         } else if (!inspection.enderChest() && inspection.offlineStorage() != null) {
            PlayerInventory pinv = nowOnline.getInventory();
            pinv.setStorageContents(OfflineInventoryStore.resize(inspection.offlineStorage(), OfflineInventoryStore.STORAGE_SIZE));
            pinv.setArmorContents(OfflineInventoryStore.resize(inspection.offlineArmor(), OfflineInventoryStore.ARMOR_SIZE));
            ItemStack off = (inspection.offlineOffhand() != null && inspection.offlineOffhand().length > 0 && inspection.offlineOffhand()[0] != null)
               ? inspection.offlineOffhand()[0] : new ItemStack(Material.AIR);
            pinv.setItemInOffHand(off);
         }
         nowOnline.updateInventory();
         this.offlineStore.captureOnlinePlayer(nowOnline, true);
         return;
      }

      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      boolean mpbSyncsThis = mpb != null && (inspection.enderChest() ? mpb.isEnderchestSyncActive() : mpb.isInventorySyncActive());

      if (inspection.enderChest()) {
         ItemStack[] ecCopy = OfflineInventoryStore.resize(inspection.offlineEnderchest(), OfflineInventoryStore.ENDERCHEST_SIZE);
         this.offlineStore.saveOfflineEnderchestEdit(inspection.target(), inspection.targetName(), ecCopy, !mpbSyncsThis);
         if (pushToMpb && mpbSyncsThis) {
            this.offlineIoExecutor.submit(() -> {
               boolean ok = mpb.saveOfflineInventoryToMpb(inspection.target(), null, null, null, ecCopy, false, true);
               if (!ok) {
                  // Fallback: lokalen Pending-Patch setzen falls MPB gerade nicht erreichbar war
                  this.offlineStore.saveOfflineEnderchestEdit(inspection.target(), inspection.targetName(), ecCopy, true);
               }
            });
         }
      } else {
         ItemStack[] stCopy = OfflineInventoryStore.resize(inspection.offlineStorage(), OfflineInventoryStore.STORAGE_SIZE);
         ItemStack[] arCopy = OfflineInventoryStore.resize(inspection.offlineArmor(), OfflineInventoryStore.ARMOR_SIZE);
         ItemStack offCopy = (inspection.offlineOffhand() != null && inspection.offlineOffhand().length > 0 && inspection.offlineOffhand()[0] != null)
            ? inspection.offlineOffhand()[0].clone() : new ItemStack(Material.AIR);
         this.offlineStore.saveOfflineInventoryEdit(inspection.target(), inspection.targetName(), stCopy, arCopy, offCopy, !mpbSyncsThis);
         if (pushToMpb && mpbSyncsThis) {
            this.offlineIoExecutor.submit(() -> {
               boolean ok = mpb.saveOfflineInventoryToMpb(inspection.target(), stCopy, arCopy, offCopy, null, true, false);
               if (!ok) {
                  this.offlineStore.saveOfflineInventoryEdit(inspection.target(), inspection.targetName(), stCopy, arCopy, offCopy, true);
               }
            });
         }
      }
   }

   private void clearInspectedInventory(Player viewer, InventoryFeature.Inspection inspection) {
      if (!this.canModifyInventory(viewer, inspection)) {
         this.sendPath(viewer, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
         return;
      }
      if (inspection.offline()) {
         if (inspection.enderChest()) {
            Arrays.fill(inspection.offlineEnderchest(), null);
         } else {
            Arrays.fill(inspection.offlineStorage(), null);
            Arrays.fill(inspection.offlineArmor(), null);
            inspection.offlineOffhand()[0] = new ItemStack(Material.AIR);
         }
         this.pendingInspectionChanges.remove(viewer.getUniqueId());
         this.fillMenuContents(
            inspection.inventory(),
            inspection.targetName(),
            inspection.enderChest(),
            inspection.offlineStorage(),
            inspection.offlineArmor(),
            inspection.offlineOffhand() != null ? inspection.offlineOffhand()[0] : null,
            inspection.offlineEnderchest()
         );
         this.persistOfflineState(inspection, true);
         String messagePath = inspection.enderChest() ? "messages.enderchest-cleared" : "messages.inventory-cleared";
         String messageDefault = inspection.enderChest()
            ? "&aDie Offline-Endertruhe von &e%player% &awurde geleert."
            : "&aDas Offline-Inventar von &e%player% &awurde gelöscht.";
         this.send(viewer, this.config.getString(messagePath, messageDefault).replace("%player%", inspection.targetName()));
         return;
      }

      Player target = Bukkit.getPlayer(inspection.target());
      if (target != null && target.isOnline()) {
         if (inspection.enderChest()) {
            target.getEnderChest().clear();
         } else {
            PlayerInventory targetInventory = target.getInventory();
            targetInventory.clear();
            targetInventory.setArmorContents(new ItemStack[4]);
            targetInventory.setItemInOffHand(new ItemStack(Material.AIR));
         }
         target.updateInventory();
         this.pendingInspectionChanges.remove(viewer.getUniqueId());
         this.refreshInspectionMenu(inspection.inventory(), target, inspection.enderChest());
         String messagePath = inspection.enderChest() ? "messages.enderchest-cleared" : "messages.inventory-cleared";
         String messageDefault = inspection.enderChest()
            ? "&aDie Endertruhe von &e%player% &awurde geleert."
            : "&aDas Inventar von &e%player% &awurde gelöscht.";
         this.send(viewer, this.config.getString(messagePath, messageDefault).replace("%player%", target.getName()));
      } else {
         this.sendPath(viewer, "messages.player-not-found", "&cDieser Spieler ist auf diesem Server nicht online.");
      }
   }

   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (this.isEnabled() && args.length == 1) {
         String commandName = command.getName().toLowerCase(Locale.ROOT);
         if (!commandName.equals("invsee") && !commandName.equals("ecsee")) {
            return List.of();
         }

         String permissionPath = commandName.equals("ecsee") ? "permissions.ecsee" : "permissions.invsee";
         String fallback = commandName.equals("ecsee") ? "system.ecsee" : "system.invsee";
         if (!this.hasPermission(sender, permissionPath, fallback)) {
            return List.of();
         }

         String partial = args[0].toLowerCase(Locale.ROOT);
         boolean seeVanished = !(sender instanceof Player) || this.canSeeVanished((Player) sender);
         Set<String> hiddenNames = new HashSet<>();
         if (!seeVanished) {
            for (UUID vanishedId : this.vanishedPlayers) {
               Player vanished = Bukkit.getPlayer(vanishedId);
               if (vanished != null) {
                  hiddenNames.add(vanished.getName().toLowerCase(Locale.ROOT));
               }
            }
         }
         List<String> result = new ArrayList<>();
         Set<String> seenLower = new HashSet<>();
         for (Player player : Bukkit.getOnlinePlayers()) {
            if ((seeVanished || !this.vanishedPlayers.contains(player.getUniqueId()))
               && player.getName().toLowerCase(Locale.ROOT).startsWith(partial)) {
               result.add(player.getName());
               seenLower.add(player.getName().toLowerCase(Locale.ROOT));
            }
         }
         for (OfflineInventoryStore.StoredPlayerData stored : this.offlineStore.allEntries()) {
            if (stored.playerName != null && !stored.playerName.isBlank()) {
               String low = stored.playerName.toLowerCase(Locale.ROOT);
               if (low.startsWith(partial) && !hiddenNames.contains(low) && seenLower.add(low)) {
                  result.add(stored.playerName);
               }
            }
         }
         for (String offline : OfflinePlayerNames.suggest(sender, partial)) {
            String low = offline.toLowerCase(Locale.ROOT);
            if (!hiddenNames.contains(low) && seenLower.add(low)) {
               result.add(offline);
            }
         }
         result.sort(String.CASE_INSENSITIVE_ORDER);
         return result;
      } else {
         return List.of();
      }
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void onPlayerJoin(PlayerJoinEvent event) {
      Player joining = event.getPlayer();
      UUID joiningId = joining.getUniqueId();

      // 1. Falls ein Admin gerade das Offline-Inventar dieses Spielers offen hat -> Änderungen sofort sichern & live anwenden!
      for (Entry<UUID, InventoryFeature.Inspection> entry : List.copyOf(this.inspections.entrySet())) {
         InventoryFeature.Inspection insp = entry.getValue();
         if (insp.offline() && insp.target().equals(joiningId)) {
            Player viewer = Bukkit.getPlayer(entry.getKey());
            Set<Integer> changed = this.pendingInspectionChanges.remove(entry.getKey());
            if (viewer != null && this.canModifyInventory(viewer, insp)) {
               if (changed != null && !changed.isEmpty()) {
                  this.applyOfflineInspectionMenu(insp, changed, false);
               }
               // Vollständigen Offline-Buffer direkt auf den gejointen Spieler anwenden
               this.persistOfflineState(insp, false);
               this.send(viewer, "&e" + joining.getName() + " &7ist gerade online gekommen – deine Offline-Änderungen wurden direkt übernommen.");
            }
            this.inspections.remove(entry.getKey());
            if (viewer != null && viewer.getOpenInventory().getTopInventory() == insp.inventory()) {
               viewer.closeInventory();
            }
         }
      }

      // 2. Ausstehende lokale Offline-Admin-Patches anwenden (nach 5 Ticks, damit Vanilla/MPB-Load sauber durch ist)
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (!joining.isOnline()) {
            return;
         }
         this.offlineStore.applyPendingPatchesOnJoin(joining);
         this.offlineStore.captureOnlinePlayer(joining, true);
      }, 10L);

      // 3. Vanish-Sichtbarkeit aktualisieren
      Bukkit.getScheduler().runTask(this.plugin, () -> {
         if (joining.isOnline()) {
            for (UUID uuid : this.vanishedPlayers) {
               Player vanished = Bukkit.getPlayer(uuid);
               if (vanished != null && vanished != joining) {
                  if (this.canSeeVanished(joining)) {
                     joining.showPlayer(this.plugin, vanished);
                  } else {
                     joining.hidePlayer(this.plugin, vanished);
                  }
               }
            }
            this.refreshTabVanishPermissions();
         }
      });
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onPlayerQuit(PlayerQuitEvent event) {
      Player leavingPlayer = event.getPlayer();
      UUID leaving = leavingPlayer.getUniqueId();

      // Zuerst laufende Online-Inspections auf diesen Spieler finalisieren, dann Offline-Snapshot sichern!
      for (Entry<UUID, InventoryFeature.Inspection> entry : List.copyOf(this.inspections.entrySet())) {
         InventoryFeature.Inspection insp = entry.getValue();
         if (!insp.offline() && insp.target().equals(leaving)) {
            Player viewer = Bukkit.getPlayer(entry.getKey());
            Set<Integer> changed = this.pendingInspectionChanges.remove(entry.getKey());
            if (changed != null && !changed.isEmpty() && viewer != null && this.canModifyInventory(viewer, insp)) {
               this.applyOnlineInspectionMenu(insp, leavingPlayer, changed);
            }
            this.inspections.remove(entry.getKey());
            if (viewer != null) {
               viewer.closeInventory();
            }
         }
      }

      this.offlineStore.captureOnlinePlayer(leavingPlayer, true);

      this.vanishedPlayers.remove(leaving);
      leavingPlayer.removeMetadata("vanished", this.plugin);
      PermissionAttachment attachment = this.tabVanishPermissionOverrides.remove(leaving);
      if (attachment != null) {
         attachment.remove();
      }
      this.refreshTabVanishPermissions();
      this.inspections.remove(leaving);
      this.pendingInspectionChanges.remove(leaving);
   }

   @EventHandler(ignoreCancelled = true)
   public void onInventoryClick(InventoryClickEvent event) {
      if (event.getWhoClicked() instanceof Player viewer) {
         InventoryFeature.Inspection inspection = this.inspections.get(viewer.getUniqueId());
         if (inspection != null && event.getView().getTopInventory() == inspection.inventory()) {
            if (!this.isEnabled()) {
               event.setCancelled(true);
               viewer.closeInventory();
               return;
            }
            int rawSlot = event.getRawSlot();
            if (rawSlot == inspection.inventory().getSize() - 1) {
               event.setCancelled(true);
               this.clearInspectedInventory(viewer, inspection);
            } else if (event.getAction().name().equals("COLLECT_TO_CURSOR")) {
               event.setCancelled(true);
            } else if (!this.canModifyInventory(viewer, inspection)) {
               if (rawSlot >= 0 && rawSlot < event.getView().getTopInventory().getSize() || event.isShiftClick()) {
                  event.setCancelled(true);
               }
            } else {
               if (rawSlot >= 0 && rawSlot < event.getView().getTopInventory().getSize()) {
                  if (!this.isEditableInspectionSlot(inspection, rawSlot)) {
                     event.setCancelled(true);
                     return;
                  }
                  this.pendingInspectionChanges.computeIfAbsent(viewer.getUniqueId(), ignored -> new HashSet<>()).add(rawSlot);
                  this.scheduleInvseeSync(viewer, inspection);
               } else if (event.isShiftClick()) {
                  event.setCancelled(true);
               }
            }
         }
      }
   }

   @EventHandler(ignoreCancelled = true)
   public void onInventoryDrag(InventoryDragEvent event) {
      if (event.getWhoClicked() instanceof Player viewer) {
         InventoryFeature.Inspection inspection = this.inspections.get(viewer.getUniqueId());
         if (inspection != null && event.getView().getTopInventory() == inspection.inventory()) {
            boolean touchesTop = event.getRawSlots().stream().anyMatch(slotx -> slotx >= 0 && slotx < event.getView().getTopInventory().getSize());
            if (touchesTop) {
               if (!this.canModifyInventory(viewer, inspection)) {
                  event.setCancelled(true);
               } else {
                  boolean touchesLockedSlot = event.getRawSlots()
                     .stream()
                     .anyMatch(slotx -> slotx >= 0 && slotx < inspection.inventory().getSize() && !this.isEditableInspectionSlot(inspection, slotx));
                  if (touchesLockedSlot) {
                     event.setCancelled(true);
                  } else {
                     Set<Integer> changedSlots = this.pendingInspectionChanges.computeIfAbsent(viewer.getUniqueId(), ignored -> new HashSet<>());
                     for (int slot : event.getRawSlots()) {
                        if (slot >= 0 && slot < inspection.inventory().getSize()) {
                           changedSlots.add(slot);
                        }
                     }
                     this.scheduleInvseeSync(viewer, inspection);
                  }
               }
            }
         }
      }
   }

   @EventHandler(ignoreCancelled = true)
   public void onInventoryClose(InventoryCloseEvent event) {
      if (event.getPlayer() instanceof Player viewer) {
         InventoryFeature.Inspection inspection = this.inspections.remove(viewer.getUniqueId());
         if (inspection != null && event.getView().getTopInventory() == inspection.inventory()) {
            Set<Integer> changedSlots = this.pendingInspectionChanges.remove(viewer.getUniqueId());
            if (this.canModifyInventory(viewer, inspection)) {
               if (inspection.offline()) {
                  if (changedSlots != null && !changedSlots.isEmpty()) {
                     this.applyOfflineInspectionMenu(inspection, changedSlots, true);
                  } else {
                     // Auch wenn die letzte Änderung bereits per Tick in den Offline-Buffer ging -> sauber in MPB pushen!
                     this.persistOfflineState(inspection, true);
                  }
                  this.send(viewer, "&aOffline-Änderungen für &e" + inspection.targetName() + " &agespeichert.");
               } else if (changedSlots != null && !changedSlots.isEmpty()) {
                  Player target = Bukkit.getPlayer(inspection.target());
                  if (target != null && target.isOnline()) {
                     this.applyOnlineInspectionMenu(inspection, target, changedSlots);
                     target.updateInventory();
                  }
               }
            }
         }
      }
   }

   @EventHandler(ignoreCancelled = true)
   public void onVanishedPlayerDamaged(EntityDamageByEntityEvent event) {
      if (event.getEntity() instanceof Player target
         && this.vanishedPlayers.contains(target.getUniqueId())
         && event.getDamager() instanceof Player attacker
         && !this.canSeeVanished(attacker)) {
         event.setCancelled(true);
      } else if (event.getDamager() instanceof Player attacker && this.vanishedPlayers.contains(attacker.getUniqueId()) && event.getEntity() != attacker) {
         event.setCancelled(true);
      }
   }

   @EventHandler(ignoreCancelled = true)
   public void onVanishedPlayerTargeted(EntityTargetLivingEntityEvent event) {
      if (event.getTarget() instanceof Player target && this.vanishedPlayers.contains(target.getUniqueId())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(ignoreCancelled = true)
   public void onVanishedPlayerPickup(EntityPickupItemEvent event) {
      if (event.getEntity() instanceof Player player && this.vanishedPlayers.contains(player.getUniqueId())) {
         event.setCancelled(true);
      }
   }

   @EventHandler
   public void onVanishedPlayerChat(AsyncChatEvent event) {
      if (this.vanishedPlayers.contains(event.getPlayer().getUniqueId())) {
         event.viewers().removeIf(audience -> audience instanceof Player viewer && !this.canSeeVanished(viewer));
      }
   }

   public void reloadFeature() {
      this.reload();
      this.offlineStore.load();
      this.startSnapshotTask();
      if (!this.isEnabled()) {
         this.clearVanishes();
         this.closeAllInspections();
      }
   }

   public void shutdownFeature() {
      if (this.periodicSnapshotTask != null) {
         this.periodicSnapshotTask.cancel();
         this.periodicSnapshotTask = null;
      }
      this.clearVanishes();
      this.closeAllInspections();
      for (Player online : Bukkit.getOnlinePlayers()) {
         this.offlineStore.captureOnlinePlayer(online, false);
      }
      this.offlineStore.save();
      this.offlineIoExecutor.shutdown();
      try {
         this.offlineIoExecutor.awaitTermination(3, TimeUnit.SECONDS);
      } catch (InterruptedException ignored) {
         Thread.currentThread().interrupt();
      }
   }

   private void closeAllInspections() {
      for (Entry<UUID, InventoryFeature.Inspection> entry : List.copyOf(this.inspections.entrySet())) {
         Player viewer = Bukkit.getPlayer(entry.getKey());
         InventoryFeature.Inspection insp = entry.getValue();
         Set<Integer> changed = this.pendingInspectionChanges.remove(entry.getKey());
         if (viewer != null && this.canModifyInventory(viewer, insp)) {
            if (insp.offline()) {
               if (changed != null && !changed.isEmpty()) {
                  this.applyOfflineInspectionMenu(insp, changed, true);
               } else {
                  this.persistOfflineState(insp, true);
               }
            } else if (changed != null && !changed.isEmpty()) {
               Player target = Bukkit.getPlayer(insp.target());
               if (target != null && target.isOnline()) {
                  this.applyOnlineInspectionMenu(insp, target, changed);
                  target.updateInventory();
               }
            }
         }
         this.inspections.remove(entry.getKey());
         if (viewer != null && viewer.getOpenInventory().getTopInventory() == insp.inventory()) {
            viewer.closeInventory();
         }
      }
      this.inspections.clear();
      this.pendingInspectionChanges.clear();
   }

   private void clearVanishes() {
      for (UUID uuid : List.copyOf(this.vanishedPlayers)) {
         Player vanished = Bukkit.getPlayer(uuid);
         if (vanished != null) {
            vanished.removeMetadata("vanished", this.plugin);
            for (Player viewer : Bukkit.getOnlinePlayers()) {
               if (viewer != vanished) {
                  viewer.showPlayer(this.plugin, vanished);
               }
            }
         }
      }
      this.vanishedPlayers.clear();
      for (PermissionAttachment attachment : List.copyOf(this.tabVanishPermissionOverrides.values())) {
         attachment.remove();
      }
      this.tabVanishPermissionOverrides.clear();
   }

   private boolean canSeeVanished(Player player) {
      return this.hasFeaturePermission(player, this.config.getString("permissions.vanish-see", "system.vanish.see"));
   }

   private boolean hasVanishUsePermission(CommandSender sender) {
      String configured = this.config.getString("permissions.vanish", "system.vanish");
      String usePermission = this.config.getString("permissions.vanish-use", "system.vanish.use");
      return this.hasFeaturePermission(sender, configured) || this.hasFeaturePermission(sender, usePermission);
   }

   private void hideFromUnauthorizedViewers(Player vanished) {
      for (Player viewer : Bukkit.getOnlinePlayers()) {
         if (viewer != vanished) {
            if (this.canSeeVanished(viewer)) {
               viewer.showPlayer(this.plugin, vanished);
            } else {
               viewer.hidePlayer(this.plugin, vanished);
            }
         }
      }
   }

   private void refreshTabVanishPermissions() {
      boolean anyVanished = !this.vanishedPlayers.isEmpty();
      for (Player viewer : Bukkit.getOnlinePlayers()) {
         if (!anyVanished) {
            this.removeTabVanishOverride(viewer.getUniqueId());
         } else {
            PermissionAttachment attachment = this.tabVanishPermissionOverrides
               .computeIfAbsent(viewer.getUniqueId(), ignored -> viewer.addAttachment(this.plugin));
            attachment.setPermission("tab.seevanished", this.canSeeVanished(viewer));
         }
      }
   }

   private void removeTabVanishOverride(UUID viewerId) {
      PermissionAttachment attachment = this.tabVanishPermissionOverrides.remove(viewerId);
      if (attachment != null) {
         attachment.remove();
      }
   }

   private boolean hasPermission(CommandSender sender, String path, String fallback) {
      return this.hasFeaturePermission(sender, this.config.getString(path, fallback));
   }

   private record Inspection(
      UUID target,
      String targetName,
      boolean enderChest,
      Inventory inventory,
      boolean modifiable,
      boolean offline,
      boolean mpbBacked,
      ItemStack[] offlineStorage,
      ItemStack[] offlineArmor,
      ItemStack[] offlineOffhand,
      ItemStack[] offlineEnderchest
   ) {
   }
}
