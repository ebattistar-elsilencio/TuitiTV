package com.tuiti.tv

/** Grupo armado por el usuario. Guarda los canales, como los favoritos: sirve con cualquier lista. */
data class CustomGroup(val id: String, val name: String, val channels: List<Channel>)

/** Cambios del usuario sobre los grupos de una lista. La lista original no se toca. */
data class GroupEdits(
    val order: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val names: Map<String, String> = emptyMap(),
) {
    /**
     * Grupos a mostrar, en orden. Sin cambios: primero los propios y después los de la lista por
     * nombre. Los que aparecen después de ordenar no desarman lo ordenado: propios arriba, nuevos abajo.
     */
    fun arrange(custom: List<Group>, fromList: List<Group>): List<Group> {
        val rank = order.withIndex().associate { (i, id) -> id to i }
        val visible = fromList.filter { it.id !in hidden }
            .map { g -> names[g.id]?.let { g.copy(label = it) } ?: g }
            .sortedWith(compareBy<Group>({ it.id == NO_GROUP }, { normalize(it.label) }))
        val (orderedCustom, newCustom) = custom.partition { it.id in rank }
        val (orderedList, newList) = visible.partition { it.id in rank }
        return newCustom + (orderedCustom + orderedList).sortedBy { rank.getValue(it.id) } + newList
    }

    /** Lleva [id] a la posición [to] de los grupos [shown], tal como se ven ahora. */
    fun move(shown: List<String>, id: String, to: Int): GroupEdits {
        if (id !in shown) return this
        val moved = shown.toMutableList()
        moved.remove(id)
        moved.add(to.coerceIn(0, moved.size), id)
        return copy(order = moved + (order - moved.toSet()))
    }

    fun rename(id: String, name: String) = copy(names = if (name.isEmpty()) names - id else names + (id to name))
    fun hide(id: String) = copy(hidden = hidden + id)
    fun show(id: String) = copy(hidden = hidden - id)
}
