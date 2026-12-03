# Changelog

## 0.8.5

All the changes from 0.8.4. Tested on the Ioniq 5 (260903) with Android Auto and CarPlay.

### Clip guard: distortion and pumping while it limits

- The problem, up to 0.8.4: after turning a peak down, the guard brought its gain back up with an 80 ms time
  constant and no hold. Most music already peaks at full scale, so with any boost and the preamp at 0 the guard
  limited on almost every beat. At that speed the gain moved within each bass cycle, which distorted the bass, and
  the whole sound went down and up with every kick drum.
- The fix: after a peak, the guard now holds its gain for 20 ms, then brings it back with a 300 ms time constant.
  Its look-ahead and its delay are unchanged. CarPlay's EQ has the same guard.

### Loudness: Headroom setting removed

- The problem, in 0.8.4: Headroom's default, Clip guard, left no room for the lift, so on loud recordings the clip
  guard limited most of the time, with the problems above. The other setting, Lower preamp, lowered everything by
  the largest lift at every volume, also at volumes where none of it plays.
- Removed: the Headroom setting (Clip guard / Lower preamp) and its texts in every language. A saved Headroom setting
  is ignored.
- Changed: the preamp is always lowered by the larger of the two lifts playing at the current volume, and follows
  them as the volume changes: all of the lift at and below the Low volume, none from the Normal volume. The preamp
  slider and the saved preamp do not change; the Loudness page's Headroom row shows the current cut.

### Loudness: the wrong car volume during navigation prompts and with nothing playing

- The problem, up to 0.8.4: Loudness used the volume of whatever the factory audio service named as playing. During
  a navigation prompt that was the prompt's volume, so the lift followed the prompt's volume until it ended. With
  nothing playing it was -1, so music that started then played without the lift until the next reading.
- The fix: a reading counts only when it is the music's own (Android Auto's or CarPlay's stream, or a volume equal to
  the music volume groups the service keeps). Otherwise Loudness takes the music volume groups' volume when they
  agree, or keeps the last one.

### Other

- The filter is 0x32B.

## 0.8.4

All the changes from 0.8.2. Tested on the Ioniq 5 (260903) with Android Auto: an update over 0.8.2, Loudness,
Positional Sound and the Korean screens. CarPlay was not part of that test.

### Languages (new)

- The app is in English, Korean, French and Spanish. It uses the head unit's language; when that is another
  one, it asks once at the first start.
- Settings > Language (top right): Automatic or one of the four. It changes at once, with no restart (Undo's list
  is emptied and Live goes off, because the screen is built again). Updates keep the choice.
- The logs and the car report stay in English. French writes numbers with a decimal comma.
- The Korean, French and Spanish texts were written by an AI and checked by a second one, not by native
  speakers. If one reads badly or does not fit, please say which.
- All the app's texts are now in `app/res/values*/` (English and one folder per language); the build checks
  that every language has every text with the same placeholders.

### Positional Sound

- One move of the sound: drag left and it moves left, drag right and it moves right. The speakers on the side
  it moves away from wait (up to 2.6 ms, in 0.1 ms steps); the slider reads Left, Off and Right, an arrow on the
  dashboard shows the move, and the speakers that wait are dimmed, with how long.
- "Center for" Driver or Passenger moves the sound about 1.3 ms toward the other side (estimated from a cabin's
  size; 1.2 ms suited the test car's driver). While the sound is about that far, that seat is lit. A setting
  near there that stood for two seconds is remembered for its seat's chip.
- A change of the wait now glides (one 0.1 ms step in about 0.03 s, the whole range in about 0.7 s) instead of
  crossfading two delays, which combed the sound and was heard as a stutter while dragging or tapping the arrows.
- Settings from 0.8.2 keep the delay they had.

### Smoother changes

- A large change of the EQ (another curve, a band added or deleted, a type changed, a frequency typed far away,
  or the EQ switch while Loudness or Positional Sound plays) now crossfades from the old filters to the new ones
  over 2048 samples (43 ms at 48 kHz). Before, the filters' settings moved in a straight line, and half way
  between two very different filters is a third one: in PC measurements loading one 20-band curve after another
  boosted 31 Hz by up to 12.7 dB for a moment. Now no octave goes more than 0.3 dB above the louder of the two
  settings (PC measurements). Small changes glide as before.
- The EQ switch with Loudness or Positional Sound on no longer dips (0.8.2 went through the untouched sound).
- Turning EQ Engine off or on while music plays fades instead of clicking.

### Messages that wait

- Saving logs, the car report, curves on USB, the audio trace, an audio restart, and turning EQ Engine or EQ on
  CarPlay on or off: the message stays, with a turning circle, until the work is done, and then becomes the
  result. A tap or a swipe hides it; the work goes on and the result still comes.

### Other

- The output meter's guard figure and Loudness's clip guard line follow CarPlay while it plays.
- Texts corrected: "Restart the head unit" (was "Restart the car"), "CarPlay, no EQ now", where Restart Android
  audio is (Settings), the converter's figures.
- The car report lists the head unit's language settings.
- The filter is 0x32A.

## 0.8.2

All the changes from 0.8.0 (0.8.1 was a test build). Tested on a PC; the test build, with the new live view
timing and an earlier Loudness (stronger presets, other volumes, a Lower preamp that followed the volume), ran on
the Ioniq 5 with Android Auto. The rest below has not been on a car yet.

### Loudness (new page, off by default)

- Adds bass and treble at low car volume, and takes them away as the volume comes up. At the Low volume
  and below all of it plays, from the Normal volume up none of it does, and in between it changes smoothly.
- Presets Gentle, Moderate and Strong, or your own: bass and treble up to +15 and +12 dB, from where, and
  the two volumes (drag the points on the graph, or use - and +).
- The presets' bass and treble are calculated from the ISO 226 equal-loudness contours for music 5, 10 and
  15 dB quieter than at the normal volume (`tools/loudness/iso226_presets.py`; the build checks them). They were
  not measured on any car's sound system. Their volumes (3 and 12) are about what suited one car.
- The car's volume is read from the factory audio service, which tells EQ Engine about each step; nothing
  is set there.
- Headroom: Clip guard (the limiter turns loud peaks down when the lift makes them too large) or Lower
  preamp (everything plays lower by the largest lift, the same at every volume).
- The EQ page's live view shows what Loudness adds, in violet, and the headline says how much.
- On Android Auto, CarPlay and Bluetooth audio (reading the volume has only been seen with Android Auto so
  far); not part of User 1-4 or Undo.

### Positional Sound

- Choose your seat (Driver, Passenger or Off), then move the voices: the slider and a marker on the
  dashboard are where the voices come from, so dragging left moves them left. Before, the dot on the car was the listener,
  and dragging it toward a seat moved the voices away from it.
- 1.3 ms of delay is the middle (estimated from a cabin's size; the default was 1.7 ms, which is likely
  too much). Arrows for 0.1 ms steps; a tap on a front seat chooses it.
- Settings from an older version keep the delay they had (at most 2.6 ms). A position between the seats
  becomes the nearer seat with that delay.

### The EQ switch

- EQ off turns off the sliders, bands and preamp only. Loudness, the seat's delay, stereo width and mono
  bass go on playing. With all of those off too, the audio is bit-exact as before.
- The change between the two goes through a short fade (about a tenth of a second), so that nothing rings
  or clicks.
- The preamp slider is dimmed with the EQ off, like the others.

### Live view

- Analysed twice as often, with a short window for the range above about 600 Hz, and each reading is shown
  at the moment its middle is heard, at every screen frame. The meter and the shape rise at once.

## 0.8.0

All the changes from 0.7.8, and EQ on CarPlay with NEMESIS 1.17's LivePatch (tested on a PC, with
real mounts and mount namespaces laid out as on a car with that setup, and on a Hyundai Tucson
(NX4) with Enhanced Phone Projection 3.0.0 on NEMESIS 1.17: wireless CarPlay):

### EQ on CarPlay with Enhanced Phone Projection on NEMESIS 1.17 or later

- NEMESIS 1.17's LivePatch shows a folder in which a package adds a new file through a read-only
  layer of symlinks laid over the folder, pointing at a view of the stock files; Enhanced Phone
  Projection 3.x adds one to `/system/lib`. That view is a private mount, so a file laid over one of
  its files reaches only the mount namespace it was laid over in, and on a car with this setup
  Android's zygote, which starts the CarPlay app, is in another one. With 0.7.8 the CarPlay app got
  the factory library there, and EQ on CarPlay stayed off and said "another package has a file laid
  over /system/lib/libCarPlayAndroid.so". Android Auto and Bluetooth audio were not affected.
- At the car start, EQ on CarPlay is laid over once Android's zygote runs (LivePatch builds its
  layers just before it; the CarPlay app is started from the zygote seconds later), on the file the
  layer points to, and inside the zygote's mount namespace when that is another one (`eqe_lab ns`).
- Whether another package's file is in the way is judged by the file the CarPlay app would open:
  EQ Engine's own, the factory file (on `/system`'s own filesystem, directly or through LivePatch's
  stock view) or something else.
- If LivePatch builds the layer again later, or a new zygote starts, EQ Engine's background check
  lays EQ on CarPlay over again for the CarPlay app's next start (a few tries at most, never over
  another package's file).
- Turning it off, EQ Engine off, uninstalling and the rescue stick take EQ Engine's files off where
  the layer shows them, in the zygote's mount namespace too.
- Without such a layer (NEMESIS 1.16 or older, or no package adding a file to `/system/lib`),
  everything is laid over, checked and taken off as in 0.7.8.
- Android's effects list: should a package ever add a file to `/system/etc`, the overlay is laid
  again where the layer shows the list (in EQ Engine's own mount namespace).
- The car report notes when the CarPlay library is reached through such a layer, and the mount
  namespaces of EQ Engine's scripts, init, the zygote and the CarPlay app; All logs also saves the
  zygote's and the CarPlay app's mount tables.

## 0.7.8

All the changes from 0.7.7, and stereo width, mono bass and Expert bands on the mid or the side
(tested on the Ioniq 5: Android Auto, CarPlay, an update over the previous version).

### Positional Sound (the Position page)

- **Stereo width**, 0 % (mono) to 150 % in 10 % steps; Off is 100 %, as recorded. Only what
  differs between the two speakers (the side) is turned up or down; what they have in common (the
  mid) stays as it is.
- **Mono bass**, off or below 80, 120 or 150 Hz: below that frequency both speakers play the same
  bass.
- Both work on Android Auto, CarPlay and Bluetooth audio, and are settings of their own, like the
  listening position (not part of User 1-4 or Undo).
- The page is titled Positional Sound (the rail still says Position). Its car picture is zoomed in
  on the cabin, with LEFT and RIGHT at the sides and each seat drawn with its back. No steering
  wheel is drawn, since Driver and Passenger mean the left and right seats in any car. The stereo
  width is shown as a line across the windshield: drag it to set the width (a tap there changes
  nothing; a drag lower down still moves the listening position).
- Card and tile titles are in title case (Driver's Seat, Audio Trace, Boot Step, EQ Filter).

### EQ

- An Expert band can work on both speakers (L+R, as before), on the mid only or on the side only:
  a chip in the band card's top row switches it. While mid/side is in use, the Expert graph shows
  the mid's response (orange) and the side's (dashed green).
- Auto preamp allows for the stereo width and for Mid and Side bands: it takes the largest level
  any input within full scale can reach at either speaker.
- User 1-4 and Curves on USB keep a band's channel. An older version of EQ Engine leaves a Mid or
  Side band out when it loads such a curve.

### EQ engine (filter 326)

- While stereo width or mono bass is set, or a band is on Mid or Side, the filter works on mid and
  side instead of left and right, then turns them back. Moving into and out of that mode carries
  the filters' state over, and width changes glide over 1024 samples, so nothing clicks. Without
  those settings the output is the same as filter 325's, bit for bit.
- The CarPlay layer takes the same settings. An older layer still in the CarPlay app (until the
  next car start after an update) keeps getting the settings it understands.
- After an update, stereo width, mono bass and Mid/Side bands play from the head unit restart;
  until then the app says so, and the rest of the EQ works at once, as before.

## 0.7.7

All the changes from 0.7.6, and fixes from a full code review of EQ Engine and of how it works with
NEMESIS, HMG-API and their wireless packages (tested on the Ioniq 5: Android Auto, CarPlay wired
and wireless, an update over the previous version, an uninstall and a reinstall):

### Installing, updating and uninstalling

- An update keeps your settings on the unit's storage while it runs, so they survive the power
  going off in the middle of it (a plain uninstall still keeps them in memory only, until the next
  restart). 48 kHz output carries on through an update.
- The install's system log on the stick is deleted again when the install works; it is kept only
  when the install fails, for the package manager's reason.
- Uninstalling and the rescue stick no longer wait 15 s for the 48 kHz output to be put back while
  CarPlay is playing (nothing can be changed then).
- EQ Engine refuses to start, and says why, when another package's file is laid over Android's
  effects list; it never takes another package's file over the audio driver for its own either.
- The package is marked for any head unit software (it was US Ioniq 5 software only), so NEMESIS
  no longer shows it as a partial match on other cars. The README's Verified vehicles lists the
  cars it has been tested on.
- The package has its own icon in NEMESIS Manager's Store and package lists (NEMESIS 1.17's
  descriptor 1.2; older NEMESIS installs it as before and shows its usual icon).

### EQ on CarPlay

- Before it changes anything in the CarPlay app, the CarPlay layer checks that the CarPlay
  library is laid out the way it expects in memory. If it is not, the layer leaves CarPlay
  untouched and EQ on CarPlay stays off.
- Auto preamp and Copy Easy EQ also work while only CarPlay is playing.
- The CarPlay layer picks its live file and notes up again when an update replaces them.
- A lock left by a power cut no longer blocks the EQ on CarPlay switch, and a refusal while
  the app sets it up in the background is now shown.

### EQ engine (filter 325)

- With the EQ off, or a microphone open, and the clip guard off, samples over full scale are
  clamped instead of wrapping round.

### App

- An action that finishes while EQ Engine's screen is closed shows its result when you come back,
  never as a pop-up over another app.
- The "kept restarting" notice is shown once per car start that needs it.
- Double-tapping the Position slider centres it.
- The converter's explanation no longer says it handles voice prompts (Android always gives
  those its simple converter), and the 48 kHz line says CarPlay keeps its own rate (44.1 or
  48 kHz).
- After a crash, the app copies its logs only to a stick already used for EQ Engine, never to
  another stick that happens to be plugged in.

### Car report and logs

- The report's effects-list check showed the wrong file's checksum, and its list of properties was
  empty on the car. Both are fixed.
- The report's 48 kHz check no longer says EQ Engine cannot process CarPlay's sound (EQ on CarPlay
  has done that since 0.7.3); it says 48 kHz output waits while CarPlay has the speaker link.
- The report finishes, and says so, when Android's audio server does not answer; a full stick is
  reported instead of a cut-off file.
- Files that can hold personal data (crash logs, the Lab's log lines, audio traces, a restart's log
  lines, an interrupted report's raw files) are readable by root only from the moment they are
  made.

### Lighter on the head unit

- The 48 kHz output check and the CarPlay check no longer start programs every second.
- The converter's log capture stops once it has the line it needs.
- An audio restart's wait follows one log stream instead of reading the whole system log every
  second.
- EQ Engine's own mounts use Android's mount program directly.

### Releases and docs

- Each release also has `eqengine-<version>.zip`, the bare package for the NEMESIS Package Store.
  For installing by hand from a USB stick, use `eqengine-stick-<version>.zip` as before.
- The build is reproducible: the same source gives byte for byte the same package, so the store's
  file and the release's are the same bytes.
- The install steps say how NEMESIS 1.17 shows a finished install (Package Manager lists EQ Engine
  under Installed, where 1.16 said "Operation completed successfully"), and to leave the stick in
  until then.

## 0.7.6

All the changes from 0.7.5, and fixes from two code reviews (tested on a PC; the car-tested build
is 0.7.4):

### EQ on CarPlay

- If the car's CarPlay library failed to load at all, EQ on CarPlay did not notice and stayed on,
  which could leave CarPlay unable to start at every car start. It now turns itself off, restarts
  the CarPlay app without it when nothing is connected, and tells you; it restarts the app only once
  its own mount is confirmed gone.
- EQ Engine now removes only its own mounts (checked by md5), when it is turned off, when EQ on
  CarPlay turns off, at uninstall and with the rescue stick, for both the CarPlay layer and the
  effects list. If another package has laid a file over the CarPlay app's library, EQ on CarPlay
  stays off rather than covering it.
- A stream closing while another opened, once more than 64 had been opened in one car start, could
  lose track of the microphone or of the music stream. A closing stream now keeps its place until
  its close is done.
- The once-a-second "the live view is shown" message from the app no longer makes the CarPlay
  filter redesign every band; only settings that changed are applied.
- Its notes now show how long the music waited for a settings change, apart from the filter's own
  time.

### EQ page

- Auto preamp now covers the larger boost of 44.1 and 48 kHz (filter 324): a band near 20 kHz is
  left out at CarPlay's 44.1 kHz, so a 20 kHz cut next to a 19 kHz boost could leave up to 12 dB of
  boost on CarPlay.
- The Expert graph is drawn at CarPlay's rate while CarPlay plays.
- Changing a band's width (or a -/+ button) redraws only that band's curve, not all of them.
- While CarPlay plays, the app no longer asks Android's audio server for levels and the live view
  it does not show (two calls every 40 ms with Live on); Expert mode no longer reads the Easy
  graph after each change.

### Privacy and housekeeping

- The crash logs EQ Engine keeps (they hold the raw system log) stay readable by root only; the
  next start, and an install, made them readable by every app.
- The boot step writes its status file only when it changes (it was every 5 s while the car ran).

## 0.7.5

The first release since 0.6.6. The versions in between (0.6.7 to 0.7.4) were test builds that were
only run on the test car. Version numbers now have one digit per part: after 0.6.9 came 0.7.0.

### New: EQ on CarPlay

- CarPlay's music, wired and wireless, gets EQ Engine's EQ (Easy or Expert), preamp, clip guard and
  listening position, with the same filter code as Android Auto, at CarPlay's own rate (44.1 or
  48 kHz) and with nothing converted. Added delay: 1.4 ms, plus the seat delay if set.
- On by default: Settings > EQ on CarPlay. Off makes CarPlay flat at once; on takes effect at the
  next car start, or at once when it was on at this car start.
- It works from inside the factory CarPlay app: at each car start, before that app starts, a small
  library is laid over the app's JNI library in memory; it loads an unchanged copy of the car's own
  file and runs the filter on the music stream it writes to the speakers. Nothing on the car is
  written, and the CarPlay app is never restarted for it. [How it works](README.md#how-eq-on-carplay-works).
- Siri, calls and the microphone are never processed; the music goes dry while the microphone is
  open.
- Checked before use in a separate process, at the install and again after a factory software
  update changes the CarPlay app's library.
- If it cannot load, or the CarPlay app restarts twice within two minutes with it, it turns itself
  off; the app then says so the next time it opens and asks for the logs. A unit without the
  factory CarPlay app is left alone.
- Works alongside HMG-API and its wireless CarPlay and Android Auto package (their hooks and library
  patches stay in place); it does not need HMG-API.
- The meter, the live view and the Status page show CarPlay's music while it plays; Diagnostics
  has a CarPlay card with what it is doing.
- 48 kHz output and the converter are now labelled as being for Android Auto and Bluetooth audio
  only: CarPlay is never converted.

### New: Expert mode

- "Easy | Expert" at the top of the EQ page. Easy is the 10-band EQ as before; Expert is a
  parametric EQ with up to 20 bands. Each mode keeps its own EQ; switching never changes the other.
- Band types: peak (0.1 to 4 octaves wide, shown as Q and octaves), low shelf and high shelf at any
  frequency, low cut (12 dB an octave, Q 0.5 to 2).
- The graph is the editor: each band is a dot, numbered by frequency from the left (also while one
  is dragged past another); drag it for frequency and gain. Each band's own curve is drawn faintly,
  the selected one filled, with its bandwidth's edges dashed.
- The band card: the previous and next band, the type, frequency (-/+ a 24th of an octave, or tap
  to type it), gain (-/+ 0.5 dB) and width.
- The graph's scale grows (±15, 27, 39 or 51 dB) so the summed curve always fits; it changes when
  the finger lets go of a dot, never under it.
- Starting Expert offers Copy Easy EQ (the same sound, as 10 bands), Start flat or Cancel,
  whenever Expert has no bands.

### EQ page

- User 1-4 are shared by both modes: a slot saved in Expert switches the page to Expert when loaded.
- Curves on USB: saves User 1-4 to the stick's EQENGINE_CURVES folder, or loads them from it.
- Undo steps back through up to 30 changes (until Android closes the app's screen).
- The built-in genre presets are gone. An EQ loaded from one stays as it is, shown as Custom.
- Auto preamp is now "Auto" under the preamp slider. It covers the largest boost from 0 Hz to half
  the sample rate (shelves keep rising below 20 Hz and above 20 kHz; 0.6.6 looked only from 20 Hz to
  20 kHz and could leave several dB), and the preamp now goes down to -24 dB.
- Auto turns amber when the preamp leaves more than 3 dB of boost to the clip guard.
- The headline names CarPlay when it plays ("CarPlay", or "CarPlay, no EQ").
- The navigation rail is narrower, which gives the EQ graph more room, and the graph starts closer
  to the preamp on both pages.

### Filter

- Filter version 323. Each band now runs over a block of samples at a time: the same output bit
  for bit (checked against the previous code on random settings), with 8-12% fewer instructions
  for the bands.
- Settings layout 3 (Expert's bands); the earlier layouts are still taken.
- The filter accepts only 16-bit stereo, the format Android 4.4's mixer uses; any other format is
  handed on unchanged and sized by its own layout.

### Starts and restarts

- At each car start the effects-list overlay is applied first, before anything else, and the boot
  step logs how close Android's audio server came to reading the list before it.
- If the audio server did read the factory list first, EQ Engine's screen offers to restart
  Android audio once (parked), in its own screen only, never as a pop-up over other apps.
- Turning EQ Engine back on no longer restarts Android audio by itself: it is offered with the
  usual parked-only confirmation.
- An audio server restart that comes with a restart of Android's whole framework is told apart from
  an audio server crash: it no longer steps the converter down. Every unexpected restart saves
  that moment's system log (All logs copies it).

### 48 kHz output

- The check of the link's real rate now puts 44.1 kHz back with the audio tracks held, like every
  other rate change (0.6.6 could skip the hold there).
- Status says "48 kHz, checking" until the link's rate has been measured.

### Settings, Status, Diagnostics

- Settings: EQ on CarPlay.
- Status: CarPlay's processing time, levels and rate while CarPlay plays.
- Diagnostics: the driver watch is no longer in the app. A CarPlay card shows what EQ on CarPlay
  is doing.
- The car report also shows whether EQ on CarPlay is loaded in the CarPlay app and how that app
  was started (symbol tables, checksums and properties only; no factory file is copied).

### Fixes (bugs in 0.6.6)

- Auto preamp could leave several dB of boost with shelves (see EQ page above).
- Turning EQ Engine back on could restart Android audio without asking.
- One of the 48 kHz put-backs could change the rate without holding the audio tracks.
- With a format other than 16-bit stereo (which this car does not use), the filter assumed 16-bit
  stereo when copying the audio through.

## 0.6.6

See the [0.6.6 release](https://github.com/alexkozler/Gen5W-EQ-Engine/releases/tag/v0.6.6).
