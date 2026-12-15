# -*- coding: utf-8 -*-
"""改造 ExportServiceTest：加 PlanMemberRepository 桩 + 补越权用例。"""
import io

PATH = ("cutplan-application/src/test/java/com/bank/cutplan/application/io/"
        "ExportServiceTest.java")

with io.open(PATH, encoding="utf-8") as fh:
    text = fh.read()

# 1) 依赖与导入
text = text.replace(
    "import com.bank.cutplan.messaging.domain.repository.InMemoryMessageTable;",
    "import com.bank.cutplan.messaging.domain.repository.InMemoryMessageTable;\n"
    "import com.bank.cutplan.plan.domain.PlanRole;\n"
    "import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;")

text = text.replace(
    "    private FakeStorage storage;\n    private ExportService service;",
    "    private FakeStorage storage;\n    private FakeMembers members;\n"
    "    private ExportService service;")

text = text.replace(
    "        storage = new FakeStorage();\n"
    "        service = new ExportService(jobRepository, messageTable, event -> encode(event),\n"
    "            exporter, storage);",
    "        storage = new FakeStorage();\n"
    "        members = new FakeMembers();\n"
    "        service = new ExportService(jobRepository, messageTable, event -> encode(event),\n"
    "            exporter, storage, members);")

# 2) 下载地址断言改为应用内相对地址
text = text.replace(
    '        assertThat(service.downloadUrl(job.id())).isEqualTo("local://exports/1/a.xlsx");',
    '        assertThat(service.downloadUrl(job.id()))\n'
    '            .isEqualTo("/api/v1/exports/" + job.id() + "/download");')

# 3) 补越权用例（插在 encode 辅助方法之前）
marker = "    /** 固定格式的 JSON 编码：只求能被测试断言，不追求通用。 */"
new_tests = '''    @Test
    @DisplayName("鉴权下载：发起人本人可下")
    void downloadByOwnerSucceeds() {
        ExportJob job = service.start(1024L, null, 1001L);
        service.begin(job.id());
        service.complete(job.id(), "exports/1024/a.xlsx", 1);

        assertThat(service.downloadContent(job.id(), 1001L)).isEmpty();
    }

    @Test
    @DisplayName("鉴权下载：非成员即使知道 jobId 也拿不到（IDOR）")
    void downloadByStrangerDenied() {
        ExportJob job = service.start(1024L, null, 1001L);
        service.begin(job.id());
        service.complete(job.id(), "exports/1024/a.xlsx", 1);

        assertThatThrownBy(() -> service.downloadContent(job.id(), 2002L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("鉴权下载：匿名（无身份）一律拒绝")
    void downloadAnonymousDenied() {
        ExportJob job = service.start(1024L, null, 1001L);
        service.begin(job.id());
        service.complete(job.id(), "exports/1024/a.xlsx", 1);

        assertThatThrownBy(() -> service.downloadContent(job.id(), 0L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
    }

    @Test
    @DisplayName("查进度：他人的任务不能查（IDOR）")
    void statusOfOthersJobDenied() {
        ExportJob job = service.start(1024L, null, 1001L);

        assertThatThrownBy(() -> service.statusFor(job.id(), 2002L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10003);
        assertThat(service.statusFor(job.id(), 1001L).id()).isEqualTo(job.id());
    }

    @Test
    @DisplayName("计划成员可查他人发起的导出")
    void statusByPlanMemberAllowed() {
        ExportJob job = service.start(1024L, null, 1001L);
        members.grant(1024L, 3003L, PlanRole.VIEWER);

        assertThat(service.statusFor(job.id(), 3003L).id()).isEqualTo(job.id());
    }

'''
text = text.replace(marker, new_tests + marker)

# 4) 成员桩
text = text.rstrip()
assert text.endswith("}")
text = text[:text.rfind("}")].rstrip() + '''

    /** 假的成员仓储：默认没有任何成员，测试里显式授权。 */
    private static final class FakeMembers implements PlanMemberRepository {

        private final Map<String, PlanRole> roles = new LinkedHashMap<>();

        void grant(long planId, long userId, PlanRole role) {
            roles.put(planId + ":" + userId, role);
        }

        @Override
        public java.util.Optional<PlanRole> findRole(long planId, long userId) {
            return java.util.Optional.ofNullable(roles.get(planId + ":" + userId));
        }
    }
}
'''

with io.open(PATH, "w", encoding="utf-8") as fh:
    fh.write(text)
print("patched", PATH)