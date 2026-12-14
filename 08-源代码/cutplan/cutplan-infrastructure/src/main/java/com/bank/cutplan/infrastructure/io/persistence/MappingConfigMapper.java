package com.bank.cutplan.infrastructure.io.persistence;

import com.bank.cutplan.io.domain.model.MappingConfig;
import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.fasterxml.jackson.core.type.TypeReference;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;

/**
 * 字段映射配置持久化（T-S4-01）。
 *
 * <p>{@code mapping_json} 是 jsonb 列：写入显式 CAST，读取用 {@code ::text}。
 * 存的是数组 {@code [{cell:"C5", field:"task_id", type:"TEXT"}]}，
 * 顺序即导出时的列顺序。
 */
@Mapper
public interface MappingConfigMapper {

    String COLUMNS = "id, template_id, template_fingerprint, mapping_json, created_at, created_by";

    @Insert("INSERT INTO io_mapping_config (template_id, template_fingerprint, mapping_json,"
        + " created_at, created_by) VALUES (#{row.templateId}, #{row.templateFingerprint},"
        + " CAST(#{row.mappingJson} AS jsonb), #{row.createdAt}, #{row.createdBy})")
    @Options(useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insert(@Param("row") MappingConfigRow row);

    @Select("SELECT " + COLUMNS + " FROM io_mapping_config WHERE template_id = #{templateId}"
        + " ORDER BY created_at DESC, id DESC")
    @Results({
        @Result(column = "id", property = "id"),
        @Result(column = "template_id", property = "templateId"),
        @Result(column = "template_fingerprint", property = "templateFingerprint"),
        @Result(column = "mapping_json", property = "mappingJson"),
        @Result(column = "created_at", property = "createdAt"),
        @Result(column = "created_by", property = "createdBy")
    })
    List<MappingConfigRow> findByTemplate(@Param("templateId") long templateId);

    @Select("SELECT " + COLUMNS + " FROM io_mapping_config WHERE template_id = #{templateId}"
        + " AND template_fingerprint = #{fingerprint} ORDER BY created_at DESC, id DESC LIMIT 1")
    @Results({
        @Result(column = "id", property = "id"),
        @Result(column = "template_id", property = "templateId"),
        @Result(column = "template_fingerprint", property = "templateFingerprint"),
        @Result(column = "mapping_json", property = "mappingJson"),
        @Result(column = "created_at", property = "createdAt"),
        @Result(column = "created_by", property = "createdBy")
    })
    MappingConfigRow findByTemplateAndFingerprint(@Param("templateId") long templateId,
                                                  @Param("fingerprint") String fingerprint);

    /** 行载体：与 {@code io_mapping_config} 列一一对应。 */
    class MappingConfigRow {
        public Long id;
        public Long templateId;
        public String templateFingerprint;
        public String mappingJson;
        public OffsetDateTime createdAt;
        public Long createdBy;

        public static MappingConfigRow of(MappingConfig config) {
            MappingConfigRow row = new MappingConfigRow();
            row.id = config.id();
            row.templateId = config.templateId();
            row.templateFingerprint = config.templateFingerprint();
            row.mappingJson = writeJson(config.cells());
            row.createdAt = config.createdAt() == null
                ? null : config.createdAt().atOffset(ZoneOffset.UTC);
            row.createdBy = config.createdBy();
            return row;
        }

        public MappingConfig toDomain() {
            return MappingConfig.restore(id, templateId == null ? 0L : templateId,
                templateFingerprint, readJson(mappingJson),
                createdAt == null ? null : createdAt.toInstant(),
                createdBy == null ? 0L : createdBy);
        }

        private static String writeJson(List<MappingConfig.CellMapping> cells) {
            try {
                return InfrastructureJson.mapper().writeValueAsString(cells);
            } catch (Exception e) {
                throw new IllegalStateException("字段映射序列化失败", e);
            }
        }

        private static List<MappingConfig.CellMapping> readJson(String json) {
            if (json == null || json.isBlank()) {
                return List.of();
            }
            try {
                return InfrastructureJson.mapper().readValue(json,
                    new TypeReference<List<MappingConfig.CellMapping>>() {
                    });
            } catch (Exception e) {
                throw new IllegalStateException("字段映射反序列化失败", e);
            }
        }

        /** 供测试用：把领域里的单元格映射转成 JSON 文本。 */
        public static String cellsToJson(List<MappingConfig.CellMapping> cells) {
            return writeJson(cells);
        }

        /** 供测试用：把 JSON 文本转回单元格映射。 */
        public static List<MappingConfig.CellMapping> cellsFromJson(String json) {
            return readJson(json);
        }
    }
}
