package com.secretsanta.config;

import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.Map;

/**
 * Translates exceptions into clear, client-safe error payloads.
 *
 * Every response is {@code { "error": "<message>", "code": "<MACHINE_CODE>" }} so the
 * frontend can react to a specific failure instead of showing a generic server error.
 * Stack traces and internal details are never returned to the client — they are only
 * written to the server log.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private static ResponseEntity<Map<String, String>> body(HttpStatus status, String message, String code) {
        return ResponseEntity.status(status).body(Map.of("error", message, "code", code));
    }

    // ── Request validation / malformed input ─────────────────────────────────

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class
    })
    public ResponseEntity<Map<String, String>> handleValidation(Exception exception, HttpServletRequest request) {
        log.warn(
                "validation_error method={} path={} type={} message={}",
                request.getMethod(),
                request.getRequestURI(),
                exception.getClass().getSimpleName(),
                exception.getMessage()
        );

        return body(HttpStatus.BAD_REQUEST, "Invalid request. Please check the submitted values.", "VALIDATION_ERROR");
    }

    // ── Security / data conflicts ────────────────────────────────────────────

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, String>> handleDataIntegrity(
            DataIntegrityViolationException exception,
            HttpServletRequest request
    ) {
        log.warn(
                "data_integrity_violation method={} path={} message={}",
                request.getMethod(),
                request.getRequestURI(),
                exception.getMostSpecificCause().getMessage()
        );

        return body(HttpStatus.CONFLICT, "That record already exists or conflicts with existing data.", "CONFLICT");
    }

    // ── JWT / token problems ─────────────────────────────────────────────────

    @ExceptionHandler(ExpiredJwtException.class)
    public ResponseEntity<Map<String, String>> handleExpiredToken(ExpiredJwtException exception, HttpServletRequest request) {
        log.info("expired_token method={} path={}", request.getMethod(), request.getRequestURI());

        return body(HttpStatus.UNAUTHORIZED, "Your session has expired. Please sign in again.", "TOKEN_EXPIRED");
    }

    @ExceptionHandler(JwtException.class)
    public ResponseEntity<Map<String, String>> handleInvalidToken(JwtException exception, HttpServletRequest request) {
        log.info(
                "invalid_token method={} path={} message={}",
                request.getMethod(),
                request.getRequestURI(),
                exception.getMessage()
        );

        return body(HttpStatus.UNAUTHORIZED, "Invalid authentication token.", "TOKEN_INVALID");
    }

    // ── Everything else ──────────────────────────────────────────────────────

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> handleException(Exception exception, HttpServletRequest request) {
        log.error(
                "unhandled_error method={} path={} remoteAddr={}",
                request.getMethod(),
                request.getRequestURI(),
                request.getRemoteAddr(),
                exception
        );

        // Deliberately generic: never leak stack traces or internal details.
        return body(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong on our side. Please try again.", "INTERNAL_ERROR");
    }
}
