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
package io.micronaut.camel.scheduling;

import io.micronaut.context.annotation.Prototype;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.TaskScheduler;
import jakarta.inject.Named;
import org.apache.camel.CamelContext;
import org.apache.camel.Consumer;
import org.apache.camel.support.ScheduledPollConsumer;
import org.apache.camel.spi.ScheduledPollConsumerScheduler;
import org.apache.camel.support.service.ServiceSupport;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Schedules a Camel polling consumer, such as the {@code file} or {@code sql} consumer, on the
 * Micronaut task scheduler. Select it with {@code scheduler=micronaut}. With
 * {@code scheduler.cron=...} the consumer polls on a cron expression, optionally in
 * {@code scheduler.zoneId}; otherwise it polls with the consumer's initial delay and delay. As with Camel's
 * default scheduler, a negative initial delay polls after one second and a delay that is not positive
 * polls every half second. The Micronaut task scheduler counts in milliseconds, so a delay of a
 * fraction of a millisecond is rounded up to a millisecond.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Prototype
@Named(MicronautScheduledPollConsumerScheduler.NAME)
public class MicronautScheduledPollConsumerScheduler extends ServiceSupport implements ScheduledPollConsumerScheduler {

    /**
     * The name to select the scheduler with.
     */
    public static final String NAME = "micronaut";

    private static final Duration DEFAULT_INITIAL_DELAY = Duration.ofSeconds(1);
    private static final Duration DEFAULT_DELAY = Duration.ofMillis(500);

    private final TaskScheduler taskScheduler;
    private @Nullable CamelContext camelContext;
    // the consumer, the task and its schedule are guarded by this scheduler
    private @Nullable Consumer consumer;
    private @Nullable Runnable task;
    private @Nullable ScheduledFuture<?> future;
    private volatile @Nullable String cron;
    private volatile @Nullable String zoneId;

    /**
     * @param taskScheduler The task scheduler
     */
    public MicronautScheduledPollConsumerScheduler(@Named(TaskExecutors.SCHEDULED) TaskScheduler taskScheduler) {
        this.taskScheduler = taskScheduler;
    }

    /**
     * @return The cron expression, if any
     */
    public @Nullable String getCron() {
        return cron;
    }

    /**
     * @param cron A cron expression to poll on, such as {@code 0 0/5 * * * ?}
     */
    public void setCron(@Nullable String cron) {
        this.cron = cron;
    }

    /**
     * @return The time zone of the cron expression, if any
     */
    public @Nullable String getZoneId() {
        return zoneId;
    }

    /**
     * @param zoneId The time zone of the cron expression, such as {@code Europe/Paris}, the system time zone when blank
     */
    public void setZoneId(@Nullable String zoneId) {
        this.zoneId = zoneId;
    }

    @Override
    public synchronized void onInit(Consumer consumer) {
        this.consumer = consumer;
    }

    @Override
    public synchronized void scheduleTask(Runnable task) {
        this.task = task;
    }

    @Override
    public void unscheduleTask() {
        ScheduledFuture<?> scheduled;
        synchronized (this) {
            scheduled = future;
            future = null;
        }
        if (scheduled != null) {
            scheduled.cancel(false);
        }
    }

    @Override
    public synchronized void startScheduler() {
        Runnable command = task;
        if (future != null || command == null) {
            return;
        }
        String expression = cron;
        if (expression != null && !expression.isBlank()) {
            String zone = zoneId;
            // Camel URIs use + for the spaces of a cron expression
            future = taskScheduler.schedule(expression.replace('+', ' '), zone == null || zone.isBlank() ? null : zone.trim(), command);
        } else if (consumer instanceof ScheduledPollConsumer polling) {
            future = scheduleWithDelays(polling, command);
        } else {
            throw new IllegalStateException("Set scheduler.cron to schedule " + consumer + " with the Micronaut scheduler");
        }
    }

    /**
     * Schedules the task with the initial delay and the delay of the consumer, or Camel's defaults.
     *
     * @param polling The consumer
     * @param command The task
     * @return The schedule
     */
    private ScheduledFuture<?> scheduleWithDelays(ScheduledPollConsumer polling, Runnable command) {
        TimeUnit unit = polling.getTimeUnit() != null ? polling.getTimeUnit() : TimeUnit.MILLISECONDS;
        Duration initialDelay = polling.getInitialDelay() < 0
            ? DEFAULT_INITIAL_DELAY
            : toMillis(polling.getInitialDelay(), unit);
        Duration delay = polling.getDelay() <= 0
            ? DEFAULT_DELAY
            : toMillis(polling.getDelay(), unit);
        return polling.isUseFixedDelay()
            ? taskScheduler.scheduleWithFixedDelay(initialDelay, delay, command)
            : taskScheduler.scheduleAtFixedRate(initialDelay, delay, command);
    }

    /**
     * Converts a delay to a whole number of milliseconds, rounding a fraction of a millisecond up, as
     * the Micronaut task scheduler counts in milliseconds and would make a delay below a millisecond zero.
     *
     * @param amount The delay, not negative
     * @param unit The unit of the delay
     * @return The delay
     */
    static Duration toMillis(long amount, TimeUnit unit) {
        long millis = unit.toMillis(amount);
        if (millis < Long.MAX_VALUE && unit.toNanos(amount) > TimeUnit.MILLISECONDS.toNanos(millis)) {
            millis++;
        }
        return Duration.ofMillis(millis);
    }

    @Override
    public synchronized boolean isSchedulerStarted() {
        return future != null;
    }

    @Override
    public @Nullable CamelContext getCamelContext() {
        return camelContext;
    }

    @Override
    public void setCamelContext(CamelContext camelContext) {
        this.camelContext = camelContext;
    }

    @Override
    protected void doStop() {
        unscheduleTask();
    }
}
