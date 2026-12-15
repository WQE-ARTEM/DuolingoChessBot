package com.example.chessbot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * Запасной источник картинки экрана — запись экрана (MediaProjection).
 * Основной способ (Android 11+) — снимок через «Спец. возможности», см. BotService.
 */
class CaptureService : Service() {

    companion object {
        @Volatile
        var instance: CaptureService? = null
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private val lock = Any()
    private var lastFrame: Bitmap? = null
    private var held: Image? = null   // последний пришедший кадр, ещё не переведённый в Bitmap

    @Volatile
    private var paused = false
    private var capW = 0
    private var capH = 0

    override fun onBind(intent: Intent?): IBinder? = null

    /** [ширина, высота, dpi] экрана сейчас. */
    private fun realSize(): IntArray {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        return intArrayOf(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
    }

    private fun makeReader(width: Int, height: Int, looper: Looper): ImageReader {
        val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({ rd ->
            val img = try {
                rd.acquireLatestImage()
            } catch (e: Exception) {
                null
            } ?: return@setOnImageAvailableListener
            // Копировать 16 МБ на каждый кадр (а их 60–144 в секунду) — это и есть нагрев.
            // Поэтому просто запоминаем последний кадр, а в Bitmap переводим, когда бот его попросит.
            synchronized(lock) {
                held?.close()
                held = img
            }
        }, Handler(looper))
        return r
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()

        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        stopCapture()
        val old = projection
        projection = null
        old?.stop()

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data)
        if (mp == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (projection === mp) {
                    stopCapture()
                    projection = null
                    instance = null
                    stopSelf()
                }
            }
        }, Handler(Looper.getMainLooper()))

        val size = realSize()
        val width = size[0]
        val height = size[1]
        capW = width
        capH = height

        val ht = HandlerThread("capture").also { it.start() }
        thread = ht

        val r = makeReader(width, height, ht.looper)
        reader = r

        display = mp.createVirtualDisplay(
            "chessbot", width, height, size[2],
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            r.surface, null, null
        )
        instance = this
        return START_NOT_STICKY
    }

    class Frame(val px: IntArray, val w: Int, val h: Int)

    /** Переводит последний пришедший кадр в Bitmap. Вызывать под lock. */
    private fun refreshLocked() {
        val img = held ?: return
        held = null
        try {
            val plane = img.planes[0]
            val padW = plane.rowStride / plane.pixelStride
            val w = img.width
            val h = img.height
            val full = Bitmap.createBitmap(padW, h, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(plane.buffer)
            val bmp = if (padW != w) {
                val cropped = Bitmap.createBitmap(full, 0, 0, w, h)
                full.recycle()
                cropped
            } else full
            lastFrame?.recycle()
            lastFrame = bmp
        } catch (e: Exception) {
            // битый кадр пропускаем
        } finally {
            img.close()
        }
    }

    /**
     * Пауза записи: пока бот берёт картинку через «Спец. возможности», зеркалировать экран
     * в фоне не нужно — это лишняя нагрузка на видеочип. Если запасной способ понадобится,
     * BotService снимет паузу.
     */
    fun setPaused(p: Boolean) {
        if (paused == p) return
        val d = display ?: return
        val r = reader ?: return
        try {
            d.surface = if (p) null else r.surface
            paused = p
            synchronized(lock) {
                held?.close()
                held = null
                lastFrame?.recycle()
                lastFrame = null
            }
        } catch (e: Exception) {
            // не вышло — остаёмся как есть
        }
    }

    /**
     * Экран повернули или он сменил размер — подгоняем размер захвата,
     * иначе картинка масштабируется и доска «уезжает» от координат на экране.
     */
    fun checkSize() {
        val m = realSize()
        if (m[0] == capW && m[1] == capH) return
        val d = display ?: return
        val ht = thread ?: return
        try {
            val nr = makeReader(m[0], m[1], ht.looper)
            d.resize(m[0], m[1], m[2])
            if (!paused) d.surface = nr.surface
            val oldReader = reader
            reader = nr
            oldReader?.close()
            capW = m[0]
            capH = m[1]
            synchronized(lock) {
                held?.close()
                held = null
                lastFrame?.recycle()
                lastFrame = null
            }
        } catch (e: Exception) {
            // не вышло — оставляем как есть
        }
    }

    /** Весь последний кадр экрана целиком (для автопоиска доски). */
    fun frame(): Frame? = synchronized(lock) {
        refreshLocked()
        val f = lastFrame ?: return null
        val arr = IntArray(f.width * f.height)
        f.getPixels(arr, 0, f.width, 0, 0, f.width, f.height)
        Frame(arr, f.width, f.height)
    }

    fun grab(x: Int, y: Int, w: Int, h: Int): IntArray? = synchronized(lock) {
        refreshLocked()
        val f = lastFrame ?: return null
        if (x < 0 || y < 0 || x + w > f.width || y + h > f.height) return null
        val arr = IntArray(w * h)
        f.getPixels(arr, 0, w, x, y, w, h)
        arr
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("cap", "Захват экрана", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, "cap")
            .setContentTitle("ChessBot")
            .setContentText("Захват экрана активен")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    private fun stopCapture() {
        synchronized(lock) {
            held?.close()
            held = null
        }
        display?.release()
        display = null
        reader?.close()
        reader = null
        thread?.quitSafely()
        thread = null
    }

    override fun onDestroy() {
        stopCapture()
        val p = projection
        projection = null
        p?.stop()
        instance = null
        synchronized(lock) {
            held?.close()
            held = null
            lastFrame?.recycle()
            lastFrame = null
        }
        super.onDestroy()
    }
}
