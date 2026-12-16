package com.bank.cutplan.infrastructure.integration.mock;

import com.bank.cutplan.integration.domain.model.Person;
import com.bank.cutplan.integration.domain.repository.OrgDirectoryGateway;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 组织人员网关的本地 Mock（T-S5-01）。
 *
 * <p>样例里特意留了一个离职人员：导出历史计划时必须仍能翻出姓名，
 * 否则联调阶段会被"查不到人就报错"的实现糊弄过去。
 */
@Component
@ConditionalOnProperty(name = "cutplan.integration.mode", havingValue = "mock",
    matchIfMissing = true)
public class MockOrgDirectoryGateway implements OrgDirectoryGateway {

    private final Map<String, Person> people = Map.of(
        "10001", new Person("10001", "张三", "D-IT-01", "信息技术一部", true),
        "10002", new Person("10002", "李四", "D-IT-02", "信息技术二部", true),
        "10003", new Person("10003", "王五", "D-IT-01", "信息技术一部", false));

    @Override
    public Optional<Person> findByEmployeeNo(String employeeNo) {
        return Optional.ofNullable(people.get(employeeNo));
    }

    @Override
    public List<Person> listByDept(String deptCode) {
        return people.values().stream().filter(person -> person.deptCode().equals(deptCode))
            .toList();
    }
}