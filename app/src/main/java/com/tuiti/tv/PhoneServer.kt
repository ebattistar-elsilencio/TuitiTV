package com.tuiti.tv

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Página que abre el celular. Solo funciona mientras la pantalla del QR está abierta,
 * y exige el código que se ve en la TV para que nadie más en la red pueda tocar las listas.
 */
class PhoneServer(
    port: Int,
    private val code: String,
    private val page: String,
    private val store: Store,
    private val onEvent: (String) -> Unit,
) : NanoHTTPD(port) {

    override fun serve(session: IHTTPSession): Response {
        if (session.uri == "/" && session.method == Method.GET) {
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page)
        }
        if (!session.uri.startsWith("/api/")) return error(Response.Status.NOT_FOUND, "No existe")

        val given = session.headers["x-code"].orEmpty().uppercase()
        if (!MessageDigest.isEqual(given.toByteArray(), code.toByteArray())) {
            return error(Response.Status.UNAUTHORIZED, "El código no coincide con el de la TV")
        }
        return try {
            when {
                session.uri == "/api/lists" && session.method == Method.GET -> lists()
                session.uri == "/api/add" && session.method == Method.POST -> {
                    val body = body(session)
                    onEvent("Descargando la lista…")
                    val list = store.add(body.optString("name"), body.optString("url"))
                    onEvent("Lista agregada: ${list.name} (${list.count} canales)")
                    lists()
                }
                session.uri == "/api/remove" && session.method == Method.POST -> {
                    store.remove(body(session).optString("id"))
                    onEvent("Lista borrada")
                    lists()
                }
                else -> error(Response.Status.NOT_FOUND, "No existe")
            }
        } catch (e: Exception) {
            val message = friendly(e)
            onEvent("No se pudo: $message")
            error(Response.Status.BAD_REQUEST, message)
        }
    }

    private fun body(session: IHTTPSession): JSONObject {
        if ((session.headers["content-length"]?.toLongOrNull() ?: 0) > 64 * 1024) throw IllegalArgumentException("Pedido demasiado grande")
        val files = HashMap<String, String>()
        session.parseBody(files)
        return JSONObject(files["postData"] ?: "{}")
    }

    private fun lists(): Response = json(Response.Status.OK, JSONObject().put("lists", JSONArray(store.lists().map {
        JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("count", it.count)
    })))

    private fun error(status: Response.Status, message: String) = json(status, JSONObject().put("error", message))

    private fun json(status: Response.Status, body: JSONObject): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", body.toString())
            .apply { addHeader("Cache-Control", "no-store") }
}

fun friendly(e: Throwable): String = when (e) {
    is java.net.UnknownHostException -> "no se encontró el servidor. Revisá la dirección y la conexión"
    is java.net.SocketTimeoutException -> "el servidor tardó demasiado en responder"
    is java.net.ConnectException -> "no se pudo conectar con el servidor"
    is java.net.MalformedURLException -> "la dirección no es válida"
    else -> e.message ?: "error desconocido"
}
