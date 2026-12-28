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
package org.grails.orm.hibernate.proxy;

import java.util.Map;
import java.util.function.Supplier;

import org.hibernate.bytecode.enhance.spi.EnhancementContext;
import org.hibernate.bytecode.enhance.spi.Enhancer;
import org.hibernate.bytecode.internal.bytebuddy.ByteBuddyState;
import org.hibernate.bytecode.internal.bytebuddy.BytecodeProviderImpl;
import org.hibernate.bytecode.spi.BytecodeProvider;
import org.hibernate.bytecode.spi.ProxyFactoryFactory;
import org.hibernate.bytecode.spi.ReflectionOptimizer;
import org.hibernate.property.access.spi.PropertyAccess;
import org.hibernate.proxy.pojo.bytebuddy.ByteBuddyProxyHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A {@link BytecodeProvider} implementation for Hibernate 7 that provides Groovy-aware proxies.
 *
 * <p>Entities are instantiated, and their properties read and written, through the classes Hibernate's own ByteBuddy
 * provider generates. Where no such class can be generated, Hibernate uses reflection.
 *
 * @since 8.0
 */
public class GrailsBytecodeProvider implements BytecodeProvider, java.io.Serializable {

    private static final long serialVersionUID = 1L;

    private static final Logger LOG = LoggerFactory.getLogger(GrailsBytecodeProvider.class);

    private final ByteBuddyState byteBuddyState;
    private final ByteBuddyProxyHelper proxyHelper;

    // Only generates the reflection optimizers; the proxies are loaded through the state above.
    private transient volatile BytecodeProviderImpl optimizerProvider;

    public GrailsBytecodeProvider() {
        this.byteBuddyState = new ByteBuddyState();
        this.proxyHelper = createProxyHelper();
    }

    protected ByteBuddyProxyHelper createProxyHelper() {
        return new ByteBuddyProxyHelper(byteBuddyState);
    }

    /** The state the proxy classes are loaded through, which the Groovy proxy wrapper is loaded through as well. */
    public ByteBuddyState getByteBuddyState() {
        return byteBuddyState;
    }

    public ByteBuddyProxyHelper getProxyHelper() {
        return proxyHelper;
    }

    @Override
    public ProxyFactoryFactory getProxyFactoryFactory() {
        return new GrailsProxyFactoryFactory(this);
    }

    @Override
    @SuppressWarnings("removal")
    public ReflectionOptimizer getReflectionOptimizer(
            Class clazz, String[] getterNames, String[] setterNames, Class[] types) {
        return optimizerOrNull(
                clazz, () -> optimizerProvider().getReflectionOptimizer(clazz, getterNames, setterNames, types));
    }

    @Override
    @SuppressWarnings("removal")
    public ReflectionOptimizer getReflectionOptimizer(Class<?> clazz, Map<String, PropertyAccess> propertyAccessMap) {
        return optimizerOrNull(clazz, () -> optimizerProvider().getReflectionOptimizer(clazz, propertyAccessMap));
    }

    @Override
    public Enhancer getEnhancer(EnhancementContext enhancementContext) {
        return null;
    }

    @Override
    public void resetCaches() {
        BytecodeProviderImpl provider = this.optimizerProvider;
        if (provider != null) {
            provider.resetCaches();
        }
    }

    private BytecodeProviderImpl optimizerProvider() {
        BytecodeProviderImpl provider = this.optimizerProvider;
        if (provider == null) {
            provider = new BytecodeProviderImpl();
            this.optimizerProvider = provider;
        }
        return provider;
    }

    private static ReflectionOptimizer optimizerOrNull(Class<?> clazz, Supplier<ReflectionOptimizer> generator) {
        try {
            return generator.get();
        }
        catch (RuntimeException | LinkageError e) {
            LOG.warn("Unable to generate a reflection optimizer for [{}], reflection is used instead",
                    clazz.getName(), e);
            return null;
        }
    }
}
