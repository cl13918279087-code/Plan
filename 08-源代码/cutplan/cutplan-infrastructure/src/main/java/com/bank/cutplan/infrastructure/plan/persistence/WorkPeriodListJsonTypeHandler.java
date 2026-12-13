package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.bank.cutplan.plan.domain.WorkPeriod;
import com.fasterxml.jackson.core.type.TypeReference;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedJdbcTypes;
import org.apache.ibatis.type.MappedTypes;

/**
 * PostgreSQL {@code jsonb} ↔ {@code List<WorkPeriod>}。
 *
 * <p>库里的形态是 {@code [{"start":"09:00:00","end":"12:00:00"}]}：
 * 键名与领域对象一致，人在库里直接能看懂，不必对照代码才知道哪个是开始。
 */
@MappedTypes(List.class)
@MappedJdbcTypes(JdbcType.OTHER)
public class WorkPeriodListJsonTypeHandler extends BaseTypeHandler<List<WorkPeriod>> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, List<WorkPeriod> parameter,
                                    JdbcType jdbcType) throws SQLException {
        try {
            String json = InfrastructureJson.mapper().writeValueAsString(parameter);
            // 用 Types.OTHER 让 PG 把这个文本按 jsonb 解析；直接 setString 会被判类型不符
            ps.setObject(i, json, Types.OTHER);
        } catch (Exception e) {
            throw new SQLException("工作时段序列化失败", e);
        }
    }

    @Override
    public List<WorkPeriod> getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return parse(rs.getString(columnName));
    }

    @Override
    public List<WorkPeriod> getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return parse(rs.getString(columnIndex));
    }

    @Override
    public List<WorkPeriod> getNullableResult(CallableStatement cs, int columnIndex)
        throws SQLException {
        return parse(cs.getString(columnIndex));
    }

    private static List<WorkPeriod> parse(String json) throws SQLException {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return InfrastructureJson.mapper().readValue(json,
                new TypeReference<List<WorkPeriod>>() { });
        } catch (Exception e) {
            throw new SQLException("工作时段反序列化失败：" + json, e);
        }
    }
}
