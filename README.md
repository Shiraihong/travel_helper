# Travel Helper · 旅行助手后端

> 基于 **Spring Boot 3.5 + Spring AI 1.1** 的智能旅行助手后端：通过 `ChatClient` 接入 OpenCode Go（DeepSeek V4.1 Flash），支持多角色对话、同步/SSE 流式输出、联网搜索、天气与高德地图工具、多轮记忆、用户偏好持久化，以及带天气/POI 的结构化行程输出。

**目录**

- [1. 项目简介](#1-项目简介)
- [2. 技术栈](#2-技术栈)
- [3. 架构](#3-架构)
- [4. 快速开始](#4-快速开始)
- [5. 配置](#5-配置)
- [6. API 文档](#6-api-文档)
- [7. 工具系统](#7-工具系统)
- [8. 多轮对话记忆](#8-多轮对话记忆)
- [9. 用户偏好](#9-用户偏好)
- [10. 结构化行程 TripPlan](#10-结构化行程-tripplan)
- [11. 测试](#11-测试)
- [12. 项目结构](#12-项目结构)
- [13. 已知限制与 Roadmap](#13-已知限制与-roadmap)
- [14. 常见问题排查](#14-常见问题排查)
- [15. 开发笔记](#15-开发笔记)
- [16. 延伸阅读](#16-延伸阅读)

---

## 1. 项目简介

Travel Helper 是一个面向个人使用的旅行规划后端。它把大模型、工具调用、记忆和用户偏好组合起来，给出可执行的旅行建议。

**核心能力**

- **多角色对话**：`travel-advisor`（旅行规划）、`food-guide`（美食推荐）、`translator`（翻译）；提示词集中配置在 `application.yml`，可自由扩展。
- **同步 + 流式**：`GET /api/chat` 一次性返回；`GET /api/chat/stream` 通过 SSE 逐块推送。
- **工具调用**：Tavily 联网搜索、Open-Meteo 天气、高德地图 POI/地理编码/逆地理编码，模型按需调用。
- **结构化行程**：`GET /api/chat/trip-plan` 先调用天气/地图工具，再用 `.entity(TripPlan.class)` 返回带 `weather` / `pois` 的 JSON。
- **多轮记忆**：按 `conversationId` 共享/隔离上下文，JDBC 落库到 H2 或 Neon，滑动窗口 + 定时清理过期会话。
- **用户偏好**：主表 + 兴趣/忌口子表；PATCH 合并更新；聊天自动注入；聊天后异步抽取新偏好。
- **安全边界**：system prompt 只来自受信任配置；用户消息、临时偏好和已保存偏好仅作为数据变量注入模板，降低 prompt 注入风险。
- **测试与文档**：JUnit/Mockito/MockMvc 单元测试、Postman 集合（含对话式工具测试）、完整测试方案。

---

## 2. 技术栈

| 类别 | 技术 | 版本 / 说明 |
|------|------|-------------|
| 语言 | Java | 21 |
| 框架 | Spring Boot | 3.5.15 |
| AI 框架 | Spring AI | 1.1.8 |
| 模型接入 | `spring-ai-starter-model-openai` | OpenAI 兼容协议 |
| 大模型 | DeepSeek V4.1 Flash | 通过 OpenCode Go 接入 |
| 数据库 | H2（默认）/ Neon PostgreSQL（可选） | JPA + Hibernate + Spring AI JDBC ChatMemory |
| 天气 | Open-Meteo | 免 Key，非商用免费 |
| 地图 | 高德 Web 服务 | 中国大陆 POI / 地理编码 / 逆地理编码 |
| 联网搜索 | Tavily Search API | 海外地点、实时信息、攻略 |
| 构建 | Maven | 3.9+ |
| 测试 | JUnit 5 + Mockito + Spring Test + MockMvc + AssertJ | 外部 HTTP 用 `MockRestServiceServer` 拦截 |

---

## 3. 架构

### 3.1 组件架构

```mermaid
flowchart LR
    FE[客户端 / curl / Postman]

    subgraph Backend[Spring Boot 后端]
        Ctrl[ChatController<br/>/api/chat, /stream, /trip-plan, /plan]
        PrefCtrl[UserPreferenceController<br/>/api/preferences]
        CC[Spring AI ChatClient]
        CM[OpenAiChatModel<br/>ToolCallingManager]
        Tools[工具集<br/>getWeather / searchPOI / search ...]
        Mem[ChatMemory<br/>MessageWindowChatMemory]
        Pref[UserPreferenceService<br/>异步偏好抽取]
        DB[(H2 / Neon)]
    end

    LLM[(OpenCode Go<br/>DeepSeek V4.1 Flash)]
    Weather[(Open-Meteo)]
    Amap[(高德地图)]
    Tavily[(Tavily)]

    FE -->|HTTP| Ctrl
    FE -->|HTTP| PrefCtrl
    Ctrl --> CC
    CC --> CM --> LLM
    CM <-->|tool_calls| Tools
    Tools --> Weather
    Tools --> Amap
    Tools --> Tavily
    Ctrl --> Mem --> DB
    Ctrl --> Pref --> DB
    PrefCtrl --> Pref
```

### 3.2 一次同步请求的时序

```mermaid
sequenceDiagram
    autonumber
    participant C as 客户端
    participant Ctrl as ChatController
    participant CC as ChatClient
    participant CM as OpenAiChatModel
    participant T as 工具
    participant L as OpenCode Go

    C->>Ctrl: GET /api/chat?message=&role=&conversationId=&userId=
    Ctrl->>Ctrl: role → system prompt；拼接用户数据模板；读取已保存偏好
    Ctrl->>CC: prompt(...).call().content()
    CC->>CM: call(Prompt + tools + memory advisor)
    CM->>L: OpenAI 兼容请求 + x-opencode-session
    L-->>CM: tool_calls（可选）
    CM->>T: 反射执行 @Tool 方法
    T-->>CM: 工具结果文本
    CM->>L: 回填工具结果并再次请求
    L-->>CM: 最终 ChatResponse
    CM-->>CC: 文本内容
    CC-->>Ctrl: content
    Ctrl-->>C: 200 JSON {conversationId, content}；异步抽取偏好
```

---

## 4. 快速开始

### 4.1 前置条件

- **JDK 21**（必须；Spring Boot 3.5 / 文本块等语法要求 21，JDK 8 会编译失败）
- Maven 3.9+
- OpenCode Go API Key（必填）
- Tavily API Key（联网搜索/海外地点功能需要）
- 高德 Web 服务 Key（中国大陆地图功能需要）
- Open-Meteo **不需要 Key**

> IDEA 中若报 `unclosed string literal` / `source 8 不支持文本块`，通常是 Maven Runner 使用了 JDK 8。请在 `Settings → Build Tools → Maven → Runner` 和 `Project SDK` 中都选择 JDK 21。

### 4.2 设置环境变量并启动

```powershell
# PowerShell
$env:OPENCODE_API_KEY = "你的 OpenCode Go API Key"
$env:TAVILY_API_KEY   = "你的 Tavily API Key"
$env:AMAP_KEY         = "你的高德 Web 服务 Key"

mvn spring-boot:run
```

```bash
# macOS / Linux
export OPENCODE_API_KEY="你的 OpenCode Go API Key"
export TAVILY_API_KEY="你的 Tavily API Key"
export AMAP_KEY="你的高德 Web 服务 Key"

mvn spring-boot:run
```

启动成功后默认端口 **8081**（`application.yml` 的 `server.port`）。

验证：

```bash
curl "http://localhost:8081/api/chat?message=你好"
```

### 4.3 数据库：默认 H2，可选 Neon

已接入 JDBC + HikariCP。

- **默认**：本地 H2 文件库 `./data/travelhelper`，跨重启保留，无需环境变量；数据库文件在 `data/`，已加入 `.gitignore`。
- **多轮记忆**：由 `JdbcChatMemoryRepository` 写入 `SPRING_AI_CHAT_MEMORY` 表，外层 `MessageWindowChatMemory` 做滑动窗口。
- **偏好表**：JPA/Hibernate `ddl-auto=update` 自动建表。

需要连接 Neon / PostgreSQL 时，激活 `neon` profile：

```powershell
$env:DATABASE_URL = "postgresql://user:password@host/neondb?sslmode=require"
mvn spring-boot:run -Dspring-boot.run.profiles=neon
```

`application-neon.yml` 会自动补 `jdbc:` 前缀。冒烟测试：`DatasourceSmokeTest` 验证 H2；`NeonSmokeTest` 仅在设置了 `DATABASE_URL` 时运行，否则跳过。

### 4.4 H2 Web 控制台

启动后打开 `http://localhost:8081/h2-console`：

| 项 | 值 |
|---|---|
| JDBC URL | `jdbc:h2:file:./data/travelhelper` |
| User Name | 留空（先把默认的 `sa` 删掉） |
| Password | 留空 |

常用 SQL：

```sql
SELECT * FROM USER_PREFERENCE;
SELECT * FROM USER_PREFERENCE_INTEREST;
SELECT * FROM USER_PREFERENCE_DIETARY;
SELECT * FROM SPRING_AI_CHAT_MEMORY ORDER BY "timestamp" DESC LIMIT 20;
```

注意：

- 控制台运行在应用进程内，可直接连同一个文件库；
- `web-allow-others: false` 只允许本机访问；它没有登录鉴权，**生产环境必须 `enabled: false`**；
- 外部工具（如 DBeaver）在应用运行时连同一文件，需要改成 `jdbc:h2:file:./data/travelhelper;AUTO_SERVER=TRUE`；
- 表/字段中文注释由实体上的 Hibernate `@Comment` 生成，新建表自动带上；旧库可在控制台执行 `src/main/resources/db/comment-user-preference-h2.sql` 补齐。

### 4.5 Postman

导入 `travel_helper_backend/postman/travel-helper.postman_collection.json`，集合变量默认：

| 变量 | 默认值 | 说明 |
|---|---|---|
| `baseUrl` | `http://localhost:8081` | 服务地址 |
| `userId` | `dev-user` | 开发期用户标识 |
| `conversationId` | `session-A` | 多轮记忆会话 ID |

请求共 22 个（编号 01~21，含 04b）：01~11 覆盖偏好与基础聊天，12~21 覆盖天气/地图/结构化行程/多轮记忆/错误码，并内置 Tests 断言。详见 [postman/README.md](travel_helper_backend/postman/README.md)。

---

## 5. 配置

### 5.1 环境变量

| 变量名 | 说明 | 是否必填 | 示例 |
|--------|------|:--------:|------|
| `OPENCODE_API_KEY` | OpenCode Go API Key | ✅ 必填 | `sk-...` |
| `TAVILY_API_KEY` | Tavily 联网搜索 Key | 推荐（海外/实时信息） | `tvly-xxxxxx` |
| `AMAP_KEY` | 高德 **Web 服务** Key | 推荐（中国大陆地图） | 高德控制台创建 |
| `DATABASE_URL` | Neon PostgreSQL 连接串 | ❌ 仅 `neon` profile | `postgresql://user:pass@host/neondb?sslmode=require` |

> 高德 Key 类型选「Web 服务」，不要用 JS API Key；所有 Key 只放后端环境变量。

### 5.2 `application.yml` 关键配置

| 配置项 | 当前值 / 默认值 | 说明 |
|--------|----------------|------|
| `server.port` | `8081` | 服务端口 |
| `spring.ai.openai.base-url` | `https://opencode.ai/inference/go/openai` | OpenCode Go OpenAI 兼容入口 |
| `spring.ai.openai.chat.completions-path` | `/v1/chat/completions` | 完整地址 = base-url + 该路径 |
| `spring.ai.openai.chat.options.model` | `deepseek-v4.1-flash` | 模型名 |
| `travel-helper.chat.session-header-enabled` | `true` | 追加 `x-opencode-session`，否则 Go 通道 400 |
| `travel-helper.memory.max-messages` | `20` | 每个会话保留的最大消息条数 |
| `travel-helper.memory.expire-days` | `7` | 会话过期天数（每天 02:00 清理） |
| `travel-helper.preference.extract-from-chat.enabled` | `true` | 聊天后异步抽取偏好 |
| `travel-helper.auth.dev-user-id` | `dev-user` | 本地开发兜底用户 |
| `travel-helper.auth.allow-user-id-param` | `true` | 开发期允许 `?userId=`，上线应关闭 |
| `open-meteo.base-url` | `https://api.open-meteo.com` | 天气预报接口域名 |
| `open-meteo.geocoding-base-url` | `https://geocoding-api.open-meteo.com` | 城市地理编码独立域名（**不能用错**） |
| `amap.base-url` | `https://restapi.amap.com` | 高德 Web 服务 |
| `tavily.base-url` | `https://api.tavily.com` | Tavily 搜索 |

> SSE 超时时间在 `ChatController.SSE_TIMEOUT_MS` 中设置为 **180 秒**，用于兼容模型 + 多轮工具调用的耗时。

---

## 6. API 文档

### 6.1 同步对话 `GET /api/chat`

一次性返回 AI 的完整文本回复。

**请求参数**

| 参数 | 类型 | 必填 | 说明 |
|------|------|:----:|------|
| `message` | string | ✅ | 用户问题 |
| `role` | string | ❌ | `travel-advisor` / `food-guide` / `translator`；不传则不带 system prompt |
| `prefs` | string | ❌ | 本次请求的临时偏好，作为数据注入，不写回库 |
| `conversationId` | string | ❌ | 多轮记忆会话 ID；不传则生成 UUID 并在响应中返回 |
| `userId` | string | ❌ | 用户标识，用于读取跨会话偏好；不传则用认证主体或 `dev-user-id` |

**响应**：`200 application/json`

```json
{
  "conversationId": "6b8e...-uuid",
  "content": "AI 回复文本"
}
```

**示例**

```bash
# 不带角色
curl "http://localhost:8081/api/chat?message=推荐一个成都3日游行程"

# 带角色 + 临时偏好
curl "http://localhost:8081/api/chat?message=帮我规划行程&role=travel-advisor&prefs=出发地北京,3天,预算2000,2人,喜欢美食"

# 多轮对话：同一 conversationId 共享上下文
curl "http://localhost:8081/api/chat?message=我想去东京玩3天&role=travel-advisor&conversationId=user-1"
curl "http://localhost:8081/api/chat?message=那第二天怎么安排&conversationId=user-1"
```

### 6.2 流式对话 `GET /api/chat/stream`

以 SSE（Server-Sent Events）逐块推送回复。

- 请求参数与 `/api/chat` 一致。
- 响应 `Content-Type: text/event-stream`。
- **SSE 超时 3 分钟**：超时、客户端断开或上游异常时，后端取消 Reactor 上游订阅，发送 `event: error` 后正常结束连接，不再抛 `AsyncRequestTimeoutException`。

正常数据格式：

```text
data: 你好
data: ，这是成都行程建议……
```

超时/失败时会收到：

```text
event:error
data:回复超时，请稍后重试。
```

**示例**

```bash
curl -N "http://localhost:8081/api/chat/stream?message=介绍大阪3天行程&role=travel-advisor"
```

### 6.3 结构化行程 `GET /api/chat/trip-plan`

先让模型调用 `WeatherTools` / `AmapTools`（海外 POI 走 `search`），再综合工具结果，用 `.entity(TripPlan.class)` 返回结构化行程对象。

**请求参数**

| 参数 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `message` | string | ✅ | 用户问题，如「成都3天怎么玩」 |

**响应**：`200 application/json`

```json
{
  "destination": "成都",
  "days": 3,
  "attractions": ["宽窄巷子", "熊猫基地"],
  "weather": [
    {
      "date": "2026-12-15",
      "weather": "多云",
      "tempMin": 5.0,
      "tempMax": 12.0,
      "wind": "微风"
    }
  ],
  "pois": [
    {
      "name": "宽窄巷子",
      "address": "四川省成都市青羊区金河路口",
      "type": "景点",
      "location": "104.053,30.663"
    }
  ]
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `destination` | string | 目的地城市 |
| `days` | integer | 行程天数；用户未说明时由模型给合理默认值 |
| `attractions` | string[] | 推荐景点名称 |
| `weather` | object[] | 天气数组：`date / weather / tempMin / tempMax / wind` |
| `pois` | object[] | POI 数组：`name / address / type / location` |

说明：

- `location` 为「经度,纬度」；高德来源为 **GCJ-02**，没有坐标时为空；
- 高德仅覆盖中国大陆，海外 POI（东京/浅草寺）由工具提示模型改用 `search` 联网搜索；
- 天气/POI 工具失败或无数据时对应数组返回 `[]`，不编造；
- `TripPlan` 构造时自动把 `null` 集合转成空数组，避免响应出现 `null`。

### 6.4 旧版纯结构化输出 `GET /api/chat/plan`

不调用工具、不带记忆 advisor 的纯净 `ChatClient`，仅用于演示 `.responseEntity(TripPlan.class)` 结构化输出。响应同样包含 `TripPlan` 字段，但 `weather` / `pois` 允许为空数组。

```bash
curl "http://localhost:8081/api/chat/plan?message=成都3日游"
```

### 6.5 用户偏好接口 `/api/preferences`

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/api/preferences?userId=dev-user` | 读取偏好；无记录返回空视图（不是 404） |
| `PATCH` | `/api/preferences?userId=&conversationId=` | 合并更新（推荐）；无记录自动创建 |
| `POST` | `/api/preferences?userId=&conversationId=` | 与 PATCH 完全一致的别名 |
| `DELETE` | `/api/preferences?userId=` | 删除该用户全部偏好，返回 `204` |

**请求体字段（`PreferencePatch`）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `departureCity` / `destinationCity` | string | 出发地 / 目的地 |
| `pace` | enum | `RELAXED` / `BALANCED` / `PACKED` |
| `companionType` | enum | `SOLO` / `COUPLE` / `FAMILY` / `FRIENDS` / `COLLEAGUES` |
| `adultCount` / `childCount` | integer | 成人数 / 儿童数 |
| `budgetLevel` | enum | `ECONOMY` / `COMFORT` / `LUXURY` |
| `budgetNote` | string | 预算补充说明（如「不含机票」） |
| `interests` / `dietary` | string[] | 兴趣 / 忌口 |
| `clearFields` | string[] | 清空标量：`departureCity` / `destinationCity` / `pace` / `companion` / `budget` |

**合并语义：null / [] / clearFields 三态**

| 输入 | 行为 |
|---|---|
| 标量 `null` 或不传 | 不改（本轮没提） |
| 集合 `null` 或不传 | 不改 |
| 集合 `[]` | 清空该集合 |
| 集合 `[a,b]` | 整体替换 |
| `clearFields: ["budget"]` | 清空对应标量 |

**示例**

```powershell
# 读取
curl.exe "http://localhost:8081/api/preferences?userId=dev-user"

# 合并更新
curl.exe -X PATCH "http://localhost:8081/api/preferences?userId=dev-user&conversationId=session-A" `
  -H "Content-Type: application/json" `
  -d '{"departureCity":"北京","destinationCity":"東京","pace":"RELAXED","budgetLevel":"COMFORT","interests":["美食"],"dietary":["不吃辣"]}'

# 只改预算（其他字段保留）
curl.exe -X PATCH "http://localhost:8081/api/preferences?userId=dev-user" `
  -H "Content-Type: application/json" -d '{"budgetLevel":"LUXURY"}'

# 清空节奏和预算
curl.exe -X PATCH "http://localhost:8081/api/preferences?userId=dev-user" `
  -H "Content-Type: application/json" -d '{"clearFields":["pace","budget"]}'

# 删除
curl.exe -X DELETE "http://localhost:8081/api/preferences?userId=dev-user"
```

### 6.6 错误响应

| 状态码 | 场景 |
|:------:|------|
| `400` | `role` 不存在（`未知的角色: xxx`）；请求参数缺失 |
| `500` | 模型调用异常 / 未配置 API Key 等 |
| SSE `event:error` | 流式回复超时或上游失败；连接仍会正常结束 |

---

## 7. 工具系统

### 7.1 工具清单

| 工具 | 作用 | 数据源 | 覆盖 / 坐标系 |
|---|---|---|---|
| `search` | 联网搜索攻略、实时信息、海外地点 | Tavily | 全球 |
| `getCurrentTime` | 当前日期时间 | 本地 | - |
| `getWeather` | 城市名 → 当前天气 + 未来 3 天 | Open-Meteo | 全球（WGS-84） |
| `getWeatherByCoordinates` | 经纬度 → 当前天气 + 未来 3 天 | Open-Meteo | 全球（WGS-84） |
| `searchPOI` | 关键词/泛词 → 前 3 条 POI | 高德 | 中国大陆（GCJ-02） |
| `geocodeAddress` | 结构化地址 → 坐标 | 高德 | 中国大陆（GCJ-02） |
| `reverseGeocode` | 坐标 → 地址 | 高德 | 中国大陆（GCJ-02） |

工具注册情况：

- `chatClient`（`/api/chat`、`/api/chat/stream`）：`search`、`getCurrentTime`、`getWeather`、`getWeatherByCoordinates`、`searchPOI`、`geocodeAddress`、`reverseGeocode`；
- `tripPlanChatClient`（`/api/chat/trip-plan`）：`search`、`getWeather`、`getWeatherByCoordinates`、`searchPOI`、`geocodeAddress`、`reverseGeocode`；
- `plainChatClient`（`/api/chat/plan`）：不注册工具。

### 7.2 天气：Open-Meteo

Open-Meteo 免 Key，但免费额度仅限**非商业用途**。它有两个不同域名，配置和代码已分开：

```yaml
open-meteo:
  # 天气预报
  base-url: https://api.open-meteo.com
  # 城市地理编码（独立域名，用错会 404）
  geocoding-base-url: https://geocoding-api.open-meteo.com
```

流程：

1. `getWeather(city)`：城市名先走 `geocoding-api.open-meteo.com/v1/search`，拿到经纬度；
2. 再用 `api.open-meteo.com/v1/forecast` 查 `current_weather` 和未来 3 天预报；
3. 输出中文友好文本，包含天气现象、温度、风速/风向、未来 3 天和降水概率。

细节：

- 支持「`Tokyo, JP`」写法拆分国家代码；
- 中文名查不到时自动尝试英文名；
- 重名地点（如「朝阳」）不强行猜测，返回候选并要求补充省份/城市；
- `getWeatherByCoordinates` 使用 WGS-84 坐标，直接查预报；
- 任何异常都返回友好兜底文案，不向模型抛异常。

### 7.3 地图：高德 Web 服务

高德仅覆盖中国大陆，坐标系为 **GCJ-02**；免费额度有限（个人认证：基础 LBS 15 万/月、搜索 5,000/月），请按需调用。

`searchPOI(keyword, city)` 规则：

- 具体地点（如「故宫」「宽窄巷子」）走 `keywords`，`city` 可选；
- 泛词必须带 `city`，工具会映射为高德 `types` 并用 `citylimit=true` 严格限制城市：

| 泛词 | 高德 `types` |
|---|---|
| 好吃的 / 美食 / 餐厅 / 饭店 / 餐馆 / 吃饭 / 小吃 | `050000`（餐饮服务） |
| 景点 / 风景 / 好玩 / 旅游景点 / 景区 | `110000`（风景名胜） |
| 酒店 / 住宿 / 宾馆 / 旅馆 / 民宿 | `100000`（住宿服务） |

- 泛词不带 `city` 时，工具直接提示「请补充城市」，不浪费 API 调用；
- 只取 `offset=3` 前 3 条，`extensions=base` 精简上下文；
- 高德返回空结果且带候选城市时，提示补充城市；否则返回「未找到」并提示海外地点改用 `search`。

**QPS / 错误处理**

高德限流通常不是 HTTP 429，而是 **HTTP 200 + JSON `status=0`**，通过 `infocode` 判断：

- 可重试：`10014`、`10015`、`10016`、`10019`、`10020`、`10021`、`10029`，以及网关层 HTTP 429/503；
- 工具内部最多额外重试 2 次，退避 500ms、1000ms；
- 仍失败返回「QPS 超限，请稍后再试」等友好文本，不抛异常；
- `10004`（每分钟过频）、`10003/10044/10045`（日额度用完）、Key/权限/余额问题不重试，直接返回对应提示。

**海外地点**

高德不覆盖东京、浅草寺等海外地点。系统提示词要求模型遇到海外 POI 改用 `search` 联网搜索；若误调 `searchPOI`，工具也会返回提示。

### 7.4 联网搜索：Tavily

- 5 秒独立超时（只作用于 `tavilySearchRestClient`，不影响 LLM HTTP 客户端）；
- 失败最多额外重试 2 次，每次间隔 1 秒；
- 最多返回 5 条结果：标题、链接、250 字以内摘要；
- 按域名去重并保留 score 最高的一条，过滤 `score < 0.5` 的低相关结果；
- 空结果返回「未找到相关内容」；最终失败返回友好兜底，让模型如实说明而非编造；
- 未配置 `TAVILY_API_KEY` 时直接提示。

### 7.5 工具容错原则

- 工具方法**永不抛异常**，内部 `catch` 并返回可读文本，避免打断 tool-calling 循环；
- 区分瞬时错误（限流/超时/5xx，可有限重试）与确定性错误（参数非法/Key 无效/额度用完，不重试）；
- 空结果不机械重试，优先提示改写关键词或补充城市；
- 重试要克制：按次计费的 API，每次重试都在消耗额度。

---

## 8. 多轮对话记忆

### 8.1 Spring AI ChatMemory 机制

| 接口 / 类 | 职责 |
|---|---|
| `ChatMemory` | 面向使用方：`add(conversationId, Message)`、`get(conversationId)`、`clear(conversationId)` |
| `ChatMemoryRepository` | 底层存储：`findConversationIds()`、`findByConversationId()`、`saveAll()`、`deleteByConversationId()` |
| `MessageWindowChatMemory` | 包装 repository，施加「最近 N 条」滑动窗口 |
| `MessageChatMemoryAdvisor` | 拦截调用：调用前读历史、写 user；调用后写 assistant |

每完成一轮对话，持久化 1 条 user + 1 条 assistant = 2 条消息。

本项目装配（`ChatMemoryConfig`）：

```java
@Bean
ChatMemory chatMemory(ChatMemoryProperties properties, ChatMemoryRepository repo) {
    return MessageWindowChatMemory.builder()
            .chatMemoryRepository(repo)
            .maxMessages(properties.getMaxMessages())
            .build();
}
```

### 8.2 conversationId 设计

- **同一 ID = 共享上下文**；不同 ID = 完全隔离；
- **不传 = 后端生成 UUID**，并在响应 `conversationId` 返回，客户端应保存并在后续请求回传；
- `conversationId` 也是 OpenCode Go 的 `x-opencode-session` 值；
- 记忆窗口和过期清理都按 `conversationId` 粒度执行。

```bash
# 第一轮：拿到响应里的 conversationId
curl "http://localhost:8081/api/chat?message=推荐成都3日游"

# 第二轮：原样回传，续上上下文
curl "http://localhost:8081/api/chat?message=第2天想去熊猫基地&conversationId=<上一步的id>"
```

### 8.3 持久化与滑动窗口

- `InMemoryChatMemoryRepository`：零依赖，但重启丢失、多实例不共享，仅适合测试/演示；
- `JdbcChatMemoryRepository`：**本项目选择**，落库到 `SPRING_AI_CHAT_MEMORY`，跨重启保留、支持 H2/PostgreSQL。

表结构：

| 列 | 说明 |
|---|---|
| `conversation_id` | 会话 ID |
| `content` | 消息内容 |
| `type` | `USER` / `ASSISTANT` / `SYSTEM` / `TOOL` |
| `timestamp` | 写入时间 |

建表由 `spring.ai.chat.memory.repository.jdbc.initialize-schema=always` 管理。H2 文件库 `jdbc:h2:file:` 不被视为 embedded，默认模式会跳过建表，因此必须设为 `always`；Spring AI 已设置 `continue-on-error=true`，重复启动不会因「表已存在」失败。

**上下文裁剪策略对比**

| 策略 | 优点 | 缺点 | 复杂度 |
|---|---|---|---|
| **滑动窗口（当前）** | 简单、成本确定、token 有界 | 早期关键信息会丢 | 低 |
| 摘要压缩 | 保留语义 | 额外模型调用、可能失真 | 中 |
| 向量检索 | 精准、长期保存 | 需要向量库/embedding | 高 |
| 混合策略 | 效果最好 | 最复杂 | 很高 |

当前使用 `MessageWindowChatMemory`，窗口大小 `travel-helper.memory.max-messages` 默认 20。

### 8.4 过期清理

- 每天凌晨 2 点执行：`@Scheduled(cron = "0 0 2 * * *")`；
- 取会话最后一条消息的 `timestamp`，早于 `now - expireDays` 天即删除；
- 配置：`travel-helper.memory.expire-days`，默认 7 天；
- 删除前记录 `conversationId / 最后活动时间 / 消息条数`；
- `timestamp` 是 PostgreSQL 保留字，H2 下是普通列名，服务内部按方言解析列名。

### 8.5 记忆测试覆盖

| 场景 | 测试类 |
|---|---|
| 同会话共享上下文 / 不同会话隔离 | `ChatMemoryExampleTest` |
| 重启后持久化可读 | `ChatMemoryPersistenceTest` |
| 滑动窗口裁剪 | `MessageWindowChatMemoryTest` |
| 过期清理、日志、天数可配 | `ChatMemoryCleanupServiceTest` |

> 多会话并发对话的专项并发测试尚未补齐，可后续用多线程 + 不同 `conversationId` 压测。

---

## 9. 用户偏好

目标：把「预算、节奏、同行人、忌口、兴趣、出发地、目的地」持久化，同一用户换会话仍可用。

### 9.1 表结构

| 表 | 说明 |
|---|---|
| `user_preference` | 一个用户一行，唯一键 `user_id` |
| `user_preference_interest` | 兴趣多值，主键 `(preference_id, interest)` |
| `user_preference_dietary` | 忌口多值，主键 `(preference_id, dietary)` |

单值字段：`departure_city`、`destination_city`、`pace`、`companion_type`、`adult_count`、`child_count`、`budget_level`、`budget_note`、`last_conversation_id`。

枚举以 `VARCHAR` 存字符串（带 `check` 约束），不使用 ORDINAL；空值统一 `NULL`，空字符串不入库。

### 9.2 为什么键是 userId 而不是 conversationId

`conversationId` 是一次会话的标识，新开对话就变化；用它当键会导致换会话读不到偏好，还会被 7 天记忆清理任务连带删除。`last_conversation_id` 只用于溯源。

身份来源（`UserIdentityResolver`）：

1. 认证主体 `Principal`（接入 JWT 后即 `sub`）；
2. `userId` 参数（仅 `travel-helper.auth.allow-user-id-param=true` 时，本地模拟多用户）；
3. `travel-helper.auth.dev-user-id` 兜底。

> 上线时把 `dev-user-id` 置空、`allow-user-id-param` 设为 `false`，避免客户端伪造 userId。

### 9.3 聊天自动保存偏好（异步抽取）

每轮 `/api/chat`（含 stream）在拿到回复链路后触发异步抽取：

1. 按 `userId` 读取当前偏好作为「当前状态」；
2. 调一次模型输出 `PreferenceExtraction`（仅包含用户明确提到的字段，未提到为 null）；
3. 转成 `PreferencePatch` 合并入库。

关键设计：

- **开关**：`travel-helper.preference.extract-from-chat.enabled`，默认 `true`；测试环境关闭；
- **线程池**：`AsyncConfig.preferenceExtractionExecutor`，单线程 + 有界队列，队列满丢最旧任务；不占用 Web 请求线程；
- **best-effort**：非法 JSON、DB 并发冲突等只记日志，不影响聊天主链路；
- **不猜测**：未提到字段返回 null，不覆盖已有偏好；
- **完整列表**：集合字段要求模型输出「完整列表」，避免只传新增项导致旧兴趣被清空；
- **显式清空**：用户说「预算不设限」时输出 `clearFields: ["budget"]`。

代价：每轮聊天多一次模型调用（异步，不阻塞回复）。

### 9.4 偏好测试

| 场景 | 测试类 |
|---|---|
| 合并不抹字段 / `[]` 清空 / `clearFields` / 跨会话 / 用户隔离 / 版本递增 | `UserPreferenceServiceTest` |
| 只输出已知字段、集合稳定排序 | `PreferencePromptRendererTest` |
| GET/PATCH/POST/DELETE + 聊天 Prompt 注入 | `UserPreferenceIntegrationTest` |
| 异步抽取：预算 / 清空 / 集合 / 非法 JSON / 开关关闭 | `PreferenceExtractionServiceTest` |

---

## 10. 结构化行程 TripPlan

`TripPlan` 是结构化输出目标类型（`com.travelhelper.dto.TripPlan`）：

```java
public record TripPlan(
        String destination,
        Integer days,
        List<String> attractions,
        List<WeatherInfo> weather,
        List<PoiInfo> pois
) {
    public record WeatherInfo(String date, String weather,
                              Double tempMin, Double tempMax, String wind) {}

    public record PoiInfo(String name, String address,
                          String type, String location) {}
}
```

`/api/chat/trip-plan` 的处理方式：

1. 使用 `tripPlanChatClient`（注册天气/地图/`search` 工具，不挂记忆 advisor）；
2. 注入 `travel-helper.roles.trip-plan` 系统提示词，要求模型先调用工具，再综合结果；
3. 调用 `.entity(TripPlan.class)`，由 Spring AI 的 `BeanOutputConverter` 完成 JSON Schema 约束与反序列化；
4. 系统提示词要求只输出 JSON、不编造、工具失败时对应数组为空。

系统提示词要点：

- 从问题中识别目的地和天数（未说明时给合理默认值，如 3 天）；
- 查天气调用 `getWeather(city)`（海外建议 `Tokyo, JP`）或 `getWeatherByCoordinates`；
- 中国大陆 POI 用 `searchPOI(keyword, city)`；泛词必须带 city；海外 POI 用 `search`；
- `weather` / `pois` 必须来自工具结果；工具失败或无数据时输出 `[]`。

测试验证：

- `ChatControllerOpenCodeTest.tripPlanEndpointReturnsWeatherAndPois`：`/api/chat/trip-plan` 返回 `weather` / `pois` 嵌套字段；
- `ChatControllerOpenCodeTest.tripPlanPromptRegistersToolCallbacksAndTripPlanSystemPrompt`：trip-plan 客户端注册正确工具，并带 `TripPlan` 系统提示词。

---

## 11. 测试

### 11.1 自动化测试

通常测试均 mock 掉 `ChatModel`，不真实调用大模型；天气/地图/搜索的 HTTP 用 `MockRestServiceServer` 拦截。

推荐运行核心用例（应用运行时也可执行，使用内存 H2）：

```powershell
$env:JAVA_HOME = "C:\Users\zhangzhihong\enviroment\jdk-21"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:OPENCODE_API_KEY = "test-key"

mvn -B -Dtest="ChatControllerOpenCodeTest,AmapToolsTest,WeatherToolsTest" test
```

当前核心用例结果：

| 测试类 | 数量 | 覆盖 |
|---|---:|---|
| `ChatControllerOpenCodeTest` | 6 | OpenCode 会话头、异步偏好触发、工具注册、`/trip-plan`、SSE 流式输出 |
| `AmapToolsTest` | 9 | POI、泛词 `types`、前 3 条、海外提示、地理编码、缺 Key、QPS 重试 |
| `WeatherToolsTest` | 5 | 地理编码/预报分域名、坐标天气、未知城市、重名消歧、HTTP 500 兜底 |

不依赖文件库的其他测试类：

```text
PreferenceExtractionServiceTest / UserPreferenceServiceTest / PreferencePromptRendererTest /
UserPreferenceIntegrationTest / WebSearchToolsTest / MessageWindowChatMemoryTest /
ChatMemoryExampleTest / ChatMemoryPersistenceTest / ChatMemoryCleanupServiceTest
```

> `ChatControllerTest` 和 `DatasourceSmokeTest` 使用 `./data/travelhelper` 文件库；应用运行时 H2 文件被锁，全量 `mvn test` 前需先停止应用。

完整测试矩阵见 [docs/test-plan.md](docs/test-plan.md)。

### 11.2 Postman 对话测试

导入 `travel_helper_backend/postman/travel-helper.postman_collection.json`，确认 `baseUrl=http://localhost:8081`。这些请求会真实调用模型和工具，消耗 OpenCode Go / Tavily / 高德配额。

**基础与偏好（01~11）**

| # | 请求 | 验证点 |
|---|---|---|
| 01~07 | `/api/preferences` GET/POST/PATCH/DELETE | 空视图、合并更新、`clearFields`、多值清空、删除 204 |
| 08 | 聊天（自动注入偏好） | 先执行 02/03 后，Prompt 带入已保存偏好 |
| 09 | 聊天（`prefs` 临时偏好） | 临时偏好生效但不写回库 |
| 10 | 聊天（`userId=alice`） | 用户与会话隔离 |
| 11 | `/api/chat/stream` | SSE 逐块输出 |

**对话式工具与结构化行程（12~21，带 Tests 断言）**

| # | 对话 / 请求 | 预期 |
|---|---|---|
| 12 | 北京今天天气怎么样？ | 调用 `getWeather`，回复天气/温度 |
| 13 | 故宫在哪里？ | 调用 `searchPOI`，返回地址 + GCJ-02 坐标 |
| 14 | 北京有什么好吃的？ | 调用 `searchPOI("好吃的","北京")`，`types=050000` |
| 15 | 东京浅草寺在哪里？ | 高德不覆盖海外，模型改用 `search` |
| 16 | `/api/chat/trip-plan?message=成都3天怎么玩？` | 返回 `TripPlan`，`weather`/`pois` 有值 |
| 17 | `/api/chat/trip-plan?message=东京3天怎么玩？` | 返回 `TripPlan`，海外 POI 走 `search` |
| 18 | 我叫小明，我喜欢吃火锅 | 多轮记忆第 1 轮 |
| 19 | 我刚才说我叫什么名字？喜欢吃什么？ | 同会话能回忆「小明」「火锅」 |
| 20 | `/api/chat/plan?message=成都3日游` | 旧版纯结构化输出 |
| 21 | `/api/chat?message=你好&role=bad-role` | 返回 400 |

> 未配置 `AMAP_KEY` 时地图工具返回提示；未配置 `TAVILY_API_KEY` 时海外搜索用例会降级/失败。

---

## 12. 项目结构

```text
travel_helper/
├── README.md
├── docs/
│   └── test-plan.md                                      # 测试方案
└── travel_helper_backend/
    ├── pom.xml
    ├── postman/
    │   ├── README.md
    │   └── travel-helper.postman_collection.json         # 22 个请求（含对话测试）
    └── src/
        ├── main/java/com/travelhelper/
        │   ├── TravelHelperApplication.java
        │   ├── config/                                   # 模型/会话头/记忆/偏好抽取/HTTP 客户端配置
        │   ├── controller/
        │   │   ├── ChatController.java                   # 聊天、SSE、TripPlan
        │   │   └── UserPreferenceController.java         # 偏好 CRUD
        │   ├── dto/TripPlan.java
        │   ├── memory/                                   # 过期会话清理
        │   ├── preference/                               # 实体/仓库/服务/抽取/Patch/View
        │   └── tools/
        │       ├── WebSearchTools.java                   # Tavily search
        │       ├── TimeTools.java
        │       ├── WeatherTools.java                     # Open-Meteo 天气
        │       └── AmapTools.java                        # 高德 POI/地理编码
        ├── main/resources/
        │   ├── application.yml
        │   ├── application-neon.yml
        │   └── db/comment-user-preference-h2.sql
        └── test/java/com/travelhelper/                   # 单元/集成测试
```

---

## 13. 已知限制与 Roadmap

### 已知限制

1. 高德个人免费版仅覆盖中国大陆；海外 POI 没有结构化坐标，只能通过 `search` 获取网页信息。
2. Open-Meteo 与高德个人免费额度仅限**非商业用途**；商用需自行购买授权。
3. 高德个人 QPS 较低；工具内已做 2 次退避重试，但没有全局限速、缓存或多实例分布式限流。
4. 记忆采用滑动窗口，较早的关键信息可能被遗忘。
5. 偏好抽取是异步 best-effort；并发冲突时本次放弃，下一轮再抽。
6. `/api/chat/trip-plan` 依赖模型按提示词调用工具；工具失败时对应数组为空。
7. H2 文件库在应用运行时被独占，全量测试需先停应用。
8. 未接入认证鉴权；开发期 `userId` 参数可被伪造，上线前必须关闭。

### Roadmap

- [ ] 认证鉴权（JWT / API Key）
- [ ] 汇率、机票、酒店等结构化数据工具
- [ ] 海外地图 POI 方案
- [ ] 历史行程持久化
- [ ] 高德全局限流/缓存
- [ ] 前端界面
- [ ] Docker 化部署 / CI
- [ ] WireMock 模拟完整两轮工具调用链路
- [ ] 多会话并发压测

---

## 14. 常见问题排查

| 现象 | 原因 / 处理 |
|---|---|
| `unclosed string literal`、`source 8 不支持文本块` | Maven/IDEA 使用了 JDK 8；切换 JDK 21 |
| 请求 8080 无响应 | 当前端口是 `8081`，见 `application.yml` 的 `server.port` |
| 日志出现 `404 Not Found {"error":true,"reason":"Not Found"}` | Open-Meteo 地理编码用了错误域名；确认 `geocoding-base-url=https://geocoding-api.open-meteo.com` 并重启 |
| `/api/chat/stream` 报 `AsyncRequestTimeoutException` | 旧版 SSE 默认 30 秒超时；当前已改为 3 分钟并正确处理超时/断开，确认已重启应用 |
| 报 `400 MissingSessionID` | OpenCode Go 需要 `x-opencode-session`；确认 `travel-helper.chat.session-header-enabled=true` |
| 高德返回「未找到」 | 海外地点请用 `search`；国内泛词请带上城市；确认 `AMAP_KEY` 是 Web 服务 Key 且有额度 |
| 高德返回 QPS 超限 | 工具已自动重试 2 次；仍失败请稍后再试或减少调用频率 |
| Postman 中 URL 显示 `{{baseUrl}}` 未替换 | 重新导入最新集合，或手动确认 Collection Variables 中 `baseUrl=http://localhost:8081` |
| 全量测试 H2 文件被锁 | 先停止正在运行的 Spring Boot 应用；或只跑内存 H2 的核心测试 |
| `application.yml` 中文 key 取不到值 | Spring 配置 key 一律用英文（如 `travel-advisor`），中文只放 value |

---

## 15. 开发笔记

### 15.1 `.call()` vs `.stream()`

| 维度 | `.call()` | `.stream()` |
|---|---|---|
| 返回类型 | `CallResponseSpec` | `StreamResponseSpec` |
| 最终结果 | `String` / 对象 | `Flux<String>` |
| 阻塞行为 | 同步阻塞，等完整结果 | 非阻塞，逐块返回 |
| 首字延迟 | 高 | 低 |
| 底层 HTTP | 普通 POST | `stream=true` + SSE |
| 适用场景 | 短回复、后台任务、结构化输出 | 长回复、打字机效果 |

> 调用 `.call()` / `.stream()` 本身不触发模型执行，真正调用发生在 `.content()` / `.chatResponse()` / `.entity()` 时。

### 15.2 `PromptTemplate` vs 拼字符串

拼字符串可读性差、易漏空格、无复用；本项目用固定 `PromptTemplate`，把用户消息与偏好作为**数据变量**传入，不把不可信文本拼进 system prompt：

```java
PromptTemplate template = new PromptTemplate("请用{language}回答：{question}");
Prompt prompt = template.create(Map.of(
    "language", "中文",
    "question", "什么是微服务？"
));
```

### 15.3 工具调用原理

- LLM 只能生成文本；「工具调用」是模型输出结构化的 `tool_calls`，由 `OpenAiChatModel` 内的 `ToolCallingManager` 执行我们的 `@Tool` 方法，再把结果回填给模型；
- `ChatClient` 负责组装 Prompt + 注册工具；执行循环在 `ChatModel` 内部；
- 单测中 mock `ChatModel` 只能断言「工具已注册并随 Prompt 传给模型」，无法模拟完整两轮执行；完整链路可用 WireMock 模拟 OpenAI 协议；
- 模型可能在同一轮并行调用多个工具。

### 15.4 工具描述怎么写

1. 写清「什么时候该用」+ 能力边界；
2. 参数给示例、格式和必填/可选说明；
3. 避免职责重叠；反例：曾做过与 `search` 重叠的 `searchRestaurant`，模型会两个都调，浪费配额；
4. 返回简洁、接近自然语言的文本，避免原始 JSON 或整页正文。

### 15.5 排查工具没被调用

按顺序检查：

1. 类是否被 `@Component` 扫描、是否注册进当前 `ChatClient` 的 `defaultTools(...)`；
2. 工具描述是否模糊或与其他工具重叠；
3. 模型是否支持 Function Calling；
4. `isInternalToolExecutionEnabled` 是否被关闭；
5. 问题是否真的需要工具（问「你好」不调工具正常）；
6. 看 `Prompt.getOptions()` 中 `ToolCallingChatOptions.getToolCallbacks()` 是否包含目标工具；
7. 在 `@Tool` 方法入口打日志/断点，确认是否被反射调用；
8. 必要时在 system prompt 加「实时信息必须先查工具、搜不到如实说明」的约束。

### 15.6 OpenCode Go 模型说明

| 模型 | 说明 |
|---|---|
| `deepseek-v4.1-flash` | ✅ 默认；chat-completions，支持 tools / structured output |
| `gpt-6-luna` | ❌ 走 Responses API，当前 Chat Completions 客户端不兼容 |
| `glm-5.3` / `kimi-k3` 等 | ✅ 只要是 chat-completions 模型，改 `options.model` 即可 |

注意：

- Go 通道强制要求 `x-opencode-session`；
- Key 没有 Go 权限返回 `403 EntitlementError`，没有 Key 返回 `401`；
- 配额与合规请以 OpenCode 官方说明为准。

### 15.7 换成其他 OpenAI 兼容网关

只需改配置，无需改代码：

```yaml
spring.ai.openai.api-key: <新 Key>
spring.ai.openai.base-url: <新 base-url>
spring.ai.openai.chat.options.model: <新模型>
travel-helper.chat.session-header-enabled: false   # 不需要 x-opencode-session 时关闭
```

---

## 16. 延伸阅读

- [测试方案 docs/test-plan.md](docs/test-plan.md)：自动化测试矩阵、接口手工用例、Postman 顺序与验收标准。
- [Postman 使用说明](travel_helper_backend/postman/README.md)：集合导入、变量、请求清单与 curl 示例。
