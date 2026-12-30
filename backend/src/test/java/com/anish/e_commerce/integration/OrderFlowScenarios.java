package com.anish.e_commerce.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.anish.e_commerce.config.SharedRateLimiter;
import com.anish.e_commerce.job.Job;
import com.anish.e_commerce.job.JobRunner;
import com.anish.e_commerce.dto.OrderResponse;
import com.anish.e_commerce.dto.PlaceOrderRequest;
import com.anish.e_commerce.dto.RushResult;
import com.anish.e_commerce.exception.BusinessException;
import com.anish.e_commerce.exception.BusyException;
import com.anish.e_commerce.exception.PaymentGatewayException;
import com.anish.e_commerce.model.*;
import com.anish.e_commerce.repo.*;
import com.anish.e_commerce.service.OrderService;
import com.anish.e_commerce.service.PaymentService;
import com.anish.e_commerce.service.ProductService;
import com.anish.e_commerce.service.RefreshTokenService;
import com.anish.e_commerce.service.RefundService;
import com.anish.e_commerce.service.RushService;
import com.razorpay.RazorpayException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The promises the shop makes, checked with real concurrent transactions. Only
 * Razorpay is faked. The subclasses choose the database.
 */
@SpringBootTest(
    properties = {
        "app.scheduling.enabled=false",
        "spring.datasource.hikari.maximum-pool-size=30",
        "razorpay.key.id=rzp_test_fake",
        "razorpay.key.secret=fake",
        "jwt.secret=01234567890123456789012345678901",
    }
)
abstract class OrderFlowScenarios {

    @Autowired OrderService orderService;
    @Autowired ProductService productService;
    @Autowired RefundService refundService;
    @Autowired RefreshTokenService refreshTokenService;
    @Autowired UserRepo userRepo;
    @Autowired ProductRepo productRepo;
    @Autowired CartRepo cartRepo;
    @Autowired AddressRepo addressRepo;
    @Autowired OrderRepo orderRepo;
    @Autowired JdbcTemplate jdbc;
    @Autowired JobRunner jobRunner;
    @Autowired SharedRateLimiter rateLimiter;
    @Autowired RushService rushService;

    @MockitoBean PaymentService paymentService;

    private final AtomicBoolean calledInsideTransaction = new AtomicBoolean();

    @BeforeEach
    void fakeRazorpay() throws Exception {
        calledInsideTransaction.set(false);
        when(paymentService.createRazorpayOrder(any(), anyString())).thenAnswer(i -> {
            noteTransaction();
            return "order_" + UUID.randomUUID();
        });
        when(paymentService.refund(anyString(), any())).thenAnswer(i -> {
            noteTransaction();
            return true;
        });
    }

    private void noteTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            calledInsideTransaction.set(true);
        }
    }

    // ---------- helpers ----------

    private record Buyer(String username, PlaceOrderRequest request) {}

    private Product product(int quantity) {
        return productRepo.save(new Product(
            0, "Item " + UUID.randomUUID(), "d", "b", new BigDecimal("100.00"),
            Product.ProductCategory.TOYS_GAMES, new Date(), true, quantity, null
        ));
    }

    /** A new user with an address and these products (one of each by default) in the cart. */
    private Buyer buyer(Product... products) {
        return buyer(1, products);
    }

    private Buyer buyer(int quantity, Product... products) {
        User user = new User();
        user.setUsername("u-" + UUID.randomUUID());
        user.setPassword("x");
        user = userRepo.save(user);

        Address address = new Address();
        address.setUser(user);
        address.setFullName("Asha Rao");
        address.setPhone("9876543210");
        address.setLine1("12 MG Road");
        address.setCity("Bengaluru");
        address.setState("Karnataka");
        address.setPostalCode("560001");
        address.setCountry("India");
        address.setCreatedAt(LocalDateTime.now());
        address = addressRepo.save(address);

        Cart cart = new Cart();
        cart.setUser(user);
        cart.setItems(new ArrayList<>());
        for (Product product : products) {
            CartItem item = new CartItem();
            item.setCart(cart);
            item.setProduct(product);
            item.setQuantity(quantity);
            cart.getItems().add(item);
        }
        cartRepo.save(cart);

        PlaceOrderRequest request = new PlaceOrderRequest();
        request.setAddressId(address.getId());
        return new Buyer(user.getUsername(), request);
    }

    /** Creates the buyers (all at once, to save time) and returns one checkout for each. */
    private List<Callable<Object>> buyers(int count, IntFunction<Buyer> create) throws Exception {
        List<Callable<Object>> creations = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int index = i;
            creations.add(() -> create.apply(index));
        }
        List<Callable<Object>> checkouts = new ArrayList<>();
        for (Object created : together(creations)) {
            if (created instanceof Exception e) throw e;
            checkouts.add(() -> place((Buyer) created));
        }
        return checkouts;
    }

    private OrderResponse place(Buyer buyer) {
        return orderService.placeOrder(buyer.username(), buyer.request(), key());
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    /** Runs all tasks at once and returns each result, or the exception it threw. */
    private static List<Object> together(List<Callable<Object>> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        return task.call();
                    } catch (Exception e) {
                        return e;
                    }
                }));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) results.add(future.get());
            return results;
        }
    }

    private int stock(Product product) {
        return jdbc.queryForObject(
            "select quantity from product where id = ?", Integer.class, product.getId()
        );
    }

    private boolean available(Product product) {
        return jdbc.queryForObject(
            "select available from product where id = ?", Boolean.class, product.getId()
        );
    }

    private int orders(Product product, String... statuses) {
        String in = "'" + String.join("','", statuses) + "'";
        return jdbc.queryForObject(
            "select count(*) from orders o join order_item i on i.order_id = o.id " +
                "where i.product_id = ? and o.status in (" + in + ")",
            Integer.class,
            product.getId()
        );
    }

    private int allOrders(Product product) {
        return jdbc.queryForObject(
            "select count(*) from order_item where product_id = ?", Integer.class, product.getId()
        );
    }

    private List<String> refundStatuses(String paymentId) {
        return jdbc.queryForList(
            "select status from refunds where razorpay_payment_id = ?", String.class, paymentId
        );
    }

    // ---------- never oversells ----------

    @Test
    void fiveHundredBuyersForTenItemsGetExactlyTenOrders() throws Exception {
        Product product = product(10);
        List<Callable<Object>> buyers = buyers(500, i -> buyer(product));

        List<Object> results = together(buyers);

        assertThat(results).filteredOn(OrderResponse.class::isInstance).hasSize(10);
        assertThat(results)
            .filteredOn(BusinessException.class::isInstance)
            .hasSize(490)
            .allSatisfy(e -> assertThat((Exception) e).hasMessageContaining("out of stock"));
        assertThat(stock(product)).isZero();
        assertThat(available(product)).isFalse();
        // The 490 refused buyers left nothing behind.
        assertThat(allOrders(product)).isEqualTo(10);
        assertThat(calledInsideTransaction).isFalse();
    }

    @Test
    void theRushDemoSellsExactlyItsTenUnitsAndStaysOutOfTheShop() throws Exception {
        long productsBefore = productRepo.countByActiveTrue();
        long ordersBefore = orderRepo.count();

        RushResult result = rushService.run();

        assertThat(result.won()).isEqualTo(10);
        assertThat(result.refused()).isEqualTo(190);
        assertThat(result.failed()).isZero();
        assertThat(result.oversold()).isZero();
        assertThat(result.stockLeft()).isZero();
        assertThat(result.answers()).hasSize(200);
        assertThat(rushService.latest()).contains(result);

        // The shop does not list it, count it or sell it.
        Product rushProduct = productRepo.findFirstByDemoTrue().orElseThrow();
        assertThat(productRepo.countByActiveTrue()).isEqualTo(productsBefore);
        assertThat(productService.searchProducts("Rush Duck")).isEmpty();
        assertThat(orderRepo.count()).isEqualTo(ordersBefore);
        Buyer buyer = buyer(rushProduct);
        assertThatThrownBy(() -> place(buyer)).isInstanceOf(BusinessException.class);
    }

    @Test
    void onlyOneRushRunsAtATime() throws Exception {
        List<Object> results = together(List.of(rushService::run, rushService::run, rushService::run));

        assertThat(results).filteredOn(RushResult.class::isInstance).hasSize(1);
        assertThat(results).filteredOn(BusyException.class::isInstance).hasSize(2);
        assertThat(rushService.run().won()).as("free again afterwards").isEqualTo(10);
    }

    @Test
    void buyersWantingSeveralUnitsCannotTakeMoreThanAreLeft() throws Exception {
        Product product = product(10);
        List<Callable<Object>> buyers = buyers(50, i -> buyer(3, product));

        List<Object> results = together(buyers);

        // Three orders of 3; the last unit is not enough for a fourth and stays on sale.
        assertThat(results).filteredOn(OrderResponse.class::isInstance).hasSize(3);
        assertThat(results)
            .filteredOn(BusinessException.class::isInstance)
            .hasSize(47)
            .allSatisfy(e -> assertThat((Exception) e).hasMessageContaining("out of stock"));
        assertThat(stock(product)).isEqualTo(1);
        assertThat(available(product)).isTrue();
    }

    @Test
    void buyersOfTheSameTwoItemsInOppositeOrderDoNotDeadlock() throws Exception {
        Product a = product(100);
        Product b = product(100);
        List<Callable<Object>> buyers = buyers(100, i -> i % 2 == 0 ? buyer(a, b) : buyer(b, a));

        assertThat(together(buyers)).allMatch(OrderResponse.class::isInstance);
        assertThat(stock(a)).isZero();
        assertThat(stock(b)).isZero();
    }

    @Test
    void theDatabaseItselfRefusesNegativeStock() {
        Product product = product(1);
        assertThatThrownBy(() ->
            jdbc.update("update product set quantity = -1 where id = ?", product.getId())
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void adminEditsDoNotBringSoldUnitsBack() throws Exception {
        Product product = product(50);
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            Buyer buyer = buyer(product);
            tasks.add(() -> place(buyer));
        }
        for (int i = 0; i < 10; i++) {
            // Each form was opened at 50 in stock and only changes the text.
            Product edit = new Product(
                product.getId(), "Renamed " + i, "d", "b", new BigDecimal("100.00"),
                Product.ProductCategory.TOYS_GAMES, new Date(), true, 50, null
            );
            tasks.add(() -> productService.updateProduct(edit, 50));
        }

        assertThat(together(tasks)).noneMatch(Exception.class::isInstance);
        assertThat(stock(product)).isEqualTo(10);
    }

    // ---------- one request, one order ----------

    @Test
    void aRepeatedOrderRequestCreatesOneOrder() throws Exception {
        Product product = product(1); // the copies must not see "out of stock" either
        Buyer buyer = buyer(product);
        String key = key();
        List<Callable<Object>> copies = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            copies.add(() -> orderService.placeOrder(buyer.username(), buyer.request(), key));
        }

        List<Object> results = together(copies);

        assertThat(results).allMatch(OrderResponse.class::isInstance);
        assertThat(results).extracting(r -> ((OrderResponse) r).id()).containsOnly(
            ((OrderResponse) results.get(0)).id()
        );
        assertThat(results)
            .extracting(r -> ((OrderResponse) r).razorpayOrderId())
            .doesNotContainNull()
            .containsOnly(((OrderResponse) results.get(0)).razorpayOrderId());
        assertThat(allOrders(product)).isEqualTo(1);
        assertThat(stock(product)).isZero();
    }

    @Test
    void whenRazorpayIsDownStockGoesBackAndTheSameKeyWorksLater() throws Exception {
        Product product = product(1);
        Buyer buyer = buyer(product);
        String key = key();
        doThrow(new RazorpayException("down"))
            .when(paymentService).createRazorpayOrder(any(), anyString());

        assertThatThrownBy(() -> orderService.placeOrder(buyer.username(), buyer.request(), key))
            .isInstanceOf(PaymentGatewayException.class);
        assertThat(stock(product)).isEqualTo(1);
        assertThat(available(product)).isTrue();
        assertThat(orders(product, "PENDING")).isZero();

        doReturn("order_back").when(paymentService).createRazorpayOrder(any(), anyString());
        assertThat(orderService.placeOrder(buyer.username(), buyer.request(), key).razorpayOrderId())
            .isEqualTo("order_back");
        assertThat(stock(product)).isZero();
    }

    // ---------- payment against expiry and cancel ----------

    @Test
    void paymentRacingWithExpiryNeverLeavesAMixedState() throws Exception {
        raceWithPayment("EXPIRED", (order, buyer) -> orderService.expireOrder(order.id()));
    }

    @Test
    void paymentRacingWithCancelNeverLeavesAMixedState() throws Exception {
        raceWithPayment("CANCELLED", (order, buyer) ->
            orderService.cancelOrder(order.id(), buyer.username())
        );
    }

    private interface Rival {
        Object run(OrderResponse order, Buyer buyer);
    }

    private void raceWithPayment(String rivalStatus, Rival rival) throws Exception {
        int rounds = 60;
        Product product = product(rounds);
        List<Callable<Object>> tasks = new ArrayList<>();
        List<OrderResponse> placed = new ArrayList<>();
        for (int i = 0; i < rounds; i++) {
            Buyer buyer = buyer(product);
            OrderResponse order = place(buyer);
            placed.add(order);
            tasks.add(() -> {
                orderService.processSuccessfulPayment(
                    order.razorpayOrderId(), "pay_" + order.id(), buyer.username()
                );
                return "paid";
            });
            tasks.add(() -> rival.run(order, buyer));
        }
        assertThat(stock(product)).isZero();

        // The buyer whose order is gone is told so; nobody sees any other error.
        assertThat(together(tasks))
            .filteredOn(Exception.class::isInstance)
            .allMatch(BusinessException.class::isInstance);

        int released = 0;
        for (OrderResponse order : placed) {
            String status = jdbc.queryForObject(
                "select status from orders where id = ?", String.class, order.id()
            );
            assertThat(status).isIn("PAID", rivalStatus);
            if (status.equals("PAID")) {
                assertThat(refundStatuses("pay_" + order.id())).isEmpty();
            } else {
                released++;
                assertThat(refundStatuses("pay_" + order.id())).containsExactly("DONE");
            }
        }
        // Stock is back for exactly the orders that are gone, and only for those.
        assertThat(stock(product)).isEqualTo(released);
        assertThat(calledInsideTransaction).isFalse();
    }

    // ---------- buy now ----------

    @Test
    void buyNowOrdersOneUnitOfThatProductAndLeavesTheCartAlone() {
        Product inCart = product(5);
        Product wanted = product(5);
        Buyer buyer = buyer(3, inCart);
        buyer.request().setProductId(wanted.getId());

        OrderResponse order = place(buyer);
        jobRunner.run(Job.payment(order.razorpayOrderId(), "pay_" + order.id()));

        assertThat(orderStatus(order)).isEqualTo("PAID");
        assertThat(order.totalAmount()).isEqualByComparingTo("100.00");
        assertThat(stock(wanted)).isEqualTo(4);
        assertThat(stock(inCart)).isEqualTo(5);
        assertThat(cartUnits(buyer)).isEqualTo(3);
    }

    @Test
    void payingForACartOrderStillEmptiesTheCart() {
        Buyer buyer = buyer(2, product(5));

        OrderResponse order = place(buyer);
        jobRunner.run(Job.payment(order.razorpayOrderId(), "pay_" + order.id()));

        assertThat(cartUnits(buyer)).isZero();
    }

    @Test
    void buyNowRefusesASoldOutProductAndWorksWithAnEmptyCart() {
        Product last = product(1);
        Buyer first = buyer();
        first.request().setProductId(last.getId());
        Buyer second = buyer();
        second.request().setProductId(last.getId());

        assertThat(place(first).status()).isEqualTo(OrderStatus.PENDING);
        assertThatThrownBy(() -> place(second)).isInstanceOf(BusinessException.class);
        assertThat(stock(last)).isZero();
    }

    private int cartUnits(Buyer buyer) {
        return jdbc.queryForObject(
            "select coalesce(sum(i.quantity), 0) from cart_item i join cart c on c.id = i.cart_id" +
                " join users u on u.id = c.user_id where u.username = ?",
            Integer.class,
            buyer.username()
        );
    }

    // ---------- payments reported by Razorpay ----------

    @Test
    void anOrderCompletesWhenTheBuyerClosesTheBrowserAfterPaying() {
        Product product = product(2);
        Buyer buyer = buyer(product);
        OrderResponse order = place(buyer);
        Job paid = Job.payment(order.razorpayOrderId(), "pay_" + order.id());

        jobRunner.run(paid);
        jobRunner.run(paid); // Razorpay may send an event more than once.

        assertThat(orderStatus(order)).isEqualTo("PAID");
        assertThat(refundStatuses("pay_" + order.id())).isEmpty();
        assertThat(stock(product)).isEqualTo(1);
    }

    @Test
    void theBrowserAndRazorpayReportingOnePaymentAtOncePayTheOrderOnce() throws Exception {
        Product product = product(2);
        Buyer buyer = buyer(product);
        OrderResponse order = place(buyer);
        String payment = "pay_" + order.id();

        List<Callable<Object>> reports = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            reports.add(() -> {
                jobRunner.run(Job.payment(order.razorpayOrderId(), payment));
                return true;
            });
            reports.add(() -> {
                orderService.processSuccessfulPayment(
                    order.razorpayOrderId(), payment, buyer.username()
                );
                return true;
            });
        }

        assertThat(together(reports)).containsOnly(true);
        assertThat(orderStatus(order)).isEqualTo("PAID");
        assertThat(refundStatuses(payment)).isEmpty();
    }

    @Test
    void aPaymentReportedAfterTheOrderExpiredIsRefundedOnce() {
        Product product = product(1);
        OrderResponse order = place(buyer(product));
        String payment = "pay_" + order.id();
        jobRunner.run(Job.expireOrder(order.id()));

        jobRunner.run(Job.payment(order.razorpayOrderId(), payment));
        jobRunner.run(Job.payment(order.razorpayOrderId(), payment));

        assertThat(orderStatus(order)).isEqualTo("EXPIRED");
        assertThat(refundStatuses(payment)).containsExactly("DONE");
        assertThat(stock(product)).isEqualTo(1);
    }

    // The timer for an order fires whether or not it was paid.
    @Test
    void theExpiryTimerLeavesAPaidOrderAlone() {
        Product product = product(1);
        OrderResponse order = place(buyer(product));
        jobRunner.run(Job.payment(order.razorpayOrderId(), "pay_" + order.id()));

        jobRunner.run(Job.expireOrder(order.id()));

        assertThat(orderStatus(order)).isEqualTo("PAID");
        assertThat(stock(product)).isZero();
    }

    private String orderStatus(OrderResponse order) {
        return orderRepo.findById(order.id()).orElseThrow().getStatus().name();
    }

    // ---------- login limit ----------

    @Test
    void theSharedLimitLetsExactlyTheAllowedNumberThrough() throws Exception {
        String key = "auth:" + UUID.randomUUID();
        List<Callable<Object>> logins = new ArrayList<>();
        for (int i = 0; i < 30; i++) logins.add(() -> rateLimiter.allow(key, 10));

        List<Object> answers = together(logins);

        // More than ten only if the minute changed during the test.
        assertThat(answers.stream().filter(Boolean.TRUE::equals).count()).isIn(10L, 20L);
        jdbc.update("update rate_limit set window_start = 0 where id = ?", key);
        assertThat(rateLimiter.allow(key, 10)).as("next minute").isTrue();
        jdbc.update("update rate_limit set window_start = 0 where id = ?", key);
        assertThat(rateLimiter.deleteOld()).isPositive();
    }

    // ---------- refunds ----------

    @Test
    void aFailedRefundIsKeptAndRetriedUntilItWorks() {
        Product product = product(1);
        Buyer buyer = buyer(product);
        OrderResponse order = place(buyer);
        String payment = "pay_" + order.id();
        orderService.processSuccessfulPayment(order.razorpayOrderId(), payment, buyer.username());

        doReturn(false).when(paymentService).refund(anyString(), any());
        orderService.cancelOrder(order.id(), buyer.username());
        assertThat(refundStatuses(payment)).containsExactly("PENDING");

        doReturn(true).when(paymentService).refund(anyString(), any());
        refundService.retryDue();
        assertThat(refundStatuses(payment)).as("waits before trying again").containsExactly("PENDING");

        jdbc.update(
            "update refunds set next_attempt_at = now() - interval '1 second' where razorpay_payment_id = ?",
            payment
        );
        assertThat(refundService.retryDue()).isEqualTo(1);
        assertThat(refundStatuses(payment)).containsExactly("DONE");
    }

    @Test
    void manyWorkersSendOneRefundOnce() throws Exception {
        Product product = product(1);
        Buyer buyer = buyer(product);
        OrderResponse order = place(buyer);
        String payment = "pay_" + order.id();
        orderService.processSuccessfulPayment(order.razorpayOrderId(), payment, buyer.username());
        doReturn(false).when(paymentService).refund(anyString(), any());
        orderService.cancelOrder(order.id(), buyer.username());
        jdbc.update(
            "update refunds set next_attempt_at = now() - interval '1 second' where razorpay_payment_id = ?",
            payment
        );

        AtomicInteger calls = new AtomicInteger();
        doAnswer(i -> {
            calls.incrementAndGet();
            return true;
        }).when(paymentService).refund(anyString(), any());
        List<Callable<Object>> workers = new ArrayList<>();
        for (int i = 0; i < 10; i++) workers.add(() -> refundService.attempt(payment));

        assertThat(together(workers)).containsOnlyOnce(true);
        assertThat(calls).hasValue(1);
    }

    // ---------- returned stock ----------

    @Test
    void returnedStockReopensASoldOutProductButNotOneAnAdminSwitchedOff() {
        Product soldOut = product(1);
        Buyer first = buyer(soldOut);
        OrderResponse firstOrder = place(first);
        assertThat(available(soldOut)).isFalse();
        orderService.cancelOrder(firstOrder.id(), first.username());
        assertThat(available(soldOut)).isTrue();
        assertThat(stock(soldOut)).isEqualTo(1);

        Product switchedOff = product(5);
        Buyer second = buyer(switchedOff);
        OrderResponse secondOrder = place(second);
        Product off = new Product(
            switchedOff.getId(), "Off", "d", "b", new BigDecimal("100.00"),
            Product.ProductCategory.TOYS_GAMES, new Date(), false, 4, null
        );
        productService.updateProduct(off, 4);
        orderService.cancelOrder(secondOrder.id(), second.username());
        assertThat(available(switchedOff)).isFalse();
    }

    // ---------- sign-in tokens ----------

    @Test
    void refreshTokensAreHashedReplacedAndRevokedOnReuse() throws Exception {
        Long userId = userRepo.findByUsername(buyer().username()).orElseThrow().getId();
        String first = refreshTokenService.createRefreshToken(userId);
        assertThat(
            jdbc.queryForList(
                "select token_hash from refresh_tokens where user_id = ?", String.class, userId
            )
        ).hasSize(1).doesNotContain(first);

        // Several tabs refreshing at once all stay signed in.
        List<Callable<Object>> tabs = new ArrayList<>();
        for (int i = 0; i < 5; i++) tabs.add(() -> refreshTokenService.rotate(first).isPresent());
        assertThat(together(tabs)).containsOnly(true);

        // The first token shows up again much later: end the session for everyone.
        jdbc.update(
            "update refresh_tokens set rotated_at = now() - interval '5 minutes' " +
                "where user_id = ? and rotated_at is not null",
            userId
        );
        assertThat(refreshTokenService.rotate(first)).isEmpty();
        assertThat(
            jdbc.queryForObject(
                "select count(*) from refresh_tokens where user_id = ?", Integer.class, userId
            )
        ).isZero();
    }
}
