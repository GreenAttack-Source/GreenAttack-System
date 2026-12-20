package de.greenattack.system.features;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;

/**
 * Offizielle deutsche & englische Minecraft-Item-/Blocknamen fuer serverseitige Ausgaben
 * ohne Minecraft-Client (z. B. Discord-Webhook-Embeds in Geld-Meta).
 */
public final class GermanMaterialNames {

    private static final Map<String, String> DE_NAMES = new HashMap<>();

    static {
        // ---- Erze, Barren & Mineralien ----
        DE_NAMES.put("COAL", "Kohle");
        DE_NAMES.put("CHARCOAL", "Holzkohle");
        DE_NAMES.put("COAL_ORE", "Steinkohle");
        DE_NAMES.put("DEEPSLATE_COAL_ORE", "Tiefenschiefer-Steinkohle");
        DE_NAMES.put("COAL_BLOCK", "Kohleblock");
        DE_NAMES.put("RAW_COPPER", "Rohkupfer");
        DE_NAMES.put("COPPER_INGOT", "Kupferbarren");
        DE_NAMES.put("COPPER_ORE", "Kupfererz");
        DE_NAMES.put("DEEPSLATE_COPPER_ORE", "Tiefenschiefer-Kupfererz");
        DE_NAMES.put("COPPER_BLOCK", "Kupferblock");
        DE_NAMES.put("RAW_IRON", "Roheisen");
        DE_NAMES.put("IRON_INGOT", "Eisenbarren");
        DE_NAMES.put("IRON_NUGGET", "Eisenklumpen");
        DE_NAMES.put("IRON_ORE", "Eisenerz");
        DE_NAMES.put("DEEPSLATE_IRON_ORE", "Tiefenschiefer-Eisenerz");
        DE_NAMES.put("IRON_BLOCK", "Eisenblock");
        DE_NAMES.put("RAW_GOLD", "Rohgold");
        DE_NAMES.put("GOLD_INGOT", "Goldbarren");
        DE_NAMES.put("GOLD_NUGGET", "Goldklumpen");
        DE_NAMES.put("GOLD_ORE", "Golderz");
        DE_NAMES.put("DEEPSLATE_GOLD_ORE", "Tiefenschiefer-Golderz");
        DE_NAMES.put("NETHER_GOLD_ORE", "Nethergolderz");
        DE_NAMES.put("GOLD_BLOCK", "Goldblock");
        DE_NAMES.put("LAPIS_LAZULI", "Lapislazuli");
        DE_NAMES.put("LAPIS_ORE", "Lapislazulierz");
        DE_NAMES.put("DEEPSLATE_LAPIS_ORE", "Tiefenschiefer-Lapislazulierz");
        DE_NAMES.put("LAPIS_BLOCK", "Lapislazuliblock");
        DE_NAMES.put("REDSTONE", "Redstone-Staub");
        DE_NAMES.put("REDSTONE_ORE", "Redstone-Erz");
        DE_NAMES.put("DEEPSLATE_REDSTONE_ORE", "Tiefenschiefer-Redstone-Erz");
        DE_NAMES.put("REDSTONE_BLOCK", "Redstone-Block");
        DE_NAMES.put("QUARTZ", "Netherquarz");
        DE_NAMES.put("NETHER_QUARTZ_ORE", "Netherquarzerz");
        DE_NAMES.put("QUARTZ_BLOCK", "Quarzblock");
        DE_NAMES.put("AMETHYST_SHARD", "Amethystscherbe");
        DE_NAMES.put("AMETHYST_BLOCK", "Amethystblock");
        DE_NAMES.put("FLINT", "Feuerstein");
        DE_NAMES.put("RESIN_CLUMP", "Harzklumpen");
        DE_NAMES.put("RESIN_BRICK", "Harzziegel");
        DE_NAMES.put("RESIN_BLOCK", "Harzblock");
        DE_NAMES.put("DIAMOND", "Diamant");
        DE_NAMES.put("DIAMOND_ORE", "Diamanterz");
        DE_NAMES.put("DEEPSLATE_DIAMOND_ORE", "Tiefenschiefer-Diamanterz");
        DE_NAMES.put("DIAMOND_BLOCK", "Diamantblock");
        DE_NAMES.put("EMERALD", "Smaragd");
        DE_NAMES.put("EMERALD_ORE", "Smaragderz");
        DE_NAMES.put("DEEPSLATE_EMERALD_ORE", "Tiefenschiefer-Smaragderz");
        DE_NAMES.put("EMERALD_BLOCK", "Smaragdblock");
        DE_NAMES.put("ECHO_SHARD", "Echoscherbe");
        DE_NAMES.put("ANCIENT_DEBRIS", "Antiker Schrott");
        DE_NAMES.put("NETHERITE_SCRAP", "Netheritplatten");
        DE_NAMES.put("NETHERITE_INGOT", "Netheritbarren");
        DE_NAMES.put("NETHERITE_BLOCK", "Netheritblock");

        // ---- Steine, Erde, Sand, Eis & Naturbloecke ----
        DE_NAMES.put("COBBLESTONE", "Bruchstein");
        DE_NAMES.put("MOSSY_COBBLESTONE", "Bemooster Bruchstein");
        DE_NAMES.put("STONE", "Stein");
        DE_NAMES.put("SMOOTH_STONE", "Glatter Stein");
        DE_NAMES.put("STONE_BRICKS", "Steinziegel");
        DE_NAMES.put("COBBLED_DEEPSLATE", "Bruchtiefenschiefer");
        DE_NAMES.put("DEEPSLATE", "Tiefenschiefer");
        DE_NAMES.put("TUFF", "Tuffstein");
        DE_NAMES.put("CALCITE", "Kalzit");
        DE_NAMES.put("GRANITE", "Granit");
        DE_NAMES.put("DIORITE", "Diorit");
        DE_NAMES.put("ANDESITE", "Andesit");
        DE_NAMES.put("DRIPSTONE_BLOCK", "Tropfsteinblock");
        DE_NAMES.put("POINTED_DRIPSTONE", "Spitzer Tropfstein");
        DE_NAMES.put("DIRT", "Erde");
        DE_NAMES.put("COARSE_DIRT", "Grobe Erde");
        DE_NAMES.put("GRASS_BLOCK", "Grasblock");
        DE_NAMES.put("PODZOL", "Podsol");
        DE_NAMES.put("MYCELIUM", "Myzel");
        DE_NAMES.put("ROOTED_DIRT", "Wurzelerde");
        DE_NAMES.put("MUD", "Schlamm");
        DE_NAMES.put("PACKED_MUD", "Fester Schlamm");
        DE_NAMES.put("CLAY", "Ton");
        DE_NAMES.put("CLAY_BALL", "Tonklumpen");
        DE_NAMES.put("BRICK", "Ziegel");
        DE_NAMES.put("BRICKS", "Ziegelsteine");
        DE_NAMES.put("TERRACOTTA", "Keramik");
        DE_NAMES.put("SAND", "Sand");
        DE_NAMES.put("RED_SAND", "Roter Sand");
        DE_NAMES.put("SANDSTONE", "Sandstein");
        DE_NAMES.put("RED_SANDSTONE", "Roter Sandstein");
        DE_NAMES.put("GRAVEL", "Kies");
        DE_NAMES.put("GLASS", "Glas");
        DE_NAMES.put("ICE", "Eis");
        DE_NAMES.put("PACKED_ICE", "Packeis");
        DE_NAMES.put("BLUE_ICE", "Blaueis");
        DE_NAMES.put("SNOWBALL", "Schneeball");
        DE_NAMES.put("SNOW_BLOCK", "Schneeblock");
        DE_NAMES.put("OBSIDIAN", "Obsidian");
        DE_NAMES.put("CRYING_OBSIDIAN", "Weinender Obsidian");

        // ---- Holz, Setzlinge & Pflanzen ----
        DE_NAMES.put("OAK_LOG", "Eichenstamm");
        DE_NAMES.put("SPRUCE_LOG", "Fichtenstamm");
        DE_NAMES.put("BIRCH_LOG", "Birkenstamm");
        DE_NAMES.put("JUNGLE_LOG", "Tropenbaumstamm");
        DE_NAMES.put("ACACIA_LOG", "Akazienstamm");
        DE_NAMES.put("DARK_OAK_LOG", "Schwarzeichenstamm");
        DE_NAMES.put("MANGROVE_LOG", "Mangrovenstamm");
        DE_NAMES.put("CHERRY_LOG", "Kirschstamm");
        DE_NAMES.put("PALE_OAK_LOG", "Blasseichenstamm");
        DE_NAMES.put("CRIMSON_STEM", "Karmesinstiel");
        DE_NAMES.put("WARPED_STEM", "Wirrstiel");
        DE_NAMES.put("BAMBOO", "Bambus");
        DE_NAMES.put("BAMBOO_BLOCK", "Bambusblock");
        DE_NAMES.put("SUGAR_CANE", "Zuckerrohr");
        DE_NAMES.put("CACTUS", "Kaktus");
        DE_NAMES.put("OAK_SAPLING", "Eichensetzling");
        DE_NAMES.put("SPRUCE_SAPLING", "Fichtensetzling");
        DE_NAMES.put("BIRCH_SAPLING", "Birkensetzling");
        DE_NAMES.put("JUNGLE_SAPLING", "Tropenbaumsetzling");
        DE_NAMES.put("ACACIA_SAPLING", "Akaziensetzling");
        DE_NAMES.put("DARK_OAK_SAPLING", "Schwarzeichensetzling");
        DE_NAMES.put("MANGROVE_PROPAGULE", "Mangrovenkeimling");
        DE_NAMES.put("CHERRY_SAPLING", "Kirschsetzling");
        DE_NAMES.put("PALE_OAK_SAPLING", "Blasseichensetzling");
        DE_NAMES.put("MOSS_BLOCK", "Moosblock");
        DE_NAMES.put("AZALEA", "Azalee");
        DE_NAMES.put("FLOWERING_AZALEA", "Blühende Azalee");
        DE_NAMES.put("VINE", "Ranken");
        DE_NAMES.put("GLOW_LICHEN", "Leuchtflechte");
        DE_NAMES.put("LILY_PAD", "Seerosenblatt");
        DE_NAMES.put("KELP", "Seetang");
        DE_NAMES.put("DRIED_KELP", "Getrockneter Seetang");
        DE_NAMES.put("SEA_PICKLE", "Meeresgurke");
        DE_NAMES.put("SPONGE", "Schwamm");
        DE_NAMES.put("WET_SPONGE", "Nasser Schwamm");

        // ---- Landwirtschaft, Nahrung & Tiere ----
        DE_NAMES.put("WHEAT", "Weizen");
        DE_NAMES.put("WHEAT_SEEDS", "Weizensamen");
        DE_NAMES.put("HAY_BLOCK", "Strohballen");
        DE_NAMES.put("BREAD", "Brot");
        DE_NAMES.put("CARROT", "Karotte");
        DE_NAMES.put("GOLDEN_CARROT", "Goldene Karotte");
        DE_NAMES.put("POTATO", "Kartoffel");
        DE_NAMES.put("BAKED_POTATO", "Ofenkartoffel");
        DE_NAMES.put("BEETROOT", "Rote Bete");
        DE_NAMES.put("BEETROOT_SEEDS", "Rote-Bete-Samen");
        DE_NAMES.put("PUMPKIN", "Kürbis");
        DE_NAMES.put("CARVED_PUMPKIN", "Geschnitzter Kürbis");
        DE_NAMES.put("MELON", "Melone");
        DE_NAMES.put("MELON_SLICE", "Melonenscheibe");
        DE_NAMES.put("COCOA_BEANS", "Kakaobohnen");
        DE_NAMES.put("SWEET_BERRIES", "Süßbeeren");
        DE_NAMES.put("GLOW_BERRIES", "Leuchtbeeren");
        DE_NAMES.put("APPLE", "Apfel");
        DE_NAMES.put("GOLDEN_APPLE", "Goldener Apfel");
        DE_NAMES.put("ENCHANTED_GOLDEN_APPLE", "Verzauberter goldener Apfel");
        DE_NAMES.put("BROWN_MUSHROOM", "Brauner Pilz");
        DE_NAMES.put("RED_MUSHROOM", "Roter Pilz");
        DE_NAMES.put("BEEF", "Rohes Rindfleisch");
        DE_NAMES.put("COOKED_BEEF", "Steak");
        DE_NAMES.put("PORKCHOP", "Rohes Schweinefleisch");
        DE_NAMES.put("COOKED_PORKCHOP", "Gebratenes Schweinefleisch");
        DE_NAMES.put("MUTTON", "Rohes Hammelfleisch");
        DE_NAMES.put("COOKED_MUTTON", "Gebratenes Hammelfleisch");
        DE_NAMES.put("CHICKEN", "Rohes Hühnchen");
        DE_NAMES.put("COOKED_CHICKEN", "Gebratenes Hühnchen");
        DE_NAMES.put("RABBIT", "Rohes Kaninchen");
        DE_NAMES.put("COOKED_RABBIT", "Gebratenes Kaninchen");
        DE_NAMES.put("COD", "Roher Kabeljau");
        DE_NAMES.put("COOKED_COD", "Gebratener Kabeljau");
        DE_NAMES.put("SALMON", "Roher Lachs");
        DE_NAMES.put("COOKED_SALMON", "Gebratener Lachs");
        DE_NAMES.put("TROPICAL_FISH", "Tropenfisch");
        DE_NAMES.put("PUFFERFISH", "Kugelfisch");
        DE_NAMES.put("EGG", "Ei");
        DE_NAMES.put("HONEYCOMB", "Honigwabe");
        DE_NAMES.put("HONEY_BOTTLE", "Honigflasche");
        DE_NAMES.put("HONEY_BLOCK", "Honigblock");
        DE_NAMES.put("LEATHER", "Leder");
        DE_NAMES.put("WHITE_WOOL", "Weiße Wolle");
        DE_NAMES.put("FEATHER", "Feder");
        DE_NAMES.put("SUGAR", "Zucker");
        DE_NAMES.put("PAPER", "Papier");
        DE_NAMES.put("BOOK", "Buch");

        // ---- Mob-Drops ----
        DE_NAMES.put("ROTTEN_FLESH", "Verrottetes Fleisch");
        DE_NAMES.put("BONE", "Knochen");
        DE_NAMES.put("BONE_MEAL", "Knochenmehl");
        DE_NAMES.put("BONE_BLOCK", "Knochenblock");
        DE_NAMES.put("STRING", "Faden");
        DE_NAMES.put("SPIDER_EYE", "Spinnenauge");
        DE_NAMES.put("GUNPOWDER", "Schwarzpulver");
        DE_NAMES.put("SLIME_BALL", "Schleimball");
        DE_NAMES.put("SLIME_BLOCK", "Schleimblock");
        DE_NAMES.put("ENDER_PEARL", "Enderperle");
        DE_NAMES.put("ENDER_EYE", "Enderauge");
        DE_NAMES.put("BLAZE_ROD", "Lohenrute");
        DE_NAMES.put("BLAZE_POWDER", "Lohenstaub");
        DE_NAMES.put("MAGMA_CREAM", "Magmacreme");
        DE_NAMES.put("GHAST_TEAR", "Ghastträne");
        DE_NAMES.put("PHANTOM_MEMBRANE", "Phantomhaut");
        DE_NAMES.put("PRISMARINE_SHARD", "Prismarinscherbe");
        DE_NAMES.put("PRISMARINE_CRYSTALS", "Prismarinkristalle");
        DE_NAMES.put("INK_SAC", "Tintenbeutel");
        DE_NAMES.put("GLOW_INK_SAC", "Leuchttintenbeutel");
        DE_NAMES.put("RABBIT_HIDE", "Kaninchenfell");
        DE_NAMES.put("RABBIT_FOOT", "Hasenpfote");
        DE_NAMES.put("TURTLE_SCUTE", "Schildkrötenhornschild");
        DE_NAMES.put("ARMADILLO_SCUTE", "Gürteltierhornschild");
        DE_NAMES.put("BREEZE_ROD", "Windrute");
        DE_NAMES.put("NAUTILUS_SHELL", "Nautilusschale");
        DE_NAMES.put("WITHER_SKELETON_SKULL", "Witherskelettschädel");
        DE_NAMES.put("SHULKER_SHELL", "Shulker-Schale");
        DE_NAMES.put("TOTEM_OF_UNDYING", "Totem der Unsterblichkeit");

        // ---- Nether & End ----
        DE_NAMES.put("NETHERRACK", "Netherrack");
        DE_NAMES.put("SOUL_SAND", "Seelensand");
        DE_NAMES.put("SOUL_SOIL", "Seelenerde");
        DE_NAMES.put("BASALT", "Basalt");
        DE_NAMES.put("BLACKSTONE", "Schwarzstein");
        DE_NAMES.put("GILDED_BLACKSTONE", "Golddurchzogener Schwarzstein");
        DE_NAMES.put("MAGMA_BLOCK", "Magmablock");
        DE_NAMES.put("GLOWSTONE", "Glowstone");
        DE_NAMES.put("GLOWSTONE_DUST", "Glowstonestaub");
        DE_NAMES.put("SHROOMLIGHT", "Pilzlicht");
        DE_NAMES.put("NETHER_WART", "Netherwarze");
        DE_NAMES.put("CRIMSON_FUNGUS", "Karmesinpilz");
        DE_NAMES.put("WARPED_FUNGUS", "Wirrpilz");
        DE_NAMES.put("WEEPING_VINES", "Trauerranken");
        DE_NAMES.put("TWISTING_VINES", "Zwirbelranken");
        DE_NAMES.put("END_STONE", "Endstein");
        DE_NAMES.put("CHORUS_FRUIT", "Chorusfrucht");
        DE_NAMES.put("CHORUS_FLOWER", "Chorusblüte");
        DE_NAMES.put("DRAGON_BREATH", "Drachenatem");

        // ---- Korallen, Sculk, Blumen & Deko ----
        DE_NAMES.put("TUBE_CORAL_BLOCK", "Orgelkorallenblock");
        DE_NAMES.put("BRAIN_CORAL_BLOCK", "Hirnkorallenblock");
        DE_NAMES.put("BUBBLE_CORAL_BLOCK", "Blasenkorallenblock");
        DE_NAMES.put("FIRE_CORAL_BLOCK", "Feuerkorallenblock");
        DE_NAMES.put("HORN_CORAL_BLOCK", "Geweihkorallenblock");
        DE_NAMES.put("SEAGRASS", "Seegras");
        DE_NAMES.put("SPORE_BLOSSOM", "Sporenblüte");
        DE_NAMES.put("HANGING_ROOTS", "Hängende Wurzeln");
        DE_NAMES.put("BIG_DRIPLEAF", "Großes Tropfblatt");
        DE_NAMES.put("SMALL_DRIPLEAF", "Kleines Tropfblatt");
        DE_NAMES.put("SCULK", "Sculk");
        DE_NAMES.put("SCULK_VEIN", "Sculk-Ader");
        DE_NAMES.put("SCULK_CATALYST", "Sculk-Katalysator");
        DE_NAMES.put("SCULK_SENSOR", "Sculk-Sensor");
        DE_NAMES.put("OCHRE_FROGLIGHT", "Ockerfarbenes Froschlicht");
        DE_NAMES.put("VERDANT_FROGLIGHT", "Grünes Froschlicht");
        DE_NAMES.put("PEARLESCENT_FROGLIGHT", "Perlmuttfarbenes Froschlicht");
        DE_NAMES.put("COBWEB", "Spinnennetz");
        DE_NAMES.put("PITCHER_POD", "Kannenpflanzenkapsel");
        DE_NAMES.put("TORCHFLOWER_SEEDS", "Fackelliliensamen");
        DE_NAMES.put("DANDELION", "Löwenzahn");
        DE_NAMES.put("POPPY", "Mohn");
        DE_NAMES.put("BLUE_ORCHID", "Blaue Orchidee");
        DE_NAMES.put("CORNFLOWER", "Kornblume");
        DE_NAMES.put("WITHER_ROSE", "Wither-Rose");
        DE_NAMES.put("LILAC", "Flieder");
        DE_NAMES.put("ROSE_BUSH", "Rosenstrauch");
        DE_NAMES.put("SUNFLOWER", "Sonnenblume");

        // ---- Raritaeten & Endgame ----
        DE_NAMES.put("NETHER_STAR", "Netherstern");
        DE_NAMES.put("ELYTRA", "Elytren");
        DE_NAMES.put("HEAVY_CORE", "Schwerer Kern");
        DE_NAMES.put("HEART_OF_THE_SEA", "Herz des Meeres");
        DE_NAMES.put("EXPERIENCE_BOTTLE", "Erfahrungsfläschchen");
        DE_NAMES.put("NAME_TAG", "Namensschild");
        DE_NAMES.put("SADDLE", "Sattel");
        DE_NAMES.put("NETHERITE_UPGRADE_SMITHING_TEMPLATE", "Schmiedevorlage (Netheritaufwertung)");
        DE_NAMES.put("SILENCE_ARMOR_TRIM_SMITHING_TEMPLATE", "Schmiedevorlage (Stille)");
        DE_NAMES.put("WARD_ARMOR_TRIM_SMITHING_TEMPLATE", "Schmiedevorlage (Wächter)");
        DE_NAMES.put("SPIRE_ARMOR_TRIM_SMITHING_TEMPLATE", "Schmiedevorlage (Turm)");
        DE_NAMES.put("SNIFFER_EGG", "Schnüffler-Ei");
        DE_NAMES.put("TRIAL_KEY", "Prüfungsschlüssel");
        DE_NAMES.put("OMINOUS_TRIAL_KEY", "Unheilvoller Prüfungsschlüssel");
        DE_NAMES.put("OMINOUS_BOTTLE", "Unheilvolle Flasche");
        DE_NAMES.put("DISC_FRAGMENT_5", "Schallplattenbruchstück");
        DE_NAMES.put("DRAGON_HEAD", "Drachenkopf");
        DE_NAMES.put("DRAGON_EGG", "Drachenei");
    }

    private static final Map<String, String> COLOR_PREFIXES_DE = Map.ofEntries(
            Map.entry("WHITE", "Weiß"),
            Map.entry("ORANGE", "Orange"),
            Map.entry("MAGENTA", "Magenta"),
            Map.entry("LIGHT_BLUE", "Hellblau"),
            Map.entry("YELLOW", "Gelb"),
            Map.entry("LIME", "Hellgrün"),
            Map.entry("PINK", "Rosa"),
            Map.entry("GRAY", "Grau"),
            Map.entry("LIGHT_GRAY", "Hellgrau"),
            Map.entry("CYAN", "Türkis"),
            Map.entry("PURPLE", "Violett"),
            Map.entry("BLUE", "Blau"),
            Map.entry("BROWN", "Braun"),
            Map.entry("GREEN", "Grün"),
            Map.entry("RED", "Rot"),
            Map.entry("BLACK", "Schwarz")
    );

    private static final Map<String, String> WOOD_PREFIXES_DE = Map.ofEntries(
            Map.entry("OAK", "Eichen"),
            Map.entry("SPRUCE", "Fichten"),
            Map.entry("BIRCH", "Birken"),
            Map.entry("JUNGLE", "Tropen"),
            Map.entry("ACACIA", "Akazien"),
            Map.entry("DARK_OAK", "Schwarzeichen"),
            Map.entry("MANGROVE", "Mangroven"),
            Map.entry("CHERRY", "Kirsch"),
            Map.entry("PALE_OAK", "Blasseichen"),
            Map.entry("BAMBOO", "Bambus"),
            Map.entry("CRIMSON", "Karmesin"),
            Map.entry("WARPED", "Wirr")
    );

    private GermanMaterialNames() {
    }

    public static String normalizeLanguage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "de";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.equals("en") || lower.startsWith("en_") || lower.startsWith("en-")
                || lower.equals("english") || lower.equals("englisch")) {
            return "en";
        }
        return "de";
    }

    public static String translate(Material material, String language) {
        if (material == null) {
            return "";
        }
        String lang = normalizeLanguage(language);
        if ("en".equals(lang)) {
            return formatEnglish(material);
        }
        return toGerman(material.name());
    }

    public static String toGerman(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return "";
        }
        String upper = materialName.trim().toUpperCase(Locale.ROOT);
        String direct = DE_NAMES.get(upper);
        if (direct != null) {
            return direct;
        }
        // Zusammengesetzte Muster fuer Farb- und Holzbloecke
        for (Map.Entry<String, String> color : COLOR_PREFIXES_DE.entrySet()) {
            String prefix = color.getKey() + "_";
            if (upper.startsWith(prefix)) {
                String rest = upper.substring(prefix.length());
                String baseDe = switch (rest) {
                    case "WOOL" -> "Wolle";
                    case "CONCRETE" -> "Beton";
                    case "CONCRETE_POWDER" -> "Trockenbeton";
                    case "TERRACOTTA" -> "Keramik";
                    case "GLAZED_TERRACOTTA" -> "Glasierte Keramik";
                    case "STAINED_GLASS" -> "Gefärbtes Glas";
                    case "STAINED_GLASS_PANE" -> "Gefärbte Glasscheibe";
                    case "CARPET" -> "Teppich";
                    case "BED" -> "Bett";
                    case "BANNER" -> "Banner";
                    case "CANDLE" -> "Kerze";
                    case "DYE" -> "Farbstoff";
                    case "SHULKER_BOX" -> "Shulkerkiste";
                    default -> null;
                };
                if (baseDe != null) {
                    return color.getValue() + " (" + baseDe + ")";
                }
            }
        }
        if (upper.startsWith("STRIPPED_")) {
            String rest = upper.substring("STRIPPED_".length());
            String base = DE_NAMES.get(rest);
            if (base != null) {
                return "Entrindeter " + base;
            }
        }
        for (Map.Entry<String, String> wood : WOOD_PREFIXES_DE.entrySet()) {
            String prefix = wood.getKey() + "_";
            if (upper.startsWith(prefix)) {
                String rest = upper.substring(prefix.length());
                String suffixDe = switch (rest) {
                    case "PLANKS" -> "holzbretter";
                    case "WOOD" -> "holz";
                    case "LEAVES" -> "laub";
                    case "SLAB" -> "holzstufe";
                    case "STAIRS" -> "holztreppe";
                    case "FENCE" -> "holzzaun";
                    case "FENCE_GATE" -> "holzzauntor";
                    case "DOOR" -> "holztür";
                    case "TRAPDOOR" -> "holzfalltür";
                    case "BUTTON" -> "holzknopf";
                    case "PRESSURE_PLATE" -> "holzdruckplatte";
                    case "SIGN" -> "holzschild";
                    case "HANGING_SIGN" -> "hängeschild";
                    case "BOAT" -> "holzboot";
                    case "CHEST_BOAT" -> "holztruhenboot";
                    default -> null;
                };
                if (suffixDe != null) {
                    return wood.getValue() + suffixDe;
                }
            }
        }
        return formatEnglishName(upper);
    }

    public static boolean hasExplicitGermanName(String materialName) {
        return materialName != null && DE_NAMES.containsKey(materialName.trim().toUpperCase(Locale.ROOT));
    }

    public static String formatEnglish(Material material) {
        return material == null ? "" : formatEnglishName(material.name());
    }

    public static String formatEnglishName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "";
        }
        String[] parts = rawName.toLowerCase(Locale.ROOT).split("_");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].isEmpty()) continue;
            if (i > 0) sb.append(' ');
            sb.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));
        }
        return sb.toString();
    }
}
