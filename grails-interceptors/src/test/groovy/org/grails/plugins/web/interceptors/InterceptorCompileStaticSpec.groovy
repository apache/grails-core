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
package org.grails.plugins.web.interceptors

import java.nio.file.Files
import java.nio.file.Path

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.environment.RestoreSystemProperties

import grails.artefact.Interceptor
import grails.boot.GrailsApp
import grails.util.BuildSettings

/**
 * Compiles interceptors from a {@code grails-app/controllers} directory with the transformations an
 * application's build runs, to verify what the {@code grails { compileStatic { interceptors } }} opt-in does
 * to them. The Grails Gradle plugin publishes the opt-in to the compiler as the system property set here, and records it
 * in the build directory of the project for the classes development reloading compiles.
 */
@RestoreSystemProperties
class InterceptorCompileStaticSpec extends Specification {

    private static final String INTERCEPTORS_PROPERTY = 'grails.compile.artefacts.interceptors.static'
    private static final String CONTROLLERS_PROPERTY = 'grails.compile.artefacts.controllers.static'

    @TempDir
    Path tempDir

    void setup() {
        System.clearProperty(INTERCEPTORS_PROPERTY)
        System.clearProperty(CONTROLLERS_PROPERTY)
        System.clearProperty(BuildSettings.PROJECT_TARGET_DIR)
    }

    void 'an interceptor with a type error does not compile when the opt-in is enabled'() {
        given:
        System.setProperty(INTERCEPTORS_PROPERTY, 'true')

        when:
        compile('BrokenInterceptor', brokenInterceptor('BrokenInterceptor'))

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('noSuchMethodHere')
    }

    void 'an interceptor stays dynamic when the opt-in is not enabled'() {
        when:
        Class<?> interceptor = compile('DynamicInterceptor', brokenInterceptor('DynamicInterceptor'))

        then:
        Interceptor.isAssignableFrom(interceptor)
    }

    void 'an interceptor changed while the application runs follows its own project: recorded #recorded, system property #property'() {
        given: 'the opt-in the build of the project recorded, and one of the JVM'
        if (property) {
            System.setProperty(INTERCEPTORS_PROPERTY, property)
        }
        Path project = Files.createDirectories(tempDir.resolve('plugin'))
        if (recorded != 'no-file') {
            record(project.resolve('build'), project, recorded)
        }

        expect:
        reloadFails(project) == refused

        where:
        recorded  | property | refused
        'true'    | null     | true
        'true'    | 'false'  | true
        'false'   | null     | false
        'false'   | 'true'   | false
        null      | 'true'   | true
        null      | null     | false
        'no-file' | 'true'   | true
        'no-file' | null     | false
    }

    void 'the controllers opt-in does not cover interceptors'() {
        given:
        System.setProperty(CONTROLLERS_PROPERTY, 'true')

        when:
        Class<?> interceptor = compile('UncoveredInterceptor', brokenInterceptor('UncoveredInterceptor'))

        then:
        Interceptor.isAssignableFrom(interceptor)
    }

    void 'an interceptor annotated with #annotation stays dynamic when the opt-in is enabled'() {
        given:
        System.setProperty(INTERCEPTORS_PROPERTY, 'true')

        when:
        Class<?> interceptor = compile('OptedOutInterceptor', brokenInterceptor('OptedOutInterceptor', annotation))

        then:
        Interceptor.isAssignableFrom(interceptor)

        where:
        annotation << [
                '@groovy.transform.CompileDynamic',
                '@grails.compiler.GrailsCompileStatic(groovy.transform.TypeCheckingMode.SKIP)'
        ]
    }

    void 'the members interceptors commonly use compile statically'() {
        given:
        System.setProperty(INTERCEPTORS_PROPERTY, 'true')

        when:
        Class<?> interceptor = compile('CommonInterceptor', '''
            package demo

            class CommonInterceptor {

                int order = 10

                CommonInterceptor() {
                    match(controller: 'book', action: ~/(show|list)/)
                    match(controller: 'author').excludes(action: 'login').except(action: 'logout')
                    match uri: '/api/**', method: 'POST'
                    matchAll().excludes(controller: 'login').excludes { request.method == 'OPTIONS' }
                }

                boolean before() {
                    if (params.skip == 'true' || params.int('max') > 10) {
                        redirect(controller: 'login', action: 'auth', params: [from: controllerName])
                        return false
                    }
                    if (!session.getAttribute('user')) {
                        render(status: 401, text: "denied ${actionName} ${params.id}", contentType: 'text/plain')
                        return false
                    }
                    if (params.missing) {
                        render view: '/notFound', model: [id: params.id]
                        return false
                    }
                    request.setAttribute('startedAt', System.currentTimeMillis())
                    response.setHeader('X-Before', 'true')
                    header 'X-Method', request.method
                    flash.message = 'before'
                    true
                }

                boolean after() {
                    if (model) {
                        model.elapsed = System.currentTimeMillis() - (request.getAttribute('startedAt') as Long)
                    }
                    view = 'alternate'
                    true
                }

                void afterView() {
                    if (throwable) {
                        request.setAttribute('failure', throwable.message)
                    }
                }
            }
        ''')

        then:
        Interceptor.isAssignableFrom(interceptor)

        when: 'the constructor, which sets the matchers up, runs'
        def instance = interceptor.getDeclaredConstructor().newInstance() as Interceptor

        then:
        instance.order == 10
        instance.matchers.size() == 4
    }

    private static String brokenInterceptor(String className, String annotation = '') {
        """
            package demo

            ${annotation}
            class ${className} {
                boolean before() {
                    Integer number = 5
                    number.noSuchMethodHere()
                    true
                }
            }
        """
    }

    private Class<?> compile(String className, String source) {
        Path sourceDir = Files.createDirectories(tempDir.resolve('grails-app/controllers/demo'))
        Path sourceFile = sourceDir.resolve("${className}.groovy")
        Files.writeString(sourceFile, source)
        Path outputDir = Files.createDirectories(tempDir.resolve('out'))

        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = outputDir.toFile()
        CompilationUnit unit = new CompilationUnit(configuration, null,
                new GroovyClassLoader(getClass().classLoader, configuration))
        unit.addSource(sourceFile.toFile())
        unit.compile()

        new URLClassLoader([outputDir.toUri().toURL()] as URL[], getClass().classLoader).loadClass("demo.${className}")
    }

    private static void record(Path buildDirectory, Path project, String optIn) {
        Files.createDirectories(buildDirectory)
        StringBuilder content = new StringBuilder()
        content.append("${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${project.toString().replace(File.separator, '/')}\n")
        if (optIn != null) {
            content.append("${INTERCEPTORS_PROPERTY}=${optIn}\n")
        }
        Files.writeString(buildDirectory.resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE), content.toString())
    }

    /** Whether development reloading refuses a changed interceptor that has a type error. */
    private static boolean reloadFails(Path project) {
        Path source = Files.createDirectories(project.resolve('grails-app/controllers/demo')).resolve('ReloadedInterceptor.groovy')
        Files.writeString(source, brokenInterceptor('ReloadedInterceptor'))
        try {
            new GrailsApp(Object).recompile(source.toFile(), new CompilerConfiguration(), project.toString())
        }
        catch (MultipleCompilationErrorsException e) {
            assert e.message.contains('noSuchMethodHere')
            return true
        }
        false
    }
}
