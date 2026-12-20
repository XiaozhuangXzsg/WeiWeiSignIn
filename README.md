# 薇薇签到（WeiWeiSignIn）— 兰大辅导猫查寝专用

专为**兰州大学本科生晚点名（`fdm.lzu.edu.cn` 查寝签到）**打造的原生 Android 后台静默自动打卡应用，由**兰州大学数学与统计学院 zza** 开发。

> 🗓️ **同作者推荐**：校园课程表软件 [Schedule](https://github.com/XiaozhuangXzsg/Schedule)

## 核心特性（v2.1.0）

- **多账号彻底隔离托管**：支持添加多个隔离账号，每个账号独立硬件加密保存会话、独占独立 `MemoryCookieJar` 与照片目录，绝不串号；每晚 21:05 串行队列打卡（账号间随机防风控间隔），单号异常绝不阻塞其他账号，旧版单账号升级无缝自动迁移。
- **与官方「兰大 App」100% 零冲突**：默认采用「零冲突 CAS 模式」，内置微信 UA 直连辅导猫官方认证入口并硬件加密持久化 `MOD_AUTH_CAS` 与 `CASTGC`，支持后台无感续期且全程不调用兰大 App 网关；同时保留「兰大网关全自动模式」（持久化 Cookie + 可选 `app_os=1` 通道）。
- **1×1 与高 1 宽 2 零耗电桌面小组件**：自动随系统深浅色切换，实时展示单号/多号今日签到进度，支持在桌面直接后台一键手动签到（1×1 未签点整卡直签，已签打开详情；高 1 宽 2 左侧看状态、右侧独立一键签到按钮）。
- **首页实时倒计时与每日账号体检**：前台每秒精准显示距下次自动打卡倒计时（退后台 0 耗电）；每日联网维护窗口静默检测全部账号会话健康状态，彻底失效提前在晚点名前发高优先级预警。
- **「原神·薇斯纳（Vesna）」双主题与新手引导**：至冬冰蓝 × 风仙青碧 × 璨金细边，支持「跟随系统 / 初春霜白 / 至冬星夜」自由切换，首次打开提供声明与 4 步交互式上手教程。
- **全国产安卓兼容（Android 7.0 ~ 15 / API 24~35）**：自动识别小米(HyperOS/MIUI)、OPPO/一加/真我(ColorOS)、vivo/iQOO(OriginOS)、华为(EMUI/HarmonyOS 2~4)、荣耀(MagicOS)、魅族(Flyme)、三星等 ROM 并提供一键直达自启动与后台白名单引导。
  - *注：纯血鸿蒙（HarmonyOS NEXT / 5+）已移除 Android 运行时，无法直接运行 APK，需借助「卓易通」容器或另行使用 ArkTS 重写 `.hap`。*
- **零常驻三层系统级唤醒保活**：平时 **0 常驻进程 / 0 通知 / 耗电几乎不可观测**；依靠 `AlarmManager.setAlarmClock` 内核级 RTC 唤醒 + `WorkManager` SQLite 持久化兜底 + 开机/改时自愈（设置页亦为极端老机型预留默认关闭的可选常驻开关）。
- **GitHub 每日静默检查更新 + 主动公告推送**：内置多源国内加速回退，每天静默扫描 GitHub Releases 新版本与仓库根目录 `notice.json` 主动公告，支持应用内直下 APK 一键安装。

## 开发者主动推送公告与发版方式

修改仓库根目录的 `notice.json` 并推送至 `main` 分支（或直接发布新的 GitHub Release 并附带 `.apk` 附件），客户端即会在每日静默检查中自动检测到新版本或推送公告。

## 致谢与开源协议

- 辅导猫协议分析参考自开源项目 [`LYCaikano/fudaomao-auto-check-in`](https://github.com/LYCaikano/fudaomao-auto-check-in) 与 [`LYCaikano/lzuapp`](https://github.com/LYCaikano/lzuapp)。
- 本项目遵循 **GNU General Public License v3.0 (GPL-3.0-or-later)**，完整协议条款参见 <https://www.gnu.org/licenses/gpl-3.0.html>。
