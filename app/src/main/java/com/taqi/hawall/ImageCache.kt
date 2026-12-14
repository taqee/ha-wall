package com.taqi.hawall

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.Executors

/**
 * Disk cache (never RAM) for dashboard images: backgrounds and pictures under /local/ (HA's www folder),
 * /hacsfiles/ and /api/image/serve/. HA sends these without long cache headers, and over plain http its
 * service worker can't run, so normally every start re-requests them.
 *
 * Stale-while-revalidate: a cached image is served from disk instantly, then checked once per app run
 * in the background (ETag / Last-Modified), so a changed background shows up on the next load.
 * Size-capped at [MAX_BYTES]; oldest files go first.
 */
class ImageCache(context: Context) {

    private val dir = File(context.cacheDir, "img").apply { mkdirs() }
    private val bg = Executors.newSingleThreadExecutor()

    init { bg.execute { trim() } }

    /** Called on a WebView IO thread. Returns null to let the WebView load it normally. */
    fun intercept(request: WebResourceRequest, haUrl: String): WebResourceResponse? {
        if (request.method != "GET") return null
        val url = request.url
        if (!isCacheable(url, haUrl)) return null
        val key = sha1(url.toString())
        val body = File(dir, key)
        val meta = File(dir, "$key.meta")
        return try {
            if (body.exists() && meta.exists()) {
                if (checked.add(key)) bg.execute { fetch(url.toString(), body, meta, conditional = true) }
                body.setLastModified(System.currentTimeMillis())   // LRU
            } else if (!fetch(url.toString(), body, meta, conditional = false)) {
                return null
            }
            val mime = meta.readLines().firstOrNull()?.ifBlank { null } ?: "image/*"
            WebResourceResponse(mime, null, body.inputStream())
        } catch (e: Exception) {
            Log.w(TAG, "cache miss for $url: ${e.message}")
            null
        }
    }

    private fun isCacheable(url: Uri, haUrl: String): Boolean {
        if (!url.toString().startsWith(haUrl)) return false
        val path = url.path ?: return false
        if (path.startsWith("/api/image/serve/")) return true
        if (!path.startsWith("/local/") && !path.startsWith("/hacsfiles/")) return false
        return path.substringAfterLast('.', "").lowercase() in IMAGE_EXT
    }

    /** Downloads into [body] (via a temp file) and writes "mime\netag\nlast-modified" to [meta]. */
    private fun fetch(url: String, body: File, meta: File, conditional: Boolean): Boolean {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 30_000
            if (conditional) {
                val m = runCatching { meta.readLines() }.getOrDefault(emptyList())
                m.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { conn.setRequestProperty("If-None-Match", it) }
                m.getOrNull(2)?.takeIf { it.isNotBlank() }?.let { conn.setRequestProperty("If-Modified-Since", it) }
            }
            val code = conn.responseCode
            if (code == 304) return true
            if (code != 200) return false
            val tmp = File(dir, body.name + ".tmp")
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (!tmp.renameTo(body)) { tmp.delete(); return false }
            val mime = conn.contentType?.substringBefore(';')?.trim().orEmpty()
            meta.writeText("$mime\n${conn.getHeaderField("ETag").orEmpty()}\n${conn.getHeaderField("Last-Modified").orEmpty()}")
            return true
        } catch (e: Exception) {
            return false
        } finally {
            conn.disconnect()
        }
    }

    private fun trim() {
        val files = dir.listFiles()?.filter { !it.name.endsWith(".meta") }?.sortedByDescending { it.lastModified() } ?: return
        var total = 0L
        for (f in files) {
            total += f.length()
            if (total > MAX_BYTES || f.name.endsWith(".tmp")) {
                f.delete(); File(dir, f.name + ".meta").delete()
            }
        }
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "ImageCache"
        private const val MAX_BYTES = 80L * 1024 * 1024
        private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "svg", "avif", "bmp")
        /** Keys already revalidated in this app run. */
        private val checked: MutableSet<String> = Collections.synchronizedSet(HashSet())
    }
}
