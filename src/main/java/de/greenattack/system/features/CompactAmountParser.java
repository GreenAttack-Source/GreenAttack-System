package de.greenattack.system.features;

import java.math.BigDecimal;
import java.util.regex.Pattern;

public final class CompactAmountParser {
   private static final Pattern STRICT_NUMBER = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");

   private CompactAmountParser() {
   }

   public static BigDecimal parse(String input) {
      String normalized = input == null ? "" : input.trim().replace(',', '.');
      if (normalized.isEmpty() || normalized.length() > 20) {
         throw new NumberFormatException("Ungültiger Betrag");
      }

      BigDecimal multiplier = BigDecimal.ONE;
      char suffix = Character.toLowerCase(normalized.charAt(normalized.length() - 1));
      if (suffix == 'k' || suffix == 'm' || suffix == 'b') {
         multiplier = switch (suffix) {
            case 'k' -> BigDecimal.valueOf(1_000L);
            case 'm' -> BigDecimal.valueOf(1_000_000L);
            default -> BigDecimal.valueOf(1_000_000_000L);
         };
         normalized = normalized.substring(0, normalized.length() - 1);
      }

      if (normalized.isEmpty() || !STRICT_NUMBER.matcher(normalized).matches()) {
         throw new NumberFormatException("Ungültiger Betrag");
      }
      return new BigDecimal(normalized).multiply(multiplier);
   }
}
