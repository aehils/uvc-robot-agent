package com.expiation.robotagent.core
import org.junit.Assert.*
import org.junit.Test
class UvEnablementTest {
 @Test fun freshAgentDoesNotRequireDevelopmentUnlock() {
  repeat(2) {
   val agent=Agent(wire=Wire {})
   agent.start(1000)
   agent.tick(1100)
   assertTrue(agent.faults(1100).contains(Fault.NO_CORE_DATA))
   // The lamp lock is gone; the contract's fields stay, always true.
   val lamp=(Json.parseOrNull(agent.snapshot(1100,0).toJson()) as Map<*,*>)["lamp"] as Map<*,*>
   assertEquals(true,lamp["unlocked"])
  }
 }
 @Test fun estopStillBlocksEvenWithoutDevelopmentGate() {
  val sim=Sim().started();sim.setCore(button=0);sim.run(1000)
  val result=sim.lamp()
  assertFalse(result.accepted)
  assertTrue(result.reasons.contains(Fault.ESTOP.text))
 }
}
