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
package org.grails.compiler.injection

import spock.lang.Specification
import spock.lang.TempDir

import grails.util.BuildSettings
import org.apache.grails.core.plugins.PluginClassFixtures
import org.apache.grails.plugin.descriptor.PluginDescriptorWriter

/**
 * Covers {@link CompilerPluginDescriptors#reconcile(File, String)} including hand-authored
 * {@code plugins.imports} preservation, stale descriptor removal, and plugin config file copying.
 */
class CompilerPluginDescriptorsSpec extends Specification {

    @TempDir
    File tempDir

    void 'leaves a hand-authored plugins.imports file untouched'() {
        given: 'a classes directory with a hand-authored plugins.imports (no generated header)'
        File classesDir = new File(tempDir, 'hand-authored')
        File importsFile = new File(classesDir, PluginDescriptorWriter.PLUGINS_IMPORTS_PATH)
        importsFile.parentFile.mkdirs()
        importsFile.text = 'customPlugin\n'

        when:
        CompilerPluginDescriptors.reconcile(classesDir, '1.0.0')

        then: 'the hand-authored index is preserved as-is'
        importsFile.text == 'customPlugin\n'
    }

    void 'removes stale plugin directories and deletes plugins.imports when all plugins are deleted'() {
        given: 'a compiled plugin reconciled into classesDir'
        File classesDir = new File(tempDir, 'reconcile-delete')
        PluginClassFixtures.compilePlugin(classesDir.toPath(), 'fixture.reconcile.AlphaGrailsPlugin')
        CompilerPluginDescriptors.reconcile(classesDir, '1.2.3')
        File alphaDir = new File(classesDir, PluginDescriptorWriter.PLUGIN_DESCRIPTORS_PREFIX + 'alpha')
        File importsFile = new File(classesDir, PluginDescriptorWriter.PLUGINS_IMPORTS_PATH)
        assert alphaDir.isDirectory()
        assert importsFile.isFile()

        when: 'the compiled plugin class is removed and reconcile runs again'
        new File(classesDir, 'fixture/reconcile/AlphaGrailsPlugin.class').delete()
        CompilerPluginDescriptors.reconcile(classesDir, '1.2.3')

        then: 'both the stale descriptor directory and plugins.imports are removed'
        !alphaDir.exists()
        !importsFile.exists()
    }

    void 'copies plugin.yml from PLUGIN_CONFIG_DIR beside generated plugin.json'() {
        given:
        File classesDir = new File(tempDir, 'with-config')
        File configDir = new File(tempDir, 'grails-app/conf')
        configDir.mkdirs()
        new File(configDir, 'plugin.yml').text = 'sample:\n  enabled: true\n'
        PluginClassFixtures.compilePlugin(classesDir.toPath(), 'fixture.cfg.CfgGrailsPlugin')

        String previousConfigDir = System.getProperty(BuildSettings.PLUGIN_CONFIG_DIR)
        System.setProperty(BuildSettings.PLUGIN_CONFIG_DIR, configDir.absolutePath)

        when:
        CompilerPluginDescriptors.reconcile(classesDir, '2.0.0')

        then:
        File pluginDir = new File(classesDir, PluginDescriptorWriter.PLUGIN_DESCRIPTORS_PREFIX + 'cfg')
        new File(pluginDir, PluginDescriptorWriter.PLUGIN_JSON_FILE).isFile()
        new File(pluginDir, 'plugin.yml').text == 'sample:\n  enabled: true\n'

        when: 'the plugin switches from plugin.yml to plugin.groovy in the same output directory without cleaning'
        assert new File(configDir, 'plugin.yml').delete()
        new File(configDir, 'plugin.groovy').text = 'sample.enabled = true\n'
        CompilerPluginDescriptors.reconcile(classesDir, '2.0.0')
        URLClassLoader loader = PluginClassFixtures.loaderOver(classesDir.toPath())

        then: 'the stale plugin.yml copy is removed and only plugin.groovy remains readable'
        !new File(pluginDir, 'plugin.yml').exists()
        new File(pluginDir, 'plugin.groovy').text == 'sample.enabled = true\n'
        org.apache.grails.core.plugins.PluginUtils.readPluginConfiguration('cfg', loader).filename == 'plugin.groovy'

        when: 'the plugin removes its configuration file completely without cleaning'
        loader.close()
        assert new File(configDir, 'plugin.groovy').delete()
        CompilerPluginDescriptors.reconcile(classesDir, '2.0.0')

        then: 'no stale configuration file remains beside the descriptor'
        !new File(pluginDir, 'plugin.yml').exists()
        !new File(pluginDir, 'plugin.groovy').exists()

        cleanup:
        loader?.close()
        if (previousConfigDir == null) {
            System.clearProperty(BuildSettings.PLUGIN_CONFIG_DIR)
        }
        else {
            System.setProperty(BuildSettings.PLUGIN_CONFIG_DIR, previousConfigDir)
        }
    }
}
