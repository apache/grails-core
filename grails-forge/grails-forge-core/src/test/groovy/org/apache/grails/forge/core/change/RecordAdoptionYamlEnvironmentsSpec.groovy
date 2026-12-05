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
package org.apache.grails.forge.core.change

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import org.grails.config.yaml.YamlPropertySourceLoader
import org.grails.forge.application.ApplicationType
import org.grails.forge.application.OperatingSystem
import org.grails.forge.application.generator.ProjectGenerator
import org.springframework.core.env.EnumerablePropertySource
import org.springframework.core.io.ByteArrayResource
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.Yaml
import spock.lang.Unroll

/**
 * The settings a feature adds to the configuration of an application that was there, where the
 * file is laid out otherwise than the generator writes it, are put into a document of their own at
 * the end of the file only where they take the place of nothing the file sets, as the application
 * reads the file: the {@link YamlPropertySourceLoader} of its runtime reads each document with the
 * settings under {@code environments.NAME} of the environment it runs in put in the place of the
 * others of the document, and merges it over the documents before it, so that a document at the
 * end wins over every setting of an environment the documents before it have. Each case looks at
 * what the application gets in every environment before and after the feature is added.
 */
class RecordAdoptionYamlEnvironmentsSpec extends AbstractFeatureAdditionSpec {

    static final String CONFIGURATION = 'grails-app/conf/application.yml'
    static final String APPENDED = 'what the feature sets, which the file does not set, put into a document of its own at the end of it'
    static final List<String> ENVIRONMENTS = ['development', 'test', 'production']

    @Unroll
    void "a feature's settings go into a document at the end only where no setting of the file, for any environment, gets another value: #what"() {
        given: 'an application whose configuration is written as several documents, indented by four, with a setting of its own, and its record'
        ProjectGenerator generator = beanContext.getBean(ProjectGenerator)
        Path project = withoutRecord(create(generator, 'generated', []), 'app')
        Path configuration = project.resolve(CONFIGURATION)
        String own = mine.call(laidOut(Files.readString(configuration)))
        Files.writeString(configuration, own)
        addition(generator).adopt(project, ApplicationType.WEB, 'shop', 'com.acme', RecordAdoptionSpec.OPTIONS, [], [], [], OperatingSystem.LINUX, []).apply()
        Map<String, String> before = tree(project)
        List<String> environments = (ENVIRONMENTS + [environment]).unique()
        Map<String, Map<String, Object>> was = environments.collectEntries { String each -> [each, effective(own, each, profiles)] }

        when: 'the feature is added, where it can be'
        ChangePlan plan = planOf(generator, project, [feature])
        boolean added = plan.conflicts.isEmpty()
        if (added) {
            plan.apply()
        }
        String after = Files.readString(configuration)

        then: 'in no environment does a setting the file has get another value'
        environments.findAll { String each ->
            Map<String, Object> now = effective(after, each, profiles)
            was[each].any { String key, Object had -> now[key] != had }
        } == []

        and: 'the setting is what the application gets in the environment'
        effective(after, environment, profiles)[setting] == value

        and: 'the document is put at the end where that takes the place of nothing, and otherwise the feature is a conflict and nothing is written'
        added == appended
        !appended || plan.files.find { ChangePlan.PlannedFile file -> file.path == CONFIGURATION }.details.any { String line -> line.contains(APPENDED) }
        !appended || after.startsWith(own)
        appended || plan.conflicts*.path == [CONFIGURATION]
        appended || tree(project) == before

        where:
        what                                                                      | mine                                                                                                  | feature              | profiles || environment   | setting                         | value | appended
        'nothing of the feature'                                                  | { String text -> text }                                                                               | 'cache'              | ''       || 'development' | 'grails.cache.enabled'          | true  | true
        'the key of the feature for development, in a document of its own'       | document('environments:\n    development:\n        grails:\n            cache:\n                enabled: false\n') | 'cache' | '' || 'development' | 'grails.cache.enabled' | false | false
        'the key of the feature for development, with dots, in the environments' | under('    development:\n', '        grails.cache.enabled: false\n')                                       | 'cache'              | ''       || 'development' | 'grails.cache.enabled'          | false | false
        'the key of the feature for test, in the first document'                  | { String text -> 'environments.test.grails.cache.enabled: false\n' + text }                           | 'cache'              | ''       || 'test'        | 'grails.cache.enabled'          | false | false
        'a key above the feature\'s for production'                               | document('environments:\n    production:\n        grails.cache: false\n')                            | 'cache'              | ''       || 'production'  | 'grails.cache'                  | false | false
        'a key below the feature\'s for development'                              | document('environments:\n    development:\n        grails.cache.enabled.always: false\n')            | 'cache'              | ''       || 'development' | 'grails.cache.enabled.always'   | false | false
        'the key of the feature for an environment whose name has a dot'          | document('environments:\n    qa.eu:\n        grails.cache.enabled: false\n')                         | 'cache'              | ''       || 'qa.eu'       | 'grails.cache.enabled'          | false | false
        'the key of the feature for development, in the document of a profile'    | document('spring.config.activate.on-profile: local\nenvironments.development.grails.cache.enabled: false\n') | 'cache' | 'local' || 'development' | 'grails.cache.enabled' | false | false
        'another key of the group for development'                                | document('environments:\n    development:\n        grails.serverURL: http://localhost:8080\n')       | 'cache'              | ''       || 'development' | 'grails.cache.enabled'          | true  | true
        'the key of the feature for production, for every environment'           | document('grails:\n    plugin:\n        console:\n            enabled: true\n')                       | 'grails-web-console' | ''       || 'production'  | 'grails.plugin.console.enabled' | true  | false
        'the key of the feature for production, for production'                   | under('    production:\n', '        grails.plugin.console.enabled: true\n')                              | 'grails-web-console' | ''       || 'production'  | 'grails.plugin.console.enabled' | true  | false
        'the key of the feature for production, for development'                  | under('    development:\n', '        grails.plugin.console.enabled: true\n')                             | 'grails-web-console' | ''       || 'production'  | 'grails.plugin.console.enabled' | false | true
        'a key above the feature\'s for production, for every environment'        | { String text -> 'grails.plugin: none\n' + text }                                                     | 'grails-web-console' | ''       || 'production'  | 'grails.plugin'                 | 'none' | false
    }

    /**
     * What the application gets from its {@code application.yml} in an environment, with the profiles
     * that are active, by the loader of its runtime: every setting, with the dots of its keys.
     */
    private static Map<String, Object> effective(String yaml, String environment, String profiles) {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader() {

            @Override
            protected String environmentName() {
                return environment
            }

            @Override
            protected String activeProfiles() {
                return profiles
            }
        }
        EnumerablePropertySource<?> source = (EnumerablePropertySource<?>) loader.load('application.yml', new ByteArrayResource(yaml.getBytes(StandardCharsets.UTF_8))).first()
        // the property source is a Groovy object whose getProperty is that of a setting, so its names are asked for by the method
        return source.getPropertyNames().collectEntries { String name -> [name, source.getProperty(name)] }
    }

    // the generated configuration as an application may have it: indented by four, its keys in another order, and its environments in a document of their own
    private static String laidOut(String generated) {
        Map<String, Object> settings = new Yaml().load(generated) as Map<String, Object>
        DumperOptions options = new DumperOptions()
        options.indent = 4
        options.defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
        Yaml yaml = new Yaml(options)
        Map<String, Object> first = new LinkedHashMap<>()
        settings.keySet().toList().reverse().findAll { String key -> key != 'environments' }.each { String key -> first.put(key, settings.get(key)) }
        return yaml.dump(first) + '---\n' + yaml.dump([environments: settings.get('environments')])
    }

    // another document at the end of the file
    private static Closure<String> document(String text) {
        return { String file -> file + '---\n' + text }
    }

    // a line below the one line of the file that is given
    private static Closure<String> under(String line, String below) {
        return { String file ->
            assert file.count(line) == 1
            file.replace(line, line + below)
        }
    }

    // the files of an application without the record of how it was generated
    private Path withoutRecord(Path generated, String into) {
        Path project = copy(generated, into)
        project.resolve('.grails').toFile().deleteDir()
        return project
    }
}
