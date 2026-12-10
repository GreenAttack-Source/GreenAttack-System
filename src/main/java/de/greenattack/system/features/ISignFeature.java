package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class ISignFeature extends FeatureModule implements CommandExecutor, TabCompleter {
   private static final LegacyComponentSerializer LEGACY_SECTION = LegacyComponentSerializer.legacySection();
   private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

   public ISignFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "isign");
   }

   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDieses Feature ist deaktiviert.");
         return true;
      }

      if (sender instanceof Player player) {
         if (!this.hasFeaturePermission(player, this.config.getString("permissions.use", "system.isign"))) {
            this.sendPath(player, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
            return true;
         }

         if (args.length > 1) {
            this.sendPath(player, "messages.usage", "&7Verwendung: &f/isign [Spieler]");
            return true;
         }

         String target = player.getName();
         Player rankSubject = player;
         if (args.length == 1) {
            if (!this.hasAdminPermission(player)) {
               this.sendPath(player, "messages.admin-permission", "&cDu darfst nicht für andere Spieler signieren.");
               return true;
            }

            target = args[0];
            Player onlineTarget = Bukkit.getPlayerExact(target);
            if (onlineTarget != null) {
               target = onlineTarget.getName();
               rankSubject = onlineTarget;
            } else {
               rankSubject = null;
            }
         }

         ItemStack item = player.getInventory().getItemInMainHand();
         if (item.getType().isAir()) {
            this.sendPath(player, "messages.hold-item", "&cDu musst ein Item in der Hand halten.");
            return true;
         } else {
            ItemMeta meta = item.getItemMeta();
            if (meta == null) {
               this.sendPath(player, "messages.cannot-sign", "&cDieses Item kann nicht signiert werden.");
               return true;
            } else {
               List<Component> lore = meta.lore() != null ? new ArrayList<>(meta.lore()) : new ArrayList<>();
               String expectedPlain = "Signiert von " + target;
               boolean protectedRank = rankSubject != null
                  && this.config.getStringList("protected-rank-permissions").stream().anyMatch(rankSubject::hasPermission);
               if (protectedRank && lore.stream().map(PLAIN::serialize).anyMatch(line -> line.trim().equalsIgnoreCase(expectedPlain))) {
                  this.sendPath(player, "messages.already-signed", "&cDer Name dieses Spielers steht bereits in der Item-Lore.");
                  return true;
               } else {
                  lore.add(LEGACY_SECTION.deserialize(color("&7Signiert von &b" + target)));
                  meta.lore(lore);
                  item.setItemMeta(meta);
                  String path = args.length == 0 ? "messages.success-self" : "messages.success-other";
                  String fallback = args.length == 0 ? "&aDu hast das Item für dich signiert." : "&aDu hast das Item für &e%player% &asigniert.";
                  this.send(player, this.config.getString(path, fallback).replace("%player%", target));
                  return true;
               }
            }
         }
      } else {
         this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
         return true;
      }
   }

   private boolean hasAdminPermission(CommandSender sender) {
      String adminPermission = this.config.getString("permissions.admin", "system.isign.admin");
      String legacyPermission = this.config.getString("permissions.legacy-admin", "system.isgn.admin");
      return this.hasFeaturePermission(sender, adminPermission) || this.hasFeaturePermission(sender, legacyPermission);
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled() || args.length != 1 || !this.hasAdminPermission(sender)) {
         return List.of();
      }
      String partial = args[0].toLowerCase(Locale.ROOT);
      return Bukkit.getOnlinePlayers().stream()
         .filter(online -> !(sender instanceof Player p) || p.canSee(online))
         .map(Player::getName)
         .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(partial))
         .sorted(String.CASE_INSENSITIVE_ORDER)
         .toList();
   }
}
