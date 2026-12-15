# Postman 测试集合

导入 `travel-helper.postman_collection.json` 即可，共 22 个请求（编号 01~21，含 04b），覆盖用户偏好、聊天、天气/地图工具对话与结构化行程。

## 使用步骤

1. 启动应用（默认 `http://localhost:8081`）
2. Postman → **Import** → 选择本目录的 `travel-helper.postman_collection.json`
3. 打开集合变量（Collection → Variables），确认：

| 变量 | 默认值 | 说明 |
|---|---|---|
| `baseUrl` | `http://localhost:8081` | 服务地址 |
| `userId` | `dev-user` | 开发期兜底用户；带 `?userId=` 时优先用它 |
| `conversationId` | `session-A` | 多轮记忆会话 ID |

4. 按编号顺序执行 01 → 07，观察偏好从「空」到「创建」到「局部更新」到「清空」；再跑 08/09 看聊天 Prompt。

## 请求清单

| # | 方法 | 路径 | 用途 |
|---|---|---|---|
| 01 | GET | `/api/preferences` | 读取；没有记录返回空视图 |
| 02 | POST | `/api/preferences` | 创建/合并（POST 别名） |
| 03 | PATCH | `/api/preferences` | 创建/合并（推荐写法） |
| 04 | POST | `/api/preferences` | 只改预算，验证其他字段不被抹掉 |
| 04b | POST | `/api/preferences` | 只改目的地（验证 destinationCity 映射） |
| 05 | POST | `/api/preferences` | `clearFields` 清空标量 |
| 06 | POST | `/api/preferences` | 传 `[]` 清空多值字段 |
| 07 | DELETE | `/api/preferences` | 删除该用户偏好（204） |
| 08 | GET | `/api/chat` | 聊天，自动注入已保存偏好 |
| 09 | GET | `/api/chat` | 聊天，`prefs` 临时覆盖已保存偏好 |
| 10 | GET | `/api/chat` | 用 `userId=alice` 模拟另一个用户 |
| 11 | GET | `/api/chat/stream` | SSE 流式聊天 |
| 12 | GET | `/api/chat` | 天气工具：北京今天天气怎么样 |
| 13 | GET | `/api/chat` | 地图工具：故宫在哪里 |
| 14 | GET | `/api/chat` | 泛词美食：北京有什么好吃的 |
| 15 | GET | `/api/chat` | 海外兜底：浅草寺在哪里（应走 `search`） |
| 16 | GET | `/api/chat/trip-plan` | 结构化行程：成都3天怎么玩 |
| 17 | GET | `/api/chat/trip-plan` | 结构化行程：东京3天怎么玩（海外 POI） |
| 18 | GET | `/api/chat` | 多轮记忆第 1 轮：我叫小明，喜欢火锅 |
| 19 | GET | `/api/chat` | 多轮记忆第 2 轮：我刚才说我叫什么？ |
| 20 | GET | `/api/chat/plan` | 旧版纯结构化 TripPlan（不带工具） |
| 21 | GET | `/api/chat` | 错误角色 `role=bad-role`（400） |

## 几个容易踩的点

1. **更新用 PATCH，不是 POST**：规范写法是 PATCH；为了方便只支持 POST 的客户端，后端把 POST 也映射到了同一个方法，两者行为完全一致（判断依据是请求体，不是请求方法）。
2. **null / [] / clearFields 三态**：
   - 字段不传 → 不改；
   - `interests: []` → 清空兴趣；
   - `clearFields: ["budget"]` → 清空预算（`departureCity` / `destinationCity` / `pace` / `companion` / `budget`）。
3. **`userId` 参数只在开发期生效**：当前 `travel-helper.auth.allow-user-id-param=true`，所以 Postman 里可以随意传 `userId=alice`；上生产要关掉，改用认证主体。
4. **08 要先跑 02/03**：否则库里没有偏好，Prompt 里只会出现「未提供」。
5. **H2 控制台**：`http://localhost:8081/h2-console`，JDBC URL `jdbc:h2:file:./data/travelhelper`，User/Password 留空。

## 等价的 curl

```powershell
# 读取
curl.exe "http://localhost:8081/api/preferences?userId=dev-user"

# 创建/合并（POST 或 PATCH 都行）
curl.exe -X PATCH "http://localhost:8081/api/preferences?userId=dev-user&conversationId=session-A" `
  -H "Content-Type: application/json" `
  -d '{"departureCity":"北京","destinationCity":"東京","pace":"RELAXED","budgetLevel":"COMFORT","interests":["美食"],"dietary":["不吃辣"]}'

# 只改预算
curl.exe -X PATCH "http://localhost:8081/api/preferences?userId=dev-user" `
  -H "Content-Type: application/json" -d '{"budgetLevel":"LUXURY"}'

# 清空节奏和预算
curl.exe -X PATCH "http://localhost:8081/api/preferences?userId=dev-user" `
  -H "Content-Type: application/json" -d '{"clearFields":["pace","budget"]}'

# 删除
curl.exe -X DELETE "http://localhost:8081/api/preferences?userId=dev-user"

# 聊天（自动带已保存偏好）
curl.exe "http://localhost:8081/api/chat?message=帮我规划北京3天行程&role=travel-advisor&userId=dev-user&conversationId=session-A"
```

## 测试天气/地图工具

直接在聊天里问，模型会按工具描述选择：

| 问题 | 预期调用 | 说明 |
|---|---|---|
| 东京天气怎么样 | `getWeather` | Open-Meteo；中文名不行时会提示英文名 |
| 故宫在哪里 | `searchPOI` | 高德；返回地址 + GCJ-02 坐标 |
| 北京有什么好吃的 | `searchPOI("好吃的", "北京")` | 泛词转 `types=050000`，按城市查餐厅 |
| 浅草寺在哪里 | `search` | 高德不覆盖海外，模型改用联网搜索 |
| 北京今天多少度 | `getWeather` | 中文城市名 |
| 116.397,39.918 是哪里 | `reverseGeocode` | 高德逆地理编码 |

## 从 Postman 里验证数据库

在 H2 控制台执行：

```sql
SELECT * FROM USER_PREFERENCE;
SELECT * FROM USER_PREFERENCE_INTEREST;
SELECT * FROM USER_PREFERENCE_DIETARY;

-- 看中文注释
SELECT COLUMN_NAME, REMARKS
FROM INFORMATION_SCHEMA.COLUMNS
WHERE TABLE_NAME = 'USER_PREFERENCE'
ORDER BY ORDINAL_POSITION;
```
