package cn.chongtayisheng.common.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(
        @JsonProperty("request_id") String requestId,
        T data,
        ApiError error) {

    public static <T> ApiResponse<T> success(String requestId, T data) {
        return new ApiResponse<>(requestId, data, null);
    }

    public static ApiResponse<Void> failure(String requestId, ApiError error) {
        return new ApiResponse<>(requestId, null, error);
    }
}

