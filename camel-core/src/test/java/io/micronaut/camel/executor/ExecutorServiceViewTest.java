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
package io.micronaut.camel.executor;

import io.micronaut.context.propagation.instrument.execution.ContextPropagatingExecutorService;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import io.micronaut.core.propagation.ThreadPropagatedContextElement;
import org.apache.camel.util.concurrent.ThreadPoolRejectedPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutorServiceViewTest {

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    @AfterEach
    void close() {
        executor.shutdownNow();
    }

    @Test
    void runsAtMostTheMaximumNumberOfTasksAtATime() throws Exception {
        var view = new ExecutorServiceView("test", executor, 2, 2, Integer.MAX_VALUE, ThreadPoolRejectedPolicy.Abort);
        var current = new AtomicInteger();
        var max = new AtomicInteger();
        var done = new CountDownLatch(20);
        for (int i = 0; i < 20; i++) {
            view.execute(() -> {
                max.accumulateAndGet(current.incrementAndGet(), Math::max);
                sleep(5);
                current.decrementAndGet();
                done.countDown();
            });
        }
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertEquals(2, max.get());
    }

    @Test
    void aPoolOfOneRunsItsTasksInOrder() throws Exception {
        // the default profile of Camel: the pool grows only once 1000 tasks wait
        var view = new ExecutorServiceView("test", executor, 1, 20, 1000, ThreadPoolRejectedPolicy.CallerRuns);
        List<Integer> order = new CopyOnWriteArrayList<>();
        IntStream.range(0, 50).forEach(i -> view.execute(() -> order.add(i)));
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(IntStream.range(0, 50).boxed().toList(), order);
    }

    @Test
    void growsUpToTheMaximumPoolSizeOnlyOnceTheQueueIsFull() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 3, 2, ThreadPoolRejectedPolicy.Abort);
        var release = new CountDownLatch(1);
        Set<Integer> started = ConcurrentHashMap.newKeySet();
        var done = new CountDownLatch(5);
        for (int i = 1; i <= 5; i++) {
            int task = i;
            view.execute(() -> {
                started.add(task);
                await(release);
                done.countDown();
            });
        }
        // the first task runs, the next two wait in the queue, and the pool grows for the last two
        waitUntil(() -> started.size() == 3);
        Thread.sleep(50);
        assertEquals(Set.of(1, 4, 5), started);
        // the queue is full and the pool at its maximum size
        assertThrows(RejectedExecutionException.class, () -> view.execute(() -> { }));
        release.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertEquals(Set.of(1, 2, 3, 4, 5), started);
    }

    @Test
    void handsTheTasksOffWithoutAQueue() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 2, 0, ThreadPoolRejectedPolicy.Abort);
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(2);
        for (int i = 0; i < 2; i++) {
            view.execute(() -> {
                started.countDown();
                await(release);
            });
        }
        assertTrue(started.await(10, TimeUnit.SECONDS));
        assertThrows(RejectedExecutionException.class, () -> view.execute(() -> { }));
        release.countDown();
    }

    @Test
    void appliesTheRejectedPolicyWhenTheExecutorRejectsTheTask() throws Exception {
        ExecutorService closed = Executors.newSingleThreadExecutor();
        closed.shutdown();

        var abort = new ExecutorServiceView("test", closed, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        assertThrows(RejectedExecutionException.class, () -> abort.execute(() -> { }));
        abort.shutdown();
        assertTrue(abort.awaitTermination(1, TimeUnit.SECONDS));

        var callerRuns = new ExecutorServiceView("test", closed, 1, 1, 10, ThreadPoolRejectedPolicy.CallerRuns);
        var caller = new Thread[1];
        callerRuns.execute(() -> caller[0] = Thread.currentThread());
        assertEquals(Thread.currentThread(), caller[0]);
        callerRuns.shutdown();
        assertTrue(callerRuns.awaitTermination(1, TimeUnit.SECONDS));
    }

    @Test
    void aFailingTaskDoesNotStopTheWaitingTasks() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        var release = new CountDownLatch(1);
        List<Integer> ran = new CopyOnWriteArrayList<>();
        view.execute(() -> {
            await(release);
            throw new IllegalStateException("failed");
        });
        view.execute(() -> ran.add(1));
        view.execute(() -> ran.add(2));
        release.countDown();
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(List.of(1, 2), ran);
    }

    @Test
    void rejectsTheTasksThatDoNotFit() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, 1, ThreadPoolRejectedPolicy.Abort);
        var release = new CountDownLatch(1);
        view.execute(() -> await(release));
        view.execute(() -> { });
        assertThrows(RejectedExecutionException.class, () -> view.execute(() -> { }));
        release.countDown();
    }

    @Test
    void runsTheTasksThatDoNotFitInTheCallerWithCallerRuns() {
        var view = new ExecutorServiceView("test", executor, 1, 1, 0, ThreadPoolRejectedPolicy.CallerRuns);
        var release = new CountDownLatch(1);
        view.execute(() -> await(release));
        var caller = new Thread[1];
        view.execute(() -> caller[0] = Thread.currentThread());
        assertEquals(Thread.currentThread(), caller[0]);
        release.countDown();
    }

    @Test
    void shuttingThePoolDownLeavesTheExecutorRunning() throws Exception {
        var view = new ExecutorServiceView("test", executor, 4, 4, Integer.MAX_VALUE, ThreadPoolRejectedPolicy.Abort);
        var ran = new AtomicInteger();
        for (int i = 0; i < 10; i++) {
            view.execute(() -> {
                sleep(2);
                ran.incrementAndGet();
            });
        }
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
        assertTrue(view.isTerminated());
        assertEquals(10, ran.get());
        assertThrows(RejectedExecutionException.class, () -> view.execute(() -> { }));
        assertFalse(executor.isShutdown());
    }

    @Test
    void shutdownNowInterruptsTheRunningTasksAndReturnsTheWaitingOnes() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, Integer.MAX_VALUE, ThreadPoolRejectedPolicy.Abort);
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        view.execute(() -> {
            started.countDown();
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
        });
        view.execute(() -> { });
        assertTrue(started.await(10, TimeUnit.SECONDS));
        assertEquals(1, view.shutdownNow().size());
        assertTrue(interrupted.await(10, TimeUnit.SECONDS));
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
        assertFalse(executor.isShutdown());
    }

    @Test
    void shutdownWakesTheThreadsAwaitingTheTerminationOfAnIdlePool() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, Integer.MAX_VALUE, ThreadPoolRejectedPolicy.Abort);
        var waiting = new CountDownLatch(1);
        Future<Boolean> terminated = executor.submit(() -> {
            waiting.countDown();
            return view.awaitTermination(60, TimeUnit.SECONDS);
        });
        assertTrue(waiting.await(10, TimeUnit.SECONDS));
        Thread.sleep(50);
        view.shutdown();
        assertTrue(terminated.get(10, TimeUnit.SECONDS));
    }

    @Test
    void shutdownNowWakesTheThreadsAwaitingTheTerminationOfAnIdlePool() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, Integer.MAX_VALUE, ThreadPoolRejectedPolicy.Abort);
        var waiting = new CountDownLatch(1);
        Future<Boolean> terminated = executor.submit(() -> {
            waiting.countDown();
            return view.awaitTermination(60, TimeUnit.SECONDS);
        });
        assertTrue(waiting.await(10, TimeUnit.SECONDS));
        Thread.sleep(50);
        view.shutdownNow();
        assertTrue(terminated.get(10, TimeUnit.SECONDS));
    }

    @Test
    void rejectsANullTaskWithoutTakingASlot() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, Integer.MAX_VALUE, ThreadPoolRejectedPolicy.Abort);
        assertThrows(NullPointerException.class, () -> view.execute(null));
        var ran = new CountDownLatch(1);
        view.execute(ran::countDown);
        assertTrue(ran.await(10, TimeUnit.SECONDS));
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void theThreadsGoBackToTheExecutorWithoutTheInterruptStatusOfTheTasks() throws Exception {
        var interruptedAfterTask = new CopyOnWriteArrayList<Boolean>();
        var recording = new DelegatingExecutor(executor) {
            @Override
            public void execute(Runnable command) {
                executor.execute(() -> {
                    command.run();
                    interruptedAfterTask.add(Thread.currentThread().isInterrupted());
                });
            }
        };
        var view = new ExecutorServiceView("test", recording, 1, 1, Integer.MAX_VALUE, ThreadPoolRejectedPolicy.Abort);
        var release = new CountDownLatch(1);
        // as a task cancelled with Future.cancel(true) while it ends
        view.execute(() -> {
            await(release);
            Thread.currentThread().interrupt();
        });
        // the next task waits, and runs on the thread of the first one once it ends
        var interruptedInNext = new CopyOnWriteArrayList<Boolean>();
        view.execute(() -> interruptedInNext.add(Thread.currentThread().isInterrupted()));
        release.countDown();
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(List.of(false), interruptedInNext);
        // the worker ran both tasks, and its thread went back to the executor without the interrupt status
        waitUntil(() -> !interruptedAfterTask.isEmpty());
        assertEquals(List.of(false), interruptedAfterTask);
    }

    @Test
    void aCallerBlockedByTheBlockPolicyStopsWaitingWhenInterrupted() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, 0, ThreadPoolRejectedPolicy.Block);
        var release = new CountDownLatch(1);
        view.execute(() -> await(release));
        var outcome = new CompletableFuture<Throwable>();
        var interruptedAfter = new AtomicBoolean();
        Thread caller = Thread.ofPlatform().start(() -> {
            try {
                view.execute(() -> { });
                outcome.complete(null);
            } catch (Throwable e) {
                interruptedAfter.set(Thread.currentThread().isInterrupted());
                outcome.complete(e);
            }
        });
        Thread.sleep(50);
        caller.interrupt();
        try {
            assertInstanceOf(RejectedExecutionException.class, outcome.get(5, TimeUnit.SECONDS));
            assertTrue(interruptedAfter.get());
        } finally {
            release.countDown();
            caller.join(10_000);
        }
    }

    @Test
    void releasesTheSlotWhenTheExecutorThrowsAnError() throws Exception {
        var failures = new AtomicInteger(1);
        var failing = new DelegatingExecutor(executor) {
            @Override
            public void execute(Runnable command) {
                if (failures.getAndDecrement() > 0) {
                    throw new OutOfMemoryError("unable to create native thread");
                }
                executor.execute(command);
            }
        };
        var view = new ExecutorServiceView("test", failing, 1, 1, Integer.MAX_VALUE, ThreadPoolRejectedPolicy.Abort);
        assertThrows(OutOfMemoryError.class, () -> view.execute(() -> { }));
        var ran = new CountDownLatch(1);
        view.execute(ran::countDown);
        assertTrue(ran.await(10, TimeUnit.SECONDS));
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void aWaitingTaskRunsInThePropagatedContextOfItsSubmitterNotOfThePreviousTask() throws Exception {
        // as the Micronaut executors with propagate-context, which capture the context (such as the OpenTelemetry
        // context of Micronaut Tracing) of the thread handing them a task
        var view = new ExecutorServiceView("test", ContextPropagatingExecutorService.instrument(executor), 1,
            1, Integer.MAX_VALUE, ThreadPoolRejectedPolicy.Abort);
        var release = new CountDownLatch(1);
        var seen = new ConcurrentHashMap<String, String>();
        PropagatedContext.empty().plus(new Trace("first")).propagate(() -> view.execute(() -> {
            seen.put("first", currentTrace());
            await(release);
        }));
        PropagatedContext.empty().plus(new Trace("second")).propagate(() -> view.execute(() -> seen.put("second", currentTrace())));
        view.execute(() -> seen.put("third", currentTrace()));
        release.countDown();
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(Map.of("first", "first", "second", "second", "third", "none"), seen);
    }

    @Test
    void runsTheWaitingTasksWhenTheExecutorNoLongerAcceptsTasks() throws Exception {
        ExecutorService single = Executors.newSingleThreadExecutor();
        try {
            var view = new ExecutorServiceView("test", single, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
            var started = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            List<Integer> ran = new CopyOnWriteArrayList<>();
            view.execute(() -> {
                started.countDown();
                await(release);
                ran.add(0);
            });
            view.execute(() -> ran.add(1));
            view.execute(() -> ran.add(2));
            assertTrue(started.await(10, TimeUnit.SECONDS));
            // the executor rejects new tasks, and finishes the running one
            single.shutdown();
            release.countDown();
            view.shutdown();
            assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
            assertEquals(List.of(0, 1, 2), ran);
        } finally {
            single.shutdownNow();
        }
    }

    @Test
    void shutdownNowReturnsTheTasksThatTheExecutorHasNotStarted() throws Exception {
        ExecutorService single = Executors.newSingleThreadExecutor();
        try {
            var release = new CountDownLatch(1);
            single.execute(() -> await(release));
            var view = new ExecutorServiceView("test", single, 2, 2, 10, ThreadPoolRejectedPolicy.Abort);
            var ran = new AtomicInteger();
            List<Runnable> tasks = IntStream.range(0, 3).<Runnable>mapToObj(i -> ran::incrementAndGet).toList();
            // the executor is busy: two tasks wait in it, and the third in the pool
            tasks.forEach(view::execute);

            assertEquals(tasks, view.shutdownNow());
            assertTrue(view.awaitTermination(1, TimeUnit.SECONDS), "no task runs");
            release.countDown();
            single.submit(() -> { }).get(10, TimeUnit.SECONDS);
            assertEquals(0, ran.get());
            assertTrue(view.isTerminated());
        } finally {
            single.shutdownNow();
        }
    }

    @Test
    void releasesTheSlotOnceWhenTheExecutorRunsTheTaskInTheCallerAndThrows() throws Exception {
        // as a caller-runs policy
        var inline = new DelegatingExecutor(executor) {
            @Override
            public void execute(Runnable command) {
                command.run();
                throw new IllegalStateException("after the task");
            }
        };
        var view = new ExecutorServiceView("test", inline, 1, 1, 10, ThreadPoolRejectedPolicy.CallerRuns);
        var ran = new AtomicInteger();
        for (int i = 0; i < 2; i++) {
            assertThrows(IllegalStateException.class, () -> view.execute(() -> {
                ran.incrementAndGet();
                throw new IllegalArgumentException("failed");
            }));
        }
        assertEquals(2, ran.get(), "each task runs once");
        view.shutdown();
        assertTrue(view.awaitTermination(1, TimeUnit.SECONDS));
    }

    @Test
    void aWaitingTaskDoesNotSeeWhatTheContextOfThePreviousTaskBindsToTheThread() throws Exception {
        var view = new ExecutorServiceView("test", ContextPropagatingExecutorService.instrument(executor), 1, 1, 10,
            ThreadPoolRejectedPolicy.Abort);
        var release = new CountDownLatch(1);
        PropagatedContext.empty().plus(new BoundTrace("first")).propagate(() -> view.execute(() -> await(release)));
        Future<String> unbound = view.submit(BOUND::get);
        Future<String> second = PropagatedContext.empty().plus(new BoundTrace("second")).propagate(() -> view.submit(BOUND::get));
        release.countDown();

        assertNull(unbound.get(10, TimeUnit.SECONDS));
        assertEquals("second", second.get(10, TimeUnit.SECONDS));
    }

    @Test
    void aTaskWhoseContextFailsIsCancelledAndThePoolGoesOn() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        var release = new CountDownLatch(1);
        view.execute(() -> await(release));
        var failing = new CompletableFuture<Future<?>>();
        // the context fails to bind to the thread of the pool only
        PropagatedContext context = PropagatedContext.empty().plus(new FailingElement(Thread.currentThread()));
        context.propagate(() -> failing.complete(view.submit(() -> { })));
        Future<Integer> next = view.submit(() -> 1);
        release.countDown();

        assertThrows(CancellationException.class, () -> failing.get().get(10, TimeUnit.SECONDS));
        assertEquals(1, next.get(10, TimeUnit.SECONDS));
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void aCompletionServiceHandsOutACompletedFutureWhenTheContextOfItsTaskFails() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        var completionService = new ExecutorCompletionService<Integer>(view);
        PropagatedContext context = PropagatedContext.empty().plus(new FailingElement(Thread.currentThread()));
        var submitted = new CompletableFuture<List<Future<Integer>>>();
        context.propagate(() -> submitted.complete(List.of(
            completionService.submit(() -> 1), completionService.submit(() -> { }, 2))));

        for (Future<Integer> future : submitted.get()) {
            Future<Integer> completed = completionService.poll(10, TimeUnit.SECONDS);
            assertSame(future, completed);
            assertThrows(CancellationException.class, () -> completed.get(5, TimeUnit.SECONDS));
        }
        // the pool goes on, and a task that is not submitted does not touch the future of the previous one
        Future<Integer> next = completionService.submit(() -> 3);
        context.propagate(() -> view.execute(() -> { }));
        assertSame(next, completionService.poll(10, TimeUnit.SECONDS));
        assertEquals(3, next.get(5, TimeUnit.SECONDS));
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void onlyTheTaskWhoseContextFailsIsCancelledWhenSeveralAreInvoked() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        Thread submitter = Thread.currentThread();
        var bindings = new AtomicInteger();
        // the context fails to bind for the first task only
        var failingOnce = new ThreadPropagatedContextElement<String>() {
            @Override
            public String updateThreadContext() {
                if (Thread.currentThread() != submitter && bindings.getAndIncrement() == 0) {
                    throw new IllegalStateException("cannot bind");
                }
                return "";
            }

            @Override
            public void restoreThreadContext(String previous) {
                // nothing is bound
            }
        };
        List<Callable<Integer>> tasks = List.of(() -> 1, () -> 2, () -> 3);
        // with a timeout, all the futures are created before the first task is executed
        List<Future<Integer>> futures = PropagatedContext.empty().plus(failingOnce)
            .propagateCall(() -> view.invokeAll(tasks, 10, TimeUnit.SECONDS));

        assertThrows(CancellationException.class, () -> futures.get(0).get(5, TimeUnit.SECONDS));
        assertEquals(2, futures.get(1).get(5, TimeUnit.SECONDS));
        assertEquals(3, futures.get(2).get(5, TimeUnit.SECONDS));
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void shutdownNowInterruptsATaskThatRanAnotherOneInItsThread() throws Exception {
        var inline = new DelegatingExecutor(executor) {
            @Override
            public void execute(Runnable command) {
                command.run();
            }
        };
        var view = new ExecutorServiceView("test", inline, 2, 2, 10, ThreadPoolRejectedPolicy.Abort);
        var nestedDone = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        executor.execute(() -> view.execute(() -> {
            view.execute(() -> { });
            nestedDone.countDown();
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
        }));
        assertTrue(nestedDone.await(10, TimeUnit.SECONDS));

        view.shutdownNow();

        assertTrue(interrupted.await(5, TimeUnit.SECONDS));
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void aTaskIsNotKeptWhileTheWorkerRunsTheNextOnes() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        var first = new CountDownLatch(1);
        var second = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var reference = executeLargeTask(view, first);
        var secondEnded = new AtomicBoolean();
        view.execute(() -> {
            secondStarted.countDown();
            try {
                // without a timeout: the worker is not to end before the assertion
                second.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            secondEnded.set(true);
        });
        first.countDown();
        try {
            assertTrue(secondStarted.await(10, TimeUnit.SECONDS));
            waitUntil(() -> {
                System.gc();
                return reference.get() == null;
            });
            assertFalse(secondEnded.get(), "the worker still runs");
        } finally {
            second.countDown();
        }
    }

    private static WeakReference<Object> executeLargeTask(ExecutorServiceView view, CountDownLatch release) {
        Object state = new Object();
        view.execute(() -> {
            await(release);
            state.hashCode();
        });
        return new WeakReference<>(state);
    }

    @Test
    void aTaskIsNotAcceptedWhileTheExecutorMayRejectTheOnlyWorker() throws Exception {
        var handover = new Handover(executor, Integer.MAX_VALUE);
        var view = new ExecutorServiceView("test", handover, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        var ran = new AtomicInteger();
        Future<?> first = executor.submit(() -> view.execute(ran::incrementAndGet));
        assertTrue(handover.started.await(10, TimeUnit.SECONDS));
        // not a Future: nothing but the exception of execute tells that it does not run
        Future<?> second = executor.submit(() -> view.execute(ran::incrementAndGet));
        assertThrows(TimeoutException.class, () -> second.get(50, TimeUnit.MILLISECONDS));
        handover.end.countDown();

        for (Future<?> submitted : List.of(first, second)) {
            var failure = assertThrows(ExecutionException.class, () -> submitted.get(10, TimeUnit.SECONDS));
            assertInstanceOf(RejectedExecutionException.class, failure.getCause());
        }
        assertEquals(0, ran.get());
        view.shutdown();
        assertTrue(view.awaitTermination(1, TimeUnit.SECONDS));
    }

    @Test
    void aTaskStartsAWorkerWhenTheExecutorRejectsTheOneItWouldWaitFor() throws Exception {
        var handover = new Handover(executor, 1);
        var view = new ExecutorServiceView("test", handover, 1, 1, 10, ThreadPoolRejectedPolicy.CallerRuns);
        var firstThread = new CompletableFuture<Thread>();
        var secondThread = new CompletableFuture<Thread>();
        Future<Thread> first = executor.submit(() -> {
            view.execute(() -> firstThread.complete(Thread.currentThread()));
            return Thread.currentThread();
        });
        assertTrue(handover.started.await(10, TimeUnit.SECONDS));
        Future<Thread> second = executor.submit(() -> {
            view.execute(() -> secondThread.complete(Thread.currentThread()));
            return Thread.currentThread();
        });
        assertThrows(TimeoutException.class, () -> second.get(50, TimeUnit.MILLISECONDS));
        handover.end.countDown();

        assertEquals(first.get(10, TimeUnit.SECONDS), firstThread.get(10, TimeUnit.SECONDS), "the caller runs the rejected task");
        assertNotEquals(second.get(10, TimeUnit.SECONDS), secondThread.get(10, TimeUnit.SECONDS), "a new worker runs the other one");
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void shutdownNowRejectsATaskThatWaitsForTheHandoverOfAWorker() throws Exception {
        var handover = new Handover(executor, 0);
        var view = new ExecutorServiceView("test", handover, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        var ran = new AtomicInteger();
        Runnable task = ran::incrementAndGet;
        Future<?> first = executor.submit(() -> view.execute(task));
        assertTrue(handover.started.await(10, TimeUnit.SECONDS));
        Future<?> second = executor.submit(() -> view.execute(ran::incrementAndGet));
        assertThrows(TimeoutException.class, () -> second.get(50, TimeUnit.MILLISECONDS));

        assertEquals(List.of(task), view.shutdownNow());

        assertThrows(ExecutionException.class, () -> second.get(10, TimeUnit.SECONDS));
        assertTrue(view.awaitTermination(1, TimeUnit.SECONDS));
        handover.end.countDown();
        first.get(10, TimeUnit.SECONDS);
        assertEquals(0, ran.get());
    }

    @Test
    void theTasksThatWaitedForTheSlotOfATaskThatRanInTheCallerRun() throws Exception {
        var handedOver = new AtomicInteger();
        var secondInline = new DelegatingExecutor(executor) {
            @Override
            public void execute(Runnable command) {
                if (handedOver.incrementAndGet() == 2) {
                    command.run();
                } else {
                    executor.execute(command);
                }
            }
        };
        var view = new ExecutorServiceView("test", secondInline, 2, 2, 10, ThreadPoolRejectedPolicy.Abort);
        var release = new CountDownLatch(1);
        view.execute(() -> await(release));
        var waiting = new CompletableFuture<Future<Integer>>();
        view.execute(() -> waiting.complete(view.submit(() -> 1)));
        try {
            assertEquals(1, waiting.get(10, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS), "the first task still runs");
        } finally {
            release.countDown();
        }
    }

    @Test
    void aWaitingTaskDoesNotRunInTheThreadOfAnotherSubmitter() throws Exception {
        for (int rejectedFrom : new int[] {Integer.MAX_VALUE, 2}) {
            var handedOver = new AtomicInteger();
            // as an executor whose policy is to run a task in its caller, which rejects the tasks once it is shut down
            var inline = new DelegatingExecutor(executor) {
                @Override
                public void execute(Runnable command) {
                    if (handedOver.incrementAndGet() >= rejectedFrom) {
                        throw new RejectedExecutionException("shut down");
                    }
                    command.run();
                }
            };
            var view = new ExecutorServiceView("test", inline, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
            var started = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            Thread caller = Thread.ofPlatform().start(() ->
                PropagatedContext.empty().plus(new BoundTrace("caller")).propagate(() -> view.execute(() -> {
                    started.countDown();
                    await(release);
                })));
            assertTrue(started.await(10, TimeUnit.SECONDS));
            List<String> bound = new CopyOnWriteArrayList<>();
            List<Thread> threads = new CopyOnWriteArrayList<>();
            Runnable task = () -> {
                bound.add(String.valueOf(BOUND.get()));
                threads.add(Thread.currentThread());
            };
            view.execute(task);
            PropagatedContext.empty().plus(new BoundTrace("other")).propagate(() -> view.execute(task));
            release.countDown();
            view.shutdown();

            assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
            assertEquals(List.of("null", "other"), bound);
            assertFalse(threads.contains(caller));
            caller.join(10_000);
        }
    }

    @Test
    void theWaitingTasksRunWhenTheExecutorDiscardsTheirWorker() throws Exception {
        // the policy runs a task in its caller, and discards it once the executor is shut down
        var saturated = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>(), new ThreadPoolExecutor.CallerRunsPolicy());
        var release = new CountDownLatch(1);
        try {
            saturated.execute(() -> await(release));
            var view = new ExecutorServiceView("test", saturated, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
            var started = new CountDownLatch(1);
            var end = new CountDownLatch(1);
            Thread.ofPlatform().start(() -> view.execute(() -> {
                started.countDown();
                await(end);
            }));
            assertTrue(started.await(10, TimeUnit.SECONDS));
            Future<Integer> first = view.submit(() -> 1);
            Future<Integer> second = view.submit(() -> 2);
            saturated.shutdown();
            end.countDown();

            assertEquals(1, first.get(5, TimeUnit.SECONDS));
            assertEquals(2, second.get(5, TimeUnit.SECONDS));
            view.shutdown();
            assertTrue(view.awaitTermination(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            saturated.shutdownNow();
        }
    }

    @Test
    void appliesTheRejectedPolicyWhenTheExecutorDiscardsTheTask() throws Exception {
        var closed = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>(), new ThreadPoolExecutor.CallerRunsPolicy());
        closed.shutdown();

        var abort = new ExecutorServiceView("test", closed, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        assertThrows(RejectedExecutionException.class, () -> abort.execute(() -> { }));
        abort.shutdown();
        assertTrue(abort.awaitTermination(1, TimeUnit.SECONDS));

        var callerRuns = new ExecutorServiceView("test", closed, 1, 1, 10, ThreadPoolRejectedPolicy.CallerRuns);
        var caller = new Thread[1];
        callerRuns.execute(() -> caller[0] = Thread.currentThread());
        assertEquals(Thread.currentThread(), caller[0]);
        callerRuns.shutdown();
        assertTrue(callerRuns.awaitTermination(1, TimeUnit.SECONDS));
    }

    @Test
    void aTaskThatTheExecutorQueuesAsItShutsDownIsRejectedAndDoesNotRun() throws Exception {
        for (var policy : List.of(ThreadPoolRejectedPolicy.Abort, ThreadPoolRejectedPolicy.CallerRuns)) {
            ExecutorService single = Executors.newSingleThreadExecutor();
            var release = new CountDownLatch(1);
            try {
                single.execute(() -> await(release));
                var view = new ExecutorServiceView("test", new ShuttingDown(single, 1), 1, 1, 10, policy);
                List<Thread> ran = new CopyOnWriteArrayList<>();
                Runnable task = () -> ran.add(Thread.currentThread());
                if (policy == ThreadPoolRejectedPolicy.Abort) {
                    // as ThreadPoolExecutor.execute, which removes the task that it has just queued, and rejects it
                    assertThrows(RejectedExecutionException.class, () -> view.execute(task));
                } else {
                    view.execute(task);
                }
                view.shutdown();
                assertTrue(view.awaitTermination(1, TimeUnit.SECONDS));

                // the executor ends the tasks of its queue
                release.countDown();
                assertTrue(single.awaitTermination(10, TimeUnit.SECONDS));
                assertEquals(policy == ThreadPoolRejectedPolicy.Abort ? List.of() : List.of(Thread.currentThread()), ran);
            } finally {
                release.countDown();
                single.shutdownNow();
            }
        }
    }

    @Test
    void aWaitingTaskRunsOnceWhenTheExecutorQueuesItsWorkerAsItShutsDown() throws Exception {
        ExecutorService single = Executors.newSingleThreadExecutor();
        var release = new CountDownLatch(1);
        try {
            single.execute(() -> await(release));
            var view = new ExecutorServiceView("test", new ShuttingDown(single, 2), 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
            var ran = new AtomicInteger();
            var waiting = new CompletableFuture<Future<Integer>>();
            // the first task runs in this thread, and the second waits for it
            view.execute(() -> waiting.complete(view.submit(ran::incrementAndGet)));

            assertEquals(1, waiting.get(5, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS));
            view.shutdown();
            assertTrue(view.awaitTermination(5, TimeUnit.SECONDS));
            release.countDown();
            assertTrue(single.awaitTermination(10, TimeUnit.SECONDS));
            assertEquals(1, ran.get());
        } finally {
            release.countDown();
            single.shutdownNow();
        }
    }

    @Test
    void shutdownNowReturnsTheTaskThatACallerLeftToTheExecutor() throws Exception {
        var handedOver = new AtomicInteger();
        var leftToTheExecutor = new CompletableFuture<Runnable>();
        var firstInline = new DelegatingExecutor(executor) {
            @Override
            public void execute(Runnable command) {
                if (handedOver.incrementAndGet() == 1) {
                    command.run();
                } else {
                    leftToTheExecutor.complete(command);
                }
            }
        };
        var view = new ExecutorServiceView("test", firstInline, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        var ran = new AtomicInteger();
        Runnable waiting = ran::incrementAndGet;
        view.execute(() -> view.execute(waiting));
        Runnable worker = leftToTheExecutor.get(10, TimeUnit.SECONDS);

        assertEquals(List.of(waiting), view.shutdownNow());
        assertTrue(view.awaitTermination(1, TimeUnit.SECONDS));
        worker.run();
        assertEquals(0, ran.get());
        assertTrue(view.isTerminated());
    }

    @Test
    void aCallerWithTheBlockPolicyStopsWaitingForAHandoverWhenInterrupted() throws Exception {
        var handover = new Handover(executor, 0);
        var view = new ExecutorServiceView("test", handover, 1, 1, 10, ThreadPoolRejectedPolicy.Block);
        executor.execute(() -> view.execute(() -> { }));
        assertTrue(handover.started.await(10, TimeUnit.SECONDS));
        var ran = new AtomicInteger();
        var outcome = new CompletableFuture<Throwable>();
        Thread caller = Thread.ofPlatform().start(() -> {
            try {
                view.execute(ran::incrementAndGet);
                outcome.complete(null);
            } catch (RejectedExecutionException e) {
                outcome.complete(e);
            }
        });
        caller.interrupt();

        try {
            assertInstanceOf(RejectedExecutionException.class, outcome.get(5, TimeUnit.SECONDS));
        } finally {
            handover.end.countDown();
        }
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(0, ran.get());
    }

    @Test
    void anExceptionThatCannotBeLoggedDoesNotStopThePool() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        view.execute(() -> {
            throw new IllegalStateException() {
                @Override
                public String getMessage() {
                    throw new UnsupportedOperationException("no message");
                }
            };
        });

        assertEquals(1, view.submit(() -> 1).get(5, TimeUnit.SECONDS));
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void aFailingCancellationDoesNotStopThePool() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        var release = new CountDownLatch(1);
        view.execute(() -> await(release));
        var failing = new FutureTask<>(() -> 0) {
            @Override
            protected void done() {
                throw new IllegalStateException("callback");
            }
        };
        PropagatedContext.empty().plus(new FailingElement(Thread.currentThread())).propagate(() -> view.execute(failing));
        Future<Integer> next = view.submit(() -> 1);
        release.countDown();

        assertEquals(1, next.get(10, TimeUnit.SECONDS));
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void keepsTheInterruptStatusOfACallerThatRunsTheTask() {
        var inline = new DelegatingExecutor(executor) {
            @Override
            public void execute(Runnable command) {
                command.run();
            }
        };
        var view = new ExecutorServiceView("test", inline, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        Thread.currentThread().interrupt();
        view.execute(() -> { });
        assertTrue(Thread.interrupted());
    }

    @Test
    void aTaskSubmittedAsTheLastOneEndsIsNotLeftWaiting() throws Exception {
        var view = new ExecutorServiceView("test", executor, 1, 1, 10, ThreadPoolRejectedPolicy.Abort);
        for (int i = 0; i < 20_000; i++) {
            // the worker of the previous task is about to find the queue empty
            view.submit(() -> { }).get(10, TimeUnit.SECONDS);
        }
        view.shutdown();
        assertTrue(view.awaitTermination(10, TimeUnit.SECONDS));
    }

    private static String currentTrace() {
        return PropagatedContext.find().flatMap(context -> context.find(Trace.class)).map(Trace::id).orElse("none");
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "timed out");
            Thread.sleep(5);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record Trace(String id) implements PropagatedContextElement {
    }

    private static final ThreadLocal<String> BOUND = new ThreadLocal<>();

    /**
     * Binds its value to a thread local, as the tracing context does.
     */
    private record BoundTrace(String id) implements ThreadPropagatedContextElement<String> {

        @Override
        public String updateThreadContext() {
            String previous = BOUND.get();
            BOUND.set(id);
            return previous;
        }

        @Override
        public void restoreThreadContext(String previous) {
            if (previous == null) {
                BOUND.remove();
            } else {
                BOUND.set(previous);
            }
        }
    }

    private record FailingElement(Thread submitter) implements ThreadPropagatedContextElement<String> {

        @Override
        public String updateThreadContext() {
            if (Thread.currentThread() != submitter) {
                throw new IllegalStateException("cannot bind");
            }
            return "";
        }

        @Override
        public void restoreThreadContext(String previous) {
            // nothing is bound
        }
    }

    /**
     * An executor whose first hand-over waits for the test, and which rejects the first ones.
     */
    private static final class Handover extends DelegatingExecutor {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch end = new CountDownLatch(1);
        private final ExecutorService executor;
        private final AtomicInteger rejections;

        Handover(ExecutorService executor, int rejections) {
            super(executor);
            this.executor = executor;
            this.rejections = new AtomicInteger(rejections);
        }

        @Override
        public void execute(Runnable command) {
            started.countDown();
            ExecutorServiceViewTest.await(end);
            if (rejections.getAndDecrement() > 0) {
                throw new RejectedExecutionException("full");
            }
            executor.execute(command);
        }
    }

    /**
     * An executor that runs the tasks before the given one in their caller, and shuts down once it has queued that one.
     */
    private static final class ShuttingDown extends DelegatingExecutor {
        private final ExecutorService executor;
        private final AtomicInteger remaining;

        ShuttingDown(ExecutorService executor, int queued) {
            super(executor);
            this.executor = executor;
            this.remaining = new AtomicInteger(queued);
        }

        @Override
        public void execute(Runnable command) {
            if (remaining.decrementAndGet() > 0) {
                command.run();
            } else {
                executor.execute(command);
                executor.shutdown();
            }
        }
    }

    private static class DelegatingExecutor extends AbstractExecutorService {

        private final ExecutorService delegate;

        DelegatingExecutor(ExecutorService delegate) {
            this.delegate = delegate;
        }

        @Override
        public void execute(Runnable command) {
            delegate.execute(command);
        }

        @Override
        public void shutdown() {
            delegate.shutdown();
        }

        @Override
        public List<Runnable> shutdownNow() {
            return delegate.shutdownNow();
        }

        @Override
        public boolean isShutdown() {
            return delegate.isShutdown();
        }

        @Override
        public boolean isTerminated() {
            return delegate.isTerminated();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return delegate.awaitTermination(timeout, unit);
        }
    }
}
