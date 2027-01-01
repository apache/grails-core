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

import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

import groovy.transform.CompileStatic

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent

import org.apache.grails.core.testing.support.LogCapture
import org.springframework.core.Ordered

import org.apache.grails.gradle.model.cli.ToolDescriptor
import org.grails.core.io.support.GrailsFactoriesLoader

import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

class ApplicationCommandProviderSpec extends Specification {

    @TempDir
    Path tempDir

    private ClassLoader originalContextClassLoader
    private URLClassLoader factoryClassLoader
    private URLClassLoader registryDefiningClassLoader
    private LogCapture logCapture

    def cleanup() {
        logCapture?.close()
        Thread.currentThread().contextClassLoader = originalContextClassLoader
        factoryClassLoader?.close()
        registryDefiningClassLoader?.close()
    }

    def "continues loading providers when one provider constructor fails"() {
        given:
        File metaInf = new File(tempDir.toFile(), 'META-INF')
        assert metaInf.mkdirs()
        new File(metaInf, 'grails-cli.factories').text = "${ApplicationCommandProvider.name}=${ThrowingCommandProvider.name},${TestCommandProvider.name}"
        originalContextClassLoader = Thread.currentThread().contextClassLoader
        factoryClassLoader = new URLClassLoader([tempDir.toUri().toURL()] as URL[], getClass().classLoader)
        Thread.currentThread().contextClassLoader = factoryClassLoader

        when:
        ApplicationCommand command = new ApplicationContextCommandRegistry().findCommand('provider-test')

        then:
        command instanceof ProviderTestCommand
    }

    def "instantiates the same provider class once across registry and context classloaders"() {
        given:
        ConstructorCountingCommandProvider.constructorCalls = 0
        File metaInf = new File(tempDir.toFile(), 'META-INF')
        assert metaInf.mkdirs()
        new File(metaInf, 'grails-cli.factories').text = "${ApplicationCommandProvider.name}=${ConstructorCountingCommandProvider.name}"
        originalContextClassLoader = Thread.currentThread().contextClassLoader
        factoryClassLoader = new URLClassLoader([tempDir.toUri().toURL()] as URL[], getClass().classLoader)
        Thread.currentThread().contextClassLoader = factoryClassLoader

        when:
        new ApplicationContextCommandRegistry()

        then:
        ConstructorCountingCommandProvider.constructorCalls == 1
    }

    def "instantiates a modern command once when distinct resources declare the same class"() {
        given:
        ConstructorCountingApplicationCommand.constructorCalls = 0
        URL firstPlugin = createFactoryJar(
                'first-counting-command.jar',
                'example.FirstFactory=example.FirstImplementation',
                "${ApplicationCommand.name}=${ConstructorCountingApplicationCommand.name}")
        URL secondPlugin = createFactoryJar(
                'second-counting-command.jar',
                'example.SecondFactory=example.SecondImplementation',
                "${ApplicationCommand.name}=${ConstructorCountingApplicationCommand.name}")
        useFactoryResources([firstPlugin, secondPlugin])

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.findCommand('counting-modern') instanceof ConstructorCountingApplicationCommand
        ConstructorCountingApplicationCommand.constructorCalls == 1
    }

    def "instantiates the same command class once across registry and context classloaders"() {
        given: 'a factories declaration reachable from the registry classloader and the context classloader'
        SharedCountingApplicationCommand.constructorCalls = 0
        URL plugin = createFactoryJar(
                'shared-counting-command.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ApplicationCommand.name}=${SharedCountingApplicationCommand.name}")
        // The registry scans its own defining classloader and then the thread context classloader.
        // Define the registry class in a loader that also carries the factories jar so the first
        // scan finds the declaration, and hand the same jar to the context classloader for the
        // second. The command class itself stays on the shared parent test classpath, so both
        // scans resolve the identical Class - the case that was previously constructed twice.
        registryDefiningClassLoader = new RegistryDefiningClassLoader([plugin] as URL[], getClass().classLoader)
        useFactoryResources([plugin])

        when: 'the singleton instance is read, since the eager @Singleton initializer constructs it'
        def registry = registryDefiningClassLoader
                .loadClass(ApplicationContextCommandRegistry.name)
                .instance

        then:
        registry.findCommand('counting-shared') instanceof SharedCountingApplicationCommand
        SharedCountingApplicationCommand.constructorCalls == 1
    }

    def "ordered modern commands win duplicate-name collisions"() {
        given:
        URL plugin = createFactoryJar(
                'ordered-command.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ApplicationCommand.name}=${AUnorderedCollisionCommand.name},${ZOrderedCollisionCommand.name}")
        useFactoryResources([plugin])

        expect:
        new ApplicationContextCommandRegistry().findCommand('ordered-collision') instanceof ZOrderedCollisionCommand
    }

    def "continues loading providers after a linkage error"() {
        given:
        URL plugin = createFactoryJar(
                'linkage-provider.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ApplicationCommandProvider.name}=${LinkageErrorCommandProvider.name},${TestCommandProvider.name}")
        useFactoryResources([plugin])

        when:
        ApplicationCommand command = new ApplicationContextCommandRegistry().findCommand('provider-test')

        then:
        command instanceof ProviderTestCommand
    }

    def "reports an application command load-time linkage error with its factory origin and continues discovery"() {
        given:
        URL plugin = createFactoryJar(
                'load-time-linkage-command.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ApplicationCommand.name}=missing.LinkageCommand,${ModernTestCommand.name}")
        useFactoryResources([plugin], false,
                ['missing.LinkageCommand': new NoClassDefFoundError('simulated missing command dependency')])
        logCapture = new LogCapture(ApplicationContextCommandRegistry)

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.findCommand('modern-test') instanceof ModernTestCommand
        List<ILoggingEvent> errors = logCapture.events.findAll { it.level == Level.ERROR }
        errors.any { it.formattedMessage.contains('missing.LinkageCommand') }
        errors.any { it.formattedMessage.contains('load-time-linkage-command.jar') }
        errors.any { it.formattedMessage.contains('report it to the Grails framework') }
    }

    @Unroll
    def "propagates load-time fatal error #failure.class.simpleName from application commands"() {
        given:
        URL plugin = createFactoryJar(
                'load-time-fatal-command.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ApplicationCommand.name}=missing.FatalCommand")
        useFactoryResources([plugin], false, ['missing.FatalCommand': failure])

        when:
        new ApplicationContextCommandRegistry()

        then:
        Throwable thrown = thrown(Throwable)
        thrown.is(failure)

        where:
        failure << [new StackOverflowError(), new OutOfMemoryError()]
    }

    def "reports a provider load-time linkage error with its factory origin and continues discovery"() {
        given:
        URL plugin = createFactoryJar(
                'load-time-linkage-provider.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ApplicationCommandProvider.name}=missing.LinkageProvider,${TestCommandProvider.name}")
        useFactoryResources([plugin], false,
                ['missing.LinkageProvider': new NoClassDefFoundError('simulated missing provider dependency')])
        logCapture = new LogCapture(ApplicationContextCommandRegistry)

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.findCommand('provider-test') instanceof ProviderTestCommand
        List<ILoggingEvent> errors = logCapture.events.findAll { it.level == Level.ERROR }
        errors.any { it.formattedMessage.contains('missing.LinkageProvider') }
        errors.any { it.formattedMessage.contains('load-time-linkage-provider.jar') }
        errors.any { it.formattedMessage.contains('report it to the Grails framework') }
    }

    @Unroll
    def "propagates load-time fatal error #failure.class.simpleName from command providers"() {
        given:
        URL plugin = createFactoryJar(
                'load-time-fatal-provider.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ApplicationCommandProvider.name}=missing.FatalProvider")
        useFactoryResources([plugin], false, ['missing.FatalProvider': failure])

        when:
        new ApplicationContextCommandRegistry()

        then:
        Throwable thrown = thrown(Throwable)
        thrown.is(failure)

        where:
        failure << [new StackOverflowError(), new OutOfMemoryError()]
    }

    @Unroll
    def "propagates direct fatal error #failure.class.simpleName from command providers"() {
        given:
        DirectFatalCommandProvider.failure = failure
        URL plugin = createFactoryJar(
                'direct-fatal-provider.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ApplicationCommandProvider.name}=${DirectFatalCommandProvider.name}")
        useFactoryResources([plugin])

        when:
        new ApplicationContextCommandRegistry()

        then:
        Throwable thrown = thrown(Throwable)
        thrown.is(failure)

        where:
        failure << [new StackOverflowError(), new OutOfMemoryError()]
    }

    @Unroll
    def "propagates reflection-wrapped fatal error #failure.class.simpleName from command provider constructors"() {
        given:
        ConstructorFatalCommandProvider.failure = failure
        URL plugin = createFactoryJar(
                'constructor-fatal-provider.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ApplicationCommandProvider.name}=${ConstructorFatalCommandProvider.name}")
        useFactoryResources([plugin])

        when:
        new ApplicationContextCommandRegistry()

        then:
        Throwable thrown = thrown(Throwable)
        thrown.is(failure)

        where:
        failure << [new StackOverflowError(), new OutOfMemoryError()]
    }

    def "says of each plugin with commands of Grails 7 once, by its jar, that Grails 10 does not run them, without loading them"() {
        given:
        URL firstPlugin = createFactoryJar('first-plugin.jar',
                'grails.dev.commands.ApplicationCommand=missing.FirstLegacyCommand')
        URL secondPlugin = createFactoryJar('second-plugin.jar',
                'grails.dev.commands.ApplicationCommand=missing.SecondLegacyCommand')
        useFactoryResources([firstPlugin, secondPlugin], true)
        logCapture = new LogCapture(ApplicationCommandDiagnostics)
        String first = tempDir.resolve('first-plugin.jar').toFile().path
        String second = tempDir.resolve('second-plugin.jar').toFile().path

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then: 'the hint has one line for each plugin, and names neither the bridge of Grails 8 and 9 nor how to turn it on'
        registry.missingCommandHint.readLines() == [
                "${first} has commands of Grails 7, which Grails 10 does not run: use a version of the plugin for Grails 10".toString(),
                "${second} has commands of Grails 7, which Grails 10 does not run: use a version of the plugin for Grails 10".toString(),
        ]
        !registry.missingCommandHint.contains('legacyCommandSupport')
        !((TrackingFactoryClassLoader) factoryClassLoader).legacyCommandClassLoaded

        and: 'and each is a warning of the log'
        logCapture.events.findAll { it.level == Level.WARN }*.formattedMessage == registry.missingCommandHint.readLines()
    }

    def "does not report legacy command diagnostics when no legacy factory key exists"() {
        given:
        URL plugin = createFactoryJar('modern-plugin.jar', 'example.OtherFactory=missing.OtherFactory')
        useFactoryResources([plugin])
        logCapture = new LogCapture(ApplicationCommandDiagnostics)

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.missingCommandHint == null
        !logCapture.events.any { it.formattedMessage.contains('has commands of Grails 7') }
    }

    def "reports a malformed factory resource and continues command discovery"() {
        given:
        String malformedFactory = 'grails.dev.commands.ApplicationCommand=' + '\\' + 'uInvalid'
        URL plugin = createFactoryJar('malformed-plugin.jar', malformedFactory)
        useFactoryResources([plugin])
        logCapture = new LogCapture(GrailsFactoriesLoader)

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.missingCommandHint == null
        noExceptionThrown()
        ILoggingEvent warning = logCapture.events.find {
            it.level == Level.WARN && it.formattedMessage.contains('malformed-plugin.jar')
        }
        warning.formattedMessage.contains('Unable to read factory declarations')
        warning.formattedMessage.contains('META-INF/grails.factories')

        and: 'the cause is reported, since it is what tells the user why the resource was dropped'
        warning.throwableProxy.className == IllegalArgumentException.name
        warning.throwableProxy.message.contains('Malformed')
    }

    def "reports a malformed cli factory resource without losing another plugin's modern commands"() {
        given:
        String malformedCliFactory = ApplicationCommand.name + '=' + '\\' + 'uInvalid'
        URL malformedPlugin = createFactoryJar(
                'malformed-cli-plugin.jar',
                'example.OtherFactory=example.OtherImplementation',
                malformedCliFactory)
        URL modernPlugin = createFactoryJar(
                'modern-command-plugin.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ApplicationCommand.name}=${ModernTestCommand.name}")
        useFactoryResources([malformedPlugin, modernPlugin])
        logCapture = new LogCapture(GrailsFactoriesLoader)

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.findCommand('modern-test') instanceof ModernTestCommand
        ILoggingEvent warning = logCapture.events.find {
            it.level == Level.WARN && it.formattedMessage.contains('malformed-cli-plugin.jar')
        }
        warning.formattedMessage.contains('Unable to read factory declarations')
        warning.formattedMessage.contains('META-INF/grails-cli.factories')

        and: 'the cause is reported, since it is what tells the user why the resource was dropped'
        warning.throwableProxy.className == IllegalArgumentException.name
        warning.throwableProxy.message.contains('Malformed')
    }

    def "continues command discovery when factory resources cannot be enumerated"() {
        given:
        originalContextClassLoader = Thread.currentThread().contextClassLoader
        factoryClassLoader = new ThrowingFactoryResourcesClassLoader(getClass().classLoader)
        Thread.currentThread().contextClassLoader = factoryClassLoader

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.missingCommandHint == null
        noExceptionThrown()
    }

    def "reports the factory resource URL as the plugin origin when the resource is not a jar"() {
        given:
        URL factoryResource = new URL(null, 'memory:legacy-plugin/META-INF/grails.factories',
                new FixedFactoryResourceUrlStreamHandler())
        originalContextClassLoader = Thread.currentThread().contextClassLoader
        factoryClassLoader = new FixedFactoryResourceClassLoader(factoryResource, getClass().classLoader)
        Thread.currentThread().contextClassLoader = factoryClassLoader
        logCapture = new LogCapture(ApplicationCommandDiagnostics)

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.missingCommandHint == 'memory:legacy-plugin/META-INF/grails.factories has commands of Grails 7, which Grails 10 does not run: ' +
                'use a version of the plugin for Grails 10'
        logCapture.events.any {
            it.level == Level.WARN && it.formattedMessage == registry.missingCommandHint
        }
    }

    def "a plugin of Grails 7 whose location is no URI, as a URL of a path with a space that is not escaped, is named by the URL of its factories"() {
        given: 'a directory whose URL is made as File.toURL() made one, with the space as it is'
        File plugin = new File(tempDir.toFile(), 'old plugin')
        new File(plugin, 'META-INF').mkdirs()
        new File(plugin, 'META-INF/grails.factories').text = 'grails.dev.commands.ApplicationCommand=missing.SpacedLegacyCommand'
        useFactoryResources([new URL("file:${plugin.absolutePath}/")])

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then: 'the URL as the JDK keeps it, which on Windows has the separators of the path as slashes'
        registry.missingCommandHint == "file:${plugin.absolutePath.replace('\\', '/')}/META-INF/grails.factories has commands of Grails 7, which Grails 10 does not run: " +
                'use a version of the plugin for Grails 10'
        !((TrackingFactoryClassLoader) factoryClassLoader).legacyCommandClassLoaded
    }

    def "does not report legacy command diagnostics when a provider handles the factory key"() {
        given:
        URL plugin = createFactoryJar(
                'supported-plugin.jar',
                'grails.dev.commands.ApplicationCommand=missing.SupportedLegacyCommand',
                "${ApplicationCommandProvider.name}=${DiagnosticSupportCommandProvider.name}")
        useFactoryResources([plugin])
        logCapture = new LogCapture(ApplicationCommandDiagnostics)

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.missingCommandHint == null
        !logCapture.events.any { it.formattedMessage.contains('has commands of Grails 7') }
    }

    def "does not report missing support when a factory-key provider fails to contribute commands"() {
        given:
        URL plugin = createFactoryJar(
                'failing-supported-plugin.jar',
                'grails.dev.commands.ApplicationCommand=missing.SupportedLegacyCommand',
                "${ApplicationCommandProvider.name}=${ThrowingDiagnosticSupportCommandProvider.name}")
        useFactoryResources([plugin])
        logCapture = new LogCapture(ApplicationCommandDiagnostics)

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.missingCommandHint == null
        !logCapture.events.any { it.formattedMessage.contains('has commands of Grails 7') }
    }

    @Unroll
    def "a command is found by the name it gives itself, as in Grails 9, and by the name its class gives, which the build lists it by, when no command gives itself that name: #lookedFor"() {
        given: 'commands of a companion of Grails 9, without descriptors, whose names are not the names their classes give'
        URL plugin = createFactoryJar(
                'class-named-commands.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ApplicationCommand.name}=${AUnorderedCollisionCommand.name},${ZOrderedCollisionCommand.name}," +
                        "${ClassGivenCommand.name},${RunsAsClassGivenCommand.name}")
        useFactoryResources([plugin])

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.findCommand(lookedFor)?.getClass() == found

        and: 'where the name the catalog lists for one class runs another, that is said, and nowhere else'
        registry.conflictOf(lookedFor) == (conflict == null ? null : conflict.toString())

        where: 'the name a class gives, the one the catalog lists the command by, is the name of Grails 9: ClassGivenCommand is class-given'
        lookedFor                                                              || found                      | conflict
        'ordered-collision'                                                    || ZOrderedCollisionCommand   | null
        ToolDescriptor.commandConventionName(ZOrderedCollisionCommand.name)   || ZOrderedCollisionCommand   | null
        ToolDescriptor.commandConventionName(AUnorderedCollisionCommand.name) || AUnorderedCollisionCommand | null
        'something-else'                                                       || ClassGivenCommand          | null
        'class-given'                                                          || RunsAsClassGivenCommand    | "class-given is listed for ${ClassGivenCommand.name}, and ${RunsAsClassGivenCommand.name} gives itself that name: ${RunsAsClassGivenCommand.name} runs"
        'runs-as-class-given'                                                  || RunsAsClassGivenCommand    | null
        'no-such-command'                                                      || null                       | null
    }

    def "a class registered as a tool that is no tool is not made, and is passed over with a warning that names it and its jar"() {
        given:
        NotATool.constructorCalls = 0
        URL plugin = createFactoryJar(
                'not-a-tool.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ToolDescriptor.FACTORIES_KEY_TOOL}=${NotATool.name},${ModernTestCommand.name}")
        useFactoryResources([plugin])
        logCapture = new LogCapture(ApplicationContextCommandRegistry)

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then: 'the other tool of the jar is there'
        registry.findCommand('modern-test') instanceof ModernTestCommand
        NotATool.constructorCalls == 0

        and:
        List<ILoggingEvent> warnings = logCapture.events.findAll { it.level == Level.WARN && it.formattedMessage.contains(NotATool.name) }
        warnings.size() == 1
        warnings[0].formattedMessage.startsWith("Failed to load application command '${NotATool.name}' declared in 'jar:")
        warnings[0].formattedMessage.contains('not-a-tool.jar!/META-INF/grails-cli.factories')
        warnings[0].throwableProxy.className == IllegalArgumentException.name
        warnings[0].throwableProxy.message == "Class [${NotATool.name}] is not assignable to [${GrailsTool.name}]"
    }

    def "a class loader whose registrations cannot be listed is passed over with a warning, and the tools of the class loader of the registry are found"() {
        given: 'a context class loader that has a jar of a tool, and cannot list what is registered'
        URL plugin = createFactoryJar(
                'unlisted.jar',
                'example.OtherFactory=example.OtherImplementation',
                "${ToolDescriptor.FACTORIES_KEY_TOOL}=${ModernTestCommand.name}")
        originalContextClassLoader = Thread.currentThread().contextClassLoader
        factoryClassLoader = new UnlistableCliFactoriesClassLoader([plugin] as URL[], getClass().classLoader)
        Thread.currentThread().contextClassLoader = factoryClassLoader
        logCapture = new LogCapture(ApplicationContextCommandRegistry)

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then: 'the tool of grails-core is found, and the tool of the jar is not'
        registry.findCommand('config-report') instanceof ConfigReportTool
        registry.findCommand('modern-test') == null

        and: 'what was not listed is said, of the tools and of the providers'
        logCapture.events.findAll { it.level == Level.WARN }*.formattedMessage.findAll { it.contains(factoryClassLoader.toString()) } == [
                "Unable to enumerate application command factories; skipping classloader ${factoryClassLoader}.".toString(),
                "Unable to enumerate application command provider factories; skipping classloader ${factoryClassLoader}.".toString(),
        ]
    }

    @Unroll
    def "a tool whose descriptor #what is listed #listed, and is found by the name it gives itself"() {
        given: 'a tool of a directory of the class path, which gives itself a name of its own'
        Path classes = tempDir.resolve('classes')
        if (descriptor != null) {
            Files.createDirectories(classes.resolve(ToolDescriptor.DIRECTORY))
            Files.write(classes.resolve(ToolDescriptor.location(className)), descriptor)
        }
        Class<?> tool = useToolsOf(classes, [(className): 'given-by-itself'])[0]

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.findCommand('given-by-itself')?.getClass() == tool
        registry.findCommand(ToolDescriptor.conventionName(className))?.getClass() == (byItsClass ? tool : null)

        where:
        what                                                        | className                 | descriptor                                   || byItsClass
        'is not there'                                              | 'example.CatalogedTool'   | null                                         || true
        'is no JSON'                                                | 'example.CatalogedTool'   | 'no descriptor'.getBytes('UTF-8')            || false
        'has more bytes than one can'                               | 'example.CatalogedTool'   | ('{' * (ToolDescriptor.MAX_BYTES + 1)).bytes || false
        'cannot be looked for, since the name of its class is not ASCII' | 'example.KatalogÜberTool' | null                         || true

        listed = byItsClass ? 'by the name its class gives' : 'by no name'
    }

    @Unroll
    def "a name the classes of two tools give is listed for neither, and runs #runs"() {
        given: 'two tools of other packages whose classes give one name, report, and that give themselves names of their own'
        Map<String, String> tools = ['example.one.ReportTool': 'first-report', 'example.two.ReportTool': 'second-report']
        if (named) {
            tools['example.three.Reporter'] = 'report'
        }
        List<Class<?>> made = useToolsOf(tempDir.resolve('classes'), tools)

        when:
        ApplicationContextCommandRegistry registry = new ApplicationContextCommandRegistry()

        then:
        registry.findCommand('report')?.getClass()?.name == (named ? 'example.three.Reporter' : null)
        registry.conflictOf('report') == null

        and: 'each of the two is found by the name it gives itself'
        registry.findCommand('first-report').getClass() == made[0]
        registry.findCommand('second-report').getClass() == made[1]

        where:
        named << [false, true]

        runs = named ? 'the tool that gives itself that name' : 'none'
    }

    // Standalone tools, by their classes and the names they give themselves, compiled into a class loader that has the
    // directory of the class path given, which registers them under the key of the tool contract; the class loader is the
    // context class loader of the thread
    private List<Class<?>> useToolsOf(Path classes, Map<String, String> tools) {
        Files.createDirectories(classes.resolve('META-INF'))
        // a factories file is read as ISO 8859-1, so a name that is not ASCII is written escaped, as a build writes it
        String registered = tools.keySet().collect { String className ->
            className.collect { String character -> character < ' ' || character > '~' ? String.format('\\u%04x', (int) character.charAt(0)) : character }.join('')
        }.join(',')
        Files.writeString(classes.resolve('META-INF/grails-cli.factories'), "${ToolDescriptor.FACTORIES_KEY_TOOL}=${registered}\n")
        originalContextClassLoader = Thread.currentThread().contextClassLoader
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        factoryClassLoader = loader
        loader.addURL(classes.toUri().toURL())
        List<Class<?>> made = tools.collect { String className, String name ->
            int dot = className.lastIndexOf('.')
            loader.parseClass("""package ${className.substring(0, dot)}
                class ${className.substring(dot + 1)} implements org.apache.grails.core.cli.StandaloneTool {
                    String getName() { '${name}' }
                    boolean handle(org.apache.grails.core.cli.ExecutionContext executionContext) { true }
                }
            """)
        }
        Thread.currentThread().contextClassLoader = loader
        made
    }

    private URL createFactoryJar(String name, String legacyFactories, String cliFactories = null) {
        Path jar = tempDir.resolve(name)
        new JarOutputStream(Files.newOutputStream(jar)).withCloseable { JarOutputStream output ->
            writeEntry(output, 'META-INF/grails.factories', legacyFactories)
            if (cliFactories != null) {
                writeEntry(output, 'META-INF/grails-cli.factories', cliFactories)
            }
        }
        jar.toUri().toURL()
    }

    private static void writeEntry(JarOutputStream output, String name, String content) {
        output.putNextEntry(new JarEntry(name))
        output.write(content.getBytes('UTF-8'))
        output.closeEntry()
    }

    private void useFactoryResources(
            List<URL> resources,
            boolean duplicateResources = false,
            Map<String, Throwable> loadFailures = [:]) {
        originalContextClassLoader = Thread.currentThread().contextClassLoader
        factoryClassLoader = new TrackingFactoryClassLoader(
                resources as URL[], getClass().classLoader, duplicateResources, loadFailures)
        // Bootstrap loadClass before the loader becomes the context classloader: the JDK bean
        // introspector resolves *BeanInfo classes through the context classloader, and a
        // first-ever invocation of this Groovy-compiled loadClass in the middle of that lookup
        // triggers Groovy class initialization that recurses into the same lookup and dies with
        // a ClassCircularityError.
        factoryClassLoader.loadClass(Object.name)
        Thread.currentThread().contextClassLoader = factoryClassLoader
    }

}

class ThrowingCommandProvider implements ApplicationCommandProvider {

    ThrowingCommandProvider() {
        throw new RuntimeException('boom')
    }

    @Override
    void contributeCommands(ClassLoader registryClassLoader, ClassLoader contextClassLoader, ApplicationCommandRegistrar registrar) {
    }
}

class TestCommandProvider implements ApplicationCommandProvider {

    @Override
    void contributeCommands(ClassLoader registryClassLoader, ClassLoader contextClassLoader, ApplicationCommandRegistrar registrar) {
        registrar.register(new ProviderTestCommand())
    }
}

class ProviderTestCommand implements ApplicationCommand {

    @Override
    String getName() {
        'provider-test'
    }

    @Override
    boolean handle(ExecutionContext executionContext) {
        true
    }
}

class ModernTestCommand implements ApplicationCommand {

    @Override
    String getName() {
        'modern-test'
    }

    @Override
    String getDescription() {
        'Modern test command'
    }

    @Override
    boolean handle(ExecutionContext executionContext) {
        true
    }
}

class ConstructorCountingApplicationCommand implements ApplicationCommand {

    static int constructorCalls

    ConstructorCountingApplicationCommand() {
        constructorCalls++
    }

    @Override
    String getName() {
        'counting-modern'
    }

    @Override
    boolean handle(ExecutionContext executionContext) {
        true
    }
}

class SharedCountingApplicationCommand implements ApplicationCommand {

    static int constructorCalls

    SharedCountingApplicationCommand() {
        constructorCalls++
    }

    @Override
    String getName() {
        'counting-shared'
    }

    @Override
    boolean handle(ExecutionContext executionContext) {
        true
    }
}

class AUnorderedCollisionCommand implements ApplicationCommand {

    @Override
    String getName() {
        'ordered-collision'
    }

    @Override
    boolean handle(ExecutionContext executionContext) {
        true
    }
}

// runs as something-else; the name its class gives is the name of another command
class ClassGivenCommand implements ApplicationCommand {

    @Override
    String getName() {
        'something-else'
    }

    @Override
    boolean handle(ExecutionContext executionContext) {
        true
    }
}

class RunsAsClassGivenCommand implements ApplicationCommand {

    @Override
    String getName() {
        'class-given'
    }

    @Override
    boolean handle(ExecutionContext executionContext) {
        true
    }
}

class ZOrderedCollisionCommand implements ApplicationCommand, Ordered {

    @Override
    int getOrder() {
        Ordered.HIGHEST_PRECEDENCE
    }

    @Override
    String getName() {
        'ordered-collision'
    }

    @Override
    boolean handle(ExecutionContext executionContext) {
        true
    }
}

class ConstructorCountingCommandProvider implements ApplicationCommandProvider {

    static int constructorCalls

    ConstructorCountingCommandProvider() {
        constructorCalls++
    }

    @Override
    void contributeCommands(ClassLoader registryClassLoader, ClassLoader contextClassLoader, ApplicationCommandRegistrar registrar) {
    }
}

class LinkageErrorCommandProvider implements ApplicationCommandProvider {

    LinkageErrorCommandProvider() {
        throw new NoClassDefFoundError('simulated missing provider dependency')
    }

    @Override
    void contributeCommands(ClassLoader registryClassLoader, ClassLoader contextClassLoader, ApplicationCommandRegistrar registrar) {
    }
}

class DirectFatalCommandProvider implements ApplicationCommandProvider {

    static Throwable failure

    @Override
    void contributeCommands(ClassLoader registryClassLoader, ClassLoader contextClassLoader, ApplicationCommandRegistrar registrar) {
        throw failure
    }
}

class ConstructorFatalCommandProvider implements ApplicationCommandProvider {

    static Throwable failure

    ConstructorFatalCommandProvider() {
        throw failure
    }

    @Override
    void contributeCommands(ClassLoader registryClassLoader, ClassLoader contextClassLoader, ApplicationCommandRegistrar registrar) {
    }
}

class DiagnosticSupportCommandProvider implements ApplicationCommandFactoryKeyProvider {

    @Override
    Collection<String> getHandledFactoryKeys() {
        ['grails.dev.commands.ApplicationCommand']
    }

    @Override
    void contributeCommands(ClassLoader registryClassLoader, ClassLoader contextClassLoader, ApplicationCommandRegistrar registrar) {
    }
}

class ThrowingDiagnosticSupportCommandProvider extends DiagnosticSupportCommandProvider {

    @Override
    void contributeCommands(ClassLoader registryClassLoader, ClassLoader contextClassLoader, ApplicationCommandRegistrar registrar) {
        throw new IllegalStateException('boom')
    }
}

@CompileStatic
class TrackingFactoryClassLoader extends URLClassLoader {

    private final boolean duplicateResources
    private final Map<String, Throwable> loadFailures
    private boolean legacyCommandClassLoaded

    TrackingFactoryClassLoader(
            URL[] urls,
            ClassLoader parent,
            boolean duplicateResources,
            Map<String, Throwable> loadFailures) {
        super(urls, parent)
        this.duplicateResources = duplicateResources
        this.loadFailures = loadFailures
    }

    @Override
    Enumeration<URL> getResources(String name) throws IOException {
        List<URL> resources = Collections.list(super.getResources(name))
        if (duplicateResources && name == 'META-INF/grails.factories') {
            resources.addAll(new ArrayList<>(resources))
        }
        Collections.enumeration(resources)
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        Throwable failure = loadFailures[name]
        if (failure != null) {
            throw failure
        }
        if (name.startsWith('missing.')) {
            legacyCommandClassLoaded = true
        }
        super.loadClass(name, resolve)
    }

    boolean isLegacyCommandClassLoaded() {
        legacyCommandClassLoaded
    }
}

/**
 * Defines {@link ApplicationContextCommandRegistry} (and its generated inner classes) itself, so
 * that the registry's own classloader sees the factory jars handed to this loader. The
 * package-scoped {@link ApplicationCommandDiagnostics} collaborator must be defined alongside it,
 * since package-private access does not cross classloaders. Everything else - including the
 * command classes the factories declare - delegates to the parent test classpath, which is what
 * makes the same command Class reachable through two distinct classloaders.
 */
@CompileStatic
class RegistryDefiningClassLoader extends URLClassLoader {

    private static final List<String> CHILD_FIRST_CLASSES =
            [ApplicationContextCommandRegistry.name, ApplicationCommandDiagnostics.name].asImmutable()

    RegistryDefiningClassLoader(URL[] urls, ClassLoader parent) {
        super(urls, parent)
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        // Deliberately free of closures and other Groovy runtime dispatch: this runs in the middle
        // of classloading, where triggering metaclass initialization recurses into this method.
        if (childFirst(name)) {
            Class<?> loaded = findLoadedClass(name)
            if (loaded == null) {
                byte[] classBytes = readParentClassBytes(name)
                loaded = defineClass(name, classBytes, 0, classBytes.length)
            }
            if (resolve) {
                resolveClass(loaded)
            }
            return loaded
        }
        super.loadClass(name, resolve)
    }

    private byte[] readParentClassBytes(String name) throws ClassNotFoundException {
        InputStream input = parent.getResourceAsStream(name.replace('.', '/') + '.class')
        if (input == null) {
            throw new ClassNotFoundException(name)
        }
        try {
            input.readAllBytes()
        }
        finally {
            input.close()
        }
    }

    private static boolean childFirst(String name) {
        for (String childFirstClass : CHILD_FIRST_CLASSES) {
            if (name == childFirstClass || name.startsWith(childFirstClass + '$')) {
                return true
            }
        }
        false
    }
}

@CompileStatic
class ThrowingFactoryResourcesClassLoader extends URLClassLoader {

    ThrowingFactoryResourcesClassLoader(ClassLoader parent) {
        super([] as URL[], parent)
    }

    @Override
    Enumeration<URL> getResources(String name) throws IOException {
        if (name == 'META-INF/grails.factories') {
            throw new AssertionError('unavailable')
        }
        super.getResources(name)
    }
}

@CompileStatic
class FixedFactoryResourceClassLoader extends URLClassLoader {

    private final URL factoryResource

    FixedFactoryResourceClassLoader(URL factoryResource, ClassLoader parent) {
        super([] as URL[], parent)
        this.factoryResource = factoryResource
    }

    @Override
    Enumeration<URL> getResources(String name) throws IOException {
        name == 'META-INF/grails.factories' ?
                Collections.enumeration([factoryResource]) : super.getResources(name)
    }
}

@CompileStatic
class FixedFactoryResourceUrlStreamHandler extends URLStreamHandler {

    @Override
    protected URLConnection openConnection(URL url) throws IOException {
        new URLConnection(url) {
            @Override
            void connect() {
            }

            @Override
            InputStream getInputStream() {
                new ByteArrayInputStream(
                        'grails.dev.commands.ApplicationCommand=missing.LegacyCommand'.getBytes('UTF-8'))
            }
        }
    }
}

// registered as a tool, which it is not
class NotATool {

    static int constructorCalls

    NotATool() {
        constructorCalls++
    }
}

// a class loader that cannot list the registrations of the command line, as one whose jar cannot be read
@CompileStatic
class UnlistableCliFactoriesClassLoader extends URLClassLoader {

    UnlistableCliFactoriesClassLoader(URL[] urls, ClassLoader parent) {
        super(urls, parent)
    }

    @Override
    Enumeration<URL> getResources(String name) throws IOException {
        if (name == GrailsFactoriesLoader.CLI_FACTORIES_RESOURCE_LOCATION) {
            throw new IOException('the registrations cannot be listed')
        }
        super.getResources(name)
    }

    @Override
    String toString() {
        'UnlistableCliFactoriesClassLoader'
    }
}
