package com.anish.e_commerce.config;

import com.anish.e_commerce.dto.OrderResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.security.Principal;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Anyone can log in with the demo accounts, so on the public site the demo admin may
 * look but not change anything, and never sees other customers' names or addresses.
 * Accounts made by other people are not affected, and neither is a real admin.
 */
@Component
public class DemoAccountGuard implements WebMvcConfigurer, HandlerInterceptor {

    private static final String DEMO_ADMIN = "admin";
    private static final Set<String> DEMO_ACCOUNTS = Set.of(DEMO_ADMIN, "user");
    private static final Set<String> READS = Set.of("GET", "HEAD", "OPTIONS");

    private final boolean enabled;

    public DemoAccountGuard(@Value("${app.demo.protected:false}") boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        if (enabled) registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Principal caller = request.getUserPrincipal();
        if (caller == null || READS.contains(request.getMethod())) return true;

        String path = request.getRequestURI();
        if (isReadOnly(caller) && !path.startsWith("/api/auth/") && !path.equals("/api/rush")) {
            throw new AccessDeniedException(
                "The demo admin can look at everything but not change it, so the shop stays usable for the next visitor."
            );
        }
        if (enabled && DEMO_ACCOUNTS.contains(caller.getName()) && path.equals("/api/user/password")) {
            throw new AccessDeniedException("The password of a demo account cannot be changed.");
        }
        return true;
    }

    public boolean isReadOnly(Principal caller) {
        return caller != null && isReadOnly(caller.getName());
    }

    public boolean isReadOnly(String username) {
        return enabled && DEMO_ADMIN.equals(username);
    }

    /** The order as this caller may see it. */
    public OrderResponse visibleTo(Principal caller, OrderResponse order) {
        return isReadOnly(caller) && !DEMO_ACCOUNTS.contains(order.username())
            ? order.withoutBuyer()
            : order;
    }
}
