package com.bank.cutplan.formula.domain.repository;

import com.bank.cutplan.formula.domain.model.FormulaColumn;
import java.util.List;

/**
 * 公式列配置仓储端口（T-S5-02）。
 *
 * <p>只提供"整计划读写"：公式列是有顺序、有列间引用、有数量概念的整体配置。
 * 逐列增删改会把中间态暴露给环检测——存到第 3 列时可能暂时成环，第 5 列又解开；
 * 整表替换在一个事务里完成，配置永远自洽。
 *
 * <p>替换用软删 + 插入而不是物理删除：{@code audit_log} 与导出模板可能还引用旧列，
 * 物理删除会让历史导出记录里的列名再也解析不出来。
 */
public interface FormulaColumnRepository {

    /** 取某计划全部公式列（未删除），按 {@code sort_no} 升序。 */
    List<FormulaColumn> findFormulaColumns(long planId);

    /**
     * 整表替换某计划的公式列。
     *
     * <p>实现负责：旧列软删、新列插入、{@code sort_no} 按列表下标重排、
     * 表达式变化时 {@code formula_version} 自增（同键同表达式则沿用旧版本号，
     * 否则"什么都没改"也会让所有缓存失效）。
     *
     * @param planId     计划
     * @param columns    新配置，{@code id}/{@code sortNo}/{@code formulaVersion} 由实现决定
     * @param operatorId 操作人
     * @return 落库后的配置
     */
    List<FormulaColumn> replaceFormulaColumns(long planId, List<FormulaColumn> columns,
                                              long operatorId);
}