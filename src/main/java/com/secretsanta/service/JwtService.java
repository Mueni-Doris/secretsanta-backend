package com.secretsanta.service;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.security.Key;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);

    @Value("${jwt.secret}")
    private String secret;

    @Value("${jwt.expiration}")
    private long expiration;

    @Value("${jwt.issuer:secretsanta-backend}")
    private String issuer;

    private Key getKey() {
        return Keys.hmacShaKeyFor(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    // Generate JWT token containing userId, email and (optional) eventId.
    //
    // A HashMap is used instead of Map.of because Map.of throws a
    // NullPointerException when any value is null — a participant may not be
    // attached to an event yet, so eventId can legitimately be null here.
    // Map.of() therefore used to surface as a 5xx on the login response.
    public String generateToken(Long userId, String email, Long eventId) {
        try {
            Map<String, Object> claims = new HashMap<>();
            claims.put("userId", userId);
            claims.put("email", email);
            claims.put("eventId", eventId);

            return Jwts.builder()
                    .setClaims(claims)
                    .setSubject(email)
                    .setIssuer(issuer)
                    .setIssuedAt(new Date())
                    .setExpiration(new Date(System.currentTimeMillis() + expiration))
                    .signWith(getKey(), SignatureAlgorithm.HS256)
                    .compact();
        } catch (Exception e) {
            log.error("JWT generation failed for userId={} eventId={}", userId, eventId, e);
            throw new RuntimeException("JWT generation failed: " + e.getMessage());
        }
    }

    // Extract all claims from token
    public Claims extractClaims(String token) {
        return Jwts.parserBuilder()
                .setSigningKey(getKey())
                .requireIssuer(issuer)
                .build()
                .parseClaimsJws(token)
                .getBody();
    }

    public String extractEmail(String token) {
        return extractClaims(token).getSubject();
    }

    public Long extractUserId(String token) {
        Object userId = extractClaims(token).get("userId");
        return userId instanceof Number number ? number.longValue() : null;
    }

    /** May return null when the token has no event attached. */
    public Long extractEventId(String token) {
        Object eventId = extractClaims(token).get("eventId");
        return eventId instanceof Number number ? number.longValue() : null;
    }

    public boolean isTokenValid(String token) {
        return checkToken(token) == TokenState.VALID;
    }

    /**
     * Distinguishes an expired token from a malformed/forged one so the caller can
     * return an informative error instead of a blanket "invalid token".
     */
    public TokenState checkToken(String token) {
        if (token == null || token.isBlank()) {
            return TokenState.INVALID;
        }

        try {
            extractClaims(token);
            return TokenState.VALID;
        } catch (ExpiredJwtException e) {
            return TokenState.EXPIRED;
        } catch (JwtException | IllegalArgumentException e) {
            return TokenState.INVALID;
        }
    }

    public enum TokenState {
        VALID,
        EXPIRED,
        INVALID
    }
}
