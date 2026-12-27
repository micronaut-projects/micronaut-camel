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
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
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
    private final ArrayDeque<Waiting> queue = new ArrayDeque<>();
    private final Set<Thread> threads = new HashSet<>();
    // the workers handed to the Micronaut executor that it has not started yet, in order
    private final Set<Worker> unstarted = new LinkedHashSet<>();
    private int running;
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
    public void execute(Runnable task) {
        // as any executor: a null task is rejected before it takes a slot that no task would release
        Objects.requireNonNull(task, "task");
        Worker worker = null;
        lock.lock();
        try {
            while (true) {
                if (shutdown) {
                    throw new RejectedExecutionException("The Camel thread pool on the Micronaut executor '" + executorName + "' is shut down");
                }
                if (running < corePoolSize) {
                    worker = newWorker(task);
                    break;
                }
                if (queue.size() < queueCapacity) {
                    queue.add(new Waiting(task, PropagatedContext.getOrEmpty()));
                    return;
                }
                if (running < maxPoolSize) {
                    // the queue is full: grow, as a JDK thread pool
                    worker = newWorker(task);
                    break;
                }
                if (rejectedPolicy != ThreadPoolRejectedPolicy.Block) {
                    break;
                }
                try {
                    room.await();
                } catch (InterruptedException e) {
                    // as Camel's Block policy: an interrupted caller stops waiting, and the task is rejected
                    Thread.currentThread().interrupt();
                    throw new RejectedExecutionException("Interrupted while waiting for room in the Camel thread pool on the Micronaut executor '"
                        + executorName + "'", e);
                }
            }
        } finally {
            lock.unlock();
        }
        if (worker != null) {
            startWorker(worker);
        } else {
            reject(task, null);
        }
    }

    private Worker newWorker(Runnable task) {
        Worker worker = new Worker(task);
        running++;
        unstarted.add(worker);
        return worker;
    }

    private void startWorker(Worker worker) {
        try {
            executor.execute(worker);
        } catch (RuntimeException | Error e) {
            if (!removeUnstarted(worker)) {
                // the executor ran the worker in this thread, which has released its slot, or shutdownNow has returned
                // the task: the task is not rejected
                if (worker.started || e instanceof Error) {
                    throw e;
                }
                return;
            }
            // the slot is released whatever the Micronaut executor throws: a RuntimeException as it no longer
            // accepts tasks, for example as it shuts down, or an Error such as an OutOfMemoryError when it cannot
            // start a thread; otherwise the pool would leak the slot and never terminate
            List<Waiting> stranded = release(true);
            try {
                if (e instanceof RuntimeException rejection) {
                    reject(worker.task, rejection);
                } else {
                    throw e;
                }
            } finally {
                stranded.forEach(this::rejectWaiting);
            }
        }
    }

    private boolean removeUnstarted(Worker worker) {
        lock.lock();
        try {
            return unstarted.remove(worker);
        } finally {
            lock.unlock();
        }
    }

    private void reject(Runnable task, @Nullable RuntimeException cause) {
        if (rejectedPolicy == ThreadPoolRejectedPolicy.CallerRuns) {
            task.run();
            return;
        }
        throw new RejectedExecutionException(cause != null
            ? "The Micronaut executor '" + executorName + "' of the Camel thread pool rejected the task: " + cause.getMessage()
            : "The Camel thread pool on the Micronaut executor '" + executorName + "' is full: " + maxPoolSize + " running and "
                + queueCapacity + " waiting tasks", cause);
    }

    /**
     * Rejects a waiting task that no worker can run, as the Micronaut executor rejected the worker: the task
     * runs in the current thread, in the propagated context of its submitter, with the {@code CallerRuns}
     * policy, and is cancelled otherwise, so that no caller waits for it forever.
     */
    private void rejectWaiting(Waiting waiting) {
        Runnable task = waiting.task();
        if (rejectedPolicy == ThreadPoolRejectedPolicy.CallerRuns) {
            waiting.context().propagate(() -> runTask(task));
        } else if (task instanceof Future<?> future) {
            future.cancel(false);
        } else {
            LOG.warn("Dropped a waiting task of the Camel thread pool on the Micronaut executor '{}', which rejects new tasks", executorName);
        }
    }

    /**
     * Runs a task, and then the waiting tasks, as a thread of a JDK thread pool does.
     */
    private void work(Runnable first) {
        Thread thread = Thread.currentThread();
        Runnable task = first;
        @Nullable PropagatedContext context = null;
        while (task != null) {
            lock.lock();
            try {
                threads.add(thread);
                if (stopped) {
                    // as a JDK thread pool, which interrupts the tasks it runs once stopped
                    thread.interrupt();
                }
            } finally {
                lock.unlock();
            }
            if (context == null) {
                // the first task runs in the context the Micronaut executor gives the worker
                runTask(task);
            } else {
                // a waiting task runs in the context of the thread that submitted it, as the context of the task
                // that ran before it must not leak into it
                Runnable waitingTask = task;
                context.propagate(() -> runTask(waitingTask));
            }
            lock.lock();
            try {
                threads.remove(thread);
                // the thread belongs to the Micronaut executor: the next task runs, and the thread goes back,
                // without the interrupt status that the task (such as a cancelled Future) or shutdownNow left
                Thread.interrupted();
                // the worker keeps its slot for the next waiting task, so the tasks of a pool of one run in order
                Waiting next = queue.poll();
                if (next != null) {
                    task = next.task();
                    context = next.context();
                    room.signal();
                } else {
                    task = null;
                    release(false);
                }
            } finally {
                lock.unlock();
            }
        }
    }

    private void runTask(Runnable task) {
        try {
            task.run();
        } catch (Throwable e) {
            // the worker goes on with the waiting tasks, where a JDK thread pool replaces its thread
            LOG.warn("A task of the Camel thread pool on the Micronaut executor '{}' failed: {}", executorName, e.getMessage(), e);
        }
    }

    /**
     * Releases the slot of a worker.
     *
     * @param failed Whether the worker could not start
     * @return The waiting tasks that no worker is left to run
     */
    private List<Waiting> release(boolean failed) {
        lock.lock();
        try {
            running--;
            room.signalAll();
            List<Waiting> stranded = List.of();
            if (failed && running == 0 && !queue.isEmpty()) {
                stranded = new ArrayList<>(queue);
                queue.clear();
            }
            if (running == 0) {
                idle.signalAll();
            }
            return stranded;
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
            unstarted.forEach(worker -> waiting.add(worker.task));
            running -= unstarted.size();
            unstarted.clear();
            queue.forEach(w -> waiting.add(w.task()));
            queue.clear();
            threads.forEach(Thread::interrupt);
            room.signalAll();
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

        private final Runnable task;
        private final Thread submitter = Thread.currentThread();
        private volatile boolean started;

        Worker(Runnable task) {
            this.task = task;
        }

        @Override
        public void run() {
            if (!removeUnstarted(this)) {
                // returned by shutdownNow
                return;
            }
            started = true;
            // an executor may run the worker in the thread that submits the task, whose interrupt status is not the pool's
            boolean interrupted = Thread.currentThread() == submitter && Thread.currentThread().isInterrupted();
            try {
                work(task);
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /**
     * A waiting task and the propagated context of the thread that submitted it.
     *
     * @param task    The task
     * @param context The propagated context of the thread that submitted the task
     */
    private record Waiting(Runnable task, PropagatedContext context) {
    }
}
