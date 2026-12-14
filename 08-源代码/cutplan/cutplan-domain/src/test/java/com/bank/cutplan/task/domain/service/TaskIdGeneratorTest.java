package com.bank.cutplan.task.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import com.bank.cutplan.task.domain.repository.TaskIdVoidRepository;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class TaskIdGeneratorTest {

    /** 内存序列：模拟 DB 序列的单调性（不回退）。 */
    static class Seq implements TaskIdSequenceRepository {
        private long v;

        Seq(long init) {
            this.v = init;
        }

        @Override
        public long nextValue() {
            return ++v;
        }

        @Override
        public long currentValue() {
            return v;
        }

        @Override
        public void resetTo(long value) {
            this.v = value;
        }

        @Override
        public void advanceTo(long value) {
            // 序列只前进不后退：导入号小于当前值时不得回退
            if (value > v) {
                this.v = value;
            }
        }
    }

    static class VoidRepo implements TaskIdVoidRepository {
        final Set<String> voided = new LinkedHashSet<>();

        @Override
        public boolean exists(String taskId) {
            return voided.contains(taskId);
        }

        @Override
        public void insert(String taskId, Long planId, Long operatorId, String reason) {
            voided.add(taskId);
        }
    }

    private Seq seq;
    private VoidRepo voidRepo;
    private InMemoryTaskRepository taskRepo;
    private TaskIdGenerator gen;

    @BeforeEach
    void setUp() {
        seq = new Seq(0);
        voidRepo = new VoidRepo();
        taskRepo = new InMemoryTaskRepository();
        gen = new TaskIdGenerator(seq, voidRepo, taskRepo);
    }

    private static ErrorCode codeOf(Runnable r) {
        try {
            r.run();
            return null;
        } catch (BusinessException e) {
            return e.code();
        }
    }

    @Nested
    @DisplayName("自动取号")
    class AutoNext {

        @Test
        void 连续取三次得三位连号() {
            assertThat(gen.next(1L, 9L).value()).isEqualTo("000001");
            assertThat(gen.next(1L, 9L).value()).isEqualTo("000002");
            assertThat(gen.next(1L, 9L).value()).isEqualTo("000003");
        }

        @Test
        void 耗尽时报E30102() {
            seq.resetTo(TaskId.MAX_SEQ);
            assertThat(codeOf(() -> gen.next(1L, 9L))).isEqualTo(ErrorCode.E30102);
        }

        @Test
        void 取号不回退() {
            long before = seq.currentValue();
            gen.next(1L, 9L);
            assertThat(seq.currentValue()).isEqualTo(before + 1);
        }
    }

    @Nested
    @DisplayName("手工指定")
    class ManualAssign {

        @Test
        void 手工指定成功并登记全部空洞() {
            seq.resetTo(5);
            TaskId id = gen.assignManual(1L, 9L, "000010");
            assertThat(id.value()).isEqualTo("000010");
            // 6..9 应全部作废
            assertThat(voidRepo.voided).containsExactly("000006", "000007", "000008", "000009");
        }

        @Test
        void 格式非法报E30101() {
            assertThat(codeOf(() -> gen.assignManual(1L, 9L, "A00001")))
                .isEqualTo(ErrorCode.E30101);
            assertThat(codeOf(() -> gen.assignManual(1L, 9L, "1234567")))
                .isEqualTo(ErrorCode.E30101);
        }

        @Test
        void 已占用报E30103() {
            Task exist = Task.create(1L, TaskId.of("000020"), "已存在",
                null, WbsCode.of("1"), 1);
            taskRepo.save(exist);
            assertThat(codeOf(() -> gen.assignManual(1L, 9L, "000020")))
                .isEqualTo(ErrorCode.E30103);
        }

        @Test
        void 已作废报E30105() {
            voidRepo.voided.add("000030");
            assertThat(codeOf(() -> gen.assignManual(1L, 9L, "000030")))
                .isEqualTo(ErrorCode.E30105);
        }

        @Test
        void 不产生空洞时不写作废表() {
            seq.resetTo(9);
            gen.assignManual(1L, 9L, "000010");
            assertThat(voidRepo.voided).isEmpty();
        }
    }

    @Nested
    @DisplayName("并发性")
    class Concurrency {

        @Test
        void 顺序取五十个号互不相同() {
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                ids.add(gen.next(1L, 9L).value());
            }
            assertThat(ids).doesNotHaveDuplicates().hasSize(50);
        }
    }

    @Test
    void 手工指定超出上限被拒() {
        assertThatThrownBy(() -> gen.assignManual(1L, 9L, "1000000"))
            .isInstanceOf(BusinessException.class);
    }
}