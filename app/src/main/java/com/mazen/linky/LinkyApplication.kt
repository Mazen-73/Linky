package com.mazen.linky

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import com.mazen.linky.service.DownloadService
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class LinkyApplication : Application() {

    companion object {
        private const val TAG = "LinkyApplication"
        private const val PREFS_THEME = "LinkyPrefs"
        private const val PREFS_ENGINE = "linky_engine"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_LAST_UPDATE = "last_update"
        private const val UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L
    }

    @Volatile
    var isEngineReady: Boolean = false
        private set

    @Volatile
    var isFfmpegReady: Boolean = false
        private set

    @Volatile
    var isUpdating: Boolean = false
        private set

    private val _engineReadyFlow = MutableStateFlow(false)
    val engineReadyFlow: StateFlow<Boolean> = _engineReadyFlow.asStateFlow()

    override fun onCreate() {
        super.onCreate()

        applySavedTheme()
        UpdateScheduler.schedule(this)
        Thread { com.mazen.linky.util.warmTypefaces(this) }.start()

        Thread { com.bumptech.glide.Glide.get(applicationContext) }.start()
        Thread {
            try {
                Log.d(TAG, "بدء تحضير الـ YoutubeDL...")
                YoutubeDL.getInstance().init(this)
                Log.d(TAG, "تم تحضير YoutubeDL بنجاح!")

                try {
                    Log.d(TAG, "بدء تحضير الـ FFmpeg...")
                    FFmpeg.getInstance().init(this)
                    isFfmpegReady = true
                    Log.d(TAG, "تم تحضير FFmpeg بنجاح!")
                } catch (e: Exception) {
                    isFfmpegReady = false
                    Log.e(TAG, "فشل تحضير FFmpeg، لن يؤثر ذلك على جلب البيانات الأساسية.", e)
                }

                isEngineReady = true
                _engineReadyFlow.value = true

                updateEngineIfNeeded()
            } catch (e: YoutubeDLException) {
                isEngineReady = false
                _engineReadyFlow.value = false
                Log.e(TAG, "فشل تحضير الـ yt-dlp engine بالكامل", e)
                val errorMsg = getString(R.string.engine_init_failed, e.message ?: "")
                showErrorToast(errorMsg)
            } catch (e: Exception) {
                isEngineReady = false
                _engineReadyFlow.value = false
                Log.e(TAG, "فشل تحضير الـ download engine العام", e)
                val errorMsg = getString(R.string.engine_general_error, e.message ?: "")
                showErrorToast(errorMsg)
            }
        }.start()
    }

    private fun applySavedTheme() {
        val mode = getSharedPreferences(PREFS_THEME, MODE_PRIVATE)
            .getInt(KEY_THEME_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    private fun updateEngineIfNeeded() {
        if (DownloadService.isRunning) return
        val prefs = getSharedPreferences(PREFS_ENGINE, MODE_PRIVATE)
        val lastUpdate = prefs.getLong(KEY_LAST_UPDATE, 0L)
        if (System.currentTimeMillis() - lastUpdate > UPDATE_INTERVAL_MS) {
            isUpdating = true
            try {
                Log.d(TAG, "بدء تحديث الـ yt-dlp إلى أحدث إصدار مستقر...")
                YoutubeDL.getInstance().updateYoutubeDL(this, YoutubeDL.UpdateChannel._STABLE)
                prefs.edit().putLong(KEY_LAST_UPDATE, System.currentTimeMillis()).apply()
                Log.d(TAG, "تم تحديث الـ yt-dlp بنجاح!")
            } catch (e: Exception) {
                Log.e(TAG, "فشل تحديث الـ yt-dlp (قد يكون بسبب عدم وجود إنترنت)، سيتم استخدام النسخة المدمجة.", e)
            } finally {
                isUpdating = false
            }
        }
    }

    private fun showErrorToast(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }
}
