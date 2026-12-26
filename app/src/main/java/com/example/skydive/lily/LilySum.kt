package com.example.skydive.lily

import java.math.BigDecimal
import java.math.MathContext

/** Works out + - * / and brackets exactly, so Claude never does sums in its head. */
object LilySum {
    fun evaluate(expression: String): String {
        val parser = Parser(expression.replace("×", "*").replace("÷", "/").replace("−", "-").replace(",", "").filterNot { it.isWhitespace() })
        return parser.all().round(MathContext(15)).stripTrailingZeros().toPlainString()
    }

    private class Parser(val s: String) {
        var i = 0

        fun all(): BigDecimal {
            require(s.length <= 500) { "That sum is too long." }
            val v = sum()
            require(i == s.length) { "Can't work out '${s.drop(i).take(20)}'. Use numbers, + - * / and brackets." }
            return v
        }

        private fun take(vararg c: Char): Char? = s.getOrNull(i)?.takeIf { it in c }?.also { i++ }

        private fun sum(): BigDecimal {
            var v = product()
            while (true) v = when (take('+', '-')) {
                '+' -> v + product()
                '-' -> v - product()
                else -> return v
            }
        }

        private fun product(): BigDecimal {
            var v = value()
            while (true) v = when (take('*', '/')) {
                '*' -> v.multiply(value(), MathContext.DECIMAL128)
                '/' -> value().let {
                    require(it.signum() != 0) { "That divides by zero." }
                    v.divide(it, MathContext.DECIMAL128)
                }
                else -> return v
            }
        }

        private fun value(): BigDecimal {
            if (take('-') != null) return value().negate()
            val v = if (take('(') != null) {
                sum().also { require(take(')') != null) { "A bracket isn't closed." } }
            } else {
                val start = i
                while (s.getOrNull(i)?.let { it in '0'..'9' || it == '.' } == true) i++
                requireNotNull(s.substring(start, i).toBigDecimalOrNull()) { "Expected a number in the sum." }
            }
            return if (take('%') != null) v.movePointLeft(2) else v
        }
    }
}
