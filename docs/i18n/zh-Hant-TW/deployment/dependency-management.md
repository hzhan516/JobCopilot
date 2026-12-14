# 相依套件管理策略

> [English](../../../deployment/dependency-management.md) | [简体中文](../../zh-Hans-CN/deployment/dependency-management.md) | [繁體中文](dependency-management.md)

本文說明團隊如何升級相依套件與處理 CVE。JobCopilot 不使用 Dependabot：其設定與工作流程已刪除，所有升級都透過手動 PR 完成。

## 策略概覽

向 `main` 或 `develop` 提出的相依套件更新 PR 均須[經作者以外的至少 1 名審查者核准](../BRANCHING_AND_COMMITS.md)，包括修補版本與緊急修復。

| 更新類型 | 要求 |
| --- | --- |
| 修補 / 次版本 | 檢查 release notes 的行為變更。 |
| 主版本 | 須說明原因（CVE ID、效能需求或停止維護日期），附依上游變更日誌整理的相容性清單與測試通過的證據。 |
| CVE 緊急修復 | 可能需要升級主版本；必須附影響分析與回歸計畫。 |

## 定期掃描

`.github/workflows/dependency-check-nightly.yml` 每週日 02:00 UTC 執行 OWASP dependency-check 並上傳報告。它不在每個 PR 的 CI 中執行，避免暫時性誤報阻擋合併。

## CVE 與安全例外

1. 查看夜間 OWASP 報告或 GitHub Security Advisories。
2. 若修補/次版本已有修正，提交小型手動 PR。
3. 若只能升級主版本，提交相容性評估、CVE ID 與嚴重度，並取得作者以外至少 1 名審查者的核准。
4. 僅在確認誤報時修改 `backend/owasp-suppressions.xml`，且必須記錄理由與上游依據。
