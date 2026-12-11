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
package grails.plugins;

import java.io.File;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;

import grails.core.GrailsApplication;
import grails.plugins.event.ResourceChangeEvent;
import grails.plugins.exceptions.PluginException;

/**
 * Handles the loading and management of plugins in the Grails framework.
 * <p>
 * A plugin is a concrete subclass of {@link Plugin} annotated with
 * {@link grails.plugins.metadata.GrailsPluginDescriptor}, which declares its name, ordering and other metadata.
 * The manager creates a {@link GrailsPlugin} for each plugin discovery finds, and drives it through the
 * application's lifecycle: {@link Plugin#beanRegistrar() beanRegistrar} contributes beans,
 * {@link Plugin#doWithApplicationContext() doWithApplicationContext} runs once the
 * {@link ApplicationContext} is refreshed, and {@link Plugin#onChange(ResourceChangeEvent) onChange},
 * {@link Plugin#onConfigChange(grails.plugins.event.ConfigChangeEvent) onConfigChange} and
 * {@link Plugin#onShutdown(grails.plugins.event.PluginShutdownEvent) onShutdown} react to events.
 * <p>
 * Example:
 * <pre>
 * &#64;GrailsPluginDescriptor(dependsOn = 'core')
 * class ClassEditorGrailsPlugin extends Plugin {
 *     BeanRegistrar beanRegistrar() {
 *         ...
 *     }
 * }
 * </pre>
 *
 * @author Graeme Rocher
 * @since 0.4
 */
public interface GrailsPluginManager extends ApplicationContextAware {

    String BEAN_NAME = "pluginManager";

    /**
     * Returns all loaded plugins, in plugin order: a plugin comes after the plugins it depends on and those its
     * descriptor's {@code after} names. Where two plugins provide the same thing, such as a view, a static
     * resource or a message, the later one wins, so a lookup searches the plugins from the last one back.
     *
     * @return All loaded plugins
     */
    GrailsPlugin[] getAllPlugins();

    /**
     * Returns all loaded plugins as an unmodifiable list in topological plugin order.
     *
     * @return All loaded plugins in topological order
     * @since 10.0
     */
    default List<GrailsPlugin> getPlugins() {
        return List.of(getAllPlugins());
    }

    /**
     * Finds the loaded plugin with the given logical name.
     *
     * @param name The name of the plugin
     * @return An {@link Optional} containing the plugin if loaded
     * @since 10.0
     */
    default Optional<GrailsPlugin> findPlugin(String name) {
        return Optional.ofNullable(getGrailsPlugin(name));
    }

    /**
     * Returns the 0-based topological load order index of the given plugin, or {@code -1} if it is not loaded.
     *
     * @param name The logical name of the plugin
     * @return 0-based topological index, or {@code -1} if absent
     * @since 10.0
     */
    default int getPluginOrder(String name) {
        List<GrailsPlugin> ordered = getPlugins();
        for (int i = 0; i < ordered.size(); i++) {
            if (ordered.get(i).getName().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Performs the initial load of plugins.
     *
     * @throws PluginException if any error occurs when loading the plugins
     */
    void loadPlugins() throws PluginException;

    /**
     * Performs post-initialization configuration for each plugin,
     * passing the built application context (e.g., {@code doWithApplicationContext}).
     *
     * @param applicationContext The {@link ApplicationContext Spring application context}
     */
    void doPostProcessing(ApplicationContext applicationContext);

    /**
     * Executes the {@link Plugin#onStartup(grails.plugins.event.PluginStartupEvent)} hook for all plugins.
     *
     * @param event additional startup event attributes
     */
    void onStartup(Map<String, Object> event);

    /**
     * Retrieves the Grails plugin instance with the given name.
     *
     * @param name The name of the plugin
     * @return The {@link GrailsPlugin} instance, or null if it doesn't exist
     */
    GrailsPlugin getGrailsPlugin(String name);

    /**
     * Retrieves the Grails plugin for the given class name.
     *
     * @param name The class name of the plugin
     * @return A {@link GrailsPlugin} instance, or null if it doesn't exist
     */
    GrailsPlugin getGrailsPluginForClassName(String name);

    /**
     * Checks whether the manager has a loaded plugin with the given name
     *
     * @param name The name of the plugin
     * @return true if the manager has a loaded plugin with the given name
     */
    boolean hasGrailsPlugin(String name);

    /**
     * Checks whether any loaded plugin provides the given capability.
     *
     * @param capability logical capability name (e.g. {@code "gorm"})
     * @return {@code true} if at least one active plugin provides the capability
     * @since 10.0
     */
    default boolean hasCapability(String capability) {
        return !getPluginsProviding(capability).isEmpty();
    }

    /**
     * Returns all loaded plugins providing the given capability, in plugin order.
     *
     * @param capability logical capability name
     * @return plugins providing the capability
     * @since 10.0
     */
    default List<GrailsPlugin> getPluginsProviding(String capability) {
        return List.of();
    }

    /**
     * Retrieves a plugin with the given name and version.
     *
     * @param name The name of the plugin
     * @param version The version of the plugin
     * @return A {@link GrailsPlugin} instance, or null if it doesn't exist
     */
    GrailsPlugin getGrailsPlugin(String name, Object version);

    /**
     * Assigns the {@link GrailsApplication} instance to be used by this plugin manager.
     * @param application The {@link GrailsApplication} instance to use
     */
    void setApplication(GrailsApplication application);

    /**
     * Returns whether the manager has been initialised or not.
     *
     * @return the initialisation status of the manager
     */
    boolean isInitialised();

    /**
     * Retrieves a collection of plugins that are observing the specified {@link GrailsPlugin plugin}.
     *
     * @param plugin The {@link GrailsPlugin plugin} to retrieve observers for
     * @return A collection of observers
     */
    Collection<GrailsPlugin> getPluginObservers(GrailsPlugin plugin);

    /**
     * Notify observers of the {@link GrailsPlugin plugin} with the given name
     * of the typed {@link ResourceChangeEvent}.
     *
     * @param pluginName The name of the plugin
     * @param event The typed resource change event
     * @since 10.0
     */
    void informObservers(String pluginName, ResourceChangeEvent event);

    /**
     * Registers pre-compiled artefacts with the {@link GrailsApplication} instance,
     * only overriding if the application doesn't already provide an artefact of the same name.
     *
     * @param application The {@link GrailsApplication} instance
     */
    void registerProvidedArtefacts(GrailsApplication application);

    /**
     * Shuts down this plugin manager.
     */
    void shutdown();

    /**
     * Returns the plugin path for the {@link GrailsPlugin plugin} with the given name.
     *
     * @param name The plugin name
     * @return the context path
     */
    String getPluginPath(String name);

    /**
     * Looks up the {@link GrailsPlugin plugin} that provides the class of the given instance, an artefact its
     * descriptor lists. Null is returned for an instance of any other class.
     *
     * @param instance The instance
     * @return The {@link GrailsPlugin plugin} that defined the instance or null
     */
    GrailsPlugin getPluginForInstance(Object instance);

    /**
     * Returns the plugin path for the given {@link GrailsPlugin plugin} instance.
     * @param instance The {@link GrailsPlugin plugin} instance
     * @return The plugin path or {@code null} if no plugin provides the class of the instance
     */
    String getPluginPathForInstance(Object instance);

    /**
     * Returns the plugin path for the given {@link GrailsPlugin plugin} class.
     *
     * @param theClass The {@link GrailsPlugin plugin} class
     * @return The plugin path or {@code null} if no plugin provides the class
     */
    String getPluginPathForClass(Class<?> theClass);

    /**
     * Returns the views directory path for the given {@link GrailsPlugin plugin} instance.
     *
     * @param instance The {@link GrailsPlugin plugin}  instance
     * @return The plugin views directory path or {@code null} if no plugin provides the class of the instance
     */
    String getPluginViewsPathForInstance(Object instance);

    /**
     * Returns the views directory path for the given {@link GrailsPlugin plugin} class.
     *
     * @param theClass The {@link GrailsPlugin plugin} class
     * @return The plugin views directory path or {@code null} if no plugin provides the class
     */
    String getPluginViewsPathForClass(Class<? extends Object> theClass);

    /**
     * Returns the {@link GrailsPlugin plugin} for the given class.
     *
     * @param theClass The class to find the {@link GrailsPlugin plugin} for
     * @return The {@link GrailsPlugin plugin} whose descriptor lists the class as one of its artefacts, or null
     */
    GrailsPlugin getPluginForClass(Class<?> theClass);

    /**
     * Informs the plugins of a configuration change event.
     */
    void informPluginsOfConfigChange();

    /**
     * Inform the plugins that a particular {@link File file} has changed.
     *
     * @param file The {@link File file} that changed
     * @since 2.0
     */
    void informOfFileChange(File file);

    /**
     * Inform the plugins that a particular {@link File file} and it's resulting
     * compiled class has changed.
     *
     * @param file The {@link File file} that changed
     * @param cls The class that changed
     */
    void informOfClassChange(File file, @SuppressWarnings("rawtypes") Class cls);

    /**
     * Indicates whether this plugin manager has been shutdown or not.
     *
     * @return True if it has been shutdown
     */
    boolean isShutdown();

}
