# Mea Culpa

Un teclado para Android que se echa la culpa de tus erratas. Aprende dónde caen de verdad tus pulgares y moldea las teclas para que encajen.

La idea es de [TAI (@ta1yo1022)](https://x.com/ta1yo1022/status/2137180338984272371); el código es propio y está escrito desde cero.

![El teclado con las teclas moldeadas y, a la derecha, pidiendo perdón por una errata](docs/teclado.png)

## Cómo funciona

**Las letras no se mueven; las teclas, sí.** Si la letra siguiera al dedo, tú seguirías a la letra y el teclado se iría desplazando sin fin. Por eso solo cambia la forma de cada tecla alrededor de su letra. Lo que se ve es exactamente lo que se pulsa.

**Aprende de tres maneras:**

- Cuando escribes una palabra y sigues adelante, da por buenos esos toques.
- Cuando borras una letra y pones otra vecina, entiende que tu dedo iba bien y que la tecla estaba mal puesta. Le quita el toque a la letra equivocada y se lo da a la buena. Con la autocorrección hace lo mismo.
- En el entrenamiento (un minuto, cuatro frases) sabe qué letra toca en cada momento y aprende también de los fallos.

Si el toque no cuadra con tu manera de buscar la letra nueva, no lo cuenta: cambiaste de idea, o escribiste «v» por «b».

**También corrige mejor.** Las sugerencias comparan tus toques con *tu* forma de pulsar cada letra, no con el centro de la tecla.

![El mapa de los pulgares y el entrenamiento](docs/app.png)

## Privacidad

La app no pide ningún permiso, tampoco el de Internet: lo que escribes no puede salir del móvil. Guarda medias y recuentos por tecla, las palabras que repites y no están en el diccionario, las que le has impedido corregir y tus emojis recientes. No aprende en contraseñas ni en campos en modo incógnito, y todo se puede borrar desde la app.

## Qué incluye

Sugerencias y autocorrección en español, inglés y portugués, con tildes automáticas («manana» → «mañana»). Panel de emojis, símbolos, teclado numérico y fila de números opcional. Mantener pulsada una tecla da acentos y cifras; deslizar por la barra espaciadora mueve el cursor; mantenerla cambia de teclado. Colores del fondo de pantalla (Android 12 o posterior) y temas claro, oscuro y negro.

No tiene escritura deslizando, dictado ni soporte para TalkBack.

## Compilar

Hace falta el SDK de Android (plataforma 36) y JDK 17 o posterior.

```sh
./gradlew :app:assembleRelease      # app/build/outputs/apk/release/app-release.apk
./gradlew :app:testDebugUnitTest    # pruebas; dejan capturas en app/build/pictures
```

Sin configurar nada se firma con la clave de depuración de tu ordenador. Para que las versiones nuevas se instalen encima de la anterior sin perder lo aprendido, usa siempre la misma clave: pon el archivo `.jks` en la raíz y crea `keystore.properties` con `storeFile`, `storePassword`, `keyAlias` y `keyPassword`. Git ignora los dos.

## Dónde está cada cosa

- `core/`: lo que no depende de Android. `TouchModel` (dónde caen los dedos), `Geometry` (reparto de la superficie), `TypingMemory` (de quién es la culpa), `Decoder` (sugerencias), `InputLogic` (escritura).
- `ime/`: el teclado. `KeyboardView` lo dibuja y recibe los toques; `MeaCulpaService` habla con Android.
- `app/`: la app, con el mapa de tus pulgares, el entrenamiento y los ajustes.
- `tools/`: scripts que generan los diccionarios y la lista de emojis.

## Datos de terceros

- Frecuencias de palabras de [wordfreq](https://github.com/rspeer/wordfreq) (datos CC BY-SA 4.0), filtradas con los diccionarios de hunspell. Los archivos de `app/src/main/assets/dict` se distribuyen también bajo CC BY-SA 4.0.
- Lista de emojis de [unicode-emoji-json](https://github.com/muan/unicode-emoji-json) (MIT).
- Iconos basados en Material Icons de Google (Apache 2.0).
