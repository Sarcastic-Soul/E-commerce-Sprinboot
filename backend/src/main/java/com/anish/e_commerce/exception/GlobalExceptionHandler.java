package com.anish.e_commerce.exception;

import com.anish.e_commerce.dto.ApiErrorResponse;
import com.anish.e_commerce.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    // Handle @Valid Validation Errors
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidationExceptions(
        MethodArgumentNotValidException ex,
        HttpServletRequest request
    ) {
        Map<String, String> errors = new HashMap<>();
        ex
            .getBindingResult()
            .getAllErrors()
            .forEach(error -> {
                String fieldName = ((FieldError) error).getField();
                String errorMessage = error.getDefaultMessage();
                errors.put(fieldName, errorMessage);
            });

        ApiErrorResponse response = buildErrorResponse(
            HttpStatus.BAD_REQUEST,
            "Validation Failed",
            errors.toString(),
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, HttpStatus.BAD_REQUEST);
    }

    // Handle Authentication/Security Errors
    @ExceptionHandler(
        { AuthenticationException.class, AccessDeniedException.class }
    )
    public ResponseEntity<ApiErrorResponse> handleSecurityExceptions(
        Exception ex,
        HttpServletRequest request
    ) {
        HttpStatus status =
            ex instanceof AuthenticationException
                ? HttpStatus.UNAUTHORIZED
                : HttpStatus.FORBIDDEN;
        ApiErrorResponse response = buildErrorResponse(
            status,
            status.getReasonPhrase(),
            ex.getMessage(),
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, status);
    }

    // Handle missing entities
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleResourceNotFound(
        ResourceNotFoundException ex,
        HttpServletRequest request
    ) {
        ApiErrorResponse response = buildErrorResponse(
            HttpStatus.NOT_FOUND,
            "Not Found",
            ex.getMessage(),
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, HttpStatus.NOT_FOUND);
    }

    // Unknown URLs and missing static files: a 404, not a logged 500.
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleNoResourceFound(
        NoResourceFoundException ex,
        HttpServletRequest request
    ) {
        ApiErrorResponse response = buildErrorResponse(
            HttpStatus.NOT_FOUND,
            "Not Found",
            "No resource found at this path.",
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, HttpStatus.NOT_FOUND);
    }

    // Handle expected business-rule violations (empty cart, insufficient stock, ...).
    // Anything that is NOT a BusinessException (a plain RuntimeException, an NPE, a
    // bug) falls through to handleGlobalExceptions below and comes back as a 500 —
    // it is not the caller's fault, and its message must not leak to the client.
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiErrorResponse> handleBusinessException(
        BusinessException ex,
        HttpServletRequest request
    ) {
        ApiErrorResponse response = buildErrorResponse(
            HttpStatus.BAD_REQUEST,
            "Bad Request",
            ex.getMessage(),
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiErrorResponse> handleMissingHeader(
        MissingRequestHeaderException ex,
        HttpServletRequest request
    ) {
        ApiErrorResponse response = buildErrorResponse(
            HttpStatus.BAD_REQUEST,
            "Bad Request",
            "Missing header: " + ex.getHeaderName(),
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, HttpStatus.BAD_REQUEST);
    }

    // Too many people changed the same row at once, even after retries. Nothing was
    // saved, so sending the request again is safe.
    @ExceptionHandler(ConcurrencyFailureException.class)
    public ResponseEntity<ApiErrorResponse> handleConflict(
        ConcurrencyFailureException ex,
        HttpServletRequest request
    ) {
        log.warn("Conflict on {}: {}", request.getRequestURI(), ex.getMessage());
        ApiErrorResponse response = buildErrorResponse(
            HttpStatus.CONFLICT,
            "Conflict",
            "This is very busy right now. Please try again.",
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, HttpStatus.CONFLICT);
    }

    @ExceptionHandler(BusyException.class)
    public ResponseEntity<ApiErrorResponse> handleBusy(
        BusyException ex,
        HttpServletRequest request
    ) {
        ApiErrorResponse response = buildErrorResponse(
            HttpStatus.TOO_MANY_REQUESTS,
            "Too Many Requests",
            ex.getMessage(),
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, HttpStatus.TOO_MANY_REQUESTS);
    }

    @ExceptionHandler(PaymentGatewayException.class)
    public ResponseEntity<ApiErrorResponse> handlePaymentGateway(
        PaymentGatewayException ex,
        HttpServletRequest request
    ) {
        log.error("Payment gateway call failed", ex);
        ApiErrorResponse response = buildErrorResponse(
            HttpStatus.BAD_GATEWAY,
            "Bad Gateway",
            ex.getMessage(),
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, HttpStatus.BAD_GATEWAY);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleConstraintViolation(
        ConstraintViolationException ex,
        HttpServletRequest request
    ) {
        ApiErrorResponse response = buildErrorResponse(
            HttpStatus.BAD_REQUEST,
            "Validation Failed",
            ex.getMessage(),
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, HttpStatus.BAD_REQUEST);
    }

    // Malformed JSON, or a value that does not fit its type (e.g. an unknown order
    // status, ?status=BOGUS): the caller's mistake, so a 400 rather than a 500.
    // The parser's own message is not echoed back, since it names internal classes.
    @ExceptionHandler(
        {
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
        }
    )
    public ResponseEntity<ApiErrorResponse> handleUnreadableInput(
        Exception ex,
        HttpServletRequest request
    ) {
        String message =
            ex instanceof MethodArgumentTypeMismatchException mismatch
                ? "Invalid value for parameter '" + mismatch.getName() + "'"
                : "Malformed or invalid request body";
        ApiErrorResponse response = buildErrorResponse(
            HttpStatus.BAD_REQUEST,
            "Bad Request",
            message,
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, HttpStatus.BAD_REQUEST);
    }

    // Right path, wrong HTTP method: a 405, not a logged 500.
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> handleMethodNotSupported(
        HttpRequestMethodNotSupportedException ex,
        HttpServletRequest request
    ) {
        ApiErrorResponse response = buildErrorResponse(
            HttpStatus.METHOD_NOT_ALLOWED,
            "Method Not Allowed",
            ex.getMessage(),
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, HttpStatus.METHOD_NOT_ALLOWED);
    }

    // Fallback for any other unhandled exceptions
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleGlobalExceptions(
        Exception ex,
        HttpServletRequest request
    ) {
        log.error("Unhandled exception occurred: ", ex);
        ApiErrorResponse response = buildErrorResponse(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "Internal Server Error",
            "An unexpected error occurred.",
            request.getRequestURI()
        );
        return new ResponseEntity<>(response, HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private ApiErrorResponse buildErrorResponse(
        HttpStatus status,
        String error,
        String message,
        String path
    ) {
        return ApiErrorResponse.builder()
            .timestamp(LocalDateTime.now())
            .status(status.value())
            .error(error)
            .message(message)
            .path(path)
            .build();
    }
}
