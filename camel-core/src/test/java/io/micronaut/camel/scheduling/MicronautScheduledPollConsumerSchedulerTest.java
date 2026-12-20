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

import io.micronaut.scheduling.ScheduledExecutorTaskScheduler;
import io.micronaut.scheduling.TaskScheduler;
import org.apache.camel.CamelContext;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.ScheduledPollConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Delayed;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MicronautScheduledPollConsumerSchedulerTest {

    private CamelContext camelContext;
    private RecordingTaskScheduler taskScheduler;

    @BeforeEach
    void setUp() {
        camelContext = new DefaultCamelContext();
        taskScheduler = new RecordingTaskScheduler();
    }

    @AfterEach
    void tearDown() throws Exception {
        camelContext.close();
    }

    @Test
    void delaysBelowAMillisecondAreRoundedUp() {
        ScheduledPollConsumer consumer = consumer(TimeUnit.MICROSECONDS, 0, 500);

        scheduler(consumer).startScheduler();

        Scheduled scheduled = taskScheduler.scheduled.get(0);
        assertEquals(Duration.ZERO, scheduled.initialDelay());
        assertEquals(Duration.ofMillis(1), scheduled.delay());
        assertEquals(Duration.ofMillis(3), MicronautScheduledPollConsumerScheduler.toMillis(2001, TimeUnit.MICROSECONDS));
        assertEquals(Duration.ofSeconds(2), MicronautScheduledPollConsumerScheduler.toMillis(2, TimeUnit.SECONDS));
    }

    @Test
    void delaysBelowAMillisecondRunOnTheMicronautScheduler() throws Exception {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        try {
            ScheduledPollConsumer consumer = consumer(TimeUnit.MICROSECONDS, 0, 500);
            MicronautScheduledPollConsumerScheduler scheduler = new MicronautScheduledPollConsumerScheduler(new ScheduledExecutorTaskScheduler(executor));
            scheduler.onInit(consumer);
            CountDownLatch polls = new CountDownLatch(3);
            scheduler.scheduleTask(polls::countDown);

            scheduler.startScheduler();

            assertTrue(polls.await(5, TimeUnit.SECONDS));
            scheduler.unscheduleTask();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void aNegativeInitialDelayPollsAfterOneSecondAsInCamel() {
        ScheduledPollConsumer consumer = consumer(TimeUnit.MILLISECONDS, -1, 0);

        scheduler(consumer).startScheduler();

        Scheduled scheduled = taskScheduler.scheduled.get(0);
        assertEquals(Duration.ofSeconds(1), scheduled.initialDelay());
        assertEquals(Duration.ofMillis(500), scheduled.delay());
    }

    @Test
    void aBlankZoneIdUsesTheSystemTimeZone() {
        MicronautScheduledPollConsumerScheduler scheduler = scheduler(consumer(TimeUnit.MILLISECONDS, 0, 100));
        scheduler.setCron("0+0/5+*+*+*+?");
        scheduler.setZoneId(" ");

        scheduler.startScheduler();

        Scheduled scheduled = taskScheduler.scheduled.get(0);
        assertEquals("0 0/5 * * * ?", scheduled.cron());
        assertNull(scheduled.zoneId());
    }

    @Test
    void aBlankZoneIdIsAcceptedByTheMicronautScheduler() {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        try {
            MicronautScheduledPollConsumerScheduler scheduler = new MicronautScheduledPollConsumerScheduler(new ScheduledExecutorTaskScheduler(executor));
            scheduler.onInit(consumer(TimeUnit.MILLISECONDS, 0, 100));
            scheduler.scheduleTask(() -> { });
            scheduler.setCron("0 0/5 * * * ?");
            scheduler.setZoneId("");

            scheduler.startScheduler();

            assertTrue(scheduler.isSchedulerStarted());
            scheduler.unscheduleTask();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentStartsScheduleTheTaskOnce() throws Exception {
        taskScheduler.pause = true;
        MicronautScheduledPollConsumerScheduler scheduler = scheduler(consumer(TimeUnit.MILLISECONDS, 0, 100));

        runConcurrently(16, i -> scheduler.startScheduler());

        assertEquals(1, taskScheduler.scheduled.size());
        assertTrue(scheduler.isSchedulerStarted());
    }

    @Test
    void concurrentStartsAndStopsLeaveNoTaskScheduled() throws Exception {
        MicronautScheduledPollConsumerScheduler scheduler = scheduler(consumer(TimeUnit.MILLISECONDS, 0, 100));

        runConcurrently(64, i -> {
            if (i % 2 == 0) {
                scheduler.startScheduler();
            } else {
                scheduler.unscheduleTask();
            }
        });
        scheduler.unscheduleTask();

        assertFalse(scheduler.isSchedulerStarted());
        assertTrue(taskScheduler.scheduled.stream().allMatch(s -> s.future().isCancelled()),
            "every task that was scheduled is cancelled");
    }

    private MicronautScheduledPollConsumerScheduler scheduler(ScheduledPollConsumer consumer) {
        MicronautScheduledPollConsumerScheduler scheduler = new MicronautScheduledPollConsumerScheduler(taskScheduler);
        scheduler.setCamelContext(camelContext);
        scheduler.onInit(consumer);
        scheduler.scheduleTask(() -> { });
        return scheduler;
    }

    private ScheduledPollConsumer consumer(TimeUnit unit, long initialDelay, long delay) {
        ScheduledPollConsumer consumer = new ScheduledPollConsumer(camelContext.getEndpoint("seda:polled"), exchange -> { }) {
            @Override
            protected int poll() {
                return 0;
            }
        };
        consumer.setTimeUnit(unit);
        consumer.setInitialDelay(initialDelay);
        consumer.setDelay(delay);
        return consumer;
    }

    private static void runConcurrently(int threads, IntConsumer action) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new CopyOnWriteArrayList<>();
            for (int i = 0; i < threads; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    start.await();
                    action.accept(index);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface IntConsumer {
        void accept(int value);
    }

    private record Scheduled(String cron, String zoneId, Duration initialDelay, Duration delay, RecordedFuture future) {
    }

    private static final class RecordingTaskScheduler implements TaskScheduler {

        final List<Scheduled> scheduled = new CopyOnWriteArrayList<>();
        volatile boolean pause;

        private RecordedFuture record(String cron, String zoneId, Duration initialDelay, Duration delay) {
            if (pause) {
                // widen the window in which other threads may start the scheduler too
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            RecordedFuture future = new RecordedFuture();
            scheduled.add(new Scheduled(cron, zoneId, initialDelay, delay, future));
            return future;
        }

        @Override
        public ScheduledFuture<?> schedule(String cron, String timezoneId, Runnable command) {
            return record(cron, timezoneId, null, null);
        }

        @Override
        public ScheduledFuture<?> schedule(String cron, Runnable command) {
            return record(cron, null, null, null);
        }

        @Override
        public <V> ScheduledFuture<V> schedule(String cron, Callable<V> command) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScheduledFuture<?> schedule(Duration delay, Runnable command) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <V> ScheduledFuture<V> schedule(Duration delay, Callable<V> callable) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScheduledFuture<?> scheduleAtFixedRate(Duration initialDelay, Duration period, Runnable command) {
            return record(null, null, initialDelay, period);
        }

        @Override
        public ScheduledFuture<?> scheduleWithFixedDelay(Duration initialDelay, Duration delay, Runnable command) {
            return record(null, null, initialDelay, delay);
        }
    }

    private static final class RecordedFuture implements ScheduledFuture<Object> {

        private final AtomicBoolean cancelled = new AtomicBoolean();

        @Override
        public long getDelay(TimeUnit unit) {
            return 0;
        }

        @Override
        public int compareTo(Delayed other) {
            return 0;
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            return cancelled.compareAndSet(false, true);
        }

        @Override
        public boolean isCancelled() {
            return cancelled.get();
        }

        @Override
        public boolean isDone() {
            return cancelled.get();
        }

        @Override
        public Object get() {
            return null;
        }

        @Override
        public Object get(long timeout, TimeUnit unit) {
            return null;
        }
    }
}
