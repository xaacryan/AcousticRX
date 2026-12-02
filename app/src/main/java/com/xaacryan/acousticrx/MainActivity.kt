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
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

class MainActivity : Activity() {
 private val sampleRate=48000; private val windowSize=960; private val hopSize=240
 private val handler=Handler(Looper.getMainLooper())
 private enum class Mode { MORSE, TONAL }
 private enum class Page { HOME,LIVE,LOGS,SETTINGS,CALIBRATION,SKETCHES,WIRING,DIAGNOSTICS,CONTINUOUS }
 private var page=Page.HOME
 @Volatile private var mode=Mode.MORSE
 private lateinit var modeSwitch:Switch
 @Volatile private var morseCalibrating=false
 @Volatile private var morseCalibratedRms=0
 private val morseDecoder=MorseDecoder()
 @Volatile private var listening=false
 @Volatile private var calibrating=false
 @Volatile private var calibratedRms=0
 @Volatile private var calibratedStrength=0.0
 @Volatile private var recorder:AudioRecord?=null
 private lateinit var root:LinearLayout; private lateinit var content:LinearLayout; private lateinit var backButton:Button; private lateinit var menuButton:Button
 private lateinit var statusText:TextView; private lateinit var listenButton:Button; private lateinit var stopButton:Button
 private lateinit var calibrationText:TextView; private lateinit var logText:TextView
 private lateinit var signalText:TextView; private lateinit var packetText:TextView; private lateinit var diagnosticsText:TextView
 private var status="Receiver is idle."; private var temperature="--.-"; private var humidity="--.-"
 private var packet="No packet received yet."; private var signal="Waiting for audio."; private var diagnostics="No diagnostics yet."
 private val decoder=AcousticDecoder()
 private val bg=Color.rgb(12,17,28); private val panel=Color.rgb(27,36,52)
 private val accent=Color.rgb(64,190,255); private val green=Color.rgb(74,222,128); private val muted=Color.rgb(158,170,188)
 private val sketch by lazy { assets.open("AcousticRX_Uno_DHT22.ino").bufferedReader().use { it.readText() } }
 private val morseSketch by lazy { assets.open("AcousticRX_Uno_DHT22_Morse.ino").bufferedReader().use { it.readText() } }

 override fun onCreate(savedInstanceState:Bundle?){
  super.onCreate(savedInstanceState); window.statusBarColor=bg; window.navigationBarColor=bg
  val p=getSharedPreferences("acousticrx",MODE_PRIVATE)
  mode=if(p.getString("receiver_mode","MORSE")=="TONAL")Mode.TONAL else Mode.MORSE
  morseCalibratedRms=p.getInt("morse_calibrated_rms",0)
  calibratedRms=p.getInt("calibrated_buzzer_rms_3k",0); calibratedStrength=p.getFloat("calibrated_strength_3k",0f).toDouble()
  buildShell(); showPage(Page.HOME); setStatus(if(mode==Mode.MORSE){if(morseCalibratedRms>0)"Morse calibration saved." else "Morse calibration not completed."}else{if(calibratedRms>0)"Tonal calibration saved." else "Tonal calibration not completed."})
 }
 private fun buildShell(){
  root=LinearLayout(this).apply{orientation=1;setBackgroundColor(bg)}
  root.addView(View(this).apply{setBackgroundColor(accent)},LinearLayout.LayoutParams(-1,dp(4)))
  val bar=LinearLayout(this).apply{orientation=0;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(18),dp(8),dp(12),dp(8))}
  backButton=Button(this).apply{text="‹";textSize=28f;setTextColor(Color.WHITE);background=round(bg);visibility=View.GONE;setOnClickListener{showPage(Page.HOME)}}
  bar.addView(backButton,LinearLayout.LayoutParams(dp(40),dp(46)))
  bar.addView(TextView(this).apply{text="AcousticRX";textSize=22f;setTextColor(Color.WHITE);typeface=Typeface.DEFAULT_BOLD},LinearLayout.LayoutParams(0,dp(52),1f))
  modeSwitch=Switch(this).apply{textOn="MORSE";textOff="TONAL";showText=true;isChecked=mode==Mode.MORSE;setTextColor(Color.WHITE);setOnCheckedChangeListener{_,checked->if(listening)stopListening();mode=if(checked)Mode.MORSE else Mode.TONAL;getSharedPreferences("acousticrx",MODE_PRIVATE).edit().putString("receiver_mode",mode.name).apply();showPage(Page.HOME)}}
  bar.addView(modeSwitch,LinearLayout.LayoutParams(-2,dp(48)))
  menuButton=Button(this).apply{text="LIVE";textSize=13f;setTextColor(Color.WHITE);background=round(panel);setOnClickListener{if(page==Page.HOME)showPage(Page.LIVE)else showMenu(this)}}
  bar.addView(menuButton,LinearLayout.LayoutParams(dp(82),dp(46)))
  root.addView(bar)
  val scroll=ScrollView(this);content=LinearLayout(this).apply{orientation=1;setPadding(dp(18),dp(8),dp(18),dp(24))}
  scroll.addView(content);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
  root.setOnApplyWindowInsetsListener{v,i->val t=if(Build.VERSION.SDK_INT>=30)i.getInsets(WindowInsets.Type.statusBars()).top else i.systemWindowInsetTop
   val b=if(Build.VERSION.SDK_INT>=30)i.getInsets(WindowInsets.Type.navigationBars()).bottom else i.systemWindowInsetBottom
   v.setPadding(0,t,0,b);i}
  setContentView(root);root.requestApplyInsets()
 }
 private fun showMenu(anchor:View){
  val m=PopupMenu(this,anchor)
  listOf("Tonal Receiver","Morse Receiver","Live Feed","Logs","Settings","Calibration","Arduino Sketches","Wiring Diagram & Instructions","Diagnostics","Continuous Reading (coming later)").forEach{m.menu.add(it)}
  m.setOnMenuItemClickListener{when(it.title.toString()){
   "Tonal Receiver"->{if(listening)stopListening();mode=Mode.TONAL;modeSwitch.isChecked=false;getSharedPreferences("acousticrx",MODE_PRIVATE).edit().putString("receiver_mode",mode.name).apply();showPage(Page.HOME)}
   "Morse Receiver"->{if(listening)stopListening();mode=Mode.MORSE;modeSwitch.isChecked=true;getSharedPreferences("acousticrx",MODE_PRIVATE).edit().putString("receiver_mode",mode.name).apply();showPage(Page.HOME)}
   "Live Feed"->showPage(Page.LIVE);"Logs"->showPage(Page.LOGS);"Settings"->showPage(Page.SETTINGS);"Calibration"->showPage(Page.CALIBRATION)
   "Arduino Sketches"->showPage(Page.SKETCHES);"Wiring Diagram & Instructions"->showPage(Page.WIRING)
   "Diagnostics"->showPage(Page.DIAGNOSTICS);"Continuous Reading (coming later)"->showPage(Page.CONTINUOUS);else->showPage(Page.HOME)};true};m.show()
 }
 private fun showPage(p:Page){
  page=p;content.removeAllViews();if(::backButton.isInitialized)backButton.visibility=if(p==Page.HOME)View.GONE else View.VISIBLE;if(::menuButton.isInitialized)menuButton.text=if(p==Page.HOME)"LIVE FEED" else "⋮"
  when(p){
   Page.HOME->{txt(if(mode==Mode.MORSE)"MORSE RECEIVER" else "TONAL RECEIVER",12f,accent,true);txt("Ready to listen",27f,Color.WHITE,true)
    statusText=card(status,15f,green)
    listenButton=button("LISTEN",green){calibrating=false;morseCalibrating=false;requestMic()};listenButton.isEnabled=!listening;content.addView(listenButton,params(58))
    stopButton=button("STOP LISTENING",Color.rgb(190,65,65)){stopListening()};stopButton.isEnabled=listening;content.addView(stopButton,params(58))
    content.addView(button("⋮  MENU",panel){showMenu(menuButton)},params(50))
    txt("Use the top toggle to switch receiver modes. The menu contains mode-specific tools.",13f,muted)}
   Page.LIVE->{txt(if(mode==Mode.MORSE)"MORSE LIVE FEED" else "TONAL LIVE FEED",12f,accent,true);txt("Current receiver activity",24f,Color.WHITE,true);card(status,14f,green)
    val row=LinearLayout(this).apply{orientation=0}
    row.addView(reading("TEMPERATURE",temperature,"°C"),LinearLayout.LayoutParams(0,dp(120),1f).apply{marginEnd=dp(6)})
    row.addView(reading("HUMIDITY",humidity,"%"),LinearLayout.LayoutParams(0,dp(120),1f).apply{marginStart=dp(6)})
    content.addView(row,params());signalText=card(signal,14f,Color.WHITE,"SIGNAL");packetText=card(packet,14f,Color.WHITE,"LATEST DECODED PACKET")
    txt(if(listening)"Microphone active until Stop Listening." else "Microphone stopped. Start from the home screen.",13f,muted)}
   Page.LOGS->{txt("RECEIVER LOGS",12f,accent,true);txt("Stored locally on this phone",24f,Color.WHITE,true)
    logText=card(loadLogs(),12f,Color.rgb(218,226,238));logText.typeface=Typeface.MONOSPACE
    content.addView(button("CLEAR LOGS",Color.rgb(160,75,75)){getSharedPreferences("acousticrx",MODE_PRIVATE).edit().putString("logs","").apply();logText.text="No logs yet."},params(50))}
   Page.SETTINGS->{txt("SETTINGS",12f,accent,true);txt("Receiver configuration",24f,Color.WHITE,true)
    txt(if(mode==Mode.MORSE)"Calibration measures the received 2 kHz Morse carrier envelope. Use D6 for Morse calibration." else "Calibration captures the 3 kHz reference tone generated by the physical Arduino D4 CALIBRATE button.",14f,muted)
    content.addView(button("CALIBRATION  →",accent){showPage(Page.CALIBRATION)},params(58))
    txt("AUDIO INPUT",16f,Color.WHITE,true,0,12);txt("48,000 Hz · mono · 16-bit PCM\n20 ms analysis window · 5 ms analysis hop\nAvailable AGC, noise suppression and echo cancellation are disabled where Android allows.",13f,muted)
    txt("Calibration values are saved locally.",13f,muted, false,0,12)}
   Page.CALIBRATION->{txt("SETTINGS  /  CALIBRATION",12f,accent,true);txt(if(mode==Mode.MORSE)"Morse envelope calibration" else "Tonal buzzer reference calibration",24f,Color.WHITE,true)
    calibrationText=card(if(mode==Mode.MORSE)morseCalibrationSummary() else calibrationSummary(),14f,green);txt("HOW TO CALIBRATE",16f,Color.WHITE,true,0,12)
    txt(if(mode==Mode.MORSE)"1. Keep the phone microphone at the reception position.\n2. Press START CALIBRATION.\n3. When capture starts, press the Morse CALIBRATE button wired to Arduino D6.\n4. Arduino emits a 2 kHz carrier for 700 ms; the app measures its received envelope level." else "1. Keep the phone microphone at the reception position.\n2. Press START CALIBRATION.\n3. When capture starts, press the physical CALIBRATE button wired to Arduino D4.\n4. Arduino emits a 3 kHz reference tone; the app measures and saves it.",14f,muted)
    content.addView(button("START CALIBRATION",accent){
     calibrating=mode==Mode.TONAL;morseCalibrating=mode==Mode.MORSE
     calibrationText.text="Starting microphone…"
     requestMic()
    },params(58))
    content.addView(button("STOP CALIBRATION",Color.rgb(160,75,75)){stopListening()},params(50))
    txt("The app cannot trigger Arduino. The physical button generates the tone.",12f,muted)}
   Page.SKETCHES->{txt("ARDUINO SKETCHES",12f,accent,true);txt(if(mode==Mode.MORSE)"Morse receiver sketch" else "Tonal receiver sketch",24f,Color.WHITE,true)
    val selectedSketch=if(mode==Mode.MORSE)morseSketch else sketch
    txt(if(mode==Mode.MORSE)"AcousticRX_Uno_DHT22_Morse.ino · 2 kHz OOK pulse-width protocol · D6 calibration · D7 read once" else "AcousticRX_Uno_DHT22.ino · Uno R3 · DHT22 · D4 calibration · D5 read once",13f,muted)
    content.addView(button("COPY SKETCH",accent){(getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("AcousticRX sketch",selectedSketch));appendLog("Arduino sketch copied.");setStatus("Sketch copied. Paste into Arduino IDE.")},params(52))
    val code=card(selectedSketch,11f,Color.rgb(218,226,238));code.typeface=Typeface.MONOSPACE;txt("Bundled offline as an app asset.",12f,muted)}
   Page.WIRING->{txt(if(mode==Mode.MORSE)"MORSE WIRING" else "TONAL WIRING",12f,accent,true);txt("Arduino Uno R3 connection guide",23f,Color.WHITE,true)
    if(mode==Mode.MORSE){mono("MORSE RECEIVER\nDHT22: VCC → 5V; GND → GND; DATA → D2 (4.7kΩ–10kΩ pull-up if bare sensor).\nMORSE CALIBRATE button: D6 → button → GND.\nMORSE READ ONCE button: D7 → button → GND.\nMorse acoustic output: D9 → suitable buzzer/driver input; driver GND → Arduino GND.\nDo not connect an 8Ω speaker directly to D9.")
      txt("MORSE / OOK FRAME",16f,Color.WHITE,true,0,12);mono("Carrier: 2 kHz. Start: 800 ms ON, then 100 ms OFF. Each data bit is MSB-first: 50 ms ON = 0; 150 ms ON = 1; each pulse is followed by 50 ms OFF. Frame: 8-bit payload length + payload bytes + CRC-8 (polynomial 0x07, initial value 0).")
     }else{
    txt("PUSHBUTTONS",16f,Color.WHITE,true,0,10);mono("CALIBRATE: one leg → D4; opposite leg → GND.\nREAD ONCE: one leg → D5; opposite leg → GND.\nBoth use INPUT_PULLUP; no external pull-up resistors. Pressed = LOW.")
    txt("DHT22 SENSOR",16f,Color.WHITE,true,0,10);mono("VCC → 5V\nGND → GND\nDATA → D2\nBare 4-pin DHT22: 4.7 kΩ–10 kΩ pull-up from DATA to 5V. Many 3-pin modules include it.")
    txt("ACOUSTIC OUTPUT",16f,Color.WHITE,true,0,10);mono("D9 → existing buzzer / driver signal input\nArduino GND → driver GND\nDo NOT connect the 8 Ω, 0.25 W speaker directly to D9. Use a suitable amplifier/driver stage with shared ground.")
    txt("TEXT WIRING MAP",16f,Color.WHITE,true,0,10)
    mono("       ARDUINO UNO R3\n  ┌────────────────────────┐\n  │ 5V  ───── DHT22 VCC   │\n  │ GND ───── DHT22 GND   │\n  │ D2  ───── DHT22 DATA  │\n  │ D4  ── CAL button ─ GND│\n  │ D5  ── READ button ─ GND│\n  │ D9  ── buzzer/driver IN│\n  │ D8  ── unused          │\n  │ GND ── driver GND     │\n  └────────────────────────┘\n\nPhone microphone ))) receives signal. Electret mic is not used by this app.")
    txt("TACTILE SWITCH",16f,Color.WHITE,true,0,10);txt("A typical 4-leg tactile switch has two internally connected legs on each side. Place it across the breadboard centre gap and use one leg from each side. Verify with continuity mode if unsure.",13f,muted)
    }}
   Page.DIAGNOSTICS->{txt(if(mode==Mode.MORSE)"MORSE DIAGNOSTICS" else "TONAL DIAGNOSTICS",12f,accent,true);txt(if(mode==Mode.MORSE)"Live carrier-envelope and pulse-width analysis" else "Live frequency and signal analysis",24f,Color.WHITE,true);statusText=card(status,14f,green);diagnosticsText=card(diagnostics,12f,Color.rgb(218,226,238));diagnosticsText.typeface=Typeface.MONOSPACE}
   Page.CONTINUOUS->{txt("CONTINUOUS READING",12f,accent,true);txt("Not implemented yet",24f,Color.WHITE,true)
    txt("Intentionally a placeholder. No automatic polling or continuous Arduino transmission exists yet. The physical READ ONCE button is the only data-transmission trigger.",14f,muted)}
  }
 }
 private fun txt(s:String,size:Float,color:Int,bold:Boolean=false,l:Int=0,t:Int=0){content.addView(TextView(this).apply{text=s;textSize=size;setTextColor(color);if(bold)typeface=Typeface.DEFAULT_BOLD;setPadding(dp(l),dp(t),0,dp(8))},params())}
 private fun card(s:String,size:Float,color:Int,heading:String?=null):TextView{val v=TextView(this).apply{text=if(heading==null)s else heading+"\n"+s;textSize=size;setTextColor(color);setPadding(dp(14),dp(14),dp(14),dp(14));background=round(panel)};content.addView(v,params());return v}
 private fun mono(s:String){val v=card(s,12f,accent);v.typeface=Typeface.MONOSPACE}
 private fun reading(label:String,value:String,unit:String):View=LinearLayout(this).apply{orientation=1;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(14),dp(12),dp(10),dp(12));background=round(panel)
  addView(TextView(this@MainActivity).apply{text=label;textSize=11f;setTextColor(muted);typeface=Typeface.DEFAULT_BOLD})
  addView(TextView(this@MainActivity).apply{text=value;textSize=28f;setTextColor(green);typeface=Typeface.DEFAULT_BOLD;setPadding(0,dp(8),0,0)})
  addView(TextView(this@MainActivity).apply{text=unit;textSize=12f;setTextColor(muted)})}
 private fun button(s:String,c:Int,action:()->Unit)=Button(this).apply{text=s;textSize=14f;typeface=Typeface.DEFAULT_BOLD;setTextColor(if(c==green||c==accent)Color.rgb(7,18,30)else Color.WHITE);background=round(c);setOnClickListener{action()}}
 private fun round(c:Int)=GradientDrawable().apply{setColor(c);cornerRadius=dp(13).toFloat()}
 private fun params(h:Int=-1)=LinearLayout.LayoutParams(-1,if(h<0)-2 else dp(h)).apply{bottomMargin=dp(9)}
 private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
 private fun morseCalibrationSummary()=if(morseCalibratedRms>0)"Saved Morse envelope RMS: $morseCalibratedRms\nThreshold: "+max(35,morseCalibratedRms/4)else"No Morse calibration saved."
 private fun calibrationSummary()=if(calibratedRms>0)"Saved reference RMS: "+calibratedRms+"\n3 kHz strength: "+String.format(Locale.US,"%.3f",calibratedStrength)else"No calibration saved."
 private fun calibrationLiveSummary(rms:Int,strength:Double,hits:Int):String {
  val saved=if(calibratedRms>0)"Previous saved calibration: RMS $calibratedRms · strength "+String.format(Locale.US,"%.3f",calibratedStrength)+"\n" else ""
  return saved+"MICROPHONE LIVE\nInput RMS: $rms\n3 kHz strength: "+String.format(Locale.US,"%.3f",strength)+"\nValid tone windows: $hits / 12\n"+if(hits>0)"3 kHz reference detected…" else "Waiting for the Arduino 3 kHz tone…"
 }
 private fun setStatus(s:String){status=s;if(::statusText.isInitialized)statusText.text=s}
 private fun loadLogs()=getSharedPreferences("acousticrx",MODE_PRIVATE).getString("logs","")?.takeIf{it.isNotBlank()}?:"No logs yet."
 private fun appendLog(s:String){val stamp=java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.US).format(java.util.Date());val p=getSharedPreferences("acousticrx",MODE_PRIVATE);val old=p.getString("logs","")?:""
  p.edit().putString("logs",(old.lines().filter{it.isNotBlank()}+"["+stamp+"] "+s).takeLast(500).joinToString("\n")).apply()
  if(::logText.isInitialized&&page==Page.LOGS)logText.text=loadLogs()}
 private fun requestMic(){if(Build.VERSION.SDK_INT>=23&&checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),1001)else startListening()}
 override fun onRequestPermissionsResult(c:Int,p:Array<out String>,r:IntArray){super.onRequestPermissionsResult(c,p,r);if(c==1001){if(r.isNotEmpty()&&r[0]==PackageManager.PERMISSION_GRANTED)startListening()else{calibrating=false;morseCalibrating=false;setStatus("Microphone permission denied.")}}}
 private fun startListening(){
  if(listening)return
  try{
   val min=AudioRecord.getMinBufferSize(sampleRate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
   if(min<=0){calibrating=false;morseCalibrating=false;setStatus("48 kHz capture unavailable.");return}
   val size=max(min*2,windowSize*4);val src=if(Build.VERSION.SDK_INT>=24)MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.MIC
   var a=createRecorder(src,size);if(a==null||a.state!=AudioRecord.STATE_INITIALIZED){try{a?.release()}catch(_:Exception){};a=createRecorder(MediaRecorder.AudioSource.MIC,size)}
   val audio=a;if(audio==null||audio.state!=AudioRecord.STATE_INITIALIZED){try{audio?.release()}catch(_:Exception){};calibrating=false;morseCalibrating=false;setStatus("Could not initialize microphone.");return}
   recorder=audio;disableAudio(audio);decoder.reset();morseDecoder.reset();audio.startRecording();listening=true;window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
   setStatus(when { morseCalibrating -> "Morse calibration listening. Press D6 on Arduino."; calibrating -> "Tonal calibration listening. Press D4 on Arduino."; mode==Mode.MORSE -> "Morse listening. Press D7 to transmit."; else -> "Tonal listening. Press D5 to transmit." })
   appendLog(if(calibrating||morseCalibrating)"Calibration capture started."else"Microphone listening started.")
   Thread({captureLoop(audio)},"AcousticRX-Audio").apply{isDaemon=true;start()}
   if(page==Page.HOME){if(::listenButton.isInitialized)listenButton.isEnabled=false;if(::stopButton.isInitialized)stopButton.isEnabled=true}
  }catch(e:Exception){listening=false;calibrating=false;morseCalibrating=false;setStatus("Audio error: "+(e.message?:"unknown"));appendLog("Audio start failed: "+e.javaClass.simpleName)}
 }
 private fun createRecorder(src:Int,size:Int):AudioRecord?=try{AudioRecord(src,sampleRate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,size)}catch(_:Exception){null}
 private fun disableAudio(a:AudioRecord){try{if(AutomaticGainControl.isAvailable())AutomaticGainControl.create(a.audioSessionId)?.enabled=false}catch(_:Exception){}
  try{if(NoiseSuppressor.isAvailable())NoiseSuppressor.create(a.audioSessionId)?.enabled=false}catch(_:Exception){}
  try{if(AcousticEchoCanceler.isAvailable())AcousticEchoCanceler.create(a.audioSessionId)?.enabled=false}catch(_:Exception){}}
 private fun captureLoop(audio:AudioRecord){
  val input=ShortArray(hopSize);val ring=ShortArray(windowSize);var pos=0;var seen=0L;var frames=0;var hits=0;var sum=0L;var strengthSum=0.0
  try{while(listening){val n=audio.read(input,0,input.size,AudioRecord.READ_BLOCKING);if(n<0)throw IllegalStateException("AudioRecord read error "+n)
   for(i in 0 until n){ring[pos]=input[i];pos=(pos+1)%windowSize;seen++
    if(seen>=windowSize&&seen%hopSize==0L){val samples=ShortArray(windowSize);for(j in 0 until windowSize)samples[j]=ring[(pos+j)%windowSize];val r=classify(samples)
     if(morseCalibrating){
      if(r.level>=12&&r.strength2k>=0.16){hits++;sum+=r.level}
      if(frames%4==0){val live="MORSE MICROPHONE LIVE\nInput RMS: "+r.level+"\nValid envelope windows: $hits / 12\n"+if(hits>0)"Carrier detected…" else "Waiting for Morse calibration pulse…";handler.post{if(page==Page.CALIBRATION&&::calibrationText.isInitialized)calibrationText.text=live}}
      if(hits>=12){val measured=(sum/hits).toInt();morseCalibratedRms=measured;getSharedPreferences("acousticrx",MODE_PRIVATE).edit().putInt("morse_calibrated_rms",measured).apply();morseCalibrating=false;listening=false;handler.post{if(page==Page.CALIBRATION&&::calibrationText.isInitialized)calibrationText.text="MORSE CALIBRATION SAVED\n"+morseCalibrationSummary();setStatus("Morse calibration saved. RMS: "+measured);appendLog("Morse envelope calibration saved; RMS="+measured);try{audio.stop()}catch(_:Exception){}};break}
     }else if(calibrating){
      val validTone=r.tone==Tone.START&&r.strength3k>=0.16&&r.level>=12
      if(validTone){hits++;sum+=r.level;strengthSum+=r.strength3k}
      if(frames%4==0){
       val live=calibrationLiveSummary(r.level,r.strength3k,hits)
       handler.post{if(page==Page.CALIBRATION&&::calibrationText.isInitialized)calibrationText.text=live}
      }
      if(hits>=12){val measured=(sum/hits).toInt();val strength=strengthSum/hits;calibratedRms=measured;calibratedStrength=strength
       getSharedPreferences("acousticrx",MODE_PRIVATE).edit().putInt("calibrated_buzzer_rms_3k",measured).putFloat("calibrated_strength_3k",strength.toFloat()).putBoolean("buzzer_calibrated",true).apply()
       calibrating=false;listening=false;handler.post{if(page==Page.CALIBRATION&&::calibrationText.isInitialized)calibrationText.text="CALIBRATION SAVED\n"+calibrationSummary()+"\n\nMeasured during the Arduino 3 kHz reference tone.";setStatus("Calibration saved. Reference RMS: "+measured);appendLog("Calibration saved; RMS="+measured);try{audio.stop()}catch(_:Exception){}};break}
     }else if(mode==Mode.MORSE){
      val timeMs=(seen-windowSize/2)*1000.0/sampleRate
      val event=morseDecoder.accept(timeMs,r.level,morseCalibratedRms)
      if(frames%4==0){val d=morseDecoder.diagnostic(r.level,morseCalibratedRms);handler.post{signal="Envelope RMS "+r.level;if(page==Page.LIVE&&::signalText.isInitialized)signalText.text="SIGNAL\n"+signal;if(page==Page.DIAGNOSTICS&&::diagnosticsText.isInitialized)diagnosticsText.text=d}}
      if(event!=null)handler.post{packet=event.raw;if(event.crcValid&&event.temperature!=null&&event.humidity!=null){temperature=String.format(Locale.US,"%.1f",event.temperature);humidity=String.format(Locale.US,"%.1f",event.humidity);setStatus("Morse packet decoded; CRC valid.")}else{setStatus("Morse packet rejected: CRC or payload invalid.")};appendLog("Morse packet: "+event.raw+"; CRC="+event.crcValid);if(page==Page.LIVE)showPage(Page.LIVE)}
     }else{val event=decoder.accept((seen-windowSize/2)*1000.0/sampleRate,r.tone,r.level)
      if(frames%4==0){val d=decoder.diagnosticSnapshot(r);val s="Input RMS "+r.level+" · "+r.tone.label+" · 2 kHz strength "+String.format(Locale.US,"%.2f",r.strength2k)
       handler.post{signal=s;diagnostics=d;if(page==Page.LIVE&&::signalText.isInitialized)signalText.text="SIGNAL\n"+s;if(page==Page.DIAGNOSTICS&&::diagnosticsText.isInitialized)diagnosticsText.text=d}}
      if(event!=null)handler.post{packet=event.raw
       if(event.temperature!=null&&event.humidity!=null){temperature=String.format(Locale.US,"%.1f",event.temperature);humidity=String.format(Locale.US,"%.1f",event.humidity);setStatus("Received "+temperature+" °C, "+humidity+"% RH.");appendLog("Received T="+temperature+" °C, RH="+humidity+"%.")}
       else{setStatus("Packet received but payload could not be parsed.");appendLog("Unparsed packet: "+event.raw)}
       if(page==Page.LIVE)showPage(Page.LIVE)}
     };frames++
    }
   }
  }}catch(e:Exception){if(listening)handler.post{setStatus("Microphone error: "+(e.message?:"capture failed"));appendLog("Capture error: "+e.javaClass.simpleName)}}
  finally{try{audio.stop()}catch(_:Exception){};try{audio.release()}catch(_:Exception){};if(recorder===audio)recorder=null;listening=false
   handler.post{window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);if(!status.contains("calibration saved",ignoreCase=true))setStatus(if(calibrating||morseCalibrating)"Calibration capture stopped."else"Microphone stopped.");if(page==Page.HOME){if(::listenButton.isInitialized)listenButton.isEnabled=true;if(::stopButton.isInitialized)stopButton.isEnabled=false}}}
 }
 private fun stopListening(){calibrating=false;morseCalibrating=false;if(!listening){setStatus("Microphone is stopped.");return};listening=false;setStatus("Stopping microphone…");try{recorder?.stop()}catch(_:Exception){};window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);appendLog("Microphone listening stopped.")}
 override fun onBackPressed(){if(page!=Page.HOME)showPage(Page.HOME)else super.onBackPressed()}
 override fun onDestroy(){stopListening();super.onDestroy()}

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
        val minimumRms = if (calibrating || morseCalibrating) 12.0 else max(35.0, calibratedRms * 0.15)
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


    private class MorseDecoder {
        data class Packet(val raw:String,val temperature:Double?,val humidity:Double?,val crcValid:Boolean)
        private var collecting=false
        private var toneOn=false
        private var pulseStart=0.0
        private var bits=StringBuilder()
        private var expectedBits=-1
        private var lastLevel=0
        private var lastPulseMs=0.0
        private var lastDiagnostic="Waiting for the 800 ms Morse start pulse."
        fun reset(){collecting=false;toneOn=false;pulseStart=0.0;bits.setLength(0);expectedBits=-1;lastLevel=0;lastPulseMs=0.0;lastDiagnostic="Waiting for the 800 ms Morse start pulse."}
        fun accept(timeMs:Double,level:Int,calibrationRms:Int):Packet? {
            val threshold=if(calibrationRms>0)max(35,calibrationRms/4) else 90
            val active=level>=threshold
            var packet:Packet?=null
            if(active&&!toneOn){toneOn=true;pulseStart=timeMs}
            else if(!active&&toneOn){
                toneOn=false
                val width=timeMs-pulseStart
                lastPulseMs=width
                if(width>=550.0){
                    collecting=true;bits.setLength(0);expectedBits=-1
                    lastDiagnostic="Start pulse detected: "+String.format(Locale.US,"%.0f",width)+" ms"
                }else if(collecting){
                    when {
                        width in 25.0..85.0 -> bits.append('0')
                        width in 105.0..200.0 -> bits.append('1')
                        else -> {lastDiagnostic="Rejected pulse width: "+String.format(Locale.US,"%.0f",width)+" ms";reset();return null}
                    }
                    if(bits.length==8){val length=bits.substring(0,8).toInt(2);if(length !in 1..64){lastDiagnostic="Invalid payload length: $length";reset();return null};expectedBits=(length+2)*8}
                    if(expectedBits>0&&bits.length>=expectedBits){
                        val bytes=ArrayList<Int>();var i=0
                        while(i<expectedBits){bytes.add(bits.substring(i,i+8).toInt(2));i+=8}
                        val length=bytes[0];val payload=bytes.subList(1,1+length).map{it.toChar()}.joinToString("")
                        val expected=bytes.last();val actual=crc8(bytes.subList(0,bytes.size-1))
                        val match=Regex("""T:([-+]?\d+(?:\.\d+)?),H:([-+]?\d+(?:\.\d+)?)""").matchEntire(payload)
                        packet=Packet(payload,match?.groupValues?.get(1)?.toDoubleOrNull(),match?.groupValues?.get(2)?.toDoubleOrNull(),expected==actual)
                        lastDiagnostic="Packet complete · "+bits.length+" bits · CRC "+if(expected==actual)"OK" else "FAIL"
                        collecting=false
                    }
                }
            }
            lastLevel=level
            return packet
        }
        private fun crc8(data:List<Int>):Int {var crc=0;for(value in data){crc=crc xor value;repeat(8){crc=if((crc and 0x80)!=0)((crc shl 1) xor 0x07) and 0xff else (crc shl 1) and 0xff}};return crc}
        fun diagnostic(level:Int,calibrationRms:Int):String {
            val threshold=if(calibrationRms>0)max(35,calibrationRms/4) else 90
            return "MORSE / OOK ENVELOPE DIAGNOSTICS\nInput RMS: $level\nCalibrated RMS: $calibrationRms\nEnvelope threshold: $threshold\nSignal: "+(if(toneOn)"ON" else "OFF")+"\nDecoder: "+(if(collecting)"RECEIVING" else "WAITING FOR START")+"\nPulse width: "+String.format(Locale.US,"%.1f",lastPulseMs)+" ms\nAccepted bits: "+bits.length+"\nBits: "+(if(bits.isEmpty())"none" else bits.toString())+"\n"+lastDiagnostic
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
