package com.hakunaa.app.scanner

import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.hakunaa.app.R
import com.hakunaa.app.core.FileUtils
import com.hakunaa.app.core.MediaStoreSaver
import com.hakunaa.app.pdf.PdfTools
import java.io.File
import kotlin.concurrent.Volatile
import com.hakunaa.app.core.StatusBar

/**
 * Export-quality picker — its OWN SCREEN, not a dialog over the
 * camera. (v0.1.39 showed it as a dialog: the camera kept
 * running and even auto-capturing behind it. Now the scanner
 * activity stops while this screen is open, so no scan runs in
 * the background — the camera is released by the lifecycle.)
 *
 * The user picks one of three tiers, each shown with its REAL
 * file size (the three PDFs are built first, then the options
 * appear with the measured sizes). Each tier is a card: tap
 * the card to SELECT it (Sky Blue border + tint + filled
 * radio), tap its View button to preview that PDF in an
 * external viewer, and tap Save Selected in the pinned bottom
 * bar to save the selected tier. Back asks first, as before.
 *
 * - Original Quality: full camera resolution, JPEG 95 — the
 *   biggest file, the best quality.
 * - Compressed: 2000 px / JPEG 80 — balanced, crisp at print
 *   size (the previous default, and the default selection).
 * - Extreme Compress: 1200 px / JPEG 60 — smallest file, for
 *   sharing over WhatsApp or slow connections.
 *
 * Only the chosen file is saved (Documents/Hakunaa, with the
 * document name); the other two temp files are deleted.
 * On save, a Saved popup (SavedDialog style, Sky Blue)
 * confirms the file and its Documents/Hakunaa location,
 * with View / Done — the callers no longer toast on
 * RESULT_OK, so the popup is the one confirmation.
 * Cancelling (back / Back) asks first (v0.1.67, CamScanner-
 * style): "Are you sure to discard this image?" for a single
 * page, "Are you sure to discard all N pages?" for a batch,
 * with Discard / Cancel. Discard deletes the temp PDFs and
 * returns RESULT_DISCARD, so the scanner drops the pages and
 * the camera comes back fresh (no "N page(s) • Done" left at
 * the bottom). Cancel stays on the export screen.
 */
class PdfExportActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PAGE_PATHS = "page_paths"
        const val EXTRA_DOC_NAME = "doc_name"
        const val EXTRA_FILE_NAME = "file_name"
        const val EXTRA_SIZE_BYTES = "size_bytes"
        /** Returned when the user confirms discarding the pages on the export screen. */
        const val RESULT_DISCARD = 1001
    }

    enum class Tier(val note: String) {
        ORIGINAL("Full camera quality — largest file"),
        COMPRESSED("Balanced — crisp at print size"),
        EXTREME("Smallest file — for sharing")
    }

    private var built: List<Pair<Tier, File>> = emptyList()
    private var safeName = "Hakunaa Scan"
    private var finished = false
    private var pageCount = 0
    /** Currently selected tier (null until showOptions runs). */
    private var selectedTier: Tier? = null
    /** Tier picked before a rotation (restored in showOptions). */
    private var restoredTier: Tier? = null
    /** Card + radio per tier, built in showOptions. */
    private var tierRows: Map<Tier, TierRow> = emptyMap()

    /** Resolved views of one tier card. */
    private data class TierRow(val card: MaterialCardView, val radio: ImageView)
    /** View ids of one tier card. */
    private data class TierBinding(
        val rowId: Int, val sizeId: Int, val noteId: Int,
        val radioId: Int, val viewId: Int
    )
    private var discardDialog: Dialog? = null
    /** The saved file behind the confirmation popup. */
    private var savedDialog: Dialog? = null
    private var savedUri: Uri? = null
    private var savedFileName: String? = null
    private var savedSizeBytes: Long = 0L
    /** RESULT_OK sent exactly once (popup dismiss / fallback). */
    private var resultSent = false
    /** Unique per-session export files (M-S5): two Export
     *  screens must never share filenames, so a backing-out
     *  build cannot delete or overwrite the new screen's
     *  temps. */
    private val sessionTag = System.currentTimeMillis().toString()
    private var sessionFiles: List<File> = emptyList()
    @Volatile private var buildCancelled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pdf_export)

        // Status bar (v0.1.97): keep it visible, no overlap.
        StatusBar.setup(this, true)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener {
            askDiscard()
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                askDiscard()
            }
        })

        val paths = intent.getStringArrayListExtra(EXTRA_PAGE_PATHS) ?: arrayListOf()
        val docName = intent.getStringExtra(EXTRA_DOC_NAME) ?: "Hakunaa Scan"
        safeName = docName.replace(Regex("[^A-Za-z0-9 _.-]"), "_")
        val pages = paths.map { File(it) }.filter { it.exists() }
        if (pages.isEmpty()) {
            Toast.makeText(this, "No pages to export", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        pageCount = pages.size

        // Restore after rotation (M-S8): a finished build
        // comes back with its files and shows the options
        // at once. A mid-build restore restarts the build —
        // the old thread is cancelled in onDestroy, and the
        // new build uses a new session tag, so the two
        // never share files.
        savedInstanceState?.let { state ->
            safeName = state.getString("safe_name", safeName)
            pageCount = state.getInt("page_count", pageCount)
            sessionFiles = state.getStringArrayList("session_files")
                ?.map { File(it) }?.filter { it.exists() } ?: emptyList()
            val restored = state.getStringArrayList("built")?.mapNotNull { entry ->
                val sep = entry.indexOf('|')
                if (sep < 0) return@mapNotNull null
                val tier = try {
                    Tier.valueOf(entry.substring(0, sep))
                } catch (_: Throwable) {
                    return@mapNotNull null
                }
                val file = File(entry.substring(sep + 1))
                if (file.exists()) tier to file else null
            } ?: emptyList()
            if (restored.isNotEmpty()) {
                built = restored
                restoredTier = state.getString("selected_tier")?.let {
                    try { Tier.valueOf(it) } catch (_: Throwable) { null }
                }
                showOptions()
            }
            // A save that already succeeded before a rotation:
            // keep the saved file (do NOT rebuild or re-save)
            // and re-show the confirmation popup for it.
            state.getString("saved_uri")?.let { uriString ->
                try {
                    savedUri = Uri.parse(uriString)
                    savedFileName = state.getString("saved_name")
                    savedSizeBytes = state.getLong("saved_size", 0L)
                    finished = true
                } catch (_: Throwable) { }
            }
        }

        // Bottom bar: Back asks first (as the old Cancel did);
        // Save Selected saves whichever tier is selected.
        findViewById<View>(R.id.btnBackExport).setOnClickListener { askDiscard() }
        findViewById<View>(R.id.btnSaveSelected).setOnClickListener {
            val file = selectedTier?.let { built.toMap()[it] }
            if (file != null) saveChosen(file)
        }
        // A save that already succeeded before a rotation:
        // never rebuild, never re-save — just show the
        // confirmation popup again for the saved file.
        if (savedUri != null) {
            showSavedDialog()
        } else if (built.isEmpty()) {
            buildVariants(pages)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(
            "built",
            ArrayList(built.map { (tier, file) -> "${tier.name}|${file.absolutePath}" })
        )
        outState.putStringArrayList(
            "session_files", ArrayList(sessionFiles.map { it.absolutePath })
        )
        outState.putString("safe_name", safeName)
        outState.putInt("page_count", pageCount)
        selectedTier?.let { outState.putString("selected_tier", it.name) }
        // A save that already succeeded: restore the popup
        // for it after a rotation (never re-save).
        savedUri?.let { outState.putString("saved_uri", it.toString()) }
        savedFileName?.let { outState.putString("saved_name", it) }
        outState.putLong("saved_size", savedSizeBytes)
    }

    private fun buildVariants(pages: List<File>) {
        Thread {
            try {
                val variants = listOf(
                    Tier.ORIGINAL to File(cacheDir, "export_original_${sessionTag}.pdf"),
                    Tier.COMPRESSED to File(cacheDir, "export_compressed_${sessionTag}.pdf"),
                    Tier.EXTREME to File(cacheDir, "export_extreme_${sessionTag}.pdf")
                )
                sessionFiles = variants.map { it.second }
                val done = mutableListOf<Pair<Tier, File>>()
                for ((tier, file) in variants) {
                    // M-S5: stop early if this screen is gone —
                    // a backing-out build must not keep writing
                    // files (or post results) for a dead screen.
                    if (buildCancelled || isFinishing || isDestroyed) return@Thread
                    val ok = when (tier) {
                        Tier.ORIGINAL -> PdfTools.imageToPdfOriginal(pages, file)
                        Tier.COMPRESSED -> PdfTools.imageToPdfOptimized(pages, file)
                        Tier.EXTREME -> PdfTools.imageToPdfExtreme(pages, file)
                    }
                    if (buildCancelled || isFinishing || isDestroyed) {
                        try { file.delete() } catch (_: Throwable) { }
                        return@Thread
                    }
                    if (ok && file.exists()) done.add(tier to file)
                }
                runOnUiThread {
                    if (buildCancelled || isFinishing || isDestroyed) return@runOnUiThread
                    if (done.isEmpty()) {
                        Toast.makeText(this, "Couldn't make the PDF — try again", Toast.LENGTH_SHORT).show()
                        finish()
                        return@runOnUiThread
                    }
                    built = done
                    showOptions()
                }
            } catch (_: Throwable) {
                runOnUiThread {
                    if (buildCancelled || isFinishing || isDestroyed) return@runOnUiThread
                    Toast.makeText(this, "Couldn't make the PDF — try again", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        }.start()
    }

    private fun showOptions() {
        findViewById<View>(R.id.layoutPreparing).visibility = View.GONE
        findViewById<View>(R.id.layoutOptions).visibility = View.VISIBLE
        val byTier = built.toMap()
        val bindings = mapOf(
            Tier.ORIGINAL to TierBinding(
                R.id.rowOriginal, R.id.tvOriginalSize, R.id.tvOriginalNote,
                R.id.ivOriginalRadio, R.id.btnViewOriginal
            ),
            Tier.COMPRESSED to TierBinding(
                R.id.rowCompressed, R.id.tvCompressedSize, R.id.tvCompressedNote,
                R.id.ivCompressedRadio, R.id.btnViewCompressed
            ),
            Tier.EXTREME to TierBinding(
                R.id.rowExtreme, R.id.tvExtremeSize, R.id.tvExtremeNote,
                R.id.ivExtremeRadio, R.id.btnViewExtreme
            )
        )
        val rows = mutableMapOf<Tier, TierRow>()
        for ((tier, b) in bindings) {
            val card = findViewById<MaterialCardView>(b.rowId)
            val file = byTier[tier]
            if (file == null) {
                // That tier failed to build — hide its card.
                card.visibility = View.GONE
                continue
            }
            card.visibility = View.VISIBLE
            findViewById<TextView>(b.sizeId).text = FileUtils.formatSize(file.length())
            findViewById<TextView>(b.noteId).text = tier.note
            // Tap the card = SELECT it (does NOT save). The View
            // button is clickable, so its tap never reaches here.
            card.setOnClickListener { selectTier(tier) }
            findViewById<View>(b.viewId).setOnClickListener { viewPdf(file) }
            rows[tier] = TierRow(card, findViewById(b.radioId))
        }
        tierRows = rows
        // Default selection: the tier picked before a rotation
        // if it built, else Compressed first, then Original,
        // then Extreme — whichever built. Selection never
        // points at a hidden/missing file.
        val def = restoredTier?.takeIf { byTier[it] != null }
            ?: listOf(Tier.COMPRESSED, Tier.ORIGINAL, Tier.EXTREME)
                .firstOrNull { byTier[it] != null }
        restoredTier = null
        if (def != null) selectTier(def)
    }

    /** Select a tier: Sky Blue 2dp border + light tint +
     *  filled radio on the chosen card, plain 1dp border +
     *  hollow radio on the rest. A tier that did not build
     *  can never be selected. */
    private fun selectTier(tier: Tier) {
        if (built.toMap()[tier] == null) return
        selectedTier = tier
        val density = resources.displayMetrics.density
        for ((t, views) in tierRows) {
            val selected = (t == tier)
            views.card.strokeWidth = ((if (selected) 2 else 1) * density).toInt()
            views.card.strokeColor = getColor(
                if (selected) R.color.scanner_sky_blue else R.color.hakunaa_outline
            )
            views.card.setCardBackgroundColor(
                if (selected) Color.parseColor("#E1F3FE") else Color.WHITE
            )
            views.radio.setImageResource(
                if (selected) R.drawable.ic_radio_checked
                else R.drawable.ic_radio_unchecked
            )
        }
    }

    /** Preview one built tier in an external PDF viewer (the
     *  app has no built-in PDF reader). Mirrors
     *  FilesActivity.viewFile: FileProvider URI, no chooser
     *  wrapper — opens straight in the default viewer.
     *  View never changes the selection and never saves. */
    private fun viewPdf(file: File) {
        try {
            val uri = FileProvider.getUriForFile(
                this, "${packageName}.fileprovider", file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/pdf")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(this, "No app can open PDF files", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveChosen(chosen: File) {
        // Prevent double taps saving twice.
        if (finished) return
        finished = true
        Thread {
            try {
                val outName = "$safeName.pdf"
                val uri = MediaStoreSaver.save(
                    this, chosen, MediaStoreSaver.Kind.DOCUMENT, outName
                )
                val size = chosen.length()
                deleteTemps()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (uri != null) {
                        savedUri = uri
                        savedFileName = outName
                        savedSizeBytes = size
                        showSavedDialog()
                    } else {
                        finished = false
                        Toast.makeText(this, "Save failed — try again", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (_: Throwable) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    finished = false
                    Toast.makeText(this, "Save failed — try again", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    /**
     * "Saved" confirmation popup (v0.1.272): the save used to
     * finish silently — setResult + finish, no popup at all —
     * so the user never saw a confirmation. Now the saved PDF
     * gets the app's established Saved-dialog treatment
     * (SavedDialog.kt style: check + name + where it went +
     * size, View / Done), in the Scanner's Sky Blue. The
     * popup is the ONE confirmation for the save: the callers
     * no longer toast on RESULT_OK. Dismissing it any way
     * (Done, Back, outside tap) returns RESULT_OK once, so
     * the caller clears the pages. The file is saved exactly
     * once — the popup never re-saves.
     */
    private fun showSavedDialog() {
        val uri = savedUri ?: run {
            finishWithSavedResult()
            return
        }
        if (savedDialog?.isShowing == true) return
        if (isFinishing || isDestroyed) return
        val density = resources.displayMetrics.density
        val accent = getColor(R.color.scanner_sky_blue)
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.setCancelable(true)
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * density).toInt(), 0, (24 * density).toInt(), 0)
        }
        val card = MaterialCardView(this).apply {
            radius = 20f * density
            cardElevation = 8f * density
            setCardBackgroundColor(getColor(R.color.hakunaa_surface))
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(
                (24 * density).toInt(), (24 * density).toInt(),
                (24 * density).toInt(), (20 * density).toInt()
            )
        }
        val icon = TextView(this).apply {
            text = "✓"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(getColor(android.R.color.white))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accent)
            }
            layoutParams = LinearLayout.LayoutParams(
                (48 * density).toInt(), (48 * density).toInt()
            )
        }
        val title = TextView(this).apply {
            text = "Saved"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text))
            gravity = Gravity.CENTER
            setPadding(0, (16 * density).toInt(), 0, 0)
        }
        val name = TextView(this).apply {
            text = savedFileName ?: "scan.pdf"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text))
            gravity = Gravity.CENTER
            setPadding(0, (12 * density).toInt(), 0, 0)
        }
        val details = TextView(this).apply {
            text = "${MediaStoreSaver.Kind.DOCUMENT.folder} • ${FileUtils.formatSize(savedSizeBytes)}"
            textSize = 13f
            setTextColor(getColor(R.color.hakunaa_text_secondary))
            gravity = Gravity.CENTER
            setPadding(0, (4 * density).toInt(), 0, 0)
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (20 * density).toInt(), 0, 0)
        }
        fun actionButton(text: String, filled: Boolean): MaterialButton {
            return MaterialButton(this).apply {
                this.text = text
                cornerRadius = (12 * density).toInt()
                setPadding((16 * density).toInt(), 0, (16 * density).toInt(), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = (4 * density).toInt()
                    marginEnd = (4 * density).toInt()
                }
                if (filled) {
                    setTextColor(getColor(android.R.color.white))
                    backgroundTintList = ColorStateList.valueOf(accent)
                } else {
                    setTextColor(accent)
                    backgroundTintList = ColorStateList.valueOf(getColor(R.color.hakunaa_surface))
                    strokeColor = ColorStateList.valueOf(accent)
                    strokeWidth = (1 * density).toInt()
                }
            }
        }
        val viewBtn = actionButton("View", false)
        val doneBtn = actionButton("Done", true)
        viewBtn.setOnClickListener {
            try {
                val viewUri = if (uri.scheme == "file") {
                    FileProvider.getUriForFile(
                        this, "${packageName}.fileprovider", File(uri.path ?: "")
                    )
                } else uri
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(viewUri, "application/pdf")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(intent)
            } catch (_: Throwable) {
                Toast.makeText(this, "No app can open PDF files", Toast.LENGTH_SHORT).show()
            }
            dialog.dismiss()
        }
        doneBtn.setOnClickListener { dialog.dismiss() }
        buttons.addView(viewBtn)
        buttons.addView(doneBtn)
        inner.addView(icon)
        inner.addView(title)
        inner.addView(name)
        inner.addView(details)
        inner.addView(buttons)
        card.addView(inner)
        outer.addView(card)
        dialog.setContentView(outer)
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        // Any dismiss (Done, Back, outside tap) returns
        // RESULT_OK exactly once — the caller clears the pages.
        dialog.setOnDismissListener {
            savedDialog = null
            finishWithSavedResult()
        }
        savedDialog = dialog
        try {
            dialog.show()
        } catch (_: Throwable) {
            // The popup could not be shown (e.g. the screen is
            // going away): fall back to a toast so the save is
            // still confirmed, and return the result as usual.
            savedDialog = null
            Toast.makeText(
                this,
                "PDF saved (${FileUtils.formatSize(savedSizeBytes)})",
                Toast.LENGTH_LONG
            ).show()
            finishWithSavedResult()
        }
    }

    /** Send RESULT_OK (file name + size, as before) exactly
     *  once, then close. Called from the popup's dismiss and
     *  from the show-failure fallback — never twice. */
    private fun finishWithSavedResult() {
        if (resultSent) return
        resultSent = true
        val data = Intent()
        savedFileName?.let { data.putExtra(EXTRA_FILE_NAME, it) }
        data.putExtra(EXTRA_SIZE_BYTES, savedSizeBytes)
        setResult(RESULT_OK, data)
        finish()
    }

    /**
     * Cancel / back (v0.1.67): ask FIRST, CamScanner-style,
     * before anything is discarded. Single page: "Are you sure
     * to discard this image?"; batch: "Are you sure to discard
     * all N pages?". Discard drops the pages (RESULT_DISCARD);
     * Cancel just closes this dialog and stays on export.
     */
    private fun askDiscard() {
        if (discardDialog?.isShowing == true) return
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_discard)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        val width = (resources.displayMetrics.widthPixels * 0.85).toInt()
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.findViewById<TextView>(R.id.tvDiscardMessage).text =
            if (pageCount <= 1) "Are you sure to discard this image?"
            else "Are you sure to discard all $pageCount pages?"
        dialog.findViewById<View>(R.id.btnDiscardCancel).setOnClickListener { dialog.dismiss() }
        dialog.findViewById<View>(R.id.btnDiscardConfirm).setOnClickListener {
            dialog.dismiss()
            discardAndFinish()
        }
        dialog.setCancelable(true)
        discardDialog = dialog
        dialog.show()
    }

    private fun discardAndFinish() {
        if (finished) return
        finished = true
        deleteTemps()
        setResult(RESULT_DISCARD)
        finish()
    }

    private fun deleteTemps() {
        // M-S5: only this session's files (built + in-progress
        // variants) — never another Export screen's temps.
        for (file in (built.map { it.second } + sessionFiles).distinct()) {
            try { file.delete() } catch (_: Throwable) { }
        }
    }

    override fun onDestroy() {
        // M-S5: stop the build thread (it checks this flag
        // between tiers) before deleting anything.
        buildCancelled = true
        super.onDestroy()
        // If the system killed the screen mid-build, the temps
        // are cache files and the OS clears them anyway.
        // deleteTemps() removes ONLY this session's files.
        if (!finished) deleteTemps()
    }
}
