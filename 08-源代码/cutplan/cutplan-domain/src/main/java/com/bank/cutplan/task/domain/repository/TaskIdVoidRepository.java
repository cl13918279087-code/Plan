package com.bank.cutplan.task.domain.repository;

/**
 * 编号作废表（{@code task_id_void}）的端口。
 *
 * <p>存在的唯一理由：手工指定编号会跳过若干号，若不记录，
 * 后来者手工填到这些号就会「凭空复用」，审计链断在这里且无法自证。
 * 作废表就是「这些号曾经被人占过」的证据。
 */
public interface TaskIdVoidRepository {

    /** 该编号是否已作废。 */
    boolean exists(String taskId);

    /** 登记一个作废号码，并说明跳过原因。 */
    void insert(String taskId, Long planId, Long operatorId, String reason);
}
