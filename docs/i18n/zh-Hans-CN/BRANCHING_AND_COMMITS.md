# 分支策略与提交规范

> **Languages:** [English](../../BRANCHING_AND_COMMITS.md) | 简体中文 (current) | [繁體中文](../zh-Hant-TW/BRANCHING_AND_COMMITS.md)

本文档定义了 JobCopilot 项目的 Git 工程标准，涵盖分支策略、提交规范、代码审查流程和发布管理。

> **状态：** 已采纳  
> **范围：** JobCopilot 组织下的所有仓库  
> **语言：** 英语（主文件） | [English](../../BRANCHING_AND_COMMITS.md) | [繁體中文](../zh-Hant-TW/BRANCHING_AND_COMMITS.md)

---

## 1. 分支策略

每项变更使用一个短期工作分支。从计划合入的目标分支创建工作分支，让审查者只看到本次要合入的变更。

| 目标分支 | 用途 | PR 示例 |
|----------|------|---------|
| `main` | 稳定代码和版本发布 | `hotfix/789-connection-pool` → `main` |
| `develop` | 集成和测试 | `feat/123-resume-upload` → `develop` |

从 `develop` 合入 `main` 时，需单独发起 PR 并获得批准。原功能 PR 的批准仅对该 PR 有效。

### 分支命名规范

```
{type}/{issue-number-or-short-description}
```

**类型：**

| 类型 | 用途 | 示例 |
|------|---------|---------|
| `feat` | 新功能 | `feat/123-resume-upload` |
| `fix` | Bug 修复 | `fix/456-login-timeout` |
| `hotfix` | 生产环境紧急修复 | `hotfix/789-connection-pool` |
| `chore` | 维护、依赖更新 | `chore/200-bump-spring-boot` |
| `docs` | 仅文档变更 | `docs/300-deployment-guide` |
| `refactor` | 代码重构，无行为变更 | `refactor/400-extract-validator` |
| `test` | 测试添加 | `test/500-auth-edge-cases` |
| `perf` | 性能改进 | `perf/600-vector-caching` |
| `ci` | CI/CD 配置 | `ci/700-add-jacoco` |
| `style` | 代码格式化 | `style/800-spotless-format` |

**规则：**
- 全部小写，空格用连字符替代
- `type/` 后最多 50 个字符
- 有 issue 编号时优先包含；否则使用清晰的短描述
- 合并后只清理短期工作分支

### 分支生命周期目标

| 分支类型 | 目标生命周期 | 最大生命周期 | 超期处理 |
|-------------|----------------|------------------|-------------------|
| Feature | 1-3 天 | 5 天 | 必须拆分为更小的 PR |
| Bug fix | <1 天 | 2 天 | 优先审查 |
| Hotfix | <4 小时 | 1 天 | 紧急审查流程 |

**>500 行的 PR 缺陷率高出 40%。积极拆分。**

---

## 2. 提交规范：Conventional Commits

每次提交必须遵循 [Conventional Commits](https://www.conventionalcommits.org/) 规范。

### 格式

```
<type>(<scope>): <subject>

<body>

<footer>
```

### 类型参考

| 类型 | 使用时机 | 示例 |
|------|-------------|---------|
| `feat` | 新功能 | `feat(api): add resume upload endpoint` |
| `fix` | Bug 修复 | `fix(db): resolve N+1 query in job listing` |
| `perf` | 性能改进 | `perf(vector): optimize cosine similarity` |
| `refactor` | 无行为变更 | `refactor(job): extract ScreenshotValidator` |
| `docs` | 文档 | `docs(deploy): add Docker Desktop troubleshooting` |
| `test` | 仅测试 | `test(auth): add SSO edge cases` |
| `chore` | 构建/工具 | `chore(deps): bump Spring Boot to 3.5.8` |
| `ci` | CI/CD 变更 | `ci: add JaCoCo coverage threshold` |
| `style` | 仅格式化 | `style: apply Spotless formatting` |
| `revert` | 回退之前提交 | `revert: feat(api): add resume upload` |

### 范围参考

| 范围 | 区域 | 典型文件 |
|-------|------|--------------|
| `api` | API 层 | `backend/api/src/...` |
| `app` | 应用层 | `backend/app/src/...` |
| `domain` | 领域层 | `backend/domain/src/...` |
| `infra` | 基础设施层 | `backend/infrastructure/src/...` |
| `trigger` | 触发层 | `backend/trigger/src/...` |
| `db` | 数据库 | `backend/**/db/`, migrations |
| `deploy` | 部署 | `docker-compose*.yml`, `.env.example` |
| `docs` | 文档 | `docs/`, `README.md` |
| `ci` | CI/CD 流水线 | `.github/workflows/` |
| `frontend` | 前端应用 | `frontend/` |
| `ai` | AI 服务 | `ai-service/` |

### 质量规则

1. **原子提交** —— 每次提交一个逻辑变更
2. **祈使语气** —— "add feature" 而非 "added feature"
3. **主题 ≤ 72 字符** —— 必须能放入 `git log --oneline`
4. **正文每行 72 字符** —— 终端可读
5. **引用 Issue** —— `Fixes #123` 或 `Refs #456`
6. **main 上不允许 WIP 提交** —— 先 squash 或交互式 rebase
7. **破坏性变更必须显式声明：**
   ```
   feat(api)!: change auth header format
   
   BREAKING CHANGE: Authorization header now requires "Bearer " prefix.
   ```

---

## 3. 代码审查流程

### PR 模板

所有 PR 使用 `.github/PULL_REQUEST_TEMPLATE.md` 中的模板。必需部分：

- **What** —— 一句话
- **Why** —— 链接到 Issue 或问题陈述
- **How** —— 技术方案、关键决策
- **Testing** —— 带强制检查的检查清单
- **Checklist** —— 自审查验证

### PR 大小指南

| 大小 | 变更行数 | 审查时间 | 缺陷率 |
|------|--------------|-------------|-------------|
| XS | <10 | 5 分钟 | ~0% |
| S | 10-50 | 15 分钟 | ~5% |
| M | 50-200 | 30 分钟 | ~15% |
| L | 200-500 | 60 分钟 | ~25% |
| XL | >500 | 120+ 分钟 | ~40% |

**规则：PR >400 行必须拆分。**

### 审查 SLA

| 优先级 | 首次审查 | 批准 | 升级 |
|----------|-------------|----------|------------|
| Hotfix | 30 分钟 | 1 小时 | 通知 on-call |
| Critical | 2 小时 | 4 小时 | DM 团队负责人 |
| Normal | 4 小时 | 24 小时 | 每日站会 |
| Low | 24 小时 | 48 小时 | 每周审查 |

### 审查评论分类

所有审查评论加前缀：

| 前缀 | 含义 | 阻塞合并？ |
|--------|---------|--------------|
| `blocking:` | 合并前必须修复 | 是 |
| `suggestion:` | 考虑此改进 | 否 |
| `nit:` | 风格/格式偏好 | 否 |
| `question:` | 需要澄清 | 可能 |
| `praise:` | 做得好 | 否 |
| `thought:` | 长期考虑 | 否 |

### 批准规则

审查者需选择 **Approve** 才算批准。发表评论、请求审查或 CI 通过均不计为批准。可通过 `.github/CODEOWNERS` 查找熟悉相关文件的审查者。涉及数据库迁移、安全修复或配置变更时，建议尽早邀请相关领域的成员参与。

---

## 4. 分支保护规则

### `main` 和 `develop`

两个分支均为受保护分支。以下规则适用于所有变更，包括文档、紧急修复和自动化依赖更新。

- 只能通过拉取请求（PR）合并变更，禁止直接推送。
- 每个 PR **至少需要 1 名审查者批准**。审查者须有仓库写入或管理权限，且不能是 PR 作者。
- 新提交改变待审查内容时，原批准失效。合并前须解决全部审查讨论。
- 任何具备上述权限的其他成员都可批准，无需指定代码所有者批准。满足全部条件后，有写入权限的作者可自行点击合并。
- 管理员和自动合并也须遵守这些规则。禁止强制推送或删除受保护分支。`main` 保持线性历史。

以上为仓库规范。实际执行情况需在 GitHub 的分支设置中单独核实。

### `release/*` 分支（可选）

```yaml
required_reviews: 1
require_status_checks:
  - "Backend Build & Test"
  - "Frontend Build & Test"
```

---

## 5. CI/CD 集成

### 合并前 CI 流水线

向 `main` 或 `develop` 发起 PR 时，两个工作流都会运行。相应工作流在目标分支可用后，将以下两项来自 GitHub Actions 的检查设为必需。

- `documentation-version` 对每个 PR 检查版本一致性和 Markdown 链接。
- `Service tests` 要求后端、前端和 AI 服务的任务全部成功。只有改动仅涉及 Markdown 文件（`*.md`）和根目录 `LICENSE` 时才跳过这三项任务。`docs/` 下的部署清单和脚本仍会触发全部三项任务。变更检测失败或任务意外跳过时，检查不通过。

| 阶段 | 检查 | 目标时长 |
|-------|--------|----------------|
| 格式化与风格 | Spotless, ESLint, Ruff, Prettier | <30秒 |
| 类型检查 | TypeScript strict, mypy | <60秒 |
| 单元测试 | JUnit 5, pytest | <3 分钟 |
| 集成测试 | Spring Boot + Testcontainers | <5 分钟 |
| 安全扫描 | Trivy, OWASP dependency-check | <2 分钟 |
| 构建 | Maven package, Vite build, Docker build | <3 分钟 |

**总目标：<10 分钟**

### CI 规则

- 合并前必须通过目标分支要求的所有检查
- 不稳定测试 24 小时内隔离
- 新代码不得降低覆盖率
- 安全发现（HIGH/CRITICAL）阻塞合并

---

## 6. 发布管理

### 语义化版本控制 (SemVer)

```
MAJOR.MINOR.PATCH[-prerelease]

示例：
  1.0.0        → 首个稳定版本
  1.1.0        → 新功能，向后兼容
  1.1.1        → Bug 修复
  2.0.0        → 破坏性变更
```

### 版本升级决策矩阵

| 变更类型 | 版本升级 | 示例 |
|-------------|-------------|---------|
| 破坏性 API 变更 | MAJOR | 删除端点、变更响应结构 |
| 新功能（向后兼容） | MINOR | 添加端点、新的可选字段 |
| Bug 修复 | PATCH | 修复计算错误、拼写错误 |
| 性能改进 | PATCH | 优化查询（行为不变） |
| 依赖更新（兼容） | PATCH | 升级 lodash minor |
| 依赖更新（破坏性） | MAJOR or MINOR | 评估下游影响 |

### 容器优先发布

我们**只发布 Docker 镜像** —— 不发布到 Maven Central、npm registry 或 PyPI。

**制品仓库：** `ghcr.io/<owner>/jobcopilot`

| 组件 | 镜像标签 | 示例 |
|-----------|-----------|---------|
| 后端 | `ghcr.io/<owner>/jobcopilot/backend:vX.Y.Z` | `backend:v1.2.0` |
| 前端 | `ghcr.io/<owner>/jobcopilot/frontend:vX.Y.Z` | `frontend:v1.2.0` |
| AI 服务 | `ghcr.io/<owner>/jobcopilot/ai-service:vX.Y.Z` | `ai-service:v1.2.0` |

**标签策略：**
- `vX.Y.Z` —— 精确发布（不可变）
- `vX.Y` —— minor 线（最新 patch）
- `vX` —— major 线（最新 minor）
- `latest` —— 滚动更新，仅用于开发/测试

### 自动发布 (release-please)

我们使用 [release-please](https://github.com/googleapis/release-please) 进行零接触发布：

1. 使用 conventional commits 合并 PR 到 `main`
2. `release-please` 创建发布 PR，包含：
   - `package.json` / `pom.xml` 版本升级
   - `CHANGELOG.md` 更新
3. 人工审查并合并发布 PR
4. 自动创建 Git 标签 `vX.Y.Z`
5. 发布带自动生成说明的 GitHub Release
6. 构建并推送 Docker 镜像到 `ghcr.io/<owner>/jobcopilot/*:vX.Y.Z`
7. **不发布到包管理器** —— 容器是唯一的分发制品

### 热修复流程

```
1. 从最新发布标签创建分支：
   git checkout -b hotfix/issue-XXX-description v1.2.0

2. 实现修复并附带测试

3. 带 'hotfix' 标签的 PR → 加速审查（1 名审查者）

4. 合并到 main 并 cherry-pick 到发布分支（如存在）

5. 立即打补丁标签：
   git tag -a v1.2.1 -m "Hotfix: resolve ..."
   
   # 容器镜像通过 GitHub Actions 从标签自动重建

6. 部署到生产环境

7. 事后：将回归测试添加到 CI
```

**SLA：发现后 4 小时内完成修复部署**

---

## 7. Git 安全

### 凭据泄漏预防

**Pre-commit hooks**（通过 lefthook 或 husky 管理）：
- 对暂存文件运行 gitleaks 扫描
- 检查 detect-secrets 基线

**CI 扫描：**
- 需要运行服务测试的 PR 在后端任务成功后执行 Trivy 文件系统扫描。

### 紧急响应（凭据暴露）

1. **立即撤销凭据** —— 不要等待历史清理
2. 使用 `git filter-repo` 或 BFG Repo-Cleaner 移除
3. 如需重写历史，请与仓库管理员和 GitHub 支持团队协调。禁止直接推送到 `main` 或 `develop`。
4. 联系 GitHub 支持清除缓存
5. 审计凭据使用日志
6. 轮换所有可能暴露的凭据
7. 将模式添加到 pre-commit hooks

> **⚠️ 警告：** 即使从历史中移除，也假设凭据已泄露。克隆过仓库的人可能在缓存中保留了它。

### 提交签名（推荐）

```bash
# SSH 签名（比 GPG 更简单）
git config --global gpg.format ssh
git config --global user.signingkey ~/.ssh/id_ed25519.pub
git config --global commit.gpgsign true
```

---

## 8. 仓库卫生

### .gitignore 检查清单

**始终忽略：**
- `node_modules/`, `venv/`, `__pycache__/`
- `.env`, `.env.local`, `.env.*.local`
- `*.key`, `*.pem`, `*.p12`
- `.DS_Store`, `Thumbs.db`
- `*.log`, `logs/`
- `dist/`, `build/`, `out/`
- `coverage/`, `.nyc_output/`
- `.idea/`, `.vscode/`（共享设置除外）

**永不忽略：**
- `.gitignore` 本身
- Lockfiles（`package-lock.json`, `yarn.lock`, `pnpm-lock.yaml`）
- `.env.example`（无秘密的模板）
- `docker-compose.yml`
- `Makefile`, `Taskfile`

### 过期分支清理

每月检查超过 30 天的工作分支，确认已合入预定目标后再删除。清理时始终排除 `main` 和 `develop`。

---

## 9. 指标与健康看板

### 每周追踪

| 指标 | 良好 | 优秀 | 目标 |
|--------|------|-------|--------|
| PR 审查时间 | <24h | <4h | <4h |
| PR 合并时间 | <48h | <24h | <24h |
| CI 流水线 | <15 分钟 | <10 分钟 | <10 分钟 |
| CI 通过率 | >90% | >95% | >95% |
| 分支生命周期 | <5 天 | <3 天 | <3 天 |
| 过期分支 | <20 | <10 | 0 |
| 代码审查覆盖率 | >80% | >95% | 100% |

### 仓库健康评分

每周在 `.github/health-dashboard.md` 追踪

---

## 10. 常用 Git 命令速查表

```bash
# 开始功能开发
git checkout -b feat/123-description main

# 保持分支 rebase
git fetch upstream
git rebase upstream/main

# PR 前清理
git rebase -i upstream/main
# pick → 保留
# squash → 与前一个合并
# fixup → 合并，丢弃信息
# reword → 修改信息
# drop → 删除

# 修复最后一条提交信息
git commit --amend

# 撤销最后提交（保留变更）
git reset --soft HEAD~1

# 查找丢失的提交
git reflog

# 恢复删除的分支
git reflog | grep "checkout: moving"
git checkout -b recovered-branch <sha>

# 从历史中移除文件 (BFG)
bfg --delete-files filename
git reflog expire --expire=now --all
git gc --prune=now --aggressive
```

---

## 致谢

本文档改编自：
- [Conventional Commits](https://www.conventionalcommits.org/)
- [GitHub Flow](https://docs.github.com/en/get-started/quickstart/github-flow)
- [Semantic Versioning](https://semver.org/)
- [AfrexAI Git Engineering](https://github.com/afrexai/git-engineering)

---

*最后更新：2026-12-13*
