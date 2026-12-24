package org.vitrion.contracts

/** Bluetooth SIG Heart Rate Service v1.0 measurement decoder only.
 * No discovery, pairing, GATT operation, inferred RR or clinical analysis. */
object HeartRateBroadcast {
    enum class Contact { NOT_SUPPORTED, NOT_DETECTED, DETECTED }
    data class Measurement(val bpm: Int, val contact: Contact, val energyKJ: Int?, val rrTicks: List<Int>) {
        // Exact binary fraction: one tick is 1/1024 second.
        val rrMilliseconds: List<Double> get() = rrTicks.map { it * 1000.0 / 1024.0 }
    }
    /** Counts received notifications, not elapsed-time coverage or unique beats. */
    data class Coverage(
        val packets: Int = 0,
        val rrPackets: Int = 0,
        val energyPackets: Int = 0,
        val contactPackets: Int = 0
    ) {
        fun observe(value: Measurement): Coverage {
            require(packets in 0 until 10000) { "preview-packet-limit" }
            return Coverage(packets + 1, rrPackets + if (value.rrTicks.isNotEmpty()) 1 else 0,
                energyPackets + if (value.energyKJ != null) 1 else 0,
                contactPackets + if (value.contact != Contact.NOT_SUPPORTED) 1 else 0)
        }
    }
    /** A discovery hint only, never authenticated device identity or service support. */
    fun discoveryCandidate(connectable: Boolean, advertisedService: Boolean,
                           advertisedName: String?, cachedName: String?): Boolean {
        if (!connectable) return false
        if (advertisedService) return true
        val names = listOfNotNull(advertisedName, cachedName).joinToString(" ").lowercase()
        return listOf("huawei", "watch fit", "nki-b29").any { it in names }
    }
    fun parse(bytes: ByteArray): Measurement {
        require(bytes.size in 2..512) { "measurement-length" }
        var i = 0
        fun u8(): Int { require(i < bytes.size); return bytes[i++].toInt() and 255 }
        fun u16(): Int = u8() or (u8() shl 8)
        val flags = u8()
        require(flags and 0xe0 == 0) { "reserved-flags" }
        val bpm = if (flags and 1 != 0) u16() else u8()
        val contact = if (flags and 4 == 0) Contact.NOT_SUPPORTED
            else if (flags and 2 == 0) Contact.NOT_DETECTED else Contact.DETECTED
        val energy = if (flags and 8 != 0) u16() else null
        val rr = mutableListOf<Int>()
        if (flags and 16 != 0) {
            require(bytes.size - i >= 2 && (bytes.size - i) % 2 == 0)
            while (i < bytes.size) rr.add(u16())
        }
        require(i == bytes.size) { "trailing-bytes" }
        return Measurement(bpm, contact, energy, rr.toList())
    }
}
