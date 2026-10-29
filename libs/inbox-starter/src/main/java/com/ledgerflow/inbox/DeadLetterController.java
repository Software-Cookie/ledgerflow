package com.ledgerflow.inbox;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Small admin API, exposed by every consuming service:
 * {@code GET /admin/dlq}, {@code GET /admin/dlq/{id}}, {@code POST /admin/dlq/{id}/replay}.
 * The gateway only lets ADMIN users reach it.
 */
@RestController
@RequestMapping("/admin/dlq")
public class DeadLetterController {

    private final DeadLetterStore store;

    public DeadLetterController(DeadLetterStore store) {
        this.store = store;
    }

    @GetMapping
    public Map<String, Object> list(@RequestParam(defaultValue = "false") boolean includeReplayed,
                                    @RequestParam(defaultValue = "50") int limit) {
        List<DeadLetterStore.DeadLetter> items = store.list(includeReplayed, Math.min(Math.max(limit, 1), 500));
        return Map.of("open", store.openCount(), "items", items);
    }

    @GetMapping("/{id}")
    public ResponseEntity<DeadLetterStore.DeadLetter> get(@PathVariable long id) {
        return ResponseEntity.of(store.find(id));
    }

    @PostMapping("/{id}/replay")
    public ResponseEntity<DeadLetterStore.DeadLetter> replay(@PathVariable long id) {
        return ResponseEntity.of(store.replay(id));
    }
}
