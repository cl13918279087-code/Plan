package com.bank.cutplan.plan.domain;

/**
 * 模板骨架的文本编解码端口（S-20b）。
 *
 * <p>领域层不依赖 JSON 框架（`cutplan-domain` 的 Jackson 只在测试期），
 * 而模板 {@code structure} 列是 jsonb、接口也要收发 JSON，所以把编解码放在端口后面，
 * 由基础设施层用 Jackson 实现。{@link TemplateStructure} 只保留结构不变式，
 * 两侧（写出前 / 读入后）都必须调 {@code validate()}，实现类不得跳过。
 */
public interface TemplateStructureCodec {

    /** 序列化（实现类须先校验或要求调用方已校验）。 */
    String write(TemplateStructure structure);

    /** 反序列化并校验；语法错误须翻译成 {@code E30509}，不得漏出框架异常。 */
    TemplateStructure read(String json);
}