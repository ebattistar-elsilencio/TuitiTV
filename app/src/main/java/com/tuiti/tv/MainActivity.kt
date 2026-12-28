package com.tuiti.tv

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val FAVORITES = "\u0000favoritos"
private const val ALL = "\u0000todos"
private const val COLUMNS = 4
private const val DAY_MS = 24 * 60 * 60 * 1000L
private const val YOUTUBE_WAIT_MS = 8_000L

class MainActivity : AppCompatActivity() {
    private val app get() = application as App
    private val store get() = app.store

    private var channels: List<Channel> = emptyList()
    private var searchNames: List<String> = emptyList()
    private var byGroup: Map<String, List<Channel>> = emptyMap()
    private var group = ALL
    private var shownVersion = -1
    private var loadJob: Job? = null
    private var filterJob: Job? = null
    private var refreshing = false
    private var youTubeJob: Job? = null

    private lateinit var listsButton: TextView
    private lateinit var search: EditText
    private lateinit var empty: TextView
    private lateinit var groupsView: RecyclerView
    private lateinit var channelsView: RecyclerView

    private val groupAdapter = GroupAdapter(onMenu = { showGroupMenu(it.id) }) { selected ->
        group = selected.id
        if (search.text.isNotEmpty()) search.setText("") else showChannels(150)
    }
    private val channelAdapter = ChannelAdapter(
        COLUMNS,
        isFavorite = { store.isFavorite(it) },
        onPlay = ::play,
        onMenu = ::showChannelMenu,
        onLeftEdge = { focusGroup() },
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        listsButton = findViewById(R.id.listsButton)
        search = findViewById(R.id.search)
        empty = findViewById(R.id.empty)
        groupsView = findViewById(R.id.groups)
        channelsView = findViewById(R.id.channels)

        groupsView.layoutManager = LinearLayoutManager(this)
        groupsView.adapter = groupAdapter
        channelsView.layoutManager = GridLayoutManager(this, COLUMNS)
        channelsView.adapter = channelAdapter
        channelsView.setHasFixedSize(true)

        listsButton.setOnClickListener { showListsMenu() }
        findViewById<View>(R.id.addButton).setOnClickListener { openAdd() }
        search.doAfterTextChanged { showChannels(250) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (search.text.isNotEmpty()) search.setText("") else finish()
            }
        })

        if (savedInstanceState == null) {
            val last = store.lastChannel
            if (store.lists().isEmpty()) openAdd()
            else if (store.startOnLast && last != null) resumeLast(last)
        }
    }

    override fun onStart() {
        super.onStart()
        if (shownVersion != store.version) reload() else updateFavorites()
        refreshIfOld()
    }

    private fun openAdd() = startActivity(Intent(this, AddListActivity::class.java))

    // ---- Carga ----

    private fun reload() {
        val list = store.activeList()
        shownVersion = store.version
        listsButton.text = if (list == null) "Sin listas" else "${list.name}  ▾"
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            if (list != null && channels.isEmpty()) {
                empty.text = "Cargando canales…"
                empty.visibility = View.VISIBLE
            }
            val loaded = app.load().await()
            channels = loaded.channels
            searchNames = loaded.searchNames
            byGroup = loaded.byGroup
            showGroups()
            showChannels(0)
        }
    }

    private fun refreshIfOld() {
        val list = store.activeList() ?: return
        if (System.currentTimeMillis() - list.updatedAt > DAY_MS) refresh(list, silent = true)
    }

    private fun refresh(list: Playlist, silent: Boolean) {
        if (refreshing) return
        refreshing = true
        if (!silent) toast("Actualizando ${list.name}…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { store.refresh(list.id) } }
            refreshing = false
            result.onSuccess {
                reload()
                if (!silent) toast("Lista actualizada")
            }.onFailure { if (!silent) toast("No se pudo actualizar: ${friendly(it)}") }
        }
    }

    // ---- Grupos y canales ----

    private fun showGroups() {
        val groups = ArrayList<Group>()
        groups += Group(FAVORITES, "★ Favoritos", store.favorites().size)
        groups += Group(ALL, "Todos", channels.size)
        groups += arrangedGroups()

        val hadFocus = groupsView.hasFocus()
        val index = groups.indexOfFirst { it.id == group }.takeIf { it >= 0 } ?: 1
        group = groups[index].id
        groupAdapter.submit(groups, index)
        if (hadFocus || currentFocus == null || currentFocus === listsButton) focusGroup(index)
    }

    private fun edits() = store.activeList()?.let { store.groupEdits(it.id) } ?: GroupEdits()

    /** Los grupos que se pueden ordenar: todos menos Favoritos y Todos. */
    private fun arrangedGroups() = edits().arrange(
        store.customGroups().map { Group(it.id, it.name, it.channels.size) },
        byGroup.map { (id, list) -> Group(id, label(id), list.size) },
    )

    /** Después de un cambio en los grupos. Si el elegido ya no está, queda Todos. */
    private fun groupsChanged() {
        val before = group
        showGroups()
        if (group != before) showChannels(0)
    }

    private fun showChannels(delayMs: Long) {
        filterJob?.cancel()
        filterJob = lifecycleScope.launch {
            delay(delayMs) // evita filtrar en cada tecla o mientras se recorren los grupos
            val query = normalize(search.text.toString().trim())
            val all = channels
            val names = searchNames
            val result = when {
                query.isNotEmpty() -> withContext(Dispatchers.Default) { all.filterIndexed { i, _ -> query in names[i] } }
                group == FAVORITES -> store.favorites()
                group == ALL -> all
                else -> store.customGroups().find { it.id == group }?.channels ?: byGroup[group].orEmpty()
            }
            channelAdapter.submit(result)
            channelsView.scrollToPosition(0)
            empty.visibility = if (result.isEmpty()) View.VISIBLE else View.GONE
            empty.text = when {
                query.isNotEmpty() -> "Ningún canal coincide con la búsqueda"
                group == FAVORITES -> "Todavía no tenés favoritos.\n" +
                    (if (app.isPhone) "Mantené apretado un canal para agregarlo." else "Mantené OK sobre un canal para agregarlo.")
                group != ALL -> "Este grupo está vacío.\n" +
                    (if (app.isPhone) "Mantené apretado un canal para sumarlo." else "Mantené OK sobre un canal para sumarlo.")
                else -> "Agregá una lista para ver canales"
            }
        }
    }

    /** [index] se fija al llamar: al reacomodarse la lista, el foco pasa un instante por otro grupo. */
    private fun focusGroup(index: Int = groupAdapter.selected) {
        groupsView.scrollToPosition(if (index == 1) 0 else index) // que Favoritos quede a la vista
        groupsView.post { groupsView.findViewHolderForAdapterPosition(index)?.itemView?.requestFocus() }
    }

    private fun toggleFavorite(channel: Channel) {
        toast(if (store.toggleFavorite(channel)) "Agregado a favoritos" else "Quitado de favoritos")
        updateFavorites()
    }

    /** Al volver del reproductor pudieron cambiar los favoritos; el foco queda donde estaba. */
    private fun updateFavorites() {
        if (groupAdapter.itemCount > 0) groupAdapter.updateCount(0, store.favorites().size)
        channelAdapter.notifyItemRangeChanged(0, channelAdapter.itemCount, Unit)
    }

    private fun play(index: Int) {
        val channel = channelAdapter.items[index]
        if (YouTube.handles(channel)) return openYouTube(channel)
        playFrom(channelAdapter.items, channel)
    }

    /** El reproductor recorre con ▲▼ solo lo que puede mostrar: sin los canales de YouTube. */
    private fun playFrom(channels: List<Channel>, channel: Channel) {
        app.queue = channels.filterNot(YouTube::handles)
        startActivity(PlayerActivity.intent(this, app.queue.indexOfFirst { it === channel }))
    }

    private fun openYouTube(channel: Channel) {
        if (youTubeJob?.isActive == true) return // ya se está abriendo una
        toast("Abriendo ${channel.name} en YouTube…")
        youTubeJob = lifecycleScope.launch {
            // Aparte de este trabajo: si la descarga se cuelga, no hay que esperarla para abrir otra.
            val search = lifecycleScope.async(Dispatchers.IO) { YouTube.resolve(channel.url) }
            val url = withTimeoutOrNull(YOUTUBE_WAIT_MS) { search.await() } ?: channel.url
            // Si mientras tanto se salió de la app, no aparece YouTube de golpe.
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !YouTube.open(this@MainActivity, url)) {
                toast("No se pudo abrir: falta la app de YouTube")
            }
        }
    }

    private fun resumeLast(last: Channel) {
        lifecycleScope.launch {
            val all = app.load().await().channels
            val current = all.find { it.key == last.key }
            if (current == null) playFrom(listOf(last), last) else playFrom(all, current)
        }
    }

    // ---- Menús de grupos ----

    private fun showChannelMenu(channel: Channel) {
        val options = ArrayList<Pair<String, () -> Unit>>()
        options += (if (store.isFavorite(channel)) "★ Quitar de favoritos" else "★ Agregar a favoritos") to { toggleFavorite(channel) }
        for (g in store.customGroups()) {
            val inside = g.channels.any { it.key == channel.key }
            options += (if (inside) "Quitar de ${g.name}" else "Agregar a ${g.name}") to { toggleInGroup(g, channel) }
        }
        options += "+ Agregar a un grupo nuevo…" to { createGroup(channel) }
        menu(channel.name, options)
    }

    private fun toggleInGroup(target: CustomGroup, channel: Channel) {
        toast(if (store.toggleInGroup(target.id, channel)) "Agregado a ${target.name}" else "Quitado de ${target.name}")
        groupsChanged()
    }

    private fun createGroup(first: Channel? = null) = askName("Nombre del grupo", "") { name ->
        if (name.isEmpty()) return@askName
        val created = store.addCustomGroup(name)
        if (first != null) toggleInGroup(created, first) else {
            toast(if (app.isPhone) "Mantené apretado un canal para sumarlo a $name" else "Mantené OK sobre un canal para sumarlo a $name")
            groupsChanged()
        }
    }

    private fun showGroupMenu(id: String, selected: Int = 0) {
        val list = store.activeList()
        val groups = arrangedGroups()
        val position = groups.indexOfFirst { it.id == id }
        if (list == null || position < 0) return showGroupsMenu()
        val custom = store.customGroups().find { it.id == id }
        val name = groups[position].label

        fun edit(change: GroupEdits) {
            store.setGroupEdits(list.id, change)
            groupsChanged()
        }
        // El menú queda abierto en la misma opción, para mover varios lugares seguidos.
        fun move(to: Int, option: Int) {
            edit(edits().move(groups.map { it.id }, id, to))
            showGroupMenu(id, option)
        }
        menu("$name (${position + 1} de ${groups.size})", listOf(
            "▲ Subir" to { move(position - 1, 0) },
            "▼ Bajar" to { move(position + 1, 1) },
            "Poner primero" to { move(0, 2) },
            "Cambiar el nombre…" to {
                askName("Nombre del grupo", name) { new ->
                    if (custom == null) edit(edits().rename(id, new)) // vacío: vuelve al original
                    else if (new.isNotEmpty()) {
                        store.renameCustomGroup(id, new)
                        groupsChanged()
                    }
                }
            },
            if (custom == null) "Ocultar" to {
                edit(edits().hide(id))
                toast("$name quedó oculto. Lo podés volver a mostrar desde el menú de la lista")
            } else "Borrar el grupo" to { confirmRemove(custom) },
        ), selected)
    }

    private fun confirmRemove(custom: CustomGroup) {
        AlertDialog.Builder(this)
            .setMessage("¿Borrar el grupo “${custom.name}”? Los canales siguen en la lista.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Borrar") { _, _ ->
                store.removeCustomGroup(custom.id)
                groupsChanged()
            }
            .show()
    }

    private fun showGroupsMenu() {
        val list = store.activeList()
        val current = edits()
        val options = ArrayList<Pair<String, () -> Unit>>()
        options += "+ Crear un grupo…" to { createGroup() }
        val hidden = current.hidden.filter { it in byGroup }
        if (list != null && hidden.isNotEmpty()) options += "Mostrar un grupo oculto…" to {
            menu("¿Qué grupo querés mostrar?", hidden.map { id ->
                (current.names[id] ?: label(id)) to {
                    store.setGroupEdits(list.id, edits().show(id))
                    groupsChanged()
                }
            })
        }
        if (list != null && current != GroupEdits()) options += "Volver a los grupos originales" to {
            AlertDialog.Builder(this)
                .setMessage("Se deshacen el orden, los nombres y los grupos ocultos de “${list.name}”. Los grupos que creaste se conservan.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Volver") { _, _ ->
                    store.setGroupEdits(list.id, GroupEdits())
                    groupsChanged()
                }
                .show()
            Unit
        }
        menu("Grupos", options)
    }

    private fun askName(title: String, initial: String, onName: (String) -> Unit) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setText(initial)
            setSelection(text.length)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ -> onName(input.text.toString().trim().take(40)) }
            .show()
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            action == EditorInfo.IME_ACTION_DONE
        }
    }

    // ---- Menú de listas ----

    private fun showListsMenu() {
        val lists = store.lists()
        val active = store.activeList()
        val options = ArrayList<Pair<String, () -> Unit>>()
        for (l in lists) {
            val mark = if (l.id == active?.id) "● " else "○ "
            options += "$mark${l.name} (${l.count} canales)" to { store.select(l.id); group = ALL; search.setText(""); reload(); refreshIfOld() }
        }
        options += "+ Agregar lista" to ::openAdd
        if (lists.none { it.url == YouTube.CAMERAS_URL }) options += "+ Agregar “${YouTube.CAMERAS_NAME}” (YouTube)" to ::addCameras
        if (active != null) {
            options += "Actualizar ${active.name} ahora" to { refresh(active, silent = false) }
            options += "Grupos: crear o mostrar ocultos…" to ::showGroupsMenu
            options += "Borrar una lista…" to ::showRemoveMenu
            options += "Arrancar en el último canal: ${if (store.startOnLast) "sí" else "no"}" to {
                store.startOnLast = !store.startOnLast
                toast(if (store.startOnLast) "Al abrir la app vas directo al último canal" else "Al abrir la app vas a la lista de canales")
            }
        }
        menu("Mis listas", options)
    }

    private fun addCameras() {
        toast("Descargando ${YouTube.CAMERAS_NAME}…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { store.add(YouTube.CAMERAS_NAME, YouTube.CAMERAS_URL) } }
            result.onSuccess {
                group = ALL
                search.setText("")
                reload()
                toast("Lista agregada: ${it.count} cámaras")
            }.onFailure { toast("No se pudo agregar: ${friendly(it)}") }
        }
    }

    private fun showRemoveMenu() = menu("¿Qué lista querés borrar?", store.lists().map { list ->
        list.name to {
            AlertDialog.Builder(this)
                .setMessage("¿Borrar “${list.name}”? Tus favoritos se conservan.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Borrar") { _, _ ->
                    store.remove(list.id)
                    reload()
                }
                .show()
            Unit
        }
    })

    private fun menu(title: String, options: List<Pair<String, () -> Unit>>, selected: Int = 0) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }
            .show()
        if (selected > 0) dialog.listView.setSelection(selected)
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}

/** Las listas de iptv-org traen las categorías en inglés. */
private val LABELS = mapOf(
    "animation" to "Animación", "auto" to "Autos", "business" to "Negocios", "classic" to "Clásicos",
    "comedy" to "Comedia", "cooking" to "Cocina", "culture" to "Cultura", "documentary" to "Documentales",
    "education" to "Educación", "entertainment" to "Entretenimiento", "family" to "Familia",
    "interactive" to "Interactivo", "kids" to "Infantiles", "legislative" to "Legislativo",
    "lifestyle" to "Estilo de vida", "movies" to "Películas", "music" to "Música", "news" to "Noticias",
    "outdoor" to "Aire libre", "public" to "Públicos", "relax" to "Relax", "religious" to "Religiosos",
    "science" to "Ciencia", "shop" to "Compras", "sports" to "Deportes", "travel" to "Viajes",
    "weather" to "Clima", "woman" to "Mujer",
)

private fun label(group: String) = if (group == NO_GROUP) "Sin categoría" else LABELS[group.lowercase()] ?: group
