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

import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry

import spock.lang.Specification
import spock.lang.TempDir

import grails.plugins.exceptions.PluginException
import grails.util.Environment

import static org.apache.grails.core.plugins.PluginClassFixtures.compile
import static org.apache.grails.core.plugins.PluginClassFixtures.write

class PluginVerificationSpec extends Specification {

    static final List<String> ENVIRONMENTS = ['development', 'test', 'production']

    @TempDir
    Path root

    URLClassLoader loader

    void cleanup() {
        loader?.close()
    }

    private void plugin(String name, String attributes = '', String extraAnnotations = '') {
        String className = "${name.capitalize()}VerifiedGrailsPlugin"
        compile(root, "${className}.groovy", """
            package verified
            ${extraAnnotations}
            @grails.plugins.metadata.GrailsPluginDescriptor(name = '${name}'${attributes ? ', ' + attributes : ''})
            class ${className} extends grails.plugins.Plugin { }
        """)
    }

    /** The fixture's class path, whose own resources come first, as an application's do on its class path. */
    private ClassLoader classPath() {
        loader = new URLClassLoader([root.toUri().toURL()] as URL[], PluginClassFixtures.classLoader) {
            @Override
            URL getResource(String name) {
                findResource(name) ?: super.getResource(name)
            }
        }
    }

    void 'returns the plugin order the application starts with in each environment'() {
        given: 'a plugin that comes after another, and one that only development loads'
        plugin('first')
        plugin('second', "after = ['first']")
        plugin('devOnly', '', "@grails.compiler.beans.ConditionalOnGrailsEnv('development')")

        when:
        Map<String, List<String>> orders = PluginVerification.verify(classPath(), ENVIRONMENTS)

        then:
        orders.keySet().toList() == ENVIRONMENTS
        orders.values().every { it.indexOf('first') < it.indexOf('second') && it.indexOf('core') < it.indexOf('first') }
        orders.development.contains('devOnly')
        !orders.test.contains('devOnly')
        !orders.production.contains('devOnly')
    }

    void 'fails once, naming every environment, on a dependency no environment meets'() {
        given:
        plugin('needy', "dependsOn = ['absentDependency']")

        when:
        PluginVerification.verify(classPath(), ENVIRONMENTS)

        then:
        PluginException e = thrown()
        e.message.startsWith('In the development, test, production environments: ')
        e.message.contains('Grails plug-in [needy]')
        e.message.contains('dependency [absentDependency] with required version [*] is missing')
        e.message.count('Grails plug-in [needy]') == 1
        e.message.contains('name it in after instead of dependsOn')
    }

    void 'names only the environment whose plugins stop the application'() {
        given: 'a dependency that only development loads'
        plugin('devTools', '', "@grails.compiler.beans.ConditionalOnGrailsEnv('development')")
        plugin('needsDevTools', "dependsOn = ['devTools']")

        when:
        PluginVerification.verify(classPath(), ENVIRONMENTS)

        then: 'each environment is named with its own reason'
        PluginException e = thrown()
        e.message.startsWith('In the test environment: ')
        e.message.contains('dependency [devTools] was disabled by its @Conditional annotations')
        e.message.contains('In the production environment: ')
        !e.message.contains('In the development')
    }

    void 'leaves out the plugins the application configuration excludes, in the environments it excludes them'() {
        given: 'a plugin whose dependency is missing, which production excludes'
        plugin('needy', "dependsOn = ['absentDependency']")
        write(root, 'application.yml', '''
            environments:
                production:
                    grails:
                        plugin:
                            excludes: needy
        '''.stripIndent())

        when:
        PluginVerification.verify(classPath(), ENVIRONMENTS)

        then: 'production starts, and the others report the missing dependency'
        PluginException e = thrown()
        e.message.startsWith('In the development, test environments: ')
        e.message.contains('[absentDependency]')

        when: 'every environment excludes it, in application.groovy'
        Files.delete(root.resolve('application.yml'))
        write(root, 'application.groovy', "grails.plugin.excludes = ['needy']\n")
        loader.close()
        Map<String, List<String>> orders = PluginVerification.verify(classPath(), ENVIRONMENTS)

        then:
        orders.values().every { !it.contains('needy') }
    }

    void 'reads application.properties and environment-specific configuration files for @ConditionalOnProperty and excludes'() {
        given: 'a plugin gated by a property set in application.properties and another gated by a profile-specific yml'
        compile(root, 'PropsGatedVerifiedGrailsPlugin.groovy', '''
            package verified
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'propsGated')
            @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = 'feature.props.enabled', havingValue = 'true')
            class PropsGatedVerifiedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        compile(root, 'ProdOnlyProfileVerifiedGrailsPlugin.groovy', '''
            package verified
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'prodProfile')
            @org.springframework.context.annotation.Profile('production')
            class ProdOnlyProfileVerifiedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        write(root, 'application.properties', 'feature.props.enabled=true\n')
        write(root, 'application-test.properties', 'feature.props.enabled=false\n')

        when:
        Map<String, List<String>> orders = PluginVerification.verify(classPath(), ENVIRONMENTS)

        then: 'application.properties enables propsGated, application-test.properties disables it in test, and @Profile matches active environment'
        orders.development.contains('propsGated')
        !orders.test.contains('propsGated')
        orders.production.contains('propsGated')
        orders.production.contains('prodProfile')
        !orders.development.contains('prodProfile')
        !orders.test.contains('prodProfile')
    }

    void 'resolves additional profiles from application configuration and catches startup failures in profile-gated plugins'() {
        given: 'application.properties activates profile extra and application-extra.properties sets custom.enabled=true'
        compile(root, 'ExtraProfileVerifiedGrailsPlugin.groovy', '''
            package verified
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'extraProfile')
            @org.springframework.context.annotation.Profile('extra')
            class ExtraProfileVerifiedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        compile(root, 'ExtraPropVerifiedGrailsPlugin.groovy', '''
            package verified
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'extraProp')
            @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = 'custom.enabled', havingValue = 'true')
            class ExtraPropVerifiedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        write(root, 'application.properties', 'spring.profiles.active=extra\n')
        write(root, 'application-extra.properties', 'custom.enabled=true\n')

        when:
        Map<String, List<String>> orders = PluginVerification.verify(classPath(), ['production'])

        then: 'both production and extra profiles are active, enabling both the @Profile and @ConditionalOnProperty plugins'
        orders.production.contains('extraProfile')
        orders.production.contains('extraProp')

        when: 'the profile-gated plugin declares an unmet dependency that fails real startup'
        compile(root, 'ExtraProfileVerifiedGrailsPlugin.groovy', '''
            package verified
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'extraProfile', dependsOn = ['missing'])
            @org.springframework.context.annotation.Profile('extra')
            class ExtraProfileVerifiedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        loader.close()
        PluginVerification.verify(classPath(), ['production'])

        then: 'the verifier catches the startup failure rather than silently omitting the profile-gated plugin'
        PluginException e = thrown()
        e.message.startsWith('In the production environment: ')
        e.message.contains('[extraProfile]')
        e.message.contains('[missing]')
    }

    void 'resolves YAML profile lists, spring.profiles.include, and spring.profiles.group with Spring Boot precedence'() {
        given:
        compile(root, 'GroupedProfileVerifiedGrailsPlugin.groovy', '''
            package verified
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'groupedProfile')
            @org.springframework.context.annotation.Profile('grouped')
            class GroupedProfileVerifiedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        compile(root, 'IncludedProfilePropVerifiedGrailsPlugin.groovy', '''
            package verified
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'includedProp')
            @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = 'included.flag', havingValue = 'true')
            class IncludedProfilePropVerifiedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        compile(root, 'ActiveOverridesIncludeVerifiedGrailsPlugin.groovy', '''
            package verified
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'activeWins')
            @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = 'active.winner', havingValue = 'extra')
            class ActiveOverridesIncludeVerifiedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        compile(root, 'ProdOverridesAllVerifiedGrailsPlugin.groovy', '''
            package verified
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'prodWins')
            @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = 'override.winner', havingValue = 'production')
            class ProdOverridesAllVerifiedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        compile(root, 'IncludeLostVerifiedGrailsPlugin.groovy', '''
            package verified
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'includeLost')
            @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = 'override.winner', havingValue = 'included')
            class IncludeLostVerifiedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        write(root, 'application.yml', '''
            spring:
                profiles:
                    include:
                        - included
                    active:
                        - extra
                    group:
                        extra:
                            - grouped
                        grouped:
                            - extra
        '''.stripIndent())
        write(root, 'application-included.properties', '''
            included.flag=true
            active.winner=included
            override.winner=included
        '''.stripIndent())
        write(root, 'application-extra.properties', '''
            active.winner=extra
            override.winner=extra
        '''.stripIndent())
        write(root, 'application-production.properties', 'override.winner=production\n')

        when:
        Map<String, List<String>> orders = PluginVerification.verify(classPath(), ['production'])

        then: 'all profiles activate, cycles in groups terminate, active overrides include, and production overrides both'
        orders.production.contains('groupedProfile')
        orders.production.contains('includedProp')
        orders.production.contains('activeWins')
        orders.production.contains('prodWins')
        !orders.production.contains('includeLost')
    }

    void 'rejects Spring Boot profile configuration properties declared inside profile-specific files'() {
        given:
        write(root, 'application.yml', '''
            spring:
                profiles:
                    active:
                        - extra
        '''.stripIndent())
        write(root, 'application-extra.yml', '''
            spring:
                profiles:
                    include:
                        - nested
        '''.stripIndent())

        when:
        PluginVerification.verify(classPath(), ['production'])

        then:
        PluginException includeError = thrown()
        includeError.message.contains('spring.profiles.include')
        includeError.message.contains('application-extra.yml')

        when:
        Files.delete(root.resolve('application-extra.yml'))
        write(root, 'application-extra.properties', 'spring.profiles.active=nested\n')
        loader.close()
        PluginVerification.verify(classPath(), ['production'])

        then:
        PluginException activeError = thrown()
        activeError.message.contains('spring.profiles.active')
        activeError.message.contains('application-extra.properties')

        when:
        write(root, 'application-extra.properties', 'spring.profiles.default=fallback\n')
        loader.close()
        PluginVerification.verify(classPath(), ['production'])

        then:
        PluginException defaultError = thrown()
        defaultError.message.contains('spring.profiles.default')
        defaultError.message.contains('application-extra.properties')

        when:
        Files.delete(root.resolve('application-extra.properties'))
        write(root, 'application-extra.yml', '''
            spring:
                profiles:
                    group:
                        extra:
                            - grouped
        '''.stripIndent())
        loader.close()
        PluginVerification.verify(classPath(), ['production'])

        then:
        PluginException groupError = thrown()
        groupError.message.contains('spring.profiles.group.extra')
        groupError.message.contains('application-extra.yml')

        when:
        Files.delete(root.resolve('application-extra.yml'))
        write(root, 'application-extra.properties', 'spring.profiles.group[extra][0]=grouped\n')
        loader.close()
        PluginVerification.verify(classPath(), ['production'])

        then:
        PluginException bracketGroupError = thrown()
        bracketGroupError.message.contains('spring.profiles.group[extra][0]')
        bracketGroupError.message.contains('application-extra.properties')
    }

    void 'verification isolates consecutive custom environments and restores the caller even after failure'() {
        given:
        String previous = System.getProperty(Environment.KEY)
        String custom = Environment.CUSTOM.name
        System.setProperty(Environment.KEY, 'sandbox')
        Environment.reset()
        assert Environment.current.name == 'sandbox'
        plugin('previewOnly', '', "@grails.compiler.beans.ConditionalOnGrailsEnv('preview')")
        plugin('broken', "dependsOn = ['missing']", "@grails.compiler.beans.ConditionalOnGrailsEnv('staging')")
        ClassLoader path = classPath()

        when:
        def orders = PluginVerification.verify(path, ['preview', 'qa'])

        then:
        orders.preview.contains('previewOnly')
        !orders.qa.contains('previewOnly')
        Environment.current.name == 'sandbox'

        when:
        PluginVerification.verify(path, ['qa', 'staging'])

        then:
        PluginException failure = thrown()
        failure.message.startsWith('In the staging environment: ')
        Environment.current.name == 'sandbox'
        System.getProperty(Environment.KEY) == 'sandbox'

        cleanup:
        if (previous == null) {
            System.clearProperty(Environment.KEY)
        } else {
            System.setProperty(Environment.KEY, previous)
        }
        Environment.reset()
        Environment.CUSTOM.name = custom
    }

    void 'fails on a circular plugin order'() {
        given:
        plugin('chicken', "after = ['egg']")
        plugin('egg', "after = ['chicken']")

        when:
        PluginVerification.verify(classPath(), ['production'])

        then:
        PluginException e = thrown()
        e.message.startsWith('In the production environment: ')
        e.message.contains('chicken')
        e.message.contains('egg')
    }

    void 'fails on a plugin built for an earlier Grails'() {
        given:
        File jar = root.resolve('old-plugin-1.0.jar').toFile()
        new JarOutputStream(new FileOutputStream(jar)).withCloseable { out ->
            out.putNextEntry(new ZipEntry('META-INF/grails-plugin.xml'))
            out << '<plugin name="old"/>'.getBytes('UTF-8')
            out.closeEntry()
        }
        loader = new URLClassLoader([root.toUri().toURL(), jar.toURI().toURL()] as URL[], PluginClassFixtures.classLoader)

        when:
        PluginVerification.verify(loader, ['production'])

        then:
        PluginException e = thrown()
        e.message.contains('built for an earlier Grails')
        e.message.contains('old-plugin-1.0.jar')
    }

    void 'leaves the environment and class loader of the thread as they were'() {
        given:
        plugin('plain')
        String environment = System.getProperty(Environment.KEY)
        ClassLoader contextLoader = Thread.currentThread().contextClassLoader

        when:
        PluginVerification.verify(classPath(), ENVIRONMENTS)

        then:
        System.getProperty(Environment.KEY) == environment
        Thread.currentThread().contextClassLoader.is(contextLoader)
    }

    void 'writes the order of each environment to the report, or why the plugins stop the application'() {
        given:
        Path report = root.resolve('report.txt')
        Path failure = root.resolve('failure.txt')
        plugin('first')
        ClassLoader contextLoader = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = classPath()

        when:
        runMain(report, failure)

        then:
        Files.readAllLines(report)*.replaceAll(':.*', '') == ENVIRONMENTS
        Files.readString(report).contains('first')
        !Files.exists(failure)

        when:
        plugin('needy', "dependsOn = ['absentDependency']")
        loader.close()
        Thread.currentThread().contextClassLoader = classPath()
        runMain(report, failure)

        then:
        Files.readString(failure).contains('dependency [absentDependency] with required version [*] is missing')
        Files.readString(failure).startsWith('In the development, test, production environments: ')

        cleanup:
        Thread.currentThread().contextClassLoader = contextLoader
    }

    private static void runMain(Path report, Path failure) {
        PluginVerification.main([report.toString(), failure.toString()] + ENVIRONMENTS as String[])
    }
}
