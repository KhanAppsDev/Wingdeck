package com.wingdeck.calc

import kotlin.math.E
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Expression evaluator for WingCalc: + − × ÷ ^ %, brackets, sin cos tan ln log √, π, e. */
object Calc {
    fun eval(src: String, deg: Boolean): Double {
        val p = Parser(src.replace(" ", ""), deg)
        val v = p.expr()
        if (p.pos < p.s.length) throw IllegalArgumentException("unexpected input")
        if (v.isNaN() || v.isInfinite()) throw ArithmeticException("not a number")
        return v
    }

    fun format(v: Double): String {
        if (v == 0.0) return "0"
        val a = abs(v)
        if (a >= 1e12 || a < 1e-9) {
            val exp = floor(log10(a)).toInt()
            val mant = java.math.BigDecimal(v / 10.0.pow(exp)).round(java.math.MathContext(8))
                .stripTrailingZeros().toPlainString()
            return "$mant×10^$exp"
        }
        return java.math.BigDecimal(v).round(java.math.MathContext(12)).stripTrailingZeros().toPlainString()
    }

    private class Parser(val s: String, val deg: Boolean) {
        var pos = 0
        fun peek(): Char = if (pos < s.length) s[pos] else '\u0000'

        fun expr(): Double {
            var v = term()
            while (true) {
                when (peek()) {
                    '+' -> { pos++; v += term() }
                    '-', '−' -> { pos++; v -= term() }
                    else -> return v
                }
            }
        }

        fun term(): Double {
            var v = unary()
            while (true) {
                val c = peek()
                when {
                    c == '×' || c == '*' -> { pos++; v *= unary() }
                    c == '÷' || c == '/' -> { pos++; v /= unary() }
                    c == '(' || c == '√' || c.isLetter() -> v *= unary() // 2π, 3(4+1), 2sin(30)
                    else -> return v
                }
            }
        }

        fun unary(): Double = when (peek()) {
            '-', '−' -> { pos++; -unary() }
            '+' -> { pos++; unary() }
            else -> power()
        }

        fun power(): Double {
            val base = postfix()
            return if (peek() == '^') { pos++; base.pow(unary()) } else base
        }

        fun postfix(): Double {
            var v = primary()
            while (peek() == '%') { pos++; v /= 100 }
            return v
        }

        fun clean(x: Double) = if (abs(x) < 1e-12) 0.0 else x
        fun rad(x: Double) = if (deg) x * PI / 180 else x

        fun primary(): Double {
            val c = peek()
            if (c == '(') { pos++; val v = expr(); if (peek() == ')') pos++; return v }
            if (c.isDigit() || c == '.') {
                val start = pos
                while (peek().isDigit() || peek() == '.') pos++
                return s.substring(start, pos).toDouble()
            }
            if (c == 'π') { pos++; return PI }
            if (c == '√') { pos++; return sqrt(primary()) }
            if (c.isLetter()) {
                val start = pos
                while (peek().isLetter() && peek() != 'π') pos++
                val name = s.substring(start, pos)
                if (name == "e") return E
                val arg = primary()
                return when (name) {
                    "sin" -> clean(sin(rad(arg)))
                    "cos" -> clean(cos(rad(arg)))
                    "tan" -> clean(tan(rad(arg)))
                    "ln" -> ln(arg)
                    "log" -> log10(arg)
                    else -> throw IllegalArgumentException("unknown function $name")
                }
            }
            throw IllegalArgumentException("unexpected input")
        }
    }
}
