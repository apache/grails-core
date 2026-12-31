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
package grails.spring

import com.sun.management.ThreadMXBean
import grails.util.Holders
import grails.core.DefaultGrailsApplication
import org.grails.config.NavigableMapPropertySource
import org.grails.config.PrefixedMapPropertySource
import org.grails.config.PropertySourcesConfig
import org.grails.config.yaml.YamlPropertySourceLoader
import org.grails.spring.context.support.GrailsPlaceholderConfigurer
import org.springframework.beans.factory.annotation.Value
import org.springframework.beans.factory.support.BeanDefinitionBuilder
import org.springframework.boot.SpringApplication
import org.springframework.boot.WebApplicationType
import org.springframework.boot.context.properties.source.ConfigurationPropertyCaching
import org.springframework.boot.context.properties.source.ConfigurationPropertySources
import org.springframework.boot.convert.ApplicationConversionService
import org.springframework.boot.env.OriginTrackedMapPropertySource
import org.springframework.boot.env.PropertySourceInfo
import org.springframework.boot.env.RandomValuePropertySource
import org.springframework.boot.env.YamlPropertySourceLoader as SpringBootYamlPropertySourceLoader
import org.springframework.boot.origin.Origin
import org.springframework.boot.origin.OriginLookup
import org.springframework.boot.origin.OriginTrackedValue
import org.springframework.boot.support.SystemEnvironmentPropertySourceEnvironmentPostProcessor
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.core.env.CompositePropertySource
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.Environment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.MutablePropertySources
import org.springframework.core.env.PropertySource
import org.springframework.core.env.SimpleCommandLinePropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.core.io.ByteArrayResource
import spock.lang.Issue
import spock.lang.Requires
import spock.lang.Specification

import java.lang.management.ManagementFactory
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * @author Graeme Rocher
 */
class GrailsPlaceholderConfigurerSpec extends Specification {

    void cleanup() {
        Holders.setConfig(null)
    }

    void "Test that property placeholder configuration works for simple properties in map syntax"() {
        when:"A bean is defined with a placeholder"
            def application = new DefaultGrailsApplication()
            application.config.foo = [bar: "test"]
            def bb = new BeanBuilder()
            bb.beans {
                addBeanFactoryPostProcessor(new GrailsPlaceholderConfigurer('${', application.config.toProperties()))
                testBean(TestBean) {
                    name = '${foo.bar}'
                }
            }
            def applicationContext = bb.createApplicationContext()
            def bean = applicationContext.getBean(TestBean)
        then:"The placeholder is replaced"
            bean.name == "test"

    }

    void "Test that property placeholder configuration works for simple properties in dot syntax"() {
        when:"A bean is defined with a placeholder"
        def application = new DefaultGrailsApplication()
        application.config.foo.bar="test"
        def bb = new BeanBuilder()
        bb.beans {
            addBeanFactoryPostProcessor(new GrailsPlaceholderConfigurer('${', application.config.toProperties()))
            testBean(TestBean) {
                name = '${foo.bar}'
            }
        }
        def applicationContext = bb.createApplicationContext()
        def bean = applicationContext.getBean(TestBean)
        then:"The placeholder is replaced"
        bean.name == "test"

    }

    @Issue('GRAILS-9490')
    void "Test that property placeholder configuration doesn't throw an error if invalid placeholders are configured"() {
        when:"A bean is defined with a placeholder"
        def application = new DefaultGrailsApplication()
        application.config.bar = [foo: "test"]
        application.config.more = [stuff: 'another ${place.holder}']
        def bb = new BeanBuilder()
        bb.beans {
            addBeanFactoryPostProcessor(new GrailsPlaceholderConfigurer('${', application.config.toProperties()))
            testBean(TestBean) {
                name = '${foo.bar}'
            }
        }
        def applicationContext = bb.createApplicationContext()
        def bean = applicationContext.getBean(TestBean)
        then:"The placeholder is replaced"
        bean.name == '${foo.bar}'

    }

    void "Test that property placeholder configuration works for simple properties with a custom placeholder prefix"() {
        when:"A bean is defined with a placeholder"
        def application = new DefaultGrailsApplication()
        application.config.foo = [bar: "test"]
        application.config['grails.spring.placeholder.prefix']='£{'
        application.setConfig(application.config)
        def bb = new BeanBuilder()
        bb.beans {
            addBeanFactoryPostProcessor(new GrailsPlaceholderConfigurer('£{', application.config.toProperties()))
            testBean(TestBean) {
                name = '£{foo.bar}'
            }
        }
        def applicationContext = bb.createApplicationContext()
        def bean = applicationContext.getBean(TestBean)
        then:"The placeholder is replaced"
        bean.name == "test"

    }

    void "a placeholder naming a list of plain values resolves to the elements of the list"() {
        given:
        def runner = contextRunner(load('app.names: [first, second]'))
                .withBean(ListValues)
                .withInitializer { context ->
                    context.registerBeanDefinition('testBean', BeanDefinitionBuilder.genericBeanDefinition(TestBean)
                            .addPropertyValue('name', '${app.names}')
                            .beanDefinition)
                }

        expect:
        runner.run { context ->
            assert !context.startupFailure
            def values = context.getBean(ListValues)
            assert values.list == ['first', 'second']
            assert values.array == ['first', 'second'] as String[]
            assert values.text == 'first,second'
            assert context.getBean(TestBean).name == 'first,second'
        }
    }

    void "a placeholder naming a list by a camelCase key resolves to the elements of the list"() {
        given:
        def runner = contextRunner(load('grails.cors.allowedOrigins: [https://a.example.com, https://b.example.com]'))
                .withBean(CorsValues)

        expect:
        runner.run { context ->
            assert !context.startupFailure
            def values = context.getBean(CorsValues)
            assert values.allowedOrigins == ['https://a.example.com', 'https://b.example.com']
            assert values.text == 'https://a.example.com,https://b.example.com'
        }
    }

    void "a placeholder names a list in any form binding matches: #placeholder reads #key"() {
        given:
        def runner = contextRunner(load("${key}: [first, second]"))
                .withInitializer { context ->
                    context.registerBeanDefinition('testBean', BeanDefinitionBuilder.genericBeanDefinition(TestBean)
                            .addPropertyValue('name', '${' + placeholder + '}')
                            .beanDefinition)
                }

        expect:
        runner.run { context ->
            assert !context.startupFailure
            assert context.getBean(TestBean).name == 'first,second'
        }

        where:
        key                   | placeholder
        'app.allowedOrigins'  | 'app.allowed-origins'
        'app.allowed-origins' | 'app.allowedOrigins'
        'app.allowedOrigins'  | 'app.allowedorigins'
    }

    void "the placeholders in the elements of a list are resolved with environment #variables"() {
        given:
        def runner = contextRunner(load('app.origins: [https://static.example.com, "${EXAMPLE_ORIGIN:https://default.example.com}"]'))
                .withInitializer { context ->
                    context.environment.propertySources.addFirst(new SystemEnvironmentPropertySource('testEnvironment', variables))
                }
                .withBean(OriginValues)

        expect:
        runner.run { context ->
            assert !context.startupFailure
            assert context.getBean(OriginValues).origins == ['https://static.example.com', origin]
        }

        where:
        variables                                         | origin
        [:]                                               | 'https://default.example.com'
        [EXAMPLE_ORIGIN: 'https://custom.example.com']   | 'https://custom.example.com'
    }

    void "a placeholder naming a list reads it from the source of the highest priority that sets it"() {
        given:
        def runner = contextRunner(load('app.names: [first, second]'))
                .withInitializer { context ->
                    context.environment.propertySources.addFirst(load('app.names: [replacement]', 'override'))
                }
                .withBean(ListValues)

        expect:
        runner.run { context ->
            assert !context.startupFailure
            assert context.getBean(ListValues).list == ['replacement']
        }
    }

    void "a value set under the name of a list, in any property source, is used instead of the list"() {
        given:
        def runner = contextRunner(load('app.names: [first, second]'))
                .withInitializer { context ->
                    context.environment.propertySources.addLast(new MapPropertySource('lower', ['app.names': 'single']))
                }
                .withBean(ListValues)

        expect:
        runner.run { context ->
            assert !context.startupFailure
            assert context.getBean(ListValues).text == 'single'
        }
    }

    void "a placeholder naming a list of objects is left as written, or resolves to its default"() {
        given:
        def runner = contextRunner(load('app.items: [{name: first}]')).withBean(ObjectListValues)

        expect:
        runner.run { context ->
            assert !context.startupFailure
            def values = context.getBean(ObjectListValues)
            assert values.items == '${app.items}'
            assert values.itemsOrDefault == 'none'
        }
    }

    void "a configurer given its own property sources reads the environment only when it is one of them: #description"() {
        given:
        def runner = new ApplicationContextRunner()
                .withInitializer { context ->
                    context.environment.propertySources.addFirst(load('app.names: [first, second]\napp.scalar: single'))
                    context.beanFactory.conversionService = ApplicationConversionService.sharedInstance
                    def sources = new MutablePropertySources()
                    if (unrelatedSource) {
                        sources.addLast(new MapPropertySource('unrelated', ['other.name': 'other']))
                    }
                    if (environmentSource) {
                        sources.addLast(environmentPropertySource(context.environment))
                    }
                    // Spring adds the environment and the local properties only to a configurer given no sources
                    context.registerBeanDefinition('grailsPlaceholderConfigurer', BeanDefinitionBuilder.genericBeanDefinition(GrailsPlaceholderConfigurer)
                            .addPropertyValue('propertySources', sources)
                            .beanDefinition)
                }
                .withBean(FallbackValues)

        expect:
        runner.run { context ->
            assert !context.startupFailure
            def values = context.getBean(FallbackValues)
            assert values.names == names
            assert values.scalar == scalar
        }

        where:
        description                   | unrelatedSource | environmentSource || names          | scalar
        'no sources'                  | false           | false             || 'fallback'     | 'fallback'
        'an unrelated source'         | true            | false             || 'fallback'     | 'fallback'
        'the environment among them'  | true            | true              || 'first,second' | 'single'
    }

    void "the environment still presents a list by its indexed names only"() {
        given:
        def runner = contextRunner(load('app.names: [first, second]')).withBean(ListValues)

        expect:
        runner.run { context ->
            assert !context.startupFailure
            assert context.getBean(ListValues).list == ['first', 'second']
            assert context.environment.getProperty('app.names') == null
            assert !context.environment.containsProperty('app.names')
            assert context.environment.getProperty('app.names[1]') == 'second'
        }
    }

    void "a placeholder resolved again is not bound again, from #where, with the configurationProperties source #description"() {
        given:
        def counting = new CountingEnvironment()
        def runner = contextRunner(load('app.other: value'))
                .withInitializer { context ->
                    context.environment = counting
                    addSources(counting, new MapPropertySource('mutable', ['app.names[0]': 'first', 'app.all-names[0]': 'second']))
                    if (attached) {
                        // as SpringApplication attaches it
                        ConfigurationPropertySources.attach(counting)
                    }
                }

        expect:
        runner.run { context ->
            assert !context.startupFailure
            assertBoundOnce(context, counting, '${app.names}', 'first')
            assertBoundOnce(context, counting, '${app.allNames}', 'second')
            assertBoundOnce(context, counting, '${app.missing}', '${app.missing}')
            assertBoundOnce(context, counting, '${app.allMissing:none}', 'none')
        }

        where:
        [where, addSources, attached] << [
                [
                        ['a source', { environment, added -> environment.propertySources.addFirst(added) }],
                        ['a source in a composite', { environment, added ->
                            environment.propertySources.addFirst(composite('outer', composite('inner', added)))
                        }],
                        ['a source among those of an application', { environment, added ->
                            addApplicationSources(environment)
                            environment.propertySources.addFirst(added)
                            // adds the source that is aware of the Grails environment
                            new PropertySourcesConfig(environment.propertySources)
                        }]
                ],
                [true, false]
        ].combinations().collect { it.flatten() }
        description = attached ? 'attached' : 'not attached'
    }

    void "a placeholder resolved again is not bound again in an application that Spring Boot runs"() {
        given:
        def environment = new CountingEnvironment()
        def application = new SpringApplication(PlaceholderConfiguration)
        application.webApplicationType = WebApplicationType.NONE
        application.environment = environment
        application.addInitializers { initialized ->
            initialized.environment.propertySources.addLast(load('app.names: [first, second]\napp.allNames: [third]'))
            new PropertySourcesConfig(initialized.environment.propertySources)
        }

        when:
        def context = application.run()

        then:
        environment.propertySources.any { ConfigurationPropertySources.isAttachedConfigurationPropertySource(it) }
        assertBoundOnce(context, environment, '${app.names}', 'first,second')
        assertBoundOnce(context, environment, '${app.all-names}', 'third')
        assertBoundOnce(context, environment, '${app.missing:none}', 'none')
        assertBoundOnce(context, environment, '${app.allMissing:none}', 'none')

        cleanup:
        context?.close()
    }

    void "a placeholder resolved again follows changes to the property sources"() {
        given:
        def runner = contextRunner(load('app.other: value'))
                .withInitializer { context -> ConfigurationPropertySources.attach(context.environment) }

        expect:
        runner.run { context ->
            assert !context.startupFailure
            def sources = context.environment.propertySources
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names:none}') }
            assert names() == 'none'

            // added
            sources.addLast(load('app.names: [low]', 'low'))
            assert names() == 'low'

            // added ahead of another, with as many keys
            sources.addFirst(load('app.names: [high]', 'high'))
            assert names() == 'high'

            // replaced by one of the same name, with as many keys
            sources.replace('high', load('app.names: [replaced]', 'high'))
            assert names() == 'replaced'

            // moved
            def moved = sources.remove('low')
            sources.addFirst(moved)
            assert names() == 'low'

            // removed
            sources.remove('low')
            assert names() == 'replaced'
            sources.remove('high')
            assert names() == 'none'
        }
    }

    void "a placeholder resolved again follows keys added to and removed from a source backed by a map"() {
        given:
        Map<String, Object> configuration = ['app.other': 'value']
        def runner = contextRunner(load('app.unrelated: value'))
                .withInitializer { context ->
                    context.environment.propertySources.addFirst(new MapPropertySource('mutable', configuration))
                    ConfigurationPropertySources.attach(context.environment)
                }

        expect:
        runner.run { context ->
            assert !context.startupFailure
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names:none}') }
            assert names() == 'none'

            configuration['app.names[0]'] = 'first'
            assert names() == 'first'

            configuration['app.names[1]'] = 'second'
            assert names() == 'first,second'

            configuration.remove('app.names[1]')
            assert names() == 'first'

            configuration.remove('app.names[0]')
            assert names() == 'none'
        }
    }

    void "a placeholder resolved again follows a key swapped for another in a source backed by a #type"() {
        given:
        configuration['app.names[0]'] = 'first'
        def runner = contextRunner(load('app.unrelated: value'))
                .withInitializer { context ->
                    context.environment.propertySources.addFirst(new MapPropertySource('mutable', configuration))
                    ConfigurationPropertySources.attach(context.environment)
                }

        expect:
        runner.run { context ->
            assert !context.startupFailure
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names:none}') }
            def other = { context.beanFactory.resolveEmbeddedValue('${app.other:none}') }
            assert names() == 'first'
            assert other() == 'none'

            // as many keys as before
            configuration.remove('app.names[0]')
            configuration['app.other[0]'] = 'second'
            assert configuration.size() == 1
            assert names() == 'none'
            assert other() == 'second'

            // and back, reading them in the other order
            configuration.remove('app.other[0]')
            configuration['app.names[0]'] = 'third'
            assert configuration.size() == 1
            assert other() == 'none'
            assert names() == 'third'
        }

        where:
        configuration << [new LinkedHashMap<String, Object>(), new HashMap<String, Object>(), new ConcurrentHashMap<String, Object>(), new Properties()]
        type = configuration.getClass().simpleName
    }

    void "a placeholder resolved again follows the changes within a composite source, with the configurationProperties source #description"() {
        given:
        Map<String, Object> configuration = ['app.other': 'value']
        def child = new MapPropertySource('child', configuration)
        def composite = composite('composite', child)

        expect:
        environmentRunner(attached) { it.addFirst(composite) }.run { context ->
            assert !context.startupFailure
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names:none}') }
            assert names() == 'none'

            // added after a miss
            configuration['app.names[0]'] = 'one'
            assert names() == 'one'

            // appended
            configuration['app.names[1]'] = 'two'
            assert names() == 'one,two'

            // replaced in place
            configuration['app.names[0]'] = 'next'
            assert names() == 'next,two'

            // a child of a higher priority, and a change within it
            Map<String, Object> higher = ['app.names[0]': 'high', 'app.names[1]': 'er']
            composite.addFirstPropertySource(new MapPropertySource('higher', higher))
            assert names() == 'high,er'
            higher['app.names[1]'] = 'est'
            assert names() == 'high,est'
            composite.propertySources.removeIf { it.name == 'higher' }
            assert names() == 'next,two'

            // removed after a hit
            configuration.remove('app.names[1]')
            assert names() == 'next'
            configuration.remove('app.names[0]')
            assert names() == 'none'
        }

        where:
        description    | attached
        'attached'     | true
        'not attached' | false
    }

    void "a placeholder resolved again follows a value replaced in place in a source backed by a #type, with the configurationProperties source #description"() {
        given:
        configuration['app.names[0]'] = 'one'
        configuration['app.all-names'] = 'one,two'

        expect:
        environmentRunner(attached) { it.addFirst(new MapPropertySource('mutable', configuration)) }.run { context ->
            assert !context.startupFailure
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names:none}') }
            def allNames = { context.beanFactory.resolveEmbeddedValue('${app.allNames:none}') }
            assert names() == 'one'
            assert allNames() == 'one,two'

            // in place
            configuration['app.names[0]'] = 'next'
            configuration['app.all-names'] = 'three'
            assert names() == 'next'
            assert allNames() == 'three'

            // the whole source, by one of the same name and with the same keys
            context.environment.propertySources.replace('mutable',
                    new MapPropertySource('mutable', ['app.names[0]': 'replaced', 'app.all-names': 'four']))
            assert names() == 'replaced'
            assert allNames() == 'four'
        }

        where:
        [configuration, attached] << [
                new LinkedHashMap<String, Object>(), new HashMap<String, Object>(), new ConcurrentHashMap<String, Object>(), new Properties()
        ].collectMany { [[it.getClass().newInstance(), true], [it.getClass().newInstance(), false]] }
        type = configuration.getClass().simpleName
        description = attached ? 'attached' : 'not attached'
    }

    void "a placeholder resolved again follows a value set under a key that had none"() {
        given:
        Map<String, Object> configuration = ['app.names[0]': null]

        expect:
        environmentRunner(attached) { it.addFirst(new MapPropertySource('mutable', configuration)) }.run { context ->
            assert !context.startupFailure
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names:none}') }
            assert names() == 'none'

            configuration['app.names[0]'] = 'one'
            assert names() == 'one'

            configuration['app.names[0]'] = null
            assert names() == 'none'
        }

        where:
        attached << [true, false]
    }

    void "a placeholder resolved again follows the changes behind the unmodifiable map of a loaded configuration file"() {
        given: 'many unrelated settings around the list, one of them without a value'
        Map<String, Object> configuration = [:]
        500.times { configuration["app.before$it".toString()] = 'value' }
        configuration['app.unset'] = null
        configuration['app.names[0]'] = 'one'
        500.times { configuration["app.after$it".toString()] = 'value' }
        def environment = new CountingEnvironment()
        def runner = contextRunner(load('app.unrelated: value')).withInitializer { context ->
            context.environment = environment
            // as Spring Boot loads a configuration file
            environment.propertySources.addFirst(
                    new OriginTrackedMapPropertySource('loaded', Collections.unmodifiableMap(configuration), true))
            ConfigurationPropertySources.attach(environment)
        }

        expect:
        runner.run { context ->
            assert !context.startupFailure
            // each asserts that the list is bound anew after the change, and then not again
            assertBoundOnce(context, environment, '${app.names:none}', 'one')

            // a value of the list
            configuration['app.names[0]'] = 'two'
            assertBoundOnce(context, environment, '${app.names:none}', 'two')

            // a value of the last setting
            configuration['app.after499'] = 'other'
            assertBoundOnce(context, environment, '${app.names:none}', 'two')

            // from no value to one, and back
            configuration['app.unset'] = 'set'
            assertBoundOnce(context, environment, '${app.names:none}', 'two')
            configuration['app.unset'] = null
            assertBoundOnce(context, environment, '${app.names:none}', 'two')

            // the same entries in another order
            configuration['app.before0'] = configuration.remove('app.before0')
            assertBoundOnce(context, environment, '${app.names:none}', 'two')

            // as many entries, one key swapped for another
            configuration.remove('app.before0')
            configuration['app.swapped'] = 'value'
            assertBoundOnce(context, environment, '${app.names:none}', 'two')

            // more entries, and fewer
            configuration['app.names[1]'] = 'three'
            assertBoundOnce(context, environment, '${app.names:none}', 'two,three')
            configuration.remove('app.names[1]')
            assertBoundOnce(context, environment, '${app.names:none}', 'two')
            configuration.remove('app.names[0]')
            assertBoundOnce(context, environment, '${app.names:none}', 'none')
        }
    }

    @Requires({
        ManagementFactory.threadMXBean instanceof ThreadMXBean &&
                ManagementFactory.threadMXBean.threadAllocatedMemorySupported &&
                ManagementFactory.threadMXBean.threadAllocatedMemoryEnabled
    })
    void "resolving #placeholder again allocates nothing for each setting of a loaded configuration file"() {
        given:
        int settings = 5000
        def yaml = 'app.names: [one, two]\nother:\n' + (0..<settings).collect { "  setting$it: value$it" }.join('\n')
        def source = new SpringBootYamlPropertySourceLoader().load('loaded', new ByteArrayResource(yaml.bytes)).first()
        def threads = (ThreadMXBean) ManagementFactory.threadMXBean

        expect:
        environmentRunner(true) { it.addLast(source) }.run { context ->
            assert !context.startupFailure
            def beanFactory = context.beanFactory
            10.times { assert beanFactory.resolveEmbeddedValue(placeholder) == value }

            int calls = 200
            long before = threads.currentThreadAllocatedBytes
            for (int i = 0; i < calls; i++) {
                beanFactory.resolveEmbeddedValue(placeholder)
            }
            long allocated = (threads.currentThreadAllocatedBytes - before).intdiv(calls)
            // the smallest object takes 16 bytes, or 8 with the compact headers of later JDKs
            assert allocated < 8 * settings
        }

        where:
        placeholder               | value
        '${app.names:empty}'      | 'one,two'
        '${app.missing:fallback}' | 'fallback'
    }

    void "a placeholder resolved again is not bound again with a source backed by a #type of many entries"() {
        given: 'entries in many buckets, which a Hashtable iterates in one order by entrySet() and in another by forEach()'
        configuration['app.names[0]'] = 'one'
        100.times { configuration["app.setting$it".toString()] = 'value' }
        def environment = new CountingEnvironment()
        def runner = contextRunner(load('app.unrelated: value')).withInitializer { context ->
            context.environment = environment
            environment.propertySources.addFirst(new MapPropertySource('mutable', configuration))
            ConfigurationPropertySources.attach(environment)
        }

        expect:
        runner.run { context ->
            assert !context.startupFailure
            assertBoundOnce(context, environment, '${app.names:none}', 'one')
            assertBoundOnce(context, environment, '${app.missing:none}', 'none')

            // bound anew after a change, and then not again
            configuration['app.names[0]'] = 'two'
            assertBoundOnce(context, environment, '${app.names:none}', 'two')
        }

        where:
        configuration << [new Hashtable<String, Object>(), new Properties()]
        type = configuration.getClass().simpleName
    }

    void "a placeholder resolved again does not wait for the lock of a source backed by Properties"() {
        given:
        def configuration = new Properties()
        configuration['app.names[0]'] = 'one'
        def executor = Executors.newSingleThreadExecutor()

        expect:
        environmentRunner(false) { it.addFirst(new MapPropertySource('mutable', configuration)) }.run { context ->
            assert !context.startupFailure
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names:none}') }
            assert names() == 'one'
            synchronized (configuration) {
                assert executor.submit(names as Callable<String>).get(30, TimeUnit.SECONDS) == 'one'
            }
        }

        cleanup:
        executor.shutdownNow()
    }

    void "a placeholder resolved again follows a change inside a mutable value"() {
        given:
        def element = new StringBuilder('one')
        def list = ['one']

        expect:
        environmentRunner(false) {
            it.addFirst(new MapPropertySource('mutable', ['app.names[0]': element, 'app.all-names': list]))
        }.run { context ->
            assert !context.startupFailure
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names:none}') }
            def allNames = { context.beanFactory.resolveEmbeddedValue('${app.allNames:none}') }
            assert names() == 'one'
            assert allNames() == 'one'

            element.append(' more')
            list << 'two'
            assert names() == 'one more'
            assert allNames() == 'one,two'
        }
    }

    void "an element that makes up its value each time it is read is read once for each placeholder resolved, with the configurationProperties source #description"() {
        given:
        int counter = 0
        Map<String, Object> configuration = ['app.names[0]': "${-> ++counter}"]

        expect:
        environmentRunner(attached) { it.addFirst(new MapPropertySource('mutable', configuration)) }.run { context ->
            assert !context.startupFailure
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names}') }
            assert names() == '1'
            assert names() == '2'
            assert names() == '3'
        }

        where:
        description    | attached
        'attached'     | true
        'not attached' | false
    }

    void "a placeholder resolved again follows the changes of a #type, which cannot be inspected, #where"() {
        given:
        Map<String, Object> elsewhere = [:]
        def custom = type.getConstructor(Map).newInstance(elsewhere)

        expect:
        environmentRunner(attached) { it.addFirst(inComposite ? composite('composite', custom) : custom) }.run { context ->
            assert !context.startupFailure
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names:none}') }
            assert names() == 'none'

            elsewhere['app.names[0]'] = 'one'
            assert names() == 'one'

            elsewhere['app.names[0]'] = 'next'
            assert names() == 'next'

            elsewhere.remove('app.names[0]')
            assert names() == 'none'
        }

        where:
        type                    | inComposite | attached
        CustomMapPropertySource | false       | true
        CustomMapPropertySource | false       | false
        CustomMapPropertySource | true        | true
        CustomMapPropertySource | true        | false
        CustomPropertySource    | false       | true
        CustomPropertySource    | false       | false
        where = "${inComposite ? 'in a composite' : 'by itself'}, ${attached ? 'attached' : 'not attached'}"
    }

    void "a placeholder resolved again follows a value that is made up by #description"() {
        given:
        def value = 'one'
        def configuration = map { Object key -> key == 'app.allnames' ? value : null }

        expect:
        environmentRunner(attached) { it.addFirst(new MapPropertySource('dynamic', configuration)) }.run { context ->
            assert !context.startupFailure
            def allNames = { context.beanFactory.resolveEmbeddedValue('${app.allNames:none}') }
            assert allNames() == 'one'

            // no entry changes
            value = 'two'
            assert allNames() == 'two'

            value = null
            assert allNames() == 'none'
        }

        where:
        [description, map, attached] << [
                [
                        ['a map with a default', { Closure values -> [:].withDefault(false, false, values) }],
                        ['a subclass of LinkedHashMap', { Closure values -> new ComputingMap(values) }],
                        ['a map within an unmodifiable one', { Closure values -> Collections.unmodifiableMap(new ComputingMap(values)) }]
                ],
                [true, false]
        ].combinations().collect { it.flatten() }
    }

    void "a placeholder resolved again follows the parent of the environment, whose attached source it reads"() {
        given:
        def parent = new StandardEnvironment()
        Map<String, Object> configuration = ['app.other': 'value']
        parent.propertySources.addFirst(new MapPropertySource('mutable', configuration))
        ConfigurationPropertySources.attach(parent)

        expect:
        contextRunner(load('app.unrelated: value')).withInitializer { context ->
            detach(context.environment)
            context.environment.merge(parent)
        }.run { context ->
            assert !context.startupFailure
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names:none}') }
            def allNames = { context.beanFactory.resolveEmbeddedValue('${app.allNames:none}') }
            assert names() == 'none'
            assert allNames() == 'none'

            // in a source both environments have
            configuration['app.names[0]'] = 'one'
            configuration['app.all-names[0]'] = 'two'
            assert names() == 'one'
            assert allNames() == 'two'

            // in sources only the parent has
            parent.propertySources.addFirst(load('app.names: [added]\napp.all-names: [too]', 'added'))
            assert names() == 'added'
            assert allNames() == 'too'

            parent.propertySources.replace('added', load('app.names: [replaced]\napp.all-names: [as well]', 'added'))
            assert names() == 'replaced'
            assert allNames() == 'as well'

            parent.propertySources.remove('added')
            assert names() == 'one'
            assert allNames() == 'two'
        }
    }

    void "a value that a list had only at the moment it was read is not remembered, with the configurationProperties source #description"() {
        given:
        Map<String, Object> configuration = new ConcurrentHashMap<>(['app.all-names[0]': 'one', 'app.names[0]': 'other'])
        def source = new ChangingPropertySource('app.all-names[0]', configuration)

        expect:
        environmentRunner(attached) { it.addFirst(source) }.run { context ->
            assert !context.startupFailure
            assert context.beanFactory.resolveEmbeddedValue('${app.names}') == 'other'

            // another thread writes it just before it is read, and writes the former value back just after
            source.changeWhileRead('two')
            assert context.beanFactory.resolveEmbeddedValue('${app.allNames}') == 'two'
            assert configuration['app.all-names[0]'] == 'one'

            assert context.beanFactory.resolveEmbeddedValue('${app.allNames}') == 'one'
        }

        cleanup:
        source.close()

        where:
        attached << [true, false]
        description = attached ? 'attached' : 'not attached'
    }

    void "a value written over and over while a list is read is not remembered, with the configurationProperties source #description"() {
        given:
        def rounds = 150
        Map<String, Object> configuration = new ConcurrentHashMap<>()
        def barrier = new CyclicBarrier(2)
        def executor = Executors.newSingleThreadExecutor()

        expect:
        environmentRunner(attached) { it.addFirst(new MapPropertySource('mutable', configuration)) }.run { context ->
            assert !context.startupFailure
            def writer = executor.submit {
                rounds.times { round ->
                    String key = "app.names${round}[0]"
                    configuration[key] = 'one'
                    barrier.await(30, TimeUnit.SECONDS)
                    200.times {
                        configuration[key] = 'two'
                        configuration[key] = 'one'
                    }
                    barrier.await(30, TimeUnit.SECONDS)
                    // read by the other thread, while nothing is written
                    barrier.await(30, TimeUnit.SECONDS)
                }
            }
            rounds.times { round ->
                def names = { context.beanFactory.resolveEmbeddedValue('${app.names' + round + ':none}') }
                barrier.await(30, TimeUnit.SECONDS)
                10.times { assert names() in ['one', 'two'] }
                barrier.await(30, TimeUnit.SECONDS)
                assert names() == 'one'
                barrier.await(30, TimeUnit.SECONDS)
            }
            writer.get(30, TimeUnit.SECONDS)
        }

        cleanup:
        executor.shutdownNow()

        where:
        attached << [true, false]
        description = attached ? 'attached' : 'not attached'
    }

    void "a placeholder resolved again follows Spring Boot's caching of the names it mapped, for #scope, until it is #ended"() {
        given:
        Map<String, Object> configuration = ['app.other': 'value']
        def source = new MapPropertySource('mutable', configuration)

        expect:
        environmentRunner(true) { it.addFirst(source) }.run { context ->
            assert !context.startupFailure
            def allNames = { context.beanFactory.resolveEmbeddedValue('${app.allNames:none}') }
            def caching = ofSource ? ConfigurationPropertyCaching.get(context.environment, source) :
                    ConfigurationPropertyCaching.get(context.environment)
            caching.enable()
            assert allNames() == 'none'

            // the name is not mapped as long as Spring Boot keeps the names it has
            configuration['app.allNames[0]'] = 'new'
            assert allNames() == 'none'
            assert allNames() == 'none'

            end(caching)
            assert allNames() == 'new'
            assert allNames() == 'new'
        }

        where:
        [ofSource, ended, end] << [
                [true, false],
                [['cleared', { it.clear() }], ['disabled', { it.disable() }]]
        ].combinations().collect { it.flatten() }
        scope = ofSource ? 'a source' : 'all sources'
    }

    void "reading a placeholder does not have Spring Boot keep the names it mapped any longer"() {
        given:
        Map<String, Object> configuration = ['app.other': 'value']

        expect:
        environmentRunner(true) { it.addFirst(new MapPropertySource('mutable', configuration)) }.run { context ->
            assert !context.startupFailure
            def allNames = { context.beanFactory.resolveEmbeddedValue('${app.allNames:none}') }
            def caching = ConfigurationPropertyCaching.get(context.environment)
            caching.enable()
            assert allNames() == 'none'

            // binding leaves the names cleared, so they are mapped again by the next use
            caching.clear()
            assert allNames() == 'none'
            configuration['app.allNames[0]'] = 'new'
            assert allNames() == 'new'
        }
    }

    void "a placeholder resolved again follows the name of the non-option arguments of the command line"() {
        given:
        def commandLine = new SimpleCommandLinePropertySource('--app.other=value', 'one', 'two')

        expect:
        environmentRunner(attached) { it.addFirst(commandLine) }.run { context ->
            assert !context.startupFailure
            def allNames = { context.beanFactory.resolveEmbeddedValue('${app.allNames:none}') }
            assert allNames() == 'none'

            commandLine.nonOptionArgsPropertyName = 'app.allnames'
            assert allNames() == 'one,two'

            commandLine.nonOptionArgsPropertyName = 'app.other-names'
            assert allNames() == 'none'
        }

        where:
        attached << [true, false]
    }

    void "a placeholder resolved again follows a change inside a #type.simpleName, which extends an immutable type"() {
        given:
        def number = type.getConstructor().newInstance()

        expect:
        environmentRunner(attached) { it.addFirst(new MapPropertySource('mutable', ['app.names[0]': number])) }.run { context ->
            assert !context.startupFailure
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names:none}') }
            assert names() == '1'

            number.text = '2'
            assert names() == '2'
        }

        where:
        [type, attached] << [[MutableDecimal, MutableInteger], [true, false]].combinations()
    }

    void "a placeholder resolved again follows the values set for the Grails environment"() {
        given:
        def key = "environments.${grails.util.Environment.current.name}.app.names[0]".toString()
        Map<String, Object> configuration = [(key): 'one']

        expect:
        environmentRunner(attached) {
            it.addFirst(new MapPropertySource('mutable', configuration))
            // adds the source that is aware of the Grails environment
            new PropertySourcesConfig(it)
        }.run { context ->
            assert !context.startupFailure
            def names = { context.beanFactory.resolveEmbeddedValue('${app.names:none}') }
            assert names() == 'one'

            configuration[key] = 'next'
            assert names() == 'next'
        }

        where:
        attached << [true, false]
    }

    void "a random value is made up each time"() {
        expect:
        environmentRunner(false) { it.addLast(new RandomValuePropertySource()) }.run { context ->
            assert !context.startupFailure
            // not the name the source has it under, so it is read as the binder matches it
            def random = { context.beanFactory.resolveEmbeddedValue('${Random.uuid}') }
            def first = random()
            assert UUID.fromString(first)
            assert random() != first
        }
    }

    void "the placeholders in the elements of a list are resolved anew each time"() {
        given:
        Map<String, Object> configuration = ['app.origin': 'https://first.example.com']
        def runner = contextRunner(load('app.origins: ["${app.origin}"]'))
                .withInitializer { context ->
                    context.environment.propertySources.addFirst(new MapPropertySource('mutable', configuration))
                }

        expect:
        runner.run { context ->
            assert !context.startupFailure
            assert context.beanFactory.resolveEmbeddedValue('${app.origins}') == 'https://first.example.com'

            configuration['app.origin'] = 'https://second.example.com'
            assert context.beanFactory.resolveEmbeddedValue('${app.origins}') == 'https://second.example.com'
        }
    }

    void "a value set under the name of a list after the list was read is used instead of the list"() {
        given:
        def runner = contextRunner(load('app.names: [first, second]'))

        expect:
        runner.run { context ->
            assert !context.startupFailure
            assert context.beanFactory.resolveEmbeddedValue('${app.names}') == 'first,second'

            context.environment.propertySources.addLast(new MapPropertySource('lower', ['app.names': 'single']))
            assert context.beanFactory.resolveEmbeddedValue('${app.names}') == 'single'
        }
    }

    void "relaxed names and lists of objects resolve the same way each time"() {
        given:
        def runner = contextRunner(load('app.allowed-origins: [first, second]\napp.items: [{name: first}]'))

        expect:
        runner.run { context ->
            assert !context.startupFailure
            def beanFactory = context.beanFactory
            2.times {
                assert beanFactory.resolveEmbeddedValue('${app.allowedOrigins}') == 'first,second'
                assert beanFactory.resolveEmbeddedValue('${app.allowed-origins}') == 'first,second'
                assert beanFactory.resolveEmbeddedValue('${app.items}') == '${app.items}'
                assert beanFactory.resolveEmbeddedValue('${app.items:none}') == 'none'
            }
        }
    }

    void "placeholders still resolve after more names than are remembered"() {
        given:
        def runner = contextRunner(load('app.names: [first, second]'))

        expect:
        runner.run { context ->
            assert !context.startupFailure
            def beanFactory = context.beanFactory
            3000.times {
                assert beanFactory.resolveEmbeddedValue('${app.missing' + it + ':none}') == 'none'
            }
            assert beanFactory.resolveEmbeddedValue('${app.names}') == 'first,second'
            assert beanFactory.resolveEmbeddedValue('${app.missing2999:other}') == 'other'
        }
    }

    private static ApplicationContextRunner contextRunner(NavigableMapPropertySource configuration) {
        new ApplicationContextRunner()
                .withInitializer { context ->
                    context.environment.propertySources.addFirst(configuration)
                    // as SpringApplication sets it, so that a comma-separated value converts to a List or an array
                    context.beanFactory.conversionService = ApplicationConversionService.sharedInstance
                }
                .withUserConfiguration(PlaceholderConfiguration)
    }

    private static ApplicationContextRunner environmentRunner(boolean attached, Consumer<MutablePropertySources> customizer) {
        contextRunner(load('app.unrelated: value')).withInitializer { context ->
            customizer.accept(context.environment.propertySources)
            if (attached) {
                // as SpringApplication attaches it
                ConfigurationPropertySources.attach(context.environment)
            }
            else {
                detach(context.environment)
            }
        }
    }

    /**
     * Binding iterates the property sources several times, and comparing them with what they held does so once.
     */
    private static void assertBoundOnce(ConfigurableApplicationContext context, CountingEnvironment environment, String placeholder, String value) {
        def iterations = {
            int before = environment.propertySources.iterations
            assert context.beanFactory.resolveEmbeddedValue(placeholder) == value
            environment.propertySources.iterations - before
        }
        int first = iterations()
        3.times { assert iterations() < first }
    }

    // the context runner attaches the source too
    private static void detach(ConfigurableEnvironment environment) {
        environment.propertySources.findAll { ConfigurationPropertySources.isAttachedConfigurationPropertySource(it) }
                .each { environment.propertySources.remove(it.name) }
    }

    private static CompositePropertySource composite(String name, PropertySource<?>... children) {
        def composite = new CompositePropertySource(name)
        children.each { composite.addPropertySource(it) }
        composite
    }

    // sources of the types an application has besides those of the runner
    private static void addApplicationSources(ConfigurableEnvironment environment) {
        def plugin = load('plugin.enabled: true', 'plugin')
        environment.propertySources.with {
            addFirst(new PropertySource.StubPropertySource('servletContextInitParams'))
            addLast(new RandomValuePropertySource())
            addLast(new OriginTrackedMapPropertySource('tracked', ['app.tracked': OriginTrackedValue.of('value')]))
            // as Spring Boot loads a configuration file
            addLast(new OriginTrackedMapPropertySource('loaded', Collections.unmodifiableMap(['app.loaded': OriginTrackedValue.of('value')]), true))
            addLast(new PrefixedMapPropertySource('grails.plugins.sample', plugin))
            addLast(plugin)
        }
        new SystemEnvironmentPropertySourceEnvironmentPostProcessor().postProcessEnvironment(environment, new SpringApplication())
    }

    private static NavigableMapPropertySource load(String yaml, String name = 'test') {
        (NavigableMapPropertySource) new YamlPropertySourceLoader().load(name, new ByteArrayResource(yaml.bytes)).first()
    }

    // the environment as PropertySourcesPlaceholderConfigurer adds it to the sources it builds itself
    private static PropertySource<Environment> environmentPropertySource(Environment environment) {
        new PropertySource<Environment>(PropertySourcesPlaceholderConfigurer.ENVIRONMENT_PROPERTIES_PROPERTY_SOURCE_NAME, environment) {
            @Override
            Object getProperty(String name) {
                environment.getProperty(name)
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class PlaceholderConfiguration {

        // a static bean method, as CoreGrailsPlugin registers it, because the configurer is a BeanFactoryPostProcessor
        @Bean
        static GrailsPlaceholderConfigurer grailsPlaceholderConfigurer() {
            new GrailsPlaceholderConfigurer()
        }
    }

    static class ListValues {

        @Value('${app.names}')
        List<String> list

        @Value('${app.names}')
        String[] array

        @Value('${app.names}')
        String text
    }

    static class OriginValues {

        @Value('${app.origins}')
        List<String> origins
    }

    static class CorsValues {

        @Value('${grails.cors.allowedOrigins}')
        List<String> allowedOrigins

        @Value('${grails.cors.allowedOrigins}')
        String text
    }

    static class ObjectListValues {

        @Value('${app.items}')
        String items

        @Value('${app.items:none}')
        String itemsOrDefault
    }

    static class FallbackValues {

        @Value('${app.names:fallback}')
        String names

        @Value('${app.scalar:fallback}')
        String scalar
    }
}
class TestBean {
    String name
}

class CountingEnvironment extends StandardEnvironment {

    CountingEnvironment() {
        super(new CountingPropertySources())
    }
}

class CountingPropertySources extends MutablePropertySources {

    int iterations

    @Override
    Iterator<PropertySource<?>> iterator() {
        iterations++
        super.iterator()
    }
}

/**
 * Finds values that none of its entries hold.
 */
class ComputingMap extends LinkedHashMap<String, Object> {

    private final Closure values

    ComputingMap(Closure values) {
        this.values = values
    }

    @Override
    Object get(Object key) {
        values.call(key)
    }
}

/**
 * Has another thread change a value between the moment Spring Boot looks for the names of the source and the moment it
 * reads the value, and change it back right after, when Spring Boot asks where the value comes from.
 */
class ChangingPropertySource extends MapPropertySource implements PropertySourceInfo, OriginLookup<String>, Closeable {

    private final String key
    private final Map<String, Object> entries
    private final CyclicBarrier barrier = new CyclicBarrier(2)
    private final ExecutorService writer = Executors.newSingleThreadExecutor()
    private volatile boolean changing
    private volatile boolean changed

    ChangingPropertySource(String key, Map<String, Object> entries) {
        super('changing', entries)
        this.key = key
        this.entries = entries
    }

    void changeWhileRead(String value) {
        changing = true
        // by local names, as a property source looks up its own properties by getProperty, which Groovy calls for a field in a closure
        def (map, name, turns) = [entries, key, barrier]
        def former = map.get(name)
        writer.submit {
            [value, former].each {
                turns.await(30, TimeUnit.SECONDS)
                map.put(name, it)
                turns.await(30, TimeUnit.SECONDS)
            }
        }
    }

    private void letWrite() {
        barrier.await(30, TimeUnit.SECONDS)
        barrier.await(30, TimeUnit.SECONDS)
    }

    @Override
    boolean isImmutable() {
        if (changing) {
            changing = false
            letWrite()
            changed = true
        }
        false
    }

    @Override
    Origin getOrigin(String name) {
        if (changed && name == key) {
            changed = false
            letWrite()
        }
        null
    }

    @Override
    void close() {
        writer.shutdownNow()
    }
}

class MutableDecimal extends BigDecimal {

    String text = '1'

    MutableDecimal() {
        super(1)
    }

    @Override
    String toString() {
        text
    }
}

class MutableInteger extends BigInteger {

    String text = '1'

    MutableInteger() {
        super('1')
    }

    @Override
    String toString() {
        text
    }
}

/**
 * Reads its properties from somewhere other than its map, as a source backed by a remote service does.
 */
class CustomMapPropertySource extends MapPropertySource {

    private final Map<String, Object> elsewhere

    CustomMapPropertySource(Map<String, Object> elsewhere) {
        super('custom', [:])
        this.elsewhere = elsewhere
    }

    @Override
    Object getProperty(String name) {
        elsewhere[name]
    }

    @Override
    String[] getPropertyNames() {
        elsewhere.keySet() as String[]
    }
}

class CustomPropertySource extends PropertySource<Object> {

    private final Map<String, Object> elsewhere

    CustomPropertySource(Map<String, Object> elsewhere) {
        super('custom', new Object())
        this.elsewhere = elsewhere
    }

    @Override
    Object getProperty(String name) {
        elsewhere[name]
    }
}
