package com.example.streamfetch

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.streamfetch.databinding.ActivityDownloadsBinding
import kotlinx.coroutines.launch

class DownloadsActivity : AppCompatActivity() {
  private lateinit var binding: ActivityDownloadsBinding
  private lateinit var adapter: DownloadAdapter

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    binding = ActivityDownloadsBinding.inflate(layoutInflater)
    setContentView(binding.root)

    adapter = DownloadAdapter(onOpen = { id -> openItem(id) })
    binding.downloadRecycler.layoutManager = LinearLayoutManager(this)
    binding.downloadRecycler.adapter = adapter
    binding.btnBack.setOnClickListener { finish() }

    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.STARTED) {
        DownloadManager.state.collect { list ->
          adapter.submitList(list)
          binding.emptyText.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        }
      }
    }
  }

  private fun openItem(id: String) {
    val item = DownloadManager.state.value.firstOrNull { it.id == id } ?: return
    val uri = runCatching { StorageHelper.uriFor(this, item.savedUri ?: return) }
      .onFailure { Toast.makeText(this, "ফাইল খোলা যায়নি", Toast.LENGTH_SHORT).show() }
      .getOrNull() ?: return
    val intent = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, StorageHelper.mimeFor(item.option.ext))
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
      startActivity(intent)
    } catch (_: ActivityNotFoundException) {
      Toast.makeText(this, "এই ফাইল খোলার অ্যাপ পাওয়া যায়নি", Toast.LENGTH_SHORT).show()
    }
  }
}
