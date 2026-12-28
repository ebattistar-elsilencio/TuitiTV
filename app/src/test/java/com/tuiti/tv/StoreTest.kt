package com.tuiti.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class StoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private var remote = m3u("http://viejo")
    private val dir get() = File(tmp.root, "listas")
    private fun m3u(url: String) = "#EXTM3U\n#EXTINF:-1 tvg-id=\"5tv\",5tv ñ\n$url\n"
    private fun store() = Store(dir) { remote }

    @Test fun `listas favoritos y ultimo canal sobreviven al reinicio`() {
        val store = store()
        val list = store.add("Argentina", "https://x/ar.m3u")
        val channel = store.channels(list.id).single()
        store.toggleFavorite(channel)
        store.setLast(channel)
        store.startOnLast = true
        store.setPosition(channel, 90_000)

        val again = store()
        assertEquals(list, again.activeList())
        assertEquals(listOf(channel), again.channels(list.id))
        assertTrue(again.isFavorite(channel))
        assertEquals(channel, again.lastChannel)
        assertTrue(again.startOnLast)
        assertEquals(90_000L, again.position(channel))
        again.setPosition(channel, null)
        assertEquals(null, store().position(channel))
    }

    @Test fun `pegar una direccion completa despues de https no la repite`() {
        val store = store()
        assertEquals("https://x/ar.m3u", store.add("", "https://https://x/ar.m3u").url)
        assertEquals("http://x/ar.m3u", store.add("", "https://http://x/ar.m3u ").url)
        assertEquals("https://x/?u=https://y/l.m3u", store.add("", "https://x/?u=https://y/l.m3u").url)
    }

    @Test fun `si falla la actualizacion queda la ultima copia`() {
        val store = store()
        val list = store.add("", "https://x/ar.m3u")
        remote = "<html>error</html>"
        assertThrows(IOException::class.java) { store.refresh(list.id) }
        assertEquals("http://viejo", store.channels(list.id).single().url)
        assertEquals("ar", store.lists().single().name)
    }

    @Test fun `la misma direccion no se duplica y el favorito toma la url nueva`() {
        val store = store()
        val list = store.add("Mia", "https://x/ar.m3u")
        store.toggleFavorite(store.channels(list.id).single())
        remote = m3u("http://nuevo")
        store.add("", "https://x/ar.m3u")
        assertEquals("Mia", store.lists().single().name)
        store.syncFavorites(store.channels(list.id))
        assertEquals("http://nuevo", store.favorites().single().url)
    }

    @Test fun `los grupos sobreviven al reinicio y toman la url nueva`() {
        val store = store()
        val list = store.add("Mia", "https://x/ar.m3u")
        val channel = store.channels(list.id).single()
        val group = store.addCustomGroup("Para los chicos")
        assertTrue(store.toggleInGroup(group.id, channel))
        val edits = GroupEdits(listOf(group.id, NO_GROUP, "News"), setOf("Kids"), mapOf("News" to "Actualidad ñ"))
        store.setGroupEdits(list.id, edits)

        val again = store()
        assertEquals(edits, again.groupEdits(list.id))
        assertEquals(listOf(group.copy(channels = listOf(channel))), again.customGroups())

        remote = m3u("http://nuevo")
        again.refresh(list.id)
        again.syncFavorites(again.channels(list.id))
        assertEquals("http://nuevo", store().customGroups().single().channels.single().url)
        assertEquals(edits, store().groupEdits(list.id))

        assertFalse(again.toggleInGroup(group.id, channel))
        again.renameCustomGroup(group.id, "Chicos")
        assertEquals(listOf(CustomGroup(group.id, "Chicos", emptyList())), store().customGroups())
        again.remove(list.id)
        assertEquals(GroupEdits(), store().groupEdits(list.id))
        again.removeCustomGroup(group.id)
        assertTrue(store().customGroups().isEmpty())
    }

    @Test fun `un estado danado no impide abrir`() {
        dir.mkdirs()
        File(dir, "estado.json").writeText("{roto")
        assertTrue(store().lists().isEmpty())
    }

    @Test fun `el celular necesita el codigo para agregar una lista`() {
        val store = store()
        val server = PhoneServer(0, "ABC234", "<html>ñ</html>", store) {}
        server.start(5_000, true)
        try {
            fun add(code: String): Int {
                val c = URL("http://127.0.0.1:${server.listeningPort}/api/add").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("X-Code", code)
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write("""{"name":"Español","url":"https://x/l.m3u"}""".toByteArray()) }
                return c.responseCode
            }
            assertEquals(401, add("MAL"))
            assertTrue(store.lists().isEmpty())
            assertEquals(200, add("abc234"))
            assertEquals("Español", store.lists().single().name)
            assertFalse(store.lists().single().id.isEmpty())
        } finally {
            server.stop()
        }
    }
}
