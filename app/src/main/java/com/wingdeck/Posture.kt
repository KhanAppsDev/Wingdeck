package com.wingdeck

/**
 * The seven WingDeck states. Physically the Wing has two: closed, and swivelled into a T.
 * Closed is split by how it's held (upright CLOSED vs sideways WIDE); swivelled is split into
 * T / INVERTED / LEFT / RIGHT / FLAT. All of that comes from the accelerometer.
 * ASCII names are used over adb because Windows shells mangle "⊥".
 */
enum class Posture(val symbol: String, val label: String) {
    CLOSED("|", "Closed, upright"),
    WIDE("▭", "Closed, held sideways"),
    T("T", "Swivel T (upright)"),
    INVERTED("⊥", "Swivel, upside down"),
    LEFT("⊢", "Swivel, rotated left"),
    RIGHT("⊣", "Swivel, rotated right"),
    FLAT("-", "Swivel, lying flat");

    val swivelled get() = this != CLOSED && this != WIDE

    companion object {
        fun parse(s: String?): Posture? =
            entries.firstOrNull { it.name.equals(s, true) || it.symbol == s }
        val SWIVEL = listOf(T, INVERTED, LEFT, RIGHT, FLAT)
    }
}
