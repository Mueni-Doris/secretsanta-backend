package com.secretsanta.model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;

@Entity
@Table(name = "events")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Event {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(name = "draw_date", nullable = true)
    private String drawDate;

    // Budget and draw date are no longer part of the event-creation contract, so
    // they are optional here. The columns are kept (and still used by unrelated
    // functionality); a default is persisted on creation so existing NOT NULL
    // schemas keep working.
    @Column(nullable = true)
    private String budget;

    private String currency;

    private String rules;

    @Column(name = "organizer_email")
    private String organizerEmail;

    // Alias used by the public event-creation payload ("ownerEmail"). Kept in sync
    // with organizerEmail so existing functionality keeps reading organizerEmail.
    @Column(name = "owner_email")
    private String ownerEmail;

    private String status; // "active", "completed"

    @Column(name = "round")
    private Integer round = 1;
}
