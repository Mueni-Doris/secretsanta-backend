package com.secretsanta.controller;

import com.secretsanta.model.Event;
import com.secretsanta.model.Participant;
import com.secretsanta.repository.EventRepository;
import com.secretsanta.repository.ParticipantRepository;
import com.secretsanta.service.InviteService;
import com.secretsanta.service.RateLimitService;
import com.secretsanta.service.RequestAuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/invites")
public class InviteController {

    private static final Logger log = LoggerFactory.getLogger(InviteController.class);

    /** How long a "Set Password" link stays valid. */
    private static final long INVITE_TOKEN_TTL_HOURS = 72;

    private final InviteService inviteService;
    private final ParticipantRepository participantRepo;
    private final EventRepository eventRepo;
    private final RequestAuthService authService;
    private final RateLimitService rateLimitService;
    private final SecureRandom secureRandom = new SecureRandom();

    @Value("${app.frontend-base-url:http://localhost:5173}")
    private String frontendBaseUrl;

    public InviteController(
            InviteService inviteService,
            ParticipantRepository participantRepo,
            EventRepository eventRepo,
            RequestAuthService authService,
            RateLimitService rateLimitService
    ) {
        this.inviteService = inviteService;
        this.participantRepo = participantRepo;
        this.eventRepo = eventRepo;
        this.authService = authService;
        this.rateLimitService = rateLimitService;
    }

    // ── POST /api/invites/send ────────────────────────────────────────────
    // Called by: InviteParticipants.jsx → handleSend()
    // Body: { emails: [...], eventId: 1 }
    // Returns: { sent, message }
    @PostMapping("/send")
    public ResponseEntity<?> sendInvites(
            @RequestBody Map<String, Object> body,
            HttpServletRequest request
    ) {
        @SuppressWarnings("unchecked")
        List<String> emails   = (List<String>) body.get("emails");
        Long eventId = body.get("eventId") instanceof Number
                ? ((Number) body.get("eventId")).longValue()
                : authService.currentEventId(request);

        if (emails == null || emails.isEmpty()) {
            return ApiErrors.badRequest("No email addresses were provided.");
        }
        if (!authService.isEventAdmin(request, eventId)) {
            return ApiErrors.forbidden("Admin access required for this event.");
        }
        if (!rateLimitService.allow("send-invites", request.getRemoteAddr() + ":" + eventId, 5, 60 * 60 * 1000)) {
            return ApiErrors.tooManyRequests("Too many invite requests. Please try again later.");
        }

        Event event = eventRepo.findById(eventId).orElse(null);
        if (event == null) {
            return ApiErrors.notFound("Event not found.");
        }

        int sent = 0;
        int skipped = 0;
        // Track addresses seen in this request so the same email cannot be added
        // twice to one event, even if the admin submits it multiple times.
        java.util.Set<String> seen = new java.util.HashSet<>();

        for (String rawEmail : emails) {
            String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
            if (email.isBlank()) {
                continue;
            }

            if (!seen.add(email)) {
                // Duplicate inside this same request/event.
                skipped++;
                continue;
            }

            Participant participant = participantRepo.findByEmailIgnoreCaseAndEventId(email, eventId)
                    .orElse(null);

            if (participant != null && participant.getPasswordHash() != null
                    && !participant.getPasswordHash().isBlank()) {
                // Already active in this event — do not invite or duplicate them.
                skipped++;
                continue;
            }

            if (participant == null) {
                participant = new Participant();
                participant.setEmail(email);
                participant.setName(email.split("@")[0]);
                participant.setEventId(eventId);
                participant.setAvatarColor("#c8453a");
                participant.setHasSpun(false);
            }

            // The admin never sets a password. The participant chooses their own via
            // a secure, single-use, expiring "Set Password" link in the welcome email.
            participant.setStatus("Invited");
            participant.setWishlistStatus("Pending");
            participant.setInviteToken(null);
            participant.setResetPasswordToken(generateInviteToken());
            participant.setResetPasswordExpiresAt(LocalDateTime.now().plusHours(INVITE_TOKEN_TTL_HOURS));
            participantRepo.save(participant);

            String setPasswordLink = frontendBaseUrl + "/reset-password?token="
                    + participant.getResetPasswordToken();

            try {
                inviteService.sendInvite(email, event.getName(), setPasswordLink);
                sent++;
            } catch (Exception e) {
                log.warn("Invite email failed eventId={} participantId={}", eventId, participant.getId(), e);
            }
        }

        String message = "Successfully sent " + sent + " of " + emails.size() + " invites";
        if (skipped > 0) {
            message += ". " + skipped + " address(es) were already part of this event and were skipped.";
        }

        return ResponseEntity.ok(Map.of(
                "sent",    sent,
                "skipped", skipped,
                "total",   emails.size(),
                "message", message
        ));
    }

    private String generateInviteToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
