package com.bank.cutplan.infrastructure.task.persistence;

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
 * PostgreSQL {@code bigint[]} ↔ {@code List<Long>}。
 *
 * <p>MyBatis 没有内置数组处理器，而 executor_ids 是原生数组列（不建关联表，
 * 因为执行人是弱引用的员工号，且总是整体替换）。只在 task 的映射里显式挂载，
 * 不做全局注册，避免影响其他 List 参数。
 */
@MappedTypes(List.class)
@MappedJdbcTypes(JdbcType.ARRAY)
public class LongListArrayTypeHandler extends BaseTypeHandler<List<Long>> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, List<Long> parameter,
                                    JdbcType jdbcType) throws SQLException {
        Array array = ps.getConnection().createArrayOf("bigint", parameter.toArray());
        ps.setArray(i, array);
    }

    @Override
    public List<Long> getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return read(rs.getArray(columnName));
    }

    @Override
    public List<Long> getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return read(rs.getArray(columnIndex));
    }

    @Override
    public List<Long> getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return read(cs.getArray(columnIndex));
    }

    private static List<Long> read(Array array) throws SQLException {
        List<Long> out = new ArrayList<>();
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
                out.add(((Number) item).longValue());
            }
        }
        return out;
    }
}
