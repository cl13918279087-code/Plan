package com.bank.cutplan.io.domain.repository;

import java.util.ArrayList;
import java.util.List;

/**
 * 导入文件读取端口（T-S4-04）。
 *
 * <p>读 Excel 是基础设施的事（POI），用例层只该拿到「一行行的单元格值」。
 *
 * <p>端口只给原始行，不给「表头行」：模板前面常有标题行（「XX 投产计划」），
 * 表头落在第几行要靠「哪一行能对上必填列」判断——这个判断属于业务规则，
 * 放用例层；基础设施只负责把格子读出来，不掺和业务。
 */
public interface ImportFileReader {

    /**
     * 读一个导入文件。
     *
     * @param fileToken 文件令牌
     * @return 表格内容
     */
    SheetData read(String fileToken);

    /**
     * 表格内容。
     *
     * @param rows 全部行的单元格值；下标 0 对应 Excel 第 1 行
     */
    record SheetData(List<List<Object>> rows) {

        public SheetData(List<List<Object>> rows) {
            // 深拷贝：外层不可变，每行也各自 copyOf。解析器把行交给下游后还要复用缓冲，
            // 不拷贝的话下游拿到的是随时会被改写的视图。
            List<List<Object>> copy = new ArrayList<>();
            if (rows != null) {
                for (List<Object> row : rows) {
                    // 不能用 List.copyOf：它拒收 null 元素，而「空格子」在 Excel 里是常态
                    // （merge/留白/中途空列），一旦有一格为空就整份文件被判「无法解析」。
                    // 空的语义由上层按列判断，这里只负责深拷贝 + 不可变。
                    copy.add(row == null ? List.of()
                        : java.util.Collections.unmodifiableList(new ArrayList<>(row)));
                }
            }
            this.rows = List.copyOf(copy);
        }

        /**
         * 候选表头行数：模板前面最多几行可能是标题。
         *
         * <p>不能取 3：系统自己的默认模板就有 3 行标题（计划名/批次/说明），
         * 表头落在第 4 行，于是「导出的文件导不回来」——自己造的文件自己认不出（D-28）。
         * 代价是多扫几行，与整份文件解析相比可以忽略。
         */
        public static final int CANDIDATE_ROWS = 10;
    }
}
