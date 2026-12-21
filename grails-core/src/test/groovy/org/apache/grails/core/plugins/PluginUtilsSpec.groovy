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
package org.apache.grails.core.plugins

import java.nio.file.Path

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import org.apache.grails.core.testing.support.LogCapture
import org.grails.plugins.DefaultGrailsPlugin

/**
 * Test suite for PluginUtils utility methods
 */
class PluginUtilsSpec extends Specification {

    @TempDir
    Path temp

    @Unroll
    def "isPluginVersionCompatible checks that plugin with grailsVersion=#pluginGrailsVersion is compatible with grails #grailsVersion"() {
        expect:
        PluginUtils.isPluginVersionCompatible(
            '1.0.0',  // pluginVersion
            pluginGrailsVersion,  // pluginSupportedVersion
            grailsVersion,  // grailsVersion
            'test-plugin'  // pluginDescription
        ) == isCompatible

        where:
        grailsVersion | pluginGrailsVersion        || isCompatible
        '1.0'         | '3.3.1 > *'                || false
        '2.5'         | '3.0.1'                    || false
        '3.0.0'       | '3.3.10 > *'               || false
        '3.3.10'      | '4.0.0 > *'                || false
        '4.0.1'       | '3.0.0.BUILD-SNAPSHOT > *' || true
        '4.0.1'       | '4.0.1'                    || true
        '4.0.1'       | '3.0.1'                    || false
        '4.0.1'       | '3.3.1 > *'                || true
        '4.0.1'       | '3.3.10 > *'               || true
        '7.0.0-M2'    | '7.0.0-M1 > *'             || true
        '7.0.0-M1'    | '7.0.0-M2 > *'             || false
        '7.0.0-RC1'   | '7.0.0-M1 > *'             || true
        '7.0.0-M1'    | '7.0.0-RC1 > *'            || false
        '7.0.0'       | '7.0.0-RC1 > *'            || true
        '7.0.0-RC1'   | '7.0.0 > *'                || false
        '7.0.0-SNAPSHOT' | '7.0.0-SNAPSHOT > *'    || true
        '7.0.5-M1'    | '7.0.3 > *'                || true
        '7.0.0-M1'    | '7.0.0-M1'                 || true
        '7.0.0-M2'    | '7.0.0-M1'                 || false
        // different numbers: the numbers decide
        '9.0.1-SNAPSHOT' | '9.0.0 > *'             || true
        '8.1.2'       | '9.0.0 > *'                || false
        // the same numbers, both published: the stability decides
        '9.0.0'       | '9.0.0-RC1 > *'            || true
        '9.0.0-RC1'   | '9.0.0-M2 > *'             || true
        '9.0.0-RC1'   | '9.0.0 > *'                || false
        // the same numbers, a snapshot and a published version: unknown, taken as compatible
        '9.0.0-SNAPSHOT' | '9.0.0-RC1 > *'         || true
        '9.0.0-SNAPSHOT' | '9.0.0 > *'             || true
        '9.0.0-RC1'   | '9.0.0-SNAPSHOT > *'       || true
        '9.0.0-M1'    | '9.0.0-SNAPSHOT > *'       || true
        '9.0.0-SNAPSHOT' | '9.0.0'                 || true
        '9.0.0'       | '9.0.0-SNAPSHOT'           || true
        // equal versions
        '9.0.0-SNAPSHOT' | '9.0.0-SNAPSHOT'        || true
        '9.0.0-RC1'   | '9.0.0-RC1'                || true
        // the forms the Grails wrapper has always read, without a hyphen or with a trailing one, are Grails versions
        '9.0.0RC1'    | '9.0.0 > *'                || false
        '9.0.0RC1'    | '9.0.0-RC1'                || true
        '9.0.0M1'     | '9.0.0-RC1 > *'            || false
        '9.0.0SNAPSHOT' | '9.0.0 > *'              || true
        '9.0.0-'      | '9.0.0'                    || true
        // the qualifier may follow a dot, and BUILD-SNAPSHOT is a snapshot
        '9.0.0.RC1'   | '9.0.0 > *'                || false
        '9.0.0.RC1'   | '9.0.0-RC1'                || true
        '9.0.0'       | '9.0.0.BUILD-SNAPSHOT > *' || true
        '9.0.0'       | '7.0.0.SNAPSHOT > *'       || true
        // a version that is not a Grails version is logged as an error and incompatible
        '9.0'         | '9.0.0'                    || false
        '9.0'         | '8.0 > *'                  || false
    }

    @Unroll
    def "an application Grails version of '#grailsVersion', which is not a Grails version, is logged as an error and incompatible with grailsVersion '#pluginGrailsVersion'"() {
        given:
        LogCapture logCapture = new LogCapture(PluginUtils)

        when:
        boolean compatible = PluginUtils.isPluginVersionCompatible('1.0.0', pluginGrailsVersion, grailsVersion, 'test-plugin')

        then:
        !compatible

        and:
        List<ILoggingEvent> errors = logCapture.events.findAll { ILoggingEvent event -> event.level == Level.ERROR }
        errors*.formattedMessage == ["Plugin [test-plugin:1.0.0]: the application Grails version [${grailsVersion}] is not a Grails version, unable to determine compatibility." as String]
        logCapture.events.every { ILoggingEvent event -> event.level == Level.ERROR }

        cleanup:
        logCapture?.close()

        where:
        grailsVersion | pluginGrailsVersion
        '1.0'         | '3.3.1 > *'
        '2.5'         | '3.0.1'
        '9.0'         | '9.0.0'
        '9.0.0.Final' | '9.0.0 > *'
        'Unknown'     | '7.0.0 > *'
    }

    @Unroll
    def "a grailsVersion of '#pluginGrailsVersion', which is not 'A > *' or 'A', is logged as an error and incompatible with grails #grailsVersion"() {
        given:
        LogCapture logCapture = new LogCapture(PluginUtils)

        when:
        boolean compatible = PluginUtils.isPluginVersionCompatible('1.0.0', pluginGrailsVersion, grailsVersion, 'test-plugin')

        then:
        !compatible

        and:
        List<ILoggingEvent> errors = logCapture.events.findAll { ILoggingEvent event -> event.level == Level.ERROR }
        errors*.formattedMessage == ["Plugin [test-plugin:1.0.0] grailsVersion [${pluginGrailsVersion}] not formatted as expected, unable to determine compatibility. A plugin declares 'A > *' for Grails version A or later, or 'A' for exactly Grails version A." as String]

        cleanup:
        logCapture?.close()

        where:
        grailsVersion    | pluginGrailsVersion
        // an upper bound
        '9.0.0'          | '9.0.1 > 9.0.2'
        '9.0.1'          | '9.0.1 > 9.0.2'
        '9.0.2'          | '9.0.1 > 9.0.2'
        '9.0.3RC1'       | '9.0.1 > 9.0.2'
        '9.0.3-RC1'      | '9.0.1 > 9.0.2'
        '9.0.3'          | '9.0.1 > 9.0.2'
        '9.0.0-SNAPSHOT' | '8.0.0 > 9.0.0-RC1'
        '9.0.0'          | '8.0.0 > 9.0.0-RC1'
        '9.0.1-SNAPSHOT' | '8.0.0 > 9.0.0-RC1'
        // a wildcard lower bound
        '9.0.0'          | '* > 9.0.0'
        '9.0.0'          | '*'
        // more than one bound
        '9.0.1'          | '9.0.0 > 9.0.1 > *'
        // an empty bound
        '9.0.0'          | '9.0.0 >'
        '9.0.0'          | ' > *'
        '9.0.0'          | ''
        // a version that is not a Grails version
        '9.0.0'          | '3.0 > *'
        '9.0.0'          | '8.0 > *'
        '9.0.0'          | '9.0.0.Final > *'
        '9.0.0'          | '9.0'
        '9.0'            | '8.0 > *'
    }

    @Unroll
    def "a snapshot and a published version that cannot be told apart are compatible, logged once, for grailsVersion '#pluginGrailsVersion' and grails #grailsVersion"() {
        given:
        LogCapture logCapture = new LogCapture(PluginUtils)

        when:
        boolean compatible = PluginUtils.isPluginVersionCompatible('1.0.0', pluginGrailsVersion, grailsVersion, 'test-plugin')

        then:
        compatible

        and:
        logCapture.events.findAll { ILoggingEvent event -> event.formattedMessage.contains('cannot be told apart') }.size() == 1
        logCapture.events.every { ILoggingEvent event -> event.level == Level.DEBUG }

        cleanup:
        logCapture?.close()

        where:
        grailsVersion    | pluginGrailsVersion
        '9.0.0-SNAPSHOT' | '9.0.0 > *'
        '9.0.0-RC1'      | '9.0.0-SNAPSHOT > *'
        '9.0.0-SNAPSHOT' | '9.0.0'
        '9.0.0'          | '9.0.0-SNAPSHOT'
    }

    def "isPluginVersionCompatible handles null grailsVersion"() {
        when:
        def compatible = PluginUtils.isPluginVersionCompatible(
            '1.0.0',
            '3.3.10 > *',
            null,  // grailsVersion is null
            'test-plugin'
        )

        then:
        compatible
    }

    def "isPluginVersionCompatible handles null pluginSupportedVersion"() {
        when:
        def compatible = PluginUtils.isPluginVersionCompatible(
            '1.0.0',
            null,  // pluginSupportedVersion is null
            '4.0.1',
            'test-plugin'
        )

        then:
        compatible
    }

    def "isPluginVersionCompatible handles @ in pluginSupportedVersion"() {
        when:
        def compatible = PluginUtils.isPluginVersionCompatible(
            '1.0.0',
            '4.0.0@', // contains @
            '3.0.0',
            'test-plugin'
        )

        then:
        compatible
    }

    // Tests for extractPluginMetadata method
    
    def "extractPluginMetadata extracts loadAfter, loadBefore, and dependsOn"() {
        when:
        def metadata = PluginUtils.extractPluginMetadata(PluginWithAllOrderingGrailsPlugin)

        then:
        metadata
        metadata.name == 'pluginWithAllOrdering'
        metadata.loadAfterNames == ['alpha', 'beta'] as String[]
        metadata.loadBeforeNames == ['gamma'] as String[]
        metadata.dependsOnNames == ['delta'] as String[]
    }

    def "extractPluginMetadata returns empty arrays for plugin with no ordering declarations"() {
        when:
        def metadata = PluginUtils.extractPluginMetadata(UtilsTestSimpleGrailsPlugin)

        then:
        metadata
        metadata.name == 'utilsTestSimple'
        metadata.loadAfterNames.length == 0
        metadata.loadBeforeNames.length == 0
        metadata.dependsOnNames.length == 0
    }

    def "extractPluginMetadata returns null for class not ending in GrailsPlugin"() {
        expect:
        PluginUtils.extractPluginMetadata(String) == null
    }

    def "extractPluginMetadata returns null for null input"() {
        expect:
        PluginUtils.extractPluginMetadata(null) == null
    }

    def "extractPluginMetadata handles plugin that throws on instantiation"() {
        when:
        PluginUtils.extractPluginMetadata(FailingConstructorUtilsGrailsPlugin)

        then: 'throws IllegalStateException when plugin cannot be instantiated'
        thrown(IllegalStateException)
    }

    def "extractPluginMetadata extracts multiple dependsOn names"() {
        when:
        def metadata = PluginUtils.extractPluginMetadata(PluginWithMultipleDepsGrailsPlugin)

        then:
        metadata
        metadata.name == 'pluginWithMultipleDeps'
        metadata.dependsOnNames as Set == ['core', 'i18n'] as Set
    }

    def "readPluginConfiguration returns null when no plugin.yml or plugin.groovy exists"() {
        when:
        def resource = PluginUtils.readPluginConfiguration(UtilsTestSimpleGrailsPlugin)

        then: 'no config file exists for this test fixture class'
        !resource
    }

    def "getConfigurationResource returns resource that does not exist for non-existent path"() {
        when: 'a resource is requested for a non-existent path'
        def resource = PluginUtils.getConfigurationResource(
                UtilsTestSimpleGrailsPlugin,
                '/nonexistent.yml'
        )

        then: 'resource is returned'
        resource

        and: 'resource does not exist'
        !resource.exists()
    }

    def "getGeneratedConfigurationPath names the copy after the plugin class"() {
        expect:
        PluginUtils.getGeneratedConfigurationPath('com.example.FooGrailsPlugin', 'plugin.yml') ==
                'META-INF/grails/plugin-configuration/com.example.FooGrailsPlugin/plugin.yml'
    }

    @Unroll
    def "readPluginConfiguration prefers the generated copy of a #fileName to the one beside the plugin"(String fileName) {
        given: 'a plugin with its configuration at its root, and a copy the build generated'
        Path root = temp.resolve('plugin')
        PluginClassFixtures.compilePlugin(root, 'fixture.copy.CopiedGrailsPlugin')
        PluginClassFixtures.write(root, fileName, 'beside: the plugin')
        PluginClassFixtures.write(root,
                PluginUtils.getGeneratedConfigurationPath('fixture.copy.CopiedGrailsPlugin', fileName), 'copied: by the build')
        URLClassLoader loader = PluginClassFixtures.loaderOver(root)

        when:
        def resource = PluginUtils.readPluginConfiguration(loader.loadClass('fixture.copy.CopiedGrailsPlugin'))

        then: 'it keeps its name, which is how its format is chosen'
        resource.filename == fileName
        resource.inputStream.text == 'copied: by the build'

        cleanup:
        loader?.close()

        where:
        fileName << ['plugin.yml', 'plugin.groovy']
    }

    def "readPluginConfiguration finds each plugin's own configuration where every class is at one root"() {
        given: 'two plugins at one root, as every class is in a native image, each with only a copy of its configuration'
        Path root = temp.resolve('image')
        PluginClassFixtures.compilePlugin(root, 'fixture.alpha.AlphaGrailsPlugin')
        PluginClassFixtures.compilePlugin(root, 'fixture.beta.BetaGrailsPlugin')
        PluginClassFixtures.write(root,
                PluginUtils.getGeneratedConfigurationPath('fixture.alpha.AlphaGrailsPlugin', 'plugin.yml'), 'alpha: one')
        PluginClassFixtures.write(root,
                PluginUtils.getGeneratedConfigurationPath('fixture.beta.BetaGrailsPlugin', 'plugin.yml'), 'beta: two')
        URLClassLoader loader = PluginClassFixtures.loaderOver(root)

        expect:
        PluginUtils.readPluginConfiguration(loader.loadClass('fixture.alpha.AlphaGrailsPlugin')).inputStream.text == 'alpha: one'
        PluginUtils.readPluginConfiguration(loader.loadClass('fixture.beta.BetaGrailsPlugin')).inputStream.text == 'beta: two'

        cleanup:
        loader?.close()
    }

    // Tests for additional public methods

    @Unroll
    def "normalizePluginName converts name #input"(String input, String output) {
        expect:
        PluginUtils.normalizePluginName(input) == output

        where:
        input || output
        'my-plugin-name' || 'myPluginName'
        'simple'         || 'simple'
        'alreadyCamel'   || 'alreadyCamel'
    }

    @Unroll
    def "getLogicalPluginNameFromClassName extracts plugin name from class name #input"(String input, String output) {
        expect:
        PluginUtils.getLogicalPluginNameFromClassName(input) == output

        where:
        input                  || output
        'MyPluginGrailsPlugin' || 'myPlugin'
        'CoreGrailsPlugin'     || 'core'
        'SimpleGrailsPlugin'   || 'simple'
    }

    @Unroll
    def "isGrailsPluginClassNamedCorrectly validates plugin naming correctly for #clazz"(Class<?> clazz, boolean isValidPluginClassName) {
        expect:
        PluginUtils.isGrailsPluginClassNamedCorrectly(clazz) == isValidPluginClassName

        where:
        clazz                             || isValidPluginClassName
        PluginWithAllOrderingGrailsPlugin || true
        UtilsTestSimpleGrailsPlugin       || true
        String                            || false
        null                              || false

    }

    @Unroll
    def "isGrailsPluginLoadable returns #isLoadable for #clazz"(Class<?> clazz, boolean isLoadable) {
        expect:
        PluginUtils.isGrailsPluginLoadable(clazz) == isLoadable

        where:
        clazz                             || isLoadable
        PluginWithAllOrderingGrailsPlugin || true
        DefaultGrailsPlugin               || false // DefaultGrailsPlugin is not loadable since it's not a plugin class
        String                            || true // Method returns true for String since it's not abstract and not DefaultGrailsPlugin.class
        null                              || false
    }

    def "supportsValueInIncludeExcludeMap returns true for empty map"() {
        expect:
        PluginUtils.supportsValueInIncludeExcludeMap([:], 'anything')
    }

    def "supportsValueInIncludeExcludeMap checks includes/excludes"() {
        when:
        def mapWithIncludes = ['includes': ['dev', 'test'] as Set]

        then:
        PluginUtils.supportsValueInIncludeExcludeMap(mapWithIncludes, 'dev')
        !PluginUtils.supportsValueInIncludeExcludeMap(mapWithIncludes, 'prod')
    }

    def "supportsValueInIncludeExcludeMap checks excludes"() {
        when:
        def mapWithExcludes = ['excludes': ['prod'] as Set]

        then:
        PluginUtils.supportsValueInIncludeExcludeMap(mapWithExcludes, 'dev')
        !PluginUtils.supportsValueInIncludeExcludeMap(mapWithExcludes, 'prod')
    }

    def "scanPluginDescriptors returns empty list when no descriptors found"() {
        when:
        def classNames = PluginUtils.scanPluginDescriptors(
                new URLClassLoader([] as URL[], (ClassLoader) null)
        )

        then:
        classNames.empty
    }

    def "scanPluginDescriptorResources returns empty list when no descriptors found"() {
        when:
        def descriptors = PluginUtils.scanPluginDescriptorResources(
                new URLClassLoader([] as URL[], (ClassLoader) null)
        )

        then:
        descriptors.empty
    }

    @Unroll
    def "getLogicalPluginName derives plugin name #expectedName from plugin class #clazz"(Class<?> clazz, String expectedName) {
        expect:
        PluginUtils.getLogicalPluginName(clazz) == expectedName

        where:
        clazz                              || expectedName
        PluginWithAllOrderingGrailsPlugin  || 'pluginWithAllOrdering'
        UtilsTestSimpleGrailsPlugin        || 'utilsTestSimple'
        PluginWithMultipleDepsGrailsPlugin || 'pluginWithMultipleDeps'
    }

    def "evaluateIncludeExcludeProperty parses include/exclude map structure"() {
        given:
        def plugin = new GroovyObject() {
            def environments = [
                'includes': ['dev', 'test'],
                'excludes': ['prod']
            ]
        }

        when:
        def result = PluginUtils.evaluateIncludeExcludeProperty(
            plugin,
            'environments',
            { obj -> obj }  // identity converter
        )

        then:
        result.containsKey('includes')
        result.containsKey('excludes')
        result['includes'] == ['dev', 'test'] as Set
        result['excludes'] == ['prod'] as Set
    }

    def "evaluateIncludeExcludeProperty handles string values"() {
        given:
        def plugin = new GroovyObject() {
            def scope = 'development'
        }

        when:
        def result = PluginUtils.evaluateIncludeExcludeProperty(
            plugin,
            'scope',
            { obj -> obj }  // identity converter
        )

        then:
        result.containsKey('includes')
        result['includes'] == ['development'] as Set
    }

    def "evaluateIncludeExcludeProperty handles list values"() {
        given:
        def plugin = new GroovyObject() {
            def scopes = ['dev', 'test']
        }

        when:
        def result = PluginUtils.evaluateIncludeExcludeProperty(
            plugin,
            'scopes',
            { obj -> obj }  // identity converter
        )

        then:
        result.containsKey('includes')
        result['includes'] == ['dev', 'test'] as Set
    }
}

// Test fixture plugin classes for GrailsPluginUtilsSpec

class UtilsTestSimpleGrailsPlugin {
    def version = '1.0'
}

class PluginWithAllOrderingGrailsPlugin {
    def version = '1.0'
    def loadAfter = ['alpha', 'beta']
    def loadBefore = ['gamma']
    def dependsOn = [delta: '1.0']
}

class FailingConstructorUtilsGrailsPlugin {
    def version = '1.0'

    FailingConstructorUtilsGrailsPlugin() {
        throw new RuntimeException('Intentional failure for testing')
    }
}

class PluginWithMultipleDepsGrailsPlugin {
    def version = '1.0'
    def dependsOn = [core: '1.0', i18n: '1.0']
}
