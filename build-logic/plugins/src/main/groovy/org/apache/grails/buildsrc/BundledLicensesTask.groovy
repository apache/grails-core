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

import java.util.regex.Pattern
import java.util.zip.ZipFile

import groovy.json.JsonSlurper
import groovy.transform.CompileStatic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.ArtifactCollection
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Provider
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Writes the part of a binary distribution's LICENSE that is about the components it bundles: a list of every
 * bundled component that is not licensed under the Apache License, Version 2.0, with its version and license,
 * followed by the license texts of those whose jars carry no license file.
 *
 * <p>The components are the modules of the bundled classpath, and their licenses come from a CycloneDX SBOM. The
 * build fails when the SBOM does not list a bundled component or gives it no license, when such a component carries
 * no license file of its own and no license text is given for it at its version, when a license text is blank, and
 * when a license text is given that no such component needs, so the LICENSE keeps describing what the distribution
 * bundles, and the license text of a component is looked at again when its version changes. Only a
 * file named {@code LICENSE}, {@code LICENSE.txt} or {@code LICENSE.md}, at the root of a jar or in {@code META-INF},
 * counts as a license file of the jar's own, and only when it holds more than white space. Other files whose names
 * contain LICENSE, such as {@code META-INF/THIRD-PARTY-LICENSES.txt} or the files under {@code META-INF/licenses/}, do
 * not count, as they can hold the licenses of what a jar bundles.</p>
 */
@CompileStatic
@CacheableTask
abstract class BundledLicensesTask extends DefaultTask {

    private static final String SEPARATOR = '-' * 74

    // the files of a jar that hold its own license; the license transform of the CLI shadow jars also merges the other
    // files whose names contain LICENSE and the files under licenses/ and META-INF/licenses/, but those can hold the
    // licenses of what the jar bundles, such as Groovy's ASM
    private static final Pattern LICENSE_FILE_PATTERN = ~/(?i)(META-INF\/)?LICENSE(\.(txt|md))?/

    /**
     * A CycloneDX SBOM that lists the bundled components with their licenses.
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    abstract RegularFileProperty getSbom()

    /**
     * The resolved artifacts of the bundled classpath, set by {@link #bundle(ArtifactCollection)}.
     */
    @Internal
    abstract SetProperty<ResolvedArtifactResult> getArtifacts()

    /**
     * The files of the bundled classpath, set by {@link #bundle(ArtifactCollection)}.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.NAME_ONLY)
    abstract ConfigurableFileCollection getArtifactFiles()

    /**
     * The ids of the bundled artifacts, which name the component of each file of {@link #getArtifactFiles()}, so that
     * the task runs again when the same jar belongs to another component.
     */
    @Input
    Provider<List<String>> getArtifactIds() {
        artifacts.map { Set<ResolvedArtifactResult> resolved -> resolved.collect { it.id.displayName }.sort() }
    }

    /**
     * License texts of bundled components whose jars carry no license file of their own, keyed by the
     * {@code group:name:version} of a component, or by {@code group:version} for all the components of a group at
     * that version: the version for which the text was checked, so that a component at another version has no text.
     */
    @Input
    abstract MapProperty<String, String> getLicenseTexts()

    @OutputFile
    abstract RegularFileProperty getOutputFile()

    /**
     * Sets the bundled classpath.
     *
     * @param artifacts the artifacts of the configuration that is bundled
     */
    void bundle(ArtifactCollection artifacts) {
        this.artifacts.set(artifacts.resolvedArtifacts)
        artifactFiles.from(artifacts.artifactFiles)
    }

    @TaskAction
    void writeLicenses() {
        final listed = readListedComponents()
        final errors = new ArrayList<String>()
        final components = bundledComponents()
        components.each { component ->
            if (!listed.containsKey(component.coordinates)) {
                errors << "$component is bundled, but the SBOM does not list it.".toString()
                return
            }
            component.license = listed[component.coordinates]
            if (!component.license) {
                errors << "The SBOM gives $component no license.".toString()
            }
        }

        final otherLicensed = components.findAll { it.license && it.license != 'Apache-2.0' }
        final texts = licenseTexts.get()
        final textsUsed = new LinkedHashMap<String, List<BundledComponent>>()
        otherLicensed.findAll { !it.carriesLicenseFile }.each { component ->
            final key = [component.coordinates, "$component.group:$component.version".toString()].find {
                texts.containsKey(it)
            }
            if (key) {
                textsUsed.computeIfAbsent(key) { [] } << component
            } else {
                errors << ("$component is licensed under ${component.license}, but its jar carries no license file " +
                        "of its own and no license text is given for ${component.coordinates}.").toString()
            }
        }
        texts.findAll { !it.value?.trim() }.keySet().each {
            errors << "The license text given for $it is blank.".toString()
        }
        (texts.keySet() - textsUsed.keySet()).each {
            errors << ("A license text is given for $it, but no bundled component of it needs one: it is not " +
                    'bundled at that version, it is licensed under the Apache License, or its jar carries a license ' +
                    'file of its own.').toString()
        }

        if (errors) {
            throw new GradleException(errors.join('\n'))
        }

        outputFile.get().asFile.setText(render(otherLicensed, textsUsed, texts), 'UTF-8')
    }

    // the license of each component the SBOM lists, by group:name:version
    private Map<String, String> readListedComponents() {
        final bom = new JsonSlurper().parse(sbom.get().asFile) as Map
        final components = (bom.components ?: []) as List<Map>
        components.findAll { (it['bom-ref'] as String)?.contains('type=jar') }.collectEntries { Map component ->
            ["$component.group:$component.name:$component.version".toString(), licenseOf(component)]
        } as Map<String, String>
    }

    // the modules of the bundled classpath; the projects of the build are left out, as they are under the Apache License
    private List<BundledComponent> bundledComponents() {
        final modules = artifacts.get().findAll { ResolvedArtifactResult artifact ->
            artifact.id.componentIdentifier instanceof ModuleComponentIdentifier
        }.groupBy { ResolvedArtifactResult artifact ->
            artifact.id.componentIdentifier as ModuleComponentIdentifier
        }
        modules.collect { ModuleComponentIdentifier id, List<ResolvedArtifactResult> moduleArtifacts ->
            new BundledComponent(
                    group: id.group,
                    name: id.module,
                    version: id.version,
                    carriesLicenseFile: moduleArtifacts.any { carriesLicenseFile(it.file) }
            )
        }.sort { it.toString() }
    }

    private static String licenseOf(Map component) {
        final licenses = (component.licenses ?: []) as List<Map>
        if (!licenses) {
            return null
        }
        final license = licenses.first().license as Map
        return (license?.id ?: license?.name ?: licenses.first().expression) as String
    }

    private static boolean carriesLicenseFile(File jar) {
        if (!jar.file) {
            return false
        }
        return new ZipFile(jar).withCloseable { ZipFile zip ->
            zip.entries().toList().any { entry ->
                !entry.directory && LICENSE_FILE_PATTERN.matcher(entry.name).matches() &&
                        zip.getInputStream(entry).getText('UTF-8').trim()
            }
        }
    }

    private static String render(List<BundledComponent> otherLicensed, Map<String, List<BundledComponent>> textsUsed,
                                 Map<String, String> texts) {
        if (!otherLicensed) {
            return ''
        }

        final out = new StringBuilder()
        out << SEPARATOR << '\n\n'
        out << 'This product bundles the following components, which are licensed under the\n'
        out << 'licenses named here and not under the Apache License, Version 2.0. Their\n'
        out << 'license texts are part of this file.\n\n'
        otherLicensed.each { out << "    $it (${it.license})\n" }

        textsUsed.each { key, components ->
            out << '\n' << SEPARATOR << '\n\n'
            out << "License of ${components.join(', ')}:\n\n"
            out << texts[key].trim() << '\n'
        }
        return out.toString()
    }

    private static class BundledComponent {

        String group
        String name
        String version
        String license
        boolean carriesLicenseFile

        String getCoordinates() {
            "$group:$name:$version"
        }

        @Override
        String toString() {
            "$group:$name $version"
        }
    }
}
