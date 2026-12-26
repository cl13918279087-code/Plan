package com.bank.cutplan.meta.domain.repository;

import com.bank.cutplan.meta.domain.model.CustomField;
import java.util.List;
import java.util.Optional;

/**
 * 自定义字段定义仓储（需求 4.19.2，S-18b）。
 *
 * <p>只暴露「按计划读」「按主键读」「插入」「软删」四个动作：字段定义一旦被任务值引用，
 * 改名/改类型就会让存量值变成脏数据，这类修改必须先有引用检查（S-18c 的 E30507），
 * 所以本端口刻意不给 {@code update}——加分片的通用保存接口等于把引用检查绕开。
 *
 * <p>读取只返回**手工录入**的四类（TEXT/NUMBER/DATE/ENUM）。FORMULA 由公式列模型管理，
 * SELECT/DURATION 是二期存量类型（语义未定，见切片文档 §四）。
 */
public interface CustomFieldRepository {

    /** 按主键取一行未删字段。 */
    Optional<CustomField> findById(long id);

    /** 按「计划 + 列键」取未删字段；同计划下唯一。 */
    Optional<CustomField> findByPlanAndKey(long planId, String fieldKey);

    /** 某计划的全部未删手工字段，按 {@code sort_no}、{@code id} 升序。 */
    List<CustomField> listByPlan(long planId);

    /**
     * 插入一行字段定义并回填自增主键。
     *
     * @param field     待插入定义（{@code planId} 必须非空：本片只落计划级定义）
     * @param operatorId 创建人，写入 {@code created_by}/{@code updated_by}
     * @return 带 {@code id} 的定义
     */
    CustomField insert(CustomField field, long operatorId);

    /**
     * 软删（写 {@code deleted_at}），保留历史值引用与非空审计列。
     *
     * @return 受影响行数；0 表示已被删除或不存在
     */
    int softDelete(long id, long operatorId);
}