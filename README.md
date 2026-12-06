# GreenAttack-System

GreenAttack-System ist ein modulares Minecraft-Server-Plugin **ausschließlich für PaperMC, Bukkit und Spigot** (nicht für Velocity, Forge, Fabric oder Bedrock) mit Chunk-Claims (`/chunk` & `/chunkadmin`), persönlichem `/pvp`-Modus samt individuellem Keep-Inventory & `%pvp%`-TAB-Placeholder, Clans (inkl. Clan-Tresor, Clan-Chunks & Clan-Settings-GUI), serverübergreifendem Teleport- und Homesystem, netzwerkweiter Economy & `/baltop`-Synchronisation, dynamischem Markt, Rängen, Inventarwerkzeugen sowie ausfallsicherer MySQL-/MariaDB-Anbindung. Der Quellcode wird mit der Paper-API 1.21.11 und Java-21-Bytecode gebaut und ist für PaperMC / Bukkit / Spigot 1.21.11 bis 26.3 ausgelegt.

Die installierbare Plugin-Datei und der vollständige Quellcode werden bereitgestellt: Die fertige JAR-Datei sowie das Source-Archiv liegen bei den [GitHub-Releases](https://github.com/GreenAttack-Source/GreenAttack-System/releases), während das Haupt-Repository den lesbaren Quellcode und die Build-Dateien enthält.

---

## Befehle und Berechtigungen

Alle angegebenen Permissions können in LuckPerms einzelnen Spielern oder Gruppen zugewiesen werden. Sammelrechte wie `system.admin` oder `claim.admin` gehören ausschließlich in die vorgesehenen Teamgruppen. Wird ein Feature in seiner `features/<feature>/config.yml` über `enabled: false` deaktiviert, schaltet das Plugin automatisch auch dessen Befehle und Berechtigungen ab.

| Befehl | Permission | Funktion |
| --- | --- | --- |
| `/chunk [claim]` (Aliase: `/claim`, `/claims`, `/land`) | `claim.use` + optional `claim.claims.N` | Sichert den aktuellen Chunk für den Spieler und zeigt die aktuelle Anzahl eigener Claims samt Limit an. |
| `/chunk unclaim` | `claim.unclaim` | Gibt den eigenen gesicherten Chunk wieder frei. |
| `/chunk tp [Nr \| Spieler Nr \| clan Nr \| set]` | `claim.use` & `claim.tp` (für `clan`: zusätzlich `system.clan.use`) | Teleportiert zum eigenen zusammenhängenden Chunk-Gebiet `1..N`, zu einem fremden Gebiet (nur für Owner, Getrustete & Admins) oder zu Clan-Chunks. Mit `/chunk tp set` wird ein eigener Teleport-Punkt anstelle des Gebietszentrums gespeichert. |
| `/chunk list [clan]` | `claim.use` & `claim.tp` (für `clan`: `system.clan.use`) | Listet alle eigenen zusammenhängenden Chunk-Gebiete (oder die Clan-Gebiete) nummeriert mit Welt, Koordinaten, Chunk-Anzahl und Custom-TP-Status auf. |
| `/chunk trust <add\|remove\|list> [Spieler] [all]` | `claim.trust.add`, `claim.trust.remove`, `claim.trust.list` | Verwaltet vertraute Spieler für das aktuelle zusammenhängende Chunk-Gebiet (oder mit `all` für alle eigenen Chunks). |
| `/chunk ban <Spieler> [all]` & `/chunk entban <Spieler> [all]` | `claim.ban` | Sperrt oder entsperrt einen Spieler vom aktuellen Chunk-Gebiet (oder allen eigenen Chunks), verhindert Betreten sowie Teleports und wirft aktuell anwesende gesperrte Spieler sicher aus dem Gebiet. |
| `/chunk settings title <Text\|reset>` | `claim.settings.title` | Setzt einen eigenen Begrüßungstitel für das zusammenhängende Chunk-Gebiet oder setzt ihn per `reset` zurück. |
| `/chunk settings <pvp\|pve\|explosion> <true\|false>` | `claim.settings.title` | Schaltet PvP, PvE oder Explosionen für das aktuelle zusammenhängende Chunk-Gebiet gezielt ein oder aus. |
| `/chunk info` & `/chunk help` | `claim.info` & `claim.help` | Zeigt Besitzer und vertraute Spieler des aktuellen Chunks bzw. die Befehlsübersicht. |
| `/chunkadmin <unclaim \| settings ... \| tp <Spieler> <Nr> \| ban <Spieler> \| entban <Spieler>>` | `claim.admin` (`claim.admin.unclaim`, `claim.admin.settings.title`, `claim.admin.bypass`, `claim.admin.ban`) | Administrative Chunk-Verwaltung: Fremde Chunks freigeben, Titel sowie `pvp`/`pve`/`explosion` ändern, direkt zu Chunk-Gebiet `<Nr>` eines Spielers teleportieren oder Spieler administrativ sperren/entsperren (bewusst ohne `/chunkadmin claim` und ohne `/chunk admin`). |
| Claim-Limits & Schutzumgehung | `claim.claims.N`, `claim.claims.unlimited`, `claim.admin.bypass` | Legt das persönliche Chunk-Limit auf `N` fest, hebt das Limit komplett auf oder erlaubt Teammitgliedern das Bauen/Interagieren auf fremden Chunks. |
| `/pvp [an\|aus]` & `/pvp <Spieler> [an\|aus]` | `system.pvp` & `system.pvp.admin` | Schaltet das persönliche PvP um: Bei **PVP Aus** ist der Spieler vor PvP geschützt und erhält **individuelles Keep-Inventory**; bei **PVP An** gelten die normalen Weltregeln (Keep-Inventory aus, inkl. Kampf-Cooldown). Liefert `%pvp%` nativ für das **TAB**-Plugin sowie `%pvp_status%` und `%greenattack_pvp%` für PlaceholderAPI. |
| `/clan` & `@clan <Nachricht>` | `system.clan.use`, `system.clan.create`, `system.clan.color` | Öffnet das Clan-Hauptmenü (Mitglieder, Rollen, Clan-Homes, Tag-Farbe, Beitritt, Name/Tag, Chunks, Clan-Tresor, **Clan-Settings**), verwaltet Clans und sendet Clan-Chat direkt per `@clan <Nachricht>` im normalen Chat. |
| `/clan chunk <claim\|unclaim\|list\|tp [Nr\|set]>` & `/clan tresor [Seite]` | `system.clan.use` (+ entsprechende Clan-Rollenrechte) | Verwaltet Clan-Chunks (gespeichert in `features/clans/chunks.yml`), setzt eigene Clan-Chunk-TP-Punkte und öffnet das gemeinsame Clan-Lager. |
| `/clanadmin <disband\|kick\|settag\|setcolor\|tresor\|settings\|chunk\|home\|homes\|delhome>` | `system.clan.admin` & `clan.delete.confirm.bypass` | Vollständige Clan-Administration inkl. direktem Zugriff auf Clan-Tresore (`/clanadmin tresor <Clan> [Seite]`), Clan-Settings-GUI (`/clanadmin settings <Clan>`) und Clan-Chunks (`/clanadmin chunk <Clan> <claim\|unclaim\|tp [Nr]\|list\|title <Text\|reset>>`). |
| `/rtp` | `system.rtp` |Sicherer Zufallsteleport mit 3-Sekunden-Countdown (freies Umschauen erlaubt, Bewegung/WASD bricht ab): Im Nether strikt unterhalb der Bedrock-Decke und über Boden-Bedrock, in der Overworld an der Oberfläche (~88 %) sowie gelegentlich in sicheren Höhlen (~12 %). |
| `/balance [Spieler]`, `/balancetop` (`/baltop`), `/pay <Spieler> <Betrag>` & `/payinfo` | `system.eco.balance`, `system.pay`, `system.pay.admin` | Zeigt Kontostände und die netzwerkweit mit MySQL abgeglichene Top-Liste (`/baltop`), sendet Geld an Spieler und prüft Zahlungsprotokolle. |
| `/eco <give\|take\|set\|reset\|balance> <Spieler> [Betrag]` | `system.eco` | Verwaltet Guthaben (inkl. direktem Zwei-Wege-Sync zur MySQL-Datenbank; ein Reset erfolgt ausschließlich explizit über `/eco reset`). |
| `/tpa <Spieler>`, `/tpaaccept`, `/tpacancel`, `/tpaauto`, `/tpahere <Spieler>`, `/tpalookup` | `system.tpa`, `system.tpa.auto`, `system.tpa.here`, `system.tpa.admin` | Serverübergreifendes TPA-System inkl. automatischem Annehmen und Teleport-Historie. |
| `/tp <Spieler> [Ziel]` & `/tphere <Spieler>` | `system.tp` & `system.tp.here` | Direktes Teleportieren zu Spielern oder Herholen von Spielern (auch serverübergreifend mit Datenbank). |
| `/home [Name]`, `/sethome [Name]`, `/delhome [Name]`, `/renamehome <alt> <neu>` & `/homeadmin ...` | `system.home`, `system.home.set`, `system.home.N`, `system.home.admin` | Persönliches (und bei aktivierter Datenbank serverübergreifendes) Homesystem sowie Admin-Verwaltung fremder Homes. |
| `/spawn [Spieler]` & `/setspawn [Gruppe]` | `system.spawn`, `system.spawn.others`, `system.spawn.set`, `system.spawn.set.group` | Teleportiert zum Haupt- oder Gruppenspawn bzw. legt Spawnpunkte fest. |
| `/fly [Spieler]` & `/gamemode <Modus> [Spieler]` | `system.fly.*` & `system.gamemode.*` | Schaltet den Flugmodus bzw. Spielmodus für sich selbst oder andere Spieler um. |
| `/msg <Spieler> <Nachricht>`, `/r <Nachricht>` & `/msglogs [Seite]` | `system.msg.use` & `system.msg.see` | Private Nachrichten (auch serverübergreifend) sowie Protokolleinsicht für das Team. |
| `/invsee <Spieler>` (`/inv`), `/ec` & `/ecsee <Spieler>` | `system.invsee`, `system.invsee.modify`, `system.ec`, `system.ecsee`, `system.ecsee.modify` | Öffnet die eigene Endertruhe oder zeigt Inventar (inkl. Rüstung/Offhand) bzw. Endertruhe anderer Spieler an. |
| `/sell`, `/market` (`/markt`), `/rank` (`/ränge`), `/aktionshaus` (`/ah`) | `system.sell`, `system.market.*`, `system.rank.*`, `system.aktionshaus.*` | Öffnet das Verkaufsmenü, den dynamischen Kategorien-Markt, den Kristall-Rangmarkt bzw. das integrierte Aktionshaus. |
| `/ka`, `/kristall`, `/kristalle` & `/one-klick` | `system.kristall.admin`, `system.oneclick.admin` | Verwaltet Kristall-Guthaben (inkl. Offline-Tab-Completion) und erlaubte One-Klick-Werkzeuge. |
| `/kit set`, `/playtime [Spieler]`, `/code <Code>`, `/codetop`, `/codecreate`, `/codeconfig`, `/codedelete`, `/codereset` | `system.kit.admin`, `system.playtime.*`, `system.code.*` | Starterkit speichern, netzwerkweite Spielzeit abrufen und Belohnungscodes einlösen oder verwalten. |
| `/db [hand]`, `/news`, `/newsconfig`, `/isign`, `/monitoring` (`/performance`), `/customcmd` | `system.db.*`, `system.news.*`, `system.isign`, `system.monitoring.*`, `system.customcmd.admin` | Item-Datenbank, Buch-Neuigkeiten, Item-Signatur, TPS-/RAM-/CPU-Monitoring und eigene Befehle aus `features/create-cmds/config.yml`. |
| `/greenattack <reload\|slots <Anzahl>>` & `/slots <Anzahl>` | `system.admin` | Lädt die Hauptkonfiguration sowie alle Feature-Configs im laufenden Betrieb neu oder passt das Spielerlimit des Backend-Servers an. |

---

## Persönliches `/pvp`-System & `%pvp%`-Placeholder (TAB & PlaceholderAPI)

Die Einstellungen für `/pvp` liegen in `plugins/GreenAttack-System/features/pvp/config.yml`:

```yaml
enabled: true
prefix: false
default-pvp: false
combat-cooldown-seconds: 10

PVP:
  An:
    Text: "&a&lPVP an"
    Keep-Inventory: false
  Aus:
    Text: "&c&lPVP aus"
    Keep-Inventory: true
```

- **Funktionsweise**: Mit `/pvp` prüft das Plugin den aktuellen PvP-/Keep-Inventory-Status des Spielers und schaltet zwischen `PVP.An` und `PVP.Aus` um (gespeichert in `features/pvp/players.yml`).
- **Individuelles Keep-Inventory**: Ist `PVP.Aus` aktiv (`Keep-Inventory: true`), behält **ausschließlich dieser Spieler** beim Tod sein Inventar und seine Erfahrung, während für Spieler mit `PVP.An` (`Keep-Inventory: false`) die normalen Weltregeln gelten.
- **TAB & PlaceholderAPI**: Ist das **TAB-Plugin** installiert, registriert GreenAttack-System den Platzhalter **`%pvp%`** direkt nativ in TAB (und erneuert ihn automatisch bei `/tab reload`). Zusätzlich stehen über PlaceholderAPI `%pvp_status%`, `%pvp_keepinventory%` und `%greenattack_pvp%` bereit.

---

## Chunk-System (`features/chunks/`) & Clan-Chunks (`features/clans/chunks.yml`)

Alle Einstellungen des Chunk-Features liegen in `plugins/GreenAttack-System/features/chunks/config.yml`:
- **Getrennte Datenhaltung & Live-Bereinigung**: Einzelspieler-Chunks liegen in `features/chunks/chunks.yml`, während Clan-Chunks und Clan-Chunk-Settings getrennt in **`features/clans/chunks.yml`** gespeichert werden. Werden Einträge in einer der Dateien oder ein Clan gelöscht, bereinigt das Plugin die zugehörigen Chunks automatisch in **Overworld, Nether und End**.
- **Zusammenhängende Chunk-Gebiete**: Aneinander angrenzende Chunks desselben Besitzers bzw. Clans bilden automatisch ein zusammenhängendes Gebiet (`1..N`). Titel, eigener TP-Punkt (`/chunk tp set` / `/clan chunk tp set`), Bans sowie `pvp`-, `pve`- und `explosion`-Einstellungen gelten für das gesamte Gebiet und vererben sich auf direkt angrenzend neu geclaimte Chunks.
- **Titel & Action Bar**: Werden beim Betreten eines Gebiets sowie zuverlässig nach **Teleport**, **Server-Join/Spawnen**, **Respawn** und **Weltwechsel** angezeigt. Ackerboden (Farmland) ist in Claims vor Zertrampeln geschützt.
- **Kosten & Limits**: Über `cost.claim` (`free` oder ein Zahlenbetrag wie `250`) wird der Economy-Preis pro Chunk festgelegt; persönliche Limits lassen sich per LuckPerms-Recht `claim.claims.N` oder `claim.claims.unlimited` steuern.

---

## Clan-System & Clan-Settings-GUI

Die Clan-Konfiguration befindet sich in `plugins/GreenAttack-System/features/clans/config.yml` (wahlweise lokal per YAML oder netzwerkweit über MySQL/MariaDB):
- **Clan-Settings-GUI (`/clan` → `Settings` oder `/clanadmin settings <Clan>`)**:
  - Zeigt in der oberen Reihe Beschreibungs-Bücher (`BOOK`) für **`PvP`**, **`PvP Member`**, **`PvE`** und **`Explosion`** und direkt darunter Farbstoffe (`Grau` = `false` / deaktiviert, `Lime` = `true` / aktiviert) zum direkten Umschalten.
  - **`PvP Member`** regelt global, ob Mitglieder desselben Clans sich untereinander PvP zufügen dürfen.
- **Clan-Farben & Verläufe**: Unterstützt benannte Farben, Hex-Farben (`#RRGGBB`) sowie mehrstufige Farbverläufe (`#ff0000:#ff8800:#ffff00`) auf dem Clan-Tag (wahlweise kostenlos, für Kristalle oder Economy-Geld).
- **Clan-Homes & Clan-Tresor**: Serverübergreifende Clan-Homes (`/clan home`, `/clan sethome`, `/clan delhome`) sowie mehrseitiger gemeinsamer Clan-Tresor (`/clan tresor`, mit MySQL-Lease-Schutz gegen Duplizierung).

---

## Economy-Sicherheit & MySQL-Ausfallsicherheit

- **Verlustfreie Economy-Speicherung**: `features/economy/balances.yml` wird atomar mit `fsync`, rollierendem Backup (`balances.yml.bak`), automatischer Wiederherstellung bei beschädigter/leerer Datei und Shutdown-Flush beim `/stop` gesichert. Ein Zurücksetzen erfolgt ausschließlich explizit über `/eco reset`.
- **Netzwerkweiter `/baltop`-Abgleich**: Bei aktivierter `MySqlPlayerBridge` gleicht `/baltop` (sowie Vault & PlaceholderAPI) alle Kontostände direkt in beide Richtungen mit MySQL (`<tableBase>_money` + `mpb_player_index`) und den lokal eingeloggten Spielern ab.
- **`ResilientJdbc` für alle 7 Datenbank-Module** (`Clans`, `Codes`, `Home`, `Msg`, `MySqlPlayerBridge`, `Playtime`, `Teleport`): Merkt sich automatisch die zuletzt aufgelöste IP jedes Datenbank-Hosts (sofortiger Fallback bei kurzzeitigen DNS-Störungen wie `Temporary failure in name resolution`), wiederholt transiente Netzwerkfehler automatisch und verbindet sich nach einem Start während einer DB-Störung selbstständig im Hintergrund nach.

---

## Bauen und installieren

Voraussetzung ist ein installiertes JDK (mindestens Java 21). Im Hauptordner des Projekts baut folgender Befehl das Plugin und führt alle JUnit-5-Tests aus:

```powershell
.\gradlew.bat clean test build --no-daemon
```

Die fertige Plugin-JAR liegt anschließend unter `lib/GreenAttack-System-4.6.jar`. Nach Änderungen an Konfigurationsdateien unter `plugins/GreenAttack-System/features/<feature>/config.yml` können die Einstellungen im laufenden Betrieb mit `/greenattack reload` neu eingelesen werden.
