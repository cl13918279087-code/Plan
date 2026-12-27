package com.bank.cutplan.plan.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 需求 V2.0 · 4.22：模板块任务树的落库顺序与 WBS 重排（S-20b3b2b2）。
 *
 * <p>最要命的静默错：子任务排在父之前落库（{@code parent_id} 指向还没插入的行）、
 * 沿用来源计划的 {@code sortNo} 空洞、WBS 不重算导致同层编号跳号、
 * 有子任务却没标 summary（工期永远不聚合）。
 */
class TemplateTaskPlanTest {

    @Test
    @DisplayName("父先于子前序 + WBS 重算 + sortNo 紧凑化 + 有子即汇总")
    void emitsParentsBeforeChildrenWithRenumberedWbs() {
        // 来源计划的 sortNo 有历史空洞（1 与 7），子节点在列表里排在父节点之前
        TemplateStructure s = structure(
            task("A", null, 1, 60, false),
            task("B", null, 7, 30, false),
            task("A1", "A", 3, 20, false),
            task("A2", "A", 9, 10, false));

        List<TemplateTaskPlan.Node> nodes = TemplateTaskPlan.of(s);

        assertThat(nodes).extracting(TemplateTaskPlan.Node::ref)
            .containsExactly("A", "A1", "A2", "B");
        assertThat(nodes).extracting(TemplateTaskPlan.Node::wbsCode)
            .containsExactly("1", "1.1", "1.2", "2");
        assertThat(nodes).extracting(TemplateTaskPlan.Node::sortNo)
            .containsExactly(1, 1, 2, 2);
        assertThat(nodes.get(0).summary()).isTrue();
        assertThat(nodes.get(1).summary()).isFalse();
        assertThat(nodes.get(1).parentRef()).isEqualTo("A");
        assertThat(nodes.get(3).summary()).isFalse();
    }

    @Test
    @DisplayName("同 sortNo 保持模板原序（落库次序不随同模板漂移），并按出现顺序拿到 1..n")
    void keepsTemplateOrderOnTiedSortNo() {
        TemplateStructure s = structure(
            task("X", null, 5, 10, false),
            task("Y", null, 5, 10, false),
            task("Z", null, 5, 10, false));

        assertThat(TemplateTaskPlan.of(s)).extracting(TemplateTaskPlan.Node::ref)
            .containsExactly("X", "Y", "Z");
        assertThat(TemplateTaskPlan.of(s)).extracting(TemplateTaskPlan.Node::sortNo)
            .containsExactly(1, 2, 3);
    }

    @Test
    @DisplayName("三层嵌套：WBS 逐层点分拼接，只有中间层与顶层是汇总")
    void supportsNestedLevels() {
        TemplateStructure s = structure(
            task("R", null, 1, 0, false),
            task("R1", "R", 1, 0, false),
            task("R11", "R1", 1, 45, false));

        List<TemplateTaskPlan.Node> nodes = TemplateTaskPlan.of(s);

        assertThat(nodes).extracting(TemplateTaskPlan.Node::wbsCode)
            .containsExactly("1", "1.1", "1.1.1");
        assertThat(nodes).extracting(TemplateTaskPlan.Node::summary)
            .containsExactly(true, true, false);
    }

    @Test
    @DisplayName("里程碑与零工期：原样透传，不被改写成非里程碑")
    void passesThroughMilestoneAndZeroDuration() {
        TemplateStructure s = structure(task("M", null, 1, 0, true));

        TemplateTaskPlan.Node node = TemplateTaskPlan.of(s).get(0);

        assertThat(node.milestone()).isTrue();
        assertThat(node.durationMinutes()).isZero();
    }

    @Test
    @DisplayName("空骨架：E30509（模板实例化不能建出零任务计划）")
    void rejectsEmptyStructure() {
        TemplateStructure s = new TemplateStructure();
        s.schemaVersion = TemplateStructure.SCHEMA_VERSION;
        s.tasks = new ArrayList<>();

        assertThatThrownBy(() -> TemplateTaskPlan.of(s))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30509);
    }

    // ------------------------------------------------------------------ 夹具

    private static TemplateStructure structure(TemplateStructure.TemplateTask... tasks) {
        TemplateStructure s = new TemplateStructure();
        s.schemaVersion = TemplateStructure.SCHEMA_VERSION;
        s.tasks = new ArrayList<>(Arrays.asList(tasks));
        s.dependencies = new ArrayList<>();
        s.members = new ArrayList<>();
        s.fields = new ArrayList<>();
        s.validate();
        return s;
    }

    private static TemplateStructure.TemplateTask task(String ref, String parentRef, int sortNo,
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
}