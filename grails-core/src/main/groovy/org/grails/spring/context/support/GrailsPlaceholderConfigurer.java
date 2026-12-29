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
package org.grails.spring.context.support;

import java.io.IOException;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.BeanDefinitionStoreException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanDefinitionVisitor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.ConfigurablePropertyResolver;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.util.StringUtils;
import org.springframework.util.StringValueResolver;

import grails.config.Config;

/**
 * Uses Grails' ConfigObject for place holder values.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
public class GrailsPlaceholderConfigurer extends PropertySourcesPlaceholderConfigurer {

    private static final String CONFIGURATION_LISTS_PROPERTY_SOURCE_NAME = "grailsConfigurationLists";

    private Properties properties;
    private String beanName;
    private BeanFactory beanFactory;
    private Environment environment;

    public GrailsPlaceholderConfigurer(String placeHolderPrefix, Properties properties) {
        this.properties = properties;
        setPlaceholderPrefix(placeHolderPrefix);
        setIgnoreUnresolvablePlaceholders(true);
    }

    public GrailsPlaceholderConfigurer() {
        setIgnoreUnresolvablePlaceholders(true);
    }

    @Override
    protected void loadProperties(Properties props) throws IOException {
        if (this.properties != null) {
            props.putAll(properties);
        }
        this.properties = props;
    }

    public Properties getProperties() {
        return properties;
    }

    @Override
    public void setBeanName(String beanName) {
        super.setBeanName(beanName);
        this.beanName = beanName;
    }

    @Override
    public void setBeanFactory(BeanFactory beanFactory) {
        super.setBeanFactory(beanFactory);
        this.beanFactory = beanFactory;
    }

    @Override
    public void setEnvironment(Environment environment) {
        super.setEnvironment(environment);
        this.environment = environment;
    }

    /**
     * Resolves a placeholder that names a list of plain values, such as {@code ${app.names}}, to the
     * elements of the list joined by commas, when neither the environment nor the local properties have
     * a value under that name.
     *
     * <p>The environment presents a configuration list only under its indexed names, such as
     * {@code app.names[0]}, so that Spring Boot binds it element by element. The list is read as Spring
     * Boot binds it, from the property source of the highest priority that sets it, and the placeholders
     * in its elements are resolved with the rest of the value. The name is matched as
     * {@code @ConfigurationProperties} binding matches it, so {@code ${app.allowedOrigins}} and
     * {@code ${app.allowed-origins}} read the same list. A list holding objects has no value a
     * placeholder could be replaced with, so a placeholder naming it is not resolved.</p>
     *
     * <p>The lists are read only when the environment is one of the configurer's property sources, as
     * it is unless {@link #setPropertySources} selected others. A configurer given its own sources
     * resolves placeholders from those sources alone, as Spring's does.</p>
     *
     * <p>What a name reads, a list or nothing, is remembered, so that a placeholder resolved again, as
     * one in the annotation of a request parameter is on each request, is not bound again. It is read
     * afresh after a property source of the environment is added, removed, replaced or moved, or after
     * the keys of a source backed by a map change, also when as many are added as are removed. A value
     * replaced under an existing key of such a map is not noticed.</p>
     */
    @Override
    protected ConfigurablePropertyResolver createPropertyResolver(MutablePropertySources propertySources) {
        if (this.environment instanceof ConfigurableEnvironment configurableEnvironment &&
                propertySources.contains(ENVIRONMENT_PROPERTIES_PROPERTY_SOURCE_NAME) &&
                !propertySources.contains(CONFIGURATION_LISTS_PROPERTY_SOURCE_NAME)) {
            propertySources.addLast(new ConfigurationListPropertySource(configurableEnvironment));
        }
        return super.createPropertyResolver(propertySources);
    }

    @Override
    protected void doProcessProperties(ConfigurableListableBeanFactory beanFactoryToProcess, StringValueResolver valueResolver) {
        BeanDefinitionVisitor visitor = new BeanDefinitionVisitor(valueResolver) {
            @Override
            protected void visitMap(Map<?, ?> mapVal) {
                if (mapVal instanceof Config) return;
                super.visitMap(mapVal);
            }
        };

        String[] beanNames = beanFactoryToProcess.getBeanDefinitionNames();
        for (String curName : beanNames) {
            // Check that we're not parsing our own bean definition,
            // to avoid failing on unresolvable placeholders in properties file locations.
            if (!(curName.equals(this.beanName) && beanFactoryToProcess.equals(this.beanFactory))) {
                BeanDefinition bd = beanFactoryToProcess.getBeanDefinition(curName);
                try {
                    visitor.visitBeanDefinition(bd);
                }
                catch (Exception ex) {
                    throw new BeanDefinitionStoreException(bd.getResourceDescription(), curName, ex.getMessage(), ex);
                }
            }
        }

        // New in Spring 2.5: resolve placeholders in alias target names and aliases as well.
        beanFactoryToProcess.resolveAliases(valueResolver);

        // New in Spring 3.0: resolve placeholders in embedded values such as annotation attributes.
        beanFactoryToProcess.addEmbeddedValueResolver(valueResolver);
    }

    /**
     * Presents each list of plain values in the environment under the name of the list, its elements
     * joined by commas.
     */
    private static final class ConfigurationListPropertySource extends PropertySource<ConfigurableEnvironment> {

        private final Binder binder;

        private volatile Lookups lookups;

        ConfigurationListPropertySource(ConfigurableEnvironment environment) {
            super(CONFIGURATION_LISTS_PROPERTY_SOURCE_NAME, environment);
            // without a placeholder resolver: the placeholders in the elements are resolved with the joined value
            this.binder = new Binder(ConfigurationPropertySources.get(environment));
        }

        @Override
        public Object getProperty(String name) {
            MutablePropertySources propertySources = this.source.getPropertySources();
            Lookups current = this.lookups;
            if (current == null || !current.isCurrent(propertySources)) {
                // taken before binding, so a change made while binding discards what is read here
                current = new Lookups(propertySources);
                this.lookups = current;
            }
            Object value = current.get(name);
            if (value == null) {
                value = bindList(name);
                current.put(name, value);
            }
            return value == Lookups.NO_LIST ? null : value;
        }

        private Object bindList(String name) {
            // adapted rather than validated: a placeholder names the list in any form the binder matches,
            // such as grails.cors.allowedOrigins, which is not in Spring Boot's canonical form
            ConfigurationPropertyName propertyName = ConfigurationPropertyName.adapt(name, '.');
            if (propertyName.isEmpty()) {
                return Lookups.NO_LIST;
            }
            try {
                List<String> elements = this.binder.bind(propertyName, Bindable.listOf(String.class)).orElse(null);
                return elements == null || elements.isEmpty() ?
                        Lookups.NO_LIST : StringUtils.collectionToCommaDelimitedString(elements);
            }
            catch (BindException ex) {
                // a list holding objects, whose elements are not plain values
                return Lookups.NO_LIST;
            }
        }
    }

    /**
     * What the names looked up so far read from the property sources, as those were when this was created.
     *
     * <p>A map does not tell that its keys changed, and as many can be added as are removed, so the keys of
     * each source backed by a map are compared with those it had. They are compared in the order the map
     * iterates them, which hashes nothing and finds the same key objects as long as the map is unchanged. A
     * map iterating the same keys in another order is taken as changed, which costs no more than binding again.</p>
     */
    private static final class Lookups {

        static final Object NO_LIST = new Object();

        private static final int MAXIMUM_SIZE = 2048;

        private static final Object[] NO_KEYS = new Object[0];

        private final PropertySource<?>[] propertySources;

        /**
         * The keys of each property source, {@code null} for one whose keys changed while they were read.
         */
        private final Object[][] keys;

        private final Map<String, Object> values = new ConcurrentHashMap<>();

        Lookups(MutablePropertySources current) {
            List<PropertySource<?>> snapshot = new ArrayList<>();
            current.forEach(snapshot::add);
            this.propertySources = snapshot.toArray(new PropertySource<?>[0]);
            this.keys = new Object[this.propertySources.length][];
            for (int i = 0; i < this.keys.length; i++) {
                this.keys[i] = keysOf(this.propertySources[i]);
            }
        }

        boolean isCurrent(MutablePropertySources current) {
            int index = 0;
            for (PropertySource<?> propertySource : current) {
                // compared by identity: property sources are equal when their names are
                if (index == this.propertySources.length || this.propertySources[index] != propertySource ||
                        !hasKeys(propertySource, this.keys[index])) {
                    return false;
                }
                index++;
            }
            return index == this.propertySources.length;
        }

        Object get(String name) {
            return this.values.get(name);
        }

        void put(String name, Object value) {
            if (this.values.size() < MAXIMUM_SIZE) {
                this.values.put(name, value);
            }
        }

        private static Object[] keysOf(PropertySource<?> propertySource) {
            if (!(propertySource.getSource() instanceof Map<?, ?> map)) {
                return NO_KEYS;
            }
            try {
                List<Object> keys = new ArrayList<>(map.size());
                for (Object key : map.keySet()) {
                    keys.add(key);
                }
                return keys.toArray();
            }
            catch (ConcurrentModificationException ex) {
                return null;
            }
        }

        private static boolean hasKeys(PropertySource<?> propertySource, Object[] keys) {
            if (keys == null) {
                return false;
            }
            if (!(propertySource.getSource() instanceof Map<?, ?> map)) {
                return true;
            }
            if (map.size() != keys.length) {
                return false;
            }
            try {
                int index = 0;
                for (Object key : map.keySet()) {
                    if (index == keys.length || !Objects.equals(keys[index], key)) {
                        return false;
                    }
                    index++;
                }
                return index == keys.length;
            }
            catch (ConcurrentModificationException ex) {
                return false;
            }
        }
    }
}
