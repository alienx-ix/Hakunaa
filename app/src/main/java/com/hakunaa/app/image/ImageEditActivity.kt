package com.hakunaa.app.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.hakunaa.app.R
import com.hakunaa.app.core.CacheManager
import com.hakunaa.app.core.FileUtils
import com.hakunaa.app.core.MediaStoreSaver
import java.io.File
import com.hakunaa.app.core.StatusBar

/**
 * Color Correction — full professional Adjust panel (v0.1.117).
 *
 * A row of tools (Auto, Exposure, Brightness, Contrast, Highlights,
 * Shade, Saturation, Vibrance, Color temp, Tone, Sharpness, Fading,
 * Vignette, Enhance, Dehaze) and one slider that controls the
 * selected tool. Every slider really changes the image via
 * ImageCompressor.adjustFull; the preview updates live as the
 * slider moves; Save writes the edited image. Rotate is kept.
 */
class ImageEditActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_IMAGE_URI = "image_uri"
    }

    private class ToolState(
        val name: String,
        val min: Int,
        val max: Int,
        val def: Int,
        var value: Int = def
    )

    private val tools = listOf(
        ToolState("Exposure", -100, 100, 0),
        ToolState("Brightness", -100, 100, 0),
        ToolState("Contrast", 50, 200, 100),
        ToolState("Highlights", -100, 100, 0),
        ToolState("Shade", -100, 100, 0),
        ToolState("Saturation", 0, 200, 100),
        ToolState("Vibrance", -100, 100, 0),
        ToolState("Color temp", -100, 100, 0),
        ToolState("Tone", -100, 100, 0),
        ToolState("Sharpness", 0, 100, 0),
        ToolState("Fading", 0, 100, 0),
        ToolState("Vignette", 0, 100, 0),
        ToolState("Enhance", 0, 100, 0),
        ToolState("Dehaze", 0, 100, 0)
    )

    private var bitmap: Bitmap? = null
    private var inputFile: File? = null
    /** The file adjustments start from (the original, or the Auto result). */
    private var baseFile: File? = null
    private var selectedTool = 1 // Brightness by default (index into tools).
    private var rotation = 0f
    /** True while a Save is running (2026-12-06, audit I-H8:
     *  a double-tap used to start two save threads). */
    private var saving = false
    /** True while an Auto enhance is running (2026-12-06, LOW:
     *  a second tap used to delete oldBase while the first run
     *  still referenced it, so the next Save failed). */
    private var autoRunning = false
    /** Saved state waiting to be applied once the bitmap loads
     *  (2026-12-06, audit I-M4 — the load is async). */
    private var pendingRestore: Bundle? = null
    /** Bitmaps retired by applyAuto while a preview thread may
     *  still hold them (2026-12-06, LOW): they are recycled only
     *  once no preview thread is in flight — recycling one
     *  mid-flight used to drop the preview silently (or crash
     *  the draw). Guarded by [previewLock]. */
    private val previewLock = Any()
    private var previewInFlight = 0
    private val pendingRecycle = mutableListOf<Bitmap>()
    // v0.1.200 instant preview: debounce + latest-only guard + the
    // currently displayed preview bitmap (recycled on replace).
    private val previewHandler = Handler(Looper.getMainLooper())
    private var previewGen = 0
    private var pendingPreview: Runnable? = null
    private var displayedPreview: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_image_edit)
        pendingRestore = savedInstanceState

        StatusBar.setup(this, true)
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
            .setNavigationOnClickListener { finish() }

        val uriString = intent.getStringExtra(EXTRA_IMAGE_URI)
        if (uriString == null) {
            Toast.makeText(this, "No image", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        Thread {
            try {
                // 2026-12-06 (audit I-H7): copyUriToCache now
                // returns null when the source cannot be read —
                // never adopt a stale "input_image" from a previous
                // pick. (I-H10) TIFF cannot be decoded here at all
                // and HEIC needs the FFmpeg decode below.
                var file = FileUtils.copyUriToCache(this, Uri.parse(uriString), "input_image")
                if (file == null || !file.exists() || file.length() == 0L) {
                    runOnUiThread {
                        Toast.makeText(this, "Could not read this image", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                    return@Thread
                }
                if (ImageCompressor.formatOf(file) == ImageCompressor.Format.TIFF) {
                    runOnUiThread {
                        Toast.makeText(this, "This format can't be opened here", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                    return@Thread
                }
                if (ImageCompressor.formatOf(file) == ImageCompressor.Format.HEIC) {
                    val png = File(cacheDir, "hakunaa_heic_${System.currentTimeMillis()}.png")
                    if (ImageCompressor.decodeHeicToPng(file, png)) {
                        try { file.delete() } catch (_: Throwable) { }
                        file = png
                    } else {
                        runOnUiThread {
                            Toast.makeText(this, "This format can't be opened here", Toast.LENGTH_SHORT).show()
                            finish()
                        }
                        return@Thread
                    }
                }
                // v0.1.260 (audit H10): the preview is display-only
                // (edits are applied to the FILE, not this bitmap) —
                // decode capped at 2048px, not full-res. EXIF-aware
                // too, so a portrait photo shows upright.
                val bmp = FileUtils.decodeBitmapWithExif(file.absolutePath, 2048)
                // Best effort: keep the source URI readable if the
                // activity is recreated (e.g. process death).
                try {
                    contentResolver.takePersistableUriPermission(
                        Uri.parse(uriString),
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Throwable) { }
                runOnUiThread {
                    if (bmp == null) {
                        Toast.makeText(this, "Couldn't open the image", Toast.LENGTH_SHORT).show()
                        finish()
                        return@runOnUiThread
                    }
                    inputFile = file
                    baseFile = file
                    // v0.1.270 (C5): register the adopted input
                    // in-use so cleanExpired cannot delete it
                    // mid-session; dropped again in onDestroy.
                    try { CacheManager.markInUse(file) } catch (_: Throwable) { }
                    bitmap = bmp
                    findViewById<ImageView>(R.id.ivPreview).setImageBitmap(bmp)
                    // 2026-12-06 (audit I-M4): restore the slider
                    // values, selected tool and rotation lost on
                    // process death.
                    restoreEditState()
                }
            } catch (_: Throwable) {
                runOnUiThread {
                    Toast.makeText(this, "Couldn't open the image", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        }.start()

        buildToolRow()
        selectTool(selectedTool)
        findViewById<SeekBar>(R.id.sbValue).setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val tool = tools[selectedTool]
                    tool.value = progress + tool.min
                    findViewById<TextView>(R.id.tvToolValue).text = tool.value.toString()
                    updatePreview()
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            }
        )
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnRotate)
            .setOnClickListener {
                rotation = (rotation + 90f) % 360f
                updatePreview()
            }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSave)
            .setOnClickListener { save() }
    }

    /** The tool chips row — Auto first, then every Adjust tool. */
    private fun buildToolRow() {
        val row = findViewById<LinearLayout>(R.id.toolRow)
        row.removeAllViews()
        val density = resources.displayMetrics.density
        // Auto: one-tap auto enhance.
        val auto = TextView(this).apply {
            text = "Auto"
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding((16 * density).toInt(), (10 * density).toInt(), (16 * density).toInt(), (10 * density).toInt())
            setTextColor(getColor(R.color.hakunaa_text))
            setBackgroundResource(R.drawable.bg_search)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = (8 * density).toInt()
            layoutParams = lp
        }
        auto.setOnClickListener { applyAuto() }
        row.addView(auto)
        for ((i, tool) in tools.withIndex()) {
            val chip = TextView(this).apply {
                text = tool.name
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((16 * density).toInt(), (10 * density).toInt(), (16 * density).toInt(), (10 * density).toInt())
                val selected = i == selectedTool
                setTextColor(
                    if (selected) getColor(android.R.color.white)
                    else getColor(R.color.hakunaa_text)
                )
                setBackgroundResource(
                    if (selected) R.drawable.bg_teal_button else R.drawable.bg_search
                )
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = (8 * density).toInt()
                layoutParams = lp
            }
            chip.setOnClickListener { selectTool(i) }
            row.addView(chip)
        }
    }

    private fun selectTool(index: Int) {
        selectedTool = index
        buildToolRow()
        val tool = tools[index]
        findViewById<TextView>(R.id.tvToolName).text = tool.name
        findViewById<TextView>(R.id.tvToolValue).text = tool.value.toString()
        // Offset range (0..max-min) so no SeekBar.setMin is needed (API 24 safe).
        val seek = findViewById<SeekBar>(R.id.sbValue)
        seek.max = tool.max - tool.min
        seek.progress = tool.value - tool.min
    }

    /** Current slider values as an AdjustParams. */
    private fun buildParams(): ImageCompressor.AdjustParams {
        val p = ImageCompressor.AdjustParams()
        for (t in tools) {
            when (t.name) {
                "Exposure" -> p.exposure = t.value.toFloat()
                "Brightness" -> p.brightness = t.value.toFloat()
                "Contrast" -> p.contrast = t.value / 100f
                "Highlights" -> p.highlights = t.value.toFloat()
                "Shade" -> p.shade = t.value.toFloat()
                "Saturation" -> p.saturation = t.value / 100f
                "Vibrance" -> p.vibrance = t.value.toFloat()
                "Color temp" -> p.temperature = t.value.toFloat()
                "Tone" -> p.tone = t.value.toFloat()
                "Sharpness" -> p.sharpness = t.value.toFloat()
                "Fading" -> p.fading = t.value.toFloat()
                "Vignette" -> p.vignette = t.value.toFloat()
                "Enhance" -> p.enhance = t.value.toFloat()
                "Dehaze" -> p.dehaze = t.value.toFloat()
            }
        }
        return p
    }

    /** Queue [bmp] for recycling once no preview thread is in
     *  flight (see pendingRecycle). Recycles immediately when
     *  nothing is in flight. Called on the main thread. */
    private fun retireBitmap(bmp: Bitmap?) {
        if (bmp == null) return
        synchronized(previewLock) {
            if (previewInFlight == 0) {
                try { bmp.recycle() } catch (_: Throwable) { }
            } else {
                pendingRecycle.add(bmp)
            }
        }
    }

    /** Recycle every retired bitmap, once no preview thread is
     *  in flight. Called when a preview thread finishes. */
    private fun recycleRetired() {
        val toRecycle: List<Bitmap>
        synchronized(previewLock) {
            if (previewInFlight != 0) return
            toRecycle = pendingRecycle.toList()
            pendingRecycle.clear()
        }
        for (b in toRecycle) {
            try { b.recycle() } catch (_: Throwable) { }
        }
    }

    /** 2026-12-06 (audit I-M4): restore the slider values, the
     *  selected tool and the rotation saved in
     *  onSaveInstanceState. A no-op on a fresh launch. */
    private fun restoreEditState() {
        val saved = pendingRestore ?: return
        pendingRestore = null
        val values = saved.getIntArray("tool_values")
        if (values != null) {
            for (i in tools.indices) {
                if (i < values.size) tools[i].value = values[i]
            }
        }
        selectedTool = saved.getInt("selected_tool", 1).coerceIn(0, tools.size - 1)
        rotation = saved.getFloat("rotation", 0f)
        selectTool(selectedTool)
        updatePreview()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 2026-12-06 (audit I-M4): all 14 slider values, the
        // selected tool and the rotation are small state — save
        // them so process death does not lose the user's edits.
        // The image itself is re-derived from the intent extra.
        outState.putIntArray("tool_values", tools.map { it.value }.toIntArray())
        outState.putInt("selected_tool", selectedTool)
        outState.putFloat("rotation", rotation)
    }

    /** Auto: run the one-tap auto enhance, then reset the sliders. */
    private fun applyAuto() {
        // 2026-12-06 (LOW): one Auto at a time — a second tap
        // used to delete oldBase while the first run still
        // referenced it, so the next Save failed. Also blocked
        // while a Save is running (Save reads baseFile).
        if (autoRunning || saving) return
        autoRunning = true
        val input = baseFile ?: run { autoRunning = false; return }
        val status = findViewById<TextView>(R.id.tvStatus)
        status.text = "Auto enhancing…"
        Thread {
            try {
                val out = File(cacheDir, "edit_auto_${System.currentTimeMillis()}.jpg")
                val ok = ImageCompressor.autoEnhance(input, out)
                runOnUiThread {
                    autoRunning = false
                    if (ok && out.exists()) {
                        // v0.1.260 (audit H10): preview only — decode
                        // capped at 2048px, not full-res.
                        val bmp = FileUtils.decodeBitmapWithExif(out.absolutePath, 2048)
                        if (bmp != null) {
                            // v0.1.260 (audit L-I4): recycle the
                            // previous source bitmap before replacing
                            // it, and drop the previous Auto temp file
                            // (never the original input copy). The
                            // pending preview is cancelled + its
                            // generation bumped first, so no in-flight
                            // preview thread can draw from the bitmap
                            // being recycled (its stale post is
                            // dropped by the gen check anyway).
                            // 2026-12-06 (LOW): the old bitmap is
                            // RETIRED, not recycled outright — a
                            // preview thread that already captured it
                            // may still be reading its pixels; it is
                            // recycled once that thread finishes.
                            pendingPreview?.let { previewHandler.removeCallbacks(it) }
                            previewGen++
                            val oldBitmap = bitmap
                            val oldBase = baseFile
                            baseFile = out
                            bitmap = bmp
                            retireBitmap(oldBitmap)
                            if (oldBase != null && oldBase != inputFile) {
                                try { oldBase.delete() } catch (_: Throwable) { }
                            }
                            displayedPreview?.recycle()
                            displayedPreview = null
                            for (t in tools) t.value = t.def
                            selectTool(selectedTool)
                            findViewById<ImageView>(R.id.ivPreview).setImageBitmap(bmp)
                            status.text = "Auto applied — adjust further if you like"
                        } else {
                            status.text = "Auto failed — try again"
                        }
                    } else {
                        status.text = "Auto failed — try again"
                    }
                }
            } catch (_: Throwable) {
                runOnUiThread { autoRunning = false; status.text = "Auto failed — try again" }
            }
        }.start()
    }

    /**
     * Instant preview (v0.1.200): the old version wrote the preview to
     * a JPEG file, ran the file-based adjustFull, then decoded it back
     * — on EVERY slider move, with no debounce, so threads piled up
     * and the preview lagged ~5s behind the slider. Now the adjust
     * runs IN-MEMORY on the 800px preview (ImageCompressor.adjustBitmap
     * — the exact same math as Save, no file I/O), slider moves are
     * debounced 40ms, and only the NEWEST slider position is ever
     * shown (stale results are dropped, never displayed).
     */
    private fun updatePreview() {
        pendingPreview?.let { previewHandler.removeCallbacks(it) }
        val gen = ++previewGen
        val runnable = Runnable {
            val bmp = bitmap ?: return@Runnable
            val params = buildParams()
            val rot = rotation
            // 2026-12-06 (LOW): counted on the MAIN thread, before
            // the worker starts — applyAuto's retire (also main
            // thread) sees the count and defers recycling the
            // bitmap this thread is about to read.
            synchronized(previewLock) { previewInFlight++ }
            Thread {
                try {
                    var preview = Bitmap.createScaledBitmap(
                        bmp, 800, (800f * bmp.height / bmp.width).toInt(), true
                    )
                    if (rot != 0f) {
                        val matrix = Matrix()
                        matrix.postRotate(rot)
                        val rotated = Bitmap.createBitmap(
                            preview, 0, 0, preview.width, preview.height, matrix, true
                        )
                        preview.recycle()
                        preview = rotated
                    }
                    val adjusted = ImageCompressor.adjustBitmap(preview, params)
                    preview.recycle()
                    runOnUiThread {
                        if (gen == previewGen) {
                            val old = displayedPreview
                            displayedPreview = adjusted
                            findViewById<ImageView>(R.id.ivPreview).setImageBitmap(adjusted)
                            old?.recycle()
                        } else {
                            adjusted.recycle()
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    synchronized(previewLock) { previewInFlight-- }
                    recycleRetired()
                }
            }.start()
        }
        pendingPreview = runnable
        previewHandler.postDelayed(runnable, 40)
    }

    private fun save() {
        // 2026-12-06 (audit I-H8): one Save at a time — a
        // double-tap used to start two save threads and publish
        // the same result twice. Also blocked while Auto is
        // running (Auto replaces baseFile mid-save otherwise).
        if (saving || autoRunning) return
        val input = baseFile ?: return
        saving = true
        val params = buildParams()
        val status = findViewById<TextView>(R.id.tvStatus)
        status.text = "Saving…"
        Thread {
            try {
                // Apply rotation first, then the adjustments.
                var working = input
                if (rotation != 0f) {
                    val rotated = File(cacheDir, "edit_rotated_${System.currentTimeMillis()}.jpg")
                    if (ImageCompressor.rotate(input, rotated, rotation)) working = rotated
                }
                val out = File(cacheDir, "hakunaa_edited_${System.currentTimeMillis()}.jpg")
                val ok = ImageCompressor.adjustFull(working, out, params)
                if (working != input) {
                    try { working.delete() } catch (_: Throwable) { }
                }
                runOnUiThread {
                    saving = false
                    if (ok) {
                        val saved = MediaStoreSaver.save(
                            this, out, MediaStoreSaver.Kind.IMAGE, out.name,
                            ImageCompressor.formatOf(out).mime
                        )
                        status.text = if (saved != null) "Done — edited image saved to Pictures/Hakunaa"
                        else "Done, but couldn't save to Pictures — please try again"
                    } else {
                        status.text = "Save failed — try again"
                    }
                }
            } catch (_: Throwable) {
                runOnUiThread { saving = false; status.text = "Save failed — try again" }
            }
        }.start()
    }

    override fun onDestroy() {
        pendingPreview?.let { previewHandler.removeCallbacks(it) }
        // v0.1.270 (C5): drop the in-use registration on a real
        // finish — but NOT on a configuration change, where the
        // new instance is created first and has already re-marked
        // the file (same pattern as WhatsAppOptimizeActivity).
        if (!isChangingConfigurations) {
            inputFile?.let { try { CacheManager.unmarkInUse(it) } catch (_: Throwable) { } }
        }
        displayedPreview?.recycle()
        bitmap?.recycle()
        synchronized(previewLock) {
            for (b in pendingRecycle) {
                try { b.recycle() } catch (_: Throwable) { }
            }
            pendingRecycle.clear()
        }
        super.onDestroy()
    }
}
