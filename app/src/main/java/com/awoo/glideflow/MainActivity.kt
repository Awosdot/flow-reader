package com.awoo.glideflow

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

fun fmtSize(b: Long): String =
    if (b >= 1_000_000_000L) String.format("%.1f GB", b / 1e9) else String.format("%d MB", maxOf(1L, b / 1_000_000L))

class MainActivity : AppCompatActivity() {

    private lateinit var store: PdfStore
    private lateinit var grid: RecyclerView
    private lateinit var message: TextView
    private lateinit var emptyBox: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var sortButton: TextView
    private lateinit var streakView: TextView
    private lateinit var permBox: LinearLayout
    private val shelf = ShelfAdapter()
    private val handler = Handler(Looper.getMainLooper())
    private val observers = ArrayList<FileObserver>()
    private val refreshTask = Runnable { refresh() }
    private var asked = false
    private lateinit var selBar: LinearLayout
    private lateinit var selCount: TextView
    private lateinit var selMark: TextView
    private val selected = LinkedHashSet<String>()
    private var selecting = false
    private var query = ""
    private var allSeries: List<Series> = emptyList()
    private var pendingDelete: List<Pdf>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PdfStore(this)
        Covers.init(applicationContext)
        val fg = ContextCompat.getColor(this, R.color.fg)

        val root = FrameLayout(this)
        root.setBackgroundColor(ContextCompat.getColor(this, R.color.bg))

        val dpWidth = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val spans = maxOf(2, (dpWidth / 170f).toInt())
        grid = RecyclerView(this)
        grid.layoutManager = GridLayoutManager(this, spans)
        grid.adapter = shelf
        grid.clipToPadding = false
        grid.setPadding(dp(8), dp(56), dp(8), dp(16))
        root.addView(grid, FrameLayout.LayoutParams(MATCH, MATCH))

        message = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(fg)
        }
        val chooseButton = Button(this).apply {
            text = "Choose folder"
            setOnClickListener { pickFolder() }
        }
        emptyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            visibility = View.GONE
            addView(message, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(chooseButton, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(24) })
        }
        root.addView(emptyBox, FrameLayout.LayoutParams(MATCH, MATCH))

        sortButton = link("Recent") { toggleSort() }
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(link("Stats") { showStats() })
            addView(link("Find") { askQuery() })
            addView(link("Clean up") { cleanUpRead() })
            addView(sortButton)
            addView(link("Folder") { pickFolder() })
        }
        root.addView(topBar, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(4)
            rightMargin = dp(4)
        })

        selCount = TextView(this).apply {
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(fg)
            setPadding(dp(16), 0, dp(8), 0)
        }
        selMark = link("Mark read") { markSelected() }
        selBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.bg))
            elevation = dp(4).toFloat()
            visibility = View.GONE
            addView(selCount, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(link("Select all") { selectAll() })
            addView(selMark)
            addView(link("Delete") { deleteSelected() })
            addView(link("Cancel") { setSelecting(false) })
        }
        root.addView(selBar, FrameLayout.LayoutParams(MATCH, dp(52), Gravity.TOP))

        streakView = TextView(this).apply {
            textSize = 13f
            setTextColor(fg)
            alpha = 0.7f
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        root.addView(streakView, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START))

        permBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            visibility = View.GONE
        }
        val permText = TextView(this).apply {
            text = "Glide Flow needs access to your files so it can find the PDFs Telegram downloads. It has no internet access, and only deletes files when you tell it to."
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(fg)
        }
        val permButton = Button(this).apply {
            text = "Allow access"
            setOnClickListener { askPermission() }
        }
        permBox.addView(permText, LinearLayout.LayoutParams(MATCH, WRAP))
        permBox.addView(permButton, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(24) })
        root.addView(permBox, FrameLayout.LayoutParams(MATCH, MATCH))

        setContentView(root)

        if (!hasPermission()) askPermission()
    }

    private fun hasPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED

    private fun askPermission() {
        val blocked = asked && !ActivityCompat.shouldShowRequestPermissionRationale(
            this, Manifest.permission.READ_EXTERNAL_STORAGE
        )
        if (blocked) {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.parse("package:$packageName"))
            )
        } else {
            asked = true
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 1
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2) {
            val files = pendingDelete
            pendingDelete = null
            if (files != null && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                doDelete(files)
            } else if (files != null) {
                Toast.makeText(this, "Allow file access to delete files", Toast.LENGTH_LONG).show()
            }
            return
        }
        refresh()
        startWatching()
    }

    override fun onBackPressed() {
        if (selecting) setSelecting(false) else super.onBackPressed()
    }

    override fun onStart() {
        super.onStart()
        refresh()
        startWatching()
    }

    override fun onStop() {
        super.onStop()
        stopWatching()
        handler.removeCallbacks(refreshTask)
    }

    private fun startWatching() {
        stopWatching()
        if (!hasPermission()) return
        for (dir in store.folders()) {
            val o = object : FileObserver(dir, CLOSE_WRITE or MOVED_TO or CREATE) {
                override fun onEvent(event: Int, path: String?) {
                    if (path != null && path.endsWith(".pdf", ignoreCase = true)) {
                        // Wait for the file to settle, then refresh
                        handler.removeCallbacks(refreshTask)
                        handler.postDelayed(refreshTask, 2500)
                    }
                }
            }
            o.startWatching()
            observers.add(o)
        }
    }

    private fun stopWatching() {
        for (o in observers) o.stopWatching()
        observers.clear()
    }

    private fun refresh() {
        if (!hasPermission()) {
            permBox.visibility = View.VISIBLE
            grid.visibility = View.GONE
            emptyBox.visibility = View.GONE
            topBar.visibility = View.GONE
            streakView.visibility = View.GONE
            return
        }
        permBox.visibility = View.GONE
        topBar.visibility = if (selecting) View.GONE else View.VISIBLE
        streakView.visibility = if (selecting) View.GONE else View.VISIBLE
        sortButton.text = if (store.sortMode() == "az") "A to Z" else "Recent"
        val streak = store.streak()
        val streakText = if (streak > 0) "$streak day streak" else ""
        streakView.text = if (query.isNotEmpty()) streakText + (if (streakText.isEmpty()) "" else "   ") + "Search: $query" else streakText
        allSeries = store.series()
        selected.retainAll(allSeries.map { it.key }.toSet())
        val list = if (query.isEmpty()) allSeries else allSeries.filter { it.name.contains(query, ignoreCase = true) }
        shelf.submit(list)
        updateSelBar()
        Covers.prewarm(allSeries.map { it.episodes.first().file })
        if (list.isEmpty()) {
            grid.visibility = View.GONE
            emptyBox.visibility = View.VISIBLE
            message.text = if (allSeries.isNotEmpty()) "Nothing matches \"$query\"." else
                "No PDFs found yet.\n\nLooking in:\n" + store.describe() +
                "\n\nIf your Telegram PDFs are somewhere else, tap Choose folder."
        } else {
            emptyBox.visibility = View.GONE
            grid.visibility = View.VISIBLE
        }
        // Folder may have been created since last time
        if (observers.isEmpty()) startWatching()
    }

    private fun link(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent))
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setOnClickListener { onClick() }
    }

    private fun toggleSort() {
        store.setSortMode(if (store.sortMode() == "az") "recent" else "az")
        refresh()
    }

    private fun showStats() {
        val files = allSeries.flatMap { it.episodes }
        val lib = "Library: ${allSeries.size} series, ${files.size} episodes, ${fmtSize(files.sumOf { it.file.length() })}\n\n"
        AlertDialog.Builder(this)
            .setTitle("Your reading")
            .setMessage(lib + store.statsText() + "\n\nTip: long press a series to select it, then mark it read or delete it. Clean up deletes every episode you have read.")
            .setPositiveButton("Close", null)
            .show()
    }

    private fun pickFolder() {
        FolderPicker.show(this, store) {
            refresh()
            startWatching()
        }
    }

    private fun open(pdf: Pdf) {
        startActivity(Intent(this, ReaderActivity::class.java).putExtra("path", pdf.file.path))
    }

    // Search

    private fun askQuery() {
        val input = EditText(this).apply {
            setText(query)
            setSingleLine()
            hint = "Part of a title"
            setPadding(dp(24), dp(16), dp(24), dp(16))
        }
        AlertDialog.Builder(this)
            .setTitle("Find a series")
            .setView(input)
            .setPositiveButton("Search") { _, _ ->
                query = input.text.toString().trim()
                refresh()
            }
            .setNeutralButton("Clear") { _, _ ->
                query = ""
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Selecting and deleting

    private fun setSelecting(on: Boolean) {
        selecting = on
        if (!on) selected.clear()
        selBar.visibility = if (on) View.VISIBLE else View.GONE
        topBar.visibility = if (on) View.GONE else View.VISIBLE
        streakView.visibility = if (on) View.GONE else View.VISIBLE
        updateSelBar()
        shelf.notifyDataSetChanged()
    }

    private fun chosen(): List<Series> = allSeries.filter { it.key in selected }

    private fun updateSelBar() {
        val c = chosen()
        selCount.text = if (c.isEmpty()) "Tap to select" else "${c.size} selected"
        val allRead = c.isNotEmpty() && c.all { s -> s.episodes.all { store.isRead(it.file) } }
        selMark.text = if (allRead) "Mark unread" else "Mark read"
    }

    private fun toggle(s: Series, pos: Int) {
        if (!selected.remove(s.key)) selected.add(s.key)
        updateSelBar()
        shelf.notifyItemChanged(pos)
    }

    private fun selectAll() {
        val visible = shelf.current()
        if (selected.containsAll(visible.map { it.key })) selected.clear() else selected.addAll(visible.map { it.key })
        updateSelBar()
        shelf.notifyDataSetChanged()
    }

    private fun markSelected() {
        val c = chosen()
        if (c.isEmpty()) return
        val allRead = c.all { s -> s.episodes.all { store.isRead(it.file) } }
        for (s in c) store.setSeriesRead(s, !allRead)
        setSelecting(false)
        refresh()
    }

    private fun deleteSelected() {
        val c = chosen()
        if (c.isEmpty()) {
            Toast.makeText(this, "Select at least one series first", Toast.LENGTH_SHORT).show()
            return
        }
        val label = if (c.size == 1) "\"${c[0].name}\"" else "${c.size} series"
        confirmDelete(c.flatMap { it.episodes }, label)
    }

    /** Delete every episode you have marked as read, in every series. */
    private fun cleanUpRead() {
        val files = allSeries.flatMap { it.episodes }.filter { store.isRead(it.file) }
        val n = allSeries.count { s -> s.episodes.any { store.isRead(it.file) } }
        if (files.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Clean up")
                .setMessage("Nothing to clean up yet. Finish an episode, or long press a series and choose Mark read, and it will show up here.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        confirmDelete(files, "${files.size} read episodes from $n series")
    }

    private fun confirmDelete(files: List<Pdf>, label: String) {
        val bytes = files.sumOf { it.file.length() }
        AlertDialog.Builder(this)
            .setTitle("Delete ${files.size} files?")
            .setMessage("$label.\n\nThis frees ${fmtSize(bytes)}. The PDFs are removed from your device, and this cannot be undone.")
            .setPositiveButton("Delete") { _, _ -> startDelete(files) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startDelete(files: List<Pdf>) {
        val ok = ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        if (ok) {
            doDelete(files)
        } else {
            pendingDelete = files
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
        }
    }

    private fun doDelete(files: List<Pdf>) {
        Thread {
            var done = 0
            var freed = 0L
            for (p in files) {
                val size = p.file.length()
                if (p.file.delete()) {
                    done++
                    freed += size
                    store.forget(p.file)
                    Covers.forget(p.file)
                }
            }
            val failed = files.size - done
            handler.post {
                var msg = "Deleted $done files, freed ${fmtSize(freed)}"
                if (failed > 0) msg += ". $failed could not be deleted (Android refused)"
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                setSelecting(false)
                refresh()
            }
        }.start()
    }

    /** Episode list for one series: tap any episode to start there. */
    private fun showEpisodes(s: Series) {
        val cont = store.continueEpisode(s)
        val labels = s.episodes.map { p ->
            val base = p.info.label ?: p.file.nameWithoutExtension.replace('_', ' ')
            val page = store.lastPage(p.file)
            val status = when {
                store.isRead(p.file) -> "read"
                page > 0 -> "page ${page + 1}"
                else -> ""
            }
            if (status.isEmpty()) base else "$base   ($status)"
        }.toTypedArray()
        val allRead = s.episodes.all { store.isRead(it.file) }
        val d = AlertDialog.Builder(this)
            .setTitle(s.name)
            .setItems(labels) { _, which -> open(s.episodes[which]) }
            .setNeutralButton(if (allRead) "Mark all unread" else "Mark all read") { _, _ ->
                store.setSeriesRead(s, !allRead)
                refresh()
            }
            .setNegativeButton("Close", null)
            .show()
        val idx = s.episodes.indexOfFirst { it.file.path == cont.file.path }
        if (idx > 0) d.listView.setSelection(idx)
    }

    /** Long press on a card: mark the whole series read or unread, or pick an episode. */
    private fun showSeriesMenu(s: Series) {
        val allRead = s.episodes.all { store.isRead(it.file) }
        val items = ArrayList<String>()
        items.add(if (allRead) "Mark all as unread" else "Mark all as read")
        if (s.episodes.size > 1) items.add("Choose an episode")
        AlertDialog.Builder(this)
            .setTitle(s.name)
            .setItems(items.toTypedArray()) { _, which ->
                if (which == 0) {
                    store.setSeriesRead(s, !allRead)
                    refresh()
                } else {
                    showEpisodes(s)
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    class CardVH(
        val card: LinearLayout,
        val cover: ImageView,
        val badge: TextView,
        val name: TextView,
        val sub: TextView,
        val bar: ProgressBar,
        val action: TextView
    ) : RecyclerView.ViewHolder(card)

    inner class ShelfAdapter : RecyclerView.Adapter<CardVH>() {
        private var items: List<Series> = emptyList()

        fun submit(l: List<Series>) {
            items = l
            notifyDataSetChanged()
        }

        fun current(): List<Series> = items

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardVH {
            val c = parent.context
            val fg = ContextCompat.getColor(c, R.color.fg)
            val night = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

            val card = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (night) "#1E1F24" else "#F1F3F8"))
                    cornerRadius = c.dp(14).toFloat()
                }
                clipToOutline = true
                layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply {
                    setMargins(c.dp(6), c.dp(6), c.dp(6), c.dp(6))
                }
            }
            val cover = ImageView(c).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor(if (night) "#2A2B31" else "#E3E6EE"))
            }
            val badge = TextView(c).apply {
                gravity = Gravity.CENTER
                textSize = 16f
                setTextColor(Color.WHITE)
                visibility = View.GONE
            }
            val coverBox = FrameLayout(c)
            coverBox.addView(cover, FrameLayout.LayoutParams(MATCH, MATCH))
            coverBox.addView(badge, FrameLayout.LayoutParams(c.dp(30), c.dp(30), Gravity.TOP or Gravity.START).apply {
                setMargins(c.dp(8), c.dp(8), 0, 0)
            })
            card.addView(coverBox, LinearLayout.LayoutParams(MATCH, c.dp(190)))

            val body = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(c.dp(10), c.dp(8), c.dp(10), c.dp(10))
            }
            val name = TextView(c).apply {
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(fg)
                minLines = 2
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val sub = TextView(c).apply {
                textSize = 12f
                setTextColor(fg)
                alpha = 0.7f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val bar = ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal)
            val action = TextView(c).apply {
                textSize = 13f
                setTextColor(ContextCompat.getColor(c, R.color.accent))
                setPadding(0, c.dp(8), 0, 0)
            }
            body.addView(name, LinearLayout.LayoutParams(MATCH, WRAP))
            body.addView(sub, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = c.dp(2) })
            body.addView(bar, LinearLayout.LayoutParams(MATCH, c.dp(3)).apply { topMargin = c.dp(8) })
            body.addView(action, LinearLayout.LayoutParams(WRAP, WRAP))
            card.addView(body, LinearLayout.LayoutParams(MATCH, WRAP))
            return CardVH(card, cover, badge, name, sub, bar, action)
        }

        override fun onBindViewHolder(h: CardVH, position: Int) {
            val s = items[position]
            val cont = store.continueEpisode(s)
            val total = s.episodes.size
            val unread = s.episodes.count { !store.isRead(it.file) }

            h.name.text = s.name
            if (total > 1) {
                val lbl = cont.info.label ?: "next"
                h.sub.text = "Continue $lbl  ·  $unread unread"
                h.bar.max = total
                h.bar.progress = total - unread
                h.bar.visibility = View.VISIBLE
                h.action.text = "All $total episodes"
                h.action.visibility = View.VISIBLE
            } else {
                h.sub.text = if (store.isRead(cont.file)) "Read" else "New"
                h.bar.visibility = View.GONE
                h.action.visibility = View.GONE
            }

            h.cover.setImageDrawable(null)
            val coverFile = s.episodes.first().file
            h.cover.tag = coverFile.path
            Covers.get(coverFile) { bmp ->
                if (bmp != null && h.cover.tag == coverFile.path) h.cover.setImageBitmap(bmp)
            }

            val sel = selecting && s.key in selected
            h.badge.visibility = if (selecting) View.VISIBLE else View.GONE
            h.badge.text = if (sel) "\u2713" else ""
            h.badge.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (sel) {
                    setColor(ContextCompat.getColor(h.card.context, R.color.accent))
                    setStroke(h.card.context.dp(2), Color.WHITE)
                } else {
                    setColor(Color.parseColor("#66000000"))
                    setStroke(h.card.context.dp(2), Color.WHITE)
                }
            }
            h.card.alpha = if (selecting && !sel) 0.7f else 1f

            h.card.setOnClickListener {
                val pos = h.adapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                if (selecting) toggle(s, pos) else open(cont)
            }
            h.card.setOnLongClickListener {
                if (!selecting) {
                    selected.add(s.key)
                    setSelecting(true)
                } else {
                    val pos = h.adapterPosition
                    if (pos != RecyclerView.NO_POSITION) toggle(s, pos)
                }
                true
            }
            h.action.setOnClickListener { showEpisodes(s) }
        }
    }
}
