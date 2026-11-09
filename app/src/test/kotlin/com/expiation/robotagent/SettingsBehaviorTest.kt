package com.expiation.robotagent
import com.expiation.robotagent.core.*
import org.junit.Test
import org.junit.Assert.*
class SettingsBehaviorTest {
 private val head=WifiSetup.Head(true,"Joined","Robot network","192.168.50.10")
 @Test fun onlyVerifiedCleanConnectionsShowSuccess() {
  val good=WifiSetup.Report("Robot network",head,true,"Joined","Robot network","192.168.50.11",true)
  assertTrue(wifiOutcome(WifiSetup.State.Done(good)).good)
  for(report in listOf(good.copy(sameNetwork=null),good.copy(sameNetwork=false),good.copy(note="Different subnets"),good.copy(navOk=false),good.copy(head=head.copy(ok=false)))) {
   val result=wifiOutcome(WifiSetup.State.Done(report));assertFalse(result.good);assertTrue(result.warning)
  }
 }
 @Test fun joiningIsNeverPresentedAsSuccess() {
  for(state in listOf(WifiSetup.State.HeadJoining("Robot network",0),WifiSetup.State.NavJoining("Robot network",0,head),WifiSetup.State.Checking("Robot network",0,head,0))) {
   assertFalse(wifiOutcome(state).good);assertFalse(wifiOutcome(state).warning)
  }
 }
 @Test fun logDirectionsAndOrderAreCorrect() {
  val received=LogLine(1,false,"in","core");val sent=LogLine(2,true,"out","sent")
  assertEquals(listOf(sent,received),filteredLog(listOf(received,sent),0))
  assertEquals(listOf(received),filteredLog(listOf(received,sent),1))
  assertEquals(listOf(sent),filteredLog(listOf(received,sent),2))
 }
 @Test fun futureFaultCodesRemainReadable() {assertEquals("future fault",faultText("FUTURE_FAULT"))}
}
