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
package org.apache.grails.core.cli

import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.MutablePropertySources
import org.springframework.core.env.PropertySource

import org.grails.build.parsing.CommandLine
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

class ConfigReportToolSpec extends Specification {

    @TempDir
    File tempDir

    ConfigReportTool command

    ConfigurableApplicationContext applicationContext

    ConfigurableEnvironment environment

    MutablePropertySources propertySources

    def setup() {
        propertySources = new MutablePropertySources()
        environment = Mock(ConfigurableEnvironment)
        environment.getPropertySources() >> propertySources
        applicationContext = Mock(ConfigurableApplicationContext)
        applicationContext.getEnvironment() >> environment

        command = new ConfigReportTool()
        command.applicationContext = applicationContext
    }

    def "command name is derived from class name"() {
        expect:
        command.name == 'config-report'
    }

    def "command has a description"() {
        expect:
        command.description == 'Generates an AsciiDoc report of the application configuration'
    }

    def "handle generates AsciiDoc report file"() {
        given:
        Map<String, Object> props = [
            'grails.codegen.defaultPackage': 'myapp',
            'server.port': '8080',
            'spring.main.banner-mode': 'off',
            'my.custom.prop': 'value'
        ]
        propertySources.addFirst(new MapPropertySource('test', props))
        props.each { String key, Object value ->
            environment.getProperty(key) >> value.toString()
        }

        // Write the report to a temp dir: writing it into the project directory races with
        // other specs in this module (e.g. DevelopmentModeWatchSpec) that walk the project
        // tree in a parallel fork while the report file appears and is deleted again
        ExecutionContext executionContext = Spy(new ExecutionContext(Mock(CommandLine))) {
            getBaseDir() >> tempDir
        }

        when:
        boolean result = command.handle(executionContext)

        then:
        result

        and: "report file is written to the base directory"
        File reportFile = new File(executionContext.baseDir, ConfigReportTool.DEFAULT_REPORT_FILE)
        reportFile.exists()

        and: "report has correct AsciiDoc structure"
        String content = reportFile.text
        content.contains('= Grails Application Configuration Report')

        and: "known Grails properties appear in their metadata category sections"
        content.contains('`grails.codegen.defaultPackage`')

        and: "unknown runtime properties appear in the Other Properties section"
        content.contains('== Other Properties')
        content.contains('`server.port`')
        content.contains('`8080`')
        content.contains('`spring.main.banner-mode`')
        content.contains('`off`')
        content.contains('`my.custom.prop`')
        content.contains('`value`')

        cleanup:
        reportFile?.delete()
    }

    def "handle returns false when an error occurs"() {
        given:
        ConfigurableApplicationContext failingContext = Mock(ConfigurableApplicationContext)
        failingContext.getEnvironment() >> { throw new RuntimeException('test error') }
        ConfigReportTool failingCommand = new ConfigReportTool()
        failingCommand.applicationContext = failingContext
        ExecutionContext executionContext = new ExecutionContext(Mock(CommandLine))

        when:
        boolean result = failingCommand.handle(executionContext)

        then:
        !result
    }

    def "collectProperties gathers from all enumerable property sources"() {
        given:
        Map<String, Object> yamlProps = ['myapp.yaml.greeting': 'Hello']
        Map<String, Object> groovyProps = ['myapp.groovy.name': 'TestApp']
        propertySources.addLast(new MapPropertySource('yaml', yamlProps))
        propertySources.addLast(new MapPropertySource('groovy', groovyProps))
        environment.getProperty('myapp.yaml.greeting') >> 'Hello'
        environment.getProperty('myapp.groovy.name') >> 'TestApp'

        when:
        Map<String, String> result = command.collectProperties(environment)

        then:
        result['myapp.yaml.greeting'] == 'Hello'
        result['myapp.groovy.name'] == 'TestApp'
    }

    def "collectProperties respects property source precedence"() {
        given: 'two sources with the same key, higher-priority source listed first'
        Map<String, Object> overrideProps = ['app.name': 'Override']
        Map<String, Object> defaultProps = ['app.name': 'Default']
        propertySources.addLast(new MapPropertySource('override', overrideProps))
        propertySources.addLast(new MapPropertySource('default', defaultProps))
        environment.getProperty('app.name') >> 'Override'

        when:
        Map<String, String> result = command.collectProperties(environment)

        then: 'the higher-priority value wins'
        result['app.name'] == 'Override'
    }

    def "collectProperties skips properties that resolve to null"() {
        given:
        Map<String, Object> props = ['app.present': 'value', 'app.missing': 'placeholder']
        propertySources.addFirst(new MapPropertySource('test', props))
        environment.getProperty('app.present') >> 'value'
        environment.getProperty('app.missing') >> null

        when:
        Map<String, String> result = command.collectProperties(environment)

        then:
        result.containsKey('app.present')
        !result.containsKey('app.missing')
    }

    def "collectProperties handles resolution errors gracefully"() {
        given:
        Map<String, Object> props = ['app.good': 'value', 'app.bad': '${unresolved}']
        propertySources.addFirst(new MapPropertySource('test', props))
        environment.getProperty('app.good') >> 'value'
        environment.getProperty('app.bad') >> { throw new IllegalArgumentException('unresolved placeholder') }

        when:
        Map<String, String> result = command.collectProperties(environment)

        then: 'the good property is collected and the bad one is skipped'
        result['app.good'] == 'value'
        !result.containsKey('app.bad')
    }

    def "collectProperties reads only the property sources that can list their properties"() {
        given: 'a source that resolves a property it cannot list, and one that lists its properties'
        propertySources.addFirst(new PropertySource<Object>('computed', new Object()) {

            @Override
            Object getProperty(String name) {
                name == 'app.computed' ? 'computed' : null
            }
        })
        propertySources.addLast(new MapPropertySource('listed', ['app.listed': 'listed']))
        environment.getProperty('app.listed') >> 'listed'
        environment.getProperty('app.computed') >> 'computed'

        expect:
        command.collectProperties(environment) == ['app.listed': 'listed']
    }

    def "writeReport uses 3-column format with metadata categories"() {
        given:
        Map<String, String> runtimeProperties = new TreeMap<String, String>()
        runtimeProperties.put('grails.gorm.autoFlush', 'true')
        runtimeProperties.put('grails.codegen.defaultPackage', 'example.app')
        runtimeProperties.put('server.port', '8080')

        File reportFile = new File(tempDir, 'test-report.adoc')

        when:
        command.writeReport(runtimeProperties, reportFile)

        then:
        String content = reportFile.text

        and: "report has correct AsciiDoc header"
        content.startsWith('= Grails Application Configuration Report')
        content.contains(':toc: left')

        and: "metadata categories are used as section headers"
        content.contains('== Core Properties')
        content.contains('== GORM')

        and: "3-column table format is used for known properties"
        content.contains('[cols="2,5,2", options="header"]')
        content.contains('| Property | Description | Default')

        and: "known properties appear with descriptions"
        content.contains('`grails.codegen.defaultPackage`')
        content.contains('`grails.gorm.autoFlush`')

        and: "runtime values override static defaults for known properties"
        content.contains('`example.app`')
        content.contains('`true`')

        and: "unknown runtime properties go to Other Properties section"
        content.contains('== Other Properties')
        content.contains('`server.port`')
        content.contains('`8080`')
    }

    def "writeReport shows static defaults when no runtime value exists"() {
        given: "no runtime properties provided"
        Map<String, String> runtimeProperties = new TreeMap<String, String>()
        File reportFile = new File(tempDir, 'defaults-report.adoc')

        when:
        command.writeReport(runtimeProperties, reportFile)

        then:
        String content = reportFile.text

        and: "metadata categories are still present with static defaults"
        content.contains('== Core Properties')
        content.contains('`grails.codegen.defaultPackage`')
        content.contains('Set by project template')
    }

    def "writeReport runtime values override static defaults"() {
        given:
        Map<String, String> runtimeProperties = new TreeMap<String, String>()
        runtimeProperties.put('grails.codegen.defaultPackage', 'example.api')

        File reportFile = new File(tempDir, 'override-report.adoc')

        when:
        command.writeReport(runtimeProperties, reportFile)

        then:
        String content = reportFile.text

        and: "runtime value overrides the static default"
        content.contains('`example.api`')
    }

    def "writeReport escapes pipe characters in values"() {
        given:
        Map<String, String> runtimeProperties = new TreeMap<String, String>()
        runtimeProperties.put('test.key', 'value|with|pipes')

        File reportFile = new File(tempDir, 'escape-test.adoc')

        when:
        command.writeReport(runtimeProperties, reportFile)

        then:
        String content = reportFile.text
        content.contains('value\\|with\\|pipes')
        !content.contains('value|with|pipes')
    }

    def "writeReport handles empty configuration with no Other Properties"() {
        given:
        Map<String, String> runtimeProperties = new TreeMap<String, String>()
        File reportFile = new File(tempDir, 'empty-report.adoc')

        when:
        command.writeReport(runtimeProperties, reportFile)

        then:
        reportFile.exists()
        String content = reportFile.text
        content.contains('= Grails Application Configuration Report')

        and: "metadata categories still appear from the metadata"
        content.contains('== Core Properties')

        and: "no Other Properties section when no unknown runtime properties"
        !content.contains('== Other Properties')
    }

    def "writeReport puts only unknown runtime properties in Other Properties"() {
        given:
        Map<String, String> runtimeProperties = new TreeMap<String, String>()
        runtimeProperties.put('custom.app.setting', 'myvalue')
        runtimeProperties.put('grails.codegen.defaultPackage', 'example.app')

        File reportFile = new File(tempDir, 'other-props-report.adoc')

        when:
        command.writeReport(runtimeProperties, reportFile)

        then:
        String content = reportFile.text

        and: "known property is in its category, not in Other Properties"
        content.contains('== Core Properties')
        content.contains('`grails.codegen.defaultPackage`')

        and: "unknown property appears in Other Properties"
        content.contains('== Other Properties')
        content.contains('`custom.app.setting`')
        content.contains('`myvalue`')

        and: "Other Properties uses 2-column format"
        int otherIdx = content.indexOf('== Other Properties')
        String otherSection = content.substring(otherIdx)
        otherSection.contains('[cols="2,3", options="header"]')
        otherSection.contains('| Property | Default')
    }

    def "writeReport moves environment-derived properties to environment section"() {
        given:
        Map<String, String> runtimeProperties = new TreeMap<String, String>()
        runtimeProperties.put('my.custom.value', 'custom')
        runtimeProperties.put('grails.codegen.defaultPackage', 'example.app')
        File reportFile = new File(tempDir, 'env-report.adoc')

        and:
        String envKey = 'MY_CUSTOM_VALUE'
        String originalValue = System.getenv(envKey)
        setEnvVar(envKey, 'from-env')

        when:
        command.writeReport(runtimeProperties, reportFile)

        then:
        String content = reportFile.text
        int envIndex = content.indexOf('== Environment Properties')
        envIndex > -1
        String envSection = content.substring(envIndex)
        envSection.contains('`my.custom.value`')
        envSection.contains('`custom`')

        and:
        int otherIndex = content.indexOf('== Other Properties')
        String otherSection = otherIndex > -1 ? content.substring(otherIndex, envIndex) : ''
        !otherSection.contains('`my.custom.value`')

        cleanup:
        if (originalValue != null) {
            setEnvVar(envKey, originalValue)
        }
        else {
            clearEnvVar(envKey)
        }
    }

    def "writeReport writes the Other Properties and then the Environment Properties, a line apart"() {
        given: 'a property the metadata does not know, and one that an environment variable of every process, PATH, sets'
        Map<String, String> runtimeProperties = new TreeMap<String, String>(['custom.app.setting': 'myvalue', 'path': '/usr/bin'])
        File reportFile = new File(tempDir, 'sections-report.adoc')

        when:
        command.writeReport(runtimeProperties, reportFile)
        List<String> lines = reportFile.readLines('UTF-8')

        then:
        System.getenv().keySet().any { String variable -> variable.equalsIgnoreCase('PATH') }
        lines.subList(lines.indexOf('== Other Properties'), lines.size()) == [
                '== Other Properties', '', '[cols="2,3", options="header"]', '|===', '| Property | Default', '',
                '| `custom.app.setting`', '| `myvalue`', '', '|===',
                '',
                '== Environment Properties', '', '[cols="2,3", options="header"]', '|===', '| Property | Default', '',
                '| `path`', '| `/usr/bin`', '', '|===']
    }

    @Unroll
    def "loadPropertyMetadata leaves out #what, and reads the rest"() {
        given:
        Map<String, String> files = ['META-INF/spring-configuration-metadata.json': metadata]
        if (plugin) {
            files.put('META-INF/grails-plugin.xml', '<plugin name="acme"/>')
        }
        URLClassLoader classLoader = new URLClassLoader([classpathRoot('metadata', files).toURI().toURL()] as URL[], (ClassLoader) null)

        when:
        ConfigReportTool.MetadataResult metadataResult = command.loadPropertyMetadata(classLoader)

        then:
        metadataResult.properties.collect { ConfigReportTool.ConfigPropertyMetadata property -> [property.name, property.group] } == properties
        metadataResult.groupDescriptions == groups

        cleanup:
        classLoader?.close()

        where:
        what                                                                    | plugin | metadata                                                                                                                                       || properties                                                                                  | groups
        'a document that is not an object'                                      | false  | '[{"name": "grails.a"}]'                                                                                                                       || []                                                                                          | [:]
        'properties that are not a list'                                        | false  | '{"groups": [{"name": "grails", "description": "Core"}], "properties": {"name": "grails.a"}}'                                                 || []                                                                                          | [grails: 'Core']
        'a property that is not an object, or has no name that is text'         | false  | '{"properties": ["grails.a", {"name": 1}, {"description": "No name"}, {"name": "grails.b"}]}'                                                  || [['grails.b', 'grails']]                                                                    | [:]
        'a group that is not an object, or has no name or description of text'  | false  | '{"groups": ["grails", {"name": 1, "description": "One"}, {"name": "grails"}, {"name": "dataSource", "description": "Data Source"}], ' +
                                                                                           '"properties": [{"name": "dataSource.url"}, {"name": "grails.c"}]}'                                                                         || [['dataSource.url', 'dataSource'], ['grails.c', 'grails']]                                  | [dataSource: 'Data Source']
        'the properties of a library outside the namespaces of Grails'          | false  | '{"properties": [{"name": "server.port"}, {"name": "hibernate.cache.use_query_cache"}, {"name": "dataSource.pooled"}, {"name": "grails.d"}]}' || [['dataSource.pooled', 'dataSource'], ['grails.d', 'grails'], ['hibernate.cache.use_query_cache', 'hibernate.cache']] | [:]
        'nothing of a plugin, a property without a dot too'                     | true   | '{"properties": [{"name": "acme"}, {"name": "acme.enabled", "group": "switches"}]}'                                                          || [['acme', 'acme'], ['acme.enabled', 'switches']]                                            | [:]
    }

    def "loadPropertyMetadata gives a property the description and the type of text when its metadata has none of them"() {
        given:
        URLClassLoader classLoader = new URLClassLoader([classpathRoot('metadata', ['META-INF/spring-configuration-metadata.json': '''{
                "properties": [
                    {"name": "grails.plain"},
                    {"name": "grails.odd", "description": 1, "type": ["java.lang.Integer"], "defaultValue": [1, 2]},
                    {"name": "grails.full", "description": "Full.", "type": "java.lang.Integer", "defaultValue": 3}
                ]
            }''']).toURI().toURL()] as URL[], (ClassLoader) null)

        when:
        List<ConfigReportTool.ConfigPropertyMetadata> properties = command.loadPropertyMetadata(classLoader).properties

        then:
        properties.collect { ConfigReportTool.ConfigPropertyMetadata property -> [property.name, property.type, property.description, property.defaultValue] } == [
                ['grails.full', 'java.lang.Integer', 'Full.', 3],
                ['grails.odd', 'java.lang.String', '', [1, 2]],
                ['grails.plain', 'java.lang.String', '', null]]

        cleanup:
        classLoader?.close()
    }

    @Unroll
    def "the group of #name, among the groups #groups, is #group"() {
        expect:
        command.resolveGroup(name, groups as Set<String>) == group

        where:
        name                            | groups                                       || group
        'grails.views.gsp.encoding'     | ['grails', 'grails.views', 'grails.views.gsp'] || 'grails.views.gsp'
        'grails.views'                  | ['grails', 'grails.views']                   || 'grails.views'
        'grails.codegen.defaultPackage' | ['grails.views']                             || 'grails.codegen'
        'grails.codegen.defaultPackage' | []                                           || 'grails.codegen'
        'grails.codegen.defaultPackage' | null                                         || 'grails.codegen'
        'acme'                          | null                                         || 'acme'
        '.acme'                         | []                                           || '.acme'
    }

    @Unroll
    def "a default of the metadata that is #what is shown as #shown"() {
        expect:
        command.formatDefaultValue(defaultValue) == shown

        where:
        what                    | defaultValue   || shown
        'missing'               | null           || ''
        'a list'                | ['a', 1]       || '["a", "1"]'
        'a list with a null'    | ['a', null]    || '["a", "null"]'
        'an empty map'          | [:]            || '{}'
        'a map'                 | [a: 1, b: 'x'] || '[a:1, b:x]'
        'a number'              | 5              || '5'
        'a boolean'             | false          || 'false'
    }

    @Unroll
    def "the root of #resource is #root"() {
        expect:
        command.resourceRoot(URI.create(resource).toURL(), ConfigReportTool.PLUGIN_DESCRIPTOR_RESOURCE) == root

        where:
        resource                                                          || root
        'jar:file:/libs/acme.jar!/META-INF/grails-plugin.xml'             || 'jar:file:/libs/acme.jar!/'
        'file:/acme/build/classes/groovy/main/META-INF/grails-plugin.xml' || 'file:/acme/build/classes/groovy/main/'
        'file:/acme/plugin.xml'                                           || 'file:/acme/plugin.xml'
    }

    def "loadPropertyMetadata returns properties from classpath JSON metadata"() {
        when:
        ConfigReportTool.MetadataResult metadataResult = command.loadPropertyMetadata()

        then: "metadata is loaded from spring-configuration-metadata.json on the classpath"
        !metadataResult.properties.isEmpty()
        metadataResult.properties.find { ConfigReportTool.ConfigPropertyMetadata property -> property.name == 'grails.codegen.defaultPackage' }

        and: "each entry has the expected fields"
        ConfigReportTool.ConfigPropertyMetadata packageEntry = metadataResult.properties.find { ConfigReportTool.ConfigPropertyMetadata property -> property.name == 'grails.codegen.defaultPackage' }
        packageEntry.name == 'grails.codegen.defaultPackage'
        packageEntry.description != null
        packageEntry.description.length() > 0
        metadataResult.groupDescriptions.get('grails') == 'Core Properties'
    }

    def "loadPropertyMetadata includes the properties of Grails plugins outside the Grails namespaces"() {
        given: "a Grails plugin and a library that both publish metadata outside the Grails namespaces"
        File plugin = classpathRoot('plugin', [
                'META-INF/grails-plugin.xml': '<plugin name="acme"/>',
                'META-INF/spring-configuration-metadata.json': '''{
                    "groups": [{"name": "acme", "description": "Acme"}],
                    "properties": [{"name": "acme.enabled", "type": "java.lang.Boolean", "description": "Whether Acme is enabled.", "defaultValue": true}]
                }'''
        ])
        File library = classpathRoot('library', [
                'META-INF/spring-configuration-metadata.json': '''{
                    "properties": [
                        {"name": "server.port", "type": "java.lang.Integer", "description": "Server HTTP port."},
                        {"name": "grails.library.enabled", "type": "java.lang.Boolean", "description": "Whether the library is enabled."}
                    ]
                }'''
        ])
        URLClassLoader classLoader = new URLClassLoader([plugin.toURI().toURL(), library.toURI().toURL()] as URL[], (ClassLoader) null)

        when:
        ConfigReportTool.MetadataResult metadataResult = command.loadPropertyMetadata(classLoader)
        List<String> names = metadataResult.properties*.name

        then: "the plugin property is included with its group"
        names.contains('acme.enabled')
        metadataResult.properties.find { it.name == 'acme.enabled' }.group == 'acme'
        metadataResult.groupDescriptions.get('acme') == 'Acme'

        and: "the library is still limited to the Grails namespaces"
        names.contains('grails.library.enabled')
        !names.contains('server.port')

        cleanup:
        classLoader?.close()
    }

    def "loadPropertyMetadata includes the resources of a plugin on the classpath as Gradle output directories"() {
        given: "a plugin whose descriptor is in the compiled classes and its metadata in the processed resources"
        File pluginClasses = classpathRoot('plugin/build/classes/groovy/main', [
                'META-INF/grails-plugin.xml': '<plugin name="acme"/>'
        ])
        File pluginResources = classpathRoot('plugin/build/resources/main', [
                'META-INF/spring-configuration-metadata.json': '''{
                    "groups": [{"name": "acme", "description": "Acme"}],
                    "properties": [{"name": "acme.enabled", "type": "java.lang.Boolean", "description": "Whether Acme is enabled.", "defaultValue": true}]
                }'''
        ])

        and: "an application with the same layout that is not a plugin"
        File applicationClasses = classpathRoot('app/build/classes/groovy/main', [:])
        File applicationResources = classpathRoot('app/build/resources/main', [
                'META-INF/spring-configuration-metadata.json': '''{
                    "properties": [{"name": "app.greeting", "type": "java.lang.String", "description": "The greeting."}]
                }'''
        ])
        URL[] urls = [pluginClasses, pluginResources, applicationClasses, applicationResources].collect { it.toURI().toURL() } as URL[]
        URLClassLoader classLoader = new URLClassLoader(urls, (ClassLoader) null)

        when:
        ConfigReportTool.MetadataResult metadataResult = command.loadPropertyMetadata(classLoader)
        List<String> names = metadataResult.properties*.name

        then: "the plugin property is included with its group"
        names.contains('acme.enabled')
        metadataResult.properties.find { it.name == 'acme.enabled' }.group == 'acme'

        and: "the application property is still left out"
        !names.contains('app.greeting')

        cleanup:
        classLoader?.close()
    }

    def "writeReport documents plugin properties in their own section"() {
        given: "the metadata of a plugin outside the Grails namespaces"
        File plugin = classpathRoot('plugin', [
                'META-INF/grails-plugin.xml': '<plugin name="acme"/>',
                'META-INF/spring-configuration-metadata.json': '''{
                    "groups": [{"name": "acme", "description": "Acme"}],
                    "properties": [{"name": "acme.enabled", "type": "java.lang.Boolean", "description": "Whether Acme is enabled.", "defaultValue": true}]
                }'''
        ])
        URLClassLoader classLoader = new URLClassLoader([plugin.toURI().toURL()] as URL[], (ClassLoader) null)
        ConfigReportTool.MetadataResult pluginMetadata = command.loadPropertyMetadata(classLoader)
        ConfigReportTool pluginAwareCommand = Spy(ConfigReportTool) {
            loadPropertyMetadata() >> pluginMetadata
        }
        File reportFile = new File(tempDir, 'config-report.adoc')

        when: "the application sets the plugin property"
        pluginAwareCommand.writeReport(['acme.enabled': 'false'], reportFile)
        String report = reportFile.text

        then: "the property is documented in the section of its group, not under Other Properties"
        report.contains('== Acme')
        report.contains('| `acme.enabled`')
        report.contains('| Whether Acme is enabled.')
        !report.contains('== Other Properties')

        cleanup:
        classLoader?.close()
    }

    private File classpathRoot(String name, Map<String, String> files) {
        File root = new File(tempDir, name)
        files.each { String path, String content ->
            File file = new File(root, path)
            file.parentFile.mkdirs()
            file.text = content
        }
        root
    }

    def "escapeAsciidoc handles null and empty strings"() {
        expect:
        ConfigReportTool.escapeAsciidoc(null) == null
        ConfigReportTool.escapeAsciidoc('') == ''
        ConfigReportTool.escapeAsciidoc('simple') == 'simple'
        ConfigReportTool.escapeAsciidoc('a|b') == 'a\\|b'
    }

    private void setEnvVar(String key, String value) {
        setEnvironmentVariable(key, value)
    }

    private void clearEnvVar(String key) {
        setEnvironmentVariable(key, null)
    }

    private void setEnvironmentVariable(String key, String value) {
        Map<String, String> env = System.getenv()
        Class<?> envClass = env.getClass()
        try {
            java.lang.reflect.Field field = envClass.getDeclaredField('m')
            field.setAccessible(true)
            Map<String, String> writable = (Map<String, String>) field.get(env)
            if (value == null) {
                writable.remove(key)
            }
            else {
                writable.put(key, value)
            }
        }
        catch (NoSuchFieldException ignored) {
            java.lang.reflect.Field field = envClass.getDeclaredField('delegate')
            field.setAccessible(true)
            Map<String, String> writable = (Map<String, String>) field.get(env)
            if (value == null) {
                writable.remove(key)
            }
            else {
                writable.put(key, value)
            }
        }
    }

}
