package com.bank.cutplan.infrastructure.task.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.infrastructure.plan.persistence.IntegerListArrayTypeHandler;
import com.bank.cutplan.infrastructure.plan.persistence.LocalDateListArrayTypeHandler;
import java.lang.reflect.Proxy;
import java.sql.Array;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import javax.sql.rowset.serial.SerialArray;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * PostgreSQL 数组类型处理器。
 *
 * <p>这类代码的错误形态很固定：类型名映射错了 SQL 会报「cannot cast」，
 * 读回时漏判空会变成上层 NPE，元素为 null 时强转直接炸。它们只在批量写
 * 与原生数组列上出现，普通 CRUD 用例永远碰不到。
 *
 * <p>模块约定：手写替身，不引 Mockito。这里用动态代理只实现被测类真正调用的入口。
 */
@DisplayName("PG 数组类型处理器 / 四类映射")
class ArrayTypeHandlersTest {

    /** 记录驱动侧收到的数组构造请求。 */
    record Captured(String typeName, Object[] elements) {
    }

    private final List<Captured> captured = new ArrayList<>();

    // ---------- 替身 ----------

    private static Object defaultOf(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == char.class) {
            return (char) 0;
        }
        if (type == float.class) {
            return 0f;
        }
        return 0d;
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> iface, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(ArrayTypeHandlersTest.class.getClassLoader(),
            new Class<?>[] {iface}, (proxy, method, args) -> {
                Object result = handler.invoke(proxy, method, args);
                return result != null || method.getReturnType() == void.class
                    ? result : defaultOf(method.getReturnType());
            });
    }

    /** java.sql.Array 替身：只提供 getArray()/getBaseTypeName()，其余由动态代理兜底。 */
    private static Array fakeArray(Object raw, String baseTypeName) {
        return stub(Array.class, (proxy, method, args) -> {
            if ("getArray".equals(method.getName())) {
                return raw;
            }
            if ("getBaseTypeName".equals(method.getName())) {
                return baseTypeName;
            }
            return null;
        });
    }

    /** 记录 setArray 的 PreparedStatement 替身（createArrayOf 走连接）。 */
    private PreparedStatement recordingStatement() {
        Connection connection = stub(Connection.class, (proxy, method, args) -> {
            if ("createArrayOf".equals(method.getName())) {
                return fakeArray(args[1], (String) args[0]);
            }
            return null;
        });
        return stub(PreparedStatement.class, (proxy, method, args) -> {
            if ("setArray".equals(method.getName())) {
                Array array = (Array) args[1];
                captured.add(new Captured(array.getBaseTypeName(), (Object[]) array.getArray()));
                return null;
            }
            if ("getConnection".equals(method.getName())) {
                return connection;
            }
            return null;
        });
    }

    private ResultSet resultSetWith(Array array) {
        return stub(ResultSet.class, (proxy, method, args) -> {
            if ("getArray".equals(method.getName())) {
                return array;
            }
            return null;
        });
    }

    private CallableStatement callableWith(Array array) {
        return stub(CallableStatement.class, (proxy, method, args) -> {
            if ("getArray".equals(method.getName())) {
                return array;
            }
            return null;
        });
    }

    // ---------- PgArrayTypeHandler：类型名推断 ----------

    @Test
    @DisplayName("Long 元素推断为 bigint（重算批量写的 id 列）")
    void longElementsMapToBigint() throws Exception {
        PgArrayTypeHandler handler = new PgArrayTypeHandler();
        handler.setParameter(recordingStatement(), 1, new Object[] {1L, 2L}, null);

        assertThat(captured).singleElement()
            .satisfies(c -> {
                assertThat(c.typeName()).isEqualTo("bigint");
                assertThat(c.elements()).containsExactly(1L, 2L);
            });
    }

    @Test
    @DisplayName("Integer 元素推断为 integer（工期与版本列）")
    void integerElementsMapToInteger() throws Exception {
        PgArrayTypeHandler handler = new PgArrayTypeHandler();
        handler.setParameter(recordingStatement(), 1, new Object[] {30, 60}, null);

        assertThat(captured).singleElement().extracting(Captured::typeName).isEqualTo("integer");
    }

    @Test
    @DisplayName("OffsetDateTime 推断为 timestamptz，元素原样交给驱动（不做时区换算）")
    void offsetDateTimeMapsToTimestamptz() throws Exception {
        OffsetDateTime start = OffsetDateTime.of(2026, 12, 18, 20, 0, 0, 0, ZoneOffset.ofHours(8));
        PgArrayTypeHandler handler = new PgArrayTypeHandler();
        handler.setParameter(recordingStatement(), 1, new Object[] {start}, null);

        assertThat(captured).singleElement().satisfies(c -> {
            assertThat(c.typeName()).isEqualTo("timestamptz");
            assertThat(c.elements()[0]).isEqualTo(start);
        });
    }

    @Test
    @DisplayName("空数组按 text——无元素可推断，SQL 里有显式 CAST 兜底")
    void emptyArrayFallsBackToText() throws Exception {
        PgArrayTypeHandler handler = new PgArrayTypeHandler();
        handler.setParameter(recordingStatement(), 1, new Object[0], null);

        assertThat(captured).singleElement().extracting(Captured::typeName).isEqualTo("text");
    }

    @Test
    @DisplayName("全 null 数组按 text，不能因为取首个元素就 NPE")
    void allNullArrayFallsBackToText() throws Exception {
        PgArrayTypeHandler handler = new PgArrayTypeHandler();
        handler.setParameter(recordingStatement(), 1, new Object[] {null, null}, null);

        assertThat(captured).singleElement().satisfies(c -> {
            assertThat(c.typeName()).isEqualTo("text");
            assertThat(c.elements()).containsExactly(null, null);
        });
    }

    @Test
    @DisplayName("首个非 null 决定类型：前导 null 不影响推断（工期列可整列为 null）")
    void leadingNullsDoNotHideElementType() throws Exception {
        PgArrayTypeHandler handler = new PgArrayTypeHandler();
        handler.setParameter(recordingStatement(), 1, new Object[] {null, 45, null}, null);

        assertThat(captured).singleElement().extracting(Captured::typeName).isEqualTo("integer");
    }

    @Test
    @DisplayName("未知元素类型回落 text，不抛异常（宁可让 SQL 报错也不要静默换类型）")
    void unknownElementFallsBackToText() throws Exception {
        PgArrayTypeHandler handler = new PgArrayTypeHandler();
        handler.setParameter(recordingStatement(), 1, new Object[] {"abc"}, null);

        assertThat(captured).singleElement().extracting(Captured::typeName).isEqualTo("text");
    }

    @Test
    @DisplayName("setArray 收到的下标就是入参下标（批处理里错位会串行）")
    void arrayIsSetAtGivenIndex() throws Exception {
        List<Integer> indexes = new ArrayList<>();
        Connection connection = stub(Connection.class, (proxy, method, args) ->
            "createArrayOf".equals(method.getName()) ? fakeArray(args[1], (String) args[0]) : null);
        PreparedStatement ps = stub(PreparedStatement.class, (proxy, method, args) -> {
            if ("setArray".equals(method.getName())) {
                indexes.add((Integer) args[0]);
            }
            if ("getConnection".equals(method.getName())) {
                return connection;
            }
            return null;
        });

        new PgArrayTypeHandler().setParameter(ps, 4, new Object[] {7L}, null);

        assertThat(indexes).containsExactly(4);
    }

    // ---------- PgArrayTypeHandler：读回 ----------

    @Test
    @DisplayName("三个读入口（列名 / 下标 / CallableStatement）拿到同一份元素")
    void allReadEntryPointsReturnSameElements() throws Exception {
        Array array = fakeArray(new Object[] {3L, 5L}, "bigint");
        PgArrayTypeHandler handler = new PgArrayTypeHandler();

        assertThat(handler.getResult(resultSetWith(array), "ids")).containsExactly(3L, 5L);
        assertThat(handler.getResult(resultSetWith(array), 2)).containsExactly(3L, 5L);
        assertThat(handler.getResult(callableWith(array), 2)).containsExactly(3L, 5L);
    }

    @Test
    @DisplayName("列值为 null 时返回空数组，不把 null 抛给上层")
    void nullColumnReadsAsEmptyArray() throws Exception {
        PgArrayTypeHandler handler = new PgArrayTypeHandler();

        assertThat(handler.getResult(resultSetWith(null), "ids")).isEmpty();
    }

    @Test
    @DisplayName("驱动回的是原始类型数组时按元素展开，不能整块包成一个元素")
    void primitiveArrayIsExpandedElementWise() throws Exception {
        Array array = fakeArray(new long[] {1L, 2L, 3L}, "bigint");

        assertThat(new PgArrayTypeHandler().getResult(resultSetWith(array), "ids"))
            .containsExactly(1L, 2L, 3L);
    }

    @Test
    @DisplayName("SerialArray（RowSet 场景）也能读回")
    void serialArrayIsSupported() throws Exception {
        SerialArray array = new SerialArray(fakeArray(new Object[] {9L}, "bigint"));

        assertThat(new PgArrayTypeHandler().getResult(resultSetWith(array), "ids"))
            .containsExactly(9L);
    }

    // ---------- LongList / IntegerList ----------

    @Test
    @DisplayName("执行人列表写 bigint[]，元素原样")
    void longListWritesBigint() throws Exception {
        LongListArrayTypeHandler handler = new LongListArrayTypeHandler();
        handler.setParameter(recordingStatement(), 1, List.of(5001L, 5003L), null);

        assertThat(captured).singleElement().satisfies(c -> {
            assertThat(c.typeName()).isEqualTo("bigint");
            assertThat(c.elements()).containsExactly(5001L, 5003L);
        });
    }

    @Test
    @DisplayName("执行人列表读回：Number 转 long，null 元素跳过")
    void longListReadsNumbersAndSkipsNulls() throws Exception {
        Array array = fakeArray(new Object[] {1, null, 3L}, "bigint");

        assertThat(new LongListArrayTypeHandler().getResult(resultSetWith(array), "executor_ids"))
            .containsExactly(1L, 3L);
    }

    @Test
    @DisplayName("执行人列表 null 列读成空列表，不返回 null")
    void longListNullColumnReadsAsEmpty() throws Exception {
        assertThat(new LongListArrayTypeHandler().getResult(resultSetWith(null), "executor_ids"))
            .isEmpty();
    }

    @Test
    @DisplayName("工作日写 smallint[]（1..7，用 smallint 省一半位宽）")
    void integerListWritesSmallint() throws Exception {
        IntegerListArrayTypeHandler handler = new IntegerListArrayTypeHandler();
        handler.setParameter(recordingStatement(), 1, List.of(1, 2, 3, 4, 5), null);

        assertThat(captured).singleElement().satisfies(c -> {
            assertThat(c.typeName()).isEqualTo("smallint");
            assertThat(c.elements()).containsExactly(1, 2, 3, 4, 5);
        });
    }

    @Test
    @DisplayName("工作日读回：Short 也能转 int，null 元素跳过")
    void integerListReadsAnyNumberAndSkipsNulls() throws Exception {
        Array array = fakeArray(new Object[] {(short) 1, null, 7}, "smallint");

        assertThat(new IntegerListArrayTypeHandler().getResult(resultSetWith(array), "work_week"))
            .containsExactly(1, 7);
    }

    // ---------- LocalDateList ----------

    @Test
    @DisplayName("节假日写 date[]，元素是 LocalDate 数组而不是 List")
    void localDateListWritesDate() throws Exception {
        LocalDateListArrayTypeHandler handler = new LocalDateListArrayTypeHandler();
        handler.setParameter(recordingStatement(), 1,
            List.of(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 2, 6)), null);

        assertThat(captured).singleElement().satisfies(c -> {
            assertThat(c.typeName()).isEqualTo("date");
            assertThat(c.elements()).containsExactly(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 2, 6));
        });
    }

    @Test
    @DisplayName("节假日读回：java.sql.Date 与 LocalDate 两种形态都接受")
    void localDateListAcceptsBothDateForms() throws Exception {
        Array array = fakeArray(
            new Object[] {java.sql.Date.valueOf("2027-01-01"), LocalDate.of(2027, 5, 1)}, "date");

        assertThat(new LocalDateListArrayTypeHandler().getResult(resultSetWith(array), "holidays"))
            .containsExactly(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 5, 1));
    }

    @Test
    @DisplayName("节假日里混进无法识别的元素就跳过，不整列读失败")
    void localDateListSkipsUnknownElements() throws Exception {
        Array array = fakeArray(new Object[] {"2027-01-01", null}, "date");

        assertThat(new LocalDateListArrayTypeHandler().getResult(resultSetWith(array), "holidays"))
            .isEmpty();
    }

    // ---------- 三个读入口（下标 / CallableStatement）与 null 数组列 ----------
    // 这几个入口平时只有普通 CRUD 会用列名入口，下标与存储过程入口一旦错位或漏判空，
    // 表现是「列表少了人」或「整个计划打不开」，都不会在写测试里暴露。

    @Test
    @DisplayName("执行人列表：按下标读与按列名读拿到同一份元素")
    void longListIndexEntryMatchesNameEntry() throws Exception {
        Array array = fakeArray(new Object[] {11L, null, 13L}, "bigint");
        LongListArrayTypeHandler handler = new LongListArrayTypeHandler();

        assertThat(handler.getResult(resultSetWith(array), "assignees")).containsExactly(11L, 13L);
        assertThat(handler.getResult(resultSetWith(array), 3)).containsExactly(11L, 13L);
    }

    @Test
    @DisplayName("执行人列表：存储过程入口按下标取出数组，null 元素照样跳过")
    void longListCallableEntryReadsArray() throws Exception {
        Array array = fakeArray(new Object[] {7L, null}, "bigint");

        assertThat(new LongListArrayTypeHandler().getResult(callableWith(array), 1))
            .containsExactly(7L);
    }

    @Test
    @DisplayName("工作日：按下标读，Short 也转 int")
    void integerListIndexEntryReadsNumbers() throws Exception {
        Array array = fakeArray(new Object[] {(short) 1, 7}, "smallint");

        assertThat(new IntegerListArrayTypeHandler().getResult(resultSetWith(array), 2))
            .containsExactly(1, 7);
    }

    @Test
    @DisplayName("工作日：存储过程入口读到 null 数组时返回空列表，不是 null")
    void integerListCallableEntryReadsNullArrayAsEmpty() throws Exception {
        assertThat(new IntegerListArrayTypeHandler().getResult(callableWith(null), 1)).isEmpty();
    }

    @Test
    @DisplayName("节假日：按下标读，两种日期形态都接受")
    void localDateListIndexEntryReadsBothForms() throws Exception {
        Array array = fakeArray(new Object[] {
            java.sql.Date.valueOf("2027-01-01"), LocalDate.of(2027, 5, 1)}, "date");

        assertThat(new LocalDateListArrayTypeHandler().getResult(resultSetWith(array), 4))
            .containsExactly(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 5, 1));
    }

    @Test
    @DisplayName("节假日：存储过程入口读到 null 数组时返回空列表，上层直接遍历不 NPE")
    void localDateListCallableEntryReadsNullArrayAsEmpty() throws Exception {
        assertThat(new LocalDateListArrayTypeHandler().getResult(callableWith(null), 1)).isEmpty();
    }

    @Test
    @DisplayName("数组内容为 null（驱动对空数组的一种回法）读成空列表，不是 [null]")
    void nullRawArrayReadsAsEmpty() throws Exception {
        Array array = fakeArray(null, "bigint");

        assertThat(new LongListArrayTypeHandler().getResult(resultSetWith(array), "assignees"))
            .isEmpty();
    }

    @Test
    @DisplayName("PgArray：驱动回 null 内容时读空数组，不能把 null 往 UNNEST 里送")
    void pgArrayNullRawReadsAsEmpty() throws Exception {
        Array array = fakeArray(null, "bigint");

        assertThat(new PgArrayTypeHandler().getResult(resultSetWith(array), "ids")).isEmpty();
    }

    @Test
    @DisplayName("PgArray：驱动回的不是数组（标量）时包成单元素，不能整块丢")
    void pgArrayScalarIsWrappedAsSingleElement() throws Exception {
        Array array = fakeArray("only-one", "text");

        assertThat(new PgArrayTypeHandler().getResult(resultSetWith(array), "names"))
            .containsExactly("only-one");
    }
}
