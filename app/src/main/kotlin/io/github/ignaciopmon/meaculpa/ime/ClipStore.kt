package io.github.ignaciopmon.meaculpa.ime

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.util.AtomicFile
import android.util.Log
import io.github.ignaciopmon.meaculpa.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.min

/** Un recorte guardado; [at] es cuándo se copió. */
data class Clip(val text: String, val at: Long, val pinned: Boolean = false)

/** Lo último que se ha copiado. Sin [text] si es sensible: no se lee hasta que se pega. */
class Copied(val text: String?, val at: Long)

/**
 * El historial del portapapeles. Vive en el móvil, en el almacenamiento que solo se abre al
 * desbloquearlo; lo no fijado se borra a la hora de copiarlo.
 */
class ClipStore(private val context: Context, private val desk: Desk, private val now: () -> Long = System::currentTimeMillis) {
    private val system = context.getSystemService(ClipboardManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    internal val file get() = File(context.filesDir, "clips.json")

    /** Lo más nuevo, primero. */
    var clips: List<Clip> = emptyList()
        private set
    val recent get() = clips.filter { !it.pinned }
    val pinned get() = clips.filter { it.pinned }
    var copied: Copied? = null
        private set

    private var ready = false
    private var loading = false
    /** Hora de la última copia ya vista, se guardara o no: así lo borrado o lo copiado en incógnito no vuelve. */
    private var seen = 0L
    private val listeners = LinkedHashSet<() -> Unit>()

    private val onCopy = ClipboardManager.OnPrimaryClipChangedListener { look() }
    private val expire = Runnable { prune() }

    fun start() {
        system.addPrimaryClipChangedListener(onCopy)
        load()
    }

    fun stop() {
        system.removePrimaryClipChangedListener(onCopy)
        main.removeCallbacks(expire)
        loading = false
    }

    /** Avisa (en el hilo principal) cuando cambia el historial o se copia algo. */
    fun observe(listener: () -> Unit) { listeners += listener }
    fun ignore(listener: () -> Unit) { listeners -= listener }
    private fun changed() = listeners.toList().forEach { it() }

    /** Mira si se ha copiado algo nuevo. */
    fun look() {
        if (!ready) return load()
        prune()
        // Sin campo todavía no se sabe si lo copiado se puede guardar: ya se mirará al mostrar el teclado.
        if (desk.editor == null) return
        // Primero solo la ficha: Android puede avisar en pantalla cada vez que se lee el contenido.
        val about = runCatching { system.primaryClipDescription }.getOrNull() ?: return
        if (about.timestamp == seen) return
        seen = about.timestamp
        copied = null
        val at = min(seen, now())
        val keep = desk.settings.clipboard && desk.remembers
        if (now() - at < LIFE && about.hasMimeType("text/*")) when {
            isSensitive(about) -> copied = Copied(null, at)
            keep || desk.settings.clipboardChip -> read()?.let {
                copied = Copied(it, at)
                // Uno más largo no se recorta: se pegaría incompleto sin que nadie lo notara.
                if (keep && it.length <= MAX_LENGTH) add(it, at)
            }
        }
        save()
        changed()
    }

    /** El texto que hay ahora en el portapapeles de Android. */
    fun read(): String? {
        val clip = runCatching { system.primaryClip }.getOrNull() ?: return null
        return (0 until clip.itemCount).mapNotNull { i -> clip.getItemAt(i).let { it.text ?: it.uri?.takeIf { uri -> uri.scheme in WEB } } }
            .joinToString("\n").takeIf { it.isNotBlank() }
    }

    fun forgetCopied() { copied = null }

    private fun isSensitive(about: ClipDescription) = about.extras?.getBoolean(SENSITIVE) == true

    private fun add(text: String, at: Long) {
        val old = clips.firstOrNull { it.text == text }
        set(listOf(Clip(text, at, old?.pinned == true)) + clips.filter { it !== old })
    }

    /** Fija o suelta los recortes con esos textos; false si no caben todos. */
    fun pin(texts: Set<String>, on: Boolean): Boolean {
        val (chosen, rest) = clips.partition { it.text in texts && it.pinned != on }
        if (on && chosen.size + rest.count { it.pinned } > LIMIT) return false
        // Al soltarlo vuelve a tener su hora entera; si no, uno antiguo desaparecería al momento.
        set(chosen.map { it.copy(pinned = on, at = if (on) it.at else now()) } + rest)
        save()
        changed()
        return true
    }

    fun delete(texts: Set<String>) {
        set(clips.filter { it.text !in texts })
        if (copied?.text in texts) copied = null
        save()
        changed()
    }

    private fun set(list: List<Clip>) {
        var n = 0
        clips = list.filter { it.pinned || n++ < LIMIT }
        schedule()
    }

    private fun prune() {
        val now = now()
        // Si se ha atrasado el reloj del móvil, la hora empieza a contar desde ahora.
        val left = clips.map { if (it.at > now) it.copy(at = now) else it }.filter { it.pinned || now - it.at < LIFE }
        if (left == clips) return schedule()
        set(left)
        save()
        changed()
    }

    private fun schedule() {
        main.removeCallbacks(expire)
        recent.minOfOrNull { it.at }?.let { main.postDelayed(expire, it + LIFE - now()) }
    }

    // --- En el móvil --------------------------------------------------------------------------------

    private fun load() {
        if (loading || ready || !context.getSystemService(UserManager::class.java).isUserUnlocked) return
        loading = true
        worker.execute {
            val saved = runCatching { file.takeIf(File::exists)?.let { JSONObject(String(AtomicFile(it).readFully())) } }
                // El mensaje de un fallo de JSON lleva dentro el texto entero: solo se apunta su nombre.
                .onFailure { Log.e(TAG, "No se puede leer el portapapeles guardado: ${it.javaClass.simpleName}") }.getOrNull()
            val list = saved?.let { runCatching { decode(it) }.getOrNull() }.orEmpty()
            main.post {
                if (!loading) return@post
                ready = true
                seen = saved?.optLong("seen") ?: 0
                set(list)
                look()
                changed()
            }
        }
    }

    private fun save() {
        val list = clips
        val seen = seen
        worker.execute {
            val atomic = AtomicFile(file)
            runCatching {
                val out = atomic.startWrite()
                runCatching { out.write(encode(list, seen).toString().toByteArray()) }
                    .onSuccess { atomic.finishWrite(out) }.onFailure { atomic.failWrite(out); throw it }
            }.onFailure { Log.e(TAG, "No se puede guardar el portapapeles: ${it.javaClass.simpleName}") }
        }
    }

    private fun encode(list: List<Clip>, seen: Long) = JSONObject().put("seen", seen).put("clips", JSONArray().apply {
        for (clip in list) put(JSONObject().put("text", clip.text).put("at", clip.at).put("pinned", clip.pinned))
    })

    private fun decode(json: JSONObject): List<Clip> {
        val list = json.getJSONArray("clips")
        return (0 until list.length()).map { i -> list.getJSONObject(i).let { Clip(it.getString("text"), it.getLong("at"), it.getBoolean("pinned")) } }
    }

    companion object {
        private const val TAG = "MeaCulpa"
        /** Lo que dura lo que no se fija. */
        const val LIFE = 60 * 60_000L
        const val MAX_LENGTH = 20_000
        /** Cuántos caben de cada clase, fijados y sin fijar. */
        const val LIMIT = 50
        /** ClipDescription.EXTRA_IS_SENSITIVE; muchas apps ya lo ponen en versiones que no tienen la constante. */
        private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"
        private val WEB = setOf("http", "https")

        /** Uno solo para todo el proceso: si Android reinicia el servicio, se lee después de lo último que se escribió. */
        internal val worker = Executors.newSingleThreadExecutor { Thread(it, "clips").apply { isDaemon = true } }
    }
}

/** La ficha de la tira con lo que se acaba de copiar. */
class ClipChip(private val clips: ClipStore, private val desk: Desk, private val now: () -> Long = System::currentTimeMillis, private val strip: () -> StripView?) {
    private val main = Handler(Looper.getMainLooper())
    private var chip: Chip? = null
    private var offered: Copied? = null
    /** La tira en la que está: al girar o cambiar de tema se hace otra, y la ficha pasa a ella. */
    private var place: StripView? = null
    private val remove = Runnable { clips.forgetCopied(); hide() }

    /** Al mostrarse el teclado, o al copiar con él abierto. */
    fun offer() {
        val strip = strip() ?: return
        val copied = clips.copied
        // Al escribir se ha quitado de la tira: no se vuelve a ofrecer lo mismo.
        if (copied != null && copied === offered && chip !in place?.chips.orEmpty()) return remove.run()
        hide()
        val left = LIFE - (now() - (copied ?: return).at)
        if (left <= 0 || !desk.settings.clipboardChip) return clips.forgetCopied()
        val shown = copied.text?.takeIf { desk.editor?.let(EditorTarget::isPassword) != true }?.let(::oneLine)
        chip = Chip(R.drawable.ic_clipboard, shown ?: strip.context.getString(R.string.clip_hidden)) { paste(copied) }.also { strip.chips = listOf(it) }
        offered = copied
        place = strip
        main.postDelayed(remove, left)
    }

    fun stop() = main.removeCallbacks(remove)

    /** En otro campo ya no vienen a cuento las demás fichas: deshacer, no proponer una palabra… */
    fun leaveOthers() { strip()?.let { if (chip !in it.chips) it.chips = emptyList() } }

    private fun paste(copied: Copied) {
        val text = copied.text ?: clips.read()
        remove.run()
        if (text == null) return
        // Algo enorme no cabe en un mensaje al campo: que lo pegue la propia app.
        if (text.length > ClipStore.MAX_LENGTH) desk.edit(Edit.PASTE) else desk.insert(text)
    }

    private fun hide() {
        main.removeCallbacks(remove)
        strip()?.let { if (chip in it.chips) it.chips = emptyList() }
        chip = null
    }

    private fun oneLine(text: String): String {
        val line = text.head(200).trim().replace(SPACES, " ")
        return if (line.length > WIDTH) line.head(WIDTH).trimEnd() + "…" else line
    }

    private companion object {
        const val LIFE = 60_000L
        const val WIDTH = 24
        val SPACES = Regex("\\s+")
    }
}

/** Los primeros [n] caracteres, sin partir un emoji por la mitad. */
internal fun String.head(n: Int) = take(if (length > n && this[n - 1].isHighSurrogate()) n - 1 else n)
