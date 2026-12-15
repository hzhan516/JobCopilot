<!-- Language Switcher / 语言切换 / 語言切換 -->
> [English](../../../deployment/DOCKER_DEPLOY.md) | [简体中文](../../zh-Hans-CN/deployment/DOCKER_DEPLOY.md) | [繁體中文](DOCKER_DEPLOY.md)

# Docker/Podman 部署指南

用一份變數檔完成三種部署方式，見[單檔部署](one-file-deploy.md)。

## 環境要求

- **Docker**: 20.10+ 或 **Podman**: 4.0+
- **Docker Compose**: 2.0+ 或 **podman-compose**: 1.0+
- 記憶體：至少 4GB 可用記憶體
- 磁碟：至少 10GB 可用空間

## 快速開始

### 1. 設定環境變數

**推薦方式：使用網頁配置工具**

直接用瀏覽器開啟 `docs/deployment/env-setup.html`（無需啟動伺服器）：

1. 在頁面右上角選擇語言（EN / 简体中文 / 繁體中文）
2. 填寫必填項（標記為紅色星號 *）
3. 對金鑰類變數（如 `JWT_SECRET`、`INTERNAL_API_KEY`）點擊**生成**按鈕以獲取安全隨機值
4. 查看頂部進度條，確保所有必填變數已完成
5. 點擊**下載 .env**，儲存到專案根目錄

**備選方式（命令列）：**

```bash
# 複製環境變數範本
cp .env.example .env

# 編輯 .env 檔案，填入必要的設定
vim .env
```

必要設定項目：

- `JWT_SECRET`: JWT 簽名金鑰（生產環境必須修改）
- 一個相容 LiteLLM 的模型服務金鑰，例如 `GEMINI_API_KEY`、`OPENAI_API_KEY` 或 `ANTHROPIC_API_KEY`
- `LLM_TEXT_MODEL`、`LLM_VISION_MODEL` 和 `LLM_EMBEDDING_MODEL`: 與所選模型服務前綴匹配的模型名稱
- `LLM_EMBEDDING_MODEL_DIMENSION`: 嵌入模型輸出維度（必須與所選模型一致，預設 1536）
- `CAPTCHA_ENABLED`: 是否啟用 CAPTCHA 驗證（`true`/`false`，預設 `true`）
- `CAPTCHA_TOLERANCE`: 滑動容差像素（預設 `8`）
- `CAPTCHA_MAX_ATTEMPTS`: 每個挑戰最大驗證次數（預設 `5`）
- `CAPTCHA_TOKEN_EXPIRY`: Token 快取 TTL，單位秒（預設 `300`）

預設情況下，專案可以透過 LiteLLM 使用 Gemini 模型，因此本地開發只需要設定 `GEMINI_API_KEY`，除非您選擇其他模型服務。

Google Cloud ADC 是選用項。只有在您主動將 LiteLLM 設定為使用 Vertex AI 模型時才需要。
註：如果您在系統運行時修改了 .env 中的 LLM 提供商、模型或維度，您必須執行 "docker compose up -d" 以應用新的環境變數。單純的重啟服務將不會生效。


### 2. 啟動服務

#### 使用 Docker

```bash
# 建置並啟動所有服務
docker-compose up -d

# 檢視日誌
docker-compose logs -f

# 停止服務
docker-compose down

# 停止並刪除資料卷（謹慎使用）
docker-compose down -v
```

#### 使用 Podman

```bash
# 方法 1: 使用 podman-compose
podman-compose up -d

# 方法 2: 使用 podman 原生 compose（Podman 3.0+）
podman compose up -d

# 檢視日誌
podman-compose logs -f

# 停止服務
podman-compose down
```

### 3. 驗證服務狀態

```bash
# 檢視所有容器狀態
docker-compose ps
# 或
podman-compose ps

# 透過公開 Nginx 入口進行健康檢查
curl http://localhost/health
curl http://localhost/api/actuator/health

# AI 服務預設僅在 Docker 內網暴露；從容器內部檢查
docker compose exec ai-service python -c "import urllib.request; print(urllib.request.urlopen('http://localhost:8000/health').read().decode())"
```

## 服務存取位址

| 服務     | 位址               | 說明                      |
|--------|------------------|-------------------------|
| 前端介面   | http://localhost | 統一入口 (包含 Web 與 API 代理) |
| 系統健康   | http://localhost/health | 整體服務狀態                |

## 服務職責

### AI 服務 (Python FastAPI)

除了履歷/職位剖析、嵌入生成、精排與對話外，AI 服務現已包含**增量模型訓練閉環**：

1. **職位資料集同步**：當職位成功剖析後，後端將其寫入 `job_dataset` 資料表（訓練語料庫）。
2. **評分標籤消費**：當用戶對職位進行評分時，後端將評分標籤訊息發送至 `ai.queue.feedback` 佇列。
3. **反饋緩衝**：AI worker 將反饋轉換為帶標籤的特徵樣本，並寫入 Redis 緩衝區。
4. **LightGBM 重新訓練**：當樣本閾值（`MIN_SAMPLES_FOR_RETRAIN=10`）達成時，worker 將緩衝反饋與 baseline features 合併，訓練 LightGBM ranker，並將 `ranker_model_<version>.txt` 和 `latest_meta.json` 等版本化 artifact 寫入 MinIO。
5. **熱重載**：model manager 從 MinIO 載入最新模型，並在 worker 發布 Redis `ai.model.reload` 通知時重新載入。

`POST /api/v1/admin/recompute-model` 僅保留相容性並返回棄用提示；定時重新訓練由 `ai-worker` 負責。

## 常用指令

### 檢視日誌

```bash
# 所有服務日誌
docker-compose logs -f

# 特定服務日誌
docker-compose logs -f backend
docker-compose logs -f ai-service
docker-compose logs -f postgres
docker-compose logs -f redis
```

### 重新啟動服務

```bash
# 重新啟動所有服務
docker-compose restart

# 重新啟動特定服務
docker-compose restart backend
```

### 重建服務

```bash
# 重新建置並啟動（程式碼更新後）
docker-compose up -d --build

# 僅重建特定服務
docker-compose up -d --build backend
```

### 進入容器

```bash
# 進入後端容器
docker-compose exec backend sh

# 進入資料庫容器
docker-compose exec postgres psql -U resume_user -d resume_assistant
```

## 資料持久化

資料透過 Docker 卷持久化儲存：

- `postgres-data`: PostgreSQL 資料庫資料
- `rabbitmq-data`: RabbitMQ 訊息佇列資料
- `redis-data`: Redis 快取與狀態資料
- `shared-storage`: 上傳的履歷檔案（後端和 AI 服務共享）

```bash
# 檢視卷
docker volume ls

# 備份資料（PostgreSQL）
docker-compose exec postgres pg_dump -U resume_user resume_assistant > backup.sql

# 還原資料
docker-compose exec -T postgres psql -U resume_user resume_assistant < backup.sql
```

## 永久刪除帳號

在維運人員啟用之前，使用者自助刪除和管理員的**永久刪除**都會以 `PURGE_UNAVAILABLE` 拒絕。請求受理後帳號立即受限並回傳 `202`，隨後由背景工作清除資料庫紀錄、佇列與死信訊息、儲存檔案和緩衝中的回饋樣本。

### 啟用步驟

1. 設定 `INTERNAL_API_KEY`（開關開啟但未設定金鑰時後端拒絕啟動），保持 `ACCOUNT_PURGE_ENABLED=false`。
2. 備份資料庫，然後將資料庫和**全部**後端副本一起升級。自 `V34` 起，舊版後端無法再認領待傳送的命令，也無法為清除中的帳號新增資料。
3. 升級**全部** `ai-service` 和 `ai-worker` 副本。新版消費者在後端能回應 `/api/internal/ai/work` 之前會暫停；舊版消費者根本不會查詢，必須全部停止。
4. 確認沒有舊容器、舊程序或一次性工作仍在執行，且後端已就緒。
5. 設定 `ACCOUNT_PURGE_ENABLED=true` 並重建後端。

停用時將開關改回 `false`。已受理的工作仍會執行完畢。有未完成工作時不要回滾到舊版本。

### 工作狀態

| 狀態 | 含義 | 處理方式 |
|------|------|----------|
| `ACCEPTED`、`CLEANING` | 帳號已受限，清理排隊或進行中 | 等待 |
| `RETRY_WAIT` | 進行中的工作尚未結束，或某個清理步驟失敗、稍後重試 | 查看後端日誌中的原因 |
| `NEEDS_VERIFICATION` | 某次傳送、消費或上傳結果不明，重試用盡，或某個檔案與其他帳號共用 | 見下文 |
| `PURGED` | 所有受控副本均已刪除並核對 | 無需處理；工作紀錄保留 90 天 |

可能仍在進行的傳送或上傳絕不會因逾時變為成功。在**管理後台 → 使用者 → 永久刪除工作**中填寫查核依據之前，須確認相關程序已無法繼續動作（例如已重新啟動或容器已刪除）。時間經過不是依據。

### 清理範圍之外

資料庫和物件儲存備份、日誌、已傳送給模型供應商的資料，以及已經用回饋訓練出的模型，不在本次清理範圍內，請依各自的保留政策處理。升級到 `V34` **之前**已刪除的對話、履歷或職缺所遺留的副本同樣不在範圍內：沒有紀錄能說明它們屬於誰，如有需要請自行檢查舊的死信訊息和附件目錄。還原清除之前的備份會讓資料重新出現。

## 故障排查

### 連接埠衝突

如果啟動時報連接埠衝突錯誤，修改 `docker-compose.yml` 中的連接埠對應：

```yaml
ports:
  - "8081:8080"  # 將主機連接埠改為 8081
```

### 記憶體不足

如果容器頻繁重新啟動，可能是記憶體不足：

```bash
# 檢視容器資源使用
docker stats

# 增加 Docker 記憶體限制（Docker Desktop）
```

### 清理建置快取

```bash
# 清理未使用的映像檔、容器、卷
docker system prune -a --volumes

# 重新建置
docker-compose up -d --build --force-recreate
```

### CAPTCHA 速率限制觸發

**現象**：請求 CAPTCHA 挑戰時回傳 `429 Too Many Requests`。

**原因**：同一 IP 在 1 分鐘內超過 20 次 CAPTCHA 請求。

**解決**：等待 1 分鐘讓速率限制快取過期，或在 `.env` 中設定 `CAPTCHA_ENABLED=false` 以在本機測試時停用 CAPTCHA。

### 406 PRECONDITION_FAILED（RabbitMQ）

**現象**：後端日誌出現 `channel.close(reply-code=406, reply-text=PRECONDITION_FAILED - inequivalent arg 'x-dead-letter-exchange'...)`。

**原因**：RabbitMQ 中已存在同名佇列，但參數不同。佇列參數不可變。

**解決**：執行佇列重置腳本並重新啟動後端：
```bash
cd backend && ./scripts/reset-rabbitmq-queues.sh
cd .. && docker-compose up -d --build backend
```

或徹底重建 RabbitMQ（刪除卷）：
```bash
docker-compose down -v
docker-compose up -d
```

### "Relation does not exist"（PostgreSQL）

**現象**：後端日誌出現 `ERROR: relation "outbox_message" does not exist`。

**原因**：`outbox_message` 表在資料庫初始化完成後才新增。`docker-entrypoint-initdb.d` 僅在首次初始化時執行。

**解決**：手動執行初始化 SQL：
```bash
docker exec -i jobcopilot-postgres \
  psql -U resume_user -d resume_assistant \
  < backend/app/src/main/resources/db/migration/init_outbox_message.sql
```

或重建資料庫卷：
```bash
docker-compose down -v
docker-compose up -d
```

### `FATAL: database "resume_assistant" does not exist`（PostgreSQL）

**現象**：後端或 PostgreSQL 健康檢查報錯 `database "resume_assistant" does not exist` 或 `role "resume_user" does not exist`。

**原因**：`postgres-data` 資料卷已被初始化過（例如使用預設的 `postgres` 憑證或來自之前的專案）。PostgreSQL 的 `docker-entrypoint-initdb.d` 以及 `POSTGRES_USER`/`POSTGRES_DB` 環境變數僅在資料目錄為空時的**首次**初始化生效。

**解決**：刪除資料卷並重新初始化：
```bash
docker-compose down
docker volume rm <project_name>_postgres-data
docker-compose up -d
```

## 生產環境部署

1. 修改 `.env` 檔案：
   ```
   SPRING_PROFILES_ACTIVE=prod
   JWT_SECRET=<強金鑰>
   POSTGRES_PASSWORD=<強密碼>
   RABBITMQ_PASS=<強密碼>
   ```

2. 使用生產環境設定：
   ```bash
   docker compose up -d --build
   ```

3. 設定反向代理（Nginx/Traefik）

4. 啟用 HTTPS（Let's Encrypt）

## 佇列參數變更與重置

RabbitMQ 佇列一旦建立，其參數不可變。如果應用程式程式碼變更了佇列宣告（例如加入 `x-dead-letter-exchange` 以支援 DLX/DLQ），Spring AMQP 在嘗試重新宣告已有佇列時會回報 `406 PRECONDITION_FAILED` 錯誤。

### 開發環境

刪除舊佇列，讓 Spring AMQP 在下次啟動時自動重新宣告：

```bash
cd backend
./scripts/reset-rabbitmq-queues.sh
```

然後重新啟動後端容器：

```bash
docker-compose up -d --build backend
```

### 生產環境

建議安排在維護時段執行：
1. 停止生產者（backend），防止新訊息進入。
2. 排空或備份受影響佇列中的訊息。
3. 透過 RabbitMQ Management UI 或 CLI 刪除舊佇列。
4. 重新啟動後端服務，Spring AMQP 將使用新參數宣告佇列。

如果訊息遺失可接受，也可以直接使用 `reset-rabbitmq-queues.sh` 腳本。

## 資料庫初始化與遷移

全新的 `postgres-data` 卷由 `backend/app/src/main/resources/db/init.sql` 初始化。之後的所有變更都是 `db/migration/` 中的 Flyway 遷移，兩個設定檔下都會自動執行：

- **Compose**：一次性服務 `db-migrate` 在後端啟動前，用後端映像升級資料庫。更新程式碼後請重新建置映像（`docker compose up -d --build`）。`db-migrate` 回報 `ClassNotFoundException` 表示使用的是此步驟出現之前建置的映像。
- **其他安裝方式**（Kubernetes、本機啟動後端）：後端在啟動時升級。多個副本透過資料庫鎖依序執行。

### 支援的起始狀態

升級前請先備份資料庫（`pg_dump`）。寫入任何內容之前會先識別結構：

| 資料庫 | 處理方式 |
|--------|----------|
| 空庫 | 執行全部遷移 |
| 由 Flyway 遷移（任意版本） | 執行待處理的遷移 |
| 由目前的 `init.sql` 或 V33 之前發布的 `init.sql` 建立 | 按等價版本納入管理 |
| 由早於管理表的 `init.sql` 建立（無論是否跑過舊版 `db-migrate` 重放） | 按 V24 納入，再補齊 |
| 同上，但被舊版生產預設值誤標為 V32 基線 | 由 V33 向前修復 |

其他情況（外來或手動改過的結構、更早的 `init.sql` 快照、失敗或更新版本的遷移歷史）一律拒絕：資料庫保持原樣，後端不會就緒。日誌會列出它與最接近的已知狀態的差異。請對齊這些物件，或還原受支援版本做的備份，然後重新啟動。在兩個遷移之間中斷的升級會在下次啟動時繼續。

### 舊版本遺留的設定

請從私有變數檔中刪除以下幾行；後端、`db-migrate` 和 `scripts/deploy.py` 都會拒絕它們：

- `FLYWAY_BASELINE_ON_MIGRATE=true` 和 `FLYWAY_BASELINE_VERSION`（帶 `SPRING_` 前綴的同樣適用）。
- `prod` 設定下的 `SPRING_FLYWAY_ENABLED=false`。`dev` 下允許，此時後端只檢查資料庫是否為最新；Compose 中的 `db-migrate` 仍會升級。
- `SPRING_FLYWAY_TARGET`、`SPRING_FLYWAY_TABLE`、`SPRING_FLYWAY_SCHEMAS`、`SPRING_FLYWAY_DEFAULT_SCHEMA` 和 `SPRING_FLYWAY_LOCATIONS`。

## 注意事項

1. **Podman 使用者**：
    - 確保安裝 `podman-compose`
    - 或使用 `podman compose`（Podman 3.0+ 原生支援）
    - 如果遇到權限問題，檢查 SELinux 設定

2. **Windows 使用者**：
    - 使用 WSL2 執行 Docker
    - 檔案共享效能可能較慢

3. **Mac 使用者**：
    - Docker Desktop 記憶體預設 2GB，建議增加到 4GB+
