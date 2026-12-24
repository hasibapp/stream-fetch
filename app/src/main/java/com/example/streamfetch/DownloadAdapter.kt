package com.example.streamfetch

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.streamfetch.databinding.ItemDownloadBinding

class DownloadAdapter(
  private val onOpen: (String) -> Unit
) : ListAdapter<DownloadItem, DownloadAdapter.ViewHolder>(DiffCallback) {

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
    val binding = ItemDownloadBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    return ViewHolder(binding)
  }

  override fun onBindViewHolder(holder: ViewHolder, position: Int) =
    holder.bind(getItem(position))

  inner class ViewHolder(private val binding: ItemDownloadBinding) : RecyclerView.ViewHolder(binding.root) {
    fun bind(item: DownloadItem) {
      val ctx = binding.root.context
      binding.itemTitle.text = item.title
      binding.itemLabel.text = item.label

      val active = item.status == DownloadItem.Status.DOWNLOADING ||
        item.status == DownloadItem.Status.QUEUED ||
        item.status == DownloadItem.Status.MUXING
      val pausedOrFailed = item.status == DownloadItem.Status.PAUSED ||
        item.status == DownloadItem.Status.FAILED

      binding.itemProgress.progress = when {
        item.status == DownloadItem.Status.COMPLETED -> 100
        item.total > 0 -> (item.downloaded * 100 / item.total).toInt().coerceIn(0, 99)
        else -> 0
      }

      val statusText = when (item.status) {
        DownloadItem.Status.QUEUED -> ctx.getString(R.string.status_queued)
        DownloadItem.Status.DOWNLOADING -> ctx.getString(R.string.status_downloading)
        DownloadItem.Status.MUXING -> ctx.getString(R.string.status_muxing)
        DownloadItem.Status.PAUSED -> ctx.getString(R.string.status_paused)
        DownloadItem.Status.COMPLETED -> ctx.getString(R.string.status_completed)
        DownloadItem.Status.FAILED -> ctx.getString(R.string.status_failed)
      }
      val speed = if (active && item.speedBps > 0) " • ${VideoExtractor.formatSize(item.speedBps)}/s" else ""
      val size = if (item.total > 0) " • ${VideoExtractor.formatSize(item.downloaded)} / ${VideoExtractor.formatSize(item.total)}" else ""
      binding.itemStats.text = if (item.error != null) {
        "$statusText: ${item.error}"
      } else {
        "$statusText${speed}${size}"
      }

      binding.btnPause.visibility = if (active || pausedOrFailed) android.view.View.VISIBLE else android.view.View.GONE
      binding.btnPause.text = if (pausedOrFailed) ctx.getString(R.string.resume) else ctx.getString(R.string.pause)
      binding.btnPause.setOnClickListener {
        if (pausedOrFailed) DownloadManager.resume(item.id) else DownloadManager.pause(item.id)
      }

      binding.btnCancel.visibility = if (item.status == DownloadItem.Status.COMPLETED) android.view.View.GONE else android.view.View.VISIBLE
      binding.btnCancel.setOnClickListener { DownloadManager.cancel(item.id) }

      binding.btnOpen.visibility = if (item.status == DownloadItem.Status.COMPLETED && item.savedUri != null)
        android.view.View.VISIBLE else android.view.View.GONE
      binding.btnOpen.setOnClickListener { onOpen(item.id) }
    }
  }

  private object DiffCallback : DiffUtil.ItemCallback<DownloadItem>() {
    override fun areItemsTheSame(oldItem: DownloadItem, newItem: DownloadItem): Boolean =
      oldItem.id == newItem.id

    override fun areContentsTheSame(oldItem: DownloadItem, newItem: DownloadItem): Boolean =
      oldItem == newItem
  }
}
