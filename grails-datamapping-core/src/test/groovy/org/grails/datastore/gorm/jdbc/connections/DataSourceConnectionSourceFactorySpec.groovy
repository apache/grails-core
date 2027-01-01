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
package org.grails.datastore.gorm.jdbc.connections

import com.zaxxer.hikari.HikariDataSource
import groovy.util.ConfigObject
import org.grails.datastore.gorm.jdbc.connections.internal.DataSourceConnectionConfiguration
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.exceptions.ConfigurationException
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.springframework.core.convert.ConversionException
import org.springframework.core.convert.converter.Converter
import org.springframework.core.convert.support.DefaultConversionService
import org.springframework.core.env.CompositePropertySource
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.MutablePropertySources
import org.springframework.core.env.PropertySource
import org.springframework.core.env.PropertySourcesPropertyResolver
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy
import spock.lang.Specification

import javax.sql.DataSource


class DataSourceConnectionSourceFactorySpec extends Specification {

    void "create binds flattened default data source pool properties from the Spring Environment"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:factoryEnvironmentTest',
                'dataSource.driverClassName': 'org.h2.Driver',
                'dataSource.username': 'sa',
                'dataSource.password': '',
                'dataSource.type': 'com.zaxxer.hikari.HikariDataSource',
                'dataSource.properties.maximumPoolSize': 16,
                'dataSource.properties.minimumIdle': 8,
                'dataSource.properties.connectionTimeout': 2000,
                'dataSource.properties.dataSourceProperties.connectionCollation': 'utf8mb4_unicode_ci'
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        connectionSource.settings.url == 'jdbc:h2:mem:factoryEnvironmentTest'
        connectionSource.settings.username == 'sa'
        connectionSource.settings.password == ''
        connectionSource.source instanceof TransactionAwareDataSourceProxy
        def lazyDataSource = ((TransactionAwareDataSourceProxy) connectionSource.source).targetDataSource
        lazyDataSource instanceof LazyConnectionDataSourceProxy
        def dataSource = ((LazyConnectionDataSourceProxy) lazyDataSource).targetDataSource
        dataSource instanceof HikariDataSource
        dataSource.maximumPoolSize == 16
        dataSource.minimumIdle == 8
        dataSource.connectionTimeout == 2000
        dataSource.dataSourceProperties.getProperty('connectionCollation') == 'utf8mb4_unicode_ci'

        cleanup:
        connectionSource?.close()
    }

    void "create binds flattened named data source pool properties from the Spring Environment"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSources.secondary.url': 'jdbc:h2:mem:factoryNamedEnvironmentTest',
                'dataSources.secondary.type': HikariDataSource.name,
                'dataSources.secondary.properties.maximumPoolSize': 24
        ]))

        when:
        def connectionSource = factory.create('secondary', environment)

        then:
        connectionSource.name == 'secondary'
        def dataSource = unwrap(connectionSource.source)
        dataSource instanceof HikariDataSource
        dataSource.maximumPoolSize == 24

        cleanup:
        connectionSource?.close()
    }

    void "create uses the highest precedence Spring property source for pool properties"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:factoryPrecedenceTest',
                'dataSource.type': HikariDataSource.name,
                'dataSource.properties.maximumPoolSize': 16,
                'dataSource.properties.minimumIdle': 8
        ]))
        environment.propertySources.addFirst(new MapPropertySource('override', [
                'dataSource.properties.maximumPoolSize': 32
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        def dataSource = unwrap(connectionSource.source)
        dataSource instanceof HikariDataSource
        dataSource.maximumPoolSize == 32
        dataSource.minimumIdle == 8

        cleanup:
        connectionSource?.close()
    }

    void "create keeps a higher precedence scalar over a lower flattened descendant"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('low', [
                'dataSource.url': 'jdbc:h2:mem:factoryScalarPrecedenceTest',
                'dataSource.type': HikariDataSource.name,
                'dataSource.properties.dataSourceProperties.foo.x': 'low',
                'dataSource.properties.foo.x': 'low',
                'dataSource.properties.maximumPoolSize.nested': '${unresolvedLowerPoolSize}'
        ]))
        environment.propertySources.addFirst(new MapPropertySource('high', [
                'dataSource.properties.dataSourceProperties.foo': 'bar',
                'dataSource.properties.foo': 'bar',
                'dataSource.properties.maximumPoolSize': 50
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        connectionSource.settings.properties == [maximumPoolSize: 50, dataSourceProperties: [foo: 'bar'], foo: 'bar']
        def dataSource = unwrap(connectionSource.source)
        dataSource.maximumPoolSize == 50
        dataSource.dataSourceProperties.getProperty('foo') == 'bar'
        !dataSource.dataSourceProperties.containsKey('foo.x')

        cleanup:
        connectionSource?.close()
    }

    void "create does not merge a direct properties map when a flattened descendant exists"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('low', [
                'dataSource.url': 'jdbc:h2:mem:factoryUnmergedMapTest',
                'dataSource.type': HikariDataSource.name,
                'dataSource.properties': [maximumPoolSize: 20, minimumIdle: 2]
        ]))
        environment.propertySources.addFirst(new MapPropertySource('high', [
                'dataSource.properties.maximumPoolSize': 50
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        connectionSource.settings.properties == [maximumPoolSize: 50]
        unwrap(connectionSource.source).maximumPoolSize == 50

        cleanup:
        connectionSource?.close()
    }

    void "create collects indexed pool properties into a list in numeric order"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application', [
                'dataSource.url': 'jdbc:h2:mem:factoryIndexedPropertiesTest',
                'dataSource.type': ListDataSource.name,
                'dataSource.properties.connectionInitSqls[1]': 'SET B=2',
                'dataSource.properties.connectionInitSqls[0]': 'SET A=1'
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        connectionSource.settings.properties == [connectionInitSqls: ['SET A=1', 'SET B=2']]
        unwrap(connectionSource.source).connectionInitSqls == ['SET A=1', 'SET B=2']

        cleanup:
        connectionSource?.close()
    }

    void "create still binds an existing nested properties map from DatastoreUtils"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def dataSourceConfig = new ConfigObject()
        dataSourceConfig.putAll([
                url: 'jdbc:h2:mem:factoryNestedMapTest',
                type: HikariDataSource,
                properties: [maximumPoolSize: 20]
        ])
        def applicationConfig = new ConfigObject()
        applicationConfig.put('dataSource', dataSourceConfig)
        def config = DatastoreUtils.createPropertyResolver(applicationConfig)

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, config)

        then:
        config.getProperty('dataSource.properties', Map) == [maximumPoolSize: 20]
        def dataSource = unwrap(connectionSource.source)
        dataSource instanceof HikariDataSource
        dataSource.maximumPoolSize == 20

        cleanup:
        connectionSource?.close()
    }

    void "create rebuilds flattened properties when the direct map is #directValue and conversion fails is #conversionFails"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        if (conversionFails) {
            environment.conversionService = new DefaultConversionService()
            environment.conversionService.addConverter(String, Map, { String value ->
                throw new IllegalArgumentException('Cannot convert value to a map')
            } as Converter<String, Map>)
        }
        environment.propertySources.addFirst(new MapPropertySource('application', [
                'dataSource.url': 'jdbc:h2:mem:factoryMapFallbackTest',
                'dataSource.type': HikariDataSource.name,
                'dataSource.properties': directValue,
                'dataSource.properties.maximumPoolSize': '${poolSize}',
                'poolSize': 16,
                'dataSource.propertiesFoo.maximumPoolSize': 99,
                'dataSource.properties.dataSourceProperties.connectionCollation': 'utf8mb4_unicode_ci',
                'dataSource.properties.dataSourceProperties.empty': '',
                'dataSource.properties.dataSourceProperties.absent': null
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        connectionSource.settings.properties == [
                maximumPoolSize: '16',
                dataSourceProperties: [connectionCollation: 'utf8mb4_unicode_ci', empty: '']
        ]
        def dataSource = unwrap(connectionSource.source)
        dataSource instanceof HikariDataSource
        dataSource.maximumPoolSize == 16
        dataSource.dataSourceProperties.getProperty('connectionCollation') == 'utf8mb4_unicode_ci'
        dataSource.dataSourceProperties.getProperty('empty') == ''
        !dataSource.dataSourceProperties.containsKey('absent')

        cleanup:
        connectionSource?.close()

        where:
        directValue | conversionFails
        null        | false
        [:]         | false
        'not a map' | false
        'not a map' | true
    }

    void "create binds flattened pool size when the exact properties path is an unresolved placeholder"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application', [
                'dataSource.url': 'jdbc:h2:mem:factoryMissingExactPath',
                'dataSource.type': HikariDataSource.name,
                'dataSource.properties': '${missing}',
                'dataSource.properties.maximumPoolSize': 16
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        connectionSource.settings.properties == [maximumPoolSize: 16]
        unwrap(connectionSource.source).maximumPoolSize == 16

        cleanup:
        connectionSource?.close()
    }

    void "create does not invoke a string to map converter when a flattened descendant exists"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        def invoked = []
        environment.conversionService = new DefaultConversionService()
        environment.conversionService.addConverter(String, Map, { String value ->
            invoked.add(value)
            throw new IllegalArgumentException('Cannot convert value to a map')
        } as Converter<String, Map>)
        environment.propertySources.addFirst(new MapPropertySource('application', [
                'dataSource.url': 'jdbc:h2:mem:factoryConverterSkipped',
                'dataSource.type': HikariDataSource.name,
                'dataSource.properties': 'not a map',
                'dataSource.properties.maximumPoolSize': 16
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        invoked.empty
        connectionSource.settings.properties == [maximumPoolSize: 16]
        unwrap(connectionSource.source).maximumPoolSize == 16

        cleanup:
        connectionSource?.close()
    }

    void "create binds a map-valued descendant without forcing it to a string"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application', [
                'dataSource.url': 'jdbc:h2:mem:factoryMapDescendantTest',
                'dataSource.type': HikariDataSource.name,
                'dataSource.properties.maximumPoolSize': 16,
                'dataSource.properties.dataSourceProperties': [connectionCollation: 'utf8mb4_unicode_ci', empty: '']
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        connectionSource.settings.properties.maximumPoolSize == 16
        connectionSource.settings.properties.dataSourceProperties == [connectionCollation: 'utf8mb4_unicode_ci', empty: '']
        def dataSource = unwrap(connectionSource.source)
        dataSource instanceof HikariDataSource
        dataSource.maximumPoolSize == 16
        dataSource.dataSourceProperties.getProperty('connectionCollation') == 'utf8mb4_unicode_ci'
        dataSource.dataSourceProperties.getProperty('empty') == ''

        cleanup:
        connectionSource?.close()
    }

    void "create rejects a non-map properties value when no flattened properties exist"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application', [
                'dataSource.url': 'jdbc:h2:mem:factoryInvalidPropertiesTest',
                'dataSource.properties': 'not a map'
        ]))

        when:
        factory.create(ConnectionSource.DEFAULT, environment)

        then:
        thrown(ConfigurationException)
    }

    void "create resolves settings for the default data source from the 'dataSource' prefix"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def config = DatastoreUtils.createPropertyResolver([
                'dataSource.url'    : 'jdbc:h2:mem:factoryDefaultTest;DB_CLOSE_DELAY=-1',
                'dataSource.lazy'   : 'false',
                'dataSource.transactionAware': 'false'
        ])

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, config)

        then:
        connectionSource.name == ConnectionSource.DEFAULT
        connectionSource.settings.url == 'jdbc:h2:mem:factoryDefaultTest;DB_CLOSE_DELAY=-1'
        connectionSource.settings.properties.isEmpty()
        connectionSource.source != null

        cleanup:
        connectionSource?.close()
    }

    void "create resolves settings for a named data source from the 'dataSources.<name>' prefix"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def config = DatastoreUtils.createPropertyResolver([
                'dataSources.secondary.url'          : 'jdbc:h2:mem:factoryNamedTest;DB_CLOSE_DELAY=-1',
                'dataSources.secondary.lazy'          : 'false',
                'dataSources.secondary.transactionAware': 'false'
        ])

        when:
        def connectionSource = factory.create('secondary', config)

        then:
        connectionSource.name == 'secondary'
        connectionSource.settings.url == 'jdbc:h2:mem:factoryNamedTest;DB_CLOSE_DELAY=-1'

        cleanup:
        connectionSource?.close()
    }

    void "create(name, settings) wraps the built DataSource with lazy and transaction-aware proxies when configured"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def settings = new DataSourceSettings(
                url: 'jdbc:h2:mem:factoryProxyTest;DB_CLOSE_DELAY=-1',
                lazy: true,
                transactionAware: true)

        when:
        def connectionSource = factory.create('default', settings)

        then:
        connectionSource.source instanceof TransactionAwareDataSourceProxy
        ((TransactionAwareDataSourceProxy) connectionSource.source).targetDataSource instanceof LazyConnectionDataSourceProxy

        cleanup:
        connectionSource?.close()
    }

    void "create(name, settings) does not wrap the DataSource when lazy and transactionAware are disabled"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def settings = new DataSourceSettings(
                url: 'jdbc:h2:mem:factoryNoProxyTest;DB_CLOSE_DELAY=-1',
                lazy: false,
                transactionAware: false)

        when:
        def connectionSource = factory.create('default', settings)

        then:
        !(connectionSource.source instanceof TransactionAwareDataSourceProxy)
        !(connectionSource.source instanceof LazyConnectionDataSourceProxy)

        cleanup:
        connectionSource?.close()
    }

    void "create resolves flattened qualified default settings from the Spring Environment"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSources.dataSource.url': 'jdbc:h2:mem:factoryFlattenedQualifiedDefault;DB_CLOSE_DELAY=-1',
                'dataSources.dataSource.transactionAware': false,
                'dataSources.books.url': 'jdbc:h2:mem:factoryFlattenedQualifiedBooks;DB_CLOSE_DELAY=-1'
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        connectionSource.name == ConnectionSource.DEFAULT
        connectionSource.settings.url == 'jdbc:h2:mem:factoryFlattenedQualifiedDefault;DB_CLOSE_DELAY=-1'
        !connectionSource.settings.transactionAware
        connectionSource.settings.lazy
        connectionSource.source instanceof LazyConnectionDataSourceProxy
        !(connectionSource.source instanceof TransactionAwareDataSourceProxy)

        cleanup:
        connectionSource?.close()
    }

    void "create resolves qualified default settings from SystemEnvironmentPropertySource"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new SystemEnvironmentPropertySource('testEnv', [
                'DATASOURCES_DATASOURCE_URL': 'jdbc:h2:mem:factorySysEnvQualifiedDefault;DB_CLOSE_DELAY=-1',
                'DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false'
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        connectionSource.name == ConnectionSource.DEFAULT
        connectionSource.settings.url == 'jdbc:h2:mem:factorySysEnvQualifiedDefault;DB_CLOSE_DELAY=-1'
        !connectionSource.settings.transactionAware
        connectionSource.source instanceof LazyConnectionDataSourceProxy
        !(connectionSource.source instanceof TransactionAwareDataSourceProxy)

        cleanup:
        connectionSource?.close()
    }

    void "create resolves qualified default settings across a CompositePropertySource with a non-enumerable child"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        def nonEnumerable = new PropertySource<Map<String, Object>>('nonEnumerable', [
                'dataSources.dataSource.url': 'jdbc:h2:mem:factoryCompositeQualifiedDefault;DB_CLOSE_DELAY=-1',
                'dataSources.dataSource.transactionAware': false
        ]) {
            @Override
            Object getProperty(String name) {
                getSource().get(name)
            }
        }
        def composite = new CompositePropertySource('composite')
        composite.addPropertySource(nonEnumerable)
        composite.addPropertySource(new MapPropertySource('sibling', [
                'dataSource.url': 'jdbc:h2:mem:factoryCompositeUnusedDefault;DB_CLOSE_DELAY=-1'
        ]))
        environment.propertySources.addFirst(composite)

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        connectionSource.settings.url == 'jdbc:h2:mem:factoryCompositeQualifiedDefault;DB_CLOSE_DELAY=-1'
        !connectionSource.settings.transactionAware
        connectionSource.source instanceof LazyConnectionDataSourceProxy
        !(connectionSource.source instanceof TransactionAwareDataSourceProxy)

        cleanup:
        connectionSource?.close()
    }

    void "create propagates malformed dataSources.dataSource instead of falling back to dataSource"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSources.dataSource': 'not a map',
                'dataSource.url': 'jdbc:h2:mem:factoryMalformedFallback;DB_CLOSE_DELAY=-1'
        ]))

        when:
        factory.create(ConnectionSource.DEFAULT, environment)

        then:
        thrown(ConversionException)
    }

    void "create inherits default proxy and pool settings for a named data source and honors named overrides"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:factoryInheritDefault;DB_CLOSE_DELAY=-1',
                'dataSource.transactionAware': false,
                'dataSource.lazy': false,
                'dataSource.type': HikariDataSource.name,
                'dataSources.books.url': 'jdbc:h2:mem:factoryInheritBooks;DB_CLOSE_DELAY=-1',
                'dataSources.txOverride.url': 'jdbc:h2:mem:factoryInheritTxOverride;DB_CLOSE_DELAY=-1',
                'dataSources.txOverride.transactionAware': true
        ]))

        when:
        def books = factory.create('books', environment)
        def txOverride = factory.create('txOverride', environment)

        then:
        books.settings.url == 'jdbc:h2:mem:factoryInheritBooks;DB_CLOSE_DELAY=-1'
        !books.settings.transactionAware
        !books.settings.lazy
        books.source instanceof HikariDataSource
        ((HikariDataSource) books.source).jdbcUrl == 'jdbc:h2:mem:factoryInheritBooks;DB_CLOSE_DELAY=-1'
        txOverride.settings.transactionAware
        txOverride.source instanceof TransactionAwareDataSourceProxy

        cleanup:
        books?.close()
        txOverride?.close()
    }

    void "create inherits qualified default data source settings for a named data source"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSources.dataSource.url': 'jdbc:h2:mem:factoryQualifiedInheritDefault;DB_CLOSE_DELAY=-1',
                'dataSources.dataSource.transactionAware': false,
                'dataSources.books.url': 'jdbc:h2:mem:factoryQualifiedInheritBooks;DB_CLOSE_DELAY=-1'
        ]))

        when:
        def books = factory.create('books', environment)

        then:
        books.settings.url == 'jdbc:h2:mem:factoryQualifiedInheritBooks;DB_CLOSE_DELAY=-1'
        !books.settings.transactionAware
        books.settings.lazy
        books.source instanceof LazyConnectionDataSourceProxy
        !(books.source instanceof TransactionAwareDataSourceProxy)

        cleanup:
        books?.close()
    }

    void "create does not copy default credentials to a named data source with a different URL"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:factoryCredMain;DB_CLOSE_DELAY=-1',
                'dataSource.username': 'mainuser',
                'dataSource.password': 'mainpass',
                'dataSources.books.url': 'jdbc:h2:mem:factoryCredBooks;DB_CLOSE_DELAY=-1',
                'dataSources.books.pooled': false,
                'dataSources.books.lazy': false,
                'dataSources.books.transactionAware': false
        ]))

        when:
        def books = factory.create('books', environment)
        String actualUser = books.source.connection.withCloseable { it.metaData.userName }

        then:
        books.settings.url == 'jdbc:h2:mem:factoryCredBooks;DB_CLOSE_DELAY=-1'
        books.settings.username == null
        books.settings.password == null
        actualUser?.toUpperCase(Locale.ROOT) != 'MAINUSER'

        cleanup:
        books?.close()
    }

    void "create does not redirect an explicitly configured named JDBC connection to a default jndiName"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.jndiName': 'java:comp/env/jdbc/mainOnly',
                'dataSources.books.url': 'jdbc:h2:mem:factoryJndiBoundaryBooks;DB_CLOSE_DELAY=-1',
                'dataSources.books.pooled': false,
                'dataSources.books.lazy': false,
                'dataSources.books.transactionAware': false
        ]))

        when:
        def books = factory.create('books', environment)
        String actualUrl = books.source.connection.withCloseable { it.metaData.URL }

        then:
        books.settings.jndiName == null
        books.settings.url == 'jdbc:h2:mem:factoryJndiBoundaryBooks;DB_CLOSE_DELAY=-1'
        actualUrl.toLowerCase(Locale.ROOT).contains('factoryjndiboundarybooks')

        cleanup:
        books?.close()
    }

    void "create preserves nested named dataSource proxy settings over inherited default proxy settings"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:factoryNestedMain;DB_CLOSE_DELAY=-1',
                'dataSource.transactionAware': false,
                'dataSources.books.dataSource.url': 'jdbc:h2:mem:factoryNestedBooks;DB_CLOSE_DELAY=-1',
                'dataSources.books.dataSource.transactionAware': true
        ]))

        when:
        def books = factory.create('books', environment)

        then:
        books.settings.url == 'jdbc:h2:mem:factoryNestedBooks;DB_CLOSE_DELAY=-1'
        books.settings.transactionAware
        books.source instanceof TransactionAwareDataSourceProxy

        cleanup:
        books?.close()
    }

    void "create preserves configured dataSource.url when a single qualified environment override is set"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': "jdbc:h2:mem:mainUrlPreserved_${key};DB_CLOSE_DELAY=-1",
                'dataSource.transactionAware': baseTransactionAware
        ]))
        environment.propertySources.addFirst(new SystemEnvironmentPropertySource('testSysEnv', envOverrides))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)
        String actualUrl = connectionSource.source.connection.withCloseable { it.metaData.URL }

        then:
        connectionSource.settings.url == "jdbc:h2:mem:mainUrlPreserved_${key};DB_CLOSE_DELAY=-1"
        actualUrl.toLowerCase(Locale.ROOT).contains("mainurlpreserved_${key}".toLowerCase(Locale.ROOT))
        !actualUrl.toLowerCase(Locale.ROOT).contains('grailsdb')
        connectionSource.source instanceof LazyConnectionDataSourceProxy
        !(connectionSource.source instanceof TransactionAwareDataSourceProxy)

        cleanup:
        connectionSource?.close()

        where:
        key           | baseTransactionAware | envOverrides
        'poolProp'    | false                | ['DATASOURCES_DATASOURCE_PROPERTIES_MAXIMUMPOOLSIZE': '5']
        'txSame'      | false                | ['DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false']
        'txOverride'  | true                 | ['DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false']
        'backupNamed' | false                | ['DATASOURCES_DATASOURCE_BACKUP_URL': 'jdbc:h2:mem:backupShouldNotMatch']
    }

    void "create reads proxy and url settings from a direct map at dataSources.dataSource"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('directMap', [
                'dataSources.dataSource': [
                        url: 'jdbc:h2:mem:factoryDirectParentMap;DB_CLOSE_DELAY=-1',
                        transactionAware: false
                ]
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        connectionSource.settings.url == 'jdbc:h2:mem:factoryDirectParentMap;DB_CLOSE_DELAY=-1'
        !connectionSource.settings.transactionAware
        connectionSource.source instanceof LazyConnectionDataSourceProxy
        !(connectionSource.source instanceof TransactionAwareDataSourceProxy)

        cleanup:
        connectionSource?.close()
    }

    void "create respects property-source precedence between a higher-priority direct map and lower-priority flattened keys"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('devFlattened', [
                'dataSources.dataSource.url': 'jdbc:h2:mem:devFlattened;DB_CLOSE_DELAY=-1',
                'dataSources.dataSource.transactionAware': true
        ]))
        environment.propertySources.addFirst(new MapPropertySource('prodMap', [
                'dataSources.dataSource': [
                        url: 'jdbc:h2:mem:prodDirectMap;DB_CLOSE_DELAY=-1',
                        transactionAware: false
                ]
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)

        then:
        connectionSource.settings.url == 'jdbc:h2:mem:prodDirectMap;DB_CLOSE_DELAY=-1'
        !connectionSource.settings.transactionAware
        connectionSource.source instanceof LazyConnectionDataSourceProxy

        cleanup:
        connectionSource?.close()
    }

    void "create resolves nested named dataSource settings inside a direct parent map"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('directNamedMap', [
                'dataSource.url': 'jdbc:h2:mem:directNamedMain;DB_CLOSE_DELAY=-1',
                'dataSource.transactionAware': true,
                'dataSources.books': [
                        dataSource: [
                                url: 'jdbc:h2:mem:directNamedBooks;DB_CLOSE_DELAY=-1',
                                transactionAware: false
                        ]
                ]
        ]))

        when:
        def books = factory.create('books', environment)

        then:
        books.settings.url == 'jdbc:h2:mem:directNamedBooks;DB_CLOSE_DELAY=-1'
        !books.settings.transactionAware
        books.source instanceof LazyConnectionDataSourceProxy

        cleanup:
        books?.close()
    }

    void "create applies dotted qualified pool property override while preserving dataSource.url"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:mainWithQualPoolProp;DB_CLOSE_DELAY=-1',
                'dataSource.type': HikariDataSource.name,
                'dataSource.transactionAware': false,
                'dataSources.dataSource.properties.maximumPoolSize': 5
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)
        def dataSource = unwrap(connectionSource.source)

        then:
        connectionSource.settings.url == 'jdbc:h2:mem:mainWithQualPoolProp;DB_CLOSE_DELAY=-1'
        !connectionSource.settings.transactionAware
        connectionSource.source instanceof LazyConnectionDataSourceProxy
        dataSource instanceof HikariDataSource
        ((HikariDataSource) dataSource).maximumPoolSize == 5

        cleanup:
        connectionSource?.close()
    }

    void "create applies qualified SystemEnvironmentPropertySource pool override while preserving dataSource.url"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:mainSysEnvPoolProp;DB_CLOSE_DELAY=-1',
                'dataSource.type': HikariDataSource.name,
                'dataSource.transactionAware': false
        ]))
        environment.propertySources.addFirst(new SystemEnvironmentPropertySource('testSysEnv', [
                'DATASOURCES_DATASOURCE_PROPERTIES_MAXIMUMPOOLSIZE': '5'
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)
        def dataSource = unwrap(connectionSource.source)

        then:
        connectionSource.settings.url == 'jdbc:h2:mem:mainSysEnvPoolProp;DB_CLOSE_DELAY=-1'
        !connectionSource.settings.transactionAware
        connectionSource.source instanceof LazyConnectionDataSourceProxy
        dataSource instanceof HikariDataSource
        ((HikariDataSource) dataSource).maximumPoolSize == 5

        cleanup:
        connectionSource?.close()
    }

    void "create strips credentials and jndiName even when an explicit DataSourceSettings fallback is passed"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSources.books.url': 'jdbc:h2:mem:explicitFallbackBooks;DB_CLOSE_DELAY=-1',
                'dataSources.books.pooled': false
        ]))
        def explicitFallback = new DataSourceSettings(
                url: 'jdbc:h2:mem:explicitFallbackMain;DB_CLOSE_DELAY=-1',
                username: 'mainuser',
                password: 'mainpass',
                jndiName: 'java:comp/env/jdbc/mainOnly',
                transactionAware: false,
                lazy: true)

        when:
        def books = factory.create('books', environment, explicitFallback)
        String actualUser = books.source.connection.withCloseable { it.metaData.userName }

        then:
        books.settings.url == 'jdbc:h2:mem:explicitFallbackBooks;DB_CLOSE_DELAY=-1'
        books.settings.username == null
        books.settings.password == null
        books.settings.jndiName == null
        !books.settings.transactionAware
        books.source instanceof LazyConnectionDataSourceProxy
        actualUser?.toUpperCase(Locale.ROOT) != 'MAINUSER'

        cleanup:
        books?.close()
    }

    void "create clears base jndiName and credentials when qualified dataSources.dataSource specifies a new JDBC URL"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.jndiName': 'java:comp/env/jdbc/legacyMain',
                'dataSource.username': 'mainuser',
                'dataSource.password': 'mainpass',
                'dataSources.dataSource.url': 'jdbc:h2:mem:qualifiedSupersedesJndi;DB_CLOSE_DELAY=-1',
                'dataSources.dataSource.pooled': false,
                'dataSources.dataSource.lazy': false,
                'dataSources.dataSource.transactionAware': false
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)
        String actualUrl = connectionSource.source.connection.withCloseable { it.metaData.URL }
        String actualUser = connectionSource.source.connection.withCloseable { it.metaData.userName }

        then:
        connectionSource.settings.jndiName == null
        connectionSource.settings.username == null
        connectionSource.settings.password == null
        connectionSource.settings.url == 'jdbc:h2:mem:qualifiedSupersedesJndi;DB_CLOSE_DELAY=-1'
        actualUrl.toLowerCase(Locale.ROOT).contains('qualifiedsupersedesjndi')
        actualUser?.toUpperCase(Locale.ROOT) != 'MAINUSER'

        cleanup:
        connectionSource?.close()
    }

    void "create respects higher-priority nested map over lower-priority named parent map and resolves root dataSources map"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def nestedEnv = new StandardEnvironment()
        nestedEnv.propertySources.addFirst(new MapPropertySource('low', [
                'dataSources.books': [
                        dataSource: [
                                url: 'jdbc:h2:mem:lowNestedBooks;DB_CLOSE_DELAY=-1',
                                transactionAware: true
                        ]
                ]
        ]))
        nestedEnv.propertySources.addFirst(new MapPropertySource('high', [
                'dataSources.books.dataSource': [
                        url: 'jdbc:h2:mem:highNestedBooks;DB_CLOSE_DELAY=-1',
                        transactionAware: false
                ]
        ]))
        def rootMapEnv = new StandardEnvironment()
        rootMapEnv.propertySources.addFirst(new MapPropertySource('root', [
                'dataSources': [
                        books: [
                                url: 'jdbc:h2:mem:rootMapBooks;DB_CLOSE_DELAY=-1',
                                transactionAware: false
                        ]
                ]
        ]))

        when:
        def highBooks = factory.create('books', nestedEnv)
        def rootBooks = factory.create('books', rootMapEnv)

        then:
        highBooks.settings.url == 'jdbc:h2:mem:highNestedBooks;DB_CLOSE_DELAY=-1'
        !highBooks.settings.transactionAware
        highBooks.source instanceof LazyConnectionDataSourceProxy
        rootBooks.settings.url == 'jdbc:h2:mem:rootMapBooks;DB_CLOSE_DELAY=-1'
        !rootBooks.settings.transactionAware
        rootBooks.source instanceof LazyConnectionDataSourceProxy

        cleanup:
        highBooks?.close()
        rootBooks?.close()
    }

    void "create sanitizes base properties credentials and nested driver credentials when qualified dataSources.dataSource changes URL"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:basePropCreds;DB_CLOSE_DELAY=-1',
                'dataSource.type': HikariDataSource.name,
                'dataSource.properties.username': 'mainuser',
                'dataSource.properties.password': 'mainpass',
                'dataSource.properties.connectionTimeout': 3000,
                'dataSource.properties.dataSourceProperties.user': 'mainuser',
                'dataSource.properties.dataSourceProperties.password': 'mainpass',
                'dataSource.properties.dataSourceProperties.cachePrepStmts': 'true',
                'dataSources.dataSource.url': 'jdbc:h2:mem:qualifiedNewUrlCreds;DB_CLOSE_DELAY=-1',
                'dataSources.dataSource.lazy': false,
                'dataSources.dataSource.transactionAware': false,
                'dataSources.dataSource.properties.maximumPoolSize': 5
        ]))

        when:
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)
        HikariDataSource hikari = (HikariDataSource) connectionSource.source
        String actualUrl = hikari.connection.withCloseable { it.metaData.URL }
        String actualUser = hikari.connection.withCloseable { it.metaData.userName }

        then:
        hikari.username == null
        hikari.password == null
        hikari.maximumPoolSize == 5
        hikari.connectionTimeout == 3000
        hikari.dataSourceProperties.getProperty('user') == null
        hikari.dataSourceProperties.getProperty('password') == null
        hikari.dataSourceProperties.getProperty('cachePrepStmts') == 'true'
        actualUrl.toLowerCase(Locale.ROOT).contains('qualifiednewurlcreds')
        actualUser?.toUpperCase(Locale.ROOT) != 'MAINUSER'

        cleanup:
        connectionSource?.close()
    }

    void "create and product-type prediction resolve named and nested named maps from a non-ConfigurableEnvironment PropertyResolver"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def sources = new MutablePropertySources()
        sources.addFirst(new MapPropertySource('nonEnv', [
                'dataSources.books': [
                        url: 'jdbc:h2:mem:nonEnvBooks;DB_CLOSE_DELAY=-1',
                        transactionAware: false
                ],
                'dataSources.reports.dataSource': [
                        url: 'jdbc:h2:mem:nonEnvReports;DB_CLOSE_DELAY=-1',
                        transactionAware: false,
                        lazy: false,
                        type: HikariDataSource.name
                ]
        ]))
        def resolver = new PropertySourcesPropertyResolver(sources)

        when:
        def books = factory.create('books', resolver)
        def reports = factory.create('reports', resolver)

        then:
        DataSourceConnectionConfiguration.resolveProductType('books', resolver, getClass().classLoader) == LazyConnectionDataSourceProxy
        DataSourceConnectionConfiguration.resolveProductType('reports', resolver, getClass().classLoader) == HikariDataSource
        books.settings.url == 'jdbc:h2:mem:nonEnvBooks;DB_CLOSE_DELAY=-1'
        !books.settings.transactionAware
        books.source instanceof LazyConnectionDataSourceProxy
        reports.settings.url == 'jdbc:h2:mem:nonEnvReports;DB_CLOSE_DELAY=-1'
        !reports.settings.transactionAware
        !reports.settings.lazy
        reports.source instanceof HikariDataSource

        cleanup:
        books?.close()
        reports?.close()
    }

    void "create merges mixed flattened and map-backed pool properties per normalized key in precedence order"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def flattenedOverMap = new StandardEnvironment()
        flattenedOverMap.propertySources.addFirst(new MapPropertySource('low', [
                'dataSources.books': [
                        url: 'jdbc:h2:mem:mixedFlatOverMap;DB_CLOSE_DELAY=-1',
                        type: HikariDataSource.name,
                        properties: [
                                maximumPoolSize: 20,
                                connectionTimeout: 3000
                        ]
                ]
        ]))
        flattenedOverMap.propertySources.addFirst(new MapPropertySource('high', [
                'dataSources.books.properties.maximumPoolSize': 5
        ]))

        def mapOverFlattened = new StandardEnvironment()
        mapOverFlattened.propertySources.addFirst(new MapPropertySource('low', [
                'dataSources.books.url': 'jdbc:h2:mem:mixedMapOverFlat;DB_CLOSE_DELAY=-1',
                'dataSources.books.type': HikariDataSource.name,
                'dataSources.books.properties.maximumPoolSize': 20,
                'dataSources.books.properties.connectionTimeout': 4000
        ]))
        mapOverFlattened.propertySources.addFirst(new MapPropertySource('high', [
                'dataSources.books': [
                        properties: [
                                maximumPoolSize: 7
                        ]
                ]
        ]))

        when:
        def cs1 = factory.create('books', flattenedOverMap)
        def cs2 = factory.create('books', mapOverFlattened)
        HikariDataSource ds1 = (HikariDataSource) unwrap(cs1.source)
        HikariDataSource ds2 = (HikariDataSource) unwrap(cs2.source)

        then:
        ds1.maximumPoolSize == 5
        ds1.connectionTimeout == 3000
        ds2.maximumPoolSize == 7
        ds2.connectionTimeout == 4000

        cleanup:
        cs1?.close()
        cs2?.close()
    }

    void "create preserves precedence between equivalent SystemEnvironmentPropertySource pool property spellings"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:envSpellingPrecedence;DB_CLOSE_DELAY=-1',
                'dataSource.type': HikariDataSource.name
        ]))
        environment.propertySources.addFirst(new SystemEnvironmentPropertySource('lowEnv', [
                'DATASOURCES_DATASOURCE_PROPERTIES_MAXIMUMPOOLSIZE': '12'
        ]))
        environment.propertySources.addFirst(new SystemEnvironmentPropertySource('highEnv', [
                'DATASOURCES_DATASOURCE_PROPERTIES_MAXIMUM_POOL_SIZE': '5'
        ]))
        def prepared = DatastoreUtils.preparePropertyResolver(environment, 'dataSource', 'dataSources')

        when:
        def direct = factory.create(ConnectionSource.DEFAULT, environment)
        def fromPrepared = factory.create(ConnectionSource.DEFAULT, prepared)

        then:
        direct.settings.url == 'jdbc:h2:mem:envSpellingPrecedence;DB_CLOSE_DELAY=-1'
        ((HikariDataSource) unwrap(direct.source)).maximumPoolSize == 5
        fromPrepared.settings.url == 'jdbc:h2:mem:envSpellingPrecedence;DB_CLOSE_DELAY=-1'
        ((HikariDataSource) unwrap(fromPrepared.source)).maximumPoolSize == 5

        cleanup:
        direct?.close()
        fromPrepared?.close()
    }

    void "create detects destination URL change regardless of url vs jdbcUrl map insertion order"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        String sameUrl = 'jdbc:h2:mem:sameBaseUrl;DB_CLOSE_DELAY=-1'
        String otherUrl = 'jdbc:h2:mem:otherBaseUrl;DB_CLOSE_DELAY=-1'
        Map<String, Object> urlFirst = new LinkedHashMap<>()
        urlFirst.put('url', sameUrl)
        urlFirst.put('jdbcUrl', otherUrl)
        urlFirst.put('username', 'mainuser')
        urlFirst.put('password', 'mainpass')

        Map<String, Object> jdbcUrlFirst = new LinkedHashMap<>()
        jdbcUrlFirst.put('jdbcUrl', otherUrl)
        jdbcUrlFirst.put('url', sameUrl)
        jdbcUrlFirst.put('username', 'mainuser')
        jdbcUrlFirst.put('password', 'mainpass')

        def env1 = new StandardEnvironment()
        env1.propertySources.addFirst(new MapPropertySource('app', [
                'dataSource': [
                        url: sameUrl,
                        type: HikariDataSource.name,
                        username: 'mainuser',
                        password: 'mainpass',
                        properties: urlFirst
                ],
                'dataSources.dataSource.url': sameUrl,
                'dataSources.dataSource.lazy': false,
                'dataSources.dataSource.transactionAware': false
        ]))

        def env2 = new StandardEnvironment()
        env2.propertySources.addFirst(new MapPropertySource('app', [
                'dataSource': [
                        url: sameUrl,
                        type: HikariDataSource.name,
                        username: 'mainuser',
                        password: 'mainpass',
                        properties: jdbcUrlFirst
                ],
                'dataSources.dataSource.url': sameUrl,
                'dataSources.dataSource.lazy': false,
                'dataSources.dataSource.transactionAware': false
        ]))

        when:
        def cs1 = factory.create(ConnectionSource.DEFAULT, env1)
        def cs2 = factory.create(ConnectionSource.DEFAULT, env2)
        HikariDataSource ds1 = (HikariDataSource) cs1.source
        HikariDataSource ds2 = (HikariDataSource) cs2.source

        then:
        ds1.username == null
        ds1.password == null
        ds2.username == null
        ds2.password == null

        cleanup:
        cs1?.close()
        cs2?.close()
    }

    void "create honors higher-priority non-enumerable PropertySource override on pool properties"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('low', [
                'dataSources.books': [
                        url: 'jdbc:h2:mem:nonEnumPoolProps;DB_CLOSE_DELAY=-1',
                        type: HikariDataSource.name,
                        properties: [
                                maximumPoolSize: 20,
                                connectionTimeout: 3000
                        ]
                ]
        ]))
        Map<String, Object> nonEnumOverrides = [
                'dataSources.books.properties.maximumPoolSize': 5
        ]
        environment.propertySources.addFirst(new PropertySource<Map<String, Object>>('highNonEnum', nonEnumOverrides) {
            @Override
            Object getProperty(String name) {
                return getSource().get(name)
            }
        })

        when:
        def cs = factory.create('books', environment)
        HikariDataSource ds = (HikariDataSource) unwrap(cs.source)

        then:
        ds.maximumPoolSize == 5
        ds.connectionTimeout == 3000

        cleanup:
        cs?.close()
    }

    void "create merges nested dataSourceProperties per literal leaf key across map and flattened sources"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def mapOverMap = new StandardEnvironment()
        mapOverMap.propertySources.addFirst(new MapPropertySource('low', [
                'dataSources.books': [
                        url: 'jdbc:h2:mem:nestedDriverMapOverMap;DB_CLOSE_DELAY=-1',
                        type: HikariDataSource.name,
                        properties: [
                                dataSourceProperties: [
                                        prepStmtCacheSize: '100',
                                        cachePrepStmts: 'true'
                                ]
                        ]
                ]
        ]))
        mapOverMap.propertySources.addFirst(new MapPropertySource('high', [
                'dataSources.books': [
                        properties: [
                                dataSourceProperties: [
                                        prepStmtCacheSize: '500'
                                ]
                        ]
                ]
        ]))

        def flatOverMap = new StandardEnvironment()
        flatOverMap.propertySources.addFirst(new MapPropertySource('low', [
                'dataSources.books': [
                        url: 'jdbc:h2:mem:nestedDriverFlatOverMap;DB_CLOSE_DELAY=-1',
                        type: HikariDataSource.name,
                        properties: [
                                dataSourceProperties: [
                                        prepStmtCacheSize: '100',
                                        cachePrepStmts: 'true'
                                ]
                        ]
                ]
        ]))
        flatOverMap.propertySources.addFirst(new MapPropertySource('high', [
                'dataSources.books.properties.dataSourceProperties.prepStmtCacheSize': '750'
        ]))

        when:
        def cs1 = factory.create('books', mapOverMap)
        def cs2 = factory.create('books', flatOverMap)
        HikariDataSource ds1 = (HikariDataSource) unwrap(cs1.source)
        HikariDataSource ds2 = (HikariDataSource) unwrap(cs2.source)

        then:
        ds1.dataSourceProperties.getProperty('prepStmtCacheSize') == '500'
        ds1.dataSourceProperties.getProperty('cachePrepStmts') == 'true'
        ds2.dataSourceProperties.getProperty('prepStmtCacheSize') == '750'
        ds2.dataSourceProperties.getProperty('cachePrepStmts') == 'true'

        cleanup:
        cs1?.close()
        cs2?.close()
    }

    void "create preserves scalar vs map representation precedence for nested driver properties"() {
        given:
        def scalarOverMap = new StandardEnvironment()
        scalarOverMap.propertySources.addFirst(new MapPropertySource('low', [
                'dataSources.books': [
                        url: 'jdbc:h2:mem:scalarOverMapDriver;DB_CLOSE_DELAY=-1',
                        properties: [
                                connectionProperties: [ssl: 'false']
                        ]
                ],
                'dataSources.books.properties.connectionProperties.timeout': '30'
        ]))
        scalarOverMap.propertySources.addFirst(new MapPropertySource('high', [
                'dataSources.books': [
                        properties: [
                                connectionProperties: 'ssl=true'
                        ]
                ]
        ]))

        def mapOverScalar = new StandardEnvironment()
        mapOverScalar.propertySources.addFirst(new MapPropertySource('low', [
                'dataSources.books': [
                        url: 'jdbc:h2:mem:mapOverScalarDriver;DB_CLOSE_DELAY=-1',
                        properties: [
                                connectionProperties: 'ssl=false'
                        ]
                ]
        ]))
        mapOverScalar.propertySources.addFirst(new MapPropertySource('high', [
                'dataSources.books': [
                        properties: [
                                connectionProperties: [ssl: 'true']
                        ]
                ]
        ]))

        when:
        def settings1 = DataSourceConnectionConfiguration.buildNamedSettings('books', scalarOverMap, null)
        def settings2 = DataSourceConnectionConfiguration.buildNamedSettings('books', mapOverScalar, null)

        then:
        settings1.properties['connectionProperties'] == 'ssl=true'
        settings2.properties['connectionProperties'] == [ssl: 'true']
    }

    void "create honors higher-priority non-enumerable parent map override for nested dataSourceProperties"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('low', [
                'dataSources.books': [
                        url: 'jdbc:h2:mem:nonEnumParentMapDriver;DB_CLOSE_DELAY=-1',
                        type: HikariDataSource.name,
                        properties: [
                                dataSourceProperties: [
                                        prepStmtCacheSize: '100',
                                        cachePrepStmts: 'true'
                                ]
                        ]
                ]
        ]))
        Map<String, Object> nonEnumOverrides = [
                'dataSources.books.properties.dataSourceProperties': [
                        prepStmtCacheSize: '900'
                ]
        ]
        environment.propertySources.addFirst(new PropertySource<Map<String, Object>>('highNonEnum', nonEnumOverrides) {
            @Override
            Object getProperty(String name) {
                return getSource().get(name)
            }
        })

        when:
        def cs = factory.create('books', environment)
        HikariDataSource ds = (HikariDataSource) unwrap(cs.source)

        then:
        ds.dataSourceProperties.getProperty('prepStmtCacheSize') == '900'
        ds.dataSourceProperties.getProperty('cachePrepStmts') == 'true'

        cleanup:
        cs?.close()
    }

    void "create resolves escaped literal placeholders once on both direct and prepared environments"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:\\${literalDirect};DB_CLOSE_DELAY=-1',
                'dataSources.books.url': 'jdbc:h2:mem:\\${literalNamed};DB_CLOSE_DELAY=-1'
        ]))
        def prepared = DatastoreUtils.preparePropertyResolver(environment, 'dataSource', 'hibernate', 'grails')

        when:
        def directDefault = factory.create(ConnectionSource.DEFAULT, environment)
        def directBooks = factory.create('books', environment)
        def preparedDefault = factory.create(ConnectionSource.DEFAULT, prepared)
        def preparedBooks = factory.create('books', prepared)
        String directDefaultUrl = directDefault.source.connection.withCloseable { it.metaData.URL }
        String directBooksUrl = directBooks.source.connection.withCloseable { it.metaData.URL }
        String preparedDefaultUrl = preparedDefault.source.connection.withCloseable { it.metaData.URL }
        String preparedBooksUrl = preparedBooks.source.connection.withCloseable { it.metaData.URL }

        then:
        directDefault.settings.url == 'jdbc:h2:mem:${literalDirect};DB_CLOSE_DELAY=-1'
        directBooks.settings.url == 'jdbc:h2:mem:${literalNamed};DB_CLOSE_DELAY=-1'
        preparedDefault.settings.url == 'jdbc:h2:mem:${literalDirect};DB_CLOSE_DELAY=-1'
        preparedBooks.settings.url == 'jdbc:h2:mem:${literalNamed};DB_CLOSE_DELAY=-1'
        directDefaultUrl == 'jdbc:h2:mem:${literalDirect}'
        directBooksUrl == 'jdbc:h2:mem:${literalNamed}'
        preparedDefaultUrl == 'jdbc:h2:mem:${literalDirect}'
        preparedBooksUrl == 'jdbc:h2:mem:${literalNamed}'

        cleanup:
        directDefault?.close()
        directBooks?.close()
        preparedDefault?.close()
        preparedBooks?.close()
    }

    void "create inherits default URL, driver, and ordinary pool settings for named data sources while isolating credentials"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:namedInheritMain;DB_CLOSE_DELAY=-1',
                'dataSource.driverClassName': 'org.h2.Driver',
                'dataSource.username': 'mainuser',
                'dataSource.password': 'mainpass',
                'dataSource.type': HikariDataSource.name,
                'dataSource.properties.maximumPoolSize': 3,
                'dataSource.properties.connectionTimeout': 1250,
                'dataSource.properties.username': 'mainPropUser',
                'dataSource.properties.password': 'mainPropPass',
                'dataSource.properties.dataSourceProperties.MODE': 'PostgreSQL',
                'dataSource.properties.dataSourceProperties.user': 'mainDriverUser',
                'dataSource.properties.dataSourceProperties.password': 'mainDriverPass',
                'dataSources.readOnlyBooks.readOnly': true,
                'dataSources.explicitBooks.url': 'jdbc:h2:mem:namedInheritExplicitBooks;DB_CLOSE_DELAY=-1',
                'dataSources.partialPoolOverride.url': 'jdbc:h2:mem:namedInheritPartialOverride;DB_CLOSE_DELAY=-1',
                'dataSources.partialPoolOverride.properties.maximumPoolSize': 7
        ]))

        when:
        def readOnlyBooks = factory.create('readOnlyBooks', environment)
        def explicitBooks = factory.create('explicitBooks', environment)
        def partialOverride = factory.create('partialPoolOverride', environment)
        HikariDataSource readOnlyHikari = (HikariDataSource) unwrap(readOnlyBooks.source)
        HikariDataSource explicitHikari = (HikariDataSource) unwrap(explicitBooks.source)
        HikariDataSource partialHikari = (HikariDataSource) unwrap(partialOverride.source)
        String explicitMode = explicitHikari.connection.withCloseable { conn ->
            conn.createStatement().withCloseable { stmt ->
                stmt.executeQuery("SELECT SETTING_VALUE FROM INFORMATION_SCHEMA.SETTINGS WHERE SETTING_NAME = 'MODE'").withCloseable { rs ->
                    rs.next() ? rs.getString(1) : null
                }
            }
        }
        String explicitUser = explicitHikari.connection.withCloseable { it.metaData.userName }

        then: 'a named source without its own URL inherits the default URL, driver, and pool settings without credentials'
        readOnlyBooks.settings.url == 'jdbc:h2:mem:namedInheritMain;DB_CLOSE_DELAY=-1'
        readOnlyBooks.settings.driverClassName == 'org.h2.Driver'
        readOnlyBooks.settings.readOnly
        readOnlyBooks.settings.username == null
        readOnlyBooks.settings.password == null
        readOnlyHikari.jdbcUrl == 'jdbc:h2:mem:namedInheritMain;DB_CLOSE_DELAY=-1'
        readOnlyHikari.driverClassName == 'org.h2.Driver'
        readOnlyHikari.maximumPoolSize == 3
        readOnlyHikari.connectionTimeout == 1250
        readOnlyHikari.username == null
        readOnlyHikari.password == null
        readOnlyHikari.dataSourceProperties.getProperty('MODE') == 'PostgreSQL'
        readOnlyHikari.dataSourceProperties.getProperty('user') == null
        readOnlyHikari.dataSourceProperties.getProperty('password') == null

        and: 'a named source with an explicit URL preserves driver and ordinary pool/driver settings while isolating credentials'
        explicitBooks.settings.url == 'jdbc:h2:mem:namedInheritExplicitBooks;DB_CLOSE_DELAY=-1'
        explicitBooks.settings.driverClassName == 'org.h2.Driver'
        explicitBooks.settings.username == null
        explicitBooks.settings.password == null
        explicitHikari.jdbcUrl == 'jdbc:h2:mem:namedInheritExplicitBooks;DB_CLOSE_DELAY=-1'
        explicitHikari.driverClassName == 'org.h2.Driver'
        explicitHikari.maximumPoolSize == 3
        explicitHikari.connectionTimeout == 1250
        explicitHikari.username == null
        explicitHikari.password == null
        explicitMode == 'PostgreSQL'
        explicitUser?.toUpperCase(Locale.ROOT) != 'MAINUSER'
        explicitUser?.toUpperCase(Locale.ROOT) != 'MAINPROPUSER'
        explicitUser?.toUpperCase(Locale.ROOT) != 'MAINDRIVERUSER'

        and: 'a named source overriding one pool property still inherits remaining default pool and driver settings'
        partialHikari.maximumPoolSize == 7
        partialHikari.connectionTimeout == 1250
        partialHikari.dataSourceProperties.getProperty('MODE') == 'PostgreSQL'

        cleanup:
        readOnlyBooks?.close()
        explicitBooks?.close()
        partialOverride?.close()
    }

    void "create honors higher-priority pool setting spelling across both camelCase and kebab-case on direct and prepared environments"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        Map<String, Object> lowProps = [
                'dataSource.url': "jdbc:h2:mem:poolSpelling_${label};DB_CLOSE_DELAY=-1",
                'dataSource.type': HikariDataSource.name,
                ("dataSource.properties.${lowKey}".toString()): 20
        ]
        if (withNamedSource) {
            lowProps['dataSources.books'] = [url: "jdbc:h2:mem:poolSpellingBooks_${label};DB_CLOSE_DELAY=-1"]
        }
        environment.propertySources.addFirst(new MapPropertySource('low', lowProps))
        environment.propertySources.addFirst(new MapPropertySource('high', [
                ("dataSource.properties.${highKey}".toString()): 2
        ]))
        def prepared = DatastoreUtils.preparePropertyResolver(environment, 'dataSource', 'hibernate', 'grails')

        when:
        def direct = factory.create(ConnectionSource.DEFAULT, environment)
        def fromPrepared = factory.create(ConnectionSource.DEFAULT, prepared)
        HikariDataSource directHikari = (HikariDataSource) unwrap(direct.source)
        HikariDataSource preparedHikari = (HikariDataSource) unwrap(fromPrepared.source)

        then:
        directHikari.maximumPoolSize == 2
        preparedHikari.maximumPoolSize == 2

        cleanup:
        direct?.close()
        fromPrepared?.close()

        where:
        label               | lowKey              | highKey             | withNamedSource
        'kebabOverCamel'    | 'maximumPoolSize'   | 'maximum-pool-size' | false
        'camelOverKebab'    | 'maximum-pool-size' | 'maximumPoolSize'   | false
        'kebabOverCamelMulti'| 'maximumPoolSize'  | 'maximum-pool-size' | true
        'camelOverKebabMulti'| 'maximum-pool-size'| 'maximumPoolSize'   | true
    }

    void "create retains literal driver property keys alongside relaxed pool settings (#scenario)"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        Map<String, Object> props = [
                'dataSource.url': "jdbc:h2:mem:literalDriverKeys_${label};DB_CLOSE_DELAY=-1",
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
        if (withSecondDataSource) {
            props['dataSources.books'] = [url: "jdbc:h2:mem:literalDriverKeysBooks_${label};DB_CLOSE_DELAY=-1"]
        }
        environment.propertySources.addFirst(new MapPropertySource('application.yml', props))
        def prepared = DatastoreUtils.preparePropertyResolver(environment, 'dataSource', 'hibernate', 'grails')

        when:
        def direct = factory.create(ConnectionSource.DEFAULT, environment)
        def fromPrepared = factory.create(ConnectionSource.DEFAULT, prepared)
        HikariDataSource directHikari = (HikariDataSource) unwrap(direct.source)
        HikariDataSource preparedHikari = (HikariDataSource) unwrap(fromPrepared.source)
        Object directFirst = directHikari.connection.withCloseable { conn ->
            conn.createStatement().withCloseable { stmt ->
                stmt.executeQuery('SELECT x FROM (VALUES (1), (NULL)) v(x) ORDER BY x FETCH FIRST ROW ONLY').withCloseable { rs ->
                    rs.next() ? rs.getObject(1) : null
                }
            }
        }
        Object preparedFirst = preparedHikari.connection.withCloseable { conn ->
            conn.createStatement().withCloseable { stmt ->
                stmt.executeQuery('SELECT x FROM (VALUES (1), (NULL)) v(x) ORDER BY x FETCH FIRST ROW ONLY').withCloseable { rs ->
                    rs.next() ? rs.getObject(1) : null
                }
            }
        }

        then:
        directHikari.maximumPoolSize == 4
        directHikari.dataSourceProperties.getProperty('defaultNullOrdering') == 'LOW'
        directHikari.dataSourceProperties.getProperty('DEFAULT_NULL_ORDERING') == 'HIGH'
        directHikari.dataSourceProperties.getProperty('application.name') == 'dotApp'
        directHikari.dataSourceProperties.getProperty('application_name') == 'underApp'
        directFirst == 1

        preparedHikari.maximumPoolSize == 4
        preparedHikari.dataSourceProperties.getProperty('defaultNullOrdering') == 'LOW'
        preparedHikari.dataSourceProperties.getProperty('DEFAULT_NULL_ORDERING') == 'HIGH'
        preparedHikari.dataSourceProperties.getProperty('application.name') == 'dotApp'
        preparedHikari.dataSourceProperties.getProperty('application_name') == 'underApp'
        preparedFirst == 1

        cleanup:
        direct?.close()
        fromPrepared?.close()

        where:
        scenario                   | label        | mapForm | withSecondDataSource
        'map single ds'            | 'mapSingle'  | true    | false
        'map with second ds'       | 'mapMulti'   | true    | true
        'flattened single ds'      | 'flatSingle' | false   | false
        'flattened with second ds' | 'flatMulti'  | false   | true
    }

    void "create sanitizes embedded credentials from inherited default URL for named data sources"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def h2Env = new StandardEnvironment()
        h2Env.propertySources.addFirst(new MapPropertySource('app', [
                'dataSource.url': 'jdbc:h2:mem:embeddedCredMain;USER=admin;PASSWORD=secret;MODE=PostgreSQL;DB_CLOSE_DELAY=-1',
                'dataSources.books.readOnly': true
        ]))
        def urlQueryEnv = new StandardEnvironment()
        urlQueryEnv.propertySources.addFirst(new MapPropertySource('app', [
                'dataSource.url': 'jdbc:postgresql://admin:secret@localhost:5432/main?user=admin&password=secret&sslmode=require',
                'dataSources.books.readOnly': true
        ]))
        def oracleEnv = new StandardEnvironment()
        oracleEnv.propertySources.addFirst(new MapPropertySource('app', [
                'dataSource.url': 'jdbc:oracle:thin:admin/secret@//localhost:1521/service',
                'dataSources.books.readOnly': true
        ]))

        when:
        def h2Books = factory.create('books', h2Env)
        def pgBooksSettings = DataSourceConnectionConfiguration.buildNamedSettings('books', urlQueryEnv, null)
        def oracleBooksSettings = DataSourceConnectionConfiguration.buildNamedSettings('books', oracleEnv, null)

        then:
        h2Books.settings.url == 'jdbc:h2:mem:embeddedCredMain;MODE=PostgreSQL;DB_CLOSE_DELAY=-1'
        pgBooksSettings.url == 'jdbc:postgresql://localhost:5432/main?sslmode=require'
        oracleBooksSettings.url == 'jdbc:oracle:thin:@//localhost:1521/service'

        cleanup:
        h2Books?.close()
    }

    void "qualified pool jdbcUrl override clears base jndiName and credentials in both creation and product-type prediction"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.jndiName': 'java:comp/env/jdbc/legacyMain',
                'dataSource.username': 'mainuser',
                'dataSource.password': 'mainpass',
                'dataSource.type': HikariDataSource.name,
                'dataSource.lazy': false,
                'dataSource.transactionAware': false
        ]))
        environment.propertySources.addFirst(new SystemEnvironmentPropertySource('testSysEnv', [
                'DATASOURCES_DATASOURCE_PROPERTIES_JDBCURL': 'jdbc:h2:mem:envJdbcUrlOverridesJndi;DB_CLOSE_DELAY=-1'
        ]))

        when:
        Class<? extends DataSource> predicted = DataSourceConnectionConfiguration.resolveProductType(
                ConnectionSource.DEFAULT, environment, getClass().classLoader)
        def connectionSource = factory.create(ConnectionSource.DEFAULT, environment)
        HikariDataSource hikari = (HikariDataSource) connectionSource.source
        String actualUrl = hikari.connection.withCloseable { it.metaData.URL }
        String actualUser = hikari.connection.withCloseable { it.metaData.userName }

        then:
        predicted == HikariDataSource
        connectionSource.settings.jndiName == null
        connectionSource.settings.username == null
        connectionSource.settings.password == null
        hikari.username == null
        hikari.password == null
        actualUrl == 'jdbc:h2:mem:envJdbcUrlOverridesJndi'
        actualUser?.toUpperCase(Locale.ROOT) != 'MAINUSER'

        cleanup:
        connectionSource?.close()
    }

    void "getConnectionSourcesConfigurationKey returns the dataSources settings key"() {
        given:
        def factory = new DataSourceConnectionSourceFactory()

        expect:
        factory.connectionSourcesConfigurationKey == 'dataSources'
    }

    static class ListDataSource extends HikariDataSource {

        List<String> connectionInitSqls
    }

    private static DataSource unwrap(DataSource dataSource) {
        DataSource current = dataSource
        while (current instanceof TransactionAwareDataSourceProxy || current instanceof LazyConnectionDataSourceProxy) {
            current = current instanceof TransactionAwareDataSourceProxy ?
                    ((TransactionAwareDataSourceProxy) current).targetDataSource :
                    ((LazyConnectionDataSourceProxy) current).targetDataSource
        }
        return current
    }
}

