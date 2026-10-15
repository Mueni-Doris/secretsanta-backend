package com.secretsanta.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

/**
 * Builds the shared {@code { "error": "...", "code": "..." }} response payload
 * so every
 * controller returns the same, frontend-friendly error shape in a single place.
 */
public final class ApiErrors {

    private ApiErrors() {
    }

    public static ResponseEntity<Map<String, String>> of(HttpStatus status, String message, String code) {
        return ResponseEntity.status(status).body(Map.of("error", message, "code", code));
    }

    // ── 400 ──────────────────────────────────────────────────────────────────

    public static ResponseEntity<Map<String, String>> badRequest(String message) {
        return of(HttpStatus.BAD_REQUEST, message, "VALIDATION_ERROR");
    }

    // ── 401 ──────────────────────────────────────────────────────────────────

    public static ResponseEntity<Map<String, String>> invalidCredentials() {
        return of(HttpStatus.UNAUTHORIZED, "Invalid email or password.", "INVALID_CREDENTIALS");
    }

    public static ResponseEntity<Map<String, String>> unauthorized(String message, String code) {
        return of(HttpStatus.UNAUTHORIZED, message, code);
    }

    public static ResponseEntity<Map<String, String>> tokenExpired() {
        return of(HttpStatus.UNAUTHORIZED, "Your session has expired. Please sign in again.", "TOKEN_EXPIRED");
    }

    public static ResponseEntity<Map<String, String>> tokenInvalid() {
        return of(HttpStatus.UNAUTHORIZED, "Invalid authentication token.", "TOKEN_INVALID");
    }

    // ── 403 ──────────────────────────────────────────────────────────────────

    public static ResponseEntity<Map<String, String>> forbidden(String message) {
        return of(HttpStatus.FORBIDDEN, message, "FORBIDDEN");
    }

    // ── 404 ──────────────────────────────────────────────────────────────────

    public static ResponseEntity<Map<String, String>> notFound(String message) {
        return of(HttpStatus.NOT_FOUND, message, "NOT_FOUND");
    }

    // ── 409 ──────────────────────────────────────────────────────────────────

    public static ResponseEntity<Map<String, String>> conflict(String message, String code) {
        return of(HttpStatus.CONFLICT, message, code);
    }

    // ── 429 ──────────────────────────────────────────────────────────────────

    public static ResponseEntity<Map<String, String>> tooManyRequests(String message) {
        return of(HttpStatus.TOO_MANY_REQUESTS, message, "RATE_LIMITED");
    }
}
