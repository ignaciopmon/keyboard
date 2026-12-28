package io.github.ignaciopmon.meaculpa.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import io.github.ignaciopmon.meaculpa.ime.Dictation

/** Un teclado no puede pedir permisos: lo pide esta pantalla transparente, que se cierra al contestar. */
class MicActivity : Activity() {
    private var askedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        askedAt = SystemClock.uptimeMillis()
        if (savedInstanceState == null) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 0)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        // Denegado para siempre, Android contesta solo, sin enseñar nada.
        val silent = SystemClock.uptimeMillis() - askedAt < 500 && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        Dictation.answer(if (granted) Dictation.Answer.GRANTED else if (silent) Dictation.Answer.BLOCKED else Dictation.Answer.DENIED)
        finish()
    }
}
