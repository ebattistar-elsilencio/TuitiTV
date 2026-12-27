package com.tuiti.tv

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object Downloader {
    private const val MAX_BYTES = 40 * 1024 * 1024
    private const val MAX_REDIRECTS = 6

    /** Sigue redirecciones a mano porque HttpURLConnection no pasa de http a https. */
    fun text(address: String): String {
        var url = URL(address)
        repeat(MAX_REDIRECTS) {
            if (url.protocol != "http" && url.protocol != "https") throw IOException("Dirección no válida")
            val conn = url.openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", "TuitiTV/1.0")
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: throw IOException("Redirección inválida")
                    url = URL(url, location)
                    return@repeat
                }
                if (code == 404) throw IOException("La lista no existe (error 404)")
                if (code != 200) throw IOException("El servidor respondió con error $code")
                val out = ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (out.size() > MAX_BYTES) throw IOException("La lista es demasiado grande")
                    }
                }
                return out.toString("UTF-8")
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Demasiadas redirecciones")
    }
}
