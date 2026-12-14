package com.bank.cutplan.infrastructure.patrol.persistence;

import java.util.List;

/**
 * 巡检取数（T-S4-08）。
 *
 * <p>单开一个映射接口而不是往 {@code TaskMapper} 上挂：巡检是只读的全库扫描，
 * 与任务写路径的列集、索引、调用频率都不同，混在一起会让写路径的 SELECT 列表
 * 越来越大，也让「谁在读全表」变得难以审计。
 */
public interface PatrolMapper {

    /** 全部未删除计划下的未删除任务结构行，按计划、主键排序，便于边读边分组。 */
    List<StructureRow> findAllStructures();

    /** 出现多次的任务编号。 */
    List<String> findDuplicatedTaskIds();

    /** 结构行载体：只取校验需要的列。 */
    class StructureRow {
        public Long planId;
        public Long id;
        public String taskId;
        public Long parentId;
        public String wbsCode;
        public Integer sortNo;
        public Integer level;
    }
}