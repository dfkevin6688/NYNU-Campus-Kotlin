package cn.nynu.campusdemo.common
import cn.nynu.campusdemo.feature.home.Climate

internal object GreeEncoder {
    private const val TURBO = 1
    private const val LIGHT = 2
    private const val XFAN = 4
    private const val ECONO = 8
    private const val SLEEP = 16

    private val SWING_V_VALUES = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 9, 11)
    private val SWING_H_VALUES = intArrayOf(0, 1, 2, 3, 4, 5, 6)

    fun encode(state: Climate): ByteArray {
        val mode = when (state.mode) {
            "cool" -> 1
            "dry" -> 2
            "fan" -> 3
            "heat" -> 4
            else -> 0
        }
        val fan = when (state.fan) {
            "low" -> 1
            "mid" -> 2
            "high" -> 3
            else -> 0
        }

        val temp = state.temp.coerceIn(16, 30)
        val variant = state.variant.coerceIn(0, 2)
        val swingV = accept(state.swingV, SWING_V_VALUES, 1)
        val swingH = accept(state.swingH, SWING_H_VALUES, 0)
        val swingAuto = swingV == 1 || swingV == 7 || swingV == 9 || swingV == 11

        val s = ByteArray(8)
        s[0] = (
            (mode and 0x07) or
                ((if (state.power) 1 else 0) shl 3) or
                ((fan and 0x03) shl 4) or
                ((if (swingAuto) 1 else 0) shl 6) or
                ((if ((state.options and SLEEP) != 0) 1 else 0) shl 7)
            ).toByte()
        s[1] = ((temp - 16) and 0x0F).toByte()
        s[2] = (
            (if (state.modelA) 0x40 else 0) or
                (if ((state.options and LIGHT) != 0) 0x20 else 0) or
                (if ((state.options and TURBO) != 0) 0x10 else 0) or
                (if ((state.options and XFAN) != 0) 0x80 else 0)
            ).toByte()
        s[3] = 0x50.toByte()
        s[4] = ((swingV and 0x0F) or ((swingH and 0x07) shl 4)).toByte()
        s[5] = (0x20 or (state.displayTemp and 0x03)).toByte()
        s[6] = 0

        var sum = 10
        for (i in 0 until 4) sum += s[i].toInt() and 0x0F
        if (variant == 1) {
            for (i in 4 until 7) sum += (s[i].toInt() shr 4) and 0x0F
        } else if (variant == 2) {
            s[7] = (
                ((s[0].toInt() shl 4) and 0xFF) +
                    ((s[1].toInt() shl 4) and 0xFF) +
                    0xC0
                ).toByte()
            return s
        }

        s[7] = (
            ((sum and 0x0F) shl 4) or
                (if ((state.options and ECONO) != 0) 0x04 else 0)
            ).toByte()
        return s
    }

    fun pattern(bytes: ByteArray): IntArray {
        require(bytes.size == 8)
        val out = IntArray(142)
        var i = 0

        out[i++] = 9000
        out[i++] = 4500

        for (j in 0 until 4) {
            i = bitsLsb(out, i, bytes[j].toInt() and 0xFF, 8)
        }
        i = bitsMsb(out, i, 0b010, 3)
        out[i++] = 620
        out[i++] = 19980

        for (j in 4 until 8) {
            i = bitsLsb(out, i, bytes[j].toInt() and 0xFF, 8)
        }
        out[i++] = 620
        out[i++] = 19980
        out[i++] = 620
        out[i++] = 20000

        check(i == out.size)
        return out
    }

    private fun bitsLsb(out: IntArray, start: Int, value: Int, count: Int): Int {
        var i = start
        for (bit in 0 until count) {
            val one = ((value shr bit) and 1) == 1
            out[i++] = 620
            out[i++] = if (one) 1600 else 540
        }
        return i
    }

    private fun bitsMsb(out: IntArray, start: Int, value: Int, count: Int): Int {
        var i = start
        for (bit in count - 1 downTo 0) {
            val one = ((value shr bit) and 1) == 1
            out[i++] = 560
            out[i++] = if (one) 1680 else 560
        }
        return i
    }

    private fun accept(value: Int, allowed: IntArray, fallback: Int): Int {
        for (candidate in allowed) {
            if (candidate == value) return value
        }
        return fallback
    }
}
