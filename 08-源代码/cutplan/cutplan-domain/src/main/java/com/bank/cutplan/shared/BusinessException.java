package com.bank.cutplan.shared;

/**
 * 业务异常。domain 抛出，由 adapter 的全局异常处理器统一转响应体。
 *
 * <p>约定：
 * <ul>
 *   <li>不吞异常、不改写 code</li>
 *   <li>message 面向业务人员可读，堆栈只进日志</li>
 *   <li>携带 args 用于填充 {0} 占位符</li>
 *   <li>携带 data 作为响应体的结构化补充信息（冲突上下文等）</li>
 * </ul>
 *
 * <p>为什么需要 data：409 冲突不能只回一句「请刷新后重试」。
 * 前端要弹三列对比（你的值 / 他的值 / 当前值），就必须拿到**服务端当前值**；
 * 没有这个字段，前端只能自己再查一次，多一次往返，还可能查到更晚的版本。
 */
public class BusinessException extends RuntimeException {

    private final ErrorCode code;
    private final Object[] args;

    /** 随响应体 data 字段返回的结构化补充信息；没有则为 null。 */
    private Object data;

    public BusinessException(ErrorCode code, Object... args) {
        super(code.message());
        this.code = code;
        this.args = args == null ? new Object[0] : args.clone();
    }

    public BusinessException(ErrorCode code, Throwable cause, Object... args) {
        super(code.message(), cause);
        this.code = code;
        this.args = args == null ? new Object[0] : args.clone();
    }

    public ErrorCode code() {
        return code;
    }

    public Object[] args() {
        return args.clone();
    }

    /**
     * 挂上结构化补充信息。
     *
     * <p>用链式写法而不是构造参数：绝大多数异常不带 data，
     * 多一个参数会让所有调用点的签名都变，而 data 只在冲突这一类场景才有。
     */
    public BusinessException withData(Object data) {
        this.data = data;
        return this;
    }

    /** 结构化补充信息；没有则为 null。 */
    public Object data() {
        return data;
    }

    /** 渲染为最终展示文本，占位依次替换。 */
    public String renderMessage() {
        String msg = code.message();
        for (int i = 0; i < args.length; i++) {
            msg = msg.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return msg;
    }
}
