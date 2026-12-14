# Dependency Management Policy

> [English](dependency-management.md) | [简体中文](../i18n/zh-Hans-CN/deployment/dependency-management.md) | [繁體中文](../i18n/zh-Hant-TW/deployment/dependency-management.md)

This document defines how the team upgrades dependencies and handles CVE fixes. JobCopilot does not use Dependabot: its configuration and workflows were removed, so every upgrade is a manual pull request.

---

## Policy at a glance

Every dependency PR targeting `main` or `develop` requires [at least one approval from someone other than the author](../BRANCHING_AND_COMMITS.md), including patch updates and emergency fixes.

| Update type | Notes |
|---|---|
| **Patch / minor** | Check the release notes for behavior changes. |
| **Major** (`X → X+1`) | Only with a rationale (CVE ID, performance need or EOL date), a compatibility checklist from the upstream changelog and passing tests. |
| **CVE emergency fix** | May require a major upgrade. Include an impact analysis and a regression plan. |

---

## Scheduled scan

`.github/workflows/dependency-check-nightly.yml` runs OWASP dependency-check every Sunday at 02:00 UTC and uploads the report as an artifact. It is not part of per-PR CI, so transient false positives do not block merges.

---

## Handling CVEs and security exceptions

1. Check the [nightly OWASP report](https://github.com/hzhan516/JobCopilot/actions/workflows/dependency-check-nightly.yml) or GitHub Security Advisories.
2. If a CVE has a patched **patch/minor** version, bump it in a small PR.
3. If the only fix is a **major** version bump:
   - Open a manual PR with a compatibility assessment.
   - Add the CVE ID and severity to the PR description.
   - Add a suppression entry to `backend/owasp-suppressions.xml` **only** if the CVE is a confirmed false-positive.
   - Obtain approval from at least one reviewer other than the author before merging.

### Adding an OWASP suppression

File: `backend/owasp-suppressions.xml`

Only add suppressions when you have evidence that the CVE does not affect the project's usage of the dependency. Include:

- The CVE ID.
- A short justification.
- A link to the upstream issue or release note.

```xml
<suppress>
  <notes>
    CVE-20XX-XXXXX is a false positive for our usage because the vulnerable
    endpoint is not exposed. See: https://...
  </notes>
  <cve>CVE-20XX-XXXXX</cve>
</suppress>
```
