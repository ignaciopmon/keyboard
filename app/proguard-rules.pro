# La biblioteca de traducción manda a Google estadísticas de uso (nunca el texto) y pide ajustes
# remotos con un identificador de instalación. Nada de eso hace falta para traducir, así que al
# compilar se borran las llamadas y, con ellas, el código que las atendía. Los nombres son los de la
# versión 17.0.3: al cambiarla hay que buscarlos otra vez, y comprobar que en classes.dex no queda
# «firebaseinstallations».

# Ajustes remotos y registro del identificador (firebaseremoteconfig, firebaseinstallations).
-assumenosideeffects class com.google.mlkit.nl.translate.internal.zzae {
    public final void zzb();
}

# Contadores que se entregan a los Servicios de Google Play del móvil.
-assumenosideeffects class com.google.android.gms.internal.mlkit_translate.zzva {
    public final void zzc(int, int, long, long);
}
