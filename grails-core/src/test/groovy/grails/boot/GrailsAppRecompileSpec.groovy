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

import java.nio.file.Files
import java.nio.file.Path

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

    void 'a plugin built inside the build directory of the application does not take over the classes of the application'() {
        given: 'a plugin whose classes are below the application, so that its project directory is taken to be that of the application'
        Path application = project('app')
        Path pluginProject = project('app/reports')
        record(application, 'build', BuildSettings.BUILD_CLASSES_PATH, 'true')
        recordIn(application.resolve('build/reports'), pluginProject, application.resolve('build/reports/classes/groovy/main'), 'false')
        BinaryGrailsPlugin plugin = plugin('Reports', application.resolve('build/reports/classes/groovy/main'))

        when:
        Path written = reload(watching(application, plugin), application, application)

        then:
        plugin.projectDirectory.canonicalFile == application.toFile().canonicalFile
        written == application.resolve(BuildSettings.BUILD_CLASSES_PATH)

        and: 'the options are those of the application'
        reloadRefuses(watching(application, plugin), application, application)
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

    void 'a class is checked against a changed collaborator as it is now, #how'() {
        given:
        Path application = project('app')
        record(application, 'build', BuildSettings.BUILD_CLASSES_PATH, recorded)
        GrailsApp app = watching(application)
        URL classes = Files.createDirectories(application.resolve(BuildSettings.BUILD_CLASSES_PATH)).toUri().toURL()
        ClassLoader original = Thread.currentThread().contextClassLoader
        List<URLClassLoader> restarted = []
        Closure changeAndRestart = { String name, String body ->
            change(app, application, application, 'grails-app/services/demo', name, body, annotation)
            // Spring Boot Developer Tools restarts the application with a new class loader
            restarted << new URLClassLoader([classes] as URL[], original)
            Thread.currentThread().contextClassLoader = restarted.last()
        }

        when: 'a method is added to a service after a class that uses the service was compiled'
        changeAndRestart('BookService', "String one() { 'one' }")
        changeAndRestart('ShelfService', 'BookService bookService\n    String title() { bookService.one() }')
        changeAndRestart('BookService', "String one() { 'one' }\n    String two() { 'two' }")
        changeAndRestart('ShelfService', 'BookService bookService\n    String title() { bookService.two() }')

        then:
        noExceptionThrown()

        when: 'the class uses a method the service does not have'
        changeAndRestart('ShelfService', 'BookService bookService\n    String title() { bookService.three() }')

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('three')

        cleanup:
        Thread.currentThread().contextClassLoader = original
        restarted*.close()

        where:
        how                  | recorded | annotation
        'with the option'    | 'true'   | ''
        'with an annotation' | null     | '@grails.compiler.GrailsCompileStatic'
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

    void 'an options file that cannot be read does not stop reloading'() {
        given:
        Path application = project('app')
        Files.createDirectories(application.resolve('build'))
        Files.writeString(application.resolve('build').resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE), content)

        expect:
        reload(watching(application), application, application) == application.resolve(BuildSettings.BUILD_CLASSES_PATH)

        where:
        content << ['project.directory=\\uZZZZ\n', 'project.directory=bad\\u0000path\n', '']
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

    /** An application that has started to watch its own sources and those of the plugins. */
    private GrailsApp watching(Path application, GrailsPlugin... plugins) {
        GrailsPluginManager pluginManager = Stub(GrailsPluginManager) {
            getAllPlugins() >> plugins
        }
        ConfigurableApplicationContext context = Stub(ConfigurableApplicationContext) {
            getBean(GrailsPluginManager) >> pluginManager
            getBean(GrailsApplication) >> new DefaultGrailsApplication()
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

    private static void change(GrailsApp app, Path application, Path project, String sourceDirectory, String name, String body,
                               String annotation = '') {
        Path source = Files.createDirectories(project.resolve(sourceDirectory)).resolve("${name}.groovy")
        Files.writeString(source, "package demo\n\n${annotation}\nclass ${name} {\n    ${body}\n}\n")
        app.recompile(source.toFile(), new CompilerConfiguration(), application.toString())
    }
}
