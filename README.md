# AcousticRX

Native, offline Android receiver for the Arduino Uno + DHT22 acoustic telemetry experiment.

## Current Arduino transmitter protocol

This app is designed for the current sketch:

- Start marker: 3000 Hz for 200 ms
- Start-to-data silence: 100 ms
- Binary 0: 1000 Hz for 50 ms
- Binary 1: 2000 Hz for 50 ms
- Inter-bit silence: 5 ms
- Text payload: ASCII, for example `T:25.0,H:74.6`
- The Arduino repeats the packet after its 5-second delay

The receiver uses Android `AudioRecord` at 48 kHz and a Goertzel detector. It needs microphone permission, but no internet, Wi-Fi, Bluetooth, or external service.

## Build in Termux

Building Android apps on-device requires a Termux-compatible Android SDK, Gradle, JDK, and native ARM64 AAPT2. A normal desktop Android SDK installation is not sufficient on every Termux setup because Google's bundled build tools may be x86_64 binaries.

A current setup guide tested on Samsung Android devices is:
https://github.com/abhishek-raj/termux-android-dev

Review that project's installer before running it. Its setup installs/configures the JDK, Gradle, Android SDK platform/build-tools, and Termux-native build utilities.

After the Android build environment is installed and configured:

    pkg install git
    git clone https://github.com/xaacryan/AcousticRX.git
    cd AcousticRX

If your SDK is at `$HOME/android-sdk`, create the local SDK path file:

    printf 'sdk.dir=%s/android-sdk\n' "$HOME" > local.properties

Then build:

    gradle --version
    gradle --no-daemon assembleDebug

The APK should be created at:

    app/build/outputs/apk/debug/app-debug.apk

Install it by opening the APK in Android's file manager. Android may ask you to allow installs from the app used to open the file.

If Gradle reports that its version is too old, use Gradle 8.9 or newer compatible with Android Gradle Plugin 8.7.3. Use JDK 17 or 21. If the build fails at AAPT2 with an executable-format or linker error, configure Gradle's `android.aapt2FromMavenOverride` to the ARM64 AAPT2 binary supplied by your Termux environment.

## First test

1. Install and open AcousticRX.
2. Grant microphone permission.
3. Put the phone 10–20 cm from the buzzer.
4. Tap **START LISTENING**.
5. Start the Arduino transmitter.
6. Look for the 3 kHz marker and a decoded temperature/humidity packet.

Keep the app in the foreground during reception.

## Current limitations

- This first version decodes the existing unframed ASCII payload and detects packet end from the silence after the final bit.
- There is no checksum in the current Arduino transmitter protocol. A noisy packet can be rejected or, rarely, decoded incorrectly.
- The receiver is tuned to the current 50 ms bit + 5 ms gap timing. Do not change those Arduino constants without updating the app.
- Android microphone DSP varies by device. The app requests the unprocessed audio source where supported and disables available AGC, noise suppression, and echo cancellation effects.

## Version

0.1.0 — initial receiver implementation.
