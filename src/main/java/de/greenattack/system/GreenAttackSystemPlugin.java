package de.greenattack.system;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.sun.management.OperatingSystemMXBean;
import de.greenattack.system.economy.EconomyService;
import de.greenattack.system.economy.GreenAttackEconomyService;
import de.greenattack.system.features.AktionshausFeature;
import de.greenattack.system.features.AntiCheatFeature;
import de.greenattack.system.features.AdminFeature;
import de.greenattack.system.features.BountyFeature;
import de.greenattack.system.features.ClanFeature;
import de.greenattack.system.features.ClaimFeature;
import de.greenattack.system.features.CodeFeature;
import de.greenattack.system.features.CookieClickerFeature;
import de.greenattack.system.features.DiscordSyncFeature;
import de.greenattack.system.features.ECFeature;
import de.greenattack.system.features.EconomyFeature;
import de.greenattack.system.features.FlyFeature;
import de.greenattack.system.features.GamemodeFeature;
import de.greenattack.system.features.GeldMetaFeature;
import de.greenattack.system.features.CustomCommandsFeature;
import de.greenattack.system.features.HauptWorldCommand;
import de.greenattack.system.features.HomeFeature;
import de.greenattack.system.features.ISignFeature;
import de.greenattack.system.features.ItemDatabaseFeature;
import de.greenattack.system.features.ItemsAdderFeature;
import de.greenattack.system.features.DailyFeature;
import de.greenattack.system.features.KristallFeature;
import de.greenattack.system.features.KristallShopFeature;
import de.greenattack.system.features.LinksFeature;
import de.greenattack.system.features.QuestFeature;
import de.greenattack.system.features.TradeFeature;
import de.greenattack.system.features.KitFeature;
import de.greenattack.system.features.KontoFeature;
import de.greenattack.system.features.MarketFeature;
import de.greenattack.system.features.MonitoringFeature;
import de.greenattack.system.features.MsgFeature;
import de.greenattack.system.features.MySqlPlayerBridgeFeature;
import de.greenattack.system.features.NewsFeature;
import de.greenattack.system.features.OfflineTabCompleteBridge;
import de.greenattack.system.features.OneClickFeature;
import de.greenattack.system.features.ParkourFeature;
import de.greenattack.system.features.DuelFeature;
import de.greenattack.system.features.PayFeature;
import de.greenattack.system.features.ProfilFeature;
import de.greenattack.system.features.PvpFeature;
import de.greenattack.system.features.InventoryFeature;
import de.greenattack.system.features.PlaytimeFeature;
import de.greenattack.system.features.RankFeature;
import de.greenattack.system.features.RtpFeature;
import de.greenattack.system.features.SellFeature;
import de.greenattack.system.features.SpawnFeature;
import de.greenattack.system.features.SpawnerBreakFeature;
import de.greenattack.system.features.TeleportFeature;
import io.papermc.paper.event.player.PlayerServerFullCheckEvent;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.ChatColor;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.World.Environment;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

public final class GreenAttackSystemPlugin extends JavaPlugin implements Listener {
   private static final int FEATURE_FOLDER_LAYOUT_VERSION = 4;
   private static final Set<String> CURRENT_FEATURE_FOLDERS = Set.of(
      "admin", "aktionshaus", "anticheat", "bounty", "chunks", "clans", "codes", "cookieclicker", "create-cmds", "daily", "db", "discordsync", "duel", "economy", "enderchest",
      "fly", "gamemode", "geldmeta", "home", "inventory", "isign", "itemsadder", "kit", "konto", "kristall", "kristallshop", "links", "market",
      "monitoring", "msg", "mysqlplayerbridge", "news", "parkour", "playtime", "profil", "pvp", "quests", "rank", "rtp", "sell", "spawn", "spawnerbreak", "teleportsystem", "trade", "veinminer"
   );
   private static final String DEFAULT_BYPASS_PERMISSION = "system.playerlimitbreak";
   private static final String ADMIN_BYPASS_PERMISSION = "system.playerlimitbreak.admin";
   private OperatingSystemMXBean operatingSystem;
   private String bypassPermission = "system.playerlimitbreak";
   private ISignFeature isignFeature;
   private NewsFeature newsFeature;
   private ItemDatabaseFeature itemDatabaseFeature;
   private CustomCommandsFeature customCommandsFeature;
   private HomeFeature homeFeature;
   private PlaytimeFeature playtimeFeature;
   private OneClickFeature oneClickFeature;
   private PayFeature payFeature;
   private EconomyFeature economyFeature;
   private GamemodeFeature gamemodeFeature;
   private FlyFeature flyFeature;
   private MsgFeature msgFeature;
   private ECFeature ecFeature;
   private InventoryFeature inventoryFeature;
   private ClaimFeature claimFeature;
   private SpawnFeature spawnFeature;
   private RtpFeature rtpFeature;
   private MarketFeature marketFeature;
   private SellFeature sellFeature;
   private MonitoringFeature monitoringFeature;
   private MySqlPlayerBridgeFeature mySqlPlayerBridgeFeature;
   private AktionshausFeature aktionshausFeature;
   private KristallFeature kristallFeature;
   private RankFeature rankFeature;
   private KitFeature kitFeature;
   private CodeFeature codeFeature;
   private ClanFeature clanFeature;
   private PvpFeature pvpFeature;
   private DuelFeature duelFeature;
   private DiscordSyncFeature discordSyncFeature;
   private GeldMetaFeature geldMetaFeature;
   private CookieClickerFeature cookieClickerFeature;
   private KontoFeature kontoFeature;
   private ParkourFeature parkourFeature;
   private KristallShopFeature kristallShopFeature;
   private DailyFeature dailyFeature;
   private QuestFeature questFeature;
   private TradeFeature tradeFeature;
   private LinksFeature linksFeature;
   private SpawnerBreakFeature spawnerBreakFeature;
   private BountyFeature bountyFeature;
   private ProfilFeature profilFeature;
   private ItemsAdderFeature itemsAdderFeature;
   private UpdateChecker updateChecker;
   private HelpMenuGui helpMenuGui;
   private final Map<String, Permission> savedFeaturePermissions = new ConcurrentHashMap<>();
   private final Map<String, Command> savedFeatureCommands = new ConcurrentHashMap<>();
   private final Map<String, Command> displacedCommands = new ConcurrentHashMap<>();
   private final Set<String> disabledFeaturePermissions = ConcurrentHashMap.newKeySet();
   private volatile Method placeholderSetMethod;
   private volatile boolean placeholderMethodChecked;
   private AdminFeature adminFeature;
   private AntiCheatFeature antiCheatFeature;
   private TeleportFeature teleportFeature;
   private Object kristallPlaceholderExpansion;
   private Object economyPlaceholderExpansion;
   private EconomyService economyService;
   private Object vaultEconomyProvider;
   private boolean placeholderApiWarningLogged;
   private final Map<UUID, Long> endBlockedNoticeCooldown = new ConcurrentHashMap<>();

   public void onEnable() {
      this.preloadPluginClasses();
      this.saveDefaultConfig();
      this.migrateFeatureFolderLayout();
      this.ensureGlobalPrefix();
      this.ensureChatConfigDefaults();
      this.ensureEconomyConfigDefaults();
      this.setupEconomy();
      if (this.getConfig().contains("tab")) {
         this.getConfig().set("tab", null);
         this.saveConfig();
         this.getLogger().info("Veraltete GreenAttack-Einstellungen der Spielerliste wurden entfernt.");
      }

      if (this.getConfig().contains("barrier-visibility")) {
         this.getConfig().set("barrier-visibility", null);
         this.saveConfig();
         this.getLogger().info("Veraltete Barriere-Einstellungen wurden entfernt.");
      }

      this.operatingSystem = this.findOperatingSystemBean();
      this.applyPermissionSetting();
      this.inheritSystemPermissions();
      this.applyConfiguredSlotLimit();
      this.getServer().getPluginManager().registerEvents(this, this);
      this.getServer().getPluginManager().registerEvents(new RespawnBugFix(), this);
      this.getServer().getMessenger().registerOutgoingPluginChannel(this, "BungeeCord");
      this.applyAdvancementAnnouncementRule();
      this.adminFeature = new AdminFeature(this);
      this.registerFeatureCommand("greenattack", this.adminFeature, this.adminFeature);
      this.registerFeatureCommand("slots", this.adminFeature, this.adminFeature);
      this.registerFeatureCommand("reset-death", this.adminFeature, this.adminFeature);
      try {
         HauptWorldCommand hauptWorld = new HauptWorldCommand(this);
         this.registerFeatureCommand("haupt-world", hauptWorld, hauptWorld);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"HauptWorldCommand\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.isignFeature = new ISignFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"ISignFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.newsFeature = new NewsFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"NewsFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.itemDatabaseFeature = new ItemDatabaseFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"ItemDatabaseFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.customCommandsFeature = new CustomCommandsFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"CustomCommandsFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.monitoringFeature = new MonitoringFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"MonitoringFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.aktionshausFeature = new AktionshausFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"AktionshausFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.kristallFeature = new KristallFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"KristallFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.rankFeature = new RankFeature(this, this.kristallFeature);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"RankFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.homeFeature = new HomeFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"HomeFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.playtimeFeature = new PlaytimeFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"PlaytimeFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.oneClickFeature = new OneClickFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"OneClickFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.payFeature = new PayFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"PayFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.economyFeature = new EconomyFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"EconomyFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.gamemodeFeature = new GamemodeFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"GamemodeFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.flyFeature = new FlyFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"FlyFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.msgFeature = new MsgFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"MsgFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.ecFeature = new ECFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"ECFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.inventoryFeature = new InventoryFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"InventoryFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.claimFeature = new ClaimFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"ClaimFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.spawnFeature = new SpawnFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"SpawnFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.rtpFeature = new RtpFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"RtpFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.sellFeature = new SellFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"SellFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.marketFeature = new MarketFeature(this, this.sellFeature);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"MarketFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.mySqlPlayerBridgeFeature = new MySqlPlayerBridgeFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"MySqlPlayerBridgeFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.antiCheatFeature = new AntiCheatFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"AntiCheatFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.teleportFeature = new TeleportFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"TeleportFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.kitFeature = new KitFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"KitFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.codeFeature = new CodeFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"CodeFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.clanFeature = new ClanFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"ClanFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.pvpFeature = new PvpFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"PvpFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.duelFeature = new DuelFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"DuelFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.discordSyncFeature = new DiscordSyncFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"DiscordSyncFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.geldMetaFeature = new GeldMetaFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"GeldMetaFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.cookieClickerFeature = new CookieClickerFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"CookieClickerFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.kontoFeature = new KontoFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"KontoFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.parkourFeature = new ParkourFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"ParkourFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.kristallShopFeature = new KristallShopFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"KristallShopFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.dailyFeature = new DailyFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"DailyFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.questFeature = new QuestFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"QuestFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.tradeFeature = new TradeFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"TradeFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.linksFeature = new LinksFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"LinksFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.spawnerBreakFeature = new SpawnerBreakFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"SpawnerBreakFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.bountyFeature = new BountyFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"BountyFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.profilFeature = new ProfilFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"ProfilFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      try {
         this.itemsAdderFeature = new ItemsAdderFeature(this);
      } catch (Throwable throwable) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature \"ItemsAdderFeature\" konnte nicht gestartet werden und wird uebersprungen (fehlende Abhaengigkeit oder nicht unterstuetzte Server-/Paper-Version).\nAlle anderen Features laufen trotzdem weiter. Fehler:", throwable);
      }
      this.registerFeatureCommand("isign", this.isignFeature, this.isignFeature);
      this.registerFeatureCommand("news", this.newsFeature, this.newsFeature);
      this.registerFeatureCommand("db", this.itemDatabaseFeature, this.itemDatabaseFeature);
      this.registerFeatureCommand("customcmd", this.customCommandsFeature, this.customCommandsFeature);
      this.registerFeatureCommand("aktionshaus", this.aktionshausFeature, this.aktionshausFeature);
      this.registerFeatureCommand("order", this.aktionshausFeature, this.aktionshausFeature);
      this.registerFeatureCommand("kristall", this.kristallFeature, this.kristallFeature);
      this.registerFeatureCommand("rank", this.rankFeature, this.rankFeature);
      this.registerFeatureCommand("home", this.homeFeature, this.homeFeature);
      this.registerFeatureCommand("sethome", this.homeFeature, this.homeFeature);
      this.registerFeatureCommand("delhome", this.homeFeature, this.homeFeature);
      this.registerFeatureCommand("renamehome", this.homeFeature, this.homeFeature);
      this.registerFeatureCommand("playtime", this.playtimeFeature, this.playtimeFeature);
      this.registerFeatureCommand("veinminer", this.oneClickFeature, null);
      this.registerFeatureCommand("pay", this.payFeature, this.payFeature);
      this.registerFeatureCommand("payall", this.payFeature, this.payFeature);
      this.registerFeatureCommand("payinfo", this.payFeature, this.payFeature);
      this.registerFeatureCommand("eco", this.economyFeature, this.economyFeature);
      this.registerFeatureCommand("balance", this.economyFeature, this.economyFeature);
      this.registerFeatureCommand("balancetop", this.economyFeature, this.economyFeature);
      this.registerFeatureCommand("sell", this.sellFeature, this.sellFeature);
      this.registerFeatureCommand("gamemode", this.gamemodeFeature, this.gamemodeFeature);
      this.registerFeatureCommand("fly", this.flyFeature, this.flyFeature);
      this.registerFeatureCommand("msg", this.msgFeature, this.msgFeature);
      this.registerFeatureCommand("r", this.msgFeature, this.msgFeature);
      this.registerFeatureCommand("ec", this.ecFeature, this.ecFeature);
      this.registerFeatureCommand("chunk", this.claimFeature, this.claimFeature);

      for (String commandName : List.of("invsee", "ecsee")) {
         this.registerFeatureCommand(commandName, this.inventoryFeature, this.inventoryFeature);
      }

      this.registerFeatureCommand("spawn", this.spawnFeature, this.spawnFeature);
      this.registerFeatureCommand("rtp", this.rtpFeature, this.rtpFeature);
      this.registerFeatureCommand("pvp", this.pvpFeature, this.pvpFeature);
      this.registerFeatureCommand("duel", this.duelFeature, this.duelFeature);
      this.registerFeatureCommand("dueladmin", this.duelFeature, this.duelFeature);
      this.registerFeatureCommand("link", this.discordSyncFeature, this.discordSyncFeature);
      this.registerFeatureCommand("unlink", this.discordSyncFeature, this.discordSyncFeature);
      this.registerFeatureCommand("galink", this.discordSyncFeature, this.discordSyncFeature);
      this.registerFeatureCommand("geldmeta", this.geldMetaFeature, this.geldMetaFeature);
      this.registerFeatureCommand("cookieclicker", this.cookieClickerFeature, this.cookieClickerFeature);
      this.registerFeatureCommand("cookies", this.cookieClickerFeature, this.cookieClickerFeature);
      this.registerFeatureCommand("cookietop", this.cookieClickerFeature, this.cookieClickerFeature);
      this.registerFeatureCommand("konto", this.kontoFeature, this.kontoFeature);
      this.registerFeatureCommand("bankadmin", this.kontoFeature, this.kontoFeature);
      this.registerFeatureCommand("parkour", this.parkourFeature, this.parkourFeature);
      this.registerFeatureCommand("parkouradmin", this.parkourFeature, this.parkourFeature);
      this.registerFeatureCommand("kristallshop", this.kristallShopFeature, this.kristallShopFeature);
      this.registerFeatureCommand("daily", this.dailyFeature, this.dailyFeature);
      this.registerFeatureCommand("quests", this.questFeature, this.questFeature);
      this.registerFeatureCommand("trade", this.tradeFeature, this.tradeFeature);
      this.registerFeatureCommand("links", this.linksFeature, this.linksFeature);
      this.registerFeatureCommand("bounty", this.bountyFeature, this.bountyFeature);
      this.registerFeatureCommand("bountyadmin", this.bountyFeature, this.bountyFeature);
      this.registerFeatureCommand("profil", this.profilFeature, this.profilFeature);
      this.registerFeatureCommand("profiladmin", this.profilFeature, this.profilFeature);
      this.registerFeatureCommand("itemsadder", this.itemsAdderFeature, this.itemsAdderFeature);
      this.registerFeatureCommand("market", this.marketFeature, this.marketFeature);
      this.registerFeatureCommand("tpa", this.teleportFeature, this.teleportFeature);
      this.registerFeatureCommand("tpaaccept", this.teleportFeature, this.teleportFeature);
      this.registerFeatureCommand("tpacancel", this.teleportFeature, this.teleportFeature);
      this.registerFeatureCommand("tpaauto", this.teleportFeature, this.teleportFeature);
      this.registerFeatureCommand("tpalookup", this.teleportFeature, this.teleportFeature);
      this.registerFeatureCommand("tpahere", this.teleportFeature, this.teleportFeature);
      this.registerFeatureCommand("tphere", this.teleportFeature, this.teleportFeature);
      this.registerFeatureCommand("tp", this.teleportFeature, this.teleportFeature);
      this.adminFeature.registerDelegatedCommand("newsconfig", this.newsFeature, this.newsFeature);
      this.adminFeature.registerDelegatedCommand("monitoring", this.monitoringFeature, this.monitoringFeature);
      this.adminFeature.registerDelegatedCommand("performance", this.monitoringFeature, this.monitoringFeature);
      this.adminFeature.registerDelegatedCommand("kit", this.kitFeature, this.kitFeature);
      this.adminFeature.registerDelegatedCommand("homeadmin", this.homeFeature, this.homeFeature);
      this.adminFeature.registerDelegatedCommand("msglogs", this.msgFeature, null);
      this.adminFeature.registerDelegatedCommand("setspawn", this.spawnFeature, this.spawnFeature);
      this.adminFeature.registerDelegatedCommand("codecreate", this.codeFeature, this.codeFeature);
      this.adminFeature.registerDelegatedCommand("codeconfig", this.codeFeature, this.codeFeature);
      this.adminFeature.registerDelegatedCommand("codedelete", this.codeFeature, this.codeFeature);
      this.adminFeature.registerDelegatedCommand("codereset", this.codeFeature, this.codeFeature);
      this.adminFeature.registerDelegatedCommand("codetop", this.codeFeature, this.codeFeature);
      this.adminFeature.registerDelegatedCommand("clanadmin", this.clanFeature, this.clanFeature);
      this.adminFeature.registerDelegatedCommand("chunkadmin", this.claimFeature, this.claimFeature);
      new OfflineTabCompleteBridge(this);
      this.syncEnabledFeatures();
      this.syncPlaceholderExpansions();
      this.helpMenuGui = new HelpMenuGui(this);
      this.getServer().getPluginManager().registerEvents(this.helpMenuGui, this);
      this.updateChecker = new UpdateChecker(this);
      this.getServer().getPluginManager().registerEvents(this.updateChecker, this);
      this.updateChecker.start();
      this.getLogger().info("GreenAttack System ist aktiv. Bypass-Permission: " + this.bypassPermission);
   }

   private void preloadPluginClasses() {
      try (java.util.jar.JarFile jar = new java.util.jar.JarFile(this.getFile())) {
         java.util.Enumeration<java.util.jar.JarEntry> entries = jar.entries();
         ClassLoader loader = this.getClassLoader();
         while (entries.hasMoreElements()) {
            String name = entries.nextElement().getName();
            if (name.startsWith("de/greenattack/system/") && name.endsWith(".class")
               && !name.contains("PlaceholderExpansion") && !name.contains("VaultEconomyProvider")) {
               String className = name.substring(0, name.length() - 6).replace('/', '.');
               try {
                  Class.forName(className, false, loader);
               } catch (Throwable ignored) {
               }
            }
         }
      } catch (Throwable ignored) {
      }
   }

   private void migrateFeatureFolderLayout() {
      Path features = this.getDataFolder().toPath().resolve("features");
      this.migrateClaimsFolderToChunks(features);
      String versionPath = "internal.feature-folder-layout-version";
      if (this.getConfig().contains(versionPath, true)
         && this.getConfig().getInt(versionPath, 0) >= FEATURE_FOLDER_LAYOUT_VERSION) {
         return;
      }

      boolean success = true;
      if (Files.isDirectory(features)) {
         try (var children = Files.list(features)) {
            for (Path child : children.toList()) {
               String name = child.getFileName().toString();
               if (Files.isDirectory(child)) {
                  if (!CURRENT_FEATURE_FOLDERS.contains(name.toLowerCase(Locale.ROOT))) {
                     this.archiveObsoleteFeaturePath(child);
                  }
               } else if (name.toLowerCase(Locale.ROOT).endsWith(".yml")) {
                  String featureName = name.substring(0, name.length() - 4).toLowerCase(Locale.ROOT);
                  if (!CURRENT_FEATURE_FOLDERS.contains(featureName)) {
                     this.archiveObsoleteFeaturePath(child);
                  }
               }
            }
         } catch (IOException exception) {
            success = false;
            this.getLogger().log(java.util.logging.Level.SEVERE, "Veraltete Feature-Ordner konnten nicht vollständig sortiert werden.", exception);
         }
      }

      if (success) {
         this.getConfig().set(versionPath, FEATURE_FOLDER_LAYOUT_VERSION);
         this.saveConfig();
         this.getLogger().info("Feature-Ordner wurden aktualisiert. Vorhandene Einstellungen in aktiven Features bleiben erhalten.");
      }
   }

   private void migrateClaimsFolderToChunks(Path features) {
      if (!Files.isDirectory(features)) {
         return;
      }
      Path oldClaimsDir = features.resolve("claims");
      Path newChunksDir = features.resolve("chunks");
      try {
         if (Files.isDirectory(oldClaimsDir) && !Files.exists(newChunksDir)) {
            Files.move(oldClaimsDir, newChunksDir);
            this.getLogger().info("Feature-Ordner features/claims wurde automatisch nach features/chunks verschoben.");
         }
         Path oldClaimsFile = newChunksDir.resolve("claims.yml");
         Path newChunksFile = newChunksDir.resolve("chunks.yml");
         if (Files.isRegularFile(oldClaimsFile) && !Files.exists(newChunksFile)) {
            Files.move(oldClaimsFile, newChunksFile);
            this.getLogger().info("Datei features/chunks/claims.yml wurde automatisch nach features/chunks/chunks.yml verschoben.");
         }
      } catch (IOException exception) {
         this.getLogger().log(java.util.logging.Level.WARNING, "Feature-Ordner features/claims konnte nicht nach features/chunks verschoben werden.", exception);
      }
   }

   private void archiveObsoleteFeaturePath(Path source) throws IOException {
      Path archive = this.getDataFolder().toPath().resolve("legacy-feature-backup").resolve("layout-v" + FEATURE_FOLDER_LAYOUT_VERSION);
      Files.createDirectories(archive);
      Path target = archive.resolve(source.getFileName());
      if (Files.exists(target)) {
         target = archive.resolve(source.getFileName() + "-" + System.currentTimeMillis());
      }
      Files.move(source, target);
      this.getLogger().info("Veralteter Feature-Pfad wurde erhalten und aus features/ verschoben: " + source.getFileName());
   }

   public FlyFeature getFlyFeature() {
      return this.flyFeature;
   }

   public KristallFeature getKristallFeature() {
      return this.kristallFeature;
   }

   public TeleportFeature getTeleportFeature() {
      return this.teleportFeature;
   }

   public MsgFeature getMsgFeature() {
      return this.msgFeature;
   }

   public MySqlPlayerBridgeFeature getMySqlPlayerBridgeFeature() {
      return this.mySqlPlayerBridgeFeature;
   }

   public PvpFeature getPvpFeature() {
      return this.pvpFeature;
   }

   public DuelFeature getDuelFeature() {
      return this.duelFeature;
   }

   public DiscordSyncFeature getDiscordSyncFeature() {
      return this.discordSyncFeature;
   }

   public GeldMetaFeature getGeldMetaFeature() {
      return this.geldMetaFeature;
   }

   public CookieClickerFeature getCookieClickerFeature() {
      return this.cookieClickerFeature;
   }

   public KontoFeature getKontoFeature() {
      return this.kontoFeature;
   }

   public ParkourFeature getParkourFeature() {
      return this.parkourFeature;
   }

   public KristallShopFeature getKristallShopFeature() {
      return this.kristallShopFeature;
   }

   public DailyFeature getDailyFeature() {
      return this.dailyFeature;
   }

   public QuestFeature getQuestFeature() {
      return this.questFeature;
   }

   public TradeFeature getTradeFeature() {
      return this.tradeFeature;
   }

   public LinksFeature getLinksFeature() {
      return this.linksFeature;
   }

   public UpdateChecker getUpdateChecker() {
      return this.updateChecker;
   }

   public HelpMenuGui getHelpMenuGui() {
      return this.helpMenuGui;
   }

   public AdminFeature getAdminFeature() {
      return this.adminFeature;
   }

   public ISignFeature getIsignFeature() {
      return this.isignFeature;
   }

   public NewsFeature getNewsFeature() {
      return this.newsFeature;
   }

   public ItemDatabaseFeature getItemDatabaseFeature() {
      return this.itemDatabaseFeature;
   }

   public CustomCommandsFeature getCustomCommandsFeature() {
      return this.customCommandsFeature;
   }

   public MonitoringFeature getMonitoringFeature() {
      return this.monitoringFeature;
   }

   public AktionshausFeature getAktionshausFeature() {
      return this.aktionshausFeature;
   }

   public RankFeature getRankFeature() {
      return this.rankFeature;
   }

   public KitFeature getKitFeature() {
      return this.kitFeature;
   }

   public CodeFeature getCodeFeature() {
      return this.codeFeature;
   }

   public HomeFeature getHomeFeature() {
      return this.homeFeature;
   }

   public PlaytimeFeature getPlaytimeFeature() {
      return this.playtimeFeature;
   }

   public PayFeature getPayFeature() {
      return this.payFeature;
   }

   public EconomyFeature getEconomyFeature() {
      return this.economyFeature;
   }

   public GamemodeFeature getGamemodeFeature() {
      return this.gamemodeFeature;
   }

   public ECFeature getEcFeature() {
      return this.ecFeature;
   }

   public SpawnFeature getSpawnFeature() {
      return this.spawnFeature;
   }

   public RtpFeature getRtpFeature() {
      return this.rtpFeature;
   }

   public SellFeature getSellFeature() {
      return this.sellFeature;
   }

   public String getHomeDatabaseServerId() {
      return this.homeFeature == null ? "" : this.homeFeature.getDatabaseServerId();
   }

   public ClanFeature getClanFeature() {
      return this.clanFeature;
   }

   public ClaimFeature getClaimFeature() {
      return this.claimFeature;
   }

   public InventoryFeature getInventoryFeature() {
      return this.inventoryFeature;
   }

   public OneClickFeature getOneClickFeature() {
      return this.oneClickFeature;
   }

   public SpawnerBreakFeature getSpawnerBreakFeature() {
      return this.spawnerBreakFeature;
   }

   public BountyFeature getBountyFeature() {
      return this.bountyFeature;
   }

   public ProfilFeature getProfilFeature() {
      return this.profilFeature;
   }

   public ItemsAdderFeature getItemsAdderFeature() {
      return this.itemsAdderFeature;
   }

   public boolean isPlayerInClan(UUID playerId, String clanKey) {
      return this.clanFeature != null && this.clanFeature.isPlayerInClan(playerId, clanKey);
   }

   public String getFormattedClanTag(String clanKey) {
      return this.clanFeature == null ? "" : this.clanFeature.formattedClanTag(clanKey);
   }

   public boolean hasClanPermission(UUID playerId, String clanKey, String permissionKey) {
      return this.clanFeature != null && this.clanFeature.hasClanPermission(playerId, clanKey, permissionKey);
   }

   public boolean canBuildInClanSubgroup(UUID playerId, String clanKey, String subgroupKey) {
      return this.clanFeature != null && this.clanFeature.canBuildInClanSubgroup(playerId, clanKey, subgroupKey);
   }

   public List<String> getClanMemberNames(String clanKey) {
      return this.clanFeature == null ? List.of() : this.clanFeature.getClanMemberNames(clanKey);
   }

   public String getClanDisplayName(String clanKey) {
      return this.clanFeature == null ? "" : this.clanFeature.getClanDisplayName(clanKey);
   }

   public String getClanSubgroupOwnerName(String clanKey, String subgroupKey) {
      return this.clanFeature == null ? "Keiner" : this.clanFeature.getClanSubgroupOwnerName(clanKey, subgroupKey);
   }

   public List<String> getClanSubgroupMemberNames(String clanKey, String subgroupKey) {
      return this.clanFeature == null ? List.of() : this.clanFeature.getClanSubgroupMemberNames(clanKey, subgroupKey);
   }

   public boolean isClanSubgroupSettingEnabled(String clanKey, String subgroupKey, String setting) {
      return this.clanFeature != null && this.clanFeature.isClanSubgroupSettingRawEnabled(clanKey, subgroupKey, setting);
   }

   private void ensureGlobalPrefix() {
      String current = this.getConfig().getString("messages.prefix");
      if (current == null
         || current.isBlank()
         || current.equals("&8[&aGreenAttack&2-System&8] &r")
         || current.equals("&8[&aGreenAttack-System&8] &r")
         || current.equals("&2GreenAttack-Plugin &8» &7")) {
         this.getConfig().set("messages.prefix", "&2GreenAttack-System &8» &7");
         this.saveConfig();
      }
   }

   public void onDisable() {
      if (this.rtpFeature != null) {
         this.rtpFeature.shutdownFeature();
      }
      if (this.playtimeFeature != null) {
         this.playtimeFeature.shutdownFeature();
      }
      if (this.msgFeature != null) {
         this.msgFeature.shutdownFeature();
      }
      if (this.homeFeature != null) {
         this.homeFeature.shutdownFeature();
      }
      if (this.mySqlPlayerBridgeFeature != null) {
         this.mySqlPlayerBridgeFeature.shutdownFeature();
      }
      if (this.inventoryFeature != null) {
         this.inventoryFeature.shutdownFeature();
      }
      if (this.sellFeature != null) {
         this.sellFeature.shutdownFeature();
      }
      if (this.antiCheatFeature != null) {
         this.antiCheatFeature.shutdownFeature();
      }
      if (this.teleportFeature != null) {
         this.teleportFeature.shutdownFeature();
      }
      if (this.clanFeature != null) {
         this.clanFeature.shutdownFeature();
      }
      if (this.codeFeature != null) {
         this.codeFeature.shutdownFeature();
      }
      if (this.customCommandsFeature != null) {
         this.customCommandsFeature.shutdownFeature();
      }
      if (this.aktionshausFeature != null) {
         this.aktionshausFeature.shutdownFeature();
      }
      if (this.monitoringFeature != null) {
         this.monitoringFeature.shutdownFeature();
      }
      if (this.pvpFeature != null) {
         this.pvpFeature.shutdownFeature();
      }
      if (this.duelFeature != null) {
         this.duelFeature.shutdownFeature();
      }
      if (this.discordSyncFeature != null) {
         this.discordSyncFeature.shutdownFeature();
      }
      if (this.geldMetaFeature != null) {
         this.geldMetaFeature.shutdownFeature();
      }
      if (this.cookieClickerFeature != null) {
         this.cookieClickerFeature.shutdown();
      }
      if (this.kontoFeature != null) {
         this.kontoFeature.shutdown();
      }
      if (this.parkourFeature != null) {
         this.parkourFeature.shutdown();
      }
      if (this.kristallShopFeature != null) {
         this.kristallShopFeature.shutdownFeature();
      }
      if (this.dailyFeature != null) {
         this.dailyFeature.shutdownFeature();
      }
      if (this.questFeature != null) {
         this.questFeature.shutdownFeature();
      }
      if (this.tradeFeature != null) {
         this.tradeFeature.shutdownFeature();
      }
      if (this.bountyFeature != null) {
         this.bountyFeature.shutdownFeature();
      }
      if (this.profilFeature != null) {
         this.profilFeature.shutdownFeature();
      }
      if (this.itemsAdderFeature != null) {
         this.itemsAdderFeature.shutdownFeature();
      }
      if (this.updateChecker != null) {
         this.updateChecker.shutdown();
      }

      this.getServer().getMessenger().unregisterOutgoingPluginChannel(this, "BungeeCord");
      this.shutdownEconomy();
      this.unregisterKristallPlaceholderExpansion();
      this.unregisterEconomyPlaceholderExpansion();
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void onPluginEnable(PluginEnableEvent event) {
      this.inheritSystemPermissions();
   }

   private boolean isPlayerLimitBypassPermission(String permission) {
      if (permission == null) {
         return false;
      }
      return permission.equalsIgnoreCase(DEFAULT_BYPASS_PERMISSION)
         || permission.equalsIgnoreCase(ADMIN_BYPASS_PERMISSION)
         || permission.equalsIgnoreCase(this.bypassPermission);
   }

   private void inheritSystemPermissions() {
      PluginManager pluginManager = this.getServer().getPluginManager();
      Permission adminPermission = pluginManager.getPermission("system.admin");
      if (adminPermission == null) {
         this.getLogger().warning("system.admin konnte nicht gefunden werden; system.* wird nicht vererbt.");
      } else {
         for (Permission permission : pluginManager.getPermissions()) {
            String name = permission.getName().toLowerCase(Locale.ROOT);
            if (name.startsWith("system.")
               && permission != adminPermission
               && !this.isPlayerLimitBypassPermission(name)
               && !this.disabledFeaturePermissions.contains(name)
               && !Boolean.TRUE.equals(adminPermission.getChildren().get(name))) {
               permission.addParent(adminPermission, true);
            }
         }
      }
   }

   public enum PermissionCheckResult {
      EXPLICIT_TRUE,
      EXPLICIT_FALSE,
      UNDEFINED
   }

   /**
    * Fragt zuerst direkt LuckPerms (inkl. Gruppen, Wildcards, Kontexte und expliziter false-Negationen)
    * und faellt sonst auf Bukkit isPermissionSet/hasPermission zurueck.
    */
   public PermissionCheckResult checkExplicitPermission(CommandSender sender, String permission) {
      if (sender == null || permission == null || permission.isBlank()) {
         return PermissionCheckResult.UNDEFINED;
      }
      if (sender instanceof Player player) {
         try {
            net.luckperms.api.LuckPerms lp = net.luckperms.api.LuckPermsProvider.get();
            if (lp != null) {
               net.luckperms.api.model.user.User user = lp.getPlayerAdapter(Player.class).getUser(player);
               if (user != null) {
                  net.luckperms.api.util.Tristate state = user.getCachedData().getPermissionData().checkPermission(permission);
                  if (state == net.luckperms.api.util.Tristate.TRUE) {
                     return PermissionCheckResult.EXPLICIT_TRUE;
                  }
                  if (state == net.luckperms.api.util.Tristate.FALSE) {
                     return PermissionCheckResult.EXPLICIT_FALSE;
                  }
               }
            }
         } catch (Throwable ignored) {
         }
      }
      if (sender.isPermissionSet(permission)) {
         return sender.hasPermission(permission) ? PermissionCheckResult.EXPLICIT_TRUE : PermissionCheckResult.EXPLICIT_FALSE;
      }
      return PermissionCheckResult.UNDEFINED;
   }

   public boolean isPermissionExplicitlyDenied(CommandSender sender, String permission) {
      return this.checkExplicitPermission(sender, permission) == PermissionCheckResult.EXPLICIT_FALSE;
   }

   /**
    * Prueft Befehlsrechte fuer /ga help inkl. strenger LuckPerms true/false Auswertung:
    * - Explizites true auf irgendeinem Knoten -> erlaubt.
    * - Explizites false auf einem primaeren Knoten (ohne explizites true auf einem anderen) -> verweigert
    *   (auch fuer OPs oder system.admin).
    * - Sonst regulaere hasSystemPermission-Auswertung.
    */
   public boolean canUseCommandPermissions(CommandSender sender, List<String> primaryPermissions, List<String> fallbackPermissions) {
      return evaluateCommandPermissions(
         primaryPermissions,
         fallbackPermissions,
         perm -> this.checkExplicitPermission(sender, perm),
         perm -> this.hasSystemPermission(sender, perm)
      );
   }

   public static boolean evaluateCommandPermissions(
      List<String> primaryPermissions,
      List<String> fallbackPermissions,
      java.util.function.Function<String, PermissionCheckResult> explicitChecker,
      java.util.function.Predicate<String> effectiveChecker
   ) {
      List<String> primaries = primaryPermissions == null ? List.of() : primaryPermissions;
      List<String> fallbacks = fallbackPermissions == null ? List.of() : fallbackPermissions;
      boolean primaryExplicitlyDenied = false;

      for (String perm : primaries) {
         if (perm == null || perm.isBlank()) {
            continue;
         }
         PermissionCheckResult explicit = explicitChecker.apply(perm);
         if (explicit == PermissionCheckResult.EXPLICIT_TRUE) {
            return true;
         }
         if (explicit == PermissionCheckResult.EXPLICIT_FALSE) {
            primaryExplicitlyDenied = true;
         }
      }
      for (String perm : fallbacks) {
         if (perm == null || perm.isBlank()) {
            continue;
         }
         if (explicitChecker.apply(perm) == PermissionCheckResult.EXPLICIT_TRUE) {
            return true;
         }
      }
      if (primaryExplicitlyDenied) {
         return false;
      }
      for (String perm : primaries) {
         if (perm != null && !perm.isBlank() && effectiveChecker.test(perm)) {
            return true;
         }
      }
      for (String perm : fallbacks) {
         if (perm != null && !perm.isBlank() && effectiveChecker.test(perm)) {
            return true;
         }
      }
      return false;
   }

   public boolean hasSystemPermission(CommandSender sender, String permission) {
      if (permission == null || permission.isBlank()) {
         return false;
      }
      String lower = permission.toLowerCase(Locale.ROOT);
      if (this.disabledFeaturePermissions.contains(lower)) {
         return false;
      }
      PermissionCheckResult explicit = this.checkExplicitPermission(sender, permission);
      if (explicit == PermissionCheckResult.EXPLICIT_TRUE) {
         return true;
      }
      if (explicit == PermissionCheckResult.EXPLICIT_FALSE) {
         return false;
      }
      if (sender.hasPermission(permission)) {
         return true;
      }
      boolean isLimitBypass = this.isPlayerLimitBypassPermission(lower);
      boolean adminDenied = this.checkExplicitPermission(sender, "system.admin") == PermissionCheckResult.EXPLICIT_FALSE;
      if (!isLimitBypass && !adminDenied && lower.startsWith("system.") && !lower.equals("system.admin") && sender.hasPermission("system.admin")) {
         return true;
      }
      if (sender instanceof org.bukkit.command.ConsoleCommandSender) {
         return true;
      }
      if (!isLimitBypass && !adminDenied && lower.startsWith("system.") && sender instanceof Player player && player.isOp()) {
         return true;
      }
      if (sender instanceof Player diagnosticPlayer && this.getConfig().getBoolean("debug.log-permission-denials", false)) {
         this.getLogger().info("Berechtigung verweigert: " + diagnosticPlayer.getName() + " hat nicht '" + permission
            + "' (auch nicht ueber system.admin). Pruefe das mit /lp user " + diagnosticPlayer.getName() + " permission check " + permission + ".");
      }
      return false;
   }

   private void ensureEconomyConfigDefaults() {
      boolean changed = false;
      if (!this.getConfig().contains("economy.enabled", true)) {
         this.getConfig().set("economy.enabled", true);
         changed = true;
      }

      String oldProvider = this.getConfig().getString("economy.provider", "greenattack");
      if (!"greenattack".equalsIgnoreCase(oldProvider)) {
         this.getConfig().set("economy.provider", "greenattack");
         changed = true;
      }

      if (!this.getConfig().contains("economy.starting-balance")) {
         this.getConfig().set("economy.starting-balance", 0.0);
         changed = true;
      }

      if (!this.getConfig().contains("economy.minimum-balance")) {
         this.getConfig().set("economy.minimum-balance", 0.0);
         changed = true;
      }

      if (!this.getConfig().contains("economy.maximum-balance")) {
         this.getConfig().set("economy.maximum-balance", 1.0E12);
         changed = true;
      }

      if (!this.getConfig().contains("economy.allow-negative")) {
         this.getConfig().set("economy.allow-negative", false);
         changed = true;
      }

      if (!this.getConfig().contains("economy.import-essentials-userdata")) {
         this.getConfig().set("economy.import-essentials-userdata", true);
         changed = true;
      }

      if (!this.getConfig().contains("economy.currency.symbol")) {
         this.getConfig().set("economy.currency.symbol", "$");
         changed = true;
      }

      if (!this.getConfig().contains("economy.currency.position")) {
         this.getConfig().set("economy.currency.position", "suffix");
         changed = true;
      }

      if (!this.getConfig().contains("economy.currency.decimal-places")) {
         this.getConfig().set("economy.currency.decimal-places", 2);
         changed = true;
      }

      if (!this.getConfig().contains("economy.currency.singular")) {
         this.getConfig().set("economy.currency.singular", "Dollar");
         changed = true;
      }

      if (!this.getConfig().contains("economy.currency.plural")) {
         this.getConfig().set("economy.currency.plural", "Dollar");
         changed = true;
      }

      if (!this.getConfig().contains("placeholderapi.enabled", true)) {
         this.getConfig().set("placeholderapi.enabled", true);
         changed = true;
      }

      if (changed) {
         this.saveConfig();
      }
   }

   private void ensureChatConfigDefaults() {
      boolean changed = false;
      if (!this.getConfig().contains("chat.advancement-announcements")) {
         this.getConfig().set("chat.advancement-announcements", false);
         changed = true;
      }
      if (!this.getConfig().contains("chat.suppress-death-messages")) {
         this.getConfig().set("chat.suppress-death-messages", true);
         changed = true;
      }
      if (!this.getConfig().contains("end")) {
         this.getConfig().set("end", true);
         changed = true;
      }
      if (!this.getConfig().contains("messages.end-disabled")) {
         this.getConfig().set("messages.end-disabled", "&cDas End ist derzeit geschlossen.");
         changed = true;
      }
      if (changed) {
         this.saveConfig();
      }
   }

   @SuppressWarnings({"unchecked", "deprecation", "removal"})
   private void setAdvancementGameRule(World world, boolean announce) {
      try {
         Class<?> rulesClass = Class.forName("org.bukkit.GameRules");
         Object rule = rulesClass.getField("SHOW_ADVANCEMENT_MESSAGES").get(null);
         if (rule instanceof GameRule<?> gr) {
            world.setGameRule((GameRule<Boolean>) gr, announce);
            return;
         }
      } catch (Throwable ignored) {
      }
      try {
         GameRule<?> byName = GameRule.getByName("show_advancement_messages");
         if (byName == null) {
            byName = GameRule.getByName("announceAdvancements");
         }
         if (byName != null) {
            world.setGameRule((GameRule<Boolean>) byName, announce);
            return;
         }
      } catch (Throwable ignored) {
      }
      try {
         world.setGameRule(GameRule.ANNOUNCE_ADVANCEMENTS, announce);
      } catch (Throwable throwable) {
         this.getLogger().warning("Konnte Advancement-GameRule in Welt '" + world.getName() + "' nicht setzen: " + throwable.getMessage());
      }
   }

   private void applyAdvancementAnnouncementRule() {
      boolean announce = this.getConfig().getBoolean("chat.advancement-announcements", false);
      for (World world : this.getServer().getWorlds()) {
         this.setAdvancementGameRule(world, announce);
      }
   }

   @EventHandler
   public void onWorldLoad(WorldLoadEvent event) {
      this.setAdvancementGameRule(event.getWorld(), this.getConfig().getBoolean("chat.advancement-announcements", false));
   }

   private void registerFeatureCommand(String name, CommandExecutor executor, TabCompleter completer) {
      if (executor == null) {
         return;
      }
      PluginCommand cmd = this.getCommand(name);
      if (cmd == null) {
         this.getLogger().warning("Befehl /" + name + " fehlt in der plugin.yml.");
         return;
      }
      cmd.setExecutor(executor);
      if (completer != null) {
         cmd.setTabCompleter(completer);
      }
   }

   private void refreshOnlineCommandTrees() {
      try {
         this.getServer().getClass().getMethod("syncCommands").invoke(this.getServer());
      } catch (Throwable ignored) {
      }
      for (Player player : this.getServer().getOnlinePlayers()) {
         player.updateCommands();
      }
   }

   private List<String> homePermissionsList() {
      List<String> perms = new ArrayList<>(103);
      perms.add("system.home");
      perms.add("system.home.set");
      perms.add("system.home.admin");
      for (int i = 1; i <= 100; i++) {
         perms.add("system.home." + i);
      }
      return perms;
   }

   private void syncEnabledFeatures() {
      List<FeatureBinding> bindings = List.of(
         new FeatureBinding(this.isignFeature, List.of("isign"), List.of("system.isign", "system.isign.admin")),
         new FeatureBinding(this.newsFeature, List.of("news", "newsconfig"), List.of("system.news.view", "system.news.config")),
         new FeatureBinding(this.itemDatabaseFeature, List.of("db"), List.of("system.db.use", "system.db.add", "system.db.admin")),
         new FeatureBinding(this.customCommandsFeature, List.of("customcmd"), List.of("system.customcmd.admin")),
         new FeatureBinding(this.monitoringFeature, List.of("monitoring", "performance"), List.of("system.monitoring.use", "system.monitoring.admin")),
         new FeatureBinding(this.aktionshausFeature, List.of("aktionshaus", "order"), List.of("system.aktionshaus.use", "system.aktionshaus.admin")),
         new FeatureBinding(this.kristallFeature, List.of("kristall"), List.of("system.kristall.admin")),
         new FeatureBinding(this.rankFeature, List.of("rank"), List.of("system.rank", "system.rank.use")),
         new FeatureBinding(this.kitFeature, List.of("kit"), List.of("system.kit.admin")),
         new FeatureBinding(this.homeFeature, List.of("home", "sethome", "delhome", "renamehome", "homeadmin"), this.homePermissionsList()),
         new FeatureBinding(this.playtimeFeature, List.of("playtime"), List.of("system.playtime.use", "system.playtime.admin")),
         new FeatureBinding(this.oneClickFeature, List.of("veinminer"), List.of("system.veinminer")),
         new FeatureBinding(this.payFeature, List.of("pay", "payall", "payinfo"), List.of("system.pay", "system.payall", "system.pay.admin")),
         new FeatureBinding(this.economyFeature, List.of("eco", "balance", "balancetop"), List.of("system.eco", "system.eco.balance")),
         new FeatureBinding(this.sellFeature, List.of("sell"), List.of("system.sell")),
         new FeatureBinding(this.gamemodeFeature, List.of("gamemode"), List.of("system.gamemode", "system.gamemode.survival", "system.gamemode.creative", "system.gamemode.adventure", "system.gamemode.spectator", "system.gamemode.other", "system.gamemode.admin")),
         new FeatureBinding(this.flyFeature, List.of("fly"), List.of("system.fly", "system.fly.use", "system.fly.other", "system.fly.admin")),
         new FeatureBinding(this.msgFeature, List.of("msg", "r", "msglogs"), List.of("system.msg.use", "system.msg.see")),
         new FeatureBinding(this.ecFeature, List.of("ec"), List.of("system.ec")),
         new FeatureBinding(this.inventoryFeature, List.of("invsee", "ecsee"), List.of("system.invsee", "system.invsee.modify", "system.ecsee", "system.ecsee.modify")),
         new FeatureBinding(this.claimFeature, List.of("chunk", "chunkadmin"), List.of("claim.use", "claim.claims.1", "claim.unclaim", "claim.trust.add", "claim.trust.remove", "claim.trust.list", "claim.settings.title", "claim.info", "claim.help", "claim.tp", "claim.ban", "claim.claims.unlimited", "claim.admin", "claim.admin.bypass", "claim.admin.unclaim", "claim.admin.trust", "claim.admin.settings.title", "claim.admin.unlimited", "claim.admin.ban", "system.claim.use", "system.claim.unlimited", "system.claim.admin")),
         new FeatureBinding(this.spawnFeature, List.of("spawn", "setspawn"), List.of("system.spawn", "system.spawn.others", "system.spawn.set", "system.spawn.set.group", "system.spawn.group.*", "system.spawn.admin")),
         new FeatureBinding(this.rtpFeature, List.of("rtp"), List.of("system.rtp")),
         new FeatureBinding(this.marketFeature, List.of("market"), List.of("system.market.use", "system.market.admin")),
         new FeatureBinding(this.teleportFeature, List.of("tpa", "tpaaccept", "tpacancel", "tpaauto", "tpalookup", "tpahere", "tphere", "tp"), List.of("system.tpa", "system.tpa.auto", "system.tpa.here", "system.tpa.admin", "system.tp", "system.tp.here")),
         new FeatureBinding(this.codeFeature, List.of("code", "codecreate", "codeconfig", "codereset", "codedelete", "codetop"), List.of("system.code.use", "system.code.top", "system.code.admin")),
         new FeatureBinding(this.clanFeature, List.of("clan", "clanadmin"), List.of("system.clan.use", "system.clan.create", "system.clan.color", "system.clan.admin", "clan.delete.confirm.bypass")),
         new FeatureBinding(this.pvpFeature, List.of("pvp"), List.of("system.pvp", "system.pvp.admin")),
         new FeatureBinding(this.duelFeature, List.of("duel", "dueladmin"), List.of("system.duel", "system.duel.watch", "system.duel.admin", "system.duel.admin.setkit", "system.duel.admin.delkit")),
         new FeatureBinding(this.discordSyncFeature, List.of("link", "unlink", "galink"), List.of("system.discordsync.link", "system.discordsync.unlink", "system.discordsync.admin", "greenattacklink.admin")),
         new FeatureBinding(this.geldMetaFeature, List.of("geldmeta"), List.of("system.geldmeta.use", "system.geldmeta.admin")),
         new FeatureBinding(this.cookieClickerFeature, List.of("cookieclicker", "cookies", "cookietop"), List.of("system.cookieclicker.use", "system.cookieclicker.alerts", "system.cookieclicker.admin")),
         new FeatureBinding(this.kontoFeature, List.of("konto", "bankadmin"), List.of("system.konto.use", "system.konto.admin")),
         new FeatureBinding(this.parkourFeature, List.of("parkour", "parkouradmin"), List.of("system.parkour.use", "system.parkour.admin")),
         new FeatureBinding(this.kristallShopFeature, List.of("kristallshop"), List.of("system.kristallshop.use", "system.kristallshop.admin")),
         new FeatureBinding(this.dailyFeature, List.of("daily"), List.of("system.daily.use", "system.daily.admin")),
         new FeatureBinding(this.questFeature, List.of("quests"), List.of("system.quests.use", "system.quests.admin")),
         new FeatureBinding(this.tradeFeature, List.of("trade"), List.of("system.trade.use")),
         new FeatureBinding(this.linksFeature, List.of("links"), List.of("system.links.use", "system.links.admin")),
         new FeatureBinding(this.bountyFeature, List.of("bounty", "bountyadmin"), List.of("system.bounty.use", "system.bounty.admin")),
         new FeatureBinding(this.profilFeature, List.of("profil", "profiladmin"), List.of("system.profil.use", "system.profil.admin")),
         new FeatureBinding(this.itemsAdderFeature, List.of("itemsadder"), List.of("system.itemsadder.use", "system.itemsadder.emojis", "system.itemsadder.admin")),
         new FeatureBinding(this.spawnerBreakFeature, List.of(), List.of()),
         new FeatureBinding(this.antiCheatFeature, List.of(), List.of("system.anticheat.alerts")),
         new FeatureBinding(this.mySqlPlayerBridgeFeature, List.of(), List.of("system.mysqlplayerbridge.admin"))
      );

      Map<String, Command> knownCommands = this.getKnownCommandsMap();
      PluginManager pluginManager = this.getServer().getPluginManager();
      Permission adminPermission = pluginManager.getPermission("system.admin");
      Set<String> newDisabledPerms = new HashSet<>();

      for (FeatureBinding binding : bindings) {
         boolean enabled = binding.feature != null && binding.feature.isEnabled();
         for (String commandName : binding.commands) {
            String key = commandName.toLowerCase(Locale.ROOT);
            PluginCommand pluginCommand = this.getCommand(key);
            if (pluginCommand != null) {
               this.savedFeatureCommands.putIfAbsent(key, pluginCommand);
            }
            Command cmd = this.savedFeatureCommands.get(key);
            if (knownCommands != null && cmd != null) {
               List<String> labels = new ArrayList<>();
               labels.add(key);
               for (String alias : cmd.getAliases()) {
                  labels.add(alias.toLowerCase(Locale.ROOT));
               }
               if (enabled) {
                  for (String lbl : labels) {
                     Command current = knownCommands.get(lbl);
                     if (current != null && current != cmd && !(current instanceof PluginCommand pc && pc.getPlugin() == this)) {
                        this.displacedCommands.putIfAbsent(lbl, current);
                     }
                     knownCommands.put(lbl, cmd);
                     knownCommands.put("greenattack-system:" + lbl, cmd);
                     knownCommands.put("ga-system:" + lbl, cmd);
                  }
               } else {
                  for (String lbl : labels) {
                     knownCommands.remove("greenattack-system:" + lbl, cmd);
                     knownCommands.remove("ga-system:" + lbl, cmd);
                     if (knownCommands.remove(lbl, cmd)) {
                        Command displaced = this.displacedCommands.get(lbl);
                        if (displaced != null) {
                           knownCommands.put(lbl, displaced);
                        } else {
                           Command fallback = knownCommands.get("minecraft:" + lbl);
                           if (fallback == null) {
                              for (Map.Entry<String, Command> entry : knownCommands.entrySet()) {
                                 String k = entry.getKey();
                                 if (k.endsWith(":" + lbl)
                                    && !k.startsWith("greenattack-system:")
                                    && !k.startsWith("ga-system:")
                                    && entry.getValue() != cmd) {
                                    fallback = entry.getValue();
                                    break;
                                 }
                              }
                           }
                           if (fallback != null) {
                              knownCommands.put(lbl, fallback);
                           }
                        }
                     }
                  }
               }
            }
         }

         for (String permName : binding.permissions) {
            String permKey = permName.toLowerCase(Locale.ROOT);
            Permission existing = pluginManager.getPermission(permName);
            if (existing != null) {
               this.savedFeaturePermissions.putIfAbsent(permKey, existing);
            }
            if (enabled) {
               Permission saved = this.savedFeaturePermissions.get(permKey);
               if (saved == null && pluginManager.getPermission(permName) == null) {
                  saved = new Permission(permName);
                  this.savedFeaturePermissions.put(permKey, saved);
               }
               if (saved != null && pluginManager.getPermission(permName) == null) {
                  try {
                     pluginManager.addPermission(saved);
                  } catch (IllegalArgumentException ignored) {
                  }
               }
               this.offerPermissionToLuckPerms(permName);
            } else {
               newDisabledPerms.add(permKey);
               if (existing != null) {
                  pluginManager.removePermission(existing);
               }
               if (adminPermission != null) {
                  adminPermission.getChildren().remove(permName);
                  adminPermission.getChildren().remove(permKey);
               }
            }
         }
      }

      if (knownCommands != null) {
         for (String coreCmdName : List.of("greenattack", "slots", "reset-death", "haupt-world")) {
            PluginCommand coreCmd = this.getCommand(coreCmdName);
            if (coreCmd == null) {
               continue;
            }
            List<String> coreLabels = new ArrayList<>();
            coreLabels.add(coreCmdName.toLowerCase(Locale.ROOT));
            for (String alias : coreCmd.getAliases()) {
               coreLabels.add(alias.toLowerCase(Locale.ROOT));
            }
            for (String lbl : coreLabels) {
               knownCommands.put("greenattack-system:" + lbl, coreCmd);
               knownCommands.put("ga-system:" + lbl, coreCmd);
            }
         }
      }

      this.disabledFeaturePermissions.clear();
      this.disabledFeaturePermissions.addAll(newDisabledPerms);

      if (adminPermission != null) {
         adminPermission.recalculatePermissibles();
      }
      this.inheritSystemPermissions();
      this.refreshOnlineCommandTrees();
      if (this.isEnabled()) {
         final List<String> enabledPerms = new ArrayList<>();
         for (FeatureBinding binding : bindings) {
            if (binding.feature != null && binding.feature.isEnabled()) {
               enabledPerms.addAll(binding.permissions);
            }
         }
         this.getServer().getScheduler().runTaskLater(this, () -> {
            for (String perm : enabledPerms) {
               this.offerPermissionToLuckPerms(perm);
            }
         }, 20L);
      }
   }

   private void offerPermissionToLuckPerms(String permission) {
      if (permission == null || permission.isBlank()) {
         return;
      }
      try {
         org.bukkit.plugin.Plugin lp = this.getServer().getPluginManager().getPlugin("LuckPerms");
         if (lp == null || !lp.isEnabled()) {
            return;
         }
         Object lpInternal = null;
         // Path 1: LuckPermsProvider.get() -> field "plugin"
         try {
            Object api = net.luckperms.api.LuckPermsProvider.get();
            if (api != null) {
               for (Class<?> c = api.getClass(); c != null && lpInternal == null; c = c.getSuperclass()) {
                  try {
                     java.lang.reflect.Field f = c.getDeclaredField("plugin");
                     f.setAccessible(true);
                     lpInternal = f.get(api);
                  } catch (NoSuchFieldException ignored) {
                  }
               }
            }
         } catch (Throwable ignored) {
         }
         // Path 2: LPBukkitBootstrap -> field "plugin" or method getPlugin()
         if (lpInternal == null) {
            for (Class<?> c = lp.getClass(); c != null && lpInternal == null; c = c.getSuperclass()) {
               try {
                  java.lang.reflect.Field f = c.getDeclaredField("plugin");
                  f.setAccessible(true);
                  lpInternal = f.get(lp);
               } catch (NoSuchFieldException ignored) {
               }
            }
         }
         if (lpInternal != null) {
            Object registry = lpInternal.getClass().getMethod("getPermissionRegistry").invoke(lpInternal);
            if (registry != null) {
               registry.getClass().getMethod("offer", String.class).invoke(registry, permission);
            }
         }
      } catch (Throwable ignored) {
      }
   }

   private Map<String, Command> getKnownCommandsMap() {
      try {
         return this.getServer().getCommandMap().getKnownCommands();
      } catch (Throwable exception) {
         return null;
      }
   }

   private record FeatureBinding(de.greenattack.system.features.FeatureModule feature, List<String> commands, List<String> permissions) {
   }

   public void reloadFromAdmin(CommandSender sender) {
      List<String> failed = new ArrayList<>();
      java.io.File rootConfigFile = new java.io.File(this.getDataFolder(), "config.yml");
      if (rootConfigFile.isFile()) {
         org.bukkit.configuration.file.YamlConfiguration probe = new org.bukkit.configuration.file.YamlConfiguration();
         try {
            probe.load(rootConfigFile);
            this.reloadConfig();
         } catch (Exception ex) {
            failed.add("config.yml");
            this.getLogger().severe("Hauptkonfiguration config.yml ist ungültig und wurde beim Reload übersprungen: " + ex.getMessage());
         }
      } else {
         this.reloadConfig();
      }
      this.reloadSafely("Haupt-Config", () -> {
         this.ensureGlobalPrefix();
         this.ensureChatConfigDefaults();
         this.ensureEconomyConfigDefaults();
         this.applyPermissionSetting();
         this.applyConfiguredSlotLimit();
         this.applyAdvancementAnnouncementRule();
         if (this.updateChecker != null) {
            this.updateChecker.reload();
         }
      }, failed);
      this.reloadSafely("Economy", this::setupEconomy, failed);
      int reloadedCount = this.reloadFeatures(failed);
      if (!this.isEndEnabled()) {
         World overworld = this.getServer().getWorlds().stream()
            .filter(w -> w.getEnvironment() == Environment.NORMAL)
            .findFirst()
            .orElse(null);
         if (overworld != null) {
            for (Player online : this.getServer().getOnlinePlayers()) {
               if (!this.canEnterEnd(online) && online.getWorld().getEnvironment() == Environment.THE_END) {
                  online.teleport(overworld.getSpawnLocation());
                  this.sendEndBlockedMessage(online);
               }
            }
         }
      }
      if (failed.isEmpty()) {
         this.sendConfiguredMessage(sender, "messages.reload-success", "&aKonfiguration wurde neu geladen.");
         this.getLogger().info(sender.getName() + " hat die Konfiguration und " + reloadedCount + " Features erfolgreich neu geladen.");
      } else {
         String list = String.join(", ", failed);
         this.sendPrefixedMessage(sender, "&eReload abgeschlossen (" + reloadedCount + " Features), aber fehlerhaft: &c" + list + " &7(siehe Konsole).");
         this.getLogger().warning(sender.getName() + " hat einen Reload ausgeführt; fehlerhafte Module: " + list);
      }
   }

   private void reloadSafely(String name, Runnable action, List<String> failed) {
      try {
         action.run();
      } catch (Throwable throwable) {
         failed.add(name);
         this.getLogger().log(java.util.logging.Level.SEVERE, "Fehler beim Reload von '" + name + "':", throwable);
      }
   }

   private int reloadModule(de.greenattack.system.features.FeatureModule module, Runnable reloadAction, List<String> failed) {
      if (module == null) {
         return 0;
      }
      String name = module.getFeatureName();
      try {
         reloadAction.run();
         if (module.getLastReloadError() != null) {
            failed.add(name + " (YAML)");
         }
         return 1;
      } catch (Throwable throwable) {
         failed.add(name);
         this.getLogger().log(java.util.logging.Level.SEVERE, "Fehler beim Reload von Feature '" + name + "':", throwable);
         return 0;
      }
   }

   private int reloadFeatures(List<String> failed) {
      int count = 0;
      count += this.reloadModule(this.adminFeature, () -> this.adminFeature.reloadFeature(), failed);
      count += this.reloadModule(this.isignFeature, () -> this.isignFeature.reload(), failed);
      count += this.reloadModule(this.newsFeature, () -> this.newsFeature.reloadFeature(), failed);
      count += this.reloadModule(this.itemDatabaseFeature, () -> this.itemDatabaseFeature.reload(), failed);
      count += this.reloadModule(this.customCommandsFeature, () -> this.customCommandsFeature.reloadFeature(), failed);
      count += this.reloadModule(this.monitoringFeature, () -> this.monitoringFeature.reloadFeature(), failed);
      count += this.reloadModule(this.aktionshausFeature, () -> this.aktionshausFeature.reloadFeature(), failed);
      count += this.reloadModule(this.kristallFeature, () -> this.kristallFeature.reloadFeature(), failed);
      count += this.reloadModule(this.rankFeature, () -> this.rankFeature.reload(), failed);
      count += this.reloadModule(this.homeFeature, () -> this.homeFeature.reloadFeature(), failed);
      count += this.reloadModule(this.playtimeFeature, () -> this.playtimeFeature.reloadFeature(), failed);
      count += this.reloadModule(this.oneClickFeature, () -> this.oneClickFeature.reload(), failed);
      count += this.reloadModule(this.payFeature, () -> this.payFeature.reloadFeature(), failed);
      count += this.reloadModule(this.economyFeature, () -> this.economyFeature.reload(), failed);
      count += this.reloadModule(this.gamemodeFeature, () -> this.gamemodeFeature.reload(), failed);
      count += this.reloadModule(this.flyFeature, () -> this.flyFeature.reloadFeature(), failed);
      count += this.reloadModule(this.msgFeature, () -> this.msgFeature.reloadFeature(), failed);
      count += this.reloadModule(this.ecFeature, () -> this.ecFeature.reloadFeature(), failed);
      count += this.reloadModule(this.inventoryFeature, () -> this.inventoryFeature.reloadFeature(), failed);
      count += this.reloadModule(this.claimFeature, () -> this.claimFeature.reloadFeature(), failed);
      count += this.reloadModule(this.spawnFeature, () -> this.spawnFeature.reloadFeature(), failed);
      count += this.reloadModule(this.rtpFeature, () -> this.rtpFeature.reloadFeature(), failed);
      count += this.reloadModule(this.marketFeature, () -> this.marketFeature.reloadFeature(), failed);
      count += this.reloadModule(this.mySqlPlayerBridgeFeature, () -> this.mySqlPlayerBridgeFeature.reloadFeature(), failed);
      count += this.reloadModule(this.teleportFeature, () -> this.teleportFeature.reloadFeature(), failed);
      count += this.reloadModule(this.antiCheatFeature, () -> this.antiCheatFeature.reloadFeature(), failed);
      count += this.reloadModule(this.sellFeature, () -> this.sellFeature.reloadFeature(), failed);
      count += this.reloadModule(this.kitFeature, () -> this.kitFeature.reloadFeature(), failed);
      count += this.reloadModule(this.codeFeature, () -> this.codeFeature.reloadFeature(), failed);
      count += this.reloadModule(this.clanFeature, () -> this.clanFeature.reloadFeature(), failed);
      count += this.reloadModule(this.pvpFeature, () -> this.pvpFeature.reloadFeature(), failed);
      count += this.reloadModule(this.duelFeature, () -> this.duelFeature.reloadFeature(), failed);
      count += this.reloadModule(this.discordSyncFeature, () -> this.discordSyncFeature.reloadFeature(), failed);
      count += this.reloadModule(this.geldMetaFeature, () -> this.geldMetaFeature.reloadFeature(), failed);
      count += this.reloadModule(this.cookieClickerFeature, () -> this.cookieClickerFeature.reloadFeature(), failed);
      count += this.reloadModule(this.kontoFeature, () -> this.kontoFeature.reloadFeature(), failed);
      count += this.reloadModule(this.parkourFeature, () -> this.parkourFeature.reloadFeature(), failed);
      count += this.reloadModule(this.kristallShopFeature, () -> this.kristallShopFeature.reloadFeature(), failed);
      count += this.reloadModule(this.dailyFeature, () -> this.dailyFeature.reloadFeature(), failed);
      count += this.reloadModule(this.questFeature, () -> this.questFeature.reloadFeature(), failed);
      count += this.reloadModule(this.tradeFeature, () -> this.tradeFeature.reloadFeature(), failed);
      count += this.reloadModule(this.linksFeature, () -> this.linksFeature.reloadFeature(), failed);
      count += this.reloadModule(this.spawnerBreakFeature, () -> this.spawnerBreakFeature.reloadFeature(), failed);
      count += this.reloadModule(this.bountyFeature, () -> this.bountyFeature.reloadFeature(), failed);
      count += this.reloadModule(this.profilFeature, () -> this.profilFeature.reloadFeature(), failed);
      count += this.reloadModule(this.itemsAdderFeature, () -> this.itemsAdderFeature.reloadFeature(), failed);

      this.reloadSafely("Feature-Commands", this::syncEnabledFeatures, failed);
      this.reloadSafely("Placeholders", this::syncPlaceholderExpansions, failed);
      return count;
   }

   private void syncPlaceholderExpansions() {
      boolean papiEnabled = this.getConfig().getBoolean("placeholderapi.enabled", true);
      if (papiEnabled && this.kristallFeature != null && this.kristallFeature.isEnabled()) {
         this.registerKristallPlaceholderExpansion();
      } else {
         this.unregisterKristallPlaceholderExpansion();
      }

      boolean ecoActive = this.getConfig().getBoolean("economy.enabled", true)
         && (this.economyFeature == null || this.economyFeature.isEnabled());
      boolean extraPlaceholdersActive = (this.itemsAdderFeature != null && this.itemsAdderFeature.isEnabled())
         || (this.bountyFeature != null && this.bountyFeature.isEnabled())
         || (this.cookieClickerFeature != null && this.cookieClickerFeature.isEnabled())
         || (this.kontoFeature != null && this.kontoFeature.isEnabled());
      if (papiEnabled && (ecoActive || extraPlaceholdersActive)) {
         this.registerEconomyPlaceholderExpansion();
      } else {
         this.unregisterEconomyPlaceholderExpansion();
      }
   }

   private void registerKristallPlaceholderExpansion() {
      if (this.kristallPlaceholderExpansion == null) {
         if (this.kristallFeature != null
            && this.getConfig().getBoolean("placeholderapi.enabled", true)
            && this.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
               Class<?> expansionClass = Class.forName(
                  "de.greenattack.system.features.KristallPlaceholderExpansion", true, GreenAttackSystemPlugin.class.getClassLoader()
               );
               Object expansion = expansionClass.getConstructor(GreenAttackSystemPlugin.class, KristallFeature.class).newInstance(this, this.kristallFeature);
               boolean registered = (Boolean)expansionClass.getMethod("register").invoke(expansion);
               if (registered) {
                  this.kristallPlaceholderExpansion = expansion;
                  this.getLogger().info("Kristall-Placeholder für PlaceholderAPI sind aktiv (%kristall_balance%).");
               } else {
                  this.getLogger().warning("Die Kristall-Placeholder konnten nicht bei PlaceholderAPI registriert werden.");
               }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
               this.getLogger().warning("Die Kristall-Placeholder konnten nicht geladen werden: " + exception.getMessage());
            }
         }
      }
   }

   private void unregisterKristallPlaceholderExpansion() {
      if (this.kristallPlaceholderExpansion != null) {
         try {
            this.kristallPlaceholderExpansion.getClass().getMethod("unregister").invoke(this.kristallPlaceholderExpansion);
         } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            this.getLogger().warning("Die Kristall-Placeholder konnten nicht entfernt werden: " + exception.getMessage());
         } finally {
            this.kristallPlaceholderExpansion = null;
         }
      }
   }

   private void registerEconomyPlaceholderExpansion() {
      if (this.economyPlaceholderExpansion == null) {
         if (this.getConfig().getBoolean("placeholderapi.enabled", true) && this.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
               Class<?> expansionClass = Class.forName(
                  "de.greenattack.system.economy.EconomyPlaceholderExpansion", true, GreenAttackSystemPlugin.class.getClassLoader()
               );
               Object expansion = expansionClass.getConstructor(GreenAttackSystemPlugin.class).newInstance(this);
               boolean registered = (Boolean)expansionClass.getMethod("register").invoke(expansion);
               if (registered) {
                  this.economyPlaceholderExpansion = expansion;
                  this.getLogger().info("GreenAttack-Economy-Placeholder für PlaceholderAPI sind aktiv (%greenattack_eco_balance_commas%).");
               } else {
                  this.getLogger().warning("Die GreenAttack-Economy-Placeholder konnten nicht bei PlaceholderAPI registriert werden.");
               }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
               this.getLogger().warning("Die GreenAttack-Economy-Placeholder konnten nicht geladen werden: " + exception.getMessage());
            }
         }
      }
   }

   private void unregisterEconomyPlaceholderExpansion() {
      if (this.economyPlaceholderExpansion != null) {
         try {
            this.economyPlaceholderExpansion.getClass().getMethod("unregister").invoke(this.economyPlaceholderExpansion);
         } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            this.getLogger().warning("Die GreenAttack-Economy-Placeholder konnten nicht entfernt werden: " + exception.getMessage());
         } finally {
            this.economyPlaceholderExpansion = null;
         }
      }
   }

   public void setSlotLimit(CommandSender sender, String input) {
      int slots;
      try {
         slots = Integer.parseInt(input);
      } catch (NumberFormatException exception) {
         this.sendPrefixedMessage(sender, "&cBitte gib eine ganze Zahl zwischen 1 und 10000 an.");
         return;
      }

      if (slots >= 1 && slots <= 10000) {
         this.getConfig().set("slots.max-players", slots);
         this.saveConfig();
         this.getServer().setMaxPlayers(slots);
         String message = this.getConfig().getString("messages.slots-updated", "&aSpielerlimit dieses Servers auf &e%slots% &agesetzt.");
         this.sendPrefixedMessage(sender, message.replace("%slots%", Integer.toString(slots)));
         this.getLogger().info(sender.getName() + " hat das Spielerlimit dieses Servers auf " + slots + " gesetzt.");
      } else {
         this.sendPrefixedMessage(sender, "&cDas Spielerlimit muss zwischen 1 und 10000 liegen.");
      }
   }

   private void applyConfiguredSlotLimit() {
      int slots = this.getConfig().getInt("slots.max-players", -1);
      if (slots != -1) {
         if (slots >= 1 && slots <= 10000) {
            this.getServer().setMaxPlayers(slots);
         } else {
            this.getLogger().warning("Ungültiger Wert für slots.max-players; verwende das Spielerlimit aus server.properties.");
         }
      }
   }

   private void sendConfiguredMessage(CommandSender sender, String path, String fallback) {
      this.sendPrefixedMessage(sender, this.getConfig().getString(path, fallback));
   }

   private void sendPrefixedMessage(CommandSender sender, String message) {
      String prefix = this.getConfig().getString("messages.prefix", "&2GreenAttack-System &8» &7");
      String raw = message == null ? "" : message;
      String output = raw.contains("{plugin_prefix}") ? raw.replace("{plugin_prefix}", prefix) : prefix + raw;
      if (sender instanceof Player player) {
         output = this.applyPlaceholders(player, output);
      }

      sender.sendMessage(ChatColor.translateAlternateColorCodes('&', output));
   }

   private void setupEconomy() {
      if (!this.getConfig().getBoolean("economy.enabled", true)) {
         this.shutdownEconomy();
         this.economyService = null;
         this.getLogger().info("GreenAttack-Economy ist in der Hauptkonfiguration deaktiviert.");
         return;
      }

      GreenAttackEconomyService greenAttackEconomy;
      if (this.economyService instanceof GreenAttackEconomyService existing) {
         existing.reloadInPlace();
         greenAttackEconomy = existing;
      } else {
         greenAttackEconomy = new GreenAttackEconomyService(this);
         this.economyService = greenAttackEconomy;
      }

      if (this.vaultEconomyProvider == null) {
         if (!this.getServer().getPluginManager().isPluginEnabled("Vault")) {
            this.getLogger().info("GreenAttack-Economy läuft lokal. Vault wurde nicht gefunden; andere Plugins können sie nicht über Vault nutzen.");
         } else {
            try {
               Class<?> bridge = Class.forName(
                  "de.greenattack.system.economy.GreenAttackVaultEconomyProvider", true, GreenAttackSystemPlugin.class.getClassLoader()
               );
               Method register = bridge.getMethod("register", GreenAttackSystemPlugin.class, GreenAttackEconomyService.class);
               this.vaultEconomyProvider = register.invoke(null, this, greenAttackEconomy);
               this.getLogger().info("GreenAttack-Economy ist aktiv und als Vault-Anbieter registriert.");
            } catch (ReflectiveOperationException | LinkageError exception) {
               this.getLogger().warning("GreenAttack-Economy läuft lokal, konnte aber nicht als Vault-Anbieter registriert werden: " + exception.getMessage());
            }
         }
      }
   }

   private void shutdownEconomy() {
      if (this.economyService instanceof GreenAttackEconomyService greenAttackEconomy) {
         greenAttackEconomy.flushOnShutdown();
      }
      if (this.vaultEconomyProvider != null) {
         try {
            Method unregister = this.vaultEconomyProvider.getClass().getMethod("unregister");
            unregister.invoke(this.vaultEconomyProvider);
         } catch (ReflectiveOperationException | LinkageError exception) {
            this.getLogger().warning("Vault-Anbieter konnte nicht sauber abgemeldet werden: " + exception.getMessage());
         }

         this.vaultEconomyProvider = null;
      }
   }

   public EconomyService getEconomyService() {
      return this.economyService;
   }

   public MarketFeature getMarketFeature() {
      return this.marketFeature;
   }

   public boolean isEndEnabled() {
      return this.getConfig().getBoolean("end", true);
   }

   private boolean canEnterEnd(Player player) {
      return this.isEndEnabled() || player.isOp();
   }

   private void sendEndBlockedMessage(Player player) {
      long now = System.currentTimeMillis();
      Long last = this.endBlockedNoticeCooldown.get(player.getUniqueId());
      if (last != null && now - last < 1500L) {
         return;
      }
      this.endBlockedNoticeCooldown.put(player.getUniqueId(), now);
      this.sendConfiguredMessage(player, "messages.end-disabled", "&cDas End ist derzeit geschlossen.");
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onPlayerPortal(PlayerPortalEvent event) {
      Player player = event.getPlayer();
      if (this.canEnterEnd(player)) {
         return;
      }
      boolean fromEnd = event.getFrom() != null && event.getFrom().getWorld() != null && event.getFrom().getWorld().getEnvironment() == Environment.THE_END;
      boolean toEnd = (event.getTo() != null && event.getTo().getWorld() != null && event.getTo().getWorld().getEnvironment() == Environment.THE_END)
         || (!fromEnd && event.getCause() == PlayerTeleportEvent.TeleportCause.END_PORTAL);
      if (toEnd) {
         event.setCancelled(true);
         this.sendEndBlockedMessage(player);
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onPlayerTeleportToEnd(PlayerTeleportEvent event) {
      Player player = event.getPlayer();
      if (this.canEnterEnd(player)) {
         return;
      }
      if (event.getTo() != null && event.getTo().getWorld() != null && event.getTo().getWorld().getEnvironment() == Environment.THE_END) {
         event.setCancelled(true);
         this.sendEndBlockedMessage(player);
      }
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void enforceEndAccessOnJoin(PlayerJoinEvent event) {
      Player player = event.getPlayer();
      if (!this.canEnterEnd(player) && player.getWorld().getEnvironment() == Environment.THE_END) {
         this.getServer().getScheduler().runTask(this, () -> {
            if (!player.isOnline() || this.canEnterEnd(player) || player.getWorld().getEnvironment() != Environment.THE_END) {
               return;
            }
            World overworld = this.getServer().getWorlds().stream()
               .filter(w -> w.getEnvironment() == Environment.NORMAL)
               .findFirst()
               .orElse(null);
            if (overworld != null) {
               Location spawn = overworld.getSpawnLocation();
               player.teleport(spawn);
               this.sendEndBlockedMessage(player);
            }
         });
      }
   }

   @EventHandler
   public void clearEndNoticeCooldownOnQuit(PlayerQuitEvent event) {
      this.endBlockedNoticeCooldown.remove(event.getPlayer().getUniqueId());
   }

   public String applyPlaceholders(OfflinePlayer player, String text) {
      if (text == null) {
         return "";
      }
      String resolved = text.replace("{plugin_prefix}", this.getConfig().getString("messages.prefix", "&2GreenAttack-System &8» &7"));
      if (player != null
         && this.getConfig().getBoolean("placeholderapi.enabled", true)
         && this.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
         try {
            Method method = this.placeholderSetMethod;
            if (method == null && !this.placeholderMethodChecked) {
               this.placeholderMethodChecked = true;
               Class<?> placeholderApi = Class.forName("me.clip.placeholderapi.PlaceholderAPI", true, GreenAttackSystemPlugin.class.getClassLoader());
               method = placeholderApi.getMethod("setPlaceholders", OfflinePlayer.class, String.class);
               this.placeholderSetMethod = method;
            }
            if (method != null) {
               return (String)method.invoke(null, player, resolved);
            }
            return resolved;
         } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            if (!this.placeholderApiWarningLogged) {
               this.placeholderApiWarningLogged = true;
               this.getLogger().warning("PlaceholderAPI konnte einen Text nicht auswerten: " + exception.getMessage());
            }

            return resolved;
         }
      } else {
         return resolved;
      }
   }

   private void applyPermissionSetting() {
      String configuredPermission = this.getConfig().getString("permission.node", "system.playerlimitbreak");
      if (configuredPermission != null && configuredPermission.startsWith("system.") && configuredPermission.matches("[A-Za-z0-9_.-]+")) {
         this.bypassPermission = configuredPermission;
      } else {
         this.getLogger().warning("Ungültiger Wert für permission.node; verwende system.playerlimitbreak.");
         this.bypassPermission = "system.playerlimitbreak";
      }

      if (this.getServer().getPluginManager().getPermission(this.bypassPermission) == null) {
         this.getServer().getPluginManager().addPermission(new Permission(this.bypassPermission, PermissionDefault.FALSE));
      }
   }

   private boolean hasOfflineBypassPermission(UUID uuid, String permission) {
      if (uuid == null || permission == null || permission.isBlank()) {
         return false;
      }
      if (this.getServer().getPluginManager().isPluginEnabled("LuckPerms")) {
         try {
            Class<?> provider = Class.forName("net.luckperms.api.LuckPermsProvider");
            Object lp = provider.getMethod("get").invoke(null);
            Object userManager = lp.getClass().getMethod("getUserManager").invoke(lp);
            Object user = userManager.getClass().getMethod("getUser", UUID.class).invoke(userManager, uuid);
            if (user != null) {
               Object cachedData = user.getClass().getMethod("getCachedData").invoke(user);
               Object permData = cachedData.getClass().getMethod("getPermissionData").invoke(cachedData);
               Object tristate = permData.getClass().getMethod("checkPermission", String.class).invoke(permData, permission);
               return Boolean.TRUE.equals(tristate.getClass().getMethod("asBoolean").invoke(tristate));
            }
         } catch (Throwable ignored) {
         }
      }
      if (permission.equalsIgnoreCase(ADMIN_BYPASS_PERMISSION)) {
         return this.getServer().getOfflinePlayer(uuid).isOp();
      }
      return false;
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onServerFullCheck(PlayerServerFullCheckEvent event) {
      if (event.isAllowed()) {
         return;
      }
      PlayerProfile profile = event.getPlayerProfile();
      UUID uuid = profile.getId();
      String playerName = profile.getName() == null ? String.valueOf(uuid) : profile.getName();
      if (this.hasOfflineBypassPermission(uuid, ADMIN_BYPASS_PERMISSION)) {
         event.allow(true);
         this.getLogger().info(() -> "Admin-Playerlimit-Bypass für " + playerName + " erlaubt.");
      } else if (this.hasOfflineBypassPermission(uuid, this.bypassPermission)) {
         GreenAttackSystemPlugin.LoadStatus status = this.inspectLoad();
         if (status.allowed()) {
            event.allow(true);
            this.getLogger().info(() -> "Playerlimit-Bypass für " + playerName + " erlaubt (" + status.summary() + ").");
         } else {
            String prefix = this.getConfig().getString("messages.prefix", "&2GreenAttack-System &8» &7");
            String message = prefix
               + this.getConfig().getString("messages.overloaded", "&cDer Server ist derzeit stark ausgelastet. Bitte versuche es später erneut.");
            event.deny(LegacyComponentSerializer.legacyAmpersand().deserialize(message));
            this.getLogger()
               .warning(() -> "Playerlimit-Bypass für " + playerName + " wegen hoher Auslastung abgelehnt (" + status.summary() + ").");
         }
      }
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void refreshCommandsAfterPlayerJoin(PlayerJoinEvent event) {
      Player player = event.getPlayer();
      this.getServer().getScheduler().runTask(this, () -> {
         if (player.isOnline()) {
            player.updateCommands();
         }
      });
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void suppressJoinMessage(PlayerJoinEvent event) {
      if (this.getConfig().getBoolean("chat.suppress-join-leave-messages", true)) {
         event.setJoinMessage(null);
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void suppressQuitMessage(PlayerQuitEvent event) {
      if (this.getConfig().getBoolean("chat.suppress-join-leave-messages", true)) {
         event.setQuitMessage(null);
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void suppressDeathMessage(org.bukkit.event.entity.PlayerDeathEvent event) {
      if (this.getConfig().getBoolean("chat.suppress-death-messages", true)) {
         event.deathMessage(null);
         event.setDeathMessage(null);
      }
   }

   private GreenAttackSystemPlugin.LoadStatus inspectLoad() {
      double maxCpu = this.getConfig().getDouble("limits.max-cpu-percent", 85.0) / 100.0;
      double maxJvmMemory = this.getConfig().getDouble("limits.max-jvm-memory-percent", 90.0) / 100.0;
      double maxSystemMemory = this.getConfig().getDouble("limits.max-system-memory-percent", 92.0) / 100.0;
      double rawCpu = this.operatingSystem == null ? -1.0 : this.operatingSystem.getCpuLoad();
      double cpu = Double.isFinite(rawCpu) && rawCpu >= 0.0 ? rawCpu : -1.0;
      Runtime runtime = Runtime.getRuntime();
      double jvmMemory = (double)(runtime.totalMemory() - runtime.freeMemory()) / runtime.maxMemory();
      double systemMemory = -1.0;
      if (this.operatingSystem != null) {
         long total = this.operatingSystem.getTotalMemorySize();
         long free = this.operatingSystem.getFreeMemorySize();
         if (total > 0L && free >= 0L) {
            systemMemory = (double)(total - free) / total;
         }
      }

      boolean unknownIsOverloaded = this.getConfig().getBoolean("limits.deny-if-metric-unavailable", false);
      boolean unknownMetric = cpu < 0.0 || systemMemory < 0.0;
      boolean overloaded = cpu > maxCpu || jvmMemory > maxJvmMemory || systemMemory > maxSystemMemory;
      boolean allowed = !overloaded && (!unknownIsOverloaded || !unknownMetric);
      return new GreenAttackSystemPlugin.LoadStatus(allowed, percent(cpu), percent(jvmMemory), percent(systemMemory), unknownMetric);
   }

   private OperatingSystemMXBean findOperatingSystemBean() {
      if (ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean extended) {
         return extended;
      } else {
         this.getLogger().warning("CPU- und System-RAM-Messwerte sind auf dieser Java-Installation nicht verfügbar.");
         return null;
      }
   }

   private static String percent(double value) {
      return value < 0.0 ? "unbekannt" : String.format(Locale.ROOT, "%.1f%%", value * 100.0);
   }

   private record LoadStatus(boolean allowed, String cpu, String jvmMemory, String systemMemory, boolean hasUnavailableMetric) {
      private String summary() {
         return "CPU="
            + this.cpu
            + ", JVM-RAM="
            + this.jvmMemory
            + ", System-RAM="
            + this.systemMemory
            + (this.hasUnavailableMetric ? " (mindestens ein Messwert fehlt)" : "");
      }
   }
}
