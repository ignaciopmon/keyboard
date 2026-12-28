package io.github.ignaciopmon.meaculpa.ime

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import io.github.ignaciopmon.meaculpa.core.KeyLayout
import io.github.ignaciopmon.meaculpa.core.Letters
import io.github.ignaciopmon.meaculpa.core.Source
import io.github.ignaciopmon.meaculpa.core.TouchModel
import io.github.ignaciopmon.meaculpa.core.Trail
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import kotlin.math.hypot

/** Un lector de mentira: de unas pocas palabras, la que va por donde ha ido el dedo. */
class FakeGlide(private vararg val words: String) : GlideEngine() {
    /** Cada lectura a medias, y cuántos puntos llevaba. */
    val peeks = ArrayList<Int>()
    val taught = ArrayList<String>()
    var created = 0

    override fun reader(layout: KeyLayout, sources: List<Source>, strokes: TouchModel, unwanted: Set<String>): (Trail, Int, Boolean) -> List<String> {
        created++
        return { trail, max, live ->
            if (live) peeks += trail.size
            val near = words.filter { it !in unwanted }.map { it to distance(trail, it, layout, live) }.sortedBy { it.second }
            if (near[0].second > 0.7f) emptyList() else near.filter { it.second < 1.8f }.take(max).map { it.first }
        }
    }

    override fun teach(trail: Trail, word: String, layout: KeyLayout, strokes: TouchModel) {
        taught += word
        val key = layout.keyFor(word[0])!!
        strokes.learn(key, trail.x[0], trail.y[0], 1f)
    }

    /** Lo que se separan de media el trazo y la línea que une las letras, recorridos a la par. */
    private fun distance(trail: Trail, word: String, layout: KeyLayout, live: Boolean): Float {
        val keys = Letters.fold(word.lowercase()).map { layout.keyFor(it)!! }
        val ideal = Trail().apply { for (k in keys) add(k.cx, k.cy, 0) }
        val to = if (live) minOf(trail.length, ideal.length) else ideal.length
        return (0..STEPS).map { i ->
            val (ax, ay) = trail.along(trail.length * i / STEPS)
            val (bx, by) = ideal.along(to * i / STEPS)
            hypot(ax - bx, ay - by)
        }.average().toFloat()
    }

    private fun Trail.along(way: Float): Pair<Float, Float> {
        var left = way
        for (i in 1 until size) {
            val step = hypot(x[i] - x[i - 1], y[i] - y[i - 1])
            if (left <= step && step > 0) return x[i - 1] + (x[i] - x[i - 1]) * left / step to y[i - 1] + (y[i] - y[i - 1]) * left / step
            left -= step
        }
        return x[size - 1] to y[size - 1]
    }

    private companion object { const val STEPS = 24 }
}

/** Dedos de verdad sobre las teclas: mandan los mismos avisos que Android, con sus puntos atrasados. */
class Fingers(private val view: () -> KeyboardView) {
    private val down = LinkedHashMap<Int, Pair<Float, Float>>()
    private val unit get() = view().painter.unitX

    fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** El centro de una tecla, desviado [dx] y [dy] teclas. */
    fun at(id: String, dx: Float = 0f, dy: Float = 0f): Pair<Float, Float> {
        val key = view().painter.keys.first { it.key.id == when (id) { " " -> "space"; "<" -> "backspace"; else -> id } }
        return key.cx + dx * unit to key.cy + dy * unit
    }

    private fun send(action: Int, middle: List<Pair<Float, Float>> = emptyList(), finger: Int = 0) {
        val ids = down.keys.toIntArray()
        val properties = Array(ids.size) { i -> MotionEvent.PointerProperties().also { it.id = ids[i]; it.toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun coords(moved: Pair<Float, Float>?) = Array(ids.size) { i ->
            val p = moved?.takeIf { ids[i] == finger } ?: down.getValue(ids[i])
            MotionEvent.PointerCoords().also { it.x = p.first; it.y = p.second; it.pressure = 1f; it.size = 1f }
        }
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now - 4L * middle.size, action, ids.size, properties, coords(middle.firstOrNull()), 0, 0, 1f, 1f, 0, 0, 0, 0)
        for (i in 1..middle.size) event.addBatch(now - 4L * (middle.size - i), coords(middle.getOrNull(i)), 0)
        view().dispatchTouchEvent(event)
        event.recycle()
    }

    private fun code(action: Int, finger: Int) = action or (down.keys.indexOf(finger) shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

    fun press(p: Pair<Float, Float>, finger: Int = 0) {
        val first = down.isEmpty()
        down[finger] = p
        send(if (first) MotionEvent.ACTION_DOWN else code(MotionEvent.ACTION_POINTER_DOWN, finger))
    }

    /** Lleva el dedo hasta [to] en línea recta, a [speed] teclas por segundo y con un aviso cada 8 ms. */
    fun move(to: Pair<Float, Float>, finger: Int = 0, speed: Float = 14f) {
        val from = down.getValue(finger)
        val length = hypot(to.first - from.first, to.second - from.second) / unit
        val steps = maxOf(1, (length / speed * 1000 / 8).toInt())
        fun point(t: Float) = from.first + (to.first - from.first) * t to from.second + (to.second - from.second) * t
        for (i in 1..steps) {
            pass(8)
            down[finger] = point(i / steps.toFloat())
            send(MotionEvent.ACTION_MOVE, listOf(point((i - 0.5f) / steps)), finger)
        }
    }

    fun lift(finger: Int = 0) {
        send(if (down.size == 1) MotionEvent.ACTION_UP else code(MotionEvent.ACTION_POINTER_UP, finger))
        down.remove(finger)
    }

    fun cancel() { send(MotionEvent.ACTION_CANCEL); down.clear() }

    /** La vista que tenía los dedos encima ya no está. */
    fun gone() = down.clear()

    /** Escribe [word] sin levantar el dedo; con [lift] a false, lo deja en la última letra. */
    fun slide(word: String, finger: Int = 0, lift: Boolean = true, speed: Float = 14f) {
        val keys = Letters.fold(word).map { at(it.toString()) }
        press(keys[0], finger)
        for (p in keys.drop(1)) move(p, finger, speed)
        if (lift) { lift(finger); pass(40) }
    }

    /** Repite el trazo de alguien, que va en teclas, a su ritmo. */
    fun follow(trail: Trail) {
        fun point(i: Int) = view().painter.toPxX(trail.x[i]) to view().painter.toPxY(trail.y[i])
        press(point(0))
        for (i in 1 until trail.size) {
            pass(maxOf(0, trail.at[i] - trail.at[i - 1]).toLong())
            down[0] = point(i)
            send(MotionEvent.ACTION_MOVE)
        }
        lift()
    }

    fun tap(text: String, hold: Long = 20, gap: Long = 80) {
        for (c in text) { press(at(c.toString())); pass(hold); lift(); pass(gap) }
    }
}
