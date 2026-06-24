package com.accountapi;

import com.accountapi.ApiModel.ItemInfo;
import com.accountapi.ApiModel.SkillInfo;
import com.accountapi.ApiModel.Snapshot;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * A tiny loopback-only JSON API over {@code com.sun.net.httpserver}. All data comes from the latest
 * {@link Snapshot} published by the plugin, so handlers never touch the live client off-thread.
 */
@Slf4j
class HttpApiServer
{
    private final Supplier<Snapshot> snapshotSupplier;
    private final Supplier<Boolean> prettyPrint;

    private HttpServer server;

    HttpApiServer(Supplier<Snapshot> snapshotSupplier, Supplier<Boolean> prettyPrint)
    {
        this.snapshotSupplier = snapshotSupplier;
        this.prettyPrint = prettyPrint;
    }

    void start(String host, int port) throws IOException
    {
        // host is "127.0.0.1" by default (loopback only); LAN mode binds a routable/all-interfaces address.
        server = HttpServer.create(new InetSocketAddress(host, port), 0);
        server.setExecutor(Executors.newFixedThreadPool(2));

        server.createContext("/", this::handleIndex);
        server.createContext("/all", ex -> respond(ex, snapshot()));
        server.createContext("/character", ex -> respond(ex, requireLogin(ex) ? snapshot().character : null));
        server.createContext("/session", ex -> respond(ex, requireLogin(ex) ? snapshot().session : null));
        server.createContext("/alerts", ex -> respond(ex, requireLogin(ex) ? snapshot().alerts : null));
        server.createContext("/skills", this::handleSkills);
        server.createContext("/inventory", ex -> respond(ex, snapshot().inventory));
        server.createContext("/inv", ex -> respond(ex, snapshot().inventory));
        server.createContext("/equipment", ex -> respond(ex, snapshot().equipment));
        server.createContext("/equip", ex -> respond(ex, snapshot().equipment));
        server.createContext("/stats", this::handleStatsCompat);

        server.start();
        log.info("Account API listening on http://{}:{}", host, port);
    }

    void stop()
    {
        if (server != null)
        {
            server.stop(0);
            server = null;
        }
    }

    private Snapshot snapshot()
    {
        return snapshotSupplier.get();
    }

    /** Writes a 503 if not logged in; returns whether the caller may proceed. */
    private boolean requireLogin(HttpExchange ex) throws IOException
    {
        if (!snapshot().loggedIn)
        {
            writeJson(ex, 503, error("not logged in"));
            return false;
        }
        return true;
    }

    private void handleIndex(HttpExchange ex) throws IOException
    {
        // Only the bare root path — other unmatched paths fall through here too, so 404 them.
        String path = ex.getRequestURI().getPath();
        if (!path.equals("/"))
        {
            writeJson(ex, 404, error("unknown endpoint: " + path));
            return;
        }

        Map<String, String> endpoints = new LinkedHashMap<>();
        endpoints.put("/all", "Everything below in one document");
        endpoints.put("/character", "Name, combat/total level, world, account type, hp/prayer/run/spec, active prayers, location");
        endpoints.put("/session", "Login time, time logged in, current skill, overall xp/hr");
        endpoints.put("/alerts", "Derived booleans: lowHitpoints, lowPrayer (thresholds configurable)");
        endpoints.put("/skills", "Per-skill level, xp and live tracking (xp/hr, xp & actions & time to level)");
        endpoints.put("/skills/{name}", "A single skill, e.g. /skills/agility");
        endpoints.put("/inventory", "Inventory items (id, quantity, name); alias /inv");
        endpoints.put("/equipment", "Worn equipment by slot (id, quantity, name); alias /equip");
        endpoints.put("/stats", "Compatibility view matching the 'HTTP Server' plugin's /stats");

        Map<String, Object> index = new LinkedHashMap<>();
        index.put("service", "RuneLite Account API");
        index.put("loggedIn", snapshot().loggedIn);
        index.put("endpoints", endpoints);
        respond(ex, index);
    }

    private void handleSkills(HttpExchange ex) throws IOException
    {
        if (!requireLogin(ex))
        {
            return;
        }

        List<SkillInfo> skills = snapshot().skills;
        String path = ex.getRequestURI().getPath();

        // /skills/<name> selects a single skill
        String remainder = path.substring("/skills".length());
        if (remainder.startsWith("/"))
        {
            remainder = remainder.substring(1);
        }
        if (!remainder.isEmpty())
        {
            String want = remainder.toLowerCase(Locale.ROOT);
            for (SkillInfo s : skills)
            {
                if (s.skill.toLowerCase(Locale.ROOT).equals(want))
                {
                    respond(ex, s);
                    return;
                }
            }
            writeJson(ex, 404, error("unknown skill: " + remainder));
            return;
        }

        respond(ex, skills);
    }

    /** Matches the legacy "HTTP Server" plugin's /stats shape so existing tooling keeps working. */
    private void handleStatsCompat(HttpExchange ex) throws IOException
    {
        if (!requireLogin(ex))
        {
            return;
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (SkillInfo s : snapshot().skills)
        {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("stat", s.skill);
            m.put("level", s.level);
            m.put("boostedLevel", s.boostedLevel);
            m.put("xp", s.xp);
            out.add(m);
        }
        respond(ex, out);
    }

    private void respond(HttpExchange ex, Object body) throws IOException
    {
        if (body == null)
        {
            return; // a requireLogin/404 path already wrote a response
        }
        writeJson(ex, 200, body);
    }

    private void writeJson(HttpExchange ex, int status, Object body) throws IOException
    {
        byte[] bytes = gson().toJson(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody())
        {
            os.write(bytes);
        }
    }

    private Map<String, String> error(String message)
    {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("error", message);
        return m;
    }

    private Gson gson()
    {
        GsonBuilder b = new GsonBuilder().serializeNulls();
        if (prettyPrint.get())
        {
            b.setPrettyPrinting();
        }
        return b.create();
    }
}
