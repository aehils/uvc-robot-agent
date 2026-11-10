package com.expiation.robotagent.core
import org.junit.Assert.*
import org.junit.Test
class LocalActionsTest {
 private fun idle(charge:Boolean=false)=Sim(chargeUnlocked=charge).started().also {it.run(2500)}
 @Test fun mapReservationPreventsUvAndReleasesAfterConfirmation() {
  val s=idle();assertTrue(s.agent.beginLocalMapChange(s.now).isEmpty())
  assertTrue(s.agent.faults(s.now).contains(Fault.MAP_CHANGING))
  assertFalse(s.lamp(id="during-map").accepted)
  s.agent.finishLocalMapChange(true)
  assertFalse(s.agent.faults(s.now).contains(Fault.MAP_CHANGING))
  assertTrue(s.lamp(id="after-map").accepted)
 }
 @Test fun mapMetadataChangePreservesRoutinePoints() {
  val s=idle();val points=listOf(TaskPoint("Bed 1",1.0,2.0))
  s.agent.task.setPoints(points,"charging_pile",true)
  assertTrue(s.agent.beginLocalMapChange(s.now).isEmpty())
  s.agent.finishLocalMapChange(true,invalidatePoints=false)
  assertEquals(points,s.agent.task.points)
  assertFalse(s.agent.faults(s.now).contains(Fault.MAP_CHANGING))
  assertTrue(s.agent.beginLocalMapChange(s.now).isEmpty())
  s.agent.finishLocalMapChange(true)
  assertTrue(s.agent.task.points.isEmpty())
 }
 @Test fun mapCannotBeChangedDuringUvCountdown() {
  val s=idle();assertTrue(s.lamp().accepted)
  assertTrue(s.agent.beginLocalMapChange(s.now).isNotEmpty())
 }
 @Test fun unconfirmedMapReservationHasBoundedExpiry() {
  val s=idle();assertTrue(s.agent.beginLocalMapChange(s.now).isEmpty());s.agent.finishLocalMapChange(false)
  assertTrue(s.agent.faults(s.now).contains(Fault.MAP_CHANGING));s.run(15100)
  assertFalse(s.agent.faults(s.now).contains(Fault.MAP_CHANGING))
 }
 @Test fun localChargeHonoursExistingMovementGateAndWarning() {
  val locked=idle();assertTrue(locked.agent.requestLocalCharge(locked.now).isNotEmpty())
  val s=idle(charge=true);s.setCore(charger=0);s.run(1000)
  assertTrue(s.agent.requestLocalCharge(s.now).isEmpty());s.run(100)
  assertTrue(s.agent.charge.state is ChargeController.State.Warning)
 }
 @Test fun localRoutineLeaseBelongsToAgentAndStopStillEndsIt() {
  val s=Sim(nav=SimNav(),tasksUnlocked=true).started();s.run(2500)
  val task=DisinfectionTask("local","Ward A",listOf(TaskStop("Bed 1",1)),whenDone=WhenDone.STAY)
  s.agent.task.saveRoutine(task)
  val d=s.agent.startLocalRoutine(task.id,SimNav.TASK_POINTS,"charging_pile","local-request",s.now)
  assertTrue(d.reasons.joinToString(),d.accepted)
  s.run(12000)
  assertNotNull(s.agent.task.run);assertEquals(Agent.LOCAL_CONTROLLER,s.agent.task.controller)
  s.agent.stop("Stopped on robot",s.now);assertNull(s.agent.task.run)
 }
 @Test fun estopBlocksLocalMapAndCharge() {
  val s=idle(charge=true);s.setCore(button=0,charger=0);s.run(1000)
  assertTrue(s.agent.beginLocalMapChange(s.now).isNotEmpty())
  assertTrue(s.agent.requestLocalCharge(s.now).isNotEmpty())
 }
}
