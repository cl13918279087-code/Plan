/**
 * 应用层。
 *
 * <p>用例编排、事务边界、端口（仓储接口在此声明，实现放 infrastructure）。
 * <p>约束：@Transactional 只能出现在本层（L6）；不得依赖 infrastructure（L3）。
 */
package com.bank.cutplan.application;
