package com.tuiti.tv

data class Channel(
    val name: String,
    val url: String,
    val logo: String = "",
    val groups: List<String> = emptyList(),
    val tvgId: String = "",
    val userAgent: String = "",
    val referrer: String = "",
) {
    /** Identidad estable: las URLs cambian seguido, el id y el nombre no. */
    val key: String get() = if (tvgId.isNotEmpty()) "$tvgId|$name" else "$name|$url"
}

object M3uParser {
    fun parse(text: String): List<Channel> {
        val out = ArrayList<Channel>()
        var info: String? = null
        var extGroup = ""
        var agent = ""
        var referrer = ""

        for (raw in text.removePrefix("\uFEFF").lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXTINF", true) -> {
                    info = line
                    extGroup = ""; agent = ""; referrer = ""
                }
                line.startsWith("#EXTGRP:", true) -> extGroup = line.substring(8).trim()
                line.startsWith("#EXTVLCOPT:", true) -> {
                    val option = line.substring(11)
                    val value = option.substringAfter('=', "").trim()
                    when (option.substringBefore('=').trim().lowercase()) {
                        "http-user-agent" -> agent = value
                        "http-referrer", "http-referer" -> referrer = value
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    info?.let { channel(it, line, extGroup, agent, referrer) }?.let(out::add)
                    info = null
                }
            }
        }
        return out
    }

    private fun channel(info: String, rawUrl: String, extGroup: String, agent: String, referrer: String): Channel? {
        val attrs = attributes(info)
        // Algunas listas agregan los headers a la dirección: url|User-Agent=x&Referer=y
        val url = rawUrl.substringBefore('|').trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        val inline = rawUrl.substringAfter('|', "").split('&')
            .associate { it.substringBefore('=').trim().lowercase() to it.substringAfter('=', "").trim() }

        fun first(vararg options: String?) = options.firstOrNull { !it.isNullOrEmpty() } ?: ""

        return Channel(
            name = first(displayName(info), attrs["tvg-name"], url),
            url = url,
            logo = attrs["tvg-logo"].orEmpty(),
            groups = first(attrs["group-title"], extGroup).split(';').map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals("Undefined", true) }.distinct(),
            tvgId = attrs["tvg-id"].orEmpty(),
            userAgent = first(agent, attrs["http-user-agent"], attrs["user-agent"], inline["user-agent"]),
            referrer = first(referrer, attrs["http-referrer"], attrs["http-referer"], inline["referer"], inline["referrer"]),
        )
    }

    /** Lee nombre="valor". A mano porque las expresiones regulares son lentas en la TV. */
    private fun attributes(info: String): Map<String, String> {
        val out = HashMap<String, String>()
        var from = 0
        while (true) {
            val equals = info.indexOf("=\"", from)
            if (equals < 0) return out
            val end = info.indexOf('"', equals + 2)
            if (end < 0) return out
            var start = equals
            while (start > from && (info[start - 1].isLetterOrDigit() || info[start - 1] == '-' || info[start - 1] == '_')) start--
            if (start < equals) out[info.substring(start, equals).lowercase()] = info.substring(equals + 2, end).trim()
            from = end + 1
        }
    }

    /** El nombre empieza en la primera coma que no está entre comillas. */
    private fun displayName(info: String): String {
        var quoted = false
        info.forEachIndexed { i, c ->
            if (c == '"') quoted = !quoted
            else if (c == ',' && !quoted) return info.substring(i + 1).trim()
        }
        return ""
    }
}
