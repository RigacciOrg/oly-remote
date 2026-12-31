# Oly Remote

**Android Wi-Fi remote for Olympus / OM SYSTEM cameras**

**Oly Remote** turns an Android phone into a remote control for Olympus and
OM SYSTEM cameras, over the camera's own Wi-Fi:

- **Live View on the phone:** the camera's real-time image, with the exposure
  values, the focus mode and the exposure warnings updated live.
- **Full exposure control:** P, A, S and M modes (and movie), with ISO, shutter
  speed, aperture, exposure compensation, white balance and drive mode set from
  the phone; the widgets follow what each mode allows.
- **Shooting:** single shots, bursts, movies, a self-timer, tap-to-focus,
  tap-to-shot and the power zoom, with a preview of each shot.
- **Lightweight:** a small native app in Kotlin, built from the command line,
  with minimal dependencies.
- **Open source** (GPL-3.0-or-later), **no ads**, no tracking, no account.

To browse and download the photos on the camera, use the companion app
[Oly ImageShare](https://github.com/RigacciOrg/oly-imageshare): the Play button
in Live View opens it.

## Screenshots

<p>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/010_live_view.png" width="240" alt="Live View screen">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/020_takemode_widget.png" width="240" alt="Takemode widget">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/030_drivemode_widget.png" width="240" alt="Drive mode widget">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/040_zoom_widget.png" width="240" alt="Zoom widget">
</p>

*From left to right: the complete Live View screen, the takemode widget, the
drive mode widget and the zoom widget.*

> **Status (v1.1).** Live View connects to the camera over Wi-Fi (OPC
> "Communication Protocol for Open Platform Camera"): it shows the live JPEG
> stream, fills the widgets from the camera's properties and updates them live
> from the RTP extension header, the widgets and the takemode button change the
> camera's settings, and the shutter works (single shot, burst, movie, preview of
> the last shot), the power zoom, tap-to-focus and tap-to-shot work.

## Main menu

A column of buttons: **Live View** · **Check camera connection** ·
**Settings** · **About** · **Quit**.

**Settings:** *Camera IP address* (default `192.168.0.10`, validated) and *Date
and time synchronization* (default on: set the camera clock to the phone's when
entering and leaving Live View), stored with `androidx.preference` (`Prefs`
object, `res/xml/preferences.xml`). The *Debug*
section has *Enable debug* (default off), *Debug log size* (200/500/1000
entries, default 200; Share sends the newest 300,000 characters) and *View debug log*. The *Shooting* section has *Burst
upper limit* (10/20/50/100/200 frames, default 200) and *Self-timer delay*
(2/6/12/30/60 s, default 6). The *Live View* section
has *Grid over Live View* and *Grid over preview* (both default on, independent
of each other): where the rule-of-thirds lines are drawn.

**Check camera connection:** runs `get_caminfo.cgi` and shows the model and
serial numbers, or a classified error (timeout, refused, unreachable…) with
instructions, plus *Retry* and *Wi-Fi Settings* buttons. It sends the
`OI.Share v2` User-Agent and goes over the Wi-Fi network, as Live View does.

**About:** name, version and build (read from the package), tagline, copyright,
e-mail and project URL (both clickable), licence; third-party credits below a
separator line.

## The Live View screen

A 4:3 frame (the sensor aspect) in the centre, a bar of widgets above and below
it, and a row of primary buttons at the bottom.

| Bar    | Title  | Olympus property | Shows on the button             |
|--------|--------|------------------|---------------------------------|
| top    | ISO    | `isospeedvalue`  | text                            |
| top    | Speed  | `shutspeedvalue` | text                            |
| top    | f-stop | `focalvalue`     | text                            |
| top    | WB     | `wbvalue`        | icon only (list: icon + label)  |
| bottom | EV     | `expcomp`        | text                            |
| bottom | Zoom   | `zoominfo`       | `14mm`; opens the zoom panel    |
| bottom | Drive  | `drivemode`      | short label (icons + text)      |

- **WB without an icon** (custom WB "CWB1"…, or a code not in the table, e.g.
  "999") is drawn with the letter-shaped icons as one icon, at full icon height
  and scaled down to fit a 48x24 box (two icons wide).
- **Drive** list: every entry starts with its icon (Single, Sequential High/Low,
  "⏲C Custom Self-Timer", …).
- Each button shows its **title** and, under it, the current value. If the camera
  does not expose the property (e.g. `zoominfo` on a manual lens without
  contacts) it shows **`-.-`**. A non-motorized lens that reports its focal
  length shows the value but cannot be adjusted (`WidgetState.READ_ONLY`).
- Tapping a button opens a **drop-down next to it** (down from the top bar, up
  from the bottom bar). The list shows the **full labels** and opens
  **scrolled so the current value is centred**.
- **Primary row:** a rectangular **Play** button (opens oly-imageshare, see below), the
  **shutter**, and the round **takemode** button, the same size as the shutter.
  It shows the current mode as an icon or letter glyphs (`SCN`, `ART`; unknown
  values use their first three letters). A tap opens the **takemode list**: one
  narrow column of the same icons at the button's size, no title, centred above
  the button, as tall as the space above it allows (it scrolls beyond that) and
  opened with the current mode centred. TalkBack reads each mode's name.
- **Tap-to-focus:** the `ic_touch` button in the frame's top-right corner; green
  when on. A tap on the image sends
  `exec_takemotion.cgi?com=assignafframe&point=0211x0162`; on
  `<affocus>ok</affocus>` the green AF frame is drawn where the camera put it
  (`<afframepoint>` is its top-left corner, `<afframesize>` its size); if the
  focus fails a red frame shows for 0.75 s. Another tap moves it (a new
  assignafframe). Turning the button off sends `releaseafframe` (a toast if it
  doesn't answer 200; the frame goes anyway).
- **Tap-to-shot:** the `ic_touch_shot` button just below it; green when on. A tap
  sends `starttake&point=…` and continues like the shutter (preview of the shot);
  in a continuous drive mode, holding the finger shoots a burst
  (`starttake&point=…&upperlimit=N`, as the command list nests it) and lifting it
  sends `stoptake`. Off with Live Bulb, Live Time and Live Composite (as in
  OI.Share); the camera's own self-timer modes are blocked with the shutter's toast. The AF part of the reply is stored for the preview (later).
- **Coordinates:** taps are normalized to the image and scaled to `lvqty`
  (e.g. 640×480), as four-digit numbers. Only taps inside `touchactiveframe`
  (desclist, e.g. `0096-0072_0448x0336`) count; while a touch mode is on it is
  drawn as a faint dashed outline.
- **When available:** the two are alternatives (turning one on turns the other
  off, releasing the AF point). Both are disabled until the stream's
  focusinfo reports an AF mode (S-AF, C-AF); MF, a takemode that disallows them
  (movie), or a camera without the command dims them and switches them off
  (`releaseafframe` if a point is assigned), and they stay off when allowed
  again. Leaving Live View also releases an assigned point. Both are hidden over
  a preview and during a burst. The camera drops the touch AF point across a
  preview, so when Live View returns with the green frame shown the last point is
  sent again (`assignafframe`), as OI.Share does. Tap-to-shot is off with Live Bulb
  and Live Time (as in OI.Share).
- **Rule-of-thirds grid:** faint lines over the image (Settings, *Grid over Live
  View*); over a preview they follow *Grid over preview*; during a burst they are
  not drawn.

Widget states come from the camera's property list: `<attribute>get</attribute>`
(or no `set_camprop` command for it) greys the widget but still shows the value;
a property the camera doesn't report shows `-.-`. Tap-to-focus and takemode are disabled if the camera
lacks their commands. A property whose `<enum>` holds a single value (e.g.
`expcomp` in M mode: `0.0`) shows that value, greyed out like a read-only one.
Every inactive widget uses one grey, the same as the titles.

**Per takemode** (`camera/TakeModeRules.kt`, a table laid out like the one below)
some controls are inactive: they show their value in grey and do not open. The
table can only switch a control off; an unknown takemode leaves all active; zoom
is not in it. It follows the takemode on the button.

|                | P   | A   | S   | M   | iAuto | ART | Scene2 |
|----------------|-----|-----|-----|-----|-------|-----|--------|
| focalvalue     | no  | yes | no  | yes | no    | no  | no     |
| isospeedvalue  | yes | yes | yes | yes | no    | yes | no     |
| shutspeedvalue | no  | no  | yes | yes | no    | no  | no     |
| wbvalue        | yes | yes | yes | yes | no    | yes | no     |
| expcomp        | yes | yes | yes | no  | no    | yes | no     |
| drivemode      | yes | yes | yes | yes | yes   | yes | yes    |
| tap-to-focus   | yes | yes | yes | yes | yes   | yes | yes    |
| tap-to-shot    | yes | yes | yes | yes | yes   | yes | yes    |

**Movie** has its own rules. `exposemovie` (P/A/S/M) is to movies what
`takemode` is to photos. Switching from a photo mode to `movie` sends
`set_camprop takemode=movie`, then `set_camprop exposemovie=<the photo mode>`
(only if the camera can set it and lists that mode; a refusal is retried once,
then just logged: the camera keeps its default), then the desclist. The
exposure controls then follow the `exposemovie` the desclist reports:

|                | P   | A   | S   | M   |
|----------------|-----|-----|-----|-----|
| isospeedvalue  | no  | no  | no  | yes |
| focalvalue     | no  | yes | no  | yes |
| shutspeedvalue | no  | no  | yes | yes |
| expcomp        | yes | yes | yes | no  |

WB is always active, drive mode and the touch modes never; without a usable
`exposemovie` only WB is active. The info strip shows the exposure mode after
the focus mode in movie mode: "C-AF, M".

## Changing settings

The widgets and the takemode button are active **only in Live View**; while
connecting, shooting, showing a preview or resuming they are greyed out (an
open list is closed).

| Widget  | Property         | After `set_camprop`          |
|---------|------------------|------------------------------|
| ISO     | `isospeedvalue`  | desclist                     |
| Speed   | `shutspeedvalue` | desclist                     |
| f-stop  | `focalvalue`     | — (affects nothing else)     |
| WB      | `wbvalue`        | —                            |
| EV      | `expcomp`        | —                            |
| Drive   | `drivemode`      | desclist                     |
| Mode    | `takemode`       | desclist                     |
| Zoom    | `ctrlzoom`       | hold-to-zoom panel, below    |

- The new value shows at once, and `POST set_camprop.cgi?com=set&propname=…`
  goes through the command queue while the stream keeps running. Body and
  `Content-Type: text/plain;charset=utf-8` are byte-for-byte OI.Share's
  (CR LF, `5"` sent unescaped).
- **Failure** = an HTTP status other than 200, or an `<errorcode>` in the reply
  (the camera answers `520` + `<errorcode>3001</errorcode>`). The command is
  retried once 0.5 s later; if it fails again a toast says "Could not set … to
  …", and Live View is restarted (stopliveview + the return sequence), which
  brings every widget back to the camera's values.
- The **desclist** updates all widgets, the takemode button and the shutter
  kind. If it reports a different value than requested, a toast says "…: the
  camera set X instead of Y", and the widget shows the camera's value.
- **takemode** is picked from its list like any other widget (picking the
  current mode just closes the list). Only a confirmed takemode becomes the one
  sent again on every return to Live View; after a refused change the restart
  sends the previous one.

## Connecting to the camera

All commands go through one queue, strictly in order; the RTP stream is received
on its own thread. The User-Agent is `OI.Share v2`. Traffic is bound to the Wi-Fi
network, so it works with mobile data on.

**Start** (a "Connecting… n/10" message shows on the frame):

1. `get_caminfo.cgi`: model and serial numbers
2. `get_connectmode.cgi`: anything other than `private`/`OPC` is only logged
3. `get_commandlist.cgi`: if a mandatory command is missing, a toast names it and
   the app returns to the menu. Missing optional commands disable their widget.
4. `switch_cammode.cgi?mode=play`
5. `set_utctimediff.cgi`: only if enabled in Settings and supported; a failure
   just shows a toast
6. `switch_cammode.cgi?mode=rec&lvqty=…`: `0640x0480` if offered, otherwise the
   largest size below it (or the smallest above)
7. `get_camprop.cgi?com=desc&propname=desclist`
8. POST `set_camprop.cgi?com=set&propname=takemode` with the current takemode
   (`P` if unknown); skipped if unsupported
9. `get_camprop.cgi?com=desc&propname=desclist` again: this one is complete
10. `exec_takemisc.cgi?com=startliveview&port=…` on a UDP port chosen by the OS
    (the socket is open before the command is sent)

**Stop** (Back, or the app goes to the background): `stopliveview`, stop the
receiver, `mode=play`, `set_utctimediff` (same conditions as above), `mode=play`,
then back to the menu. If a command fails, the rest are still attempted, and a
single toast reports what failed.

**Errors:** a failed command, an unexpected reply, or a stream that stops (no
packets for 3 s; 8 s to start) runs the same commands as recovery, then returns
to the menu with a toast. Failures before step 4 return to the menu directly,
since the camera mode hasn't been changed yet. If the camera can't be reached,
the remaining commands are skipped. If you leave during the start sequence, it
stops at the next step and the stop sequence follows.

**Stream:** a JPEG frame is the run of packets from the first one (X=1, with the
extension header) to the marker (M=1). A frame is dropped whole if a packet is
missing, the timestamp changes early, or the data isn't FFD8…FFD9. Frames are
decoded on the receiver thread into a pool of three reused bitmaps. The screen
always shows the newest frame, and frames are skipped if it falls behind.

## Live Bulb and Live Time

With the Speed widget on `livebulb` (shown as **B**; `livetime` **T**, `livecomp` **C**) the shutter shows a **B** and works like
holding a cable release; on `livetime` it shows a **T**: a press starts the
exposure (the icon turns to a stop square), the next press stops it. On the
wire the two are the same (as captured from OI.Share):

- Selecting one sends `set_camprop shutspeedvalue=livebulb` (or `livetime`); the
  camera itself then forces `drivemode` to `lowvib-normal` (the drive widget
  turns read-only), drops ISO Auto and caps ISO at 1600; the desclist shows it.
- **Start** (Bulb: press; Time: first press):
  `starttake&exposuremin=<bulbtimelimit>`. The reply comes at once. Live View
  keeps running at about 2 frames/s, the picture building up as on the camera;
  "Exposure: MM:SS" counts in the info strip, in red. Other controls are disabled.
- **Screen updates:** the stream's `liveaddinfo` (ID 15) reads
  `0018 000N 01f4 0000`: at most 24 updates, N so far, one every 500 ms. After
  the last one (about 12 s) the camera stops sending frames, but the exposure
  goes on: the frame then shows "Display paused, exposure continues".
- **Stop** (Bulb: release, or any end of the touch; Time: second press; either:
  leaving Live View): `stoptake`. The frame is darkened with "Processing…": the
  camera does noise reduction with the stream silent. It is done when the
  stream's `mntmediainfo` (ID 3) "writing" bit (0x20) clears: it goes
  0x02 → 0x22 at the start of the exposure and back about the exposure time
  plus 2 s after the stop (captured: 4 s → 5.9 s, 19 s → 21.4 s). Without that
  flag the app waits for the frames to resume; at most the exposure time again
  plus 15 s. Then the usual `stopliveview`, `getrecview`, preview.
- **Time limit:** `bulbtimelimit` (desclist, minutes, set in the camera menu).
  One second before it the app sends `stoptake` itself, with a toast
  "Exposure limit reached (N min)", and goes on as after a stop.
- No self-timer (its drive entries are hidden) and no tap-to-shot in these
  modes. Back during the exposure is ignored: "Release the shutter first" (Bulb)
  or "Stop the exposure first" (Time).

## Live Composite

With the Speed widget on `livecomp` (**C**) the shutter shows a **C** and takes
three presses, as on the camera (captured from OI.Share). Its messages are shown
over the frame:

| Stage | Over the frame | A press does |
|---|---|---|
| Idle | "Press shutter button once to prepare for composite shooting" | `starttake&exposuremin=180` (OI.Share sends the camera's 3 h limit, not `bulbtimelimit`): the reference image |
| Reference | "Taking the reference image…", frame darkened | — (reply `take ok`, `affocus none` after ~1.3 s; no AF) |
| Ready | "Ready for composite shooting." | the same `starttake` again: AF, then compositing |
| Compositing | — (Live View updates once per composited exposure; "Exposure: MM:SS") | `stoptake`: its reply (after the last exposure, ~3 s) carries `<expnum>` |

- **After the stop:** "Processing…" until the `mntmediainfo` writing bit clears
  (~1.5 s after the reply), then `stopliveview`, `getrecview` and the preview,
  with a toast "Live Composite: 39 exposures".
- **Ready:** the stream's `nrimage` (ID 20) is `0001 0000` while the camera holds
  the reference. Aperture and white balance can still be changed, and
  tap-to-focus works; the Speed widget too, but any other speed drops the
  reference (that is how OI.Share cancels: the camera saves nothing). ISO and the
  other widgets are disabled (in OI.Share an ISO change also cancels it).
- **Back when ready:** the app sets the last plain speed (or `livebulb` if none
  is known), then `livecomp` again: back to Idle. Leaving Live View when ready
  does the same; while compositing it sends `stoptake`.
- **Limits:** the app stops by itself one second before 180 minutes. No
  self-timer, no tap-to-shot; the touch-AF button is enabled only when ready
  (in Idle it is off, and a point set before is released; after a composite only
  once Live View runs again, as OI.Share: with the preview shown the camera answers
  `releaseafframe` with HTTP 520; while the reference
  is taken and while compositing it is disabled). The idle message also shows
  when Live View starts with the camera already on `livecomp`, and after each
  composite.
- Selecting `livecomp` the camera forces `noisereduction` to `on`; it also sets
  the stream's exposure warning, which the info strip shows as reported.

## Self-timer

The camera can't be triggered over Wi-Fi in its own self-timer drive modes
(`lowvib-selftimer`, `customselftimer`, …), so the app has its own:

- **At start**, if the desclist reports a self-timer drive mode, the app sets
  `drivemode` to the first mode in the camera's list that isn't one (`normal`),
  after the takemode and before the desclist and Live View.
- **The drive list** leaves out the camera's self-timer modes and adds, at the end
  as in the camera menu, an entry for each mode containing `normal` (`normal`,
  `lowvib-normal`, `silent-normal`): the same labels with the self-timer icon in
  front. Picking one sets that camera mode (no command if already set) and turns
  the app's self-timer on, for this Live View session only; it goes off if the
  camera leaves its "normal" modes.
- **The shutter** shows the self-timer icon. Releasing it starts a countdown (the
  *Self-timer delay* setting), shown as a large number over the frame. A short
  beep (1000 Hz, 150 ms) on each of 4, 3, 2, 1; at 0 a higher, longer one
  (1500 Hz, a fifth above; 600 ms) as the usual `starttake` goes out. The tones are generated
  (`camera/Beeper.kt`) and follow the notification volume. Tap-to-shot counts down the same way, then
  `starttake&point`.
- **During the countdown** only the shutter works, showing a stop square: a press
  stops the countdown. Widgets, takemode, zoom, the touch buttons and the play
  button are disabled. Leaving Live View or the app also stops it.

## Long exposures

While a single shot with an exposure over 1 s is taken (the camera's live speed
from the stream, else the setting; e.g. 1.3" and longer), the frozen frame is
darkened and "Waiting for exposure to complete…" is shown until the preview
arrives.

As captured from OI.Share (4", noise reduction auto): `starttake` replies only
when the shot is done, after AF, exposure and noise reduction (8.75 s), with the
stream silent all the while. So the reply is what ends the wait; the stream has
nothing to tell before it. The calculated time is only the reply's timeout (see
Shutter).

The exposure for that timeout is the longer of the desclist `shutspeedvalue` and
the stream's current speed (RTP #8). In P, A, iAuto … the camera picks the speed
and the desclist keeps the S/M setting (captured: `250` while A exposed 8", so
the reply was given up after 10 s); there 25% is added, as the camera may meter
again while focusing. If the reply still times out, the app sends nothing more
(the camera answers nothing else meanwhile) and waits, as long again (at least
20 s), for the stream to show the writing flag set and cleared, or without the
flag for frames to come back; then `stopliveview`, `getrecview` and the preview
as usual. Only if neither shows up: "Photo not taken" and back to Live View.

About 0.3 s after the reply the stream resumes, with the `mntmediainfo`
"writing" bit (0x20) set until the card write ends (captured: 0.4–0.5 s; the
shot counter `maxtakenum` drops on the same frame). OI.Share sends
`stopliveview` only after that, and so does the app, for every single shot and
tap-to-shot: it waits for the bit to clear, at most 3 s; if no frame shows the
bit within 1 s (a camera without it) it goes on at once.

## Play button and Back

- **Play** opens [oly-imageshare](https://github.com/RigacciOrg/oly-imageshare)
  (`org.rigacci.olyshare`) on its main screen, to browse and download the
  photos. Oly Remote first closes the Live View session (stopliveview, stream;
  at most 1.5 s), then starts it; oly-imageshare switches the camera to
  playback itself and back to rec when it closes. Coming back lands on the main
  menu. Enabled in Live View and over the preview only (not while shooting,
  recording, resuming or counting down). If oly-imageshare isn't installed (or
  is disabled) a dialog says so, with a link to its page. The manifest declares
  only that package in `<queries>` (Android 11+ package visibility).
- **Back** (also the predictive back gesture):

  | On screen          | Back                                         |
  |--------------------|----------------------------------------------|
  | Preview            | closes it (as the blue shutter)              |
  | Self-timer counting| stops the countdown                          |
  | Zoom panel open    | closes the panel (other lists close as well) |
  | Recording a movie  | ignored: toast "Stop recording first"        |
  | Live Bulb exposing | ignored: toast "Release the shutter first"   |
  | Live Time exposing | ignored: toast "Stop the exposure first"     |
  | Live Composite: reference | ignored                               |
  | Live Composite ready | drops the reference (see Live Composite)   |
  | Live Composite running | stops it (as the third press)            |
  | Anything else      | leaves Live View, back to the main menu      |

## Power zoom

The Zoom button opens a wide panel above it: **−** · zoom level · **+**.

- **Hold** + to zoom in (`exec_takemisc.cgi?com=ctrlzoom&move=telemove`), −
  to zoom out (`move=widemove`); **release** sends `move=off` (captured from
  OI.Share: empty 200 replies, the lens moves until `off`). A short tap nudges.
  One button at a time; a short vibration confirms the press.
- `off` is always sent: on release, on a cancelled touch, when a button greys
  out at the end of the range, when the panel closes, before any other command,
  and at the end of the session. If it fails it is retried; if it is lost the
  lens just stops at the end of its range.
- The level is an indicator only, fed by the stream's `zoominfo`: track
  wide..tele on a logarithmic scale, the current focal length in whole mm under
  it (with `×N` while the digital teleconverter is on). − greys out at the wide
  end, + at the tele end.
- Usable in Live View (not while recording: the camera answers `ctrlzoom` with
  HTTP 520 `<errorcode>1004</errorcode>`), not while a green touch AF frame is
  shown (the camera ignores `ctrlzoom` while it holds an `assignafframe` point;
  turning touch AF off releases it), with a motorized zoom (zoominfo flag
  bit 0), a known range, and `ctrlzoom` in the command list; otherwise the Zoom
  button only shows the focal length.
- The panel is not modal: a tap outside closes it and also reaches what's
  under it, so you can zoom and press the shutter straight away. A tap on the
  Zoom button itself just closes it (the button toggles the panel).

## Live values (RTP extension header)

Every frame's extension header (`opc/LiveInfo.kt`) is a list of fields: function
ID (16 bits), length in 32-bit words (16 bits), data; big-endian. Each wanted
field is compared with the previous frame's bytes and decoded only if it
changed; the screen thread hears only of changed fields (most frames: none).
Measured on the JVM: ~90 ns per frame when nothing changes, ~0.5 µs when fields
change, i.e. negligible next to the JPEG decode, so every frame is decoded (also
while shooting). Framesize (ID 1) changes every frame and is skipped.

| ID  | Field            | Decoded as                                               |
|-----|------------------|----------------------------------------------------------|
| 2   | afframeinfo      | AF result + frame; the last success is stored with its time (for the preview, later) |
| 3   | mntmediainfo     | bit 0x20 "writing": set during a Live Bulb / Live Time until its processing ends |
| 5   | maxtakenum       | "Maximum Shots: N" (photo modes)                         |
| 8   | shutspeedvalue   | min/max/current fractions -> `60"`…`16000`, snapped to the known speeds (10/10 = `1"`); live modes send a code as both numerator and denominator: 0xFFFE `livebulb`, 0xFFFD `livetime`, 0xFFFB `livecomp` |
| 9   | focalvalue       | ×10: 35 -> `3.5`, 220 -> `22`; 0 = no lens (`-.-`)       |
| 10  | expcomp          | signed ×10: -17 -> `-1.7`                                |
| 11  | wbvalue          | first 32-bit word: the WB code (same as the desclist)    |
| 12  | isospeedvalue    | value (0xFFFE = `LOW`), Auto flag, extended-ISO warning  |
| 15  | liveaddinfo      | Live Bulb / Live Time screen updates: max, count, interval ms; all used = "Display paused" |
| 16  | expphotowarning  | two 16-bit words: exposure, metering                     |
| 17  | focusinfo        | 0 `S-AF`, 1 `C-AF`, 2 and 7 `MF`                         |
| 18  | zoominfo         | flags (bit 0 = motorized), wide, current, tele, digital  |
| 19  | maxmovietime     | first 32-bit word, seconds (ID 106 if 19 is absent)      |
| 20  | nrimage          | `0001 0000` while Live Composite holds its reference image (debug log) |

- **Widgets** keep a *setting* (the user's pick or the desclist's value: commands
  and list centring use it) and the camera's *reading*, which the button and the
  readout in the frame show, even when the widget is disabled. After a pick the
  reading is ignored for 0.25 s, so frames still carrying the old value don't
  make the button flicker. ISO shows e.g. `1250` or `LOW` while `Auto` stays
  selected, and its title becomes **ISO-A** while ISO is automatic.
- **Ranges** trim the lists: F-numbers to the lens, speeds to the camera's
  slowest..fastest, EV to its limits. `livebulb`/`livetime`/`livecomp` are kept
  (only if the desclist lists them). A setting outside the range is kept, and the
  list opens on the nearest option. In M mode `expcomp` (desclist `0.0` only)
  stays read-only and shows the metered value.
- **Zoom** shows the current focal length (`14mm`), `-.-` when 0.
- **Info strip**, right under the top widgets (the frame is centred in the
  space below it; the band follows the system font size): left
  "Maximum Shots: N", or in movie mode "Maximum Rec. Time: HH:MM:SS" (the red
  recording timer while recording), with the focus mode under it; right
  "Exp: ●", yellow-orange for the exposure warning, red when the metering warning
  is on too, with "ISO: ●" (yellow-orange, extended-ISO warning) under it.
- **Over the preview** of a shot the readout in the frame and the whole info
  strip are hidden; they come back with Live View.
- **Debug log:** with debug on, each changed field is recorded with its raw
  bytes (at most once a second per field).

Logs use the tag `OlyRemote`: `adb logcat -s OlyRemote` shows every command and
reply.

## Shutter

The round shutter button has a white border. It is red with the icon of what it
will do, or blue while a preview is shown. Its mode comes from `takemode` and
`drivemode`:

| Mode | When | Icon | A press does |
| --- | --- | --- | --- |
| Single | otherwise | `ic_mode_photo` | `starttake`, wait for the card write, `stopliveview`, `getrecview` → preview |
| Burst | `drivemode` contains `continuous` | `ic_shooting_sequential` | hold: `starttake&upperlimit=N`; release: `stoptake`, `stopliveview`, `getrecview` → preview |
| Movie | `takemode` = `movie` (wins over burst) | `ic_mode_video`, `ic_square` while recording | toggles `startmovietake&limitter=-1&liveview=on` / `stopmovietake` |
| Preview | the last shot is shown | `ic_eye_slash_solid` (blue) | back to Live View |

- **Back to Live View** (after a preview, or after a failed shot): desclist (all
  widgets but takemode), POST takemode with the app's value, desclist again,
  `startliveview` on a new port. If the camera reports another takemode, a toast
  says so and the app adopts it.
- **During a burst** the frame is black with "Burst shooting" / "Release button
  to resume Live View" on two lines, centred. Frames are not decoded. Releasing anywhere, or a cancelled
  gesture, stops the burst; a release before the camera answers still sends
  `stoptake` right after `starttake`.
- **While recording** the stream keeps running, and "Rec: MM:SS" in red is shown
  in the info strip above the frame, in place of "Maximum Rec. Time" (counted on the phone).
- **Shot failures:** if `starttake` doesn't answer `<take>ok</take>`, or
  `startmovietake` fails, a toast says so and Live View restarts
  (`stopliveview` + the return sequence); a failed burst start also sends
  `stoptake`. If `getrecview` fails or isn't a JPEG: toast, back to Live View.
- **Retries:** `stopliveview`, `stoptake` and `stopmovietake` are retried 3 more
  times, 0.5 s apart, whatever the failure. If they still fail, the recovery
  sequence runs and the app returns to the menu.
- **Leaving Live View** while recording, during a burst or a Live Bulb / Live Time sends
  `stopmovietake` or `stoptake` before the usual stop sequence.
- **Timeouts:** `starttake` 2 × exposure + 10 s (noise reduction can take as long
  as the exposure; unknown = as for 60 s), plus the anti-shock delay before the exposure: `lowvibtime` with a
  `lowvib-*` drive mode, `SilentTime` with a `silent-*` one (desclist, ms; -1 =
  off), up to 30 s. `stoptake` and `stopmovietake` 60 s, `getrecview` 30 s,
  `startmovietake` 10 s, other commands 5 s. The stream watchdog is paused while
  the camera is shooting, saving or exposing.
- **Not available yet** (dimmed; a tap shows a short toast): the
  camera's own self-timer modes if the camera is
  set to one anyway. Also dimmed if the camera lacks the commands
  (`stoptake` for burst, `startmovietake`/`stopmovietake` for movie); without
  `getrecview` there is no preview.

## Debug log

For cameras that don't respond as expected, especially other models: with
*Enable debug* on, the app keeps the last N exchanges in a ring buffer, and
*Settings → View debug log* shows them and can share them through the standard
Android share sheet.

```
16:04:12.42 → POST set_camprop.cgi?com=set&propname=takemode | <?xml version="1.0"?>\r\n<set>\r\n<value>M</value>\r\n</set>\r\n
16:04:12.49 ← 200 www/unknown 70ms <?xml version="1.0"?><response><drivemode>normal</drivemode>…(+57)
16:04:13.02 ✗ exec_takemisc.cgi?com=startliveview&port=50123: SocketTimeoutException Read timed out (5003ms)
16:04:13.40 · RTP receiver ended: 412 frames, 3 dropped, 0 invalid packets
```

- **Entries:** `→` request (method, query and POST body, at most 256 chars) ·
  `←` reply (HTTP code, Content-Type, time taken, body if it's text, at most
  2048 chars) · `✗` no usable reply (unreachable, timeout) · `·` session event ·
  `!` warning or error. Time is `HH:MM:SS.cc`. Control characters are shown as
  `\r` `\n` `\t` `\xNN`, so each entry is one line. A trimmed entry ends with
  `…(+N)`, N being the characters cut. Whether a body is text is decided from its
  bytes, not from its Content-Type, because the camera labels XML as
  `www/unknown`. RTP packets aren't logged one by one (about 600 per second);
  the stream's start, end and frame/drop counts are logged instead.
- **Full replies:** caminfo, commandlist and desclist from the last session are
  kept untrimmed and added at the end. They're what's needed to support a new
  camera model.
- **Header:** app version, phone and Android version, camera model, commandlist
  version, and settings.
- **Sharing** masks the serial numbers (`<Serial1>***</Serial1>`); they stay
  visible on screen. Shared text is capped at 300,000 characters, dropping the
  oldest entries first.
- **Kept across restarts:** the log is saved to a file when a Live View session
  ends and when the app crashes (the crash itself is logged). When the in-memory
  log is empty, the viewer shows that saved copy. *Clear* empties both.
- **Overhead:** with debug off, about 25 ns per command (one null check). With
  debug on, about 0.15 ms to record an 8 KB reply on a desktop JVM, a few
  hundred KB of memory at most, and nothing added to the image stream. No new
  libraries.

## Architecture

Only **`LiveViewActivity` uses Jetpack Compose**; the menu / Settings / About
screens stay on plain Android Views.

```
org.rigacci.olyremote
├── MainActivity, AboutActivity, ConnectionActivity                     (Views)
├── SettingsActivity, SettingsFragment, Prefs                           (AndroidX preference)
├── LiveViewActivity                                                    (Compose host)
├── opc/                         the protocol, plain Kotlin (testable on a desktop JVM)
│   ├── OpcHttpClient.kt         GET/POST, timeouts, User-Agent, error types
│   ├── OpcRequests.kt           request strings, set_camprop body, utctime/diff
│   ├── OpcXml.kt                caminfo, connectmode, desclist, funcidlist parsers
│   ├── CommandList.kt           get_commandlist tree, mandatory/optional checks, lvqty
│   ├── Rtp.kt                   RTP header + JPEG frame reassembly
│   ├── LiveInfo.kt              RTP extension header decoder (changed fields only)
│   ├── RtpReceiver.kt           UDP thread with watchdog
│   ├── LiveViewSession.kt       start / stop / recovery sequences, command queue
│   ├── OpcTrace.kt             hook for the debug log (null when off)
│   └── OpcLog.kt
├── camera/
│   ├── CameraProperty.kt        CameraProperty (Olympus API names), WidgetState,
│   │                            LabelPart, PropertyOption, EnumParam | RangeParam
│   ├── PropertyLabels.kt        <enum> parsing + WB / drivemode / takemode tables
│   ├── DescMapping.kt           desclist -> widgets (read-only, "-.-", fallbacks)
│   ├── LiveValues.kt            live readings, range trimming, zoom widget
│   ├── TakeModeRules.kt         widgets active per takemode
│   ├── CameraController.kt      interface the UI depends on
│   ├── OlympusCameraController.kt  the real camera: session -> Compose state, frames
│   └── FakeCameraController.kt  simulated camera, for UI work without a camera
├── debug/
│   ├── DebugRecorder.kt         ring buffer, escaping, trimming, export (plain Kotlin)
│   ├── DebugLog.kt              settings, header, saved copy, crash hook
│   └── DebugLogActivity.kt      viewer with Share / Clear
└── ui/
    ├── LiveViewScreen.kt            bars, live frame, primary row, drop-down overlay
    ├── ControlChip.kt              one bar button (title + short label / "-.-")
    ├── CameraParameterSelector.kt  option lists (centred on current), takemode list
    ├── ZoomPanel.kt                power zoom: hold − / +, level indicator
    ├── LabelView.kt                renders labels: text, icons, glyph strings, [icon]
    └── GlyphMetrics.kt             GENERATED letter-glyph widths (tools/svg2vd.py)
```

- **Names follow the Olympus API.** `CameraProperty.ISO_SPEED_VALUE` has
  `apiName = "isospeedvalue"`, `SHUT_SPEED_VALUE` is `"shutspeedvalue"`, and so on.
- **Labels are data.** A label is a list of `LabelPart`s (`Text`, `Icon`,
  `Glyphs` for the letter-shaped icons, and `Bracketed` for `[icon]`). Each
  `PropertyOption` has a `shortLabel` for the button and a `fullLabel` for the
  list. One camera value can produce two entries (the app's self-timer entries
  share the `apiValue` of their "normal" mode, with a `timer:` key).
- **The UI depends only on `CameraController`.** `LiveViewActivity` uses
  `OlympusCameraController`; `FakeCameraController` remains for UI work.
- **The `opc` package has no Android dependencies** (logging goes through
  `OpcLog`, and Wi-Fi binding is passed in), so it runs on a desktop JVM.
  `tools/protocol-tests/run.sh <replies-folder>` checks the parsers against
  captured camera replies. It also runs the session against a simulated camera
  (local HTTP server + RTP sender) in nine scenarios: normal start/stop, a lost
  packet, a stalled stream, a missing mandatory command, HTTP 500 mid-start,
  leaving during start, sync off, the camera disappearing, and no camera at all.
  It also tests the debug recorder, both on its own and attached to a session,
  and the shooting sequences: single shot, a failed take, burst (also released
  early), `stoptake` retries and failure, movie with a 6 s `stopmovietake`,
  leaving while recording or bursting, a different takemode after a shot, a bad
  preview, and actions ignored in the wrong phase. Finally the widget commands:
  set + desclist, the three without desclist, a refusal then success, two
  refusals (restart), `<errorcode>` with HTTP 200, a value not applied, takemode
  kept across a resume, a refused takemode, and a set ignored outside Live View.
  Then the power zoom: press/release, a lost release (`off` before the next
  command and at teardown), and zoom ignored during the preview. Then touch:
  coordinates and `touchactiveframe`, assignafframe (focused / failed, on the
  captured replies), releaseafframe (and a non-200), the release at teardown,
  tap-to-shot and the tap-to-shot burst. Then `exposemovie` when switching to
  movie: sent between takemode and desclist, not sent from a mode it doesn't
  list, and a refusal that doesn't restart Live View. Then the camera's own
  self-timer at start: switched to `normal` before Live View, and left alone
  otherwise. Then Live Bulb (the simulated camera pauses the stream and raises
  the writing flag like the captured one): press/release, the wait for the flag
  (or, without it, for the frames to resume), and `stoptake` when leaving.
  And the takemode tables: photo modes (56 cells) and movie by `exposemovie`
  (16 cells), plus unknown modes and movie without a usable `exposemovie`.
  And the RTP extension-header decoder, on headers captured from a real stream
  (`rtp-extension-samples.txt`) plus edge cases, with its cost per frame.

## Icons

The UI icons are your SVGs, converted into Android `VectorDrawable` XML. They
are single-colour and get tinted in the app. The sources live in `art/`, and
two scripts regenerate the resources:

```bash
pip install svgelements pillow                      # one-time

# SVGs -> res/drawable/*.xml, plus ui/GlyphMetrics.kt (letter widths for kerning)
python3 tools/svg2vd.py art/icons app/src/main/res/drawable \
        app/src/main/java/org/rigacci/olyremote/ui/GlyphMetrics.kt

# Launcher icons (adaptive foreground/monochrome + legacy) from the artwork
python3 tools/appicon.py art/retro-camera-with-shutter-remote.png app/src/main/res
```

SVG requirements: one `<g transform="translate(x,y) scale(s)">` holding one
`<path fill="currentColor">` (Inkscape's extra `<defs>`/`<namedview>` are
ignored). The `viewBox` starts at `0 0` and is normally `0 0 24 24`. The
**height is always 24**; a glyph that is too wide for the square may use a wider
viewBox instead of being scaled down (`ic_letter_upper_w` is `0 0 30 24`). The
converter keeps each icon's viewport and records it in `GlyphMetrics.kt`, so all
letters share the same scale. All the UI icons are generated from `art/icons`.

Wide viewBoxes are meant for letter glyphs, which the app draws at their own
width. A non-square icon used as a plain `Icon` in a square slot is shrunk to
fit and comes out smaller than its neighbours.

## Dependencies

Jetpack Compose via the BOM: `activity-compose`, `compose.ui`,
`compose.ui-graphics`, `compose.material3`. These are mostly pure-JVM, but
Compose's graphics layer pulls in `androidx.graphics:graphics-path`, which ships
one native library (`libandroidx.graphics.path.so`). Without the NDK, the build
packages it unstripped, hence the "Unable to strip" warning. **16 KB pages:**
Google Play will require 16 KB page-size support for app updates from February
2027, so check the release APK with `zipalign -c -P 16 -v 4 <apk>` (build-tools
35+). If that native library fails the check, update the Compose BOM.
The Compose compiler is the
`org.jetbrains.kotlin.plugin.compose` Gradle plugin, versioned with Kotlin
(2.2.20). The `release` build turns on R8 (`isMinifyEnabled` /
`isShrinkResources`), which also drops icons that are still unused.

## Build & run (command line, no Android Studio)

```bash
# One-time SDK setup
export ANDROID_HOME=$HOME/Android/sdk
sdkmanager "platform-tools" "platforms;android-36" "build-tools;36.0.0"
echo "sdk.dir=$HOME/Android/sdk" > local.properties

./gradlew clean assembleDebug
# -> app/build/outputs/apk/debug/oly-remote-0.7-build7-universal-debug.apk

./gradlew installDebug
adb shell am start -n org.rigacci.olyremote/.MainActivity
```

`compileSdk = 36`, `minSdk = 24`, `targetSdk = 36`, Java 17, Kotlin 2.2.20,
AGP 8.11.0. The version lives in `app/version.properties`; run `./gradlew
bumpBuild`, `bumpVersion` or `bumpMajor` as a separate command before building.

## Next step

- Show the AF result on the preview of the shot (stored from `afframeinfo`).

## License

Copyright (C) 2026 Niccolo Rigacci niccolo@rigacci.org

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version (GPL-3.0-or-later). See the
LICENSE file for details.

Project page: https://github.com/RigacciOrg/oly-remote

## Credits

- The "eye slash" icon (`art/icons/ic_eye_slash_solid.svg`, used on the shutter
  while a preview is shown) is from [Font Awesome Free](https://fontawesome.com)
  by Fonticons, Inc., licensed under
  [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). It was converted to
  an Android vector drawable. The same note is in the app's About screen.
