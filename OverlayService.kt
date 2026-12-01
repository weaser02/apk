package com.example.textureoverlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.roundToInt

/** Служба: захват экрана, распознавание и оверлей с рамками. */
class OverlayService : Service() {
    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var overlay: OverlayView? = null
    private var segmenter: Segmenter? = null
    private var worker: Thread? = null
    private val latest = AtomicReference<Bitmap?>(null)

    private lateinit var windowManager: WindowManager
    private lateinit var captureThread: HandlerThread
    private lateinit var handler: Handler

    @Volatile
    private var running = false

    @Volatile
    private var lastW = 0

    @Volatile
    private var lastH = 0

    private var dpi = 400

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        captureThread = HandlerThread("capture").also { it.start() }
        handler = Handler(captureThread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Shared.ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running || intent == null) return START_NOT_STICKY

        startInForeground()
        val code = intent.getIntExtra(Shared.EXTRA_CODE, 0)
        val data = readProjectionData(intent)
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            begin(code, data)
        } catch (t: Throwable) {
            Log.e(TAG, "start failed", t)
            toast("Не удалось запустить: ${t.message}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun readProjectionData(intent: Intent): Intent? {
        return if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Shared.EXTRA_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(Shared.EXTRA_DATA)
        }
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Оверлей", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 0,
            Intent(this, OverlayService::class.java).setAction(Shared.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Texture Overlay работает")
            .setContentText("Нажмите, чтобы остановить")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(stop)
            .build()
        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    private fun begin(code: Int, data: Intent) {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val proj = mpm.getMediaProjection(code, data)
        projection = proj
        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                handler.post { stopSelf() }
            }
        }
        projectionCallback = cb
        proj.registerCallback(cb, handler)

        // Оверлей помечен как защищённый: тогда он не попадает в захват экрана,
        // и нейросеть не видит собственные рамки.
        val view = OverlayView(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        )
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        windowManager.addView(view, lp)
        overlay = view

        dpi = resources.displayMetrics.densityDpi
        val bounds = windowManager.maximumWindowMetrics.bounds
        lastW = bounds.width()
        lastH = bounds.height()
        val size = captureSize(lastW, lastH)
        val reader = ImageReader.newInstance(size.first, size.second, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener(listener, handler)
        imageReader = reader
        virtualDisplay = proj.createVirtualDisplay(
            "texture-overlay", size.first, size.second, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler
        )

        running = true
        val aspect = lastW.toFloat() / lastH
        worker = Thread { workerLoop(aspect) }.also { it.start() }
    }

    /** Захватываем в уменьшенном размере: длинная сторона 640 пикселей. */
    private fun captureSize(sw: Int, sh: Int): Pair<Int, Int> {
        val scale = 640f / max(sw, sh)
        return Pair(max(32, (sw * scale).roundToInt()), max(32, (sh * scale).roundToInt()))
    }

    private val listener = ImageReader.OnImageAvailableListener { reader ->
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            null
        }
        if (image == null) return@OnImageAvailableListener
        try {
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowPadding = plane.rowStride - pixelStride * image.width
            val full = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride, image.height, Bitmap.Config.ARGB_8888
            )
            full.copyPixelsFromBuffer(plane.buffer)
            val bmp = if (rowPadding == 0) {
                full
            } else {
                Bitmap.createBitmap(full, 0, 0, image.width, image.height).also { full.recycle() }
            }
            latest.getAndSet(bmp)?.recycle()
        } finally {
            image.close()
        }
    }

    /** Экран повернулся (например, игра в горизонтальном режиме): перестраиваем захват. */
    private fun reconfigure() {
        val vd = virtualDisplay ?: return
        val bounds = windowManager.maximumWindowMetrics.bounds
        lastW = bounds.width()
        lastH = bounds.height()
        val size = captureSize(lastW, lastH)
        val newReader = ImageReader.newInstance(size.first, size.second, PixelFormat.RGBA_8888, 2)
        newReader.setOnImageAvailableListener(listener, handler)
        vd.resize(size.first, size.second, dpi)
        vd.surface = newReader.surface
        imageReader?.close()
        imageReader = newReader
        latest.getAndSet(null)?.recycle()
        segmenter?.setAspect(lastW.toFloat() / lastH)
    }

    private fun workerLoop(initialAspect: Float) {
        try {
            val seg = Segmenter(File(filesDir, "model.onnx"))
            seg.setAspect(initialAspect)
            segmenter = seg
            var lastCheck = SystemClock.elapsedRealtime()
            while (running) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastCheck > 500) {
                    lastCheck = now
                    val b = windowManager.maximumWindowMetrics.bounds
                    if (b.width() != lastW || b.height() != lastH) {
                        handler.post { reconfigure() }
                    }
                }
                val bmp = latest.getAndSet(null)
                if (bmp == null) {
                    Thread.sleep(2)
                    continue
                }
                val t0 = SystemClock.elapsedRealtime()
                val map = seg.predict(bmp)
                bmp.recycle()
                val dets = seg.findDets(map, Shared.MIN_FRAC[Shared.detail])
                val ms = SystemClock.elapsedRealtime() - t0
                overlay?.update(dets, map.w, map.h, "распознавание: $ms мс")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "worker failed", t)
            toast("Ошибка нейросети: ${t.message}")
            handler.post { stopSelf() }
        }
    }

    private fun toast(text: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        running = false
        try {
            worker?.join(2000)
        } catch (_: Throwable) {
        }
        segmenter?.close()
        overlay?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Throwable) {
            }
        }
        virtualDisplay?.release()
        imageReader?.close()
        projectionCallback?.let { projection?.unregisterCallback(it) }
        projection?.stop()
        captureThread.quitSafely()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TextureOverlay"
        private const val CHANNEL_ID = "overlay"
        private const val NOTIFICATION_ID = 1
    }
}
