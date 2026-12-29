package com.anish.e_commerce.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anish.e_commerce.dto.OrderResponse;
import com.anish.e_commerce.dto.OrderResponse.ShippingAddressResponse;
import com.anish.e_commerce.model.OrderStatus;
import java.security.Principal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;

class DemoAccountGuardTest {

    private final DemoAccountGuard guard = new DemoAccountGuard(true);

    private void send(DemoAccountGuard guard, String username, String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        if (username != null) request.setUserPrincipal(() -> username);
        assertThat(guard.preHandle(request, new MockHttpServletResponse(), null)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "POST,/api/product",
        "PUT,/api/product/1",
        "DELETE,/api/product/1",
        "POST,/api/upload-image",
        "PUT,/api/admin/orders/1/status",
        "POST,/api/coupons",
        "DELETE,/api/coupons/1",
        "PUT,/api/user/password",
        "POST,/api/something-added-later",
    })
    void theDemoAdminCannotChangeAnything(String method, String path) {
        assertThatThrownBy(() -> send(guard, "admin", method, path))
            .isInstanceOf(AccessDeniedException.class);
    }

    @ParameterizedTest
    @CsvSource({
        "admin,GET,/api/admin/stats",
        "admin,POST,/api/auth/logout",
        "admin,POST,/api/rush",
        "user,POST,/api/orders/place",
        "realadmin,DELETE,/api/product/1",
        "realadmin,PUT,/api/user/password",
        ",POST,/api/auth/login",
    })
    void everythingElseGoesThrough(String username, String method, String path) {
        assertThatCode(() -> send(guard, username, method, path)).doesNotThrowAnyException();
    }

    @Test
    void theDemoUserCannotLockOthersOutByChangingThePassword() {
        assertThatThrownBy(() -> send(guard, "user", "PUT", "/api/user/password"))
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void offByDefaultForLocalUse() {
        DemoAccountGuard off = new DemoAccountGuard(false);
        assertThat(off.isReadOnly("admin")).isFalse();
        assertThatCode(() -> send(off, "user", "PUT", "/api/user/password")).doesNotThrowAnyException();
    }

    @Test
    void theDemoAdminDoesNotSeeWhoOtherCustomersAre() {
        Principal demoAdmin = () -> "admin";
        Principal realAdmin = () -> "realadmin";
        OrderResponse customers = orderOf("someone");

        OrderResponse seen = guard.visibleTo(demoAdmin, customers);
        assertThat(seen.username()).isEqualTo("hidden");
        assertThat(seen.shippingAddress()).isNull();
        assertThat(seen.id()).isEqualTo(customers.id());

        assertThat(guard.visibleTo(realAdmin, customers)).isEqualTo(customers);
        assertThat(guard.visibleTo(demoAdmin, orderOf("user"))).isEqualTo(orderOf("user"));
    }

    private static OrderResponse orderOf(String username) {
        return new OrderResponse(
            1L, OrderStatus.PAID, username, null, null, null, null, null, null, null, null, null, null,
            new ShippingAddressResponse("Name", "9", "l1", null, "c", "s", "1", "India"),
            List.of(), false
        );
    }
}
