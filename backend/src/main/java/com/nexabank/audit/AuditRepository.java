package com.nexabank.audit;

import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditRepository extends JpaRepository<AuditEvent, Long> {

    @Query("""
            select e from AuditEvent e
            where (:subject is null or e.subjectUserId = :subject or e.actorUserId = :subject)
              and (:action is null or e.action = :action)
              and (:before is null or e.id < :before)
            order by e.id desc
            """)
    List<AuditEvent> search(@Param("subject") String subjectUserId, @Param("action") String action,
            @Param("before") Long beforeId, Pageable page);

    List<AuditEvent> findBySubjectUserIdAndActionOrderByIdDesc(String subjectUserId, String action, Pageable page);
}
