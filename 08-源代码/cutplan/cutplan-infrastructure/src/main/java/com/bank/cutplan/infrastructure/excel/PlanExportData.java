package com.bank.cutplan.infrastructure.excel;

import com.bank.cutplan.io.domain.model.CellType;
import com.bank.cutplan.io.domain.model.ExportColumn;
import com.bank.cutplan.io.domain.model.ExportRow;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 计划导出的行与列构造（T-S4-03）。
 *
 * <p>导出列是<b>系统标准字段</b>，从锚点列开始顺序铺开：
 * 模板的表头由用户按这套顺序写，导出时不猜「哪一列是哪个字段」——
 * 猜错的后果是整列数据错位，而错位要到业务方打开文件才发现。
 * 按映射配置定位列的能力留到 M5 验收时按业务方真实模板补齐。
 *
 * <p>时区解释只在这一层发生（展示层）：领域里的时间是 Instant，
 * 导出成人要看的是本地日期。
 */
public final class PlanExportData {

    /** 导出时区：与 {@code spring.jackson.time-zone} 保持一致。 */
    public static final ZoneId EXPORT_ZONE = ZoneId.of("Asia/Shanghai");

    private PlanExportData() {
    }

    /** 标准导出列（顺序即模板表头顺序）。 */
    public static List<ExportColumn> columns() {
        List<ExportColumn> columns = new ArrayList<>();
        columns.add(new ExportColumn(0, "task_id", CellType.TEXT));
        columns.add(new ExportColumn(1, "wbs_code", CellType.TEXT));
        columns.add(new ExportColumn(2, "name", CellType.TEXT));
        columns.add(new ExportColumn(3, "plan_start", CellType.DATETIME));
        columns.add(new ExportColumn(4, "plan_finish", CellType.DATETIME));
        columns.add(new ExportColumn(5, "duration_minutes", CellType.NUMBER));
        columns.add(new ExportColumn(6, "progress", CellType.NUMBER));
        return List.copyOf(columns);
    }

    /** 把任务列表转成导出行。 */
    public static List<ExportRow> rows(List<Task> tasks) {
        List<ExportRow> rows = new ArrayList<>(tasks.size());
        for (Task task : tasks) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("task_id", task.taskId().value());
            values.put("wbs_code", task.wbsCode().value());
            values.put("name", task.name());
            // 未排期的任务在库里没有时间区间，导出必须给空单元格而不是抛异常：
            // 导入新建的任务天然没有时间，一条未排期任务不该让整份导出失败
            TimeRange time = task.planTime();
            values.put("plan_start", time == null ? null : toLocalDateTime(time.start()));
            values.put("plan_finish", time == null ? null : toLocalDateTime(time.finish()));
            values.put("duration_minutes", task.duration().minutes());
            values.put("progress", task.progress());
            rows.add(new ExportRow(values));
        }
        return rows;
    }

    /**
     * Instant 转本地日期时间（到分钟）。
     *
     * <p>不能截成日期：本系统是分时计划，导出只给日期的话，业务方把文件改完再导回来，
     * 所有任务的时间都会落到当日零点（D-27）。
     */
    private static LocalDateTime toLocalDateTime(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, EXPORT_ZONE);
    }
}
