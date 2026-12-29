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
package grails.orm.bootstrap

import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import javax.sql.DataSource
import javax.tools.JavaCompiler
import javax.tools.StandardJavaFileManager
import javax.tools.ToolProvider

import grails.gorm.annotation.Entity
import org.grails.config.PropertySourcesConfig
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.support.HibernateDatastoreConnectionSourcesRegistrar
import org.grails.transaction.ChainedTransactionManager
import org.grails.transaction.ChainedTransactionManagerPostProcessor
import org.hibernate.Session
import org.hibernate.SessionFactory
import org.hibernate.dialect.H2Dialect
import org.springframework.aot.generate.ClassNameGenerator
import org.springframework.aot.generate.DefaultGenerationContext
import org.springframework.aot.generate.GeneratedFiles
import org.springframework.aot.generate.InMemoryGeneratedFiles
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.aot.ApplicationContextAotGenerator
import org.springframework.context.expression.StandardBeanExpressionResolver
import org.springframework.context.support.GenericApplicationContext
import org.springframework.javapoet.ClassName
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * Created by graemerocher on 29/01/14.
 */
class HibernateDatastoreSpringInitializerSpec extends Specification{

    @TempDir
    Path aotDirectory

    void "Test configure multiple data sources"() {
        given:"An initializer instance"
        Map config = [
                'dataSource.url':"jdbc:h2:mem:people;LOCK_TIMEOUT=10000",
                'dataSource.dialect': H2Dialect.name,
                'dataSource.formatSql': 'true',
                'hibernate.flush.mode': 'COMMIT',
                'hibernate.cache.queries': 'true',
                'hibernate.hbm2ddl.auto': 'create',
                'dataSources.books.url':"jdbc:h2:mem:books;LOCK_TIMEOUT=10000",
                'dataSources.moreBooks.url':"jdbc:h2:mem:moreBooks;LOCK_TIMEOUT=10000"
        ]
        def datastoreInitializer = new HibernateDatastoreSpringInitializer(config, Person, Book, Author)

        when:"the application is configured"
        def applicationContext = datastoreInitializer.configure()
        println applicationContext.getBeanDefinitionNames()

        then:"Each session factory has the correct number of persistent entities"
        applicationContext.getBeansOfType(PlatformTransactionManager).size() == 3
        applicationContext.getBean("sessionFactory", SessionFactory).metamodel.entities.size() == 2
        applicationContext.getBean("sessionFactory", SessionFactory).metamodel.entity(Person.name)
        applicationContext.getBean("sessionFactory", SessionFactory).metamodel.entity(Author.name)
        applicationContext.getBean("sessionFactory_books", SessionFactory).metamodel.entities.size() == 2
        applicationContext.getBean("sessionFactory_books", SessionFactory).metamodel.entity(Book.name)
        applicationContext.getBean("sessionFactory_books", SessionFactory).metamodel.entity(Author.name)
        applicationContext.getBean("sessionFactory_moreBooks", SessionFactory).metamodel.entities.size() == 2
        applicationContext.getBean("sessionFactory_moreBooks", SessionFactory).metamodel.entity(Book.name)
        applicationContext.getBean("sessionFactory_moreBooks", SessionFactory).metamodel.entity(Author.name)

        and:"Each domain has the correct data source(s)"
        Person.withNewSession { Person.count() == 0 }
        Person.withNewSession {  Session s ->
            assert s.connection().metaData.getURL() == "jdbc:h2:mem:people"
            return true
        }
        Book.withNewSession { Book.count() == 0 }
        Book.withNewSession { Session s ->
            assert s.connection().metaData.getURL() == "jdbc:h2:mem:books"
            return true
        }
        Book.moreBooks.withNewSession { Session s ->
            assert s.connection().metaData.getURL() == "jdbc:h2:mem:moreBooks"
            return true
        }
        Author.withNewSession { Author.count() == 0 }
        Author.withNewSession { Session s ->
            assert s.connection().metaData.getURL() == "jdbc:h2:mem:people"
            return true
        }
        Author.books.withNewSession { Session s ->
            assert s.connection().metaData.getURL() == "jdbc:h2:mem:books"
            return true
        }
        Author.moreBooks.withNewSession { Session s ->
            assert s.connection().metaData.getURL() == "jdbc:h2:mem:moreBooks"
            return true
        }

    }

    @Unroll
    void "the default connection source is the first of the data sources when #configured"() {
        when: 'an initializer is created'
        def datastoreInitializer = new HibernateDatastoreSpringInitializer(config, Person)

        then: 'the default connection source comes first, followed by the additional data sources in configuration order'
        datastoreInitializer.dataSources instanceof LinkedHashSet
        datastoreInitializer.dataSources as List == expected

        where:
        configured                        | config                                                 || expected
        'nothing is configured'           | [:]                                                    || [ConnectionSource.DEFAULT]
        'only dataSource is configured'   | ['dataSource.url': 'jdbc:h2:mem:orderDefault']         || [ConnectionSource.DEFAULT]
        'only dataSources are configured' | ['dataSources.books.url': 'jdbc:h2:mem:books',
                                             'dataSources.moreBooks.url': 'jdbc:h2:mem:moreBooks'] || [ConnectionSource.DEFAULT, 'books', 'moreBooks']
        'both are configured'             | ['dataSources.books.url': 'jdbc:h2:mem:books',
                                             'dataSource.url': 'jdbc:h2:mem:orderDefault',
                                             'dataSources.moreBooks.url': 'jdbc:h2:mem:moreBooks'] || [ConnectionSource.DEFAULT, 'books', 'moreBooks']
    }

    void "the default data source is registered as the dataSource bean when no dataSource is configured"() {
        given: 'an initializer without dataSource configuration'
        def datastoreInitializer = new HibernateDatastoreSpringInitializer([:], Person)

        when: 'the application is configured'
        def applicationContext = (ConfigurableApplicationContext) datastoreInitializer.configure()
        def hibernateDatastore = applicationContext.getBean(HibernateDatastore)

        then: 'the data source GORM uses is available by name and by type'
        applicationContext.getBeansOfType(DataSource).keySet() == ['dataSource'] as Set
        applicationContext.getBean('dataSource', DataSource).is(hibernateDatastore.dataSource)
        applicationContext.getBean('dataSource', DataSource).connection.withCloseable { it.metaData.URL } ==
                'jdbc:h2:mem:grailsDB'

        cleanup:
        applicationContext?.close()
    }

    void "the default data source is registered as the dataSource bean when only additional data sources are configured"() {
        given: 'an initializer configuring only an additional data source'
        def datastoreInitializer = new HibernateDatastoreSpringInitializer([
                'dataSources.books.url': 'jdbc:h2:mem:defaultDataSourceBeanBooks;LOCK_TIMEOUT=10000'
        ], Person)

        when: 'the application is configured'
        def applicationContext = (ConfigurableApplicationContext) datastoreInitializer.configure()

        then: 'both the default and the additional data source are beans'
        applicationContext.getBeansOfType(DataSource).keySet() == ['dataSource', 'dataSource_books'] as Set
        applicationContext.getBean('dataSource', DataSource).connection.withCloseable { it.metaData.URL } ==
                'jdbc:h2:mem:grailsDB'
        applicationContext.getBean('dataSource_books', DataSource).connection.withCloseable { it.metaData.URL } ==
                'jdbc:h2:mem:defaultDataSourceBeanBooks'

        cleanup:
        applicationContext?.close()
    }

    void "the data source passed to configureForDataSource remains the dataSource bean"() {
        given: 'a data source and an initializer without dataSource configuration'
        def dataSource = new DriverManagerDataSource('jdbc:h2:mem:configureForDataSource;LOCK_TIMEOUT=10000')
        def datastoreInitializer = new HibernateDatastoreSpringInitializer([:], Person)

        when: 'the application is configured for that data source'
        def applicationContext = (ConfigurableApplicationContext) datastoreInitializer.configureForDataSource(dataSource)

        then: 'the dataSource bean is the given data source'
        applicationContext.getBean('dataSource', DataSource).is(dataSource)

        cleanup:
        applicationContext?.close()
    }

    void "ChainedTransactionManagerPostProcessor discovers secondary Hibernate 5 transaction managers without eager instantiation"() {
        given: 'a bean factory with default, secondary writable, and readOnly Hibernate 5 connection sources'
        def registry = new DefaultListableBeanFactory()
        registry.beanExpressionResolver = new StandardBeanExpressionResolver()
        boolean datastoreCreated = false
        boolean dataSourceFactoryCreated = false
        registry.registerBeanDefinition('dataSourceConnectionSourceFactory', new RootBeanDefinition(Object, {
            dataSourceFactoryCreated = true
            new Object()
        }))
        registry.registerBeanDefinition('hibernateDatastore', new RootBeanDefinition(Object, {
            datastoreCreated = true
            new Object()
        }))
        def primaryTm = new RootBeanDefinition(PlatformTransactionManager)
        primaryTm.primary = true
        registry.registerBeanDefinition('transactionManager', primaryTm)

        def config = new PropertySourcesConfig()
        config['dataSources.readOnly.readOnly'] = true

        when: 'the Hibernate 5 registrar runs at +100 and ChainedTransactionManagerPostProcessor runs at +200'
        def registrar = new HibernateDatastoreConnectionSourcesRegistrar([ConnectionSource.DEFAULT, 'secondary', 'readOnly'])
        def chainedPostProcessor = new ChainedTransactionManagerPostProcessor(config)
        registrar.postProcessBeanDefinitionRegistry(registry)
        chainedPostProcessor.postProcessBeanDefinitionRegistry(registry)

        then: 'no factory bean or datastore is instantiated during post-processing'
        registrar.order < chainedPostProcessor.order
        !datastoreCreated
        !dataSourceFactoryCreated
        !registry.containsSingleton('hibernateDatastore')
        !registry.containsSingleton('dataSourceConnectionSourceFactory')
        !registry.containsSingleton('transactionManager_secondary')
        !registry.containsSingleton('transactionManager_readOnly')

        and: 'ChainedTransactionManager replaces transactionManager with only primary and writable secondary managers'
        registry.getBeanDefinition('transactionManager').beanClassName == ChainedTransactionManager.name
        registry.getBeanDefinition('transactionManager').primary
        registry.containsBeanDefinition('$primaryTransactionManager')
        !registry.getBeanDefinition('$primaryTransactionManager').primary
        def refs = registry.getBeanDefinition('transactionManager')
                .constructorArgumentValues
                .getIndexedArgumentValue(0, List)
                .value
        refs*.beanName == ['$primaryTransactionManager', 'transactionManager_secondary']
    }

    void "ChainedTransactionManager chains default and secondary writable Hibernate 5 transaction managers in a real context"() {
        given: 'Hibernate 5 configured with default, writable secondary, and readOnly data sources plus chainedTransactionManager'
        Map configMap = [
                'dataSource.url': 'jdbc:h2:mem:chainedPrimary;LOCK_TIMEOUT=10000',
                'dataSource.dialect': H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create',
                'dataSources.secondary.url': 'jdbc:h2:mem:chainedSecondary;LOCK_TIMEOUT=10000',
                'dataSources.readOnly.url': 'jdbc:h2:mem:chainedReadOnly;LOCK_TIMEOUT=10000',
                'dataSources.readOnly.readOnly': true
        ]
        def config = new PropertySourcesConfig(configMap)
        def datastoreInitializer = new HibernateDatastoreSpringInitializer(configMap, Person, Book, Author)
        def applicationContext = new GenericApplicationContext()
        datastoreInitializer.configureForBeanDefinitionRegistry(applicationContext)
        applicationContext.beanFactory.registerBeanDefinition(
                'chainedTransactionManagerPostProcessor',
                new RootBeanDefinition(ChainedTransactionManagerPostProcessor, {
                    new ChainedTransactionManagerPostProcessor(config)
                }))

        when: 'the application context refreshes'
        applicationContext.refresh()
        def transactionManager = applicationContext.getBean('transactionManager')
        def primaryTransactionManager = applicationContext.getBean('$primaryTransactionManager', PlatformTransactionManager)
        def secondaryTransactionManager = applicationContext.getBean('transactionManager_secondary', PlatformTransactionManager)
        def readOnlyTransactionManager = applicationContext.getBean('transactionManager_readOnly', PlatformTransactionManager)

        then: 'transactionManager is a ChainedTransactionManager containing primary and writable secondary only'
        transactionManager instanceof ChainedTransactionManager
        def chained = (ChainedTransactionManager) transactionManager
        chained.transactionManagers.size() == 2
        chained.transactionManagers.any { it.is(primaryTransactionManager) }
        chained.transactionManagers.any { it.is(secondaryTransactionManager) }
        !chained.transactionManagers.any { it.is(readOnlyTransactionManager) }

        cleanup:
        applicationContext?.close()
    }

    void "Hibernate 5 connection sources with ChainedTransactionManager process, compile, and refresh cleanly ahead of time"() {
        given: 'a context with HibernateDatastoreConnectionSourcesRegistrar (+100) and ChainedTransactionManagerPostProcessor (+200)'
        def config = new PropertySourcesConfig(['dataSources.readOnly.readOnly': true])
        def generatingContext = new GenericApplicationContext()
        def registry = generatingContext.defaultListableBeanFactory
        registry.registerBeanDefinition('dataSourceConnectionSourceFactory',
                new RootBeanDefinition(AotDataSourceConnectionSourceFactory))
        registry.registerBeanDefinition('hibernateDatastore', new RootBeanDefinition(AotHibernateDatastoreStub))
        def primaryTm = new RootBeanDefinition()
        primaryTm.factoryBeanName = 'hibernateDatastore'
        primaryTm.factoryMethodName = 'getTransactionManager'
        primaryTm.beanClass = PlatformTransactionManager
        primaryTm.primary = true
        registry.registerBeanDefinition('transactionManager', primaryTm)
        generatingContext.addBeanFactoryPostProcessor(
                new HibernateDatastoreConnectionSourcesRegistrar([ConnectionSource.DEFAULT, 'secondary', 'readOnly']))
        generatingContext.addBeanFactoryPostProcessor(new ChainedTransactionManagerPostProcessor(config))

        AotHibernateDatastoreStub.instantiated = false
        AotDataSourceConnectionSourceFactory.instantiated = false
        def generatedFiles = new InMemoryGeneratedFiles()
        def generationContext = new DefaultGenerationContext(
                new ClassNameGenerator(ClassName.get(getClass().packageName, 'Hibernate5ChainedTxAot')),
                generatedFiles)

        when: 'Spring AOT processes the context ahead of time'
        ClassName initializerClassName = new ApplicationContextAotGenerator()
                .processAheadOfTime(generatingContext, generationContext)
        generationContext.writeGeneratedContent()

        then: 'AOT processing succeeds without eagerly instantiating hibernateDatastore or factory beans'
        !AotHibernateDatastoreStub.instantiated
        !AotDataSourceConnectionSourceFactory.instantiated
        !registry.containsSingleton('hibernateDatastore')
        !registry.containsSingleton('dataSourceConnectionSourceFactory')
        !registry.containsSingleton('transactionManager_secondary')
        !registry.containsSingleton('transactionManager_readOnly')

        when: 'the generated AOT sources are compiled and applied to a fresh GenericApplicationContext'
        ClassLoader generatedClassLoader = compileGeneratedSources(generatedFiles)
        def aotContext = new GenericApplicationContext()
        aotContext.classLoader = generatedClassLoader
        Class<?> initializerClass = generatedClassLoader.loadClass(initializerClassName.reflectionName())
        ((ApplicationContextInitializer) initializerClass.getDeclaredConstructor().newInstance())
                .initialize(aotContext)
        aotContext.refresh()

        def transactionManager = aotContext.getBean('transactionManager')
        def primaryTransactionManager = aotContext.getBean('$primaryTransactionManager', PlatformTransactionManager)
        def secondaryTransactionManager = aotContext.getBean('transactionManager_secondary', PlatformTransactionManager)
        def readOnlyTransactionManager = aotContext.getBean('transactionManager_readOnly', PlatformTransactionManager)

        then: 'the refreshed AOT context wires ChainedTransactionManager with ordered primary and writable secondary managers'
        transactionManager instanceof ChainedTransactionManager
        def chained = (ChainedTransactionManager) transactionManager
        chained.transactionManagers.size() == 2
        chained.transactionManagers[0].is(primaryTransactionManager)
        chained.transactionManagers[1].is(secondaryTransactionManager)
        !chained.transactionManagers.any { it.is(readOnlyTransactionManager) }

        cleanup:
        generatingContext?.close()
        aotContext?.close()
        if (generatedClassLoader instanceof URLClassLoader) {
            generatedClassLoader.close()
        }
    }

    private ClassLoader compileGeneratedSources(InMemoryGeneratedFiles generatedFiles) {
        Path sources = aotDirectory.resolve('sources')
        Path classes = Files.createDirectories(aotDirectory.resolve('classes'))
        List<File> written = generatedFiles.getGeneratedFiles(GeneratedFiles.Kind.SOURCE).collect { path, source ->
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
        assert compiled: errors.toString()
        new URLClassLoader([classes.toUri().toURL()] as URL[], getClass().classLoader)
    }

    static class AotDataSourceConnectionSource {
        final DataSource source

        AotDataSourceConnectionSource(DataSource source) {
            this.source = source
        }
    }

    static class AotDataSourceConnectionSourceFactory {
        static boolean instantiated = false

        AotDataSourceConnectionSourceFactory() {
            instantiated = true
        }

        AotDataSourceConnectionSource create(String name, Object environment) {
            new AotDataSourceConnectionSource(
                    new DriverManagerDataSource("jdbc:h2:mem:aot_${name};LOCK_TIMEOUT=10000"))
        }
    }

    static class AotHibernateDatastoreStub {
        static boolean instantiated = false
        final SessionFactory sessionFactory = (SessionFactory) Proxy.newProxyInstance(
                SessionFactory.classLoader,
                [SessionFactory] as Class<?>[],
                { proxy, method, args -> null })
        final PlatformTransactionManager transactionManager
        final Map<String, AotHibernateDatastoreStub> children = [:]

        AotHibernateDatastoreStub() {
            this('default', true)
        }

        private AotHibernateDatastoreStub(String name, boolean root) {
            if (root) {
                instantiated = true
                children['secondary'] = new AotHibernateDatastoreStub('secondary', false)
                children['readOnly'] = new AotHibernateDatastoreStub('readOnly', false)
            }
            this.transactionManager = new DataSourceTransactionManager(
                    new DriverManagerDataSource("jdbc:h2:mem:aot_tm_${name};LOCK_TIMEOUT=10000"))
        }

        AotHibernateDatastoreStub getDatastoreForConnection(String name) {
            children[name]
        }
    }
}
@Entity
class Person {
    Long id
    Long version
    String name

    static constraints = {
        name blank:false
    }
}

@Entity
class Book {
    Long id
    Long version
    String name

    static mapping = {
        datasources( ['books', 'moreBooks'] )
    }
    static constraints = {
        name blank:false
    }
}

@Entity
class Author {
    Long id
    Long version
    String name

    static mapping = {
        datasource 'ALL'
    }
    static constraints = {
        name blank:false
    }
}
