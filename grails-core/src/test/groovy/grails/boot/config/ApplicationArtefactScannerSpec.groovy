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
package grails.boot.config

import java.io.InputStream
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.reflect.Field
import java.net.URL
import java.net.URLClassLoader
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

import groovy.transform.CompileStatic

import ch.qos.logback.classic.Level

import grails.boot.config.excluded.ExcludedArtefact
import grails.boot.config.indexed.IncludedArtefact
import grails.core.DefaultGrailsApplication
import org.apache.grails.core.testing.support.LogCapture
import org.grails.compiler.injection.AbstractGrailsArtefactTransformer
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

class ApplicationArtefactScannerSpec extends Specification {

    private final List<File> temporaryDirectories = []
    private final List<URLClassLoader> classLoaders = []
    private static final String DISABLED_PROPERTY = 'grails.artefactIndex.disabled'

    @RestoreSystemProperties
    void 'the application discovers the same annotated classes with the generated index format and with scanning'() {
        given:
        Class<?> type = applicationClass([
                CompileOnlyAnnotatedArtefact.name,
                CompileOnlyAndPresentArtefact.name,
                ExcludedArtefact.name,
                FallbackArtefact.name,
                IncludedArtefact.name,
                IndexedFirstArtefact.name,
                IndexedSecondArtefact.name
        ].join('\n'))
        GrailsAutoConfiguration application = type.getDeclaredConstructor().newInstance() as GrailsAutoConfiguration

        when:
        Collection<Class> indexed = application.classes()
        System.setProperty(DISABLED_PROPERTY, 'true')
        Collection<Class> scanned = application.classes()

        then:
        indexed*.name.containsAll([IncludedArtefact.name, ExcludedArtefact.name, FallbackArtefact.name])
        (indexed as Set) == (scanned as Set)
    }

    void 'an executable archive reads the index beside its application classes'() {
        given:
        applicationClass(IndexedFirstArtefact.name)
        File classes = temporaryDirectories.first()
        File output = File.createTempDir()
        temporaryDirectories << output
        File archive = new File(output, 'example.jar')
        new JarOutputStream(archive.newOutputStream()).withCloseable { JarOutputStream jar ->
            classes.eachFileRecurse(groovy.io.FileType.FILES) { File file ->
                String path = classes.toURI().relativize(file.toURI()).path
                jar.putNextEntry(new JarEntry("BOOT-INF/classes/${path}"))
                jar.write(file.bytes)
                jar.closeEntry()
            }
        }
        URL root = URI.create("jar:${archive.toURI()}!/BOOT-INF/classes/").toURL()
        URLClassLoader loader = new TestApplicationClassLoader([root] as URL[], getClass().classLoader, null)
        classLoaders << loader
        Class<?> type = loader.loadClass(IndexedApplication.name)

        when:
        GrailsAutoConfiguration application = type.getDeclaredConstructor().newInstance() as GrailsAutoConfiguration
        Collection<Class> result = application.classes()

        then:
        indexedClassNames(result) == [IndexedFirstArtefact.name]
        !result*.name.contains(FallbackArtefact.name)
    }

    void 'falls back for an incomplete or unknown index: #content'() {
        given:
        Class<?> type = applicationClass(null)
        File index = new File(temporaryDirectories.first(), 'META-INF/grails/artefacts.idx')
        index.parentFile.mkdirs()
        index.setText(content, 'UTF-8')

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(type)

        then:
        classes*.name.contains(FallbackArtefact.name)

        where:
        content << ['', 'grails-artefacts-v2 0', 'grails-artefacts-v1 NaN',
                    'grails-artefacts-v1 1\ngrai',
                    "grails-artefacts-v1 2\n${IndexedFirstArtefact.name}\n",
                    "grails-artefacts-v1 0\n${IndexedFirstArtefact.name}\n"]
    }

    void 'package patterns retain classpath scan semantics'() {
        given:
        Class<?> type = applicationClass([IncludedArtefact.name, ExcludedArtefact.name].join('\n'))

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(type, ['grails.boot.config.*'])

        then:
        classes*.name.containsAll([IncludedArtefact.name, ExcludedArtefact.name])
        !classes*.name.contains(FallbackArtefact.name)
    }

    void 'the index respects the same ignored root packages as scanning'() {
        given:
        Class<?> type = applicationClass('org.grails.compiler.injection.AbstractGrailsArtefactTransformer')

        expect:
        !ApplicationArtefactScanner.scanApplicationClasses(type, ['org']).contains(AbstractGrailsArtefactTransformer)
    }

    void 'uses indexed artefacts in declaration order'() {
        given:
        Class<?> applicationClass = applicationClass('''
grails.boot.config.IndexedSecondArtefact
grails.boot.config.IndexedFirstArtefact
''')

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        indexedClassNames(classes) == [
                IndexedSecondArtefact.name,
                IndexedFirstArtefact.name
        ]
    }

    void 'deduplicates indexed artefacts while preserving the first declaration'() {
        given:
        Class<?> applicationClass = applicationClass('''
grails.boot.config.IndexedSecondArtefact
grails.boot.config.IndexedFirstArtefact
grails.boot.config.IndexedSecondArtefact
''')

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        indexedClassNames(classes) == [
                IndexedSecondArtefact.name,
                IndexedFirstArtefact.name
        ]
    }

    void 'falls back to classpath scanning when no index is present'() {
        given:
        Class<?> applicationClass = applicationClass(null)

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        classes*.name.contains(FallbackArtefact.name)
    }

    void 'skips blank lines when reading the index'() {
        given:
        Class<?> applicationClass = applicationClass('''
grails.boot.config.IndexedFirstArtefact

grails.boot.config.IndexedSecondArtefact
''')

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        indexedClassNames(classes) == [
                IndexedFirstArtefact.name,
                IndexedSecondArtefact.name
        ]
        !classes*.name.contains(FallbackArtefact.name)
    }

    void 'skips trailing and whitespace-only lines without rejecting the index'() {
        given:
        Class<?> applicationClass = applicationClass("DefaultPackageArtefact\n\n   \n\n", null, null, null, true)

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass, [''])

        then:
        classes*.name.contains('DefaultPackageArtefact')
    }

    void 'logs at debug when the artefact index is used'() {
        given:
        LogCapture logCapture = new LogCapture(IndexedClassPathScanner, Level.DEBUG)
        Class<?> applicationClass = applicationClass("""
${IndexedFirstArtefact.name}
${IndexedSecondArtefact.name}
""")

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        indexedClassNames(classes) == [
                IndexedFirstArtefact.name,
                IndexedSecondArtefact.name
        ]
        logCapture.events.any {
            it.level == Level.DEBUG &&
                    it.formattedMessage.contains('Using artefact index') &&
                    it.formattedMessage.contains('(2 classes)')
        }

        cleanup:
        logCapture?.close()
    }

    void 'logs at debug when the artefact index is rejected and scanning is used'() {
        given:
        LogCapture logCapture = new LogCapture(IndexedClassPathScanner, Level.DEBUG)
        Class<?> applicationClass = applicationClass('grails.boot.config.MissingArtefact')

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        classes*.name.contains(FallbackArtefact.name)
        logCapture.events.any {
            it.level == Level.DEBUG &&
                    it.formattedMessage.contains('is invalid') &&
                    it.formattedMessage.contains('falling back to classpath scanning')
        }
        !logCapture.events.any { it.formattedMessage.contains('Using artefact index') }

        cleanup:
        logCapture?.close()
    }

    void 'falls back to classpath scanning when the application class resource cannot be resolved'() {
        given:
        LogCapture logCapture = new LogCapture(IndexedClassPathScanner, Level.DEBUG)
        Class<?> applicationClass = applicationClass(IndexedFirstArtefact.name)
        ((TestApplicationClassLoader) applicationClass.classLoader).failNextApplicationClassResourceLookup = true

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        classes*.name.contains(FallbackArtefact.name)
        logCapture.events.any {
            it.level == Level.DEBUG &&
                    it.formattedMessage.contains('is invalid') &&
                    it.formattedMessage.contains('falling back to classpath scanning')
        }

        cleanup:
        logCapture?.close()
    }

    @RestoreSystemProperties
    void 'forces classpath scanning when the artefact index is disabled via system property'() {
        given:
        LogCapture logCapture = new LogCapture(IndexedClassPathScanner, Level.DEBUG)
        System.setProperty(DISABLED_PROPERTY, 'true')
        Class<?> applicationClass = applicationClass(IndexedFirstArtefact.name)

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        classes*.name.contains(FallbackArtefact.name)
        !logCapture.events.any { it.formattedMessage.contains('Using artefact index') }

        cleanup:
        logCapture?.close()
    }

    void 'falls back to classpath scanning when reading an indexed class throws a runtime exception'() {
        given:
        Class<?> applicationClass = applicationClass('grails.boot.config.RestrictedArtefact', null, null, 'grails.boot.config.RestrictedArtefact')

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        classes*.name.contains(FallbackArtefact.name)
    }

    void 'falls back to application scanning when only a dependency index is present'() {
        given:
        Class<?> applicationClass = applicationClass(null, ForeignArtefact.name)

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        classes*.name.contains(FallbackArtefact.name)
        !classes*.name.contains(ForeignArtefact.name)
    }

    void 'does not include entries from a dependency index'() {
        given:
        Class<?> applicationClass = applicationClass(IndexedFirstArtefact.name, ForeignArtefact.name)

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        classes*.name.contains(IndexedFirstArtefact.name)
        !classes*.name.contains(ForeignArtefact.name)
    }

    void 'filters indexed artefacts by package names'() {
        given:
        Class<?> applicationClass = applicationClass("""
${IncludedArtefact.name}
${ExcludedArtefact.name}
""")

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass, [IncludedArtefact.package.name])

        then:
        classes*.name.contains(IncludedArtefact.name)
        !classes*.name.contains(ExcludedArtefact.name)
    }

    void 'filters indexed artefacts declared in the default package'() {
        given:
        Class<?> applicationClass = applicationClass("""
DefaultPackageArtefact
${IndexedFirstArtefact.name}
""")

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass, [''])

        then:
        classes*.name.contains('DefaultPackageArtefact')
        !classes*.name.contains(IndexedFirstArtefact.name)
    }

    void 'ignores null package names when filtering indexed artefacts'() {
        given:
        Class<?> applicationClass = applicationClass(IndexedFirstArtefact.name)

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass, [null, IndexedFirstArtefact.package.name])

        then:
        classes*.name.contains(IndexedFirstArtefact.name)
    }

    void 'falls back to classpath scanning when an indexed class is missing'() {
        given:
        Class<?> applicationClass = applicationClass('grails.boot.config.MissingArtefact')

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        classes*.name.contains(FallbackArtefact.name)
    }

    void 'falls back to classpath scanning when an indexed class has a linkage error'() {
        given:
        Class<?> applicationClass = applicationClass('grails.boot.config.LinkageErrorArtefact', null, 'grails.boot.config.LinkageErrorArtefact')

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        classes*.name.contains(FallbackArtefact.name)
    }

    void 'appends transformed artefacts to indexed artefacts without duplicates'() {
        given:
        Collection<String> transformedClassNames = new ArrayList<>(knownTransformedClassNames())
        AbstractGrailsArtefactTransformer.addToTransformedClasses(IndexedFirstArtefact.name)
        AbstractGrailsArtefactTransformer.addToTransformedClasses(IndexedSecondArtefact.name)
        Class<?> applicationClass = applicationClass(IndexedFirstArtefact.name)

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        indexedClassNames(classes) == [
                IndexedFirstArtefact.name,
                IndexedSecondArtefact.name
        ]

        cleanup:
        Collection<String> knownTransformedClassNames = knownTransformedClassNames()
        knownTransformedClassNames.clear()
        knownTransformedClassNames.addAll(transformedClassNames)
    }

    @RestoreSystemProperties
    void 'a packaged executable archive matches classpath scanning when a compile-only grails annotation is absent at runtime'() {
        given:
        File classesDir = File.createTempDir()
        temporaryDirectories << classesDir
        [IndexedApplication, CompileOnlyAnnotatedArtefact, CompileOnlyAndPresentArtefact, IncludedArtefact, ArtefactMarker].each {
            Class<?> fixtureType -> copyClass(fixtureType, classesDir)
        }
        writeIndex(classesDir, [
                CompileOnlyAnnotatedArtefact.name,
                CompileOnlyAndPresentArtefact.name,
                IncludedArtefact.name
        ].join('\n'))
        File output = File.createTempDir()
        temporaryDirectories << output
        File archive = new File(output, 'compile-only-example.jar')
        Set<String> addedEntries = new LinkedHashSet<>()
        new JarOutputStream(archive.newOutputStream()).withCloseable { JarOutputStream jar ->
            classesDir.eachFileRecurse(groovy.io.FileType.FILES) { File file ->
                String path = classesDir.toURI().relativize(file.toURI()).path
                String fullPath = "BOOT-INF/classes/${path}"
                int slash = fullPath.indexOf('/')
                while (slash > 0) {
                    String dirEntry = fullPath.substring(0, slash + 1)
                    if (addedEntries.add(dirEntry)) {
                        jar.putNextEntry(new JarEntry(dirEntry))
                        jar.closeEntry()
                    }
                    slash = fullPath.indexOf('/', slash + 1)
                }
                jar.putNextEntry(new JarEntry(fullPath))
                jar.write(file.bytes)
                jar.closeEntry()
            }
        }
        URL root = URI.create("jar:${archive.toURI()}!/BOOT-INF/classes/").toURL()
        URLClassLoader loader = new TestApplicationClassLoader(
                [root] as URL[], getClass().classLoader, null, null, CompileOnlyArtefactMarker.name)
        classLoaders << loader
        Class<?> type = loader.loadClass(IndexedApplication.name)
        GrailsAutoConfiguration application = type.getDeclaredConstructor().newInstance() as GrailsAutoConfiguration
        LogCapture logCapture = new LogCapture(IndexedClassPathScanner, Level.DEBUG)

        when: 'the compile-only annotation cannot be loaded at runtime'
        boolean markerMissing = false
        try {
            loader.loadClass(CompileOnlyArtefactMarker.name)
        } catch (ClassNotFoundException ignored) {
            markerMissing = true
        }
        Collection<Class> indexed = application.classes()
        DefaultGrailsApplication indexedApp = new DefaultGrailsApplication(indexed as Class[], loader)
        indexedApp.initialise()
        System.setProperty(DISABLED_PROPERTY, 'true')
        Collection<Class> scanned = application.classes()
        DefaultGrailsApplication scannedApp = new DefaultGrailsApplication(scanned as Class[], loader)
        scannedApp.initialise()

        then: 'indexed discovery and ordinary scanning agree and both omit the class whose only grails annotation is absent'
        markerMissing
        logCapture.events.any { it.level == Level.DEBUG && it.formattedMessage.contains('Using artefact index') }
        (indexed as Set) == (scanned as Set)
        !indexed*.name.contains(CompileOnlyAnnotatedArtefact.name)
        indexed*.name.containsAll([CompileOnlyAndPresentArtefact.name, IncludedArtefact.name])
        (indexedApp.allClasses*.name as Set) == (scannedApp.allClasses*.name as Set)

        cleanup:
        logCapture?.close()
    }

    @RestoreSystemProperties
    void 'a class annotated with a compile-only marker is discovered by both paths when that annotation is present at runtime'() {
        given:
        Class<?> type = applicationClass([
                CompileOnlyAnnotatedArtefact.name,
                CompileOnlyAndPresentArtefact.name,
                ExcludedArtefact.name,
                FallbackArtefact.name,
                IncludedArtefact.name,
                IndexedFirstArtefact.name,
                IndexedSecondArtefact.name
        ].join('\n'))
        GrailsAutoConfiguration application = type.getDeclaredConstructor().newInstance() as GrailsAutoConfiguration

        when:
        Collection<Class> indexed = application.classes()
        System.setProperty(DISABLED_PROPERTY, 'true')
        Collection<Class> scanned = application.classes()

        then:
        indexed*.name.contains(CompileOnlyAnnotatedArtefact.name)
        (indexed as Set) == (scanned as Set)
    }

    void 'an unannotated class listed in the index is excluded just like classpath scanning'() {
        given:
        Class<?> applicationClass = applicationClass("""
${UnannotatedIndexedArtefact.name}
${IndexedFirstArtefact.name}
""")

        when:
        Collection<Class> classes = ApplicationArtefactScanner.scanApplicationClasses(applicationClass)

        then:
        classes*.name.contains(IndexedFirstArtefact.name)
        !classes*.name.contains(UnannotatedIndexedArtefact.name)
    }

    void cleanup() {
        classLoaders.each { URLClassLoader classLoader -> classLoader.close() }
        temporaryDirectories.each { File directory -> directory.deleteDir() }
    }

    private Class<?> applicationClass(String index, String dependencyIndex = null, String linkageErrorClassName = null, String runtimeExceptionClassName = null, boolean preserveIndexWhitespace = false) {
        File directory = File.createTempDir()
        temporaryDirectories << directory
        [IndexedApplication, IndexedFirstArtefact, IndexedSecondArtefact, FallbackArtefact, ArtefactMarker,
         CompileOnlyArtefactMarker, CompileOnlyAnnotatedArtefact, CompileOnlyAndPresentArtefact,
         UnannotatedIndexedArtefact, IncludedArtefact, ExcludedArtefact].each {
            Class<?> type -> copyClass(type, directory)
        }
        copyClass(Class.forName('DefaultPackageArtefact', false, ApplicationArtefactScannerSpec.classLoader), directory)
        if (index != null) {
            writeIndex(directory, index, preserveIndexWhitespace)
        }
        ClassLoader parent = ApplicationArtefactScannerSpec.classLoader
        if (dependencyIndex != null) {
            File dependencyDirectory = File.createTempDir()
            temporaryDirectories << dependencyDirectory
            copyClass(ForeignArtefact, dependencyDirectory)
            writeIndex(dependencyDirectory, dependencyIndex)
            URLClassLoader dependencyClassLoader = new URLClassLoader([dependencyDirectory.toURI().toURL()] as URL[], parent)
            classLoaders << dependencyClassLoader
            parent = dependencyClassLoader
        }
        URLClassLoader classLoader = new TestApplicationClassLoader([directory.toURI().toURL()] as URL[], parent, linkageErrorClassName, runtimeExceptionClassName)
        classLoaders << classLoader
        return classLoader.loadClass(IndexedApplication.name)
    }

    private static void writeIndex(File directory, String index, boolean preserveWhitespace = false) {
        File indexFile = new File(directory, 'META-INF/grails/artefacts.idx')
        indexFile.parentFile.mkdirs()
        String entries = preserveWhitespace ? index : index.stripIndent().trim()
        int count = entries.readLines().count { !it.isBlank() }
        indexFile.setText("grails-artefacts-v1 ${count}\n${entries}\n", 'UTF-8')
    }

    private static Collection<String> knownTransformedClassNames() {
        Field field = AbstractGrailsArtefactTransformer.getDeclaredField('KNOWN_TRANSFORMED_CLASSES')
        field.accessible = true
        (Collection<String>) field.get(null)
    }

    private static void copyClass(Class<?> type, File directory) {
        String resourceName = type.name.replace('.', '/') + '.class'
        InputStream inputStream = type.classLoader.getResourceAsStream(resourceName)
        try {
            File classFile = new File(directory, resourceName)
            classFile.parentFile.mkdirs()
            classFile.bytes = inputStream.bytes
        } finally {
            inputStream.close()
        }
    }

    private static List<String> indexedClassNames(Collection<Class> classes) {
        classes*.name.findAll { String className ->
            className == IndexedFirstArtefact.name || className == IndexedSecondArtefact.name
        }
    }
}

class IndexedApplication extends GrailsAutoConfiguration {
}

@ArtefactMarker
class IndexedFirstArtefact {
}

@ArtefactMarker
class IndexedSecondArtefact {
}

class UnannotatedIndexedArtefact {
}

class ForeignArtefact {
}

@ArtefactMarker
class FallbackArtefact {
}

@CompileOnlyArtefactMarker
class CompileOnlyAnnotatedArtefact {
}

@CompileOnlyArtefactMarker
@ArtefactMarker
class CompileOnlyAndPresentArtefact {
}

@Retention(RetentionPolicy.RUNTIME)
@interface ArtefactMarker {
}

@Retention(RetentionPolicy.RUNTIME)
@interface CompileOnlyArtefactMarker {
}

@CompileStatic
class TestApplicationClassLoader extends URLClassLoader {

    private final String linkageErrorClassName
    private final String runtimeExceptionClassName
    private final String hiddenClassName
    boolean failNextApplicationClassResourceLookup

    TestApplicationClassLoader(URL[] urls, ClassLoader parent, String linkageErrorClassName, String runtimeExceptionClassName = null, String hiddenClassName = null) {
        super(urls, parent)
        this.linkageErrorClassName = linkageErrorClassName
        this.runtimeExceptionClassName = runtimeExceptionClassName
        this.hiddenClassName = hiddenClassName
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (name == hiddenClassName) {
            throw new ClassNotFoundException(name)
        }
        if (name == linkageErrorClassName) {
            throw new NoClassDefFoundError(name)
        }
        if (name == runtimeExceptionClassName) {
            throw new SecurityException(name)
        }
        if (!isFixtureClass(name)) {
            return super.loadClass(name, resolve)
        }

        synchronized (getClassLoadingLock(name)) {
            Class<?> loadedClass = findLoadedClass(name)
            if (loadedClass == null) {
                try {
                    loadedClass = findClass(name)
                } catch (ClassNotFoundException ignored) {
                    return super.loadClass(name, resolve)
                }
            }
            if (resolve) {
                resolveClass(loadedClass)
            }
            return loadedClass
        }
    }

    @Override
    URL getResource(String name) {
        if (hiddenClassName != null && name == hiddenClassName.replace('.', '/') + '.class') {
            return null
        }
        if (failNextApplicationClassResourceLookup && name == IndexedApplication.name.replace('.', '/') + '.class') {
            failNextApplicationClassResourceLookup = false
            return null
        }
        if (isFixtureClassResource(name)) {
            URL resource = findResource(name)
            if (resource != null) {
                return resource
            }
        }
        return super.getResource(name)
    }

    private static boolean isFixtureClass(String name) {
        name.startsWith('grails.boot.config.Indexed') ||
                name.startsWith('grails.boot.config.indexed.') ||
                name.startsWith('grails.boot.config.excluded.') ||
                name.startsWith('grails.boot.config.CompileOnly') ||
                name == FallbackArtefact.name ||
                name == UnannotatedIndexedArtefact.name ||
                name == ArtefactMarker.name ||
                name == 'DefaultPackageArtefact'
    }

    private static boolean isFixtureClassResource(String name) {
        name.endsWith('.class') && isFixtureClass(name.substring(0, name.length() - '.class'.length()).replace('/', '.'))
    }
}
