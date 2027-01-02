/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  "License"); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */
package org.grails.orm.hibernate.cfg;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.hibernate.HibernateException;
import org.hibernate.SessionFactory;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.SessionFactoryBuilder;
import org.hibernate.boot.spi.AbstractDelegatingSessionFactoryBuilder;
import org.hibernate.boot.spi.SessionFactoryBuilderFactory;
import org.hibernate.boot.spi.SessionFactoryBuilderImplementor;
import org.hibernate.boot.spi.SessionFactoryOptions;
import org.hibernate.engine.spi.SessionFactoryImplementor;

import org.springframework.core.InfrastructureProxy;
import org.springframework.core.metrics.ApplicationStartup;
import org.springframework.core.metrics.StartupStep;

/**
 * The state of a Hibernate {@link SessionFactory} that is built on another thread, behind the
 * {@code SessionFactory} a {@link HibernateMappingContextConfiguration} with a
 * {@link HibernateMappingContextConfiguration#setBootstrapExecutor(Executor) bootstrap executor} returns.
 *
 * <p>The mapping metadata is built on the thread that asks for the session factory, so everything GORM binds
 * from the mapping context is bound before that thread goes on. Only the step Hibernate takes from the complete
 * metadata, the construction of the session factory itself with its persisters and the schema management of
 * {@code hibernate.hbm2ddl.auto}, runs on the executor. The session factory returned is a proxy: the first call
 * of one of its methods waits for the build, and throws what the build threw.</p>
 *
 * <p>When the start of the application context is recorded, the build is recorded as a startup task of the thread
 * that runs it, and a thread that waits for it as a wait for that task. A configuration without a bootstrap executor
 * builds its session factory on the calling thread, which {@link #builderFactory} records as the same task when the
 * start is recorded.</p>
 *
 * @since 10.0
 */
public final class BackgroundSessionFactory implements InvocationHandler {

    private final String dataSourceName;
    private final Metadata metadata;
    private final DataSource dataSource;
    private final SessionFactoryOptions options;
    private final FutureTask<SessionFactory> build;
    private final AtomicReference<Thread> buildThread;
    private final ApplicationStartup startup;

    private BackgroundSessionFactory(
            String dataSourceName,
            Metadata metadata,
            DataSource dataSource,
            SessionFactoryOptions options,
            FutureTask<SessionFactory> build,
            AtomicReference<Thread> buildThread,
            ApplicationStartup startup) {
        this.dataSourceName = dataSourceName;
        this.metadata = metadata;
        this.dataSource = dataSource;
        this.options = options;
        this.build = build;
        this.buildThread = buildThread;
        this.startup = startup;
    }

    /**
     * @param sessionFactory a session factory
     * @return the state of its build when it is one built on another thread, otherwise {@code null}
     */
    public static BackgroundSessionFactory of(SessionFactory sessionFactory) {
        if (sessionFactory != null &&
                Proxy.isProxyClass(sessionFactory.getClass()) &&
                Proxy.getInvocationHandler(sessionFactory) instanceof BackgroundSessionFactory background) {
            return background;
        }
        return null;
    }

    /**
     * Waits until the given session factory is built, when it is one built on another thread.
     *
     * @param sessionFactory a session factory
     * @throws RuntimeException what the build threw, when it failed
     */
    public static void await(SessionFactory sessionFactory) {
        BackgroundSessionFactory background = of(sessionFactory);
        if (background != null) {
            background.await();
        }
    }

    /**
     * Wraps the session factory builder Hibernate would build with in one that builds on the executor, or, without
     * one, on the calling thread, recorded as a startup task.
     *
     * @param discovered the builder factories Hibernate would have asked, at most one of which may return a builder
     * @param executor runs the build, or {@code null} to build on the calling thread and return the session factory
     *                 built
     * @param classLoader the context class loader of the build
     * @param dataSourceName the name of the data source of the session factory
     * @param dataSource the data source of the session factory, if known
     * @param startup records the build, and the waits for it, while the application starts
     * @param afterBuild run on the thread that builds the session factory once the build has ended, whether it
     *                   succeeded or not, or {@code null}
     * @return the only builder factory to hand to Hibernate
     */
    static SessionFactoryBuilderFactory builderFactory(
            Collection<SessionFactoryBuilderFactory> discovered,
            Executor executor,
            ClassLoader classLoader,
            String dataSourceName,
            DataSource dataSource,
            ApplicationStartup startup,
            Runnable afterBuild) {
        return (metadata, defaultBuilder) -> {
            SessionFactoryBuilder builder = null;
            List<String> active = new ArrayList<>();
            for (SessionFactoryBuilderFactory factory : discovered) {
                SessionFactoryBuilder returned = factory.getSessionFactoryBuilder(metadata, defaultBuilder);
                if (returned != null) {
                    active.add(factory.getClass().getName());
                    builder = returned;
                }
            }
            if (active.size() > 1) {
                throw new HibernateException(
                        "Multiple active SessionFactoryBuilderFactory definitions were discovered: " +
                                String.join(", ", active));
            }
            return new BackgroundBuilder(
                    builder != null ? builder : defaultBuilder,
                    defaultBuilder,
                    metadata,
                    executor,
                    classLoader,
                    dataSourceName,
                    dataSource,
                    startup,
                    afterBuild);
        };
    }

    /**
     * @return the mapping metadata the session factory is built from
     */
    public Metadata getMetadata() {
        return metadata;
    }

    /**
     * @return the data source the session factory is configured with, or {@code null} if it is configured with none
     */
    public DataSource getDataSource() {
        return dataSource;
    }

    /**
     * @return whether the build has ended, with a session factory or with a failure
     */
    public boolean isDone() {
        return build.isDone();
    }

    /**
     * Waits until the session factory is built.
     *
     * @return the session factory
     * @throws RuntimeException what the build threw, when it failed
     * @throws IllegalStateException when called on the thread that is building the session factory, which would
     *         wait for itself
     */
    public SessionFactory await() {
        if (buildThread.get() == Thread.currentThread()) {
            throw new IllegalStateException(
                    "The Hibernate SessionFactory of data source [" + dataSourceName +
                            "] was used on the thread that is building it");
        }
        StartupStep waiting = build.isDone() ? null :
                BackgroundStartupSteps.startWait(startup, BackgroundStartupSteps.sessionFactory(dataSourceName));
        try {
            return build.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(
                    "Interrupted while the Hibernate SessionFactory of data source [" + dataSourceName +
                            "] was being built",
                    e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(
                    "Failed to build the Hibernate SessionFactory of data source [" + dataSourceName + "]", cause);
        } finally {
            if (waiting != null) {
                waiting.end();
            }
        }
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (method.getParameterCount() == 0) {
            switch (method.getName()) {
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "getWrappedObject":
                    // the key Spring binds the session of this session factory to a thread under
                    return await();
                case "getSessionFactoryOptions":
                    // the options the session factory is built with, which the transaction manager reads
                    return options;
                case "toString":
                    if (!build.isDone()) {
                        return "SessionFactory of data source [" + dataSourceName + "], being built";
                    }
                    break;
                case "close":
                    if (failed()) {
                        // nothing was built, and the failure has been or will be thrown by the call that needed it
                        return null;
                    }
                    break;
                default:
                    break;
            }
        } else if (method.getParameterCount() == 1 && "equals".equals(method.getName())) {
            return proxy == args[0] || isBuilt(args[0]);
        }
        try {
            return method.invoke(await(), args);
        } catch (InvocationTargetException e) {
            throw e.getTargetException();
        }
    }

    /**
     * Hibernate hands the session factory it built, not the one the datastore holds, to its listeners, and the two
     * are the same session factory.
     */
    private boolean isBuilt(Object other) {
        return other instanceof SessionFactory && build.isDone() && !failed() && await() == other;
    }

    private boolean failed() {
        try {
            build.get();
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        } catch (ExecutionException e) {
            return true;
        }
    }

    private static final class BackgroundBuilder extends AbstractDelegatingSessionFactoryBuilder<BackgroundBuilder> {

        private final SessionFactoryBuilderImplementor defaultBuilder;
        private final Metadata metadata;
        private final Executor executor;
        private final ClassLoader classLoader;
        private final String dataSourceName;
        private final DataSource dataSource;
        private final ApplicationStartup startup;
        private final Runnable afterBuild;

        BackgroundBuilder(
                SessionFactoryBuilder delegate,
                SessionFactoryBuilderImplementor defaultBuilder,
                Metadata metadata,
                Executor executor,
                ClassLoader classLoader,
                String dataSourceName,
                DataSource dataSource,
                ApplicationStartup startup,
                Runnable afterBuild) {
            super(delegate);
            this.defaultBuilder = defaultBuilder;
            this.metadata = metadata;
            this.executor = executor;
            this.classLoader = classLoader;
            this.dataSourceName = dataSourceName;
            this.dataSource = dataSource;
            this.startup = startup;
            this.afterBuild = afterBuild;
        }

        /** Builds the session factory as a startup task of the calling thread, and then runs what follows a build. */
        private SessionFactory buildAsTask() throws Exception {
            try {
                return BackgroundStartupSteps.task(
                        startup, BackgroundStartupSteps.sessionFactory(dataSourceName), () -> delegate().build());
            } finally {
                if (afterBuild != null) {
                    afterBuild.run();
                }
            }
        }

        @Override
        protected BackgroundBuilder getThis() {
            return this;
        }

        @Override
        public SessionFactory build() {
            if (executor == null) {
                return buildRecorded();
            }
            SessionFactoryOptions options = defaultBuilder.buildSessionFactoryOptions();
            AtomicReference<Thread> buildThread = new AtomicReference<>();
            FutureTask<SessionFactory> build = new FutureTask<>(() -> {
                Thread thread = Thread.currentThread();
                ClassLoader previous = thread.getContextClassLoader();
                thread.setContextClassLoader(classLoader);
                buildThread.set(thread);
                try {
                    return buildAsTask();
                } finally {
                    buildThread.set(null);
                    thread.setContextClassLoader(previous);
                }
            });
            try {
                executor.execute(build);
            } catch (RejectedExecutionException e) {
                build.run();
            }
            return (SessionFactory) Proxy.newProxyInstance(
                    BackgroundSessionFactory.class.getClassLoader(),
                    new Class<?>[] {SessionFactoryImplementor.class, InfrastructureProxy.class},
                    new BackgroundSessionFactory(
                            dataSourceName, metadata, dataSource, options, build, buildThread, startup));
        }

        /** Builds the session factory on the calling thread, recorded as the task a build on the executor is. */
        private SessionFactory buildRecorded() {
            try {
                return buildAsTask();
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(
                        "Failed to build the Hibernate SessionFactory of data source [" + dataSourceName + "]", e);
            }
        }
    }
}
