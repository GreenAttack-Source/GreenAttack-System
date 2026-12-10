package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

public final class CustomCommandsFeature extends FeatureModule implements CommandExecutor, TabCompleter {
   private static final String MANAGE_PERMISSION = "system.customcmd.admin";
   private final List<String> registeredNames = new ArrayList<>();

   public CustomCommandsFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "create-cmds");
      try {
         if (ConfigDefaults.merge(plugin, this.config, "features/create-cmds/config.yml")) {
            this.save();
         }
         PluginCommand manage = plugin.getCommand("customcmd");
         if (manage != null) {
            manage.setExecutor(this);
            manage.setTabCompleter(this);
         }
         this.registerConfiguredCommands();
      } catch (Throwable throwable) {
         plugin.getLogger().log(Level.SEVERE, "create-cmd's konnte nicht gestartet werden", throwable);
      }
   }

   public void reloadFeature() {
      this.reload();
      this.registerConfiguredCommands();
   }

   public void shutdownFeature() {
      this.unregisterPrevious();
      this.registeredNames.clear();
   }

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      this.reload();
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas Feature create-cmd's ist derzeit deaktiviert.");
         return true;
      }
      if (!this.hasFeaturePermission(sender, MANAGE_PERMISSION)) {
         this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
         return true;
      }
      if (args.length == 0) {
         this.sendUsage(sender);
         return true;
      }

      switch (args[0].toLowerCase(Locale.ROOT)) {
         case "reload":
            this.registerConfiguredCommands();
            this.sendPath(sender, "messages.reloaded", "&aEigene Befehle wurden neu geladen und angemeldet.");
            break;
         case "list":
            this.handleList(sender);
            break;
         case "create":
            this.handleCreate(sender, args);
            break;
         case "delete":
            this.handleDelete(sender, args);
            break;
         default:
            this.sendUsage(sender);
            break;
      }
      return true;
   }

   private void sendUsage(CommandSender sender) {
      this.sendPath(sender, "messages.usage", "&7Verwendung: &f/customcmd <list|reload|create <Name> <Befehl...>|delete <Name>>");
      this.sendPath(sender, "messages.usage-hint", "&7Aliase, Berechtigung und mehrere Befehle pro Eintrag stellst du direkt in &ffeatures/create-cmds/config.yml &7ein.");
   }

   private void handleList(CommandSender sender) {
      if (this.registeredNames.isEmpty()) {
         this.sendPath(sender, "messages.list-empty", "&7Es sind noch keine eigenen Befehle angemeldet.");
         return;
      }
      this.send(sender, this.text("messages.list-header", "&aEigene Befehle:"));
      for (String name : this.registeredNames) {
         this.send(sender, this.text("messages.list-line", "&8- &f/%command%").replace("%command%", name));
      }
   }

   private String findConfiguredCommandKey(String targetLower) {
      ConfigurationSection root = this.config.getConfigurationSection("commands");
      if (root == null) {
         return null;
      }
      for (String key : root.getKeys(false)) {
         if (key.equalsIgnoreCase(targetLower)) {
            return key;
         }
      }
      return null;
   }

   private void handleCreate(CommandSender sender, String[] args) {
      if (args.length < 3) {
         this.sendPath(sender, "messages.usage-create", "&7Verwendung: &f/customcmd create <Name> <Konsolenbefehl mit %player%>");
         return;
      }
      String name = args[1].toLowerCase(Locale.ROOT);
      if (!name.matches("[a-z0-9_-]{2,32}")) {
         this.sendPath(sender, "messages.invalid-name", "&cDer Befehlsname darf nur Kleinbuchstaben, Zahlen, _ und - enthalten (2 bis 32 Zeichen).");
         return;
      }
      if (this.findConfiguredCommandKey(name) != null) {
         this.send(sender, this.text("messages.already-exists", "&cDen Befehl &e/%command% &cgibt es schon.").replace("%command%", name));
         return;
      }
      Map<String, Command> knownCommands = this.knownCommandsMap();
      if (knownCommands != null && this.collides(knownCommands, name)) {
         this.send(sender, this.text("messages.collision", "&cDer Befehl &e/%command% &ckollidiert mit einem vorhandenen Befehl.").replace("%command%", name));
         return;
      }
      String action = String.join(" ", List.of(args).subList(2, args.length));
      if (action.startsWith("/")) {
         action = action.substring(1);
      }
      this.config.set("commands." + name + ".aliases", new ArrayList<String>());
      this.config.set("commands." + name + ".permission", "");
      this.config.set("commands." + name + ".description", "Eigener Befehl.");
      this.config.set("commands." + name + ".actions", List.of(action));
      if (!this.save()) {
         this.sendPath(sender, "messages.save-failed", "&cKonfiguration konnte nicht gespeichert werden.");
         return;
      }
      this.registerConfiguredCommands();
      this.send(sender, this.text("messages.created", "&aBefehl &e/%command% &awurde erstellt und angemeldet.").replace("%command%", name));
   }

   private void handleDelete(CommandSender sender, String[] args) {
      if (args.length < 2) {
         this.sendPath(sender, "messages.usage-delete", "&7Verwendung: &f/customcmd delete <Name>");
         return;
      }
      String name = args[1].toLowerCase(Locale.ROOT);
      String existingKey = this.findConfiguredCommandKey(name);
      if (existingKey == null) {
         this.send(sender, this.text("messages.unknown-command", "&cDen Befehl &e/%command% &cgibt es nicht.").replace("%command%", name));
         return;
      }
      this.config.set("commands." + existingKey, null);
      this.save();
      this.registerConfiguredCommands();
      this.send(sender, this.text("messages.deleted", "&aBefehl &e/%command% &awurde gelöscht.").replace("%command%", name));
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled() || !this.hasFeaturePermission(sender, MANAGE_PERMISSION)) {
         return List.of();
      }
      if (args.length == 1) {
         String prefix = args[0].toLowerCase(Locale.ROOT);
         return List.of("list", "reload", "create", "delete").stream().filter(option -> option.startsWith(prefix)).toList();
      }
      if (args.length == 2 && args[0].equalsIgnoreCase("delete")) {
         String prefix = args[1].toLowerCase(Locale.ROOT);
         Set<String> names = new LinkedHashSet<>(this.registeredNames);
         ConfigurationSection root = this.config.getConfigurationSection("commands");
         if (root != null) {
            for (String key : root.getKeys(false)) {
               names.add(key.toLowerCase(Locale.ROOT));
            }
         }
         return names.stream().filter(name -> name.startsWith(prefix)).sorted(String.CASE_INSENSITIVE_ORDER).toList();
      }
      if (args.length == 2 && args[0].equalsIgnoreCase("create")) {
         return args[1].isEmpty() ? List.of("<Name>") : List.of();
      }
      if (args.length == 3 && args[0].equalsIgnoreCase("create")) {
         String prefix = args[2].toLowerCase(Locale.ROOT);
         return List.of("message:", "broadcast:", "player:", "say", "give").stream().filter(option -> option.startsWith(prefix)).toList();
      }
      if (args.length >= 4 && args[0].equalsIgnoreCase("create")) {
         String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
         return List.of("%player%", "%uuid%", "%args%", "{plugin_prefix}").stream().filter(option -> option.startsWith(prefix)).toList();
      }
      return List.of();
   }

   private void registerConfiguredCommands() {
      this.unregisterPrevious();
      this.registeredNames.clear();
      if (!this.isEnabled()) {
         this.syncCommandTree();
         return;
      }

      ConfigurationSection root = this.config.getConfigurationSection("commands");
      if (root == null) {
         this.syncCommandTree();
         return;
      }

      Map<String, Command> knownCommands = this.knownCommandsMap();
      if (knownCommands == null) {
         this.plugin.getLogger().warning("create-cmd's: Die Befehle konnten nicht angemeldet werden (CommandMap nicht erreichbar).");
         return;
      }

      for (String name : root.getKeys(false)) {
         String key = name.toLowerCase(Locale.ROOT);
         if (!key.matches("[a-z0-9_-]{2,32}")) {
            this.plugin.getLogger().warning("create-cmd's: Ungültiger Befehlsname übersprungen: " + name);
            continue;
         }
         ConfigurationSection section = root.getConfigurationSection(name);
         if (section == null) {
            continue;
         }
         List<String> actions = section.getStringList("actions");
         if (actions.isEmpty()) {
            this.plugin.getLogger().warning("create-cmd's: Befehl /" + key + " hat keine actions und wird übersprungen.");
            continue;
         }
         List<String> aliases = new ArrayList<>();
         for (String rawAlias : section.getStringList("aliases")) {
            String aliasKey = rawAlias == null ? "" : rawAlias.toLowerCase(Locale.ROOT);
            if (aliasKey.matches("[a-z0-9_-]{2,32}")) {
               aliases.add(aliasKey);
            }
         }
         String permission = section.getString("permission", "");
         String description = section.getString("description", "Eigener Befehl.");

         if (this.collides(knownCommands, key)) {
            this.plugin.getLogger().warning("create-cmd's: /" + key + " kollidiert mit einem vorhandenen Befehl und wird nicht angemeldet.");
            continue;
         }
         List<String> freeAliases = new ArrayList<>();
         for (String aliasKey : aliases) {
            if (this.collides(knownCommands, aliasKey)) {
               this.plugin.getLogger().warning("create-cmd's: Alias /" + aliasKey + " von /" + key + " kollidiert mit einem vorhandenen Befehl und wird ausgelassen.");
            } else {
               freeAliases.add(aliasKey);
            }
         }

         DynamicCommand dynamic = new DynamicCommand(key, description, permission, freeAliases, actions);
         try {
            this.plugin.getServer().getCommandMap().register("greenattack-create-cmds", dynamic);
         } catch (Throwable ignored) {
            knownCommands.put("greenattack-create-cmds:" + key, dynamic);
            knownCommands.put(key, dynamic);
            for (String aliasKey : freeAliases) {
               knownCommands.put(aliasKey, dynamic);
            }
         }
         this.registeredNames.add(key);
      }
      this.syncCommandTree();
   }

   private void syncCommandTree() {
      try {
         this.plugin.getServer().getClass().getMethod("syncCommands").invoke(this.plugin.getServer());
      } catch (Throwable ignored) {
      }
      for (Player online : Bukkit.getOnlinePlayers()) {
         try {
            online.updateCommands();
         } catch (Throwable ignored) {
         }
      }
   }

   private boolean collides(Map<String, Command> knownCommands, String key) {
      Command existing = knownCommands.get(key);
      return existing != null && !(existing instanceof DynamicCommand);
   }

   private void unregisterPrevious() {
      CommandMap commandMap = this.plugin.getServer().getCommandMap();
      Map<String, Command> knownCommands = this.knownCommandsMap();
      if (knownCommands == null) {
         return;
      }
      List<Command> toUnregister = new ArrayList<>();
      knownCommands.entrySet().removeIf(entry -> {
         if (entry.getValue() instanceof DynamicCommand || entry.getKey().startsWith("greenattack-create-cmds:")) {
            if (entry.getValue() instanceof DynamicCommand) {
               toUnregister.add(entry.getValue());
            }
            return true;
         }
         return false;
      });
      for (Command cmd : toUnregister) {
         try {
            cmd.unregister(commandMap);
         } catch (Throwable ignored) {
         }
      }
   }

   private Map<String, Command> knownCommandsMap() {
      try {
         return this.plugin.getServer().getCommandMap().getKnownCommands();
      } catch (Throwable exception) {
         this.plugin.getLogger().log(Level.WARNING, "create-cmd's: CommandMap nicht erreichbar", exception);
         return null;
      }
   }

   private final class DynamicCommand extends Command {
      private final String permission;
      private final List<String> actions;

      DynamicCommand(String name, String description, String permission, List<String> aliases, List<String> actions) {
         super(name);
         this.setDescription(description);
         this.setUsage("/" + name);
         this.setAliases(aliases);
         this.permission = permission == null ? "" : permission.trim();
         if (!this.permission.isEmpty()) {
            this.setPermission(this.permission);
         }
         this.actions = actions;
      }

      @Override
      public boolean execute(CommandSender sender, String label, String[] args) {
         if (!CustomCommandsFeature.this.isEnabled()) {
            CustomCommandsFeature.this.sendPath(sender, "messages.disabled", "&cDas Feature create-cmd's ist derzeit deaktiviert.");
            return true;
         }
         if (!this.permission.isEmpty() && !CustomCommandsFeature.this.hasFeaturePermission(sender, this.permission) && !sender.hasPermission(this.permission)) {
            CustomCommandsFeature.this.sendPath(sender, "messages.no-permission", "&cDazu hast du keine Rechte.");
            return true;
         }
         Player playerSender = sender instanceof Player player ? player : null;
         String playerName = playerSender != null ? playerSender.getName() : "";
         String uuid = playerSender != null ? playerSender.getUniqueId().toString() : "";
         String joinedArgs = String.join(" ", args);

         for (String rawAction : this.actions) {
            if (rawAction == null || rawAction.isBlank()) {
               continue;
            }
            String trimmed = rawAction.trim();
            if (playerSender == null && (trimmed.contains("%player%") || trimmed.contains("%uuid%"))) {
               CustomCommandsFeature.this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
               return true;
            }
            // Präfix-Erkennung & PlaceholderAPI VOR dem Einfügen von %args% (verhindert Injection)
            String lower = trimmed.toLowerCase(Locale.ROOT);
            String mode = "console";
            String body = trimmed;
            if (lower.startsWith("message:")) {
               mode = "message";
               body = trimmed.substring(8).trim();
            } else if (lower.startsWith("broadcast:")) {
               mode = "broadcast";
               body = trimmed.substring(10).trim();
            } else if (lower.startsWith("player:")) {
               mode = "player";
               body = trimmed.substring(7).trim();
            }

            body = body.replace("%player%", playerName)
               .replace("%uuid%", uuid)
               .replace("{plugin_prefix}", CustomCommandsFeature.this.rawPrefix());
            if (playerSender != null) {
               body = CustomCommandsFeature.this.plugin.applyPlaceholders(playerSender, body);
            }

            switch (mode) {
               case "message" -> {
                  String formatted = color(body).replace("%args%", joinedArgs);
                  sender.sendMessage(formatted);
               }
               case "broadcast" -> {
                  String formatted = color(body).replace("%args%", joinedArgs);
                  Bukkit.broadcastMessage(formatted);
               }
               case "player" -> {
                  String playerCmd = body.replace("%args%", joinedArgs);
                  if (playerCmd.startsWith("/")) {
                     playerCmd = playerCmd.substring(1);
                  }
                  if (playerSender != null) {
                     playerSender.performCommand(playerCmd);
                  } else {
                     Bukkit.dispatchCommand(Bukkit.getConsoleSender(), playerCmd);
                  }
               }
               default -> {
                  String consoleCmd = body.replace("%args%", joinedArgs);
                  if (consoleCmd.startsWith("/")) {
                     consoleCmd = consoleCmd.substring(1);
                  }
                  if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), consoleCmd)) {
                     CustomCommandsFeature.this.plugin.getLogger().warning("create-cmd's: Befehl fehlgeschlagen (/" + this.getName() + "): " + consoleCmd);
                  }
               }
            }
         }
         return true;
      }

      @Override
      public List<String> tabComplete(CommandSender sender, String alias, String[] args) {
         if (!CustomCommandsFeature.this.isEnabled()) {
            return List.of();
         }
         if (!this.permission.isEmpty() && !CustomCommandsFeature.this.hasFeaturePermission(sender, this.permission) && !sender.hasPermission(this.permission)) {
            return List.of();
         }
         if (args.length == 0) {
            return List.of();
         }
         return OfflinePlayerNames.suggest(sender, args[args.length - 1]);
      }
   }
}
