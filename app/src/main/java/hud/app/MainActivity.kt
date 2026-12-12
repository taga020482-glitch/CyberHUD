package hud.app

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.TrafficStats
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.max

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                @Suppress("DEPRECATION")
                val maxMode = windowManager.defaultDisplay?.supportedModes?.maxByOrNull { it.refreshRate }
                if (maxMode != null) {
                    window.attributes = window.attributes.apply { preferredDisplayModeId = maxMode.modeId }
                }
            } catch (e: Exception) {}
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
            setBackgroundColor(0xFF060B14.toInt())
        }

        val title = TextView(this).apply {
            text = "J.A.R.V.I.S. // CYBER HUD"
            textSize = 20f
            setTextColor(0xFF00F0FF.toInt())
            setPadding(0, 0, 0, 32)
        }

        val btnStart = Button(this).apply {
            text = "Активировать HUD на экран"
            textSize = 15f
            setOnClickListener { checkAndStart() }
        }

        val btnStop = Button(this).apply {
            text = "Отключить HUD"
            textSize = 14f
            setOnClickListener { stopService(Intent(this@MainActivity, HudService::class.java)) }
        }

        val btnColor = Button(this).apply {
            text = "Сменить стиль (Cyan / Gold / Crimson)"
            textSize = 13f
            setOnClickListener { HudService.instance?.nextTheme() }
        }

        layout.addView(title)
        layout.addView(btnStart)
        layout.addView(btnStop)
        layout.addView(btnColor)
        setContentView(layout)
    }

    private fun checkAndStart() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Разреши показ поверх других окон!", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 102)
            return
        }
        val i = Intent(this, HudService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
        moveTaskToBack(true)
    }
}
class HudService : Service(), SensorEventListener {
    private lateinit var wm: WindowManager
    private lateinit var web: WebView
    private lateinit var touchSensor: View
    private lateinit var sensorManager: SensorManager
    private val handler = Handler(Looper.getMainLooper())

    private var tiltX = 0f
    private var tiltY = 0f
    private var lastRxBytes = 0L
    private var lastTxBytes = 0L
    private var lastTimeMs = 0L
    private var audioLevel = 0f
    private var isRecording = false

    companion object {
        var instance: HudService? = null
    }

    fun nextTheme() {
        if (::web.isInitialized) web.evaluateJavascript("window.nextTheme && window.nextTheme()", null)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP_HUD") {
            stopSelf()
            return START_NOT_STICKY
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type == Sensor.TYPE_ACCELEROMETER) {
            tiltX = event.values[0]
            tiltY = event.values[1]
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun startAudioMonitor() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        isRecording = true
        Thread {
            try {
                val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 1024))
                val buf = ShortArray(512)
                recorder.startRecording()
                while (isRecording) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        var peak = 0
                        for (i in 0 until read) {
                            val v = abs(buf[i].toInt())
                            if (v > peak) peak = v
                        }
                        audioLevel = (peak / 12000f).coerceIn(0f, 1f)
                    }
                    Thread.sleep(30)
                }
                recorder.stop()
                recorder.release()
            } catch (e: Exception) {}
        }.start()
    }

    private val telemetryTask = object : Runnable {
        override fun run() {
            if (!::web.isInitialized) return
            try {
                val batIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) ?: 100
                val temp = (batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300) / 10.0
                val volt = (batIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 4000) ?: 4000) / 1000.0

                val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val memInfo = ActivityManager.MemoryInfo()
                am.getMemoryInfo(memInfo)
                val usedRamPct = (((memInfo.totalMem - memInfo.availMem).toDouble() / memInfo.totalMem.toDouble()) * 100).toInt()
                val freeGb = String.format(java.util.Locale.US, "%.1f", memInfo.availMem / (1024.0 * 1024.0 * 1024.0))

                val now = System.currentTimeMillis()
                val rx = TrafficStats.getTotalRxBytes()
                val tx = TrafficStats.getTotalTxBytes()
                var netDown = 0.0
                var netUp = 0.0
                if (lastTimeMs > 0 && now > lastTimeMs && rx >= 0) {
                    val dtSec = (now - lastTimeMs) / 1000.0
                    netDown = ((rx - lastRxBytes) / 1024.0) / dtSec
                    netUp = ((tx - lastTxBytes) / 1024.0) / dtSec
                }
                lastRxBytes = rx
                lastTxBytes = tx
                lastTimeMs = now

                val js = String.format(
                    java.util.Locale.US,
                    "window.updateTelemetry && window.updateTelemetry({bat:%d,temp:%.1f,volt:%.2f,ram:%d,freeGb:'%s',down:%.1f,up:%.1f,tx:%.2f,ty:%.2f,aud:%.2f})",
                    level, temp, volt, usedRamPct, freeGb, netDown, netUp, tiltX, tiltY, audioLevel
                )
                web.evaluateJavascript(js, null)
            } catch (e: Exception) {}
            handler.postDelayed(this, 80)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        val chId = "hud_ch"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(chId, "Cyber HUD", NotificationManager.IMPORTANCE_LOW)
            )
        }

        val stopIntent = Intent(this, HudService::class.java).apply { action = "STOP_HUD" }
        val stopPending = PendingIntent.getService(this, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE)

        startForeground(
            4,
            NotificationCompat.Builder(this, chId)
                .setContentTitle("Cyber HUD активен")
                .setContentText("Нажми, чтобы выключить")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "ВЫКЛ", stopPending)
                .build()
        )

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }

        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val flag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val webParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            flag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    @Suppress("DEPRECATION")
                    val maxMode = wm.defaultDisplay?.supportedModes?.maxByOrNull { it.refreshRate }
                    if (maxMode != null) preferredDisplayModeId = maxMode.modeId
                } catch (e: Exception) {}
            }
        }

        web = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            settings.javaScriptEnabled = true
            webViewClient = WebViewClient()
            loadUrl("file:///android_asset/index.html")
        }

        val sensorParams = WindowManager.LayoutParams(
            1, 1, flag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

        touchSensor = View(this).apply {
            setOnTouchListener { _, e ->
                if (e.action == MotionEvent.ACTION_OUTSIDE) {
                    web.evaluateJavascript("window.onTap && window.onTap(${e.rawX}, ${e.rawY})", null)
                }
                false
            }
        }

        wm.addView(web, webParams)
        wm.addView(touchSensor, sensorParams)
        startAudioMonitor()
        handler.post(telemetryTask)
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        isRecording = false
        handler.removeCallbacks(telemetryTask)
        if (::sensorManager.isInitialized) sensorManager.unregisterListener(this)
        if (::web.isInitialized) { wm.removeView(web); web.destroy() }
        if (::touchSensor.isInitialized) wm.removeView(touchSensor)
    }
}
