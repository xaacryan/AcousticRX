package com.xaacryan.acousticrx

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

class MainActivity : Activity() {
    private val sampleRate = 48000
    private val windowSize = 1024
    private val hopSize = 512
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var statusText: TextView
    private lateinit var temperatureText: TextView
    private lateinit var humidityText: TextView
    private lateinit var signalText: TextView
    private lateinit var diagnosticsText: TextView
    private lateinit var timelineText: TextView
    private lateinit var copyTimelineButton: Button
    private lateinit var packetText: TextView
    private lateinit var logText: TextView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var modeMenuButton: Button
    private lateinit var modeInfoText: TextView
    private lateinit var copyCodeButton: Button

    private enum class Mode { PASSIVE, ACTIVE }
    @Volatile private var selectedMode = Mode.PASSIVE
    private val activeDecoder = ActiveDecoder()

    private val passiveArduinoCode = """
        #include <DHT.h>
        #define DHTPIN 2
        #define DHTTYPE DHT22
        #define BUZZER 9

        DHT dht(DHTPIN, DHTTYPE);

        #define FREQ_0 1000
        #define FREQ_1 2000
        #define FREQ_START 3000
        #define BIT_DURATION 50
        #define BIT_GAP 5

        void sendBit(bool bit) {
          tone(BUZZER, bit ? FREQ_1 : FREQ_0);
          delay(BIT_DURATION);
          noTone(BUZZER);
          delay(BIT_GAP);
        }

        void sendByte(byte data) {
          for (int i = 7; i >= 0; i--) {
            sendBit((data >> i) & 1);
          }
        }

        void sendText(const String &message) {
          tone(BUZZER, FREQ_START);
          delay(200);
          noTone(BUZZER);
          delay(100);

          for (unsigned int i = 0; i < message.length(); i++) {
            sendByte((byte)message[i]);
          }
          noTone(BUZZER);
        }

        void setup() {
          Serial.begin(9600);
          pinMode(BUZZER, OUTPUT);
          dht.begin();
        }

        void loop() {
          float humidity = dht.readHumidity();
          float temperature = dht.readTemperature();

          if (isnan(humidity) || isnan(temperature)) {
            delay(2000);
            return;
          }

          String message = "T:" + String(temperature, 1) +
                           ",H:" + String(humidity, 1);
          Serial.println(message);
          sendText(message);
          delay(5000);
        }
    """.trimIndent()

    private val activeArduinoCode = """
        #include <DHT.h>
        #define DHTPIN 2
        #define DHTTYPE DHT22
        #define BUZZER 9

        DHT dht(DHTPIN, DHTTYPE);

        const uint16_t BIT_SLOT_MS = 200;
        const uint16_t ZERO_PULSE_MS = 50;
        const uint16_t ONE_PULSE_MS = 150;

        uint8_t crc8(const String &data) {
          uint8_t crc = 0x00;
          for (unsigned int i = 0; i < data.length(); i++) {
            crc ^= (uint8_t)data[i];
            for (uint8_t b = 0; b < 8; b++) {
              crc = (crc & 0x80) ? (uint8_t)((crc << 1) ^ 0x07)
                                 : (uint8_t)(crc << 1);
            }
          }
          return crc;
        }

        void sendBit(bool bitValue) {
          uint16_t pulse = bitValue ? ONE_PULSE_MS : ZERO_PULSE_MS;
          digitalWrite(BUZZER, HIGH);
          delay(pulse);
          digitalWrite(BUZZER, LOW);
          delay(BIT_SLOT_MS - pulse);
        }

        void sendByte(uint8_t value) {
          for (int8_t i = 7; i >= 0; i--) {
            sendBit((value >> i) & 0x01);
          }
        }

        void sendPacket(const String &payload) {
          uint8_t length = (uint8_t)payload.length();

          // 800 ms ON start marker, then 400 ms silence.
          digitalWrite(BUZZER, HIGH);
          delay(800);
          digitalWrite(BUZZER, LOW);
          delay(400);

          // Frame: length byte + ASCII payload + CRC-8 byte.
          sendByte(length);
          for (uint8_t i = 0; i < length; i++) {
            sendByte((uint8_t)payload[i]);
          }
          sendByte(crc8(payload));
          digitalWrite(BUZZER, LOW);
        }

        void setup() {
          Serial.begin(9600);
          pinMode(BUZZER, OUTPUT);
          digitalWrite(BUZZER, LOW);
          dht.begin();
        }

        void loop() {
          float humidity = dht.readHumidity();
          float temperature = dht.readTemperature();

          if (isnan(humidity) || isnan(temperature)) {
            delay(2000);
            return;
          }

          String payload = "T:" + String(temperature, 1) +
                           ",H:" + String(humidity, 1);
          Serial.println(payload);
          sendPacket(payload);
          delay(3000);
        }
    """.trimIndent()

    @Volatile private var listening = false
    @Volatile private var recorder: AudioRecord? = null
    private var audioThread: Thread? = null
    private val decoder = AcousticDecoder()
    private val timelineLock = Any()
    private val toneTimeline = ArrayList<String>()
    @Volatile private var timelineStartMs: Double? = null

    private val green = Color.rgb(74, 222, 128)
    private val muted = Color.rgb(156, 163, 175)
    private val panel = Color.rgb(31, 41, 55)
    private val backgroundColor = Color.rgb(17, 24, 39)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = backgroundColor
        window.navigationBarColor = backgroundColor
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        setStatus("Ready. Place the phone near the Arduino buzzer.")
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(backgroundColor)
            setPadding(dp(20), dp(18), dp(20), dp(20))
        }

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(content)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "AcousticRX"
            textSize = 30f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        }
        header.addView(title, LinearLayout.LayoutParams(0, dp(48), 1f))
        modeMenuButton = Button(this).apply {
            text = "⋮"
            textSize = 24f
            minWidth = dp(48)
            setPadding(0, 0, 0, 0)
            contentDescription = "Choose acoustic transmitter mode"
            setOnClickListener { showModeMenu() }
        }
        header.addView(modeMenuButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        content.addView(header)

        val subtitle = TextView(this).apply {
            text = "Offline acoustic sensor receiver"
            textSize = 14f
            setTextColor(muted)
            setPadding(0, dp(3), 0, dp(18))
        }
        content.addView(subtitle)

        modeInfoText = section("PASSIVE MODE · WIRING & SETUP", "")
        content.addView(modeInfoText, matchWrap())
        copyCodeButton = Button(this).apply {
            text = "COPY PASSIVE ARDUINO CODE"
            setOnClickListener { copyArduinoCode() }
        }
        content.addView(copyCodeButton, matchWrap())

        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(green)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = rounded(panel, 14)
        }
        content.addView(statusText, matchWrap())

        val readings = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, dp(4))
        }
        val tempCard = makeReadingCard("TEMPERATURE", "--.-", "°C")
        val humCard = makeReadingCard("HUMIDITY", "--.-", "%")
        temperatureText = tempCard.second
        humidityText = humCard.second
        readings.addView(tempCard.first, LinearLayout.LayoutParams(0, dp(125), 1f).apply {
            marginEnd = dp(6)
        })
        readings.addView(humCard.first, LinearLayout.LayoutParams(0, dp(125), 1f).apply {
            marginStart = dp(6)
        })
        content.addView(readings)

        signalText = section("Signal", "Waiting for audio")
        content.addView(signalText, matchWrap())

        diagnosticsText = section("Live diagnostics", "Tone: waiting\nBits: none\nASCII: none\nTiming: waiting")
        content.addView(diagnosticsText, matchWrap())

        timelineText = section("Tone timeline", "Start listening to capture the tone timeline.")
        content.addView(timelineText, matchWrap())

        copyTimelineButton = Button(this).apply {
            text = "COPY TONE TIMELINE"
            setOnClickListener { copyToneTimeline() }
        }
        content.addView(copyTimelineButton, matchWrap())

        packetText = section("Last decoded packet", "No packet received yet")
        content.addView(packetText, matchWrap())

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, dp(8))
        }
        startButton = Button(this).apply {
            text = "START LISTENING"
            setTextColor(Color.WHITE)
            setBackground(rounded(Color.rgb(22, 163, 74), 12))
            setOnClickListener { requestAndStart() }
        }
        stopButton = Button(this).apply {
            text = "STOP"
            isEnabled = false
            setOnClickListener { stopListening() }
        }
        controls.addView(startButton, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
            marginEnd = dp(6)
        })
        controls.addView(stopButton, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
            marginStart = dp(6)
        })
        content.addView(controls)

        val logTitle = TextView(this).apply {
            text = "RECEIVER LOG"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(muted)
            setPadding(0, dp(16), 0, dp(8))
        }
        content.addView(logTitle)

        logText = TextView(this).apply {
            text = "AcousticRX initialized.\nProtocol: 3 kHz start, 1/2 kHz FSK, 50 ms bits."
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.rgb(209, 213, 219))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(panel, 12)
        }
        content.addView(logText, matchWrap())

        val footer = TextView(this).apply {
            text = "Keep this screen open while receiving. No internet or Bluetooth is used."
            textSize = 12f
            setTextColor(muted)
            setPadding(0, dp(14), 0, dp(8))
        }
        content.addView(footer)

        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
        applyMode(Mode.PASSIVE, false)
    }

    private fun makeReadingCard(label: String, initial: String, unit: String): Pair<android.view.View, TextView> {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(10), dp(12))
            background = rounded(panel, 14)
        }
        val labelView = TextView(this).apply {
            text = label
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(muted)
        }
        val value = TextView(this).apply {
            text = initial
            textSize = 29f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(green)
            setPadding(0, dp(8), 0, 0)
        }
        val unitView = TextView(this).apply {
            text = unit
            textSize = 13f
            setTextColor(muted)
        }
        box.addView(labelView)
        box.addView(value)
        box.addView(unitView)
        return Pair(box, value)
    }

    private fun section(title: String, value: String): TextView {
        return TextView(this).apply {
            text = "$title\n$value"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(panel, 12)
        }
    }

    private fun rounded(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun matchWrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(8) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun setStatus(message: String) {
        statusText.text = message
    }

    private fun showModeMenu() {
        val menu = PopupMenu(this, modeMenuButton)
        menu.menu.add("Passive · frequency tones")
        menu.menu.add("Active · Morse-style pulses")
        menu.setOnMenuItemClickListener {
            when (it.title.toString()) {
                "Passive · frequency tones" -> applyMode(Mode.PASSIVE, true)
                "Active · Morse-style pulses" -> applyMode(Mode.ACTIVE, true)
            }
            true
        }
        menu.show()
    }

    private fun applyMode(mode: Mode, announce: Boolean) {
        if (listening) stopListening()
        selectedMode = mode
        activeDecoder.reset()
        decoder.reset()
        clearToneTimeline()

        if (mode == Mode.PASSIVE) {
            modeInfoText.text = """PASSIVE MODE · FREQUENCY TONES

                |Use a PASSIVE PIEZO buzzer/transducer (not an active buzzer).
                |
                |WIRING — Arduino Uno R3 + DHT22
                |• DHT22 VCC → 5V; GND → GND; DATA → D2.
                |• Bare 4-pin DHT22: add 4.7kΩ–10kΩ from DATA to 5V. A 3-pin module usually has this resistor already.
                |• Passive piezo + → D9; − → GND.
                |
                |PROTOCOL
                |3 kHz start (200 ms), 100 ms gap; 1 kHz = 0, 2 kHz = 1.
                |Each data tone is 50 ms followed by 5 ms silence. ASCII is sent MSB-first.
                |
                |LIVE RECEIVER
                |Tap START LISTENING, then run the sketch. The app shows detected tones, sampled bits, ASCII, timing, timeline and decoded T/RH values.
                |Keep the phone near the buzzer and keep AcousticRX in the foreground.
            """.trimMargin()
            copyCodeButton.text = "COPY PASSIVE ARDUINO CODE"
        } else {
            modeInfoText.text = """ACTIVE MODE · ON/OFF PULSE (MORSE-STYLE)

                |IMPORTANT: Your TMB12A12 is a 12 V active buzzer (8–15 V operating, up to 30 mA). Do NOT power it from Arduino 5V or a GPIO pin.
                |
                |WIRING — Arduino Uno R3 + BC547 + 12 V supply
                |• DHT22 VCC → Arduino 5V; GND → Arduino GND; DATA → D2. Bare sensor needs 4.7kΩ–10kΩ DATA-to-5V pull-up.
                |• Arduino D9 → 1kΩ resistor → BC547 BASE. Three 330Ω resistors in series (~990Ω) are suitable.
                |• BC547 EMITTER → common GND (Arduino GND and 12 V supply negative).
                |• BC547 COLLECTOR → buzzer negative (−).
                |• Buzzer positive (+) → external +12 V supply.
                |• 1N4007 across buzzer: cathode/banded end → +12 V; anode → collector/buzzer −.
                |
                |BC547 pinout: with the flat face toward you and leads pointing down, common BC547 parts are C-B-E from left to right. Verify your exact transistor's pinout before wiring.
                |Do not connect the 12 V rail to Arduino 5V. Use a regulated 12 V supply capable of at least 30 mA; connect its negative to Arduino GND.
                |
                |PROTOCOL
                |800 ms continuous beep = start; 400 ms silence follows.
                |Each 200 ms bit slot: 0 = 50 ms beep; 1 = 150 ms beep. Bytes are MSB-first.
                |Frame = payload length + ASCII payload + CRC-8. A long pause separates packets.
                |
                |LIVE RECEIVER
                |Tap START LISTENING, then run the sketch. Live diagnostics show microphone RMS, sound/silence decisions, sampled bits and frame status. A packet is accepted only if its CRC-8 and T/H text both validate.
            """.trimMargin()
            copyCodeButton.text = "COPY ACTIVE ARDUINO CODE"
        }

        diagnosticsText.text = if (mode == Mode.PASSIVE) {
            "Live diagnostics\nTone: waiting\nBits: none\nASCII: none\nTiming: waiting"
        } else {
            "Live diagnostics\nMode: active pulse detection\nSound threshold: 300 RMS\nBits: none\nFrame: waiting for 800 ms start beep"
        }
        if (announce) {
            setStatus(if (mode == Mode.PASSIVE) "Passive frequency-tone mode selected." else "Active Morse-style pulse mode selected.")
            appendLog(if (mode == Mode.PASSIVE) "Switched to passive frequency-tone receiver." else "Switched to active OOK pulse receiver.")
        }
    }

    private fun copyArduinoCode() {
        val code = if (selectedMode == Mode.PASSIVE) passiveArduinoCode else activeArduinoCode
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("AcousticRX Arduino sketch", code))
        copyCodeButton.text = "ARDUINO CODE COPIED"
        appendLog(if (selectedMode == Mode.PASSIVE) "Passive Arduino sketch copied." else "Active Arduino sketch copied.")
    }

    private fun appendLog(message: String) {
        val old = logText.text.toString().lines().takeLast(35).joinToString("\n")
        logText.text = if (old.isBlank()) message else "$old\n$message"
    }

    private fun clearToneTimeline() {
        synchronized(timelineLock) {
            toneTimeline.clear()
        }
        timelineStartMs = null
        timelineText.text = "Tone timeline\nWaiting for the 3 kHz start marker…"
    }

    private fun addToneTimelineLine(line: String) {
        synchronized(timelineLock) {
            toneTimeline.add(line)
            if (toneTimeline.size > 1800) {
                toneTimeline.removeAt(0)
            }
        }
    }

    private fun timelineSnapshot(): String {
        val diagnostic = diagnosticsText.text.toString()
        val timeline = synchronized(timelineLock) {
            if (toneTimeline.isEmpty()) {
                "No tone timeline captured yet."
            } else {
                "AcousticRX tone timeline (10.67 ms analysis hop)\n" +
                    toneTimeline.joinToString("\n")
            }
        }
        return "LIVE DECODER SNAPSHOT\n$diagnostic\n\n$timeline"
    }

    private fun refreshTimelineView() {
        val lines = synchronized(timelineLock) {
            toneTimeline.takeLast(28).toList()
        }
        timelineText.text = "Tone timeline (relative to start marker)\n" +
            if (lines.isEmpty()) "Waiting for start marker…" else lines.joinToString("\n")
    }

    private fun copyToneTimeline() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("AcousticRX tone timeline", timelineSnapshot()))
        copyTimelineButton.text = "COPIED"
        appendLog("Tone timeline copied to clipboard.")
    }

    private fun requestAndStart() {
        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1001)
        } else {
            startListening()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startListening()
            } else {
                setStatus("Microphone permission was denied.")
            }
        }
    }

    private fun startListening() {
        if (listening) return
        try {
            val minBuffer = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) {
                setStatus("This device did not accept 48 kHz microphone capture.")
                return
            }

            val bufferBytes = max(minBuffer * 2, windowSize * 4)
            val preferredSource = if (Build.VERSION.SDK_INT >= 24) {
                MediaRecorder.AudioSource.UNPROCESSED
            } else {
                MediaRecorder.AudioSource.MIC
            }

            var candidate = createRecorder(preferredSource, bufferBytes)
            if (candidate == null || candidate.state != AudioRecord.STATE_INITIALIZED) {
                try { candidate?.release() } catch (_: Exception) {}
                candidate = createRecorder(MediaRecorder.AudioSource.MIC, bufferBytes)
            }

            val activeAudio = candidate
            if (activeAudio == null || activeAudio.state != AudioRecord.STATE_INITIALIZED) {
                try { activeAudio?.release() } catch (_: Exception) {}
                setStatus("Could not initialize the microphone at 48 kHz.")
                return
            }

            recorder = activeAudio
            disableAudioProcessing(activeAudio)
            decoder.reset()
            activeDecoder.reset()
            clearToneTimeline()
            activeAudio.startRecording()
            listening = true
            startButton.isEnabled = false
            stopButton.isEnabled = true
            setStatus("Listening. Start the Arduino transmitter.")
            appendLog("Microphone opened at 48 kHz.")

            audioThread = Thread({ captureLoop(activeAudio) }, "AcousticRX-Audio").apply {
                isDaemon = true
                start()
            }
        } catch (e: Exception) {
            listening = false
            setStatus("Audio error: " + (e.message ?: "unknown error"))
            appendLog("Audio start failed: " + e.javaClass.simpleName)
            startButton.isEnabled = true
            stopButton.isEnabled = false
        }
    }

    private fun createRecorder(source: Int, bufferBytes: Int): AudioRecord? {
        return try {
            AudioRecord(
                source,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun disableAudioProcessing(audio: AudioRecord) {
        try {
            if (AutomaticGainControl.isAvailable()) {
                AutomaticGainControl.create(audio.audioSessionId)?.enabled = false
            }
        } catch (_: Exception) {}
        try {
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(audio.audioSessionId)?.enabled = false
            }
        } catch (_: Exception) {}
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(audio.audioSessionId)?.enabled = false
            }
        } catch (_: Exception) {}
    }

    private fun captureLoop(audio: AudioRecord) {
        val input = ShortArray(hopSize)
        val ring = ShortArray(windowSize)
        var ringPosition = 0
        var samplesSeen = 0L
        var frames = 0

        try {
            while (listening) {
                val count = audio.read(input, 0, input.size, AudioRecord.READ_BLOCKING)
                if (count < 0) {
                    throw IllegalStateException("AudioRecord read error " + count)
                }
                for (i in 0 until count) {
                    ring[ringPosition] = input[i]
                    ringPosition = (ringPosition + 1) % windowSize
                    samplesSeen++

                    if (samplesSeen >= windowSize && samplesSeen % hopSize == 0L) {
                        val ordered = ShortArray(windowSize)
                        for (j in 0 until windowSize) {
                            ordered[j] = ring[(ringPosition + j) % windowSize]
                        }
                        val result = classify(ordered)
                        val centerMs = (samplesSeen - windowSize / 2) * 1000.0 / sampleRate
                        val activeMode = selectedMode == Mode.ACTIVE
                        val event = if (activeMode) {
                            activeDecoder.accept(centerMs, result.level)
                        } else {
                            decoder.accept(centerMs, result.tone, result.level)
                        }
                        frames++

                        val startDetected = if (activeMode) activeDecoder.takeStartEvent() else decoder.takeStartEvent()
                        if (startDetected) {
                            timelineStartMs = centerMs
                            val markerLabel = if (activeMode) "ACTIVE START BEEP" else result.tone.label
                            addToneTimelineLine(String.format(
                                Locale.US, "+%8.1f ms | START MARKER CONFIRMED | %s | RMS %d",
                                0.0, markerLabel, result.level
                            ))
                            mainHandler.post {
                                if (listening) {
                                    setStatus("Start marker detected. Recording tone timeline…")
                                    appendLog(if (activeMode) "800 ms active start beep confirmed; pulse timeline started." else "3 kHz start marker confirmed; tone timeline started.")
                                }
                            }
                        }

                        val markerTime = timelineStartMs
                        if (markerTime != null && centerMs > markerTime) {
                            val relativeMs = centerMs - markerTime
                            val timelineLabel = if (activeMode) {
                                if (result.level >= 300) "BUZZER ON" else "silence / low level"
                            } else result.tone.label
                            addToneTimelineLine(String.format(
                                Locale.US, "+%8.1f ms | %-20s | RMS %d",
                                relativeMs, timelineLabel, result.level
                            ))
                        }

                        if (frames % 4 == 0) {
                            val diagnostic = if (activeMode) {
                                activeDecoder.diagnosticSnapshot(result.level)
                            } else {
                                decoder.diagnosticSnapshot(result.tone, result.level)
                            }
                            mainHandler.post {
                                if (listening) {
                                    signalText.text = if (activeMode) {
                                        "Signal\nInput level " + result.level + " · " +
                                            if (result.level >= 300) "BUZZER ON" else "silence / low level"
                                    } else {
                                        "Signal\nInput level " + result.level + " · " + result.tone.label
                                    }
                                    diagnosticsText.text = "Live diagnostics\n" + diagnostic
                                    refreshTimelineView()
                                }
                            }
                        }

                        if (event != null) {
                            mainHandler.post {
                                packetText.text = "Last decoded packet\n" + event.raw
                                if (event.temperature != null && event.humidity != null) {
                                    temperatureText.text = String.format(Locale.US, "%.1f", event.temperature)
                                    humidityText.text = String.format(Locale.US, "%.1f", event.humidity)
                                    setStatus("Reading received successfully.")
                                    appendLog("RX  T=" + event.temperature + " °C  RH=" + event.humidity + "%")
                                } else {
                                    setStatus("Packet received, but its text did not match the expected format.")
                                    appendLog("Unparsed packet: " + event.raw)
                                }
                            }
                        }

                    }
                }
            }
        } catch (e: Exception) {
            if (listening) {
                mainHandler.post {
                    setStatus("Microphone stopped: " + (e.message ?: "audio error"))
                    appendLog("Capture error: " + e.javaClass.simpleName)
                }
            }
        } finally {
            try { audio.stop() } catch (_: Exception) {}
            try { audio.release() } catch (_: Exception) {}
            if (recorder === audio) recorder = null
            listening = false
            mainHandler.post {
                startButton.isEnabled = true
                stopButton.isEnabled = false
                if (statusText.text.toString().startsWith("Listening")) {
                    setStatus("Stopped.")
                }
            }
        }
    }

    private fun stopListening() {
        if (!listening) return
        listening = false
        setStatus("Stopping microphone…")
        try { recorder?.stop() } catch (_: Exception) {}
        startButton.isEnabled = true
        stopButton.isEnabled = false
    }

    override fun onDestroy() {
        stopListening()
        super.onDestroy()
    }

    private enum class Tone(val label: String) {
        ZERO("1 kHz / bit 0"),
        ONE("2 kHz / bit 1"),
        START("3 kHz / start"),
        NONE("silence / unclear")
    }

    private data class ToneResult(val tone: Tone, val level: Int)

    private fun classify(samples: ShortArray): ToneResult {
        var mean = 0.0
        for (sample in samples) mean += sample.toDouble()
        mean /= samples.size

        var squareSum = 0.0
        for (sample in samples) {
            val centered = sample.toDouble() - mean
            squareSum += centered * centered
        }
        val rms = sqrt(squareSum / samples.size)
        if (rms < 90.0) return ToneResult(Tone.NONE, rms.toInt())

        val m1000 = goertzelMagnitude(samples, 1000.0, mean)
        val m2000 = goertzelMagnitude(samples, 2000.0, mean)
        val m3000 = goertzelMagnitude(samples, 3000.0, mean)
        val best = max(m1000, max(m2000, m3000))

        if (best < 65.0 || best / rms < 0.20) {
            return ToneResult(Tone.NONE, rms.toInt())
        }

        val tone = when {
            best == m3000 -> Tone.START
            best == m2000 -> Tone.ONE
            else -> Tone.ZERO
        }
        return ToneResult(tone, rms.toInt())
    }

    private fun goertzelMagnitude(samples: ShortArray, frequency: Double, mean: Double): Double {
        val omega = 2.0 * PI * frequency / sampleRate
        val coefficient = 2.0 * cos(omega)
        var q1 = 0.0
        var q2 = 0.0

        for (sample in samples) {
            val value = sample.toDouble() - mean
            val q0 = value + coefficient * q1 - q2
            q2 = q1
            q1 = q0
        }

        val power = q1 * q1 + q2 * q2 - coefficient * q1 * q2
        return sqrt(max(0.0, power)) / samples.size
    }

    private class ActiveDecoder {
        private enum class State { WAIT_START, READ_FRAME }

        private var state = State.WAIT_START
        private var loudSinceMs: Double? = null
        private var dataStartMs = 0.0
        private var bitIndex = 0
        private var currentByte = 0
        private var bitsInByte = 0
        private val frameBytes = ArrayList<Int>()
        private var expectedFrameBytes = -1
        private var sampleCount = 0
        private var loudSamples = 0
        private var startEvent = false

        fun reset() {
            state = State.WAIT_START
            loudSinceMs = null
            dataStartMs = 0.0
            bitIndex = 0
            currentByte = 0
            bitsInByte = 0
            frameBytes.clear()
            expectedFrameBytes = -1
            sampleCount = 0
            loudSamples = 0
            startEvent = false
        }

        fun takeStartEvent(): Boolean {
            val value = startEvent
            startEvent = false
            return value
        }

        fun diagnosticSnapshot(level: Int): String {
            val bits = bitIndex
            val frameStatus = if (expectedFrameBytes < 0) "reading length byte"
                else "received ${frameBytes.size}/${expectedFrameBytes} frame bytes"
            return "Mode: active OOK pulse width | RMS $level" +
                "\nDecoder: $state | accepted bits: $bits" +
                "\nFrame: $frameStatus" +
                "\nCurrent sample window: $loudSamples/$sampleCount loud frames" +
                "\nThreshold: 300 RMS (sound above threshold = buzzer ON)"
        }

        fun accept(timeMs: Double, level: Int): AcousticDecoder.Packet? {
            val loud = level >= 300

            if (state == State.WAIT_START) {
                if (loud) {
                    if (loudSinceMs == null) loudSinceMs = timeMs
                    if (timeMs - (loudSinceMs ?: timeMs) >= 500.0) {
                        state = State.READ_FRAME
                        dataStartMs = (loudSinceMs ?: timeMs) + 1200.0
                        bitIndex = 0
                        currentByte = 0
                        bitsInByte = 0
                        frameBytes.clear()
                        expectedFrameBytes = -1
                        startEvent = true
                    }
                } else {
                    loudSinceMs = null
                }
                return null
            }

            val targetCenter = dataStartMs + 100.0 + bitIndex * 200.0
            if (timeMs < targetCenter - 30.0) return null

            if (timeMs <= targetCenter + 30.0) {
                sampleCount++
                if (loud) loudSamples++
                return null
            }

            val bit = if (sampleCount > 0 && loudSamples * 2 >= sampleCount) 1 else 0
            sampleCount = 0
            loudSamples = 0
            return appendBit(bit)
        }

        private fun appendBit(bit: Int): AcousticDecoder.Packet? {
            currentByte = (currentByte shl 1) or bit
            bitsInByte++
            bitIndex++

            if (bitsInByte < 8) return null

            val value = currentByte
            frameBytes.add(value)
            currentByte = 0
            bitsInByte = 0

            if (frameBytes.size == 1) {
                if (value !in 1..80) {
                    reset()
                    return null
                }
                expectedFrameBytes = value + 2 // length + payload + CRC byte
            }

            if (expectedFrameBytes > 0 && frameBytes.size == expectedFrameBytes) {
                val length = frameBytes[0]
                val payloadBytes = frameBytes.subList(1, 1 + length)
                val receivedCrc = frameBytes.last()
                val payload = payloadBytes.joinToString("") { it.toChar().toString() }
                val calculatedCrc = crc8(payloadBytes)
                val packet = if (receivedCrc == calculatedCrc) parse(payload) else null
                reset()
                return packet
            }
            return null
        }

        private fun crc8(bytes: List<Int>): Int {
            var crc = 0
            for (value in bytes) {
                crc = crc xor value
                repeat(8) {
                    crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF
                    else (crc shl 1) and 0xFF
                }
            }
            return crc
        }

        private fun parse(raw: String): AcousticDecoder.Packet? {
            val regex = Regex("""T:([-+]?\d+(?:\.\d+)?),H:([-+]?\d+(?:\.\d+)?)""")
            val match = regex.matchEntire(raw.trim()) ?: return null
            return AcousticDecoder.Packet(
                raw,
                match.groupValues[1].toDoubleOrNull(),
                match.groupValues[2].toDoubleOrNull()
            )
        }
    }

    private class AcousticDecoder {
        data class Packet(
            val raw: String,
            val temperature: Double?,
            val humidity: Double?
        )

        private enum class State { WAIT_START, DECODE }

        private var state = State.WAIT_START
        private var firstStartMs = 0.0
        private var startFrames = 0
        private var dataStartMs = 0.0
        private var bitIndex = 0
        private var currentByte = 0
        private var bitsInByte = 0
        private val message = StringBuilder()
        private val receivedBits = StringBuilder()
        private val timingErrors = ArrayList<Double>()
        private var startEvent = false

        fun diagnosticSnapshot(tone: Tone, level: Int): String {
            val bits = receivedBits.toString()
            val ascii = StringBuilder()
            var index = 0
            while (index + 8 <= bits.length) {
                val byteValue = bits.substring(index, index + 8).toInt(2)
                ascii.append(if (byteValue in 32..126) byteValue.toChar() else '.')
                index += 8
            }
            val timing = if (timingErrors.isEmpty()) {
                "no bits sampled yet"
            } else {
                timingErrors.takeLast(8).joinToString(", ") { String.format(Locale.US, "%+.1f", it) + " ms" }
            }
            return "Tone: " + tone.label + " | RMS " + level +
                "\nDecoder: " + state.name + " | accepted bits: " + bits.length +
                "\nBits: " + (if (bits.isEmpty()) "none" else bits.takeLast(160)) +
                "\nASCII: " + (if (ascii.isEmpty()) "none" else ascii.toString()) +
                "\nBit timing error (last 8): " + timing
        }

        fun reset(clearDiagnostics: Boolean = true) {
            state = State.WAIT_START
            firstStartMs = 0.0
            startFrames = 0
            dataStartMs = 0.0
            bitIndex = 0
            currentByte = 0
            bitsInByte = 0
            message.setLength(0)
            if (clearDiagnostics) {
                receivedBits.setLength(0)
                timingErrors.clear()
            }
            startEvent = false
        }

        fun takeStartEvent(): Boolean {
            val value = startEvent
            startEvent = false
            return value
        }

        fun accept(timeMs: Double, tone: Tone, level: Int): Packet? {
            if (state == State.WAIT_START) {
                if (tone == Tone.START) {
                    if (startFrames == 0) {
                        firstStartMs = timeMs - 10.67
                        receivedBits.setLength(0)
                        timingErrors.clear()
                    }
                    startFrames++
                    if (startFrames >= 3) {
                        state = State.DECODE
                        dataStartMs = firstStartMs + 300.0
                        bitIndex = 0
                        currentByte = 0
                        bitsInByte = 0
                        message.setLength(0)
                        startEvent = true
                    }
                } else {
                    startFrames = 0
                }
                return null
            }

            val targetCenter = dataStartMs + 25.0 + bitIndex * 55.0
            if (timeMs < targetCenter - 13.0) return null
            if (timeMs > targetCenter + 13.0) {
                // A missed bit slot or the long end-of-packet silence.
                // Try parsing what we have before resetting.
                val packet = parse(message.toString())
                reset(clearDiagnostics = false)
                return packet
            }

            when (tone) {
                Tone.ZERO -> appendBit(0, timeMs - targetCenter)
                Tone.ONE -> appendBit(1, timeMs - targetCenter)
                // Do not treat a quiet/unclear frame inside the sampling
                // window as packet end. The 5 ms inter-bit gap can cause it.
                Tone.START, Tone.NONE -> Unit
            }
            return null
        }

        private fun appendBit(bit: Int, timingErrorMs: Double) {
            receivedBits.append(bit)
            timingErrors.add(timingErrorMs)
            currentByte = (currentByte shl 1) or bit
            bitsInByte++
            bitIndex++

            if (bitsInByte == 8) {
                val character = currentByte.toChar()
                message.append(if (character.code in 32..126) character else '?')
                currentByte = 0
                bitsInByte = 0
            }
        }

        private fun parse(raw: String): Packet? {
            val regex = Regex("""T:([-+]?\d+(?:\.\d+)?),H:([-+]?\d+(?:\.\d+)?)""")
            val match = regex.matchEntire(raw.trim()) ?: return null
            val temperature = match.groupValues[1].toDoubleOrNull()
            val humidity = match.groupValues[2].toDoubleOrNull()
            return Packet(raw, temperature, humidity)
        }
    }
}
