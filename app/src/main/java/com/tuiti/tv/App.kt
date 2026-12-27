package com.tuiti.tv

import android.app.Application
import java.io.File

class App : Application() {
    val store by lazy { Store(File(filesDir, "listas")) }

    /** Canales que recorre el reproductor con ▲▼ (son demasiados para pasarlos en un Intent). */
    var queue: List<Channel> = emptyList()
}
