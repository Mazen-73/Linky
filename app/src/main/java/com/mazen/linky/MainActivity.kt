package com.mazen.linky

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.google.android.material.color.MaterialColors
import com.google.android.material.transition.MaterialSharedAxis
import com.mazen.linky.service.DownloadService
import com.mazen.linky.ui.ExpressiveBottomNav
import com.mazen.linky.ui.downloads.DownloadsFragment
import com.mazen.linky.ui.home.HomeFragment
import com.mazen.linky.ui.home.HomeViewModel
import com.mazen.linky.ui.settings.SettingsFragment
import com.mazen.linky.util.applyExpressiveType
import com.mazen.linky.util.showExpressiveDialog

class MainActivity : AppCompatActivity() {

    companion object {
        private const val KEY_SELECTED_TAB = "selected_tab"
        private const val KEY_NOTIF_DENY_COUNT = "notification_deny_count"
        private const val REQ_NOTIFICATION_PERMISSION = 101
    }

    private lateinit var bottomNav: ExpressiveBottomNav
    private var selectedTab = 0

    private var homeFragment: Fragment = HomeFragment()
    private var downloadsFragment: Fragment = DownloadsFragment()
    private var settingsFragment: Fragment = SettingsFragment()
    private var shownTab = -1
    private val homeViewModel: HomeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(
                    fm: FragmentManager,
                    f: Fragment,
                    v: View,
                    savedInstanceState: Bundle?
                ) {
                    val t = android.os.SystemClock.uptimeMillis()
                    v.applyExpressiveType()
                    android.util.Log.d(
                        "FONT",
                        "${f.javaClass.simpleName}: ${android.os.SystemClock.uptimeMillis() - t}ms"
                    )
                }
            }, false
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        selectedTab = savedInstanceState?.getInt(KEY_SELECTED_TAB, 0) ?: 0

        if (savedInstanceState != null) {
            supportFragmentManager.findFragmentByTag("tab_0")?.let { homeFragment = it }
            supportFragmentManager.findFragmentByTag("tab_1")?.let { downloadsFragment = it }
            supportFragmentManager.findFragmentByTag("tab_2")?.let { settingsFragment = it }
            shownTab = selectedTab
        } else {
            checkNotificationPermissionWithLimit()
        }

        bottomNav = findViewById(R.id.bottomNav)
        bottomNav.setTabs(
            listOf(
                ExpressiveBottomNav.Tab(R.drawable.ic_home, getString(R.string.nav_home)),
                ExpressiveBottomNav.Tab(R.drawable.ic_download, getString(R.string.nav_downloads)),
                ExpressiveBottomNav.Tab(R.drawable.ic_settings, getString(R.string.nav_settings))
            ),
            initiallySelected = selectedTab
        )

        if (savedInstanceState == null) {
            showFragmentForTab(selectedTab)
        }

        bottomNav.onTabSelected = { index ->
            selectedTab = index
            showFragmentForTab(index)
        }

        handleOpenTabIntent(intent)
        if (savedInstanceState == null) handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenTabIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleOpenTabIntent(intent: Intent?) {
        if (intent?.getIntExtra(DownloadService.EXTRA_OPEN_TAB, -1) == DownloadService.TAB_DOWNLOADS) {
            intent.removeExtra(DownloadService.EXTRA_OPEN_TAB)
            bottomNav.selectTab(1, animate = true)
        }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        // Don't replay an old share when reopened from Recents
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return

        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()
        intent.removeExtra(Intent.EXTRA_TEXT)
        if (text.isNullOrEmpty()) return

        // Keep only the link if the text also has a title
        val link = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
            .find(text)?.value?.trimEnd('.', ',', ')', '"', '\'') ?: text

        homeViewModel.setSharedLink(link)
        bottomNav.selectTab(0, animate = true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_SELECTED_TAB, selectedTab)
    }

    private fun showFragmentForTab(index: Int) {
        if (index == shownTab) return
        val previousTab = shownTab
        shownTab = index
        val forward = index > previousTab
        val animate = previousTab != -1
        when (index) {
            1 -> showFragment(downloadsFragment, "tab_1", forward, animate)
            2 -> showFragment(settingsFragment, "tab_2", forward, animate)
            else -> showFragment(homeFragment, "tab_0", forward, animate)
        }
    }

    private fun showFragment(fragment: Fragment, tag: String, forward: Boolean, animate: Boolean) {
        // Shared-axis X: الشاشة الجديدة تدخل من اتجاه الـ tab، والقديمة تطلع عكسه
        // (بيتعامل مع RTL تلقائيًا، فمناسب للعربي)
        val current = supportFragmentManager.findFragmentById(R.id.fragmentContainer)
        if (animate && current != null && current !== fragment) {
            current.exitTransition = MaterialSharedAxis(MaterialSharedAxis.X, forward)
            fragment.enterTransition = MaterialSharedAxis(MaterialSharedAxis.X, forward)
        }
        supportFragmentManager.beginTransaction()
            .setReorderingAllowed(true)
            .replace(R.id.fragmentContainer, fragment, tag)
            .commitAllowingStateLoss()
    }

    fun goToDownloadsTab() {
        bottomNav.selectTab(1, animate = true)
    }

    // --- أذونات الإشعارات والـ Dialogs ---

    private fun checkNotificationPermissionWithLimit() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return

        val prefs = getPreferences(Context.MODE_PRIVATE)
        when (prefs.getInt(KEY_NOTIF_DENY_COUNT, 0)) {
            in 3..Int.MAX_VALUE -> Unit
            2 -> {
                prefs.edit().putInt(KEY_NOTIF_DENY_COUNT, 3).apply()
                showSettingsDialog()
            }
            else -> showEducationalNotificationDialog()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIFICATION_PERMISSION &&
            grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            val prefs = getPreferences(Context.MODE_PRIVATE)
            val currentCount = prefs.getInt(KEY_NOTIF_DENY_COUNT, 0)
            prefs.edit().putInt(KEY_NOTIF_DENY_COUNT, currentCount + 1).apply()
        }
    }

    private fun showEducationalNotificationDialog() {
        showExpressiveDialog(
            title = getString(R.string.notif_dialog_title),
            message = getString(R.string.notif_dialog_message),
            positiveText = getString(R.string.btn_agree),
            negativeText = getString(R.string.btn_not_now),
            cancelable = false,
            onPositive = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATION_PERMISSION)
                }
            },
            onNegative = {
                val prefs = getPreferences(Context.MODE_PRIVATE)
                prefs.edit().putInt(KEY_NOTIF_DENY_COUNT, prefs.getInt(KEY_NOTIF_DENY_COUNT, 0) + 1).apply()
            }
        )
    }

    private fun showSettingsDialog() {
        showExpressiveDialog(
            title = getString(R.string.settings_dialog_title),
            message = getString(R.string.settings_dialog_message),
            positiveText = getString(R.string.btn_open_settings),
            negativeText = getString(R.string.btn_cancel),
            cancelable = false,
            onPositive = {
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                })
            }
        )
    }

    // دالة إنشاء عنوان مخصص مع تطبيق الخط الحجم المطلوب
    private fun createCustomTitle(titleText: String, spSize: Float = 24f): TextView {
        return TextView(this).apply {
            text = titleText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, spSize)

            // غير R.font.your_font_name باسم ملف الخط عندك في res/font
            val customFont = ResourcesCompat.getFont(context, R.font.main)
            typeface = customFont ?: Typeface.DEFAULT_BOLD
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))

            val paddingInPx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 24f, resources.displayMetrics
            ).toInt()
            setPadding(paddingInPx, paddingInPx, paddingInPx, 0)
        }
    }
}
