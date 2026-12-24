package com.example.streamfetch

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.streamfetch.databinding.ItemFormatBinding

class FormatAdapter(
  private val onClick: (VideoExtractor.FormatOption) -> Unit
) : RecyclerView.Adapter<FormatAdapter.ViewHolder>() {

  private val items = mutableListOf<VideoExtractor.FormatOption>()

  fun setItems(newItems: List<VideoExtractor.FormatOption>) {
    items.clear()
    items.addAll(newItems)
    notifyDataSetChanged()
  }

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
    val binding = ItemFormatBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    return ViewHolder(binding)
  }

  override fun onBindViewHolder(holder: ViewHolder, position: Int) =
    holder.bind(items[position])

  override fun getItemCount(): Int = items.size

  inner class ViewHolder(private val binding: ItemFormatBinding) : RecyclerView.ViewHolder(binding.root) {
    fun bind(item: VideoExtractor.FormatOption) {
      binding.formatTitle.text = item.title
      binding.formatDetail.text = item.detail
      binding.btnDownload.setOnClickListener { onClick(item) }
    }
  }
}
