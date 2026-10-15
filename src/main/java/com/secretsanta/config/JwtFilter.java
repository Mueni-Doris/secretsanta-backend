package com.secretsanta.config;

import com.secretsanta.model.Participant;
import com.secretsanta.repository.ParticipantRepository;
import com.secretsanta.service.JwtService;
import com.secretsanta.service.JwtService.TokenState;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;


@Component
public class JwtFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    private final ParticipantRepository participantRepo;

    public JwtFilter(JwtService jwtService, ParticipantRepository participantRepo) {
        this.jwtService = jwtService;
        this.participantRepo = participantRepo;
    }

    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain
    ) throws ServletException, IOException {

        String path = request.getRequestURI();

        if (request.getMethod().equals("OPTIONS")) {
            chain.doFilter(request, response);
            return;
        }

        // Public endpoints: health, login, invites and the password setup/reset flow.
        if (isPublicEndpoint(request, path)) {
            chain.doFilter(request, response);
            return;
        }

        String authHeader = request.getHeader("Authorization");

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            unauthorized(response, "No token provided", "TOKEN_MISSING");
            return;
        }

        String token = authHeader.substring(7);

        // Distinguish an expired token from a malformed/forged one.
        TokenState state = jwtService.checkToken(token);
        if (state == TokenState.EXPIRED) {
            unauthorized(response, "Your session has expired. Please sign in again.", "TOKEN_EXPIRED");
            return;
        }
        if (state != TokenState.VALID) {
            unauthorized(response, "Invalid authentication token.", "TOKEN_INVALID");
            return;
        }

        Long userId = jwtService.extractUserId(token);
        String email = jwtService.extractEmail(token);
        Long eventId = jwtService.extractEventId(token);

        if (userId == null) {
            unauthorized(response, "Invalid authentication token.", "TOKEN_INVALID");
            return;
        }

        Participant participant = participantRepo.findById(userId).orElse(null);
        if (participant == null) {
            unauthorized(response, "Your account is no longer available.", "USER_NOT_FOUND");
            return;
        }

        // The token must still describe a real account. eventId inside the token is
        // only the *initially active* event; a user may belong to several events and
        // switch the active one client-side, so we validate the event against the
        // user's memberships (below) instead of requiring an exact token match.
        if (!equalsIgnoreCaseNullable(email, participant.getEmail())) {
            unauthorized(response, "Your session is out of date. Please sign in again.", "TOKEN_STALE");
            return;
        }

        // eventId may be null (a participant not yet attached to an event). When set,
        // it must be an event this user actually belongs to.
        if (eventId != null && !participantRepo.findAllByEmailIgnoreCase(email).stream()
                .anyMatch(p -> eventId.equals(p.getEventId()))) {
            unauthorized(response, "You do not have access to this event.", "EVENT_FORBIDDEN");
            return;
        }

        request.setAttribute("userId", userId);
        request.setAttribute("email", email);
        request.setAttribute("eventId", eventId);

        chain.doFilter(request, response);
    }

    private boolean isPublicEndpoint(HttpServletRequest request, String path) {
        if (path.equals("/api/health")) {
            return true;
        }

        // Anyone can create an event, log in, or complete the invite / password flows.
        if (path.equals("/api/events") && request.getMethod().equals("POST")) {
            return true;
        }

        return switch (path) {
            case "/api/auth/login",
                 "/api/auth/accept-invite",
                 "/api/auth/set-password",
                 "/api/auth/forgot-password",
                 "/api/auth/reset-password" -> true;
            default -> false;
        };
    }

    private static boolean equalsIgnoreCaseNullable(String a, String b) {
        if (a == null || b == null) {
            return a == b;
        }
        return a.equalsIgnoreCase(b);
    }

    private void unauthorized(HttpServletResponse response, String message, String code) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"error\":\"" + message + "\",\"code\":\"" + code + "\"}"
        );
    }
}
