package com.mazen.linky

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.loadingindicator.LoadingIndicator
import com.mazen.linky.util.applyExpressiveType
import com.mazen.linky.util.showExpressiveDialog
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

class CheckUpdateActivity : AppCompatActivity() {
    companion object {
        @Volatile var isDownloading = false
        @Volatile var currentProgress = 0
        @Volatile var progressDetails = ""
    }

    private lateinit var currentVersion: String
    private val versionUrl = "https://raw.githubusercontent.com/Mazen-73/Linky/refs/heads/main/version.txt"
    private val apkDownloadUrl = "https://github.com/Mazen-73/Linky/releases/latest/download/Linky.apk"

    private lateinit var tvStatus: TextView
    private lateinit var loadingIndicator: LoadingIndicator
    private lateinit var btnUpdateAction: MaterialButton
    private lateinit var btnBack: MaterialButton
    private lateinit var tvProgressDetails: TextView
    private lateinit var cardProgress: MaterialCardView
    private lateinit var tvProgressPercent: TextView
    private lateinit var progressBar: WavyProgress
    private lateinit var layoutInfoCards: LinearLayout
    private lateinit var tvLatestVersion: TextView
    private lateinit var tvApkSize: TextView

    // Optional "hero" views from the newer layout. They are looked up by name, so this file
    // compiles and runs with or without them in activity_update.xml.
    private var cardHero: View? = null
    private var cardStatus: View? = null
    private var layoutFullScreenLoading: View? = null

    private var downloadCall: Call? = null
    private var versionCheckCall: Call? = null
    private var sizeCall: Call? = null
    private var isUpdateAvailable = false
    private var lastTextUpdateTime = 0L
    private var expectedApkSizeBytes: Long = -1L
    private var pendingInstall = false

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Shared-axis window transitions (must be set before super.onCreate)
        window.requestFeature(android.view.Window.FEATURE_ACTIVITY_TRANSITIONS)
        window.enterTransition = com.google.android.material.transition.platform.MaterialSharedAxis(
            com.google.android.material.transition.platform.MaterialSharedAxis.X,
            true
        )
        window.returnTransition = com.google.android.material.transition.platform.MaterialSharedAxis(
            com.google.android.material.transition.platform.MaterialSharedAxis.X,
            false
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_update)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isDownloading) {
                    showExitConfirmationDialog()
                } else {
                    finishAfterTransition()
                }
            }
        })

        window.statusBarColor = getColor(R.color.background)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        val isDarkMode = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        controller.isAppearanceLightStatusBars = !isDarkMode

        currentVersion = readInstalledVersionName()

        tvStatus = findViewById(R.id.tvStatus)
        loadingIndicator = findViewById(R.id.loading_indicator)
        tvProgressDetails = findViewById(R.id.tvProgressDetails)
        btnUpdateAction = findViewById(R.id.btnUpdateAction)
        cardProgress = findViewById(R.id.cardProgress)
        tvProgressPercent = findViewById(R.id.tvProgressPercent)
        progressBar = findViewById(R.id.progressBar)
        layoutInfoCards = findViewById(R.id.layoutInfoCards)
        tvLatestVersion = findViewById(R.id.tvLatestVersion)
        tvApkSize = findViewById(R.id.tvApkSize)
        btnBack = findViewById(R.id.btnBack)
        cardHero = optionalView("cardHero")
        cardStatus = optionalView("cardStatus")
        layoutFullScreenLoading = optionalView("layoutFullScreenLoading")

        findViewById<View>(android.R.id.content)?.applyUpdateFontSettings()

        btnBack.enableShapeMorph(restDp = 28f, pressedDp = 40f)
        btnUpdateAction.enableShapeMorph(restDp = 40f, pressedDp = 16f)

        if (isDownloading) {
            restoreDownloadUI()
        } else {
            tvStatus.setText(R.string.status_initial)
            loadingIndicator.visibility = View.INVISIBLE
            cardProgress.visibility = View.GONE
            layoutFullScreenLoading?.visibility = View.GONE
            layoutInfoCards.visibility = View.VISIBLE
            btnUpdateAction.setText(R.string.btn_check_for_updates)
        }

        btnBack.setOnClickListener {
            it.confirmHaptic()
            if (isDownloading) {
                showExitConfirmationDialog()
            } else {
                onBackPressedDispatcher.onBackPressed()
            }
        }
        btnUpdateAction.setOnClickListener {
            it.confirmHaptic()
            if (isUpdateAvailable) {
                checkRequirementsAndDownload()
            } else {
                startSearchProcess()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()
        if (pendingInstall && allowed && updateFile().exists()) {
            pendingInstall = false
            installApk()
        }
    }

    override fun onStop() {
        super.onStop()
        if (isDownloading) {
            Toast.makeText(
                this,
                getString(R.string.toast_background_download_warning),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onDestroy() {
        versionCheckCall?.cancel()
        sizeCall?.cancel()
        super.onDestroy()
    }

    // ───────────── Helpers ─────────────

    private fun readInstalledVersionName(): String {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0)
            }
            info.versionName ?: getString(R.string.version)
        } catch (_: Exception) {
            getString(R.string.version)
        }
    }

    private fun View.confirmHaptic() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
        performHapticFeedback(type)
    }

    private fun ui(block: () -> Unit) {
        runOnUiThread { if (!isFinishing && !isDestroyed) block() }
    }

    /** Finds a view by its id NAME; returns null if the layout doesn't have it (no compile error). */
    private fun optionalView(name: String): View? {
        val id = resources.getIdentifier(name, "id", packageName)
        return if (id != 0) findViewById(id) else null
    }

    private fun View?.fadeAway() {
        val v = this ?: return
        v.animate().alpha(0f).scaleX(0.95f).scaleY(0.95f).setDuration(200)
            .withEndAction { v.visibility = View.GONE }.start()
    }

    private fun View?.fadeBack() {
        val v = this ?: return
        v.alpha = 0f
        v.scaleX = 0.95f
        v.scaleY = 0.95f
        v.visibility = View.VISIBLE
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(350)
            .setInterpolator(DecelerateInterpolator()).start()
    }

    private fun updateFile(): File = File(getExternalFilesDir(null) ?: filesDir, "update.apk")

    @SuppressLint("ClickableViewAccessibility")
    private fun MaterialButton.enableShapeMorph(restDp: Float, pressedDp: Float) {
        val density = resources.displayMetrics.density
        val rest = restDp * density
        val pressed = pressedDp * density
        cornerRadius = rest.toInt()
        var animator: android.animation.ValueAnimator? = null

        fun morphTo(target: Float) {
            animator?.cancel()
            animator = android.animation.ValueAnimator.ofFloat(cornerRadius.toFloat(), target).apply {
                duration = 380
                interpolator = OvershootInterpolator(1.8f)
                addUpdateListener { cornerRadius = (it.animatedValue as Float).toInt().coerceAtLeast(0) }
                start()
            }
        }

        setOnTouchListener { _, event ->
            if (isEnabled) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> morphTo(pressed)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> morphTo(rest)
                }
            }
            false
        }
    }

    // ───────────── Screen logic ─────────────

    private fun restoreDownloadUI() {
        loadingIndicator.visibility = View.GONE
        layoutInfoCards.visibility = View.GONE
        cardHero?.visibility = View.GONE
        cardStatus?.visibility = View.GONE
        layoutFullScreenLoading?.visibility = View.VISIBLE
        cardProgress.visibility = View.VISIBLE
        cardProgress.alpha = 1f
        cardProgress.scaleX = 1f
        cardProgress.scaleY = 1f
        cardProgress.translationY = 0f

        btnUpdateAction.isEnabled = false
        btnUpdateAction.alpha = 0.4f

        val latestVersionStr = tvLatestVersion.text.toString()
        tvStatus.text = getString(R.string.status_downloading_progress, currentVersion, latestVersionStr)
        tvProgressDetails.text = progressDetails
        tvProgressPercent.text = "$currentProgress%"
        progressBar.setProgress(currentProgress / 100f)
    }

    private fun showProgressCardWithAnimation() {
        cardHero.fadeAway()
        cardStatus.fadeAway()
        layoutInfoCards.animate().alpha(0f).setDuration(150).withEndAction {
            layoutInfoCards.visibility = View.GONE
        }.start()

        val density = resources.displayMetrics.density
        cardProgress.alpha = 0f
        cardProgress.scaleX = 0.9f
        cardProgress.scaleY = 0.9f
        cardProgress.translationY = 40f * density
        cardProgress.visibility = View.VISIBLE

        layoutFullScreenLoading?.let {
            it.alpha = 0f
            it.visibility = View.VISIBLE
            it.animate().alpha(1f).setDuration(300).setInterpolator(DecelerateInterpolator()).start()
        }

        cardProgress.animate()
            .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(450)
            .setInterpolator(DecelerateInterpolator(2f))
            .start()
    }

    private fun hideProgressCardWithAnimation() {
        btnUpdateAction.isEnabled = true
        btnUpdateAction.alpha = 1f

        layoutFullScreenLoading?.let { loading ->
            loading.animate().alpha(0f).setDuration(250).withEndAction {
                loading.visibility = View.GONE
            }.start()
        }

        val density = resources.displayMetrics.density
        cardProgress.animate()
            .alpha(0f).scaleX(0.92f).scaleY(0.92f)
            .translationY(30f * density)
            .setDuration(300)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                cardProgress.visibility = View.GONE

                cardHero.fadeBack()
                cardStatus.fadeBack()

                layoutInfoCards.alpha = 0f
                layoutInfoCards.visibility = View.VISIBLE
                layoutInfoCards.animate().alpha(1f).setDuration(300)
                    .setInterpolator(DecelerateInterpolator()).start()
            }
            .start()
    }

    private fun startSearchProcess() {
        btnUpdateAction.isEnabled = false
        loadingIndicator.visibility = View.VISIBLE
        tvStatus.setText(R.string.status_loading)

        val request = Request.Builder().url(versionUrl).build()
        versionCheckCall = httpClient.newCall(request)
        versionCheckCall?.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (call.isCanceled()) return
                ui {
                    btnUpdateAction.isEnabled = true
                    loadingIndicator.visibility = View.INVISIBLE
                    tvStatus.setText(R.string.status_download_failed)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                val version = try {
                    response.use { if (it.isSuccessful) it.body?.string()?.trim().orEmpty() else "" }
                } catch (e: IOException) {
                    onFailure(call, e)
                    return
                }
                ui {
                    loadingIndicator.visibility = View.INVISIBLE
                    btnUpdateAction.isEnabled = true

                    if (version.isNotEmpty() && compareVersions(version, currentVersion) > 0) {
                        isUpdateAvailable = true
                        tvLatestVersion.text = version
                        tvStatus.setText(R.string.status_update_available)
                        btnUpdateAction.setText(R.string.btn_download_update)
                        tvApkSize.text = "..."
                        fetchApkSize()
                    } else {
                        isUpdateAvailable = false
                        tvStatus.setText(R.string.status_up_to_date)
                        tvLatestVersion.text = currentVersion
                        tvApkSize.text = "—"
                        btnUpdateAction.setText(R.string.btn_check_for_updates)
                    }
                }
            }
        })
    }

    private fun startDownload(url: String) {
        if (isDownloading) return
        isDownloading = true
        currentProgress = 0
        progressDetails = ""

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Linky::UpdateLock")
        wakeLock.acquire(10 * 60 * 1000L)

        btnUpdateAction.isEnabled = false
        btnUpdateAction.alpha = 0.4f
        loadingIndicator.visibility = View.GONE

        showProgressCardWithAnimation()

        val latestVersionStr = tvLatestVersion.text.toString()
        tvStatus.text = getString(R.string.status_downloading_progress, currentVersion, latestVersionStr)
        tvProgressPercent.text = "0%"
        progressBar.setProgress(0f)
        lastTextUpdateTime = System.currentTimeMillis()

        val file = updateFile()
        if (file.exists()) file.delete()

        val request = Request.Builder().url(url).build()
        downloadCall = httpClient.newCall(request)

        downloadCall?.enqueue(object : Callback {
            private fun fail(statusRes: Int, detailsRes: Int? = null) {
                if (wakeLock.isHeld) wakeLock.release()
                isDownloading = false
                if (file.exists()) file.delete()
                ui {
                    tvStatus.setText(statusRes)
                    if (detailsRes != null) {
                        tvProgressDetails.setText(detailsRes)
                    } else {
                        tvProgressDetails.text = ""
                    }
                    hideProgressCardWithAnimation()
                }
            }

            override fun onFailure(call: Call, e: IOException) {
                if (call.isCanceled()) {
                    if (wakeLock.isHeld) wakeLock.release()
                    return
                }
                fail(R.string.status_download_failed, R.string.error_download_failed_details)
            }

            override fun onResponse(call: Call, response: Response) {
                if (!response.isSuccessful) {
                    response.close()
                    fail(R.string.status_download_failed, R.string.error_download_failed_details)
                    return
                }
                val body = response.body
                if (body == null) {
                    response.close()
                    fail(R.string.status_download_failed, R.string.error_download_failed_details)
                    return
                }

                val totalBytes = body.contentLength()
                if (totalBytes > 0) expectedApkSizeBytes = totalBytes
                var bytesRead = 0L
                var lastPercent = -1
                var lastSampleTime = System.currentTimeMillis()
                var lastSampleBytes = 0L
                var smoothedSpeed = 0.0

                try {
                    response.use {
                        body.source().use { source ->
                            file.outputStream().use { output ->
                                val buffer = ByteArray(8192)
                                var read: Int
                                while (source.read(buffer).also { read = it } != -1) {
                                    output.write(buffer, 0, read)
                                    bytesRead += read

                                    val percent = if (totalBytes > 0) (bytesRead * 100 / totalBytes).toInt() else 0
                                    currentProgress = percent

                                    if (percent != lastPercent) {
                                        lastPercent = percent
                                        ui {
                                            progressBar.setProgress(percent / 100f)
                                            tvProgressPercent.text = "$percent%"
                                        }
                                    }

                                    val now = System.currentTimeMillis()
                                    if (now - lastTextUpdateTime >= 1000L || bytesRead == totalBytes) {
                                        lastTextUpdateTime = now

                                        val dt = (now - lastSampleTime) / 1000.0
                                        val instantSpeed = if (dt > 0) (bytesRead - lastSampleBytes) / 1024.0 / dt else 0.0
                                        lastSampleTime = now
                                        lastSampleBytes = bytesRead

                                        smoothedSpeed = if (smoothedSpeed == 0.0) instantSpeed
                                        else 0.3 * instantSpeed + 0.7 * smoothedSpeed

                                        val remainingBytes = (totalBytes - bytesRead).coerceAtLeast(0)
                                        val eta = if (smoothedSpeed > 0 && totalBytes > 0)
                                            remainingBytes / 1024.0 / smoothedSpeed else 0.0

                                        val currentMb = bytesRead / (1024.0 * 1024.0)
                                        val totalMb = if (totalBytes > 0) totalBytes / (1024.0 * 1024.0) else 0.0

                                        val speedString = String.format(Locale.getDefault(), "%.1f", smoothedSpeed)
                                        val etaString = String.format(Locale.getDefault(), "%.0f", eta)
                                        val currentMbStr = String.format(Locale.getDefault(), "%.1f", currentMb)
                                        val totalMbStr = String.format(Locale.getDefault(), "%.1f", totalMb)

                                        progressDetails = getString(
                                            R.string.download_progress_details,
                                            currentMbStr,
                                            totalMbStr,
                                            speedString,
                                            etaString
                                        )

                                        ui {
                                            tvStatus.text = getString(
                                                R.string.status_downloading_progress,
                                                currentVersion,
                                                latestVersionStr
                                            )
                                            tvProgressDetails.text = progressDetails
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (e: IOException) {
                    if (call.isCanceled()) {
                        if (wakeLock.isHeld) wakeLock.release()
                        return
                    }
                    fail(R.string.error_connection_lost_title, R.string.error_connection_lost_details)
                    return
                }

                if (wakeLock.isHeld) wakeLock.release()
                isDownloading = false

                val complete = if (totalBytes > 0) file.length() == totalBytes else file.length() > 1024 * 1024
                ui {
                    if (complete) {
                        tvStatus.setText(R.string.status_download_success)
                        installApk()
                    } else {
                        file.delete()
                        tvStatus.setText(R.string.error_file_corrupted)
                        hideProgressCardWithAnimation()
                    }
                }
            }
        })
    }

    // ───────────── Dialogs ─────────────

    private fun applyDialogFont(dialog: AlertDialog) {
        dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.let {
            it.gravity = Gravity.CENTER
            it.layoutParams = (it.layoutParams as? ViewGroup.MarginLayoutParams)?.apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
            } ?: it.layoutParams
        }

        dialog.applyExpressiveType()
    }

    private fun showExitConfirmationDialog() {
        showExpressiveDialog(
            title = getString(R.string.dialog_exit_title),
            message = getString(R.string.dialog_exit_message),
            positiveText = getString(R.string.dialog_exit_positive),
            negativeText = getString(R.string.dialog_exit_negative),
            destructive = true,
            cancelable = false,
            onPositive = {
                isDownloading = false
                downloadCall?.cancel()
                versionCheckCall?.cancel()
                updateFile().delete()
                finish()
            }
        )
    }

    private fun showErrorDialog(title: String, message: String) {
        showExpressiveDialog(
            title = title,
            message = message,
            positiveText = getString(R.string.dialog_ok),
            cancelable = false,
            onPositive = { finish() }
        )
    }

    private fun showMobileDataWarningDialog() {
        showExpressiveDialog(
            title = getString(R.string.dialog_data_warning_title),
            message = getString(R.string.dialog_data_warning_message),
            positiveText = getString(R.string.dialog_data_warning_positive),
            negativeText = getString(R.string.dialog_data_warning_negative),
            cancelable = false,
            onPositive = { startDownload(apkDownloadUrl) }
        )
    }

    // ───────────── Requirements / install ─────────────

    private fun checkRequirementsAndDownload() {
        if (!hasEnoughSpace()) {
            showErrorDialog(
                getString(R.string.error_no_space_title),
                getString(R.string.error_no_space_message)
            )
            return
        }
        if (isBatteryLow()) {
            showErrorDialog(
                getString(R.string.error_low_battery_title),
                getString(R.string.error_low_battery_message)
            )
            return
        }
        if (!isUsingUnmeteredNetwork()) {
            showMobileDataWarningDialog()
        } else {
            startDownload(apkDownloadUrl)
        }
    }

    private fun installApk() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingInstall = true
            hideProgressCardWithAnimation()
            startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
            )
            return
        }

        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", updateFile())
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            Handler(Looper.getMainLooper()).postDelayed({
                try {
                    startActivity(intent)
                    finishAffinity()
                } catch (e: Exception) {
                    hideProgressCardWithAnimation()
                    tvStatus.setText(R.string.status_download_failed)
                }
            }, 500)
        } catch (e: Exception) {
            hideProgressCardWithAnimation()
            tvStatus.setText(R.string.status_download_failed)
        }
    }

    private fun hasEnoughSpace(): Boolean {
        return try {
            val dir = getExternalFilesDir(null) ?: filesDir
            val stat = StatFs(dir.path)
            val bytesAvailable = stat.blockSizeLong * stat.availableBlocksLong
            val requiredBytes = if (expectedApkSizeBytes > 0L) {
                (expectedApkSizeBytes * 2.5).toLong()
            } else {
                50L * 1024L * 1024L
            }
            bytesAvailable >= requiredBytes
        } catch (e: Exception) {
            true
        }
    }

    private fun isBatteryLow(): Boolean {
        val batteryManager = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batteryPct = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && batteryManager.isCharging
        return !charging && batteryPct in 0..14
    }

    private fun isUsingUnmeteredNetwork(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } else {
            @Suppress("DEPRECATION")
            val info = cm.activeNetworkInfo
            @Suppress("DEPRECATION")
            info != null && info.type == ConnectivityManager.TYPE_WIFI
        }
    }

    private fun fetchApkSize() {
        val request = Request.Builder().url(apkDownloadUrl).head().build()
        sizeCall = httpClient.newCall(request)
        sizeCall?.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (call.isCanceled()) return
                ui { tvApkSize.text = "—" }
            }

            override fun onResponse(call: Call, response: Response) {
                val contentLength = response.use { it.header("Content-Length")?.toLongOrNull() ?: -1L }
                if (contentLength > 0L) expectedApkSizeBytes = contentLength
                ui {
                    tvApkSize.text = if (contentLength > 0L) {
                        String.format(Locale.getDefault(), "%.1f", contentLength / (1024.0 * 1024.0))
                    } else {
                        "—"
                    }
                }
            }
        })
    }

    private fun View.applyUpdateFontSettings() = applyExpressiveType()

    private fun compareVersions(v1: String, v2: String): Int {
        val parts1 = v1.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val parts2 = v2.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(parts1.size, parts2.size)
        for (i in 0 until maxLen) {
            val p1 = parts1.getOrElse(i) { 0 }
            val p2 = parts2.getOrElse(i) { 0 }
            if (p1 != p2) return p1.compareTo(p2)
        }
        return 0
    }
}
