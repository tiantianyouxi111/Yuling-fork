// Settings -> About: version card, manual update check, update source and project credits.
package top.izuna.yuling

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.izuna.yuling.motion.GlassSwitch
import top.izuna.yuling.spatial.sceneInk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun AboutSettingsSection(dark: Boolean, interactive: Boolean) {
    val context = LocalContext.current
    val ink = sceneInk(dark)
    val accent = MaterialTheme.colorScheme.primary
    val version = BuildConfig.VERSION_NAME
    val updateSource = remember(context) { YulingUpdater.source(context) }
    val updateState by YulingUpdater.ui.collectAsState()
    val updating = updateState.phase == YulingUpdater.Phase.CHECKING || updateState.phase == YulingUpdater.Phase.DOWNLOADING
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        WindowGroup(null, dark) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BasicText("folia-xinxin v$version", style = TextStyle(
                    color = ink, fontFamily = FontFamily.Default, fontSize = 24.sp,
                    lineHeight = 30.sp, fontWeight = FontWeight.SemiBold))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("android-arm64", if (version.contains("beta")) "内测版" else "正式版").forEach { chip ->
                        Box(Modifier.background(accent.copy(alpha = .10f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp)) {
                            WindowText(chip, accent, 11, lineHeight = 16)
                        }
                    }
                }
            }
        }
        WindowGroup("更新", dark) {
            AboutAction(
                title = "检查更新",
                detail = updateState.message.ifBlank {
                    "检查folia-xinxin新版本，App 内下载校验并直接调起系统安装器"
                },
                ink = ink,
                accent = accent,
                enabled = interactive && !updating,
                progress = if (updateState.phase == YulingUpdater.Phase.DOWNLOADING) updateState.progress else null,
            ) {
                YulingUpdater.checkForUpdates(context, version)
            }
            AboutInfo("更新源", updateSource, ink)
            AboutInfo("下载线路", "国内镜像优先（gh-proxy.com / ghproxy.net / ghfast.top），失败自动回退 GitHub 直连", ink)
        }
        WindowGroup("诊断", dark) {
            var diagStats by remember { mutableStateOf(DiagLog.stats()) }
            var lastSource by remember { mutableStateOf(DiagLog.lastPlaybackSummary(context)) }
            var stateSummary by remember { mutableStateOf(DiagLog.currentStateSummary(context)) }
            LaunchedEffect(Unit) {
                while (true) {
                    diagStats = DiagLog.stats()
                    lastSource = DiagLog.lastPlaybackSummary(context)
                    stateSummary = DiagLog.currentStateSummary(context)
                    delay(1200)
                }
            }
            AboutSwitch(
                title = "全量诊断日志",
                detail = if (diagStats.enabled) {
                    "已开启 · 已记录 ${diagStats.lineCount} 行 / ${formatLogSize(diagStats.sizeBytes)}；搜索词、歌词样式/彩虹/画幅、逐秒帧率/掉帧/最长单帧、播放、页面、下载、设置与错误堆栈都会写入"
                } else {
                    "开启后记录 App 全部关键事件：搜索词与结果、歌词样式与渲染参数、逐秒帧率/掉帧/最长单帧、播放/切歌、页面、下载、设置、错误堆栈；关闭时也在内存保留最近事件"
                },
                checked = diagStats.enabled,
                dark = dark,
                enabled = interactive,
            ) { enabled ->
                DiagLog.setEnabled(enabled)
                diagStats = DiagLog.stats()
            }
            AboutInfo("当前歌词、搜索与性能", stateSummary, ink)
            AboutInfo("设备信息", DiagLog.deviceSummary(context), ink)
            AboutInfo("最近播放来源", lastSource, ink)
            run {
                AboutAction(
                    "分享诊断日志",
                    "导出当前状态、最近事件、设备信息、播放来源、App 与 Rust 内核日志（关闭开关也可导出最近事件）",
                    ink, accent, enabled = interactive,
                ) {
                    scope.launch {
                        val intent = withContext(Dispatchers.IO) { DiagLog.shareIntent(context) }
                        if (intent != null) {
                            runCatching {
                                context.startActivity(
                                    Intent.createChooser(intent, "分享诊断日志").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        } else {
                            Toast.makeText(context, "导出日志失败", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                AboutAction(
                    "清空日志",
                    "删除已记录的全部诊断日志与最近事件，保留「全量诊断日志」开关状态",
                    ink, accent, enabled = interactive,
                ) {
                    scope.launch {
                        withContext(Dispatchers.IO) { DiagLog.clear(context) }
                        diagStats = DiagLog.stats()
                    }
                }
            }
            var compat by remember { mutableStateOf(RenderCompat.enabled) }
            AboutAction("兼容渲染",
                if (compat) "已开启：关闭顶栏/卡片/歌词毛玻璃与横屏歌词深度模糊，低配机更稳" else "低配机卡顿或掉帧时可开启，关闭毛玻璃与横屏歌词深度模糊换流畅",
                ink, accent, enabled = interactive,
            ) {
                compat = RenderCompat.toggle(context)
            }
        }
        WindowGroup("关于", dark) {
            AboutInfo("folia-xinxin", "版本 $version", ink)
            AboutAction(
                title = "去 GitHub 仓库点个 Star",
                detail = "觉得 folia-xinxin 不错的话，可以去我的仓库点个 Star，谢谢喵！",
                ink = ink,
                accent = accent,
                enabled = interactive,
            ) {
                ProjectLinks.openRepository(context)
            }
            AboutInfo("本项目基于 Folia-rust 二次开发", null, ink)
            AboutInfo("包名", context.packageName, ink)
        }
    }
}

@Composable
private fun AboutAction(title: String, detail: String, ink: Color, accent: Color,
                        enabled: Boolean, progress: Int? = null, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxWidth()
        .springPress().clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = "$title：$detail" }
        .padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            WindowText(title, if (enabled) ink else ink.copy(alpha = .4f), 15,
                FontWeight.Medium, lineHeight = 22, modifier = Modifier.weight(1f))
            WindowText("›", if (enabled) ink.copy(alpha = .45f) else ink.copy(alpha = .2f), 16, lineHeight = 22)
        }
        WindowText(detail, if (enabled) ink.copy(alpha = .55f) else ink.copy(alpha = .3f), 12, lineHeight = 18)
        if (progress != null && progress >= 0) {
            val fraction = (progress.coerceIn(0, 100) / 100f)
            Box(Modifier.fillMaxWidth().padding(top = 2.dp).height(4.dp)
                .clip(RoundedCornerShape(2.dp)).background(ink.copy(alpha = .10f))) {
                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp)).background(accent))
            }
        }
    }
}

@Composable
private fun AboutSwitch(
    title: String,
    detail: String,
    checked: Boolean,
    dark: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val ink = sceneInk(dark)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            WindowText(title, if (enabled) ink else ink.copy(alpha = .4f), 15, FontWeight.Medium, lineHeight = 22)
            WindowText(detail, ink.copy(alpha = .55f), 12, lineHeight = 18)
        }
        GlassSwitch(
            checked = checked,
            onCheckedChange = if (enabled) onChange else null,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = title },
        )
    }
}

private fun formatLogSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
private fun AboutInfo(title: String, detail: String?, ink: Color) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        WindowText(title, ink, 15, FontWeight.Medium, lineHeight = 22)
        if (detail != null) WindowText(detail, ink.copy(alpha = .55f), 12, lineHeight = 18)
    }
}
