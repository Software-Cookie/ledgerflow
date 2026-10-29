package com.ledgerflow.order.application;

import com.ledgerflow.order.saga.SagaInstanceRepository;
import com.ledgerflow.order.saga.SagaOrchestrator;
import com.ledgerflow.order.saga.SagaState;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;

/** Scheduled check for sagas past their deadline, plus the active-saga gauges. */
@Component
public class SagaTimeoutScheduler {

    private static final Logger log = LoggerFactory.getLogger(SagaTimeoutScheduler.class);

    private final SagaOrchestrator orchestrator;
    private final SagaInstanceRepository sagas;
    private final Map<SagaState, Long> counts = new EnumMap<>(SagaState.class);

    public SagaTimeoutScheduler(SagaOrchestrator orchestrator, SagaInstanceRepository sagas, MeterRegistry meters) {
        this.orchestrator = orchestrator;
        this.sagas = sagas;
        for (SagaState state : SagaState.values()) {
            counts.put(state, 0L);
            Gauge.builder("ledgerflow.saga.instances", counts, c -> c.getOrDefault(state, 0L))
                    .tag("state", state.name()).register(meters);
        }
    }

    @Scheduled(fixedDelayString = "${ledgerflow.saga.timeout-scan-interval:PT1S}")
    public void scan() {
        try {
            int handled;
            do {
                handled = orchestrator.processTimeouts(100);
            } while (handled == 100);
        } catch (RuntimeException e) {
            log.warn("Saga timeout scan failed: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "PT10S")
    public void refreshGauges() {
        try {
            Map<SagaState, Long> fresh = new EnumMap<>(SagaState.class);
            for (Object[] row : sagas.countByState()) {
                fresh.put((SagaState) row[0], (Long) row[1]);
            }
            for (SagaState s : SagaState.values()) {
                counts.put(s, fresh.getOrDefault(s, 0L));
            }
        } catch (RuntimeException e) {
            log.debug("Saga gauge refresh failed: {}", e.getMessage());
        }
    }
}
