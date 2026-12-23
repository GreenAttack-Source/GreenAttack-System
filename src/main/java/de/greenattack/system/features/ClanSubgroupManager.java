package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Verwaltung von Clan-Untergruppen inkl. eigener Konfiguration (features/clans/subgroups.yml)
 * und persistenter Datenspeicherung (features/clans/subgroups-data.yml).
 */
final class ClanSubgroupManager {

   private static final Pattern ALLOWED_NAME_CHARS = Pattern.compile("^[A-Za-z0-9ÄÖÜäöüß _-]+$");

   private final GreenAttackSystemPlugin plugin;
   private final File configFile;
   private final File dataFile;
   private YamlConfiguration config;
   private final Map<String, Map<String, SubgroupData>> clans = new LinkedHashMap<>();

   ClanSubgroupManager(GreenAttackSystemPlugin plugin) {
      this.plugin = plugin;
      File clanDir = new File(plugin.getDataFolder(), "features/clans");
      this.configFile = new File(clanDir, "subgroups.yml");
      this.dataFile = new File(clanDir, "subgroups-data.yml");
      this.reloadConfig();
      this.loadData();
   }

   synchronized void reloadConfig() {
      File parent = this.configFile.getParentFile();
      if (parent != null && !parent.exists()) {
         parent.mkdirs();
      }
      if (!this.configFile.isFile()) {
         try (var in = this.plugin.getResource("features/clans/subgroups.yml")) {
            if (in != null) {
               Files.copy(in, this.configFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
         } catch (IOException ex) {
            this.plugin.getLogger().warning("[Clan-Untergruppen] Standard-Config konnte nicht kopiert werden: " + ex.getMessage());
         }
      }
      this.config = YamlConfiguration.loadConfiguration(this.configFile);
      ConfigDefaults.merge(this.plugin, this.config, "features/clans/subgroups.yml");
      try {
         this.config.save(this.configFile);
      } catch (IOException ex) {
         this.plugin.getLogger().warning("[Clan-Untergruppen] subgroups.yml konnte nicht gespeichert werden: " + ex.getMessage());
      }
   }

   boolean isEnabled() {
      return this.config != null && this.config.getBoolean("enabled", true);
   }

   int maxSubgroupsPerClan() {
      return Math.max(0, Math.min(21, this.config.getInt("max-subgroups-per-clan", 5)));
   }

   int maxChunksPerSubgroup() {
      return Math.max(0, this.config.getInt("max-chunks-per-subgroup", 10));
   }

   int maxMembersPerSubgroup() {
      return Math.max(0, Math.min(21, this.config.getInt("max-members-per-subgroup", 15)));
   }

   int minNameLength() {
      return Math.max(1, Math.min(16, this.config.getInt("min-name-length", 2)));
   }

   int maxNameLength() {
      return Math.max(this.minNameLength(), Math.min(32, this.config.getInt("max-name-length", 20)));
   }

   String defaultIconName() {
      String raw = this.config == null ? "CYAN_BANNER" : this.config.getString("default-icon", "CYAN_BANNER");
      Material mat = raw == null ? null : Material.matchMaterial(raw.trim().toUpperCase(Locale.ROOT));
      return (mat != null && mat.isItem()) ? mat.name() : "CYAN_BANNER";
   }

   String message(String key, String fallback) {
      if (this.config == null) {
         return fallback;
      }
      return this.config.getString("messages." + key, fallback);
   }

   static String normalizeKey(String name) {
      if (name == null) {
         return "";
      }
      return name.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "_");
   }

   static String validateName(String raw, int minLen, int maxLen) {
      if (raw == null) {
         return null;
      }
      String clean = raw.replaceAll("[§&][0-9a-fk-orA-FK-OR]", "").trim().replaceAll("\\s+", " ");
      if (clean.length() < minLen || clean.length() > maxLen) {
         return null;
      }
      if (!ALLOWED_NAME_CHARS.matcher(clean).matches()) {
         return null;
      }
      return clean;
   }

   String validateName(String raw) {
      return validateName(raw, this.minNameLength(), this.maxNameLength());
   }

   /**
    * Prüft, ob ein Clan-Mitglied eine Untergruppe bearbeiten darf
    * (Besitzer der Untergruppe, Spieler mit Clan-Permission 'subgroups' oder Clan-Owner).
    */
   static boolean canEditSubgroup(UUID actorId, boolean hasSubgroupsPermission, SubgroupData subgroup) {
      if (actorId == null || subgroup == null) {
         return false;
      }
      if (hasSubgroupsPermission) {
         return true;
      }
      return actorId.equals(subgroup.ownerId);
   }

   /**
    * Prüft, ob ein Clan-Mitglied in einem Untergruppen-Chunk bauen/interagieren darf
    * (Untergruppen-Besitzer, Untergruppen-Mitglied, 'subgroups'-Permission oder Clan-Owner).
    */
   static boolean canBuildInSubgroup(UUID actorId, boolean hasSubgroupsPermission, SubgroupData subgroup) {
      if (actorId == null || subgroup == null) {
         return false;
      }
      if (hasSubgroupsPermission || actorId.equals(subgroup.ownerId)) {
         return true;
      }
      return subgroup.members.contains(actorId);
   }

   synchronized List<SubgroupData> listSubgroups(String clanKey) {
      if (clanKey == null || clanKey.isBlank()) {
         return List.of();
      }
      Map<String, SubgroupData> map = this.clans.get(clanKey.toLowerCase(Locale.ROOT));
      if (map == null || map.isEmpty()) {
         return List.of();
      }
      return new ArrayList<>(map.values());
   }

   synchronized SubgroupData getSubgroup(String clanKey, String subgroupKey) {
      if (clanKey == null || subgroupKey == null) {
         return null;
      }
      Map<String, SubgroupData> map = this.clans.get(clanKey.toLowerCase(Locale.ROOT));
      return map == null ? null : map.get(normalizeKey(subgroupKey));
   }

   synchronized SubgroupData createSubgroup(String clanKey, String name, UUID ownerId) {
      String cKey = clanKey.toLowerCase(Locale.ROOT);
      String sKey = normalizeKey(name);
      if (sKey.isEmpty()) {
         return null;
      }
      Map<String, SubgroupData> map = this.clans.computeIfAbsent(cKey, k -> new LinkedHashMap<>());
      if (map.containsKey(sKey)) {
         return null;
      }
      SubgroupData created = new SubgroupData(sKey, name, ownerId, System.currentTimeMillis());
      map.put(sKey, created);
      this.saveData();
      return created;
   }

   synchronized SubgroupData deleteSubgroup(String clanKey, String subgroupKey) {
      if (clanKey == null || subgroupKey == null) {
         return null;
      }
      String cKey = clanKey.toLowerCase(Locale.ROOT);
      Map<String, SubgroupData> map = this.clans.get(cKey);
      if (map == null) {
         return null;
      }
      SubgroupData removed = map.remove(normalizeKey(subgroupKey));
      if (removed != null) {
         if (map.isEmpty()) {
            this.clans.remove(cKey);
         }
         this.saveData();
      }
      return removed;
   }

   synchronized RenameOutcome renameSubgroup(String clanKey, String oldSubKey, String newName) {
      String cKey = clanKey.toLowerCase(Locale.ROOT);
      Map<String, SubgroupData> map = this.clans.get(cKey);
      if (map == null) {
         return new RenameOutcome(false, null, "NOT_FOUND");
      }
      String oldKey = normalizeKey(oldSubKey);
      SubgroupData existing = map.get(oldKey);
      if (existing == null) {
         return new RenameOutcome(false, null, "NOT_FOUND");
      }
      String newKey = normalizeKey(newName);
      if (newKey.isEmpty()) {
         return new RenameOutcome(false, null, "INVALID");
      }
      if (!newKey.equals(oldKey) && map.containsKey(newKey)) {
         return new RenameOutcome(false, null, "EXISTS");
      }
      SubgroupData updated = new SubgroupData(newKey, newName, existing.ownerId, existing.createdAt);
      updated.members.addAll(existing.members);
      map.remove(oldKey);
      map.put(newKey, updated);
      this.saveData();
      return new RenameOutcome(true, updated, "OK");
   }

   synchronized boolean setOwner(String clanKey, String subgroupKey, UUID newOwnerId) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || newOwnerId == null) {
         return false;
      }
      UUID previousOwner = sub.ownerId;
      sub.ownerId = newOwnerId;
      sub.members.remove(newOwnerId);
      if (previousOwner != null && !previousOwner.equals(newOwnerId)) {
         sub.members.add(previousOwner);
      }
      this.saveData();
      return true;
   }

   synchronized boolean addMember(String clanKey, String subgroupKey, UUID memberId) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || memberId == null) {
         return false;
      }
      if (memberId.equals(sub.ownerId) || sub.members.contains(memberId)) {
         return false;
      }
      sub.members.add(memberId);
      this.saveData();
      return true;
   }

   synchronized boolean removeMember(String clanKey, String subgroupKey, UUID memberId) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || memberId == null) {
         return false;
      }
      if (!sub.members.remove(memberId)) {
         return false;
      }
      this.saveData();
      return true;
   }

   synchronized void removePlayerFromClan(String clanKey, UUID playerId) {
      if (clanKey == null || playerId == null) {
         return;
      }
      Map<String, SubgroupData> map = this.clans.get(clanKey.toLowerCase(Locale.ROOT));
      if (map == null || map.isEmpty()) {
         return;
      }
      boolean changed = false;
      for (SubgroupData sub : map.values()) {
         if (sub.members.remove(playerId)) {
            changed = true;
         }
         if (playerId.equals(sub.ownerId)) {
            if (!sub.members.isEmpty()) {
               UUID nextOwner = sub.members.iterator().next();
               sub.members.remove(nextOwner);
               sub.ownerId = nextOwner;
            } else {
               sub.ownerId = null;
            }
            changed = true;
         }
      }
      if (changed) {
         this.saveData();
      }
   }

   synchronized void removeClan(String clanKey) {
      if (clanKey == null || clanKey.isBlank()) {
         return;
      }
      if (this.clans.remove(clanKey.toLowerCase(Locale.ROOT)) != null) {
         this.saveData();
      }
   }

   synchronized void renameClan(String oldClanKey, String newClanKey) {
      if (oldClanKey == null || newClanKey == null) {
         return;
      }
      String oldK = oldClanKey.toLowerCase(Locale.ROOT);
      String newK = newClanKey.toLowerCase(Locale.ROOT);
      if (oldK.equals(newK)) {
         return;
      }
      Map<String, SubgroupData> existing = this.clans.remove(oldK);
      if (existing != null) {
         this.clans.put(newK, existing);
         this.saveData();
      }
   }

   synchronized void pruneOrphanClans(Set<String> validClanKeys) {
      if (validClanKeys == null) {
         return;
      }
      Set<String> lower = new LinkedHashSet<>();
      for (String k : validClanKeys) {
         if (k != null) {
            lower.add(k.toLowerCase(Locale.ROOT));
         }
      }
      if (this.clans.keySet().removeIf(k -> !lower.contains(k))) {
         this.saveData();
      }
   }

   private synchronized void loadData() {
      this.clans.clear();
      if (!this.dataFile.isFile()) {
         return;
      }
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(this.dataFile);
      ConfigurationSection clansSec = yaml.getConfigurationSection("clans");
      if (clansSec == null) {
         return;
      }
      for (String clanKey : clansSec.getKeys(false)) {
         ConfigurationSection clanSec = clansSec.getConfigurationSection(clanKey);
         if (clanSec == null) {
            continue;
         }
         Map<String, SubgroupData> map = new LinkedHashMap<>();
         for (String subKey : clanSec.getKeys(false)) {
            ConfigurationSection s = clanSec.getConfigurationSection(subKey);
            if (s == null) {
               continue;
            }
            String name = s.getString("name", subKey);
            UUID ownerId = null;
            String rawOwner = s.getString("owner", "");
            if (rawOwner != null && !rawOwner.isBlank()) {
               try {
                  ownerId = UUID.fromString(rawOwner.trim());
               } catch (IllegalArgumentException ignored) {
               }
            }
            long createdAt = s.getLong("created-at", 0L);
            String normalized = normalizeKey(subKey);
            SubgroupData data = new SubgroupData(normalized, name, ownerId, createdAt);
            for (String mStr : s.getStringList("members")) {
               try {
                  UUID mId = UUID.fromString(mStr.trim());
                  if (!mId.equals(ownerId)) {
                     data.members.add(mId);
                  }
               } catch (IllegalArgumentException ignored) {
               }
            }
            map.put(normalized, data);
         }
         if (!map.isEmpty()) {
            this.clans.put(clanKey.toLowerCase(Locale.ROOT), map);
         }
      }
   }

   synchronized void saveData() {
      YamlConfiguration yaml = new YamlConfiguration();
      for (Map.Entry<String, Map<String, SubgroupData>> clanEntry : this.clans.entrySet()) {
         for (SubgroupData sub : clanEntry.getValue().values()) {
            String base = "clans." + clanEntry.getKey() + "." + sub.key;
            yaml.set(base + ".name", sub.name);
            yaml.set(base + ".owner", sub.ownerId == null ? "" : sub.ownerId.toString());
            List<String> memberStrings = new ArrayList<>();
            for (UUID mId : sub.members) {
               memberStrings.add(mId.toString());
            }
            yaml.set(base + ".members", memberStrings);
            yaml.set(base + ".created-at", sub.createdAt);
         }
      }
      Path target = this.dataFile.toPath();
      Path temp = null;
      try {
         Path parent = target.getParent();
         if (parent != null) {
            Files.createDirectories(parent);
         }
         temp = Files.createTempFile(parent, "subgroups-data-", ".tmp");
         yaml.save(temp.toFile());
         try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
         } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
         }
      } catch (IOException ex) {
         this.plugin.getLogger().severe("[Clan-Untergruppen] subgroups-data.yml konnte nicht gespeichert werden: " + ex.getMessage());
      } finally {
         if (temp != null) {
            try {
               Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
         }
      }
   }

   record RenameOutcome(boolean success, SubgroupData updated, String reason) {
   }

   static final class SubgroupData {
      final String key;
      final String name;
      UUID ownerId;
      final long createdAt;
      final Set<UUID> members = new LinkedHashSet<>();

      SubgroupData(String key, String name, UUID ownerId, long createdAt) {
         this.key = key;
         this.name = name;
         this.ownerId = ownerId;
         this.createdAt = createdAt;
      }

      Set<UUID> allMemberIdsView() {
         Set<UUID> all = new LinkedHashSet<>();
         if (this.ownerId != null) {
            all.add(this.ownerId);
         }
         all.addAll(this.members);
         return Collections.unmodifiableSet(all);
      }
   }
}
