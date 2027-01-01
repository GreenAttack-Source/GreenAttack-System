package de.greenattack.system.economy;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

public final class EconomyPlaceholderExpansion extends PlaceholderExpansion {
   private static final Pattern DECIMAL_PLACES = Pattern.compile("(?:eco_|economy_|money_)?balance_(\\d+)dp");
   private final GreenAttackSystemPlugin plugin;

   public EconomyPlaceholderExpansion(GreenAttackSystemPlugin plugin) {
      this.plugin = plugin;
   }

   public String getAuthor() {
      return "GreenAttack";
   }

   public String getIdentifier() {
      return "greenattack";
   }

   public String getVersion() {
      return this.plugin.getPluginMeta().getVersion();
   }

   public boolean persist() {
      return true;
   }

   public String onRequest(OfflinePlayer player, String parameter) {
      if (player == null || parameter == null) {
         return null;
      }

      String key = parameter.toLowerCase(Locale.ROOT);
      int decimalPlaces = Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));

      if (key.startsWith("emoji_") || key.startsWith("ia_icon_")) {
         var ia = this.plugin.getItemsAdderFeature();
         if (ia == null || !ia.isEnabled()) {
            return "";
         }
         String iconId = key.startsWith("emoji_") ? key.substring("emoji_".length()) : key.substring("ia_icon_".length());
         return ia.getEmojiGlyph(iconId);
      }

      if (key.startsWith("cookies")) {
         var cc = this.plugin.getCookieClickerFeature();
         if (cc == null || !cc.isEnabled()) {
            return "0";
         }
         long cookies = cc.getCookies(player.getUniqueId());
         return switch (key) {
            case "cookies" -> Long.toString(cookies);
            case "cookies_formatted" -> cc.formatCookies(cookies);
            case "cookies_clicks" -> Long.toString(cc.getTotalClicks(player.getUniqueId()));
            case "cookies_rank" -> Integer.toString(cc.getRank(player.getUniqueId()));
            case "cookies_prestige" -> Integer.toString(cc.getPrestigeLevel(player.getUniqueId()));
            case "cookies_per_click" -> Long.toString(cc.cookiesPerClick(player.getUniqueId()));
            case "cookies_auto_cps" -> Long.toString(cc.getAutoCookiesPerSecond(player.getUniqueId()));
            default -> null;
         };
      }

      if (key.startsWith("bounty")) {
         var bounty = this.plugin.getBountyFeature();
         if (bounty == null || !bounty.isEnabled()) {
            return "";
         }
         double amt = bounty.getActiveBountyAmount(player.getUniqueId());
         return switch (key) {
            case "bounty_amount" -> formatBalance(amt, decimalPlaces, false);
            case "bounty_formatted" -> amt > 0.0 ? bounty.formatMoney(amt) : "0";
            case "bounty_short" -> amt > 0.0 ? de.greenattack.system.features.BountyFeature.formatCompactAmount(amt) : "0";
            case "bounty_active" -> Boolean.toString(amt > 0.0);
            case "bounty_claims" -> Integer.toString(bounty.getClaimedCount(player.getUniqueId()));
            case "bounty_earned" -> bounty.formatMoney(bounty.getTotalEarned(player.getUniqueId()));
            default -> null;
         };
      }

      EconomyService economy = this.plugin.getEconomyService();
      if (economy == null) {
         return "";
      }

      double balance = economy instanceof GreenAttackEconomyService ga ? ga.balanceReadOnly(player) : economy.balance(player);
      if (!Double.isFinite(balance)) {
         return "0";
      }

      if (key.startsWith("konto_") || key.startsWith("clan_konto")) {
         var konto = this.plugin.getKontoFeature();
         if (konto == null || !konto.isEnabled()) {
            return "0";
         }
         double subTotal = konto.getSubAccountsTotal(player.getUniqueId());
         double netWorth = konto.getTotalNetWorth(player);
         return switch (key) {
            case "konto_bank" -> formatBalance(subTotal, decimalPlaces, true);
            case "konto_bank_formatted" -> konto.formatMoney(subTotal);
            case "konto_total" -> formatBalance(netWorth, decimalPlaces, true);
            case "konto_total_formatted" -> konto.formatMoney(netWorth);
            case "konto_slots" -> Integer.toString(1 + konto.getUnlockedExtraCount(player.getUniqueId()));
            case "clan_konto", "clan_konto_formatted" -> {
               var clan = this.plugin.getClanFeature();
               String cKey = clan != null ? clan.clanKeyOf(player.getUniqueId()) : null;
               double cBal = cKey != null ? konto.getClanBalance(cKey) : 0.0;
               yield key.endsWith("_formatted") ? konto.formatMoney(cBal) : formatBalance(cBal, decimalPlaces, true);
            }
            default -> null;
         };
      }

      return switch (key) {
         case "balance", "eco_balance", "economy_balance", "money_balance" -> formatBalance(balance, decimalPlaces, false);
         case "balance_commas", "eco_balance_commas", "economy_balance_commas", "money_balance_commas" -> formatBalance(balance, decimalPlaces, true);
         case "balance_fixed", "eco_balance_fixed", "economy_balance_fixed", "money_balance_fixed" -> formatBalance(balance, 0, false);
         case "balance_formatted", "eco_balance_formatted", "economy_balance_formatted", "money_balance_formatted" -> economy.format(balance);
         default -> formatRequestedDecimalPlaces(key, balance);
      };
   }

   private static String formatRequestedDecimalPlaces(String key, double balance) {
      Matcher matcher = DECIMAL_PLACES.matcher(key);
      if (!matcher.matches()) {
         return null;
      }

      int decimalPlaces;
      try {
         decimalPlaces = Integer.parseInt(matcher.group(1));
      } catch (NumberFormatException exception) {
         return null;
      }

      return decimalPlaces >= 0 && decimalPlaces <= 10 ? formatBalance(balance, decimalPlaces, false) : null;
   }

   private static String formatBalance(double balance, int decimalPlaces, boolean grouping) {
      DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.US);
      DecimalFormat format = new DecimalFormat(grouping ? "#,##0" : "0", symbols);
      format.setGroupingUsed(grouping);
      format.setMinimumFractionDigits(decimalPlaces);
      format.setMaximumFractionDigits(decimalPlaces);
      return format.format(balance);
   }
}
