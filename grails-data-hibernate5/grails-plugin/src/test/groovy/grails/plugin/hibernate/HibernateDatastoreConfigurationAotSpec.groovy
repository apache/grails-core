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
package grails.plugin.hibernate

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

import javax.sql.DataSource
import javax.tools.JavaCompiler
import javax.tools.ToolProvider

import org.hibernate.SessionFactory
import org.hibernate.dialect.H2Dialect

import org.springframework.aot.generate.DefaultGenerationContext
import org.springframework.aot.generate.GeneratedFiles
import org.springframework.aot.generate.InMemoryGeneratedFiles
import org.springframework.aot.generate.NameGenerator
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.aot.ApplicationContextAotGenerator
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.io.InputStreamSource
import org.springframework.javapoet.ClassName
import org.springframework.transaction.PlatformTransactionManager

import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSourceFactory
import org.grails.datastore.gorm.services.DefaultTransactionService
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory
import org.grails.orm.hibernate.support.HibernateDatastoreConnectionSourcesRegistrar
import org.grails.plugin.hibernate.HibernateDatastoreConfiguration
import org.grails.plugin.hibernate.HibernateDatastoreSetup

import spock.lang.AutoCleanup
import spock.lang.Requires
import spock.lang.Specification

/**
 * Generates the bean definitions of {@link HibernateDatastoreConfiguration} ahead of time, as an application's
 * {@code processAot} does, compiles what was generated, and starts a context from it: the {@code @Bean} methods, whose
 * parameters are qualified and some of them providers, the factory beans of the default data source, which the
 * post-processor the plugin registers adds, and of the session factory and the transaction manager of an additional
 * data source, which hold an expression, the factory method bean of the additional data source, the factory bean
 * of a data service, and the alias of the listener of the default data source, which the registrar registers.
 */
@Requires({ ToolProvider.systemJavaCompiler != null })
class HibernateDatastoreConfigurationAotSpec extends Specification {

    static final Map<String, Object> PROPERTIES = [
            'dataSource.url'        : 'jdbc:h2:mem:aotDefault;LOCK_TIMEOUT=10000',
            'dataSource.dialect'    : H2Dialect.name,
            'hibernate.hbm2ddl.auto': 'create-drop',
            'dataSources.books.url' : 'jdbc:h2:mem:aotBooks;LOCK_TIMEOUT=10000'
    ]

    @AutoCleanup
    GenericApplicationContext built = new GenericApplicationContext()

    @AutoCleanup
    GenericApplicationContext started = new GenericApplicationContext()

    List<Path> temporaryDirectories = []

    void cleanup() {
        temporaryDirectories*.toFile()*.deleteDir()
    }

    void 'the configuration is generated ahead of time and starts from what was generated'() {
        given: 'a context with the configuration, a setup the generated code can build, and the post-processor of the default data source'
        built.environment.propertySources.addFirst(new MapPropertySource('aot', PROPERTIES))
        new AnnotatedBeanDefinitionReader(built).register(HibernateDatastoreConfiguration)
        RootBeanDefinition setup = new RootBeanDefinition(AotSetup)
        setup.factoryMethodName = 'setup'
        setup.autowireMode = AutowireCapableBeanFactory.AUTOWIRE_CONSTRUCTOR
        built.registerBeanDefinition(HibernateDatastoreSetup.BEAN_NAME, setup)
        RootBeanDefinition connectionSourcesRegistrar = new RootBeanDefinition(HibernateDatastoreConnectionSourcesRegistrar)
        connectionSourcesRegistrar.constructorArgumentValues.addIndexedArgumentValue(0, [ConnectionSource.DEFAULT])
        built.registerBeanDefinition(HibernateGrailsPlugin.CONNECTION_SOURCES_REGISTRAR_BEAN_NAME, connectionSourcesRegistrar)
        InMemoryGeneratedFiles generatedFiles = new InMemoryGeneratedFiles()
        DefaultGenerationContext generationContext = new DefaultGenerationContext(
                new NameGenerator(ClassName.get('generated.hibernate', 'Application')), generatedFiles)

        when: 'its bean definitions are generated and compiled'
        ClassName initializerName = new ApplicationContextAotGenerator().processAheadOfTime(built, generationContext)
        generationContext.writeGeneratedContent()
        ClassLoader classLoader = compile(generatedFiles)

        and: 'a context is started from them'
        started.environment.propertySources.addFirst(new MapPropertySource('aot', PROPERTIES))
        Class<?> initializerClass = classLoader.loadClass(initializerName.reflectionName())
        ApplicationContextInitializer initializer = (ApplicationContextInitializer) initializerClass.getDeclaredConstructor().newInstance()
        initializer.initialize(started)
        started.refresh()
        HibernateDatastore datastore = started.getBean('hibernateDatastore', HibernateDatastore)

        then: 'the datastore maps the class of the setup'
        datastore.mappingContext.getPersistentEntity(AotBook.name) != null

        and: 'the beans of the @Bean methods are the datastore\'s, or built into it'
        started.getBean('sessionFactory', SessionFactory).is(datastore.sessionFactory)
        started.getBean('transactionManager', PlatformTransactionManager).is(datastore.transactionManager)
        started.getBean('hibernateConnectionSourceFactory', HibernateConnectionSourceFactory).is(datastore.connectionSources.factory)

        and: 'the factory beans holding an expression make the datastore\'s objects'
        started.getBean('dataSource', DataSource).is(datastore.dataSource)
        started.getBean('sessionFactory_books', SessionFactory).is(datastore.getDatastoreForConnection('books').sessionFactory)
        started.getBean('transactionManager_books', PlatformTransactionManager).is(datastore.getDatastoreForConnection('books').transactionManager)

        and: 'the factory method bean of the additional data source is the datastore\'s'
        started.getBean('dataSource_books', DataSource).is(started.getBean('dataSourceConnectionSourceFactory', DataSourceConnectionSourceFactory)
                .create('books', started.environment).source)

        and: 'the factory bean of a data service makes the datastore\'s service'
        started.getBean('defaultTransactionService').is(datastore.getService(DefaultTransactionService))

        and: 'the listener of the default data source keeps the alias the registrar gives it'
        started.getBean('hibernateAutoTimestampEventListener').is(datastore.autoTimestampEventListener)
        started.isAlias('autoTimestampEventListener')
        started.getBean('autoTimestampEventListener').is(datastore.autoTimestampEventListener)
    }

    private ClassLoader compile(InMemoryGeneratedFiles generatedFiles) {
        Path sources = Files.createTempDirectory('hibernateAotSources')
        Path classes = Files.createTempDirectory('hibernateAotClasses')
        temporaryDirectories.addAll([sources, classes])
        List<String> sourceFiles = []
        generatedFiles.getGeneratedFiles(GeneratedFiles.Kind.SOURCE).each { String path, InputStreamSource content ->
            Path file = sources.resolve(path)
            Files.createDirectories(file.parent)
            content.inputStream.withCloseable { Files.copy(it, file) }
            sourceFiles << file.toString()
        }
        JavaCompiler compiler = ToolProvider.systemJavaCompiler
        ByteArrayOutputStream errors = new ByteArrayOutputStream()
        int result = compiler.run(null, null, errors,
                ['-classpath', System.getProperty('java.class.path'), '-d', classes.toString(), '-proc:none'] + sourceFiles as String[])
        assert result == 0: new String(errors.toByteArray(), StandardCharsets.UTF_8)
        new URLClassLoader([classes.toUri().toURL()] as URL[], HibernateDatastoreConfigurationAotSpec.classLoader)
    }
}

/** Builds the setup from the environment, as a definition the generated code can write out. */
class AotSetup {

    static HibernateDatastoreSetup setup(ConfigurableEnvironment environment) {
        new HibernateDatastoreSetup(environment, [AotBook])
    }
}

@Entity
class AotBook {

    String title
}
