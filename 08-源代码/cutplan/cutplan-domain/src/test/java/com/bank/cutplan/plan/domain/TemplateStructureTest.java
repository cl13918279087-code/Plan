package com.bank.cutplan.plan.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.model.CustomFieldType;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** S-20b：模板骨架模型（从计划导出 / 结构不变式）。编解码见基础设施层。 */
class TemplateStructureTest {

    private static ErrorCode codeOf(Runnable r) {
        try {
            r.run();
            return null;
        } catch (BusinessException e) {
            return e.code();
        }
    }

    private static Task task(long pk, String id, String name, Long parentPk, int sortNo) {
        Task t = Task.create(1L, TaskId.of(id), name, parentPk, WbsCode.of("1"), sortNo);
        t.restoreIdentity(pk, 0);
        return t;
    }

    private static TemplateStructure.TemplateTask node(String ref, String name) {
        TemplateStructure.TemplateTask t = new TemplateStructure.TemplateTask();
        t.ref = ref;
        t.name = name;
        return t;
    }

    private static TemplateStructure single(TemplateStructure.TemplateTask... tasks) {
        TemplateStructure s = new TemplateStructure();
        s.schemaVersion = TemplateStructure.SCHEMA_VERSION;
        s.tasks = new ArrayList<>(List.of(tasks));
        s.dependencies = new ArrayList<>();
        return s;
    }

    @Nested
    @DisplayName("从计划导出骨架")
    class Export {

        @Test
        void 任务树与依赖按taskId生成引用() {
            Task parent = task(10L, "000001", "割接", null, 1);
            Task child = task(11L, "000002", "切换", 10L, 1);
            child.changeDuration(Duration.ofMinutes(120), DurationUnit.MINUTE);
            Task ms = task(12L, "000003", "里程碑", 10L, 2);
            ms.markMilestone(true);
            // S-111 起父→子孙依赖在 validate 即被拦（G-109-1），本处改用兄弟间依赖验引用翻译
            Dependency dep = Dependency.create(1L, 11L, 12L, DepType.FS, -30);
            PlanCalendar cal = PlanCalendar.create(1L, "夜间窗口", 1440,
                List.of(1, 2, 3, 4, 5), List.of(WorkPeriod.of("20:00", "23:59")), List.of());

            TemplateStructure s = TemplateStructure.of(
                List.of(parent, child, ms), List.of(dep), cal);

            assertThat(s.tasks).hasSize(3);
            assertThat(s.tasks.get(1).ref).isEqualTo("T000002");
            assertThat(s.tasks.get(1).parentRef).isEqualTo("T000001");
            assertThat(s.tasks.get(1).durationMinutes).isEqualTo(120);
            assertThat(s.tasks.get(2).milestone).isTrue();
            assertThat(s.tasks.get(2).durationMinutes).isZero();
            assertThat(s.dependencies).singleElement().satisfies(d -> {
                assertThat(d.fromRef).isEqualTo("T000002");
                assertThat(d.toRef).isEqualTo("T000003");
                assertThat(d.lagMinutes).isEqualTo(-30);
                assertThat(d.depType).isEqualTo("FS");
            });
            assertThat(s.calendar.calName).isEqualTo("夜间窗口");
            assertThat(s.calendar.workWeek).containsExactly(1, 2, 3, 4, 5);
            assertThat(s.calendar.periods).containsExactly("20:00-23:59");
        }

        @Test
        void 无日历时不产出日历块() {
            TemplateStructure s = TemplateStructure.of(
                List.of(task(1L, "000001", "A", null, 1)), List.of(), null);
            assertThat(s.calendar).isNull();
        }

        @Test
        void 端点不在任务列表内的依赖被丢弃() {
            Dependency dangling = Dependency.create(1L, 1L, 999L, DepType.FS, 0);
            TemplateStructure s = TemplateStructure.of(
                List.of(task(1L, "000001", "A", null, 1)), List.of(dangling), null);
            assertThat(s.dependencies).isEmpty();
        }
    }

    @Nested
    @DisplayName("结构不变式")
    class Validation {

        @Test
        void 版本与任务集合() {
            TemplateStructure s = single(node("T1", "A"));
            s.schemaVersion = 2;
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            // 缺键反序列化成 0 → 按 v1 解释并回写（G-94-1 / S-106）：旧骨架不该被整批拒掉
            s.schemaVersion = 0;
            s.validate();
            assertThat(s.schemaVersion).isEqualTo(TemplateStructure.SCHEMA_VERSION);
            s.schemaVersion = TemplateStructure.SCHEMA_VERSION;
            s.tasks.clear();
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.tasks = null;
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
        }

        @Test
        void 空任务项与重复引用() {
            TemplateStructure s = single(node("T1", "A"));
            s.tasks.add(null);
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.tasks.remove(null);
            s.tasks.add(node("T1", "B"));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
        }

        @Test
        void 任务名称工期与里程碑() {
            TemplateStructure s = single(node(null, "A"));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.tasks.get(0).ref = " ";
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.tasks.get(0).ref = "T1";
            s.tasks.get(0).name = null;
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.tasks.get(0).name = "A";
            s.tasks.get(0).durationMinutes = -1;
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.tasks.get(0).durationMinutes = 5;
            s.tasks.get(0).milestone = true;
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
        }

        @Test
        void 父引用自指不存在与成环() {
            TemplateStructure self = single(node("T1", "A"));
            self.tasks.get(0).parentRef = "T1";
            assertThat(codeOf(self::validate)).isEqualTo(ErrorCode.E30509);

            TemplateStructure missing = single(node("T1", "A"));
            missing.tasks.get(0).parentRef = "T9";
            assertThat(codeOf(missing::validate)).isEqualTo(ErrorCode.E30509);

            TemplateStructure cycle = single(node("T1", "A"), node("T2", "B"));
            cycle.tasks.get(0).parentRef = "T2";
            cycle.tasks.get(1).parentRef = "T1";
            assertThat(codeOf(cycle::validate)).isEqualTo(ErrorCode.E30509);
        }

        @Test
        void 依赖端点类型与重复() {
            TemplateStructure s = single(node("T1", "A"), node("T2", "B"));
            s.dependencies = null;
            s.validate();
            assertThat(s.dependencies).isEmpty();

            assertThat(codeOf(() -> {
                s.dependencies.add(dep(null, "T2", "FS"));
                s.validate();
            }))
                .isEqualTo(ErrorCode.E30509);
            s.dependencies.clear();
            assertThat(codeOf(() -> {
                s.dependencies.add(dep("T1", "T9", "FS"));
                s.validate();
            }))
                .isEqualTo(ErrorCode.E30509);
            s.dependencies.clear();
            assertThat(codeOf(() -> {
                s.dependencies.add(dep("T1", "T1", "FS"));
                s.validate();
            }))
                .isEqualTo(ErrorCode.E30509);
            s.dependencies.clear();
            assertThat(codeOf(() -> {
                s.dependencies.add(dep("T1", "T2", "SS"));
                s.validate();
            }))
                .isEqualTo(ErrorCode.E30509);
            s.dependencies.clear();
            s.dependencies.add(dep("T1", "T2", "FS"));
            s.dependencies.add(dep("T1", "T2", "FS"));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
        }

        private TemplateStructure.TemplateDependency dep(String from, String to, String type) {
            TemplateStructure.TemplateDependency d = new TemplateStructure.TemplateDependency();
            d.fromRef = from;
            d.toRef = to;
            d.depType = type;
            return d;
        }

        @Test
        void 父任务依赖自己的子孙任务被拦并点名父子() {
            TemplateStructure direct = single(node("T1", "割接"), node("T2", "切换"));
            direct.tasks.get(1).parentRef = "T1";
            direct.dependencies = new ArrayList<>(List.of(dep("T1", "T2", "FS")));
            assertThatThrownBy(direct::validate)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30509);
            try {
                direct.validate();
                throw new AssertionError("应抛 E30509");
            } catch (BusinessException e) {
                assertThat(e.renderMessage())
                    .contains("任务割接(T1)不能依赖自己的子任务切换(T2)");
            }

            // 孙任务（隔两层）同样拦
            TemplateStructure deep = single(node("T1", "割接"), node("T2", "切换"),
                node("T3", "验证"));
            deep.tasks.get(1).parentRef = "T1";
            deep.tasks.get(2).parentRef = "T2";
            deep.dependencies = new ArrayList<>(List.of(dep("T1", "T3", "FS")));
            assertThat(codeOf(deep::validate)).isEqualTo(ErrorCode.E30509);

            // 反向（子任务→父）与兄弟间不构成本口径的隐式环，照旧放行
            TemplateStructure reverse = single(node("T1", "割接"), node("T2", "切换"));
            reverse.tasks.get(1).parentRef = "T1";
            reverse.dependencies = new ArrayList<>(List.of(dep("T2", "T1", "FS")));
            reverse.validate();
            TemplateStructure sibling = single(node("T1", "割接"), node("T2", "切换"),
                node("T3", "验证"));
            sibling.tasks.get(1).parentRef = "T1";
            sibling.tasks.get(2).parentRef = "T1";
            sibling.dependencies = new ArrayList<>(List.of(dep("T2", "T3", "FS")));
            sibling.validate();
        }

        @Test
        void 日历规则逐项校验() {
            TemplateStructure s = single(node("T1", "A"));
            TemplateStructure.TemplateCalendar c = new TemplateStructure.TemplateCalendar();
            c.dayMinutes = 480;
            c.workWeek = new ArrayList<>(List.of(1, 5));
            c.periods = new ArrayList<>(List.of("20:00-23:59"));
            s.calendar = c;
            s.validate();

            c.dayMinutes = 59;
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            c.dayMinutes = 1441;
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            c.dayMinutes = 480;

            c.workWeek = new ArrayList<>();
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            c.workWeek = new ArrayList<>(List.of(1, 1));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            c.workWeek = new ArrayList<>(List.of(8));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            c.workWeek = new ArrayList<>(List.of(1));
            c.workWeek.add(null);
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            c.workWeek = new ArrayList<>(List.of(1));

            c.periods = new ArrayList<>();
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            c.periods = new ArrayList<>();
            c.periods.add(null);
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            c.periods = new ArrayList<>(List.of("2000-23:59"));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            c.periods = new ArrayList<>(List.of("20:00"));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            c.periods = new ArrayList<>(List.of("-23:59"));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            c.periods = new ArrayList<>(List.of("23:00-20:00"));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            c.periods = new ArrayList<>(List.of("20:00-23:59"));
            s.validate();
        }
    }

    @Nested
    @DisplayName("S-20b2b：成员与自定义字段定义")
    class MembersAndFields {

        private TemplateStructure.TemplateMember member(long userId, String role) {
            TemplateStructure.TemplateMember m = new TemplateStructure.TemplateMember();
            m.userId = userId;
            m.role = role;
            return m;
        }

        private TemplateStructure.TemplateField field(String key, String name, String type) {
            TemplateStructure.TemplateField f = new TemplateStructure.TemplateField();
            f.fieldKey = key;
            f.fieldName = name;
            f.fieldType = type;
            return f;
        }

        @Test
        void 导出时带上成员与自定义字段定义() {
            PlanMember m = PlanMember.add(1L, 7L, PlanRole.EDITOR, "S1");
            CustomField f = new CustomField(null, 1L, "sys", "系统", CustomFieldType.ENUM,
                new CustomFieldValidation(true, null, null, null, null, null, List.of("A", "B")),
                2);

            TemplateStructure s = TemplateStructure.of(
                List.of(task(1L, "000001", "A", null, 1)), List.of(), null,
                List.of(m), List.of(f));

            assertThat(s.members).singleElement().satisfies(tm -> {
                assertThat(tm.userId).isEqualTo(7L);
                assertThat(tm.role).isEqualTo("EDITOR");
                assertThat(tm.dataScope).isEqualTo("S1");
            });
            assertThat(s.fields).singleElement().satisfies(tf -> {
                assertThat(tf.fieldKey).isEqualTo("sys");
                assertThat(tf.fieldName).isEqualTo("系统");
                assertThat(tf.fieldType).isEqualTo("ENUM");
                assertThat(tf.validation.required()).isTrue();
                assertThat(tf.validation.options()).containsExactly("A", "B");
                assertThat(tf.sortNo).isEqualTo(2);
            });
        }

        @Test
        void 旧三参导出成员与字段为空表() {
            TemplateStructure s = TemplateStructure.of(
                List.of(task(1L, "000001", "A", null, 1)), List.of(), null);
            assertThat(s.members).isEmpty();
            assertThat(s.fields).isEmpty();
        }

        @Test
        void 成员校验() {
            TemplateStructure s = single(node("T1", "A"));
            s.members = null;
            s.validate();
            assertThat(s.members).isEmpty();

            s.members.add(null);
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.members.clear();
            s.members.add(member(0L, "OWNER"));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.members.clear();
            s.members.add(member(7L, "OWNER"));
            s.members.add(member(7L, "VIEWER"));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.members.clear();
            s.members.add(member(7L, null));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.members.get(0).role = "owner";
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.members.get(0).role = "OWNER";
            s.members.get(0).dataScope = "x".repeat(33);
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.members.get(0).dataScope = "x".repeat(32);
            s.validate();
            s.members.get(0).dataScope = null;
            s.validate();
        }

        @Test
        void 字段校验() {
            TemplateStructure s = single(node("T1", "A"));
            s.fields = null;
            s.validate();
            assertThat(s.fields).isEmpty();

            s.fields.add(null);
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.fields.clear();
            s.fields.add(field(" ", "名称", "TEXT"));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.fields.get(0).fieldKey = "k".repeat(51);
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.fields.get(0).fieldKey = "sys";
            s.fields.get(0).fieldName = " ";
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.fields.get(0).fieldName = "n".repeat(101);
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.fields.get(0).fieldName = "系统";
            s.fields.get(0).fieldType = "FORMULA";
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.fields.get(0).fieldType = null;
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.fields.get(0).fieldType = "TEXT";
            s.fields.get(0).sortNo = -1;
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.fields.get(0).sortNo = 0;
            s.fields.add(field("sys", "重复", "TEXT"));
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);
            s.fields.remove(1);
            s.fields.get(0).validation = null;
            s.validate();
            assertThat(s.fields.get(0).validation).isSameAs(CustomFieldValidation.NONE);
        }
    }

    @Nested
    @DisplayName("G-93-1：任务活动标记 active")
    class Active {

        @Test
        void 缺键按活动算_导出带上停用标记() {
            TemplateStructure.TemplateTask legacy = node("T1", "A");
            assertThat(legacy.active).isNull();
            assertThat(legacy.isActive()).isTrue();

            Task stopped = Task.create(1L, TaskId.of("000004"), "已停用", null, WbsCode.of("1"), 1);
            stopped.deactivate();
            TemplateStructure s = TemplateStructure.of(List.of(stopped), List.of(), null);
            assertThat(s.tasks.get(0).active).isFalse();
            assertThat(s.tasks.get(0).isActive()).isFalse();
        }

        @Test
        void 汇总任务不可停用() {
            TemplateStructure.TemplateTask parent = node("T1", "汇总");
            parent.active = false;
            TemplateStructure s = single(parent, node("T2", "子"));
            s.tasks.get(1).parentRef = "T1";
            assertThat(codeOf(s::validate)).isEqualTo(ErrorCode.E30509);

            s.tasks.get(0).active = null;
            s.validate();
        }
    }
}
