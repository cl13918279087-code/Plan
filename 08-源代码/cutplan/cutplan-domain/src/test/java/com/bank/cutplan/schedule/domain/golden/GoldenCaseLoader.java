package com.bank.cutplan.schedule.domain.golden;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;

/**
 * 黄金用例加载器（T-S2-13）。
 *
 * <p>用例是 JSON 文件，放在 classpath 的 {@code golden/} 下。签字的对象是数据文件，
 * 不是一段 Java：规则改动时先改数据再跑，期望值与实际值一眼可比。
 *
 * <p>加载失败一律抛异常，不返回空：黄金用例集少了一条，等于门禁形同虚设，
 * 而「悄悄少测一条」是最难发现的失败方式。
 */
public final class GoldenCaseLoader {

    /** classpath 下黄金用例的目录。 */
    public static final String DIRECTORY = "golden/";

    private static final ObjectMapper MAPPER = JsonMapper.builder()
        .addModule(new JavaTimeModule())
        .build();

    private GoldenCaseLoader() {
    }

    /** 读取一条用例。 */
    public static GoldenCase load(String caseId) {
        String path = DIRECTORY + caseId + ".json";
        try (InputStream in = GoldenCaseLoader.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("黄金用例文件不存在：" + path);
            }
            return MAPPER.readValue(in, GoldenCase.class);
        } catch (IOException e) {
            throw new UncheckedIOException("黄金用例读取失败：" + path, e);
        }
    }

    /** 按给定顺序读取多条用例。 */
    public static List<GoldenCase> loadAll(List<String> caseIds) {
        return caseIds.stream().map(GoldenCaseLoader::load).toList();
    }
}
