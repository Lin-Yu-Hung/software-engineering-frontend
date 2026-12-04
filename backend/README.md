# 後端串接手冊

Java 21、Spring Boot 4.1.1、PostgreSQL 18、Flyway。REST API 採 JSON camelCase，前綴為 `/api/v1`。詳細欄位與範例以 Swagger 和 Postman 為準。

目前程式結構版本為 **V9**，新增取消政策、當天特殊取消申請及人工退款審核。Azure 已於 2026-12-05 完成 V9 部署，可使用線上 API 或本機後端串接。前端調整項目集中於[第 7 節](#7-取消與退款串接v9)。

## 1. 本機開發

需要 Docker Desktop（Linux containers）；範例資料工具另需 Node.js 22.16+。不需自行安裝 Java、Maven 或 PostgreSQL。

在專案根目錄執行：

```powershell
Push-Location backend
docker compose up --build -d postgres backend
docker compose logs -f backend
```

看到 `Started BookingBackendApplication` 後按 Ctrl+C 離開 log，服務仍繼續執行，再用 `Pop-Location` 回到專案根目錄。

| 用途 | 預設位置 |
| --- | --- |
| API origin | `http://localhost:8080` |
| Swagger（中文） | `http://localhost:8080/swagger-ui.html` |
| OpenAPI JSON | `http://localhost:8080/v3/api-docs` |
| 健康檢查 | `http://localhost:8080/api/v1/health` |
| 本機 PostgreSQL | localhost:5433；database=booking；user=booking；password=booking_dev_password |

Flyway 自動建立資料表、六個場地、營業時間和費率。既有資料庫啟動新版後端時會自動執行 V9，增加退款／審核欄位；不需手動建表或刪除 volume。預設每日營業 08:00–22:00，可提前預約 30 天。設定範例見 [.env.example](.env.example)。

修改 Java 後，在 backend 執行 `docker compose up --build -d backend`。停止用 `docker compose stop`；資料存在 Docker volume，停止後保留。`down --volumes` 會刪除資料，不作為一般停止指令。

## 2. 範例資料與帳號

後端啟動後，在專案根目錄執行：

```powershell
npm.cmd run demo:seed
```

透過既有 API 建立範例場地及下列情境：

| 情境 | 狀態 |
| --- | --- |
| 會員預約兩小時並模擬付款 | CONFIRMED／PAID |
| 電話代訂、現場尚未收款 | CONFIRMED／UNPAID |
| 已付款後取消 | CANCELLED／PENDING_REVIEW，時段已釋放 |
| 會員尚未付款 | PENDING_PAYMENT／UNPAID |
| 暫時保留／燈具維修 | HOLDING／MAINTENANCE |

日期依場館時間選取未來空檔，IDs 與日期寫入 `tmp/local-demo-data.json`。保留與待付款約十分鐘後到期。每次執行會新增一組資料、沿用範例會員並釋放工具上次建立且仍有效的保留；不清空既有資料。會員另有手動保留時，請先完成或釋放。中途失敗的已建資料會保留。

工具只接受本機 HTTP 後端及 booking 資料庫，不讀取 Neon 憑證；其他本機 port 可設定 `DEMO_API_URL`。

| 本機角色 | 帳號 | 密碼 |
| --- | --- | --- |
| 管理員 | admin@booking.local | AdminDemo123! |
| 櫃台 | frontdesk@booking.local | StaffDemo123! |
| 範例會員 | member@booking.local | MemberDemo123! |

前兩個帳號由 Compose 示範設定建立，會員由 `demo:seed` 建立；不適用於 Azure。前端連到此本機後端時，即可查詢相同資料。

## 3. Postman

| 檔案 | 用途 |
| --- | --- |
| [純 API 版](postman/booking-api.postman_collection.json) | 手動 Send，含 JSON body 範例；「12｜取消與退款審核」包含本次三支新 API |
| [流程版](postman/booking-all.postman_collection.json) | 六階段、152 個案例，供本機 Collection Runner |
| [本機環境](postman/local.postman_environment.json) | baseUrl 預設 localhost:8080 |

登入後把回應 `accessToken` 填入 collection 同名變數。courtId、holdId、orderId 等由回應複製，範例日期須更新為有效未來日期。Environment 同名變數會優先於 collection。

流程版須依完整階段順序操作，會建立資料、暫時修改並還原營業時間與費率，請勿跳過還原或整套跑在 Azure。舊 phase1–6 JSON 保留作為產生來源，不需逐份匯入。

流程版仍為 Phase 1–6，未包含 V9 新增的特殊申請與審核案例；這三支 API 請使用純 API 版第 12 資料夾。

重新產生檔案：在專案根目錄執行 `node scripts/build-postman-api.mjs`、`node scripts/merge-postman.mjs`。

## 4. API 操作與權限

下表路徑均加 `/api/v1`；詳細方法與 body 請開 Swagger 或純 API Postman。

| 功能 | API | 權限 |
| --- | --- | --- |
| 場地、場館、空場 | `/courts`、`/courts/{courtId}`、`/venue`、`/availability?date=YYYY-MM-DD&courtId=UUID` | 公開 |
| 註冊、登入、續期、登出 | `/auth/register`、`/auth/login`、`/auth/refresh`、`/auth/logout` | 公開／refresh cookie |
| 個人資料 | `GET/PATCH /me` | 登入者 |
| 保留 | `POST /holds`、`GET/DELETE /holds/{holdId}` | MEMBER |
| 會員訂單 | `POST/GET /orders`、`GET /orders/{orderId}`、`POST /orders/{orderId}/cancellations` | MEMBER，限本人資料 |
| 排程、代訂、修改、取消、報到／撤銷 | `/backoffice/timetable`、`/backoffice/orders` 及其子路徑 | FRONT_DESK／ADMIN |
| 場地設定 | `/backoffice/courts` | ADMIN |
| 營業與費率 | `/backoffice/operating-hours`、`/backoffice/calendar-exceptions`、`/backoffice/pricing-rules` | ADMIN |
| 維修封場 | `POST/GET /backoffice/blocks`、`DELETE /backoffice/blocks/{blockId}` | ADMIN |
| 示範付款 | `POST /demo/orders/{orderId}/confirm-payment` | ADMIN 且開關啟用 |

ADMIN 包含櫃台權限，不自動包含 MEMBER。註冊只建立會員，不能自行指定管理員角色。

### 新增管理員

使用現有 ADMIN 登入，帶其 Bearer token 呼叫 `POST /api/v1/backoffice/admins`：

```json
{"email":"admin-new@example.test","password":"AdminDemo123!","name":"新管理員","phone":"0912345678"}
```

成功回傳 201 與帳號資料（不回密碼、不切換登入身分）。未登入回 401，會員／櫃台回 403，Email 已存在回 409；此 API 不提升既有會員角色。第一位管理員仍需由本機示範初始化或資料庫授權建立，不提供公開建立入口。前端已有新增管理員表單。

會員註冊與新增管理員密碼都需 8–72 字元、UTF-8 不超過 72 bytes，沒有強制大小寫、數字或特殊符號組合。欄位驗證失敗回 400，message 可直接顯示，errors 可供前端標示欄位；不回傳輸入值。例如：

```json
{
  "code": "VALIDATION_FAILED",
  "message": "password：密碼長度需為 8–72 字元，且 UTF-8 不可超過 72 bytes",
  "errors": [{"field":"password","message":"密碼長度需為 8–72 字元，且 UTF-8 不可超過 72 bytes"}]
}
```

回應另包含 path、timestamp。多位元組密碼超過 72 bytes 時回 INVALID_PASSWORD 與長度說明。

會員預約順序：

1. 查 `/venue` 取得後端日期與可預約範圍。
2. 查 `/availability` 選 AVAILABLE 時段，傳 `items: [{courtId, startAt}]` 建立 hold。
3. `/holds` 回傳 id、expiresAt、totalAmount；每會員最多一筆 ACTIVE 保留，一次 1–12 個時段。
4. `/orders` 傳 holdId、customer（name／phone）、paymentMethod=CREDIT_CARD，建立 PENDING_PAYMENT 訂單；沿用原保留期限。
5. 付款驗證後更新為 CONFIRMED／PAID；用 `/orders/{orderId}` 查結果，建立訂單本身不代表付款成功。

## 5. 共通規則

- 時區為 Asia/Taipei，預約固定整點一小時。日期 YYYY-MM-DD；時間 ISO 8601 含 offset，顯示前轉為臺灣時間。
- 金額為新臺幣整數元，由後端計算；既有保留與訂單保存成交單價與費率版本。
- 新增保留、訂單、櫃台代訂、封場需 Idempotency-Key：8–100 個英數或 `. _ : -`。同操作重試沿用 key，新操作換新 key；同 key 不同內容回 409。
- 修改設定與報到等操作需最新 expectedVersion，先 GET 取得 version；版本衝突須重新讀取。
- 訂單分頁 page 從 0 起，size 為 1–100；會員 scope 可用 all／upcoming／past。回應為 content 加分頁資訊，一張訂單有多個 items。
- 顯示編號用 orderNumber，操作 API 用 UUID id。
- 錯誤：400 格式／欄位、401 未登入、403 權限不足、404 不存在／非本人資料、409 占用或狀態／版本衝突、503 資料庫異常。JSON 含 code、message、path、timestamp；欄位驗證失敗另含 errors。

## 6. 後台與設定

- 代訂 source 限 WALK_IN／PHONE，付款方式限 CASH／ONSITE_CARD，需 customer、notes、items。建立為 CONFIRMED／UNPAID，不表示已收款。
- `/backoffice/timetable?date=YYYY-MM-DD` 回傳 grid、orders、blocks；前端依場地與時間對照顧客和訂單。
- 修改訂單僅更新聯絡資料與備註，不改預約時段或金額。
- 報到／撤銷傳 `{expectedVersion}`。僅 CONFIRMED 可報到，時間限第一時段前 24 小時至最後時段結束前；報到不代表收款。
- 取消以整張訂單為單位；已開始不可取消，已報到須先撤銷。會員須至少提前 1 個台灣日曆天；已付取消保存建議退款金額並設為 PENDING_REVIEW。詳見第 7 節。
- 封場每次 1–12 個未來營業時段，不可覆蓋預約；解除以整筆封場為單位。
- 每週營業 PUT 需完整七天，週一=1、週日=7，periods=[] 代表休館。例外日取代當日營業時間及 dayType；HOLIDAY 須自行設定。
- 費率 PUT 取代完整規則。WEEKDAY／WEEKEND／HOLIDAY 都需有涵蓋全天的全場預設費率；個別場地優先，再比較 priority。同範圍與優先序不可有重疊區間。
- 停用場地或縮減營業時間不可排除既有有效占用。

## 7. 取消與退款串接（V9）

### 政策及本次 demo 範圍

- 會員只能整筆取消，以所有時段中最早的開始時間為準。已開始或已報到不可取消／提出特殊申請。
- 以後端時鐘及 `Asia/Taipei` 日曆日期計算天數，當日 23:59:59 後進入下一日，不採「剩餘幾個 24 小時」計算。
- 至少提前 5 天：已付款訂單建議退 100%；提前 1～4 天：建議退整張總額的 50%，使用整數除法無條件捨去。未付款一律為 0。
- 一般取消立即轉 `CANCELLED` 並釋放時段；已付款設為 `PENDING_REVIEW`，未付款設為 `NOT_REQUIRED`。
- 當天的會員一般取消 API 回 409。只有 `CONFIRMED` 訂單可提出特殊申請；`PENDING_PAYMENT` 可放棄付款、等待原保留期限到期釋出，不會因申請變成已確認。
- 特殊申請維持 `CONFIRMED` 且不釋出時段；一張訂單只能申請一次。核准時重新檢查是否已開始／已報到，再取消並釋出；拒絕則維持預約有效。
- 後台人工取消仍可處理當天尚未開始、未報到的訂單；若已有待審特殊申請，必須使用審核 API。下方 `cancellationPolicy` 的操作資格是會員自助操作規則。
- 僅 `ADMIN` 可審核。`APPROVED` 表示已核定、待人工辦理退款；本次不呼叫綠界退款、不寄信或簡訊。會員重新查詢訂單即可看到結果。
- `REFUNDED` 為保留狀態，本次沒有登記退款完成 API，不能因核准而顯示「已退款」。現場收款確認及 `payment_transactions.NEEDS_REFUND` 異常款項處理仍由金流模組另行處理。

### 沿用的取消與查詢 API

`POST /orders/{orderId}/cancellations` 繼續傳 `{"reason":"行程變更"}`，成功回 200 與更新後的 `OrderResponse`。取消資格及金額均由後端重算。

會員 `GET /orders`、`GET /orders/{orderId}`，以及後台訂單列表、明細與排程中的訂單，都增加以下欄位。舊欄位保留；金額均為整數元。

| 欄位 | 用途 |
| --- | --- |
| `cancellationPolicy` | 依目前後端時間計算的會員取消資格與預估退款；以此控制按鈕，不依使用者電腦日期判斷 |
| `suggestedRefundAmount` | 一般取消時保存的政策建議金額；取消前為 null，特殊申請核准取消時為 0 |
| `approvedRefundAmount` | 審核核定金額；尚未核定為 null，一般退款拒絕時為 0 |
| `specialCancelStatus` | `NONE`、`PENDING`、`APPROVED`、`REJECTED` |
| `specialCancelReason` | 會員申請原因 |
| `reviewNote` | 審核備註或不核准原因 |
| `reviewedBy`、`reviewedAt` | 審核人員 ID 與時間，由後端寫入 |

例如已付款 501 元、提前 4 天的訂單會回：

```json
{
  "cancellationPolicy": {
    "kind": "GENERAL",
    "reason": "預約日 1～4 天前取消",
    "daysBefore": 4,
    "bookingDate": "2026-12-10",
    "rate": 50,
    "refundAmount": 250,
    "isPaid": true,
    "canCancel": true,
    "canRequestSpecialCancellation": false
  }
}
```

`kind` 可為 `GENERAL`、`SAME_DAY`、`BLOCKED`、`NOT_APPLICABLE`。顯示一般取消用 `canCancel`，顯示特殊申請用 `canRequestSpecialCancellation`。`refundAmount` 是即時試算；取消後請改顯示保存的 `suggestedRefundAmount` 或 `approvedRefundAmount`，避免隨日期變更而重算歷史退款。

### 新增三支 API

路徑均加 `/api/v1`，成功皆回 **200 與更新後的 OrderResponse**，不需 Idempotency-Key。

| 方法與路徑 | 權限／操作 |
| --- | --- |
| `POST /orders/{orderId}/special-cancellation-requests` | MEMBER，限本人；提交當天特殊取消原因 |
| `POST /backoffice/orders/{orderId}/refund-reviews` | ADMIN，審核已取消、已付款且 `PENDING_REVIEW` 的一般退款 |
| `POST /backoffice/orders/{orderId}/special-cancellation-reviews` | ADMIN，審核 `specialCancelStatus=PENDING` 的已確認訂單 |

特殊申請 body：

```json
{"reason":"當天身體不適，申請特殊取消"}
```

一般退款核准 body（`expectedVersion` 換成最新查詢值；金額換成該訂單建議金額或全額）：

```json
{"expectedVersion":1,"decision":"APPROVE","approvedRefundAmount":250,"reviewNote":"依政策核准，後續人工辦理退款"}
```

一般退款 `decision` 省略時為 `APPROVE`；核准必填金額，只接受政策建議金額或訂單全額。若選 `REJECT`，必填 `reviewNote`，金額省略或填 0，退款狀態改為 `REJECTED`。

特殊申請核准 body（允許工作人員核定 0 至訂單已付總額；未付款只接受 0）：

```json
{"expectedVersion":2,"decision":"APPROVE","approvedRefundAmount":100,"reviewNote":"核准特殊取消及部分退款"}
```

特殊申請不核准 body：

```json
{"expectedVersion":2,"decision":"REJECT","reviewNote":"不符合特殊取消條件，原預約仍可使用"}
```

審核前必須重新 GET 最新 `version`。核准一般退款或有退款金額的特殊取消後，`refundStatus=APPROVED`；特殊取消核准金額為 0 時維持 `NOT_REQUIRED`。`paymentStatus` 仍表示原付款狀態，不因審核而改為 `UNPAID`。

### 錯誤處理

| HTTP／code | 前端處理 |
| --- | --- |
| 400 `VALIDATION_FAILED`／`INVALID_REFUND_AMOUNT` | 顯示必填欄位／金額規則；拒絕小數、負數及超過訂單總額 |
| 400 `REVIEW_NOTE_REQUIRED` | 拒絕申請／退款時必填原因 |
| 409 `SAME_DAY_CANCELLATION_REQUIRED` | 重新查詢，已確認訂單改顯示特殊申請 |
| 409 `SPECIAL_CANCELLATION_SAME_DAY_ONLY` | 不是當天，使用一般取消 |
| 409 `SPECIAL_CANCELLATION_EXISTS` | 已申請過，不重送；重新顯示申請結果 |
| 409 `VERSION_CONFLICT` | 訂單已被其他人更新，重新 GET，不能直接覆寫 |
| 409 `REFUND_NOT_REVIEWABLE`／`SPECIAL_CANCELLATION_NOT_PENDING` | 已處理或狀態不符，關閉審核操作並重新查詢 |
| 409 `ORDER_CHECKED_IN`／`BOOKING_ALREADY_STARTED` | 停用取消及核准；申請後也可能因報到／開始而無法核准 |

### 前端因應清單

1. **會員一般取消**：保留原 API；改讀 `order.cancellationPolicy` 作為按鈕及試算依據，成功後重新載入訂單。原本的前端 `evaluateCancellation()` 可保留作呈現輔助，最終以後端結果為準。
2. **會員當天特殊申請**：把目前「請洽場館櫃台」提示改成原因表單，僅 `canRequestSpecialCancellation=true` 可提交；提交後顯示「審核中，預約仍有效」。
3. **會員結果顯示**：加入特殊申請狀態、核定金額及不核准原因；拒絕後原預約仍有效，核准退款不顯示成退款完成。
4. **後台一般退款審核**：在已取消且 `refundStatus=PENDING_REVIEW` 的訂單明細加入建議金額、依政策／全額核准及拒絕操作。
5. **後台特殊申請審核**：在 `specialCancelStatus=PENDING` 的訂單明細加入核准／拒絕及金額／原因欄位，核准後刷新訂單與排程棋盤。
6. **版本與角色**：兩種審核只讓 ADMIN 操作，每次傳最新 `expectedVersion`；收到 409 就重新查詢狀態。註冊、個人資料、建立管理員及付款跳轉可沿用現有串接。

其他既有串接限制：會員付款僅信用卡；取消／報到以整張訂單為單位；場地名稱由 courtId 對照；QR 掃碼、分項取消／報到仍未提供。場地與費率為分開資源，沒有跨多次請求的一次性交易。

CORS 允許 localhost:5173、5174 及設定的 Vercel origin。續期／登出需 cookie、`credentials` 及 `X-Requested-With: BookingClient`；建議沿用 Vite／Vercel 的 `/api` 代理，避免跨站 cookie 限制。

## 8. 金流整合與驗證

在同一個 Spring Boot 專案驗證 ECPay 簽章、交易識別及實收金額後，注入 PaymentConfirmationService 呼叫：

```java
confirmVerifiedPayment(orderId, paidAmount, providerTransactionReference);
```

金額須等於 totalAmount。成功更新為 CONFIRMED／PAID 並移除占用 TTL，同筆交易可重送。已到期訂單不能復活，遲到付款須補償。會員不可直接宣告付款成功。

示範付款只更新狀態，不連綠界。ECPay 測試環境付款與回呼已整合；本次取消／退款審核只核定金額與狀態，原卡退刷及現場收款／退費仍由金流或人工流程處理。

在 backend 執行 `docker compose --profile test run --rm tests` 使用獨立 booking_test 資料庫；雲端連線與部署見[雲端部署手冊](AZURE_DEPLOYMENT.md)。
