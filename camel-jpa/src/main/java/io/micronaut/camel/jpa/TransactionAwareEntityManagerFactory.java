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
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.data.connection.ConnectionStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Objects;
import java.util.Optional;

/**
 * Creates the {@link EntityManagerFactory} that the Camel {@code jpa} component gets for a Hibernate
 * {@link SessionFactory} of Micronaut.
 *
 * <p>Its entity managers use the Hibernate session of the current Micronaut transaction or connection
 * when there is one, which Micronaut flushes, commits or rolls back and closes, and an entity manager
 * of their own otherwise. The {@code jpa} component runs its operations through a
 * {@link MicronautJpaTransactionStrategy}, in Micronaut transactions, so they use the sessions of these
 * transactions.</p>
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class TransactionAwareEntityManagerFactory {

    private TransactionAwareEntityManagerFactory() {
    }

    /**
     * @param sessionFactory The session factory of Micronaut
     * @return The entity manager factory for Camel
     */
    static EntityManagerFactory of(SessionFactory sessionFactory) {
        return (EntityManagerFactory) Proxy.newProxyInstance(
            TransactionAwareEntityManagerFactory.class.getClassLoader(),
            new Class<?>[] {EntityManagerFactory.class, TransactionAware.class},
            new FactoryHandler(sessionFactory)
        );
    }

    /**
     * @param entityManagerFactory An entity manager factory
     * @return Whether it is an entity manager factory created by {@link #of(SessionFactory)}
     */
    static boolean isTransactionAware(@Nullable Object entityManagerFactory) {
        return entityManagerFactory instanceof TransactionAware;
    }

    // throws what the method of the target throws, like an invocation handler
    @SuppressWarnings("java:S112")
    private static @Nullable Object invoke(Object target, Method method, @Nullable Object @Nullable [] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static boolean isUnwrapToProxy(Object proxy, @Nullable Object @Nullable [] args) {
        return args != null && args.length == 1 && args[0] instanceof Class<?> type && type.isInstance(proxy);
    }

    /**
     * Marks the proxies of this class.
     */
    interface TransactionAware {
    }

    /**
     * Creates transaction-aware entity managers, and delegates to the session factory otherwise. The
     * session factory belongs to Micronaut, which closes it.
     *
     * @param sessionFactory The session factory
     */
    private record FactoryHandler(SessionFactory sessionFactory) implements InvocationHandler {

        @Override
        public @Nullable Object invoke(Object proxy, Method method, @Nullable Object @Nullable [] args) throws Throwable {
            return switch (method.getName()) {
                case "createEntityManager" -> Proxy.newProxyInstance(
                    TransactionAwareEntityManagerFactory.class.getClassLoader(),
                    new Class<?>[] {EntityManager.class},
                    new EntityManagerHandler(sessionFactory, (EntityManagerFactory) proxy, method, args)
                );
                case "close" -> null;
                case "equals" -> args != null && proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> "TransactionAwareEntityManagerFactory[" + sessionFactory + "]";
                case "unwrap" -> isUnwrapToProxy(proxy, args) ? proxy : TransactionAwareEntityManagerFactory.invoke(sessionFactory, method, args);
                default -> TransactionAwareEntityManagerFactory.invoke(sessionFactory, method, args);
            };
        }
    }

    /**
     * Delegates to the session of the current Micronaut transaction or connection of the session
     * factory, or to an entity manager of its own outside of one.
     */
    private static final class EntityManagerHandler implements InvocationHandler {

        private final SessionFactory sessionFactory;
        private final EntityManagerFactory entityManagerFactory;
        private final Method createMethod;
        private final @Nullable Object @Nullable [] createArguments;
        private @Nullable EntityManager ownEntityManager;
        private volatile boolean closed;

        EntityManagerHandler(SessionFactory sessionFactory, EntityManagerFactory entityManagerFactory,
                             Method createMethod, @Nullable Object @Nullable [] createArguments) {
            this.sessionFactory = sessionFactory;
            this.entityManagerFactory = entityManagerFactory;
            this.createMethod = createMethod;
            this.createArguments = createArguments;
        }

        @Override
        public @Nullable Object invoke(Object proxy, Method method, @Nullable Object @Nullable [] args) throws Throwable {
            switch (method.getName()) {
                case "equals":
                    return args != null && proxy == args[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "toString":
                    return "TransactionAwareEntityManager[" + currentSession().map(Object::toString).orElse("no transaction") + "]";
                case "isOpen":
                    return !closed;
                case "close":
                    close();
                    return null;
                case "getEntityManagerFactory":
                    return entityManagerFactory;
                case "unwrap":
                    if (isUnwrapToProxy(proxy, args)) {
                        return proxy;
                    }
                    break;
                default:
                    break;
            }
            if (closed) {
                throw new IllegalStateException("The entity manager is closed");
            }
            Optional<Session> session = currentSession();
            if (session.isPresent()) {
                return switch (method.getName()) {
                    // the session takes part in the Micronaut transaction already, if there is one: a Micronaut
                    // connection scope also has a session, without a transaction
                    case "joinTransaction" -> session.get().getTransaction().isActive()
                        ? null
                        : TransactionAwareEntityManagerFactory.invoke(session.get(), method, args);
                    case "isJoinedToTransaction" -> session.get().getTransaction().isActive();
                    case "getTransaction" -> throw new IllegalStateException(
                        "The transactions of the entity manager are Micronaut transactions, which it cannot begin or end");
                    default -> TransactionAwareEntityManagerFactory.invoke(session.get(), method, args);
                };
            }
            return TransactionAwareEntityManagerFactory.invoke(ownEntityManager(), method, args);
        }

        private Optional<Session> currentSession() {
            return PropagatedContext.getOrEmpty()
                .findAll(ConnectionStatus.class)
                .map(ConnectionStatus::getConnection)
                .filter(connection -> connection instanceof Session session && isOfSessionFactory(session))
                .map(Session.class::cast)
                .findFirst();
        }

        private boolean isOfSessionFactory(Session session) {
            SessionFactory factory = session.getSessionFactory();
            return factory == sessionFactory || factory.equals(sessionFactory);
        }

        private synchronized EntityManager ownEntityManager() throws Throwable {
            EntityManager entityManager = ownEntityManager;
            if (entityManager == null) {
                entityManager = (EntityManager) Objects.requireNonNull(
                    TransactionAwareEntityManagerFactory.invoke(sessionFactory, createMethod, createArguments));
                ownEntityManager = entityManager;
            }
            return entityManager;
        }

        private synchronized void close() {
            closed = true;
            EntityManager entityManager = ownEntityManager;
            ownEntityManager = null;
            if (entityManager != null && entityManager.isOpen()) {
                entityManager.close();
            }
        }
    }
}
