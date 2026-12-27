package de.greenattack.system.economy;

import de.greenattack.system.GreenAttackSystemPlugin;
import de.greenattack.system.features.MySqlPlayerBridgeFeature;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.NumberFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class GreenAttackEconomyService implements EconomyService {
   private final GreenAttackSystemPlugin plugin;
   private final File balancesFile;
   private final File backupFile;
   private YamlConfiguration data;
   private final Map<UUID, BigDecimal> balances = new LinkedHashMap<>();
   private final Map<UUID, String> playerNames = new LinkedHashMap<>();
   private volatile int fractionalDigits;

   public GreenAttackEconomyService(GreenAttackSystemPlugin plugin) {
      this.plugin = plugin;
      File dir = new File(plugin.getDataFolder(), "features/economy");
      this.balancesFile = new File(dir, "balances.yml");
      this.backupFile = new File(dir, "balances.yml.bak");
      if (!dir.isDirectory() && !dir.mkdirs()) {
         plugin.getLogger().severe("Economy-Ordner konnte nicht erstellt werden: " + dir);
      }

      this.reloadInPlace();
   }

   public synchronized void reloadInPlace() {
      this.fractionalDigits = Math.max(0, Math.min(4, this.plugin.getConfig().getInt("economy.currency.decimal-places", 2)));
      YamlConfiguration loaded = this.loadYamlStrict(this.balancesFile);
      boolean primaryValid = loaded != null;
      int primaryAccounts = primaryValid ? countAccounts(loaded) : 0;

      if (!primaryValid || (primaryAccounts == 0 && this.backupFile.isFile() && this.backupFile.length() > 20L)) {
         YamlConfiguration backup = this.loadYamlStrict(this.backupFile);
         int backupAccounts = backup != null ? countAccounts(backup) : 0;
         if (backup != null && backupAccounts > 0) {
            this.preserveCorruptPrimaryFile();
            loaded = backup;
            this.plugin.getLogger().warning(
               "Economy balances.yml war leer oder beschädigt — " + backupAccounts + " Konten wurden automatisch aus balances.yml.bak wiederhergestellt!"
            );
         } else if (!primaryValid) {
            if (!this.balances.isEmpty() && this.data != null) {
               this.plugin.getLogger().severe("Economy balances.yml konnte nicht geladen werden — bestehende Kontostände im Speicher bleiben geschützt.");
               return;
            }
            this.preserveCorruptPrimaryFile();
            loaded = new YamlConfiguration();
         }
      }

      if (loaded == null) {
         loaded = new YamlConfiguration();
      }
      if (!this.balances.isEmpty() && countAccounts(loaded) == 0 && this.balancesFile.isFile() && this.balancesFile.length() > 20L) {
         this.plugin.getLogger().severe("Economy-Reload abgebrochen: Datei enthält 0 Konten, bestehende Guthaben im Speicher bleiben erhalten.");
         return;
      }

      this.data = loaded;
      this.balances.clear();
      this.playerNames.clear();
      this.loadBalances();
      this.importEssentialsBalancesIfAvailable();
      if (!this.balances.isEmpty() && (!this.backupFile.isFile() || !primaryValid)) {
         this.save();
      }
   }

   public synchronized void flushOnShutdown() {
      if (this.data != null && !this.balances.isEmpty()) {
         this.save();
      }
   }

   private YamlConfiguration loadYamlStrict(File file) {
      if (file == null || !file.isFile()) {
         return new YamlConfiguration();
      }
      if (file.length() == 0L) {
         return null;
      }
      YamlConfiguration yaml = new YamlConfiguration();
      try {
         yaml.load(file);
         return yaml;
      } catch (IOException | InvalidConfigurationException exception) {
         this.plugin.getLogger().severe("Fehler beim Laden von " + file.getName() + ": " + exception.getMessage());
         return null;
      }
   }

   private static int countAccounts(YamlConfiguration yaml) {
      if (yaml == null) {
         return 0;
      }
      ConfigurationSection players = yaml.getConfigurationSection("players");
      return players == null ? 0 : players.getKeys(false).size();
   }

   private void preserveCorruptPrimaryFile() {
      if (this.balancesFile.isFile() && this.balancesFile.length() > 0L) {
         File corruptCopy = new File(this.balancesFile.getParentFile(), "balances.yml.corrupt-" + System.currentTimeMillis());
         try {
            Files.copy(this.balancesFile.toPath(), corruptCopy.toPath(), StandardCopyOption.REPLACE_EXISTING);
            this.plugin.getLogger().warning("Beschädigte balances.yml wurde gesichert nach: " + corruptCopy.getName());
         } catch (IOException ignored) {
         }
      }
   }

   @Override
   public synchronized double balance(OfflinePlayer player) {
      if (player == null) {
         return 0.0;
      }
      UUID uuid = player.getUniqueId();
      MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
      if (bridge != null && bridge.hasAuthoritativeMoneySnapshot() && !bridge.isOnlineLocally(uuid)) {
         Double synced = bridge.getCachedNetworkBalance(uuid);
         if (synced != null && Double.isFinite(synced)) {
            BigDecimal amount = this.amount(synced);
            if (amount != null) {
               BigDecimal clamped = this.clamp(amount);
               this.balances.put(uuid, clamped);
               this.data.set("players." + uuid + ".balance", clamped.toPlainString());
               return clamped.doubleValue();
            }
         }
      }
      return this.getOrCreate(player).doubleValue();
   }

   public synchronized double localBalanceDirect(UUID uuid) {
      if (uuid == null) {
         return 0.0;
      }
      BigDecimal existing = this.balances.get(uuid);
      if (existing != null) {
         return existing.doubleValue();
      }
      BigDecimal starting = this.amount(this.plugin.getConfig().getDouble("economy.starting-balance", 0.0));
      return starting == null ? 0.0 : this.clamp(starting).doubleValue();
   }

   public synchronized double balanceReadOnly(OfflinePlayer player) {
      if (player == null) {
         return 0.0;
      }
      UUID uuid = player.getUniqueId();
      MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
      if (bridge != null && bridge.hasAuthoritativeMoneySnapshot() && !bridge.isOnlineLocally(uuid)) {
         Double synced = bridge.getCachedNetworkBalance(uuid);
         return synced != null && Double.isFinite(synced) ? Math.max(0.0, synced) : 0.0;
      }
      return this.localBalanceDirect(uuid);
   }

   @Override
   public synchronized boolean has(OfflinePlayer player, double amount) {
      if (player == null) {
         return false;
      }
      BigDecimal value = this.amount(amount);
      return value != null && value.signum() >= 0 && this.getOrCreate(player).compareTo(value) >= 0;
   }

   @Override
   public synchronized boolean withdraw(OfflinePlayer player, double amount) {
      BigDecimal value = this.amount(amount);
      if (player != null && value != null && value.signum() >= 0) {
         BigDecimal current = this.getOrCreate(player);
         BigDecimal next = current.subtract(value);
         if (next.compareTo(this.effectiveMinimumBalance()) < 0) {
            return false;
         }
         return this.set(player, next);
      }
      return false;
   }

   @Override
   public synchronized boolean deposit(OfflinePlayer player, double amount) {
      BigDecimal value = this.amount(amount);
      if (player != null && value != null && value.signum() >= 0) {
         BigDecimal next = this.getOrCreate(player).add(value);
         return next.compareTo(this.maximumBalance()) > 0 ? false : this.set(player, next);
      }
      return false;
   }

   public synchronized boolean transfer(OfflinePlayer from, OfflinePlayer to, double amount) {
      if (from == null || to == null || from.getUniqueId().equals(to.getUniqueId())) {
         return false;
      }
      BigDecimal value = this.amount(amount);
      if (value == null || value.signum() <= 0) {
         return false;
      }
      BigDecimal senderCurrent = this.getOrCreate(from);
      BigDecimal senderNext = senderCurrent.subtract(value);
      if (senderNext.compareTo(this.effectiveMinimumBalance()) < 0) {
         return false;
      }
      BigDecimal targetCurrent = this.getOrCreate(to);
      BigDecimal targetNext = targetCurrent.add(value);
      if (targetNext.compareTo(this.maximumBalance()) > 0) {
         return false;
      }

      UUID fromId = from.getUniqueId();
      UUID toId = to.getUniqueId();
      this.balances.put(fromId, senderNext);
      this.balances.put(toId, targetNext);
      this.data.set("players." + fromId + ".balance", senderNext.toPlainString());
      this.data.set("players." + toId + ".balance", targetNext.toPlainString());
      this.rememberPlayerNameInMemory(fromId, from.getName());
      this.rememberPlayerNameInMemory(toId, to.getName());
      if (this.save()) {
         MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
         if (bridge != null) {
            bridge.notifyBalanceChanged(fromId, this.playerNames.get(fromId), senderNext.doubleValue(), false);
            bridge.notifyBalanceChanged(toId, this.playerNames.get(toId), targetNext.doubleValue(), false);
         }
         return true;
      }
      this.balances.put(fromId, senderCurrent);
      this.balances.put(toId, targetCurrent);
      this.data.set("players." + fromId + ".balance", senderCurrent.toPlainString());
      this.data.set("players." + toId + ".balance", targetCurrent.toPlainString());
      return false;
   }

   public synchronized boolean setBalance(OfflinePlayer player, double amount) {
      BigDecimal value = this.amount(amount);
      return player != null
         && value != null
         && value.compareTo(this.effectiveMinimumBalance()) >= 0
         && value.compareTo(this.maximumBalance()) <= 0
         && this.set(player, value);
   }

   public synchronized boolean reset(OfflinePlayer player) {
      BigDecimal zero = BigDecimal.ZERO.setScale(this.fractionalDigits, RoundingMode.HALF_UP);
      return this.set(player, this.clamp(zero));
   }

   public synchronized boolean hasAccount(OfflinePlayer player) {
      return player != null && this.balances.containsKey(player.getUniqueId());
   }

   public synchronized UUID findUuidByName(String name) {
      if (name == null || name.isBlank()) {
         return null;
      }
      for (Map.Entry<UUID, String> entry : this.playerNames.entrySet()) {
         if (name.equalsIgnoreCase(entry.getValue())) {
            return entry.getKey();
         }
      }
      return null;
   }

   public synchronized double roundAmount(double value) {
      BigDecimal rounded = this.amount(value);
      return rounded == null ? 0.0 : rounded.doubleValue();
   }

   public synchronized Map<UUID, Double> balancesSnapshot() {
      Map<UUID, Double> result = new LinkedHashMap<>();
      this.balances.forEach((uuid, amount) -> result.put(uuid, amount.doubleValue()));
      return result;
   }

   public synchronized String knownPlayerName(UUID uuid) {
      String name = this.playerNames.get(uuid);
      if (name == null || name.isBlank()) {
         name = this.data.getString("players." + uuid + ".name");
      }

      boolean fromEssentials = name == null || name.isBlank();
      if (fromEssentials) {
         name = this.essentialsPlayerName(uuid);
      }

      if (name != null && !name.isBlank()) {
         this.playerNames.put(uuid, name);
         this.data.set("players." + uuid + ".name", name);
         if (fromEssentials) {
            this.save();
         }
      }

      return name != null && !name.isBlank() ? name : null;
   }

   public synchronized void rememberPlayerName(UUID uuid, String name) {
      if (uuid != null && name != null && !name.isBlank()) {
         boolean changed = false;
         for (Map.Entry<UUID, String> entry : new java.util.ArrayList<>(this.playerNames.entrySet())) {
            if (!uuid.equals(entry.getKey()) && name.equalsIgnoreCase(entry.getValue())) {
               this.playerNames.remove(entry.getKey());
            }
         }
         String previous = this.knownPlayerName(uuid);
         if (!name.equals(previous)) {
            this.playerNames.put(uuid, name);
            this.data.set("players." + uuid + ".name", name);
            changed = true;
         }
         if (changed) {
            this.save();
         }
      }
   }

   @Override
   public String format(double amount) {
      NumberFormat format = NumberFormat.getNumberInstance(Locale.GERMANY);
      int digits = this.fractionalDigits;
      format.setMinimumFractionDigits(digits);
      format.setMaximumFractionDigits(digits);
      String number = format.format(amount);
      String symbol = this.plugin.getConfig().getString("economy.currency.symbol", "$");
      return this.plugin.getConfig().getString("economy.currency.position", "suffix").equalsIgnoreCase("prefix")
         ? symbol + number
         : number + (symbol.isEmpty() ? "" : " " + symbol);
   }

   @Override
   public String providerName() {
      return "GreenAttack-System";
   }

   public int fractionalDigits() {
      return this.fractionalDigits;
   }

   public String currencySingular() {
      return this.plugin.getConfig().getString("economy.currency.singular", "Dollar");
   }

   public String currencyPlural() {
      return this.plugin.getConfig().getString("economy.currency.plural", "Dollar");
   }

   private void loadBalances() {
      ConfigurationSection players = this.data.getConfigurationSection("players");
      if (players != null) {
         for (String key : players.getKeys(false)) {
            try {
               UUID uuid = UUID.fromString(key);
               String playerName = players.getString(key + ".name");
               if (playerName != null && !playerName.isBlank()) {
                  this.playerNames.put(uuid, playerName);
               }

               BigDecimal amount = this.amount(players.getString(key + ".balance"));
               if (amount != null) {
                  this.balances.put(uuid, this.clamp(amount));
               }
            } catch (IllegalArgumentException ignored) {
               this.plugin.getLogger().warning("Ungültige UUID in features/economy/balances.yml: " + key);
            }
         }
      }
   }

   private void importEssentialsBalancesIfAvailable() {
      if (this.plugin.getConfig().getBoolean("economy.import-essentials-userdata", true) && !this.data.getBoolean("meta.essentials-import-complete", false)) {
         File essentialsUsers = new File(this.plugin.getDataFolder().getParentFile(), "Essentials/userdata");
         File[] files = essentialsUsers.listFiles((directory, name) -> name.toLowerCase(Locale.ROOT).endsWith(".yml"));
         if (files != null && files.length != 0) {
            int imported = 0;

            for (File file : files) {
               String filename = file.getName();

               try {
                  UUID uuid = UUID.fromString(filename.substring(0, filename.length() - 4));
                  YamlConfiguration legacy = YamlConfiguration.loadConfiguration(file);
                  String playerName = legacy.getString("last-account-name");
                  if (playerName == null || playerName.isBlank()) {
                     playerName = legacy.getString("name");
                  }

                  if (playerName != null && !playerName.isBlank()) {
                     this.playerNames.put(uuid, playerName);
                     this.data.set("players." + uuid + ".name", playerName);
                  }

                  if (!this.balances.containsKey(uuid) && legacy.contains("money")) {
                     BigDecimal value = this.amount(legacy.getString("money"));
                     if (value != null) {
                        this.balances.put(uuid, this.clamp(value));
                        this.data.set("players." + uuid + ".balance", this.balances.get(uuid).toPlainString());
                        imported++;
                     }
                  }
               } catch (IllegalArgumentException ignored) {
                  this.plugin.getLogger().warning("Ein EssentialsX-Guthaben konnte wegen einer ungültigen UUID nicht importiert werden.");
               }
            }

            this.data.set("meta.essentials-import-complete", true);
            this.save();
            this.plugin.getLogger().info("EssentialsX-Guthabenimport abgeschlossen: " + imported + " Konten übernommen.");
         }
      }
   }

   private BigDecimal getOrCreate(OfflinePlayer player) {
      if (player == null) {
         return BigDecimal.ZERO.setScale(this.fractionalDigits, RoundingMode.HALF_UP);
      }

      UUID uuid = player.getUniqueId();
      BigDecimal value = this.balances.get(uuid);
      if (value == null) {
         value = this.amount(this.plugin.getConfig().getDouble("economy.starting-balance", 0.0));
         if (value == null) {
            value = BigDecimal.ZERO;
         }

         value = this.clamp(value);
         this.balances.put(uuid, value);
         this.data.set("players." + uuid + ".balance", value.toPlainString());
         this.rememberPlayerNameInMemory(uuid, player.getName());
         this.save();
      } else if (player.getName() != null) {
         String previousName = this.knownPlayerName(uuid);
         if (!player.getName().equals(previousName)) {
            this.rememberPlayerNameInMemory(uuid, player.getName());
            this.save();
         }
      }

      return value;
   }

   private boolean set(OfflinePlayer player, BigDecimal value) {
      if (player == null) {
         return false;
      }

      BigDecimal rounded = value.setScale(this.fractionalDigits, RoundingMode.HALF_UP);
      UUID uuid = player.getUniqueId();
      BigDecimal previous = this.balances.get(uuid);
      this.balances.put(uuid, rounded);
      this.data.set("players." + uuid + ".balance", rounded.toPlainString());
      this.rememberPlayerNameInMemory(uuid, player.getName());
      if (this.save()) {
         MySqlPlayerBridgeFeature bridge = this.plugin.getMySqlPlayerBridgeFeature();
         if (bridge != null) {
            bridge.notifyBalanceChanged(uuid, this.playerNames.get(uuid), rounded.doubleValue(), false);
         }
         return true;
      }

      if (previous == null) {
         this.balances.remove(uuid);
         this.data.set("players." + uuid + ".balance", null);
      } else {
         this.balances.put(uuid, previous);
         this.data.set("players." + uuid + ".balance", previous.toPlainString());
      }

      return false;
   }

   public synchronized void reconcileWithNetworkBalances(
      Map<UUID, Double> dbBalances,
      Map<UUID, String> dbNames,
      java.util.Set<UUID> protectedLocalUuids
   ) {
      if (dbBalances == null || this.data == null) {
         return;
      }
      boolean changed = false;
      if (dbNames != null) {
         for (Map.Entry<UUID, String> entry : dbNames.entrySet()) {
            UUID id = entry.getKey();
            String name = entry.getValue();
            if (id != null && name != null && !name.isBlank() && !name.equals(this.playerNames.get(id))) {
               this.playerNames.put(id, name);
               this.data.set("players." + id + ".name", name);
               changed = true;
            }
         }
      }
      for (Map.Entry<UUID, Double> entry : dbBalances.entrySet()) {
         UUID id = entry.getKey();
         Double raw = entry.getValue();
         if (id == null || raw == null || !Double.isFinite(raw) || (protectedLocalUuids != null && protectedLocalUuids.contains(id))) {
            continue;
         }
         BigDecimal parsed = this.amount(raw);
         if (parsed == null) {
            continue;
         }
         BigDecimal target = this.clamp(parsed);
         BigDecimal existing = this.balances.get(id);
         if (existing == null || existing.compareTo(target) != 0) {
            this.balances.put(id, target);
            this.data.set("players." + id + ".balance", target.toPlainString());
            changed = true;
         }
      }
      // Also zero out stale local-only ghost balances that no longer exist in the network DB
      BigDecimal zero = this.clamp(BigDecimal.ZERO.setScale(this.fractionalDigits, RoundingMode.HALF_UP));
      if (!dbBalances.isEmpty()) {
         for (Map.Entry<UUID, BigDecimal> localEntry : this.balances.entrySet()) {
            UUID id = localEntry.getKey();
            if ((protectedLocalUuids != null && protectedLocalUuids.contains(id)) || dbBalances.containsKey(id)) {
               continue;
            }
            if (localEntry.getValue().compareTo(zero) != 0) {
               localEntry.setValue(zero);
               this.data.set("players." + id + ".balance", zero.toPlainString());
               changed = true;
            }
         }
      }
      if (changed) {
         this.save();
      }
   }

   private void rememberPlayerNameInMemory(UUID uuid, String name) {
      if (name != null && !name.isBlank()) {
         this.playerNames.put(uuid, name);
         this.data.set("players." + uuid + ".name", name);
      }
   }

   private String essentialsPlayerName(UUID uuid) {
      File userFile = new File(new File(this.plugin.getDataFolder().getParentFile(), "Essentials/userdata"), uuid + ".yml");
      if (!userFile.isFile()) {
         return null;
      }

      YamlConfiguration userData = YamlConfiguration.loadConfiguration(userFile);
      String name = userData.getString("last-account-name");
      if (name == null || name.isBlank()) {
         name = userData.getString("name");
      }

      return name != null && !name.isBlank() ? name : null;
   }

   private BigDecimal amount(double value) {
      return Double.isFinite(value) ? this.amount(BigDecimal.valueOf(value)) : null;
   }

   private BigDecimal amount(String value) {
      if (value == null) {
         return null;
      }

      try {
         return this.amount(new BigDecimal(value.replace(',', '.')));
      } catch (NumberFormatException exception) {
         return null;
      }
   }

   private BigDecimal amount(BigDecimal value) {
      return value.setScale(this.fractionalDigits, RoundingMode.HALF_UP);
   }

   private BigDecimal clamp(BigDecimal amount) {
      BigDecimal max = this.maximumBalance();
      if (amount.compareTo(max) > 0) {
         return max;
      }
      BigDecimal min = this.effectiveMinimumBalance();
      return amount.compareTo(min) < 0 ? min : amount;
   }

   private BigDecimal effectiveMinimumBalance() {
      BigDecimal configured = this.minimumBalance();
      if (!this.plugin.getConfig().getBoolean("economy.allow-negative", false)) {
         BigDecimal zero = BigDecimal.ZERO.setScale(this.fractionalDigits, RoundingMode.HALF_UP);
         return configured.compareTo(zero) < 0 ? zero : configured;
      }
      return configured;
   }

   private BigDecimal minimumBalance() {
      BigDecimal parsed = this.amount(this.plugin.getConfig().getDouble("economy.minimum-balance", 0.0));
      return parsed == null ? BigDecimal.ZERO.setScale(this.fractionalDigits, RoundingMode.HALF_UP) : parsed;
   }

   private BigDecimal maximumBalance() {
      BigDecimal parsed = this.amount(this.plugin.getConfig().getDouble("economy.maximum-balance", 1.0E12));
      return parsed == null ? this.amount(BigDecimal.valueOf(1.0E12)) : parsed;
   }

   private boolean save() {
      if (this.balances.isEmpty() && this.balancesFile.isFile() && this.balancesFile.length() > 20L) {
         this.plugin.getLogger().severe("Economy-Speicherschutz: Leerer Kontostand-Cache darf bestehende balances.yml nicht überschreiben!");
         return false;
      }
      Path target = this.balancesFile.toPath();
      Path backup = this.backupFile.toPath();
      Path parent = target.getParent();
      Path temp = null;
      try {
         if (parent != null) {
            Files.createDirectories(parent);
         }
         temp = Files.createTempFile(parent, "balances-", ".tmp");
         this.data.save(temp.toFile());
         try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
            channel.force(true);
         } catch (IOException ignored) {
         }
         if (Files.isRegularFile(target) && Files.size(target) > 20L) {
            try {
               Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
            }
         }
         try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
         } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
         }
         if (!Files.isRegularFile(backup) && Files.isRegularFile(target) && Files.size(target) > 0L) {
            try {
               Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
            }
         }
         return true;
      } catch (IOException exception) {
         this.plugin.getLogger().severe("Economy-Guthaben konnten nicht gespeichert werden: " + exception.getMessage());
         return false;
      } finally {
         if (temp != null) {
            try {
               Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
         }
      }
   }
}
