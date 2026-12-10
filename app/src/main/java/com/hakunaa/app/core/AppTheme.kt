package com.hakunaa.app.core

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableContainer
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.CompoundButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Dark Mode (2026-12-10, user: "Elements Design nu edhulayu Changes
 * ila... Just Color than change pana pora" — NO element/design/layout
 * change, COLOUR only).
 *
 * How it works, in three colour-only layers:
 *  1. AppCompat night mode + res/values-night: the Material theme,
 *     dialogs, menus and every @color reference switch to the dark
 *     palette. Scanner activities pin the fixed-light theme in the
 *     manifest, so the Scanner (always dark, user rule) is untouched.
 *  2. A colour-remap walker over each non-Scanner activity/dialog
 *     window: the app's ~330 hardcoded light colours are mapped to
 *     the Old UI Dark palette the user approved — black page,
 *     category-tinted dark cards (hue preserved: PDF blue, Image
 *     teal, Video pink, WhatsApp green), coloured borders kept,
 *     white primary text, readable grey secondary text. Identity
 *     icon colours and saturated action colours are kept as-is.
 *     The mapping is idempotent, so re-walking after dynamic content
 *     is added (tool overlays, dropdowns, progress dialogs) is safe.
 *  3. BubbleCard (custom-drawn Main UI card) reads [isDark] for its
 *     face/border/bubble/wave colours only.
 *
 * Light mode: the walker never runs and night mode is off, so every
 * screen is byte-for-byte the current light UI.
 */
object AppTheme {

    private const val PREFS = "hakunaa_main"
    private const val KEY_THEME = "theme_choice"
    private const val KEY_THEME_MIGRATED = "theme_default_light_migrated"

    // Old UI Dark palette SAMPLED pixel-exact from the user's
    // reference images (38169 PDF / 38170 Image / 38171 Video,
    // dark side, 2026-12-10): page #0E1116, header #131A22,
    // PDF card #13233A (featured) / #161D27 (plain), Image card
    // #112A26, Video card #2B1722; borders PDF #2584D6,
    // Image #11B7A0, Video #E66992; text ~#F5F8FA,
    // secondary ~#9AA8B5.
    val BG: Int = Color.parseColor("#0E1116")
    val SURFACE: Int = Color.parseColor("#131A22")
    val SURFACE_NEUTRAL: Int = Color.parseColor("#161D27")
    val BORDER: Int = Color.parseColor("#232E3B")
    val TEXT: Int = Color.parseColor("#F5F8FA")
    val SECONDARY: Int = Color.parseColor("#9AA8B5")

    // Sampled category card faces + borders (exact reference).
    val CARD_PDF: Int = Color.parseColor("#13233A")
    val CARD_IMAGE: Int = Color.parseColor("#112A26")
    val CARD_VIDEO: Int = Color.parseColor("#2B1722")
    val CARD_WHATSAPP: Int = Color.parseColor("#12291C")
    val BORDER_PDF: Int = Color.parseColor("#2584D6")
    val BORDER_IMAGE: Int = Color.parseColor("#11B7A0")
    val BORDER_VIDEO: Int = Color.parseColor("#E66992")
    val BORDER_WHATSAPP: Int = Color.parseColor("#25D366")

    // Default theme is LIGHT (user rule): new users and existing
    // users who never chose Dark stay Light; Dark only when the
    // user picks it in Profile.
    fun choice(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_THEME, "Light") ?: "Light"

    /** One-time migration: a stored "System" from before the
     *  Light-default rule becomes "Light" (existing users stay
     *  Light unless they chose Dark). After migration, an explicit
     *  System choice in Profile works normally. */
    private fun migrateDefaultToLight(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_THEME_MIGRATED, false)) return
        val editor = prefs.edit().putBoolean(KEY_THEME_MIGRATED, true)
        if (prefs.getString(KEY_THEME, null) == "System") {
            editor.putString(KEY_THEME, "Light")
        }
        editor.apply()
    }

    fun isDark(context: Context): Boolean = when (choice(context)) {
        "Dark" -> true
        "Light" -> false
        else -> (context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    /** Apply the saved choice to AppCompat (recreates activities). */
    fun applyNightMode(context: Context) {
        AppCompatDelegate.setDefaultNightMode(
            when (choice(context)) {
                "Dark" -> AppCompatDelegate.MODE_NIGHT_YES
                "Light" -> AppCompatDelegate.MODE_NIGHT_NO
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    fun setChoice(context: Context, value: String) {
        // Re-selecting the current theme must not recreate/flash.
        if (choice(context) == value) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_THEME, value).apply()
        applyNightMode(context)
    }

    /**
     * Install once from the Application: every non-Scanner activity
     * window is colour-remapped on resume and whenever its layout
     * changes (dynamic tool screens/overlays added later included).
     */
    fun install(app: Application) {
        migrateDefaultToLight(app)
        applyNightMode(app)
        app.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) {
                    if (activity.javaClass.name.startsWith(SCANNER_PACKAGE)) return
                    if (!isDark(activity)) return
                    // Status/nav icons light on the dark page. The
                    // screens call StatusBar.setup(light=true); this
                    // runs after, on every resume, colour only.
                    try {
                        val controller = WindowInsetsControllerCompat(
                            activity.window, activity.window.decorView
                        )
                        controller.isAppearanceLightStatusBars = false
                        controller.isAppearanceLightNavigationBars = false
                    } catch (_: Throwable) {
                    }
                    hookWindow(activity.window)
                }

                override fun onActivityCreated(activity: Activity, b: Bundle?) {
                    // Pre-draw (content exists, first frame not yet
                    // drawn): dark window background + light system
                    // bar icons + colour remap, so a theme switch /
                    // cold start in Dark never flashes light colours
                    // or dark icons. Colour only; Scanner skipped.
                    if (activity.javaClass.name.startsWith(SCANNER_PACKAGE)) return
                    if (!isDark(activity)) return
                    try {
                        activity.window.setBackgroundDrawable(ColorDrawable(BG))
                        activity.window.statusBarColor = Color.TRANSPARENT
                        activity.window.navigationBarColor = Color.TRANSPARENT
                        val controller = WindowInsetsControllerCompat(
                            activity.window, activity.window.decorView
                        )
                        controller.isAppearanceLightStatusBars = false
                        controller.isAppearanceLightNavigationBars = false
                    } catch (_: Throwable) {
                    }
                    hookWindow(activity.window)
                }
                override fun onActivityStarted(a: Activity) = Unit
                override fun onActivityPaused(a: Activity) = Unit
                override fun onActivityStopped(a: Activity) = Unit
                override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
                override fun onActivityDestroyed(a: Activity) = Unit
            }
        )
    }

    private const val SCANNER_PACKAGE = "com.hakunaa.app.scanner"

    /** Dialog factory: same Dialog, colour-remapped when shown. */
    fun dialog(context: Context): Dialog = Dialog(context).also { hookDialog(it) }

    /** AlertDialog.Builder factory (AppCompat): remapped on show. */
    fun alertBuilder(context: Context): AlertDialog.Builder =
        object : AlertDialog.Builder(context) {
            override fun show(): AlertDialog = super.show().also { hookDialog(it) }
            override fun create(): AlertDialog = super.create().also { hookDialog(it) }
        }

    /** Platform AlertDialog.Builder factory (Files): remapped on show. */
    fun platformAlertBuilder(context: Context): android.app.AlertDialog.Builder =
        object : android.app.AlertDialog.Builder(context) {
            override fun show(): android.app.AlertDialog =
                super.show().also { hookDialog(it) }

            override fun create(): android.app.AlertDialog =
                super.create().also { hookDialog(it) }
        }

    private fun hookDialog(dialog: Dialog) {
        dialog.setOnShowListener {
            val window = dialog.window ?: return@setOnShowListener
            if (isDark(dialog.context)) hookWindow(window)
        }
    }

    private val hookedWindows = java.util.Collections.newSetFromMap(
        java.util.WeakHashMap<Window, Boolean>()
    )

    private fun hookWindow(window: Window) {
        val decor = window.decorView
        // Synchronous first walk: colours are correct before the
        // first frame is drawn (no light flash on switch/start);
        // the posted walk catches views added during layout.
        walk(decor, isPageRoot = true)
        decor.post { walk(decor, isPageRoot = true) }
        if (!hookedWindows.add(window)) return
        var pending = false
        decor.viewTreeObserver.addOnGlobalLayoutListener {
            if (pending) return@addOnGlobalLayoutListener
            pending = true
            decor.postDelayed({
                pending = false
                walk(decor, isPageRoot = true)
            }, 60)
        }
    }

    // ------------------------------------------------------------------
    // Colour mapping (idempotent: mapping a mapped colour is a no-op)
    // ------------------------------------------------------------------

    private fun hsl(color: Int): FloatArray {
        val out = FloatArray(3)
        ColorUtils.colorToHSL(color, out)
        return out
    }

    private fun withHsl(color: Int, sat: Float, light: Float): Int {
        val h = hsl(color)[0]
        return ColorUtils.HSLToColor(floatArrayOf(h, sat, light)) or
            (Color.alpha(color) shl 24)
    }

    /** Page background: exact sampled #0E1116. */
    fun mapPage(color: Int): Int {
        if (Color.alpha(color) < 10) return color
        val (_, _, light) = hsl(color)
        if (light < 0.5f) return color
        return BG
    }

    /** Sampled category card for a hue, or null if not a category hue. */
    private fun categoryCard(hue: Float): Int? = when {
        hue in 195f..245f -> CARD_PDF
        hue in 150f..195f -> CARD_IMAGE
        hue in 95f..150f -> CARD_WHATSAPP
        hue >= 300f -> CARD_VIDEO
        else -> null
    }

    /** Sampled category border for a hue, or null. */
    private fun categoryBorder(hue: Float): Int? = when {
        hue in 195f..245f -> BORDER_PDF
        hue in 150f..195f -> BORDER_IMAGE
        hue in 95f..150f -> BORDER_WHATSAPP
        hue >= 300f -> BORDER_VIDEO
        else -> null
    }

    /** Card/chip/button background: exact sampled category tint
     *  for category hues; other tints keep hue at the sampled
     *  card lightness (~0.12-0.15). */
    fun mapBackground(color: Int): Int {
        if (Color.alpha(color) < 10) return color
        val (hue, sat, light) = hsl(color)
        return when {
            light > 0.96f && sat < 0.25f -> SURFACE
            light > 0.85f ->
                if (sat < 0.10f) SURFACE_NEUTRAL
                else categoryCard(hue)
                    ?: withHsl(color, sat.coerceIn(0.30f, 0.55f), 0.13f)
            light > 0.70f ->
                if (sat < 0.10f) Color.parseColor("#1D2632")
                else categoryCard(hue)
                    ?: withHsl(color, sat.coerceIn(0.30f, 0.55f), 0.17f)
            light > 0.55f && sat < 0.15f -> Color.parseColor("#232E3B")
            else -> color // saturated identity / already dark: keep
        }
    }

    /** Border/stroke: exact sampled category border for category
     *  hues; neutral outline -> sampled-family dark outline. */
    fun mapBorder(color: Int): Int {
        if (Color.alpha(color) < 10) return color
        val (hue, sat, light) = hsl(color)
        return when {
            // Saturated category border already at sampled strength
            // (e.g. light-theme PDF blue / Image teal / Video pink
            // outlines): snap to the exact sampled border colour.
            sat > 0.40f && light in 0.30f..0.85f ->
                categoryBorder(hue) ?: color
            light > 0.80f ->
                if (sat < 0.12f) BORDER
                else categoryBorder(hue)
                    ?: withHsl(color, sat.coerceIn(0.45f, 0.75f), 0.45f)
            light in 0.55f..0.80f && sat < 0.15f -> Color.parseColor("#2E3A48")
            light < 0.35f && sat > 0.40f ->
                categoryBorder(hue) ?: withHsl(color, sat, 0.44f)
            else -> color
        }
    }

    /** Text: dark -> white, secondary grey -> readable grey,
     *  coloured text lightened to stay readable on dark. */
    fun mapText(color: Int): Int {
        if (Color.alpha(color) < 10) return color
        val (_, sat, light) = hsl(color)
        return when {
            light > 0.90f -> color // white text on coloured buttons
            light < 0.30f ->
                // #111827 primary text has HSL sat ~0.47 (dark navy)
                // and must become white, not light blue.
                if (sat < 0.55f) TEXT
                else withHsl(color, sat.coerceIn(0.45f, 0.70f), 0.74f)
            light <= 0.62f ->
                if (sat < 0.30f) SECONDARY
                else withHsl(color, sat.coerceIn(0.42f, 0.68f), 0.72f)
            else -> color
        }
    }

    /** Icon tint: grey/dark glyphs become light, colour kept. */
    fun mapTint(color: Int): Int {
        if (Color.alpha(color) < 10) return color
        val (_, sat, light) = hsl(color)
        return when {
            light > 0.90f -> color
            light < 0.30f ->
                if (sat < 0.55f) Color.parseColor("#E8EDF4")
                else withHsl(color, sat.coerceIn(0.55f, 0.85f), 0.66f)
            light <= 0.62f && sat < 0.30f -> Color.parseColor("#9AA6B8")
            light <= 0.50f && sat >= 0.30f ->
                withHsl(color, sat.coerceIn(0.50f, 0.85f), 0.62f)
            else -> color
        }
    }

    /** Progress track / unchecked control colours. */
    private fun mapTrack(color: Int): Int {
        if (Color.alpha(color) < 10) return color
        val (_, sat, light) = hsl(color)
        return when {
            light > 0.70f -> Color.parseColor("#2E3642")
            light < 0.35f && sat > 0.40f -> withHsl(color, sat, 0.55f)
            light <= 0.62f && sat < 0.30f -> Color.parseColor("#8A94A6")
            else -> color
        }
    }

    /** Ripple/pressed state (Material dark): soft white overlay
     *  on dark surfaces, desaturated tint on coloured surfaces,
     *  alpha-capped so re-walking never compounds. */
    private fun mapRipple(color: Int): Int {
        val alpha = Color.alpha(color)
        if (alpha < 10) return color
        val (_, sat, light) = hsl(color)
        val base = when {
            light > 0.70f || sat < 0.15f -> TEXT
            else -> withHsl(color, sat.coerceIn(0.35f, 0.60f), 0.72f)
        }
        return ColorUtils.setAlphaComponent(base, minOf(alpha, 48))
    }

    /** Map a ColorStateList state-by-state (Material state
     *  colours): checked/selected/pressed/focused keep their
     *  accent, disabled fades to ~55% (idempotent alpha guard),
     *  default maps normally. Single-colour lists stay single. */
    private fun mapStateList(
        list: ColorStateList,
        mapper: (Int) -> Int
    ): ColorStateList {
        if (!list.isStateful) {
            return ColorStateList.valueOf(mapper(list.defaultColor))
        }
        val states = arrayOf(
            intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(android.R.attr.state_selected),
            intArrayOf(android.R.attr.state_pressed),
            intArrayOf(android.R.attr.state_focused),
            intArrayOf()
        )
        val colors = IntArray(states.size) { i ->
            val mapped = mapper(list.getColorForState(states[i], list.defaultColor))
            if (i == 0 && Color.alpha(mapped) > 170) {
                ColorUtils.setAlphaComponent(mapped, 150)
            } else mapped
        }
        return ColorStateList(states, colors)
    }

    // ------------------------------------------------------------------
    // View-tree walker
    // ------------------------------------------------------------------

    /** Custom-drawn views whose colours are identity/paper/preview —
     *  never remapped (tool icons, signature paper, crop/preview). */
    private val skipClasses = setOf(
        "PdfIconView", "ImageIconView", "VideoIconView",
        "SignaturePadView", "ProCropView", "ZoomableImageView",
        "DpAdjustView", "VideoTrimView", "VideoCropView",
        "ExoVideoView", "RotateGlyphView", "PlayPauseButton",
        "BubbleCard" // face/border handled in BubbleCard itself
    )

    private fun walk(view: View, isPageRoot: Boolean = false) {
        val simpleName = view.javaClass.simpleName
        if (simpleName in skipClasses) {
            // Still remap a plain background behind an icon view, and
            // still walk children (BubbleCard text) — only the
            // custom-drawn face itself is left alone.
            if (simpleName != "BubbleCard") {
                view.background?.let { mapDrawable(it, isPageRoot) }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i))
            }
            return
        }
        view.background?.let { mapDrawable(it, isPageRoot) }
        when (view) {
            is TextView -> {
                view.setTextColor(mapStateList(view.textColors) { mapText(it) })
                view.setHintTextColor(mapText(view.currentHintTextColor))
                view.linkTextColors?.let {
                    view.setLinkTextColor(mapText(it.defaultColor))
                }
            }
            is ImageView -> {
                view.imageTintList?.let { tint ->
                    view.imageTintList = mapStateList(tint) { mapTint(it) }
                }
            }
            is SeekBar -> {
                view.progressTintList?.let {
                    view.progressTintList = mapStateList(it) { c -> mapTrack(c) }
                }
                view.progressBackgroundTintList?.let {
                    view.progressBackgroundTintList = mapStateList(it) { c -> mapTrack(c) }
                }
                view.thumbTintList?.let {
                    view.thumbTintList = mapStateList(it) { c -> mapTint(c) }
                }
            }
            is ProgressBar -> {
                view.progressTintList?.let {
                    view.progressTintList = mapStateList(it) { c -> mapTrack(c) }
                }
                view.progressBackgroundTintList?.let {
                    view.progressBackgroundTintList = mapStateList(it) { c -> mapTrack(c) }
                }
                view.indeterminateTintList?.let {
                    view.indeterminateTintList = mapStateList(it) { c -> mapTrack(c) }
                }
            }
            is CompoundButton -> {
                view.buttonTintList?.let {
                    view.buttonTintList = mapStateList(it) { c -> mapTrack(c) }
                }
            }
        }
        if (view is ViewGroup) {
            // The activity/dialog content root is the PAGE: its light
            // background becomes near-black, while cards inside it
            // become tinted dark surfaces.
            val childIsPage = view.id == android.R.id.content
            for (i in 0 until view.childCount) {
                walk(view.getChildAt(i), isPageRoot = childIsPage)
            }
        }
    }

    private fun mapDrawable(drawable: Drawable, isPageRoot: Boolean) {
        when (drawable) {
            is ColorDrawable -> drawable.color =
                if (isPageRoot) mapPage(drawable.color)
                else mapBackground(drawable.color)
            is GradientDrawable -> mapGradient(drawable, isPageRoot)
            is RippleDrawable -> {
                try {
                    drawable.setColor(
                        mapStateList(drawable.effectColor) { mapRipple(it) }
                    )
                } catch (_: Throwable) {
                }
                for (i in 0 until drawable.numberOfLayers) {
                    drawable.getDrawable(i)?.let { mapDrawable(it, isPageRoot) }
                }
            }
            is LayerDrawable -> {
                for (i in 0 until drawable.numberOfLayers) {
                    drawable.getDrawable(i)?.let { mapDrawable(it, isPageRoot) }
                }
            }
            is InsetDrawable -> drawable.drawable?.let { mapDrawable(it, isPageRoot) }
            is DrawableContainer -> {
                try {
                    val stateField = DrawableContainer::class.java
                        .getDeclaredField("mDrawableContainerState")
                    stateField.isAccessible = true
                    val state = stateField.get(drawable)
                    val children = state.javaClass
                        .getMethod("getChildren").invoke(state) as Array<*>
                    for (child in children) {
                        (child as? Drawable)?.let { mapDrawable(it, isPageRoot) }
                    }
                } catch (_: Throwable) {
                    // Unknown container internals: leave as-is.
                }
            }
            else -> Unit // vectors/bitmaps: identity colours, keep
        }
    }

    private fun mapGradient(drawable: GradientDrawable, isPageRoot: Boolean) {
        try {
            drawable.mutate()
            val stateField = GradientDrawable::class.java
                .getDeclaredField("mGradientState")
            stateField.isAccessible = true
            val state = stateField.get(drawable) ?: return
            val stateClass = state.javaClass

            // Gradient colour stops (e.g. Scanner button: saturated,
            // kept; light gradients become dark tints).
            try {
                val colorsField = stateClass.getDeclaredField("mColors")
                colorsField.isAccessible = true
                val colors = colorsField.get(state) as? IntArray
                if (colors != null && colors.isNotEmpty()) {
                    drawable.colors = IntArray(colors.size) { i ->
                        if (isPageRoot) mapPage(colors[i])
                        else mapBackground(colors[i])
                    }
                    return
                }
            } catch (_: Throwable) {
            }

            // Solid fill.
            val solidField = stateClass.getDeclaredField("mSolidColors")
            solidField.isAccessible = true
            val solid = solidField.get(state) as? ColorStateList
            if (solid != null) {
                val fill = solid.defaultColor
                drawable.setColor(
                    if (isPageRoot) mapPage(fill) else mapBackground(fill)
                )
            }

            // Stroke (width preserved exactly, colour only).
            try {
                val strokeField = stateClass.getDeclaredField("mStrokeColors")
                strokeField.isAccessible = true
                val stroke = strokeField.get(state) as? ColorStateList
                val widthField = stateClass.getDeclaredField("mStrokeWidth")
                widthField.isAccessible = true
                val width = widthField.getInt(state)
                if (stroke != null && width > 0) {
                    drawable.setStroke(width, mapBorder(stroke.defaultColor))
                }
            } catch (_: Throwable) {
            }
        } catch (_: Throwable) {
            // Reflection unavailable on this Android version: the
            // drawable keeps its light colour rather than crashing.
        }
    }
}
