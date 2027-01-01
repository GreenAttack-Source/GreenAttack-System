# GreenAttack-System

**GreenAttack-System** ist ein modulares All-in-One-Minecraft-Server-Plugin **ausschließlich für PaperMC** (Minecraft: Java Edition). Es bündelt **45 einzeln schaltbare Feature-Module** in einer einzigen JAR-Datei — darunter das **eingebaute ItemsAdder-System (`/ia` / `/citems`: Custom Items, Custom Blöcke, 3D-Möbel mit Sitzfunktion, Custom Emojis/Icons & automatischer Resource-Pack-Builder inkl. SHA-1 & HTTP-Self-Host)**, das **Kopfgeld-System (`/bounty`, `/bountyadmin`) mit PvP-Zwang & `%pvp%`-Placeholder-Integration**, **Spieler-Profile & Admin-Kontrollzentrum (`/profil`, `/profiladmin`)**, **Cookie Clicker inkl. 6 Upgrade-Typen & Prestige am Honigblock**, Chunk-Claims, persönliches `/pvp`, das 1v1-`/duel`-Arena-System (mit Spectator-Modus & DB-Kits), **Endlos-Parkour mit Podium-Rangliste & NPC-Platzhaltern (`/parkour`, `/parkour top`)**, **Kristall-Shop (`/kristallshop`)**, **Täglichen Belohnungen (`/daily`), Täglichen & Wöchentlichen Quests (`/quests`), Sicherem Spieler-Handel (`/trade`) & Benutzerdefinierten Server-Links (`/links`)**, **Spawner Break (Behutsamkeit)**, **Konto-Bank-System & Clan-Konto (`/konto`, `/clan konto`)**, **Geld-Meta für `/markt` & `/sell` (inkl. Discord-Embed)**, **Discord-Account-Sync (`LuckPerms → Discord` via Web-API)** und Clans über Economy, den 8-Kategorien-SMP-Markt, Auktionshaus & Orders (`/ah`, `/order`), Kristalle & Rangmarkt bis hin zu serverübergreifenden Teleports, Homes, Spielzeit, Belohnungscodes, MySQL Player Bridge und umfangreichen Team-Werkzeugen.

- **Kompatibilität**: **ausschließlich PaperMC** (Minecraft: Java Edition) – alle Versionen von **1.21.11 bis 26.3** inklusive aller Zwischenversionen (**Java 21+**, **ohne NMS**)
- **Optionale Integrationen (`softdepend`)**: **LuckPerms**, **Vault**, **PlaceholderAPI**, **TAB**, **Essentials / EssentialsSpawn**, **NBTAPI**, **WorldGuard**
- **Datenbanktreiber**: `mysql-connector-j` & `mariadb-java-client` werden über Paper-`libraries` automatisch geladen
- **Downloads**: Die fertige `.jar`-Datei liegt in den [GitHub-Releases](https://github.com/GreenAttack-Source/GreenAttack-System/releases)
- **Interaktives Help-GUI & Kurz-Befehle**: `/ga help` (`/greenattack help`) öffnet ein modernes 6-Reihen-Hilfemenü mit Kategorien, Suche und direktem Klick-Ausführen/Vorschlagen — zeigt ausschließlich aktivierte Befehle an, die der Spieler wirklich besitzt (inkl. strenger LuckPerms-`true`/`false`-Auswertung). Zusätzlich sind alle Befehle auch über `/ga` sowie den Kurz-Namespace `/ga-system:<befehl>` (neben `/greenattack-system:<befehl>`) erreichbar.
- **Integrierter OP-Update-Checker**: Fest im Plugin-Kern verankert — prüft asynchron über GitHub Releases auf neuere stabile Versionen und benachrichtigt ausschließlich Operatoren (OPs) beim Betreten dieses Servers einmalig mit klickbarem Direkt-Download & GitHub-Release-Link

---

## Inhaltsverzeichnis

1. [Installation & Grundkonfiguration (`config.yml`)](#installation--grundkonfiguration-configyml)
2. [Alle 45 Feature-Module im Überblick](#alle-45-feature-module-im-überblick)
   - [Chunk-Claims & Gebietsschutz](#1-chunk-claims--gebietsschutz-featureschunks)
   - [Persönliches `/pvp`-System & `%pvp%` für TAB](#2-persönliches-pvp-system--pvp-für-tab-featurespvp)
   - [1v1-Duel-System & flache Duel-Arena-Welt](#3-1v1-duel-system--flache-duel-arena-welt-featuresduel)
   - [Geld-Meta für `/markt` & `/sell` (inkl. Discord-Embed)](#4-geld-meta-für-markt--sell-featuresgeldmeta)
   - [Clan-System, Clan-Untergruppen & Clan-Settings-GUI](#5-clan-system-clan-untergruppen--clan-settings-gui-featuresclans)
   - [Economy, 8-Kategorien-SMP-Markt, Verkaufsmenü, Auktionshaus & Orders, Kristalle & Ränge](#6-economy-8-kategorien-smp-markt-verkaufsmenü-aktionshaus--orders-kristalle--ränge)
   - [Teleport, Homes, Spawn & Random-Teleport (RTP)](#7-teleport-homes-spawn--random-teleport-rtp)
   - [Spieler- & Komfort-Funktionen](#8-spieler--komfort-funktionen)
   - [Administration, Moderation, Performance & eigene Befehle](#9-administration-moderation-performance--eigene-befehle)
   - [MySQL Player Bridge & Datenbank-Ausfallsicherheit (`ResilientJdbc`)](#10-mysql-player-bridge--datenbank-ausfallsicherheit-resilientjdbc)
   - [Discord-Account-Sync (`LuckPerms → Discord`)](#11-discord-account-sync-luckperms--discord-featuresdiscordsync)
3. [Vollständige Befehls- & Berechtigungsübersicht](#vollständige-befehls--berechtigungsübersicht)
4. [Platzhalter (TAB & PlaceholderAPI)](#platzhalter-tab--placeholderapi)
5. [Lizenz & Nutzungsrechte](#lizenz--nutzungsrechte)

---

## Installation & Grundkonfiguration (`config.yml`)

1. Lade die aktuelle `GreenAttack-System-<Version>.jar` aus den [GitHub-Releases](https://github.com/GreenAttack-Source/GreenAttack-System/releases) herunter und lege sie in den `plugins/`-Ordner deines Paper-Servers (Java 21+ erforderlich).
2. Starte den Server einmal neu. Das Plugin erzeugt automatisch `plugins/GreenAttack-System/config.yml` sowie für jedes der 36 Module einen eigenen Unterordner unter `plugins/GreenAttack-System/features/<feature>/config.yml`.
3. Jedes Feature lässt sich in seiner eigenen `config.yml` über `enabled: true` / `enabled: false` einzeln ein- oder ausschalten. Deaktivierte Features schalten automatisch auch ihre Befehle und Berechtigungen ab.
4. Änderungen an der Haupt- oder Feature-Konfiguration können im laufenden Betrieb über **`/ga reload`** (`/greenattack reload`) neu geladen werden. Das interaktive Befehls-Hilfemenü öffnest du jederzeit mit **`/ga help`** (`/greenattack help`).

### Zentrale Einstellungen in `plugins/GreenAttack-System/config.yml`

| Bereich | Schlüssel | Beschreibung |
| --- | --- | --- |
| **Globaler Prefix** | `messages.prefix` | Zentraler Prefix (`{plugin_prefix}`, Standard: `&2GreenAttack-System &8» &7`) für das gesamte Plugin und alle Feature-Module (unterstützt `&`-Farbcodes). |
| **Economy** | `economy.*` | Aktiviert die integrierte GreenAttack-Economy (`features/economy/balances.yml`), registriert sie automatisch bei **Vault** und regelt Startguthaben, Min-/Max-Grenzen, Währungssymbol, Nachkommastellen sowie den optionalen Import aus Essentials-Userdata. |
| **PlaceholderAPI** | `placeholderapi.enabled` | Steuert die Registrierung der Economy-, Kristall- und Clan-Platzhalter in PlaceholderAPI. |
| **Chat-Filter** | `chat.suppress-join-leave-messages`, `chat.suppress-death-messages`, `chat.advancement-announcements` | Unterdrückt auf Wunsch Standard-Join-/Leave-Meldungen, Vanilla-SMP-Todesmeldungen sowie Fortschritts-Chatmeldungen. |
| **Voller-Server-Bypass** | `permission.node`, `limits.*` | Erlaubt Spielern mit `system.playerlimitbreak` das Betreten eines vollen Servers, solange CPU-, JVM-RAM- und System-RAM-Auslastung unter den konfigurierten Grenzwerten liegen (`system.playerlimitbreak.admin` umgeht auch die Auslastungsgrenzen). |
| **Spielerlimit (Slots)** | `slots.max-players` | Überschreibt das Spielerlimit dieses Paper-Backends (`-1` = Wert aus `server.properties`), live änderbar via `/slots <Anzahl>` oder `/greenattack slots <Anzahl>`. |
| **End-Zugang** | `end: true\|false` | Sperrt bei `false` den Zugang zum End für alle Spieler ohne OP-Rechte. |
| **Permission-Debug** | `debug.log-permission-denials` | Protokolliert bei `true` fehlende `system.*`-Berechtigungen inkl. passendem `/lp`-Prüfbefehl in der Konsole. |

---

## Alle 45 Feature-Module im Überblick

### 1. Chunk-Claims & Gebietsschutz (`features/chunks/`)
- **Spieler- & Clan-Claims sauber getrennt**: Einzelspieler-Chunks liegen in `features/chunks/chunks.yml`, Clan-Chunks und Clan-Chunk-Settings getrennt in `features/clans/chunks.yml`. Werden Einträge entfernt oder Clans aufgelöst, bereinigt das Plugin betroffene Chunks automatisch in **Overworld, Nether und End**.
- **Zusammenhängende Gebiete (`1..N`)**: Direkt angrenzende Chunks desselben Besitzers bzw. Clans bilden automatisch ein zusammenhängendes Gebiet. Titel, eigener Teleport-Punkt (`/chunk tp set` / `/clan chunk tp set`), Bans (`/chunk ban` / `/chunk entban`) und die Explosions-Einstellung (`explosion`) gelten für das gesamte Gebiet und vererben sich beim angrenzenden Nachclaimen.
- **Gebietsschutz & Komfort**: Schützt Blöcke, Container, Ackerboden (Farmland gegen Zertrampeln) sowie **Tiere, Villager, benannte Mobs (Nametags) & Deko-Entities** (Rüstungsständer, Item-Frames etc.) — unbenannte feindliche Monster (Zombies, Skelette, Creeper usw.) dürfen auch ohne Trust bekämpft werden. Zeigt Gebiets-Titel & Action Bar beim Betreten sowie zuverlässig nach **Teleport**, **Join/Spawn**, **Respawn** und **Weltwechsel**.
- **Preise & Limits**: Über `cost.claim` (`free` oder Betrag, z. B. `250`) pro Chunk konfigurierbar; individuelle Limits per LuckPerms (`claim.claims.N` oder `claim.claims.unlimited`).
- **Admin-Steuerung (`/chunkadmin`)**: Eigener Admin-Befehl für `unclaim`, `settings` (`title`, `explosion`), `tp <Spieler> <Nr>`, `ban` und `entban` (bewusst ohne `/chunkadmin claim` und ohne `/chunk admin`).

### 2. Persönliches `/pvp`-System & `%pvp%` für TAB (`features/pvp/`)
- **Umschalten mit `/pvp`**: Spieler schalten ihr persönliches PvP mit `/pvp` (oder `/pvp an` / `/pvp aus`) um; Admins können mit `/pvp <Spieler> [an|aus]` eingreifen. Ein konfigurierbarer Kampf-Cooldown (`combat-cooldown-seconds`) verhindert das Ausschalten mitten im Kampf.
- **Konfigurierbares Verhalten in `features/pvp/config.yml`**:
  ```yaml
  enabled: true
  default-pvp: false
  combat-cooldown-seconds: 10

  PVP:
    An:
      Text: "&a&lPVP an"
      Keep-Inventory: false
    Aus:
      Text: "&c&lPVP aus"
      Keep-Inventory: true
    Duel:
      Text: "&e&lIm Duel"
  ```
- **Schutz & stilles Keep-Inventory**: Ist PvP aus (`PVP.Aus`), sind Nahkampf, Projektile, schädliche Tränke und Angel-PvP blockiert und **ausschließlich für diesen Spieler bleibt Keep-Inventory im Hintergrund aktiv** (ohne Zusatzmeldung im Chat). Bei `PVP.An` gelten die normalen Weltregeln.
- **TAB-Placeholder `%pvp%`**: Registriert bei installiertem **TAB-Plugin** ausschließlich **`%pvp%`** direkt nativ in TAB (inkl. automatischer Neu-Registrierung bei `/tab reload` und automatischer Anzeige von `PVP.Duel.Text` während eines aktiven Duels).

### 3. 1v1-Duel-System & flache Duel-Arena-Welt (`features/duel/`)
- **Herausforderung per GUI (`/duel <Spieler>`)**: Öffnet ein Auswahlmenü mit **Standard-PvP (mit Untermenü: Keep-Inventory JA oder NEIN)** und **Kit-Modus** — die Einladung enthält klickbare **`[Annehmen]`** / **`[Ablehnen]`**-Buttons (`/duel accept`, `/duel deny`, Aufgeben via `/duel leave`). In beiden Modi lassen sich **Shulker-Kisten in der Arena platzieren & öffnen**; nach dem Kampf wird die gesamte Arena inkl. platzierter Shulker-Kisten automatisch sauber geleert.
  - **Standard-Modus – Keep-Inventory: JA**: Beide kämpfen mit ihren eigenen Items, erhalten nach dem Kampf aber ihr ursprüngliches Inventar vollständig zurück (wie im Kit-Modus).
  - **Standard-Modus – Keep-Inventory: NEIN**: Beide kämpfen mit ihren eigenen Items; der Verlierer verliert seine Items, der Gewinner hat standardmäßig 5 Sekunden zum Einsammeln, danach wird die Arena geleert.
  - **Kit-Modus (Server-Kits in `kits.yml` oder MySQL/MariaDB)**: Admins speichern beliebig viele benannte Kits (Inventar inkl. Rüstung & Off-Hand) per **`/dueladmin setkit <Kitname>`** (`system.duel.admin.setkit`) und löschen sie per **`/dueladmin delkit <Kitname>`** (`system.duel.admin.delkit`). Mit **`/dueladmin import [replace]`** und **`/dueladmin export`** (bzw. `/dueladmin migrate <yml-to-db|db-to-yml>`) lassen sich Kits jederzeit zwischen `features/duel/kits.yml` und MySQL/MariaDB übertragen. Vor dem Duel wird das Inventar absturzsicher gesichert (`features/duel/backups/`) und nach dem Duel vollständig wiederhergestellt.
- **Duel-Spectator-Modus (`/duel watch` & `/duel unwatch`)**: Spieler mit `system.duel.watch` können laufenden Duellen per `/duel watch <Spieler1-vs-Spieler2>` direkt im Arena-Zentrum im Spectator-Modus zuschauen und mit `/duel unwatch` sicher zurückkehren.
- **Dedizierte flache Duel-Welt (`duel_arena`) & saubere Ergebnis-Meldung**: Automatisch erzeugte flache Welt ohne Strukturen, **ohne Kreaturen**, **immer Tag** und **ohne Regen**. Nach dem Duel wird ein eigenes Ergebnis (`<Sieger> hat das Duell gewonnen • <Verlierer> hat das Duell verloren.`) ohne Waffennamen und ohne Vanilla-Todesmeldung angezeigt.

### 4. Geld-Meta für `/markt` & `/sell` (`features/geldmeta/`)
- **Zeitlich begrenzter Verkaufs-Bonus & konfigurierbarer Cooldown**: Ein zufällig oder gezielt gewähltes Item bzw. ein Block bringt für eine konfigurierbare Zeit (z. B. 60 Minuten) einen einstellbaren Multiplikator (z. B. `1.5x`–`2.5x`) in **`/markt`** und **`/sell`** — anschließend lässt sich über `rotation.cooldown-minutes` eine optionale Pause bis zur nächsten Geld-Meta festlegen (inkl. Restzeit-Anzeige im `/markt`-Hub, `/geldmeta`, End-Broadcast & Discord-Countdown).
- **Flexible Pools, Neustart-Persistenz & Sofort-Multi-Server-Sync**: Unterstützt automatische Rotation aus allen `/markt`-Items (`pool-mode: "market"`, mit `blacklist`) oder einer eigenen Liste (`pool-mode: "custom"` mit individuellem Multiplikator, Gewicht & Anzeigename), `avoid-repeat-last` sowie lokale Speicherung (`state.yml`) oder optionalen **MySQL-/MariaDB-Sync (`database.enabled: true`)** — synchronisiert ausschließlich die aktive Geld-Meta zwischen allen Servern (alle übrigen Config-Optionen bleiben pro Server lokal) inkl. **Proxy-Sofort-Sync (`BungeeCord` Forward) + 1s-DB-Fallback**, autoritativer DB-Uhr, **Live-GUI-Refresh** offener `/markt`- & `/sell`-Menüs sowie **Einzel-Webhook-Schutz** (blockiert doppelte aktive Webhooks auf mehreren Servern automatisch).
- **Exploit-/Arbitrage-Schutz**: Konfigurierbar über `bonus.arbitrage-protection` (`block-buy` sperrt Kaufen des aktiven Meta-Items im Markt, `scale-buy` erhöht Kaufpreis proportional mit, `cap-below-buy` deckelt knapp unter dem Kaufpreis).
- **Client-Sprache, GUI-Highlight & Discord-Embed (`de`/`en`)**: Zeigt Item- und Blocknamen ingame automatisch in der jeweiligen Minecraft-Clientsprache jedes Spielers an, hebt das aktive Meta-Item in `/markt` (Glint + Infobox im Hauptmenü mit Schnellklick zur Kategorie) und `/sell` (Live-Bonus-Badge) hervor und postet bzw. aktualisiert optional automatisch ein **Discord-Webhook-Embed** (`mode: "post"` oder `"edit-single"`, umschaltbare Sprache `discord.language: "de"` / `"en"` für Item-/Blocknamen & Embed-Felder, inkl. `<t:UNIX:R>`-Countdown und optionalem Rollen-Ping).

### 5. Clan-System, Clan-Untergruppen & Clan-Settings-GUI (`features/clans/`)
- **Vollständige Clan-Verwaltung (`/clan`), Clan-Upgrades (`/clan upgrades`) & Top-Clans-Podium-GUI (`/clan top`)**: Übersichtliches Menü für Mitglieder, eigene Rollen & Rechte (inkl. `subgroups` = *Untergruppen verwalten*), Einladungen, Name/Tag, Clan-Chat (`@clan <Nachricht>` direkt im normalen Chat), Clan-Homes, Clan-Chunks, Clan-Konto, Clan-Tresor, **unendliche Clan-Upgrades** (`Start: 0 Upgrades`, Upgrade #1 ab `250.000 $`, jede weitere Stufe `×2`, kaufbar mit eigenem Geld oder Clan-Konto inkl. YAML- & MySQL-Sync) sowie ein **6-Reihen-Top-Clans-GUI** (`/clan top [upgrades|konto|mitglieder|chunks]`, `system.clan.use`) mit Top-5-Podium, echten Owner-Köpfen, Live-Sortierung (Upgrades, Clan-Konto, Mitglieder, Clan-Chunks), Abstand zum nächsten Platz, Paginierung, 1-Klick-Profil-Inspektor und Direkt-Beitritt für offene Clans.
- **Clan-Untergruppen (`features/clans/subgroups.yml`, `/clan subgroups` & `/clan untergruppe`)**:
  - **1-Untergruppen-Regel & `@clan`-Chat**: Jeder Spieler kann innerhalb seines Clans nur in **einer** Untergruppe gleichzeitig sein. Im `@clan`-Chat werden Clan-Rolle, Untergruppen-Name und Untergruppen-Rolle automatisch angezeigt (`[Clan] <Clan-Rolle> [<Untergruppe>] <Untergruppen-Rolle> <Spieler>: <Nachricht>`).
  - **Hauptschalter & eigene Config**: Über `subgroups.enabled` in `features/clans/config.yml` an-/ausschaltbar; detaillierte Limits, Standard-Rechte, Standard-Einstellungen und Texte in `features/clans/subgroups.yml` (bestehende Dateien werden niemals automatisch gelöscht).
  - **Eigene Rollen, Rechte & Hierarchie**: Systemrollen (`Besitzer`, `Mitglied`) plus eigene gewichtete Untergruppen-Rollen mit 8 granularen Rechten (`members_view`, `members_manage`, `roles_view`, `roles_edit`, `role_assign`, `chunks`, `rename`, `settings`) sowie optionalem `strict-main-clan-permission-cap`.
  - **Eigene Untergruppen-Chunks & einheitliche Anzeige**: Separates Chunk-Limit pro Untergruppe (`max-chunks-per-subgroup`), Bauschutz für Untergruppen-Besitzer, Untergruppen-Mitglieder, `subgroups`-Rolle & Clan-Owner sowie einheitliche Darstellung für Spieler-, Clan- und Untergruppen-Chunks (`Chunk [TAG] » <Untergruppe>` in der Actionbar, kompaktes `/chunk info` mit Clan-Tag, Untergruppe, `★ Besitzer` & Untergruppen-Mitgliedern).
  - **Untergruppen-Einstellungen**: `PvP Member` richtet sich nach der Haupt-Clan-Einstellung (Haupt-Clan AUS sperrt die Untergruppe), während `Explosionen` komplett eigenständig nur für die Chunks der Untergruppe gilt.
  - **Vollständige Chat-Befehle & Tab-Complete**: Direkt ab `/clan subgroups ` und `/clan untergruppe ` mit `menu`, `list`, `info`, `create`, `delete`, `rename`, `setowner`, `members`, `add`, `remove`, `setrole`, `roles`, `role` (`list|create|delete|info|weight|perm|assign`), `settings` und `chunk` (`claim|unclaim|clear|info`). Da jeder Spieler nur in einer Untergruppe sein kann, wird der Untergruppen-Name bei Mitgliedern automatisch übersprungen (z. B. direkt `/clan untergruppe chunk claim` oder `/clan untergruppe settings pvp on`).
  - **Automatischer MySQL-/MariaDB-Sync**: Nutzt bei aktivierter Clan-Datenbank automatisch `<prefix>clan_subgroups` inkl. verlustfreier Auto-Migration (`INSERT IGNORE`) bestehender lokaler Einträge und Live-Aktualisierung im GUI.
- **Clan-Settings-GUI (`/clan` → `Settings` oder `/clanadmin settings <Clan>`)**:
  - Zwei schaltbare Einstellungen mit Beschreibungs-Buch (`BOOK`) oben und Farbstoff darunter (`Grau` = `AUS / Geschützt` / `Lime` = `AN / Erlaubt`): **`PvP Member`** und **`Explosion`**.
  - **`PvP Member`** steuert global (ohne OP-Bypass), ob Mitglieder desselben Clans sich gegenseitig verletzen dürfen (nur wenn beide `/pvp` an haben).
  - **`Explosion`** steuert, ob TNT-, Creeper- und sonstige Explosionen in den Clan-Chunks erlaubt oder blockiert sind.
- **Tag-Farben & Farbverläufe**: Unterstützt Standardfarben, Hex-Farben (`#RRGGBB`) und mehrstufige Verläufe (`#ff0000:#ff8800:#ffff00`) — wahlweise kostenlos, für Kristalle oder für Economy-Geld.
- **Clan-Tresor (`/clan tresor [Seite]`)**: Mehrseitiges gemeinsames Clan-Lager mit MySQL-Lease-Schutz gegen Duplizierung bei mehreren Servern.
- **Lokal oder MySQL/MariaDB**: Speichert standardmäßig lokal in `features/clans/clans.yml` oder bei aktivierter Datenbank serverübergreifend über das gesamte Netzwerk (inkl. **Clan-Konto** in `<prefix>clan_konto` mit automatischer Migration & Live-Sync).

### 6. Economy, 8-Kategorien-SMP-Markt, Verkaufsmenü, Auktionshaus & Orders, Kristalle & Ränge
- **Konto-Bank-System & `/bankadmin`**: `/konto` (`/bank`, `/konten`) für persönliche Bankkonten (#1–#4) & Clan-Konto; **`/bankadmin`** (`/kontoadmin`, `system.konto.admin`) zur vollständigen Administration aller Spieler-Konten (`info`, `gui`, `set`, `give`, `take`, `reset`, `unlock`, `lock`, `rename`, `icon`, `members`, `addmember`, `removemember`, `history`, `clearhistory`) sowie bei aktivem Clan-System auch direkt aller Clan-Konten (`/bankadmin <ClanName> <info|set|give|take|reset|history|clearhistory>`) inkl. `reload`, `sync` und Tab-Complete.
- **GreenAttack-Economy (`features/economy/`)**:
  - Unterstützt Kurzschreibweisen wie `1k`, `2.5m` und `3b` in `/pay` und `/eco`, Zahlungsprotokolle via `/payinfo` sowie vollständige **Vault**-Integration.
  - **Verlustfreie Speicherung**: Atomares Schreiben mit `fsync`, rollierendem Backup (`balances.yml.bak`), automatischer Wiederherstellung bei beschädigter/leerer Datei und Shutdown-Flush beim `/stop`. Guthaben werden niemals still zurückgesetzt (nur explizit über `/eco reset`).
  - **Netzwerkweiter `/baltop`-Abgleich**: Bei aktivierter `MySqlPlayerBridge` synchronisiert `/baltop` (sowie Vault & PlaceholderAPI) alle Kontostände direkt in beide Richtungen mit MySQL (`<tableBase>_money` + `mpb_player_index`) und den lokal eingeloggten Spielern.
- **Verkaufsmenü (`features/sell/`)**: `/sell` öffnet eine Verkaufs-GUI mit direkter Live-Preissynchronisation und Lagerbestands-Update zum dynamischen `/markt` (inkl. Fallback auf konfigurierbare Item-Preise). Item- und Blocknamen erscheinen automatisch in der Minecraft-Clientsprache jedes Spielers; unverkäufliche Items, geschützte Materialien sowie gefüllte Shulkerkisten/Bundles werden beim Hineinlegen (Klick, Shift-Klick, Hotbar `1–9`, Off-Hand `F` und Drag) automatisch blockiert.
- **Dynamischer 8-Kategorien-SMP-Markt (`features/market/`)**: `/market` (`/markt`) bietet eine zweistufige Adventure-PvP-SMP-GUI mit 8 reinen Rohstoff-Kategorien im 4×7-Raster, automatischer Anzeige aller Item-/Blocknamen in der Clientsprache jedes Spielers, Volltextsuche per Amboss, arbitragesicherer Angebot-/Nachfrage-Preisberechnung sowie `/markt reload` und `/markt reset [Kategorie]`.
- **Auktionshaus & Orders (`features/aktionshaus/`)**:
  - **`/ah` (`/aktionshaus`, `/auktionshaus`)**: 6-Reihen-GUI mit Sortierung, Kategorien, Suche (`/ah search`), Direktverkauf aus der Hand (`/ah sell <Preis>`), Kaufbestätigung, *Meine Angebote* (`/ah mine`) und *Abholfach* (`/ah claim` inkl. „Alles nehmen“ & 2-Klick-Auswurf mit 60s-Owner-Schutz).
  - **`/order` (`/orders`, `/bestellung`)**: Kaufgesuche mit Geld-Reservierung (`/order create <Item|hand> <Menge> <Stückpreis>`), direkter Lieferung aus Inventar **und Shulkerkisten**, *Meine Orders* (`/order mine`) und Admin-Moderation per Shift-Rechtsklick.
- **Kristall-Währung (`features/kristall/`)**: Zweite Währung für besondere Shops/Ränge, verwaltbar über `/kristall` (Aliase: `/ka`, `/kristalle`) mit `give|set|take|reset` (inkl. Offline-Spieler-Tab-Completion).
- **Kristall-Shop (`features/kristallshop/`)**: Langfristige Kristall-Senke über das 6-Reihen-3-Tab-GUI **`/kristallshop`** (`/kshop`, `/cshop`) mit automatischem **MySqlPlayerBridge (MPB)-Sync** (`sync.kristallshop`) sowie optionalem eigenem MySQL-/MariaDB-Sync (`ResilientJdbc`):
  - **Tab 1 – Komfort-Upgrades (mit steigendem Preis):** dauerhaft `+1 Extra-Chunk-Claim` (addiert direkt auf `/chunk`), `+1 Extra-Home-Slot` (addiert direkt auf `/sethome`), `+1 Extra-Auktionshaus-Slot` (addiert direkt auf `/ah`) sowie `+1 Extra-Clan-Tresor-Seite` (für den gesamten Clan bis 10 Seiten). Besitzt ein Spieler per Rang/Permission bereits ein unendliches Limit (`claim.claims.unlimited`, `system.home.unlimited`, `system.aktionshaus.listings.unlimited`), wird das jeweilige Upgrade-Icon im GUI automatisch ausgeblendet und die übrigen Upgrades sauber zentriert.
  - **Tab 2 – Server-Booster & Random-Keyall-Upgrades:** **Globaler XP-Booster** (`PlayerExpChangeEvent`), **Globaler Sell-Booster** (direkt aktiv in `/sell` & `/markt` inkl. Arbitrage-Schutz & Live-BossBar + additiv stackbarer Restzeit), **Geld-Meta-Steuerung** (`+30 Min verlängern`, `Multiplikator +0.25x`, **Wunsch-Geld-Meta** per Auswahl-GUI mit Server-Broadcast & Discord-Update) sowie optionale **Random-Keyall-Glück-Upgrades** (direkt über die `GreenAttack-Aushilfe`-Bridge geladen, z. B. Selten, Episch, Legendär, Astral).
  - **Tab 3 – Rotierender Wochen-/Monatsshop:** `3–5` automatisch wechselnde Sonderangebote (deterministisch synchron auf allen Servern) mit Live-Countdown und Kauflimit pro Rotation.
- **Rangmarkt (`features/rank/`)**: `/rank` (`/ränge`) öffnet ein frei konfigurierbares Menü zum Kaufen von Server-Rängen gegen Kristalle (z. B. mit LuckPerms-Befehlen).

### 7. Teleport, Homes, Spawn & Random-Teleport (RTP)
- **Teleport- & TPA-System (`features/teleportsystem/`)**: `/tpa`, `/tpaaccept`, `/tpacancel`, `/tpaauto`, `/tpahere`, `/tp`, `/tphere` und `/tpalookup` — inkl. klickbarer Annehmen-/Ablehnen-Buttons im Chat, optionaler MySQL/MariaDB-Anbindung für serverübergreifende Teleports sowie **Mob-Mitnahme (`mob`)** für gerittene und angeleinte Mobs mit Hitbox- & Radiussuche (auch für große Mobs wie Happy Ghast, Kamel oder Pferd) **sowohl innerhalb eines Servers als auch serverübergreifend per MySQL/MariaDB-Datenbank** (`greenattack_mob_transfers`, Paper-`EntitySnapshot` ohne NMS, atomarer Anti-Dupe-Transfer, optionale `mob-teleport.blocked-servers`-Liste) über getrennte Permissions (`system.tp.mob`, `system.tpa.mob`).
- **Home-System (`features/home/`)**: `/home [Name] [mob]`, `/sethome`, `/delhome`, `/renamehome` und `/homeadmin` — mit flexiblen Home-Limits über `system.home.1` bis `system.home.100`, optionaler MySQL-Synchronisation zwischen Servern und **lokaler & serverübergreifender Mob-Mitnahme** (`system.home.mob` bzw. `system.clan.home.mob` für `/clan home <Name> mob`).
- **Spawn, Region-Spawn-Schutz & Hauptwelt (`features/spawn/`)**: `/spawn [Spieler]` und `/setspawn [Gruppe|Spieler]` unterstützen Standard-Spawn, nach LuckPerms-Gruppen priorisierte Spawns sowie spielerspezifische Spawns. Enthält optionalen **WorldGuard Region-Spawn-Schutz** (`region-spawn-protection`, Standard-Region `"spawn"`) speziell für Sky-Lobbys / Air-Worlds: Fällt ein Spieler **nach unten** unter die Untergrenze (`minY`) der Region, wird er ohne Fallschaden automatisch zurück zum `/spawn` gebracht (Verlassen nach oben, links, rechts, vorne oder hinten bleibt frei). Mit `/haupt-world` lässt sich die Hauptwelt für den nächsten Serverstart festlegen.
- **Random-Teleport (`features/rtp/`)**: `/rtp` teleportiert nach einem 3-Sekunden-Countdown (Umschauen erlaubt, Bewegung/WASD bricht ab) an einen sicheren Ort in der aktuellen Welt — in der **Overworld** bevorzugt an der Oberfläche (~88 %) und gelegentlich in sicheren Höhlen (~12 %), im **Nether** strikt unterhalb der Grundgesteins-Decke und oberhalb des Grundgesteins-Bodens.

### 8. Spieler- & Komfort-Funktionen
- **Mobile Endertruhe (`features/enderchest/`)**: `/ec` öffnet die eigene Endertruhe; über `allow-command: true|false` (oder `enabled: false`) in `features/enderchest/config.yml` lässt sich `/ec` (`/enderchest`, `/echest`) hart für alle Spieler sperren – unabhängig von LuckPerms-Permissions oder OP-Status.
- **Private Nachrichten (`features/msg/`)**: `/msg` (`/tell`, `/w`, `/whisper`), `/r` (`/reply`) und `/msglogs [Seite]` inkl. optionaler zentraler MySQL/MariaDB-Protokollierung.
- **Netzwerkweite Spielzeit (`features/playtime/`)**: `/playtime` (`/pt`) erfasst aktive Spielzeit und AFK-Zeit (`afk-timeout-seconds`), unterstützt Zeitzonen (`Europe/Berlin`) und synchronisiert Spielzeiten optional über MySQL/MariaDB.
- **Belohnungscodes (`features/codes/`)**: `/code <Code>` (ein Code pro Spieler), `/codetop` sowie `/codecreate`, `/codeconfig`, `/codedelete` und `/codereset` — mit frei konfigurierbaren Belohnungsbefehlen, lokal oder per MySQL.
- **Starterkit (`features/kit/`)**: `/kit set` speichert das aktuelle Inventar als Starterkit, das neuen Spielern beim ersten Beitritt mit leerem Inventar automatisch gegeben wird.
- **Server-Neuigkeiten (`features/news/`)**: `/news` (`/updates`) öffnet ein automatisch paginiertes Minecraft-Buch; Teammitglieder pflegen Einträge per `/newsconfig <add|delete|clear>`.
- **Item-Signatur (`features/isign/`)**: `/isign [Spieler]` versieht das gehaltene Item mit einer Signatur.
- **VeinMiner (`features/veinminer/`)**: Spieler-Befehl **`/veinminer`** (`system.veinminer`) schaltet Kettenabbau (Erze inkl. Deepslate-Paare sowie Holz-Logs/Stämme bis `max-blocks-per-click`, Standard `128`) direkt für das **aktuell gehaltene Werkzeug** (Axt oder Spitzhacke) ein und mit demselben Befehl wieder aus — deutlich erkennbar über eine konfigurierbare **Lore-Markierung** (`&a✦ VeinMiner &7(Aktiv)`). Löst beim Abbauen keine Fehlalarme im AntiCheat aus, während AntiCheat weiterhin normal aktiv bleibt (Sneaken baut weiterhin einzelne Blöcke ab).
- **Spawner Break (`features/spawnerbreak/`)**: Ermöglicht das Abbauen von Mob-Spawnern mit **Behutsamkeit (Silk Touch)**, sodass der Spawner normal als Item droppt und seinen genauen Mob-Typ (z. B. Zombie, Skelett, Lohe, Höhlenspinne) auch beim Wiederplatzieren ohne OP zuverlässig behält (inkl. XP-Farm-Schutz `prevent-xp-drop-on-silk-break: true`). Komplett ein-/ausschaltbar (`enabled: true|false`) mit optionaler Berechtigungsprüfung (`require-permission: true|false`) und **frei benutzerdefiniert einstellbarer Permission** (`permission: "system.spawnerbreak"`).
- **Eingebautes ItemsAdder-System (`features/itemsadder/`, `/ia`, `/citems`)**: Vollständige Custom-Content- & Resource-Pack-Engine direkt im Plugin (ohne NMS, modernes Paper `item_model` für 1.21.11–26.3): startet komplett leer (`auto-generate-starters: false`), damit du deine eigenen Inhalte per **`/ia create <item|block|furniture|emoji> <ns:id> [Material]`** oder direkt in `features/itemsadder/contents/` erstellen kannst (`/ia delete`, `/ia clear`, `/ia reload`). Unterstützt Custom Items, Waffen, Werkzeuge & Verbrauchsitems (inkl. Attributen, Verzauberungen, Rechtsklick-Aktionen/Cooldowns & eigenen Shaped/Shapeless-Rezepten mit 3×3-Vorschau-GUI), platzierbare Custom Blöcke & 3D-Möbel (inkl. Sitz-Funktion, Umgebungslicht-Sampling & Chunk-Claim-Schutz), Custom Emojis/Icons im Chat & über PlaceholderAPI, mehrseitiges Katalog-GUI mit Seiten-Navigation sowie automatischen `/ia zip` Resource-Pack-Builder inkl. SHA-1, **eingebautem Auto-Host (sofort einsatzbereit ohne Extra-Port + automatischer Live-Push an alle Online-Spieler bei `/ia reload` & `/ia zip` sowie beim Join)** und optionalem externen Link / Java-21 HTTP-Self-Host.
- **Kopfgeld-System (`features/bounty/`, `/bounty`, `/bountyadmin`)**: Setze Kopfgelder ab `2.500 $` (`2.5k`, konfigurierbar, nach oben unbegrenzt) auf **Online- und Offline-Spieler** (max. 1 aktives Kopfgeld pro Ziel, unbegrenzt viele Bounties setzbar). Erzwingt sofort `/pvp an` bis zum echten PvP-Tod (inkl. Combat-Tag, Schutz vor Selbstmord-, Mob-, Duell-, Eigen- & Clan-Abuse), ersetzt automatisch den **`%pvp%`-Placeholder in TAB** durch das Kopfgeld-Symbol + Betrag (`&6&l$ 2.5k`), bietet ein 6-Reihen-Bounty-GUI, `/bounty top` sowie YAML- & optionalen MySQL-/MariaDB-Sync.
- **Spieler-Profil & Admin-Zentrale (`features/profil/`, `/profil`, `/profiladmin`)**: Zentrales 6-Reihen-Spielerprofil inkl. Live-Online-Status & Servername, LuckPerms-Rang, Clan, Wirtschaft (mit eigenem Privatsphäre-Schalter), PvP-/Bounty-Status, Parkour-Rekord, Cookie-Clicker-Stand & Prestige, eigener Statuszeile (`/profil status`), 1-Klick-Aktionen (`/trade`, `/duel`, `/tpa`, `/pay`, `/msg`, `/bounty`) sowie optionalem `Shift + Rechtsklick` auf Spieler. **`/profiladmin <Spieler>`** zeigt alle privaten Daten inkl. UUID & 1-Klick-Admin-Tools (`/invsee`, `/ecsee`, `/bankadmin`, `/pvp`, Bounty entfernen/erstatten, `/tp`).
- **Cookie Clicker & Upgrade-System (`features/cookieclicker/`)**: Linksklick auf registrierte Honigblöcke sammelt Cookies mit personalisiertem `TextDisplay`-Hologramm; **Rechtsklick auf den Honigblock** (oder `/cookies upgrades`) öffnet das **Cookie-Upgrade-GUI** mit 6 ausbaubaren Upgrades (**Stärkere Klicks**, **Cookie-Multiplikator**, **Auto-Bäckerei (CPS)**, **Goldener Cookie (10× Glücks-Bonus)**, **Combo-Boost** & **Prestige** mit dauerhaftem `+50 %` Bonus pro Stufe).
- **Tägliche Belohnungen & Login-Streak (`features/daily/`)**: 28-Tage-Kalender-GUI (**`/daily`**, `/belohnung`, `/streak`) mit steigenden Geld- & Kristall-Belohnungen, Wochen-Meilensteinen (Tag 7, 14, 21, 28), Join-Erinnerung und automatischem **MySqlPlayerBridge (MPB)**-Sync über das gesamte Netzwerk.
- **Tägliche & Wöchentliche Quests (`features/quests/`)**: 2-Tab-Aufgaben-GUI (**`/quests`**, `/quest`, `/aufgaben`) mit deterministisch synchroner Rotation, Fortschrittsbalken, 1-Klick-Geld-Belohnungen (`/eco give %player% <Betrag>`), automatischem **MPB-Sync** und direkten Hooks in **Parkour, Duell, `/markt`, `/sell`, Mining, Mobs, Angeln, Crafting & Spielzeit**.
- **Sicherer Spieler-Handel (`features/trade/`)**: Split-Screen-Handels-GUI (**`/trade <Spieler>`**, `/handeln`) für **Items und Geld** (Items vs. Items, Geld vs. Items, Geld vs. Geld oder kombiniert — **bewusst ohne Kristalle**) mit klickbarer 2-Zeilen-Chat-Anfrage im TPA-Design, Live-Spiegelung, **nativem Item-Teilen & Umsortieren** (Rechtsklick = einzelnes Item ablegen oder Stapel halbieren, Shift+Rechtsklick = 1 Item direkt rein/raus, Shift+Linksklick = ganzer Stapel, freies Sortieren im eigenen Inventar & den 16 Handels-Slots + **Sortieren-&-Stapeln-Button**), **freier Geldeingabe mit leerer Eingabezeile** (wie `/pay`: `500`, `1k`, `2.5m`, `1b`, `0`), **3-Sekunden-Bestätigungs-Countdown** (jede Änderung setzt Bereit sofort zurück), **persistentem Abholfach (`/trade claim`) bei vollem Inventar** (inkl. Join-Erinnerung & klickbarem `[Items abholen]`-Button) und garantierter 1:1-Rückgabe bei Abbruch, Quit oder Tod.
- **Endlos-Parkour (`features/parkour/`)**: Dynamischer Endlos-Parkour mit **Luft-Start auf einem temporären Start-Block mitten im 3D-Luftbereich (`POS1..POS2`)**, **2-Blöcke-Vorschau** (mit Abstands- & Sprungkorridor-Schutz), **10 progressiven Schwierigkeitsstufen (`Stufe 1/10 Anfänger` bis `Stufe 10/10 Legende`, jeweils mit eigenem Farb-/Block-Theme & Level-Up-Effekt)** und **Mehrspieler-Isolation** (6 Blöcke Abstand zu anderen Spielern & persönliche Ziel-Partikel) — Spieler öffnen per `/pk` / `/parkour start` oder beim Betreten einer platzierten **Parkour-Start-Druckplatte** (Standard: `POLISHED_BLACKSTONE_PRESSURE_PLATE`, erhältlich per `/pk setstart` / `/parkour setstart`, automatisch beim Platzieren registriert, geschützt & mit `TextDisplay`-Hologramm) das **2-Stufen-Start-GUI**: Im ersten Menü stehen mittig links **„Normal starten“** (dynamisch Stufe 1→10, einziger gewerteter Modus für Rekorde, `/pk top`, Wochen-Bestenliste, MPB-Sync & Quests) und mittig rechts **„Training“** (öffnet das zweite GUI mit den festen Trainings-Stufen `1–10`, komplett ungewertet zum Üben). Über **`/pk setreturn`** (`/parkour setreturn`) lässt sich ein eigener **Rückpunkt ausschließlich für Druckplatten-Starts** festlegen, während Befehls-Starts (`/pk` / `/parkour start`) den Spieler immer exakt zu seiner Befehls-Position zurückbringen. Jeder Sprung zählt erst beim echten Landen, der Timer startet erst bei Sprung 1, Item-Droppen, jeglicher Schaden (z. B. Magmablöcke, Fallschaden, Feuer, Mobs/PvP) sowie `/fly` und Fliegen sind während des Parkours für alle Spieler (auch Admins) komplett deaktiviert, und alle temporären Blöcke werden zu 100 % rückstandsfrei entfernt. Enthält Live-Actionbar (Sprünge, Stufe, Rekord, Zeit bzw. Trainings-Hinweis), lokales YAML (`scores.yml`) oder automatischen **MySqlPlayerBridge (MPB)-Sync (`sync.parkour: true`)**, ein **6-Reihen-`/parkour top`-Podium-GUI** sowie saubere **PlaceholderAPI-NPC-Platzhalter** (`%parkour_top_<1-50>_*`).

### 9. Administration, Moderation, Performance & eigene Befehle
- **Server-Verwaltung (`features/admin/`)**: `/ga help [Kategorie|Suchwort]` (`/greenattack help`), `/ga reload` (`/greenattack reload`), `/ga slots <Anzahl>`, `/slots <Anzahl>` und `/reset-death <Spieler>` (setzt Todesstatistik & `deathCount`-Scoreboards für Online- und Offline-Spieler auf `0`). Alle Befehle sind zusätzlich über `/ga-system:<befehl>` und `/greenattack-system:<befehl>` erreichbar.
- **Inventar- & Endertruhen-Inspektion (`features/inventory/`)**: `/invsee` (`/inv`) und `/ecsee` funktionieren sowohl **online** als auch **offline** (direkt über **MySqlPlayerBridge** oder den NMS-freien lokalen Offline-Snapshot-Cache inkl. automatischer Übernahme beim nächsten Join) mit getrennten Lese- und Bearbeitungsrechten (`system.invsee.modify` / `system.ecsee.modify`).
- **Fliegen & Spielmodus (`features/fly/`, `features/gamemode/`)**: `/fly [Spieler]` (mit `blocked-worlds`-Liste) sowie `/gamemode` (`/gm`, `/gms`, `/gmc`, `/gma`, `/gmsp`, `/gm0`–`/gm3`) mit einzeln vergebbaren Rechten pro Modus.
- **Item-Datenbank (`features/db/`)**: `/db` und `/db hand` zum zentralen Speichern, Durchsuchen, Herausnehmen und Löschen benutzerdefinierter Items.
- **Live-Monitoring (`features/monitoring/`)**: `/monitoring` (`/mon`) zeigt anpassbare Actionbar-Werte (Standard: `ping tps ram`) und `/performance` (`/perf`) schaltet den globalen Performance-Modus um.
- **AntiCheat-Alerts (`features/anticheat/`)**: Prüft verdächtige horizontale Bewegungsschritte sowie Erz-Abbau ohne Sichtlinie und benachrichtigt Teammitglieder mit `system.anticheat.alerts`.
- **Eigene Befehle (`features/create-cmds/`)**: `/customcmd <list|reload|create|delete>` registriert komplett eigene Spielbefehle mit Aliasen, Berechtigungen und Aktionen direkt aus `features/create-cmds/config.yml`.

### 10. MySQL Player Bridge & Datenbank-Ausfallsicherheit (`ResilientJdbc`)
- **MySQL Player Bridge (`features/mysqlplayerbridge/`)**: Synchronisiert Spielerdaten (Inventar, Endertruhe, Rüstung, Erfahrung, Leben, Trankeffekte, Economy-Guthaben, Kristalle, **`/konto`-Bankkonten**, **Kristall-Shop-Upgrades & Booster**, **Tägliche Belohnungen (`/daily`)**, **Tägliche & Wöchentliche Quests (`/quests`)** sowie **Endlos-Parkour-Highscores (`/parkour`)**) nahtlos über mehrere Paper-Server hinweg — inkl. Lock-Schutz (`LOCK_PREFIX`) und konfigurierbarem `kickPlayerOnSyncFail` (bei Neuinstallationen standardmäßig `enabled: false`, bis eine Datenbank eingetragen wird).
- **`ResilientJdbc` für alle MySQL-/MariaDB-Module** (`Clans`, `Codes`, `Duel`, `GeldMeta`, `Home`, `Msg`, `MySqlPlayerBridge` inkl. `Konto`/`KristallShop`/`Daily`/`Quests`/`Parkour`, `Playtime`, `Teleport`):
  - Speichert automatisch die zuletzt aufgelöste IP jedes Datenbank-Hosts und schaltet bei kurzzeitigen DNS-Störungen (z. B. `Temporary failure in name resolution`) verzögerungsfrei auf die zwischengespeicherte IP um.
  - Wiederholt transiente Verbindungsfehler automatisch und stellt die Verbindung nach einem Serverstart während einer DB-Störung selbstständig im Hintergrund wieder her.

### 11. Discord-Account-Sync (`LuckPerms → Discord`, `features/discordsync/`)
- **Strikter One-Way-Sync über HTTP/HTTPS-Web-API**: Verknüpft Minecraft-Accounts per **`/link`** (`/verify`) mit dem Discord-Server und hebt Verknüpfungen per **`/unlink`** (`/unverify`) wieder auf — komplett ohne NMS (Java 21 `HttpClient`, Gson, MiniMessage, LuckPerms API 5.x).
- **Mehrfach-Ränge & Dashboard-Whitelist**: Das Plugin überträgt immer alle aktiven LuckPerms-Gruppen (kleingeschrieben, dedupliziert) sowie `primary_group` an die Web-API; die Whitelist-Filterung (`LuckPerms-Gruppe → Discord-Rollen-ID`) und Verifiziert-Rolle bleiben zentral im Web-Dashboard/Bot.
- **3 Sync-Trigger ohne Doppel-Requests im Netzwerk**:
  1. **Echtzeit**: Abonniert das LuckPerms-`UserDataRecalculateEvent` und sendet nur dann, wenn der betroffene Spieler lokal auf diesem Paper-Server online ist (inkl. 2s-Debounce).
  2. **Join**: Sendet beim Beitritt (`PlayerJoinEvent`) asynchron den aktuellen Gruppenstand.
  3. **Periodischer Offline-/Temp-Rang-Sync**: Läuft ausschließlich auf Servern mit `primary-sync-node: true` (z. B. SMP `true`, Lobby `false`), ruft im eingestellten Intervall `GET /api/sync/linked` ab und gleicht alle verknüpften UUIDs mit sauberem Request-Pacing ab.
- **Admin-Steuerung**: `/galink reload`, `/galink sync [Spieler|all]` und `/galink status` (`greenattacklink.admin` / `system.discordsync.admin`).

---

## Vollständige Befehls- & Berechtigungsübersicht

Alle Berechtigungen lassen sich in **LuckPerms** einzeln an Spieler oder Gruppen vergeben. Die Sammelrechte **`system.admin`** (alle `system.*`-Adminrechte) und **`claim.admin`** (alle `claim.*`-Adminrechte) gehören ausschließlich in Teamgruppen.

### Chunk-Claims & PvP

| Befehl & Aliase | Berechtigung(en) | Funktion |
| --- | --- | --- |
| `/chunk [claim]` (`/claim`, `/claims`, `/land`) | `claim.use`, `claim.claims.N`, `claim.claims.unlimited` | Sichert den aktuellen Chunk und zeigt Claim-Stand & Limit an. |
| `/chunk unclaim` | `claim.unclaim` | Gibt den eigenen Chunk wieder frei. |
| `/chunk tp [Nr \| Spieler Nr \| clan Nr \| set]` | `claim.use`, `claim.tp` (+ `system.clan.use` für `clan`) | Teleportiert zu eigenen, freigegebenen oder Clan-Chunk-Gebieten oder setzt einen eigenen TP-Punkt (`set`). |
| `/chunk list [clan]` | `claim.use`, `claim.tp` | Listet eigene (oder Clan-)Chunk-Gebiete mit Nummer, Welt, Koordinaten und Chunk-Anzahl auf. |
| `/chunk trust <add\|remove\|list> [Spieler] [all]` | `claim.trust.add`, `claim.trust.remove`, `claim.trust.list` | Verwaltet vertraute Spieler für das aktuelle Gebiet oder alle eigenen Chunks (`all`). |
| `/chunk ban <Spieler> [all]` & `/chunk entban <Spieler> [all]` | `claim.ban` | Sperrt oder entsperrt Spieler für das aktuelle Gebiet oder alle eigenen Chunks. |
| `/chunk settings title <Text\|reset>` | `claim.settings.title` | Setzt einen eigenen Gebiets-Titel oder setzt ihn zurück. |
| `/chunk settings explosion <true\|false>` | `claim.settings.title` | Schaltet Explosionen (TNT, Creeper etc.) für das aktuelle zusammenhängende Claim-Gebiet ein oder aus. |
| `/chunk info` & `/chunk help` | `claim.info`, `claim.help` | Zeigt Chunk-Informationen bzw. die Befehlshilfe. |
| `/chunkadmin <unclaim\|settings\|tp\|ban\|entban>` | `claim.admin` (`claim.admin.unclaim`, `claim.admin.settings.title`, `claim.admin.bypass`, `claim.admin.ban`, `claim.admin.trust`) | Administrative Verwaltung fremder Chunks (ohne `/chunkadmin claim`). |
| `/pvp [an\|aus]` & `/pvp <Spieler> [an\|aus]` | `system.pvp`, `system.pvp.admin` | Schaltet das persönliche PvP um (mit stillem individuellem Keep-Inventory bei PvP aus; bei aktivem Bounty gesperrt). |
| `/bounty [set <Spieler> <Betrag> \| info [Spieler] \| top]` (`/kopfgeld`, `/bounties`) | `system.bounty.use` | Öffnet das 6-Reihen-Kopfgeld-GUI, setzt Kopfgelder ab `2.5k` (Online & Offline) oder zeigt Top-Kopfgeldjäger. |
| `/bountyadmin <remove\|refund\|clear\|reload> [Spieler]` | `system.bounty.admin` | Entfernt, erstattet oder löscht aktive Kopfgelder und lädt die Kopfgeld-Konfiguration neu. |
| `/duel <Spieler \| accept \| deny \| leave \| watch \| unwatch>` | `system.duel`, `system.duel.watch` | Fordert Spieler per Modus-GUI (`Standard` / `Kit`) zu einem 1v1-Duel heraus oder schaut Duellen im Spectator-Modus zu. |
| `/dueladmin <setkit <Kitname> \| delkit <Kitname> \| import [replace] \| export \| migrate <yml-to-db\|db-to-yml> \| reload>` | `system.duel.admin`, `system.duel.admin.setkit`, `system.duel.admin.delkit` | Verwaltet benannte Duel-Kits, importiert/exportiert Kits zwischen `kits.yml` & Datenbank und lädt die Duel-Konfiguration neu. |

### Clans

| Befehl & Aliase | Berechtigung(en) | Funktion |
| --- | --- | --- |
| `/clan` & `@clan <Nachricht>` | `system.clan.use`, `system.clan.create`, `system.clan.color`, `system.clan.home.mob` | Öffnet das Clan-Menü (Mitglieder, Rollen, Untergruppen, Homes inkl. `/clan home <Name> mob`, Farbe, Chunks, Konto, Tresor, Settings-GUI) bzw. sendet Clan-Chat (inkl. Untergruppe & Untergruppen-Rolle). |
| `/clan top [upgrades\|konto\|mitglieder\|chunks]` | `system.clan.use` | Öffnet das **6-Reihen-Top-Clans-GUI** mit Top-5-Podium, echten Owner-Köpfen, Live-Sortierung (Upgrades, Konto, Mitglieder, Chunks), Paginierung & interaktivem Clan-Profil-Inspektor. |
| `/clan upgrades` (`/clan upgrade`) | `system.clan.use` | Öffnet das **Clan-Upgrades-GUI** (`Start: 0`, Upgrade #1 ab `250k`, `×2` pro Stufe bis unendlich) – kaufbar mit eigenem Geld oder Clan-Konto. |
| `/clan settings <join <invite\|close\|open> \| pvp <true\|false> \| explosion <true\|false>>` | `system.clan.use` (+ Clan-Rollenrecht `settings`) | Zeigt oder ändert Beitrittsmodus, `PvP Member` und `Explosionen` direkt per Chat-Befehl & Tab-Complete. |
| `/clan chunk <claim\|unclaim\|list\|tp [Nr\|set]>` | `system.clan.use` (+ Clan-Rollenrecht) | Verwaltet Clan-Chunks und deren Teleport-Punkte (`features/clans/chunks.yml`). |
| `/clan subgroups` (`/clan untergruppe`) `[menu\|list\|info\|create\|delete\|rename\|setowner\|members\|add\|remove\|setrole\|roles\|role\|settings\|chunk]` | `system.clan.use` (+ Clan-Recht `subgroups` / Untergruppen-Rollenrechte) | Öffnet das **Clan-Untergruppen-GUI** bzw. verwaltet Untergruppen, eigene Rollen, Rechte, Chunks & Settings (PvP/Explosionen) direkt per Chat-Befehl & Tab-Complete inkl. MySQL-Sync. |
| `/clan tresor [Seite]` | `system.clan.use` (+ Clan-Rollenrecht) | Öffnet den gemeinsamen mehrseitigen Clan-Tresor. |
| `/clan konto` (`/clan bank`) | `system.clan.use` (+ Clan-Rollenrecht `konto_withdraw` zum Auszahlen) | Öffnet das mittig zentrierte **Clan-Konto-GUI** (auch über das „Konto“-Icon im `/clan`-Menü erreichbar) mit Einzahlen, Auszahlen & paginiertem 54-Slot-Verlaufs-GUI. |
| `/clanadmin <disband\|kick\|settag\|setcolor\|tresor\|settings\|chunk\|home\|homes\|delhome\|konto\|upgrade\|subgroup>` | `system.clan.admin`, `clan.delete.confirm.bypass` | Vollständige Clan-Administration inkl. Tresor-, Settings-GUI-, Clan-Chunk-, **Clan-Konto-**, **Clan-Upgrade-** (`info\|set\|add\|reset`) und **Untergruppen-Verwaltung**. |

### Wirtschaft, Markt, Aktionshaus, Kristalle & Ränge

| Befehl & Aliase | Berechtigung(en) | Funktion |
| --- | --- | --- |
| `/balance [Spieler]` (`/bal`) & `/balancetop` (`/baltop`) | `system.eco.balance` | Zeigt Kontostand bzw. die (bei aktiver Bridge MySQL-synchronisierte) Rangliste. |
| `/konto [clan\|reload]` (`/bank`, `/konten`) | `system.konto.use`, `system.konto.admin` | Öffnet das zentrierte **Bank-GUI**: 1 kostenloses, komplett eigenständiges Konto #1 (entkoppelt vom normalen Guthaben) + bis zu 3 per **Geld oder Kristallen** freischaltbare weitere Konten mit Ein-/Auszahlen, Umbuchen, Umbenennen, Icon-Wahl, Spieler-Freigabe (*Geteilte Konten*), paginiertem **54-Slot-Transaktionsverlaufs-GUI** (Smaragd/Redstone) & Direktzugang zum Clan-Konto. |
| `/pay <Spieler> <Betrag>`, `/payall <Betrag>` & `/payinfo [Anzahl]` | `system.pay`, `system.payall`, `system.pay.admin` | Sendet Geld weltweit an einzelne Spieler oder an alle Online-Spieler (`1k`, `1m` unterstützt) bzw. zeigt letzte Zahlungen an. |
| `/eco <give\|take\|set\|reset\|balance> <Spieler> [Betrag]` | `system.eco` | Administrative Guthaben-Verwaltung. |
| `/sell [hand\|all\|preis\|reload]` | `system.sell`, `system.sell.admin` | Verkaufsmenü mit Schnell-Einlegen, Live-Aufschlüsselung, Verzauberungs- & Kisten-Chance-Bewertung sowie `/sell hand`, `/sell all` und `/sell preis`. |
| `/market [reload\|reset [Kategorie]]` (`/markt`) | `system.market.use`, `system.market.admin` | Öffnet den dynamischen Kategorien-Markt oder verwaltet dessen Lagerbestand. |
| `/geldmeta [next\|set <Material> [Multiplikator] [Minuten]\|stop\|sync\|status\|reload]` (`/meta`) | `system.geldmeta.use`, `system.geldmeta.admin` | Zeigt die aktive Geld-Meta für `/markt` & `/sell` an oder rotiert, setzt, stoppt, synchronisiert, prüft den DB-/Webhook-Status bzw. lädt sie neu. |
| `/ah [sell <Preis> \| mine \| claim \| search <Text> \| reload]` (`/aktionshaus`, `/auktionshaus`) | `system.aktionshaus.use` (optional), `system.aktionshaus.admin` | Öffnet das Auktionshaus, stellt Items aus der Hand ein und verwaltet Angebote & Abholfach. |
| `/order [create <Item\|hand> <Menge> <Stückpreis> \| mine \| claim \| search <Text>]` (`/orders`, `/bestellung`) | `system.aktionshaus.use` (optional), `system.aktionshaus.admin` | Öffnet und erstellt Kaufgesuche (Orders) inkl. Lieferung aus Inventar & Shulkerkisten. |
| `/kristall` (`/ka`, `/kristalle`) `<give\|set\|take\|reset> <Spieler> [Menge]` | `system.kristall.admin` | Verwaltet Kristall-Guthaben. |
| `/kristallshop [upgrades\|booster\|keys\|rotation\|reload\|resetrotation\|setupgrade]` (`/kshop`, `/cshop`) | `system.kristallshop.use`, `system.kristallshop.admin` | Öffnet das 3-Tab-Kristall-Shop-GUI (Komfort-Upgrades, Server-Booster & Crate-Keys, rotierender Shop) bzw. verwaltet den Shop als Admin. |
| `/daily [reload\|reset\|setstreak]` (`/belohnung`, `/streak`) | `system.daily.use`, `system.daily.admin` | Öffnet den 28-Tage-Kalender für tägliche Geld- & Kristall-Belohnungen inkl. Login-Streak & MPB-Sync. |
| `/quests [daily\|weekly\|reload\|reroll\|reset]` (`/quest`, `/aufgaben`) | `system.quests.use`, `system.quests.admin` | Öffnet tägliche & wöchentliche Quests (Parkour, Duell, Markt, Mining, Mobs, Angeln, Spielzeit) mit Geld-Belohnungen (`/eco give`) & MPB-Sync. |
| `/trade <Spieler\|accept\|deny\|claim\|toggle>` (`/handeln`) | `system.trade.use` | Sicherer Split-Screen-Handel für Items & Geld (wie `/pay`, ohne Kristalle), 3-Sekunden-Countdown & Abholfach (`/trade claim`) bei vollem Inventar. |
| `/rank [reload\|grant <Spieler> <Rang>\|cleanup [Spieler]]` (`/ränge`) | `system.rank.use`, `system.rank` | Öffnet den Kristall-Rangmarkt (nur 1 Rang gleichzeitig, nur Aufstieg, `default` bleibt immer erhalten) bzw. vergibt Ränge sicher für Crates (`grant`) und bereinigt Duplikate. |

### Teleport, Homes, Spawn & RTP

| Befehl & Aliase | Berechtigung(en) | Funktion |
| --- | --- | --- |
| `/tpa <Spieler> [mob]`, `/tpaaccept`, `/tpacancel` | `system.tpa`, `system.tpa.mob` | Sendet, akzeptiert oder lehnt Teleport-Anfragen ab (mit `mob` inkl. gerittenen & angeleinten Mobs). |
| `/tpaauto` & `/tpahere <Spieler> [mob]` (`/tpah`) | `system.tpa.auto`, `system.tpa.here`, `system.tpa.mob` | Automatisches Annehmen umschalten bzw. Spieler zu sich anfragen. |
| `/tpalookup` | `system.tpa.admin` | Zeigt die letzten TPA- und TP-Teleports an. |
| `/tp <Spieler> [Ziel] [mob]` (`/gatp`) & `/tphere <Spieler>` (`/tph`) | `system.tp`, `system.tp.mob`, `system.tp.here` | Direktes Teleportieren zu oder von Spielern (mit `mob` inkl. Reittier & angeleinten Mobs). |
| `/home [Name] [mob]` (`/h`), `/sethome` (`/seth`), `/delhome` (`/delh`), `/renamehome` (`/rh`) | `system.home`, `system.home.mob`, `system.home.set`, `system.home.1`..`system.home.100` | Persönliches Homesystem mit konfigurierbarem Limit und optionaler Mob-Mitnahme (`mob`). |
| `/homeadmin [set\|remove] <Spieler> [Home]` | `system.home.admin` | Administrative Home-Verwaltung und Teleport zu fremden Homes. |
| `/spawn [Spieler]` (`/espawn`), `/setspawn [Gruppe\|Spieler]` (`/esetspawn`) | `system.spawn`, `system.spawn.others`, `system.spawn.set`, `system.spawn.set.group`, `system.spawn.group.*`, `system.spawn.admin` | Teleportiert zum Standard-, Gruppen- oder Spieler-Spawn bzw. setzt Spawnpunkte. |
| `/haupt-world` | `system.admin` | Setzt die aktuelle Welt als Hauptwelt für den nächsten Serverstart. |
| `/rtp` | `system.rtp` | Sicherer Zufallsteleport mit Countdown in der aktuellen Welt. |

### Komfort, Codes, Kits, News & Administration

| Befehl & Aliase | Berechtigung(en) | Funktion |
| --- | --- | --- |
| `/ec` | `system.ec` | Öffnet die eigene Endertruhe (hart sperrbar über `allow-command: false` in `features/enderchest/config.yml`, unabhängig von LP/OP). |
| `/invsee <Spieler>` (`/inv`) & `/ecsee <Spieler>` | `system.invsee`, `system.invsee.modify`, `system.ecsee`, `system.ecsee.modify` | Einsicht und optional Bearbeitung fremder Inventare und Endertruhen. |
| `/msg <Spieler> <Text>` (`/tell`, `/w`, `/whisper`), `/r <Text>` (`/reply`), `/msglogs [Seite]` | `system.msg.use`, `system.msg.see` | Private Nachrichten senden, beantworten und Protokolle einsehen. |
| `/playtime [Spieler]` (`/pt`) | `system.playtime.use`, `system.playtime.admin` | Zeigt die eigene oder fremde (netzwerkweite) Spielzeit. |
| `/code <Code>` & `/codetop` | `system.code.use`, `system.code.top` | Löst einen Belohnungscode ein oder zeigt die meistgenutzten Codes. |
| `/cookies [upgrades\|Spieler]` (`/cookie`) & `/cookietop` | `system.cookieclicker.use` | Zeigt Cookies, Klickwert & Auto-CPS, öffnet das **Cookie-Upgrade-GUI** (`/cookies upgrades` oder Rechtsklick am Honigblock) bzw. die Top-10-Rangliste. |
| `/cookieclicker <upgrades\|giveblock [Spieler] [Menge]\|set [here]\|remove\|list\|give\|setcookies\|reset\|resetupgrades\|reload>` (`/cc`) | `system.cookieclicker.admin` | Gibt platzierbare Cookie-Clicker-Honigblöcke, registriert/entfernt Blöcke und verwaltet Cookies sowie Upgrades. |
| `/profil [Spieler \| status <Text\|clear> \| privacy]` (`/profile`, `/spieler`) | `system.profil.use` | Öffnet das 6-Reihen-Spielerprofil inkl. Stats, eigener Statuszeile, Privatsphäre-Schalter & 1-Klick-Aktionen (auch per `Shift + Rechtsklick` auf Spieler). |
| `/profiladmin <Spieler \| info <Spieler> \| status <Spieler> <clear\|set> \| privacy <Spieler> <show\|reset> \| reload>` (`/profileadmin`) | `system.profil.admin` | Öffnet das Admin-Profil-GUI ohne Privatsphäre-Filter inkl. UUID & 1-Klick-Admin-Tools (`/invsee`, `/ecsee`, `/bankadmin`, `/pvp`, Bounty, `/tp`). |
| `/ia [gui\|create\|delete\|clear\|emojis\|list\|get\|give\|zip\|apply\|reload]` (`/citems`, `/gaitems`, `/itemsadder`) | `system.itemsadder.use`, `system.itemsadder.emojis`, `system.itemsadder.admin` | Öffnet das mehrseitige Custom-Katalog-GUI (startet leer), erstellt/löscht eigene Items, Blöcke, 3D-Möbel & Emojis, baut das Resource-Pack (`/ia zip`) & liefert es an Spieler aus (`/ia apply`). |
| `/parkour [start\|leave\|top [gesamt\|woche]\|stats [Spieler]\|setstart\|setreturn\|removereturn]` (`/pk`) | `system.parkour.use` (+ `system.parkour.admin` für `setstart`/`setreturn`/`removereturn`) | Öffnet die Schwierigkeits-Auswahl (Dynamisch oder Stufe 1–10), zeigt Statistiken/Top-Podium-GUI oder gibt als Admin die Start-Druckplatte (`setstart`) bzw. setzt den Platten-Rückpunkt (`setreturn`). |
| `/parkouradmin <setstart\|giveplate\|setreturn\|setarea <pos1\|pos2\|clear>\|remove <start\|return\|area\|plate\|score\|all>\|setscore <Spieler> <Sprünge>\|reset <Spieler\|all>\|info\|reload>` (`/pkadmin`) | `system.parkour.admin` | Gibt Start-Druckplatten (`POLISHED_BLACKSTONE_PRESSURE_PLATE`), setzt oder entfernt Platten-Rückpunkt, 3D-Luftbereich, Platten & Highscores und lädt die Parkour-Konfiguration neu. |
| `/codecreate`, `/codeconfig`, `/codedelete`, `/codereset` | `system.code.admin` | Erstellt, konfiguriert, löscht oder setzt Belohnungscodes zurück. |
| `/kit set` | `system.kit.admin` | Speichert das Starterkit für neue Spieler. |
| `/news` (`/updates`) & `/newsconfig <add\|delete\|clear>` | `system.news.view`, `system.news.config` | Zeigt das Neuigkeiten-Buch bzw. bearbeitet dessen Einträge. |
| `/isign [Spieler]` | `system.isign`, `system.isign.admin` | Signiert das Item in der Hand. |
| `/veinminer` | `system.veinminer` | Schaltet VeinMiner (Erze & Holz-Logs) inkl. Lore-Markierung für die aktuell gehaltene Axt oder Spitzhacke ein oder wieder aus (AntiCheat-kompatibel). |
| `/fly [Spieler]` | `system.fly.use`, `system.fly.other`, `system.fly.admin` | Schaltet Fliegen für sich selbst oder andere Spieler um. |
| `/gamemode <Modus> [Spieler]` (`/gm`, `/gms`, `/gmc`, `/gma`, `/gmsp`, `/gm0`–`/gm3`) | `system.gamemode`, `system.gamemode.<modus>`, `system.gamemode.other`, `system.gamemode.admin` | Ändert den eigenen oder fremden Spielmodus. |
| `/db [hand]` | `system.db.use`, `system.db.add`, `system.db.admin` | Öffnet die Item-Datenbank oder fügt das gehaltene Item hinzu. |
| `/monitoring` (`/mon`) & `/performance` (`/perf`) | `system.monitoring.use`, `system.monitoring.admin` | Actionbar-Monitoring (`ping tps ram`) und Performance-Modus. |
| `/customcmd <list\|reload\|create\|delete>` | `system.customcmd.admin` | Verwaltet eigene Befehle aus `features/create-cmds/config.yml`. |
| `/link` (`/verify`) & `/unlink` (`/unverify`) | `system.discordsync.link`, `system.discordsync.unlink` | Erzeugt einen klickbaren Discord-Verifizierungs-Code (Click-to-Copy) bzw. hebt die Verknüpfung wieder auf. |
| `/galink <reload\|sync [Spieler\|all]\|status>` | `greenattacklink.admin`, `system.discordsync.admin` | Lädt `features/discordsync/config.yml` neu, startet einen Sofort-Sync oder zeigt den Sync-Status an. |
| `/ga [help [Kategorie\|Suche] \| reload \| slots <Anzahl>]` (`/greenattack`) & `/slots <Anzahl>` | `system.help` (Standard: alle), `system.admin` | Öffnet das moderne 6-Reihen-Help-GUI (nur eigene erlaubte Befehle inkl. LuckPerms `true`/`false`), lädt alle Configs neu oder ändert das Spielerlimit. |
| `/reset-death <Spieler>` | `system.resetdeath` | Setzt die Tode eines Spielers (Minecraft-Todesstatistik & `deathCount`-Scoreboards, online & offline) auf `0` zurück. |
| Voller-Server-Bypass & AntiCheat-Alerts | `system.playerlimitbreak`, `system.playerlimitbreak.admin`, `system.anticheat.alerts`, `system.mysqlplayerbridge.admin` | Join-Bypass bei vollem Server, AntiCheat-Teamhinweise und Bridge-Verwaltung. |

---

## Platzhalter (TAB & PlaceholderAPI)

### TAB-Plugin (nativ registriert)

| Platzhalter | Ausgabe |
| --- | --- |
| `%pvp%` | Zeigt je nach Zustand `PVP.Duel.Text` (im Duell), das aktive **Kopfgeld** (`&6&l$ 2.5k` aus `features/bounty/config.yml`), oder `PVP.An.Text` / `PVP.Aus.Text` aus `features/pvp/config.yml`. |

### PlaceholderAPI

| Bereich | Platzhalter | Ausgabe |
| --- | --- | --- |
| **Economy** | `%greenattack_balance%` / `%greenattack_eco_balance%` | Kontostand mit konfigurierter Nachkommastellen-Anzahl |
| **Economy** | `%greenattack_eco_balance_commas%` | Kontostand mit Tausendertrennzeichen |
| **Economy** | `%greenattack_eco_balance_fixed%` | Ganzzahliger Kontostand ohne Nachkommastellen |
| **Economy** | `%greenattack_eco_balance_formatted%` | Formatierter Kontostand inkl. Währungssymbol |
| **Economy** | `%greenattack_balance_<N>dp%` | Kontostand mit exakt `N` Nachkommastellen (`0`–`10`) |
| **Kristalle** | `%kristall_balance%` (auch `kristalle`, `anzahl`) | Exakter Kristallstand |
| **Kristalle** | `%kristall_balance_formatted%` | Kristallstand mit Tausendertrennzeichen |
| **Kristalle** | `%kristall_balance_formatted_k%` | Kompakter Kristallstand (`k`, `m`, `b`, `t`) |
| **Kristall-Shop** | `%kristall_booster_xp%`, `%kristall_booster_sell%`, `%kristall_extra_chunks%`, `%kristall_extra_homes%`, `%kristall_extra_ah%` | Aktiver XP-/Sell-Booster inkl. Restzeit sowie freigeschaltete Extra-Slots |
| **Clans** | `%clan_tag%`, `%clan_tag_plain%`, `%clan_name%`, `%clan_role%`, `%clan_members%`, `%clan_upgrades%`, `%clan_upgrade_cost%`, `%clan_rank%` | Farbiger Clan-Tag, unformatierter Tag, Clan-Name, eigene Rolle, Mitgliederzahl, Clan-Upgrade-Stufe, nächster Upgrade-Preis & Upgrade-Rang |
| **Top Clans (NPC/Hologramm)** | `%clan_top_<1-50>_<place\|display\|title\|badge\|upgrades\|upgrades_raw\|name\|tag\|tag_plain\|owner\|balance\|members\|online\|chunks\|subgroups>%` (optional mit Kategorie: `%clan_top_<upgrades\|konto\|members\|chunks>_<1-50>_<feld>%`) | Globale Top-Clan-Werte für NPC-Podeste & Hologramme (`%clan_top_1_place%` → `1. Platz`, `%clan_top_1_display%` → `[TAG]`, `%clan_top_1_title%` → `1. Platz - [TAG]`, `%clan_top_1_badge%` → `✦ X Upgrades`, `%clan_top_1_upgrades%` → `1. Platz - [TAG] - ✦ X Upgrades` im RGB-Farbverlauf, auch ohne Spieler-Kontext) |
| **Konto & Clan-Konto** | `%greenattack_konto_bank%`, `%greenattack_konto_total%`, `%greenattack_konto_slots%`, `%greenattack_clan_konto%` | Summe aller Bank-Unterkonten, Gesamtvermögen, freigeschaltete Konten & Clan-Konto-Stand (jeweils auch mit `_formatted`) |
| **Cookie Clicker** | `%greenattack_cookies%`, `%greenattack_cookies_formatted%`, `%greenattack_cookies_clicks%`, `%greenattack_cookies_rank%`, `%greenattack_cookies_prestige%`, `%greenattack_cookies_per_click%`, `%greenattack_cookies_auto_cps%` | Aktuelle Cookies, formatierte Cookies, Gesamt-Klicks, Cookie-Rang, Prestige-Stufe, Klickwert & Auto-Bäckerei-CPS |
| **Kopfgeld (Bounty)** | `%greenattack_bounty_amount%`, `%greenattack_bounty_formatted%`, `%greenattack_bounty_short%`, `%greenattack_bounty_active%`, `%greenattack_bounty_claims%`, `%greenattack_bounty_earned%` | Aktives Kopfgeld (roh/formatiert/kompakt), Aktiv-Status, kassierte Kopfgelder & gesamtes Jäger-Einkommen |
| **ItemsAdder Emojis** | `%greenattack_emoji_<id>%` / `%greenattack_ia_icon_<id>%` | Gibt das konfigurierte Custom-Bitmap-Icon / Emoji (z. B. `crown`, `coin`, `crystal`, `cookie`, `bounty`) für TAB, Scoreboards & Hologramme aus |
| **Endlos-Parkour** | `%parkour_best%`, `%parkour_best_time%`, `%parkour_week_best%`, `%parkour_current%`, `%parkour_total_jumps%`, `%parkour_rank%` | Persönlicher Rekord, Rekordzeit, Wochen-Rekord, aktueller Lauf, Gesamtsprünge & Rang |
| **Parkour Top (NPC/Hologramm)** | `%parkour_top_<1-50>_<place\|display\|title\|badge\|time\|full\|player\|score\|week\|total>%` (optional Woche: `%parkour_top_week_<1-50>_<feld>%`) | Globale Top-Parkour-Werte berechnet nach **Sprünge & schnellerer Zeit** (`%parkour_top_1_place%` → `1. Platz`, `%parkour_top_1_display%` → `Spieler`, `%parkour_top_1_badge%` → `✦ X Sprünge \| 01:02.4`, `%parkour_top_1_time%` → `01:02.4`, `%parkour_top_1_player%` → Skin-Name, auch ohne Spieler-Kontext) |

---

## Lizenz & Nutzungsrechte

Dieses Projekt steht unter **`All rights reserved`** (siehe [LICENSE](LICENSE)).

- Die Nutzung der offiziell veröffentlichten `.jar`-Datei aus den [GitHub-Releases](https://github.com/GreenAttack-Source/GreenAttack-System/releases) ist im Rahmen der Lizenzvorgaben vorgesehen.
- **Ausdrücklich nicht gestattet** ohne vorherige schriftliche Genehmigung sind das Weiterbauen, Modifizieren, Dekompilieren, Veröffentlichen von Ableitungen oder Weiterverbreiten des Quellcodes sowie eigener Builds.
