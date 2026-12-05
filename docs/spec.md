# 长辈掌上助手（elderly-assistant）产品与技术规格说明书

- **文档版本**：v1.0（研发分工基线版）
- **适用范围**：Android 客户端（含老人端与家人模式）、Node.js + SQLite 服务端、AI 编排接入层
- **交付目标**：4 周（28 天）内交付真机可演示、核心链路端到端闭环的竞赛版本
- **规范术语依据**：严格遵循仓库根目录 `GLOSSARY.md` 中定义的规范术语（极简桌面、悬浮引导、家人端/家人模式、预警事件、看护绑定、缴费单、家人代缴、广告处置、诈骗复核、监测通道、教学脚本、兜底教学、老人意图）。

---

## 1. 范围边界、技术基线与优先级

### 1.1 系统与运行基线
| 维度 | 锁定规范 | 说明 |
|---|---|---|
| Android 最低版本 | `minSdk = 30`（Android 11） | 原生支持 `AccessibilityService.takeScreenshot()` 与 `CallScreeningService`，免 `MediaProjection` 弹窗 |
| Android 目标版本 | `targetSdk = 34`（Android 14） | 需声明前台服务类型（`specialUse` / `dataSync`）并处理 Android 13+ 侧载“受限制的设置”引导 |
| 老人端开发语言 | Kotlin（Coroutines + Flow） | 业务页面采用 Jetpack Compose 或 ViewBinding；悬浮窗层强制使用原生 Android View + WindowManager |
| 服务端技术栈 | Node.js 20 LTS + TypeScript + Fastify/Express + SQLite (`better-sqlite3`) | 单机零外部数据库依赖，易于比赛现场或轻量云服务器部署 |
| 通信与安全 | HTTPS（真机联调若用局域网 IP 需配置 `network_security_config.xml` 仅放行调试域名） | 所有外部 LLM 与云 ASR 密钥仅存服务端 `.env`，客户端严禁持有第三方 API Key |
| 演示真机要求 | 2 台 Android 11+ 真机（1 台老人机、1 台家人机），提前完成 ROM 保活配置 | 老人机需安装微信及指定挂号目标 App（或微信内固定入口） |

### 1.2 功能优先级与降级红线
| 优先级 | 模块 | 范围定义 | 降级策略 |
|---|---|---|---|
| **P0（必保）** | 看护绑定与权限向导 | 家人注册建家庭、二维码扫码绑定、匿名设备 Token、7 项权限体检向导、动态启停 Launcher | 不可降级 |
| **P0（必保）** | 极简桌面 | 大字大图标主页、语音麦克风大入口、高频功能卡片、隐藏儿女维护入口 | 不可降级 |
| **P0（必保）** | 混合悬浮引导引擎 | 4 个预置教学脚本（发红包、扫码、视频通话、挂号）+ 走偏纠正 + SoM 视觉大模型兜底教学 + TTS 旁白 | 若某医院挂号页改版，锁定演示用固定入口 |
| **P0（必保）** | 广告处置 | 开屏/弹窗广告三重守卫识别；高置信度自动点击，低置信度降级为悬浮高亮引导 | 不可降级 |
| **P0（必保）** | 三通道诈骗防护与预警 | 短信读取 + 来电筛选 + 无障碍读屏；本地规则初筛 + 脱敏 + 大模型复核 + 全屏警示遮罩 + 家人端 5 秒内通知 | 不可降级 |
| **P0（必保）** | 生活缴费闭环 | 老人大字填单生成缴费单 → 家人端查收并一键复制户号 → 标记已缴 → 老人端状态同步与语音播报 | 不可降级 |
| **P1（完整）** | 规则热更新 | 服务端规则版本下发、端侧定时/启动拉取并原子替换本地规则缓存 | 可退化为启动拉取 + 预置规则兜底 |
| **P1（完整）** | 新闻阅读 | 服务端提供适老民生资讯列表；老人端大字阅读 + 一键 TTS 语音朗读 | 服务端可用预置静态新闻集替代定时抓取 |
| **P2（可裁剪）** | 健康管理 | 本地用药提醒闹钟（`AlarmManager`）+ 每日大字服药打卡卡片 | **第 3 周末（Day 21）若 P0 存在阻塞项，直接隐藏桌面健康入口** |

### 1.3 安全与合规红线（全员必须遵守）
1. **不接触真实资金**：生活缴费仅流转缴费单数据；发红包教学脚本在进入“输入支付密码”前强制停止引导。
2. **敏感页面零采集**：检测到支付密码键盘、银行类 App、系统密码/锁屏设置、短信验证码提取场景时，**立即暂停无障碍读屏、禁止截屏、禁止自动点击**。
3. **隐私脱敏前置**：所有上传至服务端进行大模型复核或兜底教学的文本，必须在端侧先经正则脱敏器替换手机号、身份证号、银行卡号、4~6 位验证码。
4. **单包隔离桌面组件**：`LauncherActivity` 默认 `android:enabled="false"`，仅在确认选择“老人端”角色后动态开启，绝不污染家人手机桌面。

---

## 2. 总体系统架构与仓库规范

### 2.1 端云系统架构图
```mermaid
flowchart LR
    subgraph ElderApp["老人端（Android Kotlin / 同 APK 老人模式）"]
        Launcher["极简桌面 Launcher\n(动态启停 HOME 组件)"]
        Voice["语音入口\n(云 ASR + 离线关键词 + TTS)"]
        A11y["无障碍核心服务\n(AccessibilityService)"]
        Overlay["悬浮引导层\n(TYPE_ACCESSIBILITY_OVERLAY)"]
        ScriptEng["教学脚本引擎\n(本地离线执行)"]
        SoM["SoM 标记生成器\n(截屏 + 可点击控件打标)"]
        AdEng["广告处置引擎\n(三重守卫 + 降级高亮)"]
        FraudLocal["三通道反诈采集与初筛\n(短信/CallScreening/读屏 + 脱敏)"]
        ElderBiz["业务页\n(缴费填单/新闻/健康)"]
    end

    subgraph FamilyApp["家人端（同 APK 家人模式）"]
        FamilyUI["家人工作台\n(预警/缴费单/绑定管理)"]
        FamilySync["保活同步服务\n(ForegroundService + SSE/轮询)"]
        LocalNotify["高优先级本地通知"]
    end

    subgraph Server["自建服务端（Node.js + SQLite）"]
        API["REST API + SSE 推送层"]
        Auth["鉴权与看护绑定服务"]
        Store[("SQLite 数据库\n(家庭/设备/预警/缴费/规则/新闻)")]
        AIGateway["AI 编排网关\n(OpenAI 兼容协议 + ASR 代理)"]
    end

    subgraph ExternalAI["外部 AI 服务（可切换自部署）"]
        VLM["视觉多模态大模型\n(SoM 兜底教学)"]
        LLM["文本大模型\n(诈骗复核 / 意图解析)"]
        ASR["云端语音识别 ASR"]
    end

    Launcher --> Voice
    Launcher --> ElderBiz
    Voice --> ScriptEng
    Voice -->|"音频流/文件"| API
    A11y --> ScriptEng
    A11y --> SoM
    A11y --> AdEng
    A11y --> FraudLocal
    ScriptEng --> Overlay
    SoM -->|"脱敏标号图 + 控件表"| API
    AdEng --> Overlay
    FraudLocal -->|"命中初筛后请求复核"| API
    ElderBiz -->|"缴费单/新闻"| API

    API --> Auth
    API --> Store
    API --> AIGateway
    AIGateway --> VLM
    AIGateway --> LLM
    AIGateway --> ASR

    API -->|"SSE / 5s 增量轮询"| FamilySync
    FamilySync --> LocalNotify
    FamilySync --> FamilyUI
    FamilyUI -->|"标记已缴/确认预警/生成绑定码"| API
```

### 2.2 规划仓库目录结构
```text
D:\软件大赛\
├── android/                                # Android 客户端工程（Kotlin，单 APK 双模式）
│   ├── app/src/main/java/com/elderly/assistant/
│   │   ├── app/                            # Application、DI 容器、角色路由与 Launcher 动态开关
│   │   ├── core/
│   │   │   ├── network/                    # Retrofit/OkHttp、鉴权拦截器、SSE 客户端
│   │   │   ├── storage/                    # EncryptedSharedPreferences、Room/本地缓存、规则存储
│   │   │   ├── privacy/                    # 敏感包名黑名单、文本正则脱敏器
│   │   │   └── tts/                        # Android TTS 封装（队列播报、打断、语速配置）
│   │   ├── accessibility/                  # 核心无障碍服务、事件分发总线、截屏封装
│   │   ├── overlay/                        # TYPE_ACCESSIBILITY_OVERLAY 浮层管理、高亮框、警示遮罩
│   │   ├── guide/                          # 混合引导引擎：脚本解析器、状态机、走偏检测、SoM 标号器
│   │   ├── adblock/                        # 广告处置引擎：三重守卫、自动点击与降级引导
│   │   ├── fraud/                          # 三通道监测（SMS/CallScreening/读屏）、本地规则引擎、热更新
│   │   ├── voice/                          # 录音封装、云 ASR 客户端、离线关键词兜底匹配
│   │   ├── elder/                          # 极简桌面 Launcher、权限向导、缴费填单、新闻、健康[P2]
│   │   └── family/                         # 家人模式 UI、扫码绑定生成、保活 ForegroundService、本地通知
│   └── app/src/main/assets/
│       ├── scripts/                        # 预置教学脚本 JSON（red_packet/scan/video_call/register）
│       └── rules/                          # 预置默认反诈规则 JSON（离线兜底）
├── server/                                 # Node.js + TypeScript + SQLite 服务端
│   ├── src/
│   │   ├── index.ts                        # 服务入口与端口监听
│   │   ├── config/                         # 环境变量加载（LLM/ASR 配置）
│   │   ├── db/                             # SQLite 初始化、DDL 迁移、Seed 数据（新闻/初始规则）
│   │   ├── middleware/                     # JWT / DeviceToken 鉴权中间件、统一错误处理
│   │   ├── routes/                         # auth, family, alerts, bills, rules, guide, asr, news
│   │   ├── services/                       # SSE 连接管理器、AI 编排（OpenAI 兼容 Client + Prompt）
│   │   └── schemas/                        # Zod/JSON Schema 请求校验
│   ├── .env.example                        # 环境变量模板（禁止提交真实 .env）
│   └── package.json
└── docs/
    ├── adr/                                # 已有架构决策记录
    ├── spec.md                             # 本规格说明书
    └── demo-script.md                      # 验收与演示剧本
```

---

## 3. 模块功能规格

### 3.1 模块 A：看护绑定、双角色切换与权限向导

#### 3.1.1 角色初始化与桌面动态启停
1. 首次启动进入全屏大字角色选择页：“我是长辈（使用助手）” / “我是家人（守护长辈）”。
2. 选择“我是长辈”：
   - 持久化 `role = ELDER`；
   - 生成并持久化 `device_uuid`（UUID v4）；
   - 调用 `PackageManager.setComponentEnabledSetting(LauncherActivity, COMPONENT_ENABLED_STATE_ENABLED, DONT_KILL_APP)` 动态启用桌面组件；
   - 进入“儿女代配向导”（扫码绑定 + 权限体检）。
3. 选择“我是家人”：
   - 持久化 `role = FAMILY`；
   - 显式确保 `LauncherActivity` 为 `DISABLED`；
   - 进入家人登录/注册页，登录后进入家人工作台。

#### 3.1.2 看护绑定流程（扫码免注册）
```mermaid
sequenceDiagram
    participant Family as 家人端
    participant Server as 服务端 (Node.js/SQLite)
    participant Elder as 老人端

    Family->>Server: POST /api/v1/auth/register 或 /login
    Server-->>Family: 返回 family_token + family_id
    Family->>Server: POST /api/v1/family/bind-code (带 elder_nickname)
    Server-->>Family: 返回 6 位短码 + 二维码 payload (15 分钟有效)
    Note over Family,Elder: 儿女用老人机扫描二维码（或手输 6 位短码）
    Elder->>Server: POST /api/v1/elder/bind { code, device_uuid, device_model }
    Server-->>Elder: 校验一次性码，签发长期 elder_device_token + family_id
    Server-->>Family: SSE 推送 BIND_SUCCESS 事件
    Elder->>Elder: 加密存储 token，进入权限体检向导
```

#### 3.1.3 儿女代配权限体检向导（老人端）
按顺序提供 7 项状态检测卡片（绿勾=已就绪 / 红钮=去开启），每项附大字操作图解：
1. **允许受限制的设置（仅 Android 13+ 显示）**：一键跳转应用详情页，文字提示“点右上角三个点 → 允许受限制的设置”。
2. **开启无障碍服务（必需）**：检测 `AccessibilityManager` 中本服务是否启用，点击直达系统无障碍设置。
3. **设为默认极简桌面（必需）**：调用 `RoleManager.ROLE_HOME`（或隐式 HOME Intent）引导设为默认主屏幕。
4. **开启来电骚扰拦截（推荐）**：调用 `RoleManager.ROLE_CALL_SCREENING` 申请成为默认来电筛选应用。
5. **开启短信安全监测（推荐）**：动态申请 `RECEIVE_SMS`、`READ_SMS`。
6. **开启麦克风权限（必需）**：动态申请 `RECORD_AUDIO`（用于语音意图输入）。
7. **关闭电池优化与后台保活（必需）**：申请 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 并附主流国产 ROM 自启动跳转快捷入口。

#### 3.1.4 儿女维护入口（防老人误操作）
- 在极简桌面隐藏“应用抽屉”与系统设置。
- **隐藏解锁方式**：长按桌面顶部日期/时钟区域 5 秒，弹出“儿女维护验证”（输入家庭绑定时设置的 4 位数字维护 PIN，默认可由家人端查看），通过后可进入：权限体检页、临时切换回系统原桌面、查看全部已装 App、解除看护绑定。

---

### 3.2 模块 B：极简桌面（Launcher）与适老化 UI 规范

#### 3.2.1 适老化视觉与交互硬规范
- **字体**：正文/卡片副标题 ≥ `20sp`，功能按钮主标题 ≥ `26sp`，页面顶部大标题 ≥ `30sp`，禁用低于 `16sp` 的有效信息文字。
- **触控热区**：所有可点击控件最小尺寸 ≥ `64dp × 64dp`，按钮间距 ≥ `12dp`，防止误触。
- **对比度与配色**：白/浅暖灰底色配深色文字（对比度 ≥ 7:1），高危预警统一使用高饱和度警示红（`#D32F2F`）+ 粗边框，引导高亮统一使用亮橙/明黄（`#FF6D00` / `#FFD600`）。
- **防抖机制**：所有桌面按钮默认 `600ms` 防重复点击。
- **物理键行为**：桌面首页拦截返回键，防止退出 Launcher；Home 键恒定回到极简桌面第一屏。

#### 3.2.2 桌面布局（单屏为主，最多上下 2 屏）
- **顶部状态区**：大号时间/日期、天气简报（可选静态/简化）、安全守护状态绿标（显示“安全防护运行中 / 已拦截广告 X 次”）。
- **中部主交互区（黄金位置）**：超大圆形/圆角矩形 **“按住说话 / 点我问怎么操作” 语音麦克风按钮**（支持单击开始说话 + 自动静音截断，降低长按难度）。
- **高频快捷教学网格（2×2 大卡片，离线直达预置教学脚本）**：
  1. 微信发红包
  2. 微信扫一扫
  3. 微信视频通话
  4. 手机挂号
- **常用服务区（2×2 大卡片）**：
  1. 生活缴费（显示待缴/已缴红点角标）
  2. 听新闻（大字新闻阅读 + 语音朗读）
  3. 一键呼叫儿女（直接拨打绑定的紧急联系人电话）
  4. 健康提醒（P2，若裁剪则替换为“常用电话/手电筒”）

---

### 3.3 模块 C：语音意图与混合悬浮引导引擎（核心模块）

#### 3.3.1 老人意图解析双通路
1. **大图标直达（完全离线）**：点击桌面 4 个高频教学卡片，直接按 `script_id` 启动对应教学脚本，0 延迟、不依赖网络。
2. **语音输入通路**：
   - 老人点击麦克风开始录音（PCM/WAV 16kHz 单声道，最长 10 秒，带静音检测自动结束）。
   - 上传服务端 `POST /api/v1/asr/recognize` 转写为中文文本（若断网，降级调用 Android 系统 `SpeechRecognizer` 离线识别或弹出 4 个高频意图大按钮让老人点选）。
   - **意图匹配优先级**：
     1. 端侧本地关键词词典精确/模糊匹配（如“红包/转钱给孙子”→ `wx_red_packet`，“扫一扫/扫二维码”→ `wx_scan`，“视频/打视频/看孙子”→ `wx_video_call`，“挂号/看病/约医生”→ `hospital_register`）；
     2. 端侧未命中时，请求服务端 `POST /api/v1/guide/intent` 由 LLM 做语义归类：若归类到已有脚本则启动脚本，若返回 `FALLBACK` 且携带目标任务描述，则启动 **兜底教学（SoM 视觉大模型）**。

#### 3.3.2 教学脚本 JSON Schema（端侧资产 `assets/scripts/*.json`）
```json
{
  "script_id": "wx_scan",
  "title": "微信扫一扫",
  "keywords": ["扫码", "扫一扫", "扫二维码", "付钱扫码"],
  "target_package": "com.tencent.mm",
  "entry_action": "LAUNCH_APP",
  "sensitive_stop_pages": ["WalletPayUI", "RemittanceUI"],
  "steps": [
    {
      "step_id": 1,
      "narration": "第一步，请点右上角的加号按钮",
      "locators": [
        { "type": "CONTENT_DESC", "value": "更多功能按钮", "match": "CONTAINS" },
        { "type": "TEXT", "value": "更多功能按钮", "match": "EXACT" },
        { "type": "REGION_FALLBACK", "rect_ratio": [0.85, 0.03, 0.99, 0.11] }
      ],
      "expected_action": "CLICK",
      "advance_condition": {
        "type": "ANY_TEXT_APPEAR",
        "values": ["扫一扫", "发起群聊"]
      },
      "timeout_ms": 15000,
      "deviation_hint": "好像点偏了，请点右上角的加号"
    },
    {
      "step_id": 2,
      "narration": "第二步，请点菜单里的扫一扫",
      "locators": [
        { "type": "TEXT", "value": "扫一扫", "match": "EXACT" }
      ],
      "expected_action": "CLICK",
      "advance_condition": {
        "type": "WINDOW_CLASS_CONTAINS",
        "values": ["BaseScanUI", "Scan"]
      },
      "timeout_ms": 15000,
      "deviation_hint": "请看弹窗里写着“扫一扫”的这一行"
    },
    {
      "step_id": 3,
      "narration": "已经打开扫码框啦，把手机对准二维码就可以了",
      "is_terminal": true
    }
  ]
}
```

#### 3.3.3 首批 4 个预置教学脚本范围约束
| `script_id` | 场景 | 步骤边界与关键防错要求 |
|---|---|---|
| `wx_red_packet` | 微信发红包 | 1. 打开微信 → 2. 引导点击要发给的联系人（等待用户自选聊天对象）→ 3. 点右下角“+” → 4. 点“红包” → 5. 引导填金额与点“塞钱进红包”。**强制规则：一旦检测到密码键盘/支付确认页，立即结束脚本、隐藏浮层并语音提示“接下来请输入密码，注意核对金额，助手已退出保护您的隐私”。** |
| `wx_scan` | 微信扫一扫 | 1. 打开微信 → 2. 点右上角“+” → 3. 点“扫一扫” → 4. 进入相机扫描页即完成并语音播报。 |
| `wx_video_call` | 微信视频通话 | 1. 打开微信 → 2. 引导点击联系人聊天框 → 3. 点右下角“+” → 4. 点“视频通话” → 5. 点弹窗内“视频通话”发起即完成。 |
| `hospital_register` | 手机挂号 | 锁定演示机唯一固定路径（推荐：**微信 → 底部“我” → 服务 → 医疗健康 → 预约挂号**，或指定单一主流挂号 App 首页 → 预约挂号 → 选择科室），提前在演示真机抓取完整节点特征并在步骤 3~5 验证无障碍可见性；若目标页面为纯 WebView/小程序导致节点缺失，自动无缝切换至该步的 SoM 兜底教学。 |

#### 3.3.4 走偏检测与容错机制
- **前进判定**：监听 `TYPE_WINDOW_STATE_CHANGED` 与 `TYPE_WINDOW_CONTENT_CHANGED`，满足当前步 `advance_condition` 或下一跳定位器出现时自动推进；同时支持**跳步前瞻**（若老人已提前进入第 `k+1` 步界面，直接跳到 `k+1` 步）。
- **走偏纠正**：
  - 若当前前台包名脱离 `target_package` 超过 2 秒，浮层提示“您离开当前软件了”，提供一键“带我回去”大按钮（重新 `startActivity` 切回目标 App）。
  - 若在同一屏幕停留超过 `timeout_ms` 或点击了非目标控件导致进入未知页面，语音提示 `deviation_hint` 并提供“退回上一步”引导（高亮系统返回或提示按返回键）。
- **定位降级**：单步内按 `locators` 顺序尝试；若全部无障碍定位失败，且设备在线，自动调用一次 **SoM 视觉大模型兜底** 定位当前步目标。

#### 3.3.5 兜底教学（SoM + 视觉大模型）管线
用于“未预置脚本的任务”或“预置脚本单步控件失配”：
1. **敏感页熔断**：若当前包名/Activity 命中隐私黑名单（银行、支付密码、系统设置密码等），直接终止并提示“涉及隐私页面，无法看屏教学”。
2. **截屏 + 节点抽取**：调用 `AccessibilityService.takeScreenshot()` 获取 Bitmap（压缩至长边 ≤ 1080px，JPEG 质量 70%）；同时遍历当前窗口无障碍树，过滤出可见、面积 ≥ `24dp×24dp`、位于屏内且 `isClickable || isFocusable || 有明确文本` 的节点（按阅读顺序去重，上限 40 个）。
3. **SoM 编号绘制**：在截屏副本上，为每个候选节点绘制细红框与左上角高对比度黑底白字编号标签 `[1]`..`[N]`；提取精简脱敏节点表 `[{ id, text, desc, bounds }]`。
4. **请求服务端**：调用 `POST /api/v1/guide/fallback`，提交 `{ task_goal, step_history, image_base64, elements }`，设置 **8 秒超时**。
5. **响应渲染与推进**：
   - 服务端返回 `{ action: "CLICK" | "SCROLL_DOWN" | "INPUT" | "DONE" | "CANNOT_HELP", mark_id, narration, confidence }`。
   - 若为 `CLICK` 且 `mark_id` 有效，端侧直接取本地缓存中对应 `mark_id` 的真实精确 `boundsInScreen` 绘制高亮框，并播放 `narration` TTS；待老人点击导致界面稳定变化（防抖 `1.2s`）后自动触发下一轮分析（单次任务最多 8 轮防死循环）。
   - 若超时或失败，给出友好大字提示“网络有点慢，可以点下面按钮重看一次，或直接呼叫儿女”。

#### 3.3.6 悬浮引导层交互规范（`TYPE_ACCESSIBILITY_OVERLAY`）
- **高亮指示层（透传）**：设置 `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN`，全屏透明画布绘制：半透明暗色遮罩（可选仅局部高亮避免遮挡视野）、目标控件外围 `4dp` 亮橙色脉冲呼吸框 + 指向箭头。**老人点击高亮区域直接穿透到底层 App**。
- **底部旁白控制条（可交互，独立 Overlay 窗口）**：停靠屏幕底部（若目标控件在底部 25% 区域内，则自动避让漂移到屏幕顶部！），包含：大字旁白（≥ `22sp`）+ 三个大按钮：**[重听]**、**[退出教学]**、**[找儿女帮忙]**。

---

### 3.4 模块 D：广告处置引擎

#### 3.4.1 三重防误触守卫
只有同时满足以下条件时，才进入广告判定：
1. **包名白名单排除**：当前前台包名不是本 App、不是系统桌面、不是系统设置、不是电话/短信、不是银行与支付核心页面。
2. **窗口时机与特征**：
   - 场景 1（开屏广告）：第三方 App 切换至前台后的 **0 ~ 6 秒** 内；
   - 场景 2（弹窗广告）：出现新弹窗窗口（`Dialog` / 广告 SDK Activity 如含 `AdActivity`/`Splash`/`Interstitial`/`Reward` 类名特征）。
3. **防抖冷却**：同一 `(packageName, windowHash)` 在 **3 秒内最多执行 1 次自动点击**，防止连续误点穿透到业务页面。

#### 3.4.2 置信度分级与处置动作
| 级别 | 命中条件 | 处置动作 |
|---|---|---|
| **高置信度（自动点击）** | 文本/描述精确或正则匹配 `^(跳过\|关闭广告\|跳过广告)(\s*\d+[sS秒]?)?$` 或 `^\d+[sS秒]\s*跳过$`，且控件面积 ≤ 屏幕面积 6%，位于屏幕右上/左上/右下四角区域（非屏幕正中对话按钮） | 优先执行 `node.performAction(ACTION_CLICK)`；若节点 `isClickable == false` 但坐标有效，回退 `dispatchGesture` 单击中心点；弹轻提示“已帮您跳过广告”并计数 +1 |
| **中置信度（降级悬浮高亮）** | 仅命中孤立符号 `X` / `×` / `关闭`，或位于非典型位置、或广告 SDK 弹窗内存在疑似关闭按钮但无明确“跳过”文案 | **禁止自动点击**；通过悬浮引导层在该控件周围画亮橙色高亮框 + 大字提示“这里像广告关闭按钮，点这里关掉”（显示 4 秒或点击后自动消失） |
| **低置信度（忽略）** | 普通页面上的“取消/关闭/返回”按钮 | 不干预 |

---

### 3.5 模块 E：三通道诈骗防护、热更新与预警闭环

#### 3.5.1 三条监测通道能力边界
| 监测通道 | Android 实现方式 | 采集数据 | 端侧阻断/处置动作 |
|---|---|---|---|
| **短信通道** | `BroadcastReceiver` 监听 `SMS_RECEIVED` | 发件号码、短信正文（脱敏后复核） | 中/高风险立即弹出全屏/半屏强警示遮罩 + TTS 大声播报风险提示 + 上报预警事件 |
| **来电通道** | 实现 `CallScreeningService`（系统默认来电筛选角色） | 来电号码（查本地高危号码/号段库） | 高危黑名单直接 `setDisallowCall(true) + setRejectCall(true)` 拒接并弹窗告知；疑似高频境外/00/95 异常号段不强挂但弹醒目警示浮层“疑似诈骗来电，切勿转账” + 上报预警事件 |
| **屏幕文本通道** | 无障碍服务监听高危包名（微信、QQ、短信、浏览器等），按 `1500ms` 节流抽取可见文本并去重（Hash 缓存） | 聊天消息文本、页面可疑链接/转账诱导语 | 高风险立即弹出**阻断式全屏强警示浮层**（覆盖在聊天页上方，要求点击“我知道了，返回桌面”或“一键呼叫儿女”方可关闭，无法误点下方转账链接）+ TTS 播报 + 上报预警事件 |

#### 3.5.2 两阶段检测管线（本地初筛 → 大模型复核）
1. **阶段一：本地规则初筛（离线 < 100ms）**
   - 加载本地生效的 `fraud_rules.json`（含：高危号码前缀/黑名单、高危关键词组、正则模式如仿冒公检法/中奖领钱/屏幕共享/安全账户/刷单/投资高回报、可疑短链域名特征）。
   - 每条规则带权重 `score`（10~100）：
     - `总分 < 40`：安全，忽略；
     - `总分 ≥ 80`（如明确黑名单号码或多重高危组合）：**直接触发本地高危警示（不等待网络）**，并异步上报服务端落库通知家人；
     - `40 ≤ 总分 < 80`：先对文本执行**端侧正则脱敏**，再调用服务端 `POST /api/v1/fraud/review` 进行大模型复核。
2. **阶段二：服务端大模型复核（超时 6 秒）**
   - 服务端使用预设反诈 System Prompt 调用 OpenAI 兼容文本大模型，输出严格 JSON：`{ is_fraud, risk_level: "LOW"|"MEDIUM"|"HIGH", category, reason_for_elder, summary_for_family }`。
   - 若复核为 `MEDIUM` 或 `HIGH`：服务端立即写入 `alert_events` 表并通过 SSE 推送至家人端；返回结果给老人端触发对应等级警示。
   - **断网/超时兜底**：若复核接口失败但本地初筛分值 ≥ 50，端侧直接按 `MEDIUM` 风险弹出温和警示（“这条信息可能不太安全，建议问问儿女再操作”），并在网络恢复后补报预警事件。

#### 3.5.3 反诈规则热更新协议
- 端侧启动时及每隔 6 小时请求 `GET /api/v1/rules/latest?version=<current_version>`。
- 若服务端存在更高版本，返回完整规则 JSON 与 SHA-256 校验值；端侧先做 JSON Schema 与校验和验证，通过后原子写入本地文件并热重载内存规则引擎（验证失败保留旧版本）。
- 规则 JSON 示例结构：
```json
{
  "version": 3,
  "updated_at": "2026-12-05T12:00:00Z",
  "blocked_phone_prefixes": ["00", "+00", "9521"],
  "blocked_phones": ["17000000000"],
  "keyword_rules": [
    { "id": "kw_police", "pattern": "公检法|通缉令|安全账户|涉嫌洗钱", "score": 60, "category": "冒充公检法" },
    { "id": "kw_screen", "pattern": "屏幕共享|下载会议软件|远程协助转账", "score": 55, "category": "诱导屏幕共享" },
    { "id": "kw_prize", "pattern": "中奖|领红包|先交手续费|保证金", "score": 45, "category": "中奖/刷单诈骗" }
  ],
  "url_patterns": ["http://.*\\.(xyz|top|cc)/"]
}
```

---

### 3.6 模块 F：生活缴费（填单 + 家人代缴闭环）

#### 3.6.1 缴费单状态机
```mermaid
stateDiagram-v2
    [*] --> PENDING: 老人端提交缴费单
    PENDING --> PAID: 家人端确认已代缴
    PENDING --> CANCELLED: 老人撤销或家人驳回(信息有误)
    PAID --> [*]
    CANCELLED --> [*]
```

#### 3.6.2 交互规格
- **老人端**：
  1. 选择缴费类型（电费 / 水费 / 燃气费，三大图标单选）；
  2. 填写户号（自动记忆上次成功缴费的同类型户号，一键复用）与金额（数字大键盘输入，限制 `0.01 ~ 9999.99`）、可选语音备注；
  3. 点击大按钮“发给儿女帮我交”，提交后显示大字回执“已通知儿女帮忙缴费，请放心”；
  4. 首页缴费卡片与列表实时展示状态（橙色“等待儿女代缴” / 绿色“儿女已缴清”），状态变为 `PAID` 时语音播报“您的电费儿女已经帮您缴好啦”。
- **家人端**：
  1. 实时收到缴费单通知，列表展示缴费类型、户号、金额、老人备注、提交时间；
  2. 提供 **[一键复制户号]** 按钮与 **[去支付宝/微信缴费]** 快捷跳转提示；
  3. 代缴完成后点击 **[我已代缴]**（可填简短留言如“已用支付宝缴清”），或信息填错时点击 **[退回修改]** 并填写原因。

---

### 3.7 模块 G：家人模式（Family Mode）与保活通知

- **四大核心页面（底部大 Tab 导航）**：
  1. **预警中心**：按时间倒序展示所有预警事件（应用来源、通道类型、风险等级红/橙标、脱敏摘要、AI 判因），支持 **[标记已处理]** 与 **[立即给长辈打电话]**。
  2. **代缴账单**：按“待处理 / 已完成”分栏展示缴费单，完成家人代缴闭环。
  3. **看护管理**：展示已绑定老人设备在线状态（最近心跳时间）、已拦截广告/预警统计、生成新绑定二维码、查看/重置桌面维护 PIN 码、解绑设备。
- **实时通知保障机制**：
  - 家人端登录后启动 `FamilyGuardService`（Foreground Service，常驻低优先级通知“长辈看护守护中”）。
  - 优先建立 `GET /api/v1/family/events/stream`（SSE 长连接）；若连接断开，按指数退避重连并在断开期间自动切入 **5 秒短轮询** `GET /api/v1/family/sync?since=<timestamp>`。
  - 收到 `HIGH` 级预警事件时，触发 `IMPORTANCE_HIGH` 通知通道（响铃 + 震动 + 锁屏可见），确保比赛演示 3~5 秒内必达。

---

### 3.8 模块 H：新闻阅读（P1）与健康管理（P2）

- **新闻阅读（P1）**：
  - 服务端通过 SQLite `news_items` 提供 15~30 条预置/定期更新的适老资讯（民生、防骗科普、健康养生），返回纯文本正文与大标题（无复杂网页广告）。
  - 老人端提供超大字体流式列表 + 详情页顶部超大 **[语音读给我听 / 暂停朗读]** 按钮（调用离线 TTS 逐段朗读并高亮当前段落）。
- **健康管理（P2，工期缓冲模块）**：
  - 仅包含“每日用药提醒”（最多 3 组固定时间点，本地 `AlarmManager` 准点弹窗 + 语音提醒 + 大按钮“我已吃药”本地打卡），不接入硬件设备、不建复杂后端医疗档案。
  - 若 Day 21 联调评审时 P0 仍存在未闭环缺陷，立即通过配置开关 `FEATURE_HEALTH_ENABLED = false` 隐藏入口，全力保 P0。

---

## 4. 数据模型与 SQLite 表结构（服务端）

服务端使用单个 SQLite 数据库文件（`server/data/elderly.db`，开启 `PRAGMA journal_mode = WAL;` 与 `PRAGMA foreign_keys = ON;`）。

```sql
-- 1. 家庭表
CREATE TABLE families (
  id            TEXT PRIMARY KEY,          -- UUID
  name          TEXT NOT NULL,             -- 如 "张阿姨的家"
  guard_pin     TEXT NOT NULL DEFAULT '1234', -- 桌面儿女维护 4 位 PIN
  created_at    INTEGER NOT NULL           -- Unix 毫秒时间戳
);

-- 2. 家人账号表
CREATE TABLE family_users (
  id            TEXT PRIMARY KEY,
  family_id     TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  phone         TEXT NOT NULL UNIQUE,      -- 登录手机号
  password_hash TEXT NOT NULL,             -- bcrypt/scrypt 哈希
  nickname      TEXT NOT NULL,             -- 如 "女儿"
  created_at    INTEGER NOT NULL
);

-- 3. 老人设备绑定表（老人免注册，靠设备 Token 鉴权）
CREATE TABLE elder_devices (
  id              TEXT PRIMARY KEY,        -- device_uuid
  family_id       TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  elder_nickname  TEXT NOT NULL DEFAULT '长辈',
  device_model    TEXT,
  token_hash      TEXT NOT NULL UNIQUE,    -- elder_device_token 的 SHA-256
  last_heartbeat  INTEGER,                 -- 最近在线心跳时间
  ads_blocked_cnt INTEGER NOT NULL DEFAULT 0,
  created_at      INTEGER NOT NULL
);

-- 4. 一次性扫码绑定码表
CREATE TABLE bind_codes (
  code            TEXT PRIMARY KEY,        -- 6 位数字/字母短码
  family_id       TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  elder_nickname  TEXT NOT NULL DEFAULT '长辈',
  expires_at      INTEGER NOT NULL,
  used_at         INTEGER
);

-- 5. 预警事件表
CREATE TABLE alert_events (
  id              TEXT PRIMARY KEY,
  family_id       TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  device_id       TEXT NOT NULL REFERENCES elder_devices(id),
  channel         TEXT NOT NULL,           -- SMS | CALL | SCREEN
  source_app      TEXT,                    -- 包名或应用名称，如 "微信"
  risk_level      TEXT NOT NULL,           -- LOW | MEDIUM | HIGH
  category        TEXT,                    -- 诈骗分类，如 "冒充公检法"
  summary         TEXT NOT NULL,           -- 脱敏摘要
  ai_reason       TEXT,                    -- 复核理由
  status          TEXT NOT NULL DEFAULT 'UNREAD', -- UNREAD | ACKNOWLEDGED
  created_at      INTEGER NOT NULL
);
CREATE INDEX idx_alerts_family_time ON alert_events(family_id, created_at DESC);

-- 6. 生活缴费单表
CREATE TABLE bill_orders (
  id              TEXT PRIMARY KEY,
  family_id       TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  device_id       TEXT NOT NULL REFERENCES elder_devices(id),
  bill_type       TEXT NOT NULL,           -- ELECTRICITY | WATER | GAS
  account_no      TEXT NOT NULL,           -- 户号
  amount_cents    INTEGER NOT NULL,        -- 金额（单位：分，避免浮点误差）
  elder_note      TEXT,
  status          TEXT NOT NULL DEFAULT 'PENDING', -- PENDING | PAID | CANCELLED
  family_note     TEXT,
  handled_by      TEXT REFERENCES family_users(id),
  created_at      INTEGER NOT NULL,
  updated_at      INTEGER NOT NULL
);
CREATE INDEX idx_bills_family_time ON bill_orders(family_id, created_at DESC);

-- 7. 反诈规则版本表
CREATE TABLE fraud_rules (
  version         INTEGER PRIMARY KEY AUTOINCREMENT,
  rules_json      TEXT NOT NULL,
  sha256          TEXT NOT NULL,
  created_at      INTEGER NOT NULL
);

-- 8. 适老新闻表（P1）
CREATE TABLE news_items (
  id              TEXT PRIMARY KEY,
  title           TEXT NOT NULL,
  category        TEXT NOT NULL,           -- 民生 | 防骗 | 养生
  summary         TEXT NOT NULL,
  content         TEXT NOT NULL,
  published_at    INTEGER NOT NULL
);
```

---

## 5. 前后端接口契约（REST API + SSE）

### 5.1 通用约定
- **前缀**：`/api/v1`
- **鉴权头**：`Authorization: Bearer <token>`（家人端携带 JWT `family_token`，老人端携带 `elder_device_token`，服务端中间件解析 `actor_role` 与 `family_id` 强制数据隔离）。
- **统一响应格式**：
```json
{
  "code": 0,
  "message": "ok",
  "data": {},
  "request_id": "req_20261205_0001"
}
```
- **标准错误码**：`0` 成功；`40001` 参数校验失败；`40101` Token 无效或过期；`40301` 角色无权限；`40401` 资源不存在/绑定码无效；`40901` 状态流转冲突（如重复标记已缴）；`50201` 上游 AI/ASR 服务超时或异常。

### 5.2 接口清单

#### 一、认证与看护绑定
| 方法与路径 | 鉴权角色 | 请求体核心字段 | 响应 `data` 核心字段 |
|---|---|---|---|
| `POST /auth/register` | 公开 | `phone`, `password`, `nickname`, `family_name` | `family_token`, `user`, `family` |
| `POST /auth/login` | 公开 | `phone`, `password` | `family_token`, `user`, `family` |
| `POST /family/bind-code` | Family | `elder_nickname` | `code`（6位）, `qr_payload`, `expires_at` |
| `POST /elder/bind` | 公开 | `code`, `device_uuid`, `device_model` | `elder_device_token`, `family_id`, `family_name`, `guard_pin`, `emergency_phone` |
| `POST /elder/heartbeat` | Elder | `ads_blocked_delta` | `server_time`, `latest_rule_version`, `pending_bills_count` |
| `GET /family/overview` | Family | 无 | `family`, `devices[]`, `unread_alerts_count`, `pending_bills_count` |

#### 二、诈骗防护与规则热更新
| 方法与路径 | 鉴权角色 | 请求体 / 查询参数 | 响应 `data` 核心字段 |
|---|---|---|---|
| `GET /rules/latest` | Elder | Query: `version` | `has_update`, `version`, `sha256`, `rules` |
| `POST /fraud/review` | Elder | `channel`, `source_app`, `masked_content`, `local_score`, `matched_rule_ids[]` | `is_fraud`, `risk_level`, `category`, `reason_for_elder`, `alert_id`（中/高危自动落库并 SSE 推家人） |
| `POST /alerts` | Elder | `channel`, `source_app`, `risk_level`, `category`, `summary`（供本地高危直报或离线补报） | `alert_id`, `created_at` |
| `GET /alerts` | Family | Query: `status?`, `limit?` | `items[]` |
| `PATCH /alerts/:id/ack` | Family | 无 | `id`, `status: "ACKNOWLEDGED"` |

#### 三、生活缴费闭环
| 方法与路径 | 鉴权角色 | 请求体 / 查询参数 | 响应 `data` 核心字段 |
|---|---|---|---|
| `POST /bills` | Elder | `bill_type`, `account_no`, `amount_cents`, `elder_note?` | `bill`（自动 SSE 推送给家人端） |
| `GET /bills` | Elder / Family | Query: `status?` | `items[]` |
| `PATCH /bills/:id/status` | Family | `status`（`PAID`\|`CANCELLED`）, `family_note?` | `bill` |

#### 四、语音与兜底引导代理（OpenAI 兼容网关）
| 方法与路径 | 鉴权角色 | 请求体核心字段 | 响应 `data` 核心字段 |
|---|---|---|---|
| `POST /asr/recognize` | Elder | `multipart/form-data`（`audio` WAV/AMR 文件） | `text`, `duration_ms` |
| `POST /guide/intent` | Elder | `utterance`, `available_scripts[]` | `mode`（`SCRIPT`\|`FALLBACK`）, `script_id?`, `task_goal` |
| `POST /guide/fallback` | Elder | `task_goal`, `step_index`, `step_history[]`, `image_base64`（SoM 标号图）, `elements[]` | `action`（`CLICK`\|`SCROLL_DOWN`\|`INPUT`\|`DONE`\|`CANNOT_HELP`）, `mark_id?`, `narration`, `confidence` |

#### 五、家人端实时同步与新闻
| 方法与路径 | 鉴权角色 | 说明 |
|---|---|---|
| `GET /family/events/stream` | Family | SSE 事件流；推送事件类型：`NEW_ALERT`, `NEW_BILL`, `BIND_SUCCESS`, `HEARTBEAT`（每 25 秒发一次保活注释帧） |
| `GET /family/sync` | Family | Query: `since`（Unix 毫秒）；返回 `alerts[]`, `bills[]`, `devices[]`, `server_time`，用于断线补齐与短轮询降级 |
| `GET /news` | Elder | Query: `category?`, `limit?`；返回适老新闻列表 |

---

## 6. 非功能性需求与容错矩阵

### 6.1 性能与延迟 SLO
| 指标项 | 目标值 |
|---|---|
| 预置教学脚本单步定位与高亮渲染 | ≤ 300ms（100% 离线） |
| 开屏广告高置信度自动点击响应 | ≤ 500ms |
| 反诈本地初筛耗时 | ≤ 100ms（主线程零卡顿，运行在 `Dispatchers.Default`） |
| 反诈大模型复核端到端超时 | 硬超时 6s；超时按本地分值降级决策 |
| SoM 兜底教学单步端到端耗时 | 目标 ≤ 4s，硬超时 8s |
| 预警事件送达家人端延迟（保活在线） | ≤ 5s（SSE 正常情况下 ≤ 1.5s） |
| 无障碍服务常驻内存占用 | ≤ 80MB，截屏 Bitmap 用完立即 `recycle()` |

### 6.2 弱网与故障降级矩阵
| 故障场景 | 端侧兜底策略 |
|---|---|
| 现场无网络（彻底断网） | 极简桌面大图标触发 4 个预置教学脚本正常可用；广告处置正常可用；本地高危反诈规则照常拦截并缓存预警事件待联网补报；TTS 离线播报正常 |
| 外部 LLM API 限流或超时 | 兜底教学提示“当前网络繁忙，可点击重看或联系儿女”；诈骗复核降级为本地规则独立裁决 |
| 目标第三方 App 改版导致某步脚本失配 | 优先尝试备选 `locators`（含区域兜底）；仍失败且在线时自动调用一次 SoM 兜底教学接管当前步 |
| 家人端 SSE 断开 | 自动切入 5 秒短轮询，并在前台服务保活重连 |

### 6.3 国产 ROM 演示前保活 Checklist（老人机 + 家人机）
- 关闭系统电池优化（选择“无限制”）；
- 开启应用“允许后台自启动 / 允许关联启动”；
- 最近任务列表将本 App **加锁**（防止一键清理杀进程）；
- Android 13+ 已开启“允许受限制的设置”并授予无障碍服务；
- 关闭系统“自动撤销未使用应用的权限”。

---

## 7. 团队分工与 4 周研发排期

### 7.1 并行研发分工表（按 4 人标准配置；3 人团队可将模块 3 并入模块 1/2）

| 分工角色 | 负责模块与代码目录 | 核心交付物 | 接口依赖 |
|---|---|---|---|
| **成员 A：Android 核心引擎** | `accessibility/`、`overlay/`、`guide/`、`adblock/`、`assets/scripts/` | 1. 无障碍服务框架与事件总线<br>2. 透传悬浮高亮层与避让旁白条<br>3. 教学脚本引擎 + 4 个真机验证脚本<br>4. SoM 截屏打标与兜底教学联动<br>5. 三重守卫广告处置引擎 | 依赖成员 D 的 `/guide/fallback` 与 `/guide/intent` Mock/接口 |
| **成员 B：Android 桌面、业务与家人端** | `app/`、`elder/`、`family/`、`voice/`、`core/tts/`、`core/network/` | 1. 单包双角色路由与 `LauncherActivity` 动态启停<br>2. 极简桌面 + 儿女维护入口 + 7 项权限向导<br>3. 语音录音/ASR/TTS + 离线关键词匹配<br>4. 扫码绑定 + 生活缴费（老人+家人）+ 新闻阅读[P1] + 健康[P2]<br>5. 家人端工作台 + 前台保活服务 + SSE/轮询 + 本地通知 | 依赖成员 D 的认证/绑定/缴费/同步/ASR/新闻接口 |
| **成员 C：Android 反诈安全与端云联调 QA** | `fraud/`、`core/privacy/`、`assets/rules/`、测试脚本与演示剧本 | 1. 短信、来电（`CallScreeningService`）、屏幕文本三通道采集<br>2. 本地规则匹配引擎 + 正则脱敏器 + 敏感页面黑名单<br>3. 阻断式全屏反诈警示遮罩<br>4. 反诈规则热更新与原子缓存<br>5. 真机 ROM 适配测试与端到端演示验收 | 依赖成员 D 的 `/rules/latest`、`/fraud/review`、`/alerts` |
| **成员 D：服务端与 AI 编排** | `server/` 全目录、部署运维 | 1. SQLite DDL 建表、初始新闻与反诈规则 Seed<br>2. 全部 REST API 与双角色鉴权中间件<br>3. 家人端 SSE 推送管理器与增量同步接口<br>4. OpenAI 兼容协议封装 + SoM 视觉 Prompt + 反诈复核 Prompt + 云 ASR 代理<br>5. 测试环境部署与 Postman/Apifox 接口集合 | 第 3 天前必须交付 API Mock 与 JSON Schema 供端侧并行 |

### 7.2 4 周里程碑排期（28 天）
- **第 1 周（Day 1 ~ Day 7）：契约冻结与骨架贯通**
  - **Day 1~3（契约冻结节点）**：成员 D 完成 SQLite 建表、核心 API 骨架与 Mock；全员锁定教学脚本 Schema、反诈规则 Schema 与接口文档。
  - **Day 4~7**：成员 B 跑通单 APK 双角色切换、Launcher 动态启停与扫码绑定；成员 A 跑通无障碍服务 + 透传浮层 + 第 1 个脚本（微信扫一扫）；成员 C 跑通短信/来电/读屏采集与本地脱敏。
- **第 2 周（Day 8 ~ Day 14）：P0 核心链路全部联调**
  - 成员 A 完成 4 个教学脚本真机适配、SoM 截屏打标与视觉大模型兜底联调、广告三重守卫。
  - 成员 B 完成极简桌面完整 UI、语音 ASR/TTS、生活缴费老人+家人双向联调、家人端 SSE+保活通知。
  - 成员 C 完成三通道反诈 + 服务端大模型复核 + 全屏强警示 + 预警 5 秒内送达家人端闭环。
  - 成员 D 调优 SoM 视觉 Prompt 与反诈复核 Prompt，完成公网/局域网稳定部署。
- **第 3 周（Day 15 ~ Day 21）：P1 补齐、真机压力测试与降级裁决点**
  - Day 15~18：补齐规则热更新、新闻阅读 + TTS 朗读、7 项权限体检向导与儿女维护 PIN 码；在目标演示真机连续运行 24 小时验证保活与内存不泄漏。
  - **Day 21（关键裁决点 / Go-NoGo）**：按第 8 节 5 条核心用例执行全链路验收。若 P0 存在阻塞项，立即砍掉健康管理（P2）并将新闻锁定为静态预置集，集中攻坚 P0。
- **第 4 周（Day 22 ~ Day 28）：精修、容错演练与答辩准备**
  - 针对现场断网、微信小版本改动、大模型超时做故障注入测试；固化演示真机状态、录制备份演示视频（防现场极端网络故障），撰写演示剧本与答辩材料。

---

## 8. 真机端到端验收标准（Definition of Done）

项目进入可演示状态前，必须在 2 台真实 Android 11+ 手机上连续 3 次无报错通过以下 5 条端到端验收用例：

1. **用例 1：看护绑定与极简桌面接管**
   - 家人机注册建家庭并生成绑定二维码（确认家人机按 Home 键**不出现**桌面选择弹窗）；
   - 老人机选“我是长辈”，扫码完成绑定（全程无注册/无密码），通过权限体检向导开启无障碍并设为默认极简桌面；
   - 按 Home 键直达极简桌面，长按时钟 5 秒输入 PIN 可进入儿女维护页。
2. **用例 2：预置教学脚本与走偏纠正（支持断网）**
   - 在断网状态下点击极简桌面“微信扫一扫”或联网语音说“我要发红包”；
   - 悬浮高亮框准确框选目标按钮且**点击直接穿透生效**，TTS 同步清晰播报旁白；
   - 刻意点偏离开目标界面，助手在 2 秒内语音提示走偏并提供“带我回去”；
   - 发红包流程进入支付密码界面前自动退出引导并停止采屏。
3. **用例 3：未预置场景 SoM 视觉大模型兜底教学**
   - 老人语音说出未预置脚本的新任务（如“帮我把微信字体调大一点”或指定系统/第三方 App 某功能）；
   - 端侧生成 SoM 标号图上传，5 秒内返回精确控件高亮框与大字旁白，引导完成至少 2 步连续操作。
4. **用例 4：广告处置 + 三通道诈骗防护与 5 秒内家人预警**
   - 打开含开屏广告的 App：明确“跳过”按钮在 500ms 内自动跳过；无明确文案的弹窗广告降级为悬浮高亮框引导自点；在微信正常聊天页面无误触关闭。
   - 向老人机发送含诈骗诱导语的测试短信或在微信聊天页显示高危话术：端侧完成初筛与脱敏复核，立即弹出阻断式全屏警示并语音播报；**5 秒内**家人机收到带响铃的高优先级通知，点开可见结构化预警事件并可一键回拨。
   - 服务端发布新版反诈规则后，老人机拉取热更新生效（无需重装 APK）。
5. **用例 5：生活缴费填单与家人代缴闭环**
   - 老人端选择“电费”、填写户号与金额并提交缴费单（无真实扣款）；
   - 家人端 5 秒内收到新待缴通知，点击“复制户号”并标记“我已代缴”；
   - 老人端缴费单状态自动更新为“儿女已缴清”并语音播报提醒。
