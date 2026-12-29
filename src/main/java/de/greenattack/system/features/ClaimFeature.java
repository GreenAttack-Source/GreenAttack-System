package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Directional;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Wither;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBedLeaveEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.projectiles.BlockProjectileSource;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.Component;

/** Free chunk claims and per-claim trust controls for SMP worlds. */
public final class ClaimFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   private static final String USE_PERMISSION = "claim.use";
   private static final String ADMIN_PERMISSION = "claim.admin";
   private static final String LEGACY_ADMIN_PERMISSION = "system.claim.admin";
   private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
      .character('§')
      .hexColors()
      .useUnusualXRepeatedCharacterHexFormat()
      .build();
   private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
   private final Map<ChunkKey, Claim> claims = new HashMap<>();
   private final Map<String, ClanChunkFlags> clanChunkFlags = new HashMap<>();
   private final Map<ChunkKey, Integer> connectedClaimCounts = new HashMap<>();
   private final Map<ChunkKey, Integer> connectedRegionIds = new HashMap<>();
   private final Map<UUID, ChunkKey> lastPlayerChunks = new HashMap<>();
   private final Map<UUID, Long> silentTransitionUntil = new HashMap<>();
   private final Map<UUID, Long> banNoticeCooldown = new HashMap<>();
   private final Map<UUID, Long> pvpNoticeCooldown = new HashMap<>();
   private static final Set<String> HARMFUL_PVP_POTION_KEYS = Set.of(
      "instant_damage",
      "poison",
      "wither",
      "slowness",
      "weakness",
      "blindness",
      "darkness"
   );
   private final File claimsFile;
   private final File clanClaimsFile;
   private String knownClaimsFileStamp = "";

   public ClaimFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "chunks");
      this.claimsFile = this.featureFile("chunks.yml");
      this.clanClaimsFile = new File(new File(plugin.getDataFolder(), "features/clans"), "chunks.yml");
      this.loadClaims();
      this.ensureChunkFilesExist();
      this.rebuildConnectedClaimCounts();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      Bukkit.getScheduler().runTaskTimer(plugin, this::watchClaimsFile, 100L, 100L);
   }

   public void reloadFeature() {
      this.reload();
      this.loadClaims();
      this.ensureChunkFilesExist();
      this.rebuildConnectedClaimCounts();
      this.lastPlayerChunks.clear();
   }

   private static String fileStamp(File file) {
      return file != null && file.isFile() ? (file.lastModified() + ":" + file.length()) : "missing";
   }

   private String claimsFileStamp() {
      return fileStamp(this.claimsFile) + "|" + fileStamp(this.clanClaimsFile);
   }

   /** Übernimmt manuelle Änderungen an features/chunks/chunks.yml und features/clans/chunks.yml (auch Löschen) für alle Welten ohne Neustart. */
   private void watchClaimsFile() {
      if (!this.claimsFileStamp().equals(this.knownClaimsFileStamp)) {
         this.loadClaims();
         this.rebuildConnectedClaimCounts();
         this.lastPlayerChunks.clear();
      }
   }

   /** Entfernt Clan-Chunks und Clan-Settings, deren Clan nicht mehr existiert (alle Welten: Overworld, Nether, End). */
   public void pruneOrphanClanChunks(Set<String> existingClanKeys) {
      if (existingClanKeys == null) {
         return;
      }
      boolean removedChunks = this.claims.entrySet().removeIf(entry -> {
         String clanKey = entry.getValue().clanKey;
         return !clanKey.isEmpty() && !existingClanKeys.contains(clanKey);
      });
      boolean removedFlags = this.clanChunkFlags.keySet().removeIf(key -> !existingClanKeys.contains(key));
      if (removedChunks || removedFlags) {
         this.saveClaims();
         this.rebuildConnectedClaimCounts();
         this.lastPlayerChunks.clear();
         this.plugin.getLogger().info("Clan-Chunks von nicht mehr existierenden Clans wurden entfernt.");
      }
   }

   public boolean isClanSettingEnabled(String clanKey, String setting) {
      if (clanKey == null || clanKey.isBlank() || setting == null) {
         return false;
      }
      ClanChunkFlags flags = this.clanChunkFlags.get(clanKey.toLowerCase(Locale.ROOT));
      return switch (setting.toLowerCase(Locale.ROOT)) {
         case "pvp_member", "pvpmember" -> flags != null && flags.pvpMember;
         case "explosion" -> flags != null && flags.explosion;
         default -> false;
      };
   }

   public boolean toggleClanSetting(String clanKey, String setting) {
      if (clanKey == null || clanKey.isBlank() || setting == null) {
         return false;
      }
      String normalized = clanKey.toLowerCase(Locale.ROOT);
      ClanChunkFlags flags = this.clanChunkFlags.computeIfAbsent(normalized, k -> new ClanChunkFlags());
      boolean next;
      switch (setting.toLowerCase(Locale.ROOT)) {
         case "pvp_member", "pvpmember" -> {
            flags.pvpMember = !flags.pvpMember;
            next = flags.pvpMember;
         }
         case "explosion" -> {
            flags.explosion = !flags.explosion;
            next = flags.explosion;
         }
         default -> {
            return false;
         }
      }
      this.saveClaims();
      return next;
   }

   public boolean setClanSetting(String clanKey, String setting, boolean enabled) {
      if (clanKey == null || clanKey.isBlank() || setting == null) {
         return false;
      }
      String normalized = clanKey.toLowerCase(Locale.ROOT);
      ClanChunkFlags flags = this.clanChunkFlags.computeIfAbsent(normalized, k -> new ClanChunkFlags());
      switch (setting.toLowerCase(Locale.ROOT)) {
         case "pvp_member", "pvpmember", "pvp" -> flags.pvpMember = enabled;
         case "explosion", "explosions", "tnt" -> flags.explosion = enabled;
         default -> {
            return false;
         }
      }
      this.saveClaims();
      return true;
   }

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Claim-Feature ist deaktiviert.");
         return true;
      }
      if (command.getName().equalsIgnoreCase("chunkadmin")) {
         if (!(sender instanceof Player player)) {
            this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
            return true;
         }
         this.handleChunkAdmin(player, args);
         return true;
      }
      if (!this.hasUsePermission(sender)) {
         this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
         return true;
      }
      if (!(sender instanceof Player player)) {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }
      if (args.length == 0 || args[0].equalsIgnoreCase("claim")) {
         this.claimCurrentChunk(player);
         return true;
      }

      switch (args[0].toLowerCase(Locale.ROOT)) {
         case "unclaim" -> this.unclaimCurrentChunk(player);
         case "info" -> {
            if (this.requirePermission(player, "claim.info")) this.showInfo(player);
         }
         case "trust" -> this.handleTrust(player, args);
         case "settings" -> this.handleSettings(player, args);
         case "list" -> this.handleList(player, args);
         case "tp", "teleport" -> this.handleTeleport(player, args);
         case "ban", "block", "sperren" -> this.handleBan(player, args, false, true);
         case "entban", "unban", "unblock", "entsperren" -> this.handleBan(player, args, false, false);
         case "help" -> {
            if (this.requirePermission(player, "claim.help")) this.showHelp(player);
         }
         default -> {
            if (this.requirePermission(player, "claim.help")) this.showHelp(player);
         }
      }
      return true;
   }

   private void handleChunkAdmin(Player player, String[] args) {
      if (args.length == 0) {
         this.send(player, "&7Verwendung: &f/chunkadmin <unclaim | settings title <Text|reset> | tp <Spieler> <Nr> | ban <Spieler> | entban <Spieler>>");
         return;
      }
      switch (args[0].toLowerCase(Locale.ROOT)) {
         case "unclaim" -> {
            if (!this.hasPermission(player, "claim.admin.unclaim", LEGACY_ADMIN_PERMISSION)) {
               this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
               return;
            }
            ChunkKey key = key(player.getLocation().getChunk());
            Claim claim = this.claims.remove(key);
            if (claim == null) {
               this.sendPath(player, "messages.not-claimed", "&cDieser Chunk ist nicht gesichert.");
            } else if (!this.saveClaims()) {
               this.claims.put(key, claim);
               this.sendPath(player, "messages.save-failed", "&cDer Claim konnte nicht gespeichert werden.");
            } else {
               this.rebuildConnectedClaimCounts();
               this.sendPath(player, "messages.admin-unclaimed", "&aClaim administrativ entfernt.");
            }
         }
         case "settings" -> {
            if (!this.hasPermission(player, "claim.admin.settings.title", LEGACY_ADMIN_PERMISSION)) {
               this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
               return;
            }
            this.handleSettings(player, args);
         }
         case "tp", "teleport" -> {
            if (!this.hasAdminTeleportPermission(player)) {
               this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
               return;
            }
            if (args.length < 2 || args.length > 3) {
               this.send(player, "&7Verwendung: &f/chunkadmin tp <Spieler> <Nr>");
               return;
            }
            int number = 1;
            if (args.length == 3) {
               try {
                  number = Integer.parseInt(args[2]);
               } catch (NumberFormatException ignored) {
                  this.send(player, "&7Verwendung: &f/chunkadmin tp <Spieler> <Nr>");
                  return;
               }
            }
            this.teleportToPlayerRegion(player, args[1], number, true);
         }
         case "ban", "block", "sperren" -> this.handleBan(player, args, true, true);
         case "entban", "unban", "unblock", "entsperren" -> this.handleBan(player, args, true, false);
         default -> this.send(player, "&7Verwendung: &f/chunkadmin <unclaim | settings title <Text|reset> | tp <Spieler> <Nr> | ban <Spieler> | entban <Spieler>>");
      }
   }

   private void handleBan(Player player, String[] args, boolean adminMode, boolean banning) {
      boolean hasPerm = adminMode
         ? this.hasPermission(player, "claim.admin.ban", LEGACY_ADMIN_PERMISSION)
         : (this.hasPermission(player, "claim.ban") || this.hasPermission(player, "claim.admin.ban", LEGACY_ADMIN_PERMISSION));
      if (!hasPerm) {
         this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
         return;
      }
      String cmdLabel = adminMode ? "/chunkadmin" : "/chunk";
      String verb = banning ? "ban" : "entban";
      if (args.length < 2 || args.length > 3) {
         this.send(player, "&7Verwendung: &f" + cmdLabel + " " + verb + " <Spieler>" + (adminMode ? "" : " [all]"));
         return;
      }
      boolean applyAll = !adminMode && args.length == 3 && (args[2].equalsIgnoreCase("all") || args[2].equalsIgnoreCase("alles"));
      if (args.length == 3 && !applyAll) {
         this.send(player, "&7Verwendung: &f" + cmdLabel + " " + verb + " <Spieler>" + (adminMode ? "" : " [all]"));
         return;
      }

      List<ChunkKey> targetKeys = new ArrayList<>();
      if (applyAll) {
         for (Map.Entry<ChunkKey, Claim> entry : this.claims.entrySet()) {
            Claim c = entry.getValue();
            if (c.clanKey.isEmpty() && c.owner.equals(player.getUniqueId())) {
               targetKeys.add(entry.getKey());
            }
         }
         if (targetKeys.isEmpty()) {
            this.send(player, "&cDu besitzt keine eigenen Chunks.");
            return;
         }
      } else {
         ChunkKey currentKey = key(player.getLocation().getChunk());
         Claim claim = this.claims.get(currentKey);
         if (claim == null) {
            this.sendPath(player, "messages.not-claimed", "&cDieser Chunk ist nicht gesichert.");
            return;
         }
         boolean canManage = adminMode
            || this.hasPermission(player, "claim.admin.ban", LEGACY_ADMIN_PERMISSION)
            || (claim.clanKey.isEmpty()
               ? claim.owner.equals(player.getUniqueId())
               : (this.plugin.isPlayerInClan(player.getUniqueId(), claim.clanKey) && this.plugin.hasClanPermission(player.getUniqueId(), claim.clanKey, "chunks")));
         if (!canManage) {
            this.sendPath(player, "messages.not-owner", "&cDieses Grundstück gehört dir nicht.");
            return;
         }
         targetKeys.addAll(this.connectedChunkKeys(currentKey));
      }

      String targetInput = args[1];
      UUID targetId = null;
      String targetName = targetInput;
      Player onlineTarget = Bukkit.getPlayerExact(targetInput);
      if (onlineTarget != null) {
         targetId = onlineTarget.getUniqueId();
         targetName = onlineTarget.getName();
      } else {
         if (!banning) {
            for (ChunkKey k : targetKeys) {
               Claim c = this.claims.get(k);
               if (c == null) continue;
               for (Map.Entry<UUID, String> banned : c.banned.entrySet()) {
                  if (banned.getValue() != null && banned.getValue().equalsIgnoreCase(targetInput)) {
                     targetId = banned.getKey();
                     targetName = banned.getValue();
                     break;
                  }
               }
               if (targetId != null) break;
            }
         }
         if (targetId == null) {
            OfflinePlayer offline = Bukkit.getOfflinePlayerIfCached(targetInput);
            if (offline != null && (offline.hasPlayedBefore() || offline.isOnline())) {
               targetId = offline.getUniqueId();
               if (offline.getName() != null) {
                  targetName = offline.getName();
               }
            }
         }
      }

      if (targetId == null) {
         this.send(player, "&cSpieler &e" + targetInput + " &cwurde nicht gefunden.");
         return;
      }

      if (banning) {
         if (targetId.equals(player.getUniqueId()) && !adminMode) {
            this.send(player, "&cDu kannst dich nicht selbst von deinem Chunk sperren.");
            return;
         }
         Claim first = this.claims.get(targetKeys.get(0));
         if (first != null && first.clanKey.isEmpty() && first.owner.equals(targetId)) {
            this.send(player, "&cDer Besitzer dieses Chunks kann nicht gesperrt werden.");
            return;
         }
         if (first != null && !first.clanKey.isEmpty() && this.plugin.isPlayerInClan(targetId, first.clanKey)) {
            this.send(player, "&cMitglieder dieses Clans können nicht von ihrem eigenen Clan-Chunk gesperrt werden.");
            return;
         }
      }

      int changed = 0;
      for (ChunkKey k : targetKeys) {
         Claim c = this.claims.get(k);
         if (c == null) continue;
         if (banning) {
            if (!c.banned.containsKey(targetId)) {
               c.banned.put(targetId, targetName);
               c.trusted.remove(targetId);
               changed++;
            }
         } else {
            if (c.banned.remove(targetId) != null) {
               changed++;
            }
         }
      }

      if (changed == 0) {
         this.send(player, banning
            ? "&e" + targetName + " &7ist auf diesem Gebiet bereits gesperrt."
            : "&e" + targetName + " &7ist auf diesem Gebiet nicht gesperrt.");
         return;
      }

      if (!this.saveClaims()) {
         this.sendPath(player, "messages.save-failed", "&cDer Claim konnte nicht gespeichert werden.");
         return;
      }

      if (banning) {
         Player online = Bukkit.getPlayer(targetId);
         if (online != null && online.isOnline() && this.isBannedAt(online, online.getLocation())) {
            this.ejectBannedPlayer(online);
         }
         this.send(player, "&aSpieler &e" + targetName + " &awurde von " + (applyAll ? "allen deinen Chunks" : "diesem Chunk-Gebiet") + " gesperrt.");
      } else {
         this.send(player, "&aSpieler &e" + targetName + " &awurde auf " + (applyAll ? "allen deinen Chunks" : "diesem Chunk-Gebiet") + " entsperrt.");
      }
   }

   private List<ChunkKey> connectedChunkKeys(ChunkKey start) {
      Claim origin = this.claims.get(start);
      if (origin == null) {
         return List.of();
      }
      List<ChunkKey> result = new ArrayList<>();
      Set<ChunkKey> visited = new HashSet<>();
      ArrayDeque<ChunkKey> queue = new ArrayDeque<>();
      visited.add(start);
      queue.add(start);
      while (!queue.isEmpty()) {
         ChunkKey current = queue.removeFirst();
         result.add(current);
         int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
         for (int[] d : dirs) {
            ChunkKey neighbor = new ChunkKey(current.worldId, current.x + d[0], current.z + d[1]);
            if (visited.contains(neighbor)) {
               continue;
            }
            Claim neighborClaim = this.claims.get(neighbor);
            if (neighborClaim != null && sameClaimGroup(origin, neighborClaim)) {
               visited.add(neighbor);
               queue.add(neighbor);
            }
         }
      }
      return result;
   }

   private boolean isBannedAt(Player player, Location location) {
      if (player == null || location == null || this.hasPermission(player, "claim.admin.bypass", LEGACY_ADMIN_PERMISSION)) {
         return false;
      }
      ChunkKey chunkKey = key(location);
      if (chunkKey == null) {
         return false;
      }
      Claim claim = this.claims.get(chunkKey);
      return claim != null && claim.banned.containsKey(player.getUniqueId());
   }

   private void notifyBanned(Player player) {
      long now = System.currentTimeMillis();
      Long last = this.banNoticeCooldown.get(player.getUniqueId());
      if (last != null && now - last < 1500L) {
         return;
      }
      this.banNoticeCooldown.put(player.getUniqueId(), now);
      this.sendPath(player, "messages.banned-from-chunk", "&cDu bist von diesem Chunk gesperrt!");
   }

   private void ejectBannedPlayer(Player player) {
      Location loc = player.getLocation();
      World world = loc.getWorld();
      if (world == null) {
         return;
      }
      ChunkKey startKey = key(loc);
      int startCx = startKey != null ? startKey.x : (loc.getBlockX() >> 4);
      int startCz = startKey != null ? startKey.z : (loc.getBlockZ() >> 4);
      for (int radius = 1; radius <= 8; radius++) {
         for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
               if (Math.abs(dx) != radius && Math.abs(dz) != radius) {
                  continue;
               }
               ChunkKey candidate = new ChunkKey(world.getUID(), startCx + dx, startCz + dz);
               Claim claim = this.claims.get(candidate);
               if (claim != null && claim.banned.containsKey(player.getUniqueId())) {
                  continue;
               }
               int x = (candidate.x << 4) + 8;
               int z = (candidate.z << 4) + 8;
               int highestY = world.getHighestBlockYAt(x, z);
               Location safe = new Location(world, x + 0.5, highestY + 1.0, z + 0.5, loc.getYaw(), loc.getPitch());
               player.teleport(safe, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
               this.notifyBanned(player);
               return;
            }
         }
      }
      player.teleport(world.getSpawnLocation(), org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
      this.notifyBanned(player);
   }

   private boolean hasAdminTeleportPermission(CommandSender sender) {
      return this.hasPermission(sender, ADMIN_PERMISSION, LEGACY_ADMIN_PERMISSION)
         || this.hasPermission(sender, "claim.admin.bypass", LEGACY_ADMIN_PERMISSION);
   }

   private void claimCurrentChunk(Player player) {
      Chunk chunk = player.getLocation().getChunk();
      if (this.isDisabledWorld(chunk.getWorld().getName())) {
         this.sendPath(player, "messages.world-disabled", "&cClaims sind in dieser Welt deaktiviert.");
         return;
      }
      ChunkKey key = key(chunk);
      Claim existing = this.claims.get(key);
      if (existing != null) {
         this.send(player, this.config.getString("messages.already-claimed", "&cDieser Chunk gehört bereits &e%owner%&c.")
            .replace("%owner%", this.displayOwner(existing)));
         return;
      }
      int maxClaims = this.claimLimit(player);
      boolean unlimited = maxClaims == Integer.MAX_VALUE;
      if (!unlimited && this.countClaims(player.getUniqueId()) >= maxClaims) {
         String limitMessage = this.config.getString("messages.claim-limit", "&cDu hast dein Claim-Limit erreicht.");
         if (limitMessage.contains("%limit%")) {
            limitMessage = "&cDu hast dein Claim-Limit erreicht.";
         }
         this.send(player, limitMessage);
         return;
      }

      double cost = this.claimCost();
      EconomyService economy = this.plugin.getEconomyService();
      if (cost > 0D) {
         if (economy == null) {
            this.sendPath(player, "messages.economy-unavailable", "&cDas Wirtschaftssystem ist nicht verfügbar.");
            return;
         }
         if (!economy.has(player, cost) || !economy.withdraw(player, cost)) {
            this.send(player, this.config.getString("messages.not-enough-money", "&cEin Claim kostet &e%cost%&c.")
               .replace("%cost%", economy.format(cost)));
            return;
         }
      }

      Claim claim = new Claim(player.getUniqueId(), player.getName());
      this.inheritAdjacentTitle(key, claim);
      this.claims.put(key, claim);
      if (!this.saveClaims()) {
         this.claims.remove(key);
         if (cost > 0D && economy != null && !economy.deposit(player, cost)) {
            this.plugin.getLogger().severe("Rückerstattung von " + economy.format(cost) + " an " + player.getName() + " nach fehlgeschlagenem Claim-Speichern fehlgeschlagen.");
         }
         this.sendPath(player, "messages.save-failed", "&cDer Claim konnte nicht gespeichert werden.");
         return;
      }
      this.rebuildConnectedClaimCounts();
      this.updateClaimEntry(player, player.getLocation(), true);
      this.send(player, this.config.getString("messages.claimed", "&aChunk gesichert. &7Claims: &f%count%&7/&f%limit%")
         .replace("%count%", Integer.toString(this.countClaims(player.getUniqueId())))
         .replace("%limit%", unlimited ? "∞" : Integer.toString(maxClaims))
         .replace("%cost%", cost > 0D && economy != null ? economy.format(cost) : ""));
   }

   private void inheritAdjacentTitle(ChunkKey key, Claim claim) {
      for (ChunkKey neighbor : List.of(
         new ChunkKey(key.worldId, key.x + 1, key.z),
         new ChunkKey(key.worldId, key.x - 1, key.z),
         new ChunkKey(key.worldId, key.x, key.z + 1),
         new ChunkKey(key.worldId, key.x, key.z - 1)
      )) {
         Claim neighborClaim = this.claims.get(neighbor);
         if (neighborClaim != null && sameClaimGroup(claim, neighborClaim)) {
            if (!neighborClaim.title.isBlank() && claim.title.isBlank()) {
               claim.title = neighborClaim.title;
            }
            if (neighborClaim.customTp != null && claim.customTp == null) {
               claim.customTp = neighborClaim.customTp;
            }
            claim.explosion = neighborClaim.explosion;
            break;
         }
      }
   }

   private void unclaimCurrentChunk(Player player) {
      ChunkKey key = key(player.getLocation().getChunk());
      Claim claim = this.claims.get(key);
      if (claim == null) {
         this.sendPath(player, "messages.not-claimed", "&cDieser Chunk ist nicht gesichert.");
         return;
      }
      if (!claim.clanKey.isEmpty()) {
         if (!this.hasPermission(player, "claim.admin.unclaim", LEGACY_ADMIN_PERMISSION)) {
            this.send(player, "&cDies ist ein Clan-Chunk. Gib ihn mit &f/clan chunk unclaim &cfrei.");
            return;
         }
      } else {
         boolean owner = claim.owner.equals(player.getUniqueId());
         boolean allowed = owner
            ? this.hasPermission(player, "claim.unclaim")
            : this.hasPermission(player, "claim.admin.unclaim", LEGACY_ADMIN_PERMISSION);
         if (!allowed) {
            this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
            return;
         }
      }
      this.claims.remove(key);
      if (!this.saveClaims()) {
         this.claims.put(key, claim);
         this.sendPath(player, "messages.save-failed", "&cDer Claim konnte nicht gespeichert werden.");
         return;
      }
      this.rebuildConnectedClaimCounts();
      this.sendPath(player, "messages.unclaimed", "&aDer Chunk ist jetzt wieder frei.");
   }

   private void handleTrust(Player player, String[] args) {
      if (args.length < 2) {
         this.sendPath(player, "messages.trust-usage", "&7Verwendung: &f/claim trust <add|remove|list> [Spieler] [all|alles] &7oder &f/claim trust <Spieler> [all|alles]");
         return;
      }
      ChunkKey currentKey = key(player.getLocation().getChunk());
      Claim currentClaim = this.claims.get(currentKey);
      String first = args[1].toLowerCase(Locale.ROOT);

      if (first.equals("list")) {
         if (currentClaim == null) {
            this.sendPath(player, "messages.not-claimed", "&cDieser Chunk ist nicht gesichert.");
            return;
         }
         if (!this.canRunClaimAction(player, currentClaim, "claim.trust.list", "claim.admin.trust")) {
            return;
         }
         this.send(player, "&aVertraute Spieler: &f" + (currentClaim.trusted.isEmpty() ? "keine" : String.join(", ", currentClaim.trusted.values())));
         return;
      }

      String action;
      String targetName;
      boolean applyAll;
      if (first.equals("add") || first.equals("remove")) {
         if (args.length < 3 || args.length > 4) {
            this.sendPath(player, "messages.trust-usage", "&7Verwendung: &f/claim trust <add|remove|list> [Spieler] [all|alles] &7oder &f/claim trust <Spieler> [all|alles]");
            return;
         }
         action = first;
         targetName = args[2];
         applyAll = args.length == 4 && isAllKeyword(args[3]);
         if (args.length == 4 && !applyAll) {
            this.sendPath(player, "messages.trust-usage", "&7Verwendung: &f/claim trust <add|remove|list> [Spieler] [all|alles] &7oder &f/claim trust <Spieler> [all|alles]");
            return;
         }
      } else {
         if (args.length > 3) {
            this.sendPath(player, "messages.trust-usage", "&7Verwendung: &f/claim trust <add|remove|list> [Spieler] [all|alles] &7oder &f/claim trust <Spieler> [all|alles]");
            return;
         }
         action = "add";
         targetName = args[1];
         applyAll = args.length == 3 && isAllKeyword(args[2]);
         if (args.length == 3 && !applyAll) {
            this.sendPath(player, "messages.trust-usage", "&7Verwendung: &f/claim trust <add|remove|list> [Spieler] [all|alles] &7oder &f/claim trust <Spieler> [all|alles]");
            return;
         }
      }

      List<Claim> targetClaims;
      UUID ownerId;
      if (applyAll) {
         if (currentClaim != null) {
            if (!this.canRunClaimAction(player, currentClaim, "claim.trust." + action, "claim.admin.trust")) {
               return;
            }
            ownerId = currentClaim.owner;
            targetClaims = this.allClaimsOf(currentClaim);
         } else {
            if (!this.hasPermission(player, "claim.trust." + action) && !this.hasPermission(player, "claim.admin.trust", LEGACY_ADMIN_PERMISSION)) {
               this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
               return;
            }
            ownerId = player.getUniqueId();
            targetClaims = this.allPlayerClaims(ownerId);
            if (targetClaims.isEmpty()) {
               this.sendPath(player, "messages.no-own-claims", "&cDu besitzt noch keine geclaimten Chunks.");
               return;
            }
         }
      } else {
         if (currentClaim == null) {
            this.sendPath(player, "messages.not-claimed", "&cDieser Chunk ist nicht gesichert.");
            return;
         }
         if (!this.canRunClaimAction(player, currentClaim, "claim.trust." + action, "claim.admin.trust")) {
            return;
         }
         ownerId = currentClaim.owner;
         targetClaims = this.connectedClaims(currentKey);
      }

      Player target = Bukkit.getOnlinePlayers().stream().filter(online -> online.getName().equalsIgnoreCase(targetName)).findFirst().orElse(null);
      if (target == null) {
         this.sendPath(player, "messages.player-not-found", "&cDer Spieler muss online sein.");
         return;
      }
      if (target.getUniqueId().equals(ownerId)) {
         this.sendPath(player, "messages.trust-owner", "&cDer Besitzer braucht keinen Trust-Eintrag.");
         return;
      }

      List<Claim> modified = new ArrayList<>();
      for (Claim targetClaim : targetClaims) {
         boolean wasTrusted = targetClaim.trusted.containsKey(target.getUniqueId());
         if (action.equals("add")) {
            if (!wasTrusted) {
               targetClaim.trusted.put(target.getUniqueId(), target.getName());
               modified.add(targetClaim);
            }
         } else {
            if (wasTrusted) {
               targetClaim.trusted.remove(target.getUniqueId());
               modified.add(targetClaim);
            }
         }
      }

      if (modified.isEmpty()) {
         if (action.equals("add")) {
            this.send(player, this.config.getString("messages.trust-exists", "&e%player% &7ist bereits vertraut.").replace("%player%", target.getName()));
         } else {
            this.send(player, this.config.getString("messages.trust-missing", "&e%player% &7ist diesem Claim nicht vertraut.").replace("%player%", target.getName()));
         }
         return;
      }

      if (!this.saveClaims()) {
         for (Claim targetClaim : modified) {
            if (action.equals("add")) {
               targetClaim.trusted.remove(target.getUniqueId());
            } else {
               targetClaim.trusted.put(target.getUniqueId(), target.getName());
            }
         }
         this.sendPath(player, "messages.save-failed", "&cDer Claim konnte nicht gespeichert werden.");
         return;
      }

      int totalChunks = targetClaims.size();
      if (applyAll) {
         String msg = action.equals("add")
            ? this.config.getString("messages.trust-added-all", "&a%player% hat jetzt Zugriff auf alle &e%count% &aChunks. (kostenlos)")
            : this.config.getString("messages.trust-removed-all", "&e%player% wurde von allen &f%count% &eChunks entfernt.");
         this.send(player, msg.replace("%player%", target.getName()).replace("%count%", Integer.toString(totalChunks)));
      } else if (totalChunks > 1) {
         String msg = action.equals("add")
            ? this.config.getString("messages.trust-added-connected", "&a%player% darf jetzt alle &e%count% &azusammenhängenden Chunks nutzen. (kostenlos)")
            : this.config.getString("messages.trust-removed-connected", "&e%player% darf die &f%count% &ezusammenhängenden Chunks nicht mehr nutzen.");
         this.send(player, msg.replace("%player%", target.getName()).replace("%count%", Integer.toString(totalChunks)));
      } else {
         String path = action.equals("add") ? "messages.trust-added" : "messages.trust-removed";
         String fallback = action.equals("add") ? "&a%player% darf diesen Chunk jetzt nutzen. (kostenlos)" : "&e%player% darf diesen Chunk nicht mehr nutzen.";
         this.send(player, this.config.getString(path, fallback).replace("%player%", target.getName()));
      }
   }

   private static boolean isAllKeyword(String value) {
      return value != null && (value.equalsIgnoreCase("all") || value.equalsIgnoreCase("alles"));
   }

   private List<Claim> connectedClaims(ChunkKey start) {
      Claim origin = this.claims.get(start);
      if (origin == null) {
         return List.of();
      }
      Set<ChunkKey> visited = new HashSet<>();
      ArrayDeque<ChunkKey> queue = new ArrayDeque<>();
      List<Claim> result = new ArrayList<>();
      visited.add(start);
      queue.add(start);
      while (!queue.isEmpty()) {
         ChunkKey current = queue.removeFirst();
         Claim claim = this.claims.get(current);
         if (claim == null) {
            continue;
         }
         result.add(claim);
         for (ChunkKey neighbor : List.of(
            new ChunkKey(current.worldId, current.x + 1, current.z),
            new ChunkKey(current.worldId, current.x - 1, current.z),
            new ChunkKey(current.worldId, current.x, current.z + 1),
            new ChunkKey(current.worldId, current.x, current.z - 1)
         )) {
            if (visited.contains(neighbor)) {
               continue;
            }
            Claim neighborClaim = this.claims.get(neighbor);
            if (neighborClaim != null && sameClaimGroup(origin, neighborClaim)) {
               visited.add(neighbor);
               queue.addLast(neighbor);
            }
         }
      }
      return result;
   }

   private List<Claim> allClaimsOf(Claim reference) {
      List<Claim> result = new ArrayList<>();
      for (Claim claim : this.claims.values()) {
         if (sameClaimGroup(reference, claim)) {
            result.add(claim);
         }
      }
      return result;
   }

   private List<Claim> allPlayerClaims(UUID ownerId) {
      List<Claim> result = new ArrayList<>();
      for (Claim claim : this.claims.values()) {
         if (claim.clanKey.isEmpty() && claim.owner.equals(ownerId)) {
            result.add(claim);
         }
      }
      return result;
   }

   private static boolean sameClaimGroup(Claim first, Claim second) {
      if (!first.clanKey.isEmpty() || !second.clanKey.isEmpty()) {
         return !first.clanKey.isEmpty()
            && first.clanKey.equals(second.clanKey)
            && first.subgroupKey.equals(second.subgroupKey);
      }
      return first.owner.equals(second.owner);
   }

   private static Boolean parseBooleanFlag(String raw) {
      if (raw == null) {
         return null;
      }
      return switch (raw.trim().toLowerCase(Locale.ROOT)) {
         case "true", "an", "on", "ja", "1" -> Boolean.TRUE;
         case "false", "aus", "off", "nein", "0" -> Boolean.FALSE;
         default -> null;
      };
   }

   private void handleSettings(Player player, String[] args) {
      if (args.length < 3) {
         this.sendPath(player, "messages.settings-usage", "&7Verwendung: &f/chunk settings <title <Text|reset> | explosion <true|false>>");
         return;
      }
      String settingKey = args[1].toLowerCase(Locale.ROOT);
      if (settingKey.equals("explosion")) {
         if (args.length != 3) {
            this.send(player, "&7Verwendung: &f/chunk settings explosion <true|false>");
            return;
         }
         Boolean parsed = parseBooleanFlag(args[2]);
         if (parsed == null) {
            this.send(player, "&cUngültiger Wert. Nutze &etrue &coder &efalse&c.");
            return;
         }
         ChunkKey key = key(player.getLocation().getChunk());
         Claim claim = this.claims.get(key);
         if (claim == null) {
            this.sendPath(player, "messages.not-claimed", "&cDieser Chunk ist nicht gesichert.");
            return;
         }
         if (!claim.clanKey.isEmpty()) {
            boolean isAdmin = this.hasPermission(player, "claim.admin.settings.title", LEGACY_ADMIN_PERMISSION);
            boolean canClanEdit = this.plugin.isPlayerInClan(player.getUniqueId(), claim.clanKey)
               && (this.plugin.hasClanPermission(player.getUniqueId(), claim.clanKey, "settings")
                  || this.plugin.hasClanPermission(player.getUniqueId(), claim.clanKey, "chunks"));
            if (!isAdmin && !canClanEdit) {
               this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
               return;
            }
            ClanChunkFlags flags = this.clanChunkFlags.computeIfAbsent(claim.clanKey.toLowerCase(Locale.ROOT), k -> new ClanChunkFlags());
            flags.explosion = parsed;
            this.saveClaims();
            this.send(player, "&aClan-Chunk-Einstellung &eExplosion &aauf " + (parsed ? "&atrue" : "&cfalse") + " &agesetzt.");
            return;
         }
         if (!this.canRunClaimAction(player, claim, "claim.settings.title", "claim.admin.settings.title")) {
            return;
         }
         List<Claim> region = this.connectedClaims(key);
         boolean[] prev = new boolean[region.size()];
         for (int i = 0; i < region.size(); i++) {
            Claim part = region.get(i);
            prev[i] = part.explosion;
            part.explosion = parsed;
         }
         if (!this.saveClaims()) {
            for (int i = 0; i < region.size(); i++) {
               region.get(i).explosion = prev[i];
            }
            this.sendPath(player, "messages.save-failed", "&cDer Claim konnte nicht gespeichert werden.");
            return;
         }
         this.send(player, "&aChunk-Einstellung &eExplosion &aauf " + (parsed ? "&atrue" : "&cfalse") + " &agesetzt.");
         return;
      }
      if (!settingKey.equals("title")) {
         this.sendPath(player, "messages.settings-usage", "&7Verwendung: &f/chunk settings <title <Text|reset> | explosion <true|false>>");
         return;
      }
      ChunkKey key = key(player.getLocation().getChunk());
      Claim claim = this.claims.get(key);
      if (claim == null) {
         this.sendPath(player, "messages.not-claimed", "&cDieser Chunk ist nicht gesichert.");
         return;
      }
      if (!this.canRunClaimAction(player, claim, "claim.settings.title", "claim.admin.settings.title")) {
         return;
      }
      String text = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)).trim();
      if (text.length() > 80) {
         this.sendPath(player, "messages.setting-too-long", "&cDer Titel darf höchstens 80 Zeichen lang sein.");
         return;
      }
      String value = text.equalsIgnoreCase("reset") ? "" : text;
      List<Claim> region = this.connectedClaims(key);
      List<String> previousTitles = new ArrayList<>(region.size());
      for (Claim part : region) {
         previousTitles.add(part.title);
         part.title = value;
      }
      if (!this.saveClaims()) {
         for (int i = 0; i < region.size(); i++) {
            region.get(i).title = previousTitles.get(i);
         }
         this.sendPath(player, "messages.save-failed", "&cDer Claim konnte nicht gespeichert werden.");
         return;
      }
      this.sendPath(player, "messages.setting-saved", "&aDer Titel wurde gespeichert.");
   }

   public static String formatClaimInfoMessage(String template, String ownerLabel, List<String> entries) {
      String joined = (entries == null || entries.isEmpty()) ? "keine" : String.join(", ", entries);
      return template.replace("%owner%", ownerLabel == null ? "" : ownerLabel)
         .replace("%trusted%", joined)
         .replace("%members%", joined);
   }

   public static String formatSubgroupOwnerLabel(String clanLabel, String subgroupName) {
      String base = clanLabel == null ? "" : clanLabel;
      if (subgroupName == null || subgroupName.isBlank()) {
         return base;
      }
      return base + " &8» &b" + subgroupName;
   }

   public static List<String> formatPlayerChunkInfoLines(String ownerName, List<String> trusted) {
      String ownerText = (ownerName == null || ownerName.isBlank()) ? "Spieler" : ownerName;
      String trustedText = (trusted == null || trusted.isEmpty()) ? "&7keine weiteren" : "&f" + String.join(", ", trusted);
      return List.of(
         "&a&lSpieler-Chunk",
         " &8▪ &7Besitzer: &6★ " + ownerText + " &8│ &7Vertraut: " + trustedText
      );
   }

   public static List<String> formatClanChunkInfoLines(String clanTag, String clanName, List<String> members) {
      String tagDisplay = (clanTag != null && !clanTag.isBlank()) ? clanTag : ("&e[" + (clanName == null ? "" : clanName) + "]");
      String membersText = (members == null || members.isEmpty()) ? "&7keine" : "&f" + String.join(", ", members);
      return List.of(
         "&a&lClan-Chunk",
         " &8▪ &7Clan: &r" + tagDisplay + " &8│ &7Mitglieder: " + membersText
      );
   }

   public static List<String> formatSubgroupInfoLines(String clanTag, String clanName, String subgroupName, String subgroupOwner, List<String> subgroupMembers) {
      String tagDisplay = (clanTag != null && !clanTag.isBlank()) ? clanTag : ("&e[" + (clanName == null ? "" : clanName) + "]");
      String ownerText = (subgroupOwner == null || subgroupOwner.isBlank()) ? "Keiner" : subgroupOwner;
      String membersText = (subgroupMembers == null || subgroupMembers.isEmpty()) ? "&7keine weiteren" : "&f" + String.join(", ", subgroupMembers);
      return List.of(
         "&a&lClan-Untergruppen-Chunk",
         " &8▪ &7Clan: &r" + tagDisplay + " &8│ &7Untergruppe: &b&l" + (subgroupName == null ? "" : subgroupName),
         " &8▪ &7Besitzer: &6★ " + ownerText + " &8│ &7Mitglieder: " + membersText
      );
   }

   private void sendFormattedInfoBlock(Player player, List<String> lines) {
      if (lines == null || lines.isEmpty()) {
         return;
      }
      this.send(player, lines.get(0));
      for (int i = 1; i < lines.size(); i++) {
         player.sendMessage(color(lines.get(i)));
      }
   }

   private void showInfo(Player player) {
      Claim claim = this.claims.get(key(player.getLocation().getChunk()));
      if (claim == null) {
         this.sendPath(player, "messages.not-claimed", "&cDieser Chunk ist nicht gesichert.");
         return;
      }
      if (!claim.clanKey.isEmpty()) {
         String clanTag = this.plugin.getFormattedClanTag(claim.clanKey);
         String clanName = this.plugin.getClanDisplayName(claim.clanKey);
         if (clanName == null || clanName.isBlank()) {
            clanName = claim.clanName;
         }
         if (!claim.subgroupKey.isEmpty()) {
            String subName = claim.subgroupName.isBlank() ? claim.subgroupKey : claim.subgroupName;
            String subOwner = this.plugin.getClanSubgroupOwnerName(claim.clanKey, claim.subgroupKey);
            List<String> subMembers = this.plugin.getClanSubgroupMemberNames(claim.clanKey, claim.subgroupKey);
            this.sendFormattedInfoBlock(player, formatSubgroupInfoLines(clanTag, clanName, subName, subOwner, subMembers));
            return;
         }
         List<String> members = this.plugin.getClanMemberNames(claim.clanKey);
         this.sendFormattedInfoBlock(player, formatClanChunkInfoLines(clanTag, clanName, members));
         return;
      }
      List<String> trusted = new ArrayList<>(claim.trusted.values());
      trusted.sort(String.CASE_INSENSITIVE_ORDER);
      this.sendFormattedInfoBlock(player, formatPlayerChunkInfoLines(claim.ownerName, trusted));
   }

   private void showHelp(Player player) {
      this.sendPath(player, "messages.help", "&a/chunk claim &7Chunk sichern | &a/chunk unclaim &7freigeben | &a/chunk trust add <Spieler> &7vertrauen | &a/chunk trust remove <Spieler> &7entfernen | &a/chunk trust list | &a/chunk settings title <Text|reset> &7Titel setzen | &a/chunk info");
      this.send(player, "&a/chunk list [clan] &7Chunks auflisten | &a/chunk tp <Nr|Spieler Nr|set> &7Chunk-Teleport | &a/chunk tp clan <Nr> &7Clan-Chunk-Teleport");
   }

   // ------------------------------------------------------------------ /chunk list, /chunk tp & /chunkadmin tp

   private static String worldLabel(ChunkKey key) {
      org.bukkit.World world = Bukkit.getWorld(key.worldId);
      return world == null ? key.worldId.toString() : world.getName();
   }

   private List<ChunkRegion> regionsFor(java.util.function.Predicate<Claim> filter) {
      Map<Integer, List<ChunkKey>> byRegion = new HashMap<>();
      for (Map.Entry<ChunkKey, Claim> entry : this.claims.entrySet()) {
         if (filter.test(entry.getValue())) {
            int regionId = this.connectedRegionIds.getOrDefault(entry.getKey(), 0);
            byRegion.computeIfAbsent(regionId, ignored -> new ArrayList<>()).add(entry.getKey());
         }
      }
      List<ChunkRegion> regions = new ArrayList<>(byRegion.size());
      for (List<ChunkKey> chunks : byRegion.values()) {
         chunks.sort(java.util.Comparator.comparingInt(ChunkKey::x).thenComparingInt(ChunkKey::z));
         double sumX = 0.0;
         double sumZ = 0.0;
         TeleportPoint customTp = null;
         for (ChunkKey ck : chunks) {
            sumX += ck.x;
            sumZ += ck.z;
            if (customTp == null) {
               Claim c = this.claims.get(ck);
               if (c != null && c.customTp != null) {
                  customTp = c.customTp;
               }
            }
         }
         double avgX = sumX / chunks.size();
         double avgZ = sumZ / chunks.size();
         ChunkKey representative = chunks.get(0);
         double bestDist = Double.MAX_VALUE;
         for (ChunkKey ck : chunks) {
            double dx = ck.x - avgX;
            double dz = ck.z - avgZ;
            double dist = dx * dx + dz * dz;
            if (dist < bestDist) {
               bestDist = dist;
               representative = ck;
            }
         }
         regions.add(new ChunkRegion(representative.worldId, representative, chunks, customTp));
      }
      regions.sort(java.util.Comparator.<ChunkRegion, String>comparing(r -> worldLabel(r.representative).toLowerCase(Locale.ROOT))
         .thenComparingInt(r -> r.chunks.get(0).x).thenComparingInt(r -> r.chunks.get(0).z));
      return regions;
   }

   private List<ChunkRegion> ownClaimRegions(UUID ownerId) {
      return this.regionsFor(claim -> claim.clanKey.isEmpty() && claim.owner.equals(ownerId));
   }

   private List<ChunkRegion> clanChunkRegions(String clanKey) {
      return this.regionsFor(claim -> !clanKey.isEmpty() && clanKey.equals(claim.clanKey));
   }

   public int countClanChunkRegions(String clanKey) {
      return this.clanChunkRegions(clanKey).size();
   }

   private UUID findOwnerUuidByName(String playerName) {
      if (playerName == null || playerName.isBlank()) {
         return null;
      }
      String trimmed = playerName.trim();
      Player online = Bukkit.getPlayerExact(trimmed);
      if (online != null) {
         return online.getUniqueId();
      }
      try {
         return UUID.fromString(trimmed);
      } catch (IllegalArgumentException ignored) {
      }
      OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(trimmed);
      if (cached != null) {
         UUID cachedId = cached.getUniqueId();
         for (Claim claim : this.claims.values()) {
            if (claim.clanKey.isEmpty() && claim.owner.equals(cachedId)) {
               return cachedId;
            }
         }
      }
      for (Claim claim : this.claims.values()) {
         if (claim.clanKey.isEmpty() && claim.ownerName.equalsIgnoreCase(trimmed)) {
            return claim.owner;
         }
      }
      return null;
   }

   private String ownerDisplayName(UUID ownerId, String fallback) {
      Player online = Bukkit.getPlayer(ownerId);
      if (online != null) {
         return online.getName();
      }
      for (Claim claim : this.claims.values()) {
         if (claim.clanKey.isEmpty() && claim.owner.equals(ownerId)) {
            return claim.ownerName;
         }
      }
      return fallback;
   }

   private boolean isTrustedOnRegion(UUID playerId, ChunkRegion region) {
      for (ChunkKey ck : region.chunks) {
         Claim claim = this.claims.get(ck);
         if (claim != null && (claim.owner.equals(playerId) || claim.trusted.containsKey(playerId))) {
            return true;
         }
      }
      return false;
   }

   private Set<String> allClaimOwnerNames() {
      Set<String> names = new HashSet<>();
      for (Claim claim : this.claims.values()) {
         if (claim.clanKey.isEmpty() && claim.ownerName != null && !claim.ownerName.isBlank()) {
            names.add(claim.ownerName);
         }
      }
      return names;
   }

   private Set<String> trustedOwnerNamesFor(UUID playerId) {
      Set<String> names = new HashSet<>();
      for (Claim claim : this.claims.values()) {
         if (claim.clanKey.isEmpty() && (claim.owner.equals(playerId) || claim.trusted.containsKey(playerId))
            && claim.ownerName != null && !claim.ownerName.isBlank()) {
            names.add(claim.ownerName);
         }
      }
      return names;
   }

   private String clanOf(Player player) {
      ClanFeature clans = this.plugin.getClanFeature();
      if (clans == null || !clans.isEnabled() || !this.hasFeaturePermission(player, "system.clan.use")) {
         return null;
      }
      return clans.clanKeyOf(player.getUniqueId());
   }

   private static String describeRegion(int number, ChunkRegion region) {
      ChunkKey key = region.representative;
      String coords = region.customTp != null
         ? ((int) Math.floor(region.customTp.x) + ", " + (int) Math.floor(region.customTp.y) + ", " + (int) Math.floor(region.customTp.z))
         : ((key.x * 16 + 8) + ", " + (key.z * 16 + 8));
      String sizeNote = region.chunks.size() > 1 ? " &8(&f" + region.chunks.size() + "&7 Chunks&8)" : "";
      String tpNote = region.customTp != null ? " &a[Custom-TP]" : "";
      return "&8#" + number + " &f" + worldLabel(key) + " &7(" + coords + ")" + sizeNote + tpNote;
   }

   private void handleList(Player player, String[] args) {
      if (!this.requirePermission(player, "claim.tp")) {
         return;
      }
      boolean clan = args.length >= 2 && args[1].equalsIgnoreCase("clan");
      List<ChunkRegion> regions;
      if (clan) {
         String clanKey = this.clanOf(player);
         if (clanKey == null) {
            this.sendPath(player, "messages.tp-no-clan", "&cDu bist in keinem Clan oder darfst keine Clan-Funktionen nutzen.");
            return;
         }
         regions = this.clanChunkRegions(clanKey);
      } else {
         regions = this.ownClaimRegions(player.getUniqueId());
      }
      if (regions.isEmpty()) {
         this.send(player, clan ? "&7Dein Clan hat keine Clan-Chunks." : "&7Du besitzt keine Chunks.");
         return;
      }
      this.send(player, clan ? "&aClan-Chunks &7(" + regions.size() + " Bereiche)&a:" : "&aDeine Chunks &7(" + regions.size() + " Bereiche)&a:");
      for (int i = 0; i < regions.size(); i++) {
         this.send(player, describeRegion(i + 1, regions.get(i)));
      }
      this.send(player, clan ? "&7Teleport: &f/chunk tp clan <Nr>" : "&7Teleport: &f/chunk tp <Nr>");
   }

   private void handleTeleport(Player player, String[] args) {
      if (!this.requirePermission(player, "claim.tp")) {
         return;
      }
      if (args.length >= 2 && args[1].equalsIgnoreCase("set")) {
         this.handleSetTeleportPoint(player);
         return;
      }
      if (args.length >= 2 && args[1].equalsIgnoreCase("clan")) {
         String clanKey = this.clanOf(player);
         if (clanKey == null) {
            this.sendPath(player, "messages.tp-no-clan", "&cDu bist in keinem Clan oder darfst keine Clan-Funktionen nutzen.");
            return;
         }
         if (args.length >= 3 && args[2].equalsIgnoreCase("set")) {
            if (!this.plugin.hasClanPermission(player.getUniqueId(), clanKey, "chunks")) {
               this.sendPath(player, "messages.no-permission", "&cDafür hast du im Clan keine Berechtigung.");
               return;
            }
            this.send(player, this.setClanChunkTeleport(player, clanKey));
            return;
         }
         int number = 1;
         if (args.length >= 3) {
            try {
               number = Integer.parseInt(args[2]);
            } catch (NumberFormatException ignored) {
               this.send(player, "&7Verwendung: &f/chunk tp clan <Nr|set>");
               return;
            }
         }
         List<ChunkRegion> regions = this.clanChunkRegions(clanKey);
         if (regions.isEmpty()) {
            this.send(player, "&7Dein Clan hat keine Clan-Chunks.");
            return;
         }
         if (number < 1 || number > regions.size()) {
            this.send(player, "&cNummer ungültig. Erlaubt: &e1-" + regions.size() + "&c. Siehe &f/chunk list clan&c.");
            return;
         }
         this.teleportToRegion(player, regions.get(number - 1), "&aTeleportiert zu Clan-Chunk &e#" + number + "&a.");
         return;
      }
      if (args.length == 1) {
         this.teleportToPlayerRegion(player, player.getName(), 1, false);
         return;
      }
      // /chunk tp <Nr>
      Integer ownNumber = parsePositiveInt(args[1]);
      if (ownNumber != null && args.length == 2) {
         this.teleportToPlayerRegion(player, player.getName(), ownNumber, false);
         return;
      }
      // /chunk tp <Spieler> [Nr]
      int number = 1;
      if (args.length >= 3) {
         Integer parsed = parsePositiveInt(args[2]);
         if (parsed == null) {
            this.send(player, "&7Verwendung: &f/chunk tp <Nr> &7| &f/chunk tp <Spieler> <Nr> &7| &f/chunk tp clan <Nr> &7| &f/chunk tp set");
            return;
         }
         number = parsed;
      }
      this.teleportToPlayerRegion(player, args[1], number, this.hasAdminTeleportPermission(player));
   }

   private static Integer parsePositiveInt(String text) {
      if (text == null || !text.matches("[0-9]{1,6}")) {
         return null;
      }
      try {
         int value = Integer.parseInt(text);
         return value > 0 ? value : null;
      } catch (NumberFormatException ignored) {
         return null;
      }
   }

   private void teleportToPlayerRegion(Player viewer, String targetName, int number, boolean adminOverride) {
      UUID ownerId = this.findOwnerUuidByName(targetName);
      if (ownerId == null) {
         this.send(viewer, "&cSpieler &e" + targetName + " &chat keine gesicherten Chunks.");
         return;
      }
      List<ChunkRegion> regions = this.ownClaimRegions(ownerId);
      if (regions.isEmpty()) {
         this.send(viewer, ownerId.equals(viewer.getUniqueId())
            ? "&7Du besitzt keine Chunks."
            : "&cSpieler &e" + this.ownerDisplayName(ownerId, targetName) + " &chat keine gesicherten Chunks.");
         return;
      }
      if (number < 1 || number > regions.size()) {
         this.send(viewer, "&cNummer ungültig. Erlaubt: &e1-" + regions.size() + "&c.");
         return;
      }
      ChunkRegion region = regions.get(number - 1);
      if (!adminOverride && !this.isTrustedOnRegion(viewer.getUniqueId(), region)) {
         this.send(viewer, "&cDu kannst dich nur zu deinen eigenen oder dir vertrauten Chunks teleportieren.");
         return;
      }
      String label = ownerId.equals(viewer.getUniqueId())
         ? "&aTeleportiert zu deinem Chunk &e#" + number + "&a."
         : "&aTeleportiert zu Chunk &e#" + number + " &avon &e" + this.ownerDisplayName(ownerId, targetName) + "&a.";
      this.teleportToRegion(viewer, region, label);
   }

   private void handleSetTeleportPoint(Player player) {
      Location loc = player.getLocation();
      ChunkKey key = key(loc.getChunk());
      Claim claim = this.claims.get(key);
      if (claim == null) {
         this.sendPath(player, "messages.not-claimed", "&cDieser Chunk ist nicht gesichert.");
         return;
      }
      boolean admin = this.hasAdminTeleportPermission(player);
      boolean allowed;
      if (!claim.clanKey.isEmpty()) {
         allowed = admin || this.plugin.hasClanPermission(player.getUniqueId(), claim.clanKey, "chunks");
      } else {
         allowed = admin || claim.owner.equals(player.getUniqueId());
      }
      if (!allowed) {
         this.sendNotOwner(player, claim);
         return;
      }
      TeleportPoint point = new TeleportPoint(loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch());
      List<Claim> region = this.connectedClaims(key);
      List<TeleportPoint> previous = new ArrayList<>(region.size());
      for (Claim part : region) {
         previous.add(part.customTp);
         part.customTp = point;
      }
      if (!this.saveClaims()) {
         for (int i = 0; i < region.size(); i++) {
            region.get(i).customTp = previous.get(i);
         }
         this.sendPath(player, "messages.save-failed", "&cDer Teleportpunkt konnte nicht gespeichert werden.");
         return;
      }
      this.send(player, "&aTeleportpunkt für diesen Chunk-Bereich auf deine aktuelle Position gesetzt.");
   }

   public String setClanChunkTeleport(Player player, String clanKey) {
      if (!this.isEnabled()) {
         return "&cDas Claim-Feature ist deaktiviert.";
      }
      Location loc = player.getLocation();
      ChunkKey key = key(loc.getChunk());
      Claim claim = this.claims.get(key);
      if (claim == null || !clanKey.equals(claim.clanKey)) {
         return "&cDu musst in einem Chunk deines Clans stehen.";
      }
      TeleportPoint point = new TeleportPoint(loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch());
      List<Claim> region = this.connectedClaims(key);
      List<TeleportPoint> previous = new ArrayList<>(region.size());
      for (Claim part : region) {
         previous.add(part.customTp);
         part.customTp = point;
      }
      if (!this.saveClaims()) {
         for (int i = 0; i < region.size(); i++) {
            region.get(i).customTp = previous.get(i);
         }
         return "&cDer Clan-Chunk-Teleportpunkt konnte nicht gespeichert werden.";
      }
      return "&aTeleportpunkt für diesen Clan-Chunk-Bereich gesetzt.";
   }

   private static final java.util.Set<Material> TP_HAZARDS = java.util.Set.of(
      Material.LAVA, Material.MAGMA_BLOCK, Material.FIRE, Material.SOUL_FIRE, Material.CACTUS,
      Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.POWDER_SNOW, Material.SWEET_BERRY_BUSH
   );

   private org.bukkit.Location chunkTeleportLocation(org.bukkit.World world, int chunkX, int chunkZ, float yaw, float pitch) {
      int x = chunkX * 16 + 8;
      int z = chunkZ * 16 + 8;
      if (world.getEnvironment() == org.bukkit.World.Environment.NETHER) {
         int top = Math.min(118, world.getLogicalHeight() - 8);
         int bottom = Math.max(world.getMinHeight() + 5, 5);
         for (int y = top; y >= bottom; y--) {
            org.bukkit.block.Block ground = world.getBlockAt(x, y - 1, z);
            if (ground.getType().isSolid() && ground.getType() != Material.BEDROCK && !TP_HAZARDS.contains(ground.getType())
               && world.getBlockAt(x, y, z).isPassable() && !world.getBlockAt(x, y, z).isLiquid()
               && world.getBlockAt(x, y + 1, z).isPassable() && !world.getBlockAt(x, y + 1, z).isLiquid()) {
               return new org.bukkit.Location(world, x + 0.5, y, z + 0.5, yaw, pitch);
            }
         }
         return null;
      }
      int groundY = world.getHighestBlockYAt(x, z, org.bukkit.HeightMap.MOTION_BLOCKING_NO_LEAVES);
      if (groundY < world.getMinHeight() || groundY + 2 >= world.getMaxHeight()) {
         return null;
      }
      org.bukkit.block.Block ground = world.getBlockAt(x, groundY, z);
      if (TP_HAZARDS.contains(ground.getType()) || (!ground.getType().isSolid() && !ground.isLiquid())) {
         return null;
      }
      return new org.bukkit.Location(world, x + 0.5, groundY + 1.0, z + 0.5, yaw, pitch);
   }

   private void teleportToRegion(Player player, ChunkRegion region, String successMessage) {
      org.bukkit.World world = Bukkit.getWorld(region.worldId);
      if (world == null) {
         this.send(player, "&cDie Welt dieses Chunks ist nicht geladen.");
         return;
      }
      final TeleportPoint customTp = region.customTp;
      final int targetChunkX = customTp != null ? ((int) Math.floor(customTp.x) >> 4) : region.representative.x;
      final int targetChunkZ = customTp != null ? ((int) Math.floor(customTp.z) >> 4) : region.representative.z;
      final float yaw = player.getLocation().getYaw();
      final float pitch = player.getLocation().getPitch();
      world.getChunkAtAsync(targetChunkX, targetChunkZ, true).whenComplete((chunk, failure) -> {
         if (!this.plugin.isEnabled()) {
            return;
         }
         Bukkit.getScheduler().runTask(this.plugin, () -> {
            if (!player.isOnline()) {
               return;
            }
            if (failure != null || chunk == null) {
               this.send(player, "&cDer Chunk konnte nicht geladen werden.");
               return;
            }
            org.bukkit.Location target = customTp != null
               ? new org.bukkit.Location(world, customTp.x, customTp.y, customTp.z, customTp.yaw, customTp.pitch)
               : this.chunkTeleportLocation(world, region.representative.x, region.representative.z, yaw, pitch);
            if (target == null) {
               this.send(player, "&cIn diesem Chunk wurde kein sicherer Teleportpunkt gefunden.");
               return;
            }
            if (player.isInsideVehicle()) {
               player.leaveVehicle();
            }
            if (player.teleport(target, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.COMMAND)) {
               this.send(player, successMessage);
            } else {
               this.send(player, "&cDer Teleport wurde abgebrochen.");
            }
         });
      });
   }

   /** Teleportiert einen Spieler oder Admin zum n-ten Chunk-Bereich (1-basiert) eines Clans. */
   public String teleportToClanChunk(Player player, String clanKey, int number) {
      if (!this.isEnabled()) {
         return "&cDas Claim-Feature ist deaktiviert.";
      }
      List<ChunkRegion> regions = this.clanChunkRegions(clanKey);
      if (regions.isEmpty()) {
         return "&cDieser Clan hat keine Clan-Chunks.";
      }
      if (number < 1 || number > regions.size()) {
         return "&cNummer ungültig. Erlaubt: &e1-" + regions.size() + "&c.";
      }
      this.teleportToRegion(player, regions.get(number - 1), "&aTeleportiert zu Clan-Chunk &e#" + number + "&a.");
      return "&7Teleport wird vorbereitet...";
   }

   /** Admin: Clan-Chunk am Standort des Admins ohne Limit für den Clan sichern. */
   public String adminClaimClanChunk(Player player, String clanKey, String clanName) {
      return this.claimClanChunk(player, clanKey, clanName, 0);
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      if (command.getName().equalsIgnoreCase("chunkadmin")) {
         if (args.length == 1) {
            List<String> choices = new ArrayList<>();
            if (this.hasPermission(sender, "claim.admin.unclaim", LEGACY_ADMIN_PERMISSION)) choices.add("unclaim");
            if (this.hasPermission(sender, "claim.admin.settings.title", LEGACY_ADMIN_PERMISSION)) choices.add("settings");
            if (this.hasAdminTeleportPermission(sender)) choices.add("tp");
            if (this.hasPermission(sender, "claim.admin.ban", LEGACY_ADMIN_PERMISSION)) {
               choices.add("ban");
               choices.add("entban");
            }
            return prefixMatches(choices, args[0]);
         }
         if (args.length == 2 && (args[0].equalsIgnoreCase("ban") || args[0].equalsIgnoreCase("entban") || args[0].equalsIgnoreCase("unban"))
            && this.hasPermission(sender, "claim.admin.ban", LEGACY_ADMIN_PERMISSION)) {
            if (args[0].equalsIgnoreCase("ban")) {
               return Bukkit.getOnlinePlayers().stream().map(Player::getName).filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).sorted(String.CASE_INSENSITIVE_ORDER).toList();
            }
            if (sender instanceof Player p) {
               Claim c = this.claims.get(key(p.getLocation().getChunk()));
               if (c != null && !c.banned.isEmpty()) {
                  return prefixMatches(new ArrayList<>(c.banned.values()), args[1]);
               }
            }
            return Bukkit.getOnlinePlayers().stream().map(Player::getName).filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).sorted(String.CASE_INSENSITIVE_ORDER).toList();
         }
         if (args.length == 2 && args[0].equalsIgnoreCase("settings") && this.hasPermission(sender, "claim.admin.settings.title", LEGACY_ADMIN_PERMISSION)) {
            return prefixMatches(List.of("title", "explosion"), args[1]);
         }
         if (args.length == 3 && args[0].equalsIgnoreCase("settings")
            && this.hasPermission(sender, "claim.admin.settings.title", LEGACY_ADMIN_PERMISSION)) {
            if (args[1].equalsIgnoreCase("title")) {
               return prefixMatches(List.of("reset"), args[2]);
            }
            if (args[1].equalsIgnoreCase("explosion")) {
               return prefixMatches(List.of("true", "false"), args[2]);
            }
         }
         if (args.length == 2 && (args[0].equalsIgnoreCase("tp") || args[0].equalsIgnoreCase("teleport")) && this.hasAdminTeleportPermission(sender)) {
            List<String> owners = new ArrayList<>(this.allClaimOwnerNames());
            owners.sort(String.CASE_INSENSITIVE_ORDER);
            return prefixMatches(owners, args[1]);
         }
         if (args.length == 3 && (args[0].equalsIgnoreCase("tp") || args[0].equalsIgnoreCase("teleport")) && this.hasAdminTeleportPermission(sender)) {
            UUID ownerId = this.findOwnerUuidByName(args[1]);
            if (ownerId == null) {
               return List.of();
            }
            int count = this.ownClaimRegions(ownerId).size();
            List<String> nums = new ArrayList<>();
            for (int i = 1; i <= Math.min(count, 50); i++) nums.add(Integer.toString(i));
            return prefixMatches(nums, args[2]);
         }
         return List.of();
      }
      if (!this.hasUsePermission(sender)) {
         return List.of();
      }
      if (args.length == 1) {
         List<String> choices = new ArrayList<>(List.of("claim"));
         if (this.hasPermission(sender, "claim.unclaim") || this.hasPermission(sender, "claim.admin.unclaim", LEGACY_ADMIN_PERMISSION)) choices.add("unclaim");
         if (this.hasPermission(sender, "claim.trust.add") || this.hasPermission(sender, "claim.trust.remove") || this.hasPermission(sender, "claim.trust.list") || this.hasPermission(sender, "claim.admin.trust", LEGACY_ADMIN_PERMISSION)) choices.add("trust");
         if (this.hasPermission(sender, "claim.settings.title") || this.hasPermission(sender, "claim.admin.settings.title", LEGACY_ADMIN_PERMISSION)) choices.add("settings");
         if (this.hasPermission(sender, "claim.info")) choices.add("info");
         if (this.hasPermission(sender, "claim.tp")) {
            choices.add("list");
            choices.add("tp");
         }
         if (this.hasPermission(sender, "claim.ban") || this.hasPermission(sender, "claim.admin.ban", LEGACY_ADMIN_PERMISSION)) {
            choices.add("ban");
            choices.add("entban");
         }
         if (this.hasPermission(sender, "claim.help")) choices.add("help");
         return prefixMatches(choices, args[0]);
      }
      if (args.length == 2 && (args[0].equalsIgnoreCase("ban") || args[0].equalsIgnoreCase("entban") || args[0].equalsIgnoreCase("unban"))
         && (this.hasPermission(sender, "claim.ban") || this.hasPermission(sender, "claim.admin.ban", LEGACY_ADMIN_PERMISSION))) {
         if (args[0].equalsIgnoreCase("ban")) {
            return Bukkit.getOnlinePlayers().stream().map(Player::getName).filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).sorted(String.CASE_INSENSITIVE_ORDER).toList();
         }
         if (sender instanceof Player p) {
            Claim c = this.claims.get(key(p.getLocation().getChunk()));
            if (c != null && !c.banned.isEmpty()) {
               return prefixMatches(new ArrayList<>(c.banned.values()), args[1]);
            }
         }
         return Bukkit.getOnlinePlayers().stream().map(Player::getName).filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).sorted(String.CASE_INSENSITIVE_ORDER).toList();
      }
      if (args.length == 3 && (args[0].equalsIgnoreCase("ban") || args[0].equalsIgnoreCase("entban") || args[0].equalsIgnoreCase("unban"))
         && (this.hasPermission(sender, "claim.ban") || this.hasPermission(sender, "claim.admin.ban", LEGACY_ADMIN_PERMISSION))) {
         return prefixMatches(List.of("all", "alles"), args[2]);
      }
      if (args.length == 2 && args[0].equalsIgnoreCase("trust")) {
         List<String> choices = new ArrayList<>();
         boolean trustAdmin = this.hasPermission(sender, "claim.admin.trust", LEGACY_ADMIN_PERMISSION);
         if (this.hasPermission(sender, "claim.trust.add") || trustAdmin) {
            choices.add("add");
            for (Player online : Bukkit.getOnlinePlayers()) {
               choices.add(online.getName());
            }
         }
         if (this.hasPermission(sender, "claim.trust.remove") || trustAdmin) choices.add("remove");
         if (this.hasPermission(sender, "claim.trust.list") || trustAdmin) choices.add("list");
         return prefixMatches(choices, args[1]);
      }
      if (args.length == 3 && args[0].equalsIgnoreCase("trust")) {
         if ((args[1].equalsIgnoreCase("add") && (this.hasPermission(sender, "claim.trust.add") || this.hasPermission(sender, "claim.admin.trust", LEGACY_ADMIN_PERMISSION)))
            || (args[1].equalsIgnoreCase("remove") && (this.hasPermission(sender, "claim.trust.remove") || this.hasPermission(sender, "claim.admin.trust", LEGACY_ADMIN_PERMISSION)))) {
            return Bukkit.getOnlinePlayers().stream().map(Player::getName).filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[2].toLowerCase(Locale.ROOT))).sorted(String.CASE_INSENSITIVE_ORDER).toList();
         }
         if (!args[1].equalsIgnoreCase("list") && (this.hasPermission(sender, "claim.trust.add") || this.hasPermission(sender, "claim.admin.trust", LEGACY_ADMIN_PERMISSION))) {
            return prefixMatches(List.of("all", "alles"), args[2]);
         }
      }
      if (args.length == 4 && args[0].equalsIgnoreCase("trust") && (args[1].equalsIgnoreCase("add") || args[1].equalsIgnoreCase("remove"))) {
         return prefixMatches(List.of("all", "alles"), args[3]);
      }
      if (args.length == 2 && args[0].equalsIgnoreCase("settings")) {
         List<String> choices = new ArrayList<>();
         if (this.hasPermission(sender, "claim.settings.title") || this.hasPermission(sender, "claim.admin.settings.title", LEGACY_ADMIN_PERMISSION)) {
            choices.addAll(List.of("title", "explosion"));
         }
         return prefixMatches(choices, args[1]);
      }
      if (args.length == 3 && args[0].equalsIgnoreCase("settings")
         && (this.hasPermission(sender, "claim.settings.title") || this.hasPermission(sender, "claim.admin.settings.title", LEGACY_ADMIN_PERMISSION))) {
         if (args[1].equalsIgnoreCase("title")) {
            return prefixMatches(List.of("reset"), args[2]);
         }
         if (args[1].equalsIgnoreCase("explosion")) {
            return prefixMatches(List.of("true", "false"), args[2]);
         }
      }
      if (args.length == 2 && (args[0].equalsIgnoreCase("list") || args[0].equalsIgnoreCase("tp") || args[0].equalsIgnoreCase("teleport"))
         && this.hasPermission(sender, "claim.tp")) {
         List<String> choices = new ArrayList<>();
         if (this.hasFeaturePermission(sender, "system.clan.use")) choices.add("clan");
         if (!args[0].equalsIgnoreCase("list") && sender instanceof Player p) {
            choices.add("set");
            int count = this.ownClaimRegions(p.getUniqueId()).size();
            for (int i = 1; i <= Math.min(count, 50); i++) choices.add(Integer.toString(i));
            List<String> trustedOwners = new ArrayList<>(this.trustedOwnerNamesFor(p.getUniqueId()));
            trustedOwners.sort(String.CASE_INSENSITIVE_ORDER);
            for (String ownerName : trustedOwners) {
               if (!ownerName.equalsIgnoreCase(p.getName())) {
                  choices.add(ownerName);
               }
            }
         }
         return prefixMatches(choices, args[1]);
      }
      if (args.length == 3 && (args[0].equalsIgnoreCase("tp") || args[0].equalsIgnoreCase("teleport"))
         && this.hasPermission(sender, "claim.tp") && sender instanceof Player p) {
         if (args[1].equalsIgnoreCase("clan")) {
            String clanKey = this.clanOf(p);
            List<String> choices = new ArrayList<>();
            if (clanKey != null) {
               if (this.plugin.hasClanPermission(p.getUniqueId(), clanKey, "chunks")) {
                  choices.add("set");
               }
               int count = this.clanChunkRegions(clanKey).size();
               for (int i = 1; i <= Math.min(count, 50); i++) choices.add(Integer.toString(i));
            }
            return prefixMatches(choices, args[2]);
         }
         UUID ownerId = this.findOwnerUuidByName(args[1]);
         if (ownerId != null) {
            List<ChunkRegion> regions = this.ownClaimRegions(ownerId);
            boolean admin = this.hasAdminTeleportPermission(p);
            List<String> choices = new ArrayList<>();
            for (int i = 0; i < Math.min(regions.size(), 50); i++) {
               if (admin || this.isTrustedOnRegion(p.getUniqueId(), regions.get(i))) {
                  choices.add(Integer.toString(i + 1));
               }
            }
            return prefixMatches(choices, args[2]);
         }
      }
      return List.of();
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onBlockBreak(BlockBreakEvent event) {
      this.protect(event.getPlayer(), event.getBlock().getLocation(), event::setCancelled);
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onBlockPlace(BlockPlaceEvent event) {
      this.protect(event.getPlayer(), event.getBlock().getLocation(), event::setCancelled);
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onBlockMultiPlace(BlockMultiPlaceEvent event) {
      for (BlockState state : event.getReplacedBlockStates()) {
         if (event.isCancelled()) {
            return;
         }
         this.protect(event.getPlayer(), state.getLocation(), event::setCancelled);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onBlockFertilize(BlockFertilizeEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player player = event.getPlayer();
      if (player != null) {
         event.getBlocks().removeIf(state -> {
            Claim claim = this.claims.get(key(state.getLocation()));
            return claim != null && !this.canBuild(player, claim);
         });
         if (event.getBlocks().isEmpty()) {
            this.protect(player, event.getBlock().getLocation(), event::setCancelled);
         }
      } else {
         Claim source = this.claims.get(key(event.getBlock().getLocation()));
         event.getBlocks().removeIf(state -> this.crossesProtectedBoundary(source, state.getLocation()));
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onStructureGrow(StructureGrowEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player player = event.getPlayer();
      if (player != null) {
         event.getBlocks().removeIf(state -> {
            Claim claim = this.claims.get(key(state.getLocation()));
            return claim != null && !this.canBuild(player, claim);
         });
      } else {
         Claim source = this.claims.get(key(event.getLocation()));
         event.getBlocks().removeIf(state -> this.crossesProtectedBoundary(source, state.getLocation()));
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onInteract(PlayerInteractEvent event) {
      Block block = event.getClickedBlock();
      if (block == null || !this.isEnabled()) {
         return;
      }
      Claim claim = this.claims.get(key(block.getLocation()));
      if (claim == null) {
         return;
      }
      if (event.getAction() == Action.PHYSICAL && block.getType() == Material.FARMLAND) {
         event.setCancelled(true);
         return;
      }
      if (this.canBuild(event.getPlayer(), claim)) {
         return;
      }
      if (event.getAction() == Action.PHYSICAL) {
         Material type = block.getType();
         if (type == Material.TURTLE_EGG || type == Material.SNIFFER_EGG) {
            event.setCancelled(true);
         }
         return;
      }
      if (event.getAction() == Action.RIGHT_CLICK_BLOCK && !block.getType().isInteractable() && isHarmlessHandUse(event.getItem())) {
         event.setUseInteractedBlock(Event.Result.DENY);
         return;
      }
      event.setCancelled(true);
      this.sendProtected(event.getPlayer(), claim);
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onInteractEntity(PlayerInteractEntityEvent event) {
      this.protect(event.getPlayer(), event.getRightClicked().getLocation(), event::setCancelled);
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onInteractAtEntity(PlayerInteractAtEntityEvent event) {
      this.protect(event.getPlayer(), event.getRightClicked().getLocation(), event::setCancelled);
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
      this.protect(event.getPlayer(), event.getRightClicked().getLocation(), event::setCancelled);
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onHarvestBlock(PlayerHarvestBlockEvent event) {
      this.protect(event.getPlayer(), event.getHarvestedBlock().getLocation(), event::setCancelled);
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onTakeLecternBook(PlayerTakeLecternBookEvent event) {
      this.protect(event.getPlayer(), event.getLectern().getLocation(), event::setCancelled);
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onBucketEmpty(PlayerBucketEmptyEvent event) {
      this.protect(event.getPlayer(), event.getBlock().getLocation(), event::setCancelled);
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onBucketFill(PlayerBucketFillEvent event) {
      this.protect(event.getPlayer(), event.getBlock().getLocation(), event::setCancelled);
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onBucketEntity(PlayerBucketEntityEvent event) {
      this.protect(event.getPlayer(), event.getEntity().getLocation(), event::setCancelled);
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onHangingPlace(HangingPlaceEvent event) {
      if (event.getPlayer() != null) {
         this.protect(event.getPlayer(), event.getEntity().getLocation(), event::setCancelled);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onHangingBreak(HangingBreakByEntityEvent event) {
      if (event.getRemover() instanceof Player player) {
         this.protect(player, event.getEntity().getLocation(), event::setCancelled);
      } else if (event.getRemover() instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter) {
         this.protect(shooter, event.getEntity().getLocation(), event::setCancelled);
      } else if (this.isProtectedFromExplosions(event.getEntity().getLocation())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onHangingBreakOther(HangingBreakEvent event) {
      if (event.getCause() == HangingBreakEvent.RemoveCause.EXPLOSION
         && this.isProtectedFromExplosions(event.getEntity().getLocation())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onVehicleDamage(VehicleDamageEvent event) {
      Player attacker = resolvePlayerAttacker(event.getAttacker());
      if (attacker != null) {
         this.protect(attacker, event.getVehicle().getLocation(), event::setCancelled);
      } else if (this.isProtectedFromExplosions(event.getVehicle().getLocation())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onVehicleDestroy(VehicleDestroyEvent event) {
      Player attacker = resolvePlayerAttacker(event.getAttacker());
      if (attacker != null) {
         this.protect(attacker, event.getVehicle().getLocation(), event::setCancelled);
      } else if (this.isProtectedFromExplosions(event.getVehicle().getLocation())) {
         event.setCancelled(true);
      }
   }

   private boolean isChunkFlagEnabled(Claim claim, String flag) {
      if (claim == null) {
         return true;
      }
      if (!claim.clanKey.isEmpty()) {
         boolean mainEnabled = this.isClanSettingEnabled(claim.clanKey, flag);
         if (!claim.subgroupKey.isEmpty()) {
            return ClanSubgroupManager.effectiveSetting(
               flag,
               mainEnabled,
               this.plugin.isClanSubgroupSettingEnabled(claim.clanKey, claim.subgroupKey, flag)
            );
         }
         return mainEnabled;
      }
      return switch (flag) {
         case "explosion" -> claim.explosion;
         default -> false;
      };
   }

   public static boolean shouldAllowPvp(
      boolean attackerPvpOn,
      boolean victimPvpOn,
      boolean sameClan,
      boolean clanPvpMemberAllowed
   ) {
      if (!attackerPvpOn || !victimPvpOn) {
         return false;
      }
      if (sameClan && !clanPvpMemberAllowed) {
         return false;
      }
      return true;
   }

   /**
    * Prüft die Clan-PvP-Member-Regel (ohne Admin-/OP-Bypass, damit der Schutz
    * zwischen Clan-Mitgliedern zuverlässig für alle Spieler gilt).
    * Gibt eine Fehlermeldung zurück, wenn der Angriff blockiert werden muss, sonst null.
    */
   private String resolvePvpBlockMessage(Player attacker, Player victim) {
      if (attacker == null || victim == null || attacker.equals(victim)) {
         return null;
      }
      DuelFeature duelFeature = this.plugin.getDuelFeature();
      if (duelFeature != null && duelFeature.areInSameActiveDuel(attacker.getUniqueId(), victim.getUniqueId())) {
         return null;
      }
      ClanFeature clanFeature = this.plugin.getClanFeature();
      if (clanFeature != null && clanFeature.isEnabled()) {
         String attackerClan = clanFeature.clanKeyOf(attacker.getUniqueId());
         String victimClan = clanFeature.clanKeyOf(victim.getUniqueId());
         if (attackerClan != null && victimClan != null && attackerClan.equalsIgnoreCase(victimClan)) {
            boolean mainPvpOn = this.isClanSettingEnabled(attackerClan, "pvp_member");
            if (!mainPvpOn) {
               return "&cClan-Mitglieder-PvP (&ePvP Member&c) ist in deinem Clan deaktiviert.";
            }
            Claim victimClaim = this.claims.get(key(victim.getLocation()));
            Claim attackerClaim = this.claims.get(key(attacker.getLocation()));
            Claim subClaim = (victimClaim != null && attackerClan.equalsIgnoreCase(victimClaim.clanKey) && !victimClaim.subgroupKey.isEmpty())
               ? victimClaim
               : ((attackerClaim != null && attackerClan.equalsIgnoreCase(attackerClaim.clanKey) && !attackerClaim.subgroupKey.isEmpty()) ? attackerClaim : null);
            if (subClaim != null && !ClanSubgroupManager.effectiveSetting(
               mainPvpOn,
               this.plugin.isClanSubgroupSettingEnabled(subClaim.clanKey, subClaim.subgroupKey, "pvp_member")
            )) {
               String subName = subClaim.subgroupName.isBlank() ? subClaim.subgroupKey : subClaim.subgroupName;
               return "&cUntergruppen-PvP (&ePvP Member&c) ist in &b" + subName + " &cdeaktiviert.";
            }
         }
      }
      return null;
   }

   private void sendPvpBlockedThrottled(Player attacker, String message) {
      if (attacker == null || message == null || message.isBlank()) {
         return;
      }
      long now = System.currentTimeMillis();
      Long prev = this.pvpNoticeCooldown.get(attacker.getUniqueId());
      if (prev != null && (now - prev) < 1500L) {
         return;
      }
      this.pvpNoticeCooldown.put(attacker.getUniqueId(), now);
      this.send(attacker, message);
   }

   private static boolean hasHarmfulPvpPotion(Collection<PotionEffect> effects) {
      if (effects == null) {
         return false;
      }
      for (PotionEffect effect : effects) {
         if (effect != null && effect.getType() != null && HARMFUL_PVP_POTION_KEYS.contains(effect.getType().getKey().getKey())) {
            return true;
         }
      }
      return false;
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onEntityDamage(EntityDamageByEntityEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Entity target = event.getEntity();
      Player attacker = resolvePlayerAttacker(event.getDamager());
      if (target instanceof Player victim) {
         if (attacker != null && !attacker.equals(victim)) {
            String blockedReason = this.resolvePvpBlockMessage(attacker, victim);
            if (blockedReason != null) {
               event.setCancelled(true);
               this.sendPvpBlockedThrottled(attacker, blockedReason);
            }
         }
         return;
      }
      // Unbenannte feindliche Monster (Zombies, Skelette, Creeper usw.) dürfen auch ohne Trust angegriffen werden.
      // Tiere, Villager, benannte Mobs (Nametags) sowie Rüstungsständer/Item-Frames bleiben geschützt.
      if (attacker != null) {
         if (isUnprotectedHostileMob(target)) {
            return;
         }
         this.protect(attacker, target.getLocation(), event::setCancelled);
         return;
      }
      if (event.getDamager() instanceof Projectile projectile && projectile.getShooter() instanceof BlockProjectileSource blockSource) {
         Claim source = this.claims.get(key(blockSource.getBlock().getLocation()));
         if (this.crossesProtectedBoundary(source, target.getLocation())) {
            event.setCancelled(true);
         }
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onEntityCombustByEntity(EntityCombustByEntityEvent event) {
      if (!this.isEnabled() || !(event.getEntity() instanceof Player victim)) {
         return;
      }
      Player attacker = resolvePlayerAttacker(event.getCombuster());
      if (attacker != null && !attacker.equals(victim) && this.resolvePvpBlockMessage(attacker, victim) != null) {
         event.setCancelled(true);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onPlayerFishPvp(PlayerFishEvent event) {
      if (!this.isEnabled() || !(event.getCaught() instanceof Player victim)) {
         return;
      }
      Player attacker = event.getPlayer();
      String blockedReason = this.resolvePvpBlockMessage(attacker, victim);
      if (blockedReason != null) {
         event.setCancelled(true);
         this.sendPvpBlockedThrottled(attacker, blockedReason);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onPotionSplash(PotionSplashEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player thrower = event.getPotion().getShooter() instanceof Player p ? p : null;
      BlockProjectileSource blockSource = event.getPotion().getShooter() instanceof BlockProjectileSource b ? b : null;
      Claim sourceClaim = blockSource == null ? null : this.claims.get(key(blockSource.getBlock().getLocation()));
      boolean harmful = hasHarmfulPvpPotion(event.getPotion().getEffects());
      for (LivingEntity affected : event.getAffectedEntities()) {
         if (affected instanceof Player victim) {
            if (thrower != null && harmful && !thrower.equals(victim) && this.resolvePvpBlockMessage(thrower, victim) != null) {
               event.setIntensity(victim, 0.0);
            }
            continue;
         }
         Claim claim = this.claims.get(key(affected.getLocation()));
         if (claim == null) {
            continue;
         }
         if (thrower != null) {
            if (!isUnprotectedHostileMob(affected) && !this.canBuild(thrower, claim)) {
               event.setIntensity(affected, 0.0);
            }
         } else if (blockSource == null || !sameClaimGroup(sourceClaim, claim)) {
            event.setIntensity(affected, 0.0);
         }
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onAreaEffectCloudApply(AreaEffectCloudApplyEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player thrower = event.getEntity().getSource() instanceof Player p ? p : null;
      boolean harmful = hasHarmfulPvpPotion(event.getEntity().getCustomEffects())
         || (event.getEntity().getBasePotionType() != null && hasHarmfulPvpPotion(event.getEntity().getBasePotionType().getPotionEffects()));
      event.getAffectedEntities().removeIf(affected -> {
         if (affected instanceof Player victim) {
            return thrower != null && harmful && !thrower.equals(victim) && this.resolvePvpBlockMessage(thrower, victim) != null;
         }
         Claim claim = this.claims.get(key(affected.getLocation()));
         if (claim == null) {
            return false;
         }
         if (thrower != null && isUnprotectedHostileMob(affected)) {
            return false;
         }
         return thrower == null || !this.canBuild(thrower, claim);
      });
   }

   /**
    * Prüft, ob ein Entity ein unbenanntes feindliches Monster ist (z. B. Zombie, Creeper, Skelett).
    * Benannte Monster (Nametag), Tiere, Villager und Deko-Entities (Frames/Rüstungsständer) bleiben geschützt.
    */
   public static boolean isUnprotectedHostileMob(Entity entity) {
      if (!(entity instanceof Enemy)) {
         return false;
      }
      if (entity.customName() != null) {
         return false;
      }
      @SuppressWarnings("deprecation")
      String legacyName = entity.getCustomName();
      return legacyName == null || legacyName.isBlank();
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onEntityExplosionDamage(EntityDamageEvent event) {
      if (event.getCause() != EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
         && event.getCause() != EntityDamageEvent.DamageCause.ENTITY_EXPLOSION) {
         return;
      }
      Entity target = event.getEntity();
      if (this.isProtectedFromExplosions(target.getLocation())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onEntityExplode(EntityExplodeEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      if (event.getExplosionResult() == ExplosionResult.TRIGGER_BLOCK) {
         Player shooter = event.getEntity() instanceof Projectile p && p.getShooter() instanceof Player pl ? pl : null;
         event.blockList().removeIf(block -> {
            Claim claim = this.claims.get(key(block.getLocation()));
            return claim != null && (shooter == null || !this.canBuild(shooter, claim));
         });
         return;
      }
      event.blockList().removeIf(block -> this.isProtectedFromExplosions(block.getLocation()));
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onBlockExplode(BlockExplodeEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      if (event.getExplosionResult() == ExplosionResult.TRIGGER_BLOCK) {
         event.blockList().removeIf(block -> this.isProtectedFromExplosions(block.getLocation()));
         return;
      }
      event.blockList().removeIf(block -> this.isProtectedFromExplosions(block.getLocation()));
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onBlockBurn(BlockBurnEvent event) {
      if (this.isProtectedFromExplosions(event.getBlock().getLocation())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onBlockIgnite(BlockIgniteEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      if (event.getPlayer() != null) {
         this.protect(event.getPlayer(), event.getBlock().getLocation(), event::setCancelled);
         return;
      }
      Claim destination = this.claims.get(key(event.getBlock().getLocation()));
      if (destination == null) {
         return;
      }
      Block ignitingBlock = event.getIgnitingBlock();
      Claim source = ignitingBlock == null ? null : this.claims.get(key(ignitingBlock.getLocation()));
      if (source == null || !sameClaimGroup(source, destination)) {
         event.setCancelled(true);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onBlockFlow(BlockFromToEvent event) {
      Claim destination = this.claims.get(key(event.getToBlock().getLocation()));
      Claim source = this.claims.get(key(event.getBlock().getLocation()));
      if (this.isEnabled() && destination != null && (source == null || !sameClaimGroup(source, destination))) {
         event.setCancelled(true);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onPistonExtend(BlockPistonExtendEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Claim source = this.claims.get(key(event.getBlock().getLocation()));
      BlockFace direction = event.getDirection();
      Block headTarget = event.getBlock().getRelative(direction);
      if (this.crossesProtectedBoundary(source, headTarget.getLocation())) {
         event.setCancelled(true);
         return;
      }
      for (Block moved : event.getBlocks()) {
         if (this.crossesProtectedBoundary(source, moved.getLocation())
            || this.crossesProtectedBoundary(source, moved.getRelative(direction).getLocation())) {
            event.setCancelled(true);
            return;
         }
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onPistonRetract(BlockPistonRetractEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Claim source = this.claims.get(key(event.getBlock().getLocation()));
      BlockFace direction = event.getDirection();
      for (Block moved : event.getBlocks()) {
         if (this.crossesProtectedBoundary(source, moved.getLocation())
            || this.crossesProtectedBoundary(source, moved.getRelative(direction).getLocation())) {
            event.setCancelled(true);
            return;
         }
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onDispense(BlockDispenseEvent event) {
      if (!this.isEnabled() || !(event.getBlock().getBlockData() instanceof Directional directional)) {
         return;
      }
      Claim source = this.claims.get(key(event.getBlock().getLocation()));
      Block targetBlock = event.getBlock().getRelative(directional.getFacing());
      if (this.crossesProtectedBoundary(source, targetBlock.getLocation())) {
         event.setCancelled(true);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onEntityChangeBlock(EntityChangeBlockEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Claim claim = this.claims.get(key(event.getBlock().getLocation()));
      if (claim == null) {
         return;
      }
      if (event.getBlock().getType() == Material.FARMLAND && event.getTo() == Material.DIRT) {
         event.setCancelled(true);
         return;
      }
      Entity entity = event.getEntity();
      if (entity instanceof FallingBlock || entity instanceof TNTPrimed) {
         return;
      }
      if (entity instanceof Player player) {
         Material type = event.getBlock().getType();
         if ((type == Material.TURTLE_EGG || type == Material.SNIFFER_EGG)
            && !this.canBuild(player, claim)) {
            event.setCancelled(true);
         }
         return;
      }
      if (entity instanceof Projectile projectile) {
         if (projectile.getShooter() instanceof Player shooter && this.canBuild(shooter, claim)) {
            return;
         }
         event.setCancelled(true);
         return;
      }
      if (entity instanceof org.bukkit.entity.Enderman
         || entity instanceof org.bukkit.entity.Ravager
         || entity instanceof org.bukkit.entity.Silverfish
         || entity instanceof Wither
         || entity instanceof EnderDragon) {
         event.setCancelled(true);
      }
   }

   private boolean crossesProtectedBoundary(Claim source, Location targetLocation) {
      Claim destination = this.claims.get(key(targetLocation));
      return destination != null && (source == null || !sameClaimGroup(source, destination));
   }

   private static Player resolvePlayerAttacker(Entity attacker) {
      if (attacker instanceof Player player) {
         return player;
      }
      if (attacker instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter) {
         return shooter;
      }
      if (attacker instanceof TNTPrimed tnt && tnt.getSource() instanceof Player source) {
         return source;
      }
      if (attacker instanceof AreaEffectCloud cloud && cloud.getSource() instanceof Player source) {
         return source;
      }
      return null;
   }

   private static boolean isHarmlessHandUse(ItemStack item) {
      if (item == null || item.getType().isAir()) {
         return false;
      }
      Material type = item.getType();
      if (type == Material.CHORUS_FRUIT) {
         return false;
      }
      return type.isEdible()
         || type == Material.POTION
         || type == Material.MILK_BUCKET
         || type == Material.SHIELD
         || type == Material.BOW
         || type == Material.CROSSBOW
         || type == Material.SPYGLASS
         || type == Material.GOAT_HORN;
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onMove(PlayerMoveEvent event) {
      if (!this.isEnabled() || event.getTo() == null || sameChunk(event.getFrom(), event.getTo())) {
         return;
      }
      Player player = event.getPlayer();
      if (this.isBannedAt(player, event.getTo())) {
         if (this.isBannedAt(player, event.getFrom())) {
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               if (player.isOnline() && this.isBannedAt(player, player.getLocation())) {
                  this.ejectBannedPlayer(player);
               }
            });
         } else {
            event.setTo(event.getFrom());
            this.notifyBanned(player);
         }
         return;
      }
      this.updateClaimEntry(player, event.getTo());
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
   public void onTeleportBanCheck(PlayerTeleportEvent event) {
      if (!this.isEnabled() || event.getTo() == null) {
         return;
      }
      if (event.getCause() == org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN) {
         return;
      }
      Player player = event.getPlayer();
      if (this.isBannedAt(player, event.getTo())) {
         event.setCancelled(true);
         this.notifyBanned(player);
      }
   }

   public static boolean shouldSuppressTeleportTitle(PlayerTeleportEvent.TeleportCause cause) {
      if (cause == null) {
         return false;
      }
      String name = cause.name();
      return name.equals("DISMOUNT") || name.equals("EXIT_BED");
   }

   public static String resolveClaimDisplayTitle(String customTitle, String ownerLabel) {
      if (customTitle == null || customTitle.isBlank()) {
         return "";
      }
      return customTitle.replace("%owner%", ownerLabel == null ? "" : ownerLabel);
   }

   public static boolean shouldDisplayClaimTransition(boolean sameChunk, boolean sameConnectedRegion, boolean forceDisplay, boolean suppressed) {
      if (suppressed) {
         return false;
      }
      if (forceDisplay) {
         return true;
      }
      return !sameChunk && !sameConnectedRegion;
   }

   private boolean isTransitionSuppressed(UUID playerId) {
      Long until = this.silentTransitionUntil.get(playerId);
      if (until == null) {
         return false;
      }
      if (System.currentTimeMillis() <= until) {
         return true;
      }
      this.silentTransitionUntil.remove(playerId);
      return false;
   }

   private void syncLastChunkSilently(Player player, Location location) {
      if (!this.isEnabled() || player == null || location == null || location.getWorld() == null) {
         return;
      }
      ChunkKey currentKey = key(location);
      if (currentKey != null) {
         this.lastPlayerChunks.put(player.getUniqueId(), currentKey);
      }
   }

   private void suppressTransitionsBriefly(Player player, Location fallbackLocation) {
      if (!this.isEnabled() || player == null) {
         return;
      }
      this.silentTransitionUntil.put(player.getUniqueId(), System.currentTimeMillis() + 350L);
      Location immediate = fallbackLocation != null && fallbackLocation.getWorld() != null ? fallbackLocation : player.getLocation();
      this.syncLastChunkSilently(player, immediate);
      if (this.plugin.isEnabled()) {
         Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
            if (player.isOnline()) {
               this.syncLastChunkSilently(player, player.getLocation());
            }
         }, 2L);
      }
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void onBedLeave(PlayerBedLeaveEvent event) {
      this.suppressTransitionsBriefly(event.getPlayer(), event.getPlayer().getLocation());
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
   public void onEntityDismount(EntityDismountEvent event) {
      if (event.getEntity() instanceof Player player) {
         this.suppressTransitionsBriefly(player, player.getLocation());
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
   public void onVehicleExit(VehicleExitEvent event) {
      if (event.getExited() instanceof Player player) {
         this.suppressTransitionsBriefly(player, player.getLocation());
      }
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void onVehicleMove(VehicleMoveEvent event) {
      if (!this.isEnabled() || sameChunk(event.getFrom(), event.getTo())) {
         return;
      }
      for (Entity passenger : new ArrayList<>(event.getVehicle().getPassengers())) {
         if (!(passenger instanceof Player player)) {
            continue;
         }
         if (this.isBannedAt(player, event.getTo())) {
            event.getVehicle().removePassenger(player);
            if (!this.isBannedAt(player, event.getFrom())) {
               player.teleport(event.getFrom(), PlayerTeleportEvent.TeleportCause.PLUGIN);
            } else {
               this.ejectBannedPlayer(player);
            }
            this.notifyBanned(player);
            continue;
         }
         this.updateClaimEntry(player, event.getTo(), false);
      }
   }

   @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
   public void onTeleport(PlayerTeleportEvent event) {
      if (!this.isEnabled() || event.getTo() == null) {
         return;
      }
      Player player = event.getPlayer();
      Location target = event.getTo().clone();
      if (shouldSuppressTeleportTitle(event.getCause())) {
         this.suppressTransitionsBriefly(player, target);
         return;
      }
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (player.isOnline()) {
            this.updateClaimEntry(player, player.getLocation().getWorld() == target.getWorld() ? player.getLocation() : target, false);
         }
      }, 2L);
   }

   @EventHandler
   public void onJoin(PlayerJoinEvent event) {
      Player player = event.getPlayer();
      this.refreshCachedPlayerName(player.getUniqueId(), player.getName());
      Bukkit.getScheduler().runTask(this.plugin, () -> {
         if (player.isOnline() && this.isBannedAt(player, player.getLocation())) {
            this.ejectBannedPlayer(player);
         }
      });
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (player.isOnline()) {
            this.updateClaimEntry(player, player.getLocation(), false);
         }
      }, 15L);
   }

   private void refreshCachedPlayerName(UUID playerId, String currentName) {
      if (playerId == null || currentName == null || currentName.isBlank()) {
         return;
      }
      boolean playerClaimsChanged = false;
      boolean clanClaimsChanged = false;
      for (Claim claim : this.claims.values()) {
         boolean changed = false;
         if (playerId.equals(claim.owner) && !currentName.equals(claim.ownerName)) {
            claim.ownerName = currentName;
            changed = true;
         }
         if (claim.trusted.containsKey(playerId) && !currentName.equals(claim.trusted.get(playerId))) {
            claim.trusted.put(playerId, currentName);
            changed = true;
         }
         if (claim.banned.containsKey(playerId) && !currentName.equals(claim.banned.get(playerId))) {
            claim.banned.put(playerId, currentName);
            changed = true;
         }
         if (changed) {
            if (claim.clanKey.isEmpty()) {
               playerClaimsChanged = true;
            } else {
               clanClaimsChanged = true;
            }
         }
      }
      if (playerClaimsChanged || clanClaimsChanged) {
         this.saveClaims();
      }
   }

   @EventHandler
   public void onWorldChange(PlayerChangedWorldEvent event) {
      Player player = event.getPlayer();
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (player.isOnline()) {
            this.updateClaimEntry(player, player.getLocation(), false);
         }
      }, 5L);
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void onRespawn(PlayerRespawnEvent event) {
      Player player = event.getPlayer();
      Location respawnLoc = event.getRespawnLocation().clone();
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (player.isOnline()) {
            this.updateClaimEntry(player, player.getLocation().getWorld() == respawnLoc.getWorld() ? player.getLocation() : respawnLoc, false);
         }
      }, 5L);
   }

   @EventHandler
   public void onQuit(PlayerQuitEvent event) {
      UUID id = event.getPlayer().getUniqueId();
      this.lastPlayerChunks.remove(id);
      this.silentTransitionUntil.remove(id);
      this.banNoticeCooldown.remove(id);
      this.pvpNoticeCooldown.remove(id);
   }

   private void protect(Player player, Location location, java.util.function.Consumer<Boolean> cancel) {
      if (!this.isEnabled()) {
         return;
      }
      ChunkKey chunkKey = key(location);
      if (chunkKey == null) {
         return;
      }
      Claim claim = this.claims.get(chunkKey);
      if (claim != null && !this.canBuild(player, claim)) {
         cancel.accept(true);
         this.sendProtected(player, claim);
      }
   }

   private void sendProtected(Player player, Claim claim) {
      this.send(player, this.config.getString("messages.protected", "&cDieses Grundstück gehört &e%owner%&c.").replace("%owner%", this.displayOwner(claim)));
   }

   private boolean isProtectedFromExplosions(Location location) {
      if (!this.isEnabled()) {
         return false;
      }
      ChunkKey chunkKey = key(location);
      if (chunkKey == null) {
         return false;
      }
      Claim claim = this.claims.get(chunkKey);
      if (claim == null) {
         return false;
      }
      if (this.isChunkFlagEnabled(claim, "explosion")) {
         return false;
      }
      return true;
   }

   private boolean canBuild(Player player, Claim claim) {
      if (this.hasPermission(player, "claim.admin.bypass", LEGACY_ADMIN_PERMISSION)) {
         return true;
      }
      if (!claim.clanKey.isEmpty()) {
         if (!claim.subgroupKey.isEmpty()) {
            return this.plugin.canBuildInClanSubgroup(player.getUniqueId(), claim.clanKey, claim.subgroupKey)
               || claim.trusted.containsKey(player.getUniqueId());
         }
         return this.plugin.isPlayerInClan(player.getUniqueId(), claim.clanKey)
            || claim.trusted.containsKey(player.getUniqueId());
      }
      return player.getUniqueId().equals(claim.owner) || claim.trusted.containsKey(player.getUniqueId());
   }

   private void updateClaimEntry(Player player, Location location) {
      this.updateClaimEntry(player, location, false);
   }

   private void updateClaimEntry(Player player, Location location, boolean forceDisplay) {
      if (!this.isEnabled() || location == null || location.getWorld() == null) {
         return;
      }
      ChunkKey currentKey = key(location);
      if (currentKey == null) {
         return;
      }
      boolean suppressed = !forceDisplay && this.isTransitionSuppressed(player.getUniqueId());
      ChunkKey previousKey = this.lastPlayerChunks.put(player.getUniqueId(), currentKey);
      if (suppressed) {
         return;
      }
      boolean sameChunk = currentKey.equals(previousKey);
      if (!forceDisplay && sameChunk) {
         return;
      }
      Claim claim = this.claims.get(currentKey);
      if (claim == null) {
         if (previousKey != null && this.claims.containsKey(previousKey)) {
            String freeZoneSubtitle = this.config.getString("defaults.free-zone-subtitle", "&2- Free Zone -");
            player.sendTitle("", color(freeZoneSubtitle), Math.max(0, this.config.getInt("title.fade-in", 5)),
               Math.max(0, this.config.getInt("title.stay", 45)), Math.max(0, this.config.getInt("title.fade-out", 10)));
         }
         return;
      }
      Integer previousRegion = previousKey == null ? null : this.connectedRegionIds.get(previousKey);
      Integer currentRegion = this.connectedRegionIds.get(currentKey);
      boolean sameConnectedRegion = previousRegion != null && previousRegion.equals(currentRegion);
      if (!shouldDisplayClaimTransition(sameChunk, sameConnectedRegion, forceDisplay, false)) {
         return;
      }
      String ownerLabel = this.displayOwner(claim);
      String titleOwner = (!claim.clanKey.isEmpty() && !claim.subgroupKey.isEmpty()) ? this.displayClanBase(claim) : ownerLabel;
      String title = resolveClaimDisplayTitle(claim.title, titleOwner);
      String subtitle = this.config.getString("defaults.subtitle", "&7Claim geschützt");
      subtitle = subtitle.replace("%owner%", titleOwner).replace("%title%", claim.title);
      player.sendTitle(title.isEmpty() ? "" : color(title), color(subtitle), Math.max(0, this.config.getInt("title.fade-in", 5)),
         Math.max(0, this.config.getInt("title.stay", 45)), Math.max(0, this.config.getInt("title.fade-out", 10)));
      this.sendClaimActionBar(player, currentKey, claim);
   }

   private int countClaims(UUID owner) {
      int count = 0;
      for (Claim claim : this.claims.values()) {
         if (claim.clanKey.isEmpty() && claim.owner.equals(owner)) {
            count++;
         }
      }
      return count;
   }

   private void sendClaimActionBar(Player player, ChunkKey key, Claim claim) {
      if (!this.config.getBoolean("actionbar.enabled", true)) {
         return;
      }
      int regionSize = this.connectedClaimCounts.getOrDefault(key, 1);
      String extra = regionSize > 1
         ? this.config.getString("actionbar.multiple-claims-format", " &8(&f%count%&7 verbundene Claims&8)").replace("%count%", Integer.toString(regionSize))
         : "";
      String pluginPrefix = this.plugin.applyPlaceholders(player, this.rawPrefix());
      String prefixText = stripColorCodes(pluginPrefix);
      String prefixGradient = this.config.getString(
         "actionbar.prefix-gradient", "<gradient:#41DD63:#29C9D7:#B64BEE>%prefix%</gradient>"
      ).replace("%prefix%", prefixText);
      Component prefixComponent = MINI_MESSAGE.deserialize(this.plugin.applyPlaceholders(player, prefixGradient));
      String format = this.config.getString("actionbar.format", "%prefix% | Chunk -> %spieler%%claims%");
      String ownerLabel = this.displayOwner(claim);
      String subgroupName = claim.subgroupName == null ? "" : claim.subgroupName;
      String message = format.replace("%spieler%", ownerLabel)
         .replace("%owner%", ownerLabel)
         .replace("%subgroup%", subgroupName)
         .replace("%count%", Integer.toString(regionSize))
         .replace("%claims%", extra);
      String[] parts = message.split("%prefix%", -1);
      Component actionBar = Component.empty();
      for (int i = 0; i < parts.length; i++) {
         actionBar = actionBar.append(LEGACY.deserialize(color(this.plugin.applyPlaceholders(player, parts[i]))));
         if (i < parts.length - 1) {
            actionBar = actionBar.append(prefixComponent);
         }
      }
      player.sendActionBar(actionBar);
   }

   public boolean hasUnlimitedClaims(Player player) {
      if (player == null) {
         return false;
      }
      return this.hasPermission(player, "claim.claims.unlimited")
         || this.hasPermission(player, "claim.admin.unlimited", "system.claim.unlimited");
   }

   public int getClaimLimit(Player player) {
      return player == null ? 0 : this.claimLimit(player);
   }

   private int claimLimit(Player player) {
      if (this.hasUnlimitedClaims(player)) {
         return Integer.MAX_VALUE;
      }
      int permissionLimit = 0;
      for (org.bukkit.permissions.PermissionAttachmentInfo permission : player.getEffectivePermissions()) {
         if (!permission.getValue()) {
            continue;
         }
         String node = permission.getPermission().toLowerCase(Locale.ROOT);
         if (node.startsWith("claim.claims.")) {
            String level = node.substring("claim.claims.".length());
            try {
               int parsed = Integer.parseInt(level);
               if (parsed > permissionLimit) {
                  permissionLimit = parsed;
               }
            } catch (NumberFormatException ignored) {
            }
         }
      }
      int baseLimit = permissionLimit > 0 ? permissionLimit : Math.max(1, this.config.getInt("max-claims-per-player", 10));
      KristallShopFeature kshop = this.plugin.getKristallShopFeature();
      int extra = kshop != null ? kshop.getExtraChunks(player.getUniqueId()) : 0;
      return baseLimit + Math.max(0, extra);
   }

   private double claimCost() {
      Object configured = this.config.get("cost.claim", "free");
      String value = String.valueOf(configured).trim();
      if (value.equalsIgnoreCase("free")) {
         return 0D;
      }
      try {
         double amount = Double.parseDouble(value);
         if (Double.isFinite(amount) && amount >= 0D) {
            return amount;
         }
      } catch (NumberFormatException ignored) {
      }
      this.plugin.getLogger().warning("Ungültiger Wert für features/chunks/config.yml cost.claim: '" + value + "'. Verwende free.");
      return 0D;
   }

   private boolean hasUsePermission(CommandSender sender) {
      return this.hasPermission(sender, USE_PERMISSION)
         || this.hasFeaturePermission(sender, this.config.getString("permissions.use", USE_PERMISSION));
   }

   private boolean hasPermission(CommandSender sender, String permission) {
      return this.hasFeaturePermission(sender, permission);
   }

   private boolean hasPermission(CommandSender sender, String permission, String legacyPermission) {
      return this.hasPermission(sender, permission) || this.hasPermission(sender, legacyPermission);
   }

   private boolean requirePermission(CommandSender sender, String permission) {
      if (this.hasPermission(sender, permission)) {
         return true;
      }
      this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
      return false;
   }

   private boolean canRunClaimAction(Player player, Claim claim, String ownPermission, String adminPermission) {
      boolean admin = this.hasPermission(player, adminPermission, LEGACY_ADMIN_PERMISSION);
      boolean owner = claim.clanKey.isEmpty()
         ? claim.owner.equals(player.getUniqueId())
         : this.plugin.hasClanPermission(player.getUniqueId(), claim.clanKey, "chunks");
      if ((!owner && !admin) || (!this.hasPermission(player, ownPermission) && !admin)) {
         if (!owner && !admin) {
            this.sendNotOwner(player, claim);
         } else {
            this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
         }
         return false;
      }
      return true;
   }

   private void sendNotOwner(Player player, Claim claim) {
      this.send(player, this.config.getString("messages.not-owner", "&cNur &e%owner% &ckann diesen Claim verwalten.")
         .replace("%owner%", this.displayOwner(claim)));
   }

   private String displayClanBase(Claim claim) {
      String formattedTag = this.plugin.getFormattedClanTag(claim.clanKey);
      if (formattedTag != null && !formattedTag.isEmpty()) {
         return formattedTag;
      }
      if (!claim.clanName.isEmpty()) {
         return "[" + claim.clanName + "]";
      }
      return claim.ownerName;
   }

   private String displayOwner(Claim claim) {
      if (!claim.clanKey.isEmpty()) {
         String base = this.displayClanBase(claim);
         if (!claim.subgroupKey.isEmpty()) {
            String subName = claim.subgroupName.isBlank() ? claim.subgroupKey : claim.subgroupName;
            return formatSubgroupOwnerLabel(base, subName);
         }
         return base;
      }
      return claim.ownerName;
   }

   private void rebuildConnectedClaimCounts() {
      this.connectedClaimCounts.clear();
      this.connectedRegionIds.clear();
      int regionCounter = 0;
      Set<ChunkKey> remaining = new HashSet<>(this.claims.keySet());
      while (!remaining.isEmpty()) {
         regionCounter++;
         ChunkKey start = remaining.iterator().next();
         Claim ownerClaim = this.claims.get(start);
         ArrayDeque<ChunkKey> queue = new ArrayDeque<>();
         List<ChunkKey> component = new ArrayList<>();
         remaining.remove(start);
         queue.add(start);
         while (!queue.isEmpty()) {
            ChunkKey current = queue.removeFirst();
            component.add(current);
            for (ChunkKey neighbor : List.of(
               new ChunkKey(current.worldId, current.x + 1, current.z),
               new ChunkKey(current.worldId, current.x - 1, current.z),
               new ChunkKey(current.worldId, current.x, current.z + 1),
               new ChunkKey(current.worldId, current.x, current.z - 1)
            )) {
               Claim neighborClaim = this.claims.get(neighbor);
               if (neighborClaim != null && sameClaimGroup(ownerClaim, neighborClaim) && remaining.remove(neighbor)) {
                  queue.addLast(neighbor);
               }
            }
         }
         for (ChunkKey key : component) {
            this.connectedClaimCounts.put(key, component.size());
            this.connectedRegionIds.put(key, regionCounter);
         }
      }
   }

   private boolean isDisabledWorld(String worldName) {
      return this.config.getStringList("disabled-worlds").stream().anyMatch(world -> world.equalsIgnoreCase(worldName));
   }

   private void ensureChunkFilesExist() {
      boolean created = false;
      if (!this.claimsFile.isFile()) {
         YamlConfiguration empty = new YamlConfiguration();
         empty.createSection("chunks");
         this.writeYamlAtomic(this.claimsFile, empty, "chunks-");
         created = true;
      }
      if (!this.clanClaimsFile.isFile()) {
         YamlConfiguration empty = new YamlConfiguration();
         empty.createSection("chunks");
         this.writeYamlAtomic(this.clanClaimsFile, empty, "clan-chunks-");
         created = true;
      }
      if (created) {
         this.knownClaimsFileStamp = this.claimsFileStamp();
      }
   }

   private void loadClaims() {
      this.claims.clear();
      this.clanChunkFlags.clear();
      this.knownClaimsFileStamp = this.claimsFileStamp();
      boolean migratedLegacyClanChunks = this.loadClaimsFromFile(this.claimsFile, false);
      this.loadClaimsFromFile(this.clanClaimsFile, true);
      if (migratedLegacyClanChunks) {
         this.saveClaims();
         this.plugin.getLogger().info("Bestehende Clan-Chunks wurden automatisch nach features/clans/chunks.yml ausgelagert.");
      }
      this.plugin.getLogger().info(this.claims.size() + " Chunk-Claims geladen.");
   }

   private boolean loadClaimsFromFile(File file, boolean clanFile) {
      if (file == null || !file.isFile()) {
         return false;
      }
      YamlConfiguration data = YamlConfiguration.loadConfiguration(file);
      if (clanFile) {
         ConfigurationSection settingsSection = data.getConfigurationSection("settings");
         if (settingsSection != null) {
            for (String clanKey : settingsSection.getKeys(false)) {
               ConfigurationSection cs = settingsSection.getConfigurationSection(clanKey);
               if (cs != null) {
                  ClanChunkFlags flags = new ClanChunkFlags();
                  flags.pvpMember = cs.getBoolean("pvp_member", false);
                  flags.explosion = cs.getBoolean("explosion", false);
                  this.clanChunkFlags.put(clanKey.toLowerCase(Locale.ROOT), flags);
               }
            }
         }
      }
      ConfigurationSection worlds = data.getConfigurationSection("chunks");
      if (worlds == null) {
         worlds = data.getConfigurationSection("claims");
      }
      if (worlds == null) {
         return false;
      }
      boolean foundClanInPlayerFile = false;
      for (String worldName : worlds.getKeys(false)) {
         UUID worldId;
         try {
            worldId = UUID.fromString(worldName);
         } catch (IllegalArgumentException ignored) {
            continue;
         }
         ConfigurationSection chunks = worlds.getConfigurationSection(worldName);
         if (chunks == null) {
            continue;
         }
         for (String chunkName : chunks.getKeys(false)) {
            String[] coordinates = chunkName.split(",", 2);
            if (coordinates.length != 2) {
               continue;
            }
            try {
               int chunkX = Integer.parseInt(coordinates[0]);
               int chunkZ = Integer.parseInt(coordinates[1]);
               ConfigurationSection section = chunks.getConfigurationSection(chunkName);
               if (section == null) {
                  continue;
               }
               UUID owner = UUID.fromString(section.getString("owner", ""));
               Claim claim = new Claim(owner, section.getString("owner-name", "Spieler"));
               claim.title = section.getString("title", "");
               claim.clanKey = section.getString("clan-key", "");
               claim.clanName = section.getString("clan-name", "");
               claim.subgroupKey = section.getString("subgroup-key", "");
               claim.subgroupName = section.getString("subgroup-name", "");
               if (clanFile && claim.clanKey.isEmpty()) {
                  continue;
               }
               if (!clanFile && !claim.clanKey.isEmpty()) {
                  foundClanInPlayerFile = true;
               }
               ConfigurationSection tpSection = section.getConfigurationSection("tp");
               if (tpSection != null && tpSection.contains("x") && tpSection.contains("y") && tpSection.contains("z")) {
                  claim.customTp = new TeleportPoint(
                     tpSection.getDouble("x"),
                     tpSection.getDouble("y"),
                     tpSection.getDouble("z"),
                     (float) tpSection.getDouble("yaw", 0.0),
                     (float) tpSection.getDouble("pitch", 0.0)
                  );
               }
               ConfigurationSection trusted = section.getConfigurationSection("trusted");
               if (trusted != null) {
                  for (String id : trusted.getKeys(false)) {
                     try {
                        claim.trusted.put(UUID.fromString(id), trusted.getString(id, id));
                     } catch (IllegalArgumentException ignored) {
                     }
                  }
               }
               ConfigurationSection banned = section.getConfigurationSection("banned");
               if (banned != null) {
                  for (String id : banned.getKeys(false)) {
                     try {
                        claim.banned.put(UUID.fromString(id), banned.getString(id, id));
                     } catch (IllegalArgumentException ignored) {
                     }
                  }
               }
               ConfigurationSection settingsSec = section.getConfigurationSection("settings");
               if (settingsSec != null) {
                  claim.explosion = settingsSec.getBoolean("explosion", false);
               }
               this.claims.put(new ChunkKey(worldId, chunkX, chunkZ), claim);
            } catch (IllegalArgumentException ignored) {
               this.plugin.getLogger().warning("Ungültiger Claim-Eintrag wird übersprungen: " + worldName + "/" + chunkName);
            }
         }
      }
      return foundClanInPlayerFile;
   }

   private boolean saveClaims() {
      YamlConfiguration playerData = new YamlConfiguration();
      YamlConfiguration clanData = new YamlConfiguration();
      for (Map.Entry<ChunkKey, Claim> entry : this.claims.entrySet()) {
         ChunkKey key = entry.getKey();
         Claim claim = entry.getValue();
         YamlConfiguration targetData = claim.clanKey.isEmpty() ? playerData : clanData;
         String path = "chunks." + key.worldId + "." + key.x + "," + key.z;
         targetData.set(path + ".owner", claim.owner.toString());
         targetData.set(path + ".owner-name", claim.ownerName);
         targetData.set(path + ".title", claim.title);
         if (!claim.clanKey.isEmpty()) {
            targetData.set(path + ".clan-key", claim.clanKey);
            targetData.set(path + ".clan-name", claim.clanName);
            if (!claim.subgroupKey.isEmpty()) {
               targetData.set(path + ".subgroup-key", claim.subgroupKey);
               targetData.set(path + ".subgroup-name", claim.subgroupName);
            }
         }
         if (claim.customTp != null) {
            targetData.set(path + ".tp.x", claim.customTp.x);
            targetData.set(path + ".tp.y", claim.customTp.y);
            targetData.set(path + ".tp.z", claim.customTp.z);
            targetData.set(path + ".tp.yaw", claim.customTp.yaw);
            targetData.set(path + ".tp.pitch", claim.customTp.pitch);
         }
         if (claim.clanKey.isEmpty()) {
            targetData.set(path + ".settings.explosion", claim.explosion);
         }
         for (Map.Entry<UUID, String> trusted : claim.trusted.entrySet()) {
            targetData.set(path + ".trusted." + trusted.getKey(), trusted.getValue());
         }
         for (Map.Entry<UUID, String> banned : claim.banned.entrySet()) {
            targetData.set(path + ".banned." + banned.getKey(), banned.getValue());
         }
      }
      for (Map.Entry<String, ClanChunkFlags> entry : this.clanChunkFlags.entrySet()) {
         String base = "settings." + entry.getKey();
         ClanChunkFlags flags = entry.getValue();
         clanData.set(base + ".pvp_member", flags.pvpMember);
         clanData.set(base + ".explosion", flags.explosion);
      }
      boolean okPlayer = this.writeYamlAtomic(this.claimsFile, playerData, "chunks-");
      boolean okClan = this.writeYamlAtomic(this.clanClaimsFile, clanData, "clan-chunks-");
      if (okPlayer && okClan) {
         this.knownClaimsFileStamp = this.claimsFileStamp();
         ClanFeature clanFeature = this.plugin.getClanFeature();
         if (clanFeature != null) {
            clanFeature.notifyLocalClanChunksChanged();
         }
         return true;
      }
      return false;
   }

   private boolean writeYamlAtomic(File file, YamlConfiguration data, String tempPrefix) {
      Path target = file.toPath();
      Path temp = null;
      try {
         Path parent = target.getParent();
         if (parent != null) {
            Files.createDirectories(parent);
         }
         temp = Files.createTempFile(parent, tempPrefix, ".tmp");
         data.save(temp.toFile());
         try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
         } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
         }
         return true;
      } catch (IOException exception) {
         this.plugin.getLogger().severe("Chunks konnten nicht gespeichert werden (" + file.getName() + "): " + exception.getMessage());
         return false;
      } finally {
         if (temp != null) {
            try {
               Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
         }
      }
   }

   private static ChunkKey key(Chunk chunk) {
      return new ChunkKey(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ());
   }

   private static ChunkKey key(Location location) {
      if (location == null || location.getWorld() == null) {
         return null;
      }
      return new ChunkKey(location.getWorld().getUID(), location.getBlockX() >> 4, location.getBlockZ() >> 4);
   }

   private static String stripColorCodes(String value) {
      return color(value)
         .replaceAll("(?i)(?:&|§)#[0-9a-f]{6}", "")
         .replaceAll("(?i)(?:&|§)x(?:&|§)[0-9a-f](?:&|§)[0-9a-f](?:&|§)[0-9a-f](?:&|§)[0-9a-f](?:&|§)[0-9a-f](?:&|§)[0-9a-f]", "")
         .replaceAll("(?i)§[0-9a-fk-or]", "")
         .replaceAll("<[^>]*>", "");
   }

   private static boolean sameChunk(Location from, Location to) {
      return from.getWorld() == to.getWorld() && (from.getBlockX() >> 4) == (to.getBlockX() >> 4) && (from.getBlockZ() >> 4) == (to.getBlockZ() >> 4);
   }

   private static List<String> prefixMatches(List<String> options, String partial) {
      String lower = partial.toLowerCase(Locale.ROOT);
      return options.stream().filter(option -> option.toLowerCase(Locale.ROOT).startsWith(lower)).toList();
   }

   public int countClanChunks(String clanKey) {
      if (clanKey == null || clanKey.isEmpty()) {
         return 0;
      }
      int count = 0;
      for (Claim claim : this.claims.values()) {
         if (clanKey.equals(claim.clanKey) && claim.subgroupKey.isEmpty()) {
            count++;
         }
      }
      return count;
   }

   /** Zählt alle Chunks eines Clans (Haupt-Clan-Chunks + Untergruppen-Chunks) auf diesem Server. */
   public int countTotalClanChunks(String clanKey) {
      if (clanKey == null || clanKey.isEmpty()) {
         return 0;
      }
      int count = 0;
      for (Claim claim : this.claims.values()) {
         if (clanKey.equals(claim.clanKey)) {
            count++;
         }
      }
      return count;
   }

   /** Erstellt eine Momentaufnahme aller lokalen Clan-Chunk-Zahlen (inkl. Untergruppen-Chunks) je Clan. */
   public Map<String, Integer> snapshotTotalClanChunkCounts() {
      Map<String, Integer> counts = new HashMap<>();
      for (Claim claim : this.claims.values()) {
         if (claim != null && claim.clanKey != null && !claim.clanKey.isEmpty()) {
            counts.merge(claim.clanKey, 1, Integer::sum);
         }
      }
      return counts;
   }

   public int countSubgroupChunks(String clanKey, String subgroupKey) {
      if (clanKey == null || clanKey.isEmpty() || subgroupKey == null || subgroupKey.isEmpty()) {
         return 0;
      }
      String normSub = ClanSubgroupManager.normalizeKey(subgroupKey);
      int count = 0;
      for (Claim claim : this.claims.values()) {
         if (clanKey.equals(claim.clanKey) && normSub.equals(claim.subgroupKey)) {
            count++;
         }
      }
      return count;
   }

   public String claimSubgroupChunk(Player player, String clanKey, String clanName, String subgroupKey, String subgroupName, int maxSubgroupChunks) {
      if (!this.isEnabled()) {
         return "&cDas Claim-Feature ist deaktiviert.";
      }
      Chunk chunk = player.getLocation().getChunk();
      if (this.isDisabledWorld(chunk.getWorld().getName())) {
         return "&cClaims sind in dieser Welt deaktiviert.";
      }
      ChunkKey key = key(chunk);
      Claim existing = this.claims.get(key);
      if (existing != null) {
         return "&cDieser Chunk gehört bereits &e" + this.displayOwner(existing) + "&c.";
      }
      String normSub = ClanSubgroupManager.normalizeKey(subgroupKey);
      int current = this.countSubgroupChunks(clanKey, normSub);
      if (maxSubgroupChunks > 0 && current >= maxSubgroupChunks) {
         return "&cDie Untergruppe &e" + subgroupName + " &chat das Chunk-Limit (&e" + maxSubgroupChunks + "&c) erreicht.";
      }
      Claim claim = new Claim(player.getUniqueId(), player.getName());
      claim.clanKey = clanKey;
      claim.clanName = clanName;
      claim.subgroupKey = normSub;
      claim.subgroupName = subgroupName == null ? "" : subgroupName;
      this.inheritAdjacentTitle(key, claim);
      this.claims.put(key, claim);
      if (!this.saveClaims()) {
         this.claims.remove(key);
         return "&cDer Untergruppen-Chunk konnte nicht gespeichert werden.";
      }
      this.rebuildConnectedClaimCounts();
      this.updateClaimEntry(player, player.getLocation(), true);
      String limitText = maxSubgroupChunks <= 0 ? "∞" : Integer.toString(maxSubgroupChunks);
      return "&aUntergruppen-Chunk für &r" + this.displayClanBase(claim) + " &8» &b" + subgroupName + " &agesichert. &7(&f" + (current + 1) + "&7/&f" + limitText + "&7)";
   }

   public String unclaimSubgroupChunk(Player player, String clanKey, String subgroupKey, String subgroupName) {
      if (!this.isEnabled()) {
         return "&cDas Claim-Feature ist deaktiviert.";
      }
      String normSub = ClanSubgroupManager.normalizeKey(subgroupKey);
      ChunkKey key = key(player.getLocation().getChunk());
      Claim existing = this.claims.get(key);
      if (existing == null || !clanKey.equals(existing.clanKey) || !normSub.equals(existing.subgroupKey)) {
         return "&cDieser Chunk gehört nicht zur Untergruppe &e" + subgroupName + "&c.";
      }
      this.claims.remove(key);
      if (!this.saveClaims()) {
         this.claims.put(key, existing);
         return "&cDer Untergruppen-Chunk konnte nicht freigegeben werden.";
      }
      this.rebuildConnectedClaimCounts();
      return "&aDer Untergruppen-Chunk von &b" + subgroupName + " &aist jetzt wieder frei.";
   }

   public void removeSubgroupChunks(String clanKey, String subgroupKey) {
      if (clanKey == null || clanKey.isEmpty() || subgroupKey == null || subgroupKey.isEmpty()) {
         return;
      }
      String normSub = ClanSubgroupManager.normalizeKey(subgroupKey);
      boolean removed = this.claims.entrySet().removeIf(entry ->
         clanKey.equals(entry.getValue().clanKey) && normSub.equals(entry.getValue().subgroupKey));
      if (removed) {
         this.saveClaims();
         this.rebuildConnectedClaimCounts();
      }
   }

   public void renameSubgroupChunks(String clanKey, String oldSubKey, String newSubKey, String newSubName) {
      if (clanKey == null || oldSubKey == null || newSubKey == null) {
         return;
      }
      String normOld = ClanSubgroupManager.normalizeKey(oldSubKey);
      String normNew = ClanSubgroupManager.normalizeKey(newSubKey);
      boolean changed = false;
      for (Claim claim : this.claims.values()) {
         if (clanKey.equals(claim.clanKey) && normOld.equals(claim.subgroupKey)) {
            claim.subgroupKey = normNew;
            claim.subgroupName = newSubName == null ? "" : newSubName;
            changed = true;
         }
      }
      if (changed) {
         this.saveClaims();
         this.rebuildConnectedClaimCounts();
      }
   }

   public List<String> listClanChunks(String clanKey) {
      List<String> list = new ArrayList<>();
      if (clanKey == null || clanKey.isEmpty()) {
         return list;
      }
      List<ChunkRegion> regions = this.clanChunkRegions(clanKey);
      for (int i = 0; i < regions.size(); i++) {
         ChunkRegion region = regions.get(i);
         ChunkKey ck = region.representative;
         String sizeNote = region.chunks.size() > 1 ? " [" + region.chunks.size() + " Chunks]" : "";
         list.add("#" + (i + 1) + " " + worldLabel(ck) + " (" + (ck.x * 16 + 8) + ", " + (ck.z * 16 + 8) + ")" + sizeNote);
      }
      return list;
   }

   public String claimClanChunk(Player player, String clanKey, String clanName, int maxClanChunks) {
      if (!this.isEnabled()) {
         return "&cDas Claim-Feature ist deaktiviert.";
      }
      Chunk chunk = player.getLocation().getChunk();
      if (this.isDisabledWorld(chunk.getWorld().getName())) {
         return "&cClaims sind in dieser Welt deaktiviert.";
      }
      ChunkKey key = key(chunk);
      Claim existing = this.claims.get(key);
      if (existing != null) {
         return "&cDieser Chunk gehört bereits &e" + this.displayOwner(existing) + "&c.";
      }
      int current = this.countClanChunks(clanKey);
      if (maxClanChunks > 0 && current >= maxClanChunks) {
         return "&cDein Clan hat das Chunk-Limit (&e" + maxClanChunks + "&c) erreicht.";
      }
      Claim claim = new Claim(player.getUniqueId(), player.getName());
      claim.clanKey = clanKey;
      claim.clanName = clanName;
      this.inheritAdjacentTitle(key, claim);
      this.claims.put(key, claim);
      if (!this.saveClaims()) {
         this.claims.remove(key);
         return "&cDer Clan-Chunk konnte nicht gespeichert werden.";
      }
      this.rebuildConnectedClaimCounts();
      this.updateClaimEntry(player, player.getLocation(), true);
      String limitText = maxClanChunks <= 0 ? "∞" : Integer.toString(maxClanChunks);
      return "&aClan-Chunk für &r" + this.displayClanBase(claim) + " &agesichert. &7(&f" + (current + 1) + "&7/&f" + limitText + "&7)";
   }

   public void removeClanChunks(String clanKey) {
      if (clanKey == null || clanKey.isEmpty()) {
         return;
      }
      boolean removed = this.claims.entrySet().removeIf(entry -> clanKey.equals(entry.getValue().clanKey));
      if (removed) {
         this.saveClaims();
         this.rebuildConnectedClaimCounts();
      }
   }

   public void renameClanChunks(String oldKey, String newKey, String newName) {
      if (oldKey == null || oldKey.isEmpty() || newKey == null || newKey.isEmpty()) {
         return;
      }
      boolean changed = false;
      for (Claim claim : this.claims.values()) {
         if (oldKey.equals(claim.clanKey)) {
            claim.clanKey = newKey;
            claim.clanName = newName == null ? "" : newName;
            changed = true;
         }
      }
      if (changed) {
         this.saveClaims();
         this.rebuildConnectedClaimCounts();
      }
   }

   public String unclaimClanChunk(Player player, String clanKey) {
      if (!this.isEnabled()) {
         return "&cDas Claim-Feature ist deaktiviert.";
      }
      ChunkKey key = key(player.getLocation().getChunk());
      Claim existing = this.claims.get(key);
      if (existing == null || !clanKey.equals(existing.clanKey) || !existing.subgroupKey.isEmpty()) {
         return "&cDieser Chunk gehört nicht zu den normalen Clan-Chunks deines Clans.";
      }
      this.claims.remove(key);
      if (!this.saveClaims()) {
         this.claims.put(key, existing);
         return "&cDer Clan-Chunk konnte nicht freigegeben werden.";
      }
      this.rebuildConnectedClaimCounts();
      return "&aDer Clan-Chunk ist jetzt wieder frei.";
   }

   public String adminUnclaimClanChunk(Player player) {
      if (!this.isEnabled()) {
         return "&cDas Claim-Feature ist deaktiviert.";
      }
      ChunkKey key = key(player.getLocation().getChunk());
      Claim existing = this.claims.get(key);
      if (existing == null || existing.clanKey.isEmpty()) {
         return "&cDieser Chunk ist kein Clan-Chunk.";
      }
      String ownerLabel = this.displayOwner(existing);
      this.claims.remove(key);
      if (!this.saveClaims()) {
         this.claims.put(key, existing);
         return "&cDer Clan-Chunk konnte nicht freigegeben werden.";
      }
      this.rebuildConnectedClaimCounts();
      return "&aClan-Chunk von &e" + ownerLabel + " &aadministrativ freigegeben.";
   }

   public String adminSetClanChunkTitle(Player player, String rawTitle) {
      if (!this.isEnabled()) {
         return "&cDas Claim-Feature ist deaktiviert.";
      }
      ChunkKey key = key(player.getLocation().getChunk());
      Claim existing = this.claims.get(key);
      if (existing == null || existing.clanKey.isEmpty()) {
         return "&cDieser Chunk ist kein Clan-Chunk.";
      }
      String trimmed = rawTitle == null ? "" : rawTitle.trim();
      if (trimmed.length() > 80) {
         return "&cDer Titel darf höchstens 80 Zeichen lang sein.";
      }
      String value = trimmed.equalsIgnoreCase("reset") ? "" : trimmed;
      List<Claim> region = this.connectedClaims(key);
      List<String> previousTitles = new ArrayList<>(region.size());
      for (Claim part : region) {
         previousTitles.add(part.title);
         part.title = value;
      }
      if (!this.saveClaims()) {
         for (int i = 0; i < region.size(); i++) {
            region.get(i).title = previousTitles.get(i);
         }
         return "&cDer Titel konnte nicht gespeichert werden.";
      }
      return value.isEmpty()
         ? "&aTitel des Clan-Chunks von &e" + this.displayOwner(existing) + " &azurückgesetzt."
         : "&aTitel des Clan-Chunks von &e" + this.displayOwner(existing) + " &agesetzt: &f" + value;
   }

   private static final class ClanChunkFlags {
      private boolean pvpMember = false;
      private boolean explosion = false;
   }

   private static final class Claim {
      private final UUID owner;
      private String ownerName;
      private final Map<UUID, String> trusted = new HashMap<>();
      private final Map<UUID, String> banned = new HashMap<>();
      private String title = "";
      private String clanKey = "";
      private String clanName = "";
      private String subgroupKey = "";
      private String subgroupName = "";
      private TeleportPoint customTp;
      private boolean explosion = false;
      private Claim(UUID owner, String ownerName) {
         this.owner = owner;
         this.ownerName = ownerName;
      }
      private String displayOwner() {
         if (!this.clanName.isEmpty()) {
            return !this.subgroupName.isEmpty()
               ? "Clan " + this.clanName + " (" + this.subgroupName + ")"
               : "Clan " + this.clanName;
         }
         return this.ownerName;
      }
   }

   private record TeleportPoint(double x, double y, double z, float yaw, float pitch) {
   }

   private record ChunkRegion(UUID worldId, ChunkKey representative, List<ChunkKey> chunks, TeleportPoint customTp) {
   }

   private record ChunkKey(UUID worldId, int x, int z) {
   }
}
