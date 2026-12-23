package com.bank.cutplan.infrastructure.schedule.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;

/**
 * 预览存储降级外壳（T-S5-06）。
 *
 * <p>Redis 掉线时必须变成 503「依赖服务不可用：预览缓存（Redis）」，
 * 而不是 500「系统繁忙」——后者把「依赖挂了」说成「系统有 bug」，
 * 值班的人会去翻应用日志而不是去看 Redis。
 */
class ResilientPreviewStoreTest {

    @Test
    @DisplayName("Redis 连不上：put 转成 E10006（503）")
    void putTranslatesConnectionFailure() {
        ResilientPreviewStore<String> store =
            new ResilientPreviewStore<>(new BrokenStore());

        assertThatThrownBy(() -> store.put("preview:1", "t", "v", Duration.ofMinutes(1)))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10006)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage())
                .contains("Redis"));
    }

    @Test
    @DisplayName("Redis 连不上：take 转成 E10006，错误消息带依赖名")
    void takeTranslatesConnectionFailure() {
        ResilientPreviewStore<String> store =
            new ResilientPreviewStore<>(new BrokenStore());

        assertThatThrownBy(() -> store.take("preview:1", "t"))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage())
                .isEqualTo("依赖服务不可用：预览缓存（Redis）"));
    }

    @Test
    @DisplayName("Redis 连不上：peek 也要转成 E10006，不能半途露出 500")
    void peekTranslatesConnectionFailure() {
        ResilientPreviewStore<String> store =
            new ResilientPreviewStore<>(new BrokenStore());

        assertThatThrownBy(() -> store.peek("preview:1", "t"))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10006)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage())
                .contains("预览缓存（Redis）"));
    }

    @Test
    @DisplayName("非 Redis 故障（如代码 bug 的 NPE）原样抛出，不被当成依赖不可用")
    void otherFailuresAreNotDisguisedAsDependencyDown() {
        ResilientPreviewStore<String> store = new ResilientPreviewStore<>(
            new FixedStore() {
                @Override
                public Optional<String> take(String scope, String token) {
                    throw new IllegalStateException("bug");
                }
            });

        assertThatThrownBy(() -> store.take("preview:1", "t"))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("正常路径原样透传")
    void delegatesWhenHealthy() {
        ResilientPreviewStore<String> store =
            new ResilientPreviewStore<>(new FixedStore());

        store.put("preview:1", "t", "v", Duration.ofMinutes(1));

        // peek 看而不取：连续两次都必须拿到值，取走后 take 才是空
        assertThat(store.peek("preview:1", "t")).contains("v");
        assertThat(store.peek("preview:1", "t")).contains("v");
        assertThat(store.take("preview:1", "t")).contains("v");
        assertThat(store.take("preview:1", "t")).isEmpty();
    }

    /** 模拟 Redis 掉线。 */
    private static final class BrokenStore implements
        com.bank.cutplan.schedule.domain.repository.PreviewStore<String> {

        @Override
        public void put(String scope, String token, String payload, Duration ttl) {
            throw new RedisConnectionFailureException("Unable to connect to Redis");
        }

        @Override
        public Optional<String> take(String scope, String token) {
            throw new RedisConnectionFailureException("Unable to connect to Redis");
        }

        @Override
        public Optional<String> peek(String scope, String token) {
            throw new RedisConnectionFailureException("Unable to connect to Redis");
        }
    }

    /** 内存版，用于验证正常路径（子类可覆盖单个方法制造其他故障）。 */
    private static class FixedStore implements
        com.bank.cutplan.schedule.domain.repository.PreviewStore<String> {

        private String value;

        @Override
        public void put(String scope, String token, String payload, Duration ttl) {
            this.value = payload;
        }

        @Override
        public Optional<String> take(String scope, String token) {
            String current = value;
            value = null;
            return Optional.ofNullable(current);
        }

        @Override
        public Optional<String> peek(String scope, String token) {
            return Optional.ofNullable(value);
        }
    }
}
