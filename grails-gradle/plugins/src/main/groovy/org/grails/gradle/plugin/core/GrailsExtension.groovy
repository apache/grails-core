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

import groovy.transform.CompileStatic

import org.apache.tools.ant.taskdefs.condition.Os
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.dsl.DependencyHandler
import org.gradle.api.provider.Property

import grails.util.Environment

/**
 * A extension to the Gradle plugin to configure Grails settings
 *
 * @since 3.0
 */
@CompileStatic
class GrailsExtension {

    Project project
    PluginDefiner pluginDefiner

    /**
     * The default Grails BOM artifact name applied when {@link #bom} is not
     * overridden. Resolved as {@code org.apache.grails:grails-bom:$grailsVersion}.
     */
    static final String DEFAULT_BOM = 'grails-bom'

    GrailsExtension(Project project) {
        this.project = project
        this.pluginDefiner = new PluginDefiner(project)
        this.indy = project.objects.property(Boolean)
        this.preserveParameterNames = project.objects.property(Boolean).convention(true)
        this.compileStatic = project.objects.newInstance(GrailsCompileStaticOptions)
        this.gorm = project.objects.newInstance(GrailsGormOptions)
        this.i18n = project.objects.newInstance(GrailsI18nOptions)
        this.forgePackTest = project.objects.newInstance(GrailsForgePackTestOptions)
        this.cliAutoProvision = project.objects.property(Boolean).convention(project.provider {
            def fromProperty = project.findProperty('grailsCliAutoProvision')
            fromProperty == null ? Boolean.TRUE : Boolean.parseBoolean(fromProperty as String)
        })
        this.legacyCommandSupport = project.objects.property(Boolean).convention(Boolean.FALSE)
        this.bom = project.objects.property(String)
        // Use set() rather than convention() so that clearing the value (bom = null,
        // or the deprecated springDependencyManagement = false) results in no BOM being
        // applied, instead of silently falling back to the convention.
        this.bom.set(DEFAULT_BOM)
    }

    /**
     * What a build is told that still asks for the bridge that ran the commands of Grails 7, with
     * {@code grails { legacyCommandSupport = true }} or the project property
     * {@code grailsLegacyCommandSupport}.
     *
     * @since 10.0
     */
    public static final String LEGACY_COMMAND_SUPPORT_REMOVED =
            'legacyCommandSupport was removed in Grails 10: commands of Grails 7 are not run; see the upgrade notes'

    /**
     * Whether the plugin auto-provisions the tools of the project and its plugins. When enabled (the
     * default), the plugin adds {@code org.apache.grails:grails-core-cli} (the tool API) and
     * {@code org.apache.grails:grails-console} (the runner) to {@code grailsCli}, and the tool API to
     * {@code grailsCliStandalone}, and discovers every companion advertised by the application's
     * dependency graph — a plugin advertises its companions through the {@code Grails-Cli-Artifact}
     * and {@code Grails-Cli-Standalone-Artifact} manifest attributes of its runtime jar, and each goes
     * to the scope of its kind. The tools of plugins (e.g. the {@code dbm-*} or scaffolding tools)
     * therefore work with no additional build configuration. Opt out with
     * {@code grails { cliAutoProvision = false }} (or the {@code grailsCliAutoProvision} project
     * property) and declare {@code grailsCli} and {@code grailsCliStandalone} dependencies explicitly.
     */
    final Property<Boolean> cliAutoProvision

    /**
     * The bridge that ran the commands of Grails 7 was removed: a build that sets this to
     * {@code true}, with {@code legacyCommandSupport.set(true)} as with
     * {@code legacyCommandSupport = true}, fails with {@link #LEGACY_COMMAND_SUPPORT_REMOVED}.
     * {@code false}, which is what Grails 10 does, is taken as it is, and a build that reads the
     * property reads {@code false}. Kept for one major version so that the build says why, rather
     * than that the property does not exist; remove the line from the build.
     *
     * @deprecated the bridge for the commands of Grails 7 was removed
     */
    @Deprecated
    final Property<Boolean> legacyCommandSupport

    /**
     * Refuses {@code legacyCommandSupport = true} of a Groovy build script on the line that sets it.
     *
     * @param enabled whether the build asks for the bridge
     * @deprecated the bridge for the commands of Grails 7 was removed
     */
    @Deprecated
    void setLegacyCommandSupport(boolean enabled) {
        if (enabled) {
            throw new GradleException(LEGACY_COMMAND_SUPPORT_REMOVED)
        }
    }

    /**
     * Whether to invoke native2ascii on resource bundles
     */
    boolean native2ascii = !Os.isFamily(Os.FAMILY_WINDOWS)

    /**
     * Whether to use Ant to do the conversion
     */
    boolean native2asciiAnt = false

    /**
     * Whether assets should be packaged in META-INF/assets for plugins
     */
    boolean packageAssets = true

    /**
     * Whether grails annotation packages and common validation annotations should be default import packages.
     * When enabled, automatically imports:
     * - jakarta.validation.constraints.*
     * - grails.gorm.annotation.*
     * - grails.plugin.scaffolding.annotation.*
     */
    boolean importGrailsCommonAnnotations = false

    /**
     * Custom star imports to add to Groovy compilation configuration.
     * Users can add their own package imports that will be combined with
     * imports added by the importGrailsCommonAnnotations flag.
     */
    List<String> starImports = []

    /**
     * Lazy opt-ins for compiling controllers, services and tag libraries with {@code @GrailsCompileStatic}
     * automatically, configured through the nested {@code compileStatic} block. Each flag is a lazy
     * {@link Property} (read at compile time, not configuration time) and defaults to {@code false}:
     *
     * <pre>
     * grails {
     *     compileStatic {
     *         controllers = true
     *         services = true
     *         tagLibs = true
     *     }
     * }
     * </pre>
     *
     * Use {@code compileStatic { all = true }} as a shortcut to enable all three at once. A per-class
     * {@code @CompileDynamic} (or {@code @CompileStatic}/{@code @GrailsCompileStatic}) annotation always
     * wins over these defaults.
     */
    final GrailsCompileStaticOptions compileStatic

    /**
     * Configures the nested {@link #compileStatic} opt-ins.
     *
     * @param configureClosure a closure applied to the {@link GrailsCompileStaticOptions}
     */
    void compileStatic(@DelegatesTo(value = GrailsCompileStaticOptions, strategy = Closure.DELEGATE_FIRST) Closure<?> configureClosure) {
        configureClosure.delegate = this.compileStatic
        configureClosure.resolveStrategy = Closure.DELEGATE_FIRST
        configureClosure.call()
    }

    /**
     * GORM compilation options, configured through the nested {@code gorm} block:
     *
     * <pre>
     * grails {
     *     gorm {
     *         defaultIdType = 'native'
     *     }
     * }
     * </pre>
     *
     * @since 8.0
     */
    final GrailsGormOptions gorm

    /**
     * Configures the nested {@link #gorm} options.
     *
     * @param configureClosure a closure applied to the {@link GrailsGormOptions}
     * @since 8.0
     */
    void gorm(@DelegatesTo(value = GrailsGormOptions, strategy = Closure.DELEGATE_FIRST) Closure<?> configureClosure) {
        configureClosure.delegate = this.gorm
        configureClosure.resolveStrategy = Closure.DELEGATE_FIRST
        configureClosure.call()
    }

    /**
     * Message-bundle options, configured through the nested {@code i18n} block. Only needed to
     * disambiguate base names that cannot be inferred from file names alone.
     */
    final GrailsI18nOptions i18n

    /**
     * Configures the nested {@link #i18n} options.
     *
     * @param configureClosure a closure applied to the {@link GrailsI18nOptions}
     */
    void i18n(@DelegatesTo(value = GrailsI18nOptions, strategy = Closure.DELEGATE_FIRST) Closure<?> configureClosure) {
        configureClosure.delegate = this.i18n
        configureClosure.resolveStrategy = Closure.DELEGATE_FIRST
        configureClosure.call()
    }

    /**
     * How the Forge feature pack of a plugin is tested by the task {@code forgePackTest}, configured
     * through the nested {@code forgePackTest} block. Only a plugin with a pack in
     * {@code src/main/forge} has use for it:
     *
     * <pre>
     * grails {
     *     forgePackTest {
     *         fixture('mongo') {
     *             applicationType = 'rest-api'
     *             options = [data: 'mongodb']
     *         }
     *     }
     * }
     * </pre>
     *
     * @since 10.0
     */
    final GrailsForgePackTestOptions forgePackTest

    /**
     * Configures the nested {@link #forgePackTest} options.
     *
     * @param configureClosure a closure applied to the {@link GrailsForgePackTestOptions}
     * @since 10.0
     */
    void forgePackTest(@DelegatesTo(value = GrailsForgePackTestOptions, strategy = Closure.DELEGATE_FIRST) Closure<?> configureClosure) {
        configureClosure.delegate = this.forgePackTest
        configureClosure.resolveStrategy = Closure.DELEGATE_FIRST
        configureClosure.call()
    }

    /**
     * @deprecated The Spring Dependency Management plugin has been replaced with Gradle's native
     * {@code platform()} support plus lightweight property-based version overrides
     * supplied by the {@code org.apache.grails.gradle.bom-property-overrides} plugin.
     * Set version overrides in {@code gradle.properties} or via {@code ext['property.name']}
     * instead. For backward compatibility, setting this property to {@code false} is still
     * honored as {@code bom = null} so existing opt-outs (which previously prevented
     * the Spring Dependency Management BOM from being applied) continue to disable the
     * automatic Grails BOM {@code platform()} application. New builds should set
     * {@link #bom} directly.
     */
    @Deprecated
    boolean springDependencyManagement = true

    /**
     * Backward-compatible setter for the deprecated {@link #springDependencyManagement} flag.
     * Disabling it clears {@link #bom} (equivalent to {@code grails { bom = null }}) so projects
     * that still opt out via {@code grails { springDependencyManagement = false }} do not
     * unexpectedly receive the Grails BOM {@code platform()} after the migration away from the
     * Spring Dependency Management plugin.
     */
    @Deprecated
    void setSpringDependencyManagement(boolean enabled) {
        this.@springDependencyManagement = enabled
        if (!enabled) {
            this.bom.set((String) null)
        }
    }

    /**
     * Whether the Micronaut auto-setup should run when the `grails-micronaut` plugin is detected.
     * When enabled, the Grails Gradle plugin:
     * <ul>
     *   <li>validates that a Micronaut-compatible Grails BOM is applied as `enforcedPlatform` and fails
     *       the build at configuration time with an actionable error if not;</li>
     *   <li>keeps Micronaut dependency management aligned with the Grails BOM variant selected by the
     *       application.</li>
     * </ul>
     * Disabling this is rarely appropriate; consumer projects should normally apply the BOM as
     * `enforcedPlatform` so that the Micronaut platform cannot override grails-bom-managed versions.
     */
    boolean micronautAutoSetup = true

    /**
     * Whether Groovy compiles dynamic calls with the JVM's invokedynamic instruction (indy) or with classic
     * call sites. Unset by default: the Grails plugin then leaves every Groovy compile task at the Groovy
     * compiler's own default, which is invokedynamic. Set it to {@code false} to compile classic call sites;
     * on Groovy 6 those need {@code org.apache.groovy:groovy-callsite} on the classpath, which the
     * application declares itself, at the version the Grails BOM manages. A value set here is applied to every
     * {@code GroovyCompile} task after the build script has run.
     */
    final Property<Boolean> indy

    void setIndy(boolean enabled) {
        this.indy.set(enabled)
    }

    /**
     * Keep method and constructor parameter names in class files, allowing frameworks such as Spring to use parameter
     * names for dependency resolution, including autowiring by name without requiring annotations such as @Qualifier.
     */
    final Property<Boolean> preserveParameterNames

    /**
     * The Grails BOM that the Grails Gradle plugin automatically applies as a Gradle
     * {@code platform()} (or {@code enforcedPlatform()} for the Micronaut variants) on every
     * declarable project configuration, alongside the
     * {@code org.apache.grails.gradle.bom-property-overrides} plugin for property-based
     * version overrides.
     *
     * <p>The value is the BOM <strong>artifact name</strong> within the
     * {@code org.apache.grails} group; the plugin resolves it as
     * {@code org.apache.grails:$bom:$grailsVersion}. Exactly one BOM is ever applied.</p>
     *
     * <p>Defaults to {@code grails-bom}. Set it to a different curated variant when the
     * application needs that BOM instead - for example:</p>
     *
     * <pre>
     * grails {
     *     bom = 'grails-micronaut-bom'   // applied as an enforcedPlatform
     * }
     * </pre>
     *
     * <p>Set it to {@code null} (or use the deprecated
     * {@code grails { springDependencyManagement = false }}) to suppress the automatic BOM
     * application entirely - for example when you want to declare the
     * {@code platform()}/{@code enforcedPlatform()} by hand (and apply
     * {@code org.apache.grails.gradle.bom-property-overrides} explicitly if you still
     * want {@code gradle.properties} / {@code ext['...']} overrides):</p>
     *
     * <pre>
     * grails {
     *     bom = null
     * }
     * </pre>
     *
     * <p>The Micronaut variants ({@code grails-micronaut-bom},
     * {@code grails-hibernate5-micronaut-bom}, and {@code grails-hibernate7-micronaut-bom})
     * are applied as an {@code enforcedPlatform}
     * because the Micronaut platform would otherwise override their managed versions via
     * conflict resolution. All other BOMs are applied as a regular {@code platform}.</p>
     *
     * @since 8.0
     */
    final Property<String> bom

    /**
     * DSL setter for {@link #bom}. A {@code null} or blank value clears the property so that
     * no BOM is applied automatically; any other value is used verbatim as the BOM artifact name.
     */
    void setBom(String value) {
        String trimmed = value?.trim()
        if (trimmed) {
            this.bom.set(trimmed)
        }
        else {
            this.bom.set((String) null)
        }
    }

    DependencyHandler getPlugins() {
        if (pluginDefiner == null) {
            pluginDefiner = new PluginDefiner(project)
        }

        pluginDefiner
    }

    /**
     * Allows defining plugins in the available scopes
     */
    void plugins(@DelegatesTo(DependencyHandler) Closure configureClosure) {
        if (pluginDefiner == null) {
            pluginDefiner = new PluginDefiner(project)
        }
        pluginDefiner.grailsRun = developmentRun
        configureClosure.delegate = plugins
        configureClosure.resolveStrategy = Closure.DELEGATE_FIRST
        configureClosure.call()
    }

    boolean isDevelopmentRun() {
        boolean devMode = Environment.developmentEnvironmentAvailable && Environment.developmentMode
        if (!devMode) {
            return false
        }

        project.gradle.startParameter.taskNames.any { String taskName -> taskName in ['bootRun', 'console'] } || project.hasProperty('force.grails.exploded')
    }
}
