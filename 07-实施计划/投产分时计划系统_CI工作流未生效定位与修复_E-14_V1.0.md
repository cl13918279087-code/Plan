# 投产分时计划系统 · CI 工作流从未在 GitHub 生效的定位与修复（E-14）V1.0

- 日期：2026-12-18 05:00
- 触发：准备给 CI 补前端作业时发现仓库结构问题
- 结论：**过去所有「CI 绿」都是本机跑等价命令得出的结论。GitHub 侧一个 workflow 都没有，一次运行都没有。** 已把工作流搬到仓库根并补前端作业，YAML 与每条命令均本地验通。

---

## 一、问题

工作流文件原先在 `08-源代码/cutplan/.github/workflows/ci.yml`。

GitHub 只识别**仓库根目录**的 `.github/workflows/`。本仓库根是 `投产分时计划/`（顶层是 01-需求文档…08-源代码 与两份 README），因此：

- `gh workflow list -R cl13918279087-code/Plan` → **空**
- `gh run list -R cl13918279087-code/Plan -L 5` → **空**

也就是说 7 道后端门禁、`ddl-check`、`integration-tests` 三个作业，**从未在 GitHub 上跑过一次**。之前记录里写的「CI 转绿」「app-ci 6/6」「IT 早已在 CI」，准确讲都是「本机跑同一串命令通过」，不是「托管 CI 通过」。这是我要更正的第二处口径错误（第一处是 E-11 里「IT 没进 CI」）。

另有一条同源问题：`develop` 比 `origin/develop` **ahead 69**，远端最新是 `625abf3`（PR #2 merge）。所以即使工作流位置对了，没有 push 也不会触发。

## 二、修法

1. `git mv 08-源代码/cutplan/.github .github`（连带 `pull_request_template.md`）。
2. 三个后端作业各加
   ```yaml
   defaults:
     run:
       working-directory: 08-源代码/cutplan
   ```
   作业里的相对路径（`scripts/tools/*.py`、`cutplan-infrastructure/...`、maven 多模块）因此全部照旧，不需要逐条改路径——这一点很重要：逐条改路径是下一次漂移的来源。
3. 新增 `web-test` 作业（`working-directory: 08-源代码/cutplan-web`）：Node 20 + 缓存 `package-lock.json` → `npm ci` → `npm run typecheck`（`vue-tsc --noEmit`）→ `npm test`（vitest）→ `npm run build` → 上传 `dist`。
   为什么 typecheck 和 build 都跑：`vue-tsc` 能过、`vite build` 未必过（模板/动态导入/资源引用），而发版用的是 `dist`。

## 三、本地实证（没有 GitHub 也要能自证）

| 项 | 命令 | 结果 |
| --- | --- | --- |
| YAML 可解析 | `yaml.safe_load` | 4 个 job：`build`(11 step) / `ddl-check`(3) / `integration-tests`(7) / `web-test`(7)，working-directory 全部正确 |
| Gate 6 | `python3 scripts/tools/check_errorcode_args.py` | 29 个带占位符错误码，未发现漏传参 |
| Gate 7 | `sh scripts/tools/selftest_deploy.sh` | 语法 ✓ / D-24 定界 ✓ / 探活负向跳过（CI 无实例）→ exit 0 |
| 前端 typecheck | `npm run typecheck` | 无输出（0 错误） |
| 前端单测 | `npx vitest run` | **28 文件 / 199 例全通过**，3.85s |
| 前端构建 | `npm run build` | ✓ built in 864ms |

## 四、还没做的一步（需要人点头）

**push**。远端 `origin/develop` 落后本地 69 个提交，把修复推上去才会真正触发第一次托管 CI。这是对外动作，且会让一个从未运行过的流水线在远端第一次跑起来（大概率会有环境差异导致的红），我没有擅自推。

推上去之后预期要修的点（提前写明，免得把第一次红记成事故）：
- `ddl-check` 的 psql 循环依赖 migration 文件名排序，GitHub runner 的 `sort` 是 C locale，与本地一致，但若某天加了带中文注释的文件名排序会变——目前看无风险。
- `web-test` 的 `npm ci` 依赖 lockfile 与 package.json 完全一致；本地刚跑过 `npm run build`，若 `dist` 被误提交会干扰缓存，`.gitignore` 需确认已忽略 `dist/`。

## 五、口径更正（写进台账 L-52）

| 场合 | 过去说法 | 实际 |
| --- | --- | --- |
| 各阶段记录、验收单 | 「CI 7 道门禁常绿」「app-ci 6/6 绿」 | 本机等价命令通过；GitHub 侧 0 个 workflow、0 次运行 |
| 验收单 V1.3 里「门禁未红」行 | 同上 | 同上；已在本记录与之并列说明 |

不因此改变质量结论——本机跑的就是同一串命令，698 例、199 例的数字是真的。但**「托管 CI 绿」这个说法在 push 之前不能用**。
