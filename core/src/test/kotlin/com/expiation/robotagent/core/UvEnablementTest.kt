package com.expiation.robotagent.core
import org.junit.Assert.*
import org.junit.Test
class UvEnablementTest {
 @Test fun freshAgentDoesNotRequireDevelopmentUnlock() {
  repeat(2) {
   val agent=Agent(wire=Wire {})
   assertTrue(agent.lampsUnlocked)
   agent.start(1000)
   agent.tick(1100)
   assertFalse(agent.faults(1100).contains(Fault.LOCKED))
   assertTrue(agent.faults(1100).contains(Fault.NO_CORE_DATA))
  }
 }
 @Test fun estopStillBlocksEvenWithoutDevelopmentGate() {
  val sim=Sim().started();sim.setCore(button=0);sim.run(1000)
  val result=sim.lamp()
  assertFalse(result.accepted)
  assertTrue(result.reasons.contains(Fault.ESTOP.text))
 }
}
