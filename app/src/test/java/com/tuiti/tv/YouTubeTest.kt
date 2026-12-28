package com.tuiti.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class YouTubeTest {
    private val live = "https://www.youtube.com/channel/UC123/live"
    private val video = "https://www.youtube.com/watch?v=AbC-_123456"

    @Test fun `reconoce solo las direcciones de YouTube`() {
        for (url in listOf(video, live, "https://youtu.be/AbC-_123456", "http://m.youtube.com/watch?v=x")) {
            assertTrue(url, YouTube.handles(Channel("a", url)))
        }
        for (url in listOf("https://x/youtube.com/a.m3u8", "https://notyoutube.com/a", "http://x/a.m3u8?u=https://youtu.be/a")) {
            assertFalse(url, YouTube.handles(Channel("a", url)))
        }
    }

    @Test fun `un canal lleva al vivo actual y un video queda igual`() {
        assertEquals(video, YouTube.resolve(live) { "<head><link rel=\"canonical\" href=\"$video\"></head>" })
        assertEquals(video, YouTube.resolve(video) { throw IOException("no debe descargar") })
    }

    @Test fun `si no se encuentra el vivo queda la direccion del canal`() {
        assertEquals(live, YouTube.resolve(live) { "<link rel=\"canonical\" href=\"https://www.youtube.com/channel/UC123\">" })
        assertEquals(live, YouTube.resolve(live) { throw IOException("sin red") })
    }

    /** La app descarga este archivo directo del repositorio: un error acá llega a la TV sin pasar por una versión nueva. */
    @Test fun `la lista de camaras esta bien armada`() {
        val text = File("../camaras.m3u").readText()
        val channels = M3uParser.parse(text)
        assertTrue(channels.isNotEmpty())
        assertEquals(text.lineSequence().count { it.startsWith("#EXTINF") }, channels.size)
        assertEquals(channels.size, channels.map { it.tvgId }.filter { it.isNotEmpty() }.distinct().size)
        for (c in channels) {
            assertTrue(c.name, YouTube.handles(c))
            assertTrue(c.name, c.groups.isNotEmpty())
        }
    }
}
