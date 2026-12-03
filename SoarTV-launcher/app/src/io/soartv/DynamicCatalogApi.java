package io.soartv;

import android.content.Context;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Modular JSON catalog, search autocomplete, Settings search, and Apps directory builder for the
 * Companion Remote's Dynamic tab ({@link RemoteControlServer}).
 *
 * <p><b>Why:</b> Keeps {@link RemoteControlServer} focused on HTTP/auth transport while encapsulating Dynamic
 * payload assembly, RBAC filtering (e.g. hiding Settings actions from {@code GUEST}), lazy genre pagination,
 * and clean TMDB/Metahub poster URL resolution (Single Responsibility Principle).
 */
public final class DynamicCatalogApi {

    public static final int DEFAULT_ROW_LIMIT = 24;
    public static final int MAX_ROW_LIMIT = 60;
    public static final int MAX_SEARCH_HITS_PER_GROUP = 6;

    private DynamicCatalogApi() {}

    /**
     * Pure helper: resolves a browser-loadable HTTPS poster URL for a {@link Recs.Pick} or {@link WatchNext.Item}
     * (converting relative TMDB paths like {@code "/abc.jpg"} into {@code "https://image.tmdb.org/t/p/w342/abc.jpg"}).
     */
    public static String resolveRemotePosterUrl(String rawPoster, String rawBackdrop, String imdbId) {
        String candidate = pickFirstNonEmpty(rawPoster, rawBackdrop);
        if (!candidate.isEmpty()) {
            if (candidate.startsWith("/") && !candidate.startsWith("//")) {
                return "https://image.tmdb.org/t/p/w342" + candidate;
            }
            if (candidate.startsWith("http://") || candidate.startsWith("https://")) {
                return candidate;
            }
        }
        String imdb = imdbId != null ? imdbId.trim() : "";
        if (imdb.startsWith("tt")) {
            return "https://images.metahub.space/poster/medium/" + imdb + "/img";
        }
        return "";
    }

    /** Pure helper: resolves a Stremio deep link for a show/movie when IMDb ID or existing Stremio link is available. */
    public static String resolveStremioDeepLink(String existingLink, String kind, String imdbId) {
        if (existingLink != null && existingLink.trim().toLowerCase(Locale.ROOT).startsWith("stremio://")) {
            return existingLink.trim();
        }
        String imdb = imdbId != null ? imdbId.trim() : "";
        if (imdb.startsWith("tt")) {
            String mediaType = ("tv".equalsIgnoreCase(kind) || "series".equalsIgnoreCase(kind)) ? "series" : "movie";
            return CinemetaClient.buildStremioLink(mediaType, imdb);
        }
        return "";
    }

    /** Pure helper: clamps requested row item limit into {@code [1, MAX_ROW_LIMIT]}. */
    public static int clampRowLimit(int requested) {
        if (requested <= 0) return DEFAULT_ROW_LIMIT;
        return Math.min(MAX_ROW_LIMIT, requested);
    }

    /** Pure helper: joins Settings path IDs into {@code "a>b>c"} format used by {@code HomeView.jumpToSettingsPath}. */
    public static String encodeSettingsPath(List<String> pathIds) {
        if (pathIds == null || pathIds.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pathIds.size(); i++) {
            if (i > 0) sb.append('>');
            sb.append(pathIds.get(i));
        }
        return sb.toString();
    }

    /**
     * Pure helper: scores a case-insensitive title match ({@code 3} exact, {@code 2} starts-with,
     * {@code 1} contains, {@code 0} no match). Safe for headless JVM unit tests.
     */
    public static int scoreSearchMatch(String title, String extraKeywords, String rawQuery) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) return 0;
        String q = rawQuery.trim().toLowerCase(Locale.ROOT);
        String t = title != null ? title.trim().toLowerCase(Locale.ROOT) : "";
        if (t.equals(q)) return 3;
        if (t.startsWith(q)) return 2;
        if (t.contains(q)) return 1;
        String ex = extraKeywords != null ? extraKeywords.trim().toLowerCase(Locale.ROOT) : "";
        if (!ex.isEmpty() && ex.contains(q)) return 1;
        return 0;
    }

    /** Serializes a {@link WatchNext.Item} for the Remote Home Continue Watching carousel. */
    public static JSONObject watchItemToJson(WatchNext.Item it, int index) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("index", index);
        o.put("rowType", "continue");
        o.put("id", WatchNext.hideKey(it));
        o.put("title", it.title != null ? it.title : "");
        o.put("subtitle", WatchNext.formatContinueWatchingStatus(it));
        o.put("episodeLine", it.formatEpisodeLine());
        o.put("pkg", it.pkg != null ? it.pkg : "");
        o.put("app", it.app != null ? it.app : "");
        o.put("poster", resolveRemotePosterUrl(it.picture(), it.backdropUrl, extractImdbId(it.intent)));
        o.put("progress", it.progress());
        o.put("season", it.seasonNumber);
        o.put("episode", it.episodeNumber);
        o.put("uri", HomeView.resolveWatchingUri(it) != null ? HomeView.resolveWatchingUri(it) : "");
        o.put("kind", it.seasonNumber > 0 || it.episodeNumber > 0 ? "tv" : "movie");
        return o;
    }

    /** Serializes a {@link Recs.Pick} for Watch List, Recommended, Trending, and Genre rows. */
    public static JSONObject pickToJson(Recs.Pick p, String rowKind, int index) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("index", index);
        o.put("rowType", rowKind != null ? rowKind : "");
        o.put("key", Recs.key(p));
        o.put("tmdbId", p.id);
        o.put("imdbId", p.imdbId != null ? p.imdbId : "");
        o.put("kind", p.kind != null ? p.kind : "tv");
        o.put("title", p.title != null ? p.title : "");
        o.put("poster", resolveRemotePosterUrl(p.poster, p.backdrop, p.imdbId));
        o.put("watched", p.watched);
        o.put("onWatchlist", p.onWatchlist);
        o.put("rating", !isBlank(p.imdbScore) ? p.imdbScore : (p.rating > 0 ? String.format(Locale.US, "%.1f", p.rating) : ""));
        o.put("year", extractYear(p));
        o.put("stremioLink", resolveStremioDeepLink(p.link, p.kind, p.imdbId));
        return o;
    }

    /**
     * Builds the unified direct-execute autocomplete payload for {@code GET /api/search/suggest}.
     */
    public static JSONObject buildSearchSuggestionsJson(
            Context ctx,
            RemoteControlServer.Host host,
            String rawQuery,
            boolean includeRemoteMedia,
            RemoteAuthManager.Role role) throws JSONException {
        JSONObject out = new JSONObject();
        String q = rawQuery != null ? rawQuery.trim() : "";
        out.put("ok", true);
        out.put("query", q);
        JSONArray appsArr = new JSONArray();
        JSONArray mediaArr = new JSONArray();
        JSONArray settingsArr = new JSONArray();
        JSONArray gamesArr = new JSONArray();
        JSONArray smartArr = new JSONArray();
        JSONArray youtubeArr = new JSONArray();

        if (!q.isEmpty()) {
            // 1. Installed TV Apps
            try {
                List<HomeApps.Item> installed = host != null ? host.getAllInstalledApps() : Collections.emptyList();
                if (installed.isEmpty()) {
                    installed = loadFallbackLaunchableApps(ctx);
                }
                List<ScoredEntry<HomeApps.Item>> scoredApps = new ArrayList<>();
                for (HomeApps.Item app : installed) {
                    if (app == null || isBlank(app.label) || isBlank(app.pkg)) continue;
                    int sc = scoreSearchMatch(app.label, app.pkg, q);
                    if (sc > 0) scoredApps.add(new ScoredEntry<>(app, sc));
                }
                Collections.sort(scoredApps, (a, b) -> Integer.compare(b.score, a.score));
                for (int i = 0; i < Math.min(MAX_SEARCH_HITS_PER_GROUP, scoredApps.size()); i++) {
                    HomeApps.Item app = scoredApps.get(i).item;
                    JSONObject ao = new JSONObject();
                    ao.put("type", "app");
                    ao.put("id", app.pkg);
                    ao.put("title", app.label);
                    ao.put("subtitle", "Open App");
                    ao.put("pkg", app.pkg);
                    appsArr.put(ao);
                }
            } catch (Exception ignored) {
            }

            // 2. Settings (excluded for GUEST role per RBAC)
            if (role != RemoteAuthManager.Role.GUEST) {
                try {
                    SettingsTree.Node root = host != null ? host.getSettingsTreeRoot() : null;
                    if (root != null) {
                        List<SettingsTree.SearchMatch> hits = SettingsTree.searchNodes(root, q);
                        for (int i = 0; i < Math.min(MAX_SEARCH_HITS_PER_GROUP, hits.size()); i++) {
                            SettingsTree.SearchMatch sm = hits.get(i);
                            JSONObject so = new JSONObject();
                            so.put("type", "setting");
                            so.put("id", sm.node.id);
                            so.put("title", Ui.tr(sm.node.title));
                            so.put("subtitle", sm.breadcrumb + (isBlank(sm.node.value) ? "" : (" \u00B7 " + Ui.tr(sm.node.value))));
                            so.put("encodedPath", encodeSettingsPath(sm.pathIds));
                            so.put("rowType", sm.node.rowType == SettingsTree.RowType.TOGGLE ? "toggle" : "nav");
                            so.put("checked", sm.node.checked);
                            settingsArr.put(so);
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            // 3. PC Games (when Gaming enabled and caller is HOUSEHOLD/ADMIN)
            if (role != RemoteAuthManager.Role.GUEST && FeatureTabs.isGamingEnabled(ctx)) {
                try {
                    GamingZone.LaptopStatus cached = GamingZone.getCachedLaptopStatus(ctx);
                    List<GamingZone.GameItem> games = cached != null && cached.games != null
                            ? GamingZone.filterGames(cached.games, GamingZone.getHiddenGameIds(ctx), false)
                            : Collections.emptyList();
                    List<ScoredEntry<GamingZone.GameItem>> scoredGames = new ArrayList<>();
                    for (GamingZone.GameItem g : games) {
                        if (g == null || g.hidden || "system".equalsIgnoreCase(g.category)) continue;
                        int sc = scoreSearchMatch(g.title, g.category, q);
                        if (sc > 0) scoredGames.add(new ScoredEntry<>(g, sc));
                    }
                    Collections.sort(scoredGames, (a, b) -> Integer.compare(b.score, a.score));
                    for (int i = 0; i < Math.min(4, scoredGames.size()); i++) {
                        GamingZone.GameItem g = scoredGames.get(i).item;
                        JSONObject go = new JSONObject();
                        go.put("type", "game");
                        go.put("id", g.id);
                        go.put("title", g.title);
                        go.put("subtitle", "Launch PC Game");
                        go.put("imageUrl", g.imageUrl != null ? g.imageUrl : "");
                        gamesArr.put(go);
                    }
                } catch (Exception ignored) {
                }
            }

            // 4. Smart-Home devices & routines (when Smart-Home enabled)
            if (FeatureTabs.isSmartHomeEnabled(ctx)) {
                try {
                    SmartHomeManager shm = SmartHomeManager.get(ctx);
                    JSONArray devArr = shm.toJsonArray();
                    for (int i = 0; i < devArr.length() && smartArr.length() < 4; i++) {
                        JSONObject d = devArr.optJSONObject(i);
                        if (d == null) continue;
                        String dName = d.optString("name", "");
                        String dProto = d.optString("protocol", "");
                        if (role == RemoteAuthManager.Role.GUEST && !"WIZ_LIGHT".equalsIgnoreCase(dProto)) continue;
                        if (scoreSearchMatch(dName, dProto, q) > 0) {
                            JSONObject so = new JSONObject();
                            so.put("type", "smarthome_device");
                            so.put("id", d.optString("id", ""));
                            so.put("title", dName);
                            so.put("subtitle", d.optBoolean("isOn", false) ? "On \u00B7 Tap to toggle" : "Off \u00B7 Tap to toggle");
                            so.put("isOn", d.optBoolean("isOn", false));
                            smartArr.put(so);
                        }
                    }
                    if (role != RemoteAuthManager.Role.GUEST) {
                        String[][] routines = {
                                {"movie_time", "Movie Time", "Dim warm lights + AC", "movie cinema dim lights"},
                                {"good_night", "Good Night", "All lights off", "sleep night off lights"},
                                {"all_lights_bright", "Lights 100%", "Full brightness", "bright lights full on"}
                        };
                        for (String[] r : routines) {
                            if (smartArr.length() >= 6) break;
                            if (scoreSearchMatch(r[1], r[3], q) > 0) {
                                JSONObject ro = new JSONObject();
                                ro.put("type", "smarthome_routine");
                                ro.put("id", r[0]);
                                ro.put("title", r[1]);
                                ro.put("subtitle", r[2]);
                                smartArr.put(ro);
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            // 5. Shows & Movies (instant local Recs pool + optional Cinemeta Stremio lookup)
            Set<String> seenMedia = new HashSet<>();
            try {
                List<Recs.Pick> localPicks = host != null ? host.searchLocalMediaPicks(q, MAX_SEARCH_HITS_PER_GROUP) : Collections.emptyList();
                for (Recs.Pick p : localPicks) {
                    String dedupe = (p.title != null ? p.title.toLowerCase(Locale.ROOT) : "") + ":" + p.kind;
                    if (!seenMedia.add(dedupe)) continue;
                    JSONObject mo = new JSONObject();
                    mo.put("type", "media");
                    mo.put("id", !isBlank(p.imdbId) ? p.imdbId : Recs.key(p));
                    mo.put("tmdbId", p.id);
                    mo.put("imdbId", p.imdbId != null ? p.imdbId : "");
                    mo.put("kind", p.kind != null ? p.kind : "tv");
                    mo.put("title", p.title != null ? p.title : "");
                    mo.put("subtitle", ("tv".equals(p.kind) ? "Series" : "Movie")
                            + (!isBlank(extractYear(p)) ? (" \u00B7 " + extractYear(p)) : "") + " \u00B7 Open in Stremio");
                    mo.put("poster", resolveRemotePosterUrl(p.poster, p.backdrop, p.imdbId));
                    mo.put("stremioLink", resolveStremioDeepLink(p.link, p.kind, p.imdbId));
                    mediaArr.put(mo);
                }
            } catch (Exception ignored) {
            }

            if (includeRemoteMedia && q.length() >= 2 && mediaArr.length() < MAX_SEARCH_HITS_PER_GROUP) {
                try {
                    CinemetaClient cm = CinemetaClient.get(ctx);
                    for (String cmType : new String[]{"series", "movie"}) {
                        List<CinemetaClient.MediaItem> hits = cm.searchSync(q, cmType);
                        for (int i = 0; i < Math.min(4, hits.size()) && mediaArr.length() < MAX_SEARCH_HITS_PER_GROUP; i++) {
                            CinemetaClient.MediaItem item = hits.get(i);
                            String kind = "series".equals(cmType) ? "tv" : "movie";
                            String dedupe = item.name.toLowerCase(Locale.ROOT) + ":" + kind;
                            if (!seenMedia.add(dedupe)) continue;
                            JSONObject mo = new JSONObject();
                            mo.put("type", "media");
                            mo.put("id", item.imdbId);
                            mo.put("imdbId", item.imdbId);
                            mo.put("kind", kind);
                            mo.put("title", item.name);
                            mo.put("subtitle", ("series".equals(cmType) ? "Series" : "Movie")
                                    + (!isBlank(item.releaseInfo) ? (" \u00B7 " + item.releaseInfo) : "")
                                    + " \u00B7 Open in Stremio");
                            mo.put("poster", resolveRemotePosterUrl(item.posterUrl, item.backgroundUrl, item.imdbId));
                            mo.put("stremioLink", item.stremioDeepLink);
                            mediaArr.put(mo);
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            // 6. YouTube quick action
            JSONObject yt = new JSONObject();
            yt.put("type", "youtube");
            yt.put("id", "youtube_query:" + q);
            yt.put("title", "YouTube: " + q);
            yt.put("subtitle", "Search videos in YouTube");
            yt.put("query", q);
            youtubeArr.put(yt);
        }

        out.put("apps", appsArr);
        out.put("media", mediaArr);
        out.put("settings", settingsArr);
        out.put("games", gamesArr);
        out.put("smarthome", smartArr);
        out.put("youtube", youtubeArr);
        out.put("geminiAvailable", GeminiClient.isConfigured(ctx));
        return out;
    }

    /**
     * Builds the Settings-only browse &amp; deep/fuzzy search payload for {@code GET /api/settings/search}.
     *
     * <p>When {@code rawQuery} is empty, preserves the exact TV Settings section structure
     * ({@code TV &amp; CONNECTIVITY}, {@code SOARTV}, {@code ACCOUNTS &amp; SYSTEM}, plus {@code GET STARTED}
     * if onboarding is incomplete) inside both {@code sections[]} and section-annotated {@code results[]}.
     */
    public static JSONObject buildSettingsSearchJson(
            RemoteControlServer.Host host,
            String rawQuery) throws JSONException {
        SettingsTree.Node root = host != null ? host.getSettingsTreeRoot() : null;
        return buildSettingsSearchJsonFromRoot(root, rawQuery);
    }

    /** Pure JVM-testable section container mirroring the TV Settings left-rail sections. */
    public static final class SettingsSectionGroup {
        public final String id;
        public final String title;
        public final List<SettingsTree.Node> items;

        public SettingsSectionGroup(String id, String title, List<SettingsTree.Node> items) {
            this.id = id != null ? id : "";
            this.title = title != null ? title : "";
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
        }
    }

    /**
     * Pure JVM-testable helper: partitions top-level Settings categories into the exact section groups
     * displayed on the TV Settings rail ({@code TV & CONNECTIVITY}, {@code SOARTV}, {@code ACCOUNTS & SYSTEM},
     * plus {@code GET STARTED} when initial setup is incomplete).
     */
    public static List<SettingsSectionGroup> groupTopLevelSettingsSections(SettingsTree.Node root) {
        if (root == null) return Collections.emptyList();
        List<SettingsSectionGroup> groups = new ArrayList<>();
        String curId = "sec_general";
        String curTitle = "SETTINGS";
        List<SettingsTree.Node> curItems = null;

        for (SettingsTree.Node ch : root.children) {
            if (ch == null) continue;
            if (ch.rowType == SettingsTree.RowType.SECTION_HEADER) {
                if (curItems != null && !curItems.isEmpty()) {
                    groups.add(new SettingsSectionGroup(curId, curTitle, curItems));
                }
                curId = !isBlank(ch.id) ? ch.id : "sec_general";
                curTitle = safeUiTr(ch.title);
                curItems = new ArrayList<>();
                continue;
            }
            if (curItems == null) {
                curItems = new ArrayList<>();
            }
            curItems.add(ch);
        }
        if (curItems != null && !curItems.isEmpty()) {
            groups.add(new SettingsSectionGroup(curId, curTitle, curItems));
        }
        return groups;
    }

    /** Pure JVM-testable helper assembling grouped Settings sections and deep/fuzzy search results. */
    public static JSONObject buildSettingsSearchJsonFromRoot(
            SettingsTree.Node root,
            String rawQuery) throws JSONException {
        JSONObject out = new JSONObject();
        String q = rawQuery != null ? rawQuery.trim() : "";
        out.put("ok", true);
        out.put("query", q);
        JSONArray results = new JSONArray();
        JSONArray sections = new JSONArray();
        if (root != null) {
            List<SettingsSectionGroup> grouped = groupTopLevelSettingsSections(root);
            Map<String, String[]> topNodeSectionMap = new HashMap<>();
            for (SettingsSectionGroup grp : grouped) {
                JSONObject secObj = q.isEmpty() ? new JSONObject() : null;
                JSONArray secItems = q.isEmpty() ? new JSONArray() : null;
                if (secObj != null) {
                    secObj.put("id", grp.id);
                    secObj.put("title", grp.title);
                    secObj.put("items", secItems);
                }
                for (SettingsTree.Node ch : grp.items) {
                    topNodeSectionMap.put(ch.id, new String[]{grp.id, grp.title});
                    if (q.isEmpty()) {
                        JSONObject item = new JSONObject();
                        item.put("id", ch.id);
                        item.put("title", safeUiTr(ch.title));
                        item.put("subtitle", safeUiTr(ch.subtitle));
                        item.put("value", safeUiTr(ch.value));
                        item.put("breadcrumb", grp.title);
                        item.put("sectionId", grp.id);
                        item.put("sectionTitle", grp.title);
                        item.put("encodedPath", ch.id);
                        item.put("rowType", ch.rowType == SettingsTree.RowType.TOGGLE ? "toggle" : "nav");
                        item.put("isExternal", ch.rowType == SettingsTree.RowType.EXTERNAL);
                        item.put("hasChildren", ch.hasChildren());
                        item.put("checked", ch.checked);
                        item.put("icon", ch.icon != null ? ch.icon : "settings");
                        results.put(item);
                        secItems.put(item);
                    }
                }
                if (secObj != null && secItems.length() > 0) {
                    sections.put(secObj);
                }
            }

            if (!q.isEmpty()) {
                List<SettingsTree.SearchMatch> matches = SettingsTree.searchNodes(root, q);
                int max = Math.min(30, matches.size());
                for (int i = 0; i < max; i++) {
                    SettingsTree.SearchMatch sm = matches.get(i);
                    String topId = !sm.pathIds.isEmpty() ? sm.pathIds.get(0) : sm.node.id;
                    String[] sec = topNodeSectionMap.get(topId);
                    String secId = sec != null ? sec[0] : "";
                    String secTitle = sec != null ? sec[1] : "SETTINGS";
                    JSONObject item = new JSONObject();
                    item.put("id", sm.node.id);
                    item.put("title", safeUiTr(sm.node.title));
                    item.put("subtitle", safeUiTr(sm.node.subtitle));
                    item.put("value", safeUiTr(sm.node.value));
                    item.put("breadcrumb", sm.breadcrumb);
                    item.put("sectionId", secId);
                    item.put("sectionTitle", secTitle);
                    item.put("encodedPath", encodeSettingsPath(sm.pathIds));
                    item.put("rowType", sm.node.rowType == SettingsTree.RowType.TOGGLE ? "toggle" : "nav");
                    item.put("isExternal", sm.node.rowType == SettingsTree.RowType.EXTERNAL);
                    item.put("hasChildren", sm.node.hasChildren());
                    item.put("checked", sm.node.checked);
                    item.put("icon", sm.node.icon != null ? sm.node.icon : "settings");
                    results.put(item);
                }
            }
        }
        out.put("sections", sections);
        out.put("results", results);
        return out;
    }

    private static String safeUiTr(String text) {
        if (text == null || text.isEmpty()) return "";
        try {
            return Ui.tr(text);
        } catch (Throwable ignored) {
            return text;
        }
    }

    /**
     * Builds the full installed TV apps catalog for {@code GET /api/apps}.
     */
    public static JSONObject buildAppsCatalogJson(Context ctx, RemoteControlServer.Host host) throws JSONException {
        JSONObject out = new JSONObject();
        out.put("ok", true);
        JSONArray arr = new JSONArray();
        Set<String> shelfPkgs = new HashSet<>(HomeApps.shelfPackages(ctx));
        Set<String> hiddenPkgs = new HashSet<>(Prefs.hiddenApps());
        List<HomeApps.Item> all = host != null ? host.getAllInstalledApps() : Collections.emptyList();
        if (all.isEmpty()) {
            all = loadFallbackLaunchableApps(ctx);
        }
        PackageManager pm = ctx != null ? ctx.getPackageManager() : null;
        for (HomeApps.Item app : all) {
            if (app == null || isBlank(app.pkg) || app.kind == HomeApps.HIDDEN_APPS_TILE) continue;
            JSONObject ao = new JSONObject();
            ao.put("pkg", app.pkg);
            ao.put("label", !isBlank(app.label) ? app.label : app.pkg);
            ao.put("favorite", shelfPkgs.contains(app.pkg));
            ao.put("hidden", hiddenPkgs.contains(app.pkg) || app.isHiddenItem);
            boolean canUninstall = false;
            if (pm != null) {
                try {
                    android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(app.pkg, 0);
                    canUninstall = (ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0;
                } catch (Exception ignored) {
                }
            }
            ao.put("canUninstall", canUninstall);
            arr.put(ao);
        }
        out.put("apps", arr);
        return out;
    }

    private static List<HomeApps.Item> loadFallbackLaunchableApps(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        List<HomeApps.Item> combined = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            for (HomeApps.Item it : HomeApps.shelf(ctx, false)) {
                if (it != null && !isBlank(it.pkg) && seen.add(it.pkg)) combined.add(it);
            }
            for (HomeApps.Item it : HomeApps.others(ctx)) {
                if (it != null && !isBlank(it.pkg) && seen.add(it.pkg)) combined.add(it);
            }
        } catch (Throwable ignored) {
        }
        return combined;
    }

    private static final class ScoredEntry<T> {
        final T item;
        final int score;

        ScoredEntry(T item, int score) {
            this.item = item;
            this.score = score;
        }
    }

    private static String extractImdbId(String raw) {
        if (raw == null) return "";
        int idx = raw.indexOf("tt");
        if (idx < 0) return "";
        int end = idx + 2;
        while (end < raw.length() && Character.isDigit(raw.charAt(end))) end++;
        return (end - idx >= 7) ? raw.substring(idx, end) : "";
    }

    private static String extractYear(Recs.Pick p) {
        if (p == null) return "";
        String date = !isBlank(p.releaseDate) ? p.releaseDate : p.firstAirDate;
        if (date != null && date.length() >= 4) return date.substring(0, 4);
        return p.meta != null ? p.meta : "";
    }

    private static String pickFirstNonEmpty(String a, String b) {
        if (a != null && !a.trim().isEmpty()) return a.trim();
        if (b != null && !b.trim().isEmpty()) return b.trim();
        return "";
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
