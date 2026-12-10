package de.greenattack.system.features.ah;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.inventory.ItemStack;

/** MiniMessage-, Prefix-, Zeit- und Geld-Helfer für das Auktionshaus & Orders. */
public final class AhMsg {
   private static final MiniMessage MM = MiniMessage.miniMessage();
   private static final LegacyComponentSerializer LEGACY_AMP = LegacyComponentSerializer.legacyAmpersand();
   private static final String DEFAULT_PREFIX = "&2GreenAttack-Plugin &8» &7";

   private AhMsg() {
   }

   public static Component c(String mini) {
      return MM.deserialize(mini == null ? "" : mini);
   }

   /** Ohne die Kursivschrift, die Itemnamen und Beschreibungen sonst bekommen. */
   public static Component plain(String mini) {
      return MM.deserialize(mini == null ? "" : mini).decoration(TextDecoration.ITALIC, false);
   }

   public static Component prefixComponent(GreenAttackSystemPlugin plugin) {
      String raw = plugin == null ? DEFAULT_PREFIX : plugin.getConfig().getString("messages.prefix", DEFAULT_PREFIX);
      if (raw == null || raw.isBlank()) {
         raw = DEFAULT_PREFIX;
      }
      if (raw.contains("<") && raw.contains(">") && !raw.contains("&") && !raw.contains("§")) {
         return MM.deserialize(raw);
      }
      return LEGACY_AMP.deserialize(raw.replace('§', '&'));
   }

   public static void send(GreenAttackSystemPlugin plugin, CommandSender to, String mini) {
      to.sendMessage(prefixComponent(plugin).append(c(mini)));
   }

   public static String esc(String s) {
      return MM.escapeTags(s == null ? "" : s);
   }

   public static ItemStack item(Material m, String name, String... lore) {
      ItemStack it = new ItemStack(m);
      it.editMeta(meta -> {
         meta.displayName(plain(name));
         if (lore.length > 0) {
            List<Component> lines = new ArrayList<>();
            for (String s : lore) {
               lines.add(plain(s));
            }
            meta.lore(lines);
         }
      });
      return it;
   }

   public static String duration(long ms) {
      long s = Math.max(0L, ms / 1000L);
      if (s >= 86400L) {
         return (s / 86400L) + " T " + ((s % 86400L) / 3600L) + " Std";
      }
      if (s >= 3600L) {
         return (s / 3600L) + " Std " + ((s % 3600L) / 60L) + " Min";
      }
      if (s >= 60L) {
         return (s / 60L) + " Min";
      }
      return s + " Sek";
   }

   /** Item-Name in der Sprache des Spielers (deutscher Client = deutscher Name). */
   public static String nice(Material m) {
      return "<lang:" + m.translationKey() + ">";
   }

   /** Versteht 4,5 / 4.5 / 1.200 / 1.200,50 / 2k / 1,5m / 2mio / 1mrd. Gibt -1 bei Unsinn zurück. */
   public static double parseMoney(String s) {
      if (s == null || s.isBlank()) {
         return -1.0;
      }
      try {
         String clean = s.trim().toLowerCase(Locale.ROOT).replace(" ", "").replace("_", "");
         double mult = 1.0;
         String[] units = { "mio", "mrd", "k", "m", "b" };
         double[] values = { 1_000_000.0, 1_000_000_000.0, 1_000.0, 1_000_000.0, 1_000_000_000.0 };
         for (int i = 0; i < units.length; i++) {
            if (clean.endsWith(units[i])) {
               mult = values[i];
               clean = clean.substring(0, clean.length() - units[i].length());
               break;
            }
         }
         int comma = clean.lastIndexOf(',');
         int dot = clean.lastIndexOf('.');
         if (comma >= 0 && dot >= 0) {
            clean = comma > dot ? clean.replace(".", "").replace(',', '.') : clean.replace(",", "");
         } else if (comma >= 0) {
            clean = clean.replace(',', '.');
         } else if (mult == 1.0 && clean.matches("[1-9]\\d{0,2}(\\.\\d{3})+")) {
            clean = clean.replace(".", "");
         }
         double v = Double.parseDouble(clean) * mult;
         return Double.isNaN(v) || Double.isInfinite(v) || v <= 0.0 ? -1.0 : v;
      } catch (NumberFormatException ex) {
         return -1.0;
      }
   }
}
