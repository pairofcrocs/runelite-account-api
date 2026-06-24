# Account API

A RuneLite plugin that exposes live information about your logged-in character over a small
**local HTTP/JSON API**. It's a superset of the community "HTTP Server" plugin: it keeps a
compatible `/stats`, `/inv` and `/equip`, and adds character info, session info, and full
per-skill XP tracking (xp/hr, xp to level, actions to level, time to level).

The server binds to **loopback only** (`127.0.0.1`) — it is never reachable from the network.

## Endpoints

Visit `http://localhost:8081/` for a live, self-documenting index. Default port is **8081**
(the old "HTTP Server" plugin uses 8080; change either one in the config if you want).

| Endpoint | Description |
|---|---|
| `/` | Self-documenting index of all endpoints |
| `/all` | Everything below in a single JSON document |
| `/character` | Name, combat/total level, total xp, world, account type, hp/prayer/run energy/spec, **active prayers**, location |
| `/session` | Login time, time logged in, current skill being trained, total xp gained, overall xp/hr |
| `/alerts` | Derived booleans for an external display/agent: `lowHitpoints`, `lowPrayer` (thresholds configurable) |
| `/skills` | Every skill with level, xp and live tracking (see below) |
| `/skills/{name}` | A single skill, e.g. `/skills/agility` |
| `/inventory` (alias `/inv`) | Inventory items: `slot`, `id`, `quantity`, `name` |
| `/equipment` (alias `/equip`) | Worn equipment by slot: `slot`, `id`, `quantity`, `name` |
| `/stats` | Compatibility view matching the old "HTTP Server" plugin's `/stats` |

When you're not logged in, `/` and `/all` still respond (`loggedIn: false`); the character/session/
skill endpoints return `503 {"error":"not logged in"}`.

### Per-skill fields (`/skills`)

```json
{
  "skill": "Agility",
  "level": 78,
  "virtualLevel": 78,
  "boostedLevel": 78,
  "xp": 1657390,
  "levelProgressPercent": 42.5,
  "xpToNextLevel": 96213,
  "xpGained": 12450,        // this session (since login)
  "xpPerHour": 41200,
  "xpPerAction": 8,         // xp of the most recent action this session
  "actionsToNextLevel": 12027,
  "timeToNextLevelSeconds": 8407,
  "timeToNextLevel": "2h 20m 07s",

  "targetLevel": 99,            // from config (default 99)
  "xpToTargetLevel": 11521091,
  "actionsToTargetLevel": 1440137,
  "timeToTargetLevelSeconds": 1006844,
  "timeToTargetLevel": "279h 40m 44s",
  "xpTo200m": 198342610,
  "progressTo200mPercent": 0.83
}
```

The `targetLevel` block projects to the configurable **Skill target level** (default 99), and the
`200m` fields track progress to the 200,000,000 xp cap. As with the next-level fields, the
`actions…`/`time…` projections are `null` until there's a known xp-per-action / live xp-per-hour.

`xpGained`, `xpPerHour` and `overallXpPerHour` are **per session** and reset when you log in.
`xpPerAction` is the size of your most recent xp drop in that skill and is **remembered across
sessions**, so `actionsToNextLevel` is populated right after login from the last time you trained
that skill (it refines as you keep training). `timeToNextLevel` needs a live xp/hr, so it only
appears once you're actively training the skill this session. Fields that can't yet be estimated
(or are irrelevant when a skill is maxed) are returned as `null` rather than omitted, so the JSON
shape is stable.

Both `/character` and `/session` include `sessionSeconds` / `sessionDuration` (how long you've been
logged in this session).

## Configuration

| Setting | Default | Description |
|---|---|---|
| Server port | 8081 | TCP port to listen on |
| LAN mode (allow network access) | off | Bind a network-reachable address so other devices can connect (see below) |
| Bind address (optional) | _(blank)_ | In LAN mode, a specific local IP to bind (e.g. `192.168.1.50`); blank = all interfaces |
| Resolve item names | on | Include human-readable names in `/inventory` and `/equipment` |
| Pretty-print JSON | on | Indent responses so they're readable in a browser |
| Skill target level | 99 | Target for the `xpToTargetLevel` / `actionsToTargetLevel` / `timeToTargetLevel` fields |
| Low HP alert at | 20 | `/alerts lowHitpoints` is true at or below this current-hp value |
| Low Prayer alert at | 10 | `/alerts lowPrayer` is true at or below this current-prayer value |

### LAN mode

By default the server binds to `127.0.0.1`, so only this computer can reach it. Turn on **LAN mode**
to bind a network-reachable address — then other devices on your network (phone, tablet, a second
PC, a stream overlay) can hit `http://<this-machine-ip>:8081/`. When you enable it the client log
prints the exact reachable URL(s).

> ⚠️ **Security:** there is no authentication. LAN mode lets *any* device on your network read your
> live account data. Only enable it on a network you trust, and prefer setting a specific **Bind
> address** over listening on all interfaces. Leave it off if in doubt.

## Building / running (macOS dev)

This repo reuses the sibling "drop rate clog" plugin's bundled dev jars via the symlinked `.deps/`
folder (which includes the macOS arm64 LWJGL natives). From this `account-api/` directory:

```sh
rm -rf build/devrun && mkdir -p build/devrun
CP_DEPS=$(ls .deps/*.jar | tr '\n' ':')
find src/main/java src/test/java -name '*.java' ! -name '._*' -print0 \
  | xargs -0 javac -encoding UTF-8 -cp "$CP_DEPS" -processorpath "$(ls .deps/lombok-*.jar)" -d build/devrun
java -ea -Xmx512m -cp "${CP_DEPS}build/devrun:src/main/resources" \
  com.accountapi.AccountApiPluginTest --developer-mode
```

The dev client auto-reads `~/.runelite/credentials.properties` for Jagex login — note it logs into
the **same account**, so it will bump any RuneLite session you already have open.

IGN: Two Crocs
