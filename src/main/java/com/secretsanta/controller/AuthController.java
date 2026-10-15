package com.secretsanta.controller;

import com.secretsanta.model.Event;
import com.secretsanta.model.Participant;
import com.secretsanta.repository.EventRepository;
import com.secretsanta.repository.ParticipantRepository;
import com.secretsanta.service.EmailService;
import com.secretsanta.service.JwtService;
import com.secretsanta.service.RateLimitService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCrypt;
import org.springframework.web.bind.annotation.*;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    /** Minimum accepted password length — mirrors the client-side check. */
    private static final int MIN_PASSWORD_LENGTH = 6;

    private final ParticipantRepository participantRepo;
    private final EventRepository eventRepo;
    private final JwtService jwtService;
    private final RateLimitService rateLimitService;
    private final EmailService emailService;
    private final SecureRandom secureRandom = new SecureRandom();

    @Value("${app.frontend-base-url:${FRONTEND_BASE_URL:http://localhost:5173}}")
    private String frontendBaseUrl;

    public AuthController(
            ParticipantRepository participantRepo,
            EventRepository eventRepo,
            JwtService jwtService,
            RateLimitService rateLimitService,
            EmailService emailService
    ) {
        this.participantRepo = participantRepo;
        this.eventRepo = eventRepo;
        this.jwtService = jwtService;
        this.rateLimitService = rateLimitService;
        this.emailService = emailService;
    }

    // =========================
    // ACCEPT INVITE
    // =========================
    @PostMapping("/accept-invite")
    public ResponseEntity<?> acceptInvite(@RequestBody Map<String, String> body, HttpServletRequest request) {

        String inviteToken = body.get("inviteToken");
        String password = body.get("password");
        String name = body.get("name");

        if (!rateLimitService.allow("accept-invite", request.getRemoteAddr(), 10, 60 * 60 * 1000)) {
            return ApiErrors.tooManyRequests("Too many attempts. Please try again later.");
        }

        if (inviteToken == null || inviteToken.isBlank() || password == null) {
            return ApiErrors.badRequest("Invite token and password are required.");
        }

        if (password.length() < MIN_PASSWORD_LENGTH) {
            return ApiErrors.badRequest("Password must be at least " + MIN_PASSWORD_LENGTH + " characters.");
        }

        Participant participant = participantRepo.findByInviteToken(inviteToken)
                .orElse(null);

        if (participant == null) {
            return ApiErrors.unauthorized("This invite link is invalid or has already been used.", "INVITE_INVALID");
        }

        participant.setName(name != null && !name.isBlank() ? name.trim() : participant.getName());

        participant.setPasswordHash(BCrypt.hashpw(password, BCrypt.gensalt()));
        participant.setStatus("Joined");
        participant.setInviteToken(null);

        // If the participant arrived through a "Set Password" link, consume that
        // token too so the same link cannot be replayed.
        participant.setResetPasswordToken(null);
        participant.setResetPasswordExpiresAt(null);

        Participant saved = participantRepo.save(participant);

        String token = jwtService.generateToken(
                saved.getId(),
                saved.getEmail(),
                saved.getEventId()
        );

        // HashMap, not Map.of — saved.getEventId() can be null and Map.of rejects nulls.
        Map<String, Object> response = new HashMap<>();
        response.put("token", token);
        response.put("userId", saved.getId());
        response.put("name", saved.getName());
        response.put("email", saved.getEmail());
        response.put("eventId", saved.getEventId());
        response.put("avatarColor", saved.getAvatarColor() != null ? saved.getAvatarColor() : "#c8453a");

        return ResponseEntity.ok(response);
    }

// =========================
// LOGIN
// =========================
    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody Map<String, String> body, HttpServletRequest request) {

        String email = body.get("email");
        String password = body.get("password");

        if (email != null) {
            email = email.trim().toLowerCase(Locale.ROOT);
        }

        if (!rateLimitService.allow("login", request.getRemoteAddr() + ":" + email, 10, 15 * 60 * 1000)) {
            return ApiErrors.tooManyRequests("Too many attempts. Please try again later.");
        }

        if (email == null || email.isBlank() || password == null || password.isBlank()) {
            return ApiErrors.badRequest("Email and password are required.");
        }

        List<Participant> candidates = participantRepo.findAllByEmailIgnoreCase(email);

        if (candidates.isEmpty()) {
            return ApiErrors.invalidCredentials();
        }

        Participant participant = null;

        for (Participant candidate : candidates) {
            String hash = candidate.getPasswordHash();

            if (hash == null || hash.isBlank()) {
                continue;
            }

            if (!hash.startsWith("$2a$")
                    && !hash.startsWith("$2b$")
                    && !hash.startsWith("$2y$")) {
                continue;
            }

            if (BCrypt.checkpw(password, hash)) {
                participant = candidate;
                break;
            }
        }

        if (participant == null) {
            return ApiErrors.invalidCredentials();
        }

        // eventId may be null for a participant that is not attached to an event yet.
        // JwtService handles nulls safely, so this no longer produces a 5xx.
        String token = jwtService.generateToken(
                participant.getId(),
                participant.getEmail(),
                participant.getEventId()
        );

        // A HashMap (not Map.of) is required here: Map.of rejects null values, and
        // eventId is legitimately null for a participant with no event yet. This was
        // the second half of the login 5xx — it crashed after the token was built.
        Map<String, Object> response = new HashMap<>();
        response.put("token", token);
        response.put("userId", participant.getId());
        response.put("name", participant.getName());
        response.put("email", participant.getEmail());
        response.put("eventId", participant.getEventId());
        response.put("avatarColor", participant.getAvatarColor() != null
                ? participant.getAvatarColor()
                : "#c8453a");

        return ResponseEntity.ok(response);
    }
    // =========================
    // FORGOT PASSWORD
    // =========================
    @PostMapping("/forgot-password")
    public ResponseEntity<?> forgotPassword(@RequestBody Map<String, String> body, HttpServletRequest request) {

        String rawEmail = body.get("email");

        if (rawEmail == null || rawEmail.isBlank()) {
            return ApiErrors.badRequest("Email is required.");
        }

        String email = rawEmail.trim().toLowerCase(Locale.ROOT);

        if (!rateLimitService.allow("forgot-password", request.getRemoteAddr() + ":" + email, 5, 60 * 60 * 1000)) {
            return ApiErrors.tooManyRequests("Too many reset requests. Please try again later.");
        }

        List<Participant> participants = participantRepo.findAllByEmailIgnoreCase(email);

        // Never log the raw email address; only how many accounts matched.
        log.info("Password reset requested, matching accounts={}", participants.size());

        for (Participant p : participants) {
            String token = generateSecureToken();

            p.setResetPasswordToken(token);
            p.setResetPasswordExpiresAt(LocalDateTime.now().plusHours(1));

            participantRepo.save(p);

            String resetLink = frontendBaseUrl + "/reset-password?token=" + token;

            try {
                emailService.sendPasswordReset(
                        p.getEmail(),
                        p.getName(),
                        resetLink
                );
                log.info("Password reset email sent participantId={}", p.getId());
            } catch (Exception e) {
                log.error("Password reset email failed participantId={}", p.getId(), e);
            }
        }

        // Always the same response so the endpoint cannot be used to enumerate accounts.
        return ResponseEntity.ok(Map.of("message", "If that email is registered, a reset link has been sent."));
    }

    // =========================
    // RESET PASSWORD (also used by "Set Password" welcome links)
    // =========================
    @PostMapping("/reset-password")
    public ResponseEntity<?> resetPassword(@RequestBody Map<String, String> body, HttpServletRequest request) {

        String token = body.get("token");
        String password = body.get("password");

        if (!rateLimitService.allow("reset-password", request.getRemoteAddr(), 5, 60 * 60 * 1000)) {
            return ApiErrors.tooManyRequests("Too many attempts. Please try again later.");
        }

        if (token == null || token.isBlank() || password == null) {
            return ApiErrors.badRequest("Token and password are required.");
        }

        if (password.length() < MIN_PASSWORD_LENGTH) {
            return ApiErrors.badRequest("Password must be at least " + MIN_PASSWORD_LENGTH + " characters.");
        }

        Participant participant = participantRepo.findByResetPasswordToken(token).orElse(null);

        if (participant == null) {
            return ApiErrors.tokenInvalid();
        }

        if (participant.getResetPasswordExpiresAt() == null
                || participant.getResetPasswordExpiresAt().isBefore(LocalDateTime.now())) {
            return ApiErrors.tokenExpired();
        }

        participant.setPasswordHash(BCrypt.hashpw(password, BCrypt.gensalt()));

        // Invalidate the token after a successful use so it cannot be replayed.
        participant.setResetPasswordToken(null);
        participant.setResetPasswordExpiresAt(null);

        // Completing password setup also finishes the invite flow.
        if (!"Joined".equals(participant.getStatus())) {
            participant.setStatus("Joined");
            participant.setInviteToken(null);
        }

        participantRepo.save(participant);

        return ResponseEntity.ok(Map.of("message", "Password set successfully. You can now sign in."));
    }

    // =========================
    // ME (SAFE)
    // =========================
    @GetMapping("/me")
    public ResponseEntity<?> me(@RequestHeader(value = "Authorization", required = false) String authHeader) {

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ApiErrors.unauthorized("No token provided.", "TOKEN_MISSING");
        }

        String token = authHeader.substring(7);

        JwtService.TokenState state = jwtService.checkToken(token);
        if (state == JwtService.TokenState.EXPIRED) {
            return ApiErrors.tokenExpired();
        }
        if (state != JwtService.TokenState.VALID) {
            return ApiErrors.tokenInvalid();
        }

        Long userId = jwtService.extractUserId(token);
        if (userId == null) {
            return ApiErrors.tokenInvalid();
        }

        return participantRepo.findById(userId)
                .<ResponseEntity<?>>map(p -> {
                    // HashMap, not Map.of: eventId can be null and Map.of rejects nulls.
                    Map<String, Object> me = new HashMap<>();
                    me.put("userId", p.getId());
                    me.put("name", p.getName());
                    me.put("email", p.getEmail());
                    me.put("eventId", p.getEventId());
                    me.put("avatarColor", p.getAvatarColor() != null ? p.getAvatarColor() : "#c8453a");
                    return ResponseEntity.ok(me);
                })
                .orElse(ApiErrors.unauthorized("Your account is no longer available.", "USER_NOT_FOUND"));
    }

    // =========================
    // SWITCH ACTIVE EVENT
    // A user may belong to several events (one participant row per event, same
    // email). This re-issues a JWT scoped to the chosen event — but only after
    // verifying the user really is a member of it.
    // =========================
    @PostMapping("/switch-event")
    public ResponseEntity<?> switchEvent(@RequestBody Map<String, String> body, HttpServletRequest request) {

        Long userId = (Long) request.getAttribute("userId");
        String email = (String) request.getAttribute("email");

        if (userId == null || email == null) {
            return ApiErrors.unauthorized("Please sign in again.", "TOKEN_MISSING");
        }

        Long eventId = parseLong(body.get("eventId"));
        if (eventId == null) {
            return ApiErrors.badRequest("A valid eventId is required.");
        }

        Participant membership = participantRepo
                .findByEmailIgnoreCaseAndEventId(email, eventId)
                .orElse(null);

        // Only events the user actually belongs to can be activated.
        if (membership == null) {
            return ApiErrors.forbidden("You do not have access to this event.");
        }

        String token = jwtService.generateToken(
                membership.getId(),
                membership.getEmail(),
                membership.getEventId()
        );

        Map<String, Object> response = new HashMap<>();
        response.put("token",       token);
        response.put("userId",      membership.getId());
        response.put("name",        membership.getName());
        response.put("email",       membership.getEmail());
        response.put("eventId",     membership.getEventId());
        response.put("eventName",   eventRepo.findById(eventId).map(Event::getName).orElse(null));
        response.put("avatarColor", membership.getAvatarColor() != null
                ? membership.getAvatarColor()
                : "#c8453a");

        return ResponseEntity.ok(response);
    }

    private Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String generateSecureToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}


