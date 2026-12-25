package com.mazen.linky.util

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.core.content.res.ResourcesCompat
import com.mazen.linky.R
import java.util.concurrent.ConcurrentHashMap

/** أقل weight مسموح بيه في التطبيق كله */
private const val MIN_WEIGHT = 500

/** العب في الأرقام دي براحتك: wght (1..1000) / wdth (25..151) */
enum class TypeRole(val wght: Int, val wdth: Int, val bold: Boolean) {
    Display(1000, 151, true),   // عناوين الشاشات الكبيرة (>= 32sp)
    Heading(1000, 150, true),   // عناوين الديالوجات والكروت (>= 20sp)
    Title(750, 112, true),      // أسماء العناصر والأزرار (16-19sp)
    Body(500, 100, false),      // النصوص العادية (14-15sp)
    Label(580, 104, false)      // الصغير (<= 13sp)
}

private fun TextView.isArabicUi() = resources.configuration.locales[0].language == "ar"

private fun TextView.sizeSp() =
    textSize / (resources.displayMetrics.density * resources.configuration.fontScale)

private val flexCache = ConcurrentHashMap<Int, Typeface>()

/** بيبني Typeface بالـ variation مرة واحدة ويخزنه. آمن تنادي عليه من أي thread. */
@RequiresApi(Build.VERSION_CODES.O)
private fun flexTypeface(context: Context, wght: Int, wdth: Int, opsz: Int): Typeface? {
    val key = (wght shl 16) or (wdth shl 8) or opsz
    flexCache[key]?.let { return it }
    return try {
        val tv = TypedValue()
        context.resources.getValue(R.font.main, tv, true)
        Typeface.Builder(context.assets, tv.string.toString())
            .setFontVariationSettings("'wght' $wght, 'wdth' $wdth, 'ROND' 100, 'opsz' $opsz")
            .build()
    } catch (_: Exception) {
        null
    }?.also { flexCache[key] = it }
}

// Rubik: 300..900 | Baloo Bhaijaan 2: 400..800 | Readex Pro: 160..700
private const val AR_MIN_WGHT = MIN_WEIGHT   // 500 زي الإنجليزي
private const val AR_MAX_WGHT = 800

private val arCache = ConcurrentHashMap<Int, Typeface>()

private fun arabicTypeface(context: Context, wght: Int): Typeface? {
    val w = wght.coerceIn(AR_MIN_WGHT, AR_MAX_WGHT)
    arCache[w]?.let { return it }
    return try {
        val tv = TypedValue()
        context.resources.getValue(R.font.main_ar, tv, true)
        Typeface.Builder(context.assets, tv.string.toString())
            .setFontVariationSettings("'wght' $w")
            .build()
    } catch (_: Exception) {
        null
    }?.also { arCache[w] = it }
}

/** الأساس: Weight + Width + Roundness 100 + Optical size تلقائي حسب حجم الخط */
fun TextView.applyFlex(wght: Int, wdth: Int = 100, bold: Boolean = false) {
    if (isArabicUi()) {
        val w = wght.coerceIn(AR_MIN_WGHT, AR_MAX_WGHT)
        val tf = arabicTypeface(context, w)
        if (tf != null) {
            typeface = tf
        } else {
            typeface = ResourcesCompat.getFont(context, R.font.main_ar)
            fontVariationSettings = "'wght' $w"
        }
        return
    }
    val base = ResourcesCompat.getFont(context, R.font.main)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val w = wght.coerceIn(MIN_WEIGHT, 1000)
        val wd = wdth.coerceIn(25, 151)
        val opsz = sizeSp().coerceIn(6f, 144f).toInt()

        flexTypeface(context, w, wd, opsz)?.let {
            typeface = it
            return
        }

        // fallback للطريقة القديمة لو الـ Builder فشل
        typeface = base
        fontVariationSettings = "'wght' $w, 'wdth' $wd, 'ROND' 100, 'opsz' $opsz"
    } else {
        typeface = base
    }
}

/** بيسخّن الـ cache بالأحجام الشائعة (نادي عليه من thread خلفي) */
fun warmTypefaces(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val ctx = context.applicationContext
    for (role in TypeRole.values()) {
        for (sp in intArrayOf(12, 14, 16, 20, 24, 32)) {
            flexTypeface(
                ctx,
                role.wght.coerceIn(MIN_WEIGHT, 1000),
                role.wdth.coerceIn(25, 151),
                sp
            )
        }
    }
    for (w in intArrayOf(500, 580, 750, 1000)) arabicTypeface(ctx, w)
}


fun TextView.applyType(role: TypeRole) = applyFlex(role.wght, role.wdth, role.bold)

private fun TextView.roleBySize(): TypeRole {
    val sp = sizeSp()
    return when {
        this is EditText -> TypeRole.Body
        sp >= 32f -> TypeRole.Display
        sp >= 20f -> TypeRole.Heading
        this is Button || sp >= 16f -> TypeRole.Title
        sp >= 14f -> TypeRole.Body
        else -> TypeRole.Label
    }
}

/** بيمشي على كل الـ Views ويطبّق الدور المناسب حسب حجم الخط */
fun View.applyExpressiveType() {
    when (this) {
        is TextView -> applyType(roleBySize())
        is ViewGroup -> for (i in 0 until childCount) getChildAt(i).applyExpressiveType()
    }
}

/** للـ AlertDialog / MaterialAlertDialog */
fun AlertDialog.applyExpressiveType() {
    findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.applyType(TypeRole.Heading)
    (findViewById<TextView>(androidx.appcompat.R.id.message)
        ?: findViewById<TextView>(android.R.id.message))?.applyType(TypeRole.Body)
    getButton(AlertDialog.BUTTON_POSITIVE)?.applyType(TypeRole.Title)
    getButton(AlertDialog.BUTTON_NEGATIVE)?.applyType(TypeRole.Title)
    getButton(AlertDialog.BUTTON_NEUTRAL)?.applyType(TypeRole.Title)
}
