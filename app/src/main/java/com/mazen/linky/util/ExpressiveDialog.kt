package com.mazen.linky.util

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.mazen.linky.R

private fun Context.xdp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

/** The variable font breaks Arabic, so variations apply to other languages only. */
private fun Context.expFont(tv: TextView, wght: Int, wdth: Int = 100, bold: Boolean = false) {
    tv.applyFlex(wght, wdth, bold)
}

class ExpDialog(val dialog: Dialog, val positive: MaterialButton?, val negative: MaterialButton?)

fun Activity.showExpressiveDialog(
    title: String,
    message: String? = null,
    content: View? = null,
    positiveText: String? = null,
    negativeText: String? = null,
    destructive: Boolean = false,
    cancelable: Boolean = true,
    dismissOnPositive: Boolean = true,
    onNegative: (() -> Unit)? = null,
    onPositive: (() -> Unit)? = null
): ExpDialog {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setCancelable(cancelable)

    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(xdp(24), xdp(28), xdp(24), xdp(20))
    }

    fun addText(value: String, size: Float, colorRes: Int, bottom: Int, font: (TextView) -> Unit) {
        root.addView(TextView(this).apply {
            text = value
            textSize = size
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setTextColor(getColor(colorRes))
            font(this)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = xdp(bottom) }
        })
    }

    addText(title, 22f, R.color.onSurface, 12) { expFont(it, 1000, 150, bold = true) }
    if (message != null) {
        addText(message, 15f, R.color.onSurfaceVariant, 8) {
            it.setLineSpacing(0f, 1.25f)
            expFont(it, 500)
        }
    }
    if (content != null) root.addView(content)

    fun makeButton(label: String, bg: Int, fg: Int, onClick: () -> Unit) =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = label
            textSize = 15f
            expFont(this, 800)
            insetTop = 0
            insetBottom = 0
            elevation = 0f
            stateListAnimator = null
            cornerRadius = xdp(26)
            backgroundTintList = ColorStateList.valueOf(getColor(bg))
            setTextColor(getColor(fg))
            setOnClickListener { onClick() }
        }

    var btnPos: MaterialButton? = null
    var btnNeg: MaterialButton? = null

    if (positiveText != null || negativeText != null) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = xdp(16) }
        }
        if (negativeText != null) {
            btnNeg = makeButton(negativeText, R.color.surfaceContainerHighest, R.color.onSurface) {
                btnNeg?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onNegative?.invoke()
                dialog.dismiss()
            }
            row.addView(btnNeg, LinearLayout.LayoutParams(0, xdp(52), 1f).apply {
                if (positiveText != null) marginEnd = xdp(8)
            })
        }
        if (positiveText != null) {
            val bg = if (destructive) R.color.error else R.color.primary
            val fg = if (destructive) R.color.onError else R.color.onPrimary
            btnPos = makeButton(positiveText, bg, fg) {
                btnPos?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onPositive?.invoke()
                if (dismissOnPositive) dialog.dismiss()
            }
            row.addView(btnPos, LinearLayout.LayoutParams(0, xdp(52), 1f))
        }
        root.addView(row)
    }

    dialog.setContentView(ScrollView(this).apply { addView(root) })
    dialog.window?.apply {
        setBackgroundDrawable(
            InsetDrawable(
                GradientDrawable().apply {
                    cornerRadius = xdp(32).toFloat()
                    setColor(getColor(R.color.surfaceContainerHigh))
                },
                xdp(20), 0, xdp(20), 0
            )
        )
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    dialog.show()
    return ExpDialog(dialog, btnPos, btnNeg)
}

/** Filled, rounded text field to pass as dialog content. */
fun Context.expressiveInput(hintText: String): Pair<TextInputLayout, TextInputEditText> {
    val layout = TextInputLayout(this, null, com.google.android.material.R.attr.textInputFilledStyle).apply {
        hint = hintText
        val r = xdp(24).toFloat()
        setBoxCornerRadii(r, r, r, r)
        boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_FILLED
        boxBackgroundColor = getColor(R.color.surfaceContainerHighest)
        boxStrokeWidth = 0
        boxStrokeWidthFocused = 0
        defaultHintTextColor = ColorStateList.valueOf(getColor(R.color.onSurfaceVariant))
        typeface = ResourcesCompat.getFont(context, R.font.main)
    }
    val input = TextInputEditText(layout.context).apply {
        setTextColor(getColor(R.color.onSurface))
        expFont(this, 500)
    }
    layout.addView(input)
    return layout to input
}
