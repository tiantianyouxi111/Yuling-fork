// Internal frame-pacing sampler for the full diagnostic log: per-second fps, jank share and worst frame.
// Runs only while the UI is in the foreground; there is no separate user-facing performance log.
package top.izuna.yuling

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Choreographer
import android.view.Display
import java.util.Locale

/** Context.getDisplay() 是 API 30 才有的；minSdk 26 的老机型改走 DisplayManager。 */
private fun displayRefreshRate(context: Context): Float {
    val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.display
    } else {
        context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    }
    return display?.refreshRate ?: 0f
}

internal object FramePacing {
    private val lock = Any()
    private val ticker = Choreographer.FrameCallback { frameTimeNanos -> onFrame(frameTimeNanos) }

    private var running = false
    private var targetNs = 16_666_667L
    private var lastNs = 0L
    private var startedAt = 0L

    private var secondStart = 0L
    private var secondFrames = 0
    private var secondJanks = 0
    private var secondWorstNs = 0L

    private var lastFps = 0f
    private var lastJank = 0f
    private var lastWorstMs = 0f

    /** 主线程调用（Activity.onResume）。重复调用安全。 */
    fun start(context: Context) {
        val rate = displayRefreshRate(context).takeIf { it > 1f } ?: 60f
        synchronized(lock) {
            if (running) return
            targetNs = (1_000_000_000f / rate).toLong().coerceAtLeast(4_000_000L)
            running = true
            lastNs = 0L
            secondFrames = 0
            secondJanks = 0
            secondWorstNs = 0L
            lastFps = 0f
            lastJank = 0f
            lastWorstMs = 0f
            startedAt = System.nanoTime()
            secondStart = startedAt
        }
        DiagLog.i("FoliaPerf", String.format(Locale.US, "帧率采样开始 · 目标 %.0f 帧", 1_000_000_000f / targetNs))
        Choreographer.getInstance().postFrameCallback(ticker)
    }

    /** 主线程调用（Activity.onPause）；后台不采样，避免无意义唤醒。 */
    fun stop() {
        val wasRunning = synchronized(lock) {
            val was = running
            running = false
            was
        }
        if (wasRunning) {
            runCatching { Choreographer.getInstance().removeFrameCallback(ticker) }
        }
    }

    private fun onFrame(frameTimeNanos: Long) {
        var again = false
        var sample: String? = null
        synchronized(lock) {
            if (!running) return
            if (lastNs != 0L) {
                val delta = (frameTimeNanos - lastNs).coerceAtLeast(0L)
                secondFrames += 1
                if (delta > targetNs * 1.35) secondJanks += 1
                if (delta > secondWorstNs) secondWorstNs = delta
            }
            lastNs = frameTimeNanos
            val now = System.nanoTime()
            if (now - secondStart >= 1_000_000_000L) {
                val span = (now - secondStart) / 1e9f
                val sampledFrames = secondFrames
                lastFps = sampledFrames / span.coerceAtLeast(0.001f)
                lastJank = if (sampledFrames > 0) secondJanks * 100f / sampledFrames else 0f
                lastWorstMs = secondWorstNs / 1e6f
                sample = String.format(
                    Locale.US,
                    "帧率采样: %.1f fps · 掉帧 %.1f%% · 最长 %.0f ms · %d 帧/%.1fs",
                    lastFps, lastJank, lastWorstMs, sampledFrames, span,
                )
                secondFrames = 0
                secondJanks = 0
                secondWorstNs = 0L
                secondStart = now
            }
            again = running
        }
        sample?.let { DiagLog.i("FoliaPerf", it) }
        if (again) Choreographer.getInstance().postFrameCallback(ticker)
    }

    /** 导出头部/设置页用的一行实时摘要。 */
    fun summary(): String = synchronized(lock) {
        if (!running) return "未采样（仅前台运行时采样）"
        if (lastFps <= 0f && secondFrames == 0) return "采样中…"
        String.format(Locale.US, "当前 %.1f fps · 掉帧 %.1f%% · 最长 %.0f ms", lastFps, lastJank, lastWorstMs)
    }
}
