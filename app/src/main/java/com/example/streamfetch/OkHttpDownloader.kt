package com.example.streamfetch

import android.content.Context
import android.content.SharedPreferences
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * OkHttp-backed Downloader for NewPipeExtractor. Reuses one connection pool and keeps
 * consent cookies so extraction works reliably across requests.
 */
class OkHttpDownloader(context: Context) : Downloader() {

  val client: OkHttpClient = OkHttpClient.Builder()
    .cookieJar(PrefCookieJar(context.getSharedPreferences("cookies", Context.MODE_PRIVATE)))
    .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
    .dispatcher(Dispatcher().apply {
      maxRequests = 16
      maxRequestsPerHost = 8
    })
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .followRedirects(true)
    .build()

  override fun execute(request: Request): Response {
    val builder = okhttp3.Request.Builder()
      .url(request.url())
      .header("User-Agent", USER_AGENT)

    request.headers().forEach { (name, values) ->
      values.forEach { builder.addHeader(name, it) }
    }

    val body = request.dataToSend()?.toRequestBody("application/json".toMediaType())
    builder.method(request.httpMethod(), body)

    client.newCall(builder.build()).execute().use { res ->
      if (res.code == 429) throw ReCaptchaException("YouTube rate limit (429)", request.url())
      return Response(
        res.code,
        res.message,
        res.headers.toMultimap(),
        res.body?.string(),
        res.request.url.toString()
      )
    }
  }

  private class PrefCookieJar(private val prefs: SharedPreferences) : CookieJar {
    private val cache = ConcurrentHashMap<String, Cookie>()

    init {
      prefs.all.forEach { (_, value) ->
        runCatching {
          val json = JSONObject(value as String)
          val url = json.getString("url").toHttpUrl()
          Cookie.parse(url, json.getString("cookie"))?.let { cache[json.getString("key")] = it }
        }
      }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
      cookies.forEach { cookie ->
        val key = "${cookie.domain}/${cookie.name}"
        if (cookie.expiresAt < System.currentTimeMillis()) {
          cache.remove(key)
          prefs.edit().remove(key).apply()
        } else {
          cache[key] = cookie
          val json = JSONObject()
            .put("url", url.toString())
            .put("cookie", cookie.toString())
            .put("key", key)
          prefs.edit().putString(key, json.toString()).apply()
        }
      }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> =
      cache.values.filter { it.matches(url) }
  }

  companion object {
    const val USER_AGENT =
      "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/125.0.0.0 Mobile Safari/537.36"
  }
}
