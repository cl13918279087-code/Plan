package com.bank.cutplan.application.io;

import com.bank.cutplan.io.domain.model.ImportHeaders;
import com.bank.cutplan.io.domain.model.ImportJob;
import com.bank.cutplan.io.domain.model.ImportParseResult;
import com.bank.cutplan.io.domain.model.ImportRow;
import com.bank.cutplan.io.domain.model.ImportRowError;
import com.bank.cutplan.io.domain.model.ImportStrategy;
import com.bank.cutplan.io.domain.model.ImportValueConverter;
import com.bank.cutplan.io.domain.repository.ImportFileReader;
import com.bank.cutplan.io.domain.repository.ImportJobRepository;
import com.bank.cutplan.io.domain.repository.ObjectStorage;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 导入（T-S4-04，设计 §5.9.3 步骤 1–3）。
 *
 * <p>解析阶段的三条规矩，都是踩过坑才定下来的：
 * <ol>
 *   <li><b>缺必填列整体拒绝</b>：不逐行报错。缺了关键列，逐行报出来的错误
 *       会让业务方以为「只有几行有问题」，实际上整份文件都用不了。</li>
 *   <li><b>错行不中断</b>：一行类型转不过去只记这一行，其余行照常解析，
 *       否则第 3 行坏掉就看不到第 4 行真正的错误。</li>
 *   <li><b>错误最多收 200 条</b>：坏文件动辄上千行错误，全收会把响应体撑爆，
 *       而且用户改完第一屏就够了，剩下的可以再导一次看。</li>
 * </ol>
 *
 * <p>解析结果放在预览令牌里（Redis，5 分钟过期）而不是任务表的 jsonb：
 * 几千行的行数据塞进任务表会让那一行变得很重，查询任务列表时全被拖出来。
 */
public class ImportService {

    /** 预览令牌的用途前缀，与计划维度绑定。 */
    public static final String PREVIEW_SCOPE_PREFIX = "import:";

    /** 预览有效期：与设计 §5.6.1 一致，超时未确认自动失效。 */
    public static final Duration PREVIEW_TTL = Duration.ofMinutes(5);

    private final ImportJobRepository jobRepository;
    private final ImportFileReader fileReader;
    private final ObjectStorage objectStorage;
    private final PreviewStore<ImportParseResult> previewStore;
    private final PlanRepository planRepository;

    public ImportService(ImportJobRepository jobRepository, ImportFileReader fileReader,
                          ObjectStorage objectStorage,
                          PreviewStore<ImportParseResult> previewStore,
                          PlanRepository planRepository) {
        this.jobRepository = jobRepository;
        this.fileReader = fileReader;
        this.objectStorage = objectStorage;
        this.previewStore = previewStore;
        this.planRepository = planRepository;
    }

    /**
     * 上传并解析一个导入文件。
     *
     * @param planId     目标计划
     * @param fileName   原始文件名（只用来留痕）
     * @param content    文件内容
     * @param strategy   覆盖策略（必须显式给出）
     * @param operatorId 操作人
     * @return 解析结果
     */
    public ImportParseResult uploadAndParse(long planId, String fileName, byte[] content,
                                            ImportStrategy strategy, long operatorId) {
        if (strategy == null) {
            throw new BusinessException(ErrorCode.E30601, "覆盖策略");
        }
        if (!planRepository.findById(planId).isPresent()) {
            throw new BusinessException(ErrorCode.E20002);
        }
        String fileToken = store(planId, fileName, content);
        ImportJob job = jobRepository.save(
            ImportJob.create(planId, fileToken, strategy, operatorId));
        return parse(job, fileToken);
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
    public ImportParseResult parse(ImportJob job, String fileToken) {
        ImportJob parsing = jobRepository.save(job.startParsing());
        ImportFileReader.SheetData sheet = fileReader.read(fileToken);
        List<List<Object>> rows = sheet.rows();

        HeaderMatch header = locateHeader(rows);
        if (header.missing().size() > 0) {
            jobRepository.save(parsing.failed(List.of()));
            throw new BusinessException(ErrorCode.E30601, String.join("、", header.missing()));
        }

        ParseOutcome outcome = parseRows(rows, header.headerRowIndex(), header.headerMap());
        String previewToken = newToken();
        previewStore.put(PREVIEW_SCOPE_PREFIX + parsing.planId(), previewToken,
            new ImportParseResult(header.headerMap(), outcome.rows(), outcome.errors(),
                outcome.cutOff()), PREVIEW_TTL);
        jobRepository.save(parsing.parsed(outcome.rows().size(), outcome.errorCount(),
            outcome.errors(), previewToken));
        return new ImportParseResult(header.headerMap(), outcome.rows(), outcome.errors(),
            outcome.cutOff());
    }

    /** 取解析结果（差异预览阶段用）。 */
    public ImportParseResult preview(long planId, String previewToken) {
        return previewStore.peek(PREVIEW_SCOPE_PREFIX + planId, previewToken)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30410));
    }

    /** 导入任务状态。 */
    public ImportJob status(long jobId) {
        return jobRepository.findById(jobId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E30610, String.valueOf(jobId)));
    }

    /** 存文件：导入文件与导出文件放同一个对象存储，键分开。 */
    private String store(long planId, String fileName, byte[] content) {
        String suffix = fileName != null && fileName.contains(".")
            ? fileName.substring(fileName.lastIndexOf('.')) : ".xlsx";
        String key = "imports/" + planId + "/" + ClockSupport.instant().toEpochMilli() + suffix;
        return objectStorage.put(key, content);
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
            Map<String, String> values = new LinkedHashMap<>();
            List<String> rowProblems = new ArrayList<>();

            for (Map.Entry<Integer, String> entry : headerMap.entrySet()) {
                int columnIndex = entry.getKey();
                String field = entry.getValue();
                Object raw = columnIndex < cells.size() ? cells.get(columnIndex) : null;
                try {
                    String text = ImportValueConverter.toText(ImportValueConverter.typeOf(field),
                        raw);
                    values.put(field, text);
                } catch (IllegalArgumentException e) {
                    rowProblems.add(field + "：" + e.getMessage());
                }
            }

            String taskId = values.get("task_id");
            if (taskId == null || taskId.isBlank()) {
                rowProblems.add("task_id：编号不能为空");
            } else if (!seenTaskIds.add(taskId)) {
                // 文件内编号重复：这与库里有没有重号无关，是文件自己的问题
                rowProblems.add("task_id：编号 " + taskId + " 在文件中重复");
            }
            if (values.get("name") == null || values.get("name").isBlank()) {
                rowProblems.add("name：名称不能为空");
            }

            String problem = rowProblems.isEmpty() ? null : String.join("；", rowProblems);
            parsedRows.add(new ImportRow(rowNo, taskId, values, problem));
            if (problem != null) {
                if (errors.size() < ImportParseResult.MAX_ERRORS) {
                    errors.add(new ImportRowError(rowNo, describeProblem(rowProblems),
                        problem));
                } else {
                    cutOff = true;
                }
            }
        }
        return new ParseOutcome(parsedRows, errors, cutOff,
            (int) parsedRows.stream().filter(ImportRow::hasError).count());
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

    private String newToken() {
        return UUID.randomUUID().toString().replace("-", "");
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
