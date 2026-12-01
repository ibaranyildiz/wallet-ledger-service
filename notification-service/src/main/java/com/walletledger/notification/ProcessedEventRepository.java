package com.walletledger.notification;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProcessedEventRepository extends JpaRepository<ProcessedEvent, UUID> {

    // Saves the event id, unless it is already there. Returns 1 for a new event and 0 for a repeat.
    //
    // ON CONFLICT DO NOTHING: if the id exists, PostgreSQL inserts nothing and reports 0 rows,
    // instead of failing. "Check" and "remember" are one statement, so there is no moment between
    // them in which a second copy of the service could slip in. If two transactions insert the same id
    // at the same moment, the second one waits for the first; when the first commits, the second gets 0.
    @Modifying
    @Query(value = "INSERT INTO processed_events (event_id) VALUES (:eventId) ON CONFLICT DO NOTHING",
            nativeQuery = true)
    int insertIfAbsent(@Param("eventId") UUID eventId);
}
