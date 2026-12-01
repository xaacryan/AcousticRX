# AcousticRX wire protocols

AcousticRX supports two acoustic transmitter modes. Select the matching mode from the app's three-dot menu.

## Passive mode — FSK

The transmitter must use a passive piezo buzzer/transducer.

| Signal | Duration | Meaning |
|---|---:|---|
| 3000 Hz | 200 ms | Packet start |
| Silence | 100 ms | Start/data separator |
| 1000 Hz | 50 ms | Bit 0 |
| 2000 Hz | 50 ms | Bit 1 |
| Silence | 5 ms | Between data bits |
| Silence | 500 ms or longer | Packet end |

The payload is ASCII such as `T:25.0,H:74.6`. Each byte is transmitted most-significant bit first. This is the original protocol and has no length field or checksum.

## Active mode — pulse-width OOK

This mode works with a fixed-frequency active buzzer: data is represented by beep duration, not pitch.

| Signal | Duration | Meaning |
|---|---:|---|
| Buzzer ON | 800 ms | Packet start |
| Silence | 400 ms | Start/data separator |
| 50 ms ON + 150 ms OFF | 200 ms slot | Bit 0 |
| 150 ms ON + 50 ms OFF | 200 ms slot | Bit 1 |

All bytes are transmitted most-significant bit first. The frame is:

1. One unsigned length byte (number of payload bytes).
2. The ASCII payload, e.g. `T:25.0,H:74.6`.
3. One CRC-8 byte, polynomial 0x07, initial value 0, no reflection, no final XOR.

The receiver samples each bit around the midpoint of its 200 ms slot. It accepts a frame only when the received CRC-8 matches and the payload matches `T:<number>,H:<number>`.

The start beep must be acoustically distinguishable from background noise. Place the phone close to the buzzer; the active-mode live diagnostics show microphone RMS and the current sound/silence decision.

## Electrical notes

- Passive mode: passive piezo + to Arduino D9, − to GND.
- Active mode: the TMB12A12 is rated 12 V, with an operating range of 8–15 V and current up to 30 mA. Do not power it from an Uno GPIO or 5 V pin. Switch it with a BC547, use a 1 kΩ base resistor, a separate regulated 12 V supply and a 1N4007 flyback diode. Connect the supply negative to Arduino GND. Keep +12 V away from Arduino 5 V.
- DHT22: VCC to 5 V, GND to GND, DATA to D2. A bare 4-pin sensor needs a 4.7 kΩ–10 kΩ DATA-to-5 V pull-up; many 3-pin modules already include it.

Install **DHT sensor library by Adafruit** in Arduino Library Manager.
