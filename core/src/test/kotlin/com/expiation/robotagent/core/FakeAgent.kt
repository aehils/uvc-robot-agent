package com.expiation.robotagent.core

/**
 * Dry runs of tools/agent.sh without the robot: the real core logic and HTTP server,
 * fed by [Sim] in real time. Not a robot simulation; enough to exercise the script.
 *
 *   ./gradlew -q :core:fakeAgent        then   AGENT_NO_ADB=1 tools/agent.sh watch
 */
fun main() {
    val s = Sim().started()
    s.agent.setSensorManual(true, s.now); s.boardAnswersSensor()
    val lock = Any()
    val api = Api({ block -> synchronized(lock) { block(s.agent) } }, { synchronized(lock) { s.now } }, { System.currentTimeMillis() }, "fake")
    MiniHttp(8765, api).start()
    println("fake agent on :8765")
    while (true) {
        Thread.sleep(100)
        synchronized(lock) { s.run(100) }
    }
}
