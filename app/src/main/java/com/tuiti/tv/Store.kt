package com.tuiti.tv

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

data class Playlist(val id: String, val name: String, val url: String, val updatedAt: Long, val count: Int)

/**
 * Listas y favoritos, guardados en [dir]. Cada lista conserva su última copia descargada,
 * así la app abre sin esperar a la red y sigue funcionando si la actualización falla.
 */
class Store(private val dir: File, private val download: (String) -> String = Downloader::text) {
    private val stateFile = File(dir, "estado.json")
    private val playlists = ArrayList<Playlist>()
    private val favorites = LinkedHashMap<String, Channel>()
    private val positions = LinkedHashMap<String, Long>()
    private var active = ""

    /** Aumenta cuando cambian las listas; las pantallas lo usan para saber si deben recargar. */
    @Volatile var version = 0
        private set

    @get:Synchronized
    @set:Synchronized
    var startOnLast = false
        set(value) { field = value; save() }

    @get:Synchronized
    var lastChannel: Channel? = null
        private set

    init {
        dir.mkdirs()
        // Un archivo dañado no debe impedir que la app abra.
        runCatching { if (stateFile.exists()) load(JSONObject(stateFile.readText())) }
    }

    @Synchronized fun lists(): List<Playlist> = playlists.toList()

    @Synchronized fun activeList(): Playlist? = playlists.find { it.id == active } ?: playlists.firstOrNull()

    @Synchronized fun select(id: String) {
        if (playlists.none { it.id == id }) return
        active = id
        changed()
    }

    @Synchronized fun remove(id: String) {
        if (!playlists.removeAll { it.id == id }) return
        file(id).delete()
        changed()
    }

    /** Descarga y guarda. Si la dirección ya estaba, la actualiza en vez de duplicarla. */
    fun add(rawName: String, rawUrl: String): Playlist {
        // El campo ya trae "https://": al pegar una dirección completa queda repetido.
        val url = rawUrl.trim().replace(REPEATED_SCHEME, "")
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            throw IOException("La dirección tiene que empezar con http:// o https://")
        }
        val (text, count) = fetch(url)
        return synchronized(this) {
            val old = playlists.find { it.url == url }
            val name = rawName.trim().take(60).ifEmpty { old?.name ?: nameFrom(url) }
            val list = Playlist(old?.id ?: UUID.randomUUID().toString(), name, url, System.currentTimeMillis(), count)
            write(file(list.id), text)
            if (old == null) playlists.add(list) else playlists[playlists.indexOf(old)] = list
            active = list.id
            changed()
            list
        }
    }

    fun refresh(id: String) {
        val list = lists().find { it.id == id } ?: return
        val (text, count) = fetch(list.url)
        synchronized(this) {
            val index = playlists.indexOfFirst { it.id == id }
            if (index < 0) return // la borraron mientras descargaba
            write(file(id), text)
            playlists[index] = playlists[index].copy(updatedAt = System.currentTimeMillis(), count = count)
            changed()
        }
    }

    fun channels(id: String): List<Channel> {
        val text = synchronized(this) { file(id).takeIf { it.exists() }?.readText() } ?: return emptyList()
        return M3uParser.parse(text)
    }

    @Synchronized fun favorites(): List<Channel> = favorites.values.toList()

    @Synchronized fun isFavorite(channel: Channel) = favorites.containsKey(channel.key)

    @Synchronized fun toggleFavorite(channel: Channel): Boolean {
        val added = favorites.remove(channel.key) == null
        if (added) favorites[channel.key] = channel
        save()
        return added
    }

    @Synchronized fun setLast(channel: Channel) {
        lastChannel = channel
        save()
    }

    /** Dónde se dejó un video grabado, en ms. */
    @Synchronized fun position(channel: Channel): Long? = positions[channel.key]

    @Synchronized fun setPosition(channel: Channel, ms: Long?) {
        val old = positions.remove(channel.key)
        if (ms != null) positions[channel.key] = ms
        if (positions.size > MAX_POSITIONS) positions.remove(positions.keys.first())
        if (old != ms) save()
    }

    /** Si la lista trajo una dirección nueva para un favorito, la adopta. */
    @Synchronized fun syncFavorites(channels: List<Channel>) {
        if (favorites.isEmpty()) return
        val byKey = HashMap<String, MutableList<Channel>>()
        for (c in channels) if (favorites.containsKey(c.key)) byKey.getOrPut(c.key) { ArrayList() }.add(c)
        var dirty = false
        for ((key, found) in byKey) {
            if (favorites[key] !in found) {
                favorites[key] = found.first()
                dirty = true
            }
        }
        if (dirty) save()
    }

    private fun fetch(url: String): Pair<String, Int> {
        val text = download(url)
        val count = M3uParser.parse(text).size
        if (count == 0) throw IOException("Esa dirección no contiene una lista de canales")
        return text to count
    }

    private fun nameFrom(url: String) =
        url.substringBefore('?').trimEnd('/').substringAfterLast('/').substringBeforeLast('.').ifEmpty { "Lista" }

    private fun file(id: String) = File(dir, "$id.m3u")

    private fun changed() {
        save()
        version++
    }

    /** Escribe aparte y renombra: un corte de luz no deja el archivo por la mitad. */
    private fun write(target: File, text: String) {
        val tmp = File(dir, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("No se pudo guardar la lista")
        }
    }

    private fun save() {
        val json = JSONObject()
            .put("activa", active)
            .put("arrancarEnUltimo", startOnLast)
            .put("listas", JSONArray(playlists.map {
                JSONObject().put("id", it.id).put("name", it.name).put("url", it.url)
                    .put("updatedAt", it.updatedAt).put("count", it.count)
            }))
            .put("favoritos", JSONArray(favorites.values.map(::toJson)))
            .put("posiciones", JSONObject(positions as Map<*, *>))
        lastChannel?.let { json.put("ultimo", toJson(it)) }
        write(stateFile, json.toString())
    }

    private fun load(json: JSONObject) {
        val lists = json.getJSONArray("listas")
        for (i in 0 until lists.length()) lists.getJSONObject(i).let {
            playlists.add(Playlist(it.getString("id"), it.getString("name"), it.getString("url"), it.getLong("updatedAt"), it.getInt("count")))
        }
        val favs = json.getJSONArray("favoritos")
        for (i in 0 until favs.length()) fromJson(favs.getJSONObject(i)).let { favorites[it.key] = it }
        json.optJSONObject("posiciones")?.let { o -> for (key in o.keys()) positions[key] = o.getLong(key) }
        active = json.optString("activa")
        lastChannel = json.optJSONObject("ultimo")?.let(::fromJson)
        // Al final: su setter guarda el estado completo.
        startOnLast = json.optBoolean("arrancarEnUltimo")
    }

    private fun toJson(c: Channel) = JSONObject()
        .put("name", c.name).put("url", c.url).put("logo", c.logo).put("groups", JSONArray(c.groups))
        .put("tvgId", c.tvgId).put("userAgent", c.userAgent).put("referrer", c.referrer)

    private fun fromJson(o: JSONObject): Channel {
        val groups = o.optJSONArray("groups") ?: JSONArray()
        return Channel(
            o.getString("name"), o.getString("url"), o.optString("logo"),
            List(groups.length()) { groups.getString(it) },
            o.optString("tvgId"), o.optString("userAgent"), o.optString("referrer"),
        )
    }

    private companion object {
        const val MAX_POSITIONS = 200
        val REPEATED_SCHEME = Regex("^(https?://)+(?=https?://)", RegexOption.IGNORE_CASE)
    }
}
