package cn.chongtayisheng.api.auth;

import cn.chongtayisheng.api.config.RequestIdFilter;
import cn.chongtayisheng.common.api.ApiError;
import cn.chongtayisheng.common.api.ApiResponse;
import cn.chongtayisheng.common.api.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AuthenticationFilter extends OncePerRequestFilter {
    private final TokenService tokens;
    private final AuthService auth;
    private final ObjectMapper objectMapper;

    public AuthenticationFilter(TokenService tokens, AuthService auth, ObjectMapper objectMapper) {
        this.tokens = tokens;
        this.auth = auth;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        try {
            var authorization = request.getHeader("Authorization");
            if (authorization != null && authorization.startsWith("Bearer ")) {
                var actor = tokens.verifyAccessToken(authorization.substring("Bearer ".length()));
                if (!auth.isSessionActive(actor)) {
                    throw new BusinessException("AUTH_REQUIRED", "会话已失效，请重新登录", 401);
                }
                request.setAttribute(CurrentActorProvider.ATTRIBUTE, actor);
            }
            filterChain.doFilter(request, response);
        } catch (BusinessException exception) {
            response.setStatus(exception.httpStatus());
            response.setContentType("application/json;charset=UTF-8");
            var error = new ApiError(exception.code(), exception.getMessage(), exception.details());
            var body = ApiResponse.failure((String) request.getAttribute(RequestIdFilter.ATTRIBUTE), error);
            objectMapper.writeValue(response.getOutputStream(), body);
        }
    }
}
