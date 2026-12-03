package com.hakunaa.app.files

import android.content.ContentUris
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.hakunaa.app.R
import com.hakunaa.app.core.CacheManager
import com.hakunaa.app.core.FileUtils
import com.hakunaa.app.core.MediaStoreSaver
import com.hakunaa.app.core.StatusBar
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Files section (v0.1.249, user 2026-12-03).
 *
 * Home → Files. Two tabs:
 * - Files: everything the user SAVED through the app (Movies/Hakunaa,
 *   Music/Hakunaa, Pictures/Hakunaa, Documents/Hakunaa via MediaStore).
 * - Cache: unsaved tool results still sitting in the app cache
 *   (hakunaa_* temp files). Each row has View + Restore; Restore moves
 *   the file to Files. Cache auto-clears after the chosen time
 *   (5min / 10min / 1hr / 2hr / 5hr / 12hr / 24hr, default 5min) —
 *   expired files are deleted when this screen opens and on app start
 *   (CacheManager.cleanExpired), so unwanted cache never piles up.
 *
 * Professional rules: this screen touches ONLY the Files section —
 * no other tool, screen or setting is changed here.
 */
class FilesActivity : AppCompatActivity() {

    private val pinkDark = 0xFFEC407A.toInt()
    private val pinkCard = 0xFFFFF5F8.toInt()

    private lateinit var tabFiles: TextView
    private lateinit var tabCache: TextView
    private lateinit var filesBox: LinearLayout
    private lateinit var cacheBox: LinearLayout
    private lateinit var cacheListBox: LinearLayout
    private lateinit var cacheEmpty: TextView
    private lateinit var cacheInfo: TextView
    private var showingCache = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StatusBar.setup(this, true)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }
        setContentView(root)

        // Header: X + "Files".
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), statusBarHeight() + dp(8), dp(16), dp(8))
        }
        val close = TextView(this).apply {
            text = "✕"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text))
            setOnClickListener { finish() }
        }
        header.addView(close)
        header.addView(TextView(this).apply {
            text = "Files"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(16) }
        })
        root.addView(header)

        // Tabs: Files | Cache.
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
        }
        tabFiles = tabButton("Files", true) { showTab(false) }
        tabCache = tabButton("Cache", false) { showTab(true) }
        tabRow.addView(tabFiles)
        tabRow.addView(tabCache)
        root.addView(tabRow)

        // Files tab content.
        filesBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }
        val filesScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            addView(filesBox)
        }

        // Cache tab content.
        cacheBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
            visibility = View.GONE
        }
        val cacheScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            addView(cacheBox)
        }
        root.addView(filesScroll)
        root.addView(cacheScroll)

        buildCacheTab()
        refreshFilesTab()
        showTab(false)
    }

    private fun tabButton(text: String, selected: Boolean, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(10), dp(20), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginEnd = dp(8) }
            setOnClickListener { onClick() }
            setSelectedStyle(selected)
        }
    }

    private fun TextView.setSelectedStyle(selected: Boolean) {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            if (selected) setColor(pinkDark) else {
                setColor(Color.WHITE)
                setStroke(dp(1), 0xFFCFD8DC.toInt())
            }
        }
        setTextColor(if (selected) Color.WHITE else getColor(R.color.hakunaa_text))
    }

    private fun showTab(cache: Boolean) {
        showingCache = cache
        tabFiles.setSelectedStyle(!cache)
        tabCache.setSelectedStyle(cache)
        filesBox.parent?.let { (it as View).visibility = if (cache) View.GONE else View.VISIBLE }
        cacheBox.parent?.let { (it as View).visibility = if (cache) View.VISIBLE else View.GONE }
        if (cache) refreshCacheTab() else refreshFilesTab()
    }

    // ---------------- Cache tab ----------------

    private fun buildCacheTab() {
        cacheBox.addView(TextView(this).apply {
            text = "Cache auto-clears after"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text_secondary))
        })
        // Time chips: 5 min / 10 min / 1 hr / 2 hr / 5 hr / 12 hr / 24 hr.
        val selected = CacheManager.getDurationMinutes(this)
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        // Two rows of chips (4 + 3) so they fit on one screen.
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        CacheManager.DURATIONS_MINUTES.forEachIndexed { i, mins ->
            val chip = TextView(this).apply {
                text = CacheManager.durationLabel(mins)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(8), dp(12), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    CacheManager.setDurationMinutes(this@FilesActivity, mins)
                    buildCacheTabRefresh()
                    toast("Cache clears after ${CacheManager.durationLabel(mins)}")
                }
                setChipStyle(mins == selected)
            }
            if (i < 4) row1.addView(chip) else row2.addView(chip)
        }
        chipRow.addView(row1)
        cacheBox.addView(chipRow)
        cacheBox.addView(row2)

        cacheInfo = TextView(this).apply {
            textSize = 13f
            setTextColor(getColor(R.color.hakunaa_text_secondary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        cacheBox.addView(cacheInfo)
        cacheEmpty = TextView(this).apply {
            text = "No cached files — unsaved results from tools will appear here."
            textSize = 14f
            setTextColor(getColor(R.color.hakunaa_text_secondary))
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(32), dp(16), dp(32))
        }
        cacheListBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        cacheBox.addView(cacheEmpty)
        cacheBox.addView(cacheListBox)
    }

    private fun TextView.setChipStyle(selected: Boolean) {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            if (selected) setColor(pinkDark) else {
                setColor(Color.WHITE)
                setStroke(dp(1), 0xFFCFD8DC.toInt())
            }
        }
        setTextColor(if (selected) Color.WHITE else getColor(R.color.hakunaa_text))
    }

    private fun buildCacheTabRefresh() {
        // Rebuild the chip selection states by refreshing the tab.
        refreshCacheTab()
    }

    private fun refreshCacheTab() {
        // Cycle: clear expired first, then list what is left.
        val cleared = CacheManager.cleanExpired(this)
        val files = CacheManager.listCacheFiles(this)
        cacheListBox.removeAllViews()
        cacheEmpty.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        val totalBytes = files.sumOf { it.size }
        cacheInfo.text = if (files.isEmpty()) {
            if (cleared > 0) "$cleared expired file${if (cleared == 1) "" else "s"} cleared."
            else "Unsaved results stay here until they expire."
        } else {
            "${files.size} cached file${if (files.size == 1) "" else "s"} • ${FileUtils.formatSize(totalBytes)}" +
                if (cleared > 0) " • $cleared expired cleared" else ""
        }
        for (entry in files) {
            cacheListBox.addView(cacheRow(entry))
        }
        // Refresh the chip selection (rebuild is cheapest and safe).
        cacheBox.post { rebuildChips() }
    }

    private fun rebuildChips() {
        // The chips live in cacheBox at fixed positions: label(0),
        // chipRow(1), row2(2). Rebuild their styles in place.
        val selected = CacheManager.getDurationMinutes(this)
        var idx = 0
        for (rowPos in listOf(1, 2)) {
            val row = cacheBox.getChildAt(rowPos) as? LinearLayout ?: continue
            // row 1 holds an inner row1 LinearLayout; row 2 holds chips directly.
            val holder = if (rowPos == 1) (row.getChildAt(0) as? LinearLayout) ?: row else row
            for (i in 0 until holder.childCount) {
                val chip = holder.getChildAt(i) as? TextView ?: continue
                if (idx < CacheManager.DURATIONS_MINUTES.size) {
                    chip.setChipStyle(CacheManager.DURATIONS_MINUTES[idx] == selected)
                }
                idx++
            }
        }
    }

    private fun cacheRow(entry: CacheManager.CacheFile): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(pinkCard)
                setStroke(dp(1), 0xFFF06292.toInt())
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        row.addView(TextView(this).apply {
            text = entry.displayName
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val leftMs = CacheManager.timeLeftMs(this, entry.file)
        row.addView(TextView(this).apply {
            text = "${FileUtils.formatSize(entry.size)} • ${entry.tool} • ${CacheManager.formatTimeLeft(leftMs)}"
            textSize = 13f
            setTextColor(getColor(R.color.hakunaa_text_secondary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        btnRow.addView(actionButton("View", false) { viewFile(entry.file) })
        btnRow.addView(actionButton("Restore", true) { restoreFile(entry) })
        row.addView(btnRow)
        return row
    }

    private fun actionButton(text: String, filled: Boolean, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginEnd = dp(8) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                if (filled) setColor(pinkDark) else {
                    setColor(Color.WHITE)
                    setStroke(dp(1), pinkDark)
                }
            }
            setTextColor(if (filled) Color.WHITE else pinkDark)
            setOnClickListener { onClick() }
        }
    }

    private fun restoreFile(entry: CacheManager.CacheFile) {
        val (kind, displayName) = CacheManager.restoreTarget(entry.file)
        val uri = MediaStoreSaver.save(this, entry.file, kind, displayName)
        if (uri != null) {
            try { entry.file.delete() } catch (_: Throwable) { }
            toast("Restored to Files")
            refreshCacheTab()
            refreshFilesTab()
        } else {
            toast("Restore failed — please try again")
        }
    }

    private fun viewFile(file: File) {
        try {
            val uri = FileProvider.getUriForFile(
                this, "${packageName}.fileprovider", file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, CacheManager.mimeFor(file))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Open with"))
        } catch (_: Throwable) {
            toast("No app can open this file")
        }
    }

    // ---------------- Files tab ----------------

    private data class SavedFile(
        val uri: Uri,
        val name: String,
        val size: Long,
        val date: Long,
        val mime: String
    )

    private fun refreshFilesTab() {
        filesBox.removeAllViews()
        val files = querySavedFiles()
        if (files.isEmpty()) {
            filesBox.addView(TextView(this).apply {
                text = "No saved files yet — save a result from any tool and it will appear here."
                textSize = 14f
                setTextColor(getColor(R.color.hakunaa_text_secondary))
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(32), dp(16), dp(32))
            })
            return
        }
        for (f in files) {
            filesBox.addView(savedRow(f))
        }
    }

    private fun savedRow(f: SavedFile): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), 0xFFCFD8DC.toInt())
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        row.addView(TextView(this).apply {
            text = f.name
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val date = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(f.date))
        row.addView(TextView(this).apply {
            text = "${FileUtils.formatSize(f.size)} • $date"
            textSize = 13f
            setTextColor(getColor(R.color.hakunaa_text_secondary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        btnRow.addView(actionButton("View", true) { viewSaved(f) })
        row.addView(btnRow)
        return row
    }

    private fun viewSaved(f: SavedFile) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(f.uri, f.mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Open with"))
        } catch (_: Throwable) {
            toast("No app can open this file")
        }
    }

    /** Everything the app saved into its Hakunaa folders, newest first. */
    private fun querySavedFiles(): List<SavedFile> {
        val out = mutableListOf<SavedFile>()
        val resolver = contentResolver
        fun query(
            collection: Uri,
            folder: String,
            mimeFilter: String?,
            kind: String
        ) {
            try {
                val projection = arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED,
                    MediaStore.MediaColumns.MIME_TYPE
                )
                val selection = StringBuilder("${MediaStore.MediaColumns.RELATIVE_PATH} = ?")
                val args = mutableListOf(folder)
                if (mimeFilter != null) {
                    selection.append(" AND ${MediaStore.MediaColumns.MIME_TYPE} = ?")
                    args.add(mimeFilter)
                }
                resolver.query(
                    collection, projection, selection.toString(), args.toTypedArray(),
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                )?.use { c ->
                    val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val dateIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    val mimeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                    while (c.moveToNext()) {
                        val id = c.getLong(idIdx)
                        out.add(
                            SavedFile(
                                ContentUris.withAppendedId(collection, id),
                                c.getString(nameIdx) ?: kind,
                                c.getLong(sizeIdx),
                                c.getLong(dateIdx) * 1000L,
                                c.getString(mimeIdx) ?: "*/*"
                            )
                        )
                    }
                }
            } catch (_: Throwable) {
            }
        }
        // EXTERNAL_CONTENT_URI (deprecated but works on all API
        // levels, minSdk 24) — the VOLUME_EXTERNAL_PRIMARY variants
        // need API 29+. RELATIVE_PATH also needs API 29; the query()
        // try/catch returns empty on older devices, so the Files tab
        // just shows fewer files there (user's phone is Android 15).
        val videoUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val audioUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val imageUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val filesUri = MediaStore.Files.getContentUri("external")
        query(videoUri, "Movies/Hakunaa/", null, "Video")
        query(audioUri, "Music/Hakunaa/", null, "Audio")
        query(imageUri, "Pictures/Hakunaa/", null, "Image")
        query(filesUri, "Documents/Hakunaa/", "application/pdf", "PDF")
        return out.sortedByDescending { it.date }
    }

    // ---------------- helpers ----------------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else 0
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
