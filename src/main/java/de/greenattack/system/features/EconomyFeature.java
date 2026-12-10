package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
import de.greenattack.system.economy.GreenAttackEconomyService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

public final class EconomyFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   private static final String ADMIN_PERMISSION = "system.eco";
   private final Set<UUID> failedProfileLookups = ConcurrentHashMap.newKeySet();

   public EconomyFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "economy");
      plugin.getServer().getPluginManager().registerEvents(this, plugin);

      for (Player player : Bukkit.getOnlinePlayers()) {
         this.rememberPlayerName(player);
      }
   }

   @EventHandler
   public void onPlayerJoin(PlayerJoinEvent event) {
      this.rememberPlayerName(event.getPlayer());
   }

   private void rememberPlayerName(Player player) {
      if (this.plugin.getEconomyService() instanceof GreenAttackEconomyService service) {
         service.rememberPlayerName(player.getUniqueId(), player.getName());
      }
   }

   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Economy-Feature ist deaktiviert.");
         return true;
      }

      switch (command.getName().toLowerCase(Locale.ROOT)) {
         case "eco":
            this.handleEco(sender, args);
            break;
         case "balance":
            this.handleBalance(sender, args);
            break;
         case "balancetop":
            this.handleBalanceTop(sender, args);
            break;
         default:
            this.sendUsage(sender);
      }

      return true;
   }

   private void handleEco(CommandSender sender, String[] args) {
      if (!this.hasFeaturePermission(sender, "system.eco")) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
      } else if (args.length >= 2 && args.length <= 3) {
         String action = args[0].toLowerCase(Locale.ROOT);
         OfflinePlayer target = this.findPlayer(args[1]);
         if (target == null) {
            this.send(sender, this.text("messages.unknown-player", "&cSpieler &e%player% &cwurde nicht gefunden.").replace("%player%", args[1]));
         } else {
            EconomyService service = this.plugin.getEconomyService();
            if (service == null) {
               this.sendPath(sender, "messages.economy-unavailable", "&cDie Economy ist gerade nicht verfügbar.");
            } else if (action.equals("balance") && args.length == 2) {
               this.send(
                  sender,
                  this.text("messages.balance-other", "&e%player% &7hat &a%balance%&7.")
                     .replace("%player%", this.displayName(target))
                     .replace("%balance%", service.format(service.balance(target)))
               );
            } else if (action.equals("reset") && args.length == 2) {
               GreenAttackEconomyService ga = this.greenAttackEconomy();
               if (ga == null || !ga.reset(target)) {
                  this.sendPath(sender, "messages.operation-failed", "&cDas Guthaben konnte nicht gespeichert werden.");
               } else {
                  MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
                  if (bridge != null) {
                     bridge.notifyBalanceChanged(target.getUniqueId(), target.getName(), service.balance(target), true);
                  }
                  this.send(
                     sender,
                     this.text("messages.eco-reset", "&aGuthaben von &e%player% &aauf &e0 &azurückgesetzt.").replace("%player%", this.displayName(target))
                  );
               }
            } else if (List.of("give", "take", "set").contains(action) && args.length == 3) {
               BigDecimal parsed;
               try {
                  parsed = CompactAmountParser.parse(args[2]);
               } catch (NumberFormatException exception) {
                  this.sendPath(sender, "messages.invalid-amount", "&cGib einen gültigen Betrag ein.");
                  return;
               }

               double amount = parsed.doubleValue();
               boolean positiveRequired = action.equals("give") || action.equals("take");
               boolean validAmount = Double.isFinite(amount) && (positiveRequired ? parsed.signum() > 0 : parsed.signum() >= 0);
               if (validAmount) {
                  GreenAttackEconomyService ga = this.greenAttackEconomy();
                  boolean success = switch (action) {
                     case "give" -> service.deposit(target, amount);
                     case "take" -> service.withdraw(target, amount);
                     case "set" -> ga != null && ga.setBalance(target, amount);
                     default -> false;
                  };
                  if (!success) {
                     this.sendPath(sender, "messages.operation-failed", "&cDas Guthaben konnte nicht geändert werden.");
                  } else {
                     double updatedBalance = service.balance(target);
                     MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
                     if (bridge != null) {
                        bridge.notifyBalanceChanged(target.getUniqueId(), target.getName(), updatedBalance, true);
                     }
                     String messagePath = switch (action) {
                        case "give" -> "messages.eco-give";
                        case "take" -> "messages.eco-take";
                        default -> "messages.eco-set";
                     };

                     String fallback = switch (action) {
                        case "give" -> "&a%player% erhielt &e%amount%&a. Neuer Kontostand: &e%balance%";
                        case "take" -> "&e%amount% &awurden von %player% abgezogen. Neuer Kontostand: &e%balance%";
                        default -> "&aGuthaben von &e%player% &aauf &e%balance% &agesetzt.";
                     };
                     this.send(
                        sender,
                        this.text(messagePath, fallback)
                           .replace("%player%", this.displayName(target))
                           .replace("%balance%", service.format(updatedBalance))
                           .replace("%amount%", service.format(amount))
                           .replace("%action%", action)
                     );
                  }
               } else {
                  this.sendPath(sender, "messages.invalid-amount", "&cGib einen gültigen Betrag ein.");
               }
            } else {
               this.sendUsage(sender);
            }
         }
      } else {
         this.sendUsage(sender);
      }
   }

   private void handleBalance(CommandSender sender, String[] args) {
      if (!this.hasFeaturePermission(sender, "system.eco.balance") && !this.hasFeaturePermission(sender, "system.eco")) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
         return;
      }
      if (args.length <= 1 && (args.length != 1 || this.hasFeaturePermission(sender, "system.eco"))) {
         OfflinePlayer target;
         boolean inspectingOther = false;
         if (args.length == 1) {
            target = this.findPlayer(args[0]);
            inspectingOther = !(sender instanceof Player p && target != null && p.getUniqueId().equals(target.getUniqueId()));
         } else {
            if (!(sender instanceof Player player)) {
               this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler ohne Spielernamen verwenden.");
               return;
            }

            target = player;
         }

         if (target == null) {
            this.send(sender, this.text("messages.unknown-player", "&cSpieler &e%player% &cwurde nicht gefunden.").replace("%player%", args[0]));
         } else {
            EconomyService service = this.plugin.getEconomyService();
            if (service == null) {
               this.sendPath(sender, "messages.economy-unavailable", "&cDie Economy ist gerade nicht verfügbar.");
            } else if (inspectingOther) {
               this.send(
                  sender,
                  this.text("messages.balance-other", "&e%player% &7hat &a%balance%&7.")
                     .replace("%player%", this.displayName(target))
                     .replace("%balance%", service.format(service.balance(target)))
               );
            } else {
               this.send(
                  sender, this.text("messages.balance-self", "&7Dein Guthaben: &a%balance%").replace("%balance%", service.format(service.balance(target)))
               );
            }
         }
      } else {
         this.sendUsage(sender);
      }
   }

   private void handleBalanceTop(CommandSender sender, String[] args) {
      if (!this.hasFeaturePermission(sender, "system.eco.balance") && !this.hasFeaturePermission(sender, "system.eco")) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
         return;
      }
      GreenAttackEconomyService service = this.greenAttackEconomy();
      if (service == null) {
         this.sendPath(sender, "messages.economy-unavailable", "&cDie Economy ist gerade nicht verfügbar.");
      } else if (args.length != 0) {
         this.sendPath(sender, "messages.baltop-usage", "&cVerwendung: /balancetop");
      } else {
         MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
         if (bridge != null && bridge.isMoneySyncActive()) {
            bridge.fetchLiveBalancesForBaltop(snapshot -> {
               if (!this.plugin.isEnabled() || (sender instanceof Player p && !p.isOnline())) {
                  return;
               }
               if (snapshot != null) {
                  this.renderBalanceTop(sender, service, snapshot.balances(), snapshot.names());
               } else {
                  this.renderBalanceTop(sender, service, this.buildLocalLiveBalances(service), Map.of());
               }
            });
         } else {
            this.renderBalanceTop(sender, service, this.buildLocalLiveBalances(service), Map.of());
         }
      }
   }

   private Map<UUID, Double> buildLocalLiveBalances(GreenAttackEconomyService service) {
      Map<UUID, Double> map = new LinkedHashMap<>(service.balancesSnapshot());
      for (Player online : Bukkit.getOnlinePlayers()) {
         double live = service.localBalanceDirect(online.getUniqueId());
         if (Double.isFinite(live)) {
            map.put(online.getUniqueId(), Math.max(0.0, live));
         }
      }
      return map;
   }

   public static List<Entry<UUID, Double>> rankTopBalances(Map<UUID, Double> rawBalances, int topLimit, int fractionalDigits) {
      if (rawBalances == null || rawBalances.isEmpty() || topLimit <= 0) {
         return List.of();
      }
      int digits = Math.max(0, Math.min(4, fractionalDigits));
      List<Entry<UUID, Double>> entries = new ArrayList<>();
      for (Entry<UUID, Double> entry : rawBalances.entrySet()) {
         if (entry.getKey() != null && entry.getValue() != null && Double.isFinite(entry.getValue())) {
            double clamped = Math.max(0.0, entry.getValue());
            double rounded = BigDecimal.valueOf(clamped).setScale(digits, java.math.RoundingMode.HALF_UP).doubleValue();
            entries.add(Map.entry(entry.getKey(), rounded));
         }
      }
      boolean hasPositive = entries.stream().anyMatch(e -> e.getValue() > 0.0);
      if (hasPositive) {
         entries.removeIf(e -> e.getValue() <= 0.0);
      }
      entries.sort(
         Entry.<UUID, Double>comparingByValue(Comparator.reverseOrder())
            .thenComparing(e -> e.getKey().toString())
      );
      return List.copyOf(entries.subList(0, Math.min(topLimit, entries.size())));
   }

   private void renderBalanceTop(
      CommandSender sender,
      GreenAttackEconomyService service,
      Map<UUID, Double> rawBalances,
      Map<UUID, String> syncedNames
   ) {
      int topLimit = Math.max(1, Math.min(50, this.config.getInt("baltop.limit", 5)));
      List<Entry<UUID, Double>> topEntries = rankTopBalances(rawBalances, topLimit, service.fractionalDigits());
      if (topEntries.isEmpty()) {
         this.send(sender, this.text("messages.baltop-header", "&6Top Geld"));
         this.send(sender, this.text("messages.baltop-empty", "&eEs gibt noch keine Konten."));
         return;
      }

      List<CompletableFuture<String>> nameLookups = topEntries.stream()
         .map(entry -> this.resolveTopPlayerName(entry.getKey(), syncedNames == null ? null : syncedNames.get(entry.getKey()), service))
         .toList();
      CompletableFuture.allOf(nameLookups.toArray(CompletableFuture[]::new))
         .whenComplete(
            (ignored, failure) -> {
               if (!this.plugin.isEnabled()) {
                  return;
               }
               try {
                  Bukkit.getScheduler()
                     .runTask(
                        this.plugin,
                        () -> {
                           if (!this.plugin.isEnabled() || (sender instanceof Player p && !p.isOnline())) {
                              return;
                           }
                           this.send(sender, this.text("messages.baltop-header", "&6Top Geld"));

                           for (int index = 0; index < topEntries.size(); index++) {
                              Entry<UUID, Double> entry = topEntries.get(index);
                              String playerName = nameLookups.get(index).getNow(null);
                              if (playerName != null && !playerName.isBlank()) {
                                 service.rememberPlayerName(entry.getKey(), playerName);
                              } else {
                                 playerName = "Spielername nicht verfügbar";
                              }

                              this.send(
                                 sender,
                                 this.text("messages.baltop-entry", "&e%position%. &f%player% &7- &a%balance%")
                                    .replace("%position%", Integer.toString(index + 1))
                                    .replace("%player%", playerName)
                                    .replace("%balance%", service.format(entry.getValue()))
                              );
                           }
                        }
                     );
               } catch (RuntimeException ignoredRun) {
               }
            }
         );
   }

   private CompletableFuture<String> resolveTopPlayerName(UUID uuid, String syncedName, GreenAttackEconomyService service) {
      Player online = Bukkit.getPlayer(uuid);
      if (online != null && online.getName() != null && !online.getName().isBlank()) {
         return CompletableFuture.completedFuture(online.getName());
      }
      if (syncedName != null && !syncedName.isBlank()) {
         return CompletableFuture.completedFuture(syncedName);
      }
      MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
      if (bridge != null) {
         String cachedBridgeName = bridge.getCachedNetworkName(uuid);
         if (cachedBridgeName != null && !cachedBridgeName.isBlank()) {
            return CompletableFuture.completedFuture(cachedBridgeName);
         }
      }
      String knownName = service.knownPlayerName(uuid);
      if (knownName != null && !knownName.isBlank()) {
         return CompletableFuture.completedFuture(knownName);
      }

      String cachedName = Bukkit.getOfflinePlayer(uuid).getName();
      if (cachedName != null && !cachedName.isBlank()) {
         return CompletableFuture.completedFuture(cachedName);
      }

      // Skip Mojang HTTP lookups for Bedrock/Floodgate (00000000-...) or offline v3 UUIDs to avoid console log noise
      if (uuid.getMostSignificantBits() == 0L || uuid.version() != 4 || this.failedProfileLookups.contains(uuid)) {
         return CompletableFuture.completedFuture(null);
      }

      try {
         return Bukkit.createPlayerProfile(uuid)
            .update()
            .orTimeout(4L, TimeUnit.SECONDS)
            .handle(
               (profile, failure) -> {
                  if (failure == null && profile != null && profile.getName() != null && !profile.getName().isBlank()) {
                     return profile.getName();
                  }
                  this.failedProfileLookups.add(uuid);
                  return null;
               }
            );
      } catch (RuntimeException exception) {
         this.failedProfileLookups.add(uuid);
         return CompletableFuture.completedFuture(null);
      }
   }

   private OfflinePlayer findPlayer(String name) {
      Player online = Bukkit.getPlayerExact(name);
      if (online != null) {
         return online;
      }
      GreenAttackEconomyService ga = this.greenAttackEconomy();
      if (ga != null) {
         UUID known = ga.findUuidByName(name);
         if (known != null) {
            return Bukkit.getOfflinePlayer(known);
         }
      }
      OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(name);
      if (cached != null) {
         return cached;
      }
      for (OfflinePlayer player : Bukkit.getOfflinePlayers()) {
         if (player.getName() != null && player.getName().equalsIgnoreCase(name)) {
            return player;
         }
      }
      return null;
   }

   private String displayName(OfflinePlayer player) {
      return player.getName() == null ? player.getUniqueId().toString() : player.getName();
   }

   private GreenAttackEconomyService greenAttackEconomy() {
      EconomyService service = this.plugin.getEconomyService();
      return service instanceof GreenAttackEconomyService ga ? ga : null;
   }

   private void sendUsage(CommandSender sender) {
      this.sendPath(sender, "messages.eco-usage", "&7Verwendung: &f/eco <give|take|set|reset|balance> <Spieler> [Betrag] &8(1k = 1.000, 1m = 1.000.000)");
   }

   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      if (command.getName().equalsIgnoreCase("eco")) {
         if (!this.hasFeaturePermission(sender, "system.eco")) {
            return List.of();
         }

         if (args.length == 1) {
            return this.partial(List.of("give", "take", "set", "reset", "balance"), args[0]);
         }

         if (args.length == 2) {
            return OfflinePlayerNames.suggest(sender, args[1]);
         }

         if (args.length == 3) {
            String action = args[0].toLowerCase(Locale.ROOT);
            if (List.of("give", "take", "set").contains(action)) {
               List<String> suggestions = action.equals("set")
                  ? List.of("0", "1", "10", "100", "1k", "10k", "1m")
                  : List.of("1", "10", "100", "1k", "10k", "100k", "1m");
               return this.partial(suggestions, args[2]);
            }
         }
      } else if (command.getName().equalsIgnoreCase("balance") && args.length == 1 && this.hasFeaturePermission(sender, "system.eco")) {
         return OfflinePlayerNames.suggest(sender, args[0]);
      }

      return List.of();
   }

   private List<String> partial(List<String> values, String prefix) {
      String normalized = prefix.toLowerCase(Locale.ROOT);
      return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(normalized)).toList();
   }
}
