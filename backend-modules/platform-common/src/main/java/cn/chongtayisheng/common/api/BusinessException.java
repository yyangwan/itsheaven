package cn.chongtayisheng.common.api;

import java.util.Map;

public final class BusinessException extends RuntimeException {
    private final String code;
    private final int httpStatus;
    private final Map<String, Object> details;

    public BusinessException(String code, String message, int httpStatus) {
        this(code, message, httpStatus, Map.of());
    }

    public BusinessException(String code, String message, int httpStatus, Map<String, Object> details) {
        super(message);
        this.code = code;
        this.httpStatus = httpStatus;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    public String code() {
        return code;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public Map<String, Object> details() {
        return details;
    }
}

