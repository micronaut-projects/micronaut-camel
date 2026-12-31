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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import org.apache.camel.util.concurrent.ThreadPoolRejectedPolicy;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A Camel thread pool whose tasks run on a shared Micronaut executor.
 *
 * <p>The pool keeps the limits of its Camel thread pool profile, as a JDK {@code ThreadPoolExecutor} does: up
 * to {@code corePoolSize} of its tasks run at a time, the others wait in a queue of {@code queueCapacity} tasks,
 * in order, and only when the queue is full do more tasks run at a time, up to {@code maxPoolSize}; the tasks
 * that do not fit then are rejected with the rejected policy of the profile. A queue capacity of 0 hands the
 * tasks off, as a {@code SynchronousQueue}. Each running task of the pool is a worker on the Micronaut
 * executor, which runs the waiting tasks after its own, as the threads of a JDK thread pool do, so the tasks
 * of a pool of one run one after the other. Camel shuts the pool down when the route or the context stops:
 * that stops the pool, never the Micronaut executor.</p>
 *
 * <p>A waiting task keeps the propagated context (such as the OpenTelemetry context of Micronaut Tracing)
 * of the thread that submitted it: the worker runs it in that context, never in the context of the task
 * that ran before it. The threads of the Micronaut executor run each task, and go back to it, without the
 * interrupt status that a previous task, or {@link #shutdownNow()}, left.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class ExecutorServiceView extends AbstractExecutorService {

    private static final Logger LOG = LoggerFactory.getLogger(ExecutorServiceView.class);

    private final String executorName;
    private final ExecutorService executor;
    private final int corePoolSize;
    private final int maxPoolSize;
    private final int queueCapacity;
    private final ThreadPoolRejectedPolicy rejectedPolicy;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition idle = lock.newCondition();
    private final Condition room = lock.newCondition();
    private final Condition handover = lock.newCondition();
    private final ArrayDeque<Waiting> queue = new ArrayDeque<>();
    // the threads that run tasks, with the number of workers in each: a task can run another one in its thread
    private final Map<Thread, Integer> threads = new HashMap<>();
    // the workers handed to the Micronaut executor that it has not started yet, in order
    private final Set<Worker> unstarted = new LinkedHashSet<>();
    // the last future that the thread created, until it executes a task: an ExecutorCompletionService creates one, and at
    // once executes another future, which wraps it
    private final ThreadLocal<@Nullable Future<?>> created = new ThreadLocal<>();
    private int running;
    // the running workers that the Micronaut executor has accepted or started: only they are sure to run the waiting tasks
    private int accepted;
    private boolean shutdown;
    private boolean stopped;

    /**
     * @param executorName   The name of the Micronaut executor
     * @param executor       The Micronaut executor
     * @param corePoolSize   The number of tasks that run at a time before tasks wait in the queue
     * @param maxPoolSize    The maximum number of tasks running at a time, once the queue is full
     * @param queueCapacity  The maximum number of waiting tasks, 0 to hand the tasks off
     * @param rejectedPolicy What to do with the tasks that do not fit
     */
    ExecutorServiceView(String executorName, ExecutorService executor, int corePoolSize, int maxPoolSize, int queueCapacity,
                        ThreadPoolRejectedPolicy rejectedPolicy) {
        this.executorName = executorName;
        this.executor = executor;
        this.corePoolSize = Math.max(1, corePoolSize);
        this.maxPoolSize = Math.max(this.corePoolSize, maxPoolSize);
        this.queueCapacity = Math.max(0, queueCapacity);
        this.rejectedPolicy = rejectedPolicy;
    }

    @Override
    protected <T> RunnableFuture<T> newTaskFor(Runnable runnable, T value) {
        return created(new SubmittedTask<>(Executors.callable(runnable, value)));
    }

    @Override
    protected <T> RunnableFuture<T> newTaskFor(Callable<T> callable) {
        return created(new SubmittedTask<>(callable));
    }

    private <T> RunnableFuture<T> created(RunnableFuture<T> future) {
        created.set(future);
        return future;
    }

    @Override
    public <T> List<Future<T>> invokeAll(Collection<? extends Callable<T>> tasks, long timeout, TimeUnit unit) throws InterruptedException {
        try {
            return super.invokeAll(tasks, timeout, unit);
        } finally {
            // it creates all the futures first, and may time out before it executes any
            created.remove();
        }
    }

    @Override
    public void execute(Runnable task) {
        Future<?> future = null;
        if (task instanceof Future<?> executed) {
            Future<?> last = created.get();
            future = executed instanceof SubmittedTask || last == null ? executed : last;
        }
        created.remove();
        // as any executor: a null task is rejected before it takes a slot that no task would release
        Objects.requireNonNull(task, "task");
        Worker worker = null;
        lock.lock();
        try {
            Place place = awaitPlace();
            if (place == Place.QUEUE) {
                queue.add(new Waiting(task, future, PropagatedContext.getOrEmpty()));
                return;
            }
            if (place == Place.WORKER) {
                worker = newWorker(task, future);
            }
        } finally {
            lock.unlock();
        }
        if (worker != null) {
            startWorker(worker);
        } else if (rejectedPolicy == ThreadPoolRejectedPolicy.CallerRuns) {
            task.run();
        } else {
            throw rejected(null);
        }
    }

    /**
     * Waits, with the lock, until the place of a new task is known.
     */
    private Place awaitPlace() {
        Place place = nextPlace();
        while (place == Place.AFTER_HANDOVER || place == Place.AFTER_ROOM) {
            awaitSignal(place == Place.AFTER_HANDOVER ? handover : room);
            place = nextPlace();
        }
        return place;
    }

    private Place nextPlace() {
        if (shutdown) {
            throw new RejectedExecutionException("The Camel thread pool on the Micronaut executor '" + executorName + "' is shut down");
        }
        if (running < corePoolSize) {
            return Place.WORKER;
        }
        if (queue.size() < queueCapacity) {
            // while every worker is still being handed to the Micronaut executor, which may reject them, a task that waits
            // for them would be lost after its submitter was told that it is accepted
            return accepted == 0 ? Place.AFTER_HANDOVER : Place.QUEUE;
        }
        if (running < maxPoolSize) {
            // the queue is full: grow, as a JDK thread pool
            return Place.WORKER;
        }
        return rejectedPolicy == ThreadPoolRejectedPolicy.Block ? Place.AFTER_ROOM : Place.NONE;
    }

    @SuppressWarnings("java:S2274") // awaitPlace calls it in a loop
    private void awaitSignal(Condition condition) {
        if (rejectedPolicy != ThreadPoolRejectedPolicy.Block) {
            // as a JDK thread pool, whose execute ignores the interrupt status of the caller
            condition.awaitUninterruptibly();
            return;
        }
        try {
            condition.await();
        } catch (InterruptedException e) {
            // as Camel's Block policy: an interrupted caller stops waiting, and the task is rejected
            Thread.currentThread().interrupt();
            throw new RejectedExecutionException("Interrupted while waiting for room in the Camel thread pool on the Micronaut executor '"
                + executorName + "'", e);
        }
    }

    private Worker newWorker(Runnable task, @Nullable Future<?> future) {
        Worker worker = new Worker(new Waiting(task, future, PropagatedContext.getOrEmpty()));
        running++;
        unstarted.add(worker);
        return worker;
    }

    private void startWorker(Worker worker) {
        try {
            // each task runs in the context of its submitter: an executor that propagates the context would keep that of
            // the first task, and what it binds to the thread, for the tasks that the worker runs after it
            PropagatedContext.empty().propagate(() -> executor.execute(worker));
            if (!executor.isShutdown()) {
                handedOver(worker);
                return;
            }
        } catch (RuntimeException | Error e) {
            if (abandon(worker)) {
                startFailed(worker, e);
            } else if (worker.started || e instanceof Error) {
                // the executor ran the worker in this thread, which has released its slot
                throw e;
            }
            // otherwise shutdownNow has returned the task
            return;
        }
        // the caller-runs policy of the JDK discards a task once its executor is shut down, without an exception. The executor
        // may also have queued the task just before: as a JDK thread pool that shuts down while it queues a task, the pool
        // takes it back and rejects it, so that its submitter knows that it does not run
        if (abandon(worker)) {
            startFailed(worker, new RejectedExecutionException("it is shut down"));
        }
    }

    /**
     * Handles a worker that the Micronaut executor did not start, whatever it throws: a RuntimeException as it no longer
     * accepts tasks, for example as it shuts down, or an Error such as an OutOfMemoryError when it cannot start a thread.
     */
    private void startFailed(Worker worker, Throwable cause) {
        if (cause instanceof Error error) {
            throw error;
        }
        if (rejectedPolicy != ThreadPoolRejectedPolicy.CallerRuns) {
            throw rejected((RuntimeException) cause);
        }
        worker.takeFirst().task().run();
    }

    /**
     * Notes that the Micronaut executor has the worker, unless it has already run it.
     */
    private void handedOver(Worker worker) {
        lock.lock();
        try {
            if (unstarted.contains(worker) && !worker.accepted) {
                accept(worker);
            }
        } finally {
            lock.unlock();
        }
    }

    private void accept(Worker worker) {
        worker.accepted = true;
        accepted++;
        handover.signalAll();
    }

    /**
     * @return Whether the worker is still to run its task, which shutdownNow no longer returns
     */
    private boolean start(Worker worker) {
        lock.lock();
        try {
            if (!unstarted.remove(worker)) {
                return false;
            }
            if (!worker.accepted) {
                accept(worker);
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Releases the slot of a worker that the Micronaut executor rejected. No task waits for it: tasks wait only once a worker
     * is accepted.
     *
     * @return Whether the worker did not start, and its task was not returned by shutdownNow
     */
    private boolean abandon(Worker worker) {
        lock.lock();
        try {
            if (!unstarted.remove(worker)) {
                return false;
            }
            running--;
            if (running == 0) {
                idle.signalAll();
            }
            room.signalAll();
            handover.signalAll();
            return true;
        } finally {
            lock.unlock();
        }
    }

    private RejectedExecutionException rejected(@Nullable RuntimeException cause) {
        return new RejectedExecutionException(cause != null
            ? "The Micronaut executor '" + executorName + "' of the Camel thread pool rejected the task: " + cause.getMessage()
            : "The Camel thread pool on the Micronaut executor '" + executorName + "' is full: " + maxPoolSize + " running and "
                + queueCapacity + " waiting tasks", cause);
    }

    /**
     * Runs a task, and then the waiting tasks, as a thread of a JDK thread pool does. A thread that submitted the task runs
     * only that one: the waiting tasks are of other submitters, and would see what is bound to the thread.
     *
     * @param next     The first task, which is not kept while the others run
     * @param inCaller Whether the thread is the one that submitted the task: it keeps its interrupt status, which is not
     *                 the pool's
     */
    private void work(@Nullable Waiting next, boolean inCaller) {
        Thread thread = Thread.currentThread();
        boolean interrupted = inCaller && Thread.interrupted();
        while (next != null) {
            lock.lock();
            try {
                threads.merge(thread, 1, Integer::sum);
                if (stopped) {
                    // as a JDK thread pool, which interrupts the tasks it runs once stopped
                    thread.interrupt();
                }
            } finally {
                lock.unlock();
            }
            run(next);
            finished(thread);
            if (inCaller) {
                next = null;
                Worker worker = nextWorkerOrRelease();
                if (worker != null) {
                    continueOnOwnThread(worker);
                }
            } else {
                next = nextOrRelease();
            }
        }
        if (interrupted) {
            thread.interrupt();
        }
    }

    /**
     * Takes the next waiting task for a new worker, which gets the slot of the current one, or else releases the slot.
     */
    private @Nullable Worker nextWorkerOrRelease() {
        lock.lock();
        try {
            Waiting next = nextOrRelease();
            if (next == null) {
                return null;
            }
            // with the lock that took the task: from now on, shutdownNow returns it and releases the slot
            Worker worker = new Worker(next);
            // this thread is not the one that submitted the task
            worker.submitter = null;
            // the slot stays counted as accepted
            worker.accepted = true;
            unstarted.add(worker);
            return worker;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Hands the worker that goes on for one that ran in the thread of a submitter to the Micronaut executor. A thread of the
     * pool does, so that an executor that runs tasks in its caller, again, does not run it in the thread of a submitter. The
     * pool has accepted the tasks, so that thread runs them itself if the executor does not.
     */
    private void continueOnOwnThread(Worker worker) {
        Thread.ofVirtual().name("camel-" + executorName).inheritInheritableThreadLocals(false).start(() -> {
            boolean handedOver = false;
            try {
                executor.execute(worker);
                // an executor that is shut down may have discarded the worker without an exception, or still have it: it does
                // not say, and a worker runs once
                handedOver = !executor.isShutdown();
            } catch (Throwable e) {
                LOG.debug("The Micronaut executor '{}' does not run the waiting tasks of its Camel thread pool", executorName, e);
            }
            if (!handedOver) {
                // unless the executor has started it
                worker.run();
            }
        });
    }

    private void finished(Thread thread) {
        lock.lock();
        try {
            // the thread belongs to the Micronaut executor: the next task runs, and the thread goes back, without the
            // interrupt status that the task (such as a cancelled Future) or shutdownNow left
            Thread.interrupted();
            Integer workers = threads.computeIfPresent(thread, (key, count) -> count > 1 ? count - 1 : null);
            if (workers != null && stopped) {
                // the task that ran this one in its thread is to stop too
                thread.interrupt();
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Runs a task in the context of the thread that submitted it.
     */
    private void run(Waiting waiting) {
        Runnable task = waiting.task();
        try {
            waiting.context().propagate(task);
        } catch (Throwable e) {
            // the worker goes on with the waiting tasks, where a JDK thread pool replaces its thread
            logFailure("A task", e);
            // a future completes with the exceptions of its task: its context failed, so it may not have run
            if (waiting.future() != null) {
                // first the one that the submitter gets: an ExecutorCompletionService hands it out once the other ends
                cancel(waiting.future());
            }
            if (task instanceof Future<?> executed && executed != waiting.future()) {
                cancel(executed);
            }
        }
    }

    private void cancel(Future<?> future) {
        try {
            future.cancel(false);
        } catch (Throwable e) {
            // a callback of the future: the pool still releases the slot, and handles the other waiting tasks
            logFailure("The cancellation of a task", e);
        }
    }

    private void logFailure(String what, Throwable failure) {
        try {
            LOG.warn("{} of the Camel thread pool on the Micronaut executor '{}' failed", what, executorName, failure);
        } catch (Throwable e) {
            // an exception that cannot be logged, such as one whose message fails, does not stop the worker
            LOG.warn("{} of the Camel thread pool on the Micronaut executor '{}' failed with a {}", what, executorName, failure.getClass().getName());
        }
    }

    /**
     * Takes the next waiting task for the current worker, or else releases the slot of the worker, with the same lock, so
     * that a task is never added to the queue of a pool without a worker.
     */
    private @Nullable Waiting nextOrRelease() {
        lock.lock();
        try {
            // the worker keeps its slot for the next waiting task, so the tasks of a pool of one run in order
            Waiting next = queue.poll();
            if (next == null) {
                running--;
                accepted--;
                if (running == 0) {
                    idle.signalAll();
                }
            }
            room.signalAll();
            return next;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void shutdown() {
        lock.lock();
        try {
            shutdown = true;
            room.signalAll();
            handover.signalAll();
            if (running == 0) {
                // a pool without running tasks terminates at once: wake the threads awaiting its termination
                idle.signalAll();
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<Runnable> shutdownNow() {
        lock.lock();
        try {
            shutdown = true;
            stopped = true;
            List<Runnable> waiting = new ArrayList<>(unstarted.size() + queue.size());
            // the Micronaut executor still has these workers, which do nothing once it starts them
            unstarted.forEach(worker -> waiting.add(worker.takeFirst().task()));
            running -= unstarted.size();
            accepted -= (int) unstarted.stream().filter(worker -> worker.accepted).count();
            unstarted.clear();
            queue.forEach(w -> waiting.add(w.task()));
            queue.clear();
            threads.keySet().forEach(Thread::interrupt);
            room.signalAll();
            handover.signalAll();
            if (running == 0) {
                idle.signalAll();
            }
            return waiting;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean isShutdown() {
        lock.lock();
        try {
            return shutdown;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean isTerminated() {
        lock.lock();
        try {
            return shutdown && running == 0;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        long nanos = unit.toNanos(timeout);
        lock.lock();
        try {
            while (!(shutdown && running == 0)) {
                if (nanos <= 0) {
                    return false;
                }
                nanos = idle.awaitNanos(nanos);
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public String toString() {
        return "Camel thread pool on the Micronaut executor '" + executorName + "' (" + corePoolSize + " to " + maxPoolSize
            + " running and " + queueCapacity + " waiting tasks at most)";
    }

    /**
     * A worker of the pool: runs its first task, and then the waiting tasks.
     */
    private final class Worker implements Runnable {

        private @Nullable Waiting first;
        private @Nullable Thread submitter = Thread.currentThread();
        private volatile boolean started;
        // guarded by the lock of the pool
        private boolean accepted;

        Worker(Waiting first) {
            this.first = first;
        }

        /**
         * @return The first task, which the worker does not keep while it runs others
         */
        Waiting takeFirst() {
            Waiting task = Objects.requireNonNull(first);
            first = null;
            submitter = null;
            return task;
        }

        @Override
        public void run() {
            if (start(this)) {
                started = true;
                // an executor may run the worker in the thread that submits the task
                boolean inCaller = Thread.currentThread() == submitter;
                work(takeFirst(), inCaller);
            }
            // otherwise shutdownNow has returned the task
        }
    }

    /**
     * Where a new task goes.
     */
    private enum Place {
        /** To a new worker. */
        WORKER,
        /** To the queue, for a worker that ends its task. */
        QUEUE,
        /** Known once the Micronaut executor has accepted or rejected a worker. */
        AFTER_HANDOVER,
        /** Known once a worker has ended its task. */
        AFTER_ROOM,
        /** Nowhere: the pool is full. */
        NONE
    }

    /**
     * The future of a task submitted to the pool.
     *
     * @param <T> The type of the result
     */
    private static final class SubmittedTask<T> extends FutureTask<T> {

        SubmittedTask(Callable<T> callable) {
            super(callable);
        }
    }

    /**
     * A waiting task and the propagated context of the thread that submitted it.
     *
     * @param task    The task
     * @param future  The future that the submitter of the task gets, if any: the task itself, or one that the task runs
     * @param context The propagated context of the thread that submitted the task
     */
    private record Waiting(Runnable task, @Nullable Future<?> future, PropagatedContext context) {
    }
}
