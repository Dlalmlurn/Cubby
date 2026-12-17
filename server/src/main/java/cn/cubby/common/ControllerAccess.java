package cn.cubby.common;

import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Arrays;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
class ControllerAccess implements WebMvcConfigurer, HandlerInterceptor {
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    // 先由过滤器认证，再按实际匹配的方法授权，避免参数绑定在拒绝访问前泄露校验结果。
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method) || method.hasMethodAnnotation(PermitAll.class)) return true;
        var roles = method.getMethodAnnotation(AllowedRoles.class);
        if (roles == null) throw new BusinessException(403, ErrorCode.FORBIDDEN, "无操作权限");
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && Arrays.stream(roles.value()).anyMatch(role ->
                auth.getAuthorities().stream().anyMatch(a -> ("ROLE_" + role.name()).equals(a.getAuthority())))) {
            return true;
        }
        throw new BusinessException(403, roles.deniedCode(), roles.deniedMessage());
    }
}
