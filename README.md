# AcousticRX 0.6.0

Native offline Android receiver for Arduino Uno R3 + DHT22 acoustic telemetry.

## App navigation

The home screen is intentionally minimal: **Listen** and **Stop Listening**. The three-dot menu opens separate pages:

- **Live Feed** — current signal, latest decoded temperature/humidity and packet.
- **Logs** — locally stored receiver history, with a clear action.
- **Settings** — receiver audio configuration and a link to Calibration.
- **Calibration** — its own page. Start microphone capture in the app, then press the physical CALIBRATE button on the Arduino. The app measures and stores the 2 kHz reference level.
- **Arduino Sketches** — the complete Arduino sketch is bundled in the APK and can be copied to the clipboard for Arduino IDE.
- **Wiring Diagram & Instructions** — dedicated wiring page with pin map and hardware notes.
- **Diagnostics** — live decoder/signal diagnostics.
- **Continuous Reading** — placeholder only; deliberately not implemented yet.

The Android app does not have CALIBRATE or READ ONCE buttons on the home screen. Both are physical breadboard buttons.

## Arduino controls and pins

| Function | Arduino Uno pin | Button wiring |
|---|---:|---|
| Physical CALIBRATE | D4 | Button between D4 and GND |
| Physical READ ONCE | D5 | Button between D5 and GND |
| DHT22 DATA | D2 | Sensor data |
| Acoustic output | D9 | Existing buzzer/driver input |

D4 and D5 use INPUT_PULLUP, so no external pull-up resistors are needed. A button press reads LOW. Put a four-leg tactile switch across the breadboard centre gap and use one leg from each internally connected side.

### DHT22

- VCC → 5V
- GND → GND
- DATA → D2
- A bare 4-pin DHT22 needs a 4.7 kΩ–10 kΩ pull-up from DATA to 5V. Most 3-pin modules already include one.

### Speaker safety

Do **not** connect an 8 Ω, 0.25 W loudspeaker directly between Arduino D9 and GND. D9 is a logic-level tone output and is intended to drive a suitable buzzer or amplifier/driver input. Use a proper speaker driver/amplifier stage for the 8 Ω speaker, with a shared ground. The electret microphone is not part of this app's receive path: AcousticRX uses the Android phone's microphone.

## Acoustic protocol

The bundled sketch uses passive frequency-shift keying (FSK):

| Signal | Duration | Meaning |
|---|---:|---|
| 3000 Hz | 200 ms | Start marker |
| Silence | 100 ms | Separator |
| 1000 Hz | 50 ms | Bit 0 |
| 2000 Hz | 50 ms | Bit 1 |
| Silence | 5 ms | Between bits |

Payload is ASCII, most-significant bit first, formatted as T:25.0,H:74.6.

- Pressing physical **CALIBRATE** emits a 2 kHz reference tone for 700 ms.
- Pressing physical **READ ONCE** reads the DHT22 and sends one packet.
- The Arduino does not transmit automatically at startup or continuously.
- The Android receiver listens continuously until **Stop Listening** is pressed.
- Continuous Arduino reading/transmission is not implemented.

## Build in Termux

The project uses Android Gradle Plugin 8.7.3, which requires Gradle 8.9 and JDK 17.

Install the build tools:

~~~sh
pkg update
pkg install git wget unzip openjdk-17
~~~

Install Gradle 8.9:

~~~sh
cd $HOME
wget https://services.gradle.org/distributions/gradle-8.9-bin.zip
unzip -q gradle-8.9-bin.zip
~~~

Set up the SDK path. This assumes the Android SDK is already at $HOME/android-sdk:

~~~sh
export JAVA_HOME=$PREFIX/lib/jvm/java-17-openjdk
export ANDROID_HOME=$HOME/android-sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME
export PATH=$PATH:$HOME/gradle-8.9/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools
sdkmanager --licenses
sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"
~~~

Clone this implementation branch and build:

~~~sh
cd $HOME
git clone -b rebuild-clean-navigation https://github.com/xaacryan/AcousticRX.git
cd AcousticRX
gradle --no-daemon assembleDebug
~~~

APK output: app/build/outputs/apk/debug/app-debug.apk

Open the APK with Android's package installer:

~~~sh
termux-open app/build/outputs/apk/debug/app-debug.apk
~~~

The debug application ID is com.xaacryan.acousticrx.debug, so it installs alongside a non-debug release build.

## Receiver implementation

- Mono 48 kHz, 16-bit PCM capture.
- 960-sample (20 ms) analysis window and 240-sample (5 ms) hop.
- Goertzel detection at 1, 2 and 3 kHz.
- Available Android AGC, noise suppression and echo cancellation are disabled where supported.
- Calibration data and up to 500 log entries are stored locally.

## Limitations

- Passive FSK currently has no packet length field or checksum.
- Acoustic range and reliability depend on microphone response, speaker/driver output, distance and room noise.
