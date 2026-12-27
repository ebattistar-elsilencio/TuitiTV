package com.tuiti.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uParserTest {
    @Test fun `lee atributos y headers de iptv-org`() {
        val c = M3uParser.parse(
            """
            #EXTM3U
            #EXTINF:-1 tvg-id="2M.ma@SD" tvg-logo="https://x/l.png" http-user-agent="Mozilla/5.0 (KHTML, like Gecko)" group-title="News;Undefined;Kids",2M, Monde (360p)
            #EXTVLCOPT:http-referrer=http://www.radio2m.ma/?a=b
            https://x/2m.m3u8
            """.trimIndent()
        ).single()
        assertEquals("2M, Monde (360p)", c.name)
        assertEquals(listOf("News", "Kids"), c.groups)
        assertEquals("Mozilla/5.0 (KHTML, like Gecko)", c.userAgent)
        assertEquals("http://www.radio2m.ma/?a=b", c.referrer)
        assertEquals("2M.ma@SD|2M, Monde (360p)", c.key)
    }

    @Test fun `los headers no pasan al canal siguiente`() {
        val list = M3uParser.parse("\uFEFF#EXTM3U\r\n#EXTINF:-1,A\r\n#EXTVLCOPT:http-user-agent=X\r\nhttp://a\r\n#EXTINF:-1,B\r\nhttp://b\r\n")
        assertEquals(listOf("X", ""), list.map { it.userAgent })
    }

    @Test fun `acepta headers en la direccion y descarta protocolos no soportados`() {
        val list = M3uParser.parse("#EXTINF:-1,A\nhttp://a/x?q=1|User-Agent=VLC&Referer=http://r/\n#EXTINF:-1,B\nrtmp://b")
        assertEquals("http://a/x?q=1", list.single().url)
        assertEquals("VLC", list.single().userAgent)
        assertEquals("http://r/", list.single().referrer)
    }

    @Test fun `una pagina web no es una lista`() {
        assertTrue(M3uParser.parse("<html><body>https://x</body></html>").isEmpty())
    }
}
