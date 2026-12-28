package com.tuiti.tv

/**
 * Hasta dónde se puede retroceder en un canal en vivo. Hay dos fuentes: lo que el servidor
 * todavía ofrece (su ventana) y lo ya visto que el reproductor conserva en memoria.
 * Las posiciones son absolutas, en ms: no cambian cuando la ventana del servidor avanza.
 */
class TimeShift(private val keptMs: Long) {
    private var oldest = 0L   // desde acá hay video continuo en memoria
    private var furthest = 0L // lo más adelante que se llegó a ver

    fun reset(position: Long) {
        oldest = position
        furthest = position
    }

    /** Posición a la que saltar, o null si conviene ir directo al vivo. */
    fun target(position: Long, step: Long, windowStart: Long, live: Long): Long? {
        furthest = maxOf(furthest, position)
        oldest = maxOf(oldest, furthest - keptMs)
        val wanted = position + step
        if (step > 0) return if (wanted >= live) null else wanted
        // El margen evita pedir un tramo que el servidor está por borrar.
        val floor = minOf(oldest, windowStart + MARGIN_MS)
        val result = minOf(maxOf(wanted, floor), position)
        if (result < oldest) reset(result) // hay que volver a descargarlo
        return result
    }

    private companion object { const val MARGIN_MS = 5_000L }
}
