package com.eqengine.app;

import java.util.Locale;

/**
 * Loudness (filter 0x327 on, settings layout 5). Hearing is less sensitive to low and very
 * high frequencies when music plays quietly (ISO 226, normal equal-loudness-level contours), so the
 * same music loses its balance when it is turned down. This gives back what is missing, by the car's
 * volume (VolumeWatch reads it from the factory audio service): a low and a high shelf after the EQ,
 * the same on every lane, worked out here and eased over about half a second by the engine.
 *
 * The presets' lifts are calculated from ISO 226 by tools/loudness/iso226_presets.py, not measured in
 * any car: Gentle, Moderate and Strong are music 5, 10 and 15 dB quieter than at the normal volume
 * (10, 20 and 30 dB quieter were too much in the first car they played in). Their volumes, 3 and 12,
 * are about what suited that car; how many dB a step of the car's volume is has not been measured,
 * and the steps are not equal (about 1.5 times larger at volume 5 than at 10 on this unit).
 *
 * At the low volume and below all of the lift plays, at the normal volume and above none of it.
 * Between them it follows a half cosine, so there is no corner at either end; it stays within about
 * a tenth of the full lift of a straight line, which is about what the standard gives per dB. The
 * current lift is process-wide: every settings parameter written now carries it
 * (EqSettings.toParam), Android's filter and the CarPlay layer alike.
 */
final class Loudness {
    /** The car's volume steps as the factory screen shows them (0..45 on this unit; a larger value is clamped). */
    static final int VOL_MAX = 45;
    static final int GENTLE = 0, MODERATE = 1, STRONG = 2, CUSTOM = 3;
    static final String[] PRESET_NAMES = {"Gentle", "Moderate", "Strong", "Custom"};
    /** Presets: {bass 0.01 dB, treble 0.01 dB, low volume, normal volume} (iso226_presets.py --check). */
    private static final int[][] PRESETS = {{200, 100, 3, 12}, {350, 150, 3, 12}, {550, 200, 3, 12}};
    /** The presets' shelves: the midpoints, of the choices below, that fit the standard best. */
    static final int PRESET_BASS_HZ = 200, PRESET_TREBLE_HZ = 10000;
    static final int BASS_MAX = 1500, TREBLE_MAX = 1200, STEP_CDB = 50;
    /** The shelves' midpoints to choose from (the filter takes 40..300 Hz and 2..16 kHz). */
    static final int[] LOW_MIDPOINTS = {60, 80, 100, 120, 150, 200};
    static final int[] HIGH_MIDPOINTS = {6000, 8000, 10000, 12000};
    /** The low and the normal volume stay at least this many steps apart. */
    static final int MIN_SPAN = 2;

    /** The lift playing now (0.01 dB), eased by the engine; 0 when loudness is off. Main thread writes, any thread reads. */
    static volatile int nowLo, nowHi;

    private Loudness() {}

    /** How much of the lift plays at volume vol: 1 up to the low volume, 0 from the normal one, a half cosine between. */
    static double amount(double vol, int low, int normal) {
        if (vol <= low) return 1.0;
        if (vol >= normal) return 0.0;
        return 0.5 * (1.0 + Math.cos(Math.PI * (vol - low) / (normal - low)));
    }

    /** The lift (0.01 dB, rounded to 0.1 dB) for maxCdb at volume vol; 0 when vol is not known (< 0). */
    static int lift(int maxCdb, int vol, int low, int normal) {
        if (vol < 0 || maxCdb <= 0) return 0;
        return (int) Math.round(maxCdb * amount(Math.min(vol, VOL_MAX), low, normal) / 10.0) * 10;
    }

    /** Puts preset p's values into s (Custom keeps what is there). */
    static void applyPreset(EqSettings s, int p) {
        s.liftPreset = p;
        if (p < 0 || p >= PRESETS.length) return;
        s.bassLift = PRESETS[p][0];
        s.trebleLift = PRESETS[p][1];
        s.lowVol = PRESETS[p][2];
        s.normalVol = PRESETS[p][3];
        s.bassLiftHz = PRESET_BASS_HZ;
        s.trebleLiftHz = PRESET_TREBLE_HZ;
    }

    /** The preset s's values match, or CUSTOM. */
    static int presetOf(EqSettings s) {
        for (int p = 0; p < PRESETS.length; p++)
            if (s.bassLift == PRESETS[p][0] && s.trebleLift == PRESETS[p][1] && s.lowVol == PRESETS[p][2]
                    && s.normalVol == PRESETS[p][3] && s.bassLiftHz == PRESET_BASS_HZ
                    && s.trebleLiftHz == PRESET_TREBLE_HZ) return p;
        return CUSTOM;
    }

    /** The next of the choices after v (wrapping), for the frequency chips. */
    static int next(int[] choices, int v) {
        for (int i = 0; i < choices.length; i++)
            if (choices[i] == v) return choices[(i + 1) % choices.length];
        return choices[0];
    }

    /**
     * Headroom (0.8.5): how far the preamp goes down (0.01 dB) for the lift: the larger of the two lifts playing now, so
     * the lift never pushes music that already peaks at full scale past it, and the clip guard stays idle. It follows the
     * volume with the lift (eased with it): all of it at and below the low volume, none from the normal one. Until 0.8.4
     * this was a choice: the clip guard (the default, which then limited most of the time on loud music) or the largest
     * lift off the preamp at every volume.
     */
    static int preampCut(EqSettings s) {
        return s.liftOn ? Math.max(clampLift(nowLo, BASS_MAX), clampLift(nowHi, TREBLE_MAX)) : 0;
    }

    private static int clampLift(int v, int max) {
        return v < 0 ? 0 : v > max ? max : v;
    }

    static String hz(int hz) {
        return hz >= 1000 ? (hz % 1000 == 0 ? (hz / 1000) + " kHz" : String.format(Locale.US, "%.1f kHz", hz / 1000.0)) : hz + " Hz";
    }

    static String db(int cdb) {
        return String.format(Locale.US, "+%.1f dB", cdb / 100.0);
    }

    /** A cut of the preamp (0.01 dB) as the Loudness page shows it: −3.5 dB, or 0.0 dB. */
    static String cutDb(int cdb) {
        return String.format(Locale.US, cdb > 0 ? "−%.1f dB" : "%.1f dB", cdb / 100.0);
    }

    static String describe(EqSettings s) {
        return (s.liftOn ? "on" : "off") + " " + PRESET_NAMES[Math.max(0, Math.min(3, s.liftPreset))] + ": bass " + db(s.bassLift)
                + " below " + hz(s.bassLiftHz) + ", treble " + db(s.trebleLift) + " above " + hz(s.trebleLiftHz)
                + ", low volume " + s.lowVol + ", normal volume " + s.normalVol;
    }
}
