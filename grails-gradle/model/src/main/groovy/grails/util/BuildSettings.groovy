/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package grails.util

import java.util.regex.Pattern

import groovy.transform.CompileStatic

import grails.io.IOUtils

/**
 * Build time settings and configuration
 *
 * @author Graeme Rocher
 */
@CompileStatic
class BuildSettings {

    /**
     * The http proxy username
     */
    public static final String PROXY_HTTP_USER = 'http.proxyUser'
    /**
     * The http proxy password
     */
    public static final String PROXY_HTTP_PASSWORD = 'http.proxyPassword'
    /**
     * The proxy selector object to use when connecting remotely from the CLI
     */
    public static final String PROXY_SELECTOR = 'grails.proxy.selector'
    /**
     * The authenticator to use when connecting remotely from the CLI
     */
    public static final String AUTHENTICATOR = 'grails.proxy.authenticator'
    /**
     * Name of the System property that specifies the main class name
     */
    public static final String MAIN_CLASS_NAME = 'org.grails.MAIN_CLASS_NAME'

    /**
     * The name of the profile being used
     */
    public static final String PROFILE = 'grails.profile'
    /**
     * Specifies the profile repositories to use
     */
    public static final String PROFILE_REPOSITORIES = 'grails.profiles.repositories'

    public static final String BUILD_SCOPE = 'build'
    public static final String COMPILE_SCOPE = 'compileClasspath'
    public static final String RUNTIME_SCOPE = 'runtimeClasspath'
    public static final String TEST_SCOPE = 'testCompileClasspath'
    public static final String PROVIDED_SCOPE = 'provided'

    public static final String BUILD_SCOPE_DESC = 'Dependencies for the build system only'
    public static final String COMPILE_SCOPE_DESC = 'Dependencies placed on the classpath for compilation'
    public static final String RUNTIME_SCOPE_DESC = 'Dependencies needed at runtime but not for compilation'
    public static final String TEST_SCOPE_DESC = 'Dependencies needed for test compilation and execution but not at runtime'
    public static final String PROVIDED_SCOPE_DESC = 'Dependencies needed at development time, but not during deployment'

    public static final Map<String, String> SCOPE_TO_DESC = [
            (BUILD_SCOPE): BUILD_SCOPE_DESC,
            (PROVIDED_SCOPE): PROVIDED_SCOPE_DESC,
            (COMPILE_SCOPE): COMPILE_SCOPE_DESC,
            (RUNTIME_SCOPE): RUNTIME_SCOPE_DESC,
            (TEST_SCOPE): TEST_SCOPE_DESC
    ]

    public static final Pattern JAR_PATTERN = ~/^\S+\.jar$/

    /**
     * The compiler source level to use
     */
    public static final String COMPILER_SOURCE_LEVEL = 'grails.project.source.level'

    /**
     * The compiler source level to use
     */
    public static final String COMPILER_TARGET_LEVEL = 'grails.project.target.level'
    /**
     * The version of the servlet API
     */
    public static final String SERVLET_VERSION = 'grails.servlet.version'
    /**
     * The base directory of the application
     */
    public static final String APP_BASE_DIR = 'base.dir'

    /**
     * The system property that is {@code runtime} in a native image.
     */
    private static final String NATIVE_IMAGE_CODE = 'org.graalvm.nativeimage.imagecode'

    /**
     * The name of the system property for the Grails work directory.
     */
    public static final String WORK_DIR = 'grails.work.dir'

    /**
     * The name of the system property for the project work directory
     */
    public static final String PROJECT_WORK_DIR = 'grails.project.work.dir'

    public static final String OFFLINE_MODE = 'grails.offline.mode'

    /**
     * The name of the system property for {@link #RESOURCES_DIR} and {@link #BUILD_RESOURCES_PATH}.
     */
    public static final String PROJECT_RESOURCES_DIR = 'grails.project.resource.dir'

    /**
     * The name of the system property for project source directory. Must be set if changed from src/main/groovy
     */
    public static final String PROJECT_SOURCE_DIR = 'grails.project.source.dir'

    /**
     * The name of the system property for the project classes directory. Must be set if changed from build/main/classes.
     */
    public static final String PROJECT_CLASSES_DIR = 'grails.project.class.dir'

    /**
     * The name of the system property for project test classes directory. Must be set if changed from build/test/classes
     */
    public static final String PROJECT_TEST_CLASSES_DIR = 'grails.project.test.class.dir'

    /**
     * The name of the system property for test reported directory
     */
    public static final String PROJECT_TEST_REPORTS_DIR = 'grails.project.test.reports.dir'

    /**
     * The name of the system property for documentation output directory
     */
    public static final String PROJECT_DOCS_OUTPUT_DIR = 'grails.project.docs.output.dir'

    /**
     * The name of the property specification test locations, must be set of the directory is changed from src/test/groovy
     */
    public static final String PROJECT_TEST_SOURCE_DIR = 'grails.project.test.source.dir'

    /**
     * The name of the system property for {@link #TARGET_DIR}, the build directory relative to the project. The Grails
     * Gradle plugin passes it, so a changed Gradle build location is followed.
     */
    public static final String PROJECT_TARGET_DIR = 'grails.project.target.dir'

    /**
     * The name of the WAR file of the project
     */
    public static final String PROJECT_WAR_FILE = 'grails.project.war.file'

    /**
     * The name of the WAR file of the project
     */
    public static final String PROJECT_AUTODEPLOY_DIR = 'grails.project.autodeploy.dir'

    /**
     * A system property with this name is populated in the preparation phase of functional testing
     * with the base URL that tests should be run against.
     */
    public static final String FUNCTIONAL_BASE_URL_PROPERTY = 'grails.testing.functional.baseUrl'

    /**
     * The name of the working directory for commands that don't belong to a project (like create-app)
     */
    public static final String CORE_WORKING_DIR_NAME = '.core'

    /**
     *  A property name to enable/disable AST conversion of closures actions&tags to methods
     */
    public static final String CONVERT_CLOSURES_KEY = 'grails.compile.artefacts.closures.convert'

    /**
     * A property name that, when set to {@code true}, opts every controller into
     * {@code @GrailsCompileStatic} automatically during compilation.
     */
    public static final String COMPILE_STATIC_CONTROLLERS = 'grails.compile.artefacts.controllers.static'

    /**
     * A property name that, when set to {@code true}, opts every service into
     * {@code @GrailsCompileStatic} automatically during compilation.
     */
    public static final String COMPILE_STATIC_SERVICES = 'grails.compile.artefacts.services.static'

    /**
     * A property name that, when set to {@code true}, opts every tag library into
     * {@code @GrailsCompileStatic} automatically during compilation.
     */
    public static final String COMPILE_STATIC_TAGLIBS = 'grails.compile.artefacts.taglibs.static'

    /**
     * A property name that, when set to {@code true}, opts every interceptor into
     * {@code @GrailsCompileStatic} automatically during compilation.
     */
    public static final String COMPILE_STATIC_INTERCEPTORS = 'grails.compile.artefacts.interceptors.static'

    /**
     * The name of the file in the build directory of a project that records the values of
     * {@link #COMPILE_STATIC_CONTROLLERS}, {@link #COMPILE_STATIC_SERVICES}, {@link #COMPILE_STATIC_TAGLIBS} and
     * {@link #COMPILE_STATIC_INTERCEPTORS} the project is compiled with. Development reloading compiles changed classes
     * of the application and of its exploded plugins in one JVM, and reads there what applies to each.
     *
     * @since 9.0
     */
    public static final String COMPILE_STATIC_OPTIONS_FILE = 'grails-compile-static.properties'

    /**
     * The property of the {@link #COMPILE_STATIC_OPTIONS_FILE} that holds the directory of the project it belongs to.
     *
     * @since 9.0
     */
    public static final String COMPILE_STATIC_OPTIONS_PROJECT = 'project.directory'

    /**
     * The property of the {@link #COMPILE_STATIC_OPTIONS_FILE} that holds the directory the build of
     * the project compiles its Groovy classes to. Development reloading writes the changed classes of an exploded plugin
     * there; those of the application go to {@link #BUILD_CLASSES_PATH}.
     *
     * @since 9.0
     */
    public static final String COMPILE_STATIC_OPTIONS_CLASSES = 'classes.directory'

    /**
     * The property of the {@link #COMPILE_STATIC_OPTIONS_FILE} that holds the directory the build of
     * the project compiles its main Java sources ({@code src/main/java}) to. Development reloading writes changed Java
     * sources compiled by {@code compileJava} there so they are not shadowed by an existing copy on the runtime
     * classpath.
     *
     * @since 9.0
     */
    public static final String COMPILE_STATIC_OPTIONS_JAVA_CLASSES = 'java.classes.directory'

    /**
     * A property name that, when set to {@code true}, compiles every GSP page statically.
     *
     * <p>Unlike the artefact opt-ins above this is not a name of its own: it is the configuration
     * setting {@code grails.views.gsp.compileStatic}, stated as a system property so that it reaches
     * both the build's page compiler and the running application, which compiles a page again when it
     * changes. A page compiled one way by the build and another way while being developed would be
     * worse than not offering the build option at all.</p>
     */
    public static final String COMPILE_STATIC_GSP = 'grails.views.gsp.compileStatic'

    /**
     * A property name that, when set to {@code true}, holds every page to the names it declares
     * rather than only the pages that declare a model.
     *
     * <p>As with {@link #COMPILE_STATIC_GSP} this is the configuration setting
     * {@code grails.views.gsp.compileStaticConfig.strict} stated as a system property, so that it
     * reaches both the build's page compiler and the running application.</p>
     */
    public static final String COMPILE_STATIC_GSP_STRICT = 'grails.views.gsp.compileStaticConfig.strict'

    /**
     * A property name whose value lists, separated by the platform's path separator, files that
     * each name pages of a page compilation, one per line, as paths relative to the directory being
     * compiled. Such a page is optional: if it does not compile it is left out, with a warning,
     * rather than failing the compilation. A page generated from a template a dependency supplies is
     * one - it is an optimisation, and without it the page is produced when it is first rendered, as
     * it would be had nothing been generated. A page the application wrote, or generated from a
     * template of its own, is not.
     */
    public static final String OPTIONAL_GSP_PAGES = 'grails.views.gsp.optionalPages'

    /**
     * A property name whose value lists, separated by the platform's path separator, directories of
     * pages the build generated, to be compiled in the same page compilation as the directory being
     * compiled: each page is named by its path under the directory holding it, as though it were in
     * the directory being compiled, where a page at the same path takes precedence. A compiler that
     * does not know it compiles no generated page, which is then produced when it is first rendered.
     */
    public static final String GENERATED_GSP_VIEW_DIRECTORIES = 'grails.views.gsp.generatedViewDirectories'

    /**
     * A property name that selects the type of the {@code id} GORM injects into an entity that
     * declares none of its own.
     *
     * <p>{@link #GORM_DEFAULT_ID_TYPE_LONG}, the default, gives every entity a {@code Long} id.
     * {@link #GORM_DEFAULT_ID_TYPE_NATIVE} asks the GORM implementation the entity is mapped with for
     * its own default, so a Mongo entity is given a {@code String} id while a Hibernate entity keeps
     * {@code Long}.</p>
     */
    public static final String GORM_DEFAULT_ID_TYPE = 'grails.gorm.defaultIdType'

    /**
     * The {@link #GORM_DEFAULT_ID_TYPE} value that gives every entity a {@code Long} id.
     */
    public static final String GORM_DEFAULT_ID_TYPE_LONG = 'long'

    /**
     * The {@link #GORM_DEFAULT_ID_TYPE} value that defers to the GORM implementation an entity is
     * mapped with.
     */
    public static final String GORM_DEFAULT_ID_TYPE_NATIVE = 'native'

    /**
     * The base directory of the project. A native image has no project, so there it is the directory of the executable,
     * unless {@link #APP_BASE_DIR} names another.
     */
    public static final File BASE_DIR

    /**
     * Whether the application is running inside the development environment or deployed. A native image never runs
     * inside it, also when it is started in the directory of the project it was built from.
     */
    public static final boolean GRAILS_APP_DIR_PRESENT

    /**
     * The target directory of the project, null outside of the development environment
     */
    public static final File TARGET_DIR
    /**
     * The resources directory of the project, null outside of the development environment
     */
    public static final File RESOURCES_DIR
    /**
     * The classes directory of the project, null outside of the development environment
     */
    public static final File CLASSES_DIR
    public static final String RUN_EXECUTED = 'grails.run.executed'

    /**
     * The path to the build classes directory
     */
    public static final String BUILD_CLASSES_PATH

    /**
     * The path to the build resources directory, relative to the project: the {@link #PROJECT_RESOURCES_DIR} system
     * property, which the Gradle plugin passes, else {@code build/resources/main}
     */
    public static final String BUILD_RESOURCES_PATH

    public static final File SHARED_SETTINGS_FILE = new File("${System.getProperty('user.home')}/.grails/settings.groovy")

    /**
     * @return The version of Grails being used
     */
    static String getGrailsVersion() {
        BuildSettings.package.implementationVersion
    }

    /**
     * @return Whether the current version of Grails being used is a development version
     */
    static boolean isDevelopmentGrailsVersion() {
        BuildSettings.package.implementationVersion.endsWith('-SNAPSHOT')
    }

    static {
        BUILD_RESOURCES_PATH = System.getProperty(PROJECT_RESOURCES_DIR) ?: 'build/resources/main'
        boolean nativeImage = System.getProperty(NATIVE_IMAGE_CODE) == 'runtime'
        boolean grailsAppDirPresent = !nativeImage && (new File('grails-app').exists() || new File('Application.groovy').exists())
        if (!grailsAppDirPresent) {
            CLASSES_DIR = null
            BUILD_CLASSES_PATH = 'build/classes/main'
        }
        else {
            String fromSystem = System.getProperty(PROJECT_CLASSES_DIR)
            if (fromSystem) {
                CLASSES_DIR = new File(fromSystem)
                BUILD_CLASSES_PATH = fromSystem
            }
            else  {
                File groovyDir = new File('build/classes/groovy/main')
                if (groovyDir.exists()) {
                    BUILD_CLASSES_PATH = 'build/classes/groovy/main'
                    CLASSES_DIR = groovyDir
                }
                else {
                    BUILD_CLASSES_PATH = 'build/classes/main'
                    CLASSES_DIR = new File('build/classes/main')
                }
            }
        }
        BASE_DIR = System.getProperty(APP_BASE_DIR) ? new File(System.getProperty(APP_BASE_DIR)) :
                ((nativeImage ? executableDir() : IOUtils.findApplicationDirectoryFile()) ?: new File('.'))
        GRAILS_APP_DIR_PRESENT = !nativeImage &&
                (new File(BASE_DIR, 'grails-app').exists() || new File(BASE_DIR, 'Application.groovy').exists())
        TARGET_DIR = targetDir(System.getProperty('project.target.dir'), System.getProperty(PROJECT_TARGET_DIR), BASE_DIR)
        RESOURCES_DIR = !GRAILS_APP_DIR_PRESENT ? null : resourcesDir(System.getProperty(PROJECT_RESOURCES_DIR), BASE_DIR, TARGET_DIR)
    }

    /**
     * The directory of the executable of a native image, for {@link #BASE_DIR}. The working directory will not do: it is
     * often that of the project, whose sources and build output would then be taken for the application's, as in
     * development. What development does with them is not in an image, which would fail to start.
     *
     * @return the directory, or null where the operating system does not tell
     */
    private static File executableDir() {
        String executable = ProcessHandle.current().info().command().orElse(null)
        executable ? new File(executable).absoluteFile.parentFile : null
    }

    /**
     * {@link #TARGET_DIR}: {@code project.target.dir}, the only property read before, which a build sets by hand
     * ({@code -Dgrails.project.target.dir} given to Gradle reaches the application as it, the Gradle plugin passing
     * {@code grails.*} system properties on without their prefix), so a value set there is kept; else the
     * {@link #PROJECT_TARGET_DIR} the Gradle plugin passes, the build directory relative to the project; else
     * {@code build}. A relative one is joined to the application directory, an absolute one kept as it is. The
     * development restart marker ({@code .grailspid}) is kept there, so each build directory of one checkout has its own.
     *
     * @param byHand the {@code project.target.dir} system property, or null
     * @param fromPlugin the {@link #PROJECT_TARGET_DIR} system property, or null
     * @param baseDir the application directory
     * @return the target directory
     */
    private static File targetDir(String byHand, String fromPlugin, File baseDir) {
        String dir = byHand ?: fromPlugin ?: 'build'
        File file = new File(dir)
        file.absolute ? file : new File(baseDir, dir)
    }

    /**
     * {@link #RESOURCES_DIR}: a {@link #PROJECT_RESOURCES_DIR} that is relative, as the Gradle plugin passes it, joined
     * to the application directory rather than the working directory, which a build can move; one that is absolute
     * as it is; and without one, {@code resources/main} in the target directory.
     *
     * @param fromSystem the {@link #PROJECT_RESOURCES_DIR} system property, or null
     * @param baseDir the application directory
     * @param targetDir the target directory
     * @return the resources directory
     */
    private static File resourcesDir(String fromSystem, File baseDir, File targetDir) {
        if (!fromSystem) {
            return new File(targetDir, 'resources/main')
        }
        File dir = new File(fromSystem)
        dir.absolute ? dir : new File(baseDir, fromSystem)
    }
}
