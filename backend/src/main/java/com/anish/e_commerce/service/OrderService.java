package com.anish.e_commerce.service;

import com.anish.e_commerce.config.TransactionRetrier;
import com.anish.e_commerce.dto.OrderResponse;
import com.anish.e_commerce.dto.PlaceOrderRequest;
import com.anish.e_commerce.job.Job;
import com.anish.e_commerce.job.JobQueue;
import com.anish.e_commerce.exception.BusinessException;
import com.anish.e_commerce.exception.PaymentGatewayException;
import com.anish.e_commerce.exception.ResourceNotFoundException;
import com.anish.e_commerce.model.*;
import com.anish.e_commerce.repo.OrderRepo;
import com.anish.e_commerce.repo.ProductRepo;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderService {

    /** A PENDING order holds stock; after this long without payment it is released. */
    public static final Duration PENDING_TTL = Duration.ofMinutes(30);

    private final OrderRepo orderRepo;
    private final ProductRepo productRepo;
    private final CartService cartService;
    private final PaymentService paymentService;
    private final AddressService addressService;
    private final CouponService couponService;
    private final NotificationService notificationService;
    private final RefundService refundService;
    private final JobQueue jobs;
    private final TransactionRetrier transactions;

    /**
     * Stock is reserved here, not at payment: two buyers racing for the last unit
     * must not both get as far as paying.
     *
     * Three steps, so no database transaction is open while Razorpay answers:
     * 1. save the order and take the stock, all or nothing;
     * 2. ask Razorpay for a payment order;
     * 3. save its id, or give the stock back if Razorpay failed.
     * If the process dies in between, the order is a normal PENDING one: the same key
     * picks it up again, and otherwise it expires.
     *
     * Quantities change, so the cached catalog is evicted.
     */
    @Caching(
        evict = {
            @CacheEvict(value = "products", allEntries = true),
            @CacheEvict(value = "product", allEntries = true),
        }
    )
    public OrderResponse placeOrder(
        String username,
        PlaceOrderRequest request,
        String idempotencyKey
    ) {
        OrderResponse order = transactions.call(() ->
            orderRepo
                .findByUser_UsernameAndIdempotencyKey(username, idempotencyKey)
                .map(OrderResponse::from)
                .orElseGet(() -> reserve(username, request, idempotencyKey))
        );
        if (order.razorpayOrderId() != null || order.status() != OrderStatus.PENDING) {
            return order; // A repeat of a request that already went through.
        }

        String razorpayOrderId;
        try {
            // The discounted total is what the customer is actually charged.
            razorpayOrderId = paymentService.createRazorpayOrder(
                order.totalAmount(),
                order.id().toString()
            );
        } catch (Exception e) {
            OrderResponse current = transactions.call(() -> releaseUnlessPayable(order.id()));
            if (current.razorpayOrderId() != null) {
                return current; // A copy of this request got through to Razorpay.
            }
            throw new PaymentGatewayException(
                "Could not start the payment. You have not been charged; please try again.",
                e
            );
        }
        // Cart is NOT cleared here. We wait for payment confirmation.
        OrderResponse payable = transactions.call(() -> attachPayment(order.id(), razorpayOrderId));
        jobs.sendAt(Job.expireOrder(order.id()), Instant.now().plus(PENDING_TTL));
        return payable;
    }

    /**
     * The order row goes in before any stock is taken: its unique idempotency key
     * makes a copy of this request wait here, and the busiest rows (the products)
     * stay locked for the shortest time.
     */
    private OrderResponse reserve(
        String username,
        PlaceOrderRequest request,
        String idempotencyKey
    ) {
        Cart cart = cartService.getCartByUsername(username);
        boolean buyNow = request.getProductId() != null;
        List<Line> lines = buyNow
            ? List.of(new Line(findProduct(request.getProductId()), 1))
            : cart.getItems().stream().map(i -> new Line(i.getProduct(), i.getQuantity())).toList();
        if (lines.isEmpty()) {
            throw new BusinessException("Cart is empty");
        }

        Address address = addressService.getOwned(request.getAddressId(), username);

        Order order = new Order();
        order.setUser(cart.getUser());
        order.setIdempotencyKey(idempotencyKey);
        order.setCreatedAt(LocalDateTime.now());
        order.setStatus(OrderStatus.PENDING);
        order.setShippingAddress(ShippingAddress.from(address));
        if (buyNow) {
            order.setBuyNow(true);
        }

        BigDecimal subtotal = BigDecimal.ZERO;
        for (Line line : lines) {
            Product product = line.product();
            if (!product.isInShop()) {
                throw new BusinessException(product.getName() + " is no longer available");
            }
            OrderItem orderItem = new OrderItem();
            orderItem.setOrder(order);
            orderItem.setProduct(product);
            orderItem.setQuantity(line.quantity());
            orderItem.setPriceAtPurchase(product.getPrice());
            order.getItems().add(orderItem);

            subtotal = subtotal.add(
                product.getPrice().multiply(BigDecimal.valueOf(line.quantity()))
            );
        }
        subtotal = subtotal.setScale(2, RoundingMode.HALF_UP);

        BigDecimal discount = BigDecimal.ZERO.setScale(2);
        String code = request.getCouponCode();
        if (code != null && !code.isBlank()) {
            Coupon coupon = couponService.requireApplicable(code, subtotal);
            discount = couponService.discountFor(coupon, subtotal);
            order.setCouponCode(coupon.getCode());
        }

        order.setSubtotal(subtotal);
        order.setDiscount(discount);
        order.setTotalAmount(subtotal.subtract(discount));
        Order saved = orderRepo.save(order);

        for (OrderItem item : inLockOrder(saved)) {
            Product product = item.getProduct();
            // Conditional UPDATE: checks and takes the stock in one statement.
            if (productRepo.reserveStock(product.getId(), item.getQuantity()) == 0) {
                throw new BusinessException(product.getName() + " is out of stock");
            }
            productRepo.markSoldOutIfEmpty(product.getId());
        }
        return OrderResponse.from(saved);
    }

    /** What is being bought: the cart's items, or the one product of a "Buy now". */
    private record Line(Product product, int quantity) {}

    private Product findProduct(int id) {
        return productRepo
            .findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("Product not found with id: " + id));
    }

    /** Keeps the first Razorpay id if two copies of one request both got one. */
    private OrderResponse attachPayment(Long id, String razorpayOrderId) {
        Order order = findOrder(id);
        if (order.getStatus() == OrderStatus.PENDING && order.getRazorpayOrderId() == null) {
            order.setRazorpayOrderId(razorpayOrderId);
            orderRepo.save(order);
        }
        return OrderResponse.from(order);
    }

    /** Undoes step 1. The key is freed so the buyer can press Pay again. */
    private OrderResponse releaseUnlessPayable(Long id) {
        Order order = findOrder(id);
        if (order.getStatus() == OrderStatus.PENDING && order.getRazorpayOrderId() == null) {
            order.setStatus(OrderStatus.REJECTED);
            order.setIdempotencyKey(null);
            restoreStock(order);
            orderRepo.save(order);
        }
        return OrderResponse.from(order);
    }

    /** What a committed change left to do: the refund to send, if any. */
    private record Outcome<T>(T result, String refundPaymentId) {}

    private <T> T settle(Outcome<T> outcome) {
        if (outcome.refundPaymentId() != null) {
            try {
                jobs.send(Job.refund(outcome.refundPaymentId()));
            } catch (RuntimeException e) {
                // The refund is saved, so housekeeping sends it later.
                log.warn("Refund not queued: {}", e.getMessage());
            }
        }
        return outcome.result();
    }

    /**
     * Stock was already reserved at placeOrder; this only commits the order. If the
     * order expired or was cancelled while the buyer was paying, its stock is gone,
     * so the money goes back instead of shipping something we may not have.
     */
    public void processSuccessfulPayment(
        String razorpayOrderId,
        String razorpayPaymentId,
        String username
    ) {
        OrderStatus status = settle(
            transactions.call(() -> recordPayment(razorpayOrderId, razorpayPaymentId, username))
        );
        if (!OrderStatus.PURCHASED.contains(status)) {
            throw new BusinessException(
                "This order is " + status.name().toLowerCase() + "; your payment will be refunded"
            );
        }
    }

    /**
     * The same, but told by Razorpay itself instead of the buyer's browser. Usually
     * the browser was first and there is nothing left to do.
     */
    public void confirmPayment(String razorpayOrderId, String razorpayPaymentId) {
        settle(transactions.call(() -> recordPayment(razorpayOrderId, razorpayPaymentId, null)));
    }

    /** @param username who must own the order; null when Razorpay is the caller */
    private Outcome<OrderStatus> recordPayment(
        String razorpayOrderId,
        String razorpayPaymentId,
        String username
    ) {
        Order order = findByRazorpayOrder(razorpayOrderId, username);

        if (order.getStatus() == OrderStatus.PENDING) {
            order.setStatus(OrderStatus.PAID);
            order.setPaidAt(LocalDateTime.now());
            order.setRazorpayPaymentId(razorpayPaymentId);
            orderRepo.save(order);

            if (order.getCouponCode() != null) {
                couponService.recordUse(order.getCouponCode());
            }
            if (!Boolean.TRUE.equals(order.getBuyNow())) {
                cartService.clearCart(order.getUser().getUsername());
            }
            return new Outcome<>(OrderStatus.PAID, null);
        }

        boolean alreadyPaidByThis =
            OrderStatus.PURCHASED.contains(order.getStatus()) &&
            (order.getRazorpayPaymentId() == null ||
                order.getRazorpayPaymentId().equals(razorpayPaymentId));
        if (alreadyPaidByThis) {
            return new Outcome<>(order.getStatus(), null); // Callback fired twice.
        }
        refundService.request(order, razorpayPaymentId);
        return new Outcome<>(order.getStatus(), razorpayPaymentId);
    }

    @Caching(
        evict = {
            @CacheEvict(value = "products", allEntries = true),
            @CacheEvict(value = "product", allEntries = true),
        }
    )
    public void processFailedPayment(String razorpayOrderId, String username) {
        transactions.call(() -> {
            Order order = findByRazorpayOrder(razorpayOrderId, username);
            if (order.getStatus() == OrderStatus.PENDING) {
                order.setStatus(OrderStatus.REJECTED);
                restoreStock(order);
                orderRepo.save(order);
            }
            return null;
        });
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> getUserOrders(String username) {
        return orderRepo
            .findByUser_UsernameOrderByCreatedAtDesc(username)
            .stream()
            .map(OrderResponse::from)
            .toList();
    }

    /** Owner or admin; anyone else gets the same 404 as a missing id. */
    @Transactional(readOnly = true)
    public OrderResponse getOrder(Long id, String username, boolean isAdmin) {
        Order order = findOrder(id);
        if (!isAdmin && !order.getUser().getUsername().equals(username)) {
            throw notFound(id);
        }
        return OrderResponse.from(order);
    }

    @Caching(
        evict = {
            @CacheEvict(value = "products", allEntries = true),
            @CacheEvict(value = "product", allEntries = true),
        }
    )
    public OrderResponse cancelOrder(Long id, String username) {
        return settle(transactions.call(() -> {
            Order order = findOrder(id);
            if (!order.getUser().getUsername().equals(username)) {
                throw notFound(id);
            }
            if (!order.getStatus().isCancellableByUser()) {
                throw new BusinessException(
                    "Only pending or paid orders can be cancelled (this one is " +
                        order.getStatus() + ")"
                );
            }
            String refundPaymentId = cancel(order);
            notificationService.notifyUser(
                order.getUser(),
                "Your order #" + order.getId() + " has been cancelled."
            );
            return new Outcome<>(OrderResponse.from(orderRepo.save(order)), refundPaymentId);
        }));
    }

    // ---------- admin ----------

    @Transactional(readOnly = true)
    public Page<OrderResponse> listOrders(OrderStatus status, int page, int size) {
        PageRequest pageable = PageRequest.of(
            page,
            size,
            Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))
        );
        Page<Order> orders = status == null
            ? orderRepo.findAll(pageable)
            : orderRepo.findByStatus(status, pageable);
        return orders.map(OrderResponse::from);
    }

    /** Allowed: PAID -> SHIPPED -> DELIVERED, and PAID -> CANCELLED. */
    @Caching(
        evict = {
            @CacheEvict(value = "products", allEntries = true),
            @CacheEvict(value = "product", allEntries = true),
        }
    )
    public OrderResponse updateStatus(Long id, OrderStatus target) {
        return settle(transactions.call(() -> changeStatus(id, target)));
    }

    private Outcome<OrderResponse> changeStatus(Long id, OrderStatus target) {
        String refundPaymentId = null;
        Order order = findOrder(id);
        OrderStatus current = order.getStatus();
        LocalDateTime now = LocalDateTime.now();

        if (current == OrderStatus.PAID && target == OrderStatus.SHIPPED) {
            order.setStatus(OrderStatus.SHIPPED);
            order.setShippedAt(now);
        } else if (current == OrderStatus.SHIPPED && target == OrderStatus.DELIVERED) {
            order.setStatus(OrderStatus.DELIVERED);
            order.setDeliveredAt(now);
        } else if (current == OrderStatus.PAID && target == OrderStatus.CANCELLED) {
            refundPaymentId = cancel(order);
        } else {
            throw new BusinessException(
                "Cannot change order status from " + current + " to " + target
            );
        }

        notificationService.notifyUser(
            order.getUser(),
            "Your order #" + order.getId() + " is now " +
                order.getStatus().name().toLowerCase() + "."
        );
        return new Outcome<>(OrderResponse.from(orderRepo.save(order)), refundPaymentId);
    }

    // ---------- expiry sweep (driven by OrderExpiryJob) ----------

    @Transactional(readOnly = true)
    public List<Long> findStalePendingOrderIds() {
        return orderRepo
            .findByStatusAndCreatedAtBefore(
                OrderStatus.PENDING,
                LocalDateTime.now().minus(PENDING_TTL)
            )
            .stream()
            .map(Order::getId)
            .toList();
    }

    /**
     * One order per transaction, so one failure does not undo the rest. @Version on
     * Order lets only one of a racing payment and this sweep win; the loser runs
     * again and sees what the winner did.
     */
    @Caching(
        evict = {
            @CacheEvict(value = "products", allEntries = true),
            @CacheEvict(value = "product", allEntries = true),
        }
    )
    public boolean expireOrder(Long id) {
        return transactions.call(() -> {
            Order order = orderRepo.findById(id).orElse(null);
            if (order == null || order.getStatus() != OrderStatus.PENDING) {
                return false;
            }
            order.setStatus(OrderStatus.EXPIRED);
            restoreStock(order);
            orderRepo.save(order);
            return true;
        });
    }

    // ---------- helpers ----------

    /**
     * Saves the refund that is owed along with the cancel itself, and returns the
     * payment to refund (null if nothing was paid). Razorpay is called after commit.
     */
    private String cancel(Order order) {
        String refundPaymentId = order.getStatus() == OrderStatus.PAID
            ? order.getRazorpayPaymentId()
            : null;
        if (refundPaymentId != null) {
            refundService.request(order, refundPaymentId);
        }
        order.setStatus(OrderStatus.CANCELLED);
        order.setCancelledAt(LocalDateTime.now());
        restoreStock(order);
        return refundPaymentId;
    }

    private void restoreStock(Order order) {
        for (OrderItem item : inLockOrder(order)) {
            productRepo.restoreStock(item.getProduct().getId(), item.getQuantity());
        }
    }

    /** Everyone locks products in the same order, so two orders cannot deadlock. */
    private static List<OrderItem> inLockOrder(Order order) {
        return order
            .getItems()
            .stream()
            .sorted(Comparator.comparingInt(item -> item.getProduct().getId()))
            .toList();
    }

    private Order findOrder(Long id) {
        return orderRepo.findById(id).orElseThrow(() -> notFound(id));
    }

    private static ResourceNotFoundException notFound(Long id) {
        return new ResourceNotFoundException("Order not found with id: " + id);
    }

    // The payment callbacks are keyed only by the Razorpay order id, which is not a
    // secret — without this check, an authenticated user could complete or fail
    // someone else's order just by guessing/observing that id.
    private Order findByRazorpayOrder(String razorpayOrderId, String username) {
        Order order = orderRepo
            .findByRazorpayOrderId(razorpayOrderId)
            .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        if (username != null && !order.getUser().getUsername().equals(username)) {
            throw new AccessDeniedException("This order does not belong to you.");
        }
        return order;
    }
}
