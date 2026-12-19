package com.bank.cutplan.integration.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 待推送消息（T-S5-01）。
 *
 * <p>推送不是"发出去就算"：对端按幂等键去重，同一条业务事件重试必须复用同一个键，
 * 否则人会被重复短信吵醒。所以幂等键必填且非空白；接收人为空则没人可发，
 * 与其到对端报「无收件人」，不如构造时就拒。
 *
 * <p>另注意两个集合都做成不可变拷贝：消息一旦构造就进入本地消息表等待重试，
 * 调用方事后改列表/参数表会让"发出去的内容"与"库里记的内容"对不上。
 */
@DisplayName("PushMessage")
class PushMessageTest {

    private static final String KEY = "plan-1024-reschedule-20261219";

    private static PushMessage msg(List<String> receivers, Map<String, String> params) {
        return new PushMessage(PushMessage.Channel.IM, receivers, "TPL_RESCHEDULED", params, KEY);
    }

    @Test
    @DisplayName("正常构造：四个业务字段原样带回，通道枚举三个值都可用")
    void constructsWithAllFields() {
        PushMessage message = msg(List.of("E1001", "E1002"), Map.of("plan", "割接计划"));

        assertThat(message.channel()).isEqualTo(PushMessage.Channel.IM);
        assertThat(message.receivers()).containsExactly("E1001", "E1002");
        assertThat(message.templateCode()).isEqualTo("TPL_RESCHEDULED");
        assertThat(message.params()).containsEntry("plan", "割接计划");
        assertThat(message.idempotencyKey()).isEqualTo(KEY);

        assertThat(PushMessage.Channel.values()).hasSize(3)
            .containsExactly(PushMessage.Channel.IM, PushMessage.Channel.SMS,
                PushMessage.Channel.EMAIL);
    }

    @Test
    @DisplayName("通道为空：拒——没有通道就不知道该走哪个对端")
    void rejectsNullChannel() {
        assertThatThrownBy(() -> new PushMessage(null, List.of("E1"), "TPL", Map.of(), KEY))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("channel");
    }

    @Test
    @DisplayName("接收人为空或 null：拒——发不出去的消息不该进入本地消息表占着重试额度")
    void rejectsEmptyReceivers() {
        assertThatThrownBy(() -> msg(List.of(), Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("receivers");
        assertThatThrownBy(() -> msg(null, Map.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("receivers");
    }

    @Test
    @DisplayName("模板编码空白：拒——对端拿不到模板只会回一个更晚才暴露的错")
    void rejectsBlankTemplateCode() {
        assertThatThrownBy(() -> new PushMessage(PushMessage.Channel.SMS, List.of("E1"), "  ",
            Map.of(), KEY))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("templateCode");
        assertThatThrownBy(() -> new PushMessage(PushMessage.Channel.SMS, List.of("E1"), null,
            Map.of(), KEY))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("templateCode");
    }

    @Test
    @DisplayName("幂等键空白：拒——空键等于放弃去重，重试会变成重复打扰")
    void rejectsBlankIdempotencyKey() {
        assertThatThrownBy(() -> new PushMessage(PushMessage.Channel.EMAIL, List.of("E1"), "TPL",
            Map.of(), " "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("idempotencyKey");
        assertThatThrownBy(() -> new PushMessage(PushMessage.Channel.EMAIL, List.of("E1"), "TPL",
            Map.of(), null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("idempotencyKey");
    }

    @Test
    @DisplayName("参数表为 null：归一成空 Map，对端按无参模板渲染（不是错误）")
    void nullParamsBecomeEmptyMap() {
        assertThat(msg(List.of("E1"), null).params()).isNotNull().isEmpty();
    }

    @Test
    @DisplayName("两个集合都是防御性拷贝：调用方事后改自己的列表/参数表，消息内容不跟着变")
    void collectionsAreDefensivelyCopied() {
        List<String> receivers = new ArrayList<>(List.of("E1001"));
        Map<String, String> params = new HashMap<>();
        params.put("plan", "割接计划");

        PushMessage message = msg(receivers, params);
        receivers.add("E9999");
        params.put("plan", "改过的名字");

        assertThat(message.receivers()).containsExactly("E1001");
        assertThat(message.params()).containsEntry("plan", "割接计划");
        assertThatThrownBy(() -> message.receivers().add("E2"))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> message.params().put("a", "b"))
            .isInstanceOf(UnsupportedOperationException.class);
    }
}
