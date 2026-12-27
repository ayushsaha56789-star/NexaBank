package com.nexabank.notifications;

import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Every query is scoped by the owner. */
public interface NotificationRepository extends JpaRepository<Notification, String> {

    /** Newest first. */
    @Query("select n from Notification n where n.userId = :userId order by n.createdAt desc, n.id desc")
    List<Notification> findNewest(@Param("userId") String userId, Pageable page);

    /** The ids past the newest {@code page.offset} ones, to delete. */
    @Query("select n.id from Notification n where n.userId = :userId order by n.createdAt desc, n.id desc")
    List<String> findIdsNewestFirst(@Param("userId") String userId, Pageable page);

    /** Marks the customer's own notifications read; ids of anyone else's are simply not matched. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Notification n set n.read = true where n.userId = :userId and n.id in :ids and n.read = false")
    int markRead(@Param("userId") String userId, @Param("ids") Collection<String> ids);
}
