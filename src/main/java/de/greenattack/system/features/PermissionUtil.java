package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import org.bukkit.command.CommandSender;

/**
 * Zentrale Berechtigungsprüfung für system.*-Rechte (delegiert an GreenAttackSystemPlugin).
 */
public final class PermissionUtil {
   private PermissionUtil() {
   }

   public static boolean hasSystemPermission(GreenAttackSystemPlugin plugin, CommandSender sender, String permission) {
      return plugin != null && plugin.hasSystemPermission(sender, permission);
   }
}
