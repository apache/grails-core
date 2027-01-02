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
package org.apache.grails.core;

import java.util.concurrent.atomic.AtomicBoolean;

import groovy.lang.GroovySystem;
import groovy.lang.MetaClassRegistry;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.event.ApplicationFailedEvent;
import org.springframework.boot.context.event.ApplicationPreparedEvent;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.SmartApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

import grails.config.Settings;

/**
 * Turns off Groovy's lookup of custom metaclasses while an application runs, when nothing on the
 * class path can answer it.
 *
 * <p>Each time Groovy creates the metaclass of a class, it first asks its class loader for a class
 * named {@code groovy.runtime.metaclass.<class name>MetaClass}, a custom metaclass that replaces the
 * standard one. Almost no application has one, so almost every lookup misses, and a class loader
 * answers a miss only after searching every entry of the class path. An application creates
 * thousands of metaclasses as it starts, so the misses add up to a noticeable part of its startup
 * time. Groovy's {@code MetaClassCreationHandle} can skip the lookup; this post-processor asks it to,
 * unless {@link Settings#GROOVY_CUSTOM_METACLASS_LOOKUP} says otherwise or the class loader the lookup
 * would ask has a {@code groovy/runtime/metaclass} package.</p>
 *
 * <p>It runs right after the configuration files are read, so the setting can come from any of
 * them, and before the plugins are discovered and the application context is created, when most
 * metaclasses are still to be made. The switch belongs to the Groovy runtime, not to the
 * application, so the lookup is turned back on when the last application that turned it off closes
 * or fails to start. A handle installed later, such as the one {@code ExpandoMetaClass.enableGlobally()}
 * installs, takes the switch over from the handle it replaces.</p>
 *
 * <p>Registered in {@code META-INF/spring.factories}, so it applies to every application Spring Boot
 * starts with Grails on its class path, including the integration tests of one, but not to the unit
 * tests, which start no application.</p>
 *
 * @since 10.0
 */
public class CustomMetaClassLookupEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /**
     * The order of this post-processor: right after the configuration files are read.
     */
    public static final int ORDER = ConfigDataEnvironmentPostProcessor.ORDER + 1;

    /**
     * The package Groovy looks for custom metaclasses in, as a class path resource.
     */
    static final String CUSTOM_METACLASS_PACKAGE = "groovy/runtime/metaclass";

    private static final Logger LOG = LoggerFactory.getLogger(CustomMetaClassLookupEnvironmentPostProcessor.class);

    private static final Object LOCK = new Object();

    private static int applicationsWithLookupOff;

    private static boolean lookupOffBeforeApplications;

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Boolean lookup = environment.getProperty(Settings.GROOVY_CUSTOM_METACLASS_LOOKUP, Boolean.class);
        if (lookup == null) {
            if (customMetaClassPackagePresent()) {
                LOG.debug("Groovy keeps looking for custom metaclasses: the class path has a {} package", CUSTOM_METACLASS_PACKAGE);
                return;
            }
        }
        else if (lookup) {
            LOG.debug("Groovy keeps looking for custom metaclasses, as {} is true", Settings.GROOVY_CUSTOM_METACLASS_LOOKUP);
            return;
        }
        turnLookupOff();
        application.addListeners(new LookupRestorer());
        LOG.debug("Groovy does not look for custom metaclasses while the application runs");
    }

    /**
     * Whether the class loader Groovy asks for custom metaclasses has their package. Groovy looks
     * one up with {@code Class.forName}, from its own metaclass creation handle, so the class loader
     * that defined the handle is the only one that can answer. A jar stored without directory entries
     * is not found, which is why {@link Settings#GROOVY_CUSTOM_METACLASS_LOOKUP} can keep the lookup
     * on.
     */
    static boolean customMetaClassPackagePresent() {
        ClassLoader loader = MetaClassRegistry.MetaClassCreationHandle.class.getClassLoader();
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        return loader.getResource(CUSTOM_METACLASS_PACKAGE + '/') != null || loader.getResource(CUSTOM_METACLASS_PACKAGE) != null;
    }

    private static void turnLookupOff() {
        synchronized (LOCK) {
            MetaClassRegistry.MetaClassCreationHandle handle = GroovySystem.getMetaClassRegistry().getMetaClassCreationHandler();
            if (applicationsWithLookupOff++ == 0) {
                lookupOffBeforeApplications = handle.isDisableCustomMetaClassLookup();
            }
            handle.setDisableCustomMetaClassLookup(true);
        }
    }

    private static void restoreLookup() {
        synchronized (LOCK) {
            if (applicationsWithLookupOff > 0 && --applicationsWithLookupOff == 0) {
                GroovySystem.getMetaClassRegistry().getMetaClassCreationHandler()
                        .setDisableCustomMetaClassLookup(lookupOffBeforeApplications);
            }
        }
    }

    /**
     * Turns the lookup back on, once, when the application it was turned off for closes its context
     * or fails to start. A context closing below it in a hierarchy publishes its event to this one as
     * well, so the context is remembered from the event that prepares it and matched.
     */
    private static final class LookupRestorer implements SmartApplicationListener {

        private final AtomicBoolean restored = new AtomicBoolean();

        private volatile @Nullable ApplicationContext context;

        @Override
        public boolean supportsEventType(Class<? extends ApplicationEvent> eventType) {
            return ApplicationPreparedEvent.class.isAssignableFrom(eventType) ||
                    ContextClosedEvent.class.isAssignableFrom(eventType) ||
                    ApplicationFailedEvent.class.isAssignableFrom(eventType);
        }

        @Override
        public void onApplicationEvent(ApplicationEvent event) {
            if (event instanceof ApplicationPreparedEvent prepared) {
                this.context = prepared.getApplicationContext();
            }
            else if (event instanceof ApplicationFailedEvent || (event instanceof ContextClosedEvent closed && closed.getApplicationContext() == this.context)) {
                if (this.restored.compareAndSet(false, true)) {
                    restoreLookup();
                }
            }
        }

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }
    }
}
