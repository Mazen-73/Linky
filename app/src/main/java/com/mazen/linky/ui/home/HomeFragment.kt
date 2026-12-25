package com.mazen.linky.ui.home

import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.bumptech.glide.Glide
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.mazen.linky.ExpressiveLinkField
import com.mazen.linky.LinkyApplication
import com.mazen.linky.MainActivity
import com.mazen.linky.R
import com.mazen.linky.WavyProgress
import com.mazen.linky.model.FormatOption
import com.mazen.linky.model.LinkyVideoInfo
import com.mazen.linky.service.DownloadService
import com.mazen.linky.util.applyExpressiveType
import com.mazen.linky.util.bounce
import com.mazen.linky.util.dp
import com.mazen.linky.util.expressivePress
import com.mazen.linky.util.hideSpring
import com.mazen.linky.util.resetMotion
import com.mazen.linky.util.showExpressiveDialog
import com.mazen.linky.util.showSpring
import com.mazen.linky.util.springShake
import com.mazen.linky.util.staggerChildrenIn
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class HomeFragment : Fragment(R.layout.fragment_home) {

    companion object {
        private const val TAG = "HomeFragment"
        // (args, per-attempt timeout)
        private val EXTRACTOR_ATTEMPTS = listOf<Pair<String?, Long>>(
            "youtube:player_skip=js" to 60_000L, // fast path
            null to 150_000L // slow but complete fallback
        )
        private const val FETCH_TOTAL_TIMEOUT_MS = 230_000L
        private val SUPPORTED_HOSTS = setOf(
            "youtube.com",
            "www.youtube.com",
            "m.youtube.com",
            "youtu.be",
            "www.youtu.be",
            "youtube-nocookie.com",
            "www.youtube-nocookie.com"
        )
        private val URL_REGEX = Regex(
            """https?://\S+|(?:www\.|m\.)?(?:youtube\.com|youtu\.be)/\S+""",
            RegexOption.IGNORE_CASE
        )
    }

    private lateinit var linkInputLayout: TextInputLayout
    private lateinit var linkEditText: TextInputEditText
    private lateinit var fetchButton: MaterialButton
    private lateinit var fetchingLayout: View
    private lateinit var fetchingText: TextView
    private lateinit var videoCard: View
    private lateinit var thumbnailImage: android.widget.ImageView
    private lateinit var videoTitleText: android.widget.TextView
    private lateinit var channelNameText: android.widget.TextView
    private lateinit var resolutionRecyclerView: RecyclerView
    private lateinit var downloadButton: MaterialButton
    private lateinit var downloadProgressLayout: View
    private lateinit var downloadProgressBar: WavyProgress
    private lateinit var downloadProgressText: android.widget.TextView

    private lateinit var formatToggleGroup: MaterialButtonToggleGroup
    private lateinit var mp4Toggle: MaterialButton
    private lateinit var mp3Toggle: MaterialButton
    private lateinit var resolutionLabel: TextView
    private lateinit var cancelDownloadButton: MaterialButton
    private val viewModel: HomeViewModel by viewModels({ requireActivity() })
    private lateinit var linkField: ExpressiveLinkField
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isBusy = false
    private var currentProcessId: String? = null
    @Volatile private var fetchToken = 0L
    private var downloadStartedAt = 0L

    private var networkDialog: Dialog? = null
    private var mobileDataDialog: Dialog? = null
    private var connectivityManager: ConnectivityManager? = null
    private var homeUiDisabled = false
    private var wasMetered = false
    private var processingSwitch: Runnable? = null

    // آخر رابط تم عمل fetch له بنجاح — لو المستخدم غيّر النص، نلغي كارت الفيديو القديم
    private var lastFetchedUrl: String? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            super.onAvailable(network)
            mainHandler.post {
                if (view == null) return@post
                dismissNoInternetDialog()
                val metered = isMobileDataActive()
                if (viewModel.isDownloading && metered && !wasMetered) {
                    showMobileDataWarningDialog()
                }
                wasMetered = metered
            }
        }

        override fun onLost(network: Network) {
            super.onLost(network)
            mainHandler.post {
                if (view == null) return@post
                val cm = connectivityManager ?: return@post
                val active = cm.activeNetwork
                val stillOnline = active != null && active != network && isNetworkAvailable()
                if (!stillOnline) showNoInternetDialog()
            }
        }
    }

    // ============ Fetching timeout guard ============
    private var fetchTimeoutRunnable: Runnable? = null

    // ============ TextWatcher: أي تعديل على الرابط يلغي كارت الفيديو القديم ============
    private val linkTextWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            updateEndIcon()
            linkInputLayout.error = null
            val currentText = s?.toString()?.trim().orEmpty()
            if (lastFetchedUrl != null &&
                normalizeUrl(extractUrl(currentText)) != lastFetchedUrl &&
                videoCard.visibility == View.VISIBLE
            ) {
                videoCard.hideSpring()
                viewModel.videoInfo = null
                viewModel.selectedFormat = null
                lastFetchedUrl = null
            }
        }
    }

    private fun updateEndIcon() {
        if (view == null) return
        val hasText = !linkEditText.text.isNullOrEmpty()
        linkField.popIfChanged(hasText)
        linkInputLayout.setEndIconDrawable(if (hasText) R.drawable.ic_cancel else R.drawable.ic_paste)
        linkInputLayout.endIconContentDescription =
            getString(if (hasText) R.string.clear_link else R.string.paste_link)
        linkInputLayout.setEndIconOnClickListener { _ ->
            if (hasText) clearLink() else handlePasteAndFetch()
        }
    }

    private fun clearLink() {
        linkEditText.text?.clear()
        linkInputLayout.error = null
        linkEditText.requestFocus()
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(linkEditText, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun extractUrl(raw: String): String =
        URL_REGEX.find(raw)?.value?.trimEnd('.', ',', ')', '"', '\'') ?: raw.trim()

    private fun downloadLooksDead(): Boolean =
        !DownloadService.isRunning && SystemClock.elapsedRealtime() - downloadStartedAt > 3_000L

    private fun renderProgress(percent: Int, merging: Boolean) {
        if (merging) {
            downloadProgressText.setText(R.string.processing_file_indeterminate)
            if (downloadProgressBar.isIndeterminate || processingSwitch != null) return
            downloadProgressBar.setProgress(1f)
            processingSwitch = Runnable {
                processingSwitch = null
                downloadProgressBar.setIndeterminate()
            }.also { mainHandler.postDelayed(it, 500L) }
        } else {
            processingSwitch?.let(mainHandler::removeCallbacks)
            processingSwitch = null
            downloadProgressBar.setProgress(percent / 100f)
            downloadProgressText.text = getString(R.string.downloading, percent)
        }
    }

    private fun onDownloadFinished(success: Boolean, error: String? = null) {
        viewModel.isDownloading = false
        isBusy = false
        processingSwitch?.let(mainHandler::removeCallbacks)
        processingSwitch = null
        if (view == null) return
        if (success) {
            downloadProgressBar.setProgress(1f)
            downloadProgressText.setText(R.string.download_done)
            viewLifecycleOwner.lifecycleScope.launch {
                delay(450)
                showSelectionModeUI(animate = false)
                (activity as? MainActivity)?.goToDownloadsTab()
            }
        } else {
            showSelectionModeUI(animate = false)
            if (error != "cancelled") {
                Toast.makeText(requireContext(), R.string.download_or_save_error, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun syncDownloadState() {
        if (view == null || !viewModel.isDownloading) return
        if (downloadLooksDead()) {
            viewModel.isDownloading = false
            isBusy = false
            showSelectionModeUI(animate = false)
        } else {
            renderProgress(DownloadService.lastPercent, DownloadService.lastMerging)
        }
    }

    // ============ Toggle between "selection mode" and "downloading mode" ============
    private fun showDownloadingModeUI() {
        listOf(resolutionLabel, resolutionRecyclerView, formatToggleGroup, downloadButton)
            .forEach { it.hideSpring() }

        downloadProgressLayout.showSpring(
            fromScale = 0.94f,
            fromTranslationY = downloadProgressLayout.dp(16f),
            delay = 80L
        )
    }

    private fun showSelectionModeUI(animate: Boolean = true) {
        if (animate) {
            downloadProgressLayout.hideSpring()
        } else {
            downloadProgressLayout.resetMotion()
            downloadProgressLayout.visibility = View.GONE
        }

        linkInputLayout.isEndIconVisible = true

        val showResolutions = !viewModel.isAudioSelected
        if (!showResolutions) {
            resolutionLabel.resetMotion()
            resolutionRecyclerView.resetMotion()
            resolutionLabel.visibility = View.GONE
            resolutionRecyclerView.visibility = View.GONE
        }
        val viewsToShow = if (showResolutions) {
            listOf(resolutionLabel, resolutionRecyclerView, formatToggleGroup, downloadButton)
        } else {
            listOf(formatToggleGroup, downloadButton)
        }
        if (animate) {
            viewsToShow.forEachIndexed { i, v ->
                v.showSpring(fromScale = 0.94f, fromTranslationY = v.dp(20f), delay = 60L + i * 45L)
            }
        } else {
            viewsToShow.forEach { v ->
                v.resetMotion()
                v.visibility = View.VISIBLE
            }
        }
        downloadButton.isEnabled = true
    }

    // ============ Download Service Broadcast Receiver ============
    private val downloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                DownloadService.BROADCAST_PROGRESS -> {
                    val percent = intent.getIntExtra(DownloadService.EXTRA_PROGRESS, 0)
                    val isMerging = intent.getBooleanExtra(DownloadService.EXTRA_IS_MERGING, false)
                    if (view != null) {
                        downloadProgressLayout.visibility = View.VISIBLE
                        renderProgress(percent, isMerging)
                    }
                }
                DownloadService.BROADCAST_SUCCESS -> {
                    onDownloadFinished(success = true)
                }
                DownloadService.BROADCAST_FAILED -> {
                    val error = intent.getStringExtra(DownloadService.EXTRA_ERROR)
                    onDownloadFinished(success = false, error = error)
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        linkInputLayout = view.findViewById(R.id.linkInputLayout)
        linkEditText = view.findViewById(R.id.linkEditText)
        fetchButton = view.findViewById(R.id.fetchButton)
        fetchingLayout = view.findViewById(R.id.fetchingLayout)
        fetchingText = view.findViewById(R.id.fetchingText)
        videoCard = view.findViewById(R.id.videoCard)
        thumbnailImage = view.findViewById(R.id.thumbnailImage)
        videoTitleText = view.findViewById(R.id.videoTitleText)
        channelNameText = view.findViewById(R.id.channelNameText)
        resolutionRecyclerView = view.findViewById(R.id.resolutionRecyclerView)
        downloadButton = view.findViewById(R.id.downloadButton)
        downloadProgressLayout = view.findViewById(R.id.downloadProgressLayout)
        downloadProgressBar = view.findViewById(R.id.downloadProgressBar)
        downloadProgressText = view.findViewById(R.id.downloadProgressText)
        cancelDownloadButton = view.findViewById(R.id.cancelDownloadButton)
        formatToggleGroup = view.findViewById(R.id.formatToggleGroup)
        mp4Toggle = view.findViewById(R.id.mp4Toggle)
        mp3Toggle = view.findViewById(R.id.mp3Toggle)
        resolutionLabel = view.findViewById(R.id.resolutionLabel)
        formatToggleGroup.isSelectionRequired = true

        resolutionRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        (resolutionRecyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        // M3 Expressive: ضغطة spring على كل الأزرار الرئيسية
        listOf(fetchButton, downloadButton, mp4Toggle, mp3Toggle, cancelDownloadButton)
            .forEach { it.expressivePress() }


        registerNetworkCallback()

        fetchButton.setOnClickListener {
            attemptFetch(linkEditText.text.toString().trim())
        }
        linkInputLayout.endIconMode = TextInputLayout.END_ICON_CUSTOM
        linkField = ExpressiveLinkField(linkInputLayout)
        linkField.attach()
        updateEndIcon()
        formatToggleGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                viewModel.isAudioSelected = (checkedId == R.id.mp3Toggle)
                animateToggleTransition(checkedId)
                animateResolutionVisibility(!viewModel.isAudioSelected)
            }
        }

        downloadButton.setOnClickListener {
            if (isBusy) return@setOnClickListener

            if (!isNetworkAvailable()) {
                showNoInternetSnackbar()
                return@setOnClickListener
            }

            if (viewModel.isAudioSelected || viewModel.selectedFormat != null) {
                downloadButton.isEnabled = false
                if (isMobileDataActive()) {
                    showMobileDataConfirmBeforeDownloadDialog()
                } else {
                    if (checkStorageAndBatteryValid()) {
                        startDownload()
                    } else {
                        downloadButton.isEnabled = true
                    }
                }
            } else {
                Toast.makeText(requireContext(), R.string.select_quality_first, Toast.LENGTH_SHORT).show()
            }
        }
        cancelDownloadButton.setOnClickListener {
            cancelDownloadButton.isEnabled = false   // prevents double taps
            resetDownloadUI()
        }

        // ============ Restore state on return to this screen ============
        if (viewModel.isFetching) {
            isBusy = true
            videoCard.visibility = View.GONE
            fetchingLayout.visibility = View.VISIBLE
            fetchButton.isEnabled = false
            linkInputLayout.isEndIconVisible = false
            fetchingText.setText(R.string.fetching_please_wait)
        } else {
            viewModel.videoInfo?.let { info ->
                lastFetchedUrl = info.originalUrl
                if (linkEditText.text.isNullOrEmpty()) linkEditText.setText(info.originalUrl)
                showSavedVideoCard(info)
            }
        }

        if (viewModel.isDownloading && downloadLooksDead()) {
            viewModel.isDownloading = false
            isBusy = false
        }

        if (viewModel.isDownloading) {
            isBusy = true
            resolutionLabel.visibility = View.GONE
            resolutionRecyclerView.visibility = View.GONE
            formatToggleGroup.visibility = View.GONE
            downloadButton.visibility = View.GONE
            downloadProgressLayout.alpha = 1f
            downloadProgressLayout.visibility = View.VISIBLE
            renderProgress(DownloadService.lastPercent, DownloadService.lastMerging)
        } else {
            val showResolutions = !viewModel.isAudioSelected
            resolutionLabel.alpha = 1f
            resolutionLabel.visibility = if (showResolutions) View.VISIBLE else View.GONE
            resolutionRecyclerView.alpha = 1f
            resolutionRecyclerView.visibility = if (showResolutions) View.VISIBLE else View.GONE
            formatToggleGroup.alpha = 1f
            formatToggleGroup.visibility = View.VISIBLE
            downloadButton.alpha = 1f
            downloadButton.visibility = View.VISIBLE
            downloadButton.isEnabled = true
            downloadProgressLayout.visibility = View.GONE
        }

        updateEndIcon()

        // M3 Expressive: دخول متتابع لعناصر الشاشة كل مرة ترجع لها من تاب تاني
        view.staggerChildrenIn()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.fetchState.collect { state ->
                    when (state) {
                        is FetchUiState.Idle -> Unit
                        is FetchUiState.Loading -> {
                            if (!homeUiDisabled) {
                                isBusy = true
                                videoCard.hideSpring()
                                if (fetchingLayout.visibility != View.VISIBLE) fetchingLayout.showSpring()
                                fetchButton.isEnabled = false
                                fetchButton.alpha = 0.5f
                                linkInputLayout.isEndIconVisible = false
                                fetchingText.setText(R.string.fetching_please_wait)
                            }
                        }
                        is FetchUiState.Success -> {
                            renderFetchedVideoCard(state.info)
                            viewModel.clearFetchState()
                        }
                        is FetchUiState.Error -> {
                            renderFetchError(state.message)
                            viewModel.clearFetchState()
                        }
                    }
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.sharedLink.collectLatest { url ->
                    if (url == null) return@collectLatest

                    if (viewModel.isDownloading || viewModel.isFetching) {
                        viewModel.consumeSharedLink()
                        Toast.makeText(requireContext(), R.string.share_busy, Toast.LENGTH_LONG).show()
                        return@collectLatest
                    }

                    linkEditText.setText(url)

                    // On a cold start the engine may not be ready yet, so wait up to 30s
                    val app = requireActivity().application as LinkyApplication
                    var waited = 0
                    while ((!app.isEngineReady || app.isUpdating) && waited < 30_000) {
                        delay(300)
                        waited += 300
                    }

                    viewModel.consumeSharedLink()
                    attemptFetch(url)
                }
            }
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        linkEditText.addTextChangedListener(linkTextWatcher)
        updateEndIcon()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(DownloadService.BROADCAST_PROGRESS)
            addAction(DownloadService.BROADCAST_SUCCESS)
            addAction(DownloadService.BROADCAST_FAILED)
        }
        LocalBroadcastManager.getInstance(requireContext()).registerReceiver(downloadReceiver, filter)
        syncDownloadState()
    }

    override fun onStop() {
        super.onStop()
        LocalBroadcastManager.getInstance(requireContext()).unregisterReceiver(downloadReceiver)
    }

    // ============ Paste + auto-fetch ============
    private fun handlePasteAndFetch() {
        val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        val pastedText = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).text?.toString()?.trim().orEmpty()
        } else {
            ""
        }

        if (pastedText.isEmpty()) {
            Toast.makeText(requireContext(), R.string.clipboard_empty_error, Toast.LENGTH_SHORT).show()
            return
        }

        linkEditText.setText(pastedText)
        linkEditText.setSelection(pastedText.length)
        updateEndIcon()

        attemptFetch(pastedText)
    }

    // ============ Central validation gate before fetch ============
    private fun attemptFetch(rawUrl: String) {
        if (isBusy) return

        linkInputLayout.error = null

        // 1. حقل فاضي
        if (rawUrl.isBlank()) {
            linkField.showError(getString(R.string.error_empty_link))
            return
        }

        val normalizedUrl = normalizeUrl(extractUrl(rawUrl))

        // 2. رابط مش صالح شكلياً
        // 2. رابط مش صالح شكلياً (كلام عادي أو حروف)
        val host = Uri.parse(normalizedUrl).host.orEmpty().trim('.')
        if (normalizedUrl.any { it.isWhitespace() } || !host.contains('.')) {
            linkField.showError(getString(R.string.error_invalid_link))
            return
        }

        // 3. موقع غير مدعوم
        if (!isYouTubeUrl(normalizedUrl)) {
            linkField.showError(getString(R.string.error_unsupported_platform))
            return
        }

        // 4. لا يوجد اتصال بالإنترنت
        if (!isNetworkAvailable()) {
            showNoInternetSnackbar()
            return
        }

        val app = requireActivity().application as LinkyApplication
        if (!app.isEngineReady) {
            Toast.makeText(requireContext(), R.string.engine_not_ready, Toast.LENGTH_SHORT).show()
            return
        }

        if (app.isUpdating) {
            Toast.makeText(requireContext(), R.string.engine_not_ready, Toast.LENGTH_SHORT).show()
            return
        }

        fetchVideo(normalizedUrl)
    }


    private fun normalizeUrl(url: String): String {
        return if (!url.startsWith("http://") && !url.startsWith("https://")) {
            "https://$url"
        } else {
            url
        }
    }

    private fun showNoInternetSnackbar() {
        if (view != null) {
            com.google.android.material.snackbar.Snackbar.make(
                requireView(),
                R.string.error_no_internet,
                com.google.android.material.snackbar.Snackbar.LENGTH_LONG
            ).show()
        }
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun isMobileDataActive(): Boolean {
        val cm = requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.isActiveNetworkMetered
    }

    private fun registerNetworkCallback() {
        wasMetered = isMobileDataActive()
        connectivityManager = requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        connectivityManager?.registerDefaultNetworkCallback(networkCallback)

        if (!isNetworkAvailable()) {
            showNoInternetDialog()
        }
    }

    private fun showMobileDataConfirmBeforeDownloadDialog() {
        if (!isAdded) return
        downloadButton.isEnabled = false

        requireActivity().showExpressiveDialog(
            title = getString(R.string.dialog_mobile_data_title),
            message = getString(R.string.dialog_mobile_data_message),
            positiveText = getString(R.string.continue_download),
            negativeText = getString(R.string.cancel_download),
            cancelable = false,
            onPositive = {
                if (!isAdded) return@showExpressiveDialog
                if (checkStorageAndBatteryValid()) {
                    startDownload()
                } else {
                    downloadButton.isEnabled = true
                }
            },
            onNegative = {
                if (!isAdded) return@showExpressiveDialog
                downloadButton.isEnabled = true
            }
        )
    }

    private fun showNoInternetDialog() {
        if (!isAdded || networkDialog?.isShowing == true) return
        adjustHomeUI(false)

        networkDialog = requireActivity().showExpressiveDialog(
            title = getString(R.string.dialog_no_internet_title),
            message = getString(R.string.dialog_no_internet_message),
            positiveText = getString(R.string.go_to_downloads),
            cancelable = false,
            onPositive = {
                if (!isAdded) return@showExpressiveDialog
                networkDialog = null
                (activity as? MainActivity)?.goToDownloadsTab() ?: resetDownloadUI()
            }
        ).dialog?.apply {
            setOnDismissListener { networkDialog = null }
        }
    }

    private fun showMobileDataWarningDialog() {
        if (!isAdded || mobileDataDialog?.isShowing == true) return

        mobileDataDialog = requireActivity().showExpressiveDialog(
            title = getString(R.string.dialog_mobile_data_title),
            message = getString(R.string.dialog_mobile_data_message),
            positiveText = getString(R.string.continue_download),
            negativeText = getString(R.string.cancel_download),
            cancelable = false,
            onPositive = {
                if (!isAdded) return@showExpressiveDialog
                mobileDataDialog = null
                if (checkStorageAndBatteryValid()) {
                    startDownload()
                } else {
                    resetDownloadUI()
                }
            },
            onNegative = {
                if (!isAdded) return@showExpressiveDialog
                mobileDataDialog = null
                resetDownloadUI()
            }
        ).dialog?.apply {
            setOnDismissListener { mobileDataDialog = null }
        }
    }

    private fun dismissNoInternetDialog() {
        networkDialog?.dismiss()
        networkDialog = null
        if (homeUiDisabled) adjustHomeUI(true)
    }

    private fun adjustHomeUI(enabled: Boolean) {
        homeUiDisabled = !enabled
        linkEditText.isEnabled = enabled
        fetchButton.isEnabled = enabled
        linkInputLayout.isEndIconVisible = enabled
        fetchButton.alpha = if (enabled) 1.0f else 0.5f
        if (!enabled) {
            fetchingLayout.visibility = View.GONE
            cancelFetch()
            viewModel.clearFetchState()
            isBusy = false
        }
    }

    private fun checkStorageAndBatteryValid(): Boolean {
        val context = requireContext()

        val selectedSize = if (viewModel.isAudioSelected) {
            20 * 1024 * 1024L
        } else {
            viewModel.selectedFormat?.sizeBytes ?: 0L
        }

        if (selectedSize > 0) {
            val stat = StatFs(Environment.getDataDirectory().path)
            val availableBytes = stat.availableBlocksLong * stat.blockSizeLong

            val requiredBytesWithBuffer = (selectedSize * 2) + (100 * 1024 * 1024L)

            if (requiredBytesWithBuffer > availableBytes) {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.dialog_no_space_title)
                    .setMessage(R.string.dialog_no_space_message)
                    .setCancelable(false)
                    .setPositiveButton(android.R.string.ok, null)
                    .create().apply {
                        show()
                        applyExpressiveType()
                    }
                return false
            }
        }

        val batteryStatus: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) level * 100 / scale else 100
        val status = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL

        if (!charging && batteryPct in 0..10) {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.dialog_low_battery_title)
                .setMessage(R.string.dialog_low_battery_message)
                .setCancelable(false)
                .setPositiveButton(android.R.string.ok, null)
                .create().apply {
                    show()
                    applyExpressiveType()
                }
            return false
        }

        return true
    }

    private fun isYouTubeUrl(url: String): Boolean {
        if (url.isBlank()) return false
        val normalized = normalizeUrl(url)
        val uri = try {
            Uri.parse(normalized)
        } catch (e: Exception) {
            return false
        }

        val host = uri.host?.lowercase() ?: return false

        return SUPPORTED_HOSTS.contains(host) || host.endsWith(".youtube.com")
    }

    private fun isPlaylistUrl(url: String): Boolean =
        Uri.parse(url).path?.startsWith("/playlist") == true

    private fun showSavedVideoCard(info: LinkyVideoInfo) {
        videoCard.visibility = View.VISIBLE
        videoTitleText.text = info.title
        channelNameText.text = info.uploader

        Glide.with(this)
            .load(info.thumbnailUrl)
            .placeholder(R.drawable.thumb_placeholder)
            .into(thumbnailImage)

        updateToggleUI()

        val videoOptions = info.videoFormats
        if (videoOptions.isNotEmpty()) {
            viewModel.selectedFormat = videoOptions[0]
            val currentSelectedIndex = 0

            resolutionRecyclerView.adapter = ResolutionAdapter(videoOptions, currentSelectedIndex) { format ->
                viewModel.selectedFormat = format
            }
        } else {
            resolutionRecyclerView.adapter = null
            viewModel.selectedFormat = null
            formatToggleGroup.check(R.id.mp3Toggle)
        }

    }

    private fun updateToggleUI() {
        if (viewModel.isAudioSelected) {
            if (formatToggleGroup.checkedButtonId != R.id.mp3Toggle) {
                formatToggleGroup.check(R.id.mp3Toggle)
            }
            resolutionLabel.visibility = View.GONE
            resolutionRecyclerView.visibility = View.GONE
        } else {
            if (formatToggleGroup.checkedButtonId != R.id.mp4Toggle) {
                formatToggleGroup.check(R.id.mp4Toggle)
            }
            resolutionLabel.visibility = View.VISIBLE
            resolutionRecyclerView.visibility = View.VISIBLE
        }
    }

    private fun animateResolutionVisibility(show: Boolean) {
        val views = listOf(resolutionLabel, resolutionRecyclerView)
        if (show) {
            views.forEachIndexed { i, v ->
                v.showSpring(fromScale = 0.96f, fromTranslationY = v.dp(12f), delay = i * 40L)
            }
        } else {
            views.forEach { it.hideSpring() }
        }
    }

    private fun animateToggleTransition(checkedId: Int) {
        val activeBtn = if (checkedId == R.id.mp3Toggle) mp3Toggle else mp4Toggle
        val inactiveBtn = if (checkedId == R.id.mp3Toggle) mp4Toggle else mp3Toggle
        activeBtn.bounce(from = 0.9f)     // المختار ينبض بـ overshoot واضح
        inactiveBtn.bounce(from = 0.97f)  // التاني يتحرك حركة خفيفة
    }

    private fun cancelFetchTimeout() {
        fetchTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        fetchTimeoutRunnable = null
    }

    private fun cancelFetch() {
        fetchToken++ // invalidates every pending callback
        cancelFetchTimeout()
        try { currentProcessId?.let { YoutubeDL.getInstance().destroyProcessById(it) } } catch (_: Exception) {}
        currentProcessId = null
    }

    private fun fetchVideo(url: String) {
        if (isBusy) return
        if (isPlaylistUrl(url)) {
            linkField.showError(getString(R.string.error_playlist_not_supported))
            return
        }


        viewModel.setFetchLoading()
        isBusy = true
        lastFetchedUrl = null
        val appContext = requireContext().applicationContext
        videoCard.hideSpring()
        fetchingLayout.showSpring(fromScale = 0.94f, fromTranslationY = fetchingLayout.dp(12f))
        fetchButton.isEnabled = false
        fetchButton.alpha = 0.5f
        linkInputLayout.isEndIconVisible = false
        fetchingText.setText(R.string.fetching_please_wait)

        val token = ++fetchToken

        cancelFetchTimeout()
        val totalTimeout = Runnable {
            if (token != fetchToken) return@Runnable
            cancelFetch()
            isBusy = false
            viewModel.setFetchError(appContext.getString(R.string.error_timeout))
        }
        fetchTimeoutRunnable = totalTimeout
        mainHandler.postDelayed(totalTimeout, FETCH_TOTAL_TIMEOUT_MS)

        Thread {
            var lastError: Throwable? = null
            for ((args, attemptTimeoutMs) in EXTRACTOR_ATTEMPTS) {
                if (token != fetchToken) return@Thread
                val processId = UUID.randomUUID().toString()
                currentProcessId = processId
                val attemptKiller = Runnable {
                    try { YoutubeDL.getInstance().destroyProcessById(processId) } catch (_: Exception) {}
                }
                mainHandler.postDelayed(attemptKiller, attemptTimeoutMs)
                try {
                    val request = YoutubeDLRequest(url).apply {
                        addOption("--dump-json")
                        addOption("--no-playlist")
                        addOption("--no-warnings")
                        addOption("--force-ipv4")
                        addOption("--cache-dir", File(appContext.filesDir, "ytdlp_cache").absolutePath)
                        addOption("--socket-timeout", "10")
                        addOption("--retries", "1")
                        addOption("--extractor-retries", "1")
                        args?.let { addOption("--extractor-args", it) }
                    }
                    val out = StringBuilder()
                    YoutubeDL.getInstance().execute(request, processId) { _, _, line ->
                        if (line != null) out.append(line).append('\n')
                    }
                    mainHandler.removeCallbacks(attemptKiller)
                    if (token != fetchToken) return@Thread

                    val raw = out.toString()
                    val mapped0 = mapVideoInfoFromJson(appContext, url, raw, args)
                    JSONObject(raw.lineSequence().first { it.trim().startsWith("{") }.trim())
                        .optJSONArray("formats")?.let { arr ->
                            for (i in 0 until arr.length()) {
                                val f = arr.getJSONObject(i)
                                if (f.optString("vcodec") == "none")
                                    android.util.Log.d(
                                        TAG,
                                        "audio fmt ${f.optString("format_id")} proto=${f.optString("protocol")} ext=${f.optString("ext")}"
                                    )
                            }
                        }

                    if (mapped0.videoFormats.isEmpty() && !mapped0.hasAudioOnly)
                        throw IllegalStateException("No usable formats")

                    val jsonLine = raw.lineSequence().map { it.trim() }.first { it.startsWith("{") }
                    appContext.cacheDir.listFiles { f -> f.name.startsWith("info_") }?.forEach { it.delete() }
                    val infoFile = File(appContext.cacheDir, "info_${System.currentTimeMillis()}.json")
                    infoFile.writeText(jsonLine)
                    val mapped = mapped0.copy(infoJsonPath = infoFile.absolutePath)

                    mainHandler.post {
                        if (token == fetchToken) {
                            cancelFetch()
                            isBusy = false
                            viewModel.setFetchSuccess(mapped)
                        }
                    }
                    return@Thread
                } catch (e: Throwable) {
                    mainHandler.removeCallbacks(attemptKiller)
                    lastError = e
                    android.util.Log.e(TAG, "Fetch attempt failed (args=$args)", e)
                    val m = e.message.orEmpty()
                    // Permanent errors: another client won't help
                    if (m.contains("Private video", true) || m.contains("has been removed", true) ||
                        m.contains("copyright", true)
                    ) break
                }
            }
            if (token != fetchToken) return@Thread
            val m = lastError?.message.orEmpty()
            val friendly = when {
                m.contains("Private video", true) || m.contains("removed", true) ||
                        m.contains("copyright", true) ->
                    appContext.getString(R.string.error_private_or_unavailable)
                else -> appContext.getString(R.string.fetch_failed_detailed)
            }
            mainHandler.post {
                if (token == fetchToken) {
                    cancelFetch()
                    isBusy = false
                    viewModel.setFetchError(friendly)
                }
            }
        }.start()
    }


    private fun mapVideoInfoFromJson(
        ctx: Context,
        url: String,
        rawOutput: String,
        extractorArgs: String?
    ): LinkyVideoInfo {
        val jsonLine = rawOutput.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("{") }
            ?: throw IllegalStateException("Empty or invalid yt-dlp JSON output")
        val json = JSONObject(jsonLine)
        val defaultUnknown = ctx.getString(R.string.unknown)

        val title = json.optString("title").ifEmpty { "video_${System.currentTimeMillis()}" }
        val uploader = json.optString("uploader").ifEmpty {
            json.optString("channel").ifEmpty { defaultUnknown }
        }
        val thumbnailUrl = json.optString("thumbnail").ifEmpty { null }
        val durationSec = json.optDouble("duration", 0.0)

        val formatsJson: JSONArray? = json.optJSONArray("formats")
        val rawVideoItems = ArrayList<ParsedVideoFormat>()
        var hasAudio = false

        if (formatsJson != null) {
            for (i in 0 until formatsJson.length()) {
                val fmt = formatsJson.optJSONObject(i) ?: continue
                val vcodec = fmt.optString("vcodec", "none")
                val acodec = fmt.optString("acodec", "none")
                if (acodec.isNotEmpty() && acodec != "none" && (vcodec.isEmpty() || vcodec == "none")) {
                    hasAudio = true
                }
                if (vcodec.isNotEmpty() && vcodec != "none") {
                    val height = if (fmt.has("height") && !fmt.isNull("height")) fmt.optInt("height", 0) else 0
                    val formatNote = fmt.optString("format_note").ifEmpty { null }
                    val formatId = fmt.optString("format_id").ifEmpty { "" }
                    val ext = fmt.optString("ext").ifEmpty { "mp4" }
                    val tbr = fmt.optDouble("tbr", 0.0)

                    val fileSize = when {
                        fmt.has("filesize") && !fmt.isNull("filesize") && fmt.optLong("filesize", 0L) > 0L ->
                            fmt.optLong("filesize", 0L)
                        fmt.has("filesize_approx") && !fmt.isNull("filesize_approx") && fmt.optLong("filesize_approx", 0L) > 0L ->
                            fmt.optLong("filesize_approx", 0L)
                        tbr > 0.0 && durationSec > 0.0 ->
                            ((tbr * 1000.0 / 8.0) * durationSec).toLong()
                        else -> null
                    }

                    val label = if (height > 0) {
                        ctx.getString(R.string.resolution_placeholder, height)
                    } else {
                        formatNote ?: formatId.ifEmpty { defaultUnknown }
                    }

                    rawVideoItems.add(
                        ParsedVideoFormat(
                            formatId = formatId,
                            label = label,
                            sizeBytes = fileSize,
                            ext = ext,
                            isAvc1 = vcodec.startsWith("avc1"),
                            tbr = tbr
                        )
                    )
                }
            }
        }
        val allFormats = (0 until (formatsJson?.length() ?: 0))
            .mapNotNull { formatsJson?.optJSONObject(it) }

        // حجم صيغ DASH بس، تقديرات HLS بتطلع أكبر من الحقيقة
        fun realSize(f: JSONObject): Long =
            if (f.optString("protocol").startsWith("m3u8")) 0L
            else f.optLong("filesize", 0L).takeIf { it > 0 }
                ?: f.optLong("filesize_approx", 0L)

        val audioSize = allFormats
            .filter {
                it.optString("vcodec") == "none" &&
                        it.optString("acodec", "none") != "none" && realSize(it) > 0
            }
            .maxByOrNull {
                it.optDouble("tbr", 0.0) + if (it.optString("ext") == "m4a") 10000 else 0
            }
            ?.let { realSize(it) } ?: 0L

        val sizeByLabel = allFormats
            .filter {
                it.optString("vcodec", "none") != "none" &&
                        it.optString("acodec", "none") == "none" &&
                        it.optInt("height", 0) > 0 && realSize(it) > 0
            }
            .sortedWith(
                compareByDescending<JSONObject> { it.optString("vcodec").startsWith("avc1") }
                    .thenByDescending { it.optDouble("tbr", 0.0) }
            )
            .groupBy { ctx.getString(R.string.resolution_placeholder, it.optInt("height")) }
            .mapValues { realSize(it.value.first()) + audioSize }
        val formats = ArrayList<FormatOption>()
        rawVideoItems
            .sortedWith(
                compareByDescending<ParsedVideoFormat> { it.isAvc1 }
                    .thenByDescending { it.tbr }
            )
            .forEach { item ->
                if (formats.none { it.label == item.label }) {
                    formats.add(
                        FormatOption(
                            formatId = item.formatId,
                            label = item.label,
                            sizeBytes = sizeByLabel[item.label] ?: item.sizeBytes,
                            ext = item.ext
                        )
                    )
                }
            }

        return LinkyVideoInfo(
            title = title,
            uploader = uploader,
            thumbnailUrl = thumbnailUrl,
            originalUrl = url,
            videoFormats = formats.sortedByDescending {
                it.label.replace("[^0-9]".toRegex(), "").toIntOrNull() ?: 0
            },
            hasAudioOnly = hasAudio,
            extractorArgs = extractorArgs
        )
    }

    private data class ParsedVideoFormat(
        val formatId: String,
        val label: String,
        val sizeBytes: Long?,
        val ext: String,
        val isAvc1: Boolean,
        val tbr: Double
    )

    private fun renderFetchedVideoCard(info: LinkyVideoInfo) {
        isBusy = false
        cancelFetchTimeout()
        fetchButton.alpha = 1.0f
        lastFetchedUrl = info.originalUrl

        if (view != null) {
            fetchingLayout.hideSpring()
            videoCard.showSpring(
                fromScale = 0.92f,
                fromTranslationY = videoCard.dp(32f),
                spatial = com.mazen.linky.util.Motion.SpatialSlow
            )
            fetchButton.isEnabled = true
            linkInputLayout.isEndIconVisible = true

            videoTitleText.text = info.title
            channelNameText.text = info.uploader

            Glide.with(this)
                .load(info.thumbnailUrl)
                .placeholder(R.drawable.thumb_placeholder)
                .into(thumbnailImage)

            updateToggleUI()

            downloadProgressLayout.visibility = View.GONE
            downloadButton.isEnabled = true
            // باقي العناصر تدخل ورا الكارت بالترتيب
            resolutionRecyclerView.visibility = View.VISIBLE
            listOf(resolutionLabel, formatToggleGroup, downloadButton)
                .forEachIndexed { i, v ->
                    v.showSpring(fromScale = 0.94f, fromTranslationY = v.dp(20f), delay = 100L + i * 50L)
                }

            val videoOptions = info.videoFormats
            if (videoOptions.isNotEmpty()) {
                viewModel.selectedFormat = videoOptions[0]
                val currentSelectedIndex = 0

                resolutionRecyclerView.adapter = ResolutionAdapter(videoOptions, currentSelectedIndex) { format ->
                    viewModel.selectedFormat = format
                }
            }
        }
    }

    private fun renderFetchError(message: String) {
        fetchButton.alpha = 1.0f
        isBusy = false
        cancelFetchTimeout()

        if (view != null) {
            fetchingLayout.hideSpring()
            fetchButton.isEnabled = true
            linkInputLayout.isEndIconVisible = true
            linkInputLayout.springShake()
            Toast.makeText(
                requireContext(),
                message.ifBlank { getString(R.string.fetch_failed) },
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // ============ Download now delegates to DownloadService ============
    private fun startDownload() {
        val info = viewModel.videoInfo ?: run {
            downloadButton.isEnabled = true
            return
        }
        downloadStartedAt = SystemClock.elapsedRealtime()
        viewModel.isDownloading = true
        isBusy = true
        linkInputLayout.isEndIconVisible = false

        // تصفير الـ Progress عند بداية التحميل
        downloadProgressBar.setProgress(0f)
        downloadProgressText.text = getString(R.string.downloading, 0)
        cancelDownloadButton.isEnabled = true
        showDownloadingModeUI()

        val isAudio = viewModel.isAudioSelected
        val formatId = viewModel.selectedFormat?.formatId

        val serviceIntent = Intent(requireContext(), DownloadService::class.java).apply {
            action = DownloadService.ACTION_START
            putExtra(DownloadService.EXTRA_URL, info.originalUrl)
            putExtra(DownloadService.EXTRA_TITLE, info.title)
            putExtra(DownloadService.EXTRA_IS_AUDIO, isAudio)
            putExtra(DownloadService.EXTRA_FORMAT_ID, formatId)
            putExtra(DownloadService.EXTRA_EXTRACTOR_ARGS, info.extractorArgs)
            putExtra(DownloadService.EXTRA_INFO_JSON, info.infoJsonPath)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            requireContext().startForegroundService(serviceIntent)
        } else {
            requireContext().startService(serviceIntent)
        }
    }


    private fun resetDownloadUI() {
        viewModel.isDownloading = false
        isBusy = false
        currentProcessId = null
        if (view != null) {
            showSelectionModeUI()
        }

        val cancelIntent = Intent(requireContext(), DownloadService::class.java).apply {
            action = DownloadService.ACTION_CANCEL
        }
        requireContext().startService(cancelIntent)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        processingSwitch?.let(mainHandler::removeCallbacks)
        processingSwitch = null
        linkEditText.removeTextChangedListener(linkTextWatcher)
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Error unregistering network callback", e)
        }
        networkDialog?.dismiss()
        networkDialog = null
        mobileDataDialog?.dismiss()
        mobileDataDialog = null
        homeUiDisabled = false
    }
}
