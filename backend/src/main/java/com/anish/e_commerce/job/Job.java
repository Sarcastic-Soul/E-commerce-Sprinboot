package com.anish.e_commerce.job;

/**
 * Work done outside a request. It travels as JSON on the queue, so it carries ids
 * only: no names, addresses or other buyer data. Unused fields are null.
 */
public record Job(Type type, Long orderId, String razorpayOrderId, String paymentId) {

    public enum Type {
        /** Razorpay says this order was paid. */
        PAYMENT,
        /** Send a refund that is already recorded. */
        REFUND,
        /** Release the stock of an order nobody paid for. */
        EXPIRE_ORDER,
        /** Catch whatever the other jobs missed, and delete old rows. */
        HOUSEKEEPING,
    }

    public static Job payment(String razorpayOrderId, String paymentId) {
        return new Job(Type.PAYMENT, null, razorpayOrderId, paymentId);
    }

    public static Job refund(String paymentId) {
        return new Job(Type.REFUND, null, null, paymentId);
    }

    public static Job expireOrder(Long orderId) {
        return new Job(Type.EXPIRE_ORDER, orderId, null, null);
    }

    public static Job housekeeping() {
        return new Job(Type.HOUSEKEEPING, null, null, null);
    }
}
