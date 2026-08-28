package cn.chongtayisheng.api.config;

import cn.chongtayisheng.common.id.UuidV7Generator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class RequestIdFilter extends OncePerRequestFilter {
    public static final String ATTRIBUTE = RequestIdFilter.class.getName() + ".requestId";
    private static final String HEADER = "X-Request-Id";
    private final UuidV7Generator idGenerator;

    public RequestIdFilter(UuidV7Generator idGenerator) {
        this.idGenerator = idGenerator;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        var incoming = request.getHeader(HEADER);
        var requestId = incoming != null && incoming.matches("[A-Za-z0-9._:-]{8,128}")
                ? incoming
                : "req_" + idGenerator.next();
        request.setAttribute(ATTRIBUTE, requestId);
        response.setHeader(HEADER, requestId);
        try (var ignored = MDC.putCloseable("request_id", requestId)) {
            filterChain.doFilter(request, response);
        }
    }
}
