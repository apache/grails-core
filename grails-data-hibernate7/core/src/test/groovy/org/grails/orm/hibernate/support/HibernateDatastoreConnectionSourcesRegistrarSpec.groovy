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
package org.grails.orm.hibernate.support

import java.nio.file.Files
import java.nio.file.Path

import javax.sql.DataSource
import javax.tools.JavaCompiler
import javax.tools.StandardJavaFileManager
import javax.tools.ToolProvider

import groovy.transform.CompileStatic

import com.zaxxer.hikari.HikariDataSource
import org.hibernate.SessionFactory
import org.hibernate.engine.spi.SessionFactoryImplementor

import org.springframework.aot.generate.ClassNameGenerator
import org.springframework.aot.generate.DefaultGenerationContext
import org.springframework.aot.generate.GeneratedFiles
import org.springframework.aot.generate.InMemoryGeneratedFiles
import org.springframework.beans.factory.FactoryBean
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.aot.ApplicationContextAotGenerator
import org.springframework.context.expression.StandardBeanExpressionResolver
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.ResolvableType
import org.springframework.core.env.CompositePropertySource
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.PropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.javapoet.ClassName
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy
import org.springframework.jdbc.datasource.SimpleDriverDataSource
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.ResourceTransactionManager
import spock.lang.TempDir
import spock.lang.Unroll

import grails.gorm.tests.HibernateGormDatastoreSpec
import org.grails.datastore.gorm.bootstrap.support.InstanceFactoryBean
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.datastore.gorm.jdbc.DataSourceBuilder
import org.grails.datastore.gorm.jdbc.connections.CachedDataSourceConnectionSourceFactory
import org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSourceFactory
import org.grails.datastore.gorm.jdbc.connections.DataSourceSettings
import org.grails.datastore.mapping.config.Settings
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.orm.hibernate.GrailsHibernateTransactionManager
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory
import org.grails.orm.hibernate.support.hibernate7.HibernateTransactionManager

class HibernateDatastoreConnectionSourcesRegistrarSpec extends HibernateGormDatastoreSpec {

    @TempDir
    Path tempDir

    /**
     * What a definition says it will produce, without producing it.
     *
     * <p>These are factory beans, so the bean a definition stands for is the factory's type
     * argument rather than the factory. Naming it on the definition is what lets the type be known
     * from the definition alone -- which is what generating bean definitions as code requires, and
     * what asking the factory would have prevented, since asking it means creating it.</p>
     */
    private static Class<?> produces(def definition) {
        definition.targetType == InstanceFactoryBean ? definition.resolvableType.getGeneric(0).resolve() : null
    }

    def "test postProcessBeanDefinitionRegistry registers expected beans"() {
        given:
        def registry = new DefaultListableBeanFactory()
        def dataSourceNames = [Settings.SETTING_DATASOURCE, 'readOnly']
        def registrar = new HibernateDatastoreConnectionSourcesRegistrar(dataSourceNames)

        when:
        registrar.postProcessBeanDefinitionRegistry(registry)

        then:
        // Default dataSource bean
        registry.containsBeanDefinition(Settings.SETTING_DATASOURCE)
        def defaultDs = registry.getBeanDefinition(Settings.SETTING_DATASOURCE)
        defaultDs.beanClass == InstanceFactoryBean
        produces(defaultDs) == DataSource
        defaultDs.getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == DataSource
        defaultDs.constructorArgumentValues.genericArgumentValues[0].value == "#{dataSourceConnectionSourceFactory.create('dataSource', environment).source}"

        // Secondary dataSource bean
        registry.containsBeanDefinition("${Settings.SETTING_DATASOURCE}_readOnly")
        def readOnlyDs = registry.getBeanDefinition("${Settings.SETTING_DATASOURCE}_readOnly")
        readOnlyDs.beanClass == InstanceFactoryBean
        produces(readOnlyDs) == DataSource
        readOnlyDs.getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == DataSource
        readOnlyDs.constructorArgumentValues.genericArgumentValues[0].value == "#{dataSourceConnectionSourceFactory.create('readOnly', environment).source}"

        // Secondary sessionFactory bean
        registry.containsBeanDefinition('sessionFactory_readOnly')
        def readOnlySf = registry.getBeanDefinition('sessionFactory_readOnly')
        readOnlySf.beanClass == InstanceFactoryBean
        produces(readOnlySf) == SessionFactoryImplementor
        readOnlySf.getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == SessionFactoryImplementor
        readOnlySf.constructorArgumentValues.genericArgumentValues[0].value == "#{hibernateDatastore.getDatastoreForConnection('readOnly').sessionFactory}"

        // Secondary transactionManager bean
        registry.containsBeanDefinition('transactionManager_readOnly')
        def readOnlyTm = registry.getBeanDefinition('transactionManager_readOnly')
        readOnlyTm.beanClass == InstanceFactoryBean
        produces(readOnlyTm) == GrailsHibernateTransactionManager
        readOnlyTm.getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == GrailsHibernateTransactionManager
        readOnlyTm.constructorArgumentValues.genericArgumentValues[0].value == "#{hibernateDatastore.getDatastoreForConnection('readOnly').transactionManager}"

        // Default sessionFactory and transactionManager should NOT be registered by this registrar
        // (they are usually registered elsewhere for the default connection)
        !registry.containsBeanDefinition('sessionFactory_dataSource')
        !registry.containsBeanDefinition('transactionManager_dataSource')
    }

    @Unroll
    def "data source metadata reflects configured proxy behavior for #scenario"() {
        given:
        def registry = new DefaultListableBeanFactory()
        registry.registerSingleton('environment', environment)
        if (registerFactory) {
            registerFactory.call(registry)
        }
        def registrar = new HibernateDatastoreConnectionSourcesRegistrar([dataSourceName])

        when:
        registrar.postProcessBeanDefinitionRegistry(registry)
        def definition = registry.getBeanDefinition(beanName)

        then:
        produces(definition) == expectedType
        definition.getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == expectedType

        where:
        scenario                                                | dataSourceName            | beanName              | environment                                                                                                                               | registerFactory                                                                                                                                                                || expectedType
        'default connection with default proxy settings'        | ConnectionSource.DEFAULT  | 'dataSource'          | standardEnvironment([:])                                                                                                                  | null                                                                                                                                                                           || TransactionAwareDataSourceProxy
        'default connection with lazy-only proxy'               | ConnectionSource.DEFAULT  | 'dataSource'          | standardEnvironment(['dataSource.transactionAware': false])                                                                               | null                                                                                                                                                                           || LazyConnectionDataSourceProxy
        'default connection with proxies disabled (default pool)' | ConnectionSource.DEFAULT | 'dataSource'         | standardEnvironment(['dataSource.transactionAware': false, 'dataSource.lazy': false])                                                     | null                                                                                                                                                                           || DataSourceBuilder.create(HibernateDatastoreConnectionSourcesRegistrarSpec.classLoader).findType()
        'default connection with explicit HikariDataSource'     | ConnectionSource.DEFAULT  | 'dataSource'          | standardEnvironment(['dataSource.transactionAware': false, 'dataSource.lazy': false, 'dataSource.type': HikariDataSource.name])           | null                                                                                                                                                                           || HikariDataSource
        'default connection with explicit SimpleDriverDataSource' | ConnectionSource.DEFAULT | 'dataSource'         | standardEnvironment(['dataSource.transactionAware': false, 'dataSource.lazy': false, 'dataSource.type': SimpleDriverDataSource])          | null                                                                                                                                                                           || SimpleDriverDataSource
        'default connection non-pooled'                         | ConnectionSource.DEFAULT  | 'dataSource'          | standardEnvironment(['dataSource.transactionAware': false, 'dataSource.lazy': false, 'dataSource.pooled': false])                         | null                                                                                                                                                                           || DriverManagerDataSource
        'default connection non-pooled readOnly'                | ConnectionSource.DEFAULT  | 'dataSource'          | standardEnvironment(['dataSource.transactionAware': false, 'dataSource.lazy': false, 'dataSource.pooled': false, 'dataSource.readOnly': true]) | null                                                                                                                                                                      || DriverManagerDataSource
        'default connection unproxied JNDI'                     | ConnectionSource.DEFAULT  | 'dataSource'          | standardEnvironment(['dataSource.transactionAware': false, 'dataSource.lazy': false, 'dataSource.jndiName': 'java:comp/env/jdbc/test'])   | null                                                                                                                                                                           || DataSource
        'default connection with unknown explicit type'         | ConnectionSource.DEFAULT  | 'dataSource'          | standardEnvironment(['dataSource.transactionAware': false, 'dataSource.lazy': false, 'dataSource.type': 'com.example.MissingDataSource']) | null                                                                                                                                                                           || DataSource
        'default connection under dataSources.dataSource map'   | ConnectionSource.DEFAULT  | 'dataSource'          | DatastoreUtils.createPropertyResolver(['dataSources.dataSource.transactionAware': false, 'dataSources.dataSource.lazy': false, 'dataSources.dataSource.type': HikariDataSource.name]) | null                                                                                                                                                               || HikariDataSource
        'default connection flattened dataSources.dataSource'   | ConnectionSource.DEFAULT  | 'dataSource'          | standardEnvironment(['dataSources.dataSource.url': 'jdbc:h2:mem:flatDefault', 'dataSources.dataSource.transactionAware': false])          | null                                                                                                                                                                           || LazyConnectionDataSourceProxy
        'default connection lazy-only under dataSources map'    | ConnectionSource.DEFAULT  | 'dataSource'          | DatastoreUtils.createPropertyResolver(['dataSources.dataSource.transactionAware': false, 'dataSources.dataSource.lazy': true])            | null                                                                                                                                                                           || LazyConnectionDataSourceProxy
        'named connection with default proxy settings'          | 'readOnly'                | 'dataSource_readOnly' | standardEnvironment(['dataSources.readOnly.url': 'jdbc:h2:mem:metaReadOnly'])                                                             | null                                                                                                                                                                           || TransactionAwareDataSourceProxy
        'named connection with lazy-only proxy'                 | 'readOnly'                | 'dataSource_readOnly' | standardEnvironment(['dataSources.readOnly.transactionAware': 'false'])                                                                   | null                                                                                                                                                                           || LazyConnectionDataSourceProxy
        'named connection with proxies disabled and Hikari'     | 'readOnly'                | 'dataSource_readOnly' | standardEnvironment(['dataSources.readOnly.transactionAware': false, 'dataSources.readOnly.lazy': false, 'dataSources.readOnly.type': HikariDataSource.name]) | null                                                                                                                                                       || HikariDataSource
        'named connection with unresolved placeholder'          | 'readOnly'                | 'dataSource_readOnly' | standardEnvironment(['dataSources.readOnly.transactionAware': '${missing.flag}'])                                                         | null                                                                                                                                                                           || DataSource
        'named connection with invalid boolean value'           | 'readOnly'                | 'dataSource_readOnly' | standardEnvironment(['dataSources.readOnly.transactionAware': 'notABoolean'])                                                             | null                                                                                                                                                                           || DataSource
        'standard cached factory bean definition'               | 'readOnly'                | 'dataSource_readOnly' | standardEnvironment(['dataSources.readOnly.url': 'jdbc:h2:mem:metaCachedFactory'])                                                        | { DefaultListableBeanFactory bf -> bf.registerBeanDefinition('dataSourceConnectionSourceFactory', new RootBeanDefinition(CachedDataSourceConnectionSourceFactory)) }         || TransactionAwareDataSourceProxy
        'custom data source factory bean definition'            | 'readOnly'                | 'dataSource_readOnly' | standardEnvironment(['dataSources.readOnly.url': 'jdbc:h2:mem:metaCustomFactory'])                                                        | { DefaultListableBeanFactory bf -> bf.registerBeanDefinition('dataSourceConnectionSourceFactory', new RootBeanDefinition(CustomDataSourceConnectionSourceFactory)) }           || DataSource
        'custom data source factory singleton'                  | 'readOnly'                | 'dataSource_readOnly' | standardEnvironment(['dataSources.readOnly.url': 'jdbc:h2:mem:metaCustomSingleton'])                                                      | { DefaultListableBeanFactory bf -> bf.registerSingleton('dataSourceConnectionSourceFactory', new CustomDataSourceConnectionSourceFactory()) }                                  || DataSource
        'aliased custom data source factory singleton'          | 'readOnly'                | 'dataSource_readOnly' | standardEnvironment(['dataSources.readOnly.url': 'jdbc:h2:mem:metaAliasedCustomSingleton'])                                               | { DefaultListableBeanFactory bf -> bf.registerSingleton('customFactory', new CustomDataSourceConnectionSourceFactory()); bf.registerAlias('customFactory', 'dataSourceConnectionSourceFactory') } || DataSource
        'aliased standard cached factory singleton'             | 'readOnly'                | 'dataSource_readOnly' | standardEnvironment(['dataSources.readOnly.url': 'jdbc:h2:mem:metaAliasedStandardSingleton'])                                             | { DefaultListableBeanFactory bf -> bf.registerSingleton('standardFactory', new CachedDataSourceConnectionSourceFactory()); bf.registerAlias('standardFactory', 'dataSourceConnectionSourceFactory') } || TransactionAwareDataSourceProxy
    }

    def "looking up beans by type does not create the datastore to learn what the registered beans are"() {
        given:
        def registry = new DefaultListableBeanFactory()
        registry.beanExpressionResolver = new StandardBeanExpressionResolver()
        registry.registerSingleton('environment', standardEnvironment([
                'dataSources.unproxied.transactionAware': false,
                'dataSources.unproxied.lazy': false
        ]))
        boolean datastoreCreated = false
        registry.registerBeanDefinition('hibernateDatastore', new RootBeanDefinition(Object, {
            datastoreCreated = true
            new Object()
        }))
        registry.registerBeanDefinition('dataSourceConnectionSourceFactory', new RootBeanDefinition(CachedDataSourceConnectionSourceFactory))
        new HibernateDatastoreConnectionSourcesRegistrar([ConnectionSource.DEFAULT, 'readOnly', 'unproxied'])
                .postProcessBeanDefinitionRegistry(registry)

        when: 'a type is looked up that none of them has, as it is while the datastore is being created'
        String[] names = registry.getBeanNamesForType(CharSequence)

        then:
        names.length == 0
        !datastoreCreated
        !registry.containsSingleton('dataSourceConnectionSourceFactory')

        and: 'both broad and specific product types are known without instantiating the factories'
        registry.getBeanNamesForType(DataSource) as Set == ['dataSource', 'dataSource_readOnly', 'dataSource_unproxied'] as Set
        registry.getBeanNamesForType(TransactionAwareDataSourceProxy) as Set == ['dataSource', 'dataSource_readOnly'] as Set
        registry.getBeanNamesForType(SessionFactory) as Set == ['sessionFactory_readOnly', 'sessionFactory_unproxied'] as Set
        registry.getBeanNamesForType(SessionFactoryImplementor) as Set == ['sessionFactory_readOnly', 'sessionFactory_unproxied'] as Set
        registry.getBeanNamesForType(PlatformTransactionManager) as Set == ['transactionManager_readOnly', 'transactionManager_unproxied'] as Set
        registry.getBeanNamesForType(PlatformTransactionManager, true, false) as Set == ['transactionManager_readOnly', 'transactionManager_unproxied'] as Set
        registry.getBeanNamesForType(ResourceTransactionManager) as Set == ['transactionManager_readOnly', 'transactionManager_unproxied'] as Set
        registry.getBeanNamesForType(HibernateTransactionManager) as Set == ['transactionManager_readOnly', 'transactionManager_unproxied'] as Set
        registry.getBeanNamesForType(GrailsHibernateTransactionManager) as Set == ['transactionManager_readOnly', 'transactionManager_unproxied'] as Set
        !datastoreCreated
        !registry.containsSingleton('dataSourceConnectionSourceFactory')
    }

    def "data source metadata resolves environment from an EnvironmentCapable context and parent bean factory"() {
        given:
        GenericApplicationContext directContext = new GenericApplicationContext()
        directContext.environment = standardEnvironment([
                'dataSource.transactionAware': false,
                'dataSource.lazy': true
        ])
        DefaultListableBeanFactory parentFactory = new DefaultListableBeanFactory()
        parentFactory.registerSingleton('environment', standardEnvironment([
                'dataSources.readOnly.transactionAware': false,
                'dataSources.readOnly.lazy': false,
                'dataSources.readOnly.pooled': false
        ]))
        DefaultListableBeanFactory childFactory = new DefaultListableBeanFactory(parentFactory)

        when:
        new HibernateDatastoreConnectionSourcesRegistrar([ConnectionSource.DEFAULT])
                .postProcessBeanDefinitionRegistry(directContext)
        new HibernateDatastoreConnectionSourcesRegistrar(['readOnly'])
                .postProcessBeanDefinitionRegistry(childFactory)

        then:
        produces(directContext.getBeanDefinition('dataSource')) == LazyConnectionDataSourceProxy
        directContext.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == LazyConnectionDataSourceProxy
        produces(childFactory.getBeanDefinition('dataSource_readOnly')) == DriverManagerDataSource
        childFactory.getBeanDefinition('dataSource_readOnly').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == DriverManagerDataSource

        cleanup:
        directContext?.close()
    }

    def "qualified subtype injection succeeds when an eager consumer initializes before the factory singletons"() {
        given:
        GenericApplicationContext context = createMultiDataSourceContext('eagerBeforeFactories')
        context.registerBeanDefinition('eagerConsumer', new RootBeanDefinition(QualifiedSubtypeConsumer))
        registerDatastoreInfrastructure(context)

        when:
        context.refresh()
        QualifiedSubtypeConsumer consumer = context.getBean('eagerConsumer', QualifiedSubtypeConsumer)
        HibernateDatastore datastore = context.getBean('hibernateDatastore', HibernateDatastore)

        then:
        consumer.resourceTransactionManager.is(datastore.getDatastoreForConnection('readOnly').transactionManager)
        consumer.hibernateTransactionManager.is(datastore.getDatastoreForConnection('readOnly').transactionManager)
        consumer.grailsTransactionManager.is(datastore.getDatastoreForConnection('readOnly').transactionManager)
        consumer.sessionFactoryImplementor.is(datastore.getDatastoreForConnection('readOnly').sessionFactory)
        consumer.defaultDataSource.is(context.getBean('dataSource', DataSource))
        consumer.readOnlyDataSource.is(context.getBean('dataSource_readOnly', DataSource))
        consumer.lazyOnlyDataSource.is(context.getBean('dataSource_lazyOnly', DataSource))
        consumer.unproxiedDataSource.is(context.getBean('dataSource_unproxied', DataSource))
        !(consumer.unproxiedDataSource instanceof TransactionAwareDataSourceProxy)
        !(consumer.unproxiedDataSource instanceof LazyConnectionDataSourceProxy)

        cleanup:
        context?.close()
    }

    def "qualified subtype injection succeeds after the factory singletons are initialized"() {
        given:
        GenericApplicationContext context = createMultiDataSourceContext('afterFactories')
        registerDatastoreInfrastructure(context)
        context.refresh()

        and: 'all factory singletons are initialized first'
        def expectedTxManager = context.getBean('transactionManager_readOnly')
        def expectedSessionFactory = context.getBean('sessionFactory_readOnly')
        def expectedDefaultDs = context.getBean('dataSource')
        def expectedReadOnlyDs = context.getBean('dataSource_readOnly')
        def expectedLazyOnlyDs = context.getBean('dataSource_lazyOnly')
        def expectedUnproxiedDs = context.getBean('dataSource_unproxied')

        when: 'a consumer is autowired after factory initialization'
        QualifiedSubtypeConsumer consumer = context.autowireCapableBeanFactory.createBean(QualifiedSubtypeConsumer)

        then:
        consumer.resourceTransactionManager.is(expectedTxManager)
        consumer.hibernateTransactionManager.is(expectedTxManager)
        consumer.grailsTransactionManager.is(expectedTxManager)
        consumer.sessionFactoryImplementor.is(expectedSessionFactory)
        consumer.defaultDataSource.is(expectedDefaultDs)
        consumer.readOnlyDataSource.is(expectedReadOnlyDs)
        consumer.lazyOnlyDataSource.is(expectedLazyOnlyDs)
        consumer.unproxiedDataSource.is(expectedUnproxiedDs)

        cleanup:
        context?.close()
    }

    def "ahead-of-time processing preserves specific factory product types without creating the datastore"() {
        given:
        GenericApplicationContext generating = createMultiDataSourceContext('aotMultiDs')
        generating.registerBeanDefinition('eagerConsumer', new RootBeanDefinition(QualifiedSubtypeConsumer))
        registerDatastoreInfrastructure(generating)
        InMemoryGeneratedFiles generatedFiles = new InMemoryGeneratedFiles()
        DefaultGenerationContext generationContext = new DefaultGenerationContext(
                new ClassNameGenerator(ClassName.get('org.grails.orm.hibernate.support', 'RegistrarAotTest')),
                generatedFiles
        )
        GenericApplicationContext runtimeContext = null

        when:
        ClassName initializer = new ApplicationContextAotGenerator().processAheadOfTime(generating, generationContext)
        generationContext.writeGeneratedContent()
        Map<String, String> sources = generatedFiles.getGeneratedFiles(GeneratedFiles.Kind.SOURCE)
                .collectEntries { String path, def source -> [path, source.inputStream.text] }
        String allGeneratedSource = sources.values().join('\n')

        then:
        !generating.beanFactory.containsSingleton('hibernateDatastore')
        !generating.beanFactory.containsSingleton('dataSourceConnectionSourceFactory')
        allGeneratedSource.contains(GrailsHibernateTransactionManager.name)
        allGeneratedSource.contains(SessionFactoryImplementor.name)
        allGeneratedSource.contains(TransactionAwareDataSourceProxy.name)
        allGeneratedSource.contains(LazyConnectionDataSourceProxy.name)
        allGeneratedSource.contains(DataSourceBuilder.create(HibernateDatastoreConnectionSourcesRegistrarSpec.classLoader).findType().name)

        when: 'the generated AOT initializer is compiled and used to start a fresh context'
        runtimeContext = new GenericApplicationContext()
        runtimeContext.environment = createMultiDataSourceEnvironment('aotMultiDsRuntime')
        Class<?> initializerClass = compileGeneratedSources(generatedFiles).loadClass(initializer.reflectionName())
        ((ApplicationContextInitializer) initializerClass.getDeclaredConstructor().newInstance()).initialize(runtimeContext)
        runtimeContext.refresh()
        QualifiedSubtypeConsumer consumer = runtimeContext.getBean('eagerConsumer', QualifiedSubtypeConsumer)
        HibernateDatastore datastore = runtimeContext.getBean('hibernateDatastore', HibernateDatastore)

        then:
        consumer.resourceTransactionManager.is(datastore.getDatastoreForConnection('readOnly').transactionManager)
        consumer.hibernateTransactionManager.is(datastore.getDatastoreForConnection('readOnly').transactionManager)
        consumer.grailsTransactionManager.is(datastore.getDatastoreForConnection('readOnly').transactionManager)
        consumer.sessionFactoryImplementor.is(datastore.getDatastoreForConnection('readOnly').sessionFactory)
        consumer.defaultDataSource.is(runtimeContext.getBean('dataSource', DataSource))
        consumer.readOnlyDataSource.is(runtimeContext.getBean('dataSource_readOnly', DataSource))
        consumer.lazyOnlyDataSource.is(runtimeContext.getBean('dataSource_lazyOnly', DataSource))
        consumer.unproxiedDataSource.is(runtimeContext.getBean('dataSource_unproxied', DataSource))
        !(consumer.unproxiedDataSource instanceof TransactionAwareDataSourceProxy)
        !(consumer.unproxiedDataSource instanceof LazyConnectionDataSourceProxy)

        cleanup:
        runtimeContext?.close()
        generating?.close()
    }

    @Unroll
    def "ahead-of-time runtime override updates data source metadata when #scenario"() {
        given:
        GenericApplicationContext generating = new GenericApplicationContext()
        generating.environment = standardEnvironment(buildProperties)
        AnnotationConfigUtils.registerAnnotationConfigProcessors(generating)
        generating.registerBeanDefinition('optionalConsumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        registerDatastoreInfrastructure(generating, [ConnectionSource.DEFAULT, 'readOnly'])

        InMemoryGeneratedFiles generatedFiles = new InMemoryGeneratedFiles()
        DefaultGenerationContext generationContext = new DefaultGenerationContext(
                new ClassNameGenerator(ClassName.get('org.grails.orm.hibernate.support', classNamePrefix)),
                generatedFiles
        )
        ClassName initializer = new ApplicationContextAotGenerator().processAheadOfTime(generating, generationContext)
        generationContext.writeGeneratedContent()
        Class<?> initializerClass = compileGeneratedSources(generatedFiles, classNamePrefix).loadClass(initializer.reflectionName())
        generating.close()

        and: 'a fresh runtime context started with overridden proxy/pool configuration'
        GenericApplicationContext runtimeContext = new GenericApplicationContext()
        runtimeContext.environment = standardEnvironment(runtimeProperties)
        ((ApplicationContextInitializer) initializerClass.getDeclaredConstructor().newInstance()).initialize(runtimeContext)

        when: 'unrelated type lookup runs before refresh completes and then the context refreshes'
        runtimeContext.refresh()
        OptionalRuntimeOverrideConsumer consumer = runtimeContext.getBean('optionalConsumer', OptionalRuntimeOverrideConsumer)
        DataSource actualDataSource = runtimeContext.getBean('dataSource', DataSource)

        then:
        actualDataSource.getClass() == expectedRuntimeType
        (consumer.transactionAwareDataSource != null) == expectTransactionAware
        (consumer.lazyDataSource != null) == expectLazyOnly
        (consumer.hikariDataSource != null) == expectHikari
        if (expectTransactionAware) {
            consumer.transactionAwareDataSource.is(actualDataSource)
        }
        if (expectLazyOnly) {
            consumer.lazyDataSource.is(actualDataSource)
        }
        if (expectHikari) {
            consumer.hikariDataSource.is(actualDataSource)
        }

        and: 'type discovery matches the runtime product'
        runtimeContext.getBeanNamesForType(expectedRuntimeType) as List == ['dataSource'] ||
                (runtimeContext.getBeanNamesForType(expectedRuntimeType) as Set).contains('dataSource')

        cleanup:
        runtimeContext?.close()

        where:
        scenario                                            | classNamePrefix        | buildProperties                                                                                                                                      | runtimeProperties                                                                                                                                                                  || expectedRuntimeType             | expectTransactionAware | expectLazyOnly | expectHikari
        'default proxy is disabled at runtime'              | 'AotDefaultToLazy'     | ['dataSource.url': 'jdbc:h2:mem:aotDefBuild;DB_CLOSE_DELAY=-1', 'dataSources.readOnly.url': 'jdbc:h2:mem:aotDefRoBuild;DB_CLOSE_DELAY=-1']           | ['dataSource.url': 'jdbc:h2:mem:aotDefRun;DB_CLOSE_DELAY=-1', 'dataSource.transactionAware': false, 'dataSources.readOnly.url': 'jdbc:h2:mem:aotDefRoRun;DB_CLOSE_DELAY=-1']       || LazyConnectionDataSourceProxy   | false                  | true           | false
        'lazy-only build is re-enabled at runtime'          | 'AotLazyToDefault'     | ['dataSource.url': 'jdbc:h2:mem:aotLazyBuild;DB_CLOSE_DELAY=-1', 'dataSource.transactionAware': false, 'dataSources.readOnly.url': 'jdbc:h2:mem:aotLazyRoBuild;DB_CLOSE_DELAY=-1'] | ['dataSource.url': 'jdbc:h2:mem:aotLazyRun;DB_CLOSE_DELAY=-1', 'dataSource.transactionAware': true, 'dataSources.readOnly.url': 'jdbc:h2:mem:aotLazyRoRun;DB_CLOSE_DELAY=-1']     || TransactionAwareDataSourceProxy | true                   | false          | false
        'default proxy is switched to unproxied Hikari'     | 'AotDefaultToHikari'   | ['dataSource.url': 'jdbc:h2:mem:aotHikBuild;DB_CLOSE_DELAY=-1', 'dataSources.readOnly.url': 'jdbc:h2:mem:aotHikRoBuild;DB_CLOSE_DELAY=-1']           | ['dataSource.url': 'jdbc:h2:mem:aotHikRun;DB_CLOSE_DELAY=-1', 'dataSource.transactionAware': false, 'dataSource.lazy': false, 'dataSource.type': HikariDataSource.name, 'dataSources.readOnly.url': 'jdbc:h2:mem:aotHikRoRun;DB_CLOSE_DELAY=-1'] || HikariDataSource | false | false | true
    }

    def "ahead-of-time runtime override refreshes metadata without instantiating datastore or factory during unrelated lookups"() {
        given:
        GenericApplicationContext generating = new GenericApplicationContext()
        generating.environment = standardEnvironment([
                'dataSource.url': 'jdbc:h2:mem:aotLazyLookupBuild;DB_CLOSE_DELAY=-1',
                'dataSources.readOnly.url': 'jdbc:h2:mem:aotLazyLookupRoBuild;DB_CLOSE_DELAY=-1',
                'dataSources.txAware.url': 'jdbc:h2:mem:aotLazyLookupTxBuild;DB_CLOSE_DELAY=-1'
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(generating)
        registerDatastoreInfrastructure(generating, [ConnectionSource.DEFAULT, 'readOnly', 'txAware'], true)

        InMemoryGeneratedFiles generatedFiles = new InMemoryGeneratedFiles()
        DefaultGenerationContext generationContext = new DefaultGenerationContext(
                new ClassNameGenerator(ClassName.get('org.grails.orm.hibernate.support', 'AotNoEagerInit')),
                generatedFiles
        )
        ClassName initializer = new ApplicationContextAotGenerator().processAheadOfTime(generating, generationContext)
        generationContext.writeGeneratedContent()
        Class<?> initializerClass = compileGeneratedSources(generatedFiles, 'AotNoEagerInit').loadClass(initializer.reflectionName())
        generating.close()

        and: 'runtime overrides dataSource.transactionAware=false after initializer runs and before refresh'
        GenericApplicationContext runtimeContext = new GenericApplicationContext()
        ((ApplicationContextInitializer) initializerClass.getDeclaredConstructor().newInstance()).initialize(runtimeContext)
        runtimeContext.environment = standardEnvironment([
                'dataSource.url': 'jdbc:h2:mem:aotLazyLookupRun;DB_CLOSE_DELAY=-1',
                'dataSource.transactionAware': false,
                'dataSources.readOnly.url': 'jdbc:h2:mem:aotLazyLookupRoRun;DB_CLOSE_DELAY=-1',
                'dataSources.txAware.url': 'jdbc:h2:mem:aotLazyLookupTxRun;DB_CLOSE_DELAY=-1',
                'dataSources.txAware.transactionAware': true
        ])
        runtimeContext.addBeanFactoryPostProcessor({ bf ->
            for (String name : bf.beanDefinitionNames) {
                if (name.startsWith('dataSource') || name.startsWith('sessionFactory_') || name.startsWith('transactionManager_')) {
                    bf.getBeanDefinition(name).lazyInit = true
                }
            }
        })
        runtimeContext.refresh()

        when: 'unrelated and specific type lookups run on the lazy AOT context'
        String[] unrelated = runtimeContext.getBeanNamesForType(CharSequence)
        String[] lazyNames = runtimeContext.getBeanNamesForType(LazyConnectionDataSourceProxy)
        String[] txAwareNames = runtimeContext.getBeanNamesForType(TransactionAwareDataSourceProxy)

        then:
        unrelated.length == 0
        lazyNames as List == ['dataSource', 'dataSource_readOnly']
        txAwareNames as List == ['dataSource_txAware']
        !runtimeContext.beanFactory.containsSingleton('hibernateDatastore')
        !runtimeContext.beanFactory.containsSingleton('dataSourceConnectionSourceFactory')

        cleanup:
        runtimeContext?.close()
    }

    @Unroll
    def "flattened dataSources.dataSource.transactionAware=false agrees between Hibernate cache and registrar when #order"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSources.dataSource.url': "jdbc:h2:mem:flatDefault_${orderKey};DB_CLOSE_DELAY=-1",
                'dataSources.dataSource.transactionAware': false,
                'dataSources.books.url': "jdbc:h2:mem:flatBooks_${orderKey};DB_CLOSE_DELAY=-1"
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (registerConsumerBeforeFactories) {
            context.registerBeanDefinition('optionalConsumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        }
        registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT, 'books'])

        when:
        context.refresh()
        HibernateDatastore datastore = context.getBean('hibernateDatastore', HibernateDatastore)
        OptionalRuntimeOverrideConsumer consumer = registerConsumerBeforeFactories
                ? context.getBean('optionalConsumer', OptionalRuntimeOverrideConsumer)
                : context.autowireCapableBeanFactory.createBean(OptionalRuntimeOverrideConsumer)

        then:
        produces(context.getBeanDefinition('dataSource')) == LazyConnectionDataSourceProxy
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == LazyConnectionDataSourceProxy
        datastore.dataSource instanceof LazyConnectionDataSourceProxy
        !(datastore.dataSource instanceof TransactionAwareDataSourceProxy)
        consumer.transactionAwareDataSource == null
        consumer.lazyDataSource.is(datastore.dataSource)
        consumer.lazyDataSource.is(context.getBean('dataSource', DataSource))
        consumer.lazyDataSource.connection.withCloseable { it.metaData.URL } == "jdbc:h2:mem:flatDefault_${orderKey}"

        cleanup:
        context?.close()

        where:
        order                                           | orderKey      | registerConsumerBeforeFactories
        'consumer initializes before Hibernate caches'  | 'beforeCache' | true
        'Hibernate caches default source first'         | 'afterCache'  | false
    }

    @Unroll
    def "unproxied HikariDataSource and explicit DriverManagerDataSource inject by concrete type #timing factory initialization"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSource.url': "jdbc:h2:mem:hikariExplicit_${key};DB_CLOSE_DELAY=-1",
                'dataSource.type': HikariDataSource.name,
                'dataSource.lazy': false,
                'dataSource.transactionAware': false,
                'dataSources.direct.url': "jdbc:h2:mem:directExplicit_${key};DB_CLOSE_DELAY=-1",
                'dataSources.direct.type': DriverManagerDataSource.name,
                'dataSources.direct.lazy': false,
                'dataSources.direct.transactionAware': false
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (eagerBefore) {
            context.registerBeanDefinition('poolConsumer', new RootBeanDefinition(UnproxiedPoolConsumer))
        }
        registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT, 'direct'])

        when:
        context.refresh()
        if (!eagerBefore) {
            context.getBean('dataSource')
            context.getBean('dataSource_direct')
        }
        UnproxiedPoolConsumer consumer = eagerBefore
                ? context.getBean('poolConsumer', UnproxiedPoolConsumer)
                : context.autowireCapableBeanFactory.createBean(UnproxiedPoolConsumer)

        then:
        produces(context.getBeanDefinition('dataSource')) == HikariDataSource
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == HikariDataSource
        produces(context.getBeanDefinition('dataSource_direct')) == DriverManagerDataSource
        context.getBeanDefinition('dataSource_direct').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == DriverManagerDataSource
        consumer.hikariDataSource.is(context.getBean('dataSource', DataSource))
        consumer.driverManagerDataSource.is(context.getBean('dataSource_direct', DataSource))

        cleanup:
        context?.close()

        where:
        timing   | key      | eagerBefore
        'before' | 'before' | true
        'after'  | 'after'  | false
    }

    @Unroll
    def "unproxied non-pooled data source injects as DriverManagerDataSource #timing factory initialization"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSource.url': "jdbc:h2:mem:nonPooledDefault_${key};DB_CLOSE_DELAY=-1",
                'dataSource.pooled': false,
                'dataSource.lazy': false,
                'dataSource.transactionAware': false
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (eagerBefore) {
            context.registerBeanDefinition('nonPooledConsumer', new RootBeanDefinition(NonPooledDefaultConsumer))
        }
        registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])

        when:
        context.refresh()
        if (!eagerBefore) {
            context.getBean('dataSource')
        }
        NonPooledDefaultConsumer consumer = eagerBefore
                ? context.getBean('nonPooledConsumer', NonPooledDefaultConsumer)
                : context.autowireCapableBeanFactory.createBean(NonPooledDefaultConsumer)

        then:
        produces(context.getBeanDefinition('dataSource')) == DriverManagerDataSource
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == DriverManagerDataSource
        consumer.driverManagerDataSource.is(context.getBean('dataSource', DataSource))

        cleanup:
        context?.close()

        where:
        timing   | key      | eagerBefore
        'before' | 'before' | true
        'after'  | 'after'  | false
    }

    @Unroll
    def "user @Bean factory method (#factoryKind) stays conservative without breaking refresh #timing factory initialization"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSource.url': "jdbc:h2:mem:beanMethod_${key};DB_CLOSE_DELAY=-1",
                'dataSources.readOnly.url': "jdbc:h2:mem:beanMethodRo_${key};DB_CLOSE_DELAY=-1"
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (eagerBefore) {
            context.registerBeanDefinition('proxyConsumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        }
        context.registerBeanDefinition('factoryConfig', new RootBeanDefinition(configClass))
        def connectionSourceFactoryDef = new RootBeanDefinition(HibernateConnectionSourceFactory)
        connectionSourceFactoryDef.constructorArgumentValues.addIndexedArgumentValue(0, new Class[0])
        connectionSourceFactoryDef.propertyValues.add('dataSourceConnectionSourceFactory', new RuntimeBeanReference('dataSourceConnectionSourceFactory'))
        context.registerBeanDefinition('hibernateConnectionSourceFactory', connectionSourceFactoryDef)
        context.registerBeanDefinition('grailsDatastoreEventPublisher', new RootBeanDefinition(DefaultApplicationEventPublisher))
        def datastoreDef = new RootBeanDefinition(HibernateDatastore)
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(0, new RuntimeBeanReference('environment'))
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(1, new RuntimeBeanReference('hibernateConnectionSourceFactory'))
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(2, new RuntimeBeanReference('grailsDatastoreEventPublisher'))
        context.registerBeanDefinition('hibernateDatastore', datastoreDef)
        def registrarDef = new RootBeanDefinition(HibernateDatastoreConnectionSourcesRegistrar)
        registrarDef.constructorArgumentValues.addIndexedArgumentValue(0, [ConnectionSource.DEFAULT, 'readOnly'])
        context.registerBeanDefinition('hibernateDatastoreConnectionSourcesRegistrar', registrarDef)

        when:
        context.refresh()
        if (!eagerBefore) {
            context.getBean('dataSource')
        }
        OptionalRuntimeOverrideConsumer consumer = eagerBefore
                ? context.getBean('proxyConsumer', OptionalRuntimeOverrideConsumer)
                : context.autowireCapableBeanFactory.createBean(OptionalRuntimeOverrideConsumer)

        then:
        produces(context.getBeanDefinition('dataSource')) == DataSource
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == DataSource
        (consumer.transactionAwareDataSource != null) == !eagerBefore
        context.getBean('dataSource', DataSource) instanceof TransactionAwareDataSourceProxy

        cleanup:
        context?.close()

        where:
        factoryKind                                      | configClass                   | timing   | key            | eagerBefore
        'CachedDataSourceConnectionSourceFactory'        | CachedFactoryBeanConfig       | 'before' | 'cachedBefore' | true
        'CachedDataSourceConnectionSourceFactory'        | CachedFactoryBeanConfig       | 'after'  | 'cachedAfter'  | false
        'static CachedDataSourceConnectionSourceFactory' | StaticCachedFactoryBeanConfig | 'before' | 'staticBefore' | true
        'DataSourceConnectionSourceFactory'              | BaseFactoryBeanConfig         | 'before' | 'baseBefore'   | true
        'custom factory subclass'                        | CustomFactoryBeanConfig       | 'before' | 'customBefore' | true
    }

    def "user @Bean factory method is not invoked during unrelated type lookups"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSource.url': 'jdbc:h2:mem:beanMethodLazy;DB_CLOSE_DELAY=-1'
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        TrackingFactoryBeanConfig.invoked = false
        context.registerBeanDefinition('trackingConfig', new RootBeanDefinition(TrackingFactoryBeanConfig))
        def registrarDef = new RootBeanDefinition(HibernateDatastoreConnectionSourcesRegistrar)
        registrarDef.constructorArgumentValues.addIndexedArgumentValue(0, [ConnectionSource.DEFAULT])
        context.registerBeanDefinition('hibernateDatastoreConnectionSourcesRegistrar', registrarDef)
        context.beanFactory.registerBeanDefinition('hibernateDatastore', new RootBeanDefinition(Object, {
            throw new AssertionError('hibernateDatastore must not be instantiated')
        }).tap { lazyInit = true })

        when: 'only configuration post-processors run without instantiating lazy beans'
        context.getBeanFactory().getBeanDefinition('trackingConfig')
        context.addBeanFactoryPostProcessor({ bf ->
            bf.getBeanDefinition('dataSourceConnectionSourceFactory').lazyInit = true
            bf.getBeanDefinition('dataSource').lazyInit = true
        })
        context.refresh()

        then:
        context.getBeanNamesForType(CharSequence).length == 0
        context.getBeanNamesForType(TransactionAwareDataSourceProxy).length == 0
        context.getBeanNamesForType(DataSource) as List == ['dataSource']
        !TrackingFactoryBeanConfig.invoked

        cleanup:
        context?.close()
    }

    def "registrar predicts qualified default data source from SystemEnvironmentPropertySource"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        StandardEnvironment environment = new StandardEnvironment()
        environment.propertySources.addFirst(new SystemEnvironmentPropertySource('testSysEnv', [
                'DATASOURCES_DATASOURCE_URL': 'jdbc:h2:mem:sysEnvRegistrar;DB_CLOSE_DELAY=-1',
                'DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false'
        ]))
        context.environment = environment
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])

        when:
        context.refresh()
        OptionalRuntimeOverrideConsumer consumer = context.getBean('consumer', OptionalRuntimeOverrideConsumer)

        then:
        produces(context.getBeanDefinition('dataSource')) == LazyConnectionDataSourceProxy
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == LazyConnectionDataSourceProxy
        consumer.transactionAwareDataSource == null
        consumer.lazyDataSource != null
        consumer.lazyDataSource.is(context.getBean('dataSource', DataSource))

        cleanup:
        context?.close()
    }

    def "registrar handles CompositePropertySource with a non-enumerable child without throwing"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        StandardEnvironment environment = new StandardEnvironment()
        def nonEnumerable = new PropertySource<Map<String, Object>>('vault', [
                'dataSources.dataSource.url': 'jdbc:h2:mem:compositeRegistrar;DB_CLOSE_DELAY=-1',
                'dataSources.dataSource.transactionAware': false
        ]) {
            @Override
            Object getProperty(String name) {
                getSource().get(name)
            }
        }
        def composite = new CompositePropertySource('composite')
        composite.addPropertySource(nonEnumerable)
        composite.addPropertySource(new MapPropertySource('fallback', [
                'dataSource.url': 'jdbc:h2:mem:compositeRegistrarUnused;DB_CLOSE_DELAY=-1'
        ]))
        environment.propertySources.addFirst(composite)
        context.environment = environment
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])

        when:
        context.refresh()
        OptionalRuntimeOverrideConsumer consumer = context.getBean('consumer', OptionalRuntimeOverrideConsumer)

        then:
        produces(context.getBeanDefinition('dataSource')) == LazyConnectionDataSourceProxy
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == LazyConnectionDataSourceProxy
        consumer.transactionAwareDataSource == null
        consumer.lazyDataSource != null
        consumer.lazyDataSource.is(context.getBean('dataSource', DataSource))

        cleanup:
        context?.close()
    }

    def "registrar falls back conservatively to DataSource when dataSources.dataSource is malformed"() {
        given:
        def registry = new DefaultListableBeanFactory()
        registry.registerSingleton('environment', standardEnvironment([
                'dataSources.dataSource': 'not a map',
                'dataSource.url': 'jdbc:h2:mem:malformedRegistrar;DB_CLOSE_DELAY=-1'
        ]))
        def registrar = new HibernateDatastoreConnectionSourcesRegistrar([ConnectionSource.DEFAULT])

        when:
        registrar.postProcessBeanDefinitionRegistry(registry)

        then:
        produces(registry.getBeanDefinition('dataSource')) == DataSource
        registry.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == DataSource
    }

    def "AOT generation preserves an explicit product-type override on a custom-factory data source"() {
        given: 'a build-time context with a custom factory and an explicit FactoryBean.OBJECT_TYPE_ATTRIBUTE declaration'
        GenericApplicationContext buildContext = new GenericApplicationContext()
        buildContext.environment = standardEnvironment([
                'dataSource.url': 'jdbc:h2:mem:aotCustomExplicitBuild;DB_CLOSE_DELAY=-1'
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(buildContext)
        buildContext.registerBeanDefinition('dataSourceConnectionSourceFactory', new RootBeanDefinition(CustomDataSourceConnectionSourceFactory))
        def registrarDef = new RootBeanDefinition(HibernateDatastoreConnectionSourcesRegistrar)
        registrarDef.constructorArgumentValues.addIndexedArgumentValue(0, [ConnectionSource.DEFAULT])
        buildContext.registerBeanDefinition('hibernateDatastoreConnectionSourcesRegistrar', registrarDef)
        buildContext.addBeanFactoryPostProcessor({ bf ->
            RootBeanDefinition dsDef = (RootBeanDefinition) bf.getBeanDefinition('dataSource')
            dsDef.setTargetType(ResolvableType.forClassWithGenerics(InstanceFactoryBean, DriverManagerDataSource))
            dsDef.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, DriverManagerDataSource)
            dsDef.lazyInit = true
            bf.getBeanDefinition('dataSourceConnectionSourceFactory').lazyInit = true
        })

        when: 'AOT generates the initializer and starts a fresh runtime context'
        InMemoryGeneratedFiles generatedFiles = new InMemoryGeneratedFiles()
        DefaultGenerationContext generationContext = new DefaultGenerationContext(
                new ClassNameGenerator(ClassName.get(getClass())), generatedFiles)
        ClassName initializerClass = new ApplicationContextAotGenerator()
                .processAheadOfTime(buildContext, generationContext)
        generationContext.writeGeneratedContent()
        ClassLoader compiled = compileGeneratedSources(generatedFiles, 'aot-explicit-override')
        ApplicationContextInitializer<GenericApplicationContext> initializer =
                compiled.loadClass(initializerClass.canonicalName()).getDeclaredConstructor().newInstance()

        GenericApplicationContext runtimeContext = new GenericApplicationContext()
        runtimeContext.classLoader = compiled
        runtimeContext.environment = standardEnvironment([
                'dataSource.url': 'jdbc:h2:mem:aotCustomExplicitRuntime;DB_CLOSE_DELAY=-1',
                'dataSource.transactionAware': false
        ])
        initializer.initialize(runtimeContext)
        runtimeContext.addBeanFactoryPostProcessor({ bf ->
            bf.getBeanDefinition('dataSource').lazyInit = true
            bf.getBeanDefinition('dataSourceConnectionSourceFactory').lazyInit = true
        })
        runtimeContext.refresh()

        then: 'the explicit product-type declaration is preserved instead of overwritten to DataSource'
        produces(runtimeContext.getBeanDefinition('dataSource')) == DriverManagerDataSource
        runtimeContext.getType('dataSource', false) == DriverManagerDataSource
        runtimeContext.getBeanNamesForType(DriverManagerDataSource) as List == ['dataSource']

        cleanup:
        runtimeContext?.close()
        buildContext?.close()
    }

    @Unroll
    def "CompositePropertySource non-enumerable override agrees on URL and proxy when #order initializes first"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        StandardEnvironment environment = new StandardEnvironment()
        String preferredUrl = "jdbc:h2:mem:compositePreferred_${order};DB_CLOSE_DELAY=-1"
        String fallbackUrl = "jdbc:h2:mem:compositeFallback_${order};DB_CLOSE_DELAY=-1"
        def preferredNonEnumerable = new PropertySource<Map<String, Object>>('vault', [
                'dataSources.dataSource.url': preferredUrl,
                'dataSources.dataSource.transactionAware': false
        ]) {
            @Override
            Object getProperty(String name) {
                getSource().get(name)
            }
        }
        def composite = new CompositePropertySource('composite')
        composite.addPropertySource(preferredNonEnumerable)
        composite.addPropertySource(new MapPropertySource('fallback', [
                'dataSources.dataSource.url': fallbackUrl,
                'dataSources.dataSource.transactionAware': true
        ]))
        environment.propertySources.addFirst(composite)
        context.environment = environment
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (consumerFirst) {
            context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])
        } else {
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])
            context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        }

        when:
        context.refresh()
        OptionalRuntimeOverrideConsumer consumer = context.getBean('consumer', OptionalRuntimeOverrideConsumer)
        DataSource dataSource = context.getBean('dataSource', DataSource)
        String actualJdbcUrl = dataSource.connection.withCloseable { it.metaData.URL }

        then:
        produces(context.getBeanDefinition('dataSource')) == LazyConnectionDataSourceProxy
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == LazyConnectionDataSourceProxy
        consumer.transactionAwareDataSource == null
        consumer.lazyDataSource != null
        consumer.lazyDataSource.is(dataSource)
        !(dataSource instanceof TransactionAwareDataSourceProxy)
        actualJdbcUrl.toLowerCase(Locale.ROOT).contains("compositepreferred_${order}".toLowerCase(Locale.ROOT))

        cleanup:
        context?.close()

        where:
        order       | consumerFirst
        'consumer'  | true
        'hibernate' | false
    }

    @Unroll
    def "SystemEnvironmentPropertySource override on qualified YAML transactionAware agrees when #order initializes first (yamlExplicit=#yamlExplicit)"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        StandardEnvironment environment = new StandardEnvironment()
        Map<String, Object> yamlProps = [
                'dataSources.dataSource.url': "jdbc:h2:mem:sysEnvOverride_${key};DB_CLOSE_DELAY=-1"
        ]
        if (yamlExplicit) {
            yamlProps['dataSources.dataSource.transactionAware'] = true
        }
        environment.propertySources.addFirst(new MapPropertySource('application.yml', yamlProps))
        environment.propertySources.addFirst(new SystemEnvironmentPropertySource('testSysEnv', [
                'DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false'
        ]))
        context.environment = environment
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (consumerFirst) {
            context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])
        } else {
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])
            context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        }

        when:
        context.refresh()
        OptionalRuntimeOverrideConsumer consumer = context.getBean('consumer', OptionalRuntimeOverrideConsumer)

        then:
        produces(context.getBeanDefinition('dataSource')) == LazyConnectionDataSourceProxy
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == LazyConnectionDataSourceProxy
        consumer.transactionAwareDataSource == null
        consumer.lazyDataSource != null
        consumer.lazyDataSource.is(context.getBean('dataSource', DataSource))

        cleanup:
        context?.close()

        where:
        order       | yamlExplicit | key                | consumerFirst
        'consumer'  | true         | 'consumerExplicit' | true
        'hibernate' | true         | 'hibernateExplicit'| false
        'consumer'  | false        | 'consumerDefault'  | true
        'hibernate' | false        | 'hibernateDefault' | false
    }

    @Unroll
    def "named data source inherits default proxy and pool settings with explicit overrides when #order initializes first (#scenario)"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment(properties)
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (consumerFirst) {
            context.registerBeanDefinition('booksConsumer', new RootBeanDefinition(OptionalBooksConsumer))
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT, 'books'])
        } else {
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT, 'books'])
            context.registerBeanDefinition('booksConsumer', new RootBeanDefinition(OptionalBooksConsumer))
        }

        when:
        context.refresh()
        OptionalBooksConsumer consumer = context.getBean('booksConsumer', OptionalBooksConsumer)
        DataSource booksDataSource = context.getBean('dataSource_books', DataSource)
        String actualBooksUrl = booksDataSource.connection.withCloseable { it.metaData.URL }

        then:
        produces(context.getBeanDefinition('dataSource_books')) == expectedType
        context.getBeanDefinition('dataSource_books').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == expectedType
        expectedType.isInstance(booksDataSource)
        (consumer.transactionAwareBooks != null) == (expectedType == TransactionAwareDataSourceProxy)
        (consumer.lazyBooks != null) == (expectedType == LazyConnectionDataSourceProxy)
        (consumer.hikariBooks != null) == (expectedType == HikariDataSource)
        (consumer.driverManagerBooks != null) == (expectedType == DriverManagerDataSource)
        actualBooksUrl.toLowerCase(Locale.ROOT).contains(expectedDbToken.toLowerCase(Locale.ROOT))

        cleanup:
        context?.close()

        where:
        scenario                               | order       | consumerFirst | expectedDbToken          | expectedType                    | properties
        'inherits default transactionAware=false' | 'consumer'  | true          | 'booksInheritLazy_c'     | LazyConnectionDataSourceProxy   | ['dataSource.url': 'jdbc:h2:mem:defInheritLazy_c;DB_CLOSE_DELAY=-1', 'dataSource.transactionAware': false, 'dataSources.books.url': 'jdbc:h2:mem:booksInheritLazy_c;DB_CLOSE_DELAY=-1']
        'inherits default transactionAware=false' | 'hibernate' | false         | 'booksInheritLazy_h'     | LazyConnectionDataSourceProxy   | ['dataSource.url': 'jdbc:h2:mem:defInheritLazy_h;DB_CLOSE_DELAY=-1', 'dataSource.transactionAware': false, 'dataSources.books.url': 'jdbc:h2:mem:booksInheritLazy_h;DB_CLOSE_DELAY=-1']
        'inherits qualified default lazy-only' | 'consumer'  | true          | 'booksQualLazy_c'        | LazyConnectionDataSourceProxy   | ['dataSources.dataSource.url': 'jdbc:h2:mem:defQualLazy_c;DB_CLOSE_DELAY=-1', 'dataSources.dataSource.transactionAware': false, 'dataSources.books.url': 'jdbc:h2:mem:booksQualLazy_c;DB_CLOSE_DELAY=-1']
        'inherits qualified default lazy-only' | 'hibernate' | false         | 'booksQualLazy_h'        | LazyConnectionDataSourceProxy   | ['dataSources.dataSource.url': 'jdbc:h2:mem:defQualLazy_h;DB_CLOSE_DELAY=-1', 'dataSources.dataSource.transactionAware': false, 'dataSources.books.url': 'jdbc:h2:mem:booksQualLazy_h;DB_CLOSE_DELAY=-1']
        'explicit named transactionAware=true' | 'consumer'  | true          | 'booksTxOverride_c'      | TransactionAwareDataSourceProxy | ['dataSource.url': 'jdbc:h2:mem:defTxOverride_c;DB_CLOSE_DELAY=-1', 'dataSource.transactionAware': false, 'dataSources.books.url': 'jdbc:h2:mem:booksTxOverride_c;DB_CLOSE_DELAY=-1', 'dataSources.books.transactionAware': true]
        'explicit named transactionAware=true' | 'hibernate' | false         | 'booksTxOverride_h'      | TransactionAwareDataSourceProxy | ['dataSource.url': 'jdbc:h2:mem:defTxOverride_h;DB_CLOSE_DELAY=-1', 'dataSource.transactionAware': false, 'dataSources.books.url': 'jdbc:h2:mem:booksTxOverride_h;DB_CLOSE_DELAY=-1', 'dataSources.books.transactionAware': true]
        'inherits unproxied Hikari pool'       | 'consumer'  | true          | 'booksInheritHikari_c'   | HikariDataSource                | ['dataSource.url': 'jdbc:h2:mem:defInheritHikari_c;DB_CLOSE_DELAY=-1', 'dataSource.transactionAware': false, 'dataSource.lazy': false, 'dataSource.type': HikariDataSource.name, 'dataSources.books.url': 'jdbc:h2:mem:booksInheritHikari_c;DB_CLOSE_DELAY=-1']
        'inherits unproxied Hikari pool'       | 'hibernate' | false         | 'booksInheritHikari_h'   | HikariDataSource                | ['dataSource.url': 'jdbc:h2:mem:defInheritHikari_h;DB_CLOSE_DELAY=-1', 'dataSource.transactionAware': false, 'dataSource.lazy': false, 'dataSource.type': HikariDataSource.name, 'dataSources.books.url': 'jdbc:h2:mem:booksInheritHikari_h;DB_CLOSE_DELAY=-1']
        'named type overrides inherited Hikari'| 'consumer'  | true          | 'booksOverrideDm_c'      | DriverManagerDataSource         | ['dataSource.url': 'jdbc:h2:mem:defOverrideDm_c;DB_CLOSE_DELAY=-1', 'dataSource.transactionAware': false, 'dataSource.lazy': false, 'dataSource.type': HikariDataSource.name, 'dataSources.books.url': 'jdbc:h2:mem:booksOverrideDm_c;DB_CLOSE_DELAY=-1', 'dataSources.books.type': DriverManagerDataSource.name]
        'named type overrides inherited Hikari'| 'hibernate' | false         | 'booksOverrideDm_h'      | DriverManagerDataSource         | ['dataSource.url': 'jdbc:h2:mem:defOverrideDm_h;DB_CLOSE_DELAY=-1', 'dataSource.transactionAware': false, 'dataSource.lazy': false, 'dataSource.type': HikariDataSource.name, 'dataSources.books.url': 'jdbc:h2:mem:booksOverrideDm_h;DB_CLOSE_DELAY=-1', 'dataSources.books.type': DriverManagerDataSource.name]
    }

    @Unroll
    def "partial qualified environment override (#scenario) preserves configured dataSource.url in #order order"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        StandardEnvironment environment = new StandardEnvironment()
        String expectedDb = "mainPreserved_${key}"
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': "jdbc:h2:mem:${expectedDb};DB_CLOSE_DELAY=-1",
                'dataSource.transactionAware': baseTransactionAware
        ]))
        environment.propertySources.addFirst(new SystemEnvironmentPropertySource('testSysEnv', envOverrides))
        context.environment = environment
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (consumerFirst) {
            context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])
        } else {
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])
            context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        }

        when:
        context.refresh()
        OptionalRuntimeOverrideConsumer consumer = context.getBean('consumer', OptionalRuntimeOverrideConsumer)
        DataSource dataSource = context.getBean('dataSource', DataSource)
        String actualUrl = dataSource.connection.withCloseable { it.metaData.URL }

        then:
        produces(context.getBeanDefinition('dataSource')) == LazyConnectionDataSourceProxy
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == LazyConnectionDataSourceProxy
        consumer.transactionAwareDataSource == null
        consumer.lazyDataSource != null
        consumer.lazyDataSource.is(dataSource)
        actualUrl.toLowerCase(Locale.ROOT).contains(expectedDb.toLowerCase(Locale.ROOT))
        !actualUrl.toLowerCase(Locale.ROOT).contains('grailsdb')

        cleanup:
        context?.close()

        where:
        scenario                                           | order       | consumerFirst | key               | baseTransactionAware | envOverrides
        'DATASOURCES_DATASOURCE_PROPERTIES_MAXIMUMPOOLSIZE'| 'consumer'  | true          | 'poolProp_c'      | false                | ['DATASOURCES_DATASOURCE_PROPERTIES_MAXIMUMPOOLSIZE': '5']
        'DATASOURCES_DATASOURCE_PROPERTIES_MAXIMUMPOOLSIZE'| 'hibernate' | false         | 'poolProp_h'      | false                | ['DATASOURCES_DATASOURCE_PROPERTIES_MAXIMUMPOOLSIZE': '5']
        'DATASOURCES_DATASOURCE_TRANSACTIONAWARE=false'    | 'consumer'  | true          | 'txEnvSame_c'     | false                | ['DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false']
        'DATASOURCES_DATASOURCE_TRANSACTIONAWARE=false'    | 'hibernate' | false         | 'txEnvSame_h'     | false                | ['DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false']
        'DATASOURCES_DATASOURCE_TRANSACTIONAWARE overrides'| 'consumer'  | true          | 'txEnvOver_c'     | true                 | ['DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false']
        'DATASOURCES_DATASOURCE_TRANSACTIONAWARE overrides'| 'hibernate' | false         | 'txEnvOver_h'     | true                 | ['DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false']
        'DATASOURCES_DATASOURCE_BACKUP_URL prefix boundary'| 'consumer'  | true          | 'backupBound_c'   | false                | ['DATASOURCES_DATASOURCE_BACKUP_URL': 'jdbc:h2:mem:backupIgnored']
        'DATASOURCES_DATASOURCE_BACKUP_URL prefix boundary'| 'hibernate' | false         | 'backupBound_h'   | false                | ['DATASOURCES_DATASOURCE_BACKUP_URL': 'jdbc:h2:mem:backupIgnored']
    }

    @Unroll
    def "qualified parent map at dataSources.dataSource agrees between prediction, direct creation, and Hibernate when #order initializes first"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        StandardEnvironment environment = new StandardEnvironment()
        String expectedDb = "directParentMap_${order}"
        environment.propertySources.addFirst(new MapPropertySource('directParentMap', [
                'dataSources.dataSource': [
                        url: "jdbc:h2:mem:${expectedDb};DB_CLOSE_DELAY=-1",
                        transactionAware: false
                ]
        ]))
        context.environment = environment
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (consumerFirst) {
            context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])
        } else {
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])
            context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        }

        when:
        context.refresh()
        OptionalRuntimeOverrideConsumer consumer = context.getBean('consumer', OptionalRuntimeOverrideConsumer)
        DataSource dataSource = context.getBean('dataSource', DataSource)
        String actualUrl = dataSource.connection.withCloseable { it.metaData.URL }

        then:
        produces(context.getBeanDefinition('dataSource')) == LazyConnectionDataSourceProxy
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == LazyConnectionDataSourceProxy
        consumer.transactionAwareDataSource == null
        consumer.lazyDataSource != null
        consumer.lazyDataSource.is(dataSource)
        actualUrl.toLowerCase(Locale.ROOT).contains(expectedDb.toLowerCase(Locale.ROOT))

        cleanup:
        context?.close()

        where:
        order       | consumerFirst
        'consumer'  | true
        'hibernate' | false
    }

    @Unroll
    def "nested dataSources.books.dataSource proxy settings override default proxy inheritance when #order initializes first"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSource.url': "jdbc:h2:mem:nestedDefault_${order};DB_CLOSE_DELAY=-1",
                'dataSource.transactionAware': false,
                'dataSources.books.dataSource.url': "jdbc:h2:mem:nestedBooks_${order};DB_CLOSE_DELAY=-1",
                'dataSources.books.dataSource.transactionAware': true
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (consumerFirst) {
            context.registerBeanDefinition('booksConsumer', new RootBeanDefinition(OptionalBooksConsumer))
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT, 'books'])
        } else {
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT, 'books'])
            context.registerBeanDefinition('booksConsumer', new RootBeanDefinition(OptionalBooksConsumer))
        }

        when:
        context.refresh()
        OptionalBooksConsumer consumer = context.getBean('booksConsumer', OptionalBooksConsumer)
        DataSource booksDataSource = context.getBean('dataSource_books', DataSource)
        String actualBooksUrl = booksDataSource.connection.withCloseable { it.metaData.URL }

        then:
        produces(context.getBeanDefinition('dataSource_books')) == TransactionAwareDataSourceProxy
        context.getBeanDefinition('dataSource_books').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == TransactionAwareDataSourceProxy
        consumer.transactionAwareBooks != null
        consumer.transactionAwareBooks.is(booksDataSource)
        consumer.lazyBooks == null
        actualBooksUrl.toLowerCase(Locale.ROOT).contains("nestedbooks_${order}".toLowerCase(Locale.ROOT))

        cleanup:
        context?.close()

        where:
        order       | consumerFirst
        'consumer'  | true
        'hibernate' | false
    }

    @Unroll
    def "mixed flat books URL and nested dataSources.books.dataSource proxy setting agree in #order initialization order"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSource.url': "jdbc:h2:mem:mixedDefault_${order};DB_CLOSE_DELAY=-1",
                'dataSource.transactionAware': false,
                'dataSources.books.url': "jdbc:h2:mem:mixedFlatBooks_${order};DB_CLOSE_DELAY=-1",
                'dataSources.books.dataSource.transactionAware': true
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (consumerFirst) {
            context.registerBeanDefinition('booksConsumer', new RootBeanDefinition(OptionalBooksConsumer))
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT, 'books'])
        } else {
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT, 'books'])
            context.registerBeanDefinition('booksConsumer', new RootBeanDefinition(OptionalBooksConsumer))
        }

        when:
        context.refresh()
        OptionalBooksConsumer consumer = context.getBean('booksConsumer', OptionalBooksConsumer)
        DataSource booksDataSource = context.getBean('dataSource_books', DataSource)
        String actualBooksUrl = booksDataSource.connection.withCloseable { it.metaData.URL }

        then:
        produces(context.getBeanDefinition('dataSource_books')) == TransactionAwareDataSourceProxy
        context.getBeanDefinition('dataSource_books').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == TransactionAwareDataSourceProxy
        consumer.transactionAwareBooks != null
        consumer.transactionAwareBooks.is(booksDataSource)
        actualBooksUrl.toLowerCase(Locale.ROOT).contains("mixedflatbooks_${order}".toLowerCase(Locale.ROOT))
        !actualBooksUrl.toLowerCase(Locale.ROOT).contains('grailsdb')

        cleanup:
        context?.close()

        where:
        order       | consumerFirst
        'consumer'  | true
        'hibernate' | false
    }

    @Unroll
    def "higher-priority direct parent map overrides lower-priority flattened keys in #order order"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        StandardEnvironment environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('devFlattened', [
                'dataSources.dataSource.url': "jdbc:h2:mem:devLower_${order};DB_CLOSE_DELAY=-1",
                'dataSources.dataSource.transactionAware': true
        ]))
        environment.propertySources.addFirst(new MapPropertySource('prodDirectMap', [
                'dataSources.dataSource': [
                        url: "jdbc:h2:mem:prodHigher_${order};DB_CLOSE_DELAY=-1",
                        transactionAware: false
                ]
        ]))
        context.environment = environment
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (consumerFirst) {
            context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])
        } else {
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])
            context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        }

        when:
        context.refresh()
        OptionalRuntimeOverrideConsumer consumer = context.getBean('consumer', OptionalRuntimeOverrideConsumer)
        DataSource dataSource = context.getBean('dataSource', DataSource)
        String actualUrl = dataSource.connection.withCloseable { it.metaData.URL }

        then:
        produces(context.getBeanDefinition('dataSource')) == LazyConnectionDataSourceProxy
        consumer.transactionAwareDataSource == null
        consumer.lazyDataSource != null
        consumer.lazyDataSource.is(dataSource)
        actualUrl.toLowerCase(Locale.ROOT).contains("prodhigher_${order}".toLowerCase(Locale.ROOT))

        cleanup:
        context?.close()

        where:
        order       | consumerFirst
        'consumer'  | true
        'hibernate' | false
    }

    def "registrar-created named data source with a different URL does not inherit default credentials"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSource.url': 'jdbc:h2:mem:regCredMain;DB_CLOSE_DELAY=-1',
                'dataSource.username': 'mainuser',
                'dataSource.password': 'mainpass',
                'dataSources.books.url': 'jdbc:h2:mem:regCredBooks;DB_CLOSE_DELAY=-1',
                'dataSources.books.pooled': false,
                'dataSources.books.lazy': false,
                'dataSources.books.transactionAware': false
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        context.registerBeanDefinition('booksConsumer', new RootBeanDefinition(OptionalBooksConsumer))
        registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT, 'books'])

        when:
        context.refresh()
        OptionalBooksConsumer consumer = context.getBean('booksConsumer', OptionalBooksConsumer)
        DataSource booksDataSource = context.getBean('dataSource_books', DataSource)
        String actualUser = booksDataSource.connection.withCloseable { it.metaData.userName }

        then:
        produces(context.getBeanDefinition('dataSource_books')) == DriverManagerDataSource
        consumer.driverManagerBooks != null
        consumer.driverManagerBooks.is(booksDataSource)
        actualUser?.toUpperCase(Locale.ROOT) != 'MAINUSER'

        cleanup:
        context?.close()
    }

    def "Hibernate-first initialization does not leak default credentials to a named data source with a different URL"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSource.url': 'jdbc:h2:mem:hibCredMain;DB_CLOSE_DELAY=-1',
                'dataSource.username': 'mainuser',
                'dataSource.password': 'mainpass',
                'dataSources.books.url': 'jdbc:h2:mem:hibCredBooks;DB_CLOSE_DELAY=-1',
                'dataSources.books.pooled': false,
                'dataSources.books.lazy': false,
                'dataSources.books.transactionAware': false
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT, 'books'])
        context.registerBeanDefinition('booksConsumer', new RootBeanDefinition(OptionalBooksConsumer))

        when:
        context.refresh()
        OptionalBooksConsumer consumer = context.getBean('booksConsumer', OptionalBooksConsumer)
        DataSource booksDataSource = context.getBean('dataSource_books', DataSource)
        String actualUser = booksDataSource.connection.withCloseable { it.metaData.userName }

        then:
        produces(context.getBeanDefinition('dataSource_books')) == DriverManagerDataSource
        consumer.driverManagerBooks != null
        consumer.driverManagerBooks.is(booksDataSource)
        actualUser?.toUpperCase(Locale.ROOT) != 'MAINUSER'

        cleanup:
        context?.close()
    }

    @Unroll
    def "qualified destination switching between dataSource and dataSources.dataSource predicts #expectedType (#scenario)"() {
        given:
        def registry = new DefaultListableBeanFactory()
        registry.registerSingleton('environment', standardEnvironment(props))
        def registrar = new HibernateDatastoreConnectionSourcesRegistrar([ConnectionSource.DEFAULT])

        when:
        registrar.postProcessBeanDefinitionRegistry(registry)
        def definition = registry.getBeanDefinition('dataSource')

        then:
        produces(definition) == expectedType
        definition.getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == expectedType

        where:
        scenario                                         | props                                                                                                                                                                                    || expectedType
        'qualified JDBC URL supersedes base jndiName'    | ['dataSource.jndiName': 'java:comp/env/jdbc/legacy', 'dataSources.dataSource.url': 'jdbc:h2:mem:qualJdbc', 'dataSources.dataSource.transactionAware': false, 'dataSources.dataSource.lazy': false, 'dataSources.dataSource.type': HikariDataSource.name] || HikariDataSource
        'qualified jndiName supersedes base JDBC URL'    | ['dataSource.url': 'jdbc:h2:mem:baseJdbc', 'dataSource.transactionAware': false, 'dataSource.lazy': false, 'dataSource.type': HikariDataSource.name, 'dataSources.dataSource.jndiName': 'java:comp/env/jdbc/qual']                                      || DataSource
    }

    @Unroll
    def "higher-priority nested map and root dataSources map agree across prediction, direct creation, and Hibernate when #order initializes first (#scenario)"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        StandardEnvironment environment = new StandardEnvironment()
        configureEnv(environment, order)
        context.environment = environment
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (consumerFirst) {
            context.registerBeanDefinition('booksConsumer', new RootBeanDefinition(OptionalBooksConsumer))
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT, 'books'])
        } else {
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT, 'books'])
            context.registerBeanDefinition('booksConsumer', new RootBeanDefinition(OptionalBooksConsumer))
        }

        when:
        context.refresh()
        OptionalBooksConsumer consumer = context.getBean('booksConsumer', OptionalBooksConsumer)
        DataSource booksDataSource = context.getBean('dataSource_books', DataSource)
        String actualUrl = booksDataSource.connection.withCloseable { it.metaData.URL }

        then:
        produces(context.getBeanDefinition('dataSource_books')) == LazyConnectionDataSourceProxy
        context.getBeanDefinition('dataSource_books').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == LazyConnectionDataSourceProxy
        consumer.transactionAwareBooks == null
        consumer.lazyBooks != null
        consumer.lazyBooks.is(booksDataSource)
        actualUrl.toLowerCase(Locale.ROOT).contains("${expectedDbPrefix}_${order}".toLowerCase(Locale.ROOT))

        cleanup:
        context?.close()

        where:
        scenario                              | order       | consumerFirst | expectedDbPrefix | configureEnv
        'nested map beats named parent map'   | 'consumer'  | true          | 'highNestedMap'  | { StandardEnvironment e, String o ->
            e.propertySources.addFirst(new MapPropertySource('low', ['dataSource.url': "jdbc:h2:mem:defNest_${o};DB_CLOSE_DELAY=-1", 'dataSources.books': [dataSource: [url: "jdbc:h2:mem:lowNestedMap_${o};DB_CLOSE_DELAY=-1", transactionAware: true]]]))
            e.propertySources.addFirst(new MapPropertySource('high', ['dataSources.books.dataSource': [url: "jdbc:h2:mem:highNestedMap_${o};DB_CLOSE_DELAY=-1", transactionAware: false]]))
        }
        'nested map beats named parent map'   | 'hibernate' | false         | 'highNestedMap'  | { StandardEnvironment e, String o ->
            e.propertySources.addFirst(new MapPropertySource('low', ['dataSource.url': "jdbc:h2:mem:defNest_${o};DB_CLOSE_DELAY=-1", 'dataSources.books': [dataSource: [url: "jdbc:h2:mem:lowNestedMap_${o};DB_CLOSE_DELAY=-1", transactionAware: true]]]))
            e.propertySources.addFirst(new MapPropertySource('high', ['dataSources.books.dataSource': [url: "jdbc:h2:mem:highNestedMap_${o};DB_CLOSE_DELAY=-1", transactionAware: false]]))
        }
        'root dataSources map'                | 'consumer'  | true          | 'rootDsBooks'    | { StandardEnvironment e, String o ->
            e.propertySources.addFirst(new MapPropertySource('root', ['dataSource.url': "jdbc:h2:mem:defRoot_${o};DB_CLOSE_DELAY=-1", 'dataSources': [books: [url: "jdbc:h2:mem:rootDsBooks_${o};DB_CLOSE_DELAY=-1", transactionAware: false]]]))
        }
        'root dataSources map'                | 'hibernate' | false         | 'rootDsBooks'    | { StandardEnvironment e, String o ->
            e.propertySources.addFirst(new MapPropertySource('root', ['dataSource.url': "jdbc:h2:mem:defRoot_${o};DB_CLOSE_DELAY=-1", 'dataSources': [books: [url: "jdbc:h2:mem:rootDsBooks_${o};DB_CLOSE_DELAY=-1", transactionAware: false]]]))
        }
    }

    @Unroll
    def "DATASOURCES_DATASOURCE_PROPERTIES_MAXIMUMPOOLSIZE applies to HikariDataSource while preserving dataSource.url when #order initializes first"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        StandardEnvironment environment = new StandardEnvironment()
        String expectedDb = "hikariEnvPool_${order}"
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': "jdbc:h2:mem:${expectedDb};DB_CLOSE_DELAY=-1",
                'dataSource.type': HikariDataSource.name,
                'dataSource.transactionAware': false
        ]))
        environment.propertySources.addFirst(new SystemEnvironmentPropertySource('testSysEnv', [
                'DATASOURCES_DATASOURCE_PROPERTIES_MAXIMUMPOOLSIZE': '5'
        ]))
        context.environment = environment
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        if (consumerFirst) {
            context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])
        } else {
            registerDatastoreInfrastructure(context, [ConnectionSource.DEFAULT])
            context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        }

        when:
        context.refresh()
        OptionalRuntimeOverrideConsumer consumer = context.getBean('consumer', OptionalRuntimeOverrideConsumer)
        DataSource dataSource = context.getBean('dataSource', DataSource)
        DataSource unwrapped = dataSource instanceof LazyConnectionDataSourceProxy ? ((LazyConnectionDataSourceProxy) dataSource).targetDataSource : dataSource
        String actualUrl = dataSource.connection.withCloseable { it.metaData.URL }

        then:
        produces(context.getBeanDefinition('dataSource')) == LazyConnectionDataSourceProxy
        consumer.transactionAwareDataSource == null
        consumer.lazyDataSource.is(dataSource)
        unwrapped instanceof HikariDataSource
        ((HikariDataSource) unwrapped).maximumPoolSize == 5
        actualUrl.toLowerCase(Locale.ROOT).contains(expectedDb.toLowerCase(Locale.ROOT))
        !actualUrl.toLowerCase(Locale.ROOT).contains('grailsdb')

        cleanup:
        context?.close()

        where:
        order       | consumerFirst
        'consumer'  | true
        'hibernate' | false
    }

    @Unroll
    def "AOT runtime refresh does not overwrite a runtime #overrideKind on dataSource installed after initialize"() {
        given:
        GenericApplicationContext buildContext = new GenericApplicationContext()
        buildContext.environment = standardEnvironment([
                'dataSource.url': "jdbc:h2:mem:aotRuntimeGuardBuild_${key};DB_CLOSE_DELAY=-1"
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(buildContext)
        registerDatastoreInfrastructure(buildContext, [ConnectionSource.DEFAULT], true)

        InMemoryGeneratedFiles generatedFiles = new InMemoryGeneratedFiles()
        DefaultGenerationContext generationContext = new DefaultGenerationContext(
                new ClassNameGenerator(ClassName.get('org.grails.orm.hibernate.support', "AotRuntimeGuard_${key}")),
                generatedFiles)
        ClassName initializerClass = new ApplicationContextAotGenerator()
                .processAheadOfTime(buildContext, generationContext)
        generationContext.writeGeneratedContent()
        ClassLoader compiled = compileGeneratedSources(generatedFiles, "aot-runtime-guard-${key}")
        ApplicationContextInitializer<GenericApplicationContext> initializer =
                compiled.loadClass(initializerClass.canonicalName()).getDeclaredConstructor().newInstance()
        buildContext.close()

        and: 'a runtime context where a user replaces or overrides the dataSource definition after initialize'
        GenericApplicationContext runtimeContext = new GenericApplicationContext()
        runtimeContext.classLoader = compiled
        runtimeContext.environment = standardEnvironment([
                'dataSource.url': "jdbc:h2:mem:aotRuntimeGuardRun_${key};DB_CLOSE_DELAY=-1",
                'dataSource.transactionAware': false
        ])
        initializer.initialize(runtimeContext)
        applyOverride(runtimeContext)
        runtimeContext.addBeanFactoryPostProcessor({ bf ->
            for (String name : bf.beanDefinitionNames) {
                if (name.startsWith('dataSource') || name == 'hibernateDatastore') {
                    bf.getBeanDefinition(name).lazyInit = true
                }
            }
        })

        when:
        runtimeContext.refresh()

        then:
        produces(runtimeContext.getBeanDefinition('dataSource')) == expectedType
        runtimeContext.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == expectedAttribute
        runtimeContext.getBeanNamesForType(expectedType) as List == ['dataSource']

        cleanup:
        runtimeContext?.close()

        where:
        overrideKind                      | key            | expectedType                  | expectedAttribute             | applyOverride
        'explicit metadata override'      | 'meta'         | DriverManagerDataSource       | DriverManagerDataSource       | { GenericApplicationContext ctx ->
            RootBeanDefinition dsDef = (RootBeanDefinition) ctx.getBeanDefinition('dataSource')
            dsDef.setTargetType(ResolvableType.forClassWithGenerics(InstanceFactoryBean, DriverManagerDataSource))
            dsDef.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, DriverManagerDataSource)
        }
        'targetType-only override'        | 'targetOnly'   | DriverManagerDataSource       | null                          | { GenericApplicationContext ctx ->
            RootBeanDefinition dsDef = (RootBeanDefinition) ctx.getBeanDefinition('dataSource')
            dsDef.setTargetType(ResolvableType.forClassWithGenerics(InstanceFactoryBean, DriverManagerDataSource))
        }
        'attribute-only build-time pin'   | 'attrPin'      | TransactionAwareDataSourceProxy | TransactionAwareDataSourceProxy | { GenericApplicationContext ctx ->
            RootBeanDefinition dsDef = (RootBeanDefinition) ctx.getBeanDefinition('dataSource')
            dsDef.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, TransactionAwareDataSourceProxy)
        }
        'ResolvableType attribute override' | 'resolvableAttr' | DriverManagerDataSource       | ResolvableType.forClass(DriverManagerDataSource) | { GenericApplicationContext ctx ->
            RootBeanDefinition dsDef = (RootBeanDefinition) ctx.getBeanDefinition('dataSource')
            dsDef.setTargetType(ResolvableType.forClassWithGenerics(InstanceFactoryBean, DriverManagerDataSource))
            dsDef.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, ResolvableType.forClass(DriverManagerDataSource))
        }
        'bean definition replacement'     | 'replace'      | DriverManagerDataSource       | DriverManagerDataSource       | { GenericApplicationContext ctx ->
            RootBeanDefinition replacement = new RootBeanDefinition(InstanceFactoryBean)
            replacement.setTargetType(ResolvableType.forClassWithGenerics(InstanceFactoryBean, DriverManagerDataSource))
            replacement.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, DriverManagerDataSource)
            replacement.setInstanceSupplier({ new InstanceFactoryBean(new DriverManagerDataSource('jdbc:h2:mem:replaced'), DriverManagerDataSource) })
            ctx.registerBeanDefinition('dataSource', replacement)
        }
        'same-type definition replacement' | 'sameReplace' | TransactionAwareDataSourceProxy | null                        | { GenericApplicationContext ctx ->
            RootBeanDefinition replacement = new RootBeanDefinition(InstanceFactoryBean)
            replacement.setTargetType(ResolvableType.forClassWithGenerics(InstanceFactoryBean, TransactionAwareDataSourceProxy))
            replacement.setInstanceSupplier({ new InstanceFactoryBean(new TransactionAwareDataSourceProxy(new DriverManagerDataSource('jdbc:h2:mem:replacedSame')), TransactionAwareDataSourceProxy) })
            ctx.registerBeanDefinition('dataSource', replacement)
        }
    }

    @Unroll
    def "AOT runtime refresh falls back to DataSource when application replaces factory supplier (#scenario) after initialize"() {
        given:
        GenericApplicationContext buildContext = new GenericApplicationContext()
        buildContext.environment = standardEnvironment([
                'dataSource.url': "jdbc:h2:mem:aotFactoryReplaceBuild_${key};DB_CLOSE_DELAY=-1",
                'dataSource.pooled': false
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(buildContext)
        buildContext.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        registerDatastoreInfrastructure(buildContext, [ConnectionSource.DEFAULT])

        InMemoryGeneratedFiles generatedFiles = new InMemoryGeneratedFiles()
        DefaultGenerationContext generationContext = new DefaultGenerationContext(
                new ClassNameGenerator(ClassName.get('org.grails.orm.hibernate.support', "AotFactoryReplace_${key}")),
                generatedFiles)
        ClassName initializerClass = new ApplicationContextAotGenerator()
                .processAheadOfTime(buildContext, generationContext)
        generationContext.writeGeneratedContent()
        ClassLoader compiled = compileGeneratedSources(generatedFiles, "aot-factory-replace-${key}")
        ApplicationContextInitializer<GenericApplicationContext> initializer =
                compiled.loadClass(initializerClass.canonicalName()).getDeclaredConstructor().newInstance()
        buildContext.close()

        and: 'a runtime context with the compiled initializer and an application-supplied factory replacement'
        GenericApplicationContext runtimeContext = new GenericApplicationContext()
        runtimeContext.classLoader = compiled
        runtimeContext.environment = standardEnvironment([
                'dataSource.url': "jdbc:h2:mem:aotFactoryReplaceRun_${key};DB_CLOSE_DELAY=-1",
                'dataSource.pooled': false
        ])
        initializer.initialize(runtimeContext)
        mutateFactory(runtimeContext)

        when:
        runtimeContext.refresh()
        OptionalRuntimeOverrideConsumer consumer = runtimeContext.getBean('consumer', OptionalRuntimeOverrideConsumer)
        DataSource dataSource = runtimeContext.getBean('dataSource', DataSource)

        then:
        produces(runtimeContext.getBeanDefinition('dataSource')) == expectedProductType
        runtimeContext.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == expectedProductType
        expectedRuntimeType.isInstance(dataSource)
        expectProxyInjected ? consumer.transactionAwareDataSource.is(dataSource) : consumer.transactionAwareDataSource == null

        cleanup:
        runtimeContext?.close()

        where:
        scenario                               | key            | expectedProductType             | expectedRuntimeType             | expectProxyInjected | mutateFactory
        'replacement RootBeanDefinition'       | 'replaceDef'   | DataSource                      | DriverManagerDataSource         | false               | { GenericApplicationContext ctx ->
            RootBeanDefinition replacement = new RootBeanDefinition(CachedDataSourceConnectionSourceFactory)
            replacement.setInstanceSupplier({ new UnwrappingCachedDataSourceConnectionSourceFactory() })
            ctx.registerBeanDefinition('dataSourceConnectionSourceFactory', replacement)
        }
        'mutated supplier on generated def'    | 'mutateSup'    | DataSource                      | DriverManagerDataSource         | false               | { GenericApplicationContext ctx ->
            RootBeanDefinition existing = (RootBeanDefinition) ctx.getBeanDefinition('dataSourceConnectionSourceFactory')
            existing.setInstanceSupplier({ new UnwrappingCachedDataSourceConnectionSourceFactory() })
        }
        'unmodified generated standard factory'| 'unmodified'   | TransactionAwareDataSourceProxy | TransactionAwareDataSourceProxy | true                | { GenericApplicationContext ctx ->
            // Leave the generated standard factory unmodified
        }
    }

    def "user @Bean factory with explicit product-type metadata supports eager required concrete proxy injection"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSource.url': 'jdbc:h2:mem:beanExplicitMetadata;DB_CLOSE_DELAY=-1'
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        context.registerBeanDefinition('requiredProxyConsumer', new RootBeanDefinition(RequiredTransactionAwareConsumer))
        context.registerBeanDefinition('factoryConfig', new RootBeanDefinition(CachedFactoryBeanConfig))
        def connectionSourceFactoryDef = new RootBeanDefinition(HibernateConnectionSourceFactory)
        connectionSourceFactoryDef.constructorArgumentValues.addIndexedArgumentValue(0, new Class[0])
        connectionSourceFactoryDef.propertyValues.add('dataSourceConnectionSourceFactory', new RuntimeBeanReference('dataSourceConnectionSourceFactory'))
        context.registerBeanDefinition('hibernateConnectionSourceFactory', connectionSourceFactoryDef)
        context.registerBeanDefinition('grailsDatastoreEventPublisher', new RootBeanDefinition(DefaultApplicationEventPublisher))
        def datastoreDef = new RootBeanDefinition(HibernateDatastore)
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(0, new RuntimeBeanReference('environment'))
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(1, new RuntimeBeanReference('hibernateConnectionSourceFactory'))
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(2, new RuntimeBeanReference('grailsDatastoreEventPublisher'))
        context.registerBeanDefinition('hibernateDatastore', datastoreDef)
        def registrarDef = new RootBeanDefinition(HibernateDatastoreConnectionSourcesRegistrar)
        registrarDef.constructorArgumentValues.addIndexedArgumentValue(0, [ConnectionSource.DEFAULT])
        context.registerBeanDefinition('hibernateDatastoreConnectionSourcesRegistrar', registrarDef)
        context.addBeanFactoryPostProcessor({ bf ->
            RootBeanDefinition dsDef = (RootBeanDefinition) bf.getBeanDefinition('dataSource')
            dsDef.setTargetType(ResolvableType.forClassWithGenerics(InstanceFactoryBean, TransactionAwareDataSourceProxy))
            dsDef.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, TransactionAwareDataSourceProxy)
        })

        when:
        context.refresh()
        RequiredTransactionAwareConsumer consumer = context.getBean('requiredProxyConsumer', RequiredTransactionAwareConsumer)

        then:
        produces(context.getBeanDefinition('dataSource')) == TransactionAwareDataSourceProxy
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == TransactionAwareDataSourceProxy
        consumer.transactionAwareDataSource.is(context.getBean('dataSource', DataSource))

        cleanup:
        context?.close()
    }

    @Unroll
    def "user @Bean factory method (#scenario) keeps conservative DataSource metadata without BeanNotOfRequiredTypeException"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSource.url': "jdbc:h2:mem:polyFactory_${key};DB_CLOSE_DELAY=-1",
                'dataSource.pooled': false
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        context.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        context.registerBeanDefinition('factoryConfig', new RootBeanDefinition(configClass))
        def connectionSourceFactoryDef = new RootBeanDefinition(HibernateConnectionSourceFactory)
        connectionSourceFactoryDef.constructorArgumentValues.addIndexedArgumentValue(0, new Class[0])
        connectionSourceFactoryDef.propertyValues.add('dataSourceConnectionSourceFactory', new RuntimeBeanReference('dataSourceConnectionSourceFactory'))
        context.registerBeanDefinition('hibernateConnectionSourceFactory', connectionSourceFactoryDef)
        context.registerBeanDefinition('grailsDatastoreEventPublisher', new RootBeanDefinition(DefaultApplicationEventPublisher))
        def datastoreDef = new RootBeanDefinition(HibernateDatastore)
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(0, new RuntimeBeanReference('environment'))
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(1, new RuntimeBeanReference('hibernateConnectionSourceFactory'))
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(2, new RuntimeBeanReference('grailsDatastoreEventPublisher'))
        context.registerBeanDefinition('hibernateDatastore', datastoreDef)
        def registrarDef = new RootBeanDefinition(HibernateDatastoreConnectionSourcesRegistrar)
        registrarDef.constructorArgumentValues.addIndexedArgumentValue(0, [ConnectionSource.DEFAULT])
        context.registerBeanDefinition('hibernateDatastoreConnectionSourcesRegistrar', registrarDef)

        when:
        context.refresh()
        OptionalRuntimeOverrideConsumer consumer = context.getBean('consumer', OptionalRuntimeOverrideConsumer)
        DataSource dataSource = context.getBean('dataSource', DataSource)

        then:
        produces(context.getBeanDefinition('dataSource')) == DataSource
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == DataSource
        expectedRuntimeType.isInstance(dataSource)
        consumer.transactionAwareDataSource == null

        cleanup:
        context?.close()

        where:
        scenario                                                | key               | configClass                                    || expectedRuntimeType
        'base-typed returning DataSourceConnectionSourceFactory'| 'baseStd'         | BaseFactoryBeanConfig                          || TransactionAwareDataSourceProxy
        'base-typed returning CachedDataSourceConnectionSourceFactory' | 'baseCached' | BaseTypedCachedFactoryBeanConfig               || TransactionAwareDataSourceProxy
        'CompileStatic base-typed returning standard factory'   | 'staticBaseStd'   | CompileStaticBaseFactoryBeanConfig             || TransactionAwareDataSourceProxy
        'CGLIB proxied @Configuration returning standard factory' | 'cglibStd'      | ProxiedBaseFactoryBeanConfig                   || TransactionAwareDataSourceProxy
        'base-typed returning unwrapping subclass'              | 'baseUnwrap'      | BaseTypedUnwrappingFactoryBeanConfig           || DriverManagerDataSource
        'CompileStatic base-typed returning unwrapping subclass'| 'staticUnwrap'    | CompileStaticBaseUnwrappingFactoryBeanConfig   || DriverManagerDataSource
        'cached-typed returning unwrapping subclass'            | 'cachedUnwrap'    | CachedTypedUnwrappingFactoryBeanConfig         || DriverManagerDataSource
        'base-typed returning anonymous unwrapping subclass'    | 'anonUnwrap'      | BaseTypedAnonymousUnwrappingFactoryBeanConfig  || DriverManagerDataSource
        'base-typed delegating to helper method'                | 'helperUnwrap'    | BaseTypedHelperDelegatingFactoryBeanConfig     || DriverManagerDataSource
        'subclass covariantly overriding parent standard @Bean' | 'covariantUnwrap' | CovariantOverrideUnwrappingFactoryBeanConfig   || DriverManagerDataSource
    }

    def "instance supplier factory definition stays conservative and uninvoked during prediction"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSource.url': 'jdbc:h2:mem:instanceSupplierFactory;DB_CLOSE_DELAY=-1',
                'dataSource.pooled': false
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        boolean supplierInvoked = false
        def factoryDef = new RootBeanDefinition(DataSourceConnectionSourceFactory, {
            supplierInvoked = true
            new UnwrappingDataSourceConnectionSourceFactory()
        })
        factoryDef.lazyInit = true
        context.registerBeanDefinition('dataSourceConnectionSourceFactory', factoryDef)
        def registrarDef = new RootBeanDefinition(HibernateDatastoreConnectionSourcesRegistrar)
        registrarDef.constructorArgumentValues.addIndexedArgumentValue(0, [ConnectionSource.DEFAULT])
        context.registerBeanDefinition('hibernateDatastoreConnectionSourcesRegistrar', registrarDef)
        context.addBeanFactoryPostProcessor({ bf ->
            bf.getBeanDefinition('dataSource').lazyInit = true
        })

        when:
        context.refresh()

        then:
        produces(context.getBeanDefinition('dataSource')) == DataSource
        context.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == DataSource
        context.getBeanNamesForType(TransactionAwareDataSourceProxy).length == 0
        context.getBeanNamesForType(DataSource) as List == ['dataSource']
        !supplierInvoked

        when:
        DataSource dataSource = context.getBean('dataSource', DataSource)

        then:
        supplierInvoked
        dataSource instanceof DriverManagerDataSource

        cleanup:
        context?.close()
    }

    def "AOT generation preserves conservative DataSource product type for a base-typed @Bean returning an unwrapping subclass"() {
        given:
        GenericApplicationContext buildContext = new GenericApplicationContext()
        buildContext.environment = standardEnvironment([
                'dataSource.url': 'jdbc:h2:mem:aotPolyBuild;DB_CLOSE_DELAY=-1',
                'dataSource.pooled': false
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(buildContext)
        buildContext.registerBeanDefinition('consumer', new RootBeanDefinition(OptionalRuntimeOverrideConsumer))
        buildContext.registerBeanDefinition('factoryConfig', new RootBeanDefinition(BaseTypedUnwrappingFactoryBeanConfig))
        def connectionSourceFactoryDef = new RootBeanDefinition(HibernateConnectionSourceFactory)
        connectionSourceFactoryDef.constructorArgumentValues.addIndexedArgumentValue(0, new Class[0])
        connectionSourceFactoryDef.propertyValues.add('dataSourceConnectionSourceFactory', new RuntimeBeanReference('dataSourceConnectionSourceFactory'))
        buildContext.registerBeanDefinition('hibernateConnectionSourceFactory', connectionSourceFactoryDef)
        buildContext.registerBeanDefinition('grailsDatastoreEventPublisher', new RootBeanDefinition(DefaultApplicationEventPublisher))
        def datastoreDef = new RootBeanDefinition(HibernateDatastore)
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(0, new RuntimeBeanReference('environment'))
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(1, new RuntimeBeanReference('hibernateConnectionSourceFactory'))
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(2, new RuntimeBeanReference('grailsDatastoreEventPublisher'))
        buildContext.registerBeanDefinition('hibernateDatastore', datastoreDef)
        def registrarDef = new RootBeanDefinition(HibernateDatastoreConnectionSourcesRegistrar)
        registrarDef.constructorArgumentValues.addIndexedArgumentValue(0, [ConnectionSource.DEFAULT])
        buildContext.registerBeanDefinition('hibernateDatastoreConnectionSourcesRegistrar', registrarDef)

        when:
        InMemoryGeneratedFiles generatedFiles = new InMemoryGeneratedFiles()
        DefaultGenerationContext generationContext = new DefaultGenerationContext(
                new ClassNameGenerator(ClassName.get(getClass())), generatedFiles)
        ClassName initializerClass = new ApplicationContextAotGenerator()
                .processAheadOfTime(buildContext, generationContext)
        generationContext.writeGeneratedContent()
        ClassLoader compiled = compileGeneratedSources(generatedFiles, 'aot-poly-unwrapping')
        ApplicationContextInitializer<GenericApplicationContext> initializer =
                compiled.loadClass(initializerClass.canonicalName()).getDeclaredConstructor().newInstance()

        GenericApplicationContext runtimeContext = new GenericApplicationContext()
        runtimeContext.classLoader = compiled
        runtimeContext.environment = standardEnvironment([
                'dataSource.url': 'jdbc:h2:mem:aotPolyRuntime;DB_CLOSE_DELAY=-1',
                'dataSource.pooled': false
        ])
        initializer.initialize(runtimeContext)
        runtimeContext.refresh()
        OptionalRuntimeOverrideConsumer consumer = runtimeContext.getBean('consumer', OptionalRuntimeOverrideConsumer)
        DataSource dataSource = runtimeContext.getBean('dataSource', DataSource)

        then:
        produces(runtimeContext.getBeanDefinition('dataSource')) == DataSource
        consumer.transactionAwareDataSource == null
        dataSource instanceof DriverManagerDataSource

        cleanup:
        runtimeContext?.close()
        buildContext?.close()
    }

    def "polymorphic base-typed @Bean factory method is not invoked during unrelated type lookups"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = standardEnvironment([
                'dataSource.url': 'jdbc:h2:mem:polyLazyLookup;DB_CLOSE_DELAY=-1',
                'dataSource.pooled': false
        ])
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        TrackingUnwrappingFactoryBeanConfig.invoked = false
        context.registerBeanDefinition('trackingConfig', new RootBeanDefinition(TrackingUnwrappingFactoryBeanConfig))
        def registrarDef = new RootBeanDefinition(HibernateDatastoreConnectionSourcesRegistrar)
        registrarDef.constructorArgumentValues.addIndexedArgumentValue(0, [ConnectionSource.DEFAULT])
        context.registerBeanDefinition('hibernateDatastoreConnectionSourcesRegistrar', registrarDef)
        context.addBeanFactoryPostProcessor({ bf ->
            bf.getBeanDefinition('dataSourceConnectionSourceFactory').lazyInit = true
            bf.getBeanDefinition('dataSource').lazyInit = true
        })

        when:
        context.refresh()

        then:
        context.getBeanNamesForType(CharSequence).length == 0
        context.getBeanNamesForType(TransactionAwareDataSourceProxy).length == 0
        context.getBeanNamesForType(DataSource) as List == ['dataSource']
        !TrackingUnwrappingFactoryBeanConfig.invoked

        cleanup:
        context?.close()
    }

    void "HibernateDatastore named data source inherits default HikariCP URL, driver, pool, and H2 mode settings"() {
        given:
        StandardEnvironment readOnlyEnv = new StandardEnvironment()
        readOnlyEnv.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:hibHikariInheritMain;DB_CLOSE_DELAY=-1',
                'dataSource.driverClassName': 'org.h2.Driver',
                'dataSource.type': HikariDataSource.name,
                'dataSource.properties.maximumPoolSize': 3,
                'dataSource.properties.connectionTimeout': 1250,
                'dataSource.properties.dataSourceProperties.MODE': 'PostgreSQL',
                'dataSources.books.readOnly': true
        ]))

        StandardEnvironment explicitUrlEnv = new StandardEnvironment()
        explicitUrlEnv.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:hibHikariExplicitMain;DB_CLOSE_DELAY=-1',
                'dataSource.driverClassName': 'org.h2.Driver',
                'dataSource.type': HikariDataSource.name,
                'dataSource.properties.maximumPoolSize': 3,
                'dataSource.properties.connectionTimeout': 1250,
                'dataSource.properties.dataSourceProperties.MODE': 'PostgreSQL',
                'dataSources.books.url': 'jdbc:h2:mem:hibHikariExplicitBooks;DB_CLOSE_DELAY=-1'
        ]))

        when:
        HibernateDatastore readOnlyDatastore = new HibernateDatastore(readOnlyEnv, new Class[0])
        HibernateDatastore explicitDatastore = new HibernateDatastore(explicitUrlEnv, new Class[0])
        def readOnlyBooksSource = readOnlyDatastore.connectionSources.getConnectionSource('books')
        def explicitBooksSource = explicitDatastore.connectionSources.getConnectionSource('books')
        HikariDataSource readOnlyHikari = (HikariDataSource) unwrapDataSource(readOnlyBooksSource.dataSource)
        HikariDataSource explicitHikari = (HikariDataSource) unwrapDataSource(explicitBooksSource.dataSource)
        String readOnlyUrl = readOnlyHikari.connection.withCloseable { it.metaData.URL }
        String explicitUrl = explicitHikari.connection.withCloseable { it.metaData.URL }
        String readOnlyMode = queryH2Mode(readOnlyHikari)
        String explicitMode = queryH2Mode(explicitHikari)

        then:
        readOnlyUrl == 'jdbc:h2:mem:hibHikariInheritMain'
        readOnlyBooksSource.settings.dataSource.driverClassName == 'org.h2.Driver'
        readOnlyHikari.driverClassName == 'org.h2.Driver'
        readOnlyHikari.maximumPoolSize == 3
        readOnlyHikari.connectionTimeout == 1250
        readOnlyMode == 'PostgreSQL'

        explicitUrl == 'jdbc:h2:mem:hibHikariExplicitBooks'
        explicitBooksSource.settings.dataSource.driverClassName == 'org.h2.Driver'
        explicitHikari.driverClassName == 'org.h2.Driver'
        explicitHikari.maximumPoolSize == 3
        explicitHikari.connectionTimeout == 1250
        explicitMode == 'PostgreSQL'

        cleanup:
        readOnlyDatastore?.destroy()
        explicitDatastore?.destroy()
    }

    void "HibernateDatastore named data source inherits default Tomcat pool URL and maxActive settings"() {
        given:
        StandardEnvironment readOnlyEnv = new StandardEnvironment()
        readOnlyEnv.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:hibTomcatZzmain;MODE=PostgreSQL;DB_CLOSE_DELAY=-1',
                'dataSource.type': org.apache.tomcat.jdbc.pool.DataSource.name,
                'dataSource.properties.maxActive': 3,
                'dataSources.books.readOnly': true
        ]))

        StandardEnvironment explicitUrlEnv = new StandardEnvironment()
        explicitUrlEnv.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:hibTomcatExplicitMain;MODE=PostgreSQL;DB_CLOSE_DELAY=-1',
                'dataSource.type': org.apache.tomcat.jdbc.pool.DataSource.name,
                'dataSource.properties.maxActive': 3,
                'dataSources.books.url': 'jdbc:h2:mem:hibTomcatExplicitBooks;DB_CLOSE_DELAY=-1'
        ]))

        when:
        HibernateDatastore readOnlyDatastore = new HibernateDatastore(readOnlyEnv, new Class[0])
        HibernateDatastore explicitDatastore = new HibernateDatastore(explicitUrlEnv, new Class[0])
        def readOnlyBooksSource = readOnlyDatastore.connectionSources.getConnectionSource('books')
        def explicitBooksSource = explicitDatastore.connectionSources.getConnectionSource('books')
        org.apache.tomcat.jdbc.pool.DataSource readOnlyTomcat = (org.apache.tomcat.jdbc.pool.DataSource) unwrapDataSource(readOnlyBooksSource.dataSource)
        org.apache.tomcat.jdbc.pool.DataSource explicitTomcat = (org.apache.tomcat.jdbc.pool.DataSource) unwrapDataSource(explicitBooksSource.dataSource)
        String readOnlyUrl = readOnlyTomcat.connection.withCloseable { it.metaData.URL }
        String explicitUrl = explicitTomcat.connection.withCloseable { it.metaData.URL }

        then:
        readOnlyUrl == 'jdbc:h2:mem:hibTomcatZzmain'
        readOnlyTomcat.maxActive == 3
        explicitUrl == 'jdbc:h2:mem:hibTomcatExplicitBooks'
        explicitTomcat.maxActive == 3

        cleanup:
        readOnlyDatastore?.destroy()
        explicitDatastore?.destroy()
    }

    private static DataSource unwrapDataSource(DataSource dataSource) {
        DataSource current = dataSource
        while (current instanceof TransactionAwareDataSourceProxy || current instanceof LazyConnectionDataSourceProxy) {
            current = current instanceof TransactionAwareDataSourceProxy ?
                    ((TransactionAwareDataSourceProxy) current).targetDataSource :
                    ((LazyConnectionDataSourceProxy) current).targetDataSource
        }
        return current
    }

    private static String queryH2Mode(DataSource dataSource) {
        dataSource.connection.withCloseable { conn ->
            conn.createStatement().withCloseable { stmt ->
                stmt.executeQuery("SELECT SETTING_VALUE FROM INFORMATION_SCHEMA.SETTINGS WHERE SETTING_NAME = 'MODE'").withCloseable { rs ->
                    rs.next() ? rs.getString(1) : null
                }
            }
        }
    }

    @Unroll
    def "HibernateDatastore resolves higher-priority pool setting (#highKey over #lowKey) in property-source order"() {
        given:
        StandardEnvironment environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('low', [
                'dataSource.url': "jdbc:h2:mem:hibPoolSpelling_${label};DB_CLOSE_DELAY=-1",
                'dataSource.type': HikariDataSource.name,
                ("dataSource.properties.${lowKey}".toString()): 20
        ]))
        environment.propertySources.addFirst(new MapPropertySource('high', [
                ("dataSource.properties.${highKey}".toString()): 2
        ]))

        when:
        HibernateDatastore datastore = new HibernateDatastore(environment, new Class[0])
        HikariDataSource hikari = (HikariDataSource) unwrapDataSource(datastore.connectionSources.defaultConnectionSource.dataSource)

        then:
        hikari.maximumPoolSize == 2

        cleanup:
        datastore?.destroy()

        where:
        label            | lowKey              | highKey
        'kebabOverCamel' | 'maximumPoolSize'   | 'maximum-pool-size'
        'camelOverKebab' | 'maximum-pool-size' | 'maximumPoolSize'
    }

    @Unroll
    def "HibernateDatastore retains literal driver property keys in dataSourceProperties (#scenario)"() {
        given:
        StandardEnvironment environment = new StandardEnvironment()
        Map<String, Object> props = [
                'dataSource.url': "jdbc:h2:mem:hibLiteralDriver_${label};DB_CLOSE_DELAY=-1",
                'dataSource.type': HikariDataSource.name,
                'dataSource.properties.maximum-pool-size': 4
        ]
        if (mapForm) {
            Map<String, Object> driverProps = new LinkedHashMap<>()
            driverProps.put('defaultNullOrdering', 'LOW')
            driverProps.put('DEFAULT_NULL_ORDERING', 'HIGH')
            driverProps.put('application.name', 'dotApp')
            driverProps.put('application_name', 'underApp')
            props['dataSource.properties.dataSourceProperties'] = driverProps
        } else {
            props['dataSource.properties.dataSourceProperties.defaultNullOrdering'] = 'LOW'
            props['dataSource.properties.dataSourceProperties.DEFAULT_NULL_ORDERING'] = 'HIGH'
            props['dataSource.properties.dataSourceProperties.application.name'] = 'dotApp'
            props['dataSource.properties.dataSourceProperties.application_name'] = 'underApp'
        }
        if (withNamedSource) {
            props['dataSources.books.url'] = "jdbc:h2:mem:hibLiteralDriverBooks_${label};DB_CLOSE_DELAY=-1"
            props['dataSources.books.properties.dataSourceProperties.extraKey'] = 'booksVal'
        }
        environment.propertySources.addFirst(new MapPropertySource('application.yml', props))

        when:
        HibernateDatastore datastore = new HibernateDatastore(environment, new Class[0])
        HikariDataSource defaultHikari = (HikariDataSource) unwrapDataSource(datastore.connectionSources.defaultConnectionSource.dataSource)
        Object defaultFirst = defaultHikari.connection.withCloseable { conn ->
            conn.createStatement().withCloseable { stmt ->
                stmt.executeQuery('SELECT x FROM (VALUES (1), (NULL)) v(x) ORDER BY x FETCH FIRST ROW ONLY').withCloseable { rs ->
                    rs.next() ? rs.getObject(1) : null
                }
            }
        }
        HikariDataSource booksHikari = withNamedSource ?
                (HikariDataSource) unwrapDataSource(datastore.connectionSources.getConnectionSource('books').dataSource) :
                null
        Object booksFirst = booksHikari != null ? booksHikari.connection.withCloseable { conn ->
            conn.createStatement().withCloseable { stmt ->
                stmt.executeQuery('SELECT x FROM (VALUES (1), (NULL)) v(x) ORDER BY x FETCH FIRST ROW ONLY').withCloseable { rs ->
                    rs.next() ? rs.getObject(1) : null
                }
            }
        } : null

        then:
        defaultHikari.maximumPoolSize == 4
        defaultHikari.dataSourceProperties.getProperty('defaultNullOrdering') == 'LOW'
        defaultHikari.dataSourceProperties.getProperty('DEFAULT_NULL_ORDERING') == 'HIGH'
        defaultHikari.dataSourceProperties.getProperty('application.name') == 'dotApp'
        defaultHikari.dataSourceProperties.getProperty('application_name') == 'underApp'
        defaultFirst == 1
        !withNamedSource || booksHikari.maximumPoolSize == 4
        !withNamedSource || booksHikari.dataSourceProperties.getProperty('defaultNullOrdering') == 'LOW'
        !withNamedSource || booksHikari.dataSourceProperties.getProperty('DEFAULT_NULL_ORDERING') == 'HIGH'
        !withNamedSource || booksHikari.dataSourceProperties.getProperty('application.name') == 'dotApp'
        !withNamedSource || booksHikari.dataSourceProperties.getProperty('application_name') == 'underApp'
        !withNamedSource || booksHikari.dataSourceProperties.getProperty('extraKey') == 'booksVal'
        !withNamedSource || booksFirst == 1

        cleanup:
        datastore?.destroy()

        where:
        scenario                   | label        | mapForm | withNamedSource
        'map single ds'            | 'mapSingle'  | true    | false
        'map with named ds'        | 'mapMulti'   | true    | true
        'flattened single ds'      | 'flatSingle' | false   | false
        'flattened with named ds'  | 'flatMulti'  | false   | true
    }

    void "HibernateDatastore resolves escaped literal placeholders once for default and named data sources"() {
        given:
        StandardEnvironment environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'app.booksDb': 'resolvedBooksFromApp',
                'dataSource.url': 'jdbc:h2:mem:\\${literalDefault};DB_CLOSE_DELAY=-1',
                'dataSources.books.url': 'jdbc:h2:mem:\\${literalBooks};DB_CLOSE_DELAY=-1',
                'dataSources.external.url': 'jdbc:h2:mem:${app.booksDb};DB_CLOSE_DELAY=-1'
        ]))

        when:
        HibernateDatastore datastore = new HibernateDatastore(environment, new Class[0])
        def defaultSource = datastore.connectionSources.defaultConnectionSource
        def booksSource = datastore.connectionSources.getConnectionSource('books')
        def externalSource = datastore.connectionSources.getConnectionSource('external')
        String defaultUrl = defaultSource.dataSource.connection.withCloseable { it.metaData.URL }
        String booksUrl = booksSource.dataSource.connection.withCloseable { it.metaData.URL }
        String externalUrl = externalSource.dataSource.connection.withCloseable { it.metaData.URL }

        then:
        defaultSource.settings.dataSource.url == 'jdbc:h2:mem:${literalDefault};DB_CLOSE_DELAY=-1'
        booksSource.settings.dataSource.url == 'jdbc:h2:mem:${literalBooks};DB_CLOSE_DELAY=-1'
        externalSource.settings.dataSource.url == 'jdbc:h2:mem:resolvedBooksFromApp;DB_CLOSE_DELAY=-1'
        defaultUrl == 'jdbc:h2:mem:${literalDefault}'
        booksUrl == 'jdbc:h2:mem:${literalBooks}'
        externalUrl == 'jdbc:h2:mem:resolvedBooksFromApp'

        cleanup:
        datastore?.destroy()
    }

    @Unroll
    def "test postProcessBeanDefinitionRegistry keeps a #registeredAs data source bean that is already registered"() {
        given:
        def registry = new DefaultListableBeanFactory()
        def dataSource = new DriverManagerDataSource('jdbc:h2:mem:registeredDataSource')
        register(registry, dataSource)
        def registrar = new HibernateDatastoreConnectionSourcesRegistrar([ConnectionSource.DEFAULT])

        when:
        registrar.postProcessBeanDefinitionRegistry(registry)

        then:
        registry.getBean(Settings.SETTING_DATASOURCE, DataSource).is(dataSource)

        where:
        registeredAs | register
        'definition' | { DefaultListableBeanFactory beanFactory, DataSource instance ->
            beanFactory.registerBeanDefinition(Settings.SETTING_DATASOURCE, new RootBeanDefinition(DataSource, { instance }))
        }
        'singleton'  | { DefaultListableBeanFactory beanFactory, DataSource instance ->
            beanFactory.registerSingleton(Settings.SETTING_DATASOURCE, instance)
        }
    }

    private static StandardEnvironment standardEnvironment(Map<String, Object> properties) {
        StandardEnvironment environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('test', properties))
        environment
    }

    private static StandardEnvironment createMultiDataSourceEnvironment(String dbPrefix) {
        standardEnvironment([
                'dataSource.url': "jdbc:h2:mem:${dbPrefix}_default;DB_CLOSE_DELAY=-1",
                'dataSources.readOnly.url': "jdbc:h2:mem:${dbPrefix}_readOnly;DB_CLOSE_DELAY=-1",
                'dataSources.lazyOnly.url': "jdbc:h2:mem:${dbPrefix}_lazyOnly;DB_CLOSE_DELAY=-1",
                'dataSources.lazyOnly.transactionAware': false,
                'dataSources.unproxied.url': "jdbc:h2:mem:${dbPrefix}_unproxied;DB_CLOSE_DELAY=-1",
                'dataSources.unproxied.transactionAware': false,
                'dataSources.unproxied.lazy': false
        ])
    }

    private static GenericApplicationContext createMultiDataSourceContext(String dbPrefix) {
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = createMultiDataSourceEnvironment(dbPrefix)
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        context
    }

    private ClassLoader compileGeneratedSources(InMemoryGeneratedFiles generatedFiles, String subdirectory = 'default') {
        Path sources = tempDir.resolve("sources-${subdirectory}")
        Path classes = Files.createDirectories(tempDir.resolve("classes-${subdirectory}"))
        List<File> written = generatedFiles.getGeneratedFiles(GeneratedFiles.Kind.SOURCE).collect { String path, def source ->
            Path file = sources.resolve(path)
            Files.createDirectories(file.parent)
            source.inputStream.withCloseable { Files.copy(it, file) }
            file.toFile()
        }
        JavaCompiler compiler = ToolProvider.systemJavaCompiler
        StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, null)
        StringWriter errors = new StringWriter()
        boolean compiled = compiler.getTask(errors, fileManager, null,
                ['-classpath', System.getProperty('java.class.path'), '-d', classes.toString(), '-proc:none'],
                null, fileManager.getJavaFileObjectsFromFiles(written)).call()
        fileManager.close()
        assert compiled : errors.toString()
        new URLClassLoader([classes.toUri().toURL()] as URL[], getClass().classLoader)
    }

    private static void registerDatastoreInfrastructure(
            GenericApplicationContext context,
            List<String> dataSourceNames = [ConnectionSource.DEFAULT, 'readOnly', 'lazyOnly', 'unproxied'],
            boolean lazyBeans = false) {
        def dsFactoryDef = new RootBeanDefinition(CachedDataSourceConnectionSourceFactory)
        dsFactoryDef.lazyInit = lazyBeans
        context.registerBeanDefinition('dataSourceConnectionSourceFactory', dsFactoryDef)
        def connectionSourceFactoryDef = new RootBeanDefinition(HibernateConnectionSourceFactory)
        connectionSourceFactoryDef.constructorArgumentValues.addIndexedArgumentValue(0, new Class[0])
        connectionSourceFactoryDef.propertyValues.add('dataSourceConnectionSourceFactory', new RuntimeBeanReference('dataSourceConnectionSourceFactory'))
        connectionSourceFactoryDef.lazyInit = lazyBeans
        context.registerBeanDefinition('hibernateConnectionSourceFactory', connectionSourceFactoryDef)
        def eventPublisherDef = new RootBeanDefinition(DefaultApplicationEventPublisher)
        eventPublisherDef.lazyInit = lazyBeans
        context.registerBeanDefinition('grailsDatastoreEventPublisher', eventPublisherDef)

        def datastoreDef = new RootBeanDefinition(HibernateDatastore)
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(0, new RuntimeBeanReference('environment'))
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(1, new RuntimeBeanReference('hibernateConnectionSourceFactory'))
        datastoreDef.constructorArgumentValues.addIndexedArgumentValue(2, new RuntimeBeanReference('grailsDatastoreEventPublisher'))
        datastoreDef.lazyInit = lazyBeans
        context.registerBeanDefinition('hibernateDatastore', datastoreDef)

        def registrarDef = new RootBeanDefinition(HibernateDatastoreConnectionSourcesRegistrar)
        registrarDef.constructorArgumentValues.addIndexedArgumentValue(0, dataSourceNames)
        context.registerBeanDefinition('hibernateDatastoreConnectionSourcesRegistrar', registrarDef)
        if (lazyBeans) {
            context.addBeanFactoryPostProcessor({ bf ->
                for (String name : bf.beanDefinitionNames) {
                    if (name.startsWith('dataSource') || name.startsWith('sessionFactory_') || name.startsWith('transactionManager_')) {
                        bf.getBeanDefinition(name).lazyInit = true
                    }
                }
            })
        }
    }

    static class CustomDataSourceConnectionSourceFactory extends DataSourceConnectionSourceFactory {
    }

    static class UnwrappingDataSourceConnectionSourceFactory extends DataSourceConnectionSourceFactory {

        @Override
        protected DataSource proxy(DataSource dataSource, DataSourceSettings settings) {
            return dataSource
        }
    }

    static class UnwrappingCachedDataSourceConnectionSourceFactory extends CachedDataSourceConnectionSourceFactory {

        @Override
        protected DataSource proxy(DataSource dataSource, DataSourceSettings settings) {
            return dataSource
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CachedFactoryBeanConfig {

        @Bean
        CachedDataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            new CachedDataSourceConnectionSourceFactory()
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class StaticCachedFactoryBeanConfig {

        @Bean
        static CachedDataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            new CachedDataSourceConnectionSourceFactory()
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class BaseFactoryBeanConfig {

        @Bean
        DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            new DataSourceConnectionSourceFactory()
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class BaseTypedCachedFactoryBeanConfig {

        @Bean
        DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            new CachedDataSourceConnectionSourceFactory()
        }
    }

    @CompileStatic
    @Configuration(proxyBeanMethods = false)
    static class CompileStaticBaseFactoryBeanConfig {

        @Bean
        DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            return new CachedDataSourceConnectionSourceFactory()
        }
    }

    @Configuration
    static class ProxiedBaseFactoryBeanConfig {

        @Bean
        DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            new CachedDataSourceConnectionSourceFactory()
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class BaseTypedUnwrappingFactoryBeanConfig {

        @Bean
        DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            new UnwrappingDataSourceConnectionSourceFactory()
        }
    }

    @CompileStatic
    @Configuration(proxyBeanMethods = false)
    static class CompileStaticBaseUnwrappingFactoryBeanConfig {

        @Bean
        DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            return new UnwrappingDataSourceConnectionSourceFactory()
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CachedTypedUnwrappingFactoryBeanConfig {

        @Bean
        CachedDataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            new UnwrappingCachedDataSourceConnectionSourceFactory()
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class BaseTypedAnonymousUnwrappingFactoryBeanConfig {

        @Bean
        DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            new DataSourceConnectionSourceFactory() {
                @Override
                protected DataSource proxy(DataSource dataSource, DataSourceSettings settings) {
                    return dataSource
                }
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class BaseTypedHelperDelegatingFactoryBeanConfig {

        @Bean
        DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            createFactory()
        }

        private static DataSourceConnectionSourceFactory createFactory() {
            new UnwrappingDataSourceConnectionSourceFactory()
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CovariantOverrideUnwrappingFactoryBeanConfig extends BaseTypedCachedFactoryBeanConfig {

        @Override
        @Bean
        UnwrappingDataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            new UnwrappingDataSourceConnectionSourceFactory()
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TrackingUnwrappingFactoryBeanConfig {

        static boolean invoked = false

        @Bean
        DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            invoked = true
            new UnwrappingDataSourceConnectionSourceFactory()
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomFactoryBeanConfig {

        @Bean
        CustomDataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            new CustomDataSourceConnectionSourceFactory()
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TrackingFactoryBeanConfig {

        static boolean invoked = false

        @Bean
        CachedDataSourceConnectionSourceFactory dataSourceConnectionSourceFactory() {
            invoked = true
            new CachedDataSourceConnectionSourceFactory()
        }
    }

    static class OptionalBooksConsumer {

        @Autowired(required = false)
        @Qualifier('dataSource_books')
        TransactionAwareDataSourceProxy transactionAwareBooks

        @Autowired(required = false)
        @Qualifier('dataSource_books')
        LazyConnectionDataSourceProxy lazyBooks

        @Autowired(required = false)
        @Qualifier('dataSource_books')
        HikariDataSource hikariBooks

        @Autowired(required = false)
        @Qualifier('dataSource_books')
        DriverManagerDataSource driverManagerBooks
    }

    static class RequiredTransactionAwareConsumer {

        @Autowired
        @Qualifier('dataSource')
        TransactionAwareDataSourceProxy transactionAwareDataSource
    }

    static class OptionalRuntimeOverrideConsumer {

        @Autowired(required = false)
        @Qualifier('dataSource')
        TransactionAwareDataSourceProxy transactionAwareDataSource

        @Autowired(required = false)
        @Qualifier('dataSource')
        LazyConnectionDataSourceProxy lazyDataSource

        @Autowired(required = false)
        @Qualifier('dataSource')
        HikariDataSource hikariDataSource
    }

    static class UnproxiedPoolConsumer {

        @Autowired
        @Qualifier('dataSource')
        HikariDataSource hikariDataSource

        @Autowired
        @Qualifier('dataSource_direct')
        DriverManagerDataSource driverManagerDataSource
    }

    static class NonPooledDefaultConsumer {

        @Autowired
        @Qualifier('dataSource')
        DriverManagerDataSource driverManagerDataSource
    }

    static class QualifiedSubtypeConsumer {

        @Autowired
        @Qualifier('transactionManager_readOnly')
        ResourceTransactionManager resourceTransactionManager

        @Autowired
        @Qualifier('transactionManager_readOnly')
        HibernateTransactionManager hibernateTransactionManager

        @Autowired
        @Qualifier('transactionManager_readOnly')
        GrailsHibernateTransactionManager grailsTransactionManager

        @Autowired
        @Qualifier('sessionFactory_readOnly')
        SessionFactoryImplementor sessionFactoryImplementor

        @Autowired
        @Qualifier('dataSource')
        TransactionAwareDataSourceProxy defaultDataSource

        @Autowired
        @Qualifier('dataSource_readOnly')
        TransactionAwareDataSourceProxy readOnlyDataSource

        @Autowired
        @Qualifier('dataSource_lazyOnly')
        LazyConnectionDataSourceProxy lazyOnlyDataSource

        @Autowired
        @Qualifier('dataSource_unproxied')
        DataSource unproxiedDataSource
    }
}
