package com.accountapi;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.Range;

@ConfigGroup("accountapi")
public interface AccountApiConfig extends Config
{
    @Range(min = 1024, max = 65535)
    @ConfigItem(
        keyName = "port",
        name = "Server port",
        description = "TCP port the local API listens on. The 'HTTP Server' plugin uses 8080.",
        position = 0
    )
    default int port()
    {
        return 8081;
    }

    @ConfigItem(
        keyName = "lanMode",
        name = "LAN mode (allow network access)",
        description = "WARNING: exposes your account data to other devices on your network with NO authentication. "
            + "When off (recommended), only this computer (127.0.0.1) can connect.",
        warning = "LAN mode lets ANY device on your network read your live account data without a password. "
            + "Only enable this on a network you trust. Continue?",
        position = 1
    )
    default boolean lanMode()
    {
        return false;
    }

    @ConfigItem(
        keyName = "bindAddress",
        name = "Bind address (optional)",
        description = "In LAN mode, the specific local IP to listen on, e.g. 192.168.1.50. "
            + "Leave blank to listen on all network interfaces. Ignored when LAN mode is off.",
        position = 2
    )
    default String bindAddress()
    {
        return "";
    }

    @ConfigItem(
        keyName = "resolveItemNames",
        name = "Resolve item names",
        description = "Include human-readable item names in /inventory and /equipment (in addition to ids)",
        position = 3
    )
    default boolean resolveItemNames()
    {
        return true;
    }

    @ConfigItem(
        keyName = "prettyPrint",
        name = "Pretty-print JSON",
        description = "Indent JSON responses so they're easy to read in a browser",
        position = 4
    )
    default boolean prettyPrint()
    {
        return true;
    }

    @Range(min = 2, max = 126)
    @ConfigItem(
        keyName = "targetLevel",
        name = "Skill target level",
        description = "Target level used for the xpToTargetLevel / actionsToTargetLevel / timeToTargetLevel fields in /skills",
        position = 5
    )
    default int targetLevel()
    {
        return 99;
    }

    @Range(min = 1, max = 99)
    @ConfigItem(
        keyName = "hpAlertThreshold",
        name = "Low HP alert at",
        description = "/alerts lowHitpoints becomes true when your current hitpoints are at or below this",
        position = 6
    )
    default int hpAlertThreshold()
    {
        return 20;
    }

    @Range(min = 1, max = 99)
    @ConfigItem(
        keyName = "prayerAlertThreshold",
        name = "Low Prayer alert at",
        description = "/alerts lowPrayer becomes true when your current prayer points are at or below this",
        position = 7
    )
    default int prayerAlertThreshold()
    {
        return 10;
    }
}
