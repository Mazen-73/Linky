package com.mazen.linky.ui.settings

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.os.LocaleListCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.mazen.linky.CheckUpdateActivity
import com.mazen.linky.R
import com.mazen.linky.util.applyExpressiveType
import com.mazen.linky.util.applyFlex
import com.mazen.linky.util.dp
import com.mazen.linky.util.expressivePress
import com.mazen.linky.util.springIn
import com.mazen.linky.util.springShake
import com.mazen.linky.util.staggerIn
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

class SettingsFragment : Fragment(R.layout.fragment_settings) {

    private var activeBottomSheet: BottomSheetDialog? = null

    private class ExpSheet(val view: View, val container: FrameLayout, val btnConfirm: MaterialButton)

    private val prefs
        get() = requireContext().getSharedPreferences("LinkyPrefs", Context.MODE_PRIVATE)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val t0 = android.os.SystemClock.uptimeMillis()
        view.doOnPreDraw {
            android.util.Log.d("ST", "settings first draw = ${android.os.SystemClock.uptimeMillis() - t0}ms")
        }

        // المحتوى يبدأ تحت الـ header المثبّت (زي Downloads)
        val title = view.findViewById<View>(R.id.tvSettingsTitle)
        val scroll = view.findViewById<View>(R.id.settingsScroll)
        title.doOnLayout {
            scroll.post {
                scroll.updatePadding(top = (it.height + it.dp(8f)).toInt())
            }
        }

        listOf(R.id.tvSettingsTitle, R.id.mainListContainer, R.id.btnChangeLog)
            .forEachIndexed { index, id ->
                view.findViewById<View>(id)?.let {
                    it.springIn(fromScale = 0.96f, fromTranslationY = it.dp(28f), delay = 60L + index * 60L)
                }
            }

        bindCard(view, R.id.cardLanguage) { showLanguageBottomSheet() }
        bindCard(view, R.id.cardTheme) { showThemeBottomSheet() }
        bindCard(view, R.id.cardUpdate) { openUpdateScreen() }
        bindCard(view, R.id.cardFeedback, HapticFeedbackConstants.CONFIRM) { showFeedbackBottomSheet() }
        bindCard(view, R.id.btnAbout) { showAboutDialog() }
        bindCard(view, R.id.cardShare, HapticFeedbackConstants.CONFIRM) { shareApp() }
    }

    override fun onDestroyView() {
        activeBottomSheet?.dismiss()
        activeBottomSheet = null
        super.onDestroyView()
    }

    private fun bindCard(
        root: View,
        id: Int,
        haptic: Int = HapticFeedbackConstants.VIRTUAL_KEY,
        onClick: () -> Unit
    ) {
        root.findViewById<View>(id)?.apply {
            expressivePress(0.97f)
            setOnClickListener {
                it.performHapticFeedback(haptic)
                onClick()
            }
        }
    }

    // ═══════════════ M3 EXPRESSIVE HELPERS ═══════════════

    private fun xdp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun color(id: Int): Int = requireContext().getColor(id)

    private val isArabic: Boolean
        get() = resources.configuration.locales[0].language == "ar"

    private fun expFont(tv: TextView, wght: Int = 700, wdth: Int = 100, bold: Boolean = false) {
        tv.applyFlex(wght, wdth, bold)
    }

    private fun newExpressiveSheet(title: String, confirmText: String?): ExpSheet {
        activeBottomSheet?.dismiss()
        activeBottomSheet = BottomSheetDialog(requireContext(), R.style.AppBottomSheetDialogTheme)
        val view = layoutInflater.inflate(R.layout.layout_bottom_sheet_base, null)

        view.findViewById<TextView>(R.id.sheetTitle).apply {
            text = title
            textSize = 24f
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setTextColor(color(R.color.onSurface))
            expFont(this, 1000, 150, bold = true)
            layoutParams = layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
        }

        val container = view.findViewById<FrameLayout>(R.id.container)
        val btnConfirm = view.findViewById<MaterialButton>(R.id.btnConfirm)
        if (confirmText == null) {
            btnConfirm.visibility = View.GONE
        } else {
            btnConfirm.text = confirmText
            expFont(btnConfirm, 1000, 150, bold = true)
            btnConfirm.cornerRadius = xdp(28)
        }
        return ExpSheet(view, container, btnConfirm)
    }

    private fun showExpressiveSheet(sheet: ExpSheet) {
        activeBottomSheet?.apply {
            setContentView(sheet.view)
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.skipCollapsed = true
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            show()
        }
    }

    private fun dismissSheet() {
        activeBottomSheet?.dismiss()
        activeBottomSheet = null
    }

    private fun buildChoiceRow(
        label: String,
        selected: Boolean,
        iconRes: Int? = null,
        onClick: () -> Unit
    ): View {
        val context = requireContext()
        val bg = color(if (selected) R.color.primaryContainer else R.color.surfaceContainerHighest)
        val fg = color(if (selected) R.color.onPrimaryContainer else R.color.onSurface)

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(xdp(20), xdp(16), xdp(20), xdp(16))
        }
        if (iconRes != null) {
            row.addView(ImageView(context).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(fg)
                layoutParams = LinearLayout.LayoutParams(xdp(24), xdp(24)).apply { marginEnd = xdp(16) }
            })
        }
        row.addView(TextView(context).apply {
            text = label
            textSize = 16f
            setTextColor(fg)
            expFont(this, if (selected) 900 else 600)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_check)
            imageTintList = ColorStateList.valueOf(fg)
            visibility = if (selected) View.VISIBLE else View.INVISIBLE
            layoutParams = LinearLayout.LayoutParams(xdp(22), xdp(22))
        })

        return MaterialCardView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, xdp(4), 0, xdp(4)) }
            radius = xdp(30).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(bg)
            isClickable = true
            isFocusable = true
            expressivePress(0.97f)
            addView(row)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                onClick()
            }
        }
    }

    private fun choiceColumn(): LinearLayout = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(xdp(16), xdp(8), xdp(16), xdp(16))
    }

    private fun LinearLayout.animateRows() {
        (0 until childCount).map { getChildAt(it) }.staggerIn(baseDelay = 120L)
    }

    // ═══════════════ BOTTOM SHEETS ═══════════════

    private fun showLanguageBottomSheet() {
        val sheet = newExpressiveSheet(getString(R.string.app_language), null)

        val locales = AppCompatDelegate.getApplicationLocales()
        val currentTag = if (locales.isEmpty) "system" else locales[0]?.language
        val languages = listOf(
            getString(R.string.lang_system) to "system",
            getString(R.string.lang_arabic) to "ar",
            getString(R.string.lang_english) to "en"
        )

        val column = choiceColumn()
        languages.forEach { (name, code) ->
            column.addView(buildChoiceRow(name, currentTag == code) {
                dismissSheet()
                AppCompatDelegate.setApplicationLocales(
                    if (code == "system") LocaleListCompat.getEmptyLocaleList()
                    else LocaleListCompat.forLanguageTags(code)
                )
            })
        }
        sheet.container.addView(column)
        column.animateRows()
        showExpressiveSheet(sheet)
    }

    private fun showThemeBottomSheet() {
        val sheet = newExpressiveSheet(getString(R.string.theme_title), null)

        val currentTheme = prefs.getInt("theme_mode", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        val options = listOf(
            Triple(getString(R.string.theme_light), AppCompatDelegate.MODE_NIGHT_NO, R.drawable.ic_light_mode),
            Triple(getString(R.string.theme_dark), AppCompatDelegate.MODE_NIGHT_YES, R.drawable.ic_dark_mode),
            Triple(getString(R.string.theme_system), AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, R.drawable.ic_system)
        )

        val column = choiceColumn()
        options.forEach { (name, mode, iconRes) ->
            column.addView(buildChoiceRow(name, mode == currentTheme, iconRes) {
                dismissSheet()
                updateTheme(mode)
            })
        }
        sheet.container.addView(column)
        column.animateRows()
        showExpressiveSheet(sheet)
    }

    private fun updateTheme(mode: Int) {
        prefs.edit().putInt("theme_mode", mode).apply()
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    private fun showFeedbackBottomSheet() {
        val context = requireContext()
        val sheet = newExpressiveSheet(
            getString(R.string.feedback_title), getString(R.string.feedback_btn_send)
        )

        val til = TextInputLayout(context, null, com.google.android.material.R.attr.textInputFilledStyle).apply {
            hint = getString(R.string.feedback_hint)
            val r = xdp(24).toFloat()
            setBoxCornerRadii(r, r, r, r)
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_FILLED
            boxBackgroundColor = color(R.color.surfaceContainerHighest)
            boxStrokeWidth = 0
            boxStrokeWidthFocused = 0
            defaultHintTextColor = ColorStateList.valueOf(color(R.color.onSurfaceVariant))
            typeface = ResourcesCompat.getFont(context, R.font.main)
        }
        val input = TextInputEditText(til.context).apply {
            minLines = 4
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            setTextColor(color(R.color.onSurface))
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
            expFont(this, 500)
        }
        til.addView(input)

        sheet.container.addView(LinearLayout(context).apply {
            setPadding(xdp(16), xdp(8), xdp(16), xdp(8))
            addView(til, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        })

        sheet.btnConfirm.setOnClickListener {
            val message = input.text.toString().trim()
            if (message.isEmpty()) {
                til.error = getString(R.string.feedback_empty_error)
                til.springShake()
                input.performHapticFeedback(HapticFeedbackConstants.REJECT)
            } else {
                it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                dismissSheet()
                sendEmail(message)
            }
        }
        showExpressiveSheet(sheet)
    }

    private fun showAboutDialog() {
        activeBottomSheet?.dismiss()
        activeBottomSheet = BottomSheetDialog(requireContext(), R.style.AppBottomSheetDialogTheme)
        val view = layoutInflater.inflate(R.layout.about, null)

        view.applyExpressiveType()

        view.findViewById<MaterialCardView>(R.id.btnGithubLarge).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Mazen-73")))
            } catch (e: Exception) {
                Toast.makeText(requireContext(), getString(R.string.error_cant_open_link), Toast.LENGTH_SHORT).show()
            }
        }

        view.findViewById<MaterialCardView>(R.id.btnWebsiteLarge).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://mazen-73.github.io/Website/")))
            } catch (e: Exception) {
                Toast.makeText(requireContext(), getString(R.string.error_cant_open_link), Toast.LENGTH_SHORT).show()
            }
        }

        activeBottomSheet?.apply {
            setContentView(view)
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.skipCollapsed = true
            show()
        }
    }


    // ═══════════════ ACTIONS ═══════════════

    private fun openUpdateScreen() {
        startActivity(
            Intent(requireContext(), CheckUpdateActivity::class.java),
            ActivityOptions.makeSceneTransitionAnimation(requireActivity()).toBundle()
        )
    }

    private fun sendEmail(userMessage: String) {
        val context = requireContext()

        val userName = prefs.getString("user_name", "")?.trim().orEmpty()
            .ifEmpty { getString(R.string.feedback_default_user) }
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (e: Exception) {
            null
        } ?: getString(R.string.feedback_app_version_unknown)

        val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        actManager.getMemoryInfo(memInfo)
        val totalRam = String.format(Locale.US, "%.2f", memInfo.totalMem / (1024.0 * 1024.0 * 1024.0))

        val body = "User Message: $userMessage\n\nUsername: $userName\nApp Version: $version\n" +
                "Manufacturer: ${Build.MANUFACTURER}\nModel: ${Build.MODEL}\n" +
                "Android: ${Build.VERSION.RELEASE}\nRAM: $totalRam GB"

        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
            putExtra(Intent.EXTRA_EMAIL, arrayOf("mazenabdelhay73@gmail.com"))
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.feedback_email_subject))
            putExtra(Intent.EXTRA_TEXT, body)
        }
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.feedback_btn_send)))
        } catch (e: Exception) {
            Toast.makeText(context, getString(R.string.feedback_no_email_app), Toast.LENGTH_LONG).show()
        }
    }

    private fun shareApp() {
        val context = requireContext()
        val apkDirectLink = "https://github.com/Mazen-73/linky/releases/latest/download/Linky.apk"

        val message = getString(R.string.share_app_message, apkDirectLink)
        val subject = getString(R.string.share_app_subject)
        val chooserTitle = getString(R.string.share_via)
        val imageRes = if (isArabic) R.drawable.app_banner_ar else R.drawable.app_banner_en

        try {
            val folder = File(context.externalCacheDir, "images").apply { if (!exists()) mkdirs() }
            val file = File(folder, "share_image.png")
            FileOutputStream(file).use { stream ->
                BitmapFactory.decodeResource(resources, imageRes)
                    .compress(Bitmap.CompressFormat.PNG, 100, stream)
            }

            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, message)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, chooserTitle).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: Exception) {
            e.printStackTrace()
            val fallback = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, message)
            }
            startActivity(Intent.createChooser(fallback, chooserTitle))
        }
    }
}
