# cutplan · 投产分时计划系统

生产割接分时计划的编排、排程与可视化。加载 5000 任务 / 15000 依赖，级联重算 ≤ 3 秒。

## 模块与依赖方向

```text
cutplan-domain            纯 Java：聚合、值对象、排程算法、错误码。不依赖任何框架
    ↑
cutplan-application       用例编排、事务边界、端口定义
    ↑
cutplan-infrastructure    MyBatis 仓储实现、Flyway、MinIO、外部系统适配
    ↑
cutplan-adapter-web       REST 控制器、全局异常、traceId
cutplan-adapter-job       定时任务、outbox 扫描
    ↑
cutplan-bootstrap         启动类、配置装配、ArchUnit 架构校验
```

依赖只能指向内层。`cutplan-domain` 不得出现 `org.springframework`、`com.fasterxml`、`org.apache.ibatis`——由 `ArchitectureTest` 在构建时强制。

## 快速开始

```bash
# 1. 准备 JDK 17 与 Maven 3.9+（本机路径写在 scripts/env.sh，source 一次即可）
. ./scripts/env.sh

# 2. 建库（需要本地或可连的 PostgreSQL 15+）
export PGPASSWORD=postgres
./rebuild.sh cutplan_dev postgres localhost 5432

# 3. 编译
mvn -T 1C clean install -DskipTests

# 4. 跑测试（ArchUnit 在此阶段执行）
mvn test

# 5. 启动
mvn -pl cutplan-bootstrap -am spring-boot:run
```

## 目录约定

| 路径 | 内容 |
| --- | --- |
| `cutplan-infrastructure/src/main/resources/db/migration/` | Flyway 脚本，只增不改 |
| `config/checkstyle.xml` | 静态检查规则 |
| `scripts/gen_errorcode.py` | 由详细设计 §10.2 生成 `ErrorCode.java`，禁止手改生成物 |
| `docs/分支策略.md` | 分支、提交、PR、门禁规则 |
| `CONTRIBUTING.md` | 上手、自测清单、提 PR 前检查（摘要；细则以上一行文档为准） |

## 铁律

1. `ErrorCode` 由脚本从设计文档生成。改错误码要改文档，再重跑脚本。
2. DDL 只增不改。已提交的 Flyway 脚本永不修改，变更一律新版本。
3. 时间只能从 `ClockSupport` 取，禁止裸 `OffsetDateTime.now()`。
4. 事务注解只在 `application` 层。
5. 批量更新前按 `task.id` 升序排序，防死锁。
