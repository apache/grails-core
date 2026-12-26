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
import org.springframework.aot.hint.RuntimeHintsRegistrar
import org.springframework.aot.hint.TypeReference
import org.springframework.core.io.support.SpringFactoriesLoader
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.TempDir

import org.apache.grails.core.plugins.PluginClassFixtures

/**
 * Covers the classes of a plugin being registered from its JAR. A call to one that was not compiled
 * statically is resolved reflectively, which an image refuses for a class it was not asked to keep.
 */
class PluginClassesRuntimeHintsSpec extends Specification {

    private static final String PLUGIN = '''
        package grails.plugins.thumbnails
        class ThumbnailsGrailsPlugin { def version = '1.0' }
    '''

    private static final String REGISTRY = '''
        package com.acme.images
        class ImageRegistry {
            private String folder = 'images'
            String locate(String name) { describe(name) }
            private static String describe(String name) { name }
            static class Entry { }
        }
    '''

    @TempDir
    Path directory

    @AutoCleanup
    URLClassLoader loader

    RuntimeHints hints = new RuntimeHints()

    private Set<String> registeredTypes(String prefix = 'com.acme.') {
        hints.reflection().typeHints().collect { it.type.name }.findAll { it.startsWith(prefix) } as Set
    }

    /** Compiles the sources into a directory, beside a descriptor naming the plugin unless there is none. */
    private Path compile(String name, boolean plugin, String... sources) {
        Path root = Files.createDirectories(directory.resolve(name))
        def unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: root.toFile()))
        sources.eachWithIndex { String source, int index -> unit.addSource("Source${index}.groovy", source) }
        unit.compile()
        if (plugin) {
            PluginClassFixtures.write(root, 'META-INF/grails-plugin.xml',
                    "<plugin name='thumbnails'><type>grails.plugins.thumbnails.ThumbnailsGrailsPlugin</type></plugin>")
        }
        root
    }

    private static Path jar(Path classes) {
        Path jar = classes.resolveSibling("${classes.fileName}.jar")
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

    private void register(Path... roots) {
        loader = PluginClassFixtures.loaderOver(roots)
        new PluginClassesRuntimeHints().registerHints(hints, loader)
    }

    void 'it is found when the hints are written'() {
        expect:
            SpringFactoriesLoader.forResourceLocation('META-INF/spring/aot.factories')
                    .load(RuntimeHintsRegistrar).any { it instanceof PluginClassesRuntimeHints }
    }

    void 'the classes of a plugin are registered, whatever package they are in, from a #kind'() {
        given:
            Path classes = compile('the plugin', true, PLUGIN, REGISTRY)

        when:
            register(packaged ? jar(classes) : classes)

        then:
            registeredTypes() == ['com.acme.images.ImageRegistry', 'com.acme.images.ImageRegistry$Entry'] as Set
            registeredTypes('grails.plugins.thumbnails.') == ['grails.plugins.thumbnails.ThumbnailsGrailsPlugin'] as Set

        and: 'with their private members, which a call inside the class reaches'
            hints.reflection().getTypeHint(TypeReference.of('com.acme.images.ImageRegistry')).memberCategories ==
                    [MemberCategory.INVOKE_DECLARED_CONSTRUCTORS, MemberCategory.INVOKE_DECLARED_METHODS,
                     MemberCategory.ACCESS_DECLARED_FIELDS] as Set

        where:
            kind                | packaged
            'JAR'               | true
            'classes directory' | false
    }

    void 'the classes of a plugin whose own class #description are registered'() {
        given:
            Path classes = compile('plugin', false, PLUGIN, REGISTRY)
            PluginClassFixtures.write(classes, 'META-INF/grails-plugin.xml', "<plugin name='thumbnails'><type>${pluginClass}</type></plugin>")

        when:
            register(with(jar(classes), entries))

        then:
            registeredTypes() == ['com.acme.images.ImageRegistry', 'com.acme.images.ImageRegistry$Entry'] as Set

        where: 'only where the class of the plugin is matters here, so its content does not'
            description                           | pluginClass                                        | entries
            'has a name a URL encodes'            | 'com.acme.Caf\u00e9GrailsPlugin'                   | ['com/acme/Caf\u00e9GrailsPlugin.class': new byte[0]]
            'has a variant for a version of Java' | 'grails.plugins.thumbnails.ThumbnailsGrailsPlugin' | ['META-INF/MANIFEST.MF': 'Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n'.bytes,
                                                                                                          'META-INF/versions/17/grails/plugins/thumbnails/ThumbnailsGrailsPlugin.class': new byte[0]]
    }

    void 'a class a JAR has twice is judged by the one that is used: #description'() {
        given: 'one of the two needs a dependency the application does not have'
            Map<Boolean, Path> variants = [true, false].collectEntries { boolean complete ->
                [(complete): compile("variant ${complete}", true, PLUGIN, '''
                    package com.acme.optional
                    class Dependency { static void use() { } }
                ''', """
                    package com.acme.images
                    @groovy.transform.CompileStatic
                    class Variant { void run() { ${complete ? '' : 'com.acme.optional.Dependency.use()'} } }
                """)]
            }
            variants.values().each { Files.delete(it.resolve('com/acme/optional/Dependency.class')) }
            String variant = 'com/acme/images/Variant.class'

        when:
            register(with(jar(variants[!used]), [
                    'META-INF/MANIFEST.MF': 'Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n'.bytes,
                    ('META-INF/versions/17/' + variant): Files.readAllBytes(variants[used].resolve(variant))]))

        then:
            registeredTypes() == (used ? ['com.acme.images.Variant'] : []) as Set

        where:
            used  | description
            true  | 'kept where only the other needs an absent class'
            false | 'skipped where it needs an absent class'
    }

    void 'the classes of a library that is not a plugin are not registered'() {
        when:
            register(jar(compile('plugin', true, PLUGIN)), jar(compile('library', false, REGISTRY)))

        then:
            registeredTypes().empty
            !registeredTypes('grails.plugins.thumbnails.').empty
    }

    void 'a plugin in the package #packageName whose JAR #manifest is #outcome'() {
        given:
            Path classes = compile('plugin', false, "package ${packageName}\nclass ExampleGrailsPlugin { }", REGISTRY)
            PluginClassFixtures.write(classes, 'META-INF/grails-plugin.xml',
                    "<plugin name='example'><type>${packageName}.ExampleGrailsPlugin</type></plugin>")
            if (title) {
                PluginClassFixtures.write(classes, 'META-INF/MANIFEST.MF',
                        "Manifest-Version: 1.0\r\nImplementation-Title: ${title}\r\n")
            }

        when:
            register(jar(classes))

        then: 'only what has both the package and the title is taken for a part of Grails'
            registeredTypes().empty == framework

        where:
            packageName                  | title           | framework
            'grails.plugin.example'      | 'Apache Grails' | true
            'org.grails.plugins.example' | 'Apache Grails' | true
            'org.apache.grails.example'  | 'Apache Grails' | true
            'com.thumbs'                 | 'Apache Grails' | false
            'grails.plugins.example'     | 'Thumbnails'    | false
            'grails.plugins.example'     | null            | false
            'org.grails.plugins.example' | null            | false
            'com.thumbs'                 | null            | false

            manifest = title ? "has the title ${title}" : 'has no title'
            outcome = framework ? 'left to the framework' : 'registered'
    }

    void 'a class of a plugin that needs a class the application does not have is not registered'() {
        given: 'a plugin compiled against an optional dependency, which is then left out'
            Path classes = compile('plugin', true, PLUGIN, REGISTRY, '''
                package com.acme.optional
                class Dependency { static void use() { } }
            ''', '''
                package com.acme.images
                class Extending extends com.acme.optional.Dependency { def run = { 1 } }
            ''', '''
                package com.acme.images
                @groovy.transform.CompileStatic
                class Calling { void run() { com.acme.optional.Dependency.use() } }
            ''')
            Files.delete(classes.resolve('com/acme/optional/Dependency.class'))

        when:
            register(jar(classes))

        then: 'registering one would fail the image build, which parses what it is asked to keep'
            registeredTypes() == ['com.acme.images.ImageRegistry', 'com.acme.images.ImageRegistry$Entry'] as Set
    }

    void 'what is not a class of its own is passed over'() {
        given:
            Path classes = compile('plugin', true, PLUGIN, REGISTRY)
            ['META-INF/versions/25/com/acme/images/ImageRegistry.class', 'module-info.class',
             'com/acme/images/package-info.class'].each { PluginClassFixtures.write(classes, it, 'not read') }

        when:
            register(jar(classes))

        then:
            registeredTypes() == ['com.acme.images.ImageRegistry', 'com.acme.images.ImageRegistry$Entry'] as Set
            registeredTypes('META-INF').empty
            registeredTypes('module-info').empty
    }

    void 'a class something else registered as well keeps what both asked for'() {
        given: 'a class registered before, as the closures and the plugin classes are'
            def type = TypeReference.of('com.acme.images.ImageRegistry')
            hints.reflection().registerType(type, MemberCategory.INVOKE_PUBLIC_METHODS)

        when:
            register(jar(compile('plugin', true, PLUGIN, REGISTRY)))

        then: 'there is one hint for it'
            hints.reflection().typeHints().filter { it.type == type }.count() == 1
            hints.reflection().getTypeHint(type).memberCategories.containsAll(
                    [MemberCategory.INVOKE_PUBLIC_METHODS, MemberCategory.INVOKE_DECLARED_METHODS])
    }

    void 'a plugin whose class is not there does not stop the others from being read'() {
        given:
            Path absent = directory.resolve('absent')
            PluginClassFixtures.write(absent, 'META-INF/grails-plugin.xml',
                    "<plugin name='absent'><type>com.acme.AbsentGrailsPlugin</type></plugin>")

        when:
            register(absent, jar(compile('plugin', true, PLUGIN, REGISTRY)))

        then:
            registeredTypes().contains('com.acme.images.ImageRegistry')
    }
}
