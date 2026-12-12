package com.bank.cutplan.domain.shared;

/**
 * 业务异常。domain 抛出，由 adapter 的全局异常处理器统一转响应体。
 *
 * <p>约定：
 * <ul>
 *   <li>不吞异常、不改写 code</li>
 *   <li>message 面向业务人员可读，堆栈只进日志</li>
 *   <li>携带 args 用于填充 {0} 占位符</li>
 * </ul>
 */
public class BusinessException extends RuntimeException {

    private final ErrorCode code;
    private final Object[] args;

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

    /** 渲染为最终展示文本，占位依次替换。 */
    public String renderMessage() {
        String msg = code.message();
        for (int i = 0; i < args.length; i++) {
            msg = msg.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return msg;
    }
}
