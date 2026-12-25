package com.mazen.linky.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.mazen.linky.MainActivity
import com.mazen.linky.R
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

class DownloadService : Service() {

    companion object {
        private const val TAG = "DownloadService"
        const val CHANNEL_ID = "linky_download_channel"
        const val NOTIFICATION_ID = 1001

        const val EXTRA_OPEN_TAB = "extra_open_tab"
        const val TAB_DOWNLOADS = 1
        const val RESULT_NOTIFICATION_ID = 1002
        const val RESULT_CHANNEL_ID = "linky_result_channel"

        enum class Result { NONE, SUCCESS, FAILED, CANCELLED }

        @Volatile
        var lastResult = Result.NONE

        const val ACTION_START = "com.mazen.linky.action.START_DOWNLOAD"
        const val ACTION_CANCEL = "com.mazen.linky.action.CANCEL_DOWNLOAD"

        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_IS_AUDIO = "extra_is_audio"
        const val EXTRA_FORMAT_ID = "extra_format_id"
        const val EXTRA_EXTRACTOR_ARGS = "extra_extractor_args"
        const val EXTRA_INFO_JSON = "extra_info_json"

        const val BROADCAST_PROGRESS = "com.mazen.linky.broadcast.DOWNLOAD_PROGRESS"
        const val BROADCAST_SUCCESS = "com.mazen.linky.broadcast.DOWNLOAD_SUCCESS"
        const val BROADCAST_FAILED = "com.mazen.linky.broadcast.DOWNLOAD_FAILED"

        const val EXTRA_PROGRESS = "extra_progress"
        const val EXTRA_IS_MERGING = "extra_is_merging"
        const val EXTRA_IS_WAITING = "extra_is_waiting"
        const val EXTRA_ERROR = "extra_error"

        const val MIME_TYPE_AUDIO = "audio/mpeg"
        const val MIME_TYPE_VIDEO = "video/mp4"
        const val EXT_MP3 = ".mp3"
        const val EXT_MP4 = ".mp4"
        const val SUBFOLDER = "Linky"

        private const val WATCHDOG_TIMEOUT_MS = 90_000L
        private const val WATCHDOG_MERGE_TIMEOUT_MS = 10 * 60_000L
        private const val WATCHDOG_EXTRACT_TIMEOUT_MS = 4 * 60_000L
        private const val WATCHDOG_CHECK_INTERVAL_MS = 5_000L
        private const val MAX_STALL_RETRIES = 2

        private const val TICK_INTERVAL_MS = 200L
        private const val STALL_BEFORE_CRAWL_MS = 1_200L
        private const val CRAWL_HEADROOM = 12f   // أقصى مسافة بيزحفها فوق التقدم الحقيقي
        private const val CRAWL_CEILING = 98f

        @Volatile
        var isRunning = false

        @Volatile
        var lastPercent = 0

        @Volatile
        var lastMerging = false

        @Volatile
        var lastWaiting = false
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentProcessId: String? = null

    @Volatile
    private var isCompleted = false

    @Volatile
    private var stalledByWatchdog = false

    private var stallRetries = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    private var lastProgressUpdateTime = System.currentTimeMillis()

    private var watchdogRunnable: Runnable? = null
    private var downloadThread: Thread? = null

    @Volatile
    private var isCopying = false

    private var lastNotifiedPercent = -1
    private var lastNotifiedMerging = false
    private var lastNotifiedWaiting = false
    private var lastNotifyTime = 0L

    // التقدم الحقيقي (بيجي من yt-dlp) — مبيرجعش لورا
    @Volatile
    private var maxProgressReached = 0

    // التقدم اللي بيظهر لليوزر (مُنعَّم، بيلحق الحقيقي وبيزحف لو الحقيقي وقف)
    @Volatile
    private var shownPercent = 0f

    // نقطة بداية الصوت (عشان البروجرس يكمّل من اللي اليوزر شايفه فعلاً)
    @Volatile
    private var audioBase = -1

    @Volatile
    private var lastRealChangeTime = 0L

    // true وقت الـ extract (حل الـ JS challenge ممكن ياخد دقيقة+)
    @Volatile
    private var isExtracting = false

    @Volatile
    private var isMergingPhase = false

    @Volatile
    private var streamIndex = 0

    private var tickerRunnable: Runnable? = null

    private val seenStreams = LinkedHashSet<String>()
    private val destRegex = Regex("""\[download\] Destination: (.+)""")
    private val alreadyRegex = Regex("""\[download\] (.+) has already been downloaded""")
    private val fragRegex = Regex("""\(frag\s+(\d+)/(\d+)\)""")
    private val streamDoneRegex = Regex("""\[download\]\s+100(?:\.0)?%\s+of\s+[\d.]""")

    // أحجام الـ streams (تقديرية في الأول، وبتتصحح من سطور yt-dlp)
    private val streamTotals = LongArray(2) { 1L }

    private val sizeRegex = Regex("""of\s+~?\s*([\d.]+)\s*(B|KiB|MiB|GiB)""")

    private fun parseTotalBytes(line: String): Long? {
        val m = sizeRegex.find(line) ?: return null
        val v = m.groupValues[1].toDoubleOrNull() ?: return null
        val mul = when (m.groupValues[2]) {
            "KiB" -> 1024.0
            "MiB" -> 1024.0 * 1024
            "GiB" -> 1024.0 * 1024 * 1024
            else -> 1.0
        }
        return (v * mul).toLong()
    }

    // تقدير الأحجام من الـ info json (فيديو، صوت)
    private fun estimateSizes(infoFile: File?, formatId: String?): LongArray? {
        if (infoFile == null || formatId == null) return null
        return try {
            val json = org.json.JSONObject(infoFile.readText())
            val formats = json.optJSONArray("formats") ?: return null
            val duration = json.optDouble("duration", 0.0)

            fun sizeOf(f: org.json.JSONObject): Long {
                val exact = f.optLong("filesize", 0L)
                if (exact > 0) return exact
                val approx = f.optLong("filesize_approx", 0L)
                if (approx > 0) return approx
                val tbr = f.optDouble("tbr", 0.0)
                return if (tbr > 0 && duration > 0) (tbr * 1000 / 8 * duration).toLong() else 0L
            }

            var video = 0L
            var audio = 0L
            var audioScore = -1.0
            for (i in 0 until formats.length()) {
                val f = formats.getJSONObject(i)
                if (f.optString("format_id") == formatId) video = sizeOf(f)
                val isAudioOnly = f.optString("vcodec") == "none" && f.optString("acodec") != "none"
                if (isAudioOnly) {
                    val score = f.optDouble("abr", f.optDouble("tbr", 0.0)) +
                            if (f.optString("ext") == "m4a") 10000 else 0
                    if (score > audioScore) {
                        audioScore = score
                        audio = sizeOf(f)
                    }
                }
            }
            if (video > 0 && audio > 0) longArrayOf(video, audio) else null
        } catch (_: Exception) {
            null
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                cancelDownload()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val alreadyRunning = downloadThread?.isAlive == true
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification(
                        if (alreadyRunning) maxProgressReached else 0,
                        isMerging = alreadyRunning && isMergingPhase,
                        isWaiting = alreadyRunning && lastWaiting
                    ),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
                isRunning = true
                val url = intent.getStringExtra(EXTRA_URL)
                if (url.isNullOrBlank()) {
                    if (!alreadyRunning) {
                        isRunning = false
                        stopSelf()
                    }
                    return START_NOT_STICKY
                }
                if (alreadyRunning) return START_NOT_STICKY
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "video_${System.currentTimeMillis()}"
                val isAudio = intent.getBooleanExtra(EXTRA_IS_AUDIO, false)
                val formatId = intent.getStringExtra(EXTRA_FORMAT_ID)
                val extractorArgs = intent.getStringExtra(EXTRA_EXTRACTOR_ARGS)
                val infoJsonPath = intent.getStringExtra(EXTRA_INFO_JSON)
                startDownload(url, title, isAudio, formatId, extractorArgs, infoJsonPath)
            }
        }
        return START_NOT_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.download_channel_desc)
                setSound(null, null)
            }
            manager?.createNotificationChannel(channel)

            val resultChannel = NotificationChannel(
                RESULT_CHANNEL_ID,
                getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.download_channel_desc)
                enableVibration(false)
            }
            manager?.createNotificationChannel(resultChannel)
        }
    }

    private fun buildNotification(
        progress: Int,
        isDone: Boolean = false,
        isError: Boolean = false,
        isMerging: Boolean = false,
        isWaiting: Boolean = false
    ): Notification {
        val isResult = isDone || isError
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (isDone) putExtra(EXTRA_OPEN_TAB, TAB_DOWNLOADS)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            if (isDone) 2 else 0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(this, DownloadService::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPendingIntent = PendingIntent.getService(
            this, 1, cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, if (isResult) RESULT_CHANNEL_ID else CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setColor(ContextCompat.getColor(this, R.color.primary))
            .setContentIntent(contentPendingIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(!isResult)
            .setCategory(if (isResult) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        return when {
            isError -> builder
                .setContentTitle(getString(R.string.download_failed_notif_title))
                .setContentText(getString(R.string.download_failed_notif_text))
                .setAutoCancel(true)
                .setProgress(0, 0, false)
                .build()
            isDone -> builder
                .setContentTitle(getString(R.string.download_done_notif_title))
                .setContentText(getString(R.string.download_done_notif_text))
                .setAutoCancel(true)
                .setProgress(0, 0, false)
                .build()
            else -> builder
                .setContentTitle(getString(R.string.downloading_notif_title))
                .setContentText(
                    if (isMerging) getString(R.string.processing_file_indeterminate)
                    else getString(R.string.downloading, progress)
                )
                .setProgress(100, progress, isMerging || isWaiting)
                .addAction(0, getString(R.string.cancel_download), cancelPendingIntent)
                .build()
        }
    }

    private fun updateNotification(notification: Notification) {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, notification)
    }

    private fun finishWith(notification: Notification) {
        isRunning = false
        stopProgressTicker()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java)?.notify(RESULT_NOTIFICATION_ID, notification)
        releaseLocks()
        stopSelf()
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        releaseLocks()
        wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Linky:download")
            ?.apply {
                setReferenceCounted(false)
                acquire(3 * 60 * 60 * 1000L)
            }
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Linky:download")
            ?.apply {
                setReferenceCounted(false)
                acquire()
            }
    }

    private fun releaseLocks() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        wifiLock?.takeIf { it.isHeld }?.release()
        wifiLock = null
    }

    private fun tempDir(): File = File(cacheDir, "temp_downloads").apply { if (!exists()) mkdirs() }

    private fun cleanTempFiles() {
        tempDir().listFiles()?.forEach { it.delete() }
    }

    private fun buildDisplayName(title: String, isAudio: Boolean): String {
        val base = com.mazen.linky.util.FileUtils.sanitizeFileName(title)
            .trim().take(100).trim()
            .ifEmpty { "video_${System.currentTimeMillis()}" }
        return base + if (isAudio) EXT_MP3 else EXT_MP4
    }

    // ============ التقدم الحقيقي ============
    private fun bumpReal(p: Int) {
        if (p > maxProgressReached) {
            maxProgressReached = p
            lastRealChangeTime = System.currentTimeMillis()
        }
    }

    // ============ التقدم المُنعَّم (Ticker) ============
    // كل 200ms: بيلحّق التقدم الحقيقي بسلاسة، ولو الحقيقي وقف بيزحف ببطء
    // (لحد سقف قريب من الحقيقي) عشان اليوزر ميحسش إن التطبيق باظ.
    private fun startProgressTicker() {
        stopProgressTicker()
        tickerRunnable = object : Runnable {
            override fun run() {
                if (isCompleted) return
                val now = System.currentTimeMillis()
                val real = maxProgressReached.toFloat()
                val merging = isMergingPhase
                var shown = shownPercent

                shown = when {
                    // لحّق الحقيقي بسلاسة بدل القفزة
                    shown < real -> minOf(real, shown + maxOf(0.4f, (real - shown) * 0.2f))
                    merging -> shown
                    // الحقيقي واقف: ازحف ببطء ناحية سقف قريب
                    now - lastRealChangeTime > STALL_BEFORE_CRAWL_MS -> {
                        val ceiling = minOf(CRAWL_CEILING, real + CRAWL_HEADROOM)
                        if (shown < ceiling) shown + maxOf(0.01f, (ceiling - shown) * 0.003f) else shown
                    }
                    else -> shown
                }
                shownPercent = shown

                val p = shown.toInt().coerceIn(0, 100)
                val phaseChanged = merging != lastNotifiedMerging
                if (phaseChanged || (p != lastNotifiedPercent && now - lastNotifyTime >= 250L)) {
                    lastNotifiedPercent = p
                    lastNotifiedMerging = merging
                    lastNotifyTime = now
                    lastPercent = p
                    lastMerging = merging
                    lastWaiting = false
                    updateNotification(buildNotification(p, isMerging = merging))
                    broadcastProgress(p, merging, false)
                }
                mainHandler.postDelayed(this, TICK_INTERVAL_MS)
            }
        }
        mainHandler.post(tickerRunnable!!)
    }

    private fun stopProgressTicker() {
        tickerRunnable?.let { mainHandler.removeCallbacks(it) }
        tickerRunnable = null
    }

    private fun startDownload(
        url: String,
        title: String,
        isAudio: Boolean,
        formatId: String?,
        extractorArgs: String?,
        infoJsonPath: String?
    ) {
        isRunning = true
        lastResult = Result.NONE
        lastPercent = 0
        lastMerging = false
        lastWaiting = false
        isCompleted = false
        stalledByWatchdog = false
        stallRetries = 0
        isCopying = false
        lastProgressUpdateTime = System.currentTimeMillis()
        maxProgressReached = 0
        isMergingPhase = false
        streamIndex = 0
        seenStreams.clear()
        lastNotifiedPercent = -1
        lastNotifiedMerging = false
        lastNotifiedWaiting = false
        lastNotifyTime = 0L
        shownPercent = 0f
        audioBase = -1
        isExtracting = false
        lastRealChangeTime = System.currentTimeMillis()

        acquireLocks()

        val displayName = buildDisplayName(title, isAudio)
        val expectedExt = if (isAudio) EXT_MP3 else EXT_MP4

        cleanTempFiles()
        val tempDir = tempDir()
        val tempBase = "dl_${System.currentTimeMillis()}"

        val infoFile = infoJsonPath?.let { File(it) }
            ?.takeIf { it.exists() && System.currentTimeMillis() - it.lastModified() < 4 * 3_600_000L }

        val est = estimateSizes(infoFile, formatId)
        fun resetTotals() {
            streamTotals[0] = (est?.getOrNull(0) ?: 1L).coerceAtLeast(1L)
            streamTotals[1] = (est?.getOrNull(1) ?: 1L).coerceAtLeast(1L)
        }
        resetTotals()

        fun buildRequest(useInfo: Boolean): YoutubeDLRequest {
            val r = if (useInfo) {
                YoutubeDLRequest(emptyList<String>()).apply {
                    addOption("--load-info-json", infoFile!!.absolutePath)
                }
            } else {
                YoutubeDLRequest(url)
            }
            r.apply {
                addOption("-o", File(tempDir, "$tempBase.%(ext)s").absolutePath)
                addOption("--no-playlist")
                addOption("--force-ipv4")
                addOption("--socket-timeout", "15")
                addOption("--retries", "3")
                addOption("--cache-dir", File(filesDir, "ytdlp_cache").absolutePath)
            }

            // الـ info-json اتعمل بـ player_skip=js، فلينكات الـ https المباشرة بتدي 403.
            // لينكات الـ HLS شغالة، فنفضّل صوت HLS لما نحمّل من الـ info-json.
            val hlsAudio = if (useInfo) "bestaudio[protocol^=m3u8]" else null

            if (isAudio) {
                r.addOption(
                    "-f",
                    listOfNotNull(hlsAudio, "bestaudio", "best").joinToString("/")
                )
                r.addOption("--extract-audio")
                r.addOption("--audio-format", "mp3")
                r.addOption("--audio-quality", "0")
            } else {
                val fid = formatId
                val audioChain = listOfNotNull(hlsAudio, "bestaudio[ext=m4a]", "bestaudio")
                r.addOption(
                    "-f",
                    if (fid != null) {
                        audioChain.joinToString("/") { "$fid+$it" } +
                                "/$fid[acodec!=none]/best[acodec!=none]"
                    } else {
                        "bestvideo+bestaudio/best[acodec!=none]"
                    }
                )
                r.addOption("--merge-output-format", "mp4")
            }
            return r
        }

        startWatchdog()
        startProgressTicker()

        downloadThread = Thread {
            try {
                val runExecute = { req: YoutubeDLRequest ->
                    val pid = UUID.randomUUID().toString().also { currentProcessId = it }
                    YoutubeDL.getInstance().execute(req, pid) { progress, _, line ->
                        lastProgressUpdateTime = System.currentTimeMillis()
                        if (line == null) return@execute
                        val rawPercent = progress.toInt().coerceIn(0, 100)
                        android.util.Log.d(TAG, "yt-dlp ($rawPercent%, idx=$streamIndex): ${line.take(120)}")

                        // مرحلة الـ extract (حل الـ JS challenge) بتاخد وقت من غير نسبة
                        val trimmed = line.trimStart()
                        if (trimmed.startsWith("[youtube]")) isExtracting = true
                        else if (trimmed.startsWith("[info]") || trimmed.startsWith("[download]")) isExtracting = false

                        val path = destRegex.find(line)?.groupValues?.get(1)
                            ?: alreadyRegex.find(line)?.groupValues?.get(1)
                        if (path != null && seenStreams.add(path.trim())) {
                            streamIndex = (seenStreams.size - 1).coerceAtLeast(0)
                        }

                        if (!isMergingPhase && (line.contains("Merging", ignoreCase = true) ||
                                    line.contains("ffmpeg", ignoreCase = true) ||
                                    line.contains("[ExtractAudio]") ||
                                    line.contains("Extracting audio", ignoreCase = true))
                        ) {
                            isMergingPhase = true
                        }
                        if (isMergingPhase) {
                            bumpReal(100)
                            return@execute
                        }

                        // سطور الـ extract والـ Destination مالهاش نسبة
                        if (!line.contains("[download]")) return@execute
                        if (destRegex.containsMatchIn(line)) return@execute

                        // الأحجام الدقيقة بس (من غير ~) عشان تقديرات HLS متبوظش الأوزان
                        val total = parseTotalBytes(line)
                        if (total != null && total > 64 * 1024 && !line.contains("~")) {
                            streamTotals[streamIndex.coerceIn(0, 1)] = total
                        }

                        val fragMatch = fragRegex.find(line)
                        val frac = when {
                            alreadyRegex.containsMatchIn(line) -> 1f
                            // HLS: بالـ fragments بس (الـ rawPercent بيتلخبط)
                            fragMatch != null -> {
                                val cur = fragMatch.groupValues[1].toFloatOrNull() ?: 0f
                                val tot = fragMatch.groupValues[2].toFloatOrNull()?.takeIf { it > 0f } ?: 1f
                                (cur / tot).coerceIn(0f, 1f)
                            }
                            // السطر النهائي "100% of X in ..." (من غير ~ ومن غير frag)
                            streamDoneRegex.containsMatchIn(line) && !line.contains("~") -> 1f
                            else -> rawPercent / 100f
                        }

                        val overall = if (isAudio) {
                            (frac * 99f).toInt()
                        } else {
                            val cur = streamIndex.coerceIn(0, 1)
                            val t0 = streamTotals[0].toDouble().coerceAtLeast(1.0)
                            val t1 = streamTotals[1].toDouble().coerceAtLeast(1.0)
                            if (cur == 0) {
                                (frac * t0 / (t0 + t1) * 99).toInt()
                            } else {
                                // الصوت يكمّل من اللي اليوزر شايفه فعلاً لحد 99، فمفيش وقفة
                                if (audioBase < 0) {
                                    audioBase = maxOf(maxProgressReached, shownPercent.toInt()).coerceAtMost(97)
                                }
                                (audioBase + frac * (99 - audioBase)).toInt()
                            }
                        }.coerceIn(0, 99)

                        bumpReal(overall)
                    }
                }

                var attempt = 0
                while (true) {
                    try {
                        runExecute(buildRequest(useInfo = infoFile != null && attempt == 0))
                        break
                    } catch (e: Exception) {
                        android.util.Log.w(TAG, "attempt $attempt failed: ${e.message}", e)
                        if (isCompleted) throw e
                        val stalled = stalledByWatchdog
                        if (!stalled && !(attempt == 0 && infoFile != null)) throw e
                        stalledByWatchdog = false
                        streamIndex = 0
                        seenStreams.clear()
                        isMergingPhase = false
                        audioBase = -1
                        isExtracting = false
                        resetTotals()
                        lastProgressUpdateTime = System.currentTimeMillis()
                        attempt++
                    }
                }

                if (isCompleted) return@Thread

                val resultFile = tempDir.listFiles()
                    ?.filter { it.name.startsWith(tempBase) &&
                            !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && !it.name.endsWith(".json") }
                    ?.let { files -> files.firstOrNull { it.name.endsWith(expectedExt) } ?: files.maxByOrNull { it.length() } }
                    ?: throw IOException("Output file not found")

                isCopying = true
                val saved = copyFileToPublicStorage(resultFile, displayName, isAudio)
                cleanTempFiles()

                mainHandler.post {
                    if (!isCompleted) {
                        isCompleted = true
                        stopWatchdog()
                        lastResult = if (saved) Result.SUCCESS else Result.FAILED
                        if (saved) {
                            broadcastSuccess()
                            finishWith(buildNotification(100, isDone = true))
                        } else {
                            broadcastFailed(getString(R.string.save_to_public_storage_failed))
                            finishWith(buildNotification(maxProgressReached, isError = true))
                        }
                    }
                }
            } catch (e: Throwable) {
                android.util.Log.e(TAG, "Download failed entirely:", e)
                if (!isCompleted) cleanTempFiles()
                mainHandler.post {
                    if (!isCompleted) {
                        isCompleted = true
                        stopWatchdog()
                        lastResult = Result.FAILED
                        broadcastFailed(e.message ?: "")
                        finishWith(buildNotification(maxProgressReached, isError = true))
                    }
                }
            }
        }
        downloadThread?.start()
    }

    private fun startWatchdog() {
        watchdogRunnable = object : Runnable {
            override fun run() {
                if (isCompleted) return
                if (!isCopying) {
                    val timeout = when {
                        isMergingPhase -> WATCHDOG_MERGE_TIMEOUT_MS
                        isExtracting -> WATCHDOG_EXTRACT_TIMEOUT_MS // حل الـ JS challenge ممكن ياخد دقيقة+
                        else -> WATCHDOG_TIMEOUT_MS
                    }
                    val elapsed = System.currentTimeMillis() - lastProgressUpdateTime
                    if (elapsed > timeout) {
                        if (stallRetries < MAX_STALL_RETRIES) {
                            stallRetries++
                            android.util.Log.w(TAG, "No output for ${elapsed / 1000}s, restarting yt-dlp ($stallRetries)")
                            stalledByWatchdog = true
                            lastProgressUpdateTime = System.currentTimeMillis()
                            try {
                                currentProcessId?.let { YoutubeDL.getInstance().destroyProcessById(it) }
                            } catch (_: Exception) {}
                        } else {
                            android.util.Log.e(TAG, "Download stuck - no progress, killing process")
                            isCompleted = true
                            lastResult = Result.FAILED
                            try {
                                currentProcessId?.let { YoutubeDL.getInstance().destroyProcessById(it) }
                            } catch (_: Exception) {}
                            cleanTempFiles()
                            broadcastFailed("timeout")
                            finishWith(buildNotification(maxProgressReached, isError = true))
                            return
                        }
                    }
                }
                mainHandler.postDelayed(this, WATCHDOG_CHECK_INTERVAL_MS)
            }
        }
        mainHandler.postDelayed(watchdogRunnable!!, WATCHDOG_CHECK_INTERVAL_MS)
    }

    private fun stopWatchdog() {
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        watchdogRunnable = null
    }

    private fun cancelDownload() {
        isCompleted = true
        isRunning = false
        lastResult = Result.CANCELLED
        stopWatchdog()
        stopProgressTicker()
        releaseLocks()
        try {
            currentProcessId?.let { YoutubeDL.getInstance().destroyProcessById(it) }
        } catch (_: Exception) {}
        cleanTempFiles()
        broadcastFailed("cancelled")
    }

    private fun broadcastProgress(percent: Int, isMerging: Boolean, isWaiting: Boolean = false) {
        val intent = Intent(BROADCAST_PROGRESS).apply {
            putExtra(EXTRA_PROGRESS, percent)
            putExtra(EXTRA_IS_MERGING, isMerging)
            putExtra(EXTRA_IS_WAITING, isWaiting)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    private fun broadcastSuccess() {
        val intent = Intent(BROADCAST_SUCCESS)
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    private fun broadcastFailed(error: String) {
        val intent = Intent(BROADCAST_FAILED).putExtra(EXTRA_ERROR, error)
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    private fun copyFileToPublicStorage(sourceFile: File, fileName: String, isAudio: Boolean): Boolean {
        return try {
            val baseDir = if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, if (isAudio) MIME_TYPE_AUDIO else MIME_TYPE_VIDEO)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "$baseDir/$SUBFOLDER")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val collection = if (isAudio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                val uri: Uri = resolver.insert(collection, values) ?: return false
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(sourceFile).use { it.copyTo(out) }
                    } ?: throw IOException("no output stream")
                    resolver.update(uri, ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }, null, null)
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
                true
            } else {
                val publicDir = File(Environment.getExternalStoragePublicDirectory(baseDir), SUBFOLDER)
                if (!publicDir.exists() && !publicDir.mkdirs()) return false
                val base = fileName.substringBeforeLast('.')
                val ext = fileName.substringAfterLast('.', "")
                var target = File(publicDir, fileName)
                var n = 1
                while (target.exists()) {
                    target = File(publicDir, "$base ($n).$ext")
                    n++
                }
                FileInputStream(sourceFile).use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                }
                MediaScannerConnection.scanFile(this, arrayOf(target.absolutePath), null, null)
                true
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Error copying file to public storage", e)
            false
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopWatchdog()
        stopProgressTicker()
        releaseLocks()
        isRunning = false
        if (!isCompleted) {
            try {
                currentProcessId?.let { YoutubeDL.getInstance().destroyProcessById(it) }
            } catch (_: Exception) {}
        }
    }
}