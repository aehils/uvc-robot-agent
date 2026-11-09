package com.expiation.robotagent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Starts the agent on boot and after an update, but only once autostart is switched on
 * (spec section 9, stage 2). Until then a reboot gives the port back to Reeman's app,
 * so installing the agent changes nothing by itself. A boot always clears the lamp, charge and routine unlocks.
 *
 *   on:  adb -s <serial> shell run-as com.expiation.robotagent touch files/autostart
 *   off: adb -s <serial> shell run-as com.expiation.robotagent rm files/autostart
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) { Unlock.clear(context); ChargeUnlock.clear(context); TasksUnlock.clear(context) }
        if (File(context.filesDir, "autostart").exists()) {
            context.startForegroundService(Intent(context, AgentService::class.java))
        }
    }
}
