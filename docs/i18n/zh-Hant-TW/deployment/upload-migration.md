# 將上傳檔案從後端 Pod 磁碟遷出

先前的版本把 Kubernetes 安裝的上傳檔案存放在每個後端 Pod 的 `emptyDir` 中。替換這樣的 Pod 會銷毀其中的檔案。本版本把上傳檔案存放在 MinIO 中，因此現有安裝需要在改動任何東西之前遷移一次。

Compose 安裝不受影響：繼續使用具名磁碟區 `shared-storage`。

## 能保護什麼，不能保護什麼

- `scripts/deploy.py up` 在修改命名空間、Secret 或任何資訊清單之前檢查正在執行的後端 Pod。只要有 Pod 使用本機儲存就拒絕，除非針對這些 Pod、它們目前的檔案與同一個目標完成過本遷移的驗證。
- **直接執行 `helm upgrade`、`kubectl apply -k` 或 GitOps 同步無法檢查叢集內的檔案。** 對尚未遷移的安裝不要執行其中任何一個。若使用自動同步，請先關閉。
- `emptyDir` 所屬的 Pod 一旦消失就無法復原。切換之後，工作目錄中的備份是 MinIO 之外唯一的副本。

## 開始之前

- Python 3.9+、對該命名空間的 `kubectl` 存取權限，以及本安裝的私有變數檔。
- 一個持久保存資料的相容 MinIO 目標（命名空間內沒有 PersistentVolumeClaim 的 MinIO 會被工具拒絕）：圖表內建、帶 PersistentVolumeClaim 的 MinIO，或你將在 `aiService.minioEndpoint` 中設定的端點。
- 一個有足夠空間存放全部上傳檔案的私有工作目錄，它就是你的備份。
- 後端沒有 HorizontalPodAutoscaler：請先刪除（`kubectl delete hpa -n $NS <name>`），縮容會銷毀被移除 Pod 上的檔案，之後請自行加回：僅當設定了 `backend.autoscaling.enabled` 時，圖表才會重新建立它。也不要驅逐、排空或重新啟動後端 Pod。
- 一個維護時段。從 `freeze` 到切換完成之間，上傳與刪除檔案會失敗；讀取不受影響。
- 讓排隊中的履歷解析先完成，避免仍有請求指向 Pod 磁碟上的檔案。

設定各指令共用的兩個值：

```bash
NS=jobcopilot
WORK=/srv/jobcopilot-upload-backup     # 私有目錄，不要放在儲存庫內
```

Helm release 需要在**每一條**指令後追加 `--release <release>`，使工具只讀取該 release 的 Pod 與資料庫；並在 `run`、`verify`、`restore` 後追加 `--minio-service <release>-jobcopilot-minio`（release 名稱包含 `jobcopilot` 時為 `<release>-minio`）。外部端點要求 `global.infraMode=managed`：改用 `--endpoint https://storage.example`；若本機存取它的位址不同，再加 `--access-url`。PostgreSQL 在叢集外執行時傳 `--keys-file`（見下文）。

## 步驟

1. **規劃**（不修改任何東西）。列出每個副本的每個檔案以及它將取得的物件鍵。

   ```bash
   python3 scripts/upload_migration.py plan --namespace $NS
   ```

2. **凍結。** 在不重新啟動 Pod 的情況下把各上傳目錄設為唯讀，等待未完成的傳輸結束，並確認之後沒有任何變化。不要縮容或重新啟動後端：那會銷毀檔案。

   ```bash
   python3 scripts/upload_migration.py freeze --namespace $NS
   ```

3. **複製並驗證。** 下載到工作目錄、寫入 MinIO、逐一讀回物件比對大小與 SHA-256，然後再次清點各 Pod。任何中斷後重新執行即可；已完成的物件不會重複寫入。

   ```bash
   python3 scripts/upload_migration.py run --namespace $NS \
     --env-file private.env --work-dir $WORK
   ```

4. **暫停流量進行切換。** 切換前先執行 `verify`（參數與 `run` 相同，見[回退](#回退)）：`up` 檢查 Pod、檔案與目標的磁碟區宣告，不檢查儲存桶裡已有的內容。`--pause-traffic` 部署時不帶 ingress。

   ```bash
   python3 scripts/deploy.py up --mode helm --env-file private.env \
     --namespace $NS --release jobcopilot --host <host> --image-tag <tag> --pause-traffic
   ```

5. **透過應用讀取一個舊檔案。** 轉送前端連接埠，用擁有遷移前上傳檔案的帳號登入，下載並比對。

   ```bash
   kubectl port-forward -n $NS service/<frontend-service> 8080:80
   ```

6. **恢復流量**：去掉 `--pause-traffic` 再執行一次同樣的 `up` 指令。

確認無誤之前保留工作目錄；之後刪除它，其中是使用者檔案。

## 工具停止時

| 訊息 | 含義 | 處理 |
|---|---|---|
| `has different content` | 兩個副本，或某個 Pod 與目標，在同一個鍵下有內容不同的檔案。不會覆寫任何內容。 | 決定以哪個為準，在工具之外刪除或改名另一個，然後依序 `thaw`、`freeze`、`run`。 |
| `could belong to any of` | 檔案系統把 `:` 等字元替換成了 `_`，兩個資料庫鍵對應同一個檔案。 | 在資料庫中消除重複參照。 |
| `references ... files that no pod holds` | 這些檔案早已遺失，例如在更早的 Pod 替換中。 | 核對清單。確實已遺失時，帶上印出的 `--acknowledge-missing` 權杖重新執行 `run`；它只對應這份清單。 |
| `autoscaler` | HorizontalPodAutoscaler 可能移除 Pod 及其檔案。 | 刪除它，然後 `freeze`、`run`。 |
| `does not keep its data on a persistent volume claim` | 這個舊安裝的內建 MinIO 使用 `emptyDir`（例如來自 `values-minimal.yaml`），遷入的檔案會隨它的 Pod 一起遺失。 | 先在不改動後端的情況下替該 MinIO 配上 PersistentVolumeClaim，或把它視為無法遷移的開發安裝。 |
| `Cannot inspect` | 某個舊 Pod 沒有執行，無法讀取或排除其中的檔案。 | 讓它執行起來。若其容器從未啟動過（例如 `STORAGE_TYPE=s3`），它從未接收過上傳：確認後自行刪除舊的後端 Deployment。 |
| `still has upload files open` | 仍有傳輸進行中。 | 稍候後重新執行 `freeze`。 |
| `changed after the migration` / `never saw` | 驗證之後出現了新的 Pod 或檔案。 | 執行 `freeze`、`run`，再部署。 |

## 回退

- **切換之前：** `python3 scripts/upload_migration.py thaw --namespace $NS`。舊安裝恢復原狀。
- **切換之後：** 舊 Pod 及其磁碟已不存在，不要回退儲存設定。保持 `STORAGE_TYPE=minio`；舊映像也能使用 MinIO，因此只回退映像，且僅當資料庫版本允許時（見[資料庫初始化與遷移](DOCKER_DEPLOY.md#資料庫初始化與遷移)）。
- **目標中遺失物件：** `restore` 從備份寫回，`verify` 重新讀取全部物件。兩者都不會覆寫內容不同的物件。

```bash
python3 scripts/upload_migration.py restore --namespace $NS --env-file private.env --work-dir $WORK
python3 scripts/upload_migration.py verify  --namespace $NS --env-file private.env --work-dir $WORK
```

紀錄經由另一個副本刪除、檔案仍留在某個副本上的情況，這些檔案也會被遷移：`plan` 列出每個檔案，請對照已清除的帳號檢查。

在 `run` 開始後才確認遺失的檔案會留在 `$WORK/manifest.json` 中，使 `verify` 與 `restore` 報錯：核對工具印出的清單後，從該檔案中刪除對應項目。

## 從叢集外的資料庫匯出鍵

對應用資料庫執行下面的敘述，把輸出檔作為 `--keys-file` 傳入。每行是 `known` 或 `required`、一個定位字元和一個鍵。

```sql
SELECT 'required' || chr(9) || storage_path FROM resume_versions WHERE storage_path IS NOT NULL
UNION SELECT 'known' || chr(9) || regexp_replace(split_part(file_url, 'key=', 2), '&expiry=[0-9]*$', '') FROM messages
 WHERE file_url LIKE '/api/storage/download?%'
UNION SELECT CASE state WHEN 'STORED' THEN 'required' ELSE 'known' END || chr(9) || object_key FROM stored_file;
```

資料庫尚未升級到 V34 時去掉最後一個 `UNION`。用 `psql -At` 匯出，使檔案中只有資料列。
