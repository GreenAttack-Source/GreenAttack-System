package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
import de.greenattack.system.economy.GreenAttackEconomyService;
import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

/**
 * Spieler-Profil (/profil) & Admin-Profil (/profiladmin):
 * - Bündelt Rang, Cross-Server-Status, Clan, Economy, Kristalle, PvP, Bounty, Parkour & Cookie-Stats in einem 6-Reihen-GUI.
 * - Unterstützt eigene Statuszeile, Privatsphäre-Schalter, Shift+Rechtsklick auf Spieler & 1-Klick-Aktionen.
 * - /profiladmin zeigt alle privaten Daten + UUID und bietet 1-Klick-Admin-Werkzeuge (/invsee, /ecsee, /bankadmin, /pvp, Bounty, /tp).
 */
public final class ProfilFeature extends FeatureModule implements Listener, CommandExecutor, TabCompleter {

   public static final String USE_PERMISSION = "system.profil.use";
   public static final String ADMIN_PERMISSION = "system.profil.admin";

   private static final int GUI_SIZE = 54;
   private static final int SLOT_HEAD = 4;
   private static final int SLOT_ECONOMY = 20;
   private static final int SLOT_CLAN = 21;
   private static final int SLOT_COMBAT = 22;
   private static final int SLOT_ACTIVITY = 23;
   private static final int SLOT_COOKIES = 24;

   private static final int SLOT_ACT_1 = 37;
   private static final int SLOT_ACT_2 = 38;
   private static final int SLOT_ACT_3 = 39;
   private static final int SLOT_ACT_4 = 40;
   private static final int SLOT_ACT_5 = 41;
   private static final int SLOT_ACT_6 = 42;
   private static final int SLOT_ACT_7 = 43;

   private static final int SLOT_ADMIN_TOGGLE = 48;
   private static final int SLOT_CLOSE = 49;
   private static final int SLOT_REFRESH = 50;

   private final File dataFile = this.featureFile("profiles.yml");
   private final Map<UUID, ProfileMeta> profiles = new ConcurrentHashMap<>();
   private final Map<UUID, Long> shiftClickCooldown = new ConcurrentHashMap<>();

   public ProfilFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "profil");
      ConfigDefaults.merge(plugin, this.config, "features/profil/config.yml");
      this.migrateLegacyTitles();
      this.loadData();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
   }

   public void reloadFeature() {
      this.reload();
      ConfigDefaults.merge(this.plugin, this.config, "features/profil/config.yml");
      this.migrateLegacyTitles();
      this.loadData();
   }

   private void migrateLegacyTitles() {
      boolean changed = false;
      if ("&a&l✦ Profil &8— &f%player%".equals(this.config.getString("gui.title", ""))) {
         this.config.set("gui.title", "&aProfil &8— &f%player%");
         changed = true;
      }
      if ("&c&l⚙ Admin-Profil &8— &f%player%".equals(this.config.getString("gui.admin-title", ""))) {
         this.config.set("gui.admin-title", "&cAdmin &8— &f%player%");
         changed = true;
      }
      if (changed) {
         this.save();
      }
   }

   public void shutdownFeature() {
      this.saveDataNow();
   }

   // -------------------------------------------------------------------------
   // Pure Helpers (JUnit-testable)
   // -------------------------------------------------------------------------

   /** Bereinigt eine benutzerdefinierte Statuszeile (keine Farbcodes, getrimmt, Längenbegrenzung). */
   public static String sanitizeStatus(String raw, int maxLength) {
      if (raw == null) {
         return "";
      }
      String stripped = raw.replaceAll("(?i)[&§][0-9A-FK-ORX]", "").replaceAll("[\\r\\n\\t]+", " ").trim();
      int limit = Math.max(8, Math.min(128, maxLength));
      if (stripped.length() > limit) {
         return stripped.substring(0, limit).trim();
      }
      return stripped;
   }

   private static final DateTimeFormatter LAST_SEEN_FORMATTER = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

   public static boolean shouldShowLastSeen(boolean isOnline) {
      return !isOnline;
   }

   public static boolean canViewPlaytime(boolean isSelf, boolean isAdminView) {
      return isSelf || isAdminView;
   }

   public static String formatTimestamp(long epochMs, ZoneId zone) {
      if (epochMs <= 0L) {
         return "Unbekannt";
      }
      ZoneId safeZone = zone != null ? zone : ZoneId.of("Europe/Berlin");
      return LAST_SEEN_FORMATTER.format(Instant.ofEpochMilli(epochMs).atZone(safeZone));
   }

   public static boolean canViewBalance(boolean isSelf, boolean isAdminView, boolean targetHidesBalance) {
      return isSelf || isAdminView || !targetHidesBalance;
   }

   public static boolean canViewCrystals(boolean isSelf, boolean isAdminView, boolean showCrystalsToOthers) {
      return isSelf || isAdminView || showCrystalsToOthers;
   }

   public String getStatus(UUID uuid) {
      ProfileMeta m = uuid == null ? null : this.profiles.get(uuid);
      return (m == null || m.status == null) ? "" : m.status;
   }

   public boolean isBalanceHidden(UUID uuid) {
      ProfileMeta m = uuid == null ? null : this.profiles.get(uuid);
      if (m == null) {
         return this.config.getBoolean("settings.default-hide-balance", false);
      }
      return m.hideBalance;
   }

   // -------------------------------------------------------------------------
   // Events: Join/Quit LastSeen + Shift+Right-Click Shortcut
   // -------------------------------------------------------------------------

   @EventHandler
   public void onJoin(PlayerJoinEvent event) {
      Player p = event.getPlayer();
      ProfileMeta meta = this.profiles.computeIfAbsent(p.getUniqueId(), k -> this.defaultMeta(p.getName()));
      meta.lastName = p.getName();
      meta.lastSeenMs = System.currentTimeMillis();
   }

   @EventHandler
   public void onQuit(PlayerQuitEvent event) {
      Player p = event.getPlayer();
      ProfileMeta meta = this.profiles.computeIfAbsent(p.getUniqueId(), k -> this.defaultMeta(p.getName()));
      meta.lastName = p.getName();
      meta.lastSeenMs = System.currentTimeMillis();
      this.shiftClickCooldown.remove(p.getUniqueId());
      this.saveDataAsync();
   }

   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onShiftRightClickPlayer(PlayerInteractEntityEvent event) {
      if (!this.isEnabled() || !this.config.getBoolean("settings.shift-right-click-open", true)) {
         return;
      }
      if (event.getHand() != EquipmentSlot.HAND || !(event.getRightClicked() instanceof Player target)) {
         return;
      }
      Player viewer = event.getPlayer();
      if (!viewer.isSneaking() || viewer.equals(target)) {
         return;
      }
      if (!this.hasUseAccess(viewer)) {
         return;
      }
      DuelFeature duel = this.plugin.getDuelFeature();
      if (duel != null && duel.isEnabled() && (duel.isInDuel(viewer.getUniqueId()) || duel.isInDuel(target.getUniqueId()))) {
         return;
      }
      ParkourFeature pk = this.plugin.getParkourFeature();
      if (pk != null && pk.isEnabled() && pk.isInParkour(viewer)) {
         return;
      }
      long now = System.currentTimeMillis();
      Long prev = this.shiftClickCooldown.get(viewer.getUniqueId());
      if (prev != null && now - prev < 500L) {
         return;
      }
      this.shiftClickCooldown.put(viewer.getUniqueId(), now);
      this.openProfileGui(viewer, target.getUniqueId(), target.getName(), false);
   }

   // -------------------------------------------------------------------------
   // Commands: /profil & /profiladmin
   // -------------------------------------------------------------------------

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Profil-System ist derzeit deaktiviert.");
         return true;
      }
      String cmd = command.getName().toLowerCase(Locale.ROOT);
      if (cmd.equals("profiladmin")) {
         return this.handleAdminCommand(sender, args);
      }

      if (!this.hasUseAccess(sender)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return true;
      }

      if (args.length == 0) {
         if (!(sender instanceof Player player)) {
            this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
            return true;
         }
         this.openProfileGui(player, player.getUniqueId(), player.getName(), false);
         return true;
      }

      String sub = args[0].toLowerCase(Locale.ROOT);
      switch (sub) {
         case "status", "bio" -> {
            if (!(sender instanceof Player player)) {
               this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
               return true;
            }
            if (args.length < 2) {
               String cur = this.getStatus(player.getUniqueId());
               this.send(player, "&7Aktueller Status: " + (cur.isBlank() ? "&8(Keiner)" : "&f" + cur));
               this.send(player, "&7Ändern: &f/profil status <Text> &8│ &7Löschen: &f/profil status clear");
               return true;
            }
            ProfileMeta meta = this.profiles.computeIfAbsent(player.getUniqueId(), k -> this.defaultMeta(player.getName()));
            meta.lastName = player.getName();
            if (args.length == 2 && (args[1].equalsIgnoreCase("clear") || args[1].equalsIgnoreCase("reset") || args[1].equalsIgnoreCase("off"))) {
               meta.status = "";
               this.saveDataAsync();
               this.sendPath(player, "messages.status-cleared", "&aDeine Profil-Statuszeile wurde entfernt.");
               return true;
            }
            int maxLen = Math.max(8, this.config.getInt("settings.max-status-length", 64));
            String joined = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length));
            String clean = sanitizeStatus(joined, maxLen + 1);
            if (clean.length() > maxLen) {
               this.send(player, this.formattedText("messages.status-too-long", "&cDein Status darf maximal &e%max% Zeichen &clang sein.", "%max%", Integer.toString(maxLen)));
               return true;
            }
            meta.status = clean;
            this.saveDataAsync();
            this.send(player, this.formattedText("messages.status-set", "&aDeine Profil-Statuszeile wurde aktualisiert: &f%status%", "%status%", clean));
            return true;
         }
         case "privacy", "privatsphäre" -> {
            if (!(sender instanceof Player player)) {
               this.sendPath(sender, "messages.player-only", "&cDieser Befehl kann nur von Spielern ausgeführt werden.");
               return true;
            }
            ProfileMeta meta = this.profiles.computeIfAbsent(player.getUniqueId(), k -> this.defaultMeta(player.getName()));
            meta.lastName = player.getName();
            meta.hideBalance = !meta.hideBalance;
            this.saveDataAsync();
            String state = meta.hideBalance ? "&cPrivat (versteckt)" : "&aÖffentlich (sichtbar)";
            this.send(player, this.formattedText("messages.privacy-updated", "&7Dein Kontostand ist im Profil jetzt %state%&7.", "%state%", state));
            return true;
         }
         case "reload" -> {
            if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
               this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
               return true;
            }
            this.reloadFeature();
            this.sendPath(sender, "messages.reloaded", "&aProfil-Konfiguration wurde neu geladen.");
            return true;
         }
         default -> {
            if (!(sender instanceof Player player)) {
               TargetRef ref = this.resolveTarget(args[0]);
               if (ref == null) {
                  this.send(sender, this.formattedText("messages.target-not-found", "&cSpieler &e%player% &cwurde nicht gefunden.", "%player%", args[0]));
                  return true;
               }
               this.sendTextProfileInfo(sender, ref.uuid, ref.name, true);
               return true;
            }
            TargetRef ref = this.resolveTarget(args[0]);
            if (ref == null) {
               this.send(player, this.formattedText("messages.target-not-found", "&cSpieler &e%player% &cwurde nicht gefunden.", "%player%", args[0]));
               return true;
            }
            this.openProfileGui(player, ref.uuid, ref.name, false);
            return true;
         }
      }
   }

   private boolean handleAdminCommand(CommandSender sender, String[] args) {
      if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Berechtigung.");
         return true;
      }
      if (args.length == 0) {
         this.send(sender, "&c&lProfil-Admin Befehle:");
         this.send(sender, "&e/profiladmin <Spieler> &8- &7Öffnet das Admin-Profil-GUI (alle Daten + 1-Klick-Tools)");
         this.send(sender, "&e/profiladmin info <Spieler> &8- &7Kompakte Voll-Info inkl. UUID im Chat");
         this.send(sender, "&e/profiladmin status <Spieler> <clear|set <Text>> &8- &7Moderiert die Profil-Statuszeile");
         this.send(sender, "&e/profiladmin privacy <Spieler> <show|reset> &8- &7Prüft/setzt Privatsphäre zurück");
         this.send(sender, "&e/profiladmin reload &8- &7Lädt features/profil/config.yml neu");
         return true;
      }

      String sub = args[0].toLowerCase(Locale.ROOT);
      switch (sub) {
         case "reload" -> {
            this.reloadFeature();
            this.sendPath(sender, "messages.reloaded", "&aProfil-Konfiguration wurde neu geladen.");
         }
         case "info" -> {
            if (args.length < 2) {
               this.send(sender, "&7Verwendung: &f/profiladmin info <Spieler>");
               return true;
            }
            TargetRef ref = this.resolveTarget(args[1]);
            if (ref == null) {
               this.send(sender, this.formattedText("messages.target-not-found", "&cSpieler &e%player% &cwurde nicht gefunden.", "%player%", args[1]));
               return true;
            }
            this.sendTextProfileInfo(sender, ref.uuid, ref.name, true);
         }
         case "status", "bio" -> {
            if (args.length < 3) {
               this.send(sender, "&7Verwendung: &f/profiladmin status <Spieler> <clear|set <Text>>");
               return true;
            }
            TargetRef ref = this.resolveTarget(args[1]);
            if (ref == null) {
               this.send(sender, this.formattedText("messages.target-not-found", "&cSpieler &e%player% &cwurde nicht gefunden.", "%player%", args[1]));
               return true;
            }
            ProfileMeta meta = this.profiles.computeIfAbsent(ref.uuid, k -> this.defaultMeta(ref.name));
            meta.lastName = ref.name;
            if (args[2].equalsIgnoreCase("clear") || args[2].equalsIgnoreCase("reset")) {
               meta.status = "";
               this.saveDataAsync();
               this.send(sender, this.formattedText("messages.admin-status-cleared", "&aProfil-Statuszeile von &e%player% &awurde gelöscht.", "%player%", ref.name));
            } else if (args[2].equalsIgnoreCase("set") && args.length >= 4) {
               int maxLen = Math.max(8, this.config.getInt("settings.max-status-length", 64));
               String text = sanitizeStatus(String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length)), maxLen);
               meta.status = text;
               this.saveDataAsync();
               this.send(sender, this.formattedText("messages.admin-status-set", "&aProfil-Statuszeile von &e%player% &agesetzt auf: &f%status%", "%player%", ref.name, "%status%", text));
            } else {
               this.send(sender, "&7Verwendung: &f/profiladmin status <Spieler> <clear|set <Text>>");
            }
         }
         case "privacy" -> {
            if (args.length < 3) {
               this.send(sender, "&7Verwendung: &f/profiladmin privacy <Spieler> <show|reset>");
               return true;
            }
            TargetRef ref = this.resolveTarget(args[1]);
            if (ref == null) {
               this.send(sender, this.formattedText("messages.target-not-found", "&cSpieler &e%player% &cwurde nicht gefunden.", "%player%", args[1]));
               return true;
            }
            ProfileMeta meta = this.profiles.computeIfAbsent(ref.uuid, k -> this.defaultMeta(ref.name));
            if (args[2].equalsIgnoreCase("reset")) {
               meta.hideBalance = this.config.getBoolean("settings.default-hide-balance", false);
               this.saveDataAsync();
               this.send(sender, this.formattedText("messages.admin-privacy-reset", "&aPrivatsphäre-Einstellungen von &e%player% &awurden zurückgesetzt.", "%player%", ref.name));
            } else {
               this.send(sender, "&7Privatsphäre von &e" + ref.name + "&7: Kontostand = " + (meta.hideBalance ? "&cPrivat" : "&aÖffentlich"));
            }
         }
         case "open" -> {
            if (args.length < 2) {
               this.send(sender, "&7Verwendung: &f/profiladmin open <Spieler>");
               return true;
            }
            this.openAdminTarget(sender, args[1]);
         }
         default -> this.openAdminTarget(sender, args[0]);
      }
      return true;
   }

   private void openAdminTarget(CommandSender sender, String targetArg) {
      TargetRef ref = this.resolveTarget(targetArg);
      if (ref == null) {
         this.send(sender, this.formattedText("messages.target-not-found", "&cSpieler &e%player% &cwurde nicht gefunden.", "%player%", targetArg));
         return;
      }
      if (sender instanceof Player player) {
         this.openProfileGui(player, ref.uuid, ref.name, true);
      } else {
         this.sendTextProfileInfo(sender, ref.uuid, ref.name, true);
      }
   }

   private void sendTextProfileInfo(CommandSender sender, UUID targetId, String targetName, boolean adminView) {
      OfflinePlayer off = Bukkit.getOfflinePlayer(targetId);
      String status = this.getStatus(targetId);
      String onlineText = this.resolveOnlineStatusLabel(targetId);
      String rank = this.resolveLuckPermsGroup(targetId);

      this.send(sender, "&8&m---------&r &a&lPROFIL: &f" + targetName + " &8&m---------");
      if (adminView) {
         this.send(sender, "&7UUID: &f" + targetId);
      }
      this.send(sender, "&7Status: " + onlineText + " &8• &7Rang: &e" + rank);
      if (!status.isBlank()) {
         this.send(sender, "&7Bio: &f\"" + status + "\"");
      }
      EconomyService eco = this.plugin.getEconomyService();
      if (eco != null) {
         double bal = eco instanceof GreenAttackEconomyService ga ? ga.balanceReadOnly(off) : eco.balance(off);
         this.send(sender, "&7Kontostand: &a" + eco.format(bal));
      }
      KristallFeature kr = this.plugin.getKristallFeature();
      if (kr != null && kr.isEnabled() && adminView) {
         this.send(sender, "&7Kristalle: &b" + kr.getBalance(targetId));
      }
      BountyFeature bf = this.plugin.getBountyFeature();
      if (bf != null && bf.isEnabled() && bf.hasActiveBounty(targetId)) {
         this.send(sender, "&7Aktives Kopfgeld: &6&l" + bf.formatMoney(bf.getActiveBountyAmount(targetId)));
      }
      ClanFeature clan = this.plugin.getClanFeature();
      if (clan != null && clan.isEnabled()) {
         String cKey = clan.clanKeyOf(targetId);
         this.send(sender, "&7Clan: " + (cKey == null ? "&8Kein Clan" : clan.formattedClanTag(cKey) + " &f" + clan.getClanDisplayName(cKey)));
      }
   }

   // -------------------------------------------------------------------------
   // 6-Reihen Profil-GUI (/profil & /profiladmin)
   // -------------------------------------------------------------------------

   private static final class ProfileGuiHolder implements InventoryHolder {
      private final UUID viewerId;
      private final UUID targetId;
      private final String targetName;
      private final boolean adminMode;
      private Inventory inventory;

      ProfileGuiHolder(UUID viewerId, UUID targetId, String targetName, boolean adminMode) {
         this.viewerId = viewerId;
         this.targetId = targetId;
         this.targetName = targetName;
         this.adminMode = adminMode;
      }

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   @SuppressWarnings("deprecation")
   public void openProfileGui(Player viewer, UUID targetId, String targetName, boolean adminMode) {
      boolean effectiveAdmin = adminMode && this.hasFeaturePermission(viewer, ADMIN_PERMISSION);
      boolean isSelf = viewer.getUniqueId().equals(targetId);
      OfflinePlayer off = Bukkit.getOfflinePlayer(targetId);
      String safeName = (targetName != null && !targetName.isBlank())
         ? targetName
         : (off.getName() != null ? off.getName() : targetId.toString().substring(0, 8));

      ProfileGuiHolder holder = new ProfileGuiHolder(viewer.getUniqueId(), targetId, safeName, effectiveAdmin);
      String titleRaw = effectiveAdmin
         ? this.config.getString("gui.admin-title", "&cAdmin &8— &f%player%")
         : this.config.getString("gui.title", "&aProfil &8— &f%player%");
      Inventory inv = Bukkit.createInventory(holder, GUI_SIZE, color(titleRaw.replace("%player%", safeName)));
      holder.inventory = inv;

      ItemStack border = this.guiItem(effectiveAdmin ? Material.RED_STAINED_GLASS_PANE : Material.LIME_STAINED_GLASS_PANE, " ", List.of(), false);
      ItemStack filler = this.guiItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of(), false);
      for (int i = 0; i < GUI_SIZE; i++) {
         int row = i / 9;
         int col = i % 9;
         inv.setItem(i, (row == 0 || row == 5 || col == 0 || col == 8) ? border : filler);
      }

      // 1. Spielerkopf (Slot 4)
      boolean isOnline = this.isPlayerOnlineAnywhere(targetId);
      String onlineLabel = this.resolveOnlineStatusLabel(targetId);
      String lpGroup = this.resolveLuckPermsGroup(targetId);
      String bio = this.getStatus(targetId);
      PvpFeature pvp = this.plugin.getPvpFeature();
      String pvpText = (pvp != null && pvp.isEnabled()) ? pvp.getRawPlaceholder(targetId) : "&7-";
      String lastSeenText = this.resolveLastSeenText(targetId, off);

      List<String> headLore = new ArrayList<>();
      headLore.add("&8&m----------------------------");
      headLore.add("&7Status: " + onlineLabel);
      headLore.add("&7Rang: &e" + lpGroup);
      headLore.add("&7PvP: " + pvpText);
      if (!bio.isBlank()) {
         headLore.add("&7Bio: &f\"" + bio + "\"");
      }
      if (shouldShowLastSeen(isOnline)) {
         headLore.add("&7Zuletzt online: &f" + lastSeenText);
      }
      if (effectiveAdmin) {
         headLore.add("&7UUID: &8" + targetId);
      }
      headLore.add("&8&m----------------------------");

      ItemStack skull = new ItemStack(Material.PLAYER_HEAD);
      ItemMeta rawSkullMeta = skull.getItemMeta();
      if (rawSkullMeta instanceof SkullMeta sm) {
         sm.setOwningPlayer(off);
         sm.setDisplayName(color((effectiveAdmin ? "&c&l⚙ " : "&a&l✦ ") + safeName));
         List<String> colored = new ArrayList<>(headLore.size());
         for (String line : headLore) {
            colored.add(color(line));
         }
         sm.setLore(colored);
         skull.setItemMeta(sm);
      }
      inv.setItem(SLOT_HEAD, skull);

      // 2. Wirtschaft (Slot 20)
      EconomyService eco = this.plugin.getEconomyService();
      KontoFeature konto = this.plugin.getKontoFeature();
      KristallFeature kristall = this.plugin.getKristallFeature();
      List<String> ecoLore = new ArrayList<>();
      ecoLore.add("&8&m----------------------------");
      if (eco != null) {
         boolean showBal = canViewBalance(isSelf, effectiveAdmin, this.isBalanceHidden(targetId));
         if (showBal) {
            double bal = eco instanceof GreenAttackEconomyService ga ? ga.balanceReadOnly(off) : eco.balance(off);
            ecoLore.add("&7Bargeld: &a&l" + eco.format(bal));
            if (konto != null && konto.isEnabled() && (isSelf || effectiveAdmin)) {
               ecoLore.add("&7Bankkonten: &e" + konto.formatMoney(konto.getSubAccountsTotal(targetId)));
               ecoLore.add("&7Gesamtvermögen: &a" + konto.formatMoney(konto.getTotalNetWorth(off)));
            }
         } else {
            ecoLore.add("&7Bargeld: &8(Privat versteckt)");
         }
      }
      if (kristall != null && kristall.isEnabled()) {
         boolean showKr = canViewCrystals(isSelf, effectiveAdmin, this.config.getBoolean("settings.show-crystals-to-others", false));
         ecoLore.add("&7Kristalle: " + (showKr ? "&b&l" + kristall.getBalance(targetId) : "&8(Privat)"));
      }
      ecoLore.add("&8&m----------------------------");
      inv.setItem(SLOT_ECONOMY, this.guiItem(Material.EMERALD, "&a&lWirtschaft & Finanzen", ecoLore, false));

      // 3. Clan & Gebiete (Slot 21)
      ClanFeature clan = this.plugin.getClanFeature();
      ClaimFeature claims = this.plugin.getClaimFeature();
      List<String> clanLore = new ArrayList<>();
      clanLore.add("&8&m----------------------------");
      if (clan != null && clan.isEnabled()) {
         String cKey = clan.clanKeyOf(targetId);
         if (cKey == null) {
            clanLore.add("&7Clan: &8Kein Clan");
         } else {
            clanLore.add("&7Clan: " + clan.formattedClanTag(cKey) + " &f" + clan.getClanDisplayName(cKey));
            clanLore.add("&7Mitglieder: &e" + clan.getClanMemberNames(cKey).size());
            if (claims != null && claims.isEnabled()) {
               clanLore.add("&7Clan-Chunks: &b" + claims.countTotalClanChunks(cKey));
            }
         }
      } else {
         clanLore.add("&7Clan-System: &8Deaktiviert");
      }
      clanLore.add("&8&m----------------------------");
      inv.setItem(SLOT_CLAN, this.guiItem(Material.SHIELD, "&b&lClan & Gebiete", clanLore, false));

      // 4. Kampf & Kopfgeld (Slot 22)
      BountyFeature bounty = this.plugin.getBountyFeature();
      List<String> combatLore = new ArrayList<>();
      combatLore.add("&8&m----------------------------");
      combatLore.add("&7PvP-Status: " + pvpText);
      if (bounty != null && bounty.isEnabled()) {
         BountyFeature.ActiveBounty ab = bounty.getActiveBounty(targetId);
         if (ab != null) {
            combatLore.add("&7Aktives Kopfgeld: &6&l" + bounty.formatMoney(ab.amount));
            combatLore.add("&7Ausgesetzt von: &e" + ab.setterName);
         } else {
            combatLore.add("&7Aktives Kopfgeld: &aKeins");
         }
         combatLore.add("&7Kassierte Bounties: &e" + bounty.getClaimedCount(targetId)
            + " &8(&6" + bounty.formatMoney(bounty.getTotalEarned(targetId)) + "&8)");
      }
      combatLore.add("&8&m----------------------------");
      inv.setItem(SLOT_COMBAT, this.guiItem(Material.DIAMOND_SWORD, "&c&lKampf & Kopfgeld", combatLore, bounty != null && bounty.hasActiveBounty(targetId)));

      // 5. Aktivität, Playtime & Parkour (Slot 23)
      PlaytimeFeature pt = this.plugin.getPlaytimeFeature();
      boolean showPlaytime = canViewPlaytime(isSelf, effectiveAdmin) && pt != null && pt.isEnabled();
      PlaytimeFeature.PlaytimeSummary cachedPt = showPlaytime ? pt.getCachedSummary(targetId) : null;
      inv.setItem(SLOT_ACTIVITY, this.buildActivityCard(targetId, onlineLabel, isOnline, lastSeenText, showPlaytime, cachedPt, cachedPt == null && showPlaytime));
      if (showPlaytime && cachedPt == null) {
         pt.fetchPlaytimeSummaryAsync(targetId, safeName, summary -> {
            if (!viewer.isOnline()) {
               return;
            }
            if (viewer.getOpenInventory().getTopInventory().getHolder() instanceof ProfileGuiHolder openHolder
               && openHolder.targetId.equals(targetId)
               && openHolder.adminMode == effectiveAdmin) {
               viewer.getOpenInventory().getTopInventory().setItem(
                  SLOT_ACTIVITY,
                  this.buildActivityCard(targetId, onlineLabel, isOnline, lastSeenText, true, summary, false)
               );
            }
         });
      }

      // 6. Cookie Clicker (Slot 24)
      CookieClickerFeature cc = this.plugin.getCookieClickerFeature();
      List<String> cookieLore = new ArrayList<>();
      cookieLore.add("&8&m----------------------------");
      if (cc != null && cc.isEnabled()) {
         cookieLore.add("&7Cookies: &6&l" + cc.formatCookies(cc.getCookies(targetId)));
         cookieLore.add("&7Klickwert: &a+" + cc.formatCookies(cc.cookiesPerClick(targetId)) + " &8• &7Auto: &b+" + cc.formatCookies(cc.getAutoCookiesPerSecond(targetId)) + "/s");
         cookieLore.add("&7Prestige: &d★ Stufe " + cc.getPrestigeLevel(targetId));
         cookieLore.add("&7Cookie-Rang: &e#" + cc.getRank(targetId));
      } else {
         cookieLore.add("&7Cookie Clicker: &8Deaktiviert");
      }
      cookieLore.add("&8&m----------------------------");
      inv.setItem(SLOT_COOKIES, this.guiItem(Material.COOKIE, "&6&l🍪 Cookie Clicker", cookieLore, false));

      // 7. Aktionsleiste (Reihe 4)
      if (effectiveAdmin) {
         inv.setItem(SLOT_ACT_1, this.guiItem(Material.CHEST, "&e&lInventar öffnen", List.of("&7Führt &f/invsee " + safeName + " &7aus."), false));
         inv.setItem(SLOT_ACT_2, this.guiItem(Material.ENDER_CHEST, "&5&lEndertruhe öffnen", List.of("&7Führt &f/ecsee " + safeName + " &7aus."), false));
         inv.setItem(SLOT_ACT_3, this.guiItem(Material.GOLD_BLOCK, "&6&lBankkonten (Admin)", List.of("&7Öffnet &f/bankadmin " + safeName + " gui&7."), false));
         inv.setItem(SLOT_ACT_4, this.guiItem(Material.IRON_SWORD, "&c&lPvP umschalten", List.of("&7Führt &f/pvp " + safeName + " &7aus."), false));
         boolean hasBounty = bounty != null && bounty.hasActiveBounty(targetId);
         inv.setItem(SLOT_ACT_5, this.guiItem(
            Material.SKELETON_SKULL,
            hasBounty ? "&6&lBounty entfernen" : "&8Kein aktives Bounty",
            hasBounty
               ? List.of("&7Linksklick: Entfernen ohne Erstattung", "&eShift+Klick: Entfernen & erstatten")
               : List.of("&7Dieser Spieler hat kein Kopfgeld."),
            hasBounty
         ));
         inv.setItem(SLOT_ACT_6, this.guiItem(Material.ENDER_PEARL, "&b&lZum Spieler TP", List.of("&7Führt &f/tp " + safeName + " &7aus."), false));
         inv.setItem(SLOT_ACT_7, this.guiItem(Material.NAME_TAG, "&c&lStatus / Bio löschen", List.of("&7Löscht die Profil-Statuszeile des Spielers."), false));
      } else if (isSelf) {
         boolean hidden = this.isBalanceHidden(targetId);
         inv.setItem(SLOT_ACT_1, this.guiItem(
            hidden ? Material.RED_DYE : Material.LIME_DYE,
            "&e&lPrivatsphäre: Kontostand",
            List.of("&7Aktuell: " + (hidden ? "&cPrivat (versteckt)" : "&aÖffentlich (sichtbar)"), "&e▸ Klicke zum Umschalten"),
            false
         ));
         inv.setItem(SLOT_ACT_2, this.guiItem(Material.DIAMOND_SWORD, "&c&lPvP umschalten", List.of("&7Führt &f/pvp &7aus."), false));
         inv.setItem(SLOT_ACT_3, this.guiItem(Material.CHEST_MINECART, "&a&lTägliche Belohnung", List.of("&7Öffnet &f/daily&7."), false));
         inv.setItem(SLOT_ACT_4, this.guiItem(Material.BOOK, "&b&lQuests öffnen", List.of("&7Öffnet &f/quests&7."), false));
         inv.setItem(SLOT_ACT_5, this.guiItem(Material.WRITABLE_BOOK, "&f&lStatus / Bio setzen", List.of("&7Klicke für Chat-Vorschlag &f/profil status <Text>"), false));
         inv.setItem(SLOT_ACT_6, this.guiItem(Material.COOKIE, "&6&lCookie-Upgrades", List.of("&7Öffnet deine Cookie-Clicker Upgrades."), false));
         inv.setItem(SLOT_ACT_7, this.guiItem(Material.GOLD_INGOT, "&6&lKopfgelder ansehen", List.of("&7Öffnet &f/bounty&7."), false));
      } else {
         inv.setItem(SLOT_ACT_1, this.guiItem(Material.EMERALD_BLOCK, "&a&lHandeln (/trade)", List.of("&7Sendet &e" + safeName + " &7eine Handelsanfrage."), false));
         inv.setItem(SLOT_ACT_2, this.guiItem(Material.DIAMOND_SWORD, "&c&lDuell (/duel)", List.of("&7Fordert &e" + safeName + " &7zum 1v1-Duell heraus."), false));
         inv.setItem(SLOT_ACT_3, this.guiItem(Material.ENDER_PEARL, "&d&lTPA senden", List.of("&7Sendet &e" + safeName + " &7eine TPA-Anfrage."), false));
         inv.setItem(SLOT_ACT_4, this.guiItem(Material.GOLD_NUGGET, "&e&lGeld senden (/pay)", List.of("&7Schlägt &f/pay " + safeName + " &7im Chat vor."), false));
         inv.setItem(SLOT_ACT_5, this.guiItem(Material.PAPER, "&b&lNachricht (/msg)", List.of("&7Schlägt &f/msg " + safeName + " &7im Chat vor."), false));
         inv.setItem(SLOT_ACT_6, this.guiItem(Material.WITHER_SKELETON_SKULL, "&6&lKopfgeld setzen", List.of("&7Schlägt &f/bounty set " + safeName + " 2.5k &7vor."), false));
      }

      if (this.hasFeaturePermission(viewer, ADMIN_PERMISSION)) {
         inv.setItem(SLOT_ADMIN_TOGGLE, this.guiItem(
            Material.COMMAND_BLOCK,
            effectiveAdmin ? "&a&lZur Spieler-Ansicht" : "&c&lZur Admin-Ansicht",
            List.of("&7Wechselt zwischen normalem Profil und Admin-Tools."),
            effectiveAdmin
         ));
      }
      inv.setItem(SLOT_CLOSE, this.guiItem(Material.BARRIER, "&c&lSchließen", List.of("&7Schließt das Profil-Menü."), false));
      inv.setItem(SLOT_REFRESH, this.guiItem(Material.COMPASS, "&e&lAktualisieren", List.of("&7Lädt alle Live-Werte neu."), false));

      viewer.openInventory(inv);
   }

   @EventHandler(priority = EventPriority.HIGH)
   public void onProfileGuiClick(InventoryClickEvent event) {
      if (!(event.getInventory().getHolder() instanceof ProfileGuiHolder holder)) {
         return;
      }
      event.setCancelled(true);
      if (!(event.getWhoClicked() instanceof Player viewer) || !viewer.getUniqueId().equals(holder.viewerId)) {
         return;
      }
      if (event.getClickedInventory() != event.getView().getTopInventory()) {
         return;
      }
      int slot = event.getRawSlot();
      boolean isSelf = viewer.getUniqueId().equals(holder.targetId);

      if (slot == SLOT_CLOSE) {
         viewer.closeInventory();
         return;
      }
      if (slot == SLOT_REFRESH) {
         this.openProfileGui(viewer, holder.targetId, holder.targetName, holder.adminMode);
         return;
      }
      if (slot == SLOT_ADMIN_TOGGLE && this.hasFeaturePermission(viewer, ADMIN_PERMISSION)) {
         this.openProfileGui(viewer, holder.targetId, holder.targetName, !holder.adminMode);
         return;
      }

      if (holder.adminMode && this.hasFeaturePermission(viewer, ADMIN_PERMISSION)) {
         switch (slot) {
            case SLOT_ACT_1 -> {
               viewer.closeInventory();
               viewer.performCommand("invsee " + holder.targetName);
            }
            case SLOT_ACT_2 -> {
               viewer.closeInventory();
               viewer.performCommand("ecsee " + holder.targetName);
            }
            case SLOT_ACT_3 -> {
               viewer.closeInventory();
               viewer.performCommand("bankadmin " + holder.targetName + " gui");
            }
            case SLOT_ACT_4 -> {
               viewer.performCommand("pvp " + holder.targetName);
               this.openProfileGui(viewer, holder.targetId, holder.targetName, true);
            }
            case SLOT_ACT_5 -> {
               BountyFeature bf = this.plugin.getBountyFeature();
               if (bf != null && bf.hasActiveBounty(holder.targetId)) {
                  boolean refund = event.isShiftClick();
                  bf.adminRemoveBounty(holder.targetId, refund);
                  this.send(viewer, refund
                     ? "&aKopfgeld auf &e" + holder.targetName + " &aentfernt & erstattet."
                     : "&aKopfgeld auf &e" + holder.targetName + " &aentfernt.");
                  viewer.playSound(viewer.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.2f);
                  this.openProfileGui(viewer, holder.targetId, holder.targetName, true);
               }
            }
            case SLOT_ACT_6 -> {
               viewer.closeInventory();
               viewer.performCommand("tp " + holder.targetName);
            }
            case SLOT_ACT_7 -> {
               ProfileMeta m = this.profiles.computeIfAbsent(holder.targetId, k -> this.defaultMeta(holder.targetName));
               m.status = "";
               this.saveDataAsync();
               this.send(viewer, this.formattedText("messages.admin-status-cleared", "&aProfil-Statuszeile von &e%player% &awurde gelöscht.", "%player%", holder.targetName));
               this.openProfileGui(viewer, holder.targetId, holder.targetName, true);
            }
            default -> {
            }
         }
         return;
      }

      if (isSelf) {
         switch (slot) {
            case SLOT_ACT_1 -> {
               ProfileMeta m = this.profiles.computeIfAbsent(viewer.getUniqueId(), k -> this.defaultMeta(viewer.getName()));
               m.hideBalance = !m.hideBalance;
               this.saveDataAsync();
               viewer.playSound(viewer.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
               this.openProfileGui(viewer, holder.targetId, holder.targetName, false);
            }
            case SLOT_ACT_2 -> {
               viewer.performCommand("pvp");
               this.openProfileGui(viewer, holder.targetId, holder.targetName, false);
            }
            case SLOT_ACT_3 -> {
               viewer.closeInventory();
               viewer.performCommand("daily");
            }
            case SLOT_ACT_4 -> {
               viewer.closeInventory();
               viewer.performCommand("quests");
            }
            case SLOT_ACT_5 -> {
               viewer.closeInventory();
               this.sendSuggestButton(viewer, "&aKlicke hier, um deine Profil-Statuszeile zu setzen:", "/profil status ");
            }
            case SLOT_ACT_6 -> {
               viewer.closeInventory();
               viewer.performCommand("cookies upgrades");
            }
            case SLOT_ACT_7 -> {
               viewer.closeInventory();
               viewer.performCommand("bounty");
            }
            default -> {
            }
         }
      } else {
         switch (slot) {
            case SLOT_ACT_1 -> {
               viewer.closeInventory();
               viewer.performCommand("trade " + holder.targetName);
            }
            case SLOT_ACT_2 -> {
               viewer.closeInventory();
               viewer.performCommand("duel " + holder.targetName);
            }
            case SLOT_ACT_3 -> {
               viewer.closeInventory();
               viewer.performCommand("tpa " + holder.targetName);
            }
            case SLOT_ACT_4 -> {
               viewer.closeInventory();
               this.sendSuggestButton(viewer, "&eKlicke hier, um &f" + holder.targetName + " &eGeld zu senden:", "/pay " + holder.targetName + " ");
            }
            case SLOT_ACT_5 -> {
               viewer.closeInventory();
               this.sendSuggestButton(viewer, "&bKlicke hier, um &f" + holder.targetName + " &beine Nachricht zu schreiben:", "/msg " + holder.targetName + " ");
            }
            case SLOT_ACT_6 -> {
               viewer.closeInventory();
               this.sendSuggestButton(viewer, "&6Klicke hier, um ein Kopfgeld auf &c" + holder.targetName + " &6zu setzen:", "/bounty set " + holder.targetName + " 2.5k");
            }
            default -> {
            }
         }
      }
   }

   @EventHandler(priority = EventPriority.HIGH)
   public void onProfileGuiDrag(InventoryDragEvent event) {
      if (event.getInventory().getHolder() instanceof ProfileGuiHolder) {
         event.setCancelled(true);
      }
   }

   private void sendSuggestButton(Player player, String prompt, String suggestedCommand) {
      Component msg = LegacyComponentSerializer.legacySection().deserialize(color(prompt + " &a&l[Befehl einfügen]"))
         .clickEvent(ClickEvent.suggestCommand(suggestedCommand))
         .hoverEvent(HoverEvent.showText(LegacyComponentSerializer.legacySection().deserialize(color("&7Fügt &f" + suggestedCommand + " &7in deine Chatzeile ein"))));
      player.sendMessage(msg);
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      String cmd = command.getName().toLowerCase(Locale.ROOT);
      if (cmd.equals("profiladmin")) {
         if (!this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
            return List.of();
         }
         if (args.length == 1) {
            List<String> opts = new ArrayList<>(List.of("open", "info", "status", "privacy", "reload"));
            opts.addAll(OfflinePlayerNames.suggest(sender, args[0]));
            return filterPrefix(opts, args[0]);
         }
         if (args.length == 2 && (args[0].equalsIgnoreCase("open") || args[0].equalsIgnoreCase("info")
            || args[0].equalsIgnoreCase("status") || args[0].equalsIgnoreCase("privacy"))) {
            return OfflinePlayerNames.suggest(sender, args[1]);
         }
         if (args.length == 3) {
            if (args[0].equalsIgnoreCase("status")) {
               return filterPrefix(List.of("clear", "set"), args[2]);
            }
            if (args[0].equalsIgnoreCase("privacy")) {
               return filterPrefix(List.of("show", "reset"), args[2]);
            }
         }
         return List.of();
      }

      if (args.length == 1) {
         List<String> opts = new ArrayList<>(List.of("status", "privacy"));
         opts.addAll(OfflinePlayerNames.suggest(sender, args[0]));
         return filterPrefix(opts, args[0]);
      }
      if (args.length == 2 && args[0].equalsIgnoreCase("status")) {
         return filterPrefix(List.of("clear"), args[1]);
      }
      return List.of();
   }

   // -------------------------------------------------------------------------
   // Helper Lookups
   // -------------------------------------------------------------------------

   private boolean hasUseAccess(CommandSender sender) {
      if (this.plugin.isPermissionExplicitlyDenied(sender, USE_PERMISSION)) {
         return false;
      }
      if (this.hasFeaturePermission(sender, USE_PERMISSION) || this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         return true;
      }
      return !sender.isPermissionSet(USE_PERMISSION);
   }

   private ItemStack buildActivityCard(
      UUID targetId,
      String onlineLabel,
      boolean isOnline,
      String lastSeenText,
      boolean showPlaytime,
      PlaytimeFeature.PlaytimeSummary ptSummary,
      boolean ptLoading
   ) {
      ParkourFeature pk = this.plugin.getParkourFeature();
      List<String> actLore = new ArrayList<>();
      actLore.add("&8&m----------------------------");
      actLore.add("&7Status: " + onlineLabel);
      if (shouldShowLastSeen(isOnline)) {
         actLore.add("&7Zuletzt online: &f" + lastSeenText);
      }
      if (showPlaytime) {
         if (ptSummary != null) {
            actLore.add("&7Spielzeit (PT): &b&l" + ptSummary.activePlaytime());
            actLore.add("&7Onlinezeit: &f" + ptSummary.onlineTime());
            actLore.add("&7Heute: &a" + ptSummary.today() + " &8│ &77T: &e" + ptSummary.last7Days());
            actLore.add("&7Mitglied seit: &f" + ptSummary.memberSince());
         } else if (ptLoading) {
            actLore.add("&7Spielzeit (PT): &eLädt...");
         } else {
            actLore.add("&7Spielzeit (PT): &8Keine Daten");
         }
      }
      if (pk != null && pk.isEnabled()) {
         int best = pk.getBestScore(targetId);
         int rank = pk.getRank(targetId, ParkourEngine.SortMode.BEST);
         actLore.add("&7Parkour-Rekord: &e" + best + " Sprünge" + (rank > 0 ? " &8(#" + rank + ")" : ""));
      }
      actLore.add("&8&m----------------------------");
      return this.guiItem(Material.CLOCK, "&e&lAktivität & Spielzeit", actLore, false);
   }

   private boolean isPlayerOnlineAnywhere(UUID uuid) {
      if (uuid == null) {
         return false;
      }
      Player local = Bukkit.getPlayer(uuid);
      if (local != null && local.isOnline()) {
         return true;
      }
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (mpb != null && mpb.isOnlineAnywhere(uuid)) {
         return true;
      }
      TeleportFeature tp = this.plugin.getTeleportFeature();
      if (tp != null) {
         var netTarget = tp.findCachedNetworkTarget(uuid);
         if (netTarget != null && netTarget.serverId() != null && !netTarget.serverId().isBlank()) {
            return true;
         }
      }
      return false;
   }

   private String resolveLastSeenText(UUID targetId, OfflinePlayer off) {
      ProfileMeta metaData = this.profiles.get(targetId);
      long ts = (metaData != null && metaData.lastSeenMs > 0L) ? metaData.lastSeenMs : 0L;
      if (ts <= 0L && off != null) {
         try {
            long paperLastSeen = off.getLastSeen();
            if (paperLastSeen > 0L) {
               ts = paperLastSeen;
            }
         } catch (Throwable ignored) {
            long legacyPlayed = off.getLastPlayed();
            if (legacyPlayed > 0L) {
               ts = legacyPlayed;
            }
         }
      }
      PlaytimeFeature pt = this.plugin.getPlaytimeFeature();
      ZoneId zone = pt != null ? pt.getTimeZone() : ZoneId.of("Europe/Berlin");
      return formatTimestamp(ts, zone);
   }

   private String resolveOnlineStatusLabel(UUID uuid) {
      Player local = Bukkit.getPlayer(uuid);
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (local != null && local.isOnline()) {
         String srv = (mpb != null && mpb.localServerLabel() != null && !mpb.localServerLabel().isBlank())
            ? mpb.localServerLabel()
            : local.getWorld().getName();
         return "&a● Online &8• &f" + srv;
      }
      if (mpb != null && mpb.isOnlineAnywhere(uuid)) {
         String srv = mpb.getOnlineServerLabel(uuid);
         return "&a● Online" + (srv != null && !srv.isBlank() ? " &8• &f" + srv : "");
      }
      TeleportFeature tp = this.plugin.getTeleportFeature();
      if (tp != null) {
         var netTarget = tp.findCachedNetworkTarget(uuid);
         if (netTarget != null && netTarget.serverId() != null && !netTarget.serverId().isBlank()) {
            return "&a● Online &8• &f" + netTarget.serverId();
         }
      }
      return "&7● Offline";
   }

   private String resolveLuckPermsGroup(UUID uuid) {
      try {
         net.luckperms.api.LuckPerms lp = net.luckperms.api.LuckPermsProvider.get();
         if (lp != null) {
            net.luckperms.api.model.user.User user = lp.getUserManager().getUser(uuid);
            if (user != null) {
               String prefix = user.getCachedData().getMetaData().getPrefix();
               if (prefix != null && !prefix.isBlank()) {
                  return prefix.trim();
               }
               String primary = user.getPrimaryGroup();
               if (primary != null && !primary.isBlank()) {
                  return primary;
               }
            }
         }
      } catch (Throwable ignored) {
      }
      return "Spieler";
   }

   private TargetRef resolveTarget(String input) {
      if (input == null || input.isBlank()) {
         return null;
      }
      String trimmed = input.trim();
      Player online = Bukkit.getPlayerExact(trimmed);
      if (online != null) {
         return new TargetRef(online.getUniqueId(), online.getName());
      }
      MySqlPlayerBridgeFeature mpb = this.plugin.getMySqlPlayerBridgeFeature();
      if (mpb != null) {
         var netOnline = mpb.findNetworkOnlineByName(trimmed);
         if (netOnline != null && netOnline.uuid() != null) {
            return new TargetRef(netOnline.uuid(), netOnline.name());
         }
      }
      OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(trimmed);
      if (cached != null && cached.getUniqueId() != null) {
         return new TargetRef(cached.getUniqueId(), cached.getName() != null ? cached.getName() : trimmed);
      }
      if (mpb != null) {
         UUID mpbId = mpb.resolveUuidByNameFromMpb(trimmed);
         if (mpbId != null) {
            String known = mpb.getCachedNetworkName(mpbId);
            return new TargetRef(mpbId, known != null ? known : trimmed);
         }
      }
      for (Map.Entry<UUID, ProfileMeta> entry : this.profiles.entrySet()) {
         if (trimmed.equalsIgnoreCase(entry.getValue().lastName)) {
            return new TargetRef(entry.getKey(), entry.getValue().lastName);
         }
      }
      return null;
   }

   @SuppressWarnings("deprecation")
   private ItemStack guiItem(Material mat, String name, List<String> lore, boolean glint) {
      ItemStack item = new ItemStack(mat);
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(color(name));
         if (lore != null && !lore.isEmpty()) {
            List<String> colored = new ArrayList<>(lore.size());
            for (String line : lore) {
               colored.add(color(line));
            }
            meta.setLore(colored);
         }
         if (glint) {
            meta.addEnchant(Enchantment.UNBREAKING, 1, true);
         }
         meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES);
         item.setItemMeta(meta);
      }
      return item;
   }

   private static List<String> filterPrefix(List<String> options, String prefix) {
      String low = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
      List<String> out = new ArrayList<>();
      for (String opt : options) {
         if (opt != null && opt.toLowerCase(Locale.ROOT).startsWith(low)) {
            out.add(opt);
         }
      }
      return out;
   }

   private String formattedText(String path, String fallback, String... replacements) {
      String text = this.config == null ? fallback : this.config.getString(path, fallback);
      if (text == null) {
         text = fallback == null ? "" : fallback;
      }
      for (int i = 0; i + 1 < replacements.length; i += 2) {
         if (replacements[i] != null) {
            text = text.replace(replacements[i], replacements[i + 1] == null ? "" : replacements[i + 1]);
         }
      }
      return text;
   }

   // -------------------------------------------------------------------------
   // Persistence (features/profil/profiles.yml)
   // -------------------------------------------------------------------------

   private ProfileMeta defaultMeta(String name) {
      ProfileMeta m = new ProfileMeta(name);
      m.hideBalance = this.config.getBoolean("settings.default-hide-balance", false);
      return m;
   }

   private synchronized void loadData() {
      this.profiles.clear();
      if (!this.dataFile.isFile()) {
         return;
      }
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(this.dataFile);
      ConfigurationSection sec = yaml.getConfigurationSection("profiles");
      if (sec == null) {
         return;
      }
      for (String key : sec.getKeys(false)) {
         try {
            UUID uuid = UUID.fromString(key);
            ConfigurationSection p = sec.getConfigurationSection(key);
            if (p != null) {
               ProfileMeta m = new ProfileMeta(p.getString("name", ""));
               m.status = p.getString("status", "");
               m.hideBalance = p.getBoolean("hide-balance", this.config.getBoolean("settings.default-hide-balance", false));
               m.lastSeenMs = p.getLong("last-seen", 0L);
               this.profiles.put(uuid, m);
            }
         } catch (IllegalArgumentException ignored) {
         }
      }
   }

   private void saveDataAsync() {
      if (!this.plugin.isEnabled()) {
         this.saveDataNow();
         return;
      }
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, this::saveDataNow);
   }

   private synchronized void saveDataNow() {
      YamlConfiguration yaml = new YamlConfiguration();
      for (Map.Entry<UUID, ProfileMeta> entry : this.profiles.entrySet()) {
         String base = "profiles." + entry.getKey();
         ProfileMeta m = entry.getValue();
         yaml.set(base + ".name", m.lastName);
         yaml.set(base + ".status", m.status);
         yaml.set(base + ".hide-balance", m.hideBalance);
         yaml.set(base + ".last-seen", m.lastSeenMs);
      }
      Path target = this.dataFile.toPath();
      Path parent = target.getParent();
      Path temp = null;
      try {
         if (parent != null) {
            Files.createDirectories(parent);
         }
         temp = Files.createTempFile(parent, "profiles-", ".tmp");
         yaml.save(temp.toFile());
         try (FileChannel ch = FileChannel.open(temp, StandardOpenOption.WRITE)) {
            ch.force(true);
         } catch (IOException ignored) {
         }
         try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
         } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
         }
      } catch (IOException ex) {
         this.plugin.getLogger().warning("[Profil] Daten konnten nicht gespeichert werden: " + ex.getMessage());
      } finally {
         if (temp != null) {
            try {
               Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
         }
      }
   }

   static final class ProfileMeta {
      volatile String lastName;
      volatile String status = "";
      volatile boolean hideBalance;
      volatile long lastSeenMs;

      ProfileMeta(String lastName) {
         this.lastName = lastName == null ? "" : lastName;
      }
   }

   private record TargetRef(UUID uuid, String name) {
   }
}
