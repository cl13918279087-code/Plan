package com.bank.cutplan.plan.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** S-20b 补测：S-20a 登记的 3 处等价分支（同一错误码 E30509，行为无差异）。 */
class PlanTemplateEdgeTest {

    private static ErrorCode codeOf(Runnable r) {
        try {
            r.run();
            return null;
        } catch (BusinessException e) {
            return e.code();
        }
    }

    @Test
    @DisplayName("nextVersion 结构为 null 被拒")
    void nextVersionNullStructure() {
        PlanTemplate v1 = PlanTemplate.create("cutover", "割接模板", "{}", null);
        assertThat(codeOf(() -> v1.nextVersion("割接模板", null, null)))
            .isEqualTo(ErrorCode.E30509);
    }

    @Test
    @DisplayName("create 名称为 null 被拒")
    void createNullName() {
        assertThat(codeOf(() -> PlanTemplate.create("cutover", null, "{}", null)))
            .isEqualTo(ErrorCode.E30509);
    }

    @Test
    @DisplayName("结构文本不以 } 结尾被拒")
    void structureNotClosed() {
        assertThat(codeOf(() -> PlanTemplate.create("cutover", "割接模板", "{\"tasks\":[", null)))
            .isEqualTo(ErrorCode.E30509);
    }
}
