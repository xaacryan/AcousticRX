# AcousticRX

Native offline Android receiver for Arduino Uno R3 + DHT22 acoustic telemetry. The three-dot menu provides two independent receiver/transmitter modes.

## Mode 1: Passive frequency-tone FSK

This is the original mode already tested with the project buzzer using Arduino `tone()`.

| Signal | Duration | Meaning |
|---|---:|---|
| 3000 Hz | 200 ms | Start marker |
| Silence | 100 ms | Separator |
| 1000 Hz | 50 ms | Bit 0 |
| 2000 Hz | 50 ms | Bit 1 |
| Silence | 5 ms | Between bits |

ASCII payload, most-significant bit first. Example: `T:25.0,H:74.6`.

## Mode 2: Active Morse-style pulse-width OOK

This is a separate alternative mode. It uses the same buzzer and same direct Arduino output/GND wiring that was tested with `tone()`; it does not assume a particular buzzer model and does not add a BC547 or external supply.

| Signal | Duration | Meaning |
|---|---:|---|
| 2000 Hz | 800 ms | Start marker |
| Silence | 400 ms | Separator |
| 2000 Hz ON | 50 ms in a 200 ms slot | Bit 0 |
| 2000 Hz ON | 150 ms in a 200 ms slot | Bit 1 |

The active frame is one length byte, the ASCII payload, then CRC-8 (polynomial 0x07, initial value 0). Bits are MSB-first. The receiver makes an adaptive RMS ON/OFF decision and samples each bit at the 100 ms point in its slot.

## Wiring

- Buzzer: retain the same direct Arduino output pin and GND connection already tested. Both sketches use D9.
- DHT22: VCC → Arduino 5V; GND → Arduino GND; DATA → D2.
- A bare 4-pin DHT22 needs a 4.7 kΩ–10 kΩ pull-up from DATA to 5V. Many 3-pin modules include it.

Do not add a transistor, external supply, or diode based only on the old mistaken buzzer identification. The current sketches use the existing direct `tone()` connection.

## App use

1. Open AcousticRX and grant microphone permission.
2. Select **Passive FSK** or **Active OOK** from the three-dot menu.
3. Tap **Calibrate buzzer**, then reset the Arduino. The updated sketch plays a 2 kHz reference tone for 700 ms during startup. AcousticRX measures and saves its RMS level and normalized 2 kHz strength.
4. Keep the phone in the same position for calibration and reception. Calibration provides a reference level for rejecting weak/background audio; it is not a guarantee against every narrow-band machine noise.
5. Tap **Receive once**. AcousticRX listens until it decodes one valid packet, then stops microphone capture automatically. The existing Arduino sketch continues its 5-second transmit cycle, so the app waits for the next complete packet if the first one was sent during calibration.
6. Use the three-dot menu for receiver mode, setup/code, diagnostics, tone timeline, logs, and the advanced continuous-listening option.

The calibration tone is played by the Arduino itself; the phone cannot command the Arduino to sound because there is no return channel in this direct acoustic setup. The app's calibration button opens the microphone and waits for the reference tone, so reset the Arduino after tapping it.

Passive mode displays Goertzel strengths, detected tones, bits, ASCII, timing and tone timeline. Active mode displays RMS, calibrated/adaptive threshold, ON/OFF decisions, sampled bits, frame progress and CRC-validated packet status.
## Receiver implementation

- Mono 48 kHz, 16-bit PCM capture.
- 960-sample (20 ms) analysis window: exactly 20, 40 and 60 cycles at 1, 2 and 3 kHz.
- 240-sample (5 ms) hop.
- Goertzel detection at 1, 2 and 3 kHz for FSK mode.
- Available Android AGC, noise suppression and echo cancellation are disabled where possible.
- Active mode uses adaptive RMS thresholding and pulse-width sampling.

## Build

GitHub Actions builds the debug APK on pushes to `main`. Download the `AcousticRX-debug` artifact from the successful workflow run.

## Limitations

- Passive FSK currently has no length field or checksum.
- Active OOK includes length and CRC-8, but depends on microphone level and ambient-noise separation.
- Actual acoustic range and reliability depend on phone microphone response, buzzer loudness, distance and room noise.

## Version

0.4.0 — restores the requested three-dot mode menu and keeps both independent receiver modes.
