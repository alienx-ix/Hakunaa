package com.hakunaa.app.image

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.card.MaterialCardView
import com.hakunaa.app.R
import com.hakunaa.app.core.AppTheme
import com.hakunaa.app.core.FileUtils
import com.hakunaa.app.core.StatusBar
import com.hakunaa.app.ui.EXTRA_OPEN_TOOL

/**
 * Image tools hub (v0.1.111) — box-by-box menu, importance order,
 * professional look like the approved mockup. All 10 tools fit
 * one screen (v0.1.121: no search bar, no status card).
 *
 * Pick a photo, then tap a tool.
 *
 * - Compress: reduce file size — pick a resolution, see every
 *   level's real size, tap one to save (Smart results).
 * - Quick squish: one tap, just make the image smaller (best
 *   compression — tries every level, keeps the smallest).
 * - Crop: remove unwanted parts of the photo.
 * - Resize: change photo resolution.
 * - Social Media Crop: 1:1, 9:16, 4:5 (Instagram / TikTok / FB).
 * - Convert: change format to PNG, JPG, WebP.
 * - Color Correction: adjust colours, light and more.
 * - DP Edit: Circle or Square profile photo.
 * - Image to PDF: one A4 page per photo.
 * - Remove Metadata: strip location / camera / date (EXIF).
 *   (Target Size lives inside Compress — no separate card.)
 *
 * Everything is on-device. A compress output is never bigger than
 * the original.
 */
class ImageCompressActivity : AppCompatActivity() {

    private var inputUri: Uri? = null
    private var inputSize: Long = -1

    /** True while a tool screen is open — the pick is cleared on return. */
    private var launchedTool = false

    /** True while a tool launch is in flight (2026-12-06, LOW:
     *  a double-tap on a tool card used to launch the tool
     *  activity twice). Cleared in onResume, with launchedTool. */
    private var launchingTool = false

    private val pickImage =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            inputUri = uri
            if (uri != null) {
                inputSize = FileUtils.fileSize(contentResolver, uri)
                // The tool that was tapped waits for the pick — run it now.
                val action = pendingAction
                pendingAction = null
                action?.invoke()
            } else {
                pendingAction = null
            }
        }

    /** Forget the picked photo — a NEW photo is picked every time. */
    private fun clearPickedPhoto() {
        inputUri = null
        inputSize = -1
    }

    override fun onResume() {
        super.onResume()
        // Back from a tool: the photo goes away, next tap picks fresh.
        if (launchedTool) {
            launchedTool = false
            clearPickedPhoto()
        }
        launchingTool = false
    }

    /** The tool tapped while no image was picked yet — runs after the pick. */
    private var pendingAction: (() -> Unit)? = null

    /** Run [action] with an image: now if one is picked, else ask first. */
    private fun withImage(action: () -> Unit) {
        if (inputUri != null) {
            action()
        } else {
            pendingAction = action
            pickImage.launch("image/*")
        }
    }

    private data class ToolDef(
        val title: String,
        val subtitle: String,
        val iconKind: ImageIconView.Kind,
        val fullWidth: Boolean = false,
        val action: () -> Unit
    )

    private lateinit var toolDefs: List<ToolDef>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_image_compress)

        // Status bar (v0.1.97): keep it visible, no overlap.
        StatusBar.setup(this, true)
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
            .setNavigationOnClickListener { finish() }

        toolDefs = listOf(
            // Smart Compress FIRST (v0.1.125) — top-left, ahead
            // of Compress. Icons: code-drawn gradient (v0.1.169,
            // user-approved mockup v40) — ImageIconView.Kind.
            ToolDef("Smart Compress", "Try all levels, pick the best", ImageIconView.Kind.SMART) {
                withImage { openTool(ImageToolActivity.MODE_SMART) }
            },
            ToolDef("Compress", "Reduce file size", ImageIconView.Kind.COMPRESS) {
                withImage { openTool(ImageToolActivity.MODE_COMPRESS) }
            },
            ToolDef("Crop", "Remove unwanted parts", ImageIconView.Kind.CROP) {
                withImage { openCrop() }
            },
            ToolDef("Resize", "Change photo resolution", ImageIconView.Kind.RESIZE) {
                withImage { openTool(ImageToolActivity.MODE_RESIZE) }
            },
            ToolDef("Social Media Crop", "1:1, 9:16, 4:5", ImageIconView.Kind.SOCIAL) {
                withImage { openTool(ImageToolActivity.MODE_FIT_SOCIAL) }
            },
            ToolDef("Convert", "PNG, JPG, WebP", ImageIconView.Kind.CONVERT) {
                withImage { openTool(ImageToolActivity.MODE_CONVERT) }
            },
            ToolDef("Color Correction", "Adjust colors, light & more", ImageIconView.Kind.COLOR) {
                withImage { openEdit() }
            },
            ToolDef("DP Crop", "Circle & Square", ImageIconView.Kind.DP) {
                withImage { openTool(ImageToolActivity.MODE_DP) }
            },
            ToolDef("Image to PDF", "Photo to PDF", ImageIconView.Kind.PDF) {
                // v0.1.132 (Batch 16): multi-page screen — pick
                // MULTIPLE images, drag to reorder, then Create
                // PDF. The old single-image flow is gone.
                if (launchingTool) return@ToolDef
                launchingTool = true
                launchedTool = true
                startActivity(Intent(this, ImageToPdfActivity::class.java))
            },
            ToolDef("Remove Metadata", "Strip location & metadata", ImageIconView.Kind.META) {
                withImage { openTool(ImageToolActivity.MODE_METADATA) }
            }
        )

        buildToolGrid()

        // Direct open from Main UI Quick pick / Favorites / search
        // (navigation routing only): the SAME entry the Smart
        // Compress card runs — pick a photo, then its tool screen —
        // with no category menu in between. Skipped on rotation so
        // a recreated activity never reopens the picker. Back from
        // the tool lands on this menu, as before.
        if (savedInstanceState == null) {
            // Same entries the menu cards run, one per catalogue tool.
            when (intent.getStringExtra(EXTRA_OPEN_TOOL)) {
                "compress_image" -> withImage { openTool(ImageToolActivity.MODE_SMART) }
                "image_compress" -> withImage { openTool(ImageToolActivity.MODE_COMPRESS) }
                "image_crop" -> withImage { openCrop() }
                "image_resize" -> withImage { openTool(ImageToolActivity.MODE_RESIZE) }
                "image_social" -> withImage { openTool(ImageToolActivity.MODE_FIT_SOCIAL) }
                "image_convert" -> withImage { openTool(ImageToolActivity.MODE_CONVERT) }
                "image_color" -> withImage { openEdit() }
                "image_dp" -> withImage { openTool(ImageToolActivity.MODE_DP) }
                "image_metadata" -> withImage { openTool(ImageToolActivity.MODE_METADATA) }
                "image_to_pdf" -> {
                    if (!launchingTool) {
                        launchingTool = true
                        launchedTool = true
                        startActivity(Intent(this, ImageToPdfActivity::class.java))
                    }
                }
            }
        }
    }

    /** dp -> px, same helper as VideoToolsActivity. */
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** Build the box grid (2 per row; a full-width card gets its own row).
     *  v0.1.122: every row shares the screen height equally (weight),
     *  and each card fills its row — the grid FILLS the full screen,
     *  no empty space at the bottom.
     *  v0.1.170: EXACT Video Tools measurements — card margins dp(6)
     *  on all sides (the old setMargins(6, 4, 6, 4) was RAW PIXELS,
     *  not dp — that is why the Image cards were bigger with tiny
     *  gaps while the Video cards had proper 12dp gaps). */
    private fun buildToolGrid() {
        val container = findViewById<LinearLayout>(R.id.toolsContainer)
        container.removeAllViews()
        val tools = toolDefs
        var i = 0
        while (i < tools.size) {
            val tool = tools[i]
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
                )
            }
            val m = dp(6)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                .apply { setMargins(m, m, m, m) }
            row.addView(makeToolCard(tool), lp)
            if (!tool.fullWidth && i + 1 < tools.size && !tools[i + 1].fullWidth) {
                row.addView(makeToolCard(tools[i + 1]), lp)
                i += 2
            } else {
                i++
            }
            container.addView(row)
        }
    }

    private fun makeToolCard(tool: ToolDef): View {
        val card = layoutInflater.inflate(R.layout.item_image_tool, null) as MaterialCardView
        // Dark: the layout card fill is a light teal (#EFF8F4) —
        // set it at creation through AppTheme (Light = exact
        // #EFF8F4, Dark = sampled Image card) so the night-aware
        // white title is never on a light card. Stroke likewise.
        card.setCardBackgroundColor(AppTheme.bg(0xFFEFF8F4.toInt()))
        card.strokeColor = AppTheme.border(0xFF00BFA5.toInt())
        val icon = card.findViewById<ImageIconView>(R.id.ivIcon)
        icon.kind = tool.iconKind
        card.findViewById<TextView>(R.id.tvTitle).text = tool.title
        card.findViewById<TextView>(R.id.tvSubtitle).text = tool.subtitle
        card.setOnClickListener { tool.action() }
        return card
    }

    private fun requireImage(): Boolean {
        if (inputUri == null) {
            Toast.makeText(this, getString(R.string.pick_first_image), Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    private fun openTool(mode: String) {
        if (!requireImage()) return
        if (launchingTool) return
        launchingTool = true
        launchedTool = true
        val intent = Intent(this, ImageToolActivity::class.java)
        intent.putExtra(ImageToolActivity.EXTRA_MODE, mode)
        intent.putExtra(ImageToolActivity.EXTRA_IMAGE_URI, inputUri.toString())
        startActivity(intent)
    }

    private fun openEdit() {
        if (!requireImage()) return
        if (launchingTool) return
        launchingTool = true
        launchedTool = true
        val intent = Intent(this, ImageEditActivity::class.java)
        intent.putExtra(ImageEditActivity.EXTRA_IMAGE_URI, inputUri.toString())
        startActivity(intent)
    }

    private fun openCrop() {
        if (!requireImage()) return
        if (launchingTool) return
        launchingTool = true
        launchedTool = true
        val intent = Intent(this, ImageCropActivity::class.java)
        intent.putExtra(ImageCropActivity.EXTRA_IMAGE_URI, inputUri.toString())
        startActivity(intent)
    }

}
