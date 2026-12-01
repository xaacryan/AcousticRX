# AcousticRX wire protocol (v0)

The Arduino sends an ASCII payload such as:

    T:25.0,H:74.6

Each ASCII byte is transmitted most-significant bit first.

| Signal | Duration | Meaning |
|---|---:|---|
| 3000 Hz | 200 ms | Packet start |
| Silence | 100 ms | Start/data separator |
| 1000 Hz | 50 ms | Bit 0 |
| 2000 Hz | 50 ms | Bit 1 |
| Silence | 5 ms | Between data bits |
| Silence | 500 ms | End-of-packet pause |

The current Arduino sketch has no explicit length field, end marker, or checksum. AcousticRX therefore reads bits on the fixed 55 ms bit clock and treats the first silent bit slot after a complete ASCII payload as packet end. It accepts the exact text shape T:<number>,H:<number>.

The current protocol is suitable for a short-range bench experiment. A future protocol revision should add a payload length and CRC-8 or CRC-16 so the receiver can reject corrupted packets reliably.
