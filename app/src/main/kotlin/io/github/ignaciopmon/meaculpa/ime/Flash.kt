package io.github.ignaciopmon.meaculpa.ime

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.max

/**
 * Algo que se enciende encima de las teclas al tocarlas y se apaga solo. Cada uno está siempre puesto en una vista
 * suya, que se mueve y se transparenta: colocarla con layout o esconderla con visibility haría repintar el teclado.
 */
abstract class Flash(context: Context, private val stay: Long, private val fade: Long) : View(context) {
    private var since = 0L
    private val out = ObjectAnimator.ofFloat(this, ALPHA, 1f, 0f).setDuration(fade)
    private val leaving = Runnable { out.start() }

    /** Todavía se está pulsando lo que enseña. */
    var on = false
        private set
    /** Se ve, aunque sea ya apagándose. */
    val lit get() = alpha > 0f

    init {
        alpha = 0f
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        hasten()
    }

    fun show() {
        stop()
        since = SystemClock.uptimeMillis()
        on = true
        alpha = 1f
    }

    /** Se ha soltado. Un toque suele durar menos de lo que hace falta para verlo: se queda un poco más. */
    fun leave() {
        if (!on) return
        on = false
        postDelayed(leaving, max(LINGER_MS, since + stay - SystemClock.uptimeMillis()))
    }

    fun hide() {
        stop()
        on = false
        alpha = 0f
    }

    private fun stop() {
        removeCallbacks(leaving)
        out.cancel()
    }

    // Son una forma y su texto: transparentarlos por separado no se nota y ahorra una capa en cada fotograma.
    override fun hasOverlappingRendering() = false

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        hide()
    }

    abstract override fun onDraw(canvas: Canvas)

    private companion object { const val LINGER_MS = 30L }
}

/**
 * Pide la frecuencia alta de la pantalla mientras esta vista se mueva: desde Android 15 cada una vota por lo suyo, y
 * a los teclados el sistema los deja en 60 Hz aunque se estén tocando. Quieta no vota ni gasta.
 */
fun View.hasten() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
}

/** Lo que tardan en entrar los paneles, y con qué curva: arrancan deprisa y se posan. */
const val ENTER_MS = 150L
/** Lo que ya se ve de lo que entra en su primer fotograma: desde cero habría un parpadeo en blanco y se vería más tarde. */
const val GLIMPSE = 0.25f
val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
