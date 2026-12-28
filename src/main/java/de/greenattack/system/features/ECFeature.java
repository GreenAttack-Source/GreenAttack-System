package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;

public final class ECFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   public ECFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "enderchest");
      if (ConfigDefaults.merge(plugin, this.config, "features/enderchest/config.yml")) {
         this.save();
      }
      Bukkit.getPluginManager().registerEvents(this, plugin);
   }

   /**
    * Gibt true zurück, wenn /ec über die Config (enabled: false oder allow-command: false) hart gesperrt ist –
    * unabhängig von LuckPerms-Permissions oder OP-Status!
    */
   public boolean isEcHardDisabled() {
      return !this.isEnabled() || !this.config.getBoolean("allow-command", true);
   }

   /** Erkennt /ec, /enderchest und /echest inkl. Namespaces (z. B. /essentials:ec, /ga ec), aber NICHT /ecsee. */
   public static boolean isEcCommandMessage(String rawMessage) {
      if (rawMessage == null) {
         return false;
      }
      String trimmed = rawMessage.trim();
      if (!trimmed.startsWith("/")) {
         return false;
      }
      String[] parts = trimmed.substring(1).split("\\s+");
      if (parts.length == 0 || parts[0].isEmpty()) {
         return false;
      }
      String first = parts[0].toLowerCase(Locale.ROOT);
      int colon = first.indexOf(':');
      String base = colon >= 0 ? first.substring(colon + 1) : first;
      if (base.equals("ec") || base.equals("enderchest") || base.equals("echest")) {
         return true;
      }
      if ((base.equals("ga") || base.equals("greenattack")) && parts.length >= 2) {
         String sub = parts[1].toLowerCase(Locale.ROOT);
         return sub.equals("ec") || sub.equals("enderchest") || sub.equals("echest");
      }
      return false;
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
   public void onEcCommandPreprocess(PlayerCommandPreprocessEvent event) {
      if (!this.isEcHardDisabled()) {
         return;
      }
      if (isEcCommandMessage(event.getMessage())) {
         event.setCancelled(true);
         this.sendPath(event.getPlayer(), "messages.disabled", "&cDer /ec-Befehl ist auf diesem Server deaktiviert.");
      }
   }

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (this.isEcHardDisabled()) {
         this.sendPath(sender, "messages.disabled", "&cDer /ec-Befehl ist auf diesem Server deaktiviert.");
         return true;
      }

      if (!this.hasFeaturePermission(sender, this.config.getString("permissions.ec", "system.ec"))) {
         this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
         return true;
      }

      if (sender instanceof Player player) {
         if (args.length != 0) {
            this.sendPath(player, "messages.usage", "&7Verwendung: &f/ec");
            return true;
         } else {
            if (player.openInventory(player.getEnderChest()) != null) {
               this.sendPath(player, "messages.opened", "&aDu hast deine Endertruhe geöffnet.");
            }
            return true;
         }
      } else {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      return List.of();
   }

   public void reloadFeature() {
      this.reload();
      if (ConfigDefaults.merge(this.plugin, this.config, "features/enderchest/config.yml")) {
         this.save();
      }
   }
}
