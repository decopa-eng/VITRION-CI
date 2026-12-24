package org.vitrion.contracts

import java.time.Instant
import org.junit.Test
import org.vitrion.contracts.HealthConnectSourceReader as Reader

class AlternativeAcquisitionTest {
    private val start = Instant.parse("2026-01-01T00:00:00Z")
    private val request = Reader.Request(Reader.Kind.STEPS, start, start.plusSeconds(3600))
    private val row = Reader.Item(Reader.ORIGIN, "fixture", null, 1, start, start, start.plusSeconds(60),
        10800, 10800, Reader.Payload.Steps(42))
    private class Fixture(val pages: List<Reader.Page>): Reader.Port {
        var calls = 0
        var allow = true
        val tokens = mutableListOf<Long?>()
        override fun permitted(kind: Reader.Kind) = allow
        override fun page(request: Reader.Request, token: Long?): Reader.Page {
            tokens.add(token)
            return pages[calls++]
        }
    }

    @Test fun exactReplayAcrossPagesAndOpaqueToken() {
        val p = Fixture(listOf(Reader.Page(listOf(row), 42), Reader.Page(listOf(row, row.copy(id="other")), null)))
        check(Reader.read(request, p) { true } == listOf(row, row.copy(id="other")))
        check(p.tokens == listOf(null, 42L))
    }

    @Test fun revocationAndDenialDoNotReturnPartialData() {
        val p = Fixture(listOf(Reader.Page(listOf(row), null)))
        check(runCatching { Reader.read(request, p) { false } }.isFailure && p.calls == 0)
        check(runCatching { Reader.read(request, p) { p.calls == 0 } }.isFailure && p.calls == 1)
        p.allow = false
        check(runCatching { Reader.read(request, p) { true } }.isFailure && p.calls == 1)
    }

    @Test fun wrongOriginConflictsOversizeAndTokenLoopDenied() {
        val other = row.copy(origin="com.example.other")
        val conflict = row.copy(payload=Reader.Payload.Steps(99))
        for (pages in listOf(listOf(Reader.Page(listOf(other), null)),
                listOf(Reader.Page(listOf(row, conflict), null)),
                listOf(Reader.Page(List(101) { row }, null)),
                listOf(Reader.Page(listOf(row), 3), Reader.Page(emptyList(), 3)),
                List(20) { Reader.Page(emptyList(), it.toLong()) })) {
            check(runCatching { Reader.read(request, Fixture(pages)) { true } }.isFailure)
        }
    }

    @Test fun sourceEnergyAndSleepNotReinterpreted() {
        val energy = row.copy(payload=Reader.Payload.Energy(125.0))
        val p = Fixture(listOf(Reader.Page(listOf(energy), null)))
        check(Reader.read(request.copy(kind=Reader.Kind.ACTIVE_ENERGY), p) { true }.single() == energy)
        val sleep = row.copy(payload=Reader.Payload.Sleep(listOf(Reader.Stage(start,start.plusSeconds(60),91))))
        check(Reader.read(request.copy(kind=Reader.Kind.SLEEP), Fixture(listOf(Reader.Page(listOf(sleep),null)))) { true }.single() == sleep)
        check(runCatching { Reader.read(request, Fixture(listOf(Reader.Page(listOf(sleep),null)))) { true } }.isFailure)
        check(Reader.read(request, Fixture(listOf(Reader.Page(emptyList(),null)))) { true }.isEmpty())
    }

    @Test fun provenanceAndDecimalEnergyRemainSourceReported() {
        val p = Reader.Provenance("fixture-maker", "fixture-model", 0, 3)
        val energy = row.copy(payload=Reader.Payload.Energy(123456.125), provenance=p,
            startOffsetSeconds=10800, endOffsetSeconds=null)
        val req=request.copy(kind=Reader.Kind.ACTIVE_ENERGY)
        val result=Reader.read(req, Fixture(listOf(Reader.Page(listOf(energy),null)))) { true }.single()
        check(result==energy && result.provenance==p && result.endOffsetSeconds==null)
        val value=result.payload as Reader.Payload.Energy
        check(value.calories==123456.125 && value.kilocalories.toPlainString()=="123.456125")
        val conflicting=energy.copy(provenance=p.copy(recordingMethod=2))
        check(runCatching { Reader.read(req,Fixture(listOf(Reader.Page(listOf(energy,conflicting),null)))) { true } }.isFailure)
        val oversized=energy.copy(provenance=p.copy(model="x".repeat(257)))
        check(runCatching { Reader.read(req,Fixture(listOf(Reader.Page(listOf(oversized),null)))) { true } }.isFailure)
    }

    @Test fun aggregateSleepStageLimitDeniesWholeRead() {
        val stage=Reader.Stage(start,start.plusSeconds(1),91)
        val payload=Reader.Payload.Sleep(List(1000) { stage })
        val req=request.copy(kind=Reader.Kind.SLEEP)
        val batch=List(10) { row.copy(id="fixture-"+it,payload=payload) }
        check(Reader.read(req,Fixture(listOf(Reader.Page(batch,null)))) { true }.size==10)
        val next=Fixture(listOf(Reader.Page(batch,1L),Reader.Page(listOf(row.copy(id="extra",payload=payload)),null)))
        val result=runCatching { Reader.read(req,next) { true } }
        check(result.exceptionOrNull()?.message=="aggregate-stage-limit" && next.calls==2)
        // Replayed pages also consume the resource budget.
        val replay=Fixture(listOf(Reader.Page(batch,1L),Reader.Page(listOf(batch.first()),null)))
        check(runCatching { Reader.read(req,replay) { true } }.exceptionOrNull()?.message=="aggregate-stage-limit")
    }

    @Test fun discoveryHintsNeverReplaceConnectabilityOrServiceVerification() {
        val candidate = HeartRateBroadcast::discoveryCandidate
        check(candidate(true, true, null, null))
        check(candidate(true, false, "HUAWEI WATCH FIT", null))
        check(candidate(true, false, null, "NKI-B29"))
        check(!candidate(true, false, "Unrelated device", null))
        check(!candidate(true, false, null, null))
        check(!candidate(false, true, "HUAWEI", null))
    }

    @Test fun standardHeartRateFlagsAndExactRrUnits() {
        val basic = HeartRateBroadcast.parse(byteArrayOf(0,72))
        check(basic.bpm==72 && basic.contact==HeartRateBroadcast.Contact.NOT_SUPPORTED && basic.rrTicks.isEmpty() && basic.energyKJ==null)
        val extended = HeartRateBroadcast.parse(byteArrayOf(31,44,1,5,0,0,4,0,2))
        check(extended.bpm==300 && extended.contact==HeartRateBroadcast.Contact.DETECTED && extended.energyKJ==5)
        check(extended.rrTicks==listOf(1024,512) && extended.rrMilliseconds==listOf(1000.0,500.0))
        check(HeartRateBroadcast.parse(byteArrayOf(4,70)).contact==HeartRateBroadcast.Contact.NOT_DETECTED)
    }

    @Test fun malformedHeartRateFramesRejected() {
        for (frame in listOf(byteArrayOf(),byteArrayOf(1,70),byteArrayOf(8,70,1),
                byteArrayOf(16,70),byteArrayOf(16,70,1),byteArrayOf(0,70,1),byteArrayOf(32,70))) {
            check(runCatching { HeartRateBroadcast.parse(frame) }.isFailure)
        }
    }

    @Test fun previewCountsOptionalFieldsWithoutAssumingEveryPacketContainsThem() {
        val simple = HeartRateBroadcast.parse(byteArrayOf(0,72))
        val extended = HeartRateBroadcast.parse(byteArrayOf(30,72,0,0,0,4))
        val empty = HeartRateBroadcast.Coverage()
        val seen = empty.observe(simple).observe(extended).observe(simple)
        check(empty.packets == 0)
        check(seen == HeartRateBroadcast.Coverage(3,1,1,1))
        check(extended.energyKJ == 0 && extended.rrTicks == listOf(1024))
        check(runCatching { HeartRateBroadcast.Coverage(packets=10000).observe(simple) }.isFailure)
    }
}
