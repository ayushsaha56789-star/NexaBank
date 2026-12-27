package com.nexabank.snapshot;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.nexabank.security.CurrentUser;

@RestController
public class SnapshotController {

    private final SnapshotService snapshots;

    public SnapshotController(SnapshotService snapshots) {
        this.snapshots = snapshots;
    }

    /** {@code GET /api/v1/me/snapshot}: never cached, by the browser or anything in between. */
    @GetMapping("/api/v1/me/snapshot")
    public ResponseEntity<SnapshotService.Snapshot> snapshot(@AuthenticationPrincipal CurrentUser me) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(snapshots.snapshot(me.userId()));
    }
}
