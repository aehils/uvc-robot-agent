package com.expiation.robotagent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WifiPromptTest {
 @Test fun missingAndroidResultTimesOutAndDoesNotPreventANewAttempt() = runBlocking {
  val missing=CompletableDeferred<Boolean>()
  assertNull(awaitWifiPrompt(missing,10))
  val retry=CompletableDeferred<Boolean>().apply {complete(true)}
  assertEquals(true,awaitWifiPrompt(retry,100))
  assertFalse(missing.isCompleted)
 }
 /** 2026-11-10 on site: start() says null for "started", and that null was read as "no answer". */
 @Test fun aStartedSetupIsNotMistakenForNoAnswer() {
  assertNull(wifiStartProblem(WifiStart(null)))
  assertEquals("Not while a UV run is going",wifiStartProblem(WifiStart("Not while a UV run is going")))
  assertNotNull(wifiStartProblem(null))
 }
 @Test fun cancellationIsNotTreatedAsASuccessfulSave() = runBlocking {
  assertEquals(false,awaitWifiPrompt(CompletableDeferred<Boolean>().apply {complete(false)},100))
 }
}
