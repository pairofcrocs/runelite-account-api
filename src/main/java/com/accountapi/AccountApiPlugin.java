package com.accountapi;

import com.accountapi.ApiModel.CharacterInfo;
import com.accountapi.ApiModel.ItemInfo;
import com.accountapi.ApiModel.Location;
import com.accountapi.ApiModel.SessionInfo;
import com.accountapi.ApiModel.SkillInfo;
import com.accountapi.ApiModel.Snapshot;
import com.google.inject.Provides;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.Constants;
import net.runelite.api.Experience;
import net.runelite.api.GameState;
import net.runelite.api.InventoryID;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.Prayer;
import net.runelite.api.Skill;
import net.runelite.api.VarPlayer;
import net.runelite.api.Varbits;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.StatChanged;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;

import javax.inject.Inject;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@PluginDescriptor(
    name = "Account API",
    description = "Exposes live character, session and per-skill XP-tracking data over a local HTTP/JSON API",
    tags = {"http", "api", "json", "stats", "skills", "xp", "tracker", "character", "session"}
)
public class AccountApiPlugin extends Plugin
{
    @Inject
    private Client client;

    @Inject
    private ItemManager itemManager;

    @Inject
    private AccountApiConfig config;

    @Inject
    private ConfigManager configManager;

    private static final String CONFIG_GROUP = "accountapi";
    private static final String ACTION_XP_PREFIX = "lastActionXp_";
    private static final long MAX_SKILL_XP = 200_000_000L;

    private HttpApiServer httpServer;

    // --- session XP tracking (mutated on the client thread only) ---
    private final Map<Skill, Integer> startXp = new ConcurrentHashMap<>();
    private final Map<Skill, Integer> lastXp = new ConcurrentHashMap<>();
    // Most recent xp-per-action seen for each skill. Persisted across sessions so "actions to next
    // level" is available right after login, before you've trained the skill again this session.
    private final Map<Skill, Integer> lastActionXp = new ConcurrentHashMap<>();
    private volatile Skill currentSkill;
    private volatile Instant loginInstant;

    // The single snapshot the HTTP handlers read. Replaced wholesale each tick; never mutated in place.
    private volatile Snapshot snapshot = emptySnapshot();

    @Provides
    AccountApiConfig provideConfig(ConfigManager configManager)
    {
        return configManager.getConfig(AccountApiConfig.class);
    }

    @Override
    protected void startUp() throws Exception
    {
        loadRememberedActionXp();
        startServer();
    }

    @Override
    protected void shutDown()
    {
        saveRememberedActionXp();
        stopServer();
        resetTracking();
        snapshot = emptySnapshot();
    }

    /** Load the per-skill xp-per-action remembered from previous sessions. */
    private void loadRememberedActionXp()
    {
        for (Skill skill : trackedSkills())
        {
            String raw = configManager.getConfiguration(CONFIG_GROUP, ACTION_XP_PREFIX + skill.name());
            if (raw != null)
            {
                try
                {
                    lastActionXp.put(skill, Integer.parseInt(raw));
                }
                catch (NumberFormatException ignored)
                {
                    // ignore malformed stored value
                }
            }
        }
    }

    /** Persist the latest per-skill xp-per-action so it survives a relog/restart. */
    private void saveRememberedActionXp()
    {
        for (Map.Entry<Skill, Integer> e : lastActionXp.entrySet())
        {
            configManager.setConfiguration(CONFIG_GROUP, ACTION_XP_PREFIX + e.getKey().name(), e.getValue());
        }
    }

    private void startServer()
    {
        stopServer();
        int port = config.port();
        String host = resolveBindHost();
        httpServer = new HttpApiServer(() -> snapshot, () -> config.prettyPrint());
        try
        {
            httpServer.start(host, port);
            if (config.lanMode())
            {
                log.info("Account API in LAN mode — reachable on your network at: {}", lanUrls(port));
            }
        }
        catch (IOException e)
        {
            log.warn("Account API could not bind to {}:{} (port in use, or bind address not on this machine?)",
                host, port, e);
            httpServer = null;
        }
    }

    /** Loopback unless LAN mode is on; then a specific IP if given, otherwise all interfaces. */
    private String resolveBindHost()
    {
        if (!config.lanMode())
        {
            return "127.0.0.1";
        }
        String addr = config.bindAddress() == null ? "" : config.bindAddress().trim();
        return addr.isEmpty() ? "0.0.0.0" : addr;
    }

    private void stopServer()
    {
        if (httpServer != null)
        {
            httpServer.stop();
            httpServer = null;
        }
    }

    @Subscribe
    public void onConfigChanged(net.runelite.client.events.ConfigChanged e)
    {
        if (!e.getGroup().equals("accountapi"))
        {
            return;
        }
        switch (e.getKey())
        {
            case "port":
            case "lanMode":
            case "bindAddress":
                startServer();
                break;
            default:
                break;
        }
    }

    /** Best-effort list of this machine's site-local IPs, for a friendly "connect here" log line. */
    private static String lanUrls(int port)
    {
        List<String> urls = new ArrayList<>();
        try
        {
            java.util.Enumeration<java.net.NetworkInterface> ifaces = java.net.NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements())
            {
                java.net.NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback())
                {
                    continue;
                }
                java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements())
                {
                    java.net.InetAddress a = addrs.nextElement();
                    if (a instanceof java.net.Inet4Address && a.isSiteLocalAddress())
                    {
                        urls.add("http://" + a.getHostAddress() + ":" + port + "/");
                    }
                }
            }
        }
        catch (Exception ignored)
        {
            // best-effort only
        }
        return urls.isEmpty() ? "http://<this-machine-ip>:" + port + "/" : String.join(", ", urls);
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged e)
    {
        GameState state = e.getGameState();
        if (state == GameState.LOGGED_IN)
        {
            if (loginInstant == null)
            {
                loginInstant = Instant.now();
            }
        }
        else if (state == GameState.LOGIN_SCREEN)
        {
            saveRememberedActionXp();
            resetTracking();
            snapshot = emptySnapshot();
        }
    }

    @Subscribe
    public void onStatChanged(StatChanged e)
    {
        Skill skill = e.getSkill();
        int xp = e.getXp();

        // The first time we see a skill after a (re)login is the session baseline. RuneLite fires a
        // StatChanged for every skill at login with its authoritative xp, so this is reliable —
        // unlike reading getSkillExperience() on the first tick, when skill data isn't loaded yet.
        startXp.putIfAbsent(skill, xp);

        Integer prev = lastXp.get(skill);
        if (prev != null && xp > prev)
        {
            lastActionXp.put(skill, xp - prev);
            currentSkill = skill;
        }
        lastXp.put(skill, xp);
    }

    @Subscribe
    public void onGameTick(GameTick tick)
    {
        if (client.getGameState() != GameState.LOGGED_IN)
        {
            return;
        }

        snapshot = buildSnapshot();
    }

    private void resetTracking()
    {
        startXp.clear();
        lastXp.clear();
        // lastActionXp is intentionally NOT cleared — it's remembered across sessions.
        currentSkill = null;
        loginInstant = null;
    }

    // --- snapshot construction (client thread) ---

    private Snapshot buildSnapshot()
    {
        Snapshot s = new Snapshot();
        s.loggedIn = true;

        long elapsedSeconds = loginInstant == null ? 0 : Duration.between(loginInstant, Instant.now()).getSeconds();
        double elapsedHours = elapsedSeconds / 3600.0;

        s.skills = buildSkills(elapsedHours);
        s.character = buildCharacter(s.skills, elapsedSeconds);
        s.session = buildSession(s.skills, elapsedSeconds, elapsedHours);
        s.alerts = buildAlerts(s.character);
        s.inventory = buildItems(InventoryID.INVENTORY);
        s.equipment = buildItems(InventoryID.EQUIPMENT);
        return s;
    }

    private List<SkillInfo> buildSkills(double elapsedHours)
    {
        List<SkillInfo> out = new ArrayList<>();
        for (Skill skill : trackedSkills())
        {
            SkillInfo si = new SkillInfo();
            si.skill = skill.getName();

            int xp = client.getSkillExperience(skill);
            si.xp = xp;
            si.level = client.getRealSkillLevel(skill);
            si.boostedLevel = client.getBoostedSkillLevel(skill);
            si.virtualLevel = Experience.getLevelForXp(xp);

            if (si.virtualLevel >= Experience.MAX_VIRT_LEVEL)
            {
                si.levelProgressPercent = 100.0;
                si.xpToNextLevel = 0;
            }
            else
            {
                long curLevelXp = Experience.getXpForLevel(si.virtualLevel);
                long nextLevelXp = Experience.getXpForLevel(si.virtualLevel + 1);
                si.xpToNextLevel = nextLevelXp - xp;
                long span = nextLevelXp - curLevelXp;
                si.levelProgressPercent = span <= 0 ? 100.0
                    : round2((xp - curLevelXp) * 100.0 / span);
            }

            Integer start = startXp.get(skill);
            long gained = start == null ? 0 : Math.max(0, xp - start);
            si.xpGained = gained;
            si.xpPerHour = elapsedHours > 0 ? Math.round(gained / elapsedHours) : 0;

            Integer perAction = lastActionXp.get(skill);
            si.xpPerAction = perAction;

            if (si.xpToNextLevel > 0)
            {
                si.actionsToNextLevel = actionsFor(si.xpToNextLevel, perAction);
                si.timeToNextLevelSeconds = secondsFor(si.xpToNextLevel, si.xpPerHour);
                si.timeToNextLevel = si.timeToNextLevelSeconds == null ? null
                    : formatDuration(si.timeToNextLevelSeconds);
            }

            // --- milestone projections ---
            int target = config.targetLevel();
            si.targetLevel = target;
            long targetXp = target <= Experience.MAX_VIRT_LEVEL ? Experience.getXpForLevel(target) : MAX_SKILL_XP;
            si.xpToTargetLevel = Math.max(0, targetXp - xp);
            if (si.xpToTargetLevel > 0)
            {
                si.actionsToTargetLevel = actionsFor(si.xpToTargetLevel, perAction);
                si.timeToTargetLevelSeconds = secondsFor(si.xpToTargetLevel, si.xpPerHour);
                si.timeToTargetLevel = si.timeToTargetLevelSeconds == null ? null
                    : formatDuration(si.timeToTargetLevelSeconds);
            }

            si.xpTo200m = Math.max(0, MAX_SKILL_XP - xp);
            si.progressTo200mPercent = round2(xp * 100.0 / MAX_SKILL_XP);

            out.add(si);
        }
        return out;
    }

    private CharacterInfo buildCharacter(List<SkillInfo> skills, long elapsedSeconds)
    {
        CharacterInfo c = new CharacterInfo();
        c.sessionSeconds = elapsedSeconds;
        c.sessionDuration = formatDuration(elapsedSeconds);
        Player local = client.getLocalPlayer();
        c.name = local == null ? null : local.getName();
        c.combatLevel = local == null ? 0 : local.getCombatLevel();
        c.world = client.getWorld();

        int totalLevel = 0;
        long totalXp = 0;
        for (SkillInfo si : skills)
        {
            totalLevel += si.level;
            totalXp += si.xp;
        }
        c.totalLevel = totalLevel;
        c.totalExperience = totalXp;

        c.accountType = accountType(client.getVarbitValue(Varbits.ACCOUNT_TYPE));
        // getEnergy() is in 1/100ths of a percent (0-10000)
        c.currentRunEnergy = client.getEnergy();
        c.runEnergyPercent = Math.round(c.currentRunEnergy / 100f);
        c.weightKg = client.getWeight();
        c.currentHitpoints = client.getBoostedSkillLevel(Skill.HITPOINTS);
        c.maxHitpoints = client.getRealSkillLevel(Skill.HITPOINTS);
        c.currentPrayer = client.getBoostedSkillLevel(Skill.PRAYER);
        c.maxPrayer = client.getRealSkillLevel(Skill.PRAYER);
        c.specialAttackPercent = client.getVarpValue(VarPlayer.SPECIAL_ATTACK_PERCENT) / 10;
        c.activePrayers = activePrayers();

        if (local != null && local.getWorldLocation() != null)
        {
            WorldPoint wp = local.getWorldLocation();
            Location loc = new Location();
            loc.x = wp.getX();
            loc.y = wp.getY();
            loc.plane = wp.getPlane();
            loc.regionId = wp.getRegionID();
            c.location = loc;
        }
        return c;
    }

    private SessionInfo buildSession(List<SkillInfo> skills, long elapsedSeconds, double elapsedHours)
    {
        SessionInfo si = new SessionInfo();
        if (loginInstant != null)
        {
            si.loginTime = DateTimeFormatter.ISO_INSTANT.format(loginInstant.atZone(ZoneId.systemDefault()).toInstant());
        }
        si.sessionSeconds = elapsedSeconds;
        si.sessionDuration = formatDuration(elapsedSeconds);
        si.currentSkill = currentSkill == null ? null : currentSkill.getName();

        long totalGained = 0;
        for (SkillInfo s : skills)
        {
            totalGained += s.xpGained;
        }
        si.totalXpGained = totalGained;
        si.overallXpPerHour = elapsedHours > 0 ? Math.round(totalGained / elapsedHours) : 0;
        return si;
    }

    private ApiModel.AlertsInfo buildAlerts(CharacterInfo character)
    {
        ApiModel.AlertsInfo a = new ApiModel.AlertsInfo();
        a.hitpointsThreshold = config.hpAlertThreshold();
        a.prayerThreshold = config.prayerAlertThreshold();
        a.lowHitpoints = character.currentHitpoints <= a.hitpointsThreshold;
        a.lowPrayer = character.currentPrayer <= a.prayerThreshold;
        return a;
    }

    /** Names of prayers currently switched on, prettified (e.g. "Protect from Magic"). */
    private List<String> activePrayers()
    {
        List<String> on = new ArrayList<>();
        for (Prayer prayer : Prayer.values())
        {
            if (client.isPrayerActive(prayer))
            {
                on.add(prettifyEnum(prayer.name()));
            }
        }
        return on;
    }

    private static Integer actionsFor(long xpRemaining, Integer xpPerAction)
    {
        if (xpPerAction == null || xpPerAction <= 0 || xpRemaining <= 0)
        {
            return null;
        }
        return (int) Math.ceil(xpRemaining / (double) xpPerAction);
    }

    private static Long secondsFor(long xpRemaining, long xpPerHour)
    {
        if (xpPerHour <= 0 || xpRemaining <= 0)
        {
            return null;
        }
        return Math.round(xpRemaining / (double) xpPerHour * 3600.0);
    }

    private static String prettifyEnum(String name)
    {
        String[] parts = name.toLowerCase(java.util.Locale.ROOT).split("_");
        StringBuilder sb = new StringBuilder();
        for (String p : parts)
        {
            if (p.isEmpty())
            {
                continue;
            }
            if (sb.length() > 0)
            {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
        }
        return sb.toString();
    }

    private List<ItemInfo> buildItems(InventoryID containerId)
    {
        List<ItemInfo> out = new ArrayList<>();
        ItemContainer container = client.getItemContainer(containerId);
        if (container == null)
        {
            return out;
        }
        boolean resolveNames = config.resolveItemNames();
        Item[] items = container.getItems();
        for (int slot = 0; slot < items.length; slot++)
        {
            Item item = items[slot];
            if (item == null || item.getId() < 0 || item.getQuantity() <= 0)
            {
                continue;
            }
            ItemInfo info = new ItemInfo();
            info.slot = slot;
            info.id = item.getId();
            info.quantity = item.getQuantity();
            if (resolveNames)
            {
                info.name = itemManager.getItemComposition(item.getId()).getName();
            }
            out.add(info);
        }
        return out;
    }

    private static Iterable<Skill> trackedSkills()
    {
        List<Skill> skills = new ArrayList<>();
        for (Skill s : Skill.values())
        {
            // Older API versions include a pseudo "OVERALL" entry; skip it if present.
            if (!"OVERALL".equalsIgnoreCase(s.name()))
            {
                skills.add(s);
            }
        }
        return skills;
    }

    private static String accountType(int varbit)
    {
        switch (varbit)
        {
            case 0:  return "Normal";
            case 1:  return "Ironman";
            case 2:  return "Ultimate Ironman";
            case 3:  return "Hardcore Ironman";
            case 4:  return "Group Ironman";
            case 5:  return "Hardcore Group Ironman";
            case 6:  return "Unranked Group Ironman";
            default: return "Unknown (" + varbit + ")";
        }
    }

    private static double round2(double v)
    {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String formatDuration(long seconds)
    {
        if (seconds <= 0)
        {
            return "0s";
        }
        long h = seconds / 3600;
        long m = (seconds % 3600) / 60;
        long s = seconds % 60;
        StringBuilder sb = new StringBuilder();
        if (h > 0)
        {
            sb.append(h).append("h ");
        }
        if (h > 0 || m > 0)
        {
            sb.append(String.format(h > 0 ? "%02dm " : "%dm ", m));
        }
        sb.append(String.format((h > 0 || m > 0) ? "%02ds" : "%ds", s));
        return sb.toString();
    }

    private static Snapshot emptySnapshot()
    {
        Snapshot s = new Snapshot();
        s.loggedIn = false;
        return s;
    }
}
