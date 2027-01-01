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
package grails.plugins.quartz

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import org.springframework.beans.BeansException
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.MethodInvokingFactoryBean
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.beans.factory.support.ManagedList
import org.springframework.context.annotation.Lazy
import org.springframework.core.PriorityOrdered
import org.springframework.scheduling.quartz.SchedulerFactoryBean

import grails.core.GrailsApplication
import grails.plugins.quartz.cleanup.JdbcCleanup
import grails.plugins.quartz.listeners.ExceptionPrinterJobListener
import grails.plugins.quartz.listeners.SessionBinderJobListener

/**
 * Registers the bean definitions of the Quartz plugin: the scheduler, the factory it creates job
 * instances with, its listeners, the bean that empties the Quartz tables when asked to, and a pair of
 * definitions for every job artefact - one that looks the job class up and a prototype created from
 * it, autowired by name.
 *
 * <p>The definitions carry what the {@link org.springframework.beans.factory.BeanRegistry} API has no
 * way to say: references to other beans by name, a factory bean and factory method, a prototype
 * scope and by-name autowiring.</p>
 *
 * <p>A definition already registered under one of these names wins and is left untouched. Every
 * plugin's {@code doWithSpring} beans are registered before this runs, whichever order the plugins
 * load in, so a plugin overriding one of these beans that way still does; so does any plugin's
 * {@code beanRegistrar()}. An application's own beans - {@code resources.groovy}, its
 * {@code doWithSpring} and its {@code beanRegistrar()} - are registered after this, and replace
 * these as they always have.</p>
 *
 * <p>Runs as a {@link PriorityOrdered} post-processor with the highest precedence, so the
 * definitions exist before the auto-configurations are read.</p>
 *
 * @since 10.0
 */
@Slf4j
@CompileStatic
class QuartzBeanDefinitionsPostProcessor implements BeanDefinitionRegistryPostProcessor, PriorityOrdered {

    private static final String SCHEDULER = 'quartzScheduler'
    private static final String JOB_FACTORY = 'quartzJobFactory'

    private final GrailsApplication grailsApplication
    private final boolean hibernate
    private final String purgeTablesDataSource
    private final Properties quartzProperties
    private final String schedulerName
    private final String jobStoreDataSource
    private final boolean waitForJobsToCompleteOnShutdown
    private final boolean exposeSchedulerInRepository

    /**
     * @param grailsApplication the application whose job artefacts are registered
     * @param hibernate whether a Hibernate plugin is present, which binds a session to the thread of
     *        each job
     * @param purgeTablesDataSource the name of the data source whose Quartz tables are emptied on
     *        startup, or {@code null} to leave them as they are
     * @param quartzProperties the properties the scheduler is created with
     * @param schedulerName the name of the scheduler, or {@code null} for the name of its bean
     * @param jobStoreDataSource the name of the data source jobs and triggers are stored in, or
     *        {@code null} to keep them in memory
     * @param waitForJobsToCompleteOnShutdown whether shutdown waits for the jobs running at the time
     * @param exposeSchedulerInRepository whether the scheduler is registered with the Quartz
     *        {@code SchedulerRepository}
     */
    QuartzBeanDefinitionsPostProcessor(GrailsApplication grailsApplication, boolean hibernate,
                                       String purgeTablesDataSource, Properties quartzProperties,
                                       String schedulerName, String jobStoreDataSource,
                                       boolean waitForJobsToCompleteOnShutdown, boolean exposeSchedulerInRepository) {
        this.grailsApplication = grailsApplication
        this.hibernate = hibernate
        this.purgeTablesDataSource = purgeTablesDataSource
        this.quartzProperties = quartzProperties
        this.schedulerName = schedulerName
        this.jobStoreDataSource = jobStoreDataSource
        this.waitForJobsToCompleteOnShutdown = waitForJobsToCompleteOnShutdown
        this.exposeSchedulerInRepository = exposeSchedulerInRepository
    }

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
        if (purgeTablesDataSource != null) {
            GenericBeanDefinition purgeTables = definitionOf(JdbcCleanup)
            purgeTables.propertyValues.add('dataSource', new RuntimeBeanReference(purgeTablesDataSource))
            purgeTables.autowireMode = AbstractBeanDefinition.AUTOWIRE_BY_NAME
            register(registry, 'purgeTablesBean', purgeTables)
        }

        for (Object artefact : grailsApplication.getArtefacts(JobArtefactHandler.TYPE)) {
            registerJob(registry, (GrailsJobClass) artefact)
        }

        if (hibernate) {
            log.debug('Registering hibernate SessionBinderJobListener')
            // binds a Hibernate session to the thread of each job
            GenericBeanDefinition sessionBinder = definitionOf(SessionBinderJobListener)
            sessionBinder.autowireMode = AbstractBeanDefinition.AUTOWIRE_BY_NAME
            register(registry, SessionBinderJobListener.NAME, sessionBinder)
        }

        // logs the exceptions jobs throw
        register(registry, ExceptionPrinterJobListener.NAME, definitionOf(ExceptionPrinterJobListener))

        // creates the job instances run on each execution
        register(registry, JOB_FACTORY, definitionOf(GrailsJobFactory))

        register(registry, SCHEDULER, schedulerDefinition())
    }

    @Override
    int getOrder() {
        HIGHEST_PRECEDENCE
    }

    private void registerJob(BeanDefinitionRegistry registry, GrailsJobClass jobClass) {
        String fullName = jobClass.fullName
        String jobClassLookupName = fullName + 'Class'
        try {
            GenericBeanDefinition jobClassLookup = definitionOf(MethodInvokingFactoryBean)
            jobClassLookup.propertyValues.add('targetObject', new RuntimeBeanReference(GrailsApplication.APPLICATION_ID, false))
            jobClassLookup.propertyValues.add('targetMethod', 'getArtefact')
            jobClassLookup.propertyValues.add('arguments', [JobArtefactHandler.TYPE, fullName])
            register(registry, jobClassLookupName, jobClassLookup)

            GenericBeanDefinition job = new GenericBeanDefinition()
            job.factoryBeanName = jobClassLookupName
            job.factoryMethodName = 'newInstance'
            job.autowireMode = AbstractBeanDefinition.AUTOWIRE_BY_NAME
            job.scope = BeanDefinition.SCOPE_PROTOTYPE
            register(registry, fullName, job)
        }
        catch (Exception e) {
            log.error("Error declaring ${fullName}Detail bean in context", e)
        }
    }

    private GenericBeanDefinition schedulerDefinition() {
        GenericBeanDefinition scheduler = definitionOf(SchedulerFactoryBean)
        // The factory bean names the scheduler after its bean unless it is given a name of its own
        if (schedulerName) {
            scheduler.propertyValues.add('schedulerName', schedulerName)
        }
        // Started once the application has started, which honours quartz.autoStartup, rather than by
        // the factory bean, which knows nothing of the application
        scheduler.propertyValues.add('autoStartup', false)
        if (jobStoreDataSource != null) {
            scheduler.propertyValues.add('dataSource', new RuntimeBeanReference(jobStoreDataSource))
            scheduler.propertyValues.add('transactionManager', new RuntimeBeanReference('transactionManager'))
        }
        scheduler.propertyValues.add('waitForJobsToCompleteOnShutdown', waitForJobsToCompleteOnShutdown)
        scheduler.propertyValues.add('exposeSchedulerInRepository', exposeSchedulerInRepository)
        scheduler.propertyValues.add('jobFactory', new RuntimeBeanReference(JOB_FACTORY))
        scheduler.propertyValues.add('quartzProperties', quartzProperties)
        // listens to every job
        ManagedList<RuntimeBeanReference> globalJobListeners = new ManagedList<>()
        globalJobListeners.add(new RuntimeBeanReference(ExceptionPrinterJobListener.NAME))
        scheduler.propertyValues.add('globalJobListeners', globalJobListeners)
        scheduler
    }

    /**
     * A singleton definition of the class, lazy only when the class asks to be. It is explicitly
     * eager otherwise: {@code spring.main.lazy-initialization} makes lazy every definition that
     * leaves the question open.
     */
    private static GenericBeanDefinition definitionOf(Class<?> beanClass) {
        GenericBeanDefinition definition = new GenericBeanDefinition()
        definition.beanClass = beanClass
        definition.scope = BeanDefinition.SCOPE_SINGLETON
        definition.lazyInit = beanClass.getAnnotation(Lazy) != null
        definition
    }

    private static void register(BeanDefinitionRegistry registry, String beanName, BeanDefinition definition) {
        if (registry.containsBeanDefinition(beanName) || registry.isAlias(beanName)) {
            log.debug('Keeping the bean already registered as {}', beanName)
            return
        }
        registry.registerBeanDefinition(beanName, definition)
    }
}
