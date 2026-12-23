package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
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
 * Verwaltung von Clan-Untergruppen inkl. eigener Konfiguration (features/clans/subgroups.yml),
 * eigener Untergruppen-Rollen, Untergruppen-Rechte, Untergruppen-Settings (PvP / Explosionen)
 * und persistenter Datenspeicherung (features/clans/subgroups-data.yml).
 */
final class ClanSubgroupManager {

   static final String ROLE_OWNER = "owner";
   static final String ROLE_MEMBER = "member";
   static final int OWNER_WEIGHT = 1000;
   static final int MEMBER_WEIGHT = 1;

   static final List<String> SUBGROUP_PERMISSIONS = List.of(
      "members_view",
      "members_manage",
      "roles_view",
      "roles_edit",
      "role_assign",
      "chunks",
      "rename",
      "settings"
   );

   private static final Pattern ALLOWED_NAME_CHARS = Pattern.compile("^[A-Za-z0-9ÄÖÜäöüß _-]+$");
   private static final Pattern ALLOWED_ROLE_CHARS = Pattern.compile("^[A-Za-z0-9ÄÖÜäöüß_-]{2,16}$");

   private final GreenAttackSystemPlugin plugin;
   private final File configFile;
   private final File dataFile;
   private YamlConfiguration config;
   private final Map<String, Map<String, SubgroupData>> clans = new LinkedHashMap<>();

   ClanSubgroupManager(GreenAttackSystemPlugin plugin, boolean mainClanSubgroupsEnabled) {
      this.plugin = plugin;
      File clanDir = new File(plugin.getDataFolder(), "features/clans");
      this.configFile = new File(clanDir, "subgroups.yml");
      this.dataFile = new File(clanDir, "subgroups-data.yml");
      this.reloadConfig(mainClanSubgroupsEnabled);
      this.loadData();
   }

   synchronized void reloadConfig(boolean mainClanSubgroupsEnabled) {
      File parent = this.configFile.getParentFile();
      if (parent != null && !parent.exists()) {
         parent.mkdirs();
      }
      if (!this.configFile.isFile()) {
         if (!mainClanSubgroupsEnabled) {
            this.config = new YamlConfiguration();
            this.config.set("enabled", false);
            return;
         }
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

   int maxRolesPerSubgroup() {
      return Math.max(1, Math.min(20, this.config.getInt("max-roles-per-subgroup", 8)));
   }

   boolean strictMainClanPermissionCap() {
      return this.config != null && this.config.getBoolean("strict-main-clan-permission-cap", false);
   }

   boolean defaultPvpMember() {
      return this.config != null && this.config.getBoolean("default-settings.pvp-member", false);
   }

   boolean defaultExplosion() {
      return this.config != null && this.config.getBoolean("default-settings.explosion", false);
   }

   Set<String> defaultMemberPermissions() {
      Set<String> perms = new LinkedHashSet<>();
      if (this.config != null) {
         for (String raw : this.config.getStringList("default-member-permissions")) {
            String key = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if (SUBGROUP_PERMISSIONS.contains(key)) {
               perms.add(key);
            }
         }
      }
      if (perms.isEmpty()) {
         perms.add("members_view");
         perms.add("roles_view");
      }
      return perms;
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

   static String permissionLabel(String perm) {
      return switch (perm) {
         case "members_view" -> "Mitglieder anzeigen";
         case "members_manage" -> "Mitglieder verwalten";
         case "roles_view" -> "Rollen ansehen";
         case "roles_edit" -> "Rollen erstellen/bearbeiten";
         case "role_assign" -> "Rollen vergeben";
         case "chunks" -> "Untergruppen-Chunks";
         case "rename" -> "Untergruppe umbenennen";
         case "settings" -> "Einstellungen (PvP/Expl.)";
         default -> perm;
      };
   }

   /** Zuordnung von Untergruppen-Permission zur entsprechenden Haupt-Clan-Permission (für strict-main-clan-permission-cap). */
   static String mappedMainClanPermission(String subPerm) {
      if (subPerm == null) {
         return "";
      }
      return switch (subPerm.toLowerCase(Locale.ROOT)) {
         case "members_view" -> "members_view";
         case "members_manage" -> "invite";
         case "roles_view" -> "roles_view";
         case "roles_edit" -> "roles_edit";
         case "role_assign" -> "role_assign";
         case "chunks" -> "chunks";
         case "rename" -> "rename";
         case "settings" -> "settings";
         default -> "";
      };
   }

   /** Effektives Setting einer Untergruppe: Ist das Haupt-Clan-Setting AUS, bleibt es auch in der Untergruppe immer AUS! */
   static boolean effectiveSetting(boolean mainClanEnabled, boolean subgroupEnabled) {
      return mainClanEnabled && subgroupEnabled;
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

   static String validateRoleName(String raw) {
      if (raw == null) {
         return null;
      }
      String clean = raw.replaceAll("[§&][0-9a-fk-orA-FK-OR]", "").trim();
      if (!ALLOWED_ROLE_CHARS.matcher(clean).matches()) {
         return null;
      }
      String low = clean.toLowerCase(Locale.ROOT);
      if (low.equals(ROLE_OWNER) || low.equals(ROLE_MEMBER) || low.equals("besitzer") || low.equals("mitglied")) {
         return null;
      }
      return clean;
   }

   String validateName(String raw) {
      return validateName(raw, this.minNameLength(), this.maxNameLength());
   }

   static boolean canEditSubgroup(UUID actorId, boolean hasSubgroupsPermission, SubgroupData subgroup) {
      if (actorId == null || subgroup == null) {
         return false;
      }
      if (hasSubgroupsPermission) {
         return true;
      }
      return actorId.equals(subgroup.ownerId);
   }

   /** Nur Besitzer, Clan-Owner oder Rollen mit Haupt-Clan-Permission 'subgroups' dürfen eine Untergruppe löschen. */
   static boolean canDeleteSubgroup(UUID actorId, boolean hasSubgroupsPermission, SubgroupData subgroup) {
      return canEditSubgroup(actorId, hasSubgroupsPermission, subgroup);
   }

   /**
    * Prüft, ob ein Spieler eine bestimmte Untergruppen-Permission besitzt:
    * - Untergruppen-Besitzer, Clan-Owner & 'subgroups'-Rolle besitzen sie immer.
    * - Untergruppen-Mitglieder besitzen sie über ihre Untergruppen-Rolle (bei strictMainCap zusätzlich durch Haupt-Clan-Recht begrenzt).
    */
   static boolean hasSubgroupPermission(
      UUID actorId,
      boolean hasMainSubgroupsPerm,
      boolean hasMappedMainPerm,
      boolean strictMainCap,
      SubgroupData subgroup,
      String permission
   ) {
      if (actorId == null || subgroup == null || permission == null || permission.isEmpty()) {
         return false;
      }
      if (hasMainSubgroupsPerm || actorId.equals(subgroup.ownerId)) {
         return true;
      }
      if (!subgroup.members.contains(actorId)) {
         return false;
      }
      SubgroupRole role = subgroup.roleOf(actorId);
      if (role == null || !role.permissions.contains(permission)) {
         return false;
      }
      return !strictMainCap || hasMappedMainPerm;
   }

   static int actorWeight(UUID actorId, boolean hasMainSubgroupsPerm, SubgroupData subgroup) {
      if (actorId == null || subgroup == null) {
         return 0;
      }
      if (hasMainSubgroupsPerm || actorId.equals(subgroup.ownerId)) {
         return OWNER_WEIGHT;
      }
      if (!subgroup.members.contains(actorId)) {
         return 0;
      }
      SubgroupRole role = subgroup.roleOf(actorId);
      return role == null ? MEMBER_WEIGHT : role.weight;
   }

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

   synchronized boolean isSubgroupSettingEnabled(String clanKey, String subgroupKey, String setting) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || setting == null) {
         return false;
      }
      return switch (setting.toLowerCase(Locale.ROOT)) {
         case "pvp_member", "pvpmember" -> sub.pvpMember;
         case "explosion" -> sub.explosion;
         default -> false;
      };
   }

   synchronized boolean toggleSubgroupSetting(String clanKey, String subgroupKey, String setting) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || setting == null) {
         return false;
      }
      boolean next;
      switch (setting.toLowerCase(Locale.ROOT)) {
         case "pvp_member", "pvpmember" -> {
            sub.pvpMember = !sub.pvpMember;
            next = sub.pvpMember;
         }
         case "explosion" -> {
            sub.explosion = !sub.explosion;
            next = sub.explosion;
         }
         default -> {
            return false;
         }
      }
      this.saveData();
      return next;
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
      created.pvpMember = this.defaultPvpMember();
      created.explosion = this.defaultExplosion();
      created.ensureSystemRoles(this.defaultMemberPermissions());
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
      updated.memberRoles.putAll(existing.memberRoles);
      updated.roles.putAll(existing.roles);
      updated.pvpMember = existing.pvpMember;
      updated.explosion = existing.explosion;
      updated.ensureSystemRoles(this.defaultMemberPermissions());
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
      sub.memberRoles.remove(newOwnerId);
      if (previousOwner != null && !previousOwner.equals(newOwnerId)) {
         sub.members.add(previousOwner);
         sub.memberRoles.put(previousOwner, ROLE_MEMBER);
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
      sub.memberRoles.put(memberId, ROLE_MEMBER);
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
      sub.memberRoles.remove(memberId);
      this.saveData();
      return true;
   }

   // ------------------------------------------------------------------ Untergruppen-Rollen

   synchronized SubgroupRole createRole(String clanKey, String subgroupKey, String roleName, int weight) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null) {
         return null;
      }
      sub.ensureSystemRoles(this.defaultMemberPermissions());
      String rKey = normalizeKey(roleName);
      if (rKey.isEmpty() || sub.roles.containsKey(rKey)) {
         return null;
      }
      int safeWeight = Math.max(MEMBER_WEIGHT + 1, Math.min(OWNER_WEIGHT - 1, weight));
      SubgroupRole role = new SubgroupRole(rKey, roleName, safeWeight, new LinkedHashSet<>(this.defaultMemberPermissions()), false);
      sub.roles.put(rKey, role);
      this.saveData();
      return role;
   }

   synchronized boolean deleteRole(String clanKey, String subgroupKey, String roleKey) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || roleKey == null) {
         return false;
      }
      String rKey = normalizeKey(roleKey);
      SubgroupRole role = sub.roles.get(rKey);
      if (role == null || role.system) {
         return false;
      }
      sub.roles.remove(rKey);
      for (Map.Entry<UUID, String> entry : sub.memberRoles.entrySet()) {
         if (rKey.equals(entry.getValue())) {
            entry.setValue(ROLE_MEMBER);
         }
      }
      this.saveData();
      return true;
   }

   synchronized boolean toggleRolePermission(String clanKey, String subgroupKey, String roleKey, String perm) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || roleKey == null || perm == null || !SUBGROUP_PERMISSIONS.contains(perm)) {
         return false;
      }
      sub.ensureSystemRoles(this.defaultMemberPermissions());
      SubgroupRole role = sub.roles.get(normalizeKey(roleKey));
      if (role == null || ROLE_OWNER.equals(role.key)) {
         return false;
      }
      if (role.permissions.contains(perm)) {
         role.permissions.remove(perm);
      } else {
         role.permissions.add(perm);
      }
      this.saveData();
      return true;
   }

   synchronized boolean adjustRoleWeight(String clanKey, String subgroupKey, String roleKey, int delta, int actorMaxWeight) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || roleKey == null) {
         return false;
      }
      SubgroupRole role = sub.roles.get(normalizeKey(roleKey));
      if (role == null || role.system) {
         return false;
      }
      int maxAllowed = Math.min(OWNER_WEIGHT - 1, actorMaxWeight - 1);
      int next = Math.max(MEMBER_WEIGHT + 1, Math.min(maxAllowed, role.weight + delta));
      if (next == role.weight) {
         return false;
      }
      role.weight = next;
      this.saveData();
      return true;
   }

   synchronized boolean assignRole(String clanKey, String subgroupKey, UUID memberId, String roleKey) {
      SubgroupData sub = this.getSubgroup(clanKey, subgroupKey);
      if (sub == null || memberId == null || !sub.members.contains(memberId)) {
         return false;
      }
      sub.ensureSystemRoles(this.defaultMemberPermissions());
      String rKey = normalizeKey(roleKey);
      SubgroupRole role = sub.roles.get(rKey);
      if (role == null || ROLE_OWNER.equals(role.key)) {
         return false;
      }
      sub.memberRoles.put(memberId, role.key);
      this.saveData();
      return true;
   }

   // ------------------------------------------------------------------ Clan-Lifecycle-Hooks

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
            sub.memberRoles.remove(playerId);
            changed = true;
         }
         if (playerId.equals(sub.ownerId)) {
            if (!sub.members.isEmpty()) {
               UUID nextOwner = sub.members.iterator().next();
               sub.members.remove(nextOwner);
               sub.memberRoles.remove(nextOwner);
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
      Set<String> defMemberPerms = this.defaultMemberPermissions();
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
            data.pvpMember = s.getBoolean("settings.pvp-member", this.defaultPvpMember());
            data.explosion = s.getBoolean("settings.explosion", this.defaultExplosion());

            ConfigurationSection rolesSec = s.getConfigurationSection("roles");
            if (rolesSec != null) {
               for (String rKey : rolesSec.getKeys(false)) {
                  ConfigurationSection rs = rolesSec.getConfigurationSection(rKey);
                  if (rs == null) {
                     continue;
                  }
                  String normRKey = normalizeKey(rKey);
                  String rName = rs.getString("name", rKey);
                  int weight = rs.getInt("weight", MEMBER_WEIGHT);
                  boolean system = rs.getBoolean("system", ROLE_OWNER.equals(normRKey) || ROLE_MEMBER.equals(normRKey));
                  Set<String> perms = new LinkedHashSet<>();
                  for (String p : rs.getStringList("permissions")) {
                     String low = p == null ? "" : p.trim().toLowerCase(Locale.ROOT);
                     if (SUBGROUP_PERMISSIONS.contains(low)) {
                        perms.add(low);
                     }
                  }
                  data.roles.put(normRKey, new SubgroupRole(normRKey, rName, weight, perms, system));
               }
            }
            data.ensureSystemRoles(defMemberPerms);

            for (String mStr : s.getStringList("members")) {
               try {
                  UUID mId = UUID.fromString(mStr.trim());
                  if (!mId.equals(ownerId)) {
                     data.members.add(mId);
                  }
               } catch (IllegalArgumentException ignored) {
               }
            }
            ConfigurationSection mrSec = s.getConfigurationSection("member-roles");
            if (mrSec != null) {
               for (String uuidStr : mrSec.getKeys(false)) {
                  try {
                     UUID mId = UUID.fromString(uuidStr.trim());
                     String assigned = normalizeKey(mrSec.getString(uuidStr, ROLE_MEMBER));
                     if (data.members.contains(mId) && data.roles.containsKey(assigned) && !ROLE_OWNER.equals(assigned)) {
                        data.memberRoles.put(mId, assigned);
                     }
                  } catch (IllegalArgumentException ignored) {
                  }
               }
            }
            for (UUID mId : data.members) {
               data.memberRoles.putIfAbsent(mId, ROLE_MEMBER);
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
            yaml.set(base + ".settings.pvp-member", sub.pvpMember);
            yaml.set(base + ".settings.explosion", sub.explosion);
            List<String> memberStrings = new ArrayList<>();
            for (UUID mId : sub.members) {
               memberStrings.add(mId.toString());
            }
            yaml.set(base + ".members", memberStrings);
            for (Map.Entry<UUID, String> mr : sub.memberRoles.entrySet()) {
               if (sub.members.contains(mr.getKey())) {
                  yaml.set(base + ".member-roles." + mr.getKey(), mr.getValue());
               }
            }
            for (SubgroupRole role : sub.roles.values()) {
               String rBase = base + ".roles." + role.key;
               yaml.set(rBase + ".name", role.name);
               yaml.set(rBase + ".weight", role.weight);
               yaml.set(rBase + ".system", role.system);
               yaml.set(rBase + ".permissions", new ArrayList<>(role.permissions));
            }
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

   static final class SubgroupRole {
      final String key;
      final String name;
      int weight;
      final Set<String> permissions;
      final boolean system;

      SubgroupRole(String key, String name, int weight, Collection<String> permissions, boolean system) {
         this.key = key;
         this.name = name;
         this.weight = weight;
         this.permissions = new LinkedHashSet<>(permissions == null ? List.of() : permissions);
         this.system = system;
      }
   }

   static final class SubgroupData {
      final String key;
      final String name;
      UUID ownerId;
      final long createdAt;
      boolean pvpMember = false;
      boolean explosion = false;
      final Set<UUID> members = new LinkedHashSet<>();
      final Map<UUID, String> memberRoles = new LinkedHashMap<>();
      final Map<String, SubgroupRole> roles = new LinkedHashMap<>();

      SubgroupData(String key, String name, UUID ownerId, long createdAt) {
         this.key = key;
         this.name = name;
         this.ownerId = ownerId;
         this.createdAt = createdAt;
      }

      void ensureSystemRoles(Set<String> defaultMemberPerms) {
         this.roles.computeIfAbsent(ROLE_OWNER, k -> new SubgroupRole(ROLE_OWNER, "Besitzer", OWNER_WEIGHT, SUBGROUP_PERMISSIONS, true));
         this.roles.computeIfAbsent(ROLE_MEMBER, k -> new SubgroupRole(ROLE_MEMBER, "Mitglied", MEMBER_WEIGHT, defaultMemberPerms, true));
      }

      List<SubgroupRole> sortedRoles() {
         List<SubgroupRole> list = new ArrayList<>(this.roles.values());
         list.sort(Comparator.comparingInt((SubgroupRole r) -> r.weight).reversed().thenComparing(r -> r.name, String.CASE_INSENSITIVE_ORDER));
         return list;
      }

      int customRoleCount() {
         int count = 0;
         for (SubgroupRole role : this.roles.values()) {
            if (!role.system) {
               count++;
            }
         }
         return count;
      }

      SubgroupRole roleOf(UUID playerId) {
         if (playerId == null) {
            return null;
         }
         if (playerId.equals(this.ownerId)) {
            return this.roles.get(ROLE_OWNER);
         }
         String rKey = this.memberRoles.getOrDefault(playerId, ROLE_MEMBER);
         SubgroupRole role = this.roles.get(rKey);
         return role != null ? role : this.roles.get(ROLE_MEMBER);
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
