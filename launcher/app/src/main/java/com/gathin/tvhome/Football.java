package com.gathin.tvhome;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Fixtures, live scores and results for the English Premier League and the Malaysian Super League,
 * from ESPN's public scoreboard feed (no key). Kept in memory, refreshed while Home is on screen.
 */
final class Football {
    private static final String TAG = "TvHome.Football";
    /** ESPN league code and the name shown on the card. */
    private static final String[][] LEAGUES = {{"eng.1", "EPL"}, {"mys.1", "LIGA SUPER"}};
    private static final long LIVE_REFRESH_MS = 60_000L;
    private static final long IDLE_REFRESH_MS = 10 * 60_000L;
    private static final long RETRY_MS = 60_000L;

    static final class Match {
        String league = "";
        String home;
        String away;
        int homeScore;
        int awayScore;
        /** ESPN's state: "pre" (not started), "in" (live) or "post" (finished). */
        String state = "pre";
        /** The minute while live ("67'", "HT"). */
        String detail = "";
        long startMs;
    }

    private static volatile List<Match> matches = Collections.emptyList();
    private static volatile long fetchedAt;
    private static volatile long lastTry;
    private static volatile boolean fetching;

    private Football() {}

    static List<Match> matches() {
        return matches;
    }

    private static boolean anyLive() {
        for (Match m : matches) if ("in".equals(m.state)) return true;
        return false;
    }

    /** True once, for the caller that should now run {@link #refresh()} on a background thread. */
    static synchronized boolean claim() {
        long now = System.currentTimeMillis();
        if (fetching || now - lastTry < RETRY_MS) return false;
        if (now - fetchedAt < (anyLive() ? LIVE_REFRESH_MS : IDLE_REFRESH_MS)) return false;
        fetching = true;
        lastTry = now;
        return true;
    }

    /** Fetches both leagues; keeps the old list when neither answers. Call only after {@link #claim()}. */
    static boolean refresh() {
        try {
            LocalDate today = LocalDate.now();
            String range = DateTimeFormatter.BASIC_ISO_DATE.format(today.minusDays(1)) + "-"
                    + DateTimeFormatter.BASIC_ISO_DATE.format(today.plusDays(6));
            List<Match> all = new ArrayList<>();
            boolean answered = false;
            for (String[] league : LEAGUES) {
                List<Match> part = fetch(league[0], league[1], range);
                if (part != null) {
                    all.addAll(part);
                    answered = true;
                }
            }
            if (!answered) return false;
            matches = select(all);
            fetchedAt = System.currentTimeMillis();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "refresh failed: " + e.getMessage());
            return false;
        } finally {
            fetching = false;
        }
    }

    private static List<Match> fetch(String slug, String leagueName, String range) {
        HttpURLConnection c = null;
        try {
            URL url = new URL("https://site.api.espn.com/apis/site/v2/sports/soccer/" + slug
                    + "/scoreboard?dates=" + range + "&limit=100");
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "GlassTV");
            if (c.getResponseCode() != 200) {
                Log.w(TAG, slug + " answered " + c.getResponseCode());
                return null;
            }
            JSONArray events = new JSONObject(readAll(c.getInputStream())).optJSONArray("events");
            List<Match> out = new ArrayList<>();
            if (events == null) return out;
            for (int i = 0; i < events.length(); i++) {
                Match m = parse(events.optJSONObject(i), leagueName);
                if (m != null) out.add(m);
            }
            return out;
        } catch (Exception e) {
            Log.w(TAG, slug + " failed: " + e.getMessage());
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static Match parse(JSONObject event, String leagueName) {
        if (event == null) return null;
        try {
            JSONArray comps = event.optJSONArray("competitions");
            JSONObject comp = comps != null ? comps.optJSONObject(0) : null;
            if (comp == null) return null;
            JSONArray teams = comp.optJSONArray("competitors");
            if (teams == null) return null;
            Match m = new Match();
            m.league = leagueName;
            for (int i = 0; i < teams.length(); i++) {
                JSONObject t = teams.optJSONObject(i);
                if (t == null) continue;
                JSONObject team = t.optJSONObject("team");
                String name = "";
                if (team != null) {
                    name = team.optString("shortDisplayName", "");
                    if (name.isEmpty()) name = team.optString("displayName", "");
                }
                int score = 0;
                try {
                    score = Integer.parseInt(t.optString("score", "0").trim());
                } catch (NumberFormatException ignored) {
                }
                if ("home".equals(t.optString("homeAway", ""))) {
                    m.home = name;
                    m.homeScore = score;
                } else {
                    m.away = name;
                    m.awayScore = score;
                }
            }
            if (m.home == null || m.away == null || m.home.isEmpty() || m.away.isEmpty()) return null;
            JSONObject status = comp.optJSONObject("status");
            if (status == null) status = event.optJSONObject("status");
            JSONObject type = status != null ? status.optJSONObject("type") : null;
            if (type != null) {
                m.state = type.optString("state", "pre");
                String id = type.optString("name", "").toUpperCase(Locale.ROOT);
                if (id.contains("POSTPONED") || id.contains("CANCEL") || id.contains("SUSPENDED")
                        || id.contains("ABANDON")) return null;
                m.detail = type.optString("shortDetail", "");
            }
            if ("in".equals(m.state) && status != null) {
                String clock = status.optString("displayClock", "");
                if (!clock.isEmpty()) m.detail = clock;
            }
            String date = event.optString("date", comp.optString("date", ""));
            m.startMs = OffsetDateTime.parse(date).toInstant().toEpochMilli();
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    /** Live first, then what is coming up, then the latest results. */
    private static List<Match> select(List<Match> all) {
        long now = System.currentTimeMillis();
        List<Match> live = new ArrayList<>();
        List<Match> next = new ArrayList<>();
        List<Match> done = new ArrayList<>();
        for (Match m : all) {
            if ("in".equals(m.state)) live.add(m);
            else if ("post".equals(m.state)) {
                if (now - m.startMs < 36L * 3600_000L) done.add(m);
            } else next.add(m);
        }
        Collections.sort(live, (a, b) -> Long.compare(a.startMs, b.startMs));
        Collections.sort(next, (a, b) -> Long.compare(a.startMs, b.startMs));
        Collections.sort(done, (a, b) -> Long.compare(b.startMs, a.startMs));
        List<Match> out = new ArrayList<>(live);
        for (int i = 0; i < next.size() && i < 6; i++) out.add(next.get(i));
        for (int i = 0; i < done.size() && i < 3; i++) out.add(done.get(i));
        return out;
    }

    private static String readAll(InputStream in) throws Exception {
        try (InputStream is = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }
}
