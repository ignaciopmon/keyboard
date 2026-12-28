# Mea Culpa

Un teclado para Android que se echa la culpa de tus erratas. Por fuera es como el teclado de Google; por dentro aprende dónde caen de verdad tus pulgares y cómo escribes.

La idea es de [TAI (@ta1yo1022)](https://x.com/ta1yo1022/status/2137180338984272371); el código es propio y está escrito desde cero. No tiene relación con Google ni con Gboard.

![El teclado en claro y en oscuro, los accesos y el portapapeles](docs/teclado.png)

## Cómo aprende

**De cada toque.** Las letras no se mueven, pero cada tecla responde donde de verdad la pulsas. Lo aprendido en una tecla ayuda a sus vecinas, y si cambias de postura (una mano, dos, tumbado) lo nota en pocas palabras.

**De cada corrección.** Cuando borras una letra y pones otra vecina, entiende que tu dedo iba bien y que la tecla estaba mal puesta. También se fija en si te comes letras, las repites o las cambias de orden, y se vuelve más o menos atrevido al corregir según cuántas veces le das la razón. Lo que corriges a mano dos veces ya lo cambia solo (si lo que escribiste también es una palabra, a la cuarta).

**De lo que escribes.** Sabe qué palabra suele seguir a cuáles en español, inglés y portugués, y le suma las que tú usas. Con eso decide los toques dudosos, corrige según la frase y propone la palabra siguiente.

**Del entrenamiento.** Un minuto copiando frases, elegidas para tocar las teclas que peor conoce.

Las palabras y correcciones que ha apuntado se pueden ver y quitar en la app («Lo que sé de cómo escribes»). Para que una sugerencia no vuelva a salir, mantenla pulsada.

### Cuánto mejora

`BenchTest` simula a cinco personas que teclean frases reales (400, apartadas, no usadas para entrenar nada) con distintas maneras de fallar. En español, una vez aprendido:

| De la versión 1.1 a la 2.0 | letras mal leídas | palabras mal al final |
|---|---|---|
| Dos pulgares, cae bajo y hacia dentro | 5,9 % → 2,3 % | 8,2 % → 3,8 % |
| Una mano | 7,0 % → 3,1 % | 11,2 % → 5,0 % |
| Cambia de postura a menudo | 6,6 % → 2,3 % | 9,0 % → 4,0 % |
| No mira ni corrige | 7,9 % → 2,8 % | 12,4 % → 5,3 % |
| Con mucho cuidado | 0,5 % → 0,2 % | 1,2 % → 0,5 % |

Son dedos simulados: sirven para comparar versiones, no para prometer una cifra en tu móvil.

Al escribir deslizando, los trazos de la prueba (`GlideBench`) sí son de verdad: 211 personas que no se usaron para ajustar nada, copiando frases de Wikipedia. De las palabras del diccionario acierta a la primera el 92 % en español y el 86 % en inglés, y la buena está entre las cuatro primeras el 97 % y el 90 % de las veces. También aprende por dónde pasas tú en cada letra, pero eso apenas cambia el resultado.

![El mapa de los pulgares y el entrenamiento](docs/app.png)

## Qué incluye

- **Barra de accesos** que puedes ordenar: portapapeles, traducir, deshacer y rehacer, ajustes, edición de texto, emojis, una mano, cambiar tamaño, flotante, tema, incógnito y cambiar de teclado.
- **Portapapeles** con historial: lo copiado dura una hora; lo fijado, hasta que lo borres.
- **Traducir mientras escribes**, dentro del móvil. La primera vez hay que bajar cada idioma (unos 36 MB).
- **Dictado** con el reconocedor de voz que tenga el móvil.
- **Emojis** con buscador, símbolos, teclado numérico y fila de números opcional.
- **Escribir deslizando**: pasa el dedo de letra en letra sin levantarlo. La palabra se va viendo en la barra; si no es la que querías, toca otra. Desde borrar hacia la izquierda se quitan palabras enteras.
- Mantener pulsada una tecla da acentos y cifras; deslizar por la barra espaciadora mueve el cursor.
- Tildes automáticas («manana» → «mañana»), temas claro, oscuro y negro, y colores del fondo de pantalla (Android 12 o posterior).

No tiene GIF, stickers ni soporte para TalkBack.

## Privacidad

Lo que escribes se queda en el móvil. Se guarda, en el almacenamiento privado de la app:

- de los toques y de los trazos, medias y recuentos por tecla;
- de las palabras, cuáles usas, cuál sueles poner detrás de cuál, qué corriges y qué rechazas, sin fechas ni dónde las escribiste;
- los emojis y emoticonos recientes;
- lo que copias, durante una hora, y lo que fijas.

En contraseñas, en campos privados y en modo incógnito no se guarda nada (el entrenamiento sí cuenta, pero solo apunta toques). Lo aprendido se puede borrar desde la app, y lo copiado, desde el panel del portapapeles. Nada de esto entra en las copias de seguridad de Android ni en el traspaso a otro móvil: si cambias de móvil, se empieza de cero.

Permisos:

- **Internet** y ver el estado de la red: solo para bajar los idiomas del traductor cuando los pides, avisando si gastaría datos. Traduce [ML Kit](https://developers.google.com/ml-kit/language/translation) dentro del móvil; sus estadísticas de uso se quitan al compilar (`app/proguard-rules.pro`).
- **Micrófono**: solo mientras dictas. El dictado lo hace el servicio de voz de tu móvil, que puede enviar el audio a su fabricante según cómo lo tengas configurado.

## Compilar

Hace falta el SDK de Android (plataforma 36) y JDK 17 o posterior.

```sh
./gradlew :app:assembleRelease      # app/build/outputs/apk/release/app-release.apk
./gradlew :app:testDebugUnitTest    # pruebas; dejan capturas en app/build/pictures
```

El APK lleva el motor de traducción para móviles ARM; para un emulador x86, añade `-PemuladorX86`.

Sin configurar nada se firma con la clave de depuración de tu ordenador. Para que las versiones nuevas se instalen encima de la anterior sin perder lo aprendido, usa siempre la misma clave: pon el archivo `.jks` en la raíz y crea `keystore.properties` con `storeFile`, `storePassword`, `keyAlias` y `keyPassword`. Git ignora los dos.

## Dónde está cada cosa

- `core/`: lo que no depende de Android. `TouchModel` (dónde caen los dedos), `Geometry` (reparto de la superficie), `TypingMemory` (de quién es la culpa), `Context` y `Expectation` (qué palabra viene), `Habits` (cómo escribes tú), `Decoder` (sugerencias), `Glider` (palabras en un trazo sin levantar el dedo), `InputLogic` (escritura).
- `ime/`: el teclado. `KeyboardView` lo dibuja y recibe los toques, `StripView` es la barra, cada panel tiene su archivo y `MeaCulpaService` habla con Android.
- `app/`: la app, con el mapa de tus pulgares, lo aprendido, el entrenamiento y los ajustes.
- `tools/`: lo que genera los diccionarios, el modelo de lenguaje, la lista de emojis y los pesos con los que se leen los trazos.

## Datos de terceros

- Frecuencias de palabras de [wordfreq](https://github.com/rspeer/wordfreq) (datos CC BY-SA 4.0), filtradas con los diccionarios de hunspell. Los archivos de `app/src/main/assets/dict` se distribuyen también bajo CC BY-SA 4.0.
- Qué palabra sigue a cuál (`assets/context`): recuentos sacados de [OpenSubtitles](https://www.opensubtitles.org) a través de [OPUS](https://opus.nlpl.eu/OpenSubtitles-v2018.php) (Lison y Tiedemann, 2016) y de [Tatoeba](https://tatoeba.org) (CC BY 2.0 FR). Las frases de las pruebas (`frases-*.txt`) son de Tatoeba, en minúsculas y sin puntuación.
- Los pesos con los que se leen los trazos (`core/GlideWeights.kt`) se ajustaron con trazos de personas publicados en [swipe.futo.org](https://huggingface.co/datasets/futo-org/swipe.futo.org) (FUTO, MIT), que no están en el repositorio; `tools/glide` los rehace.
- Lista de emojis de [googlefonts/emoji-metadata](https://github.com/googlefonts/emoji-metadata) (Apache 2.0) y sus nombres en español de [CLDR](https://cldr.unicode.org) (Unicode License V3).
- Traducción: ML Kit de Google, sujeta a [sus condiciones](https://developers.google.com/ml-kit/terms).
- Letra [Google Sans Flex](https://fonts.google.com/specimen/Google+Sans+Flex) (OFL 1.1) e iconos Material Symbols (Apache 2.0); las licencias están en `assets/licenses`, y la procedencia de los datos, en `Datos.txt`.
