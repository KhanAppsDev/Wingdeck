package com.wingdeck.mtg

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.wingdeck.Config
import com.wingdeck.Posture
import com.wingdeck.PostureEngine
import com.wingdeck.Ui
import com.wingdeck.calc.SecondScreen
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * WingMTG: Magic card lookup (Scryfall) built for two screens.
 *
 * Big screen   = the card: full art and rules text. Search box on top.
 * Small screen = the controller, in three modes:
 *   search  – tap colours / type / mana value to search without typing; results list.
 *   card    – Rulings, Random, back to Search, and an art strip: swipe left/right to flip
 *             through every printing of the card (the big screen follows).
 *   rulings – the card's rulings, scrollable, with a Close button.
 * Closed phone: the controller sits under (or beside) the card on one screen.
 */
class MtgActivity : Activity() {

    private lateinit var cfg: Config
    private lateinit var engine: PostureEngine
    private lateinit var second: SecondScreen
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var posture = Posture.CLOSED
    private var started = false

    // state
    private var mode = "search"
    private var results: List<Card> = emptyList()
    private var current: Card? = null
    private var prints: List<Card> = emptyList()
    private var pi = 0
    private var showingBack = false
    private var rulings: List<String>? = null
    private var query = ""
    private var busy = false
    private val colors = LinkedHashSet<String>()
    private var type = ""
    private var mv = -1

    // views that get refreshed
    private var imageView: ImageView? = null
    private var artView: ImageView? = null
    private var infoView: TextView? = null
    private var panelBox: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)
        second = SecondScreen(this)
        engine = PostureEngine(this, cfg) { p, _, _ -> posture = p; render() }
        engine.start()
        render()
    }

    override fun onStart() { super.onStart(); started = true; engine.setActive(true); render() }
    override fun onStop() { super.onStop(); started = false; engine.setActive(false); second.dismiss() }
    override fun onDestroy() { engine.stop(); second.dismiss(); io.shutdown(); super.onDestroy() }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); render() }

    @Deprecated("Back steps out of rulings / card before leaving")
    override fun onBackPressed() {
        when (mode) {
            "rulings" -> { mode = "card"; fillPanel() }
            "card" -> { mode = "search"; fillPanel() }
            else -> finish()
        }
    }

    // ------------------------------------------------------------------ layout

    private fun render() {
        val sec = engine.secondaryDisplay()
        val two = started && posture.swivelled && sec != null && sec.state == Display.STATE_ON &&
            Settings.canDrawOverlays(this)
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val pad = Ui.dp(this, 10)
        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.BLACK)
        }
        main.addView(searchBox(), LinearLayout.LayoutParams(MATCH, WRAP))
        if (two && sec != null) {
            main.addView(viewer(this, landscape), LinearLayout.LayoutParams(MATCH, 0, 1f))
            second.show(sec) { c -> panel(c) }
        } else {
            second.dismiss()
            val body = LinearLayout(this).apply {
                orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            }
            if (landscape) {
                body.addView(viewer(this, true), LinearLayout.LayoutParams(0, MATCH, 1.5f))
                body.addView(panel(this), LinearLayout.LayoutParams(0, MATCH, 1f))
            } else {
                body.addView(viewer(this, false), LinearLayout.LayoutParams(MATCH, 0, 1.2f))
                body.addView(panel(this), LinearLayout.LayoutParams(MATCH, 0, 1f))
            }
            main.addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        setContentView(main)
        showCard()
    }

    private fun searchBox(): View = EditText(this).apply {
        setText(query)
        hint = "Card name, or a Scryfall search like  t:dragon mv<=4"
        setHintTextColor(0x77FFFFFF)
        setTextColor(Color.WHITE)
        textSize = 15f
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 20).toFloat(); setColor(0xFF1A1D21.toInt()) }
        val p = Ui.dp(context, 12); setPadding(p, p / 2 + 2, p, p / 2 + 2)
        setOnEditorActionListener { v, _, _ ->
            query = v.text.toString().trim()
            getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
            typedSearch(); true
        }
    }

    private fun viewer(c: Context, sideBySide: Boolean): View = LinearLayout(c).apply {
        orientation = if (sideBySide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        setPadding(0, Ui.dp(c, 8), 0, 0)
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            isClickable = true
            setOnClickListener { flip() }
        }
        val info = TextView(c).apply {
            setTextColor(0xFFE6E6E6.toInt()); textSize = 16f
            val p = Ui.dp(c, 10); setPadding(p, 0, p, p)
        }
        val text = ScrollView(c).apply { addView(info) }
        if (sideBySide) {
            addView(img, LinearLayout.LayoutParams(0, MATCH, 1f))
            addView(text, LinearLayout.LayoutParams(0, MATCH, 1.3f))
        } else {
            addView(img, LinearLayout.LayoutParams(MATCH, 0, 1.4f))
            addView(text, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        imageView = img; infoView = info
    }

    // ------------------------------------------------------------------ the controller (small screen)

    private fun panel(c: Context): View {
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            val p = Ui.dp(c, 8); setPadding(p, p, p, p)
            setBackgroundColor(Color.BLACK)
        }
        panelBox = box
        fillPanel()
        return box
    }

    private fun fillPanel() {
        val box = panelBox ?: return
        val c = box.context
        box.removeAllViews()
        artView = null
        when (mode) {
            "card" -> cardMode(c, box)
            "rulings" -> rulingsMode(c, box)
            else -> searchMode(c, box)
        }
    }

    private fun searchMode(c: Context, box: LinearLayout) {
        box.addView(note(c, "Search without typing · cards that fit a deck with these colours:"))
        box.addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            for ((code, label, tint) in COLORS) {
                addView(chip(c, label, code in colors, tint) {
                    if (!colors.remove(code)) colors.add(code); fillPanel()
                }, margin(0, 1f))
            }
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        for (row in TYPES.chunked(4)) {
            box.addView(LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                for (t in row) addView(chip(c, t, type == t) { type = if (type == t) "" else t; fillPanel() }, margin(0, 1f))
            }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        box.addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(chip(c, "−", false) { mv = (mv - 1).coerceAtLeast(-1); fillPanel() }, margin(0, 1f))
            addView(chip(c, if (mv < 0) "Any mana value" else if (mv >= 7) "Mana value 7+" else "Mana value $mv", mv >= 0) {
                mv = -1; fillPanel()
            }, margin(0, 2.4f))
            addView(chip(c, "+", false) { mv = (mv + 1).coerceAtMost(7); fillPanel() }, margin(0, 1f))
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        box.addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(chip(c, if (busy) "Searching…" else "Search", true) { tapSearch() }, margin(0, 2f))
            addView(chip(c, "Random", false) { random() }, margin(0, 1f))
            if (current != null) addView(chip(c, "Card ▶", false) { mode = "card"; fillPanel() }, margin(0, 1f))
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        if (results.isNotEmpty()) {
            val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            for (card in results) {
                col.addView(TextView(c).apply {
                    text = card.name
                    setTextColor(Color.WHITE); textSize = 17f
                    val p = Ui.dp(c, 11); setPadding(p, p, p, p)
                    isClickable = true
                    setOnClickListener { v -> v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); setCard(card) }
                })
            }
            box.addView(ScrollView(c).apply { addView(col) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
    }

    private fun cardMode(c: Context, box: LinearLayout) {
        box.addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(chip(c, "◀ Search", false) { mode = "search"; fillPanel() }, margin(0, 1f))
            addView(chip(c, "Rulings", false) { openRulings() }, margin(0, 1f))
            addView(chip(c, "Random", false) { random() }, margin(0, 1f))
        }, LinearLayout.LayoutParams(MATCH, WRAP))

        // Art strip: swipe left / right to change printing. The big screen follows.
        val art = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val detector = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (abs(vx) > abs(vy) && abs(vx) > 300) { step(if (vx < 0) 1 else -1); return true }
                return false
            }
            override fun onSingleTapUp(e: MotionEvent): Boolean { flip(); return true }
        })
        art.setOnTouchListener { _, ev -> detector.onTouchEvent(ev); true }
        artView = art
        box.addView(art, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val shown = prints.getOrNull(pi)
        box.addView(Ui.text(c, if (shown != null) Scryfall.printLabel(shown) else "", 15f, Color.WHITE).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        box.addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(chip(c, "◀", false) { step(-1) }, margin(0, 1f))
            addView(Ui.text(c, if (prints.size > 1) "Art ${pi + 1} of ${prints.size} · swipe" else "Loading other arts…",
                15f, Ui.accent(cfg), bold = true).apply { gravity = Gravity.CENTER }, margin(0, 2.4f))
            addView(chip(c, "▶", false) { step(1) }, margin(0, 1f))
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        loadImage()
    }

    private fun rulingsMode(c: Context, box: LinearLayout) {
        box.addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(chip(c, "✕ Close rulings", true) { mode = "card"; fillPanel() }, margin(0, 1.4f))
            addView(chip(c, "◀ Search", false) { mode = "search"; fillPanel() }, margin(0, 1f))
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        val list = rulings
        val body = TextView(c).apply {
            text = (current?.name ?: "") + "\n\n" + when {
                list == null -> "Loading rulings…"
                list.isEmpty() -> "There are no rulings for this card."
                else -> list.joinToString("\n\n") { "• $it" }
            }
            setTextColor(0xFFE6E6E6.toInt()); textSize = 17f
            val p = Ui.dp(c, 10); setPadding(p, p, p, p)
        }
        box.addView(ScrollView(c).apply { addView(body) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }

    // ------------------------------------------------------------------ actions

    private fun buildQuery(): String {
        val parts = ArrayList<String>()
        if (colors.isNotEmpty()) parts += "id<=" + colors.joinToString("")
        if (type.isNotEmpty()) parts += "t:" + type.lowercase()
        if (mv >= 7) parts += "mv>=7" else if (mv >= 0) parts += "mv=$mv"
        return parts.joinToString(" ")
    }

    private fun tapSearch() {
        val q = buildQuery()
        if (q.isEmpty()) { toast("Pick a colour, type or mana value first"); return }
        runSearch("$q f:commander order:edhrec")
    }

    private fun typedSearch() {
        if (query.isEmpty()) return
        // Plain words are tried as a card name first; anything with : = < > is a full search.
        if (query.none { it in ":=<>" }) {
            work({ Scryfall.named(query) }, { setCard(it) }) { runSearch(query) }
        } else runSearch(query)
    }

    private fun runSearch(q: String) {
        busy = true; mode = "search"; fillPanel()
        work({ Scryfall.search(q) }, { found ->
            busy = false
            results = found
            if (found.size == 1) setCard(found[0]) else { fillPanel(); toast("${found.size} cards · tap one") }
        }) { busy = false; fillPanel(); toast(it) }
    }

    private fun random() = work({ Scryfall.random(buildQuery()) }, { setCard(it) }) { toast(it) }

    /** Show a card: big screen gets the card, small screen switches to its controls, arts load behind. */
    private fun setCard(card: Card) {
        current = card
        prints = listOf(card)
        pi = 0
        showingBack = false
        rulings = null
        mode = "card"
        fillPanel()
        showCard()
        work({ Scryfall.prints(card) }, { all ->
            if (current?.id == card.id && all.isNotEmpty()) {
                prints = all
                pi = all.indexOfFirst { it.id == card.id }.coerceAtLeast(0)
                if (mode == "card") fillPanel()
            }
        }) { }
    }

    private fun step(d: Int) {
        if (prints.size < 2) return
        pi = (pi + d).mod(prints.size)
        showingBack = false
        fillPanel() // also reloads both pictures
    }

    private fun flip() {
        if (prints.getOrNull(pi)?.backImage != null) { showingBack = !showingBack; loadImage() }
    }

    private fun openRulings() {
        val card = current ?: return
        mode = "rulings"; fillPanel()
        if (rulings != null) return
        work({ Scryfall.rulings(card) }, { list ->
            if (current?.id == card.id) { rulings = list; if (mode == "rulings") fillPanel() }
        }) { toast(it); if (mode == "rulings") { mode = "card"; fillPanel() } }
    }

    private fun showCard() {
        val card = current
        if (card == null) {
            infoView?.text = "Type a card name above, or search by tapping on the other screen.\n\n" +
                "Once a card is up: swipe its picture on the small screen to flip through alternate art, " +
                "and tap Rulings to read them there.\n\nCard data and images are provided by Scryfall."
            imageView?.setImageDrawable(null)
            return
        }
        infoView?.text = card.summary() + if (card.backImage != null) "\n\n(Tap the picture to flip the card.)" else ""
        loadImage()
    }

    private fun loadImage() {
        val card = current ?: return
        val shown = prints.getOrNull(pi) ?: card
        val url = (if (showingBack) shown.backImage else shown.image) ?: return
        io.execute {
            val bmp = Scryfall.image(url)
            ui.post {
                if (current?.id == card.id && (prints.getOrNull(pi) ?: card).id == shown.id && bmp != null) {
                    imageView?.setImageBitmap(bmp)
                    artView?.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun <T> work(job: () -> T, done: (T) -> Unit, failed: (String) -> Unit) {
        io.execute {
            try {
                val r = job()
                ui.post { done(r) }
            } catch (e: Exception) {
                val msg = if (e is java.net.UnknownHostException) "No internet connection" else (e.message ?: "Something went wrong")
                ui.post { failed(msg) }
            }
        }
    }

    // ------------------------------------------------------------------ small widgets

    private fun margin(w: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, WRAP, weight).apply {
        val g = Ui.dp(this@MtgActivity, 3); setMargins(g, g, g, g)
    }

    private fun note(c: Context, s: String) = TextView(c).apply {
        text = s; setTextColor(0xFF8B98A5.toInt()); textSize = 14f
        val p = Ui.dp(c, 6); setPadding(p, p, p, p)
    }

    private fun chip(c: Context, label: String, selected: Boolean, tint: Int = 0xFF22272E.toInt(), onClick: () -> Unit) =
        TextView(c).apply {
            text = label
            setTextColor(if (selected) Color.BLACK else Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            isSingleLine = true
            val ph = Ui.dp(c, 10); val pv = Ui.dp(c, 12)
            setPadding(ph, pv, ph, pv)
            background = GradientDrawable().apply {
                cornerRadius = Ui.dp(c, 12).toFloat()
                setColor(if (selected) Ui.accent(cfg) else tint)
            }
            isClickable = true
            setOnClickListener { v -> v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); onClick() }
        }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
        private val COLORS = listOf(
            Triple("w", "W", 0xFF6B6650.toInt()), Triple("u", "U", 0xFF1F4E79.toInt()),
            Triple("b", "B", 0xFF3A3340.toInt()), Triple("r", "R", 0xFF7A2A22.toInt()),
            Triple("g", "G", 0xFF1F5A36.toInt()),
        )
        private val TYPES = listOf("Creature", "Instant", "Sorcery", "Artifact", "Enchantment", "Planeswalker", "Land", "Legendary")
    }
}
