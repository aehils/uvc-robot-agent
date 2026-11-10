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
 @Test fun cancellationIsNotTreatedAsASuccessfulSave() = runBlocking {
  assertEquals(false,awaitWifiPrompt(CompletableDeferred<Boolean>().apply {complete(false)},100))
 }
}
