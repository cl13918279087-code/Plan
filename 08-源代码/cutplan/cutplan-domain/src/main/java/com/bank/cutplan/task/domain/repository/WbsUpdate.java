package com.bank.cutplan.task.domain.repository;

import com.bank.cutplan.task.domain.model.WbsCode;
import java.util.List;

/**
 * 一批 WBS 位置更新。批量落库时不递增 version——WBS 是派生位置，
 * 不是用户意图，递增会让前端的乐观锁无谓失效、弹出大量假冲突。
 *
 * @param taskPk  任务物理主键
 * @param wbsCode 新的物化路径
 * @param sortNo  新的同级序号
 */
public record WbsUpdate(Long taskPk, WbsCode wbsCode, int sortNo) {
}