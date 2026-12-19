package com.endpoint.frelog.domain.canvas.password;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import java.time.LocalDateTime;
import java.util.Optional;

public interface PasswordGrantSessionRepository extends JpaRepository<PasswordGrantSession,String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select s from PasswordGrantSession s where s.id=:id") Optional<PasswordGrantSession> lockById(String id);
    @Modifying @Query("delete from PasswordGrantSession s where s.expiresAt<:cutoff or s.revokedAt<:cutoff") void deleteStale(LocalDateTime cutoff);
}
