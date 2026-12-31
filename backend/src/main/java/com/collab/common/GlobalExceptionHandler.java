package com.collab.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.LinkedHashMap;
import java.util.Map;

/** Turns every failure into the same JSON shape. Internal details go to the log only. */
@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ApiError(String code, String message, String correlationId, Map<String, String> fieldErrors) {
        public static ApiError of(String code, String message) {
            return new ApiError(code, message, MDC.get("correlationId"), null);
        }
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ApiError> api(ApiException e) {
        return ResponseEntity.status(e.status()).body(ApiError.of(e.code(), e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> invalid(MethodArgumentNotValidException e) {
        Map<String, String> fields = new LinkedHashMap<>();
        e.getBindingResult().getFieldErrors().forEach(f -> fields.putIfAbsent(f.getField(), f.getDefaultMessage()));
        return ResponseEntity.badRequest().body(new ApiError("VALIDATION_FAILED", "Some fields are not valid", MDC.get("correlationId"), fields));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class, HandlerMethodValidationException.class})
    ResponseEntity<ApiError> malformed(Exception e) {
        return ResponseEntity.badRequest().body(ApiError.of("MALFORMED_REQUEST", "The request could not be read"));
    }

    @ExceptionHandler({OptimisticLockingFailureException.class, PessimisticLockingFailureException.class})
    ResponseEntity<ApiError> concurrent(Exception e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiError.of("CONCURRENT_MODIFICATION", "The item was changed by someone else. Reload and try again."));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ApiError> integrity(DataIntegrityViolationException e) {
        String cause = String.valueOf(e.getMostSpecificCause().getMessage());
        if (cause.contains("file_entries_unique_name")) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiError.of("NAME_CONFLICT", "An item with this name already exists here"));
        }
        if (cause.contains("storage_quotas_within_limit")) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiError.of("QUOTA_EXCEEDED", "There is not enough storage left in this workspace"));
        }
        log.warn("Integrity violation: {}", cause.lines().findFirst().orElse(""));
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiError.of("CONFLICT", "The request conflicts with existing data"));
    }

    @ExceptionHandler({DataAccessResourceFailureException.class, RedisConnectionFailureException.class, CannotCreateTransactionException.class, StorageUnavailableException.class})
    ResponseEntity<ApiError> unavailable(Exception e) {
        log.error("Dependency unavailable", e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "5")
                .body(ApiError.of("SERVICE_UNAVAILABLE", "A required service is temporarily unavailable. Try again shortly."));
    }

    /** The client went away while a file was streaming; there is nobody to answer. */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    void clientGone() { }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> other(Exception e, HttpServletRequest request) {
        if (e instanceof ErrorResponse known) {
            HttpStatus status = HttpStatus.valueOf(known.getStatusCode().value());
            return ResponseEntity.status(status).headers(known.getHeaders()).body(ApiError.of(status.name(), status.getReasonPhrase()));
        }
        log.error("Unexpected failure of {} {}", request.getMethod(), request.getRequestURI(), e);
        return ResponseEntity.internalServerError().body(ApiError.of("INTERNAL_ERROR", "Something went wrong. Quote the correlation ID when reporting this."));
    }
}
