package com.bank.cutplan.integration.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 组织人员（T-S5-01）。
 *
 * <p>两件事值得钉：
 *
 * <ul>
 *   <li>{@code employeeNo} 必填——没有人事编号，排期里的责任人只是一个名字，
 *       重名时无法区分「张三（科技部）」与「张三（运维部）」；</li>
 *   <li>{@code display()} 的降级：部门名为空时只显示姓名，不能出现
 *       「张三（）」这种半截括号——这个名字会直接出现在通知正文里。</li>
 * </ul>
 */
@DisplayName("Person")
class PersonTest {

    @Test
    @DisplayName("工号为空或空白：拒——没有工号，重名责任人无法区分")
    void rejectsBlankEmployeeNo() {
        assertThatThrownBy(() -> new Person(null, "张三", "D-IT-01", "科技部", true))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("employeeNo");
        assertThatThrownBy(() -> new Person("  ", "张三", "D-IT-01", "科技部", true))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("employeeNo");
    }

    @Test
    @DisplayName("展示名带部门：姓名（部门）")
    void displayWithDeptName() {
        Person person = new Person("10001", "张三", "D-IT-01", "科技部", true);

        assertThat(person.display()).isEqualTo("张三（科技部）");
        assertThat(person.employeeNo()).isEqualTo("10001");
        assertThat(person.active()).isTrue();
    }

    @Test
    @DisplayName("部门名为空或空白：只显示姓名，不能出现「张三（）」这种半截括号")
    void displayFallsBackToName() {
        assertThat(new Person("10001", "张三", "D-IT-01", null, true).display()).isEqualTo("张三");
        assertThat(new Person("10001", "张三", "D-IT-01", "   ", true).display()).isEqualTo("张三");
    }

    @Test
    @DisplayName("离职人员也能构造：active 为假，由用例层决定是否可选")
    void inactivePersonIsAllowed() {
        Person left = new Person("10002", "李四", "D-OPS", "运维部", false);

        assertThat(left.active()).isFalse();
        assertThat(left.display()).isEqualTo("李四（运维部）");
    }
}