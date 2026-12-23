package com.tomato.dispatch;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DispatchDeadLetterRepository extends JpaRepository<DispatchDeadLetter, Long> {

    long countByEventType(String eventType);
}
