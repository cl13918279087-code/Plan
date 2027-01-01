package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.io.ImportApplyPorts;
import com.bank.cutplan.application.io.ImportService;
import com.bank.cutplan.infrastructure.io.persistence.ImportJobMapper;
import com.bank.cutplan.infrastructure.io.persistence.MyBatisImportJobRepository;
import com.bank.cutplan.infrastructure.io.persistence.PoiImportFileReader;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanMemberRepository;
import com.bank.cutplan.infrastructure.plan.persistence.PlanMemberMapper;
import com.bank.cutplan.infrastructure.schedule.preview.RedisPreviewStore;
import com.bank.cutplan.infrastructure.schedule.preview.ResilientPreviewStore;
import com.bank.cutplan.io.domain.model.ImportDiff;
import com.bank.cutplan.io.domain.repository.ImportFileReader;
import com.bank.cutplan.io.domain.repository.ImportJobRepository;
import com.bank.cutplan.io.domain.repository.ObjectStorage;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.repository.BaselineSnapshotWriter;
import com.bank.cutplan.schedule.domain.repository.ChangeSetRepository;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.bank.cutplan.shared.audit.AuditLogRepository;
import com.bank.cutplan.task.domain.repository.DependencyRepository;
import com.bank.cutplan.task.domain.repository.TaskIdSequenceRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.service.WbsOrchestrator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 组合根：导入相关装配（T-S4-04 / T-S4-05）。
 *
 * <p>{@code com.bank.cutplan.infrastructure.io.persistence} 包的 mapper 扫描
 * 统一放在 {@link ExportWiring}（导入与导出的持久化实现同包，同一个包只扫一次，
 * 扫两次会重复注册同名 mapper bean）。本类只补端口的实现。
 *
 * <p>差异预览放 Redis 预览令牌（5 分钟过期），不落库：
 * 预览是高频、短命的中间态，落库会让导入任务表被「还没确认的草稿」淹没。
 */
@Configuration
public class ImportWiring {

    @Bean
    public ImportJobRepository importJobRepository(ImportJobMapper mapper) {
        return new MyBatisImportJobRepository(mapper,
            com.bank.cutplan.infrastructure.support.InfrastructureJson.mapper());
    }

    @Bean
    public PlanMemberRepository planMemberRepository(PlanMemberMapper mapper) {
        return new MyBatisPlanMemberRepository(mapper);
    }

    @Bean
    public ImportFileReader importFileReader(ObjectStorage objectStorage) {
        return new PoiImportFileReader(objectStorage);
    }

    @Bean
    public PreviewStore<ImportDiff> importDiffPreviewStore(StringRedisTemplate redis) {
        return new ResilientPreviewStore<>(RedisPreviewStore.of(redis, ImportDiff.class));
    }

    @Bean
    public ImportApplyPorts importApplyPorts(ImportJobRepository jobRepository,
                                              PlanRepository planRepository,
                                              PlanMemberRepository memberRepository,
                                              TaskRepository taskRepository,
                                              ChangeSetRepository changeSetRepository,
                                              AuditLogRepository auditLog,
                                              DependencyRepository dependencyRepository) {
        return new ImportApplyPorts(jobRepository, planRepository, memberRepository,
            taskRepository, changeSetRepository, auditLog, dependencyRepository);
    }

    @Bean
    public ImportService importService(ImportApplyPorts ports, ImportFileReader fileReader,
                                       ObjectStorage objectStorage,
                                       PreviewStore<ImportDiff> diffStore,
                                       WbsOrchestrator orchestrator,
                                       BaselineSnapshotWriter snapshotWriter,
                                       TaskIdSequenceRepository sequenceRepository) {
        // 快照写入与编号序列都是应用阶段才用到的协作方：
        // REPLACE 先备份再动数据，沿用外部编号后要把序列推到已用号之后
        return new ImportService(ports, fileReader, objectStorage, diffStore, orchestrator,
            snapshotWriter, sequenceRepository);
    }
}
