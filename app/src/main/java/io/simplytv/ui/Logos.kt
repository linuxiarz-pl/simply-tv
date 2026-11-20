package io.simplytv.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import io.simplytv.Server
import java.util.concurrent.Executors

/** Channel logos from the server, loaded in the background and kept in memory. */
object Logos {
    private val cache = LruCache<String, Bitmap>(200)
    private val missing = HashSet<String>()
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    fun load(ctx: Context, icon: String, view: ImageView, srv: io.simplytv.ServerConfig = io.simplytv.ServerConfig.load(ctx)) {
        val url = Server.iconUrl(ctx, icon, srv)
        view.tag = url
        if (url == null) {
            view.setImageDrawable(null)
            return
        }
        cache.get(url)?.let {
            view.setImageBitmap(it)
            return
        }
        view.setImageDrawable(null)
        if (synchronized(missing) { url in missing }) return
        pool.execute {
            val bmp = try {
                Server.download(url, auth = srv)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            } catch (_: Exception) {
                null
            }
            if (bmp == null) {
                synchronized(missing) { missing.add(url) }
                return@execute
            }
            cache.put(url, bmp)
            main.post { if (view.tag == url) view.setImageBitmap(bmp) }
        }
    }
}
