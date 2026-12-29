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

import groovy.json.JsonSlurper

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome

/**
 * Covers what an application gets for building a native image, and what it does not get for not
 * building one.
 *
 * <p>These are reactions to the plugin the application applied, not a setting it has to find.
 * Applying GraalVM's plugin is already how an application says it wants an image; nothing here is
 * reached without it, so an application that has no use for any of it pays nothing and sees no
 * change.</p>
 *
 * @since 8.0
 * @see GrailsGradlePlugin#configureNativeImage
 */
class GrailsNativeImageDefaultsSpec extends GradleSpecification {

    void 'an application that builds no image is left as it was'() {
        given:
            setupTestResourceProject('native-defaults-off')

        when:
            BuildResult result = executeTask('inspectDefaults')

        then: 'the compiler keeps its own default, invokedynamic, as it does for every application that set no other'
            result.output.contains('INDY_OPTION=unset')

        and: 'and nothing an image would want has been added'
            result.output.contains('HAS_NATIVE_EXTENSION=false')
    }

    void 'definitions are generated for the environment the application will run in'() {
        given: 'the plugin that asks for generated definitions is what this reacts to'
            setupTestResourceProject('native-defaults-aot')

        when:
            BuildResult result = executeTask('inspectAot')

        then: 'development declares reloadable beans, which cannot be written out as code'
            result.output.contains('GRAILS_ENV=production')
    }

    void 'an application that builds an image gets what an image needs'() {
        given:
            setupTestResourceProject('native-defaults-on')

        when:
            BuildResult result = executeTask('inspectDefaults')

        then: 'a classic call site defines a class as it runs, which an image has no way to do'
            result.output.contains('INDY_OPTION=true')
    }

    void 'what traceNativeMetadata records is on the classpath the image is built from'() {
        given:
            setupTestResourceProject('native-defaults-on')

        when:
            BuildResult result = executeTask('inspectNativeClasspath')

        then: 'the entry native-image reads META-INF/native-image of, without which recording it changes nothing'
            result.output.contains('TRACED_METADATA_ON_CLASSPATH=true')
    }

    void 'metadata recorded under a directory of its own is read from the classpath entry above it'() {
        given:
            setupTestResourceProject('native-defaults-on')

        when:
            BuildResult result = executeTask('inspectNativeClasspath',
                    ['-PfixtureTraceDirectory=recorded/META-INF/native-image/traced', '-PfixtureTraceRoot=recorded'])

        then:
            result.output.contains('TRACED_METADATA_ON_CLASSPATH=true')
    }

    void 'metadata recorded where an image cannot read it fails the build with the reason'() {
        given:
            GradleRunner runner = setupTestResourceProject('native-defaults-on')

        when:
            BuildResult result = runner.withArguments(
                    ['inspectNativeClasspath', '-PfixtureTraceDirectory=recorded', '--stacktrace']).forwardOutput().buildAndFail()

        then:
            result.output.contains('which an image cannot read metadata from')
    }

    void 'the classes of the projects an application depends on are recorded with its own'() {
        given:
            GradleRunner runner = setupTestResourceProject('native-metadata-projects')

        when:
            BuildResult result = runner.withArguments(
                    [':plugin:testClasses', 'generateNativeMetadata', '--configuration-cache', '--stacktrace']).forwardOutput().build()
            File metadata = new File(runner.projectDir, 'build/generated-resources/grails-native/META-INF/native-image/grails/reachability-metadata.json')
            List<Map> reflection = new JsonSlurper().parse(metadata).reflection as List<Map>

        then: 'their classes were compiled for it'
            result.task(':plugin:compileJava').outcome == TaskOutcome.SUCCESS

        and: 'so were the tests beside them'
            new File(runner.projectDir, 'plugin/build/classes/java/test/plugin/RemoteCheck.class').exists()

        and: 'also those reached through another project, but no tests and nothing that is not there at run time'
            reflection*.type == ['app.Shelf', 'library.Transport', 'plugin.Remote', 'plugin.Remote$Saved']

        and: 'every member is, as for a class of the application'
            reflection.every { it.allDeclaredMethods && it.allDeclaredFields && it.allDeclaredConstructors }
    }

    void 'an application that builds an image and turns invokedynamic off fails the build with the reason'() {
        given:
            GradleRunner runner = setupTestResourceProject('native-defaults-on')

        when:
            BuildResult result = runner.withArguments(['inspectDefaults', '-PfixtureIndy=false', '--stacktrace']).forwardOutput().buildAndFail()

        then: 'rather than building an image that fails on its first dynamic call'
            result.output.contains('A native image needs every Groovy class compiled with invokedynamic')
            result.output.contains('Remove grails { indy = false }')
    }

    void 'an application that builds an image and sets invokedynamic on explicitly builds as before'() {
        given:
            setupTestResourceProject('native-defaults-on')

        when:
            BuildResult result = executeTask('inspectDefaults', ['-PfixtureIndy=true'])

        then:
            result.output.contains('INDY_OPTION=true')
    }

    void 'a compile task a build script set to classic call sites is compiled with invokedynamic when the application builds an image'() {
        given:
            setupTestResourceProject('native-defaults-on')

        when:
            BuildResult result = executeTask('inspectDefaults', ['-PfixtureTaskIndy=false'])

        then: 'the plugin applies the invokedynamic convention to every Groovy compile task after the build script'
            result.output.contains('INDY_OPTION=true')
    }

    void 'a compile task set to classic call sites after the plugin has configured it fails as it starts'() {
        given: 'a build script afterEvaluate runs after the plugin\'s, so the task keeps the classic setting'
            GradleRunner runner = setupTestResourceProject('native-defaults-on')

        when:
            BuildResult result = runner.withArguments(['compileGroovy', '-PfixtureLateTaskIndy=false', '--stacktrace']).forwardOutput().buildAndFail()

        then: 'the task refuses to compile rather than feed classic call sites to the image'
            result.output.contains('A native image needs every Groovy class compiled with invokedynamic')
            result.output.contains(':compileGroovy is configured to compile classic call sites')
    }

    void 'the invokedynamic verification action executes against a non-GroovyCompile task without casting'() {
        given:
            GradleRunner runner = setupTestResourceProject('native-defaults-on')

        when: 'the verifyNativeImageIndy action is forwarded to a plain DefaultTask with indy enabled'
            BuildResult passResult = runner.withArguments(['runForwardedVerifyAction', '--stacktrace']).forwardOutput().build()

        then:
            passResult.output.contains('FORWARDED_VERIFY_PASSED=true')

        when: 'the verifyNativeImageIndy action is forwarded to a plain DefaultTask with indy turned off'
            BuildResult failResult = runner.withArguments(['runForwardedVerifyAction', '-PfixtureLateTaskIndy=false', '--stacktrace']).forwardOutput().buildAndFail()

        then: 'the error points at the source compileGroovy task whose option is disabled'
            failResult.output.contains('A native image needs every Groovy class compiled with invokedynamic')
            failResult.output.contains(':compileGroovy is configured to compile classic call sites')
    }

    void 'a wrapper task running the forwarded verifier works across configuration cache store and reuse'() {
        given:
            GradleRunner runner = setupTestResourceProject('native-defaults-on')

        when: 'the forwarded wrapper task runs with --configuration-cache and indy enabled'
            BuildResult firstPass = runner.withArguments(['runForwardedVerifyAction', '--configuration-cache', '--stacktrace']).forwardOutput().build()

        then:
            firstPass.output.contains('FORWARDED_VERIFY_PASSED=true')

        when: 'the same command runs again reusing the stored configuration cache entry'
            BuildResult cachedPass = runner.withArguments(['runForwardedVerifyAction', '--configuration-cache', '--stacktrace']).forwardOutput().build()

        then:
            cachedPass.output.contains('Reusing configuration cache.')
            cachedPass.output.contains('FORWARDED_VERIFY_PASSED=true')

        when: 'the forwarded wrapper task runs with --configuration-cache and indy turned off late'
            BuildResult firstFail = runner.withArguments(['runForwardedVerifyAction', '-PfixtureLateTaskIndy=false', '--configuration-cache', '--stacktrace']).forwardOutput().buildAndFail()

        then:
            firstFail.output.contains('A native image needs every Groovy class compiled with invokedynamic')
            firstFail.output.contains(':compileGroovy is configured to compile classic call sites')

        when: 'the failing command runs again reusing the stored configuration cache entry'
            BuildResult cachedFail = runner.withArguments(['runForwardedVerifyAction', '-PfixtureLateTaskIndy=false', '--configuration-cache', '--stacktrace']).forwardOutput().buildAndFail()

        then:
            cachedFail.output.contains('Reusing configuration cache.')
            cachedFail.output.contains('A native image needs every Groovy class compiled with invokedynamic')
            cachedFail.output.contains(':compileGroovy is configured to compile classic call sites')
    }

    void 'a forwarded verifier checks the receiving GroovyCompile task rather than the source task'() {
        given:
            GradleRunner runner = setupTestResourceProject('native-defaults-on')

        when: 'a verifier from an indy-off GroovyCompile runs on an indy-on GroovyCompile'
            BuildResult passResult = runner.withArguments(['forwardIndyOffVerifierToIndyOn', '--stacktrace']).forwardOutput().build()

        then:
            passResult.output.contains('CROSS_GROOVY_PASSED=true')

        when: 'a verifier from an indy-on GroovyCompile runs on an indy-off GroovyCompile'
            BuildResult failResult = runner.withArguments(['forwardIndyOnVerifierToIndyOff', '--stacktrace']).forwardOutput().buildAndFail()

        then: 'the receiving task is rejected and named in the error'
            failResult.output.contains('A native image needs every Groovy class compiled with invokedynamic')
            failResult.output.contains(':forwardIndyOnVerifierToIndyOff is configured to compile classic call sites')
    }

    void 'a doFirst turning invokedynamic off at execution time is still caught under the configuration cache'() {
        given:
            GradleRunner runner = setupTestResourceProject('native-defaults-on')

        when: 'compileGroovy runs with --configuration-cache and a doFirst flips indy to false before verifyNativeImageIndy'
            BuildResult firstRun = runner.withArguments(['compileGroovy', '-PfixtureDoFirstIndy=false', '--configuration-cache', '--stacktrace']).forwardOutput().buildAndFail()

        then:
            firstRun.output.contains('A native image needs every Groovy class compiled with invokedynamic')
            firstRun.output.contains(':compileGroovy is configured to compile classic call sites')

        when: 'the same command runs again reusing the stored configuration cache entry'
            BuildResult cachedRun = runner.withArguments(['compileGroovy', '-PfixtureDoFirstIndy=false', '--configuration-cache', '--stacktrace']).forwardOutput().buildAndFail()

        then: 'the live option is still read at execution time and rejected'
            cachedRun.output.contains('Reusing configuration cache.')
            cachedRun.output.contains('A native image needs every Groovy class compiled with invokedynamic')
            cachedRun.output.contains(':compileGroovy is configured to compile classic call sites')
    }

    void 'the headers and status of a traced request reach the task from the build script and from the configuration cache'() {
        given: 'a header a request cannot be given, which the task refuses by name before it runs anything'
            GradleRunner runner = setupTestResourceProject('native-defaults-on')
            new File(runner.projectDir, 'build.gradle') << '''
                springBoot {
                    mainClass = 'demo.Dynamic'
                }
                def token = 'a-token'
                grails {
                    nativeMetadata {
                        requests = [[method: 'DELETE', path: '/book/1'],
                                    [method: 'GET', path: '/book/0', status: 404,
                                     headers: [Authorization: "Bearer ${token}", Host: 'example.com']]]
                    }
                }
                '''.stripIndent()

        when:
            BuildResult stored = runner.withArguments('traceNativeMetadata').forwardOutput().buildAndFail()
            BuildResult reused = runner.withArguments('traceNativeMetadata').forwardOutput().buildAndFail()

        then:
            stored.output.contains('its header Host is not one a request can be given')

        and:
            reused.output.contains('Reusing configuration cache.')
            reused.output.contains('status:404, headers:[Authorization, Host]')
            reused.output.contains('its header Host is not one a request can be given')
    }

    void 'the pages are recorded after they are compiled, not before'() {
        given: 'an application with pages, which are half of what an image has to be told about'
            setupTestResourceProject('native-metadata-ordering')

        when: 'the archive is built'
            BuildResult result = executeTask('bootJar', ['--dry-run'])

        then: 'the task that reads the compiled pages runs after the task that compiles them'
            int compiled = result.output.indexOf(':compileGroovyPages')
            int recorded = result.output.indexOf(':generateNativeMetadata')
            compiled >= 0
            recorded >= 0
            compiled < recorded
    }

    void '#task waits for the trace when both are asked for'() {
        given:
            setupTestResourceProject('native-metadata-ordering')

        when: 'the image is asked for first, without the cache that would resolve the JUnit of the test image'
            BuildResult result = executeTask(task, ['traceNativeMetadata', '--dry-run', '--no-configuration-cache'])

        then:
            int traced = result.output.indexOf(':traceNativeMetadata SKIPPED')
            int built = result.output.indexOf(":${task} SKIPPED")
            traced >= 0
            built > traced

        where: 'the tasks that read what is recorded'
            task << [
                    'nativeCompile',
                    'nativeCompileClasspathJar',
                    'generateResourcesConfigFile',
                    'nativeTestCompile',
                    'nativeTestCompileClasspathJar',
                    'generateTestResourcesConfigFile',
            ]
    }

    void '#task for custom binary #binary waits for the trace when both are asked for'() {
        given: 'custom binaries with hyphens and dots, whose characters GraalVM preserves in derived task names'
            GradleRunner runner = setupTestResourceProject('native-metadata-ordering')
            new File(runner.projectDir, 'build.gradle') << '''
                graalvmNative {
                    binaries {
                        create('admin-api') {
                            useFatJar = true
                        }
                        create('api.v2') {
                            useFatJar = true
                        }
                    }
                }
                '''.stripIndent()

        when: 'the custom binary task is asked for first'
            BuildResult result = executeTask(task, ['traceNativeMetadata', '--dry-run'])

        then: 'it runs after the trace'
            int traced = result.output.indexOf(':traceNativeMetadata SKIPPED')
            int built = result.output.indexOf(":${task} SKIPPED")
            traced >= 0
            built > traced

        where:
            binary      | task
            'admin-api' | 'nativeAdmin-apiCompile'
            'admin-api' | 'nativeAdmin-apiCompileClasspathJar'
            'admin-api' | 'generateAdmin-apiResourcesConfigFile'
            'api.v2'    | 'nativeApi.v2Compile'
            'api.v2'    | 'nativeApi.v2CompileClasspathJar'
            'api.v2'    | 'generateApi.v2ResourcesConfigFile'
    }

    void 'compiling a custom fat-jar binary waits for the trace before packaging and resource generation'() {
        given:
            GradleRunner runner = setupTestResourceProject('native-metadata-ordering')
            new File(runner.projectDir, 'build.gradle') << '''
                graalvmNative {
                    binaries {
                        create('admin-api') {
                            useFatJar = true
                        }
                        create('api.v2') {
                            useFatJar = true
                        }
                    }
                }
                '''.stripIndent()

        when: 'the compile task is asked for ahead of the trace'
            BuildResult result = executeTask(compileTask, ['traceNativeMetadata', '--dry-run'])

        then: 'the trace finishes before the classpath JAR, resource config, and native compile tasks'
            int traced = result.output.indexOf(':traceNativeMetadata SKIPPED')
            int resources = result.output.indexOf(":${resourcesTask} SKIPPED")
            int classpathJar = result.output.indexOf(":${classpathJarTask} SKIPPED")
            int compiled = result.output.indexOf(":${compileTask} SKIPPED")
            traced >= 0
            resources > traced
            classpathJar > traced
            compiled > traced

        where:
            compileTask              | classpathJarTask                     | resourcesTask
            'nativeAdmin-apiCompile' | 'nativeAdmin-apiCompileClasspathJar' | 'generateAdmin-apiResourcesConfigFile'
            'nativeApi.v2Compile'    | 'nativeApi.v2CompileClasspathJar'    | 'generateApi.v2ResourcesConfigFile'
    }

    void 'unrelated task #task is not ordered after the trace'() {
        given: 'tasks whose names resemble GraalVM tasks without belonging to a configured binary'
            GradleRunner runner = setupTestResourceProject('native-metadata-ordering')
            new File(runner.projectDir, 'build.gradle') << '''
                tasks.register('nativeCustomCompile')
                tasks.register('nativeCustomCompileClasspathJar')
                tasks.register('generateCustomResourcesConfigFile')
                '''.stripIndent()

        when: 'the unrelated task is asked for ahead of the trace'
            BuildResult result = executeTask(task, ['traceNativeMetadata', '--dry-run'])

        then: 'it keeps command-line order ahead of the trace'
            int unrelated = result.output.indexOf(":${task} SKIPPED")
            int traced = result.output.indexOf(':traceNativeMetadata SKIPPED')
            unrelated >= 0
            traced > unrelated

        where:
            task << [
                    'nativeCustomCompile',
                    'nativeCustomCompileClasspathJar',
                    'generateCustomResourcesConfigFile',
            ]
    }

    void 'custom binary tasks wait for the trace when GraalVM plugin is applied before Grails'() {
        given: 'the GraalVM plugin applied ahead of grails-app, with a hyphenated binary'
            GradleRunner runner = setupTestResourceProject('native-metadata-ordering')
            File buildFile = new File(runner.projectDir, 'build.gradle')
            String original = buildFile.text
            String lineEnding = original.contains('\r\n') ? '\r\n' : '\n'
            String graalvmLine = original.readLines().find { String line ->
                line.contains("id 'org.graalvm.buildtools.native'")
            }
            assert graalvmLine != null : 'expected GraalVM plugin declaration in native-metadata-ordering fixture'
            String grailsAppLine = "    id 'org.apache.grails.gradle.grails-app'"
            String reordered = original
                    .replace(lineEnding + graalvmLine, '')
                    .replace(grailsAppLine, graalvmLine + lineEnding + grailsAppLine)
            assert reordered != original : 'expected GraalVM plugin line to move ahead of grails-app'
            assert reordered.indexOf("id 'org.graalvm.buildtools.native'") <
                    reordered.indexOf("id 'org.apache.grails.gradle.grails-app'")
            buildFile.text = reordered
            buildFile << '''
                graalvmNative {
                    binaries {
                        create('admin-api') {
                            useFatJar = true
                        }
                    }
                }
                '''.stripIndent()

        when:
            BuildResult result = executeTask('nativeAdmin-apiCompile', ['traceNativeMetadata', '--dry-run'])

        then:
            int traced = result.output.indexOf(':traceNativeMetadata SKIPPED')
            int resources = result.output.indexOf(':generateAdmin-apiResourcesConfigFile SKIPPED')
            int classpathJar = result.output.indexOf(':nativeAdmin-apiCompileClasspathJar SKIPPED')
            int compiled = result.output.indexOf(':nativeAdmin-apiCompile SKIPPED')
            traced >= 0
            resources > traced
            classpathJar > traced
            compiled > traced
    }

    void 'an image is built without running the trace'() {
        given:
            setupTestResourceProject('native-metadata-ordering')

        when:
            BuildResult result = executeTask('nativeCompile', ['--dry-run'])

        then: 'from what was recorded before'
            result.output.contains(':nativeCompile SKIPPED')
            !result.output.contains(':traceNativeMetadata')
    }

    void 'the recorded metadata is not reached through processResources'() {
        given: 'which would put it ahead of the pages, since compiling those runs the classes task'
            setupTestResourceProject('native-metadata-ordering')

        when:
            BuildResult result = executeTask('inspectMetadataWiring')

        then: 'so the resource task no longer consumes it'
            result.output.contains('PROCESS_RESOURCES_DEPENDS_ON_METADATA=false')

        and: 'and the archive does, which is built once the pages exist'
            result.output.contains('BOOTJAR_DEPENDS_ON_METADATA=true')
    }
}
