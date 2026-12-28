package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lo que se aprende de las palabras que escribe cada persona: cuáles son suyas, cómo las escribe y dónde las pone. */
class OwnWordsTest {
    private val es = dictionary("es")

    /** Un decodificador como el que monta el teclado, con las palabras propias al lado del español. */
    private class Person(val own: OwnWords = OwnWords(), val habits: Habits = Habits()) {
        val spanish = Expectation(dictionary("es"), context("es"), habits)

        fun write(text: String, sure: Boolean = false, today: Int = 1): Person {
            var before = Before.NOTHING
            for (word in text.split(' ')) {
                if (spanish.dictionary.frequency(word) < 0) own.keep(word, sure, today)
                if (!before.first.startsWith("<")) {
                    habits.cased(word, spanish.dictionary.spelling(word).takeIf { spanish.dictionary.frequency(word) >= 0 })
                    habits.form(word.lowercase())?.let(own::spell)
                }
                habits.saw(word, before)
                before = Before(word.lowercase(), before.first)
            }
            return this
        }

        fun sources() = listOf(Source(spanish.dictionary, view = spanish)) +
            listOfNotNull(own.dictionary()?.let { Source(it, personal = true, view = Expectation(it, null, habits)) })
        fun decoder() = Decoder(Geometry(LETTERS), sources(), habits = habits, rude = RUDE, chat = CHAT)

        fun after(text: String) = Before.of("$text ")
        fun next(text: String) = decoder().run { look(after(text)); predict(3).words }
        fun suggest(text: String, typed: String) = decoder().run {
            look(after(text))
            suggest(typed, typed.map { c -> LETTERS.keyFor(c)?.let { Tap(it.cx, it.cy, it.id) } }, after(text))
        }
    }

    // --- Cuándo pasa a ser suya -----------------------------------------------------------------

    @Test fun `a la segunda vez ya es suya, y a la primera si esta claro`() {
        val own = OwnWords()
        assertFalse(own.keep("zurine", sure = false, today = 1))
        assertTrue(own.has("Zurine")); assertFalse(own.knows("zurine")); assertNull(own.dictionary())
        assertTrue(own.keep("Zurine", sure = false, today = 9))
        assertTrue(own.knows("zurine"))
        assertTrue(own.keep("txikito", sure = true, today = 9))
        assertEquals(setOf("zurine", "txikito"), own.known().toSet())
        // Ya no cambia nada: no hay que rehacer el diccionario con cada repetición.
        assertFalse(own.keep("zurine", sure = true, today = 9))
    }

    @Test fun `lo que parece una errata espera una vez mas`() {
        val own = OwnWords()
        for (word in listOf("bque", "tenemo", "cmoo", "noo")) {
            repeat(2) { assertFalse(word, own.keep(word, sure = false, today = 1, others = listOf(es))) }
            assertTrue(word, own.keep(word, sure = false, today = 1, others = listOf(es)))
        }
        // Salvo que se diga que no lo es.
        assertTrue(own.keep("graciass", sure = true, today = 1, others = listOf(es)))
        for (word in listOf("zurine", "gatzaga", "croquetón")) {
            own.keep(word, sure = false, today = 1, others = listOf(es))
            assertTrue(word, own.keep(word, sure = false, today = 1, others = listOf(es)))
        }
    }

    @Test fun `lo que no vuelve se olvida, y lo repetido no`() {
        val own = OwnWords()
        own.keep("unavez", sure = false, today = 100)
        own.keep("elegida", sure = true, today = 100)
        repeat(2) { own.keep("zurine", sure = false, today = 100) }
        assertEquals(emptySet<String>(), own.expire(100 + OwnWords.PATIENCE))
        assertEquals(setOf("unavez", "elegida"), own.expire(101 + OwnWords.PATIENCE))
        assertEquals(listOf("zurine"), own.known())
        assertEquals(emptySet<String>(), own.expire(10_000))
        // Con el reloj atrasado, lo apuntado "mañana" tampoco se queda para siempre.
        own.keep("futura", sure = false, today = 500)
        assertEquals(setOf("futura"), own.expire(100))
    }

    @Test fun `no crece sin fin`() {
        val own = OwnWords()
        fun word(n: Int) = "zz" + n.toString().map { 'a' + (it - '0') }.joinToString("")
        for (n in 0 until 20_000) {
            own.keep(word(n), sure = false, today = n / 50)
            if (own.crowded) own.expire(n / 50)
        }
        var size = 0
        own.each { size++ }
        assertTrue("$size", size <= OwnWords.MAX_WAITING)
        assertTrue("se quedan las últimas", own.has(word(19_999)) && !own.has(word(0)))
    }

    // --- Mayúsculas -----------------------------------------------------------------------------

    @Test fun `aprende con que mayusculas la escribe`() {
        val p = Person().write("he quedado con Zurine").write("dile a Zurine que venga")
        assertEquals("Zurine", p.suggest("me voy con", "zuri").words.first())
        assertEquals("Zurine", p.next("he quedado con").first())
        repeat(3) { p.write("me gusta Zurine") }
        assertEquals("Zurine", p.suggest("me voy con", "zurine").correction)
        assertEquals("ZURINE", p.suggest("ME VOY CON", "ZURI").words.first())
    }

    @Test fun `si la escribe de las dos maneras no se fuerza ninguna`() {
        val p = Person()
        repeat(4) { p.write("viene Mercedes con el coche"); p.write("tiene un mercedes nuevo") }
        assertNull(p.habits.form("mercedes"))
        assertNull(p.suggest("tiene un", "mercedes").correction)
    }

    @Test fun `una mayuscula suelta no cambia una palabra corriente`() {
        val p = Person()
        repeat(20) { p.write("me voy a casa ya") }
        p.write("me voy a Casa ya")
        assertEquals("casa", p.suggest("me voy a", "cas").words.first { it.equals("casa", true) })
        assertNull(p.suggest("me voy a", "casa").correction)
    }

    @Test fun `una sola mayuscula no se la pone a una palabra corriente`() {
        // El título de una tienda, la primera vez que escribe esa palabra.
        val p = Person().write("vamos a la Casa del Libro con Merlín")
        assertTrue("libro" in p.suggest("dame el", "libr").words)
        assertTrue("Merlín" in p.suggest("dile a", "merli").words)
        p.write("me gusta la Casa del Libro")
        assertTrue("Libro" in p.suggest("dame el", "libr").words)
        // Quitársela a lo que le proponía basta con una vez.
        val q = Person().apply { habits.cased("mercedes", "Mercedes", sure = true) }
        assertEquals("mercedes", q.suggest("tiene un", "mercede").words.first())
    }

    @Test fun `detras de un emoji empieza otra frase`() {
        val s = Session()
        s.field.sentences = true
        for (c in "un abrazo 😊 Besos ") s.logic.type(c.toString(), null, 0)
        for (c in "jaja :) Vale ") s.logic.type(c.toString(), null, 0)
        assertTrue("${s.cased}", s.cased.none { it[0].isUpperCase() })
        for (c in "hola, Ana ") s.logic.type(c.toString(), null, 0)
        assertEquals("Ana", s.cased.last())
    }

    @Test fun `gritarla no cambia como se escribe`() {
        val own = OwnWords()
        repeat(2) { own.keep("kiko", sure = false, today = 1) }
        assertFalse(own.keep("KIKO", sure = false, today = 1))
        assertEquals(listOf("kiko"), own.known())
        // Si no se había visto de otra forma, puede ser una sigla.
        repeat(2) { own.keep("OTAX", sure = false, today = 1) }
        assertTrue("OTAX" in own.known())
    }

    @Test fun `solo cuentan las mayusculas que pone la persona`() {
        val s = Session()
        s.field.sentences = true
        // La primera la pone el teclado; la de "Ana", ella.
        for (c in "Hola Ana. Luego ") s.logic.type(c.toString(), null, 0)
        assertEquals(listOf("Ana"), s.cased)
        s.cased.clear()
        for (c in "VEN YA PORFAVOR TKMMM ") s.logic.type(c.toString(), null, 0)
        // La primera podría ser una sigla; como "ven" está en el diccionario, [Brain.cased] la descarta.
        assertEquals(listOf("VEN"), s.cased)
    }

    // --- Erratas --------------------------------------------------------------------------------

    @Test fun `dejar escrita una palabra rara no basta, elegirla de la tira si`() {
        // Los toques más seguros tampoco distinguen a "teclaso" de una palabra: quien se come una letra no lo nota.
        val s = Session().type("me voy a gatzaga ")
        assertEquals("me voy a gatzaga ", s.field.text)
        assertEquals("gatzaga", s.kept.last()); assertTrue(s.sure.isEmpty())
        s.type("con zurine"); s.logic.pick("zurine")
        assertEquals(listOf("zurine"), s.sure)
        // Volver a ella y salir no es escribirla otra vez.
        val times = s.kept.size
        s.type("< ")
        assertEquals(times, s.kept.size)
    }

    @Test fun `deshacer la correccion la aprende, y borrar solo el espacio para poner una coma no`() {
        val s = Session().type("mi bicileta ")
        assertNotEquals("mi bicileta ", s.field.text)
        s.type("<, ")
        assertFalse("bicileta" in s.sure)
        val t = Session().type("mi bicileta < ")
        assertEquals("mi bicileta ", t.field.text)
        assertTrue("bicileta" in t.sure)
    }

    @Test fun `un espacio en medio de una palabra no hace una palabra de cada trozo`() {
        val s = Session().type("en diciem <bre ")
        assertEquals("en diciembre ", s.field.text); assertEquals(listOf("diciem"), s.outgrown)
        // Con el dedo en la barra en vez de en la «b» lo une el teclado; y también eligiéndola de la tira.
        val t = Session().type("en diciem")
        t.aim = false; t.press(LETTERS.keyFor('b')!!.cx, 3.1f); t.aim = true
        t.type("re ")
        assertEquals("en diciembre ", t.field.text)
        // Mientras se pueda deshacer, aún no.
        assertTrue(t.outgrown.isEmpty()); t.logic.abandon(); assertEquals(listOf("diciem"), t.outgrown)
        val u = Session().type("en diciem <"); u.logic.pick("diciembre")
        assertEquals("en diciembre ", u.field.text); assertEquals(listOf("diciem"), u.outgrown)
        // También si es la última del mensaje.
        val v = Session().type("en diciem <bre"); v.field.multiline = false; v.logic.enter()
        assertEquals(listOf("diciem"), v.outgrown)
        val w = Session().type("en diciem <bre"); w.logic.enter(correct = false)
        assertEquals(listOf("diciem"), w.outgrown)
        // Volver y dejarla igual, o cambiarla por otra, no es eso.
        assertTrue(Session().type("en gatzaga < con zurine <<<<<<<pepe ").outgrown.isEmpty())
        val private = Session(); private.logic.start(FieldTraits(learn = false), 0); private.type("en diciem <bre ")
        assertTrue(private.outgrown.isEmpty())
    }

    @Test fun `cambiar de orden dos letras tambien es corregirla`() {
        val s = Session().type("creo qeu < ")
        assertEquals("creo qeu ", s.field.text); assertEquals(listOf("qeu"), s.sure)
        s.type("<<<ue ")
        assertEquals("creo que ", s.field.text)
        assertEquals(listOf("qeu⇒que"), s.fixed)
        // Y al hacerlo sobre la marcha se aprende que las cambia.
        val t = Session()
        t.type("voy con zurnie<<<ine ")
        assertEquals(1f, t.habits.slips[Habits.Slip.SWAPPED.ordinal], 0f)
    }

    @Test fun `en un buscador, lo que se queda a medias no es una palabra`() {
        val s = Session()
        s.logic.start(FieldTraits(sends = false), 0)
        s.type("gatzag")
        s.field.text = ""; s.field.cursor = 0; s.field.composeStart = -1
        s.logic.cursorMoved(0, false)
        assertTrue(s.kept.isEmpty() && s.done.isEmpty())
        s.type("gatzaga"); s.logic.enter()
        assertEquals(listOf("gatzaga"), s.kept)
    }

    @Test fun `una palabra que se une a la de al lado sin querer no se olvida si se deshace`() {
        val s = Session().type("se lo dije a Juli")
        s.aim = false; s.press(LETTERS.keyFor('b')!!.cx, 3.1f); s.aim = true
        s.type("a ")
        assertEquals("se lo dije a Julia ", s.field.text)
        s.type("<")
        assertEquals("se lo dije a Juli a ", s.field.text)
        s.type("las ocho "); s.logic.finish()
        assertTrue("${s.outgrown}", s.outgrown.isEmpty())
        assertTrue("${s.fixed}", s.fixed.isEmpty())
    }

    @Test fun `ponerle un posesivo a un nombre no lo convierte en un trozo`() {
        val s = Session(listOf("en")).type("i went with Unai <'s car ")
        assertEquals("I went with Unai's car ", s.field.text)
        assertTrue("${s.outgrown}", s.outgrown.isEmpty())
    }

    @Test fun `la ultima palabra de un mensaje tambien cuenta`() {
        val s = Session()
        s.field.multiline = false
        s.type("me voy a gatzaga"); s.logic.enter()
        assertEquals("a gatzaga", s.done.last())
        assertTrue("gatzaga" in s.kept)
        // Enviado con el botón de la app: el campo se vacía sin avisar.
        val t = Session().type("vamos a gatzaga")
        t.field.text = ""; t.field.cursor = 0; t.field.composeStart = -1
        t.logic.cursorMoved(0, false)
        assertEquals("a gatzaga", t.done.last())
        // Y si esa se había deslizado, igual.
        val g = Session().type("vamos a ")
        g.logic.aim(); g.logic.glide(listOf("casa"), Trail(), false, false, 0)
        g.field.text = ""; g.field.cursor = 0; g.field.composeStart = -1
        g.logic.cursorMoved(0, false)
        assertEquals("a casa", g.done.last()); assertEquals(listOf("casa"), g.glided)
        // Si parecía una errata, no se sabe lo que era.
        val u = Session().type("vamos a teclasdo")
        u.logic.enter()
        assertFalse("teclasdo" in u.kept)
        // Pero si se ha deshecho la corrección, sí: es la que quería.
        val d = Session().type("vamos a teclsdo <")
        assertEquals("vamos a teclsdo", d.field.text)
        d.field.text = ""; d.field.cursor = 0; d.field.composeStart = -1
        d.logic.cursorMoved(0, false)
        assertEquals("a teclsdo", d.done.last()); assertEquals(listOf("teclsdo"), d.sure); assertTrue("teclsdo" in d.rejected)
        // Si lo deshecho era la tilde de la de delante, de la última no ha dicho nada.
        val q = Session().type("que haces <"); q.logic.enter(correct = false)
        assertEquals(listOf("<s> que", "que haces"), q.done); assertTrue(q.sure.isEmpty()); assertTrue("que haces" in q.rejected)
    }

    @Test fun `volver a cerrar una palabra sin cambiarla no es escribirla otra vez`() {
        fun Session.write(text: String) = apply { for (c in text) if (c == '\n') logic.enter() else type("$c") }
        for (text in listOf("hola <,", "hola <,<.", "hola,< ", "hola\n<\n", "gatzaga, <<.")) {
            val s = Session().write(text)
            assertEquals("«$text» ${s.done}", 1, s.done.size)
            assertEquals("«$text» ${s.kept}", 1, s.kept.size)
        }
        // Si al cerrarla gana la tilde la de delante, cambia lo que se había contado, pero no se cuenta más.
        val t = Session().write("como te <?")
        assertEquals("cómo te?", t.field.text)
        assertEquals(listOf("<s> cómo", "cómo te"), t.done); assertEquals(listOf("como", "te"), t.kept)
        // Y la de delante sigue esperando a la que la decida.
        val u = Session().write("como te < llamas ")
        assertEquals("cómo te llamas ", u.field.text); assertEquals(listOf("<s> cómo", "cómo te", "te llamas"), u.done)
        // Lo que había al abrir el campo se contó cuando se escribió, si es que lo escribió esta persona.
        for (close in listOf(" ", "\n", ", ")) {
            val s = Session(text = "Me voy a gatzaga").write(close)
            assertTrue("${s.done} ${s.kept} ${s.cased} ${s.fixed}", s.done.isEmpty() && s.kept.isEmpty() && s.cased.isEmpty() && s.fixed.isEmpty())
        }
        val p = Session(text = "Hola que"); p.logic.pick("que")
        assertEquals("Hola que ", p.field.text); assertEquals(emptyList<String>(), p.done)
        // Cambiarla sí es escribirla.
        val c = Session(text = "Hola que"); c.logic.pick("qué")
        assertEquals("Hola qué ", c.field.text); assertEquals(listOf("hola qué"), c.done)
    }

    @Test fun `la que se borra entera y se escribe en otro sitio es otra`() {
        // Se había vuelto a abrir «que» al borrar su espacio, y no por eso la de detrás de «¿» está decidida.
        val s = Session().type("hola, que <<<<¿que haces ")
        assertEquals("hola, ¿qué haces ", s.field.text)
        assertEquals(listOf("<s> hola", "hola que", "<¿> qué", "qué haces"), s.done)
        // Lo mismo al elegir de la tira entre medias.
        val p = Session().type("hola que <<<<"); p.logic.pick("dime"); p.type("que haces ")
        assertEquals("hola dime qué haces ", p.field.text)
        // Y con la que se había rescatado de una corrección: aquella iba detrás de «a»; esta, no.
        val t = Session().type("quieres an, donde"); t.logic.enter(); t.type("<<<<<<<<<donde <")
        assertEquals("quieres donde", t.field.text)
        assertEquals(listOf("<s> quieres", "quieres a", "quieres donde"), t.done)
    }

    @Test fun `lo que ya habia en el campo no se une a lo que se escribe`() {
        val s = Session(text = "Hola a")
        // El dedo cae en la barra, justo debajo de la b.
        s.logic.type(" ", Tap(LETTERS.keyFor('b')!!.cx, LETTERS.keyFor('b')!!.cy + 0.52f, "space"), 0); s.type("andona ")
        assertEquals("Hola a ", s.field.text.take(7))
    }

    @Test fun `pasar por una palabra corregida y dejarla no es corregirla a mano`() {
        val s = Session().type("que haces hoy ")
        assertEquals("qué haces hoy ", s.field.text)
        s.field.cursor = 3; s.logic.cursorMoved(3, false); s.type(" ")
        assertFalse("${s.fixed}", s.fixed.any { "⇒" in it })
        // Borrar la tilde y volver a ponerla la deja como estaba.
        s.field.cursor = 3; s.logic.cursorMoved(3, false); s.type("<é ")
        assertFalse("${s.fixed}", s.fixed.any { "⇒" in it })
        val t = Session().type("manana, <<.")
        assertEquals("mañana.", t.field.text)
        assertFalse("${t.fixed}", t.fixed.any { "⇒" in it })
    }

    @Test fun `donde no se aprende no se apunta nada`() {
        val s = Session()
        s.logic.start(FieldTraits(learn = false), 0)
        s.type("me voy a gatzaga con Zurine"); s.logic.enter(); s.type("gatzaga"); s.logic.abandon()
        assertTrue(s.kept.isEmpty() && s.cased.isEmpty() && s.done.isEmpty())
    }

    @Test fun `lo de delante de una cifra no es una palabra`() {
        val s = Session().type("la clave es gatzagaz")
        s.logic.type("2", null, 0); s.type(" ")
        assertFalse(s.kept.any { "gatz" in it })
    }

    @Test fun `tambien al deslizar`() {
        val p = Person()
        repeat(2) { p.write("he quedado con Zurine") }
        val sources = p.sources()
        Decoder(Geometry(LETTERS), sources, habits = p.habits).look(p.after("me voy con"))
        // De letra a letra, en línea recta.
        val trail = Trail()
        "zurine".map { LETTERS.keyFor(it)!! }.zipWithNext { a, b -> for (i in 0..8) trail.add(a.cx + (b.cx - a.cx) * i / 9, a.cy + (b.cy - a.cy) * i / 9, trail.size * 12) }
        LETTERS.keyFor('e')!!.let { trail.add(it.cx, it.cy, trail.size * 12) }
        assertEquals("Zurine", Glider(LETTERS, sources, null, RUDE).read(trail).first())
    }

    // --- Dónde las pone y con qué frecuencia ----------------------------------------------------

    @Test fun `el contexto cuenta desde la primera vez, por los dos lados`() {
        val p = Person().write("vamos a gatzaga mañana temprano", sure = true)
        assertTrue("${p.next("vamos a")}", "gatzaga" in p.next("vamos a"))
        assertTrue("${p.next("a gatzaga")}", "mañana" in p.next("a gatzaga"))
    }

    @Test fun `lo de hace poco pesa mas que lo de hace mucho`() {
        val p = Person()
        repeat(6) { p.write("compra croquetas") }
        repeat(400) { p.write("vale pues nos vemos luego") }
        repeat(3) { p.write("compra croissants") }
        assertTrue(p.habits.usual("croissants") > p.habits.usual("croquetas"))
    }

    @Test fun `lo olvidado no queda ni como correccion`() {
        val h = Habits()
        h.fixed("kiok", "kiko", sure = true); h.fixed("alkiko", "al kiko", sure = true); h.fixed("bque", "que", sure = true)
        h.unlearn(setOf("kiko", "bque"))
        assertEquals("${h.fixes}", mapOf("bque" to mapOf("que" to 1f)), h.fixes)
        h.forget("que")
        assertTrue("${h.fixes}", h.fixes.isEmpty())
    }

    private fun Expectation.here(word: String) = Source(dictionary, view = this).frequency(word)

    @Test fun `ponerse al dia palabra a palabra da lo mismo que empezar de cero`() {
        val p = Person()
        val text = "hoy vamos a gatzaga con zurine y luego a casa de zurine a cenar algo rico"
        repeat(30) { p.write(text, sure = true); p.next("vamos a") }
        val view = Expectation(es, context("es"), p.habits)
        for (before in listOf("vamos a", "casa de", "no sé")) {
            p.spanish.look(Before.of("$before ")); view.look(Before.of("$before "))
            for (word in listOf("casa", "cenar", "hoy", "perro", "algo")) assertEquals(word, view.here(word).toDouble(), p.spanish.here(word).toDouble(), 6.0)
        }
        // Y al olvidar, no queda nada.
        p.habits.clear()
        p.spanish.look(Before.NOTHING)
        val clean = Expectation(es, context("es"), null).apply { look(Before.NOTHING) }
        for (word in text.split(' ')) assertEquals(word, clean.here(word), p.spanish.here(word))
    }

    @Test fun `lo deshecho deja de pesar enseguida, y no cuando toque rehacerlo todo`() {
        val p = Person().write("vamos a casa")
        p.next("vamos a")
        val before = Before("a", "vamos")
        // Primero se cuenta y se mira; después se deshace, como al cambiarla por otra o ponerle su tilde.
        for (word in listOf("croquetas", "que", "casa")) {
            p.habits.saw(word, before); p.next("vamos a")
            p.habits.unsaw(word, before); p.next("vamos a")
        }
        val clean = Expectation(es, context("es"), p.habits).apply { look(before) }
        p.spanish.look(before)
        for (n in clean.freq.indices) {
            assertEquals(es.wordAt(n), clean.freq[n].toDouble(), p.spanish.freq[n].toDouble(), 3.0)
            assertEquals(es.wordAt(n), clean.best[n].toDouble(), p.spanish.best[n].toDouble(), 3.0)
        }
        assertFalse("croquetas" in p.next("vamos a"))
    }

    @Test fun `quien viene de la 2_0 con meses de uso no olvida nada al escribir la primera palabra`() {
        // Más parejas de las que caben, la mayoría de una sola vez, y casi las palabras que se recuerdan de golpe.
        fun habits(total: Float) = Habits().apply {
            for (i in 0 until 6000) pairs["una$i"] = (0 until 5).associateTo(HashMap()) { "otra$it" to if (it == 0) 3f else 1f }
            for (i in 0 until 4000) words["una$i"] = 1f + i % 9
            restore(total)
        }
        val near = habits(23_000f)
        val was = near.copy()
        near.saw("hola", Before.NOTHING)
        assertEquals(0, was.words.count { near.words[it.key] != it.value } + was.pairs.count { near.pairs[it.key] != it.value })
        // Y cuando toca encoger se van las menos vistas, no todas las que no se repiten mucho.
        val full = habits(24_000f)
        full.saw("hola", Before.NOTHING)
        assertEquals(6000, full.pairs.values.count { it["otra0"] == 1.5f })
        assertTrue("${full.pairs.values.sumOf { it.size }}", full.pairs.values.sumOf { it.size } in 23_900..24_000)
    }
}
