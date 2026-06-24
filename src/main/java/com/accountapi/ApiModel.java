package com.accountapi;

import java.util.List;

/**
 * Plain data holders that Gson serialises straight to JSON. A fresh {@link Snapshot} is built on the
 * client thread every game tick by {@link AccountApiPlugin}; the HTTP handlers only ever read the
 * latest published snapshot, so they never touch the live RuneLite client off-thread.
 */
final class ApiModel
{
    private ApiModel()
    {
    }

    /** The complete view of the account, rebuilt each tick. */
    static final class Snapshot
    {
        boolean loggedIn;
        CharacterInfo character;
        SessionInfo session;
        AlertsInfo alerts;
        List<SkillInfo> skills;
        List<ItemInfo> inventory;
        List<ItemInfo> equipment;
    }

    /** Simple derived booleans so an external display/agent doesn't have to compute thresholds. */
    static final class AlertsInfo
    {
        boolean lowHitpoints;
        boolean lowPrayer;
        int hitpointsThreshold;
        int prayerThreshold;
    }

    static final class CharacterInfo
    {
        String name;
        long sessionSeconds;         // how long logged in
        String sessionDuration;      // e.g. "1h 23m 04s"
        int combatLevel;
        int totalLevel;
        long totalExperience;
        int world;
        String accountType;
        int runEnergyPercent;
        int weightKg;
        int currentHitpoints;
        int maxHitpoints;
        int currentPrayer;
        int maxPrayer;
        int currentRunEnergy;
        int specialAttackPercent;
        List<String> activePrayers;  // prayers currently switched on
        Location location;
    }

    static final class Location
    {
        int x;
        int y;
        int plane;
        int regionId;
    }

    static final class SessionInfo
    {
        String loginTime;            // ISO-8601, null when not logged in
        long sessionSeconds;         // seconds since login
        String sessionDuration;      // e.g. "1h 23m 04s"
        String currentSkill;         // skill most recently gaining xp this session, null if none yet
        long totalXpGained;          // xp gained across all skills this session
        long overallXpPerHour;
    }

    static final class SkillInfo
    {
        String skill;
        int level;                   // real (in-game) level, max 99
        int virtualLevel;            // continues past 99 (up to 126)
        int boostedLevel;            // current boosted/drained level
        long xp;
        double levelProgressPercent; // progress through the current level (0-100)
        long xpToNextLevel;

        // --- session tracking (since login) ---
        long xpGained;
        long xpPerHour;
        Integer xpPerAction;         // xp of the most recent action (remembered across sessions), null if never seen
        Integer actionsToNextLevel;  // null when xpPerAction is unknown or skill is maxed
        Long timeToNextLevelSeconds; // null when xp/hr is 0 or skill is maxed
        String timeToNextLevel;      // formatted, null when not estimable

        // --- milestone projections (target level is configurable, default 99) ---
        int targetLevel;
        long xpToTargetLevel;        // 0 once you're at/above the target
        Integer actionsToTargetLevel;
        Long timeToTargetLevelSeconds;
        String timeToTargetLevel;
        long xpTo200m;               // remaining xp to the 200,000,000 cap
        double progressTo200mPercent;
    }

    static final class ItemInfo
    {
        int slot;
        int id;
        int quantity;
        String name;
    }
}
