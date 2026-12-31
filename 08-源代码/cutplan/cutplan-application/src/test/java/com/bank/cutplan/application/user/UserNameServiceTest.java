package com.bank.cutplan.application.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.audit.AuditEntry;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.user.domain.AppUser;
import com.bank.cutplan.user.domain.repository.UserRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 用户姓名用例单测（切片 S-39 / S-39a2）。
 *
 * <p>钉住的是「静默出错」的两条：请求头半截/脏数据不得中断请求也不得写坏库；
 * ids 非法必须显式报 E10001，不能当成「查无此人」让界面以为这些编号都没姓名。
 *
 * <p>S-39a2 追加维护页两条：分页越界不静默夹紧（前端传错要看得到）；改名必须落
 * {@code MANUAL} 且记审计，同名重复保存不再多记一条审计。
 */
class UserNameServiceTest {

    private final FakeRepo repo = new FakeRepo();
    private final FakeAudit audit = new FakeAudit();
    private final UserNameService service = new UserNameService(repo, audit);

    @Test
    @DisplayName("请求头：两者齐全才写；缺姓名/缺编号/非数字/URL 编码串一律不写且不抛")
    void captureFromHeadersGuards() {
        assertThat(service.captureFromHeaders("11", "张三")).isTrue();
        assertThat(repo.stored).containsEntry(11L, "张三");

        assertThat(service.captureFromHeaders("12", null)).isFalse();
        assertThat(service.captureFromHeaders(null, "李四")).isFalse();
        assertThat(service.captureFromHeaders("13", "   ")).isFalse();
        assertThat(service.captureFromHeaders("  ", "李四")).isFalse();
        assertThat(service.captureFromHeaders("abc", "李四")).isFalse();
        // 未解码的 %XX 当姓名存下去比没有更糟
        assertThat(service.captureFromHeaders("14", "%E5%BC%A0%E4%B8%89")).isFalse();
        assertThat(repo.stored).containsOnlyKeys(11L);
    }

    @Test
    @DisplayName("批量取名：去重后调仓储；空/空白入参不触库")
    void namesParsesAndDedupes() {
        repo.stored.put(21L, "王五");
        assertThat(service.names(" 21 , 21 ,22 ", 7L)).containsOnlyKeys(21L);
        assertThat(repo.lastIds).containsExactly(21L, 22L);

        repo.lastIds = null;
        assertThat(service.names(null, 7L)).isEmpty();
        assertThat(service.names("  ", 7L)).isEmpty();
        // 空入参走空集合：仓储若在空集合上触库，真库上是 IN () 语法错误
        assertThat(repo.lastIds).isEmpty();
    }

    @Test
    @DisplayName("批量取名：空编号、非数字、非正编号、超过 200 个都报 E10001 并点名")
    void namesRejectsInvalid() {
        assertThatError(() -> service.names("1,,2", 7L), "空编号");
        assertThatError(() -> service.names("1,x", 7L), "x");
        assertThatError(() -> service.names("0", 7L), "非正编号");
        String tooMany = String.join(",", java.util.stream.IntStream.rangeClosed(1, 201)
            .mapToObj(String::valueOf).toList());
        assertThatError(() -> service.names(tooMany, 7L), "200");
        // 200 个（去重后）是允许的边界
        String exactly = String.join(",", java.util.stream.IntStream.rangeClosed(1, 200)
            .mapToObj(String::valueOf).toList());
        assertThat(service.names(exactly, 7L)).isEmpty();
    }

    @Test
    @DisplayName("分页列表：偏移按 (page-1)*size 算、总数取仓储；页码/每页条数越界报 E10001 不夹紧")
    void listPaging() {
        repo.stored.put(31L, "甲");
        repo.stored.put(32L, "乙");
        repo.stored.put(33L, "丙");

        UserNameService.UserPage page2 = service.list(2, 2, 7L);
        assertThat(page2.total()).isEqualTo(3);
        assertThat(page2.page()).isEqualTo(2);
        assertThat(page2.size()).isEqualTo(2);
        assertThat(repo.lastOffset).isEqualTo(2);
        assertThat(repo.lastLimit).isEqualTo(2);
        assertThat(page2.items()).extracting(AppUser::userId).containsExactly(33L);

        assertThat(service.list(1, 1, 7L).items()).extracting(AppUser::userId).containsExactly(31L);
        // 越界一律报错，不静默夹紧成第 1 页/第 50 条
        assertThatThrownBy(() -> service.list(0, 10, 7L)).isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).code()).isEqualTo(ErrorCode.E10001));
        assertThatThrownBy(() -> service.list(1, 0, 7L)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.list(1, 201, 7L)).isInstanceOf(BusinessException.class);
        // 边界 200 允许
        assertThat(service.list(1, 200, 7L).items()).isNotNull();
    }

    @Test
    @DisplayName("S-87 身份门槛：未认证（operatorId<=0）取名与列表都报 E10002 且不触库")
    void queryRequiresIdentity() {
        repo.stored.put(21L, "王五");
        repo.lastIds = null;
        repo.lastLimit = -1;
        assertThatThrownBy(() -> service.names("21", 0L))
            .satisfies(e -> assertThat(((BusinessException) e).code()).isEqualTo(ErrorCode.E10002));
        assertThatThrownBy(() -> service.names(null, -1L))
            .satisfies(e -> assertThat(((BusinessException) e).code()).isEqualTo(ErrorCode.E10002));
        // 门槛先于参数校验：匿名带非法 ids 也只得到 E10002，不探参数规则
        assertThatThrownBy(() -> service.names("1,x", 0L))
            .satisfies(e -> assertThat(((BusinessException) e).code()).isEqualTo(ErrorCode.E10002));
        assertThat(repo.lastIds).isNull();

        assertThatThrownBy(() -> service.list(1, 50, 0L))
            .satisfies(e -> assertThat(((BusinessException) e).code()).isEqualTo(ErrorCode.E10002));
        assertThat(repo.lastLimit).isEqualTo(-1);
        // 未认证且页码越界同样先判身份
        assertThatThrownBy(() -> service.list(0, 0, -5L))
            .satisfies(e -> assertThat(((BusinessException) e).code()).isEqualTo(ErrorCode.E10002));
    }

    @Test
    @DisplayName("改名：落 MANUAL + 记审计（含旧名新名与操作人）；已 MANUAL 同名不再写库不再记审计")
    void renameWritesManualAndAudits() {
        repo.stored.put(41L, "旧名");
        AppUser renamed = service.rename(41L, "  新名  ", 77L);

        assertThat(renamed.userName()).isEqualTo("新名");
        assertThat(renamed.source()).isEqualTo(AppUser.SOURCE_MANUAL);
        assertThat(repo.sources).containsEntry(41L, AppUser.SOURCE_MANUAL);
        assertThat(audit.entries).hasSize(1);
        AuditEntry entry = audit.entries.get(0);
        assertThat(entry.action().action()).isEqualTo("USER_CHANGE");
        assertThat(entry.targetId()).isEqualTo("41");
        assertThat(entry.operatorId()).isEqualTo(77L);
        assertThat(entry.beforeData()).containsEntry("userName", "旧名");
        assertThat(entry.afterData()).containsEntry("userName", "新名");

        // 同名再保存：不写库、不重复记审计
        repo.renames = 0;
        service.rename(41L, "新名", 77L);
        assertThat(repo.renames).isZero();
        assertThat(audit.entries).hasSize(1);
    }

    @Test
    @DisplayName("改名守卫：无操作人 E10002；编号非法/不存在/空名/超长名 E10001；写库 0 行也 E10001")
    void renameGuards() {
        assertThatThrownBy(() -> service.rename(41L, "新名", 0L)).isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).code()).isEqualTo(ErrorCode.E10002));
        assertThatThrownBy(() -> service.rename(0L, "新名", 77L)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.rename(99L, "新名", 77L)).isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage()).contains("99"));

        repo.stored.put(42L, "原名");
        assertThatThrownBy(() -> service.rename(42L, "   ", 77L)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.rename(42L, null, 77L)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.rename(42L, "名".repeat(65), 77L))
            .isInstanceOf(BusinessException.class);

        // 查到了但写库 0 行（并发被别人删掉）：不能报成功
        repo.renameReturnsFalse = true;
        assertThatThrownBy(() -> service.rename(42L, "改后", 77L)).isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage()).contains("42"));
        assertThat(audit.entries).isEmpty();
    }

    /** 断言抛 E10001 且渲染后的文案点名了出错的那个值。 */
    private static void assertThatError(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,
                                        String expected) {
        assertThatThrownBy(call).isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage()).contains(expected));
    }

    /** 手写替身：本模块无 Mockito，也避免为两条断言引入新依赖。 */
    private static final class FakeRepo implements UserRepository {
        final Map<Long, String> stored = new LinkedHashMap<>();
        final Map<Long, String> sources = new HashMap<>();
        Collection<Long> lastIds;
        int lastOffset = -1;
        int lastLimit = -1;
        int renames;
        boolean renameReturnsFalse;

        @Override
        public boolean upsertFromGateway(long userId, String userName) {
            if (userName == null || userName.isBlank() || userId <= 0) {
                return false;
            }
            return stored.put(userId, userName) == null;
        }

        @Override
        public Map<Long, String> findNames(Collection<Long> ids) {
            lastIds = new ArrayList<>(ids);
            Map<Long, String> out = new HashMap<>();
            for (Long id : ids) {
                if (stored.containsKey(id)) {
                    out.put(id, stored.get(id));
                }
            }
            return out;
        }

        @Override
        public Optional<AppUser> findById(long userId) {
            String name = stored.get(userId);
            if (name == null) {
                return Optional.empty();
            }
            return Optional.of(AppUser.restore(userId, name, sources.get(userId)));
        }

        @Override
        public List<AppUser> listPage(int offset, int limit) {
            lastOffset = offset;
            lastLimit = limit;
            return stored.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .skip(offset).limit(limit)
                .map(e -> AppUser.restore(e.getKey(), e.getValue(), sources.get(e.getKey())))
                .toList();
        }

        @Override
        public long countAll() {
            return stored.size();
        }

        @Override
        public boolean renameManual(long userId, String userName) {
            renames++;
            if (renameReturnsFalse || !stored.containsKey(userId)) {
                return false;
            }
            stored.put(userId, userName);
            sources.put(userId, AppUser.SOURCE_MANUAL);
            return true;
        }
    }

    /** 审计替身：只收写入的记录。 */
    private static final class FakeAudit implements AuditLogRepository {
        final List<AuditEntry> entries = new ArrayList<>();

        @Override
        public void write(AuditEntry entry) {
            entries.add(entry);
        }

        @Override
        public Optional<Long> latestOperator(Long planId, String targetType, String targetId,
                                            String field) {
            return Optional.empty();
        }
    }
}
