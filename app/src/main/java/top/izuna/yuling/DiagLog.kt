// Settings -> About -> Diagnostics: app-wide error log (Kotlin + Rust), device header and playback source.
package top.izuna.yuling

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.PlaybackIssue
import top.izuna.yuling.bridge.PlaybackSnapshot
import top.izuna.yuling.bridge.TransportState
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale

/**
 * 全量诊断日志：开关由 Rust 桥持久化，App 侧日志写到 cache/logs/folia-app.log，
 * 与 Rust 的 folia-diagnostics.log 一起导出。关闭开关时不写文件，只保留 logcat 与内存
 * 环形缓冲（最近事件）；因此“先出问题、后开日志”也能导出开启前的最后一段上下文。
 */
object DiagLog {
    private const val PREFS = "diagnostic_meta"
    private const val KEY_LAST_SOURCE = "last_playback_source"
    private const val KEY_LAST_SOURCE_AT = "last_playback_at"
    private const val KEY_LAST_SEARCH = "last_search"
    private const val KEY_LAST_SEARCH_AT = "last_search_at"
    private const val APP_LOG = "folia-app.log"
    private const val APP_PREV_LOG = "folia-app.prev.log"
    private const val RUST_LOG = "folia-diagnostics.log"
    private const val RUST_PREV_LOG = "folia-diagnostics.prev.log"
    private const val MAX_APP_LOG_BYTES = 2L * 1024L * 1024L
    private const val MAX_RECENT_LINES = 400

    private val lineTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault())
    private val summaryTime = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())
    private val secretPattern = Regex("""(?i)(cookie|sessionid|authorization|password|token|music_u)\s*[:=]\s*([^\s;&"']+)""")
    private val lock = Any()

    @Volatile private var appContext: Context? = null
    @Volatile private var bridge: FoliaBridge? = null
    @Volatile private var enabledCache = false
    @Volatile private var kotlinLines = 0L
    @Volatile private var kotlinBytes = 0L
    @Volatile private var lastPlaybackKey: String? = null
    @Volatile private var lastPlaybackSource = ""
    @Volatile private var lastPlaybackAt = 0L
    @Volatile private var lastSearch = ""
    @Volatile private var lastSearchAt = 0L
    @Volatile private var lastState: TransportState? = null
    @Volatile private var lastLoading: Boolean? = null
    @Volatile private var lastIssue: PlaybackIssue? = null
    private val recent = ArrayDeque<String>()

    data class Stats(val enabled: Boolean, val lineCount: Long, val sizeBytes: Long)

    /** FoliaApp.onCreate 中、bridge 初始化后调用一次。 */
    fun install(app: FoliaApp) {
        val ctx = app.applicationContext
        appContext = ctx
        bridge = app.bridge
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        lastPlaybackSource = prefs.getString(KEY_LAST_SOURCE, "").orEmpty()
        lastPlaybackAt = prefs.getLong(KEY_LAST_SOURCE_AT, 0L)
        lastSearch = prefs.getString(KEY_LAST_SEARCH, "").orEmpty()
        lastSearchAt = prefs.getLong(KEY_LAST_SEARCH_AT, 0L)
        enabledCache = runCatching { app.bridge.diagnosticLogStats().enabled }.getOrDefault(false)
        synchronized(lock) { scanExistingLocked(ctx) }
    }

    fun isEnabled(): Boolean = enabledCache

    fun stats(): Stats {
        val rust = bridge?.let { runCatching { it.diagnosticLogStats() }.getOrNull() }
        if (rust != null) enabledCache = rust.enabled
        val rustLines = rust?.lineCount?.toLong() ?: 0L
        val rustBytes = rust?.sizeBytes?.toLong() ?: 0L
        return Stats(
            enabled = rust?.enabled ?: enabledCache,
            lineCount = rustLines + kotlinLines,
            sizeBytes = rustBytes + kotlinBytes,
        )
    }

    fun setEnabled(enabled: Boolean) {
        val b = bridge ?: return
        if (!enabled) {
            i("FoliaDiag", "全量诊断日志已关闭")
            runCatching { b.setDiagnosticLogging(false) }
            enabledCache = false
            return
        }
        runCatching { b.setDiagnosticLogging(true) }
        enabledCache = true
        i("FoliaDiag", "全量诊断日志已开启 · 版本 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appContext?.let { ctx ->
            i("FoliaDiag", "设备信息:\n${deviceHeader(ctx)}")
            i("FoliaDiag", "当前状态:\n${currentStateSummary(ctx)}")
        }
    }

    /** 冷启动时记录启动信息；开关关闭也会进入内存环形缓冲，供随后导出的日志带回。 */
    fun logAppStarted() {
        val ctx = appContext ?: return
        i("FoliaApp", "App 启动 · ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        if (enabledCache) i("FoliaDiag", "设备信息:\n${deviceHeader(ctx)}")
    }

    fun logCrash(threadName: String, error: Throwable) {
        e("FoliaCrash", "JVM 未捕获异常 · thread=$threadName", error)
    }

    @JvmStatic fun v(tag: String, msg: String) {
        Log.v(tag, msg); append("V", tag, msg, null)
    }

    @JvmStatic fun d(tag: String, msg: String) {
        Log.d(tag, msg); append("D", tag, msg, null)
    }

    @JvmStatic fun i(tag: String, msg: String) {
        Log.i(tag, msg); append("I", tag, msg, null)
    }

    @JvmStatic fun w(tag: String, msg: String) {
        Log.w(tag, msg); append("W", tag, msg, null)
    }

    @JvmStatic fun w(tag: String, msg: String, tr: Throwable?) {
        if (tr == null) Log.w(tag, msg) else Log.w(tag, msg, tr)
        append("W", tag, msg, tr)
    }

    @JvmStatic fun e(tag: String, msg: String) {
        Log.e(tag, msg); append("E", tag, msg, null)
    }

    @JvmStatic fun e(tag: String, msg: String, tr: Throwable?) {
        if (tr == null) Log.e(tag, msg) else Log.e(tag, msg, tr)
        append("E", tag, msg, tr)
    }

    private fun append(level: String, tag: String, msg: String, tr: Throwable?) {
        val ctx = appContext ?: return
        val body = buildString {
            append(msg)
            if (tr != null) {
                val stack = Log.getStackTraceString(tr).trimEnd()
                if (stack.isNotBlank()) {
                    append('\n')
                    append(stack)
                }
            }
        }
        val cleaned = redact(body)
        val line = "${lineTime.format(Instant.ofEpochMilli(System.currentTimeMillis()))} $level/$tag: $cleaned\n"
        synchronized(lock) {
            // Always keep the last few hundred events in memory, even while file logging is off.
            for (part in line.lineSequence()) pushRecentLocked(part)
            if (!enabledCache) return
            appendLocked(ctx, line)
        }
    }

    private fun appendLocked(ctx: Context, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val dir = File(ctx.cacheDir, "logs").apply { mkdirs() }
        val active = File(dir, APP_LOG)
        val prev = File(dir, APP_PREV_LOG)
        if (active.length() + bytes.size > MAX_APP_LOG_BYTES) {
            prev.delete()
            if (active.isFile) active.renameTo(prev)
            scanExistingLocked(ctx)
        }
        val ok = runCatching { FileOutputStream(active, true).use { it.write(bytes) } }.isSuccess
        if (!ok) return
        kotlinLines += text.count { it == '\n' }.coerceAtLeast(1).toLong()
        kotlinBytes += bytes.size.toLong()
    }

    private fun scanExistingLocked(ctx: Context) {
        val dir = File(ctx.cacheDir, "logs")
        var lines = 0L
        var bytes = 0L
        for (name in listOf(APP_PREV_LOG, APP_LOG)) {
            val file = File(dir, name)
            if (!file.isFile) continue
            val data = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
            bytes += file.length()
            for (line in data.lineSequence()) {
                if (line.isNotBlank()) {
                    lines += 1L
                    pushRecentLocked(line)
                }
            }
        }
        kotlinLines = lines
        kotlinBytes = bytes
    }

    private fun pushRecentLocked(line: String) {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return
        if (recent.size >= MAX_RECENT_LINES) recent.removeFirst()
        recent.addLast(trimmed)
    }

    // ---- Playback source tracking -------------------------------------------------

    /** 在 FoliaPlayer.refresh 的每次快照回调里调用；只在曲目/来源/播放状态变化时写日志。 */
    @JvmStatic fun recordPlayback(ctx: Context, s: PlaybackSnapshot) {
        if (s.trackId == 0L && s.title.isBlank() && s.path.isBlank()) return
        val key = "${s.trackId}|${s.provider}|${s.onlineId}|${s.path}"
        if (key != lastPlaybackKey) {
            val src = classify(s)
            lastPlaybackKey = key
            lastPlaybackSource = src.label
            lastPlaybackAt = System.currentTimeMillis()
            runCatching {
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_LAST_SOURCE, src.label)
                    .putLong(KEY_LAST_SOURCE_AT, lastPlaybackAt)
                    .apply()
            }
            lastState = null
            lastLoading = null
            lastIssue = null
            if (enabledCache) {
                val detail = buildString {
                    append("播放来源: ").append(src.label)
                    append(" | mode=").append(src.mode)
                    if (s.provider.isNotBlank()) append(" | provider=").append(s.provider)
                    if (s.onlineId.isNotBlank()) append(" | onlineId=").append(s.onlineId)
                    append(" | queue=").append(s.queueIndex + 1).append('/').append(s.queueLength)
                    append(" | track=").append(s.title)
                    if (s.artist.isNotBlank()) append(" - ").append(s.artist)
                    append(" | duration=").append(String.format(Locale.US, "%.1f", s.durationSeconds)).append("s")
                    if (s.path.isNotBlank()) append(" | path=").append(s.path)
                }
                i("FoliaPlayback", detail)
            }
        }
        val stateChanged = s.state != lastState || s.loading != lastLoading || s.issue != lastIssue
        if (stateChanged) {
            val previous = lastState
            val hadIssue = lastIssue
            lastState = s.state
            lastLoading = s.loading
            lastIssue = s.issue
            if (enabledCache) {
                val detail = buildString {
                    append("播放状态: ").append(previous?.name ?: "-").append(" -> ").append(s.state.name)
                    append(" | loading=").append(s.loading)
                    append(" | issue=").append(s.issue?.name ?: "none")
                    append(" | source=").append(lastPlaybackSource)
                    append(" | pos=").append(String.format(Locale.US, "%.1f", s.positionSeconds)).append("s")
                    append(" | total=").append(String.format(Locale.US, "%.1f", s.durationSeconds)).append("s")
                    append(" | title=").append(s.title)
                }
                when {
                    s.issue != null && s.issue != hadIssue -> w("FoliaPlayback", detail)
                    s.state == TransportState.FAILED -> e("FoliaPlayback", detail)
                    else -> i("FoliaPlayback", detail)
                }
            }
        }
    }

    private data class SourceInfo(val mode: String, val label: String)

    private fun classify(s: PlaybackSnapshot): SourceInfo {
        val hasPlatform = s.provider.isNotBlank() && s.onlineId.isNotBlank()
        val localFile = s.path.isNotBlank() && runCatching { File(s.path).isFile }.getOrDefault(false)
        val provider = platformName(s.provider)
        return when {
            hasPlatform && localFile -> SourceInfo("platform_cache", "平台播放（已缓存到本地） · $provider")
            hasPlatform -> SourceInfo("platform_online", "平台播放（在线） · $provider")
            localFile -> SourceInfo("local", "本地播放")
            else -> SourceInfo("unknown", "未知来源（缺少本地文件与平台 ID）")
        }
    }

    private fun platformName(provider: String): String = when (provider.lowercase(Locale.US)) {
        "netease" -> "网易云音乐"
        "qq" -> "QQ音乐"
        "kugou" -> "酷狗音乐"
        "local" -> "本地"
        else -> provider.ifBlank { "未知平台" }
    }

    fun lastPlaybackSummary(ctx: Context): String {
        if (lastPlaybackSource.isBlank()) {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            lastPlaybackSource = prefs.getString(KEY_LAST_SOURCE, "").orEmpty()
            lastPlaybackAt = prefs.getLong(KEY_LAST_SOURCE_AT, 0L)
        }
        if (lastPlaybackSource.isBlank()) return "尚未记录（播放任意歌曲后自动记录）"
        return if (lastPlaybackAt > 0L) {
            "$lastPlaybackSource · ${summaryTime.format(Instant.ofEpochMilli(lastPlaybackAt))}"
        } else lastPlaybackSource
    }

    // ---- Device info --------------------------------------------------------------

    private fun appVersion(ctx: Context): Pair<String, Long> {
        val pkg = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        val name = pkg?.versionName ?: BuildConfig.VERSION_NAME
        val code = if (Build.VERSION.SDK_INT >= 28) {
            pkg?.longVersionCode ?: BuildConfig.VERSION_CODE.toLong()
        } else {
            @Suppress("DEPRECATION")
            pkg?.versionCode?.toLong() ?: BuildConfig.VERSION_CODE.toLong()
        }
        return name to code
    }

    fun deviceSummary(ctx: Context): String {
        val (versionName, versionCode) = appVersion(ctx)
        val manufacturer = Build.MANUFACTURER.trim().ifBlank { Build.BRAND }
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
        return "$manufacturer ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · folia-xinxin $versionName ($versionCode) · $abi"
    }

    fun deviceHeader(ctx: Context): String {
        val (versionName, versionCode) = appVersion(ctx)
        val dm = ctx.resources.displayMetrics
        val mem = ActivityManager.MemoryInfo()
        runCatching { (ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(mem) }
        val profile = runCatching { FoliaApp.from(ctx).displaySettings.deviceProfile.ifBlank { "auto" } }.getOrDefault("auto")
        return buildString {
            appendLine("app=folia-xinxin $versionName ($versionCode)")
            appendLine("package=${ctx.packageName}")
            appendLine("device=${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("brand=${Build.BRAND}")
            appendLine("hardware=${Build.HARDWARE}")
            appendLine("android=${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("build_id=${Build.ID}")
            appendLine("security_patch=${Build.VERSION.SECURITY_PATCH}")
            appendLine("abis=${Build.SUPPORTED_ABIS.joinToString(",")}")
            appendLine("locale=${Locale.getDefault().toLanguageTag()}")
            appendLine("screen=${dm.widthPixels}x${dm.heightPixels} @ ${dm.densityDpi}dpi")
            if (mem.totalMem > 0L) appendLine("ram=${String.format(Locale.US, "%.1f", mem.totalMem / 1073741824.0)}GB")
            appendLine("device_profile=$profile")
            append("last_playback=${lastPlaybackSummary(ctx)}")
        }
    }

    // ---- Export / clear -----------------------------------------------------------

    fun export(ctx: Context): File? = runCatching {
        val dir = File(ctx.cacheDir, "logs").apply { mkdirs() }
        dir.listFiles()?.filter { it.name.startsWith("folia-log-") }?.forEach { it.delete() }
        val stamp = System.currentTimeMillis() / 1000L
        val out = File(dir, "folia-log-$stamp.txt")
        val appLog = readLogPair(dir, APP_PREV_LOG, APP_LOG)
        val rustLog = readLogPair(dir, RUST_PREV_LOG, RUST_LOG)
        val text = buildString {
            appendLine("=== folia-xinxin 全量诊断日志 ===")
            appendLine(deviceHeader(ctx))
            appendLine("exported_at=${lineTime.format(Instant.ofEpochMilli(System.currentTimeMillis()))} (unix=$stamp)")
            appendLine("====================================================")
            appendLine()
            appendLine("=== 当前状态（导出时，不受日志开关影响） ===")
            appendLine(currentStateSummary(ctx))
            appendLine()
            appendLine("=== 最近事件（内存环形缓冲，含日志开关开启前，最多 $MAX_RECENT_LINES 条） ===")
            appendLine(recentText().ifBlank { "(no entries recorded yet)" }.trimEnd())
            appendLine()
            appendLine("=== App / Android 日志（最近 2MB 循环） ===")
            appendLine(appLog.ifBlank { "(no entries recorded yet)" }.trimEnd())
            appendLine()
            appendLine("=== Rust / 播放内核日志（最近 2MB 循环） ===")
            appendLine(rustLog.ifBlank { "(no entries recorded yet)" }.trimEnd())
        }
        out.writeText(text, Charsets.UTF_8)
        out
    }.getOrNull()

    /** 导出并在后台线程调用；返回分享 Intent（在调用线程执行 IO）。 */
    @JvmStatic fun shareIntent(ctx: Context): Intent? {
        val file = export(ctx) ?: return null
        val uri = runCatching {
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        }.getOrNull() ?: return null
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "folia-xinxin 全量诊断日志 v${BuildConfig.VERSION_NAME}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun clear(ctx: Context) {
        bridge?.let { runCatching { it.clearDiagnosticLog() } }
        synchronized(lock) {
            val dir = File(ctx.cacheDir, "logs")
            File(dir, APP_LOG).delete()
            File(dir, APP_PREV_LOG).delete()
            dir.listFiles()?.filter { it.name.startsWith("folia-log-") }?.forEach { it.delete() }
            kotlinLines = 0L
            kotlinBytes = 0L
            recent.clear()
        }
    }

    /** CrashReporter 使用：读取 App + Rust 两侧最近日志，避免原生崩溃报告只有 Rust 日志。 */
    fun recentCombined(ctx: Context, maxLines: Int): String {
        val dir = File(ctx.cacheDir, "logs")
        val ring = recentText().lines().filter { it.isNotBlank() }
        val app = ring.ifEmpty { readLogPair(dir, APP_PREV_LOG, APP_LOG).lines().filter { it.isNotBlank() } }
        val rust = readLogPair(dir, RUST_PREV_LOG, RUST_LOG).lines().filter { it.isNotBlank() }
        val budget = maxLines.coerceAtLeast(8)
        return buildString {
            if (app.isNotEmpty()) {
                appendLine("--- App / Android ---")
                appendLine(app.takeLast(budget / 2).joinToString("\n"))
            }
            if (rust.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                appendLine("--- Rust / 播放内核 ---")
                appendLine(rust.takeLast(budget / 2).joinToString("\n"))
            }
        }.trimEnd()
    }

    /** 记住最近一次实际搜过的关键词；即使进程重启，导出头部也能看到“搜了什么歌”。 */
    fun rememberSearch(ctx: Context, query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        val now = System.currentTimeMillis()
        if (q == lastSearch && now - lastSearchAt < 30_000L) return
        lastSearch = q
        lastSearchAt = now
        runCatching {
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_LAST_SEARCH, q)
                .putLong(KEY_LAST_SEARCH_AT, now)
                .apply()
        }
    }

    fun lyricStyleLabel(style: String): String = when (style) {
        "nebbia" -> "雾笺"
        "candy" -> "糖果派对"
        "hanabi" -> "烟花"
        "cadenza" -> "心象"
        "diorama" -> "镜台"
        else -> "莫奈"
    }

    /** 当前设置快照：样式、颜色/彩虹、帧率、背景、兼容渲染、最近搜索和播放来源。 */
    fun currentStateSummary(ctx: Context): String {
        val monet = ctx.getSharedPreferences("monet_lyrics", Context.MODE_PRIVATE)
        val rawStyle = monet.getString("lyricsStyle", "monet").orEmpty()
        val style = when (rawStyle) {
            "nebbia", "candy", "hanabi", "cadenza", "diorama" -> rawStyle
            else -> "monet"
        }
        val rainbow = monet.getBoolean("rainbow", false)
        val perChar = monet.getBoolean("rainbowPerChar", true)
        val color = when {
            rainbow -> "彩虹（${if (perChar) "逐字" else "行行同色"}）"
            else -> {
                val active = monet.getString("lyricColor", "").orEmpty()
                val pending = monet.getString("lyricColorPending", "").orEmpty()
                when {
                    active.isNotBlank() || pending.isNotBlank() ->
                        "自定义（已唱=${active.ifBlank { "跟随" }}，未唱=${pending.ifBlank { "跟随" }}）"
                    else -> "原版/关键词"
                }
            }
        }
        val bgKind = monet.getString("backgroundKind", "").orEmpty()
        val bg = if (bgKind.isNotBlank()) "${if (bgKind == "video") "视频" else "图片"}" else "关"
        val fps = monet.getInt("performanceFps", 60).coerceIn(30, 120)
        val compat = ctx.getSharedPreferences("yuling.display", Context.MODE_PRIVATE)
            .getBoolean("compat-render", false)
        val orientation = if (ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) "横屏" else "竖屏"
        val searches = SearchHistory.list(ctx).take(15)
        return buildString {
            appendLine("lyrics_style=${style}（${lyricStyleLabel(style)}） | color=$color | fps=${fps}fps | background=$bg")
            appendLine("compat_render=${if (compat) "开" else "关"} | orientation=$orientation | depth_blur=${if (orientation == "横屏" && !compat) "开" else if (orientation == "横屏") "关（兼容渲染）" else "关"}")
            appendLine("recent_searches=${if (searches.isEmpty()) "无" else searches.joinToString(" | ")}")
            appendLine("last_search=${if (lastSearchAt > 0L) "「$lastSearch」 · ${summaryTime.format(Instant.ofEpochMilli(lastSearchAt))}" else "无"}")
            appendLine("frame_pacing=${FramePacing.summary()}")
            append("last_playback=${lastPlaybackSummary(ctx)}")
        }
    }

    private fun recentText(): String = synchronized(lock) { recent.joinToString("\n") }

    private fun readLogPair(dir: File, prevName: String, activeName: String): String {
        val prev = File(dir, prevName).takeIf { it.isFile }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }.orEmpty()
        val active = File(dir, activeName).takeIf { it.isFile }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }.orEmpty()
        return listOf(prev.trimEnd(), active.trimEnd()).filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun redact(text: String): String = secretPattern.replace(text) { match ->
        "${match.groupValues[1]}=[REDACTED]"
    }
}