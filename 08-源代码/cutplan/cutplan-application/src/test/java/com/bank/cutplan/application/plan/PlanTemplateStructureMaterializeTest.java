package com.bank.cutplan.application.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.model.CustomFieldType;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.plan.domain.PlanMember;
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.plan.domain.TemplateStructure;
import com.bank.cutplan.plan.domain.TemplateStructureCodec;
import com.bank.cutplan.plan.domain.repository.PlanCalendarRepository;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.plan.domain.repository.PlanTemplateRepository;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.repository.InMemoryDependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import com.bank.cutplan.task.domain.repository.TaskIdVoidRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.service.TaskIdGenerator;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 需求 V2.0 · 4.22：实例化第三段（依赖边 / 成员 / 自定义字段定义落库，S-20b3b2b3b）。
 *
 * <p>最要命的静默错：依赖两端拿模板 ref（原主键）当新主键写进库里——边还在，
 * 但指向的是**来源计划**的任务，新计划的任务一条边都没有；成员/字段挂到别的计划下。
 */
class PlanTemplateStructureMaterializeTest {

    private static final long PLAN_PK = 7001L;
    private static final long OPERATOR = 11L;

    private InMemoryDependencyRepository deps;
    private RecordingMemberRepo members;
    private RecordingFieldRepo fields;
    private PlanTemplateInstantiationService service;

    @BeforeEach
    void setUp() {
        deps = new InMemoryDependencyRepository();
        members = new RecordingMemberRepo();
        fields = new RecordingFieldRepo();
        // 本片只测第三段：其余端口在 materializeStructure 中不会被调用，给「一调用就炸」的桩，
        // 这样误调会当场暴露而不是静默返回 null。
        TaskIdGenerator generator = new TaskIdGenerator(stub(TaskIdSequenceRepository.class),
            stub(TaskIdVoidRepository.class), stub(TaskRepository.class));
        service = new PlanTemplateInstantiationService(stub(PlanTemplateRepository.class),
            stub(TemplateStructureCodec.class), stub(PlanRepository.class),
            stub(PlanCalendarRepository.class), stub(TaskRepository.class), generator,
            new InstantiationPorts(deps, members, fields));
    }

    private static <T> T stub(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
            (proxy, method, args) -> {
                throw new UnsupportedOperationException(method.getName());
            }));
    }

    @Test
    @DisplayName("依赖边：两端 ref 译成新主键、挂新计划、保留 FS 与 lag（不写模板 ref）")
    void writesDependenciesTranslatedToNewPks() {
        TemplateStructure s = structureWithAll();
        service.materializeStructure(created(s), Map.of("T1", 9001L, "T2", 9002L), OPERATOR);

        List<Dependency> rows = deps.findByPlan(PLAN_PK);
        assertThat(rows).hasSize(1);
        Dependency d = rows.get(0);
        assertThat(d.predecessorId()).isEqualTo(9001L);
        assertThat(d.successorId()).isEqualTo(9002L);
        assertThat(d.depType()).isEqualTo("FS");
        assertThat(d.lagMinutes()).isEqualTo(30);
    }

    @Test
    @DisplayName("成员：调用者强制 OWNER、模板成员角色转枚举、dataScope 原样、planId 为新计划")
    void writesMembersUnderNewPlan() {
        service.materializeStructure(created(structureWithAll()),
            Map.of("T1", 9001L, "T2", 9002L), OPERATOR);

        // G-84-2：调用者无条件入列为 OWNER（模板原本只有 501 EDITOR）
        assertThat(members.rows).hasSize(2);
        Rec<PlanMember> caller = members.rows.get(0);
        assertThat(caller.value.planId()).isEqualTo(PLAN_PK);
        assertThat(caller.value.userId()).isEqualTo(OPERATOR);
        assertThat(caller.value.role()).isEqualTo(PlanRole.OWNER);
        assertThat(caller.value.dataScope()).isNull();
        assertThat(caller.operatorId).isEqualTo(OPERATOR);
        Rec<PlanMember> row = members.rows.get(1);
        assertThat(row.value.planId()).isEqualTo(PLAN_PK);
        assertThat(row.value.userId()).isEqualTo(501L);
        assertThat(row.value.role()).isEqualTo(PlanRole.EDITOR);
        assertThat(row.value.dataScope()).isEqualTo("sys-a,sys-b");
        assertThat(row.operatorId).isEqualTo(OPERATOR);
    }

    @Test
    @DisplayName("G-84-2：模板原 OWNER 降为 EDITOR，其余角色原样，调用者本人已在模板也不重复落行")
    void demotesTemplateOwnerAndDoesNotDuplicateCaller() {
        TemplateStructure s = bareStructure();
        s.members.add(member(501L, "OWNER", "scope-o"));
        s.members.add(member(502L, "VIEWER", null));
        s.members.add(member(OPERATOR, "EDITOR", "scope-c"));

        service.materializeStructure(created(s), Map.of("T1", 9001L), OPERATOR);

        assertThat(members.rows).hasSize(3);
        Rec<PlanMember> caller = members.rows.get(0);
        assertThat(caller.value.userId()).isEqualTo(OPERATOR);
        assertThat(caller.value.role()).isEqualTo(PlanRole.OWNER);
        assertThat(caller.value.dataScope()).isEqualTo("scope-c");
        assertThat(members.rows.stream().filter(r -> r.value.userId() == OPERATOR)).hasSize(1);
        Rec<PlanMember> oldOwner = members.rows.get(1);
        assertThat(oldOwner.value.userId()).isEqualTo(501L);
        assertThat(oldOwner.value.role()).isEqualTo(PlanRole.EDITOR);
        assertThat(oldOwner.value.dataScope()).isEqualTo("scope-o");
        Rec<PlanMember> viewer = members.rows.get(2);
        assertThat(viewer.value.userId()).isEqualTo(502L);
        assertThat(viewer.value.role()).isEqualTo(PlanRole.VIEWER);
    }

    @Test
    @DisplayName("G-84-2：模板无成员时新计划仍有调用者一名 OWNER（不再出现零成员计划）")
    void emptyTemplateMembersStillGivesCallerOwnership() {
        service.materializeStructure(created(bareStructure()), Map.of("T1", 9001L), OPERATOR);

        assertThat(members.rows).hasSize(1);
        Rec<PlanMember> caller = members.rows.get(0);
        assertThat(caller.value.planId()).isEqualTo(PLAN_PK);
        assertThat(caller.value.userId()).isEqualTo(OPERATOR);
        assertThat(caller.value.role()).isEqualTo(PlanRole.OWNER);
    }

    @Test
    @DisplayName("字段定义：类型转枚举、validation/sortNo 保留、挂新计划且主键留空待回填")
    void writesFieldDefinitionsUnderNewPlan() {
        service.materializeStructure(created(structureWithAll()),
            Map.of("T1", 9001L, "T2", 9002L), OPERATOR);

        assertThat(fields.rows).hasSize(1);
        Rec<CustomField> row = fields.rows.get(0);
        assertThat(row.value.id()).isNull();
        assertThat(row.value.planId()).isEqualTo(PLAN_PK);
        assertThat(row.value.fieldKey()).isEqualTo("sys_name");
        assertThat(row.value.fieldType()).isEqualTo(CustomFieldType.TEXT);
        assertThat(row.value.validation().maxLength()).isEqualTo(20);
        assertThat(row.value.sortNo()).isEqualTo(2);
        assertThat(row.operatorId).isEqualTo(OPERATOR);
    }

    @Test
    @DisplayName("骨架无依赖/成员/字段：一条不写也不报错（老骨架 members/fields 归一为空表）")
    void writesNothingForBareStructure() {
        TemplateStructure s = bareStructure();
        service.materializeStructure(created(s), Map.of("T1", 9001L), OPERATOR);

        assertThat(deps.findByPlan(PLAN_PK)).isEmpty();
        // 依赖之后才落成员：唯一会写的是调用者的 OWNER 行（G-84-2），模板无其他成员
        assertThat(members.rows).hasSize(1);
        assertThat(members.rows.get(0).value.userId()).isEqualTo(OPERATOR);
        assertThat(fields.rows).isEmpty();
    }

    @Test
    @DisplayName("依赖端点未落库：当场 IllegalStateException，绝不把错边静默写进库里")
    void failsWhenDependencyEndpointNotMaterialized() {
        TemplateStructure s = structureWithAll();

        assertThatThrownBy(() -> service.materializeStructure(created(s),
            Map.of("T1", 9001L), OPERATOR))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("依赖端点尚未落库");
        assertThat(deps.findByPlan(PLAN_PK)).isEmpty();
        assertThat(members.rows).isEmpty();
        assertThat(fields.rows).isEmpty();
    }

    // ------------------------------------------------------------------ 夹具

    private static InstantiatedPlan created(TemplateStructure s) {
        return new InstantiatedPlan(PLAN_PK, 8001L, "app_release", 1, Map.of(), s);
    }

    private static TemplateStructure structureWithAll() {
        TemplateStructure s = bareStructure();
        TemplateStructure.TemplateDependency d = new TemplateStructure.TemplateDependency();
        d.fromRef = "T1";
        d.toRef = "T2";
        d.depType = "FS";
        d.lagMinutes = 30;
        s.dependencies.add(d);
        TemplateStructure.TemplateMember m = new TemplateStructure.TemplateMember();
        m.userId = 501L;
        m.role = "EDITOR";
        m.dataScope = "sys-a,sys-b";
        s.members.add(m);
        TemplateStructure.TemplateField f = new TemplateStructure.TemplateField();
        f.fieldKey = "sys_name";
        f.fieldName = "系统名称";
        f.fieldType = "TEXT";
        f.validation = new CustomFieldValidation(false, null, 20, null, null, null, null);
        f.sortNo = 2;
        s.fields.add(f);
        s.validate();
        return s;
    }

    private static TemplateStructure.TemplateMember member(long userId, String role,
                                                          String dataScope) {
        TemplateStructure.TemplateMember m = new TemplateStructure.TemplateMember();
        m.userId = userId;
        m.role = role;
        m.dataScope = dataScope;
        return m;
    }

    private static TemplateStructure bareStructure() {
        TemplateStructure s = new TemplateStructure();
        s.schemaVersion = TemplateStructure.SCHEMA_VERSION;
        s.tasks = new ArrayList<>();
        s.tasks.add(task("T1", 60));
        s.tasks.add(task("T2", 30));
        s.dependencies = new ArrayList<>();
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

    private record Rec<T>(T value, long operatorId) {
    }

    private static final class RecordingMemberRepo implements PlanMemberRepository {

        private final List<Rec<PlanMember>> rows = new ArrayList<>();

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
            rows.add(new Rec<>(member, operatorId));
            return rows.size();
        }
    }

    private static final class RecordingFieldRepo implements CustomFieldRepository {

        private final List<Rec<CustomField>> rows = new ArrayList<>();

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
            rows.add(new Rec<>(field, operatorId));
            return new CustomField(rows.size() * 1L, field.planId(), field.fieldKey(),
                field.fieldName(), field.fieldType(), field.validation(), field.sortNo());
        }

        @Override
        public int softDelete(long id, long operatorId) {
            return 0;
        }
    }
}
