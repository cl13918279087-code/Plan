package com.bank.cutplan.shared.audit;

/**
 * 审计的技术上下文（T-S4-07）。
 *
 * <p>审计记录里有一部分信息不是业务语义，而是「这条记录是在什么环境下产生的」：
 * 哪个请求（traceId）、哪个来源地址（operatorIp）。这类信息业务代码拿不到
 * （业务方法里没有 HttpServletRequest），硬塞进业务参数会让每个用例都多两个无用参数，
 * 所以做成端口由外层注入。
 *
 * <p>放在 shared（与 domain 同层）而不是 infrastructure：审计仓储在基础设施层，
 * 但它只认这个接口，具体怎么取由适配层决定。
 */
public interface AuditContext {

    /**
     * 当前请求的 traceId；不在请求上下文中（例如定时任务）时返回 null。
     */
    String traceId();

    /**
     * 当前请求的来源 IP；不在请求上下文中时返回 null。
     *
     * <p>取值必须是被数据库 {@code inet} 列接受的形式，非法值要返回 null 而不是原样返回，
     * 否则一条审计记录写不进去，整笔业务跟着回滚。
     */
    String operatorIp();
}
