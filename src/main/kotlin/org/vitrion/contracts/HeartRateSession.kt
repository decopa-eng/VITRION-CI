package org.vitrion.contracts

/** Foreground-only packet-weighted summary; no clinical or duration inference.
 * A bounded recent packet window includes gaps for invalid/contact-absent BPM.
 */
data class HeartRateSession(
    val coverage: HeartRateBroadcast.Coverage = HeartRateBroadcast.Coverage(),
    val eligible: Int = 0,
    val total: Long = 0,
    val minimum: Int? = null,
    val maximum: Int? = null,
    val recent: List<Int?> = emptyList()
) {
    val mean: Double? get() = if (eligible == 0) null else total.toDouble() / eligible
    fun observe(value: HeartRateBroadcast.Measurement): HeartRateSession {
        val counts = coverage.observe(value)
        val bpm = value.bpm.takeIf { it > 0 && value.contact != HeartRateBroadcast.Contact.NOT_DETECTED }
        val points = (recent + bpm).takeLast(120)
        return if (bpm == null) copy(coverage=counts,recent=points)
        else HeartRateSession(counts,eligible+1,total+bpm,
            minOf(minimum ?: bpm,bpm),maxOf(maximum ?: bpm,bpm),points)
    }
}
