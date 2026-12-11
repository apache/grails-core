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
package org.grails.orm.hibernate

import grails.gorm.annotation.Entity
import grails.gorm.tests.HibernateGormDatastoreSpec
import org.grails.datastore.mapping.core.exceptions.ConfigurationException
import org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException
import org.grails.orm.hibernate.cfg.Settings
import org.grails.orm.hibernate.GrailsHibernateTemplate
import org.hibernate.FlushMode
import org.springframework.context.ApplicationContext
import org.springframework.context.support.GenericApplicationContext
import spock.lang.Unroll

import java.io.IOException
import java.lang.reflect.UndeclaredThrowableException

class HibernateDatastoreSpec extends HibernateGormDatastoreSpec {

    void "test basic properties"() {
        expect:
        datastore.sessionFactory != null
        datastore.dataSource != null
        datastore.transactionManager != null
        datastore.mappingContext != null
        datastore.applicationEventPublisher != null
        datastore.dataSourceName == 'default'
    }

    void "test configuration settings"() {
        expect:
        !datastore.autoFlush // COMMIT mode in setupSpec
        datastore.defaultFlushMode == FlushMode.COMMIT
        !datastore.failOnError
        datastore.cacheQueries
    }

    void "test getDatastoreForConnection"() {
        expect:
        datastore.getDatastoreForConnection('dataSource') == datastore
        datastore.getDatastoreForConnection('default') == datastore
        datastore.getDatastoreForConnection('DEFAULT') == datastore
    }

    void "test withFlushMode"() {
        when:
        boolean result = false
        datastore.withFlushMode(FlushMode.ALWAYS) {
            result = datastore.sessionFactory.currentSession.hibernateFlushMode == FlushMode.ALWAYS
            return true
        }

        then:
        result
        datastore.sessionFactory.currentSession.hibernateFlushMode == FlushMode.COMMIT
    }

    void "test application context integration"() {
        given:
        def ctx = new GenericApplicationContext()
        ctx.refresh()

        when:
        datastore.setApplicationContext(ctx)

        then:
        datastore.applicationContext == ctx
    }

    void "test configure via map (Legacy/Test constructor)"() {
        when:"The map constructor is used"
        def config = Collections.singletonMap(Settings.SETTING_DB_CREATE,  "create-drop")
        HibernateDatastore testDatastore = new HibernateDatastore(config, GHUBook)

        then:"GORM is configured correctly"
        testDatastore.getMappingContext().getPersistentEntity(GHUBook.name) != null
        
        cleanup:
        testDatastore.close()
    }

    void 'startup warns about the removal of an explicitly disabled association-sort setting'() {
        given: 'a datastore configuration with the setting as the table gives it'
        final config = [(Settings.SETTING_DB_CREATE): 'create-drop']
        if (setting != null) {
            config['grails.gorm.leftJoinAssociationSort'] = setting
        }
        final previousErrorStream = System.err
        final output = new ByteArrayOutputStream()
        final errorStream = new PrintStream(output, true, 'UTF-8')
        System.setErr(errorStream)
        HibernateDatastore testDatastore

        when: 'the datastore starts'
        try {
            testDatastore = new HibernateDatastore(config, GHUBook)
        }
        finally {
            System.setErr(previousErrorStream)
            errorStream.close()
        }

        then: 'only an explicit false logs the warning'
        output.toString('UTF-8').contains('Grails 9 removes this compatibility setting') == warns

        cleanup:
        testDatastore?.close()

        where:
        setting | warns
        null    | false
        true    | false
        false   | true
    }

    @Unroll
    void "the setting leftJoinAssociationInOr = #setting logs the removal warning: #warns"() {
        given:
        Map<String, Object> config = [(Settings.SETTING_DB_CREATE): 'create-drop']
        if (setting != null) {
            config['grails.gorm.leftJoinAssociationInOr'] = setting
        }
        PrintStream previousErrorStream = System.err
        ByteArrayOutputStream output = new ByteArrayOutputStream()
        PrintStream errorStream = new PrintStream(output, true, 'UTF-8')
        System.setErr(errorStream)
        HibernateDatastore testDatastore = null

        when:
        try {
            testDatastore = new HibernateDatastore(config, GHUBook)
        }
        finally {
            System.setErr(previousErrorStream)
            errorStream.close()
            testDatastore?.close()
        }

        then:
        output.toString('UTF-8').contains('grails.gorm.leftJoinAssociationInOr is explicitly false') == warns

        where:
        setting | warns
        null    | false
        true    | false
        false   | true
    }

    void "test resolveTenantIds returns empty list in non-multi-tenant mode"() {
        expect:
        datastore.resolveTenantIds() == []
    }

    void "test resolveTenantIdentifier throws TenantNotFoundException when no tenant is set"() {
        when:
        datastore.resolveTenantIdentifier()

        then:
        thrown(TenantNotFoundException)
    }

    void "test getDataSource(connectionName) returns the default DataSource for default connection"() {
        expect:
        datastore.getDataSource('default') != null
        datastore.getDataSource('default').is(datastore.dataSource)
    }

    void "test getHibernateTemplate returns a singleton instance"() {
        when:
        def template1 = datastore.getHibernateTemplate()
        def template2 = datastore.getHibernateTemplate()

        then:
        template1 != null
        template1.is(template2)
    }

    void "test getHibernateTemplate(flushMode) returns a new instance"() {
        when:
        def template = datastore.getHibernateTemplate(GrailsHibernateTemplate.FLUSH_AUTO)

        then:
        template != null
        template instanceof GrailsHibernateTemplate
    }

    void "test openSession opens a session with the default flush mode"() {
        when:
        def session = datastore.openSession()

        then:
        session != null
        session.hibernateFlushMode == datastore.defaultFlushMode

        cleanup:
        session.close()
    }

    void "test hasCurrentSession returns true when a session is bound to the transaction"() {
        expect:
        // The per-feature transaction from the TCK manager binds a session
        datastore.hasCurrentSession()
    }

    void "withFlushMode rethrows #exception.class.simpleName from the callable and restores the flush mode"() {
        given:
        var session = datastore.sessionFactory.currentSession
        var originalMode = session.hibernateFlushMode

        when:
        datastore.withFlushMode(FlushMode.ALWAYS) {
            throw exception
        }

        then:
        Throwable e = thrown()
        e.class == expectedType
        e.is(exception) || e.cause.is(exception)
        session.hibernateFlushMode == originalMode

        cleanup:
        session.setHibernateFlushMode(originalMode)

        where:
        exception                         || expectedType
        new IllegalStateException('boom') || IllegalStateException
        new IOException('io')             || UndeclaredThrowableException
    }

    void "withFlushMode restores the previous flush mode unless the callable returns false"() {
        given:
        var session = datastore.sessionFactory.currentSession
        var originalMode = session.hibernateFlushMode

        when:
        datastore.withFlushMode(FlushMode.ALWAYS) {
            reset
        }

        then:
        session.hibernateFlushMode == (restored ? originalMode : FlushMode.ALWAYS)

        cleanup:
        session.setHibernateFlushMode(originalMode)

        where:
        reset || restored
        true  || true
        null  || true
        false || false
    }

    void "test setApplicationContext with non-ConfigurableApplicationContext is a no-op"() {
        given:
        def ctx = Mock(ApplicationContext)

        when:
        datastore.setApplicationContext(ctx)

        then:
        noExceptionThrown()
    }

    void "test getDatastoreForTenantId returns self in non-DATABASE multi-tenancy mode"() {
        expect:
        datastore.getDatastoreForTenantId('someTenant').is(datastore)
    }

    void "test addTenantForSchema throws ConfigurationException in non-SCHEMA mode"() {
        when:
        datastore.addTenantForSchema('some_schema')

        then:
        thrown(ConfigurationException)
    }

    void "test destroy is idempotent — second call is a no-op"() {
        given:
        def config = Collections.singletonMap(Settings.SETTING_DB_CREATE, "create-drop")
        def ds = new HibernateDatastore(config, GHUBook)
        ds.destroy()

        when:
        ds.destroy()

        then:
        noExceptionThrown()

        cleanup:
        ds.close()
    }

    void "test destroy logs error when closeConnectionSources throws IOException"() {
        given:
        def config = Collections.singletonMap(Settings.SETTING_DB_CREATE, "create-drop")
        def ds = new HibernateDatastore(config, GHUBook) {
            @Override
            protected void closeConnectionSources() throws IOException {
                // close them first so the failure does not leave this datastore's SessionFactory open
                super.closeConnectionSources()
                throw new IOException("connection close failure")
            }
        }

        when:
        ds.destroy()

        then:
        noExceptionThrown()

        cleanup:
        ds.close()
    }

    void "test destroy logs error when closeGormEnhancer throws IOException"() {
        given:
        def config = Collections.singletonMap(Settings.SETTING_DB_CREATE, "create-drop")
        def ds = new HibernateDatastore(config, GHUBook) {
            @Override
            protected void closeGormEnhancer() throws IOException {
                // close it first so the failure does not leave this datastore in the GORM registry
                super.closeGormEnhancer()
                throw new IOException("enhancer close failure")
            }
        }

        when:
        ds.destroy()

        then:
        noExceptionThrown()

        cleanup:
        ds.close()
    }

    void "test isAutoFlush reflects defaultFlushMode"() {
        expect:
        !datastore.autoFlush
        datastore.defaultFlushMode == FlushMode.COMMIT
        datastore.defaultFlushModeName == 'COMMIT'
    }

    void "test isFailOnError, isOsivReadOnly, isPassReadOnlyToHibernate, isCacheQueries"() {
        expect:
        !datastore.failOnError
        !datastore.osivReadOnly
        !datastore.passReadOnlyToHibernate
        datastore.cacheQueries
    }

    void "test getMetadata returns non-null Metadata"() {
        expect:
        datastore.getMetadata() != null
    }

    void "test toString returns datasource name"() {
        expect:
        datastore.toString() == "HibernateDatastore: default"
    }

    void "test withSession and withNewSession for connectionName"() {
        when:
        def result1 = datastore.withSession("default") { session -> return "session1" }
        def result2 = datastore.withNewSession("default") { session -> return "session2" }

        then:
        result1 == "session1"
        result2 == "session2"
    }

    void "test withNewSession with tenantId for non-DATABASE multitenancy"() {
        when:
        def result = datastore.withNewSession((Serializable) "someTenant") { session -> return "sessionTenant" }

        then:
        result == "sessionTenant"
    }

    void "test close handles exception"() {
        given:
        def ds = new HibernateDatastore(Collections.singletonMap(Settings.SETTING_DB_CREATE, "create-drop"), GHUBook) {
            @Override
            void destroy() throws Exception {
                // release the datastore first so the failure does not leak its SessionFactory
                super.destroy()
                throw new RuntimeException("destroy failed")
            }
        }
        
        when:
        ds.close()

        then:
        noExceptionThrown()

        cleanup:
        ds.close()
    }
    
    void "test constructors"() {
        given:
        def configMap = new HashMap<>(manager.grailsConfig)
        configMap.put("dataSource.url", "jdbc:h2:mem:grailsDB-constructors;LOCK_TIMEOUT=10000") // avoid clash with datastore
        org.springframework.core.env.PropertyResolver propertyResolver = org.grails.datastore.mapping.core.DatastoreUtils.createPropertyResolver(configMap)
        def dataSource = datastore.dataSource
        def eventPublisher = datastore.applicationEventPublisher as org.grails.datastore.gorm.events.ConfigurableApplicationEventPublisher
        Package pkg = String.getPackage()
        
        when: "Constructor with EventPublisher and Classes"
        def ds1 = new HibernateDatastore(propertyResolver, eventPublisher, GHUBook)
        then:
        ds1 != null
        ds1.close()

        when: "Constructor with DataSource, EventPublisher and Classes"
        def ds2 = new HibernateDatastore(dataSource, propertyResolver, eventPublisher, GHUBook)
        then:
        ds2 != null
        ds2.close()

        when: "Constructor with EventPublisher and Packages"
        def ds3 = new HibernateDatastore(propertyResolver, eventPublisher, pkg)
        then:
        ds3 != null
        ds3.close()

        when: "Constructor with DataSource, EventPublisher and Packages"
        def ds4 = new HibernateDatastore(dataSource, propertyResolver, eventPublisher, pkg)
        then:
        ds4 != null
        ds4.close()

        when: "Constructor with Configuration Map and Packages"
        def ds5 = new HibernateDatastore(configMap, pkg)
        then:
        ds5 != null
        ds5.close()
        
        when: "Constructor with Packages only"
        def ds6 = new HibernateDatastore(pkg)
        then:
        ds6 != null
        ds6.close()
        
        when: "Constructor with MappingContext, SessionFactory, PropertyResolver, ApplicationContext, dataSourceName"
        def ds7 = new HibernateDatastore(datastore.mappingContext, datastore.sessionFactory, propertyResolver, datastore.applicationContext, "default")
        then:
        ds7 != null
        ds7.close()
        
        when: "Constructor with MappingContext, SessionFactory, PropertyResolver"
        def ds8 = new HibernateDatastore(datastore.mappingContext, datastore.sessionFactory, propertyResolver)
        then:
        ds8 != null
        ds8.close()
    }

    void "test setMessageSource"() {
        when:
        datastore.setMessageSource(Mock(org.springframework.context.MessageSource))

        then:
        noExceptionThrown()
    }
}

@Entity
class GHUBook {
    Long id
    String title
}
