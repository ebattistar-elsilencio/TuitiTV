package com.tuiti.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupsTest {
    private val mine = Group("propio", "Zapping", 1)
    private val news = Group("News", "Noticias", 5)
    private val kids = Group("Kids", "Infantiles", 3)
    private val none = Group(NO_GROUP, "Sin categoría", 2)
    private val fromList = listOf(news, none, kids)

    private fun GroupEdits.labels(custom: List<Group> = listOf(mine), list: List<Group> = fromList) = arrange(custom, list).map { it.label }
    private fun GroupEdits.ids() = arrange(listOf(mine), fromList).map { it.id }

    @Test fun `sin cambios van los propios y despues los de la lista por nombre`() {
        assertEquals(listOf("Zapping", "Infantiles", "Noticias", "Sin categoría"), GroupEdits().labels())
    }

    @Test fun `mover ordena y en los bordes no hace nada`() {
        var e = GroupEdits()
        e = e.move(e.ids(), "News", 1)
        assertEquals(listOf("Zapping", "Noticias", "Infantiles", "Sin categoría"), e.labels())
        e = e.move(e.ids(), "News", 0)
        assertEquals("Noticias", e.labels().first())
        assertEquals(e.labels(), e.move(e.ids(), "News", -1).labels())
        assertEquals(e.labels(), e.move(e.ids(), NO_GROUP, 9).labels())
    }

    @Test fun `ocultar renombrar y mostrar`() {
        val e = GroupEdits().hide("Kids").rename("News", "Actualidad")
        assertEquals(listOf("Zapping", "Actualidad", "Sin categoría"), e.labels())
        assertEquals(listOf("Zapping", "Infantiles", "Noticias", "Sin categoría"), e.show("Kids").rename("News", "").labels())
    }

    @Test fun `los grupos que aparecen despues no desarman el orden`() {
        val start = GroupEdits()
        val e = start.move(start.ids(), "News", 0)
        val custom = listOf(mine, Group("otro", "Otro", 0))
        val list = fromList + Group("Auto", "Autos", 1)
        assertEquals(listOf("Otro", "Noticias", "Zapping", "Infantiles", "Sin categoría", "Autos"), e.labels(custom, list))
    }
}
