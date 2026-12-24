package org.vitrion.contracts

import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/** Bounded foreground acquisition preparation. Not an archive or deployment gate.
 * These transport DTOs are not synthetic measurement records. No inferred watch
 * identity, stage remapping, revision conversion, or persistent writes. */
object HealthConnectSourceReader {
    const val ORIGIN = "com.huawei.health"
    const val PAGE_SIZE = 100
    private const val MAX_PAGES = 20
    const val MAX_SLEEP_STAGES = 10000
    enum class Kind(val permission: String) {
        STEPS("android.permission.health.READ_STEPS"),
        ACTIVE_ENERGY("android.permission.health.READ_ACTIVE_CALORIES_BURNED"),
        SLEEP("android.permission.health.READ_SLEEP")
    }
    data class Request(val kind: Kind, val start: Instant, val end: Instant) {
        init { require(start < end && Duration.between(start, end) <= Duration.ofDays(30)) }
    }
    data class Stage(val start: Instant, val end: Instant, val sourceType: Int)
    sealed interface Payload {
        data class Steps(val count: Long): Payload
        /** Preserve the framework value in calories, not kcal. */
        data class Energy(val calories: Double): Payload {
            /** Decimal conversion of the retained framework number; not a new measurement. */
            val kilocalories: BigDecimal get() = BigDecimal.valueOf(calories).movePointLeft(3)
        }
        data class Sleep(val stages: List<Stage>): Payload
    }
    /** Source-reported metadata, not authenticated device identity. Null means
     * unavailable; firmware is not supplied by this framework metadata. */
    data class Provenance(val manufacturer: String?, val model: String?,
                          val deviceType: Int?, val recordingMethod: Int?)
    data class Item(val origin: String, val id: String, val clientId: String?, val clientVersion: Long,
                    val modified: Instant, val start: Instant, val end: Instant,
                    val startOffsetSeconds: Int?, val endOffsetSeconds: Int?, val payload: Payload,
                    val provenance: Provenance? = null)
    data class Page(val items: List<Item>, val nextToken: Long?)
    interface Port {
        fun permitted(kind: Kind): Boolean
        fun page(request: Request, token: Long?): Page
    }

    /** No partial result on failed, revoked, conflicting, or unbounded reads.
     * The composition must supply its own verified, live foreground consent
     * and real-data readiness guard. Not invoked by the existing demo UI. */
    fun read(request: Request, port: Port, authorized: () -> Boolean): List<Item> {
        val result = linkedMapOf<String, Item>()
        val seen = mutableSetOf<Long>()
        var token: Long? = null
        var receivedStages = 0
        repeat(MAX_PAGES) {
            check(authorized() && port.permitted(request.kind)) { "read-not-authorized" }
            val page = port.page(request, token)
            check(authorized() && port.permitted(request.kind)) { "read-revoked" }
            require(page.items.size <= PAGE_SIZE) { "page-bound" }
            for (item in page.items) {
                validate(request, item)
                if (item.payload is Payload.Sleep) {
                    receivedStages += item.payload.stages.size
                    require(receivedStages <= MAX_SLEEP_STAGES) { "aggregate-stage-limit" }
                }
                val frozen = if (item.payload is Payload.Sleep)
                    item.copy(payload = Payload.Sleep(item.payload.stages.toList())) else item
                val old = result.putIfAbsent(item.id, frozen)
                require(old == null || old == frozen) { "source-conflict" }
            }
            val next = page.nextToken
            if (next == null) {
                check(authorized() && port.permitted(request.kind)) { "read-revoked" }
                return result.values.toList()
            }
            require(seen.add(next)) { "page-loop" }
            token = next
        }
        error("page-limit")
    }

    private fun validate(request: Request, item: Item) {
        require(item.origin == ORIGIN && item.id.isNotBlank() && item.id.length <= 256)
        require(item.clientId == null || item.clientId.length <= 256)
        item.provenance?.let { p ->
            require(listOfNotNull(p.manufacturer, p.model).all { it.length <= 256 }) { "device-metadata-bound" }
        }
        require(item.start < item.end && item.start < request.end && item.end > request.start)
        require(listOfNotNull(item.startOffsetSeconds, item.endOffsetSeconds).all { it in -64800..64800 })
        when (val value = item.payload) {
            is Payload.Steps -> require(request.kind == Kind.STEPS && value.count >= 0)
            is Payload.Energy -> require(request.kind == Kind.ACTIVE_ENERGY && value.calories.isFinite() && value.calories >= 0)
            is Payload.Sleep -> {
                require(request.kind == Kind.SLEEP && value.stages.size <= 1000)
                require(value.stages.all { it.start < it.end && it.start >= item.start && it.end <= item.end })
                // Preserve stage codes and boundaries, even if the source's
                // classification or overlapping stages need later review.
            }
        }
    }
}
