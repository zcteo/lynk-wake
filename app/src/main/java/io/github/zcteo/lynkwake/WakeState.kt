package io.github.zcteo.lynkwake

object WakeState {
    @Volatile var running: Boolean = false
    @Volatile var scanning: Boolean = false
    @Volatile var status: String = "未启动"
    @Volatile var lastSeenAt: Long = 0L
    @Volatile var lastRssi: Int = 0
    @Volatile var lastWakeAt: Long = 0L
    @Volatile var lastWakeResult: String = ""
    @Volatile var lastWakeSuccess: Boolean? = null
}
