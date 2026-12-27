package com.bank.cutplan.application.formula;

import com.bank.cutplan.formula.domain.model.AggregationFunction;
import com.bank.cutplan.formula.domain.model.FormulaAst;
import com.bank.cutplan.formula.domain.model.FormulaBaseField;
import com.bank.cutplan.formula.domain.model.FormulaColumn;
import com.bank.cutplan.formula.domain.model.SummaryRule;
import com.bank.cutplan.formula.domain.repository.FormulaColumnRepository;
import com.bank.cutplan.formula.domain.service.FormulaColumnGraph;
import com.bank.cutplan.formula.domain.service.FormulaParser;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.transaction.annotation.Transactional;

/**
 * 公式列配置服务（T-S5-02）。
 *
 * <p>保存时做四类校验，且顺序固定 —— 顺序决定了用户看到哪条错：
 * <ol>
 *   <li>列键/标题/精度等结构约束：这类错最先修，报在语法错前面才有意义</li>
 *   <li>表达式语法：解析失败的列根本进不了依赖图</li>
 *   <li>字段引用合法性：{@code E30504}，只认基础字段白名单与同计划其他公式列</li>
 *   <li>列间成环：{@code E30503}，且给出环上的列名而不是「有环」三个字</li>
 * </ol>
 *
 * <p>为什么环检测放在保存期而不是求值期：公式列引用是配置，不是数据，
 * 配置期拒掉成环后，运行时（5000 行 × 10 列 = 5 万次求值）就不必再做无用检查。
 *
 * <p>超过 10 列只告警不阻断（设计 §5.8.5）：这是性能边界不是正确性边界，
 * 硬拦会让「临时加一列看看」变成一次配置评审。
 */
public class FormulaColumnService {

    private final FormulaColumnRepository repository;
    private final PlanRepository planRepository;

    public FormulaColumnService(FormulaColumnRepository repository, PlanRepository planRepository) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.planRepository = Objects.requireNonNull(planRepository, "planRepository");
    }

    /**
     * 查询某计划的公式列配置。
     *
     * @param planId 计划主键
     * @return 按展示顺序排列的配置
     */
    public List<FormulaColumnView> list(long planId) {
        requirePlan(planId);
        return repository.findFormulaColumns(planId).stream().map(FormulaColumnView::of).toList();
    }

    /**
     * 整表保存公式列配置（先校验全量，再落库）。
     *
     * <p>整表而不是增删改单列：见 {@link FormulaColumnRepository} 的类注释。
     * 传空列表等价于"清空全部公式列"，这是允许的（用户可能就想删干净）。
     *
     * @param planId     计划
     * @param commands   新配置，顺序即展示顺序
     * @param operatorId 操作人
     * @return 落库结果与性能告警
     */
    @Transactional(rollbackFor = Exception.class)
    public FormulaColumnSaveResult save(long planId, List<FormulaColumnCommand> commands,
                                        long operatorId) {
        requirePlan(planId);
        List<FormulaColumnCommand> safeCommands = commands == null ? List.of() : commands;
        validateStructure(safeCommands);
        Map<String, FormulaAst> asts = parseAll(safeCommands);
        validateReferences(safeCommands, asts);
        FormulaColumnGraph.order(asts);
        List<FormulaColumn> saved = repository.replaceFormulaColumns(planId,
            toDomain(planId, safeCommands), operatorId);
        return new FormulaColumnSaveResult(saved.stream().map(FormulaColumnView::of).toList(),
            warningOf(saved.size()));
    }

    private void requirePlan(long planId) {
        Plan plan = planRepository.findById(planId)
            .orElseThrow(() -> new BusinessException(ErrorCode.E20002));
        // 归档计划的公式列不再接受修改：归档意味着「只读留档」，
        // 允许改公式列等于让历史报表的口径可以被事后改动。
        if (plan.status() == PlanStatus.ARCHIVED) {
            throw new BusinessException(ErrorCode.E10001, "计划已归档，不能修改公式列");
        }
    }

    /** 结构约束：键格式唯一、标题非空、精度范围、表达式非空。 */
    private static void validateStructure(List<FormulaColumnCommand> commands) {
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (FormulaColumnCommand command : commands) {
            String key = command.fieldKey();
            if (key == null || !key.matches("^[a-z][a-z0-9_]{0,49}$")) {
                throw new BusinessException(ErrorCode.E10001,
                    "公式列键必须以小写字母开头，只含小写字母、数字、下划线，最长 50");
            }
            if (seen.put(key, Boolean.TRUE) != null) {
                throw new BusinessException(ErrorCode.E10001, "公式列键重复：" + key);
            }
            String name = command.fieldName();
            if (name == null || name.isBlank()
                || name.length() > FormulaColumn.MAX_NAME_LENGTH) {
                throw new BusinessException(ErrorCode.E10001, "公式列标题不能为空且最长 100：" + key);
            }
            if (command.decimals() < 0 || command.decimals() > FormulaColumn.MAX_DECIMALS) {
                throw new BusinessException(ErrorCode.E10001, "公式列小数位只允许 0~2：" + key);
            }
            String expression = command.expression();
            if (expression == null || expression.isBlank()) {
                throw new BusinessException(ErrorCode.E30502, "空表达式");
            }
            // 摘要取值规则与聚合方式：非法值一律 E10001，不静默回落成 SELF/SUM
            SummaryRule.parse(command.summaryRule());
            parseAggregation(command.summaryAggregation());
        }
    }

    /** 聚合方式解析：null/空白按缺省 SUM，非法值抛 E10001。 */
    private static AggregationFunction parseAggregation(String raw) {
        if (raw == null || raw.isBlank()) {
            return AggregationFunction.SUM;
        }
        return AggregationFunction.parse(raw);
    }

    private Map<String, FormulaAst> parseAll(List<FormulaColumnCommand> commands) {
        Map<String, FormulaAst> asts = new LinkedHashMap<>();
        for (FormulaColumnCommand command : commands) {
            // 解析失败由 FormulaParser 抛 E30502，异常里已带出错位置
            asts.put(command.fieldKey(), FormulaParser.parse(command.expression()));
        }
        return asts;
    }

    /**
     * 字段引用校验：所有 {@code {x}} 必须是基础字段或同计划的其他公式列。
     *
     * <p>报错只报第一个非法引用并带上列名：一次列出十个错对用户没有帮助，
     * 修完第一个再看下一个反而更快。
     */
    private static void validateReferences(List<FormulaColumnCommand> commands,
                                           Map<String, FormulaAst> asts) {
        List<String> known = new ArrayList<>(asts.keySet());
        for (Map.Entry<String, FormulaAst> entry : asts.entrySet()) {
            for (String ref : FormulaColumnGraph.referencedFields(entry.getValue())) {
                if (FormulaBaseField.of(ref) == null && !known.contains(ref)) {
                    throw new BusinessException(ErrorCode.E30504,
                        ref + "（公式列 " + entry.getKey() + "）");
                }
            }
        }
    }

    private static List<FormulaColumn> toDomain(long planId, List<FormulaColumnCommand> commands) {
        List<FormulaColumn> columns = new ArrayList<>(commands.size());
        for (int i = 0; i < commands.size(); i++) {
            FormulaColumnCommand command = commands.get(i);
            columns.add(new FormulaColumn(null, planId, command.fieldKey(), command.fieldName(),
                command.expression(), command.decimals(), i, 1,
                SummaryRule.parse(command.summaryRule()),
                parseAggregation(command.summaryAggregation())));
        }
        return columns;
    }

    private static String warningOf(int columnCount) {
        if (columnCount <= FormulaColumn.PERFORMANCE_WARN_THRESHOLD) {
            return null;
        }
        return "公式列已达 " + columnCount + " 列，超过 "
            + FormulaColumn.PERFORMANCE_WARN_THRESHOLD + " 列后列表页会明显变慢（设计 §5.8.5）";
    }
}