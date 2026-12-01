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
import android.widget.PopupMenu
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

class MainActivity : Activity() {
    private val sampleRate = 48000
    // 960 samples = exactly 20 cycles at 1 kHz, 40 at 2 kHz, and 60 at 3 kHz.
    // A 240-sample hop gives 5 ms timing resolution for the 50 ms tone / 5 ms gap protocol.
    private val windowSize = 960
    private val hopSize = 240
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
    private lateinit var modeInfoText: TextView
    private lateinit var copyCodeButton: Button
    private lateinit var modeMenuButton: Button
    private lateinit var calibrateButton: Button
    private lateinit var logTitle: TextView
    @Volatile private var singleShot = false
    @Volatile private var calibrating = false
    @Volatile private var calibratedRms = 0
    private enum class Mode { PASSIVE, ACTIVE }
    @Volatile private var selectedMode = Mode.PASSIVE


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
          // AcousticRX reference tone: tap Calibrate in the app, then reset the Arduino.
          tone(BUZZER, 2000);
          delay(700);
          noTone(BUZZER);
          delay(300);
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
        #define CARRIER_HZ 2000
        #define SLOT_MS 200

        DHT dht(DHTPIN, DHTTYPE);

        byte crc8(const byte *data, byte length) {
          byte crc = 0;
          for (byte i = 0; i < length; i++) {
            crc ^= data[i];
            for (byte b = 0; b < 8; b++)
              crc = (crc & 0x80) ? (byte)((crc << 1) ^ 0x07) : (byte)(crc << 1);
          }
          return crc;
        }

        void sendBit(bool bit) {
          unsigned int pulse = bit ? 150 : 50;
          tone(BUZZER, CARRIER_HZ);
          delay(pulse);
          noTone(BUZZER);
          delay(SLOT_MS - pulse);
        }

        void sendByte(byte value) {
          for (int bit = 7; bit >= 0; bit--) sendBit((value >> bit) & 1);
        }

        void sendPacket(const String &message) {
          byte length = (byte)message.length();
          byte frame[64];
          frame[0] = length;
          for (byte i = 0; i < length; i++) frame[i + 1] = (byte)message[i];
          frame[length + 1] = crc8(frame, length + 1);

          tone(BUZZER, CARRIER_HZ);
          delay(800);
          noTone(BUZZER);
          delay(400);
          for (byte i = 0; i < length + 2; i++) sendByte(frame[i]);
        }

        void setup() {
          Serial.begin(9600);
          pinMode(BUZZER, OUTPUT);
          dht.begin();
          // AcousticRX reference tone: tap Calibrate in the app, then reset the Arduino.
          tone(BUZZER, 2000);
          delay(700);
          noTone(BUZZER);
          delay(300);
        }

        void loop() {
          float humidity = dht.readHumidity();
          float temperature = dht.readTemperature();
          if (isnan(humidity) || isnan(temperature)) { delay(2000); return; }
          String message = "T:" + String(temperature, 1) + ",H:" + String(humidity, 1);
          Serial.println(message);
          sendPacket(message);
          delay(5000);
        }
    """.trimIndent()

    @Volatile private var listening = false
    @Volatile private var recorder: AudioRecord? = null
    private var audioThread: Thread? = null
    private val decoder = AcousticDecoder()
    private val activeDecoder = ActiveDecoder()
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
        calibratedRms = getSharedPreferences("acousticrx", MODE_PRIVATE)
            .getInt("calibrated_buzzer_rms", 0)
        activeDecoder.setCalibration(calibratedRms, getSharedPreferences("acousticrx", MODE_PRIVATE)
            .getFloat("calibrated_strength_2k", 0f).toDouble())
        buildUi()
        setStatus(if (calibratedRms > 0) "Buzzer calibrated. Ready to receive." else "Ready. Calibrate the Arduino buzzer first.")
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
            contentDescription = "Select receiver mode"
            setOnClickListener { showModeMenu() }
        }
        header.addView(modeMenuButton, LinearLayout.LayoutParams(dp(52), dp(48)))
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
        modeInfoText.visibility = android.view.View.GONE
        copyCodeButton = Button(this).apply {
            text = "COPY PASSIVE ARDUINO CODE"
            setOnClickListener { copyArduinoCode() }
        }
        content.addView(copyCodeButton, matchWrap())
        copyCodeButton.visibility = android.view.View.GONE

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
        diagnosticsText.visibility = android.view.View.GONE

        timelineText = section("Tone timeline", "Start listening to capture the tone timeline.")
        content.addView(timelineText, matchWrap())
        timelineText.visibility = android.view.View.GONE

        copyTimelineButton = Button(this).apply {
            text = "COPY TONE TIMELINE"
            setOnClickListener { copyToneTimeline() }
        }
        content.addView(copyTimelineButton, matchWrap())
        copyTimelineButton.visibility = android.view.View.GONE

        packetText = section("Last decoded packet", "No packet received yet")
        content.addView(packetText, matchWrap())

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, dp(8))
        }
        calibrateButton = Button(this).apply {
            text = "CALIBRATE BUZZER"
            setOnClickListener { requestAndCalibrate() }
        }
        startButton = Button(this).apply {
            text = "RECEIVE ONCE"
            setTextColor(Color.WHITE)
            setBackground(rounded(Color.rgb(22, 163, 74), 12))
            setOnClickListener { requestAndReceiveOnce() }
        }
        stopButton = Button(this).apply {
            text = "STOP"
            isEnabled = false
            setOnClickListener { stopListening() }
        }
        controls.addView(calibrateButton, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
            marginEnd = dp(6)
        })
        controls.addView(startButton, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
            marginStart = dp(6)
        })
        content.addView(controls)
        stopButton.visibility = android.view.View.GONE
        content.addView(stopButton, matchWrap())

        logTitle = TextView(this).apply {
            text = "RECEIVER LOG"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(muted)
            setPadding(0, dp(16), 0, dp(8))
        }
        content.addView(logTitle)
        logTitle.visibility = android.view.View.GONE

        logText = TextView(this).apply {
            text = "AcousticRX initialized.\nProtocol: 3 kHz start, 1/2 kHz FSK, 50 ms tones + 5 ms gaps."
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.rgb(209, 213, 219))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(panel, 12)
        }
        content.addView(logText, matchWrap())
        logText.visibility = android.view.View.GONE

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
        applyMode(Mode.PASSIVE)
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
        menu.menu.add("Receiver mode: Passive FSK")
        menu.menu.add("Receiver mode: Active OOK")
        menu.menu.add("Show / hide setup and Arduino code")
        menu.menu.add("Show / hide diagnostics and tone timeline")
        menu.menu.add("Show / hide receiver log")
        menu.menu.add("Continuous listening (advanced)")
        menu.menu.add("Copy Arduino sketch")
        menu.setOnMenuItemClickListener {
            when (it.title.toString()) {
                "Receiver mode: Passive FSK" -> applyMode(Mode.PASSIVE)
                "Receiver mode: Active OOK" -> applyMode(Mode.ACTIVE)
                "Show / hide setup and Arduino code" -> {
                    val show = modeInfoText.visibility != android.view.View.VISIBLE
                    modeInfoText.visibility = if (show) android.view.View.VISIBLE else android.view.View.GONE
                    copyCodeButton.visibility = if (show) android.view.View.VISIBLE else android.view.View.GONE
                }
                "Show / hide diagnostics and tone timeline" -> {
                    val show = diagnosticsText.visibility != android.view.View.VISIBLE
                    val v = if (show) android.view.View.VISIBLE else android.view.View.GONE
                    diagnosticsText.visibility = v
                    timelineText.visibility = v
                    copyTimelineButton.visibility = v
                }
                "Show / hide receiver log" -> {
                    val show = logText.visibility != android.view.View.VISIBLE
                    val v = if (show) android.view.View.VISIBLE else android.view.View.GONE
                    logTitle.visibility = v
                    logText.visibility = v
                }
                "Continuous listening (advanced)" -> {
                    singleShot = false
                    calibrating = false
                    requestAndStart()
                }
                "Copy Arduino sketch" -> copyArduinoCode()
            }
            true
        }
        menu.show()
    }

    private fun applyMode(mode: Mode) {
        if (listening) stopListening()
        selectedMode = mode
        decoder.reset()
        activeDecoder.reset()
        clearToneTimeline()
        packetText.text = "Last decoded packet\nNo packet received yet"
        temperatureText.text = "--.-"
        humidityText.text = "--.-"
        if (mode == Mode.PASSIVE) {
            modeInfoText.text = """PASSIVE MODE · FREQUENCY-TONE FSK

                |WIRING
                |Keep the same direct buzzer-to-Arduino output/GND wiring already tested.
                |DHT22 VCC → 5V; GND → GND; DATA → D2. Bare 4-pin DHT22 needs a 4.7kΩ–10kΩ DATA-to-5V pull-up.
                |
                |PROTOCOL
                |3 kHz start (200 ms), then 100 ms silence. 1 kHz = 0; 2 kHz = 1.
                |Each data tone is 50 ms followed by 5 ms silence. ASCII bytes are MSB-first.
                |
                |CALIBRATION
                |Tap CALIBRATE BUZZER, then reset the Arduino. It plays a 2 kHz reference tone at startup.
                |
                |RECEIVE
                |Tap RECEIVE ONCE. The app stops after one valid packet; the Arduino sketch repeats every 5 seconds.
            """.trimMargin()
            copyCodeButton.text = "COPY PASSIVE FSK ARDUINO CODE"
            diagnosticsText.text = "Live diagnostics\nMode: passive FSK\nTone: waiting\nBits: none\nASCII: none"
            setStatus("Passive frequency-tone mode selected.")
        startButton.text = "RECEIVE ONCE"
        } else {
            modeInfoText.text = """ACTIVE MODE · MORSE-STYLE ON/OFF PULSES

                |WIRING
                |Use the same direct buzzer-to-Arduino output/GND connection already tested with tone().
                |DHT22 VCC → 5V; GND → GND; DATA → D2. Bare 4-pin DHT22 needs a 4.7kΩ–10kΩ DATA-to-5V pull-up.
                |No BC547 or external supply is specified. This uses the same Arduino output, turning its 2 kHz tone on and off.
                |
                |PROTOCOL
                |Start: 800 ms tone, then 400 ms silence.
                |Each bit is a 200 ms slot: 0 = 50 ms tone + 150 ms silence; 1 = 150 ms tone + 50 ms silence.
                |Frame: length byte + ASCII payload + CRC-8. Bits are MSB-first.
                |
                |CALIBRATION
                |Tap CALIBRATE BUZZER, then reset the Arduino. It plays a 2 kHz reference tone at startup.
                |
                |RECEIVE
                |Tap RECEIVE ONCE. The app stops after one CRC-valid packet; the Arduino sketch repeats every 5 seconds.
            """.trimMargin()
            copyCodeButton.text = "COPY ACTIVE PULSE ARDUINO CODE"
            diagnosticsText.text = "Live diagnostics\nMode: active pulse decoding\nWaiting for 800 ms start tone"
            setStatus("Active pulse mode selected.")
        startButton.text = "RECEIVE ONCE"
        }
        appendLog(if (mode == Mode.PASSIVE) "Switched to passive FSK mode." else "Switched to active pulse mode.")
    }

    private fun copyArduinoCode() {
        val code = if (selectedMode == Mode.PASSIVE) passiveArduinoCode else activeArduinoCode
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("AcousticRX Arduino sketch", code))
        copyCodeButton.text = "ARDUINO CODE COPIED"
        appendLog(if (selectedMode == Mode.PASSIVE) "Passive FSK Arduino sketch copied." else "Active pulse Arduino sketch copied.")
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
                "AcousticRX tone timeline (5 ms analysis hop)\n" +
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
        singleShot = false
        calibrating = false
        requestMicrophoneAndStart()
    }

    private fun requestAndReceiveOnce() {
        singleShot = true
        calibrating = false
        requestMicrophoneAndStart()
    }

    private fun requestAndCalibrate() {
        singleShot = false
        calibrating = true
        requestMicrophoneAndStart()
    }

    private fun requestMicrophoneAndStart() {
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
            calibrateButton.isEnabled = false
            stopButton.isEnabled = true
            stopButton.visibility = android.view.View.VISIBLE
            setStatus(when {
                calibrating -> "Waiting for the 2 kHz reference tone. Reset the Arduino now."
                singleShot -> "Listening for one valid packet…"
                else -> "Continuous listening. Start the Arduino transmitter."
            })
            appendLog(if (calibrating) "Buzzer calibration started." else if (singleShot) "One-shot reception started." else "Continuous listening started.")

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
        var calibrationHits = 0
        var calibrationLevelSum = 0L
        var calibrationStrengthSum = 0.0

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
                        if (calibrating) {
                            if (result.tone == Tone.ONE && result.strength2k >= 0.16 && result.level >= 35) {
                                calibrationHits++
                                calibrationLevelSum += result.level
                                calibrationStrengthSum += result.strength2k
                            } else {
                                calibrationHits = 0
                                calibrationLevelSum = 0L
                                calibrationStrengthSum = 0.0
                            }
                            if (calibrationHits >= 12) {
                                val measured = (calibrationLevelSum / calibrationHits).toInt()
                                val measuredStrength = calibrationStrengthSum / calibrationHits
                                calibratedRms = measured
                                activeDecoder.setCalibration(measured, measuredStrength)
                                getSharedPreferences("acousticrx", MODE_PRIVATE).edit()
                                    .putInt("calibrated_buzzer_rms", measured)
                                    .putFloat("calibrated_strength_2k", measuredStrength.toFloat())
                                    .putBoolean("buzzer_calibrated", true).apply()
                                calibrating = false
                                listening = false
                                mainHandler.post {
                                    setStatus("Buzzer calibrated. Reference level: $measured RMS.")
                                    appendLog("Buzzer calibration saved; reference RMS=$measured.")
                                    calibrateButton.isEnabled = true
                                    startButton.isEnabled = true
                                }
                                break
                            }
                            if (frames % 4 == 0) mainHandler.post {
                                if (listening && calibrating) {
                                    signalText.text = "Signal\nCalibration input RMS ${result.level}"
                                    diagnosticsText.text = "Calibration\nListening for a sustained 2 kHz reference tone."
                                }
                            }
                            frames++
                            continue
                        }
                        val activeMode = selectedMode == Mode.ACTIVE
                        val event = if (activeMode) activeDecoder.accept(centerMs, result.level, result.strength2k)
                            else decoder.accept(centerMs, result.tone, result.level)
                        frames++

                        val startDetected = if (activeMode) activeDecoder.takeStartEvent() else decoder.takeStartEvent()
                        if (startDetected) {
                            timelineStartMs = centerMs
                            addToneTimelineLine(String.format(
                                Locale.US, "+%8.1f ms | START MARKER CONFIRMED | %s | RMS %d",
                                0.0, if (activeMode) "800 ms pulse start" else result.tone.label, result.level
                            ))
                            mainHandler.post {
                                if (listening) {
                                    setStatus(if (activeMode) "Active start tone detected." else "3 kHz start marker detected.")
                                    appendLog(if (activeMode) "800 ms active start tone confirmed." else "3 kHz FSK start marker confirmed.")
                                }
                            }
                        }

                        val markerTime = timelineStartMs
                        if (markerTime != null && centerMs > markerTime) {
                            val relativeMs = centerMs - markerTime
                            val timelineLabel = if (activeMode) { if (activeDecoder.lastLoud) "BUZZER ON" else "silence / OFF" } else result.tone.label
                            addToneTimelineLine(String.format(
                                Locale.US, "+%8.1f ms | %-20s | RMS %d",
                                relativeMs, timelineLabel, result.level
                            ))
                        }

                        if (frames % 4 == 0) {
                            val diagnostic = if (activeMode) activeDecoder.diagnosticSnapshot(result.level) else decoder.diagnosticSnapshot(result)
                            mainHandler.post {
                                if (listening) {
                                    signalText.text = if (activeMode) "Signal\nInput level " + result.level + " · " + (if (activeDecoder.lastLoud) "BUZZER ON" else "silence / OFF") else "Signal\nInput level " + result.level + " · " + result.tone.label
                                    diagnosticsText.text = "Live diagnostics\n" + diagnostic
                                    refreshTimelineView()
                                }
                            }
                        }

                        if (event != null) {
                            val stopAfterPacket = singleShot
                            if (stopAfterPacket) listening = false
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
                                if (stopAfterPacket) {
                                    setStatus("One-shot reception complete. Microphone stopped.")
                                    appendLog("One-shot receiver stopped after one packet.")
                                }
                            }
                        }
                        if (singleShot && event != null) break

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
                calibrateButton.isEnabled = true
                stopButton.isEnabled = false
                stopButton.visibility = android.view.View.GONE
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
        calibrateButton.isEnabled = true
        stopButton.isEnabled = false
        stopButton.visibility = android.view.View.GONE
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

    private data class ToneResult(
        val tone: Tone,
        val level: Int,
        val strength1k: Double,
        val strength2k: Double,
        val strength3k: Double
    )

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
        val minimumRms = if (calibrating) 35.0 else max(35.0, calibratedRms * 0.15)
        if (rms < minimumRms) return ToneResult(Tone.NONE, rms.toInt(), 0.0, 0.0, 0.0)

        val m1000 = goertzelMagnitude(samples, 1000.0, mean)
        val m2000 = goertzelMagnitude(samples, 2000.0, mean)
        val m3000 = goertzelMagnitude(samples, 3000.0, mean)
        val best = max(m1000, max(m2000, m3000))

        val strength1k = m1000 / rms
        val strength2k = m2000 / rms
        val strength3k = m3000 / rms
        if (max(strength1k, max(strength2k, strength3k)) < 0.16) {
            return ToneResult(Tone.NONE, rms.toInt(), strength1k, strength2k, strength3k)
        }

        val tone = when {
            best == m3000 -> Tone.START
            best == m2000 -> Tone.ONE
            else -> Tone.ZERO
        }
        return ToneResult(tone, rms.toInt(), strength1k, strength2k, strength3k)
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
        private enum class State { WAIT_START, READ_BITS }
        private var state = State.WAIT_START
        private var noiseFloor = 35.0
        private var calibratedLevel = 0.0
        private var calibratedStrength = 0.0
        private var firstLoudMs: Double? = null
        private var dataStartMs = 0.0
        private var nextBit = 0
        private var currentByte = 0
        private var bitsInByte = 0
        private val bytes = ArrayList<Int>()
        private var expectedBytes = -1
        private var sampleLoudCount = 0
        private var sampleCount = 0
        private var startEvent = false
        private var packetEvent: AcousticDecoder.Packet? = null
        var lastLoud = false
            private set

        fun reset() {
            state = State.WAIT_START
            noiseFloor = 35.0
            firstLoudMs = null
            dataStartMs = 0.0
            nextBit = 0
            currentByte = 0
            bitsInByte = 0
            bytes.clear()
            expectedBytes = -1
            sampleLoudCount = 0
            sampleCount = 0
            startEvent = false
            packetEvent = null
            lastLoud = false
        }

        fun setCalibration(level: Int, strength: Double) {
            calibratedLevel = level.toDouble()
            calibratedStrength = strength
        }

        fun takeStartEvent(): Boolean {
            val value = startEvent
            startEvent = false
            return value
        }

        fun diagnosticSnapshot(level: Int): String {
            val threshold = max(max(90.0, noiseFloor * 2.5), calibratedLevel * 0.20)
            val decision = if (lastLoud) "BUZZER ON" else "silence / OFF"
            val frame = if (expectedBytes > 0) "${bytes.size}/$expectedBytes" else "length pending"
            return "Mode: OOK pulse-width | RMS $level" +
                "\nAdaptive ON threshold: " + threshold.toInt() +
                "\nCurrent decision: $decision" +
                "\nDecoder: $state | sampled bits: $nextBit" +
                "\nFrame bytes: $frame" +
                "\nCRC-8: checked when complete"
        }

        fun accept(timeMs: Double, level: Int, strength2k: Double): AcousticDecoder.Packet? {
            val threshold = max(max(90.0, noiseFloor * 2.5), calibratedLevel * 0.20)
            val toneThreshold = max(0.16, calibratedStrength * 0.50)
            val loud = level >= threshold && strength2k >= toneThreshold
            lastLoud = loud
            if (state == State.WAIT_START) {
                if (!loud) {
                    noiseFloor = noiseFloor * 0.98 + level * 0.02
                    firstLoudMs = null
                } else {
                    if (firstLoudMs == null) firstLoudMs = timeMs
                    if (timeMs - (firstLoudMs ?: timeMs) >= 600.0) {
                        state = State.READ_BITS
                        dataStartMs = (firstLoudMs ?: timeMs) + 1200.0
                        startEvent = true
                        nextBit = 0
                        currentByte = 0
                        bitsInByte = 0
                        bytes.clear()
                        expectedBytes = -1
                    }
                }
                return null
            }

            val target = dataStartMs + nextBit * 200.0 + 100.0
            if (timeMs < target - 12.0 || timeMs > target + 12.0) return null
            sampleCount++
            if (loud) sampleLoudCount++
            if (sampleCount >= 3) {
                appendBit(if (sampleLoudCount >= 2) 1 else 0)
                sampleCount = 0
                sampleLoudCount = 0
            }
            val result = packetEvent
            packetEvent = null
            return result
        }

        private fun appendBit(bit: Int) {
            currentByte = (currentByte shl 1) or bit
            bitsInByte++
            nextBit++
            if (bitsInByte == 8) {
                bytes.add(currentByte)
                currentByte = 0
                bitsInByte = 0
                if (bytes.size == 1) expectedBytes = bytes[0] + 2
                if (expectedBytes > 0 && bytes.size == expectedBytes) {
                    val length = bytes[0]
                    val payload = bytes.subList(1, 1 + length).map { it.toByte() }.toByteArray()
                    val receivedCrc = bytes[length + 1]
                    val calculatedCrc = crc8(bytes.subList(0, length + 1))
                    val raw = payload.toString(Charsets.US_ASCII)
                    if (receivedCrc == calculatedCrc) {
                        val match = Regex("""T:([-+]?\d+(?:\.\d+)?),H:([-+]?\d+(?:\.\d+)?)""").matchEntire(raw.trim())
                        val temp = match?.groupValues?.get(1)?.toDoubleOrNull()
                        val humidity = match?.groupValues?.get(2)?.toDoubleOrNull()
                        packetEvent = AcousticDecoder.Packet(raw, temp, humidity)
                    }
                    state = State.WAIT_START
                    firstLoudMs = null
                    nextBit = 0
                    currentByte = 0
                    bitsInByte = 0
                    bytes.clear()
                    expectedBytes = -1
                }
            }
        }

        private fun crc8(values: List<Int>): Int {
            var crc = 0
            for (value in values) {
                crc = crc xor value
                repeat(8) {
                    crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
                }
            }
            return crc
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

        fun diagnosticSnapshot(result: ToneResult): String {
            val tone = result.tone
            val level = result.level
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
                "\nGoertzel strength / RMS: 1 kHz " + String.format(Locale.US, "%.2f", result.strength1k) +
                " | 2 kHz " + String.format(Locale.US, "%.2f", result.strength2k) +
                " | 3 kHz " + String.format(Locale.US, "%.2f", result.strength3k) +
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
                        firstStartMs = timeMs - 10.0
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
