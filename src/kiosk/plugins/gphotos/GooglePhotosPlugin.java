// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

import java.io.IOException;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import me.jxl.kiosk.plugins.KioskPlugin;
import me.jxl.kiosk.plugins.PluginHost;

/**
 * A stock screensaver mode that shows photos from shared albums on Google Photos, OneDrive, iCloud, Dropbox, Amazon
 * Photos, Flickr, Nextcloud and Synology Photos. Callbacks only
 * record state and hand work to one worker thread, which loads albums and downloads photos without
 * holding up KS's three-second callback deadline.
 */
public final class GooglePhotosPlugin implements KioskPlugin {
    static final String KEY = "photos";
    static final String TITLE = "Shared Albums";
    // The screensaver.view value while this renderer is on screen.
    static final String MODE = "plugin:google-photos-screensaver:" + KEY;
    private static final String UNKNOWN = "?";
    private static final long MINUTE = 60_000L;
    /** Photos within this share of square suit either screen orientation. */
    static final double SQUARE = 0.05;

    // Setting options, as declared in the manifest.
    static final String FIT_FILL = "Fill screen (crop)";
    static final String FIT_BLUR = "Whole photo, blurred background";
    static final String FIT_PLAIN = "Whole photo, plain background";
    static final String REDUCE_QUALITY = "Reduce quality (keep resolution)";
    static final String DATE_MONTH = "Month and year";
    static final String DATE_FULL = "Full date";
    static final String ORDER_ALBUM = "Album order";
    static final String ORDER_MONTH = "Shuffle, weighted to this month";
    static final String PAIR_RANDOM = "Random";
    static final String VIEW_KEY = "photo-viewer";
    static final String SWIPE = "swipeScreensaver";
    static final String REVIEW_LIST = "reviewList";
    /** A second tap on the same photo within this long is taken as the same thumbs down. */
    private static final long REPEAT_MS = 10_000L;
    static final String CLOCK_12 = "12 hour";
    static final String CLOCK_24 = "24 hour";
    private static final String ENTITY_EVENT = "ks.ha.entity.";
    private static final java.util.regex.Pattern ENTITY_ID = java.util.regex.Pattern.compile("[a-z0-9_]+\\.[a-z0-9_]+");

    /** The validated settings that matter to the worker. */
    static final class Config {
        final String links;
        final long refreshMs;
        /** Play Google Photos videos, muted until the speaker button is tapped. Native renderer only. */
        final boolean videos;
        /** The Home Assistant to-do list a thumbs down adds to, or empty for no button. Native renderer only. */
        final String reviewList;
        /** Show where a photo was taken above the date, unless it is one of the home cities. Native renderer only. */
        final boolean location;
        final String homeCity;
        /** Show only photos whose orientation matches the screen's. */
        final boolean matchOrientation;
        final long intervalMs;
        final boolean shuffle;
        /** How much more likely a photo taken in the current month is to come next, or 1 for a plain shuffle. */
        final double monthWeight;
        final boolean crossfade;
        final double fadeSeconds;
        final boolean zoom;
        final double zoomAmount;
        final Slides.Fit horizontalFit;
        final Slides.Fit verticalFit;
        /** Largest share of a photo that Fill may crop away, 0 to 1. */
        final double cropLimit;
        final int focusY;
        final String background;
        final String date;
        final int maxSize;
        final boolean reduceQuality;
        /** Show two vertical photos side by side on a landscape screen. Native renderer only. */
        final boolean pairPortraits;
        /** Pair a vertical photo with the one taken closest in time, rather than the next one in the shuffle. */
        final boolean pairByDate;
        /** Color of the line between paired photos. */
        final String divider;

        Config(Map<String, Object> settings) {
            links = String.join(" ", Album.links(string(settings.get("albumLinks"), "")));
            refreshMs = Math.round(number(settings.get("refreshHours"), 6, 1, 168) * 60 * MINUTE);
            videos = Boolean.TRUE.equals(settings.get("playVideos"));
            reviewList = todoList(settings);
            location = Boolean.TRUE.equals(settings.get("showLocation"));
            homeCity = string(settings.get("homeCity"), "").trim();
            matchOrientation = Boolean.TRUE.equals(settings.get("matchOrientation"));
            intervalMs = Math.round(number(settings.get("interval"), 30, 5, 3600) * 1000);
            Object order = settings.get("order");
            shuffle = !ORDER_ALBUM.equals(order);
            monthWeight = ORDER_MONTH.equals(order) ? number(settings.get("monthWeight"), 5, 1, 50) : 1;
            crossfade = !"Cut".equals(settings.get("transition"));
            fadeSeconds = number(settings.get("fadeSeconds"), 1.5, 0.5, 10);
            zoom = Boolean.TRUE.equals(settings.get("zoom"));
            zoomAmount = number(settings.get("zoomAmount"), 10, 1, 50) / 100;
            horizontalFit = fit(settings.get("horizontalFit"), Slides.Fit.FILL);
            verticalFit = fit(settings.get("verticalFit"), Slides.Fit.BLUR);
            cropLimit = number(settings.get("cropLimit"), 30, 0, 100) / 100;
            Object focus = settings.get("cropFocus");
            focusY = "Top".equals(focus) ? 0 : "Upper part".equals(focus) ? 30 : 50;
            background = string(settings.get("backgroundColor"), "#000000");
            Object dates = settings.get("dateCaption");
            date = DATE_MONTH.equals(dates) || DATE_FULL.equals(dates) ? (String) dates : "";
            maxSize = "1280 px".equals(settings.get("maxSize")) ? 1280 : "2560 px".equals(settings.get("maxSize")) ? 2560 : 1920;
            reduceQuality = REDUCE_QUALITY.equals(settings.get("oversize"));
            pairPortraits = !Boolean.FALSE.equals(settings.get("pairPortraits"));
            pairByDate = !PAIR_RANDOM.equals(settings.get("pairBy"));
            divider = string(settings.get("pairLineColor"), "#FFFFFF");
        }

        Slides.Style style() {
            return new Slides.Style(crossfade, fadeSeconds, zoom, zoomAmount, intervalMs / 1000.0, focusY, background);
        }

        /** Settings that change how photos are downloaded, so a prefetched photo can be reused. */
        String sizing() {
            return horizontalFit + "|" + verticalFit + "|" + cropLimit + "|" + crossfade + "|" + maxSize + "|" + reduceQuality + "|" + pairPortraits;
        }

        private String key() {
            return links + "|" + videos + "|" + reviewList + "|" + location + "|" + homeCity + "|" + refreshMs + "|" + matchOrientation + "|" + intervalMs + "|" + shuffle + "|" + monthWeight + "|" + fadeSeconds + "|" + zoom + "|"
                + zoomAmount + "|" + focusY + "|" + background + "|" + pairByDate + "|" + divider + "|" + date + "|" + sizing();
        }

        @Override public boolean equals(Object other) { return other instanceof Config && key().equals(((Config) other).key()); }

        @Override public int hashCode() { return key().hashCode(); }

        private static Slides.Fit fit(Object value, Slides.Fit fallback) {
            if (FIT_FILL.equals(value)) return Slides.Fit.FILL;
            if (FIT_BLUR.equals(value)) return Slides.Fit.BLUR;
            if (FIT_PLAIN.equals(value)) return Slides.Fit.PLAIN;
            return fallback;
        }

        private static String string(Object value, String fallback) { return value instanceof String ? (String) value : fallback; }

        private static double number(Object value, double fallback, double min, double max) {
            double n = value instanceof Number ? ((Number) value).doubleValue() : fallback;
            return Double.isFinite(n) ? Math.max(min, Math.min(max, n)) : fallback;
        }
    }

    private final Http http;
    private final Sources sources;
    private final Places places;
    private final Random random = new Random();

    // Shared between callbacks and the worker.
    private volatile PluginHost host;
    private volatile Config config;
    private volatile boolean active;
    private volatile boolean screensaverActive;
    private volatile String view = UNKNOWN;
    private volatile boolean screenOn = true;
    private volatile int screenWidth;
    private volatile int screenHeight;
    /** Whether the slideshow view was last laid out landscape, or null before it has a size. */
    private volatile Boolean drawnLandscape;
    private volatile boolean stopped;
    private volatile boolean showing;
    /** How many photo viewers are open, which keeps the slideshow running outside the screensaver. */
    private volatile int viewers;
    /** Set by Previous, and used up by the next photo change. */
    private volatile boolean backRequested;
    /** Photos shown before the current one, and ones stepped back over. Worker thread only. */
    private final java.util.ArrayDeque<Album.Photo> history = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<Album.Photo> forward = new java.util.ArrayDeque<>();
    private static final int HISTORY = 30;
    private ScheduledExecutorService worker;
    private ScheduledFuture<?> pending;
    private int generation;

    // Worker thread only.
    private String loadedLinks;
    private boolean loadedVideos;
    private long loadedAt;
    private List<Album.Photo> photos = Collections.emptyList();
    private final List<Integer> bag = new ArrayList<>();
    /** What the bag was shuffled for: the weight and month. A change empties it so the next round fits. */
    private String bagFor;
    private int position = -1;
    private String lastPhotoId;
    private Slides.Frame shown;
    /** The video slide whose time was restarted when it began to play. */
    private Slides.Frame timed;
    /** The video slide playing with sound, which stays until it ends, and the latest it may stay. Worker thread. */
    private Slides.Frame held;
    private long heldUntil;
    private long shownAt;
    private Album.Photo prefetchedPhoto;
    private Slides.Frame prefetched;
    private String prefetchedSizing;
    private String lastDocument;
    /** The album part of the status line, and the full line last shown, so pairing news can be added to it. */
    private String shownStatus;
    private int failures;

    // The clock and weather. Callbacks and the worker both touch them, so they are guarded by hudLock.
    private final Object hudLock = new Object();
    private int clockFormat;
    private String unitChoice = Weather.SAME_UNIT;
    /** The weather entity being followed, or empty, and the latest snapshot of it. */
    private String followed = "";
    private Map<String, Object> weatherState;
    private volatile String hudNote = "";
    // The last album status, so the weather line can be refreshed without waiting for the next album update.
    private volatile String albumStatus;
    private volatile boolean albumStatusError;

    private final Native.Decoder decoder;
    /** The native screensaver's scenes. Used only when Kiosk Satellite accepted the native renderer. */
    private final Native.Screen screen = new Native.Screen();
    /** True when Kiosk Satellite draws the native screensaver, false for the HTML pages of older versions. */
    private volatile boolean nativeMode;
    /** When each photo was last sent to the review list. */
    private final Map<String, Long> sent = new java.util.concurrent.ConcurrentHashMap<>();
    /** Why the last thumbs down did not reach the list, or empty. */
    private volatile String reviewNote = "";
    /** Whether the native screensaver was last published with swipes. */
    private boolean swiping;
    /** Whether the native screensaver was last published with previous and next buttons. */
    private boolean screensaverButtons;
    /** Whether it was last published with thumbs down buttons. */
    private boolean reviewing;
    /** Whether it was last published with videos on, whose speaker button needs touches. */
    private boolean playingVideos;

    private final PhotoView.Controls controls = new PhotoView.Controls() {
        @Override public void next() { schedule(0, true); }
        @Override public void previous() { backRequested = true; schedule(0, true); }
        @Override public void thumbsDown(Album.Photo photo) { GooglePhotosPlugin.this.thumbsDown(photo); }
        @Override public void viewing(boolean open) { viewers = Math.max(0, viewers + (open ? 1 : -1)); update(); }
    };

    public GooglePhotosPlugin() { this(new Http.Default(), new AndroidShrinker(), new AndroidDecoder()); }

    GooglePhotosPlugin(Http http) { this(http, new AndroidShrinker(), new AndroidDecoder()); }

    GooglePhotosPlugin(Http http, Shrinker shrinker) { this(http, shrinker, new AndroidDecoder()); }

    GooglePhotosPlugin(Http http, Shrinker shrinker, Native.Decoder decoder) {
        this.http = http;
        this.sources = new Sources(http, shrinker);
        this.places = new Places(http);
        this.decoder = decoder;
    }

    @Override
    public void start(PluginHost host, Map<String, Object> settings) {
        this.host = host;
        stopped = false;
        worker = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "google-photos-screensaver");
            thread.setDaemon(true);
            return thread;
        });
        try {
            host.subscribe("screensaver.state");
            host.subscribe("screensaver.view");
            host.subscribe("screen.state");
            host.executeCommand("isScreensaverActive", Collections.<String, Object>emptyMap(), (ok, data, error) -> {
                if (ok) { screensaverActive = Boolean.TRUE.equals(data); update(); }
            });
            readScreen(host);
        } catch (RuntimeException unavailable) {
            // Without state events the slideshow simply keeps cycling.
            host.log("Screensaver state unavailable: " + unavailable.getMessage());
            active = true;
        }
        // Kiosk Satellite 2026.10.35 and later draw a native view, with no page size limit. Older versions refuse it,
        // and the plugin falls back to HTML pages. Either way the mode is listed right away under the same key.
        screensaverButtons = wantsButtons(settings);
        swiping = wantsSwipe(settings);
        reviewing = !todoList(settings).isEmpty();
        playingVideos = wantsVideos(settings);
        publishNative(host);
        // Kiosk Satellite 2026.12.29 and later can also show the photos as a full-screen view.
        try {
            host.registerView(VIEW_KEY, new PhotoView.Factory(screen, controls));
        } catch (UnsupportedOperationException | LinkageError olderHost) {
            // The screensaver still works without the view.
        }
        // The view's own size is what is really drawn, so a change of orientation there replaces a pair at once.
        screen.onResize(() -> {
            int[] size = screenSize();
            Boolean landscape = size[0] > 0 && size[1] > 0 ? size[0] > size[1] : null;
            if (!java.util.Objects.equals(landscape, drawnLandscape)) {
                drawnLandscape = landscape;
                schedule(0, false);
            }
        });
        screen.onNote(host::log);
        screen.onPlaying(this::videoPlaying);
        screen.onSound(new Native.Screen.SoundListener() {
            @Override public void unmuted(Native.Picture picture, long durationMs) { holdFor(picture, durationMs); }
            @Override public void muted(Native.Picture picture) { release(picture, false); }
            @Override public void ended(Native.Picture picture) { release(picture, true); }
        });
        message("Loading photos...", null);
        configure(settings);
    }

    private static String todoList(Map<String, Object> settings) {
        String id = entityId(settings.get(REVIEW_LIST));
        return id.startsWith("todo.") ? id : "";
    }

    private static boolean wantsButtons(Map<String, Object> settings) {
        return Boolean.TRUE.equals(settings.get("screensaverButtons"));
    }

    private static boolean wantsSwipe(Map<String, Object> settings) {
        return Boolean.TRUE.equals(settings.get(SWIPE));
    }

    private static boolean wantsVideos(Map<String, Object> settings) {
        return Boolean.TRUE.equals(settings.get("playVideos"));
    }

    /**
     * Publishes the native screensaver with whatever of buttons, swipes, thumbs down and videos is chosen. With any of them it
     * keeps its touches, so Kiosk Satellite closes it on a double tap. One without touch screensavers gets the plain
     * one, and one without native screensavers is left to the HTML pages.
     */
    private void publishNative(PluginHost host) {
        SlideshowView.Factory plain = new SlideshowView.Factory(screen,
                () -> { if (swiping) controls.next(); }, () -> { if (swiping) controls.previous(); }, this::thumbsDown);
        if (screensaverButtons || swiping || reviewing || playingVideos) {
            try {
                host.publishScreensaverView(KEY, TITLE, screensaverButtons
                        ? new PhotoView.Screensaver(screen, controls)
                        : plain, true);
                nativeMode = true;
                return;
            } catch (UnsupportedOperationException | LinkageError olderHost) {
                host.log("Touch on the screensaver needs a newer Kiosk Satellite.");
            }
        }
        try {
            host.publishScreensaverView(KEY, TITLE, plain);
            nativeMode = true;
        } catch (UnsupportedOperationException | LinkageError olderHost) {
            nativeMode = false;
        }
    }

    /**
     * Adds the photo to the Home Assistant to-do list for a later look, then moves on. The photo stays on screen if
     * Home Assistant did not take it, so a thumbs down is never lost silently.
     */
    void thumbsDown(Album.Photo photo) {
        Config c = config;
        if (c == null || c.reviewList.isEmpty() || stopped) return;
        String key = c.reviewList + "|" + photo.id;
        Long last = sent.get(key);
        if (last != null && now() - last < REPEAT_MS) return;
        sent.put(key, now());
        screen.feedback(photo.id, Native.Feedback.State.SENDING);
        addToList(c.reviewList, photo, key, true);
    }

    private void addToList(String list, Album.Photo photo, String key, boolean describe) {
        PluginHost h = host;
        if (h == null) return;
        String name = itemName(photo);
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        // A list without descriptions gets the link in the name.
        data.put("item", describe || photo.page.isEmpty() ? name : name + " " + photo.page);
        if (describe && !photo.page.isEmpty()) data.put("description", photo.page);
        Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("type", "call_service");
        message.put("domain", "todo");
        message.put("service", "add_item");
        message.put("service_data", data);
        message.put("target", Collections.singletonMap("entity_id", list));
        try {
            h.haCall(message, (ok, result, error) -> {
                String why = String.valueOf(error);
                if (ok) added(photo);
                else if (describe && (why.contains("description") || why.contains("support"))) {
                    addToList(list, photo, key, false);
                } else notAdded(photo, key, why);
            });
        } catch (RuntimeException unavailable) {
            notAdded(photo, key, unavailable.getMessage());
        }
    }

    private void added(Album.Photo photo) {
        screen.feedback(photo.id, Native.Feedback.State.ADDED);
        ScheduledExecutorService running = worker;
        if (running == null || stopped) return;
        running.execute(() -> {
            reviewNote = "";
            Config c = config;
            if (c != null) publishStatus(c);
            // Leave the tick up long enough to be seen. The timer may already have moved on.
            if (shows(shown, photo)) schedule(ThumbsButtons.ADVANCE_MS, true);
        });
    }

    private void notAdded(Album.Photo photo, String key, String why) {
        screen.feedback(photo.id, Native.Feedback.State.FAILED);
        sent.remove(key);
        ScheduledExecutorService running = worker;
        if (running == null || stopped) return;
        running.execute(() -> {
            reviewNote = " Could not add to the review list: " + why;
            Config c = config;
            if (c != null) publishStatus(c);
        });
    }

    /** What the to-do item is called: photo or video, and when it was taken. */
    static String itemName(Album.Photo photo) {
        String kind = photo.video ? "Video" : "Photo";
        if (photo.taken <= 0) return kind + " with no date";
        return kind + " from " + DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT, Locale.getDefault())
            .format(new Date(photo.taken));
    }

    /** Whether a slide holds this photo, alone or as one of a pair. */
    private static boolean shows(Slides.Frame frame, Album.Photo photo) {
        if (frame == null) return false;
        if (frame instanceof Native.Pair && ((Native.Pair) frame).second.photo.id.equals(photo.id)) return true;
        return frame.photo().id.equals(photo.id);
    }

    /** The screen size, read again each time the screensaver starts since the kiosk may have been turned. */
    private void readScreen(PluginHost host) {
        host.executeCommand("getDeviceInfo", Collections.<String, Object>emptyMap(), (ok, data, error) -> {
            if (!ok || !(data instanceof Map)) return;
            Object width = ((Map<?, ?>) data).get("screenWidth"), height = ((Map<?, ?>) data).get("screenHeight");
            if (width instanceof Number && height instanceof Number) {
                int oldWidth = screenWidth, oldHeight = screenHeight;
                screenWidth = ((Number) width).intValue();
                screenHeight = ((Number) height).intValue();
                // The kiosk turned: replace a photo, or a pair, that no longer suits it.
                Config c = config;
                if (c != null && (c.matchOrientation || c.pairPortraits) && oldWidth > 0 && oldHeight > 0
                    && (oldWidth > oldHeight) != (screenWidth > screenHeight)) schedule(0, false);
            }
        });
    }

    @Override
    public void configure(Map<String, Object> settings) {
        // The clock and weather change without loading photos again.
        applyHud(settings);
        // Publishing again under the same key replaces the renderer, leaving the slideshow where it was.
        PluginHost h = host;
        if (h != null && nativeMode
                && (screensaverButtons != wantsButtons(settings) || swiping != wantsSwipe(settings)
                || reviewing == todoList(settings).isEmpty() || playingVideos != wantsVideos(settings))) {
            screensaverButtons = wantsButtons(settings);
            swiping = wantsSwipe(settings);
            reviewing = !todoList(settings).isEmpty();
            playingVideos = wantsVideos(settings);
            publishNative(h);
        }
        Config next = new Config(settings);
        if (next.equals(config)) return;
        config = next;
        schedule(0, false);
    }

    @Override
    public void execute(String command, Map<String, Object> arguments) {
        if ("next".equals(command)) controls.next();
        else if ("previous".equals(command)) controls.previous();
        else if ("reload".equals(command)) worker.execute(() -> { loadedLinks = null; run(false, currentGeneration()); });
        else throw new IllegalArgumentException("Unknown command: " + command);
    }

    @Override
    public void onEvent(String event, Map<String, Object> payload) {
        if (payload == null) return;
        if ("ks.screensaver.state".equals(event)) {
            screensaverActive = Boolean.TRUE.equals(payload.get("active"));
            PluginHost h = host;
            if (screensaverActive && h != null) {
                try {
                    readScreen(h);
                } catch (RuntimeException unavailable) {
                    // The size read at start still applies.
                }
            }
            update();
        } else if ("ks.screensaver.view".equals(event)) {
            Object shown = payload.get("view");
            view = shown instanceof String ? (String) shown : null;
            update();
        } else if (event.startsWith(ENTITY_EVENT)) {
            entityChanged(event.substring(ENTITY_EVENT.length()), payload);
        } else if ("ks.screen.state".equals(event)) {
            boolean on = !Boolean.FALSE.equals(payload.get("on"));
            if (on == screenOn) return;
            screenOn = on;
            if (!on) cancel();
            else if (active) schedule(0, true);
        }
    }

    /** Reads the clock and weather settings, follows the chosen Home Assistant weather entity and draws the result. */
    private void applyHud(Map<String, Object> settings) {
        synchronized (hudLock) {
            Object format = settings.get("clock");
            clockFormat = CLOCK_12.equals(format) ? 12 : CLOCK_24.equals(format) ? 24 : 0;
            String next = entityId(settings.get("weatherEntity"));
            unitChoice = settings.get("temperatureUnit") instanceof String ? (String) settings.get("temperatureUnit") : Weather.SAME_UNIT;
            PluginHost h = host;
            if (!next.equals(followed)) {
                try {
                    if (h != null && !followed.isEmpty()) h.unsubscribe("ha.entity." + followed);
                } catch (RuntimeException unavailable) {
                    // The host forgets subscriptions itself.
                }
                followed = "";
                weatherState = null;
                try {
                    if (h != null && !next.isEmpty()) h.subscribe("ha.entity." + next);
                    followed = next;
                } catch (RuntimeException unavailable) {
                    if (h != null) h.log("Cannot follow " + next + ": " + unavailable.getMessage());
                }
            }
            publishHud();
        }
    }

    private void entityChanged(String id, Map<String, Object> payload) {
        synchronized (hudLock) {
            if (!id.equals(followed)) return;
            weatherState = payload;
            publishHud();
        }
    }

    /** Caller holds hudLock. */
    private void publishHud() {
        Hud hud = Weather.hud(clockFormat, weatherState, unitChoice);
        // Older Kiosk Satellite versions show an HTML page, which has no place for them.
        hudNote = !nativeMode && !hud.isEmpty() ? "The time and weather need Kiosk Satellite 2026.10.35 or later." : weatherNote(hud);
        screen.hud(hud);
        // Show what the weather is doing on the plugin's page, since nothing on the screensaver explains a gap.
        String base = albumStatus;
        if (base != null) {
            status(base, albumStatusError);
            shownStatus = null;
        }
    }

    /** What the plugin page says about the weather, so a missing one can be told from one not set up. Caller holds hudLock. */
    private String weatherNote(Hud hud) {
        if (followed.isEmpty()) return "";
        Map<String, Object> snapshot = weatherState;
        if (snapshot == null) return "Weather: waiting for Home Assistant to report " + followed + ".";
        Object status = snapshot.get("status"), state = snapshot.get("state");
        if ("missing".equals(status)) return "Weather: " + followed + " was not found in Home Assistant.";
        if ("disconnected".equals(status) || "connecting".equals(status) || "not_configured".equals(status)) {
            return "Weather: Kiosk Satellite is not connected to Home Assistant (" + status + ").";
        }
        if (!"available".equals(status) || !(state instanceof String) || state.equals("unavailable") || state.equals("unknown")) {
            return "Weather: " + followed + " is " + (state instanceof String && !((String) state).isEmpty() ? state : status) + ".";
        }
        return "Weather: " + (hud.condition.isEmpty() ? "" : hud.condition) + (hud.temperature.isEmpty() ? "" : ", " + hud.temperature)
            + (hud.temperature.isEmpty() ? " (no temperature from " + followed + ")." : ".");
    }

    private static String entityId(Object value) {
        return value instanceof String && ENTITY_ID.matcher((String) value).matches() ? (String) value : "";
    }

    /** Cycles only while this mode is on screen, not while another screensaver mode runs. */
    private void update() {
        String v = view;
        boolean now = viewers > 0 || screensaverActive && (UNKNOWN.equals(v) || MODE.equals(v));
        if (now == active) return;
        active = now;
        Config c = config;
        // The published photo is already one nobody has seen, so it stays up for a full interval.
        if (now) schedule(c == null || !showing ? 0 : c.intervalMs, true);
        // Prepare a fresh photo for next time while KS is not drawing the screensaver.
        else schedule(0, true);
    }

    /** A video gets its whole time per photo from when it starts playing, however long it took to load. */
    private void videoPlaying(Native.Picture picture) {
        ScheduledExecutorService running = worker;
        if (running == null || stopped) return;
        running.execute(() -> {
            Config c = config;
            if (c == null || shown != picture || timed == picture || held == picture || !active || !screenOn) return;
            Native.Feedback feedback = screen.feedback(picture.photo.id);
            if (ThumbsButtons.state(feedback, System.currentTimeMillis()) == Native.Feedback.State.ADDED) return;
            timed = picture;
            schedule(c.intervalMs, true);
        });
    }

    /** Sound was turned on: the video stays for its whole length instead of its time per photo. */
    private void holdFor(Native.Picture picture, long durationMs) {
        ScheduledExecutorService running = worker;
        if (running == null || stopped) return;
        running.execute(() -> {
            if (shown != picture || !active || !screenOn) return;
            held = picture;
            // The end of the video moves on. This is only in case it never comes, with time to spare for buffering.
            long most = (durationMs > 0 ? durationMs : 10 * MINUTE) + MINUTE;
            heldUntil = System.currentTimeMillis() + most;
            schedule(most, true);
        });
    }

    /** The sound went off, or the video ended: back to the usual timer, or on to the next slide. */
    private void release(Native.Picture picture, boolean ended) {
        ScheduledExecutorService running = worker;
        if (running == null || stopped) return;
        running.execute(() -> {
            Config c = config;
            if (held != picture) return;
            held = null;
            if (c != null && shown == picture && active && screenOn) schedule(ended ? 0 : c.intervalMs, true);
        });
    }

    @Override
    public void stop() throws InterruptedException {
        screen.videos.clear();
        stopped = true;
        ScheduledExecutorService running = worker;
        cancel();
        if (running != null) {
            running.shutdownNow();
            http.abort();
            running.awaitTermination(2, TimeUnit.SECONDS);
        }
        worker = null;
        host = null;
    }

    /** Replace any pending run. Each run reschedules itself unless something scheduled over it meanwhile. */
    private synchronized void schedule(long delayMs, boolean advance) {
        if (stopped || worker == null) return;
        if (pending != null) pending.cancel(false);
        int mine = ++generation;
        pending = worker.schedule(() -> run(advance, mine), Math.max(0, delayMs), TimeUnit.MILLISECONDS);
    }

    private synchronized void cancel() {
        generation++;
        if (pending != null) pending.cancel(false);
        pending = null;
    }

    private synchronized int currentGeneration() { return generation; }

    private synchronized boolean latest(int mine) { return mine == generation; }

    /** Worker thread. Load the albums when needed, then show the next photo or redraw the current one. */
    private void run(boolean advance, int mine) {
        Config c = config;
        if (stopped || c == null) return;
        long retry = -1;
        if (advance) held = null;
        try {
            if (c.links.isEmpty()) {
                status("Add a shared album link to start.", false);
                message("Shared Album Screensaver", "Paste a shared album link in Plugin Manager > Shared Album Screensaver.");
                resetAlbum();
                return;
            }
            // Expired download addresses come back fresh with the album.
            if (sources.takeExpired()) loadedAt = 0;
            boolean changed = !c.links.equals(loadedLinks) || c.videos != loadedVideos || photos.isEmpty();
            if (changed) { history.clear(); forward.clear(); load(c); }
            else if (System.currentTimeMillis() - loadedAt > c.refreshMs) refresh(c);
            // A different album, or a photo that no longer suits the screen, is replaced right away.
            if (advance || changed || shown == null || !suits(shown.photo(), wanted(c))
                || shown instanceof Native.Pair && (!pairing(c) || ((Native.Pair) shown).stacked != stacking())) showNext(c);
            else redraw(c);
            publishStatus(c);
            failures = 0;
        } catch (IOException | RuntimeException error) {
            if (stopped) return;
            failures++;
            String message = error.getMessage() == null ? error.toString() : error.getMessage();
            status("Could not update photos: " + message, true);
            if (shown == null) message("Could not load photos", message);
            retry = Math.min(30 * MINUTE, MINUTE << Math.min(failures - 1, 5));
        } finally {
            if (!stopped && latest(mine)) {
                if (retry >= 0) schedule(retry, true);
                else if (active && screenOn && !photos.isEmpty()) {
                    // A redraw leaves a video with sound its time.
                    schedule(held != null && held == shown ? heldUntil - System.currentTimeMillis() : c.intervalMs, true);
                }
            }
        }
    }

    /** Periodic reload. On failure the photos already loaded keep showing and it tries again later. */
    private void refresh(Config c) {
        try {
            load(c);
        } catch (IOException | RuntimeException error) {
            loadedAt = System.currentTimeMillis() - c.refreshMs + 15 * MINUTE;
            status("Album refresh failed, still showing " + photos.size() + " photos: " + error.getMessage(), true);
        }
    }

    private void load(Config c) throws IOException {
        if (shown == null) message("Loading photos...", null);
        List<Album.Photo> all = new ArrayList<>();
        List<String> links = Album.links(c.links);
        IOException firstError = null;
        int failed = 0;
        for (String link : links) {
            try {
                List<Album.Photo> found = sources.load(link, c.videos && nativeMode);
                for (Album.Photo photo : found) if (photo.page.isEmpty()) photo.page = link;
                all.addAll(found);
            } catch (IOException | IllegalArgumentException error) {
                failed++;
                if (firstError == null) firstError = new IOException(error.getMessage(), error);
            }
        }
        if (all.isEmpty()) throw firstError != null ? firstError : new IOException("No photos found");
        photos = all;
        loadedLinks = c.links;
        loadedVideos = c.videos;
        loadedAt = System.currentTimeMillis();
        bag.clear();
        if (!c.shuffle) position = Math.max(-1, indexOf(lastPhotoId));
        if (prefetchedPhoto != null && indexOf(prefetchedPhoto.id) < 0) clearPrefetch();
        String albums = links.size() == 1 ? "1 album" : links.size() + " albums";
        String time = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
        albumStatus = all.size() + " photos from " + albums + "." + undated() + matching(c) + " Updated " + time + "."
            + (failed > 0 ? " " + failed + " link" + (failed == 1 ? "" : "s") + " failed: " + firstError.getMessage() : "");
        albumStatusError = failed > 0;
        shownStatus = null;
        publishStatus(c);
    }

    private void showNext(Config c) throws IOException {
        // Previous goes back through the photos shown, Next first goes forward again over any stepped back over.
        boolean wantBack = backRequested;
        backRequested = false;
        Album.Photo revisit = wantBack ? history.pollLast() : forward.pollLast();
        // Nothing earlier to go back to: keep the current photo.
        if (wantBack && revisit == null && shown != null) {
            redraw(c);
            return;
        }
        Album.Photo before = shown == null ? null : shown.photo();
        Slides.Frame image = null;
        Album.Photo photo = null;
        if (revisit == null && prefetched != null && sizing(c).equals(prefetchedSizing) && suits(prefetchedPhoto, wanted(c))) {
            image = prefetched;
            photo = prefetchedPhoto;
        }
        clearPrefetch();
        IOException error = null;
        // Skip a few photos that fail to download, such as ones removed from the album.
        for (int attempt = 0; image == null && attempt < 4; attempt++) {
            photo = revisit != null ? revisit : pick(c);
            revisit = null;
            try {
                image = slide(photo, c);
            } catch (IOException | IllegalArgumentException failed) {
                error = failed instanceof IOException ? (IOException) failed : new IOException(failed.getMessage(), failed);
            }
        }
        if (image == null) throw error != null ? error : new IOException("No photo could be downloaded");
        if (before != null) {
            java.util.ArrayDeque<Album.Photo> trail = wantBack ? forward : history;
            trail.addLast(before);
            while (trail.size() > HISTORY) trail.removeFirst();
        }
        long now = System.currentTimeMillis();
        if (nativeMode) {
            Native.Layer previous = shown == null ? null : layer(shown, shownAt, c);
            screen.show(Native.Scene.photo(previous, layer(image, now, c), now, c.style()));
        } else {
            publish(Slides.slide(shown == null ? null : shot((Slides.Image) shown, c), (now - shownAt) / 1000.0,
                shot((Slides.Image) image, c), c.style()));
        }
        shown = image;
        shownAt = now;
        showing = true;
        lastPhotoId = photo.id;
        prefetch(c);
    }

    /** Applies display settings to the current photo without moving on. */
    private void redraw(Config c) {
        if (nativeMode) {
            // The photo keeps its zoom progress. Only the display settings change.
            screen.show(Native.Scene.photo(null, layer(shown, shownAt, c), shownAt, c.style()));
        } else {
            publish(Slides.slide(null, (System.currentTimeMillis() - shownAt) / 1000.0, shot((Slides.Image) shown, c), c.style()));
        }
    }

    private Slides.Shot shot(Slides.Image image, Config c) {
        return new Slides.Shot(image, fitFor(image.photo, c), caption(image.photo, c));
    }

    private Native.Layer layer(Slides.Frame frame, long start, Config c) {
        Native.Layer layer = plainLayer(frame, start, c);
        // Only worth telling apart when videos are in the mix.
        layer.marked = c.videos && !c.date.isEmpty();
        layer.reviewable = !c.reviewList.isEmpty();
        layer.place = location(frame, c);
        return layer;
    }

    /** Where the slide was taken, away from home. A pair from two places names both. */
    private String location(Slides.Frame frame, Config c) {
        if (!c.location) return "";
        String place = awayFrom(frame.photo(), c);
        if (!(frame instanceof Native.Pair)) return place;
        String second = awayFrom(((Native.Pair) frame).second.photo, c);
        if (place.isEmpty() || place.equals(second)) return second;
        return second.isEmpty() ? place : place + " \u00b7 " + second;
    }

    private String awayFrom(Album.Photo photo, Config c) {
        String place = places.of(photo);
        return Places.isHome(place, c.homeCity) ? "" : place;
    }

    private Native.Layer plainLayer(Slides.Frame frame, long start, Config c) {
        if (frame instanceof Native.Pair) {
            Native.Pair pair = (Native.Pair) frame;
            return new Native.Layer(pair.first, halfFit(pair.first.photo, c), caption(pair.first.photo, c),
                pair.second, halfFit(pair.second.photo, c), caption(pair.second.photo, c), c.divider, pair.stacked, start);
        }
        Native.Picture picture = (Native.Picture) frame;
        return new Native.Layer(picture, fitFor(picture.photo, c), caption(picture.photo, c), start);
    }

    /** A setup, loading or error message in place of photos. */
    private void message(String title, String detail) {
        if (nativeMode) screen.show(Native.Scene.message(title, detail));
        else publish(Slides.message(title, detail));
    }

    /**
     * The fit chosen for the photo's orientation. Fill falls back to the blurred background when it would
     * crop away more than the crop limit, such as a vertical photo on a landscape screen.
     */
    Slides.Fit fitFor(Album.Photo photo, Config c) {
        boolean vertical = photo.width > 0 && photo.height > photo.width;
        Slides.Fit fit = vertical ? c.verticalFit : c.horizontalFit;
        if (fit != Slides.Fit.FILL || photo.width <= 0 || photo.height <= 0) return fit;
        int[] screen = box(c.maxSize);
        return cropped(photo, screen) <= c.cropLimit + 1e-6 ? Slides.Fit.FILL : Slides.Fit.BLUR;
    }

    /**
     * The fit for one half of a pair. Each half fills its part of the screen like Google's displays, unless that would
     * crop more than the crop limit. Then the whole photo shows on the background chosen for its orientation, blurred
     * unless set to plain.
     */
    Slides.Fit halfFit(Album.Photo photo, Config c) {
        if (photo.width <= 0 || photo.height <= 0 || cropped(photo, halfBox(c)) <= c.cropLimit + 1e-6) return Slides.Fit.FILL;
        Slides.Fit chosen = photo.height > photo.width ? c.verticalFit : c.horizontalFit;
        return chosen == Slides.Fit.PLAIN ? Slides.Fit.PLAIN : Slides.Fit.BLUR;
    }

    /** The share of a photo that filling the box would crop away, 0 to 1. A small tolerance is added by callers. */
    private static double cropped(Album.Photo photo, int[] box) {
        double photoAspect = (double) photo.width / photo.height, boxAspect = (double) box[0] / box[1];
        return 1 - Math.min(photoAspect / boxAspect, boxAspect / photoAspect);
    }

    static String caption(Album.Photo photo, Config c) {
        if (c.date.isEmpty() || photo.taken <= 0) return "";
        Date taken = new Date(photo.taken);
        if (DATE_MONTH.equals(c.date)) return new SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(taken);
        return DateFormat.getDateInstance(DateFormat.LONG, Locale.getDefault()).format(taken);
    }

    private void prefetch(Config c) {
        if (photos.size() < 2 || stopped) return;
        Album.Photo photo = pick(c);
        try {
            prefetched = slide(photo, c);
            if (nativeMode) location(prefetched, c);
            prefetchedPhoto = photo;
            prefetchedSizing = sizing(c);
        } catch (IOException | IllegalArgumentException skipped) {
            // showNext picks another photo if this one is gone.
            clearPrefetch();
        }
    }

    /**
     * Next photo in shuffle-bag or album order, among those that suit the screen. Every photo shows once before
     * any repeats.
     */
    private Album.Photo pick(Config c) {
        Boolean landscape = wanted(c);
        if (!c.shuffle) {
            for (int step = 0; step < photos.size(); step++) {
                position = (position + 1) % photos.size();
                if (suits(photos.get(position), landscape)) break;
            }
            return photos.get(position);
        }
        int month = MonthShuffle.month(now());
        String shuffledFor = c.monthWeight == 1 ? "plain" : c.monthWeight + "@" + month;
        // Switching to or from the weighted shuffle, or a new month starting, reshuffles straight away.
        if (!shuffledFor.equals(bagFor)) bag.clear();
        bagFor = shuffledFor;
        while (true) {
            if (bag.isEmpty()) {
                for (int i = 0; i < photos.size(); i++) if (suits(photos.get(i), landscape)) bag.add(i);
                if (c.monthWeight == 1) Collections.shuffle(bag, random);
                else MonthShuffle.shuffle(bag, photos, month, c.monthWeight, random);
                // Avoid showing the same photo twice in a row across rounds.
                if (bag.size() > 1 && photos.get(bag.get(bag.size() - 1)).id.equals(lastPhotoId)) {
                    Collections.swap(bag, bag.size() - 2, bag.size() - 1);
                }
            }
            Album.Photo photo = photos.get(bag.remove(bag.size() - 1));
            // Photos left in the bag from before the screen turned are skipped. wanted() keeps the refill nonempty.
            if (suits(photo, landscape)) return photo;
        }
    }

    /**
     * Whether photos are paired: the setting is on, the screen is not square and the native renderer draws. A landscape
     * screen pairs vertical photos side by side, a portrait screen horizontal photos one above the other.
     */
    boolean pairing(Config c) {
        int[] size = screenSize();
        return nativeMode && c.pairPortraits && size[0] > 0 && size[1] > 0 && size[0] != size[1];
    }

    /** True when pairs are stacked one above the other, on a portrait screen. */
    private boolean stacking() {
        int[] size = screenSize();
        return size[1] > size[0];
    }

    /**
     * The size of the area photos are drawn in: the slideshow view's own size once it has been laid out, since that is
     * what is really on screen, otherwise the screen size Kiosk Satellite reported.
     */
    int[] screenSize() {
        int w = screen.width(), h = screen.height();
        if (nativeMode && w > 0 && h > 0) return new int[] {w, h};
        return new int[] {screenWidth, screenHeight};
    }

    /** The album status line with a note on pairs, shown again only when it changes. */
    private void publishStatus(Config c) {
        if (albumStatus == null) return;
        String base = albumStatus;
        boolean error = albumStatusError;
        String line = base + pairingNote(c) + reviewNote(c);
        if (line.equals(shownStatus)) return;
        shownStatus = line;
        status(line, error || !reviewNote.isEmpty());
        // status() remembers what it showed. The notes are added afresh next time.
        albumStatus = base;
        albumStatusError = error;
    }

    private String reviewNote(Config c) {
        if (c.reviewList.isEmpty()) return "";
        return nativeMode ? reviewNote : " The thumbs down button needs Kiosk Satellite 2026.10.35 or later.";
    }

    /** Whether photos are being paired and, if not, why. Empty when the setting is off. */
    String pairingNote(Config c) {
        if (!c.pairPortraits) return "";
        if (!nativeMode) return " Photo pairs need Kiosk Satellite 2026.10.35 or later.";
        int[] size = screenSize();
        if (size[0] <= 0 || size[1] <= 0) return " Photo pairs start once the screen size is known.";
        String where = size[0] + "x" + size[1] + (screen.width() > 0 ? " screen" : " screen as reported");
        if (size[0] == size[1]) return " No photo pairs on a square " + where + ".";
        boolean tall = !stacking();
        String kind = tall ? "vertical" : "horizontal";
        if (wanted(c) != null) return " No photo pairs while Only photos that match the screen hides " + kind + " photos.";
        int count = 0;
        for (Album.Photo photo : photos) if (Pairs.shaped(photo, tall)) count++;
        return (tall ? " Side-by-side" : " Stacked") + " pairs on for this " + where + ", " + count + " " + kind + " photo"
            + (count == 1 ? "" : "s") + ".";
    }

    /**
     * A second photo of the same shape to show with the first, taken from the shuffle bag or the next one in album
     * order, so it counts as shown: a vertical photo on a landscape screen, a horizontal one on a portrait screen. Null
     * when pairing is off, the first photo has the screen's own shape or no photo of the right shape is left.
     */
    private Album.Photo partner(Config c, Album.Photo first) {
        boolean tall = !stacking();
        if (!pairing(c) || !Pairs.shaped(first, tall) || photos.size() < 2) return null;
        if (!c.shuffle) {
            int next = (position + 1) % photos.size();
            Album.Photo candidate = photos.get(next);
            if (!Pairs.shaped(candidate, tall) || candidate.id.equals(first.id)) return null;
            position = next;
            return candidate;
        }
        int chosen = Pairs.partner(bag, photos, first, c.pairByDate, tall);
        return chosen < 0 ? null : photos.get(bag.remove(chosen));
    }

    /**
     * The next slide for a photo: a pair of half-screen pictures when a partner is found, otherwise the photo alone.
     * The earlier photo goes on the left, or on top. If one of the pair fails to download, the other shows alone.
     */
    private Slides.Frame slide(Album.Photo first, Config c) throws IOException {
        if (first.video) screen.videos.want(first.url);
        Album.Photo second = partner(c, first);
        if (second != null) {
            Album.Photo earlier = first, later = second;
            if (earlier.taken > 0 && later.taken > 0 && later.taken < earlier.taken) { earlier = second; later = first; }
            int[] half = halfBox(c);
            Slides.Frame earlierImage = null;
            try {
                earlierImage = download(earlier, c, half, halfFit(earlier, c));
                Slides.Frame laterImage = download(later, c, half, halfFit(later, c));
                return new Native.Pair((Native.Picture) earlierImage, (Native.Picture) laterImage, stacking());
            } catch (IOException | IllegalArgumentException failed) {
                // Whichever photo still downloads shows alone, sized for the whole screen.
                first = earlierImage == null ? later : earlier;
            }
        }
        return download(first, c);
    }

    /** The download box for one half of a pair: the left or right half, or the top or bottom half when stacked. */
    private int[] halfBox(Config c) {
        int[] box = box(c.maxSize);
        return stacking() ? new int[] {box[0], Math.max(1, box[1] / 2)} : new int[] {Math.max(1, box[0] / 2), box[1]};
    }

    /**
     * The orientation photos must have: true for landscape, false for portrait, or null for any. Any applies when
     * the setting is off, the screen size is unknown or square, or no photo in the album matches.
     */
    Boolean wanted(Config c) {
        Boolean landscape = screenOrientation(c);
        if (landscape == null) return null;
        for (Album.Photo photo : photos) if (suits(photo, landscape)) return landscape;
        return null;
    }

    private Boolean screenOrientation(Config c) {
        int[] size = screenSize();
        int w = size[0], h = size[1];
        return !c.matchOrientation || w <= 0 || h <= 0 || w == h ? null : w > h;
    }

    /** Whether a photo suits the orientation. Square photos and unknown sizes suit both. */
    static boolean suits(Album.Photo photo, Boolean landscape) {
        if (landscape == null || photo.width <= 0 || photo.height <= 0) return true;
        double aspect = (double) photo.width / photo.height;
        return Math.abs(aspect - 1) < SQUARE || (aspect > 1) == landscape;
    }

    /** How many photos have no date to caption them with, or empty when all have one or dates are off. */
    private String undated() {
        int n = 0;
        for (Album.Photo photo : photos) if (photo.taken <= 0) n++;
        Config c = config;
        return n == 0 || c == null || c.date.isEmpty() ? "" : " " + n + " without a date.";
    }

    /** How many photos suit the screen, for the status line, or empty when the setting is off. */
    private String matching(Config c) {
        Boolean landscape = screenOrientation(c);
        if (landscape == null) return "";
        int n = 0;
        for (Album.Photo photo : photos) if (suits(photo, landscape)) n++;
        String screen = landscape ? "landscape" : "portrait";
        return n == 0 ? " None suit this " + screen + " screen, so all are shown." : " " + n + " suit this " + screen + " screen.";
    }

    /** Scale and quality pairs tried in turn until a photo fits the page. Quality 0 is the service's default. */
    static final double[][] KEEP_QUALITY = {{1, 0}, {0.8, 0}, {0.64, 0}, {0.51, 0}, {0.41, 0}, {0.33, 0}};
    static final double[][] KEEP_RESOLUTION = {{1, 0}, {1, 75}, {1, 65}, {1, 55}, {0.8, 55}, {0.64, 55}, {0.51, 55}, {0.41, 55}};

    /**
     * Downloads a photo sized for this screen. A photo too large for KS's page limit is requested again
     * smaller, or at lower quality when the user chose that. iCloud photos are shrunk on the device instead.
     */
    private Slides.Frame download(Album.Photo photo, Config c) throws IOException {
        return download(photo, c, box(c.maxSize), fitFor(photo, c));
    }

    /** Downloads a photo to fill or fit the box, which is the screen or one half of it. */
    private Slides.Frame download(Album.Photo photo, Config c, int[] box, Slides.Fit fit) throws IOException {
        int width = box[0], height = box[1];
        if (fit == Slides.Fit.FILL && photo.width > 0 && photo.height > 0) {
            // Cover the box: the short side fills the screen and the rest is cropped.
            double scale = Math.min(1, Math.max((double) width / photo.width, (double) height / photo.height));
            width = (int) Math.ceil(photo.width * scale);
            height = (int) Math.ceil(photo.height * scale);
        }
        if (nativeMode) {
            // No page size limit: the service's file is decoded on the device at screen size, in full quality.
            byte[] bytes = sources.fetch(photo, width, height, 0, true);
            try {
                return decoder.decode(bytes, width, height, photo, 20 + random.nextInt(61), 20 + random.nextInt(61));
            } catch (OutOfMemoryError tooLarge) {
                // Skipped like a failed download, so one huge photo cannot stop the slideshow.
                throw new IOException("Not enough memory to show that photo");
            }
        }
        int budget = Slides.imageBudget(c.crossfade);
        for (double[] attempt : c.reduceQuality ? KEEP_RESOLUTION : KEEP_QUALITY) {
            byte[] bytes = sources.fetch(photo, (int) (width * attempt[0]), (int) (height * attempt[0]), (int) attempt[1]);
            // Base64 grows the image by a third.
            if ((bytes.length + 2) / 3 * 4 + 32 > budget) continue;
            return new Slides.Image(bytes, photo, 20 + random.nextInt(61), 20 + random.nextInt(61));
        }
        throw new IOException("Photo is too large to display");
    }

    /** Download settings plus the screen size, which changes when the kiosk turns. */
    private String sizing(Config c) { int[] size = screenSize(); return c.sizing() + "|" + size[0] + "x" + size[1]; }

    /** The download size: the screen, capped at maxSize on its long side. */
    private int[] box(int maxSize) {
        int[] size = screenSize();
        int w = size[0], h = size[1];
        boolean known = w > 0 && h > 0;
        if (!known) { w = 16; h = 9; }
        double scale = (double) maxSize / Math.max(w, h);
        if (known && scale > 1) scale = 1;
        return new int[] {(int) Math.round(w * scale), (int) Math.round(h * scale)};
    }

    /** The current time. Tests replace it to pick a month. */
    long now() { return System.currentTimeMillis(); }

    private int indexOf(String id) {
        if (id == null) return -1;
        for (int i = 0; i < photos.size(); i++) if (photos.get(i).id.equals(id)) return i;
        return -1;
    }

    private void resetAlbum() {
        photos = Collections.emptyList();
        loadedLinks = null;
        loadedAt = 0;
        bag.clear();
        history.clear();
        forward.clear();
        position = -1;
        shown = null;
        showing = false;
        clearPrefetch();
    }

    private void clearPrefetch() {
        prefetched = null;
        prefetchedPhoto = null;
        prefetchedSizing = null;
    }

    /** Publishes an HTML page. Never used in native mode, where a page would replace the native renderer. */
    private void publish(String html) {
        if (nativeMode) return;
        PluginHost h = host;
        if (h == null || stopped || html.equals(lastDocument)) return;
        if (Slides.utf8Length(html) > Slides.MAX_DOCUMENT_BYTES) throw new IllegalStateException("Slide exceeds the screensaver size limit");
        h.publishScreensaver(KEY, TITLE, html);
        lastDocument = html;
    }

    private void status(String message, boolean error) {
        PluginHost h = host;
        if (h == null || stopped) return;
        albumStatus = message;
        albumStatusError = error;
        String note = hudNote;
        if (!note.isEmpty()) message += " " + note;
        try {
            h.status(message.length() > 1000 ? message.substring(0, 1000) : message, error);
        } catch (RuntimeException ignored) {
            // Status is informational. A revoked host is handled by the stopped flag.
        }
    }
}
