package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.IOException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

/**
 * Konfigurierbarer Rangmarkt & Aufstiegs-Rangverwaltung (/rank):
 * - Nur EINE LuckPerms-Gruppe aus features/rank/config.yml gleichzeitig (nie doppelte Kauf-/Crate-Ränge)
 * - Ausschließlich Aufstieg (kein Abstieg durch Kauf oder Crate; Zurücksetzen nur per Admin-/lp-Befehl)
 * - Die Gruppe "default" sowie alle Team-/Sonstigen Gruppen (nicht in rank/config.yml) bleiben IMMER unangetastet
 * - /rank grant <Spieler> <Rang> für Crates & Admins (online & offline) inkl. automatischer Duplikat-Bereinigung
 */
public final class RankFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   private static final int MENU_SIZE = 27;
   private static final int RANK_ROW_START = 9;
   private static final int RANK_ROW_LENGTH = 9;
   private static final String DEFAULT_GROUP = "default";

   private final KristallFeature kristallFeature;
   private final Set<UUID> pendingPurchases = new HashSet<>();

   public enum UpgradeStatus {
      UPGRADE_ALLOWED,
      ALREADY_OWNED_OR_HIGHER,
      UNKNOWN_TARGET
   }

   public record RankUpgradeDecision(
      UpgradeStatus status,
      int currentHighestIndex,
      int targetIndex,
      String targetGroup,
      List<String> groupsToRemove
   ) {
   }

   public RankFeature(GreenAttackSystemPlugin plugin, KristallFeature kristallFeature) {
      super(plugin, "rank");
      this.kristallFeature = kristallFeature;
      if (ConfigDefaults.merge(plugin, this.config, "features/rank/config.yml", "ranks")) {
         this.save();
      }
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
   }

   /**
    * Reine, Bukkit-/LuckPerms-unabhängige Auswertung der Rang-Regeln:
    * - Es darf maximal EINE verwaltete Gruppe aus features/rank/config.yml gleichzeitig aktiv sein.
    * - "default" und alle nicht verwalteten Gruppen werden NIEMALS entfernt.
    * - Nur Aufstieg (targetIndex > currentHighestIndex) ist erlaubt; bei gleichem/niedrigerem Rang wird kein Abstieg
    *   ausgeführt, aber ggf. vorhandene niedrigere Duplikat-Ränge werden zur Bereinigung gemeldet.
    */
   public static RankUpgradeDecision evaluateUpgrade(
      List<String> orderedManagedGroups,
      Collection<String> currentUserGroups,
      String targetGroup
   ) {
      if (orderedManagedGroups == null || orderedManagedGroups.isEmpty() || targetGroup == null || targetGroup.isBlank()) {
         return new RankUpgradeDecision(UpgradeStatus.UNKNOWN_TARGET, -1, -1, null, List.of());
      }
      int targetIndex = -1;
      String canonicalTarget = null;
      for (int i = 0; i < orderedManagedGroups.size(); i++) {
         String g = orderedManagedGroups.get(i);
         if (g != null && !g.equalsIgnoreCase(DEFAULT_GROUP) && g.equalsIgnoreCase(targetGroup.trim())) {
            targetIndex = i;
            canonicalTarget = g;
            break;
         }
      }
      if (targetIndex < 0) {
         return new RankUpgradeDecision(UpgradeStatus.UNKNOWN_TARGET, -1, -1, null, List.of());
      }

      Set<String> userLower = new HashSet<>();
      if (currentUserGroups != null) {
         for (String g : currentUserGroups) {
            if (g != null && !g.isBlank()) {
               userLower.add(g.trim().toLowerCase(Locale.ROOT));
            }
         }
      }

      int highestIndex = -1;
      List<String> ownedManaged = new ArrayList<>();
      for (int i = 0; i < orderedManagedGroups.size(); i++) {
         String managed = orderedManagedGroups.get(i);
         if (managed == null || managed.isBlank() || managed.equalsIgnoreCase(DEFAULT_GROUP)) {
            continue;
         }
         if (userLower.contains(managed.toLowerCase(Locale.ROOT))) {
            ownedManaged.add(managed);
            highestIndex = i;
         }
      }

      if (highestIndex >= targetIndex) {
         // Bereits im Besitz oder höherer Rang: keinen Abstieg zulassen, aber doppelte niedrigere Ränge bereinigen
         String keepHighest = orderedManagedGroups.get(highestIndex);
         List<String> duplicatesToClean = new ArrayList<>();
         for (String owned : ownedManaged) {
            if (!owned.equalsIgnoreCase(keepHighest) && !owned.equalsIgnoreCase(DEFAULT_GROUP)) {
               duplicatesToClean.add(owned);
            }
         }
         return new RankUpgradeDecision(UpgradeStatus.ALREADY_OWNED_OR_HIGHER, highestIndex, targetIndex, canonicalTarget, duplicatesToClean);
      }

      // Aufstieg erlaubt: alle bisherigen verwalteten Ränge (niemals default!) entfernen
      List<String> toRemove = new ArrayList<>();
      for (String owned : ownedManaged) {
         if (!owned.equalsIgnoreCase(canonicalTarget) && !owned.equalsIgnoreCase(DEFAULT_GROUP)) {
            toRemove.add(owned);
         }
      }
      return new RankUpgradeDecision(UpgradeStatus.UPGRADE_ALLOWED, highestIndex, targetIndex, canonicalTarget, toRemove);
   }

   /**
    * Prüft für externe Integrationen (z. B. GreenAttack-Aushilfe Crates), ob eine Gruppe ein in
    * features/rank/config.yml verwalteter Rang ist (niemals "default").
    */
   public boolean isManagedRankGroup(String groupOrKey) {
      if (!this.isEnabled() || groupOrKey == null || groupOrKey.isBlank()) {
         return false;
      }
      String needle = groupOrKey.trim();
      if (needle.equalsIgnoreCase(DEFAULT_GROUP)) {
         return false;
      }
      for (RankOffer offer : this.loadOffers()) {
         if (offer.group().equalsIgnoreCase(needle) || offer.key().equalsIgnoreCase(needle)) {
            return true;
         }
      }
      return false;
   }

   /** Liefert alle verwalteten LuckPerms-Gruppennamen in aufsteigender Rang-Reihenfolge. */
   public List<String> getManagedRankGroups() {
      List<String> out = new ArrayList<>();
      for (RankOffer offer : this.loadOffers()) {
         if (!offer.group().equalsIgnoreCase(DEFAULT_GROUP)) {
            out.add(offer.group());
         }
      }
      return out;
   }

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDer Rangmarkt ist deaktiviert.");
         return true;
      }

      String adminPerm = this.config.getString("permissions.admin", "system.rank");
      if (args.length >= 1) {
         String sub = args[0].toLowerCase(Locale.ROOT);
         if (sub.equals("reload")) {
            if (!this.hasFeaturePermission(sender, adminPerm)) {
               this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
               return true;
            }
            this.reload();
            if (ConfigDefaults.merge(this.plugin, this.config, "features/rank/config.yml", "ranks")) {
               this.save();
            }
            this.sendPath(sender, "messages.reloaded", "&aDer Rangmarkt wurde neu geladen.");
            return true;
         }
         if (sub.equals("grant") || sub.equals("give") || sub.equals("upgrade")) {
            if (!this.hasFeaturePermission(sender, adminPerm)) {
               this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
               return true;
            }
            if (args.length < 3) {
               this.send(sender, "&7Verwendung: &f/rank grant <Spieler> <Rang>");
               return true;
            }
            this.handleGrantCommand(sender, args[1], args[2]);
            return true;
         }
         if (sub.equals("cleanup") || sub.equals("clean")) {
            if (!this.hasFeaturePermission(sender, adminPerm)) {
               this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
               return true;
            }
            Player target = args.length >= 2 ? Bukkit.getPlayerExact(args[1]) : (sender instanceof Player p ? p : null);
            if (target == null) {
               this.send(sender, "&cSpieler nicht online. &7Verwendung: &f/rank cleanup <Spieler>");
               return true;
            }
            this.cleanupDuplicateManagedRanks(target, sender);
            return true;
         }
         this.sendPath(sender, "messages.usage", "&7Verwendung: &f/rank &8| &7Admin: &f/rank <reload|grant <Spieler> <Rang>|cleanup [Spieler]>");
         return true;
      }

      if (sender instanceof Player player) {
         if (!this.hasFeaturePermission(player, this.config.getString("permissions.use", "system.rank.use"))) {
            this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
            return true;
         }
         this.openMenu(player);
         return true;
      } else {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      String adminPerm = this.config.getString("permissions.admin", "system.rank");
      if (!this.hasFeaturePermission(sender, adminPerm)) {
         return List.of();
      }
      String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
      List<String> out = new ArrayList<>();
      if (args.length == 1) {
         out.addAll(List.of("reload", "grant", "cleanup"));
      } else if (args.length == 2 && (args[0].equalsIgnoreCase("grant") || args[0].equalsIgnoreCase("give")
         || args[0].equalsIgnoreCase("upgrade") || args[0].equalsIgnoreCase("cleanup") || args[0].equalsIgnoreCase("clean"))) {
         for (Player online : Bukkit.getOnlinePlayers()) {
            out.add(online.getName());
         }
      } else if (args.length == 3 && (args[0].equalsIgnoreCase("grant") || args[0].equalsIgnoreCase("give") || args[0].equalsIgnoreCase("upgrade"))) {
         for (RankOffer offer : this.loadOffers()) {
            out.add(offer.group());
         }
      }
      out.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(prefix));
      return out;
   }

   // ------------------------------------------------------------------ /rank grant <Spieler> <Rang> (Crates & Admins)

   private void handleGrantCommand(CommandSender sender, String targetArg, String rankArg) {
      List<RankOffer> offers = this.loadOffers();
      RankOffer selected = this.findOfferByKeyOrGroup(offers, rankArg);
      if (selected == null) {
         this.send(sender, "&cUnbekannter Rang: &e" + rankArg + " &8(nur Ränge aus features/rank/config.yml erlaubt)");
         return;
      }

      Player onlineTarget = Bukkit.getPlayerExact(targetArg);
      UUID targetUuid;
      String targetName;
      if (onlineTarget != null) {
         targetUuid = onlineTarget.getUniqueId();
         targetName = onlineTarget.getName();
      } else {
         UUID parsed = tryParseUuid(targetArg);
         if (parsed != null) {
            targetUuid = parsed;
            OfflinePlayer op = Bukkit.getOfflinePlayer(parsed);
            targetName = op.getName() != null ? op.getName() : targetArg;
         } else {
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(targetArg);
            if (cached == null || cached.getUniqueId() == null) {
               this.send(sender, "&cSpieler &e" + targetArg + " &cwurde nicht gefunden.");
               return;
            }
            targetUuid = cached.getUniqueId();
            targetName = cached.getName() != null ? cached.getName() : targetArg;
         }
      }

      this.grantRankUpgrade(targetUuid, targetName, selected, offers, sender);
   }

   private void grantRankUpgrade(UUID targetUuid, String targetName, RankOffer selected, List<RankOffer> offers, CommandSender feedbackSender) {
      Plugin luckPermsPlugin = this.plugin.getServer().getPluginManager().getPlugin("LuckPerms");
      if (luckPermsPlugin == null || !luckPermsPlugin.isEnabled()) {
         this.sendPath(feedbackSender, "messages.luckperms-unavailable", "&cLuckPerms ist nicht verfügbar.");
         return;
      }

      try {
         ClassLoader loader = luckPermsPlugin.getClass().getClassLoader();
         Class<?> providerClass = Class.forName("net.luckperms.api.LuckPermsProvider", true, loader);
         Object api = providerClass.getMethod("get").invoke(null);
         Object groupManager = invoke(api, "getGroupManager");
         Object userManager = invoke(api, "getUserManager");

         List<String> resolvedGroups = this.resolveAllOfferGroups(groupManager, offers, selected);

         Object loadedUser = invoke(userManager, "getUser", targetUuid);
         CompletionStage<?> userStage;
         if (loadedUser != null) {
            userStage = CompletableFuture.completedFuture(loadedUser);
         } else {
            Object stageObj = invoke(userManager, "loadUser", targetUuid);
            if (!(stageObj instanceof CompletionStage<?> cs)) {
               this.send(feedbackSender, "&cLuckPerms-Profil von &e" + targetName + " &ckonnte nicht geladen werden.");
               return;
            }
            userStage = cs;
         }

         userStage.whenComplete((userObj, loadErr) -> {
            if (!this.plugin.isEnabled()) {
               return;
            }
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               if (loadErr != null || userObj == null) {
                  this.send(feedbackSender, "&cLuckPerms-Profil von &e" + targetName + " &ckonnte nicht geladen werden.");
                  return;
               }
               this.executeGrantOnLoadedUser(loader, userManager, userObj, targetUuid, targetName, selected, offers, resolvedGroups, feedbackSender);
            });
         });
      } catch (RankPurchaseException ex) {
         this.send(feedbackSender, ex.getMessage());
      } catch (ReflectiveOperationException | RuntimeException ex) {
         this.plugin.getLogger().warning("LuckPerms-Rangvergabe für " + targetName + " fehlgeschlagen: " + ex.getMessage());
         this.send(feedbackSender, "&cRangvergabe für &e" + targetName + " &cfehlgeschlagen.");
      }
   }

   private void executeGrantOnLoadedUser(
      ClassLoader loader,
      Object userManager,
      Object user,
      UUID targetUuid,
      String targetName,
      RankOffer selected,
      List<RankOffer> offers,
      List<String> resolvedGroups,
      CommandSender feedbackSender
   ) {
      try {
         Object data = invoke(user, "data");
         if (!(invoke(data, "toCollection") instanceof Collection<?> existingNodes)) {
            this.send(feedbackSender, "&cLuckPerms lieferte keine lesbare Gruppenliste.");
            return;
         }

         Set<String> currentGroupNames = this.extractActiveGroupNames(loader, existingNodes);
         int selectedIndex = offers.indexOf(selected);
         String targetResolvedGroup = resolvedGroups.get(selectedIndex);
         RankUpgradeDecision decision = evaluateUpgrade(resolvedGroups, currentGroupNames, targetResolvedGroup);
         Player onlineTarget = Bukkit.getPlayer(targetUuid);

         if (decision.status() == UpgradeStatus.ALREADY_OWNED_OR_HIGHER) {
            RankOffer currentOffer = decision.currentHighestIndex() >= 0 && decision.currentHighestIndex() < offers.size()
               ? offers.get(decision.currentHighestIndex()) : selected;

            // Falls aus früheren Ziehungen noch doppelte niedrigere Ränge vorhanden sind, automatisch bereinigen
            if (!decision.groupsToRemove().isEmpty()) {
               List<Object> dupNodes = this.collectMatchingNodes(loader, existingNodes, decision.groupsToRemove());
               if (!dupNodes.isEmpty()) {
                  this.ensurePrimaryGroupSafe(loader, user, data, decision.groupsToRemove());
                  for (Object n : dupNodes) {
                     invoke(data, "remove", n);
                  }
                  invoke(userManager, "saveUser", user);
               }
            }

            if (onlineTarget != null && onlineTarget.isOnline()) {
               String playerMsg = this.config.getString(
                  "messages.grant-already-higher",
                  "&eDu besitzt bereits den Rang &f%current_rank% &8(Rang &7%rank% &8wurde nicht vergeben)&e."
               )
                  .replace("%current_rank%", currentOffer.plainName())
                  .replace("%rank%", selected.plainName());
               this.send(onlineTarget, playerMsg);
            }
            if (feedbackSender != null && (onlineTarget == null || !feedbackSender.equals(onlineTarget))) {
               this.send(feedbackSender, "&e" + targetName + " &7besitzt bereits &f" + currentOffer.plainName()
                  + " &8(kein Abstieg auf " + selected.plainName() + ")&7.");
            }
            return;
         }

         if (decision.status() != UpgradeStatus.UPGRADE_ALLOWED) {
            this.send(feedbackSender, "&cRang &e" + selected.plainName() + " &ckonnte nicht vergeben werden.");
            return;
         }

         List<Object> nodesToRemove = this.collectMatchingNodes(loader, existingNodes, decision.groupsToRemove());
         Object targetNode = createInheritanceNode(loader, targetResolvedGroup);
         RankPlan plan = new RankPlan(loader, userManager, user, data, nodesToRemove, decision.groupsToRemove(), targetNode);
         plan.apply();
         plan.save().whenComplete((ignored, err) -> {
            if (!this.plugin.isEnabled()) {
               return;
            }
            Bukkit.getScheduler().runTask(this.plugin, () -> {
               if (err != null) {
                  this.plugin.getLogger().severe("LuckPerms-Speichern bei /rank grant für " + targetName + " fehlgeschlagen: " + err.getMessage());
                  if (feedbackSender != null) {
                     this.send(feedbackSender, "&cSpeichern des Rangs für &e" + targetName + " &cfehlgeschlagen.");
                  }
                  return;
               }
               Player onlineNow = Bukkit.getPlayer(targetUuid);
               RankOffer prevOffer = decision.currentHighestIndex() >= 0 && decision.currentHighestIndex() < offers.size()
                  ? offers.get(decision.currentHighestIndex()) : null;
               if (onlineNow != null && onlineNow.isOnline()) {
                  if (prevOffer != null) {
                     this.send(onlineNow, this.config.getString(
                        "messages.grant-upgraded",
                        "&aDein Rang wurde von &f%old_rank% &aauf &f%rank% &aaufgewertet!"
                     ).replace("%old_rank%", prevOffer.plainName()).replace("%rank%", selected.plainName()));
                  } else {
                     this.send(onlineNow, this.config.getString(
                        "messages.grant-success",
                        "&aDu hast den Rang &f%rank% &aerhalten!"
                     ).replace("%rank%", selected.plainName()));
                  }
               }
               if (feedbackSender != null && (onlineNow == null || !feedbackSender.equals(onlineNow))) {
                  this.send(feedbackSender, "&aRang &f" + selected.plainName() + " &afür &e" + targetName + " &avergeben"
                     + (prevOffer != null ? " &8(vorheriger Rang " + prevOffer.plainName() + " entfernt)" : "") + "&a.");
               }
            });
         });
      } catch (ReflectiveOperationException | RuntimeException ex) {
         this.plugin.getLogger().warning("Rangvergabe für " + targetName + " fehlgeschlagen: " + ex.getMessage());
         if (feedbackSender != null) {
            this.send(feedbackSender, "&cRangvergabe fehlgeschlagen: " + ex.getMessage());
         }
      }
   }

   // ------------------------------------------------------------------ Automatische Duplikat-Bereinigung beim Join

   @EventHandler(priority = EventPriority.MONITOR)
   public void onPlayerJoin(PlayerJoinEvent event) {
      if (!this.isEnabled() || !this.config.getBoolean("enforce-single-rank-on-join", true)) {
         return;
      }
      Player player = event.getPlayer();
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (this.isEnabled() && player.isOnline()) {
            this.cleanupDuplicateManagedRanks(player, null);
         }
      }, 40L);
   }

   private void cleanupDuplicateManagedRanks(Player player, CommandSender feedbackSender) {
      Plugin luckPermsPlugin = this.plugin.getServer().getPluginManager().getPlugin("LuckPerms");
      if (luckPermsPlugin == null || !luckPermsPlugin.isEnabled()) {
         if (feedbackSender != null) {
            this.sendPath(feedbackSender, "messages.luckperms-unavailable", "&cLuckPerms ist nicht verfügbar.");
         }
         return;
      }
      List<RankOffer> offers = this.loadOffers();
      if (offers.size() < 2) {
         return;
      }
      try {
         ClassLoader loader = luckPermsPlugin.getClass().getClassLoader();
         Class<?> providerClass = Class.forName("net.luckperms.api.LuckPermsProvider", true, loader);
         Object api = providerClass.getMethod("get").invoke(null);
         Object groupManager = invoke(api, "getGroupManager");
         Object userManager = invoke(api, "getUserManager");
         Object user = invoke(userManager, "getUser", player.getUniqueId());
         if (user == null) {
            return;
         }
         Object data = invoke(user, "data");
         if (!(invoke(data, "toCollection") instanceof Collection<?> existingNodes)) {
            return;
         }

         List<String> resolvedGroups = new ArrayList<>(offers.size());
         for (RankOffer offer : offers) {
            String resolved = resolveGroupName(groupManager, offer.group());
            resolvedGroups.add(resolved == null ? offer.group() : resolved);
         }

         Set<String> activeGroups = this.extractActiveGroupNames(loader, existingNodes);
         // Prüfen gegen niedrigsten Rang: evaluateUpgrade gibt in groupsToRemove alle doppelten niedrigeren Ränge zurück
         RankUpgradeDecision check = evaluateUpgrade(resolvedGroups, activeGroups, resolvedGroups.get(0));
         if (check.groupsToRemove().isEmpty()) {
            if (feedbackSender != null) {
               this.send(feedbackSender, "&a" + player.getName() + " &7hat keine doppelten Ränge aus &frank/config.yml&7.");
            }
            return;
         }

         List<Object> dupNodes = this.collectMatchingNodes(loader, existingNodes, check.groupsToRemove());
         if (dupNodes.isEmpty()) {
            return;
         }
         this.ensurePrimaryGroupSafe(loader, user, data, check.groupsToRemove());
         for (Object n : dupNodes) {
            invoke(data, "remove", n);
         }
         invoke(userManager, "saveUser", user);
         String kept = check.currentHighestIndex() >= 0 && check.currentHighestIndex() < offers.size()
            ? offers.get(check.currentHighestIndex()).plainName() : "?";
         this.plugin.getLogger().info("[Rank] Doppelte niedrigere Ränge für " + player.getName()
            + " bereinigt (entfernt: " + String.join(", ", check.groupsToRemove()) + "; behalten: " + kept + ").");
         if (feedbackSender != null) {
            this.send(feedbackSender, "&aDoppelte Ränge für &e" + player.getName() + " &abereinigt &8(entfernt: &f"
               + String.join(", ", check.groupsToRemove()) + "&8, behalten: &a" + kept + "&8)&a.");
         }
      } catch (ReflectiveOperationException | RuntimeException ex) {
         this.plugin.getLogger().warning("[Rank] Duplikat-Prüfung für " + player.getName() + " fehlgeschlagen: " + ex.getMessage());
      }
   }

   // ------------------------------------------------------------------ /rank GUI

   private void openMenu(Player player) {
      this.openMenu(player, 0);
   }

   private void openMenu(Player player, int requestedPage) {
      if (this.kristallFeature == null || !this.kristallFeature.isEnabled()) {
         this.sendPath(player, "messages.kristall-missing", "&cDas Kristall-System ist derzeit nicht verfügbar.");
         return;
      }
      RankMenuHolder holder = new RankMenuHolder();
      String title = color(this.config.getString("menu.title", "&8Rangmarkt"));
      Inventory inventory = Bukkit.createInventory(holder, MENU_SIZE, title);
      holder.inventory = inventory;
      List<RankOffer> offers = this.loadOffers();
      int currentRankIndex = this.detectCurrentHighestRankIndex(player, offers);
      int pageCount = Math.max(1, (offers.size() + RANK_ROW_LENGTH - 1) / RANK_ROW_LENGTH);
      holder.page = Math.max(0, Math.min(requestedPage, pageCount - 1));
      ItemStack filler = this.createItem(this.config.getString("menu.filler-material", "GRAY_STAINED_GLASS_PANE"), "&7 ", List.of(), false);

      for (int slot = 0; slot < MENU_SIZE; slot++) {
         inventory.setItem(slot, filler.clone());
      }

      List<String> balanceLore = new ArrayList<>();
      balanceLore.add("&7Kontostand: &b" + compactAmount(this.kristallFeature.getBalance(player.getUniqueId())) + " Kristalle");
      if (currentRankIndex >= 0 && currentRankIndex < offers.size()) {
         balanceLore.add("&7Aktueller Rang: &f" + offers.get(currentRankIndex).plainName());
      } else {
         balanceLore.add("&7Aktueller Rang: &7Standard (default)");
      }
      if (pageCount > 1) {
         balanceLore.add("&7Seite &f" + (holder.page + 1) + "&7/&f" + pageCount);
      }
      inventory.setItem(
         4,
         this.createItem(
            "EMERALD",
            this.config.getString("menu.balance-name", "&aDeine Kristalle"),
            balanceLore,
            false
         )
      );

      int pageFirstOffer = holder.page * RANK_ROW_LENGTH;
      List<RankOffer> pageOffers = offers.subList(pageFirstOffer, Math.min(pageFirstOffer + RANK_ROW_LENGTH, offers.size()));
      int firstSlot = RANK_ROW_START + Math.max(0, (RANK_ROW_LENGTH - pageOffers.size()) / 2);
      for (int index = 0; index < pageOffers.size(); index++) {
         int globalIndex = pageFirstOffer + index;
         RankOffer offer = pageOffers.get(index);
         List<String> lore = new ArrayList<>();
         lore.add("&7Preis: &b" + compactAmount(offer.price()) + " Kristalle");
         lore.add(" ");
         boolean glint = false;
         if (globalIndex == currentRankIndex) {
            lore.add("&a✔ Dein aktueller Rang");
            glint = true;
         } else if (currentRankIndex > globalIndex) {
            lore.add("&8✔ Bereits übertroffen");
            lore.add("&7Du besitzt bereits einen höheren Rang.");
         } else if (currentRankIndex >= 0) {
            lore.add(this.config.getString("menu.upgrade-hint", "&eKlicke zum Upgraden"));
            lore.add("&8(ersetzt deinen bisherigen Rang)");
         } else {
            lore.add(this.config.getString("menu.purchase-hint", "&eKlicke zum Kaufen"));
         }
         int slot = firstSlot + index;
         holder.offersBySlot.put(slot, offer);
         inventory.setItem(slot, this.createItem(offer.material(), offer.displayName(), lore, glint));
      }

      if (holder.page > 0) {
         inventory.setItem(18, this.createItem("ARROW", "&eVorherige Seite", List.of("&7Klicke für die vorherigen Ränge."), false));
      }
      if (holder.page + 1 < pageCount) {
         inventory.setItem(26, this.createItem("ARROW", "&eNächste Seite", List.of("&7Klicke für weitere Ränge."), false));
      }
      inventory.setItem(22, this.createItem("BARRIER", "&cSchließen", List.of("&7Klicke, um das Menü zu schließen."), false));
      player.openInventory(inventory);
   }

   private int detectCurrentHighestRankIndex(Player player, List<RankOffer> offers) {
      if (player == null || offers.isEmpty()) {
         return -1;
      }
      Plugin luckPermsPlugin = this.plugin.getServer().getPluginManager().getPlugin("LuckPerms");
      if (luckPermsPlugin == null || !luckPermsPlugin.isEnabled()) {
         return -1;
      }
      try {
         ClassLoader loader = luckPermsPlugin.getClass().getClassLoader();
         Class<?> providerClass = Class.forName("net.luckperms.api.LuckPermsProvider", true, loader);
         Object api = providerClass.getMethod("get").invoke(null);
         Object groupManager = invoke(api, "getGroupManager");
         Object userManager = invoke(api, "getUserManager");
         Object user = invoke(userManager, "getUser", player.getUniqueId());
         if (user == null) {
            return -1;
         }
         Object data = invoke(user, "data");
         if (!(invoke(data, "toCollection") instanceof Collection<?> existingNodes)) {
            return -1;
         }
         List<String> resolvedGroups = new ArrayList<>(offers.size());
         for (RankOffer offer : offers) {
            String resolved = resolveGroupName(groupManager, offer.group());
            resolvedGroups.add(resolved == null ? offer.group() : resolved);
         }
         Set<String> active = this.extractActiveGroupNames(loader, existingNodes);
         RankUpgradeDecision decision = evaluateUpgrade(resolvedGroups, active, resolvedGroups.get(0));
         return decision.currentHighestIndex();
      } catch (Throwable ignored) {
         return -1;
      }
   }

   @EventHandler
   public void onMenuClick(InventoryClickEvent event) {
      if (event.getView().getTopInventory().getHolder() instanceof RankMenuHolder holder) {
         event.setCancelled(true);
         if (event.getWhoClicked() instanceof Player player) {
            if (!this.isEnabled() || !this.hasFeaturePermission(player, this.config.getString("permissions.use", "system.rank.use"))) {
               player.closeInventory();
               return;
            }
            if (event.getClickedInventory() != null && event.getClickedInventory().equals(event.getView().getTopInventory())) {
               int slot = event.getRawSlot();
               if (slot == 22) {
                  player.closeInventory();
               } else if (slot == 18 && holder.page > 0) {
                  this.openMenu(player, holder.page - 1);
               } else if (slot == 26) {
                  List<RankOffer> offers = this.loadOffers();
                  if ((holder.page + 1) * RANK_ROW_LENGTH < offers.size()) {
                     this.openMenu(player, holder.page + 1);
                  }
               } else {
                  RankOffer offer = holder.offersBySlot.get(slot);
                  if (offer != null) {
                     List<RankOffer> offers = this.loadOffers();
                     RankOffer currentOffer = offers.stream().filter(current -> current.key().equals(offer.key())).findFirst().orElse(null);
                     if (currentOffer != null) {
                        this.purchase(player, currentOffer, offers);
                     }
                  }
               }
            }
         }
      }
   }

   @EventHandler
   public void onMenuDrag(InventoryDragEvent event) {
      if (event.getView().getTopInventory().getHolder() instanceof RankMenuHolder) {
         event.setCancelled(true);
      }
   }

   // ------------------------------------------------------------------ Kaufabwicklung (/rank)

   private void purchase(Player player, RankOffer offer, List<RankOffer> offers) {
      UUID playerId = player.getUniqueId();
      if (this.kristallFeature == null || !this.kristallFeature.isEnabled()) {
         this.sendPath(player, "messages.kristall-missing", "&cDas Kristall-System ist derzeit nicht verfügbar.");
         player.closeInventory();
         return;
      }
      if (!this.hasFeaturePermission(player, this.config.getString("permissions.use", "system.rank.use"))) {
         this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
         player.closeInventory();
      } else if (!this.pendingPurchases.add(playerId)) {
         this.sendPath(player, "messages.purchase-pending", "&eDein Rangkauf wird bereits verarbeitet.");
      } else {
         RankPlan plan;
         try {
            plan = this.prepareRankPlan(player, offer, offers);
         } catch (RankPurchaseException exception) {
            this.pendingPurchases.remove(playerId);
            if (exception.groupName() != null) {
               String message = this.config.getString(exception.messagePath(), exception.getMessage());
               if (message.contains("%group%")) {
                  message = message.replace("%group%", exception.groupName());
               } else {
                  message = message + " &7(" + exception.groupName() + ")";
               }
               this.send(player, message);
            } else {
               this.sendPath(player, exception.messagePath(), exception.getMessage());
            }
            return;
         } catch (ReflectiveOperationException | RuntimeException exception) {
            this.pendingPurchases.remove(playerId);
            this.plugin.getLogger().warning("LuckPerms-Rangprüfung für " + player.getName() + " ist fehlgeschlagen: " + exception.getMessage());
            this.sendPath(player, "messages.rank-check-failed", "&cDer Rang konnte nicht geprüft werden. Es wurden keine Kristalle abgezogen.");
            return;
         }

         try {
            if (!this.kristallFeature.withdrawBalance(playerId, offer.price())) {
               this.pendingPurchases.remove(playerId);
               this.send(
                  player,
                  this.config
                     .getString("messages.not-enough", "&cDu hast nicht genug Kristalle. &7Dein Kontostand: &b%balance%")
                     .replace("%balance%", compactAmount(this.kristallFeature.getBalance(playerId)))
               );
               return;
            }
         } catch (IOException | ArithmeticException exception) {
            this.pendingPurchases.remove(playerId);
            this.plugin.getLogger().severe("Kristallabbuchung für " + player.getName() + " fehlgeschlagen: " + exception.getMessage());
            this.sendPath(player, "messages.crystal-save-failed", "&cDein Kristallkonto konnte nicht gespeichert werden.");
            return;
         }

         try {
            plan.apply();
            CompletionStage<?> save = plan.save();
            save.whenComplete((ignored, failure) -> {
               if (!this.plugin.isEnabled()) {
                  this.pendingPurchases.remove(playerId);
                  if (failure != null) {
                     this.rollbackAndRefund(player, plan, offer);
                  }
                  return;
               }
               Bukkit.getScheduler().runTask(this.plugin, () -> {
                  this.pendingPurchases.remove(playerId);
                  if (failure == null) {
                     if (player.isOnline()) {
                        this.send(
                           player,
                           this.config
                              .getString("messages.purchase-success", "&aDu hast den Rang &f%rank% &afür &b%price% Kristalle &agekauft.")
                              .replace("%rank%", offer.plainName())
                              .replace("%price%", compactAmount(offer.price()))
                        );
                        player.closeInventory();
                     }
                  } else {
                     this.rollbackAndRefund(player, plan, offer);
                  }
               });
            });
         } catch (ReflectiveOperationException | RuntimeException exception) {
            this.pendingPurchases.remove(playerId);
            this.plugin.getLogger().severe("Rangänderung für " + player.getName() + " konnte nicht gespeichert werden: " + exception.getMessage());

            try {
               plan.rollback();
            } catch (RuntimeException rollbackFailure) {
               this.plugin
                  .getLogger()
                  .severe("LuckPerms-Ranggruppen konnten für " + player.getName() + " nicht vollständig zurückgesetzt werden: " + rollbackFailure.getMessage());
            } finally {
               this.refund(player, offer);
            }

            this.sendPath(player, "messages.purchase-failed", "&cDer Rangkauf ist fehlgeschlagen. Kristalle wurden erstattet.");
         }
      }
   }

   private void rollbackAndRefund(Player player, RankPlan plan, RankOffer offer) {
      this.plugin
         .getLogger()
         .severe(
            "LuckPerms konnte den Rang von "
               + player.getName()
               + " nicht speichern; GreenAttack setzt die Rang-Eltern-Gruppe zurück und erstattet die Kristalle."
         );

      try {
         plan.rollback();
      } catch (RuntimeException rollbackFailure) {
         this.plugin
            .getLogger()
            .severe("LuckPerms-Ranggruppen konnten für " + player.getName() + " nicht vollständig zurückgesetzt werden: " + rollbackFailure.getMessage());
      }

      try {
         plan.save()
            .whenComplete(
               (ignored, rollbackFailure) -> {
                  if (rollbackFailure != null) {
                     this.plugin
                        .getLogger()
                        .severe("Zurücksetzen der Rang-Eltern-Gruppe für " + player.getName() + " fehlgeschlagen: " + rollbackFailure.getMessage());
                  }
               }
            );
      } catch (ReflectiveOperationException | RuntimeException rollbackFailure) {
         this.plugin.getLogger().severe("Zurücksetzen der Rang-Eltern-Gruppe für " + player.getName() + " fehlgeschlagen: " + rollbackFailure.getMessage());
      }

      this.refund(player, offer);
      this.sendPath(player, "messages.purchase-failed", "&cDer Rangkauf ist fehlgeschlagen. Kristalle wurden erstattet.");
   }

   private void refund(Player player, RankOffer offer) {
      try {
         this.kristallFeature.depositBalance(player.getUniqueId(), offer.price());
      } catch (IOException | ArithmeticException refundFailure) {
         this.plugin
            .getLogger()
            .severe("Kristallerstattung für " + player.getName() + " fehlgeschlagen: " + refundFailure.getMessage() + ". Bitte das Konto manuell prüfen.");
         this.sendPath(player, "messages.refund-failed", "&cDie Erstattung ist fehlgeschlagen. Bitte wende dich an ein Teammitglied.");
      }
   }

   private RankPlan prepareRankPlan(Player player, RankOffer selected, List<RankOffer> offers) throws ReflectiveOperationException, RankPurchaseException {
      Plugin luckPermsPlugin = this.plugin.getServer().getPluginManager().getPlugin("LuckPerms");
      if (luckPermsPlugin == null || !luckPermsPlugin.isEnabled()) {
         throw new RankPurchaseException("messages.luckperms-unavailable", "&cLuckPerms ist nicht verfügbar. Es wurden keine Kristalle abgezogen.");
      }

      ClassLoader loader = luckPermsPlugin.getClass().getClassLoader();
      Class<?> providerClass = Class.forName("net.luckperms.api.LuckPermsProvider", true, loader);
      Object api = providerClass.getMethod("get").invoke(null);
      Object groupManager = invoke(api, "getGroupManager");
      List<String> resolvedGroupNames = this.resolveAllOfferGroups(groupManager, offers, selected);

      Object userManager = invoke(api, "getUserManager");
      Object user = invoke(userManager, "getUser", player.getUniqueId());
      if (user == null) {
         throw new RankPurchaseException(
            "messages.user-unavailable", "&cDein LuckPerms-Profil ist noch nicht geladen. Es wurden keine Kristalle abgezogen."
         );
      }

      Object data = invoke(user, "data");
      if (!(invoke(data, "toCollection") instanceof Collection<?> existingNodes)) {
         throw new ReflectiveOperationException("LuckPerms lieferte keine lesbare Gruppenliste.");
      }

      Set<String> activeGroupNames = this.extractActiveGroupNames(loader, existingNodes);
      int selectedIndex = offers.indexOf(selected);
      String targetResolvedGroup = resolvedGroupNames.get(selectedIndex);
      RankUpgradeDecision decision = evaluateUpgrade(resolvedGroupNames, activeGroupNames, targetResolvedGroup);
      if (decision.status() != UpgradeStatus.UPGRADE_ALLOWED) {
         throw new RankPurchaseException(
            "messages.rank-already-owned", "&eDu besitzt diesen Rang bereits oder hast schon einen höheren Rang."
         );
      }

      List<Object> nodesToRemove = this.collectMatchingNodes(loader, existingNodes, decision.groupsToRemove());
      Object targetNode = createInheritanceNode(loader, targetResolvedGroup);
      return new RankPlan(loader, userManager, user, data, nodesToRemove, decision.groupsToRemove(), targetNode);
   }

   private List<String> resolveAllOfferGroups(Object groupManager, List<RankOffer> offers, RankOffer requiredSelected)
      throws ReflectiveOperationException, RankPurchaseException {
      List<String> resolvedGroupNames = new ArrayList<>(offers.size());
      for (RankOffer offer : offers) {
         String resolvedName = resolveGroupName(groupManager, offer.group());
         if (resolvedName == null && requiredSelected != null && offer.key().equals(requiredSelected.key())) {
            throw new RankPurchaseException(
               "messages.group-missing",
               "&cDie LuckPerms-Gruppe &e" + offer.group() + " &cexistiert nicht. Es wurden keine Kristalle abgezogen.",
               offer.group()
            );
         }
         resolvedGroupNames.add(resolvedName == null ? offer.group() : resolvedName);
      }
      return resolvedGroupNames;
   }

   private Set<String> extractActiveGroupNames(ClassLoader loader, Collection<?> existingNodes) throws ReflectiveOperationException {
      Class<?> inheritanceNodeClass = Class.forName("net.luckperms.api.node.types.InheritanceNode", true, loader);
      Set<String> active = new LinkedHashSet<>();
      for (Object existing : existingNodes) {
         if (inheritanceNodeClass.isInstance(existing)) {
            Object existingGroup = invoke(existing, "getGroupName");
            Object valueObj = invoke(existing, "getValue");
            boolean positive = !(valueObj instanceof Boolean b) || b;
            if (positive && existingGroup instanceof String name && !name.isBlank()) {
               active.add(name);
            }
         }
      }
      return active;
   }

   private List<Object> collectMatchingNodes(ClassLoader loader, Collection<?> existingNodes, Collection<String> groupNames)
      throws ReflectiveOperationException {
      if (groupNames == null || groupNames.isEmpty()) {
         return List.of();
      }
      Set<String> wantedLower = new HashSet<>();
      for (String g : groupNames) {
         if (g != null && !g.isBlank() && !g.equalsIgnoreCase(DEFAULT_GROUP)) {
            wantedLower.add(g.toLowerCase(Locale.ROOT));
         }
      }
      if (wantedLower.isEmpty()) {
         return List.of();
      }
      Class<?> inheritanceNodeClass = Class.forName("net.luckperms.api.node.types.InheritanceNode", true, loader);
      List<Object> matched = new ArrayList<>();
      for (Object existing : existingNodes) {
         if (inheritanceNodeClass.isInstance(existing)) {
            Object existingGroup = invoke(existing, "getGroupName");
            Object valueObj = invoke(existing, "getValue");
            boolean positive = !(valueObj instanceof Boolean b) || b;
            if (positive && existingGroup instanceof String name && wantedLower.contains(name.toLowerCase(Locale.ROOT))) {
               matched.add(existing);
            }
         }
      }
      return matched;
   }

   /**
    * Stellt sicher, dass LuckPerms das Entfernen einer alten Rang-Gruppe nicht wegen primaryGroup verweigert
    * und "default" jederzeit als Basisgruppe erhalten bleibt.
    */
   private void ensurePrimaryGroupSafe(ClassLoader loader, Object user, Object data, Collection<String> groupsBeingRemoved)
      throws ReflectiveOperationException {
      if (groupsBeingRemoved == null || groupsBeingRemoved.isEmpty()) {
         return;
      }
      Object primaryObj = invoke(user, "getPrimaryGroup");
      if (!(primaryObj instanceof String primaryGroup) || primaryGroup.equalsIgnoreCase(DEFAULT_GROUP)) {
         return;
      }
      boolean removingPrimary = false;
      for (String g : groupsBeingRemoved) {
         if (g != null && g.equalsIgnoreCase(primaryGroup)) {
            removingPrimary = true;
            break;
         }
      }
      if (removingPrimary) {
         Object defaultNode = createInheritanceNode(loader, DEFAULT_GROUP);
         invoke(data, "add", defaultNode);
         invoke(user, "setPrimaryGroup", DEFAULT_GROUP);
      }
   }

   private RankOffer findOfferByKeyOrGroup(List<RankOffer> offers, String raw) {
      if (offers == null || raw == null || raw.isBlank()) {
         return null;
      }
      String needle = raw.trim();
      for (RankOffer offer : offers) {
         if (offer.key().equalsIgnoreCase(needle) || offer.group().equalsIgnoreCase(needle)) {
            return offer;
         }
      }
      return null;
   }

   private static UUID tryParseUuid(String raw) {
      if (raw == null || raw.length() != 36) {
         return null;
      }
      try {
         return UUID.fromString(raw);
      } catch (IllegalArgumentException ignored) {
         return null;
      }
   }

   private static Object createInheritanceNode(ClassLoader luckPermsLoader, String groupName) throws ReflectiveOperationException {
      Class<?> inheritanceNode = Class.forName("net.luckperms.api.node.types.InheritanceNode", true, luckPermsLoader);
      Object builder = inheritanceNode.getMethod("builder", String.class).invoke(null, groupName);
      return invoke(builder, "build");
   }

   private static String resolveGroupName(Object groupManager, String configuredName) throws ReflectiveOperationException {
      Object exact = invoke(groupManager, "getGroup", configuredName);
      if (exact instanceof Optional<?> exactMatch) {
         if (exactMatch.isPresent()) {
            return (String) invoke(exactMatch.get(), "getName");
         }
      } else if (exact != null) {
         return (String) invoke(exact, "getName");
      }
      Object loadedGroups = invoke(groupManager, "getLoadedGroups");
      if (loadedGroups instanceof Iterable<?> iterable) {
         for (Object group : iterable) {
            if (invoke(group, "getName") instanceof String actualName && actualName.equalsIgnoreCase(configuredName)) {
               return actualName;
            }
         }
      }

      return null;
   }

   private List<RankOffer> loadOffers() {
      List<RankOffer> offers = new ArrayList<>();
      long previousPrice = 0L;
      ConfigurationSection ranks = this.config.getConfigurationSection("ranks");
      if (ranks == null) {
         this.plugin.getLogger().warning("Keine Rangangebote in features/rank/config.yml konfiguriert.");
         return List.of();
      }

      List<String> rankKeys = new ArrayList<>(ranks.getKeys(false));
      Set<String> configuredGroups = new HashSet<>();
      for (String key : rankKeys) {
         String path = "ranks." + key + ".";
         String group = this.config.getString(path + "group", key);
         String display = this.config.getString(path + "name", "&f" + key);
         String materialName = this.config.getString(path + "material", "PAPER");
         Material material = Material.matchMaterial(materialName == null ? "" : materialName);

         long price;
         try {
            price = CompactAmountParser.parse(this.config.getString(path + "price", "")).longValueExact();
         } catch (NumberFormatException | ArithmeticException exception) {
            price = -1L;
         }

         if (key == null || !key.matches("[A-Za-z0-9_-]+") || group == null || !group.matches("[A-Za-z0-9_-]+")
            || group.equalsIgnoreCase(DEFAULT_GROUP)
            || !configuredGroups.add(group.toLowerCase(Locale.ROOT)) || material == null || !material.isItem() || material.isAir() || price <= previousPrice) {
            this.plugin
               .getLogger()
               .warning("Ungültiges Rangangebot in features/rank/config.yml übersprungen: " + key + ". Schlüssel, eindeutige LuckPerms-Gruppe (nicht default), Item und steigender Kristallpreis müssen gültig sein.");
            continue;
         }

         offers.add(new RankOffer(key, ChatColorText.strip(display), color(display), group, price, material));
         previousPrice = price;
      }

      return offers;
   }

   private ItemStack createItem(String materialName, String displayName, List<String> lore, boolean glint) {
      Material material = Material.matchMaterial(materialName == null ? "" : materialName);
      if (material == null || !material.isItem() || material.isAir()) {
         material = Material.PAPER;
      }

      return this.createItem(material, displayName, lore, glint);
   }

   private static String compactAmount(long amount) {
      if (amount >= 1000000L) {
         return BigDecimal.valueOf(amount).divide(BigDecimal.valueOf(1000000L)).stripTrailingZeros().toPlainString() + "m";
      } else {
         return amount >= 1000L
            ? BigDecimal.valueOf(amount).divide(BigDecimal.valueOf(1000L)).stripTrailingZeros().toPlainString() + "k"
            : Long.toString(amount);
      }
   }

   private ItemStack createItem(Material material, String displayName, List<String> lore, boolean glint) {
      ItemStack item = new ItemStack(material);
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.setDisplayName(color(displayName));
         if (lore != null && !lore.isEmpty()) {
            meta.setLore(lore.stream().map(FeatureModule::color).toList());
         }
         if (glint) {
            meta.addEnchant(Enchantment.UNBREAKING, 1, true);
         }
         meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES);
         item.setItemMeta(meta);
      }

      return item;
   }

   private static Object invoke(Object receiver, String name, Object... args) throws ReflectiveOperationException {
      if (receiver == null) {
         throw new NoSuchMethodException("LuckPerms receiver is null: " + name);
      } else {
         Method method = findApiMethod(receiver.getClass(), name, args);
         if (method == null) {
            throw new NoSuchMethodException("LuckPerms API method not found: " + name);
         } else {
            return method.invoke(receiver, args);
         }
      }
   }

   private static Method findApiMethod(Class<?> type, String name, Object[] args) {
      if (type.isInterface()) {
         Method method = matchingMethod(type.getMethods(), name, args);
         if (method != null) {
            return method;
         }

         for (Class<?> parent : type.getInterfaces()) {
            method = findApiMethod(parent, name, args);
            if (method != null) {
               return method;
            }
         }

         return null;
      } else {
         for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Class<?> apiInterface : current.getInterfaces()) {
               Method method = findApiMethod(apiInterface, name, args);
               if (method != null) {
                  return method;
               }
            }
         }

         for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            Method method = matchingMethod(current.getMethods(), name, args);
            if (method != null) {
               return method;
            }
         }

         return null;
      }
   }

   private static Method matchingMethod(Method[] methods, String name, Object[] args) {
      for (Method method : methods) {
         if (method.getName().equals(name) && method.getParameterCount() == args.length) {
            Class<?>[] parameters = method.getParameterTypes();
            boolean compatible = true;

            for (int index = 0; index < args.length; index++) {
               if (args[index] != null && !parameters[index].isAssignableFrom(args[index].getClass())) {
                  compatible = false;
                  break;
               }
            }

            if (compatible) {
               return method;
            }
         }
      }

      return null;
   }

   private static final class ChatColorText {
      private static String strip(String text) {
         return ChatColor.stripColor(FeatureModule.color(text));
      }
   }

   private static final class RankMenuHolder implements InventoryHolder {
      private Inventory inventory;
      private final Map<Integer, RankOffer> offersBySlot = new HashMap<>();
      private int page;

      @Override
      public Inventory getInventory() {
         return this.inventory;
      }
   }

   private record RankOffer(String key, String plainName, String displayName, String group, long price, Material material) {
   }

   private final class RankPlan {
      private final ClassLoader loader;
      private final Object userManager;
      private final Object user;
      private final Object data;
      private final List<Object> removedNodes;
      private final List<String> removedGroupNames;
      private final Object targetNode;
      private boolean targetAdded;

      private RankPlan(
         ClassLoader loader,
         Object userManager,
         Object user,
         Object data,
         List<Object> removedNodes,
         List<String> removedGroupNames,
         Object targetNode
      ) {
         this.loader = loader;
         this.userManager = userManager;
         this.user = user;
         this.data = data;
         this.removedNodes = new ArrayList<>(removedNodes);
         this.removedGroupNames = new ArrayList<>(removedGroupNames);
         this.targetNode = targetNode;
      }

      private void apply() throws ReflectiveOperationException {
         RankFeature.this.ensurePrimaryGroupSafe(this.loader, this.user, this.data, this.removedGroupNames);
         for (Object node : this.removedNodes) {
            RankFeature.invoke(this.data, "remove", node);
         }
         RankFeature.invoke(this.data, "add", this.targetNode);
         this.targetAdded = true;
      }

      private CompletionStage<?> save() throws ReflectiveOperationException {
         if (RankFeature.invoke(this.userManager, "saveUser", this.user) instanceof CompletionStage<?> stage) {
            return stage;
         } else {
            throw new ReflectiveOperationException("LuckPerms saveUser did not return an asynchronous result.");
         }
      }

      private void rollback() {
         try {
            if (this.targetAdded) {
               RankFeature.invoke(this.data, "remove", this.targetNode);
            }
            for (Object node : this.removedNodes) {
               RankFeature.invoke(this.data, "add", node);
            }
         } catch (ReflectiveOperationException | RuntimeException exception) {
            throw new IllegalStateException("LuckPerms-Gruppen konnten nicht vollständig zurückgesetzt werden.", exception);
         }
      }
   }

   private static final class RankPurchaseException extends Exception {
      private final String messagePath;
      private final String groupName;

      private RankPurchaseException(String messagePath, String message) {
         this(messagePath, message, null);
      }

      private RankPurchaseException(String messagePath, String message, String groupName) {
         super(message);
         this.messagePath = messagePath;
         this.groupName = groupName;
      }

      private String messagePath() {
         return this.messagePath;
      }

      private String groupName() {
         return this.groupName;
      }
   }
}
