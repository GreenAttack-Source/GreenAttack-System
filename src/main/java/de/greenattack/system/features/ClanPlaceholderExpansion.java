package de.greenattack.system.features;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

/**
 * PlaceholderAPI-Erweiterung "clan": %clan_tag%, %clan_tag_plain%, %clan_name%,
 * %clan_role%, %clan_members% sowie globale Top-Clan-Placeholder (%clan_top_<1-50>_<feld>%).
 */
public final class ClanPlaceholderExpansion extends PlaceholderExpansion {
   private final ClanFeature feature;

   public ClanPlaceholderExpansion(ClanFeature feature) {
      this.feature = feature;
   }

   public String getAuthor() {
      return "T0byte2004";
   }

   public String getIdentifier() {
      return "clan";
   }

   public String getVersion() {
      return "1.1";
   }

   public boolean persist() {
      return true;
   }

   public String onRequest(OfflinePlayer player, String parameter) {
      return this.feature.placeholder(player == null ? null : player.getUniqueId(), parameter);
   }
}
