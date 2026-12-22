/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.camel.health;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.publisher.AsyncSingleResultPublisher;
import io.micronaut.health.HealthStatus;
import io.micronaut.management.health.indicator.HealthIndicator;
import io.micronaut.management.health.indicator.HealthResult;
import org.apache.camel.CamelContext;
import org.apache.camel.health.HealthCheck;
import org.apache.camel.health.HealthCheckRegistry;
import org.apache.camel.health.HealthCheckResultBuilder;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * Base class of the health indicators that report the results of Camel's health checks.
 *
 * <p>Every check of the indicator's kind is called, whatever the exposure level, and a check that throws
 * an exception is reported as DOWN. The readiness indicator is UP only when every check is UP, as Camel's
 * own readiness, so a check that is UNKNOWN, for example a route that the supervising route controller is
 * restarting, makes it DOWN. The liveness indicator is DOWN when a check is DOWN, UP when a check is UP,
 * and UNKNOWN otherwise. Both are UNKNOWN when there are no checks.</p>
 *
 * <p>The details hold one entry per reported check, keyed by the check id, with its state and, unless the
 * exposure level ({@code camel.health.exposure-level}) is {@code oneline}, its message, error and details.
 * With the {@code full} exposure level every check is reported, with the message of its error and its
 * metadata; otherwise only the checks that are not UP are reported, or a single check when every check is
 * UP, and an error is reported by its type only, since the message of a driver exception may disclose
 * connection details.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
abstract sealed class AbstractCamelHealthIndicator implements HealthIndicator
    permits CamelHealthIndicator, CamelLivenessHealthIndicator {

    private static final Logger LOG = LoggerFactory.getLogger(AbstractCamelHealthIndicator.class);
    private static final String ONELINE = "oneline";
    private static final String FULL = "full";
    private static final String STATUS = "status";
    private static final String MESSAGE = "message";
    private static final String ERROR = "error";

    private final CamelContext camelContext;
    private final ExecutorService executorService;

    /**
     * @param camelContext    The Camel context
     * @param executorService The executor that runs the checks
     */
    AbstractCamelHealthIndicator(CamelContext camelContext, ExecutorService executorService) {
        this.camelContext = camelContext;
        this.executorService = executorService;
    }

    @Override
    public final Publisher<HealthResult> getResult() {
        return new AsyncSingleResultPublisher<>(executorService, this::healthResult);
    }

    /**
     * @return The name of the indicator
     */
    abstract String name();

    /**
     * @return The kind of the checks this indicator reports, {@code READINESS} or {@code LIVENESS}
     */
    abstract HealthCheck.Kind kind();

    /**
     * Calls the checks and builds the result of the indicator.
     *
     * @return The result
     */
    HealthResult healthResult() {
        HealthCheckRegistry registry = HealthCheckRegistry.get(camelContext);
        String exposureLevel = registry != null ? registry.getExposureLevel() : null;
        try {
            return healthResult(registry, exposureLevel);
        } catch (RuntimeException e) {
            LOG.warn("Camel {} health checks failed", kind().name().toLowerCase(Locale.ROOT), e);
            return HealthResult.builder(name(), HealthStatus.DOWN)
                .details(Map.of(ERROR, describe(e, exposureLevel)))
                .build();
        }
    }

    private HealthResult healthResult(@Nullable HealthCheckRegistry registry, @Nullable String exposureLevel) {
        List<HealthCheck.Result> results = registry != null ? invoke(registry) : List.of();
        boolean up = false;
        boolean down = false;
        boolean allUp = true;
        for (HealthCheck.Result result : results) {
            HealthCheck.State state = result.getState();
            up |= state == HealthCheck.State.UP;
            down |= state == HealthCheck.State.DOWN;
            allUp &= state == HealthCheck.State.UP;
        }
        HealthStatus status;
        if (results.isEmpty()) {
            status = HealthStatus.UNKNOWN;
        } else if (kind() == HealthCheck.Kind.READINESS) {
            // as Camel's own readiness, ready only when every check is UP
            status = allUp ? HealthStatus.UP : HealthStatus.DOWN;
        } else {
            status = livenessStatus(down, up);
        }
        Map<String, Object> details = new LinkedHashMap<>();
        for (HealthCheck.Result result : reported(results, allUp, exposureLevel)) {
            details.put(result.getCheck().getId(), checkDetails(result, exposureLevel));
        }
        return HealthResult.builder(name(), status).details(details).build();
    }

    private static HealthStatus livenessStatus(boolean down, boolean up) {
        if (down) {
            return HealthStatus.DOWN;
        }
        return up ? HealthStatus.UP : HealthStatus.UNKNOWN;
    }

    /**
     * Calls the enabled checks of this indicator's kind, in their order. Unlike
     * {@link org.apache.camel.health.HealthCheckHelper}, it calls every check whatever the exposure level,
     * and a check that throws is DOWN instead of failing the others.
     */
    private List<HealthCheck.Result> invoke(HealthCheckRegistry registry) {
        HealthCheck.Kind kind = kind();
        Map<String, Object> options = Map.of(HealthCheck.CHECK_KIND, kind);
        return registry.stream()
            .filter(check -> !registry.isExcluded(check))
            .filter(check -> kind == HealthCheck.Kind.READINESS ? check.isReadiness() : check.isLiveness())
            .sorted(Comparator.comparingInt(HealthCheck::getOrder))
            .distinct()
            .map(check -> call(check, options))
            .filter(result -> !Boolean.FALSE.equals(result.getDetails().get(HealthCheck.CHECK_ENABLED)))
            .toList();
    }

    private static HealthCheck.Result call(HealthCheck check, Map<String, Object> options) {
        try {
            return check.call(options);
        } catch (RuntimeException e) {
            LOG.debug("Camel health check {} failed", check.getId(), e);
            return HealthCheckResultBuilder.on(check).message("The health check failed").error(e).down().build();
        }
    }

    /**
     * The checks reported in the details: every check with the {@code full} exposure level, otherwise the
     * checks that are not UP, or the first check when every check is UP.
     */
    private static List<HealthCheck.Result> reported(List<HealthCheck.Result> results, boolean allUp, @Nullable String exposureLevel) {
        if (FULL.equals(exposureLevel) || results.isEmpty()) {
            return results;
        }
        if (allUp) {
            return List.of(results.get(0));
        }
        return results.stream().filter(result -> result.getState() != HealthCheck.State.UP).toList();
    }

    private static Map<String, Object> checkDetails(HealthCheck.Result result, @Nullable String exposureLevel) {
        Map<String, Object> check = new LinkedHashMap<>();
        check.put(STATUS, result.getState().name());
        if (ONELINE.equals(exposureLevel)) {
            return check;
        }
        result.getMessage().ifPresent(message -> check.put(MESSAGE, message));
        result.getError().ifPresent(error -> check.put(ERROR, describe(error, exposureLevel)));
        // the check's own metadata, such as its id and group, is only shown with the full exposure level
        Set<String> metadata = FULL.equals(exposureLevel) ? Set.of() : result.getCheck().getMetaData().keySet();
        result.getDetails().forEach((key, value) -> {
            // the details of a check cannot replace its status, message or error
            if (value != null && !metadata.contains(key)) {
                check.putIfAbsent(key, value.toString());
            }
        });
        return check;
    }

    /**
     * Describes an error: by its type and message with the {@code full} exposure level, otherwise by its
     * type only, since the message of a driver exception may disclose hosts, users or queries.
     */
    private static String describe(Throwable error, @Nullable String exposureLevel) {
        String type = error.getClass().getName();
        return FULL.equals(exposureLevel) && error.getMessage() != null ? type + ": " + error.getMessage() : type;
    }
}
