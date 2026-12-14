package com.bank.cutplan.application.io;

import com.bank.cutplan.io.domain.model.ExportJob;
import com.bank.cutplan.io.domain.model.ExportRequest;
import com.bank.cutplan.io.domain.repository.ExportJobRepository;
import com.bank.cutplan.io.domain.repository.ObjectStorage;
import com.bank.cutplan.io.domain.repository.PlanExporter;
import com.bank.cutplan.messaging.domain.MessagePayloadEncoder;
import com.bank.cutplan.messaging.domain.repository.MessageTable;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.springframework.transaction.annotation.Transactional;

/**
 * 异步导出（T-S4-03，设计 §5.9.2 步骤 6 与 A-15/A-16）。
 *
 * <p>导出是重活，放在请求里做会把连接池占满、网关超时，所以拆成三段：
 * <ol>
 *   <li>{@link #start}：建任务 + <b>同事务</b>写一条出箱消息（业务事务里不能直接调外部，
 *       否则「任务建了但消息丢了」就再也无人认领）；</li>
 *   <li>后台 worker 消费消息 → {@link #begin} 置渲染中 → 渲染 → {@link #complete}
 *       或 {@link #fail}；</li>
 *   <li>{@link #status} 供前端查进度。</li>
 * </ol>
 *
 * <p>渲染刻意不放在事务里：10 万行 Excel 要几十秒，一个长事务会把连接占着，
 * 而这段时间里连接本来可以给别的业务用。状态推进分成三个短事务，
 * 崩溃时最多留下一个 RENDERING 的任务，由人工或巡检重新触发。
 */
public class ExportService {

    /** 出箱消息的主题。 */
    public static final String TOPIC = "EXPORT_REQUESTED";

    private final ExportJobRepository jobRepository;
    private final MessageTable messageTable;
    private final MessagePayloadEncoder payloadEncoder;
    private final PlanExporter planExporter;
    private final ObjectStorage objectStorage;

    public ExportService(ExportJobRepository jobRepository, MessageTable messageTable,
                          MessagePayloadEncoder payloadEncoder, PlanExporter planExporter,
                          ObjectStorage objectStorage) {
        this.jobRepository = jobRepository;
        this.messageTable = messageTable;
        this.payloadEncoder = payloadEncoder;
        this.planExporter = planExporter;
        this.objectStorage = objectStorage;
    }

    /**
     * 发起导出。
     *
     * @param planId     计划
     * @param templateId 模板；null 表示系统默认模板
     * @param operatorId 发起人
     * @return 建好的任务
     */
    @Transactional
    public ExportJob start(long planId, Long templateId, long operatorId) {
        ExportJob job = jobRepository.save(ExportJob.create(planId, templateId, operatorId));
        ExportRequest request = new ExportRequest(job.id(), planId, templateId);
        messageTable.enqueue(TOPIC, payloadEncoder.encode(request));
        return job;
    }

    /** 查进度。 */
    public ExportJob status(long jobId) {
        return jobRepository.findById(jobId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30609, String.valueOf(jobId)));
    }

    /**
     * 取下载地址；还没导出完时返回 null。
     *
     * <p>下载地址由用例层给：控制器不能直接碰对象存储（那是基础设施的事）。
     */
    public String downloadUrl(long jobId) {
        ExportJob job = status(jobId);
        if (job.fileToken() == null) {
            return null;
        }
        return objectStorage.downloadUrl(job.fileToken());
    }

    /** 置为渲染中。 */
    @Transactional
    public void begin(long jobId) {
        ExportJob job = require(jobId);
        jobRepository.save(job.start());
    }

    /** 渲染完成，回写文件令牌与行数。 */
    @Transactional
    public void complete(long jobId, String fileToken, int totalRows) {
        ExportJob job = require(jobId);
        jobRepository.save(job.succeed(fileToken, totalRows));
    }

    /** 渲染失败，回写失败原因。 */
    @Transactional
    public void fail(long jobId, String message) {
        ExportJob job = require(jobId);
        jobRepository.save(job.fail(message));
    }

    /**
     * 实际渲染（不在事务里）。
     *
     * @param planId     计划
     * @param templateId 模板
     * @return 导出结果
     */
    public PlanExporter.ExportResult render(long planId, Long templateId) {
        return planExporter.export(planId, templateId);
    }

    private ExportJob require(long jobId) {
        return jobRepository.findById(jobId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30609, String.valueOf(jobId)));
    }
}
