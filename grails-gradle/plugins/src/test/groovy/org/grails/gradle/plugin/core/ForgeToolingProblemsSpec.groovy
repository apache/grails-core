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
package org.grails.gradle.plugin.core

import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification
import spock.lang.TempDir

/**
 * What of the class path of Forge the repositories of a build did not give, which the tasks that run
 * Forge say before they start it: what was declared and not found, what that needs and was not found,
 * and the files of modules that were found and could not be fetched.
 */
class ForgeToolingProblemsSpec extends Specification {

    @TempDir
    File directory

    Project project

    Configuration tooling

    def setup() {
        project = ProjectBuilder.builder().withProjectDir(new File(directory, 'project')).build()
        project.repositories.maven { MavenArtifactRepository repository -> repository.url = new File(directory, 'repository').toURI() }
        tooling = project.configurations.create('tooling')
    }

    def "a module that several modules of Forge need and that no repository has is named once, as one Forge needs"() {
        given: 'Forge, which needs two modules that both need a third, which needs one that is not there'
        publish('forge', ['parser', 'renderer'])
        publish('parser', ['common'])
        publish('renderer', ['common'])
        publish('common', ['missing'])
        project.dependencies.add('tooling', 'org.example:forge:1.0')

        when:
        ForgeToolingProblems problems = ForgeToolingProblems.of(tooling)

        then:
        !problems.empty
        problems.notFound == []
        problems.neededNotFound == ['org.example:missing:1.0']
        problems.notFetched == []
    }

    def "a Forge whose modules are all there has no problems"() {
        given:
        publish('forge', ['parser', 'renderer'])
        publish('parser', ['common'])
        publish('renderer', ['common'])
        publish('common', [])
        project.dependencies.add('tooling', 'org.example:forge:1.0')

        when:
        ForgeToolingProblems problems = ForgeToolingProblems.of(tooling)

        then:
        problems.empty
        tooling.incoming.artifactView { it.lenient(true) }.files*.name.toSet() == ['forge-1.0.jar', 'parser-1.0.jar', 'renderer-1.0.jar', 'common-1.0.jar'] as Set
    }

    def "a file of the class path that cannot be had and names no file of a module is said by #what"() {
        given:
        publish('forge', [])
        project.dependencies.add('tooling', 'org.example:forge:1.0')
        project.dependencies.add('tooling', project.files({ throw failure }))

        when:
        ForgeToolingProblems problems = ForgeToolingProblems.of(tooling)

        then:
        problems.notFound == []
        problems.neededNotFound == []
        problems.notFetched == said

        where:
        what                                    | failure                                                                                                   || said
        'the first line of what went wrong'     | new IllegalStateException('The stand-in cannot be read\nsecond line')                                    || ['The stand-in cannot be read']
        'the file of its cause'                 | new IllegalStateException('Outer', new IllegalStateException('Could not find forge-extra-1.0.jar (org.example:forge-extra:1.0).')) || ['forge-extra-1.0.jar of org.example:forge-extra:1.0']
        'its class, where it says nothing'      | new IllegalStateException()                                                                               || ['java.lang.IllegalStateException']
    }

    // a module of the repository: a POM that depends on the modules of the names, and a jar
    private void publish(String name, List<String> dependencies) {
        File module = new File(directory, "repository/org/example/${name}/1.0")
        module.mkdirs()
        new File(module, "${name}-1.0.pom").text = """\
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>org.example</groupId>
              <artifactId>${name}</artifactId>
              <version>1.0</version>
              <dependencies>
            ${dependencies.collect { String each -> "    <dependency><groupId>org.example</groupId><artifactId>${each}</artifactId><version>1.0</version></dependency>" }.join('\n')}
              </dependencies>
            </project>
            """.stripIndent()
        new File(module, "${name}-1.0.jar").bytes = new byte[0]
    }
}
