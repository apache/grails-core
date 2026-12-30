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

import java.nio.file.Files
import java.nio.file.Path

import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification
import spock.lang.TempDir

import grails.util.BuildSettings

/**
 * Unit tests for {@link GrailsCompileStaticOptionsFilesProvider}.
 */
class GrailsCompileStaticOptionsFilesProviderSpec extends Specification {

    @TempDir
    Path tempDir

    void 'emits the path-separated options files system property for all configured projects'() {
        given:
        Path appDir = tempDir.resolve('app')
        File appOptions = writeOptionsFile(appDir.resolve('build/grails-compile-static.properties'), appDir,
                appDir.resolve('build/classes/groovy/main'), [(BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'true'])
        Path pluginDir = appDir.resolve('plugin')
        File pluginOptions = writeOptionsFile(pluginDir.resolve('output/grails-compile-static.properties'), pluginDir,
                pluginDir.resolve('output/classes/groovy/main'), [(BuildSettings.COMPILE_STATIC_SERVICES): 'true'])
        Project project = ProjectBuilder.builder().withProjectDir(appDir.toFile()).build()
        GrailsCompileStaticOptionsFilesProvider provider = new GrailsCompileStaticOptionsFilesProvider(
                appDir.toFile(), project.files(appOptions, pluginOptions), [:])

        expect:
        provider.asArguments().toList() == [
                "-D${BuildSettings.COMPILE_STATIC_OPTIONS_FILES}=${[appOptions.absolutePath, pluginOptions.absolutePath].join(File.pathSeparator)}".toString()
        ]
    }

    void 'emits nothing when no options files are available'() {
        given:
        Project project = ProjectBuilder.builder().withProjectDir(tempDir.toFile()).build()
        GrailsCompileStaticOptionsFilesProvider provider = new GrailsCompileStaticOptionsFilesProvider(
                tempDir.toFile(), project.files(), [:])

        expect:
        provider.asArguments().toList() == []
        provider.normalizedOptIns.get() == []
    }

    void 'preserves a value configured directly on the task system properties while tracking its contents as cache inputs'() {
        given:
        Path appDir = tempDir.resolve('app')
        File appOptions = writeOptionsFile(appDir.resolve('build/grails-compile-static.properties'), appDir,
                appDir.resolve('build/classes/groovy/main'), [(BuildSettings.COMPILE_STATIC_SERVICES): 'true'])
        Path customOptionsPath = appDir.resolve('custom/options.properties')
        File customOptions = writeOptionsFile(customOptionsPath, appDir,
                appDir.resolve('build/classes/groovy/main'), [(BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'true'])
        Project project = ProjectBuilder.builder().withProjectDir(appDir.toFile()).build()
        Map<String, Object> taskProps = [(BuildSettings.COMPILE_STATIC_OPTIONS_FILES): customOptions.absolutePath]
        GrailsCompileStaticOptionsFilesProvider provider = new GrailsCompileStaticOptionsFilesProvider(
                appDir.toFile(), project.files(appOptions), taskProps)

        when:
        List<String> initialKey = provider.normalizedOptIns.get()
        writeOptionsFile(customOptionsPath, appDir, appDir.resolve('build/classes/groovy/main'),
                [(BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'false'])
        List<String> updatedKey = provider.normalizedOptIns.get()

        then: 'asArguments leaves the explicit property untouched, while normalizedOptIns tracks edits to the override file'
        provider.asArguments().toList() == []
        initialKey == ['custom/options.properties|project.directory=|classes.directory=build/classes/groovy/main|grails.compile.artefacts.interceptors.static=true']
        updatedKey == ['custom/options.properties|project.directory=|classes.directory=build/classes/groovy/main|grails.compile.artefacts.interceptors.static=false']
        initialKey != updatedKey
    }

    void 'handles malformed NUL path values without failing normalization'() {
        given:
        Path appDir = tempDir.resolve('app')
        Path nulOwnerPath = appDir.resolve('nul-owner.properties')
        Files.createDirectories(nulOwnerPath.parent)
        nulOwnerPath.toFile().setText("${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=bad\\u0000owner\n", 'UTF-8')

        Path nulClassesPath = appDir.resolve('nul-classes.properties')
        nulClassesPath.toFile().setText("""\
            ${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${appDir.toAbsolutePath().toString().replace(File.separator, '/')}
            ${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=bad\\u0000classes
            ${BuildSettings.COMPILE_STATIC_INTERCEPTORS}=true
        """.stripIndent(), 'UTF-8')

        Project project = ProjectBuilder.builder().withProjectDir(appDir.toFile()).build()
        Map<String, Object> taskProps = [
                (BuildSettings.COMPILE_STATIC_OPTIONS_FILES): [
                        "bad\u0000entry",
                        nulOwnerPath.toAbsolutePath().toString(),
                        nulClassesPath.toAbsolutePath().toString()
                ].join(File.pathSeparator)
        ]
        GrailsCompileStaticOptionsFilesProvider provider = new GrailsCompileStaticOptionsFilesProvider(
                appDir.toFile(), project.files(), taskProps)

        when:
        List<String> normalized = provider.normalizedOptIns.get()

        then: 'NUL paths are safely downgraded without throwing InvalidPathException, while valid opt-ins remain tracked'
        normalized.contains('nul-owner.properties|invalid')
        normalized.contains('nul-classes.properties|project.directory=|classes.directory=<invalid>|grails.compile.artefacts.interceptors.static=true')
        normalized.any { String entry -> entry.endsWith('|invalid') && entry.contains('bad') }
    }

    void 'resolves relative explicit override paths against task workingDir while normalizing keys relative to projectDir'() {
        given:
        Path appDir = tempDir.resolve('app')
        Path customWorkingDir = Files.createDirectories(appDir.resolve('run-cwd'))
        Path relativeOptionsPath = customWorkingDir.resolve('custom/options.properties')
        writeOptionsFile(relativeOptionsPath, appDir, appDir.resolve('build/classes/groovy/main'),
                [(BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'true'])

        Project project = ProjectBuilder.builder().withProjectDir(appDir.toFile()).build()
        Map<String, Object> taskProps = [(BuildSettings.COMPILE_STATIC_OPTIONS_FILES): 'custom/options.properties']
        GrailsCompileStaticOptionsFilesProvider provider = new GrailsCompileStaticOptionsFilesProvider(
                appDir.toFile(), project.files(), taskProps, project.providers.provider { customWorkingDir.toFile() })

        when:
        List<String> initialKey = provider.normalizedOptIns.get()
        writeOptionsFile(relativeOptionsPath, appDir, appDir.resolve('build/classes/groovy/main'),
                [(BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'false'])
        List<String> updatedKey = provider.normalizedOptIns.get()

        then:
        provider.asArguments().toList() == []
        initialKey == ['run-cwd/custom/options.properties|project.directory=|classes.directory=build/classes/groovy/main|grails.compile.artefacts.interceptors.static=true']
        updatedKey == ['run-cwd/custom/options.properties|project.directory=|classes.directory=build/classes/groovy/main|grails.compile.artefacts.interceptors.static=false']
    }

    void 'distinguishes missing project.directory from project.directory equal to projectDir'() {
        given:
        Path appDir = tempDir.resolve('app')
        Path optionsPath = appDir.resolve('build/grails-compile-static.properties')
        Files.createDirectories(optionsPath.parent)
        optionsPath.toFile().setText("${BuildSettings.COMPILE_STATIC_INTERCEPTORS}=true\n", 'UTF-8')

        Project project = ProjectBuilder.builder().withProjectDir(appDir.toFile()).build()
        GrailsCompileStaticOptionsFilesProvider provider = new GrailsCompileStaticOptionsFilesProvider(
                appDir.toFile(), project.files(optionsPath.toFile()), [:])

        when:
        List<String> missingOwnerKey = provider.normalizedOptIns.get()
        optionsPath.toFile().setText("""\
            ${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${appDir.toAbsolutePath().toString().replace(File.separator, '/')}
            ${BuildSettings.COMPILE_STATIC_INTERCEPTORS}=true
        """.stripIndent(), 'UTF-8')
        List<String> baseDirOwnerKey = provider.normalizedOptIns.get()

        then:
        missingOwnerKey == ['build/grails-compile-static.properties|project.directory=<missing>|classes.directory=<missing>|grails.compile.artefacts.interceptors.static=true']
        baseDirOwnerKey == ['build/grails-compile-static.properties|project.directory=|classes.directory=<missing>|grails.compile.artefacts.interceptors.static=true']
        missingOwnerKey != baseDirOwnerKey
    }

    void 'normalizedOptIns omits absolute machine paths so identical checkouts produce identical cache keys'() {
        given:
        Path checkoutA = tempDir.resolve('workspace-a/app')
        Path checkoutB = tempDir.resolve('nested/workspace-b/app')
        File appOptionsA = writeOptionsFile(checkoutA.resolve('build/grails-compile-static.properties'), checkoutA,
                checkoutA.resolve('build/classes/groovy/main'), [(BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'true'])
        File pluginOptionsA = writeOptionsFile(checkoutA.resolve('plugin/output/grails-compile-static.properties'),
                checkoutA.resolve('plugin'), checkoutA.resolve('plugin/output/classes/groovy/main'),
                [(BuildSettings.COMPILE_STATIC_SERVICES): 'true'])

        File appOptionsB = writeOptionsFile(checkoutB.resolve('build/grails-compile-static.properties'), checkoutB,
                checkoutB.resolve('build/classes/groovy/main'), [(BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'true'])
        File pluginOptionsB = writeOptionsFile(checkoutB.resolve('plugin/output/grails-compile-static.properties'),
                checkoutB.resolve('plugin'), checkoutB.resolve('plugin/output/classes/groovy/main'),
                [(BuildSettings.COMPILE_STATIC_SERVICES): 'true'])

        Project projectA = ProjectBuilder.builder().withProjectDir(checkoutA.toFile()).build()
        Project projectB = ProjectBuilder.builder().withProjectDir(checkoutB.toFile()).build()
        GrailsCompileStaticOptionsFilesProvider providerA = new GrailsCompileStaticOptionsFilesProvider(
                checkoutA.toFile(), projectA.files(appOptionsA, pluginOptionsA), [:])
        GrailsCompileStaticOptionsFilesProvider providerB = new GrailsCompileStaticOptionsFilesProvider(
                checkoutB.toFile(), projectB.files(pluginOptionsB, appOptionsB), [:])

        when:
        List<String> keyA = providerA.normalizedOptIns.get()
        List<String> keyB = providerB.normalizedOptIns.get()

        then: 'identical layouts under different absolute directories normalize to the exact same key'
        keyA == keyB
        keyA.every { String entry ->
            !entry.contains('workspace-a') && !entry.contains('workspace-b') && !entry.contains(tempDir.toFile().name)
        }
        keyA == [
                'build/grails-compile-static.properties|project.directory=|classes.directory=build/classes/groovy/main|grails.compile.artefacts.interceptors.static=true',
                'plugin/output/grails-compile-static.properties|project.directory=plugin|classes.directory=plugin/output/classes/groovy/main|grails.compile.artefacts.services.static=true'
        ]
    }

    void 'normalizedOptIns changes whenever an opt-in value or classes directory changes'() {
        given:
        Path appDir = tempDir.resolve('app')
        Path optionsPath = appDir.resolve('build/grails-compile-static.properties')
        File optionsFile = writeOptionsFile(optionsPath, appDir, appDir.resolve('build/classes/groovy/main'), [:])
        Project project = ProjectBuilder.builder().withProjectDir(appDir.toFile()).build()
        GrailsCompileStaticOptionsFilesProvider provider = new GrailsCompileStaticOptionsFilesProvider(
                appDir.toFile(), project.files(optionsFile), [:])

        when:
        List<String> unsetKey = provider.normalizedOptIns.get()
        writeOptionsFile(optionsPath, appDir, appDir.resolve('build/classes/groovy/main'),
                [(BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'true'])
        List<String> trueKey = provider.normalizedOptIns.get()
        writeOptionsFile(optionsPath, appDir, appDir.resolve('build/classes/groovy/main'),
                [(BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'false'])
        List<String> falseKey = provider.normalizedOptIns.get()
        writeOptionsFile(optionsPath, appDir, appDir.resolve('custom-out/classes/groovy/main'),
                [(BuildSettings.COMPILE_STATIC_INTERCEPTORS): 'false'])
        List<String> movedClassesKey = provider.normalizedOptIns.get()

        then:
        unsetKey != trueKey
        trueKey != falseKey
        falseKey != movedClassesKey
    }

    private static File writeOptionsFile(Path optionsPath, Path projectDir, Path classesDir, Map<String, String> optIns) {
        Files.createDirectories(optionsPath.parent)
        List<String> lines = [
                "${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${projectDir.toAbsolutePath().toString().replace(File.separator, '/')}",
                "${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=${classesDir.toAbsolutePath().toString().replace(File.separator, '/')}"
        ]
        optIns.each { String key, String value ->
            lines.add("${key}=${value}")
        }
        optionsPath.toFile().setText(lines.join('\n') + '\n', 'UTF-8')
        optionsPath.toFile()
    }
}
