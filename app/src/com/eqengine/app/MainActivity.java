package com.eqengine.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * EQ Engine. A navigation rail on the left (EQ, Position, Loudness, Settings, Status) and the pages:
 * EQ (Easy: ten sliders with the response curve and the output meter; Expert: a parametric curve
 * editor with up to 20 bands and a band card; the live view in both; Flat, four user slots both
 * modes share, Curves on USB and Undo), Position (Positional Sound), Loudness,
 * Settings (sound switches, the converter, EQ Engine itself), Status (what the boot step and the
 * filter report, plus the log) and Diagnostics, opened from Status (logging, saving to USB, the
 * audio trace, the driver watch). Important events pop up in the bottom-right corner. The car's
 * own top bar stays visible; Back/Home leave the screen while the EQ keeps running in its service.
 *
 * Threads: this screen's thread draws and makes the short calls to the filter in the audio
 * server. Everything that reads or writes files (the status shown here, settings, the log) runs on
 * one background thread (Bg), and root actions run on threads of their own, so a slow storage
 * write never holds up a slider. Every change is saved as soon as it is made.
 */
public class MainActivity extends Activity implements Engine.Listener, EqPanel.Listener, NavRail.Listener,
        CarView.Listener, HSlider.Listener, XPanel.Listener, WSlider.Listener, LoudGraph.Listener {
    static final String VERSION = "0.8.4";
    private static final String ACT = "sh /data/eqengine/bin/act.sh";
    private static final String STATE = BootStatus.STATE_DIR;
    private static final String LAB = "/data/eqengine/lab";
    private static final int TRACE_SECONDS = 120;
    private static final int REPORT_SECONDS = 30;
    private static final String SS = "com.android.soundsettings/";
    /** The Diagnostics page: opened from Status, not on the rail. */
    private static final int DIAG = 5;
    /** From the filter to the speakers when the link's own figure is not readable (0.6.4 car: about 150 ms). */
    private static final int DEFAULT_LATENCY_MS = 150;

    private static boolean crashHandlerSet;

    private final Handler handler = new Handler();
    private Engine engine;
    private EqSettings s;
    /*
     * (after 0.7.6) for the whole app, not this screen: a root action or an audio restart started on a
     * screen that was then closed (Back) still runs, and a new screen must not start a second one
     * alongside it
     */
    private static volatile boolean busy;
    private static volatile boolean restarting;
    /* (after 0.7.6) a result that came while no screen was in front: shown when one is again (never a
       pop-up over another app, which could cover the rear camera's picture) */
    private static String unseenText;
    private static int unseenKind;
    /* (after 0.7.6) the screen in front now, if any (a result from a closed one is shown there) */
    private static MainActivity front;
    private boolean resumed;
    private String lastOutWarn = "";
    private static String convTarget;
    private TextView langBtn;
    private TextView convLine, cpSub, cpInfoApp, cpInfoMusic, cpInfoEq, rate48Sub;
    /** EQ on CarPlay (0.7.4): a cpwatch action running; tried to bring it in step this screen; failure shown */
    private static boolean cpBusy;
    private boolean cpSyncTried;
    private String cpFailShown = "";
    private String crashShown = "";
    private final TextView[] convChips = new TextView[3];
    private static final int RESTART_COOLDOWN_S = 10;
    private static boolean turningOff;
    private long turnedOnAt;
    /** When the restart after turning back on was offered (0 = not yet); it is never made unasked. */
    private long onOfferedAt;
    private String lastEngineState = "";
    private boolean wasAttached;
    private static long traceEndsAt;
    private int page = NavRail.EQ;
    /** The latest status read on the background thread. */
    private Snap snap = new Snap();
    /** The late-list prompt is offered once per audio server ("<boot id> <pid>"), for as long as the app runs. */
    private static String latePrompted = "";
    private boolean snapPending, snapAgain;
    /** Choices saved by this screen and not yet seen in a status read (null: none pending). */
    private String convWant;
    private Boolean rate48Want;
    private final boolean[] userHas = new boolean[EqSettings.USER_SLOTS];
    private boolean liveOn;
    private int[] lastResp;
    private final Delay levelQ = new Delay(), specQ = new Delay();
    private int logVersion = -1;

    private NavRail rail;
    private Overlay overlay;
    private final View[] pages = new View[6];
    private EqPanel panel;
    private LiveLayer live;
    private TextView eqSubtitle;
    private MSwitch eqSwitch, eqGuard, swLive, swEq, swGuard, swCp, swRate48, swMaster, swLog;
    private CarView car;
    private HSlider posSlider;
    private TextView posTitle, posDetail, moveValue, moveOffChip, moveLeft, moveRight;
    private final TextView[] posChips = new TextView[2];
    private final TextView[] userChips = new TextView[EqSettings.USER_SLOTS];
    private TextView flatChip, undoBtn, addBandBtn, delBandBtn;
    // Expert mode (0.6.11): the curve editor and its live view, the band card
    private XPanel xpanel;
    private LiveLayer liveX;
    private View easyBody, expertBody, bandRows;
    private Ui.Seg modeSeg;
    private TextView bandTitle, bandPrev, bandNext, bandEmpty, freqValue, gainValue, widthValue, widthNote;
    private TextView freqMinus, freqPlus, gainMinus, gainPlus;
    private final TextView[] typeChips = new TextView[4];
    private WSlider widthSlider;
    // 0.7.8: the band's channel (a chip in the title row: L+R, Mid, Side), and the Position page's stereo rows
    private TextView chChip, stereoValue, monoValue, widthOffChip;
    private final TextView[] monoChips = new TextView[EqSettings.MONO_CHOICES.length];
    // the Loudness page
    private MSwitch swLoud;
    private TextView liftOnLabel, liftReadout, lowValue, normalValue, bassLiftValue, bassLiftSub, bassLiftHz, trebleLiftValue,
            trebleLiftSub, trebleLiftHz, loudHeadSub;
    private final TextView[] liftPresetChips = new TextView[Loudness.PRESET_NAMES.length];
    private final TextView[] loudHeadChips = new TextView[2];
    private LoudGraph loudGraph;
    /** Undo: the EQ as it was before each change (newest first), and what a change in progress started from. */
    private final ArrayDeque<EqSettings> undo = new ArrayDeque<EqSettings>();
    private EqSettings undoBase;
    private static final int UNDO_MAX = 30;
    private final TextView[] tileValue = new TextView[6];
    private final TextView[] tileDetail = new TextView[6];
    private TextView logView, logLevel, traceStatus, traceInfo;
    private TextView traceBtn, shotBtn;
    private static final int SHOT_SECONDS = 5;
    private static long shotAt;

    private final Runnable uiTick = new Runnable() {
        public void run() {
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EqLog.init(getFilesDir());
        installCrashHandler();
        engine = Engine.get(this);
        s = engine.settings().copy();
        L.init(this, s.lang);
        EqLog.i("EQ Engine " + VERSION + " screen opened (" + Build.DISPLAY + "; language " + L.code() + ", the head unit's is "
                + Locale.getDefault() + (s.lang.length() > 0 ? ", chosen" : "") + ")");
        buildUi();
        applyToViews();
        showPage(openAt);
        openAt = NavRail.EQ;
        startService(new Intent(this, EqService.class));
        if (s.lang.length() == 0 && !s.langAsked && L.system() == null) askLanguage(true);
    }

    /** The page the next screen opens at: this one's, when it is only made again for another language. */
    private static int openAt = NavRail.EQ;

    /** The head unit's language changed while this screen is open. */
    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (L.init(this, s.lang)) remake();
    }

    private void remake() {
        openAt = page;
        EqLog.i("language " + L.code() + ": the screen is made again");
        recreate();
    }

    /** The languages, each in its own name. first: asked because the head unit's language is not one of them. */
    private void askLanguage(final boolean first) {
        int n = L.CODES.length;
        final String[] codes = new String[first ? n : n + 1];
        String[] labels = new String[codes.length];
        int at = first ? 0 : 1, now = 0;
        if (!first) {
            codes[0] = "";
            labels[0] = L.s(R.string.set_language_auto, L.name(L.system() == null ? "en" : L.system()));
        }
        for (int i = 0; i < n; i++) {
            codes[at + i] = L.CODES[i];
            labels[at + i] = L.NAMES[i];
            if (L.CODES[i].equals(first ? L.code() : s.lang)) now = at + i;
        }
        overlay.choose(L.s(R.string.dlg_language_title), labels, now, new Overlay.Choice() {
            public void chosen(int i) {
                if (first) s.langAsked = true;
                if (i >= 0) setLanguage(codes[i]);
                else if (first) keepLanguage();
            }
        });
    }

    /** The engine's copy too: a new screen starts from that one. */
    private void keepLanguage() {
        engine.update(s);
        saveNow();
    }

    private void setLanguage(String k) {
        boolean same = k.equals(s.lang);
        s.lang = k;
        keepLanguage();
        EqLog.i("language: " + (k.length() == 0 ? "automatic" : k));
        boolean changed = L.init(this, k);
        if (changed) remake();
        else if (!same) syncLanguageView();
    }

    private void syncLanguageView() {
        if (langBtn != null) setText(langBtn, L.name(L.code()));
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        front = this;
        engine.setListener(this);
        updatePoll();
        handler.post(uiTick);
        // the operations that are running, also ones another screen started; the ones that ended meanwhile
        for (Op o : shownOps) if (!ops.contains(o)) overlay.drop(o);
        shownOps.retainAll(ops);
        for (Op o : ops) showOp(o);
        String t = unseenText;
        if (t != null) {
            unseenText = null;
            overlay.show(t, unseenKind);
        }
    }

    /**
     * 0.8.4: an operation the user waits for (saving to USB, an audio restart ...): its card stays on
     * screen until it ends, and turns into the result. One that only takes a moment has none.
     */
    private static final class Op {
        final int text;
        final Object[] args;
        boolean swiped;

        Op(int text, Object... args) {
            this.text = text;
            this.args = args;
        }
    }

    /** The running ones, whichever screen started them (all on the screen's thread). */
    private static final ArrayList<Op> ops = new ArrayList<Op>();
    private final ArrayList<Op> shownOps = new ArrayList<Op>();

    /** text: one of R.string (and its arguments), so that a screen made again in another language says it in that one. */
    private Op begin(int text, Object... args) {
        Op o = new Op(text, args);
        ops.add(o);
        MainActivity f = front;
        if (f != null && f.resumed && !f.isFinishing()) f.showOp(o);
        return o;
    }

    private void showOp(final Op o) {
        if (o.swiped || shownOps.contains(o)) return;
        shownOps.add(o);
        overlay.progress(o, L.s(o.text, o.args), new Runnable() {
            public void run() {
                o.swiped = true;
            }
        });
    }

    /** It ended with nothing (more) to say. */
    private static void end(Op o) {
        if (o == null || !ops.remove(o)) return;
        MainActivity f = front;
        if (f != null && f.resumed && !f.isFinishing()) {
            f.shownOps.remove(o);
            f.overlay.drop(o);
        }
    }

    /** Its result: in its card's place on this screen, or as tell does it. */
    private void tell(Op o, String text, int kind) {
        MainActivity f = front;
        if (o != null && ops.remove(o) && f != null && f.resumed && !f.isFinishing()) {
            f.shownOps.remove(o);
            f.overlay.finish(o, text, kind);
        } else {
            tell(text, kind);
        }
    }

    /** An action's result: on this screen now, or (after 0.7.6) kept for when a screen is in front again. */
    private void tell(String text, int kind) {
        MainActivity f = front;
        if (f != null && f.resumed && !f.isFinishing()) {
            f.overlay.show(text, kind);
        } else {
            // the latest one counts, but a warning or error is not replaced by a plain "done"
            if (unseenText == null || kind != Overlay.OK || unseenKind == Overlay.OK) {
                unseenText = text;
                unseenKind = kind;
            }
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (front == this) front = null;
        engine.setListener(null);
        handler.removeCallbacks(uiTick);
        // the live view is off again whenever the screen is left
        if (liveOn) {
            liveOn = false;
            swLive.setOn(false, false);
            live.setSpectrumOn(false);
            liveX.setSpectrumOn(false);
            EqLog.d("live view off (left the screen)");
        }
        engine.setPoll(Engine.POLL_STATS);
        engine.setLoudPage(false, false);
        s.saveAsync(this);
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (overlay.handleBack()) return;
        if (page == DIAG) {
            showPage(NavRail.STATUS);
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------------------------------ navigation

    public void onRail(int item) {
        showPage(item);
    }

    private void showPage(int p) {
        page = p;
        for (int i = 0; i < pages.length; i++) pages[i].setVisibility(i == p ? View.VISIBLE : View.GONE);
        rail.select(p == DIAG ? NavRail.STATUS : p);
        updatePoll();
        applyViews();
        refresh();
    }

    /** How often the filter is read: fast for the EQ page's meter (and the live view), slow elsewhere. */
    private void updatePoll() {
        int mode = !resumed ? Engine.POLL_STATS : page != NavRail.EQ ? Engine.POLL_STATS
                : liveOn ? Engine.POLL_LIVE : Engine.POLL_METER;
        engine.setPoll(mode);
        engine.setLoudPage(resumed && page == NavRail.LOUDNESS, resumed && page == NavRail.EQ && liveOn);
        if (mode == Engine.POLL_STATS) levelQ.clear();
        if (mode != Engine.POLL_LIVE) specQ.clear();
    }

    // ------------------------------------------------------------------ EQ

    public void onSlider(int col, int cdb, boolean done) {
        beginEdit();
        if (col == 0) s.preamp = cdb;
        else s.bands[col - 1] = cdb;
        if (col != 0) s.preset = "Custom";
        engine.update(s);
        if (done) {
            EqLog.d("slider " + (col == 0 ? "preamp" : EqSettings.LABELS[col - 1]) + " = " + EqSettings.db(cdb) + " dB");
            saveNow();
            updateEqHeader();
            endEdit();
        }
    }

    /** The Auto chip under the preamp (both modes). */
    public void onAuto() {
        autoPreamp();
    }

    public void onEndType(int col) {
        // (the 0.6.6 filter has the end-band types too: only an older one needs the next start)
        if (engine.olderFilter() && !engine.newFilter()) {
            overlay.show(L.s(R.string.msg_shelf_needs_filter, VERSION), Overlay.WARN);
            return;
        }
        beginEdit();
        if (col == 1) s.lowShelf = !s.lowShelf;
        else s.highShelf = !s.highShelf;
        boolean shelf = col == 1 ? s.lowShelf : s.highShelf;
        applyAll((col == 1 ? "31 Hz" : "16 kHz") + " band: " + (shelf ? "shelf" : "peak"), true);
        endEdit();
        overlay.show(L.s(col == 1 ? (shelf ? R.string.msg_31_shelf : R.string.msg_31_peak)
                : (shelf ? R.string.msg_16k_shelf : R.string.msg_16k_peak)), Overlay.INFO);
    }

    public void onEngine() {
        int[] resp = engine.response();
        if (resp != lastResp) {
            lastResp = resp;
            panel.setResponse(resp);
        }
        if (page == NavRail.LOUDNESS) updateLiftReadout();
        if (page != NavRail.EQ) return;
        long now = SystemClock.uptimeMillis();
        int[] st = engine.stats();
        // the Expert graph at the rate the music plays at: CarPlay's own while it plays (0.7.6)
        int[] cpr = engine.cpLive();
        boolean cp = CarPlayEq.playing(cpr);
        if (cp && CarPlayEq.rate(cpr) >= 8000) xpanel.setRate(CarPlayEq.rate(cpr));
        else if (st != null && st.length > 1) xpanel.setRate(st[1]);
        if (cp != liveFromCp) {
            // another source: its counters are its own
            liveFromCp = cp;
            levelQ.clear();
            specQ.clear();
        }
        int[] lv = engine.level();
        meterQueued = lv != null;
        // the 0.6.6 filter: each buffer's level, shown when its middle reaches the speakers
        if (lv != null && lv[1] >= 0) levelQ.add(lv[0], heardAt(now - lv[1], lv[4] / 2, lv[5]), lv);
        if (liveOn) {
            int[][] sps = engine.spectra();
            if (sps != null)
                for (int k = sps.length - 1; k >= 0; k--) addSpec(sps[k], now, cp ? CarPlayEq.lib(cpr) : -1);
            frameLoop();
        } else {
            showLive(now + DISPLAY_MS);
        }
        if (loudShown != Loudness.nowLo + 100000 * Loudness.nowHi) updateEqHeader();
    }

    /** Readings are shown when the screen shows them (the next frame is on the panel about this much later; estimated). */
    private static final int DISPLAY_MS = 17;
    private boolean liveFromCp, meterQueued, framePosted;
    private int liveShown, liveLateN;
    private long liveLogAt;
    private int delayMin = Integer.MAX_VALUE, delayMax = -1;

    /**
     * When the sample lead frames after the first of a buffer processed at processedAt (uptime ms) is
     * heard (0.8.1): Android's mixer and CarPlay both write while the link's buffer is full, so a
     * buffer's first sample plays after the link's whole buffer (hw_params' buffer_size). Without
     * that figure, as before: the link's delay sampled once a second (or 150 ms).
     */
    private long heardAt(long processedAt, int lead, int rate) {
        int buf = snap.linkBuf, lr = snap.linkRate;
        if (buf > 0 && lr >= 8000 && rate >= 8000) return processedAt + Math.round(buf * 1000.0 / lr + lead * 1000.0 / rate);
        int lat = snap.latencyMs > 0 ? snap.latencyMs : DEFAULT_LATENCY_MS;
        return processedAt + lat;
    }

    /** The filter playing (CarPlay's layer cpLib, or Android's for -1) plays the loudness lift as things are set now. */
    private boolean liftPlays(int cpLib) {
        if (!s.liftOn) return false;
        if (cpLib >= 0) return s.eqOn ? Engine.loudLib(cpLib) : Engine.restLib(cpLib);
        return s.eqOn ? engine.loudFilter() : engine.restFilter();
    }

    /** A live view reading into the queue, at when it is heard, with the loudness lift playing then. */
    private void addSpec(int[] sp, long now, int cpLib) {
        if (sp == null || sp[0] <= 0 || sp[1] < 0) return;
        boolean plays = liftPlays(cpLib);
        int[] v = java.util.Arrays.copyOf(sp, 4 + Engine.NSPEC + 2);
        v[4 + Engine.NSPEC] = plays ? Loudness.nowLo : 0;
        v[5 + Engine.NSPEC] = plays ? Loudness.nowHi : 0;
        specQ.add(sp[0], heardAt(now - sp[1], sp[2], sp[3]), v);
    }

    /** While the live view is on: the meter and the live view at every screen frame, each reading when it is heard. */
    private final Choreographer.FrameCallback frameCb = new Choreographer.FrameCallback() {
        public void doFrame(long ns) {
            framePosted = false;
            if (!resumed || page != NavRail.EQ || !liveOn) return;
            long now = SystemClock.uptimeMillis();
            // CarPlay's layer makes an analysis at each write (23 ms): read its live file every frame
            int[] cv = CarPlayEq.snapshot();
            if (CarPlayEq.playing(cv) && liveFromCp) {
                addSpec(CarPlayEq.spectrum(cv), now, CarPlayEq.lib(cv));
                int[] lv = CarPlayEq.level(cv);
                if (lv[1] >= 0) levelQ.add(lv[0], heardAt(now - lv[1], lv[4] / 2, lv[5]), lv);
            }
            showLive(ns / 1000000L + DISPLAY_MS);
            framePosted = true;
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private void frameLoop() {
        if (framePosted || !resumed || page != NavRail.EQ || !liveOn) return;
        framePosted = true;
        Choreographer.getInstance().postFrameCallback(frameCb);
    }

    /** The clip guard's lowest gain just now (x 10000), of the filter that plays: CarPlay's while CarPlay does. */
    private int guardNow() {
        int[] cv = engine.cpLive(), st = engine.stats();
        if (CarPlayEq.playing(cv)) return CarPlayEq.minGain(cv);
        return st != null && st.length > 17 ? st[17] : 10000;
    }

    /** The meter and (if on) the live view as heard at time t (uptime ms). */
    private void showLive(long t) {
        int[] st = engine.stats();
        if (meterQueued || liveFromCp) {
            int[] show = levelQ.at(t, 400);
            if (show != null) live.setMeter(show[2], show[3], guardNow(), true);
            else live.setMeter(0, -10000, 10000, false);
        } else if (st != null) {
            live.setMeter(st[16], st[25], st[17], st[13] >= 0 && st[13] < 1500);
        } else {
            live.setMeter(0, -10000, 10000, false);
        }
        if (!liveOn) return;
        int[] v = specQ.at(t, 400);
        float[] lift = null;
        if (v != null && v.length >= 6 + Engine.NSPEC && (v[4 + Engine.NSPEC] > 0 || v[5 + Engine.NSPEC] > 0))
            lift = liftBands(v[4 + Engine.NSPEC], v[5 + Engine.NSPEC], v[3]);
        (s.expert ? liveX : live).setSpectrum(v, lift);
        if (v != null && v[0] != liveShown) {
            liveShown = v[0];
            liveLateN++;
        }
        int d = snap.latencyMs;
        if (d >= 0) {
            delayMin = Math.min(delayMin, d);
            delayMax = Math.max(delayMax, d);
        }
        long now = SystemClock.uptimeMillis();
        if (liveLogAt == 0) liveLogAt = now;
        if (now - liveLogAt >= 60000) {
            // 0.8.1: how the live view keeps up, for the logs (the timing model is checked against the link's delay)
            EqLog.i(String.format(Locale.US, "live view (last %d s): %s; %d readings shown; link buffer %d frames at %d Hz "
                    + "(%.1f ms; the link's delay sampled %s ms); shown %d ms after the frame starts",
                    (now - liveLogAt) / 1000, (s.expert ? liveX : live).drawStats(), liveLateN, snap.linkBuf, snap.linkRate,
                    snap.linkRate > 0 ? snap.linkBuf * 1000.0 / snap.linkRate : 0.0,
                    delayMax < 0 ? "never" : delayMin + "-" + delayMax, DISPLAY_MS));
            liveLogAt = now;
            liveLateN = 0;
            delayMin = Integer.MAX_VALUE;
            delayMax = -1;
        }
    }

    private float[] liftCache;
    private int liftKey0, liftKey1, liftKey2, liftKey3, liftKey4;

    /** The loudness lift at each live view band (dB), the filter's two shelves (XDesign's formulas). */
    private float[] liftBands(int lo, int hi, int rate) {
        if (rate < 8000) rate = 48000;
        if (liftCache != null && lo == liftKey0 && hi == liftKey1 && rate == liftKey2 && s.bassLiftHz == liftKey3
                && s.trebleLiftHz == liftKey4) return liftCache;
        double[] kl = lo > 0 ? XDesign.coefs(new int[] {EqSettings.X_LOW_SHELF, s.bassLiftHz * 100, lo, 0}, rate) : null;
        double[] kh = hi > 0 ? XDesign.coefs(new int[] {EqSettings.X_HIGH_SHELF, s.trebleLiftHz * 100, hi, 0}, rate) : null;
        float[] out = new float[Engine.NSPEC];
        for (int b = 0; b < out.length; b++) {
            double f = 20.0 * Math.pow(1000.0, b / (double) (out.length - 1));
            if (f >= 0.5 * rate) continue;
            out[b] = (float) ((kl != null ? XDesign.db(kl, f, rate) : 0) + (kh != null ? XDesign.db(kh, f, rate) : 0));
        }
        liftCache = out;
        liftKey0 = lo;
        liftKey1 = hi;
        liftKey2 = rate;
        liftKey3 = s.bassLiftHz;
        liftKey4 = s.trebleLiftHz;
        return out;
    }

    /** Saves the current EQ (on the background thread), so every change survives. */
    private void saveNow() {
        s.saveAsync(this);
        EqLog.d("settings saved: " + s.describe());
    }

    private void applyAll(String why, boolean important) {
        applyToViews();
        engine.update(s);
        saveNow();
        if (important) EqLog.i(why + ": " + s.describe());
        else EqLog.d(why + ": " + s.describe());
    }

    /** Puts the settings into every view that shows them. */
    private void applyToViews() {
        panel.setValues(s);
        xpanel.setValues(s);
        eqSwitch.setOn(s.eqOn, true);
        eqGuard.setOn(s.guard, true);
        swEq.setOn(s.eqOn, true);
        swGuard.setOn(s.guard, true);
        swLog.setOn(s.detailedLog, true);
        swRate48.setOn(rate48(), true);
        syncMode();
        syncBandCard();
        syncUndo();
        updateEqHeader();
        updatePositionViews();
    }

    /** The headline: the playing mode's name (Expert: and its band count); the preamp is on its slider. */
    /** The loudness lift the EQ headline shows (nowLo + 100000 x nowHi), to redraw it when it changes. */
    private int loudShown = -1;

    private void updateEqHeader() {
        String extra = s.eqOn ? "" : "  ·  " + L.s(R.string.eq_sub_off);
        String src = sourceTag();
        if (src.length() > 0) extra += "  ·  " + src;
        String name = L.say(s.name());
        if (s.expert) name += "  ·  " + L.s(s.xb.size() == 1 ? R.string.eq_sub_bands_one : R.string.eq_sub_bands_many, s.xb.size());
        // 0.8.1: the loudness lift playing now, in the live view strip's color
        int lo = Loudness.nowLo, hi = Loudness.nowHi;
        loudShown = lo + 100000 * hi;
        int[] cpv = engine.cpLive();
        if ((lo > 0 || hi > 0) && liftPlays(CarPlayEq.playing(cpv) ? CarPlayEq.lib(cpv) : -1)) {
            String note = L.s(R.string.eq_sub_loudness, String.format(Locale.US, "%.1f", lo / 100.0),
                    String.format(Locale.US, "%.1f", hi / 100.0));
            android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(name + extra + "  ·  ");
            int at = sb.length();
            sb.append(note);
            sb.setSpan(new android.text.style.ForegroundColorSpan(LiveLayer.LOUD_COLOR), at, sb.length(), 0);
            if (!sb.toString().equals(eqSubtitle.getText().toString())) eqSubtitle.setText(sb);
        } else {
            setText(eqSubtitle, name + extra);
        }
        if (flatChip != null) Ui.chipSelected(flatChip, s.name().equals("Flat"));
        for (int i = 0; i < userChips.length; i++) {
            Ui.chipSelected(userChips[i], s.name().equals("User " + (i + 1)));
            if (!userHas[i] && !userChips[i].isSelected()) userChips[i].setTextColor(Ui.ON_SURFACE_VAR);
        }
    }

    /** Where the music comes from when it is CarPlay (0.7.4): "CarPlay" through EQ Engine, else "CarPlay, no EQ now". */
    private String sourceTag() {
        int[] v = engine.cpLive();
        if (CarPlayEq.playing(v))
            return L.s(CarPlayEq.why(v) == CarPlayEq.WHY_NONE ? R.string.common_carplay : R.string.eq_src_carplay_no_eq);
        if (snap.out.other()) return L.s(R.string.eq_src_no_eq, ownerName(snap.out.owner));
        return "";
    }

    private void setEq(boolean on) {
        s.eqOn = on;
        applyAll(on ? "EQ on" : s.restSet(5) && engine.restFilter() ? "EQ off (Loudness and Positional Sound stay)" : "EQ off (bypass)", true);
    }

    /** Live view on or off (EQ page). Off by default, and off again whenever the screen is left. */
    private void setLive(boolean on) {
        // (after 0.7.6) CarPlay's EQ shows its own live view: Android's filter is not needed for it
        if (on && !engine.attached() && !CarPlayEq.present()) {
            swLive.setOn(false, true);
            overlay.show(L.s(R.string.msg_live_needs_eq), Overlay.WARN);
            return;
        }
        if (on && engine.olderFilter() && !engine.newFilter()) {
            swLive.setOn(false, true);
            overlay.show(L.s(R.string.msg_live_needs_filter, VERSION), Overlay.WARN);
            return;
        }
        liveOn = on;
        live.setSpectrumOn(on);
        liveX.setSpectrumOn(on);
        updatePoll();
        EqLog.d("live view " + (on ? "on" : "off"));
    }

    /**
     * The EQ's largest boost for settings x in 0.01 dB, and where in Hz ({cdb, hz}; hz -1 when not
     * known). From the filter's solved filters, 0 Hz to half the sample rate (Engine.peakFor): a
     * low shelf's boost goes on rising below the graph's 20 Hz, and the solver can set it well
     * above its slider. An older filter (until the next car start) cannot answer: then the graph's
     * points for the settings that play, or the sliders.
     */
    private int[] largestBoost(EqSettings x) {
        int[] q = engine.peakFor(x);
        if (q != null) return new int[] {Math.max(0, q[0]), q[1]};
        // (after 0.7.6) Android's filter cannot answer (not loaded in this start, an older one): the
        // CarPlay watch works the same answer out for the settings in use
        int[] a = CarPlayEq.answers(x);
        if (a != null) return new int[] {Math.max(0, a[0]), a[1]};
        int peak = 0;
        if (x.expert) {
            // Expert without the filter's answer: the bands' own curves, drawn from the same formulas
            double rate = engine.rate() > 0 ? engine.rate() : 48000;
            for (int i = 0; i <= 600; i++) {
                double f = i == 0 ? 0.0 : 20 * Math.pow(1000, (i - 1) / 599.0);
                double sum = 0;
                for (int[] b : x.xb) sum += XDesign.db(XDesign.coefs(b, rate), f, rate);
                peak = Math.max(peak, (int) Math.ceil(sum * 100));
            }
            return new int[] {peak, -1};
        }
        int[] r = x == s ? engine.response() : null;
        if (r != null) {
            for (int v : r) if (v != Engine.RESP_NONE && v > peak) peak = v;
        } else {
            for (int v : x.bands) if (v > peak) peak = v;
        }
        return new int[] {peak, -1};
    }

    /** Minus the boost, rounded down to the preamp's 0.5 dB steps (0.05 dB over is let through). */
    private static int preampFor(int peak) {
        int p = Math.max(0, peak - 5);
        return EqSettings.clamp(-((p + EqSettings.STEP - 1) / EqSettings.STEP) * EqSettings.STEP, EqSettings.PRE_MIN, 0);
    }

    private void autoPreamp() {
        int[] b = largestBoost(s);
        int peak = b[0];
        beginEdit();
        s.preamp = preampFor(peak);
        applyAll("auto preamp", true);
        endEdit();
        EqLog.d("auto preamp: largest boost " + EqSettings.db(peak) + " dB" + (b[1] >= 0 ? " at " + b[1] + " Hz" : " (graph)"));
        overlay.show(peak <= 0 ? L.s(R.string.msg_auto_none)
                : L.s(b[1] >= 0 && b[1] < 20 ? R.string.msg_auto_below : b[1] > 20000 ? R.string.msg_auto_above : R.string.msg_auto,
                        EqSettings.db(s.preamp), EqSettings.db(peak)), Overlay.INFO);
    }

    /** Flat: Easy's sliders and the preamp to 0; in Expert, no bands. */
    private void doFlat() {
        beginEdit();
        if (s.expert) {
            s.xb.clear();
            s.xSel = 0;
        } else {
            s.bands = new int[EqSettings.NB];
        }
        s.preamp = 0;
        s.eqOn = true;
        s.setName("Flat");
        applyAll(s.expert ? "flat (Expert: no bands)" : "flat", true);
        endEdit();
    }

    private void loadUser(final int slot) {
        final Context ctx = getApplicationContext();
        Bg.run(new Runnable() {
            public void run() {
                final EqSettings.Slot v = EqSettings.loadUser(ctx, slot);
                Bg.main(new Runnable() {
                    public void run() {
                        applyUser(slot, v);
                    }
                });
            }
        });
    }

    /** A user slot: both modes share the four; one saved in the other mode switches to that mode. */
    private void applyUser(int slot, EqSettings.Slot v) {
        userHas[slot - 1] = v != null;
        if (v == null) {
            overlay.show(L.s(R.string.msg_user_empty, slot), Overlay.INFO);
            updateEqHeader();
            return;
        }
        if (v.expert && engine.attached() && !engine.expertFilter()) {
            overlay.show(L.s(R.string.msg_user_needs_filter, slot, VERSION), Overlay.WARN);
            return;
        }
        beginEdit();
        s.preamp = v.preamp;
        s.expert = v.expert;
        if (v.expert) {
            s.expertSeen = true;
            s.xb = EqSettings.copyBands(v.xb);
            s.xSel = 0;
            s.sortBands();
        } else {
            System.arraycopy(v.bands, 0, s.bands, 0, EqSettings.NB);
        }
        s.eqOn = true;
        s.setName("User " + slot);
        applyAll("preset User " + slot + (v.expert ? " (Expert)" : ""), true);
        endEdit();
    }

    private void saveUser(final int slot) {
        final boolean expert = s.expert;
        EqSettings.saveUser(this, slot, s, new EqSettings.Saved() {
            public void saved(boolean ok) {
                if (ok) {
                    userHas[slot - 1] = true;
                    if (s.expert == expert) s.setName("User " + slot);
                    saveNow();
                    updateEqHeader();
                }
                overlay.show(L.s(!ok ? R.string.msg_user_save_failed : expert ? R.string.msg_user_saved_expert
                        : R.string.msg_user_saved_easy, slot), ok ? Overlay.OK : Overlay.ERROR);
                EqLog.i("saved User " + slot + " (" + (expert ? "Expert" : "Easy") + "): " + ok);
            }
        });
    }

    // ------------------------------------------------------------------ Undo

    /** Before a change to the EQ: remembers the EQ as it was (once for a whole drag). */
    private void beginEdit() {
        if (undoBase == null) undoBase = s.copy();
    }

    /** After it: the EQ as it was goes on the Undo list, if anything changed. */
    private void endEdit() {
        if (undoBase != null && !undoBase.eqKey().equals(s.eqKey())) {
            undo.push(undoBase);
            while (undo.size() > UNDO_MAX) undo.removeLast();
        }
        undoBase = null;
        syncUndo();
    }

    private void syncUndo() {
        if (undoBtn == null) return;
        undoBtn.setEnabled(!undo.isEmpty());
        undoBtn.setTextColor(undo.isEmpty() ? Ui.ON_SURFACE_VAR : Ui.ON_SURFACE);
    }

    /** Steps back one change of the EQ (its mode, bands, preamp and end-band types). */
    private void doUndo() {
        EqSettings p = undo.poll();
        if (p == null) {
            overlay.show(L.s(R.string.msg_nothing_to_undo), Overlay.INFO);
            return;
        }
        s.takeEq(p);
        applyAll("undo", true);
    }

    // ------------------------------------------------------------------ Easy and Expert

    private void syncMode() {
        if (modeSeg == null) return;
        modeSeg.select(s.expert ? 1 : 0);
        easyBody.setVisibility(s.expert ? View.GONE : View.VISIBLE);
        expertBody.setVisibility(s.expert ? View.VISIBLE : View.GONE);
        addBandBtn.setVisibility(s.expert ? View.VISIBLE : View.GONE);
        delBandBtn.setVisibility(s.expert ? View.VISIBLE : View.GONE);
    }

    private void setMode(boolean expert) {
        if (expert == s.expert) {
            syncMode();
            return;
        }
        if (expert && engine.attached() && !engine.expertFilter()) {
            syncMode();
            overlay.show(L.s(R.string.msg_expert_needs_filter, VERSION), Overlay.WARN);
            return;
        }
        // the first switch, and any switch to an Expert EQ with no bands (nothing to lose there): start
        // flat or from the Easy EQ (0.7.3; switching modes never changes the other mode's EQ)
        if (expert && (!s.expertSeen || s.xb.isEmpty())) {
            syncMode();
            askExpertStart();
            return;
        }
        s.expert = expert;
        applyAll(expert ? "Expert mode" : "Easy mode", true);
    }

    private void askExpertStart() {
        overlay.confirm(L.s(R.string.dlg_expert_title), L.s(R.string.dlg_expert_body),
                L.s(R.string.dlg_expert_flat), new Runnable() {
                    public void run() {
                        startExpert(false);
                    }
                }, L.s(R.string.dlg_expert_copy), new Runnable() {
                    public void run() {
                        startExpert(true);
                    }
                });
    }

    /** The first switch to Expert: from the Easy EQ (the filter's solved bands) or flat. */
    private void startExpert(boolean copy) {
        beginEdit();
        int[] clamped = {0};
        // the solved gains from Android's filter, else (after 0.7.6) from the CarPlay watch, which has
        // the same solver; without either the sliders are copied as they are (close, not the same)
        int[] gains = copy ? engine.gains() : null;
        if (copy && gains == null) {
            int[] a = CarPlayEq.answers(s);
            if (a != null) {
                gains = new int[EqSettings.NB];
                System.arraycopy(a, 3, gains, 0, EqSettings.NB);
            }
        }
        final boolean same = gains != null;
        s.xb = copy ? EqSettings.fromEasy(s, gains, clamped) : new ArrayList<int[]>();
        s.xSel = 0;
        s.expert = true;
        s.expertSeen = true;
        if (copy) {
            s.xPreset = s.preset;
        } else {
            s.xPreset = "Flat";
            s.preamp = 0;
        }
        applyAll(copy ? "Expert mode, from the Easy EQ" : "Expert mode, flat", true);
        endEdit();
        if (clamped[0] > 0) {
            overlay.show(L.s(clamped[0] == 1 ? R.string.msg_copied_clamped_one : R.string.msg_copied_clamped_many, clamped[0]),
                    Overlay.WARN);
        } else {
            overlay.show(L.s(!copy ? R.string.msg_expert_flat : same ? R.string.msg_expert_copied : R.string.msg_expert_copied_close),
                    Overlay.INFO);
        }
    }

    /** The band card: the selected band's values (or a note when there is none). */
    private void syncBandCard() {
        if (bandTitle == null) return;
        int[] b = s.sel();
        int n = s.xb.size();
        boolean has = b != null;
        // numbered by frequency, as the dots (0.7.4: also while one is dragged past another)
        setText(bandTitle, has ? L.s(R.string.xp_band_of, s.rankOf(s.xSel) + 1, n) : L.s(R.string.xp_no_bands));
        bandPrev.setEnabled(n > 1);
        bandNext.setEnabled(n > 1);
        bandPrev.setAlpha(n > 1 ? 1f : 0.4f);
        bandNext.setAlpha(n > 1 ? 1f : 0.4f);
        bandRows.setVisibility(has ? View.VISIBLE : View.INVISIBLE);
        bandEmpty.setVisibility(has ? View.GONE : View.VISIBLE);
        if (delBandBtn != null) {
            delBandBtn.setEnabled(has);
            delBandBtn.setAlpha(has ? 1f : 0.4f);
        }
        if (addBandBtn != null) addBandBtn.setAlpha(n < EqSettings.NX ? 1f : 0.4f);
        chChip.setVisibility(has ? View.VISIBLE : View.INVISIBLE);
        if (!has) return;
        int ch = EqSettings.ch(b);
        setText(chChip, L.say(EqSettings.CH_NAMES[ch]));
        Ui.chipSelected(chChip, ch != EqSettings.CH_LR);
        for (int t = 0; t < 4; t++) Ui.chipSelected(typeChips[t], b[0] == t + 1);
        setText(freqValue, L.num(EqSettings.hz(b[1])));
        boolean cut = b[0] == EqSettings.X_LOW_CUT;
        setText(gainValue, cut ? L.s(R.string.xp_gain_none) : L.num(EqSettings.db1(b[2]) + " dB"));
        gainMinus.setEnabled(!cut);
        gainPlus.setEnabled(!cut);
        gainMinus.setAlpha(cut ? 0.4f : 1f);
        gainPlus.setAlpha(cut ? 0.4f : 1f);
        // a shelf's slope is fixed: no slider, so the text has the whole row
        widthSlider.setVisibility(b[0] == EqSettings.X_PEAK || cut ? View.VISIBLE : View.GONE);
        if (b[0] == EqSettings.X_PEAK) {
            double bw = b[3] / 1000.0;
            setText(widthValue, L.num(String.format(Locale.US, "Q %.1f", XDesign.q(bw))));
            setText(widthNote, L.s(R.string.xp_width_octave, String.format(Locale.US, "%.2f", bw)));
            widthSlider.set(widthPos(bw), true, L.s(R.string.xp_wide), L.s(R.string.xp_narrow));
        } else if (cut) {
            setText(widthValue, L.num(String.format(Locale.US, "Q %.2f", b[3] / 1000.0)));
            setText(widthNote, b[3] == 707 ? L.s(R.string.xp_width_flattest) : "");
            widthSlider.set(Math.round((b[3] - EqSettings.X_QMIN) * 1000f / (EqSettings.X_QMAX - EqSettings.X_QMIN)), true,
                    L.s(R.string.xp_gentle), L.s(R.string.xp_peaked));
        } else {
            setText(widthValue, L.s(R.string.xp_width_fixed));
            setText(widthNote, L.s(R.string.xp_width_fixed_note));
            widthSlider.set(0, false, "", "");
        }
    }

    /** A peak's bandwidth (octaves) on the Width slider: 4 octaves at the left, 0.1 at the right. */
    private static int widthPos(double bw) {
        return (int) Math.round((Math.log(4.0) - Math.log(bw)) / (Math.log(4.0) - Math.log(0.1)) * 1000);
    }

    /** A change to the selected band: made, put in range, played, and on the Undo list once done. */
    private void editBand(String why, boolean done, int[] b) {
        s.xb.set(s.xSel, EqSettings.clampBand(b));
        s.setName("Custom");
        if (done) {
            s.sortBands();
            applyAll(why, false);
            endEdit();
        } else {
            engine.update(s);
            xpanel.setValues(s);
            syncBandCard();
        }
    }

    // XPanel.Listener
    public void onPreamp(int cdb, boolean done) {
        beginEdit();
        s.preamp = cdb;
        engine.update(s);
        if (done) {
            EqLog.d("preamp = " + EqSettings.db(cdb) + " dB");
            saveNow();
            updateEqHeader();
            endEdit();
        }
    }

    public void onXSelect(int i) {
        s.xSel = i;
        xpanel.setValues(s);
        syncBandCard();
        saveNow();
    }

    public void onXMove(int i, int centiHz, int cdb, boolean done) {
        if (i < 0 || i >= s.xb.size()) return;
        beginEdit();
        s.xSel = i;
        int[] b = s.xb.get(i).clone();
        b[1] = centiHz;
        b[2] = cdb;
        s.xb.set(i, EqSettings.clampBand(b));
        s.setName("Custom");
        engine.update(s);
        syncBandCard();
        if (done) {
            s.sortBands();
            applyAll("band moved", false);
            endEdit();
        }
    }

    // WSlider.Listener: the selected band's width
    public void onWidth(int pos, boolean done) {
        int[] b = s.sel();
        if (b == null || (b[0] != EqSettings.X_PEAK && b[0] != EqSettings.X_LOW_CUT)) return;
        beginEdit();
        b = b.clone();
        if (b[0] == EqSettings.X_PEAK) {
            double bw = 4.0 * Math.pow(0.1 / 4.0, pos / 1000.0);
            b[3] = (int) Math.round(bw * 1000);
        } else {
            b[3] = Math.round(EqSettings.X_QMIN + pos / 1000f * (EqSettings.X_QMAX - EqSettings.X_QMIN));
        }
        editBand("band width", done, b);
    }

    private void stepBand(int dir) {
        int n = s.xb.size();
        if (n < 2) return;
        s.xSel = (s.sel() == null ? 0 : s.xSel + dir + n) % n;
        xpanel.setValues(s);
        syncBandCard();
        saveNow();
    }

    /** 0.7.8: the selected band to its next channel: L+R, Mid, Side. */
    private void cycleChannel() {
        int[] b = s.sel();
        if (b == null) return;
        beginEdit();
        b = EqSettings.clampBand(b);
        b[4] = (EqSettings.ch(b) + 1) % EqSettings.CH_NAMES.length;
        editBand("band channel " + EqSettings.CH_NAMES[b[4]], true, b);
        if (b[4] != EqSettings.CH_LR && engine.attached() && !engine.msFilter())
            overlay.show(L.s(R.string.msg_band_ms_later), Overlay.INFO);
    }

    private void setType(int t) {
        int[] b = s.sel();
        if (b == null || b[0] == t) return;
        beginEdit();
        b = b.clone();
        b[0] = t;
        if (t == EqSettings.X_PEAK) b[3] = EqSettings.X_BW_DEFAULT;
        else if (t == EqSettings.X_LOW_CUT) b[3] = EqSettings.X_Q_DEFAULT;
        editBand("band type " + EqSettings.X_TYPES[t], true, b);
    }

    /** Frequency -/+: a 24th of an octave, rounded to three figures. */
    private void stepFreq(int dir) {
        int[] b = s.sel();
        if (b == null) return;
        beginEdit();
        b = b.clone();
        double hz = b[1] / 100.0 * Math.pow(2, dir / 24.0);
        int next = EqSettings.round3(hz);
        if (next == b[1]) next = b[1] + dir * 10;
        b[1] = next;
        editBand("band frequency", true, b);
    }

    private void typeFreq() {
        final int[] b = s.sel();
        if (b == null) return;
        String now = L.num(String.format(Locale.US, b[1] % 100 == 0 ? "%.0f" : "%.1f", b[1] / 100.0));
        overlay.prompt(L.s(R.string.xp_frequency), L.s(R.string.dlg_frequency_body), now, L.s(R.string.dlg_frequency_set),
                new Overlay.Answer() {
            public void answer(String text) {
                double hz;
                try {
                    hz = Double.parseDouble(text.trim().replace(',', '.'));
                } catch (NumberFormatException e) {
                    overlay.show(L.s(R.string.msg_not_a_frequency, text), Overlay.WARN);
                    return;
                }
                if (hz < 20 || hz > 20000) {
                    overlay.show(L.s(R.string.msg_frequency_range), Overlay.WARN);
                    return;
                }
                int[] c = s.sel();
                if (c == null) return;
                beginEdit();
                c = c.clone();
                c[1] = (int) Math.round(hz * 100);
                editBand("band frequency typed", true, c);
            }
        });
    }

    /** Gain -/+: 0.5 dB. */
    private void stepGain(int dir) {
        int[] b = s.sel();
        if (b == null || b[0] == EqSettings.X_LOW_CUT) return;
        beginEdit();
        b = b.clone();
        b[2] = EqSettings.snap(b[2] + dir * EqSettings.STEP);
        editBand("band gain", true, b);
    }

    /** + Add band: a 0 dB, one-octave peak in the widest gap between the bands there are. */
    private void addBand() {
        if (s.xb.size() >= EqSettings.NX) {
            overlay.show(L.s(R.string.msg_bands_full, EqSettings.NX), Overlay.INFO);
            return;
        }
        double lo = Math.log(20), hi = Math.log(20000), at = Math.log(1000);
        if (!s.xb.isEmpty()) {
            double prev = lo, best = -1;
            for (int i = 0; i <= s.xb.size(); i++) {
                double next = i < s.xb.size() ? Math.log(s.xb.get(i)[1] / 100.0) : hi;
                if (next - prev > best) {
                    best = next - prev;
                    at = (prev + next) / 2;
                }
                prev = next;
            }
        }
        beginEdit();
        int[] b = EqSettings.clampBand(new int[] {EqSettings.X_PEAK, EqSettings.round3(Math.exp(at)), 0, EqSettings.X_BW_DEFAULT});
        s.xb.add(b);
        s.xSel = s.xb.size() - 1;
        s.sortBands();
        s.setName("Custom");
        applyAll("band added at " + EqSettings.hz(b[1]), false);
        endEdit();
    }

    private void deleteBand() {
        if (s.sel() == null) return;
        beginEdit();
        s.xb.remove(s.xSel);
        s.xSel = Math.max(0, s.xSel - 1);
        s.setName(s.xb.isEmpty() && s.preamp == 0 ? "Flat" : "Custom");
        applyAll("band deleted", false);
        endEdit();
    }

    // ------------------------------------------------------------------ Curves on USB

    /** The four user slots to or from the stick's EQENGINE_CURVES folder (act.sh curves), to keep or share. */
    private void askCurves() {
        withUsb(new Usb() {
            public void found(final List<String> roots) {
                if (roots.isEmpty()) {
                    overlay.show(L.s(R.string.msg_no_stick_curves), Overlay.WARN);
                    return;
                }
                overlay.confirm(L.s(R.string.eq_curves), L.s(R.string.dlg_curves_body),
                        L.s(R.string.dlg_curves_load), new Runnable() {
                            public void run() {
                                runCurves("load", roots.get(0));
                            }
                        }, L.s(R.string.dlg_curves_save), new Runnable() {
                            public void run() {
                                runCurves("save", roots.get(0));
                            }
                        });
            }
        });
    }

    private void runCurves(final String what, String usb) {
        EqLog.i("curves " + what + " (USB)");
        if (refusedBusy()) return;
        final Op op = begin(what.equals("save") ? R.string.op_curves_save : R.string.op_curves_load);
        rootAsync(ACT + " curves " + what + " '" + usb + "'", op, null, 0, new Done() {
            public void done(boolean ok, String out) {
                if (!ok) return;
                String msg = null;
                for (String l : out.split("\n")) {
                    l = l.trim();
                    if (l.startsWith("EQE_CURVES ")) msg = l.substring(11);
                }
                int done = what.equals("save") ? R.string.msg_curves_saved : R.string.msg_curves_loaded;
                tell(op, msg != null ? L.say(msg) : L.s(done), Overlay.OK);
                refresh();
            }
        });
    }

    // ------------------------------------------------------------------ settings actions

    private void setGuard(boolean on) {
        s.guard = on;
        applyAll(on ? "clip guard on" : "clip guard off", true);
    }

    private void setLog(boolean on) {
        s.detailedLog = on;
        EqLog.detailed = on;
        applyAll(on ? "detailed logging on" : "detailed logging off", true);
    }

    // ------------------------------------------------------------------ Positional Sound

    /** A front seat tapped on the car (-1 left, 1 right): as its chip. */
    public void onSeat(int seat) {
        centerFor(seat);
    }

    /** The sound dragged on the car (v: -100 left .. 100 right); saved and logged when the finger lifts. */
    public void onMove(int v, boolean done) {
        moveSound(EqSettings.moveOf(v), done);
    }

    /** 0.7.8: the width line on the car dragged; saved and logged when the finger lifts. */
    public void onStereoWidth(int pct, boolean done) {
        setWidth(pct, done);
    }

    public void onSlide(int value, boolean done) {
        moveSound(EqSettings.moveOf(value), done);
    }

    /** The sound where it is centered for the driver (-1) or the passenger (1), as last left there. */
    private void centerFor(int seat) {
        if (s.centeredFor() != seat) moveSound(seat < 0 ? s.driverUs : s.passengerUs, true);
    }

    /** The sound one step left (-1) or right (1): 0.1 ms. */
    private void stepSound(int dir) {
        moveSound(EqSettings.clamp(s.moveUs + dir * EqSettings.MOVE_STEP, -EqSettings.MOVE_MAX, EqSettings.MOVE_MAX), true);
    }

    /** 0.8.4: the sound moved (us, more than 0 to the right); done when the finger lifts. */
    private void moveSound(int us, boolean done) {
        if (s.moveUs != us) {
            // (only a move that stood for a while is what was wanted there, not one the arrows or a drag passed)
            long now = SystemClock.uptimeMillis();
            if (now - movedAt >= 2000) s.remember();
            movedAt = now;
            s.moveUs = us;
            engine.update(s);
            updatePositionViews();
            moveDirty = true;
        }
        if (done) {
            posSlider.setValue(s.movePct());
            if (moveDirty) {
                moveDirty = false;
                saveNow();
                EqLog.i("positional sound: " + s.moveTitle() + ", " + s.moveText() + " (L " + s.delayUs(true) + " us, R " + s.delayUs(false) + " us)");
            }
        }
    }

    private boolean moveDirty;
    private long movedAt = -2000; // when the sound was last moved on this screen

    /** 0.7.8: the stereo width -/+ (10 % steps, 0 to 150 %). */
    private void stepWidth(int dir) {
        setWidth(EqSettings.clamp(s.width + dir * EqSettings.WIDTH_STEP, EqSettings.WIDTH_MIN, EqSettings.WIDTH_MAX));
    }

    /** 0.7.8: the stereo width, percent (100 = off, as recorded). */
    private void setWidth(int pct) {
        setWidth(pct, true);
    }

    private boolean widthDirty;

    private void setWidth(int pct, boolean done) {
        if (s.width != pct) {
            s.width = pct;
            engine.update(s);
            updatePositionViews();
            widthDirty = true;
        }
        if (done && widthDirty) {
            widthDirty = false;
            saveNow();
            if (xpanel != null) xpanel.setValues(s);
            EqLog.i("stereo width " + s.width + "%");
            msNote();
        }
    }

    /** 0.7.8: mono bass below hz (0 = off). */
    private void setMono(int hz) {
        if (s.monoHz == hz) return;
        s.monoHz = hz;
        engine.update(s);
        saveNow();
        updatePositionViews();
        if (xpanel != null) xpanel.setValues(s);
        EqLog.i("mono bass " + (hz > 0 ? "below " + hz + " Hz" : "off"));
        msNote();
    }

    /** Once per screen: the stereo settings need this version's filter, which the next car start loads. */
    private boolean msNoted;
    private void msNote() {
        if (msNoted || !engine.attached() || engine.msFilter() || (s.width == 100 && s.monoHz == 0)) return;
        msNoted = true;
        overlay.show(L.s(R.string.msg_stereo_later), Overlay.INFO);
    }

    private void updatePositionViews() {
        int dl = s.delayUs(true), dr = s.delayUs(false);
        int d = Math.max(dl, dr);
        car.setMove(s.centeredFor(), s.movePct(), d / 1000f);
        car.setWidth(s.width);
        posSlider.setValue(s.movePct());
        setText(posTitle, L.say(s.moveTitle()));
        // (0.7.8: one line either way, for the stereo rows below)
        boolean later = !s.eqOn && engine != null && engine.attached() && !engine.restFilter() && s.restSet(4);
        setText(posDetail, later ? L.s(R.string.pos_later) : d == 0 ? L.s(R.string.pos_same_time)
                : L.s(dl > 0 ? R.string.pos_left_waits : R.string.pos_right_waits, String.format(Locale.US, "%.1f", d / 1000.0),
                        String.format(Locale.US, "%.0f", d / 1e6 * EqSettings.SPEED_OF_SOUND * 100)));
        if (stereoValue != null) {
            boolean msLater = engine != null && engine.attached() && !engine.msFilter() && (s.width != 100 || s.monoHz != 0);
            setText(stereoValue, (s.width == 100 ? L.s(R.string.pos_width_off) : L.s(R.string.pos_width_pct, s.width) + "  "
                    + L.s(s.width == 0 ? R.string.pos_width_mono : s.width > 100 ? R.string.pos_width_wider : R.string.pos_width_narrower))
                    + (msLater ? " · " + L.s(R.string.pos_next_start) : ""));
            Ui.chipSelected(widthOffChip, s.width == 100);
            setText(monoValue, s.monoHz > 0 ? L.s(R.string.pos_mono_below, s.monoHz) : L.s(R.string.pos_mono_off));
            for (int i = 0; i < monoChips.length; i++) Ui.chipSelected(monoChips[i], s.monoHz == EqSettings.MONO_CHOICES[i]);
        }
        setText(moveValue, L.say(s.moveText()));
        Ui.chipSelected(moveOffChip, s.moveUs == 0);
        enableStep(moveLeft, s.moveUs > -EqSettings.MOVE_MAX);
        enableStep(moveRight, s.moveUs < EqSettings.MOVE_MAX);
        for (int i = 0; i < posChips.length; i++) Ui.chipSelected(posChips[i], s.centeredFor() == 2 * i - 1);
    }

    private static void enableStep(TextView b, boolean on) {
        if (b.isEnabled() == on) return;
        b.setEnabled(on);
        b.setTextColor(on ? Ui.ON_PRIMARY_CONTAINER : Ui.ON_SURFACE_VAR);
    }

    // ------------------------------------------------------------------ Loudness

    private boolean loudNoted;

    /** A Loudness setting changed (done: saved and logged; a drag saves at finger-up). */
    private void loudChanged(String what, boolean done) {
        if (s.liftPreset != Loudness.CUSTOM) s.liftPreset = Loudness.presetOf(s);
        engine.update(s);
        updateLoudViews();
        if (done) {
            saveNow();
            EqLog.i("loudness " + what + ": " + Loudness.describe(s));
            if (!loudNoted && s.liftOn && engine.attached() && !engine.loudFilter()) {
                loudNoted = true;
                overlay.show(L.s(R.string.msg_loud_later), Overlay.INFO);
            }
        }
    }

    private void setLoud(boolean on) {
        if (s.liftOn == on) return;
        s.liftOn = on;
        loudChanged(on ? "on" : "off", true);
    }

    private void setLoudPreset(int p) {
        if (p == Loudness.CUSTOM) {
            // Custom keeps the values; it only says they are one's own
            s.liftPreset = Loudness.CUSTOM;
            saveNow();
            updateLoudViews();
            return;
        }
        Loudness.applyPreset(s, p);
        loudChanged("preset " + Loudness.PRESET_NAMES[p], true);
    }

    private void stepLoud(boolean bass, int dir) {
        if (bass) s.bassLift = EqSettings.clamp(s.bassLift + dir * Loudness.STEP_CDB, 0, Loudness.BASS_MAX);
        else s.trebleLift = EqSettings.clamp(s.trebleLift + dir * Loudness.STEP_CDB, 0, Loudness.TREBLE_MAX);
        s.liftPreset = Loudness.CUSTOM;
        loudChanged(bass ? "bass" : "treble", true);
    }

    private void nextLoudHz(boolean bass) {
        if (bass) s.bassLiftHz = Loudness.next(Loudness.LOW_MIDPOINTS, s.bassLiftHz);
        else s.trebleLiftHz = Loudness.next(Loudness.HIGH_MIDPOINTS, s.trebleLiftHz);
        s.liftPreset = Loudness.CUSTOM;
        loudChanged(bass ? "bass frequency" : "treble frequency", true);
    }

    private void stepLoudRange(boolean lowPoint, int dir) {
        if (lowPoint) s.lowVol = EqSettings.clamp(s.lowVol + dir, 0, s.normalVol - Loudness.MIN_SPAN);
        else s.normalVol = EqSettings.clamp(s.normalVol + dir, s.lowVol + Loudness.MIN_SPAN, Loudness.VOL_MAX);
        s.liftPreset = Loudness.CUSTOM;
        loudChanged(lowPoint ? "low volume" : "normal volume", true);
    }

    public void onLoudRange(int low, int normal, boolean done) {
        s.lowVol = low;
        s.normalVol = normal;
        s.liftPreset = Loudness.CUSTOM;
        loudChanged("range (dragged)", done);
    }

    private void setLoudHead(boolean preamp) {
        if (s.liftLowersPreamp == preamp) return;
        s.liftLowersPreamp = preamp;
        loudChanged("headroom", true);
    }

    /** The readout and the graph's volume line (also called by the engine's fast poll while the page is shown). */
    private void updateLiftReadout() {
        if (liftReadout == null) return;
        int vol = engine.loudVolume();
        String pr = engine.loudProblem();
        String t;
        if (vol < 0) t = pr.length() > 0 ? L.s(R.string.loud_not_read, L.say(pr)) : L.s(R.string.loud_reading);
        else {
            boolean cp = CarPlayEq.playing(engine.cpLive());
            t = L.s(cp ? R.string.loud_now_carplay : R.string.loud_now, vol)
                    + " · " + L.s(R.string.loud_now_bass, Loudness.db(s.liftOn ? Loudness.nowLo : 0))
                    + " · " + L.s(R.string.loud_now_treble, Loudness.db(s.liftOn ? Loudness.nowHi : 0));
            if (!s.liftOn) t += " · " + L.s(R.string.loud_now_off);
            else if (engine.attached() && !liftPlays(cp ? CarPlayEq.lib(engine.cpLive()) : -1))
                t += " · " + L.s(R.string.loud_next_start);
        }
        setText(liftReadout, t);
        liftReadout.setTextColor(s.liftOn ? Ui.ON_SURFACE : Ui.ON_SURFACE_VAR);
        loudGraph.setValues(s.liftOn, s.bassLift, s.trebleLift, s.lowVol, s.normalVol, vol);
        int mg = guardNow();
        String g = mg < 9990
                ? L.s(R.string.loud_head_guard, String.format(Locale.US, "%.1f", 20 * Math.log10(Math.max(1, mg) / 10000.0)))
                : L.s(R.string.loud_head_guard_idle);
        setText(loudHeadSub, s.liftLowersPreamp
                ? L.s(R.string.loud_head_preamp, String.format(Locale.US, "%.1f", Math.max(s.bassLift, s.trebleLift) / 100.0))
                : s.guard ? g : L.s(R.string.loud_head_guard_off));
    }

    private void updateLoudViews() {
        if (swLoud == null) return;
        swLoud.setOn(s.liftOn, true);
        setText(liftOnLabel, L.s(s.liftOn ? R.string.loud_on : R.string.loud_off));
        setText(lowValue, "≤ " + s.lowVol);
        setText(normalValue, "≥ " + s.normalVol);
        setText(bassLiftValue, L.num(Loudness.db(s.bassLift)));
        setText(bassLiftSub, L.s(R.string.loud_shelf_below, Loudness.hz(s.bassLiftHz)));
        setText(bassLiftHz, L.num(Loudness.hz(s.bassLiftHz)));
        setText(trebleLiftValue, L.num(Loudness.db(s.trebleLift)));
        setText(trebleLiftSub, L.s(R.string.loud_shelf_above, Loudness.hz(s.trebleLiftHz)));
        setText(trebleLiftHz, L.num(Loudness.hz(s.trebleLiftHz)));
        for (int i = 0; i < liftPresetChips.length; i++) Ui.chipSelected(liftPresetChips[i], s.liftPreset == i);
        Ui.chipSelected(loudHeadChips[0], !s.liftLowersPreamp);
        Ui.chipSelected(loudHeadChips[1], s.liftLowersPreamp);
        updateLiftReadout();
    }

    private void addSteppers(LinearLayout row, View.OnClickListener minus, View.OnClickListener plus) {
        row.addView(Ui.button(this, "−", Ui.TONAL, minus), lp(dp(64), dp(46), 0));
        row.addView(new View(this), lp(dp(8), 1, 0));
        row.addView(Ui.button(this, "+", Ui.TONAL, plus), lp(dp(64), dp(46), 0));
    }

    /** One lift row: "Bass +6.0 dB" over its shelf, the frequency chip (a tap moves to the next), then - and +. */
    private LinearLayout loudRow(String title, final boolean bass) {
        LinearLayout row = new FitRow(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tl = new LinearLayout(this);
        tl.setGravity(Gravity.BOTTOM);
        tl.addView(Ui.text(this, title, 18, Ui.ON_SURFACE, false));
        TextView v = Ui.text(this, "", 19, Ui.ON_SURFACE, true);
        v.setPadding(dp(10), 0, 0, 0);
        tl.addView(v);
        tx.addView(tl);
        TextView sub = Ui.text(this, "", 15, Ui.ON_SURFACE_VAR, false);
        sub.setPadding(0, dp(4), 0, 0);
        sub.setSingleLine(true);
        tx.addView(sub);
        row.addView(tx, lp(0, WRAP, 1f));
        TextView hz = Ui.chip(this, "", new View.OnClickListener() {
            public void onClick(View vw) {
                nextLoudHz(bass);
            }
        });
        Ui.chipSelected(hz, true);
        LinearLayout.LayoutParams hl = lp(WRAP, dp(42), 0);
        hl.setMargins(0, 0, dp(10), 0);
        row.addView(hz, hl);
        addSteppers(row, new View.OnClickListener() {
            public void onClick(View vw) {
                stepLoud(bass, -1);
            }
        }, new View.OnClickListener() {
            public void onClick(View vw) {
                stepLoud(bass, 1);
            }
        });
        if (bass) {
            bassLiftValue = v;
            bassLiftSub = sub;
            bassLiftHz = hz;
        } else {
            trebleLiftValue = v;
            trebleLiftSub = sub;
            trebleLiftHz = hz;
        }
        return row;
    }

    private View buildLoudPage() {
        LinearLayout pg = pageLayout();
        LinearLayout h = headerLine(L.s(R.string.loud_title), L.s(R.string.loud_sub));
        swLoud = new MSwitch(this);
        swLoud.setListener(new MSwitch.Listener() {
            public void onSwitch(MSwitch sw, boolean on) {
                setLoud(on);
            }
        });
        h.addView(new View(this), lp(dp(20), 1, 0));
        liftOnLabel = Ui.text(this, L.s(R.string.loud_off), 18, Ui.ON_SURFACE, true);
        liftOnLabel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                swLoud.performClick();
            }
        });
        h.addView(liftOnLabel);
        h.addView(swLoud, lp(dp(68), dp(44), 0));
        pg.addView(h, lp(MATCH, dp(HEADER_DP), 0));
        LinearLayout cols = new LinearLayout(this);
        cols.setBaselineAligned(false);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams clp = lp(MATCH, 0, 1f);
        clp.setMargins(0, dp(10), 0, 0);
        pg.addView(cols, clp);

        // the graph card: the readout, the graph, and the range's steppers under a divider
        LinearLayout gc = Ui.card(this, null);
        liftReadout = Ui.text(this, "", 16, Ui.ON_SURFACE, false);
        liftReadout.setSingleLine(true);
        liftReadout.setEllipsize(TextUtils.TruncateAt.END);
        gc.addView(liftReadout);
        loudGraph = new LoudGraph(this);
        loudGraph.setListener(this);
        LinearLayout.LayoutParams gl = lp(MATCH, 0, 1f);
        gl.setMargins(0, dp(8), 0, dp(8));
        gc.addView(loudGraph, gl);
        gc.addView(Ui.divider(this));
        LinearLayout rr = new FitRow(this);
        rr.setGravity(Gravity.CENTER_VERTICAL);
        rr.setPadding(0, dp(10), 0, 0);
        rr.addView(Ui.text(this, L.s(R.string.loud_low), 17, Ui.ON_SURFACE, false));
        lowValue = Ui.text(this, "", 19, Ui.ON_SURFACE, true);
        lowValue.setPadding(dp(10), 0, 0, 0);
        rr.addView(lowValue, lp(0, WRAP, 1f));
        addSteppers(rr, new View.OnClickListener() {
            public void onClick(View v) {
                stepLoudRange(true, -1);
            }
        }, new View.OnClickListener() {
            public void onClick(View v) {
                stepLoudRange(true, 1);
            }
        });
        rr.addView(new View(this), lp(dp(26), 1, 0));
        rr.addView(Ui.text(this, L.s(R.string.loud_normal), 17, Ui.ON_SURFACE, false));
        normalValue = Ui.text(this, "", 19, Ui.ON_SURFACE, true);
        normalValue.setPadding(dp(10), 0, 0, 0);
        rr.addView(normalValue, lp(0, WRAP, 1f));
        addSteppers(rr, new View.OnClickListener() {
            public void onClick(View v) {
                stepLoudRange(false, -1);
            }
        }, new View.OnClickListener() {
            public void onClick(View v) {
                stepLoudRange(false, 1);
            }
        });
        gc.addView(rr);
        cols.addView(gc, lp(0, MATCH, 1.27f));
        cols.addView(new View(this), lp(dp(16), 1, 0));

        // the settings card: Lift Strength, its presets, bass, treble, headroom
        LinearLayout sc = Ui.card(this, null);
        sc.addView(Ui.text(this, L.s(R.string.loud_strength), 19, Ui.ON_SURFACE, true));
        LinearLayout chips = new FitRow(this);
        chips.setPadding(0, dp(12), 0, dp(12));
        for (int i = 0; i < liftPresetChips.length; i++) {
            final int p = i;
            liftPresetChips[i] = Ui.chip(this, L.say(Loudness.PRESET_NAMES[i]), new View.OnClickListener() {
                public void onClick(View v) {
                    setLoudPreset(p);
                }
            });
            LinearLayout.LayoutParams cl = lp(WRAP, dp(42), 0);
            cl.setMargins(0, 0, dp(8), 0);
            chips.addView(liftPresetChips[i], cl);
        }
        sc.addView(chips);
        sc.addView(Ui.divider(this));
        sc.addView(loudRow(L.s(R.string.loud_bass), true));
        sc.addView(Ui.divider(this));
        sc.addView(loudRow(L.s(R.string.loud_treble), false));
        sc.addView(Ui.divider(this));
        LinearLayout hr = new FitRow(this);
        hr.setGravity(Gravity.CENTER_VERTICAL);
        hr.setPadding(0, dp(10), 0, 0);
        hr.addView(Ui.text(this, L.s(R.string.loud_headroom), 18, Ui.ON_SURFACE, false), lp(0, WRAP, 1f));
        String[] hn = {L.s(R.string.loud_head_guard_chip), L.s(R.string.loud_head_preamp_chip)};
        for (int i = 0; i < 2; i++) {
            final boolean pre = i == 1;
            loudHeadChips[i] = Ui.chip(this, hn[i], new View.OnClickListener() {
                public void onClick(View v) {
                    setLoudHead(pre);
                }
            });
            LinearLayout.LayoutParams cl = lp(WRAP, dp(42), 0);
            cl.setMargins(i == 0 ? 0 : dp(8), 0, 0, 0);
            hr.addView(loudHeadChips[i], cl);
        }
        sc.addView(hr);
        loudHeadSub = Ui.text(this, "", 15, Ui.ON_SURFACE_VAR, false);
        loudHeadSub.setPadding(0, dp(8), 0, 0);
        loudHeadSub.setSingleLine(true);
        loudHeadSub.setEllipsize(TextUtils.TruncateAt.END);
        sc.addView(loudHeadSub);
        cols.addView(L.longer() ? scroller(sc) : sc, lp(0, MATCH, 1f));
        return pg;
    }

    // ------------------------------------------------------------------ status read on the background thread

    /** Everything the screen shows that comes from files. Read by gather() on the background thread. */
    static final class Snap {
        BootStatus bs = BootStatus.empty();
        int msPid = -1;
        OutState out = new OutState();
        CpwFail cpwFail = new CpwFail();
        CpwState cpw = new CpwState();
        ConvState conv = new ConvState();
        String want = "4";
        boolean rate48 = true;
        String rate48Cut, convCut, convFallback;
        String lastTrace, alsa;
        boolean[] userHas = new boolean[EqSettings.USER_SLOTS];
        long lastRestart = -1;
        int latencyMs = -1;
        /** 0.8.1: the main link's buffer (frames) and rate, for when the live view's readings are heard (0: not known). */
        int linkBuf, linkRate;
        /** This start is the install's: its audio server cannot have EQ Engine's filter yet. */
        boolean justInstalled;
        /** The running audio server read the factory effects list before the boot step's overlay (state/late_list). */
        boolean lateList;
        String lateKey = "";
        boolean read;
    }

    private static int lastLatencyMs = -1, lastLinkBuf, lastLinkRate;

    /** On the background thread only. */
    static Snap gather(Context ctx) {
        Snap n = new Snap();
        n.bs = BootStatus.read();
        n.msPid = Root.mediaserverPid();
        n.out = readOut(n.msPid);
        n.cpwFail = readCpwFail();
        n.cpw = readCpw();
        n.conv = convState(n.msPid);
        n.want = EqSettings.readConverter(ctx);
        n.rate48 = EqSettings.readRate48(ctx);
        n.rate48Cut = n.rate48 ? null : cutReason(EqSettings.rate48File(ctx), new File(STATE + "/rate48_cut"));
        n.convCut = cutReason(EqSettings.converterFile(ctx), new File(STATE + "/conv_cut"));
        String fb = Root.readFirstLine(new File(STATE + "/conv_fallback"));
        n.convFallback = fb == null ? null : fb.trim();
        n.lastTrace = lastTrace();
        n.alsa = Root.readFirstLine(new File(LAB + "/alsa_summary.txt"));
        for (int i = 0; i < n.userHas.length; i++) n.userHas[i] = EqSettings.loadUser(ctx, i + 1) != null;
        String lr = Root.readFirstLine(new File(STATE + "/last_restart"));
        try {
            n.lastRestart = lr == null ? -1 : Long.parseLong(lr.trim());
        } catch (NumberFormatException ignored) {
        }
        n.latencyMs = linkLatencyMs();
        n.linkBuf = lastLinkBuf;
        n.linkRate = lastLinkRate;
        // the boot step marks the install's start "installed" (state/lastboot) and says so in its reason
        String lb = Root.readFirstLine(new File(STATE + "/lastboot"));
        String bid = n.bs.get("boot_id");
        n.justInstalled = n.bs.get("reason").contains("just installed")
                || lb != null && bid.length() > 0 && lb.trim().equals(bid + " installed");
        // "<boot id> <audio server pid>": only while that audio server is the running one
        String ll = Root.readFirstLine(new File(STATE + "/late_list"));
        if (ll != null && bid.length() > 0) {
            String[] p = ll.trim().split(" ");
            if (p.length == 2 && p[0].equals(bid) && p[1].equals(String.valueOf(n.msPid))) {
                n.lateList = true;
                n.lateKey = ll.trim();
            }
        }
        n.read = true;
        return n;
    }

    /** Why the boot step changed a setting, while that is still the last change to it (they are written together). */
    private static String cutReason(File setting, File cut) {
        String why = Root.readFirstLine(cut);
        if (why == null) return null;
        long d = setting.lastModified() - cut.lastModified();
        return d > 5000 || d < -5000 ? null : why.trim();
    }

    /**
     * How long the main link takes to play what is written to it now: the frames waiting in its
     * buffer ("delay" in the kernel's status) over its rate. Kept from the last time it ran.
     */
    private static int linkLatencyMs() {
        int delay = -1, rate = -1;
        boolean running = false;
        for (String l : Root.readLines(new File("/proc/asound/card0/pcm2p/sub0/status"), 20)) {
            if (l.startsWith("state:")) running = l.contains("RUNNING");
            else if (l.startsWith("delay")) delay = parseAfterColon(l);
        }
        int buf = -1;
        if (running && delay >= 0) {
            for (String l : Root.readLines(new File("/proc/asound/card0/pcm2p/sub0/hw_params"), 20)) {
                if (l.startsWith("rate:")) rate = parseAfterColon(l);
                else if (l.startsWith("buffer_size:")) buf = parseAfterColon(l);
            }
        }
        if (running && delay >= 0 && rate >= 8000) lastLatencyMs = (int) (delay * 1000L / rate);
        if (running && buf > 0 && rate >= 8000) {
            lastLinkBuf = buf;
            lastLinkRate = rate;
        }
        return lastLatencyMs;
    }

    private static int parseAfterColon(String l) {
        int c = l.indexOf(':');
        if (c < 0) return -1;
        String t = l.substring(c + 1).trim();
        int sp = t.indexOf(' ');
        if (sp > 0) t = t.substring(0, sp);
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Reads the status again on the background thread, then shows it. */
    private void refresh() {
        if (snapPending) {
            snapAgain = true;
            return;
        }
        snapPending = true;
        final Context ctx = getApplicationContext();
        Bg.run(new Runnable() {
            public void run() {
                final Snap n = gather(ctx);
                Bg.main(new Runnable() {
                    public void run() {
                        snapPending = false;
                        applySnap(n);
                        if (snapAgain) {
                            snapAgain = false;
                            refresh();
                        }
                    }
                });
            }
        });
    }

    private String converter() {
        return convWant != null ? convWant : snap.want;
    }

    private boolean rate48() {
        return rate48Want != null ? rate48Want : snap.rate48;
    }

    // ------------------------------------------------------------------ converter

    /**
     * The converter the running audio server uses. Android reads af.resampler.quality once per audio
     * server start, when it first converts audio, and logs "forcing AudioResampler quality to N"
     * then. That line (matched to the running server by its pid) is the truth; until it exists, the
     * property is what the server will use.
     */
    static final class ConvState {
        int pid = -1;
        String confirmed, confirmedAt, pending;
        /** This audio server set up its converter without EQ Engine's tables (Android logs it once). */
        boolean sincMissed;
        /** Confirmed by EQ Engine's tables converting audio in this server, not by its log line. */
        boolean byTables;

        String now() {
            return confirmed != null ? confirmed : pending;
        }
    }

    /** For the log (convShown: for the screen). */
    static String convName(String q) {
        return "4".equals(q) ? "very high quality" : "3".equals(q) ? "high quality" : "0".equals(q) ? "Android default"
                : q == null || q.length() == 0 ? "not set" : "quality " + q;
    }

    private static String convShown(String q) {
        return "4".equals(q) ? L.s(R.string.conv_name_vhq) : "3".equals(q) ? L.s(R.string.conv_name_high)
                : "0".equals(q) ? L.s(R.string.conv_name_stock)
                : q == null || q.length() == 0 ? L.s(R.string.conv_name_unset) : L.s(R.string.conv_name_other, q);
    }

    /** Of three texts that differ by the converter, the one for q. */
    private static int convText(String q, int stock, int high, int vhq) {
        return "4".equals(q) ? vhq : "3".equals(q) ? high : stock;
    }

    /** A text with the time the audio server confirmed its converter, or the plain one when it did not (at null). */
    private static String convAt(int plain, int withTime, String at) {
        return at == null ? L.s(plain) : L.s(withTime, at);
    }

    /** pid in a "-v time" log line: "... E/Tag(  123): ..." after the given tag, or -1. */
    private static int logPid(String line, String tag) {
        int a = line.indexOf(tag + "(");
        int b = a < 0 ? -1 : line.indexOf(')', a);
        if (b < 0) return -1;
        try {
            return Integer.parseInt(line.substring(a + tag.length() + 1, b).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String sysprop(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            return (String) sp.getMethod("get", String.class).invoke(null, key);
        } catch (Throwable t) {
            return null;
        }
    }

    /** On the background thread: the converter state of audio server msPid from its log copies. */
    static ConvState convState(int msPid) {
        ConvState c = new ConvState();
        c.pending = sysprop("af.resampler.quality");
        c.pid = msPid;
        if (c.pid <= 0) return c;
        for (String path : new String[] {
                "/dev/eqengine/resampler.log",
                STATE + "/resampler.log.1",
                STATE + "/resampler.log",
                STATE + "/resampler_now.log"}) {
            BufferedReader r = null;
            try {
                r = new BufferedReader(new FileReader(path));
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.indexOf("Could not open audio-resampler") >= 0) {
                        if (logPid(line, "AudioResamplerSinc") == c.pid) c.sincMissed = true;
                        continue;
                    }
                    int i = line.indexOf("forcing AudioResampler quality to ");
                    if (i < 0) continue;
                    if (logPid(line, "AudioResampler") != c.pid) continue;
                    c.confirmed = line.substring(i + 34).trim();
                    c.confirmedAt = line.length() >= 14 ? line.substring(6, 14) : "";
                }
            } catch (Throwable ignored) {
            } finally {
                Root.close(r);
            }
        }
        return c;
    }

    /**
     * The snapshot's converter state, plus what the filter in the audio server knows: EQ Engine's
     * tables are asked for only while Android converts with very high quality, so converted blocks
     * confirm it even when the audio server's own log line is missing.
     */
    private ConvState convStateNow() {
        ConvState c = snap.conv;
        if (c.confirmed == null) {
            int[] st = engine.vhqStatus();
            if (st != null && st[0] == 1 && st[2] + st[3] > 0) {
                c.confirmed = "4";
                c.byTables = true;
            }
        }
        return c;
    }

    private static final String[] CONV_Q = {"0", "3", "4"};
    private static final int[] CONV_LABEL = {R.string.set_conv_stock, R.string.set_conv_high, R.string.set_conv_vhq};

    /**
     * What the converter does in the running audio server:
     * {line for the Status tile (null = nothing to add), line for Settings, "warn" or ""}.
     */
    private String[] convStatus(ConvState c, String want) {
        String run = c.now();
        String at = c.confirmed != null && !c.byTables ? c.confirmedAt : null;
        String cut = snap.convCut;
        if (cut != null) {
            return new String[] {L.s(convText(want, R.string.status_conv_stepped_stock, R.string.status_conv_stepped_high,
                    R.string.status_conv_stepped_vhq)), L.s(convText(want, R.string.set_conv_stepped_stock,
                    R.string.set_conv_stepped_high, R.string.set_conv_stepped_vhq), L.say(cut)), "warn"};
        }
        String fallback = snap.convFallback;
        if ("4".equals(want) && fallback != null && !"4".equals(run)) {
            return new String[] {L.s(R.string.status_conv_fallback), L.s(R.string.set_conv_fallback, L.say(fallback)), "warn"};
        }
        if (run != null && !run.equals(want)) {
            return new String[] {null, at == null ? L.s(R.string.set_conv_next, convShown(run), convShown(want))
                    : L.s(R.string.set_conv_next_at, convShown(run), at, convShown(want)), ""};
        }
        if ("3".equals(run)) return new String[] {null, convAt(R.string.set_conv_using_high, R.string.set_conv_using_high_at, at), ""};
        if ("0".equals(run)) return new String[] {null, convAt(R.string.set_conv_using_stock, R.string.set_conv_using_stock_at, at), ""};
        if (!"4".equals(run)) return new String[] {null, L.s(R.string.set_conv_not_set), ""};
        int[] st = engine.vhqStatus();
        // st[2], st[3]: blocks Android converted with the tables (it asks for them only in very high quality)
        if (st != null && st[0] == 1 && st[2] + st[3] > 0) {
            return new String[] {L.s(R.string.status_conv_in_use), at == null ? L.s(R.string.set_conv_in_use, st[4])
                    : L.s(R.string.set_conv_in_use_at, st[4], at), ""};
        }
        if (c.sincMissed) {
            return new String[] {L.s(R.string.status_conv_missed), L.s(R.string.set_conv_missed), "warn"};
        }
        if (st != null && st[0] == -1) {
            return new String[] {L.s(R.string.status_conv_load_failed), L.s(R.string.set_conv_load_failed), "warn"};
        }
        if (st != null && st[0] == 0) {
            return new String[] {L.s(R.string.status_conv_not_loaded), L.s(R.string.set_conv_not_loaded), "warn"};
        }
        if (c.confirmed == null) {
            return new String[] {L.s(R.string.status_conv_waiting),
                    L.s(st != null ? R.string.set_conv_waiting_loaded : R.string.set_conv_waiting), ""};
        }
        if (st != null && st[0] == 1) {
            return new String[] {L.s(R.string.status_conv_ready), convAt(R.string.set_conv_ready, R.string.set_conv_ready_at, at), ""};
        }
        if (st == null) {
            return new String[] {L.s(R.string.status_conv_no_eq), convAt(R.string.set_conv_no_eq, R.string.set_conv_no_eq_at, at), ""};
        }
        return new String[] {L.s(R.string.status_conv_unconfirmed),
                convAt(R.string.set_conv_unconfirmed, R.string.set_conv_unconfirmed_at, at), ""};
    }

    private void syncConverterViews() {
        ConvState c = convStateNow();
        String want = converter();
        String shown = restarting && convTarget != null ? convTarget : want;
        for (int i = 0; i < 3; i++) {
            Ui.chipSelected(convChips[i], CONV_Q[i].equals(shown));
            convChips[i].setAlpha(restarting ? 0.45f : 1f);
        }
        String[] v = convStatus(c, want);
        if (restarting) {
            setText(convLine, L.s(convTarget == null ? R.string.set_conv_restarting : convText(convTarget,
                    R.string.set_conv_switching_stock, R.string.set_conv_switching_high, R.string.set_conv_switching_vhq)));
            convLine.setTextColor(Ui.SECONDARY);
        } else {
            // (at 48 kHz Android Auto's music is not converted at all; the 48 kHz row says so)
            // the converter is for Android's audio only: CarPlay plays at its own rate, never converted (0.7.3)
            setText(convLine, v[1] + (v[1].length() > 0 ? " · " : "") + L.s(R.string.set_conv_carplay));
            convLine.setTextColor("warn".equals(v[2]) ? Ui.WARN : Ui.ON_SURFACE_VAR);
        }
    }

    private void askConverter(final String q) {
        syncConverterViews(); // the chips show the saved choice until a choice is made
        if (busy || restarting) {
            overlay.show(L.s(R.string.msg_busy), Overlay.WARN);
            return;
        }
        if (q.equals(converter())) return;
        if (!swMaster.isOn()) {
            overlay.show(L.s(R.string.msg_conv_engine_off), Overlay.WARN);
            return;
        }
        String body = L.s(convText(q, R.string.dlg_conv_body_stock, R.string.dlg_conv_body_high, R.string.dlg_conv_body_vhq)) + " "
                + L.s(R.string.dlg_conv_body_all);
        overlay.confirm(L.s(convText(q, R.string.dlg_conv_title_stock, R.string.dlg_conv_title_high, R.string.dlg_conv_title_vhq)),
                body, L.s(R.string.dlg_conv_later), new Runnable() {
            public void run() {
                setConverter(q, false);
            }
        }, L.s(R.string.dlg_conv_now), new Runnable() {
            public void run() {
                setConverter(q, true);
            }
        });
    }

    /** Saves the converter choice; now = restart Android's audio with it, else from the next audio server start. */
    private void setConverter(final String q, final boolean now) {
        if (now && !canRestartNow()) return;
        final String before = converter();
        convWant = q;
        syncConverterViews();
        EqSettings.writeConverter(this, q, new EqSettings.Saved() {
            public void saved(boolean ok) {
                convWant = null;
                if (!ok) {
                    overlay.show(L.s(R.string.msg_not_saved), Overlay.ERROR);
                    snap.want = before;
                    syncConverterViews();
                    return;
                }
                snap.want = q;
                if (now) {
                    EqLog.i("converter set to " + convName(q) + "; restarting Android's audio");
                    convTarget = q;
                    restartAudio(q, L.s(convText(q, R.string.msg_conv_now_stock, R.string.msg_conv_now_high,
                            R.string.msg_conv_now_vhq)));
                } else {
                    EqLog.i("converter set to " + convName(q) + " from the next audio restart or car start");
                    rootAsync(ACT + " conv " + q, null, 0, new Done() {
                        public void done(boolean ok2, String out) {
                            // (a failure is shown by rootAsync; the choice goes back to what it was)
                            if (!ok2) {
                                snap.want = before;
                                EqSettings.writeConverter(MainActivity.this, before, null);
                            } else {
                                overlay.show(L.s(convText(q, R.string.msg_conv_later_stock, R.string.msg_conv_later_high,
                                        R.string.msg_conv_later_vhq)), Overlay.OK);
                            }
                            syncConverterViews();
                        }
                    });
                }
                syncConverterViews();
            }
        });
    }

    // ------------------------------------------------------------------ EQ on CarPlay (Settings, Diagnostics)

    /** act.sh cpwatch's state (state/cpwatch) and the watch's own status in the CarPlay app. */
    static final class CpwState {
        String state = "", note = "", pid = "";
        /** the stream on the main link (or the newest output), as one line; null before any */
        String main;
        int streams = -1;
        /** the watch's own state in the app (watching, not watching, failed) and HMG-API's hooks there (yes, no, ?) */
        String wstate = "", hmgapi = "";

        /** Turned on (0.6.10: it is laid over at each car start until it is turned off). */
        boolean on() {
            return "on".equals(state) || "waiting".equals(state) || "pending".equals(state);
        }
    }

    private static final String CPW = "/dev/eqengine/cpw";

    /** On the background thread. */
    private static CpwState readCpw() {
        CpwState c = new CpwState();
        for (String line : Root.readLines(new File(STATE + "/cpwatch"), 10)) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq), v = line.substring(eq + 1).trim();
            if (k.equals("state")) c.state = v;
            else if (k.equals("note")) c.note = v;
            else if (k.equals("pid")) c.pid = v;
        }
        if ("on".equals(c.state) && c.pid.matches("[0-9]+")) {
            for (String line : Root.readLines(new File(CPW + "/status." + c.pid), 40)) {
                if (line.startsWith("main=")) c.main = cpwSummary(line.substring(5));
                else if (line.startsWith("state=")) c.wstate = line.substring(6).trim();
                else if (line.startsWith("hmgapi=")) c.hmgapi = line.substring(7).trim();
                else if (line.startsWith("streams=")) {
                    try {
                        c.streams = Integer.parseInt(line.substring(8).trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return c;
    }

    /** "s1 card=0 device=2 dir=out rate=44100 ... state=open ... fps=44098 peak_db=-3.1" -> one line */
    static String cpwSummary(String line) {
        String card = "", dev = "", rate = "", fps = null, peak = null, st = "";
        for (String f : line.split(" ")) {
            if (f.startsWith("card=")) card = f.substring(5);
            else if (f.startsWith("device=")) dev = f.substring(7);
            else if (f.startsWith("rate=")) rate = f.substring(5);
            else if (f.startsWith("fps=")) fps = f.substring(4);
            else if (f.startsWith("peak_db=")) peak = f.substring(8);
            else if (f.startsWith("state=")) st = f.substring(6);
        }
        StringBuilder b = new StringBuilder();
        b.append("0".equals(card) && "2".equals(dev) ? L.s(R.string.diag_cp_main_link, rate)
                : L.s(R.string.diag_cp_other_link, card, dev, rate));
        if (fps != null && !fps.equals("0")) b.append(", ").append(L.s(R.string.diag_cp_measured, fps));
        if (peak != null) b.append(", ").append(L.s(R.string.diag_cp_peak, peak));
        if (st.equals("closed")) b.append(' ').append(L.s(R.string.diag_cp_closed));
        return b.toString();
    }

    /** state/cpw_failed (act.sh, 0.7.4): the last time EQ on CarPlay turned itself off; id "" when never. */
    static final class CpwFail {
        String id = "", when = "", why = "";
    }

    /** On the background thread. */
    private static CpwFail readCpwFail() {
        CpwFail f = new CpwFail();
        for (String line : Root.readLines(new File(STATE + "/cpw_failed"), 10)) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq), v = line.substring(eq + 1).trim();
            if (k.equals("id")) f.id = v;
            else if (k.equals("when")) f.when = v;
            else if (k.equals("why")) f.why = v;
        }
        return f;
    }

    /** The Settings switch and its line, and the Diagnostics CarPlay card. */
    private void syncCpwViews() {
        CpwState c = snap.cpw;
        int[] v = engine.cpLive();
        if (swCp != null) {
            if (!cpBusy) swCp.setOn(s.cpEq, true);
            setText(cpSub, cpLine(c, v));
            cpSub.setTextColor(!s.cpEq && "failed".equals(c.state) ? Ui.WARN : Ui.ON_SURFACE_VAR);
        }
        if (cpInfoApp != null) {
            String app;
            boolean warn = false;
            if ("on".equals(c.state)) {
                if ("not watching".equals(c.wstate)) {
                    app = L.s(R.string.diag_cp_no_audio);
                    warn = true;
                } else app = L.s("yes".equals(c.hmgapi) ? R.string.diag_cp_loaded_hmg : R.string.diag_cp_loaded);
            } else if ("waiting".equals(c.state)) app = L.s(R.string.diag_cp_waiting);
            else if ("pending".equals(c.state)) app = L.s(R.string.diag_cp_pending);
            else if ("ending".equals(c.state)) app = L.s(R.string.diag_cp_ending);
            else if ("failed".equals(c.state)) {
                app = snap.cpwFail.why.length() > 0 ? cap(L.say(snap.cpwFail.why)) : c.note.length() > 0 ? cap(L.say(c.note))
                        : L.s(R.string.diag_cp_failed);
                warn = true;
            } else if ("absent".equals(c.state)) app = L.s(R.string.set_cp_absent);
            else app = L.s(R.string.diag_cp_not_loaded);
            setText(cpInfoApp, app);
            cpInfoApp.setTextColor(warn ? Ui.WARN : Ui.ON_SURFACE_VAR);
            setText(cpInfoMusic, c.main != null ? cap(c.main) : "on".equals(c.state) ? L.s(R.string.diag_cp_not_played) : "-");
            setText(cpInfoEq, cpEqNow(c, v));
        }
    }

    /** The Settings row's line: what EQ on CarPlay does now. */
    private String cpLine(CpwState c, int[] v) {
        if (!swMaster.isOn()) return L.s(R.string.set_cp_engine_off);
        if ("absent".equals(c.state)) return L.s(R.string.set_cp_absent);
        if (cpBusy) return L.s(s.cpEq ? R.string.set_cp_turning_on : R.string.set_cp_turning_off);
        boolean loaded = "on".equals(c.state) || "waiting".equals(c.state) || "ending".equals(c.state);
        if (!s.cpEq) {
            if (loaded) return L.s(R.string.set_cp_off_leaving);
            if ("failed".equals(c.state)) return L.s(R.string.set_cp_failed);
            return L.s(R.string.set_cp_off);
        }
        if ("on".equals(c.state)) {
            if (CarPlayEq.playing(v) && CarPlayEq.why(v) == CarPlayEq.WHY_NONE)
                return L.s(R.string.set_cp_playing, rateName(CarPlayEq.rate(v)));
            return L.s(R.string.set_cp_on);
        }
        if ("waiting".equals(c.state)) return L.s(R.string.set_cp_waiting);
        return L.s(R.string.set_cp_next);
    }

    /** The CarPlay card's EQ line: what happens to CarPlay's music now (from the watch's live file). */
    private String cpEqNow(CpwState c, int[] v) {
        if (!"on".equals(c.state) && !"ending".equals(c.state)) return "-";
        if (!s.cpEq) return L.s(R.string.diag_cp_eq_off);
        if (CarPlayEq.playing(v)) {
            int w = CarPlayEq.why(v);
            if (w == CarPlayEq.WHY_MIC) return L.s(R.string.diag_cp_eq_mic);
            if (w != CarPlayEq.WHY_NONE) return L.s(R.string.diag_cp_eq_untouched, L.say(CarPlayEq.whyText(w)));
            int[] pr = CarPlayEq.processing(v);
            double bufUs = CarPlayEq.rate(v) > 0 ? pr[2] * 1e6 / CarPlayEq.rate(v) : 0;
            return L.s(R.string.diag_cp_eq_on, rateName(CarPlayEq.rate(v)), String.format(Locale.US, "%.2f", pr[0] / 1e6),
                    String.format(Locale.US, "%.0f", bufUs / 1000));
        }
        if (CarPlayEq.state(v) == CarPlayEq.PASSING)
            return L.s(R.string.diag_cp_eq_untouched, L.say(CarPlayEq.whyText(CarPlayEq.why(v))));
        return L.s(R.string.diag_cp_eq_when);
    }

    private static String rateName(int hz) {
        return hz == 44100 ? "44.1 kHz" : hz == 48000 ? "48 kHz" : hz + " Hz";
    }

    /** The Settings switch. Off: CarPlay is flat at once, and the layer leaves at the next car start. On: from the next car start. */
    private void setCarPlay(boolean on) {
        if (on == s.cpEq) {
            syncCpwViews();
            return;
        }
        if (cpBusy) {
            overlay.show(L.s(R.string.msg_cp_busy), Overlay.WARN);
            syncCpwViews();
            return;
        }
        if (on && !swMaster.isOn()) {
            overlay.show(L.s(R.string.msg_engine_off), Overlay.WARN);
            syncCpwViews();
            return;
        }
        s.cpEq = on;
        applyAll("EQ on CarPlay " + (on ? "on" : "off"), true);
        cpSyncTried = true; // the user's own choice: nothing to bring in step on this screen
        runCpw(on, true);
    }

    /** act.sh cpwatch 1|0 on a thread of its own; loud = said on screen (the switch), else only logged. */
    private void runCpw(final boolean on, final boolean loud) {
        if (cpBusy) return;
        cpBusy = true;
        final Op op = loud ? begin(on ? R.string.op_cp_on : R.string.op_cp_off) : null;
        EqLog.i((loud ? "" : "bringing it in step: ") + "EQ on CarPlay " + (on ? "on" : "off"));
        syncCpwViews();
        new Thread(new Runnable() {
            public void run() {
                // (after 0.7.6) a quiet "bring it in step" that is refused writes state/cpw_failed, so
                // the one-time notice says why the switch went off, as every other way it turns
                // itself off does
                final String out = Root.run((!loud && on ? "EQE_CPW_NOTIFY=1 " : "") + ACT + " cpwatch " + (on ? 1 : 0));
                handler.post(new Runnable() {
                    public void run() {
                        cpBusy = false;
                        cpwDone(on, loud, out, op);
                        end(op);
                        refresh();
                    }
                });
            }
        }).start();
    }

    private void cpwDone(boolean on, boolean loud, String out, Op op) {
        // (after 0.7.6) a screen closed meanwhile: the one in front applies it to its own settings, or,
        // with none in front, this one starts from the engine's settings (not its own old copy)
        MainActivity f = front;
        if (f != null && f != this) {
            f.cpwDone(on, loud, out, op);
            return;
        }
        if (f == null) s = engine.settings().copy();
        String res = null;
        boolean wait = false;
        for (String l : out.split("\n")) {
            l = l.trim();
            if (l.startsWith("EQE_CPW_NOTE ")) EqLog.i("EQ on CarPlay: " + l.substring(13));
            else if (l.startsWith("EQE_CPW ")) {
                res = l.substring(8);
                EqLog.i("EQ on CarPlay: " + res);
            } else if (l.startsWith("EQE_WAIT")) wait = true;
        }
        if (wait) {
            if (loud) tell(op, L.s(R.string.msg_cp_wait), Overlay.WARN);
            return;
        }
        if (res == null) {
            // (after 0.7.6) act.sh gave no answer (the root channel down, act.sh missing): nothing is
            // known to have changed, so the switch stays as it is
            EqLog.w("EQ on CarPlay: no answer: " + lastLine(out));
            if (loud) tell(op, L.s(R.string.msg_cp_not_changed, L.say(lastLine(out))), Overlay.ERROR);
            return;
        }
        if (on && res.startsWith("refused")) {
            String why = res.substring(Math.min(res.length(), 9));
            if (why.startsWith("this unit has no ")) {
                if (loud) tell(op, L.s(R.string.msg_cp_absent), Overlay.INFO);
                return;
            }
            if (why.startsWith("EQ Engine is off")) {
                if (loud) tell(op, L.s(R.string.msg_engine_off), Overlay.WARN);
                return;
            }
            // could not be prepared: the switch goes back off and says why
            s.cpEq = false;
            applyAll("EQ on CarPlay off (it could not be turned on: " + why + ")", true);
            if (loud) tell(op, L.s(R.string.msg_cp_refused, L.say(why)), Overlay.WARN);
            return;
        }
        if (!loud) return;
        int done = on ? (res.startsWith("already on") || res.startsWith("on: still loaded") ? R.string.msg_cp_on : R.string.msg_cp_on_next)
                : res.startsWith("off from the next car start") ? R.string.msg_cp_off_next : R.string.msg_cp_off;
        tell(op, L.s(done), Overlay.OK);
    }

    /**
     * (after 0.7.6) The boot step turned EQ Engine off because Android's audio server kept restarting
     * (state "crashed"): said once for that car start, with Save logs. (Before, the engine's own state
     * text was checked, which the service's stop overwrote at once, so this was never shown.)
     */
    private void crashCheck(BootStatus bs) {
        // the start that crashed ("crashed"), or a later one where it is still off for that reason
        boolean kr = "crashed".equals(bs.state())
                || "off".equals(bs.state()) && bs.get("reason").contains("audio server kept restarting");
        if (!kr || "kr".equals(s.crashAck) || "kr".equals(crashShown)) return;
        // once until EQ Engine is turned back on (setMaster clears it), then again at a new crash
        crashShown = "kr";
        s.crashAck = "kr";
        applyAll("told: EQ Engine turned itself off (Android's audio server kept restarting)", true);
        overlay.confirm(L.s(R.string.dlg_crash_title), L.s(R.string.dlg_crash_body),
                L.s(R.string.dlg_open_settings), new Runnable() {
                    public void run() {
                        showPage(NavRail.SETTINGS);
                    }
                }, L.s(R.string.dlg_save_logs), new Runnable() {
                    public void run() {
                        saveLogs();
                    }
                });
    }

    /**
     * EQ on CarPlay turned itself off since the user last heard (state/cpw_failed has a new id): the
     * switch goes off, and the screen says why, once, with Save logs and Settings.
     */
    private void cpFailCheck() {
        CpwFail f = snap.cpwFail;
        if (f.id.length() == 0 || f.id.equals(s.cpwAck) || f.id.equals(cpFailShown)) return;
        cpFailShown = f.id;
        s.cpEq = false;
        s.cpwAck = f.id;
        applyAll("EQ on CarPlay turned itself off: " + f.why, true);
        String why = f.why.length() > 0 ? cap(L.say(f.why)) : L.s(R.string.dlg_cpfail_unknown);
        overlay.confirm(L.s(R.string.dlg_cpfail_title),
                L.s(R.string.dlg_cpfail_body, why + (f.when.length() > 0 ? " (" + f.when + ")" : "")),
                L.s(R.string.dlg_open_settings), new Runnable() {
                    public void run() {
                        showPage(NavRail.SETTINGS);
                    }
                }, L.s(R.string.dlg_save_logs), new Runnable() {
                    public void run() {
                        saveLogs();
                    }
                });
    }

    /**
     * Keeps what is prepared for the car start in step with the switch, once per screen: on by
     * default (an install, EQ Engine turned back on), or off left over. Never after it turned itself
     * off (the switch is off then), and never on a unit without the factory CarPlay app.
     */
    private void cpReconcile() {
        if (cpBusy || cpSyncTried || busy || turningOff || !snap.read || !swMaster.isOn() || !snap.bs.allowed()) return;
        String st = snap.cpw.state;
        boolean prepared = "on".equals(st) || "waiting".equals(st) || "pending".equals(st);
        if (s.cpEq && !prepared && !"failed".equals(st) && !"absent".equals(st)) {
            cpSyncTried = true;
            runCpw(true, false);
        } else if (!s.cpEq && prepared) {
            cpSyncTried = true;
            runCpw(false, false);
        }
    }

    // ------------------------------------------------------------------ 48 kHz output (act.sh keep)

    /** What the 48 kHz keeper last found (state/output). */
    static final class OutState {
        String state = "", note = "", link = "", linkRate = "", fps = "", out = "", owner = "";
        int server = -1;
        /** written for the audio server that runs now */
        boolean current;

        /** The running audio server's main output runs at 48 kHz, checked by the keeper. */
        boolean at48() {
            return "48k".equals(state) && current;
        }

        boolean trouble() {
            return current && ("held".equals(state) || "mismatch".equals(state) || "unsafe".equals(state));
        }

        /** Something the driver should act on now (wrong speed, or tracks on a freed buffer). */
        boolean urgent() {
            return current && ("mismatch".equals(state) || "unsafe".equals(state));
        }

        /** Another process (CarPlay) plays to the main link directly: the keeper leaves it alone. */
        boolean other() {
            return "other".equals(state) && current;
        }
    }

    /** On the background thread. */
    private static OutState readOut(int msPid) {
        OutState o = new OutState();
        for (String line : Root.readLines(new File(STATE + "/output"), 20)) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq), v = line.substring(eq + 1).trim();
            if (k.equals("state")) o.state = v;
            else if (k.equals("note")) o.note = v;
            else if (k.equals("link")) o.link = v;
            else if (k.equals("link_rate")) o.linkRate = v;
            else if (k.equals("fps")) o.fps = v;
            else if (k.equals("out")) o.out = v;
            else if (k.equals("owner")) o.owner = v;
            else if (k.equals("server")) {
                try {
                    o.server = Integer.parseInt(v);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        o.current = o.server > 0 && o.server == msPid;
        return o;
    }

    /** A process name as people know it. */
    static String ownerName(String proc) {
        if (proc == null || proc.length() == 0) return L.s(R.string.common_another_app);
        if (isCarPlay(proc)) return L.s(R.string.common_carplay);
        if (proc.startsWith("com.google.android.projection")) return L.s(R.string.common_android_auto);
        return proc;
    }

    private static boolean isCarPlay(String proc) {
        return proc.startsWith("com.daudio.app.dipo");
    }

    /** One line about the main output's rate, for the Settings subtitle. */
    private String outLine(OutState o) {
        boolean want = rate48();
        if (!swMaster.isOn()) return L.s(R.string.set_rate48_engine_off);
        String cut = snap.rate48Cut;
        if (cut != null) return L.s(R.string.set_rate48_cut, L.say(cut));
        if (!o.current) return L.s(want ? R.string.set_rate48_switches : R.string.set_rate48_off_conv);
        if (o.other()) return L.s(R.string.set_rate48_other, ownerName(o.owner));
        if (o.at48())
            return o.fps.length() > 0 ? L.s(R.string.set_rate48_at48, o.link, o.fps) : L.s(R.string.set_rate48_at48_later, o.link);
        if ("44k".equals(o.state)) return L.s(want ? R.string.set_rate48_44k_switches : R.string.set_rate48_off_conv);
        return o.note.length() > 0 ? cap(L.say(o.note)) : L.s(want ? R.string.set_rate48_switches : R.string.set_rate48_off);
    }

    private void syncOutputViews() {
        OutState o = snap.out;
        String ol = outLine(o);
        boolean warn = o.trouble() || snap.rate48Cut != null;
        String t;
        if (warn || o.other()) t = ol;
        else if (o.at48()) t = o.fps.length() > 0 ? L.s(R.string.set_rate48_measured, o.fps) : L.s(R.string.set_rate48_unmeasured);
        else t = L.s(R.string.set_rate48_for);
        setText(rate48Sub, t);
        rate48Sub.setTextColor(warn ? Ui.WARN : Ui.ON_SURFACE_VAR);
    }

    private void setRate48(final boolean on) {
        if (on == rate48()) return;
        rate48Want = on;
        EqSettings.writeRate48(this, on, new EqSettings.Saved() {
            public void saved(boolean ok) {
                rate48Want = null;
                if (!ok) {
                    overlay.show(L.s(R.string.msg_not_saved), Overlay.ERROR);
                    swRate48.setOn(!on, true);
                    return;
                }
                snap.rate48 = on;
                EqLog.i("48 kHz output " + (on ? "on" : "off"));
                overlay.show(L.s(on ? R.string.msg_rate48_on : R.string.msg_rate48_off), Overlay.OK);
                refresh();
            }
        });
    }

    // ------------------------------------------------------------------ audio restarts

    /** Seconds until act.sh allows another audio restart (0 = now); it keeps 10 s between them. */
    private int restartWait() {
        if (snap.lastRestart < 0) return 0;
        long w = snap.lastRestart + RESTART_COOLDOWN_S - SystemClock.elapsedRealtime() / 1000;
        return w > 0 && w <= RESTART_COOLDOWN_S ? (int) w : 0;
    }

    private boolean canRestartNow() {
        if (busy || restarting) {
            overlay.show(L.s(R.string.msg_busy), Overlay.WARN);
            return false;
        }
        int w = restartWait();
        if (w > 0) {
            overlay.show(L.s(R.string.msg_restart_wait, w), Overlay.WARN);
            return false;
        }
        return true;
    }

    /**
     * Restarts Android's audio server through act.sh: one at a time, 10 s apart at least, and it
     * returns once Android has reconnected. act.sh also checks that whatever was playing plays again.
     */
    private void restartAudio(String converter, final String okText) {
        if (!canRestartNow()) return;
        final String fConverter = converter;
        restarting = true;
        engine.detachForRestart();
        if (liveOn) specQ.clear();
        levelQ.clear();
        final Op op = begin(R.string.op_restart);
        rootAsync(ACT + " restart" + (converter == null ? "" : " " + converter), op, null, 0, new Done() {
            public void done(boolean ok, String out) {
                restarting = false;
                convTarget = null;
                engine.restartFinished();
                List<String> stuck = new ArrayList<String>(), stuckShown = new ArrayList<String>();
                String vhq = null;
                for (String l : out.split("\n")) {
                    l = l.trim();
                    if (l.startsWith("EQE_STUCK ")) {
                        stuck.add(appName(l.substring(10).trim()));
                        stuckShown.add(appShown(l.substring(10).trim()));
                    }
                    if (l.startsWith("EQE_VHQ ")) vhq = l.substring(8).trim();
                }
                if (vhq != null) EqLog.i("very high quality converter after the restart: " + vhq);
                // tables that fail their check: high quality instead (act.sh changed nothing)
                if (!ok && "4".equals(fConverter) && out.contains("failed their check")) {
                    snap.want = "3";
                    EqSettings.writeConverter(MainActivity.this, "3", null);
                }
                if (!stuck.isEmpty()) {
                    String who = TextUtils.join(", ", stuck);
                    EqLog.w("after the audio restart, these streams did not play again: " + who);
                    tell(op, L.s(R.string.msg_restart_stuck, TextUtils.join(", ", stuckShown)), Overlay.WARN);
                } else if (ok && "missed".equals(vhq)) {
                    tell(op, L.s(R.string.msg_restart_missed), Overlay.WARN);
                } else if (ok && "not-loaded".equals(vhq)) {
                    tell(op, L.s(R.string.msg_restart_not_loaded), Overlay.WARN);
                } else if (ok && okText != null) {
                    tell(op, okText, Overlay.OK);
                }
                if (ok) EqLog.i("audio restart: " + messageLine(out));
                refresh();
            }
        });
    }

    /** For the log (appShown: for the screen). */
    private static String appName(String pkg) {
        if (pkg.equals("com.google.android.projection.sink")) return "Android Auto's audio";
        if (pkg.startsWith("com.hkmc.bluetooth") || pkg.contains("bluetooth")) return "Bluetooth audio";
        if (pkg.equals("com.mnsoft.navi")) return "Navigation voice";
        return pkg;
    }

    private static String appShown(String pkg) {
        if (pkg.equals("com.google.android.projection.sink")) return L.s(R.string.msg_stuck_android_auto);
        if (pkg.startsWith("com.hkmc.bluetooth") || pkg.contains("bluetooth")) return L.s(R.string.msg_stuck_bluetooth);
        if (pkg.equals("com.mnsoft.navi")) return L.s(R.string.msg_stuck_navigation);
        return pkg;
    }

    private void askRestart() {
        if (!canRestartNow()) return;
        overlay.confirm(L.s(R.string.dlg_restart_title), L.s(R.string.dlg_restart_body),
                L.s(R.string.set_restart_button), new Runnable() {
            public void run() {
                doRestart("on request");
            }
        });
    }

    private void doRestart(String why) {
        EqLog.i("restarting Android's audio server (" + why + ")");
        restartAudio(null, L.s(R.string.msg_restart_done));
    }

    /**
     * (after 0.7.6) Another root action or an audio restart is running: EQ Engine's switch is put back
     * and nothing is stopped. (Turning it off used to stop the EQ first; act.sh off was then refused,
     * so EQ Engine stayed on for later starts while the switch came back on by itself.)
     */
    private boolean masterRefused(boolean on) {
        if (!busy && !restarting) return false;
        swMaster.setOn(!on, true);
        overlay.show(L.s(R.string.msg_busy_retry), Overlay.WARN);
        return true;
    }

    private void askMaster(final boolean on) {
        if (masterRefused(on)) return;
        if (on) {
            setMaster(true);
            return;
        }
        swMaster.setOn(true, false);
        overlay.confirm(L.s(R.string.dlg_off_title), L.s(R.string.dlg_off_body), L.s(R.string.dlg_off_button), new Runnable() {
                    public void run() {
                        setMaster(false);
                    }
                });
    }

    private void setMaster(boolean on) {
        // (an action may have started while the question was open)
        if (masterRefused(on)) return;
        swMaster.setOn(on, true);
        if (on) {
            EqLog.i("turning EQ Engine back on");
            turnedOnAt = System.currentTimeMillis();
            onOfferedAt = 0;
            // (after 0.7.6) EQ Engine off took EQ on CarPlay's preparation away: bring it in step
            // again on this screen (cpReconcile waits until "on" has finished)
            cpSyncTried = false;
            // (after 0.7.6) a later "kept restarting" is told again
            if (s.crashAck.length() > 0) {
                s.crashAck = "";
                saveNow();
            }
            crashShown = "";
            rootAsync(ACT + " on", begin(R.string.op_on), L.s(R.string.msg_on), 0, null);
        } else {
            EqLog.i("turning EQ Engine off");
            turningOff = true;
            stopService(new Intent(this, EqService.class));
            engine.stop("turned off in the app");
            rootAsync(ACT + " off", begin(R.string.op_off), L.s(R.string.msg_off), 0, null);
        }
    }

    private void openFactory(String component, String name, int failed) {
        EqLog.i("opening the factory " + name + " page (" + component + ")");
        rootAsync(ACT + " open " + SS + component, null, failed, null);
    }

    private void startTrace() {
        if (traceEndsAt > System.currentTimeMillis()) return;
        traceEndsAt = System.currentTimeMillis() + (TRACE_SECONDS + 6) * 1000L;
        EqLog.i("audio trace started (" + TRACE_SECONDS + " s)");
        final Op op = begin(R.string.op_trace, TRACE_SECONDS);
        final String cmd = ACT + " trace " + TRACE_SECONDS;
        new Thread(new Runnable() {
            public void run() {
                final String out = Root.run(cmd);
                EqLog.i("trace: " + out.trim());
                handler.post(new Runnable() {
                    public void run() {
                        traceEndsAt = 0;
                        boolean ok = out.contains("EQE_OK");
                        tell(op, ok ? L.s(R.string.msg_trace_saved) : L.s(R.string.msg_trace_failed, L.say(lastLine(out))),
                                ok ? Overlay.OK : Overlay.ERROR);
                        refresh();
                    }
                });
            }
        }, "eqengine-trace").start();
    }

    /**
     * A screenshot SHOT_SECONDS after the tap, of whatever is in front by then (act.sh shot). The
     * screencap tool writes it straight to the stick: nothing is kept on the head unit and this
     * app never loads it. The result is a system toast, so it shows over another app too.
     */
    private void takeShot() {
        if (shotAt > System.currentTimeMillis()) return;
        withUsb(new Usb() {
            public void found(List<String> roots) {
                if (roots.isEmpty()) {
                    overlay.show(L.s(R.string.msg_no_stick), Overlay.WARN);
                    return;
                }
                shotAt = System.currentTimeMillis() + SHOT_SECONDS * 1000L;
                refreshDiag();
                overlay.show(L.s(R.string.msg_shot_in, SHOT_SECONDS), Overlay.INFO);
                EqLog.i("screenshot in " + SHOT_SECONDS + " s");
                final String cmd = ACT + " shot '" + roots.get(0) + "' " + SHOT_SECONDS;
                final Context app = getApplicationContext();
                new Thread(new Runnable() {
                    public void run() {
                        final String out = Root.run(cmd);
                        handler.post(new Runnable() {
                            public void run() {
                                shotAt = 0;
                                String name = null;
                                for (String l : out.split("\n")) {
                                    l = l.trim();
                                    if (l.startsWith("EQE_SHOT ")) name = l.substring(9);
                                }
                                boolean ok = out.contains("EQE_OK") && name != null;
                                String msg = ok ? L.s(R.string.msg_shot_saved, name)
                                        : L.s(R.string.msg_shot_failed, L.say(lastLine(out)));
                                EqLog.i(ok ? "screenshot saved: " + name : "screenshot failed: " + out.trim());
                                android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_LONG).show();
                                if (resumed && page == DIAG) refreshDiag();
                            }
                        });
                    }
                }, "eqengine-shot").start();
            }
        });
    }

    interface Done {
        void done(boolean ok, String out);
    }

    /** Runs a root action off the main thread; okText pops up when it worked, failed (0: msg_failed) when it did not. */
    private void rootAsync(final String cmd, final String okText, final int failed, final Done after) {
        rootAsync(cmd, null, okText, failed, after);
    }

    /** True (and said) while another root action runs: asked before an operation's card is shown. */
    private boolean refusedBusy() {
        if (busy) overlay.show(L.s(R.string.msg_busy), Overlay.WARN);
        return busy;
    }

    /** op: the operation's card, which turns into the result, or null. */
    private void rootAsync(final String cmd, final Op op, final String okText, final int failed, final Done after) {
        if (refusedBusy()) {
            end(op);
            return;
        }
        busy = true;
        new Thread(new Runnable() {
            public void run() {
                // the log lines written just before (for example "saving logs to USB") are in the file first
                EqLog.flush(1000);
                final String out = Root.run(cmd);
                if (out.contains("EQE_OK")) EqLog.d("root: " + out.trim());
                else if (out.contains("EQE_WAIT")) EqLog.i("root command refused for now: " + lastLine(out));
                else EqLog.w("root command failed: " + cmd + " -> " + out.trim());
                handler.post(new Runnable() {
                    public void run() {
                        busy = false;
                        turningOff = false;
                        boolean ok = out.contains("EQE_OK");
                        if (out.contains("EQE_WAIT")) tell(op, L.say(lastLine(out)), Overlay.WARN);
                        else if (ok && okText != null) tell(op, okText, Overlay.OK);
                        else if (!ok) tell(op, L.s(failed != 0 ? failed : R.string.msg_failed, L.say(lastLine(out))), Overlay.ERROR);
                        if (after != null) after.done(ok, out);
                        end(op);
                        refresh();
                    }
                });
            }
        }, "eqengine-action").start();
    }

    /** The last line of an act.sh answer that is not one of its markers (EQE_OK, EQE_WAIT, exit code). */
    private static String messageLine(String out) {
        String[] l = out.trim().split("\n");
        for (int i = l.length - 1; i >= 0; i--) {
            String t = l[i].trim();
            if (t.length() > 0 && !t.startsWith("(exit") && !t.startsWith("EQE_")) return t;
        }
        return out.trim();
    }

    private static String lastLine(String out) {
        String[] l = out.trim().split("\n");
        for (int i = l.length - 1; i >= 0; i--) {
            String t = l[i].trim();
            if (t.length() > 0 && !t.startsWith("(exit")) return t;
        }
        return out.trim();
    }

    interface Usb {
        void found(List<String> roots);
    }

    /** Finds the mounted USB sticks on the background thread. */
    private void withUsb(final Usb then) {
        Bg.run(new Runnable() {
            public void run() {
                final List<String> roots = Root.usbRoots();
                Bg.main(new Runnable() {
                    public void run() {
                        then.found(roots);
                    }
                });
            }
        });
    }

    /** The car report: one text file on the stick, meant for sharing (act.sh report). */
    private void askReport() {
        withUsb(new Usb() {
            public void found(final List<String> roots) {
                if (roots.isEmpty()) {
                    overlay.show(L.s(R.string.msg_no_stick_report), Overlay.WARN);
                    return;
                }
                overlay.confirm(L.s(R.string.dlg_report_title), L.s(R.string.dlg_report_body, REPORT_SECONDS),
                        L.s(R.string.dlg_report_button), new Runnable() {
                            public void run() {
                                runReport(roots.get(0));
                            }
                        });
            }
        });
    }

    private void runReport(String usb) {
        File log = EqLog.file();
        String appDir = log != null ? log.getParentFile().getAbsolutePath() : getFilesDir().getAbsolutePath();
        if (refusedBusy()) return;
        EqLog.i("making a car report");
        final Op op = begin(R.string.op_report, REPORT_SECONDS + 20);
        rootAsync(ACT + " report '" + usb + "' '" + appDir + "' " + REPORT_SECONDS, op, null, 0, new Done() {
            public void done(boolean ok, String out) {
                if (!ok) return;
                String name = "report_...txt";
                for (String l : out.split("\n")) {
                    l = l.trim();
                    if (l.startsWith("EQE_REPORT ")) name = l.substring(11);
                }
                tell(op, L.s(R.string.msg_report_saved, name), Overlay.OK);
            }
        });
    }

    private void saveLogs() {
        withUsb(new Usb() {
            public void found(List<String> roots) {
                if (roots.isEmpty()) {
                    overlay.show(L.s(R.string.msg_no_stick_save), Overlay.WARN);
                    return;
                }
                File log = EqLog.file();
                String appDir = log != null ? log.getParentFile().getAbsolutePath() : getFilesDir().getAbsolutePath();
                if (refusedBusy()) return;
                EqLog.i("saving logs to USB");
                rootAsync(ACT + " save '" + roots.get(0) + "' '" + appDir + "' 1",
                        begin(R.string.op_logs), L.s(R.string.msg_logs_saved), 0, null);
            }
        });
    }

    private void installCrashHandler() {
        if (crashHandlerSet) return;
        crashHandlerSet = true;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread th, Throwable ex) {
                try {
                    if (Bg.isIoThread(th)) {
                        // (after 0.7.6) the background thread itself: nothing posted to it runs any more
                        EqLog.eNow("CRASH in thread " + th.getName(), ex);
                    } else {
                        EqLog.e("CRASH in thread " + th.getName(), ex);
                        EqLog.flush(1500);
                    }
                    // (after 0.7.6) only to a stick already used for EQ Engine (its install stick, or
                    // one that has EQ Engine's logs on it), never to any stick that happens to be
                    // plugged in (a music stick): the logs are private. With none, nothing is copied;
                    // the crash stays in the app's own log on the unit for the next All logs. act.sh
                    // looks as root (this app cannot see the raw USB mounts), within the time limit.
                    List<String> roots = Root.usbRoots();
                    if (!roots.isEmpty()) {
                        StringBuilder c = new StringBuilder(ACT + " crashsave '" + getFilesDir().getAbsolutePath() + "'");
                        for (String r : roots) c.append(" '").append(r).append('\'');
                        Root.runBlocking(c.toString(), 8000);
                    }
                } catch (Throwable ignored) {
                }
                if (previous != null) previous.uncaughtException(th, ex);
                else System.exit(2);
            }
        });
    }

    // ------------------------------------------------------------------ showing the status

    private void applySnap(Snap n) {
        snap = n;
        if (!resumed) return;
        BootStatus bs = n.bs;
        String est = engine.state();
        boolean attached = engine.attached();

        // events worth a pop-up
        boolean notListed = est.startsWith("Android doesn't list");
        if (attached && !wasAttached && lastEngineState.length() > 0) overlay.show(L.s(R.string.msg_connected), Overlay.OK);
        // Both cases below are offered, never done unasked (the rear camera's service runs in the
        // audio server's process), and only inside EQ Engine's own screen (a pop-up over other apps
        // could cover the camera's picture):
        // - turned back on in the app while this audio server has the factory effects list (it
        //   started while EQ Engine was off): once per turn-on, within 30 s of it;
        // - the audio server read the factory list before the boot step's overlay: once per audio
        //   server. The boot step that turning on starts writes the same late list, so it is not
        //   asked a second time then.
        long nowMs = System.currentTimeMillis();
        boolean onRecently = turnedOnAt > 0 && nowMs - turnedOnAt < 30000;
        if (turnedOnAt > 0 && !onRecently) turnedOnAt = 0;
        if (n.lateList && !n.lateKey.equals(latePrompted) && onOfferedAt > 0 && nowMs - onOfferedAt < 60000)
            latePrompted = n.lateKey;
        boolean offerOn = onRecently && onOfferedAt == 0 && notListed;
        boolean offerLate = n.lateList && !n.lateKey.equals(latePrompted);
        if ((offerOn || offerLate) && !busy && !restarting) {
            if (n.lateList) latePrompted = n.lateKey;
            if (onRecently) {
                onOfferedAt = nowMs;
                EqLog.i("turned back on, but the audio server has the factory effects list: restart offered");
                overlay.confirm(L.s(R.string.dlg_on_title), L.s(R.string.dlg_on_body),
                        L.s(R.string.dlg_restart_audio), new Runnable() {
                    public void run() {
                        doRestart("after turning back on, the audio server had the factory effects list");
                    }
                });
            } else {
                EqLog.i("this start's audio server read the factory effects list before the overlay: restart offered");
                overlay.confirm(L.s(R.string.dlg_late_title), L.s(R.string.dlg_late_body),
                        L.s(R.string.dlg_restart_audio), new Runnable() {
                    public void run() {
                        doRestart("the audio server read the factory effects list before the overlay");
                    }
                });
            }
        }
        if (!attached && !est.equals(lastEngineState) && notListed && n.justInstalled)
            overlay.show(L.s(R.string.msg_just_installed), Overlay.INFO);
        else if (!attached && !est.equals(lastEngineState) && (notListed && !n.lateList && !onRecently || est.startsWith("attaching failed")
                || est.startsWith("unexpected")))
            overlay.show(L.say(est), Overlay.WARN);
        crashCheck(bs);
        wasAttached = attached;
        lastEngineState = est;
        OutState os = n.out;
        if (os.urgent() && !os.note.equals(lastOutWarn)) overlay.show(cap(L.say(os.note)), Overlay.WARN);
        lastOutWarn = os.urgent() ? os.note : "";

        // EQ Engine was turned back on: make sure the service runs
        if (bs.allowed() && !engine.isRunning() && !turningOff) startService(new Intent(this, EqService.class));

        if (!turningOff && !busy) swMaster.setOn(!bs.finalOff(), true);
        // (right after an install the filter is expected to be missing until the car restarts: no badge)
        rail.setBadge(NavRail.STATUS, notListed && !n.justInstalled || bs.state().equals("crashed")
                || bs.state().equals("error") || bs.state().equals("refused"));
        System.arraycopy(n.userHas, 0, userHas, 0, userHas.length);
        if (rate48Want == null) swRate48.setOn(n.rate48, true);
        cpFailCheck();
        cpReconcile();
        applyViews();
    }

    /** Updates the visible page from the snapshot (no file reads). */
    private void applyViews() {
        if (page == NavRail.EQ) updateEqHeader();
        else if (page == NavRail.SETTINGS) {
            syncConverterViews();
            syncOutputViews();
            syncCpwViews();
        } else if (page == NavRail.STATUS) refreshStatus();
        else if (page == DIAG) refreshDiag();
        else if (page == NavRail.POSITION) updatePositionViews();
        else if (page == NavRail.LOUDNESS) updateLoudViews();
    }

    private void refreshStatus() {
        BootStatus bs = snap.bs;
        String st = bs.state();
        String reason = bs.get("reason");
        boolean applied = "applied".equals(st);
        tile(0, st.length() == 0 ? (snap.read ? L.s(R.string.status_boot_none) : "-")
                        : applied && "1".equals(bs.get("good")) ? L.s(R.string.status_boot_good) : cap(L.say(st)),
                (applied ? L.s(R.string.status_boot_in_place) + " · " + L.s(R.string.status_boot_strikes, bs.get("strikes"))
                        : cap(L.say(reason))) + "\n" + L.s(R.string.status_boot_restarts, bs.get("unexpected_restarts")) + " · "
                        + L.s("1".equals(bs.get("service")) ? R.string.status_boot_service_on : R.string.status_boot_service_off));
        long since = engine.attachedAt();
        boolean waitInstall = !engine.attached() && snap.justInstalled && engine.state().startsWith("Android doesn't list");
        // CarPlay's music through the CarPlay watch's EQ (0.7.3)
        int[] cpv = engine.cpLive();
        boolean cpPlay = CarPlayEq.playing(cpv);
        // 0.8.2: with the EQ switch off, Loudness and Positional Sound can still play
        boolean rest = !s.eqOn && s.restSet(5) && (cpPlay ? Engine.restLib(CarPlayEq.lib(cpv)) : engine.restFilter());
        tile(1, L.s(cpPlay ? (CarPlayEq.why(cpv) != CarPlayEq.WHY_NONE || !s.eqOn && !rest ? R.string.status_eq_carplay_off_now
                                : rest ? R.string.status_eq_carplay_rest : R.string.status_eq_carplay)
                        : engine.attached() ? (s.eqOn ? R.string.status_eq_all
                                : rest ? R.string.status_eq_all_rest : R.string.status_eq_off)
                        : waitInstall ? R.string.status_eq_restart_car : R.string.status_eq_not_connected),
                (since > 0 ? L.s(R.string.status_eq_since, new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(since)))
                        : waitInstall ? L.s(R.string.status_eq_just_installed) : cap(L.say(engine.state())))
                        + "\n" + L.s(s.expert ? R.string.status_eq_expert_line : R.string.status_eq_easy_line, L.say(s.name()),
                                EqSettings.db(s.preamp))
                        + (engine.olderFilter() ? " · " + L.s(R.string.status_eq_previous) : ""));
        int[] x = engine.stats();
        ConvState cv = convStateNow();
        String q = cv.now();
        String[] vq = convStatus(cv, converter());
        OutState o = snap.out;
        if (cpPlay) {
            tile(2, L.s(R.string.status_out_carplay, rateName(CarPlayEq.rate(cpv))), L.s(R.string.status_out_through));
        } else if (o.other()) {
            boolean cp = isCarPlay(o.owner);
            int lr = 0;
            try {
                lr = Integer.parseInt(o.linkRate);
            } catch (NumberFormatException ignored) {
            }
            tile(2, cp ? (lr > 0 ? L.s(R.string.status_out_carplay, rateName(lr)) : L.s(R.string.status_out_carplay_link))
                            : L.s(R.string.status_out_has_link, ownerName(o.owner)),
                    L.s(!cp ? R.string.status_out_cannot : !s.cpEq ? R.string.status_out_cp_off
                            : "on".equals(snap.cpw.state) ? R.string.status_out_cp_for_now : R.string.status_out_cp_until));
        } else if (o.at48()) {
            // checked only once the keeper has counted the link's frames (fps= empty until then)
            boolean measured = o.fps.length() > 0;
            tile(2, L.s(restarting ? R.string.status_out_switching : measured ? R.string.status_out_48 : R.string.status_out_48_checking),
                    (measured ? L.s(R.string.status_out_link_measured, o.link, o.fps) : L.s(R.string.status_out_link_later, o.link))
                            + "\n" + L.s(R.string.status_out_other_rates, convShown(q)));
        } else {
            tile(2, restarting ? L.s(R.string.status_out_switching) : "4".equals(q) ? L.s(R.string.status_out_44_vhq)
                            : "3".equals(q) ? L.s(R.string.status_out_44_high) : "0".equals(q) ? L.s(R.string.status_out_44_stock)
                            : L.s(R.string.status_out_44_other, convShown(q)),
                    (cv.byTables ? L.s(R.string.status_out_tables)
                            : cv.confirmed != null ? L.s(R.string.status_out_confirmed, cv.confirmedAt) : L.s(R.string.status_out_not_used))
                            + "\n" + (cv.confirmed != null && cv.pending != null && !cv.pending.equals(cv.confirmed)
                            ? L.s(R.string.status_out_next_restart, convShown(cv.pending))
                            : rate48() && swMaster.isOn() ? L.s(R.string.status_out_48_line, outLine(o))
                            : vq[0] != null ? vq[0] : L.s(R.string.status_out_converts)));
        }
        if (cpPlay) {
            int[] pr = CarPlayEq.processing(cpv), lv = CarPlayEq.level(cpv);
            double bufUs = CarPlayEq.rate(cpv) > 0 ? pr[2] * 1e6 / CarPlayEq.rate(cpv) : 0;
            tile(3, L.s(R.string.status_proc, f1(bufUs > 0 ? pr[0] / 10.0 / bufUs : 0)),
                    L.s(R.string.status_proc_ms, f2(pr[0] / 1e6), f0(bufUs / 1000), f2(pr[1] / 1e6)) + "\n" + L.s(R.string.common_carplay)
                            + ", " + L.s(R.string.status_proc_stereo, CarPlayEq.rate(cpv)) + ", " + L.s(R.string.status_proc_flowing));
            int mg = CarPlayEq.minGain(cpv);
            tile(4, lv[3] <= -10000 ? L.s(R.string.status_lev_silent) : L.s(R.string.status_lev_average, f1(lv[3] / 100.0)),
                    L.s(R.string.status_lev_peak_carplay, L.say(Engine.dbfsShort(lv[2]))) + "\n"
                            + L.s(R.string.status_lev_clipped, CarPlayEq.arrivedClipped(cpv)) + " · " + guardText(mg));
        } else if (x == null) {
            tile(3, "-", L.s(R.string.status_proc_none));
            tile(4, "-", "");
        } else {
            double bufUs = x[1] > 0 ? x[4] * 1e6 / x[1] : 0;
            tile(3, L.s(R.string.status_proc, f1(bufUs > 0 ? x[9] / 10.0 / bufUs : 0)),
                    L.s(R.string.status_proc_ms, f2(x[9] / 1e6), f0(bufUs / 1000), f2(x[10] / 1e6)) + "\n"
                            + (x[2] == 3 ? L.s(R.string.status_proc_stereo, x[1])
                                    : L.s(R.string.status_proc_channels, x[1], Integer.toHexString(x[2]))) + ", "
                            + (x[13] < 0 ? L.s(R.string.status_proc_no_audio_yet)
                                    : x[13] > 1500 ? L.s(R.string.status_proc_no_audio_for, x[13] / 1000)
                                    : L.s(R.string.status_proc_flowing)));
            // average (RMS) level moves with the music; the input's peaks are at full scale on this car
            tile(4, x[25] <= -10000 ? L.s(R.string.status_lev_silent) : L.s(R.string.status_lev_average, f1(x[25] / 100.0)),
                    L.s(R.string.status_lev_peaks, L.say(Engine.dbfsShort(Math.max(x[11], x[12]))), L.say(Engine.dbfsShort(x[16]))) + "\n"
                            + L.s(R.string.status_lev_clipped, x[27]) + " · " + guardText(x[17]));
        }
        tile(5, L.s(engine.isRunning() ? R.string.status_app_running : R.string.status_app_stopped),
                L.s(R.string.app_name) + " " + VERSION + " · "
                        + L.s(s.detailedLog ? R.string.status_app_log_detailed : R.string.status_app_log_normal) + "\n"
                        + L.s(R.string.status_app_filter, x != null ? Integer.toHexString(x[19]) : "-") + " · "
                        + L.s(x != null && x[23] == 1 ? R.string.status_app_processing : R.string.status_app_bit_exact));
        setText(logLevel, L.s(s.detailedLog ? R.string.status_log_detailed : R.string.status_log_normal));
        int lv = EqLog.version();
        if (lv != logVersion) {
            logVersion = lv;
            logView.setText(EqLog.tailText());
        }
    }

    private static String guardText(int minGain) {
        return minGain >= 9999 ? L.s(R.string.status_lev_guard_idle)
                : L.s(R.string.status_lev_guard, f1(20 * Math.log10(minGain / 10000.0)));
    }

    private static String f0(double v) {
        return String.format(Locale.US, "%.0f", v);
    }

    private static String f1(double v) {
        return String.format(Locale.US, "%.1f", v);
    }

    private static String f2(double v) {
        return String.format(Locale.US, "%.2f", v);
    }

    private void refreshDiag() {
        long left = (traceEndsAt - System.currentTimeMillis()) / 1000;
        if (traceEndsAt > 0 && left > 0) {
            setText(traceStatus, L.s(R.string.diag_trace_left, Math.max(0, left - 6)));
            traceStatus.setTextColor(Ui.SECONDARY);
            traceBtn.setEnabled(false);
        } else {
            traceBtn.setEnabled(true);
            String last = snap.lastTrace;
            setText(traceStatus, last == null ? L.s(R.string.diag_trace_none) : L.s(R.string.diag_trace_last, last));
            traceStatus.setTextColor(Ui.ON_SURFACE_VAR);
        }
        setText(traceInfo, snap.alsa == null ? "" : L.s(R.string.diag_alsa, snap.alsa));
        long shotLeft = (shotAt - System.currentTimeMillis() + 999) / 1000;
        shotBtn.setEnabled(shotLeft <= 0);
        setText(shotBtn, L.s(R.string.diag_shot_in, shotLeft > 0 ? shotLeft : SHOT_SECONDS));
        syncCpwViews();
    }

    private void tile(int i, String value, String detail) {
        setText(tileValue[i], value);
        setText(tileDetail[i], detail);
        fitTile(tileDetail[i], detail);
    }

    /** A Status tile's details: two lines at their size, else (0.8.4) three smaller ones, so that the second part is seen. */
    private void fitTile(TextView d, String text) {
        if (d.getWidth() <= 0) return;
        android.graphics.Paint p = new android.graphics.Paint();
        p.set(d.getPaint());
        p.setTextSize(14.5f * getResources().getDisplayMetrics().scaledDensity);
        int lines = 0;
        // (an estimate: a line wraps a little before it is full)
        for (String l : text.split("\n")) lines += (int) Math.ceil(Math.max(1f, p.measureText(l)) / (d.getWidth() * 0.97f));
        boolean small = lines > 2;
        d.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, small ? 12.4f : 14.5f);
        d.setLineSpacing(0, small ? 1f : 1.1f);
    }

    /** Sets the text only when it changed (setText alone lays the view out again). */
    private static void setText(TextView t, String v) {
        if (!v.contentEquals(t.getText())) t.setText(v);
    }

    private static String cap(String t) {
        return t.length() == 0 ? t : Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    /** On the background thread. */
    private static String lastTrace() {
        String[] names = new File(LAB).list();
        if (names == null) return null;
        String best = null;
        for (String n : names) if (n.startsWith("trace_") && (best == null || n.compareTo(best) > 0)) best = n;
        if (best == null) return null;
        String t = best.substring(6);
        if (t.length() >= 15) t = t.substring(9, 11) + ":" + t.substring(11, 13) + ":" + t.substring(13, 15) + " (" + t.substring(0, 4)
                + "-" + t.substring(4, 6) + "-" + t.substring(6, 8) + ")";
        return t;
    }

    // ------------------------------------------------------------------ layout

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.HORIZONTAL);
        rail = new NavRail(this);
        rail.setListener(this);
        main.addView(rail, lp(dp(NavRail.WIDTH_DP), MATCH, 0));
        FrameLayout content = new FrameLayout(this);
        main.addView(content, lp(0, MATCH, 1f));
        root.addView(main, new FrameLayout.LayoutParams(MATCH, MATCH));
        overlay = new Overlay(this);
        root.addView(overlay, new FrameLayout.LayoutParams(MATCH, MATCH));

        pages[NavRail.EQ] = buildEqPage();
        pages[NavRail.POSITION] = buildPositionPage();
        pages[NavRail.LOUDNESS] = buildLoudPage();
        pages[NavRail.SETTINGS] = buildSettingsPage();
        pages[NavRail.STATUS] = buildStatusPage();
        pages[DIAG] = buildDiagPage();
        for (View p : pages) content.addView(p, new FrameLayout.LayoutParams(MATCH, MATCH));
        setContentView(root);
    }

    private LinearLayout pageLayout() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(20), dp(10), dp(20), dp(10));
        return l;
    }

    /** Height of a one-line page header (title and description side by side), and of its buttons. */
    private static final int HEADER_DP = 44, HEADER_BUTTON_DP = 40;

    /** The EQ page's header: the title with the preset line under it (the header holds its switches). */
    private LinearLayout header(String title, String sub, TextView[] subOut) {
        LinearLayout h = new FitRow(this);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.addView(Ui.text(this, title, 24, Ui.ON_SURFACE, true));
        TextView st = Ui.text(this, sub, 16, Ui.ON_SURFACE_VAR, false);
        st.setPadding(0, dp(4), 0, 0);
        st.setSingleLine(true);
        st.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(st);
        if (subOut != null) subOut[0] = st;
        h.addView(t, lp(0, WRAP, 1f));
        return h;
    }

    /**
     * The other pages' header: the title and its description on one line (their baselines lined
     * up), which leaves more height for the page. Buttons added to it go on the right.
     */
    private LinearLayout headerLine(String title, String sub) {
        LinearLayout h = new FitRow(this);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.HORIZONTAL); // top gravity: the two texts share a baseline
        t.addView(Ui.text(this, title, 24, Ui.ON_SURFACE, true));
        TextView st = Ui.text(this, sub, 16, Ui.ON_SURFACE_VAR, false);
        st.setSingleLine(true);
        st.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sl = lp(0, WRAP, 1f);
        sl.setMargins(dp(16), 0, dp(12), 0);
        t.addView(st, sl);
        h.addView(t, lp(0, WRAP, 1f));
        return h;
    }

    private void headerButton(LinearLayout h, String label, int style, View.OnClickListener l) {
        h.addView(Ui.button(this, label, style, l), lp(WRAP, dp(HEADER_BUTTON_DP), 0));
    }

    /** A label and a switch in a page header; tapping the label toggles too. */
    private void headerSwitch(LinearLayout h, String label, final MSwitch sw) {
        h.addView(new View(this), lp(dp(20), 1, 0));
        TextView t = Ui.text(this, label, 18, Ui.ON_SURFACE, true);
        if (L.longer()) t.setSingleLine(true);
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                sw.performClick();
            }
        });
        h.addView(t);
        h.addView(sw, lp(dp(68), dp(44), 0));
    }

    private View buildEqPage() {
        LinearLayout pg = pageLayout();
        TextView[] sub = new TextView[1];
        LinearLayout h = header(L.s(R.string.eq_title), "", sub);
        eqSubtitle = sub[0];
        // Easy | Expert (0.6.11; Auto is under the preamp slider now)
        modeSeg = new Ui.Seg(this, new String[] {L.s(R.string.eq_easy), L.s(R.string.eq_expert)}, new Ui.Seg.Listener() {
            public void onPick(int i) {
                setMode(i == 1);
            }
        });
        h.addView(modeSeg, lp(WRAP, dp(46), 0));
        swLive = new MSwitch(this);
        swLive.setListener(new MSwitch.Listener() {
            public void onSwitch(MSwitch sw, boolean on) {
                setLive(on);
            }
        });
        headerSwitch(h, L.s(R.string.eq_live), swLive);
        eqGuard = new MSwitch(this);
        eqGuard.setListener(new MSwitch.Listener() {
            public void onSwitch(MSwitch sw, boolean on) {
                setGuard(on);
            }
        });
        headerSwitch(h, L.s(R.string.eq_guard), eqGuard);
        eqSwitch = new MSwitch(this);
        eqSwitch.setListener(new MSwitch.Listener() {
            public void onSwitch(MSwitch sw, boolean on) {
                setEq(on);
            }
        });
        headerSwitch(h, L.s(R.string.eq_switch), eqSwitch);
        pg.addView(h, lp(MATCH, dp(52), 0));

        FrameLayout body = new FrameLayout(this);
        // Easy: the live layer (meter, live view) behind the sliders
        FrameLayout face = new FrameLayout(this);
        face.setBackground(Ui.round(Ui.SURFACE, dp(16)));
        panel = new EqPanel(this);
        panel.setListener(this);
        live = new LiveLayer(this, panel);
        face.addView(live, new FrameLayout.LayoutParams(MATCH, MATCH));
        face.addView(panel, new FrameLayout.LayoutParams(MATCH, MATCH));
        easyBody = face;
        body.addView(face, new FrameLayout.LayoutParams(MATCH, MATCH));
        // Expert: two cards side by side, the preamp and curve editor, and the band card
        LinearLayout xrow = new LinearLayout(this);
        xrow.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout left = new FrameLayout(this);
        left.setBackground(Ui.round(Ui.SURFACE, dp(16)));
        xpanel = new XPanel(this, dp(BAND_CARD_DP + CARD_GAP_DP));
        xpanel.setListener(this);
        liveX = new LiveLayer(this, xpanel);
        left.addView(liveX, new FrameLayout.LayoutParams(MATCH, MATCH));
        left.addView(xpanel, new FrameLayout.LayoutParams(MATCH, MATCH));
        xrow.addView(left, lp(0, MATCH, 1f));
        LinearLayout.LayoutParams bcl = lp(dp(BAND_CARD_DP), MATCH, 0);
        bcl.setMargins(dp(CARD_GAP_DP), 0, 0, 0);
        xrow.addView(buildBandCard(), bcl);
        expertBody = xrow;
        body.addView(xrow, new FrameLayout.LayoutParams(MATCH, MATCH));
        LinearLayout.LayoutParams plp = lp(MATCH, 0, 1f);
        plp.setMargins(0, dp(8), 0, dp(10));
        pg.addView(body, plp);

        // the bottom row, the same in both modes: Flat | User 1-4 | Curves on USB (in the middle of
        // the free space) and, on the right, Expert's band buttons, then Undo
        LinearLayout row = new FitRow(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        flatChip = Ui.chip(this, L.s(R.string.eq_flat), new View.OnClickListener() {
            public void onClick(View v) {
                doFlat();
            }
        });
        row.addView(flatChip, lp(WRAP, dp(42), 0));
        row.addView(separator(), separatorLp());
        for (int i = 0; i < EqSettings.USER_SLOTS; i++) {
            final int slot = i + 1;
            TextView c = Ui.chip(this, L.s(R.string.eq_user, slot), new View.OnClickListener() {
                public void onClick(View v) {
                    loadUser(slot);
                }
            }, true);
            c.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    saveUser(slot);
                    return true;
                }
            });
            userChips[i] = c;
            LinearLayout.LayoutParams cl = lp(WRAP, dp(42), 0);
            if (i < EqSettings.USER_SLOTS - 1) cl.setMargins(0, 0, dp(8), 0);
            row.addView(c, cl);
        }
        row.addView(separator(), separatorLp());
        row.addView(new View(this), lp(0, 1, 1f));
        row.addView(Ui.chip(this, L.s(R.string.eq_curves), new View.OnClickListener() {
            public void onClick(View v) {
                askCurves();
            }
        }), lp(WRAP, dp(42), 0));
        row.addView(new View(this), lp(0, 1, 1f));
        addBandBtn = chipButton(L.s(R.string.eq_add_band), true, new View.OnClickListener() {
            public void onClick(View v) {
                addBand();
            }
        });
        LinearLayout.LayoutParams al = lp(WRAP, dp(42), 0);
        al.setMargins(0, 0, dp(8), 0);
        row.addView(addBandBtn, al);
        delBandBtn = chipButton(L.s(R.string.eq_delete_band), false, new View.OnClickListener() {
            public void onClick(View v) {
                deleteBand();
            }
        });
        Ui.TrashIcon trash = new Ui.TrashIcon(Ui.ON_SURFACE, Math.max(2, dp(1.6f)));
        trash.setBounds(0, 0, dp(18), dp(18));
        delBandBtn.setCompoundDrawables(trash, null, null, null);
        delBandBtn.setCompoundDrawablePadding(dp(8));
        LinearLayout.LayoutParams dl = lp(WRAP, dp(42), 0);
        dl.setMargins(0, 0, dp(16), 0);
        row.addView(delBandBtn, dl);
        undoBtn = Ui.chip(this, L.s(R.string.eq_undo), new View.OnClickListener() {
            public void onClick(View v) {
                doUndo();
            }
        });
        row.addView(undoBtn, lp(WRAP, dp(42), 0));
        pg.addView(row, lp(MATCH, dp(46), 0));
        return pg;
    }

    /** The Expert band card's width, and the gap between the two Expert cards. */
    private static final int BAND_CARD_DP = 372, CARD_GAP_DP = 12;

    private View separator() {
        View sep = new View(this);
        sep.setBackgroundColor(Ui.OUTLINE);
        return sep;
    }

    /** The same space on both sides of a divider. */
    private LinearLayout.LayoutParams separatorLp() {
        LinearLayout.LayoutParams sl = lp(dp(1), dp(28), 0);
        sl.setMargins(dp(12), 0, dp(12), 0);
        return sl;
    }

    /** A chip-shaped action: filled with the accent, or outlined in white (Delete band: plainly an action, not red). */
    private TextView chipButton(String label, boolean filled, View.OnClickListener l) {
        TextView t = Ui.text(this, label, 17, filled ? Ui.ON_PRIMARY : Ui.ON_SURFACE, false);
        float r = dp(10);
        int sw = Math.max(2, dp(1.5f));
        if (filled) {
            t.setBackground(Ui.states(Ui.round(Ui.PRIMARY, r), Ui.round(Color.rgb(130, 214, 250), r), null, Ui.round(Ui.SURFACE_TOP, r)));
        } else {
            t.setBackground(Ui.states(Ui.outlined(Color.TRANSPARENT, Ui.ON_SURFACE, sw, r), Ui.outlined(Ui.SURFACE_HI, Ui.ON_SURFACE, sw, r),
                    null, Ui.outlined(Color.TRANSPARENT, Ui.OUTLINE, sw, r)));
        }
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), 0, dp(16), 0);
        t.setMinHeight(dp(42));
        t.setClickable(true);
        t.setOnClickListener(l);
        return t;
    }

    /** A small tonal button for the band card (the arrows, - and +). */
    private TextView smallButton(String label, View.OnClickListener l) {
        TextView b = Ui.button(this, label, Ui.TONAL, l);
        b.setPadding(0, 0, 0, 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        return b;
    }

    /** Expert's band card: the selected band's number, type, frequency, gain and width, rows spread evenly. */
    private View buildBandCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(Ui.SURFACE, dp(16)));
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        // row 1: the previous band, "Band 3 of 7", the next band
        LinearLayout r1 = new FitRow(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setGravity(Gravity.CENTER_VERTICAL);
        bandPrev = smallButton("◀", new View.OnClickListener() {
            public void onClick(View v) {
                stepBand(-1);
            }
        });
        r1.addView(bandPrev, lp(dp(48), dp(40), 0));
        bandTitle = Ui.text(this, "", 19, Ui.ON_SURFACE, true);
        bandTitle.setGravity(Gravity.CENTER);
        bandTitle.setSingleLine(true);
        r1.addView(bandTitle, lp(0, WRAP, 1f));
        // 0.7.8: the band's channel, tapped through L+R, Mid and Side (no room for a row of its own)
        chChip = Ui.chip(this, L.say(EqSettings.CH_NAMES[0]), new View.OnClickListener() {
            public void onClick(View v) {
                cycleChannel();
            }
        });
        chChip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
        chChip.setPadding(dp(12), 0, dp(12), 0);
        chChip.setMinHeight(dp(36));
        chChip.setSingleLine(true);
        LinearLayout.LayoutParams chl = lp(WRAP, dp(36), 0);
        chl.setMargins(dp(6), 0, dp(8), 0);
        r1.addView(chChip, chl);
        bandNext = smallButton("▶", new View.OnClickListener() {
            public void onClick(View v) {
                stepBand(1);
            }
        });
        r1.addView(bandNext, lp(dp(48), dp(40), 0));
        card.addView(r1, lp(MATCH, dp(40), 0));
        // the rows below, hidden while there is no band (a note shows instead)
        FrameLayout below = new FrameLayout(this);
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.addView(new View(this), lp(1, 0, 1f));
        LinearLayout r2 = new FitRow(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        for (int t = 1; t <= 4; t++) {
            final int type = t;
            TextView c = Ui.chip(this, L.say(EqSettings.X_TYPES[t]), new View.OnClickListener() {
                public void onClick(View v) {
                    setType(type);
                }
            });
            c.setMinHeight(dp(36));
            c.setSingleLine(true);
            typeChips[t - 1] = c;
        }
        // one line at the largest size that fits the card (the car's font is wider than the mockups')
        float[] cw = fitTypeChips(dp(BAND_CARD_DP - 28), dp(6), dp(8));
        for (int t = 0; t < 4; t++) {
            LinearLayout.LayoutParams cl = lp(0, dp(36), cw[t]);
            if (t < 3) cl.setMargins(0, 0, dp(6), 0);
            r2.addView(typeChips[t], cl);
        }
        rows.addView(r2, lp(MATCH, dp(36), 0));
        rows.addView(new View(this), lp(1, 0, 1f));
        TextView[] fv = new TextView[3];
        rows.addView(valueRow(L.s(R.string.xp_frequency), L.s(R.string.xp_frequency_hint), fv, new View.OnClickListener() {
            public void onClick(View v) {
                stepFreq(-1);
            }
        }, new View.OnClickListener() {
            public void onClick(View v) {
                stepFreq(1);
            }
        }), lp(MATCH, dp(46), 0));
        freqValue = fv[0];
        freqMinus = fv[1];
        freqPlus = fv[2];
        freqValue.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                typeFreq();
            }
        });
        rows.addView(new View(this), lp(1, 0, 1f));
        TextView[] gv = new TextView[3];
        rows.addView(valueRow(L.s(R.string.xp_gain), null, gv, new View.OnClickListener() {
            public void onClick(View v) {
                stepGain(-1);
            }
        }, new View.OnClickListener() {
            public void onClick(View v) {
                stepGain(1);
            }
        }), lp(MATCH, dp(46), 0));
        gainValue = gv[0];
        gainMinus = gv[1];
        gainPlus = gv[2];
        rows.addView(new View(this), lp(1, 0, 1f));
        // row 5: Width, its value, and the slider
        LinearLayout r5 = new FitRow(this);
        r5.setOrientation(LinearLayout.HORIZONTAL);
        r5.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout wl = new LinearLayout(this);
        wl.setOrientation(LinearLayout.VERTICAL);
        wl.addView(Ui.text(this, L.s(R.string.xp_width), 15, Ui.ON_SURFACE_VAR, false));
        LinearLayout wv = new LinearLayout(this);
        wv.setOrientation(LinearLayout.HORIZONTAL);
        wv.setGravity(Gravity.BOTTOM);
        widthValue = Ui.text(this, "", 22, Ui.ON_SURFACE, true);
        wv.addView(widthValue);
        widthValue.setSingleLine(true);
        widthNote = Ui.text(this, "", 13, Ui.ON_SURFACE_VAR, false);
        widthNote.setSingleLine(true);
        widthNote.setPadding(dp(10), 0, 0, dp(2));
        wv.addView(widthNote);
        LinearLayout.LayoutParams wvl = lp(WRAP, WRAP, 0);
        wvl.setMargins(0, dp(4), 0, 0);
        wl.addView(wv, wvl);
        r5.addView(wl, lp(0, WRAP, 1f));
        widthSlider = new WSlider(this);
        widthSlider.setListener(this);
        r5.addView(widthSlider, lp(dp(150), dp(51), 0));
        rows.addView(r5, lp(MATCH, dp(51), 0));
        below.addView(rows, new FrameLayout.LayoutParams(MATCH, MATCH));
        bandRows = rows;
        bandEmpty = Ui.text(this, L.s(R.string.xp_empty), 17, Ui.ON_SURFACE_VAR, false);
        bandEmpty.setPadding(dp(4), dp(24), dp(4), 0);
        bandEmpty.setLineSpacing(0, 1.15f);
        below.addView(bandEmpty, new FrameLayout.LayoutParams(MATCH, WRAP));
        card.addView(below, lp(MATCH, 0, 1f));
        return card;
    }

    /**
     * The band card's four type chips on one line: the largest text size from 16 sp down to 12 sp
     * at which all four fit in avail px (measured bold, as the selected one is drawn), each chip as
     * wide as its own text. Returns the chips' weights for the row.
     */
    private float[] fitTypeChips(int avail, int margin, int padX) {
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        float sd = getResources().getDisplayMetrics().scaledDensity;
        float[] w = new float[4];
        float size = 16f;
        while (true) {
            p.setTextSize(size * sd);
            float sum = 3 * margin;
            for (int i = 0; i < 4; i++) {
                w[i] = p.measureText(typeChips[i].getText().toString()) + 2 * padX + dp(2);
                sum += w[i];
            }
            if (sum <= avail || size <= 12f) break;
            size -= 0.5f;
        }
        for (int i = 0; i < 4; i++) {
            typeChips[i].setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size);
            typeChips[i].setPadding(padX, 0, padX, 0);
        }
        return w;
    }

    /** A band card row: the label, the value (and a hint), and - / + on the right. out = {value, -, +}. */
    private LinearLayout valueRow(String label, String hint, TextView[] out, View.OnClickListener minus, View.OnClickListener plus) {
        LinearLayout r = new FitRow(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.addView(Ui.text(this, label, 15, Ui.ON_SURFACE_VAR, false));
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.HORIZONTAL);
        v.setGravity(Gravity.BOTTOM);
        TextView val = Ui.text(this, "", 22, Ui.ON_SURFACE, true);
        v.addView(val);
        if (hint != null) {
            TextView ht = Ui.text(this, hint, 13, Ui.ON_SURFACE_VAR, false);
            ht.setSingleLine(true);
            ht.setPadding(dp(10), 0, 0, dp(2));
            v.addView(ht);
        }
        LinearLayout.LayoutParams vl = lp(WRAP, WRAP, 0);
        vl.setMargins(0, dp(4), 0, 0);
        l.addView(v, vl);
        r.addView(l, lp(0, WRAP, 1f));
        TextView m = smallButton("−", minus);
        r.addView(m, lp(dp(56), dp(40), 0));
        r.addView(new View(this), lp(dp(8), 1, 0));
        TextView p = smallButton("+", plus);
        r.addView(p, lp(dp(56), dp(40), 0));
        out[0] = val;
        out[1] = m;
        out[2] = p;
        return r;
    }

    /** Page content that scrolls if it is taller than the screen. */
    private ScrollView scroller(View content) {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.addView(content);
        return sv;
    }

    private View buildSettingsPage() {
        LinearLayout pg = pageLayout();
        LinearLayout h = headerLine(L.s(R.string.set_title), L.s(R.string.set_sub));
        h.addView(Ui.text(this, L.s(R.string.set_language), 16, Ui.ON_SURFACE_VAR, false));
        h.addView(new View(this), lp(dp(12), 1, 0));
        langBtn = Ui.button(this, "", Ui.OUTLINED, new View.OnClickListener() {
            public void onClick(View v) {
                askLanguage(false);
            }
        });
        h.addView(langBtn, lp(WRAP, dp(HEADER_BUTTON_DP), 0));
        Ui.DownIcon down = new Ui.DownIcon(Ui.PRIMARY);
        down.setBounds(0, 0, dp(10), dp(10));
        langBtn.setCompoundDrawables(null, null, down, null);
        langBtn.setCompoundDrawablePadding(dp(9));
        syncLanguageView();
        pg.addView(h, lp(MATCH, dp(HEADER_DP), 0));
        LinearLayout cols = new LinearLayout(this);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        cols.setPadding(0, dp(10), 0, 0);
        pg.addView(scroller(cols), lp(MATCH, 0, 1f));

        LinearLayout sound = Ui.card(this, L.s(R.string.set_sound));
        swEq = new MSwitch(this);
        swEq.setListener(new MSwitch.Listener() {
            public void onSwitch(MSwitch sw, boolean on) {
                setEq(on);
            }
        });
        sound.addView(Ui.switchRow(this, L.s(R.string.set_eq), L.s(R.string.set_eq_sub), swEq));
        swGuard = new MSwitch(this);
        swGuard.setListener(new MSwitch.Listener() {
            public void onSwitch(MSwitch sw, boolean on) {
                setGuard(on);
            }
        });
        sound.addView(Ui.switchRow(this, L.s(R.string.set_guard), L.s(R.string.set_guard_sub), swGuard));
        swRate48 = new MSwitch(this);
        swRate48.setListener(new MSwitch.Listener() {
            public void onSwitch(MSwitch sw, boolean on) {
                setRate48(on);
            }
        });
        LinearLayout r48 = Ui.switchRow(this, L.s(R.string.set_rate48), L.s(R.string.set_rate48_sub), swRate48);
        rate48Sub = (TextView) ((LinearLayout) r48.getChildAt(0)).getChildAt(1);
        sound.addView(r48);
        // the converter: three chips with its status underneath
        LinearLayout chips = new FitRow(this);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < 3; i++) {
            final String q = CONV_Q[i];
            convChips[i] = Ui.chip(this, L.s(CONV_LABEL[i]), new View.OnClickListener() {
                public void onClick(View v) {
                    askConverter(q);
                }
            });
            LinearLayout.LayoutParams cl = lp(WRAP, dp(42), 0);
            cl.setMargins(i == 0 ? 0 : dp(8), 0, 0, 0);
            chips.addView(convChips[i], cl);
        }
        LinearLayout convRow = Ui.actionRow(this, L.s(R.string.set_conv), null, chips);
        sound.addView(convRow);
        convLine = Ui.text(this, "", 15, Ui.ON_SURFACE_VAR, false);
        convLine.setLineSpacing(0, 1.1f);
        convLine.setPadding(0, 0, 0, dp(4));
        convLine.setMaxLines(3);
        convLine.setEllipsize(TextUtils.TruncateAt.END);
        sound.addView(convLine);
        cols.addView(sound, lp(0, WRAP, 1.1f));
        cols.addView(new View(this), lp(dp(16), 1, 0));

        LinearLayout eng = Ui.card(this, L.s(R.string.app_name));
        swMaster = new MSwitch(this);
        swMaster.setOn(true, false);
        swMaster.setListener(new MSwitch.Listener() {
            public void onSwitch(MSwitch sw, boolean on) {
                askMaster(on);
            }
        });
        eng.addView(Ui.switchRow(this, L.s(R.string.app_name), L.s(R.string.set_master_sub), swMaster));
        // EQ on CarPlay (0.7.4: on by default; one switch for the layer in the CarPlay app and its EQ)
        swCp = new MSwitch(this);
        swCp.setOn(s.cpEq, false);
        swCp.setListener(new MSwitch.Listener() {
            public void onSwitch(MSwitch sw, boolean on) {
                setCarPlay(on);
            }
        });
        LinearLayout cpRow = Ui.switchRow(this, L.s(R.string.set_cp), "", swCp);
        cpSub = (TextView) ((LinearLayout) cpRow.getChildAt(0)).getChildAt(1);
        eng.addView(cpRow);
        eng.addView(Ui.actionRow(this, L.s(R.string.set_restart), L.s(R.string.set_restart_sub),
                Ui.button(this, L.s(R.string.set_restart_button), Ui.TONAL, new View.OnClickListener() {
                    public void onClick(View v) {
                        askRestart();
                    }
                })));
        eng.addView(Ui.actionRow(this, L.s(R.string.set_factory), L.s(R.string.set_factory_sub),
                Ui.button(this, L.s(R.string.set_factory_open), Ui.TONAL, new View.OnClickListener() {
                    public void onClick(View v) {
                        openFactory(".sound.AudioTune", "sound settings", R.string.msg_open_failed);
                    }
                })));
        cols.addView(eng, lp(0, WRAP, 1f));
        return pg;
    }

    private static final int[] TILE_NAMES = {R.string.status_tile_boot, R.string.status_tile_filter, R.string.status_tile_output,
            R.string.status_tile_processing, R.string.status_tile_levels, R.string.status_tile_app};

    private View buildStatusPage() {
        LinearLayout pg = pageLayout();
        LinearLayout h = headerLine(L.s(R.string.status_title), L.s(R.string.status_sub));
        headerButton(h, L.s(R.string.diag_title), Ui.TONAL, new View.OnClickListener() {
            public void onClick(View v) {
                showPage(DIAG);
            }
        });
        pg.addView(h, lp(MATCH, dp(HEADER_DP), 0));
        LinearLayout cols = new LinearLayout(this);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams clp = lp(MATCH, 0, 1f);
        clp.setMargins(0, dp(10), 0, 0);
        pg.addView(cols, clp);

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        for (int row = 0; row < 3; row++) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 2; col++) {
                int i = row * 2 + col;
                LinearLayout t = new LinearLayout(this);
                t.setOrientation(LinearLayout.VERTICAL);
                t.setBackground(Ui.round(Ui.SURFACE, dp(14)));
                t.setPadding(dp(14), dp(7), dp(14), dp(3));
                t.addView(Ui.text(this, L.s(TILE_NAMES[i]), 14, Ui.ON_SURFACE_VAR, false));
                tileValue[i] = Ui.text(this, "-", 21, Ui.ON_SURFACE, true);
                tileValue[i].setPadding(0, dp(1), 0, dp(2));
                tileValue[i].setSingleLine(true);
                tileValue[i].setEllipsize(TextUtils.TruncateAt.END);
                t.addView(tileValue[i]);
                tileDetail[i] = Ui.text(this, "", 14.5f, Ui.ON_SURFACE_VAR, false);
                tileDetail[i].setMaxLines(3);
                tileDetail[i].setEllipsize(TextUtils.TruncateAt.END);
                tileDetail[i].setLineSpacing(0, 1.1f);
                t.addView(tileDetail[i]);
                LinearLayout.LayoutParams tl = lp(0, MATCH, 1f);
                tl.setMargins(col == 0 ? 0 : dp(5), row == 0 ? 0 : dp(5), col == 0 ? dp(5) : 0, row == 2 ? 0 : dp(5));
                r.addView(t, tl);
            }
            grid.addView(r, lp(MATCH, 0, 1f));
        }
        cols.addView(grid, lp(0, MATCH, 1.25f));
        cols.addView(new View(this), lp(dp(12), 1, 0));

        LinearLayout logCard = Ui.card(this, null);
        LinearLayout lh = new FitRow(this);
        lh.setGravity(Gravity.CENTER_VERTICAL);
        lh.addView(Ui.text(this, L.s(R.string.status_log), 19, Ui.ON_SURFACE, true), lp(0, WRAP, 1f));
        logLevel = Ui.text(this, L.s(R.string.status_log_normal), 15, Ui.ON_SURFACE_VAR, false);
        lh.addView(logLevel);
        logCard.addView(lh);
        ScrollView sv = new ScrollView(this);
        logView = Ui.text(this, "", 13.5f, Ui.ON_SURFACE_VAR, false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setPadding(0, dp(8), 0, 0);
        sv.addView(logView);
        logCard.addView(sv, lp(MATCH, 0, 1f));
        cols.addView(logCard, lp(0, MATCH, 1f));
        return pg;
    }

    private View buildDiagPage() {
        LinearLayout pg = pageLayout();
        LinearLayout h = headerLine(L.s(R.string.diag_title), L.s(R.string.diag_sub));
        headerButton(h, L.s(R.string.diag_back), Ui.OUTLINED, new View.OnClickListener() {
            public void onClick(View v) {
                showPage(NavRail.STATUS);
            }
        });
        pg.addView(h, lp(MATCH, dp(HEADER_DP), 0));
        LinearLayout cols = new LinearLayout(this);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        cols.setPadding(0, dp(10), 0, 0);
        pg.addView(scroller(cols), lp(MATCH, 0, 1f));

        LinearLayout logs = Ui.card(this, L.s(R.string.diag_logs));
        swLog = new MSwitch(this);
        swLog.setListener(new MSwitch.Listener() {
            public void onSwitch(MSwitch sw, boolean on) {
                setLog(on);
            }
        });
        logs.addView(Ui.switchRow(this, L.s(R.string.diag_detailed), L.s(R.string.diag_detailed_sub), swLog));
        LinearLayout saveBtns = new FitRow(this);
        saveBtns.setGravity(Gravity.CENTER_VERTICAL);
        saveBtns.addView(Ui.button(this, L.s(R.string.diag_report), Ui.TONAL, new View.OnClickListener() {
            public void onClick(View v) {
                askReport();
            }
        }), lp(WRAP, dp(46), 0));
        saveBtns.addView(new View(this), lp(dp(8), 1, 0));
        saveBtns.addView(Ui.button(this, L.s(R.string.diag_all_logs), Ui.TONAL, new View.OnClickListener() {
            public void onClick(View v) {
                saveLogs();
            }
        }), lp(WRAP, dp(46), 0));
        logs.addView(Ui.actionRow(this, L.s(R.string.diag_save), L.s(R.string.diag_save_sub), saveBtns));
        shotBtn = Ui.button(this, L.s(R.string.diag_shot_in, SHOT_SECONDS), Ui.TONAL, new View.OnClickListener() {
            public void onClick(View v) {
                takeShot();
            }
        });
        logs.addView(Ui.actionRow(this, L.s(R.string.diag_shot), L.s(R.string.diag_shot_sub, SHOT_SECONDS), shotBtn));
        TextView ln = Ui.text(this, L.s(R.string.diag_logs_note), 14, Ui.ON_SURFACE_VAR, false);
        ln.setLineSpacing(0, 1.1f);
        ln.setPadding(0, dp(6), 0, 0);
        logs.addView(ln);
        cols.addView(logs, lp(0, WRAP, 1.4f));
        cols.addView(new View(this), lp(dp(16), 1, 0));

        LinearLayout tr = Ui.card(this, L.s(R.string.diag_trace));
        TextView d = Ui.text(this, L.s(R.string.diag_trace_text, TRACE_SECONDS), 15, Ui.ON_SURFACE_VAR, false);
        d.setLineSpacing(0, 1.15f);
        tr.addView(d);
        LinearLayout br = new FitRow(this);
        br.setGravity(Gravity.CENTER_VERTICAL);
        br.setPadding(0, dp(12), 0, dp(4));
        traceBtn = Ui.button(this, L.s(R.string.diag_trace_record, TRACE_SECONDS), Ui.FILLED, new View.OnClickListener() {
            public void onClick(View v) {
                startTrace();
            }
        });
        br.addView(traceBtn, lp(WRAP, dp(46), 0));
        tr.addView(br);
        traceStatus = Ui.text(this, "", 16, Ui.ON_SURFACE_VAR, false);
        traceStatus.setPadding(0, dp(6), 0, 0);
        tr.addView(traceStatus);
        traceInfo = Ui.text(this, "", 15, Ui.ON_SURFACE_VAR, false);
        traceInfo.setPadding(0, dp(6), 0, dp(4));
        tr.addView(traceInfo);
        cols.addView(tr, lp(0, WRAP, 1f));
        cols.addView(new View(this), lp(dp(16), 1, 0));

        LinearLayout cpc = Ui.card(this, L.s(R.string.common_carplay));
        cpInfoApp = cpItem(cpc, L.s(R.string.diag_cp_app));
        cpInfoMusic = cpItem(cpc, L.s(R.string.diag_cp_music));
        cpInfoEq = cpItem(cpc, L.s(R.string.diag_cp_eq));
        setText(cpItem(cpc, L.s(R.string.diag_cp_siri)), L.s(R.string.diag_cp_never));
        TextView cn = Ui.text(this, L.s(R.string.diag_cp_note), 14, Ui.ON_SURFACE_VAR, false);
        cn.setPadding(0, dp(4), 0, 0);
        cpc.addView(cn);
        cols.addView(cpc, lp(0, WRAP, 1f));
        return pg;
    }

    /** One item of the Diagnostics CarPlay card: its name, then the text view for its value. */
    private TextView cpItem(LinearLayout card, String name) {
        TextView n = Ui.text(this, name, 17, Ui.ON_SURFACE, false);
        n.setPadding(0, dp(4), 0, dp(2));
        card.addView(n);
        TextView v = Ui.text(this, "-", 15, Ui.ON_SURFACE_VAR, false);
        v.setLineSpacing(0, 1.1f);
        v.setPadding(0, 0, 0, dp(6));
        card.addView(v);
        return v;
    }

    private View buildPositionPage() {
        LinearLayout pg = pageLayout();
        pg.addView(headerLine(L.s(R.string.pos_title), L.s(R.string.pos_sub)),
                lp(MATCH, dp(HEADER_DP), 0));
        LinearLayout cols = new LinearLayout(this);
        cols.setBaselineAligned(false);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams clp = lp(MATCH, 0, 1f);
        clp.setMargins(0, dp(10), 0, 0);
        pg.addView(cols, clp);

        LinearLayout carCard = Ui.card(this, null);
        // (0.7.8: the car reaches the card's top edge, which cuts off its hood)
        carCard.setPadding(dp(18), 0, dp(18), dp(12));
        car = new CarView(this);
        car.setListener(this);
        carCard.addView(car, lp(MATCH, 0, 1f));
        posSlider = new HSlider(this);
        posSlider.setListener(this);
        carCard.addView(posSlider, lp(MATCH, dp(66), 0));
        cols.addView(carCard, lp(0, MATCH, 1.15f));
        cols.addView(new View(this), lp(dp(16), 1, 0));

        LinearLayout info = Ui.card(this, null);
        posTitle = Ui.text(this, "", 26, Ui.SECONDARY, true);
        info.addView(posTitle);
        posDetail = Ui.text(this, "", 17, Ui.ON_SURFACE, false);
        posDetail.setPadding(0, dp(8), 0, dp(12));
        posDetail.setLineSpacing(0, 1.15f);
        info.addView(posDetail);
        // 0.8.4: one move of the sound (to the right is for the driver, on the left; to the left for the passenger)
        LinearLayout chips = new FitRow(this);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        TextView cf = Ui.text(this, L.s(R.string.pos_center_for), 18, Ui.ON_SURFACE, false);
        cf.setPadding(0, 0, dp(16), 0);
        chips.addView(cf);
        String[] names = {L.s(R.string.pos_driver), L.s(R.string.pos_passenger)};
        for (int i = 0; i < names.length; i++) {
            final int seat = 2 * i - 1;
            posChips[i] = Ui.chip(this, names[i], new View.OnClickListener() {
                public void onClick(View vw) {
                    centerFor(seat);
                }
            });
            LinearLayout.LayoutParams cl = lp(WRAP, dp(42), 0);
            cl.setMargins(0, 0, dp(8), 0);
            chips.addView(posChips[i], cl);
        }
        info.addView(chips);
        // (the seats and the move are one group, no divider between them)
        LinearLayout mv = new FitRow(this);
        mv.setGravity(Gravity.CENTER_VERTICAL);
        mv.setPadding(0, dp(10), 0, dp(4));
        LinearLayout st = new LinearLayout(this);
        st.setOrientation(LinearLayout.VERTICAL);
        st.addView(Ui.text(this, L.s(R.string.pos_sound), 18, Ui.ON_SURFACE, false));
        moveValue = Ui.text(this, "", 15, Ui.ON_SURFACE_VAR, false);
        moveValue.setPadding(0, dp(4), 0, 0);
        moveValue.setSingleLine(true);
        st.addView(moveValue);
        mv.addView(st, lp(0, WRAP, 1f));
        moveOffChip = Ui.chip(this, L.s(R.string.pos_off), new View.OnClickListener() {
            public void onClick(View v) {
                moveSound(0, true);
            }
        });
        LinearLayout.LayoutParams mol = lp(WRAP, dp(42), 0);
        mol.setMargins(0, 0, dp(8), 0);
        mv.addView(moveOffChip, mol);
        moveLeft = Ui.button(this, "◀", Ui.TONAL, new View.OnClickListener() {
            public void onClick(View v) {
                stepSound(-1);
            }
        });
        mv.addView(moveLeft, lp(dp(64), dp(46), 0));
        mv.addView(new View(this), lp(dp(8), 1, 0));
        moveRight = Ui.button(this, "▶", Ui.TONAL, new View.OnClickListener() {
            public void onClick(View v) {
                stepSound(1);
            }
        });
        mv.addView(moveRight, lp(dp(64), dp(46), 0));
        info.addView(mv);
        // 0.7.8: the stereo width and mono bass, in the room the seat offset's note had
        info.addView(new View(this), lp(MATCH, dp(6), 0));
        info.addView(Ui.divider(this));
        LinearLayout wrow = new FitRow(this);
        wrow.setGravity(Gravity.CENTER_VERTICAL);
        wrow.setPadding(0, dp(10), 0, dp(4));
        LinearLayout wt = new LinearLayout(this);
        wt.setOrientation(LinearLayout.VERTICAL);
        wt.addView(Ui.text(this, L.s(R.string.pos_width), 18, Ui.ON_SURFACE, false));
        stereoValue = Ui.text(this, "", 15, Ui.ON_SURFACE_VAR, false);
        stereoValue.setPadding(0, dp(4), 0, 0);
        stereoValue.setSingleLine(true);
        wt.addView(stereoValue);
        wrow.addView(wt, lp(0, WRAP, 1f));
        // Off = 100 %, as recorded (lit there, as Mono bass's Off is when it is off)
        widthOffChip = Ui.chip(this, L.s(R.string.pos_off), new View.OnClickListener() {
            public void onClick(View v) {
                setWidth(100);
            }
        });
        LinearLayout.LayoutParams wol = lp(WRAP, dp(42), 0);
        wol.setMargins(0, 0, dp(8), 0);
        wrow.addView(widthOffChip, wol);
        wrow.addView(Ui.button(this, "−", Ui.TONAL, new View.OnClickListener() {
            public void onClick(View v) {
                stepWidth(-1);
            }
        }), lp(dp(64), dp(46), 0));
        wrow.addView(new View(this), lp(dp(8), 1, 0));
        wrow.addView(Ui.button(this, "+", Ui.TONAL, new View.OnClickListener() {
            public void onClick(View v) {
                stepWidth(1);
            }
        }), lp(dp(64), dp(46), 0));
        info.addView(wrow);
        info.addView(new View(this), lp(MATCH, dp(6), 0));
        info.addView(Ui.divider(this));
        LinearLayout mrow = new FitRow(this);
        mrow.setGravity(Gravity.CENTER_VERTICAL);
        mrow.setPadding(0, dp(10), 0, 0);
        LinearLayout mt = new LinearLayout(this);
        mt.setOrientation(LinearLayout.VERTICAL);
        mt.addView(Ui.text(this, L.s(R.string.pos_mono), 18, Ui.ON_SURFACE, false));
        monoValue = Ui.text(this, "", 15, Ui.ON_SURFACE_VAR, false);
        monoValue.setPadding(0, dp(4), 0, 0);
        monoValue.setSingleLine(true);
        mt.addView(monoValue);
        mrow.addView(mt, lp(0, WRAP, 1f));
        for (int i = 0; i < monoChips.length; i++) {
            final int hz = EqSettings.MONO_CHOICES[i];
            monoChips[i] = Ui.chip(this, hz == 0 ? L.s(R.string.pos_off) : "<" + hz, new View.OnClickListener() {
                public void onClick(View v) {
                    setMono(hz);
                }
            });
            LinearLayout.LayoutParams cl = lp(WRAP, dp(42), 0);
            cl.setMargins(i == 0 ? 0 : dp(8), 0, 0, 0);
            mrow.addView(monoChips[i], cl);
        }
        info.addView(mrow);
        cols.addView(L.longer() ? scroller(info) : info, lp(0, MATCH, 1f)); // (texts that wrap to more lines than the English)
        return pg;
    }
}
