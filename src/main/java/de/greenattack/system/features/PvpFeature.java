package de.greenattack.system.features;

import de.greenattack.system.GreenAttackSystemPlugin;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

public final class PvpFeature extends FeatureModule implements CommandExecutor, TabCompleter, Listener {
   public static final String USE_PERMISSION = "system.pvp";
   public static final String ADMIN_PERMISSION = "system.pvp.admin";
   private static final Set<String> HARMFUL_EFFECT_KEYS = Set.of(
      "instant_damage",
      "poison",
      "wither",
      "slowness",
      "weakness",
      "blindness",
      "darkness"
   );

   private final File playersFile;
   private final Map<UUID, Boolean> pvpStates = new ConcurrentHashMap<>();
   private final Map<UUID, Long> lastCombatMs = new ConcurrentHashMap<>();
   private final Map<UUID, Long> noticeCooldownMs = new ConcurrentHashMap<>();
   private volatile boolean defaultPvpEnabled;
   private volatile String textPvpOn = "&a&lPVP an";
   private volatile String textPvpOff = "&c&lPVP aus";
   private volatile String textInDuel = "&e&lIm Duel";
   private volatile boolean keepInvWhenPvpOn = false;
   private volatile boolean keepInvWhenPvpOff = true;
   private volatile Object lastTabEventBus;
   private volatile Object lastTabPlaceholderManager;
   private volatile Object tabPvpPlaceholder;

   public PvpFeature(GreenAttackSystemPlugin plugin) {
      super(plugin, "pvp");
      this.playersFile = this.featureFile("players.yml");
      this.refreshCachedSettings();
      this.loadPlayerStates();
      plugin.getServer().getPluginManager().registerEvents(this, plugin);
      this.registerPlaceholders();
      Bukkit.getScheduler().runTaskTimer(plugin, this::ensureTabPlaceholderRegistered, 20L, 20L);
   }

   public void reloadFeature() {
      this.reload();
      this.refreshCachedSettings();
      this.loadPlayerStates();
      this.registerPlaceholders();
   }

   public void shutdownFeature() {
      this.savePlayerStates();
   }

   private void refreshCachedSettings() {
      this.defaultPvpEnabled = this.config.getBoolean("default-pvp", false);
      this.textPvpOn = firstString(this.config, "&a&lPVP an", "PVP.An.Text", "pvp.an.text");
      this.textPvpOff = firstString(this.config, "&c&lPVP aus", "PVP.Aus.Text", "pvp.aus.text");
      this.textInDuel = firstString(this.config, "&e&lIm Duel", "PVP.Duel.Text", "pvp.duel.text");
      this.keepInvWhenPvpOn = firstBoolean(this.config, false, "PVP.An.Keep-Inventory", "PVP.An.Keep Inventory", "pvp.an.keep-inventory");
      this.keepInvWhenPvpOff = firstBoolean(this.config, true, "PVP.Aus.Keep-Inventory", "PVP.Aus.Keep Inventory", "pvp.aus.keep-inventory");
      boolean changed = false;
      if (!this.config.contains("PVP.Duel.Text") && !this.config.contains("pvp.duel.text")) {
         this.config.set("PVP.Duel.Text", "&e&lIm Duel");
         changed = true;
      }
      String toggledOn = this.config.getString("messages.toggled-on", "");
      if (toggledOn != null && toggledOn.contains("%keep_inventory%")) {
         this.config.set("messages.toggled-on", "&aDein PvP ist jetzt &a&lAN&a.");
         changed = true;
      }
      String toggledOff = this.config.getString("messages.toggled-off", "");
      if (toggledOff != null && toggledOff.contains("%keep_inventory%")) {
         this.config.set("messages.toggled-off", "&cDein PvP ist jetzt &c&lAUS&c.");
         changed = true;
      }
      if (changed) {
         this.save();
      }
   }

   static String firstString(org.bukkit.configuration.ConfigurationSection cfg, String fallback, String... paths) {
      if (cfg != null) {
         for (String path : paths) {
            if (cfg.contains(path)) {
               String val = cfg.getString(path);
               if (val != null && !val.isBlank()) {
                  return val;
               }
            }
         }
      }
      return fallback;
   }

   static boolean firstBoolean(org.bukkit.configuration.ConfigurationSection cfg, boolean fallback, String... paths) {
      if (cfg != null) {
         for (String path : paths) {
            if (cfg.contains(path)) {
               return cfg.getBoolean(path, fallback);
            }
         }
      }
      return fallback;
   }

   public boolean isPvpEnabled(UUID playerId) {
      if (playerId == null) {
         return this.defaultPvpEnabled;
      }
      BountyFeature bounty = this.plugin.getBountyFeature();
      if (bounty != null && bounty.hasActiveBounty(playerId)) {
         return true;
      }
      Boolean explicit = this.pvpStates.get(playerId);
      return explicit != null ? explicit : this.defaultPvpEnabled;
   }

   public boolean isKeepInventoryActiveFor(UUID playerId) {
      return this.isPvpEnabled(playerId) ? this.keepInvWhenPvpOn : this.keepInvWhenPvpOff;
   }

   public static String resolvePlaceholderText(boolean inDuel, boolean pvpEnabled, String duelText, String pvpOnText, String pvpOffText) {
      return resolvePlaceholderText(inDuel, null, pvpEnabled, duelText, pvpOnText, pvpOffText);
   }

   public static String resolvePlaceholderText(boolean inDuel, String bountyText, boolean pvpEnabled, String duelText, String pvpOnText, String pvpOffText) {
      if (inDuel) {
         return duelText;
      }
      if (bountyText != null && !bountyText.isBlank()) {
         return bountyText;
      }
      return pvpEnabled ? pvpOnText : pvpOffText;
   }

   public String getRawPlaceholder(UUID playerId) {
      DuelFeature duel = this.plugin.getDuelFeature();
      boolean inDuel = duel != null && duel.isEnabled() && duel.isInDuel(playerId);
      BountyFeature bounty = this.plugin.getBountyFeature();
      String bountyText = (bounty != null && bounty.hasActiveBounty(playerId)) ? bounty.getPvpPlaceholderText(playerId) : null;
      return resolvePlaceholderText(inDuel, bountyText, this.isPvpEnabled(playerId), this.textInDuel, this.textPvpOn, this.textPvpOff);
   }

   public void refreshPlaceholder(UUID playerId) {
      this.pushTabPlaceholderUpdate(playerId);
   }

   public String getFormattedPlaceholder(UUID playerId) {
      return ChatColor.translateAlternateColorCodes('&', this.getRawPlaceholder(playerId));
   }

   @Override
   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!this.isEnabled()) {
         this.sendPath(sender, "messages.disabled", "&cDas PvP-Feature ist derzeit deaktiviert.");
         return true;
      }
      if (!this.hasFeaturePermission(sender, USE_PERMISSION) && !this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         this.sendPath(sender, "messages.no-permission", "&cDafür hast du keine Berechtigung.");
         return true;
      }

      if (args.length == 0) {
         if (!(sender instanceof Player player)) {
            this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
            return true;
         }
         // Check current PvP / per-player Keep-Inventory state and toggle to the opposite state
         boolean currentlyPvpOn = this.isPvpEnabled(player.getUniqueId());
         boolean targetPvpOn = !currentlyPvpOn;
         this.applyPlayerToggle(player, targetPvpOn);
         return true;
      }

      Boolean directFlag = parseToggleArg(args[0]);
      if (directFlag != null && args.length == 1) {
         if (!(sender instanceof Player player)) {
            this.sendPath(sender, "messages.player-only", "&cDiesen Befehl können nur Spieler verwenden.");
            return true;
         }
         this.applyPlayerToggle(player, directFlag);
         return true;
      }

      if (this.hasFeaturePermission(sender, ADMIN_PERMISSION) && (args.length == 1 || args.length == 2)) {
         Player target = Bukkit.getPlayerExact(args[0]);
         if (target != null) {
            boolean nextState;
            if (args.length == 2) {
               Boolean parsed = parseToggleArg(args[1]);
               if (parsed == null) {
                  this.sendPath(sender, "messages.usage", "&7Verwendung: &f/pvp [an|aus]");
                  return true;
               }
               nextState = parsed;
            } else {
               nextState = !this.isPvpEnabled(target.getUniqueId());
            }
            this.setPvpState(target.getUniqueId(), target.getName(), nextState);
            this.notifySelfToggle(target, nextState);
            if (!sender.equals(target)) {
               this.send(
                  sender,
                  this.text("messages.toggled-other", "&7PvP für &e%player% &7auf %state% &7gesetzt.")
                     .replace("%player%", target.getName())
                     .replace("%state%", nextState ? this.textPvpOn : this.textPvpOff)
               );
            }
            return true;
         }
      }

      this.sendPath(sender, "messages.usage", "&7Verwendung: &f/pvp [an|aus]");
      return true;
   }

   private void applyPlayerToggle(Player player, boolean targetPvpOn) {
      UUID id = player.getUniqueId();
      if (!targetPvpOn) {
         BountyFeature bounty = this.plugin.getBountyFeature();
         if (bounty != null && bounty.hasActiveBounty(id)) {
            this.send(player, bounty.getPvpLockedMessage(id));
            return;
         }
      }
      if (!targetPvpOn && this.isPvpEnabled(id) && !this.hasFeaturePermission(player, ADMIN_PERMISSION)) {
         int cooldownSec = Math.max(0, this.config.getInt("combat-cooldown-seconds", 10));
         if (cooldownSec > 0) {
            Long lastCombat = this.lastCombatMs.get(id);
            long now = System.currentTimeMillis();
            if (lastCombat != null && (now - lastCombat) < cooldownSec * 1000L) {
               long remaining = Math.max(1L, ((cooldownSec * 1000L) - (now - lastCombat) + 999L) / 1000L);
               this.send(
                  player,
                  this.text("messages.in-combat", "&cDu bist noch im Kampf! Bitte warte noch &e%seconds%s&c, bevor du PvP ausschaltest.")
                     .replace("%seconds%", Long.toString(remaining))
               );
               return;
            }
         }
      }
      this.setPvpState(id, player.getName(), targetPvpOn);
      this.notifySelfToggle(player, targetPvpOn);
   }

   private void notifySelfToggle(Player player, boolean pvpOn) {
      if (pvpOn) {
         this.send(player, this.text("messages.toggled-on", "&aDein PvP ist jetzt &a&lAN&a."));
      } else {
         this.send(player, this.text("messages.toggled-off", "&cDein PvP ist jetzt &c&lAUS&c."));
      }
   }

   private static Boolean parseToggleArg(String arg) {
      if (arg == null) {
         return null;
      }
      return switch (arg.trim().toLowerCase(Locale.ROOT)) {
         case "an", "on", "true", "ein", "enable" -> Boolean.TRUE;
         case "aus", "off", "false", "disable" -> Boolean.FALSE;
         default -> null;
      };
   }

   private void setPvpState(UUID uuid, String name, boolean pvpEnabled) {
      this.pvpStates.put(uuid, pvpEnabled);
      this.savePlayerStatesAsync(uuid, name);
      this.pushTabPlaceholderUpdate(uuid);
   }

   private boolean isInActiveDuelTogether(UUID a, UUID b) {
      DuelFeature duel = this.plugin.getDuelFeature();
      return duel != null && duel.areInSameActiveDuel(a, b);
   }

   @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
   public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
      if (!this.isEnabled() || !(event.getEntity() instanceof Player victim)) {
         return;
      }
      Player attacker = resolveAttacker(event.getDamager());
      if (attacker == null || attacker.equals(victim)) {
         return;
      }
      if (this.isInActiveDuelTogether(attacker.getUniqueId(), victim.getUniqueId())) {
         return;
      }
      if (!this.isPvpEnabled(attacker.getUniqueId())) {
         event.setCancelled(true);
         this.sendThrottled(attacker, this.text("messages.attacker-pvp-off", "&cDein PvP ist ausgeschaltet! Nutze &e/pvp&c, um PvP zu aktivieren."));
         return;
      }
      if (!this.isPvpEnabled(victim.getUniqueId())) {
         event.setCancelled(true);
         this.sendThrottled(
            attacker,
            this.text("messages.victim-pvp-off", "&e%player% &chat PvP ausgeschaltet.").replace("%player%", victim.getName())
         );
      }
   }

   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onPvpCombatMonitor(EntityDamageByEntityEvent event) {
      if (!this.isEnabled() || !(event.getEntity() instanceof Player victim)) {
         return;
      }
      Player attacker = resolveAttacker(event.getDamager());
      if (attacker == null || attacker.equals(victim)) {
         return;
      }
      long now = System.currentTimeMillis();
      this.lastCombatMs.put(attacker.getUniqueId(), now);
      this.lastCombatMs.put(victim.getUniqueId(), now);
   }

   @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
   public void onEntityCombustByEntity(EntityCombustByEntityEvent event) {
      if (!this.isEnabled() || !(event.getEntity() instanceof Player victim)) {
         return;
      }
      Player attacker = resolveAttacker(event.getCombuster());
      if (attacker != null && !attacker.equals(victim)
         && !this.isInActiveDuelTogether(attacker.getUniqueId(), victim.getUniqueId())
         && (!this.isPvpEnabled(attacker.getUniqueId()) || !this.isPvpEnabled(victim.getUniqueId()))) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
   public void onPotionSplash(PotionSplashEvent event) {
      if (!this.isEnabled() || !(event.getPotion().getShooter() instanceof Player attacker)) {
         return;
      }
      if (!hasHarmfulEffect(event.getPotion().getEffects())) {
         return;
      }
      for (LivingEntity entity : event.getAffectedEntities()) {
         if (entity instanceof Player victim && !victim.equals(attacker)) {
            if (this.isInActiveDuelTogether(attacker.getUniqueId(), victim.getUniqueId())) {
               continue;
            }
            if (!this.isPvpEnabled(attacker.getUniqueId()) || !this.isPvpEnabled(victim.getUniqueId())) {
               event.setIntensity(victim, 0.0);
            }
         }
      }
   }

   @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
   public void onAreaEffectCloud(AreaEffectCloudApplyEvent event) {
      if (!this.isEnabled() || !(event.getEntity().getSource() instanceof Player attacker)) {
         return;
      }
      if (!hasHarmfulEffect(event.getEntity().getCustomEffects())
         && (event.getEntity().getBasePotionType() == null || !hasHarmfulEffect(event.getEntity().getBasePotionType().getPotionEffects()))) {
         return;
      }
      event.getAffectedEntities().removeIf(entity ->
         entity instanceof Player victim
            && !victim.equals(attacker)
            && !this.isInActiveDuelTogether(attacker.getUniqueId(), victim.getUniqueId())
            && (!this.isPvpEnabled(attacker.getUniqueId()) || !this.isPvpEnabled(victim.getUniqueId()))
      );
   }

   @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
   public void onPlayerFish(PlayerFishEvent event) {
      if (!this.isEnabled() || !(event.getCaught() instanceof Player victim)) {
         return;
      }
      Player attacker = event.getPlayer();
      if (!attacker.equals(victim)
         && !this.isInActiveDuelTogether(attacker.getUniqueId(), victim.getUniqueId())
         && (!this.isPvpEnabled(attacker.getUniqueId()) || !this.isPvpEnabled(victim.getUniqueId()))) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onPlayerDeath(PlayerDeathEvent event) {
      if (!this.isEnabled()) {
         return;
      }
      Player player = event.getEntity();
      UUID id = player.getUniqueId();
      this.lastCombatMs.remove(id);
      DuelFeature duel = this.plugin.getDuelFeature();
      if (duel != null && duel.isInDuel(id)) {
         return;
      }
      if (this.isKeepInventoryActiveFor(id)) {
         event.setKeepInventory(true);
         event.getDrops().clear();
         event.setKeepLevel(true);
         event.setDroppedExp(0);
      }
   }

   @EventHandler
   public void onPlayerQuit(PlayerQuitEvent event) {
      UUID id = event.getPlayer().getUniqueId();
      this.lastCombatMs.remove(id);
      this.noticeCooldownMs.remove(id);
   }

   @EventHandler
   public void onPluginEnable(PluginEnableEvent event) {
      if ("TAB".equalsIgnoreCase(event.getPlugin().getName())) {
         this.lastTabEventBus = null;
         this.lastTabPlaceholderManager = null;
         this.tabPvpPlaceholder = null;
         this.registerPlaceholders();
         Bukkit.getScheduler().runTaskLater(this.plugin, this::ensureTabPlaceholderRegistered, 2L);
      }
   }

   private void sendThrottled(Player player, String message) {
      long now = System.currentTimeMillis();
      Long prev = this.noticeCooldownMs.get(player.getUniqueId());
      if (prev != null && (now - prev) < 1500L) {
         return;
      }
      this.noticeCooldownMs.put(player.getUniqueId(), now);
      this.send(player, message);
   }

   private static Player resolveAttacker(Entity damager) {
      if (damager instanceof Player player) {
         return player;
      }
      if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter) {
         return shooter;
      }
      if (damager instanceof TNTPrimed tnt && tnt.getSource() instanceof Player source) {
         return source;
      }
      if (damager instanceof AreaEffectCloud cloud && cloud.getSource() instanceof Player source) {
         return source;
      }
      return null;
   }

   private static boolean hasHarmfulEffect(Collection<PotionEffect> effects) {
      if (effects == null) {
         return false;
      }
      for (PotionEffect effect : effects) {
         if (effect != null && effect.getType() != null && HARMFUL_EFFECT_KEYS.contains(effect.getType().getKey().getKey())) {
            return true;
         }
      }
      return false;
   }

   @Override
   public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
      if (!this.isEnabled()) {
         return List.of();
      }
      List<String> out = new ArrayList<>();
      if (args.length == 1) {
         out.add("an");
         out.add("aus");
         if (this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
            for (Player online : Bukkit.getOnlinePlayers()) {
               out.add(online.getName());
            }
         }
      } else if (args.length == 2 && this.hasFeaturePermission(sender, ADMIN_PERMISSION)) {
         out.add("an");
         out.add("aus");
      }
      String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
      out.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(prefix));
      return out;
   }

   // ------------------------------------------------------------------ Placeholder (TAB %pvp%)

   private void registerPlaceholders() {
      if (!this.isEnabled()) {
         return;
      }
      if (Bukkit.getPluginManager().isPluginEnabled("TAB")) {
         this.registerTabNativePlaceholder(true);
      }
   }

   private void ensureTabPlaceholderRegistered() {
      if (!this.isEnabled() || !Bukkit.getPluginManager().isPluginEnabled("TAB")) {
         return;
      }
      this.registerTabNativePlaceholder(false);
   }

   @SuppressWarnings({"unchecked", "rawtypes"})
   private void registerTabNativePlaceholder(boolean force) {
      try {
         org.bukkit.plugin.Plugin tabPlugin = Bukkit.getPluginManager().getPlugin("TAB");
         if (tabPlugin == null || !tabPlugin.isEnabled()) {
            return;
         }
         ClassLoader tabLoader = tabPlugin.getClass().getClassLoader();
         Class<?> tabApiClass = Class.forName("me.neznamy.tab.api.TabAPI", true, tabLoader);
         Object tabApi = tabApiClass.getMethod("getInstance").invoke(null);
         if (tabApi == null) {
            return;
         }
         Object pm = tabApi.getClass().getMethod("getPlaceholderManager").invoke(tabApi);
         if (pm != null) {
            boolean needsRegister = force || pm != this.lastTabPlaceholderManager || this.tabPvpPlaceholder == null;
            if (!needsRegister) {
               try {
                  Object existing = pm.getClass().getMethod("getPlaceholder", String.class).invoke(pm, "%pvp%");
                  if (existing != this.tabPvpPlaceholder) {
                     needsRegister = true;
                  }
               } catch (Throwable ignored) {
               }
            }
            if (needsRegister) {
               Method registerPlayerPlaceholder = pm.getClass().getMethod("registerPlayerPlaceholder", String.class, int.class, Function.class);
               Function<Object, String> resolver = tabPlayer -> {
                  if (!this.isEnabled() || tabPlayer == null) {
                     return "";
                  }
                  try {
                     Object uidObj = tabPlayer.getClass().getMethod("getUniqueId").invoke(tabPlayer);
                     if (uidObj instanceof UUID uuid) {
                        return this.getFormattedPlaceholder(uuid);
                     }
                  } catch (Throwable ignored) {
                  }
                  return "";
               };
               this.tabPvpPlaceholder = registerPlayerPlaceholder.invoke(pm, "%pvp%", 250, resolver);
               this.lastTabPlaceholderManager = pm;
               for (Player online : Bukkit.getOnlinePlayers()) {
                  this.pushTabPlaceholderUpdate(online.getUniqueId());
               }
            }
         }

         Object eventBus = tabApi.getClass().getMethod("getEventBus").invoke(tabApi);
         if (eventBus != null && eventBus != this.lastTabEventBus) {
            Class<?> tabLoadEventClass = Class.forName("me.neznamy.tab.api.event.plugin.TabLoadEvent", true, tabLoader);
            Class<?> eventHandlerClass = Class.forName("me.neznamy.tab.api.event.EventHandler", true, tabLoader);
            Object handlerProxy = Proxy.newProxyInstance(
               tabLoader,
               new Class<?>[]{eventHandlerClass},
               (proxy, method, args) -> {
                  String name = method.getName();
                  if ("equals".equals(name)) {
                     return args != null && args.length > 0 && proxy == args[0];
                  }
                  if ("hashCode".equals(name)) {
                     return System.identityHashCode(proxy);
                  }
                  if ("toString".equals(name)) {
                     return "GreenAttackPvpTabLoadHandler";
                  }
                  if ("handle".equals(name) || "accept".equals(name)) {
                     this.lastTabPlaceholderManager = null;
                     this.tabPvpPlaceholder = null;
                     this.registerTabNativePlaceholder(true);
                     if (this.plugin.isEnabled()) {
                        Bukkit.getScheduler().runTaskLater(this.plugin, () -> this.registerTabNativePlaceholder(false), 2L);
                     }
                  }
                  return null;
               }
            );
            Method regMethod = eventBus.getClass().getMethod("register", Class.class, eventHandlerClass);
            regMethod.invoke(eventBus, (Class) tabLoadEventClass, handlerProxy);
            this.lastTabEventBus = eventBus;
         }
      } catch (Throwable ignored) {
      }
   }

   private void pushTabPlaceholderUpdate(UUID playerId) {
      if (playerId == null || this.tabPvpPlaceholder == null || !Bukkit.getPluginManager().isPluginEnabled("TAB")) {
         return;
      }
      try {
         org.bukkit.plugin.Plugin tabPlugin = Bukkit.getPluginManager().getPlugin("TAB");
         if (tabPlugin == null || !tabPlugin.isEnabled()) {
            return;
         }
         ClassLoader tabLoader = tabPlugin.getClass().getClassLoader();
         Class<?> tabApiClass = Class.forName("me.neznamy.tab.api.TabAPI", true, tabLoader);
         Object tabApi = tabApiClass.getMethod("getInstance").invoke(null);
         if (tabApi == null) {
            return;
         }
         Object tabPlayer = tabApi.getClass().getMethod("getPlayer", UUID.class).invoke(tabApi, playerId);
         if (tabPlayer == null) {
            return;
         }
         Class<?> tabPlayerClass = Class.forName("me.neznamy.tab.api.TabPlayer", true, tabLoader);
         Method updateValue = this.tabPvpPlaceholder.getClass().getMethod("updateValue", tabPlayerClass, Object.class);
         updateValue.invoke(this.tabPvpPlaceholder, tabPlayer, this.getFormattedPlaceholder(playerId));
      } catch (Throwable ignored) {
      }
   }

   // ------------------------------------------------------------------ Persistence (features/pvp/players.yml)

   private synchronized void loadPlayerStates() {
      this.pvpStates.clear();
      if (!this.playersFile.isFile()) {
         return;
      }
      YamlConfiguration data = YamlConfiguration.loadConfiguration(this.playersFile);
      ConfigurationSection sec = data.getConfigurationSection("players");
      if (sec == null) {
         return;
      }
      for (String key : sec.getKeys(false)) {
         try {
            UUID id = UUID.fromString(key);
            if (sec.contains(key + ".pvp")) {
               this.pvpStates.put(id, sec.getBoolean(key + ".pvp", this.defaultPvpEnabled));
            }
         } catch (IllegalArgumentException ignored) {
         }
      }
   }

   private void savePlayerStatesAsync(UUID changedUuid, String changedName) {
      if (!this.plugin.isEnabled()) {
         this.savePlayerStatesWithName(changedUuid, changedName);
         return;
      }
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> this.savePlayerStatesWithName(changedUuid, changedName));
   }

   private synchronized void savePlayerStates() {
      this.savePlayerStatesWithName(null, null);
   }

   private synchronized void savePlayerStatesWithName(UUID changedUuid, String changedName) {
      YamlConfiguration data = this.playersFile.isFile() ? YamlConfiguration.loadConfiguration(this.playersFile) : new YamlConfiguration();
      for (Map.Entry<UUID, Boolean> entry : this.pvpStates.entrySet()) {
         UUID id = entry.getKey();
         boolean pvpOn = entry.getValue();
         String base = "players." + id;
         data.set(base + ".pvp", pvpOn);
         data.set(base + ".keep-inventory", pvpOn ? this.keepInvWhenPvpOn : this.keepInvWhenPvpOff);
         if (changedUuid != null && changedUuid.equals(id) && changedName != null && !changedName.isBlank()) {
            data.set(base + ".name", changedName);
         }
      }
      Path target = this.playersFile.toPath();
      Path parent = target.getParent();
      Path temp = null;
      try {
         if (parent != null) {
            Files.createDirectories(parent);
         }
         temp = Files.createTempFile(parent, "pvp-players-", ".tmp");
         data.save(temp.toFile());
         try (FileChannel ch = FileChannel.open(temp, StandardOpenOption.WRITE)) {
            ch.force(true);
         } catch (IOException ignored) {
         }
         try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
         } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
         }
      } catch (IOException ex) {
         this.plugin.getLogger().warning("PvP-Spielerstatus konnte nicht gespeichert werden: " + ex.getMessage());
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
