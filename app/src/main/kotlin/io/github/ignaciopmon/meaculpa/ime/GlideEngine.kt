package io.github.ignaciopmon.meaculpa.ime

import io.github.ignaciopmon.meaculpa.core.Glider
import io.github.ignaciopmon.meaculpa.core.KeyLayout
import io.github.ignaciopmon.meaculpa.core.Source
import io.github.ignaciopmon.meaculpa.core.TouchModel
import io.github.ignaciopmon.meaculpa.core.Trail

/** Quien lee los trazos y aprende de ellos. Las pruebas ponen otro en [current]. */
open class GlideEngine {
    /** Un lector para lo que se sabe ahora mismo; vale hasta que cambie algo de esto. */
    open fun reader(layout: KeyLayout, sources: List<Source>, strokes: TouchModel, unwanted: Set<String>): (trail: Trail, max: Int, live: Boolean) -> List<String> =
        Glider(layout, sources, strokes, unwanted)::read

    open fun teach(trail: Trail, word: String, layout: KeyLayout, strokes: TouchModel) = Glider.teach(trail, word, layout, strokes)

    companion object {
        var current = GlideEngine()
    }
}
