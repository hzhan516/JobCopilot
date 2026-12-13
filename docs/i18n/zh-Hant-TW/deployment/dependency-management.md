# 相依套件管理策略

> [English](../../../deployment/dependency-management.md) | [简体中文](../../zh-Hans-CN/deployment/dependency-management.md) | [繁體中文](dependency-management.md)

本文說明 JobCopilot 如何管理 Dependabot 自動更新，以及 CVE 修復、主版本升級和例行升級的處理方式。

## 策略概覽

向 `main` 或 `develop` 提出的相依套件更新 PR 均須[經作者以外的至少 1 名審查者核准](../BRANCHING_AND_COMMITS.md)，包括修補版本與緊急修復。Dependabot 版本更新與修補版本自動合併工作流程目前已停用。表中的自動合併策略僅在重新啟用後適用。

| 更新類型 | 來源 | 審查要求 | 自動合併 | 說明 |
| --- | --- | --- | --- | --- |
| 修補版本 | Dependabot | 1 人 | 核准且必要檢查通過後 | 低風險安全與錯誤修復。 |
| 次版本 | Dependabot | 1 人 | 否 | 必須檢查 release notes 的行為變更。 |
| 主版本 | Dependabot | 不適用 | 不適用 | 自動關閉；確有需要時以一般 PR 提交相容性評估。 |
| CVE 緊急修復 | 手動 PR | 1 人 | 否 | 必須附影響分析與回歸計畫。 |

## 為何阻止 Dependabot 主版本升級

主版本可能帶來破壞性 API、傳遞相依衝突、計畫外遷移和跨服務回歸成本。因此 Dependabot 忽略 `semver-major`，自動工作流程會關閉漏出的主版本 PR。

確需升級主版本時，請在一般 PR 中說明原因，提供依上游變更日誌整理的相容性清單及既有測試通過的證據。請邀請熟悉相關服務的程式碼擁有者審查，並取得作者以外至少 1 名審查者的核准。

## Dependabot 設定

設定檔：`.github/dependabot.yml`

- Maven、npm、pip 與 GitHub Actions 分別於週一至週四檢查。
- 所有生態系合計最多開啟 10 個 PR。
- 忽略 `version-update:semver-major`。
- 使用自動 rebase 降低人工維護成本。

## 自動化工作流程

- `block-major-upgrades.yml`：辨識並關閉 Dependabot 主版本 PR。
- `dependabot-auto-merge.yml`：重新啟用後僅可自動合併已獲人工核准且必要檢查通過的修補版本。
- `dependency-check-nightly.yml`：每週日 02:00 UTC 執行 OWASP dependency-check 並上傳報告。

## 相依套件 PR 的 CI 行為

- 每個 Dependabot PR 都執行一般測試、lint 與型別檢查。
- Dependabot PR 略過 Docker 建置與 Qodana。
- OWASP dependency-check 僅在夜間任務執行，避免暫時性誤報阻擋一般 PR。

## CVE 與安全例外

1. 查看夜間 OWASP 報告或 GitHub Security Advisories。
2. 若修補/次版本已有修正，等待 Dependabot 或提交小型手動 PR。
3. 若只能升級主版本，提交相容性評估、CVE ID 與嚴重度，並取得作者以外至少 1 名審查者的核准。
4. 僅在確認誤報時修改 `backend/owasp-suppressions.xml`，且必須記錄理由與上游依據。

## 職責與指標

- Dependabot：建立修補/次版本 PR，忽略主版本。
- 程式碼擁有者：3 個工作日內審查次版本 PR。
- 安全負責人：檢查夜間報告並推動 CVE 例外。
- 目標：開啟中的 Dependabot PR 少於 5 個；修補版本 24 小時內合併；次版本 3 個工作日內處理；不允許計畫外主版本進入 `main`。
