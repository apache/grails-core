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
package grails.boot

import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import org.springframework.context.ConfigurableApplicationContext
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.environment.RestoreSystemProperties

import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.plugins.GrailsPlugin
import grails.plugins.GrailsPluginManager
import grails.util.BuildSettings
import grails.util.Environment
import org.grails.boot.internal.JavaCompiler
import org.grails.compiler.injection.CompileStaticArtefactInjector
import org.grails.compiler.injection.TraitInjectionUtils
import org.grails.plugins.BinaryGrailsPlugin

/**
 * Verifies where the class of a source file changed in development is written, and with which
 * {@code compileStatic} options it is compiled, for an application and its exploded plugins.
 */
@RestoreSystemProperties
class GrailsAppRecompileSpec extends Specification {

    private static final String SERVICES_PROPERTY = CompileStaticArtefactInjector.COMPILE_STATIC_SERVICES_PROPERTY

    @TempDir
    Path tempDir

    @AutoCleanup
    GroovyClassLoader pluginClassLoader = new GroovyClassLoader(getClass().classLoader)

    private List originalTraitInjectors
    private String originalReloadLocation

    void setup() {
        // grails-core's test classpath registers non-instantiable test TraitInjector fixtures in META-INF/grails.factories
        originalTraitInjectors = TraitInjectionUtils.@traitInjectors
        TraitInjectionUtils.@traitInjectors = []
        originalReloadLocation = Environment.DEVELOPMENT.@reloadLocation
        System.clearProperty(SERVICES_PROPERTY)
        System.clearProperty(BuildSettings.PROJECT_TARGET_DIR)
    }

    void cleanup() {
        GrailsApp.developmentModeActive = false
        TraitInjectionUtils.@traitInjectors = originalTraitInjectors
        Environment.DEVELOPMENT.@reloadLocation = originalReloadLocation
    }

    void 'the application and a plugin built inside its build directory, #pluginPath, keep their own classes and options'() {
        given: 'a plugin whose classes are below the application, so that its project directory is taken to be that of the application'
        Path application = project('app')
        Path pluginProject = project(pluginPath)
        record(application, 'build', BuildSettings.BUILD_CLASSES_PATH, applicationOptIn)
        recordIn(application.resolve('build/reports'), pluginProject, application.resolve('build/reports/classes/groovy/main'), pluginOptIn)
        BinaryGrailsPlugin plugin = plugin('Reports', application.resolve('build/reports/classes/groovy/main'))

        GrailsApp app = watching(application, plugin)

        expect:
        plugin.projectDirectory.canonicalFile == application.toFile().canonicalFile
        reload(app, application, application) == application.resolve(BuildSettings.BUILD_CLASSES_PATH)
        reloadRefuses(app, application, application) == applicationOptIn.toBoolean()

        and: 'a change of the plugin goes to the classes it was loaded from'
        reload(app, application, pluginProject) == application.resolve('build/reports/classes/groovy/main')
        reloadRefuses(app, application, pluginProject) == pluginOptIn.toBoolean()

        where:
        pluginPath            | applicationOptIn | pluginOptIn
        'app/plugins/reports' | 'true'           | 'false'
        'app/plugins/reports' | 'false'          | 'true'
        'reports'             | 'false'          | 'true'
    }

    void 'a plugin built outside the application and its own project, #pluginPath, keeps its classes and options'() {
        given: 'a plugin whose build directory has no grails-app ancestor, so BinaryGrailsPlugin.projectDirectory is null'
        Path application = project('app')
        Path pluginProject = project(pluginPath)
        Path externalBuild = tempDir.toRealPath().resolve('output/reports')
        Path externalClasses = externalBuild.resolve('classes/groovy/main')
        record(application, 'build', BuildSettings.BUILD_CLASSES_PATH, applicationOptIn)
        recordIn(externalBuild, pluginProject, externalClasses, pluginOptIn)
        BinaryGrailsPlugin plugin = plugin('ExternalReports', externalClasses)

        GrailsApp app = watching(application, plugin)

        expect:
        plugin.projectDirectory == null
        reload(app, application, application) == application.resolve(BuildSettings.BUILD_CLASSES_PATH)
        reloadRefuses(app, application, application) == applicationOptIn.toBoolean()

        and: 'a change of the plugin uses its recorded options and writes to its external classes directory'
        reload(app, application, pluginProject) == externalClasses
        reloadRefuses(app, application, pluginProject) == pluginOptIn.toBoolean()
        !Files.exists(pluginProject.resolve('build'))

        where:
        pluginPath            | applicationOptIn | pluginOptIn
        'app/plugins/reports' | 'true'           | 'false'
        'app/plugins/reports' | 'false'          | 'true'
        'reports'             | 'false'          | 'true'
        'reports'             | 'true'           | 'false'
    }

    void 'a JAR plugin is not treated as an exploded plugin even when compileStatic options sit next to the JAR'() {
        given:
        Path application = project('app')
        Path pluginProject = project('jar-plugin')
        Path jarDir = Files.createDirectories(tempDir.toRealPath().resolve('repo/jar-plugin'))
        Path jarFile = jarDir.resolve('jar-plugin.jar')
        record(application, 'build', BuildSettings.BUILD_CLASSES_PATH, 'true')
        recordIn(jarDir, pluginProject, jarFile, 'true')
        BinaryGrailsPlugin plugin = jarPlugin('Packaged', jarFile)

        when:
        GrailsApp app = watching(application, plugin)

        then: 'the JAR plugin is ignored for exploded watching and its adjacent options file is not used'
        plugin.projectDirectory == null
        reload(app, application, application) == application.resolve(BuildSettings.BUILD_CLASSES_PATH)
        reloadRefuses(app, application, application)
        reload(app, application, pluginProject) == pluginProject.resolve(BuildSettings.BUILD_CLASSES_PATH)
        !reloadRefuses(app, application, pluginProject)
    }

    void 'a plugin built inside the build directory of another plugin does not take over the classes of that plugin'() {
        given:
        Path application = project('app')
        Path outer = project('outer')
        record(outer, 'build', BuildSettings.BUILD_CLASSES_PATH, 'true')
        recordIn(outer.resolve('build/inner'), project('inner'), outer.resolve('build/inner/classes/groovy/main'), 'false')
        List<GrailsPlugin> plugins = [
                plugin('Outer', outer.resolve(BuildSettings.BUILD_CLASSES_PATH)),
                plugin('Inner', outer.resolve('build/inner/classes/groovy/main'))
        ]

        expect: 'in whichever order the plugins are found'
        reload(watching(application, *plugins), application, outer) == outer.resolve(BuildSettings.BUILD_CLASSES_PATH)
        reload(watching(application, *plugins.reverse()), application, outer) == outer.resolve(BuildSettings.BUILD_CLASSES_PATH)
        reloadRefuses(watching(application, *plugins), application, outer)
        reloadRefuses(watching(application, *plugins.reverse()), application, outer)
        reload(watching(application, *plugins), application, tempDir.toRealPath().resolve('inner')) == outer.resolve('build/inner/classes/groovy/main')
    }

    void 'the classes of the application go where the running application is told they are, not where the build recorded them'() {
        given: 'a build that compiles to another directory than the one the application runs with, as with grails.project.class.dir'
        Path application = project('app')
        record(application, 'build', 'recorded/classes', 'true')

        expect:
        reload(watching(application), application, application) == application.resolve(BuildSettings.BUILD_CLASSES_PATH)
        reloadRefuses(watching(application), application, application)
    }

    void 'an application and a plugin with separate build directories keep their own classes and options, application #applicationOptIn'() {
        given:
        Path application = project('app')
        Path pluginProject = project('plugin')
        record(application, 'build', BuildSettings.BUILD_CLASSES_PATH, applicationOptIn)
        record(pluginProject, 'output', 'output/classes/groovy/main', pluginOptIn)
        GrailsApp app = watching(application, plugin('Moved', pluginProject.resolve('output/classes/groovy/main')))

        expect: 'whichever is changed first'
        reload(app, application, application) == application.resolve(BuildSettings.BUILD_CLASSES_PATH)
        reload(app, application, pluginProject) == pluginProject.resolve('output/classes/groovy/main')
        reload(app, application, application) == application.resolve(BuildSettings.BUILD_CLASSES_PATH)

        and:
        reloadRefuses(app, application, application) == applicationOptIn.toBoolean()
        reloadRefuses(app, application, pluginProject) == pluginOptIn.toBoolean()
        reloadRefuses(app, application, application) == applicationOptIn.toBoolean()

        where:
        applicationOptIn | pluginOptIn
        'true'           | 'false'
        'false'          | 'true'
    }

    void 'a plugin that recorded no options is compiled as before'() {
        given:
        Path application = project('app')
        Path pluginProject = project('plugin')
        record(application, 'build', BuildSettings.BUILD_CLASSES_PATH, 'true')
        GrailsApp app = watching(application, plugin('Earlier', pluginProject.resolve(BuildSettings.BUILD_CLASSES_PATH)))

        expect:
        reload(app, application, pluginProject) == pluginProject.resolve(BuildSettings.BUILD_CLASSES_PATH)
        !reloadRefuses(app, application, pluginProject)
    }

    void 'the project of a changed file is the one watched, whatever its path contains: #path/#sourceDirectory'() {
        given: 'an outer directory with options of its own, which a search for a source directory by name would find'
        recordIn(tempDir.resolve('build'), tempDir, tempDir.resolve(BuildSettings.BUILD_CLASSES_PATH), 'false')
        Path application = project(path)
        record(application, 'build', BuildSettings.BUILD_CLASSES_PATH, 'true')
        GrailsApp app = watching(application)

        expect:
        reload(app, application, application, sourceDirectory) == application.resolve(BuildSettings.BUILD_CLASSES_PATH)
        reloadRefuses(app, application, application, sourceDirectory)

        where:
        path                       | sourceDirectory
        'shop'                     | 'grails-app/services/demo'
        'grails-apps/shop'         | 'grails-app/services/demo'
        'grails-app/shop'          | 'grails-app/services/demo'
        'src/main/groovy/shop'     | 'grails-app/services/demo'
        'src/main/groovy-old/shop' | 'grails-app/services/demo'
        'shop'                     | 'grails-app/services/demo/src/main/groovy'
        'grails-apps/shop'         | 'grails-app/services/demo/src/main/groovy'
        'shop'                     | 'grails-app/services/demo/grails-app'
    }

    void 'reloading follows the precedence of the build: recorded #recorded, system property #property'() {
        given:
        if (property) {
            System.setProperty(SERVICES_PROPERTY, property)
        }
        Path application = project('app')
        record(application, 'build', BuildSettings.BUILD_CLASSES_PATH, recorded)

        expect:
        reloadRefuses(watching(application), application, application) == refused

        where:
        recorded | property | refused
        null     | null     | false
        null     | 'true'   | true
        'false'  | null     | false
        'false'  | 'true'   | false
        'true'   | null     | true
        'true'   | 'false'  | true
    }

    void 'the options are found in a build directory of the application that is not build, given as #given'() {
        given:
        Path application = project('app')
        record(application, 'output', 'output/classes/groovy/main', 'true')
        System.setProperty(BuildSettings.PROJECT_TARGET_DIR, given == 'absolute' ? application.resolve('output').toString() : 'output')

        expect:
        reloadRefuses(watching(application), application, application)

        where:
        given << ['relative', 'absolute']
    }

    void 'a build directory of the application outside its project does not decide for a plugin next to it'() {
        given: 'a path that leads to the same directory from both projects'
        System.setProperty(BuildSettings.PROJECT_TARGET_DIR, '../output')
        Path application = project('app')
        Path pluginProject = project('plugin')
        record(application, '../output', '../output/classes/groovy/main', 'true')
        GrailsApp app = watching(application, plugin('Neighbor', pluginProject.resolve(BuildSettings.BUILD_CLASSES_PATH)))

        expect:
        reloadRefuses(app, application, application)
        !reloadRefuses(app, application, pluginProject)
    }

    void 'a plugin that is run from another directory than the one its build recorded is written where it was before'() {
        given: 'an IDE that compiles to a directory of its own, next to what an earlier build left'
        Path application = project('app')
        Path pluginProject = project('plugin')
        record(pluginProject, 'build', 'build/classes/groovy/main', 'true')
        GrailsApp app = watching(application, plugin('Ide', pluginProject.resolve('out/production/classes')))

        expect:
        reload(app, application, pluginProject) == pluginProject.resolve(BuildSettings.BUILD_CLASSES_PATH)
        reloadRefuses(app, application, pluginProject)
    }

    void 'a plugin below the plugins directory of the application that is loaded from its JAR does not end up in the application'() {
        given: 'the plugins of the framework watch plugins/*, whether or not a plugin there is exploded'
        Path application = project('grails-apps/app')
        Path pluginProject = project('grails-apps/app/plugins/foo')
        record(application, 'build', BuildSettings.BUILD_CLASSES_PATH, applicationOptIn)
        record(pluginProject, 'build', BuildSettings.BUILD_CLASSES_PATH, pluginOptIn)
        GrailsApp app = watching(application)

        expect:
        reload(app, application, pluginProject) == pluginProject.resolve(BuildSettings.BUILD_CLASSES_PATH)
        reloadRefuses(app, application, pluginProject) == pluginOptIn.toBoolean()

        where:
        applicationOptIn | pluginOptIn
        'true'           | 'false'
        'false'          | 'true'
    }

    void 'stale pending recompilation files from exited JVMs are cleaned up without deleting live sibling JVM files'() {
        given:
        Path application = project('app')
        Path buildDir = Files.createDirectories(application.resolve('build'))
        long deadPid = 999_999_999L
        while (ProcessHandle.of(deadPid).present) {
            deadPid++
        }
        long liveSiblingPid = ProcessHandle.current().parent().map { ProcessHandle handle -> handle.pid() }.orElse(ProcessHandle.current().pid())
        Path staleFile = buildDir.resolve(".grails-pending-recompile-${deadPid}-deadscope")
        Path liveSiblingFile = buildDir.resolve(".grails-pending-recompile-${liveSiblingPid}-otherscope")
        Path service = Files.createDirectories(application.resolve('grails-app/services/demo')).resolve('StaleService.groovy')
        Files.writeString(service, 'package demo\nclass StaleService {}\n')
        Files.write(staleFile, [
                "${deadPid}@previous-jvm".toString(),
                application.toFile().canonicalPath,
                application.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalPath,
                service.toFile().canonicalPath
        ])
        Files.write(liveSiblingFile, [
                "${liveSiblingPid}@other-live-jvm".toString(),
                application.toFile().canonicalPath,
                application.resolve('other-classes').toFile().canonicalPath,
                service.toFile().canonicalPath
        ])

        when:
        watching(application)

        then:
        !Files.exists(staleFile)
        Files.exists(liveSiblingFile)
    }

    void 'a pending file reusing the current PID from an earlier JVM start time is rejected and cleaned up'() {
        given:
        Path application = project('app')
        Path buildDir = Files.createDirectories(application.resolve('build'))
        long currentPid = ProcessHandle.current().pid()
        String scopeKey = "${application.toFile().canonicalPath}\n${application.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalPath}"
        byte[] hash = MessageDigest.getInstance('SHA-256').digest(scopeKey.getBytes(StandardCharsets.UTF_8))
        String scopeDigest = (0..<8).collect { int i -> String.format(Locale.ROOT, '%02x', hash[i] & 0xff) }.join('')
        Path reusedPidFile = buildDir.resolve(".grails-pending-recompile-${currentPid}-${scopeDigest}")
        Path service = Files.createDirectories(application.resolve('grails-app/services/demo')).resolve('ReusedPidService.groovy')
        Files.writeString(service, 'package demo\nclass ReusedPidService {}\n')
        Files.write(reusedPidFile, [
                "${ManagementFactory.runtimeMXBean.name}:${ManagementFactory.runtimeMXBean.startTime - 60_000L}".toString(),
                application.toFile().canonicalPath,
                application.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalPath,
                service.toFile().canonicalPath
        ])

        when:
        watching(application)

        then:
        !Files.exists(reusedPidFile)
    }

    void 'a Java source under src/main/java writes to the recorded Java output directory while src/main/groovy stays in Groovy output'() {
        given:
        Path application = project('app')
        Path groovyClasses = Files.createDirectories(application.resolve(BuildSettings.BUILD_CLASSES_PATH))
        Path customJavaClasses = Files.createDirectories(application.resolve('build/custom-java/main'))
        Files.write(application.resolve('build').resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE), [
                "${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${application.toString().replace(File.separator, '/')}",
                "${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=${groovyClasses.toString().replace(File.separator, '/')}",
                "${BuildSettings.COMPILE_STATIC_OPTIONS_JAVA_CLASSES}=${customJavaClasses.toString().replace(File.separator, '/')}"
        ]*.toString())
        GrailsApp app = watching(application)

        when:
        Path javaMainSource = Files.createDirectories(application.resolve('src/main/java/demo')).resolve('JavaMainClass.java')
        Files.writeString(javaMainSource, 'package demo;\npublic class JavaMainClass { public int value() { return 1; } }\n')
        app.recompile(javaMainSource.toFile(), new CompilerConfiguration(), application.toString())

        Path groovyJointJavaSource = Files.createDirectories(application.resolve('src/main/groovy/demo')).resolve('JointJavaClass.java')
        Files.writeString(groovyJointJavaSource, 'package demo;\npublic class JointJavaClass { public int value() { return 2; } }\n')
        app.recompile(groovyJointJavaSource.toFile(), new CompilerConfiguration(), application.toString())

        then:
        Files.isRegularFile(customJavaClasses.resolve('demo/JavaMainClass.class'))
        !Files.exists(groovyClasses.resolve('demo/JavaMainClass.class'))
        Files.isRegularFile(groovyClasses.resolve('demo/JointJavaClass.class'))
        !Files.exists(customJavaClasses.resolve('demo/JointJavaClass.class'))
    }

    void 'a refused plugin artefact does not register its missing class in META-INF/grails-plugin.xml'() {
        given:
        Path application = project('app')
        Path pluginProject = project('plugins/reports')
        Path pluginClasses = Files.createDirectories(pluginProject.resolve(BuildSettings.BUILD_CLASSES_PATH))
        record(pluginProject, 'build', BuildSettings.BUILD_CLASSES_PATH, 'true')
        BinaryGrailsPlugin plugin = plugin('Reports', pluginClasses)
        Path pluginXml = Files.createDirectories(pluginClasses.resolve('META-INF')).resolve('grails-plugin.xml')
        String originalXml = "<plugin name='reports' version='1.0'><type>demo.ReportsGrailsPlugin</type><resources><resource>demo.ExistingService</resource></resources></plugin>"
        Files.writeString(pluginXml, originalXml)
        GrailsApp app = watching(application, plugin)

        when:
        boolean refused = reloadRefuses(app, application, pluginProject)

        then:
        refused
        !Files.exists(pluginClasses.resolve('demo/BrokenService.class'))
        Files.readString(pluginXml) == originalXml
    }

    void 'runtimeClasspathEntries preserves parent-first order when parent and child URLClassLoaders are both supplied'() {
        given:
        Path parentDir = Files.createDirectories(tempDir.toRealPath().resolve('parent-classes'))
        Path childDir = Files.createDirectories(tempDir.toRealPath().resolve('child-classes'))
        URLClassLoader parentLoader = new URLClassLoader([parentDir.toUri().toURL()] as URL[], getClass().classLoader)
        URLClassLoader childLoader = new URLClassLoader([childDir.toUri().toURL()] as URL[], parentLoader)

        when:
        List<File> entries = JavaCompiler.runtimeClasspathEntries(parentLoader, childLoader)

        then:
        entries.indexOf(parentDir.toFile().canonicalFile) >= 0
        entries.indexOf(childDir.toFile().canonicalFile) > entries.indexOf(parentDir.toFile().canonicalFile)

        cleanup:
        childLoader.close()
        parentLoader.close()
    }

    void 'Groovy reload respects JAR shadowing over a later classes directory on the runtime classpath'() {
        given: 'a dependency JAR preceding the application classes directory, both defining demo.JarShadowed'
        Path application = project('app')
        Path groovyClasses = Files.createDirectories(application.resolve(BuildSettings.BUILD_CLASSES_PATH))
        record(application, 'build', BuildSettings.BUILD_CLASSES_PATH, 'true')

        Path jarStaging = Files.createTempDirectory(tempDir.toRealPath(), 'jar-shadow-staging')
        CompilerConfiguration jarConfig = new CompilerConfiguration()
        jarConfig.targetDirectory = jarStaging.toFile()
        GroovyClassLoader jarCompiler = new GroovyClassLoader(getClass().classLoader, jarConfig)
        jarCompiler.parseClass('package demo\nclass JarShadowed { int count() { 1 } }')
        jarCompiler.close()

        Path shadowJar = tempDir.toRealPath().resolve('shadow.jar')
        new JarOutputStream(Files.newOutputStream(shadowJar)).withCloseable { JarOutputStream jos ->
            jos.putNextEntry(new JarEntry('demo/JarShadowed.class'))
            jos.write(Files.readAllBytes(jarStaging.resolve('demo/JarShadowed.class')))
            jos.closeEntry()
        }

        CompilerConfiguration dirConfig = new CompilerConfiguration()
        dirConfig.targetDirectory = groovyClasses.toFile()
        GroovyClassLoader dirCompiler = new GroovyClassLoader(getClass().classLoader, dirConfig)
        dirCompiler.parseClass('package demo\nclass JarShadowed { long count() { 2L }\n String onlyInDir() { "dir" } }')
        dirCompiler.close()

        URLClassLoader runtimeLoader = new URLClassLoader(
                [shadowJar.toUri().toURL(), groovyClasses.toUri().toURL()] as URL[],
                getClass().classLoader)
        GrailsApp app = watchingWithClassLoader(application, runtimeLoader)

        when: 'a static service calls a method that exists only in the shadowed directory copy'
        Path invalidService = Files.createDirectories(application.resolve('grails-app/services/demo')).resolve('JarShadowInvalidService.groovy')
        Files.writeString(invalidService, 'package demo\nclass JarShadowInvalidService { String run() { new JarShadowed().onlyInDir() } }\n')
        app.recompile(invalidService.toFile(), new CompilerConfiguration(), application.toString())

        then: 'static checking rejects it because the earlier JAR shadows the directory copy'
        def error = thrown(MultipleCompilationErrorsException)
        error.message.contains('onlyInDir')

        when: 'a static service calls the method declared by the JAR'
        Path validService = application.resolve('grails-app/services/demo/JarShadowValidService.groovy')
        Files.writeString(validService, 'package demo\nclass JarShadowValidService { long run() { new JarShadowed().count() } }\n')
        app.recompile(validService.toFile(), new CompilerConfiguration(), application.toString())

        then:
        Files.isRegularFile(groovyClasses.resolve('demo/JarShadowValidService.class'))

        cleanup:
        runtimeLoader.close()
    }

    void 'an existing Java output directory that is not on the runtime classpath does not divert updates away from the live Groovy directory'() {
        given:
        Path application = project('app')
        Path groovyClasses = Files.createDirectories(application.resolve(BuildSettings.BUILD_CLASSES_PATH))
        Path offClasspathJava = Files.createDirectories(application.resolve('build/classes/java/main'))
        Files.write(application.resolve('build').resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE), [
                "${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${application.toString().replace(File.separator, '/')}",
                "${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=${groovyClasses.toString().replace(File.separator, '/')}",
                "${BuildSettings.COMPILE_STATIC_OPTIONS_JAVA_CLASSES}=${offClasspathJava.toString().replace(File.separator, '/')}"
        ]*.toString())

        URLClassLoader runtimeLoader = new URLClassLoader([groovyClasses.toUri().toURL()] as URL[], getClass().classLoader)
        GrailsApp app = watchingWithClassLoader(application, runtimeLoader)

        when:
        Path javaSource = Files.createDirectories(application.resolve('src/main/java/demo')).resolve('LiveVisibleJava.java')
        Files.writeString(javaSource, 'package demo;\npublic class LiveVisibleJava { public int value() { return 7; } }\n')
        app.recompile(javaSource.toFile(), new CompilerConfiguration(), application.toString())

        then:
        Files.isRegularFile(groovyClasses.resolve('demo/LiveVisibleJava.class'))
        !Files.exists(offClasspathJava.resolve('demo/LiveVisibleJava.class'))

        cleanup:
        runtimeLoader.close()
    }

    void 'Java recompilation preserves extra classpath entries configured on CompilerConfiguration'() {
        given:
        Path application = project('app')
        Path groovyClasses = Files.createDirectories(application.resolve(BuildSettings.BUILD_CLASSES_PATH))
        Path extraDepDir = Files.createDirectories(tempDir.toRealPath().resolve('extra-dep'))
        CompilerConfiguration depConfig = new CompilerConfiguration()
        depConfig.targetDirectory = extraDepDir.toFile()
        GroovyClassLoader depCompiler = new GroovyClassLoader(getClass().classLoader, depConfig)
        depCompiler.parseClass('package dep\nclass ExtraLib { static String greet() { "hi" } }')
        depCompiler.close()

        GrailsApp app = watching(application)
        CompilerConfiguration compileConfig = new CompilerConfiguration()
        compileConfig.classpathList = [extraDepDir.toString()]

        when:
        Path javaSource = Files.createDirectories(application.resolve('src/main/groovy/demo')).resolve('ExtraDepCaller.java')
        Files.writeString(javaSource, 'package demo;\npublic class ExtraDepCaller { public String run() { return dep.ExtraLib.greet(); } }\n')
        app.recompile(javaSource.toFile(), compileConfig, application.toString())

        then:
        Files.isRegularFile(groovyClasses.resolve('demo/ExtraDepCaller.class'))
    }

    void 'a plugin compiling to a custom Groovy output outside its build directory keeps that output location'() {
        given:
        Path application = project('app')
        Path pluginProject = project('custom-plugin')
        Path customClasses = Files.createDirectories(pluginProject.resolve('out/custom-classes'))
        recordIn(pluginProject.resolve('build'), pluginProject, customClasses, 'true')
        BinaryGrailsPlugin plugin = plugin('CustomOut', customClasses)
        GrailsApp app = watching(application, plugin)

        expect:
        reload(app, application, pluginProject) == customClasses
        reloadRefuses(app, application, pluginProject)
    }

    void 'an options file that cannot be read does not stop reloading'() {
        given:
        Path application = project('app')
        Files.createDirectories(application.resolve('build'))
        Files.writeString(application.resolve('build').resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE), content)

        expect:
        reload(watching(application), application, application) == application.resolve(BuildSettings.BUILD_CLASSES_PATH)

        where:
        content << [
                'project.directory=\\uZZZZ\n',
                'project.directory=bad\\u0000path\n',
                'classes.directory=bad\\u0000path\n',
                'java.classes.directory=bad\\u0000path\n',
                ''
        ]
    }

    private Path project(String path) {
        Path project = tempDir.toRealPath().resolve(path)
        Files.createDirectories(project.resolve('grails-app'))
        project
    }

    private static void record(Path project, String buildDirectory, String classesDirectory, String services) {
        recordIn(project.resolve(buildDirectory), project, project.resolve(classesDirectory), services)
    }

    private static void recordIn(Path buildDirectory, Path project, Path classesDirectory, String services) {
        Files.createDirectories(buildDirectory)
        List<String> lines = [
                "${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${project.toString().replace(File.separator, '/')}",
                "${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=${classesDirectory.toString().replace(File.separator, '/')}"
        ]*.toString()
        if (services != null) {
            lines << "${SERVICES_PROPERTY}=${services}".toString()
        }
        Files.write(buildDirectory.resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE), lines)
    }

    /** An exploded plugin, loaded from the given classes directory. */
    private BinaryGrailsPlugin plugin(String name, Path classesDirectory) {
        Files.createDirectories(classesDirectory)
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = classesDirectory.toFile()
        GroovyClassLoader compiler = new GroovyClassLoader(getClass().classLoader, configuration)
        compiler.parseClass("package demo\nclass ${name}GrailsPlugin { def version = '1.0' }")
        compiler.close()
        pluginClassLoader.addURL(classesDirectory.toUri().toURL())
        new BinaryGrailsPlugin(pluginClassLoader.loadClass("demo.${name}GrailsPlugin"), null, new DefaultGrailsApplication())
    }

    /** A JAR-packaged plugin, loaded from a jar: URL. */
    private BinaryGrailsPlugin jarPlugin(String name, Path jarFile) {
        Path staging = Files.createTempDirectory(tempDir, 'jar-plugin-classes')
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = staging.toFile()
        GroovyClassLoader compiler = new GroovyClassLoader(getClass().classLoader, configuration)
        compiler.parseClass("package demo\nclass ${name}GrailsPlugin { def version = '1.0' }")
        compiler.close()
        Files.createDirectories(jarFile.parent)
        new JarOutputStream(Files.newOutputStream(jarFile)).withCloseable { JarOutputStream jos ->
            Path classFile = staging.resolve("demo/${name}GrailsPlugin.class")
            jos.putNextEntry(new JarEntry("demo/${name}GrailsPlugin.class"))
            jos.write(Files.readAllBytes(classFile))
            jos.closeEntry()
        }
        pluginClassLoader.addURL(jarFile.toUri().toURL())
        new BinaryGrailsPlugin(pluginClassLoader.loadClass("demo.${name}GrailsPlugin"), null, new DefaultGrailsApplication())
    }

    /** An application that has started to watch its own sources and those of the plugins. */
    private GrailsApp watching(Path application, GrailsPlugin... plugins) {
        watchingWithClassLoader(application, null, plugins)
    }

    private GrailsApp watchingWithClassLoader(Path application, ClassLoader classLoader, GrailsPlugin... plugins) {
        GrailsPluginManager pluginManager = Stub(GrailsPluginManager) {
            getAllPlugins() >> plugins
        }
        DefaultGrailsApplication grailsApplication = classLoader != null ?
                new DefaultGrailsApplication(new Class[0], classLoader) : new DefaultGrailsApplication()
        ConfigurableApplicationContext context = Stub(ConfigurableApplicationContext) {
            getBean(GrailsPluginManager) >> pluginManager
            getBean(GrailsApplication) >> grailsApplication
        }
        Environment.DEVELOPMENT.@reloadLocation = application.toString()
        GrailsApp app = new GrailsApp(Object)
        app.enableDevelopmentModeWatch(Environment.DEVELOPMENT, context)
        // the features change files one at a time themselves
        GrailsApp.developmentModeActive = false
        app
    }

    /** The classes directory a changed service was written to. */
    private Path reload(GrailsApp app, Path application, Path project, String sourceDirectory = 'grails-app/services/demo') {
        String name = "Changed${System.nanoTime()}Service"
        change(app, application, project, sourceDirectory, name, "String title() { 'ok' }")
        List<Path> written = Files.walk(tempDir.toRealPath()).withCloseable { paths ->
            paths.filter { Path path -> path.fileName.toString() == "${name}.class".toString() }.toList()
        }
        assert written.size() == 1
        written.first().parent.parent
    }

    /** Whether a changed service with a type error is refused. */
    private boolean reloadRefuses(GrailsApp app, Path application, Path project, String sourceDirectory = 'grails-app/services/demo') {
        try {
            change(app, application, project, sourceDirectory, 'BrokenService', 'def title() { Integer number = 5; number.noSuchMethodHere() }')
        }
        catch (MultipleCompilationErrorsException e) {
            assert e.message.contains('noSuchMethodHere')
            return true
        }
        false
    }

    private static void change(GrailsApp app, Path application, Path project, String sourceDirectory, String name, String body) {
        Path source = Files.createDirectories(project.resolve(sourceDirectory)).resolve("${name}.groovy")
        Files.writeString(source, "package demo\n\nclass ${name} {\n    ${body}\n}\n")
        app.recompile(source.toFile(), new CompilerConfiguration(), application.toString())
    }
}
