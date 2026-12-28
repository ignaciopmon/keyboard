package io.github.ignaciopmon.meaculpa.core

/** Por dónde ha pasado un dedo sin levantarse: posición en unidades de tecla y milisegundos desde que bajó. */
class Trail(capacity: Int = 256) {
    var x = FloatArray(capacity)
        private set
    var y = FloatArray(capacity)
        private set
    var at = IntArray(capacity)
        private set
    var size = 0
        private set
    /** Lo recorrido, en unidades de tecla. */
    var length = 0f
        private set

    fun add(x: Float, y: Float, at: Int) {
        if (size == this.x.size) {
            this.x = this.x.copyOf(2 * size); this.y = this.y.copyOf(2 * size); this.at = this.at.copyOf(2 * size)
        }
        if (size > 0) length += kotlin.math.hypot(x - this.x[size - 1], y - this.y[size - 1])
        this.x[size] = x; this.y[size] = y; this.at[size] = at
        size++
    }

    fun clear() { size = 0; length = 0f }
}

/**
 * Lee palabras enteras en el recorrido de un dedo que no se levanta.
 *
 * Como [Decoder], no guarda nada entre palabras y se vuelve a crear cuando cambia lo aprendido; el
 * contexto le llega por las [Source], cuyas frecuencias ya miran lo que hay escrito antes.
 */
class Glider(
    private val layout: KeyLayout,
    private val sources: List<Source>,
    /** Por dónde pasa *esta* persona al ir a cada letra. */
    private val strokes: TouchModel? = null,
    /** Lo que no se propone si no es lo único que encaja. */
    private val unwanted: Set<String> = emptySet(),
) {
    /**
     * Las palabras que mejor explican [trail], la mejor primero y escritas como en el diccionario; ninguna
     * si no se parece a nada. Con [live] el dedo sigue abajo: la palabra puede estar a medias.
     */
    fun read(trail: Trail, max: Int = 4, live: Boolean = false): List<String> = emptyList()

    companion object {
        /** [trail] resultó ser [word]: enseña a [strokes] por dónde pasa el dedo en cada letra. */
        fun teach(trail: Trail, word: String, layout: KeyLayout, strokes: TouchModel) = Unit
    }
}
