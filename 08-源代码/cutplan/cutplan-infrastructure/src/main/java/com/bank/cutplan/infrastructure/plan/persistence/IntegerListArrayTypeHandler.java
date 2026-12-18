package com.bank.cutplan.infrastructure.plan.persistence;

import java.sql.Array;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedJdbcTypes;
import org.apache.ibatis.type.MappedTypes;

/**
 * PostgreSQL {@code smallint[]} ↔ {@code List<Integer>}。
 *
 * <p>日历的 {@code work_week} 是「周内哪几天工作」（1=周一 … 7=周日），
 * 天然适合用数组而不是关联表：取值只有 7 个可能的组合，关联表会带来
 * 三次连接换不来任何东西。
 */
@MappedTypes(List.class)
@MappedJdbcTypes(JdbcType.ARRAY)
public class IntegerListArrayTypeHandler extends BaseTypeHandler<List<Integer>> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, List<Integer> parameter,
                                    JdbcType jdbcType) throws SQLException {
        Array array = ps.getConnection().createArrayOf("smallint", parameter.toArray());
        ps.setArray(i, array);
    }

    @Override
    public List<Integer> getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return read(rs.getArray(columnName));
    }

    @Override
    public List<Integer> getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return read(rs.getArray(columnIndex));
    }

    @Override
    public List<Integer> getNullableResult(CallableStatement cs, int columnIndex)
        throws SQLException {
        return read(cs.getArray(columnIndex));
    }

    private static List<Integer> read(Array array) throws SQLException {
        List<Integer> out = new ArrayList<>();
        if (array == null) {
            return out;
        }
        Object raw = array.getArray();
        if (raw instanceof Object[] items) {
            for (Object item : items) {
                // 库里允许出现 null 元素（历史数据/手工改库），跳过而不是抛 NPE：
                // 读路径整体失败会让整个计划打不开，代价远大于丢一个空执行人。
                if (item == null) {
                    continue;
                }
                out.add(((Number) item).intValue());
            }
        }
        return out;
    }
}
