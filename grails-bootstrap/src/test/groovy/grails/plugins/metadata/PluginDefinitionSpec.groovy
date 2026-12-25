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
package grails.plugins.metadata

import spock.lang.Specification

class PluginDefinitionSpec extends Specification {

    void 'a declaration and its published form give consumers the same resolved constraints'() {
        given:
        def definition = new PluginDefinition.Builder(
                pluginName: 'data-source', pluginClass: 'example.DataSourceGrailsPlugin', pluginVersion: '9.0.1',
                grailsVersionRange: '${plugin.version} > *',
                dependsOn: [core: '${plugin.version}'], after: ['some-plugin']
        ).build()
        def output = new StringWriter()

        when:
        definition.write(output)
        def published = PluginDefinition.read('dataSource', new StringReader(output.toString()))

        then:
        published == definition
        published.dependsOn == [core: '9.0.1']
        published.grailsVersionRange == '9.0.1 > *'
        published.after == ['somePlugin']

        and: 'a plugin is never written as disabled: it is disabled by not shipping it or by grails.plugin.excludes'
        !output.toString().contains('enabled')
    }

    void 'tools read immutable metadata without loading the implementation or its artefacts'() {
        when:
        def definition = PluginDefinition.read('catalog-probe', new StringReader('''
            {
                "schemaVersion": 1,
                "name": "catalogProbe",
                "class": "missing.CatalogPlugin",
                "version": "3.7",
                "grailsVersion": "10.0 > *",
                "dependsOn": {
                    "other-plugin": "2.0 > *"
                },
                "artefacts": {
                    "Service": ["missing.ExampleService"]
                }
            }
        '''))

        then:
        definition.pluginName == 'catalogProbe'
        definition.pluginClass == 'missing.CatalogPlugin'
        definition.pluginVersion == '3.7'
        definition.providedClasses == ['missing.ExampleService']
        definition.dependsOn == [otherPlugin: '2.0 > *']
        definition.grailsVersionRange == '10.0 > *'

        when:
        definition.artefactsByType.Service.clear()

        then:
        thrown(UnsupportedOperationException)
    }

    void 'invalid published metadata identifies the erroneous field'() {
        when:
        PluginDefinition.read('probe', new StringReader(line))

        then:
        def error = thrown(IllegalArgumentException)
        error.message.contains(field)

        where:
        line                                                                      | field
        '{"schemaVersion": 2, "name": "probe", "class": "p.ProbeGrailsPlugin"}'   | 'format'
        '{"schemaVersion": 1, "name": "probe"}'                                   | 'names no plugin class'
        '{"schemaVersion": 1, "name": "mistake", "class": "p.ProbeGrailsPlugin"}' | 'name'
        '{"schemaVersion": 1, "name": "probe", "class": "p.P", "loadAfter": ["other"]}'  | "declares 'loadAfter', which Grails 10 no longer reads: rebuild the plugin with 'after'"
        '{"schemaVersion": 1, "name": "probe", "class": "p.P", "loadBefore": ["other"]}' | "declares 'loadBefore', which Grails 10 no longer reads: rebuild the plugin with 'before'"
        'format.version=1\nname=probe\n'                                          | 'JSON object'
    }

    void 'pluginExcludes are patterns of artefact class names'() {
        when:
        def definition = new PluginDefinition.Builder(
                pluginName: 'probe', pluginClass: 'example.ProbeGrailsPlugin',
                pluginExcludes: ['com/example/demo/**', '**/testapp/**']).build()

        then:
        definition.pluginExcludes == ['com/example/demo/**', '**/testapp/**']
    }

    void 'defaultGrailsVersionRange derives the major line floor instead of pinning the patch version'() {
        expect:
        PluginDefinition.defaultGrailsVersionRange('10.0.3') == '>=10.0.0-0'
        PluginDefinition.defaultGrailsVersionRange('10.1.0-SNAPSHOT') == '>=10.0.0-0'
        PluginDefinition.defaultGrailsVersionRange('10.0.0-RC1') == '>=10.0.0-0'
        PluginDefinition.defaultGrailsVersionRange(null) == null
        PluginDefinition.defaultGrailsVersionRange('') == null
    }

    void 'a pluginExcludes pattern of source files is rejected, because it can never match a class: #pattern'() {
        when:
        new PluginDefinition.Builder(
                pluginName: 'probe', pluginClass: 'example.ProbeGrailsPlugin', pluginExcludes: [pattern]).build()

        then:
        IllegalArgumentException e = thrown()
        e.message.contains(pattern)
        e.message.contains('class names')

        where:
        pattern << ['grails-app/views/error.gsp', 'grails-app/views/**', 'src/templates/**', '**/*.gsp', 'codenarc.properties']
    }

    void 'plugin.json round-trips globs containing commas, basePackages, and autoConfigurations losslessly'() {
        given:
        def definition = new PluginDefinition.Builder(
                pluginName: 'views-extra',
                pluginClass: 'com.example.ViewsExtraGrailsPlugin',
                pluginVersion: '2.0.0',
                grailsVersionRange: '>=9.0.0 <10.0.0',
                watchedResources: ['file:./grails-app/views/**/*.{gsp,gson}'],
                basePackages: ['com.example.views'],
                autoConfigurations: ['com.example.ViewsExtraAutoConfiguration'],
                dependsOn: [core: '^9.0.0'],
                artefactsByType: [Service: ['com.example.views.RenderService']]
        ).build()
        def out = new StringWriter()

        when:
        definition.write(out)
        String json = out.toString()
        def restored = PluginDefinition.read('viewsExtra', new StringReader(json))

        then:
        json.trim().startsWith('{')
        json.contains('"schemaVersion": 1')
        restored == definition
        restored.watchedResources == ['file:./grails-app/views/**/*.{gsp,gson}']
        restored.basePackages == ['com.example.views']
        restored.allAutoConfigurations == ['com.example.ViewsExtraAutoConfiguration']
    }

    void 'a published descriptor read into a builder keeps everything the tool does not change'() {
        given:
        def published = new PluginDefinition.Builder(
                pluginName: 'probe', pluginClass: 'example.ProbeGrailsPlugin', pluginVersion: '1.2.3',
                grailsVersion: '10.0.3', grailsVersionRange: '>=${grails.version}',
                autoConfiguration: 'example.ProbeBeans', autoConfigurations: ['example.ProbeAutoConfiguration'],
                provides: ['probing'], requires: ['gorm'], after: ['core'], before: ['urlMappings'],
                evict: ['oldProbe'], observe: ['services'], watchedResources: ['file:./probe/**'],
                basePackages: ['example'], pluginExcludes: ['example/demo/**'],
                providedArtefacts: ['example.Provided'], dependsOn: [core: '>=${grails.version}'],
                artefactsByType: [Service: ['example.GoneService', 'example.KeepService']]).build()
        def json = new StringWriter()
        published.write(json)

        when:
        def builder = PluginDefinition.readBuilder('probe', new StringReader(json.toString()))

        then:
        builder.build() == published

        when:
        builder.artefactsByType = [Service: ['example.KeepService']]
        def changed = new StringWriter()
        builder.build().write(changed)

        then:
        builder.build().grailsVersionRange == '>=10.0.3'
        builder.build().dependsOn == [core: '>=10.0.3']
        changed.toString().readLines()*.trim() ==
                json.toString().readLines()*.trim().findAll { !it.contains('example.GoneService') }
    }
}
