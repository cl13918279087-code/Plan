package com.bank.cutplan.application.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.model.CustomFieldType;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.PlanMember;
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.PlanTemplate;
import com.bank.cutplan.plan.domain.TemplateStructure;
import com.bank.cutplan.plan.domain.TemplateStructureCodec;
import com.bank.cutplan.plan.domain.WorkPeriod;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.plan.domain.repository.PlanTemplateRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryDependencyRepository;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

/**
 * 需求 V2.0 · 4.22：模板服务（导出骨架 + 保存新版本）。
 *
 * <p>最要命的静默错：导出时挑错日历（套用后工期整段偏移）、把已软删版本当「版本号已占到
 * max」而拒存下一版、并发撞唯一约束漏成 500。
 */
class PlanTemplateServiceTest {

    private static final long PLAN_ID = 8192L;
    private static final long CAL_ID = 77L;
    private static final Instant T0 = Instant.parse("2026-12-27T02:00:00Z");

    private InMemoryTaskRepository taskRepo;
    private InMemoryDependencyRepository depRepo;
    private FakeCalendarRepo calendarRepo;
    private FakeTemplateRepo templateRepo;
    private FakeMemberRepo memberRepo;
    private FakeFieldRepo fieldRepo;
    private RecordingCodec codec;
    private PlanTemplateService service;

    @BeforeEach
    void setUp() {
        taskRepo = new InMemoryTaskRepository();
        depRepo = new InMemoryDependencyRepository();
        calendarRepo = new FakeCalendarRepo();
        templateRepo = new FakeTemplateRepo();
        memberRepo = new FakeMemberRepo();
        fieldRepo = new FakeFieldRepo();
        codec = new RecordingCodec();
        PlanRepository planRepo = new FakePlanRepo(PLAN_ID, CAL_ID);
        TemplateSources sources = new TemplateSources(planRepo, taskRepo, depRepo, calendarRepo,
            memberRepo, fieldRepo);
        service = new PlanTemplateService(sources, templateRepo, codec);
    }

    // ------------------------------------------------------------------ 导出

    @Test
    @DisplayName("导出：任务树/里程碑/依赖/默认日历按计划现状拼出，引用改为模板占位 ref")
    void exportsSkeleton() {
        taskRepo.save(task(1L, "周三割接", null, 120));
        taskRepo.save(task(2L, "应用停机", 1L, 60));
        Task milestone = task(3L, "上线确认", 1L, 0);
        milestone.markMilestone(true);
        taskRepo.save(milestone);
        // S-111 起父→子孙依赖被 validate 拒（G-109-1），夹具改用兄弟（子→里程碑）验引用翻译
        depRepo.seed(1L, PLAN_ID, 2L, 3L, 30);
        calendarRepo.put(calendar(CAL_ID, "工作日历"));
        memberRepo.seed(PLAN_ID, 7L, PlanRole.OWNER, null);
        memberRepo.seed(PLAN_ID, 9L, PlanRole.VIEWER, "SYS-1");
        fieldRepo.seed(PLAN_ID, "cutover_team", 3);

        String json = service.exportStructure(PLAN_ID);

        assertThat(json).isEqualTo("{\"stub\":true}");
        TemplateStructure s = codec.written;
        assertThat(s.schemaVersion).isEqualTo(TemplateStructure.SCHEMA_VERSION);
        assertThat(s.tasks).hasSize(3);
        assertThat(s.tasks.get(0).ref).isEqualTo("T000001");
        assertThat(s.tasks.get(0).parentRef).isNull();
        assertThat(s.tasks.get(0).durationMinutes).isEqualTo(120);
        assertThat(s.tasks.get(1).parentRef).isEqualTo("T000001");
        assertThat(s.tasks.get(2).milestone).isTrue();
        assertThat(s.tasks.get(2).durationMinutes).isZero();
        assertThat(s.dependencies).hasSize(1);
        assertThat(s.dependencies.get(0).fromRef).isEqualTo("T000002");
        assertThat(s.dependencies.get(0).toRef).isEqualTo("T000003");
        assertThat(s.dependencies.get(0).lagMinutes).isEqualTo(30);
        assertThat(s.calendar.calName).isEqualTo("工作日历");
        assertThat(s.calendar.dayMinutes).isEqualTo(480);
        assertThat(s.calendar.periods).containsExactly("08:00-12:00");
        // 成员不入模板（G-83-1 / S-88）：夹具里种了 7/9 两名成员，骨架仍为空
        assertThat(s.members).isEmpty();
        assertThat(s.fields).hasSize(1);
        assertThat(s.fields.get(0).fieldKey).isEqualTo("cutover_team");
        assertThat(s.fields.get(0).fieldType).isEqualTo("NUMBER");
    }

    @Test
    @DisplayName("导出：成员与自定义字段按计划取，不串到别的计划（串计划等于把别人的可见范围带过去）")
    void exportScopesMembersAndFieldsToPlan() {
        taskRepo.save(task(1L, "割接", null, 60));
        memberRepo.seed(PLAN_ID + 1, 31L, PlanRole.OWNER, null);
        fieldRepo.seed(PLAN_ID + 1, "other_plan_field", 0);

        service.exportStructure(PLAN_ID);

        TemplateStructure s = codec.written;
        assertThat(s.members).isEmpty();
        assertThat(s.fields).isEmpty();
    }

    @Test
    @DisplayName("导出：计划不存在 → E20002，不去查任务也不写骨架")
    void exportUnknownPlan() {
        assertThatThrownBy(() -> service.exportStructure(PLAN_ID - 1))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E20002);
        assertThat(codec.written).isNull();
    }

    @Test
    @DisplayName("导出：计划挂的日历已被删 → 骨架不带日历（不回落去找同计划其它日历）")
    void exportWithDanglingCalendar() {
        taskRepo.save(task(1L, "割接", null, 60));

        service.exportStructure(PLAN_ID);

        assertThat(codec.written.calendar).isNull();
    }

    // ------------------------------------------------------------------ 保存版本

    @Test
    @DisplayName("保存：模板尚无任何版本 → 第 1 版，名称与结构去空白，返回带主键的实例")
    void savesFirstVersion() {
        templateRepo.maxVersion = 0;
        PlanTemplate saved = service.saveVersion("cutover", "  割接模板  ", " {\"a\":1} ",
            "备注", 9L);

        assertThat(saved.id()).isEqualTo(500L);
        assertThat(saved.version()).isEqualTo(1);
        assertThat(saved.templateName()).isEqualTo("割接模板");
        assertThat(saved.structure()).isEqualTo("{\"a\":1}");
        assertThat(templateRepo.inserted.structure()).isEqualTo("{\"a\":1}");
    }

    @Test
    @DisplayName("保存：上一版已被软删（库内 max=2 全是删过的）→ 仍能存第 3 版，不因找不到上一版而拒存")
    void savesNextVersionWhenPreviousSoftDeleted() {
        templateRepo.maxVersion = 2;

        PlanTemplate saved = service.saveVersion("cutover", "割接模板", "{\"a\":2}", null, 9L);

        assertThat(saved.version()).isEqualTo(3);
        assertThat(saved.id()).isEqualTo(500L);
    }

    @Test
    @DisplayName("保存：并发撞唯一约束 → E30509（不是 500），消息点名模板与版本号")
    void translatesDuplicateKey() {
        templateRepo.maxVersion = 4;
        templateRepo.duplicate = true;

        BusinessException ex = catchThrowableOfType(
            () -> service.saveVersion("cutover", "割接模板", "{\"a\":1}", null, 9L),
            BusinessException.class);

        assertThat(ex.code()).isEqualTo(ErrorCode.E30509);
        assertThat(ex.renderMessage()).contains("cutover").contains("第 5 版");
        assertThat(templateRepo.inserted).isNull();
    }

    @Test
    @DisplayName("保存：骨架不是 JSON 对象 → E30509，不落库（不让数组快照进 jsonb）")
    void rejectsNonObjectStructure() {
        assertThatThrownBy(() -> service.saveVersion("cutover", "割接模板", "[1,2]", null, 9L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30509);
        assertThat(templateRepo.inserted).isNull();
    }

    // ------------------------------------------------------------------ 测试替身

    private static Task task(long pk, String name, Long parentId, int minutes) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence((int) pk), name, parentId,
            WbsCode.root((int) pk), (int) pk);
        t.changeDuration(Duration.ofMinutes(minutes), DurationUnit.MINUTE);
        t.restoreIdentity(pk, 0);
        return t;
    }

    private static PlanCalendar calendar(long id, String name) {
        PlanCalendar c = PlanCalendar.create(PLAN_ID, name, 480, List.of(1, 2, 3, 4, 5),
            List.of(WorkPeriod.of("08:00", "12:00")), List.of());
        c.restoreIdentity(id);
        return c;
    }

    private static CustomField field(long planId, String key, int sortNo) {
        return new CustomField(null, planId, key, "字段-" + key, CustomFieldType.NUMBER,
            CustomFieldValidation.NONE, sortNo);
    }

    private static final class FakePlanRepo implements PlanRepository {

        private final long planId;
        private final Plan plan;

        FakePlanRepo(long planId, Long calendarId) {
            this.planId = planId;
            this.plan = Plan.create("P-T", "模板导出计划", "B-1",
                TimeRange.of(T0, T0.plusSeconds(86400)), calendarId);
            this.plan.restoreIdentity(planId, com.bank.cutplan.plan.domain.PlanStatus.DRAFT, 1L);
        }

        @Override
        public Optional<Plan> findById(Long id) {
            return id != null && id == planId ? Optional.of(plan) : Optional.empty();
        }
    }

    private static final class FakeCalendarRepo implements PlanCalendarRepository {

        private final java.util.Map<Long, PlanCalendar> byId = new java.util.HashMap<>();

        void put(PlanCalendar c) {
            byId.put(c.id(), c);
        }

        @Override
        public Optional<PlanCalendar> findById(Long calendarId) {
            return Optional.ofNullable(byId.get(calendarId));
        }

        @Override
        public List<PlanCalendar> findByPlan(Long planId) {
            return new ArrayList<>(byId.values());
        }
    }

    private static final class FakeTemplateRepo implements PlanTemplateRepository {

        private int maxVersion;
        private boolean duplicate;
        private PlanTemplate inserted;
        private final List<PlanTemplate> latest = new ArrayList<>();
        private final List<PlanTemplate> byKey = new ArrayList<>();
        private final java.util.Set<Long> softDeleted = new java.util.HashSet<>();

        void seedVersion(PlanTemplate template) {
            byKey.add(template);
        }

        @Override
        public List<PlanTemplate> listByKey(String templateKey) {
            return byKey.stream().filter(t -> t.templateKey().equals(templateKey)).toList();
        }

        void seedLatest(PlanTemplate template) {
            latest.add(template);
        }

        @Override
        public Optional<PlanTemplate> findById(long id) {
            return Optional.empty();
        }

        @Override
        public Optional<PlanTemplate> findByKeyAndVersion(String templateKey, int version) {
            return byKey.stream()
                .filter(t -> t.templateKey().equals(templateKey) && t.version() == version
                    && !softDeleted.contains(t.id()))
                .findFirst();
        }

        @Override
        public Optional<PlanTemplate> findLatest(String templateKey) {
            return Optional.empty();
        }

        @Override
        public List<PlanTemplate> listLatest() {
            return latest;
        }

        @Override
        public int nextVersion(String templateKey) {
            return maxVersion + 1;
        }

        @Override
        public PlanTemplate insert(PlanTemplate template, long operatorId) {
            if (duplicate) {
                throw new DuplicateKeyException("uk_plan_template_key_version");
            }
            inserted = template;
            return template.withId(500L);
        }

        /** 真库口径：UPDATE ... WHERE deleted_at IS NULL，重复软删影响行数为 0。 */
        @Override
        public int softDelete(long id, long operatorId) {
            return softDeleted.add(id) ? 1 : 0;
        }
    }

    private static final class FakeMemberRepo implements PlanMemberRepository {

        private final List<PlanMember> all = new ArrayList<>();

        void seed(Long planId, Long userId, PlanRole role, String dataScope) {
            all.add(PlanMember.add(planId, userId, role, dataScope));
        }

        @Override
        public Optional<PlanRole> findRole(long planId, long userId) {
            return all.stream()
                .filter(m -> m.userId() == userId)
                .map(PlanMember::role)
                .findFirst();
        }

        @Override
        public List<PlanMember> listByPlan(long planId) {
            return all.stream().filter(m -> m.planId() == planId).toList();
        }

        @Override
        public long insert(PlanMember member, long operatorId) {
            throw new UnsupportedOperationException("计划模板服务不写成员");
        }
    }

    private static final class FakeFieldRepo implements CustomFieldRepository {

        private final List<CustomField> all = new ArrayList<>();

        void seed(Long planId, String key, int sortNo) {
            all.add(field(planId, key, sortNo));
        }

        @Override
        public Optional<CustomField> findById(long id) {
            return Optional.empty();
        }

        @Override
        public Optional<CustomField> findByPlanAndKey(long planId, String fieldKey) {
            return all.stream()
                .filter(f -> f.planId() == planId && f.fieldKey().equals(fieldKey))
                .findFirst();
        }

        @Override
        public List<CustomField> listByPlan(long planId) {
            return all.stream().filter(f -> f.planId() == planId).toList();
        }

        @Override
        public CustomField insert(CustomField field, long operatorId) {
            return field;
        }

        @Override
        public int softDelete(long id, long operatorId) {
            return 0;
        }
    }

    private static final class RecordingCodec implements TemplateStructureCodec {

        private TemplateStructure written;
        private TemplateStructure readResult;
        private RuntimeException readFailure;
        /** 含该标记的骨架文本读失败（模拟单行存量腐坏，其余行正常）。 */
        private String corruptMarker;

        @Override
        public String write(TemplateStructure structure) {
            structure.validate();
            written = structure;
            return "{\"stub\":true}";
        }

        @Override
        public TemplateStructure read(String json) {
            if (readFailure != null) {
                throw readFailure;
            }
            if (corruptMarker != null && json != null && json.contains(corruptMarker)) {
                throw new BusinessException(ErrorCode.E30509, "模板骨架不是合法 JSON");
            }
            if (readResult == null) {
                throw new UnsupportedOperationException("本用例只走写出方向");
            }
            return readResult;
        }
    }

    private static TemplateStructure structureOf(int taskCount, int dependencyCount) {
        TemplateStructure s = new TemplateStructure();
        s.schemaVersion = TemplateStructure.SCHEMA_VERSION;
        s.tasks = new ArrayList<>();
        for (int i = 0; i < taskCount; i++) {
            TemplateStructure.TemplateTask t = new TemplateStructure.TemplateTask();
            t.ref = "T" + i;
            t.name = "任务" + i;
            t.durationMinutes = 30;
            s.tasks.add(t);
        }
        s.dependencies = new ArrayList<>();
        for (int i = 0; i < dependencyCount; i++) {
            TemplateStructure.TemplateDependency d = new TemplateStructure.TemplateDependency();
            d.fromRef = "T0";
            d.toRef = "T1";
            d.depType = "FS";
            s.dependencies.add(d);
        }
        return s;
    }

    // ------------------------------------------------------------------ 列表（S-20c1）

    @Test
    @DisplayName("列表：每 key 最新版的标识/名称/版本/备注透出，任务数与依赖数由骨架解析现算")
    void listLatestSummarizesStructure() {
        templateRepo.seedLatest(PlanTemplate.versioned("TPL-A", "割接模板", 2,
            "{\"stub\":true}", "双十一演练").withId(11L));
        templateRepo.seedLatest(PlanTemplate.versioned("TPL-B", "回退模板", 1,
            "{\"stub\":true}", null).withId(12L));
        codec.readResult = structureOf(3, 1);

        List<PlanTemplateService.TemplateSummary> rows = service.listLatest();

        assertThat(rows).containsExactly(
            new PlanTemplateService.TemplateSummary("TPL-A", "割接模板", 2, "双十一演练", 3, 1),
            new PlanTemplateService.TemplateSummary("TPL-B", "回退模板", 1, null, 3, 1));
    }

    @Test
    @DisplayName("列表：单行骨架损坏只降级该行（readable=false+点名版本+原因），其余模板照常列出")
    void listLatestNamesCorruptSnapshot() {
        templateRepo.seedLatest(PlanTemplate.versioned("TPL-A", "割接模板", 2,
            "{\"stub\":true}", "双十一演练").withId(11L));
        templateRepo.seedLatest(PlanTemplate.versioned("TPL-B", "回退模板", 4,
            "{\"corrupt\":true}", null).withId(12L));
        codec.readResult = structureOf(3, 1);
        codec.corruptMarker = "corrupt";

        List<PlanTemplateService.TemplateSummary> rows = service.listLatest();

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).readable()).isTrue();
        assertThat(rows.get(0).taskCount()).isEqualTo(3);
        assertThat(rows.get(0).corruptReason()).isNull();
        PlanTemplateService.TemplateSummary bad = rows.get(1);
        assertThat(bad.templateKey()).isEqualTo("TPL-B");
        assertThat(bad.version()).isEqualTo(4);
        assertThat(bad.readable()).isFalse();
        assertThat(bad.taskCount()).isZero();
        assertThat(bad.dependencyCount()).isZero();
        assertThat(bad.corruptReason())
            .contains("TPL-B 第 4 版骨架损坏")
            .contains("模板骨架不是合法 JSON")
            .contains("该模板已损坏，请重新存为模板");
    }

    @Test
    @DisplayName("版本列表：坏版本只标坏该行，同 key 其余版本仍列出（不用改库才能打开版本列表）")
    void listVersionsMarksCorruptVersion() {
        templateRepo.seedVersion(PlanTemplate.versioned("TPL-A", "割接模板", 2,
            "{\"stub\":true}", null).withId(11L));
        templateRepo.seedVersion(PlanTemplate.versioned("TPL-A", "割接模板", 1,
            "{\"corrupt\":true}", null).withId(10L));
        codec.readResult = structureOf(4, 2);
        codec.corruptMarker = "corrupt";

        List<PlanTemplateService.TemplateSummary> rows = service.listVersions("TPL-A");

        assertThat(rows).extracting(PlanTemplateService.TemplateSummary::version)
            .containsExactly(2, 1);
        assertThat(rows.get(0).readable()).isTrue();
        assertThat(rows.get(1).readable()).isFalse();
        assertThat(rows.get(1).corruptReason()).contains("TPL-A 第 1 版骨架损坏");
    }

    @Test
    @DisplayName("软删版本：已认证可删，返回 1 行且该版本此后查不到（只置删标记，不动物理行）")
    void deleteVersionSoftDeletes() {
        templateRepo.seedVersion(PlanTemplate.versioned("TPL-A", "割接模板", 2,
            "{\"stub\":true}", null).withId(11L));

        assertThat(service.deleteVersion("TPL-A", 2, 1001L)).isEqualTo(1);
        assertThat(templateRepo.findByKeyAndVersion("TPL-A", 2)).isEmpty();
        assertThatThrownBy(() -> service.deleteVersion("TPL-A", 2, 1001L))
            .as("重复删同版报 E30509，不静默成功")
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30509);
    }

    @Test
    @DisplayName("软删版本：未认证（operatorId≤0）→ E10002，且一行不删（先抛再查）")
    void deleteVersionRequiresIdentity() {
        templateRepo.seedVersion(PlanTemplate.versioned("TPL-A", "割接模板", 2,
            "{\"stub\":true}", null).withId(11L));

        assertThatThrownBy(() -> service.deleteVersion("TPL-A", 2, 0L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10002);
        assertThat(templateRepo.findByKeyAndVersion("TPL-A", 2)).isPresent();
    }

    @Test
    @DisplayName("软删版本：版本号写错 → E30509 点名 key 与版本")
    void deleteVersionUnknownVersion() {
        assertThatThrownBy(() -> service.deleteVersion("TPL-A", 9, 1001L))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage())
                .contains("TPL-A 第 9 版"))
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30509);
    }

    @Test
    @DisplayName("列表：无模板时返回空列表不报错（新环境首次打开向导）")
    void listLatestEmptyWhenNoTemplate() {
        assertThat(service.listLatest()).isEmpty();
    }

    @Test
    @DisplayName("存为模板：导出的骨架就是落库那一版，版本取库内 max+1，返回主键与版本号")
    void saveFromPlanStoresExportedSkeleton() {
        taskRepo.save(task(1L, "周三割接", null, 120));
        memberRepo.seed(PLAN_ID, 1001L, PlanRole.EDITOR, null);
        templateRepo.maxVersion = 2;

        PlanTemplateService.SavedVersion saved = service.saveFromPlan(
            PLAN_ID, "TPL-CUTOVER", " 割接模板 ", "演练", 1001L);

        assertThat(saved).isEqualTo(
            new PlanTemplateService.SavedVersion(500L, "TPL-CUTOVER", "割接模板", 3));
        // 落库的必须是本次导出的骨架，不能是空壳/占位（写错列会存成空模板）
        assertThat(templateRepo.inserted.structure()).isEqualTo("{\"stub\":true}");
        assertThat(templateRepo.inserted.remark()).isEqualTo("演练");
        assertThat(codec.written.tasks).hasSize(1);
        // 落库骨架不带成员（G-83-1 / S-88）：源计划持有人 1001 是成员，但模板里不得出现
        assertThat(codec.written.members).isEmpty();
    }

    @Test
    @DisplayName("存为模板：计划不存在 → E20002，不落任何版本")
    void saveFromPlanUnknownPlan() {
        assertThatThrownBy(() -> service.saveFromPlan(
                PLAN_ID - 1, "TPL-CUTOVER", "割接模板", null, 1001L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E20002);
        assertThat(templateRepo.inserted).isNull();
    }

    @Test
    @DisplayName("存为模板：未认证（操作人缺失/退 0）→ E10002，不导出不落库")
    void saveFromPlanAnonymous() {
        taskRepo.save(task(1L, "周三割接", null, 120));
        assertThatThrownBy(() -> service.saveFromPlan(
                PLAN_ID, "TPL-CUTOVER", "割接模板", null, 0L))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E10002);
        assertThat(templateRepo.inserted).isNull();
        assertThat(codec.written).isNull();
    }

    @Test
    @DisplayName("存为模板：本人非成员或只读角色（VIEWER/AUDITOR）→ E10003 点名编辑，不导出不落库")
    void saveFromPlanNonEditor() {
        taskRepo.save(task(1L, "周三割接", null, 120));
        memberRepo.seed(PLAN_ID, 2001L, PlanRole.VIEWER, null);
        memberRepo.seed(PLAN_ID, 2002L, PlanRole.AUDITOR, null);
        for (long uid : new long[] {2001L, 2002L, 2003L}) {
            assertThatThrownBy(() -> service.saveFromPlan(
                    PLAN_ID, "TPL-CUTOVER", "割接模板", null, uid))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    BusinessException be = (BusinessException) e;
                    assertThat(be.code()).isEqualTo(ErrorCode.E10003);
                    assertThat(be.args()).containsExactly("编辑");
                });
        }
        assertThat(templateRepo.inserted).isNull();
        assertThat(codec.written).isNull();
    }

    @Test
    @DisplayName("存为模板：OWNER 与 EDITOR 均可写入同一模板的下一版")
    void saveFromPlanOwnerAndEditorAllowed() {
        taskRepo.save(task(1L, "周三割接", null, 120));
        memberRepo.seed(PLAN_ID, 3001L, PlanRole.OWNER, null);
        memberRepo.seed(PLAN_ID, 3002L, PlanRole.EDITOR, null);
        templateRepo.maxVersion = 1;
        assertThat(service.saveFromPlan(PLAN_ID, "TPL-A", "割接模板", null, 3001L).version())
            .isEqualTo(2);
        assertThat(service.saveFromPlan(PLAN_ID, "TPL-A", "割接模板", null, 3002L).version())
            .isEqualTo(2);
    }

    @Test
    @DisplayName("版本列表：同 key 多版全部列出且不自作排序/不混入别的 key")
    void listVersionsFiltersByKey() {
        templateRepo.seedVersion(PlanTemplate.versioned("TPL-A", "割接模板", 2,
            "{\"stub\":true}", null).withId(11L));
        templateRepo.seedVersion(PlanTemplate.versioned("TPL-A", "割接模板", 1,
            "{\"stub\":true}", null).withId(10L));
        templateRepo.seedVersion(PlanTemplate.versioned("TPL-B", "回退模板", 1,
            "{\"stub\":true}", null).withId(12L));
        codec.readResult = structureOf(4, 2);

        List<PlanTemplateService.TemplateSummary> rows = service.listVersions("TPL-A");

        assertThat(rows).containsExactly(
            new PlanTemplateService.TemplateSummary("TPL-A", "割接模板", 2, null, 4, 2),
            new PlanTemplateService.TemplateSummary("TPL-A", "割接模板", 1, null, 4, 2));
    }

    @Test
    @DisplayName("版本列表：key 写错或全部软删 → E30509 点名 key，不回空列表")
    void listVersionsUnknownKey() {
        assertThatThrownBy(() -> service.listVersions("TPL-X"))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30509);
    }
}
