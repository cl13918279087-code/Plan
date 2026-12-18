package com.bank.cutplan.adapter.web.io;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.io.ImportApplyResult;
import com.bank.cutplan.application.io.ImportService;
import com.bank.cutplan.application.io.ImportUploadResult;
import com.bank.cutplan.io.domain.model.ImportDiff;
import com.bank.cutplan.io.domain.model.ImportStrategy;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 导入接口（T-S4-04 / T-S4-05，设计 A-17 / A-18）。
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

    /** A-17：上传并解析，返回与库中现状的差异。 */
    @PostMapping(value = "/plans/{planId}/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<ImportResponse> upload(
        @PathVariable long planId,
        @RequestParam("file") MultipartFile file,
        @RequestParam("strategy") ImportStrategy strategy,
        @RequestHeader(value = "X-User-Id", required = false) String userId) {
        byte[] content = read(file);
        ImportUploadResult result = importService.uploadAndParse(planId, file.getOriginalFilename(),
            content, strategy, parseUser(userId));
        return ApiResponse.ok(toResponse(result), TraceIdFilter.current());
    }

    /**
     * A-18：应用导入（凭 jobId 定位导入任务，凭预览令牌取回用户确认过的那一份差异）。
     *
     * <p>路径用 jobId 而不是 planId：同一计划可以导入多次，只有 jobId 能确定
     * 用户确认的是哪一次预览。
     */
    @PostMapping("/imports/{jobId}/apply")
    public ApiResponse<ImportApplyResponse> apply(
        @PathVariable long jobId,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @RequestBody(required = false) ApplyRequest request) {
        String previewToken = request == null ? null : request.previewToken();
        boolean confirmed = request != null && request.confirmed();
        ImportApplyResult result = importService.apply(jobId, previewToken, parseUser(userId),
            confirmed);
        return ApiResponse.ok(new ImportApplyResponse(result.created(), result.updated(),
            result.ignored(), result.deleted()), TraceIdFilter.current());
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

    private static ImportResponse toResponse(ImportUploadResult result) {
        ImportDiff diff = result.diff();
        // 错误计数必须从「差异里的错误清单」算，不能直接拿解析阶段的计数：
        // 清单里既有解析错误（工期不是数字），也有解析通过但校验不过的行
        // （开始时间不早于结束时间、编号被别的计划占用）。
        // 只报解析计数会出现 errorCount=0 但 errors 有两条的情况，
        // 前端按计数拦、后端 apply 按清单拦（E30612），两边结论相反。
        List<com.bank.cutplan.io.domain.model.ImportRowError> errors = diff.errors();
        int errorCount = errors.size();
        int errorRows = (int) errors.stream()
            .map(com.bank.cutplan.io.domain.model.ImportRowError::row)
            .distinct()
            .count();
        return new ImportResponse(result.jobId(), result.previewToken(),
            diff.creates().size(), diff.updates().size(), diff.ignores().size(),
            diff.deletes().size(), errorRows, errorCount, errors);
    }

    /**
     * 导入解析响应。
     *
     * @param jobId        导入任务 id
     * @param previewToken 差异预览令牌
     * @param creates      待新增条数
     * @param updates      待更新条数
     * @param ignores      忽略条数
     * @param deletes      待删除条数（只在 REPLACE 策略下非零）
     * @param errorRows    出错行数（解析错误 + 校验错误，按行去重）
     * @param errorCount   错误条数（与 errors 清单长度一致；两者均上限 200 条，
     *                     超出时任务表里存的是精确总数）
     * @param errors       行错误明细
     */
    public record ImportResponse(Long jobId, String previewToken, int creates, int updates,
                                 int ignores, int deletes, int errorRows, int errorCount,
                                 List<com.bank.cutplan.io.domain.model.ImportRowError> errors) {
    public ImportResponse {
        errors = errors == null ? java.util.List.of() : java.util.List.copyOf(errors);
    }
    }

    /** 应用导入的请求体。 */
    public record ApplyRequest(String previewToken, boolean confirmed) {
    }

    /**
     * 应用结果响应。
     *
     * @param created 新增条数
     * @param updated 更新条数
     * @param ignored 忽略条数
     * @param deleted 删除条数
     */
    public record ImportApplyResponse(int created, int updated, int ignored, int deleted) {
    }
}
