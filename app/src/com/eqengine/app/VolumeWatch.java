package com.eqengine.app;

import android.content.Context;
import android.media.AudioManager;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.SystemClock;
import android.util.SparseArray;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * The car's volume, for Loudness (0.8.2). Android's own volumes stay at 0 dB on this car: the
 * volume is the factory audio service's, which sends each step to the car's amplifier. This class
 * finds that service among Android's services by its interface name, registers for its state
 * callbacks, and reads the volume from it every few seconds.
 *
 * Seen on the car (2026-11-30, Android Auto): the service's interface classes are in
 * Android's own class path, so the app can call them by reflection; getVolume(getCurStreamType(), 0)
 * is the number the screen shows; and onVolume(stream type, volume) comes about 10 ms after each
 * step of the knob (114 of 114), with that number and the type getCurStreamType() gives. So (0.8.2)
 * an onVolume for the stream playing is the volume at once; one for another stream type, or any other
 * callback about the volume, only starts a fresh read (150 ms later), and that read also confirms.
 * The callbacks are decoded by the parameter types of the interface's own methods and their
 * transaction numbers from the unit's own stub class, so nothing about the service is written into
 * EQ Engine.
 *
 * The stream the service names is not always the music's (the car's logs, 2026-12-01 and 12-02):
 * type 22 with Android Auto's music and 14 with CarPlay's, but 7 with volume 17 during a navigation
 * prompt, and 33 with volume -1 when no source plays (at the start and between sources), while the
 * music volume groups (3 and 4) kept the music's volume. Up to 0.8.4 Loudness took 17 and -1 as the
 * car's volume. Now (musicVolume) a stream's volume counts when it is one of those two
 * or equals a group's; otherwise the groups' volume, or the last one. Not seen yet: calls, Siri,
 * mute, Bluetooth audio (other callbacks are still logged).
 *
 * Reads and logging run on a thread of their own (binder calls can wait); the volume goes to the
 * listener on the main thread. Nothing is ever set: only getters and the listener registration.
 */
final class VolumeWatch {
    interface Listener {
        /** The volume changed (or was read the first time): vol in steps, how = what saw it. */
        void onVolume(int vol, String how);
    }

    static final String SVC_DESC = "com.hkmc.media.IMicomAudioService";
    static final String LSN_DESC = "com.hkmc.media.IMicomAudioStateChangeListener";
    /** The service's name as its dump (dumpsys) goes by on this unit; checked by its interface before use. */
    private static final String LIKELY_NAME = "com.hkmc.micom.audiosetup";
    /* (with the callbacks the reads are only a check: every 5 s; without them every 3 s, every second on the page) */
    private static final long POLL_MS = 3000, POLL_PAGE_MS = 1000, POLL_CHECK_MS = 5000, AFTER_CALLBACK_MS = 150, SUMMARY_MS = 600000;
    /** Callbacks logged per name before only every 50th is. */
    private static final int LOG_FIRST = 30;
    /** The stream types seen with the music on the car: Android Auto's and CarPlay's. */
    static final int STREAM_ANDROID_AUTO = 22, STREAM_CARPLAY = 14;
    /** Where musicVolume's answer came from. */
    static final int FROM_STREAM = 1, FROM_GROUPS = 2, KEPT = 3;

    private static VolumeWatch instance;

    static synchronized VolumeWatch get(Context c) {
        if (instance == null) instance = new VolumeWatch(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Handler w;
    private volatile Listener listener;
    private volatile boolean running;
    private volatile boolean pageOpen;
    // the service and its getters (found once per process)
    private boolean looked;
    private Object svc;
    private IBinder svcBinder;
    private String svcName = "";
    private Method mCurStream, mGetVolume, mGroupVol, mMute;
    // the listener
    private Lsn lsn;
    private Object lsnProxy;
    private Method mRegister, mUnregister;
    private final SparseArray<String> codeName = new SparseArray<String>();
    private final Map<String, Class<?>[]> argTypes = new HashMap<String, Class<?>[]>();
    private boolean registered;
    private final Map<String, Integer> counts = new TreeMap<String, Integer>();
    private long countsSince;
    // what was read
    private volatile int volume = -1;
    private int lastStream = Integer.MIN_VALUE;
    /** The last read's stream carries the music (so an onVolume for it is the music's volume). */
    private boolean lastMusic;
    private Boolean lastMute;
    private long lastCallbackAt;
    private String lastCallback = "";
    private volatile String problem = "";

    private VolumeWatch(Context ctx) {
        this.ctx = ctx;
    }

    /** The volume last read (steps), or -1. */
    int volume() {
        return volume;
    }

    /** "" when it reads the volume; otherwise why not (for the Loudness page). */
    String problem() {
        return problem;
    }

    /** The Loudness page is shown: read now (and every second while there are no callbacks), for its readout. */
    void setPageOpen(boolean open) {
        pageOpen = open;
        if (open && running && w != null) {
            w.removeCallbacks(poll);
            w.post(poll);
        }
    }

    /** Starts (or keeps) watching; l hears every change on the main thread. */
    synchronized void start(Listener l) {
        listener = l;
        if (running) return;
        running = true;
        volume = -1; // (the first read is told, whatever it is)
        if (w == null) {
            HandlerThread t = new HandlerThread("eqe-vol");
            t.start();
            w = new Handler(t.getLooper());
        }
        w.post(new Runnable() {
            public void run() {
                setUp();
            }
        });
        w.post(poll);
        EqLog.i("volume watch: started");
    }

    synchronized void stop(String why) {
        if (!running) return;
        running = false;
        listener = null;
        if (w != null) {
            w.removeCallbacks(poll);
            w.post(new Runnable() {
                public void run() {
                    unregister();
                }
            });
        }
        EqLog.i("volume watch: stopped (" + why + ")");
    }

    // ------------------------------------------------------------------ finding the service (watch thread)

    private void setUp() {
        if (!looked) {
            looked = true;
            find();
            if (svc != null) prepareListener();
        }
        if (svc != null && !registered) register();
    }

    private void find() {
        long t0 = SystemClock.uptimeMillis();
        String[] names;
        Method getService;
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            names = (String[]) sm.getMethod("listServices").invoke(null);
            getService = sm.getMethod("getService", String.class);
        } catch (Throwable t) {
            problem = "Android's service list cannot be read";
            EqLog.e("volume watch: ServiceManager.listServices failed", Engine.unwrap(t));
            return;
        }
        int n = names == null ? 0 : names.length, asked = 0;
        // the name the factory's audio setup dump goes by first (one call), then every service by its interface
        try {
            IBinder b = (IBinder) getService.invoke(null, LIKELY_NAME);
            asked++;
            if (b != null && SVC_DESC.equals(b.getInterfaceDescriptor())) {
                svcBinder = b;
                svcName = LIKELY_NAME;
            } else {
                EqLog.i("volume watch: \"" + LIKELY_NAME + "\" is " + (b == null ? "not a service here" : "another interface ("
                        + b.getInterfaceDescriptor() + ")") + ": looking through every service");
            }
        } catch (Throwable ignored) {
            // looked for below
        }
        for (int i = 0; i < n && svcBinder == null; i++) {
            try {
                IBinder b = (IBinder) getService.invoke(null, names[i]);
                asked++;
                if (b != null && SVC_DESC.equals(b.getInterfaceDescriptor())) {
                    svcBinder = b;
                    svcName = names[i];
                }
            } catch (Throwable ignored) {
                // a service that does not answer: the next one
            }
        }
        long ms = SystemClock.uptimeMillis() - t0;
        if (svcBinder == null) {
            problem = "the factory audio service was not found";
            EqLog.w("volume watch: no service with interface " + SVC_DESC + " among Android's " + n + " services (" + asked
                    + " asked, " + ms + " ms)");
            return;
        }
        EqLog.i("volume watch: the factory audio service is \"" + svcName + "\" (interface " + SVC_DESC + "; found in " + ms
                + " ms, " + asked + " of " + n + " services asked)");
        try {
            Class<?> stub = Class.forName(SVC_DESC + "$Stub");
            svc = stub.getMethod("asInterface", IBinder.class).invoke(null, svcBinder);
            Class<?> ifc = Class.forName(SVC_DESC);
            mCurStream = method(ifc, "getCurStreamType");
            mGetVolume = method(ifc, "getVolume", int.class, int.class);
            mGroupVol = method(ifc, "getVolumeOfVolumeGroup", int.class);
            mMute = method(ifc, "getUserMuteState");
            EqLog.i("volume watch: its interface class is in Android's class path; getters: getCurStreamType "
                    + (mCurStream != null) + ", getVolume(int, int) " + (mGetVolume != null) + ", getVolumeOfVolumeGroup(int) "
                    + (mGroupVol != null) + ", getUserMuteState " + (mMute != null));
            if (mCurStream == null || mGetVolume == null) problem = "the factory audio service has no volume getter here";
            else problem = "";
        } catch (Throwable t) {
            svc = null;
            problem = "the factory audio service's interface is not in Android's class path";
            EqLog.e("volume watch: " + SVC_DESC + " could not be used by reflection", Engine.unwrap(t));
        }
    }

    private static Method method(Class<?> c, String name, Class<?>... types) {
        try {
            return c.getMethod(name, types);
        } catch (Throwable t) {
            return null;
        }
    }

    /** The listener interface's callbacks: names by the unit's own stub's TRANSACTION_ numbers, argument types by its methods. */
    private void prepareListener() {
        try {
            Class<?> ifc = Class.forName(LSN_DESC);
            Class<?> stub = Class.forName(LSN_DESC + "$Stub");
            for (Field f : stub.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) || f.getType() != int.class || !f.getName().startsWith("TRANSACTION_")) continue;
                f.setAccessible(true);
                codeName.put(f.getInt(null), f.getName().substring("TRANSACTION_".length()));
            }
            for (Method m : ifc.getMethods())
                if (m.getDeclaringClass() == ifc) argTypes.put(m.getName(), m.getParameterTypes());
            Class<?> svcIfc = Class.forName(SVC_DESC);
            mRegister = method(svcIfc, "registerListener", ifc);
            mUnregister = method(svcIfc, "unregisterListener", ifc);
            lsn = new Lsn();
            lsnProxy = Proxy.newProxyInstance(ifc.getClassLoader(), new Class<?>[] {ifc}, new InvocationHandler() {
                public Object invoke(Object p, Method m, Object[] a) {
                    String n = m.getName();
                    if (n.equals("asBinder")) return lsn;
                    if (n.equals("hashCode")) return System.identityHashCode(p);
                    if (n.equals("equals")) return a != null && a.length == 1 && a[0] == p;
                    if (n.equals("toString")) return "EQ Engine's volume listener";
                    return null;
                }
            });
            EqLog.i("volume watch: listener interface " + LSN_DESC + ": " + codeName.size() + " callbacks numbered, "
                    + argTypes.size() + " methods; registerListener " + (mRegister != null));
        } catch (Throwable t) {
            lsnProxy = null;
            EqLog.e("volume watch: the listener interface could not be prepared (only reads every few seconds)", Engine.unwrap(t));
        }
    }

    private void register() {
        if (lsnProxy == null || mRegister == null) return;
        try {
            mRegister.invoke(svc, lsnProxy);
            registered = true;
            countsSince = SystemClock.uptimeMillis();
            EqLog.i("volume watch: registered for the factory audio service's callbacks");
        } catch (Throwable t) {
            EqLog.e("volume watch: registerListener failed (only reads every few seconds)", Engine.unwrap(t));
            mRegister = null;
        }
    }

    private void unregister() {
        if (!registered || mUnregister == null) return;
        try {
            mUnregister.invoke(svc, lsnProxy);
        } catch (Throwable t) {
            EqLog.e("volume watch: unregisterListener failed", Engine.unwrap(t));
        }
        registered = false;
        logCounts("at the stop");
    }

    // ------------------------------------------------------------------ callbacks

    /** The callbacks arrive here on a binder thread (one-way calls: no reply). */
    private final class Lsn extends Binder {
        Lsn() {
            attachInterface(null, LSN_DESC);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            String name = codeName.get(code);
            if (name == null) {
                try {
                    return super.onTransact(code, data, reply, flags);
                } catch (Throwable t) {
                    return false;
                }
            }
            String args;
            int type = -1, vol = -1;
            try {
                data.enforceInterface(LSN_DESC);
                Class<?>[] types = argTypes.get(name);
                if (name.equals("onVolume") && types != null && types.length == 2 && types[0] == int.class && types[1] == int.class) {
                    type = data.readInt();
                    vol = data.readInt();
                    args = type + ", " + vol;
                } else {
                    args = decode(types, data);
                }
            } catch (Throwable t) {
                args = "(not decoded: " + t + ")";
            }
            final String what = name + "(" + args + ")";
            final String n = name;
            final int ty = type, v = vol;
            Handler h = w;
            if (h != null) h.post(new Runnable() {
                public void run() {
                    // the music's stream (as the last read named it): its volume now
                    if (running && v >= 0 && ty == lastStream && lastMusic && volume >= 0) changed(v, "onVolume");
                    callback(n, what, volumeLike(n));
                }
            });
            return true;
        }
    }

    /** The callbacks worth a fresh read: anything about volume, mute or the knob. */
    private static boolean volumeLike(String n) {
        String l = n.toLowerCase(Locale.US);
        return l.contains("volume") || l.contains("mute") || l.contains("knob") || l.equals("onstatuschanged");
    }

    private static String decode(Class<?>[] types, Parcel p) {
        if (types == null) return "?";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < types.length; i++) {
            if (i > 0) sb.append(", ");
            Class<?> t = types[i];
            if (t == int.class) sb.append(p.readInt());
            else if (t == boolean.class) sb.append(p.readInt() != 0);
            else if (t == byte.class) sb.append(p.readByte());
            else if (t == long.class) sb.append(p.readLong());
            else if (t == float.class) sb.append(p.readFloat());
            else if (t == String.class) sb.append('"').append(p.readString()).append('"');
            else if (t == byte[].class) {
                byte[] b = p.createByteArray();
                if (b == null) sb.append("null");
                else {
                    sb.append("byte[").append(b.length).append("]");
                    for (int k = 0; k < b.length && k < 24; k++) sb.append(k == 0 ? " " : ":").append(String.format(Locale.US, "%02x", b[k]));
                }
            } else if (t == int[].class) {
                int[] a = p.createIntArray();
                sb.append(a == null ? "null" : java.util.Arrays.toString(a));
            } else if (Parcelable.class.isAssignableFrom(t)) {
                if (p.readInt() == 0) sb.append("null");
                else {
                    try {
                        Parcelable.Creator<?> c = (Parcelable.Creator<?>) t.getField("CREATOR").get(null);
                        String s = String.valueOf(c.createFromParcel(p));
                        sb.append(t.getSimpleName()).append('{').append(s.length() > 400 ? s.substring(0, 400) + "..." : s).append('}');
                    } catch (Throwable e) {
                        sb.append(t.getSimpleName()).append(" (not read: ").append(e).append(')');
                        return sb.toString(); // the rest cannot be found after it
                    }
                }
            } else {
                sb.append(t.getSimpleName()).append(" (not read)");
                return sb.toString();
            }
        }
        return sb.toString();
    }

    /** On the watch thread: logs the callback (the first 30 of each and every 50th) and, for a volume one, reads soon after. */
    private void callback(String name, String what, boolean volumeLike) {
        Integer c = counts.get(name);
        int k = c == null ? 1 : c + 1;
        counts.put(name, k);
        if (k <= LOG_FIRST || k % 50 == 0)
            EqLog.i("volume watch: callback " + what + " [#" + k + " of " + name + "; volume " + volume + "]");
        if (volumeLike) {
            lastCallbackAt = SystemClock.uptimeMillis();
            lastCallback = name;
            if (w != null) {
                w.removeCallbacks(afterCallback);
                w.postDelayed(afterCallback, AFTER_CALLBACK_MS);
            }
        }
        long now = SystemClock.uptimeMillis();
        if (countsSince > 0 && now - countsSince > SUMMARY_MS) logCounts("over the last 10 minutes");
    }

    private void logCounts(String when) {
        if (counts.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : counts.entrySet()) sb.append(' ').append(e.getKey()).append(' ').append(e.getValue()).append(';');
        EqLog.i("volume watch: callbacks " + when + ":" + sb);
        counts.clear();
        countsSince = SystemClock.uptimeMillis();
    }

    private final Runnable afterCallback = new Runnable() {
        public void run() {
            read("a read 150 ms after " + lastCallback);
        }
    };

    // ------------------------------------------------------------------ reading

    private final Runnable poll = new Runnable() {
        public void run() {
            if (!running) return;
            if (svc != null && !registered && lsnProxy != null && mRegister != null) register();
            read(null);
            if (w != null) {
                w.removeCallbacks(this);
                w.postDelayed(this, registered ? POLL_CHECK_MS : pageOpen ? POLL_PAGE_MS : POLL_MS);
            }
        }
    };

    /** Reads the volume and the other candidates; logs each that changed and says what saw it. */
    private void read(String after) {
        if (!running) return;
        if (svc == null) return;
        int stream = Integer.MIN_VALUE, vol = Integer.MIN_VALUE, aa = Integer.MIN_VALUE, dipo = Integer.MIN_VALUE;
        Boolean mute = null;
        String err = null;
        try {
            stream = (Integer) mCurStream.invoke(svc);
            vol = (Integer) mGetVolume.invoke(svc, stream, 0);
            if (mGroupVol != null) {
                aa = (Integer) mGroupVol.invoke(svc, 3);
                dipo = (Integer) mGroupVol.invoke(svc, 4);
            }
            if (mMute != null) mute = (Boolean) mMute.invoke(svc);
        } catch (Throwable t) {
            err = String.valueOf(Engine.unwrap(t));
        }
        if (err != null) {
            if (problem.length() == 0) EqLog.w("volume watch: reading the volume failed: " + err);
            problem = "reading the volume failed";
            return;
        }
        problem = "";
        int[] mv = musicVolume(stream, vol, aa, dipo, volume);
        int music = mv[0];
        boolean changed = music != volume;
        // (logged when no callback told it first, or when the stream or the mute changed)
        if (changed || stream != lastStream || mute != null && !mute.equals(lastMute)) {
            String how = after != null ? after
                    : lastCallbackAt > 0 && SystemClock.uptimeMillis() - lastCallbackAt < 4000 ? "the regular read (" + lastCallback + " before it)"
                    : "the regular read, no volume callback before it";
            String note = mv[1] == FROM_GROUPS ? " (not the music's: the music volume groups give " + music + ")"
                    : mv[1] == KEPT ? " (not the music's: the music's volume stays " + music + ")" : "";
            EqLog.i(String.format(Locale.US, "volume watch: %s: stream type %d, its volume %d%s%s; volume groups 3: %d, 4: %d; "
                    + "Android's own %d; muted %s (%s)",
                    volume < 0 ? "first read" : changed ? "volume " + volume + " -> " + music : "volume " + music + ", other values changed",
                    stream, vol, note, music > Loudness.VOL_MAX ? " (over " + Loudness.VOL_MAX + ": taken as " + Loudness.VOL_MAX + ")" : "",
                    aa, dipo, androidVolume(), mute, how));
            lastStream = stream;
            lastMute = mute;
        }
        lastMusic = mv[1] == FROM_STREAM && vol >= 0;
        String how = after != null ? after : "regular read";
        changed(music, mv[1] == FROM_GROUPS ? how + ", the music volume groups" : how);
    }

    /**
     * The music's volume from one read: the stream the service names, its volume, the music volume groups 3 and 4
     * (Integer.MIN_VALUE when they cannot be read) and the music's volume last used (or -1). Returns {volume, FROM_STREAM
     * / FROM_GROUPS / KEPT}. The stream's volume counts when the stream is one seen with the music or its volume equals a
     * group's (a group can lag a step behind while the knob turns: the car's log, 2026-11-30); with no groups to compare, any
     * volume of 0 or more counts, as before. Otherwise the groups' volume when they agree, else the last one; with
     * nothing known yet, a group's volume or the stream's.
     */
    static int[] musicVolume(int stream, int vol, int g3, int g4, int last) {
        boolean groups = g3 != Integer.MIN_VALUE && g4 != Integer.MIN_VALUE;
        if (vol >= 0 && (!groups || stream == STREAM_ANDROID_AUTO || stream == STREAM_CARPLAY || vol == g3 || vol == g4))
            return new int[] {vol, FROM_STREAM};
        if (groups && g3 >= 0 && g3 == g4) return new int[] {g3, FROM_GROUPS};
        if (last >= 0) return new int[] {last, KEPT};
        if (groups && g3 >= 0) return new int[] {g3, FROM_GROUPS};
        if (groups && g4 >= 0) return new int[] {g4, FROM_GROUPS};
        return new int[] {vol, FROM_STREAM};
    }

    /** Android's own music volume (it followed the car's volume on the car; for the log only), or -1. */
    private int androidVolume() {
        try {
            return ((AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE)).getStreamVolume(AudioManager.STREAM_MUSIC);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** On the watch thread: the volume is v now; the listener hears it on the main thread when it changed. */
    private void changed(final int v, final String how) {
        if (v == volume) return;
        volume = v;
        main.post(new Runnable() {
            public void run() {
                Listener l = listener;
                if (l != null) l.onVolume(v, how);
            }
        });
    }
}
