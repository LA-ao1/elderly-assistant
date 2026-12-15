# 002 契约冻结：接口契约与 Mock 约定

> 冻结节点：Day 1~3　主责：D（服务端/AI）　依据：spec §5.1、§5.2、§3.3、§3.5、§6
> 关联：Issue #3；Blocked by 001 已完成（PR #2 合并进 main）
> 自本文件合入 main 起，A/B/C 三人从第 4 天起可各自对着 Mock 并行开发，接口字段与脚本/规则格式不再变动；后续变更需走 ADR 或 Issue 并经三人评审签字。

## 1. 通用约定（spec §5.1）

- 路径统一前缀 `/api/v1`；除本文件列明的接口外不得新增路径。
- 鉴权头 `Authorization: Bearer <token>`：家人端携带 `family_token`（JWT），老人端携带 `elder_device_token`；服务端中间件解析 `actor_role` 与 `family_id` 强制数据隔离。
- 所有接口统一响应包（逐字冻结）：

```json
{
  "code": 0,
  "message": "ok",
  "data": {},
  "request_id": "req_20261205_0001"
}
```

- `code=0` 成功；非 0 时 `data` 为 `null`，`message` 是面向老人/家人的温和提示，`request_id` 用于排障追踪。
- 时间字段统一 Unix 毫秒（`server_time`、`created_at`、`expires_at`、`since`）；金额统一 `amount_cents`（整数分）。
- 红线：客户端绝不放任何 API Key；上传大模型前必须端侧脱敏（`masked_content`）；缴费不碰真实资金。

## 2. 接口清单（spec §5.2 表格逐字冻结）

### 一、认证与看护绑定

| 方法与路径 | 鉴权角色 | 请求体核心字段 | 响应 `data` 核心字段 |
|---|---|---|---|
| `POST /auth/register` | 公开 | `phone`, `password`, `nickname`, `family_name` | `family_token`, `user`, `family` |
| `POST /auth/login` | 公开 | `phone`, `password` | `family_token`, `user`, `family` |
| `POST /family/bind-code` | Family | `elder_nickname` | `code`（6位）, `qr_payload`, `expires_at` |
| `POST /elder/bind` | 公开 | `code`, `device_uuid`, `device_model` | `elder_device_token`, `family_id`, `family_name`, `guard_pin`, `emergency_phone` |
| `POST /elder/heartbeat` | Elder | `ads_blocked_delta` | `server_time`, `latest_rule_version`, `pending_bills_count` |
| `GET /family/overview` | Family | 无 | `family`, `devices[]`, `unread_alerts_count`, `pending_bills_count` |

### 二、诈骗防护与规则热更新

| 方法与路径 | 鉴权角色 | 请求体/查询参数 | 响应 `data` 核心字段 |
|---|---|---|---|
| `GET /rules/latest` | Elder | Query: `version` | `has_update`, `version`, `sha256`, `rules` |
| `POST /fraud/review` | Elder | `channel`, `source_app`, `masked_content`, `local_score`, `matched_rule_ids[]` | `is_fraud`, `risk_level`, `category`, `reason_for_elder`, `alert_id`（中/高危自动落库并 SSE 推家人） |
| `POST /alerts` | Elder | `channel`, `source_app`, `risk_level`, `category`, `summary`（供本地高危直报或离线补报） | `alert_id`, `created_at` |
| `GET /alerts` | Family | Query: `status`, `limit` | `items[]` |
| `PATCH /alerts/:id/ack` | Family | 无 | `id`, `status`: `ACKNOWLEDGED` |

### 三、生活缴费闭环

| 方法与路径 | 鉴权角色 | 请求体核心字段 | 响应 `data` 核心字段 |
|---|---|---|---|
| `POST /bills` | Elder | `bill_type`, `account_no`, `amount_cents`, `elder_note`? | `bill`（自动 SSE 推送给家人端） |
| `GET /bills` | Elder / Family | Query: `status`? | `items[]` |
| `PATCH /bills/:id/status` | Family | `status`（`PAID`\|`CANCELLED`）, `family_note`? | `bill` |

### 四、语音与兜底引导代理（OpenAI 兼容网关）

| 方法与路径 | 鉴权角色 | 请求体核心字段 | 响应 `data` 核心字段 |
|---|---|---|---|
| `POST /asr/recognize` | Elder | `multipart/form-data`（`audio` WAV/AMR 文件） | `text`, `duration_ms` |
| `POST /guide/intent` | Elder | `utterance`, `available_scripts[]` | `mode`（`SCRIPT`\|`FALLBACK`）, `script_id`?, `task_goal` |
| `POST /guide/fallback` | Elder | `task_goal`, `step_index`, `step_history[]`, `image_base64`（SoM 标号图）, `elements[]` | `action`（`CLICK`\|`SCROLL_DOWN`\|`INPUT`\|`DONE`\|`CANNOT_HELP`）, `mark_id`?, `narration`, `confidence` |

### 五、家人端实时同步与新闻

| 方法与路径 | 鉴权角色 | 请求体/查询参数 | 响应 `data` 核心字段 |
|---|---|---|---|
| `GET /family/events/stream` | Family | SSE 事件流；推送事件类型 `NEW_ALERT`, `NEW_BILL`, `BIND_SUCCESS`, `HEARTBEAT`（每 25 秒发一次保活注释帧） | 事件流 |
| `GET /family/sync` | Family | Query: `since`（Unix 毫秒） | `alerts[]`, `bills[]`, `devices[]`, `server_time`；用于断线补偿与轮询降级 |
| `GET /news` | Elder | Query: `category`, `limit` | 适老新闻列表 |

> 口径说明：spec §5.2 表格共 20 条路径，加上 001 已交付的 `GET /api/v1/health` 共 21 条；任务卡「22 个接口」口径另计入 SSE 流的 4 类事件帧集合（本文件 §5 冻结）。以 spec §5.2 表格为逐字验收依据；若评审认定需补第 22 条独立路径，须走 ADR 补充。
> 001 实现备注：`POST /elder/heartbeat` 现额外返回 `ads_blocked_cnt`（累计广告拦截数），属 `data` 附加字段，不违反本契约核心字段，004 收紧鉴权时一并复核。

## 3. 统一错误码表（覆盖四类必测场景）

| code | 含义 | HTTP | 覆盖场景 | 端侧处理 |
|---|---|---|---|---|
| `0` | 成功 | 200 | — | — |
| `40001` | 参数校验失败 | 400 | 字段缺失/格式错 | 温和提示重试 |
| `40101` | Token 无效或过期 | 401 | **鉴权失败** | 跳登录/重新绑定 |
| `40301` | 角色无权限 | 403 | 老人端访问家人端接口 | 提示「请联系家人」 |
| `40401` | 资源不存在/绑定码无效 | 404 | **码过期**（绑定码 6 位过期） | 提示重新生成二维码 |
| `40901` | 状态流转冲突 | 409 | 重复标记已缴 | 刷新列表 |
| `42901` | 限流 | 429 | **限流**（AI/ASR 上游限流） | 退避重试，降级本地规则 |
| `50201` | 上游 AI/ASR 服务超时或异常 | 502 | **复核超时**（6s 硬超时）/ASR 失败 | 按本地分值降级决策 |

> `42901` 为 002 补充定义（spec §5.1 未列），用于满足验收的「限流」一类，需三人评审确认后生效；其余错误码逐字取自 spec §5.1。

## 4. 超时与降级约定（spec §6.1 / §6.2）

| 项 | 约定 |
|---|---|
| 反诈大模型复核端到端 | **硬超时 6s**，超时按本地分值降级决策 |
| SoM 视觉教学单步 | 目标 ≤ 4s，**硬超时 8s** |
| 预警事件送达家人端 | ≤ 5s（SSE 正常 ≤ 1.5s） |
| 反诈本地初筛 | ≤ 100ms，主线程零卡顿 |
| 预置脚本单步定位高亮 | ≤ 300ms（100% 离线） |
| 开屏广告自动点击响应 | ≤ 500ms |
| 家人端 SSE 断开 | 自动切入 **5 秒轮询** `GET /family/sync?since=...`，前台服务保活重连 |
| 外部 LLM 限流/超时 | 兜底教学按本地话术与降级决策处理，不阻塞端侧 |
| 现场无网络 | 4 个预置教学脚本、广告处置、本地高危反诈规则照常可用，预警事件缓存待联网补报 |

## 5. SSE 样例流与 25 秒保活帧

```text
: keep-alive（每 25 秒一帧注释帧，不计为事件）

event: NEW_ALERT
data: {"alert_id":"alt_001","risk_level":"HIGH","category":"冒充公检法","summary_for_family":"疑似冒充公检法来电","created_at":1796460557128}

event: NEW_BILL
data: {"bill_id":"bil_001","bill_type":"ELECTRICITY","amount_cents":12800}

event: BIND_SUCCESS
data: {"family_id":"fam_001","elder_nickname":"奶奶"}

event: HEARTBEAT
data: {"server_time":1796460557128}
```

- 事件类型冻结为 `NEW_ALERT` / `NEW_BILL` / `BIND_SUCCESS` / `HEARTBEAT` 四类，不得新增而不走 ADR。
- 保活帧是注释行 `:`，**不算事件**；端侧 25 秒未收到任何帧即判定断线并触发轮询降级。

## 6. Mock 实现与接口集合约定

- Mock 必须能**脱离真实服务端独立运行**：断网或服务端未启动时，A/B/C 仍可对着 Mock 开发（验收要求）。
- 每个 Mock 响应必须包在 §1 的统一响应结构内，`data` 字段与 §2 表格**逐字一致**。
- Apifox / Postman 集合另见 `docs/contracts/postman-collection.json`，一键跑通全部 Mock；四类错误码场景（鉴权失败、码过期、复核超时、限流）各需一个 Mock 用例。
- 客户端绝不放 API Key；大模型/ASR 代理的密钥只存在于服务端 `.env`（不入库）。

## 7. Schema 与样例校验

- `script.schema.json`（教学脚本）、`rules.schema.json`（反诈规则）为唯一定稿。
- 4 个脚本样例 `wx_red_packet` / `wx_scan` / `wx_video_call` / `hospital_register` 须通过 `script.schema.json` 校验。
- 规则样例须通过 `rules.schema.json` 校验，并附 SHA-256 校验值；端侧校验失败保留旧版本（spec §3.5.3）。
- 热更新节奏：端侧启动时及每隔 6 小时请求 `GET /rules/latest?version=<current_version>`。

## 8. 待办：三人评审签字（002 验收标准）

- [ ] A 确认教学脚本 Schema 与 4 个脚本样例
- [ ] B 确认接口字段、Android 调用方式与 SSE 降级
- [ ] C 确认反诈规则 Schema、错误码表与降级矩阵

> 此项须 A/B/C 三人参与，D 无法代签；签字完成前 002 不关单。

---
冻结人：D（KKong1208）　分支：`feature/002-contract`
