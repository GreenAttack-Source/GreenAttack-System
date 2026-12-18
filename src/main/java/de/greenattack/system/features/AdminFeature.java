package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;

/** Zentraler Einstiegspunkt für serverweite und dedizierte Admin-Befehle. */
public final class AdminFeature extends FeatureModule implements CommandExecutor, TabCompleter {
   private static final String ADMIN_PERMISSION = "system.admin";
   private static final String RESET_DEATH_PERMISSION = "system.resetdeath";
   private final Map<String, DelegatedCommand> delegatedCommands = new ConcurrentHashMap<>();

   public AdminFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "admin");
      this.config.addDefault("permissions.admin", ADMIN_PERMISSION);
      this.config.addDefault("permissions.reset-death", RESET_DEATH_PERMISSION);
      this.config.options().copyDefaults(true);
      if (ConfigDefaults.merge(plugin, this.config, "features/admin/config.yml")) {
         this.save();
      }
   }

   public void reloadFeature() {
      this.reload();
      this.config.addDefault("permissions.admin", ADMIN_PERMISSION);
      this.config.addDefault("permissions.reset-death", RESET_DEATH_PERMISSION);
      this.config.options().copyDefaults(true);
      if (ConfigDefaults.merge(this.plugin, this.config, "features/admin/config.yml")) {
         this.save();
      }
   }

   public void registerDelegatedCommand(String name, CommandExecutor executor, TabCompleter completer) {
      if (name == null || executor == null) {
         return;
      }
      String key = name.toLowerCase(Locale.ROOT);
      PluginCommand command = this.plugin.getCommand(key);
      if (command == null) {
         this.plugin.getLogger().warning("Admin-Befehl /" + key + " fehlt in der plugin.yml.");
         return;
      }
      this.delegatedCommands.put(key, new DelegatedCommand(executor, completer));
      command.setExecutor(this);
      command.setTabCompleter(this);
   }

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      DelegatedCommand delegated = this.delegatedCommands.get(command.getName().toLowerCase(Locale.ROOT));
      if (delegated != null) {
         return delegated.executor.onCommand(sender, command, label, args);
      }
      String adminPerm = this.config.getString("permissions.admin", ADMIN_PERMISSION);
      boolean isGreenAttackCmd = command.getName().equalsIgnoreCase("greenattack");
      if (isGreenAttackCmd) {
         if (args.length == 0) {
            if (sender instanceof Player && this.plugin.getHelpMenuGui() != null) {
               this.plugin.getHelpMenuGui().open(sender, null);
               return true;
            }
            this.sendPath(sender, "messages.usage-greenattack", "&7Verwendung: &f/ga help &7| &f/ga reload &7| &f/ga slots <anzahl>");
            return true;
         }
         if (args[0].equalsIgnoreCase("help") || args[0].equalsIgnoreCase("hilfe") || args[0].equals("?")) {
            String filter = args.length >= 2 ? String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)) : null;
            if (this.plugin.getHelpMenuGui() != null) {
               this.plugin.getHelpMenuGui().open(sender, filter);
            }
            return true;
         }
      }
      boolean isReloadCall = isGreenAttackCmd
         && args.length == 1
         && args[0].equalsIgnoreCase("reload");
      if (isReloadCall) {
         if (!this.plugin.hasSystemPermission(sender, adminPerm)) {
            this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
            return true;
         }
         this.plugin.reloadFromAdmin(sender);
         return true;
      }
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Admin-Feature ist derzeit deaktiviert.");
         return true;
      }

      if (command.getName().equalsIgnoreCase("reset-death")) {
         String resetDeathPerm = this.config.getString("permissions.reset-death", RESET_DEATH_PERMISSION);
         if (!this.hasFeaturePermission(sender, resetDeathPerm) && !this.hasFeaturePermission(sender, adminPerm)) {
            this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
            return true;
         }
         if (args.length != 1) {
            this.sendPath(sender, "messages.usage-reset-death", "&7Verwendung: &f/reset-death <spieler>");
            return true;
         }
         this.handleResetDeath(sender, args[0]);
         return true;
      }

      if (!this.hasFeaturePermission(sender, adminPerm)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
         return true;
      }

      if (command.getName().equalsIgnoreCase("slots")) {
         if (args.length == 1) {
            this.plugin.setSlotLimit(sender, args[0]);
         } else {
            this.sendPath(sender, "messages.usage-slots", "&7Verwendung: &f/slots <anzahl>");
         }
         return true;
      }

      if (command.getName().equalsIgnoreCase("greenattack")) {
         if (args.length == 2 && args[0].equalsIgnoreCase("slots")) {
            this.plugin.setSlotLimit(sender, args[1]);
         } else {
            this.sendPath(sender, "messages.usage-greenattack", "&7Verwendung: &f/ga help &7| &f/ga reload &7| &f/ga slots <anzahl>");
         }
         return true;
      }
      return false;
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      DelegatedCommand delegated = this.delegatedCommands.get(command.getName().toLowerCase(Locale.ROOT));
      if (delegated != null) {
         return delegated.completer == null ? List.of() : delegated.completer.onTabComplete(sender, command, alias, args);
      }
      String adminPerm = this.config.getString("permissions.admin", ADMIN_PERMISSION);
      if (command.getName().equalsIgnoreCase("greenattack")) {
         boolean canHelp = this.plugin.getHelpMenuGui() != null && this.plugin.getHelpMenuGui().canOpenHelp(sender);
         boolean canAdmin = this.isEnabled() && this.plugin.hasSystemPermission(sender, adminPerm);
         if (args.length == 1) {
            String partial = args[0].toLowerCase(Locale.ROOT);
            List<String> suggestions = new ArrayList<>();
            if (canHelp && "help".startsWith(partial)) {
               suggestions.add("help");
            }
            if (canAdmin) {
               if ("reload".startsWith(partial)) {
                  suggestions.add("reload");
               }
               if ("slots".startsWith(partial)) {
                  suggestions.add("slots");
               }
            }
            return suggestions;
         }
         if (args.length == 2 && args[0].equalsIgnoreCase("help") && canHelp) {
            return this.plugin.getHelpMenuGui().getTabSuggestions(sender, args[1]);
         }
         if (args.length == 2 && args[0].equalsIgnoreCase("slots") && canAdmin) {
            return this.numberSuggestions(args[1]);
         }
         return List.of();
      }
      if (!this.isEnabled()) {
         return List.of();
      }
      if (command.getName().equalsIgnoreCase("reset-death")) {
         String resetDeathPerm = this.config.getString("permissions.reset-death", RESET_DEATH_PERMISSION);
         if (!this.hasFeaturePermission(sender, resetDeathPerm) && !this.hasFeaturePermission(sender, adminPerm)) {
            return List.of();
         }
         return args.length == 1 ? this.playerSuggestions(args[0]) : List.of();
      }

      if (!this.hasFeaturePermission(sender, adminPerm)) {
         return List.of();
      }

      if (command.getName().equalsIgnoreCase("slots") && args.length == 1) {
         return this.numberSuggestions(args[0]);
      }
      return List.of();
   }

   private void handleResetDeath(CommandSender sender, String targetName) {
      Player online = Bukkit.getPlayerExact(targetName);
      if (online == null) {
         for (Player candidate : Bukkit.getOnlinePlayers()) {
            if (candidate.getName().equalsIgnoreCase(targetName)) {
               online = candidate;
               break;
            }
         }
      }

      OfflinePlayer target = online;
      if (target == null) {
         for (OfflinePlayer offline : Bukkit.getOfflinePlayers()) {
            String name = offline.getName();
            if (name != null && name.equalsIgnoreCase(targetName)) {
               target = offline;
               break;
            }
         }
      }

      if (target == null || (!target.isOnline() && !target.hasPlayedBefore())) {
         String notFound = this.config.getString("messages.reset-death-not-found", "&cSpieler &f{player} &cwurde nicht gefunden.")
            .replace("{player}", targetName);
         this.send(sender, notFound);
         return;
      }

      String resolvedName = target.getName() != null ? target.getName() : targetName;
      int oldDeaths;
      if (online != null) {
         oldDeaths = online.getStatistic(Statistic.DEATHS);
         online.setStatistic(Statistic.DEATHS, 0);
      } else {
         oldDeaths = target.getStatistic(Statistic.DEATHS);
         target.setStatistic(Statistic.DEATHS, 0);
      }

      this.resetDeathScoreboards(resolvedName);

      String success = this.config.getString("messages.reset-death-success",
         "&aTode von &f{player} &awurden von &e{old} &aauf &e0 &azurückgesetzt.")
         .replace("{player}", resolvedName)
         .replace("{old}", Integer.toString(oldDeaths));
      this.send(sender, success);

      if (online != null && !online.equals(sender)) {
         this.sendPath(online, "messages.reset-death-target",
            "&aDeine Tode wurden von einem Administrator auf &e0 &azurückgesetzt.");
      }
   }

   private void resetDeathScoreboards(String playerName) {
      ScoreboardManager manager = Bukkit.getScoreboardManager();
      if (manager == null) {
         return;
      }
      Scoreboard main = manager.getMainScoreboard();
      for (Objective objective : main.getObjectives()) {
         if (Criteria.DEATH_COUNT.equals(objective.getTrackedCriteria())) {
            Score score = objective.getScore(playerName);
            if (score.isScoreSet()) {
               score.setScore(0);
            }
         }
      }
   }

   private List<String> playerSuggestions(String partial) {
      String lower = partial == null ? "" : partial.toLowerCase(Locale.ROOT);
      Set<String> names = new LinkedHashSet<>();
      for (Player player : Bukkit.getOnlinePlayers()) {
         if (player.getName().toLowerCase(Locale.ROOT).startsWith(lower)) {
            names.add(player.getName());
         }
      }
      for (OfflinePlayer offline : Bukkit.getOfflinePlayers()) {
         String name = offline.getName();
         if (name != null && name.toLowerCase(Locale.ROOT).startsWith(lower)) {
            names.add(name);
         }
      }
      return new ArrayList<>(names);
   }

   private List<String> numberSuggestions(String partial) {
      List<String> suggestions = new ArrayList<>(List.of(Integer.toString(this.plugin.getServer().getMaxPlayers()), "50", "100", "150", "200", "500"));
      return suggestions.stream().distinct().filter(value -> value.startsWith(partial)).toList();
   }

   private record DelegatedCommand(CommandExecutor executor, TabCompleter completer) {
   }
}
