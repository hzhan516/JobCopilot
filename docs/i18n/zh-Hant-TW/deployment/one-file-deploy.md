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

## 拒絕條件與遷移方法

- Compose 資料卷的憑證沒有紀錄（缺少先前執行產生的 `<env-file>.d/<project>/compose.env`），或紀錄與變數檔不一致。將實際部署值寫入檔案，並帶一次 `--credentials-rotated`。
- 必填鍵缺漏或為空、別名衝突，或密碼仍是舊版內建的預設值（`resume_pass`、`guest`、`minioadmin`）。先前版本內建這些預設值：先在執行中的資料儲存裡修改（PostgreSQL 用 `ALTER USER`，RabbitMQ 用 `rabbitmqctl change_password`；MinIO 和 Redis 重啟時採用新值），把新值寫入檔案，並帶一次 `--credentials-rotated`。
- 會略過或偽造遷移的資料庫升級設定：`FLYWAY_BASELINE_ON_MIGRATE=true`、`FLYWAY_BASELINE_VERSION`，或 `prod` 下的 `SPRING_FLYWAY_ENABLED=false`。刪除這些行；見[資料庫初始化與遷移](DOCKER_DEPLOY.md#資料庫初始化與遷移)。
- 非本工具建立的命名空間。僅當該命名空間確屬本次安裝時才使用 `--adopt-namespace`。
- 現有 Secret 中的憑證與檔案不一致。請把已部署的值複製到檔案中；腳本不會替你輪換憑證。
- 資料卷存在但找不到建立它們時使用的 Secret。從 chart 自管 Secret 遷移時傳入 `--previous-secret <舊名稱>`，腳本比對憑證後寫入新 Secret。
- 任何情況下都不刪除卷、帳號或 Secret。
