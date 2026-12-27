package com.tuiti.tv

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Normalizer

private const val FAVORITES = "\u0000favoritos"
private const val ALL = "\u0000todos"
private const val NO_GROUP = "\u0000sin"
private const val COLUMNS = 4
private const val DAY_MS = 24 * 60 * 60 * 1000L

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

    private lateinit var listsButton: TextView
    private lateinit var search: EditText
    private lateinit var empty: TextView
    private lateinit var groupsView: RecyclerView
    private lateinit var channelsView: RecyclerView

    private val groupAdapter = GroupAdapter { selected ->
        group = selected.id
        if (search.text.isNotEmpty()) search.setText("") else showChannels(150)
    }
    private val channelAdapter = ChannelAdapter(
        COLUMNS,
        isFavorite = { store.isFavorite(it) },
        onPlay = ::play,
        onFavorite = ::toggleFavorite,
        onLeftEdge = ::focusGroup,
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
            val loaded = withContext(Dispatchers.Default) {
                val all = list?.let { store.channels(it.id) }.orEmpty()
                store.syncFavorites(all)
                val grouped = LinkedHashMap<String, MutableList<Channel>>()
                for (c in all) for (g in c.groups.ifEmpty { listOf(NO_GROUP) }) grouped.getOrPut(g) { ArrayList() }.add(c)
                Triple(all, all.map { normalize(it.name) }, grouped)
            }
            channels = loaded.first
            searchNames = loaded.second
            byGroup = loaded.third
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
        groups += byGroup.filterKeys { it != NO_GROUP }.map { (id, list) -> Group(id, label(id), list.size) }
            .sortedBy { normalize(it.label) }
        byGroup[NO_GROUP]?.let { groups += Group(NO_GROUP, "Sin categoría", it.size) }

        val hadFocus = groupsView.hasFocus()
        val index = groups.indexOfFirst { it.id == group }.takeIf { it >= 0 } ?: 1
        group = groups[index].id
        groupAdapter.submit(groups, index)
        if (hadFocus || currentFocus == null || currentFocus === listsButton) focusGroup()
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
                else -> byGroup[group].orEmpty()
            }
            channelAdapter.submit(result)
            channelsView.scrollToPosition(0)
            empty.visibility = if (result.isEmpty()) View.VISIBLE else View.GONE
            empty.text = when {
                query.isNotEmpty() -> "Ningún canal coincide con la búsqueda"
                group == FAVORITES -> "Todavía no tenés favoritos.\nMantené OK sobre un canal para agregarlo."
                else -> "Agregá una lista para ver canales"
            }
        }
    }

    private fun focusGroup() {
        val index = groupAdapter.selected
        groupsView.scrollToPosition(index)
        groupsView.post { groupsView.findViewHolderForAdapterPosition(index)?.itemView?.requestFocus() }
    }

    private fun toggleFavorite(channel: Channel) {
        toast(if (store.toggleFavorite(channel)) "Agregado a favoritos" else "Quitado de favoritos")
        groupAdapter.updateCount(0, store.favorites().size)
    }

    /** Al volver del reproductor pudieron cambiar los favoritos; el foco queda donde estaba. */
    private fun updateFavorites() {
        if (groupAdapter.itemCount > 0) groupAdapter.updateCount(0, store.favorites().size)
        channelAdapter.notifyItemRangeChanged(0, channelAdapter.itemCount, Unit)
    }

    private fun play(index: Int) {
        app.queue = channelAdapter.items
        startActivity(PlayerActivity.intent(this, index))
    }

    private fun resumeLast(last: Channel) {
        lifecycleScope.launch {
            val all = withContext(Dispatchers.Default) { store.activeList()?.let { store.channels(it.id) }.orEmpty() }
            val index = all.indexOfFirst { it.key == last.key }
            app.queue = if (index >= 0) all else listOf(last)
            startActivity(PlayerActivity.intent(this@MainActivity, maxOf(index, 0)))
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
        if (active != null) {
            options += "Actualizar ${active.name} ahora" to { refresh(active, silent = false) }
            options += "Borrar una lista…" to ::showRemoveMenu
            options += "Arrancar en el último canal: ${if (store.startOnLast) "sí" else "no"}" to {
                store.startOnLast = !store.startOnLast
                toast(if (store.startOnLast) "Al abrir la app vas directo al último canal" else "Al abrir la app vas a la lista de canales")
            }
        }
        menu("Mis listas", options)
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

    private fun menu(title: String, options: List<Pair<String, () -> Unit>>) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }
            .show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}

private val ACCENTS = Regex("\\p{Mn}+")

private fun normalize(text: String) = ACCENTS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase()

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

private fun label(group: String) = LABELS[group.lowercase()] ?: group
