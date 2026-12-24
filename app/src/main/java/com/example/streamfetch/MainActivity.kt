package com.example.streamfetch

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.streamfetch.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

  private lateinit var binding: ActivityMainBinding
  private lateinit var formatAdapter: FormatAdapter
  private var lastResult: VideoExtractor.Result? = null

  private val requestPermission = registerForActivityResult(
    ActivityResultContracts.RequestPermission()
  ) { /* Notification / storage permission result; download still works without notifications. */ }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    binding = ActivityMainBinding.inflate(layoutInflater)
    setContentView(binding.root)

    formatAdapter = FormatAdapter { option ->
      val title = lastResult?.title ?: "video"
      DownloadManager.enqueue(
        option = option,
        title = title,
        connections = binding.seekConnections.progress + 2,
        wifiOnly = binding.switchWifiOnly.isChecked
      )
      DownloadService.start(this)
      Toast.makeText(this, "ডাউনলোড শুরু হয়েছে • ডাউনলোডস-এ দেখুন", Toast.LENGTH_SHORT).show()
    }
    binding.formatRecycler.layoutManager = LinearLayoutManager(this)
    binding.formatRecycler.adapter = formatAdapter

    binding.seekConnections.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
      override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
        binding.connectionsLabel.text = getString(R.string.connections_label, progress + 2)
      }
      override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {}
      override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {}
    })
    binding.connectionsLabel.text = getString(R.string.connections_label, binding.seekConnections.progress + 2)

    binding.formatToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
      if (isChecked) showFormats()
    }

    binding.btnPaste.setOnClickListener {
      val clip = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
      clip?.primaryClip?.getItemAt(0)?.text?.toString()?.let {
        binding.inputUrl.setText(it.trim())
        binding.inputUrl.setSelection(it.length)
      }
    }

    binding.btnLoad.setOnClickListener { loadVideo() }
    binding.btnDownloads.setOnClickListener {
      startActivity(Intent(this, DownloadsActivity::class.java))
    }

    askPermissions()
  }

  private fun askPermissions() {
    if (Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
      PackageManager.PERMISSION_GRANTED
    ) {
      requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    if (Build.VERSION.SDK_INT < 29 &&
      ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
      PackageManager.PERMISSION_GRANTED
    ) {
      requestPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }
  }

  private fun loadVideo() {
    val url = binding.inputUrl.text?.toString()?.trim().orEmpty()
    if (url.isEmpty()) {
      binding.inputUrl.error = "লিংক দিন"
      return
    }
    binding.loading.visibility = View.VISIBLE
    binding.statusText.visibility = View.GONE
    binding.videoTitle.visibility = View.GONE
    binding.formatToggle.visibility = View.GONE
    binding.formatRecycler.visibility = View.GONE
    binding.btnLoad.isEnabled = false

    lifecycleScope.launch {
      val result = withContext(Dispatchers.IO) {
        runCatching { VideoExtractor.extract(url) }
      }
      binding.loading.visibility = View.GONE
      binding.btnLoad.isEnabled = true

      result.onSuccess { info ->
        lastResult = info
        binding.videoTitle.text = buildString {
          append(info.title)
          if (info.uploader.isNotBlank()) append("\n${info.uploader}")
          if (info.durationSec > 0) append(" • ${formatDuration(info.durationSec)}")
        }
        binding.videoTitle.visibility = View.VISIBLE
        binding.formatToggle.visibility = View.VISIBLE
        binding.formatRecycler.visibility = View.VISIBLE
        binding.btnVideo.isChecked = true
        showFormats()
      }.onFailure { e ->
        binding.statusText.text = when {
          e.message?.contains("429", ignoreCase = true) == true ->
            "YouTube বট-চেক (429)। কিছুক্ষণ পর আবার চেষ্টা করুন।"
          e is IllegalArgumentException -> e.message
          else -> "ফরম্যাট লোড করা যায়নি: ${e.message}"
        }
        binding.statusText.visibility = View.VISIBLE
      }
    }
  }

  private fun showFormats() {
    val all = lastResult?.formats ?: return
    val audioSelected = binding.btnAudio.isChecked
    val filtered = if (audioSelected) {
      all.filter { it.kind == VideoExtractor.Kind.AUDIO_ONLY }
    } else {
      all.filter { it.kind != VideoExtractor.Kind.AUDIO_ONLY }
    }
    formatAdapter.setItems(filtered)
  }

  private fun formatDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
  }
}
