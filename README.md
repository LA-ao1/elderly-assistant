# elderly-assistant · 长辈掌上助手

给老年人用的极简智能手机助手：把"不会用、怕被骗"这两件事解决掉。

- **操作简单**：接管桌面，大字体、大图标、功能一目了然；想做什么直接问，助手把"下一步点哪里"高亮出来，跨 App 一步步教。
- **功能实用**：生活缴费、新闻阅读、健康管理，按提示填信息即可完成。
- **安全保障**：广告自动跳过；疑似诈骗自动拦截，并实时通知儿女。

> **仓库状态：已完成全栈开发与自动化验收**（`server/` Node.js + TypeScript + Fastify + SQLite 服务端、`android/` Kotlin 单 APK 双角色端侧全模块与跨栈端到端自动化验收测试均已落地并通过验证）。

## 核心决策

| 决策点 | 结论 |
|---|---|
| 产品形态 | Android 极简桌面 + 悬浮引导助手（无障碍服务，单 APK 双角色） |
| 引导引擎 | 预置教学脚本为主，视觉大模型（SoM）兜底；首批脚本：发红包 / 扫码 / 视频通话 / 挂号 |
| 语音入口 | 大图标 + 麦克风双入口，云 ASR 识别老人意图后优先离线匹配脚本，未命中走语义路由 |
| 生活缴费 | 老人填单（整数分校验）→ 家人端代缴闭环，零真实资金接触 |
| 诈骗防护 | 短信 + 来电（`CallScreeningService`）+ 屏幕文本三通道；本地规则初筛 + 脱敏复核 + SHA-256 原子规则热更新 |
| 广告处置 | 三重守卫防误触：明确"关闭/跳过"控件高置信自动点，拿不准转 4 秒高亮引导 |
| 家人端 | 同一 App 内的"家人模式"，前台守护服务驱动 SSE 实时推送 + 断线 5 秒短轮询 + 高优本地通知 |
| 绑定方式 | 儿女代装代配、扫码/6 位短码绑定，老人免注册免密码 |
| 大模型接入 | OpenAI 兼容协议抽象（全量收敛在服务端），未配置密钥时自动降级确定性离线逻辑 |
| 技术栈 | Kotlin 原生 + Jetpack Compose（`android/`）+ Node.js / TypeScript / SQLite（`server/`） |

## 快速启动与构建指南

### 1. 环境准备

- **服务端**：Node.js `>= 20.0.0`（支持 `better-sqlite3` 或内置 `node:sqlite` 回退）与 `npm`
- **Android 端**：JDK 17、Android SDK（`compileSdk = 34`、`minSdk = 30`）、`adb`
- **真机测试**：建议 2 台 Android 11+ 真机（老人机 + 家人机）处于同一局域网/热点

### 2. 启动服务端（`server/`）

```bash
cd server
npm install
# 若 Windows 本机未安装 Visual Studio C++ 构建工具导致 better-sqlite3 编译报错，可执行：
# npm install --ignore-scripts
# （服务端已内置 node:sqlite 自动回退适配，无需本地编译即可完整运行）
cp .env.example .env
```

按需编辑 `server/.env`（切勿提交到 Git）：

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `PORT` / `HOST` | `3000` / `0.0.0.0` | HTTP 与 SSE 服务监听端口和地址 |
| `DB_PATH` | `./data/elderly.db` | SQLite 数据库路径（首次启动自动建 8 张表并写入 v1 反诈规则与 21 条新闻） |
| `JWT_SECRET` | 开发默认值 | 家人端 JWT 签名密钥（生产/演示环境建议替换为 ≥32 位随机串） |
| `LLM_BASE_URL` / `LLM_API_KEY` / `LLM_MODEL` | 空密钥（离线降级） | OpenAI 兼容文本大模型（用于反诈复核与意图路由；留空则自动启用确定性本地降级） |
| `VLM_BASE_URL` / `VLM_API_KEY` / `VLM_MODEL` | 复用 `LLM_*` | OpenAI 兼容视觉大模型（用于 SoM 兜底教学；留空自动走本地启发式降级） |
| `ASR_BASE_URL` / `ASR_API_KEY` / `ASR_MODEL` | 空密钥（离线降级） | OpenAI 兼容语音转写接口（`/audio/transcriptions`） |
| `FRAUD_REVIEW_TIMEOUT_MS` / `GUIDE_FALLBACK_TIMEOUT_MS` / `ASR_TIMEOUT_MS` | `6000` / `8000` / `5000` | 上游 AI 调用硬超时（毫秒） |
| `SSE_HEARTBEAT_MS` | `25000` | 家人端 SSE 保活心跳间隔（毫秒） |

构建、测试与启动服务：

```bash
# 编译 TypeScript 并运行服务端全量单元测试 + 端到端验收场景
npm run build && npm test

# 开发模式（热重载）
npm run dev

# 生产模式（使用 dist/index.js）
npm start
```

验证服务健康状态：访问 `http://127.0.0.1:3000/api/v1/health`，返回 `{"code":0,"message":"ok","data":{"status":"ok","db":"ok",...}}`。

### 3. 构建与运行 Android 端（`android/`）

确保已设置 `ANDROID_HOME` 环境变量指向本机 Android SDK 目录（或在本地创建不入库的 `android/local.properties` 指定 `sdk.dir`）。

**Windows PowerShell：**

```powershell
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
cd android

# 运行全量 JVM 单元测试与跨栈端到端集成测试 + 构建 Debug APK
.\gradlew.bat testDebugUnitTest --rerun assembleDebug --no-daemon
```

**macOS / Linux：**

```bash
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
cd android
./gradlew testDebugUnitTest --rerun assembleDebug --no-daemon
```

构建成功后，Debug APK 产物位于：
`android/app/build/outputs/apk/debug/app-debug.apk`

> **服务端地址说明**：模拟器默认连接 `http://10.0.2.2:3000`；真机联调时可在登录页、绑定页、儿女维护中心或「联调与隐私检测」页将服务器地址改为演示电脑的局域网 IP（例如 `http://192.168.x.x:3000`）。

### 4. 真机安装与演示前 Checklist

使用 USB 连接老人机与家人机后，通过 `adb` 安装同一份 APK（验证单包双角色）：

```bash
# 查看已连接设备序列号
adb devices

# 分别安装到老人机与家人机
adb -s <ELDER_SERIAL> install -r android/app/build/outputs/apk/debug/app-debug.apk
adb -s <FAMILY_SERIAL> install -r android/app/build/outputs/apk/debug/app-debug.apk
```

安装完成后，请严格按以下文档完成双机配置与赛前核验：

- **国产 ROM 保活 5 项核验**（关闭电池优化、允许自启动、最近任务加锁、Android 13+ 允许受限设置并开启无障碍、关闭自动撤销权限）：见 [docs/spec.md §6.3](./docs/spec.md)
- **5 分钟逐镜头演示剧本、双机 `scrcpy` 投屏命令、翻车预案与赛前三级 Checklist**：见 [docs/demo-script.md](./docs/demo-script.md)
- **真机端到端 5 条验收标准（Definition of Done）**：见 [docs/spec.md §8](./docs/spec.md)

## 仓库结构

```text
android/
  app/src/main/
    assets/rules/               内置默认反诈规则（v1）
    assets/scripts/             4 套离线预置教学脚本（wx_scan / wx_red_packet / wx_video_call / hospital_register）
    java/com/elderly/assistant/
      app/                      Application 全模块装配、AppContainer、双角色路由、Launcher 动态启停
      core/                     网络与 SSE 客户端、加密会话存储、隐私脱敏与敏感页熔断、TTS、适老化主题
      accessibility/            无障碍服务、事件总线、核心引擎装配（EngineModuleBootstrap）
      overlay/                  透传高亮框、避让旁白条、全屏阻断反诈遮罩
      guide/                    预置脚本状态机、SoM 截图打标与视觉兜底管线
      adblock/                  三重守卫广告处置引擎
      fraud/                    短信/来电/屏幕三通道采集、本地规则引擎、SHA-256 原子热更新、反诈预警装配
      voice/                    16kHz WAV 录音、云 ASR + 系统降级、离线关键词与意图解析
      elder/                    极简桌面、扫码绑定、7 项权限向导、生活缴费、新闻阅读、用药提醒与 UI 装配
      family/                   家人工作台、前台保活服务（FamilyGuardService）、SSE + 5 秒轮询同步引擎
  app/src/test/                 单元测试与跨栈端到端集成测试（含 FullStackE2EIntegrationTest）
server/
  src/
    config/                     环境变量配置加载
    db/                         SQLite 适配器、8 表 DDL 与 Seed（v1 规则 + 21 条适老新闻）
    middleware/                 双角色鉴权中间件、统一响应信封与错误码
    routes/                     auth / family / fraud / bills / guide / news / health 路由
    services/                   OpenAI 兼容 AI 网关（含离线降级）、家庭 SSE 推送管理器
  tests/                        服务端单元测试与 5 大端到端验收场景套件
docs/                           规格说明书、评审意见、演示剧本、ADR
```

## 文档

- [GLOSSARY.md](./GLOSSARY.md) — 术语表（产品内所有专有名词的规范定义）
- [docs/spec.md](./docs/spec.md) — **规格说明书**：技术基线、8 个模块规格、SQLite 表结构、REST/SSE 接口契约、降级矩阵、4 周排期与分工、端到端验收标准
- [docs/review.md](./docs/review.md) — 架构评审意见：Android 权限边界、保活、隐私脱敏等高危问题与修正（已吸收进 spec）
- [docs/demo-script.md](./docs/demo-script.md) — 比赛逐镜头演示剧本：5 分钟时间轴、赛前 Checklist、翻车预案、答辩问答
- [.scratch/elderly-assistant/tickets/](./.scratch/elderly-assistant/tickets/) — **23 张任务卡**（垂直切片 + 阻塞关系 + 4 人分工）
- [docs/adr/](./docs/adr/) — 架构决策记录
  - [0001 为什么做桌面 + 悬浮引导](./docs/adr/0001-安卓桌面与悬浮引导形态.md)
  - [0002 为什么引擎以脚本为主、大模型兜底](./docs/adr/0002-引导引擎脚本为主大模型兜底.md)
  - [0003 为什么缴费不碰真实资金](./docs/adr/0003-缴费不碰真实资金.md)

> 安全与合规红线（见 spec §1.3）：敏感页面零采集（读屏/截屏/广告点击全链路熔断）、客户端零第三方 API Key、上传前 PII 正则脱敏、家人机永不启用 `LauncherActivity`。
