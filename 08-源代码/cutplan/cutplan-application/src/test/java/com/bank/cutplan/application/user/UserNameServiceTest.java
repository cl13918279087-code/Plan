package com.bank.cutplan.application.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.user.domain.repository.UserRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 用户姓名用例单测（切片 S-39）。
 *
 * <p>钉住的是「静默出错」的两条：请求头半截/脏数据不得中断请求也不得写坏库；
 * ids 非法必须显式报 E10001，不能当成「查无此人」让界面以为这些编号都没姓名。
 */
class UserNameServiceTest {

    private final FakeRepo repo = new FakeRepo();
    private final UserNameService service = new UserNameService(repo);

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
        assertThat(service.names(" 21 , 21 ,22 ")).containsOnlyKeys(21L);
        assertThat(repo.lastIds).containsExactly(21L, 22L);

        repo.lastIds = null;
        assertThat(service.names(null)).isEmpty();
        assertThat(service.names("  ")).isEmpty();
        // 空入参走空集合：仓储若在空集合上触库，真库上是 IN () 语法错误
        assertThat(repo.lastIds).isEmpty();
    }

    @Test
    @DisplayName("批量取名：空编号、非数字、非正编号、超过 200 个都报 E10001 并点名")
    void namesRejectsInvalid() {
        assertThatError(() -> service.names("1,,2"), "空编号");
        assertThatError(() -> service.names("1,x"), "x");
        assertThatError(() -> service.names("0"), "非正编号");
        String tooMany = String.join(",", java.util.stream.IntStream.rangeClosed(1, 201)
            .mapToObj(String::valueOf).toList());
        assertThatError(() -> service.names(tooMany), "200");
        // 200 个（去重后）是允许的边界
        String exactly = String.join(",", java.util.stream.IntStream.rangeClosed(1, 200)
            .mapToObj(String::valueOf).toList());
        assertThat(service.names(exactly)).isEmpty();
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
        Collection<Long> lastIds;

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
    }
}
