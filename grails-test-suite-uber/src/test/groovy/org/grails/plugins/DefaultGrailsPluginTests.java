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
package org.grails.plugins;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;

import groovy.lang.GroovyClassLoader;
import org.codehaus.groovy.control.CompilationUnit;
import org.codehaus.groovy.control.CompilerConfiguration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.beans.factory.support.BeanRegistryAdapter;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.GenericApplicationContext;

import grails.plugins.GrailsPlugin;
import grails.plugins.exceptions.PluginException;
import grails.util.BuildSettings;
import org.grails.commons.test.AbstractGrailsMockTests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test for the DefaultGrailsPlugin class. The plugin classes are compiled at run time, so that no other test
 * discovers them from the class path.
 *
 * @author Graeme Rocher
 */
public class DefaultGrailsPluginTests extends AbstractGrailsMockTests {

    @TempDir
    Path temp;

    private URLClassLoader versionedLoader;
    private Class<?> versioned;
    private Class<?> versioned2;
    private Class<?> unversioned;
    private Class<?> observed;
    private Class<?> camelCased;

    @Override
    protected void onSetUp() {
        Path myDir = temp.resolve("my");
        Path camelCasedDir = temp.resolve("camelCased");
        compileVersioned(getClass().getClassLoader(), myDir, "1.1", "MyGrailsPlugin.groovy",
                "@grails.plugins.metadata.GrailsPluginDescriptor(watchedResources = " +
                "['file:./grails-app/taglib/**/*TagLib.groovy', './grails-app/controller/**/*.groovy', 'file:/absolutePath/**/*.gsp'])\n" +
                "class MyGrailsPlugin extends grails.plugins.Plugin {\n" +
                "org.springframework.beans.factory.BeanRegistrar beanRegistrar() { " +
                "{ registry, environment -> registry.registerBean('classEditor', org.springframework.beans.propertyeditors.ClassEditor) " +
                "{ it.supplier { new org.springframework.beans.propertyeditors.ClassEditor(grailsApplication.classLoader) } } } " +
                "as org.springframework.beans.factory.BeanRegistrar }\n" +
                "void doWithApplicationContext() {" +
                "assert applicationContext != null" +
                "}\n" +
                "void onChange(grails.plugins.event.ResourceChangeEvent event) {" +
                "assert event != null" +
                "}\n" +
                "}");
        compileVersioned(getClass().getClassLoader(), camelCasedDir, "2.1", "CamelCasedGrailsPlugin.groovy",
                "@grails.plugins.metadata.GrailsPluginDescriptor\n" +
                "class CamelCasedGrailsPlugin extends grails.plugins.Plugin {}");
        versionedLoader = loaderOver(myDir, camelCasedDir);
        try {
            versioned = versionedLoader.loadClass("MyGrailsPlugin");
            camelCased = versionedLoader.loadClass("CamelCasedGrailsPlugin");
        }
        catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
        versioned2 = gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor\n" +
                "class MyTwoGrailsPlugin extends grails.plugins.Plugin {\n" +
                "org.springframework.beans.factory.BeanRegistrar beanRegistrar() { " +
                "{ registry, environment -> registry.registerBean('classEditor', org.springframework.beans.propertyeditors.ClassEditor) " +
                "{ it.supplier { new org.springframework.beans.propertyeditors.ClassEditor(grailsApplication.classLoader) } } } " +
                "as org.springframework.beans.factory.BeanRegistrar }\n" +
                "}");
        unversioned = gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor\n" +
                "class AnotherGrailsPlugin extends grails.plugins.Plugin {\n" +
                "}");
        observed = gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(observe = ['another'])\n" +
                "class ObservingGrailsPlugin extends grails.plugins.Plugin {}");
    }

    @Override
    protected void onTearDown() {
        if (versionedLoader != null) {
            try {
                versionedLoader.close();
            }
            catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            finally {
                versionedLoader = null;
            }
        }
    }

    /**
     * Compiles a plugin class into {@code root} with {@link BuildSettings#PLUGIN_VERSION} set to
     * {@code version}, so the compiler writes the plugin's full descriptor beside the compiled class.
     */
    private static synchronized void compileVersioned(ClassLoader parent, Path root, String version, String fileName, String source) {
        String previous = System.getProperty(BuildSettings.PLUGIN_VERSION);
        System.setProperty(BuildSettings.PLUGIN_VERSION, version);
        try (GroovyClassLoader compileLoader = new GroovyClassLoader(parent)) {
            Files.createDirectories(root);
            CompilerConfiguration configuration = new CompilerConfiguration();
            configuration.setTargetDirectory(root.toFile());
            CompilationUnit unit = new CompilationUnit(configuration, null, compileLoader);
            unit.addSource(fileName, source);
            unit.compile();
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        finally {
            if (previous == null) {
                System.clearProperty(BuildSettings.PLUGIN_VERSION);
            }
            else {
                System.setProperty(BuildSettings.PLUGIN_VERSION, previous);
            }
        }
    }

    private URLClassLoader loaderOver(Path... roots) {
        URL[] urls = new URL[roots.length];
        try {
            for (int i = 0; i < roots.length; i++) {
                urls[i] = roots[i].toUri().toURL();
            }
        }
        catch (MalformedURLException e) {
            throw new IllegalStateException(e);
        }
        return new URLClassLoader(urls, getClass().getClassLoader());
    }

    @Test
    public void testDefaultGrailsPlugin() {
        GrailsPlugin unversionedPlugin = new DefaultGrailsPlugin(unversioned, ga);
        assertEquals("another", unversionedPlugin.getName());
        assertNull(unversionedPlugin.getVersion(), "A plugin registered without a descriptor has no version");

        Class<?> notAPluginClass = gcl.parseClass("class SomeOtherPlugin {}");
        assertThrows(PluginException.class, () -> new DefaultGrailsPlugin(notAPluginClass, ga));

        Class<?> notAnnotated = gcl.parseClass("class NotAnnotatedGrailsPlugin extends grails.plugins.Plugin {}");
        assertThrows(PluginException.class, () -> new DefaultGrailsPlugin(notAnnotated, ga));

        Class<?> notAPluginSubclass = gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor\n" +
                "class NotASubclassGrailsPlugin {}");
        assertThrows(PluginException.class, () -> new DefaultGrailsPlugin(notAPluginSubclass, ga));
    }

    @Test
    public void testGetPluginPath() {
        GrailsPlugin versionPlugin = new DefaultGrailsPlugin(versioned, ga);
        assertEquals("/plugins/my-1.1", versionPlugin.getPluginPath());

        GrailsPlugin camelCasedPlugin = new DefaultGrailsPlugin(camelCased, ga);
        assertEquals("/plugins/camel-cased-2.1", camelCasedPlugin.getPluginPath());
    }

    @Test
    public void testDoWithApplicationContext() {
        GrailsPlugin versionPlugin = new DefaultGrailsPlugin(versioned, ga);

        ApplicationContext ctx = contextWithBeansOf(versionPlugin);

        assertTrue(ctx.containsBean("classEditor"));

        versionPlugin.doWithApplicationContext(ctx);
    }

    @Test
    public void testBeanRegistrar() {
        GrailsPlugin versionPlugin = new DefaultGrailsPlugin(versioned, ga);

        ApplicationContext ctx = contextWithBeansOf(versionPlugin);

        assertTrue(ctx.containsBean("classEditor"));

        // Version 2
        GrailsPlugin versionPlugin2 = new DefaultGrailsPlugin(versioned2, ga);

        ApplicationContext ctx2 = contextWithBeansOf(versionPlugin2);

        assertTrue(ctx2.containsBean("classEditor"));
    }

    @Test
    public void testAPluginWithoutBeansHasNoRegistrar() {
        GrailsPlugin unversionedPlugin = new DefaultGrailsPlugin(unversioned, ga);

        assertNull(unversionedPlugin.getBeanRegistrar());
    }

    /**
     * A refreshed context holding the beans the plugin's registrar registers, applied as the runtime applies it.
     */
    private static ApplicationContext contextWithBeansOf(GrailsPlugin plugin) {
        GenericApplicationContext context = new GenericApplicationContext();
        BeanRegistrar registrar = plugin.getBeanRegistrar();
        new BeanRegistryAdapter(context, context.getBeanFactory(), context.getEnvironment(), registrar.getClass())
                .register(registrar);
        context.refresh();
        return context;
    }

    @Test
    public void testGetName() {
        GrailsPlugin versionPlugin = new DefaultGrailsPlugin(versioned, ga);
        assertEquals("my", versionPlugin.getName());
    }

    @Test
    public void testGetVersion() {
        GrailsPlugin versionPlugin = new DefaultGrailsPlugin(versioned, ga);
        assertEquals("1.1", versionPlugin.getVersion());
    }

    @Test
    public void testObservers() {

        GrailsPlugin observingPlugin = new DefaultGrailsPlugin(observed, ga);

        assertEquals(1, observingPlugin.getObservedPluginNames().length);
        assertEquals("another", observingPlugin.getObservedPluginNames()[0]);
    }

    @Test
    public void testWatchedResources() {
        GrailsPlugin versionPlugin = new DefaultGrailsPlugin(versioned, ga);
        assertEquals(versionPlugin.getWatchedResourcePatterns().get(0).getDirectory().getPath(), "./grails-app/taglib".replace("/", File.separator));
        assertEquals(versionPlugin.getWatchedResourcePatterns().get(1).getDirectory().getPath(), "./grails-app/controller".replace("/", File.separator));
        assertEquals(versionPlugin.getWatchedResourcePatterns().get(2).getDirectory().getPath(), "/absolutePath".replace("/", File.separator));
    }
}
