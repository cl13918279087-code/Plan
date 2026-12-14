package com.bank.cutplan.adapter.web.io;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.io.ImportService;
import com.bank.cutplan.io.domain.model.ImportParseResult;
import com.bank.cutplan.io.domain.model.ImportRowError;
import com.bank.cutplan.io.domain.model.ImportStrategy;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 导入接口（T-S4-04，设计 A-17）。
 *
 * <p>上传与解析一次做完：解析是同步的（文件最多几千行，秒级），
 * 拆成「上传」与「解析」两个接口会让用户多点一次，还多一次文件流转。
 *
 * <p>覆盖策略必须显式给（{@code strategy}），没有默认值：
 * 默认「不覆盖」太容易被当成「覆盖」用错，而默认「覆盖」会直接毁掉现有计划。
 */
@RestController
@RequestMapping("/api/v1")
public class ImportController {

    private final ImportService importService;

    public ImportController(ImportService importService) {
        this.importService = importService;
    }

    /** A-17：上传并解析。 */
    @PostMapping(value = "/plans/{planId}/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<ImportResponse> upload(
        @PathVariable long planId,
        @RequestParam("file") MultipartFile file,
        @RequestParam("strategy") ImportStrategy strategy,
        @RequestParam(value = "X-User-Id", required = false) String userId) {
        byte[] content = read(file);
        ImportParseResult result = importService.uploadAndParse(planId, file.getOriginalFilename(),
            content, strategy, parseUser(userId));
        return ApiResponse.ok(toResponse(result), TraceIdFilter.current());
    }

    private static byte[] read(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("读取上传文件失败：" + file.getOriginalFilename(), e);
        }
    }

    private static long parseUser(String userId) {
        if (userId == null || userId.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static ImportResponse toResponse(ImportParseResult result) {
        return new ImportResponse(result.headerMap().size(), result.rows().size(),
            result.errorRowCount(), result.errors(), result.errorsCutOff());
    }

    /**
     * 导入解析响应。
     *
     * @param matchedColumns 识别到的列数
     * @param totalRows      总行数
     * @param errorRows      出错行数
     * @param errors         行错误（最多 200 条）
     * @param errorsCutOff   错误是否因超过 200 条被截断
     */
    public record ImportResponse(int matchedColumns, int totalRows, int errorRows,
                                 List<ImportRowError> errors, boolean errorsCutOff) {
    }
}
