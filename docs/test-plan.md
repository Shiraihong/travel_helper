# Travel Helper 测试方案

> 范围：聊天、多轮记忆、用户偏好、天气/地图工具、结构化行程（TripPlan）。
> 定位：个人非商用项目；所有 Key 只放后端环境变量。

## 1. 测试目标

1. 聊天主链路可用：同步、SSE、多轮记忆、工具调用。
2. 偏好链路正确：PATCH 合并、跨会话、聊天注入、异步抽取。
3. 天气工具：Open-Meteo 城市解析、经纬度查询、重名消歧、失败兜底。
4. 地图工具：高德 POI 前 3 条、泛词转 `types`、海外提示、QPS 重试。
5. 结构化行程：`/api/chat/trip-plan` 返回含 `weather` / `pois` 的 `TripPlan`。

## 2. 环境与前置条件

| 项 | 要求 |
|---|---|
| JDK | 21（`JAVA_HOME` 指向 JDK 21，不是 8） |
| 构建 | Maven 3.9+ |
| 数据库 | 默认 H2 文件库 `./data/travelhelper`；测试用内存 H2 |
| 模型 | OpenCode Go，`OPENCODE_API_KEY` |
| 搜索 | Tavily，`TAVILY_API_KEY`（海外 POI / 实时信息） |
| 地图 | 高德 Web 服务 Key，`AMAP_KEY` |
| 天气 | Open-Meteo，免 Key（非商用免费） |

启动：

```powershell
$env:OPENCODE_API_KEY = "sk-..."
$env:TAVILY_API_KEY = "tvly-..."
$env:AMAP_KEY = "你的高德 Web 服务 Key"
mvn spring-boot:run
```

## 3. 自动化测试矩阵

### 3.1 聊天 / 结构化行程

| 测试类 | 用例 | 验证点 |
|---|---|---|
| `ChatControllerOpenCodeTest`（6） | `attachesSessionHeaderFromConversationId` | `x-opencode-session` + `User-Agent` |
| | `triggersAsyncPreferenceExtractionAfterChat` | 聊天后调用 `extractAndMergeAsync` |
| | `registersWeatherAndMapTools` | `search/getWeather/getWeatherByCoordinates/searchPOI/geocodeAddress/reverseGeocode` 已注册 |
| | `tripPlanEndpointReturnsWeatherAndPois` | `/api/chat/trip-plan` 返回 `weather` / `pois` 嵌套字段 |
| | `tripPlanPromptRegistersToolCallbacksAndTripPlanSystemPrompt` | trip-plan 客户端注册天气/地图/search 工具并带 trip-plan 系统提示词 |
| | `streamEndpointReturnsSseChunks` | `/api/chat/stream` 以 SSE 逐块输出并正常结束 |
| `ChatControllerTest` | 8 个 | 同步对话、UUID、会话 ID 回显、记忆、工具注册、旧 `/plan`（需文件库，先停应用） |

### 3.2 天气（Open-Meteo）

| 用例 | 验证点 |
|---|---|
| 城市名 + 国家代码 | Geocoding（`geocoding-api.open-meteo.com`）→ Forecast（`api.open-meteo.com`）各自域名；输出「东京当前天气：…」 |
| 已知坐标 | 只查一次 Forecast |
| 城市不存在 | 返回「未找到城市…英文名」提示 |
| 重名「朝阳」 | 返回候选省份并提示补充城市，不猜 |
| HTTP 500 | 返回「天气服务暂不可用」，不抛异常 |

### 3.3 地图（高德）

| 用例 | 验证点 |
|---|---|
| 故宫 POI | 名称/地址/GCJ-02 坐标/（景点） |
| 泛词「好吃的」+ 城市 | 请求带 `types=050000`、`citylimit=true` |
| 泛词不带城市 | 不发请求，直接提示补充城市 |
| 最多 3 条 | 第 4、5 条被截断 |
| 浅草寺（海外） | 返回「仅覆盖中国大陆，请用 search」 |
| 地理编码 | 地址、坐标、精度 |
| 未配置 AMAP_KEY | 直接提示，不发请求 |
| QPS 重试成功 | 第一次 10014，第二次成功返回 POI |
| QPS 持续超限 | 3 次请求后返回「QPS 超限，请稍后再试」 |

### 3.4 用户偏好

| 测试类 | 验证点 |
|---|---|
| `UserPreferenceServiceTest`（8） | 合并、清空、`clearFields`、跨会话、用户隔离、版本递增、目的地更新/清空 |
| `PreferencePromptRendererTest`（3） | 只输出已知字段、稳定排序、目的地 |
| `UserPreferenceIntegrationTest`（4） | GET/PATCH/POST/DELETE、聊天 Prompt 注入 |
| `PreferenceExtractionServiceTest`（6） | 预算、清空、集合、目的地、非法 JSON、开关关闭 |

### 3.5 记忆 / 搜索 / 数据源

| 测试类 | 验证点 |
|---|---|
| `MessageWindowChatMemoryTest` | 滑动窗口 |
| `ChatMemoryExampleTest` | 同会话共享 / 不同会话隔离 |
| `ChatMemoryPersistenceTest` | 文件库重开仍可读 |
| `ChatMemoryCleanupServiceTest` | 过期清理、日志、天数可配 |
| `WebSearchToolsTest` | Tavily 成功/500 重试/空结果 |
| `DatasourceSmokeTest` | H2 可连接（文件库） |
| `NeonSmokeTest` | 仅 `DATABASE_URL` 存在时运行，否则跳过 |

### 3.6 推荐运行命令

```powershell
$env:JAVA_HOME = "C:\Users\zhangzhihong\enviroment\jdk-21"
$env:OPENCODE_API_KEY = "test-key"

# 不依赖文件库的用例（应用运行时也可跑）
mvn -Dtest="ChatControllerOpenCodeTest,AmapToolsTest,WeatherToolsTest,PreferenceExtractionServiceTest,UserPreferenceServiceTest,PreferencePromptRendererTest,UserPreferenceIntegrationTest,WebSearchToolsTest,MessageWindowChatMemoryTest,ChatMemoryExampleTest,ChatMemoryPersistenceTest,ChatMemoryCleanupServiceTest" test
```

> `ChatControllerTest` / `DatasourceSmokeTest` 使用 `./data/travelhelper` 文件库。
> 应用运行时 H2 文件被锁，需先停止应用再跑全量 `mvn test`。

## 4. 接口 / 手工测试用例

| 编号 | 请求 | 预期 |
|---|---|---|
| C-01 | `GET /api/chat?message=成都3天怎么玩&role=travel-advisor&conversationId=session-A` | 200 JSON，`conversationId` 回显，`content` 非空 |
| C-02 | 同会话再问「第二天怎么安排」 | 200，回答能引用上一轮上下文 |
| C-03 | `GET /api/chat/stream?message=介绍大阪3天行程&role=travel-advisor` | `text/event-stream`，逐块输出 |
| C-04 | `GET /api/chat?message=你好&role=bad-role` | 400 `未知的角色: bad-role` |
| C-05 | `GET /api/chat/trip-plan?message=成都3天怎么玩` | 200，`destination/days/attractions/weather/pois` |
| C-06 | `GET /api/chat/trip-plan?message=东京3天怎么玩` | 200，`weather` 有值；海外 POI 走 `search` |
| C-07 | `GET /api/chat/plan?message=成都3日游` | 200，旧版纯结构化 TripPlan |
| W-01 | 聊天「北京今天天气怎么样」 | 模型调用 `getWeather`；回复含天气 |
| W-02 | 聊天「东京天气怎么样」 | 调用 `getWeather`；中文不行时用 `Tokyo` |
| W-03 | 聊天「朝阳天气」 | 工具返回候选，模型反问北京朝阳/辽宁朝阳 |
| M-01 | 聊天「故宫在哪里」 | 调用 `searchPOI`；返回故宫地址 + 坐标 |
| M-02 | 聊天「北京有什么好吃的」 | 调用 `searchPOI("好吃的","北京")`；`types=050000` |
| M-03 | 聊天「浅草寺在哪里」 | 高德无结果 → 模型调用 `search` 联网搜索 |
| P-01 | `GET /api/preferences?userId=dev-user` | 200，空视图或已存偏好 |
| P-02 | `PATCH /api/preferences?userId=dev-user`，体含 destinationCity/budget/interests | 200，字段写入 |
| P-03 | 只 PATCH `{"budgetLevel":"LUXURY"}` | 200，其他字段保留 |
| P-04 | 带同一 userId 换 conversationId 聊天 | Prompt 注入已保存偏好 |
| P-05 | `DELETE /api/preferences?userId=dev-user` | 204；再 GET 为空视图 |

## 5. Postman 测试

使用 `postman/travel-helper.postman_collection.json`（共 22 个请求，编号 01~21 含 04b）：

- 变量：`baseUrl`（默认 `http://localhost:8081`）、`userId=dev-user`、`conversationId=session-A`；
- 顺序：01 → 21（01~11 偏好与基础聊天；12~21 对话式工具/行程测试）；
- 12~21 已带 Tests 断言（状态码、`conversationId/content`、`TripPlan` 字段、天气/POI 数组、错误码等）。

**Postman 对话测试顺序**

| # | 对话/请求 | 验证点 |
|---|---|---|
| 12 | 北京今天天气怎么样？ | 模型调用 `getWeather`，返回天气/温度 |
| 13 | 故宫在哪里？ | 模型调用 `searchPOI`，返回地址 + 坐标 |
| 14 | 北京有什么好吃的？ | 模型调用 `searchPOI("好吃的","北京")`，返回餐厅 |
| 15 | 东京浅草寺在哪里？ | 高德不覆盖海外，模型改用 `search` |
| 16 | `GET /api/chat/trip-plan?message=成都3天怎么玩？` | 返回 `TripPlan`，`weather`/`pois` 有值 |
| 17 | `GET /api/chat/trip-plan?message=东京3天怎么玩？` | 返回 `TripPlan`，海外 POI 走 `search` |
| 18 | 我叫小明，我喜欢吃火锅 | 多轮记忆第 1 轮 |
| 19 | 我刚才说我叫什么名字？喜欢吃什么？ | 同会话能回忆「小明」「火锅」 |
| 20 | `GET /api/chat/plan?message=成都3日游` | 旧版纯结构化输出 |
| 21 | `GET /api/chat?message=你好&role=bad-role` | 400 未知角色 |

> 这些请求会真实调用模型和工具，消耗 OpenCode Go / Tavily / 高德配额；
> 未配置 `AMAP_KEY` 时地图工具返回提示，相关用例会显示工具不可用；
> 未配置 `TAVILY_API_KEY` 时海外 POI 用例会失败/降级。

## 6. 验收标准

- [ ] 自动化测试：不依赖文件库的用例全部通过；
- [ ] `GET /api/chat` 同步返回、`/stream` SSE 正常；
- [ ] 同 `conversationId` 多轮能记住上文，不同 ID 隔离；
- [ ] `/api/chat/trip-plan` 返回 `TripPlan`，含 `weather`、`pois` 数组；
- [ ] 「北京好吃的」能返回餐厅 POI，泛词不带 city 时提示补充城市；
- [ ] 「浅草寺」高德查不到时，模型能用 `search` 兜底；
- [ ] QPS 超限返回友好提示，不抛异常、不打断聊天；
- [ ] 偏好 PATCH 合并不覆盖、跨会话可读、聊天注入生效。

## 7. 已知限制

1. 高德个人免费版仅中国大陆；海外 POI 没有结构化坐标。
2. Open-Meteo 免费额度仅非商用；10,000 次/天。
3. 高德个人 QPS 较低；已在工具内做 2 次退避重试，但没有全局限速/分布式限流。
4. 偏好抽取是异步 best-effort；并发冲突时本次放弃，下一轮再抽。
5. `/api/chat/trip-plan` 依赖模型按 Prompt 调用工具；工具失败时对应数组为空。
6. H2 文件库在应用运行时被独占，全量测试需先停应用。
