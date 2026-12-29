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
package org.grails.datastore.gorm.mongodb.embedded

import de.flapdoodle.embed.mongo.distribution.Version
import de.flapdoodle.embed.mongo.packageresolver.Command
import de.flapdoodle.embed.mongo.packageresolver.PlatformPackageResolver
import de.flapdoodle.embed.process.config.store.Package
import de.flapdoodle.embed.process.distribution.ArchiveType
import de.flapdoodle.embed.process.distribution.Distribution
import de.flapdoodle.embed.process.distribution.Version as ProcessVersion
import de.flapdoodle.os.Architecture
import de.flapdoodle.os.CommonArchitecture
import de.flapdoodle.os.CommonOS
import de.flapdoodle.os.ImmutablePlatform
import de.flapdoodle.os.Platform
import de.flapdoodle.os.linux.AmazonVersion
import de.flapdoodle.os.linux.DebianVersion
import de.flapdoodle.os.linux.LinuxDistribution
import de.flapdoodle.os.linux.RedhatVersion
import de.flapdoodle.os.linux.UbuntuVersion

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Deterministic verification of {@link ExactVersionPackageResolver} against Flapdoodle's real
 * package catalog across platforms, omitted intermediate patches, listed patches, and versions
 * newer than the catalog.
 */
class ExactVersionPackageResolverSpec extends Specification {

    private final ExactVersionPackageResolver resolver = new ExactVersionPackageResolver(Command.MongoD)
    private final PlatformPackageResolver catalog = new PlatformPackageResolver(Command.MongoD)

    @Unroll
    void 'omitted intermediate patch #version retains the #label same-line platform template'() {
        given: 'a nearby cataloged template from the same major/minor line'
        Package expectedTemplate = catalog.packageFor(Distribution.of(templateVersion, platform))

        when:
        Package resolved = resolver.packageFor(Distribution.of(ProcessVersion.of(version), platform))

        then: 'only the version segment changes while platform identifier and package metadata stay intact'
        resolved.url() == expectedUrl
        resolved.archiveType() == expectedTemplate.archiveType()
        resolved.fileSet() == expectedTemplate.fileSet()
        resolved.hint() == expectedTemplate.hint()

        where:
        label                       | version  | templateVersion   | platform                                                      || expectedUrl
        'Amazon Linux 2023 x86_64'  | '7.0.33' | Version.Main.V7_0 | amazonLinux2023(CommonArchitecture.X86_64)                    || '/linux/mongodb-linux-x86_64-amazon2023-7.0.33.tgz'
        'Amazon Linux 2023 ARM64'   | '7.0.33' | Version.Main.V7_0 | amazonLinux2023(CommonArchitecture.ARM_64)                    || '/linux/mongodb-linux-aarch64-amazon2023-7.0.33.tgz'
        'Debian 12 x86_64'          | '7.0.33' | Version.Main.V7_0 | debian(DebianVersion.DEBIAN_12)                               || '/linux/mongodb-linux-x86_64-debian12-7.0.33.tgz'
        'RHEL 8 x86_64 (7.0.10)'    | '7.0.10' | Version.V7_0_9    | redhat(RedhatVersion.Redhat_8, CommonArchitecture.X86_64)     || '/linux/mongodb-linux-x86_64-rhel80-7.0.10.tgz'
        'RHEL 8 ARM64 (7.0.10)'     | '7.0.10' | Version.V7_0_9    | redhat(RedhatVersion.Redhat_8, CommonArchitecture.ARM_64)     || '/linux/mongodb-linux-aarch64-rhel82-7.0.10.tgz'
        'RHEL 8 x86_64 (7.0.13)'    | '7.0.13' | Version.V7_0_12   | redhat(RedhatVersion.Redhat_8, CommonArchitecture.X86_64)     || '/linux/mongodb-linux-x86_64-rhel80-7.0.13.tgz'
        'RHEL 8 ARM64 (7.0.13)'     | '7.0.13' | Version.V7_0_12   | redhat(RedhatVersion.Redhat_8, CommonArchitecture.ARM_64)     || '/linux/mongodb-linux-aarch64-rhel82-7.0.13.tgz'
        'RHEL 8 x86_64 (7.0.27)'    | '7.0.27' | Version.V7_0_26   | redhat(RedhatVersion.Redhat_8, CommonArchitecture.X86_64)     || '/linux/mongodb-linux-x86_64-rhel8-7.0.27.tgz'
        'RHEL 8 ARM64 (7.0.27)'     | '7.0.27' | Version.V7_0_26   | redhat(RedhatVersion.Redhat_8, CommonArchitecture.ARM_64)     || '/linux/mongodb-linux-aarch64-rhel8-7.0.27.tgz'
        'RHEL 8 x86_64 (7.0.33)'    | '7.0.33' | Version.Main.V7_0 | redhat(RedhatVersion.Redhat_8, CommonArchitecture.X86_64)     || '/linux/mongodb-linux-x86_64-rhel8-7.0.33.tgz'
        'RHEL 8 ARM64 (7.0.33)'     | '7.0.33' | Version.Main.V7_0 | redhat(RedhatVersion.Redhat_8, CommonArchitecture.ARM_64)     || '/linux/mongodb-linux-aarch64-rhel8-7.0.33.tgz'
        'RHEL 9 x86_64 (8.0.2)'     | '8.0.2'  | Version.V8_0_1    | redhat(RedhatVersion.Redhat_9, CommonArchitecture.X86_64)     || '/linux/mongodb-linux-x86_64-rhel93-8.0.2.tgz'
        'Ubuntu 24.04 x86_64 (8.0)' | '8.0.22' | Version.Main.V8_0 | ubuntu(UbuntuVersion.Ubuntu_24_04, CommonArchitecture.X86_64) || '/linux/mongodb-linux-x86_64-ubuntu2404-8.0.22.tgz'
        'Amazon Linux 2023 (newer)' | '7.0.35' | Version.Main.V7_0 | amazonLinux2023(CommonArchitecture.X86_64)                    || '/linux/mongodb-linux-x86_64-amazon2023-7.0.35.tgz'
    }

    @Unroll
    void 'unlisted release line #version retains historical #label archive identifiers'() {
        given: 'an earlier or neighbouring cataloged template with the release-era platform identifier'
        Package expectedTemplate = catalog.packageFor(Distribution.of(templateVersion, platform))

        when:
        Package resolved = resolver.packageFor(Distribution.of(ProcessVersion.of(version), platform))

        then:
        resolved.url() == expectedUrl
        resolved.archiveType() == expectedTemplate.archiveType()
        resolved.fileSet() == expectedTemplate.fileSet()

        where:
        label                      | version | templateVersion               | platform                                                      || expectedUrl
        'RHEL 8 x86_64'            | '7.2.0' | ProcessVersion.of('7.1.1')    | redhat(RedhatVersion.Redhat_8, CommonArchitecture.X86_64)     || '/linux/mongodb-linux-x86_64-rhel80-7.2.0.tgz'
        'RHEL 8 ARM64'             | '7.2.0' | ProcessVersion.of('7.1.1')    | redhat(RedhatVersion.Redhat_8, CommonArchitecture.ARM_64)     || '/linux/mongodb-linux-aarch64-rhel82-7.2.0.tgz'
        'Amazon Linux 2023 x86_64' | '7.2.0' | ProcessVersion.of('7.1.1')    | amazonLinux2023(CommonArchitecture.X86_64)                    || '/linux/mongodb-linux-x86_64-amazon2023-7.2.0.tgz'
        'Amazon Linux 2023 ARM64'  | '7.2.0' | ProcessVersion.of('7.1.1')    | amazonLinux2023(CommonArchitecture.ARM_64)                    || '/linux/mongodb-linux-aarch64-amazon2023-7.2.0.tgz'
        'Ubuntu 24.04 x86_64'      | '7.2.0' | ProcessVersion.of('7.1.1')    | ubuntu(UbuntuVersion.Ubuntu_24_04, CommonArchitecture.X86_64) || '/linux/mongodb-linux-x86_64-ubuntu2204-7.2.0.tgz'
        'RHEL 8 x86_64'            | '6.1.0' | ProcessVersion.of('6.0.16')   | redhat(RedhatVersion.Redhat_8, CommonArchitecture.X86_64)     || '/linux/mongodb-linux-x86_64-rhel80-6.1.0.tgz'
        'RHEL 8 ARM64'             | '6.1.0' | ProcessVersion.of('6.0.16')   | redhat(RedhatVersion.Redhat_8, CommonArchitecture.ARM_64)     || '/linux/mongodb-linux-aarch64-rhel82-6.1.0.tgz'
        'RHEL 8 x86_64'            | '6.2.0' | ProcessVersion.of('6.0.16')   | redhat(RedhatVersion.Redhat_8, CommonArchitecture.X86_64)     || '/linux/mongodb-linux-x86_64-rhel80-6.2.0.tgz'
        'RHEL 8 ARM64'             | '6.2.0' | ProcessVersion.of('6.0.16')   | redhat(RedhatVersion.Redhat_8, CommonArchitecture.ARM_64)     || '/linux/mongodb-linux-aarch64-rhel82-6.2.0.tgz'
    }

    @Unroll
    void 'published Amazon Linux 2023 MongoDB #version on #label resolves amazon2023 instead of generic Linux or failing'() {
        given: 'Flapdoodle catalogs Amazon Linux 2023 starting at 7.0.0 even though MongoDB published 6.0.15+'
        Package reference = catalog.packageFor(Distribution.of(Version.V7_0_0, platform))

        when:
        Package resolved = resolver.packageFor(Distribution.of(ProcessVersion.of(version), platform))

        then:
        resolved.url() == expectedUrl
        resolved.archiveType() == reference.archiveType()
        resolved.fileSet() == reference.fileSet()
        resolved.hint() == reference.hint()

        where:
        label    | version  | platform                                   || expectedUrl
        'x86_64' | '6.0.28' | amazonLinux2023(CommonArchitecture.X86_64) || '/linux/mongodb-linux-x86_64-amazon2023-6.0.28.tgz'
        'ARM64'  | '6.0.28' | amazonLinux2023(CommonArchitecture.ARM_64) || '/linux/mongodb-linux-aarch64-amazon2023-6.0.28.tgz'
        'x86_64' | '6.0.15' | amazonLinux2023(CommonArchitecture.X86_64) || '/linux/mongodb-linux-x86_64-amazon2023-6.0.15.tgz'
        'ARM64'  | '6.0.15' | amazonLinux2023(CommonArchitecture.ARM_64) || '/linux/mongodb-linux-aarch64-amazon2023-6.0.15.tgz'
    }

    void 'falls back to the closest earlier line when the requested major/minor line has no template for the platform'() {
        given: 'Debian 11 has 7.x templates in Flapdoodle but no 8.0 template'
        Platform platform = debian(DebianVersion.DEBIAN_11)
        Package earlierTemplate = catalog.packageFor(Distribution.of(ProcessVersion.of('7.3.3'), platform))

        when:
        Package resolved = resolver.packageFor(Distribution.of(ProcessVersion.of('8.0.22'), platform))

        then:
        resolved.url() == '/linux/mongodb-linux-x86_64-debian11-8.0.22.tgz'
        resolved.archiveType() == earlierTemplate.archiveType()
        resolved.fileSet() == earlierTemplate.fileSet()
        resolved.hint() == earlierTemplate.hint()
    }

    @Unroll
    void 'listed patch #version resolves directly on #label'() {
        given:
        Package direct = catalog.packageFor(Distribution.of(ProcessVersion.of(version), platform))

        when:
        Package resolved = resolver.packageFor(Distribution.of(ProcessVersion.of(version), platform))

        then:
        resolved == direct
        resolved.url() == expectedUrl
        resolved.archiveType() == expectedArchiveType

        where:
        label                      | version  | platform                                                      || expectedUrl                                         | expectedArchiveType
        'Ubuntu 22.04 x86_64'      | '6.0.28' | ubuntu(UbuntuVersion.Ubuntu_22_04, CommonArchitecture.X86_64) || '/linux/mongodb-linux-x86_64-ubuntu2204-6.0.28.tgz' | ArchiveType.TGZ
        'Ubuntu 24.04 x86_64'      | '8.0.23' | ubuntu(UbuntuVersion.Ubuntu_24_04, CommonArchitecture.X86_64) || '/linux/mongodb-linux-x86_64-ubuntu2404-8.0.23.tgz' | ArchiveType.TGZ
        'Amazon Linux 2023 x86_64' | '8.0.23' | amazonLinux2023(CommonArchitecture.X86_64)                    || '/linux/mongodb-linux-x86_64-amazon2023-8.0.23.tgz' | ArchiveType.TGZ
        'Amazon Linux 2023 ARM64'  | '8.0.23' | amazonLinux2023(CommonArchitecture.ARM_64)                    || '/linux/mongodb-linux-aarch64-amazon2023-8.0.23.tgz' | ArchiveType.TGZ
        'Debian 12 x86_64'         | '8.0.23' | debian(DebianVersion.DEBIAN_12)                               || '/linux/mongodb-linux-x86_64-debian12-8.0.23.tgz'   | ArchiveType.TGZ
        'macOS x86_64'             | '8.0.23' | macOs(CommonArchitecture.X86_64)                              || '/osx/mongodb-macos-x86_64-8.0.23.tgz'              | ArchiveType.TGZ
        'macOS ARM64'              | '8.0.23' | macOs(CommonArchitecture.ARM_64)                              || '/osx/mongodb-macos-arm64-8.0.23.tgz'               | ArchiveType.TGZ
        'Windows x86_64'           | '8.0.23' | windows()                                                     || '/windows/mongodb-windows-x86_64-8.0.23.zip'        | ArchiveType.ZIP
    }

    @Unroll
    void 'release #version newer than the catalog resolves on #label while preserving package metadata'() {
        given:
        Package latestCatalogLine = catalog.packageFor(Distribution.of(Version.Main.V8_3, platform))

        when:
        Package resolved = resolver.packageFor(Distribution.of(ProcessVersion.of(version), platform))

        then:
        resolved.url() == expectedUrl
        resolved.archiveType() == expectedArchiveType
        resolved.archiveType() == latestCatalogLine.archiveType()
        resolved.fileSet() == latestCatalogLine.fileSet()
        resolved.hint() == latestCatalogLine.hint()

        where:
        label                      | version | platform                                                      || expectedUrl                                          | expectedArchiveType
        'Ubuntu 24.04 x86_64'      | '9.0.9' | ubuntu(UbuntuVersion.Ubuntu_24_04, CommonArchitecture.X86_64) || '/linux/mongodb-linux-x86_64-ubuntu2404-9.0.9.tgz'   | ArchiveType.TGZ
        'Ubuntu 22.04 x86_64'      | '9.0.9' | ubuntu(UbuntuVersion.Ubuntu_22_04, CommonArchitecture.X86_64) || '/linux/mongodb-linux-x86_64-ubuntu2204-9.0.9.tgz'   | ArchiveType.TGZ
        'Ubuntu 20.04 x86_64'      | '9.0.9' | ubuntu(UbuntuVersion.Ubuntu_20_04, CommonArchitecture.X86_64) || '/linux/mongodb-linux-x86_64-ubuntu2004-9.0.9.tgz'   | ArchiveType.TGZ
        'unidentified Linux x86_64' | '9.0.9' | unidentifiedLinux(CommonArchitecture.X86_64)                  || '/linux/mongodb-linux-x86_64-ubuntu2004-9.0.9.tgz'   | ArchiveType.TGZ
        'Debian 12 x86_64'         | '9.0.9' | debian(DebianVersion.DEBIAN_12)                               || '/linux/mongodb-linux-x86_64-debian12-9.0.9.tgz'     | ArchiveType.TGZ
        'Amazon Linux 2023 x86_64' | '9.0.9' | amazonLinux2023(CommonArchitecture.X86_64)                    || '/linux/mongodb-linux-x86_64-amazon2023-9.0.9.tgz'   | ArchiveType.TGZ
        'Amazon Linux 2023 ARM64'  | '9.0.9' | amazonLinux2023(CommonArchitecture.ARM_64)                    || '/linux/mongodb-linux-aarch64-amazon2023-9.0.9.tgz'  | ArchiveType.TGZ
        'macOS x86_64'             | '9.0.9' | macOs(CommonArchitecture.X86_64)                              || '/osx/mongodb-macos-x86_64-9.0.9.tgz'                | ArchiveType.TGZ
        'macOS ARM64'              | '9.0.9' | macOs(CommonArchitecture.ARM_64)                              || '/osx/mongodb-macos-arm64-9.0.9.tgz'                 | ArchiveType.TGZ
        'Windows x86_64'           | '9.0.9' | windows()                                                     || '/windows/mongodb-windows-x86_64-9.0.9.zip'          | ArchiveType.ZIP
    }

    @Unroll
    void 'unavailable Amazon Linux 2023 #label MongoDB #version remains unresolved instead of using a generic or newer template'() {
        when:
        resolver.packageFor(Distribution.of(ProcessVersion.of(version), platform))

        then:
        ExactVersionPackageResolver.UnresolvedPackageException ex =
                thrown(ExactVersionPackageResolver.UnresolvedPackageException)
        ex.distribution().version().asInDownloadPath() == version
        ex.distribution().platform() == platform
        ex.message.contains(version)
        ex.message.contains('AmazonLinux2023')
        ex.cause instanceof IllegalArgumentException

        where:
        label    | version  | platform
        'ARM64'  | '6.0.0'  | amazonLinux2023(CommonArchitecture.ARM_64)
        'x86_64' | '6.0.0'  | amazonLinux2023(CommonArchitecture.X86_64)
        'ARM64'  | '6.0.14' | amazonLinux2023(CommonArchitecture.ARM_64)
        'x86_64' | '6.0.14' | amazonLinux2023(CommonArchitecture.X86_64)
    }

    private static Platform amazonLinux2023(Architecture architecture) {
        ImmutablePlatform.builder()
                .operatingSystem(CommonOS.Linux)
                .architecture(architecture)
                .distribution(LinuxDistribution.Amazon)
                .version(AmazonVersion.AmazonLinux2023)
                .build()
    }

    private static Platform debian(DebianVersion version) {
        ImmutablePlatform.builder()
                .operatingSystem(CommonOS.Linux)
                .architecture(CommonArchitecture.X86_64)
                .distribution(LinuxDistribution.Debian)
                .version(version)
                .build()
    }

    private static Platform redhat(RedhatVersion version, Architecture architecture) {
        ImmutablePlatform.builder()
                .operatingSystem(CommonOS.Linux)
                .architecture(architecture)
                .distribution(LinuxDistribution.Redhat)
                .version(version)
                .build()
    }

    private static Platform ubuntu(UbuntuVersion version, Architecture architecture) {
        ImmutablePlatform.builder()
                .operatingSystem(CommonOS.Linux)
                .architecture(architecture)
                .distribution(LinuxDistribution.Ubuntu)
                .version(version)
                .build()
    }

    private static Platform unidentifiedLinux(Architecture architecture) {
        ImmutablePlatform.builder()
                .operatingSystem(CommonOS.Linux)
                .architecture(architecture)
                .build()
    }

    private static Platform macOs(Architecture architecture) {
        ImmutablePlatform.builder()
                .operatingSystem(CommonOS.OS_X)
                .architecture(architecture)
                .build()
    }

    private static Platform windows() {
        ImmutablePlatform.builder()
                .operatingSystem(CommonOS.Windows)
                .architecture(CommonArchitecture.X86_64)
                .build()
    }
}
