# EQ Engine

**[Wiki (the manual)](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki)** · [Install](#install) · [Troubleshooting](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Troubleshooting) ·
[Releases](https://github.com/alexkozler/Gen5W-EQ-Engine/releases) · [Verified vehicles](#verified-vehicles)

> [!NOTE]
> **English** · The app is in English, Korean, French and Spanish. It uses the head unit's language; to change
> it: **Settings > Language** ([more](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Settings#language)). This page and the manual are in English;
> short install instructions: [한국어](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/%EC%84%A4%EC%B9%98-%28%ED%95%9C%EA%B5%AD%EC%96%B4%29) · [Français](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Installation-%28fran%C3%A7ais%29) · [Español](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Instalaci%C3%B3n-%28espa%C3%B1ol%29).
>
> **한국어** · 앱을 한국어로 사용할 수 있습니다. EQ Engine은 NEMESIS를 설치할 수 있는 Android 기반 Gen5W 헤드유닛에서만
> 동작하며, 리눅스(ccOS) 기반 헤드유닛에서는 사용할 수 없습니다. 헤드유닛의 언어를 따르며, **설정 > 언어**에서 바꿀 수 있습니다. 이 페이지와
> 설명서(위키)는 영어로 되어 있습니다. 앱의 번역은 AI가 했고 원어민이 확인하지 않았으니, 어색한 곳이 있으면 [알려 주세요](https://github.com/alexkozler/Gen5W-EQ-Engine/issues).
>
> **[한국어 설치 안내](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/%EC%84%A4%EC%B9%98-%28%ED%95%9C%EA%B5%AD%EC%96%B4%29)**
>
> **Français** · L'app est disponible en français. Elle utilise la langue de l'unité centrale; pour en choisir une autre :
> **Réglages > Langue**. Cette page et le manuel (wiki) sont en anglais. La traduction de l'app a été faite par une IA et n'a pas été
> vérifiée par un francophone : si un texte est maladroit, [dites-le-nous](https://github.com/alexkozler/Gen5W-EQ-Engine/issues).
>
> **[Installation en français](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Installation-%28fran%C3%A7ais%29)**
>
> **Español** · La app está disponible en español. Usa el idioma de la unidad principal; para elegir otro:
> **Ajustes > Idioma**. Esta página y el manual (wiki) están en inglés. La traducción de la app la hizo una IA y no la ha
> revisado un hablante nativo: si algún texto suena mal, [avísenos](https://github.com/alexkozler/Gen5W-EQ-Engine/issues).
>
> **[Instalación en español](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Instalaci%C3%B3n-%28espa%C3%B1ol%29)**

> [!WARNING]
> **Mostly written by AI. Use at your own risk.** The code, the measurements and this README were
> mostly written by an AI assistant. A person directed the work and tested it on one car, and
> owners of the other cars in [Verified vehicles](#verified-vehicles) have tested it on theirs.
> Tests on a PC and on those cars have not shown problems, but this software runs inside Android's
> audio server and the factory CarPlay app on your head unit, and you are responsible for anything
> you install on your car.

EQ Engine is a [NEMESIS](https://github.com/xwtk/hmg_nemesis) package for the Gen5W head unit
(Android 4.4), which is fitted to Hyundai, Kia and Genesis cars. It does two separate things:

1. **Sound quality, with no EQ needed.** On a stock car Android resamples every sample of Android
   Auto's 48 kHz music to 44.1 kHz with its simplest converter, which dulls the treble and adds
   false tones ([what goes wrong](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/48-kHz-and-the-converter)). EQ Engine runs Android's main
   output at 48 kHz instead, so Android Auto's music reaches the audio hardware without being
   resampled, and Bluetooth audio, which still has to be, goes through a better converter. CarPlay
   plays at the rate the phone sends (44.1 or 48 kHz) and is never resampled.
2. **Tone and imaging, if you want them**, on Android Auto, CarPlay and Bluetooth audio: an
   accurate 10-band EQ whose end bands can be shelves, or a parametric EQ with up to 20 bands
   (each on both speakers, or on the mid or the side only), a preamp, a clip guard, a delay that
   centers voices for one front seat, stereo width, mono bass, loudness that follows the car's
   volume, and a live view of the music behind the EQ curve.

> [!TIP]
> **The manual is [the wiki](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki).** It explains every page and button
> ([EQ page](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/EQ-page),
> [Positional Sound](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Positional-Sound),
> [Loudness](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Loudness),
> [Settings](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Settings)), how it works
> ([EQ on CarPlay](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/EQ-on-CarPlay),
> [48 kHz and the converter](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/48-kHz-and-the-converter)), and what to do when
> something looks or sounds wrong ([Troubleshooting](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Troubleshooting)).

![The EQ page with the live view on](images/eq-live.png)

It is a plain NEMESIS package. It is **not** an HMG-API mod and does not need HMG-API; it works
alongside it, including HMG-API's wireless CarPlay and Android Auto package
([how](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/EQ-on-CarPlay#with-other-add-ons)).

**Current version: 0.8.5**: 0.8.4 plus a clip guard that distorts the bass far less and pumps less while it limits,
[Loudness](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Loudness) that lowers the preamp by the lift playing now instead of
leaving the room to the clip guard, and Loudness keeping the music's volume during navigation prompts and while nothing
plays. 0.8.5 was tested on the Ioniq 5 below with Android Auto and CarPlay. What changed: [CHANGELOG.md](CHANGELOG.md).

## Verified vehicles

| Car | Region | Audio system | Head unit software | Tested with |
|---|---|---|---|---|
| 2022 Hyundai Ioniq 5 SEL | USA | Standard (non-Bose) | 260903 | 0.8.5: Android Auto, wired and wireless CarPlay (0.7.8 on 260507: Android Auto, CarPlay) |
| 2024 Hyundai Ioniq 6 Preferred AWD | Canada | Bose | 260903 | 0.6.6: Android Auto |
| 2025 Hyundai Ioniq 6 Limited | USA | Bose | 260903 | 0.6.6: Android Auto |
| 2022 Genesis G70 3.3T Sport AWD | Canada | Lexicon | 260903 | 0.7.6: Android Auto, CarPlay (wired and wireless) |
| Hyundai Tucson (NX4) | South Korea | Not known | 260902 | 0.8.0: CarPlay (wireless) |

No other car or software version has been tested, including Kia cars and other Genesis models with
the same head unit. Other cars may have a different amplifier, audio driver, audio settings or
CarPlay software. The package is marked for any head unit software (`os="any"`), so NEMESIS shows
no compatibility warning on any car: check the list above yourself. If you try it on another car,
please send a [car report](#reporting-a-problem).

## What it does

| Feature | In short |
|---|---|
| [48 kHz output](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/48-kHz-and-the-converter) | On by default. Android Auto's music reaches the audio hardware without being resampled; checked against the rate the hardware really takes, and back to 44.1 kHz if anything disagrees |
| [Easy EQ](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/EQ-page#easy) | 10 bands, ±12 dB, accurate: the sliders are what you get, and the orange line is the filter's real response. Shelves at both ends if you want them |
| [Expert EQ](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/EQ-page#expert) | Parametric, up to 20 bands: peaks, shelves and low cuts at any frequency, on both speakers, or on the mid or the side only |
| [Preamp, Auto and Clip guard](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/EQ-page#preamp-and-auto) | Auto sets the preamp for the current EQ at one press; Clip guard, a look-ahead limiter, catches what still goes past full scale |
| [User 1-4, Curves on USB, Undo](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/EQ-page#user-1-4-and-curves-on-usb) | Four slots for your own EQs, kept or shared on a stick. There are no built-in genre presets |
| [Live view and output meter](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/EQ-page#easy) | The music behind the curve, timed to match what you hear |
| [Positional Sound](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Positional-Sound) | Move the sound left or right until voices are in front of you (the speakers it moves away from wait); stereo width, mono bass |
| [Loudness](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Loudness) | Off by default. Adds bass and treble at low car volume and takes them away as you turn it up, so that quiet music keeps its balance |
| [EQ on CarPlay](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/EQ-on-CarPlay) | On by default, wired and wireless: the same EQ, at CarPlay's own rate, nothing converted |
| [Audio converter](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/48-kHz-and-the-converter#the-converters-compared) | A better converter for what Android still has to convert, such as Bluetooth audio |
| [Status and Diagnostics](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Status-and-Diagnostics) | What EQ Engine is doing, a car report for sharing, logs |
| [Languages](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Settings#language) | English, Korean, French and Spanish: the head unit's, or the one you choose |

The EQ switch is for the sliders, bands and preamp; Loudness has its own switch, and each Positional Sound
setting its own Off. With everything off, the audio comes out bit for bit unchanged, 1.3-1.4 ms later (the clip guard's
look-ahead).

![Expert mode](images/eq-expert.png)

<img src="images/position.png" alt="The Positional Sound page" width="640">

<img src="images/loudness.png" alt="The Loudness page" width="640">

<img src="images/settings.png" alt="The Settings page, with the language at the top right" width="640">

(These three are the app's pages drawn on real screenshots, in the car's own letters. The two EQ pages are
real screenshots from 0.7.4 with the rail redrawn.)

### What goes through it

| Source | EQ Engine's EQ | Sample rate |
|---|---|---|
| Android Auto music (wired or wireless) | yes | 48 kHz, not converted |
| CarPlay music (wired or wireless) | yes | 44.1 or 48 kHz (as the phone sends it), not converted |
| Bluetooth audio (for example an iPhone) | yes | 44.1 kHz, converted up to 48 kHz (Very high) |
| Android Auto's directions voice, the car's navigation prompts | no (Android's second output) | converted as on a stock car (the converter choice does not apply) |
| Siri, phone calls (hands-free, CarPlay calls) | no | not touched |
| FM and SiriusXM radio | no (most likely not through Android) | not touched |

The car's own Bass, Midrange, Treble, fader and balance still work after EQ Engine. To have
EQ Engine as the only tone control, set Bass, Midrange and Treble to Center (Settings > Factory
sound settings opens that page).

## How EQ on CarPlay works

CarPlay's music does not go through Android's audio server: the factory CarPlay app writes it to
the speaker link itself. At each car start EQ Engine lays a small library of its own over that app's
JNI library, in memory, and runs the same filter there. The whole story, and how it gets along with
HMG-API and other add-ons: [EQ on CarPlay](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/EQ-on-CarPlay).

## Does it change system files?

**No. EQ Engine writes nothing to `/system` and leaves nothing behind outside its own files.**
- Two system files are covered in memory, never changed: `/system/etc/audio_effects.conf` (to add
  EQ Engine's filter to Android's list) and, while EQ on CarPlay is on,
  `/system/lib/libCarPlayAndroid.so`. Both are bind mounts that end at the next restart, or at the
  next car start when EQ Engine or EQ on CarPlay is turned off.
- The 48 kHz rate and Android's converter property last only until the head unit restarts; EQ
  Engine sets them again at every start while it is on.
- Its own files are the app and `/data/eqengine`; uninstalling removes them.
- Nothing is sent to the car's audio controller or amplifier. Loudness only reads the car's volume
  from the factory audio service.

## Upsides and downsides

**Upsides**
- No resampling of Android Auto's or CarPlay's music, and better conversion for Bluetooth audio.
- The same EQ on Android Auto, CarPlay and Bluetooth audio: accurate, and bit-exact when everything is off.
- Light on the head unit, and nothing written to `/system`.
- The car's own volume, balance, fader and tone controls keep working.

**Downsides and limits**
- **Not everything is EQ'd:** navigation prompts, Siri and calls are not.
- **EQ on CarPlay changes at a car start:** turning it on takes effect at the next car start
  (turning it off makes CarPlay flat at once). CarPlay has been tested on three cars
  ([Verified vehicles](#verified-vehicles)), and other head unit software may ship a different CarPlay
  app; EQ Engine checks it before use and turns itself off if it does not load.
- **A short gap** when the rate changes while music already plays (after an audio restart, or
  when 48 kHz output is turned on or off).
- **Loudness presets are calculated**, not measured on any car's sound system, and how many dB a step of
  the car's volume is has not been measured: set it to taste.
- **About 1.6 dB louder at 48 kHz:** nothing is converted, so loud music reaches full scale.
  With EQ boosts, use the preamp or Auto.
- **44.1 kHz sources through Android are converted up**, for example Bluetooth audio: flat to
  19 kHz, down 3.2 dB at 20 kHz. With 48 kHz output off, Bluetooth plays unconverted and Android
  Auto is converted instead.
- **The amplifier side cannot be seen.** Whether the car's amplifier converts internally cannot be
  seen from Android.
- **Sometimes not loaded after a car start.** If Android's audio server reads its effects list
  before EQ Engine's boot step, EQ Engine is not loaded in it for that start; the app says so and
  offers to restart Android audio once (parked). EQ Engine never does that by itself (see the
  next point). CarPlay is not affected by this.
- **Audio restarts are tied to the rear camera.** The factory software runs the rear camera
  service in the same process as the audio server. Audio restarts (Settings > Restart Android
  audio, a converter change) happen only when you ask: do them parked, never while reversing.
- **Few cars tested, mostly written by AI.** See the warning above and
  [Verified vehicles](#verified-vehicles).

## Install

### Before you start

- **NEMESIS** must be installed on the head unit. Its
  [README](https://github.com/xwtk/hmg_nemesis#readme) covers that. EQ Engine needs nothing else.
- Get `eqengine-stick-<version>.zip` and `eqengine-rescue-stick-<version>.zip` (the same version)
  from [Releases](https://github.com/alexkozler/Gen5W-EQ-Engine/releases), or build them
  ([Building from source](#building-from-source)). For installing by hand from a USB stick, always
  use the **-stick** zip. The release's plain `eqengine-<version>.zip` is the bare package, for the
  NEMESIS Package Store: put on a stick by itself, it does nothing.
- Use one or two blank USB sticks formatted exFAT or FAT32.
- **Other audio add-ons:** EQ Engine never undoes another package's changes. If a package or mod
  has changed Android's audio effects list (`/system/etc/audio_effects.conf`, or added
  `/vendor/etc/audio_effects.conf`), EQ Engine does not start at all (Android Auto, Bluetooth
  audio and CarPlay alike), and its Status page says why. If one has laid its own file over the
  CarPlay app's library, only EQ on CarPlay stays off, and the app tells you. HMG-API and its
  wireless package are fine: the tested car runs them. With **Enhanced Phone Projection 3.x on
  NEMESIS 1.17 or later**, EQ on CarPlay needs 0.8.0 or later:
  0.7.8 and older keep it off there and wrongly say another package's file is in the way
  ([why](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/EQ-on-CarPlay#with-other-add-ons)). Android Auto and Bluetooth audio are not affected.
- Do this **parked**, never while reversing. The install itself restarts nothing, but you restart
  the head unit afterwards, and Android's audio server, which also runs the rear camera service,
  starts again with it.

### Steps

1. **Make the rescue stick first.** Unzip `eqengine-rescue-stick-<version>.zip` onto the top level
   of its own USB stick. Keep it in the glovebox, not plugged in. It turns EQ Engine off even when
   Android does not come up ([Rescue stick](#rescue-stick)).
2. **Make the install stick.** Unzip `eqengine-stick-<version>.zip` onto the top level of the other
   stick. `NEMESIS.data`, `README-EQENGINE.txt`, `packages/` and `EQENGINE-source/` must be at the
   root of the stick, not inside a folder.
3. With the car on and Android running, plug the install stick into the head unit's USB port.
4. Confirm the install when NEMESIS asks, and leave the stick in until it has finished (the
   install writes its notes there). NEMESIS 1.16 then says "Operation completed successfully";
   from NEMESIS 1.17, Package Manager opens and lists EQ Engine under Installed.
5. Remove the stick and **restart the head unit**: turn the car off and on again (or use the head
   unit's reset pinhole). Android's audio server loads EQ Engine's filter when it starts, and EQ on
   CarPlay is laid over the CarPlay app before that app starts.
6. Open EQ Engine from NEMESIS Manager > My Packages > EQ Engine > Launch. Play some music. On
   the Status page, the Output tile should show "48 kHz, unconverted" within about 10 s with
   Android Auto, or "CarPlay, 44.1 kHz" (or 48 kHz) with CarPlay. What to do first:
   [First steps](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki#first-steps) on the wiki.

> [!IMPORTANT]
> **Restart the head unit after installing or updating.** Until then Android's audio has not
> loaded EQ Engine (or still has the old version), and EQ on CarPlay is not in the CarPlay app.
> Right after an install the app says so too ("Restart the head unit").

If NEMESIS Manager shows "Warning: Activity not started, its current task has been brought to the
front", EQ Engine was already running: that is the output of Android's `am start` command, and EQ
Engine opens normally.

The install also writes a diagnostic report to an `EQENGINE/` folder on the install stick. It
records a system log during the install too, so that a failed install keeps the package manager's
reason; when the install works, that log is deleted again. A log left there after a failed install
can contain personal data ([Reporting a problem](#reporting-a-problem)).

## Updating

Install the new version the same way, over the old one. NEMESIS asks "Updating EQ Engine requires
reinstalling": answer Yes, wait until it has finished ("Operation completed successfully" with
NEMESIS 1.16; with 1.17, EQ Engine listed under Installed in Package Manager), then **restart the
head unit** (turn the car off and on again).

- Your settings, User presets and language are kept. When you update from 0.7.7 or later, they are
  kept even if the power goes off during the update. Detailed logging is switched
  off by every update. An EQ loaded from one of 0.6.6's built-in presets stays as it is (shown as
  Custom).
- During the install the EQ drops out for a few seconds (NEMESIS reinstalls the app), then comes
  back. Until the restart, Android's audio server still has the old filter loaded: 48 kHz output
  carries on, and features that need the new filter (from 0.8.0: Loudness, and Positional Sound
  with the EQ off) wait for the restart; the app says so. If EQ on CarPlay was already running,
  the CarPlay app keeps the old version's layer, with your EQ, until then; otherwise EQ on CarPlay
  starts at that restart.
- NEMESIS removes and reinstalls the app at every update, so a build signed with another key
  installs too. (The same key matters only for a direct `pm install -r`; see
  [Building from source](#building-from-source).)

A **head unit software update** (USB or over the air) normally removes NEMESIS itself, and with it
EQ Engine's start-up step. Reinstall NEMESIS (see its
[README](https://github.com/xwtk/hmg_nemesis#readme)), and EQ Engine if NEMESIS does not bring it
back. At the next start EQ Engine checks Android's effects list: if the update changed that file,
EQ Engine does not apply itself, the audio stays stock, and the Status page says why. If the update
changed the factory CarPlay app's library, EQ on CarPlay checks the new one before using it.

## Turning it off and uninstalling

- **Off, but still installed:** Settings > EQ Engine off. Audio is completely stock from the next
  start. Turn it back on in the same place.
- **CarPlay only:** Settings > EQ on CarPlay off. CarPlay is flat at once and completely stock from
  the next car start.
- **Uninstall:** NEMESIS Manager > My Packages > EQ Engine > Uninstall, then restart the head
  unit. The uninstall step turns the boot step and the 48 kHz output off, removes the in-memory
  overlays, and sets Android's converter back to its default. NEMESIS then removes the app and
  `/data/eqengine`, including your settings and presets. Changes made on the car's own sound page
  are car settings: change them back on that page.

### Rescue stick

Use it only if something is wrong and you cannot reach the EQ Engine app or NEMESIS Manager.

- **Android running:** plug the stick in and answer Yes.
- **Android not coming up:** plug it in. NEMESIS runs it without asking, because the stick holds a
  `NEMESIS.emergency` file.

Then restart the head unit. The rescue stick turns EQ Engine off, removes its in-memory changes
(including EQ on CarPlay), resets the converter, and writes a report to `EQENGINE-RESCUE/` on the
stick. EQ Engine stays off until you turn it back on in the app, or uninstall it.

## Safety and failsafes

- **Firmware check:** the overlay is applied only if Android's effects list is byte for byte the
  one the package was built for.
- **Loaded check:** at every start the boot step checks that the audio server has EQ Engine's
  filter loaded, and says so if it does not.
- **Two-strike rule:** two starts in a row that are never confirmed good turn EQ Engine off.
- **Crash watch:** unexpected audio server restarts, twice within 60 s or three times in one start,
  turn EQ Engine off. A restart of Android's whole framework (which restarts the audio server with
  it) is told apart and logged.
- **CarPlay guard:** EQ on CarPlay is checked before use and turns itself off (with a message in the
  app) if it cannot load or the app restarts twice within two minutes with it. It restarts the
  CarPlay app only after a failed load, and only with no phone connected.
- **Audio restarts** happen only when you ask, one at a time and at least 10 s apart, each followed
  by a check that Android Auto's music plays again.
- **Ways back:** Settings > EQ Engine off, Settings > EQ on CarPlay off, uninstall, the rescue
  stick.

## Reporting a problem

Look at [Troubleshooting](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Troubleshooting) first: it lists what you may see or hear, and the app's messages.

Status > Diagnostics > Save to USB has two buttons.

- **Report** makes the car report: one text file in the `EQENGINE` folder on the stick. Play some
  music first; it records 30 s of the audio system's log and measures the hardware link.
  - It holds: the head unit's model and software, a list of checks, the sound hardware and its
    rates, which apps play at what rate, what EQ on CarPlay is doing, and EQ Engine's own logs.
  - Lines that could carry Bluetooth names or addresses, song details, a location, serial numbers
    or a VIN are left out, and the car maker's files are not copied (only their checksums).
  - Read it before you post it anywhere public, for example in a GitHub issue.
  - It is in English whatever language the app is in, and so are the logs.
- **All logs** saves everything for debugging, including the full system log. It contains your
  phone's name, Bluetooth addresses, song titles and possibly navigation details: share it only
  privately, and only when asked. If EQ on CarPlay turned itself off, All logs holds why.

## Building from source

The build runs on Linux x86_64, on Windows with WSL, or in Docker. What it needs, the commands, the
tests and the repository layout: [Building from source](https://github.com/alexkozler/Gen5W-EQ-Engine/wiki/Building-from-source).

## License and credits

No license has been chosen for EQ Engine's own code yet.

Files in `third_party/aosp-af/`, `native/aosp44/`, `native/fx44.h` and `tests/conf/` come from or
follow the Android Open Source Project, under the Apache License 2.0 (see each file's header).

EQ Engine relies on [NEMESIS](https://github.com/xwtk/hmg_nemesis) by xwtk. The Gen5W community's
work, including [HMG-API](https://github.com/Open-HMG/HMG-API), was background reading for it.
