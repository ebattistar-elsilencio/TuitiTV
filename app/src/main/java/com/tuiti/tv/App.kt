package com.tuiti.tv

import android.app.Application
import android.content.pm.PackageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.io.File
import java.text.Normalizer

const val NO_GROUP = "\u0000sin"

/** La lista activa, ya leída y preparada para mostrar. */
class Loaded(val channels: List<Channel>, val searchNames: List<String>, val byGroup: Map<String, List<Channel>>)

class App : Application() {
    val store by lazy { Store(File(filesDir, "listas")) }

    /** Celular o tablet: se usa con el dedo y no hay control remoto. */
    val isPhone by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) &&
            !packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }

    /** Canales que recorre el reproductor con ▲▼ (son demasiados para pasarlos en un Intent). */
    var queue: List<Channel> = emptyList()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loading: Pair<Int, Deferred<Loaded>>? = null

    /**
     * Lee la lista activa, o devuelve la lectura en curso si las listas no cambiaron.
     * La animación de inicio la llama para que los canales estén listos al terminar.
     * Usar solo desde el hilo principal.
     */
    fun load(): Deferred<Loaded> {
        val version = store.version
        loading?.let { (loadedVersion, job) -> if (loadedVersion == version) return job }
        val job = scope.async {
            val all = store.activeList()?.let { store.channels(it.id) }.orEmpty()
            store.syncFavorites(all)
            val grouped = LinkedHashMap<String, MutableList<Channel>>()
            for (c in all) for (g in c.groups.ifEmpty { listOf(NO_GROUP) }) grouped.getOrPut(g) { ArrayList() }.add(c)
            Loaded(all, all.map { normalize(it.name) }, grouped)
        }
        loading = version to job
        return job
    }
}

private val ACCENTS = Regex("\\p{Mn}+")

/** Minúsculas y sin acentos, para buscar. */
fun normalize(text: String): String =
    if (text.all { it.code < 128 }) text.lowercase()
    else ACCENTS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase()
