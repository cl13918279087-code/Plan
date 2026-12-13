package com.bank.cutplan.infrastructure.task.persistence;

import java.sql.Array;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedJdbcTypes;
import org.apache.ibatis.type.MappedTypes;

/**
 * PostgreSQL 数组参数类型处理器（用于 UNNEST 批量写）。
 *
 * <p>MyBatis 自带的数组处理器会把元素类型名原样交给 JDBC
 * （{@code java.lang.Long} 这种），PostgreSQL 不认，得自己映射。
 *
 * <p>时间元素一律用 {@link OffsetDateTime} 落成 {@code timestamptz[]}：
 * 走 {@code setTimestamp} 的话，驱动会先按 JVM 默认时区转成「本地墙上时间」，
 * 再由数据库按会话时区解释，JVM 与数据库时区不一致时整个时间会偏。
 * 用带偏移量的类型直接送过去就没有这层换算。
 *
 * <p>只服务 {@code UNNEST} 批量写这一个场景，因此不做全局注册。
 */
@MappedJdbcTypes(JdbcType.ARRAY)
public class PgArrayTypeHandler extends BaseTypeHandler<Object[]> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, Object[] parameter,
                                    JdbcType jdbcType) throws SQLException {
        Array array = ps.getConnection().createArrayOf(pgTypeOf(parameter), parameter);
        ps.setArray(i, array);
    }

    @Override
    public Object[] getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return read(rs.getArray(columnName));
    }

    @Override
    public Object[] getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return read(rs.getArray(columnIndex));
    }

    @Override
    public Object[] getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return read(cs.getArray(columnIndex));
    }

    /** 元素类型 → PostgreSQL 类型名。 */
    private static String pgTypeOf(Object[] array) {
        if (array.length == 0) {
            return "text";
        }
        Object sample = null;
        for (Object item : array) {
            if (item != null) {
                sample = item;
                break;
            }
        }
        if (sample == null) {
            return "text";
        }
        if (sample instanceof Long) {
            return "bigint";
        }
        if (sample instanceof Integer) {
            return "integer";
        }
        if (sample instanceof OffsetDateTime) {
            return "timestamptz";
        }
        return "text";
    }

    private static Object[] read(Array array) throws SQLException {
        if (array == null) {
            return new Object[0];
        }
        Object raw = array.getArray();
        if (raw instanceof Object[] items) {
            return items;
        }
        List<Object> items = new ArrayList<>();
        items.add(raw);
        return items.toArray();
    }
}
