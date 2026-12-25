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
package org.grails.orm.hibernate.cfg.domainbinding.generator;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

import org.hibernate.MappingException;
import org.hibernate.boot.model.internal.GeneratorParameters;
import org.hibernate.boot.model.relational.ExportableProducer;
import org.hibernate.boot.registry.classloading.spi.ClassLoaderService;
import org.hibernate.engine.config.spi.ConfigurationService;
import org.hibernate.engine.jdbc.env.spi.JdbcEnvironment;
import org.hibernate.generator.Generator;
import org.hibernate.generator.GeneratorCreationContext;
import org.hibernate.id.Configurable;
import org.hibernate.id.IdentityGenerator;
import org.hibernate.mapping.SimpleValue;

import org.grails.datastore.mapping.model.ValueGenerator;
import org.grails.orm.hibernate.cfg.HibernateSimpleIdentity;
import org.grails.orm.hibernate.cfg.PersistentEntityNamingStrategy;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;

import static org.grails.orm.hibernate.cfg.domainbinding.generator.GrailsSequenceGeneratorEnum.NATIVE;
import static org.grails.orm.hibernate.cfg.domainbinding.generator.GrailsSequenceGeneratorEnum.fromName;

public class GrailsSequenceWrapper {

    public Generator getGenerator(
            String name,
            GeneratorCreationContext context,
            HibernateSimpleIdentity mappedId,
            GrailsHibernatePersistentEntity domainClass,
            JdbcEnvironment jdbcEnvironment,
            PersistentEntityNamingStrategy namingStrategy) {
        return fromName(name)
                .map(generator -> GrailsSequenceGeneratorEnum.getGenerator(
                        generator, context, mappedId, domainClass, jdbcEnvironment, namingStrategy))
                .orElseGet(() -> createFallbackGenerator(
                        name, context, mappedId, domainClass, jdbcEnvironment, namingStrategy));
    }

    private Generator createFallbackGenerator(
            String name,
            GeneratorCreationContext context,
            HibernateSimpleIdentity mappedId,
            GrailsHibernatePersistentEntity domainClass,
            JdbcEnvironment jdbcEnvironment,
            PersistentEntityNamingStrategy namingStrategy) {
        if (isGormGenerator(name)) {
            return GrailsSequenceGeneratorEnum.getGenerator(
                    NATIVE, context, mappedId, domainClass, jdbcEnvironment, namingStrategy);
        }
        return createCustomGenerator(name, context, mappedId);
    }

    private boolean isGormGenerator(String name) {
        try {
            ValueGenerator.valueOf(name.toUpperCase(Locale.ENGLISH));
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private Generator createCustomGenerator(
            String name,
            GeneratorCreationContext context,
            HibernateSimpleIdentity mappedId) {
        Class<?> generatorClass = context.getServiceRegistry()
                .requireService(ClassLoaderService.class)
                .classForName(name);
        if (!Generator.class.isAssignableFrom(generatorClass)) {
            throw new MappingException(
                    "Custom id generator class [" + name + "] does not implement [" + Generator.class.getName() + "]");
        }

        Generator generator = instantiateGenerator(name, generatorClass.asSubclass(Generator.class));
        configureGenerator(generator, context, mappedId);
        if (generator instanceof IdentityGenerator && context.getValue() instanceof SimpleValue value) {
            value.setColumnToIdentity();
        }
        return generator;
    }

    private Generator instantiateGenerator(String name, Class<? extends Generator> generatorClass) {
        try {
            Constructor<? extends Generator> constructor = generatorClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (NoSuchMethodException e) {
            throw new MappingException("Custom id generator class [" + name + "] has no default constructor", e);
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException e) {
            throw new MappingException("Could not instantiate custom id generator class [" + name + "]", e);
        }
    }

    private void configureGenerator(
            Generator generator,
            GeneratorCreationContext context,
            HibernateSimpleIdentity mappedId) {
        if (generator instanceof Configurable configurable) {
            Map<String, Object> configuration = new HashMap<>();
            if (mappedId != null) {
                Properties mappedProperties = mappedId.getProperties();
                mappedProperties.stringPropertyNames().forEach(propertyName ->
                        configuration.put(propertyName, mappedProperties.getProperty(propertyName)));
            }
            Properties parameters = GeneratorParameters.collectParameters(
                    context.getValue(),
                    context.getDatabase().getDialect(),
                    context.getRootClass(),
                    configuration,
                    context.getServiceRegistry().requireService(ConfigurationService.class));
            configurable.configure(context, parameters);
        }
        if (generator instanceof ExportableProducer exportableProducer) {
            exportableProducer.registerExportables(context.getDatabase());
        }
        if (generator instanceof Configurable configurable) {
            configurable.initialize(context.getSqlStringGenerationContext());
        }
    }
}
