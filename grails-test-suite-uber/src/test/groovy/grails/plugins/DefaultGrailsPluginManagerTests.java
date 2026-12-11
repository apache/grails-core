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

import grails.core.DefaultGrailsApplication;
import grails.core.GrailsApplication;
import groovy.lang.GroovyClassLoader;

import org.apache.grails.core.plugins.DefaultPluginDiscovery;
import org.apache.grails.core.plugins.filters.IncludingPluginFilter;
import org.apache.grails.core.plugins.PluginDiscovery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.StandardEnvironment;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

public class DefaultGrailsPluginManagerTests {

    private Class<?> first;
    private Class<?> second;
    private Class<?> third;
    private Class<?> fourth;

    @Test
    @SuppressWarnings("rawtypes")
    public void testLoadPlugins() {

        var gcl = new GroovyClassLoader();

        first = gcl.parseClass(plugin("First", ""));
        second = gcl.parseClass(plugin("Second", "dependsOn = ['first:1.0']"));
        third = gcl.parseClass(plugin("Third", "dependsOn = ['i18n:${plugin.version}']"));
        fourth = gcl.parseClass(plugin("Fourth", "dependsOn = ['second:1.0', 'third:1.0']"));

        GrailsApplication app = new DefaultGrailsApplication(new Class[]{}, gcl);
        var parent = new GenericApplicationContext();
        parent.getDefaultListableBeanFactory().registerSingleton(GrailsApplication.APPLICATION_ID, app);

        var discovery = new DefaultPluginDiscovery(new Class[]{first, second, third, fourth});
        discovery.setPluginFilter(new IncludingPluginFilter("dataSource", "first", "third"));
        discovery.init(new StandardEnvironment());
        parent.getDefaultListableBeanFactory().registerSingleton(PluginDiscovery.BEAN_NAME, discovery);
        var manager = new DefaultGrailsPluginManager(app, discovery);

        manager.loadPlugins();

        var plugins = manager.getAllPlugins();
        var pluginList = Arrays.asList(plugins);

        assertNotNull(manager.getGrailsPlugin("dataSource"));
        assertNotNull(manager.getGrailsPlugin("first"));
        assertNotNull(manager.getGrailsPlugin("third"));
        //dataSource depends on core
        assertNotNull(manager.getGrailsPlugin("core"));
        //third depends on i18n
        assertNotNull(manager.getGrailsPlugin("third"));

        assertEquals(5, pluginList.size(), "Expected plugins not loaded. Expected " + 5 + " but got " + pluginList);
    }

    /**
     * Test the known 1.0.2 failure where:
     *
     * mail 0.3 = has no deps
     * quartz 0.3-SNAPSHOT: after = ['core', 'hibernate']
     * emailconfirmation 0.4: dependsOn = [quartz:'0.3 > *', mail: '0.2 > *']
     *
     * ...and emailconfirmation is NOT loaded first.
     */
    @Test
    @SuppressWarnings("rawtypes")
    public void testDependenciesWithDelayedLoadingWithVersionRangeStrings(@TempDir Path descriptors) throws IOException {
        // The ranges are checked, so the plugins carry the versions their descriptors record, as built plugins do
        var gcl = versionedPlugins(descriptors, Map.of("First", "0.4", "Second", "0.3", "Third", "0.3-SNAPSHOT"));

        // These are defined in a specific order so that the one with the range dependencies
        // is the first in the list, and its dependencies load after
        first = gcl.parseClass(plugin("First", "dependsOn = ['second:0.3 > *', 'third:0.2 > *']"));
        second = gcl.parseClass(plugin("Second", ""));
        third = gcl.parseClass(plugin("Third", "after = ['core', 'hibernate']"));

        GrailsApplication app = new DefaultGrailsApplication(new Class[]{}, gcl);
        var parent = new GenericApplicationContext();
        parent.getDefaultListableBeanFactory().registerSingleton(GrailsApplication.APPLICATION_ID, app);

        // Set plugin filter on discovery before loading plugins
        var discovery = new DefaultPluginDiscovery(new Class[]{first, second, third});
        discovery.setPluginFilter(new IncludingPluginFilter("dataSource", "first", "second", "third"));
        discovery.init(new StandardEnvironment());
        parent.getDefaultListableBeanFactory().registerSingleton(PluginDiscovery.BEAN_NAME, discovery);
        var manager = new DefaultGrailsPluginManager(app, discovery);

        manager.loadPlugins();

        var plugins = manager.getAllPlugins();
        var pluginList = Arrays.asList(plugins);

        assertNotNull(manager.getGrailsPlugin("first"));
        assertNotNull(manager.getGrailsPlugin("second"));
        //dataSource depends on core
        assertNotNull(manager.getGrailsPlugin("core"));
        //third depends on i18n
        assertNotNull(manager.getGrailsPlugin("third"));

        assertEquals(5, pluginList.size(), "Expected plugins not loaded. Expected " + 5 + " but got " + pluginList);
    }

    @Test
    public void testLoadingOrderGRAILS9426() {
        // GRAILS-9426
        var manager = loadPlugins(plugin("First", ""),
                plugin("Second", ""),
                plugin("Third", ""),
                plugin("Fourth", "before = ['first', 'second']"));

        var plugins = manager.getAllPlugins();
        var pluginList = Arrays.asList(plugins);

        assertNotNull(manager.getGrailsPlugin("first"));
        assertNotNull(manager.getGrailsPlugin("second"));
        assertNotNull(manager.getGrailsPlugin("third"));
        assertNotNull(manager.getGrailsPlugin("fourth"));

        List<GrailsPlugin> expectedOrder = new ArrayList<GrailsPlugin>();
        expectedOrder.add(manager.getGrailsPlugin("fourth"));
        expectedOrder.add(manager.getGrailsPlugin("first"));
        expectedOrder.add(manager.getGrailsPlugin("second"));
        expectedOrder.add(manager.getGrailsPlugin("third"));

        assertEquals(expectedOrder, pluginList, "Expected plugin order");

        assertEquals(4, pluginList.size(), "Expected plugins not loaded. Expected " + 4 + " but got " + pluginList);
    }

    /**
     * The source of a plugin class, compiled at run time so that no other test discovers it from the class path.
     * A plugin registered directly without a descriptor has no version, which satisfies every version range.
     */
    /**
     * A class loader whose plugins, once parsed, have the versions given: it holds the descriptors discovery reads a
     * plugin's version from.
     */
    private static GroovyClassLoader versionedPlugins(Path root, Map<String, String> versionsByPrefix) throws IOException {
        var imports = new StringBuilder();
        for (var entry : versionsByPrefix.entrySet()) {
            var name = entry.getKey().substring(0, 1).toLowerCase(Locale.ROOT) + entry.getKey().substring(1);
            imports.append(name).append('\n');
            var descriptor = root.resolve("META-INF/grails/plugins/" + name + "/plugin.json");
            Files.createDirectories(descriptor.getParent());
            Files.writeString(descriptor, "{\"schemaVersion\":1,\"name\":\"" + name + "\",\"class\":\"" + entry.getKey() +
                    "GrailsPlugin\",\"version\":\"" + entry.getValue() + "\"}\n");
        }
        Files.writeString(root.resolve("META-INF/grails/plugins.imports"), imports);
        return new GroovyClassLoader(new URLClassLoader(new URL[]{root.toUri().toURL()},
                DefaultGrailsPluginManagerTests.class.getClassLoader()));
    }

    private static String plugin(String prefix, String descriptorAttributes) {
        return "@grails.plugins.metadata.GrailsPluginDescriptor(" + descriptorAttributes + ")\n" +
                "class " + prefix + "GrailsPlugin extends grails.plugins.Plugin {\n" +
                "}";
    }

    DefaultGrailsPluginManager loadPlugins(String firstClassString, String secondClassString, String thirdClassString, String fourthClassString) {
        var gcl = new GroovyClassLoader();

        first = gcl.parseClass(firstClassString);
        second = gcl.parseClass(secondClassString);
        third = gcl.parseClass(thirdClassString);
        fourth = gcl.parseClass(fourthClassString);

        GrailsApplication app = new DefaultGrailsApplication(new Class[]{}, gcl);
        var parent = new GenericApplicationContext();
        parent.getDefaultListableBeanFactory().registerSingleton(GrailsApplication.APPLICATION_ID, app);

        // Set plugin filter on discovery before loading plugins
        var discovery = new DefaultPluginDiscovery(new Class[]{first, second, third, fourth});
        discovery.setPluginFilter(new IncludingPluginFilter("first", "second", "third", "fourth"));
        discovery.init(new StandardEnvironment());
        var manager = new DefaultGrailsPluginManager(app, discovery);

        manager.loadPlugins();
        return manager;
    }

    @Test
    public void testOrderOfBeforeAndAfter() {
        var manager = loadPlugins(plugin("First", "after = ['second', 'third']"),
                plugin("Second", ""),
                plugin("Third", "before = ['fourth']"),
                plugin("Fourth", "before = ['first', 'second']"));

        var plugins = manager.getAllPlugins();
        var pluginList = Arrays.asList(plugins);

        List<GrailsPlugin> expectedOrder = new ArrayList<GrailsPlugin>();
        expectedOrder.add(manager.getGrailsPlugin("third"));
        expectedOrder.add(manager.getGrailsPlugin("fourth"));
        expectedOrder.add(manager.getGrailsPlugin("second"));
        expectedOrder.add(manager.getGrailsPlugin("first"));

        assertEquals(expectedOrder, pluginList, "Expected plugin order");
    }
}
