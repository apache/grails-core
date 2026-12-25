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

package org.grails.datastore.gorm.neo4j

import grails.core.GrailsClass
import grails.neo4j.bootstrap.Neo4jDataStoreSpringInitializer
import grails.plugins.GrailsPlugin
import grails.plugins.Plugin
import grails.plugins.PluginCapabilities
import grails.plugins.metadata.GrailsPluginDescriptor
import groovy.transform.CompileStatic
import org.grails.core.artefact.DomainClassArtefactHandler
import org.grails.datastore.gorm.neo4j.converters.InstantToLongConverter
import org.grails.datastore.gorm.neo4j.converters.LocalDateTimeToLongConverter
import org.grails.datastore.gorm.neo4j.converters.LocalDateToLongConverter
import org.grails.datastore.gorm.neo4j.converters.LocalTimeToLongConverter
import org.grails.datastore.gorm.neo4j.converters.LongToInstantConverter
import org.grails.datastore.gorm.neo4j.converters.LongToLocalDateConverter
import org.grails.datastore.gorm.neo4j.converters.LongToLocalDateTimeConverter
import org.grails.datastore.gorm.neo4j.converters.LongToLocalTimeConverter
import org.grails.datastore.gorm.neo4j.converters.LongToOffsetDateTimeConverter
import org.grails.datastore.gorm.neo4j.converters.LongToOffsetTimeConverter
import org.grails.datastore.gorm.neo4j.converters.LongToZonedDateTimeConverter
import org.grails.datastore.gorm.neo4j.converters.OffsetDateTimeToLongConverter
import org.grails.datastore.gorm.neo4j.converters.OffsetTimeToLongConverter
import org.grails.datastore.gorm.neo4j.converters.PeriodToStringConverter
import org.grails.datastore.gorm.neo4j.converters.StringToPeriodConverter
import org.grails.datastore.gorm.neo4j.converters.ZonedDateTimeToLongConverter
import org.grails.datastore.gorm.plugin.support.ConfigSupport
import org.grails.spring.BeanBuilderRegistryPostProcessor
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.env.Environment
import org.springframework.core.env.PropertyResolver

import java.util.function.Supplier

@GrailsPluginDescriptor(
        provides = [PluginCapabilities.GORM, PluginCapabilities.DATASTORE],
        after = ['domainClass', 'hibernate', 'services', 'converters'],
        observe = ['services', 'domainClass'])
class Neo4jGrailsPlugin extends Plugin {

    /** The name of the post-processor that registers the datastore's bean definitions. */
    public static final String BEAN_DEFINITIONS_POST_PROCESSOR = 'neo4jBeanDefinitionsPostProcessor'

    /**
     * Registers the Neo4j datastore's beans through a post-processor, which Spring runs before it
     * reads the configuration classes, so an auto-configuration's {@code @ConditionalOnMissingBean}
     * backs off from them as it does from the beans of a registrar. It runs after the post-processor
     * of a Hibernate plugin loaded before this one, whose transaction manager it then finds.
     */
    @Override
    @CompileStatic
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment environment ->
            registry.registerBean(BEAN_DEFINITIONS_POST_PROCESSOR, BeanBuilderRegistryPostProcessor) {
                it.infrastructure().supplier {
                    new BeanBuilderRegistryPostProcessor(grailsApplication.parentContext, grailsApplication.classLoader,
                            [:], { -> datastoreBeans() } as Supplier<Closure<?>>)
                }
            }
        } as BeanRegistrar
    }

    /**
     * The bean definitions of the Neo4j datastore, in the bean builder DSL the datastore's
     * initializer writes them in.
     */
    @CompileStatic
    protected Closure datastoreBeans() {
        ConfigSupport.prepareConfig(config, (ConfigurableApplicationContext) applicationContext)
        def initializer = new Neo4jDataStoreSpringInitializer((PropertyResolver) config, grailsApplication.getArtefacts(DomainClassArtefactHandler.TYPE).collect() { GrailsClass cls -> cls.clazz })
        initializer.setSecondaryDatastore(hasHibernatePlugin())
        return initializer.getBeanDefinitions((BeanDefinitionRegistry)applicationContext)
    }

    @CompileStatic
    protected boolean hasHibernatePlugin() {
        manager.allPlugins.any() { GrailsPlugin plugin -> plugin.name ==~ /hibernate\d*/ }
    }

    @Override
    void doWithApplicationContext() {
        Neo4jMappingContext mappingContext = applicationContext.getBean(Neo4jMappingContext)

        mappingContext.addTypeConverter(new LongToLocalDateConverter())
        mappingContext.addTypeConverter(new LongToLocalDateTimeConverter())
        mappingContext.addTypeConverter(new LongToLocalTimeConverter())
        mappingContext.addTypeConverter(new LongToOffsetDateTimeConverter())
        mappingContext.addTypeConverter(new LongToOffsetTimeConverter())
        mappingContext.addTypeConverter(new LongToZonedDateTimeConverter())
        mappingContext.addTypeConverter(new StringToPeriodConverter())
        mappingContext.addTypeConverter(new LongToInstantConverter())

        mappingContext.addTypeConverter(new LocalDateToLongConverter())
        mappingContext.addTypeConverter(new LocalDateTimeToLongConverter())
        mappingContext.addTypeConverter(new LocalTimeToLongConverter())
        mappingContext.addTypeConverter(new OffsetDateTimeToLongConverter())
        mappingContext.addTypeConverter(new OffsetTimeToLongConverter())
        mappingContext.addTypeConverter(new ZonedDateTimeToLongConverter())
        mappingContext.addTypeConverter(new PeriodToStringConverter())
        mappingContext.addTypeConverter(new InstantToLongConverter())
    }
}
