package com.eqengine.app;

import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;

/**
 * EQ on CarPlay (0.7.3; on by default from 0.7.4; native/cpeq.h has the two files' layouts). The CarPlay watch
 * runs EQ Engine's filter inside the factory CarPlay app on CarPlay's music. This class
 * - writes the app's control file (the EQ settings, exactly what Android's filter gets, the
 *   Diagnostics switch, and how long the live view is wanted), on the background thread, latest
 *   first: a burst of slider moves becomes one write;
 * - maps the watch's live file read-only (on the background thread) and hands the screen its
 *   numbers (the level, the live view, the processing time) as the same arrays the audio server's
 *   filter gives, so the meter, the live view and Status show CarPlay's music while it plays.
 * Reading the mapping is a memory read; the screen's thread does no file work.
 */
final class CarPlayEq {
    static final String CTL = "/dev/eqengine/share/cp_eq.bin";
    static final String LIVE = "/dev/eqengine/cpw/live.bin";
    private static final int CPE_MAGIC = 0x31455043, CPE_VERSION = 1, CPE_HDR = 6, CPE_NSET3 = 99, CPE_NSET4 = 101, CPE_NSET5 = 105;
    private static final int CPL_MAGIC = 0x314c5043, CPL_BYTES = 4096;
    /* cpl_live, as int32 indexes */
    private static final int L_MAGIC = 0, L_SEQ = 2, L_PID = 3, L_STATE = 4, L_WHY = 5, L_RATE = 6, L_FRAMES = 7, L_BLKSEQ = 8,
            L_BLKMS = 9, L_PEAK = 10, L_RMS = 11, L_AVG = 12, L_MAX = 13, L_MING = 14, L_LIMITED = 15, L_CLIPPED = 16,
            L_INCLIP = 17, L_CTLSEQ = 18, L_LIB = 19, L_SPECSEQ = 20, L_SPECMS = 21, L_SPEC = 22;
    /* (after 0.7.6) the answers for the settings in use: their seq, the largest boost (3), the rate, the solved gains (10) */
    private static final int L_ANSSEQ = L_SPEC + 48, L_ANSPEAK = L_ANSSEQ + 1, L_ANSRATE = L_ANSPEAK + 3, L_ANSGAINS = L_ANSRATE + 1;
    /* (0x327) where the newest analysis's windows are centred, frames from its write's first sample */
    private static final int L_SPECLEAD = L_ANSGAINS + 10;
    static final int NSPEC = 48, L_N = L_SPECLEAD + 1;
    static final int IDLE = 0, PASSING = 1, PROCESSING = 2;
    static final int WHY_NONE = 0, WHY_SWITCH = 1, WHY_NOSET = 2, WHY_OFF = 3, WHY_FORMAT = 4, WHY_MIC = 5, WHY_STARTED = 6;

    private static final Object LOCK = new Object();
    private static byte[] nextSet, lastSet;
    private static boolean nextOn, lastOn, queued, warned;
    private static int seq = (int) (SystemClock.uptimeMillis() & 0x3fffffff);
    /**
     * the last control file written: its seq and settings, and the seq of the first write with
     * those settings (the live view's once-a-second rewrites keep them) (for the watch's answers;
     * under LOCK)
     */
    private static int writtenSeq, setSince;
    private static byte[] writtenSet;
    private static volatile int liveUntil;
    private static long lastLive;
    private static volatile MappedByteBuffer map;
    private static volatile long mapTried;
    private static boolean mapping;

    private CarPlayEq() {}

    // ------------------------------------------------------------------ the control file

    /**
     * 0.7.8: the settings layout the watch in the CarPlay app takes: 5 (0.8.1: the loudness lift) from a
     * watch with filter 0x327, 4 (stereo width, mono bass, mid/side bands) from one with 0x326, else 3
     * (every watch takes it; the CarPlay app keeps the watch it loaded at the car start, so an older
     * one runs until the next).
     */
    private static int layout(int[] v) {
        return v != null && Engine.loudLib(v[L_LIB]) ? 5 : v != null && Engine.msLib(v[L_LIB]) ? 4 : 3;
    }

    /** The settings as the watch takes them (0.8.2: the EQ's bands off and the rest on, from a watch with filter 0x328). */
    private static byte[] param(EqSettings s) {
        int[] v = snapshot();
        return s.toParam(layout(v), v != null && Engine.restLib(v[L_LIB]));
    }

    /** The settings as they are now (called with every push to Android's filter, and at the start). */
    static void push(EqSettings s) {
        byte[] b = param(s);
        synchronized (LOCK) {
            lastSet = b;
            lastOn = s.cpEq;
        }
        post(b, s.cpEq);
    }

    /** While the live view is shown: keeps the watch analysing CarPlay's music (written once a second). */
    static void keepLive() {
        long now = SystemClock.uptimeMillis();
        if (now - lastLive < 1000) return;
        lastLive = now;
        liveUntil = (int) (now + 3000);
        byte[] b;
        boolean on;
        synchronized (LOCK) {
            b = lastSet;
            on = lastOn;
        }
        if (b != null) post(b, on);
    }

    /** Every few seconds: writes the file again if it went away (EQ Engine off and on), maps the live file. */
    static void tick(EqSettings s) {
        final byte[] b = param(s);
        final boolean on = s.cpEq;
        final boolean changed;
        synchronized (LOCK) {
            // 0.7.8: the layout follows the watch (mapped later, or a new one at a car start)
            changed = lastSet != null && !java.util.Arrays.equals(lastSet, b);
            lastSet = b;
            lastOn = on;
        }
        Bg.run(new Runnable() {
            public void run() {
                if (changed || !new File(CTL).exists()) write(b, on);
                if (map == null || stale()) mapLive();
            }
        });
    }

    private static void post(byte[] b, boolean on) {
        synchronized (LOCK) {
            nextSet = b;
            nextOn = on;
            if (queued) return;
            queued = true;
        }
        Bg.run(new Runnable() {
            public void run() {
                byte[] x;
                boolean o;
                synchronized (LOCK) {
                    x = nextSet;
                    o = nextOn;
                    queued = false;
                }
                write(x, o);
            }
        });
    }

    /** On the background thread: a temporary file, then renamed, so the watch never reads half of one. */
    private static void write(byte[] set, boolean on) {
        if (set == null || (set.length != CPE_NSET3 * 4 && set.length != CPE_NSET4 * 4 && set.length != CPE_NSET5 * 4)) return;
        File f = new File(CTL), dir = f.getParentFile();
        if (dir == null || !dir.isDirectory()) return; // made by the installer (an older install has none yet)
        int[] h = {CPE_MAGIC, CPE_VERSION, ++seq, on ? 1 : 0, liveUntil, 0};
        byte[] all = new byte[CPE_HDR * 4 + set.length];
        System.arraycopy(Engine.intsToBytes(h), 0, all, 0, CPE_HDR * 4);
        System.arraycopy(set, 0, all, CPE_HDR * 4, set.length);
        File tmp = new File(dir, "cp_eq.bin.tmp");
        FileOutputStream o = null;
        try {
            o = new FileOutputStream(tmp);
            o.write(all);
            o.close();
            o = null;
            tmp.setReadable(true, false); // the CarPlay app reads it (apps write with umask 077)
            if (!tmp.renameTo(f)) throw new java.io.IOException("rename failed");
            synchronized (LOCK) {
                if (writtenSet == null || !java.util.Arrays.equals(writtenSet, set)) setSince = h[2];
                writtenSeq = h[2];
                writtenSet = set;
            }
        } catch (Throwable t) {
            if (!warned) EqLog.e("writing the CarPlay EQ's settings failed", t);
            warned = true;
        } finally {
            if (o != null) try {
                o.close();
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ the live file

    /** Never mapped, or not playing through the EQ: mapped again every 30 s (a new CarPlay watch may have made a new file). */
    private static boolean stale() {
        int[] v = snapshot();
        return v == null || !playing(v) && SystemClock.uptimeMillis() - mapTried > 30000;
    }

    /** On the background thread, at most every 5 s. */
    private static void mapLive() {
        long now = SystemClock.uptimeMillis();
        if (now - mapTried < 5000) return;
        mapTried = now;
        File f = new File(LIVE);
        if (!f.exists() || f.length() < CPL_BYTES) {
            map = null;
            return;
        }
        RandomAccessFile r = null;
        try {
            r = new RandomAccessFile(f, "r");
            MappedByteBuffer m = r.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, CPL_BYTES);
            m.order(ByteOrder.LITTLE_ENDIAN);
            map = m.getInt(4 * L_MAGIC) == CPL_MAGIC ? m : null;
        } catch (Throwable t) {
            map = null;
        } finally {
            if (r != null) try {
                r.close(); // the mapping stays
            } catch (Throwable ignored) {
            }
        }
    }

    /** One consistent copy of the live file's numbers (cpl_live as ints), or null. */
    static int[] snapshot() {
        MappedByteBuffer m = map;
        if (m == null) return null;
        int[] v = new int[L_N];
        for (int t = 0; t < 4; t++) {
            int s1 = m.getInt(4 * L_SEQ);
            if ((s1 & 1) != 0) continue;
            for (int i = 0; i < L_N; i++) v[i] = m.getInt(4 * i);
            if (m.getInt(4 * L_SEQ) == s1 && v[L_MAGIC] == CPL_MAGIC) return v;
        }
        return null;
    }

    /** ms since a CLOCK_MONOTONIC time in ms (low 32 bits), as the watch writes them. */
    private static int age(int ms) {
        return (int) SystemClock.uptimeMillis() - ms;
    }

    /** CarPlay's music is going through the EQ right now (a buffer in the last half second). */
    static boolean playing(int[] v) {
        return v != null && v[L_STATE] == PROCESSING && age(v[L_BLKMS]) >= 0 && age(v[L_BLKMS]) < 500;
    }

    /** As Engine.P_LEVEL: buffers, age ms, peak, average 0.01 dBFS, frames, rate. */
    static int[] level(int[] v) {
        return new int[] {v[L_BLKSEQ], age(v[L_BLKMS]), v[L_PEAK], v[L_RMS], v[L_FRAMES], v[L_RATE]};
    }

    /**
     * As Engine.spectra()'s readings: analyses, age ms, lead (where its windows are centred, frames from
     * the first sample of the write it was made in; an older layer's end at its write's newest sample),
     * rate, band levels; null when there is none yet.
     */
    static int[] spectrum(int[] v) {
        if (v[L_SPECSEQ] == 0) return null;
        int[] s = new int[4 + NSPEC];
        s[0] = v[L_SPECSEQ];
        s[1] = age(v[L_SPECMS]);
        s[2] = Engine.loudLib(v[L_LIB]) ? v[L_SPECLEAD] : v[L_FRAMES] - 2048;
        s[3] = v[L_RATE];
        System.arraycopy(v, L_SPEC, s, 4, NSPEC);
        return s;
    }

    /** The filter core's version in the CarPlay app (0 none). */
    static int lib(int[] v) {
        return v == null ? 0 : v[L_LIB];
    }

    static int state(int[] v) {
        return v == null ? IDLE : v[L_STATE];
    }

    /**
     * (after 0.7.6) The watch's answers for settings x, when they are the ones it has in use (the
     * last control file written, and its seq): {largest boost 0.01 dB, Hz, rate, solved gain 0..9
     * in 0.01 dB}; null when it has none for them (an older watch, not mapped, not caught up yet).
     */
    static int[] answers(EqSettings x) {
        byte[] want = param(x);
        int ws, since;
        byte[] wb;
        synchronized (LOCK) {
            ws = writtenSeq;
            since = setSince;
            wb = writtenSet;
        }
        if (wb == null || !java.util.Arrays.equals(want, wb)) return null;
        int[] v = snapshot();
        // for a write with these same settings: from the first such write to the last one
        if (v == null || v[L_ANSSEQ] == 0 || v[L_ANSSEQ] - since < 0 || ws - v[L_ANSSEQ] < 0) return null;
        int[] a = new int[3 + 10];
        System.arraycopy(v, L_ANSPEAK, a, 0, 3);
        System.arraycopy(v, L_ANSGAINS, a, 3, 10);
        return a;
    }

    /**
     * The watch is in a CarPlay app that runs now, with its live file (it can show CarPlay's levels
     * and live view); a live file left by an app that has gone does not count.
     */
    static boolean present() {
        int[] v = snapshot();
        return v != null && v[L_LIB] != 0 && v[L_PID] > 0 && new File("/proc/" + v[L_PID]).exists();
    }

    static int why(int[] v) {
        return v == null ? WHY_NONE : v[L_WHY];
    }

    static int rate(int[] v) {
        return v[L_RATE];
    }

    /** Processing per buffer over the last second (ns): {average, largest}, and the buffer's frames. */
    static int[] processing(int[] v) {
        return new int[] {v[L_AVG], v[L_MAX], v[L_FRAMES]};
    }

    /** The clip guard's lowest gain over the last second, x 10000 (10000 = idle). */
    static int minGain(int[] v) {
        return v[L_MING];
    }

    static int arrivedClipped(int[] v) {
        return v[L_INCLIP];
    }

    /** The live file says why a stream plays untouched, in a few words for the screen. */
    static String whyText(int why) {
        switch (why) {
        case WHY_SWITCH: return "switched off here";
        case WHY_NOSET: return "no settings sent yet";
        case WHY_OFF: return "EQ Engine is off";
        case WHY_FORMAT: return "not the music stream (Siri, a call)";
        case WHY_MIC: return "dry during Siri or a call";
        case WHY_STARTED: return "gets the EQ from the next track or resume";
        default: return "";
        }
    }
}
