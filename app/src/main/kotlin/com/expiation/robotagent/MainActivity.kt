package com.expiation.robotagent

import android.content.Intent
import android.os.Bundle
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.expiation.robotagent.core.AgentState
import com.expiation.robotagent.core.Samples
import kotlinx.coroutines.delay

/**
 * The robot's full-screen signage, with tools reached through Menu → Status.
 *
 * Preview, to check signs on the real screen with nothing switched on:
 *   adb shell am start -n com.expiation.robotagent/.MainActivity --es preview UV_ON   (any Page name, or "cycle")
 */
class MainActivity : ComponentActivity() {
    private val preview = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        startForegroundService(Intent(this, AgentService::class.java))
        preview.value = intent?.getStringExtra("preview")
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = SignColors.CalmGreen, onPrimary = SignColors.Ink, surface = SignColors.Ink, background = SignColors.Calm, onSurface = SignColors.White)) { Root(preview, onExit = ::exitToLauncher) } }
    }

    /**
     * Exit app. This app is the robot's home screen, so closing it only made Android open it again
     * as home. Exit hands over to another launcher (the stock one on the head unit) instead; the
     * agent keeps running, and the Home button brings this screen back.
     */
    private fun exitToLauncher() {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val other = packageManager.queryIntentActivities(home, 0).map { it.activityInfo }
            .firstOrNull { it.packageName != packageName && it.name != "com.android.settings.FallbackHome" }
        val next = other?.let { Intent(home).setClassName(it.packageName, it.name) }
            ?: Intent(android.provider.Settings.ACTION_SETTINGS)
        runCatching { startActivity(next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { android.util.Log.w("MainActivity", "no launcher to exit to", it); return }
        finishAndRemoveTask()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        preview.value = intent.getStringExtra("preview")
    }

    override fun onResume() {
        super.onResume()
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}

@Composable
private fun Root(preview: MutableState<String?>, onExit: () -> Unit) {
    val st by AgentHub.state.collectAsStateWithLifecycle()
    var shortcut by remember { mutableStateOf<MenuAction?>(null) }
    var engineering by remember { mutableStateOf(false) }
    var wifi by remember { mutableStateOf(false) }
    var returnToConnections by remember { mutableStateOf(false) }
    var settingsRevision by remember { mutableIntStateOf(0) }
    fun openSettings(connections:Boolean=false) {
        shortcut=null;wifi=false;returnToConnections=connections;settingsRevision++;engineering=true
    }
    // The brand group in the header: from any tools screen straight back to the home page.
    fun goHome() {
        if(wifi) AgentHub.wifiReset()
        shortcut=null;wifi=false;engineering=false;returnToConnections=false
    }
    val p = preview.value
    val publicWarning = com.expiation.robotagent.core.Signage.interruptsNavigation(st)
    // A real warning must remain visible even during setup or a sample preview.
    LaunchedEffect(publicWarning) {
        if (publicWarning) { shortcut=null; engineering = false; wifi = false; preview.value = null }
    }
    val wifiConnection by AgentHub.wifiConnection.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalWifiConnection provides wifiConnection, LocalCancelTrip provides { AgentHub.cancelStoppedTrip() },
        LocalResumeTrip provides { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AgentHub.resumeStoppedTrip() } }, LocalMenuActions provides {action->
        if(preview.value==null) {
            engineering=false;wifi=false;shortcut=null
            when(action) {
                MenuAction.PHONE->openSettings(true)
                MenuAction.WIFI->{returnToConnections=true;wifi=true}
                else->shortcut=action
            }
        }
    }) {
    when {
        publicWarning -> Signboard(st, onExit = onExit)
        shortcut!=null -> RobotToolsShell(st,onEngineering={openSettings()},onExit=onExit,onHome=::goHome) {
            QuickActionScreen(shortcut!!,onDone={shortcut=null})
        }
        wifi -> RobotToolsShell(st, onEngineering = {openSettings()}, onExit = onExit, onHome = ::goHome) {
            WifiSetupScreen(onDone = { wifi = false; engineering = true })
        }
        engineering -> RobotToolsShell(st, onEngineering = {openSettings()}, onExit = onExit, onHome = ::goHome) {
            key(settingsRevision) { Screen(onDone = { engineering = false }, onPreview = { preview.value = "cycle"; engineering = false },
                onWifi = { returnToConnections = true; wifi = true; engineering = false }, initialPage = if(returnToConnections) ToolsPage.CONNECTIONS else ToolsPage.OVERVIEW) }
        }
        p != null -> PreviewBoard(p, onEnd = { preview.value = null }, onExit = onExit)
        else -> {
            val code by AgentHub.pairCode.collectAsStateWithLifecycle()
            val expired by AgentHub.pairExpired.collectAsStateWithLifecycle()
            Signboard(st, pairCode = code, pairExpired = expired, onPairRefresh = { AgentHub.showPairCode() },
                onEngineering = {openSettings()}, onExit = onExit)
        }
    }
    }
}

@Composable
private fun RobotToolsShell(state: AgentState?, onEngineering: () -> Unit, onExit: () -> Unit, onHome: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(SignColors.Ink)) {
        CompositionLocalProvider(LocalGoHome provides onHome) { RobotStatusHeader(state, onEngineering, onExit) }
        Box(Modifier.weight(1f)) { RobotToolsViewport {content()} }
    }
}

/** Sample states drawn on the real screen. */
@Composable
private fun PreviewBoard(which: String, onEnd: () -> Unit, onExit: () -> Unit) {
    val pages = Samples.all
    var i by remember(which) { mutableIntStateOf(pages.indexOfFirst { it.first.name == which }.coerceAtLeast(0)) }
    if (which == "cycle") LaunchedEffect(Unit) { while (true) { delay(5_000); i = (i + 1) % pages.size } }
    val live by AgentHub.state.collectAsStateWithLifecycle()
    Signboard(pages[i].second, preview = true, onEndPreview = onEnd, onExit = onExit, headerState = live)
}

