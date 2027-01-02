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
package org.grails.config

import grails.util.Environment
import org.grails.config.yaml.YamlPropertySourceLoader
import org.springframework.core.io.ByteArrayResource
import org.springframework.core.io.FileSystemResource
import org.springframework.core.io.Resource
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

@RestoreSystemProperties
class YamlPropertySourceLoaderSpec extends Specification {

    def setup() {
        System.setProperty(Environment.KEY, Environment.DEVELOPMENT.name)
        Environment.reset()
    }

    void 'nested application data is not treated as a YAML document profile condition'() {
        given:
        System.setProperty('spring.profiles.active', 'beta')
        def resource = new ByteArrayResource('''
sample:
    spring:
        profiles: alpha
        config:
            activate:
                on-profile: alpha
    message: original
'''.bytes)

        when:
        def source = new YamlPropertySourceLoader().load('application.yml', resource).first()
        def config = new PropertySourcesConfig(source)

        then:
        config.getProperty('sample.message') == 'original'
        config.getProperty('sample.spring.profiles') == 'alpha'
        config.getProperty('sample.spring.config.activate.on-profile') == 'alpha'
    }

    def "ensure the config for environment is merged with single environment block"() {
        given: "A PropertySourcesConfig instance"
        def propertySource = new YamlPropertySourceLoader()
        Resource resource = new FileSystemResource(getClass().getClassLoader().getResource("foo-plugin-environments.yml").getFile())

        when:
        def yamlPropertiesSource = propertySource.load('foo-plugin-environments.yml', resource, Arrays.asList("dataSource", "hibernate"))
        def config = new PropertySourcesConfig(yamlPropertiesSource.first())

        then: "The config to be accessible with the merged env values"
        config.one == 2
        config.two == 3
        config.three.four == 45
        !config.four.five
        config.getProperty('one', String) == '2'
        config.getProperty('three.four', String) == '45'
        config.getProperty('three', String) == null
        config.get('three.four') == 45
        config.getProperty('three.four') == '45'
        config.getProperty('three.four', Date) == null
        config.empty.value == 'development'
        !config.dataSource
        !config.getProperty('dataSource')
        !config.get('dataSource')
    }

    def "ensure the config for environment is merged with single environment block with parseFlatMap false"() {
        given: "A PropertySourcesConfig instance"
        def propertySource = new YamlPropertySourceLoader()
        Resource resource = new FileSystemResource(getClass().getClassLoader().getResource("foo-plugin-environments.yml").getFile())

        when:
        def yamlPropertiesSource = propertySource.load('foo-plugin-environments.yml', resource, Arrays.asList("dataSource", "hibernate"))
        def config = new PropertySourcesConfig(yamlPropertiesSource.first())

        then: "These will not be navigable due to false parseFlatKeys"
        config.one == 2
        config.two == 3
        !config.four.five
        config.getProperty('one', String) == '2'
        config.getProperty('three.four', String) == '45'
        config.getProperty('three', String) == null
        config.get('three.four') == 45
        config.getProperty('three.four') == '45'
        config.getProperty('three.four', Date) == null
        !config.dataSource
        !config.getProperty('dataSource')
        !config.get('dataSource')
    }

    def "ensure the config for environment is merged with multiple environment block"() {
        given: "A PropertySourcesConfig instance"
        def propertySource = new YamlPropertySourceLoader()
        Resource resource = new FileSystemResource(getClass().getClassLoader().getResource("foo-plugin-multiple-environments.yml").getFile())

        when:
        def yamlPropertiesSource = propertySource.load('foo-plugin-multiple-environments.yml', resource, Arrays.asList("dataSource", "hibernate"))
        def config = new PropertySourcesConfig(yamlPropertiesSource.first())

        then: "The config to be accessible with the merged env values"
        config.one == -2
        config.two == 3
        config.three.four == 45
        config.four.five == 45
        config.getProperty('one', String) == '-2'
        config.getProperty('three.four', String) == '45'
        config.getProperty('three', String) == null
        config.get('three.four') == 45
        config.get('four.five') == 45
        config.getProperty('three.four') == '45'
        config.getProperty('three.four', Date) == null
        config.getProperty('four.five') == '45'
        config.empty.value == 'development'
        !config.dataSource
        !config.getProperty('dataSource')
        !config.get('dataSource')
    }

    void 'an ignored key is left out with every setting under it, from #description'() {
        given:
        def resource = new ByteArrayResource((yaml + '''
---
sample:
    kept: kept
''').bytes)

        when:
        def source = new YamlPropertySourceLoader().load('plugin.yml', resource, ['dataSource', 'hibernate']).first()
        def config = new PropertySourcesConfig(source)

        then:
        config.getProperty(key) == null
        !config.containsKey('dataSource')
        !config.containsKey('hibernate')
        config.getProperty('sample.kept') == 'kept'

        where:
        description             | yaml                                                                                                     | key
        'a top-level value'     | 'dataSource: pluginDataSource'                                                                           | 'dataSource'
        'a nested block'        | 'dataSource:\n    url: jdbc:h2:mem:pluginDb\n    pooled: false'                                          | 'dataSource.pooled'
        'a deeply nested block' | 'hibernate:\n    cache:\n        region:\n            factory_class: PluginRegionFactory'                | 'hibernate.cache.region.factory_class'
        'a list'                | 'hibernate:\n    packagesToScan:\n        - plugin.one\n        - plugin.two'                            | 'hibernate.packagesToScan[1]'
        'an environments block' | 'environments:\n    development:\n        hibernate:\n            cache:\n                queries: true' | 'hibernate.cache.queries'
        'a second document'     | 'sample:\n    first: first\n---\ndataSource:\n    url: jdbc:h2:mem:pluginDb'                             | 'dataSource.url'
    }

    void 'an ignored key leaves #key, which is not under it'() {
        given:
        def resource = new ByteArrayResource(yaml.bytes)

        when:
        def source = new YamlPropertySourceLoader().load('plugin.yml', resource, ['dataSource', 'hibernate']).first()

        then:
        new PropertySourcesConfig(source).getProperty(key) == expected

        where:
        yaml                                                                  | key                             | expected
        'dataSourceName: plugin'                                              | 'dataSourceName'                | 'plugin'
        'dataSources:\n    other:\n        url: jdbc:h2:mem:other'            | 'dataSources.other.url'         | 'jdbc:h2:mem:other'
        'hibernateSearch:\n    backend: lucene'                               | 'hibernateSearch.backend'       | 'lucene'
        'sample:\n    hibernate:\n        cache:\n            region: sample' | 'sample.hibernate.cache.region' | 'sample'
    }

    void 'without an ignore list, #description keeps its dataSource and hibernate settings'() {
        given:
        def resource = new ByteArrayResource('''
dataSource:
    url: jdbc:h2:mem:applicationDb
hibernate:
    cache:
        queries: true
environments:
    development:
        dataSource:
            dbCreate: create-drop
'''.bytes)

        when:
        def config = new PropertySourcesConfig(loadFile(new YamlPropertySourceLoader(), resource).first())

        then:
        config.getProperty('dataSource.url') == 'jdbc:h2:mem:applicationDb'
        config.getProperty('dataSource.dbCreate') == 'create-drop'
        config.getProperty('hibernate.cache.queries', Boolean)

        where:
        description                        | loadFile
        'application.yml'                  | { YamlPropertySourceLoader loader, Resource yaml -> loader.load('application.yml', yaml) }
        'a file loaded with a null list'   | { YamlPropertySourceLoader loader, Resource yaml -> loader.load('external.yml', yaml, null) }
        'a file loaded with an empty list' | { YamlPropertySourceLoader loader, Resource yaml -> loader.load('external.yml', yaml, []) }
    }
}
