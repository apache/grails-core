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

package org.grails.forge.feature.grails

import spock.lang.Unroll

import org.grails.forge.ApplicationContextSpec
import org.grails.forge.application.ApplicationType
import org.grails.forge.fixture.CommandOutputFixture
import org.grails.forge.options.GormImpl
import org.grails.forge.options.Options
import org.grails.forge.options.ServletImpl

class GrailsNativeImageSpec extends ApplicationContextSpec implements CommandOutputFixture {

    private static final Options MONGODB = new Options().withGormImpl(GormImpl.MONGODB)

    @Unroll
    void 'a #type application is built with the plugin of GraalVM, applied after every other plugin'() {
        when:
        String build = generate(type, MONGODB, ['grails-native-image'])['build.gradle']
        List<String> applied = build.readLines().findAll { it.startsWith('apply plugin:') }

        then: 'the build does not configure when it is applied before the plugins of Grails and the asset pipeline'
        applied.size() > 1
        applied.last() == 'apply plugin: "org.graalvm.buildtools.native"'
        !build.contains('id "org.graalvm.buildtools.native"')

        and:
        build =~ /classpath "org\.graalvm\.buildtools:native-gradle-plugin:\d[^"]*"/

        where:
        type << [ApplicationType.WEB, ApplicationType.REST_API]
    }

    void 'the application is compiled statically without asking for it'() {
        when:
        String build = generate(ApplicationType.WEB, MONGODB, ['grails-native-image'])['build.gradle']

        then:
        ['controllers', 'services', 'tagLibs', 'gsp'].every { build.contains("        ${it} = true") }
        build.count('compileStatic {') == 1

        when: 'both features are asked for'
        String both = generate(ApplicationType.WEB, MONGODB, ['grails-compile-static', 'grails-native-image'])['build.gradle']

        then:
        both == build
    }

    @Unroll
    void 'the trace of a #type application asks for #paths'() {
        when:
        String build = generate(type, MONGODB, ['grails-native-image'])['build.gradle']

        then:
        build.contains('    nativeMetadata {')
        build.contains("        paths = ${paths}\n")

        where:
        type                     | paths
        ApplicationType.WEB      | "['/', '/assets/application.css']"
        ApplicationType.REST_API | "['/']"
    }

    void 'the README names the executable of the application, which does not depend on the directory of the project'() {
        when:
        Map<String, String> output = generate(ApplicationType.WEB, MONGODB, ['grails-native-image'])
        String readme = output['README.md']

        then: 'without a settings file Gradle names the project after its directory'
        output['build.gradle'].contains("            imageName = 'foo'\n")

        and: 'the trace runs with the JVM of Gradle'
        readme.contains('export JAVA_HOME=$GRAALVM_HOME')
        readme.contains('GraalVM 25.2 or later')
        readme.contains('./gradlew traceNativeMetadata')
        readme.contains('./gradlew nativeCompile\nbuild/native/nativeCompile/foo\n')
    }

    @Unroll
    void 'an application with Hibernate is refused, here #gorm with #features'() {
        when:
        generate(ApplicationType.WEB, new Options().withGormImpl(gorm), features)

        then:
        IllegalArgumentException e = thrown()
        e.message.contains('--data=mongodb')

        where:
        gorm                    | features
        GormImpl.DEFAULT_OPTION | ['grails-native-image']
        GormImpl.HIBERNATE7     | ['grails-native-image']
        // the implementation of the options is added next to the one given as a feature
        GormImpl.DEFAULT_OPTION | ['grails-native-image', 'gorm-mongodb']
    }

    @Unroll
    void 'a #type application without an embedded server is refused, but only with the feature'() {
        given:
        Options options = MONGODB.withServletImpl(ServletImpl.NONE)

        when:
        generate(type, options, ['grails-native-image'])

        then:
        IllegalArgumentException e = thrown()
        e.message.contains('--servlet=tomcat')

        when:
        generate(type, options, [])

        then:
        noExceptionThrown()

        where:
        type << [ApplicationType.WEB, ApplicationType.REST_API]
    }

    void 'only applications have the feature'() {
        expect:
        ApplicationType.values().findAll { new GrailsNativeImage(new GrailsCompileStatic()).supports(it) } ==
                [ApplicationType.WEB, ApplicationType.REST_API]
    }

    void 'an application without the feature has none of it'() {
        when:
        String build = generate(ApplicationType.WEB, MONGODB, ['grails-compile-static'])['build.gradle']

        then:
        !build.contains('graalvm')
        !build.contains('nativeMetadata')
    }
}
