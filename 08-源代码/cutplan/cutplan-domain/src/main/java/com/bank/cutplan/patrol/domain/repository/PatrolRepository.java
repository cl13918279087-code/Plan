package com.bank.cutplan.patrol.domain.repository;

import com.bank.cutplan.patrol.domain.model.PlanTaskStructure;
import java.util.List;

/**
 * 巡检取数端口（T-S4-08）。
 *
 * <p>刻意只给「全量结构行」和「重复编号」两个粗粒度查询：巡检是每日全库扫描，
 * 按条件拼查询的收益不高，反而容易在生产上退化成逐计划循环查询。
 */
public interface PatrolRepository {

    /** 全部未删除计划的任务结构行（含 planId，调用方按计划分组）。 */
    List<PlanTaskStructure> loadAllStructures();

    /** 出现多次的任务编号（已删除的行不参与比对）。 */
    List<String> findDuplicatedTaskIds();
}