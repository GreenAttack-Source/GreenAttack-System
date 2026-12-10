package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * Ergänzt die Tab-Vervollständigung bestehender Befehle (/ka, /kristall, /kristalle, /invsee, /ecsee)
 * um Offline-Spieler, während Feature-Status, Rechte und Vanish-Sichtbarkeit sauber beachtet werden.
 */
public final class OfflineTabCompleteBridge {
   private static final Set<String> KRISTALL_SUBCOMMANDS = Set.of("give", "set", "take", "reset");

   public OfflineTabCompleteBridge(GreenAttackSystemPlugin plugin) {
      try {
         BooleanSupplier kristallEnabled = () -> plugin.getKristallFeature() != null && plugin.getKristallFeature().isEnabled();
         List<String> kristallPerms = List.of("system.kristall.admin", "kristallsystem.admin");
         this.wrap(plugin, "ka", 2, kristallEnabled, kristallPerms, KRISTALL_SUBCOMMANDS);
         this.wrap(plugin, "kristall", 2, kristallEnabled, kristallPerms, KRISTALL_SUBCOMMANDS);
         this.wrap(plugin, "kristalle", 2, kristallEnabled, kristallPerms, KRISTALL_SUBCOMMANDS);

         BooleanSupplier invEnabled = () -> plugin.getInventoryFeature() != null && plugin.getInventoryFeature().isEnabled();
         this.wrap(plugin, "invsee", 1, invEnabled, List.of("system.invsee"), null);
         this.wrap(plugin, "ecsee", 1, invEnabled, List.of("system.ecsee"), null);
      } catch (Throwable throwable) {
         plugin.getLogger().log(Level.WARNING, "Offline-Autocomplete für /ka, /invsee, /ecsee konnte nicht eingerichtet werden", throwable);
      }
   }

   private void wrap(GreenAttackSystemPlugin plugin, String commandName, int playerArgIndex, BooleanSupplier enabledCheck,
      List<String> permissions, Set<String> allowedFirstArgs) {
      PluginCommand command = plugin.getCommand(commandName);
      if (command == null) {
         return;
      }
      TabCompleter original = command.getTabCompleter();
      command.setTabCompleter((sender, cmd, alias, args) ->
         this.complete(plugin, original, sender, cmd, alias, args, playerArgIndex, enabledCheck, permissions, allowedFirstArgs));
   }

   private List<String> complete(GreenAttackSystemPlugin plugin, TabCompleter original, CommandSender sender, org.bukkit.command.Command cmd,
      String alias, String[] args, int playerArgIndex, BooleanSupplier enabledCheck, List<String> permissions, Set<String> allowedFirstArgs) {
      if (!enabledCheck.getAsBoolean()) {
         return List.of();
      }
      List<String> base = original == null ? List.of() : original.onTabComplete(sender, cmd, alias, args);
      if (args.length != playerArgIndex) {
         return base == null ? List.of() : base;
      }
      if (allowedFirstArgs != null && (args.length < 1 || !allowedFirstArgs.contains(args[0].toLowerCase(Locale.ROOT)))) {
         return base == null ? List.of() : base;
      }
      boolean allowed = false;
      for (String permission : permissions) {
         if (plugin.hasSystemPermission(sender, permission)) {
            allowed = true;
            break;
         }
      }
      if (!allowed) {
         return base == null ? List.of() : base;
      }
      Map<String, String> merged = new LinkedHashMap<>();
      if (base != null) {
         for (String name : base) {
            merged.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
         }
      }
      Player viewer = sender instanceof Player player ? player : null;
      for (String candidate : OfflinePlayerNames.suggest(sender, args[args.length - 1])) {
         if (viewer != null) {
            Player online = Bukkit.getPlayerExact(candidate);
            if (online != null && !viewer.canSee(online)) {
               continue;
            }
         }
         merged.putIfAbsent(candidate.toLowerCase(Locale.ROOT), candidate);
      }
      List<String> sorted = new ArrayList<>(merged.values());
      sorted.sort(String.CASE_INSENSITIVE_ORDER);
      return sorted;
   }
}
