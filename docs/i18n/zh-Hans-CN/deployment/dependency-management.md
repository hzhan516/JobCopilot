# 依赖管理策略

> [English](../../../deployment/dependency-management.md) | [简体中文](dependency-management.md) | [繁體中文](../../zh-Hant-TW/deployment/dependency-management.md)

本文说明团队如何升级依赖和处理 CVE。JobCopilot 不使用 Dependabot：其配置和工作流已删除，所有升级都通过手工 PR 完成。

## 策略概览

向 `main` 或 `develop` 提交的依赖更新 PR 均须[经作者以外的至少 1 名审查者批准](../BRANCHING_AND_COMMITS.md)，包括补丁和紧急修复。

| 更新类型 | 要求 |
| --- | --- |
| 补丁 / 次版本 | 检查 release notes 中的行为变化。 |
| 主版本 | 须说明原因（CVE ID、性能需求或停止维护日期），附基于上游变更日志的兼容性清单和测试通过的证据。 |
| CVE 紧急修复 | 可能需要升级主版本；必须附影响分析和回归计划。 |

## 定期扫描

`.github/workflows/dependency-check-nightly.yml` 每周日 02:00 UTC 执行 OWASP dependency-check 并上传报告。它不在每个 PR 的 CI 中运行，避免短暂误报阻断合并。

## CVE 与安全例外

1. 查看夜间 OWASP 报告或 GitHub Security Advisories。
2. 若补丁/次版本已修复，提交小型手工 PR。
3. 若只能升级主版本，提交兼容性评估、CVE ID 和严重度，并取得作者以外至少 1 名审查者的批准。
4. 只有确认误报时才能修改 `backend/owasp-suppressions.xml`，且必须记录理由和上游依据。
