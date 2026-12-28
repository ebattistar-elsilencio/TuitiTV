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
    private val customGroups = ArrayList<CustomGroup>()
    private val groupEdits = HashMap<String, GroupEdits>() // por lista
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
        groupEdits.remove(id)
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

    // ---- Grupos ----

    @Synchronized fun groupEdits(listId: String): GroupEdits = groupEdits[listId] ?: GroupEdits()

    @Synchronized fun setGroupEdits(listId: String, edits: GroupEdits) {
        if (playlists.none { it.id == listId }) return
        if (edits == GroupEdits()) groupEdits.remove(listId) else groupEdits[listId] = edits
        save()
    }

    @Synchronized fun customGroups(): List<CustomGroup> = customGroups.toList()

    @Synchronized fun addCustomGroup(name: String): CustomGroup {
        val group = CustomGroup(CUSTOM_PREFIX + UUID.randomUUID(), name, emptyList())
        customGroups.add(group)
        save()
        return group
    }

    @Synchronized fun renameCustomGroup(id: String, name: String) = editCustomGroup(id) { it.copy(name = name) }

    @Synchronized fun removeCustomGroup(id: String) {
        if (customGroups.removeAll { it.id == id }) save()
    }

    /** Agrega o quita el canal. Devuelve true si quedó en el grupo. */
    @Synchronized fun toggleInGroup(id: String, channel: Channel): Boolean {
        val group = customGroups.find { it.id == id } ?: return false
        val rest = group.channels.filter { it.key != channel.key }
        val added = rest.size == group.channels.size
        editCustomGroup(id) { it.copy(channels = if (added) rest + channel else rest) }
        return added
    }

    private fun editCustomGroup(id: String, edit: (CustomGroup) -> CustomGroup) {
        val index = customGroups.indexOfFirst { it.id == id }
        if (index < 0) return
        customGroups[index] = edit(customGroups[index])
        save()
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

    /** Si la lista trajo una dirección nueva para un favorito o un canal de un grupo propio, la adopta. */
    @Synchronized fun syncFavorites(channels: List<Channel>) {
        val saved = favorites.keys + customGroups.flatMap { g -> g.channels.map { it.key } }
        if (saved.isEmpty()) return
        val byKey = HashMap<String, MutableList<Channel>>()
        for (c in channels) c.key.let { if (it in saved) byKey.getOrPut(it) { ArrayList() }.add(c) }
        var dirty = false
        fun current(old: Channel): Channel {
            val found = byKey[old.key]
            if (found == null || old in found) return old
            dirty = true
            return found.first()
        }
        for (entry in favorites) entry.setValue(current(entry.value))
        for (i in customGroups.indices) customGroups[i] = customGroups[i].let { g -> g.copy(channels = g.channels.map { current(it) }) }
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
            .put("gruposPropios", JSONArray(customGroups.map {
                JSONObject().put("id", it.id).put("name", it.name).put("canales", JSONArray(it.channels.map(::toJson)))
            }))
            .put("grupos", JSONObject().also { all ->
                for ((id, e) in groupEdits) all.put(id, JSONObject().put("orden", JSONArray(e.order))
                    .put("ocultos", JSONArray(e.hidden)).put("nombres", JSONObject(e.names as Map<*, *>)))
            })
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
        json.optJSONArray("gruposPropios")?.let { all ->
            for (i in 0 until all.length()) all.getJSONObject(i).let { g ->
                val saved = g.getJSONArray("canales")
                customGroups.add(CustomGroup(g.getString("id"), g.getString("name"), List(saved.length()) { fromJson(saved.getJSONObject(it)) }))
            }
        }
        json.optJSONObject("grupos")?.let { all ->
            for (id in all.keys()) all.getJSONObject(id).let { e ->
                val names = e.getJSONObject("nombres")
                groupEdits[id] = GroupEdits(strings(e.getJSONArray("orden")), strings(e.getJSONArray("ocultos")).toSet(),
                    names.keys().asSequence().associateWith { names.getString(it) })
            }
        }
        active = json.optString("activa")
        lastChannel = json.optJSONObject("ultimo")?.let(::fromJson)
        // Al final: su setter guarda el estado completo.
        startOnLast = json.optBoolean("arrancarEnUltimo")
    }

    private fun strings(a: JSONArray) = List(a.length()) { a.getString(it) }

    private fun toJson(c: Channel) = JSONObject()
        .put("name", c.name).put("url", c.url).put("logo", c.logo).put("groups", JSONArray(c.groups))
        .put("tvgId", c.tvgId).put("userAgent", c.userAgent).put("referrer", c.referrer)

    private fun fromJson(o: JSONObject): Channel {
        return Channel(
            o.getString("name"), o.getString("url"), o.optString("logo"),
            o.optJSONArray("groups")?.let(::strings).orEmpty(),
            o.optString("tvgId"), o.optString("userAgent"), o.optString("referrer"),
        )
    }

    private companion object {
        const val MAX_POSITIONS = 200
        const val CUSTOM_PREFIX = "\u0000propio:"
        val REPEATED_SCHEME = Regex("^(https?://)+(?=https?://)", RegexOption.IGNORE_CASE)
    }
}
