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

Android builds on Termux need a JDK, Gradle, Android SDK platform/build-tools, and a Termux-native ARM64 AAPT2. Google's SDK downloads can contain x86_64 tools that do not execute directly on Android ARM64.

A setup project currently documented as tested on Samsung Android devices is:
https://github.com/abhishek-raj/termux-android-dev

Review its installer before executing it. In Termux:

    pkg update
    pkg install -y git
    mkdir -p ~/p
    git clone https://github.com/abhishek-raj/termux-android-dev.git ~/p/termux-android-dev
    cd ~/p/termux-android-dev
    sed -n '1,260p' install.sh
    bash install.sh
    source ~/.bashrc

This setup is expected to install/configure OpenJDK, Gradle, Android SDK platform/build-tools, and ARM64 build utilities. It needs several gigabytes of free storage.

Clone AcousticRX:

    cd ~
    git clone https://github.com/xaacryan/AcousticRX.git
    cd AcousticRX
    printf 'sdk.dir=%s/android-sdk\n' "$HOME" > local.properties

Use Gradle 8.10.2 with Android Gradle Plugin 8.7.3. If your Termux Gradle package is a different major version, download the compatible Gradle distribution:

    pkg install -y curl unzip
    curl -L https://services.gradle.org/distributions/gradle-8.10.2-bin.zip -o "$TMPDIR/gradle-8.10.2-bin.zip"
    unzip -q "$TMPDIR/gradle-8.10.2-bin.zip" -d "$HOME"
    "$HOME/gradle-8.10.2/bin/gradle" --no-daemon assembleDebug

The APK should be created at:

    app/build/outputs/apk/debug/app-debug.apk

Open that APK from your file manager to install it. Android may ask you to allow installs from the app used to open the file.

If Gradle reports that no Android SDK is configured, check that `local.properties` points to the actual SDK directory. If AAPT2 fails with an executable-format or linker error, the Termux SDK setup has not configured the native ARM64 AAPT2 override correctly.

## First test

1. Install and open AcousticRX.
2. Grant microphone permission.
3. Put the phone 10–20 cm from the buzzer.
4. Tap **START LISTENING**.
5. Start the Arduino transmitter.
6. Look for the 3 kHz marker and a decoded temperature/humidity packet.

Keep the app in the foreground during reception.

## Receiver modes

Use the three-dot menu in the app to switch between:

- **Passive** — the original 3 kHz start marker and 1/2 kHz FSK receiver. Requires a passive piezo buzzer/transducer. The existing tone diagnostics, bit/ASCII view, timeline and packet display remain available.
- **Active** — on/off pulse-width receiver for the TMB12A12 active buzzer. The app detects a long start beep, samples short/long pulses, reads a length-prefixed ASCII frame and validates its CRC-8. The mode screen includes wiring instructions and a copyable Arduino sketch.

### Active-mode protocol

- Start marker: buzzer ON for 800 ms, then 400 ms silence.
- Each bit occupies 200 ms.
- Bit 0: 50 ms ON, then 150 ms OFF.
- Bit 1: 150 ms ON, then 50 ms OFF.
- Bytes are sent MSB-first.
- Frame: one-byte payload length, payload bytes, then CRC-8 (polynomial 0x07, initial value 0).
- The app samples the middle of each bit slot and checks the CRC before accepting the T/H reading.

### TMB12A12 power wiring

The TMB12A12 is a 12 V part, specified for 8–15 V operation and up to 30 mA. Do not connect it directly to Arduino 5 V or a GPIO. Use a BC547 low-side switch, a 1 kΩ base resistor, a 12 V supply and a 1N4007 flyback diode. Join the 12 V supply negative to Arduino GND; never connect the 12 V rail to Arduino 5 V. The app displays the full wiring and transistor pinout caution in Active mode. See the [TMB12A12 datasheet](https://forum.arduino.ir/attachments/4332d1573216692-zng-akhbar-bazr-aktyo-tmb12a12-tmb12a12.pdf#page=2).

Both sketches use the DHT library. Install **DHT sensor library by Adafruit** from Arduino Library Manager.

## Current limitations

- This first version decodes the existing unframed ASCII payload and detects packet end from the silence after the final bit.
- There is no checksum in the current Arduino transmitter protocol. A noisy packet can be rejected or, rarely, decoded incorrectly.
- The receiver is tuned to the current 50 ms bit + 5 ms gap timing. Do not change those Arduino constants without updating the app.
- Android microphone DSP varies by device. The app requests the unprocessed audio source where supported and disables available AGC, noise suppression, and echo cancellation effects.

## Version

0.2.0 — adds passive FSK and active OOK receiver modes.
