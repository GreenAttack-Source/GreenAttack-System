package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;

public final class PayFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   private static final String PAY_PERMISSION = "system.pay";
   private static final String PAYALL_PERMISSION = "system.payall";
   private static final String PAY_ADMIN_PERMISSION = "system.pay.admin";
   private static final DateTimeFormatter LOG_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
   private final File paymentsFile = this.featureFile("payments.yml");
   private FileConfiguration payments = YamlConfiguration.loadConfiguration(this.paymentsFile);

   public PayFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "economy");
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
   }

   public void reloadFeature() {
      this.reload();
      this.payments = YamlConfiguration.loadConfiguration(this.paymentsFile);
   }

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      String cmdName = command.getName().toLowerCase(Locale.ROOT);
      if (cmdName.equals("payinfo")) {
         this.showPaymentLog(sender, args);
         return true;
      }
      if (cmdName.equals("payall")) {
         if (sender instanceof Player player) {
            this.payAll(player, args);
         } else {
            this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         }
         return true;
      }

      if (sender instanceof Player player) {
         this.pay(player, args);
      } else {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
      }

      return true;
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      String cmdName = command.getName().toLowerCase(Locale.ROOT);
      if (cmdName.equals("pay")) {
         if (!this.hasFeaturePermission(sender, PAY_PERMISSION)) {
            return List.of();
         }

         Player senderPlayer = sender instanceof Player p ? p : null;
         if (args.length == 1) {
            String partial = args[0].toLowerCase(Locale.ROOT);
            Set<String> names = new LinkedHashSet<>();
            for (Player online : Bukkit.getOnlinePlayers()) {
               if (senderPlayer != null && (online.getUniqueId().equals(senderPlayer.getUniqueId()) || !senderPlayer.canSee(online))) {
                  continue;
               }
               names.add(online.getName());
            }
            MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
            if (bridge != null && bridge.isNetworkPresenceReady()) {
               for (MySqlPlayerBridgeFeature.NetworkOnlinePlayer netPlayer : bridge.getNetworkOnlinePlayers().values()) {
                  if (senderPlayer != null && netPlayer.uuid().equals(senderPlayer.getUniqueId())) {
                     continue;
                  }
                  if (netPlayer.name() != null && !netPlayer.name().isBlank()) {
                     names.add(netPlayer.name());
                  }
               }
            }
            return names.stream()
               .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(partial))
               .sorted(String.CASE_INSENSITIVE_ORDER)
               .toList();
         }

         if (args.length == 2) {
            String partial = args[1].toLowerCase(Locale.ROOT);
            return List.of("100", "500", "1k", "5k", "10k", "50k", "100k", "1m").stream()
               .filter(amount -> amount.startsWith(partial))
               .toList();
         }
      } else if (cmdName.equals("payall")) {
         if (!this.canUsePayAll(sender)) {
            return List.of();
         }
         if (args.length == 1) {
            String partial = args[0].toLowerCase(Locale.ROOT);
            return List.of("100", "500", "1k", "5k", "10k", "50k", "100k", "1m").stream()
               .filter(amount -> amount.startsWith(partial))
               .toList();
         }
      } else if (cmdName.equals("payinfo") && this.hasFeaturePermission(sender, PAY_ADMIN_PERMISSION) && args.length == 1) {
         String partial = args[0];
         return List.of("5", "10", "25", "50").stream().filter(amount -> amount.startsWith(partial)).toList();
      }

      return List.of();
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      String message = event.getMessage().trim();
      String[] parts = message.split("\\s+");
      if (parts.length == 0) {
         return;
      }
      if (this.isPayLabel(parts[0])) {
         event.setCancelled(true);
         this.pay(event.getPlayer(), parts.length <= 1 ? new String[0] : Arrays.copyOfRange(parts, 1, parts.length));
      } else if (this.isPayAllLabel(parts[0])) {
         event.setCancelled(true);
         this.payAll(event.getPlayer(), parts.length <= 1 ? new String[0] : Arrays.copyOfRange(parts, 1, parts.length));
      }
   }

   private boolean canUsePayAll(CommandSender sender) {
      return this.hasFeaturePermission(sender, PAYALL_PERMISSION) || this.hasFeaturePermission(sender, PAY_PERMISSION);
   }

   private void pay(Player sender, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Economy-Feature ist deaktiviert.");
         return;
      }
      if (!this.hasFeaturePermission(sender, PAY_PERMISSION)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
         return;
      }
      if (args.length != 2) {
         this.sendPath(sender, "messages.usage", "&7Verwendung: &f/pay <Spieler> <Betrag> &8(z.B. 1k oder 1m)");
         return;
      }

      BigDecimal parsed;
      try {
         parsed = CompactAmountParser.parse(args[1]);
      } catch (NumberFormatException exception) {
         this.sendPath(sender, "messages.invalid-amount", "&cGib einen positiven Betrag an, z.B. 1000, 1k oder 1m.");
         return;
      }

      double rawAmount = parsed.doubleValue();
      if (parsed.signum() <= 0 || !Double.isFinite(rawAmount)) {
         this.sendPath(sender, "messages.invalid-amount", "&cGib einen positiven Betrag an, z.B. 1000, 1k oder 1m.");
         return;
      }

      EconomyService economy = this.plugin.getEconomyService();
      if (economy == null) {
         this.sendPath(sender, "messages.economy-unavailable", "&cDie Economy ist gerade nicht verfügbar.");
         return;
      }

      double amount = economy instanceof de.greenattack.system.economy.GreenAttackEconomyService ga
         ? ga.roundAmount(rawAmount)
         : rawAmount;
      if (amount <= 0.0 || !Double.isFinite(amount)) {
         this.sendPath(sender, "messages.invalid-amount", "&cGib einen positiven Betrag an, z.B. 1000, 1k oder 1m.");
         return;
      }

      // 1. Lokaler Online-Spieler
      Player localTarget = Bukkit.getPlayerExact(args[0]);
      if (localTarget != null && localTarget.isOnline() && sender.canSee(localTarget)) {
         if (sender.getUniqueId().equals(localTarget.getUniqueId())) {
            this.sendPath(sender, "messages.self-payment", "&cDu kannst dir selbst kein Geld senden.");
            return;
         }
         if (!economy.has(sender, amount)) {
            this.sendPath(sender, "messages.not-enough-money", "&cDu hast nicht genug Geld.");
            return;
         }
         boolean transferred = this.transferLocal(economy, sender, localTarget, amount);
         if (!transferred) {
            this.sendPath(sender, "messages.payment-failed", "&cDie Zahlung konnte nicht abgeschlossen werden.");
            return;
         }
         String formatted = economy.format(amount);
         this.recordPayment(sender.getName(), sender.getUniqueId(), localTarget.getName(), localTarget.getUniqueId(), amount, formatted);
         this.send(
            sender,
            this.config.getString("messages.paid-sender", "&aDu hast &e%player% &a%amount% gesendet.")
               .replace("%player%", localTarget.getName())
               .replace("%amount%", formatted)
         );
         this.send(
            localTarget,
            this.config.getString("messages.paid-target", "&aDu hast von &e%player% &a%amount% erhalten.")
               .replace("%player%", sender.getName())
               .replace("%amount%", formatted)
         );
         try {
            localTarget.playSound(localTarget.getLocation(), "entity.experience_orb.pickup", 0.7F, 1.3F);
         } catch (Throwable ignored) {
         }
         return;
      }

      // 2. Weltweiter Online-Spieler auf einem anderen Server im Netzwerk (über MySqlPlayerBridge)
      MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
      if (bridge != null && bridge.isNetworkPresenceReady()) {
         MySqlPlayerBridgeFeature.NetworkOnlinePlayer remoteTarget = bridge.findNetworkOnlineByName(args[0]);
         if (remoteTarget != null && !remoteTarget.local()) {
            if (sender.getUniqueId().equals(remoteTarget.uuid())) {
               this.sendPath(sender, "messages.self-payment", "&cDu kannst dir selbst kein Geld senden.");
               return;
            }
            if (!economy.has(sender, amount)) {
               this.sendPath(sender, "messages.not-enough-money", "&cDu hast nicht genug Geld.");
               return;
            }
            if (!economy.withdraw(sender, amount)) {
               this.sendPath(sender, "messages.payment-failed", "&cDie Zahlung konnte nicht abgeschlossen werden.");
               return;
            }
            String formatted = economy.format(amount);
            String targetLine = this.rawPrefix() + this.config
               .getString("messages.paid-target", "&aDu hast von &e%player% &a%amount% erhalten.")
               .replace("%player%", sender.getName())
               .replace("%amount%", formatted);
            bridge.deliverCrossServerMoneyCredit(remoteTarget.uuid(), amount, targetLine);
            this.recordPayment(sender.getName(), sender.getUniqueId(), remoteTarget.name(), remoteTarget.uuid(), amount, formatted);
            String serverTag = (remoteTarget.serverId() == null || remoteTarget.serverId().isBlank()) ? "Netzwerk" : remoteTarget.serverId();
            this.send(
               sender,
               "&aDu hast &e" + remoteTarget.name() + " &8(&7" + serverTag + "&8) &a" + formatted + " überwiesen."
            );
            return;
         }
      }

      // 3. Bekannter Offline-Spieler (bei aktivem Netzwerk-Money-Sync direkt mit Push + Join-Benachrichtigung)
      OfflinePlayer offlineTarget = this.resolveKnownOfflineTarget(args[0]);
      if (offlineTarget != null && offlineTarget.getUniqueId() != null && !offlineTarget.getUniqueId().equals(sender.getUniqueId())) {
         String targetName = this.resolveTargetDisplayName(offlineTarget, args[0]);
         if (!economy.has(sender, amount)) {
            this.sendPath(sender, "messages.not-enough-money", "&cDu hast nicht genug Geld.");
            return;
         }
         if (!economy.withdraw(sender, amount)) {
            this.sendPath(sender, "messages.payment-failed", "&cDie Zahlung konnte nicht abgeschlossen werden.");
            return;
         }
         if (!economy.deposit(offlineTarget, amount)) {
            economy.deposit(sender, amount);
            this.sendPath(sender, "messages.payment-failed", "&cDie Zahlung konnte nicht abgeschlossen werden.");
            return;
         }
         String formatted = economy.format(amount);
         this.recordPayment(sender.getName(), sender.getUniqueId(), targetName, offlineTarget.getUniqueId(), amount, formatted);
         if (bridge != null && bridge.isNetworkPresenceReady()) {
            String targetLine = this.rawPrefix() + this.config
               .getString("messages.paid-target", "&aDu hast von &e%player% &a%amount% erhalten.")
               .replace("%player%", sender.getName())
               .replace("%amount%", formatted);
            bridge.sendPlayerMessageWorldwide(offlineTarget.getUniqueId(), targetLine);
         }
         this.send(sender, "&aDu hast &e" + targetName + " &8(&7Offline&8) &a" + formatted + " überwiesen.");
         return;
      }

      if (offlineTarget != null && sender.getUniqueId().equals(offlineTarget.getUniqueId())) {
         this.sendPath(sender, "messages.self-payment", "&cDu kannst dir selbst kein Geld senden.");
         return;
      }

      String safeArg = args[0].replace("&", "").replace("§", "");
      this.send(
         sender,
         this.config.getString("messages.target-not-found-global", "&cSpieler &e%player% &cwurde im Netzwerk nicht gefunden.").replace("%player%", safeArg)
      );
   }

   private void payAll(Player sender, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Economy-Feature ist deaktiviert.");
         return;
      }
      if (!this.canUsePayAll(sender)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
         return;
      }
      if (args.length != 1) {
         this.send(sender, "&7Verwendung: &f/payall <Betrag> &8(z.B. 1k oder 10k – jeder Online-Spieler bekommt diesen Betrag)");
         return;
      }

      BigDecimal parsed;
      try {
         parsed = CompactAmountParser.parse(args[0]);
      } catch (NumberFormatException exception) {
         this.sendPath(sender, "messages.invalid-amount", "&cGib einen positiven Betrag an, z.B. 1000, 1k oder 1m.");
         return;
      }

      double rawAmount = parsed.doubleValue();
      if (parsed.signum() <= 0 || !Double.isFinite(rawAmount)) {
         this.sendPath(sender, "messages.invalid-amount", "&cGib einen positiven Betrag an, z.B. 1000, 1k oder 1m.");
         return;
      }

      EconomyService economy = this.plugin.getEconomyService();
      if (economy == null) {
         this.sendPath(sender, "messages.economy-unavailable", "&cDie Economy ist gerade nicht verfügbar.");
         return;
      }

      double perPlayer = economy instanceof de.greenattack.system.economy.GreenAttackEconomyService ga
         ? ga.roundAmount(rawAmount)
         : rawAmount;
      if (perPlayer <= 0.0 || !Double.isFinite(perPlayer)) {
         this.sendPath(sender, "messages.invalid-amount", "&cGib einen positiven Betrag an, z.B. 1000, 1k oder 1m.");
         return;
      }

      // Alle online Spieler weltweit sammeln (lokal + andere Server im Netzwerk, ohne Sender)
      Map<UUID, PayRecipient> recipients = new LinkedHashMap<>();
      for (Player online : Bukkit.getOnlinePlayers()) {
         if (online.getUniqueId().equals(sender.getUniqueId()) || !sender.canSee(online)) {
            continue;
         }
         recipients.put(online.getUniqueId(), new PayRecipient(online.getUniqueId(), online.getName(), online, true));
      }
      MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
      if (bridge != null && bridge.isNetworkPresenceReady()) {
         for (MySqlPlayerBridgeFeature.NetworkOnlinePlayer net : bridge.getNetworkOnlinePlayers().values()) {
            if (net.uuid().equals(sender.getUniqueId()) || recipients.containsKey(net.uuid())) {
               continue;
            }
            recipients.put(net.uuid(), new PayRecipient(net.uuid(), net.name(), null, false));
         }
      }

      if (recipients.isEmpty()) {
         this.send(sender, "&eAktuell ist kein anderer Spieler online.");
         return;
      }

      double totalCost = calculatePayAllTotal(perPlayer, recipients.size());
      if (!Double.isFinite(totalCost) || totalCost <= 0.0) {
         this.sendPath(sender, "messages.invalid-amount", "&cDer Gesamtbetrag ist ungültig.");
         return;
      }
      if (!economy.has(sender, totalCost)) {
         this.send(
            sender,
            "&cDein Guthaben reicht für &f/payall &cnicht aus! &7Benötigt: &e" + economy.format(totalCost)
               + " &8(" + recipients.size() + " Spieler × " + economy.format(perPlayer) + ") &8| &7Guthaben: &f"
               + economy.format(economy.balance(sender))
         );
         return;
      }

      if (!economy.withdraw(sender, totalCost)) {
         this.sendPath(sender, "messages.payment-failed", "&cDie Zahlung konnte nicht abgeschlossen werden.");
         return;
      }

      String formattedEach = economy.format(perPlayer);
      String formattedTotal = economy.format(totalCost);
      String receiveBody = "&a&l✦ PAYALL! &e" + sender.getName() + " &ahat allen Spielern &e" + formattedEach + " &agesendet!";

      int deliveredCount = 0;
      double refundAmount = 0.0;
      for (PayRecipient r : recipients.values()) {
         if (r.local() && r.localPlayer() != null && r.localPlayer().isOnline()) {
            if (economy.deposit(r.localPlayer(), perPlayer)) {
               deliveredCount++;
               this.send(r.localPlayer(), receiveBody);
               try {
                  r.localPlayer().playSound(r.localPlayer().getLocation(), "entity.experience_orb.pickup", 0.75F, 1.3F);
               } catch (Throwable ignored) {
               }
            } else {
               refundAmount += perPlayer;
            }
         } else if (bridge != null && bridge.isNetworkPresenceReady()) {
            bridge.deliverCrossServerMoneyCredit(r.uuid(), perPlayer, this.rawPrefix() + receiveBody);
            deliveredCount++;
         } else {
            refundAmount += perPlayer;
         }
      }

      if (refundAmount > 0.0) {
         economy.deposit(sender, refundAmount);
      }

      this.recordPayment(sender.getName(), sender.getUniqueId(), "ALL(" + deliveredCount + ")", sender.getUniqueId(), totalCost - refundAmount, formattedTotal);
      this.send(
         sender,
         "&a&l✦ PAYALL! &7Du hast &e" + deliveredCount + " " + (deliveredCount == 1 ? "Spieler" : "Spielern")
            + " &7weltweit jeweils &a" + formattedEach + " &7gesendet &8(Gesamt: &e" + economy.format(totalCost - refundAmount) + "&8)!"
      );
      try {
         sender.playSound(sender.getLocation(), "entity.player.levelup", 0.7F, 1.25F);
      } catch (Throwable ignored) {
      }
   }

   public static double calculatePayAllTotal(double amountPerPlayer, int recipientCount) {
      if (!Double.isFinite(amountPerPlayer) || amountPerPlayer <= 0.0 || recipientCount <= 0) {
         return 0.0;
      }
      return BigDecimal.valueOf(amountPerPlayer)
         .multiply(BigDecimal.valueOf(recipientCount))
         .setScale(2, RoundingMode.HALF_UP)
         .doubleValue();
   }

   private boolean transferLocal(EconomyService economy, Player sender, Player target, double amount) {
      if (economy instanceof de.greenattack.system.economy.GreenAttackEconomyService ga) {
         return ga.transfer(sender, target, amount);
      }
      if (!economy.withdraw(sender, amount)) {
         return false;
      }
      if (!economy.deposit(target, amount)) {
         if (!economy.deposit(sender, amount)) {
            this.plugin.getLogger().severe(
               "Zahlung von " + sender.getName() + " an " + target.getName() + " ist fehlgeschlagen; Rückerstattung ebenfalls fehlgeschlagen."
            );
         }
         return false;
      }
      return true;
   }

   private OfflinePlayer resolveKnownOfflineTarget(String rawName) {
      if (rawName == null || rawName.isBlank()) {
         return null;
      }
      String trimmed = rawName.trim();
      OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(trimmed);
      if (cached != null && cached.getUniqueId() != null) {
         return cached;
      }
      EconomyService economy = this.plugin.getEconomyService();
      if (economy instanceof de.greenattack.system.economy.GreenAttackEconomyService ga) {
         for (UUID id : ga.balancesSnapshot().keySet()) {
            String known = ga.knownPlayerName(id);
            if (known != null && known.equalsIgnoreCase(trimmed)) {
               return Bukkit.getOfflinePlayer(id);
            }
         }
      }
      return null;
   }

   private String resolveTargetDisplayName(OfflinePlayer target, String fallback) {
      if (target.getName() != null && !target.getName().isBlank()) {
         return target.getName();
      }
      EconomyService economy = this.plugin.getEconomyService();
      if (economy instanceof de.greenattack.system.economy.GreenAttackEconomyService ga) {
         String known = ga.knownPlayerName(target.getUniqueId());
         if (known != null && !known.isBlank()) {
            return known;
         }
      }
      return fallback;
   }

   private void recordPayment(String senderName, UUID senderId, String targetName, UUID targetId, double amount, String formatted) {
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("time", LOG_TIME.format(LocalDateTime.now()));
      entry.put("sender", senderName);
      entry.put("sender-uuid", senderId.toString());
      entry.put("target", targetName);
      entry.put("target-uuid", targetId.toString());
      entry.put("amount", amount);
      entry.put("formatted", formatted);
      int maxEntries = Math.max(1, Math.min(this.config.getInt("logging.max-entries", 500), 10000));
      List<Map<?, ?>> saved = this.payments.getMapList("transactions");
      List<Map<String, Object>> updated = new ArrayList<>(Math.min(maxEntries, saved.size() + 1));
      updated.add(entry);

      for (Map<?, ?> old : saved) {
         if (updated.size() >= maxEntries) {
            break;
         }

         Map<String, Object> copy = new LinkedHashMap<>();
         old.forEach((key, value) -> copy.put(Objects.toString(key), value));
         updated.add(copy);
      }

      this.payments.set("transactions", updated);

      try {
         this.payments.save(this.paymentsFile);
      } catch (IOException exception) {
         this.plugin.getLogger().severe(
            "Erfolgreiche Zahlung von " + senderName + " an " + targetName + " konnte nicht im Economy-Log gespeichert werden: " + exception.getMessage()
         );
      }
   }

   private void showPaymentLog(CommandSender sender, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Economy-Feature ist deaktiviert.");
      } else if (!this.hasFeaturePermission(sender, PAY_ADMIN_PERMISSION)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
      } else if (args.length > 1) {
         this.sendPath(sender, "messages.info-usage", "&7Verwendung: &f/payinfo [Anzahl]");
      } else {
         int displayLimit = Math.max(1, Math.min(this.config.getInt("logging.display-limit", 10), 100));
         if (args.length == 1) {
            try {
               displayLimit = Math.max(1, Math.min(Integer.parseInt(args[0]), 100));
            } catch (NumberFormatException exception) {
               this.sendPath(sender, "messages.info-usage", "&7Verwendung: &f/payinfo [Anzahl]");
               return;
            }
         }

         List<Map<?, ?>> saved = this.payments.getMapList("transactions");
         if (saved.isEmpty()) {
            this.sendPath(sender, "messages.log-empty", "&eEs wurden noch keine Zahlungen protokolliert.");
         } else {
            this.sendPath(sender, "messages.log-header", "&6Letzte Zahlungen auf diesem Server:");

            for (int index = 0; index < Math.min(displayLimit, saved.size()); index++) {
               Map<?, ?> entry = saved.get(index);
               String line = this.config.getString("messages.log-entry", "&8[%time%] &e%sender% &7→ &b%target% &8| &a%amount%");
               line = line.replace("%time%", Objects.toString(entry.get("time"), "?"))
                  .replace("%sender%", Objects.toString(entry.get("sender"), "?"))
                  .replace("%target%", Objects.toString(entry.get("target"), "?"))
                  .replace("%amount%", Objects.toString(entry.get("formatted"), Objects.toString(entry.get("amount"), "?")));
               this.send(sender, line);
            }
         }
      }
   }

   private boolean isPayLabel(String label) {
      String normalized = label.toLowerCase(Locale.ROOT);
      return normalized.equals("/pay") || normalized.equals("/greenattack-system:pay") || normalized.equals("/ga-system:pay");
   }

   private boolean isPayAllLabel(String label) {
      String normalized = label.toLowerCase(Locale.ROOT);
      return normalized.equals("/payall") || normalized.equals("/greenattack-system:payall") || normalized.equals("/ga-system:payall");
   }

   private record PayRecipient(UUID uuid, String name, Player localPlayer, boolean local) {
   }
}
