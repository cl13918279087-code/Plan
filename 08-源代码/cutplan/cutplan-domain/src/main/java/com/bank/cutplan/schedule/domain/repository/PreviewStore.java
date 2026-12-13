package com.bank.cutplan.schedule.domain.repository;

import com.bank.cutplan.schedule.domain.model.SchedulePreview;
import java.time.Duration;
import java.util.Optional;

/**
 * 预览令牌存储端口（T-S2-09）。
 *
 * <p>为什么预览结果不放前端回传（设计 §5.6.1）：5000 任务的变更集可能有上千项，
 * 回传体积大且可被篡改；放服务端还能天然实现「5 分钟未确认自动失效」。
 *
 * <p>「取即删」是这里的硬语义：{@link #take} 取出后令牌立即失效，
 * 同一个令牌不能被提交两次。防重放靠应用层自觉是不够的——令牌一旦被日志、
 * 链路追踪或浏览器历史带出去，就可能被重放。删除动作必须与读取原子完成。
 *
 * <p>{@code scope} 是用途前缀（如 {@code preview:{planId}}、{@code undo:{planId}}）：
 * 撤销预览与重算预览是两种东西，混在同一命名空间里会互相顶掉令牌。
 */
public interface PreviewStore {

    /**
     * 写入预览并设置过期时间。
     *
     * @param scope  用途前缀，含计划维度
     * @param token  令牌
     * @param ttl    有效期；到期后令牌自动失效
     */
    void put(String scope, String token, SchedulePreview preview, Duration ttl);

    /**
     * 取出并立即失效。
     *
     * @return 令牌不存在或已过期时返回空
     */
    Optional<SchedulePreview> take(String scope, String token);

    /** 只读查看，不影响令牌有效期。 */
    Optional<SchedulePreview> peek(String scope, String token);
}
