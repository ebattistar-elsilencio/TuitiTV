package com.tuiti.tv

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load

data class Group(val id: String, val label: String, val count: Int)

class GroupAdapter(
    private val onMenu: (Group) -> Unit,
    private val onSelect: (Group) -> Unit,
) : RecyclerView.Adapter<GroupAdapter.Holder>() {
    var items: List<Group> = emptyList()
        private set
    var selected = 0
        private set

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.name)
        val count: TextView = view.findViewById(R.id.count)
    }

    fun submit(groups: List<Group>, selectedIndex: Int) {
        items = groups
        selected = selectedIndex
        notifyDataSetChanged()
    }

    fun updateCount(index: Int, count: Int) {
        items = items.toMutableList().also { it[index] = it[index].copy(count = count) }
        notifyItemChanged(index, Unit) // con payload no se recrea la vista y no se pierde el foco
    }

    private fun select(index: Int) {
        if (index == selected || index !in items.indices) return
        val old = selected
        selected = index
        // Se llama desde el cambio de foco, a veces en medio de un layout: por eso el post.
        recycler?.post {
            notifyItemChanged(old, Unit)
            notifyItemChanged(index, Unit)
        }
        onSelect(items[index])
    }

    private var recycler: RecyclerView? = null
    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) { recycler = recyclerView }
    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) { recycler = null }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val holder = Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_group, parent, false))
        holder.itemView.setOnFocusChangeListener { _, focused -> if (focused) select(holder.bindingAdapterPosition) }
        holder.itemView.setOnClickListener { select(holder.bindingAdapterPosition) }
        holder.itemView.setOnLongClickListener {
            items.getOrNull(holder.bindingAdapterPosition)?.let(onMenu)
            true
        }
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val group = items[position]
        holder.name.text = group.label
        holder.count.text = group.count.toString()
        holder.itemView.isActivated = position == selected
    }

    override fun getItemCount() = items.size
}

class ChannelAdapter(
    private val columns: Int,
    private val isFavorite: (Channel) -> Boolean,
    private val onPlay: (Int) -> Unit,
    private val onMenu: (Channel) -> Unit,
    private val onLeftEdge: () -> Unit,
) : RecyclerView.Adapter<ChannelAdapter.Holder>() {
    var items: List<Channel> = emptyList()
        private set

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.name)
        val initials: TextView = view.findViewById(R.id.initials)
        val logo: ImageView = view.findViewById(R.id.logo)
        val star: View = view.findViewById(R.id.star)
    }

    fun submit(channels: List<Channel>) {
        items = channels
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val holder = Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_channel, parent, false))
        holder.itemView.setOnClickListener {
            holder.bindingAdapterPosition.takeIf { it >= 0 }?.let(onPlay)
        }
        holder.itemView.setOnLongClickListener {
            items.getOrNull(holder.bindingAdapterPosition)?.let(onMenu)
            true
        }
        holder.itemView.setOnKeyListener { _, key, event ->
            // Vuelve al grupo elegido, no al que quede más cerca en pantalla.
            val atEdge = key == KeyEvent.KEYCODE_DPAD_LEFT && holder.bindingAdapterPosition % columns == 0
            if (atEdge && event.action == KeyEvent.ACTION_DOWN) onLeftEdge()
            atEdge
        }
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) onBindViewHolder(holder, position) else bindStar(holder, items[position])
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val channel = items[position]
        holder.name.text = channel.name
        holder.initials.text = channel.name.split(' ').filter { it.firstOrNull()?.isLetterOrDigit() == true }
            .take(2).joinToString("") { it.take(1).uppercase() }
        holder.initials.visibility = View.VISIBLE
        holder.logo.dispose()
        holder.logo.setImageDrawable(null)
        if (channel.logo.isNotEmpty()) {
            holder.logo.load(channel.logo) {
                listener(onSuccess = { _, _ -> holder.initials.visibility = View.INVISIBLE })
            }
        }
        bindStar(holder, channel)
    }

    private fun bindStar(holder: Holder, channel: Channel) {
        holder.star.visibility = if (isFavorite(channel)) View.VISIBLE else View.GONE
    }

    override fun getItemCount() = items.size
}
