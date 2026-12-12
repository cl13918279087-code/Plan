/**
 * Web 适配层。
 *
 * <p>REST 控制器、全局异常处理、traceId 过滤器、响应体包装。
 * <p>约束：不得直接依赖 infrastructure 的仓储实现（L4），必须经 application 用例。
 */
package com.bank.cutplan.adapter.web;
