package com.bank.cutplan.infrastructure.plan.persistence;

import com.bank.cutplan.plan.domain.TemplateStructure;
import com.bank.cutplan.plan.domain.TemplateStructureCodec;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

/**
 * 模板骨架 JSON 编解码（S-20b，基础设施层）。
 *
 * <p>未知字段直接失败：骨架字段拼错（如 sortno）若被静默忽略，套用出的计划会悄悄缺一块。
 * 输出省略 null 字段，保持快照紧凑且键序稳定。
 */
@Component
public class JacksonTemplateStructureCodec implements TemplateStructureCodec {

    private final ObjectMapper mapper = new ObjectMapper()
        .setSerializationInclusion(JsonInclude.Include.NON_NULL)
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);

    @Override
    public String write(TemplateStructure structure) {
        if (structure == null) {
            throw new BusinessException(ErrorCode.E30509, "模板骨架不能为空");
        }
        structure.validate();
        try {
            return mapper.writeValueAsString(structure);
        } catch (JsonProcessingException e) {
            throw new BusinessException(ErrorCode.E30509, "模板骨架无法序列化");
        }
    }

    @Override
    public TemplateStructure read(String json) {
        if (json == null || json.isBlank()) {
            throw new BusinessException(ErrorCode.E30509, "模板骨架不能为空");
        }
        TemplateStructure structure;
        try {
            structure = mapper.readValue(json, TemplateStructure.class);
        } catch (JsonProcessingException e) {
            throw new BusinessException(ErrorCode.E30509, "模板骨架不是合法 JSON");
        }
        if (structure == null) {
            throw new BusinessException(ErrorCode.E30509, "模板骨架不能为空");
        }
        structure.validate();
        return structure;
    }
}
