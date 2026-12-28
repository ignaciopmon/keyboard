package io.github.ignaciopmon.meaculpa.ime

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.InputConnection

// Teclas de verdad, como las de un teclado de los de enchufar, para lo que no se puede pedir escribiendo texto.

internal const val SHIFT = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
internal const val CTRL = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON

internal fun InputConnection.press(code: Int, meta: Int = 0) {
    send(KeyEvent.ACTION_DOWN, code, meta)
    send(KeyEvent.ACTION_UP, code, meta)
}

/** Hay campos que solo miran si la tecla Mayús está bajada, no lo que diga la otra. */
internal fun InputConnection.pressShifted(code: Int, meta: Int = 0) {
    send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, SHIFT)
    press(code, meta or SHIFT)
    send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
}

private fun InputConnection.send(action: Int, code: Int, meta: Int) {
    val now = SystemClock.uptimeMillis()
    sendKeyEvent(
        KeyEvent(
            now, now, action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
            KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE, InputDevice.SOURCE_KEYBOARD,
        ),
    )
}
