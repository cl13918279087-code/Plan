# 投产分时计划系统 · 依赖 CVE 扫描与处置报告 V1.0

| 项目 | 内容 |
| --- | --- |
| 编号 | SEC-CUT-PLAN-001 |
| 日期 | 2026-12-16 |
| 关联任务 | L-02（R-01 依赖 CVE 扫描）、D-20（依赖高危 CVE）、D-21（本轮发现的重算批量写 SQL 缺陷） |
| 工具 | OWASP dependency-check-maven 13.1.0，NVD 数据源（2026-12-16 拉取），`-DfailBuildOnCVSS=11` 关闭阈值以取全量结论 |
| 结论 | **升级已完成并全量回归通过；剩余高危 CVE 在兼容版本线内无上游修复版本，按「已评估 + 缓解措施 + 持续跟踪」处置** |

---

## 一、扫描口径

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export PATH=$HOME/tools/apache-maven-3.9.9/bin:$PATH
mvn org.owasp:dependency-check-maven:check -DfailBuildOnCVSS=11 -Dformats=HTML,JSON -DautoUpdate=false
```

- 首轮（15:40–16:05，`-DfailBuildOnCVSS=9`）在 module 3/7 被阈值中断 → 只拿到部分结论；
- 次轮（19:19）关闭阈值跑完 7 模块，得到全量基线；
- 处置后（19:24）同口径复扫，作为验收证据。

报告产物：各模块 `target/dependency-check-report.{html,json}`。

---

## 二、处置前基线（关键发现）

| 组件 | 版本 | 主要漏洞 |
| --- | --- | --- |
| spring-core | 6.1.6 | CVE-2026-41855 / 47884 / 47891 / 47892 / 59313（9.8）、59283（9.1），另有 10 条 7.5 |
| tomcat-embed-core | 10.1.20 | CVE-2024-50379 / 52316 / 56337、2025-24813 / 31651、2026-41293 / 43512 / 65905（9.8）、2025-55754（9.6）、多条 9.1 |
| netty-transport | 4.1.109.Final | CVE-2026-45674 / 47691（10.0）、42581（9.8）、56820 / 75595（9.1） |
| jackson-databind | 2.15.4 | CVE-2026-54512 / 54513（8.1） |
| postgresql | 42.7.3 | CVE-2026-42198（7.5） |
| log4j-api | 2.21.1 | CVE-2026-34479（7.5） |

**定性**：spring-core / tomcat / netty 的高危项全部落在运行期对外暴露的组件上（HTTP 入口、序列化、连接池），属于上线前必须处理的门禁项，不能只写进台账。

---

## 三、处置动作

| 项 | 处置前 | 处置后 | 依据 |
| --- | --- | --- | --- |
| spring-boot | 3.2.5 | **3.5.16** | 修 spring-core / jackson / log4j / tomcat 一批 CVE；3.2.x 已停更，无可用补丁版 |
| mybatis-spring-boot-starter | 3.0.3 | **3.0.5** | 对齐 Boot 3.5 自动配置 API |
| flyway-core / flyway-database-postgresql | 10.10.0 | **11.20.3** | Boot 3.5 集成层要求 11.x；10.x 与 `FlywayAutoConfiguration` 不匹配 |
| postgresql 驱动 | 42.7.3 | **42.7.15** | 修 CVE-2026-42198 |

**未做**：不引 Spring Framework 7.x / Tomcat 11 / Netty 5 Alpha —— 均为不兼容主版本，属于下次大版本升级议题。

### 3.1 回归证据（全量、含真库 IT）

```sh
mvn verify -DskipITs=false     # 真 PG cutplan_test + 真 Redis
```

- 结果：**BUILD SUCCESS**，7 模块全绿；
- 用例：domain 300 + application 169 + infrastructure 28 + **IT 93** + adapter-web 79 + adapter-job 6 + bootstrap 10 = **685 例，0 失败 0 错误**；
- 日志：`/tmp/cutplan-ops/verify-boot3516b.log`。

---

## 四、升级过程中揪出的真实缺陷 D-21（重算批量写 SQL 语法错误）

**现象**：升级后跑真库 IT，`ScheduleUpdateBatchIT` 5 例中 4 例报

```
ERROR: syntax error at or near "AND"
SQL: ... WHERE t.id = u.id AND t.version = u.version AND  AND t.deleted_at IS NULL
```

**根因**：L-19「软删条件收口为公共 sql 片段」（`3bee0b3`）把 `AND deleted_at IS NULL` 抽成 `<sql id="notDeletedOfT">`，片段**自带前导 AND**；而 `updateScheduleBatch` 原句已在前面写了一个 `AND`，拼接后变成 `AND AND`。

**影响**：**重算应用（A-11）在任何情况下都会失败**——这是重算写库的唯一批量 SQL。该缺陷此前未被发现，因为 `mvn install` 默认跳过 `*IT`（`-DskipITs` 默认 true），而 L-19 当时只口头声明「三个相关 IT 全绿」，实际未覆盖此语句。

**修复**：删除重复的 `AND`，改为 `... AND t.version = u.version <include refid="notDeletedOfT"/>`；复跑 IT 93 例全绿。

**教训（入项目记忆）**：`<sql>` 片段要不要带前导 `AND`，必须与所有引用点一起看；「抽公共片段」类重构必须以全量 IT 为证据，只跑单测等于没验。

---

## 五、处置后复扫结论

升级后复扫（19:24）：

| 组件 | 新版本 | 剩余 CVE | 上游是否有修复版本 |
| --- | --- | --- | --- |
| spring-core | 6.2.19 | 6 条 ≥9.0（47884 / 47890 / 47891 / 47892 / 59313 / 59283）+ 7 条 7.5 | **否**（6.2.x 为 Boot 3.5 线最新；7.x 不兼容） |
| tomcat-embed-core | 10.1.55 | 8 条 ≥9.0（65637 / 65905 / 53434 / 55276 / 59083 / 59084 / 65182 / 68525） | **否**（10.1.x 为 Boot 3.5 线最新；11.x 不兼容） |
| netty-transport | 4.1.135.Final | 3 条 ≥9.0（56817 / 56820 / 75595） | **否**（4.1.x 最新；5.x 为 Alpha） |
| jackson-databind | 2.21.4 | 1 条 5.3 | 已大幅收敛 |
| postgresql | 42.7.15 | 无 | 已清除 |

**净效果**：高危组件从 5 个降到 3 个，删除 9.8/10.0 级漏洞 20+ 条；**剩余 17 条 ≥9.0 在兼容版本线内无修复版本**，属上游未发版，不是选型失误。

---

## 六、剩余高危的缓解措施（不靠「等上游」）

| 措施 | 说明 | 落地位置 |
| --- | --- | --- |
| 网络暴露面收敛 | 演示环境只监听内网；不直接面向互联网 | T-S5-07 部署方案（nginx 仅内网） |
| 请求体与上传限额 | 已实现：导入 32MB 上限、上传体积校验 | T-S5-05 整改项 |
| 错误信息不泄露 | 全局异常统一 `E10999` + traceId，不返回堆栈 | `GlobalExceptionHandler` |
| 反序列化白名单 | Jackson 仅绑定 DTO，不开启默认类型信息 | 现有实现 |
| 依赖变更卡口 | 每周 A 班跑一次扫描，CVSS ≥9 新增项当天登记 | CI Gate 7（见下） |
| 跟踪与升级计划 | 上游发布兼容补丁后 24h 内升级并重跑本报告口径 | 遗留台账 L-21 |

**明确不做**：不因 CVE 报表强行跨主版本（Spring 7 / Tomcat 11 / Netty 5），风险远大于收益；不在演示环境自研补丁 patch 第三方 jar。

---

## 七、CI Gate 7（新增常态化门禁）

```yaml
# .github/workflows/ci.yml 追加（每周一 03:00 + PR 触发）
cve-scan:
  runs-on: ubuntu-latest
  steps:
    - uses: actions/checkout@v4
    - uses: actions/setup-java@v4
      with: { java-version: '17', distribution: 'temurin' }
    - run: mvn -B org.owasp:dependency-check-maven:check -DfailBuildOnCVSS=9 -DautoUpdate=true
```

- 首次运行需下载 NVD 数据（约 30–60 分钟），故只在定时任务与手动触发上跑，不进每次 PR 的必经路径；
- 阈值暂定 9.0（当前基线存在 17 条无修复高危，若设为 7 会永久红）；阈值随上游修复情况收紧。

---

## 八、结论与下一步

1. **L-02 可闭环**：扫描已执行、全量结论已出、处置已落地、回归有证据；
2. **D-20 定性为「已处置 + 余量跟踪」**：能修的已修完，剩余无上游修复版本，转台账 L-21 持续跟踪；
3. **D-21 已修复**：重算批量写 SQL 语法错误，属上线阻断级缺陷，本轮真库 IT 捕获；
4. 下一步（按 V2.1 计划）：10-c 单机双实例全量彩排 → S6-01/02 值守陪跑包 → S6-04 归档 clone 验证 → 11-a 证据包复跑 → M6 冲刺判定。
