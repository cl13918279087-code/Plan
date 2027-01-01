package com.bank.cutplan.application.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.PlanMember;
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.PlanTemplate;
import com.bank.cutplan.plan.domain.TemplateStructure;
import com.bank.cutplan.plan.domain.TemplateStructureCodec;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.plan.domain.repository.PlanTemplateRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.repository.InMemoryDependencyRepository;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import com.bank.cutplan.task.domain.repository.TaskIdVoidRepository;
import com.bank.cutplan.task.domain.service.TaskIdGenerator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 需求 V2.0 · 4.22：模板实例化第一段（计划 + 默认日历落库 + 时间窗推算）。
 *
 * <p>最要命的静默错：回写 {@code calendar_id} 没成功却把占位 0 留在库里（新计划任务排程
 * 指向不存在的日历）、骨架无日历时不建日历、把来源计划的节假日/时间带过来、
 * 时间窗没有按新窗口起点推算。
 */
class PlanTemplateInstantiationServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-27T02:00:00Z");
    private static final Instant T1 = Instant.parse("2026-12-28T02:00:00Z");
    private static final String KEY = "app_release";

    private FakeTemplateRepo templateRepo;
    private FakePlanRepo planRepo;
    private FakeCalendarRepo calendarRepo;
    private FakeCodec codec;
    private InMemoryTaskRepository taskRepo;
    private Seq sequence;
    private PlanTemplateInstantiationService service;

    @BeforeEach
    void setUp() {
        templateRepo = new FakeTemplateRepo();
        planRepo = new FakePlanRepo();
        calendarRepo = new FakeCalendarRepo();
        codec = new FakeCodec();
        taskRepo = new InMemoryTaskRepository();
        sequence = new Seq();
        service = new PlanTemplateInstantiationService(templateRepo, codec, planRepo,
            calendarRepo, taskRepo,
            new TaskIdGenerator(sequence, voidRepo(), taskRepo),
            new InstantiationPorts(new InMemoryDependencyRepository(), new VoidMemberRepo(),
                new VoidFieldRepo()));
    }

    private static TaskIdVoidRepository voidRepo() {
        return new TaskIdVoidRepository() {
            @Override
            public boolean exists(String taskId) {
                return false;
            }

            @Override
            public void insert(String taskId, Long planId, Long operatorId, String reason) {
                throw new UnsupportedOperationException();
            }
        };
    }

    @Test
    @DisplayName("任务树落库：父先于子、parent_id 连到新主键、WBS/sortNo 重算、时间只取新窗口")
    void materializesTaskTreeInParentFirstOrder() {
        TemplateStructure s = structureWithChildren();
        templateRepo.seed(KEY, 2, s);
        InstantiatedPlan created = service.instantiate(KEY, "REL-T1", "带任务树", "B7",
            TimeRange.of(T0, T1), 11L);

        Map<String, Long> pks = service.materializeTasks(created, 11L);

        List<Task> rows = taskRepo.findByPlan(created.planPk());
        assertThat(rows).hasSize(4);
        assertThat(pks).containsOnlyKeys("A", "A1", "A2", "M");
        Task parent = taskRepo.findById(pks.get("A")).orElseThrow();
        Task child1 = taskRepo.findById(pks.get("A1")).orElseThrow();
        Task child2 = taskRepo.findById(pks.get("A2")).orElseThrow();
        Task milestone = taskRepo.findById(pks.get("M")).orElseThrow();
        assertThat(parent.parentId()).isNull();
        assertThat(child1.parentId()).isEqualTo(parent.id());
        assertThat(child2.parentId()).isEqualTo(parent.id());
        assertThat(parent.wbsCode().value()).isEqualTo("1");
        assertThat(child1.wbsCode().value()).isEqualTo("1.1");
        assertThat(child2.wbsCode().value()).isEqualTo("1.2");
        assertThat(milestone.wbsCode().value()).isEqualTo("2");
        assertThat(rows).extracting(Task::taskId).extracting(t -> t.value())
            .doesNotContain("A", "A1", "A2", "M");
        assertThat(parent.calendarId()).isEqualTo(created.calendarId());
    }

    @Test
    @DisplayName("落库细节：有子即汇总且不写工期、叶子工期取模板、里程碑零长、时间取新窗口")
    void materializesSummaryLeafAndMilestoneAttributes() {
        TemplateStructure s = structureWithChildren();
        templateRepo.seed(KEY, 2, s);
        InstantiatedPlan created = service.instantiate(KEY, "REL-T2", "带任务树", "B8",
            TimeRange.of(T0, T1), 12L);

        Map<String, Long> pks = service.materializeTasks(created, 12L);

        Task parent = taskRepo.findById(pks.get("A")).orElseThrow();
        Task leaf = taskRepo.findById(pks.get("A1")).orElseThrow();
        Task milestone = taskRepo.findById(pks.get("M")).orElseThrow();
        assertThat(parent.isSummary()).isTrue();
        assertThat(parent.duration().minutes()).isZero();
        assertThat(leaf.isSummary()).isFalse();
        assertThat(leaf.duration().minutes()).isEqualTo(60);
        assertThat(leaf.planTime()).isEqualTo(created.windows().get("A1"));
        assertThat(milestone.isMilestone()).isTrue();
        assertThat(milestone.planTime().isMilestone()).isTrue();
    }

    @Test
    @DisplayName("取号耗尽（序列超上限）：E30102 冒出，不落任何任务行")
    void rejectsWhenTaskIdSequenceExhausted() {
        TemplateStructure s = structureWithCalendar();
        templateRepo.seed(KEY, 1, s);
        InstantiatedPlan created = service.instantiate(KEY, "REL-T3", "x", "B9",
            TimeRange.of(T0, T1), 13L);
        sequence.next = TaskIdGenerator.MAX_SEQ + 1;

        assertThatThrownBy(() -> service.materializeTasks(created, 13L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30102);
        assertThat(taskRepo.findByPlan(created.planPk())).isEmpty();
    }

    @Test
    @DisplayName("时间窗缺键：当场 IllegalStateException（不把未推算的任务静默落为未排期）")
    void failsWhenWindowMissingForRef() {
        InstantiatedPlan broken = new InstantiatedPlan(7001L, 8001L, KEY, 1,
            Map.of(), structureWithChildren());

        assertThatThrownBy(() -> service.materializeTasks(broken, 14L))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("缺少推算好的时间窗");
    }

    @Test
    @DisplayName("G-93-1：骨架带 active=false 的叶子落库即停用；缺键（null）与 active=true 仍活动")
    void carriesInactiveFlagToNewTasks() {
        TemplateStructure s = structureWithChildren();
        s.tasks.get(1).active = false;
        s.tasks.get(2).active = null;
        s.validate();
        templateRepo.seed(KEY, 5, s);
        InstantiatedPlan created = service.instantiate(KEY, "REL-T5", "停用任务", "B11",
            TimeRange.of(T0, T1), 15L);

        Map<String, Long> pks = service.materializeTasks(created, 15L);

        assertThat(taskRepo.findById(pks.get("A1")).orElseThrow().active()).isFalse();
        assertThat(taskRepo.findById(pks.get("A2")).orElseThrow().active()).isTrue();
        assertThat(taskRepo.findById(pks.get("M")).orElseThrow().active()).isTrue();
    }

    private static final class Seq implements TaskIdSequenceRepository {

        private long next = 100000;

        @Override
        public long nextValue() {
            return next++;
        }

        @Override
        public long currentValue() {
            return next - 1;
        }

        @Override
        public void advanceTo(long value) {
            next = Math.max(next, value + 1);
        }

        @Override
        public void resetTo(long value) {
            next = value + 1;
        }
    }

    private static TemplateStructure structureWithChildren() {
        TemplateStructure s = structureWithCalendar();
        s.tasks = new ArrayList<>();
        s.tasks.add(treeTask("A", null, 1, 120, false));
        s.tasks.add(treeTask("A1", "A", 1, 60, false));
        s.tasks.add(treeTask("A2", "A", 2, 60, false));
        s.tasks.add(treeTask("M", null, 2, 0, true));
        s.dependencies = new ArrayList<>();
        s.validate();
        return s;
    }

    private static TemplateStructure.TemplateTask treeTask(String ref, String parentRef, int sortNo,
                                                           int minutes, boolean milestone) {
        TemplateStructure.TemplateTask t = new TemplateStructure.TemplateTask();
        t.ref = ref;
        t.parentRef = parentRef;
        t.name = "任务" + ref;
        t.durationMinutes = minutes;
        t.milestone = milestone;
        t.sortNo = sortNo;
        return t;
    }

    @Test
    @DisplayName("正常实例化：先插 plan（占位 0）→ 插日历 → 回写 calendar_id；规则照搬、节假日为空")
    void instantiatesPlanAndCalendarAndWritesBackCalendarId() {
        templateRepo.seed("app_release", 3, structureWithCalendar());

        InstantiatedPlan out = service.instantiate(KEY, "REL-2027-01", "2027 年 1 月版本投产",
            "B202701", TimeRange.of(T0, T1), 9001L);

        assertThat(out.templateVersion()).isEqualTo(3);
        assertThat(out.templateKey()).isEqualTo(KEY);
        assertThat(planRepo.rows).hasSize(1);
        Plan plan = planRepo.rows.get(0);
        assertThat(plan.planCode()).isEqualTo("REL-2027-01");
        assertThat(plan.status()).isEqualTo(PlanStatus.DRAFT);
        assertThat(plan.calendarId()).isEqualTo(out.calendarId());
        assertThat(plan.calendarId()).isNotZero();
        // 占位值确实在回写后消失：insert 时写的是 0
        assertThat(planRepo.placeholderAtInsert).isEqualTo(0L);

        PlanCalendar cal = calendarRepo.rows.get(0);
        assertThat(cal.planId()).isEqualTo(out.planPk());
        assertThat(cal.dayMinutes()).isEqualTo(1440);
        assertThat(cal.workWeek()).containsExactly(1, 2, 3, 4, 5, 6, 7);
        assertThat(cal.workPeriods()).hasSize(1);
        assertThat(cal.holidays()).isEmpty();
        assertThat(cal.calName()).isEqualTo("全天候");
    }

    @Test
    @DisplayName("时间窗按新窗口起点推算：根任务落在窗口起点、后继 = 前置完成 + lag（不沿用来源计划时间）")
    void projectsWindowsFromNewWindowStart() {
        templateRepo.seed("app_release", 1, structureWithCalendar());

        InstantiatedPlan out = service.instantiate(KEY, "REL-1", "新计划", "B1",
            TimeRange.of(T0, T1), 1L);

        TimeRange root = out.windows().get("A");
        TimeRange next = out.windows().get("B");
        assertThat(root.start()).isEqualTo(T0);
        assertThat(root.finish()).isEqualTo(T0.plusSeconds(3600));
        // B 依赖 A，lag 30 分钟
        assertThat(next.start()).isEqualTo(T0.plusSeconds(3600 + 1800));
        assertThat(next.finish()).isEqualTo(T0.plusSeconds(3600 + 1800 + 1800));
    }

    @Test
    @DisplayName("骨架不含日历：建 7×24 默认日历并回写，绝不把占位 0 留在 plan.calendar_id")
    void fallsBackToContinuousCalendarWhenStructureHasNone() {
        TemplateStructure s = structureWithCalendar();
        s.calendar = null;
        templateRepo.seed("app_release", 1, s);

        InstantiatedPlan out = service.instantiate(KEY, "REL-2", "无日历模板", "B2",
            TimeRange.of(T0, T1), 1L);

        PlanCalendar cal = calendarRepo.rows.get(0);
        assertThat(cal.calName()).isEqualTo(PlanTemplateInstantiationService
            .FALLBACK_CALENDAR_NAME);
        assertThat(cal.dayMinutes()).isEqualTo(PlanCalendar.MAX_DAY_MINUTES);
        assertThat(planRepo.rows.get(0).calendarId()).isEqualTo(cal.id());
        assertThat(planRepo.rows.get(0).calendarId()).isNotZero();
        assertThat(out.windows()).containsOnlyKeys("A", "B");
    }

    @Test
    @DisplayName("匿名（operatorId=0）：E10002，先于查模板——模板不存在也报 E10002、不落一行")
    void rejectsAnonymousBeforeTemplateLookup() {
        // 不 seed 模板：若先查模板会得到 E30509，这里必须是 E10002（匿名者不该探到模板是否存在）
        assertThatThrownBy(() -> service.instantiate(KEY, "REL-ANON", "匿名建计划", "B0",
            TimeRange.of(T0, T1), 0L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10002);
        assertThat(planRepo.rows).isEmpty();
        assertThat(calendarRepo.rows).isEmpty();
    }

    @Test
    @DisplayName("骨架损坏：E30509 点名模板与版本并提示重新存为模板，且一行不落")
    void rejectsCorruptTemplateWithVersionAndHint() {
        templateRepo.seed(KEY, 3, structureWithChildren());
        codec.failure = new BusinessException(ErrorCode.E30509, "模板骨架不是合法 JSON");

        assertThatThrownBy(() -> service.instantiate(KEY, "REL-BAD", "坏模板", "B9",
            TimeRange.of(T0, T1), 12L))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage())
                .contains("app_release 第 3 版骨架损坏")
                .contains("模板骨架不是合法 JSON")
                .contains("该模板已损坏，请重新存为模板"))
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30509);
        assertThat(planRepo.rows).isEmpty();
        assertThat(calendarRepo.rows).isEmpty();
    }

    @Test
    @DisplayName("非正操作人（-1）：模板存在也拒 E10002 且零落库（控制器 parseUser 只退 0，不给负号留缝）")
    void rejectsNegativeOperatorWithTemplatePresent() {
        templateRepo.seed(KEY, 1, structureWithCalendar());

        assertThatThrownBy(() -> service.instantiate(KEY, "REL-NEG", "x", "B0",
            TimeRange.of(T0, T1), -1L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10002);
        assertThat(planRepo.rows).isEmpty();
        assertThat(calendarRepo.rows).isEmpty();
    }

    @Test
    @DisplayName("模板不存在或已删除：E30509，且一条行都不落（不留下空计划）")
    void rejectsMissingTemplateWithoutWritingAnything() {
        assertThatThrownBy(() -> service.instantiate(KEY, "REL-3", "x", "B3",
            TimeRange.of(T0, T1), 1L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30509);
        assertThat(planRepo.rows).isEmpty();
        assertThat(calendarRepo.rows).isEmpty();
    }

    @Test
    @DisplayName("新计划编号撞号：E20005 冒泡，不插日历（不留半成品日历）")
    void propagatesDuplicatePlanCode() {
        templateRepo.seed("app_release", 1, structureWithCalendar());
        planRepo.duplicateCode = true;

        assertThatThrownBy(() -> service.instantiate(KEY, "REL-DUP", "x", "B4",
            TimeRange.of(T0, T1), 1L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20005);
        assertThat(calendarRepo.rows).isEmpty();
    }

    @Test
    @DisplayName("回写 calendar_id 未命中（0 行）：立刻失败，不允许占位 0 被当成功")
    void failsWhenCalendarWriteBackMisses() {
        templateRepo.seed("app_release", 1, structureWithCalendar());
        planRepo.updateResult = 0;

        assertThatThrownBy(() -> service.instantiate(KEY, "REL-5", "x", "B5",
            TimeRange.of(T0, T1), 1L))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("回写计划默认日历未命中");
    }

    @Test
    @DisplayName("日历仓储漏回填主键：当场 IllegalStateException，不让 NPE 在推算深处炸")
    void failsWhenCalendarInsertDoesNotBackfillIdentity() {
        templateRepo.seed("app_release", 1, structureWithCalendar());
        calendarRepo.backfill = false;

        assertThatThrownBy(() -> service.instantiate(KEY, "REL-6", "x", "B6",
            TimeRange.of(T0, T1), 1L))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("未回填主键");
        assertThat(planRepo.updateCalls).isZero();
    }

    // ------------------------------------------------------------------ 夹具

    private static TemplateStructure structureWithCalendar() {
        TemplateStructure s = new TemplateStructure();
        s.schemaVersion = TemplateStructure.SCHEMA_VERSION;
        s.tasks = new ArrayList<>();
        s.tasks.add(task("A", 60));
        s.tasks.add(task("B", 30));
        s.dependencies = new ArrayList<>();
        TemplateStructure.TemplateDependency d = new TemplateStructure.TemplateDependency();
        d.fromRef = "A";
        d.toRef = "B";
        d.depType = "FS";
        d.lagMinutes = 30;
        s.dependencies.add(d);
        s.calendar = new TemplateStructure.TemplateCalendar();
        s.calendar.calName = "全天候";
        s.calendar.dayMinutes = 1440;
        s.calendar.workWeek = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7));
        s.calendar.periods = new ArrayList<>(List.of("00:00-23:59"));
        s.members = new ArrayList<>();
        s.fields = new ArrayList<>();
        s.validate();
        return s;
    }

    private static TemplateStructure.TemplateTask task(String ref, int minutes) {
        TemplateStructure.TemplateTask t = new TemplateStructure.TemplateTask();
        t.ref = ref;
        t.parentRef = null;
        t.name = "任务" + ref;
        t.durationMinutes = minutes;
        t.milestone = false;
        t.sortNo = 0;
        return t;
    }

    private final class FakeTemplateRepo implements PlanTemplateRepository {

        private final Map<String, PlanTemplate> latest = new LinkedHashMap<>();

        void seed(String key, int version, TemplateStructure structure) {
            codec.set(structure);
            latest.put(key, PlanTemplate.versioned(key, "模板-" + key, version,
                "{\"stub\":true}", null));
        }

        @Override
        public Optional<PlanTemplate> findById(long id) {
            return Optional.empty();
        }

        @Override
        public Optional<PlanTemplate> findByKeyAndVersion(String templateKey, int version) {
            return Optional.empty();
        }

        @Override
        public Optional<PlanTemplate> findLatest(String templateKey) {
            return Optional.ofNullable(latest.get(templateKey));
        }

        @Override
        public List<PlanTemplate> listLatest() {
            return List.copyOf(latest.values());
        }

        @Override
        public List<PlanTemplate> listByKey(String templateKey) {
            PlanTemplate t = latest.get(templateKey);
            return t == null ? List.of() : List.of(t);
        }

        @Override
        public int nextVersion(String templateKey) {
            return 2;
        }

        @Override
        public PlanTemplate insert(PlanTemplate template, long operatorId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int softDelete(long id, long operatorId) {
            return 0;
        }
    }

    private static final class FakeCodec implements TemplateStructureCodec {

        private TemplateStructure structure;
        private RuntimeException failure;

        void set(TemplateStructure structure) {
            this.structure = structure;
        }

        @Override
        public String write(TemplateStructure s) {
            throw new UnsupportedOperationException("本用例只走读取方向");
        }

        @Override
        public TemplateStructure read(String json) {
            if (failure != null) {
                throw failure;
            }
            return structure;
        }
    }

    private static final class FakePlanRepo implements PlanRepository {

        private final List<Plan> rows = new ArrayList<>();
        private long placeholderAtInsert = -1;
        private int updateCalls;
        private int updateResult = 1;
        private boolean duplicateCode;
        private long seq = 7000L;

        @Override
        public Optional<Plan> findById(Long planPk) {
            return rows.stream().filter(p -> p.id().equals(planPk)).findFirst();
        }

        @Override
        public long insert(Plan plan, long operatorId) {
            if (duplicateCode) {
                throw new BusinessException(ErrorCode.E20005, plan.planCode());
            }
            placeholderAtInsert = plan.calendarId() == null ? -1 : plan.calendarId();
            seq++;
            plan.restoreIdentity(seq, plan.status(), 0L);
            rows.add(plan);
            return seq;
        }

        @Override
        public int updateCalendarId(Long planPk, Long calendarId, long operatorId) {
            updateCalls++;
            if (updateResult == 1) {
                rows.get(0).changeCalendar(calendarId);
            }
            return updateResult;
        }

        @Override
        public int bumpVersion(Long planPk, long operatorId) {
            return 0;
        }
    }

    private static final class FakeCalendarRepo implements PlanCalendarRepository {

        private final List<PlanCalendar> rows = new ArrayList<>();
        private boolean backfill = true;
        private long seq = 8000L;

        @Override
        public Optional<PlanCalendar> findById(Long calendarId) {
            return rows.stream().filter(c -> c.id().equals(calendarId)).findFirst();
        }

        @Override
        public List<PlanCalendar> findByPlan(Long planId) {
            return rows.stream().filter(c -> c.planId().equals(planId)).toList();
        }

        @Override
        public long insert(PlanCalendar calendar, long operatorId) {
            seq++;
            if (backfill) {
                calendar.restoreIdentity(seq);
            }
            rows.add(calendar);
            return seq;
        }
    }

    /** 本类只测第一/二段，附属结构写端口给空实现（第三段见 PlanTemplateStructureMaterializeTest）。 */
    private static final class VoidMemberRepo implements PlanMemberRepository {
        @Override
        public Optional<PlanRole> findRole(long planId, long userId) {
            return Optional.empty();
        }

        @Override
        public List<PlanMember> listByPlan(long planId) {
            return List.of();
        }

        @Override
        public long insert(PlanMember member, long operatorId) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class VoidFieldRepo implements CustomFieldRepository {
        @Override
        public Optional<CustomField> findById(long id) {
            return Optional.empty();
        }

        @Override
        public Optional<CustomField> findByPlanAndKey(long planId, String fieldKey) {
            return Optional.empty();
        }

        @Override
        public List<CustomField> listByPlan(long planId) {
            return List.of();
        }

        @Override
        public CustomField insert(CustomField field, long operatorId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int softDelete(long id, long operatorId) {
            return 0;
        }
    }
}
