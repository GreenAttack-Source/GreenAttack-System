package de.greenattack.system.features.ah;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

/** Alle Angebote, Orders und Abholfächer, im Speicher und in features/aktionshaus/markt-daten.yml gespeichert (atomar, gebündelt). */
public final class AhStore {
   public static final class Auction {
      public final long id;
      public final UUID seller;
      public final String sellerName;
      public final ItemStack item;
      public final double price;
      public final long created;
      public final long expires;

      public Auction(long id, UUID seller, String sellerName, ItemStack item, double price, long created, long expires) {
         this.id = id;
         this.seller = seller;
         this.sellerName = sellerName;
         this.item = item;
         this.price = price;
         this.created = created;
         this.expires = expires;
      }
   }

   public static final class Order {
      public final long id;
      public final UUID buyer;
      public final String buyerName;
      public final Material material;
      public final int amount;
      public int filled;
      public final double price;
      public final long created;
      public final long expires;

      public Order(long id, UUID buyer, String buyerName, Material material, int amount, int filled, double price, long created, long expires) {
         this.id = id;
         this.buyer = buyer;
         this.buyerName = buyerName;
         this.material = material;
         this.amount = amount;
         this.filled = filled;
         this.price = price;
         this.created = created;
         this.expires = expires;
      }

      public int remaining() {
         return this.amount - this.filled;
      }
   }

   public final Map<Long, Auction> auctions = new LinkedHashMap<>();
   public final Map<Long, Order> orders = new LinkedHashMap<>();
   public final Map<UUID, List<ItemStack>> claims = new HashMap<>();
   public long nextId = 1L;

   private final GreenAttackSystemPlugin plugin;
   private final File file;
   private boolean dirty;

   public AhStore(GreenAttackSystemPlugin plugin, File file) {
      this.plugin = plugin;
      this.file = file;
      File parent = file.getParentFile();
      if (parent != null && !parent.isDirectory()) {
         parent.mkdirs();
      }
   }

   public long newId() {
      return this.nextId++;
   }

   public void markDirty() {
      this.dirty = true;
   }

   private static String encode(ItemStack item) {
      return Base64.getEncoder().encodeToString(item.serializeAsBytes());
   }

   private static ItemStack decode(String s) {
      return ItemStack.deserializeBytes(Base64.getDecoder().decode(s));
   }

   public void load() {
      this.auctions.clear();
      this.orders.clear();
      this.claims.clear();
      if (!this.file.exists()) {
         return;
      }
      YamlConfiguration y = YamlConfiguration.loadConfiguration(this.file);
      this.nextId = Math.max(1L, y.getLong("next", 1L));
      ConfigurationSection a = y.getConfigurationSection("auctions");
      if (a != null) {
         for (String k : a.getKeys(false)) {
            try {
               long id = Long.parseLong(k);
               this.auctions.put(
                  id,
                  new Auction(
                     id,
                     UUID.fromString(a.getString(k + ".seller")),
                     a.getString(k + ".name", "?"),
                     decode(a.getString(k + ".item")),
                     a.getDouble(k + ".price"),
                     a.getLong(k + ".created"),
                     a.getLong(k + ".expires")
                  )
               );
               this.nextId = Math.max(this.nextId, id + 1L);
            } catch (RuntimeException ex) {
               this.plugin.getLogger().warning("Aktionshaus: Kaputtes Angebot übersprungen (" + k + "): " + ex.getMessage());
            }
         }
      }
      ConfigurationSection o = y.getConfigurationSection("orders");
      if (o != null) {
         for (String k : o.getKeys(false)) {
            try {
               long id = Long.parseLong(k);
               Material m = Material.valueOf(o.getString(k + ".material"));
               this.orders.put(
                  id,
                  new Order(
                     id,
                     UUID.fromString(o.getString(k + ".buyer")),
                     o.getString(k + ".name", "?"),
                     m,
                     o.getInt(k + ".amount"),
                     o.getInt(k + ".filled"),
                     o.getDouble(k + ".price"),
                     o.getLong(k + ".created"),
                     o.getLong(k + ".expires")
                  )
               );
               this.nextId = Math.max(this.nextId, id + 1L);
            } catch (RuntimeException ex) {
               this.plugin.getLogger().warning("Aktionshaus: Kaputte Order übersprungen (" + k + "): " + ex.getMessage());
            }
         }
      }
      ConfigurationSection c = y.getConfigurationSection("claims");
      if (c != null) {
         for (String k : c.getKeys(false)) {
            try {
               List<ItemStack> list = new ArrayList<>();
               for (String s : c.getStringList(k)) {
                  list.add(decode(s));
               }
               if (!list.isEmpty()) {
                  this.claims.put(UUID.fromString(k), list);
               }
            } catch (RuntimeException ex) {
               this.plugin.getLogger().warning("Aktionshaus: Kaputtes Abholfach übersprungen (" + k + "): " + ex.getMessage());
            }
         }
      }
   }

   /**
    * Übernimmt eventuell vorhandene alte Angebote / Rückgabe-Items aus dem früheren Aktionshaus (storage.listings / storage.return-items)
    * verlustfrei in die neuen Abholfächer (claims).
    */
   public boolean migrateLegacyStorage(YamlConfiguration legacyConfig) {
      if (legacyConfig == null) {
         return false;
      }
      boolean migratedAny = false;
      ConfigurationSection oldListings = legacyConfig.getConfigurationSection("storage.listings");
      if (oldListings != null) {
         for (String id : oldListings.getKeys(false)) {
            try {
               String sellerRaw = oldListings.getString(id + ".seller");
               ItemStack item = oldListings.getItemStack(id + ".item");
               if (sellerRaw != null && item != null && !item.getType().isAir()) {
                  UUID sellerId = UUID.fromString(sellerRaw);
                  this.claims.computeIfAbsent(sellerId, k -> new ArrayList<>()).add(item.clone());
                  migratedAny = true;
               }
            } catch (RuntimeException ignored) {
            }
         }
         legacyConfig.set("storage.listings", null);
      }
      ConfigurationSection oldReturns = legacyConfig.getConfigurationSection("storage.return-items");
      if (oldReturns != null) {
         for (String uuidRaw : oldReturns.getKeys(false)) {
            try {
               UUID ownerId = UUID.fromString(uuidRaw);
               ConfigurationSection playerSec = oldReturns.getConfigurationSection(uuidRaw);
               if (playerSec != null) {
                  for (String entry : playerSec.getKeys(false)) {
                     ItemStack item = playerSec.getItemStack(entry);
                     if (item != null && !item.getType().isAir()) {
                        this.claims.computeIfAbsent(ownerId, k -> new ArrayList<>()).add(item.clone());
                        migratedAny = true;
                     }
                  }
               }
            } catch (RuntimeException ignored) {
            }
         }
         legacyConfig.set("storage.return-items", null);
      }
      if (migratedAny) {
         this.markDirty();
         this.plugin.getLogger().info("Aktionshaus: Bestehende Angebote/Rückgaben aus dem alten Aktionshaus wurden sicher ins Abholfach (/ah claim) übernommen.");
      }
      return oldListings != null || oldReturns != null;
   }

   private String serialize() {
      YamlConfiguration y = new YamlConfiguration();
      y.set("next", this.nextId);
      for (Auction a : this.auctions.values()) {
         String p = "auctions." + a.id;
         y.set(p + ".seller", a.seller.toString());
         y.set(p + ".name", a.sellerName);
         y.set(p + ".item", encode(a.item));
         y.set(p + ".price", a.price);
         y.set(p + ".created", a.created);
         y.set(p + ".expires", a.expires);
      }
      for (Order o : this.orders.values()) {
         String p = "orders." + o.id;
         y.set(p + ".buyer", o.buyer.toString());
         y.set(p + ".name", o.buyerName);
         y.set(p + ".material", o.material.name());
         y.set(p + ".amount", o.amount);
         y.set(p + ".filled", o.filled);
         y.set(p + ".price", o.price);
         y.set(p + ".created", o.created);
         y.set(p + ".expires", o.expires);
      }
      for (Map.Entry<UUID, List<ItemStack>> e : this.claims.entrySet()) {
         if (e.getValue().isEmpty()) {
            continue;
         }
         List<String> list = new ArrayList<>();
         for (ItemStack it : e.getValue()) {
            list.add(encode(it));
         }
         y.set("claims." + e.getKey(), list);
      }
      return y.saveToString();
   }

   private synchronized void write(String text) {
      try {
         File parent = this.file.getParentFile();
         if (parent != null && !parent.isDirectory()) {
            parent.mkdirs();
         }
         File tmp = new File(parent, this.file.getName() + ".tmp");
         Files.writeString(tmp.toPath(), text, StandardCharsets.UTF_8);
         try {
            Files.move(tmp.toPath(), this.file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
         } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(tmp.toPath(), this.file.toPath(), StandardCopyOption.REPLACE_EXISTING);
         }
      } catch (IOException ex) {
         this.plugin.getLogger().severe("Aktionshaus: markt-daten.yml konnte nicht gespeichert werden: " + ex.getMessage());
      }
   }

   /** Schreibt geänderte Daten im Hintergrund auf die Festplatte. */
   public void flushIfDirty() {
      if (!this.dirty) {
         return;
      }
      this.dirty = false;
      String text = this.serialize();
      if (this.plugin.isEnabled()) {
         Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> this.write(text));
      } else {
         this.write(text);
      }
   }

   public void saveNow() {
      this.dirty = false;
      this.write(this.serialize());
   }
}
