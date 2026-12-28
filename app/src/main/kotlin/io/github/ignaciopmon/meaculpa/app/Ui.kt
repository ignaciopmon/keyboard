package io.github.ignaciopmon.meaculpa.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import io.github.ignaciopmon.meaculpa.ime.Fonts
import io.github.ignaciopmon.meaculpa.ime.Palette
import io.github.ignaciopmon.meaculpa.ime.alpha
import io.github.ignaciopmon.meaculpa.ime.mix

/** Las cuatro piezas con las que se montan las pantallas, con los colores del teclado. */
class Ui(val context: Context, val palette: Palette) {
    private val density = context.resources.displayMetrics.density
    fun dp(value: Number) = (value.toFloat() * density).toInt()

    fun text(value: CharSequence, size: Float, color: Int = palette.text, medium: Boolean = false) = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        typeface = Fonts.of(context).let { if (medium) it.medium else it.regular }
        setLineSpacing(0f, 1.12f)
    }

    fun column(padding: Int = 0) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    }

    fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun rounded(color: Int, radius: Number) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat() * density
    }

    fun pressable(color: Int, ink: Int, radius: Number) =
        RippleDrawable(ColorStateList.valueOf(alpha(ink, 0.16f)), rounded(color, radius), rounded(-1, radius))

    fun paintButton(button: TextView, primary: Boolean) {
        val ink = if (primary) palette.onAccent else palette.text
        button.setTextColor(ink)
        button.background = pressable(if (primary) palette.accent else palette.key, ink, 16)
    }

    fun button(label: String, primary: Boolean, onClick: () -> Unit) = text(label, 16f, medium = true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(52)
        setPadding(dp(20), dp(12), dp(20), dp(12))
        paintButton(this, primary)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    fun heading(value: Int) = text(context.getString(value), 14f, palette.accent, medium = true).apply {
        setPadding(dp(4), dp(28), dp(4), dp(8))
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private val switches = ArrayList<Pair<Switch, () -> Boolean>>()

    /** Vuelve a leer lo que marca cada interruptor: desde el teclado también se cambian. */
    fun readToggles() = switches.forEach { (switch, value) -> switch.isChecked = value() }

    @SuppressLint("UseSwitchCompatOrMaterialCode")
    fun toggle(title: String, detail: String?, value: () -> Boolean, onChange: (Boolean) -> Unit): View {
        val switch = Switch(context).apply {
            switches += this to value
            isChecked = value()
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(palette.accent, palette.muted))
            trackTintList = ColorStateList(states, intArrayOf(alpha(palette.accent, 0.55f), alpha(palette.muted, 0.45f)))
            isClickable = false
            background = null
            contentDescription = title
        }
        return row().apply {
            minimumHeight = dp(56)
            setPadding(dp(16), dp(10), dp(12), dp(10))
            background = pressable(0, palette.text, 0)
            addView(column().apply {
                addView(text(title, 16f))
                if (detail != null) addView(text(detail, 13.5f, palette.muted).apply { setPadding(0, dp(2), dp(12), 0) })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(switch)
            setOnClickListener { switch.isChecked = !switch.isChecked; onChange(switch.isChecked) }
        }
    }

    /** Opciones excluyentes en una sola fila. */
    fun segments(options: List<String>, selected: Int, onChange: (Int) -> Unit): View = row().apply {
        background = rounded(palette.special, 14)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        options.forEachIndexed { i, name ->
            val on = i == selected
            addView(text(name, 14.5f, if (on) palette.onAccent else palette.text, on).apply {
                gravity = Gravity.CENTER
                minHeight = dp(44)
                background = pressable(if (on) palette.accent else 0, palette.text, 11)
                isSelected = on
                setOnClickListener { if (!on) onChange(i) }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
    }

    private val cardColor = mix(palette.background, palette.key, 0.55f)

    /** Un trozo de tarjeta de los que van apilados: solo se redondean las puntas. */
    fun slice(first: Boolean, last: Boolean) = rounded(cardColor, 0).apply {
        val top = if (first) 20 * density else 0f
        val bottom = if (last) 20 * density else 0f
        cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
    }

    fun card(vararg children: View) = column().apply {
        background = rounded(cardColor, 20)
        clipToOutline = true
        children.forEach { addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
    }

    companion object {
        /**
         * ¿Está el móvil (no la ventana de la app) apaisado? De eso depende qué teclado sale, y
         * cada postura aprende por separado.
         */
        @Suppress("DEPRECATION")
        fun isLandscape(activity: Activity): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                return activity.windowManager.maximumWindowMetrics.bounds.let { it.width() > it.height() }
            }
            val size = android.graphics.Point()
            activity.windowManager.defaultDisplay.getRealSize(size)
            return size.x > size.y
        }

        /** Dibuja bajo las barras del sistema y deja a [content] el hueco justo. */
        @Suppress("DEPRECATION")
        fun edgeToEdge(activity: Activity, content: View, palette: Palette) {
            val window = activity.window
            window.decorView.setBackgroundColor(palette.background)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.setDecorFitsSystemWindows(false)
                window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
                val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.decorView.post { window.insetsController?.setSystemBarsAppearance(if (palette.dark) 0 else light, light) }
            } else {
                var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                if (!palette.dark) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                window.decorView.systemUiVisibility = flags
            }
            content.setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                    view.setPadding(i.left, i.top, i.right, i.bottom)
                } else {
                    view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                }
                insets
            }
        }

        fun params(top: Int = 0, width: Int = MATCH_PARENT, height: Int = WRAP_CONTENT) =
            LinearLayout.LayoutParams(width, height).apply { topMargin = top }

        fun ViewGroup.add(view: View, top: Int = 0) = addView(view, params(top))
    }
}
