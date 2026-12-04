package com.hakunaa.app.scanner

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.hakunaa.app.R
import java.io.File
import com.hakunaa.app.core.StatusBar

/**
 * Crop screen — the CamScanner-style crop step after capture.
 *
 * - The photo with a teal frame and draggable corner handles.
 * - Auto-detection still runs when the screen opens (it
 *   snaps the frame to the page) — but the Auto Detect
 *   BUTTON is gone (v0.1.63): the user asked to remove it
 *   and put a Retake button in its place.
 * - Retake: discards this photo and goes back to the camera
 *   for a new capture.
 * - Left / Right: rotate the photo 90 degrees.
 * - Next: straightens the page (perspective correction) and
 *   opens the Enhance screen — except in Batch mode, where it
 *   returns the cropped page straight to the camera so the
 *   next capture can start at once.
 */
class CropActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PHOTO_PATH = "photo_path"
        const val EXTRA_CROPPED_PATH = "cropped_path"
        // Batch mode: after the crop, go straight back to the
        // camera for the next capture — do NOT open Enhance.
        // The filters are picked at the end, for the whole
        // batch at once (the professional batch workflow).
        const val EXTRA_SKIP_ENHANCE = "skip_enhance"
    }

    private var bitmap: Bitmap? = null
    private var photoFile: File? = null
    private var pagePaths: List<String> = emptyList()
    private var skipEnhance = false
    /** Total rotation applied to the decoded photo (M-S3/M-S8):
     *  rotate() only transforms the in-memory bitmap, so the
     *  file still holds the unrotated photo — this is re-applied
     *  after a recreation so the restored corners still fit. */
    private var rotationDegrees = 0f
    /** Auto-detect generation (L-S7): a newer detection (or the
     *  8 s timeout) invalidates an older thread's late result. */
    private var detectGeneration = 0
    private var detectRunning = false
    private val detectHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private val enhanceLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                // Enhance finished — pass the result back to the scanner.
                val data = Intent()
                data.putExtra(
                    EXTRA_CROPPED_PATH,
                    result.data?.getStringExtra(EnhanceActivity.EXTRA_ENHANCED_PATH)
                )
                // L-S5: the document name typed in Enhance must
                // travel back too — Scanner reads "doc_name"
                // from the Crop result, same key the Batch flow
                // already uses (Enhance puts it, Scanner reads it).
                result.data?.getStringExtra("doc_name")?.let {
                    data.putExtra("doc_name", it)
                }
                setResult(RESULT_OK, data)
                finish()
            }
            // If the user went back from Enhance, stay on the crop screen.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_crop)

        // Status bar (v0.1.97): keep it visible, no overlap.
        StatusBar.setup(this, false)
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        val path = intent.getStringExtra(EXTRA_PHOTO_PATH)
            ?: savedInstanceState?.getString("photo_path")
        if (path == null) {
            Toast.makeText(this, "Photo not found", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        // M-S8: restored after a recreation (rotation / kill) —
        // the corners are in the rotated bitmap's coordinates,
        // so the rotation is re-applied to the fresh decode
        // before the corners are put back.
        val restoredCorners = savedInstanceState?.getFloatArray("corners")
        val restoredRotation = savedInstanceState?.getFloat("rotation_degrees", 0f) ?: 0f
        photoFile = File(path)
        skipEnhance = intent.getBooleanExtra(EXTRA_SKIP_ENHANCE, false)
        // Pass-through: the batch so far (for "Apply to all
        // pages") — it goes on to Enhance.
        pagePaths = intent.getStringArrayListExtra(EnhanceActivity.EXTRA_PAGE_PATHS)
            ?: emptyList()
        Thread {
            try {
                // EXIF-aware decode (v0.1.66): the camera can
                // save landscape pixels with a 90° EXIF tag,
                // and plain decodeFile would show that as a
                // small wide band instead of the full portrait
                // image from the preview.
                val bmp = com.hakunaa.app.core.FileUtils.decodeBitmapWithExif(path)
                runOnUiThread {
                    if (bmp == null) {
                        Toast.makeText(this, "Couldn't open the photo", Toast.LENGTH_SHORT).show()
                        finish()
                        return@runOnUiThread
                    }
                    bitmap = bmp
                    val cropView = findViewById<CropView>(R.id.cropView)
                    if (restoredRotation != 0f) {
                        // M-S8: the file holds the unrotated photo —
                        // re-apply the user's rotation taps so the
                        // restored corners still line up.
                        try {
                            val matrix = Matrix()
                            matrix.postRotate(restoredRotation)
                            val rotated = Bitmap.createBitmap(
                                bmp, 0, 0, bmp.width, bmp.height, matrix, true
                            )
                            bmp.recycle()
                            bitmap = rotated
                            rotationDegrees = restoredRotation
                            cropView.setBitmap(rotated)
                        } catch (_: Throwable) {
                            rotationDegrees = 0f
                            cropView.setBitmap(bmp)
                            autoDetect()
                            return@runOnUiThread
                        }
                    } else {
                        cropView.setBitmap(bmp)
                    }
                    if (restoredCorners != null) {
                        cropView.setCorners(restoredCorners)
                    } else {
                        // Auto-detect the document edges right away.
                        autoDetect()
                    }
                }
            } catch (_: Throwable) {
                runOnUiThread {
                    Toast.makeText(this, "Couldn't open the photo", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        }.start()

        findViewById<LinearLayout>(R.id.btnRotateLeft).setOnClickListener { rotate(-90f) }
        findViewById<LinearLayout>(R.id.btnRotateRight).setOnClickListener { rotate(90f) }
        findViewById<LinearLayout>(R.id.btnRetake).setOnClickListener { retake() }
        findViewById<TextView>(R.id.btnNext).setOnClickListener { next() }
    }

    private fun autoDetect() {
        val bmp = bitmap ?: return
        val status = findViewById<TextView>(R.id.tvStatus)
        // L-S7: show progress while detection runs — it already
        // runs off the UI thread and already downsamples to
        // 800 px inside DocumentDetector, but a busy 12 MP
        // frame can still stall with no feedback and no way out.
        status.text = "Detecting document…"
        val generation = ++detectGeneration
        detectRunning = true
        // Timeout: after 8 s, fall back to the full-frame
        // corners and ignore the late result when it arrives.
        detectHandler.postDelayed({
            if (detectRunning && detectGeneration == generation) {
                detectRunning = false
                detectGeneration++
                status.text = "Couldn't detect the page — drag the corners yourself"
            }
        }, 8000)
        Thread {
            try {
                val corners = DocumentDetector.detectCorners(bmp)
                runOnUiThread {
                    if (detectGeneration != generation) return@runOnUiThread
                    detectRunning = false
                    if (corners != null) {
                        findViewById<CropView>(R.id.cropView).setCorners(corners)
                        status.text = "Document detected — drag the corners to adjust"
                    } else {
                        status.text = "Couldn't detect the page — drag the corners yourself"
                    }
                }
            } catch (_: Throwable) {
                runOnUiThread {
                    if (detectGeneration != generation) return@runOnUiThread
                    detectRunning = false
                    status.text = "Couldn't detect the page — drag the corners yourself"
                }
            }
        }.start()
    }

    /** Retake (v0.1.63): discard this photo and go back to
     *  the camera for a new capture. Finishing with no
     *  result means the scanner does not add the photo to
     *  the pages — the user is back at the camera and can
     *  capture again. */
    private fun retake() {
        setResult(RESULT_CANCELED)
        finish()
    }

    /** M-S3: rotate guarded — the old full-res bitmap is
     *  recycled once the rotated one is safely assigned
     *  (CropView recycles the bitmap it was showing), and a
     *  failed rotation (OOM on a 12 MP page) shows a toast
     *  instead of crashing. */
    private fun rotate(degrees: Float) {
        val bmp = bitmap ?: return
        try {
            val matrix = Matrix()
            matrix.postRotate(degrees)
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
            rotationDegrees = ((rotationDegrees + degrees) % 360f + 360f) % 360f
            bitmap = rotated
            findViewById<CropView>(R.id.cropView).setBitmap(rotated, recyclePrevious = true)
            autoDetect()
        } catch (_: OutOfMemoryError) {
            Toast.makeText(this, "Not enough memory to rotate", Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(this, "Rotate failed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun next() {
        val bmp = bitmap ?: return
        val corners = findViewById<CropView>(R.id.cropView).getCorners()
        val status = findViewById<TextView>(R.id.tvStatus)
        status.text = "Straightening…"
        Thread {
            try {
                val straightened = DocumentDetector.warpToRectangle(bmp, corners) ?: bmp
                val out = File(cacheDir, "scan_cropped_${System.currentTimeMillis()}.jpg")
                out.outputStream().use { stream ->
                    // Near-lossless intermediate (95) — the final PDF
                    // tiers re-encode from this, so it must not be
                    // the quality bottleneck.
                    straightened.compress(Bitmap.CompressFormat.JPEG, 95, stream)
                }
                if (straightened != bmp) straightened.recycle()
                runOnUiThread {
                    if (skipEnhance) {
                        // Batch: the crop is done — back to the
                        // camera for the next capture. No filter
                        // screen here; the filters are picked at
                        // the end, for the whole batch.
                        val data = Intent()
                        data.putExtra(EXTRA_CROPPED_PATH, out.absolutePath)
                        setResult(RESULT_OK, data)
                        finish()
                        return@runOnUiThread
                    }
                    val intent = Intent(this, EnhanceActivity::class.java)
                    intent.putExtra(EnhanceActivity.EXTRA_IMAGE_PATH, out.absolutePath)
                    intent.putStringArrayListExtra(
                        EnhanceActivity.EXTRA_PAGE_PATHS,
                        ArrayList(pagePaths)
                    )
                    enhanceLauncher.launch(intent)
                }
            } catch (_: Throwable) {
                runOnUiThread { status.text = "Couldn't straighten — try again" }
            }
        }.start()
    }

    /** M-S8: a rotation (or a background kill) used to reset
     *  the corners and the rotation taps to auto-detect. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        photoFile?.absolutePath?.let { outState.putString("photo_path", it) }
        outState.putFloat("rotation_degrees", rotationDegrees)
        findViewById<CropView>(R.id.cropView)?.let {
            outState.putFloatArray("corners", it.getCorners())
        }
    }

    override fun onDestroy() {
        detectHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
        bitmap?.recycle()
    }
}
