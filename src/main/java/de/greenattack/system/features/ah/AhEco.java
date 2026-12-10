package de.greenattack.system.features.ah;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.economy.EconomyService;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Wirtschafts-Anbindung für Auktionshaus & Orders:
 * Nutzt direkt die eingebaute GreenAttack-Economy ({@link EconomyService}) und fällt optional auf Vault zurück.
 */
public final class AhEco {
   private final GreenAttackSystemPlugin plugin;
   private Object vaultProvider;
   private Method vaultBalance;
   private Method vaultWithdraw;
   private Method vaultDeposit;
   private Method vaultFormat;

   public AhEco(GreenAttackSystemPlugin plugin) {
      this.plugin = plugin;
   }

   @SuppressWarnings({"unchecked", "rawtypes"})
   private boolean resolveVault() {
      Plugin vault = Bukkit.getPluginManager().getPlugin("Vault");
      if (vault == null || !vault.isEnabled()) {
         return false;
      }
      try {
         Class<?> type = Class.forName("net.milkbowl.vault.economy.Economy", true, vault.getClass().getClassLoader());
         RegisteredServiceProvider<?> reg = Bukkit.getServicesManager().getRegistration((Class) type);
         if (reg == null) {
            return false;
         }
         if (reg.getProvider() != this.vaultProvider) {
            this.vaultBalance = type.getMethod("getBalance", OfflinePlayer.class);
            this.vaultWithdraw = type.getMethod("withdrawPlayer", OfflinePlayer.class, double.class);
            this.vaultDeposit = type.getMethod("depositPlayer", OfflinePlayer.class, double.class);
            this.vaultFormat = type.getMethod("format", double.class);
            this.vaultProvider = reg.getProvider();
         }
         return true;
      } catch (ReflectiveOperationException | LinkageError ex) {
         this.plugin.getLogger().warning("Aktionshaus: Vault konnte nicht aufgelöst werden: " + ex.getMessage());
         return false;
      }
   }

   private EconomyService primary() {
      return this.plugin.getEconomyService();
   }

   public boolean available() {
      return this.primary() != null || this.resolveVault();
   }

   public static BigDecimal money(double v) {
      return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
   }

   public BigDecimal balance(UUID id) {
      OfflinePlayer offline = Bukkit.getOfflinePlayer(id);
      EconomyService svc = this.primary();
      if (svc != null) {
         return money(svc.balance(offline));
      }
      if (!this.resolveVault()) {
         return BigDecimal.ZERO;
      }
      try {
         return money(((Number) this.vaultBalance.invoke(this.vaultProvider, offline)).doubleValue());
      } catch (ReflectiveOperationException ex) {
         return BigDecimal.ZERO;
      }
   }

   private static boolean vaultSuccess(Object response) throws ReflectiveOperationException {
      return (boolean) response.getClass().getMethod("transactionSuccess").invoke(response);
   }

   /** Zieht Geld ab; false wenn zu wenig Guthaben oder keine Wirtschaft verfügbar ist. */
   public boolean take(UUID id, BigDecimal amount) {
      if (amount == null || amount.signum() <= 0) {
         return false;
      }
      OfflinePlayer offline = Bukkit.getOfflinePlayer(id);
      EconomyService svc = this.primary();
      if (svc != null) {
         if (money(svc.balance(offline)).compareTo(amount) < 0) {
            return false;
         }
         return svc.withdraw(offline, amount.doubleValue());
      }
      if (!this.resolveVault()) {
         return false;
      }
      try {
         if (this.balance(id).compareTo(amount) < 0) {
            return false;
         }
         return vaultSuccess(this.vaultWithdraw.invoke(this.vaultProvider, offline, amount.doubleValue()));
      } catch (ReflectiveOperationException ex) {
         this.plugin.getLogger().warning("Aktionshaus: Geld konnte nicht abgezogen werden: " + ex.getMessage());
         return false;
      }
   }

   /** Zahlt Geld aus; protokolliert einen Fehler in der Konsole, falls die Auszahlung fehlschlägt. */
   public void give(UUID id, BigDecimal amount) {
      if (amount == null || amount.signum() <= 0) {
         return;
      }
      OfflinePlayer offline = Bukkit.getOfflinePlayer(id);
      EconomyService svc = this.primary();
      if (svc != null) {
         if (svc.deposit(offline, amount.doubleValue())) {
            return;
         }
         this.plugin.getLogger().severe("Aktionshaus: " + amount + " an " + id + " wurde NICHT ausgezahlt.");
         return;
      }
      try {
         if (this.resolveVault() && vaultSuccess(this.vaultDeposit.invoke(this.vaultProvider, offline, amount.doubleValue()))) {
            return;
         }
      } catch (ReflectiveOperationException ex) {
         this.plugin.getLogger().warning("Aktionshaus: Auszahlung fehlgeschlagen: " + ex.getMessage());
      }
      this.plugin.getLogger().severe("Aktionshaus: " + amount + " an " + id + " wurde NICHT ausgezahlt.");
   }

   public String fmt(double v) {
      return this.fmt(money(v));
   }

   /** Fertig für MiniMessage escaped. */
   public String fmt(BigDecimal v) {
      return AhMsg.esc(this.raw(v));
   }

   /** Reiner Text ohne Farbcodes. */
   public String raw(BigDecimal v) {
      BigDecimal safe = v == null ? BigDecimal.ZERO : v;
      EconomyService svc = this.primary();
      if (svc != null) {
         String s = svc.format(safe.doubleValue());
         if (s != null && !s.isBlank()) {
            return s.replaceAll("(?i)[§&][0-9a-fk-orx]", "");
         }
      }
      if (this.resolveVault()) {
         try {
            String s = String.valueOf(this.vaultFormat.invoke(this.vaultProvider, safe.doubleValue()));
            return s.replaceAll("(?i)[§&][0-9a-fk-orx]", "");
         } catch (ReflectiveOperationException ignored) {
         }
      }
      NumberFormat nf = NumberFormat.getNumberInstance(Locale.GERMANY);
      nf.setMinimumFractionDigits(0);
      nf.setMaximumFractionDigits(2);
      return nf.format(safe) + " $";
   }
}
