# 羽球場館線上預約系統

Vue 3／Vite 前端與 Java 21／Spring Boot／PostgreSQL 後端。提供場地日曆、會員預約、訂單及共用場館後台；**前台與後台皆已完成真實 API 串接並部署至 Vercel**，ECPay 信用卡付款已完成完整端對端測試（含付款通知 email 驗證）。

## 線上網址

| 用途 | 網址 |
| --- | --- |
| 前端網站（Vercel） | [https://software-engineering-frontend-five.vercel.app](https://software-engineering-frontend-five.vercel.app) |
| 後台管理看板 | [https://software-engineering-frontend-five.vercel.app/admin](https://software-engineering-frontend-five.vercel.app/admin) |
| 後端 API（Azure） | `https://ccu-booking-api-1fd823.azurewebsites.net` |
| Swagger 中文說明 | [開啟 Swagger](https://ccu-booking-api-1fd823.azurewebsites.net/swagger-ui.html) |
| 後端健康檢查 | [檢查 API 與資料庫](https://ccu-booking-api-1fd823.azurewebsites.net/api/v1/health) |

> Vercel 已透過 [vercel.json](vercel.json) 將 `/api/*` 反向代理至 Azure 後端並處理 SPA 路由。`azure/backend.config.json` 已將上述 Vercel 網址加入 `corsAllowedOrigins`，同步套用至 Azure App Settings 的 `CORS_ALLOWED_ORIGINS` 後即可完整支援線上重整自動續期與登出。

## 目前前端完成度

| 模組 | 狀態 | 說明 |
| --- | --- | --- |
| 共用場館後台 (`/admin`) | ✅ 已串接真實 API | 真實 JWT 登入與 RBAC（`FRONT_DESK`／`ADMIN`）、每日排程棋盤看板、臨櫃／電話代訂（支援多時段）、訂單列表分頁、修改聯絡資料與備註、整張訂單報到／撤銷與取消、維修封場、場地主檔／費率規則／每週營業時間／特殊日曆例外管理、本機示範付款確認 |
| 退款與當天特殊取消審核 (`/admin` 訂單明細) | ✅ 已串接 V9 API | **一般退款審核**：依政策建議金額核准、特例全額核准或不核准（原因必填）。**當天特殊取消審核**：核准時輸入退款金額（0～已付總額的整數）並釋出時段，不核准時原因必填、預約維持有效。僅 ADMIN 可送出（櫃台只能看），送出前重新取得最新 `version`，版本衝突或已處理（409）時自動重新載入；有待審特殊申請時停用手動取消，訂單列表顯示「當天特殊申請待審」 |
| 建立管理員帳號 (`/admin`) | ✅ 已完成 | 僅 ADMIN 可見；可建立新管理員帳號（email、密碼、姓名、手機） |
| 全站 API 載入狀態 | ✅ 已完成 | 統一 API 客戶端 (`src/api/client.js`)、自動 401 Token 續期與全站「資料讀取中...」動畫 |
| 路由角色守衛 | ✅ 已完成 | 角色不符自動導回對應端（後台人員 → `/admin`；會員 → `/`） |
| 會員註冊 (`/`) | ✅ 已完成 | Header 登入 dialog 支援登入／註冊切換，註冊後自動登入 |
| 個人資料頁 (`/profile`) | ✅ 已完成 | 可修改姓名與手機，email 唯讀，即時同步登入者資訊 |
| 前台場地查詢 (`/`) | ✅ 已串接真實 API | 場地棋盤圖即時顯示可預約／已預約／鎖定中／維護封場／已過五種狀態 |
| 前台結帳 + ECPay 付款 (`/booking`) | ✅ 已串接真實 API | 進結帳自動鎖定時段（Hold）並倒數計時，支援綠界信用卡線上付款完整流程 |
| 我的預約 + 取消 (`/my-bookings`) | ✅ 已串接真實 API | 訂單列表、ECPay 付款回傳處理。取消資格與退款試算以後端 `cancellationPolicy` 為準（5 天前全額／1～4 天前 50%）。預約日當天改為**特殊取消申請**（原因必填，每筆限一次，審核前預約仍有效）。顯示申請進度、核定退款金額與不核准原因；核准退款顯示為「待場館辦理」，不顯示為已退款 |
| 後台現場收款確認／綠界退款 | ⏳ 待後端提供 API | 後端尚未提供現場收款記帳、`NEEDS_REFUND` 清單、實際退款執行與「已退款」（`REFUNDED`）登記 API；目前審核只記錄核定金額，退款需人工辦理 |

## 文件入口

- [後端串接手冊](backend/README.md)：本機啟動、範例資料、帳號、API 流程及串接限制。
- [雲端部署手冊](backend/AZURE_DEPLOYMENT.md)：Neon 連線、Azure 設定、打包與部署。
- [綠界金流串接手冊](backend/ECPAY.md)：信用卡付款流程、本機 ngrok 測試刷卡、付款狀態與常見問題。
- [取消與退款串接（V9）](backend/README.md#7-取消與退款串接v9)：取消政策、當天特殊申請與退款審核的 API、欄位及錯誤碼。
- [需求規格](REQUIREMENTS.md)：完整目標需求，不代表目前功能全部完成。

## 啟動前端

需要 Node.js 22.16+，在專案根目錄執行：

```powershell
npm.cmd install
npm.cmd run dev
```

依終端機顯示網址開啟，預設為 `http://localhost:5173`。首頁 `/` 為場地預約、`/booking` 為結帳、`/my-bookings` 為個人訂單、`/admin` 為共用後台。

### 本機開發切換後端目標（Vite Proxy）

前端開發伺服器已於 [vite.config.js](vite.config.js) 設定 `/api` 反向代理，預設連線至本機 Docker 後端 (`http://localhost:8080`)。若要改連 Azure 雲端後端，可複製 [.env.example](.env.example) 為 `.env` 並設定後重啟 `npm.cmd run dev`：

```env
VITE_API_PROXY_TARGET=https://ccu-booking-api-1fd823.azurewebsites.net
```

> 前台與後台頁面皆已串接真實 API，ECPay 信用卡付款流程已完成端對端測試驗證。

## 啟動本機後端

開啟 Docker Desktop（Linux containers），不需另外安裝 Java、Maven 或 PostgreSQL：

```powershell
cd backend
docker compose up --build -d postgres backend
```

Swagger：`http://localhost:8080/swagger-ui.html`。範例資料與本機示範帳號（`admin@booking.local`、`frontdesk@booking.local`）請閱讀[後端串接手冊](backend/README.md)。

## 直接使用 Azure API（不需 Docker）

前端開發（透過 `.env` 設定 `VITE_API_PROXY_TARGET`）、Vercel 正式站或 Postman 皆可直接呼叫已部署的 Azure 後端，不需啟動 Docker，也不需安裝本機 Java 或 PostgreSQL。

Postman 將 `baseUrl` 改為 `https://ccu-booking-api-1fd823.azurewebsites.net`（後面不加 `/api/v1`，collection 已包含此前綴）。

雲端使用共用的 Neon 資料庫，新增、修改與取消都會實際影響共用資料。請自行註冊會員或使用已授權之後台帳號；本機示範帳號與模擬付款在 Azure 上停用，`demo:seed` 和完整流程版 Postman 請使用本機環境。

首次呼叫可能因閒置暖機而較慢，可先開啟健康檢查，確認 `status` 與 `database` 都是 `UP`。瀏覽器的 CORS、登入續期及 cookie 限制見[後端串接手冊第 7 節](backend/README.md#7-取消與退款串接v9)末段。需要修改或除錯後端程式時，請使用本機開發環境。
