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

import groovy.transform.CompileStatic

import org.gradle.api.provider.Provider

import org.apache.grails.gradle.publish.GrailsPublishExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.CopySpec
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenArtifact
import org.gradle.api.publish.maven.MavenPomDeveloper
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.publish.maven.tasks.AbstractPublishToMaven
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.bundling.Jar
import org.gradle.crypto.checksum.Checksum
import org.gradle.crypto.checksum.ChecksumPlugin
import org.gradle.plugins.signing.Sign

import static org.apache.grails.buildsrc.GradleUtils.lookupProperty
import static org.apache.grails.buildsrc.GradleUtils.findRootGrailsCoreDir

/**
 * Handles generating the checksum file, published artifact list, and grails-publish configuration
 */
@CompileStatic
class PublishPlugin implements Plugin<Project> {

    /** Set on the build once it has said that signing is disabled, so that it says so once and not for every project */
    private static final String SIGNING_DISABLED_LOGGED = 'grailsSigningDisabledLogged'

    @Override
    void apply(Project project) {
        def initialized = new AtomicBoolean(false)
        ['java', 'java-library', 'java-platform'].each {
            project.plugins.withId(it) {
                if (initialized.compareAndSet(false, true)) {
                    publish(project)
                }
            }
        }
    }

    private static boolean shouldSkipJavaComponent(Project project) {
        lookupProperty(project, 'skipJavaComponent', false)
    }

    private static void publish(Project project) {
        project.logger.info('Configuring the Grails Publish Plugin for [{}].', project.name)

        configureGrailsPublish(project)

        project.afterEvaluate {
            if (shouldSkipJavaComponent(project)) {
                // since the grails-publish plugin won't register, add this task to ensure it exists due to the forge dependency
                project.tasks.register('publishAllPublicationsToTestCaseMavenRepoRepository')
            }
        }

        ensureJarContainsASFFiles(project)
        disableSigningWhenTesting(project)

        project.plugins.withId('maven-publish') {
            // Ensure Gradle module metadata includes resolved versions for all dependencies.
            // Without this, dependencies declared without an explicit version (relying on a
            // platform/BOM) are published with no version in the .module file, causing
            // resolution failures for consumers since Gradle prefers .module over .pom.
            // Only apply to non-platform projects since java-platform has no runtimeClasspath.
            if (!project.pluginManager.hasPlugin('java-platform')) {
                project.extensions.configure(PublishingExtension) { PublishingExtension pe ->
                    pe.publications.withType(MavenPublication).configureEach { MavenPublication pub ->
                        pub.versionMapping { strategy ->
                            strategy.usage('java-api') { variant ->
                                variant.fromResolutionOf('runtimeClasspath')
                            }
                            strategy.usage('java-runtime') { variant ->
                                variant.fromResolutionResult()
                            }
                        }
                    }
                }
            }

            def artifactsTask = configurePublishedArtifacts(project)

            // A build that only fills the repository the tests resolve from publishes what a build resolves:
            // see TestRepositoryPublish. Every other build publishes all of it, with the checksums of a release.
            boolean forTestsOnly = TestRepositoryPublish.isAllThatIsAsked(project)
            configureChecksums(project, artifactsTask, !forTestsOnly)
            if (forTestsOnly) {
                TestRepositoryPublish.publishWhatIsResolved(project)
            }
        }
    }

    private static TaskProvider<Task> configurePublishedArtifacts(Project project) {
        def artifactsDir = project.layout.buildDirectory.dir('artifacts')
        def publishingExtension = project.extensions.getByType(PublishingExtension)
        // The publications are walked when the task graph is stored, not when the task runs: the
        // configuration cache does not keep the publishing model, only the coordinates read from it.
        Provider<Map<String, String>> coordinates = project.providers.provider {
            collectPublishedArtifactCoordinates(publishingExtension)
        }
        def artifactsTask = project.tasks.register('savePublishedArtifacts')
        artifactsTask.configure { Task task ->
            task.group = 'publishing'
            task.inputs.property('artifactCoordinates', coordinates)
            task.outputs.dir(artifactsDir)
            task.dependsOn(project.tasks.withType(Jar))

            task.doLast {
                File dir = artifactsDir.get().asFile
                dir.mkdirs()
                coordinates.get().each { String path, String coordinate ->
                    File artifact = new File(path)
                    if (artifact.exists()) {
                        new File(dir, "${artifact.name}.txt").text = coordinate
                    }
                }
            }
        }
        artifactsTask
    }

    /**
     * Maps the absolute path of every artifact of the project's Maven publications to the coordinate it is
     * published under. The publication metadata sidecar ({@code grails-plugin.xml}) is left out.
     */
    protected static Map<String, String> collectPublishedArtifactCoordinates(PublishingExtension publishing) {
        Map<String, String> coordinates = [:]
        publishing.publications.withType(MavenPublication).each { MavenPublication publication ->
            publication.artifacts.each { MavenArtifact artifact ->
                if (artifact.file.name == 'grails-plugin.xml') {
                    return
                }
                String coordinate = "$publication.groupId:$publication.artifactId:$publication.version"
                coordinates.put(
                        artifact.file.absolutePath,
                        artifact.classifier ? "$coordinate:$artifact.classifier" as String : coordinate
                )
            }
        }
        coordinates
    }

    private static void configureChecksums(Project project, TaskProvider<Task> artifactsTask, boolean afterEveryPublish) {
        project.pluginManager.apply(ChecksumPlugin)

        def publishing = project.extensions.getByType(PublishingExtension)
        def checksumTask = project.tasks.register('publishedChecksums', Checksum)
        checksumTask.configure { Checksum check ->
            check.group = 'publishing'
            check.checksumAlgorithm.set(Checksum.Algorithm.SHA512)
            check.outputDirectory.set(project.layout.buildDirectory.dir('checksums'))
            check.dependsOn(project.tasks.withType(Jar))
            check.finalizedBy(artifactsTask)
            check.inputFiles.from(project.provider { collectChecksumInputFiles(project, publishing) })
        }

        if (afterEveryPublish) {
            project.tasks.withType(AbstractPublishToMaven).configureEach {
                it.finalizedBy(checksumTask)
            }
        }
    }

    /**
     * Collects the artifact files to checksum across <em>all</em> Maven publications of the project,
     * including additional publications such as the {@code cli} companion coordinate. The publication
     * metadata sidecar ({@code grails-plugin.xml}) is excluded.
     *
     * Accumulating across every publication is essential: earlier revisions set the checksum inputs
     * per publication, so only the last-configured publication survived and companion artifacts
     * (e.g. {@code grails-core-cli-*.jar}) went unchecksummed.
     */
    protected static List<File> collectChecksumInputFiles(Project project, PublishingExtension publishing) {
        List<File> filesToChecksum = []
        publishing.publications.withType(MavenPublication).each { MavenPublication publication ->
            project.logger.lifecycle('Maven Publication Found for project: {} with name {}', project.name, publication.name)
            publication.artifacts.each { MavenArtifact artifact ->
                if (artifact.file.name == 'grails-plugin.xml') {
                    return
                }
                filesToChecksum << artifact.file
            }
        }
        filesToChecksum.unique(false)
    }

    private static void disableSigningWhenTesting(Project project) {
        project.pluginManager.withPlugin('signing') {
            if (System.getenv('TEST_BUILD_REPRODUCIBLE')) {
                final buildProperties = project.gradle.extensions.extraProperties
                if (!buildProperties.has(SIGNING_DISABLED_LOGGED)) {
                    buildProperties.set(SIGNING_DISABLED_LOGGED, true)
                    project.logger.lifecycle('Signing is disabled for this build to test build reproducibility.')
                }
                project.tasks.withType(Sign).configureEach {
                    it.enabled = false
                }
            }
        }
    }

    private static void configureGrailsPublish(Project project) {
        project.extensions.configure(GrailsPublishExtension) {
            it.artifactId.set(project.provider { lookupProperty(project, 'pomArtifactId', project.name) })
            it.githubSlug.set(project.provider { lookupProperty(project, 'githubSlug', 'apache/grails-core')})
            it.license.name = 'Apache-2.0'
            it.title.set(project.provider { lookupProperty(project, 'pomTitle', project.rootProject.name == 'grails-forge' ? 'Apache Grails® Application Forge' : 'Apache Grails® framework')})
            it.desc.set(project.provider { lookupProperty(project, 'pomDescription', project.rootProject.name == 'grails-forge' ? 'Generates Apache Grails® applications' : 'Apache Grails® Web Application Framework')})
            it.organization {
                it.name.set('Apache Software Foundation')
                it.url.set('https://apache.org/')
            }
            it.developers.set(createDeveloperList(project))
            it.pomCustomization.set(project.provider { lookupProperty(project, 'pomCustomization') as Closure })
            it.publishTestSources.set(project.provider { lookupProperty(project, 'pomPublishTestSources', false)})
            it.testRepositoryPath.set(project.provider { shouldSkipJavaComponent(project) ? null : findRootGrailsCoreDir(project).dir('build/local-maven')})
            it.publicationName.set(project.provider { lookupProperty(project, 'pomMavenPublicationName', 'maven')})
            it.addComponents.set(project.provider { !shouldSkipJavaComponent(project) && !project.pluginManager.hasPlugin('java-gradle-plugin')})
        }
    }

    private static List<MavenPomDeveloper> createDeveloperList(Project project) {
        // Note: id is typically the github user id if the user has a github account
        // Note: these lists are sorted alphabetically by section
        [
            // Founders
            founder('devijvers', 'Steven Devijver', project),
            founder('dierk', 'Dierk König', project),
            founder('glaforge', 'Guillaume LaForge', project),
            founder('graemerocher', 'Graeme Rocher', project),
            // Developers
            // - `active` contributors (should have an ASF account)
            // - supports the current framework
            developer('bkoehm','Brian Koehmstedt', project),
            developer('borinquenkid','Walter B Duque de Estrada', project),
            developer('codeconsole', 'Scott Murphy Heiberg', project),
            developer('davydotcom','David Estes', project),
            developer('jamesfredley', 'James Fredley', project),
            developer('jdaugherty', 'James Daugherty', project),
            developer('jpammer', 'Jonas Pammer', project),
            developer('lhotari', 'Lari Hotari', project),
            developer('matrei', 'Mattias Reichel', project),
            developer('paulk','Paul King', project),
            developer('sbglasius', 'Søren Berg Glasius', project),
            developer('sdelamo', 'Sergio del Amo', project),
            developer('tbrasmussen', 'Thomas Rasmussen', project),
            // Past Developers
            // - non-active, no contributions across mailing lists, commits, or grails processes in the last 12 months
            // - contributors in the pom previously
            // - significant contributors (i.e. they were involved in Grails Development or a member of a company that was)
            emeritus('ColinHarrington','Colin Harrington', project),
            emeritus('JasonTypesCodes', 'Jason Schindler', project),
            emeritus('ZacharyKlein','Zachary Klein', project),
            emeritus('aitortxu','Aitor Alzola', project),
            emeritus('alexanderzeillinger','Alexander Zeillinger', project),
            emeritus('alkemist', 'Luke Daley', project),
            emeritus('alvarosanchez','Álvaro Sánchez-Mariscal', project),
            emeritus('anshbansal','Aseem Bansal', project),
            emeritus('basecamp', 'Joshua Burnett', project),
            emeritus('bluesliverx','Brian Saville', project),
            emeritus('bobbywarner', 'Bobby Warner', project),
            emeritus('briancoles', 'Brian Coles', project),
            emeritus('burtbeckwith', 'Burt Beckwith', project),
            emeritus('candrews', 'Craig Andrews', project),
            emeritus('davidkron', 'David Kron', project),
            emeritus('davidseiler', 'David Seiler', project),
            emeritus('delight', 'Konstantinos Kostarellis', project),
            emeritus('erawat','Erawat Chamanont', project),
            emeritus('erichelgeson','Eric Helgeson', project),
            emeritus('florianlangenhahn', 'Florian Langenhahn', project),
            emeritus('fordguo','Ford Guo', project),
            emeritus('germansancho', 'German Sancho', project),
            emeritus('houbie','Ivo Houbrechts', project),
            emeritus('jameskleeh', 'James Kleeh', project),
            emeritus('jbrisbin','Jon Brisbin', project),
            emeritus('jeffscottbrown', 'Jeff Brown', project),
            emeritus('johnengelman', 'John Engelman', project),
            emeritus('johnmulhern', 'John Mulhern', project),
            emeritus('jordonsaardchit', 'Jordon Saardchit', project),
            emeritus('jrudolph','Jason Rudolph', project),
            emeritus('k4zuki', 'Kazuki Yamamoto', project),
            emeritus('leebutts','Lee Butts', project),
            emeritus('longwa','Aaron Long', project),
            emeritus('ilopmar', 'Iván López', project),
            emeritus('marceloverdijk','Marcel Overdijk', project),
            emeritus('marcpalmer', 'Marc Palmer', project),
            emeritus('michaelcameron', 'Michael Cameron', project),
            emeritus('mpccolorado','Martín Caballero', project),
            emeritus('nebolsin','Sergey Nebolsin', project),
            emeritus('niravassar','Nirav Assar', project),
            emeritus('nobeans','Yasuharu Nakano', project),
            emeritus('paras@atoms.to', 'Paras Lakhani', project),
            emeritus('pledbrook', 'Peter Ledbrook', project),
            emeritus('puneetbehl', 'Puneet Behl', project),
            emeritus('rlovtangen','Ronny Løvtangen', project),
            emeritus('robertoschwald', 'Robert Oschwald', project),
            emeritus('robfletcher', 'Rob Fletcher', project),
            emeritus('rstepanenko','Roman Stepanenko', project),
            emeritus('rvanderwerf','Ryan Vanderwerf', project),
            emeritus('sarmbruster', 'Stefan Armbruster', project),
            emeritus('shaunjurgemeyer', 'Shaun Jurgemeyer', project),
            emeritus('smaldini','Stephane Maldini', project),
            emeritus('tkvw','Dennie de Lange', project),
            emeritus('tomwidmer','Tom Widmer', project),
            emeritus('vitaliisamolovskikh','Vitalii Samolovskikh', project),
            emeritus('yamkazu','Kazuki Yamamoto', project),
            emeritus('zanthrash','Zan Thrash', project),
            emeritus('ziegfried', 'Siegfried Puchbauer', project),
            // Contributors
            // - not full time supporting the project and historically were not considered on the Grails Team or an associated project
            // - if any of these members continue to contribute they will become future developers
            contributor('B5A7', 'Brad', project),
            contributor('JudeRV', 'judevargas22@gmail.com', project),
            contributor('acanby', 'Andrew Canby', project),
            contributor('aeisenberg', 'Andrew Eisenberg', project),
            contributor('aitmanas', 'Aidas', project),
            contributor('and-dmitry', 'Dmitry Andreychuk', project),
            contributor('andersaaberg', 'Anders Aaberg', project),
            contributor('aulea', 'Alar Aule', project),
            contributor('beckje01', 'Jeff Beck', project),
            contributor('benrhine', 'Ben Rhine', project),
            contributor('bodiam', 'Erik Pragt', project),
            contributor('ctoestreich', 'Christian Oestreich', project),
            contributor('danveloper', 'Dan Woods', project),
            contributor('ddelponte', 'Dean Del Ponte', project),
            contributor('denisfalqueto', 'Denis Falqueto', project),
            contributor('dmurat', 'Damir Murat', project),
            contributor('doelleri', 'Donald Oellerich', project),
            contributor('domurtag', 'Dónal Murtagh', project),
            contributor('dpcasady', 'Danny Casady', project),
            contributor('dtanner', 'Dan Tanner', project),
            contributor('gsartori','Gianluca Sartori', project),
            contributor('hansd', 'Hans Dockter', project),
            contributor('hauner', 'Martin Hauner', project),
            contributor('jamesdh', 'James Hardwick', project),
            contributor('jccorp', 'Javier Camacho', project),
            contributor('joemccall86', 'Joe McCall', project),
            contributor('jprinet', 'Jérôme Prinet', project),
            contributor('jwagenleitner', 'John Wagenleitner', project),
            contributor('lucastex', 'Lucas Frare Teixeira', project),
            contributor('matrixcrawler', 'Johannes Brunswicker', project),
            contributor('mburak', 'Matias Burak', project),
            contributor('micfra', 'Michael Frankfurter', project),
            contributor('mikea', 'Mike Aizatsky', project),
            contributor('mjcmatrix', 'Matt Carter', project),
            contributor('olliefreeman', 'Ollie Freeman', project),
            contributor('rainboyan', 'Michael Yan', project),
            contributor('snimavat', 'Sudhir Nimavat', project),
            contributor('sukrit007', 'Sukrit Khera', project),
            contributor('tcrossland', 'Tom Crossland', project),
            contributor('tednaleid', 'Ted Naleid', project),
            contributor('tomaslin', 'Tomás Lin', project),
            contributor('uurien', 'Ugaitz Urien', project),
            contributor('vinod2800', 'Vinodkumar Nemagouda', project),
            contributor('wololock', 'Szymon Stepniak', project),
            contributor('zyro23', 'Zyro', project),
        ]
    }

    private static MavenPomDeveloper founder(String id, String name, Project project) {
        createPomEntry('Founder', id, name, project)
    }

    private static MavenPomDeveloper developer(String id, String name, Project project) {
        createPomEntry('Developer', id, name, project)
    }

    private static MavenPomDeveloper emeritus(String id, String name, Project project) {
        createPomEntry('Developer Emeritus', id, name, project)
    }

    private static MavenPomDeveloper contributor(String id, String name, Project project) {
        createPomEntry('Contributor', id, name, project)
    }

    private static MavenPomDeveloper createPomEntry(String role, String id, String name, Project project) {
        project.objects.newInstance(MavenPomDeveloper).tap {
            it.roles.add(role)
            it.id.set(id)
            it.name.set(name)
        }
    }

    private static void ensureJarContainsASFFiles(Project project) {
        project.afterEvaluate {
            if (shouldSkipJavaComponent(project)) {
                // no jar to configure, do not accidentally create one
                return
            }

            SourceSetContainer sourceSets = project.extensions.getByType(SourceSetContainer)
            project.tasks.withType(Jar).configureEach { Jar jar ->
                def fallbackLicense = findRootGrailsCoreDir(project).file('licenses/LICENSE-Apache-2.0.txt')
                def fallbackNotice = findRootGrailsCoreDir(project).file('grails-core/src/main/resources/META-INF/NOTICE')

                Provider<Boolean> isNotJavadocJar = jar.archiveClassifier.map { it != 'javadoc' }.orElse(true)

                SourceSet sourceSet = sourceSets.find {
                    it.jarTaskName == jar.name || it.sourcesJarTaskName == jar.name
                } ?: sourceSets.named('main').get()

                Set<File> resourceDirs = sourceSet ? sourceSet.resources.srcDirs : ([] as Set<File>)

                Provider<Boolean> needsLicense = project.providers.provider {
                    isNotJavadocJar.get() &&
                            resourceDirs.every { File dir ->
                                !new File(dir, 'META-INF/LICENSE').isFile()
                            }
                }

                jar.from(fallbackLicense) { CopySpec spec ->
                    spec.into('META-INF')
                    spec.rename { 'LICENSE' }
                    spec.include { needsLicense.get() }
                }

                Provider<Boolean> needsNotice = project.providers.provider {
                    isNotJavadocJar.get() &&
                            resourceDirs.every { File dir ->
                                !new File(dir, 'META-INF/NOTICE').isFile()
                            }
                }

                jar.from(fallbackNotice) { CopySpec spec ->
                    spec.into('META-INF')
                    spec.include { needsNotice.get() }
                }

                String sourceSetName = sourceSet?.name
                String projectName = project.name
                jar.doFirst { Task task ->
                    String archiveFileName = ((Jar) task).archiveFileName.orNull
                    if (needsLicense.get()) {
                        task.logger.info(
                                'No META-INF/LICENSE in the [{}] source set of [{}], adding fallback license to [{}].',
                                sourceSetName,
                                projectName,
                                archiveFileName
                        )
                    }
                    if (needsNotice.get()) {
                        task.logger.info(
                                'No META-INF/NOTICE in the [{}] source set of [{}], adding default NOTICE to [{}].',
                                sourceSetName,
                                projectName,
                                archiveFileName
                        )
                    }
                }
            }
        }
    }

    private static Map determineDevelopers(Project project) {
        //TODO: This needs changed so any past contributor is listed as a developer per ASF policy
        if (project.name == 'grails-gradle') {
            return [graemerocher: 'Graeme Rocher', jeffscottbrown: 'Jeff Scott Brown', puneetbehl: 'Puneet Behl']
        } else if (project.name == 'grails-forge') {
            return [puneetbehl: 'Puneet Behl']
        }

        [graemerocher: 'Graeme Rocher']
    }
}
