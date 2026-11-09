package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

class ChargingSignageTest {
 @Test fun lowReadingAloneDoesNotShowAReturnScreen() {
  for (charge in listOf("ok","needed","locked","failed","snoozed","warning")) {
   val state=Samples.ready.copy(battery=10,charging=false,charge=charge,chargeWhy=ChargeController.LOW)
   assertFalse(charge,Signage.isLowBatteryReturn(state))
   assertNotEquals(Page.TO_CHARGER,Signage.of(state).page)
  }
 }
 @Test fun lowReturnHasNoVisibleCountdown() {
  for(charge in listOf("going")) {
   val state=Samples.ready.copy(battery=18,charging=false,charge=charge,chargeWhy=ChargeController.LOW,chargeWarningLeftMs=8000)
   assertTrue(Signage.isLowBatteryReturn(state))
   assertEquals("BATTERY LOW",Signage.of(state).title)
   assertNull(Signage.of(state).big)
   assertNull(Signage.of(state).signalWord)
  }
 }
 @Test fun explicitTripReasonWinsOverTheBatteryReadingOrOldText() {
  val state=Samples.ready.copy(battery=10,charging=false,charge="going",chargeWhy="Routine finished",chargeReason="Battery low: going to charge")
  assertFalse(Signage.isLowBatteryReturn(state))
  assertEquals("GOING TO CHARGE",Signage.of(state).title)
 }
 @Test fun snapshotKeepsTheReasonAfterTheWarning() {
  for((battery,request,expected) in listOf(Triple(18,null,ChargeController.LOW),Triple(80,"Routine finished","Routine finished"))) {
   val t=Tuning(chargeIdleMs=1000,chargeWarningMs=500,chargeStartMs=10000)
   val sim=Sim(t,chargeUnlocked=true).started()
   sim.setCore(battery=battery,charger=0);sim.x+=4;sim.run(1500)
   if(request!=null)sim.agent.charge.request(request,null,sim.now)
   sim.run(2000)
   assertTrue(sim.agent.charge.state.toString(),sim.agent.charge.state is ChargeController.State.Going)
   assertEquals(expected,sim.agent.snapshot(sim.now,0).chargeWhy)
  }
 }
}
