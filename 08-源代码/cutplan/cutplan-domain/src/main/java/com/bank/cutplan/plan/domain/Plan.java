package com.bank.cutplan.plan.domain;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.util.Objects;

/**
 * 计划聚合根：一个投产批次的割接计划整体。
 *
 * <p>它管三件别处管不了的事：
 * <ol>
 *   <li>生命周期状态（DRAFT/REVIEW/APPROVED/ARCHIVED），拦住"已批复计划被偷偷改"</li>
 *   <li>plan_version —— 依赖图缓存的失效键，依赖一变动它就自增</li>
 *   <li>割接总窗口 —— 所有任务排程的硬边界</li>
 * </ol>
 *
 * <p>成员权限不做成 {@code Plan} 的字段：成员是独立聚合（可能几十人），
 * 挂进同一个聚合会导致每次判权限都要把整张成员表载入内存。
 */
public class Plan {

    private Long id;
    private String planCode;
    private String planName;
    private String batchNo;
    private TimeRange cutoverWindow;
    private Long calendarId;
    private PlanStatus status;
    private long planVersion;
    private String remark;
    private java.time.Instant deletedAt;

    protected Plan() {
        this.status = PlanStatus.DRAFT;
        this.planVersion = 0L;
    }

    public static Plan create(String code, String name, String batchNo,
                             TimeRange cutoverWindow, Long calendarId) {
        Plan p = new Plan();
        p.changeCode(code);
        p.rename(name);
        p.changeBatch(batchNo);
        p.changeCutoverWindow(cutoverWindow);
        p.changeCalendar(calendarId);
        return p;
    }

    public void changeCode(String code) {
        if (code == null || !code.matches("[A-Za-z0-9_-]{1,32}")) {
            throw new BusinessException(ErrorCode.E10001, "计划编码只能含字母数字下划线短横，最长 32");
        }
        this.planCode = code;
    }

    public void rename(String name) {
        if (name == null || name.isBlank()) {
            throw new BusinessException(ErrorCode.E10001, "计划名称不能为空");
        }
        if (name.length() > 200) {
            throw new BusinessException(ErrorCode.E10001, "计划名称不能超过 200 字");
        }
        this.planName = name.trim();
    }

    public void changeBatch(String batchNo) {
        if (batchNo == null || batchNo.isBlank()) {
            throw new BusinessException(ErrorCode.E10001, "投产批次不能为空");
        }
        // 上限 32 = plan.batch_no varchar(32)（S-90）：领域不拦就会在插入时被库拒成
        // DataIntegrityViolationException（500），调用方拿不到「批次太长」这条可读的原因。
        // 先 trim 再比长度：首尾空格不落库，不该占列宽。
        String trimmed = batchNo.trim();
        if (trimmed.length() > 32) {
            throw new BusinessException(ErrorCode.E10001, "投产批次不能超过 32 字");
        }
        this.batchNo = trimmed;
    }

    public void changeCutoverWindow(TimeRange window) {
        if (window == null) {
            throw new BusinessException(ErrorCode.E20003);
        }
        this.cutoverWindow = window;
    }

    public void changeCalendar(Long calendarId) {
        if (calendarId == null) {
            throw new BusinessException(ErrorCode.E20004);
        }
        this.calendarId = calendarId;
    }

    public void changeRemark(String remark) {
        if (remark != null && remark.length() > 1000) {
            throw new BusinessException(ErrorCode.E10001, "备注不能超过 1000 字");
        }
        this.remark = remark;
    }

    /**
     * 状态推进。只允许沿 DRAFT → REVIEW → APPROVED → ARCHIVED 前进，不允许倒退。
     *
     * <p>为什么不允许倒退：退回 DRAFT 就等于重新打开结构编辑，
     * 而基于 APPROVED 版本做过的基线快照就失去了对照意义。
     * 确需重做，正确做法是新建一个计划版本，而不是把旧的退回去。
     */
    public void advanceTo(PlanStatus target) {
        Objects.requireNonNull(target, "target");
        if (target.ordinal() != this.status.ordinal() + 1) {
            throw new BusinessException(ErrorCode.E20001, this.status.name());
        }
        this.status = target;
    }

    /**
     * 结构性变更（增删任务、改依赖、改日历）的统一闸门。
     *
     * <p>ARCHIVED 与 APPROVED 一律拒绝；后者需先撤销基线（DD-6）。
     */
    public void ensureStructuralChangeAllowed() {
        if (isDeleted()) {
            throw new BusinessException(ErrorCode.E20002);
        }
        if (!status.allowsStructuralChange()) {
            throw new BusinessException(ErrorCode.E30212);
        }
    }

    /**
     * 依赖图变更后自增版本号。缓存键、并发协商、变更集归属都依赖它单调递增，
     * 所以只能通过本方法改，不允许外部直接写。
     */
    public void bumpVersion() {
        this.planVersion++;
    }

    public void markDeleted() {
        this.deletedAt = ClockSupport.instant();
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    public Long id() {
        return id;
    }

    public String planCode() {
        return planCode;
    }

    public String planName() {
        return planName;
    }

    public String batchNo() {
        return batchNo;
    }

    public TimeRange cutoverWindow() {
        return cutoverWindow;
    }

    public Long calendarId() {
        return calendarId;
    }

    public PlanStatus status() {
        return status;
    }

    public long planVersion() {
        return planVersion;
    }

    public String remark() {
        return remark;
    }

    public void restoreIdentity(Long id, PlanStatus status, long planVersion) {
        this.id = id;
        this.status = status;
        this.planVersion = planVersion;
    }
}