package cn.cubby.common;

import java.util.Map;

public class BusinessException extends RuntimeException {
    private final int status;
    private final ErrorCode code;
    private final Map<String, ?> details;

    public BusinessException(int status, ErrorCode code, String message) {
        this(status, code, message, Map.of());
    }

    public BusinessException(int status, ErrorCode code, String message, Map<String, ?> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = Map.copyOf(details);
    }

    public int status() { return status; }
    public ErrorCode code() { return code; }
    public Map<String, ?> details() { return details; }
}
