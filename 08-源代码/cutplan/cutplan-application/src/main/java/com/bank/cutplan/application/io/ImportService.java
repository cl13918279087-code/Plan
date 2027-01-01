package com.bank.cutplan.application.io;

import com.bank.cutplan.io.domain.model.ImportDiff;
import com.bank.cutplan.io.domain.model.ImportHeaders;
import com.bank.cutplan.io.domain.model.ImportJob;
import com.bank.cutplan.io.domain.model.ImportRow;
import com.bank.cutplan.io.domain.model.ImportRowError;
import com.bank.cutplan.io.domain.model.ImportStrategy;
import com.bank.cutplan.io.domain.model.ImportValueConverter;
import com.bank.cutplan.io.domain.repository.ImportFileReader;
import com.bank.cutplan.io.domain.repository.ObjectStorage;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanRole;
import com.bank.cutplan.schedule.domain.model.ChangeItem;
import com.bank.cutplan.schedule.domain.model.ChangeSet;
import com.bank.cutplan.schedule.domain.repository.BaselineSnapshotWriter;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditAction;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TaskStatus;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import com.bank.cutplan.task.domain.service.WbsOrchestrator;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.transaction.annotation.Transactional;

/**
 * 导入用例（T-S4-04 解析 + T-S4-05 差异与应用，设计 §5.9.3）。
 *
 * <p>三段式：<b>解析 → 差异预览 → 应用</b>。中间的差异令牌是关键：
 * 用户点「应用」时写下去的，必须是他点确认时看到的那一份，
 * 而不是临应用前重新算出来的另一份——后者可能与用户看到的不同，
 * 那句「我确认过了」就名不副实。
 *
 * <p>三种覆盖策略的差别只在「对同一份差异怎么处理」：
 * <ul>
 *   <li>{@link ImportStrategy#SKIP}：只插入新行，已有编号一律跳过；</li>
 *   <li>{@link ImportStrategy#UPDATE}：更新已有编号的<b>非空</b>字段，空单元格不覆盖；</li>
 *   <li>{@link ImportStrategy#REPLACE}：以文件为准，文件里没有的任务标记删除。</li>
 * </ul>
 *
 * <p>REPLACE 是高危操作，护栏有三道：
 * <ol>
 *   <li>只有计划负责人（OWNER）能用——业务角色调用返回 E30604；</li>
 *   <li>必须带二次确认标记，否则 E30611；</li>
 *   <li>删除走软删（{@code deleted_at}），不物理删除，数据还能追回来。</li>
 * </ol>
 *
 * <p>应用阶段与手工编辑共用同一套乐观锁与变更集（设计 §5.9.3 步骤 6）：
 * 每次写入都带版本条件，冲突即整批回滚；变更进变更集，撤销能按明细回退。
 */
public class ImportService {

    /** 导入的时区：与导出保持一致（Asia/Shanghai），否则往返一次时间就偏了。 */
    public static final ZoneId IMPORT_ZONE = ZoneId.of("Asia/Shanghai");

    /** 差异预览令牌的用途前缀（含计划维度，避免不同计划的令牌互相顶掉）。 */
    private static final String PREVIEW_SCOPE_PREFIX = "import-diff:";

    /** 预览有效期：与设计 §5.6.1 一致，超时未确认自动失效。 */
    public static final java.time.Duration PREVIEW_TTL = java.time.Duration.ofMinutes(5);

    private final ImportApplyPorts ports;
    private final ImportFileReader fileReader;
    private final ObjectStorage objectStorage;
    private final PreviewStore<ImportDiff> diffStore;
    private final WbsOrchestrator orchestrator;
    private final BaselineSnapshotWriter snapshotWriter;
    private final TaskIdSequenceRepository sequenceRepository;

    public ImportService(ImportApplyPorts ports, ImportFileReader fileReader,
                          ObjectStorage objectStorage, PreviewStore<ImportDiff> diffStore,
                          WbsOrchestrator orchestrator, BaselineSnapshotWriter snapshotWriter,
                          TaskIdSequenceRepository sequenceRepository) {
        this.ports = Objects.requireNonNull(ports);
        this.fileReader = Objects.requireNonNull(fileReader);
        this.objectStorage = Objects.requireNonNull(objectStorage);
        this.diffStore = Objects.requireNonNull(diffStore);
        this.orchestrator = Objects.requireNonNull(orchestrator);
        this.snapshotWriter = Objects.requireNonNull(snapshotWriter);
        this.sequenceRepository = Objects.requireNonNull(sequenceRepository);
    }

    // ==================================================================
    // 第一段：解析
    // ==================================================================

    /**
     * 上传并解析，同时算出差异预览。
     *
     * <p>解析的规矩（全在 {@link #parseRows} 里）：
     * <ul>
     *   <li><b>缺必填列整体拒绝</b>：不逐行报错。缺了关键列，逐行报出来的错误
     *       会让业务方以为「只有几行有问题」，实际上整份文件都用不了。</li>
     *   <li><b>错行不中断</b>：一行类型转不过去只记这一行，其余行照常解析。</li>
     *   <li><b>错误最多收 200 条</b>：坏文件动辄上千行错误，全收会把响应体撑爆。</li>
     * </ul>
     *
     * @param planId     目标计划
     * @param fileName   原始文件名（只用来留痕）
     * @param content    文件内容
     * @param strategy   覆盖策略（必须显式给出）
     * @param operatorId 操作人
     * @return 解析与差异
     */
    public ImportUploadResult uploadAndParse(long planId, String fileName, byte[] content,
                                             ImportStrategy strategy, long operatorId) {
        if (strategy == null) {
            throw new BusinessException(ErrorCode.E30601, "覆盖策略");
        }
        Plan plan = loadPlan(planId);
        String fileToken = store(planId, fileName, content);
        ImportJob job = ports.jobRepository().save(
            ImportJob.create(planId, fileToken, strategy, operatorId));

        ParseOutcome parsed = parse(job, fileToken);
        ImportDiff diff = buildDiff(plan, parsed.rows(), strategy);
        String token = newToken();
        diffStore.put(PREVIEW_SCOPE_PREFIX + planId, token, diff, PREVIEW_TTL);

        ports.jobRepository().save(job.parsed(parsed.rows().size(), parsed.errorCount(),
            parsed.errors(), token));
        return new ImportUploadResult(job.id(), diff, token, parsed.errors().size(),
            parsed.errorCount());
    }

    /**
     * 解析已上传的文件。
     *
     * <p>刻意<b>不加事务</b>：解析失败要把任务置 FAILED，而抛异常会回滚同事务里的
     * 状态更新——那正好把最该留下的「这次导入为什么失败」抹掉。
     *
     * @param job       导入任务
     * @param fileToken 文件令牌
     * @return 解析结果
     */
    private ParseOutcome parse(ImportJob job, String fileToken) {
        ImportJob parsing = ports.jobRepository().save(job.startParsing());
        ImportFileReader.SheetData sheet;
        try {
            sheet = fileReader.read(fileToken);
        } catch (RuntimeException e) {
            // 读都读不出来（非 xlsx / 损坏）时任务不能停在 PARSING——列表里会永远转圈。
            // 置 FAILED 再抛：状态是给人看的「这次导入为什么失败」。
            ports.jobRepository().save(parsing.failed(List.of()));
            throw e;
        }
        List<List<Object>> rows = sheet.rows();

        HeaderMatch header = locateHeader(rows);
        if (!header.missing().isEmpty()) {
            ports.jobRepository().save(parsing.failed(List.of()));
            throw new BusinessException(ErrorCode.E30601,
                header.missing().stream().map(ImportHeaders::displayLabel)
                    .collect(java.util.stream.Collectors.joining("、")));
        }
        return parseRows(rows, header.headerRowIndex(), header.headerMap());
    }

    /**
     * 找表头行。
     *
     * <p>模板前面常有标题行（「XX 投产计划」「2026 年度」），所以要在前几行里挑
     * 「能对上必填列」的那一行。挑不出就是缺必填列，直接整体拒绝。
     */
    private HeaderMatch locateHeader(List<List<Object>> rows) {
        int limit = Math.min(ImportFileReader.SheetData.CANDIDATE_ROWS, rows.size());
        for (int i = 0; i < limit; i++) {
            Map<Integer, String> candidate = ImportHeaders.match(textsOf(rows.get(i)));
            if (ImportHeaders.missingRequired(candidate).isEmpty()) {
                return new HeaderMatch(i, candidate, List.of());
            }
        }
        // 前几行都对不上：按第一行算缺哪些列，报错信息才说得出「缺编号列」这种话
        Map<Integer, String> first = rows.isEmpty() ? Map.of()
            : ImportHeaders.match(textsOf(rows.get(0)));
        return new HeaderMatch(0, first, ImportHeaders.missingRequired(first));
    }

    /** 逐行解析：错行只记错误，不中断。 */
    private ParseOutcome parseRows(List<List<Object>> rows, int headerRowIndex,
                                   Map<Integer, String> headerMap) {
        List<ImportRow> parsedRows = new ArrayList<>();
        List<ImportRowError> errors = new ArrayList<>();
        Set<String> seenTaskIds = new HashSet<>();
        boolean cutOff = false;

        for (int i = headerRowIndex + 1; i < rows.size(); i++) {
            List<Object> cells = rows.get(i);
            if (isBlank(cells)) {
                continue;
            }
            int rowNo = i + 1;
            List<String> rowProblems = new ArrayList<>();
            Map<String, String> values = convertRow(cells, headerMap, rowProblems);
            rowProblems.addAll(checkRow(values, seenTaskIds));

            String problem = rowProblems.isEmpty() ? null : String.join("；", rowProblems);
            parsedRows.add(new ImportRow(rowNo, values.get("task_id"), values, problem));
            if (problem != null) {
                if (errors.size() < ImportParseResultLimits.MAX_ERRORS) {
                    errors.add(new ImportRowError(rowNo, describeProblem(rowProblems), problem));
                } else {
                    cutOff = true;
                }
            }
        }
        return new ParseOutcome(parsedRows, errors, cutOff,
            (int) parsedRows.stream().filter(ImportRow::hasError).count());
    }

    /**
     * 一行的单元格值转成文本；转不动的字段当场记问题，不影响其他字段。
     *
     * <p>转换失败必须进问题列表：值转不动却只置 null，用户看到的是「这行没错，
     * 只是工期空着」——导入后库里就少了一个本来填过的工期，且没有任何提示。
     */
    private Map<String, String> convertRow(List<Object> cells, Map<Integer, String> headerMap,
                                           List<String> problems) {
        Map<String, String> values = new LinkedHashMap<>();
        for (Map.Entry<Integer, String> entry : headerMap.entrySet()) {
            int columnIndex = entry.getKey();
            String field = entry.getValue();
            Object raw = columnIndex < cells.size() ? cells.get(columnIndex) : null;
            try {
                values.put(field,
                    ImportValueConverter.toText(ImportValueConverter.typeOf(field), raw));
            } catch (IllegalArgumentException e) {
                values.put(field, null);
                // 转换失败必须带进问题列表：只置 null 会让这一行看起来「只是没填」
                problems.add(field + "：" + e.getMessage());
            }
        }
        return values;
    }

    /** 一行的必填与重复检查，返回问题描述列表（空列表表示这一行没问题）。 */
    private List<String> checkRow(Map<String, String> values, Set<String> seenTaskIds) {
        List<String> problems = new ArrayList<>();
        String taskId = values.get("task_id");
        if (taskId == null || taskId.isBlank()) {
            problems.add("task_id：编号不能为空");
        } else if (!taskId.matches("\\d{6}")) {
            // 编号是 6 位纯数字的字符串（设计 DD-1）：格式不对的行在解析阶段就拦下，
            // 不要拖到应用阶段抛 E30101——那时用户已经确认过预览了
            problems.add("task_id：编号必须是 6 位数字");
        } else if (!seenTaskIds.add(taskId)) {
            // 文件内编号重复：这与库里有没有重号无关，是文件自己的问题
            problems.add("task_id：编号 " + taskId + " 在文件中重复");
        }
        if (values.get("name") == null || values.get("name").isBlank()) {
            problems.add("name：名称不能为空");
        }
        return problems;
    }

    // ==================================================================
    // 第二段：差异预览
    // ==================================================================

    /**
     * 算差异：文件里的行 vs 库里现有的任务。
     *
     * <p>文件里有库里没有 → 新增；两边都有但字段有别 → 更新；完全一致 → 忽略。
     * REPLACE 策略下还要把「库里有、文件里没有」的任务算作待删除。
     */
    private ImportDiff buildDiff(Plan plan, List<ImportRow> rows, ImportStrategy strategy) {
        long planId = plan.id();
        Map<String, Task> existing = tasksById(planId);
        // 文件内全部编号：父任务可以写在本文件后面的行里，那时它还没入库，
        // 但应用阶段会按依赖顺序排好再建，所以「文件里有」就算合法
        Set<String> fileIds = rows.stream()
            .map(ImportRow::taskId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        List<ImportDiff.DiffItem> creates = new ArrayList<>();
        List<ImportDiff.DiffItem> updates = new ArrayList<>();
        List<ImportDiff.DiffItem> ignores = new ArrayList<>();
        List<ImportRowError> errors = new ArrayList<>();

        for (ImportRow row : rows) {
            if (row.hasError()) {
                if (errors.size() < ImportParseResultLimits.MAX_ERRORS) {
                    errors.add(new ImportRowError(row.rowNo(), "row", row.errorMessage()));
                }
                continue;
            }
            List<ImportRowError> rowErrors = validate(plan, row, existing, fileIds, strategy);
            if (!rowErrors.isEmpty()) {
                // 差异里的错误清单只用于展示与拦截，同样只留前 200 条：
                // 真正的错误总数在任务的 errorCount 里，不受这份清单影响
                for (ImportRowError e : rowErrors) {
                    if (errors.size() < ImportParseResultLimits.MAX_ERRORS) {
                        errors.add(e);
                    }
                }
                continue;
            }
            Task task = existing.get(row.taskId());
            if (task == null) {
                creates.add(new ImportDiff.DiffItem(row.taskId(), null, row.values().get("name"),
                    row.values(), Map.of(), null));
                continue;
            }
            Map<String, String> changes = changedFields(task, row);
            if (changes.isEmpty()) {
                ignores.add(new ImportDiff.DiffItem(row.taskId(), task.id(), task.name(),
                    Map.of(), currentFields(task), task.version()));
            } else if (strategy == ImportStrategy.SKIP) {
                // SKIP：已有编号一律跳过，连字段都不比
                ignores.add(new ImportDiff.DiffItem(row.taskId(), task.id(), task.name(),
                    Map.of(), currentFields(task), task.version()));
            } else {
                updates.add(new ImportDiff.DiffItem(row.taskId(), task.id(), task.name(),
                    changes, currentFields(task), task.version()));
            }
        }

        List<ImportDiff.DiffItem> deletes = new ArrayList<>();
        if (strategy == ImportStrategy.REPLACE) {
            Set<String> inFile = rows.stream()
                .map(ImportRow::taskId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
            for (Task task : existing.values()) {
                if (!inFile.contains(task.taskId().value())) {
                    deletes.add(new ImportDiff.DiffItem(task.taskId().value(), task.id(),
                        task.name(), Map.of(), currentFields(task), task.version()));
                }
            }
        }
        return new ImportDiff(planId, strategy,
            creates, updates, ignores, deletes, errors);
    }

    /**
     * 逐行业务校验（设计 §5.9.3 步骤 4）。
     *
     * <p>校验的是「这行数据能不能落库」，不是「格式对不对」——格式在解析阶段就拦了。
     */
    private List<ImportRowError> validate(Plan plan, ImportRow row, Map<String, Task> existing,
                                          Set<String> fileIds, ImportStrategy strategy) {
        List<ImportRowError> errors = new ArrayList<>();
        errors.addAll(validateDuration(plan, row));
        errors.addAll(validateWindow(plan, row));
        errors.addAll(validateOccupancy(plan, row, existing));
        errors.addAll(validateParent(row, existing, fileIds, strategy));
        return errors;
    }

    /**
     * 父任务校验：父只能指向本计划现有任务，或本文件里的另一行。
     *
     * <p>不允许「父在别的计划」：跨计划父子会让 WBS 前缀与视图作用域同时失真。
     */
    private List<ImportRowError> validateParent(ImportRow row, Map<String, Task> existing,
                                                Set<String> fileIds, ImportStrategy strategy) {
        List<ImportRowError> errors = new ArrayList<>();
        String parentId = row.values().get("parent_task_id");
        if (parentId == null || parentId.isBlank()) {
            return errors;
        }
        if (parentId.equals(row.taskId())) {
            errors.add(new ImportRowError(row.rowNo(), "parent_task_id", "父任务不能是自己"));
        } else if (!existing.containsKey(parentId) && !fileIds.contains(parentId)) {
            errors.add(new ImportRowError(row.rowNo(), "parent_task_id",
                "父任务 " + parentId + " 不存在"));
        } else if (strategy == ImportStrategy.REPLACE && !fileIds.contains(parentId)) {
            // S-110（G-108-2）：REPLACE 以文件为准，库里父任务不在文件中就会被软删。
            // 这行还在文件里会被保留 → 保留下来的子任务 parent_id 悬空（父已删、
            // 树里挂不上、WBS 前缀也断了）。不替用户猜「要不要连带删子」：
            // 直接在行上拦下并点名那个会被删的父编号。
            errors.add(new ImportRowError(row.rowNo(), "parent_task_id",
                "父任务 " + parentId + " 不在文件中，替换导入会删除它，请一并在文件中列出该父任务"));
        }
        return errors;
    }

    /** 工期越界校验：负数、或比整个割接窗口还长。 */
    private List<ImportRowError> validateDuration(Plan plan, ImportRow row) {
        List<ImportRowError> errors = new ArrayList<>();
        String duration = row.values().get("duration_minutes");
        if (duration == null || duration.isBlank()) {
            return errors;
        }
        int minutes = Integer.parseInt(duration);
        if (minutes < 0) {
            errors.add(new ImportRowError(row.rowNo(), "duration_minutes", "工期不能为负数"));
        } else if (plan.cutoverWindow() != null
            && minutes > plan.cutoverWindow().durationMinutes()) {
            // 工期越界：比整个割接窗口还长的任务不可能排进这个窗口
            errors.add(new ImportRowError(row.rowNo(), "duration_minutes",
                "工期超过计划割接窗口长度（" + plan.cutoverWindow().durationMinutes() + " 分钟）"));
        }
        return errors;
    }

    /** 时间区间校验：起点必须早于终点，且不能超出计划割接窗口。 */
    private List<ImportRowError> validateWindow(Plan plan, ImportRow row) {
        List<ImportRowError> errors = new ArrayList<>();
        String start = row.values().get("plan_start");
        String finish = row.values().get("plan_finish");
        if (start == null || finish == null || start.isBlank() || finish.isBlank()) {
            return errors;
        }
        Instant startInstant = toInstant(start);
        Instant finishInstant = toInstant(finish);
        if (!startInstant.isBefore(finishInstant)) {
            errors.add(new ImportRowError(row.rowNo(), "plan_start", "开始时间必须早于结束时间"));
        } else if (plan.cutoverWindow() != null
            && (startInstant.isBefore(plan.cutoverWindow().start())
                || finishInstant.isAfter(plan.cutoverWindow().finish()))) {
            errors.add(new ImportRowError(row.rowNo(), "plan_start", "时间超出计划割接窗口"));
        }
        return errors;
    }

    /** 编号占用校验：编号是全局唯一的，被别的计划占了就不能新建。 */
    private List<ImportRowError> validateOccupancy(Plan plan, ImportRow row,
                                                    Map<String, Task> existing) {
        List<ImportRowError> errors = new ArrayList<>();
        Task existingTask = existing.get(row.taskId());
        if (existingTask == null && ports.taskRepository().existsByTaskId(row.taskId())) {
            errors.add(new ImportRowError(row.rowNo(), "task_id",
                "编号 " + row.taskId() + " 已被其他计划占用"));
        }
        if (existingTask != null && existingTask.status().isTerminal()
            && timeChanged(row, existingTask)) {
            // I-12：已完成任务改时间要二次确认。导入是批量动作，
            // 没有逐条确认的余地，只能拒绝并让用户自己去改
            errors.add(new ImportRowError(row.rowNo(), "plan_start",
                "已完成任务不能通过导入改时间，请手工修改"));
        }
        return errors;
    }

    /** 文件里的开始时间与库里的是否不同。 */
    private boolean timeChanged(ImportRow row, Task task) {
        String taskStart = row.values().get("plan_start");
        return taskStart != null && !taskStart.isBlank() && task.planTime() != null
            && !toInstant(taskStart).equals(task.planTime().start());
    }

    // ==================================================================
    // 第三段：应用
    // ==================================================================

    /**
     * 应用导入（A-18：{@code POST /imports/{jobId}/apply}）。
     *
     * <p>用 jobId 而不是 planId 定位：同一个计划可以导入多次，只有 jobId 能确定
     * 「用户确认的是哪一次预览」。计划归属从任务上取，不信请求体里的 planId。
     *
     * <p>整个应用是一个事务：三策略都要求「要么全成，要么全不动」——
     * 导入一半既让业务方无法对账，也让变更集失去意义。
     *
     * @param jobId        导入任务
     * @param previewToken 差异预览令牌（空则用任务上记录的那个）
     * @param operatorId   操作人
     * @param confirmed    二次确认标记；REPLACE 策略必须为 true
     * @return 应用结果
     */
    @Transactional(rollbackFor = Exception.class, timeout = 60)
    public ImportApplyResult apply(long jobId, String previewToken, long operatorId,
                                    boolean confirmed) {
        ImportJob job = ports.jobRepository().findById(jobId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30610, jobId));
        long planId = job.planId();
        String token = previewToken == null || previewToken.isBlank()
            ? job.previewToken() : previewToken;
        if (token == null || token.isBlank()) {
            throw new BusinessException(ErrorCode.E30410);
        }
        ImportDiff diff = diffStore.take(PREVIEW_SCOPE_PREFIX + planId, token)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30410));
        if (!diff.errors().isEmpty()) {
            // 文件里有错行还往下走：写下去的数据就是半对的，比报错更糟
            throw new BusinessException(ErrorCode.E30612, String.valueOf(diff.errors().size()));
        }
        String backupToken = null;
        if (diff.strategy() == ImportStrategy.REPLACE) {
            requireAdmin(planId, operatorId);
            if (!confirmed) {
                throw new BusinessException(ErrorCode.E30611);
            }
            // 先备份再动数据：备份失败就不该往下走，否则「可追回」只是句口号
            backupToken = backup(planId);
        }
        Plan plan = loadPlan(planId);
        plan.ensureStructuralChangeAllowed();

        List<ChangeItem> changes = new ArrayList<>();
        int updated = 0;
        for (ImportDiff.DiffItem item : diff.updates()) {
            changes.addAll(applyUpdate(item));
            updated++;
        }
        int deleted = 0;
        for (ImportDiff.DiffItem item : diff.deletes()) {
            changes.addAll(applyDelete(item));
            deleted++;
        }
        int created = applyCreates(planId, diff.creates());

        if (!changes.isEmpty()) {
            ChangeSet changeSet = ChangeSet.record(planId, ChangeCause.IMPORT,
                "导入应用：" + updated + " 项更新、" + deleted + " 项删除", operatorId, changes);
            ports.changeSetRepository().save(changeSet);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("strategy", diff.strategy().name());
        detail.put("created", created);
        detail.put("updated", updated);
        detail.put("deleted", deleted);
        if (backupToken != null) {
            // 备份 token 必须落审计：日后要追回时，凭它才能找回「覆盖前的样子」
            detail.put("backupToken", backupToken);
        }
        ports.auditLog().write(new AuditEntry(planId, AuditAction.IMPORT, "IMPORT",
            token, Map.of("strategy", diff.strategy().name()), detail,
            operatorId, AuditEntry.RESULT_SUCCESS));
        // 任务置为已应用：客户端靠这个状态停止轮询，也避免同一份预览被重复应用
        ports.jobRepository().save(job.applied(job.state().totalRows(),
            job.state().errorRows()));
        return new ImportApplyResult(created, updated, diff.ignores().size(), deleted);
    }

    /**
     * REPLACE 前置备份：把当前计划全量任务写成快照存对象存储。
     *
     * <p>软删已经能逐条追回，为什么还要整份快照：一次导入可能删掉几十条，
     * 逐条恢复既慢又容易漏；快照是「一键回到导入前」的凭证。
     */
    private String backup(long planId) {
        List<Task> tasks = ports.taskRepository().findByPlan(planId);
        String json = snapshotWriter.write(tasks);
        String key = "imports/" + planId + "/backup-"
            + ClockSupport.instant().toEpochMilli() + ".json";
        return objectStorage.put(key, json.getBytes(StandardCharsets.UTF_8));
    }

    /** 更新：只写非空字段（空单元格不覆盖，避免把库里已有值抹成空）。 */
    private List<ChangeItem> applyUpdate(ImportDiff.DiffItem item) {
        Task task = ports.taskRepository().findById(item.taskPk())
            .orElseThrow(() -> new BusinessException(ErrorCode.E30222));
        if (item.expectedVersion() != null && task.version() != item.expectedVersion()) {
            // 预览之后有人改过这条任务：按预览时的版本写会覆盖掉别人的修改
            throw new BusinessException(ErrorCode.E30220);
        }
        TimeRange before = task.planTime();
        Map<String, String> values = item.changes();

        if (values.containsKey("name")) {
            task.rename(values.get("name"));
        }
        if (values.containsKey("plan_start") && values.containsKey("plan_finish")) {
            task.changeTime(TimeRange.of(toInstant(values.get("plan_start")),
                toInstant(values.get("plan_finish"))), ChangeCause.IMPORT, true);
        }
        if (values.containsKey("duration_minutes")) {
            task.changeDuration(Duration.ofMinutes(
                Integer.parseInt(values.get("duration_minutes"))), DurationUnit.MINUTE);
        }
        if (values.containsKey("progress")) {
            int progress = Integer.parseInt(values.get("progress"));
            task.changeStatus(progress >= 100 ? TaskStatus.DONE : TaskStatus.IN_PROGRESS, progress);
        }
        ports.taskRepository().save(task);
        return ChangeSet.diff(task.id(), before, task, task.version());
    }

    /** 删除：软删，数据可追回。 */
    private List<ChangeItem> applyDelete(ImportDiff.DiffItem item) {
        Task task = ports.taskRepository().findById(item.taskPk())
            .orElseThrow(() -> new BusinessException(ErrorCode.E30222));
        if (item.expectedVersion() != null && task.version() != item.expectedVersion()) {
            throw new BusinessException(ErrorCode.E30220);
        }
        TimeRange before = task.planTime();
        task.markDeleted();
        ports.taskRepository().save(task);
        // S-109：软删同时清掉两端任一落在这条任务上的依赖边。
        // 不清的话孤儿边会留在库里：甘特与排程按「端点须在册」丢弃它（看不见），
        // 而人工改期按入边判定「有前置」（E30230）——用户看不到前置也删不掉。
        ports.dependencyRepository().deleteByTaskIds(task.planId(), List.of(task.id()));
        return ChangeSet.diff(task.id(), before, task, task.version());
    }

    /**
     * 新增（按依赖顺序）。
     *
     * <p>沿用文件里的编号而不是另发一个：编号是导入的业务主键，
     * 也是用户核对「导进来的是哪条」的依据，换号等于让用户失去对照。
     * 编号若已被别的计划占用，预览阶段就报出来（行错误），不会走到这里。
     *
     * <p>文件行序不保证父在前，所以不能顺序直接建：每轮只建「父已可解析」的行，
     * 有进展就再来一轮，直到没有进展——剩下说明父不存在或父子成环，整体拒绝。
     *
     * @return 实际新建数
     */
    private int applyCreates(long planId, List<ImportDiff.DiffItem> items) {
        if (items.isEmpty()) {
            return 0;
        }
        Map<String, Task> byTaskId = tasksById(planId);
        Set<Long> affectedParents = new HashSet<>();
        long maxSequence = 0;
        int created = 0;
        List<ImportDiff.DiffItem> pending = new ArrayList<>(items);
        while (!pending.isEmpty()) {
            boolean progressed = false;
            Iterator<ImportDiff.DiffItem> it = pending.iterator();
            while (it.hasNext()) {
                ImportDiff.DiffItem item = it.next();
                String parentTaskId = blankToNull(item.changes().get("parent_task_id"));
                Task parent = parentTaskId == null ? null : byTaskId.get(parentTaskId);
                if (parentTaskId != null && parent == null) {
                    continue;
                }
                Task task = createOne(planId, item, parent);
                byTaskId.put(task.taskId().value(), task);
                affectedParents.add(parent == null ? null : parent.id());
                maxSequence = Math.max(maxSequence, Long.parseLong(task.taskId().value()));
                created++;
                it.remove();
                progressed = true;
            }
            if (!progressed) {
                // 预览校验应已拦住父不存在；成环只有这一层能发现
                throw new BusinessException(ErrorCode.E30222);
            }
        }
        // 位置与编号只由编排器决定：先按当前顺序落位，再统一重算 WBS
        orchestrator.reindex(planId, affectedParents);
        // 沿用外部编号后把序列补齐，否则下一个自动号可能落在已导入号上
        sequenceRepository.advanceTo(maxSequence);
        return created;
    }

    private Task createOne(long planId, ImportDiff.DiffItem item, Task parent) {
        Map<String, String> values = item.changes();
        String name = values.getOrDefault("name", item.name());
        Long parentPk = parent == null ? null : parent.id();
        int sortNo = ports.taskRepository().countChildren(planId, parentPk) + 1;
        WbsCode code = parent == null ? WbsCode.root(sortNo) : parent.wbsCode().child(sortNo);
        Task task = Task.create(planId, TaskId.of(item.taskId()), name, parentPk, code, sortNo);
        if (values.containsKey("plan_start") && values.containsKey("plan_finish")) {
            task.changeTime(TimeRange.of(toInstant(values.get("plan_start")),
                toInstant(values.get("plan_finish"))), ChangeCause.IMPORT, true);
        }
        if (values.containsKey("duration_minutes")) {
            task.changeDuration(Duration.ofMinutes(
                Integer.parseInt(values.get("duration_minutes"))), DurationUnit.MINUTE);
        }
        ports.taskRepository().save(task);
        return task;
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    // ==================================================================
    // 字段对照
    // ==================================================================

    /** 文件里与库里不同的字段（只算有值的：空单元格不覆盖）。 */
    private Map<String, String> changedFields(Task task, ImportRow row) {
        Map<String, String> changes = new LinkedHashMap<>();
        Map<String, String> values = row.values();
        putTextIfChanged(changes, "name", values.get("name"), task.name());
        putTimeIfChanged(changes, values, task);
        putNumberIfChanged(changes, "duration_minutes", values.get("duration_minutes"),
            task.duration().minutes());
        putNumberIfChanged(changes, "progress", values.get("progress"), task.progress());
        return changes;
    }

    private void putTextIfChanged(Map<String, String> changes, String field, String value,
                                  String current) {
        if (value != null && !value.isBlank() && !value.equals(current)) {
            changes.put(field, value);
        }
    }

    /**
     * 时间必须成对出现：只改一端等于把区间拍扁，不是业务上的「部分更新」。
     * 比较用瞬时值而不是字符串：{@code 2026-12-14} 与 {@code 2026-12-14 } 是同一个时间点。
     */
    private void putTimeIfChanged(Map<String, String> changes, Map<String, String> values,
                                  Task task) {
        String start = values.get("plan_start");
        String finish = values.get("plan_finish");
        if (start == null || start.isBlank() || finish == null || finish.isBlank()
            || task.planTime() == null) {
            return;
        }
        if (!toInstant(start).equals(task.planTime().start())
            || !toInstant(finish).equals(task.planTime().finish())) {
            changes.put("plan_start", start);
            changes.put("plan_finish", finish);
        }
    }

    private void putNumberIfChanged(Map<String, String> changes, String field, String value,
                                     int current) {
        if (value != null && !value.isBlank() && Integer.parseInt(value) != current) {
            changes.put(field, value);
        }
    }

    /** 库里当前的字段值（预览里「改之前」那一列）。 */
    private Map<String, String> currentFields(Task task) {
        Map<String, String> before = new LinkedHashMap<>();
        before.put("name", task.name());
        if (task.planTime() != null) {
            // 与导入文本用同一套写法：零点写日期、带时间写 ISO 本地时间。
            // 两边的「改前/改后」必须是同一种格式，否则用户看到「改前、改后一样」的差异行
            before.put("plan_start", formatTime(task.planTime().start()));
            before.put("plan_finish", formatTime(task.planTime().finish()));
        }
        before.put("duration_minutes", String.valueOf(task.duration().minutes()));
        before.put("progress", String.valueOf(task.progress()));
        return before;
    }

    /** 瞬时值 → 导入列写法：当日零点写日期（yyyy-MM-dd），否则写本地日期时间。 */
    private String formatTime(Instant instant) {
        LocalDateTime local = instant.atZone(IMPORT_ZONE).toLocalDateTime();
        return local.toLocalTime().equals(java.time.LocalTime.MIDNIGHT)
            ? local.toLocalDate().toString()
            : local.toString();
    }

    /**
     * 文件里的时间转瞬时值，按导入时区解释。
     *
     * <p>两种写法都接：{@code 2026-12-20}（旧模板、只填日期，按当日零点）与
     * {@code 2026-12-20T08:00}（带分时，兼容空格分隔）。只认日期会把同一行
     * 的开始与结束压成同一瞬间，于是「开始必须早于结束」恒不成立（D-26）。
     */
    private Instant toInstant(String date) {
        if (date != null && date.length() > 10) {
            return LocalDateTime.parse(date.replace(' ', 'T')).atZone(IMPORT_ZONE).toInstant();
        }
        return LocalDate.parse(date).atStartOfDay(IMPORT_ZONE).toInstant();
    }

    // ==================================================================
    // 取数与杂项
    // ==================================================================

    /** 存文件：导入文件与导出文件放同一个对象存储，键分开。 */
    private String store(long planId, String fileName, byte[] content) {
        String suffix = fileName != null && fileName.contains(".")
            ? fileName.substring(fileName.lastIndexOf('.')) : ".xlsx";
        String key = "imports/" + planId + "/" + ClockSupport.instant().toEpochMilli() + suffix;
        return objectStorage.put(key, content);
    }

    /** 取一行的表头文字。 */
    private List<String> textsOf(List<Object> cells) {
        List<String> texts = new ArrayList<>();
        for (Object cell : cells) {
            texts.add(cell == null ? "" : String.valueOf(cell));
        }
        return texts;
    }

    /** 整行空白判断：Excel 里常见「只有格式没有内容」的行。 */
    private boolean isBlank(List<Object> cells) {
        return cells.stream().allMatch(cell -> cell == null
            || (cell instanceof String text && text.isBlank()));
    }

    /** 出错列名摘要：一个行可能有多个问题，列名取第一个。 */
    private String describeProblem(List<String> problems) {
        String first = problems.get(0);
        int colon = first.indexOf('：');
        return colon > 0 ? first.substring(0, colon) : first;
    }

    private Map<String, Task> tasksById(long planId) {
        Map<String, Task> byId = new LinkedHashMap<>();
        for (Task task : ports.taskRepository().findByPlan(planId)) {
            byId.put(task.taskId().value(), task);
        }
        return byId;
    }

    private Plan loadPlan(long planId) {
        return ports.planRepository().findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
    }

    /** REPLACE 只能由计划负责人执行（DD-7：业务角色调用返回 E30604）。 */
    private void requireAdmin(long planId, long operatorId) {
        PlanRole role = ports.memberRepository().findRole(planId, operatorId).orElse(null);
        if (role == null || !role.canManageBaseline()) {
            throw new BusinessException(ErrorCode.E30604);
        }
    }

    private String newToken() {
        return java.util.UUID.randomUUID().toString().replace("-", "");
    }

    /** 表头定位结果。 */
    private record HeaderMatch(int headerRowIndex, Map<Integer, String> headerMap,
                               List<String> missing) {
    }

    /** 逐行解析的结果。 */
    private record ParseOutcome(List<ImportRow> rows, List<ImportRowError> errors,
                                boolean cutOff, int errorCount) {
    }
}
