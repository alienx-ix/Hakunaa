package com.hakunaa.app.files

import android.content.ContentUris
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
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
 * Files section (v0.1.250, user 2026-12-03).
 *
 * Home → Files. Design A — Google Files style (user picked A "with
 * More lot of improvement", 2026-12-03 11:25 IST). Professional,
 * inspired by Google Files / Samsung My Files:
 * - Search bar (filters files by name, both tabs).
 * - Storage card: device storage used + cache size + progress bar.
 * - Segmented tabs: Files | Cache (grey container, Purple selected).
 * - Files tab: category chips All / Videos / Images / Audio / PDFs +
 *   clean rows with a coloured type icon, name, size • date, View.
 * - Cache tab: auto-clear timer chips (5min / 10min / 1hr / 2hr /
 *   5hr / 12hr / 24hr, default 5min) + rows with View + Restore.
 *   Expired files are deleted when this screen opens and on app
 *   start (CacheManager.cleanExpired), so unwanted cache never piles up.
 * - Accent: Purple #7B1FA2 (user's pick, 2026-12-03).
 * - Saved files get CLEAN names (cleanSaveName in VideoToolsActivity):
 *   original name + "_compressed", never the hakunaa_* temp name.
 *
 * This screen touches ONLY the Files section — no other tool, screen
 * or setting is changed here.
 */
class FilesActivity : AppCompatActivity() {

    private val purple = 0xFF7B1FA2.toInt()
    private val purpleLight = 0xFFF3E5F5.toInt()
    private val purpleBorder = 0xFFAB47BC.toInt()
    private val pageBg = 0xFFF8F9FA.toInt()
    private val chipGrey = 0xFFF1F3F4.toInt()

    private lateinit var tabContainer: LinearLayout
    private lateinit var tabFiles: TextView
    private lateinit var tabCache: TextView
    private lateinit var storageText: TextView
    private lateinit var storageBarFill: View
    private lateinit var filesScroll: ScrollView
    private lateinit var cacheScroll: ScrollView
    private lateinit var filesBox: LinearLayout
    private lateinit var cacheBox: LinearLayout
    private lateinit var chipRow: LinearLayout
    private lateinit var cacheListBox: LinearLayout
    private lateinit var cacheInfo: TextView
    private lateinit var cacheEmpty: TextView

    private var showingCache = false
    private var searchQuery = ""
    private var filesFilter = "All"
    private var savedFiles: List<SavedFile> = emptyList()
    private var cacheFiles: List<CacheManager.CacheFile> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StatusBar.setup(this, true)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pageBg)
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
            setPadding(dp(16), statusBarHeight() + dp(8), dp(16), dp(4))
        }
        header.addView(TextView(this).apply {
            text = "✕"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text))
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = "Files"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(16) }
        })
        root.addView(header)

        // Search bar (filters both tabs by name).
        val search = EditText(this).apply {
            hint = "Search files"
            textSize = 15f
            setTextColor(getColor(R.color.hakunaa_text))
            setHintTextColor(0xFF9AA0A6.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(chipGrey)
            }
            setPadding(dp(20), dp(12), dp(20), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(16), dp(8), dp(16), dp(4)) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString()?.trim() ?: ""
                    renderCurrentTab()
                }
            })
        }
        root.addView(search)

        // Storage card.
        val storageCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(purpleLight)
            }
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(16), dp(8), dp(16), dp(4)) }
        }
        storageCard.addView(TextView(this).apply {
            text = "Storage used"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text))
        })
        storageText = TextView(this).apply {
            textSize = 13f
            setTextColor(getColor(R.color.hakunaa_text_secondary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        }
        storageCard.addView(storageText)
        val barTrack = LinearLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(3).toFloat()
                setColor(0xFFE1BEE7.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6)
            ).apply { topMargin = dp(10) }
        }
        storageBarFill = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(3).toFloat()
                setColor(purple)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(6))
        }
        barTrack.addView(storageBarFill)
        storageCard.addView(barTrack)
        root.addView(storageCard)

        // Segmented tabs: Files | Cache.
        tabContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(chipGrey)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(16), dp(8), dp(16), dp(4)) }
        }
        tabFiles = tabButton("Files", true) { showTab(false) }
        tabCache = tabButton("Cache", false) { showTab(true) }
        tabContainer.addView(tabFiles)
        tabContainer.addView(tabCache)
        root.addView(tabContainer)

        // Files tab content.
        filesBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }
        filesScroll = ScrollView(this).apply {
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
        }
        cacheScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            addView(cacheBox)
        }
        root.addView(filesScroll)
        root.addView(cacheScroll)

        buildFilesTab()
        buildCacheTab()
        refreshStorage()
        showTab(false)
    }

    private fun tabButton(text: String, selected: Boolean, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            setOnClickListener { onClick() }
            setTabStyle(selected)
        }
    }

    private fun TextView.setTabStyle(selected: Boolean) {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
            if (selected) setColor(purple) else setColor(Color.TRANSPARENT)
        }
        setTextColor(if (selected) Color.WHITE else getColor(R.color.hakunaa_text))
    }

    private fun showTab(cache: Boolean) {
        showingCache = cache
        tabFiles.setTabStyle(!cache)
        tabCache.setTabStyle(cache)
        filesScroll.visibility = if (cache) View.GONE else View.VISIBLE
        cacheScroll.visibility = if (cache) View.VISIBLE else View.GONE
        if (cache) refreshCacheTab() else refreshFilesTab()
    }

    private fun renderCurrentTab() {
        if (showingCache) renderCacheList() else renderFilesList()
    }

    // ---------------- Storage ----------------

    private fun refreshStorage() {
        try {
            val stat = StatFs(Environment.getExternalStorageDirectory().path)
            val total = stat.blockCountLong * stat.blockSizeLong
            val free = stat.availableBlocksLong * stat.blockSizeLong
            val used = total - free
            val cacheBytes = CacheManager.listCacheFiles(this).sumOf { it.size }
            storageText.text = "${FileUtils.formatSize(used)} of ${FileUtils.formatSize(total)}  •  Cache ${FileUtils.formatSize(cacheBytes)}"
            val frac = if (total > 0) (used.toDouble() / total.toDouble()).coerceIn(0.0, 1.0) else 0.0
            storageBarFill.post {
                val w = (storageBarFill.parent as? View)?.width ?: 0
                if (w > 0) {
                    storageBarFill.layoutParams = LinearLayout.LayoutParams(
                        (w * frac).toInt().coerceAtLeast(dp(4)), dp(6)
                    )
                    storageBarFill.requestLayout()
                }
            }
        } catch (_: Throwable) {
            storageText.text = "Storage info unavailable"
        }
    }

    // ---------------- Files tab ----------------

    private fun buildFilesTab() {
        // Category chips: All / Videos / Images / Audio / PDFs.
        chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        }
        filesBox.addView(chipRow)
        rebuildChips()
    }

    private fun rebuildChips() {
        chipRow.removeAllViews()
        for (label in listOf("All", "Videos", "Images", "Audio", "PDFs")) {
            val selected = filesFilter == label
            chipRow.addView(TextView(this).apply {
                text = label
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(20).toFloat()
                    if (selected) setColor(purple) else {
                        setColor(Color.WHITE)
                        setStroke(dp(1), 0xFFCFD8DC.toInt())
                    }
                }
                setTextColor(if (selected) Color.WHITE else getColor(R.color.hakunaa_text))
                setOnClickListener {
                    filesFilter = label
                    rebuildChips()
                    renderFilesList()
                }
            })
        }
    }

    private fun refreshFilesTab() {
        savedFiles = querySavedFiles()
        renderFilesList()
    }

    private fun renderFilesList() {
        // Keep the chip row (child 0); rebuild the list below it.
        while (filesBox.childCount > 1) filesBox.removeViewAt(1)
        val filtered = savedFiles.filter { f ->
            val okFilter = when (filesFilter) {
                "Videos" -> f.mime.startsWith("video/")
                "Images" -> f.mime.startsWith("image/")
                "Audio" -> f.mime.startsWith("audio/")
                "PDFs" -> f.mime == "application/pdf"
                else -> true
            }
            val okSearch = searchQuery.isEmpty() ||
                f.name.contains(searchQuery, ignoreCase = true)
            okFilter && okSearch
        }
        if (filtered.isEmpty()) {
            filesBox.addView(emptyText(
                if (savedFiles.isEmpty()) "No saved files yet — save a result from any tool and it will appear here."
                else "No files match."
            ))
            return
        }
        for (f in filtered) filesBox.addView(savedRow(f))
    }

    private fun emptyText(msg: String): TextView {
        return TextView(this).apply {
            text = msg
            textSize = 14f
            setTextColor(getColor(R.color.hakunaa_text_secondary))
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(32), dp(16), dp(32))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
    }

    private fun typeIcon(mime: String): Pair<String, Int> {
        return when {
            mime.startsWith("video/") -> "▶" to purple
            mime.startsWith("audio/") -> "♪" to 0xFFF57C00.toInt()
            mime.startsWith("image/") -> "▣" to 0xFF1565C0.toInt()
            mime == "application/pdf" -> "P" to 0xFFC62828.toInt()
            else -> "F" to 0xFF78909C.toInt()
        }
    }

    private fun savedRow(f: SavedFile): LinearLayout {
        val (icon, color) = typeIcon(f.mime)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), 0xFFE0E0E0.toInt())
            }
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        row.addView(TextView(this).apply {
            text = icon
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        })
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(12) }
        }
        texts.addView(TextView(this).apply {
            text = f.name
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val date = SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(f.date))
        texts.addView(TextView(this).apply {
            text = "${FileUtils.formatSize(f.size)}  •  $date"
            textSize = 13f
            setTextColor(getColor(R.color.hakunaa_text_secondary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
        })
        row.addView(texts)
        row.addView(TextView(this).apply {
            text = "View"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(purple)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { viewSaved(f) }
        })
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

    // ---------------- Cache tab ----------------

    private fun buildCacheTab() {
        cacheBox.addView(TextView(this).apply {
            text = "Cache auto-clears after"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text_secondary))
        })
        val selected = CacheManager.getDurationMinutes(this)
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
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
                setPadding(dp(14), dp(8), dp(14), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    CacheManager.setDurationMinutes(this@FilesActivity, mins)
                    refreshCacheTab()
                    toast("Cache clears after ${CacheManager.durationLabel(mins)}")
                }
                setCacheChipStyle(mins == selected)
            }
            if (i < 4) row1.addView(chip) else row2.addView(chip)
        }
        cacheBox.addView(row1)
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
            visibility = View.GONE
        }
        cacheBox.addView(cacheEmpty)
        cacheListBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        }
        cacheBox.addView(cacheListBox)
    }

    private fun TextView.setCacheChipStyle(selected: Boolean) {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            if (selected) setColor(purple) else {
                setColor(Color.WHITE)
                setStroke(dp(1), 0xFFCFD8DC.toInt())
            }
        }
        setTextColor(if (selected) Color.WHITE else getColor(R.color.hakunaa_text))
    }

    private fun refreshCacheTab() {
        // Cycle: clear expired first, then list what is left.
        val cleared = CacheManager.cleanExpired(this)
        cacheFiles = CacheManager.listCacheFiles(this)
        val selected = CacheManager.getDurationMinutes(this)
        // Refresh chip selection (rows are children 1 and 2 of cacheBox).
        var idx = 0
        for (rowPos in listOf(1, 2)) {
            val row = cacheBox.getChildAt(rowPos) as? LinearLayout ?: continue
            for (i in 0 until row.childCount) {
                val chip = row.getChildAt(i) as? TextView ?: continue
                if (idx < CacheManager.DURATIONS_MINUTES.size) {
                    chip.setCacheChipStyle(CacheManager.DURATIONS_MINUTES[idx] == selected)
                }
                idx++
            }
        }
        renderCacheList(cleared)
        refreshStorage()
    }

    private fun renderCacheList(cleared: Int = 0) {
        cacheListBox.removeAllViews()
        val filtered = cacheFiles.filter { e ->
            searchQuery.isEmpty() ||
                e.displayName.contains(searchQuery, ignoreCase = true) ||
                e.file.name.contains(searchQuery, ignoreCase = true)
        }
        cacheEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        val totalBytes = cacheFiles.sumOf { it.size }
        cacheInfo.text = if (cacheFiles.isEmpty()) {
            if (cleared > 0) "$cleared expired file${if (cleared == 1) "" else "s"} cleared."
            else "Unsaved results stay here until they expire."
        } else {
            "${cacheFiles.size} cached file${if (cacheFiles.size == 1) "" else "s"} • ${FileUtils.formatSize(totalBytes)}" +
                if (cleared > 0) " • $cleared expired cleared" else ""
        }
        for (entry in filtered) cacheListBox.addView(cacheRow(entry))
    }

    private fun cacheRow(entry: CacheManager.CacheFile): LinearLayout {
        val mime = CacheManager.mimeFor(entry.file)
        val (icon, color) = typeIcon(mime)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(purpleLight)
                setStroke(dp(1), purpleBorder)
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = icon
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        })
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(12) }
        }
        texts.addView(TextView(this).apply {
            text = entry.displayName
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val leftMs = CacheManager.timeLeftMs(this, entry.file)
        texts.addView(TextView(this).apply {
            text = "${FileUtils.formatSize(entry.size)} • ${entry.tool} • ${CacheManager.formatTimeLeft(leftMs)}"
            textSize = 13f
            setTextColor(getColor(R.color.hakunaa_text_secondary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
        })
        top.addView(texts)
        row.addView(top)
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
                if (filled) setColor(purple) else {
                    setColor(Color.WHITE)
                    setStroke(dp(1), purple)
                }
            }
            setTextColor(if (filled) Color.WHITE else purple)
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

    // ---------------- Files tab data ----------------

    private data class SavedFile(
        val uri: Uri,
        val name: String,
        val size: Long,
        val date: Long,
        val mime: String
    )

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
        // EXTERNAL_CONTENT_URI (deprecated but works on all API levels,
        // minSdk 24) — the VOLUME_EXTERNAL_PRIMARY variants need API 29+.
        // RELATIVE_PATH also needs API 29; the query() try/catch returns
        // empty on older devices, so the Files tab just shows fewer
        // files there (user's phone is Android 15).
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
