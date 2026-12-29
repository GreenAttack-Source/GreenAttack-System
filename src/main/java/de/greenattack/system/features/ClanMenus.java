package de.greenattack.system.features;

import de.greenattack.system.features.ClanModel.ClanData;
import de.greenattack.system.features.ClanModel.HomeData;
import de.greenattack.system.features.ClanModel.JoinMode;
import de.greenattack.system.features.ClanModel.MemberData;
import de.greenattack.system.features.ClanModel.RoleData;
import de.greenattack.system.features.ClanModel.Snapshot;
import de.greenattack.system.features.ClanTopRanking.RankedClan;
import de.greenattack.system.features.ClanTopRanking.TopSortMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

/** Clan-Menü (Inventar-Oberfläche). Alle Aktionen laufen über dieselben Methoden wie die Befehle. */
public final class ClanMenus {
   private static final String[][] COLOR_ITEMS = {
      {"black", "BLACK_WOOL"}, {"dark_blue", "BLUE_WOOL"}, {"dark_green", "GREEN_WOOL"}, {"dark_aqua", "CYAN_WOOL"},
      {"dark_red", "RED_TERRACOTTA"}, {"dark_purple", "PURPLE_WOOL"}, {"gold", "ORANGE_WOOL"}, {"gray", "LIGHT_GRAY_WOOL"},
      {"dark_gray", "GRAY_WOOL"}, {"blue", "LIGHT_BLUE_WOOL"}, {"green", "LIME_WOOL"}, {"aqua", "CYAN_STAINED_GLASS"},
      {"red", "RED_WOOL"}, {"pink", "PINK_WOOL"}, {"yellow", "YELLOW_WOOL"}, {"white", "WHITE_WOOL"}};

   interface MenuAction {
      void run(Player player, boolean rightClick);
   }

   static final class MenuHolder implements InventoryHolder {
      final Map<Integer, MenuAction> actions = new HashMap<>();
      private Inventory inventory;

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private final ClanFeature feature;

   ClanMenus(ClanFeature feature) {
      this.feature = feature;
   }

   // ------------------------------------------------------------------ Bausteine

   private ItemStack item(String material, String name, List<String> lore) {
      Material type = Material.matchMaterial(material);
      ItemStack stack = new ItemStack(type == null ? Material.PAPER : type);
      ItemMeta meta = stack.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(this.feature.colorize(name));
         List<String> colored = new ArrayList<>();
         for (String line : lore) {
            colored.add(this.feature.colorize(line));
         }
         meta.setLore(colored);
         stack.setItemMeta(meta);
      }
      return stack;
   }

   private ItemStack withGlint(ItemStack stack) {
      if (stack == null) {
         return null;
      }
      ItemMeta meta = stack.getItemMeta();
      if (meta != null) {
         meta.setEnchantmentGlintOverride(true);
         stack.setItemMeta(meta);
      }
      return stack;
   }

   private void playUiSound(Player player, String soundKey, float pitch) {
      try {
         player.playSound(player.getLocation(), soundKey, 0.7F, pitch);
      } catch (Throwable ignored) {
      }
   }

   private MenuHolder open(Player player, int size, String title) {
      MenuHolder holder = new MenuHolder();
      Inventory inventory = Bukkit.createInventory(holder, size, this.feature.colorize(title));
      holder.inventory = inventory;
      ItemStack filler = this.item("GRAY_STAINED_GLASS_PANE", " ", List.of());
      for (int slot = 0; slot < size; slot++) {
         inventory.setItem(slot, filler);
      }
      return holder;
   }

   private void put(MenuHolder holder, int slot, ItemStack stack, MenuAction action) {
      holder.inventory.setItem(slot, stack);
      if (action != null) {
         holder.actions.put(slot, action);
      } else {
         holder.actions.remove(slot);
      }
   }

   private void show(Player player, MenuHolder holder) {
      player.openInventory(holder.inventory);
   }

   private void back(MenuHolder holder, int slot, Runnable target) {
      this.put(holder, slot, this.item("ARROW", "&7Zurück", List.of()), (player, right) -> target.run());
   }

   private static List<String> lines(String... text) {
      return new ArrayList<>(List.of(text));
   }

   private MemberData me(Player player) {
      return this.feature.snapshot().members.get(player.getUniqueId());
   }

   private void denied(Player player) {
      this.feature.tell(player, "messages.no-rights", "&cDazu hast du im Clan keine Rechte.");
   }

   // ------------------------------------------------------------------ Hauptmenü

   void openMain(Player player) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      if (clan == null) {
         this.openNoClan(player);
         return;
      }

      MenuHolder holder = this.open(player, 36, "&8Clan: &e" + clan.name);
      int count = current.membersOf(me.clanKey).size();
      this.put(holder, 4, this.item("BOOK", "&e" + clan.name, lines(
         "&7Tag: " + this.feature.formatTag(clan),
         "&7Mitglieder: &f" + count,
         "&7Beitritt: &f" + this.feature.joinModeLabel(clan.joinMode),
         "&7Deine Rolle: &f" + current.role(me.clanKey, me.roleKey).name)), null);

      this.put(holder, 10, this.playerHead(player.getUniqueId(), player.getName(), "&aMitglieder", lines("&7Mitglieder ansehen und verwalten.", this.hint(current.can(me, "members_view")))),
         (p, right) -> this.guarded(p, "members_view", () -> this.openMembers(p)));
      this.put(holder, 11, this.item("NAME_TAG", "&aRollen", lines("&7Rollen, Gewichte und Rechte.", this.hint(current.can(me, "roles_view")))),
         (p, right) -> this.guarded(p, "roles_view", () -> this.openRoles(p)));
      this.put(holder, 12, this.item("RED_BED", "&aClan-Homes", lines("&7Homes: &f" + current.homesOf(me.clanKey).size() + "&7/&f" + this.feature.maxHomes(), this.hint(current.can(me, "home_use")))),
         (p, right) -> this.guarded(p, "home_use", () -> this.openHomes(p)));
      this.put(holder, 13, this.item("PINK_DYE", "&aTag-Farbe", lines("&7Farbe deines Clan-Tags ändern.", "&7Kosten: je nach Clan-Konfiguration.", this.hint(current.can(me, "color")))),
         (p, right) -> this.guarded(p, "color", () -> this.openColors(p)));
      this.put(holder, 14, this.item("COMPARATOR", "&aEinstellungen", lines(
            "&7Beitritt: &f" + this.feature.joinModeLabel(clan.joinMode),
            "&7PvP Member & Explosionen.",
            this.hint(current.can(me, "settings") || current.can(me, "chunks")))),
         (p, right) -> this.openSettings(p));
      this.put(holder, 15, this.item("ANVIL", "&aName und Tag ändern", lines("&7Linksklick: &fClan-Name", "&7Rechtsklick: &fClan-Tag &7(kostenlos)", this.hint(current.can(me, "rename") || current.can(me, "tag")))),
         (p, right) -> {
            if (right) {
               this.guarded(p, "tag", () -> this.feature.startPrompt(p, "tag", "", "messages.prompt-tag", "&aSchreibe den neuen Clan-Tag in den Chat."));
            } else {
               this.guarded(p, "rename", () -> this.feature.startPrompt(p, "rename", "", "messages.prompt-rename", "&aSchreibe den neuen Clan-Namen in den Chat."));
            }
         });
      this.put(holder, 16, this.item("WRITABLE_BOOK", "&aClan-Chat", lines("&7Schreibe im normalen Chat:", "&f@clan <Nachricht>")),
         (p, right) -> {
            p.closeInventory();
            this.feature.tell(p, "messages.chat-usage", "&7Verwendung: &f@clan <Nachricht>");
         });
      int chunkCount = this.feature.countClanChunks(me.clanKey);
      int maxChunks = this.feature.maxChunks();
      this.put(holder, 19, this.item("GRASS_BLOCK", "&aChunks", lines(
            "&7Clan-Chunks: &f" + chunkCount + "&7/&f" + (maxChunks <= 0 ? "∞" : maxChunks),
            "&7Linksklick: &fChunk hier sichern",
            "&7Rechtsklick: &fChunk hier freigeben",
            this.hint(current.can(me, "chunks")))),
         (p, right) -> this.guarded(p, "chunks", () -> {
            p.closeInventory();
            p.performCommand(right ? "clan chunk unclaim" : "clan chunk claim");
         }));
      this.put(holder, 20, this.item("CHEST", "&6Clan-Tresor", lines(
            "&7Seiten: &f" + this.feature.tresorPages(),
            "&7Gemeinsames Item-Lager deines Clans.",
            "&aKlick zum Öffnen &7(oder &f/clan tresor&7)")),
         (p, right) -> {
            p.closeInventory();
            this.feature.openTresor(p, 1);
         });
      if (this.feature.isClanKontoAvailable()) {
         this.put(holder, 21, this.item("GOLD_INGOT", "&6&lKonto", lines(
               "&7Clan-Guthaben: &e&l" + this.feature.clanKontoBalanceLabel(me.clanKey),
               "&7Gemeinsame Bank-Kasse deines Clans.",
               "&7Einzahlen, Auszahlen & Verlauf.",
               "&aKlick zum Öffnen &7(oder &f/clan konto&7)")),
            (p, right) -> this.feature.openClanKonto(p));
      }
      if (this.feature.isSubgroupsEnabled()) {
         ClanSubgroupManager sm = this.feature.subgroups();
         int subCount = sm.listSubgroups(me.clanKey).size();
         int maxSub = sm.maxSubgroupsPerClan();
         this.put(holder, 22, this.item(sm.defaultIconName(), "&b&lUntergruppen", lines(
               "&7Untergruppen: &f" + subCount + "&7/&f" + (maxSub <= 0 ? "∞" : maxSub),
               "&7Eigene Gruppen mit Besitzer, Mitgliedern",
               "&7& eigenen Untergruppen-Chunks.",
               "&aKlick zum Öffnen &7(oder &f/clan untergruppe&7)")),
            (p, right) -> this.openSubgroups(p));
      }
      if (this.feature.isUpgradesEnabled()) {
         double nextCost = this.feature.nextUpgradeCost(clan.upgradeLevel);
         this.put(holder, 23, this.withGlint(this.item("EXPERIENCE_BOTTLE", "&d&lUpgrades", lines(
               "&7Aktuelle Stufe: &d&lLevel " + clan.upgradeLevel + " &8(" + clan.upgradeLevel + " Upgrades)",
               "&7Nächstes Upgrade (#" + (clan.upgradeLevel + 1) + "): &e&l" + (nextCost < 0.0 ? "MAX" : this.feature.formatMoney(nextCost)),
               "&7Kaufbar mit &aEigenem Geld &7oder &6Clan-Konto&7.",
               "&aKlick zum Öffnen &7(oder &f/clan upgrades&7)"))),
            (p, right) -> {
               this.playUiSound(p, "minecraft:ui.button.click", 1.2F);
               this.openUpgrades(p);
            });
      }
      List<RankedClan> topPreview = this.feature.rankedClans(TopSortMode.UPGRADES);
      int ownRank = 0;
      for (RankedClan rc : topPreview) {
         if (rc.clanKey().equals(me.clanKey)) {
            ownRank = rc.rank();
            break;
         }
      }
      this.put(holder, 24, this.withGlint(this.item("NETHER_STAR", "&6&l✦ Top Clans", lines(
            "&7Podium & Rangliste aller Clans.",
            ownRank > 0 ? "&7Dein Platz: &e#" + ownRank + " &8von &f" + topPreview.size() + " &8(&dLevel " + clan.upgradeLevel + "&8)"
               : "&7Clans gesamt: &f" + topPreview.size(),
            "&7Sortierbar nach Upgrades, Konto, Mitgliedern & Chunks.",
            "&aKlick zum Öffnen &7(oder &f/clan top&7)"))),
         (p, right) -> {
            this.playUiSound(p, "minecraft:ui.button.click", 1.2F);
            this.openTop(p, TopSortMode.UPGRADES, 1);
         });
      if (ClanModel.OWNER.equals(me.roleKey)) {
         this.put(holder, 27, this.item("TNT", "&cClan löschen", lines("&7Klick: &f/clan delete", "&7Die Löschung muss bestätigt werden.")), (p, right) -> {
            p.closeInventory();
            p.performCommand("clan delete");
         });
      } else {
         this.put(holder, 27, this.item("OAK_DOOR", "&cClan verlassen", lines("&7Klick: &f/clan leave")), (p, right) -> {
            p.closeInventory();
            p.performCommand("clan leave");
         });
      }
      this.put(holder, 31, this.item("BARRIER", "&cSchließen", lines()), (p, right) -> p.closeInventory());
      this.show(player, holder);
   }

   private final Map<UUID, com.destroystokyo.paper.profile.PlayerProfile> profileCache = new java.util.concurrent.ConcurrentHashMap<>();

   private ItemStack playerHead(UUID uuid, String playerName, String displayName, List<String> lore) {
      ItemStack item = this.item("PLAYER_HEAD", displayName, lore);
      ItemMeta meta = item.getItemMeta();
      if (meta instanceof SkullMeta skull && uuid != null) {
         Player online = Bukkit.getPlayer(uuid);
         if (online != null) {
            skull.setPlayerProfile(online.getPlayerProfile());
            this.profileCache.put(uuid, online.getPlayerProfile());
         } else {
            com.destroystokyo.paper.profile.PlayerProfile cached = this.profileCache.get(uuid);
            if (cached != null) {
               skull.setPlayerProfile(cached);
            } else {
               com.destroystokyo.paper.profile.PlayerProfile profile = Bukkit.createProfile(uuid, playerName);
               skull.setPlayerProfile(profile);
               profile.update().thenAccept(updated -> {
                  if (updated != null && updated.hasTextures()) {
                     this.profileCache.put(uuid, updated);
                  }
               });
            }
         }
         item.setItemMeta(skull);
      }
      return item;
   }

   private String hint(boolean allowed) {
      return allowed ? "&aKlick zum Öffnen" : "&cKein Recht im Clan";
   }

   private void guarded(Player player, String permission, Runnable action) {
      MemberData me = this.me(player);
      if (me == null || !this.feature.snapshot().can(me, permission)) {
         this.denied(player);
         return;
      }
      action.run();
   }

   private void openNoClan(Player player) {
      Snapshot current = this.feature.snapshot();
      MenuHolder holder = this.open(player, 27, "&8Clan");
      this.put(holder, 10, this.item("NETHER_STAR", "&aClan gründen", lines("&7Befehl: &f/clan create <Name> <Tag>",
         "&7Kosten: &e" + this.feature.creationCostLabel())), null);
      int open = 0;
      for (ClanData clan : current.clans.values()) {
         if (clan.joinMode == JoinMode.OPEN) {
            open++;
         }
      }
      this.put(holder, 12, this.item("BOOK", "&aOffene Clans", lines("&7Clans, denen du direkt beitreten kannst.", "&7Offen: &f" + open)), (p, right) -> this.openJoinable(p));
      this.put(holder, 14, this.withGlint(this.item("GOLD_INGOT", "&6&l✦ Top Clans", lines(
            "&7Podium & Rangliste aller Clans.",
            "&7Clans gesamt: &f" + current.clans.size(),
            "&aKlick zum Öffnen &7(oder &f/clan top&7)"))),
         (p, right) -> {
            this.playUiSound(p, "minecraft:ui.button.click", 1.2F);
            this.openTop(p, TopSortMode.UPGRADES, 1);
         });
      if (this.feature.hasInvite(player.getUniqueId())) {
         this.put(holder, 16, this.item("LIME_DYE", "&aEinladung annehmen", lines("&7Klick: &f/clan accept")), (p, right) -> {
            p.closeInventory();
            p.performCommand("clan accept");
         });
      }
      this.put(holder, 22, this.item("BARRIER", "&cSchließen", lines()), (p, right) -> p.closeInventory());
      this.show(player, holder);
   }

   void openJoinable(Player player) {
      Snapshot current = this.feature.snapshot();
      MenuHolder holder = this.open(player, 54, "&8Offene Clans");
      List<ClanData> open = new ArrayList<>();
      for (ClanData clan : current.clans.values()) {
         if (clan.joinMode == JoinMode.OPEN) {
            open.add(clan);
         }
      }
      open.sort(Comparator.<ClanData>comparingInt(clan -> -current.membersOf(clan.key).size()).thenComparing(clan -> clan.key));
      for (int index = 0; index < open.size() && index < 45; index++) {
         ClanData clan = open.get(index);
         this.put(holder, index, this.item("PAPER", "&e" + clan.name, lines("&7Tag: " + this.feature.formatTag(clan), "&7Mitglieder: &f" + current.membersOf(clan.key).size(), "&aKlick zum Beitreten")),
            (p, right) -> {
               p.closeInventory();
               this.feature.joinClan(p, clan.key, clan.name, true);
            });
      }
      this.back(holder, 49, () -> this.openMain(player));
      this.show(player, holder);
   }

   // ------------------------------------------------------------------ Mitglieder

   void openMembers(Player player) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null || !current.can(me, "members_view")) {
         this.denied(player);
         return;
      }
      MenuHolder holder = this.open(player, 54, "&8Mitglieder");
      List<MemberData> members = new ArrayList<>(current.membersOf(me.clanKey));
      members.sort(Comparator.<MemberData>comparingInt(member -> -current.weight(member)).thenComparing(member -> member.name.toLowerCase(Locale.ROOT)));
      boolean manage = current.can(me, "kick") || current.can(me, "role_assign");
      for (int index = 0; index < members.size() && index < 45; index++) {
         MemberData member = members.get(index);
         boolean online = this.feature.isMemberOnlineAnywhere(member.uuid);
         boolean lower = current.weight(member) < current.weight(me);
         List<String> lore = lines("&7Rolle: &f" + current.role(member.clanKey, member.roleKey).name, this.feature.memberOnlineStatusLabel(member.uuid));
         if (manage && lower) {
            lore.add("&aKlick zum Verwalten");
         }
         this.put(holder, index, this.playerHead(member.uuid, member.name, (online ? "&a" : "&7") + member.name, lore), (manage && lower) ? (p, right) -> this.openMemberActions(p, member.name) : null);
      }
      this.back(holder, 49, () -> this.openMain(player));
      this.show(player, holder);
   }

   void openMemberActions(Player player, String targetName) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      MemberData target = null;
      for (MemberData member : current.membersOf(me.clanKey)) {
         if (member.name.equalsIgnoreCase(targetName)) {
            target = member;
         }
      }
      if (target == null) {
         this.openMembers(player);
         return;
      }

      final MemberData chosen = target;
      MenuHolder holder = this.open(player, 36, "&8Mitglied: &e" + chosen.name);
      this.put(holder, 4, this.playerHead(chosen.uuid, chosen.name, "&e" + chosen.name, lines("&7Rolle: &f" + current.role(chosen.clanKey, chosen.roleKey).name)), null);
      int weight = current.weight(me);
      if (current.can(me, "role_assign")) {
         int slot = 9;
         for (RoleData role : current.rolesOf(me.clanKey)) {
            if (ClanModel.OWNER.equals(role.key) || role.weight >= weight || slot > 26) {
               continue;
            }
            boolean active = role.key.equals(chosen.roleKey);
            this.put(holder, slot++, this.item("NAME_TAG", (active ? "&a" : "&f") + role.name, lines("&7Gewicht: &f" + role.weight, active ? "&aAktuelle Rolle" : "&7Klick: Rolle vergeben")),
               (p, right) -> this.feature.setRole(p, chosen.name, role.name, () -> this.openMemberActions(p, chosen.name)));
         }
      }
      if (current.can(me, "kick")) {
         this.put(holder, 31, this.item("TNT", "&cAus dem Clan werfen", lines("&7Klick: &f" + chosen.name + " &7rauswerfen")),
            (p, right) -> this.feature.kick(p, chosen.name, () -> this.openMembers(p)));
      }
      this.back(holder, 35, () -> this.openMembers(player));
      this.show(player, holder);
   }

   // ------------------------------------------------------------------ Rollen

   void openRoles(Player player) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null || !current.can(me, "roles_view")) {
         this.denied(player);
         return;
      }
      MenuHolder holder = this.open(player, 54, "&8Rollen");
      int weight = current.weight(me);
      boolean edit = current.can(me, "roles_edit");
      List<RoleData> roles = current.rolesOf(me.clanKey);
      for (int index = 0; index < roles.size() && index < 45; index++) {
         RoleData role = roles.get(index);
         boolean editable = edit && !ClanModel.OWNER.equals(role.key) && role.weight < weight;
         List<String> lore = lines("&7Gewicht: &f" + role.weight, role.system ? "&8Standardrolle (nicht löschbar)" : "&8Eigene Rolle");
         lore.add("&7Rechte:");
         if (ClanModel.OWNER.equals(role.key)) {
            lore.add("&f- alle Rechte");
         } else if (role.permissions.isEmpty()) {
            lore.add("&f- keine");
         } else {
            for (String permission : ClanModel.PERMISSIONS) {
               if (role.permissions.contains(permission)) {
                  lore.add("&f- " + ClanModel.permissionLabel(permission));
               }
            }
         }
         if (editable) {
            lore.add("&aKlick zum Bearbeiten");
         }
         this.put(holder, index, this.item("NAME_TAG", "&e" + role.name, lore), editable ? (p, right) -> this.openRoleEditor(p, role.key) : null);
      }
      if (edit) {
         this.put(holder, 45, this.item("EMERALD", "&aRolle erstellen", lines("&7Klick, dann im Chat: &fName Gewicht", "&7Beispiel: &fsupporter 50", "&7Gewicht muss unter deiner Rolle liegen.")),
            (p, right) -> this.feature.startPrompt(p, "role-create", "", "messages.prompt-role", "&aSchreibe &fName Gewicht &ain den Chat, zum Beispiel &fsupporter 50&a."));
      }
      this.back(holder, 49, () -> this.openMain(player));
      this.show(player, holder);
   }

   void openRoleEditor(Player player, String roleKey) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null || !current.can(me, "roles_edit")) {
         this.denied(player);
         return;
      }
      final RoleData role = current.roleByName(me.clanKey, roleKey);
      if (role == null || ClanModel.OWNER.equals(role.key)) {
         this.openRoles(player);
         return;
      }

      MenuHolder holder = this.open(player, 54, "&8Rolle: &e" + role.name);
      int slot = 10;
      for (String permission : ClanModel.PERMISSIONS) {
         if (slot == 17) {
            slot = 19;
         } else if (slot == 26) {
            slot = 28;
         }
         boolean on = role.permissions.contains(permission);
         final String key = permission;
         this.put(holder, slot++, this.item(on ? "LIME_DYE" : "GRAY_DYE", (on ? "&a" : "&7") + ClanModel.permissionLabel(permission),
            lines(on ? "&aAktiv" : "&cAus", "&7Klick zum Umschalten")),
            (p, right) -> this.feature.rolePerm(p, role.name, key, null, () -> this.openRoleEditor(p, role.key)));
      }
      this.put(holder, 40, this.item("PAPER", "&eGewicht: &f" + role.weight, lines(role.system ? "&8Standardrolle: Gewicht fest" : "&7Mit den Pfeilen ändern.")), null);
      if (!role.system) {
         int[][] steps = {{37, -10}, {38, -1}, {42, 1}, {43, 10}};
         for (int[] step : steps) {
            final int delta = step[1];
            this.put(holder, step[0], this.item(delta < 0 ? "RED_DYE" : "LIME_DYE", (delta < 0 ? "&c" : "&a") + (delta > 0 ? "+" : "") + delta, lines()),
               (p, right) -> this.feature.roleWeight(p, role.name, role.weight + delta, () -> this.openRoleEditor(p, role.key)));
         }
         this.put(holder, 53, this.item("TNT", "&cRolle löschen", lines("&7Rechtsklick zum Löschen.", "&7Mitglieder werden wieder Member.")), (p, right) -> {
            if (right) {
               this.feature.roleDelete(p, role.name, () -> this.openRoles(p));
            }
         });
      }
      this.back(holder, 45, () -> this.openRoles(player));
      this.show(player, holder);
   }

   // ------------------------------------------------------------------ Homes

   void openHomes(Player player) {
      this.feature.refreshHomesBefore(player, () -> this.renderHomes(player));
   }

   private void renderHomes(Player player) {
      if (!player.isOnline()) {
         return;
      }
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null || !current.can(me, "home_use")) {
         this.denied(player);
         return;
      }
      MenuHolder holder = this.open(player, 36, "&8Clan-Homes");
      boolean manage = current.can(me, "home_set");
      List<HomeData> homes = current.homesOf(me.clanKey);
      for (int index = 0; index < homes.size() && index < 27; index++) {
         HomeData home = homes.get(index);
         List<String> lore = lines("&7Server: &f" + (home.serverId.isEmpty() ? "lokal" : home.serverId), "&7Welt: &f" + home.world, "&aLinksklick: teleportieren");
         if (manage) {
            lore.add("&cRechtsklick: löschen");
         }
         this.put(holder, index, this.item("RED_BED", "&e" + home.name, lore), (p, right) -> {
            if (right) {
               if (manage) {
                  this.feature.deleteHome(p, home.name, () -> this.openHomes(p));
               }
            } else {
               p.closeInventory();
               this.feature.teleportHome(p, home.name);
            }
         });
      }
      if (manage) {
         this.put(holder, 31, this.item("EMERALD", "&aHome hier setzen", lines("&7Klick, dann den Namen in den Chat schreiben.", "&7Homes: &f" + homes.size() + "&7/&f" + this.feature.maxHomes())),
            (p, right) -> this.feature.startPrompt(p, "home-set", "", "messages.prompt-home", "&aSchreibe den Namen für das Clan-Home in den Chat."));
      }
      this.back(holder, 35, () -> this.openMain(player));
      this.show(player, holder);
   }

   // ------------------------------------------------------------------ Farbe

   void openColors(Player player) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null || !current.can(me, "color")) {
         this.denied(player);
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      if (clan == null) {
         this.openNoClan(player);
         return;
      }
      MenuHolder holder = this.open(player, 36, "&8Tag-Farbe");
      int slot = 10;
      for (String[] entry : COLOR_ITEMS) {
         if (slot == 17) {
            slot = 19;
         }
         final String stored = ClanFeature.parseColor(entry[0]);
         boolean active = clan != null && clan.color.equalsIgnoreCase(stored);
         String shown = ClanFeature.legacyColor(stored).replace('§', '&') + entry[0];
         this.put(holder, slot++, this.item(entry[1], shown, lines(active ? "&aAktuelle Farbe" : "&7Kosten: &b" + this.feature.colorCostLabel(stored), "&7Vorschau: " + this.feature.formatTag(new ClanData(clan.key, clan.name, clan.tag, stored, clan.tagStyle, clan.createdAt, clan.joinMode)))),
            (p, right) -> this.feature.buyColor(p, stored, () -> this.openColors(p)));
      }
      this.put(holder, 31, this.item("NAME_TAG", "&bEigene Hex-Farbe / Verlauf", lines("&7Klick, dann im Chat: &f#RRGGBB", "&7Farbverlauf: &f#ff0000:#0000ff", "&7Kosten: &b" + this.feature.colorCostLabel("#ffffff"))),
         (p, right) -> this.feature.startPrompt(p, "hex", "", "messages.prompt-hex", "&aSchreibe &f#RRGGBB &aoder einen Verlauf wie &f#ff0000:#0000ff &ain den Chat."));
      this.back(holder, 35, () -> this.openMain(player));
      this.show(player, holder);
   }

   // ------------------------------------------------------------------ Einstellungen

   void openSettings(Player player) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      this.openUnifiedSettings(player, me.clanKey, true, false);
   }

   void openChunkSettings(Player player, String clanKey, boolean showBackToMain, boolean adminBypass) {
      this.openUnifiedSettings(player, clanKey, showBackToMain, adminBypass);
   }

   private void openUnifiedSettings(Player player, String clanKey, boolean showBackToMain, boolean adminBypass) {
      Snapshot current = this.feature.snapshot();
      ClanData clan = clanKey == null ? null : current.clans.get(clanKey);
      if (clan == null) {
         if (showBackToMain) {
            this.openNoClan(player);
         } else {
            player.closeInventory();
         }
         return;
      }
      MemberData me = current.members.get(player.getUniqueId());
      boolean canEditJoinMode = adminBypass || (me != null && me.clanKey.equals(clan.key) && current.can(me, "settings"));
      boolean canEditChunkSettings = adminBypass || (me != null && me.clanKey.equals(clan.key)
         && (current.can(me, "settings") || current.can(me, "chunks")));

      MenuHolder holder = this.open(player, 45, adminBypass ? "&8Clan-Einstellungen: &e" + clan.name : "&8Einstellungen");

      Object[][] modes = {
         {JoinMode.CLOSED, "BARRIER", "&cGeschlossen", "&7Niemand kann beitreten, auch nicht per Einladung."},
         {JoinMode.OPEN, "OAK_DOOR", "&aOffen", "&7Jeder kann mit &f/clan join <Clan> &7beitreten."},
         {JoinMode.INVITE, "PAPER", "&eNur mit Einladung", "&7Beitritt nur mit &f/clan invite&7."}};
      int[] modeSlots = {11, 13, 15};
      for (int index = 0; index < modes.length; index++) {
         final JoinMode mode = (JoinMode) modes[index][0];
         boolean active = clan.joinMode == mode;
         this.put(holder, modeSlots[index], this.item((String) modes[index][1], (String) modes[index][2],
            lines((String) modes[index][3], active ? "&a✔ Aktuell aktiv" : (canEditJoinMode ? "&7Klick zum Aktivieren" : "&cKein Recht im Clan"))),
            (p, right) -> {
               if (!canEditJoinMode) {
                  this.denied(p);
                  return;
               }
               if (adminBypass) {
                  this.feature.setJoinModeAdmin(p, clan.key, mode, () -> this.openUnifiedSettings(p, clan.key, showBackToMain, true));
               } else {
                  this.feature.setJoinMode(p, mode, () -> this.openUnifiedSettings(p, clan.key, showBackToMain, false));
               }
            });
      }

      String[][] defs = {
         {"pvp_member", "PvP Member", "Clan-Mitglieder untereinander PvP (überall).", "Nur möglich, wenn beide /pvp AN haben."},
         {"explosion", "Explosion", "Explosionen (TNT, Creeper, etc.) in Clan-Chunks.", ""}
      };
      int[] bookSlots = {21, 23};
      int[] dyeSlots = {30, 32};

      for (int i = 0; i < defs.length; i++) {
         final String key = defs[i][0];
         final String title = defs[i][1];
         final String desc = defs[i][2];
         final String pvpHint = defs[i][3];
         boolean enabled = this.feature.isClanChunkSettingEnabled(clan.key, key);

         String stateLabel = enabled ? "&aAN (Erlaubt)" : "&cAUS (Geschützt)";
         List<String> bookLore = new ArrayList<>();
         bookLore.add("&7" + desc);
         if (!pvpHint.isEmpty()) {
            bookLore.add("&8" + pvpHint);
         }
         bookLore.add("&7Aktuell: " + stateLabel);
         this.put(holder, bookSlots[i], this.item("BOOK", "&e" + title, bookLore), null);

         String dyeMat = enabled ? "LIME_DYE" : "GRAY_DYE";
         String dyeTitle = enabled ? "&a" + title + ": AN (Erlaubt)" : "&c" + title + ": AUS (Geschützt)";
         List<String> dyeLore = new ArrayList<>();
         dyeLore.add("&7" + desc);
         if (!pvpHint.isEmpty()) {
            dyeLore.add("&8" + pvpHint);
         }
         dyeLore.add(canEditChunkSettings ? "&eKlick zum Umschalten" : "&cKein Recht im Clan");
         this.put(holder, dyeSlots[i], this.item(dyeMat, dyeTitle, dyeLore), (p, right) -> {
            if (!canEditChunkSettings) {
               this.denied(p);
               return;
            }
            this.feature.toggleClanChunkSetting(clan.key, key);
            this.openUnifiedSettings(p, clan.key, showBackToMain, adminBypass);
         });
      }

      if (showBackToMain) {
         this.back(holder, 40, () -> this.openMain(player));
      } else {
         this.put(holder, 40, this.item("BARRIER", "&cSchließen", lines()), (p, right) -> p.closeInventory());
      }
      this.show(player, holder);
   }

   // ------------------------------------------------------------------ Untergruppen

   private static final int[] SUBGROUP_SLOTS = {
      10, 11, 12, 13, 14, 15, 16,
      19, 20, 21, 22, 23, 24, 25,
      28, 29, 30, 31, 32, 33, 34
   };

   void openSubgroups(Player player) {
      this.openSubgroups(player, true);
   }

   private void openSubgroups(Player player, boolean triggerSync) {
      if (!this.feature.isSubgroupsEnabled()) {
         this.feature.tellSub(player, "disabled", "&cClan-Untergruppen sind derzeit deaktiviert.");
         return;
      }
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      if (clan == null) {
         this.openNoClan(player);
         return;
      }

      ClanSubgroupManager sm = this.feature.subgroups();
      List<ClanSubgroupManager.SubgroupData> list = sm.listSubgroups(me.clanKey);
      int maxSub = sm.maxSubgroupsPerClan();
      int maxChunks = sm.maxChunksPerSubgroup();
      boolean canManage = current.can(me, "subgroups");

      String clanTag = this.feature.formatTag(clan);
      MenuHolder holder = this.open(player, 45, "&8Untergruppen: &r" + clanTag);
      if (triggerSync) {
         sm.triggerAsyncSync(() -> {
            if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == holder) {
               this.openSubgroups(player, false);
            }
         });
      }
      this.put(holder, 4, this.item(sm.defaultIconName(), "&b&lUntergruppen &8(" + list.size() + "/" + (maxSub <= 0 ? "∞" : maxSub) + ")", lines(
         "&7Clan: &r" + clanTag + " &8(&e" + clan.name + "&8)",
         "&7Chunk-Limit pro Untergruppe: &f" + (maxChunks <= 0 ? "∞" : maxChunks),
         "&7Verwalten-Recht: " + (canManage ? "&aJa" : "&7Nur eigene Untergruppen"))), null);

      if (list.isEmpty()) {
         this.put(holder, 22, this.item("PAPER", "&7Noch keine Untergruppen", lines(
            canManage ? "&7Klicke unten auf &a+ Untergruppe erstellen&7."
               : "&7Rollen mit &e'Untergruppen verwalten' &7können welche anlegen.")), null);
      } else {
         for (int i = 0; i < list.size() && i < SUBGROUP_SLOTS.length; i++) {
            ClanSubgroupManager.SubgroupData sub = list.get(i);
            MemberData ownerMember = sub.ownerId == null ? null : current.members.get(sub.ownerId);
            String ownerName = ownerMember != null ? ownerMember.name : "&cKein Besitzer";
            int chunks = this.feature.countSubgroupChunks(me.clanKey, sub.key);
            boolean canEdit = ClanSubgroupManager.canEditSubgroup(player.getUniqueId(), canManage, sub);
            boolean isMember = player.getUniqueId().equals(sub.ownerId) || sub.members.contains(player.getUniqueId());
            List<String> lore = lines(
               "&7Besitzer: &e" + ownerName,
               "&7Mitglieder: &f" + sub.members.size() + " &8(+ Besitzer)",
               "&7Chunks: &f" + chunks + "&7/&f" + (maxChunks <= 0 ? "∞" : maxChunks),
               "&7Dein Status: " + (player.getUniqueId().equals(sub.ownerId) ? "&6Besitzer" : (isMember ? "&aMitglied" : (canManage ? "&bVerwalter" : "&7Kein Mitglied"))),
               "",
               canEdit ? "&a▸ Klick zum Bearbeiten" : "&7▸ Klick zum Ansehen");
            final String subKey = sub.key;
            this.put(holder, SUBGROUP_SLOTS[i], this.item(sm.defaultIconName(), "&b&l" + sub.name, lore),
               (p, right) -> this.openSubgroupDetail(p, subKey));
         }
      }

      if (canManage) {
         boolean limitReached = maxSub > 0 && list.size() >= maxSub;
         this.put(holder, 39, this.item(limitReached ? "GRAY_DYE" : "LIME_CONCRETE",
            limitReached ? "&7Limit erreicht" : "&a&l+ Untergruppe erstellen", lines(
               limitReached ? "&cMaximale Anzahl (&e" + maxSub + "&c) erreicht." : "&7Name per Chat eingeben und danach",
               limitReached ? "" : "&7einen Clan-Spieler als Besitzer wählen.")),
            limitReached ? null : (p, right) -> this.feature.startPrompt(p, "subgroup-create", "",
               "messages.prompt-subgroup-create",
               sm.message("prompt-create", "&aSchreibe den Namen der neuen Untergruppe in den Chat &7(" + sm.minNameLength() + "-" + sm.maxNameLength() + " Zeichen):")
                  .replace("%min%", Integer.toString(sm.minNameLength()))
                  .replace("%max%", Integer.toString(sm.maxNameLength()))));
      }

      this.back(holder, 40, () -> this.openMain(player));
      this.show(player, holder);
   }

   void openSubgroupDetail(Player player, String subgroupKey) {
      if (!this.feature.isSubgroupsEnabled()) {
         this.openMain(player);
         return;
      }
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      ClanSubgroupManager sm = this.feature.subgroups();
      ClanSubgroupManager.SubgroupData sub = sm.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null) {
         this.openSubgroups(player);
         return;
      }

      boolean canManage = current.can(me, "subgroups");
      boolean canOwnerEdit = ClanSubgroupManager.canEditSubgroup(player.getUniqueId(), canManage, sub);
      boolean canDelete = ClanSubgroupManager.canDeleteSubgroup(player.getUniqueId(), canManage, sub);
      boolean canMembersView = this.feature.hasSubgroupPerm(current, me, sub, "members_view") || this.feature.hasSubgroupPerm(current, me, sub, "members_manage");
      boolean canRolesView = this.feature.hasSubgroupPerm(current, me, sub, "roles_view") || this.feature.hasSubgroupPerm(current, me, sub, "roles_edit");
      boolean canChunks = this.feature.hasSubgroupPerm(current, me, sub, "chunks");
      boolean canSettings = this.feature.hasSubgroupPerm(current, me, sub, "settings");
      boolean canRename = this.feature.hasSubgroupPerm(current, me, sub, "rename");

      MemberData ownerMember = sub.ownerId == null ? null : current.members.get(sub.ownerId);
      String ownerName = ownerMember != null ? ownerMember.name : "Keiner";
      int chunks = this.feature.countSubgroupChunks(me.clanKey, sub.key);
      int maxChunks = sm.maxChunksPerSubgroup();
      int maxMem = sm.maxMembersPerSubgroup();
      boolean effPvp = this.feature.isEffectiveSubgroupSettingEnabled(me.clanKey, sub.key, "pvp_member");
      boolean effExpl = this.feature.isEffectiveSubgroupSettingEnabled(me.clanKey, sub.key, "explosion");
      final String subKey = sub.key;

      MenuHolder holder = this.open(player, 45, "&8Untergruppe: &b" + sub.name);
      this.put(holder, 4, this.item(sm.defaultIconName(), "&b&l" + sub.name, lines(
         "&7Besitzer: &e" + ownerName,
         "&7Weitere Mitglieder: &f" + sub.members.size() + "&7/&f" + (maxMem <= 0 ? "∞" : maxMem),
         "&7Rollen: &f" + sub.roles.size() + " &8│ &7Chunks: &f" + chunks + "&7/&f" + (maxChunks <= 0 ? "∞" : maxChunks),
         "&7PvP: " + (effPvp ? "&aAN" : "&cAUS") + " &8│ &7Explosionen: " + (effExpl ? "&aAN" : "&cAUS"))), null);

      // Slot 19: Besitzer ändern
      ItemStack ownerHead = sub.ownerId != null
         ? this.playerHead(sub.ownerId, ownerName, "&e&lBesitzer: &f" + ownerName, lines(
            "&7Der Besitzer hat alle Rechte",
            "&7in dieser Untergruppe.",
            "",
            canOwnerEdit ? "&e▸ Klick zum Besitzer wechseln" : "&cKein Recht"))
         : this.item("PLAYER_HEAD", "&e&lBesitzer festlegen", lines(
            "&cAktuell kein Besitzer zugewiesen.",
            "",
            canOwnerEdit ? "&e▸ Klick zum Zuweisen" : "&cKein Recht"));
      this.put(holder, 19, ownerHead, canOwnerEdit ? (p, right) -> this.openSubgroupOwnerPicker(p, null, subKey) : null);

      // Slot 20: Mitglieder verwalten
      this.put(holder, 20, this.item("BOOK", "&a&lMitglieder &8(" + sub.members.size() + ")", lines(
         "&7Mitglieder verwalten, Rollen",
         "&7zuweisen & Spieler entfernen.",
         "",
         canMembersView ? "&a▸ Klick zum Öffnen" : "&cKein Recht in der Untergruppe")),
         canMembersView ? (p, right) -> this.openSubgroupMembers(p, subKey) : null);

      // Slot 21: Untergruppen-Rollen
      this.put(holder, 21, this.item("NAME_TAG", "&d&lRollen &8(" + sub.roles.size() + ")", lines(
         "&7Eigene Rollen, Gewichte & Rechte",
         "&7für diese Untergruppe verwalten.",
         "",
         canRolesView ? "&d▸ Klick zum Öffnen" : "&cKein Recht in der Untergruppe")),
         canRolesView ? (p, right) -> this.openSubgroupRoles(p, subKey) : null);

      // Slot 22: Untergruppen-Chunks
      this.put(holder, 22, this.item("GRASS_BLOCK", "&b&lUntergruppen-Chunks", lines(
         "&7Gesichert: &f" + chunks + "&7/&f" + (maxChunks <= 0 ? "∞" : maxChunks),
         "&7Eigene Chunks für diese Untergruppe.",
         "",
         canChunks ? "&a▸ Linksklick: &fChunk hier sichern" : "&cKein Recht ('Untergruppen-Chunks')",
         canChunks ? "&c▸ Rechtsklick: &fChunk hier freigeben" : "")),
         canChunks ? (p, right) -> {
            if (right) {
               this.feature.unclaimSubgroupChunk(p, subKey);
            } else {
               this.feature.claimSubgroupChunk(p, subKey);
            }
            this.openSubgroupDetail(p, subKey);
         } : null);

      // Slot 23: Untergruppen-Einstellungen (PvP & Explosionen — abhängig vom Haupt-Clan!)
      this.put(holder, 23, this.item("COMPARATOR", "&6&lEinstellungen", lines(
         "&7PvP Member: " + (effPvp ? "&aAN" : "&cAUS"),
         "&7Explosionen: " + (effExpl ? "&aAN" : "&cAUS"),
         "&8(Achtet auf Haupt-Clan-Einstellungen)",
         "",
         canSettings ? "&6▸ Klick zum Bearbeiten" : "&7▸ Klick zum Ansehen")),
         (p, right) -> this.openSubgroupSettings(p, subKey));

      // Slot 24: Umbenennen
      this.put(holder, 24, this.item("ANVIL", "&e&lUmbenennen", lines(
         "&7Aktueller Name: &f" + sub.name,
         "",
         canRename ? "&e▸ Klick zum Umbenennen" : "&cKein Recht ('Untergruppe umbenennen')")),
         canRename ? (p, right) -> this.feature.startPrompt(p, "subgroup-rename", subKey,
            "messages.prompt-subgroup-rename",
            sm.message("prompt-rename", "&aSchreibe den neuen Namen für &e%name% &ain den Chat &7(%min%-%max% Zeichen):")
               .replace("%name%", sub.name)
               .replace("%min%", Integer.toString(sm.minNameLength()))
               .replace("%max%", Integer.toString(sm.maxNameLength()))) : null);

      // Slot 25: Löschen (nur Besitzer, 'subgroups'-Rolle & Clan-Owner)
      this.put(holder, 25, this.item(canDelete ? "TNT" : "GRAY_DYE", canDelete ? "&c&lUntergruppe löschen" : "&7Untergruppe löschen", lines(
         "&7Löscht diese Untergruppe und gibt",
         "&7alle ihre Chunks wieder frei.",
         "",
         canDelete ? "&c▸ Rechtsklick zum Löschen!" : "&cNur Besitzer / 'Untergruppen verwalten'")),
         canDelete ? (p, right) -> {
            if (right) {
               this.feature.deleteSubgroup(p, subKey);
            } else {
               this.feature.send(p, "&7Nutze &cRechtsklick&7, um die Untergruppe &e" + sub.name + " &7wirklich zu löschen.");
            }
         } : null);

      this.back(holder, 40, () -> this.openSubgroups(player));
      this.show(player, holder);
   }

   void openSubgroupSettings(Player player, String subgroupKey) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      ClanSubgroupManager sm = this.feature.subgroups();
      ClanSubgroupManager.SubgroupData sub = sm.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null) {
         this.openSubgroups(player);
         return;
      }
      boolean canSettings = this.feature.hasSubgroupPerm(current, me, sub, "settings");
      final String subKey = sub.key;

      MenuHolder holder = this.open(player, 45, "&8Settings: &b" + sub.name);
      this.put(holder, 4, this.item("COMPARATOR", "&6&lUntergruppen-Einstellungen", lines(
         "&7Untergruppe: &b" + sub.name,
         "&7PvP Member richtet sich nach dem Haupt-Clan",
         "&7(Haupt-Clan &cAUS &7sperrt Untergruppe).",
         "&7Explosionen gelten &aeigenständig &7nur für",
         "&7Chunks dieser Untergruppe.")), null);

      String[][] entries = {
         {"pvp_member", "IRON_SWORD", "PvP Member", "Erlaubt PvP zwischen Clan-Mitgliedern in Chunks dieser Untergruppe."},
         {"explosion", "TNT", "Explosionen", "Erlaubt TNT-/Creeper-Explosionen in Chunks dieser Untergruppe."}
      };
      int[] slots = {20, 24};
      for (int i = 0; i < entries.length; i++) {
         final String key = entries[i][0];
         final String mat = entries[i][1];
         final String label = entries[i][2];
         final String desc = entries[i][3];
         boolean dependsOnMain = ClanSubgroupManager.settingDependsOnMainClan(key);
         boolean mainOn = this.feature.isClanChunkSettingEnabled(me.clanKey, key);
         boolean subOn = sm.isSubgroupSettingEnabled(me.clanKey, subKey, key);
         boolean effective = ClanSubgroupManager.effectiveSetting(key, mainOn, subOn);
         List<String> lore = dependsOnMain
            ? lines(
               "&7" + desc,
               "",
               "&7Haupt-Clan: " + (mainOn ? "&aAN" : "&cAUS &8(sperrt Untergruppe)"),
               "&7Untergruppe: " + (subOn ? "&aAN" : "&cAUS"),
               "&7Effektiv aktiv: " + (effective ? "&a&lAN" : "&c&lAUS"),
               "",
               !canSettings ? "&cKein Recht ('Einstellungen')"
                  : (!mainOn ? "&cErst im Haupt-Clan aktivieren!" : "&e▸ Klick zum Umschalten"))
            : lines(
               "&7" + desc,
               "",
               "&7Status: " + (effective ? "&a&lAN" : "&c&lAUS"),
               "&8Unabhängig vom Haupt-Clan-Setting",
               "",
               !canSettings ? "&cKein Recht ('Einstellungen')" : "&e▸ Klick zum Umschalten");
         this.put(holder, slots[i], this.item(mat, (effective ? "&a" : "&c") + label, lore),
            canSettings ? (p, right) -> {
               this.feature.toggleSubgroupSettingAction(p, subKey, key, label);
               this.openSubgroupSettings(p, subKey);
            } : null);
      }

      this.back(holder, 40, () -> this.openSubgroupDetail(player, subKey));
      this.show(player, holder);
   }

   void openSubgroupRoles(Player player, String subgroupKey) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      ClanSubgroupManager sm = this.feature.subgroups();
      ClanSubgroupManager.SubgroupData sub = sm.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null) {
         this.openSubgroups(player);
         return;
      }
      sub.ensureSystemRoles(sm.defaultMemberPermissions());
      boolean canEdit = this.feature.hasSubgroupPerm(current, me, sub, "roles_edit");
      int myWeight = this.feature.subgroupActorWeight(current, me, sub);
      final String subKey = sub.key;

      MenuHolder holder = this.open(player, 54, "&8Rollen: &b" + sub.name);
      List<ClanSubgroupManager.SubgroupRole> roles = sub.sortedRoles();
      for (int i = 0; i < roles.size() && i < SUBGROUP_SLOTS.length; i++) {
         ClanSubgroupManager.SubgroupRole role = roles.get(i);
         boolean editable = canEdit && !ClanSubgroupManager.ROLE_OWNER.equals(role.key) && role.weight < myWeight;
         List<String> lore = lines(
            "&7Gewicht: &f" + role.weight,
            role.system ? "&8Standardrolle (nicht löschbar)" : "&8Eigene Untergruppen-Rolle",
            "&7Rechte:");
         if (ClanSubgroupManager.ROLE_OWNER.equals(role.key)) {
            lore.add("&f- alle Untergruppen-Rechte");
         } else if (role.permissions.isEmpty()) {
            lore.add("&f- keine");
         } else {
            for (String perm : ClanSubgroupManager.SUBGROUP_PERMISSIONS) {
               if (role.permissions.contains(perm)) {
                  lore.add("&f- " + ClanSubgroupManager.permissionLabel(perm));
               }
            }
         }
         if (editable) {
            lore.add("");
            lore.add("&a▸ Klick zum Bearbeiten");
         }
         final String rKey = role.key;
         this.put(holder, SUBGROUP_SLOTS[i], this.item("NAME_TAG", "&e" + role.name, lore),
            editable ? (p, right) -> this.openSubgroupRoleEditor(p, subKey, rKey) : null);
      }

      if (canEdit) {
         this.put(holder, 48, this.item("EMERALD", "&a&l+ Rolle erstellen", lines(
            "&7Format im Chat: &fName Gewicht",
            "&7Beispiel: &fBauleiter 50",
            "&7Gewicht muss unter deiner Rolle liegen.")),
            (p, right) -> this.feature.startPrompt(p, "subgroup-role-create", subKey,
               "messages.prompt-subgroup-role-create",
               sm.message("prompt-role-create", "&aSchreibe &fName Gewicht &afür die neue Untergruppen-Rolle in den Chat &7(z. B. &fBauleiter 50&7):")));
      }
      this.back(holder, 49, () -> this.openSubgroupDetail(player, subKey));
      this.show(player, holder);
   }

   void openSubgroupRoleEditor(Player player, String subgroupKey, String roleKey) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      ClanSubgroupManager sm = this.feature.subgroups();
      ClanSubgroupManager.SubgroupData sub = sm.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null) {
         this.openSubgroups(player);
         return;
      }
      ClanSubgroupManager.SubgroupRole role = sub.roles.get(ClanSubgroupManager.normalizeKey(roleKey));
      if (role == null || ClanSubgroupManager.ROLE_OWNER.equals(role.key)) {
         this.openSubgroupRoles(player, sub.key);
         return;
      }
      final String subKey = sub.key;
      final String rKey = role.key;

      MenuHolder holder = this.open(player, 54, "&8Rolle: &e" + role.name);
      int slot = 10;
      for (String perm : ClanSubgroupManager.SUBGROUP_PERMISSIONS) {
         if (slot == 17) {
            slot = 19;
         }
         boolean on = role.permissions.contains(perm);
         final String pKey = perm;
         this.put(holder, slot++, this.item(on ? "LIME_DYE" : "GRAY_DYE",
            (on ? "&a" : "&7") + ClanSubgroupManager.permissionLabel(perm),
            lines(on ? "&aAktiv" : "&cAus", "&7Klick zum Umschalten")),
            (p, right) -> {
               this.feature.toggleSubgroupRolePermAction(p, subKey, rKey, pKey);
               this.openSubgroupRoleEditor(p, subKey, rKey);
            });
      }

      this.put(holder, 40, this.item("PAPER", "&eGewicht: &f" + role.weight, lines(
         role.system ? "&8Standardrolle: Gewicht fest" : "&7Mit den Buttons ändern.")), null);
      if (!role.system) {
         int[][] steps = {{37, -10}, {38, -1}, {42, 1}, {43, 10}};
         for (int[] step : steps) {
            final int delta = step[1];
            this.put(holder, step[0], this.item(delta < 0 ? "RED_DYE" : "LIME_DYE",
               (delta < 0 ? "&c" : "&a") + (delta > 0 ? "+" : "") + delta, lines()),
               (p, right) -> {
                  this.feature.adjustSubgroupRoleWeightAction(p, subKey, rKey, delta);
                  this.openSubgroupRoleEditor(p, subKey, rKey);
               });
         }
         this.put(holder, 53, this.item("TNT", "&cRolle löschen", lines(
            "&7Rechtsklick zum Löschen.",
            "&7Mitglieder erhalten wieder 'Mitglied'.")), (p, right) -> {
            if (right) {
               this.feature.deleteSubgroupRoleAction(p, subKey, rKey);
               this.openSubgroupRoles(p, subKey);
            }
         });
      }

      this.back(holder, 49, () -> this.openSubgroupRoles(player, subKey));
      this.show(player, holder);
   }

   void openSubgroupMemberRolePicker(Player player, String subgroupKey, UUID targetId) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      ClanSubgroupManager sm = this.feature.subgroups();
      ClanSubgroupManager.SubgroupData sub = sm.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null) {
         this.openSubgroups(player);
         return;
      }
      sub.ensureSystemRoles(sm.defaultMemberPermissions());
      int myWeight = this.feature.subgroupActorWeight(current, me, sub);
      MemberData target = current.members.get(targetId);
      String targetName = target != null ? target.name : targetId.toString().substring(0, 8);
      ClanSubgroupManager.SubgroupRole currentRole = sub.roleOf(targetId);
      final String subKey = sub.key;

      MenuHolder holder = this.open(player, 45, "&8Rolle für: &e" + targetName);
      int idx = 0;
      for (ClanSubgroupManager.SubgroupRole role : sub.sortedRoles()) {
         if (ClanSubgroupManager.ROLE_OWNER.equals(role.key) || role.weight >= myWeight) {
            continue;
         }
         if (idx >= SUBGROUP_SLOTS.length) {
            break;
         }
         boolean active = currentRole != null && role.key.equals(currentRole.key);
         final String rKey = role.key;
         this.put(holder, SUBGROUP_SLOTS[idx++], this.item(active ? "LIME_DYE" : "NAME_TAG",
            (active ? "&a★ " : "&e") + role.name, lines(
               "&7Gewicht: &f" + role.weight,
               active ? "&aAktuelle Rolle" : "&a▸ Klick zum Zuweisen")),
            (p, right) -> {
               this.feature.assignSubgroupRoleAction(p, subKey, targetId, rKey);
               this.openSubgroupMembers(p, subKey);
            });
      }
      this.back(holder, 40, () -> this.openSubgroupMembers(player, subKey));
      this.show(player, holder);
   }

   void openSubgroupOwnerPicker(Player player, String pendingNewName, String existingSubgroupKey) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      List<MemberData> clanMembers = current.membersOf(me.clanKey);
      String title = pendingNewName != null ? "&8Besitzer wählen: &b" + pendingNewName : "&8Neuen Besitzer wählen";
      MenuHolder holder = this.open(player, 45, title);
      this.put(holder, 4, this.item("NETHER_STAR", "&e&lClan-Mitglied als Besitzer wählen", lines(
         pendingNewName != null ? "&7Untergruppe: &b" + pendingNewName : "&7Wähle den neuen Besitzer aus",
         "&7Klicke auf einen Clan-Spieler.")), null);

      ClanSubgroupManager sm = this.feature.subgroups();
      for (int i = 0; i < clanMembers.size() && i < SUBGROUP_SLOTS.length; i++) {
         MemberData m = clanMembers.get(i);
         String onlineLabel = this.feature.memberOnlineStatusLabel(m.uuid);
         ClanSubgroupManager.SubgroupData otherSub = sm.findOtherSubgroupOfPlayer(me.clanKey, m.uuid, existingSubgroupKey);
         final UUID targetId = m.uuid;
         if (otherSub != null) {
            this.put(holder, SUBGROUP_SLOTS[i], this.playerHead(m.uuid, m.name, "&7" + m.name + " &8(Belegt)", lines(
               "&7Rolle: &f" + current.role(me.clanKey, m.roleKey).name,
               "&cBereits in Untergruppe: &e" + otherSub.name,
               "&7Ein Spieler kann nur in einer",
               "&7Untergruppe gleichzeitig sein.")), null);
            continue;
         }
         this.put(holder, SUBGROUP_SLOTS[i], this.playerHead(m.uuid, m.name, "&a&l" + m.name, lines(
            "&7Rolle: &f" + current.role(me.clanKey, m.roleKey).name,
            "&7Status: " + onlineLabel,
            "",
            "&a▸ Klick als Besitzer festlegen")),
            (p, right) -> {
               if (pendingNewName != null) {
                  this.feature.createSubgroupWithOwner(p, pendingNewName, targetId);
               } else {
                  this.feature.setSubgroupOwner(p, existingSubgroupKey, targetId);
               }
            });
      }

      this.back(holder, 40, () -> {
         if (existingSubgroupKey != null) {
            this.openSubgroupDetail(player, existingSubgroupKey);
         } else {
            this.openSubgroups(player);
         }
      });
      this.show(player, holder);
   }

   void openSubgroupMembers(Player player, String subgroupKey) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      ClanSubgroupManager sm = this.feature.subgroups();
      ClanSubgroupManager.SubgroupData sub = sm.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null) {
         this.openSubgroups(player);
         return;
      }

      sub.ensureSystemRoles(sm.defaultMemberPermissions());
      boolean canManageMembers = this.feature.hasSubgroupPerm(current, me, sub, "members_manage");
      boolean canAssignRole = this.feature.hasSubgroupPerm(current, me, sub, "role_assign");
      int myWeight = this.feature.subgroupActorWeight(current, me, sub);
      final String subKey = sub.key;
      MenuHolder holder = this.open(player, 45, "&8Mitglieder: &b" + sub.name);

      int idx = 0;
      if (sub.ownerId != null) {
         MemberData ownerM = current.members.get(sub.ownerId);
         String oName = ownerM != null ? ownerM.name : sub.ownerId.toString().substring(0, 8);
         this.put(holder, SUBGROUP_SLOTS[idx++], this.playerHead(sub.ownerId, oName, "&6★ " + oName, lines(
            "&eRolle: &6Besitzer",
            "&7Zum Wechseln nutze 'Besitzer ändern'.")), null);
      }

      for (UUID mId : new ArrayList<>(sub.members)) {
         if (idx >= SUBGROUP_SLOTS.length) {
            break;
         }
         MemberData m = current.members.get(mId);
         String mName = m != null ? m.name : mId.toString().substring(0, 8);
         boolean online = this.feature.isMemberOnlineAnywhere(mId);
         String onlineLabel = this.feature.memberOnlineStatusLabel(mId);
         ClanSubgroupManager.SubgroupRole mRole = sub.roleOf(mId);
         String roleName = mRole != null ? mRole.name : "Mitglied";
         boolean lowerWeight = mRole == null || mRole.weight < myWeight;
         boolean allowAssign = canAssignRole && lowerWeight;
         boolean allowRemove = canManageMembers && lowerWeight;
         final UUID targetId = mId;
         List<String> lore = lines(
            "&7Rolle: &e" + roleName,
            "&7Status: " + onlineLabel,
            "&7Darf in Untergruppen-Chunks bauen.",
            "");
         if (allowAssign) {
            lore.add("&a▸ Linksklick: &fUntergruppen-Rolle zuweisen");
         }
         if (allowRemove) {
            lore.add("&c▸ Rechtsklick: &fAus Untergruppe entfernen");
         }
         this.put(holder, SUBGROUP_SLOTS[idx++], this.playerHead(mId, mName, (online ? "&a" : "&7") + mName, lore),
            (allowAssign || allowRemove) ? (p, right) -> {
               if (right && allowRemove) {
                  this.feature.removeSubgroupMember(p, subKey, targetId);
                  this.openSubgroupMembers(p, subKey);
               } else if (!right && allowAssign) {
                  this.openSubgroupMemberRolePicker(p, subKey, targetId);
               }
            } : null);
      }

      if (canManageMembers) {
         this.put(holder, 39, this.item("LIME_CONCRETE", "&a&l+ Clan-Mitglied hinzufügen", lines(
            "&7Wähle ein weiteres Mitglied aus deinem",
            "&7Clan mit 1 Klick aus.")),
            (p, right) -> this.openSubgroupAddMemberPicker(p, subKey));
      }
      this.back(holder, 40, () -> this.openSubgroupDetail(player, subKey));
      this.show(player, holder);
   }

   void openSubgroupAddMemberPicker(Player player, String subgroupKey) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      ClanSubgroupManager sm = this.feature.subgroups();
      ClanSubgroupManager.SubgroupData sub = sm.getSubgroup(me.clanKey, subgroupKey);
      if (sub == null) {
         this.openSubgroups(player);
         return;
      }
      final String subKey = sub.key;
      MenuHolder holder = this.open(player, 45, "&8Hinzufügen: &b" + sub.name);
      int idx = 0;
      for (MemberData m : current.membersOf(me.clanKey)) {
         if (m.uuid.equals(sub.ownerId) || sub.members.contains(m.uuid)) {
            continue;
         }
         if (idx >= SUBGROUP_SLOTS.length) {
            break;
         }
         String onlineLabel = this.feature.memberOnlineStatusLabel(m.uuid);
         ClanSubgroupManager.SubgroupData otherSub = sm.findOtherSubgroupOfPlayer(me.clanKey, m.uuid, subKey);
         final UUID targetId = m.uuid;
         if (otherSub != null) {
            this.put(holder, SUBGROUP_SLOTS[idx++], this.playerHead(m.uuid, m.name, "&7" + m.name + " &8(Belegt)", lines(
               "&7Rolle: &f" + current.role(me.clanKey, m.roleKey).name,
               "&cBereits in Untergruppe: &e" + otherSub.name,
               "&7Ein Spieler kann nur in einer",
               "&7Untergruppe gleichzeitig sein.")), null);
            continue;
         }
         this.put(holder, SUBGROUP_SLOTS[idx++], this.playerHead(m.uuid, m.name, "&a&l" + m.name, lines(
            "&7Rolle: &f" + current.role(me.clanKey, m.roleKey).name,
            "&7Status: " + onlineLabel,
            "",
            "&a▸ Klick zum Hinzufügen")),
            (p, right) -> {
               this.feature.addSubgroupMember(p, subKey, targetId);
               this.openSubgroupMembers(p, subKey);
            });
      }
      if (idx == 0) {
         this.put(holder, 22, this.item("BARRIER", "&7Alle Clan-Mitglieder sind bereits drin", lines(
            "&7Es gibt keine weiteren Clan-Mitglieder",
            "&7zum Hinzufügen.")), null);
      }
      this.back(holder, 40, () -> this.openSubgroupMembers(player, subKey));
      this.show(player, holder);
   }

   // ------------------------------------------------------------------ Clan-Upgrades GUI

   void openUpgrades(Player player) {
      Snapshot current = this.feature.snapshot();
      MemberData me = current.members.get(player.getUniqueId());
      if (me == null) {
         this.openNoClan(player);
         return;
      }
      ClanData clan = current.clans.get(me.clanKey);
      if (clan == null) {
         this.openNoClan(player);
         return;
      }

      MenuHolder holder = this.open(player, 45, "&8✦ &d&lClan-Upgrades &8» " + this.feature.formatTag(clan));
      ItemStack darkPane = this.item("BLACK_STAINED_GLASS_PANE", " ", List.of());
      ItemStack purplePane = this.item("PURPLE_STAINED_GLASS_PANE", " ", List.of());
      for (int slot = 0; slot < 45; slot++) {
         holder.inventory.setItem(slot, darkPane);
      }
      holder.inventory.setItem(3, purplePane);
      holder.inventory.setItem(5, purplePane);
      holder.inventory.setItem(12, purplePane);
      holder.inventory.setItem(14, purplePane);

      int level = Math.max(0, clan.upgradeLevel);
      int nextLevel = level + 1;
      double nextCost = this.feature.nextUpgradeCost(level);
      double totalInvested = this.feature.totalUpgradeInvestment(level);
      double playerBal = this.feature.playerEconomyBalance(player);
      boolean kontoAvail = this.feature.isClanKontoAvailable();
      double clanBal = kontoAvail ? this.feature.clanKontoBalance(clan.key) : 0.0;
      boolean canUseClanKonto = kontoAvail && current.can(me, "konto_withdraw");

      List<RankedClan> byUpgrades = this.feature.rankedClans(TopSortMode.UPGRADES);
      int upgradeRank = rankOf(byUpgrades, clan.key);

      // Slot 4: Übersicht
      this.put(holder, 4, this.withGlint(this.item("NETHER_STAR", "&d&l✦ CLAN-UPGRADES ✦", lines(
         "&8&m────────────────────────",
         "&7Clan: " + this.feature.formatTag(clan) + " &f" + clan.name,
         "&7Aktuelle Stufe: &d&lLevel " + level + " &8(" + level + (level == 1 ? " Upgrade" : " Upgrades") + ")",
         "&7Upgrade-Rang: &e&l#" + upgradeRank + " &8von &f" + byUpgrades.size(),
         "&7Gesamt investiert: &a" + this.feature.formatMoney(totalInvested),
         "&8&m────────────────────────",
         "&7Nächstes Upgrade (&f#" + nextLevel + "&7): &e&l" + (nextCost < 0.0 ? "MAX" : this.feature.formatMoney(nextCost)),
         "&7Preisfaktor: &f×" + (this.feature.upgradeMultiplier() == Math.floor(this.feature.upgradeMultiplier())
            ? Integer.toString((int) this.feature.upgradeMultiplier())
            : Double.toString(this.feature.upgradeMultiplier())) + " &8pro Stufe (unendlich bis ∞)"))), null);

      // Slot 13: Zentrales Level-Up-Symbol
      this.put(holder, 13, this.withGlint(this.item("BEACON", "&d&lLevel " + level + " &7→ &a&lLevel " + nextLevel, lines(
         "&8&m────────────────────────",
         "&7Start: &f0 Upgrades",
         "&7Upgrade #1: &e" + this.feature.formatMoney(this.feature.upgradeBaseCost()),
         "&7Jede weitere Stufe kostet das &e2-Fache&7!",
         "&7Unendlich ausbaubar für &6/clan top&7!",
         "&8&m────────────────────────"))), null);

      // Slot 11: Mit eigenem Geld kaufen
      boolean canAffordOwn = nextCost > 0.0 && playerBal + 0.0001 >= nextCost;
      List<String> ownLore = lines(
         "&8&m────────────────────────",
         "&7Upgrade: &d&l#" + nextLevel,
         "&7Preis: &e&l" + (nextCost < 0.0 ? "MAX" : this.feature.formatMoney(nextCost)),
         "&7Dein Geld: " + (canAffordOwn ? "&a" : "&c") + this.feature.formatMoney(playerBal),
         "&8&m────────────────────────"
      );
      if (nextCost < 0.0) {
         ownLore.add("&cMaximale Stufe erreicht.");
      } else if (canAffordOwn) {
         ownLore.add("&a✔ Genug Guthaben!");
         ownLore.add("&e▸ Klick: &fJetzt mit eigenem Geld kaufen");
      } else {
         ownLore.add("&c✖ Nicht genug Geld!");
         ownLore.add("&7Fehlt noch: &c" + this.feature.formatMoney(Math.max(0.0, nextCost - playerBal)));
      }
      ItemStack ownBtn = this.item(canAffordOwn ? "EMERALD_BLOCK" : "REDSTONE_BLOCK",
         canAffordOwn ? "&a&lMit eigenem Geld kaufen" : "&c&lMit eigenem Geld kaufen", ownLore);
      if (canAffordOwn) {
         this.withGlint(ownBtn);
      }
      this.put(holder, 11, ownBtn, canAffordOwn ? (p, right) -> this.feature.purchaseClanUpgrade(p, false) : (p, right) -> {
         this.playUiSound(p, "minecraft:entity.villager.no", 1.0F);
         this.feature.send(p, "&cDu hast nicht genug Geld! Benötigt: &e" + (nextCost < 0.0 ? "MAX" : this.feature.formatMoney(nextCost)));
      });

      // Slot 15: Mit Clan-Konto kaufen
      boolean canAffordClan = kontoAvail && canUseClanKonto && nextCost > 0.0 && clanBal + 0.0001 >= nextCost;
      List<String> clanLore = lines(
         "&8&m────────────────────────",
         "&7Upgrade: &d&l#" + nextLevel,
         "&7Preis: &e&l" + (nextCost < 0.0 ? "MAX" : this.feature.formatMoney(nextCost))
      );
      if (!kontoAvail) {
         clanLore.add("&7Clan-Konto: &cDeaktiviert");
         clanLore.add("&8&m────────────────────────");
         clanLore.add("&cDas Clan-Konto ist deaktiviert.");
      } else {
         clanLore.add("&7Clan-Konto: " + (clanBal + 0.0001 >= nextCost && nextCost > 0.0 ? "&a" : "&c") + this.feature.formatMoney(clanBal));
         clanLore.add("&8&m────────────────────────");
         if (!canUseClanKonto) {
            clanLore.add("&c✖ Keine Berechtigung im Clan");
            clanLore.add("&7Benötigt Clan-Recht: &fClan-Konto auszahlen");
         } else if (nextCost < 0.0) {
            clanLore.add("&cMaximale Stufe erreicht.");
         } else if (canAffordClan) {
            clanLore.add("&a✔ Genug Guthaben im Clan-Konto!");
            clanLore.add("&e▸ Klick: &fJetzt mit Clan-Konto kaufen");
         } else {
            clanLore.add("&c✖ Clan-Konto reicht nicht!");
            clanLore.add("&7Fehlt noch: &c" + this.feature.formatMoney(Math.max(0.0, nextCost - clanBal)));
         }
      }
      ItemStack clanBtn = this.item(canAffordClan ? "GOLD_BLOCK" : (kontoAvail && !canUseClanKonto ? "IRON_BLOCK" : "REDSTONE_BLOCK"),
         canAffordClan ? "&6&lMit Clan-Konto kaufen" : "&c&lMit Clan-Konto kaufen", clanLore);
      if (canAffordClan) {
         this.withGlint(clanBtn);
      }
      this.put(holder, 15, clanBtn, canAffordClan ? (p, right) -> this.feature.purchaseClanUpgrade(p, true) : (p, right) -> {
         this.playUiSound(p, "minecraft:entity.villager.no", 1.0F);
         if (!kontoAvail) {
            this.feature.send(p, "&cDas Clan-Konto ist derzeit deaktiviert.");
         } else if (!canUseClanKonto) {
            this.feature.send(p, "&cDu hast im Clan kein Recht, Geld vom Clan-Konto auszugeben.");
         } else {
            this.feature.send(p, "&cDas Clan-Konto hat nicht genug Guthaben! Benötigt: &e" + (nextCost < 0.0 ? "MAX" : this.feature.formatMoney(nextCost)));
         }
      });

      // Reihe 3 (Slots 29..33): Vorschau der nächsten 5 Upgrade-Stufen
      for (int offset = 0; offset < 5; offset++) {
         int previewLevel = nextLevel + offset;
         double previewCost = this.feature.nextUpgradeCost(level + offset);
         String mat = offset == 0 ? "EXPERIENCE_BOTTLE" : "AMETHYST_SHARD";
         ItemStack preview = this.item(mat,
            (offset == 0 ? "&a&lNächstes: Upgrade #" : "&dUpgrade #") + previewLevel,
            lines(
               "&7Preis: &e&l" + (previewCost < 0.0 ? "MAX" : this.feature.formatMoney(previewCost)),
               offset == 0 ? "&a▸ Bereit zum Freischalten!" : "&8(+" + (offset + 1) + " Stufen ab jetzt)"));
         if (offset == 0) {
            this.withGlint(preview);
         }
         this.put(holder, 29 + offset, preview, null);
      }

      // Untere Steuerleiste
      this.put(holder, 38, this.withGlint(this.item("NETHER_STAR", "&6&l✦ Top Clans (Upgrades)", lines(
            "&7Zeigt das Upgrade-Podium aller Clans.",
            "&aKlick zum Öffnen"))),
         (p, right) -> {
            this.playUiSound(p, "minecraft:ui.button.click", 1.2F);
            this.openTop(p, TopSortMode.UPGRADES, 1);
         });
      this.back(holder, 40, () -> this.openMain(player));
      if (kontoAvail) {
         this.put(holder, 42, this.item("GOLD_INGOT", "&6&lClan-Konto öffnen", lines(
               "&7Guthaben: &a" + this.feature.formatMoney(clanBal),
               "&7Zahle hier Geld ins Clan-Konto ein!",
               "&aKlick zum Öffnen")),
            (p, right) -> this.feature.openClanKonto(p));
      }

      this.show(player, holder);
   }

   // ------------------------------------------------------------------ Top Clans GUI (Podium + Rangliste + Profil-Inspektor)

   private static final int[] TOP_PODIUM_SLOTS = {13, 11, 15, 20, 24};
   private static final int[] TOP_PAGE1_LIST_SLOTS = {
      28, 29, 30, 31, 32, 33, 34,
      37, 38, 39, 40, 41, 42, 43
   };
   private static final int[] TOP_NEXT_PAGE_SLOTS = {
      10, 11, 12, 13, 14, 15, 16,
      19, 20, 21, 22, 23, 24, 25,
      28, 29, 30, 31, 32, 33, 34,
      37, 38, 39, 40, 41, 42, 43
   };
   private static final DateTimeFormatter CLAN_DATE_FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.systemDefault());

   void openTop(Player player, TopSortMode rawMode, int rawPage) {
      TopSortMode mode = rawMode == null ? TopSortMode.UPGRADES : rawMode;
      List<RankedClan> ranked = this.feature.rankedClans(mode);
      int page1Cap = TOP_PODIUM_SLOTS.length + TOP_PAGE1_LIST_SLOTS.length; // 19 Clans auf Seite 1
      int nextCap = TOP_NEXT_PAGE_SLOTS.length; // 28 Clans pro Folgeseite
      int maxPages = ranked.size() <= page1Cap ? 1 : 1 + (int) Math.ceil((ranked.size() - page1Cap) / (double) nextCap);
      int page = Math.max(1, Math.min(rawPage, maxPages));

      MenuHolder holder = this.open(player, 54, "&8✦ &6&lTop Clans &8» &e" + mode.label);
      ItemStack darkPane = this.item("BLACK_STAINED_GLASS_PANE", " ", List.of());
      ItemStack goldPane = this.item("YELLOW_STAINED_GLASS_PANE", " ", List.of());
      for (int slot = 0; slot < 54; slot++) {
         holder.inventory.setItem(slot, darkPane);
      }
      // Edler Rahmen oben & unten
      holder.inventory.setItem(3, goldPane);
      holder.inventory.setItem(5, goldPane);

      MemberData me = this.me(player);
      boolean viewerHasClan = me != null && this.feature.snapshot().clans.containsKey(me.clanKey);
      RankedClan ownEntry = null;
      RankedClan aboveOwn = null;
      int totalMembers = 0;
      for (int i = 0; i < ranked.size(); i++) {
         RankedClan rc = ranked.get(i);
         totalMembers += rc.members();
         if (viewerHasClan && rc.clanKey().equals(me.clanKey)) {
            ownEntry = rc;
            if (i > 0) {
               aboveOwn = ranked.get(i - 1);
            }
         }
      }

      // Slot 4: Kopfbereich mit Server-Statistik & eigenem Rang
      List<String> headerLore = lines(
         "&8&m────────────────────────",
         "&7Sortierung: &e&l" + mode.label,
         "&7&o" + mode.description,
         "",
         "&7Clans gesamt: &f" + ranked.size() + " &8| &7Spieler in Clans: &f" + totalMembers,
         "&7Seite: &f" + page + "&8/&f" + maxPages,
         "&8&m────────────────────────"
      );
      if (ownEntry != null) {
         headerLore.add("&a★ Dein Clan: " + ownEntry.formattedTag() + " &f" + ownEntry.name());
         headerLore.add("&7Aktueller Platz: &e&l#" + ownEntry.rank() + " &8von &f" + ranked.size()
            + " &8(" + this.formatPrimaryMetric(ownEntry, mode) + "&8)");
      } else {
         headerLore.add("&7Du bist derzeit in keinem Clan.");
         headerLore.add("&7Gründe einen mit &f/clan create &7oder tritt bei!");
      }
      this.put(holder, 4, this.withGlint(this.item("NETHER_STAR", "&6&l✦ CLAN-RANGLISTE ✦", headerLore)), null);

      if (ranked.isEmpty()) {
         this.put(holder, 22, this.item("BARRIER", "&cNoch keine Clans vorhanden", lines(
            "&7Gründe als Erster einen Clan mit",
            "&f/clan create <Name> <Tag> &7und sichere dir &6Platz #1&7!")), null);
      } else if (page == 1) {
         // Podium-Akzente rund um Platz #1, #2, #3
         holder.inventory.setItem(12, this.item("YELLOW_STAINED_GLASS_PANE", "&6✦ Platz #1 ✦", List.of()));
         holder.inventory.setItem(14, this.item("YELLOW_STAINED_GLASS_PANE", "&6✦ Platz #1 ✦", List.of()));
         holder.inventory.setItem(10, this.item("LIGHT_BLUE_STAINED_GLASS_PANE", "&b✦ Platz #2 ✦", List.of()));
         holder.inventory.setItem(16, this.item("ORANGE_STAINED_GLASS_PANE", "&6✦ Platz #3 ✦", List.of()));

         // Platz #1 bis #5 auf dem Podium
         for (int pIdx = 0; pIdx < TOP_PODIUM_SLOTS.length; pIdx++) {
            int slot = TOP_PODIUM_SLOTS[pIdx];
            if (pIdx < ranked.size()) {
               RankedClan rc = ranked.get(pIdx);
               this.placeRankedClanItem(holder, slot, rc, mode, page, viewerHasClan, pIdx == 0);
            } else {
               this.put(holder, slot, this.item("LIGHT_GRAY_STAINED_GLASS_PANE", "&8Platz #" + (pIdx + 1) + " — Noch frei", lines(
                  "&7Noch kein Clan auf diesem Podestplatz.",
                  "&7Gründe einen Clan mit &f/clan create&7!")), null);
            }
         }

         // Slot 22: Podium-Trophäe & Abstand zum nächsten Platz
         List<String> trophyLore = lines("&8&m────────────────────────");
         for (int i = 0; i < Math.min(3, ranked.size()); i++) {
            RankedClan top3 = ranked.get(i);
            trophyLore.add(rankColor(top3.rank()) + "#" + top3.rank() + " " + top3.formattedTag() + " &f" + top3.name()
               + " &8» " + this.formatPrimaryMetric(top3, mode));
         }
         trophyLore.add("&8&m────────────────────────");
         if (ownEntry != null) {
            if (ownEntry.rank() == 1) {
               trophyLore.add("&6&l★ Dein Clan führt die Rangliste an!");
            } else if (aboveOwn != null) {
               trophyLore.add("&7Nächstes Ziel: &e#" + aboveOwn.rank() + " " + aboveOwn.formattedTag());
               trophyLore.add("&7Abstand: &f" + this.formatGapToNext(ownEntry, aboveOwn, mode));
            }
         } else {
            trophyLore.add("&7Klicke auf einen Clan-Kopf,");
            trophyLore.add("&7um sein vollständiges Profil zu sehen!");
         }
         this.put(holder, 22, this.withGlint(this.item("GOLD_BLOCK", "&6&l✦ TOP-3 PODIUM ✦", trophyLore)), null);

         // Plätze #6 bis #19
         for (int i = 0; i < TOP_PAGE1_LIST_SLOTS.length; i++) {
            int rankIdx = TOP_PODIUM_SLOTS.length + i;
            if (rankIdx >= ranked.size()) {
               break;
            }
            this.placeRankedClanItem(holder, TOP_PAGE1_LIST_SLOTS[i], ranked.get(rankIdx), mode, page, viewerHasClan, false);
         }
      } else {
         int startIdx = page1Cap + (page - 2) * nextCap;
         for (int i = 0; i < TOP_NEXT_PAGE_SLOTS.length; i++) {
            int rankIdx = startIdx + i;
            if (rankIdx >= ranked.size()) {
               break;
            }
            this.placeRankedClanItem(holder, TOP_NEXT_PAGE_SLOTS[i], ranked.get(rankIdx), mode, page, viewerHasClan, false);
         }
      }

      // Untere Steuerleiste (Slots 45..53)
      if (page > 1) {
         int prevPage = page - 1;
         this.put(holder, 45, this.item("ARROW", "&e« Vorherige Seite", lines("&7Zur Seite &f" + prevPage + "&8/&f" + maxPages)), (p, right) -> {
            this.playUiSound(p, "minecraft:item.book.page_turn", 1.0F);
            this.openTop(p, mode, prevPage);
         });
      }

      this.putSortButton(holder, 47, "EXPERIENCE_BOTTLE", TopSortMode.UPGRADES, mode, lines(
         "&7Sortiert nach der höchsten",
         "&dClan-Upgrade-Stufe &7(0 bis ∞).",
         "&8Startpreis: 250.000$ (×2 pro Stufe)"));
      this.putSortButton(holder, 48, "GOLD_INGOT", TopSortMode.BALANCE, mode, lines(
         "&7Zeigt die reichsten Clans",
         "&7nach Guthaben im Clan-Konto."));
      this.putSortButton(holder, 49, "EMERALD", TopSortMode.MEMBERS, mode, lines(
         "&7Zeigt die größten Clans",
         "&7nach Anzahl der Mitglieder."));
      this.putSortButton(holder, 50, "GRASS_BLOCK", TopSortMode.CHUNKS, mode, lines(
         "&7Zeigt die flächenstärksten Clans",
         "&7nach gesicherten Clan-Chunks."));

      if (ownEntry != null) {
         RankedClan myClan = ownEntry;
         this.put(holder, 51, this.item("COMPASS", "&a★ Mein Clan-Profil", lines(
               "&7Clan: " + myClan.formattedTag() + " &f" + myClan.name(),
               "&7Rang: &e#" + myClan.rank() + " &8(" + mode.label + ")",
               "&aKlick: &fProfil & Detail-Ränge öffnen")),
            (p, right) -> {
               this.playUiSound(p, "minecraft:block.amethyst_block.chime", 1.1F);
               this.openTopClanDetail(p, myClan.clanKey(), mode, page);
            });
      } else {
         this.put(holder, 51, this.item("COMPASS", "&aOffene Clans ansehen", lines(
               "&7Du bist in keinem Clan.",
               "&aKlick: &fOffene Clans zum Beitreten")),
            (p, right) -> {
               this.playUiSound(p, "minecraft:ui.button.click", 1.1F);
               this.openJoinable(p);
            });
      }

      this.put(holder, 52, this.item("OAK_DOOR", "&7Zurück zum Clan-Menü", lines(
            "&7Linksklick: &fClan-Menü öffnen",
            "&7Rechtsklick: &cSchließen")),
         (p, right) -> {
            if (right) {
               p.closeInventory();
            } else {
               this.openMain(p);
            }
         });

      if (page < maxPages) {
         int nextPage = page + 1;
         this.put(holder, 53, this.item("ARROW", "&eNächste Seite »", lines("&7Zur Seite &f" + nextPage + "&8/&f" + maxPages)), (p, right) -> {
            this.playUiSound(p, "minecraft:item.book.page_turn", 1.0F);
            this.openTop(p, mode, nextPage);
         });
      }

      this.show(player, holder);
   }

   private void putSortButton(MenuHolder holder, int slot, String material, TopSortMode target, TopSortMode active, List<String> extraLore) {
      boolean isSelected = target == active;
      List<String> lore = new ArrayList<>(extraLore);
      lore.add("");
      lore.add(isSelected ? "&a✔ Aktuelle Sortierung" : "&e▸ Klick zum Sortieren");
      ItemStack icon = this.item(material, (isSelected ? "&a&l" : "&e") + target.label, lore);
      if (isSelected) {
         this.withGlint(icon);
      }
      this.put(holder, slot, icon, isSelected ? null : (p, right) -> {
         this.playUiSound(p, "minecraft:ui.button.click", 1.25F);
         this.openTop(p, target, 1);
      });
   }

   private void placeRankedClanItem(MenuHolder holder, int slot, RankedClan rc, TopSortMode mode, int page, boolean viewerHasClan, boolean glint) {
      String rColor = rankColor(rc.rank());
      String medal = rc.rank() == 1 ? "&6&l★ #1 " : (rc.rank() == 2 ? "&b&l★ #2 " : (rc.rank() == 3 ? "&6&l★ #3 " : rColor + "#" + rc.rank() + " "));
      String title = medal + rc.formattedTag() + " &f" + rc.name();

      String ownerServer = rc.ownerOnline() ? this.feature.memberOnlineServerName(rc.ownerUuid()) : null;
      String ownerStatus = rc.ownerOnline()
         ? ((ownerServer != null && !ownerServer.isBlank()) ? " &a● &8(&a" + ownerServer + "&8)" : " &a●")
         : " &8●";
      List<String> lore = lines(
         "&8&m────────────────────────",
         "&7Anführer: &f" + rc.ownerName() + ownerStatus,
         "&7Upgrades: &d&lLevel " + ClanTopRanking.formatInt(rc.upgradeLevel())
      );
      if (this.feature.isClanKontoAvailable()) {
         lore.add("&7Clan-Konto: &a&l" + rc.balanceLabel());
      }
      lore.add("&7Mitglieder: &e" + rc.members() + " &8(&a" + rc.onlineMembers() + " online&8)");
      lore.add("&7Clan-Chunks: &b" + rc.chunks());
      if (this.feature.isSubgroupsEnabled()) {
         lore.add("&7Untergruppen: &3" + rc.subgroups());
      }
      lore.add("&7Beitritt: &f" + this.feature.joinModeLabel(rc.joinMode()));
      lore.add("&8&m────────────────────────");
      lore.add("&a▸ Linksklick: &fClan-Profil ansehen");
      boolean canQuickJoin = !viewerHasClan && rc.joinMode() == JoinMode.OPEN;
      if (canQuickJoin) {
         lore.add("&e▸ Rechtsklick: &fDirekt beitreten");
      }

      ItemStack head = this.playerHead(rc.ownerUuid(), rc.ownerName(), title, lore);
      if (glint) {
         this.withGlint(head);
      }
      this.put(holder, slot, head, (p, right) -> {
         if (right && canQuickJoin) {
            p.closeInventory();
            this.feature.joinClan(p, rc.clanKey(), rc.name(), true);
         } else {
            this.playUiSound(p, "minecraft:block.amethyst_block.chime", 1.1F);
            this.openTopClanDetail(p, rc.clanKey(), mode, page);
         }
      });
   }

   void openTopClanDetail(Player player, String clanKey, TopSortMode returnMode, int returnPage) {
      List<RankedClan> byUpgrades = this.feature.rankedClans(TopSortMode.UPGRADES);
      List<RankedClan> byBalance = this.feature.rankedClans(TopSortMode.BALANCE);
      List<RankedClan> byMembers = this.feature.rankedClans(TopSortMode.MEMBERS);
      List<RankedClan> byChunks = this.feature.rankedClans(TopSortMode.CHUNKS);

      RankedClan target = findRanked(byUpgrades, clanKey);
      if (target == null) {
         this.openTop(player, returnMode, returnPage);
         return;
      }
      int total = byUpgrades.size();
      int upgradeRank = target.rank();
      int balRank = rankOf(byBalance, clanKey);
      int memRank = rankOf(byMembers, clanKey);
      int chunkRank = rankOf(byChunks, clanKey);

      MenuHolder holder = this.open(player, 36, "&8Clan-Profil &8» " + target.formattedTag());
      ItemStack darkPane = this.item("BLACK_STAINED_GLASS_PANE", " ", List.of());
      for (int slot = 0; slot < 36; slot++) {
         holder.inventory.setItem(slot, darkPane);
      }

      String founded = target.createdAt() > 0L ? CLAN_DATE_FMT.format(Instant.ofEpochMilli(target.createdAt())) : "Unbekannt";
      String ownerStatusLabel = this.feature.memberOnlineStatusLabel(target.ownerUuid());
      this.put(holder, 4, this.withGlint(this.playerHead(target.ownerUuid(), target.ownerName(),
         target.formattedTag() + " &f&l" + target.name(), lines(
            "&8&m────────────────────────",
            "&7Anführer: &f" + target.ownerName() + " &8• " + ownerStatusLabel,
            "&7Upgrade-Rang: &e&l#" + upgradeRank + " &8von &f" + total,
            "&7Beitritt: &f" + this.feature.joinModeLabel(target.joinMode()),
            "&7Gegründet: &f" + founded,
            "&8&m────────────────────────"))), null);

      // Slot 10: Clan-Upgrades
      MemberData viewerMeForUpgrade = this.me(player);
      boolean isOwnClan = viewerMeForUpgrade != null && viewerMeForUpgrade.clanKey.equals(clanKey);
      double nextCost = this.feature.nextUpgradeCost(target.upgradeLevel());
      double totalInvested = this.feature.totalUpgradeInvestment(target.upgradeLevel());
      List<String> upgLore = lines(
         "&7Aktuelle Stufe: &d&lLevel " + ClanTopRanking.formatInt(target.upgradeLevel()),
         "&7Upgrade-Rang: &e#" + upgradeRank + " &8von &f" + total,
         "",
         "&8• &7Nächstes Upgrade (#" + (target.upgradeLevel() + 1) + "): &e" + (nextCost < 0.0 ? "MAX" : this.feature.formatMoney(nextCost)),
         "&8• &7Gesamt investiert: &a" + this.feature.formatMoney(totalInvested)
      );
      if (isOwnClan && this.feature.isUpgradesEnabled()) {
         upgLore.add("");
         upgLore.add("&a▸ Klick: &fUpgrade-Menü öffnen");
      }
      this.put(holder, 10, this.withGlint(this.item("EXPERIENCE_BOTTLE", "&d&lClan-Upgrades", upgLore)),
         (isOwnClan && this.feature.isUpgradesEnabled()) ? (p, right) -> this.openUpgrades(p) : null);

      // Slot 11: Clan-Konto
      this.put(holder, 11, this.item("GOLD_INGOT", "&6&lClan-Konto", lines(
         this.feature.isClanKontoAvailable()
            ? "&7Guthaben: &a&l" + target.balanceLabel()
            : "&7Clan-Konto ist derzeit deaktiviert.",
         "&7Konto-Rang: &e#" + balRank + " &8von &f" + total)), null);

      // Slot 12: Clan-Chunks
      this.put(holder, 12, this.item("GRASS_BLOCK", "&b&lClan-Chunks", lines(
         "&7Gesicherte Chunks: &b&l" + target.chunks(),
         "&7Chunk-Rang: &e#" + chunkRank + " &8von &f" + total)), null);

      // Slot 14: Mitglieder-Vorschau
      Snapshot current = this.feature.snapshot();
      List<MemberData> sortedMembers = new ArrayList<>(current.membersOf(clanKey));
      sortedMembers.sort(Comparator.<MemberData>comparingInt(m -> -current.weight(m))
         .thenComparing(m -> m.name.toLowerCase(Locale.ROOT)));
      List<String> memberLore = lines(
         "&7Mitglieder: &e" + target.members() + " &8(&a" + target.onlineMembers() + " online&8)",
         "&7Mitglieder-Rang: &e#" + memRank + " &8von &f" + total,
         "&8&m────────────────────────");
      int shown = Math.min(12, sortedMembers.size());
      for (int i = 0; i < shown; i++) {
         MemberData m = sortedMembers.get(i);
         boolean online = this.feature.isMemberOnlineAnywhere(m.uuid);
         String serverName = online ? this.feature.memberOnlineServerName(m.uuid) : null;
         String roleName = current.role(clanKey, m.roleKey).name;
         memberLore.add(ClanFeature.formatMemberListEntry(online, m.name, roleName, serverName));
      }
      if (sortedMembers.size() > shown) {
         memberLore.add("&7... und &f" + (sortedMembers.size() - shown) + " &7weitere");
      }
      this.put(holder, 14, this.item("EMERALD", "&a&lMitglieder &8(" + target.members() + ")", memberLore), null);

      // Slot 15: Untergruppen & Homes
      List<String> extraLore = lines(
         "&7Clan-Homes: &f" + target.homes()
      );
      if (this.feature.isSubgroupsEnabled() && this.feature.subgroups() != null) {
         List<ClanSubgroupManager.SubgroupData> subs = this.feature.subgroups().listSubgroups(clanKey);
         extraLore.add("&7Untergruppen: &3" + subs.size());
         if (!subs.isEmpty()) {
            extraLore.add("");
            int maxSubs = Math.min(8, subs.size());
            for (int i = 0; i < maxSubs; i++) {
               ClanSubgroupManager.SubgroupData sd = subs.get(i);
               extraLore.add("&8• &b" + sd.name + " &8(&f" + sd.members.size() + " Mitgl.&8)");
            }
         }
      }
      this.put(holder, 15, this.item("COMPASS", "&3&lStruktur & Gebiete", extraLore), null);

      // Slot 16: Kontext-Aktion (Beitreten / Eigenes Menü / Beitrittsstatus)
      MemberData viewerMe = this.me(player);
      if (viewerMe != null && viewerMe.clanKey.equals(clanKey)) {
         this.put(holder, 16, this.withGlint(this.item("BOOK", "&a&lDas ist dein Clan!", lines(
               "&7Klicke, um direkt dein",
               "&fClan-Hauptmenü &7zu öffnen."))),
            (p, right) -> this.openMain(p));
      } else if (viewerMe == null && target.joinMode() == JoinMode.OPEN) {
         this.put(holder, 16, this.withGlint(this.item("LIME_DYE", "&a&lDiesem Clan beitreten!", lines(
               "&7Dieser Clan ist &aoffen&7.",
               "&aKlick: &fDirekt beitreten"))),
            (p, right) -> {
               p.closeInventory();
               this.feature.joinClan(p, target.clanKey(), target.name(), true);
            });
      } else {
         this.put(holder, 16, this.item("IRON_BARS", "&7Beitritt: &f" + this.feature.joinModeLabel(target.joinMode()), lines(
            target.joinMode() == JoinMode.INVITE
               ? "&7Nur per Einladung eines Mitglieds."
               : (target.joinMode() == JoinMode.OPEN ? "&7Du bist bereits in einem Clan." : "&7Dieser Clan nimmt derzeit niemand auf."))), null);
      }

      this.put(holder, 31, this.item("ARROW", "&e« Zurück zur Top-Liste", lines("&7Zurück zu &f" + returnMode.label + " &8(Seite " + returnPage + ")")), (p, right) -> {
         this.playUiSound(p, "minecraft:ui.button.click", 1.0F);
         this.openTop(p, returnMode, returnPage);
      });
      this.show(player, holder);
   }

   private static String rankColor(int rank) {
      if (rank == 1) return "&6&l";
      if (rank == 2) return "&b&l";
      if (rank == 3) return "&6";
      if (rank <= 5) return "&e";
      return "&7";
   }

   private String formatPrimaryMetric(RankedClan rc, TopSortMode mode) {
      switch (mode) {
         case BALANCE:
            return "&a" + rc.balanceLabel();
         case MEMBERS:
            return "&e" + rc.members() + " Mitgl.";
         case CHUNKS:
            return "&b" + rc.chunks() + " Chunks";
         case UPGRADES:
         default:
            return "&dLevel " + ClanTopRanking.formatInt(rc.upgradeLevel());
      }
   }

   private String formatGapToNext(RankedClan own, RankedClan above, TopSortMode mode) {
      switch (mode) {
         case BALANCE: {
            double diff = Math.max(0.0, above.balance() - own.balance());
            return "&a+" + this.feature.formatMoney(diff);
         }
         case MEMBERS: {
            int diff = Math.max(0, above.members() - own.members());
            return "&e+" + diff + (diff == 1 ? " Mitglied" : " Mitglieder");
         }
         case CHUNKS: {
            int diff = Math.max(0, above.chunks() - own.chunks());
            return "&b+" + diff + (diff == 1 ? " Chunk" : " Chunks");
         }
         case UPGRADES:
         default: {
            int diff = Math.max(0, above.upgradeLevel() - own.upgradeLevel());
            if (diff == 0) {
               double balDiff = Math.max(0.0, above.balance() - own.balance());
               return balDiff > 0.0 ? "&7Gleiches Level (&a+" + this.feature.formatMoney(balDiff) + " &7im Clan-Konto)" : "&7Gleiches Level!";
            }
            return "&d+" + diff + (diff == 1 ? " Upgrade" : " Upgrades");
         }
      }
   }

   private static RankedClan findRanked(List<RankedClan> list, String clanKey) {
      for (RankedClan rc : list) {
         if (rc.clanKey().equals(clanKey)) {
            return rc;
         }
      }
      return null;
   }

   private static int rankOf(List<RankedClan> list, String clanKey) {
      RankedClan rc = findRanked(list, clanKey);
      return rc == null ? 0 : rc.rank();
   }

   // ------------------------------------------------------------------ Ereignisse

   public static final class MenuListener implements Listener {
      private final ClanFeature feature;

      MenuListener(ClanFeature feature) {
         this.feature = feature;
      }

      @EventHandler
      public void onMenuClick(InventoryClickEvent event) {
         if (!(event.getView().getTopInventory().getHolder() instanceof MenuHolder holder)) {
            return;
         }
         event.setCancelled(true);
         if (!(event.getWhoClicked() instanceof Player player)) {
            return;
         }
         if (!this.feature.isEnabled() || (!this.feature.hasFeaturePermission(player, ClanFeature.USE_PERMISSION)
            && !this.feature.hasFeaturePermission(player, ClanFeature.ADMIN_PERMISSION))) {
            player.closeInventory();
            return;
         }
         if (event.getClickedInventory() == null || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
            return;
         }
         MenuAction action = holder.actions.get(event.getRawSlot());
         if (action != null) {
            action.run(player, event.isRightClick());
         }
      }

      @EventHandler
      public void onMenuDrag(InventoryDragEvent event) {
         if (event.getView().getTopInventory().getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
         }
      }
   }
}
