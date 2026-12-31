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
package org.grails.plugins.web.interceptors

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

import javax.tools.StandardJavaFileManager
import javax.tools.ToolProvider

import org.codehaus.groovy.ast.ASTNode
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilePhase
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.control.messages.SimpleMessage
import org.codehaus.groovy.transform.ASTTransformation
import org.codehaus.groovy.transform.GroovyASTTransformation
import org.codehaus.groovy.transform.GroovyASTTransformationClass
import org.springframework.boot.WebApplicationType
import org.springframework.boot.bootstrap.BootstrapRegistry
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.io.DefaultResourceLoader
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.concurrent.PollingConditions

import grails.boot.GrailsApp
import grails.boot.config.GrailsAutoConfiguration
import grails.plugins.Plugin
import grails.util.BuildSettings
import grails.util.Environment
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.apache.grails.core.plugins.PluginMetadata
import org.apache.grails.core.plugins.filters.PluginFilter

/**
 * Changes the sources of an application that {@link GrailsApp#run} started in development, in a JVM of its own and
 * without Spring Boot Developer Tools, so that one class loader sees every change. The application opts its
 * interceptors and services into static compilation.
 */
class DevelopmentReloadSpec extends Specification {

    @Shared
    @TempDir
    Path tempDir

    @Shared
    Path application

    @Shared
    File log

    @Shared
    Process process

    void setupSpec() {
        application = Files.createDirectories(tempDir.toRealPath().resolve('app'))
        log = tempDir.resolve('application.log').toFile()
        Path classes = Files.createDirectories(application.resolve('build/classes/groovy/main'))
        Files.writeString(application.resolve('build').resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE), """\
            ${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${application.toString().replace(File.separator, '/')}
            ${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=${classes.toString().replace(File.separator, '/')}
            ${BuildSettings.COMPILE_STATIC_INTERCEPTORS}=true
            ${BuildSettings.COMPILE_STATIC_SERVICES}=true
        """.stripIndent())

        List<File> sources = ['Added', 'Removed', 'Together', 'Later'].collectMany { String name ->
            [write(service(name), 'String one() { "one" }' + (name == 'Removed' ? '\n    String two() { "two" }' : '')),
             write(interceptor(name), calling(name, 'one'))]
        }
        // in one directory, so that the watcher notices the two at the same time
        sources << write(service('Retyped'), 'String one() { "one" }\n    int count() { 1 }')
        sources << write(service('RetypedCaller'), calling('Retyped', 'one'))
        sources << write('src/main/groovy/demo/Greeting.groovy', 'String one() { "one" }')
        sources << write('src/main/groovy/demo/OrderFirst.groovy', 'String one() { "one" }')
        sources << write('src/main/groovy/demo/OrderSecond.groovy', 'String one() { "one" }')
        sources << write('src/main/groovy/demo/Counter.groovy', 'int count() { 1 }')
        sources << write('src/main/groovy/demo/JavaLaterTarget.groovy', 'String one() { "one" }')
        sources << write('grails-app/services/demo/DropTargetService.groovy', 'String oldMethod() { "old" }')
        sources << write('grails-app/services/demo/CycleGroovyService.groovy', 'String oldMethod() { "v1" }\n    String run() { "v1" }')
        sources << write('grails-app/services/demo/ReverseService.groovy', 'ReverseInterceptor used\n    def run() { used.toString() }')
        sources << write('grails-app/controllers/demo/ReverseInterceptor.groovy', 'boolean before() { true }')
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = classes.toFile()
        CompilationUnit unit = new CompilationUnit(configuration)
        unit.addSources(sources as File[])
        unit.compile()

        File callerJava = write('src/main/groovy/demo/Caller.java', 'public long run() { return 0L; }', 'public ')
        File javaHelper = write('src/main/groovy/demo/JavaHelper.java', 'public int count() { return 1; }', 'public ')
        File dropJava = write('grails-app/services/demo/DropJava.java', 'public String stable() { return "v1"; }', 'public ')
        File cycleJava = write('grails-app/services/demo/CycleJava.java', 'public String run() { return "v1"; }', 'public ')
        compileJava(classes, callerJava, javaHelper, dropJava, cycleJava)

        File dropConsumer = write('grails-app/services/demo/DropConsumerService.groovy', 'String run() { new DropJava().stable() }')
        CompilerConfiguration consumerConfig = new CompilerConfiguration()
        consumerConfig.targetDirectory = classes.toFile()
        consumerConfig.classpathList = [classes.toString()]
        CompilationUnit consumerUnit = new CompilationUnit(consumerConfig)
        consumerUnit.addSources(dropConsumer)
        consumerUnit.compile()

        List<String> initialClasses = sources*.name*.replace('.groovy', '') + ['Caller', 'JavaHelper', 'DropJava', 'CycleJava', 'DropConsumerService']
        process = new ProcessBuilder(
                Path.of(System.getProperty('java.home'), 'bin', 'java').toString(),
                "-D${Environment.KEY}=development".toString(),
                "-D${Environment.RELOAD_LOCATION}=${application}".toString(),
                "-D${BuildSettings.PROJECT_CLASSES_DIR}=build/classes/groovy/main".toString(),
                '-cp', [classes.toString(), System.getProperty('java.class.path')].join(File.pathSeparator),
                ReloadedApplication.name, *initialClasses
        ).directory(application.toFile()).redirectErrorStream(true).redirectOutput(log).start()
        eventually { assert log.text.contains('WATCHING') }
    }

    void cleanupSpec() {
        process?.destroy()
        if (process && !process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
        }
    }

    void 'a method added to a service can be used by an interceptor saved afterwards'() {
        when:
        write(service('Added'), 'String one() { "one" }\n    String two() { "two" }')

        then: 'the application is told of the service'
        eventually { assert log.text.contains('RELOADED AddedService') }

        when:
        write(interceptor('Added'), calling('Added', 'two'))

        then:
        eventually { assert log.text.contains('RELOADED AddedInterceptor') }
        run('AddedInterceptor') == 'two'

        when: 'the service changes again, after the compiler has read its class file'
        write(service('Added'), 'String one() { "one" }\n    String two() { "two" }\n    String three() { "three" }')

        then:
        eventually { assert log.text.count('RELOADED AddedService') == 2 }

        when:
        write(interceptor('Added'), calling('Added', 'three'))

        then:
        eventually { assert log.text.count('RELOADED AddedInterceptor') == 2 }
        run('AddedInterceptor') == 'three'
    }

    void 'a Java class saved together with the Groovy class it uses is compiled'() {
        when:
        write('src/main/groovy/demo/Greeting.groovy', 'String one() { "one" }\n    String two() { "two" }')
        write('src/main/groovy/demo/Greeter.java', 'public String run() { return new Greeting().two(); }', 'public ')

        then:
        eventually { assert application.resolve('build/classes/groovy/main/demo/Greeter.class').toFile().exists() }
        run('Greeter') == 'two'
    }

    void 'a Java caller of a newly added Groovy method compiles in either event order: #order'() {
        when:
        if (order == 'groovy-first') {
            write("src/main/groovy/demo/${target}.groovy", 'String one() { "one" }\n    String two() { "two" }')
            write("src/main/groovy/demo/${caller}.java", "public String run() { return new ${target}().two(); }", 'public ')
        } else {
            write("src/main/groovy/demo/${caller}.java", "public String run() { return new ${target}().two(); }", 'public ')
            write("src/main/groovy/demo/${target}.groovy", 'String one() { "one" }\n    String two() { "two" }')
        }

        then:
        eventually {
            assert log.text.contains("RELOADED ${target}")
            assert log.text.contains("RELOADED ${caller}")
        }
        run(caller) == 'two'

        where:
        order          | target        | caller
        'groovy-first' | 'OrderFirst'  | 'OrderFirstCaller'
        'java-first'   | 'OrderSecond' | 'OrderSecondCaller'
    }

    void 'a Java caller saved together with a Groovy return type change compiles against the final Groovy signature'() {
        when: 'Counter widens int to long while Caller accepts either return type'
        write('src/main/groovy/demo/Counter.groovy', 'long count() { 2L }')
        write('src/main/groovy/demo/Caller.java', 'public long run() { return new Counter().count(); }', 'public ')

        then: 'both reload and invoking Caller against the final Counter bytecode succeeds without NoSuchMethodError'
        eventually {
            assert log.text.contains('RELOADED Counter')
            assert log.text.contains('RELOADED Caller')
        }
        run('Caller') == '2'
    }

    void 'a failing Java class is not reported reloaded and retries once its Groovy collaborator compiles'() {
        when: 'a Java caller references a Groovy method that does not exist yet'
        write('src/main/groovy/demo/JavaLaterCaller.java', 'public String run() { return new JavaLaterTarget().added(); }', 'public ')

        then: 'the javac error diagnostic is logged and no reload notification is published'
        eventually {
            assert log.text.contains('Compilation Error:')
            assert log.text.contains('JavaLaterCaller.java')
            assert log.text.contains('cannot find symbol')
        }
        !log.text.contains('RELOADED JavaLaterCaller')
        !application.resolve('build/classes/groovy/main/demo/JavaLaterCaller.class').toFile().exists()

        when: 'the Groovy collaborator adds the method'
        write('src/main/groovy/demo/JavaLaterTarget.groovy', 'String one() { "one" }\n    String added() { "ready" }')

        then: 'the pending Java caller is retried, compiled, and reported reloaded'
        eventually {
            assert log.text.contains('RELOADED JavaLaterTarget')
            assert log.text.contains('RELOADED JavaLaterCaller')
        }
        run('JavaLaterCaller') == 'ready'
    }

    void 'a Groovy consumer of a Java class whose final pass fails is not published with incompatible bytecode'() {
        when: 'DropTargetService removes oldMethod while DropJava calls oldMethod and adds added(), which DropConsumerService calls'
        write('grails-app/services/demo/DropTargetService.groovy', 'String current() { "new" }')
        write('grails-app/services/demo/DropJava.java', 'public String stable() { return new DropTargetService().oldMethod(); }\n    public String added() { return "v2"; }', 'public ')
        write('grails-app/services/demo/DropConsumerService.groovy', 'String run() { new DropJava().added() }')

        then: 'DropTargetService reloads, DropJava and DropConsumerService are both refused, and the existing consumer class stays intact'
        eventually {
            assert log.text.contains('RELOADED DropTargetService')
            assert log.text.contains('DropJava.java')
            assert log.text.contains('Cannot find matching method demo.DropJava#added()')
        }
        !log.text.contains('RELOADED DropJava')
        !log.text.contains('RELOADED DropConsumerService')
        run('DropConsumerService') == 'v1'
    }

    void 'an oscillating mixed Java/Groovy dependency cycle refuses both sides without publishing broken bytecode'() {
        when: 'CycleGroovyService removes oldMethod and calls CycleJava.added() while CycleJava adds added() and calls CycleGroovyService.oldMethod()'
        write('grails-app/services/demo/CycleGroovyService.groovy', 'String run() { new CycleJava().added() }')
        write('grails-app/services/demo/CycleJava.java', 'public String run() { return new CycleGroovyService().oldMethod(); }\n    public String added() { return "v2"; }', 'public ')

        then: 'neither incompatible side is published and both existing classes remain runnable'
        eventually {
            assert log.text.contains('CycleJava.java')
            assert log.text.contains('Cannot find matching method demo.CycleJava#added()')
        }
        !log.text.contains('RELOADED CycleGroovyService')
        !log.text.contains('RELOADED CycleJava')
        run('CycleGroovyService') == 'v1'
        run('CycleJava') == 'v1'
    }

    void 'a Groovy class saved together with a changed Java return type compiles against the new Java signature'() {
        when:
        write('src/main/groovy/demo/JavaHelper.java', 'public long count() { return 5L; }', 'public ')
        write('grails-app/services/demo/JavaHelperConsumerService.groovy', 'long run() { new JavaHelper().count() }')

        then:
        eventually {
            assert log.text.contains('RELOADED JavaHelper')
            assert log.text.contains('RELOADED JavaHelperConsumerService')
        }
        run('JavaHelperConsumerService') == '5'
    }

    void 'a method removed from a service is refused in an interceptor saved afterwards'() {
        when:
        write(service('Removed'), 'String one() { "one" }')

        then:
        eventually { assert log.text.contains('RELOADED RemovedService') }

        when:
        write(interceptor('Removed'), calling('Removed', 'two'))

        then:
        eventually { assert log.text.contains('Cannot find matching method demo.RemovedService#two()') }
        !log.text.contains('RELOADED RemovedInterceptor')
        run('RemovedInterceptor') == 'one'
    }

    void 'a service and an interceptor that uses its new method are reloaded when saved together'() {
        when:
        write(interceptor('Together'), calling('Together', 'two'))
        write(service('Together'), 'String one() { "one" }\n    String two() { "two" }')

        then:
        eventually {
            assert log.text.contains('RELOADED TogetherInterceptor')
            assert log.text.contains('RELOADED TogetherService')
        }
        run('TogetherInterceptor') == 'two'
    }

    void 'a class in the services directory and one in the controllers directory are reloaded when saved together'() {
        when: 'the dependency is the other way around, so that one of the two features has it changed last'
        write('grails-app/services/demo/ReverseService.groovy', 'ReverseInterceptor used = new ReverseInterceptor()\n    def run() { used.added() }')
        write('grails-app/controllers/demo/ReverseInterceptor.groovy', 'boolean before() { true }\n    String added() { "added" }')

        then:
        eventually {
            assert log.text.contains('RELOADED ReverseService')
            assert log.text.contains('RELOADED ReverseInterceptor')
        }
        run('ReverseService') == 'added'
    }

    void 'a class saved together with a changed return type is compiled against the new one, with another that has #kind'() {
        given:
        write(service('RetypedCaller'), calling('Retyped', 'one'))
        write(service('Retyped'), 'String one() { "one" }\n    int count() { 1 }')
        eventually {
            assert log.text.count('RELOADED RetypedCallerService') == 2 * round + 1
            assert log.text.count('RELOADED RetypedService') == 2 * round + 1
        }

        when: 'the class also compiles against the service as it was'
        write(service('RetypedCaller'), calling('Retyped', 'count'))
        write(service('Broken'), broken)
        write(service('Retyped'), 'String one() { "one" }\n    long count() { 2 }')

        then:
        eventually {
            assert log.text.count('RELOADED RetypedCallerService') == 2 * round + 2
            assert log.text.count('RELOADED RetypedService') == 2 * round + 2
            assert log.text.contains(error)
        }
        !log.text.contains('RELOADED BrokenService')
        run('RetypedCallerService') == '2'

        where:
        round | kind                                       | broken                                                                       || error
        0     | 'a type error'                             | 'String one() { missing() }'                                                 || 'Cannot find matching method demo.BrokenService#missing()'
        1     | 'an error that does not say where it is'   | '@org.grails.plugins.web.interceptors.Unlocated\n    String one() { "one" }' || 'an error without a location'
    }

    void 'an interceptor that was refused is reloaded once the service it needs is saved'() {
        when:
        write(interceptor('Later'), calling('Later', 'two'))

        then:
        eventually { assert log.text.contains('Cannot find matching method demo.LaterService#two()') }

        when:
        write(service('Later'), 'String one() { "one" }\n    String two() { "two" }')

        then:
        eventually { assert log.text.contains('RELOADED LaterInterceptor') }
        run('LaterInterceptor') == 'two'
    }

    void 'a refused interceptor survives a DevTools context restart and reloads once its service is saved'() {
        given: 'a standalone development app whose context restarts when RestartTriggerService reloads'
        Path isolatedRoot = Files.createTempDirectory(tempDir.toRealPath(), 'devtools-restart')
        Path appDir = Files.createDirectories(isolatedRoot.resolve('app'))
        Path classesDir = Files.createDirectories(appDir.resolve('build/classes/groovy/main'))
        File appLog = isolatedRoot.resolve('application.log').toFile()
        writeOptionsFile(appDir.resolve('build'), appDir, classesDir, [
                (BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'true',
                (BuildSettings.COMPILE_STATIC_SERVICES): 'true'
        ])

        List<File> initialSources = [
                writeIn(appDir, service('DevtoolsLater'), 'String one() { "one" }'),
                writeIn(appDir, interceptor('DevtoolsLater'), calling('DevtoolsLater', 'one')),
                writeIn(appDir, service('RestartTrigger'), 'String one() { "one" }'),
                writeIn(appDir, service('UnrelatedValid'), 'String one() { "one" }')
        ]
        compileGroovy(classesDir, initialSources)

        Process restartProcess = startRestartableApp(appDir, appLog, [classesDir], 'RestartTriggerService', [])
        eventuallyIn(appLog) { assert appLog.text.contains('WATCHING') }

        when: 'a broken interceptor is saved alongside an unrelated valid edit that triggers a DevTools restart'
        writeIn(appDir, interceptor('DevtoolsLater'), calling('DevtoolsLater', 'two'))
        writeIn(appDir, service('RestartTrigger'), 'String one() { "restarted" }')

        then: 'the interceptor is refused, the valid service triggers a context replacement, and pending work is persisted'
        eventuallyIn(appLog) {
            assert appLog.text.contains('Cannot find matching method demo.DevtoolsLaterService#two()')
            assert appLog.text.contains('RELOADED RestartTriggerService')
            assert appLog.text.contains('RESTARTED')
        }
        !appLog.text.contains('RELOADED DevtoolsLaterInterceptor')
        pendingRecompileFiles(appDir.resolve('build')).size() == 1

        when: 'the missing service method is added after restart without touching the interceptor again'
        String beforeFix = appLog.text
        writeIn(appDir, service('DevtoolsLater'), 'String one() { "one" }\n    String two() { "two" }')

        then: 'both the service and the previously refused interceptor reload in the new context'
        eventuallyIn(appLog) {
            String afterFix = appLog.text.substring(beforeFix.length())
            assert afterFix.contains('RELOADED DevtoolsLaterService')
            assert afterFix.contains('RELOADED DevtoolsLaterInterceptor')
        }
        runFrom(classesDir, appLog, 'DevtoolsLaterInterceptor') == 'two'
        pendingRecompileFiles(appDir.resolve('build')).isEmpty()

        when: 'a refused file is deleted instead of fixed and another file changes'
        File doomed = writeIn(appDir, interceptor('DeletedLater'), calling('DevtoolsLater', 'neverAdded'))
        eventuallyIn(appLog) { assert appLog.text.contains('Cannot find matching method demo.DevtoolsLaterService#neverAdded()') }
        assert pendingRecompileFiles(appDir.resolve('build')).size() == 1
        Files.delete(doomed.toPath())
        writeIn(appDir, service('UnrelatedValid'), 'String one() { "updated" }')

        then: 'the deleted entry is cleared and valid changes still reload cleanly'
        eventuallyIn(appLog) { assert appLog.text.contains('RELOADED UnrelatedValidService') }
        pendingRecompileFiles(appDir.resolve('build')).isEmpty()

        cleanup:
        stopProcess(restartProcess)
    }

    void 'alternating application and external-build exploded plugin edits retain project ownership across retries and restarts'() {
        given: 'an application with static compilation off and an inline plugin with an external build directory and static compilation on'
        Path isolatedRoot = Files.createTempDirectory(tempDir.toRealPath(), 'external-plugin-reload')
        Path appDir = Files.createDirectories(isolatedRoot.resolve('app'))
        Path appClasses = Files.createDirectories(appDir.resolve('build/classes/groovy/main'))
        Path pluginDir = Files.createDirectories(appDir.resolve('plugins/reports'))
        Path externalPluginBuild = Files.createDirectories(isolatedRoot.resolve('output/reports'))
        Path pluginClasses = Files.createDirectories(externalPluginBuild.resolve('classes/groovy/main'))
        File appLog = isolatedRoot.resolve('application.log').toFile()

        writeOptionsFile(appDir.resolve('build'), appDir, appClasses, [
                (BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'false',
                (BuildSettings.COMPILE_STATIC_SERVICES): 'false'
        ])
        writeOptionsFile(externalPluginBuild, pluginDir, pluginClasses, [
                (BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'true',
                (BuildSettings.COMPILE_STATIC_SERVICES): 'true'
        ])

        List<File> pluginSources = [
                writeIn(pluginDir, 'src/main/groovy/demo/ReportsGrailsPlugin.groovy', 'def version = "1.0"'),
                writeIn(pluginDir, service('Reports'), 'String one() { "one" }'),
                writeIn(pluginDir, interceptor('Reports'), calling('Reports', 'one'))
        ]
        compileGroovy(pluginClasses, pluginSources)
        Path pluginDescriptor = Files.createDirectories(pluginClasses.resolve('META-INF')).resolve('grails-plugin.xml')
        Files.writeString(pluginDescriptor, "<plugin name='reports' version='1.0'><type>demo.ReportsGrailsPlugin</type></plugin>")

        List<File> appSources = [
                writeIn(appDir, service('AppTrigger'), 'String one() { "one" }'),
                writeIn(appDir, interceptor('AppDynamic'), 'boolean before() { true }\n    def run() { "initial" }')
        ]
        compileGroovy(appClasses, appSources)
        Files.createDirectories(appDir.resolve('src/main/groovy/demo'))

        Process restartProcess = startRestartableApp(appDir, appLog, [appClasses, pluginClasses], 'AppTriggerService', ['reports'])
        eventuallyIn(appLog) { assert appLog.text.contains('WATCHING') }

        when: 'the plugin interceptor calls a not-yet-added plugin service method'
        writeIn(pluginDir, interceptor('Reports'), calling('Reports', 'two'))

        then: 'the external-build plugin enforces its own compileStatic=true option and does not fall back to plugins/reports/build'
        eventuallyIn(appLog) { assert appLog.text.contains('Cannot find matching method demo.ReportsService#two()') }
        !appLog.text.contains('RELOADED ReportsInterceptor')
        !Files.exists(pluginDir.resolve('build'))

        when: 'an application interceptor with a dynamic call is saved in the application'
        writeIn(appDir, interceptor('AppDynamic'), 'boolean before() { true }\n    def run() { "dynamic" }\n    def check() { Integer n = 5; n.noSuchMethodHere() }')

        then: 'the application compiles dynamically with interceptors=false while the retried plugin interceptor keeps its static ownership'
        eventuallyIn(appLog) { assert appLog.text.contains('RELOADED AppDynamicInterceptor') }
        !appLog.text.contains('RELOADED ReportsInterceptor')
        runFrom(appClasses, appLog, 'AppDynamicInterceptor') == 'dynamic'

        when: 'another valid application edit triggers a DevTools context restart while the plugin interceptor is still pending'
        writeIn(appDir, service('AppTrigger'), 'String one() { "trigger" }')

        then: 'the context restarts and the pending plugin interceptor remains refused'
        eventuallyIn(appLog) {
            assert appLog.text.contains('RELOADED AppTriggerService')
            assert appLog.text.contains('RESTARTED')
        }
        !appLog.text.contains('RELOADED ReportsInterceptor')

        when: 'the plugin service adds the missing method after the restart without touching ReportsInterceptor again'
        String beforePluginFix = appLog.text
        writeIn(pluginDir, service('Reports'), 'String one() { "one" }\n    String two() { "from-plugin" }')

        then: 'both plugin classes reload into the external classes directory and ReportsInterceptor runs against the updated service'
        eventuallyIn(appLog) {
            String afterPluginFix = appLog.text.substring(beforePluginFix.length())
            assert afterPluginFix.contains('RELOADED ReportsService')
            assert afterPluginFix.contains('RELOADED ReportsInterceptor')
        }
        !Files.exists(pluginDir.resolve('build'))
        runFrom(pluginClasses, appLog, 'ReportsInterceptor') == 'from-plugin'

        when: 'an application Java class calls the external-build plugin service loaded only on the restart classloader'
        writeIn(appDir, 'src/main/groovy/demo/PluginJavaCaller.java', 'public String run() { return new ReportsService().two(); }', 'public ')

        then: 'javac resolves the external plugin class directory from the context classloader and compiles the Java caller'
        eventuallyIn(appLog) { assert appLog.text.contains('RELOADED PluginJavaCaller') }
        runFrom([appClasses, pluginClasses], appLog, 'PluginJavaCaller') == 'from-plugin'

        cleanup:
        stopProcess(restartProcess)
    }

    private static String service(String name) {
        "grails-app/services/demo/${name}Service.groovy"
    }

    private static String interceptor(String name) {
        "grails-app/controllers/demo/${name}Interceptor.groovy"
    }

    private static String calling(String name, String method) {
        "${name}Service service = new ${name}Service()\n    boolean before() { true }\n    def run() { service.${method}() }"
    }

    private static void compileJava(Path classes, File... files) {
        javax.tools.JavaCompiler compiler = ToolProvider.systemJavaCompiler
        compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8).withCloseable { StandardJavaFileManager sfm ->
            List<String> options = ['-d', classes.toString(), '-classpath', [classes.toString(), System.getProperty('java.class.path')].join(File.pathSeparator)]
            assert compiler.getTask(null, sfm, null, options, null, sfm.getJavaFileObjects(files)).call()
        }
    }

    private File write(String path, String body, String modifier = '') {
        writeIn(application, path, body, modifier)
    }

    private static File writeIn(Path projectDir, String path, String body, String modifier = '') {
        Path source = projectDir.resolve(path)
        Files.createDirectories(source.parent)
        Files.writeString(source, "package demo;\n\n${modifier}class ${source.fileName.toString().replaceFirst(/\.\w+$/, '')} {\n    ${body}\n}\n")
        source.toFile()
    }

    private static void writeOptionsFile(Path buildDir, Path projectDir, Path classesDir, Map<String, String> optIns) {
        Files.createDirectories(buildDir)
        List<String> lines = [
                "${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${projectDir.toString().replace(File.separator, '/')}",
                "${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=${classesDir.toString().replace(File.separator, '/')}"
        ]*.toString()
        optIns.each { String key, String value -> lines.add("${key}=${value}".toString()) }
        Files.write(buildDir.resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE), lines)
    }

    private static void compileGroovy(Path classesDir, List<File> sources) {
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = classesDir.toFile()
        CompilationUnit unit = new CompilationUnit(configuration)
        unit.addSources(sources as File[])
        unit.compile()
    }

    private static Process startRestartableApp(Path appDir, File appLog, List<Path> classDirs,
            String restartTriggerClassName, List<String> extraPluginClassNames) {
        List<String> command = [
                Path.of(System.getProperty('java.home'), 'bin', 'java').toString(),
                "-D${Environment.KEY}=development".toString(),
                "-D${Environment.RELOAD_LOCATION}=${appDir}".toString(),
                "-D${BuildSettings.PROJECT_CLASSES_DIR}=build/classes/groovy/main".toString(),
                '-cp', System.getProperty('java.class.path'),
                RestartingReloadedApplication.name,
                classDirs*.toString().join(File.pathSeparator),
                restartTriggerClassName,
                extraPluginClassNames.join(',')
        ]
        new ProcessBuilder(command).directory(appDir.toFile()).redirectErrorStream(true).redirectOutput(appLog).start()
    }

    private static List<Path> pendingRecompileFiles(Path buildDir) {
        if (!Files.isDirectory(buildDir)) {
            return []
        }
        Files.list(buildDir).withCloseable { paths ->
            paths.filter { Path path ->
                String name = path.fileName.toString()
                name.startsWith('.grails-pending-recompile-') && !name.endsWith('.tmp')
            }.toList()
        }
    }

    private static void stopProcess(Process target) {
        target?.destroy()
        if (target && !target.waitFor(10, TimeUnit.SECONDS)) {
            target.destroyForcibly()
        }
    }

    /** What a class returns when it is run from the class files as they are now, by a class loader that never saw others. */
    private String run(String className) {
        runFrom(application.resolve('build/classes/groovy/main'), log, className)
    }

    private String runFrom(Path classesDir, File targetLog, String className) {
        runFrom([classesDir], targetLog, className)
    }

    private String runFrom(List<Path> classDirs, File targetLog, String className) {
        withLog(targetLog) {
            URL[] urls = classDirs.collect { Path dir -> dir.toUri().toURL() } as URL[]
            new URLClassLoader(urls, getClass().classLoader).withCloseable {
                it.loadClass("demo.${className}").getDeclaredConstructor().newInstance().run().toString()
            }
        }
    }

    private void eventually(Closure<?> conditions) {
        eventuallyIn(log, conditions)
    }

    private void eventuallyIn(File targetLog, Closure<?> conditions) {
        withLog(targetLog) { new PollingConditions(timeout: 45, delay: 0.2).eventually(conditions) }
    }

    private <T> T withLog(File targetLog, Closure<T> action) {
        try {
            action.call()
        }
        catch (Throwable e) {
            String content = targetLog.exists() ? targetLog.text.readLines().findAll { !it.startsWith('\tat ') }.takeRight(80).join('\n') : '<no log>'
            throw new AssertionError((Object) "${e}\n--- log of the application ---\n${content}".toString())
        }
    }
}

/** Fails the compilation the way the GORM query transformations do, with a message that has no file in it. */
@GroovyASTTransformationClass('org.grails.plugins.web.interceptors.UnlocatedErrorTransformation')
@interface Unlocated {
}

@GroovyASTTransformation(phase = CompilePhase.SEMANTIC_ANALYSIS)
class UnlocatedErrorTransformation implements ASTTransformation {

    @Override
    void visit(ASTNode[] nodes, SourceUnit source) {
        source.errorCollector.addErrorAndContinue(new SimpleMessage('an error without a location', source))
    }
}

class ReloadedApplication extends GrailsAutoConfiguration {

    static void main(String[] args) {
        // the class loader of the application keeps the classes as they were at the start
        args.each { String name -> Class.forName("demo.${name}").getDeclaredConstructor().newInstance() }
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery([ReloadObserverGrailsPlugin] as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        GrailsApp app = new GrailsApp(ReloadedApplication)
        app.webApplicationType = WebApplicationType.NONE
        app.addBootstrapRegistryInitializer { BootstrapRegistry registry ->
            registry.register(PluginDiscovery, BootstrapRegistry.InstanceSupplier.of(discovery))
        }
        app.run()
        println 'WATCHING'
        Thread.currentThread().join()
    }
}

class ReloadObserverGrailsPlugin extends Plugin {

    static volatile Runnable onRestartTrigger
    static volatile String restartTriggerClassName

    def version = '1.0'
    def watchedResources = [
            'file:./grails-app/services/**/*Service.groovy',
            'file:./grails-app/services/demo/*.java',
            'file:./grails-app/controllers/**/*Interceptor.groovy',
            'file:./src/main/groovy/demo/*.groovy',
            'file:./src/main/groovy/demo/*.java'
    ]

    @Override
    void onChange(Map<String, Object> event) {
        Object source = event.source
        String name = source instanceof Class ? ((Class<?>) source).simpleName : source?.toString()
        println "RELOADED ${name}"
        if (name && name == restartTriggerClassName && onRestartTrigger != null) {
            Runnable trigger = onRestartTrigger
            onRestartTrigger = null
            Thread.start('devtools-simulated-restart', trigger)
        }
    }
}

class RestartingReloadedApplication extends GrailsAutoConfiguration {

    static void main(String[] args) {
        URL[] urls = args[0].split(Pattern.quote(File.pathSeparator))
                .findAll { it }
                .collect { new File(it).toURI().toURL() } as URL[]
        String triggerClassName = args[1]
        List<String> extraPluginNames = args.length > 2 && args[2] ? args[2].split(',').toList() : []

        ClassLoader baseLoader = RestartingReloadedApplication.classLoader
        URLClassLoader firstLoader = new URLClassLoader(urls, baseLoader)
        ConfigurableApplicationContext firstContext = startContext(firstLoader, extraPluginNames)
        ReloadObserverGrailsPlugin.restartTriggerClassName = triggerClassName
        ReloadObserverGrailsPlugin.onRestartTrigger = {
            try {
                firstContext.close()
                firstLoader.close()
                URLClassLoader secondLoader = new URLClassLoader(urls, baseLoader)
                startContext(secondLoader, extraPluginNames)
                println 'RESTARTED'
            }
            catch (Throwable t) {
                t.printStackTrace()
            }
        }
        println 'WATCHING'
        Thread.currentThread().join()
    }

    private static ConfigurableApplicationContext startContext(ClassLoader classLoader, List<String> extraPluginNames) {
        Thread.currentThread().contextClassLoader = classLoader
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery([ReloadObserverGrailsPlugin] as Class<?>[])
        if (extraPluginNames) {
            Set<String> allowed = (['reloadObserver'] + extraPluginNames) as Set<String>
            discovery.loadPluginsFromClasspath = true
            discovery.pluginFilter = { List<PluginMetadata> plugins ->
                plugins.findAll { PluginMetadata metadata -> metadata.name in allowed }
            } as PluginFilter
        } else {
            discovery.loadPluginsFromClasspath = false
        }
        GrailsApp app = new GrailsApp(new DefaultResourceLoader(classLoader), RestartingReloadedApplication)
        app.webApplicationType = WebApplicationType.NONE
        app.addBootstrapRegistryInitializer { BootstrapRegistry registry ->
            registry.register(PluginDiscovery, BootstrapRegistry.InstanceSupplier.of(discovery))
        }
        app.run()
    }
}
