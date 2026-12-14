package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.io.ImportService;
import com.bank.cutplan.infrastructure.io.persistence.ImportJobMapper;
import com.bank.cutplan.infrastructure.io.persistence.MyBatisImportJobRepository;
import com.bank.cutplan.infrastructure.io.persistence.PoiImportFileReader;
import com.bank.cutplan.infrastructure.schedule.preview.RedisPreviewStore;
import com.bank.cutplan.io.domain.model.ImportParseResult;
import com.bank.cutplan.io.domain.repository.ImportFileReader;
import com.bank.cutplan.io.domain.repository.ImportJobRepository;
import com.bank.cutplan.io.domain.repository.ObjectStorage;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 组合根：导入相关装配（T-S4-04）。
 *
 * <p>{@code com.bank.cutplan.infrastructure.io.persistence} 包的 mapper 扫描
 * 统一放在 {@link ExportWiring}（导入与导出的持久化实现同包，同一个包只扫一次，
 * 扫两次会重复注册同名 mapper bean）。本类只补端口的实现。
 *
 * <p>解析结果放 Redis 预览令牌（5 分钟过期），不落任务表的 jsonb：
 * 几千行的行数据塞进任务表会让那一行变得很重，查任务列表时全被拖出来。
 */
@Configuration
public class ImportWiring {

    @Bean
    public ImportJobRepository importJobRepository(ImportJobMapper mapper) {
        return new MyBatisImportJobRepository(mapper,
            com.bank.cutplan.infrastructure.support.InfrastructureJson.mapper());
    }

    @Bean
    public ImportFileReader importFileReader(ObjectStorage objectStorage) {
        return new PoiImportFileReader(objectStorage);
    }

    @Bean
    public PreviewStore<ImportParseResult> importPreviewStore(StringRedisTemplate redis) {
        return RedisPreviewStore.of(redis, ImportParseResult.class);
    }

    @Bean
    public ImportService importService(ImportJobRepository jobRepository,
                                       ImportFileReader fileReader,
                                       ObjectStorage objectStorage,
                                       PreviewStore<ImportParseResult> previewStore,
                                       PlanRepository planRepository) {
        return new ImportService(jobRepository, fileReader, objectStorage, previewStore,
            planRepository);
    }
}
