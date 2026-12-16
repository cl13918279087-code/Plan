package com.bank.cutplan.application.io;

import com.bank.cutplan.io.domain.model.ExportJob;
import com.bank.cutplan.io.domain.model.ExportRequest;
import com.bank.cutplan.io.domain.repository.ExportJobRepository;
import com.bank.cutplan.io.domain.repository.ObjectStorage;
import com.bank.cutplan.io.domain.repository.PlanExporter;
import com.bank.cutplan.messaging.domain.MessagePayloadEncoder;
import com.bank.cutplan.messaging.domain.repository.MessageTable;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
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
 *   <li>后台 worker 消费消息 → {@link #begin} 置渲染中（已成功的重复投递直接作废）
 *       → 渲染 → {@link #complete} 或 {@link #fail}；</li>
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
    private final PlanMemberRepository memberRepository;

    public ExportService(ExportJobRepository jobRepository, MessageTable messageTable,
                          MessagePayloadEncoder payloadEncoder, PlanExporter planExporter,
                          ObjectStorage objectStorage, PlanMemberRepository memberRepository) {
        this.jobRepository = jobRepository;
        this.messageTable = messageTable;
        this.payloadEncoder = payloadEncoder;
        this.planExporter = planExporter;
        this.objectStorage = objectStorage;
        this.memberRepository = memberRepository;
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
     * 带调用人的查进度（T-S5-05）。
     *
     * <p>{@code status(jobId)} 是内部用途（worker 推进状态）；对外查进度必须走这个，
     * 否则拿到一个 jobId 就能看到别人计划的导出状态与下载地址（IDOR）。
     *
     * @param jobId    任务 id
     * @param operator 调用人
     * @return 任务
     */
    public ExportJob statusFor(long jobId, long operator) {
        ExportJob job = status(jobId);
        if (!canDownload(job, operator)) {
            throw new BusinessException(ErrorCode.E10003, "查看");
        }
        return job;
    }

    /**
     * 取下载地址；还没导出完时返回 null。
     *
     * <p>T-S5-05 起不再把对象存储的物理地址（{@code file:///...} 或 MinIO 的预签名地址）交给前端：
     * 物理地址既泄露服务器目录结构，也绕过了应用侧的鉴权——拿到 URL 的人不需要任何身份就能下载。
     * 改成给一个应用内相对地址，下载时由 {@link #downloadContent} 校验调用者身份后再吐字节。
     */
    public String downloadUrl(long jobId) {
        ExportJob job = status(jobId);
        if (job.fileToken() == null) {
            return null;
        }
        return "/api/v1/exports/" + jobId + "/download";
    }

    /**
     * 取导出文件内容（鉴权下载用）。
     *
     * <p>只允许导出任务发起人本人或该计划的成员下载：导出内容包含整份计划，
     * 让它凭 jobId 就能拉走，等于把计划级授权绕开。
     *
     * @param jobId    导出任务 id
     * @param operator 下载人
     * @return 文件字节
     */
    public byte[] downloadContent(long jobId, long operator) {
        ExportJob job = status(jobId);
        if (!canDownload(job, operator)) {
            throw new BusinessException(ErrorCode.E10003, "查看");
        }
        if (job.fileToken() == null) {
            throw new BusinessException(ErrorCode.E30609, String.valueOf(jobId));
        }
        return objectStorage.get(job.fileToken());
    }

    /** 发起人本人，或该计划的成员，才可下载。 */
    private boolean canDownload(ExportJob job, long operator) {
        if (operator <= 0) {
            return false;
        }
        return job.created().by() == operator
            || memberRepository.findRole(job.planId(), operator).isPresent();
    }

    /**
     * 置为渲染中；任务已经成功过就跳过。
     *
     * <p>出箱是至少一次投递：消息被重复认领（或 worker 崩在「渲染完但没回写」之间）
     * 时会第二次进来。对已成功的任务再渲染一遍既浪费几十秒，也会把 {@code fileToken}
     * 覆盖成新文件——前端正拿着旧地址下载就会 404。所以这里把「要不要渲染」的判定
     * 收进应用层，worker 只按返回值办事。
     *
     * @param jobId 任务 id
     * @return true 表示需要渲染；false 表示已成功、本次投递作废
     */
    @Transactional
    public boolean begin(long jobId) {
        ExportJob job = require(jobId);
        if (job.isSucceeded()) {
            return false;
        }
        jobRepository.save(job.start());
        return true;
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
