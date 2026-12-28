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
package grails.boot

import java.nio.file.Files
import java.nio.file.Path

import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.environment.RestoreSystemProperties

import grails.util.BuildSettings
import org.grails.compiler.injection.CompileStaticArtefactInjector
import org.grails.compiler.injection.TraitInjectionUtils

/**
 * Verifies how {@link GrailsApp} locates the owning project directory when recompiling changed
 * Groovy sources in development mode, ensuring complete source-directory segments are matched
 * rather than path substrings.
 */
@RestoreSystemProperties
class GrailsAppRecompileSpec extends Specification {

    @TempDir
    Path tempDir

    private List originalTraitInjectors

    void setup() {
        // grails-core's test classpath registers non-instantiable test TraitInjector fixtures in META-INF/grails.factories
        originalTraitInjectors = TraitInjectionUtils.@traitInjectors
        TraitInjectionUtils.@traitInjectors = []
        System.clearProperty(CompileStaticArtefactInjector.COMPILE_STATIC_SERVICES_PROPERTY)
        System.clearProperty(BuildSettings.PROJECT_TARGET_DIR)
    }

    void cleanup() {
        TraitInjectionUtils.@traitInjectors = originalTraitInjectors
    }

    void 'recompiling a service under #parentPath uses the inner project compileStatic options and output directory'() {
        given: 'an outer directory and an inner project with opposite compileStatic settings'
        recordServicesOptIn(tempDir.resolve('build'), tempDir, 'false')
        Path project = Files.createDirectories(tempDir.resolve(parentPath))
        recordServicesOptIn(project.resolve('build'), project, 'true')
        Path fallback = Files.createDirectories(tempDir.resolve('fallback'))

        Path validSource = writeSource(project.resolve('grails-app/services/demo/ShopService.groovy'), '''
            package demo

            class ShopService {
                String greet() {
                    'ok'
                }
            }
        ''')
        Path brokenSource = writeSource(project.resolve('grails-app/services/demo/BrokenShopService.groovy'), '''
            package demo

            class BrokenShopService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        ''')
        CompilerConfiguration validConfig = new CompilerConfiguration()

        when: 'a valid service is recompiled'
        new GrailsApp(Object).recompile(validSource.toFile(), validConfig, fallback.toString())

        then: 'compilation targets the inner project build classes directory'
        validConfig.targetDirectory.canonicalFile == project.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalFile
        Files.isRegularFile(project.resolve(BuildSettings.BUILD_CLASSES_PATH).resolve('demo/ShopService.class'))
        !Files.exists(tempDir.resolve(BuildSettings.BUILD_CLASSES_PATH))
        !Files.exists(fallback.resolve(BuildSettings.BUILD_CLASSES_PATH))

        when: 'a service with a type error is recompiled'
        new GrailsApp(Object).recompile(brokenSource.toFile(), new CompilerConfiguration(), fallback.toString())

        then: 'the inner project recorded services = true rejects it statically'
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('noSuchMethodHere')

        where:
        parentPath << [
                'grails-apps/shop',
                'grails-app/shop',
                'src/main/groovy/shop',
                'src/main/groovy-old/shop',
                'src/main/groovy-extra/shop'
        ]
    }

    void 'recompiling a source under #parentPath/#sourceDir resolves the nearest enclosing project root'() {
        given: 'an outer directory and an inner project with opposite compileStatic settings'
        recordServicesOptIn(tempDir.resolve('build'), tempDir, 'false')
        Path project = Files.createDirectories(tempDir.resolve(parentPath))
        recordServicesOptIn(project.resolve('build'), project, 'true')
        Path fallback = Files.createDirectories(tempDir.resolve('fallback'))

        Path validSource = writeSource(project.resolve("${sourceDir}/Helper.groovy"), """
            package ${pkg}

            class Helper {
                String value() {
                    'ok'
                }
            }
        """)
        Path annotatedSource = writeSource(project.resolve("${sourceDir}/AnnotatedHelperService.groovy"), """
            package ${pkg}

            import grails.artefact.Artefact

            @Artefact('Service')
            class AnnotatedHelperService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        """)
        CompilerConfiguration validConfig = new CompilerConfiguration()

        when: 'a valid Groovy source under src/main/groovy is recompiled'
        new GrailsApp(Object).recompile(validSource.toFile(), validConfig, fallback.toString())

        then: 'compilation targets the inner project build classes directory'
        validConfig.targetDirectory.canonicalFile == project.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalFile
        Files.isRegularFile(project.resolve(BuildSettings.BUILD_CLASSES_PATH).resolve("${pkg}/Helper.class"))
        !Files.exists(tempDir.resolve(BuildSettings.BUILD_CLASSES_PATH))
        !Files.exists(fallback.resolve(BuildSettings.BUILD_CLASSES_PATH))

        when: 'an @Artefact service under src/main/groovy with a type error is recompiled'
        new GrailsApp(Object).recompile(annotatedSource.toFile(), new CompilerConfiguration(), fallback.toString())

        then: 'the inner project recorded services = true is applied'
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('noSuchMethodHere')

        where:
        parentPath                   | sourceDir                | pkg
        'grails-apps/shop'           | 'src/main/groovy/demo'   | 'demo'
        'src/main/groovy-old/shop'   | 'src/main/groovy/demo'   | 'demo'
        'src/main/groovy-extra/shop' | 'src/main/groovy/demo'   | 'demo'
        'grails-app/shop'            | 'src/main/groovy/demo'   | 'demo'
        'src/main/groovy/shop'       | 'src/main/groovy/demo'   | 'demo'
        'grails-apps/shop'           | 'src/main/groovy/groovy' | 'groovy'
    }

    void 'recompiling a file outside complete grails-app or src/main/groovy directories falls back for #relativePath'() {
        given: 'an outer directory that would match a substring check and sets services = true'
        recordServicesOptIn(tempDir.resolve('build'), tempDir, 'true')
        Path fallback = Files.createDirectories(tempDir.resolve('fallback'))

        Path validSource = writeSource(tempDir.resolve(relativePath), '''
            package demo

            class Plain {
                String ok() {
                    'ok'
                }
            }
        ''')
        Path annotatedSource = writeSource(tempDir.resolve(relativePath).parent.resolve('PlainAnnotatedService.groovy'), '''
            package demo

            import grails.artefact.Artefact

            @Artefact('Service')
            class PlainAnnotatedService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        ''')
        CompilerConfiguration validConfig = new CompilerConfiguration()

        when: 'a valid source file is recompiled'
        new GrailsApp(Object).recompile(validSource.toFile(), validConfig, fallback.toString())

        then: 'it falls back to the reload location instead of matching the outer directory'
        validConfig.targetDirectory.canonicalFile == fallback.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalFile
        Files.isRegularFile(fallback.resolve(BuildSettings.BUILD_CLASSES_PATH).resolve('demo/Plain.class'))
        !Files.exists(tempDir.resolve(BuildSettings.BUILD_CLASSES_PATH))

        when: 'an @Artefact service in the same non-matching location is compiled'
        CompilerConfiguration annotatedConfig = new CompilerConfiguration()
        annotatedConfig.targetDirectory = Files.createDirectories(tempDir.resolve('out')).toFile()
        new GrailsApp(Object).compileGroovyFile(annotatedConfig, annotatedSource.toFile())

        then: 'it does not inherit the outer directory recorded services = true'
        noExceptionThrown()

        where:
        relativePath << [
                'grails-apps/shop/other/Plain.groovy',
                'src/main/groovy-old/shop/other/Plain.groovy',
                'src/main/groovy-extra/shop/other/Plain.groovy',
                'my-grails-app/shop/other/Plain.groovy',
                'main/groovy/shop/other/Plain.groovy'
        ]
    }

    void 'a parent traversal escaping grails-app does not match grails-app as the project root'() {
        given:
        Path project = Files.createDirectories(tempDir.resolve('shop'))
        Files.createDirectories(project.resolve('grails-app'))
        Path fallback = Files.createDirectories(tempDir.resolve('fallback'))
        writeSource(project.resolve('other/Escaped.groovy'), '''
            package demo

            class Escaped {
            }
        ''')
        File unnormalizedSource = project.resolve('grails-app/../other/Escaped.groovy').toFile()
        CompilerConfiguration config = new CompilerConfiguration()

        when:
        new GrailsApp(Object).recompile(unnormalizedSource, config, fallback.toString())

        then:
        config.targetDirectory.canonicalFile == fallback.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalFile
        Files.isRegularFile(fallback.resolve(BuildSettings.BUILD_CLASSES_PATH).resolve('demo/Escaped.class'))
        !Files.exists(project.resolve(BuildSettings.BUILD_CLASSES_PATH))
    }

    private static Path writeSource(Path path, String source) {
        Files.createDirectories(path.parent)
        Files.writeString(path, source.stripIndent())
        path
    }

    private static void recordServicesOptIn(Path buildDirectory, Path project, String optIn) {
        Files.createDirectories(buildDirectory)
        Files.writeString(buildDirectory.resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE), """\
            ${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${project.toString().replace(File.separator, '/')}
            ${CompileStaticArtefactInjector.COMPILE_STATIC_SERVICES_PROPERTY}=${optIn}
        """.stripIndent())
    }
}
