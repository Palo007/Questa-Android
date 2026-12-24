package com.example.data.sync

import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.random.Random

/** The short way to the shortest digits gives the same text as trying 1, 2, 3 ... 17 digits. */
class JsNumberShortestTest {
    /** The long way: every length from 1 digit on, the nearest text first, then the one on the other side. */
    private fun slow(d: Double): BigDecimal {
        val exact = BigDecimal(d)
        for (p in 1..17) {
            val near = exact.round(MathContext(p, RoundingMode.HALF_EVEN))
            if (near.toDouble() == d) return near.stripTrailingZeros()
            val other = exact.round(MathContext(p, if (near < exact) RoundingMode.CEILING else RoundingMode.FLOOR))
            if (other.toDouble() == d) return other.stripTrailingZeros()
        }
        error("$d")
    }

    @Test fun sameTextAsBefore() {
        val r = Random(7)
        val some = List(3000) { r.nextDouble(-5000.0, 5000.0) } + List(3000) { r.nextInt(1, 200_000) / 100.0 } + List(500) { r.nextDouble() * 1e-5 } +
            List(500) { r.nextDouble() * 1e18 } + listOf(0.1, 0.1 + 0.2, 1.0 / 3, 9007199254740993.0, 4.35, 0.000001)
        for (d in some) assertEquals("$d", slow(d), BigDecimal(JsNumber.format(d)).stripTrailingZeros())
        assertEquals("5e-324", JsNumber.format(Double.MIN_VALUE)); assertEquals("1.7976931348623157e+308", JsNumber.format(Double.MAX_VALUE))
        assertEquals("2.2250738585072014e-308", JsNumber.format(java.lang.Double.MIN_NORMAL))
    }
}
