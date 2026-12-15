# 用一份私有變數檔部署

`scripts/deploy.py` 用同一份私有變數檔，透過 Docker Compose、Helm 或純 YAML + Kustomize 安裝或升級 JobCopilot，無需編輯任何模板。需要 Python 3.9+；Compose 還需要 `docker-compose`，叢集部署需要 `kubectl`（使用 chart 時還需要 `helm`）。

## 新環境

內部憑證只產生一次。檔案建立時僅擁有者可讀，且永遠不會被覆寫；部署、升級和重試都不會重新產生。接著填入 AI 供應商的金鑰（以及其他選用設定）。每行一個 `KEY=VALUE`，不加引號。該檔案以純文字讀取，絕不會被執行。

```bash
python3 scripts/deploy.py init --env-file private.env --admin-email you@example.com
```

## 三條指令

```bash
python3 scripts/deploy.py up --mode compose --env-file private.env --build

python3 scripts/deploy.py up --mode helm --env-file private.env \
  --namespace jobcopilot --release jobcopilot --host jobcopilot.local --image-tag <tag>

python3 scripts/deploy.py up --mode yaml --env-file private.env \
  --namespace jobcopilot --host jobcopilot.local --image-tag <tag>
```

把 `up` 換成 `validate`，即可只檢查變數檔並渲染模板，不做任何變更。`helm` 和 `yaml` 需要叢集節點能夠拉取或已經持有映像 `<前綴>jobcopilot-{backend,ai-service,frontend}:<標籤>`（`--image-prefix` 預設 `localhost/`）。

## 目標參數

| 參數 | 適用路徑 | 含義 |
|---|---|---|
| `--project` | Compose | 專案名稱，同時作為容器名稱前綴（預設 `jobcopilot`） |
| `--namespace`、`--release` | Helm、YAML | 命名空間和 Helm release |
| `--host` | Helm、YAML | Ingress 主機名稱 |
| `--image-prefix`、`--image-tag` | 全部 | 要執行的映像；加上 `--build` 時由 Compose 建置 |
| `--kubectl`、`--helm` | Helm、YAML | 要執行的指令，例如 `"sudo -n kubectl"` |
| `--values` | Compose、Helm | 額外的 Compose override 或 Helm values 檔 |
| `--secret-name` | Helm、YAML | Kubernetes Secret 名稱（預設 `jobcopilot-secrets`；YAML 清單固定使用該名稱） |
| `--pause-traffic` | Helm、YAML | 部署時不帶 ingress，用於在使用者回來之前核對遷移 |

## 變數

每個憑證只填一次，其他名稱由部署模板衍生，不要重複填寫同一個值；別名與來源值不一致的檔案會被拒絕。下表中的鍵全部必填。

| 變數 | 衍生名稱 | 使用方 | 敏感 |
|---|---|---|---|
| `ADMIN_EMAIL` | - | backend | 否 |
| `ADMIN_PASSWORD` | - | backend | 是 |
| `JWT_SECRET` | - | backend | 是 |
| `INTERNAL_API_KEY` | - | backend, AI service, AI worker | 是 |
| `POSTGRES_DB` | `SPRING_DATASOURCE_URL` | PostgreSQL, backend | 否 |
| `POSTGRES_USER` | `SPRING_DATASOURCE_USERNAME` | PostgreSQL, backend | 否 |
| `POSTGRES_PASSWORD` | `SPRING_DATASOURCE_PASSWORD` | PostgreSQL, backend | 是 |
| `RABBITMQ_USERNAME` | `SPRING_RABBITMQ_USERNAME`, `RABBITMQ_DEFAULT_USER` | RabbitMQ, backend, AI service, AI worker | 否 |
| `RABBITMQ_PASSWORD` | `SPRING_RABBITMQ_PASSWORD`, `RABBITMQ_DEFAULT_PASS` | RabbitMQ, backend, AI service, AI worker | 是 |
| `REDIS_PASSWORD` | `REDISCLI_AUTH` | Redis, backend, AI service, AI worker | 是 |
| `MINIO_ACCESS_KEY` | `MINIO_ROOT_USER` | MinIO, backend, AI service, AI worker | 否 |
| `MINIO_SECRET_KEY` | `MINIO_ROOT_PASSWORD` | MinIO, backend, AI service, AI worker | 是 |
| `MINIO_MODEL_BUCKET` | - | AI service, AI worker | 否 |
| `LLM_TEXT_MODEL` | - | AI service, AI worker | 否 |

另外，`LLM_TEXT_MODEL` 的供應商前綴要求對應金鑰（`gemini/` 需要 `GEMINI_API_KEY`，`openai/` 需要 `OPENAI_API_KEY`，`anthropic/` 需要 `ANTHROPIC_API_KEY`，`vertex_ai/` 需要 `VERTEX_CREDENTIALS`）。`.env.example` 中其餘變數皆為選用。shell 環境變數不會覆蓋所選檔案。

## 值的去向

- **Compose**：腳本寫出 `<變數檔>.d/`（僅擁有者可存取），後端與 AI 行程各一個檔案，每個容器只拿到它會讀取的變數。執行 `docker compose ... down` 時需要它；其中的機密與變數檔相同。
- **Helm 與 YAML**：腳本建立命名空間和一個只含標準鍵名的 Secret，再以 `secrets.existingSecret`（Helm）或清單中的 Secret 參照（YAML）部署。僅 Compose 使用的設定和容器網路位址不會寫入。

## 哪個值生效

| 設定 | Compose | Helm 與 YAML |
|---|---|---|
| 執行模式 | `SPRING_PROFILES_ACTIVE`（預設 `dev`）同時決定 Spring profile 與 AI 行程的 `ENV` | 同一個鍵；未填寫時以 chart 或資訊清單中的值為準。若 Helm values 已設為非 `dev` 的值而檔案與之矛盾，則拒絕部署 |
| 上傳檔案儲存 | 具名磁碟區（`STORAGE_TYPE=local`） | 固定為 MinIO。其他 `STORAGE_TYPE` 一律拒絕：範本不提供共享磁碟區，後端也沒有 `s3` 或 `oss` 轉接器 |
| Broker 位址 | 網路內服務 | 圖表內建服務，或 `backend.managed.rabbitmqHost` 與 `rabbitmqPort`。檔案中不同的 `RABBITMQ_HOST`、`RABBITMQ_PORT` 會被拒絕 |

正式模式（`prod`）必須提供 `INTERNAL_API_KEY`；`JWT_ACCESS_EXPIRATION` 未填時為一小時，填入開發模式的 24 小時有效期會被拒絕。會讓執行中的正式安裝退回開發模式的部署將被拒絕，除非檔案中寫明 `SPRING_PROFILES_ACTIVE=dev`。

## 代管服務（僅 Helm）

在 values 檔中設定 `global.infraMode=managed`。此時圖表還需要：

- `backend.managed.postgresUrl`、`rabbitmqHost`、`rabbitmqPort`、`redisHost`、`redisPort`。僅支援預設虛擬主機上的明文 AMQP：不支援 TLS、`amqps` 與自訂虛擬主機。
- `aiService.minioEndpoint`：相容 MinIO 的端點，且必須持久保存資料。
- `postgres`、`rabbitmq`、`redis`、`minio` 各自的 `networkPolicy.managed.<service>.peers`：CIDR，或命名空間選擇器加 Pod 選擇器。
- 當連接埠不是 `5432` 與 `443` 時，設定 `networkPolicy.managed.postgres.port` 與 `minio.port`。網路政策比對目標實際監聽的連接埠，`:9000` 的端點需要 `minio.port: 9000`。連接埠填錯時，AI 服務會一直等待儲存、不記錄任何錯誤，也不會變為就緒。

後端僅在啟動時建立上傳儲存桶。若當時端點無法連線，就緒探針仍會通過，但所有上傳都會失敗：端點可連線後請重新啟動後端。

## 重新啟動範圍

部署僅重新啟動讀取到變更值的工作負載；沒有變更時不重新啟動任何東西。在修改任何工作負載之前，待完成的重新啟動會記錄在 Secret 上。若滾動更新失敗或被中斷，排除原因後再次執行同一條指令：它會完成記錄的重新啟動，且僅在新 Pod 就緒後清除記錄。

## 從將上傳檔案存放於 Pod 磁碟的版本升級

先前的 Kubernetes 安裝把上傳檔案存放在 `emptyDir` 中。在檔案遷出之前，`up` 會拒絕替換這些 Pod：請在執行 `helm upgrade`、`kubectl apply` 或 GitOps 同步**之前**，依[將上傳檔案從後端 Pod 磁碟遷出](upload-migration.md)操作。

## 拒絕條件與遷移方法

- Compose 資料卷的憑證沒有紀錄（缺少先前執行產生的 `<env-file>.d/<project>/compose.env`），或紀錄與變數檔不一致。將實際部署值寫入檔案，並帶一次 `--credentials-rotated`。
- 必填鍵缺漏或為空、別名衝突，或密碼仍是舊版內建的預設值（`resume_pass`、`guest`、`minioadmin`）。先前版本內建這些預設值：先在執行中的資料儲存裡修改（PostgreSQL 用 `ALTER USER`，RabbitMQ 用 `rabbitmqctl change_password`；MinIO 和 Redis 重啟時採用新值），把新值寫入檔案，並帶一次 `--credentials-rotated`。
- 會略過或偽造遷移的資料庫升級設定：`FLYWAY_BASELINE_ON_MIGRATE=true`、`FLYWAY_BASELINE_VERSION`，或 `prod` 下的 `SPRING_FLYWAY_ENABLED=false`。刪除這些行；見[資料庫初始化與遷移](DOCKER_DEPLOY.md#資料庫初始化與遷移)。
- 非本工具建立的命名空間。僅當該命名空間確屬本次安裝時才使用 `--adopt-namespace`。
- 現有 Secret 中的憑證與檔案不一致。請把已部署的值複製到檔案中；腳本不會替你輪換憑證。
- 資料卷存在但找不到建立它們時使用的 Secret。從 chart 自管 Secret 遷移時傳入 `--previous-secret <舊名稱>`，腳本比對憑證後寫入新 Secret。
- 任何情況下都不刪除卷、帳號或 Secret。
