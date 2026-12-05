package com.hakunaa.app.whatsapp

import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.hakunaa.app.R
import com.hakunaa.app.core.CacheManager
import com.hakunaa.app.core.FileUtils
import com.hakunaa.app.core.MediaStoreSaver
import com.hakunaa.app.image.ImageCompressor
import com.hakunaa.app.pdf.PdfTools
import com.hakunaa.app.video.ExoVideoView
import com.hakunaa.app.video.VideoCompressor
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.PDFRenderer
import java.io.File
import com.hakunaa.app.core.StatusBar

/**
 * WhatsApp Optimize — one tap: pick a video, photo or PDF, see its
 * details + preview, confirm, and get a copy that fits WhatsApp.
 * Targets: video ≤ 16 MB (WhatsApp's media limit — bigger videos
 * get re-compressed by WhatsApp itself), photo ≤ 200 KB at max
 * 1600 px (WhatsApp downscales photos anyway), PDF ≤ 16 MB via
 * Smart Compress. Output is never bigger than the input — if a
 * file is already within limits, it is saved as-is and shared.
 *
 * NO auto-save (v0.1.192): optimizing only shows the result with
 * a preview — the file is saved only when the user taps Save.
 * Share to WhatsApp works without saving (FileProvider).
 *
 * v0.1.271 FULL REDESIGN (pending batch, code only): PdfExport
 * professional language — light #F6F7F9 background, white
 * MaterialCardView cards (12dp corners, 1dp #D9DEE6 stroke),
 * MaterialToolbar header, pinned bottom bar (Back + primary
 * action). WhatsApp green accent kept (#128C7E). Screens:
 * Pick (three pick cards + limits card) → Detail (preview card
 * on top, file card + target chip, status / progress) → Result
 * (before/after sizes on a card, Share + Save in the bottom
 * bar, View for all three kinds — PDF in an external viewer,
 * video in the in-app player, photo fullscreen). Functional fixes in this version:
 * - H14: optimizeImage / optimizePdf threads are try/catch
 *   guarded — no more stuck "Optimizing…" on failure.
 * - H15: header Back, bottom-bar Back and system Back all run
 *   the same handleBack() (optimize guard + unsaved-result
 *   confirm); completion callbacks guard isDestroyed /
 *   isFinishing so a dead screen is never touched.
 * - H16: saveResult runs on a background thread (no UI freeze
 *   on a large video copy).
 * - M-F1: details + result previews (video frame, PDF first
 *   page, EXIF-aware photo) decode on a background thread.
 * - M-F2: the picked file keeps its SOURCE extension on the
 *   cached copy (.mov stays .mov, .png stays .png); an animated
 *   GIF is warned about (first frame only, animation lost).
 * - L-F2: the wa_img_resize_ intermediate is deleted once the
 *   result is chosen, and wa_pick_ / wa_img_resize_ no longer
 *   appear in the Cache tab (CacheManager.isCacheFile).
 * - L-F8: the fullscreen player pauses in onPause.
 */
class WhatsAppOptimizeActivity : AppCompatActivity() {

    companion object {
        const val VIDEO_TARGET_BYTES = 16L * 1024 * 1024
        const val IMAGE_TARGET_BYTES = 200L * 1024
        const val IMAGE_MAX_DIMENSION = 1600
        const val PDF_TARGET_BYTES = 16L * 1024 * 1024
    }

    private enum class Kind { VIDEO, IMAGE, PDF }

    /** One decoded preview: its meta line + bitmap (null = no preview). */
    private data class PreviewData(val meta: String, val bitmap: android.graphics.Bitmap?)

    private var pickedFile: File? = null
    private var pickedKind: Kind? = null
    private var pickedName: String = "file"
    /** Source extension kept on the cached copy (M-F2): ".mov"
     *  stays ".mov", ".png" stays ".png" — never forced to
     *  .mp4 / .jpg. Defaults per kind when the name has none. */
    private var pickedExt: String = "mp4"
    /** True when the picked image is an animated GIF — the
     *  optimizer keeps the first frame only (warned in UI). */
    private var pickedIsGif: Boolean = false
    private var optimizing = false
    /** A pick copy is running on a background thread. */
    private var readingPick = false
    /** A save is running on a background thread (double-tap guard). */
    private var saving = false
    /** The themed "Result not saved yet?" confirm dialog — kept
     *  so a second Back press cannot stack a second one. */
    private var unsavedDialog: Dialog? = null
    /** Step-1 resize intermediate (optimizeImage only) — deleted
     *  as soon as the result is chosen (L-F2). */
    private var resizeIntermediate: File? = null

    // Result (not saved yet — Save is the only thing that saves).
    private var resultFile: File? = null
    private var resultKind: Kind? = null
    private var resultBefore: Long = 0
    private var resultExt: String = ""
    private var savedUri: Uri? = null
    private var savedMime: String = ""

    // Full-screen in-app video player.
    private var fullScreenRoot: FrameLayout? = null
    private var fullScreenPlayer: ExoVideoView? = null
    private val playerHandler = Handler(Looper.getMainLooper())

    // Full-screen in-app image viewer (result View for photos).
    private var fullScreenImageRoot: FrameLayout? = null
    private var fullScreenImageBitmap: android.graphics.Bitmap? = null
    private var fullScreenImageToken = 0

    // v0.1.255: two-screen flow — Pick screen vs Detail screen.
    // Picking a file goes to the Detail screen (no scrolling to
    // find the file below the pick cards).
    private var showingDetail = false

    /** Generation counters: a preview thread that finishes after
     *  a newer pick / result must not paint the old bitmap or
     *  meta over the new screen (M-F1). */
    private var detailsToken = 0
    private var resultToken = 0

    /** True while this screen can still be touched — every
     *  completion callback checks it first (H15). */
    private fun isAlive(): Boolean = !isDestroyed && !isFinishing

    /** Pick screen: pick cards + limits; header shows X (closes).
     *  v0.1.256: the fixed bottom bar hides with the detail screen. */
    private fun showPickScreen() {
        showingDetail = false
        findViewById<View>(R.id.pickScroll).visibility = View.VISIBLE
        findViewById<View>(R.id.detailScroll).visibility = View.GONE
        findViewById<View>(R.id.detailBottomBar).visibility = View.GONE
        findViewById<MaterialToolbar>(R.id.toolbar)
            .setNavigationIcon(R.drawable.ic_close)
    }

    /** Detail screen: file card + Optimize + result; header shows
     *  a back arrow (returns to the Pick screen).
     *  v0.1.256: the fixed bottom bar (Optimize / Save) shows here. */
    private fun showDetailScreen() {
        showingDetail = true
        findViewById<View>(R.id.pickScroll).visibility = View.GONE
        findViewById<View>(R.id.detailScroll).visibility = View.VISIBLE
        findViewById<View>(R.id.detailBottomBar).visibility = View.VISIBLE
        findViewById<MaterialToolbar>(R.id.toolbar)
            .setNavigationIcon(R.drawable.ic_arrow_back)
    }

    private val pickVideo = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { onPicked(it, Kind.VIDEO) }
    }
    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { onPicked(it, Kind.IMAGE) }
    }
    private val pickPdf = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { onPicked(it, Kind.PDF) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_whatsapp_optimize)
        // Status bar (v0.1.97): keep it visible, no overlap.
        StatusBar.setup(this, true)
        // v0.1.271: MaterialToolbar header (PdfExport style).
        // Its navigation icon is dynamic — X on the Pick screen
        // (closes), back arrow on the Detail screen (returns to
        // Pick) — and it runs the SAME handleBack() as the system
        // Back key and the bottom-bar Back button (H15: the old
        // header X bypassed the optimize guard + unsaved-result
        // confirm).
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener {
            handleBack()
        }

        findViewById<View>(R.id.rowPickVideo).setOnClickListener {
            if (!optimizing && !readingPick) pickVideo.launch("video/*")
        }
        findViewById<View>(R.id.rowPickImage).setOnClickListener {
            if (!optimizing && !readingPick) pickImage.launch("image/*")
        }
        findViewById<View>(R.id.rowPickPdf).setOnClickListener {
            if (!optimizing && !readingPick) pickPdf.launch("application/pdf")
        }
        findViewById<View>(R.id.btnBack).setOnClickListener { handleBack() }
        findViewById<Button>(R.id.btnOptimize).setOnClickListener { if (!optimizing) startOptimize() }
        findViewById<Button>(R.id.btnSave).setOnClickListener { saveResult() }
        findViewById<Button>(R.id.btnShareWa).setOnClickListener { shareToWhatsApp() }
        findViewById<View>(R.id.btnViewResult).setOnClickListener { viewResult() }
        findViewById<View>(R.id.ivPlayOverlay).setOnClickListener {
            pickedFile?.let { if (pickedKind == Kind.VIDEO) playVideo(it) }
        }
        findViewById<View>(R.id.ivPreview).setOnClickListener {
            pickedFile?.let { if (pickedKind == Kind.VIDEO) playVideo(it) }
        }
        findViewById<View>(R.id.ivResultPlayOverlay).setOnClickListener {
            resultFile?.let { if (resultKind == Kind.VIDEO) playVideo(it) }
        }
        findViewById<View>(R.id.ivResultPreview).setOnClickListener {
            resultFile?.let { if (resultKind == Kind.VIDEO) playVideo(it) }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBack()
            }
        })
    }

    /**
     * THE one Back path — system Back, toolbar navigation and the
     * bottom-bar Back button all come here (H15), so they can
     * never disagree again.
     * - Fullscreen player open: close it.
     * - Optimizing: stay (there is no cancel — leaving would
     *   strand the run, v0.1.260 H22).
     * - A pick copy in flight: back to Pick; the copy's
     *   completion sees showingDetail == false and drops it.
     * - Unsaved result on the Detail screen: ask first.
     * - Detail screen: back to Pick. Pick screen: exit.
     */
    private fun handleBack() {
        if (fullScreenRoot != null) {
            closeFullScreenPlayer()
            return
        }
        if (fullScreenImageRoot != null) {
            closeFullScreenImage()
            return
        }
        if (optimizing) {
            // v0.1.260 (audit H22): Back DURING Optimize used
            // to drop to the Pick screen while the run kept
            // going — when it finished, showResult() updated
            // views inside the HIDDEN detail screen, so the
            // result was invisible / lost. There is no cancel,
            // so stay on the Detail screen until it finishes.
            toast("Optimizing — please wait")
            return
        }
        if (readingPick) {
            showPickScreen()
            return
        }
        if (resultFile != null && savedUri == null && showingDetail) {
            // v0.1.260 (audit H22): Back with an UNSAVED
            // result used to drop to the Pick screen and lose
            // it (Save / Share unreachable). Ask first — the
            // file stays in Cache either way.
            showUnsavedResultDialog()
            return
        }
        if (showingDetail) showPickScreen() else finish()
    }

    /** "Result not saved yet?" confirm — themed to match this
     *  screen (WhatsApp green, rounded card, bottom-bar-style
     *  buttons), built the same programmatic-card way as
     *  PdfExport's Saved popup. The plain AlertDialog.Builder
     *  used before rendered as a default white card with BLUE
     *  text buttons that did not match the green screen behind
     *  it (user report, v0.1.272 phone test).
     *  Wording and behaviour are unchanged: Stay dismisses and
     *  keeps the result; Leave drops to the Pick screen (the
     *  file stays in Files → Cache); Back / outside tap = Stay. */
    private fun showUnsavedResultDialog() {
        if (unsavedDialog?.isShowing == true) return
        if (!isAlive()) return
        val density = resources.displayMetrics.density
        val accent = getColor(R.color.whatsapp_green_dark)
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
            setPadding(
                (24 * density).toInt(), (24 * density).toInt(),
                (24 * density).toInt(), (20 * density).toInt()
            )
        }
        val title = TextView(this).apply {
            text = "Result not saved yet?"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.hakunaa_text))
        }
        val message = TextView(this).apply {
            text = "Go back and lose this optimized file? It stays in Files → Cache, but you will need to optimize again to save or share it from here."
            textSize = 15f
            setTextColor(getColor(R.color.hakunaa_text_secondary))
            setPadding(0, (12 * density).toInt(), 0, 0)
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (20 * density).toInt(), 0, 0)
        }
        fun actionButton(text: String, filled: Boolean): MaterialButton {
            return MaterialButton(this).apply {
                this.text = text
                cornerRadius = (12 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(
                    0, (48 * density).toInt(), 1f
                ).apply {
                    marginStart = (6 * density).toInt()
                    marginEnd = (6 * density).toInt()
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
        val stayBtn = actionButton("Stay", true)
        val leaveBtn = actionButton("Leave", false)
        stayBtn.setOnClickListener { dialog.dismiss() }
        leaveBtn.setOnClickListener {
            dialog.dismiss()
            showPickScreen()
        }
        buttons.addView(stayBtn)
        buttons.addView(leaveBtn)
        inner.addView(title)
        inner.addView(message)
        inner.addView(buttons)
        card.addView(inner)
        outer.addView(card)
        dialog.setContentView(outer)
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.setOnDismissListener { unsavedDialog = null }
        unsavedDialog = dialog
        try {
            dialog.show()
        } catch (_: Throwable) {
            // The popup could not be shown (e.g. the screen is
            // going away): stay on the result screen — never
            // drop a result the user did not confirm leaving.
            unsavedDialog = null
        }
    }

    override fun onPause() {
        // v0.1.271 (audit L-F8): the fullscreen player used to
        // keep playing when the user pressed Home / switched
        // apps — only onDestroy closed it. Pause here; the
        // player stays open and the user resumes with one tap.
        try {
            if (fullScreenPlayer?.isPlaying() == true) fullScreenPlayer?.pause()
        } catch (_: Throwable) {
        }
        super.onPause()
    }

    override fun onDestroy() {
        // v0.1.270 (C5): drop the in-use registration — the
        // activity is going away, so the picked file is no longer
        // a live job's input and normal cache expiry applies again.
        pickedFile?.let { try { CacheManager.unmarkInUse(it) } catch (_: Throwable) { } }
        // v0.1.271 (L-F2): a resize intermediate is never a
        // result — drop it with the screen instead of leaving
        // it for cache expiry.
        dropResizeIntermediate()
        closeFullScreenPlayer()
        closeFullScreenImage()
        unsavedDialog?.dismiss()
        super.onDestroy()
    }

    /**
     * Source extension for the cached pick copy (M-F2): the
     * display name's extension when it is a known container for
     * this kind, else the content MIME subtype, else the kind
     * default. A ".mov" stays ".mov" (its display name and its
     * stored MIME stay true) and a ".png" stays ".png" — the
     * old code forced every video to ".mp4" and every image to
     * ".jpg". Unknown / missing extensions fall back safely.
     */
    private fun sourceExtension(uri: Uri, displayName: String, kind: Kind): String {
        val allowed = when (kind) {
            Kind.VIDEO -> setOf(
                "mp4", "mov", "mkv", "webm", "avi", "3gp", "m4v",
                "ts", "flv", "wmv", "mpg"
            )
            Kind.IMAGE -> setOf(
                "jpg", "jpeg", "png", "webp", "gif", "bmp",
                "tif", "tiff", "avif", "heic"
            )
            Kind.PDF -> setOf("pdf")
        }
        val fromName = displayName.substringAfterLast('.', "")
            .lowercase().trim()
        if (fromName in allowed) return fromName
        val mimeSubtype = try {
            contentResolver.getType(uri)?.substringAfter('/', "")?.lowercase()?.trim()
        } catch (_: Throwable) {
            null
        }
        val mapped = when (mimeSubtype) {
            "jpeg" -> "jpg"
            "quicktime" -> "mov"
            "x-matroska" -> "mkv"
            "x-ms-wmv" -> "wmv"
            else -> mimeSubtype
        }
        if (mapped != null && mapped in allowed) return mapped
        return when (kind) {
            Kind.VIDEO -> "mp4"
            Kind.IMAGE -> "jpg"
            Kind.PDF -> "pdf"
        }
    }

    private fun onPicked(uri: Uri, kind: Kind) {
        if (optimizing || readingPick) return
        val name = FileUtils.fileName(contentResolver, uri)
        val ext = sourceExtension(uri, name, kind)
        readingPick = true
        // Show the Detail screen at once with a "Reading file…"
        // state — the copy itself runs on a background thread,
        // so a large video no longer freezes the picker (M-F1
        // pattern: no heavy work on the UI thread).
        showDetailScreen()
        findViewById<TextView>(R.id.tvFileName).text = name
        findViewById<TextView>(R.id.tvKindChip).text = when (kind) {
            Kind.VIDEO -> "Video"
            Kind.IMAGE -> "Photo"
            Kind.PDF -> "PDF"
        }
        findViewById<TextView>(R.id.tvDetails).text = "Reading file…"
        findViewById<View>(R.id.tvGifWarning).visibility = View.GONE
        findViewById<View>(R.id.cardDetails).visibility = View.GONE
        findViewById<View>(R.id.resultInfo).visibility = View.GONE
        // v0.1.272: a previous result hides the target chip + the
        // status line (no-scroll result screen) — a new pick
        // restores both before the details load.
        findViewById<View>(R.id.tvTarget).visibility = View.VISIBLE
        findViewById<View>(R.id.tvStatus).visibility = View.VISIBLE
        findViewById<View>(R.id.resultButtons).visibility = View.GONE
        findViewById<View>(R.id.layoutOptimizeBar).visibility = View.VISIBLE
        findViewById<Button>(R.id.btnOptimize).isEnabled = false
        findViewById<View>(R.id.btnBack).isEnabled = false
        findViewById<View>(R.id.layoutProgress).visibility = View.VISIBLE
        findViewById<ProgressBar>(R.id.progressBar).isIndeterminate = true
        findViewById<TextView>(R.id.tvProgressText).text = "Reading file…"
        setStatus("Reading file…")
        Thread {
            val file = try {
                FileUtils.copyUriToCache(this, uri, "wa_pick_${System.currentTimeMillis()}.$ext")
            } catch (_: Throwable) {
                null
            }
            runOnUiThread {
                readingPick = false
                if (!isAlive()) return@runOnUiThread
                // The user backed out while the copy ran — drop
                // the copy; nothing adopted it.
                if (!showingDetail) {
                    file?.let { try { it.delete() } catch (_: Throwable) { } }
                    return@runOnUiThread
                }
                findViewById<View>(R.id.btnBack).isEnabled = true
                if (file == null || !file.exists() || file.length() == 0L) {
                    // v0.1.260 (audit M-W8): copyUriToCache returns
                    // the File even when the source could not be
                    // read (openInputStream() null) — a phantom
                    // 0-byte pick would otherwise be "optimized"
                    // and "saved". Abort here, before any state
                    // is set, if the copy does not exist or is empty.
                    file?.let { try { it.delete() } catch (_: Throwable) { } }
                    hideProgress()
                    toast("Couldn't read that file")
                    showPickScreen()
                    return@runOnUiThread
                }
                // v0.1.270 (C5): register the picked file in-use so
                // cleanExpired cannot delete it while an optimize is
                // running or waiting (its lastModified never changes
                // while the job runs, so it ages past the duration) —
                // and drop the previous pick's registration. Unregistered
                // again in onDestroy.
                val oldPicked = pickedFile
                if (oldPicked != null && oldPicked != file) {
                    try { CacheManager.unmarkInUse(oldPicked) } catch (_: Throwable) { }
                }
                // A previous pick's resize intermediate is stale now.
                dropResizeIntermediate()
                pickedFile = file
                if (file.exists()) CacheManager.markInUse(file)
                pickedKind = kind
                pickedName = name
                pickedExt = ext
                // M-F2: an animated GIF picked via image/* is
                // reduced to a static first frame by the image
                // engine (JPEG/WebP stills) — warn in the UI
                // instead of silently dropping the animation.
                pickedIsGif = (kind == Kind.IMAGE && ext == "gif")
                if (pickedIsGif) toast("Animated GIF — only the first frame is kept")
                resultFile = null
                resultKind = null
                savedUri = null
                savedMime = ""
                saving = false
                hideProgress()
                showDetails(file, kind, name)
                findViewById<Button>(R.id.btnOptimize).isEnabled = true
                setStatus("Ready — tap Optimize for WhatsApp to start.")
                // v0.1.255: go to the Detail (next) screen — the file no
                // longer appears below the pick cards by scrolling.
                showDetailScreen()
            }
        }.start()
    }

    /** Recycle the bitmap a preview ImageView currently holds
     *  (if any) before it is replaced or cleared — v0.1.260
     *  (audit L-W2): the old previews were dropped with
     *  setImageBitmap(null) and never recycled, leaking one full
     *  preview bitmap per pick / result. */
    private fun recyclePreviewBitmap(view: ImageView) {
        val old = (view.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        if (old != null && !old.isRecycled) {
            try { old.recycle() } catch (_: Throwable) { }
        }
        view.setImageBitmap(null)
    }

    /**
     * Picked-file details + preview. The meta text (size) and the
     * target chip appear at once; the heavy work — video frame
     * grab, PDF first-page render, EXIF-aware photo decode —
     * runs on a background thread (M-F1: it used to run on the
     * UI thread, freezing the app on a large PDF / long video).
     * A stale thread (newer pick since) recycles its bitmap and
     * paints nothing. Previews still recycle correctly.
     */
    private fun showDetails(file: File, kind: Kind, name: String) {
        val token = ++detailsToken
        findViewById<TextView>(R.id.tvFileName).text = name
        findViewById<TextView>(R.id.tvKindChip).text = when (kind) {
            Kind.VIDEO -> "Video"
            Kind.IMAGE -> "Photo"
            Kind.PDF -> "PDF"
        }
        findViewById<View>(R.id.tvGifWarning).visibility =
            if (kind == Kind.IMAGE && pickedIsGif) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.tvDetails).text = FileUtils.formatSize(file.length())
        findViewById<TextView>(R.id.tvTarget).text = when (kind) {
            Kind.VIDEO -> "Target: under 16 MB, H.264 — so WhatsApp sends it as-is instead of re-compressing it."
            Kind.IMAGE -> "Target: under 200 KB, max 1600 px — WhatsApp downscales photos anyway."
            Kind.PDF -> "Target: under 16 MB via Smart Compress — smaller PDFs send faster."
        }
        val preview = findViewById<ImageView>(R.id.ivPreview)
        val playOverlay = findViewById<ImageView>(R.id.ivPlayOverlay)
        recyclePreviewBitmap(preview)
        preview.visibility = View.GONE
        playOverlay.visibility = View.GONE
        // v0.1.256: the preview card now holds BOTH the picked file
        // and the result — hide the result side so only the picked
        // file shows here.
        findViewById<ImageView>(R.id.ivResultPreview).visibility = View.GONE
        findViewById<ImageView>(R.id.ivResultPlayOverlay).visibility = View.GONE
        findViewById<MaterialCardView>(R.id.cardDetails).visibility = View.VISIBLE
        Thread {
            val data: PreviewData? = try {
                when (kind) {
                    Kind.VIDEO -> {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(file.absolutePath)
                            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: "?"
                            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: "?"
                            val meta = StringBuilder(FileUtils.formatSize(file.length()))
                            if (durMs > 0) meta.append(" • ${formatDuration(durMs)}")
                            meta.append(" • ${w}x$h")
                            val bmp = retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            PreviewData(meta.toString(), bmp)
                        } finally {
                            try { retriever.release() } catch (_: Throwable) { }
                        }
                    }
                    Kind.IMAGE -> {
                        // v0.1.260 (audit M-W5): the preview used raw
                        // BitmapFactory.decodeFile, which ignores EXIF —
                        // a portrait phone photo showed sideways / as a
                        // thin band. decodeBitmapWithExif (cap 800px, the
                        // same preview size as before, H10 pattern) shows
                        // it upright. The details line keeps the ORIGINAL
                        // dimensions, swapped when the EXIF rotation is
                        // 90°/270° (the displayed width/height swap).
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(file.absolutePath, bounds)
                        val swapped = FileUtils.exifRotationDegrees(file.absolutePath) == 90f ||
                            FileUtils.exifRotationDegrees(file.absolutePath) == 270f
                        val w = if (swapped) bounds.outHeight else bounds.outWidth
                        val h = if (swapped) bounds.outWidth else bounds.outHeight
                        val meta = "${FileUtils.formatSize(file.length())} • ${w}x${h} px"
                        PreviewData(meta, FileUtils.decodeBitmapWithExif(file.absolutePath, 800))
                    }
                    Kind.PDF -> {
                        // v0.1.260 (audit L-W1): the document was loaded
                        // TWICE — once for the page count, once for the
                        // first-page render. One load now serves both;
                        // the single .use still closes it correctly.
                        PDDocument.load(file).use { doc ->
                            val pages = doc.numberOfPages
                            val meta = if (pages > 0) {
                                "${FileUtils.formatSize(file.length())} • $pages pages"
                            } else {
                                FileUtils.formatSize(file.length())
                            }
                            val bmp = if (pages > 0) {
                                PDFRenderer(doc).renderImageWithDPI(0, 72f)
                            } else {
                                null
                            }
                            PreviewData(meta, bmp)
                        }
                    }
                }
            } catch (_: Throwable) {
                null
            }
            runOnUiThread {
                if (!isAlive() || token != detailsToken) {
                    // Stale or dead — recycle the bitmap instead
                    // of painting it over the newer screen.
                    data?.bitmap?.let {
                        try { if (!it.isRecycled) it.recycle() } catch (_: Throwable) { }
                    }
                    return@runOnUiThread
                }
                if (data == null) return@runOnUiThread
                findViewById<TextView>(R.id.tvDetails).text = data.meta
                data.bitmap?.let {
                    preview.setImageBitmap(it)
                    preview.visibility = View.VISIBLE
                    if (kind == Kind.VIDEO) playOverlay.visibility = View.VISIBLE
                }
            }
        }.start()
    }

    private fun startOptimize() {
        val file = pickedFile ?: return
        val kind = pickedKind ?: return
        if (readingPick) return
        optimizing = true
        findViewById<Button>(R.id.btnOptimize).isEnabled = false
        findViewById<View>(R.id.btnBack).isEnabled = false
        findViewById<View>(R.id.resultInfo).visibility = View.GONE
        findViewById<View>(R.id.layoutProgress).visibility = View.VISIBLE
        val progress = findViewById<ProgressBar>(R.id.progressBar)
        // Indeterminate until the first real progress value arrives:
        // some videos report no duration, so no progress values come
        // at all — the bar must keep spinning instead of sitting at 0.
        progress.isIndeterminate = true
        progress.progress = 0
        findViewById<TextView>(R.id.tvProgressText).text = "Optimizing…"
        setStatus("Optimizing…")
        when (kind) {
            Kind.VIDEO -> optimizeVideo(file)
            Kind.IMAGE -> optimizeImage(file)
            Kind.PDF -> optimizePdf(file)
        }
    }

    private fun hideProgress() {
        findViewById<View>(R.id.layoutProgress).visibility = View.GONE
    }

    private fun updateProgress(p: Int) {
        if (!isAlive()) return
        val progress = findViewById<ProgressBar>(R.id.progressBar)
        progress.isIndeterminate = false
        progress.progress = p
        findViewById<TextView>(R.id.tvProgressText).text = "Optimizing… $p%"
    }

    private fun optimizeVideo(file: File) {
        val inputSize = file.length()
        // No "already under the limit" skip: even a video that already
        // fits gets best-compressed (CRF 28 first, quality kept) if it
        // can be made smaller. Only a video that cannot shrink at all
        // is left as-is.
        val out = File(cacheDir, "hakunaa_wa_video_${System.currentTimeMillis()}.mp4")
        VideoCompressor.compressForWhatsApp(
            file.absolutePath, out.absolutePath, inputSize, VIDEO_TARGET_BYTES,
            onProgress = { p -> runOnUiThread { updateProgress(p) } },
            onDone = { ok, note ->
                runOnUiThread {
                    if (!isAlive()) return@runOnUiThread
                    if (!ok) {
                        optimizeFailed("Couldn't optimize: $note")
                    } else {
                        showResult(out, Kind.VIDEO, inputSize, note, "mp4")
                    }
                }
            }
        )
    }

    private fun optimizeImage(file: File) {
        Thread {
            // v0.1.271 (audit H14): this thread used to have NO
            // try/catch — any failure (decode crash, disk full)
            // left "Optimizing…" stuck forever with `optimizing`
            // still true. Any failure now reaches optimizeFailed,
            // which resets the flag and restores the Optimize button.
            try {
                val inputSize = file.length()
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                // No "already under the limit" skip: even a photo that
                // already fits gets best-compressed with quality kept.
                // Step 1: resize to max 1600 px if needed (no visible loss
                // on phone screens).
                var working = file
                val largest = maxOf(bounds.outWidth, bounds.outHeight)
                if (largest > IMAGE_MAX_DIMENSION) {
                    val resized = File(cacheDir, "wa_img_resize_${System.currentTimeMillis()}.jpg")
                    if (ImageCompressor.resize(file, resized, IMAGE_MAX_DIMENSION)) {
                        working = resized
                        resizeIntermediate = resized
                    }
                }
                // Step 2: best quality first — try JPEG/WebP 85/70/60 and
                // keep the smallest. If it fits the target, that is the
                // best result: smallest file at the highest quality.
                val best = ImageCompressor.compressBest(working, File(cacheDir, "hakunaa_wa_img_best_${System.currentTimeMillis()}"))
                if (best != null && best.first.length() <= IMAGE_TARGET_BYTES) {
                    val (bestFile, format, note) = best
                    runOnUiThread {
                        if (!isAlive()) return@runOnUiThread
                        showResult(bestFile, Kind.IMAGE, inputSize, note, format.extension)
                    }
                    return@Thread
                }
                // Step 3: still over target — binary-search the JPEG
                // quality to hit it.
                val out = File(cacheDir, "hakunaa_wa_img_${System.currentTimeMillis()}.jpg")
                val targetResult = ImageCompressor.compressToTargetSize(working, out, IMAGE_TARGET_BYTES)
                runOnUiThread {
                    if (!isAlive()) return@runOnUiThread
                    val targetOk = targetResult != null && targetResult.exists() && targetResult.length() < inputSize
                    when {
                        targetOk -> {
                            best?.first?.let { try { it.delete() } catch (_: Throwable) { } }
                            showResult(targetResult!!, Kind.IMAGE, inputSize, "", "jpg")
                        }
                        best != null -> {
                            // Smallest possible, still over target — keep it anyway.
                            try { out.delete() } catch (_: Throwable) { }
                            val (bestFile, format, note) = best
                            showResult(bestFile, Kind.IMAGE, inputSize, "$note (still over 200 KB, smallest possible)", format.extension)
                        }
                        else -> {
                            try { out.delete() } catch (_: Throwable) { }
                            finishWithOriginal(file, Kind.IMAGE, "Already as small as it gets — ready as-is.")
                        }
                    }
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    if (!isAlive()) return@runOnUiThread
                    optimizeFailed("Couldn't optimize: ${t.message ?: "unknown error"}")
                }
            }
        }.start()
    }

    private fun optimizePdf(file: File) {
        Thread {
            // v0.1.271 (audit H14): same missing try/catch as
            // optimizeImage — a Smart Compress failure used to
            // strand the screen on "Optimizing…" forever.
            try {
                val inputSize = file.length()
                val out = File(cacheDir, "hakunaa_wa_pdf_${System.currentTimeMillis()}.pdf")
                PdfTools.compressSmartBest(file, out)
                runOnUiThread {
                    if (!isAlive()) return@runOnUiThread
                    if (out.exists() && out.length() < inputSize) {
                        val extra = if (out.length() > PDF_TARGET_BYTES) " Still over 16 MB — WhatsApp will send it as a document." else ""
                        showResult(out, Kind.PDF, inputSize, extra, "pdf")
                    } else {
                        // Already the smallest it can be — save the original as-is.
                        try { out.delete() } catch (_: Throwable) { }
                        finishWithOriginal(file, Kind.PDF, "Already as small as it gets — ready as-is.")
                    }
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    if (!isAlive()) return@runOnUiThread
                    optimizeFailed("Couldn't optimize: ${t.message ?: "unknown error"}")
                }
            }
        }.start()
    }

    /** Delete the step-1 resize intermediate, if one exists.
     *  It is never the result and never the picked file — once
     *  the result is chosen (or the pick is replaced, or the
     *  run fails, or the screen dies) it is garbage (L-F2). */
    private fun dropResizeIntermediate() {
        val f = resizeIntermediate
        resizeIntermediate = null
        if (f != null && f != resultFile && f != pickedFile) {
            try { f.delete() } catch (_: Throwable) { }
        }
    }

    /** The file is already within WhatsApp's limits — show it as-is. */
    private fun finishWithOriginal(file: File, kind: Kind, message: String) {
        if (!isAlive()) return
        // v0.1.260 (audit M-W8): never publish a phantom pick —
        // if the file is missing or 0 bytes, stop here instead of
        // showing (and letting the user save) an empty file.
        if (!file.exists() || file.length() == 0L) {
            optimizing = false
            hideProgress()
            findViewById<Button>(R.id.btnOptimize).isEnabled = true
            findViewById<View>(R.id.btnBack).isEnabled = true
            setStatus("Couldn't optimize — the file couldn't be read.")
            toast("Couldn't read that file")
            return
        }
        // The as-is result keeps the SOURCE extension (M-F2): a
        // .mov video is shared/saved as .mov, a .png as .png.
        val ext = pickedName.substringAfterLast('.', "").ifBlank {
            when (kind) {
                Kind.VIDEO -> "mp4"
                Kind.IMAGE -> "jpg"
                Kind.PDF -> "pdf"
            }
        }
        dropResizeIntermediate()
        showResult(file, kind, file.length(), message, ext)
    }

    /**
     * Show the result — preview + sizes — WITHOUT saving. The file
     * is saved only when the user taps Save. The output is never
     * bigger than the input — callers check that before reaching here.
     */
    private fun showResult(out: File, kind: Kind, before: Long, note: String, ext: String) {
        if (!isAlive()) return
        optimizing = false
        hideProgress()
        dropResizeIntermediate()
        resultFile = out
        resultKind = kind
        resultBefore = before
        resultExt = ext
        savedUri = null
        savedMime = ""
        saving = false
        val after = out.length()
        val sizes = if (after < before) {
            "${FileUtils.formatSize(before)} → ${FileUtils.formatSize(after)}  •  ${FileUtils.savedPercent(before, after)}"
        } else {
            FileUtils.formatSize(after)
        }
        findViewById<TextView>(R.id.tvResultSizes).text = sizes
        val targetText = when (kind) {
            Kind.VIDEO -> if (after <= VIDEO_TARGET_BYTES) "Under 16 MB — WhatsApp sends it as-is." else "Still over 16 MB — WhatsApp will re-compress it."
            Kind.IMAGE -> if (after <= IMAGE_TARGET_BYTES) "Under 200 KB — ready for WhatsApp." else "Still over 200 KB — smallest possible."
            Kind.PDF -> if (after <= PDF_TARGET_BYTES) "Under 16 MB — sends faster on WhatsApp." else "Still over 16 MB — WhatsApp will send it as a document."
        }
        findViewById<TextView>(R.id.tvResultTarget).text =
            if (note.isNotBlank()) "$targetText $note" else targetText
        findViewById<TextView>(R.id.tvSaved).visibility = View.GONE
        findViewById<Button>(R.id.btnSave).apply {
            text = "Save"
            isEnabled = true
        }
        // v0.1.271: the bottom bar swaps Optimize -> Share + Save
        // (no Done — v0.1.272 removed it; the toolbar back arrow
        // is the way out). Back stays available on the toolbar.
        findViewById<View>(R.id.layoutOptimizeBar).visibility = View.GONE
        findViewById<View>(R.id.resultButtons).visibility = View.VISIBLE
        findViewById<View>(R.id.btnBack).isEnabled = true
        // v0.1.256 redesign: the preview card now shows the RESULT
        // (hide the picked-file preview), the result info shows in
        // the CENTER, and the bottom bar swaps Optimize -> Share +
        // Save.
        findViewById<ImageView>(R.id.ivPreview).visibility = View.GONE
        findViewById<ImageView>(R.id.ivPlayOverlay).visibility = View.GONE
        // v0.1.273: View for ALL three kinds, same button, same
        // place, same pill style — PDF opens in an external
        // viewer, video plays in-app, photo opens fullscreen.
        // (Before this it was PDF-only; image/video results had
        // no View button at all — user report, v0.1.272 test.)
        findViewById<Button>(R.id.btnViewResult).apply {
            visibility = View.VISIBLE
            text = when (kind) {
                Kind.PDF -> "View PDF"
                Kind.VIDEO -> "View video"
                Kind.IMAGE -> "View photo"
            }
        }
        showResultPreview(out, kind)
        findViewById<View>(R.id.resultInfo).visibility = View.VISIBLE
        // v0.1.272: no-scroll result screen — the target chip and
        // the status line are redundant here (the result card
        // carries the target line; the Save button + "Saved to …"
        // line carry the state), so hide them and let the result
        // card sit above the fold. Restored on the next pick.
        findViewById<View>(R.id.tvTarget).visibility = View.GONE
        findViewById<View>(R.id.tvStatus).visibility = View.GONE
        setStatus("Preview it, then Save or Share to WhatsApp.")
    }

    /**
     * Preview of the OPTIMIZED file on the result card. Decodes
     * on a background thread (M-F1: video frame grab + PDF
     * first-page render used to run on the UI thread). A stale
     * thread recycles its bitmap and paints nothing.
     */
    private fun showResultPreview(file: File, kind: Kind) {
        val token = ++resultToken
        val preview = findViewById<ImageView>(R.id.ivResultPreview)
        val playOverlay = findViewById<ImageView>(R.id.ivResultPlayOverlay)
        recyclePreviewBitmap(preview)
        preview.visibility = View.GONE
        playOverlay.visibility = View.GONE
        Thread {
            val bitmap: android.graphics.Bitmap? = try {
                when (kind) {
                    Kind.VIDEO -> {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(file.absolutePath)
                            retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        } finally {
                            try { retriever.release() } catch (_: Throwable) { }
                        }
                    }
                    Kind.IMAGE -> {
                        // v0.1.260 (audit M-W5): EXIF-aware preview, same
                        // as showDetails — raw decodeFile showed portrait
                        // photos sideways here too.
                        FileUtils.decodeBitmapWithExif(file.absolutePath, 800)
                    }
                    Kind.PDF -> {
                        PDDocument.load(file).use { doc ->
                            if (doc.numberOfPages > 0) {
                                PDFRenderer(doc).renderImageWithDPI(0, 72f)
                            } else {
                                null
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                null
            }
            runOnUiThread {
                if (!isAlive() || token != resultToken) {
                    bitmap?.let {
                        try { if (!it.isRecycled) it.recycle() } catch (_: Throwable) { }
                    }
                    return@runOnUiThread
                }
                bitmap?.let {
                    preview.setImageBitmap(it)
                    preview.visibility = View.VISIBLE
                    if (kind == Kind.VIDEO) playOverlay.visibility = View.VISIBLE
                }
            }
        }.start()
    }

    /** Save the result to shared storage — the ONLY thing that saves.
     *  v0.1.271 (audit H16): MediaStoreSaver.save copies the whole
     *  file — on the MAIN thread a large video froze the UI. It
     *  now runs on a background thread (PdfExportActivity.saveChosen
     *  pattern); the Save button shows "Saving…" and cannot be
     *  double-tapped while the copy runs. */
    private fun saveResult() {
        if (saving) return
        val out = resultFile ?: return
        val kind = resultKind ?: return
        saving = true
        findViewById<Button>(R.id.btnSave).apply {
            text = "Saving…"
            isEnabled = false
        }
        setStatus("Saving…")
        Thread {
            val displayName = displayNameFor(kind, resultExt)
            val folderKind = when (kind) {
                Kind.VIDEO -> MediaStoreSaver.Kind.VIDEO
                Kind.IMAGE -> MediaStoreSaver.Kind.IMAGE
                Kind.PDF -> MediaStoreSaver.Kind.DOCUMENT
            }
            val mime = mimeForExt(resultExt, kind)
            val folder = when (kind) {
                Kind.VIDEO -> "Movies/Hakunaa"
                Kind.IMAGE -> "Pictures/Hakunaa"
                Kind.PDF -> "Documents/Hakunaa"
            }
            val uri = try {
                MediaStoreSaver.save(this, out, folderKind, displayName)
            } catch (_: Throwable) {
                null
            }
            runOnUiThread {
                saving = false
                if (!isAlive()) return@runOnUiThread
                if (uri == null) {
                    toast("Couldn't save the file")
                    findViewById<Button>(R.id.btnSave).apply {
                        text = "Save"
                        isEnabled = true
                    }
                    setStatus("Preview it, then Save or Share to WhatsApp.")
                    return@runOnUiThread
                }
                savedUri = uri
                savedMime = mime
                findViewById<TextView>(R.id.tvSaved).apply {
                    text = "Saved to $folder"
                    visibility = View.VISIBLE
                }
                findViewById<Button>(R.id.btnSave).apply {
                    text = "Saved ✓"
                    isEnabled = false
                }
                setStatus("Saved — ready for WhatsApp.")
            }
        }.start()
    }

    /** View the optimized result (the result card's View button
     *  — same place and pill style for all three kinds).
     *  PDF opens in an external viewer (PdfExport View-button
     *  pattern — the app has no built-in PDF reader); video
     *  plays in the in-app fullscreen player; photo opens in
     *  the in-app fullscreen image viewer. Always the RESULT
     *  file, never the original input. View never changes the
     *  result and never saves. */
    private fun viewResult() {
        val out = resultFile ?: return
        if (!out.exists()) {
            toast("Couldn't open this file")
            return
        }
        when (resultKind) {
            Kind.PDF -> {
                try {
                    val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", out)
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/pdf")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(intent)
                } catch (_: Throwable) {
                    toast("No app can open PDF files")
                }
            }
            Kind.VIDEO -> playVideo(out)
            Kind.IMAGE -> showFullScreenImage(out)
            null -> return
        }
    }

    /** Full-screen view of the optimized PHOTO (result View
     *  button). A plain black overlay like the video player —
     *  no zoom, tap anywhere, X, or Back to close. Decodes
     *  EXIF-aware on a background thread (the result is at
     *  most 1600 px, so a 1600 cap shows it full quality); a
     *  stale decode recycles its bitmap and paints nothing. */
    private fun showFullScreenImage(file: File) {
        if (!isAlive()) return
        closeFullScreenPlayer()
        closeFullScreenImage()
        val token = ++fullScreenImageToken
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(image)
        val close = TextView(this).apply {
            text = "✕"
            textSize = 24f
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.TOP or Gravity.START }
        }
        root.addView(close)
        root.setOnClickListener { closeFullScreenImage() }
        close.setOnClickListener { closeFullScreenImage() }
        (findViewById<View>(android.R.id.content) as ViewGroup).addView(root)
        fullScreenImageRoot = root
        Thread {
            val bitmap = try {
                FileUtils.decodeBitmapWithExif(file.absolutePath, 1600)
            } catch (_: Throwable) {
                null
            }
            runOnUiThread {
                if (!isAlive() || token != fullScreenImageToken || fullScreenImageRoot !== root) {
                    bitmap?.let { try { if (!it.isRecycled) it.recycle() } catch (_: Throwable) { } }
                    return@runOnUiThread
                }
                if (bitmap == null) {
                    toast("Couldn't open this image")
                    closeFullScreenImage()
                    return@runOnUiThread
                }
                fullScreenImageBitmap = bitmap
                image.setImageBitmap(bitmap)
            }
        }.start()
    }

    private fun closeFullScreenImage() {
        val root = fullScreenImageRoot ?: return
        // Invalidate any decode still running for this viewer.
        fullScreenImageToken++
        fullScreenImageRoot = null
        try {
            (findViewById<View>(android.R.id.content) as ViewGroup).removeView(root)
        } catch (_: Throwable) {
        }
        fullScreenImageBitmap?.let {
            try { if (!it.isRecycled) it.recycle() } catch (_: Throwable) { }
        }
        fullScreenImageBitmap = null
    }

    /** Real MIME for an extension — MimeTypeMap first, kind
     *  default as fallback. The old code hardcoded "image/jpeg"
     *  for anything that was not mp4/webp/png/pdf, so an as-is
     *  .mov was shared as image/jpeg. MediaStoreSaver.save
     *  already derives the stored MIME from the extension; this
     *  keeps the SHARE mime true too. */
    private fun mimeForExt(ext: String, kind: Kind): String {
        val fromMap = try {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())
        } catch (_: Throwable) {
            null
        }
        if (!fromMap.isNullOrBlank()) return fromMap
        return when (kind) {
            Kind.VIDEO -> "video/mp4"
            Kind.IMAGE -> "image/jpeg"
            Kind.PDF -> "application/pdf"
        }
    }

    /** Share to WhatsApp directly — works WITHOUT saving first. */
    private fun shareToWhatsApp() {
        val out = resultFile ?: return
        val kind = resultKind ?: return
        val uri: Uri
        val mime: String
        if (savedUri != null) {
            uri = savedUri!!
            mime = savedMime
        } else {
            mime = mimeForExt(resultExt, kind)
            uri = try {
                FileProvider.getUriForFile(this, "${packageName}.fileprovider", out)
            } catch (_: Throwable) {
                toast("Couldn't share this file")
                return
            }
        }
        val share = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            setPackage("com.whatsapp")
        }
        try {
            startActivity(share)
        } catch (_: Throwable) {
            // WhatsApp not installed — fall back to the generic chooser.
            val fallback = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                startActivity(Intent.createChooser(fallback, "Share via"))
            } catch (_: Throwable) {
                toast("Couldn't share this file")
            }
        }
    }

    /** In-app full-screen video player (ExoPlayer, same as Video Tools). */
    private fun playVideo(file: File) {
        closeFullScreenPlayer()
        closeFullScreenImage()
        val uri = Uri.fromFile(file)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val player = ExoVideoView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(player)
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#CC000000"))
            setPadding(dp(12), dp(8), dp(12), dp(10))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.BOTTOM }
        }
        val seek = SeekBar(this).apply {
            max = 1000
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
        }
        val playPause = TextView(this).apply {
            text = "❚❚"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(4), dp(16), dp(4))
        }
        val time = TextView(this).apply {
            text = "00:00 / 00:00"
            textSize = 14f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        bottomRow.addView(playPause)
        bottomRow.addView(time)
        controls.addView(seek)
        controls.addView(bottomRow)
        root.addView(controls)
        val close = TextView(this).apply {
            text = "✕"
            textSize = 24f
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.TOP or Gravity.START }
        }
        root.addView(close)
        var userSeeking = false
        val tick = object : Runnable {
            override fun run() {
                val p = fullScreenPlayer ?: return
                if (p !== player) return
                if (p.duration > 0) {
                    if (!userSeeking) {
                        seek.progress = ((p.currentPosition.toLong() * 1000) / p.duration).toInt()
                    }
                    time.text = "${formatClock(p.currentPosition.toLong())} / ${formatClock(p.duration)}"
                    playPause.text = if (p.isPlaying()) "❚❚" else "▶"
                }
                // v0.1.260 (audit L-W10): keep re-posting even
                // while the duration is still 0 (not ready yet) —
                // the old code only re-posted when duration > 0,
                // so a video whose duration wasn't ready left the
                // time stuck at "00:00 / 00:00". The tick stops
                // when the player is closed (closeFullScreenPlayer
                // removes the callbacks).
                playerHandler.postDelayed(this, 500)
            }
        }
        player.onPrepared = {
            player.start()
            playerHandler.post(tick)
        }
        player.onError = {
            toast("Couldn't play this video")
            closeFullScreenPlayer()
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && player.duration > 0) {
                    player.seekTo((progress.toLong() * player.duration / 1000).toInt())
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) { userSeeking = true }
            override fun onStopTrackingTouch(s: SeekBar?) { userSeeking = false }
        })
        playPause.setOnClickListener {
            if (player.isPlaying()) player.pause() else player.start()
        }
        root.setOnClickListener {
            if (player.isPlaying()) player.pause() else player.start()
        }
        close.setOnClickListener { closeFullScreenPlayer() }
        (findViewById<View>(android.R.id.content) as ViewGroup).addView(root)
        fullScreenRoot = root
        fullScreenPlayer = player
        player.setVideoURI(uri)
    }

    private fun closeFullScreenPlayer() {
        val root = fullScreenRoot ?: return
        playerHandler.removeCallbacksAndMessages(null)
        try {
            fullScreenPlayer?.stopPlayback()
        } catch (_: Throwable) {
        }
        fullScreenPlayer = null
        try {
            (findViewById<View>(android.R.id.content) as ViewGroup).removeView(root)
        } catch (_: Throwable) {
        }
        fullScreenRoot = null
    }

    private fun optimizeFailed(message: String) {
        if (!isAlive()) return
        optimizing = false
        hideProgress()
        dropResizeIntermediate()
        findViewById<View>(R.id.layoutOptimizeBar).visibility = View.VISIBLE
        findViewById<View>(R.id.resultButtons).visibility = View.GONE
        findViewById<Button>(R.id.btnOptimize).isEnabled = true
        findViewById<View>(R.id.btnBack).isEnabled = true
        setStatus(message)
    }

    private fun displayNameFor(kind: Kind, ext: String): String {
        val base = pickedName.substringBeforeLast('.', pickedName).ifBlank { "file" }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        return "${base}_whatsapp.$ext"
    }

    private fun setStatus(text: String) {
        findViewById<TextView>(R.id.tvStatus).text = text
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun formatDuration(ms: Long): String {
        val totalSeconds = (ms / 1000).toInt()
        return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
    }

    private fun formatClock(ms: Long): String {
        val totalSeconds = (ms / 1000).toInt()
        return "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60)
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}
