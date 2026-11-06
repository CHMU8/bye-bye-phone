package com.chmu.byephone.core
import org.junit.jupiter.api.Test
import kotlin.test.*
class UsageMeterTest {
    @Test fun selectedAppsShareQuotaAndLocksPause() {
        val initial=UsageCursor("b",1000,1000,null,true,true,0)
        val events=listOf(UsageSignal(1000,"RESUMED","game.a"),UsageSignal(601000,"RESUMED","game.b"),UsageSignal(1201000,"LOCKED"),UsageSignal(1201000,"SCREEN_OFF"))
        val result=UsageMeter.advance(initial,ClockMark(4801000,4801000,"b"),events,setOf("game.a","game.b"))
        assertEquals(1200000,result.usedMs)
    }
    @Test fun repeatedEventsAndOverlappingPollsAreNotDoubleCounted() {
        val event=UsageSignal(1000,"RESUMED","game.a")
        val first=UsageMeter.advance(UsageCursor("b",1000,1000,null,true,true,0),ClockMark(3000,3000,"b"),listOf(event,event),setOf("game.a"))
        val second=UsageMeter.advance(first,ClockMark(5000,5000,"b"),listOf(event,event,UsageSignal(4000,"PAUSED","game.a")),setOf("game.a"))
        assertEquals(3000,second.usedMs)
    }
    @Test fun essentialAppsAndScreenOffDoNotConsume() {
        val initial=UsageCursor("b",1000,1000,"dialer",true,true,300000)
        val next=UsageMeter.advance(initial,ClockMark(4000,4000,"b"),listOf(UsageSignal(2000,"SCREEN_OFF"),UsageSignal(3000,"RESUMED","game")),setOf("game"))
        assertEquals(300000,next.usedMs)
    }
    @Test fun clockJumpsRebootAndUnboundedGapsNeedRecovery() {
        val cursor=UsageCursor("b",1000,1000,"game",true,true,1000)
        assertEquals("CLOCK_UNTRUSTED",assertFailsWith<GuardFailure>{UsageMeter.advance(cursor,ClockMark(3601000,2000,"b"),emptyList(),setOf("game"))}.code)
        assertEquals("CLOCK_UNTRUSTED",assertFailsWith<GuardFailure>{UsageMeter.advance(cursor,ClockMark(2000,2000,"new"),emptyList(),setOf("game"))}.code)
        assertEquals("POLICY_RECOVERY_REQUIRED",assertFailsWith<GuardFailure>{UsageMeter.advance(cursor,ClockMark(30000000,30000000,"b"),emptyList(),setOf("game"))}.code)
    }
}
