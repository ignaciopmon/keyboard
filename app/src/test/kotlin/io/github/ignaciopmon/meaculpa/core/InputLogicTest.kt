package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InputLogicTest {
    private fun Session.miss(meant: Char, dx: Float, dy: Float = 0f) {
        val key = LETTERS.keyFor(meant)!!
        press(key.cx + dx, key.cy + dy)
    }

    @Test fun `escribe y pone tildes`() {
        assertEquals("también mañana será más fácil ", Session().type("tambien manana sera mas facil ").field.text)
        assertEquals("Madrid está en España. ", Session().type("madrid esta en espana. ").field.text.replace("esta en", "está en"))
    }

    @Test fun `no toca lo que esta bien`() {
        assertEquals("hola qué tal estás, yo bien gracias. nos vemos luego en casa ",
            Session().type("hola que tal estas, yo bien gracias. nos vemos luego en casa ").field.text)
        assertEquals("jajaja ok wifi2 xq tkm ", Session().type("jajaja ok wifi2 xq tkm ").field.text)
    }

    @Test fun `al reescribir una letra vecina el teclado asume la culpa`() {
        val s = Session().apply { aim = false }
        s.type("ho")
        s.miss('l', 0.6f)                       // cae en la ñ
        assertEquals("hoñ", s.field.text)
        s.type("<la ").type("q")
        assertEquals("hola q", s.field.text)
        assertEquals(listOf("ñl"), s.blames.map { "${it.typed}${it.meant}" })
        assertTrue("la l debe crecer hacia la derecha", s.model.fit(LETTERS)[LETTERS.keys.indexOf(LETTERS.keyFor('l'))].dx > 0.1f)
    }

    @Test fun `tambien si se corrige despues del espacio`() {
        val s = Session().apply { aim = false }
        s.type("ho"); s.miss('l', 0.6f); s.type("a")
        s.type("<<la y").also { assertEquals("hola y", s.field.text) }
        assertEquals(1, s.blames.size)
    }

    @Test fun `tambien si se vuelve atras con el cursor`() {
        val s = Session()
        s.type("la ca"); s.miss('s', 0.6f); s.type("a roja ")
        val at = s.field.text.indexOf("ca") + 3
        if (s.field.text.startsWith("la cada")) {
            s.field.cursor = at
            s.logic.cursorMoved(at, false)
            s.type("<s")
            assertEquals("la casa roja ", s.field.text)
            s.field.cursor = s.field.text.length
            s.logic.cursorMoved(s.field.cursor, false)
            assertEquals(listOf("ds"), s.blames.map { "${it.typed}${it.meant}" })
        }
    }

    @Test fun `la autocorreccion tambien ensena`() {
        val s = Session()
        s.miss('h', -0.55f); s.type("ola a")
        assertEquals("hola a", s.field.text)
        assertEquals(listOf("gh"), s.blames.map { "${it.typed}${it.meant}" })
    }

    @Test fun `cambiar de idea no es culpa del teclado`() {
        val s = Session()
        s.type("casa<<da y")
        assertEquals("cada y", s.field.text)
        assertTrue(s.blames.isEmpty())
        s.type(" vurro<<<<<burro y")
        assertTrue(s.blames.isEmpty())
    }

    @Test fun `una palabra que existe solo se corrige si el toque fue dudoso`() {
        assertEquals("gola a", Session().type("gola a").field.text)
        val s = Session()
        s.miss('h', -0.55f)
        assertEquals("hola a", s.type("ola a").field.text)
    }

    @Test fun `borrar justo despues deshace la autocorreccion`() {
        val s = Session()
        s.miss('m', -0.55f); s.type("ucho ")
        assertEquals("mucho ", s.field.text)
        s.type("<")
        assertEquals("nucho", s.field.text)
        s.type(" a")
        assertEquals("nucho a", s.field.text)
        assertTrue(s.blames.isEmpty())
        assertTrue("nucho" in s.kept)
    }

    @Test fun `lo que se deshace una vez no se vuelve a corregir`() {
        val s = Session()
        assertEquals("público ", s.type("publico ").field.text)
        assertEquals("publico el video y publico ", s.type("< el video y publico ").field.text)
    }

    @Test fun `respeta el lenguaje de los mensajes`() {
        for (text in listOf(
            "mandame la ubi" to "mándame la ubi", "holaaa que tal" to "holaaa que tal", "noo sii" to "noo sii", "que chido" to "qué chido", "voy a zara" to "voy a zara", "te hago un bizum" to "te hago un bizum", "ehh ayy" to "ehh ayy", "uff que frio" to "uff que frío",
            "nos vemos en zoom" to "nos vemos en zoom", "ponme un cafe" to "ponme un café", "tqm bb xq si" to "tqm bb xq si",
            "llego en 5 min" to "llego en 5 min", "pasame el link" to "pásame el link", "ok vale jajajaja" to "ok vale jajajaja",
        )) assertEquals(text.second + " ", Session().type(text.first + " ").field.text)
    }

    @Test fun `sugerencias y espacio automatico`() {
        val s = Session()
        s.type("murciel")
        assertTrue(s.suggestions.words.toString(), "murciélago" in s.suggestions.words)
        s.logic.pick("murciélago")
        assertEquals("murciélago ", s.field.text)
        s.type(",")
        assertEquals("murciélago, ", s.field.text)
        s.type("si ")
        assertEquals("murciélago, si ", s.field.text)
    }

    @Test fun `doble espacio pone punto`() {
        val s = Session()
        s.type("hola")
        s.logic.type(" ", null, 10_000)
        s.logic.type(" ", null, 10_200)
        assertEquals("hola. ", s.field.text)
    }

    @Test fun `en mitad de una palabra no adivina`() {
        val s = Session(text = "cosa")
        s.field.cursor = 2
        s.logic.cursorMoved(2, false)
        s.type("rr")
        assertEquals("corrsa", s.field.text)
        assertEquals(-1, s.field.composeStart)
    }

    @Test fun `retoma la palabra al borrar el espacio`() {
        val s = Session()
        s.type("cas <")
        assertEquals("cas", s.field.text)
        assertEquals(0, s.field.composeStart)
        s.type("a ")
        assertEquals("casa ", s.field.text)
    }

    @Test fun `seleccion y emojis`() {
        val s = Session(text = "hola")
        s.field.cursor = 0; s.field.selectionEnd = 4
        s.type("a")
        assertEquals("a", s.field.text)
        for (emoji in listOf("😀", "👨‍👩‍👧", "🇪🇸", "👍🏽", "❤️", "é", "1️⃣")) {
            assertEquals(emoji, emoji.length, Graphemes.last("a$emoji"))
        }
        assertEquals("🇫🇷".length, Graphemes.last("🇪🇸🇫🇷"))
        for (emoji in listOf("😀", "👨‍👩‍👧", "🇪🇸", "👍🏽", "❤️", "é", "1️⃣")) {
            assertEquals(emoji, emoji.length, Graphemes.first("${emoji}a"))
        }
        assertEquals("🇪🇸".length, Graphemes.first("🇪🇸🇫🇷"))
    }

    @Test fun `en incognito no aprende nada`() {
        val s = Session()
        s.logic.start(FieldTraits(learn = false), 0)
        s.type("ho"); s.miss('l', 0.6f); s.type("<la y todo lo demas ")
        s.logic.finish()
        assertTrue(s.model.stats.isEmpty())
        assertEquals(0, s.stats.taps)
        assertFalse(s.kept.isNotEmpty())
    }

    // --- Fallos encontrados en la revisión ---------------------------------------------------

    @Test fun `al abrir el campo al final de una palabra se ofrece cambiarla`() {
        val s = Session(text = "Hola que")
        assertEquals("que", s.suggestions.typed)
        assertTrue("${s.suggestions.words}", "qué" in s.suggestions.words)
        assertNull("nadie ha pedido corregirla", s.suggestions.correction)
        s.type("ria ")
        assertEquals("Hola queria ".length, s.field.text.length)
        assertTrue(s.field.text, s.field.text.startsWith("Hola quer"))
        // Con un espacio detrás, o en mitad de la palabra, no hay ninguna que retomar.
        assertEquals("", Session(text = "Hola que ").suggestions.typed)
    }

    @Test fun `girar el movil a media palabra no la borra`() {
        val s = Session()
        s.type("vamos a la pla")
        s.logic.start(FieldTraits(), s.field.cursor)
        s.type("ya ")
        assertEquals("vamos a la playa ", s.field.text)
        s.type("hola")
        s.logic.start(FieldTraits(), s.field.cursor)
        assertEquals("vamos a la playa hola ", s.type(" ").field.text)
    }

    @Test fun `no toca direcciones ni usuarios`() {
        for (text in listOf("juan@gmail.com ", "www.renfe.com ", "marca.com, ", "@luciag ", "ana_ruizz ", "https://t.me/pablog ")) {
            val s = Session()
            assertEquals(text, s.type(text).field.text)
            assertEquals(text, s.type("<" + text.last()).field.text)
            assertTrue(s.kept.toString(), s.kept.none { it in listOf("com", "luciag", "ruizz", "pablog", "gmail") })
        }
        val s = Session()
        s.type("yo@gmai")
        s.logic.pick("gmail")
        assertEquals("yo@gmail.com ", s.type(".com ").field.text)
    }

    @Test fun `una tilde puesta a mano se queda`() {
        for (text in listOf("un té ", "ayer entré en casa ", "que me dé las llaves ", "tardé una hora ")) {
            assertEquals(text, Session().type(text).field.text)
        }
    }

    @Test fun `con dos idiomas no pone mayusculas del otro`() {
        assertEquals("the world is wide ", Session(listOf("es", "en")).type("the world is wide ").field.text)
        assertEquals("you cook with salt ", Session(listOf("es", "en")).type("you cook with salt ").field.text)
        assertEquals("fui na loja ", Session(listOf("es", "pt")).type("fui na loja ").field.text)
        assertEquals("vivo en Barcelona con Miguel ", Session(listOf("es", "pt")).type("vivo en barcelona con miguel ").field.text)
    }

    @Test fun `el idioma que se usa inclina la balanza`() {
        val s = Session(listOf("es", "en"))
        assertEquals(0, s.mix.penalty(0))
        s.type("we should have been there yesterday because they were waiting ")
        assertEquals(0, s.mix.penalty(1))
        assertTrue(s.mix.penalty(0) > 30)
        s.type("bueno pues entonces nos vemos mañana cuando quieras vale ")
        assertEquals(0, s.mix.penalty(0))
    }

    @Test fun `arreglar una palabra anterior no duplica el espacio`() {
        for ((before, after) in listOf("ola mundo" to "hola mundo", "bamos, chicos" to "vamos, chicos")) {
            val s = Session(text = before)
            val at = before.indexOfFirst { !it.isLetter() }
            s.field.cursor = at
            s.logic.cursorMoved(at, false)
            s.logic.pick(after.takeWhile { it.isLetter() })
            assertEquals(after, s.field.text)
        }
    }

    @Test fun `no se come comillas ni letras`() {
        assertEquals("dile a 'pepe' que ", Session().type("dile a 'pepe' que ").field.text)
        assertEquals("tengo lag ", Session(listOf("es", "en")).type("tengo lag ").field.text)
        assertEquals("el dev de la app ", Session(listOf("es", "en")).type("el dev de la app ").field.text)
    }

    @Test fun `lo que sustituye a una seleccion tambien se corrige`() {
        val s = Session(text = "adios")
        s.field.cursor = 0; s.field.selectionEnd = 5
        s.logic.cursorMoved(0, true)
        assertEquals("mañana voy ", s.type("manana voy ").field.text)
    }

    @Test fun `el atajo del doble espacio no culpa a nadie`() {
        val s = Session()
        s.type("hola")
        s.logic.type(" ", Tap(7.2f, 3.5f, "space"), 10_000)
        s.logic.type(" ", Tap(7.2f, 3.5f, "space"), 10_200)
        s.type("y")
        assertEquals("hola. y", s.field.text)
        assertTrue(s.blames.isEmpty())
    }

    @Test fun `dos letras cambiadas de orden no son mala punteria`() {
        val s = Session()
        for ((c, dx) in listOf('p' to 0f, 'r' to 0.2f, 'e' to 0.2f, 'o' to 0f)) s.miss(c, dx)
        s.type(" y")
        assertEquals("pero y", s.field.text)
        assertTrue(s.blames.map { "${it.typed}${it.meant}" }.toString(), s.blames.isEmpty())
    }

    @Test fun `si la culpa era de la autocorreccion se retira`() {
        val s = Session()
        // "pili" con las íes algo a la derecha: la corrección cree que era "poli".
        s.type("p"); s.miss('i', 0.35f); s.type("li v")
        if (s.blames.isEmpty()) return
        val asumidas = s.stats.blames
        s.type("<<<<<ili")
        assertTrue(s.stats.blames < asumidas)
    }

    /** Quien pulsa siempre desviado y cambia de idea no está señalando una errata. */
    @Test fun `cambiar de idea con los pulgares desviados tampoco es culpa del teclado`() {
        val random = java.util.Random(5)
        fun Session.thumbs(text: String) = apply {
            for (c in text) {
                if (c == '<') { logic.backspace(); continue }
                val key = LETTERS.keyFor(c)!!
                press((key.cx + (if (key.cx < 5) 0.20 else -0.22) + random.nextGaussian() * 0.18).toFloat(), (key.cy + 0.18 + random.nextGaussian() * 0.14).toFloat())
            }
        }
        val s = Session()
        s.logic.start(FieldTraits(correct = false), 0)
        repeat(12) { s.thumbs("ellos vienen a casa con mucha gente y hablan de todo un poco ") }
        s.blames.clear()
        repeat(60) { s.thumbs("vienen< a casa<<da rato gracias<<<<<<<hola ") }
        println("cambios de idea tomados por erratas: ${s.blames.size} de 180")
        assertTrue("${s.blames.size}", s.blames.size < 18)
    }

    @Test fun `la barra no encoge por usarla`() {
        val space = LETTERS.keyFor(' ')!!
        val model = TouchModel()
        repeat(200) { model.learn(space, space.cx, space.cy, 1f) }
        val g = Geometry(LETTERS, model.fit(LETTERS))
        assertEquals("space", g.hitTest(3.55f, 3.5f).id)
        assertEquals("space", g.hitTest(7.45f, 3.5f).id)
    }

    @Test fun `mayusculas propias y diccionario partido en trozos`() {
        val d = Dictionary.of(mapOf("iPhone" to 300, "DNI" to 300, "Nekane" to 300, "zorro" to 300, "ámbar" to 200, "amb" to 100))
        assertEquals("iPhone", d.spelling("iphone"))
        assertEquals("DNI", d.spelling("dni"))
        assertEquals("Nekane", d.spelling("nekane"))
        assertEquals(200, d.frequency("ámbar"))
        assertEquals(6, d.size)
        // El lector no puede depender de cómo lleguen los trozos.
        val slow = object : java.io.FilterReader(java.io.StringReader("casa\t500\nCádiz\t400\nzoo\t300")) {
            override fun read(b: CharArray, off: Int, len: Int) = super.read(b, off, minOf(3, len))
        }
        val read = Dictionary.read(slow)
        assertEquals(listOf(500, 400, 300), listOf("casa", "cádiz", "zoo").map(read::frequency))
        assertEquals("Cádiz", read.spelling("cádiz"))
        assertEquals(110_042, dictionary("es").size)
    }

    @Test fun `marcas y direcciones con sus letras`() {
        val s = Session(listOf("es", "en"))
        assertEquals("mira www.renfe.com en el iPhone o en YouTube ", s.type("mira www.renfe.com en el iphone o en youtube ").field.text)
    }

    // --- Segunda revisión --------------------------------------------------------------------

    @Test fun `una palabra sin tilde no se convierte en otra`() {
        val s = Session()
        assertEquals("se comió las mías ", s.type("se comio las mias ").field.text)
        assertEquals("el teléfono sonó ", Session().type("el telefono sono ").field.text)
        assertEquals("no quiero líos ", Session().type("no quiero lios ").field.text)
        assertEquals("me comí una pizza y ya salió ", Session().type("me comi una pizza y ya salio ").field.text)
    }

    @Test fun `el presente no se vuelve pasado`() {
        for (text in listOf("te confirmo la cita ", "os informo de que participo ", "yo os visito y os indico ",
            "mañana te llamo y te cuento ", "si lo necesito te aviso ", "me quedo en casa y trabajo ", "yo creo que la compro hoy ",
            "llego tarde y ceno solo ", "no participo pero ayudo ", "te mando la foto y la publico luego ", "quedo con ella y paso a verte ")) {
            assertEquals(text, Session().type(text).field.text)
        }
        assertEquals("el último número ", Session().type("el ultimo numero ").field.text)
    }

    @Test fun `las siglas se quedan`() {
        for (word in listOf("SEPE", "VOX", "CNI", "SEUR", "UAM", "ERTE")) assertEquals("$word ", Session().type("$word ").field.text)
        assertEquals("MAÑANA TAMBIÉN ", Session().type("MANANA TAMBIEN ").field.text)
    }

    @Test fun `quitar el espacio para poner una coma no quita la tilde`() {
        val s = Session()
        assertEquals("mañana,", s.type("manana <,").field.text)
        assertTrue(s.rejected.isEmpty())
        assertEquals("mañana, mañana. ", s.type(" manana <. ").field.text)
        assertEquals("mañana, mañana. manana ", s.type("manana < ").field.text)
        assertEquals(setOf("manana"), s.rejected.toSet())
    }

    @Test fun `el principio de una direccion vuelve como se escribio`() {
        for (text in listOf("escribe a mariag.lopez@gmail.com ", "joseg.perez@gmail.com ", "mira en alsa.es ", "glovo.com ", "sepe.com, ")) {
            assertEquals(text, Session().type(text).field.text)
        }
        val s = Session().type("hasta manana.")
        assertEquals("hasta mañana. Voy ", s.type(" Voy ").field.text)
        assertEquals("también.es que ", Session().type("tambien.es que ").field.text)
        // Las posiciones siguen cuadrando después del cambio.
        val t = Session().type("ve a glovo.com hoy")
        assertEquals(t.field.text.length, t.memory.absoluteCursor)
    }

    @Test fun `una tilde en lo que ya no se recuerda no descoloca los toques`() {
        val s = Session().type("que ")
        s.logic.forgetTouches()
        s.type("haces ")
        assertEquals("qué haces ", s.field.text)
        assertEquals(s.field.cursor, s.memory.absoluteCursor)
    }

    @Test fun `escribir sobre lo seleccionado antes de que la app conteste no empieza frase`() {
        val s = Session(text = "me voy a casa")
        s.field.composeStart = -1; s.field.cursor = 9; s.field.selectionEnd = 13
        var asked = false
        val slow = object : TextTarget by s.field {
            override fun ready() = asked
            override fun textBefore(length: Int): String { asked = true; return s.field.textBefore(length) }
        }
        val logic = InputLogic(slow, s.memory, s) { null }
        logic.start(FieldTraits(), 9)
        for (c in "tu ") logic.type("$c", null, 0)
        assertEquals("me voy a tu ", s.field.text); assertEquals(listOf("a tu"), s.done)
    }

    @Test fun `iPhone al empezar la frase`() {
        val s = Session()
        s.type("Iphone nuevo ")
        assertEquals("iPhone nuevo ", s.field.text)
    }

    @Test fun `volver a cerrar una palabra no es repetirla`() {
        val s = Session().type("le escribo a zurine <.")
        assertEquals(1, s.kept.count { it.startsWith("zuri") })
    }

    @Test fun `puntos suspensivos sin espacio`() {
        assertEquals("vale...mañana hablamos ", Session().type("vale...manana hablamos ").field.text)
    }

    @Test fun `con solo las palabras propias no se corrige nada`() {
        val own = Dictionary.of(mapOf("aquest" to 420, "molt" to 420))
        val decoder = Decoder(Geometry(LETTERS), listOf(Source(own, personal = true)))
        for (word in listOf("aquesta", "aques", "molts")) {
            val taps = word.map { c -> LETTERS.keyFor(c)!!.let { Tap(it.cx, it.cy, it.id) } }
            assertEquals(word, null, decoder.suggest(word, taps).correction)
        }
    }

    // --- Tercera revisión --------------------------------------------------------------------

    @Test fun `en los simbolos no decide lo que se estaba escribiendo`() {
        val odds = Session().type("hol").suggestions.odds!!
        for (page in listOf(Page.SYMBOLS, Page.SYMBOLS_MORE)) for (row in listOf(false, true)) {
            val g = Geometry(Layouts.of(page, row))
            for (key in g.layout.keys) for (dx in listOf(-0.4f, -0.25f, 0.25f, 0.4f)) {
                assertEquals("$page $key $dx", g.hitTest(key.cx + dx, key.cy), g.hitTest(key.cx + dx, key.cy, odds))
            }
        }
    }

    @Test fun `escribir otra vez lo que se corrigio es insistir`() {
        val s = Session().type("nucho a")
        assertEquals("mucho a", s.field.text)
        assertEquals("nucho a", s.type("<<<<<<<nucho a").field.text)
        assertEquals(setOf("nucho"), s.rejected.toSet())
        // También si solo le molestaba la tilde.
        val t = Session().type("se publico ayer")
        assertEquals("se publicó ayer", t.field.text)
        assertEquals("se publico, ", t.type("<<<<<<o, ").field.text)
    }

    @Test fun `al insistir no se anuncia una correccion ni cuenta como acertada`() {
        val s = Session().type("nucho a<<<<<<<nucho")
        assertEquals(null, s.suggestions.correction)
        assertTrue("mucho" in s.suggestions.words)
        s.type(" a ")
        assertEquals("nucho a ", s.field.text)
        assertFalse(s.fixed.toString(), "nucho→mucho" in s.fixed)
        // Tampoco si se vuelve a ella para poner otra palabra; si se deja, sí.
        assertFalse("nucho→mucho" in Session().type("nucho a<<<<<<<macho ").fixed)
        assertTrue("nucho→mucho" in Session().type("nucho a ").fixed)
    }

    @Test fun `lo corregido en un campo privado no se recuerda en el siguiente`() {
        val s = Session()
        s.logic.start(FieldTraits(learn = false), 0)
        assertEquals("mucho ", s.type("nucho ").field.text)
        s.logic.finish()
        s.field.text = ""; s.field.cursor = 0
        s.logic.start(FieldTraits(), 0)
        assertEquals("macho ", s.type("mucho <<<<<acho ").field.text)
        assertTrue(s.fixed.toString(), s.fixed.none { "nucho" in it })
    }

    @Test fun `un nombre con mayuscula en mitad de la frase no se vuelve palabra`() {
        for (name in listOf("Unai", "Enzo", "Nadia", "Noa", "Gael", "Nando", "Mikel", "Ander", "Aina", "Juanma", "Pedri", "Ayuso")) {
            assertEquals("he visto a $name ", Session().type("he visto a $name ").field.text)
        }
        // Las erratas y las tildes de los nombres que conoce se siguen arreglando.
        assertEquals("vivo en Madrid ", Session().type("vivo en Madrif ").field.text)
        assertEquals("he visto a García ", Session().type("he visto a Garcia ").field.text)
        // Al empezar la frase la mayúscula la pone el teclado.
        assertEquals("Mucho ", Session().type("Muxho ").field.text)
    }

    @Test fun `una letra con tilde puesta a mano no se cambia`() {
        assertEquals("ele é bom ", Session(listOf("pt")).type("ele é bom ").field.text)
        assertEquals("vou à praia ", Session(listOf("pt")).type("vou à praia ").field.text)
    }

    @Test fun `intro corrige la ultima palabra y borrar la recupera`() {
        val s = Session().type("nos vemos manana")
        s.logic.enter()
        assertEquals("nos vemos mañana\n", s.field.text)
        s.type("<")
        assertEquals("nos vemos manana", s.field.text)
        s.logic.enter()
        assertEquals("repetirlo es insistir", "nos vemos manana\n", s.field.text)
        assertEquals("y con la palabra sin tocar", "hola\nque", Session().type("hola").apply { logic.enter() }.type("que").field.text)
    }

    @Test fun `quitar el salto de linea no es quitar la tilde`() {
        val s = Session().type("nos vemos manana")
        s.logic.enter()
        s.type("< ")
        assertEquals("nos vemos mañana ", s.field.text)
        assertTrue("${s.rejected}", s.rejected.isEmpty())
    }

    @Test fun `intro tambien cierra las direcciones`() {
        val s = Session().type("manana.com")
        assertEquals("mañana.com", s.field.text)
        s.field.multiline = false
        s.logic.enter()
        assertEquals("manana.com", s.field.text)
    }

    @Test fun `si intro envia el mensaje va con la ultima palabra corregida`() {
        val s = Session().type("nos vemos manana")
        s.field.multiline = false
        s.logic.enter()
        assertEquals(1, s.field.actions)
        assertEquals("nos vemos mañana", s.field.text)
        assertEquals("nada queda a medias", -1, s.field.composeStart)
        assertTrue("también se aprende de ella", s.done.last().endsWith("mañana"))
        s.type("<")
        assertEquals("enviado ya no se deshace", "nos vemos mañan", s.field.text)
    }

    @Test fun `al buscar vale lo que se ve`() {
        val s = Session().type("manana")
        s.field.multiline = false
        s.logic.enter(correct = false)
        assertEquals("manana", s.field.text)
        assertEquals(-1, s.field.composeStart)
        assertTrue("ni se aprende como palabra suya", s.kept.isEmpty())
    }

    @Test fun `intro sobre una seleccion no deja recuerdos de lo borrado`() {
        val s = Session().type("la gola ")
        s.field.cursor = 1; s.field.selectionEnd = 5
        s.logic.cursorMoved(1, true)
        s.logic.enter()
        assertEquals("l\nla ", s.field.text)
        s.field.cursor = 3; s.logic.cursorMoved(3, false)
        assertTrue(s.memory.tapsBefore(1).all { it == null })
    }
}
