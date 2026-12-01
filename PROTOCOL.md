# AcousticRX protocols

The app has two separately selectable modes. Select them from the three-dot menu in the app header.

## Passive frequency-tone FSK

| Signal | Duration | Meaning |
|---|---:|---|
| 3000 Hz | 200 ms | Packet start |
| Silence | 100 ms | Separator |
| 1000 Hz | 50 ms | Bit 0 |
| 2000 Hz | 50 ms | Bit 1 |
| Silence | 5 ms | Inter-bit gap |

ASCII payload, MSB-first. Example: `T:25.0,H:74.6`. No length or checksum in this legacy mode.

## Active pulse-width OOK

The Arduino emits a 2 kHz carrier only during ON periods.

| Signal | Duration | Meaning |
|---|---:|---|
| 2 kHz ON | 800 ms | Start marker |
| Silence | 400 ms | Separator |
| 2 kHz ON | 50 ms of 200 ms | Bit 0 |
| 2 kHz ON | 150 ms of 200 ms | Bit 1 |

Each bit slot is exactly 200 ms. The receiver samples around 100 ms into the slot: a 50 ms pulse has ended (0), while a 150 ms pulse is still present (1).

Frame format: one unsigned length byte, that many ASCII payload bytes, then one CRC-8 byte. Bytes and bits are MSB-first. CRC-8 uses polynomial 0x07 and initial value 0.

The active sketch uses the same direct buzzer-to-Arduino output/GND connection already tested with `tone()`. It makes no assumption about the buzzer's model or supply rating. It does not require the previously added BC547 or an external supply.

## Sensor wiring

DHT22 VCC → Arduino 5V; GND → Arduino GND; DATA → D2. A bare 4-pin DHT22 requires a 4.7 kΩ–10 kΩ DATA-to-5V pull-up; many 3-pin modules include one. Both Arduino sketches use D9 for the buzzer.

## Calibration reference

Both updated Arduino sketches play a 2 kHz reference tone for 700 ms during setup, followed by 300 ms of silence. To calibrate, tap **Calibrate buzzer** in AcousticRX and then reset the Arduino. The app records the sustained 2 kHz tone, saves its RMS level and normalized Goertzel strength locally, and uses the saved level as a receive threshold reference. Keep the phone and buzzer at approximately the same distance and orientation when calibrating and receiving.

## One-shot reception

**Receive once** starts microphone capture and stops automatically after one valid decoded packet. The current Arduino sketches retain their existing 5-second transmit loop; if a packet is sent while calibration is running, the app receives the next complete transmission. Continuous listening remains available from the three-dot menu.

The app has no return channel to the Arduino, so its buttons cannot remotely trigger the Arduino's buzzer or initiate a transmitter cycle. The calibration button listens for the Arduino's startup reference tone; resetting the Arduino produces it.
## Receiver signal processing

48 kHz mono PCM, 960-sample (20 ms) windows and 240-sample (5 ms) hops. The FSK detector uses Goertzel magnitudes at 1, 2 and 3 kHz. The OOK detector uses RMS-based adaptive thresholding and samples each pulse-width slot near its centre.
