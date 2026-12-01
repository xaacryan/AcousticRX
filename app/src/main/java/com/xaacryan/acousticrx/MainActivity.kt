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

        val title = TextView(this).apply {
            text = "AcousticRX"
            textSize = 30f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        }
        content.addView(title)

        val subtitle = TextView(this).apply {
            text = "Offline acoustic sensor receiver"
            textSize = 14f
            setTextColor(muted)
            setPadding(0, dp(3), 0, dp(18))
        }
        content.addView(subtitle)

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
                        val event = decoder.accept(centerMs, result.tone, result.level)
                        frames++

                        if (decoder.takeStartEvent()) {
                            timelineStartMs = centerMs
                            addToneTimelineLine(String.format(
                                Locale.US, "+%8.1f ms | START MARKER CONFIRMED | %s | RMS %d",
                                0.0, result.tone.label, result.level
                            ))
                            mainHandler.post {
                                if (listening) {
                                    setStatus("Start marker detected. Recording tone timeline…")
                                    appendLog("3 kHz start marker confirmed; tone timeline started.")
                                }
                            }
                        }

                        val markerTime = timelineStartMs
                        if (markerTime != null && centerMs > markerTime) {
                            val relativeMs = centerMs - markerTime
                            addToneTimelineLine(String.format(
                                Locale.US, "+%8.1f ms | %-20s | RMS %d",
                                relativeMs, result.tone.label, result.level
                            ))
                        }

                        if (frames % 4 == 0) {
                            val diagnostic = decoder.diagnosticSnapshot(result.tone, result.level)
                            mainHandler.post {
                                if (listening) {
                                    signalText.text = "Signal\nInput level " + result.level + " · " + result.tone.label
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
