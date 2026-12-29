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

import java.util.concurrent.TimeUnit

import org.gradle.api.Project
import org.gradle.api.provider.ValueSourceSpec
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.IgnoreIf
import spock.lang.Specification
import spock.lang.TempDir

/**
 * What there is of the feature pack of a plugin, as the tasks that run Forge on it have it as their
 * input: whether there is a pack, and a digest of what Forge would read of it.
 */
class ForgePackStateValueSourceSpec extends Specification {

    @TempDir
    File projectDir

    File pack

    Project project

    def setup() {
        project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        pack = new File(projectDir, 'src/main/forge')
        pack.mkdirs()
        new File(pack, 'feature.yml').text = 'name: acme-audit\n'
    }

    def "a pack is there or not, without a digest unless one is asked for"() {
        expect:
        state(null) == ForgePackStateValueSource.PRESENT
        state(false) == ForgePackStateValueSource.PRESENT
        state(true) ==~ /[0-9a-f]{64}/

        when:
        pack.deleteDir()

        then:
        state(true) == ForgePackStateValueSource.ABSENT
        state(false) == ForgePackStateValueSource.ABSENT
    }

    def "a pack without templates, one whose templates are a file and one with an empty folder of templates are three states"() {
        given:
        String without = state(true)
        File templates = new File(pack, 'templates')

        when:
        templates.text = ''
        String file = state(true)
        templates.delete()
        templates.mkdirs()
        String folder = state(true)

        then:
        [without, file, folder].toSet().size() == 3

        when: 'the folder is taken away again'
        templates.deleteDir()

        then:
        state(true) == without
    }

    @IgnoreIf({ os.windows })
    def "an entry of the templates that is neither a file, a folder nor a link is a state of its own"() {
        given:
        File templates = new File(pack, 'templates')
        templates.mkdirs()
        File entry = new File(templates, 'Audit.groovy.gsp')
        entry.text = ''
        String asFile = state(true)
        entry.delete()
        String without = state(true)

        when: 'a named pipe has its name'
        Process mkfifo = new ProcessBuilder('mkfifo', entry.absolutePath).redirectErrorStream(true).start()
        assert mkfifo.waitFor(30, TimeUnit.SECONDS) && mkfifo.exitValue() == 0

        then:
        String asPipe = state(true)
        asPipe != asFile
        asPipe != without
    }

    // the value the tasks that run Forge have as their input, with or without the digest
    private String state(Boolean digest) {
        project.providers.of(ForgePackStateValueSource) { ValueSourceSpec<ForgePackStateValueSource.Parameters> spec ->
            spec.parameters.packDirectory.set(pack)
            if (digest != null) {
                spec.parameters.digest.set(digest)
            }
        }.get()
    }
}
