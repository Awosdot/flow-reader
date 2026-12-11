package com.awoo.glideflow

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Series covers: a 2x2 collage of four pages from the first episode.
 * Built once per file in the background, saved as a small JPEG in the app cache, and reused.
 */
object Covers {
    private const val W = 480
    private const val H = 640

    private val locks = ConcurrentHashMap<String, Any>()
    private val bad = HashSet<String>()
    private val fast = Executors.newSingleThreadExecutor()
    private val slow = Executors.newSingleThreadExecutor { r -> Thread(r).apply { priority = Thread.MIN_PRIORITY } }
    private val main = Handler(Looper.getMainLooper())
    private val mem = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private var dir: File? = null

    fun init(c: Context) {
        if (dir == null) dir = File(c.cacheDir, "covers").also { it.mkdirs() }
    }

    private fun key(f: File): String =
        Integer.toHexString(f.path.hashCode()) + "_" + f.length() + "_" + f.lastModified()

    private fun diskFile(f: File): File? = dir?.let { File(it, key(f) + ".jpg") }

    /** Cover for one PDF. Calls back on the main thread, with null if the PDF cannot be read. */
    fun get(f: File, done: (Bitmap?) -> Unit) {
        val hit = mem.get(key(f))
        if (hit != null) {
            done(hit)
            return
        }
        fast.execute {
            val b = obtain(f)
            main.post { done(b) }
        }
    }

    /** Build any missing covers quietly, so the shelf is ready before you scroll to them. */
    fun prewarm(files: List<File>) {
        for (f in files) {
            slow.execute {
                val d = diskFile(f)
                if (d != null && !d.exists()) obtain(f)
            }
        }
    }

    fun forget(f: File) {
        diskFile(f)?.delete()
        mem.remove(key(f))
    }

    private fun obtain(f: File): Bitmap? {
        val k = key(f)
        val lock = locks.getOrPut(k) { Any() }
        synchronized(lock) {
            val m = mem.get(k)
            if (m != null) return m
            val d = diskFile(f)
            if (d != null && d.exists()) {
                val b = BitmapFactory.decodeFile(d.path)
                if (b != null) {
                    mem.put(k, b)
                    return b
                }
            }
            synchronized(bad) { if (k in bad) return null }
            val b = try {
                build(f)
            } catch (t: Throwable) {
                null
            }
            if (b == null) {
                synchronized(bad) { bad.add(k) }
                return null
            }
            if (d != null) {
                try {
                    val tmp = File(d.path + ".tmp")
                    FileOutputStream(tmp).use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                    tmp.renameTo(d)
                } catch (t: Throwable) {
                }
            }
            mem.put(k, b)
            return b
        }
    }

    private fun picks(n: Int): List<Int> =
        if (n <= 4) (0 until n).toList() else listOf(0, n / 4, n / 2, (n * 3) / 4)

    private fun build(f: File): Bitmap? {
        val pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            val r = PdfRenderer(pfd)
            try {
                val n = r.pageCount
                if (n <= 0) return null
                val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
                out.eraseColor(Color.parseColor("#9AA0AE"))
                val c = Canvas(out)
                val ps = picks(n)
                if (ps.size == 1) {
                    c.drawBitmap(tile(r, ps[0], W, H), 0f, 0f, null)
                } else {
                    val tw = W / 2
                    val th = H / 2
                    for ((i, pg) in ps.withIndex()) {
                        val x = (i % 2) * tw
                        val y = (i / 2) * th
                        c.drawBitmap(tile(r, pg, tw - 2, th - 2), x.toFloat() + 1f, y.toFloat() + 1f, null)
                    }
                }
                return out
            } finally {
                r.close()
            }
        } finally {
            pfd.close()
        }
    }

    /** The top part of one page, scaled to the tile's width. Tall strips are cropped, not squashed. */
    private fun tile(r: PdfRenderer, page: Int, w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.WHITE)
        val p = r.openPage(page)
        try {
            val s = w.toFloat() / p.width
            val m = Matrix()
            m.setScale(s, s)
            p.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        } finally {
            p.close()
        }
        return b
    }
}
