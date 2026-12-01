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

package org.apache.grails.buildsrc

import java.util.concurrent.atomic.AtomicBoolean

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic
import org.cyclonedx.gradle.CyclonedxDirectTask
import org.cyclonedx.model.Component
import org.cyclonedx.model.ExternalReference
import org.cyclonedx.model.License
import org.cyclonedx.model.LicenseChoice
import org.cyclonedx.model.OrganizationalContact
import org.cyclonedx.model.OrganizationalEntity
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.Transformer
import org.gradle.api.artifacts.ArtifactView
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.DependencyResult
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.artifacts.result.ResolvedVariantResult
import org.gradle.api.file.CopySpec
import org.gradle.api.file.Directory
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFile
import org.gradle.api.java.archives.Manifest
import org.gradle.api.logging.Logger
import org.gradle.api.provider.Provider
import org.gradle.api.specs.Spec
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.bundling.Jar

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

import static org.apache.grails.buildsrc.GradleUtils.lookupProperty

@CompileStatic
class SbomPlugin implements Plugin<Project> {

    /** The plugin that publishes the companions with a plugin's tools: GrailsCliArtifactGradlePlugin.PLUGIN_ID in grails-gradle. */
    static final String CLI_ARTIFACT_PLUGIN_ID = 'org.apache.grails.gradle.grails-plugin-cli'

    /**
     * The companion with the tools the build runs ({@code src/cli}). The names are those of ToolBuildNames in
     * grails-gradle-model: the source set {@code cli}, the artifact suffix {@code -cli} and the extra property
     * {@code cliArtifactId}.
     */
    static final ToolCompanion CLI_COMPANION = new ToolCompanion('cyclonedxCliBom', 'cyclonedx-cli', 'cli', '-cli', 'cliArtifactId')

    /**
     * The companion with the tools that run as a process of their own ({@code src/standalone}). The names are
     * those of ToolBuildNames in grails-gradle-model: the source set {@code standalone}, the artifact suffix
     * {@code -cli-standalone} and the extra property {@code cliStandaloneArtifactId}.
     */
    static final ToolCompanion STANDALONE_COMPANION = new ToolCompanion('cyclonedxCliStandaloneBom', 'cyclonedx-cli-standalone',
            'standalone', '-cli-standalone', 'cliStandaloneArtifactId')

    /**
     * A companion artifact of a plugin, with its tools: what its SBOM is built from and packed into, and how the
     * project says that it publishes the companion.
     */
    static final class ToolCompanion {

        /** The task that builds the SBOM of the companion */
        final String bomTaskName

        /** The directory under {@code build/reports} the task writes its own files into */
        final String reportDirectory

        /** The source set of the tools, whose runtime class path the SBOM lists and whose jar is the companion */
        final String sourceSetName

        /** What the artifact id of the companion ends with, after the name of the project */
        final String artifactSuffix

        /** The extra property a project has, with the artifact id as its value, when it publishes the companion */
        final String artifactIdProperty

        ToolCompanion(String bomTaskName, String reportDirectory, String sourceSetName, String artifactSuffix, String artifactIdProperty) {
            this.bomTaskName = bomTaskName
            this.reportDirectory = reportDirectory
            this.sourceSetName = sourceSetName
            this.artifactSuffix = artifactSuffix
            this.artifactIdProperty = artifactIdProperty
        }

        /** @return the runtime class path of the source set, as Gradle names it */
        String getRuntimeClasspathName() {
            "${sourceSetName}RuntimeClasspath"
        }

        /** @return the jar task of the source set, as Gradle names it */
        String getJarTaskName() {
            "${sourceSetName}Jar"
        }
    }

    // ordered so that first value is the most preferred, this list is from https://www.apache.org/legal/resolved.html
    private static List<String> PREFERRED_LICENSES = [
            'Apache-2.0', 'EPL-1.0', 'BSD-3-Clause', 'EPL-2.0', 'MIT', 'MIT-0', '0BSD', 'UPL-1.0',
            'CC0-1.0', 'ICU', 'Xnet', 'NCSA', 'W3C', 'Zlib', 'AFL-3.0', 'MS-PL', 'PSF-2.0', 'APAFML',
            'BSL-1.0', 'WTFPL', 'Unlicense', 'HPND', 'EPICS', 'TCL'
    ]

    // licenses are standardized @ https://spdx.org/licenses/
    private static Map<String, LinkedHashMap<String, String>> LICENSES = [
            'Apache-2.0'  : [
                    id : 'Apache-2.0',
                    url: 'https://www.apache.org/licenses/LICENSE-2.0'
            ],
            'BSD-2-Clause': [
                    id : 'BSD-2-Clause',
                    url: 'https://opensource.org/license/bsd-2-clause/'
            ],
            'BSD-3-Clause': [
                    id : 'BSD-3-Clause',
                    url: 'https://opensource.org/license/bsd-3-clause/'
            ],
            'CC0-1.0'     : [
                    id : 'CC0-1.0',
                    url: 'https://creativecommons.org/publicdomain/zero/1.0/'
            ],
            'MIT'         : [
                    id : 'MIT',
                    url: 'https://opensource.org/license/mit/'
            ],
            // Variant of Apache 1.1 license. Approved by legal LEGAL-707
            'OpenSymphony': [
                    // id is optional and the opensymphony license doesn't have an SPDX id
                    name: 'The OpenSymphony Software License, Version 1.1',
                    url : 'https://raw.githubusercontent.com/sitemesh/sitemesh2/refs/heads/master/LICENSE.txt'
            ],
            'UPL-1.0'     : [
                    id : 'UPL-1.0',
                    url: 'https://oss.oracle.com/licenses/upl/'
            ],
            // public domain dedication; no SPDX id. ONLY approved libraries should use this.
            'Public-Domain': [
                    name: 'Public Domain',
                    url : 'https://github.com/stleary/JSON-java/blob/master/LICENSE'
            ],
    ]

    private static Map<String, String> LICENSE_MAPPING = [
            // antlr 2.7.7, which Hibernate 5 pulls in, declares only "BSD License" and links to
            // https://www.antlr.org/license.html, which has three numbered clauses and no advertising clause.
            // cyclonedx-core-java 13 maps the name to BSD-4-Clause, as it does for mongo-java-server below.
            'pkg:maven/antlr/antlr@2.7.7?type=jar'                            : 'BSD-3-Clause',
            'pkg:maven/com.oracle.coherence.ce/coherence-bom@25.03.1?type=pom': 'UPL-1.0', // does not have map based on license id
            'pkg:maven/com.oracle.coherence.ce/coherence-bom@25.03.2?type=pom': 'UPL-1.0', // does not have map based on license id
            'pkg:maven/com.oracle.coherence.ce/coherence-bom@22.06.2?type=pom': 'UPL-1.0', // does not have map based on license id
            'pkg:maven/jline/jline@2.14.6?type=jar'                           : 'BSD-2-Clause', // legacy jline:jline group, BSD-2; maps incorrectly because of https://github.com/CycloneDX/cyclonedx-core-java/issues/205
            'pkg:maven/opensymphony/sitemesh@2.6.0?type=jar'                  : 'OpenSymphony', // custom license approved by legal LEGAL-707
            'pkg:maven/org.antlr/antlr4-runtime@4.7.2?type=jar'               : 'BSD-3-Clause', // maps incorrectly because of https://github.com/CycloneDX/cyclonedx-core-java/issues/205
            // StringTemplate and the ANTLR 3 runtime it uses, which Spring AI's prompt templates bring in, declare
            // "The BSD License" / "BSD licence" with http://www.antlr.org/license.html or http://antlr.org/license.html as the URL: the 3-clause text.
            'pkg:maven/org.antlr/ST4@4.3.4?type=jar'                          : 'BSD-3-Clause',
            'pkg:maven/org.antlr/antlr-runtime@3.5.3?type=jar'                : 'BSD-3-Clause',
            // mongo-java-server declares only "The BSD License" so it maps to BSD-4-Clause for the same
            // reason as the org.jline group in forcedLicenseFor. https://github.com/bwaldvogel/mongo-java-server/blob/main/LICENSE
            // has three numbered clauses and no advertising clause, making it BSD-3-Clause.
            'pkg:maven/de.bwaldvogel/mongo-java-server@1.47.0?type=jar'       : 'BSD-3-Clause',
            'pkg:maven/de.bwaldvogel/mongo-java-server-core@1.47.0?type=jar'  : 'BSD-3-Clause',
            'pkg:maven/de.bwaldvogel/mongo-java-server-memory-backend@1.47.0?type=jar': 'BSD-3-Clause',
            'pkg:maven/org.jruby/jzlib@1.1.5?type=jar'                        : 'BSD-3-Clause', // https://web.archive.org/web/20240822213507/http://www.jcraft.com/jzlib/LICENSE.txt shows it's a 3 clause
            'pkg:maven/org.liquibase.ext/liquibase-hibernate5@4.27.0?type=jar': 'Apache-2.0', // maps incorrectly because of https://github.com/liquibase/liquibase/issues/2445 & the base pom does not define a license
            'pkg:maven/org.json/json@20260814?type=jar'                       : 'Public-Domain', // required due to jedis, https://issues.apache.org/jira/browse/LEGAL-666 approves this usage
            // Bouncy Castle Licence is the MIT license (https://www.bouncycastle.org/licence.html); pulled in transitively by the CAS client
            'pkg:maven/org.bouncycastle/bcpkix-jdk18on@1.84?type=jar'         : 'MIT',
            'pkg:maven/org.bouncycastle/bcprov-jdk18on@1.84?type=jar'         : 'MIT',
            'pkg:maven/org.bouncycastle/bcutil-jdk18on@1.84?type=jar'         : 'MIT',
    ]

    private static String forcedLicenseFor(String bomRef) {
        if (LICENSE_MAPPING.containsKey(bomRef)) {
            return LICENSE_MAPPING[bomRef]
        }
        // The whole org.jline group declares "The BSD License", which CycloneDX misreports as BSD-4-Clause
        // (cyclonedx-core-java#205); JLine 4's LICENSE.txt confirms BSD-3-Clause. jline.version tracks the
        // JLine version Groovy 6 ships, so every module resolves to one JLine 4 version, and this is
        // limited to that org.jline Maven jar family.
        if (bomRef.matches('pkg:maven/org\\.jline/[^/@?]+@4\\.[^?]+\\?type=jar')) {
            return 'BSD-3-Clause'
        }
        null
    }
    // cyclonedx-core-java gives a license only its name when it cannot tell the SPDX id from the POM. These names
    // say which license they are, so the id is looked up and the license checked against PREFERRED_LICENSES and
    // LICENSE_EXCEPTIONS like one that comes with its id.
    private static Map<String, String> LICENSE_IDS_BY_NAME = [
            // hibernate-core-jakarta and hibernate-commons-annotations of Hibernate 5
            'GNU Library General Public License v2.1 or later': 'LGPL-2.1-or-later',
    ]

    // we don't distribute these so these licenses are considered acceptable, but we still prefer ASF licenses.
    // Require a whitelist of any case of category X licenses to prevent accidental inclusion in a distributed artifact
    // this list will need to be updated anytime we change versions so we can revise the licenses
    private static Map<String, LinkedHashMap<String, String>> LICENSE_EXCEPTIONS = [
            'grails-data-hibernate5-core'       : [
                    'pkg:maven/org.hibernate.common/hibernate-commons-annotations@5.1.2.Final?type=jar': 'LGPL-2.1-or-later', // hibernate 5 is LGPL, we are migrating to ASF license in hibernate 7
                    'pkg:maven/org.hibernate/hibernate-core-jakarta@5.6.15.Final?type=jar'             : 'LGPL-2.1-or-later', // hibernate 5 is LGPL, we are migrating to ASF license in hibernate 7
            ],
            'grails-data-hibernate5'            : [
                    'pkg:maven/org.hibernate.common/hibernate-commons-annotations@5.1.2.Final?type=jar': 'LGPL-2.1-or-later', // hibernate 5 is LGPL, we are migrating to ASF license in hibernate 7
                    'pkg:maven/org.hibernate/hibernate-core-jakarta@5.6.15.Final?type=jar'             : 'LGPL-2.1-or-later', // hibernate 5 is LGPL, we are migrating to ASF license in hibernate 7
            ],
            'grails-data-hibernate5-spring-boot': [
                    'pkg:maven/org.hibernate.common/hibernate-commons-annotations@5.1.2.Final?type=jar': 'LGPL-2.1-or-later', // hibernate 5 is LGPL, we are migrating to ASF license in hibernate 7
                    'pkg:maven/org.hibernate/hibernate-core-jakarta@5.6.15.Final?type=jar'             : 'LGPL-2.1-or-later', // hibernate 5 is LGPL, we are migrating to ASF license in hibernate 7
            ],
            'grails-data-hibernate5-spring-orm' : [
                    'pkg:maven/org.hibernate.common/hibernate-commons-annotations@5.1.2.Final?type=jar': 'LGPL-2.1-or-later', // hibernate 5 is LGPL, we are migrating to ASF license in hibernate 7
                    'pkg:maven/org.hibernate/hibernate-core-jakarta@5.6.15.Final?type=jar'             : 'LGPL-2.1-or-later', // hibernate 5 is LGPL, we are migrating to ASF license in hibernate 7
            ],
            'grails-data-hibernate5-dbmigration': [
                    'pkg:maven/javax.xml.bind/jaxb-api@2.3.1?type=jar': 'CDDL-1.1', // api export
            ],
            'grails-data-hibernate5-dbmigration-cli': [
                    'pkg:maven/org.hibernate.common/hibernate-commons-annotations@5.1.2.Final?type=jar': 'LGPL-2.1-or-later', // hibernate 5 is LGPL, we are migrating to ASF license in hibernate 7
                    'pkg:maven/org.hibernate/hibernate-core-jakarta@5.6.15.Final?type=jar'             : 'LGPL-2.1-or-later', // hibernate 5 is LGPL, we are migrating to ASF license in hibernate 7
            ],
            'grails-data-hibernate7-dbmigration-core': [
                    'pkg:maven/javax.xml.bind/jaxb-api@2.3.1?type=jar': 'CDDL-1.1', // api export
            ],
            'grails-data-hibernate7-dbmigration': [
                    'pkg:maven/javax.xml.bind/jaxb-api@2.3.1?type=jar': 'CDDL-1.1', // api export
            ],
    ]

    @Override
    void apply(Project project) {
        registerCyclonedxDirectBomTask(project)

        configureSbomMetadata(project)

        Provider<String> artifactId = project.provider { lookupProperty(project, 'pomArtifactId', project.name).toString() }
        def sbomOutputLocation = sbomOutputLocationFor(project, artifactId)
        configureBomTaskOutput(project, 'cyclonedxDirectBom', sbomOutputLocation, artifactId, ['runtimeClasspath'])

        configureNormalization(project)
        ensureLicensesValidated(project)

        // sboms are only published to Grails jar files at this time
        publishSbomForJarProjects(project, sbomOutputLocation)

        configureToolCompanionSboms(project)
    }

    static Provider<RegularFile> sbomOutputLocationFor(Project project, Provider<String> artifactId) {
        project.layout.buildDirectory.file(project.provider {
            "${artifactId.get()}-${project.findProperty('projectVersion')}-sbom.json" as String
        })
    }

    /**
     * Register only the per-module {@link CyclonedxDirectTask}. We deliberately do not apply
     * {@code CyclonedxPlugin} because doing so unconditionally also registers the
     * {@code cyclonedxBom} aggregate task ({@code CyclonedxAggregateTask}), and triggers
     * Spring Boot 4's {@code CycloneDxPluginAction} to wire that aggregate's output into the
     * jar at {@code META-INF/sbom/application.cdx.json}. Grails ships per-module SBOMs only
     * (at {@code META-INF/sbom.json}, see {@link #publishSbomForJarProjects}); the aggregate
     * SBOM is misleading for library jars and would also need its own reproducibility
     * post-processing. Registering the direct task ourselves means the aggregate task is
     * never created in the first place, so there is nothing to disable, exclude, or filter.
     */
    private static void registerCyclonedxDirectBomTask(Project project) {
        project.tasks.register('cyclonedxDirectBom', CyclonedxDirectTask) { CyclonedxDirectTask task ->
            Provider<Directory> reportDir = project.layout.buildDirectory.dir('reports/cyclonedx-direct')
            task.xmlOutput.convention(reportDir.map { it.file('bom.xml') })
            task.jsonOutput.convention(reportDir.map { it.file('bom.json') })
        }
    }

    private static void configureSbomMetadata(Project project) {
        project.tasks.withType(CyclonedxDirectTask).configureEach { CyclonedxDirectTask task ->
            task.with {
                projectType.set(Component.Type.valueOf(lookupProperty(project, 'sbomProjectType', 'FRAMEWORK').toString()))
                organizationalEntity.set(new OrganizationalEntity(
                        name: 'Apache Software Foundation',
                        urls: [
                                'https://www.apache.org/',
                                'https://security.apache.org/'
                        ],
                        contacts: [
                                new OrganizationalContact(
                                        name: 'Apache Grails Development Team',
                                        email: 'dev@grails.apache.org'
                                )
                        ]
                ))
                licenseChoice.set(new LicenseChoice(
                        licenses: [
                                new License(
                                        name: 'Apache-2.0',
                                        url: 'https://www.apache.org/licenses/LICENSE-2.0.txt'
                                )
                        ]
                ))

                def projectVersion = project.findProperty('projectVersion').toString()
                List<ExternalReference> references = [
                        new ExternalReference(
                                url: 'https://grails.apache.org',
                                type: ExternalReference.Type.WEBSITE
                        ),
                        new ExternalReference(
                                url: 'https://github.com/apache/grails-core',
                                type: ExternalReference.Type.VCS
                        ),
                        new ExternalReference(
                                url: projectVersion.endsWith('SNAPSHOT') ? 'dev@grails.apache.org' : 'users@grails.apache.org',
                                type: ExternalReference.Type.MAILING_LIST
                        )
                ]

                if (!projectVersion.endsWith('SNAPSHOT')) {
                    references.add(
                            new ExternalReference(
                                    url: "https://grails.apache.org/docs/${project.findProperty('projectVersion')}/index.html",
                                    type: ExternalReference.Type.DOCUMENTATION
                            )
                    )
                }
                externalReferences.set(references)

                // turn off license text since it's base64 encoded & will inflate the jar sizes
                includeLicenseText.set(false)

                // Don't auto-inject the build-system externalReference. cyclonedx-gradle-plugin 3.0.0
                // populates this from CI env vars (e.g. GitHub Actions run URL), which is unknowable
                // from a local rebuild and would break byte-identical reproducibility between CI and
                // local builds. Per ASF policy we ship reproducible artifacts and intentionally leave
                // build info out of the sbom; this is the supported plugin-level off switch for it.
                includeBuildSystem.set(false)

                // disable xml output; the json output location, the scanned configuration, and the
                // component name are set per task by configureBomTaskOutput so each published jar's
                // SBOM lists only its own dependencies (the primary jar scans runtimeClasspath, the
                // companions with the tools scan cliRuntimeClasspath and standaloneRuntimeClasspath)
                xmlOutput.unsetConvention()

                // cyclonedx does not support "choosing" the license placed in the sbom
                // see: https://github.com/CycloneDX/cyclonedx-gradle-plugin/issues/16
                // Capture project name/path at configuration time to avoid deprecated Task.project access at execution time.
                // isReproducibleBuild and buildDate are providers so they are evaluated lazily at execution time.
                // See: https://docs.gradle.org/current/userguide/configuration_cache.html#config_cache:requirements:use_project_during_execution
                def projectName = project.name
                def projectPath = project.path
                Provider<RegularFile> bomOutput = jsonOutput
                Provider<String> sbomComponent = componentName
                Provider<Boolean> isReproducibleBuildProvider = project.provider { lookupProperty(project, 'isReproducibleBuild') as boolean }
                Provider<ZonedDateTime> buildDateProvider = project.provider { lookupProperty(project, 'buildDate') as ZonedDateTime }
                doLast { Task t ->
                    Logger logger = t.logger
                    // json schema is documented here: https://cyclonedx.org/docs/1.6/json/
                    def rewriteSbom = { File f ->
                        def bom = new JsonSlurper().parse(f)

                        // timestamp is not reproducible: https://github.com/CycloneDX/cyclonedx-gradle-plugin/issues/292
                        // Use a fixed epoch when SOURCE_DATE_EPOCH is not set so the SBOM is identical between
                        // builds. This prevents the non-reproducible timestamp from changing the jar checksum
                        // and cascading cache misses through the compile classpath of downstream projects.
                        ZonedDateTime sbomTimestamp = isReproducibleBuildProvider.get() ?
                                buildDateProvider.get() :
                                Instant.EPOCH.atZone(ZoneOffset.UTC)
                        bom['metadata']['timestamp'] = DateTimeFormatter.ISO_INSTANT.format(sbomTimestamp.truncatedTo(ChronoUnit.SECONDS))

                        // components[*]
                        def comps = (bom instanceof Map && bom.components instanceof List) ? bom.components : []
                        comps.each { c ->
                            // .licenses => choose a license that is compatible with ASF policy if multiple licensed
                            if (c instanceof Map && c.licenses instanceof List && !(c.licenses as List).empty) {
                                def chosen = pickLicense(logger, projectName, sbomComponent.get(), c['bom-ref'] as String, c.licenses as List)
                                if (chosen != null) {
                                    c.licenses = [chosen]
                                }
                            }

                            // .hashes => project hashes are only generated if the jar file has been created,
                            // which with a parallel build may not have occurred, so for any dependency that is a
                            // project we exclude them
                            if (c instanceof Map && c.hashes instanceof List && !(c.hashes as List).empty) {
                                def componentPath = c['bom-ref'] as String
                                if (componentPath.contains('?project_path=')) {
                                    c.remove('hashes')
                                }
                            }
                        }

                        // dependencies[*].dependsOn is not reproducible, so sort it
                        def dependencies = (bom instanceof Map && bom.dependencies instanceof List) ? bom.dependencies : []
                        dependencies.each { d ->
                            if (d instanceof Map && d.dependsOn instanceof List && !(d.dependsOn as List).empty) {
                                d.dependsOn = (d.dependsOn as List).sort()
                            }
                        }

                        // force the serialNumber to be reproducible by clearing it & recalculating.
                        // Mix the projectPath into the UUID seed so two modules whose post-processed
                        // BOM JSON happens to be identical (for example, empty BOM platforms with no
                        // runtime dependencies, or modules whose metadata.component is filled in
                        // identically by the CycloneDX plugin) still receive distinct serialNumbers
                        // as required by the CycloneDX specification. Including projectPath preserves
                        // reproducibility because the same project path + same content always yields
                        // the same UUID across rebuilds. This guards against collisions introduced by
                        // CycloneDX 3.0.0 / Gradle 9 metadata changes.
                        // See: https://cyclonedx.org/docs/1.6/json/#serialNumber
                        bom['serialNumber'] = ''
                        def withoutSerial = JsonOutput.prettyPrint(JsonOutput.toJson(bom))
                        def uuidSeed = "${projectPath}\n${withoutSerial}"
                        def uuid = UUID.nameUUIDFromBytes(uuidSeed.getBytes(StandardCharsets.UTF_8))
                        bom['serialNumber'] = "urn:uuid:$uuid".toString()

                        f.setText(JsonOutput.prettyPrint(JsonOutput.toJson(bom)), StandardCharsets.UTF_8.name())

                        logger.info('Rewrote JSON SBOM ({}) to pick preferred license', projectPath)
                    }

                    bomOutput.get().with { rewriteSbom(it.asFile) }
                }

            }
        }
    }

    /**
     * Wires the per-task SBOM settings that differ between a module's primary jar and its companions
     * with the tools: the emitted component name, the configuration whose resolved runtime classpath is
     * scanned, and the json output location. Together with {@link #configureSbomMetadata} this lets
     * a single module emit more than one SBOM, each describing only the dependencies of its own jar.
     */
    private static void configureBomTaskOutput(Project project, String taskName, Provider<RegularFile> output,
                                               Provider<String> componentName, List<String> includeConfigs) {
        project.tasks.named(taskName, CyclonedxDirectTask).configure { CyclonedxDirectTask task ->
            task.componentName.set(componentName)
            // sboms are published for the purposes of vulnerability analysis so only include the runtime classpath
            task.includeConfigs.set(includeConfigs)
            task.jsonOutput.set(output)
            task.outputs.file(output)
            for (String name : includeConfigs) {
                declareWhatTheSbomDescribes(project, task, name)
            }
        }
    }

    /**
     * Makes what the SBOM describes an input of its task. The task declares the names of the configurations it
     * reads and not what they resolve to, so a dependency that was added, removed or moved to another version left
     * an SBOM that was built before up to date, and took one from the build cache under the same key. The SBOM
     * names each component of the resolved graph by its coordinates and version, with what it depends on, and
     * records the hashes of the files of the external modules; it leaves out the hashes of the projects of the
     * build. So the inputs are:
     * <ul>
     * <li>the resolved graph, each component by its identifier, its coordinates and version and its variants,
     * with the components it depends on: a version that changes counts even where the two versions have the same
     * bytes, and a project dependency counts without its jar;</li>
     * <li>the files of the external modules, by their content: a module whose bytes change under the same version,
     * as a snapshot's do, counts. The files of the projects of the build are left out, so the task builds no jar it
     * did not build before.</li>
     * </ul>
     * Both are lazy: nothing is resolved while the projects are configured. Gradle resolves them when it checks the
     * task, or, with the configuration cache, when it stores the entry, as it resolves the configuration for the
     * SBOM itself. A configuration the project does not have is passed over, as the task passes it over.
     */
    private static void declareWhatTheSbomDescribes(Project project, CyclonedxDirectTask task, String configurationName) {
        Configuration configuration = project.configurations.findByName(configurationName)
        if (configuration == null) {
            return
        }
        task.inputs.property("sbomGraph_${configurationName}".toString(),
                configuration.incoming.resolutionResult.rootComponent.map(new DescribedGraph()))
        FileCollection moduleFiles = configuration.incoming.artifactView { ArtifactView.ViewConfiguration view ->
            view.lenient(true)
            view.componentFilter(new ExternalModules())
        }.files
        task.inputs.files(moduleFiles)
                .withPropertyName("sbomModuleFiles_${configurationName}".toString())
                .withPathSensitivity(PathSensitivity.NONE)
    }

    /**
     * The resolved graph as text: one line for each component, sorted, with its identity, its variants and the
     * identities of what it depends on. The identity of a component is its coordinates and version, and its
     * identifier; a project of the build is identified as the SBOM identifies it, by its path within its own build,
     * so a project has the same identity whether its build runs alone or is included in another, as the framework
     * is in that of Forge.
     */
    static final class DescribedGraph implements Transformer<String, ResolvedComponentResult> {

        @Override
        String transform(ResolvedComponentResult root) {
            SortedSet<String> lines = new TreeSet<String>()
            Set<ComponentIdentifier> seen = new HashSet<ComponentIdentifier>()
            Deque<ResolvedComponentResult> pending = new ArrayDeque<ResolvedComponentResult>()
            pending.push(root)
            while (!pending.isEmpty()) {
                ResolvedComponentResult component = pending.pop()
                if (!seen.add(component.id)) {
                    continue
                }
                SortedSet<String> dependsOn = new TreeSet<String>()
                for (DependencyResult dependency : component.dependencies) {
                    if (dependency instanceof ResolvedDependencyResult) {
                        ResolvedComponentResult selected = ((ResolvedDependencyResult) dependency).selected
                        dependsOn.add(identity(selected))
                        pending.push(selected)
                    } else {
                        dependsOn.add("unresolved ${dependency.requested.displayName}".toString())
                    }
                }
                List<String> variants = component.variants.collect { ResolvedVariantResult variant -> variant.displayName }.sort()
                lines.add("${identity(component)} ${variants} -> ${dependsOn}".toString())
            }
            return lines.join('\n')
        }

        private static String identity(ResolvedComponentResult component) {
            ComponentIdentifier id = component.id
            String identifier = id instanceof ProjectComponentIdentifier ? "project ${((ProjectComponentIdentifier) id).projectPath}" : id.displayName
            return "${component.moduleVersion} (${identifier})".toString()
        }
    }

    /** The external modules of a resolved configuration, and not the projects of the build. */
    static final class ExternalModules implements Spec<ComponentIdentifier> {

        @Override
        boolean isSatisfiedBy(ComponentIdentifier identifier) {
            return identifier instanceof ModuleComponentIdentifier
        }
    }

    /**
     * A plugin publishes its tools in companion artifacts of their own, with their own runtime dependencies
     * (via {@code org.apache.grails.gradle.grails-plugin-cli}): {@code <artifactId>-cli} with the tools the
     * build runs and {@code <artifactId>-cli-standalone} with the tools that run as a process of their own.
     * Each gets its own SBOM, built from the runtime class path of its source set — the configuration its
     * publication maps its dependencies from — so a companion carries an accurate bill of materials just like
     * the primary jar.
     *
     * <p>A project has a companion when it says so with the companion's extra property
     * ({@link ToolCompanion#artifactIdProperty}), which the plugin sets once it knows whether the folder of
     * the companion has sources. Without it no SBOM of the companion is built or packed, so a plugin without
     * tools of one kind pays nothing for them. The property is read lazily, once every project is
     * evaluated.</p>
     */
    private static void configureToolCompanionSboms(Project project) {
        project.pluginManager.withPlugin(CLI_ARTIFACT_PLUGIN_ID) {
            for (ToolCompanion companion : [CLI_COMPANION, STANDALONE_COMPANION]) {
                configureToolCompanionSbom(project, companion)
            }
        }
    }

    private static void configureToolCompanionSbom(Project project, ToolCompanion companion) {
        Provider<Boolean> published = companionPublished(project, companion)
        Provider<String> artifactId = companionArtifactId(project, companion)

        TaskProvider<CyclonedxDirectTask> bomTask = project.tasks.register(companion.bomTaskName, CyclonedxDirectTask) { CyclonedxDirectTask task ->
            Provider<Directory> reportDir = project.layout.buildDirectory.dir("reports/${companion.reportDirectory}".toString())
            task.xmlOutput.convention(reportDir.map { it.file('bom.xml') })
            task.jsonOutput.convention(reportDir.map { it.file('bom.json') })
        }

        Provider<RegularFile> sbomOutputLocation = sbomOutputLocationFor(project, artifactId)
        configureBomTaskOutput(project, companion.bomTaskName, sbomOutputLocation, artifactId, [companion.runtimeClasspathName])

        project.tasks.named('build').configure { Task build ->
            build.dependsOn(published.map { Boolean yes -> yes ? [bomTask] : [] })
        }

        // see TestRepositoryPublish.WITHOUT_SBOM_PROPERTY
        if (!TestRepositoryPublish.isWithoutSbom(project)) {
            packSbomIntoCompanionJar(project, companion, bomTask, sbomOutputLocation, published)
        }
    }

    /**
     * @return whether the project publishes the companion: whether it has the companion's extra property itself,
     * not inherited from another project
     */
    static Provider<Boolean> companionPublished(Project project, ToolCompanion companion) {
        project.provider { project.extensions.extraProperties.has(companion.artifactIdProperty) }
    }

    /**
     * The coordinate the companion is published under, honouring a custom one such as
     * {@code cliArtifact { artifactId = '...' }}: the value of the companion's extra property, which the
     * plugin sets from its extension, so a customised name is reflected in the SBOM component name and file.
     * Without the property, which is when the SBOM is not built unless its task is asked for by name, it is
     * the name of the project with the suffix of the companion.
     */
    static Provider<String> companionArtifactId(Project project, ToolCompanion companion) {
        project.provider {
            project.extensions.extraProperties.has(companion.artifactIdProperty)
                    ? project.extensions.extraProperties.get(companion.artifactIdProperty)?.toString()
                    : "${project.name}${companion.artifactSuffix}".toString()
        }
    }

    private static void packSbomIntoCompanionJar(Project project, ToolCompanion companion, TaskProvider<CyclonedxDirectTask> bomTask,
                                                 Provider<RegularFile> sbomOutputLocation, Provider<Boolean> published) {
        Provider<Boolean> publishesJavaComponent = project.provider { !project.findProperty('skipJavaComponent') as boolean }
        Provider<Boolean> packed = published.zip(publishesJavaComponent) { Boolean companionPublished, Boolean javaComponent ->
            companionPublished && javaComponent
        }

        // the jar task exists once the plugin has made the source set a feature, which it may do for a companion
        // it does not publish: so the jar is found by its name, lazily, and packs the SBOM only when it is published
        String jarTaskName = companion.jarTaskName
        project.tasks.withType(Jar).matching { Jar jar -> jar.name == jarTaskName }.configureEach { Jar jar ->
            jar.dependsOn(packed.map { Boolean yes -> yes ? [bomTask] : [] })
            jar.from(packed.map { Boolean yes -> yes ? sbomOutputLocation.get() : [] }) { CopySpec spec ->
                spec.into('META-INF')
                spec.rename {
                    'sbom.json'
                }
            }
            jar.manifest { Manifest manifest ->
                manifest.attributes('Sbom-Location': 'META-INF/sbom.json')
                manifest.attributes('Sbom-Format': 'CycloneDX')
            }
            jar.doFirst { Task t ->
                if (!packed.get()) {
                    ((Jar) t).manifest.attributes.remove('Sbom-Location')
                    ((Jar) t).manifest.attributes.remove('Sbom-Format')
                }
            }
        }
    }

    private static void configureNormalization(Project project) {
        project.normalization { handler ->
            handler.runtimeClasspath {
                it.ignore("META-INF/sbom.json")
            }
        }
    }

    /**
     * Picks the most appropriate license for a dependency from a list of license choices.
     * This method is called at execution time and should not access Task.project.
     *
     * @param logger the logger to use for logging
     * @param projectName the name of the project (captured at configuration time)
     * @param sbomComponent the artifact the SBOM describes (the primary coordinate or the one of a companion with tools)
     * @param bomRef the bom reference for the dependency
     * @param licenseChoices the list of license choices
     * @return the chosen license
     */
    @CompileDynamic
    static Object pickLicense(org.gradle.api.logging.Logger logger, String projectName, String sbomComponent, String bomRef, List licenseChoices) {
        if (!bomRef) {
            throw new GradleException("No bomRef found for a dependency of ${sbomComponent}, cannot pick license")
        }

        logger.info('Picking license for {} from {} choices', bomRef, licenseChoices.size())
        def licenseId = forcedLicenseFor(bomRef)
        if (licenseId) {
            // There are several reasons that cyclone will get the license wrong, usually due to upstream not publishing information or publishing it incorrectly
            // see the licenseMapping map above for details
            logger.info('Forcing license for {} to {}', bomRef, licenseId)

            def licenseBlock = LICENSES[licenseId]
            if (!licenseBlock) {
                throw new GradleException("Cannot find license information for id ${licenseId} to use for bomRef ${bomRef} in ${sbomComponent}")
            }

            // each entry of a component's licenses holds its license under the key license
            return [license: licenseBlock]
        }

        if (!(licenseChoices instanceof List) || licenseChoices.isEmpty()) {
            throw new GradleException("No License was found for dependency: ${bomRef} in ${sbomComponent}")
        }

        def licenseIds = licenseChoices.findAll { it instanceof Map && it.license instanceof Map && it.license.id }
        def foundLicense = PREFERRED_LICENSES.find { p -> licenseIds.any { it.license.id == p } }
        if (foundLicense) {
            return licenseIds.find { it.license.id == foundLicense }
        }

        def defaultLicense = licenseChoices[0] // pick the first one found
        def defaultLicenseId = (defaultLicense.license?.id ?: LICENSE_IDS_BY_NAME[defaultLicense.license?.name]) as String
        if (defaultLicenseId == null) {
            throw new GradleException("Could not determine License id for dependency: ${bomRef} in ${sbomComponent} for value ${defaultLicense}")
        }
        if (!(defaultLicenseId in PREFERRED_LICENSES)) {
            // an exemption may be declared against the project or the specific SBOM component (e.g. a
            // cli companion whose runtime classpath differs from the primary jar)
            def exemptions = (LICENSE_EXCEPTIONS[projectName] ?: [:]) + (LICENSE_EXCEPTIONS[sbomComponent] ?: [:])
            def permittedLicense = exemptions.get(bomRef) == defaultLicenseId
            if (!permittedLicense) {
                throw new GradleException("Unpermitted License found for bom dependency: ${bomRef} in ${sbomComponent} : ${defaultLicenseId}")
            }
        }

        if (!defaultLicense.license.id) {
            // record the id that was looked up by the license name
            return [license: [id: defaultLicenseId, url: defaultLicense.license.url]]
        }
        return defaultLicense
    }

    private static void ensureLicensesValidated(Project project) {
        def initialized = new AtomicBoolean(false)
        // platforms only have constraints, so validate is not performed at this time
                ['java', 'java-library'].each {
            project.plugins.withId(it) {
                if (initialized.compareAndSet(false, true)) {
                    project.tasks.named('build').configure {
                        it.dependsOn('cyclonedxDirectBom')
                    }
                }
            }
        }
    }

    private static void publishSbomForJarProjects(Project project, Provider<RegularFile> sbomOutputLocation) {
        // A build that only fills the repository of the tests, and was asked for jars without their SBOM,
        // packs none and so runs no CycloneDX task for its jars: see TestRepositoryPublish.WITHOUT_SBOM_PROPERTY.
        // Every other build, and every build that does not set that property, packs the SBOM.
        if (TestRepositoryPublish.isWithoutSbom(project)) {
            return
        }
        def initialized = new AtomicBoolean(false)
        ['java', 'java-library'].each {
            project.plugins.withId(it) {
                if (initialized.compareAndSet(false, true)) {
                    project.afterEvaluate {
                        if (!project.findProperty('skipJavaComponent')) {
                            project.tasks.named('jar', Jar).configure { Jar jar ->
                                jar.dependsOn('cyclonedxDirectBom')
                                jar.from(sbomOutputLocation) { CopySpec spec ->
                                    spec.into('META-INF')
                                    spec.rename {
                                        'sbom.json'
                                    }
                                }
                                jar.manifest { Manifest manifest ->
                                    manifest.attributes('Sbom-Location': 'META-INF/sbom.json')
                                    manifest.attributes('Sbom-Format': 'CycloneDX')
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
