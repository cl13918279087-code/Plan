package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.plan.domain.WorkPeriod;
import com.bank.cutplan.shared.BusinessException;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import org.apache.ibatis.executor.result.ResultMapException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code jsonb} ↔ {@code List<WorkPeriod>}。
 *
 * <p>工作时段决定「一天里哪几个小时能排活」，读错了整个日历都是错的——而且不会报错，
 * 只会把工期算少。两处必须钉住：
 * <ul>
 *   <li>写入必须走 {@code setObject(..., Types.OTHER)}，{@code setString} 会被 PG 判类型不符；</li>
 *   <li>空列/null/空白都必须读成空列表，不能是 null——上层会直接 {@code for} 它。</li>
 * </ul>
 *
 * <p>模块约定：手写替身，不引 Mockito。
 */
@DisplayName("WorkPeriodListJsonTypeHandler")
class WorkPeriodListJsonTypeHandlerTest {

    private final WorkPeriodListJsonTypeHandler handler = new WorkPeriodListJsonTypeHandler();

    /** 记录 setObject 的参数。 */
    private static final class Capture {

        String lastJson;
        int lastType;
        int lastIndex;
    }

    private static PreparedStatement recording(Capture capture) {
        return (PreparedStatement) Proxy.newProxyInstance(
            WorkPeriodListJsonTypeHandlerTest.class.getClassLoader(),
            new Class<?>[] {PreparedStatement.class},
            (proxy, method, args) -> {
                if ("setObject".equals(method.getName()) && args != null && args.length == 3) {
                    capture.lastIndex = (Integer) args[0];
                    capture.lastJson = (String) args[1];
                    capture.lastType = (Integer) args[2];
                    return null;
                }
                throw new UnsupportedOperationException("未实现: " + method.getName());
            });
    }

    private static ResultSet resultSet(String value) {
        return (ResultSet) Proxy.newProxyInstance(
            WorkPeriodListJsonTypeHandlerTest.class.getClassLoader(),
            new Class<?>[] {ResultSet.class},
            (proxy, method, args) -> {
                if ("getString".equals(method.getName())) {
                    return value;
                }
                throw new UnsupportedOperationException("未实现: " + method.getName());
            });
    }

    private static CallableStatement callable(String value) {
        return (CallableStatement) Proxy.newProxyInstance(
            WorkPeriodListJsonTypeHandlerTest.class.getClassLoader(),
            new Class<?>[] {CallableStatement.class},
            (proxy, method, args) -> {
                if ("getString".equals(method.getName())) {
                    return value;
                }
                throw new UnsupportedOperationException("未实现: " + method.getName());
            });
    }

    // ---------- 写 ----------

    @Test
    @DisplayName("写入用 Types.OTHER：setString 会被 PG 判类型不符（jsonb 列）")
    void writeUsesOtherType() throws SQLException {
        Capture capture = new Capture();

        handler.setParameter(recording(capture), 2,
            List.of(WorkPeriod.of("09:00:00", "12:00:00")), null);

        assertThat(capture.lastIndex).isEqualTo(2);
        assertThat(capture.lastType).isEqualTo(Types.OTHER);
    }

    @Test
    @DisplayName("写出的 JSON 用 start/end 键名，库里人眼可读，不出现 Java 字段名猜谜")
    void writeUsesHumanReadableKeys() throws SQLException {
        Capture capture = new Capture();

        handler.setParameter(recording(capture), 1,
            List.of(WorkPeriod.of("20:00:00", "23:59:00")), null);

        // LocalTime 默认带秒：20:00:00。库里的值与写入值同形，读回不必猜精度
        assertThat(capture.lastJson)
            .contains("\"start\":\"20:00:00\"")
            .contains("\"end\":\"23:59:00\"");
    }

    @Test
    @DisplayName("多个时段保持顺序（顺序即日历的先后，打乱会让工时算出负数）")
    void writeKeepsPeriodOrder() throws SQLException {
        Capture capture = new Capture();

        handler.setParameter(recording(capture), 1,
            List.of(WorkPeriod.of("08:00:00", "12:00:00"),
                    WorkPeriod.of("13:00:00", "18:00:00")), null);

        assertThat(capture.lastJson.indexOf("08:00"))
            .isLessThan(capture.lastJson.indexOf("13:00"));
    }

    @Test
    @DisplayName("空列表写成 []，不是 null（null 落进 jsonb 列会变成 JSON null）")
    void writeEmptyListAsEmptyArray() throws SQLException {
        Capture capture = new Capture();

        handler.setParameter(recording(capture), 1, new ArrayList<>(), null);

        assertThat(capture.lastJson).isEqualTo("[]");
    }

    // ---------- 读 ----------

    @Test
    @DisplayName("读回三个入口（列名/下标/CallableStatement）结果一致")
    void allReadEntryPointsMatch() throws SQLException {
        String json = "[{\"start\":\"20:00\",\"end\":\"23:59\"}]";

        List<WorkPeriod> expected = List.of(new WorkPeriod(
            LocalTime.of(20, 0), LocalTime.of(23, 59)));

        assertThat(handler.getResult(resultSet(json), "work_periods")).isEqualTo(expected);
        assertThat(handler.getResult(resultSet(json), 3)).isEqualTo(expected);
        assertThat(handler.getResult(callable(json), 3)).isEqualTo(expected);
    }

    @Test
    @DisplayName("null 列读成空列表，不返回 null（上层直接 for 它）")
    void nullColumnReadsAsEmptyList() throws SQLException {
        assertThat(handler.getResult(resultSet(null), "work_periods")).isNotNull().isEmpty();
    }

    @Test
    @DisplayName("空白串也读成空列表（历史数据里有 ''）")
    void blankColumnReadsAsEmptyList() throws SQLException {
        assertThat(handler.getResult(resultSet("  "), "work_periods")).isEmpty();
    }

    @Test
    @DisplayName("坏 JSON：以反序列化失败上报，报文里带原文，便于定位是哪一行")
    void corruptJsonReportsContent() {
        // BaseTypeHandler 会把 SQLException 包成 ResultMapException，中间层看到的是它
        assertThatThrownBy(() -> handler.getResult(resultSet("[{\"start\":"), "work_periods"))
            .isInstanceOf(ResultMapException.class)
            .hasMessageContaining("工作时段反序列化失败")
            .hasMessageContaining("{\"start\":")
            .hasCauseInstanceOf(SQLException.class);
    }

    @Test
    @DisplayName("合法 JSON 但违反业务约束（start 不早于 end）：根因保留 WorkPeriod 的业务异常，不被吞成 null")
    void invalidPeriodSurfacesBusinessRule() {
        assertThatThrownBy(() -> handler.getResult(
            resultSet("[{\"start\":\"12:00\",\"end\":\"09:00\"}]"), "work_periods"))
            .isInstanceOf(ResultMapException.class)
            .hasMessageContaining("工作时段反序列化失败")
            .hasRootCauseInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("写入序列化失败（脏数据混进列表）翻译成 SQLException，不把裸运行时异常抛给 MyBatis")
    void writeFailureSurfacesAsSqlException() {
        // 类型擦除下入参可以被塞入非 WorkPeriod 对象（如聚合层拼装错误）。
        // 此时不能静默写一半，也不能把 Jackson 的异常原样抛出——那会被
        // MyBatis 包装成无信息量的 PersistenceException，排查时看不到列名。
        @SuppressWarnings({"unchecked", "rawtypes"})
        List<WorkPeriod> broken = (List) new ArrayList<>(List.of(new ExplodingPayload()));

        // MyBatis 会把 SQLException 再包一层 TypeException；这里钉住的是根因不被丢。
        assertThatThrownBy(() -> handler.setParameter(recording(new Capture()), 1, broken, null))
            .isInstanceOf(org.apache.ibatis.type.TypeException.class)
            .hasMessageContaining("工作时段序列化失败")
            .hasRootCauseInstanceOf(IllegalStateException.class);
    }

    /** 故意让 Jackson 在取属性时爆炸。 */
    public static final class ExplodingPayload {

        public String getBoom() {
            throw new IllegalStateException("boom");
        }
    }

    @Test
    @DisplayName("多个时段按库里的顺序读出")
    void readKeepsOrder() throws SQLException {
        String json = "[{\"start\":\"08:00\",\"end\":\"12:00\"},"
            + "{\"start\":\"13:00\",\"end\":\"18:00\"}]";

        List<WorkPeriod> periods = handler.getResult(resultSet(json), "work_periods");

        assertThat(periods).hasSize(2);
        assertThat(periods.get(0).start()).isEqualTo(LocalTime.of(8, 0));
        assertThat(periods.get(1).start()).isEqualTo(LocalTime.of(13, 0));
    }
}