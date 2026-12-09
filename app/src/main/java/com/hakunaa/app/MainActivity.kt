package com.hakunaa.app

import android.app.ActivityOptions
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import com.hakunaa.app.core.CacheManager
import com.hakunaa.app.core.StatusBar
import com.hakunaa.app.files.FilesActivity
import com.hakunaa.app.scanner.ScannerActivity
import com.hakunaa.app.ui.BubbleCard
import com.hakunaa.app.ui.EXTRA_OPEN_TOOL
import com.hakunaa.app.ui.MainColors
import com.hakunaa.app.ui.MainTool
import com.hakunaa.app.ui.ToolCatalogue
import com.hakunaa.app.ui.chevron
import com.hakunaa.app.ui.dp
import com.hakunaa.app.ui.iconView
import com.hakunaa.app.ui.ovalBg
import com.hakunaa.app.ui.roundedBg
import com.hakunaa.app.ui.scannerButtonBg
import com.hakunaa.app.ui.textView
import com.hakunaa.app.ui.toolTile

/**
 * Main UI redesign (Home / Favorites / Profile in one activity,
 * switched by the bottom nav; Scanner and Files open their existing
 * activities). UI ONLY — every tool opens the same existing activity
 * the old home cards opened. Built in code to match the approved
 * mockups exactly (square category boxes, one soft bubble per card,
 * raised sky-blue Scanner button).
 */
class MainActivity : AppCompatActivity() {

    private enum class Tab { HOME, FAVORITES, PROFILE }

    private var tab = Tab.HOME
    private lateinit var homePage: View
    private lateinit var favoritesPage: View
    private lateinit var profilePage: View
    private lateinit var favoritesGrid: LinearLayout
    private lateinit var favoritesEmpty: View
    private lateinit var favoritesCount: TextView
    private lateinit var favoritesSearch: EditText
    private lateinit var homeSearch: EditText
    private lateinit var homeSearchClear: View
    private lateinit var homeSections: LinearLayout
    private lateinit var homeResults: LinearLayout
    private lateinit var favoritesSuggestions: LinearLayout
    private lateinit var favoritesHint: TextView
    private var homeSearchActive = false
    private val navItems = mutableMapOf<Tab, Pair<FrameLayout, TextView>>()
    private var versionName: String = ""
    private var themeValue: TextView? = null
    private var cacheValue: TextView? = null
    private var notifValue: TextView? = null

    private val prefs get() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Status bar (v0.1.97): keep it visible, no overlap. The root
        // also takes the REAL navigation-bar inset as bottom padding,
        // so the bottom nav sits above a tall 3-button bar too.
        StatusBar.setup(this, true)

        // Installed version, shown small on Home and in Profile, so a
        // test result can always be tied to the exact build that ran.
        versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (_: Throwable) {
            ""
        }

        val root = findViewById<FrameLayout>(R.id.mainRoot)
        // The raised Scanner circle overlaps the top edge of the
        // bottom nav (negative top margin). EVERY ancestor must let
        // it draw outside the nav's bounds — clipChildren defaults to
        // true, which is exactly what clipped the circle's top flat
        // on the v0.1.287 phone screenshot (nav/row/cell already had
        // it off; shell, content and root did not).
        root.clipChildren = false
        root.clipToPadding = false
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(shell)

        val content = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        shell.addView(content)
        homePage = buildHome()
        favoritesPage = buildFavorites()
        profilePage = buildProfile()
        content.addView(homePage)
        content.addView(favoritesPage)
        content.addView(profilePage)
        shell.addView(buildBottomNav())
        showTab(Tab.HOME)

        // Cache cycle (v0.1.249, off-thread since 2026-12-06): delete
        // expired cache files on app start.
        Thread {
            try {
                CacheManager.cleanExpired(this)
            } catch (_: Throwable) {
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        // Notification state can change in system Settings while away.
        notifValue?.text = if (notificationsOn()) "On" else "Off"
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            // Back first leaves Home search (clears query, restores
            // Quick pick + Categories, drops the keyboard).
            tab == Tab.HOME && homeSearchActive -> clearHomeSearch()
            tab != Tab.HOME -> showTab(Tab.HOME)
            else -> super.onBackPressed()
        }
    }

    // ------------------------------------------------------------------
    // Navigation helpers
    // ------------------------------------------------------------------

    private fun openTool(tool: MainTool) {
        // Quick-pick / Favorites / search tools open DIRECTLY: the
        // tool id rides along and the receiving activity routes to
        // that tool's existing entry instead of its category menu.
        // Category boxes carry their category id, which no receiver
        // routes, so they land on their menu exactly as before.
        // Image to PDF's destination IS its tool screen already.
        startActivity(Intent(this, tool.destination).apply {
            putExtra(EXTRA_OPEN_TOOL, tool.id)
        })
    }

    private fun showTab(newTab: Tab) {
        tab = newTab
        homePage.visibility = if (newTab == Tab.HOME) View.VISIBLE else View.GONE
        favoritesPage.visibility = if (newTab == Tab.FAVORITES) View.VISIBLE else View.GONE
        profilePage.visibility = if (newTab == Tab.PROFILE) View.VISIBLE else View.GONE
        for ((t, views) in navItems) {
            val active = t == newTab
            views.first.background =
                if (active) roundedBg(MainColors.activePill, 15f, this) else null
            if (t == Tab.FAVORITES) {
                (views.first.getChildAt(0) as? android.widget.ImageView)
                    ?.setImageResource(
                        if (active) R.drawable.ic_main_star
                        else R.drawable.ic_main_star_outline
                    )
            }
            (views.first.getChildAt(0) as? android.widget.ImageView)?.imageTintList =
                android.content.res.ColorStateList.valueOf(
                    if (active) MainColors.text else MainColors.grey
                )
            views.second.setTextColor(if (active) MainColors.text else MainColors.grey)
            views.second.typeface =
                Typeface.create("sans-serif", if (active) Typeface.BOLD else Typeface.NORMAL)
        }
        if (newTab == Tab.FAVORITES) refreshFavorites()
    }

    private fun pageScroll(content: LinearLayout): ScrollView = ScrollView(this).apply {
        setBackgroundColor(Color.WHITE)
        isFillViewport = true
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        addView(content)
    }

    private fun pageColumn(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(14), dp(20), dp(20))
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun sectionTitle(text: String): TextView =
        textView(text, 18f, MainColors.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20); bottomMargin = dp(12) }
        }

    // ------------------------------------------------------------------
    // Home
    // ------------------------------------------------------------------

    /**
     * Home, laid out to FILL the screen on tall phones (v0.1.287
     * phone test: ~25% dead space under Categories). The column is
     * measured at least as tall as the ScrollView viewport
     * (isFillViewport), and weighted spacers between the sections
     * absorb whatever height is left over, so the rhythm stretches
     * evenly instead of pooling at the bottom. On a short screen
     * the spacers sit at their minimum heights and the page simply
     * scrolls, exactly as before. Element sizes also step up a
     * little on wide/tall screens (Quick tiles, search, title).
     */
    private fun buildHome(): View {
        val col = pageColumn()
        // Slightly wider side margins on wide phones keep the square
        // category boxes from growing out of proportion.
        val widthDp = resources.configuration.screenWidthDp
        val heightDp = resources.configuration.screenHeightDp
        val sidePad = if (widthDp >= 400) 24 else 20
        col.setPadding(dp(sidePad), dp(16), dp(sidePad), dp(16))
        val tall = heightDp >= 780

        // Title only (user correction: no version text on Home;
        // version stays in Profile). 24sp bold = tool-screen scale.
        col.addView(textView("Hakunaa", 24f, MainColors.text, bold = true))

        col.addView(buildHomeSearchBar())

        // Live search results live here (hidden until search is
        // focused / typed in); Quick pick + Categories sit in
        // homeSections below and hide while searching.
        homeResults = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        col.addView(homeResults)

        homeSections = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        col.addView(homeSections)

        homeSections.addView(homeSpacer(minDp = 24, weight = 1f))

        // Quick pick (no "See all" — removed per user; search
        // above covers finding every tool).
        val quickHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        quickHeader.addView(textView("Quick pick", 18f, MainColors.text, bold = true)
            .apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        homeSections.addView(quickHeader)

        // One row of 5 quick tools (original icons + labels). Tile
        // size follows the cell width so the row fills its width on
        // wide phones instead of floating small in the middle.
        val cellDp = (widthDp - sidePad * 2 - 8 * 4) / 5
        val tileDp = cellDp.coerceIn(56, 68)
        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        for ((index, tool) in ToolCatalogue.quickPick.withIndex()) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { if (index > 0) marginStart = dp(8) }
                isClickable = true
                isFocusable = true
                setOnClickListener { openTool(tool) }
            }
            cell.addView(toolTile(tool, tileDp = tileDp, iconDp = tileDp * 2 / 3, radiusDp = 16f))
            // Uniform forced two-line labels: every cell breaks at
            // the same point, so no label wraps awkwardly or sits
            // on a different baseline (Merge PDF was single-line).
            val quickLabel = when (tool.id) {
                "compress_pdf" -> "Compress\nPDF"
                "merge_pdf" -> "Merge\nPDF"
                "compress_image" -> "Compress\nImage"
                "compress_video" -> "Compress\nVideo"
                "image_to_pdf" -> "Image to\nPDF"
                else -> tool.name
            }
            cell.addView(textView(quickLabel, 13f, MainColors.text).apply {
                gravity = Gravity.CENTER
                maxLines = 2
                setLineSpacing(0f, 1.05f)
                minHeight = dp(36)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
            quickRow.addView(cell)
        }
        homeSections.addView(quickRow)

        homeSections.addView(homeSpacer(minDp = 28, weight = 1.15f))

        homeSections.addView(textView("Categories", 18f, MainColors.text, bold = true)
            .apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12) }
            })

        // 2x2 PERFECT-SQUARE category boxes (BubbleCard measures
        // height = width, so they stay square at any screen width).
        val categories = listOf(
            "pdf_tools" to "16 tools",
            "video_tools" to "10 tools",
            "image_tools" to "10 tools",
            "whatsapp" to "3 types"
        )
        for (row in 0..1) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (row > 0) topMargin = dp(14) }
            }
            for (c in 0..1) {
                val (id, count) = categories[row * 2 + c]
                val tool = ToolCatalogue.byId(id)!!
                val card = categoryCard(tool, count)
                card.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { if (c > 0) marginStart = dp(14) }
                rowLayout.addView(card)
            }
            homeSections.addView(rowLayout)
        }

        // Bottom breathing room that also stretches: Categories end
        // a comfortable margin above the nav (clear of the raised
        // Scanner circle) instead of a dead white pool.
        homeSections.addView(homeSpacer(minDp = 20, weight = 0.85f))
        return pageScroll(col)
    }

    /**
     * Flexible section gap for Home: [minDp] tall on a short screen
     * (page scrolls), growing with its [weight] share of any extra
     * viewport height on a tall screen (page fills, no dead zone).
     */
    private fun homeSpacer(minDp: Int, weight: Float): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(minDp), weight
        )
    }

    private fun categoryCard(tool: MainTool, count: String): BubbleCard {
        // Smaller, softer bubble than the other cards (phone test:
        // the old one was too big/prominent in the corner).
        val card = BubbleCard(
            this, tool.bubble, heightRatio = 1f,
            bubbleFraction = 0.23f, bubbleAlpha = 150
        )
        card.setOnClickListener { openTool(tool) }
        card.addView(chevron())
        // Icon, name and count as ONE grouped block, centred
        // vertically in the square — no hollow middle between an
        // icon pinned to the top and text pinned to the bottom.
        val group = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(14), dp(14), dp(14))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        group.addView(toolTile(tool, tileDp = 60, iconDp = 34, radiusDp = 16f))
        group.addView(textView(tool.name, 16f, MainColors.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
        })
        group.addView(textView(count, 13f, MainColors.secondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        })
        card.addView(group)
        return card
    }

    // ------------------------------------------------------------------
    // Home live search (functional redesign: type -> matching tools
    // appear under the search bar -> tap opens the tool directly.
    // Replaces the old dialog-only search.)
    // ------------------------------------------------------------------

    private fun buildHomeSearchBar(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(MainColors.searchBg, 26f, this@MainActivity)
            setPadding(dp(18), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54)
            ).apply { topMargin = dp(16) }
        }
        row.addView(iconView(R.drawable.ic_main_search, MainColors.grey, 22))
        homeSearch = EditText(this).apply {
            hint = "Search tools"
            textSize = 15f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setTextColor(MainColors.text)
            setHintTextColor(MainColors.grey)
            background = null
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(12) }
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) activateHomeSearch()
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    // Open the top match directly.
                    val q = text?.toString()?.trim()?.lowercase().orEmpty()
                    val first = ToolCatalogue.tools.firstOrNull {
                        q.isEmpty() || it.name.lowercase().contains(q)
                    }
                    if (first != null) openTool(first)
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString()?.trim()?.lowercase().orEmpty()
                    homeSearchClear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                    if (q.isNotEmpty() || homeSearchActive) refreshHomeResults(q)
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            })
        }
        row.addView(homeSearch)
        // Clear (x) — only while there is text to clear.
        homeSearchClear = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            addView(textView("✕", 15f, MainColors.grey, bold = true).apply {
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            })
            setOnClickListener { clearHomeSearch() }
        }
        row.addView(homeSearchClear)
        return row
    }

    private fun activateHomeSearch() {
        if (homeSearchActive) return
        homeSearchActive = true
        homeSections.visibility = View.GONE
        homeResults.visibility = View.VISIBLE
        refreshHomeResults(homeSearch.text?.toString()?.trim()?.lowercase().orEmpty())
    }

    private fun clearHomeSearch() {
        homeSearchActive = false
        homeSearch.setText("")
        homeSearchClear.visibility = View.GONE
        homeResults.visibility = View.GONE
        homeSections.visibility = View.VISIBLE
        homeSearch.clearFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(homeSearch.windowToken, 0)
    }

    /** Category label shown under a tool name in search results. */
    private fun toolCategoryLabel(tool: MainTool): String = when (tool.id) {
        "compress_pdf", "merge_pdf", "image_to_pdf" -> "PDF tool"
        "compress_image" -> "Image tool"
        "compress_video" -> "Video tool"
        "pdf_tools", "video_tools", "image_tools", "whatsapp" -> "Category"
        "scanner" -> "Scanner"
        "files" -> "Your files"
        else -> "Tool"
    }

    private fun refreshHomeResults(query: String) {
        homeResults.removeAllViews()
        val matches = if (query.isEmpty()) ToolCatalogue.tools
        else ToolCatalogue.tools.filter { it.name.lowercase().contains(query) }
        homeResults.addView(textView(
            if (query.isEmpty()) "All tools" else "Results",
            13f, MainColors.grey, bold = true
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(18); bottomMargin = dp(10) }
        })
        if (matches.isEmpty()) {
            homeResults.addView(textView(
                "No tool matches \"$query\". Try \"compress\", \"merge\" or \"scan\".",
                14f, MainColors.secondary
            ).apply { setPadding(0, dp(8), 0, dp(8)) })
            return
        }
        for (tool in matches) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = roundedBg(Color.WHITE, 16f, this@MainActivity, MainColors.border)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
                isClickable = true
                isFocusable = true
                setOnClickListener { openTool(tool) }
            }
            row.addView(toolTile(tool, tileDp = 48, iconDp = 34, radiusDp = 14f))
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginStart = dp(14) }
            }
            texts.addView(textView(tool.name, 15f, MainColors.text, bold = true))
            texts.addView(textView(toolCategoryLabel(tool), 13f, MainColors.secondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            })
            row.addView(texts)
            row.addView(iconView(
                R.drawable.ic_main_chevron, Color.parseColor("#9AA3B2"), 18
            ).apply { layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)) })
            homeResults.addView(row)
        }
    }

    // ------------------------------------------------------------------
    // Favorites
    // ------------------------------------------------------------------

    private fun favoriteIds(): MutableList<String> {
        val raw = prefs.getString(KEY_FAVORITES, "") ?: ""
        return raw.split(",").filter { it.isNotBlank() }
            .filter { ToolCatalogue.byId(it) != null }.toMutableList()
    }

    private fun saveFavoriteIds(ids: List<String>) {
        prefs.edit().putString(KEY_FAVORITES, ids.joinToString(",")).apply()
    }

    private fun buildFavorites(): View {
        val col = pageColumn()

        // Header: "Favorites" + round add button.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(textView("Favorites", 24f, MainColors.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(FrameLayout(this).apply {
            background = ovalBg(Color.parseColor("#E3EDFD"))
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            isClickable = true
            isFocusable = true
            addView(iconView(R.drawable.ic_main_plus, MainColors.blue, 22).apply {
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            })
            setOnClickListener { showAddFavorite() }
        })
        col.addView(header)

        // Inline search pill: filters the pinned tools as you type.
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(MainColors.searchBg, 26f, this@MainActivity)
            setPadding(dp(18), 0, dp(18), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
            ).apply { topMargin = dp(14) }
        }
        searchRow.addView(iconView(R.drawable.ic_main_search, MainColors.grey, 22))
        favoritesSearch = EditText(this).apply {
            hint = "Search favorites"
            textSize = 15f
            setTextColor(MainColors.text)
            setHintTextColor(MainColors.grey)
            background = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(12) }
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = refreshFavorites()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            })
        }
        searchRow.addView(favoritesSearch)
        // Clear (x), same behaviour as Home search.
        val favClear = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            addView(textView("✕", 15f, MainColors.grey, bold = true).apply {
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            })
            setOnClickListener { favoritesSearch.setText("") }
        }
        searchRow.addView(favClear)
        favoritesSearch.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                favClear.visibility =
                    if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        })
        col.addView(searchRow)

        // Pinned header + count.
        val pinnedHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20); bottomMargin = dp(12) }
        }
        pinnedHeader.addView(textView("Pinned tools", 18f, MainColors.text, bold = true)
            .apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        favoritesCount = textView("", 13f, MainColors.grey)
        pinnedHeader.addView(favoritesCount)
        col.addView(pinnedHeader)

        favoritesGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(favoritesGrid)
        favoritesEmpty = buildFavoritesEmpty()
        col.addView(favoritesEmpty)
        // Suggested tools fill the page usefully when few tools are
        // pinned (dead-space fix) and pin in one tap.
        favoritesSuggestions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        col.addView(favoritesSuggestions)
        // Flexible gap so the hint rests near the bottom on tall
        // phones instead of floating under the grid.
        col.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(24), 1f
            )
        })
        favoritesHint = textView(
            "★  Long-press a tool to remove", 13f, MainColors.grey
        ).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        col.addView(favoritesHint)
        refreshFavorites()
        return pageScroll(col)
    }

    private fun buildFavoritesEmpty(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(56), 0, dp(24))
        }
        // Soft amber circle + outlined star (empty-state mockup).
        col.addView(FrameLayout(this).apply {
            background = ovalBg(Color.parseColor("#FFF6DB"))
            layoutParams = LinearLayout.LayoutParams(dp(140), dp(140))
            addView(iconView(R.drawable.ic_main_star_outline, MainColors.star, 64).apply {
                layoutParams = FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER)
            })
        })
        col.addView(textView("No favorites yet", 20f, MainColors.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(26) }
        })
        col.addView(textView(
            "Pin your favourite tools here\nfor quick access.", 14f, MainColors.secondary
        ).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        col.addView(textView("+  Add favorite", 15f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = roundedBg(MainColors.blue, 28f, this@MainActivity)
            setPadding(dp(36), dp(15), dp(36), dp(15))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(28) }
            setOnClickListener { showAddFavorite() }
        })
        col.addView(textView(
            "Long-press a tool to remove it later", 13f, MainColors.grey
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20) }
        })
        return col
    }

    private fun refreshFavorites() {
        if (!::favoritesGrid.isInitialized) return
        val ids = favoriteIds()
        val query = if (::favoritesSearch.isInitialized)
            favoritesSearch.text?.toString()?.trim()?.lowercase().orEmpty() else ""
        val pinned = ids.mapNotNull { ToolCatalogue.byId(it) }
            .filter { query.isEmpty() || it.name.lowercase().contains(query) }
        favoritesCount.text = when (ids.size) {
            0 -> ""
            1 -> "1 tool"
            else -> "${ids.size} tools"
        }
        favoritesEmpty.visibility = if (ids.isEmpty()) View.VISIBLE else View.GONE
        favoritesGrid.visibility = if (ids.isEmpty()) View.GONE else View.VISIBLE
        favoritesGrid.removeAllViews()
        if (::favoritesHint.isInitialized) {
            favoritesHint.visibility = if (ids.isEmpty()) View.GONE else View.VISIBLE
        }
        if (ids.isEmpty()) {
            refreshFavoriteSuggestions(ids, query)
            return
        }

        // 3-column grid of pinned cards + dashed Add tile at the end
        // (the Add tile shows only when not filtering).
        val cells = mutableListOf<View>()
        for (tool in pinned) cells.add(favoriteCard(tool))
        if (query.isEmpty()) cells.add(addFavoriteTile())
        if (pinned.isEmpty()) {
            favoritesGrid.addView(textView(
                "No pinned tool matches \"$query\".", 15f, MainColors.secondary
            ))
            refreshFavoriteSuggestions(ids, query)
            return
        }
        var i = 0
        while (i < cells.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (i > 0) topMargin = dp(12) }
            }
            for (c in 0..2) {
                if (i < cells.size) {
                    val cell = cells[i]
                    cell.layoutParams =
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            .apply { if (c > 0) marginStart = dp(12) }
                    row.addView(cell)
                    i++
                } else {
                    row.addView(View(this).apply {
                        layoutParams =
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                                .apply { marginStart = dp(12) }
                    })
                }
            }
            favoritesGrid.addView(row)
        }
        refreshFavoriteSuggestions(ids, query)
    }

    /**
     * Suggested tools under the pinned grid: unpinned quick tools
     * with one-tap Pin. Fills the page when few tools are pinned
     * (instead of a dead white pool) and makes adding efficient.
     * Hidden while filtering or when everything is already pinned.
     */
    private fun refreshFavoriteSuggestions(ids: List<String>, query: String) {
        if (!::favoritesSuggestions.isInitialized) return
        favoritesSuggestions.removeAllViews()
        if (query.isNotEmpty()) return
        val suggested = ToolCatalogue.quickPick.filter { it.id !in ids }
        if (suggested.isEmpty()) return
        favoritesSuggestions.addView(textView(
            "Suggested tools", 18f, MainColors.text, bold = true
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(28); bottomMargin = dp(12) }
        })
        for (tool in suggested) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = roundedBg(Color.WHITE, 16f, this@MainActivity, MainColors.border)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
                isClickable = true
                isFocusable = true
                setOnClickListener { openTool(tool) }
            }
            row.addView(toolTile(tool, tileDp = 48, iconDp = 34, radiusDp = 14f))
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginStart = dp(14) }
            }
            texts.addView(textView(tool.name, 15f, MainColors.text, bold = true))
            texts.addView(textView(toolCategoryLabel(tool), 13f, MainColors.secondary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            })
            row.addView(texts)
            row.addView(textView("＋ Pin", 13f, MainColors.blue, bold = true).apply {
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = roundedBg(Color.parseColor("#E3EDFD"), 16f, this@MainActivity)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val idsNow = favoriteIds()
                    if (tool.id !in idsNow) {
                        idsNow.add(tool.id)
                        saveFavoriteIds(idsNow)
                        refreshFavorites()
                    }
                }
            })
            favoritesSuggestions.addView(row)
        }
    }

    private fun favoriteCard(tool: MainTool): BubbleCard {
        val card = BubbleCard(this, tool.bubble, heightRatio = 1.30f, bubbleFraction = 0.24f, bubbleAlpha = 150)
        card.setOnClickListener { openTool(tool) }
        card.setOnLongClickListener {
            AlertDialog.Builder(this)
                .setTitle("Remove favorite?")
                .setMessage("Remove \"${tool.name}\" from your pinned tools?")
                .setPositiveButton("Remove") { _, _ ->
                    saveFavoriteIds(favoriteIds().filter { it != tool.id })
                    refreshFavorites()
                }
                .setNegativeButton("Cancel", null)
                .show()
            true
        }
        // Gold star, top-left; chevron top-right.
        card.addView(iconView(R.drawable.ic_main_star, MainColors.star, 17).apply {
            layoutParams = FrameLayout.LayoutParams(dp(17), dp(17), Gravity.TOP or Gravity.START)
                .apply { topMargin = dp(10); marginStart = dp(10) }
        })
        card.addView(chevron())
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(16), dp(6), dp(10))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        inner.addView(toolTile(tool, tileDp = 56, iconDp = 40, radiusDp = 16f))
        inner.addView(textView(tool.name, 14f, MainColors.text, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            setLineSpacing(0f, 1.05f)
            minHeight = dp(38)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        card.addView(inner)
        return card
    }

    private fun addFavoriteTile(): BubbleCard {
        val card = BubbleCard(this, Color.TRANSPARENT, heightRatio = 1.30f, dashed = true)
        card.setOnClickListener { showAddFavorite() }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(18), dp(6), dp(10))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        inner.addView(FrameLayout(this).apply {
            background = ovalBg(Color.parseColor("#E3EDFD"))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            addView(iconView(R.drawable.ic_main_plus, MainColors.blue, 24).apply {
                layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
            })
        })
        inner.addView(textView("Add\nfavorite", 14f, MainColors.secondary).apply {
            setLineSpacing(0f, 1.05f)
            minHeight = dp(38)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        })
        card.addView(inner)
        return card
    }

    /**
     * Efficient Add-favorite picker: searchable, grouped by category,
     * original icons, tap toggles pin INSTANTLY and the picker stays
     * open for multi-add (pinned rows show a filled star + "Pinned").
     * Done closes; Favorites grid refreshes live behind it.
     */
    private fun showAddFavorite() {
        val groups = listOf(
            "Quick tools" to listOf(
                "compress_pdf", "merge_pdf", "compress_image",
                "compress_video", "image_to_pdf"
            ),
            "Categories" to listOf(
                "pdf_tools", "video_tools", "image_tools", "whatsapp"
            ),
            "More" to listOf("scanner", "files")
        )
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(4))
        }
        container.addView(textView(
            "Tap a tool to pin or unpin it. Add as many as you like.",
            13f, MainColors.secondary
        ))
        val input = EditText(this).apply {
            hint = "Search tools"
            textSize = 15f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setTextColor(MainColors.text)
            setHintTextColor(MainColors.grey)
            background = roundedBg(MainColors.searchBg, 24f, this@MainActivity)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        container.addView(input)
        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(430)
            ).apply { topMargin = dp(6) }
            addView(listCol)
        }
        container.addView(scroll)

        fun rebuild(query: String) {
            listCol.removeAllViews()
            val pinned = favoriteIds().toSet()
            var any = false
            for ((groupName, ids) in groups) {
                val tools = ids.mapNotNull { ToolCatalogue.byId(it) }
                    .filter { query.isEmpty() || it.name.lowercase().contains(query) }
                if (tools.isEmpty()) continue
                any = true
                listCol.addView(textView(groupName, 13f, MainColors.grey, bold = true).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(16); bottomMargin = dp(6) }
                })
                for (tool in tools) {
                    val isPinned = tool.id in pinned
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        background = roundedBg(
                            if (isPinned) Color.parseColor("#FFF6DB") else Color.WHITE,
                            16f, this@MainActivity,
                            if (isPinned) Color.parseColor("#F5D98B") else MainColors.border
                        )
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(8) }
                        isClickable = true
                        isFocusable = true
                        setOnClickListener {
                            val idsNow = favoriteIds()
                            if (tool.id in idsNow) idsNow.remove(tool.id)
                            else idsNow.add(tool.id)
                            saveFavoriteIds(idsNow)
                            refreshFavorites()
                            rebuild(query)
                        }
                    }
                    row.addView(toolTile(tool, tileDp = 46, iconDp = 32, radiusDp = 13f))
                    row.addView(textView(tool.name, 15f, MainColors.text, bold = true).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                        ).apply { marginStart = dp(14) }
                    })
                    row.addView(textView(
                        if (isPinned) "★ Pinned" else "＋ Pin", 13f,
                        if (isPinned) Color.parseColor("#B26A00") else MainColors.blue,
                        bold = true
                    ))
                    listCol.addView(row)
                }
            }
            if (!any) {
                listCol.addView(textView(
                    "No tool matches \"$query\".", 14f, MainColors.secondary
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(20) }
                })
            }
        }
        rebuild("")
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) =
                rebuild(s?.toString()?.trim()?.lowercase().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        })
        AlertDialog.Builder(this)
            .setTitle("Add favorite")
            .setView(container)
            .setPositiveButton("Done", null)
            .show()
    }

    // ------------------------------------------------------------------
    // Profile
    // ------------------------------------------------------------------

    private fun buildProfile(): View {
        val col = pageColumn()
        col.addView(textView("Profile", 24f, MainColors.text, bold = true))

        // App card: H logo, name, real version, on-device pill.
        val appCard = BubbleCard(this, Color.parseColor("#EDF3FE"), heightRatio = 0.34f)
        appCard.isClickable = false
        appCard.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16) }
        val appRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        appRow.addView(FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_main_logo)
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
            addView(textView("H", 34f, Color.WHITE, bold = true).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            })
        })
        val appTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(16) }
        }
        appTexts.addView(textView("Hakunaa", 20f, MainColors.text, bold = true))
        appTexts.addView(textView(
            if (versionName.isNotBlank()) "Version $versionName" else "Version",
            13f, MainColors.secondary
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        })
        appTexts.addView(textView(
            "100% on-device  •  No account needed", 12f,
            Color.parseColor("#137333"), bold = true
        ).apply {
            background = roundedBg(Color.parseColor("#E2F2E5"), 12f, this@MainActivity)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        appRow.addView(appTexts)
        appCard.addView(appRow)
        col.addView(appCard)

        // Settings
        col.addView(sectionTitle("Settings"))
        themeValue = textView(themeChoice(), 14f, MainColors.secondary)
        cacheValue = textView(
            CacheManager.durationLabel(CacheManager.getDurationMinutes(this)),
            14f, MainColors.secondary
        )
        notifValue = textView(
            if (notificationsOn()) "On" else "Off", 14f, MainColors.secondary
        )
        col.addView(settingsCard(Color.parseColor("#FFF7E0"), listOf(
            ProfileRow(R.drawable.ic_main_theme, "#E3EDFD", MainColors.blue,
                "Theme", themeValue) { showThemeDialog() },
            ProfileRow(R.drawable.ic_main_clock, "#FFF3D6", Color.parseColor("#B26A00"),
                "Cache auto-clear", cacheValue) { showCacheDialog() },
            ProfileRow(R.drawable.ic_main_bell, "#FCE4F1", Color.parseColor("#C2185B"),
                "Notifications", notifValue) { openNotificationSettings() }
        )))

        // Support
        col.addView(sectionTitle("Support"))
        col.addView(settingsCard(Color.parseColor("#EAF6EE"), listOf(
            ProfileRow(R.drawable.ic_main_help, "#E3EDFD", MainColors.blue,
                "Help & FAQ", null) { showHelpDialog() },
            ProfileRow(R.drawable.ic_main_add_box, "#E1F3E6", Color.parseColor("#137333"),
                "Request a Tool", null) { showRequestToolDialog() },
            ProfileRow(R.drawable.ic_main_share, "#E0F3FD", Color.parseColor("#0288D1"),
                "Share Hakunaa", null) { shareApp() },
            ProfileRow(R.drawable.ic_main_star, "#FFF3D6", MainColors.star,
                "Rate us", null) { rateApp() }
        )))

        // About
        col.addView(sectionTitle("About"))
        col.addView(settingsCard(Color.parseColor("#FDEBF4"), listOf(
            ProfileRow(R.drawable.ic_main_shield, "#E3EDFD", MainColors.blue,
                "Privacy & About", null) { showPrivacyDialog() }
        )))
        return pageScroll(col)
    }

    private data class ProfileRow(
        val icon: Int,
        val tileBg: String,
        val iconTint: Int,
        val title: String,
        val value: TextView?,
        val onTap: () -> Unit
    )

    /** White rounded card holding profile rows with hairline dividers. */
    private fun settingsCard(bubble: Int, rows: List<ProfileRow>): BubbleCard {
        // Height wraps the rows (heightRatio 0), full width.
        val card = BubbleCard(this, bubble, heightRatio = 0f)
        card.isClickable = false
        card.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        val rowsCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        for ((index, row) in rows.withIndex()) {
            if (index > 0) {
                rowsCol.addView(View(this).apply {
                    setBackgroundColor(Color.parseColor("#E8ECF2"))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
                    ).apply { marginStart = dp(76); marginEnd = dp(16) }
                })
            }
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(13), dp(14), dp(13))
                isClickable = true
                isFocusable = true
                setOnClickListener { row.onTap() }
            }
            rowLayout.addView(FrameLayout(this).apply {
                background = roundedBg(Color.parseColor(row.tileBg), 12f, this@MainActivity)
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                addView(iconView(row.icon, row.iconTint, 24).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
                })
            })
            rowLayout.addView(textView(row.title, 16f, MainColors.text).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginStart = dp(16) }
            })
            if (row.value != null) rowLayout.addView(row.value)
            rowLayout.addView(iconView(
                R.drawable.ic_main_chevron, Color.parseColor("#9AA3B2"), 18
            ).apply {
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
                    .apply { marginStart = dp(6) }
            })
            rowsCol.addView(rowLayout)
        }
        card.addView(rowsCol)
        return card
    }

    // --- Profile actions (real where a mechanism exists) ---

    private fun themeChoice(): String = prefs.getString(KEY_THEME, "System") ?: "System"

    /**
     * Theme is PREFERENCE-ONLY for now: the app theme is fixed light
     * (Theme.Hakunaa) and no dark theme exists yet, so the choice is
     * saved and shown, but not applied. The dialog says so honestly.
     */
    private fun showThemeDialog() {
        val options = arrayOf("System", "Light", "Dark")
        val checked = options.indexOf(themeChoice()).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Theme")
            .setSingleChoiceItems(options, checked) { dialog, which ->
                prefs.edit().putString(KEY_THEME, options[which]).apply()
                themeValue?.text = options[which]
                dialog.dismiss()
            }
            .setMessage("Saved as your preference. Dark theme is not applied yet.")
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Real: writes CacheManager's own duration preference. */
    private fun showCacheDialog() {
        val durations = CacheManager.DURATIONS_MINUTES
        val labels = durations.map { CacheManager.durationLabel(it) }.toTypedArray()
        val checked = durations.indexOf(CacheManager.getDurationMinutes(this))
            .coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Cache auto-clear")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                CacheManager.setDurationMinutes(this, durations[which])
                cacheValue?.text = labels[which]
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun notificationsOn(): Boolean =
        NotificationManagerCompat.from(this).areNotificationsEnabled()

    /** Real: opens the system notification settings for this app. */
    private fun openNotificationSettings() {
        try {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.parse("package:$packageName"))
            }
            startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(this, "Could not open notification settings", Toast.LENGTH_SHORT)
                .show()
        }
    }

    private fun showHelpDialog() {
        AlertDialog.Builder(this)
            .setTitle("Help & FAQ")
            .setMessage(
                "• Everything runs 100% on your device. Files are never uploaded.\n\n" +
                    "• PDF, Image and Video tools compress and convert files; " +
                    "WhatsApp Optimize shrinks files so WhatsApp accepts them.\n\n" +
                    "• Scanner turns photos of pages into a PDF.\n\n" +
                    "• Results are kept in the cache for a short time " +
                    "(see Cache auto-clear) — save the ones you want to keep.\n\n" +
                    "• Pin tools you use often from the Favorites tab."
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showRequestToolDialog() {
        val input = EditText(this).apply {
            hint = "Which tool do you want?"
            textSize = 15f
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        AlertDialog.Builder(this)
            .setTitle("Request a Tool")
            .setView(input)
            .setPositiveButton("Send") { _, _ ->
                val text = input.text?.toString()?.trim().orEmpty()
                if (text.isEmpty()) {
                    Toast.makeText(this, "Type the tool name first", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Hakunaa tool request")
                    putExtra(Intent.EXTRA_TEXT, "Tool request for Hakunaa: $text")
                }
                try {
                    startActivity(Intent.createChooser(send, "Send tool request"))
                } catch (_: Throwable) {
                    Toast.makeText(this, "No app found to send with", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun shareApp() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Hakunaa")
            putExtra(
                Intent.EXTRA_TEXT,
                "Hakunaa — PDF, image and video tools that run 100% on your device. " +
                    "No account needed."
            )
        }
        try {
            startActivity(Intent.createChooser(send, "Share Hakunaa"))
        } catch (_: Throwable) {
            Toast.makeText(this, "No app found to share with", Toast.LENGTH_SHORT).show()
        }
    }

    private fun rateApp() {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))
            )
        } catch (_: Throwable) {
            try {
                startActivity(Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$packageName")
                ))
            } catch (_: Throwable) {
                Toast.makeText(this, "Play Store is not available", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showPrivacyDialog() {
        AlertDialog.Builder(this)
            .setTitle("Privacy & About")
            .setMessage(
                "Hakunaa" +
                    (if (versionName.isNotBlank()) " v$versionName" else "") +
                    "\n\nAll tools run 100% on your device. Your files are never " +
                    "uploaded, no account is needed, and the app does not track you.\n\n" +
                    "Temporary results stay in the app cache only until they " +
                    "auto-clear (see Cache auto-clear in Settings)."
            )
            .setPositiveButton("OK", null)
            .show()
    }

    // ------------------------------------------------------------------
    // Bottom nav
    // ------------------------------------------------------------------

    private fun buildBottomNav(): View {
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
        row.addView(navItem(Tab.HOME, R.drawable.ic_main_home, "Home") { showTab(Tab.HOME) })
        row.addView(navItem(Tab.FAVORITES, R.drawable.ic_main_star_outline, "Favorites") {
            showTab(Tab.FAVORITES)
        })
        row.addView(scannerNavItem())
        row.addView(navItem(null, R.drawable.ic_folder, "Files") {
            // Files is a separate activity (other tabs switch
            // in-place), so the default window animation slid it
            // in from the right. Launch with NO animation so it
            // matches the instant tab switch. FilesActivity also
            // suppresses its exit animation (navigation only).
            val intent = Intent(this, FilesActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            startActivity(intent, ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle())
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        })
        row.addView(navItem(Tab.PROFILE, R.drawable.ic_main_person, "Profile") {
            showTab(Tab.PROFILE)
        })
        nav.addView(row)
        return nav
    }

    private fun navItem(
        tabKey: Tab?, icon: Int, label: String, onTap: () -> Unit
    ): LinearLayout {
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Centred vertically in the bar, so icon + label keep a
            // clear margin above and below on every tab.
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
        if (tabKey != null) navItems[tabKey] = pill to labelView
        return cell
    }

    /** Center raised sky-blue Scanner circle + label (mockup). */
    private fun scannerNavItem(): LinearLayout {
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                startActivity(Intent(this@MainActivity, ScannerActivity::class.java))
            }
        }
        cell.addView(FrameLayout(this).apply {
            // White ring + shadow: the raised circle reads as a
            // complete circle over the hairline and the content
            // behind it (never clipped — see the clipChildren chain
            // in onCreate / buildBottomNav).
            // Premium face: diagonal sky gradient + white ring +
            // soft elevation (flat blue read as poor on device).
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

    companion object {
        private const val PREFS = "hakunaa_main"
        private const val KEY_FAVORITES = "favorite_tool_ids"
        private const val KEY_THEME = "theme_choice"
    }
}
