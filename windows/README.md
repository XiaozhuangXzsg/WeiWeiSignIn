# 薇薇签到 Windows 极简命令行版（`vvsignin.exe`）

> 专为兰州大学本科生辅导猫晚点名查寝开发 · 兰大数学院 zza · 开源协议 GPL-3.0-or-later  
> 项目仓库：<https://github.com/XiaozhuangXzsg/WeiWeiSignIn> · 同作者课表软件：<https://github.com/XiaozhuangXzsg/Schedule>

## 特点
- **纯命令行、零常驻**：平时 0 内存 / 0 CPU 占用，无复杂窗口与后台托盘；仅在首次 `vvsignin login` 时打开官方兰大 CAS 登录页，认证完自动关闭。
- **纯围栏随机点（BD-09）**：针对电脑无真实 GPS 的场景，直接从任务官方围栏 `80%` 半径内按面积均匀随机取点。
- **多账号物理隔离**：基于 Windows 内置 Edge WebView2，每个账号独占独立 `profiles/<accountId>/` 目录，原样保留全部原生 `HttpOnly` Cookie 与瑞数存储，彻底告别串号与误报掉线。
- **零权限 Windows 任务计划 + 外部工具友好**：一行 `vvsignin schedule install` 注册 `21:05` 主打卡、`21:20` 兜底与每 `45 分钟`双层保活（睡眠醒来自动补跑）；全部核心命令支持 `--json` 输出与标准退出码（`0=正常`, `1=临时失败`, `2=需人工处理`），方便脚本或 ChatGPT 等自动化工具按需调用。

## 快速上手

```powershell
# 1. 首次打开兰大官方 CAS 页面授权登录（不影响官方兰大 App）
.\vvsignin.exe login

# 2. 一键注册 Windows 零常驻定时任务（每日 21:05 打卡 + 21:20 兜底 + 每 45 分钟保活）
.\vvsignin.exe schedule install

# 3. 查看状态、倒计时与脱敏诊断轨迹
.\vvsignin.exe status
.\vvsignin.exe status --json

# 4. 手动立即打卡 / 立即保活
.\vvsignin.exe signin
.\vvsignin.exe keepalive

# 5. （可选）配置微信 PushPlus / Server酱 / 企微群机器人推送
.\vvsignin.exe config --webhook-type PushPlus --webhook-target 你的Token --test-webhook

# 6. （可选）添加第二个物理隔离账号
.\vvsignin.exe login --add --alias 室友
```

## 构建与测试（需要 .NET 8 SDK）

```powershell
dotnet test .\WeiWeiSignIn.Win.sln -c Release
dotnet publish .\src\WeiWeiSignIn.Win\WeiWeiSignIn.Win.csproj -c Release -r win-x64 --no-self-contained -p:PublishSingleFile=true -o .\publish
```
