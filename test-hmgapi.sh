#!/bin/sh
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
M="$HERE/eq-engine"
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
R="$T/root"
. "${HMGAPI_SDK:?set HMGAPI_SDK}/test/lib.sh"

mkdir -p "$R/system" "$R/data/hmgapi/settings"
printf 'ro.board.platform=tcc803x\n' > "$R/props.txt"

# 1. Verify icons, APK contents, tmpfs paths in compiled DEX & ELF
for ic in icon.png icon_night.png icon_disabled.png icon_disabled_night.png; do
    check "eq-engine launcher tile $ic exists" yes "$(test -f "$M/icons/$ic" && echo yes || echo no)"
done
DEX_STRINGS=$(unzip -p "$M/app/EQEngine.apk" classes.dex | strings)
has "EQEngine.apk embeds version 0.8.5" "0.8.5" "$DEX_STRINGS"
has "EQEngine.apk includes VolumeWatch loudness listener" "VolumeWatch" "$DEX_STRINGS"
has "EQEngine.apk uses tmpfs /dev/eqengine/cpw/live.bin" "/dev/eqengine/cpw/live.bin" "$DEX_STRINGS"
has "EQEngine.apk uses tmpfs /dev/eqengine/share/cp_eq.bin" "/dev/eqengine/share/cp_eq.bin" "$DEX_STRINGS"
has "EQEngine.apk reads tmpfs /dev/eqengine/resampler.log" "/dev/eqengine/resampler.log" "$DEX_STRINGS"
CPW_STRINGS=$(strings "$M/lib/eqe_cpwatch.so")
has "eqe_cpwatch.so uses tmpfs /dev/eqengine/cpw" "/dev/eqengine/cpw" "$CPW_STRINGS"
has "eqe_cpwatch.so uses tmpfs /dev/eqengine/share/cp_eq.bin" "/dev/eqengine/share/cp_eq.bin" "$CPW_STRINGS"

# 2. HMG-API Engine plan / apply / remove verification
install_mod "$M"
eng plan
check "eq-engine plan succeeds" 0 "$rc"
has "plan lists EQEngine.apk" "com.eqengine.app (app/EQEngine.apk)" "$out"
has "plan lists boot service at boot" "service  eq-engine/boot as root, at boot" "$out"
check "plan has zero problems" no "$(echo "$out" | grep -q '^problem ' && echo yes || echo no)"

eng apply
check "eq-engine apply succeeds" 0 "$rc"
has "eq-engine in public state.json" '"eq-engine"' "$(cat "$R/data/hmgapi/public/state.json")"
has "EQENGINE USB folder registered" "eq-engine EQENGINE" "$(cat "$R/data/hmgapi/state/usb.txt")"
has "EQENGINE_CURVES USB folder registered" "eq-engine EQENGINE_CURVES" "$(cat "$R/data/hmgapi/state/usb.txt")"
has "vehicle readings power & doors.closed registered" "power" "$(cat "$R/data/hmgapi/state/vehicle.txt")"
has "vehicle reading doors.closed registered" "doors.closed" "$(cat "$R/data/hmgapi/state/vehicle.txt")"
has "boot service scheduled in services.txt" "eq-engine boot root boot yes script bin/boot.sh" "$(cat "$R/data/hmgapi/state/services.txt")"

# 3. Verify silent parked wake dormancy (both doors closed and door-open/faststart while ign=0),
#    immediate startup on power=on, logcat cap, hmgapid act.sh on, SIGTERM unmount,
#    zero-fork build.prop + verified_fw + LivePatch symlink-farm fast-path mount, and safe non-killing late_list fallback
SROOT="$T/sim"
mkdir -p "$SROOT/system/etc" "$SROOT/vendor/etc" "$SROOT/data/eqengine/lib" "$SROOT/data/eqengine/conf" \
         "$SROOT/data/eqengine/bin" "$SROOT/dev" "$SROOT/proc/sys/kernel/random" "$SROOT/proc/net" "$T/stubs"
cp "$HERE/car-files/audio_effects.conf" "$SROOT/system/etc/audio_effects.conf"
cp "$M/conf/audio_effects.conf" "$SROOT/data/eqengine/conf/audio_effects.conf"
cp "$M/lib/libeqengine.so" "$SROOT/data/eqengine/lib/libeqengine.so"
cp "$M/bin/act.sh" "$SROOT/data/eqengine/bin/act.sh"
echo "5.00 2.00" > "$SROOT/proc/uptime"
echo "boot-suite-1" > "$SROOT/proc/sys/kernel/random/boot_id"
echo "/dev/block/system /system ext4 ro 0 0" > "$SROOT/proc/mounts"
echo 200 > "$T/mspid"
mkdir -p "$SROOT/proc/200"
echo "200 (mediaserver) S 1 200 0 0 -1 4194560 100 0 0 0 10 5 0 0 20 0 9 0 280 30000000 2000 4294967295" > "$SROOT/proc/200/stat"
echo "b6f00000-b6f10000 r-xp 00000000 b3:19 11 /data/eqengine/lib/libeqengine.so" > "$SROOT/proc/200/maps"
echo 1 > "$T/boot_completed"

cat > "$T/stubs/md5" <<EOF
#!/bin/sh
echo "md5 \$1" >> "$T/md5.log"
md5sum "\$1"
EOF
cat > "$T/stubs/mount" <<EOF
#!/bin/sh
n=0; [ -f "$T/md5.log" ] && n=\$(wc -l < "$T/md5.log" | tr -d ' ')
act_present=no; [ -x "$SROOT/data/eqengine/bin/act.sh" ] && act_present=yes
echo "mount_md5_before=\$n act_before=\$act_present target=\$4" >> "$T/mount_fast.log"
cp "\$4" "\$4.orig" && cp "\$3" "\$4" && echo "none \$4 none rw 0 0" >> "$SROOT/proc/mounts"
EOF
cat > "$T/stubs/umount" <<EOF
#!/bin/sh
[ -f "\$1.orig" ] && cp "\$1.orig" "\$1" && rm -f "\$1.orig"
grep -v " \$1 " "$SROOT/proc/mounts" > "$SROOT/proc/mounts.tmp" || true
mv "$SROOT/proc/mounts.tmp" "$SROOT/proc/mounts"
EOF
cat > "$T/stubs/ps" <<EOF
#!/bin/sh
echo "USER PID PPID VSIZE RSS WCHAN PC S NAME"
mp=\$(cat "$T/mspid" 2>/dev/null)
[ -n "\$mp" ] && [ -d "$SROOT/proc/\$mp" ] && echo "media \$mp 1 33148 9784 ffffffff b6ea0870 S /system/bin/mediaserver"
exit 0
EOF
cat > "$T/stubs/getprop" <<EOF
#!/bin/sh
[ "\$1" = "sys.boot_completed" ] && cat "$T/boot_completed" 2>/dev/null
exit 0
EOF
cat > "$T/stubs/setprop" <<EOF
#!/bin/sh
echo "\$1=\$2" >> "$T/setprop.log"
EOF
cat > "$T/stubs/am" <<EOF
#!/bin/sh
read u _ < "$SROOT/proc/uptime"
echo "\${u%%.*} \$*" >> "$T/am.log"
echo "Starting service: Intent { cmp=\$3 }"
EOF
cat > "$T/stubs/logcat" <<EOF
#!/bin/sh
echo "\$*" >> "$T/logcat.log"
mkdir -p "$SROOT/proc/\$\$"
printf 'logcat\000' > "$SROOT/proc/\$\$/cmdline"
exec /bin/sleep 60
EOF
cat > "$T/stubs/keeper" <<EOF
#!/bin/sh
read u _ < "$SROOT/proc/uptime"
echo "\${u%%.*} keeper" >> "$T/keeper.log"
mkdir -p "$SROOT/proc/\$\$"
printf 'sh\000act.sh\000keep\000' > "$SROOT/proc/\$\$/cmdline"
EOF
cat > "$T/stubs/hmgapid" <<EOF
#!/bin/sh
echo "hmgapid \$*" >> "$T/hmgapid.log"
if [ "\$1" = "vehicle" ]; then
    cat "$T/veh.txt" 2>/dev/null
fi
EOF
cat > "$T/stubs/sleep" <<EOF
#!/bin/sh
read u r < "$SROOT/proc/uptime"; u=\${u%%.*}; echo "\$((u + \$1)).00 2.00" > "$SROOT/proc/uptime"
/bin/sleep 0.02
EOF
chmod +x "$T/stubs/"*

# 3a. Silent parked wake (power=delay_mode, even with doors.closed=0 and .hmgapi-proj-faststart present!):
#     overlay mounted, but ZERO EqService, ZERO keeper, ZERO logcat while ign=0 and PCM idle!
: > "$SROOT/dev/.hmgapi-proj-faststart"
printf 'power delay_mode\ndoors.closed 0\n' > "$T/veh.txt"
PATH="$T/stubs:/usr/bin:/bin" EQE_TEST_ROOT="$SROOT" EQE_PROC="$SROOT/proc" \
    EQE_RAM_DIR="$SROOT/dev/eqengine" EQE_HMGAPID="$T/stubs/hmgapid" \
    EQE_CAP_MAX=6 EQE_GOOD_AFTER=10 EQE_KEEP_CMD="$T/stubs/keeper" \
    sh "$M/bin/boot.sh" >/dev/null 2>&1 &
BPID=$!

i=0
while [ $i -lt 50 ] && ! grep -q "silent parked wake detected" "$SROOT/data/eqengine/state/events.log" 2>/dev/null; do
    /bin/sleep 0.02
    i=$((i + 1))
done
has "silent parked wake logged dormancy" "silent parked wake detected" "$(cat "$SROOT/data/eqengine/state/events.log")"
has "boot.sh wrote version=0.8.5 in status" "version=0.8.5" "$(cat "$SROOT/data/eqengine/state/status")"
check "silent parked wake did NOT start EqService" "no" "$(test -f "$T/am.log" && echo yes || echo no)"
check "silent parked wake did NOT start 48 kHz keeper" "no" "$(test -f "$T/keeper.log" && echo yes || echo no)"
check "silent parked wake did NOT start logcat" "no" "$(test -f "$T/logcat.log" && echo yes || echo no)"
rm -f "$SROOT/dev/.hmgapi-proj-faststart"

# 3b. Transition to power=on at uptime ~6s -> starts EqService & 48 kHz keeper immediately (no 12s runway delay)!
echo "6.00 2.00" > "$SROOT/proc/uptime"
printf 'power on\ndoors.closed 1\n' > "$T/veh.txt"
i=0
while [ $i -lt 80 ] && ! grep -q "Android has started; starting the EQ service" "$SROOT/data/eqengine/state/events.log" 2>/dev/null; do
    /bin/sleep 0.03
    i=$((i + 1))
done
check "no cold-boot runway deferral logged" "no" "$(grep -q 'deferring EqService' "$SROOT/data/eqengine/state/events.log" && echo yes || echo no)"
has "EqService started immediately on power=on" "startservice -n com.eqengine.app/.EqService" "$(cat "$T/am.log")"
has "48 kHz keeper started immediately on power=on" "keeper" "$(cat "$T/keeper.log")"

# 3b2. Simulate door-open/ADM -> START when SVC_STARTED=1 already at uptime < 60s: RESUME_KICK restarts keeper immediately!
printf 'power delay_mode\ndoors.closed 0\n' > "$T/veh.txt"
i=0
while [ $i -lt 40 ] && [ -f "$SROOT/data/eqengine/state/keep.pid" ]; do
    /bin/sleep 0.02
    i=$((i + 1))
done
check "delay_mode stopped keeper" "no" "$(test -f "$SROOT/data/eqengine/state/keep.pid" && echo yes || echo no)"
rm -f "$T/keeper.log"
echo "18.00 2.00" > "$SROOT/proc/uptime"
printf 'power on\ndoors.closed 1\n' > "$T/veh.txt"
i=0
while [ $i -lt 40 ] && [ ! -f "$T/keeper.log" ]; do
    /bin/sleep 0.02
    i=$((i + 1))
done
has "RESUME_KICK restarted 48 kHz keeper immediately at <60s uptime without waiting for watchdog" "keeper" "$(cat "$T/keeper.log" 2>/dev/null)"

# Wait for 6s CAP_MAX auto-stop of resampler.log logcat capture
i=0
while [ $i -lt 60 ] && [ -f "$SROOT/dev/eqengine/resampler.pid" ]; do
    /bin/sleep 0.03
    i=$((i + 1))
done
check "resampler.log logcat capture auto-stopped at CAP_MAX" "no" "$(test -f "$SROOT/dev/eqengine/resampler.pid" && echo yes || echo no)"

# 3c. Service restart SIGTERM (mod still enabled) keeps overlay mounted; mod-disable SIGTERM unmounts!
kill -TERM "$BPID"
wait "$BPID" 2>/dev/null || true
check "SIGTERM while enabled keeps audio_effects.conf overlay in place" \
    "69613834029b0e891c927e5843077c0d" \
    "$(md5sum "$SROOT/system/etc/audio_effects.conf" | cut -d' ' -f1)"

PATH="$T/stubs:/usr/bin:/bin" EQE_TEST_ROOT="$SROOT" EQE_PROC="$SROOT/proc" \
    EQE_RAM_DIR="$SROOT/dev/eqengine" EQE_HMGAPID="$T/stubs/hmgapid" \
    EQE_CAP_MAX=6 EQE_GOOD_AFTER=10 EQE_KEEP_CMD="$T/stubs/keeper" \
    sh "$M/bin/boot.sh" >/dev/null 2>&1 &
BPID=$!
/bin/sleep 0.1
: > "$SROOT/mod_disabled"
kill -TERM "$BPID"
wait "$BPID" 2>/dev/null || true
check "SIGTERM on mod disable unmounted audio_effects.conf back to stock" \
    "4d98c1b38bd1d9eaf929d9b616c0d118" \
    "$(md5sum "$SROOT/system/etc/audio_effects.conf" | cut -d' ' -f1)"
has "SIGTERM trap reset af.resampler.quality=0" "af.resampler.quality=0" "$(cat "$T/setprop.log")"
has "SIGTERM trap wrote state=off" "state=off" "$(cat "$SROOT/data/eqengine/state/status")"
rm -f "$SROOT/mod_disabled" "$SROOT/data/eqengine/state/disabled" "$SROOT/data/eqengine/state/strikes" "$SROOT/data/eqengine/state/lastboot"

# 3d. Verify act.sh on invokes hmgapid service-restart eq-engine boot
echo "state=applied" > "$SROOT/data/eqengine/state/status"
PATH="$T/stubs:/usr/bin:/bin" EQE_TEST_ROOT="$SROOT" EQE_HMGAPID="$T/stubs/hmgapid" \
    sh "$M/bin/act.sh" on >/dev/null
has "act.sh on restarted eq-engine boot via hmgapid" "hmgapid service-restart eq-engine boot" "$(cat "$T/hmgapid.log")"

# 3e. Verify zero-fork build.prop + verified_fw fast-path mount (including LivePatch symlink farm + 0.8.4->0.8.5 post-update Boot #1!) & OTA firmware-change refusal
printf 'ro.build.fingerprint=Hyundai/NEEV23/260507\nro.build.version.incremental=260507\n' > "$SROOT/system/build.prop"
cp "$M/lib/mod_stamp" "$SROOT/data/eqengine/state/mod_stamp"
echo "3.10 1.00" > "$SROOT/proc/uptime"
echo "boot-fw-1" > "$SROOT/proc/sys/kernel/random/boot_id"
rm -f "$T/md5.log" "$T/mount_fast.log" "$SROOT/data/eqengine/state/verified_fw" "$SROOT/data/eqengine/state/events.log"
PATH="$T/stubs:/usr/bin:/bin" EQE_TEST_ROOT="$SROOT" EQE_PROC="$SROOT/proc" \
    EQE_RAM_DIR="$SROOT/dev/eqengine" EQE_HMGAPID="$T/stubs/hmgapid" \
    EQE_CAP_MAX=6 EQE_GOOD_AFTER=5 EQE_KEEP_CMD="$T/stubs/keeper" \
    sh "$M/bin/boot.sh" >/dev/null 2>&1 &
BPID=$!
i=0
while [ $i -lt 60 ] && ! grep -q "confirmed good" "$SROOT/data/eqengine/state/events.log" 2>/dev/null; do
    /bin/sleep 0.02
    i=$((i + 1))
done
kill -TERM "$BPID" 2>/dev/null || true
wait "$BPID" 2>/dev/null || true
check "first boot recorded verified_fw stamp" "yes" "$(test -s "$SROOT/data/eqengine/state/verified_fw" && echo yes || echo no)"
has "first boot ran 2 pre-mount md5 checks" "mount_md5_before=2" "$(cat "$T/mount_fast.log")"

"$T/stubs/umount" "$SROOT/system/etc/audio_effects.conf"
mkdir -p "$SROOT/stock-farm/etc"
mv "$SROOT/system/etc/audio_effects.conf" "$SROOT/stock-farm/etc/audio_effects.conf"
ln -s "$SROOT/stock-farm/etc/audio_effects.conf" "$SROOT/system/etc/audio_effects.conf"
# Simulate Boot #1 right after upgrading from 0.8.4 (legacy verified_fw stamp + missing act.sh before mount):
echo "0.8.4-oldstamp" > "$SROOT/data/eqengine/state/mod_stamp"
echo "Hyundai/NEEV23/260507|260507:0.8.4-oldstamp" > "$SROOT/data/eqengine/state/verified_fw"
rm -f "$SROOT/data/eqengine/bin/act.sh" "$T/md5.log" "$T/mount_fast.log" "$SROOT/data/eqengine/state/events.log"
echo "3.05 1.00" > "$SROOT/proc/uptime"
echo "boot-fw-2" > "$SROOT/proc/sys/kernel/random/boot_id"
PATH="$T/stubs:/usr/bin:/bin" EQE_TEST_ROOT="$SROOT" EQE_PROC="$SROOT/proc" \
    EQE_RAM_DIR="$SROOT/dev/eqengine" EQE_MOD_DIR="$M" EQE_HMGAPID="$T/stubs/hmgapid" \
    EQE_CAP_MAX=6 EQE_GOOD_AFTER=5 EQE_KEEP_CMD="$T/stubs/keeper" \
    sh "$M/bin/boot.sh" >/dev/null 2>&1 &
BPID=$!
i=0
while [ $i -lt 60 ] && ! grep -q "confirmed good" "$SROOT/data/eqengine/state/events.log" 2>/dev/null; do
    /bin/sleep 0.02
    i=$((i + 1))
done
kill -TERM "$BPID" 2>/dev/null || true
wait "$BPID" 2>/dev/null || true
has "post-update Boot #1 fast-mounted BEFORE syncing act.sh and with ZERO pre-mount md5 forks" \
    "mount_md5_before=0 act_before=no target=$SROOT/stock-farm/etc/audio_effects.conf" "$(cat "$T/mount_fast.log")"
check "post-update Boot #1 synced act.sh right after fast-mount" "yes" "$(test -x "$SROOT/data/eqengine/bin/act.sh" && echo yes || echo no)"
check "post-update Boot #1 updated mod_stamp to 0.8.5" "$(cat "$M/lib/mod_stamp")" "$(cat "$SROOT/data/eqengine/state/mod_stamp")"

"$T/stubs/umount" "$SROOT/stock-farm/etc/audio_effects.conf"
rm -f "$SROOT/system/etc/audio_effects.conf"
mv "$SROOT/stock-farm/etc/audio_effects.conf" "$SROOT/system/etc/audio_effects.conf"
printf 'ro.build.fingerprint=Hyundai/NEEV23/270101\nro.build.version.incremental=270101\n' > "$SROOT/system/build.prop"
echo "# ota changed stock list" >> "$SROOT/system/etc/audio_effects.conf"
echo "3.20 1.00" > "$SROOT/proc/uptime"
echo "boot-fw-3" > "$SROOT/proc/sys/kernel/random/boot_id"
PATH="$T/stubs:/usr/bin:/bin" EQE_TEST_ROOT="$SROOT" EQE_PROC="$SROOT/proc" \
    EQE_RAM_DIR="$SROOT/dev/eqengine" EQE_HMGAPID="$T/stubs/hmgapid" \
    EQE_CAP_MAX=6 EQE_GOOD_AFTER=5 EQE_KEEP_CMD="$T/stubs/keeper" \
    sh "$M/bin/boot.sh" >/dev/null 2>&1
has "firmware change invalidated fast-path and refused modified stock list" "state=refused" "$(cat "$SROOT/data/eqengine/state/status")"

# 3e2. Verify early-boot empty hmgapid vehicle power (<25s uptime, PCM idle) stays dormant on cold parked TCU wake!
cp "$HERE/car-files/audio_effects.conf" "$SROOT/system/etc/audio_effects.conf"
printf 'ro.build.fingerprint=Hyundai/NEEV23/260507\nro.build.version.incremental=260507\n' > "$SROOT/system/build.prop"
rm -f "$T/am.log" "$T/keeper.log" "$SROOT/data/eqengine/state/events.log" "$SROOT/data/eqengine/state/strikes" "$SROOT/data/eqengine/state/lastboot"
: > "$T/veh.txt"
echo 1 > "$T/boot_completed"
echo "14.50 1.00" > "$SROOT/proc/uptime"
echo "boot-tcu-park" > "$SROOT/proc/sys/kernel/random/boot_id"
PATH="$T/stubs:/usr/bin:/bin" EQE_TEST_ROOT="$SROOT" EQE_PROC="$SROOT/proc" \
    EQE_RAM_DIR="$SROOT/dev/eqengine" EQE_HMGAPID="$T/stubs/hmgapid" \
    EQE_CAP_MAX=6 EQE_GOOD_AFTER=5 EQE_KEEP_CMD="$T/stubs/keeper" \
    sh "$M/bin/boot.sh" >/dev/null 2>&1 &
BPID=$!
i=0
while [ $i -lt 40 ] && ! grep -q "silent parked wake detected" "$SROOT/data/eqengine/state/events.log" 2>/dev/null; do
    /bin/sleep 0.02
    i=$((i + 1))
done
check "early-boot empty vehicle power (<25s) kept EqService dormant on cold parked wake" "no" "$(test -f "$T/am.log" && echo yes || echo no)"
kill -TERM "$BPID" 2>/dev/null || true
wait "$BPID" 2>/dev/null || true
"$T/stubs/umount" "$SROOT/system/etc/audio_effects.conf"
rm -f "$SROOT/data/eqengine/state/cpw_want" "$SROOT/data/eqengine/state/strikes" "$SROOT/data/eqengine/state/lastboot"
printf 'power on\ndoors.closed 1\n' > "$T/veh.txt"

# 3f. Verify early cold-boot late mediaserver is NEVER blindly killed (rear camera safety) and writes late_list cleanly
cp "$HERE/car-files/audio_effects.conf" "$SROOT/system/etc/audio_effects.conf"
printf 'ro.build.fingerprint=Hyundai/NEEV23/260507\nro.build.version.incremental=260507\n' > "$SROOT/system/build.prop"
rm -rf "$SROOT/proc/200" "$SROOT/data/eqengine/state/events.log" "$SROOT/data/eqengine/state/late_list" "$SROOT/data/eqengine/state/boot_timing"
echo 0 > "$T/boot_completed"
echo "3.90 1.00" > "$SROOT/proc/uptime"
echo "boot-early-late" > "$SROOT/proc/sys/kernel/random/boot_id"
/bin/sleep 60 &
MS_EARLY=$!
echo "$MS_EARLY" > "$T/mspid"
mkdir -p "$SROOT/proc/$MS_EARLY"
echo "$MS_EARLY (mediaserver) S 1 $MS_EARLY 0 0 -1 4194560 100 0 0 0 10 5 0 0 20 0 9 0 290 30000000 2000 4294967295" > "$SROOT/proc/$MS_EARLY/stat"
echo "b6c00000-b6c10000 r-xp 00000000 b3:19 98 /system/lib/soundfx/libbundlewrapper.so" > "$SROOT/proc/$MS_EARLY/maps"
PATH="$T/stubs:/usr/bin:/bin" EQE_TEST_ROOT="$SROOT" EQE_PROC="$SROOT/proc" \
    EQE_RAM_DIR="$SROOT/dev/eqengine" EQE_HMGAPID="$T/stubs/hmgapid" \
    EQE_CAP_MAX=6 EQE_GOOD_AFTER=5 EQE_KEEP_CMD="$T/stubs/keeper" \
    sh "$M/bin/boot.sh" >/dev/null 2>&1 &
BPID=$!
i=0
while [ $i -lt 80 ] && ! grep -q "confirmed good" "$SROOT/data/eqengine/state/events.log" 2>/dev/null; do
    /bin/sleep 0.02
    i=$((i + 1))
done
kill -TERM "$BPID" 2>/dev/null || true
wait "$BPID" 2>/dev/null || true
check "early late mediaserver was NOT killed" "yes" "$(kill -0 "$MS_EARLY" 2>/dev/null && echo yes || echo no)"
kill "$MS_EARLY" 2>/dev/null || true
has "early late mediaserver recorded result=late" "result=late" "$(cat "$SROOT/data/eqengine/state/boot_timing")"
has "early late mediaserver wrote late_list marker" "boot-early-late $MS_EARLY" "$(cat "$SROOT/data/eqengine/state/late_list")"
has "early late mediaserver caused zero unexpected restarts" "unexpected_restarts=0" "$(cat "$SROOT/data/eqengine/state/status")"
check "early late mediaserver caused zero strikes" "0" "$(cat "$SROOT/data/eqengine/state/strikes")"

# 3g. Verify act.sh Hold -Djava.library.path, keep late_list guard, and cold-boot blockMedia keep_idle retry at IDLE_AFTER=8
has "act.sh hold_start passes -Djava.library.path=/vendor/lib:/system/lib for AT_SECURE resilience" \
    '-Djava.library.path=/vendor/lib:/system/lib' "$(cat "$M/bin/act.sh")"
mkdir -p "$T/fake_car"
: > "$T/fake_car/audio.primary.tcc803x.so"
cat > "$T/run_3g.sh" <<'EOF_3G'
#!/bin/bash
set -e
R=$1
EQE_CAR=$2
SH=dash
ACT=$R/eq-engine/bin/act.sh
eval "$(sed -n '6,/^rc() { cat \$T\/rc; }$/p; /^CAR=\${EQE_CAR/,/^ost()/p' "$R/tests/act/run.sh")"
labsetup
rm -f "$T/playing"; "$T/stubs/asound"
echo "bootX 5056" > "$LS/late_list"
keepi 5
ok "keeper: late_list skips Hold.java completely when mediaserver missed overlay" "[ ! -f $T/hold.log ] && grep -q 'filter is not loaded in this audio server' $LS/output.log"
labsetup
rm -f "$T/playing" "$LS/late_list"; touch "$T/hold_fail_once"; "$T/stubs/asound"
IDLE=8 keep 22
ok "keeper: cold-boot blockMedia failure at IDLE_AFTER=8 retries once 8 s later and switches to 48 kHz" '[ $(wc -l < $T/hold.log) = 2 ] && [ "$(ost state)" = 48k ]'
[ "$fail" = 0 ]
EOF_3G
bash "$T/run_3g.sh" "$HERE" "$T/fake_car"

eng remove eq-engine
check "eq-engine remove succeeds" 0 "$rc"
exit "$fail"
