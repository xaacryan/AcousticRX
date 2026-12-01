# AcousticRX

Native, offline Android receiver for the Arduino Uno R3 + DHT22 acoustic telemetry project.

## The tested protocol: passive frequency-shift keying (FSK)

AcousticRX uses the original Arduino `tone()` transmitter that was physically tested with the project buzzer:

| Signal | Duration | Meaning |
|---|---:|---|
| 3000 Hz | 200 ms | Packet start marker |
| Silence | 100 ms | Start/data separator |
| 1000 Hz | 50 ms | Bit 0 |
| 2000 Hz | 50 ms | Bit 1 |
| Silence | 5 ms | Between bits |
| Silence | at least 5 seconds | Between repeated packets |

Bytes are ASCII and transmitted most-significant bit first. Example payload: `T:25.0,H:74.6`.

The receiver captures mono PCM at 48 kHz. Its analysis window is 960 samples (20 ms), which contains an integer number of cycles at 1, 2 and 3 kHz. It advances by 240 samples (5 ms) to improve timing resolution. It uses Goertzel frequency detection and disables available microphone AGC, noise suppression and echo cancellation effects.

## Wiring

- Keep the buzzer connected directly to the same Arduino output pin and GND arrangement that was already tested successfully with `tone()`. The supplied sketch uses D9.
- DHT22 VCC → Arduino 5V; GND → Arduino GND; DATA → D2.
- A bare 4-pin DHT22 needs a 4.7 kΩ–10 kΩ pull-up from DATA to 5V. Many 3-pin modules already include one.

No BC547, external 12 V supply, flyback diode, or pulse-width/Morse transmitter is required for this tested FSK setup.

## Arduino sketch

Install **DHT sensor library by Adafruit** from Arduino Library Manager. In AcousticRX, tap **COPY ARDUINO CODE** and paste the sketch into the Arduino IDE. The sketch reads the DHT22 and sends the temperature/humidity string using the timing above.

## Receive

1. Install and open AcousticRX.
2. Grant microphone permission.
3. Put the phone near the buzzer (start around 10–20 cm).
4. Tap **START LISTENING**.
5. Start the Arduino sketch.
6. Watch the live tone classification, sampled bits, ASCII, timing, tone timeline and decoded T/RH values.

Keep AcousticRX in the foreground during reception. No internet, Wi-Fi or Bluetooth is used.

## Build in Termux

Android builds on Termux need a JDK, Gradle, Android SDK platform/build-tools, and a Termux-native ARM64 AAPT2. Google's SDK downloads can contain x86_64 tools that do not execute directly on Android ARM64.

A setup project for Termux is available at:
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

This setup is expected to configure OpenJDK, Gradle, Android SDK platform/build-tools and ARM64 build utilities. It needs several gigabytes of free storage.

Clone AcousticRX:

    cd ~
    git clone https://github.com/xaacryan/AcousticRX.git
    cd AcousticRX
    printf 'sdk.dir=%s/android-sdk\n' "$HOME" > local.properties

Use Gradle 8.10.2 with Android Gradle Plugin 8.7.3:

    pkg install -y curl unzip
    curl -L https://services.gradle.org/distributions/gradle-8.10.2-bin.zip -o "$TMPDIR/gradle-8.10.2-bin.zip"
    unzip -q "$TMPDIR/gradle-8.10.2-bin.zip" -d "$HOME"
    "$HOME/gradle-8.10.2/bin/gradle" --no-daemon assembleDebug

APK output:

    app/build/outputs/apk/debug/app-debug.apk

Open the APK from the file manager to install it. If Gradle says the SDK is not configured, check `local.properties`. If AAPT2 fails with an executable-format or linker error, the Termux SDK setup has not configured native ARM64 AAPT2 correctly.

## Known limitations

- The current protocol has no length field or checksum. A noisy reception can corrupt a character or cause a packet to be missed.
- The receiver is timed for the 200 ms start + 100 ms separator + 50 ms tone + 5 ms gap protocol. Keep the Arduino sketch and receiver timing in sync.
- Android microphone gain and frequency response vary by device and environment. Keep the phone close to the buzzer and inspect the live RMS/tone timeline when testing.

## Version

0.3.0 — restores the tested passive FSK path, removes the unsupported active-buzzer mode and improves tone analysis timing.
