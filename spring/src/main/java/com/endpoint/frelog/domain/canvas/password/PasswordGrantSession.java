package com.endpoint.frelog.domain.canvas.password;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.LocalDateTime;

/**
 * One password entry for one space. The browser holds a signed grant naming this row and a rotation
 * number; no usable secret is stored here.
 */
@Entity @Table(name="space_password_sessions")
public class PasswordGrantSession {
    @Id @Column(length=36) String id;
    @JdbcTypeCode(SqlTypes.INTEGER) @Column(nullable=false) Long userId;
    @Column(length=16,nullable=false) String scope;
    @Column(nullable=false) Integer spaceId;
    /** Login session the password was entered in; null only for service accounts. */
    @Column(length=36) String authSessionId;
    /** Newest rotation the client has shown it received. Its successor may already be issued. */
    @Column(nullable=false) long rotation;
    LocalDateTime rotatedAt;
    /** When the password was typed. The absolute limit counts from here, across rotations and branches. */
    @Column(nullable=false) LocalDateTime verifiedAt;
    @Column(nullable=false) LocalDateTime expiresAt;
    LocalDateTime revokedAt;
    protected PasswordGrantSession(){}
}
