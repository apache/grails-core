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
package org.apache.grails.core.aot

import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.springframework.aot.hint.MemberCategory
import org.springframework.aot.hint.RuntimeHints
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates
import org.springframework.aot.hint.TypeReference
import spock.lang.Specification
import spock.lang.TempDir

import org.apache.grails.core.plugins.PluginClassFixtures

/**
 * Covers the closures of the framework and of the plugins being found while the hints are written, rather than named one by
 * one. Groovy reads {@code doCall}'s parameter types to choose an overload, so a closure missing
 * from an image fails where it is used rather than at start-up.
 */
class GrailsClosureRuntimeHintsSpec extends Specification {

    RuntimeHints hints = new RuntimeHints()

    @TempDir
    Path directory

    private List<String> registeredTypes() {
        hints.reflection().typeHints().collect { it.type.name }
    }

    /** Compiles the sources into {@code root}, beside a descriptor naming the plugin unless there is none. */
    private static Path compile(Path root, String pluginClass, String... sources) {
        Files.createDirectories(root)
        def unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: root.toFile()))
        sources.eachWithIndex { String source, int index -> unit.addSource("Source${index}.groovy", source) }
        unit.compile()
        if (pluginClass) {
            PluginClassFixtures.write(root, 'META-INF/grails-plugin.xml',
                    "<plugin name='example'><type>${pluginClass}</type></plugin>")
        }
        root
    }

    /** Packages a classes directory as a JAR, as a plugin is published. */
    private static Path jar(Path classes, Path jar) {
        new JarOutputStream(Files.newOutputStream(jar)).withCloseable { JarOutputStream output ->
            classes.toFile().eachFileRecurse { File file ->
                if (file.file) {
                    output.putNextEntry(new JarEntry(classes.relativize(file.toPath()).toString().replace(File.separator, '/')))
                    output.write(file.bytes)
                    output.closeEntry()
                }
            }
        }
        jar
    }

    /** Adds entries to a JAR rather than to the directory it is made from, where not every name can be a file's. */
    private static Path with(Path jar, Map<String, byte[]> entries) {
        Path complete = jar.resolveSibling("complete ${jar.fileName}")
        new JarFile(jar.toFile()).withCloseable { JarFile original ->
            new JarOutputStream(Files.newOutputStream(complete)).withCloseable { JarOutputStream output ->
                (entries + original.entries().toList().collectEntries { [(it.name): original.getInputStream(it).bytes] }).each { String name, byte[] content ->
                    output.putNextEntry(new JarEntry(name))
                    output.write(content)
                    output.closeEntry()
                }
            }
        }
        complete
    }

    private static final String PLUGIN = '''
        package com.acme.thumbnails
        class ThumbnailsGrailsPlugin { def version = '1.0' }
    '''

    /** An ordinary class of the plugin, statically compiled, one of its closures written inside another. */
    private static final String FORMATS = '''
        package com.acme.images
        @groovy.transform.CompileStatic
        class ImageFormats {
            static List<String> check(List<String> names) {
                List<String> checked = []
                names.each { String name -> name.split(',').each { String part -> checked << part } }
                checked
            }
        }
    '''

    void 'the framework closures on the classpath are registered'() {
        when:
            new GrailsClosureRuntimeHints().registerHints(hints, getClass().classLoader)

        then: 'this module alone ships plenty, so a scan that found nothing would be broken'
            registeredTypes().count { it.contains('_closure') } > 0
    }

    void 'a registered closure can have its parameter types read'() {
        given:
            new GrailsClosureRuntimeHints().registerHints(hints, getClass().classLoader)

        when:
            def closure = registeredTypes().find { it.contains('_closure') }
            def hint = hints.reflection().getTypeHint(TypeReference.of(closure))

        then: 'that is the access Groovy needs to select an overload'
            hint.memberCategories.contains(MemberCategory.INVOKE_DECLARED_METHODS)
    }

    void 'a closure in any of the packages of the framework is registered'() {
        when:
            new GrailsClosureRuntimeHints().registerHints(hints, PluginClassFixtures.loaderOver(
                    compile(directory.resolve('framework'), null, "package ${packageName}\nclass Fixture { def run = { 1 } }")))

        then: 'the module it is in does not have to be a plugin'
            registeredTypes().contains(packageName + '.Fixture$_closure1')

        where:
            packageName << ['grails.example', 'org.grails.example', 'org.apache.grails.example']
    }

    void 'the closures of a plugin outside the packages of the framework are registered, from a #kind'() {
        given: 'a plugin with a statically compiled class in a package of its own'
            Path classes = compile(directory.resolve('the plugin'), 'com.acme.thumbnails.ThumbnailsGrailsPlugin', PLUGIN, FORMATS)
            Path root = packaged ? jar(classes, directory.resolve('the plugin.jar')) : classes
            def loader = PluginClassFixtures.loaderOver(root)

        when:
            new GrailsClosureRuntimeHints().registerHints(hints, loader)
            def closures = registeredTypes().findAll { it.startsWith('com.acme.') }

        then: 'the one written inside another closure included'
            closures as Set == ['com.acme.images.ImageFormats$_check_closure1',
                                'com.acme.images.ImageFormats$_check_closure1$_closure2'] as Set
            closures.every {
                hints.reflection().getTypeHint(TypeReference.of(it)).memberCategories
                        .contains(MemberCategory.INVOKE_DECLARED_METHODS)
            }

        cleanup:
            loader?.close()

        where:
            kind                | packaged
            'JAR'               | true
            'classes directory' | false
    }

    void 'the closures of a plugin whose class #description are registered'() {
        given:
            Path classes = compile(directory.resolve('plugin'), pluginClass, PLUGIN, FORMATS)
            def loader = PluginClassFixtures.loaderOver(with(jar(classes, directory.resolve('plugin.jar')), entries))

        when:
            new GrailsClosureRuntimeHints().registerHints(hints, loader)

        then:
            registeredTypes().contains('com.acme.images.ImageFormats$_check_closure1')

        cleanup:
            loader?.close()

        where: 'only where the class of the plugin is matters here, so its content does not'
            description                             | pluginClass                                   | entries
            'has a name a URL encodes'              | 'com.acme.thumbnails.Caf\u00e9GrailsPlugin'   | ['com/acme/thumbnails/Caf\u00e9GrailsPlugin.class': new byte[0]]
            'has a variant for a version of Java'   | 'com.acme.thumbnails.ThumbnailsGrailsPlugin'  | ['META-INF/MANIFEST.MF': 'Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n'.bytes,
                                                                                                       'META-INF/versions/17/com/acme/thumbnails/ThumbnailsGrailsPlugin.class': new byte[0]]
    }

    void 'a closure a JAR has twice is judged by the one that is used: #description'() {
        given: 'one of the two needs a dependency the application does not have'
            Map<Boolean, Path> variants = [true, false].collectEntries { boolean complete ->
                [(complete): compile(directory.resolve("variant ${complete}"), 'com.acme.thumbnails.ThumbnailsGrailsPlugin', PLUGIN, '''
                    package com.acme.optional
                    class Dependency { static void use() { } }
                ''', """
                    package com.acme.images
                    @groovy.transform.CompileStatic
                    class Variant { def run = { ${complete ? '1' : 'com.acme.optional.Dependency.use()'} } }
                """)]
            }
            variants.values().each { Files.delete(it.resolve('com/acme/optional/Dependency.class')) }
            String closure = 'com/acme/images/Variant$_closure1.class'
            def loader = PluginClassFixtures.loaderOver(with(jar(variants[!used], directory.resolve('plugin.jar')), [
                    'META-INF/MANIFEST.MF': 'Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n'.bytes,
                    ('META-INF/versions/17/' + closure): Files.readAllBytes(variants[used].resolve(closure))]))

        when:
            new GrailsClosureRuntimeHints().registerHints(hints, loader)

        then:
            registeredTypes().contains('com.acme.images.Variant$_closure1') == used

        cleanup:
            loader?.close()

        where:
            used  | description
            true  | 'kept where only the other needs an absent class'
            false | 'skipped where it needs an absent class'
    }

    void 'the closures of a library that is not a plugin are not registered'() {
        given: 'a library without a descriptor beside a plugin with one'
            def loader = PluginClassFixtures.loaderOver(
                    compile(directory.resolve('plugin'), 'com.acme.thumbnails.ThumbnailsGrailsPlugin', PLUGIN),
                    compile(directory.resolve('library'), null, FORMATS))

        when:
            new GrailsClosureRuntimeHints().registerHints(hints, loader)

        then: 'only what is packaged with a plugin is swept up, not everything on the classpath'
            registeredTypes().every { !it.startsWith('com.acme.images.') }

        cleanup:
            loader?.close()
    }

    void 'a closure of a plugin naming a class the application does not have is not registered'() {
        given: 'a plugin compiled against an optional dependency, which is then left out'
            Path plugin = compile(directory.resolve('plugin'), 'com.acme.thumbnails.ThumbnailsGrailsPlugin', PLUGIN, FORMATS, '''
                package com.acme.optional
                class Dependency { static void use() { } }
            ''', '''
                package com.acme.images
                @groovy.transform.CompileStatic
                class Optional { def run = { com.acme.optional.Dependency.use() } }
            ''')
            Files.delete(plugin.resolve('com/acme/optional/Dependency.class'))
            def loader = PluginClassFixtures.loaderOver(plugin)

        when:
            new GrailsClosureRuntimeHints().registerHints(hints, loader)

        then: 'registering it would fail the image build, which parses what it is asked to keep'
            registeredTypes().every { !it.startsWith('com.acme.images.Optional$') }

        and: 'the other closures of the plugin are'
            registeredTypes().contains('com.acme.images.ImageFormats$_check_closure1')

        cleanup:
            loader?.close()
    }

    void 'a plugin whose class is not there does not stop the others from being read'() {
        given: 'a descriptor naming a plugin that is not on the classpath'
            Path absent = directory.resolve('absent')
            PluginClassFixtures.write(absent, 'META-INF/grails-plugin.xml',
                    "<plugin name='absent'><type>com.acme.AbsentGrailsPlugin</type></plugin>")
            def loader = PluginClassFixtures.loaderOver(absent,
                    compile(directory.resolve('plugin'), 'com.acme.thumbnails.ThumbnailsGrailsPlugin', PLUGIN, FORMATS))

        when:
            new GrailsClosureRuntimeHints().registerHints(hints, loader)

        then:
            registeredTypes().contains('com.acme.images.ImageFormats$_check_closure1')

        cleanup:
            loader?.close()
    }

    void 'where the plugins are listed is carried'() {
        given:
            new GrailsClosureRuntimeHints().registerHints(hints, getClass().classLoader)

        expect: 'read to find the plugins at all, and an image carries a resource only when asked'
            RuntimeHintsPredicates.resource().forResource('META-INF/grails.factories').test(hints)
    }

    void 'a closure is skipped when the class it was written inside cannot be loaded'() {
        given:
            def registrar = new GrailsClosureRuntimeHints()
            ClassLoader loader = getClass().classLoader

        expect: 'analysing a closure means reading the method it was written in, so a closure whose ' +
                'surroundings are absent fails the build rather than being left out of it'
            !registrar.enclosingLoads('com.example.NotHere$_someMethod_closure1', loader)

        and: 'one written inside a class that is present is kept'
            registrar.enclosingLoads('org.grails.config.NavigableMap$_flattenKeys_closure3', loader)

        and: 'a class that is not a closure has no surroundings to ask about'
            registrar.enclosingLoads('org.grails.config.NavigableMap', loader)
    }

    void 'a class loader that resolves nothing yields no hints rather than failing'() {
        when:
            new GrailsClosureRuntimeHints().registerHints(hints, new URLClassLoader(new URL[0], null))

        then:
            noExceptionThrown()
    }
}
