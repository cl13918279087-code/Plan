package com.bank.cutplan.integration.domain.repository;

import com.bank.cutplan.integration.domain.model.Person;
import java.util.List;
import java.util.Optional;

/**
 * 组织人员系统防腐层端口（T-S5-01）。
 *
 * <p>只提供"按工号取人"与"按部门列人"两个能力：
 * 本系统需要在导出里把工号翻成姓名、在选人时展示部门，
 * 不需要同步整棵组织树（同步树就得处理增量、生效时间、兼职，成本远大于收益）。
 */
public interface OrgDirectoryGateway {

    /** 按工号取人；不存在给空。 */
    Optional<Person> findByEmployeeNo(String employeeNo);

    /** 按部门列在职人员；部门不存在给空列表。 */
    List<Person> listByDept(String deptCode);
}