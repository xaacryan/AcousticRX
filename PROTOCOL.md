# AcousticRX wire protocol

AcousticRX uses the original, tested passive frequency-shift keying (FSK) protocol. The Arduino Uno drives the buzzer with `tone()`; the receiver identifies the frequency of each tone.

| Signal | Duration | Meaning |
|---|---:|---|
| 3000 Hz | 200 ms | Packet start |
| Silence | 100 ms | Start/data separator |
| 1000 Hz | 50 ms | Bit 0 |
| 2000 Hz | 50 ms | Bit 1 |
| Silence | 5 ms | Between data bits |
| Silence | 5 seconds | Repeated-packet delay in the supplied sketch |

The payload is ASCII, for example `T:25.0,H:74.6`. Each byte is transmitted most-significant bit first. There is no length field or checksum in this version.

## Receiver timing and detection

- Audio input: mono, 48 kHz, 16-bit PCM.
- Analysis window: 960 samples (20 ms). This is exactly 20 cycles at 1 kHz, 40 cycles at 2 kHz and 60 cycles at 3 kHz, avoiding the off-bin frequency mismatch of the previous 1024-sample window.
- Hop: 240 samples (5 ms), giving finer timing resolution than the previous 512-sample hop.
- Frequency detector: Goertzel magnitude at 1, 2 and 3 kHz.
- Available Android automatic gain control, noise suppression and echo cancellation effects are disabled where possible.

The receiver confirms the start marker, then samples each data bit near the centre of its 50 ms tone. The end-of-packet silence lets it finish parsing the ASCII payload.

## Electrical connections

- Keep the buzzer on the same direct Arduino output/GND connection that was already tested successfully with `tone()`. The supplied sketch uses D9.
- DHT22: VCC → 5V, GND → GND, DATA → D2.
- A bare 4-pin DHT22 requires a 4.7 kΩ–10 kΩ pull-up from DATA to 5V. Many 3-pin modules include this resistor.

This FSK circuit does not call for the previously documented BC547, 12 V supply, flyback diode or active-buzzer pulse-width mode. Those instructions were based on an unverified buzzer identification and have been removed.

Install **DHT sensor library by Adafruit** in Arduino Library Manager.
