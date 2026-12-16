# 参与开发

本文只讲「怎么把一次改动安全地送进主干」。设计取舍、接口契约、DDL 说明见 `docs/`，
分支/提交/门禁的完整规则见 [`docs/分支策略.md`](docs/分支策略.md)——那份是权威版本，本文是入口摘要。

## 0. 五分钟上手

```bash
# JDK 17 + Maven 3.9+（本机路径已写在 scripts/env.sh，source 一次即可）
. ./scripts/env.sh                                      # 会回显 JAVA_HOME / mvn / psql 实际指向
# Linux 或换机器：export CP_JDK=/path/to/jdk17 CP_MAVEN_HOME=/path/to/maven 再 source

# 本地库（PostgreSQL 15+，库名随意，密码用 PGPASSWORD 传）
export PGPASSWORD=postgres
./rebuild.sh cutplan_dev postgres localhost 5432       # 删库重建 + 顺序执行全部 Flyway 脚本 + 抽检关键约束

# 编译 + 全量测试（ArchUnit 在 test 阶段跑）
mvn -T 1C clean install -DskipITs

# 启动（默认 8080，库参数用环境变量覆盖）
DB_USER=clzxr DB_PASSWORD=****** DB_NAME=cutplan_dev \
  mvn -pl cutplan-bootstrap -am spring-boot:run
```

`rebuild.sh` 会**删库重建**，只能对本地开发库执行，不要指向任何共享环境。

### 集成测试（IT）

`*IT` 用例默认被跳过（`-DskipITs` 是默认值），它们需要真库：

```bash
createdb -U clzxr cutplan_test                          # 必须空库，IT 自己跑 Flyway
mvn -pl cutplan-infrastructure test -DskipITs=false \
    -Dtest=GanttWindowQueryIT -DfailIfNoTests=false
```

两个坑都踩过：

1. **库里已有表 → Flyway 报 `relation "plan" already exists`**。IT 的基线是空库 + `baselineOnMigrate`，
   用 `rebuild.sh` 建出来的库（表已在、但没有 `flyway_schema_history`）跑 IT 一定失败。
2. **`TRUNCATE` 卡住不返回**：前一个用例没关 `SqlSession`，只读事务握着 `ACCESS SHARE` 锁。
   用例结束必须 `session.close()`。

## 1. 分支与提交

| 场景 | 分支 | 起点 |
| --- | --- | --- |
| 新任务 | `feature/T-S{阶段}-{序号}-{简述}` | `develop` |
| 生产缺陷 | `hotfix/{简述}` | `main`（合回 `main` + `develop`） |
| 发布冻结 | `release/{版本}` | `develop` |

- `main`、`develop` **禁止直推**。本地用钩子兜底（远端保护规则见分支策略）：
  ```bash
  cp scripts/git-hooks/pre-push .git/hooks/pre-push && chmod +x .git/hooks/pre-push
  ```
  紧急放行 `ALLOW_MAIN_PUSH=1 git push origin main`，事后必须补 PR 记录。
- 提交首行以任务编号开头：`T-S1-04 实现 task_id 全局流水生成器`，空行后列要点。
  一个提交只做一件事；`fix`、`update`、`修改` 这类空信息提交不接受。

## 2. 改动前先确认这五条铁律

1. `ErrorCode` 由 `scripts/gen_errorcode.py` 从详细设计 §10.2 生成，**禁止手改生成物**——先改文档再重跑脚本。
2. DDL 只增不改：已提交的 Flyway 脚本永不修改，任何变更都是新 `V{yyyymmddNN}__{简述}.sql`。
3. 时间只从 `ClockSupport` 取，禁止裸 `OffsetDateTime.now()`（否则测试无法注入时钟）。
4. `@Transactional` 只出现在 `application` 层，domain 层保持纯 Java。
5. 批量更新前按 `task.id` 升序排序，防止交叉加锁死锁。

依赖方向由 `ArchitectureTest` 在构建时强制：`domain ← application ← infrastructure ← adapter ← bootstrap`，
`cutplan-domain` 里出现 Spring/Jackson/MyBatis 会直接编译期红。

## 3. 自测清单（提 PR 之前）

```bash
mvn -T 1C clean install -DskipITs                 # 门禁 1、2、5
mvn checkstyle:check                              # 门禁 3
mvn com.github.spotbugs:spotbugs-maven-plugin:4.8.3.1:check   # 门禁 4
python3 scripts/tools/check_errorcode_args.py     # 门禁 6
```

改到 DDL 时再跑一次 `./rebuild.sh <临时库>`，确认从空库顺序执行不报错。
改到 SQL 时贴一条 `EXPLAIN (ANALYZE, BUFFERS)`——只看接口耗时看不出是全表扫还是走索引。

## 4. 提 PR

用 `.github/pull_request_template.md`，四段必须写满：**改了什么 / 为什么 / 怎么验证 / 影响面**。

- 涉及 DDL：必须同时提交新 Flyway 版本脚本，禁止改历史脚本。
- 涉及依赖方向变化：必须附 ADR。
- 「怎么验证」不接受「本地跑通了」——写命令和输出，或贴关键断言。
  未验证的事情写「未验证」，不要写成「通过」。

## 5. 门禁（CI 七道）

| # | 门禁 | 命令 | 失败后果 |
| --- | --- | --- | --- |
| 1 | 编译 | `mvn -T 1C clean compile` | 阻断合并 |
| 2 | 单元测试 | `mvn -T 1C test` | 阻断合并 |
| 3 | 静态检查 | `mvn checkstyle:check` | 阻断合并 |
| 4 | 缺陷扫描 | `spotbugs:check` | 阻断合并（高危） |
| 5 | 架构规则 | `ArchitectureTest` | 阻断合并 |
| 6 | 错误码占位符 | `scripts/tools/check_errorcode_args.py` | 阻断合并 |
| 7 | 部署脚本自检（`sh -n` 语法 + `$VAR` 定界） | `sh scripts/tools/selftest_deploy.sh` | 阻断合并 |

另有 `ddl-check` 作业：空库顺序执行全部 Flyway 脚本，并抽检三条关键约束
（依赖仅 FS、审计表只增不改、基线撤销须有理由）。

## 6. 提交前自问

- 这个改动解决了哪个已记录的问题？对应哪条任务编号？
- 有没有顺手改无关文件？（重构与功能改动必须分开提交）
- 新增的行为有对应的失败用例吗？只写「正常路径」的测试等于没测。
- 日志里有没有打敏感信息？异常有没有被吞掉？

## 7. 报问题

提 Issue 请带上：任务编号（若有）、复现步骤、期望/实际、相关日志（含 traceId）、
数据库版本与迁移版本（`select version, description from flyway_schema_history order by installed_rank desc limit 1`）。
