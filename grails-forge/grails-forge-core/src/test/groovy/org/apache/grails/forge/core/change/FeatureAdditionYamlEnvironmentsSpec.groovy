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

import java.nio.file.Files
import java.nio.file.Path
import org.grails.config.yaml.YamlPropertySourceLoader
import org.grails.forge.application.generator.ProjectGenerator
import spock.lang.Unroll

/**
 * The settings a feature adds to the configuration of a generated application, where its lines merge
 * cleanly into the file of the project, are taken only where no setting the file has gets another
 * value in an environment, as the application reads the file: the {@link YamlPropertySourceLoader}
 * of its runtime reads each document with the settings under {@code environments.NAME} of the
 * environment it runs in put in the place of the others of the document, and merges it over the
 * documents before it. A merge that compares lines puts the feature's lines where the generated file
 * has them, which may be a later document than one that has the setting, and there they would win.
 * Each case looks at what the application gets in every environment before and after the feature is
 * added.
 */
class FeatureAdditionYamlEnvironmentsSpec extends AbstractFeatureAdditionSpec {

    static final String CONFIGURATION = 'grails-app/conf/application.yml'
    static final List<String> ENVIRONMENTS = ['development', 'test', 'production']

    @Unroll
    void "the lines of a feature merged into the configuration are taken only where no setting of the file, for any environment, gets another value: #what"() {
        given: 'a generated application with a setting of its own in its configuration'
        ProjectGenerator generator = beanContext.getBean(ProjectGenerator)
        Path project = create(generator, 'app', [])
        Path configuration = project.resolve(CONFIGURATION)
        String own = mine.call(Files.readString(configuration))
        Files.writeString(configuration, own)
        Map<String, String> before = tree(project)
        List<String> environments = (ENVIRONMENTS + [environment]).unique()
        Map<String, Map<String, Object>> was = environments.collectEntries { String each -> [each, effective(own, each)] }

        when: 'the feature is added, where it can be'
        ChangePlan plan = planOf(generator, project, [feature])
        boolean added = plan.conflicts.isEmpty()
        if (added) {
            plan.apply()
        }
        String after = Files.readString(configuration)

        then: 'in no environment does a setting the file has get another value'
        environments.findAll { String each ->
            Map<String, Object> now = effective(after, each)
            was[each].any { String key, Object had -> now[key] != had }
        } == []

        and: 'the setting is what the application gets in the environment'
        effective(after, environment)[setting] == value

        and: 'the feature is added where that changes nothing the file sets, and otherwise it is a conflict and nothing is written'
        added == merged
        merged || plan.conflicts*.path == [CONFIGURATION]
        merged || plan.conflicts[0].details.any { String line -> line.contains(setting) }
        merged || tree(project) == before

        where:
        what                                                                    | mine                                                                                 | feature        || environment   | setting               | value | merged
        'nothing of the feature'                                                | { String text -> text }                                                              | 'cache'        || 'development' | 'grails.cache.enabled' | true  | true
        'the key of the feature in a document before'                           | { String text -> 'grails.cache.enabled: false\n---\n' + text }                       | 'cache'        || 'development' | 'grails.cache.enabled' | false | false
        'an earlier setting beside a numeric key'                               | { String text -> 'errors: {404: missing}\ngrails.cache.enabled: false\n---\n' + text } | 'cache'      || 'development' | 'grails.cache.enabled' | false | false
        'a later setting beside a numeric key still wins'                       | document('errors: {404: missing}\ngrails.cache.enabled: false\n')                    | 'cache'        || 'development' | 'grails.cache.enabled' | false | true
        'the key of the feature, in quotes, in a document before'               | { String text -> "'quartz.autoStartup': false\n---\n" + text }                       | 'grails-quartz' || 'production' | 'quartz.autoStartup'  | false | false
        'the key of the feature for development, in a document before'          | { String text -> 'environments:\n  development:\n    grails.cache.enabled: false\n---\n' + text } | 'cache' || 'development' | 'grails.cache.enabled' | false | false
        'a key above the feature\'s for test, in a document before'             | { String text -> 'environments.test.grails.cache: false\n---\n' + text }             | 'cache'        || 'test'        | 'grails.cache'        | false | false
        'the key of the feature for production, with a dot in the environment'  | { String text -> 'environments:\n  qa.eu:\n    grails.cache.enabled: false\n---\n' + text } | 'cache' || 'qa.eu'     | 'grails.cache.enabled' | false | false
        'another key of the group in a document before'                         | { String text -> 'grails.cache.ttl: 60\n---\n' + text }                              | 'cache'        || 'development' | 'grails.cache.enabled' | true  | true
        'the key of the feature in a document after, which still counts'       | document('grails.cache.enabled: false\n')                                            | 'cache'        || 'development' | 'grails.cache.enabled' | false | true
        'the key of the feature for development, in the same document'          | under('  development:\n', '    grails.cache.enabled: false\n')                       | 'cache'        || 'development' | 'grails.cache.enabled' | false | true
    }
}
