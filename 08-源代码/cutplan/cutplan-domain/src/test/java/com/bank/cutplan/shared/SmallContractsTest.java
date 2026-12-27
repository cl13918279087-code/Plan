package com.bank.cutplan.shared;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.formula.domain.model.FormulaAst;
import com.bank.cutplan.formula.domain.model.FormulaColumn;
import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import com.bank.cutplan.io.domain.model.ExportJob;
import com.bank.cutplan.io.domain.model.ExportStatus;
import com.bank.cutplan.io.domain.repository.PlanExporter;
import com.bank.cutplan.plan.domain.repository.PlanListRepository;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.event.TaskTimeChangedEvent;
import com.bank.cutplan.task.domain.event.TaskDurationChangedEvent;
import com.bank.cutplan.task.domain.event.TaskMovedEvent;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 「小件」契约收尾：事件标识、审计可读性、跨层 DTO。
 *
 * <p>这些类各自只有一两行，但都是**日志、监控与前端**依赖的稳定契约：
 * 改了 `toString` 格式，日志解析就断；改了 `eventType`，出箱按类型路由就找不到消费者。
 * 所以本类逐条钉住「对外露出的字符串长什么样」，而不是只看覆盖率。
 */
@DisplayName("小件契约：事件标识 / 日志格式 / 跨层 DTO")
class SmallContractsTest {

    private static final Instant NOW = Instant.parse("2026-12-23T02:00:00Z");
    private static final TaskId T1 = TaskId.ofSequence(2);

    @Test
    @DisplayName("Dependency.toString 带方向、类型与 lag：排程日志靠它读依赖")
    void dependencyToString() {
        Dependency dep = Dependency.create(1L, 10L, 20L, DepType.FS, 30);

        assertThat(dep.toString())
            .contains("10 -> 20")
            .contains("FS")
            .contains("lag=30min");
    }

    @Test
    @DisplayName("事件 subject 返回任务业务编号：出箱按它做幂等与去重")
    void eventsExposeSubject() {
        assertThat(new TaskMovedEvent(T1, 1L, 2L, 3, NOW).subject()).isEqualTo(T1);
        assertThat(new TaskTimeChangedEvent(T1, null, TimeRange.of(NOW, NOW.plusSeconds(60)),
            ChangeCause.MANUAL, NOW).subject()).isEqualTo(T1);
        assertThat(new TaskDurationChangedEvent(T1, Duration.ofMinutes(60),
            Duration.ofMinutes(90), NOW).subject()).isEqualTo(T1);
    }

    @Test
    @DisplayName("TaskTimeChangedEvent.isManual：只有手动变更要发通知，重算不回推给人")
    void timeChangeCause() {
        TimeRange after = TimeRange.of(NOW, NOW.plusSeconds(60));

        assertThat(new TaskTimeChangedEvent(T1, null, after, ChangeCause.MANUAL, NOW).isManual())
            .isTrue();
        assertThat(new TaskTimeChangedEvent(T1, null, after, ChangeCause.CASCADE, NOW).isManual())
            .isFalse();
        assertThat(new TaskTimeChangedEvent(T1, null, after, ChangeCause.CONSTRAINT, NOW).isManual())
            .isFalse();
    }

    @Test
    @DisplayName("TaskDurationChangedEvent.isExtending：延长才提示「工期变大」，首次设工期不算")
    void durationExtending() {
        // 首次设工期（before 为 null）不算延长：否则每个新任务都会报一次「工期变大」
        assertThat(new TaskDurationChangedEvent(T1, null, Duration.ofMinutes(60), NOW).isExtending())
            .isFalse();
        assertThat(new TaskDurationChangedEvent(T1, Duration.ofMinutes(60),
            Duration.ofMinutes(90), NOW).isExtending()).isTrue();
        assertThat(new TaskDurationChangedEvent(T1, Duration.ofMinutes(90),
            Duration.ofMinutes(60), NOW).isExtending()).isFalse();
        // 等长不算延长
        assertThat(new TaskDurationChangedEvent(T1, Duration.ofMinutes(60),
            Duration.ofMinutes(60), NOW).isExtending()).isFalse();
    }

    @Test
    @DisplayName("事件类型默认取类名：出箱按类型路由到消费者，改名等于线上无人消费")
    void domainEventTypeDefaultsToClassName() {
        TaskMovedEvent moved = new TaskMovedEvent(T1, 1L, 2L, 3, NOW);

        assertThat(moved.eventType()).isEqualTo("TaskMovedEvent");
    }

    @Test
    @DisplayName("FormulaAst.BinOp 符号是源码写法：报错时原样还给用户")
    void binOpSymbols() {
        assertThat(FormulaAst.BinOp.NE.symbol()).isEqualTo("!=");
        assertThat(FormulaAst.BinOp.GE.symbol()).isEqualTo(">=");
        assertThat(FormulaAst.BinOp.LE.symbol()).isEqualTo("<=");
        assertThat(FormulaAst.BinOp.GT.symbol()).isEqualTo(">");
        assertThat(FormulaAst.BinOp.LT.symbol()).isEqualTo("<");
    }

    @Test
    @DisplayName("跨层 DTO 可构造且带全字段：公式列 / 出箱消息 / 导出结果 / 计划摘要")
    void transportRecords() {
        FormulaColumn column = new FormulaColumn(1L, 9L, "total", "合计", "sum(a,b)", 2, 3, 7, null, null);
        assertThat(column.fieldKey()).isEqualTo("total");
        assertThat(column.formulaVersion()).isEqualTo(7);

        OutboxMessage message = new OutboxMessage(5L, "task.changed", "{}", 2, NOW);
        assertThat(message.topic()).isEqualTo("task.changed");
        assertThat(message.retryCount()).isEqualTo(2);

        PlanExporter.ExportResult result = new PlanExporter.ExportResult("tpl/out.xlsx", 120);
        assertThat(result.fileToken()).isEqualTo("tpl/out.xlsx");
        assertThat(result.totalRows()).isEqualTo(120);

        PlanListRepository.PlanSummary summary = new PlanListRepository.PlanSummary(
            1L, "P-001", "2026 年年终投产", "B-2026-12", NOW, NOW.plusSeconds(3600),
            "IN_PROGRESS", "OWNER");
        assertThat(summary.planCode()).isEqualTo("P-001");
        // role 决定前端按钮是否可点，必须原样带出
        assertThat(summary.role()).isEqualTo("OWNER");
    }

    @Test
    @DisplayName("ExportJob.restore 从库还原：状态原样保留，不重新走创建流程")
    void exportJobRestore() {
        ExportJob restored = ExportJob.restore(3L,
            new ExportJob.Request(9L, 5L),
            new ExportJob.State(ExportStatus.SUCCEEDED, "tpl/out.xlsx", 120, null, NOW),
            new ExportJob.Created(NOW, 1001L));

        assertThat(restored.id()).isEqualTo(3L);
        assertThat(restored.planId()).isEqualTo(9L);
        assertThat(restored.status()).isEqualTo(ExportStatus.SUCCEEDED);
        assertThat(restored.state().totalRows()).isEqualTo(120);
        // 还原出来的文件键必须能直接给前端下载，不需要重新渲染
        assertThat(restored.fileToken()).isEqualTo("tpl/out.xlsx");
    }
}