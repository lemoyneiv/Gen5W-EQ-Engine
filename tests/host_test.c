/* Host tests for eqengine.c (0.6.6), driven the way AudioFlinger 4.4 drives an insert effect.
 * The source is included directly so internal functions (design, response) can be checked. */
/* the very high quality loader: a marker file and the PC build of the library (see vhq/host/run.sh) */
#define VHQ_MARK "/tmp/eqe_host_vhq_load"
#define VHQ_LIB "/tmp/vhqhost_40_9/o2/libaudio-resampler.so"
#include "../native/eqengine.c"
#include "ref_process_073.inc"

#include <stdio.h>

static const effect_uuid_t IMPL = { 0x64b3439e, 0x9662, 0x4040, 0x9fd1, { 0x83, 0xf1, 0x16, 0xf7, 0x49, 0x88 } };
static int fails;
#define CHECK(c) do { if (!(c)) { fprintf(stderr, "FAIL line %d: %s\n", __LINE__, #c); fails++; } } while (0)

static int32_t cmd_int(effect_handle_t h, uint32_t code, uint32_t size, void *data, int32_t *reply) {
    uint32_t rs = sizeof(int32_t);
    return (*h)->command(h, code, size, data, &rs, reply);
}

static int32_t set_param_raw(effect_handle_t h, int32_t id, const void *v, uint32_t vsize) {
    uint32_t total = sizeof(effect_param_t) + 4 + vsize;
    char *buf = calloc(1, total);
    effect_param_t *p = (effect_param_t *)buf;
    p->psize = 4;
    p->vsize = vsize;
    memcpy(p->data, &id, 4);
    memcpy(p->data + 4, v, vsize);
    int32_t reply = 99;
    int32_t r = cmd_int(h, EFFECT_CMD_SET_PARAM, total, p, &reply);
    free(buf);
    return r ? r : reply;
}

static int32_t get_param(effect_handle_t h, int32_t id, void *value, uint32_t vsize, uint32_t *got) {
    uint32_t total = sizeof(effect_param_t) + 4 + vsize;
    char *buf = calloc(1, total);
    effect_param_t *p = (effect_param_t *)buf;
    p->psize = 4;
    p->vsize = vsize;
    memcpy(p->data, &id, 4);
    uint32_t rs = total;
    int32_t r = (*h)->command(h, EFFECT_CMD_GET_PARAM, sizeof(effect_param_t) + 4, buf, &rs, buf);
    if (r == 0 && p->status == 0) {
        memcpy(value, p->data + 4, p->vsize);
        *got = p->vsize;
    }
    int32_t st = r ? r : p->status;
    free(buf);
    return st;
}

static eqe_settings mk(int eq_on, int pre, int guard, const int *bands) {
    eqe_settings s;
    memset(&s, 0, sizeof(s));
    s.layout = 5;
    s.width_pct = 100;
    s.eq_on = eq_on;
    s.preamp_cdb = pre;
    s.guard_on = guard;
    for (int i = 0; i < EQE_NB; i++) s.band_cdb[i] = bands ? bands[i] : 0;
    return s;
}

static eqe_settings mk_ends(int eq_on, int pre, int guard, const int *bands, int ends) {
    eqe_settings s = mk(eq_on, pre, guard, bands);
    s.ends = ends;
    return s;
}

/* the filters that play (0x32A: there are two sets) */
#define CUR(c) (&(c)->chain[(c)->cx])

/* turns the filter on, past its own fade in from the input (0x32A; that has tests of its own) */
static int32_t enable(effect_handle_t h, int32_t *reply) {
    int32_t r = cmd_int(h, EFFECT_CMD_ENABLE, 0, NULL, reply);
    ((eqe_ctx *)h)->edge = EDGE_LEN;
    return r;
}

static int32_t apply(effect_handle_t h, eqe_settings s) { return set_param_raw(h, EQE_PARAM_SETTINGS, &s, sizeof(s)); }

/* the designed response at f, dB */
static double resp_at(eqe_ctx *c, double f) {
    double r = 0.0;
    for (int j = 0; j < EQE_NBAND; j++) r += coefs_db(&c->chain[c->cx].band[j].tgt, f, c->rate);
    return r;
}

static effect_handle_t make(double rate, int16_t *inbuf, int16_t *outbuf, int frames, int accumulate) {
    effect_handle_t h = NULL;
    if (AELI.create_effect(&IMPL, 0, 2, &h) != 0) return NULL;
    int32_t reply = 99;
    cmd_int(h, EFFECT_CMD_INIT, 0, NULL, &reply);
    effect_config_t cfg;
    memset(&cfg, 0, sizeof(cfg));
    cfg.inputCfg.buffer.frameCount = frames;
    cfg.inputCfg.buffer.raw = inbuf;
    cfg.outputCfg.buffer.frameCount = frames;
    cfg.outputCfg.buffer.raw = outbuf;
    cfg.inputCfg.samplingRate = cfg.outputCfg.samplingRate = (uint32_t)rate;
    cfg.inputCfg.channels = cfg.outputCfg.channels = AUDIO_CHANNEL_OUT_STEREO;
    cfg.inputCfg.format = cfg.outputCfg.format = AUDIO_FORMAT_PCM_16_BIT;
    cfg.inputCfg.accessMode = EFFECT_BUFFER_ACCESS_READ;
    cfg.outputCfg.accessMode = accumulate ? EFFECT_BUFFER_ACCESS_ACCUMULATE : EFFECT_BUFFER_ACCESS_WRITE;
    cmd_int(h, EFFECT_CMD_SET_CONFIG, sizeof(cfg), &cfg, &reply);
    return h;
}

/* measured response of the solved filters at the band centres vs the sliders */
static double centre_error(eqe_ctx *c) {
    double worst = 0.0;
    for (int i = 0; i < EQE_NB; i++) {
        if (!band_usable(c->rate, i)) continue;
        double r = 0.0;
        for (int j = 0; j < EQE_NB; j++) r += coefs_db(&c->chain[c->cx].band[j].tgt, kCenters[i], c->rate);
        double e = fabs(r - c->set.band_cdb[i] / 100.0);
        if (e > worst) worst = e;
    }
    return worst;
}

static uint32_t lcg = 12345;
static double rnd(void) {
    lcg = lcg * 1664525u + 1013904223u;
    return (lcg >> 8) / 16777216.0;
}

/* runs a stereo sine through h (in place) for `seconds`, returns output RMS over the last half */
static double sine_gain_db(effect_handle_t h, double rate, double f, double amp, double seconds, int16_t *buf, int frames) {
    int total = (int)(seconds * rate);
    double ph = 0.0, sin_sum = 0.0, sout_sum = 0.0;
    int done = 0;
    audio_buffer_t b = { (size_t)frames, { buf } };
    while (done < total) {
        double in[8192];
        for (int i = 0; i < frames; i++) {
            double v = amp * sin(ph);
            ph += 2.0 * EQE_PI * f / rate;
            in[i] = v;
            buf[2 * i] = buf[2 * i + 1] = (int16_t)floor(v * 32767.0 + 0.5);
        }
        (*h)->process(h, &b, &b);
        for (int i = 0; i < frames; i++) {
            if (done + i > total / 2) {
                sin_sum += in[i] * in[i] * 32767.0 * 32767.0;
                sout_sum += (double)buf[2 * i] * buf[2 * i];
            }
        }
        done += frames;
    }
    return 10.0 * log10(sout_sum / sin_sum);
}

/* 0x326: a tone with level al on the left and ar on the right (fractions of full scale, same phase;
 * a negative level is the opposite phase) through h for `seconds`; each speaker's level at the tone
 * over the last half (whole cycles), in dB relative to the larger of the two input levels. */
static void tone_lr(effect_handle_t h, double rate, double f, double al, double ar, double seconds, int16_t *buf, int frames,
                    double *gl, double *gr) {
    int total = (int)(seconds * rate), start = total / 2, done = 0;
    double ph = 0.0, sl = 0.0, cl = 0.0, sr = 0.0, cr = 0.0;
    double *phs = (double *)malloc(sizeof(double) * frames);
    audio_buffer_t b = { (size_t)frames, { buf } };
    while (done < total) {
        for (int i = 0; i < frames; i++) {
            phs[i] = ph;
            double v = sin(ph);
            buf[2 * i] = (int16_t)floor(al * v * 32767.0 + 0.5);
            buf[2 * i + 1] = (int16_t)floor(ar * v * 32767.0 + 0.5);
            ph += 2.0 * EQE_PI * f / rate;
        }
        (*h)->process(h, &b, &b);
        for (int i = 0; i < frames; i++) {
            int k = done + i;
            if (k < start || k >= total) continue;
            sl += buf[2 * i] * sin(phs[i]);
            cl += buf[2 * i] * cos(phs[i]);
            sr += buf[2 * i + 1] * sin(phs[i]);
            cr += buf[2 * i + 1] * cos(phs[i]);
        }
        done += frames;
    }
    free(phs);
    double n = total - start, ref = (fabs(al) > fabs(ar) ? fabs(al) : fabs(ar)) * 32767.0;
    double al_out = 2.0 * sqrt(sl * sl + cl * cl) / n, ar_out = 2.0 * sqrt(sr * sr + cr * cr) / n;
    *gl = al_out > 0 ? 20.0 * log10(al_out / ref) : -999.0;
    *gr = ar_out > 0 ? 20.0 * log10(ar_out / ref) : -999.0;
}

int main(void) {
    /* the loader runs once, at the library's first call: the marker must exist before that */
    { FILE *m = fopen(VHQ_MARK, "w"); if (m) fclose(m); }
    int32_t reply;
    uint32_t got;
    effect_descriptor_t d;

    /* ---- library basics */
    CHECK(AELI.tag == AUDIO_EFFECT_LIBRARY_TAG);
    CHECK(EFFECT_API_VERSION_MAJOR(AELI.version) == 3);
    CHECK(AELI.get_descriptor(&IMPL, &d) == 0);
    CHECK(EFFECT_API_VERSION_MAJOR(d.apiVersion) == 2);
    effect_uuid_t other = IMPL;
    other.timeLow ^= 1;
    CHECK(AELI.get_descriptor(&other, &d) == -EINVAL);
    effect_handle_t h0 = NULL;
    CHECK(AELI.create_effect(&other, 0, 2, &h0) == -ENOENT);

    enum { N = 2048 };
    int16_t *mix = calloc(N * 2, sizeof(int16_t));
    int16_t *ref = calloc(N * 2, sizeof(int16_t));
    audio_buffer_t b = { N, { mix } };

    /* ---- no settings yet: bit-exact, delayed by LA - 1 */
    effect_handle_t h = make(44100, mix, mix, N, 0);
    CHECK(h != NULL);
    for (int i = 0; i < N * 2; i++) ref[i] = mix[i] = (int16_t)((i * 7919) % 65536 - 32768);
    CHECK((*h)->process(h, &b, &b) == -ENODATA);
    CHECK(memcmp(mix, ref, N * 4) == 0);
    CHECK(enable(h, &reply) == 0 && reply == 0);
    CHECK((*h)->process(h, &b, &b) == 0);
    {
        int ok = 1;
        for (int f = 0; f < N; f++) {
            int16_t el = f < LA - 1 ? 0 : ref[2 * (f - (LA - 1))];
            int16_t er = f < LA - 1 ? 0 : ref[2 * (f - (LA - 1)) + 1];
            if (mix[2 * f] != el || mix[2 * f + 1] != er) ok = 0;
        }
        CHECK(ok);
    }

    /* ---- parameter checks */
    int32_t ver = 0;
    CHECK(get_param(h, EQE_PARAM_VERSION, &ver, 4, &got) == 0 && ver == 0x32B);
    {
        /* very high quality loader: the marker was there at the first call, so the PC build of
           libaudio-resampler.so is loaded and its status is readable */
        int32_t vq[8];
        CHECK(get_param(h, EQE_PARAM_VHQ, vq, sizeof(vq), &got) == 0);
        printf("very high quality loader: state %d, %d taps per side, %d phase bits, table version %d\n", vq[0], vq[4], vq[5], vq[6]);
        CHECK(vq[0] == 1 && vq[4] == 40 && vq[5] == 9 && vq[6] == 1);
        CHECK(dlopen("libaudio-resampler.so", RTLD_NOW | RTLD_NOLOAD) != NULL);
    }
    eqe_settings bad = mk(1, 0, 1, NULL);
    bad.layout = 1; /* layout 1 is 16 values, not the whole struct */
    CHECK(apply(h, bad) == -EINVAL);
    bad.layout = 2; /* layout 2 is 17 values */
    CHECK(apply(h, bad) == -EINVAL);
    bad.layout = 3; /* layout 3 is 99 values, not the whole struct */
    CHECK(apply(h, bad) == -EINVAL);
    bad.layout = 4; /* layout 4 is 101 values, not the whole struct */
    CHECK(apply(h, bad) == -EINVAL);
    bad.layout = 6;
    CHECK(apply(h, bad) == -EINVAL);
    bad = mk(1, 0, 1, NULL);
    bad.ends = 4;
    CHECK(apply(h, bad) == -EINVAL);
    bad = mk(1, 0, 1, NULL); /* layout 3 sent as 16 or 17 values */
    CHECK(set_param_raw(h, EQE_PARAM_SETTINGS, &bad, EQE_SET1_BYTES) == -EINVAL);
    CHECK(set_param_raw(h, EQE_PARAM_SETTINGS, &bad, EQE_SET2_BYTES) == -EINVAL);
    {
        /* an app from 0.6.6 .. 0.6.10 sends layout 2 (17 values): accepted as Easy mode */
        eqe_settings o2 = mk_ends(1, 0, 1, NULL, EQE_ENDS_HIGH);
        o2.layout = 2;
        o2.band_cdb[2] = -400;
        o2.mode = 1;     /* past the 17 values: not sent, so not seen */
        o2.nx = 5;
        CHECK(set_param_raw(h, EQE_PARAM_SETTINGS, &o2, EQE_SET2_BYTES) == 0);
        eqe_ctx *cc = (eqe_ctx *)h;
        CHECK(cc->set.layout == 5 && cc->set.width_pct == 100 && cc->set.mode == 0 && cc->set.nx == 0 && cc->set.ends == EQE_ENDS_HIGH && cc->set.band_cdb[2] == -400);
    }
    {
        /* an app from before 0.6.6 sends layout 1 (16 values): accepted, both ends peaks */
        eqe_settings old = mk(1, 0, 1, NULL);
        old.layout = 1;
        old.band_cdb[0] = 300;
        CHECK(set_param_raw(h, EQE_PARAM_SETTINGS, &old, EQE_SET1_BYTES) == 0);
        CHECK(((eqe_ctx *)h)->set.layout == 5 && ((eqe_ctx *)h)->set.width_pct == 100 && ((eqe_ctx *)h)->set.mode == 0 && ((eqe_ctx *)h)->set.ends == 0 && ((eqe_ctx *)h)->set.band_cdb[0] == 300);
    }
    bad = mk(1, 0, 1, NULL);
    bad.band_cdb[3] = 1501;
    CHECK(apply(h, bad) == -EINVAL);
    bad = mk(1, 601, 1, NULL);
    CHECK(apply(h, bad) == -EINVAL);
    bad = mk(3, 0, 1, NULL); /* (2 is 0x328's: the bands off, the rest on) */
    CHECK(apply(h, bad) == -EINVAL);
    bad = mk(-1, 0, 1, NULL);
    CHECK(apply(h, bad) == -EINVAL);
    bad = mk(1, 0, 1, NULL);
    CHECK(set_param_raw(h, EQE_PARAM_SETTINGS, &bad, sizeof(bad) - 8) == -EINVAL);
    CHECK(set_param_raw(h, 99, &bad, sizeof(bad)) == -EINVAL);
    int32_t small[4];
    CHECK(get_param(h, EQE_PARAM_STATS, small, sizeof(small), &got) == -EINVAL);
    CHECK(get_param(h, EQE_PARAM_RESPONSE, small, sizeof(small), &got) == -EINVAL);

    /* ---- slider accuracy at the band centres */
    eqe_ctx *c = (eqe_ctx *)h;
    double worst_single = 0, worst_all = 0, worst_alt = 0, worst_rand = 0, worst_smile = 0;
    for (int k = 0; k < EQE_NB; k++) {
        int bands[EQE_NB] = {0};
        bands[k] = 1200;
        CHECK(apply(h, mk(1, 0, 1, bands)) == 0);
        double e = centre_error(c);
        if (e > worst_single) worst_single = e;
        bands[k] = -1200;
        CHECK(apply(h, mk(1, 0, 1, bands)) == 0);
        e = centre_error(c);
        if (e > worst_single) worst_single = e;
    }
    {
        int all6[EQE_NB], allm12[EQE_NB], alt[EQE_NB];
        for (int i = 0; i < EQE_NB; i++) { all6[i] = 600; allm12[i] = -1200; alt[i] = (i % 2) ? -1200 : 1200; }
        apply(h, mk(1, 0, 1, all6));
        worst_all = centre_error(c);
        apply(h, mk(1, 0, 1, allm12));
        if (centre_error(c) > worst_all) worst_all = centre_error(c);
        apply(h, mk(1, 0, 1, alt));
        worst_alt = centre_error(c);
        int smile[EQE_NB] = {800, 600, 300, 0, -200, -200, 0, 300, 600, 800};
        apply(h, mk(1, 0, 1, smile));
        worst_smile = centre_error(c);
    }
    for (int t = 0; t < 300; t++) {
        int bands[EQE_NB];
        for (int i = 0; i < EQE_NB; i++) bands[i] = (int)floor((rnd() * 24.0 - 12.0) * 2.0 + 0.5) * 50;
        CHECK(apply(h, mk(1, 0, 1, bands)) == 0);
        double e = centre_error(c);
        if (e > worst_rand) worst_rand = e;
    }
    printf("slider accuracy at band centres (worst error, dB): single band %.3f, all equal %.3f, "
           "smile %.3f, random (300) %.3f, alternating +-12 %.3f\n",
           worst_single, worst_all, worst_smile, worst_rand, worst_alt);
    CHECK(worst_single < 0.1);
    CHECK(worst_all < 0.1);
    CHECK(worst_smile < 0.1);
    CHECK(worst_rand < 0.25);
    CHECK(worst_alt < 1.0);
    /* plain graphic EQ (no correction) for comparison */
    {
        int all6[EQE_NB];
        for (int i = 0; i < EQE_NB; i++) all6[i] = 600;
        double worst = 0;
        for (int i = 0; i < EQE_NB; i++) {
            double r = 0;
            for (int j = 0; j < EQE_NB; j++) {
                coefs_t k = peaking(kCenters[j], all6[j] / 100.0, 44100);
                r += coefs_db(&k, kCenters[i], 44100);
            }
            if (fabs(r - 6.0) > worst) worst = fabs(r - 6.0);
        }
        printf("for comparison, the same all-+6 dB setting without correction is off by up to %.2f dB\n", worst);
    }

    /* ---- response query matches internal design */
    {
        int bands[EQE_NB] = {600, 0, 0, 0, 0, 0, 0, 0, 0, -600};
        apply(h, mk(1, 0, 1, bands));
        int32_t resp[EQE_NRESP];
        CHECK(get_param(h, EQE_PARAM_RESPONSE, resp, sizeof(resp), &got) == 0 && got == sizeof(resp));
        double f0 = eqe_resp_hz(0), f95 = eqe_resp_hz(EQE_NRESP - 1);
        CHECK(fabs(f0 - 20.0) < 1e-9 && fabs(f95 - 20000.0) < 1e-6);
        double mid = 0;
        for (int j = 0; j < EQE_NB; j++) mid += coefs_db(&c->chain[c->cx].band[j].tgt, eqe_resp_hz(48), 44100);
        CHECK(abs(resp[48] - (int32_t)floor(mid * 100 + 0.5)) <= 1);
        int32_t gains[EQE_NB];
        CHECK(get_param(h, EQE_PARAM_GAINS, gains, sizeof(gains), &got) == 0);
        eqe_settings back;
        CHECK(get_param(h, EQE_PARAM_SETTINGS, &back, sizeof(back), &got) == 0 && back.band_cdb[9] == -600);
    }
    AELI.release_effect(h);

    /* ---- time-domain gains agree with the design (and preamp) */
    {
        h = make(44100, mix, mix, N, 0);
        enable(h, &reply);
        int bands[EQE_NB] = {0, 0, 0, 0, 0, 600, 0, 0, 0, 0};
        apply(h, mk(1, -600, 1, bands));
        c = (eqe_ctx *)h;
        double fs[] = {100, 500, 1000, 3000, 12000};
        double worst = 0;
        for (int i = 0; i < 5; i++) {
            double want = -6.0;
            for (int j = 0; j < EQE_NB; j++) want += coefs_db(&c->chain[c->cx].band[j].tgt, fs[i], 44100);
            double meas = sine_gain_db(h, 44100, fs[i], 0.25, 1.0, mix, N);
            if (fabs(meas - want) > worst) worst = fabs(meas - want);
        }
        printf("time-domain vs designed response (5 tones): worst %.3f dB\n", worst);
        CHECK(worst < 0.05);
        AELI.release_effect(h);
    }

    /* ---- clip guard: +12 dB everywhere on near-full-scale noise */
    {
        h = make(44100, mix, mix, N, 0);
        enable(h, &reply);
        int bands[EQE_NB];
        for (int i = 0; i < EQE_NB; i++) bands[i] = 1200;
        apply(h, mk(1, 0, 1, bands));
        c = (eqe_ctx *)h;
        int maxabs = 0;
        long pinned = 0, total = 0;
        for (int blk = 0; blk < 60; blk++) {
            for (int i = 0; i < N * 2; i++) mix[i] = (int16_t)floor((rnd() * 2.0 - 1.0) * 30000.0);
            (*h)->process(h, &b, &b);
            for (int i = 0; i < N * 2; i++) {
                if (abs(mix[i]) > maxabs) maxabs = abs(mix[i]);
                if (mix[i] == 32767 || mix[i] == -32768) pinned++;
                total++;
            }
        }
        printf("clip guard on (+12 dB on near-full-scale noise): samples pinned at full scale %ld of %ld (%.4f%%)\n",
               pinned, total, 100.0 * pinned / total);
        CHECK(pinned * 1000 < total); /* only where dither met the ceiling */
        printf("clip guard on: loudest output sample %d, limited samples %u, clipped %u\n", maxabs, c->limited, c->clipped);
        CHECK(c->limited > 0 && c->clipped == 0);
        apply(h, mk(1, 0, 0, bands));
        for (int blk = 0; blk < 10; blk++) {
            for (int i = 0; i < N * 2; i++) mix[i] = (int16_t)floor((rnd() * 2.0 - 1.0) * 30000.0);
            (*h)->process(h, &b, &b);
        }
        printf("clip guard off: clipped samples %u\n", c->clipped);
        CHECK(c->clipped > 0);
        int32_t st[EQE_STATS_COUNT];
        CHECK(get_param(h, EQE_PARAM_STATS, st, sizeof(st), &got) == 0 && got == sizeof(st));
        CHECK(st[0] == 3 && st[1] == 44100 && st[19] == 0x32B && st[6] == 70 && st[16] > 0 && st[23] == 1);
        AELI.release_effect(h);
    }

    /* ---- average level and clipped-input counters */
    {
        h = make(44100, mix, mix, N, 0);
        enable(h, &reply);
        apply(h, mk(0, 0, 1, NULL)); /* EQ off: bit-exact path */
        int32_t st[EQE_STATS_COUNT];
        double ph = 0;
        /* 1 kHz sine at -20 dBFS peak: average -23.01 dB, nothing clipped */
        get_param(h, EQE_PARAM_STATS, st, sizeof(st), &got);
        for (int blk = 0; blk < 40; blk++) {
            for (int f = 0; f < N; f++, ph += 2 * M_PI * 1000.0 / 44100.0)
                mix[2 * f] = mix[2 * f + 1] = (int16_t)lrint(0.1 * 32768.0 * sin(ph));
            (*h)->process(h, &b, &b);
        }
        get_param(h, EQE_PARAM_STATS, st, sizeof(st), &got);
        printf("average level of a -20 dBFS sine: in %.2f, out %.2f dB; clipped input %d\n", st[24] / 100.0, st[25] / 100.0, st[26]);
        CHECK(abs(st[24] + 2301) <= 2 && abs(st[25] + 2301) <= 30 && st[26] == 0 && st[27] == 0);
        /* the same sine at 1.5x full scale, clamped the way Android's mixer does: flat-topped */
        long expect = 0; /* every sample of each run of 2 or more at the same rail, one channel */
        int16_t prevl = 0;
        int run = 0;
        for (int blk = 0; blk < 10; blk++) {
            for (int f = 0; f < N; f++, ph += 2 * M_PI * 1000.0 / 44100.0) {
                double v = 1.5 * 32768.0 * sin(ph);
                int16_t q = v > 32767 ? 32767 : v < -32768 ? -32768 : (int16_t)lrint(v);
                mix[2 * f] = mix[2 * f + 1] = q;
                if ((q == 32767 || q == -32768) && q == prevl) {
                    if (++run == 2) expect += 2; else expect += 1;
                } else {
                    run = (q == 32767 || q == -32768) ? 1 : 0;
                }
                prevl = q;
            }
            (*h)->process(h, &b, &b);
        }
        get_param(h, EQE_PARAM_STATS, st, sizeof(st), &got);
        printf("clamped sine at 1.5x full scale: clipped input samples %d (both channels), %ld expected; average in %.2f dB\n",
               st[26], 2 * expect, st[24] / 100.0);
        CHECK(st[26] == 2 * expect && st[27] == st[26]);
        /* a single full-scale sample is a peak, not clipping */
        memset(mix, 0, sizeof(int16_t) * 2 * N);
        mix[100] = 32767; mix[101] = -32768; mix[300] = 32767;
        (*h)->process(h, &b, &b);
        get_param(h, EQE_PARAM_STATS, st, sizeof(st), &got);
        printf("isolated full-scale samples: clipped input %d (expected 0)\n", st[26]);
        CHECK(st[26] == 0);
        /* silence */
        memset(mix, 0, sizeof(int16_t) * 2 * N);
        (*h)->process(h, &b, &b);
        get_param(h, EQE_PARAM_STATS, st, sizeof(st), &got);
        CHECK(st[24] == -10000 && st[25] == -10000);
        AELI.release_effect(h);
    }

    /* ---- flat EQ, preamp 0, clip guard on: full-scale input comes out bit-identical */
    {
        h = make(44100, mix, mix, N, 0);
        enable(h, &reply);
        c = (eqe_ctx *)h;
        apply(h, mk(1, 0, 1, NULL));
        int16_t prev[2 * (LA - 1)];
        memset(prev, 0, sizeof(prev));
        int ok = 1;
        for (int blk = 0; blk < 6; blk++) {
            for (int i = 0; i < N * 2; i++) ref[i] = mix[i] = (int16_t)((i * 7919 + blk * 31) % 65536 - 32768);
            ref[10] = mix[10] = 32767;
            ref[11] = mix[11] = -32768;
            (*h)->process(h, &b, &b);
            if (blk >= 1) { /* after the EQ-on fade-in */
                if (memcmp(mix, prev, sizeof(prev)) != 0) ok = 0;
                for (int f = LA - 1; f < N; f++)
                    if (mix[2 * f] != ref[2 * (f - (LA - 1))] || mix[2 * f + 1] != ref[2 * (f - (LA - 1)) + 1]) ok = 0;
            }
            memcpy(prev, ref + 2 * (N - (LA - 1)), sizeof(prev));
        }
        printf("flat EQ, preamp 0, clip guard on, full-scale input: bit-identical (delayed %d samples): %s\n", LA - 1,
               ok ? "yes" : "NO");
        CHECK(ok && c->limited == 0);
        AELI.release_effect(h);
    }

    /* ---- listening-position delay: exact shift, validation, click-free changes */
    {
        h = make(44100, mix, mix, N, 0);
        enable(h, &reply);
        c = (eqe_ctx *)h;
        eqe_settings sd = mk(1, 0, 1, NULL);
        sd.delay_us[0] = 1000; /* 44.1 samples -> 44 */
        CHECK(apply(h, sd) == 0);
        /* (0x329: turned on from the bit-exact path, the delay glides there: 44 * DSUB samples) */
        for (int blk = 0; blk < 4 + 44 * DSUB / N; blk++) { memset(mix, 0, N * 4); (*h)->process(h, &b, &b); }
        memset(mix, 0, N * 4);
        mix[2 * 100] = 10000;
        mix[2 * 100 + 1] = 10000;
        (*h)->process(h, &b, &b);
        int ok = mix[2 * (100 + LA - 1 + 44)] == 10000 && mix[2 * (100 + LA - 1) + 1] == 10000;
        int others = 0;
        for (int f = 0; f < N; f++) {
            if (f != 100 + LA - 1 + 44 && mix[2 * f] != 0) others++;
            if (f != 100 + LA - 1 && mix[2 * f + 1] != 0) others++;
        }
        printf("seat delay 1.0 ms on the left: left impulse %d samples after the right, exact values, nothing else: %s\n", 44,
               ok && others == 0 ? "yes" : "NO");
        CHECK(ok && others == 0);
        sd.delay_us[1] = 5001;
        CHECK(apply(h, sd) == -EINVAL);
        sd.delay_us[1] = -1;
        CHECK(apply(h, sd) == -EINVAL);
        /* move the seat back and forth on a steady tone: no clicks */
        double ph = 0;
        int prev = 0, worst_change = 0, worst_steady = 0;
        for (int blk = 0; blk < 40; blk++) {
            int changing = blk >= 8 && blk % 4 == 0;
            if (changing) {
                eqe_settings m = mk(1, 0, 1, NULL);
                m.delay_us[blk % 8 == 0 ? 0 : 1] = 400 * (blk % 5 + 1);
                apply(h, m);
            }
            for (int i = 0; i < N; i++) {
                double v = 0.3 * sin(ph);
                ph += 2.0 * EQE_PI * 700 / 44100;
                mix[2 * i] = mix[2 * i + 1] = (int16_t)floor(v * 32767 + 0.5);
            }
            (*h)->process(h, &b, &b);
            for (int i = 0; i < N; i++) {
                int st = abs(mix[2 * i] - prev);
                prev = mix[2 * i];
                if (blk < 6) continue;
                if (changing) { if (st > worst_change) worst_change = st; }
                else if (st > worst_steady) worst_steady = st;
            }
        }
        printf("seat delay changes on a steady tone: largest step while changing %d, steady %d\n", worst_change, worst_steady);
        CHECK(worst_change <= worst_steady + 12);
        AELI.release_effect(h);

        uint32_t lcg_before = lcg; /* (the tests after these keep their random numbers) */
        /* 0x329: a change glides. A tone while the wait moves the way the page moves it (one 0.1 ms step, and
         * the whole range at once), in pieces that start anywhere: its level (4 ms at a time) hardly moves,
         * the delay arrives on the sample it should, in the time the glide takes, and settles there. */
        static const double tf[] = { 250, 1000, 2000, 4000, 8000 };
        double deepest[2] = { 0, 0 }, up[2] = { 0, 0 };
        int late[2] = { 0, 0 };
        for (int kind = 0; kind < 2; kind++) {
            for (int dirn = 0; dirn < 2; dirn++) {
                for (int k = 0; k < 5; k++) {
                    enum { GN = 48000 * 2 };
                    int16_t *gi = (int16_t *)malloc(GN * 4), *go = (int16_t *)malloc(GN * 4);
                    h = make(48000, gi, go, 2048, 0);
                    enable(h, &reply);
                    c = (eqe_ctx *)h;
                    int hi = kind ? 2600 : 1400, lo = kind ? 0 : 1300;
                    eqe_settings m = mk(1, 0, 1, NULL);
                    m.delay_us[dirn] = lo; /* left, then right */
                    CHECK(apply(h, m) == 0);
                    for (int i = 0; i < GN; i++) gi[2 * i] = gi[2 * i + 1] = (int16_t)lrint(9000 * sin(2 * EQE_PI * tf[k] * i / 48000));
                    int pos = 0, at = -1;
                    while (pos < GN) {
                        int n = 1 + (int)(rnd() * 2047);
                        if (n > GN - pos) n = GN - pos;
                        if (pos > 20000 && at < 0) { m.delay_us[dirn] = hi; CHECK(apply(h, m) == 0); at = pos; }
                        audio_buffer_t ib = { (size_t)n, { gi + 2 * pos } }, ob = { (size_t)n, { go + 2 * pos } };
                        (*h)->process(h, &ib, &ob);
                        pos += n;
                    }
                    int want = (int)floor(hi * 48000 / 1e6 + 0.5), from = (int)floor(lo * 48000 / 1e6 + 0.5), took = (want - from) * DSUB;
                    for (int i = 10000; i + 192 < GN; i += 16) {
                        double s = 0, q = 0;
                        for (int j = 0; j < 192; j++) {
                            double ph2 = 2 * EQE_PI * tf[k] * (i + j) / 48000;
                            s += go[2 * (i + j) + dirn] * sin(ph2);
                            q += go[2 * (i + j) + dirn] * cos(ph2);
                        }
                        double db = 20 * log10(2 * sqrt(s * s + q * q) / 192 / 9000);
                        /* (under DH samples of delay, with fewer points, 8 kHz dips a little more for a moment) */
                        if (db < deepest[kind] && (!kind || i > at + DH * DSUB + 400)) deepest[kind] = db;
                        if (db > up[kind]) up[kind] = db;
                    }
                    /* the other channel is not touched; the one that moved is the input, whole samples late,
                       from the end of the glide on */
                    long bad = 0;
                    for (int i = 10000; i < GN; i++) bad += go[2 * i + 1 - dirn] != gi[2 * (i - (LA - 1)) + 1 - dirn];
                    CHECK(bad == 0);
                    for (int i = at + LA - 1 + took + 1; i < GN; i++) bad += go[2 * i + dirn] != gi[2 * (i - (LA - 1) - want) + dirn];
                    CHECK(bad == 0);
                    late[kind] = took;
                    CHECK(c->dcur[dirn] == want * DSUB && c->dtgt[dirn] == want * DSUB);
                    AELI.release_effect(h);
                    free(gi);
                    free(go);
                }
            }
        }
        printf("seat delay glides: one 0.1 ms step %d samples, deepest %.2f dB, highest %+.2f dB; 0 to 2.6 ms %d samples, deepest %.2f dB, "
               "highest %+.2f dB (tones 250 Hz to 8 kHz, left and right); then whole samples, the other side untouched\n",
               late[0], deepest[0], up[0], late[1], deepest[1], up[1]);
        CHECK(deepest[0] > -0.4 && deepest[1] > -0.4 && up[0] < 0.1 && up[1] < 0.1);

        /* changes in the middle of a glide (a drag), both ways, in odd buffers: never a step larger than the
         * tone's own, and the last one is where it ends */
        {
            enum { GN = 48000 * 3 };
            int16_t *gi = (int16_t *)malloc(GN * 4), *go = (int16_t *)malloc(GN * 4);
            h = make(48000, gi, go, 2048, 0);
            enable(h, &reply);
            c = (eqe_ctx *)h;
            eqe_settings m = mk(1, 0, 1, NULL);
            CHECK(apply(h, m) == 0);
            for (int i = 0; i < GN; i++) gi[2 * i] = gi[2 * i + 1] = (int16_t)lrint(12000 * sin(2 * EQE_PI * 440 * i / 48000.0));
            int pos = 0, n_ch = 0;
            while (pos < GN) {
                int n = 1 + (int)(rnd() * 1500);
                if (n > GN - pos) n = GN - pos;
                if (pos > 4000 && pos < GN - 70000) {
                    /* the sound to the right (left waits), to the left, or as recorded; several before one buffer, too */
                    for (int r = 0, rn = 1 + (int)(rnd() * 3); r < rn; r++) {
                        int v = (int)(rnd() * 53) * 100 - 2600;
                        m.delay_us[0] = v > 0 ? v : 0;
                        m.delay_us[1] = v < 0 ? -v : 0;
                        CHECK(apply(h, m) == 0);
                        n_ch++;
                    }
                } else if (pos >= GN - 70000) {
                    m.delay_us[0] = 0;
                    m.delay_us[1] = 0;
                    CHECK(apply(h, m) == 0);
                }
                audio_buffer_t ib = { (size_t)n, { gi + 2 * pos } }, ob = { (size_t)n, { go + 2 * pos } };
                (*h)->process(h, &ib, &ob);
                pos += n;
            }
            int worst = 0, own = (int)ceil(2 * 12000 * sin(EQE_PI * 440 / 48000.0) * (1 + 1.0 / DSUB)) + 4;
            for (int i = 3000; i < GN; i++)
                for (int ch = 0; ch < 2; ch++) {
                    int st = abs(go[2 * i + ch] - go[2 * (i - 1) + ch]);
                    if (st > worst) worst = st;
                }
            long bad = 0;
            for (int i = GN - 10000; i < GN; i++)
                for (int ch = 0; ch < 2; ch++) bad += go[2 * i + ch] != gi[2 * (i - (LA - 1)) + ch];
            printf("seat delay dragged (%d changes, many in one buffer or in a glide): largest step %d, the tone's own %d; back at no delay bit "
                   "for bit: %s\n", n_ch, worst, own, bad ? "NO" : "yes");
            CHECK(worst <= own && bad == 0);

            /* EQ off with nothing left set, from a seat delay: the fade to the dry sound and the delay gliding
             * away, then the input comes out bit for bit; on again from dry, it starts at no delay and glides */
            double low = 1e9;
            /* (as the app sends it: no preamp with the bands off, the saved one when everything is; and in the second
             * round with the delay left in, as the CarPlay layer does while a microphone is open) */
            for (int round = 0; round < 2; round++)
                for (int part = 0; part < 2; part++) {
                    m = mk(part == 0 ? EQE_ON_REST : 0, part == 0 ? 0 : -1200, 1, NULL);
                    m.delay_us[0] = part == 0 || round == 1 ? 1300 : 0;
                    CHECK(apply(h, m) == 0);
                    for (pos = 0; pos < 48000; pos += 1000) { /* (1000 frames are not whole cycles, 48000 are) */
                        audio_buffer_t ib = { 1000, { gi + 2 * pos } }, ob = { 1000, { go + 2 * pos } };
                        (*h)->process(h, &ib, &ob);
                    }
                    for (int i = 2048; i + 1200 <= 48000; i += 50) {
                        double ss = 0;
                        for (int j = 0; j < 1200; j++) ss += (double)go[2 * (i + j)] * go[2 * (i + j)]; /* 11 cycles */
                        double lv = 10 * log10(ss / 1200 / (12000.0 * 12000.0 / 2));
                        if (lv < low) low = lv;
                    }
                    if (part == 1) {
                        for (int i = 40000; i < 48000; i++)
                            for (int ch = 0; ch < 2; ch++) bad += go[2 * i + ch] != gi[2 * (i - (LA - 1)) + ch];
                        CHECK(!c->processing);
                    } else CHECK(c->processing && c->dcur[0] == 62 * DSUB);
                }
            printf("EQ off and the seat delay to none, and back on (twice): the 440 Hz level never under %.2f dB, dry bit for bit: %s\n",
                   low, bad ? "NO" : "yes");
            CHECK(low > -0.1 && bad == 0);

            /* the EQ switch with a seat set (1 and 2, the bands going off and on through the dry sound): with a
             * flat EQ nothing may change, on either side, the whole way */
            CHECK(low > -0.1);
            m = mk(1, 0, 1, NULL);
            m.delay_us[0] = 1300;
            CHECK(apply(h, m) == 0);
            for (int k = 0; k < 2; k++)
                for (pos = 0; pos < 48000; pos += 1000) {
                    audio_buffer_t ib = { 1000, { gi + 2 * pos } }, ob = { 1000, { go + 2 * pos } };
                    (*h)->process(h, &ib, &ob);
                }
            int off = 0;
            for (int k = 0; k < 6; k++) {
                m.eq_on = k % 2 ? 1 : EQE_ON_REST;
                CHECK(apply(h, m) == 0);
                for (pos = 0; pos < 48000; pos += 1000) {
                    audio_buffer_t ib = { 1000, { gi + 2 * pos } }, ob = { 1000, { go + 2 * pos } };
                    (*h)->process(h, &ib, &ob);
                    for (int i = pos < 200 ? 200 : pos; i < pos + 1000; i++) {
                        int dl = abs(go[2 * i] - gi[2 * (i - (LA - 1) - 62)]), dr = abs(go[2 * i + 1] - gi[2 * (i - (LA - 1)) + 1]);
                        if (dl > off) off = dl;
                        if (dr > off) off = dr;
                    }
                }
                CHECK(c->processing && c->dcur[0] == 62 * DSUB && c->cf == 0 && c->w == 1.0 && CUR(c)->bands_on == (m.eq_on == 1));
            }
            printf("the EQ switch, flat, with a seat delay set: largest difference from the delayed input %d\n", off);
            CHECK(off <= 2);
            AELI.release_effect(h);
            free(gi);
            free(go);
        }

        /* the EQ switch with a seat delay and a bass-heavy curve (0x32A: one crossfade between the two sets of filters),
         * also with settings sent again in the middle of it, or everything off and on again while the delay glides: a
         * 50 Hz tone's second difference, which a step shows up in many times over */
        {
            enum { SN = 48000 * 3, SF = 2048 };
            int16_t *si = (int16_t *)malloc(SN * 4), *so = (int16_t *)malloc(SN * 4);
            int curve[EQE_NB] = { 1200, 1200, 900, 0, 0, 0, 0, 0, 0, 0 };
            int worst = 0, steady = 0, dips = 0;
            for (int kind = 0; kind < 4; kind++)
                for (int us = 1300; us <= 2600; us += 1300)
                    for (int trial = 0; trial < 8; trial++) {
                        eqe_settings on = mk(1, -600, 1, curve);
                        on.delay_us[trial & 1] = us;
                        on.loud_lo_cdb = 300;
                        on.loud_lo_hz = 200;
                        eqe_settings rest = on;
                        rest.eq_on = EQE_ON_REST;
                        rest.preamp_cdb = 0;
                        eqe_settings off = on;
                        off.eq_on = 0;
                        eqe_settings from = kind == 1 ? rest : on, to = kind == 1 ? on : rest;
                        h = make(48000, si, so, SF, 0);
                        c = (eqe_ctx *)h;
                        CHECK(apply(h, from) == 0);
                        enable(h, &reply);
                        for (int i = 0; i < SN; i++) si[2 * i] = si[2 * i + 1] = (int16_t)lrint(8000 * sin(2 * EQE_PI * 50 * i / 48000.0 + trial * 0.39));
                        int at = SF * 40;
                        for (int q = 0; q + SF <= SN; q += SF) {
                            if (q == at) CHECK(apply(h, kind == 3 ? off : to) == 0);
                            if (kind == 2 && q == at + SF) { CHECK(c->w == 1.0 && c->processing); CHECK(apply(h, to) == 0); }
                            if (kind == 3 && q == at + 3 * SF) { CHECK(c->w == 0.0 && c->processing); CHECK(apply(h, to) == 0); }
                            audio_buffer_t ib = { SF, { si + 2 * q } }, ob = { SF, { so + 2 * q } };
                            (*h)->process(h, &ib, &ob);
                        }
                        for (int ch = 0; ch < 2; ch++)
                            for (int i = SF * 30; i < SN - 2 * SF - 2; i++) {
                                int d2 = abs(so[2 * (i + 2) + ch] - 2 * so[2 * (i + 1) + ch] + so[2 * i + ch]);
                                if (i >= at && i < at + 12 * SF) { if (d2 > worst) worst = d2; }
                                else if (d2 > steady) steady = d2;
                            }
                        CHECK(CUR(c)->bands_on == (to.eq_on == 1) && c->w == 1.0 && c->dcur[trial & 1] == (int)floor(us * 0.048 + 0.5) * DSUB);
                        AELI.release_effect(h);
                    }
            /* everything off with another preamp saved (the app sends 0 dB with the bands off): no dip on either side */
            for (int pre = -600; pre >= -1200; pre -= 600)
                for (int us = 0; us <= 1300; us += 1300) {
                    eqe_settings rest = mk(EQE_ON_REST, 0, 1, curve), off = mk(0, pre, 1, curve);
                    rest.delay_us[0] = us;
                    h = make(48000, si, so, SF, 0);
                    CHECK(apply(h, rest) == 0);
                    enable(h, &reply);
                    for (int i = 0; i < SN; i++) si[2 * i] = si[2 * i + 1] = (int16_t)lrint(8000 * sin(2 * EQE_PI * 1000 * i / 48000.0));
                    for (int q = 0; q + SF <= SN; q += SF) {
                        if (q == SF * 40) CHECK(apply(h, off) == 0);
                        if (q == SF * 60) CHECK(apply(h, rest) == 0);
                        audio_buffer_t ib = { SF, { si + 2 * q } }, ob = { SF, { so + 2 * q } };
                        (*h)->process(h, &ib, &ob);
                    }
                    for (int ch = 0; ch < 2; ch++)
                        for (int i = SF * 35; i + 192 < SF * 68; i += 24) {
                            double s = 0;
                            for (int k = 0; k < 192; k++) s += (double)so[2 * (i + k) + ch] * so[2 * (i + k) + ch];
                            dips += 10 * log10(s / 192 / (8000.0 * 8000.0 / 2)) < -0.1;
                        }
                    AELI.release_effect(h);
                }
            printf("the EQ switch with a seat delay and a bass-heavy curve: largest second difference of a 50 Hz tone %d (steady %d); everything off "
                   "with a preamp saved: %d of the 4 ms levels under -0.1 dB\n", worst, steady, dips);
            CHECK(worst <= steady + 4 && dips == 0);

            /* random switching (0, 1, 2) and moves at random moments, a flat EQ: a 200 Hz tone's second difference; then
             * off with whatever delay is left in the settings: the bit-exact path in time, and back on it settles */
            int big = 0;
            for (int seed = 0; seed < 25; seed++) {
                h = make(48000, si, so, SF, 0);
                c = (eqe_ctx *)h;
                eqe_settings m = mk(1, 0, 1, NULL);
                CHECK(apply(h, m) == 0);
                enable(h, &reply);
                double ph2 = 0;
                int l1[2] = { 0, 0 }, l2[2] = { 0, 0 };
                long done = 0;
                for (int k = 0; k < 400; k++) {
                    int times = rnd() < 0.2 ? (int)(rnd() * 5) : rnd() < 0.33;
                    for (int r = 0; r < times; r++) {
                        if (rnd() < 0.55) {
                            int v = (int)(rnd() * 53) * 100 - 2600;
                            m.delay_us[0] = v > 0 ? v : 0;
                            m.delay_us[1] = v < 0 ? -v : 0;
                        } else m.eq_on = (int)(rnd() * 3);
                        CHECK(apply(h, m) == 0);
                    }
                    int n = 1 + (int)(rnd() * 2047);
                    for (int i = 0; i < n; i++) { si[2 * i] = si[2 * i + 1] = (int16_t)lrint(8000 * sin(ph2)); ph2 += 2 * EQE_PI * 200 / 48000; }
                    audio_buffer_t ib = { (size_t)n, { si } }, ob = { (size_t)n, { so } };
                    (*h)->process(h, &ib, &ob);
                    for (int i = 0; i < n; i++, done++)
                        for (int ch = 0; ch < 2; ch++) {
                            int v = so[2 * i + ch], d2 = abs(v - 2 * l1[ch] + l2[ch]);
                            if (done > 3000 && d2 > big) big = d2;
                            l2[ch] = l1[ch];
                            l1[ch] = v;
                        }
                }
                m.eq_on = 0;
                CHECK(apply(h, m) == 0);
                long fr = 0, wrong = 0;
                for (; fr < 240000 && c->processing; fr += 1024) {
                    for (int i = 0; i < 2048; i++) si[i] = (int16_t)(rnd() * 60000 - 30000);
                    audio_buffer_t ib = { 1024, { si } }, ob = { 1024, { so } };
                    (*h)->process(h, &ib, &ob);
                }
                CHECK(!c->processing && c->dcur[0] == 0 && c->dcur[1] == 0);
                for (int i = 0; i < 2 * 4096; i++) si[i] = (int16_t)(rnd() * 65535 - 32768);
                for (int q = 0; q < 4096; q += 1024) {
                    audio_buffer_t ib = { 1024, { si + 2 * q } }, ob = { 1024, { so + 2 * q } };
                    (*h)->process(h, &ib, &ob);
                }
                for (int i = 2 * LA; i < 4096; i++) wrong += so[2 * i] != si[2 * (i - LA + 1)] || so[2 * i + 1] != si[2 * (i - LA + 1) + 1];
                CHECK(wrong == 0);
                m.eq_on = 1 + (seed & 1);
                m.delay_us[0] = 1300;
                m.delay_us[1] = 0;
                CHECK(apply(h, m) == 0);
                for (fr = 0; fr < 60000; fr += 1024) {
                    for (int i = 0; i < 2048; i++) si[i] = (int16_t)(rnd() * 6000 - 3000);
                    audio_buffer_t ib = { 1024, { si } }, ob = { 1024, { so } };
                    (*h)->process(h, &ib, &ob);
                }
                CHECK(c->w == 1.0 && c->cf == 0 && c->dcur[0] == 62 * DSUB && c->dcur[1] == 0 && CUR(c)->bands_on == (m.eq_on == 1));
                AELI.release_effect(h);
            }
            printf("random switching and moves while a 200 Hz tone plays: largest second difference %d (the tone's own 6); off it ends bit-exact, on "
                   "it settles\n", big);
            CHECK(big <= 14);
            free(si);
            free(so);
        }
        lcg = lcg_before;
    }

    /* ---- 0x325: EQ off with the clip guard off and a boost on loud music: the hand-back to the
       bit-exact path must not wrap the look-ahead's over-full-scale samples to the opposite sign */
    {
        int16_t dc[2 * N];
        audio_buffer_t bd = { N, { dc } };
        h = make(44100, dc, dc, N, 0);
        enable(h, &reply);
        c = (eqe_ctx *)h;
        apply(h, mk(1, 600, 0, NULL)); /* +6 dB preamp, clip guard off */
        for (int k = 0; k < 20; k++) {
            for (int i = 0; i < 2 * N; i++) dc[i] = 32767;
            (*h)->process(h, &bd, &bd);
        }
        int was_proc = c->processing;
        apply(h, mk(0, 600, 0, NULL)); /* EQ off */
        int neg = 0, back = 0;
        for (int k = 0; k < 40; k++) {
            for (int i = 0; i < 2 * N; i++) dc[i] = 32767;
            (*h)->process(h, &bd, &bd);
            for (int i = 0; i < 2 * N; i++) neg += dc[i] < 0;
            if (c->processing == 0) back = 1;
        }
        printf("EQ off, clip guard off, +6 dB on near-full-scale input: %d samples wrapped to the other sign (want 0), back to bit-exact: %s\n",
               neg, back ? "yes" : "no");
        CHECK(was_proc == 1 && back && neg == 0);
        AELI.release_effect(h);
    }

    /* ---- EQ off returns to the bit-exact path; changes are click-free */
    {
        h = make(44100, mix, mix, N, 0);
        enable(h, &reply);
        c = (eqe_ctx *)h;
        int bands[EQE_NB] = {300, 300, 0, 0, -300, 0, 0, 200, 400, 600};
        apply(h, mk(1, -300, 1, bands));
        sine_gain_db(h, 44100, 440, 0.3, 0.5, mix, N);
        CHECK(c->processing == 1);
        apply(h, mk(0, -300, 1, bands));
        sine_gain_db(h, 44100, 440, 0.3, 0.3, mix, N);
        CHECK(c->processing == 0);
        for (int i = 0; i < N * 2; i++) ref[i] = mix[i] = (int16_t)((i * 4099) % 50000 - 25000);
        int16_t tail[2 * (LA - 1)];
        (*h)->process(h, &b, &b);
        /* next buffer starts with the last LA-1 frames of the previous input */
        memcpy(tail, ref + 2 * (N - (LA - 1)), sizeof(tail));
        for (int i = 0; i < N * 2; i++) ref[i] = mix[i] = (int16_t)((i * 811) % 60000 - 30000);
        (*h)->process(h, &b, &b);
        int ok = memcmp(mix, tail, sizeof(tail)) == 0;
        for (int f = LA - 1; f < N && ok; f++)
            if (mix[2 * f] != ref[2 * (f - (LA - 1))] || mix[2 * f + 1] != ref[2 * (f - (LA - 1)) + 1]) ok = 0;
        CHECK(ok);
        printf("EQ off: output is bit-identical to the input (delayed %d samples): %s\n", LA - 1, ok ? "yes" : "NO");

        /* click test: a continuous 1 kHz tone at -12 dBFS; slider 1 kHz 0 -> +12 dB at block 10 */
        apply(h, mk(1, 0, 1, NULL));
        int bands2[EQE_NB] = {0, 0, 0, 0, 0, 1200, 0, 0, 0, 0};
        double ph = 0;
        int maxstep_trans = 0, maxstep_after = 0, prev = 0;
        for (int blk = 0; blk < 40; blk++) {
            if (blk == 10) apply(h, mk(1, 0, 1, bands2));
            for (int i = 0; i < N; i++) {
                double v = 0.25 * sin(ph);
                ph += 2.0 * EQE_PI * 1000 / 44100;
                mix[2 * i] = mix[2 * i + 1] = (int16_t)floor(v * 32767 + 0.5);
            }
            (*h)->process(h, &b, &b);
            for (int i = 0; i < N; i++) {
                int step = abs(mix[2 * i] - prev);
                prev = mix[2 * i];
                if (blk >= 10 && blk < 13) { if (step > maxstep_trans) maxstep_trans = step; }
                else if (blk > 20) { if (step > maxstep_after) maxstep_after = step; }
            }
        }
        printf("slider jump 0 -> +12 dB on a steady tone: largest sample step during the change %d, after %d\n",
               maxstep_trans, maxstep_after);
        CHECK(maxstep_trans <= maxstep_after + 8);
        AELI.release_effect(h);
    }

    /* ---- stability: random settings, random changes, noise; 48 kHz too */
    {
        double rates[] = {44100, 48000};
        for (int ri = 0; ri < 2; ri++) {
            h = make(rates[ri], mix, mix, N, 0);
            enable(h, &reply);
            c = (eqe_ctx *)h;
            int finite = 1;
            double worst = 0;
            for (int blk = 0; blk < 400; blk++) {
                if (blk % 7 == 0) {
                    int bands[EQE_NB];
                    for (int i = 0; i < EQE_NB; i++) bands[i] = (int)floor(rnd() * 3001) - 1500;
                    int pre = (int)floor(rnd() * 3001) - 2400;
                    eqe_settings rs = mk(rnd() < 0.85, pre, rnd() < 0.8, bands);
                    rs.delay_us[0] = (int)floor(rnd() * 5001);
                    rs.delay_us[1] = rnd() < 0.5 ? 0 : (int)floor(rnd() * 5001);
                    apply(h, rs);
                    if (centre_error(c) > worst && c->set.eq_on) worst = centre_error(c);
                }
                for (int i = 0; i < N * 2; i++) mix[i] = (int16_t)floor((rnd() * 2.0 - 1.0) * 32767.0 * (blk % 3 == 0 ? 1.0 : 0.05));
                (*h)->process(h, &b, &b);
                for (int j = 0; j < EQE_NB; j++)
                    for (int ch = 0; ch < 2; ch++)
                        if (!isfinite(c->chain[c->cx].band[j].z1[ch]) || !isfinite(c->chain[c->cx].band[j].z2[ch])) finite = 0;
                if (!isfinite(c->g2)) finite = 0;
            }
            printf("stability at %.0f Hz: 400 buffers, random settings (+-15 dB): states finite %s, "
                   "worst centre error %.2f dB\n", rates[ri], finite ? "yes" : "NO", worst);
            CHECK(finite);
            AELI.release_effect(h);
        }
    }

    /* ---- Expert mode (settings layout 3): up to 20 bands of its own, each what it says */
    {
        int16_t *buf = calloc(N * 2, sizeof(int16_t));
        h = make(48000, buf, buf, N, 0);
        c = (eqe_ctx *)h;
        enable(h, &reply);
        eqe_settings x = mk(1, 0, 1, NULL);
        x.mode = 1;
        /* validation */
        int32_t okb[4] = {EQE_X_PEAK, 63000, -700, 333};
        x.nx = 1; memcpy(x.x[0], okb, sizeof(okb));
        CHECK(apply(h, x) == 0);
        struct { int i; int32_t v; } badv[] = {{0, 0}, {0, 5}, {1, 1999}, {1, 2000001}, {2, 1501}, {2, -1501}, {3, 99}, {3, 4001}};
        for (size_t k = 0; k < sizeof(badv) / sizeof(badv[0]); k++) {
            eqe_settings b = x;
            b.x[0][badv[k].i] = badv[k].v;
            CHECK(apply(h, b) == -EINVAL);
        }
        {
            eqe_settings b = x;
            b.x[0][0] = EQE_X_LOW_CUT; b.x[0][3] = 499;
            CHECK(apply(h, b) == -EINVAL);
            b.x[0][3] = 707; b.x[0][2] = 9999;            /* a low cut has no gain: not checked */
            CHECK(apply(h, b) == 0);
            b.nx = 21;
            CHECK(apply(h, b) == -EINVAL);
            b.nx = 1; b.mode = 2;
            CHECK(apply(h, b) == -EINVAL);
            /* slots past nx may hold anything: ignored and cleared */
            b = x; b.x[5][0] = 77; b.x[5][1] = -3;
            CHECK(apply(h, b) == 0 && c->set.x[5][0] == 0 && c->set.x[5][1] == 0);
        }
        /* each type's shape at 48 kHz */
        CHECK(apply(h, x) == 0);
        double e1 = fabs(resp_at(c, 630.0) + 7.0);
        double lo = resp_at(c, 630.0 / pow(2.0, 0.333 / 2)), hi = resp_at(c, 630.0 * pow(2.0, 0.333 / 2));
        printf("Expert peak 630 Hz -7 dB 0.333 octave: %.3f dB at 630 Hz, %.2f / %.2f dB at the band edges (half gain -3.5)\n",
               resp_at(c, 630.0), lo, hi);
        CHECK(e1 < 0.01 && fabs(lo + 3.5) < 0.2 && fabs(hi + 3.5) < 0.2 && fabs(resp_at(c, 63.0)) < 0.05);
        x.x[0][0] = EQE_X_LOW_CUT; x.x[0][1] = 6000; x.x[0][2] = 0; x.x[0][3] = 707;
        CHECK(apply(h, x) == 0);
        printf("Expert low cut 60 Hz Q 0.707: %.2f dB at 60 Hz, %.2f dB at 30 Hz, %.3f dB at 1 kHz, %.1f dB at 0 Hz\n",
               resp_at(c, 60.0), resp_at(c, 30.0), resp_at(c, 1000.0), resp_at(c, 0.0));
        CHECK(fabs(resp_at(c, 60.0) + 3.01) < 0.05 && fabs(resp_at(c, 30.0) + 12.3) < 0.3 && fabs(resp_at(c, 1000.0)) < 0.01 && resp_at(c, 0.0) < -100.0);
        x.x[0][0] = EQE_X_LOW_SHELF; x.x[0][1] = 6000; x.x[0][2] = -500; x.x[0][3] = 0;
        x.nx = 2; x.x[1][0] = EQE_X_HIGH_SHELF; x.x[1][1] = 1000000; x.x[1][2] = 400; x.x[1][3] = 0;
        CHECK(apply(h, x) == 0);
        CHECK(fabs(resp_at(c, 0.0) + 5.0) < 0.01 && fabs(resp_at(c, 60.0) + 2.5) < 0.05 && fabs(resp_at(c, 1000.0)) < 0.2 &&
              fabs(resp_at(c, 10000.0) - 2.0) < 0.05 && fabs(resp_at(c, 24000.0) - 4.0) < 0.05);
        /* Copy Easy EQ: the Easy page's solved filters as Expert bands give the same sound */
        double worstc = 0.0;
        int clamped = 0;
        for (int t = 0; t < 80; t++) {
            int bands[EQE_NB];
            for (int j = 0; j < EQE_NB; j++) bands[j] = (int)((rnd() * 2.0 - 1.0) * (t < 40 ? 600.0 : 1200.0));
            int ends = t % 4;
            CHECK(apply(h, mk_ends(1, 0, 1, bands, ends)) == 0);
            int32_t gq[EQE_NB];
            CHECK(get_param(h, EQE_PARAM_GAINS, gq, sizeof(gq), &got) == 0);
            double easy[EQE_NRESP];
            for (int k = 0; k < EQE_NRESP; k++) easy[k] = resp_at(c, eqe_resp_hz(k));
            eqe_settings e = mk(1, 0, 1, NULL);
            e.mode = 1; e.nx = EQE_NB;
            int cl = 0;
            for (int j = 0; j < EQE_NB; j++) {
                int lowsh = j == 0 && (ends & EQE_ENDS_LOW), highsh = j == EQE_NB - 1 && (ends & EQE_ENDS_HIGH);
                e.x[j][0] = lowsh ? EQE_X_LOW_SHELF : highsh ? EQE_X_HIGH_SHELF : EQE_X_PEAK;
                e.x[j][1] = lowsh ? 5000 : highsh ? 1130000 : (int32_t)lrint(kCenters[j] * 100.0);
                int g = gq[j];
                if (g > EQE_BAND_LIMIT) { g = EQE_BAND_LIMIT; cl = 1; }
                if (g < -EQE_BAND_LIMIT) { g = -EQE_BAND_LIMIT; cl = 1; }
                e.x[j][2] = g;
                e.x[j][3] = (lowsh || highsh) ? 0 : 1000;
            }
            CHECK(apply(h, e) == 0);
            if (cl) { clamped++; continue; }
            for (int k = 0; k < EQE_NRESP; k++) {
                double d = fabs(resp_at(c, eqe_resp_hz(k)) - easy[k]);
                if (d > worstc) worstc = d;
            }
        }
        printf("Copy Easy EQ: 80 random settings (all four end-band types): worst difference %.4f dB (%d set aside: a solved "
               "gain past +-15 dB)\n", worstc, clamped);
        CHECK(worstc < 0.01);
        /* the largest boost of Expert settings: never below a fine sweep */
        double under = 0.0;
        for (int t = 0; t < 60; t++) {
            eqe_settings r = mk(1, 0, 1, NULL);
            r.mode = 1; r.nx = 1 + (int)(rnd() * 19.99);
            for (int j = 0; j < r.nx; j++) {
                r.x[j][0] = 1 + (int)(rnd() * 3.99);
                r.x[j][1] = (int32_t)(2000.0 * pow(1000.0, rnd()));
                r.x[j][2] = (int32_t)((rnd() * 2.0 - 1.0) * 1500.0);
                r.x[j][3] = r.x[j][0] == EQE_X_PEAK ? 100 + (int)(rnd() * 3900) : r.x[j][0] == EQE_X_LOW_CUT ? 500 + (int)(rnd() * 1500) : 0;
            }
            int32_t pk[3];
            CHECK(set_param_raw(h, EQE_PARAM_PEAK, &r, sizeof(r)) == 0);
            CHECK(get_param(h, EQE_PARAM_PEAK, pk, sizeof(pk), &got) == 0);
            CHECK(apply(h, r) == 0);
            double m = resp_at(c, 0.0);
            for (double f = 0.5; f < 24000.0; f *= 1.001) { double d = resp_at(c, f); if (d > m) m = d; }
            if (m - pk[0] / 100.0 > under) under = m - pk[0] / 100.0;
        }
        printf("Expert largest boost, 60 random settings: at most %.3f dB under a fine sweep\n", under);
        CHECK(under <= 0.005);
        /* 0.7.6 (0x324): the same settings also play at CarPlay's 44.1 kHz, where a band at or above
           0.45 of the rate (19,845 Hz) is left out: a 19 kHz boost next to a 20 kHz cut boosts far
           more there, and the answer is the larger of the rates */
        {
            eqe_settings r = mk(1, 0, 1, NULL);
            r.mode = 1; r.nx = 2;
            r.x[0][0] = EQE_X_PEAK; r.x[0][1] = 1900000; r.x[0][2] = 1200; r.x[0][3] = 500;
            r.x[1][0] = EQE_X_PEAK; r.x[1][1] = 2000000; r.x[1][2] = -1500; r.x[1][3] = 500;
            int32_t pk[3];
            CHECK(set_param_raw(h, EQE_PARAM_PEAK, &r, sizeof(r)) == 0);
            CHECK(get_param(h, EQE_PARAM_PEAK, pk, sizeof(pk), &got) == 0);
            coefs_t k48[EQE_NBAND], k44[EQE_NBAND];
            for (int j = 0; j < EQE_NBAND; j++) {
                k48[j] = j < 2 ? xband_coefs(r.x[j], 48000.0) : kIdentity;
                k44[j] = j < 2 ? xband_coefs(r.x[j], 44100.0) : kIdentity;
            }
            double at48, at44;
            double p48 = peak_gain(k48, 48000.0, &at48), p44 = peak_gain(k44, 44100.0, &at44);
            printf("largest boost, a 19 kHz +12 dB peak next to a 20 kHz -15 dB cut: %+.2f dB at 48 kHz, %+.2f dB at 44.1 kHz; "
                   "asked of the %.0f Hz filter: %+.2f dB at %d Hz, at %d Hz\n", p48, p44, c->rate, pk[0] / 100.0, pk[1], pk[2]);
            CHECK(pk[2] == 44100 && fabs(pk[0] / 100.0 - p44) < 0.02 && p44 > p48 + 3.0);
        }
        /* Easy -> Expert -> Easy while music plays: the ramps stay finite, and every band of the
         * other mode goes quiet */
        {
            int bands[EQE_NB] = {600, 300, 0, -300, 0, 200, 0, -200, 400, 600};
            CHECK(apply(h, mk_ends(1, -600, 1, bands, 3)) == 0);
            double g1 = sine_gain_db(h, 48000, 1000.0, 0.25, 0.3, buf, N);
            eqe_settings r = mk(1, -600, 1, NULL);
            r.mode = 1; r.nx = 20;
            for (int j = 0; j < 20; j++) { r.x[j][0] = EQE_X_PEAK; r.x[j][1] = (int32_t)(2500.0 * pow(1.4, j)); r.x[j][2] = (j & 1) ? 300 : -300; r.x[j][3] = 500; }
            r.x[19][0] = EQE_X_LOW_CUT; r.x[19][1] = 3000; r.x[19][3] = 707;
            CHECK(apply(h, r) == 0);
            double g2 = sine_gain_db(h, 48000, 1000.0, 0.25, 0.3, buf, N);
            int act = 0, finite = 1;
            for (int j = 0; j < EQE_NBAND; j++) {
                if (c->chain[c->cx].band[j].active) act++;
                for (int ch = 0; ch < 2; ch++) if (!isfinite(c->chain[c->cx].band[j].z1[ch]) || !isfinite(c->chain[c->cx].band[j].z2[ch])) finite = 0;
            }
            CHECK(apply(h, mk_ends(1, -600, 1, bands, 3)) == 0);
            double g3 = sine_gain_db(h, 48000, 1000.0, 0.25, 0.3, buf, N);
            int left = 0;
            for (int j = EQE_NB; j < EQE_NBAND; j++) if (!is_identity(&c->chain[c->cx].band[j].tgt)) left++;
            printf("Easy -> Expert (20 bands) -> Easy at 1 kHz: %.2f, %.2f, %.2f dB; %d filters active in Expert, %d Expert-only "
                   "filters left in Easy\n", g1, g2, g3, act, left);
            CHECK(finite && act == 20 && left == 0 && fabs(g1 - g3) < 0.05 && isfinite(g2));
        }
        AELI.release_effect(h);
        free(buf);
    }

    /* ---- the largest boost (EQE_PARAM_PEAK): from the solved filters, 0 Hz to half the rate, for
     * settings the filter is asked about and does not apply (Auto preamp and the presets) */
    {
        int16_t *buf = calloc(N * 2, sizeof(int16_t));
        h = make(48000, buf, buf, N, 0);
        c = (eqe_ctx *)h;
        int32_t pk[3] = {0};
        CHECK(get_param(h, EQE_PARAM_PEAK, pk, sizeof(pk), &got) != 0); /* nothing asked yet */
        CHECK(apply(h, mk(1, 0, 1, NULL)) == 0);
        /* the worst case found on the PC: 31 Hz shelf +12 next to 63 Hz -12 and 125 Hz +12 */
        int worst[EQE_NB] = {1200, -1200, 1200, 0, 0, 0, 0, 0, 0, 0};
        eqe_settings q = mk_ends(1, 0, 1, worst, EQE_ENDS_LOW);
        CHECK(set_param_raw(h, EQE_PARAM_PEAK, &q, sizeof(q)) == 0);
        CHECK(get_param(h, EQE_PARAM_PEAK, pk, sizeof(pk), &got) == 0 && got == sizeof(pk));
        /* nothing was applied: the flat settings still play */
        int flat = 1;
        for (int j = 0; j < EQE_NB; j++) if (c->set.band_cdb[j] != 0 || !is_identity(&c->chain[c->cx].band[j].tgt)) flat = 0;
        CHECK(flat && c->set.ends == 0);
        /* the same settings applied: the answer matches a fine sweep of what then plays, and the
         * graph's 96 points (20 Hz .. 20 kHz) see more than 3 dB less */
        CHECK(apply(h, q) == 0);
        double tmax = resp_at(c, 0.0), tat = 0.0;
        for (double f = 0.5; f < 24000.0; f *= 1.001) { double d = resp_at(c, f); if (d > tmax) { tmax = d; tat = f; } }
        double gmax = -1e9;
        for (int k = 0; k < EQE_NRESP; k++) { double d = resp_at(c, eqe_resp_hz(k)); if (d > gmax) gmax = d; }
        printf("largest boost: 31 Hz shelf +12, 63 Hz -12, 125 Hz +12 at 48 kHz: %+.2f dB at %d Hz (fine sweep %+.2f dB at "
               "%.1f Hz; the graph's points %+.2f dB)\n", pk[0] / 100.0, pk[1], tmax, tat, gmax);
        CHECK(pk[0] / 100.0 >= tmax - 0.005 && pk[0] / 100.0 <= tmax + 0.02 && pk[1] == 0 && pk[2] == 48000);
        CHECK(pk[0] / 100.0 > gmax + 3.0 && pk[0] > 2100 && pk[0] < 2400);
        /* random settings, all four end-band types, asked of a filter at either rate: never below a
           fine sweep, and (0.7.6) the answer is the larger of 44.1 and 48 kHz */
        double rates2[] = {44100, 48000};
        double under = 0.0, over = 0.0;
        int other_rate = 0;
        for (int ri = 0; ri < 2; ri++) {
            AELI.release_effect(h);
            h = make(rates2[ri], buf, buf, N, 0);
            c = (eqe_ctx *)h;
            effect_handle_t hb = make(rates2[1 - ri], buf, buf, N, 0);
            eqe_ctx *cb = (eqe_ctx *)hb;
            for (int t = 0; t < 60; t++) {
                int bands[EQE_NB];
                for (int j = 0; j < EQE_NB; j++) bands[j] = (int)((rnd() * 2.0 - 1.0) * 1200.0);
                eqe_settings r = mk_ends(1, 0, 1, bands, t % 4);
                CHECK(set_param_raw(h, EQE_PARAM_PEAK, &r, sizeof(r)) == 0);
                CHECK(get_param(h, EQE_PARAM_PEAK, pk, sizeof(pk), &got) == 0);
                apply(h, r);
                apply(hb, r);
                double m = -1e9;
                for (int w = 0; w < 2; w++) {
                    eqe_ctx *cc = w == 0 ? c : cb;
                    double nyq = 0.5 * cc->rate;
                    double d = resp_at(cc, 0.0); if (d > m) m = d;
                    for (double f = 0.5; f < nyq; f *= 1.001) { d = resp_at(cc, f); if (d > m) m = d; }
                    d = resp_at(cc, nyq); if (d > m) m = d;
                }
                if (pk[2] != (int32_t)rates2[ri]) other_rate++;
                double e = pk[0] / 100.0 - m;
                if (-e > under) under = -e;
                if (e > over) over = e;
            }
            AELI.release_effect(hb);
        }
        printf("largest boost, 120 random settings: at most %.3f dB under and %.3f dB over a fine sweep at both rates "
               "(%d answers from the other rate)\n", under, over, other_rate);
        CHECK(under <= 0.005 && over <= 0.02);
        /* settings that are not valid: refused, and no answer left over */
        eqe_settings bad = mk(1, 0, 1, NULL);
        bad.band_cdb[3] = 5000;
        CHECK(set_param_raw(h, EQE_PARAM_PEAK, &bad, sizeof(bad)) != 0);
        CHECK(get_param(h, EQE_PARAM_PEAK, pk, sizeof(pk), &got) != 0);
        AELI.release_effect(h);
        free(buf);
    }

    /* ---- accumulate mode and unsupported formats */
    {
        int16_t *in = calloc(N * 2, sizeof(int16_t)), *out = calloc(N * 2, sizeof(int16_t));
        h = make(44100, in, out, N, 1);
        enable(h, &reply);
        for (int i = 0; i < N * 2; i++) { in[i] = 1000; out[i] = 50; }
        audio_buffer_t bi = { N, { in } }, bo = { N, { out } };
        (*h)->process(h, &bi, &bo);
        CHECK(out[0] == 50 && out[2 * (N - 1)] == 1050);
        AELI.release_effect(h);
        free(in);
        free(out);
    }

    /* ---- layouts other than 16-bit stereo: refused at SET_CONFIG, handed on unchanged and sized
     * by the layout given (each buffer exactly the size Android would pass, so AddressSanitizer
     * catches any read or write past it) */
    {
        const uint32_t MONO = 0x1;
        struct { uint32_t inch, infmt, outch, outfmt; int acc; size_t inb, outb; const char *what; } cases[] = {
            {MONO, AUDIO_FORMAT_PCM_16_BIT, MONO, AUDIO_FORMAT_PCM_16_BIT, 0, 2, 2, "mono 16-bit"},
            {MONO, AUDIO_FORMAT_PCM_16_BIT, MONO, AUDIO_FORMAT_PCM_16_BIT, 1, 2, 2, "mono 16-bit, accumulate"},
            {AUDIO_CHANNEL_OUT_STEREO, AUDIO_FORMAT_PCM_32_BIT, AUDIO_CHANNEL_OUT_STEREO, AUDIO_FORMAT_PCM_32_BIT, 0, 8, 8, "stereo 32-bit"},
            {MONO, AUDIO_FORMAT_PCM_8_BIT, MONO, AUDIO_FORMAT_PCM_8_BIT, 0, 1, 1, "mono 8-bit"},
            {AUDIO_CHANNEL_OUT_STEREO, AUDIO_FORMAT_PCM_16_BIT, MONO, AUDIO_FORMAT_PCM_16_BIT, 0, 4, 2, "stereo in, mono out"},
            {0xF, AUDIO_FORMAT_PCM_16_BIT, 0xF, AUDIO_FORMAT_PCM_16_BIT, 0, 8, 8, "4 channels 16-bit"},
        };
        for (size_t ci = 0; ci < sizeof(cases) / sizeof(cases[0]); ci++) {
            uint8_t *in = malloc(N * cases[ci].inb), *out = malloc(N * cases[ci].outb);
            for (size_t i = 0; i < N * cases[ci].inb; i++) in[i] = (uint8_t)(i * 7 + 1);
            for (size_t i = 0; i < N * cases[ci].outb; i++) out[i] = (uint8_t)(i * 3 + 5);
            uint8_t *before = malloc(N * cases[ci].outb);
            memcpy(before, out, N * cases[ci].outb);
            h = make(44100, NULL, NULL, N, cases[ci].acc);
            eqe_ctx *cc = (eqe_ctx *)h;
            effect_config_t cfg = cc->config;
            cfg.inputCfg.channels = cases[ci].inch;
            cfg.inputCfg.format = cases[ci].infmt;
            cfg.outputCfg.channels = cases[ci].outch;
            cfg.outputCfg.format = cases[ci].outfmt;
            reply = 99;
            cmd_int(h, EFFECT_CMD_SET_CONFIG, sizeof(cfg), &cfg, &reply);
            CHECK(reply == -EINVAL && !cc->cfg_ok);
            enable(h, &reply);
            audio_buffer_t bi = { N, { in } }, bo = { N, { out } };
            (*h)->process(h, &bi, &bo);
            int ok;
            if (cases[ci].inch != cases[ci].outch) {
                ok = memcmp(out, before, N * cases[ci].outb) == 0;      /* layouts differ: untouched */
            } else if (cases[ci].acc) {
                ok = 1;
                for (int i = 0; i < N; i++) {
                    int16_t a, b, o;
                    memcpy(&a, in + 2 * i, 2); memcpy(&b, before + 2 * i, 2); memcpy(&o, out + 2 * i, 2);
                    int32_t v = a + b;
                    if (o != (int16_t)(v > 32767 ? 32767 : v < -32768 ? -32768 : v)) ok = 0;
                }
            } else {
                ok = memcmp(out, in, N * cases[ci].inb) == 0;           /* handed on, every byte */
            }
            CHECK(ok && cc->unsupported == 1);
            if (!ok) fprintf(stderr, "  layout case: %s\n", cases[ci].what);
            /* a 16-bit stereo config afterwards is taken again and processed */
            int16_t *s_in = calloc(N * 2, sizeof(int16_t)), *s_out = calloc(N * 2, sizeof(int16_t));
            cfg = cc->config;
            cfg.inputCfg.channels = cfg.outputCfg.channels = AUDIO_CHANNEL_OUT_STEREO;
            cfg.inputCfg.format = cfg.outputCfg.format = AUDIO_FORMAT_PCM_16_BIT;
            reply = 99;
            cmd_int(h, EFFECT_CMD_SET_CONFIG, sizeof(cfg), &cfg, &reply);
            audio_buffer_t si = { N, { s_in } }, so = { N, { s_out } };
            (*h)->process(h, &si, &so);
            CHECK(reply == 0 && cc->cfg_ok && cc->unsupported == 1);
            free(s_in); free(s_out);
            AELI.release_effect(h);
            free(in); free(out); free(before);
        }
        printf("layouts other than 16-bit stereo: refused and handed on unchanged, sized by their layout (%d cases)\n",
               (int)(sizeof(cases) / sizeof(cases[0])));
    }

    /* ---- end bands as shelves (0.6.6) and the one-octave bells */
    {
        double rates[] = {44100, 48000};
        for (int ri = 0; ri < 2; ri++) {
            double fs = rates[ri];
            h = make(fs, mix, mix, N, 0);
            c = (eqe_ctx *)h;
            double ws = 0, wr = 0;
            for (int ends = 0; ends < 4; ends++) {
                for (int k = 0; k < EQE_NB; k++) {
                    int bands[EQE_NB] = {0};
                    bands[k] = 1200;
                    CHECK(apply(h, mk_ends(1, 0, 1, bands, ends)) == 0);
                    if (centre_error(c) > ws) ws = centre_error(c);
                    bands[k] = -1200;
                    apply(h, mk_ends(1, 0, 1, bands, ends));
                    if (centre_error(c) > ws) ws = centre_error(c);
                }
                for (int t = 0; t < 100; t++) {
                    int bands[EQE_NB];
                    for (int i = 0; i < EQE_NB; i++) bands[i] = (int)floor((rnd() * 24.0 - 12.0) * 2.0 + 0.5) * 50;
                    apply(h, mk_ends(1, 0, 1, bands, ends));
                    if (centre_error(c) > wr) wr = centre_error(c);
                }
            }
            printf("%.0f Hz, all four end-band combinations: worst centre error single band %.3f dB, random (400) %.3f dB\n", fs,
                   ws, wr);
            CHECK(ws < 0.1 && wr < 0.25);
            /* all ten at +4: peaks fall away past the ends; shelves hold the level */
            int all4[EQE_NB];
            for (int i = 0; i < EQE_NB; i++) all4[i] = 400;
            apply(h, mk_ends(1, 0, 1, all4, 0));
            double p15 = resp_at(c, 15), p20 = resp_at(c, 20), p11 = resp_at(c, 11300), p12 = resp_at(c, 12500);
            double p18 = resp_at(c, 18000), p20k = resp_at(c, 20000);
            apply(h, mk_ends(1, 0, 1, all4, EQE_ENDS_LOW | EQE_ENDS_HIGH));
            double s15 = resp_at(c, 15), s20 = resp_at(c, 20), s11 = resp_at(c, 11300), s12 = resp_at(c, 12500);
            double s18 = resp_at(c, 18000), s20k = resp_at(c, 20000);
            printf("%.0f Hz, all ten +4 dB, peaks: 15 Hz %.1f, 20 Hz %.1f, 11.3k %.1f, 12.5k %.1f, 18k %.1f, 20k %.1f\n", fs, p15,
                   p20, p11, p12, p18, p20k);
            printf("%.0f Hz, all ten +4 dB, shelves: 15 Hz %.1f, 20 Hz %.1f, 11.3k %.1f, 12.5k %.1f, 18k %.1f, 20k %.1f\n", fs, s15,
                   s20, s11, s12, s18, s20k);
            CHECK(p15 < 1.5 && p20 < 2.5);           /* the bell falls away below 31 Hz */
            CHECK(p11 > 3.2 && p12 > 3.2);           /* one-octave bells: no dip between 8 and 16 kHz */
            CHECK(fabs(s15 - 4) < 0.6 && fabs(s20 - 4) < 0.6 && fabs(s18 - 4) < 0.6 && fabs(s20k - 4) < 0.8);
            CHECK(s11 > 3.2 && s12 > 3.2);
            /* one end band alone, +6 dB: the shelf's overshoot past the end stays small */
            int lo6[EQE_NB] = {600, 0, 0, 0, 0, 0, 0, 0, 0, 0}, hi6[EQE_NB] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 600};
            apply(h, mk_ends(1, 0, 1, lo6, EQE_ENDS_LOW));
            double lmax = 0, lmin = 99;
            for (double f = 15; f <= 25; f += 1) { double v = resp_at(c, f); if (v > lmax) lmax = v; if (v < lmin) lmin = v; }
            apply(h, mk_ends(1, 0, 1, hi6, EQE_ENDS_HIGH));
            double hmax = 0, hmin = 99;
            for (double f = 16000; f <= 0.45 * fs; f += 250) { double v = resp_at(c, f); if (v > hmax) hmax = v; if (v < hmin) hmin = v; }
            printf("%.0f Hz, one end band at +6 dB as a shelf: 15-25 Hz %.1f..%.1f dB, 16 kHz up %.1f..%.1f dB\n", fs, lmin, lmax,
                   hmin, hmax);
            CHECK(lmin > 5.0 && lmax < 7.6 && hmin > 5.0 && hmax < 7.6);
            AELI.release_effect(h);
        }
        /* switching an end band between peak and shelf while a tone plays: no click */
        h = make(48000, mix, mix, N, 0);
        enable(h, &reply);
        int bands[EQE_NB] = {900, 300, 0, 0, 0, 0, 0, 200, 500, 900};
        apply(h, mk_ends(1, -900, 1, bands, 0));
        double ph = 0;
        int prev = 0, worst_change = 0, worst_steady = 0, finite = 1;
        for (int blk = 0; blk < 40; blk++) {
            int changing = blk >= 8 && blk % 4 == 0;
            if (changing) apply(h, mk_ends(1, -900, 1, bands, (blk / 4) & 3));
            for (int i = 0; i < N; i++) {
                double v = 0.2 * sin(ph) + 0.1 * sin(ph * 0.031);
                ph += 2.0 * EQE_PI * 700 / 48000;
                mix[2 * i] = mix[2 * i + 1] = (int16_t)floor(v * 32767 + 0.5);
            }
            (*h)->process(h, &b, &b);
            c = (eqe_ctx *)h;
            for (int j = 0; j < EQE_NB; j++)
                if (!isfinite(c->chain[c->cx].band[j].z1[0]) || !isfinite(c->chain[c->cx].band[j].z2[0])) finite = 0;
            for (int i = 0; i < N; i++) {
                int st = abs(mix[2 * i] - prev);
                prev = mix[2 * i];
                if (blk < 6) continue;
                if (changing) { if (st > worst_change) worst_change = st; }
                else if (st > worst_steady) worst_steady = st;
            }
        }
        printf("end bands switched between peak and shelf on a tone: largest step while changing %d, steady %d, finite %s\n",
               worst_change, worst_steady, finite ? "yes" : "NO");
        CHECK(finite && worst_change <= worst_steady + 12);
        AELI.release_effect(h);
    }

    /* ---- the guard's sliding minimum equals a scan of its window (0x32B: the look-ahead plus the 20 ms hold) */
    for (int ri = 0; ri < 2; ri++) {
        double rate = ri ? 48000 : 44100;
        h = make(rate, mix, mix, N, 0);
        c = (eqe_ctx *)h;
        int gw = c->gw;
        static double win[GQ_N];
        for (int i = 0; i < gw; i++) win[i] = 1.0;
        int same = 1;
        for (int t = 0; t < 200000; t++) {
            double req = rnd() < 0.7 ? 1.0 : 0.3 + 0.7 * rnd();
            if (t % 5000 < 300) req = 0.5 + 0.0001 * (t % 300); /* rising runs */
            if (t % 7000 > 1200 && t % 7000 < 2500) req = 1.0;  /* gaps longer than the window */
            win[t % gw] = req;
            double scan = 1.0;
            for (int i = 0; i < gw; i++) if (win[i] < scan) scan = win[i];
            if (guard_min_push(c, req) != scan) same = 0;
        }
        printf("guard minimum over %d samples at %.0f Hz (look-ahead %d + hold %d): queue matches a full scan for 200000 samples: %s\n",
               gw, rate, LA, gw - LA, same ? "yes" : "NO");
        CHECK(same && gw == LA + (int)floor(0.020 * rate + 0.5));
        AELI.release_effect(h);
    }

    /* ---- the clip guard holds 20 ms after a peak, then recovers with a 300 ms time constant (0x32B) */
    for (int ri = 0; ri < 2; ri++) {
        double rate = ri ? 48000 : 44100;
        h = make(rate, mix, mix, N, 0);
        enable(h, &reply);
        apply(h, mk(1, 600, 1, NULL)); /* +6 dB preamp, flat bands */
        c = (eqe_ctx *)h;
        enum { SB = 32 };
        static int16_t gb[2 * SB];
        audio_buffer_t ib = { SB, { gb } };
        int loud = (int)(0.4 * rate), quiet = (int)(1.6 * rate);
        double ph = 0.0, gmin = 1.0, g_at_hold = 0.0, g_at_rel = 0.0, g_end = 0.0, over_hold = 0.0;
        /* the gain is in the input's time: the last loud sample's request leaves the window gw samples later, then the
           look-ahead's average comes up over LA samples before the release starts */
        int at_hold = loud + (int)(0.019 * rate), at_rel = loud + c->gw + LA + (int)(GUARD_REL_S * rate);
        uint32_t clipped0 = c->clipped;
        for (int n = 0; n < loud + quiet; n += SB) {
            for (int i = 0; i < SB; i++) {
                double a = (n + i < loud ? 0.9 : 0.25) * 32767.0 * sin(ph);
                ph += 2.0 * EQE_PI / 48.0; /* 48 samples a cycle: every peak the same at both rates */
                gb[2 * i] = gb[2 * i + 1] = (int16_t)floor(a + 0.5);
            }
            (*h)->process(h, &ib, &ib);
            int end = n + SB;
            if (end > (int)(0.05 * rate) && end <= loud && c->g2 < gmin) gmin = c->g2;
            if (end > loud && end <= at_hold && c->g2 - gmin > over_hold) over_hold = c->g2 - gmin;
            if (end >= at_hold && g_at_hold == 0.0) g_at_hold = c->g2;
            if (end >= at_rel && g_at_rel == 0.0) g_at_rel = c->g2;
            g_end = c->g2;
        }
        /* +6 dB on a 0.9 sine (rate / 48: 919 Hz or 1 kHz) asks for 1 / (0.9 * 1.995) = 0.557 */
        double want_rel = 1.0 - (1.0 - gmin) * exp(-1.0);
        printf("clip guard at %.0f Hz: gain %.4f while limiting (want about 0.557), %.4f 19 ms after the last loud sample "
               "(moved up %.6f within the hold), %.4f one time constant later (want %.4f), %.6f at the end; clipped %u\n",
               rate, gmin, g_at_hold, over_hold, g_at_rel, want_rel, g_end, c->clipped - clipped0);
        CHECK(fabs(gmin - 1.0 / (0.9 * pow(10.0, 0.3))) < 0.01);
        CHECK(over_hold < 1e-9 && fabs(g_at_hold - gmin) < 1e-9);
        CHECK(fabs(g_at_rel - want_rel) < 0.01);
        CHECK(g_end > 0.98 && c->clipped == clipped0);
        AELI.release_effect(h);
    }

    /* ---- live view and buffer level (0.6.6) */
    {
        double rates[] = {44100, 48000};
        for (int ri = 0; ri < 2; ri++) {
            double fs = rates[ri];
            h = make(fs, mix, mix, N, 0);
            c = (eqe_ctx *)h;
            enable(h, &reply);
            apply(h, mk(1, 0, 1, NULL));
            int32_t sv[4 + EQE_NSPEC], lv[6];
            /* nothing is allocated before the first read */
            double ph = 0;
            for (int blk = 0; blk < 3; blk++) {
                for (int f = 0; f < N; f++, ph += 2 * EQE_PI * 1000.0 / fs) mix[2 * f] = mix[2 * f + 1] = (int16_t)lrint(0.1 * 32768.0 * sin(ph));
                (*h)->process(h, &b, &b);
            }
            CHECK(c->spec == NULL);
            CHECK(get_param(h, EQE_PARAM_SPECTRUM, sv, sizeof(sv), &got) == 0 && got == sizeof(sv));
            CHECK(c->spec != NULL && sv[0] == 0 && sv[1] == -1 && sv[2] == EQE_NSPEC && sv[3] == (int)fs && sv[4] == EQE_RESP_NONE);
            for (int blk = 0; blk < 8; blk++) {
                for (int f = 0; f < N; f++, ph += 2 * EQE_PI * 1000.0 / fs) mix[2 * f] = mix[2 * f + 1] = (int16_t)lrint(0.1 * 32768.0 * sin(ph));
                (*h)->process(h, &b, &b);
            }
            get_param(h, EQE_PARAM_SPECTRUM, sv, sizeof(sv), &got);
            int b1k = -1;
            for (int k = 0; k < EQE_NSPEC; k++) {
                double f = eqe_spec_hz(k), half = sqrt(pow(1000.0, 1.0 / (EQE_NSPEC - 1)));
                if (1000.0 >= f / half && 1000.0 < f * half) b1k = k;
            }
            int b100 = 0, b10k = 0;
            for (int k = 0; k < EQE_NSPEC; k++) {
                if (fabs(eqe_spec_hz(k) - 100) < fabs(eqe_spec_hz(b100) - 100)) b100 = k;
                if (fabs(eqe_spec_hz(k) - 10000) < fabs(eqe_spec_hz(b10k) - 10000)) b10k = k;
            }
            printf("%.0f Hz live view, 1 kHz sine at -20 dBFS peak: %u analyses, band at %.0f Hz %.2f dB (expect -23.01), "
                   "100 Hz %.1f dB, 10 kHz %.1f dB, 20 kHz band %s\n",
                   fs, (unsigned)sv[0], eqe_spec_hz(b1k), sv[4 + b1k] / 100.0, sv[4 + b100] / 100.0, sv[4 + b10k] / 100.0,
                   sv[4 + EQE_NSPEC - 1] == EQE_RESP_NONE ? "none" : "has a level");
            CHECK(sv[0] >= 5 && sv[1] >= 0 && sv[1] < 1000);
            CHECK(b1k >= 0 && abs(sv[4 + b1k] + 2301) <= 40);
            CHECK(sv[4 + b100] < -7000 && sv[4 + b10k] < -7000);
            /* white noise at -20 dBFS RMS: the band powers add up to the total */
            double tot = 0;
            for (int blk = 0; blk < 6; blk++) {
                for (int i = 0; i < N * 2; i += 2) {
                    double v = (rnd() + rnd() + rnd() - 1.5) * 2.0 * 0.1;
                    mix[i] = mix[i + 1] = (int16_t)lrint(v * 32768.0);
                }
                (*h)->process(h, &b, &b);
            }
            get_param(h, EQE_PARAM_SPECTRUM, sv, sizeof(sv), &got);
            for (int k = 0; k < EQE_NSPEC; k++) if (sv[4 + k] != EQE_RESP_NONE) tot += pow(10.0, sv[4 + k] / 1000.0);
            CHECK(get_param(h, EQE_PARAM_LEVEL, lv, sizeof(lv), &got) == 0 && got == sizeof(lv));
            printf("%.0f Hz live view, white noise: bands add up to %.2f dB, the buffer's average level %.2f dB, peak %d, "
                   "%d frames\n", fs, 10 * log10(tot), lv[3] / 100.0, lv[2], lv[4]);
            CHECK(fabs(10 * log10(tot) - lv[3] / 100.0) < 1.0);
            CHECK(lv[0] > 0 && lv[1] >= 0 && lv[2] > 0 && lv[4] == N && lv[5] == (int)fs);
            /* 0x327: an analysis every SPEC_HOP frames, the newest SPEC_HIST read at once, each with where
               its windows' centre is (lead, from the first sample of the buffer it was made in); the 1 kHz
               and 10 kHz bands from the short window, 100 Hz from the long one. A click after silence: the
               treble shows it only in analyses whose short window reaches it, highest in the one centred
               nearest it (at most half a hop away); the bass only in those whose long window reaches it. */
            {
                int32_t sa[SPECTRA_INTS];
                const int R = 3 + EQE_NSPEC;
                CHECK(c->spec->shrt[b1k] && c->spec->shrt[b10k] && !c->spec->shrt[b100]);
                long done = 0, click = -1, nearest = 1L << 30;
                int ok_n = 1, ok_rec = 1, ok_s = 1, ok_l = 1, best_d = 1 << 30, best_lvl = -(1 << 30), nrec = 0;
                for (int blk = 0; blk < 8; blk++) {
                    for (int i = 0; i < N * 2; i++) mix[i] = 0;
                    if (blk == 4) {
                        mix[2 * 700] = mix[2 * 700 + 1] = 16384;
                        click = done + 700;
                    }
                    uint32_t s0 = c->spec->seq;
                    (*h)->process(h, &b, &b);
                    if (c->spec->seq - s0 != N / SPEC_HOP) ok_n = 0;
                    CHECK(get_param(h, EQE_PARAM_SPECTRA, sa, sizeof(sa), &got) == 0 && got == sizeof(sa));
                    /* the two made in this buffer, newest first: centred at its first sample, and a hop before */
                    if (!(sa[0] == SPEC_HIST && sa[1] == EQE_NSPEC && sa[2] == (int)fs && sa[3] == (int)c->spec->seq &&
                          sa[4] == (int)c->spec->seq && sa[4 + R] == sa[4] - 1 && sa[4 + 2] == N - SPEC_N / 2 &&
                          sa[4 + R + 2] == N - SPEC_HOP - SPEC_N / 2 && sa[4 + 1] >= 0 && sa[4 + 1] < 1000))
                        ok_rec = 0;
                    for (int k = 0; click >= 0 && k < 2; k++) {
                        int32_t *r = sa + 4 + k * R;
                        long d = labs(done + r[2] - click);
                        int tr = r[3 + b10k], bs = r[3 + b100];
                        if (d >= SPEC_S / 2 && tr != -12000) ok_s = 0;
                        if (d < SPEC_S / 2 - 64 && tr == -12000) ok_s = 0;
                        if (d >= SPEC_N / 2 && bs != -12000) ok_l = 0;
                        if (d < SPEC_N / 2 - 256 && bs == -12000) ok_l = 0;
                        if (tr > best_lvl) {
                            best_lvl = tr;
                            best_d = (int)d;
                        }
                        if (d < nearest) nearest = d;
                        nrec++;
                    }
                    done += N;
                }
                printf("%.0f Hz live view timing: %d analyses a %d-frame buffer, the newest %d read at once with their "
                       "centres: %s; a click after silence in %d analyses: treble only within the short window %s, "
                       "bass only within the long one %s, highest %ld frames from the click (the nearest centre)\n",
                       fs, N / SPEC_HOP, N, SPEC_HIST, ok_rec ? "right" : "WRONG", nrec, ok_s ? "yes" : "NO", ok_l ? "yes" : "NO",
                       (long)best_d);
                CHECK(ok_n && ok_rec && ok_s && ok_l && nrec >= 6 && best_d == nearest && nearest <= SPEC_HOP / 2);
                /* a steady 1 kHz sine read from the short window reads its level as before */
                for (int blk = 0; blk < 6; blk++) {
                    for (int f2 = 0; f2 < N; f2++, ph += 2 * EQE_PI * 1000.0 / fs)
                        mix[2 * f2] = mix[2 * f2 + 1] = (int16_t)lrint(0.1 * 32768.0 * sin(ph));
                    (*h)->process(h, &b, &b);
                }
                CHECK(get_param(h, EQE_PARAM_SPECTRA, sa, sizeof(sa), &got) == 0);
                CHECK(abs(sa[4 + 3 + b1k] + 2301) <= 40 && abs(sa[4 + R + 3 + b1k] + 2301) <= 40);
            }
            /* not read for longer than SPEC_KEEP_NS: the analysis stops */
            uint32_t seq = c->spec->seq;
            c->spec_wanted_ns -= SPEC_KEEP_NS + 1;
            for (int blk = 0; blk < 3; blk++) (*h)->process(h, &b, &b);
            CHECK(c->spec->seq == seq);
            AELI.release_effect(h);
        }
    }

    /* ---- cost on this PC (the car's CPU is slower; the car app measures it there) */
    {
        const char *names[] = {"flat EQ (passes through)", "EQ with 10 bands, guard idle", "10 bands, guard limiting",
                               "10 bands and the live view", "Expert, 20 bands, guard idle"};
        for (int mode = 0; mode < 5; mode++) {
            h = make(44100, mix, mix, N, 0);
            enable(h, &reply);
            int bands[EQE_NB] = {300, 200, 100, -100, -200, 100, 200, 300, 400, 500};
            int loud[EQE_NB] = {1200, 1200, 1200, 1200, 1200, 1200, 1200, 1200, 1200, 1200};
            if (mode == 0) apply(h, mk(1, 0, 1, NULL));
            else if (mode == 2) apply(h, mk(1, 0, 1, loud));
            else if (mode == 4) {
                eqe_settings r = mk(1, -500, 1, NULL);
                r.mode = 1; r.nx = EQE_NX;
                for (int j = 0; j < EQE_NX; j++) { r.x[j][0] = EQE_X_PEAK; r.x[j][1] = (int32_t)(2500.0 * pow(1.4, j)); r.x[j][2] = (j & 1) ? 300 : -300; r.x[j][3] = 500; }
                apply(h, r);
            }
            else apply(h, mk(1, -500, 1, bands));
            int32_t sv[4 + EQE_NSPEC];
            if (mode == 3) get_param(h, EQE_PARAM_SPECTRUM, sv, sizeof(sv), &got);
            for (int blk = 0; blk < 3; blk++) (*h)->process(h, &b, &b); /* past the fade-in */
            int64_t t0 = now_ns(), spent = 0;
            for (int blk = 0; blk < 200; blk++) {
                for (int i = 0; i < N * 2; i++) mix[i] = (int16_t)floor((rnd() * 2.0 - 1.0) * (mode == 2 ? 30000.0 : 20000.0));
                int64_t a = now_ns();
                (*h)->process(h, &b, &b);
                spent += now_ns() - a;
            }
            (void)t0;
            double per = spent / 200.0 / 1000.0;
            printf("cost on this PC (sanitizers on), %s: %.0f us per 2048-frame buffer = %.2f%% of real time\n", names[mode], per,
                   per / (N / 44100.0 * 1e6) * 100.0);
            AELI.release_effect(h);
        }
    }

    /* ---- bands a chunk at a time (0.7.4, bands_block) against 0.7.3's one-sample-at-a-time
     * process_frames (tests/ref_process_073.inc): the same output bit for bit, and the same filter
     * state after every buffer, through random Easy and Expert settings, changes while playing (ramps
     * across chunk and buffer edges), EQ off and on (the crossfade and the bit-exact path), flat
     * (transparent), loud input (the clip guard), silence, seat delays, preamp moves, both buffer
     * modes, odd buffer sizes. */
    {
        enum { NMAX = 3000 };
        int16_t *in = (int16_t *)malloc(NMAX * 4), *oa = (int16_t *)malloc(NMAX * 4), *ob = (int16_t *)malloc(NMAX * 4);
        effect_handle_t ha = make(48000, in, oa, NMAX, 0), hb = make(48000, in, ob, NMAX, 0);
        eqe_ctx *ca = (eqe_ctx *)ha, *cb = (eqe_ctx *)hb;
        cb->rng = ca->rng;
        long buffers = 0, frames_all = 0, diff = 0, state_diff = 0, blocked = 0, ramps = 0, limited = 0, fades = 0, waits = 0;
        eqe_settings last = mk(1, 0, 0, NULL);
        double ph = 0.0;
        for (int round = 0; round < 1500; round++) {
            if (round % 6 == 0 || rnd() < 0.12) {
                /* new settings: Easy or Expert, sometimes flat or off */
                int bands[EQE_NB];
                for (int i = 0; i < EQE_NB; i++) bands[i] = (int)floor((rnd() * 2 - 1) * 1200) / 50 * 50;
                double kind = rnd();
                if (kind < 0.12) for (int i = 0; i < EQE_NB; i++) bands[i] = 0;
                eqe_settings s = mk_ends(rnd() < 0.85, kind < 0.12 && rnd() < 0.5 ? 0 : (int)(-rnd() * 1200) / 50 * 50,
                                         rnd() < 0.8, bands, (int)(rnd() * 4));
                if (rnd() < 0.3) {
                    s.delay_us[0] = (int)(rnd() * 5000);
                    s.delay_us[1] = rnd() < 0.5 ? 0 : (int)(rnd() * 5000);
                }
                if (kind > 0.45) {
                    s.mode = 1;
                    s.nx = (int)(rnd() * (EQE_NX + 1));
                    for (int j = 0; j < s.nx; j++) {
                        int t = 1 + (int)(rnd() * 4);
                        s.x[j][0] = t;
                        s.x[j][1] = 2000 + (int)(pow(rnd(), 2) * 1998000);
                        s.x[j][2] = t == EQE_X_LOW_CUT ? 0 : (int)((rnd() * 2 - 1) * 1500);
                        s.x[j][3] = t == EQE_X_PEAK ? 100 + (int)(rnd() * 3900) : t == EQE_X_LOW_CUT ? 500 + (int)(rnd() * 1500) : 0;
                    }
                }
                if (round > 0 && rnd() < 0.4) {
                    /* a small change of the last ones (ramped) */
                    s = last;
                    s.preamp_cdb = -(int)(rnd() * 900);
                    if (s.mode == 1) {
                        for (int j = 0; j < s.nx; j++)
                            if (EQE_X_TYPE(s.x[j][0]) != EQE_X_LOW_CUT) s.x[j][2] += s.x[j][2] > 1000 ? -150 : 150;
                    } else {
                        int at = (int)(rnd() * EQE_NB);
                        s.band_cdb[at] += s.band_cdb[at] > 0 ? -50 : 50;
                    }
                }
                last = s;
                int ra = apply(ha, s), rb = apply(hb, s);
                CHECK(ra == 0 && rb == 0);
                ramps += CUR(ca)->ramp_left > 0;
                fades += ca->cf > 0;
                waits += ca->later;
            }
            int n = 1 + (int)(rnd() * (NMAX - 1));
            if (rnd() < 0.3) n = 1 + (int)(rnd() * 300);
            double amp = rnd() < 0.15 ? 0.0 : rnd() < 0.3 ? 32767.0 : 2000.0 + rnd() * 20000.0;
            for (int i = 0; i < n; i++) {
                ph += 0.031 + 0.002 * sin(i * 0.001);
                double v = amp * (0.6 * sin(ph) + 0.4 * (rnd() * 2 - 1));
                in[2 * i] = (int16_t)(v > 32767 ? 32767 : v < -32768 ? -32768 : v);
                in[2 * i + 1] = (int16_t)(amp * (rnd() * 2 - 1) * 0.9);
            }
            int acc = rnd() < 0.2;
            for (int i = 0; i < 2 * n; i++) oa[i] = ob[i] = acc ? (int16_t)(rnd() * 2000 - 1000) : 0;
            int would_block = 0;
            {
                int nb = 0;
                for (int j = 0; j < EQE_NBAND; j++) nb += ca->chain[ca->cx].band[j].active;
                would_block = nb > 0 && ca->processing && ca->w_tgt > 0.0;
            }
            uint32_t lim0 = ca->limited;
            process_frames(ca, in, oa, (size_t)n, acc, NULL);
            process_frames_ref(cb, in, ob, (size_t)n, acc, NULL);
            buffers++;
            frames_all += n;
            blocked += would_block;
            limited += ca->limited != lim0;
            if (memcmp(oa, ob, (size_t)n * 4) != 0) diff++;
            chain_t *ka = CUR(ca), *kb = CUR(cb);
            if (memcmp(ka->band, kb->band, sizeof(ka->band)) != 0 || ka->ramp_left != kb->ramp_left || ka->pre_cur != kb->pre_cur ||
                ca->cx != cb->cx || ca->cf != cb->cf || ca->later != cb->later ||
                ca->w != cb->w || ca->g2 != cb->g2 || ca->rng != cb->rng || ca->processing != cb->processing ||
                ca->limited != cb->limited || ca->clipped != cb->clipped || ca->dpos != cb->dpos ||
                memcmp(ca->dbuf, cb->dbuf, sizeof(ca->dbuf)) != 0 || memcmp(ca->xbuf, cb->xbuf, sizeof(ca->xbuf)) != 0 ||
                memcmp(ca->dcur, cb->dcur, sizeof(ca->dcur)) != 0 || memcmp(ca->dl, cb->dl, sizeof(ca->dl)) != 0)
                state_diff++;
        }
        printf("bands a chunk at a time: %ld buffers (%ld frames; %ld through bands_block, %ld changes ramped, %ld crossfaded, %ld "
               "waited for a crossfade, %ld limited) against 0.7.3's code: %ld differ, %ld with a different state\n",
               buffers, frames_all, blocked, ramps, fades, waits, limited, diff, state_diff);
        CHECK(diff == 0 && state_diff == 0);
        CHECK(blocked > 300 && ramps > 60 && fades > 100 && waits > 10 && limited > 50);
        AELI.release_effect(ha);
        AELI.release_effect(hb);
        free(in);
        free(oa);
        free(ob);
    }

    /* ---- 0x326, mid/side: stereo width, mono bass, Expert bands on the mid or the side only. Tones
     * with chosen left and right levels go through the real filter at 48 kHz; each speaker's level
     * at the tone is measured over whole cycles. */
    {
        enum { NF = 2048 };
        int16_t *buf = (int16_t *)malloc(NF * 4);
        const double R48 = 48000.0;
        double gl, gr;
        effect_handle_t hm;
        eqe_settings s;
        /* width: a centred tone never changes; a side-only one scales by the width; a left-only one
           spreads as (1 + w) / 2 left and (1 - w) / 2 right */
        hm = make(R48, buf, buf, NF, 0);
        enable(hm, &reply);
        s = mk(1, 0, 1, NULL);
        s.width_pct = 150;
        CHECK(apply(hm, s) == 0);
        tone_lr(hm, R48, 1000, 0.25, 0.25, 1.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl) < 0.02 && fabs(gr) < 0.02);
        double cl = gl;
        tone_lr(hm, R48, 1000, 0.25, -0.25, 1.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl - 20 * log10(1.5)) < 0.02 && fabs(gr - 20 * log10(1.5)) < 0.02);
        double sl = gl;
        tone_lr(hm, R48, 1000, 0.25, 0.0, 1.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl - 20 * log10(1.25)) < 0.02 && fabs(gr - 20 * log10(0.25)) < 0.05);
        printf("width 150%%: centred tone %+.2f dB, side-only %+.2f dB, left-only: left %+.2f dB, right %+.2f dB\n", cl, sl, gl, gr);
        CHECK(CUR((eqe_ctx *)hm)->ms == 1);
        s.width_pct = 0;
        CHECK(apply(hm, s) == 0);
        tone_lr(hm, R48, 1000, 0.25, -0.25, 1.0, buf, NF, &gl, &gr);
        CHECK(gl < -80 && gr < -80);
        sl = gl > gr ? gl : gr;
        tone_lr(hm, R48, 1000, 0.25, 0.0, 1.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl - 20 * log10(0.5)) < 0.02 && fabs(gr - 20 * log10(0.5)) < 0.02);
        printf("width 0%% (mono): side-only tone %.0f dB, left-only: left %+.2f dB, right %+.2f dB\n", sl, gl, gr);
        /* back to 100 %: the lanes are left and right again once the ramp is over */
        s.width_pct = 100;
        CHECK(apply(hm, s) == 0);
        tone_lr(hm, R48, 1000, 0.25, 0.0, 0.5, buf, NF, &gl, &gr);
        CHECK(CUR((eqe_ctx *)hm)->ms == 0 && fabs(gl) < 0.02 && gr < -80);
        AELI.release_effect(hm);

        /* an Expert peak of +6 dB at 1 kHz on the mid only, then on the side only */
        hm = make(R48, buf, buf, NF, 0);
        enable(hm, &reply);
        s = mk(1, -600, 1, NULL);
        s.mode = 1;
        s.nx = 1;
        s.x[0][0] = EQE_X_PEAK | (EQE_CH_MID << 4);
        s.x[0][1] = 100000;
        s.x[0][2] = 600;
        s.x[0][3] = 1000;
        s.preamp_cdb = 0;
        CHECK(apply(hm, s) == 0);
        tone_lr(hm, R48, 1000, 0.25, 0.25, 1.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl - 6.0) < 0.03 && fabs(gr - 6.0) < 0.03);
        cl = gl;
        tone_lr(hm, R48, 1000, 0.25, -0.25, 1.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl) < 0.03 && fabs(gr) < 0.03);
        sl = gl;
        tone_lr(hm, R48, 1000, 0.25, 0.0, 1.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl - 20 * log10(1.5)) < 0.03 && fabs(gr - 20 * log10(0.5)) < 0.05);
        printf("mid-only +6 dB at 1 kHz: centred tone %+.2f dB, side-only %+.2f dB, left-only: left %+.2f dB, right %+.2f dB\n",
               cl, sl, gl, gr);
        int32_t pk[3];
        CHECK(set_param_raw(hm, EQE_PARAM_PEAK, &s, sizeof(s)) == 0 && get_param(hm, EQE_PARAM_PEAK, pk, sizeof(pk), &got) == 0);
        CHECK(pk[0] >= 600 && pk[0] <= 601 && abs(pk[1] - 1000) < 20);
        s.x[0][0] = EQE_X_PEAK | (EQE_CH_SIDE << 4);
        CHECK(apply(hm, s) == 0);
        tone_lr(hm, R48, 1000, 0.25, -0.25, 1.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl - 6.0) < 0.03 && fabs(gr - 6.0) < 0.03);
        tone_lr(hm, R48, 1000, 0.25, 0.25, 1.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl) < 0.03 && fabs(gr) < 0.03);
        /* the largest boost: side +6 dB (x 1.995) with a width of 150 %, at 1 kHz:
           (|1 + 1.5 x 1.995| + |1 - 1.5 x 1.995|) / 2 = 2.993, +9.52 dB (a side-only signal) */
        s.width_pct = 150;
        double g6 = pow(10.0, 6.0 / 20.0), want_pk = 20 * log10((fabs(1 + 1.5 * g6) + fabs(1 - 1.5 * g6)) / 2);
        CHECK(set_param_raw(hm, EQE_PARAM_PEAK, &s, sizeof(s)) == 0 && get_param(hm, EQE_PARAM_PEAK, pk, sizeof(pk), &got) == 0);
        CHECK(pk[0] >= (int)ceil(want_pk * 100 - 1e-6) && pk[0] <= (int)ceil(want_pk * 100 - 1e-6) + 1 && abs(pk[1] - 1000) < 20);
        CHECK(apply(hm, s) == 0);
        tone_lr(hm, R48, 1000, 0.1, -0.1, 1.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl - want_pk) < 0.03);
        printf("side +6 dB at 1 kHz, width 150%%: largest boost answered %+.2f dB at %d Hz, side-only tone measured %+.2f dB\n",
               pk[0] / 100.0, pk[1], gl);
        /* only a width: +3.52 dB */
        s = mk(1, 0, 1, NULL);
        s.width_pct = 150;
        CHECK(set_param_raw(hm, EQE_PARAM_PEAK, &s, sizeof(s)) == 0 && get_param(hm, EQE_PARAM_PEAK, pk, sizeof(pk), &got) == 0);
        CHECK(pk[0] >= 352 && pk[0] <= 353);
        AELI.release_effect(hm);

        /* mono bass below 120 Hz: the side's 40 Hz goes (the low cut's own response), the mid's stays */
        hm = make(R48, buf, buf, NF, 0);
        enable(hm, &reply);
        s = mk(1, 0, 1, NULL);
        s.mono_hz = 120;
        CHECK(apply(hm, s) == 0);
        coefs_t lc = lowcut(120, 0.70710678118654752, R48);
        double want = coefs_db(&lc, 40, R48);
        tone_lr(hm, R48, 40, 0.25, -0.25, 2.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl - want) < 0.1 && fabs(gr - want) < 0.1);
        sl = gl;
        tone_lr(hm, R48, 40, 0.25, 0.25, 2.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl) < 0.03 && fabs(gr) < 0.03);
        tone_lr(hm, R48, 1000, 0.25, -0.25, 1.0, buf, NF, &gl, &gr);
        CHECK(fabs(gl) < 0.05);
        printf("mono bass below 120 Hz: side-only 40 Hz tone %+.2f dB (the low cut: %+.2f), centred 40 Hz %+.2f dB\n", sl, want, gl);
        AELI.release_effect(hm);

        /* switching to mid/side and back while playing carries the filters' states over: an Easy EQ
           with a centred signal, then the mono bass turned on (which a centred signal never feels), then
           off again: the output follows an untouched copy of the same filter within 2 LSB (rounding
           and dither only) */
        {
            int16_t *in = (int16_t *)malloc(NF * 4), *oa = (int16_t *)malloc(NF * 4), *ob = (int16_t *)malloc(NF * 4);
            effect_handle_t ha = make(R48, in, oa, NF, 0), hb = make(R48, in, ob, NF, 0);
            enable(ha, &reply);
            enable(hb, &reply);
            int eb[EQE_NB] = {600, 300, -300, 0, 200, -400, 300, 0, -200, 500};
            s = mk(1, -800, 1, eb);
            CHECK(apply(ha, s) == 0 && apply(hb, s) == 0);
            int worst = 0, msseen = 0;
            double ph = 0.0;
            audio_buffer_t ba = { NF, { in } }, bo = { NF, { oa } }, bp = { NF, { ob } };
            for (int round = 0; round < 60; round++) {
                if (round == 20) { eqe_settings t = s; t.mono_hz = 150; CHECK(apply(ha, t) == 0); }
                if (round == 40) CHECK(apply(ha, s) == 0);
                for (int i = 0; i < NF; i++) {
                    ph += 2 * EQE_PI * 55.0 / R48;
                    double v = 9000 * sin(ph) + 6000 * sin(ph * 7.3) + 3000 * sin(ph * 41.1);
                    in[2 * i] = in[2 * i + 1] = (int16_t)floor(v + 0.5);
                }
                (*ha)->process(ha, &ba, &bo);
                (*hb)->process(hb, &ba, &bp);
                msseen |= CUR((eqe_ctx *)ha)->ms;
                for (int i = 0; i < 2 * NF; i++) {
                    int d = abs(oa[i] - ob[i]);
                    if (d > worst) worst = d;
                }
            }
            printf("left/right -> mid/side -> left/right while playing (a centred signal): largest difference %d LSB\n", worst);
            CHECK(msseen && CUR((eqe_ctx *)ha)->ms == 0 && worst <= 2);
            AELI.release_effect(ha);
            AELI.release_effect(hb);
            free(in);
            free(oa);
            free(ob);
        }

        /* random mid/side settings changed while playing (ramps across all of it): always finite;
           neutral settings at the end bring the lanes back to left and right */
        {
            hm = make(R48, buf, buf, NF, 0);
            enable(hm, &reply);
            eqe_ctx *c = (eqe_ctx *)hm;
            int finite = 1, msrounds = 0;
            double ph = 0.0;
            for (int round = 0; round < 400; round++) {
                if (round % 4 == 0) {
                    int bands[EQE_NB];
                    for (int i = 0; i < EQE_NB; i++) bands[i] = (int)floor((rnd() * 2 - 1) * 1200) / 50 * 50;
                    s = mk(1, -(int)(rnd() * 1200) / 50 * 50, rnd() < 0.8, bands);
                    s.width_pct = rnd() < 0.3 ? 100 : (int)(rnd() * 151);
                    s.mono_hz = rnd() < 0.5 ? 0 : 40 + (int)(rnd() * 211);
                    if (rnd() < 0.6) {
                        s.mode = 1;
                        s.nx = (int)(rnd() * (EQE_NX + 1));
                        for (int j = 0; j < s.nx; j++) {
                            int t = 1 + (int)(rnd() * 4);
                            s.x[j][0] = t | ((int)(rnd() * 3) << 4);
                            s.x[j][1] = 2000 + (int)(pow(rnd(), 2) * 1998000);
                            s.x[j][2] = t == EQE_X_LOW_CUT ? 0 : (int)((rnd() * 2 - 1) * 1500);
                            s.x[j][3] = t == EQE_X_PEAK ? 100 + (int)(rnd() * 3900) : t == EQE_X_LOW_CUT ? 500 + (int)(rnd() * 1500) : 0;
                        }
                    }
                    CHECK(apply(hm, s) == 0);
                }
                int n = 1 + (int)(rnd() * (NF - 1));
                audio_buffer_t bb = { (size_t)n, { buf } };
                for (int i = 0; i < n; i++) {
                    ph += 0.05;
                    buf[2 * i] = (int16_t)(12000 * sin(ph) + 4000 * (rnd() * 2 - 1));
                    buf[2 * i + 1] = (int16_t)(12000 * sin(ph * 1.3) + 4000 * (rnd() * 2 - 1));
                }
                (*hm)->process(hm, &bb, &bb);
                msrounds += CUR(c)->ms;
                for (int j = 0; j < EQE_NFILT; j++)
                    for (int ch = 0; ch < 2; ch++)
                        if (!isfinite(c->chain[c->cx].band[j].z1[ch]) || !isfinite(c->chain[c->cx].band[j].z2[ch])) finite = 0;
                if (!isfinite(CUR(c)->wd_cur)) finite = 0;
            }
            s = mk(1, 0, 1, NULL);
            CHECK(apply(hm, s) == 0);
            for (int k = 0; k < 3; k++) (*hm)->process(hm, &b, &b);
            printf("random mid/side settings while playing: %d of 400 buffers on mid and side, all finite: %s; "
                   "back to left and right: %s\n", msrounds, finite ? "yes" : "no", CUR(c)->ms == 0 ? "yes" : "no");
            CHECK(finite && msrounds > 100 && CUR(c)->ms == 0);
            AELI.release_effect(hm);
        }

        /* what layout 4 refuses, and layout 3 still taken (as as recorded) */
        hm = make(R48, buf, buf, NF, 0);
        s = mk(1, 0, 1, NULL);
        s.width_pct = 151;
        CHECK(apply(hm, s) == -EINVAL);
        s.width_pct = -1;
        CHECK(apply(hm, s) == -EINVAL);
        s = mk(1, 0, 1, NULL);
        s.mono_hz = 39;
        CHECK(apply(hm, s) == -EINVAL);
        s.mono_hz = 251;
        CHECK(apply(hm, s) == -EINVAL);
        s = mk(1, 0, 1, NULL);
        s.mode = 1;
        s.nx = 1;
        s.x[0][0] = EQE_X_PEAK | (3 << 4);
        s.x[0][1] = 100000;
        s.x[0][3] = 1000;
        CHECK(apply(hm, s) == -EINVAL);
        s.x[0][0] = EQE_X_PEAK | (EQE_CH_SIDE << 4);
        CHECK(apply(hm, s) == 0);
        {
            eqe_settings o3 = s; /* an app before 0.7.8: layout 3, 99 values, no channel bits */
            o3.layout = 3;
            CHECK(set_param_raw(hm, EQE_PARAM_SETTINGS, &o3, EQE_SET3_BYTES) == -EINVAL);
            o3.x[0][0] = EQE_X_PEAK;
            o3.width_pct = 0; /* past the 99 values: not sent */
            CHECK(set_param_raw(hm, EQE_PARAM_SETTINGS, &o3, EQE_SET3_BYTES) == 0);
            eqe_ctx *c = (eqe_ctx *)hm;
            CHECK(c->set.layout == 5 && c->set.width_pct == 100 && c->set.mono_hz == 0 && c->set.x[0][0] == EQE_X_PEAK);
        }
        AELI.release_effect(hm);

        /* 0x327: the loudness lift, a low shelf (+6 dB at 100 Hz) and a high shelf (+4 dB at 8 kHz)
           after the bands, the same on both lanes (a side-only tone gets it too, and the lanes stay
           left and right); the EQ's largest boost (Auto preamp's answer) leaves it out; EQ off takes it
           off with the rest; layout 4 (101 values) is still taken, with no lift */
        hm = make(R48, buf, buf, NF, 0);
        enable(hm, &reply);
        s = mk(1, 0, 0, NULL);
        s.loud_lo_cdb = 600;
        s.loud_lo_hz = 100;
        s.loud_hi_cdb = 400;
        s.loud_hi_hz = 8000;
        CHECK(apply(hm, s) == 0);
        {
            eqe_ctx *c = (eqe_ctx *)hm;
            coefs_t klo = shelf(0, 100, 6.0, R48), khi = shelf(1, 8000, 4.0, R48);
            const double fs[3] = {30, 1000, 16000};
            double got_db[3], want_db[3], side30;
            for (int k = 0; k < 3; k++) {
                want_db[k] = coefs_db(&klo, fs[k], R48) + coefs_db(&khi, fs[k], R48);
                tone_lr(hm, R48, fs[k], 0.1, 0.1, 2.0, buf, NF, &gl, &gr);
                got_db[k] = gl;
                CHECK(fabs(gl - want_db[k]) < 0.05 && fabs(gr - want_db[k]) < 0.05);
            }
            tone_lr(hm, R48, 30, 0.1, -0.1, 2.0, buf, NF, &gl, &gr);
            side30 = gl;
            CHECK(fabs(gl - want_db[0]) < 0.05 && CUR(c)->ms == 0);
            printf("loudness +6 dB below 100 Hz, +4 dB above 8 kHz: 30 Hz %+.2f dB (designed %+.2f), 1 kHz %+.2f (%+.2f), "
                   "16 kHz %+.2f (%+.2f); side-only 30 Hz %+.2f, lanes left and right: %s\n",
                   got_db[0], want_db[0], got_db[1], want_db[1], got_db[2], want_db[2], side30, CUR(c)->ms == 0 ? "yes" : "no");
            int32_t pk[3];
            CHECK(set_param_raw(hm, EQE_PARAM_PEAK, &s, sizeof(s)) == 0 && get_param(hm, EQE_PARAM_PEAK, pk, sizeof(pk), &got) == 0);
            CHECK(pk[0] <= 1);
            int pk_flat = pk[0];
            s.width_pct = 150; /* the mid/side answer leaves it out too */
            CHECK(set_param_raw(hm, EQE_PARAM_PEAK, &s, sizeof(s)) == 0 && get_param(hm, EQE_PARAM_PEAK, pk, sizeof(pk), &got) == 0);
            CHECK(pk[0] >= 352 && pk[0] <= 353);
            s.width_pct = 100;
            printf("loudness and the largest boost: a flat EQ with the lift on answered %+.2f dB, with width 150%% %+.2f dB\n",
                   pk_flat / 100.0, pk[0] / 100.0);
            s.eq_on = 0;
            CHECK(apply(hm, s) == 0);
            tone_lr(hm, R48, 30, 0.1, 0.1, 1.0, buf, NF, &gl, &gr);
            CHECK(fabs(gl) < 0.03);
            s.eq_on = 1;
            eqe_settings o4 = s; /* an app from 0.7.8 .. 0.8.0: layout 4, 101 values */
            o4.layout = 4;
            CHECK(set_param_raw(hm, EQE_PARAM_SETTINGS, &o4, EQE_SET4_BYTES) == 0);
            CHECK(c->set.layout == 5 && c->set.loud_lo_cdb == 0 && c->set.loud_hi_cdb == 0);
            tone_lr(hm, R48, 30, 0.1, 0.1, 1.0, buf, NF, &gl, &gr);
            CHECK(fabs(gl) < 0.03);
            o4.layout = 5; /* layout 5 sent as 101 values */
            CHECK(set_param_raw(hm, EQE_PARAM_SETTINGS, &o4, EQE_SET4_BYTES) == -EINVAL);
            /* what layout 5 refuses */
            eqe_settings r = s;
            r.loud_lo_cdb = 1501;
            CHECK(apply(hm, r) == -EINVAL);
            r = s;
            r.loud_hi_cdb = 1201;
            CHECK(apply(hm, r) == -EINVAL);
            r = s;
            r.loud_lo_cdb = -1;
            CHECK(apply(hm, r) == -EINVAL);
            r = s;
            r.loud_lo_hz = 39;
            CHECK(apply(hm, r) == -EINVAL);
            r = s;
            r.loud_hi_hz = 16001;
            CHECK(apply(hm, r) == -EINVAL);
            r = s;
            r.loud_lo_cdb = 0;
            r.loud_lo_hz = 0; /* off: its frequency is not looked at */
            CHECK(apply(hm, r) == 0);
            printf("loudness: EQ off takes it off; layout 4 still taken (no lift); out-of-range lifts refused\n");
        }
        AELI.release_effect(hm);

        /* 0x328: eq_on 2, the EQ's bands off and the rest on. The sliders and Expert bands do not
           play, the loudness lift, the preamp as sent, the seat delay, the width and the mono bass
           do; the EQ's curve, its solved gains and Auto preamp's answer are still the sliders'; with
           nothing else set it is bit-exact; off with eq_on 0; 3 is refused */
        hm = make(R48, buf, buf, NF, 0);
        enable(hm, &reply);
        {
            eqe_ctx *c = (eqe_ctx *)hm;
            int b2[10] = {600, -300, 0, 0, 0, 900, 0, 0, -600, 1200};
            s = mk_ends(1, 0, 0, b2, EQE_ENDS_LOW | EQE_ENDS_HIGH);
            int32_t r1[EQE_NRESP], r2[EQE_NRESP], g1[EQE_NB], g2[EQE_NB], p1[3], p2[3];
            CHECK(apply(hm, s) == 0);
            CHECK(get_param(hm, EQE_PARAM_RESPONSE, r1, sizeof(r1), &got) == 0 && get_param(hm, EQE_PARAM_GAINS, g1, sizeof(g1), &got) == 0);
            CHECK(set_param_raw(hm, EQE_PARAM_PEAK, &s, sizeof(s)) == 0 && get_param(hm, EQE_PARAM_PEAK, p1, sizeof(p1), &got) == 0);
            s.eq_on = EQE_ON_REST;
            CHECK(apply(hm, s) == 0);
            CHECK(get_param(hm, EQE_PARAM_RESPONSE, r2, sizeof(r2), &got) == 0 && get_param(hm, EQE_PARAM_GAINS, g2, sizeof(g2), &got) == 0);
            CHECK(set_param_raw(hm, EQE_PARAM_PEAK, &s, sizeof(s)) == 0 && get_param(hm, EQE_PARAM_PEAK, p2, sizeof(p2), &got) == 0);
            CHECK(memcmp(r1, r2, sizeof(r1)) == 0 && memcmp(g1, g2, sizeof(g1)) == 0 && memcmp(p1, p2, sizeof(p1)) == 0);
            /* the bands do not play, the lift does */
            s.loud_lo_cdb = 600;
            s.loud_lo_hz = 100;
            CHECK(apply(hm, s) == 0);
            coefs_t klo = shelf(0, 100, 6.0, R48);
            double w30 = coefs_db(&klo, 30, R48), g30, g1k;
            tone_lr(hm, R48, 30, 0.1, 0.1, 2.0, buf, NF, &gl, &gr);
            g30 = gl;
            tone_lr(hm, R48, 1000, 0.1, 0.1, 2.0, buf, NF, &gl, &gr);
            g1k = gl;
            CHECK(fabs(g30 - w30) < 0.05 && fabs(g1k) < 0.05);
            /* the preamp as sent, the width and the mono bass */
            s.preamp_cdb = -600;
            s.width_pct = 50;
            s.mono_hz = 120;
            CHECK(apply(hm, s) == 0);
            tone_lr(hm, R48, 1000, 0.1, 0.1, 2.0, buf, NF, &gl, &gr);
            double mid = gl;
            tone_lr(hm, R48, 1000, 0.1, -0.1, 2.0, buf, NF, &gl, &gr);
            double side = gl;
            CHECK(fabs(mid + 6.0) < 0.05 && fabs(side + 12.02) < 0.1);
            /* Expert, with a band on the side only: it does not play either, and alone it keeps the
               lanes left and right */
            s = mk(EQE_ON_REST, 0, 0, NULL);
            s.mode = 1;
            s.nx = 2;
            s.x[0][0] = EQE_X_PEAK; s.x[0][1] = 100000; s.x[0][2] = 900; s.x[0][3] = 1000;
            s.x[1][0] = EQE_X_PEAK | EQE_CH_SIDE << 4; s.x[1][1] = 300000; s.x[1][2] = 900; s.x[1][3] = 1000;
            CHECK(apply(hm, s) == 0);
            tone_lr(hm, R48, 1000, 0.1, 0.1, 2.0, buf, NF, &gl, &gr);
            CHECK(fabs(gl) < 0.03 && CUR(c)->ms == 0);
            CHECK(get_param(hm, EQE_PARAM_RESPONSE, r2, sizeof(r2), &got) == 0);
            s.eq_on = 1;
            CHECK(apply(hm, s) == 0);
            CHECK(get_param(hm, EQE_PARAM_RESPONSE, r1, sizeof(r1), &got) == 0);
            CHECK(memcmp(r1, r2, sizeof(r1)) == 0);
            tone_lr(hm, R48, 1000, 0.1, 0.1, 2.0, buf, NF, &gl, &gr);
            CHECK(fabs(gl - 9.0) < 0.1);
            printf("EQ off, the rest on: 30 Hz %+.2f dB (the lift %+.2f), 1 kHz %+.2f; preamp -6 dB, width 50%%: mid %+.2f, side %+.2f dB; "
                   "curve, gains and Auto's answer as with the EQ on\n", g30, w30, g1k, mid, side);
            /* the seat delay: left and right 0.5 ms (24 samples) apart */
            s = mk(EQE_ON_REST, 0, 0, b2);
            s.delay_us[0] = 500;
            CHECK(apply(hm, s) == 0);
            audio_buffer_t b = { (size_t)NF, { buf } };
            for (int k = 0; k < 4; k++) {
                memset(buf, 0, (size_t)NF * 4);
                (*hm)->process(hm, &b, &b);
            }
            memset(buf, 0, (size_t)NF * 4);
            buf[2 * 10] = buf[2 * 10 + 1] = 16000;
            (*hm)->process(hm, &b, &b);
            int al = -1, ar = -1;
            for (int i = 0; i < NF; i++) {
                if (al < 0 && buf[2 * i] > 8000) al = i;
                if (ar < 0 && buf[2 * i + 1] > 8000) ar = i;
            }
            CHECK(al - ar == 24 && ar == 10 + LA - 1);
            /* nothing else set: bit for bit, 63 samples late */
            s = mk(EQE_ON_REST, 0, 1, b2);
            CHECK(apply(hm, s) == 0);
            for (int k = 0; k < 4; k++) {
                memset(buf, 0, (size_t)NF * 4);
                (*hm)->process(hm, &b, &b);
            }
            int16_t *in = (int16_t *)malloc((size_t)NF * 4);
            uint32_t rr = 12345;
            for (int i = 0; i < 2 * NF; i++) { rr = rr * 1664525u + 1013904223u; in[i] = (int16_t)(rr >> 16); }
            memcpy(buf, in, (size_t)NF * 4);
            (*hm)->process(hm, &b, &b);
            CHECK(memcmp(buf + 2 * (LA - 1), in, (size_t)(NF - LA + 1) * 4) == 0);
            /* 1 -> 2 -> 0 -> 2 -> 1 while it plays: finite, no step larger than the tone's own plus the ramps' */
            static const int seq[6] = {1, 2, 0, 2, 1, 0};
            double ph = 0;
            int last = 0, jump = 0, big = 0;
            s = mk(1, 0, 1, b2);
            s.loud_lo_cdb = 300;
            s.loud_lo_hz = 200;
            for (int k = 0; k < 24; k++) {
                if (k % 4 == 0) { s.eq_on = seq[k / 4]; CHECK(apply(hm, s) == 0); }
                for (int i = 0; i < NF; i++) {
                    buf[2 * i] = buf[2 * i + 1] = (int16_t)(4000 * sin(ph));
                    ph += 2.0 * EQE_PI * 200 / R48;
                }
                (*hm)->process(hm, &b, &b);
                for (int i = 0; i < NF; i++) {
                    int d = abs(buf[2 * i] - last);
                    if (d > jump && (k > 0 || i > 2 * LA)) jump = d;
                    if (abs(buf[2 * i]) > 20000 && (k > 0 || i > 2 * LA)) big++;
                    last = buf[2 * i];
                }
            }
            /* a 200 Hz tone of 4000 moves at most 105 a sample at 48 kHz; with about +5 dB, 190 */
            CHECK(jump < 260 && big == 0);
            /* the same with a bass-heavy curve and a 1 kHz tone, every way round: the level stays between the two
               settings' own (dry is 0.25): nothing rings on the way (a ramped change peaked 6 dB over) */
            {
                int b3[10] = {1200, 1200, 900, 0, 0, 0, 0, 0, 0, 0};
                static const int from_to[][2] = {{1, 2}, {2, 1}, {2, 0}, {0, 2}, {1, 0}, {0, 1}};
                s = mk(1, -600, 0, b3);
                s.loud_lo_cdb = 300;
                s.loud_lo_hz = 200;
                double worst = 0;
                for (int q = 0; q < 6; q++) {
                    double lev[2], mx = 0;
                    eqe_settings sa = s, sb = s;
                    sa.eq_on = from_to[q][0];
                    sb.eq_on = from_to[q][1];
                    if (sa.eq_on == 2) sa.preamp_cdb = 0;
                    if (sb.eq_on == 2) sb.preamp_cdb = 0;
                    if (sb.eq_on == 0) sb.preamp_cdb = sa.preamp_cdb;
                    if (sa.eq_on == 0) sa.preamp_cdb = sb.preamp_cdb;
                    CHECK(apply(hm, sa) == 0);
                    ph = 0;
                    for (int part = 0; part < 3; part++) {
                        if (part == 1) CHECK(apply(hm, sb) == 0);
                        double top = 0;
                        for (int k = 0; k < (part == 1 ? 4 : 24); k++) {
                            for (int i = 0; i < NF; i++) {
                                buf[2 * i] = buf[2 * i + 1] = (int16_t)(8192 * sin(ph));
                                ph += 2.0 * EQE_PI * 1000 / R48;
                            }
                            (*hm)->process(hm, &b, &b);
                            if (part != 1 && k < 20) continue;
                            for (int i = 0; i < NF; i++) if (abs(buf[2 * i]) > top) top = abs(buf[2 * i]);
                        }
                        if (part == 0) lev[0] = top;
                        else if (part == 2) lev[1] = top;
                        else mx = top;
                    }
                    double lim = lev[0] > lev[1] ? lev[0] : lev[1];
                    if (lim < 8192) lim = 8192; /* (0 is through the dry sound) */
                    double over = 20 * log10(mx / lim);
                    if (over > worst) worst = over;
                    CHECK(((eqe_ctx *)hm)->cf == 0);
                }
                CHECK(worst < 0.6);
                printf("EQ off, the rest on: switching 1/2/0 every way with a bass-heavy curve: at most %.2f dB over the louder of the two\n", worst);
                /* toggled back within the fade: still right at the end */
                s = mk(1, 0, 0, b3);
                CHECK(apply(hm, s) == 0);
                tone_lr(hm, R48, 1000, 0.1, 0.1, 0.5, buf, NF, &gl, &gr);
                s.eq_on = 2;
                CHECK(apply(hm, s) == 0);
                s.eq_on = 1;
                CHECK(apply(hm, s) == 0);
                CHECK(c->w_tgt == 1.0 && CUR(c)->bands_on == 1);
                tone_lr(hm, R48, 63, 0.02, 0.02, 1.0, buf, NF, &gl, &gr);
                CHECK(gl > 11.0);
                s.eq_on = 2;
                CHECK(apply(hm, s) == 0);
                CHECK(c->cf == CFADE_LEN && CUR(c)->bands_on == 0);
                s.band_cdb[1] = 600; /* settings sent while it fades: the curve read is theirs, the bands stay off */
                CHECK(apply(hm, s) == 0);
                CHECK(get_param(hm, EQE_PARAM_RESPONSE, r1, sizeof(r1), &got) == 0);
                tone_lr(hm, R48, 63, 0.02, 0.02, 1.0, buf, NF, &gl, &gr);
                CHECK(fabs(gl) < 0.1 && c->cf == 0 && CUR(c)->bands_on == 0);
                CHECK(get_param(hm, EQE_PARAM_RESPONSE, r2, sizeof(r2), &got) == 0 && memcmp(r1, r2, sizeof(r1)) == 0);
                /* Android resets the filter in the middle of a crossfade with a change waiting for its end: taken at once */
                s.eq_on = 1;
                CHECK(apply(hm, s) == 0 && c->cf == CFADE_LEN);
                audio_buffer_t half = { 512, { buf } };
                (*hm)->process(hm, &half, &half);
                s.band_cdb[1] = -600;
                CHECK(apply(hm, s) == 0 && c->later == 1 && c->cf == CFADE_LEN - 512);
                cmd_int(hm, EFFECT_CMD_RESET, 0, NULL, &reply);
                CHECK(c->later == 0 && c->cf == 0);
                tone_lr(hm, R48, 63, 0.02, 0.02, 1.0, buf, NF, &gl, &gr);
                CHECK(c->cf == 0 && CUR(c)->bands_on == 1 && fabs(gl + 6.0) < 0.1);
                /* and one that waits with the bands off */
                s.band_cdb[1] = 1200;
                CHECK(apply(hm, s) == 0 && c->cf == CFADE_LEN);
                (*hm)->process(hm, &half, &half);
                s.eq_on = EQE_ON_REST;
                CHECK(apply(hm, s) == 0 && c->later == 1);
                cmd_int(hm, EFFECT_CMD_RESET, 0, NULL, &reply);
                CHECK(c->later == 0 && c->cf == 0 && CUR(c)->bands_on == 0);
                s.eq_on = 1;
            }
            s.eq_on = 3;
            CHECK(apply(hm, s) == -EINVAL);
            printf("EQ off, the rest on: the seat delay plays (24 samples), bit-exact with nothing else set, switching 1/2/0 "
                   "while a tone plays: largest step %d\n", jump);
            free(in);
        }
        AELI.release_effect(hm);
        free(buf);
    }

    /* ---- 0x32A: a large change of the curve crossfades from the old filters to the new ones */
    {
        uint32_t lcg_before = lcg;
        enum { CN = 2048 * 24, CT = 2048 * 10 };
        int16_t *xi = (int16_t *)malloc(CN * 4), *x0 = (int16_t *)calloc(CN, 4), *oa = (int16_t *)malloc(CN * 4), *ob = (int16_t *)malloc(CN * 4),
                *os = (int16_t *)malloc(CN * 4);
        int u1[EQE_NB] = { 600, 500, 300, 0, -300, -400, 0, 300, 500, 600 }, u2[EQE_NB] = { -600, -400, 0, 400, 600, 300, 0, -400, -600, -800 };
        eqe_settings st[14];
        for (int i = 0; i < 14; i++) { st[i] = mk(1, -600, 0, i == 0 ? u1 : i == 1 ? u2 : NULL); if (i > 1) st[i].mode = 1; }
        static const int32_t one[12][4] = { { 1, 6000, 1200, 1000 }, { 1, 500000, 1200, 1000 }, { 4, 4000, 0, 707 }, { 4, 10000, 0, 2000 }, { 2, 8000, 1200, 0 },
            { 3, 8000, 1200, 0 }, { 1, 8000, 1200, 1000 }, { 1 | 1 << 4, 8000, 1200, 1000 }, { 1 | 2 << 4, 8000, 1200, 1000 }, { 4, 3000, 0, 707 }, { 4, 20000, 0, 707 }, { 1, 100000, -900, 200 } };
        for (int i = 2; i < 14; i++) { st[i].nx = 1; memcpy(st[i].x[0], one[i - 2], sizeof(one[0])); }
        /* from, to (indexes in st; -1 flat, -2 the EQ's bands off with the rest on, -3 mono bass 120 Hz, -4 width 150 %
         * together with a curve) */
        static const int pairs[][2] = { { 0, 1 }, { 1, 0 }, { 0, -1 }, { -1, 0 }, { 0, 2 }, { 2, 0 }, { 2, 3 }, { 3, 2 }, { 4, -1 }, { -1, 4 }, { 5, -1 }, { 6, 7 }, { 7, 6 },
            { 8, 9 }, { 9, 10 }, { 10, 8 }, { 11, 12 }, { 12, 11 }, { 13, 3 }, { 0, -2 }, { -2, 0 }, { 2, -2 }, { -1, -3 }, { -3, -1 }, { 9, -4 }, { -4, 9 } };
        int worst = 0, n_pairs = (int)(sizeof(pairs) / sizeof(pairs[0]));
        for (int i = 0; i < CN; i++) {
            /* bass, voice and noise, the sides not alike */
            double m = 3000 * sin(2 * EQE_PI * 60 * i / 48000.0) + 2500 * sin(2 * EQE_PI * 1000 * i / 48000.0 + 1);
            xi[2 * i] = (int16_t)(m + (rnd() * 2 - 1) * 2500);
            xi[2 * i + 1] = (int16_t)(m * 0.6 + (rnd() * 2 - 1) * 2500);
        }
        memcpy(x0 + 2 * CT, xi + 2 * CT, (CN - CT) * 4);
        for (int p = 0; p < n_pairs; p++) {
            eqe_settings s2[2];
            for (int e = 0; e < 2; e++) {
                int q = pairs[p][e];
                s2[e] = q >= 0 ? st[q] : q == -4 ? st[0] : mk(q == -2 ? EQE_ON_REST : 1, q == -2 ? 0 : -600, 0, NULL);
                if (q == -3) s2[e].mono_hz = 120;
                if (q == -4) s2[e].width_pct = 150;
            }
            for (int run = 0; run < 3; run++) {
                /* the old settings all along, the new ones from silence at the change, and the change */
                effect_handle_t h3 = make(48000, xi, oa, 2048, 0);
                int32_t rep = 0;
                CHECK(apply(h3, run == 1 ? s2[1] : s2[0]) == 0);
                enable(h3, &rep);
                ((eqe_ctx *)h3)->w = 1.0;
                for (int q = 0; q < CN; q += 2048) {
                    if (run == 2 && q == CT) {
                        CHECK(apply(h3, s2[1]) == 0);
                        CHECK(((eqe_ctx *)h3)->cf == CFADE_LEN);
                    }
                    audio_buffer_t ib = { 2048, { (run == 1 ? x0 : xi) + 2 * q } }, obf = { 2048, { (run == 0 ? oa : run == 1 ? ob : os) + 2 * q } };
                    (*h3)->process(h3, &ib, &obf);
                }
                if (run == 2) CHECK(((eqe_ctx *)h3)->cf == 0 && ((eqe_ctx *)h3)->later == 0);
                AELI.release_effect(h3);
            }
            /* (a mono bass or a width filter that both sides of the change have keeps its state: those are not from silence) */
            int w = 0;
            for (int i = 100; i < CN; i++) {
                double a = i < CT + LA - 1 ? 1.0 : 1.0 - (i - (CT + LA - 1) + 1) / (double)CFADE_LEN;
                if (a < 0) a = 0;
                for (int ch = 0; ch < 2; ch++) {
                    double want = ob[2 * i + ch] + (oa[2 * i + ch] - ob[2 * i + ch]) * a;
                    int d = (int)ceil(fabs(os[2 * i + ch] - want));
                    if (d > w) w = d;
                }
            }
            if (w > 3) printf("  pair %d (%d -> %d): %d\n", p, pairs[p][0], pairs[p][1], w);
            if (w > worst) worst = w;
        }
        printf("large changes (%d kinds): the output is the crossfade of the old settings' sound and the new ones' within %d LSB\n", n_pairs, worst);
        CHECK(worst <= 3);

        /* which changes are ramped (1) and which crossfade (0) */
        struct { eqe_settings a, b; int ramp; } cs[32];
        int nc = 0;
#define CASE(A, B, R) do { cs[nc].a = (A); cs[nc].b = (B); cs[nc].ramp = (R); nc++; } while (0)
        {
            eqe_settings e = mk(1, 0, 1, u1), f = e;
            f.band_cdb[1] += 50; CASE(e, f, 1);
            f = e; f.band_cdb[1] += 900; CASE(e, f, 0);
            f = e; f.preamp_cdb = -1200; CASE(e, f, 1);
            f = e; f.width_pct = 150; CASE(e, f, 1);
            f = e; f.ends = 1; CASE(e, f, 0);
            f = e; f.mono_hz = 80; CASE(e, f, 0);
            f = e; f.loud_lo_cdb = 110; f.loud_lo_hz = 200; CASE(e, f, 1);
            f.loud_lo_cdb = 300; { eqe_settings g = f; g.loud_lo_cdb = 0; CASE(f, g, 0); g = f; g.loud_lo_hz = 100; CASE(f, g, 0); g = f; g.loud_lo_cdb = 600; CASE(f, g, 1); }
            f = e; f.eq_on = EQE_ON_REST; CASE(e, f, 0); CASE(f, e, 0);
            f = e; f.delay_us[0] = 1300; CASE(e, f, 1);
            f = e; f.guard_on = 0; CASE(e, f, 1);
            f = mk(1, 0, 1, NULL); CASE(e, f, 0);
            e = mk(1, 0, 1, NULL); f = e; f.band_cdb[4] = 50; CASE(e, f, 1);
            e = st[2]; f = e; f.x[0][1] = 6180; CASE(e, f, 1);
            f = e; f.x[0][1] = 7000; CASE(e, f, 0);
            f = e; f.x[0][2] = 1000; CASE(e, f, 1);
            f = e; f.x[0][3] = 1300; CASE(e, f, 0);
            f = e; f.x[0][0] = 1 | 1 << 4; CASE(e, f, 0);
            f = e; f.x[0][2] = 800; CASE(e, f, 0); /* 4 dB of gain */
            f = e; f.x[0][2] = -1200; CASE(e, f, 0);
            /* Expert bands in another order, one of them moved a little as well; and one moved too far */
            e = st[2]; e.nx = 3; memcpy(e.x[1], one[3], sizeof(one[3])); memcpy(e.x[2], one[4], sizeof(one[4]));
            f = e; memcpy(f.x[0], e.x[2], 16); memcpy(f.x[1], e.x[0], 16); memcpy(f.x[2], e.x[1], 16); CASE(e, f, 1);
            f.x[1][2] -= 200; CASE(e, f, 1);
            f.x[1][2] -= 200; CASE(e, f, 0);
            f = e; f.nx = 0; CASE(e, f, 0);
            f = e; f.x[0][0] = 2; CASE(e, f, 0);
        }
#undef CASE
        int right = 0;
        for (int q = 0; q < nc; q++) {
            effect_handle_t h3 = make(48000, xi, oa, 2048, 0);
            eqe_ctx *c3 = (eqe_ctx *)h3;
            int32_t rep = 0;
            CHECK(apply(h3, cs[q].a) == 0);
            enable(h3, &rep);
            for (int k = 0; k < 2; k++) {
                audio_buffer_t ib = { 2048, { xi } }, obf = { 2048, { oa } };
                (*h3)->process(h3, &ib, &obf);
            }
            CHECK(apply(h3, cs[q].b) == 0);
            int ramp = c3->cf == 0 && CUR(c3)->ramp_left == RAMP_LEN, fade = c3->cf == CFADE_LEN;
            right += cs[q].ramp ? ramp : fade;
            if (cs[q].ramp ? !ramp : !fade) printf("  change %d: cf %d, ramp_left %d\n", q, c3->cf, CUR(c3)->ramp_left);
            AELI.release_effect(h3);
        }
        printf("changes ramped or crossfaded as they should be: %d of %d\n", right, nc);
        CHECK(right == nc);

        /* Expert bands in another order, moved a little or not at all, again and again: each filter stays with its band
         * (two of them are close to each other), and together they are the settings */
        {
            effect_handle_t h3 = make(48000, xi, oa, 2048, 0);
            eqe_ctx *c3 = (eqe_ctx *)h3;
            int32_t rep = 0;
            eqe_settings e = mk(1, -600, 1, NULL);
            e.mode = 1;
            e.nx = 7;
            static const int32_t b7[7][4] = { { 1, 10000, 600, 1000 }, { 1, 10300, 800, 1000 }, { 1, 10600, -500, 1000 }, { 2, 8000, 400, 0 }, { 1, 200000, 500, 400 },
                { 4, 3000, 0, 707 }, { 3, 900000, -300, 0 } };
            memcpy(e.x, b7, sizeof(b7));
            int who[7] = { 0, 1, 2, 3, 4, 5, 6 }, wrong = 0, steps = 0, moved = 0;
            CHECK(apply(h3, e) == 0);
            enable(h3, &rep);
            audio_buffer_t ib = { 2048, { xi } }, obf = { 2048, { oa } };
            for (int k = 0; k < 2; k++) (*h3)->process(h3, &ib, &obf);
            for (int round = 0; round < 300; round++) {
                for (int j = 6; j > 0; j--) {
                    int i = (int)(rnd() * (j + 1));
                    int32_t tmp[4];
                    memcpy(tmp, e.x[j], 16);
                    memcpy(e.x[j], e.x[i], 16);
                    memcpy(e.x[i], tmp, 16);
                    int w = who[j];
                    who[j] = who[i];
                    who[i] = w;
                }
                /* every third time one band moves as well (one that has no other near it) */
                int still = round % 3; /* 0: one moved, 1: the two close ones both moved, 2: none */
                for (int j = 0; j < 7; j++)
                    if (still == 1 && who[j] < 2) e.x[j][2] += round % 2 ? 50 : -50;
                for (int j = 0; j < 7 && !still; j++)
                    if (who[j] == 4) { e.x[j][1] += round % 2 ? 3000 : -3000; e.x[j][2] += round % 2 ? 50 : -50; moved++; }
                coefs_t before[7];
                for (int j = 0; j < 7; j++) before[j] = CUR(c3)->band[j].tgt;
                CHECK(apply(h3, e) == 0);
                if (c3->cf != 0 || CUR(c3)->ramp_left != RAMP_LEN) wrong++;
                int changed = 0;
                for (int j = 0; j < 7; j++) changed += !same_coefs(&before[j], &CUR(c3)->band[j].tgt);
                if (changed != (still == 0 ? 1 : still == 1 ? 2 : 0)) wrong++;
                for (int f = 0; f < 5; f++) {
                    static const double at[5] = { 35, 80, 104, 2000, 9000 };
                    double want = 0;
                    for (int j = 0; j < 7; j++) { coefs_t q = xband_coefs(e.x[j], 48000); want += coefs_db(&q, at[f], 48000); }
                    if (fabs(resp_at(c3, at[f]) - want) > 1e-6) wrong++;
                }
                (*h3)->process(h3, &ib, &obf);
                steps++;
            }
            printf("Expert bands re-sorted %d times (%d with one of them moved): the wrong filter changed, or the wrong curve: %d times\n", steps, moved, wrong);
            CHECK(wrong == 0 && moved == 100);
            AELI.release_effect(h3);
        }

        /* a narrow bass band keeps ringing through a change of another band, also when it moves in the row: a 45 Hz
         * tone's level, 20 ms at a time, stays where it is (on silence it would need 0.2 s to come up) */
        {
            double lowest = 99, highest = -99;
            for (int kind = 0; kind < 6; kind++) {
                eqe_settings e = mk(1, -1200, 0, NULL), f;
                e.mode = 1;
                e.nx = 2;
                static const int32_t nb1[4] = { 1, 4500, 1200, 150 }, hi1[4] = { 1, 400000, -600, 1000 }, hi2[4] = { 1, 900000, 600, 1000 };
                memcpy(e.x[0], hi1, sizeof(hi1));
                memcpy(e.x[1], nb1, sizeof(nb1));
                f = e;
                if (kind == 0) { f.nx = 1; memcpy(f.x[0], nb1, sizeof(nb1)); }
                if (kind == 1) memcpy(f.x[0], hi2, sizeof(hi2));
                if (kind == 2) { f.nx = 3; memcpy(f.x[0], nb1, sizeof(nb1)); memcpy(f.x[1], hi1, sizeof(hi1)); memcpy(f.x[2], hi2, sizeof(hi2)); }
                if (kind == 3) f.mono_hz = 120; /* (from left and right to mid and side) */
                if (kind == 4) e.mono_hz = 120; /* (and back) */
                if (kind == 5) { e.width_pct = 50; f = e; memcpy(f.x[0], hi2, sizeof(hi2)); } /* (mid and side all along) */
                effect_handle_t h3 = make(48000, xi, oa, 2048, 0);
                int32_t rep = 0;
                CHECK(apply(h3, e) == 0);
                enable(h3, &rep);
                for (int i = 0; i < CN; i++) {
                    /* (more on the left, so that the side is not silent) */
                    x0[2 * i] = (int16_t)lrint(4000 * sin(2 * EQE_PI * 45 * i / 48000.0));
                    x0[2 * i + 1] = (int16_t)lrint(1500 * sin(2 * EQE_PI * 45 * i / 48000.0));
                }
                for (int q = 0; q < CN; q += 2048) {
                    if (q == CT) { CHECK(apply(h3, f) == 0 && ((eqe_ctx *)h3)->cf == CFADE_LEN); }
                    audio_buffer_t ib = { 2048, { x0 + 2 * q } }, obf = { 2048, { os + 2 * q } };
                    (*h3)->process(h3, &ib, &obf);
                }
                for (int ch = 0; ch < 2 && kind != 3 && kind != 4; ch++) {
                    double ref = 0;
                    for (int i = CT - 3200; i + 3200 < CT + 14000; i += 480) {
                        double s = 0; /* 3 cycles */
                        for (int k = 0; k < 3200; k++) s += (double)os[2 * (i + k) + ch] * os[2 * (i + k) + ch];
                        double lv = 10 * log10(s);
                        if (i == CT - 3200) ref = lv;
                        if (lv - ref < lowest) lowest = lv - ref;
                        if (lv - ref > highest) highest = lv - ref;
                    }
                }
                AELI.release_effect(h3);
            }
            /* the states copied between the lanes (left and right, mid and side) are the same sound: a band right after
             * the copy rings on as it did: 200 samples, silence coming in, each way */
            {
                int worst_copy = 0;
                for (int to_ms = 0; to_ms < 2; to_ms++) {
                    eqe_settings e = mk(1, 0, 0, NULL), f;
                    e.mode = 1;
                    e.nx = 1;
                    static const int32_t nb1[4] = { 1, 20000, 1200, 200 };
                    memcpy(e.x[0], nb1, sizeof(nb1));
                    f = e;
                    if (to_ms) f.width_pct = 150;
                    else e.width_pct = 150;
                    effect_handle_t h3 = make(48000, xi, oa, 2048, 0);
                    eqe_ctx *c3 = (eqe_ctx *)h3;
                    int32_t rep = 0;
                    CHECK(apply(h3, e) == 0);
                    enable(h3, &rep);
                    for (int q = 0; q < CT; q += 2048) {
                        audio_buffer_t ib = { 2048, { xi + 2 * q } }, obf = { 2048, { os } };
                        (*h3)->process(h3, &ib, &obf);
                    }
                    chain_t was = *CUR(c3), now;
                    c3->set = f;
                    memset(&now, 0, sizeof(now));
                    chain_make(c3, &now, 1, &was);
                    CHECK(was.ms == !to_ms && now.ms == to_ms);
                    for (int lr = 0; lr < 2; lr++) {
                        /* the state of one output channel, from either form */
                        double wz1 = was.ms ? was.band[0].z1[0] + (lr ? -1 : 1) * was.band[0].z1[1] : was.band[0].z1[lr];
                        double wz2 = was.ms ? was.band[0].z2[0] + (lr ? -1 : 1) * was.band[0].z2[1] : was.band[0].z2[lr];
                        double nz1 = now.ms ? now.band[0].z1[0] + (lr ? -1 : 1) * now.band[0].z1[1] : now.band[0].z1[lr];
                        double nz2 = now.ms ? now.band[0].z2[0] + (lr ? -1 : 1) * now.band[0].z2[1] : now.band[0].z2[lr];
                        if (fabs(wz1) < 1e-6 || fabs(wz2) < 1e-6 || fabs(wz1 - nz1) > 1e-12 || fabs(wz2 - nz2) > 1e-12) worst_copy++;
                    }
                    AELI.release_effect(h3);
                }
                CHECK(worst_copy == 0);
            }
            printf("a narrow 45 Hz band (+12 dB, 0.15 octave) through changes of other bands: its tone's level %.2f .. %+.2f dB\n", lowest, highest);
            CHECK(lowest > -0.5 && highest < 0.5);
        }

        /* changes in the middle of a crossfade: the newest is taken when it ends; several before one buffer make one
         * crossfade; off in the middle goes dry, and on again plays the newest; a small one is ramped at once */
        {
            effect_handle_t h3 = make(48000, xi, oa, 2048, 0);
            eqe_ctx *c3 = (eqe_ctx *)h3;
            int32_t rep = 0;
            CHECK(apply(h3, st[0]) == 0);
            enable(h3, &rep);
            audio_buffer_t ib = { 512, { xi } }, obf = { 512, { oa } };
#define RUN(n) for (int k = 0; k < (n); k++) { ib.frameCount = obf.frameCount = 512; (*h3)->process(h3, &ib, &obf); }
            RUN(8);
            CHECK(apply(h3, st[1]) == 0 && apply(h3, st[2]) == 0 && apply(h3, st[3]) == 0);
            CHECK(c3->cf == CFADE_LEN && c3->later == 0 && CUR(c3)->set.x[0][1] == 500000 && c3->chain[c3->cx ^ 1].set.mode == 0);
            RUN(1);
            CHECK(c3->cf == CFADE_LEN - 512);
            CHECK(apply(h3, st[2]) == 0 && apply(h3, st[5]) == 0);
            CHECK(c3->cf == CFADE_LEN - 512 && c3->later == 1 && CUR(c3)->set.x[0][1] == 500000);
            RUN(3);
            CHECK(c3->cf == 0 && c3->later == 1);
            RUN(1);
            CHECK(c3->cf == CFADE_LEN - 512 && c3->later == 0 && CUR(c3)->set.x[0][1] == 10000);
            eqe_settings s3 = st[5];
            s3.x[0][1] = 10100; /* a small change in the middle of it */
            CHECK(apply(h3, s3) == 0 && c3->later == 0 && CUR(c3)->ramp_left == RAMP_LEN && c3->cf == CFADE_LEN - 512);
            CHECK(apply(h3, st[0]) == 0 && c3->later == 1);
            CHECK(apply(h3, s3) == 0 && c3->later == 0); /* back to what it goes to: nothing waits */
            CHECK(apply(h3, st[1]) == 0 && c3->later == 1);
            s3 = st[1];
            s3.eq_on = 0;
            CHECK(apply(h3, s3) == 0 && c3->later == 0 && c3->w_tgt == 0.0);
            RUN(12);
            CHECK(!c3->processing && c3->cf == 0);
            s3.eq_on = 1;
            CHECK(apply(h3, s3) == 0 && c3->cf == 0 && CUR(c3)->set.mode == 0);
            RUN(1);
            CHECK(c3->processing && c3->cf == 0 && CUR(c3)->ramp_left == 0);
            RUN(8);
            for (int b = 0; b < EQE_NB; b++) CHECK(!is_identity(&CUR(c3)->band[b].tgt) || c3->gains[b] == 0.0);
            /* on again before it was dry, with another curve */
            s3.eq_on = 0;
            CHECK(apply(h3, s3) == 0);
            RUN(1);
            CHECK(c3->processing && c3->w > 0.0 && c3->w < 1.0);
            CHECK(apply(h3, st[2]) == 0 && c3->cf == CFADE_LEN && c3->w_tgt == 1.0);
            RUN(5);
            CHECK(c3->cf == 0 && c3->w == 1.0 && CUR(c3)->set.mode == 1);
#undef RUN
            AELI.release_effect(h3);
        }
        free(xi);
        free(x0);
        free(oa);
        free(ob);
        free(os);
        lcg = lcg_before;
    }

    /* ---- 0x32A: Android turns the filter on or off while music plays: a fade from and to the input as it came */
    {
        uint32_t lcg_before = lcg;
        enum { EN = 48000 * 2, EB = 2048 };
        int16_t *xi = (int16_t *)malloc(EN * 4), *xo = (int16_t *)malloc(EN * 4);
        int curve[EQE_NB] = { 1200, 900, 600, 0, 0, 0, 0, 0, 300, 600 };
        int worst = 0, own = 0, raw_bad = 0, enodata = 0;
        for (int kind = 0; kind < 6; kind++) {
            effect_handle_t h3 = make(48000, xo, xo, EB, 0);
            eqe_ctx *c3 = (eqe_ctx *)h3;
            int32_t rep = 99;
            eqe_settings s = kind == 0 ? mk(1, 0, 1, NULL) : kind == 1 ? mk(0, 0, 1, curve) : mk(1, -900, 1, curve);
            if (kind == 3) s.delay_us[0] = 2000;
            CHECK(apply(h3, s) == 0);
            for (int i = 0; i < EN; i++) xi[2 * i] = xi[2 * i + 1] = (int16_t)lrint(5000 * sin(2 * EQE_PI * 200 * i / 48000.0 + kind));
            memcpy(xo, xi, EN * 4);
            int on_at = EB * 5, off_at = EB * 20, on = 0, stopped = -1, back_at = kind == 4 ? EB * 20 + 1024 : kind == 5 ? EB * 21 : -1;
            for (int q = 0; q < EN;) {
                int n = kind == 4 && q >= EB * 20 ? 1024 : EB;
                if (n > EN - q) n = EN - q;
                if (q == on_at) { CHECK(cmd_int(h3, EFFECT_CMD_ENABLE, 0, NULL, &rep) == 0 && rep == 0); on = 1; CHECK(c3->edge == EDGE_FROM && c3->edge_to == EDGE_LEN); }
                if (q == off_at) {
                    CHECK(cmd_int(h3, EFFECT_CMD_DISABLE, 0, NULL, &rep) == 0 && rep == 0);
                    int32_t v[EQE_STATS_COUNT];
                    uint32_t got = 0;
                    CHECK(get_param(h3, EQE_PARAM_STATS, v, sizeof(v), &got) == 0 && v[14] == 0 && c3->stopping);
                }
                if (q == back_at) {
                    /* Android 4.4: STOPPED -> RESTART: a reset, then on again (in the middle of the fade, or after it) */
                    CHECK(cmd_int(h3, EFFECT_CMD_RESET, 0, NULL, &rep) == 0);
                    CHECK(cmd_int(h3, EFFECT_CMD_ENABLE, 0, NULL, &rep) == 0 && c3->enabled && !c3->stopping);
                    if (kind == 4) CHECK(c3->edge > 0 && c3->edge < EDGE_LEN);
                    stopped = -1;
                }
                audio_buffer_t b = { (size_t)n, { xo + 2 * q } };
                int rr = on && stopped < 0 ? (*h3)->process(h3, &b, &b) : 0;
                if (rr == -ENODATA) { enodata++; stopped = q; CHECK(!c3->enabled && !c3->stopping); }
                else CHECK(rr == 0);
                q += n;
            }
            for (int ch = 0; ch < 2; ch++)
                for (int i = 2; i < EN; i++) {
                    int d2 = abs(xo[2 * i + ch] - 2 * xo[2 * (i - 1) + ch] + xo[2 * (i - 2) + ch]);
                    int o2 = abs(xi[2 * i + ch] - 2 * xi[2 * (i - 1) + ch] + xi[2 * (i - 2) + ch]);
                    if (d2 > worst) worst = d2;
                    if (o2 > own) own = o2;
                }
            for (int i = 0; i < on_at; i++) raw_bad += xo[2 * i] != xi[2 * i];
            if (kind < 4)
                for (int i = off_at + EDGE_LEN; i < EN; i++) raw_bad += xo[2 * i] != xi[2 * i] || xo[2 * i + 1] != xi[2 * i + 1];
            if (kind < 4) CHECK(stopped == off_at + EB);
            else CHECK(stopped == -1 && c3->enabled && c3->edge == EDGE_LEN);
            AELI.release_effect(h3);
        }
        printf("the filter turned on and off while a 200 Hz tone plays (6 ways): largest second difference %d (the tone's own %d); the input before and after "
               "bit for bit: %s; answered no data %d times\n", worst, own, raw_bad ? "NO" : "yes", enodata);
        CHECK(worst <= 4 * own && raw_bad == 0 && enodata == 4);

        /* off with nothing playing: at once; and the fade in does not run on after a pause */
        {
            effect_handle_t h3 = make(48000, xo, xo, EB, 0);
            eqe_ctx *c3 = (eqe_ctx *)h3;
            int32_t rep = 99;
            CHECK(apply(h3, mk(1, 0, 1, curve)) == 0);
            CHECK(cmd_int(h3, EFFECT_CMD_ENABLE, 0, NULL, &rep) == 0);
            CHECK(cmd_int(h3, EFFECT_CMD_DISABLE, 0, NULL, &rep) == 0 && !c3->enabled && !c3->stopping);
            audio_buffer_t b = { EB, { xo } };
            CHECK((*h3)->process(h3, &b, &b) == -ENODATA);
            CHECK(cmd_int(h3, EFFECT_CMD_ENABLE, 0, NULL, &rep) == 0);
            for (int k = 0; k < 2; k++) CHECK((*h3)->process(h3, &b, &b) == 0);
            CHECK(c3->edge == EDGE_LEN);
            /* stopped and moved to an output at another rate: off, and a fresh start there */
            CHECK(cmd_int(h3, EFFECT_CMD_DISABLE, 0, NULL, &rep) == 0 && c3->stopping);
            effect_config_t cfg = c3->config;
            cfg.inputCfg.samplingRate = cfg.outputCfg.samplingRate = 44100;
            CHECK(cmd_int(h3, EFFECT_CMD_SET_CONFIG, sizeof(cfg), &cfg, &rep) == 0 && rep == 0 && !c3->enabled && !c3->stopping);
            CHECK(cmd_int(h3, EFFECT_CMD_ENABLE, 0, NULL, &rep) == 0 && c3->edge == EDGE_FROM && c3->w == 0.0);
            for (int k = 0; k < 2; k++) CHECK((*h3)->process(h3, &b, &b) == 0);
            CHECK(c3->edge == EDGE_LEN);
            /* a pause in the middle of the fade out: off at the next buffer */
            CHECK(cmd_int(h3, EFFECT_CMD_DISABLE, 0, NULL, &rep) == 0 && c3->stopping);
            c3->last_call_ns -= 600000000LL;
            CHECK((*h3)->process(h3, &b, &b) == -ENODATA && !c3->enabled);
            /* on again long after the last buffer: the fade in, not "audio resumed after a pause" */
            c3->last_call_ns -= 600000000LL;
            CHECK(cmd_int(h3, EFFECT_CMD_ENABLE, 0, NULL, &rep) == 0);
            b.frameCount = 100;
            CHECK((*h3)->process(h3, &b, &b) == 0 && c3->edge == EDGE_FROM + 100);
            b.frameCount = EB;
            for (int k = 0; k < 2; k++) CHECK((*h3)->process(h3, &b, &b) == 0);
            /* stopped, moved to another output at the same rate, on: nothing from the old output comes out */
            for (int i = 0; i < 2 * EB; i++) xo[i] = 20000;
            for (int k = 0; k < 3; k++) { for (int i = 0; i < 2 * EB; i++) xo[i] = 20000; CHECK((*h3)->process(h3, &b, &b) == 0); }
            CHECK(cmd_int(h3, EFFECT_CMD_DISABLE, 0, NULL, &rep) == 0 && c3->stopping);
            cfg = c3->config;
            CHECK(cmd_int(h3, EFFECT_CMD_SET_CONFIG, sizeof(cfg), &cfg, &rep) == 0 && rep == 0 && !c3->enabled && !c3->stopping);
            CHECK(cmd_int(h3, EFFECT_CMD_ENABLE, 0, NULL, &rep) == 0);
            int left_over = 0;
            for (int k = 0; k < 3; k++) {
                memset(xo, 0, EB * 4);
                CHECK((*h3)->process(h3, &b, &b) == 0);
                for (int i = 0; i < 2 * EB; i++) left_over |= xo[i] != 0;
            }
            CHECK(!left_over);
            AELI.release_effect(h3);
            /* an output that adds to what is there (separate buffers): no fade, and what was there stays */
            h3 = make(48000, xi, xo, EB, 1);
            c3 = (eqe_ctx *)h3;
            CHECK(apply(h3, mk(0, 0, 1, NULL)) == 0);
            CHECK(cmd_int(h3, EFFECT_CMD_ENABLE, 0, NULL, &rep) == 0);
            for (int i = 0; i < 2 * EB; i++) { xi[i] = (int16_t)(i & 1023); xo[i] = 700; }
            audio_buffer_t bi = { EB, { xi } }, bo = { EB, { xo } };
            CHECK((*h3)->process(h3, &bi, &bo) == 0 && c3->edge == EDGE_LEN);
            int lost = 0;
            for (int i = 0; i < EB; i++)
                for (int ch = 0; ch < 2; ch++) lost += xo[2 * i + ch] != 700 + (i < LA - 1 ? 0 : xi[2 * (i - LA + 1) + ch]);
            CHECK(lost == 0);
            AELI.release_effect(h3);
        }
        free(xi);
        free(xo);
        lcg = lcg_before;
    }

    CHECK(AELI.release_effect(NULL) == -EINVAL);
    free(mix);
    free(ref);
    if (fails) {
        fprintf(stderr, "%d check(s) failed\n", fails);
        return 1;
    }
    printf("all host tests passed\n");
    return 0;
}
