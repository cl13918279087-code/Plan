package com.bank.cutplan.schedule.domain.repository;

import com.bank.cutplan.schedule.domain.model.BaselineSnapshotRow;
import java.util.List;

/**
 * 基线快照反序列化端口（需求 V2.0 · 4.18.1）。
 *
 * <p>与 {@link BaselineSnapshotWriter} 对称：应用层不引 Jackson，读快照的细节
 * （字段名、时间格式）留在基础设施层。
 *
 * <p>快照损坏必须**抛错**而不是返回空表：返回空表会让对比页显示「全部任务都是新增」
 * 或「零偏差」，两种结论都是错的，且没有任何报错提示数据已坏。
 */
public interface BaselineSnapshotReader {

    /**
     * 读取快照正文。
     *
     * @param snapshot 快照 JSON（写入器产出）
     * @return 快照行（按写入顺序）
     */
    List<BaselineSnapshotRow> read(String snapshot);
}
