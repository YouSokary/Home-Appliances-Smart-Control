package com.cse322.homeappliances

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.cse322.homeappliances.databinding.ItemDoorLogBinding

class DoorLogAdapter : RecyclerView.Adapter<DoorLogAdapter.ViewHolder>() {

    private val items = mutableListOf<DoorLogEntry>()

    fun submitList(entries: List<DoorLogEntry>) {
        items.clear()
        items.addAll(entries)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemDoorLogBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(
        private val binding: ItemDoorLogBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: DoorLogEntry) {
            val ctx = binding.root.context
            binding.tvEventTime.text = entry.timestamp
            binding.tvEventState.text = entry.state.name

            if (entry.state == DoorState.OPEN) {
                binding.tvEventState.setBackgroundResource(R.drawable.bg_pill_red)
                binding.tvEventState.setTextColor(
                    ContextCompat.getColor(ctx, R.color.accent_red)
                )
            } else {
                binding.tvEventState.setBackgroundResource(R.drawable.bg_pill_green)
                binding.tvEventState.setTextColor(
                    ContextCompat.getColor(ctx, R.color.accent_green)
                )
            }
        }
    }
}
