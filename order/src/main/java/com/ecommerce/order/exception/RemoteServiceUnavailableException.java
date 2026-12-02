package com.ecommerce.order.exception;

public class RemoteServiceUnavailableException extends RuntimeException {
    public RemoteServiceUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    public RemoteServiceUnavailableException(String message) {
        super(message);
    }
}
