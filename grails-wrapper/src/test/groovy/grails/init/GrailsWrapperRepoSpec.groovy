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
package grails.init

import java.nio.file.Path

import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll
import uk.org.webcompere.systemstubs.SystemStubs

class GrailsWrapperRepoSpec extends Specification {

    @TempDir
    Path tempDir

    def cleanup() {
        System.clearProperty('grails.repo.url')
    }

    def 'system property repo override wins over environment variable and trims entries'() {
        given:
        System.setProperty('grails.repo.url', ' https://repo-one.example/releases ; ; /tmp/local-repo ')

        when:
        List<String> repos = null
        SystemStubs.withEnvironmentVariable('GRAILS_REPO_URL', 'https://ignored.example/releases').execute {
            repos = GrailsWrapperRepo.getOverriddenMavenRepos()
        }

        then:
        repos == ['https://repo-one.example/releases', '/tmp/local-repo']
    }

    def 'environment repo override uses the same split and trim rules'() {
        when:
        List<String> repos = null
        SystemStubs.withEnvironmentVariable('GRAILS_REPO_URL', ' https://repo-one.example/releases ; ; https://repo-two.example/releases ').execute {
            repos = GrailsWrapperRepo.getOverriddenMavenRepos()
        }

        then:
        repos == ['https://repo-one.example/releases', 'https://repo-two.example/releases']
    }

    def 'file URI repo override is treated as a local maven repository'() {
        given:
        Path localRepo = tempDir.resolve('local-repo')

        when:
        GrailsWrapperRepo repo = GrailsWrapperRepo.createGrailsWrapperRepo(localRepo.toUri().toString())

        then:
        repo.isFile
        repo.getUrl() == [localRepo.toFile().path, 'org', 'apache', 'grails', GrailsWrapperHome.CLI_COMBINED_PROJECT_NAME].join(File.separator)
        repo.getRootMetadataUrl().endsWith([GrailsWrapperHome.CLI_COMBINED_PROJECT_NAME, 'maven-metadata-local.xml'].join(File.separator))
    }

    def 'a local repository that a build published to is read by its maven-metadata.xml'() {
        given: 'a directory with the metadata a publication to a repository writes, and none of a local Maven repository'
        Path localRepo = tempDir.resolve('deployed-repo')
        File artifact = new File(localRepo.toFile(), ['org', 'apache', 'grails', GrailsWrapperHome.CLI_COMBINED_PROJECT_NAME].join(File.separator))
        File version = new File(artifact, '9.0.0-SNAPSHOT')
        version.mkdirs()
        new File(artifact, 'maven-metadata.xml').text = '<metadata/>'
        new File(version, 'maven-metadata.xml').text = '<metadata/>'

        when:
        GrailsWrapperRepo repo = GrailsWrapperRepo.createGrailsWrapperRepo(localRepo.toString())

        then:
        repo.getRootMetadataUrl() == new File(artifact, 'maven-metadata.xml').path
        repo.getMetadataUrl(new GrailsVersion('9.0.0-SNAPSHOT')) == new File(version, 'maven-metadata.xml').path

        when: 'the directory also has the metadata of a local Maven repository'
        new File(artifact, 'maven-metadata-local.xml').text = '<metadata/>'
        new File(version, 'maven-metadata-local.xml').text = '<metadata/>'

        then: 'that one is preferred, as before'
        repo.getRootMetadataUrl() == new File(artifact, 'maven-metadata-local.xml').path
        repo.getMetadataUrl(new GrailsVersion('9.0.0-SNAPSHOT')) == new File(version, 'maven-metadata-local.xml').path
    }

    def 'only the repositories of the override are marked as overridden'() {
        given:
        System.setProperty('grails.repo.url', tempDir.resolve('local-repo').toString())

        when:
        List<GrailsWrapperRepo> repos = GrailsWrapperRepo.getSelectedRepos()

        then:
        repos*.overridden == [true, false, false]
    }

    def 'HTTP scheme repo override is rejected regardless of case'() {
        when:
        GrailsWrapperRepo.createGrailsWrapperRepo('HTTP://localhost/releases/')

        then:
        def e = thrown(IllegalArgumentException)
        e.message == 'Grails wrapper remote repository URLs must use HTTPS: HTTP://localhost/releases/'
    }

    def 'an HTTPS repo override without a host is rejected, and shown as it was given'() {
        when:
        GrailsWrapperRepo.createGrailsWrapperRepo('https:///releases')

        then:
        def e = thrown(IllegalArgumentException)
        e.message == 'Invalid Grails wrapper remote repository URL, which names no host: https:///releases'
    }

    @Unroll
    def 'in a text that #situation the user and the password of each URL are hidden, and the rest is kept as it was'() {
        expect:
        GrailsWrapperRepo.textWithoutCredentials(text) == shown

        where:
        situation                                   | text                                                                                     || shown
        'is not there'                              | null                                                                                     || null
        'has no URL'                                | 'the download failed:  IOException\tat the end'                                         || 'the download failed:  IOException\tat the end'
        'has two URLs among other words'            | 'HTTP 503 for https://deployer:s3cret@one.example/a, then https://two.example/b'         || 'HTTP 503 for https://***@one.example/a, then https://two.example/b'
        'has an @ right after the quote it opens'   | 'Proxy returns "@repository.example.invalid/releases"'                                  || 'Proxy returns "***@repository.example.invalid/releases"'
    }

    def 'a URL that is not there is shown as not there'() {
        expect:
        GrailsWrapperRepo.withoutCredentials(null) == null
    }

    def 'malformed URL-shaped repo override is rejected rather than treated as a local path'() {
        when: 'a value that is clearly URL-shaped but not a parseable URI is supplied'
        GrailsWrapperRepo.createGrailsWrapperRepo('https://repo example/releases')

        then: 'it is classified as a broken remote override and rejected, not searched on the filesystem'
        def e = thrown(IllegalArgumentException)
        e.message.startsWith('Invalid Grails wrapper remote repository URL:')
    }

    def 'malformed local path override without a scheme separator remains a local repository'() {
        when: 'a non-URL local path that does not parse as a URI is supplied'
        GrailsWrapperRepo repo = GrailsWrapperRepo.createGrailsWrapperRepo('/tmp/local repo/releases')

        then: 'it is still treated as a local maven repository'
        repo.isFile
    }

    def 'malformed local path override with an interior scheme separator remains a local repository'() {
        when: 'an absolute local path whose interior contains "://" but has no leading scheme is supplied'
        GrailsWrapperRepo repo = GrailsWrapperRepo.createGrailsWrapperRepo('/tmp/cache://local repo/releases')

        then: 'the interior separator is not treated as a URL scheme, so it stays a local repository'
        repo.isFile
    }

    def 'Windows drive-relative repo override is treated as a local repository'() {
        when: 'a Windows drive-relative path (single-letter scheme, no authority) is supplied'
        GrailsWrapperRepo repo = GrailsWrapperRepo.createGrailsWrapperRepo('C:repo/releases')

        then: 'the drive letter is not treated as a URL scheme, so it stays a local repository'
        repo.isFile
    }

    def 'Windows absolute repo override is treated as a local repository'() {
        expect: 'both separator styles classify as local filesystem repositories'
        GrailsWrapperRepo.createGrailsWrapperRepo(windowsPath).isFile

        where:
        windowsPath << ['C:\\Users\\me\\.m2\\repository', 'C:/Users/me/.m2/repository', 'C:my repo\\releases']
    }

    def 'the mavenLocal() alias resolves to the local maven repository'() {
        when:
        GrailsWrapperRepo repo = GrailsWrapperRepo.createGrailsWrapperRepo('mavenLocal()')

        then:
        repo.isFile
        repo.getUrl().startsWith([System.getProperty('user.home'), '.m2', 'repository'].join(File.separator))
    }

    def 'the mavenCentral() alias resolves to the Maven Central URL'() {
        when:
        GrailsWrapperRepo repo = GrailsWrapperRepo.createGrailsWrapperRepo('mavenCentral()')

        then:
        !repo.isFile
        repo.getUrl().startsWith('https://repo1.maven.org/maven2')
    }

    def 'single-letter scheme with an authority is a remote URL, not a drive letter'() {
        when: 'a URL whose single-letter scheme carries a "//" authority is supplied'
        GrailsWrapperRepo.createGrailsWrapperRepo('c://host/releases')

        then: 'it is classified remote and rejected for not using HTTPS'
        def e = thrown(IllegalArgumentException)
        e.message == 'Grails wrapper remote repository URLs must use HTTPS: c://host/releases'
    }
}
