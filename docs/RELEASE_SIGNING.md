# Release signing

Android installs an update only if it is signed with the same key as the app already installed. Until December 2026 both apps (this agent and the phone app, `uvc-remote-beta2`) were debug builds signed with one Mac's `~/.android/debug.keystore`: losing that Mac would have meant no more updates without wiping the robot. Release builds are now signed with a key that lives in your password manager, not on any one machine.

## 1. Create the key (once, by you)

Run this yourself; `keytool` asks for the password, so only you know it.

```bash
keytool -genkeypair -v -keystore expiation-release.jks -alias robotagent -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Expiation Robot Agent, O=Expiation"
```

```bash
keytool -genkeypair -v -keystore expiation-release.jks -alias remote -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Expiation Remote, O=Expiation"
```

One keystore, two keys: `robotagent` signs this app, `remote` signs the phone app.

## 2. Keep it safe

- Put `expiation-release.jks` and its password in the password manager (or another encrypted backup that is not this Mac). Lose it and every robot and phone must uninstall to update.
- Never commit it: `*.jks` and `*.keystore` are in `.gitignore`.

## 3. Point the build at it

On the machine that builds, `~/.expiation/signing.properties`:

```properties
storeFile=/absolute/path/to/expiation-release.jks
```

The passwords can go in the same file (`storePassword=`, `keyPassword=`) or, better, in the environment for the build only: `EXPIATION_STORE_PASSWORD` (and `EXPIATION_KEY_PASSWORD` if the key's differs). Another file: `-Pexpiation.signing=/path` or `EXPIATION_SIGNING=/path`.

## 4. Build and install

```bash
./gradlew :app:assembleRelease
```

```bash
tools/agent.sh install
```

`agent install` uses `app/build/outputs/apk/release/app-release.apk` when it exists, refuses an unsigned one, and logs its SHA-256. Check the signature with `apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk` (in the Android SDK's `build-tools`).

The agent's release build is still `debuggable`: the robot tools' engineering switches (`agent charge-lock`, `pairing off`, `home-on`, …) use `run-as`. adb on this head unit is root, so that opens nothing new; the protection is switching adb over Wi-Fi off.

## 5. Moving a robot (or phone) off the old debug key: once

An app signed with the old key can't be updated to the new one. `agent install` stops and says so. Then:

1. Note the robot's routines and settings (low battery level, charge point, voice volume). They are lost.
2. `tools/agent.sh remove` (uninstalls: pairing tokens, routines saved on the robot, settings, captures go).
3. `tools/agent.sh install`, then `home-on` and the boot check as for a new robot.
4. Pair every phone again; set the settings again.

Phones: uninstall the old app, install the release APK, pair again. A phone's own routines are on the phone and are lost with it, so do the phones after the robot has the routines it needs saved on it.
