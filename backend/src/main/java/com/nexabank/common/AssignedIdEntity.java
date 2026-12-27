package com.nexabank.common;

import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;

import org.springframework.data.domain.Persistable;

/**
 * Base for entities whose id is assigned in the constructor ({@link Ids#newId}). Without it,
 * Spring Data sees a non-null id, assumes the row exists and calls {@code merge}, which costs a
 * SELECT before every INSERT. A new instance reports {@code isNew()} until it is persisted or
 * whenever it was loaded from the database.
 */
@MappedSuperclass
public abstract class AssignedIdEntity implements Persistable<String> {

    @Transient
    private boolean fresh = true;

    @Override
    public abstract String getId();

    @Override
    public boolean isNew() {
        return fresh;
    }

    @PostPersist
    @PostLoad
    void markPersisted() {
        this.fresh = false;
    }
}
