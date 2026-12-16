package com.bank.cutplan.infrastructure.integration.http;

import com.bank.cutplan.integration.domain.model.Person;
import com.bank.cutplan.integration.domain.repository.OrgDirectoryGateway;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 组织人员系统的 HTTP 适配器（T-S5-01）。
 *
 * <p>只做两个查询，不做全量同步：同步整棵树要处理增量、生效时间、兼职，
 * 成本远大于收益（见端口注释）。
 */
public class HttpOrgDirectoryGateway implements OrgDirectoryGateway {

    private final JsonHttpClient client;

    public HttpOrgDirectoryGateway(JsonHttpClient client) {
        this.client = client;
    }

    public static HttpOrgDirectoryGateway create(String baseUrl, String token, int connectTimeoutMs,
                                          int requestTimeoutMs) {
        return new HttpOrgDirectoryGateway(new JsonHttpClient(baseUrl, token, "组织人员系统",
            connectTimeoutMs, requestTimeoutMs));
    }

    @Override
    public Optional<Person> findByEmployeeNo(String employeeNo) {
        return client.get("/persons/" + employeeNo).map(body -> toPerson(parse(body)));
    }

    @Override
    public List<Person> listByDept(String deptCode) {
        return client.get("/departments/" + deptCode + "/persons")
            .map(this::toPersons)
            .orElseGet(List::of);
    }

    private JsonNode parse(String body) {
        try {
            return client.mapper().readTree(body);
        } catch (Exception e) {
            throw new IllegalStateException("组织人员响应不是合法 JSON", e);
        }
    }

    private List<Person> toPersons(String body) {
        JsonNode root = parse(body);
        // 兼容两种对端风格：直接数组，或 {items:[...]} 包装
        JsonNode items = root.isArray() ? root : root.path("items");
        List<Person> people = new ArrayList<>();
        if (items.isArray()) {
            items.forEach(node -> people.add(toPerson(node)));
        }
        return List.copyOf(people);
    }

    private Person toPerson(JsonNode node) {
        return new Person(
            text(node, "employeeNo"),
            text(node, "name"),
            text(node, "deptCode"),
            text(node, "deptName"),
            node.path("active").asBoolean(true));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
