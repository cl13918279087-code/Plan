package com.bank.cutplan.infrastructure.plan.persistence;

import java.sql.Array;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedJdbcTypes;
import org.apache.ibatis.type.MappedTypes;

/**
 * PostgreSQL {@code date[]} ↔ {@code List<LocalDate>}。
 *
 * <p>日历的节假日清单用它。日期不带时刻，用 {@code date} 而不是
 * {@code timestamptz} 是为了排除「节假日零点」与「节假日当天」的时区歧义。
 */
@MappedTypes(List.class)
@MappedJdbcTypes(JdbcType.ARRAY)
public class LocalDateListArrayTypeHandler extends BaseTypeHandler<List<LocalDate>> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, List<LocalDate> parameter,
                                    JdbcType jdbcType) throws SQLException {
        LocalDate[] values = parameter.toArray(new LocalDate[0]);
        Array array = ps.getConnection().createArrayOf("date", values);
        ps.setArray(i, array);
    }

    @Override
    public List<LocalDate> getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return read(rs.getArray(columnName));
    }

    @Override
    public List<LocalDate> getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return read(rs.getArray(columnIndex));
    }

    @Override
    public List<LocalDate> getNullableResult(CallableStatement cs, int columnIndex)
        throws SQLException {
        return read(cs.getArray(columnIndex));
    }

    private static List<LocalDate> read(Array array) throws SQLException {
        List<LocalDate> out = new ArrayList<>();
        if (array == null) {
            return out;
        }
        Object raw = array.getArray();
        if (raw instanceof Object[] items) {
            for (Object item : items) {
                if (item instanceof java.sql.Date sqlDate) {
                    out.add(sqlDate.toLocalDate());
                } else if (item instanceof LocalDate localDate) {
                    out.add(localDate);
                }
            }
        }
        return out;
    }
}
