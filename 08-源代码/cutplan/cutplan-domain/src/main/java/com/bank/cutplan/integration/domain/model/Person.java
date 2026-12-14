package com.bank.cutplan.integration.domain.model;

/**
 * 人员（T-S5-01）：组织人员系统返回的最小投影。
 *
 * @param employeeNo 工号（本系统内唯一标识）
 * @param name       姓名
 * @param deptCode   部门编码
 * @param deptName   部门名称
 * @param active     是否在职；离职人员仍要能查到历史记录里的姓名
 */
public record Person(String employeeNo, String name, String deptCode, String deptName,
                     boolean active) {

    public Person {
        if (employeeNo == null || employeeNo.isBlank()) {
            throw new IllegalArgumentException("employeeNo 不能为空");
        }
    }

    /** 展示名：姓名 + 部门，用于导出与消息正文。 */
    public String display() {
        return deptName == null || deptName.isBlank() ? name : name + "（" + deptName + "）";
    }
}