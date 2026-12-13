package com.pocketorca.bot.core.tools

import kotlin.math.floor
import kotlin.math.pow

/**
 * 算式求值器（calc 工具内核，纯函数，无依赖）。
 *
 * 支持：+ - * / % 、括号、负号、小数、幂 ^、百分号后缀（"15%" → 0.15），
 * 全角字符（＋－×÷（）１２３）与千分位逗号先归一。
 * 只做算术，**绝不 eval 任意代码**（P1 红线：无可执行脚本）。
 *
 * 结果格式：整数不带小数点；小数最多 10 位并去尾零，避免 0.1+0.2=0.30000000000000004。
 */
object Calc {

    class ExprError(message: String) : Exception(message)

    fun eval(raw: String?): Double {
        val s = normalize(raw ?: "")
        if (s.isEmpty()) throw ExprError("算式为空")
        val p = Parser(s)
        val v = p.expr()
        p.skipSpace()
        if (!p.atEnd()) throw ExprError("无法解析的位置：" + s.substring(p.pos))
        return v
    }

    /** 人类可读结果；非法算式抛 [ExprError]（由工具层转成人话）。 */
    fun evalText(raw: String?): String {
        val v = eval(raw)
        if (v.isNaN() || v.isInfinite()) throw ExprError("结果无效（除零或溢出）")
        return fmt(v)
    }

    fun fmt(v: Double): String {
        if (v == 0.0) return "0"
        val r = floor(kotlin.math.abs(v) * 1e10 + 0.5) / 1e10
        val signed = if (v < 0) -r else r
        if (signed == kotlin.math.round(signed).toDouble() && kotlin.math.abs(signed) < 1e15) {
            return signed.toLong().toString()
        }
        var t = signed.toString()
        if (t.contains('E') || t.contains('e')) return t
        if (t.contains('.')) t = t.trimEnd('0').trimEnd('.')
        return t
    }

    private fun normalize(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (c in raw) {
            if (c.isWhitespace()) continue
            sb.append(
                when (c) {
                    '＋' -> '+'
                    '－', '−', '—' -> '-'
                    '×', '＊' -> '*'
                    '÷' -> '/'
                    '（' -> '('
                    '）' -> ')'
                    '％' -> '%'
                    '＾' -> '^'
                    '，', ',', '_' -> ' '
                    in '０'..'９' -> '0' + (c - '０')
                    in '．'..'．' -> '.'
                    else -> c
                },
            )
        }
        // 空格仅用于千分位，去掉；"3 6" 这类也当 36（容错小模型的输入）
        return sb.toString().replace(" ", "")
    }

    private class Parser(private val s: String) {
        var pos = 0

        fun atEnd(): Boolean = pos >= s.length

        fun skipSpace() {
            while (pos < s.length && s[pos] == ' ') pos++
        }

        private fun peek(): Char? {
            skipSpace()
            return if (pos < s.length) s[pos] else null
        }

        /** expr := term (('+'|'-') term)* */
        fun expr(): Double {
            var v = term()
            while (true) {
                when (peek()) {
                    '+' -> { pos++; v += term() }
                    '-' -> { pos++; v -= term() }
                    else -> return v
                }
            }
        }

        /** term := unary (('*'|'/'|'%') unary)* */
        private fun term(): Double {
            var v = unary()
            while (true) {
                when (peek()) {
                    '*' -> { pos++; v *= unary() }
                    '/' -> { pos++; v /= unary() }
                    '%' -> {
                        pos++
                        v %= unary()
                    }
                    else -> return v
                }
            }
        }

        /** unary := ('+'|'-')* power */
        private fun unary(): Double {
            when (peek()) {
                '+' -> { pos++; return unary() }
                '-' -> { pos++; return -unary() }
            }
            return power()
        }

        /** power := primary ('^' unary)?  —— 右结合 */
        private fun power(): Double {
            val base = primary()
            if (peek() == '^') {
                pos++
                return base.pow(unary())
            }
            return base
        }

        /** primary := number | '(' expr ')' | 百分数 */
        private fun primary(): Double {
            val c = peek() ?: throw ExprError("算式意外结束")
            if (c == '(') {
                pos++
                val v = expr()
                if (peek() != ')') throw ExprError("缺少右括号")
                pos++
                return v
            }
            if (!(c.isDigit() || c == '.')) throw ExprError("非法字符：$c")
            val start = pos
            var dots = 0
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) {
                if (s[pos] == '.') dots++
                pos++
            }
            if (dots > 1) throw ExprError("数字格式错误")
            val num = s.substring(start, pos).toDoubleOrNull() ?: throw ExprError("数字格式错误")
            // 百分号后缀：15% → 0.15（只在单目位置，不与取模混淆）
            if (peek() == '%') {
                val next = if (pos + 1 < s.length) s[pos + 1] else null
                if (next == null || next == ')' || next == '+' || next == '-' || next == '*' || next == '/' || next == '^') {
                    pos++
                    return num / 100.0
                }
            }
            return num
        }
    }
}
