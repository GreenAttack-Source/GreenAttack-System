package de.greenattack.system.features;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

/**
 * PlaceholderAPI-Erweiterung "parkour":
 * - Global (auch ohne Spieler-Kontext für Citizens-NPC-Podeste & Hologramme):
 *   %parkour_top_<1-50>_player%, %parkour_top_<1-50>_title%, %parkour_top_<1-50>_badge%,
 *   %parkour_top_<1-50>_full%, %parkour_top_<1-50>_score% (sowie _week_-Variante)
 * - Spielerbezogen: %parkour_best%, %parkour_week_best%, %parkour_current%, %parkour_rank%, %parkour_total_jumps%
 */
public final class ParkourPlaceholderExpansion extends PlaceholderExpansion {
   private final ParkourFeature feature;

   public ParkourPlaceholderExpansion(ParkourFeature feature) {
      this.feature = feature;
   }

   @Override
   public String getAuthor() {
      return "GreenAttack";
   }

   @Override
   public String getIdentifier() {
      return "parkour";
   }

   @Override
   public String getVersion() {
      return "1.0";
   }

   @Override
   public boolean persist() {
      return true;
   }

   @Override
   public String onRequest(OfflinePlayer player, String parameter) {
      return this.feature.placeholder(player == null ? null : player.getUniqueId(), parameter);
   }
}
