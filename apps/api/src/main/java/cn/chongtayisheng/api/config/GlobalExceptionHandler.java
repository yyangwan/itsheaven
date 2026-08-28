package cn.chongtayisheng.api.config;

import cn.chongtayisheng.common.api.ApiError;
import cn.chongtayisheng.common.api.ApiResponse;
import cn.chongtayisheng.common.api.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    ResponseEntity<ApiResponse<Void>> handleBusiness(BusinessException exception, HttpServletRequest request) {
        var error = new ApiError(exception.code(), exception.getMessage(), exception.details());
        return ResponseEntity.status(exception.httpStatus())
                .body(ApiResponse.failure(requestId(request), error));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiResponse<Void>> handleValidation(
            MethodArgumentNotValidException exception,
            HttpServletRequest request) {
        var fields = new LinkedHashMap<String, Object>();
        exception.getBindingResult().getFieldErrors()
                .forEach(error -> fields.putIfAbsent(error.getField(), error.getDefaultMessage()));
        var error = new ApiError("VALIDATION_FAILED", "请求参数不符合要求", fields);
        return ResponseEntity.unprocessableEntity().body(ApiResponse.failure(requestId(request), error));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception exception, HttpServletRequest request) {
        log.error("Unhandled API exception", exception);
        var error = new ApiError("INTERNAL_ERROR", "服务暂时不可用，请稍后再试", null);
        return ResponseEntity.internalServerError().body(ApiResponse.failure(requestId(request), error));
    }

    private static String requestId(HttpServletRequest request) {
        return (String) request.getAttribute(RequestIdFilter.ATTRIBUTE);
    }
}

