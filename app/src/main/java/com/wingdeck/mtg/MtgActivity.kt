package com.wingdeck.mtg

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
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

/**
 * WingMTG: a Magic: The Gathering table companion built for two screens.
 *
 * Big screen  = the card: full art, rules text, price, Commander legality, rulings.
 * Small screen = your hands-on panel, with three tabs:
 *   Deck  – your deck list (pasted from Moxfield's export). Tap a name, the card appears above.
 *   Find  – build a Scryfall search by tapping colours / type / mana value. No typing.
 *   Life  – life total, poison, commander damage and dice, always under your thumb.
 * Closed phone: the same panel sits under (or beside) the card on one screen.
 */
class MtgActivity : Activity() {

    private lateinit var cfg: Config
    private lateinit var engine: PostureEngine
    private lateinit var second: SecondScreen
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("wingmtg", MODE_PRIVATE) }
    private var posture = Posture.CLOSED
    private var started = false

    // state
    private var tab = "deck"
    private var deck: List<Pair<Int, String>> = emptyList()
    private var results: List<Card> = emptyList()
    private var current: Card? = null
    private var showingBack = false
    private var query = ""
    private var busy = false
    private val colors = LinkedHashSet<String>()
    private var type = ""
    private var mv = -1
    private var life = 40
    private var poison = 0
    private val cmd = IntArray(3)
    private var dice = ""

    // views that get refreshed
    private var imageView: ImageView? = null
    private var infoView: TextView? = null
    private var panelBox: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)
        second = SecondScreen(this)
        deck = parseDeck(prefs.getString("deck", "").orEmpty())
        life = prefs.getInt("life", 40)
        poison = prefs.getInt("poison", 0)
        if (deck.isEmpty()) tab = "find"
        engine = PostureEngine(this, cfg) { p, _, _ -> posture = p; render() }
        engine.start()
        render()
    }

    override fun onStart() { super.onStart(); started = true; engine.setActive(true); render() }
    override fun onStop() {
        super.onStop(); started = false; engine.setActive(false); second.dismiss()
        prefs.edit().putInt("life", life).putInt("poison", poison).apply()
    }
    override fun onDestroy() { engine.stop(); second.dismiss(); io.shutdown(); super.onDestroy() }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); render() }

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
        main.addView(topBar(), LinearLayout.LayoutParams(MATCH, WRAP))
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

    private fun topBar(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val box = EditText(context).apply {
            setText(query)
            hint = "Card name or Scryfall search (e.g. t:dragon mv<=4)"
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
        addView(box, LinearLayout.LayoutParams(0, WRAP, 1f))
        addView(chip(context, "Import deck", false) { importDialog() }, margin(WRAP))
    }

    private fun viewer(c: Context, sideBySide: Boolean): View = LinearLayout(c).apply {
        orientation = if (sideBySide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        setPadding(0, Ui.dp(c, 8), 0, 0)
        val img = ImageView(c).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            isClickable = true
            setOnClickListener { if (current?.backImage != null) { showingBack = !showingBack; loadImage() } }
        }
        val info = TextView(c).apply {
            setTextColor(0xFFE6E6E6.toInt()); textSize = 15f
            setTextIsSelectable(false)
            val p = Ui.dp(c, 10); setPadding(p, 0, p, p)
        }
        val right = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(c).apply { addView(info) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
            addView(LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(chip(c, "Rulings", false) { loadRulings() }, margin(0, 1f))
                addView(chip(c, "Random card", false) { load { Scryfall.random(buildQuery()) } }, margin(0, 1f))
            }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        if (sideBySide) {
            addView(img, LinearLayout.LayoutParams(0, MATCH, 1f))
            addView(right, LinearLayout.LayoutParams(0, MATCH, 1.3f))
        } else {
            addView(img, LinearLayout.LayoutParams(MATCH, 0, 1.4f))
            addView(right, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        imageView = img; infoView = info
    }

    // ------------------------------------------------------------------ the hands-on panel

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
        box.addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            for ((id, label) in listOf("deck" to "Deck", "find" to "Find", "life" to "Life  $life")) {
                addView(chip(c, label, tab == id) { tab = id; fillPanel() }, margin(0, 1f))
            }
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        when (tab) {
            "deck" -> deckTab(c, box)
            "find" -> findTab(c, box)
            else -> lifeTab(c, box)
        }
    }

    private fun deckTab(c: Context, box: LinearLayout) {
        if (deck.isEmpty()) {
            box.addView(note(c, "No deck yet.\n\nOn Moxfield, open your deck → More → Export → Copy for MTGO (plain text). " +
                "Then tap Import deck on the big screen."))
            return
        }
        box.addView(note(c, "${deck.sumOf { it.first }} cards · tap a name to see it on the big screen"))
        box.addView(cardList(c, deck.map { (n, name) -> "$n  $name" to { load { Scryfall.named(name) } } }),
            LinearLayout.LayoutParams(MATCH, 0, 1f))
    }

    private fun findTab(c: Context, box: LinearLayout) {
        box.addView(note(c, "Fits a deck with these colours:"))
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
            addView(chip(c, if (busy) "…" else "Search", true) { tapSearch() }, margin(0, 1.6f))
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        if (results.isNotEmpty()) {
            box.addView(cardList(c, results.map { card -> card.name to { current = card; showingBack = false; showCard() } }),
                LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
    }

    private fun lifeTab(c: Context, box: LinearLayout) {
        box.addView(TextView(c).apply {
            text = life.toString()
            setTextColor(if (life <= 10) 0xFFFF6B6B.toInt() else Color.WHITE)
            textSize = 84f; gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(MATCH, 0, 1.6f))
        box.addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            for (d in listOf(-5, -1, 1, 5)) {
                addView(chip(c, if (d > 0) "+$d" else "$d", false, if (d > 0) 0xFF1F3A2A.toInt() else 0xFF3A1F22.toInt()) {
                    life += d; fillPanel()
                }, LinearLayout.LayoutParams(0, MATCH, 1f).apply { val g = Ui.dp(c, 3); setMargins(g, g, g, g) })
            }
        }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        box.addView(counterRow(c, "Poison", poison) { poison = (poison + it).coerceAtLeast(0) }, LinearLayout.LayoutParams(MATCH, WRAP))
        for (i in cmd.indices) {
            box.addView(counterRow(c, "Commander damage from opponent ${i + 1}", cmd[i]) { d ->
                val before = cmd[i]
                cmd[i] = (cmd[i] + d).coerceAtLeast(0)
                life -= cmd[i] - before // commander damage is also life loss
            }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        box.addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(chip(c, "d6", false) { dice = "d6: ${(1..6).random()}"; fillPanel() }, margin(0, 1f))
            addView(chip(c, "d20", false) { dice = "d20: ${(1..20).random()}"; fillPanel() }, margin(0, 1f))
            addView(chip(c, "Coin", false) { dice = if ((0..1).random() == 0) "Heads" else "Tails"; fillPanel() }, margin(0, 1f))
            addView(Ui.text(c, dice, 18f, Ui.accent(cfg), bold = true).apply { gravity = Gravity.CENTER }, margin(0, 1.4f))
            addView(chip(c, "New game", false) {
                life = 40; poison = 0; cmd.fill(0); dice = ""; fillPanel()
            }, margin(0, 1.4f))
        }, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun counterRow(c: Context, label: String, value: Int, change: (Int) -> Unit): View = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(Ui.text(c, "$label:  $value", 15f, if (value >= 10 && label == "Poison" || value >= 21) 0xFFFF6B6B.toInt() else 0xFFB8C4D0.toInt()),
            LinearLayout.LayoutParams(0, WRAP, 1f))
        addView(chip(c, "−", false) { change(-1); fillPanel() }, margin(Ui.dp(c, 64)))
        addView(chip(c, "+", false) { change(1); fillPanel() }, margin(Ui.dp(c, 64)))
    }

    private fun cardList(c: Context, rows: List<Pair<String, () -> Unit>>): View {
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        for ((label, action) in rows) {
            col.addView(TextView(c).apply {
                text = label
                setTextColor(Color.WHITE); textSize = 17f
                val p = Ui.dp(c, 11); setPadding(p, p, p, p)
                isClickable = true
                setOnClickListener { v -> v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); action() }
            })
        }
        return ScrollView(c).apply { addView(col) }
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
        // Plain words are treated as a card name first; anything with ":" "=" "<" ">" is a full search.
        if (query.none { it in ":=<>" }) {
            work({ Scryfall.named(query) }, { current = it; showingBack = false; showCard() }) { runSearch(query) }
        } else runSearch(query)
    }

    private fun runSearch(q: String) {
        busy = true; fillPanel()
        work({ Scryfall.search(q) }, { found ->
            busy = false
            results = found
            tab = "find"
            current = found.firstOrNull(); showingBack = false
            fillPanel(); showCard()
        }) { busy = false; fillPanel(); toast(it) }
    }

    private fun load(fetch: () -> Card) = work(fetch, { current = it; showingBack = false; showCard() }) { toast(it) }

    private fun loadRulings() {
        val card = current ?: return
        work({ Scryfall.rulings(card) }, { list ->
            if (current?.id == card.id) infoView?.text = card.summary() + "\n\nRULINGS\n" +
                (if (list.isEmpty()) "None for this card." else list.joinToString("\n\n") { "• $it" })
        }) { toast(it) }
    }

    private fun showCard() {
        val card = current
        if (card == null) {
            infoView?.text = "Type a card name above, or use the panel:\n\n• Deck: your Moxfield list, one tap per card\n" +
                "• Find: search by tapping colours and types\n• Life: life, poison, commander damage, dice\n\n" +
                "Card data and images are provided by Scryfall."
            imageView?.setImageDrawable(null)
            return
        }
        infoView?.text = card.summary() + if (card.backImage != null) "\n\n(Tap the picture to flip the card.)" else ""
        loadImage()
    }

    private fun loadImage() {
        val card = current ?: return
        val url = (if (showingBack) card.backImage else card.image) ?: return
        io.execute {
            val bmp = Scryfall.image(url)
            ui.post { if (current?.id == card.id && bmp != null) imageView?.setImageBitmap(bmp) }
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

    // ------------------------------------------------------------------ deck import

    private fun importDialog() {
        val clip = getSystemService(ClipboardManager::class.java)?.primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        val box = EditText(this).apply {
            setText(if (parseDeck(clip).size >= 5) clip else prefs.getString("deck", ""))
            hint = "1 Sol Ring\n1 Arcane Signet\n…"
            minLines = 6; maxLines = 10
            textSize = 14f
        }
        AlertDialog.Builder(this)
            .setTitle("Paste your deck list")
            .setMessage("On Moxfield: open the deck → More → Export → copy the plain text list. If it's on your clipboard, it's already filled in below.")
            .setView(box)
            .setPositiveButton("Import") { _, _ ->
                val text = box.text.toString()
                deck = parseDeck(text)
                prefs.edit().putString("deck", text).apply()
                tab = "deck"; fillPanel()
                toast(if (deck.isEmpty()) "Couldn't find any cards in that text" else "Imported ${deck.sumOf { it.first }} cards")
            }
            .setNeutralButton("Open Moxfield") { _, _ ->
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.moxfield.com/"))) }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Accepts "1 Sol Ring", "1x Sol Ring", "1 Sol Ring (C21) 263 *F*"; skips headings and blanks. */
    private fun parseDeck(text: String): List<Pair<Int, String>> = text.lines().mapNotNull { raw ->
        val m = DECK_LINE.find(raw.trim()) ?: return@mapNotNull null
        val name = m.groupValues[2].substringBefore(" (").substringBefore(" *").trim()
        if (name.isEmpty()) null else (m.groupValues[1].toIntOrNull() ?: 1) to name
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
            val ph = Ui.dp(c, 10); val pv = Ui.dp(c, 11)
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
        private val DECK_LINE = Regex("^(\\d+)x?\\s+(.+)$")
        private val COLORS = listOf(
            Triple("w", "W", 0xFF6B6650.toInt()), Triple("u", "U", 0xFF1F4E79.toInt()),
            Triple("b", "B", 0xFF3A3340.toInt()), Triple("r", "R", 0xFF7A2A22.toInt()),
            Triple("g", "G", 0xFF1F5A36.toInt()),
        )
        private val TYPES = listOf("Creature", "Instant", "Sorcery", "Artifact", "Enchantment", "Planeswalker", "Land", "Legendary")
    }
}
