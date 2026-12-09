package com.hakunaa.app.ui

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.hakunaa.app.R
import com.hakunaa.app.files.FilesActivity
import com.hakunaa.app.image.ImageCompressActivity
import com.hakunaa.app.image.ImageIconView
import com.hakunaa.app.image.ImageToPdfActivity
import com.hakunaa.app.pdf.PdfIconView
import com.hakunaa.app.pdf.PdfToolsActivity
import com.hakunaa.app.scanner.ScannerActivity
import com.hakunaa.app.video.VideoIconView
import com.hakunaa.app.video.VideoToolsActivity
import com.hakunaa.app.whatsapp.WhatsAppOptimizeActivity

/**
 * Main UI (Home / Favorites / Profile redesign) — shared building
 * blocks and the tool catalogue. UI ONLY: every destination below is
 * an activity that already exists; no tool behaviour lives here.
 */

/**
 * Intent extra carrying a [MainTool.id] when a Quick-pick / Favorites /
 * search tool is opened from the Main UI. The receiving activity routes
 * straight to that tool's existing entry (its file picker, then its
 * screen) instead of landing on the category menu. Category ids
 * (pdf_tools, video_tools, ...) are not routed — their menu IS the
 * destination. Navigation only; no tool behaviour reads this.
 */
const val EXTRA_OPEN_TOOL = "hakunaa_open_tool"

/**
 * Intent extra naming the Main tab to show ("home" / "favorites" /
 * "profile") when returning to MainActivity from the Files tab's
 * bottom navigation. Navigation only.
 */
const val EXTRA_MAIN_TAB = "hakunaa_main_tab"

object MainColors {
    val text = Color.parseColor("#111827") // hakunaa_text, app original
    val secondary = Color.parseColor("#5B6472")
    val grey = Color.parseColor("#5B6472") // hakunaa_text_secondary
    val border = Color.parseColor("#D9DEE6") // hakunaa_outline
    val searchBg = Color.parseColor("#EEF2F7")
    val activePill = Color.parseColor("#DCE9FD")
    val blue = Color.parseColor("#0B57D0")
    val sky = Color.parseColor("#03A9F4")
    val star = Color.parseColor("#F59E0B")
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
fun Context.dpF(v: Float): Float = v * resources.displayMetrics.density

/** Rounded-rect background drawable, built in code (no XML needed). */
fun roundedBg(fill: Int, radiusDp: Float, ctx: Context, stroke: Int? = null): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = ctx.dpF(radiusDp)
        setColor(fill)
        if (stroke != null) setStroke(ctx.dp(1), stroke)
    }

fun ovalBg(fill: Int, strokeColor: Int? = null, strokeDp: Int = 0, ctx: Context? = null): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
        // Optional ring (raised Scanner circle: white ring separates
        // it from the nav hairline / content it overlaps).
        if (strokeColor != null && strokeDp > 0 && ctx != null) {
            setStroke(ctx.dp(strokeDp), strokeColor)
        }
    }

/**
 * Premium Scanner nav button face: subtle diagonal sky gradient
 * (light top-left to deep bottom-right) with a clean white ring.
 * Flat single-colour blue read as poor on the phone screenshot;
 * the gradient + ring + elevation give it a finished, raised feel
 * without any decorative clutter.
 */
fun Context.scannerButtonBg(): GradientDrawable = GradientDrawable(
    GradientDrawable.Orientation.TL_BR,
    intArrayOf(
        Color.parseColor("#4FC3F7"),
        Color.parseColor("#03A9F4"),
        Color.parseColor("#0277BD")
    )
).apply {
    shape = GradientDrawable.OVAL
    setStroke(dp(3), Color.WHITE)
}

/**
 * App-original typography, matched exactly to the tool screens:
 * Theme.Hakunaa (Material3 Light) sets NO fontFamily, and tool
 * screens build TextViews in code with setTypeface(null, BOLD) /
 * default — i.e. system "sans-serif" (Roboto) regular/bold, default
 * letter spacing, default font padding. Main UI previously differed
 * three ways: Typeface.DEFAULT_BOLD, includeFontPadding=false
 * (also clipped descenders in fixed-height cards), and oversized
 * scale (28sp titles / 18sp card names vs tool 20-24 / 15-16).
 * Now identical family + padding + scale: title 24 bold, section
 * 18 bold, card name 16 bold, body 14, secondary 13, label 12-13.
 */
fun Context.textView(
    text: String, sizeSp: Float, color: Int = MainColors.text, bold: Boolean = false
): TextView = TextView(this).apply {
    this.text = text
    textSize = sizeSp
    setTextColor(color)
    typeface = Typeface.create(
        "sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL
    )
    letterSpacing = 0f
    includeFontPadding = true
}

fun Context.iconView(res: Int, tint: Int, sizeDp: Int): ImageView = ImageView(this).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(tint)
    scaleType = ImageView.ScaleType.FIT_CENTER
    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
}

/**
 * White card with ONE soft bubble clipped into the top-right corner
 * (mockup detail) and a thin border. [heightRatio] = height / width,
 * so category boxes are perfect squares (1.0) at any screen width and
 * favorite cards are a little taller (1.18), exactly like the mockups.
 */
open class BubbleCard(
    context: Context,
    private val bubbleColor: Int,
    private val heightRatio: Float = 1f,
    private val dashed: Boolean = false,
    // Bubble size as a fraction of card width + its opacity. Defaults
    // keep Favorites/Profile exactly as before; Home category boxes
    // pass a smaller, softer bubble (phone-test fix v0.1.287).
    private val bubbleFraction: Float = 0.34f,
    private val bubbleAlpha: Int = 255
) : FrameLayout(context) {

    private val radius = context.dpF(20f)
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = bubbleColor
        alpha = bubbleAlpha
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dpF(1f)
        color = MainColors.border
        if (dashed) {
            pathEffect = android.graphics.DashPathEffect(
                floatArrayOf(context.dpF(6f), context.dpF(5f)), 0f
            )
        }
    }
    private val clipPath = Path()

    init {
        setBackgroundColor(Color.TRANSPARENT)
        clipChildren = true
        isClickable = true
        isFocusable = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // heightRatio <= 0: wrap content height (Profile row cards).
        if (heightRatio <= 0f) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        // Height is derived from the measured width — perfect square
        // (or fixed ratio) on 360dp phones and wider alike.
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (w * heightRatio).toInt()
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        )
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val rect = RectF(0f, 0f, width.toFloat(), height.toFloat())
        clipPath.reset()
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        // Card face.
        val face = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        canvas.drawRect(rect, face)
        // One soft bubble, top-right, clipped by the card corners.
        if (!dashed) {
            val r = width * bubbleFraction
            canvas.drawCircle(width.toFloat(), 0f, r, bubblePaint)
        }
        canvas.restore()
        // Border on top so the bubble never crosses it.
        val inset = borderPaint.strokeWidth / 2f
        canvas.drawRoundRect(
            RectF(inset, inset, width - inset, height - inset),
            radius, radius, borderPaint
        )
        super.onDraw(canvas)
    }
}

/** Small grey chevron for a card's top-right corner (~11dp glyph). */
fun Context.chevron(): ImageView = iconView(
    R.drawable.ic_main_chevron, Color.parseColor("#9AA3B2"), 16
).apply {
    layoutParams = FrameLayout.LayoutParams(dp(16), dp(16), Gravity.TOP or Gravity.END).apply {
        topMargin = dp(10)
        marginEnd = dp(8)
    }
}

/** Which original icon a catalogue tool shows. */
enum class ToolIcon {
    PDF_SMART, PDF_MERGE, IMG_SMART, VID_QUICK, PDF_IMG,
    CAT_PDF, CAT_VIDEO, CAT_IMAGE, CAT_WHATSAPP, SCANNER, FILES
}

data class MainTool(
    val id: String,
    val name: String,
    val icon: ToolIcon,
    val tileBg: Int,
    val bubble: Int,
    val destination: Class<out Activity>
)

/**
 * Every tool the Main UI can point at. Only destinations that already
 * exist in the app — no fake tools. Quick tools open their tool's
 * home screen, exactly like the old home cards did.
 */
object ToolCatalogue {
    val tools: List<MainTool> = listOf(
        MainTool("compress_pdf", "Compress PDF", ToolIcon.PDF_SMART,
            Color.parseColor("#E4F2E1"), Color.parseColor("#EAF6E7"), PdfToolsActivity::class.java),
        MainTool("merge_pdf", "Merge PDF", ToolIcon.PDF_MERGE,
            Color.parseColor("#FDE8E4"), Color.parseColor("#FDEEEC"), PdfToolsActivity::class.java),
        MainTool("compress_image", "Compress Image", ToolIcon.IMG_SMART,
            Color.parseColor("#FCE4F1"), Color.parseColor("#FDEBF4"), ImageCompressActivity::class.java),
        MainTool("compress_video", "Compress Video", ToolIcon.VID_QUICK,
            Color.parseColor("#FFF3D6"), Color.parseColor("#FFF7E0"), VideoToolsActivity::class.java),
        MainTool("image_to_pdf", "Image to PDF", ToolIcon.PDF_IMG,
            Color.parseColor("#FFF6DB"), Color.parseColor("#FFF8E1"), ImageToPdfActivity::class.java),
        MainTool("pdf_tools", "PDF Tools", ToolIcon.CAT_PDF,
            Color.parseColor("#E3EDFD"), Color.parseColor("#EDF3FE"), PdfToolsActivity::class.java),
        MainTool("video_tools", "Video Tools", ToolIcon.CAT_VIDEO,
            Color.parseColor("#FCE4F1"), Color.parseColor("#FDEBF4"), VideoToolsActivity::class.java),
        MainTool("image_tools", "Image Tools", ToolIcon.CAT_IMAGE,
            Color.parseColor("#DFF3F1"), Color.parseColor("#E8F6F4"), ImageCompressActivity::class.java),
        MainTool("whatsapp", "WhatsApp Optimize", ToolIcon.CAT_WHATSAPP,
            Color.parseColor("#E1F3E6"), Color.parseColor("#EAF6EE"), WhatsAppOptimizeActivity::class.java),
        MainTool("scanner", "Scanner", ToolIcon.SCANNER,
            Color.parseColor("#E0F3FD"), Color.parseColor("#EAF6FE"), ScannerActivity::class.java),
        MainTool("files", "Files", ToolIcon.FILES,
            Color.parseColor("#E8EEF7"), Color.parseColor("#EFF4FA"), FilesActivity::class.java)
    )

    fun byId(id: String): MainTool? = tools.firstOrNull { it.id == id }

    /** The 5 Quick-pick tools, in mockup order. */
    val quickPick: List<MainTool> = listOf(
        "compress_pdf", "merge_pdf", "compress_image", "compress_video", "image_to_pdf"
    ).mapNotNull { byId(it) }
}

/**
 * The tool's ORIGINAL icon view (PdfIconView / ImageIconView /
 * VideoIconView code-drawn icons, or the existing vector drawables
 * for categories / scanner / files), sized [sizeDp] square.
 */
fun Context.toolIconView(tool: MainTool, sizeDp: Int): View {
    val view: View = when (tool.icon) {
        ToolIcon.PDF_SMART -> PdfIconView(this).apply { kind = PdfIconView.Kind.SMART }
        ToolIcon.PDF_MERGE -> PdfIconView(this).apply { kind = PdfIconView.Kind.MERGE }
        ToolIcon.PDF_IMG -> PdfIconView(this).apply { kind = PdfIconView.Kind.IMG_PDF }
        ToolIcon.IMG_SMART -> ImageIconView(this).apply { kind = ImageIconView.Kind.SMART }
        ToolIcon.VID_QUICK -> VideoIconView(this).apply { kind = VideoIconView.Kind.QUICK }
        ToolIcon.CAT_PDF -> iconView(R.drawable.ic_pdf, MainColors.blue, sizeDp)
        ToolIcon.CAT_VIDEO -> iconView(R.drawable.ic_video, Color.parseColor("#E91E63"), sizeDp)
        ToolIcon.CAT_IMAGE -> iconView(R.drawable.ic_image, Color.parseColor("#009688"), sizeDp)
        ToolIcon.CAT_WHATSAPP -> iconView(R.drawable.ic_whatsapp, Color.parseColor("#128C7E"), sizeDp)
        ToolIcon.SCANNER -> iconView(R.drawable.ic_scanner, MainColors.sky, sizeDp)
        ToolIcon.FILES -> iconView(R.drawable.ic_folder, Color.parseColor("#5B6472"), sizeDp)
    }
    view.layoutParams = FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp), Gravity.CENTER)
    return view
}

/** Tint tile (rounded square) holding the tool's original icon. */
fun Context.toolTile(tool: MainTool, tileDp: Int, iconDp: Int, radiusDp: Float = 16f): FrameLayout =
    FrameLayout(this).apply {
        background = roundedBg(tool.tileBg, radiusDp, this@toolTile)
        layoutParams = LinearLayout.LayoutParams(dp(tileDp), dp(tileDp))
        addView(toolIconView(tool, iconDp))
    }


// ----------------------------------------------------------------------
// Shared bottom navigation (Main tabs + Files). ONE builder so the bar
// is pixel-identical on every tab screen — Files is a separate
// activity, and building its bar separately is how it ended up with
// NO bottom navigation at all (user phone test 2026-12-09).
// ----------------------------------------------------------------------

enum class MainNavTab { HOME, FAVORITES, FILES, PROFILE }

/** The built bar plus a way to move the active highlight. */
class MainBottomNav(
    val view: View,
    val setActive: (MainNavTab) -> Unit
)

/**
 * Bottom nav: Home / Favorites / Scanner (raised sky-blue circle,
 * centre) / Files / Profile. [active] starts highlighted; the owner
 * routes taps through the callbacks (Main switches pages in place,
 * Files returns to Main with EXTRA_MAIN_TAB). Scanner is an action,
 * never an active state — it opens the existing Scanner activity.
 */
fun Context.buildMainBottomNav(
    active: MainNavTab,
    onHome: () -> Unit,
    onFavorites: () -> Unit,
    onScanner: () -> Unit,
    onFiles: () -> Unit,
    onProfile: () -> Unit
): MainBottomNav {
    val items = mutableMapOf<MainNavTab, Pair<FrameLayout, TextView>>()

    fun navItem(
        tabKey: MainNavTab, icon: Int, label: String, onTap: () -> Unit
    ): LinearLayout {
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onTap() }
        }
        val pill = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(30))
        }
        pill.addView(iconView(icon, MainColors.grey, 24).apply {
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
        })
        cell.addView(pill)
        val labelView = textView(label, 12f, MainColors.grey).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        }
        cell.addView(labelView)
        items[tabKey] = pill to labelView
        return cell
    }

    fun scannerItem(): LinearLayout {
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onScanner() }
        }
        cell.addView(FrameLayout(this).apply {
            // Premium face: diagonal sky gradient + white ring +
            // soft elevation (flat blue read as poor on device).
            // Icon glyph unchanged pending the user's pick.
            background = scannerButtonBg()
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(60), dp(60)).apply {
                topMargin = -dp(20)
            }
            addView(iconView(R.drawable.ic_main_scanner, Color.WHITE, 32).apply {
                layoutParams = FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER)
            })
        })
        cell.addView(textView("Scanner", 12f, Color.parseColor("#0277BD"), bold = true).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        return cell
    }

    val nav = FrameLayout(this).apply {
        setBackgroundColor(Color.WHITE)
        clipChildren = false
        clipToPadding = false
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(68)
        )
    }
    // Hairline top border.
    nav.addView(View(this).apply {
        setBackgroundColor(Color.parseColor("#E8ECF2"))
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1), Gravity.TOP
        )
    })
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        clipChildren = false
        clipToPadding = false
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
    }
    row.addView(navItem(MainNavTab.HOME, R.drawable.ic_main_home, "Home", onHome))
    row.addView(navItem(MainNavTab.FAVORITES, R.drawable.ic_main_star_outline, "Favorites", onFavorites))
    row.addView(scannerItem())
    row.addView(navItem(MainNavTab.FILES, R.drawable.ic_folder, "Files", onFiles))
    row.addView(navItem(MainNavTab.PROFILE, R.drawable.ic_main_person, "Profile", onProfile))
    nav.addView(row)

    fun setActive(activeTab: MainNavTab) {
        for ((t, views) in items) {
            val isActive = t == activeTab
            views.first.background =
                if (isActive) roundedBg(MainColors.activePill, 15f, this) else null
            val icon = views.first.getChildAt(0) as? ImageView
            if (t == MainNavTab.FAVORITES) {
                icon?.setImageResource(
                    if (isActive) R.drawable.ic_main_star
                    else R.drawable.ic_main_star_outline
                )
            }
            icon?.imageTintList = ColorStateList.valueOf(
                if (isActive) MainColors.text else MainColors.grey
            )
            views.second.setTextColor(if (isActive) MainColors.text else MainColors.grey)
            views.second.typeface =
                Typeface.create("sans-serif", if (isActive) Typeface.BOLD else Typeface.NORMAL)
        }
    }
    setActive(active)
    return MainBottomNav(nav, ::setActive)
}
