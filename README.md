# Pulse

A small Android app that reads your heart rate through the phone camera. Put a fingertip over
the rear camera with the flashlight on, hold still for 30 seconds, and it shows your pulse.

No ads, no accounts, no analytics, and no network permission at all. The only permission it asks
for is the camera. Readings stay in the app's private storage, and Android cloud backup is
turned off for it.

![Pulse measuring 77 BPM: a red glowing heart shows the camera view, with a live pulse trace below](https://raw.githubusercontent.com/kevroy314/pulse/main/docs/screenshot-small.png)

## Install

Download the latest `.apk` from [Releases](https://github.com/kevroy314/pulse/releases) on your
Android phone (8.0 or newer) and open it. The first time, Android asks you to allow installs from
your browser. Updates install over the top and keep your history.

## How to use it

1. Tap Start. The flashlight comes on.
2. Rest a fingertip over the camera lens and the flash together. The heart-shaped window shows
   what the camera sees, live. When the fingertip is placed well, the heart glows an even red
   and its outline turns green. If your phone has more than one rear lens, a "Switch lens"
   button sits under the heart. Use it until the heart glows, since the lens the phone picks by
   default isn't always the one next to the flash. The choice is remembered. Don't press hard, since that squeezes the blood out of the
   fingertip and flattens the signal.
3. Keep still. It takes a couple of seconds to settle the camera, then a few more before a
   number appears. A number only shows once the signal has been steady for a while.
4. After 30 seconds of signal (or when you tap Stop) you get the result, a signal-quality
   score, and the option to tag and save it.

Lifting your finger pauses the measurement. Put it back and it carries on.

The trace under the number moves with every camera frame, so you can see straight away whether
a fingertip position gives a clean pulse. It is gray while no fingertip is detected. It is only
a picture: the heart rate itself is worked out separately from 8-second windows of signal.

## Accuracy

Pulse is not a medical device, and the app says so.

Camera heart rate (photoplethysmography) seems to work well when you sit still with a warm
hand. Published comparisons of phone camera apps against ECG or chest straps generally land
within a few beats per minute at rest. It gets worse with movement, cold fingers, pressing
too hard, very fast rates, and irregular rhythms. It can't detect arrhythmias and shouldn't be
used to.

What has been checked so far:

- The signal processing is unit-tested on synthetic pulses from 45 to 190 BPM with noise,
  drift, heart-rate variability, frame-time jitter and dropped frames. It lands within 3 BPM
  in all 120 test runs. Pure noise never produces a number.
- The full app was run on an Android emulator with a simulated fingertip, and the camera
  pipeline was run there with the emulator's fake camera.
- **It has not yet been checked against a real finger on a real phone.** The finger-detection
  thresholds in particular are educated guesses until then. The plan is to compare a few
  readings with a watch, and to keep the raw signal from those (see below) so they become
  regression tests.

The signal quality score combines how periodic the signal is, how regular the beats are, and
whether two independent estimates agree. Below "fair" the result is flagged as a rough guide.

## How it works

Each camera frame (about 320x240, 30 fps) is reduced to the average red, green and blue of its
center. With the flash shining through a fingertip the frame is bright red and nearly uniform,
which is how the app knows a finger is there. Each heartbeat pushes more blood into the
fingertip, which absorbs a bit more light, so the red level dips slightly with every beat.

Once a finger is detected, auto-exposure and white balance get a second to adjust and are
then locked (on phones that allow it), so the camera stops correcting away the very changes
being measured. Then, over a sliding 8-second window:

1. Resample the frames onto an even 30 Hz grid (frames never arrive exactly on time).
2. Remove the linear trend, then band-pass filter 0.7 to 4 Hz (42 to 240 BPM), forwards and
   backwards so there is no delay.
3. Estimate the period from the autocorrelation peak. Multiples of the period also correlate,
   so it prefers the shortest lag that is nearly as strong, or that has a matching peak at
   twice its lag.
4. Separately, detect individual beats and measure the intervals between them. Their
   regularity, and how well they agree with step 3, go into the quality score.
5. Show a number only when the last three estimates are confident and within 5 BPM of each
   other. The final result is the median of all steady estimates.

All of this lives in `app/src/main/java/com/kevinhorecka/pulse/dsp/` as plain Kotlin with no
Android dependencies. `MeasurementSession` is the whole measurement as a state machine fed one
frame at a time, so recorded or synthetic frames drive it exactly the way the camera does.

## Building

Needs JDK 17 and the Android SDK (compileSdk 35). minSdk is 26 (Android 8).

```bash
./gradlew testDebugUnitTest     # signal-processing tests
./gradlew assembleDebug         # debug APK, with a "Simulated finger" button for emulators
```

Release builds are signed with a key that is not in this repository. Copy
`keystore.properties.example` to `keystore.properties`, point it at your keystore, then:

```bash
# bump versionCode and versionName in app/build.gradle.kts first
RELEASE_NOTES="what changed" ./build_release.sh
```

That runs the tests, builds a minified release APK, checks it is signed with the release key
and asks for no network permission, then publishes it with `tools/publish_release.py` to a
folder that `tools/serve_releases.py` serves as a small download page.

## Testing with real recordings

On the result screen, tick "Also keep the raw signal file" before saving. The frame-by-frame
color values are written to the phone at
`Android/data/com.kevinhorecka.pulse/files/recordings/`. To turn one into a test:

```bash
adb pull /sdcard/Android/data/com.kevinhorecka.pulse/files/recordings/pulse-20261221-170052-app72.csv \
  app/src/test/resources/recordings/resting_watch-61.csv
```

Name it with the reference heart rate (from a watch or chest strap) after the last `-`. The
test `realRecordingsMatchTheirReference` replays every recording there and fails if the app's
answer is more than 5 BPM off. `simulated_emulator-72.csv` is a synthetic one saved from the
emulator, there to prove the export and replay path.

## License

[PolyForm Noncommercial 1.0.0](LICENSE.md). Use it, change it and share it for anything except
commercial purposes. Because of that one limit it is source-available rather than open source in
the strict sense.
