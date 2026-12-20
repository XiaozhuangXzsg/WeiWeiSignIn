package com.lzu.vvsignin.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lzu.vvsignin.R
import com.lzu.vvsignin.ui.theme.VesnaGold

private data class TutorialStep(
    val icon: ImageVector,
    val badge: String,
    val title: String,
    val points: List<String>,
)

private val TUTORIAL_STEPS = listOf(
    TutorialStep(
        icon = Icons.Default.VerifiedUser,
        badge = "第 1 步 / 共 4 步",
        title = "推荐使用「零冲突 CAS 模式」登录",
        points = listOf(
            "点击「打开兰大官方登录页（不冲突）」，在内置官方页面输入校园卡号、密码与图形验证码完成一次登录；",
            "该模式全程不调用兰大 App 网关，100% 不顶掉官方兰大 App；",
            "App 会用硬件 Keystore 加密保存会话，支持后台无感续期，长期免打扰。",
        ),
    ),
    TutorialStep(
        icon = Icons.Default.BatterySaver,
        badge = "第 2 步 / 共 4 步",
        title = "开启息屏防杀权限（0 耗电准时唤醒）",
        points = listOf(
            "登录后在首页「息屏防杀与权限自检」依次开启：系统通知、精确闹钟、忽略电池优化；",
            "强烈建议点击「厂商自启动与后台白名单 → 去配置」，按本机品牌指引放行后台自启动；",
            "平时 0 常驻进程、耗电几乎不可观测，即便划掉后台卡片，每晚 21:05 仍由系统内核准点冷启动打卡。",
        ),
    ),
    TutorialStep(
        icon = Icons.Default.Widgets,
        badge = "第 3 步 / 共 4 步",
        title = "添加桌面签到小组件（1×1 / 高1宽2）",
        points = listOf(
            "在首页底部点击「添加 1×1 小组件」或「添加高 1 宽 2」一键放到手机桌面；",
            "一眼看清今日是否已签到成功，自动跟随系统浅色/深色主题，同样 0 后台耗电；",
            "未签时直接在桌面点一下即可后台一键手动签到，无需打开软件。",
        ),
    ),
    TutorialStep(
        icon = Icons.Default.HealthAndSafety,
        badge = "第 4 步 / 共 4 步",
        title = "每日静默体检账号与自动更新推送",
        points = listOf(
            "每天后台联网时会自动静默检测账号会话健康状态，若失效将提前发高优先级通知提醒你在 21:00 前补登；",
            "每天静默扫描 GitHub 新版本与开发者公告，有更新即推送通知并支持应用内一键下载安装；",
            "如需微信/企微推送或宿舍拍照兜底，可在「设置」页随时按需开启。",
        ),
    ),
)

/**
 * 首次打开新手 4 步交互式教程引导（设置页可随时重新查看）。
 */
@Composable
fun OnboardingTutorialDialog(
    isFirstLaunch: Boolean,
    onFinish: () -> Unit,
) {
    var stepIndex by remember { mutableIntStateOf(0) }
    val step = TUTORIAL_STEPS[stepIndex]

    AlertDialog(
        onDismissRequest = { if (!isFirstLaunch) onFinish() },
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.vesna_avatar),
                    contentDescription = null,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, VesnaGold, CircleShape),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "新手上手教程",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = step.badge,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                TextButton(onClick = onFinish) {
                    Text("跳过")
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    ),
                    border = BorderStroke(1.dp, VesnaGold.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = step.icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = step.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        step.points.forEach { pt ->
                            Text(
                                text = "• $pt",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                // 步骤进度指示点
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TUTORIAL_STEPS.indices.forEach { idx ->
                        val active = idx == stepIndex
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 4.dp)
                                .height(6.dp)
                                .width(if (active) 22.dp else 6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (active) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                ),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (stepIndex > 0) {
                    OutlinedButton(
                        onClick = { stepIndex-- },
                        modifier = Modifier.weight(1f),
                    ) { Text("上一步") }
                }
                Button(
                    onClick = {
                        if (stepIndex < TUTORIAL_STEPS.lastIndex) {
                            stepIndex++
                        } else {
                            onFinish()
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (stepIndex < TUTORIAL_STEPS.lastIndex) "下一步" else "开始使用薇薇签到")
                }
            }
        },
    )
}
