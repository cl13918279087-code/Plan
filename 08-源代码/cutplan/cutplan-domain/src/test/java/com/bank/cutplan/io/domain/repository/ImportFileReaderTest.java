package com.bank.cutplan.io.domain.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导入文件读取端口（T-S4-04）。
 *
 * <p>这个端口只给「一行行的单元格值」，不给「表头行」：模板前面常带标题行，
 * 表头落在第几行属于业务判断，放用例层。所以这里要钉住的是**读取边界的稳健性**：
 *
 * <ul>
 *   <li>解析器读完把行交给下游后还要复用缓冲——不拷贝，下游拿到的就是随时被改写的视图；</li>
 *   <li>空行、null 行不能让整份文件读取失败；</li>
 *   <li>{@code CANDIDATE_ROWS} 不能退回 3：系统自带模板有 3 行标题，表头在第 4 行，
 *       取 3 就会「自己导出的文件自己导不回来」（D-28）。</li>
 * </ul>
 */
@DisplayName("ImportFileReader.SheetData")
class ImportFileReaderTest {

    @Test
    @DisplayName("行集合为 null：归一成空表，不是 NPE")
    void nullRowsBecomeEmpty() {
        ImportFileReader.SheetData data = new ImportFileReader.SheetData(null);

        assertThat(data.rows()).isNotNull().isEmpty();
    }

    @Test
    @DisplayName("深拷贝：解析器后续改写自己的缓冲，已交付的表格内容不跟着变")
    void deepCopiesRows() {
        List<Object> row = new ArrayList<>(List.of("T000001", "任务甲"));
        List<List<Object>> rows = new ArrayList<>();
        rows.add(row);

        ImportFileReader.SheetData data = new ImportFileReader.SheetData(rows);
        row.add("追加的列");
        rows.add(List.of("T000002", "任务乙"));

        assertThat(data.rows()).hasSize(1);
        assertThat(data.rows().get(0)).containsExactly("T000001", "任务甲");
    }

    @Test
    @DisplayName("空行与 null 行各自归一成空列表：不能因为中间有个空行就整份文件读失败")
    void blankRowsBecomeEmptyLists() {
        List<List<Object>> rows = new ArrayList<>();
        rows.add(List.of("T000001"));
        rows.add(null);
        rows.add(List.of());

        ImportFileReader.SheetData data = new ImportFileReader.SheetData(rows);

        assertThat(data.rows()).hasSize(3);
        assertThat(data.rows().get(1)).isNotNull().isEmpty();
        assertThat(data.rows().get(2)).isNotNull().isEmpty();
    }

    @Test
    @DisplayName("外层与每行都不可变：下游不能就地改写读到的内容")
    void rowsAreImmutable() {
        ImportFileReader.SheetData data = new ImportFileReader.SheetData(
            new ArrayList<>(List.of(new ArrayList<>(List.of("T000001")))));

        assertThatThrownBy(() -> data.rows().add(List.of("x")))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> data.rows().get(0).add("x"))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("候选表头行数是 10：取 3 会让系统自带模板（3 行标题）导不回来")
    void candidateRowsCoversOwnTemplate() {
        // 系统默认模板：第 1–3 行标题，第 4 行表头。取 3 就认不出自己的文件（D-28）
        assertThat(ImportFileReader.SheetData.CANDIDATE_ROWS).isEqualTo(10);
        assertThat(ImportFileReader.SheetData.CANDIDATE_ROWS).isGreaterThanOrEqualTo(4);
    }
}
