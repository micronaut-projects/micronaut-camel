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
package io.micronaut.camel.jpa;

import io.micronaut.core.annotation.Internal;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.HibernateException;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.Transaction;
import org.hibernate.engine.spi.SessionLazyDelegator;
import org.jspecify.annotations.Nullable;

import java.util.function.Supplier;

/**
 * The entity manager of a {@link TransactionAwareEntityManagerFactory}, which looks up its session each
 * time it is used: the current session of the session factory, or one of its own outside of a Micronaut
 * transaction or connection.
 *
 * <p>The {@code Session} bean of Micronaut also delegates to the current session, but needs one for every
 * call, while the {@code jpa} component creates the query of a producer before its transaction starts, and
 * checks whether an entity manager is open after the transaction has ended.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class TransactionAwareEntityManager extends SessionLazyDelegator {

    private final transient Sessions sessions;

    /**
     * @param sessionFactory The entity manager factory that creates it
     * @param ownSession     Opens a session to use outside of a Micronaut transaction or connection
     */
    TransactionAwareEntityManager(TransactionAwareEntityManagerFactory sessionFactory, Supplier<Session> ownSession) {
        this(new Sessions(sessionFactory, ownSession));
    }

    private TransactionAwareEntityManager(Sessions sessions) {
        super(sessions::get);
        this.sessions = sessions;
    }

    @Override
    public boolean isOpen() {
        return !sessions.closed;
    }

    @Override
    public void close() {
        sessions.close();
    }

    @Override
    public EntityManagerFactory getEntityManagerFactory() {
        return sessions.sessionFactory;
    }

    @Override
    public Transaction getTransaction() {
        if (sessions.current() != null) {
            throw new IllegalStateException("The transactions of the entity manager are Micronaut transactions, which it cannot begin or end");
        }
        return super.getTransaction();
    }

    @Override
    public void joinTransaction() {
        // Hibernate logs a warning each time, even if the session takes part in the transaction already
        if (!isJoinedToTransaction()) {
            super.joinTransaction();
        }
    }

    @Override
    public String toString() {
        return "TransactionAwareEntityManager[" + sessions.sessionFactory + "]";
    }

    /**
     * The sessions of an entity manager.
     */
    private static final class Sessions {

        private final SessionFactory sessionFactory;
        private final Supplier<Session> ownSessionSupplier;
        private @Nullable Session ownSession;
        private volatile boolean closed;

        Sessions(SessionFactory sessionFactory, Supplier<Session> ownSessionSupplier) {
            this.sessionFactory = sessionFactory;
            this.ownSessionSupplier = ownSessionSupplier;
        }

        Session get() {
            if (closed) {
                throw new IllegalStateException("The entity manager is closed");
            }
            Session current = current();
            return current != null ? current : ownSession();
        }

        @Nullable Session current() {
            try {
                return sessionFactory.getCurrentSession();
            } catch (HibernateException _) {
                // there is none outside of a transaction or connection
                return null;
            }
        }

        private synchronized Session ownSession() {
            Session session = ownSession;
            if (session == null) {
                session = ownSessionSupplier.get();
                ownSession = session;
            }
            return session;
        }

        // only closes its own session, as the transaction closes the current one
        synchronized void close() {
            closed = true;
            Session session = ownSession;
            ownSession = null;
            if (session != null && session.isOpen()) {
                session.close();
            }
        }
    }
}
