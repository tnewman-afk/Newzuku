package moe.shizuku.manager.manage

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The screen's refresh rate limits: which settings a phone obeys, and what it made of them.
 *
 * Android has two settings for this, `min_refresh_rate` and `peak_refresh_rate`. HyperOS stores
 * them like any other and never looks at them. Its limit is a vote of its own, fed by two secure
 * settings, and it has a maximum but no minimum. So the phone is asked which one it uses, and a
 * change is only called applied once the display reports it: a setting that was stored says
 * nothing about whether anybody reads it.
 */
object RefreshRate {

    /** The range the display is allowed to render in, in Hz. */
    data class Limits(val min: Float, val max: Float)

    private const val TOLERANCE = 1f

    /**
     * Whether `dumpsys display` shows the limit being set by Xiaomi's own rule.
     *
     * The rule itself rather than the brand: a Xiaomi phone running another ROM uses Android's.
     */
    fun isXiaomi(dump: String?): Boolean = dump?.contains("PRIORITY_MIUI_REFRESH_RATE") == true

    fun readMax(xiaomi: Boolean): String =
        if (xiaomi) "settings get secure user_refresh_rate" else "settings get system peak_refresh_rate"

    /**
     * On HyperOS `user_refresh_rate` is the choice and `miui_refresh_rate` the value in use. The
     * second follows the first down but not back up, so both are written, in this order.
     */
    fun setMax(rate: Int, xiaomi: Boolean): String =
        if (xiaomi) {
            "settings put secure user_refresh_rate $rate && settings put secure miui_refresh_rate $rate"
        } else {
            "settings put system peak_refresh_rate $rate"
        }

    /**
     * HyperOS keeps the last limit when its settings are deleted, so going back to the default
     * means writing it. Null when the default is not known.
     */
    fun resetMax(xiaomi: Boolean, default: Int?): String? =
        if (xiaomi) default?.let { setMax(it, true) } else "settings delete system peak_refresh_rate"

    /** The highest rate the phone uses when nobody chose one. */
    fun defaultMax(dump: String?, rates: List<Int>): Int? =
        dump
            ?.let { Regex("mDefaultPeakRefreshRate: ([0-9.]+)").find(it) }
            ?.groupValues?.get(1)?.toFloatOrNull()?.roundToInt()?.takeIf { it > 0 }
            ?: rates.maxOrNull()

    /**
     * The limits in force on the built-in screen, which `dumpsys display` lists first.
     *
     * Null when the dump has another shape, as it does before Android 14.
     */
    fun limits(dump: String?): Limits? {
        val match = dump?.let {
            Regex("mDesiredDisplayModeSpecs=.*?primary=physical: \\(\\S+ \\S+\\) render:\\s+\\((\\S+) (\\S+)\\)").find(it)
        } ?: return null
        val min = number(match.groupValues[1]) ?: return null
        val max = number(match.groupValues[2]) ?: return null
        return Limits(min, max)
    }

    /** Java prints an unlimited rate as a word, which Kotlin's own parser is not promised to take. */
    private fun number(text: String): Float? =
        if (text == "Infinity") Float.POSITIVE_INFINITY else text.toFloatOrNull()

    /** Whether the display took the limit up. Null when it cannot be told. */
    fun maxInForce(dump: String?, rate: Int): Boolean? = limits(dump)?.let { it.max <= rate + TOLERANCE }

    fun minInForce(dump: String?, rate: Int): Boolean? =
        limits(dump)?.let { it.min >= rate || abs(it.min - rate) <= TOLERANCE }
}
