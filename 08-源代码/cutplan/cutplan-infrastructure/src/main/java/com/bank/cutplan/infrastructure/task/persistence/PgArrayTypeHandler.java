package com.bank.cutplan.infrastructure.task.persistence;

import java.sql.Array;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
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
        if (sample instanceof Boolean) {
            return "boolean";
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
        if (raw == null) {
            return new Object[0];
        }
        if (raw instanceof Object[] items) {
            return items;
        }
        // 驱动理论上回 Object[]，但原始类型数组（如 long[]）也必须按元素展开：
        // 整块当成一个元素会让 UNNEST 拿到 1 行、值是数组，SQL 直接类型错。
        if (raw.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(raw);
            Object[] items = new Object[length];
            for (int i = 0; i < length; i++) {
                items[i] = java.lang.reflect.Array.get(raw, i);
            }
            return items;
        }
        return new Object[] {raw};
    }
}
