package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.plan.domain.TemplateStructure;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** S-20b：模板骨架 JSON 编解码（解析失败翻译 E30509、往返一致、省略 null）。 */
class JacksonTemplateStructureCodecTest {

    private final JacksonTemplateStructureCodec codec = new JacksonTemplateStructureCodec();

    private static final String VALID = """
        {"schemaVersion":1,"tasks":[
          {"ref":"T1","name":"割接","durationMinutes":0,"milestone":false,"sortNo":1},
          {"ref":"T2","parentRef":"T1","name":"切换","durationMinutes":120,
           "milestone":false,"sortNo":2}
        ],"dependencies":[{"fromRef":"T1","toRef":"T2","depType":"FS","lagMinutes":-30}],
        "calendar":{"calName":"夜间窗口","dayMinutes":1440,"workWeek":[1,2,3,4,5],
          "periods":["20:00-23:59"]}}
        """;

    private static ErrorCode codeOf(Runnable r) {
        try {
            r.run();
            return null;
        } catch (BusinessException e) {
            return e.code();
        }
    }

    @Test
    @DisplayName("解析合法骨架并通过")
    void 解析合法骨架() {
        TemplateStructure s = codec.read(VALID);
        assertThat(s.tasks).hasSize(2);
        assertThat(s.tasks.get(1).parentRef).isEqualTo("T1");
        assertThat(s.dependencies).singleElement()
            .satisfies(d -> assertThat(d.lagMinutes).isEqualTo(-30));
        assertThat(s.calendar.periods).containsExactly("20:00-23:59");
    }

    @Test
    @DisplayName("写回再读入内容一致，null 父引用不落盘")
    void 往返一致() {
        TemplateStructure s = codec.read(VALID);
        String json = codec.write(s);
        assertThat(json).doesNotContain("parentRef\":null");
        TemplateStructure back = codec.read(json);
        assertThat(codec.write(back)).isEqualTo(json);
    }

    @Test
    @DisplayName("空文本 / 非法 JSON / 标量 / null 字面量 / 未知字段统一 E30509")
    void 解析失败翻译() {
        assertThat(codeOf(() -> codec.read(null))).isEqualTo(ErrorCode.E30509);
        assertThat(codeOf(() -> codec.read("  "))).isEqualTo(ErrorCode.E30509);
        assertThat(codeOf(() -> codec.read("{bad"))).isEqualTo(ErrorCode.E30509);
        assertThat(codeOf(() -> codec.read("[1]"))).isEqualTo(ErrorCode.E30509);
        assertThat(codeOf(() -> codec.read("null"))).isEqualTo(ErrorCode.E30509);
        assertThat(codeOf(() -> codec.read(VALID.replace("sortNo", "sortno"))))
            .isEqualTo(ErrorCode.E30509);
    }

    @Test
    @DisplayName("语义非法在读取时即被拦下，写出 null 也被拦下")
    void 语义校验() {
        assertThat(codeOf(() -> codec.read(VALID.replace("\"schemaVersion\":1",
            "\"schemaVersion\":2")))).isEqualTo(ErrorCode.E30509);
        assertThat(codeOf(() -> codec.read("{\"schemaVersion\":1,\"tasks\":[]}")))
            .isEqualTo(ErrorCode.E30509);
        assertThat(codeOf(() -> codec.write(null))).isEqualTo(ErrorCode.E30509);

        TemplateStructure broken = codec.read(VALID);
        broken.schemaVersion = 9;
        assertThat(codeOf(() -> codec.write(broken))).isEqualTo(ErrorCode.E30509);
    }

    @Test
    @DisplayName("空依赖序列化为空数组而非 null")
    void 空依赖输出空数组() {
        TemplateStructure s = codec.read(VALID);
        s.dependencies = new ArrayList<>(List.of());
        assertThat(codec.write(s)).contains("\"dependencies\":[]");
    }
}
