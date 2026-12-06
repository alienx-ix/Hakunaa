package com.hakunaa.app.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.hakunaa.app.R
import com.hakunaa.app.core.CacheManager
import com.hakunaa.app.core.FileUtils
import com.hakunaa.app.core.MediaStoreSaver
import com.hakunaa.app.core.StatusBar
import java.io.File
import java.io.FileOutputStream

/**
 * Crop — professional rectangular crop (Google Photos style).
 *
 * Uses [ProCropView]: a rectangle-only frame (never a tilted quad),
 * corner handles to resize, drag-inside to pan, a rotation slider
 * (-45..+45°) and aspect-ratio chips. Launched 3 ways:
 *  - plain Crop tool: no aspect extras -> Freestyle
 *  - Fit to social media: EXTRA_ASPECT_W/H set -> that aspect, pre-selected
 *  - DP Edit: EXTRA_CIRCLE true -> circle frame, square, aspect row hidden
 *
 * Save: the rotated bitmap is written to a cache file (only when the
 * rotation is non-zero; otherwise the original input file is used),
 * then cropped with ImageCompressor.crop / dpCircleRect using the
 * crop rect in rotated-bitmap pixels, and saved via MediaStoreSaver.
 */
class ImageCropActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_IMAGE_URI = "image_uri"
        /** Locked aspect ratio for the frame (0 = free crop). */
        const val EXTRA_ASPECT_W = "aspect_w"
        const val EXTRA_ASPECT_H = "aspect_h"
        /** Circle frame (DP Circle) — the frame is a circle. */
        const val EXTRA_CIRCLE = "circle"
        /** DP Crop outer area: "BLUR" (default), "COLOR" or
         *  "TRANSPARENT" (see ImageCompressor.DpBackground). */
        const val EXTRA_DP_BG = "dp_bg"
        /** DP Crop outer-area colour (ARGB int) when COLOR is picked. */
        const val EXTRA_DP_COLOR = "dp_color"
    }

    private var bitmap: Bitmap? = null
    private var inputFile: File? = null
    private var circleMode = false
    private var saving = false
    /** DP Crop outer area (from the DP screen; Blur by default). */
    private var dpBackground = ImageCompressor.DpBackground.BLUR
    private var dpBgColor = 0xFFFFFFFF.toInt()

    private lateinit var cropView: ProCropView
    private lateinit var tvDimensions: TextView
    private lateinit var tvAngle: TextView
    private lateinit var sbRotation: SeekBar
    private lateinit var tvStatus: TextView

    /** Currently selected aspect chip: null = Freestyle, "original", or "w:h". */
    private var selectedAspect: String? = null
    private val aspectChips = mutableListOf<TextView>()
    private val aspectChipKeys = mutableListOf<String?>()
    /** Saved state waiting to be applied once the bitmap loads
     *  (2026-12-06, audit I-M4 — the load is async). */
    private var pendingRestore: Bundle? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingRestore = savedInstanceState
        setContentView(R.layout.activity_image_crop)

        // Status bar (v0.1.97): keep it visible, no overlap.
        StatusBar.setup(this, false)
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        cropView = findViewById(R.id.cropView)
        tvDimensions = findViewById(R.id.tvDimensions)
        tvAngle = findViewById(R.id.tvAngle)
        sbRotation = findViewById(R.id.sbRotation)
        tvStatus = findViewById(R.id.tvStatus)

        cropView.onFrameChanged = { w, h -> tvDimensions.text = "$w × $h" }

        sbRotation.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val degrees = (progress - 45).toFloat()
                tvAngle.text = "${degrees.toInt()}°"
                // Angle stands out (teal) whenever a rotation is applied.
                tvAngle.setTextColor(
                    if (degrees == 0f) Color.parseColor("#FFFFFF")
                    else Color.parseColor("#00BFA5")
                )
                cropView.setCropRotation(degrees)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        findViewById<TextView>(R.id.btnRotateReset).setOnClickListener { resetRotation() }
        findViewById<TextView>(R.id.btnRestore).setOnClickListener { restore() }
        findViewById<ImageButton>(R.id.btnSave).setOnClickListener { save() }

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
                // and HEIC needs the FFmpeg decode below — say so
                // instead of running the crop on a blank image.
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
                // 2026-12-06 (audit I-H2): EXIF-aware decode —
                // the raw decode showed a portrait photo sideways
                // in the crop frame and saved it sideways. The
                // rect the view reports is in these corrected
                // pixels, and crop() decodes the same way, so no
                // rect mapping is needed any more (the circle
                // path's mapRectForExif is dropped in save()).
                val bmp = FileUtils.decodeBitmapWithExif(file.absolutePath)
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
                    // v0.1.270 (C5): register the adopted input
                    // in-use so cleanExpired cannot delete it
                    // mid-session; dropped again in onDestroy.
                    try { CacheManager.markInUse(file) } catch (_: Throwable) { }
                    bitmap = bmp
                    val aspectW = intent.getIntExtra(EXTRA_ASPECT_W, 0)
                    val aspectH = intent.getIntExtra(EXTRA_ASPECT_H, 0)
                    circleMode = intent.getBooleanExtra(EXTRA_CIRCLE, false)
                    dpBackground = try {
                        ImageCompressor.DpBackground.valueOf(
                            intent.getStringExtra(EXTRA_DP_BG) ?: "BLUR"
                        )
                    } catch (_: Throwable) {
                        ImageCompressor.DpBackground.BLUR
                    }
                    dpBgColor = intent.getIntExtra(EXTRA_DP_COLOR, 0xFFFFFFFF.toInt())
                    cropView.setBitmap(bmp)
                    if (circleMode) {
                        cropView.setCircleMode(true)
                        findViewById<TextView>(R.id.tvCropTitle).text = "DP Crop — Circle"
                        tvStatus.text = "Drag the circle to frame your DP"
                        findViewById<View>(R.id.aspectScroll).visibility = View.GONE
                    } else if (aspectW > 0 && aspectH > 0) {
                        cropView.setAspectRatio(aspectW, aspectH)
                        findViewById<TextView>(R.id.tvCropTitle).text = "Fit to social media"
                        tvStatus.text = "Drag the frame to choose the portion to keep"
                        selectedAspect = "$aspectW:$aspectH"
                        buildAspectChips(extraKey = selectedAspect)
                    } else {
                        selectedAspect = null
                        buildAspectChips()
                    }
                    updateChipSelection()
                    // 2026-12-06 (audit I-M4): restore the frame /
                    // rotation / aspect tweaks lost on process death
                    // (saved in onSaveInstanceState below).
                    restoreCropState()
                }
            } catch (_: Throwable) {
                runOnUiThread {
                    Toast.makeText(this, "Couldn't open the image", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        }.start()
    }

    /** 2026-12-06 (audit I-M4): small-state restore — the frame
     *  fractions, rotation slider and aspect choice. Called once
     *  the bitmap is on screen; a no-op on a fresh launch. The
     *  aspect extras from the intent (circle / fit-to-social)
     *  already set the frame above; a saved frame wins over them
     *  because the user may have moved it. */
    private fun restoreCropState() {
        val saved = pendingRestore ?: return
        pendingRestore = null
        val aspect = saved.getString("aspect")
        if (aspect != null) {
            selectedAspect = aspect
            when (aspect) {
                "original" -> cropView.setAspectOriginal()
                else -> {
                    val parts = aspect.split(":")
                    val w = parts.getOrNull(0)?.toIntOrNull()
                    val h = parts.getOrNull(1)?.toIntOrNull()
                    if (w != null && h != null) cropView.setAspectRatio(w, h)
                }
            }
            updateChipSelection()
        }
        sbRotation.progress = saved.getInt("rotation_progress", 45)
        val frame = saved.getFloatArray("frame")
        if (frame != null) cropView.setFrameFractions(frame)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 2026-12-06 (audit I-M4): the frame, rotation and aspect
        // are small state — save them so process death does not
        // lose the user's crop tweaks. The input itself is
        // re-derived from the intent extra on recreate.
        outState.putFloatArray("frame", cropView.getFrameFractions())
        outState.putInt("rotation_progress", sbRotation.progress)
        selectedAspect?.let { outState.putString("aspect", it) }
    }

    // ------------------------------------------------------------------ aspects

    private fun buildAspectChips(extraKey: String? = null) {
        val row = findViewById<LinearLayout>(R.id.aspectRow)
        row.removeAllViews()
        aspectChips.clear()
        aspectChipKeys.clear()
        // label -> (w, h); null = Freestyle, "original" handled separately.
        // Fit-to-social can pass an aspect outside the standard row
        // (9:16, 4:5, 3:2) — include it as a chip so it can be pre-selected.
        val chips = mutableListOf<Pair<String, String?>>(
            "Freestyle" to null,
            "Original" to "original",
            "1:1" to "1:1",
            "4:3" to "4:3",
            "3:4" to "3:4",
            "16:9" to "16:9"
        )
        if (extraKey != null && chips.none { it.second == extraKey }) {
            chips.add(2, extraKey to extraKey)
        }
        for ((label, key) in chips) {
            val chip = TextView(this).apply {
                text = label
                textSize = 14f
                // Pill padding (dp) + an 8dp gap to the next chip.
                val d = resources.displayMetrics.density
                setPadding((18 * d).toInt(), (9 * d).toInt(), (18 * d).toInt(), (9 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * d).toInt() }
                setOnClickListener { selectAspect(key) }
            }
            styleChip(chip, selected = false)
            row.addView(chip)
            aspectChips.add(chip)
            aspectChipKeys.add(key)
        }
    }

    /**
     * Professional pill button for an aspect chip.
     * Selected: teal fill + white bold text. Unselected: dark surface
     * with a clear grey border + light text. Same size/shape either way,
     * so selecting never shifts the row.
     */
    private fun styleChip(chip: TextView, selected: Boolean) {
        val d = resources.displayMetrics.density
        chip.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * d
            if (selected) {
                setColor(Color.parseColor("#00BFA5"))
            } else {
                setColor(Color.parseColor("#1E1E1E"))
                setStroke((1 * d).toInt(), Color.parseColor("#4D4D4D"))
            }
        }
        chip.setTextColor(
            if (selected) Color.parseColor("#FFFFFF")
            else Color.parseColor("#E0E0E0")
        )
        chip.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun selectAspect(key: String?) {
        selectedAspect = key
        when (key) {
            null -> cropView.setAspectRatio(null as Float?)
            "original" -> cropView.setAspectOriginal()
            else -> {
                val parts = key.split(":")
                cropView.setAspectRatio(parts[0].toInt(), parts[1].toInt())
            }
        }
        updateChipSelection()
    }

    private fun updateChipSelection() {
        for (i in aspectChips.indices) {
            styleChip(aspectChips[i], aspectChipKeys[i] == selectedAspect)
        }
    }

    // ------------------------------------------------------------------ rotation / restore

    private fun resetRotation() {
        sbRotation.progress = 45 // listener applies 0° to the view
    }

    private fun restore() {
        resetRotation()
        cropView.restore()
        tvStatus.text = if (circleMode) "Drag the circle to frame your DP"
        else "Drag the corners to frame the part to keep"
    }

    // ------------------------------------------------------------------ save

    /** C-4 (2026-12-06): the crop runs on a raw Thread with no
     *  cancellation — a preview dialog posted after the user
     *  left used to crash with WindowManager$BadTokenException.
     *  Same isAlive() pattern as WhatsAppOptimizeActivity. */
    private fun isAlive(): Boolean = !isDestroyed && !isFinishing

    private fun save() {
        if (saving) return
        val rect = cropView.getCropRectPx()
        if (rect.width() <= 0 || rect.height() <= 0 || inputFile == null) return
        saving = true
        tvStatus.text = "Cropping…"
        Thread {
            try {
                // Source for the crop: the rotated bitmap, written to a
                // cache file only when a rotation was applied; otherwise
                // the original input file (no extra re-encode).
                val rotation = cropView.getCropRotation()
                val sourceFile: File = if (rotation == 0f) {
                    inputFile!!
                } else {
                    // 2026-12-06 (audit I-H9): the full-res rotate
                    // happens HERE, on the worker thread — the
                    // slider only ever rotated the downsampled live
                    // view. 2026-12-06 (LOW): the temp is PNG, not
                    // JPEG 95 — a lossless intermediate, so the
                    // crop's JPEG 92 is the ONLY lossy pass (the
                    // old JPEG-95-then-JPEG-92 double encode is
                    // gone). No EXIF survives the PNG temp, and
                    // crop() decodes EXIF-aware, so the rect —
                    // already in the corrected pixels — applies
                    // directly.
                    val rotatedBmp = cropView.getFullResRotatedBitmap()
                    if (rotatedBmp == null) {
                        runOnUiThread { tvStatus.text = "Crop failed — try again"; saving = false }
                        return@Thread
                    }
                    val tmp = File(cacheDir, "hakunaa_rotated_${System.currentTimeMillis()}.png")
                    FileOutputStream(tmp).use { out ->
                        rotatedBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    if (rotatedBmp !== bitmap) {
                        try { rotatedBmp.recycle() } catch (_: Throwable) { }
                    }
                    tmp
                }
                val out = if (circleMode) {
                    // Transparent outer area saves as PNG; Blur /
                    // Color save as JPG (smaller).
                    val ext =
                        if (dpBackground == ImageCompressor.DpBackground.TRANSPARENT) "png" else "jpg"
                    File(cacheDir, "hakunaa_dp_${System.currentTimeMillis()}.$ext")
                } else {
                    File(cacheDir, "hakunaa_cropped_${System.currentTimeMillis()}.jpg")
                }
                val ok = if (circleMode) {
                    // 2026-12-06 (audit I-H2): the rect is already
                    // in EXIF-corrected pixels — the preview bitmap
                    // is EXIF-aware now, and dpCircleRect decodes
                    // EXIF-aware too — so no mapRectForExif is
                    // needed any more (it only existed because the
                    // preview used to be raw while the save was
                    // corrected). A user-rotated source is a fresh
                    // PNG temp with no EXIF, so its pixels match
                    // the rect as well.
                    val size = minOf(rect.width(), rect.height())
                    ImageCompressor.dpCircleRect(
                        sourceFile, out, rect.left, rect.top, size, dpBackground, dpBgColor
                    )
                } else {
                    ImageCompressor.crop(sourceFile, out, rect.left, rect.top, rect.right, rect.bottom)
                }
                runOnUiThread {
                    // C-4 (2026-12-06): worker thread finished after
                    // the user left — no preview dialog on a dead activity.
                    if (!isAlive()) return@runOnUiThread
                    saving = false
                    if (ok) {
                        // v0.1.260 (audit M-I3): preview BEFORE save,
                        // like every sibling tool (Resize/Convert/Fit
                        // show FullPreviewDialog first; DP Adjust shows
                        // a zoomable preview). The crop used to save
                        // straight to Pictures with no chance to see
                        // the exact result. Save happens ONLY on the
                        // Save tap inside the preview; dismissing it
                        // saves nothing (the cache file is left for
                        // CacheManager to clean up).
                        val srcSize = sourceFile.length()
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
                        val savingPct = if (srcSize > 0) ((1.0 - out.length().toDouble() / srcSize.toDouble()) * 100.0).toInt().coerceIn(0, 100) else 0
                        val result = ImageCompressor.LevelResult(
                            label = if (circleMode) "DP Circle" else "Cropped",
                            format = ImageCompressor.formatOf(out),
                            quality = 0,
                            file = out,
                            size = out.length(),
                            savingPercent = savingPct
                        )
                        FullPreviewDialog(
                            this, sourceFile, result, srcSize,
                            ImageCompressor.formatOf(sourceFile),
                            bounds.outWidth, bounds.outHeight
                        ) {
                            // Save ONLY here — the user tapped Save
                            // in the preview.
                            val saved = MediaStoreSaver.save(
                                this, out, MediaStoreSaver.Kind.IMAGE, out.name,
                                ImageCompressor.formatOf(out).mime
                            )
                            if (saved != null) {
                                // Professional Saved popup on EVERY save
                                // (v0.1.124) — Crop / Fit to social / DP.
                                tvStatus.text = ""
                                SavedDialog.show(
                                    this, out, saved,
                                    ImageCompressor.formatOf(out), inputFile
                                )
                            } else {
                                tvStatus.text = "Done, but couldn't save to Pictures — please try again"
                            }
                        }.show()
                    } else {
                        tvStatus.text = "Crop failed — try again"
                    }
                }
            } catch (_: Throwable) {
                runOnUiThread { saving = false; tvStatus.text = "Crop failed — try again" }
            }
        }.start()
    }

    override fun onDestroy() {
        // v0.1.270 (C5): drop the in-use registration on a real
        // finish — but NOT on a configuration change, where the
        // new instance is created first and has already re-marked
        // the file (same pattern as WhatsAppOptimizeActivity).
        if (!isChangingConfigurations) {
            inputFile?.let { try { CacheManager.unmarkInUse(it) } catch (_: Throwable) { } }
        }
        super.onDestroy()
        cropView.release()
        bitmap?.recycle()
        bitmap = null
    }
}
