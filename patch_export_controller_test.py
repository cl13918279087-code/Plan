# -*- coding: utf-8 -*-
"""更新 ExportControllerTest：越权校验 + 鉴权下载接口。"""
import io

PATH = ("cutplan-adapter-web/src/test/java/com/bank/cutplan/adapter/web/io/"
        "ExportControllerTest.java")

with io.open(PATH, encoding="utf-8") as fh:
    text = fh.read()

text = text.replace(
    "import static org.mockito.ArgumentMatchers.any;",
    "import static org.mockito.ArgumentMatchers.any;\n"
    "import static org.mockito.ArgumentMatchers.anyLong;")

text = text.replace(
    "        when(service.status(66L)).thenReturn(job(66L, ExportStatus.SUCCEEDED, 120, null, null));",
    "        when(service.statusFor(66L, 1001L))\n"
    "            .thenReturn(job(66L, ExportStatus.SUCCEEDED, 120, null, null));")

text = text.replace(
    '        mockMvc.perform(get("/api/v1/exports/66"))',
    '        mockMvc.perform(get("/api/v1/exports/66").header("X-User-Id", "1001"))')

text = text.replace(
    "        when(service.status(999L))\n"
    "            .thenThrow(new BusinessException(ErrorCode.E30609, \"999\"));",
    "        when(service.statusFor(999L, 1001L))\n"
    "            .thenThrow(new BusinessException(ErrorCode.E30609, \"999\"));")

text = text.replace(
    '        mockMvc.perform(get("/api/v1/exports/999"))',
    '        mockMvc.perform(get("/api/v1/exports/999").header("X-User-Id", "1001"))')

marker = "    private static ExportJob job("
new_tests = '''    @Test
    @DisplayName("下载：校验通过则吐字节并带附件头")
    void downloadStreamsFile() throws Exception {
        when(service.downloadContent(66L, 1001L)).thenReturn("xlsx".getBytes());

        mockMvc.perform(get("/api/v1/exports/66/download").header("X-User-Id", "1001"))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Disposition",
                "attachment; filename=\\"export-66.xlsx\\""))
            .andExpect(content().bytes("xlsx".getBytes()));
    }

    @Test
    @DisplayName("下载：非成员被拒（403）")
    void downloadDeniedForStranger() throws Exception {
        when(service.downloadContent(66L, 2002L))
            .thenThrow(new BusinessException(ErrorCode.E10003, "查看"));

        mockMvc.perform(get("/api/v1/exports/66/download").header("X-User-Id", "2002"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("E10003"));
    }

    @Test
    @DisplayName("查进度：非成员被拒（403），不再是裸 jobId 就能查")
    void statusDeniedForStranger() throws Exception {
        when(service.statusFor(66L, 2002L))
            .thenThrow(new BusinessException(ErrorCode.E10003, "查看"));

        mockMvc.perform(get("/api/v1/exports/66").header("X-User-Id", "2002"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("E10003"));
    }

'''
text = text.replace(marker, new_tests + marker)

# 增补静态导入
text = text.replace(
    "import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;",
    "import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;\n"
    "import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;\n"
    "import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;")

with io.open(PATH, "w", encoding="utf-8") as fh:
    fh.write(text)
print("patched", PATH)