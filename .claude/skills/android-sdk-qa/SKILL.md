---
name: android-sdk-qa
description: Build the Radar Android SDK's example app, run it on a plugged-in phone or an emulator, drive the SDK and check the requests, responses and logs. Use to hand-test an SDK change or PR, or to reproduce an SDK bug.
---

# Hand-testing the Android SDK

Drive the example app and check what the SDK sent, what it got back and what it told the app. Run every command from
the repo root, in one shell session or with the variables set again.

Use a plugged-in phone when there is one, and an emulator when there is not. Test against **staging** first, then use the
fake API for the cases staging cannot give you (section 3). If you only had an emulator, say which cases still need a phone.

This repo is public. Never put keys, tokens, install IDs, a phone's serial or its real location in a commit, PR or
comment.

## 1. Build

```bash
export QA="${TMPDIR:-/tmp}/android-sdk-qa"
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
mkdir -p "$QA/override"
git submodule update --init --recursive
./gradlew --console=plain :example:assembleDebug > "$QA/build.log" 2>&1; grep -E '^e: |BUILD' "$QA/build.log"
APK=example/build/outputs/apk/debug/example-debug.apk
```

- A first build takes 1 to 3 minutes. The build needs JDK 17 or later, which Android Studio includes.
- Without the `sdk-fraud` submodule the build still passes, but verified calls carry no fraud data. Check that the folder
  is not empty.
- To compare with the base branch, build it in its own worktree with its own `QA` folder.
- `Daemon compilation failed` in the log is noise when the build still succeeds.
- Prove which build you installed: find a string only your change has with
  `unzip -p "$APK" 'classes*.dex' | grep -ac '<string>'`.

## 2. Choose the device

```bash
adb devices -l
export ANDROID_SERIAL=<serial>
```

Set `ANDROID_SERIAL` even when only one device is listed. If there are several phones, ask which one to use. For an
emulator, list its names with `emulator -list-avds`, run `emulator -avd <name> -no-snapshot-save` in the background, and
wait until `adb shell getprop sys.boot_completed` prints 1.

**On a phone, save the example app that is there first**, so you can put it back in section 8. Skip this if
`adb shell pm path io.radar.example` prints nothing.

```bash
adb exec-out run-as io.radar.example tar -c shared_prefs > "$QA/phone-settings.tar" && tar -tf "$QA/phone-settings.tar"
adb pull "$(adb shell pm path io.radar.example | head -1 | sed 's/package://' | tr -d '\r')" "$QA/phone-app.apk"
```

If the install fails because the signatures differ, ask the user. Uninstalling would delete the app's data.

## 3. Install, and which server to use

| Server | Use it for |
| --- | --- |
| Staging (default) | Every case the real API can answer. It has the latest server changes |
| Fake API | Errors, broken answers, SDK settings, and reading the exact requests |
| Local Radar server | A server change that is not on staging yet. Needs access to Radar's private server repo |

```bash
adb install -r "$APK"
settings() {   # settings <STAGING or LOCAL> <publishable key> [local URL]
  adb shell am force-stop io.radar.example
  adb shell 'run-as io.radar.example sh -c "mkdir -p shared_prefs && cat > shared_prefs/radar_example_settings.xml"' <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="environment">$1</string>
    <string name="publishableKey.$1">$2</string>
    <string name="localUrl">$3</string>
</map>
XML
}
```

Run one of these, then launch `io.radar.example`. Settings are read only at launch, so relaunch after changing one.
`adb logcat -d -s radar-env` shows the environment in use, and part of the key, so do not paste it.

```bash
# staging: skip this if the phone's app already has a staging key saved. Ask the user to export a test key. Never print it.
settings STAGING "$RADAR_STAGING_KEY"

# fake API
python3 .claude/skills/android-sdk-qa/fake_api.py 8098 sdk/src/test/resources "$QA" 2> "$QA/api.log" &
adb reverse tcp:8098 tcp:8098
settings LOCAL prj_test_pk_fake http://localhost:8098

# local Radar server: the server repo's server-qa skill starts it and makes the key it calls PK
adb reverse tcp:8081 tcp:8081
settings LOCAL "$PK" http://localhost:8081
```

On an emulator, grant the permissions and set a location. On a phone, let the user answer the prompts.

```bash
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION POST_NOTIFICATIONS \
  ACTIVITY_RECOGNITION BLUETOOTH_SCAN BLUETOOTH_CONNECT; do adb shell pm grant io.radar.example android.permission.$p; done
adb emu geo fix -73.97536 40.78382   # longitude first
```

**Verified calls need the server's own fraud key.** The app encrypts them with the production key. On staging that gives
`400 Invalid encrypted request body.` until the user pastes the staging public key for Android into the gear's fraud public
key field. Each platform has its own key, so do not guess. A local server has no fraud keys unless you set them, and
answers `503`.

**Never use production** unless the user asks for it. Two things reach it anyway: the app's key check sends the current
key to staging and production once at launch, and `trackVerified` retries on a fixed production host when it gets no
Radar answer from `/v1/config`. So do not stop a server, or make the fake API fail `config`, while testing verified
calls. A `401` you cannot explain on a verified call is often that retry. Test the failover in a unit test.

## 4. Drive it

Use any tool that can launch an app, list its elements and tap. The phone must be unlocked. The Tests tab has one button
per SDK call, named after it, such as `trackOnce`. Only the Tracking panel starts open. Tap a panel's name to open it,
and scroll to see the rest.

**No button for what you need?** Add a temporary `ActionButton` to a file in `example/src/main/java/io/radar/example/tests/panels`,
build again, then undo it with `git checkout`. Do not write your own app.

### Fake API

**Change an answer.** The fake API replies with the unit tests' fixtures. To replace one, save a file named
`<route>.<status>.json`. It applies to the next request; delete it to undo. The text does not have to be JSON, so you can
send an empty, cut-off or HTML answer too.

```bash
echo '{"meta":{"code":500}}' > "$QA/override/track.500.json"
```

**Change an SDK setting.** Put it in `config.200.json` and relaunch. Keep `logLevel` at `debug`, or the logs stop.

```bash
echo '{"meta":{"code":200,"sdkConfiguration":{"logLevel":"debug","useSyncRegion":true}}}' > "$QA/override/config.200.json"
```

## 5. Check what happened

```bash
jq -r '"\(.method) \(.path[:60]) \(.status)"' "$QA/requests.jsonl"
jq -r 'select(.path == "/v1/track").body' "$QA/requests.jsonl" | jq '{source, foreground, latitude, longitude}'
adb logcat -d -s RadarLogger | grep -E 'API response|error' | cut -c1-300
```

For each case, check all three: the request, the logged response, and what the app's Debug tab says the callback got.
`requests.jsonl` is the fake API's; on staging, read the requests from logcat. A request can take 5 seconds or more, so wait
for it before you say that none was sent. logcat cuts long entries, so read full bodies in `requests.jsonl`. The body of a
verified request is encrypted: check its fields in unit tests. If the SDK's logs stop, the project's log level on that
server is not `debug`.

**Verified and Reveal responses** come in the formats that `MIGRATION.md` lists, set per project on the server. Check that
`format` matches the setting and that JWE and ID responses leave user, event and risk fields empty. Long-press the result
in the Debug tab to copy the JSON that an app would send its backend.

Run only the unit tests for what changed:

```bash
./gradlew --console=plain :sdk:testDebugUnitTest --tests '*RadarSdkConfiguration*' > "$QA/test.log" 2>&1
grep -E 'BUILD|FAILED|No tests' "$QA/test.log"
```

## 6. Known variants

Settings and kinds of data that change how the same code behaves. Give each one the change touches a case. Add a line
here when a bug turns out to need one.

- **SDK config.** Every key in `RadarSdkConfiguration.kt`, both missing and present, and keys the SDK does not know.
- **Permissions.** Location: not asked, denied, while using, always, and approximate only. Notifications, Bluetooth and
  activity recognition: on and off.
- **App state.** Foreground, background, foreground service, killed, and restarted phone. Saved settings must survive each.
- **Upgrade.** Install the old build, use it, then install the new one over it, so the new code reads the old saved data.
- **Android version.** Behaviour splits on `Build.VERSION.SDK_INT`, most often at 26 and 31. Test each side of a check the
  change touches.
- **Location provider.** Google Play services, Huawei, or neither.
- **With and without `sdk-fraud`.** It is an optional module, and the example app has code for both.
- **Data from the server.** Geofence metadata that holds text, a number, a list or an object, and a missing or unknown value.
- **Tracking options.** Each preset, and each `replay`, `sync` and `syncGeofences` value.

## 7. Limits

- An emulator has no beacons and no real movement. Anything that needs those, or a verified result with `passed` true,
  needs a real phone.
- Say where each location came from: set by you, mocked by the app, or the phone's own. Stay miles inside one state, because
  a verified result expires sooner near a border. For a geofence case, look up its centre and radius first: a point across
  the street can still be inside.
- The fake API does not check requests or link them to each other. Whether the real API accepts a new field needs staging.
- A change that breaks apps on an older SDK version is a finding, even when the new version works.

## 8. Clean up

On a phone that had the example app, put its build and settings back first:

```bash
adb shell am force-stop io.radar.example
adb install -r "$QA/phone-app.apk"
adb shell run-as io.radar.example tar -x < "$QA/phone-settings.tar"
```

Then remove your files, which can hold a real location and the user's saved key. Stop an emulator or a local
server only if you started it. Skip the lines for what you did not use.

```bash
adb reverse --remove tcp:8098   # and tcp:8081
kill $(lsof -ti tcp:8098 -sTCP:LISTEN)
rm -r "${TMPDIR:-/tmp}/android-sdk-qa"
git status --short
```

## 9. Changing this skill

1. Run every command before you add it.
2. Add a step only if the repo does not make it obvious and it would cost the next person real time.
3. Fix or delete a stale line instead of adding a workaround.
4. `fake_api.py` is also in radar-sdk-ios's `ios-sdk-qa`. Change both.
