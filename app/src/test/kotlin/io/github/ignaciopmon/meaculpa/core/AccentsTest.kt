package io.github.ignaciopmon.meaculpa.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Las tildes que pide la frase: qué pone, a qué palabras vuelve y cuándo no se mete. */
class AccentsTest {
    private fun Session.expect(text: String) = apply { assertEquals(text, field.text) }

    private fun Session.glide(word: String) = apply { clock += 1000; logic.aim(); logic.glide(listOf(word), Trail(), false, false, clock) }

    private fun Session.moveTo(at: Int) = apply { field.cursor = at; logic.cursorMoved(at, false) }

    @Test fun `lo que se escribe a diario sin tildes`() {
        for ((typed, right) in listOf(
            "como estas" to "cómo estás", "que haces" to "qué haces", "no se que hacer" to "no sé qué hacer",
            "donde vives" to "dónde vives", "como te llamas" to "cómo te llamas", "no se donde esta" to "no sé dónde está",
            "el esta aqui" to "él está aquí", "que tal estas" to "qué tal estás", "hola que tal estas" to "hola qué tal estás",
            "hola como estas" to "hola cómo estás", "y tu que haces" to "y tú qué haces", "a mi me gusta" to "a mí me gusta",
            "tu vas a venir" to "tú vas a venir", "que te pasa" to "qué te pasa", "que voy a hacer" to "qué voy a hacer", "yo que se" to "yo qué sé",
            "y que quieres" to "y qué quieres", "y quien es" to "y quién es", "luego, esta bien" to "luego, está bien",
        )) Session().type("$typed ").expect("$right ")
    }

    @Test fun `lo que va sin tilde se queda sin ella`() {
        for (text in listOf(
            "creo que haces bien", "el coche de mi madre", "si vienes te aviso", "esta tarde voy a tu casa", "como te dije ayer",
            "cuando llegues me avisas", "la casa donde vives", "dile que se venga", "canta como quiere",
            "te confirmo la cita", "tu hermano y mi primo", "lo que me gusta es el mar",
            "que no quiero ir", "que es tarde", "que lo pases bien", "como siempre", "si voy te digo",
            "luego, esta tarde", "creo que no, esta noche no", "y que el gato",
        )) Session().type("$text ").expect("$text ")
    }

    @Test fun `quien habla de si mismo no es otro que paso ayer`() {
        for (text in listOf(
            "luego paso por casa", "pues llego en diez minutos", "vale llego en cinco minutos", "ahora entro en una reunión",
            "entonces llego a las diez", "mañana entro a las ocho", "mañana llego a las dos", "el sábado llego a mediodía",
            "normalmente acabo a las seis", "aunque llego cansada", "te mando una foto", "yo mando una foto", "hoy llego tarde",
        )) Session().type("$text ").expect("$text ")
        for ((typed, right) in listOf(
            "ayer llego tarde" to "ayer llegó tarde", "la fiesta acabo tarde" to "la fiesta acabó tarde", "esta mañana llego a las dos" to "esta mañana llegó a las dos",
            "te llego un paquete" to "te llegó un paquete", "lo que paso ayer" to "lo que pasó ayer",
        )) Session().type("$typed ").expect("$right ")
    }

    @Test fun `lo que abre una frase no siempre pregunta`() {
        for (text in listOf(
            "como no contestas me preocupo", "como te comenté ayer", "como me gusta el café", "donde vivo no hay metro", "donde nos vimos ayer",
            "cuando viene mi madre cocino", "que te lo pases bien", "aun así voy",
            // Un nombre que no conoce no dice si es una pregunta.
            "como grogu quiera", "donde grogu diga",
        )) Session().type("$text ").expect("$text ")
        for ((typed, right) in listOf(
            "como lo sabes" to "cómo lo sabes", "donde estamos" to "dónde estamos", "cuando vuelves" to "cuándo vuelves", "que bonito" to "qué bonito",
            "aun no lo se" to "aún no lo sé",
        )) Session().type("$typed ").expect("$right ")
    }

    @Test fun `el signo que cierra tambien cuenta`() {
        Session().type("que haces?").expect("qué haces?")
        Session().type("¿que haces").expect("¿qué haces")
        Session().type("que?").expect("qué?")
        Session().type("es para mi.").expect("es para mí.")
        Session().type("es para mi ").expect("es para mi ").type("casa ").expect("es para mi casa ")
        Session().type("creo que si, vale ").expect("creo que sí, vale ")
    }

    @Test fun `las mayusculas no cambian`() {
        Session().type("Que haces ").expect("Qué haces ")
        Session().type("QUE HACES ").expect("QUÉ HACES ")
        Session().type("El esta aqui. Como estas ").expect("Él está aquí. Cómo estás ")
    }

    @Test fun `deshacer devuelve las dos palabras y ya no se tocan`() {
        val s = Session().type("que haces ").expect("qué haces ").type("<").expect("que haces")
        assertEquals("haces", s.suggestions.typed)
        assertEquals(null, s.suggestions.correction)
        s.type(" ").expect("que haces ")
        assertEquals(setOf("que haces"), s.rejected.toSet())
        s.type("hoy ").expect("que haces hoy ")
        // Lo rechazado es esa frase: ni se repite el cambio, ni deja de ponerse la tilde en las demás.
        s.type(". que haces ").expect("que haces hoy . que haces ")
        s.type(". que quieres ").expect("que haces hoy . que haces . qué quieres ")
    }

    @Test fun `deshacer y seguir escribiendo la palabra`() {
        Session().type("que haces <<s ").expect("que haces ")
        Session().type("que haces <<<<cemos ").expect("que hacemos ")
        Session().type("como estas <<<<<<").expect("como ").type("vas ").expect("como vas ")
        Session().type("que te dijo <").expect("que te dijo").type(" ").expect("que te dijo ")
    }

    @Test fun `quitar el espacio para poner el signo no quita las tildes`() {
        val s = Session().type("que haces <?").expect("qué haces?")
        assertTrue(s.rejected.isEmpty())
        // Pero volver a poner el mismo signo es insistir.
        s.type("<").expect("que haces").type("?").expect("que haces?")
        assertEquals(setOf("que haces"), s.rejected.toSet())
        assertEquals("manana,", Session().type("manana,<,").field.text)
    }

    @Test fun `lo que se cuenta es lo que ha quedado`() {
        val s = Session().type("que haces ")
        assertEquals(listOf("<s> qué", "qué haces"), s.done)
        assertEquals(null, s.habits.words["que"])
        assertEquals(1f, s.habits.pairs["qué"]!!["haces"]!!)
        assertEquals(2f, s.habits.total)
        s.type("<")
        assertEquals(listOf("<s> que"), s.done)
        s.type(" ")
        assertEquals(listOf("<s> que", "que haces"), s.done)
        assertEquals(null, s.habits.words["qué"])
        assertEquals(null, s.habits.pairs["qué"])
        assertEquals(2f, s.habits.total)
        assertTrue(s.fixed.toString(), s.fixed.isEmpty())
        // Dada por buena, cuenta una vez.
        assertEquals(listOf("que haces→qué haces"), Session().type("que haces hoy ").fixed)
        // También al deshacer una sola palabra, o dos que se habían unido.
        assertEquals(listOf("<s> manana"), Session().type("manana < ").done)
    }

    @Test fun `una tilde puesta o quitada a mano manda`() {
        Session().type("qué haces ").expect("qué haces ")
        Session().type("dé la casa ").expect("dé la casa ")
        // Volver a la palabra cambiada y quitarle la tilde es rechazarla.
        val s = Session().type("que haces hoy ").moveTo(3)
        s.type("<e").moveTo(s.field.text.length)
        s.expect("que haces hoy ").type("tu ").expect("que haces hoy tu ")
        assertEquals("que", s.field.text.substringBefore(' '))
        // Y la que se vuelve a abrir y se deja como estaba, se queda.
        Session().type("que < haces ").expect("que haces ")
    }

    @Test fun `respeta lo rechazado y las costumbres`() {
        Session().apply { rejected += "que" }.type("que haces ").expect("que haces ")
        Session().apply { rejected += "que haces" }.type("que haces ").expect("que haces ")
        val s = Session()
        repeat(3) { s.habits.saw("haces", Before("que", Before.START)) }
        s.type("que haces ").expect("que haces ")
        // Ahí, pero no en otro sitio.
        s.type(". dime que haces ").expect("que haces . dime qué haces ")
        val t = Session()
        repeat(3) { t.habits.saw("esta", Before("madre", "mi")) }
        t.type("mi madre esta mala ").expect("mi madre esta mala ").type("y tu madre esta mala ").expect("mi madre esta mala y tu madre está mala ")
        // Quien rechaza la misma tilde una y otra vez es que no la quiere en ninguna parte.
        val u = Session()
        for (word in listOf("haces", "quieres", "pasa")) u.type("que $word < . ")
        u.type("que dices ")
        assertTrue(u.field.text, u.field.text.endsWith(". que dices "))
    }

    @Test fun `quitar una tilde por cualquier camino es rechazarla`() {
        val again = ". que haces "
        // Con la tira, justo después de deshacer…
        val s = Session().type("que haces <")
        s.logic.pick("haces")
        s.expect("que haces ").type(again).expect("que haces. que haces ")
        // …o al volver a la palabra más tarde.
        val t = Session().type("que haces hoy ").moveTo(3)
        t.logic.pick("que")
        assertEquals(setOf("que haces"), t.rejected.toSet())
        assertTrue(t.fixed.toString(), t.fixed.none { "⇒" in it })
        t.moveTo(t.field.text.length).type(again).expect("que haces hoy . que haces ")
        // En medio de la frase no se vuelve a pulsar el espacio: se toca en otro sitio y ya está.
        val u = Session().type("que haces hoy ").moveTo(3).type("<e")
        u.moveTo(u.field.text.length).type(again).expect("que haces hoy . que haces ")
        assertEquals(setOf("que haces"), u.rejected.toSet())
        // Aunque a la vez se arreglara una errata, lo rechazado es la frase, no «que».
        val v = Session().type("que hacrs hoy ").expect("qué haces hoy ").moveTo(3).type("<e")
        v.moveTo(v.field.text.length)
        assertEquals(setOf("que haces"), v.rejected.toSet())
        // Volver a mirarla sin cambiarla, no.
        val w = Session().type("que haces hoy ").moveTo(3)
        w.moveTo(w.field.text.length)
        assertTrue(w.rejected.isEmpty())
    }

    @Test fun `una direccion vuelve entera como se tecleo`() {
        for (text in listOf("el esta.com ", "que haces.com ", "a el gonzalo.lopez@example.com ", "donde esta.net ")) Session().type(text).expect(text)
        // Lo de antes de la frase corregida no se toca, y lo que iba a ser no se cuenta.
        val s = Session().type("si, el esta.com ").expect("sí, el esta.com ")
        assertEquals(listOf("<s> sí", "sí el"), s.done)
        Session().type("el esta. com ").expect("él está. com ")
    }

    @Test fun `la palabra que hace poner la tilde a la de delante sigue contando`() {
        val s = Session().type("como xuxa?").expect("cómo xuxa?")
        assertEquals(listOf("como", "xuxa"), s.kept)
        // Deshacer y volver a cerrarla no es escribirla otra vez.
        s.type("<?").expect("como xuxa?")
        assertEquals(listOf("como", "xuxa"), s.kept)
    }

    @Test fun `de dos palabras iguales sabe cual es cada una`() {
        val s = Session().type("esta esta <<<<<bien ").expect("está bien ")
        assertEquals(listOf("esta esta", "<s> está", "está bien"), s.done)
    }

    @Test fun `solo toca lo que sigue donde lo dejo`() {
        // El cursor se ha ido y ha vuelto: puede haber cambiado cualquier cosa.
        Session().type("que ").moveTo(0).moveTo(4).type("haces ").expect("que haces ")
        // La app ha cambiado el texto por su cuenta sin avisar.
        val s = Session().type("que ")
        s.field.text = "Que "
        s.type("haces ").expect("Que haces ")
        // Algo en medio.
        Session().type("que  haces ").expect("que  haces ")
        Session().type("creo que, haces ").expect("creo que, haces ")
    }

    @Test fun `en un campo con texto cuenta lo que ya hay`() {
        Session(text = "creo ").type("que haces bien ").expect("creo que haces bien ")
        val s = Session().type("creo ")
        s.field.text = ""; s.field.cursor = 0
        s.logic.start(FieldTraits(), 0)
        s.type("que haces ").expect("qué haces ")
    }

    @Test fun `donde no se corrige no se corrige`() {
        val s = Session()
        s.logic.start(FieldTraits(correct = false), 0)
        s.type("que haces como estas ").expect("que haces como estas ")
        val t = Session()
        t.logic.start(FieldTraits(learn = false), 0)
        t.type("que haces ").expect("qué haces ").type("< ").expect("que haces ").type(". que haces hoy ").moveTo(15).type("<e").moveTo(0)
        t.expect("que haces . que haces hoy ")
        assertTrue(t.done.isEmpty() && t.habits.words.isEmpty() && t.rejected.isEmpty())
    }

    @Test fun `una palabra deslizada no se cambia`() {
        Session().glide("que").type("haces ").expect("que haces ")
        Session().type("que ").glide("haces").type(" ").expect("que haces ")
    }

    @Test fun `elegir de la tira tambien pone la tilde a la de delante`() {
        val s = Session().type("que hac")
        s.logic.pick("haces")
        s.expect("qué haces ")
        s.type("<").expect("que haces").type(" ").expect("que haces ")
        val t = Session().type("que ")
        t.logic.pick("haces")
        t.expect("qué haces ").type("<").expect("que haces")
        // Lo elegido a mano se queda como se eligió.
        val u = Session().type("qu")
        u.logic.pick("que")
        u.type("haces ").expect("que haces ")
    }

    @Test fun `en ingles no cambia nada`() {
        for (text in listOf("What are you doing", "he said that he was here", "He will resume her work", "the rose is red",
            "do not expose me", "she has a cafe near here", "my fiance and me"))
            Session(listOf("en")).type("$text ").expect("$text ")
    }

    @Test fun `en portugues tambien`() {
        for ((typed, right) in listOf("ele esta aqui" to "ele está aqui", "eu nao sei onde esta" to "eu não sei onde está", "quando voce esta em casa" to "quando você está em casa"))
            Session(listOf("pt")).type("$typed ").expect("$right ")
    }

    @Test fun `solo cambia tildes`() {
        val random = java.util.Random(3)
        val words = "que haces como estas el esta aqui mi tu Tu QUE Esta se donde Ines maria publico termino xq mañana si te lo dijo e por".split(' ')
        val decoder = Decoder(Geometry(LETTERS), listOf("es", "pt").map { Source(dictionary(it), view = Expectation(dictionary(it), context(it), null)) })
        var changed = 0
        repeat(5000) {
            val text = List(1 + random.nextInt(3)) { words[random.nextInt(words.size)] }
            val open = text.map { random.nextInt(4) > 0 }
            val right = decoder.accents(Written(text, open, Before.of(words[random.nextInt(words.size)])), " .?!,"[random.nextInt(5)]) ?: return@repeat
            changed++
            assertEquals(text.size, right.size)
            for (i in text.indices) {
                assertEquals(Letters.bare(text[i]), Letters.bare(right[i]))
                assertEquals(text[i].map(Char::isUpperCase), right[i].map(Char::isUpperCase))
                if (!open[i]) assertEquals(text[i], right[i])
            }
        }
        assertTrue("$changed", changed > 500)
    }

    @Test fun `el modelo suma todas las maneras de acentuar`() {
        val accents = Expectation(dictionary("es"), context("es"), null).accents
        val text = Written(listOf("como", "estas"), listOf(true, true), Before.NOTHING)
        accents.read(text, ' ')
        assertEquals("cómo", dictionary("es").wordAt(accents.wanted(text, 0, ' ', 0.0)))
        // Con más prudencia de la que hay, ninguna.
        assertEquals(-1, accents.wanted(text, 0, ' ', 20.0))
        val fixed = Written(listOf("como", "estas"), listOf(false, false), Before.NOTHING)
        accents.read(fixed, ' ')
        assertEquals(-1, accents.wanted(fixed, 0, ' ', 0.0))
        // Lo de las palabras de antes tiene la misma escala que lo que ya se usaba.
        val d = dictionary("es")
        val c = context("es")
        val first = d.line("buenas")
        val word = d.line("noches")
        val alone = d.frequency("noches") / 100.0 - 9
        assertEquals(Math.log10(c.probability(first, word)!!), c.log(first, -1, word, alone) - c.log(first, -1, d.line("ábaco"), 0.0), 0.05)
        assertFalse(accents.ways("ventana") > 1)
        assertEquals(2, accents.ways("que"))
    }

    @Test fun `quien ha deshecho muchas erratas mal corregidas sigue teniendo tildes`() {
        for ((typed, right) in listOf("como estas " to "cómo estás ", "que haces hoy " to "qué haces hoy ", "el esta aqui " to "él está aquí ")) {
            val s = Session()
            s.habits.kept = 120f; s.habits.undone = 60f
            s.onLearned(emptyList())
            assertEquals(right, s.type(typed).field.text)
        }
    }

    @Test fun `dejar escrita una vez una palabra sin su tilde o su virgulilla no la da por buena`() {
        val s = Session()
        // De meses atrás: casi siempre «mañana», y una vez se coló sin la eñe.
        repeat(400) { s.habits.saw("casa", Before("la")) }
        repeat(20) { s.habits.saw("mañana", Before("hasta")) }
        s.habits.saw("manana", Before("la")); s.habits.saw("tambien", Before("yo"))
        s.onLearned(emptyList())
        assertEquals("llego mañana y él también ", s.type("llego manana y el tambien ").field.text)
    }

    @Test fun `manana es mañana aunque se haya colado varias veces, salvo que la escriba así`() {
        fun session(plain: Int, right: Int, behind: String = "<s>") = Session().also { s ->
            repeat(400) { s.habits.saw("casa", Before("la")) }
            repeat(right) { s.habits.saw("mañana", Before("hasta")) }
            repeat(plain) { s.habits.saw("manana", Before(behind)) }
            s.habits.kept = 68f; s.habits.undone = 30f
            s.onLearned(emptyList())
        }
        assertEquals("Mañana vamos ", session(0, 0).type("Manana vamos ").field.text)
        assertEquals("Mañana vamos ", session(5, 18).type("Manana vamos ").field.text)
        // Ni aunque de tanto colarse sea ya lo que más pone ahí.
        assertEquals("llego mañana ", session(5, 18, "llego").type("llego manana ").field.text)
        assertEquals("llego mañana ", session(17, 18, "llego").type("llego manana ").field.text)
        assertEquals("Manana vamos ", session(18, 0).type("Manana vamos ").field.text)
    }

    @Test fun `a quien casi nunca deshace nada tambien se le ponen las eñes`() {
        for ((typed, right) in listOf("me acabo de cortar las unas " to "me acabo de cortar las uñas ", "tenia sueno " to "tenía sueño ")) {
            val s = Session()
            s.habits.kept = 300f; s.habits.undone = 3f
            s.onLearned(emptyList())
            assertEquals(right, s.type(typed).field.text)
        }
    }

    @Test fun `Nina no es una niña si lleva su mayuscula, y el ano se dice una vez`() {
        for (typed in listOf("Hola, Nina ", "ha venido la Nina ", "es de Nina ")) assertEquals(typed, Session().type(typed).field.text)
        val s = Session()
        // Es amiga suya, aunque hable más de su niña.
        repeat(10) { s.habits.saw("nina", Before("con")) }
        repeat(20) { s.habits.saw("niña", Before("la")) }
        s.onLearned(emptyList())
        assertEquals("mi Nina ", s.type("mi Nina ").field.text)
        assertEquals("feliz Año Nuevo la niña ", Session().type("feliz Ano Nuevo la nina ").field.text)
        // Quien de verdad lo dice lo deshace una vez, y por mucho que hable de años ya no se le cambia.
        val doctor = Session().type("me duele el ano ")
        assertEquals("me duele el año ", doctor.field.text)
        assertEquals("me duele el ano ", doctor.type("< ").field.text)
        repeat(200) { doctor.habits.saw("año", Before("este")) }
        doctor.onLearned(emptyList())
        assertEquals("me duele el ano y el ano ", doctor.type("y el ano ").field.text)
    }

    @Test fun `un cono no es una palabrota aunque la diga a menudo y se fíe del teclado`() {
        fun session() = Session().also { s ->
            repeat(400) { s.habits.saw("casa", Before("la")) }
            repeat(50) { s.habits.saw("coño", Before("qué")) }
            s.habits.kept = 300f; s.habits.undone = 3f
            s.onLearned(emptyList())
        }
        for (typed in listOf("mi cono de helado ", "Brasil es parte del Cono Sur ", "sale a través del cono "))
            assertEquals(typed, session().type(typed).field.text)
        assertEquals("qué coño haces ", session().type("que cono haces ").field.text)
    }
}
