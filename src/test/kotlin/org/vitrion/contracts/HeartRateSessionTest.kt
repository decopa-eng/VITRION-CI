package org.vitrion.contracts

import org.junit.Test

class HeartRateSessionTest {
    @Test fun eligibleAndMissingValues() {
        val s=HeartRateSession()
            .observe(HeartRateBroadcast.parse(byteArrayOf(0,60)))
            .observe(HeartRateBroadcast.parse(byteArrayOf(6,90)))
            .observe(HeartRateBroadcast.parse(byteArrayOf(4,100)))
            .observe(HeartRateBroadcast.parse(byteArrayOf(0,0)))
        check(s.coverage.packets==4 && s.eligible==2 && s.total==150L)
        check(s.minimum==60 && s.maximum==90 && s.mean==75.0)
        check(s.recent==listOf(60,90,null,null))
        check(HeartRateSession().mean==null)
    }
    @Test fun boundedGraphAndWholeSessionSummary() {
        var s=HeartRateSession()
        repeat(121) { s=s.observe(HeartRateBroadcast.parse(byteArrayOf(0,70))) }
        check(s.recent.size==120 && s.eligible==121 && s.total==8470L)
        check(s.minimum==70 && s.maximum==70 && s.mean==70.0)
        check(runCatching { HeartRateSession(coverage=HeartRateBroadcast.Coverage(packets=10000))
            .observe(HeartRateBroadcast.parse(byteArrayOf(0,70))) }.isFailure)
    }
}
