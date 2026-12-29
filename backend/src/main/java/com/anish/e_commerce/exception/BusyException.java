package com.anish.e_commerce.exception;

/** Not now, but later: answered with a 429. */
public class BusyException extends RuntimeException {

    public BusyException(String message) {
        super(message);
    }
}
