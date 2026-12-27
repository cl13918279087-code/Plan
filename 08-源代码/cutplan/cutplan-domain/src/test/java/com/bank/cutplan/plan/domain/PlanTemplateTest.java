package com.bank.cutplan.plan.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 计划模板领域口径（S-20a）：标识/名称/版本/结构快照四道校验 + 追加下一版不改原行。 */
class PlanTemplateTest {

    private static final String STRUCT = "{\"tasks\":[],\"calendars\":[]}";

    /** BusinessException.getMessage() 只有模板（{0} 未渲染），断言文案要用 renderMessage()。 */
    private static void assertMessage(Runnable r, String fragment) {
        assertThatThrownBy(r::run)
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage()).contains(fragment));
    }

    @Test
    @DisplayName("新建固定为第 1 版：名称去空白、结构去空白、id 未落库为空")
    void createIsVersionOne() {
        PlanTemplate t = PlanTemplate.create("std_cutover", "  标准割接  ",
            "  {\"tasks\":[]}  ", "备注");

        assertThat(t.version()).isEqualTo(1);
        assertThat(t.templateName()).isEqualTo("标准割接");
        assertThat(t.structure()).isEqualTo("{\"tasks\":[]}");
        assertThat(t.remark()).isEqualTo("备注");
        assertThat(t.id()).isNull();
    }

    @Test
    @DisplayName("模板标识非法（中文/空格/超 64 位/为空）一律 E30509")
    void invalidKey() {
        assertThatThrownBy(() -> PlanTemplate.create("模板", "n", STRUCT, null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code()).isEqualTo(ErrorCode.E30509);
        assertThatThrownBy(() -> PlanTemplate.create("has space", "n", STRUCT, null))
            .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> PlanTemplate.create(null, "n", STRUCT, null))
            .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> PlanTemplate.create("a".repeat(65), "n", STRUCT, null))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("名称为空或超 200 字、备注超 1000 字被拒")
    void invalidNameAndRemark() {
        assertMessage(() -> PlanTemplate.create("k", "   ", STRUCT, null), "模板名称不能为空");
        assertMessage(() -> PlanTemplate.create("k", "名".repeat(201), STRUCT, null),
            "不能超过 200 字");
        assertMessage(() -> PlanTemplate.create("k", "n", STRUCT, "备".repeat(1001)),
            "不能超过 1000 字");
    }

    @Test
    @DisplayName("结构快照必须是 JSON 对象文本：空白/数组/裸文本都拒（数组入库后按字段取不出骨架）")
    void structureMustBeJsonObject() {
        assertMessage(() -> PlanTemplate.create("k", "n", null, null), "不能为空");
        assertMessage(() -> PlanTemplate.create("k", "n", "  ", null), "不能为空");
        assertMessage(() -> PlanTemplate.create("k", "n", "[]", null), "必须是 JSON 对象");
        assertMessage(() -> PlanTemplate.create("k", "n", "not json", null), "必须是 JSON 对象");
    }

    @Test
    @DisplayName("版本号小于 1 的还原被拒：版本从 1 起是版本化口径的一部分")
    void versionMustStartFromOne() {
        assertMessage(() -> PlanTemplate.restore(1L, "k", "n", 0, STRUCT, null),
            "版本号必须从 1 起");
    }

    @Test
    @DisplayName("追加下一版：版本 +1、沿用同 key、id 回到未落库；原实例不被改动")
    void nextVersionKeepsKeyAndBumpsVersion() {
        PlanTemplate v1 = PlanTemplate.restore(9L, "std_cutover", "标准割接", 1, STRUCT, "r1");
        PlanTemplate v2 = v1.nextVersion("标准割接 V2", "{\"tasks\":[1]}", "r2");

        assertThat(v2.version()).isEqualTo(2);
        assertThat(v2.templateKey()).isEqualTo("std_cutover");
        assertThat(v2.templateName()).isEqualTo("标准割接 V2");
        assertThat(v2.remark()).isEqualTo("r2");
        assertThat(v2.id()).isNull();
        // 已存在的那一版是不可变快照：v1 内容不变
        assertThat(v1.version()).isEqualTo(1);
        assertThat(v1.structure()).isEqualTo(STRUCT);
        assertThat(v1.id()).isEqualTo(9L);
    }

    @Test
    @DisplayName("追加下一版时结构快照为空被拒（不允许靠继承上一版蒙混过关）")
    void nextVersionRejectsBlankStructure() {
        PlanTemplate v1 = PlanTemplate.create("k", "n", STRUCT, null);

        assertMessage(() -> v1.nextVersion("n2", " ", null), "模板结构快照不能为空");
    }

    @Test
    @DisplayName("withId 回填主键返回新实例，原实例 id 仍为空")
    void withIdReturnsCopy() {
        PlanTemplate t = PlanTemplate.create("k", "n", STRUCT, null);
        PlanTemplate saved = t.withId(42L);

        assertThat(saved.id()).isEqualTo(42L);
        assertThat(saved.templateKey()).isEqualTo("k");
        assertThat(t.id()).isNull();
    }
}
