package com.secretsanta.controller;

import com.secretsanta.model.Event;
import com.secretsanta.model.Participant;
import com.secretsanta.repository.EventRepository;
import com.secretsanta.repository.MatchRepository;
import com.secretsanta.repository.ParticipantRepository;
import com.secretsanta.service.EmailService;
import com.secretsanta.service.RequestAuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/events")
public class EventController {

    private static final Logger log = LoggerFactory.getLogger(EventController.class);

    /** How long an organizer's "Set Password" welcome link stays valid. */
    private static final long SET_PASSWORD_TTL_HOURS = 72;

    private final EventRepository eventRepo;
    private final ParticipantRepository participantRepo;
    private final MatchRepository matchRepo;
    private final EmailService emailService;
    private final RequestAuthService authService;
    private final SecureRandom secureRandom = new SecureRandom();

    @Value("${app.frontend-base-url:http://localhost:5173}")
    private String frontendBaseUrl;

    public EventController(
            EventRepository eventRepo,
            ParticipantRepository participantRepo,
            MatchRepository matchRepo,
            EmailService emailService,
            RequestAuthService authService
    ) {
        this.eventRepo = eventRepo;
        this.participantRepo = participantRepo;
        this.matchRepo = matchRepo;
        this.emailService = emailService;
        this.authService = authService;
    }

    // POST /api/events
    // Body: { name, rules, ownerEmail }
    // 1. Save event (draw date / budget are optional and untouched when absent)
    // 2. Auto-add the owner as the first participant (no password yet)
    // 3. Issue a single-use, expiring "Set Password" token
    // 4. Send the welcome / event-created email with the Set Password link
    //
    // Event creation stays public — the owner is NOT logged in by this call; they
    // sign in later with their email + the password they set from the email link.
    @PostMapping
    public ResponseEntity<?> create(@RequestBody Map<String, String> body) {

        String name = trimToNull(body.get("name"));
        String rules = trimToNull(firstNonNull(
                body.get("rules"),
                body.get("eventRules")
        ));
        String ownerEmail = normalizeEmail(firstNonNull(
                body.get("ownerEmail"),
                body.get("organizerEmail")
        ));

        if (name == null) {
            return ApiErrors.badRequest("Event name is required.");
        }
        if (rules == null) {
            return ApiErrors.badRequest("Rules are required.");
        }
        if (ownerEmail == null || !ownerEmail.contains("@")) {
            return ApiErrors.badRequest("A valid owner email is required.");
        }

        // Build event. drawDate/budget/currency are intentionally NOT taken from the
        // creation payload — they were removed from the creation contract. They are
        // left as safe defaults here (the columns still exist and are used by
        // unrelated functionality); the pre-existing schema has budget NOT NULL.
        Event event = new Event();
        event.setName(name);
        event.setRules(rules);
        event.setOrganizerEmail(ownerEmail);
        event.setOwnerEmail(ownerEmail);
        event.setBudget("0");
        event.setCurrency("KES");
        event.setStatus("active");
        Event saved = eventRepo.save(event);

        // Auto-add the owner as the first participant, as "Invited" — they have no
        // password until they follow the Set Password link in the welcome email.
        String organizerName = trimToNull(body.get("organizerName"));
        if (organizerName == null) {
            organizerName = ownerEmail.split("@")[0];
        }

        Participant organizer;
        boolean existed = false;

        // The same email cannot be added twice to the same event — but this is a
        // brand-new event, so normally there is no row yet. Guard defensively.
        Participant existing = participantRepo
                .findByEmailIgnoreCaseAndEventId(ownerEmail, saved.getId())
                .orElse(null);

        if (existing != null) {
            organizer = existing;
            existed = true;
        } else {
            organizer = new Participant();
            organizer.setName(organizerName);
            organizer.setEmail(ownerEmail);
            organizer.setAvatarColor("#c8453a");
            organizer.setHasSpun(false);
            organizer.setEventId(saved.getId());
        }

        organizer.setStatus("Invited");
        if (organizer.getWishlistStatus() == null) {
            organizer.setWishlistStatus("Pending");
        }
        organizer.setInviteToken(null);

        // A fresh single-use Set Password token for the welcome email. The organizer
        // may already have a password from another event, but this event still needs
        // their account activated, so always send a working link.
        String setupToken = generateSecureToken();
        organizer.setResetPasswordToken(setupToken);
        organizer.setResetPasswordExpiresAt(LocalDateTime.now().plusHours(SET_PASSWORD_TTL_HOURS));

        Participant savedOrganizer = participantRepo.save(organizer);

        // Welcome / "event created" email with a secure Set Password button. The link
        // reuses the existing password setup/reset flow (/reset-password?token=...).
        String setPasswordLink = frontendBaseUrl + "/reset-password?mode=setup&token=" + setupToken;
        String emailStatus = "sent";
        try {
            emailService.sendEventCreatedConfirmation(
                    saved.getOrganizerEmail(),
                    saved.getName(),
                    saved.getRules(),
                    setPasswordLink
            );
        } catch (Exception e) {
            emailStatus = "failed";
            log.warn("Event welcome email failed eventId={}", saved.getId(), e);
        }

        Map<String, Object> response = new HashMap<>();
        response.put("event",       saved);
        response.put("userId",      savedOrganizer.getId());
        response.put("name",        savedOrganizer.getName());
        response.put("email",       savedOrganizer.getEmail());
        response.put("eventId",     saved.getId());
        response.put("status",      savedOrganizer.getStatus());
        response.put("alreadyMember", existed);
        response.put("emailSent",   "sent".equals(emailStatus));
        response.put("message", "Your event is live. We emailed " + saved.getOrganizerEmail()
                + " a secure link to set your password — then sign in with your email and password.");

        return ResponseEntity.ok(response);
    }

    private String trimToNull(String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        return value.trim();
    }

    private String firstNonNull(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value;
            }
        }
        return null;
    }

    private String normalizeEmail(String email) {
        String trimmed = trimToNull(email);
        return trimmed == null ? null : trimmed.toLowerCase(Locale.ROOT);
    }

    private String generateSecureToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // GET /api/events/mine
    // Lists every event the logged-in user belongs to (via their email), plus the
    // event currently active in their session token. Used by the event-selection
    // step and the in-app event switcher.
    @GetMapping("/mine")
    public ResponseEntity<?> mine(HttpServletRequest request) {
        String email = authService.currentEmail(request);
        if (email == null) {
            return ApiErrors.unauthorized("Please sign in again.", "TOKEN_MISSING");
        }

        List<Participant> memberships = participantRepo
                .findAllByEmailIgnoreCaseOrderByCreatedAtAsc(email);

        List<Long> eventIds = new ArrayList<>();
        Map<Long, Participant> byEvent = new HashMap<>();
        for (Participant p : memberships) {
            if (p.getEventId() != null && !byEvent.containsKey(p.getEventId())) {
                byEvent.put(p.getEventId(), p);
                eventIds.add(p.getEventId());
            }
        }

        List<Event> events = eventIds.isEmpty()
                ? List.of()
                : eventRepo.findAllByIdInOrderByIdAsc(eventIds);

        List<Map<String, Object>> payload = new ArrayList<>();
        for (Event event : events) {
            Participant membership = byEvent.get(event.getId());
            Map<String, Object> item = new HashMap<>();
            item.put("eventId",     event.getId());
            item.put("name",        event.getName());
            item.put("status",      event.getStatus());
            item.put("organizerEmail", event.getOrganizerEmail());
            item.put("rules",       event.getRules());
            if (membership != null) {
                item.put("participantId", membership.getId());
                item.put("participantName", membership.getName());
                item.put("memberStatus", membership.getStatus());
            }
            payload.add(item);
        }

        Map<String, Object> response = new HashMap<>();
        response.put("activeEventId", authService.currentEventId(request));
        response.put("events", payload);
        return ResponseEntity.ok(response);
    }

    // GET /api/events/{id}
    // Access is membership-checked so a user can open any event they belong to —
    // this is what makes the event switcher safe.

    @GetMapping
    public ResponseEntity<?> getAll(HttpServletRequest request) {
        Long eventId = authService.currentEventId(request);
        if (eventId == null || !authService.canAccessEvent(request, eventId)) {
            return ApiErrors.forbidden("You do not have access to this event.");
        }
        return eventRepo.findById(eventId)
                .<ResponseEntity<?>>map(event -> ResponseEntity.ok(List.of(event)))
                .orElseGet(() -> ApiErrors.notFound("Event not found."));
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> getById(@PathVariable Long id, HttpServletRequest request) {
        if (!authService.canAccessEvent(request, id)) {
            return ApiErrors.forbidden("You do not have access to this event.");
        }
        return eventRepo.findById(id)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ApiErrors.notFound("Event not found."));
    }

    @GetMapping("/stats")
    public ResponseEntity<?> stats(
            @RequestParam(required = false) Long eventId,
            HttpServletRequest request
    ) {
        Long scopedEventId = eventId != null ? eventId : authService.currentEventId(request);
        if (!authService.canAccessEvent(request, scopedEventId)) {
            return ApiErrors.forbidden("You do not have access to this event.");
        }

        List<Participant> participants = participantRepo.findByEventId(scopedEventId);

        long total     = participants.size();
        long wishlists = participants.stream()
                .filter(p -> "Submitted".equals(p.getWishlistStatus()))
                .count();
        long matches = matchRepo.findAll().stream()
                .filter(m -> scopedEventId.equals(m.getEventId()))
                .count();

        Map<String, Object> result = new HashMap<>();
        result.put("total",     total);
        result.put("wishlists", wishlists);
        result.put("matches",   matches);

        return ResponseEntity.ok(result);
    }
}