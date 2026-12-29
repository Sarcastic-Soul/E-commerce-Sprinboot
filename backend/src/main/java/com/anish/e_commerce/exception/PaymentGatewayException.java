package com.anish.e_commerce.exception;

/** Razorpay could not be reached or refused the request; nothing was charged. */
public class PaymentGatewayException extends RuntimeException {

    public PaymentGatewayException(String message, Throwable cause) {
        super(message, cause);
    }
}
