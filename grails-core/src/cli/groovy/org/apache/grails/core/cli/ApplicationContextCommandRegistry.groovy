/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.grails.core.cli

import java.lang.reflect.InvocationTargetException

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import org.springframework.core.OrderComparator
import org.springframework.util.ClassUtils

import org.apache.grails.gradle.model.cli.ToolDescriptor
import org.grails.core.io.support.GrailsFactoriesLoader

/**
 * A registry of {@link org.apache.grails.core.cli.GrailsTool} instances: how a runner or a test finds a tool by its name.
 *
 * <p>The tools are the classes {@code META-INF/grails-cli.factories} of the class path registers under the key
 * {@code org.apache.grails.core.cli.GrailsTool}, which the compiler writes, or under the key
 * {@code org.apache.grails.core.cli.ApplicationCommand}, which the companions of Grails 8 and 9 have; a class registered
 * under both, or by more than one resource, is made once. Commands of Grails 7 are not run: the registry only says
 * which plugins have them ({@link #getMissingCommandHint()}). How a tool is found by its name is
 * {@link #findCommand}.</p>
 *
 * @since 3.0
 */
@Slf4j
@CompileStatic
@Singleton(strict = false)
class ApplicationContextCommandRegistry {

    private final Map<String, GrailsTool> commands = [:]
    // every command made, by its class, also one whose name another command has
    private final Map<Class<?>, GrailsTool> madeCommands = new LinkedHashMap<>()
    // the classes registered under the key of the tool contract, which are named as tools when they have no descriptor
    private final Set<Class<?>> registeredAsTools = new HashSet<>()
    private final String missingCommandHint
    private volatile Listing listing

    ApplicationContextCommandRegistry() {
        ClassLoader registryClassLoader = ApplicationContextCommandRegistry.classLoader
        ClassLoader contextClassLoader = Thread.currentThread().contextClassLoader

        addApplicationCommands(registryClassLoader, contextClassLoader)

        Set<String> handledFactoryKeys = loadCommandProviders(registryClassLoader, contextClassLoader)
        missingCommandHint = ApplicationCommandDiagnostics.detectMissingCommandHint(
                registryClassLoader, contextClassLoader, handledFactoryKeys)
    }

    private void addApplicationCommands(ClassLoader registryClassLoader, ClassLoader contextClassLoader) {
        Map<Class<? extends GrailsTool>, String> commandOrigins = new LinkedHashMap<>()
        addApplicationCommandClasses(commandOrigins, registeredAsTools, registryClassLoader)

        // If this is reflectively loaded from the delegating cli, we need to make sure the context class loader is
        // also used to pull any commands that are loaded from the gradle classpath. The classes are collected before
        // any of them is instantiated: a class reachable through both classloaders would otherwise be instantiated
        // twice (its constructor may have side effects) just to be discarded on the name-collision check below.
        if (contextClassLoader != null && contextClassLoader != registryClassLoader) {
            addApplicationCommandClasses(commandOrigins, registeredAsTools, contextClassLoader)
        }

        List<GrailsTool> discoveredCommands = []
        for (Map.Entry<Class<? extends GrailsTool>, String> entry : commandOrigins) {
            try {
                discoveredCommands.add(instantiate(entry.key))
            }
            catch (LinkageError e) {
                rethrowIfFatal(e)
                log.error('Unable to link application command \'{}\' declared in \'{}\'. This is a Grails binary-compatibility issue; please report it to the Grails framework. The command is unavailable.',
                        entry.key.name, entry.value, e)
            }
            catch (Throwable e) {
                rethrowIfFatal(e)
                log.warn('Failed to load application command \'{}\' declared in \'{}\'; skipping it.',
                        entry.key.name, entry.value, e)
            }
        }

        discoveredCommands.sort { GrailsTool first, GrailsTool second ->
            first.class.name <=> second.class.name
        }
        OrderComparator.sort(discoveredCommands)
        for (GrailsTool command : discoveredCommands) {
            madeCommands.putIfAbsent(commandClass(command), command)
            if (!commands.containsKey(command.name)) {
                commands[command.name] = command
            }
        }
    }

    private static void addApplicationCommandClasses(
            Map<Class<? extends GrailsTool>, String> commandOrigins,
            Set<Class<?>> registeredAsTools,
            ClassLoader classLoader) {
        // a tool is registered under the key of the tool contract, and by a companion of Grails 8 or 9 under the key of the command contract
        Map<String, String> declaredOrigins = new LinkedHashMap<>()
        Set<String> toolKeyed = new HashSet<>()
        for (String key : ToolDescriptor.FACTORIES_KEYS) {
            Map<String, List<String>> declarations
            try {
                declarations = GrailsFactoriesLoader.loadFactoryDeclarations(
                        key, classLoader, GrailsFactoriesLoader.CLI_FACTORIES_RESOURCE_LOCATION)
            }
            catch (Throwable e) {
                rethrowIfFatal(e)
                log.warn('Unable to enumerate application command factories; skipping classloader {}.', classLoader, e)
                return
            }
            for (Map.Entry<String, List<String>> entry : declarations) {
                for (String commandName : entry.value) {
                    declaredOrigins.putIfAbsent(commandName, entry.key)
                    if (key == ToolDescriptor.FACTORIES_KEY_TOOL) {
                        toolKeyed << commandName
                    }
                }
            }
        }

        for (Map.Entry<String, String> entry : declaredOrigins) {
            try {
                Class<?> commandClass = ClassUtils.forName(entry.key, classLoader)
                if (!GrailsTool.isAssignableFrom(commandClass)) {
                    throw new IllegalArgumentException(
                            "Class [${entry.key}] is not assignable to [${GrailsTool.name}]")
                }
                commandOrigins.putIfAbsent((Class<? extends GrailsTool>) commandClass, entry.value)
                if (toolKeyed.contains(entry.key)) {
                    registeredAsTools << commandClass
                }
            }
            catch (LinkageError e) {
                rethrowIfFatal(e)
                log.error('Unable to link application command \'{}\' declared in \'{}\'. This is a Grails binary-compatibility issue; please report it to the Grails framework. The command is unavailable.',
                        entry.key, entry.value, e)
            }
            catch (Throwable e) {
                rethrowIfFatal(e)
                log.warn('Failed to load application command \'{}\' declared in \'{}\'; skipping it.',
                        entry.key, entry.value, e)
            }
        }
    }

    private Set<String> loadCommandProviders(ClassLoader registryClassLoader, ClassLoader contextClassLoader) {
        Set<Class<? extends ApplicationCommandProvider>> providerClasses = new LinkedHashSet<>()
        addCommandProviderClasses(providerClasses, registryClassLoader)
        if (contextClassLoader != null && contextClassLoader != registryClassLoader) {
            addCommandProviderClasses(providerClasses, contextClassLoader)
        }

        ApplicationCommandRegistrar registrar = new ApplicationCommandRegistrar() {
            @Override
            String register(ApplicationCommand command) {
                madeCommands.putIfAbsent(commandClass(command), command)
                String name = command.name
                if (commands.containsKey(name)) {
                    return null
                }
                commands[name] = command
                name
            }
        }

        Set<String> handledFactoryKeys = new LinkedHashSet<>()
        for (Class<? extends ApplicationCommandProvider> providerClass : providerClasses) {
            try {
                ApplicationCommandProvider provider = instantiate(providerClass)
                if (provider instanceof ApplicationCommandFactoryKeyProvider) {
                    handledFactoryKeys.addAll(((ApplicationCommandFactoryKeyProvider) provider).handledFactoryKeys)
                }
                provider.contributeCommands(registryClassLoader, contextClassLoader, registrar)
            }
            catch (LinkageError e) {
                rethrowIfFatal(e)
                log.error('Unable to link application command provider \'{}\' from \'{}\'. This is a Grails binary-compatibility issue; please report it to the Grails framework. The provider is unavailable.',
                        providerClass.name, codeSourceLocation(providerClass), e)
            }
            catch (Throwable e) {
                rethrowIfFatal(e)
                log.warn('Failed to load application commands from provider \'{}\'; skipping it.', providerClass.name, e)
            }
        }
        handledFactoryKeys
    }

    private static void addCommandProviderClasses(
            Set<Class<? extends ApplicationCommandProvider>> providerClasses,
            ClassLoader classLoader) {
        Map<String, List<String>> declarations
        try {
            declarations = GrailsFactoriesLoader.loadFactoryDeclarations(
                    ApplicationCommandProvider, classLoader, GrailsFactoriesLoader.CLI_FACTORIES_RESOURCE_LOCATION)
        }
        catch (Throwable e) {
            rethrowIfFatal(e)
            log.warn('Unable to enumerate application command provider factories; skipping classloader {}.',
                    classLoader, e)
            return
        }

        for (Map.Entry<String, List<String>> entry : declarations) {
            for (String providerName : entry.value) {
                try {
                    Class<?> providerClass = ClassUtils.forName(providerName, classLoader)
                    if (!ApplicationCommandProvider.isAssignableFrom(providerClass)) {
                        throw new IllegalArgumentException(
                                "Class [${providerName}] is not assignable to [${ApplicationCommandProvider.name}]")
                    }
                    providerClasses.add((Class<? extends ApplicationCommandProvider>) providerClass)
                }
                catch (LinkageError e) {
                    rethrowIfFatal(e)
                    log.error('Unable to link application command provider \'{}\' declared in \'{}\'. This is a Grails binary-compatibility issue; please report it to the Grails framework. The provider is unavailable.',
                            providerName, entry.key, e)
                }
                catch (Throwable e) {
                    rethrowIfFatal(e)
                    log.warn('Failed to load application command provider \'{}\' declared in \'{}\'; skipping it.',
                            providerName, entry.key, e)
                }
            }
        }
    }

    private static <T> T instantiate(Class<? extends T> type) {
        try {
            type.getDeclaredConstructor().newInstance()
        }
        catch (InvocationTargetException e) {
            Throwable cause = e.cause
            rethrowIfFatal(cause)
            if (cause instanceof LinkageError) {
                throw (LinkageError) cause
            }
            throw e
        }
    }

    private static void rethrowIfFatal(Throwable e) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>())
        Throwable current = e
        while (current != null && seen.add(current)) {
            if (current instanceof VirtualMachineError) {
                throw (VirtualMachineError) current
            }
            current = current.cause
        }
    }

    private static String codeSourceLocation(Class<?> type) {
        type.protectionDomain?.codeSource?.location?.toExternalForm() ?: 'unknown'
    }

    Collection<GrailsTool> findCommands() {
        commands.values()
    }

    /**
     * Finds a command by its name, in this order:
     * <ol>
     *   <li>the tool whose descriptor gives the name, which the compiler of this version writes and
     *       the catalog of the commands of a build lists the tool by, when one tool's descriptor gives it;</li>
     *   <li>the command that has the name when it is made, as Grails 8 and 9 found a command: of several
     *       commands that have it, the first in their order;</li>
     *   <li>the command without a descriptor whose class name gives the name, which the catalog lists it by
     *       ({@link ToolDescriptor#registeredName}: {@code ImportDataCommand} is {@code import-data}), when
     *       no command has that name when it is made and one class gives it.</li>
     * </ol>
     * A name the catalog lists for one class can so run another, a command that gives itself that
     * name; {@link #conflictOf} says so in one line, which the runners print.
     *
     * @param name the name of the command
     * @return the command, or {@code null} when no command has the name or is listed by it
     */
    GrailsTool findCommand(String name) {
        Listing listed = listing()
        List<GrailsTool> described = listed.described.get(name)
        if (described != null && described.size() == 1) {
            return described[0]
        }
        GrailsTool named = commands[name]
        if (named != null) {
            return named
        }
        List<GrailsTool> classGiven = listed.classGiven.get(name)
        classGiven != null && classGiven.size() == 1 ? classGiven[0] : null
    }

    /**
     * Says, of a name the catalog of the commands of a build lists for one class and another command
     * gives itself when it is made, which of the two {@link #findCommand} runs for it.
     *
     * @param name the name of a command
     * @return one line that names both classes and the one that runs, or {@code null} when the name is
     * listed for no single class, no command gives itself the name, or the class listed is the one that does
     */
    String conflictOf(String name) {
        GrailsTool found = findCommand(name)
        GrailsTool named = commands[name]
        Listing listed = listing()
        List<GrailsTool> listedFor = new ArrayList<>()
        listedFor.addAll(listed.described.getOrDefault(name, Collections.<GrailsTool> emptyList()))
        listedFor.addAll(listed.classGiven.getOrDefault(name, Collections.<GrailsTool> emptyList()))
        if (found == null || named == null || listedFor.size() != 1 || commandClass(listedFor[0]) == commandClass(named)) {
            return null
        }
        "${name} is listed for ${commandClass(listedFor[0]).name}, and ${commandClass(named).name} gives itself that name: " +
                "${commandClass(found).name} runs"
    }

    // the commands by the names the catalog lists them by
    private Listing listing() {
        Listing listed = listing
        if (listed == null) {
            listed = new Listing()
            for (Map.Entry<Class<?>, GrailsTool> made : madeCommands) {
                Map<String, List<GrailsTool>> byName = listed.classGiven
                String name = describedName(made.key)
                if (name == null) {
                    name = ToolDescriptor.registeredName(made.key.name, registeredAsTools.contains(made.key))
                } else if (name.isEmpty()) {
                    // a descriptor that cannot be used: the catalog does not list that command
                    continue
                } else {
                    byName = listed.described
                }
                byName.computeIfAbsent(name) { String key -> new ArrayList<GrailsTool>() }.add(made.value)
            }
            listing = listed
        }
        listed
    }

    // the name the descriptor of the class gives, an empty name when its descriptor cannot be used, and null when it has none
    private static String describedName(Class<?> type) {
        String location = ToolDescriptor.location(type.name)
        URL descriptor = location == null ? null : type.classLoader?.getResource(location)
        if (descriptor == null) {
            return null
        }
        try {
            byte[] bytes = descriptor.openStream().withCloseable { InputStream input -> input.readNBytes(ToolDescriptor.MAX_BYTES + 1) }
            return ToolDescriptor.read(type.name, bytes).name
        }
        catch (ToolDescriptor.Refused | IOException ignored) {
            return ''
        }
    }

    // the names the catalog lists the commands by: those their descriptors give, and those their class names give,
    // for the commands that have no descriptor
    private static final class Listing {

        final Map<String, List<GrailsTool>> described = new HashMap<>()

        final Map<String, List<GrailsTool>> classGiven = new HashMap<>()
    }

    // the class of the command, which the catalog names it by: for an adapter, the class of the command it adapts
    private static Class<?> commandClass(GrailsTool command) {
        Object target = command instanceof ApplicationCommandTargetAware ? ((ApplicationCommandTargetAware) command).target : command
        target.getClass()
    }

    /**
     * What to say beside a name that is no tool of the class path: one line for each plugin on it that
     * has commands of Grails 7, which Grails 10 does not run, naming the jar or directory of the plugin.
     * Nothing is said of a plugin whose commands a provider says it handles
     * ({@link ApplicationCommandFactoryKeyProvider}, deprecated).
     *
     * @return the lines, or {@code null} when there is nothing to say
     */
    String getMissingCommandHint() {
        missingCommandHint
    }
}
