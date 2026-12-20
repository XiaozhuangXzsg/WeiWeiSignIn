# 薇薇签到（WeiWeiSignIn）

专为**兰州大学本科生晚点名（`fdm.lzu.edu.cn` 查寝签到）**打造的原生 Android 后台静默自动打卡应用，由**兰州大学数学与统计学院 zza** 开发。

> 🗓️ **同作者推荐**：校园课程表软件 [Schedule](https://github.com/XiaozhuangXzsg/Schedule)

## 核心特性

- **与官方「兰大 App」100% 零冲突**：默认采用「零冲突 CAS 模式」，内置微信 UA 直连辅导猫官方认证入口并硬件加密持久化 `MOD_AUTH_CAS` 与 `CASTGC`，支持后台无感续期且全程不调用兰大 App 网关，彻底杜绝互踢；同时保留「兰大网关全自动模式」（持久化 Cookie + 可选 `app_os=1` 通道）。
- **「原神·薇斯纳（Vesna）」视觉主题**：至冬冰蓝 × 风仙青碧 × 璨金细边，支持「跟随系统 / 初春霜白（浅色）/ 至冬星夜（深色）」自由切换，内置全分辨率薇斯纳 Q 版自适应图标。
- **全国产安卓兼容（Android 7.0 ~ 15 / API 24~35）**：自动识别小米(HyperOS/MIUI)、OPPO/一加/真我(ColorOS)、vivo/iQOO(OriginOS)、华为(EMUI/HarmonyOS 2~4)、荣耀(MagicOS)、魅族(Flyme)、三星等 ROM 并提供一键直达自启动与后台白名单引导。
  - *注：纯血鸿蒙（HarmonyOS NEXT / 5+）已移除 Android 运行时，无法直接运行 APK，需借助「卓易通」容器或另行使用 ArkTS 重写 `.hap`。*
- **零常驻三层系统级唤醒保活**：平时 **0 常驻进程 / 0 通知 / 耗电几乎不可观测**；依靠 `AlarmManager.setAlarmClock` 内核级 RTC 唤醒 + `WorkManager` SQLite 持久化兜底 + 开机/改时自愈，划掉多任务卡片仍准点冷启动执行 3~8 秒后立即释放内存（设置页亦为极端老机型预留默认关闭的可选常驻开关）。
- **智能定位与兜底拍照库**：优先获取真实 GPS 并自动完成 `WGS-84 → GCJ-02 → BD-09` 转换与围栏校验，息屏超时或偏离围栏自动回退至 80% 半径均匀随机点；支持可选宿舍照片库（去 EXIF 轻度自然扰动后直传 OSS）。
- **GitHub 静默检查更新 + 主动公告推送**：内置多源国内加速回退，自动检测 GitHub Releases 新版本与仓库根目录 `notice.json` 主动推送公告，支持应用内直下 APK 安装。
- **安全与合规边界**：凭据与 Cookie 经 Android Keystore (`AES-256-GCM`) 仅在本地硬件加密保存；严禁破解或绕过任何图形验证码与风控验证，遇风控或会话过期立即发高优先级通知引导至企业微信或手动补登。

## 开发者主动推送公告与发版方式

修改仓库根目录的 `notice.json` 并推送至 `main` 分支（或直接发布新的 GitHub Release 并附带 `.apk` 附件），客户端即会自动静默检测到更新或向用户推送新公告：

```json
{
  "latestVersion": "2.0.1",
  "apkUrl": "https://github.com/XiaozhuangXzsg/WeiWeiSignIn/releases/download/v2.0.1/WeiWeiSignIn-v2.0.1.apk",
  "changelog": "本次更新内容...",
  "forceUpdate": false,
  "noticeId": "2026-12-notice-02",
  "noticeTitle": "公告标题",
  "noticeBody": "公告正文"
}
```

## 致谢与开源协议

- 辅导猫协议分析参考自开源项目 [`LYCaikano/fudaomao-auto-check-in`](https://github.com/LYCaikano/fudaomao-auto-check-in) 与 [`LYCaikano/lzuapp`](https://github.com/LYCaikano/lzuapp)。
- 本项目遵循 **GNU General Public License v3.0 (GPL-3.0-or-later)**，完整协议条款参见 <https://www.gnu.org/licenses/gpl-3.0.html>。
