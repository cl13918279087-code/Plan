package com.bank.cutplan.adapter.job;

import com.bank.cutplan.application.io.ExportService;
import com.bank.cutplan.io.domain.model.ExportRequest;
import com.bank.cutplan.io.domain.repository.PlanExporter;
import com.bank.cutplan.messaging.domain.MessageHandler;
import com.bank.cutplan.messaging.domain.MessagePayloadDecoder;
import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 导出任务执行器（T-S4-03）。
 *
 * <p>由出箱投递（每 2 秒一轮）触发，不自己扫表：
 * 消息在业务事务里就写好了，任务不会因为进程重启而丢。
 *
 * <p>失败要记进任务状态再抛出：出箱靠抛异常触发退避重试，
 * 而「用户能看到的失败原因」只有任务状态表里有。
 */
@Component
public class ExportJobWorker implements MessageHandler {

    private static final Logger log = LoggerFactory.getLogger(ExportJobWorker.class);

    private final ExportService exportService;
    private final MessagePayloadDecoder payloadDecoder;

    public ExportJobWorker(ExportService exportService, MessagePayloadDecoder payloadDecoder) {
        this.exportService = exportService;
        this.payloadDecoder = payloadDecoder;
    }

    @Override
    public String topic() {
        return ExportService.TOPIC;
    }

    @Override
    public void handle(OutboxMessage message) {
        ExportRequest request = payloadDecoder.decode(message.payload(), ExportRequest.class);
        if (!exportService.begin(request.jobId())) {
            // 出箱至少一次：已成功的任务被重复投递时不能再渲染（R-04/R-06）
            log.info("导出已成功，本次投递作废: jobId={}", request.jobId());
            return;
        }
        try {
            PlanExporter.ExportResult result =
                exportService.render(request.planId(), request.templateId());
            exportService.complete(request.jobId(), result.fileToken(), result.totalRows());
            log.info("导出完成: jobId={} planId={} rows={}",
                request.jobId(), request.planId(), result.totalRows());
        } catch (RuntimeException ex) {
            exportService.fail(request.jobId(), ex.getMessage());
            log.error("导出失败: jobId={} planId={}", request.jobId(), request.planId(), ex);
            // 抛出去让出箱退避重试；任务状态里已经记了失败原因，用户看得到
            throw ex;
        }
    }
}
