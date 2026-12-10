<img src="docs/icon.png" width="96" align="right" alt="Shake Light icon">

# Shake Light

Shake Light is an Android app that toggles the flashlight when you shake the phone, like the
"chop chop" gesture on Motorola phones. It works in any state: screen on, screen off, or
locked.

## Install

1. Download `shakelight.apk` from the
   [latest release](https://github.com/taxfromdk/android_shake_light/releases/latest) on the
   phone.
2. Open the file and allow "install unknown apps" for the app you opened it from. Play Protect
   may warn about an unknown developer; choose to install anyway.
3. Open Shake Light and turn on **Shake to toggle flashlight**.
4. Tap **Allow running in background** and accept. Without this the phone will eventually stop
   the shake detection.

Requires Android 10 or newer and a phone with a flashlight.

## Use

Chop the phone twice, like a karate chop. The flashlight turns on. Do it again to turn it off.

The phone vibrates once when the light turns on and twice when it turns off, so you can tell
the state without looking. Three long pulses mean the shake was recognised but refused,
usually because the camera is open.

## Settings

<img src="docs/screenshot.png" width="270" align="right" alt="Settings screen">

| Setting | What it does | Default |
| --- | --- | --- |
| Shake to toggle flashlight | Turns shake detection on or off. | Off |
| Sensitivity | How hard each chop must be. Left needs a hard shake, right accepts a light one. | 6 of 9 |
| Cool-off period | How long further shakes are ignored after one is recognised, 0 to 1 second. | 0.2 s |
| Vibrate when turning on | One pulse when the light turns on. | On |
| Vibrate when turning off | Two short pulses when the light turns off. | On |
| Vibrate when a shake is refused | Three 200 ms pulses when the light cannot be switched. | On |

### The live graph

The graph shows shake strength over the last 3 seconds, so you can set the sensitivity by
feel:

- The **trace** is the strongest acceleration on any one axis, with gravity removed.
- The **dashed line** is the current sensitivity threshold. It moves with the slider.
- A **solid vertical bar** marks the moment a shake was recognised.
- The **shaded band** after a bar is the cool-off period.

A shake needs four quick peaks above the dashed line, not one. Shake the phone the way you
normally would and move the slider until the peaks clear the line comfortably.

### Choosing a cool-off

With a short cool-off, one long shake can count as two and turn the light on and straight off
again. If that happens, shake more briefly or raise the cool-off.

## Keeping it running

Phone makers stop background apps to save battery, and the standard Android exemption is not
always enough.

- **Samsung:** Settings → Apps → Shake Light → Battery → **Unrestricted**.
- **OnePlus:** Settings → Apps → Shake Light → Battery usage → allow **background activity**
  and **auto-launch**.

The app starts by itself after a reboot, also before the phone has been unlocked for the first
time. On OnePlus this needs auto-launch to be allowed.

To stop the app, turn off the switch in the app.

On Android 13 and newer the app shows no notification. On Android 10 to 12 the system requires
one while the app runs; it is hidden on the lock screen, and you can remove it by long-pressing
it and turning it off.

## Limitations

- **Battery:** the app keeps the processor awake while the screen is off so it can read the
  accelerometer. This costs standby battery. Motorola avoids the cost with a dedicated
  low-power sensor chip that ordinary apps cannot use.
- **Pocket triggers:** the app does not check whether the phone is in a pocket. Running with
  the phone in a pocket can toggle the light. Lower the sensitivity if this happens.
- **Camera in use:** while the camera app is open it owns the flash. A shake is refused and
  the phone gives three long pulses. Opening the camera also turns the light off, and it does
  not come back on when the camera closes.

## How it works

- `ShakeService` is a foreground service. It listens to the accelerometer at 50 Hz and holds a
  wake lock while the screen is off.
- `ShakeDetector` removes gravity with a low-pass filter. On each axis it counts swings that
  pass the threshold in alternating directions. Four swings on one axis, each starting within
  250 ms of the previous one, make a shake. Walking, single knocks and slow movements do not
  qualify.
- The flashlight is switched with `CameraManager.setTorchMode`, which needs no camera
  permission. The app follows the real flashlight state, so it stays in step with the quick
  settings tile.
- `BootReceiver` restarts the service after a reboot or an app update.
- `ShakeGraphView` draws the live graph. The settings screen runs its own copy of the detector
  to feed it.

### Permissions

| Permission | Why |
| --- | --- |
| Foreground service (special use) | Keeps shake detection running in the background. |
| Wake lock | Keeps the accelerometer reporting while the screen is off. |
| Vibrate | Feedback when the light toggles. |
| Run at startup | Restarts detection after a reboot. |
| Ignore battery optimisations | Lets the app ask for the background exemption. |

The app has no internet permission and collects no data.

## Build

Requirements: JDK 17 or newer and the Android SDK with platform 34.

```sh
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew testDebugUnitTest lintDebug assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Compiler and lint
warnings are treated as errors.

### Signed release build

Create `keystore.properties` in the project root. It is ignored by git.

```properties
storeFile=/path/to/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Then run `./gradlew assembleRelease`. The APK is written to
`app/build/outputs/apk/release/app-release.apk`. Without `keystore.properties` the release APK
is left unsigned.

Updates only install over an existing copy when they are signed with the same key, so keep the
keystore safe.

### Publishing a release

Releases are published by a GitHub Actions workflow on the `release` branch, so only git push
access is needed. That branch holds no source code, only the workflow and the files for the
current release.

1. Tag the commit on `main` and push the tag, for example `v1.7`.
2. Build the signed APK and copy it to `shakelight.apk` on the `release` branch.
3. Set `VERSION` to the tag and update `NOTES.md` on the `release` branch.
4. Replace the branch's single commit and force-push it. The workflow then creates the
   release for that tag with `shakelight.apk` attached.

## License

MIT. See [LICENSE](LICENSE).
