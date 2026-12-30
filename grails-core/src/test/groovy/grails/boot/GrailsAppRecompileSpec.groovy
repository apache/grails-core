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

import grails.core.DefaultGrailsApplication
import grails.util.BuildSettings
import org.grails.compiler.injection.CompileStaticArtefactInjector
import org.grails.compiler.injection.TraitInjectionUtils
import org.grails.io.watch.DirectoryWatcher
import org.grails.plugins.BinaryGrailsPlugin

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
        System.clearProperty(BuildSettings.COMPILE_STATIC_OPTIONS_FILES)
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

    void 'recompiling a service in package demo.src.main.groovy under #parentPath uses the project output directory and services opt-in'() {
        given: 'a project with services = true and a service whose package path contains src/main/groovy'
        recordServicesOptIn(tempDir.resolve('build'), tempDir, 'false')
        Path project = Files.createDirectories(tempDir.resolve(parentPath))
        recordServicesOptIn(project.resolve('build'), project, 'true')
        Path fallback = Files.createDirectories(tempDir.resolve('fallback'))

        Path validSource = writeSource(project.resolve('grails-app/services/demo/src/main/groovy/BookService.groovy'), '''
            package demo.src.main.groovy

            class BookService {
                String title() {
                    'ok'
                }
            }
        ''')
        Path brokenSource = writeSource(project.resolve('grails-app/services/demo/src/main/groovy/BrokenBookService.groovy'), '''
            package demo.src.main.groovy

            class BrokenBookService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        ''')
        CompilerConfiguration validConfig = new CompilerConfiguration()

        when: 'the valid service is recompiled'
        new GrailsApp(Object).recompile(validSource.toFile(), validConfig, fallback.toString())

        then: 'classes are written under the project build directory, not under the source tree'
        validConfig.targetDirectory.canonicalFile == project.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalFile
        Files.isRegularFile(project.resolve(BuildSettings.BUILD_CLASSES_PATH).resolve('demo/src/main/groovy/BookService.class'))
        !Files.exists(project.resolve('grails-app/services/demo/build'))
        !Files.exists(tempDir.resolve(BuildSettings.BUILD_CLASSES_PATH))
        !Files.exists(fallback.resolve(BuildSettings.BUILD_CLASSES_PATH))

        when: 'a service with a type error in the same package is recompiled'
        new GrailsApp(Object).recompile(brokenSource.toFile(), new CompilerConfiguration(), fallback.toString())

        then: 'the project recorded services = true opt-in is enforced'
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('noSuchMethodHere')

        where:
        parentPath << [
                'shop',
                'grails-apps/shop',
                'grails-app/shop'
        ]
    }

    void 'recompiling a service in package demo.src.main.groovy without recorded options still writes under the project root'() {
        given: 'a project with no build directory or build.gradle yet'
        Path project = Files.createDirectories(tempDir.resolve('shop'))
        Path fallback = Files.createDirectories(tempDir.resolve('fallback'))
        Path validSource = writeSource(project.resolve('grails-app/services/demo/src/main/groovy/BookService.groovy'), '''
            package demo.src.main.groovy

            class BookService {
                String title() {
                    'ok'
                }
            }
        ''')
        CompilerConfiguration config = new CompilerConfiguration()

        when:
        new GrailsApp(Object).recompile(validSource.toFile(), config, fallback.toString())

        then:
        config.targetDirectory.canonicalFile == project.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalFile
        Files.isRegularFile(project.resolve(BuildSettings.BUILD_CLASSES_PATH).resolve('demo/src/main/groovy/BookService.class'))
        !Files.exists(project.resolve('grails-app/services/demo/build'))
    }

    void 'recompiling a source in package demo.src.main.groovy under src/main/groovy targets the enclosing project'() {
        given:
        Path project = Files.createDirectories(tempDir.resolve('grails-apps/shop'))
        recordServicesOptIn(project.resolve('build'), project, 'true')
        Path fallback = Files.createDirectories(tempDir.resolve('fallback'))
        Path validSource = writeSource(project.resolve('src/main/groovy/demo/src/main/groovy/BookHelper.groovy'), '''
            package demo.src.main.groovy

            class BookHelper {
                String ok() {
                    'ok'
                }
            }
        ''')
        Path brokenSource = writeSource(project.resolve('src/main/groovy/demo/src/main/groovy/BrokenBookHelperService.groovy'), '''
            package demo.src.main.groovy

            import grails.artefact.Artefact

            @Artefact('Service')
            class BrokenBookHelperService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        ''')
        CompilerConfiguration validConfig = new CompilerConfiguration()

        when:
        new GrailsApp(Object).recompile(validSource.toFile(), validConfig, fallback.toString())

        then:
        validConfig.targetDirectory.canonicalFile == project.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalFile
        Files.isRegularFile(project.resolve(BuildSettings.BUILD_CLASSES_PATH).resolve('demo/src/main/groovy/BookHelper.class'))
        !Files.exists(project.resolve('src/main/groovy/demo/build'))

        when:
        new GrailsApp(Object).recompile(brokenSource.toFile(), new CompilerConfiguration(), fallback.toString())

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('noSuchMethodHere')
    }

    void 'known watched project source roots disambiguate nested source-root names across app and exploded plugins'() {
        given: 'an application and an exploded plugin registered with the directory watcher'
        Path appProject = Files.createDirectories(tempDir.resolve('grails-apps/app'))
        Path pluginProject = Files.createDirectories(tempDir.resolve('grails-apps/plugin'))
        recordServicesOptIn(appProject.resolve('build'), appProject, 'false')
        recordServicesOptIn(pluginProject.resolve('build'), pluginProject, 'true')

        GrailsApp app = new GrailsApp(Object)
        DirectoryWatcher watcher = new DirectoryWatcher()
        app.configureDirectoryWatcher(watcher, appProject.toString())
        app.configureDirectoryWatcher(watcher, pluginProject.toString())

        Path pluginValid = writeSource(pluginProject.resolve('grails-app/services/demo/src/main/groovy/BookService.groovy'), '''
            package demo.src.main.groovy

            class BookService {
                String ok() {
                    'ok'
                }
            }
        ''')
        Path pluginBroken = writeSource(pluginProject.resolve('grails-app/services/demo/src/main/groovy/BrokenBookService.groovy'), '''
            package demo.src.main.groovy

            class BrokenBookService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        ''')
        Path appMirrorSource = writeSource(appProject.resolve('src/main/groovy/demo/grails-app/BookHelper.groovy'), '''
            class BookHelper {
                String ok() {
                    'ok'
                }
            }
        ''')

        CompilerConfiguration pluginConfig = new CompilerConfiguration()
        CompilerConfiguration appConfig = new CompilerConfiguration()

        when: 'a plugin service in package demo.src.main.groovy is recompiled with the app reload location'
        app.recompile(pluginValid.toFile(), pluginConfig, appProject.toString())

        then: 'the watched plugin root wins over the nested src/main/groovy package path'
        pluginConfig.targetDirectory.canonicalFile == pluginProject.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalFile
        Files.isRegularFile(pluginProject.resolve(BuildSettings.BUILD_CLASSES_PATH).resolve('demo/src/main/groovy/BookService.class'))
        !Files.exists(pluginProject.resolve('grails-app/services/demo/build'))

        when: 'a broken service in that plugin package is recompiled'
        app.recompile(pluginBroken.toFile(), new CompilerConfiguration(), appProject.toString())

        then: 'the plugin recorded services = true opt-in is applied'
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('noSuchMethodHere')

        when: 'a source inside app/src/main/groovy has a nested directory named grails-app'
        app.recompile(appMirrorSource.toFile(), appConfig, appProject.toString())

        then: 'the watched app src/main/groovy source root owns it'
        appConfig.targetDirectory.canonicalFile == appProject.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalFile
        Files.isRegularFile(appProject.resolve(BuildSettings.BUILD_CLASSES_PATH).resolve('BookHelper.class'))
        !Files.exists(appProject.resolve('src/main/groovy/demo/build'))

        when: 'a nested watched project is also registered under an outer watched project'
        Path nestedPlugin = Files.createDirectories(appProject.resolve('grails-app/nested-plugin'))
        recordServicesOptIn(nestedPlugin.resolve('build'), nestedPlugin, 'true')
        app.configureDirectoryWatcher(watcher, nestedPlugin.toString())
        Path nestedHelper = writeSource(nestedPlugin.resolve('src/main/groovy/demo/NestedPluginHelper.groovy'), '''
            package demo

            class NestedPluginHelper {
                String ok() {
                    'ok'
                }
            }
        ''')
        CompilerConfiguration nestedConfig = new CompilerConfiguration()
        app.recompile(nestedHelper.toFile(), nestedConfig, appProject.toString())

        then: 'the deeper watched source root selects the nested plugin project'
        nestedConfig.targetDirectory.canonicalFile == nestedPlugin.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalFile
        Files.isRegularFile(nestedPlugin.resolve(BuildSettings.BUILD_CLASSES_PATH).resolve('demo/NestedPluginHelper.class'))
    }

    void 'reload matches build precedence for unset vs explicit false when JVM services property is #jvmProperty and recorded is #recorded'() {
        given:
        if (jvmProperty != null) {
            System.setProperty(CompileStaticArtefactInjector.COMPILE_STATIC_SERVICES_PROPERTY, jvmProperty)
        }
        Path project = Files.createDirectories(tempDir.resolve('shop'))
        Path buildDir = Files.createDirectories(project.resolve('build'))
        StringBuilder props = new StringBuilder()
        props.append("${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${project.toString().replace(File.separator, '/')}\n")
        if (recorded != null) {
            props.append("${CompileStaticArtefactInjector.COMPILE_STATIC_SERVICES_PROPERTY}=${recorded}\n")
        }
        Files.writeString(buildDir.resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE), props.toString())

        Path brokenSource = writeSource(project.resolve('grails-app/services/demo/PrecedenceService.groovy'), '''
            package demo

            class PrecedenceService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        ''')
        Path fallback = Files.createDirectories(tempDir.resolve('fallback'))

        when:
        String failure = null
        try {
            new GrailsApp(Object).recompile(brokenSource.toFile(), new CompilerConfiguration(), fallback.toString())
        } catch (MultipleCompilationErrorsException e) {
            failure = e.message
        }

        then:
        (failure != null) == refused
        !refused || failure.contains('noSuchMethodHere')

        where:
        recorded | jvmProperty | refused
        null     | null        | false
        null     | 'true'      | true
        'false'  | 'true'      | false
        'false'  | null        | false
        'true'   | null        | true
        'true'   | 'false'     | true
    }

    void 'reload finds options of a plugin with a moved build directory via COMPILE_STATIC_OPTIONS_FILES while the app uses build'() {
        given: 'an app using build/ with services = false and a plugin using output/ with services = true'
        System.setProperty(BuildSettings.PROJECT_TARGET_DIR, 'build')
        Path appProject = Files.createDirectories(tempDir.resolve('app'))
        Path pluginProject = Files.createDirectories(tempDir.resolve('plugin'))
        recordServicesOptIn(appProject.resolve('build'), appProject, 'false')
        recordServicesOptIn(pluginProject.resolve('output'), pluginProject, 'true',
                pluginProject.resolve('output/classes/groovy/main'))
        System.setProperty(BuildSettings.COMPILE_STATIC_OPTIONS_FILES, [
                appProject.resolve('build').resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE).toAbsolutePath().toString(),
                pluginProject.resolve('output').resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE).toAbsolutePath().toString()
        ].join(File.pathSeparator))

        Path appBroken = writeSource(appProject.resolve('grails-app/services/demo/AppService.groovy'), '''
            package demo

            class AppService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        ''')
        Path pluginValid = writeSource(pluginProject.resolve('grails-app/services/demo/ValidPluginService.groovy'), '''
            package demo

            class ValidPluginService {
                String greet() {
                    'ok'
                }
            }
        ''')
        Path pluginBroken = writeSource(pluginProject.resolve('grails-app/services/demo/PluginService.groovy'), '''
            package demo

            class PluginService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        ''')
        CompilerConfiguration validPluginConfig = new CompilerConfiguration()

        when: 'the app service is reloaded'
        new GrailsApp(Object).recompile(appBroken.toFile(), new CompilerConfiguration(), appProject.toString())

        then: 'app services = false allows it to compile dynamically'
        noExceptionThrown()

        when: 'a valid plugin service is reloaded'
        new GrailsApp(Object).recompile(pluginValid.toFile(), validPluginConfig, appProject.toString())

        then: 'compiled classes go to plugin/output/classes/groovy/main and plugin/build is not created'
        validPluginConfig.targetDirectory.canonicalFile == pluginProject.resolve('output/classes/groovy/main').toFile().canonicalFile
        Files.isRegularFile(pluginProject.resolve('output/classes/groovy/main/demo/ValidPluginService.class'))
        !Files.exists(pluginProject.resolve('build'))

        when: 'the broken plugin service is reloaded while plugin/build does not exist'
        new GrailsApp(Object).recompile(pluginBroken.toFile(), new CompilerConfiguration(), appProject.toString())

        then: 'plugin/output/grails-compile-static.properties is found and rejects the type error'
        !Files.exists(pluginProject.resolve('build'))
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('noSuchMethodHere')
    }

    void 'reload discovers a moved plugin build directory from targetDirectory and BinaryGrailsPlugin exposes classesDirectory'() {
        given: 'a plugin whose classes and options live under plugin/output/ with no COMPILE_STATIC_OPTIONS_FILES property'
        Path pluginProject = Files.createDirectories(tempDir.resolve('plugin'))
        Files.createDirectories(pluginProject.resolve('grails-app'))
        Path pluginClasses = Files.createDirectories(pluginProject.resolve('output/classes/groovy/main'))
        recordServicesOptIn(pluginProject.resolve('output'), pluginProject, 'true')

        Path pluginDescriptorSource = writeSource(pluginProject.resolve('src/main/groovy/demo/MovedOutputGrailsPlugin.groovy'), '''
            package demo

            class MovedOutputGrailsPlugin {
                def version = '1.0'
            }
        ''')
        CompilerConfiguration descriptorConfig = new CompilerConfiguration()
        descriptorConfig.targetDirectory = pluginClasses.toFile()
        new GrailsApp(Object).compileGroovyFile(descriptorConfig, pluginDescriptorSource.toFile())

        URLClassLoader pluginLoader = new URLClassLoader([pluginClasses.toUri().toURL()] as URL[], getClass().classLoader)
        Class<?> pluginClass = pluginLoader.loadClass('demo.MovedOutputGrailsPlugin')
        BinaryGrailsPlugin binaryPlugin = new BinaryGrailsPlugin(pluginClass, null, new DefaultGrailsApplication())

        Path pluginBroken = writeSource(pluginProject.resolve('grails-app/services/demo/MovedPluginService.groovy'), '''
            package demo

            class MovedPluginService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        ''')
        CompilerConfiguration reloadConfig = new CompilerConfiguration()
        reloadConfig.targetDirectory = pluginClasses.toFile()

        expect: 'BinaryGrailsPlugin reports both the plugin project root and its moved exploded classes directory'
        binaryPlugin.projectDirectory.canonicalFile == pluginProject.toFile().canonicalFile
        binaryPlugin.classesDirectory.canonicalFile == pluginClasses.toFile().canonicalFile

        when: 'a broken service is compiled targeting the moved plugin classes directory'
        new GrailsApp(Object).compileGroovyFile(reloadConfig, pluginBroken.toFile())

        then: 'plugin/output/grails-compile-static.properties is found via the classes directory ancestor'
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('noSuchMethodHere')

        cleanup:
        pluginLoader?.close()
    }

    void 'a custom options file path outside the project does not redirect classes unless classes.directory is explicitly recorded'() {
        given: 'an options file placed at a custom location outside the project'
        Path project = Files.createDirectories(tempDir.resolve('shop'))
        Path customDir = Files.createDirectories(tempDir.resolve('custom-metadata'))
        Path optionsFile = customDir.resolve('options.properties')
        Files.writeString(optionsFile, """\
            ${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${project.toString().replace(File.separator, '/')}
            ${CompileStaticArtefactInjector.COMPILE_STATIC_SERVICES_PROPERTY}=true
        """.stripIndent())
        System.setProperty(BuildSettings.COMPILE_STATIC_OPTIONS_FILES, optionsFile.toAbsolutePath().toString())

        Path validSource = writeSource(project.resolve('grails-app/services/demo/CustomPathService.groovy'), '''
            package demo

            class CustomPathService {
                String ok() {
                    'ok'
                }
            }
        ''')
        CompilerConfiguration configWithoutClassesDir = new CompilerConfiguration()

        when: 'recompiling without classes.directory recorded in the custom options file'
        new GrailsApp(Object).recompile(validSource.toFile(), configWithoutClassesDir, project.toString())

        then: 'compiled classes go to the project default classes dir, never under custom-metadata/'
        configWithoutClassesDir.targetDirectory.canonicalFile == project.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalFile
        Files.isRegularFile(project.resolve(BuildSettings.BUILD_CLASSES_PATH).resolve('demo/CustomPathService.class'))
        !Files.exists(customDir.resolve('classes'))

        when: 'classes.directory IS explicitly recorded in the custom options file'
        Path explicitClassesDir = tempDir.resolve('explicit-classes/main')
        Files.writeString(optionsFile, """\
            ${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${project.toString().replace(File.separator, '/')}
            ${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=${explicitClassesDir.toString().replace(File.separator, '/')}
            ${CompileStaticArtefactInjector.COMPILE_STATIC_SERVICES_PROPERTY}=true
        """.stripIndent())
        CompilerConfiguration configWithClassesDir = new CompilerConfiguration()
        new GrailsApp(Object).recompile(validSource.toFile(), configWithClassesDir, project.toString())

        then: 'compiled classes target the recorded classes.directory independently of the options file parent'
        configWithClassesDir.targetDirectory.canonicalFile == explicitClassesDir.toFile().canonicalFile
        Files.isRegularFile(explicitClassesDir.resolve('demo/CustomPathService.class'))
        !Files.exists(customDir.resolve('classes'))
    }

    void 'a malformed compileStatic options file from another project does not interrupt unrelated reloads'() {
        given: 'a malformed properties file listed before the valid project options file'
        Path brokenMetadata = tempDir.resolve('other-project/build/grails-compile-static.properties')
        Files.createDirectories(brokenMetadata.parent)
        Files.writeString(brokenMetadata, 'project.directory=\\uZZZZ\n')

        Path project = Files.createDirectories(tempDir.resolve('shop'))
        recordServicesOptIn(project.resolve('output'), project, 'true',
                project.resolve('output/classes/groovy/main'))
        System.setProperty(BuildSettings.COMPILE_STATIC_OPTIONS_FILES, [
                brokenMetadata.toAbsolutePath().toString(),
                project.resolve('output').resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE).toAbsolutePath().toString()
        ].join(File.pathSeparator))

        Path brokenSource = writeSource(project.resolve('grails-app/services/demo/ResilientService.groovy'), '''
            package demo

            class ResilientService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        ''')

        when: 'the valid project reloads despite the earlier malformed file'
        new GrailsApp(Object).recompile(brokenSource.toFile(), new CompilerConfiguration(), project.toString())

        then: 'the malformed file is skipped and the valid project options are enforced'
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('noSuchMethodHere')
    }

    void 'options files with NUL path values do not fail unrelated reloads or break default classes directory fallback'() {
        given: 'an unrelated options file whose project.directory contains a NUL character'
        Path nulOwnerMetadata = tempDir.resolve('other-nul/build/grails-compile-static.properties')
        Files.createDirectories(nulOwnerMetadata.parent)
        Files.writeString(nulOwnerMetadata, "${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=bad\\u0000path\n")

        and: 'a valid project options file whose classes.directory contains a NUL character'
        Path project = Files.createDirectories(tempDir.resolve('shop'))
        Path validMetadata = project.resolve('output').resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE)
        Files.createDirectories(validMetadata.parent)
        Files.writeString(validMetadata, """\
            ${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${project.toString().replace(File.separator, '/')}
            ${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=bad\\u0000classes
            ${CompileStaticArtefactInjector.COMPILE_STATIC_SERVICES_PROPERTY}=true
        """.stripIndent())
        System.setProperty(BuildSettings.COMPILE_STATIC_OPTIONS_FILES, [
                "bad\u0000entry",
                nulOwnerMetadata.toAbsolutePath().toString(),
                validMetadata.toAbsolutePath().toString()
        ].join(File.pathSeparator))

        Path validSource = writeSource(project.resolve('grails-app/services/demo/NulSafeService.groovy'), '''
            package demo

            class NulSafeService {
                String ok() {
                    'ok'
                }
            }
        ''')
        CompilerConfiguration validConfig = new CompilerConfiguration()

        when: 'recompiling a valid service in the project'
        new GrailsApp(Object).recompile(validSource.toFile(), validConfig, project.toString())

        then: 'the NUL entries are ignored cleanly and classes fall back to the default project classes directory'
        validConfig.targetDirectory.canonicalFile == project.resolve(BuildSettings.BUILD_CLASSES_PATH).toFile().canonicalFile
        Files.isRegularFile(project.resolve(BuildSettings.BUILD_CLASSES_PATH).resolve('demo/NulSafeService.class'))

        when: 'recompiling a broken service in the same project'
        Path brokenSource = writeSource(project.resolve('grails-app/services/demo/NulCheckedService.groovy'), '''
            package demo

            class NulCheckedService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        ''')
        new GrailsApp(Object).recompile(brokenSource.toFile(), new CompilerConfiguration(), project.toString())

        then: 'the valid project opt-in is still enforced'
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('noSuchMethodHere')
    }

    private static Path writeSource(Path path, String source) {
        Files.createDirectories(path.parent)
        Files.writeString(path, source.stripIndent())
        path
    }

    private static void recordServicesOptIn(Path buildDirectory, Path project, String optIn, Path classesDirectory = null) {
        Files.createDirectories(buildDirectory)
        StringBuilder content = new StringBuilder()
        content.append("${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${project.toString().replace(File.separator, '/')}\n")
        if (classesDirectory != null) {
            content.append("${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=${classesDirectory.toString().replace(File.separator, '/')}\n")
        }
        content.append("${CompileStaticArtefactInjector.COMPILE_STATIC_SERVICES_PROPERTY}=${optIn}\n")
        Files.writeString(buildDirectory.resolve(BuildSettings.COMPILE_STATIC_OPTIONS_FILE), content.toString())
    }
}
