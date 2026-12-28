package com.tuiti.tv

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Los canales de YouTube se ven en la app de YouTube: no dan una dirección de video para reproducir acá. */
object YouTube {
    const val CAMERAS_NAME = "Cámaras en vivo"
    const val CAMERAS_URL = "https://raw.githubusercontent.com/ebattistar-elsilencio/TuitiTV/main/camaras.m3u"

    private val ADDRESS = Regex("^https?://((www|m)\\.)?(youtube\\.com|youtu\\.be)/", RegexOption.IGNORE_CASE)
    private val CURRENT = Regex("<link rel=\"canonical\" href=\"(https://www\\.youtube\\.com/watch\\?v=[\\w-]{11})\"")

    fun handles(channel: Channel) = ADDRESS.containsMatchIn(channel.url)

    /**
     * La dirección para abrir. Un canal (…/live) cambia de video con cada transmisión: se busca el actual.
     * Si no se puede, queda la del canal, que YouTube también abre.
     */
    fun resolve(url: String, download: (String) -> String = Downloader::text): String {
        if (!url.endsWith("/live")) return url
        return runCatching { CURRENT.find(download(url))?.groupValues?.get(1) }.getOrNull() ?: url
    }

    /** Prueba la app de YouTube de la TV, la del celular y, si no están, lo que haya (un navegador). */
    fun open(context: Context, url: String): Boolean =
        listOf("com.google.android.youtube.tv", "com.google.android.youtube", null).any { app ->
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(app))
                true
            } catch (e: ActivityNotFoundException) {
                false
            }
        }
}
