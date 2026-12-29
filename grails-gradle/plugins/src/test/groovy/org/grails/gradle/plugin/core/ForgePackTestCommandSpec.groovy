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

import java.time.Duration
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

import javax.tools.JavaCompiler
import javax.tools.ToolProvider

import groovy.io.FileType

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenArtifact
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.publish.maven.tasks.GenerateMavenPom
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.IgnoreIf
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * The command {@code forgePackTest} builds a generated application with, and what it shows of an
 * address: the parts of the task that do not need a build to be looked at, and the one for Windows
 * that no test of this build runs. And what the task makes of the applications it builds, run in a
 * project of the test with the stand-in for Forge of {@link GrailsPluginForgePackTestSpec}, which
 * generates for each fixture a wrapper that ends as the name of the fixture says.
 */
class ForgePackTestCommandSpec extends Specification {

    @TempDir
    File directory

    void "the wrapper is started by itself, with each argument as one argument, whatever spaces the paths have"() {
        given:
        File application = new File('/work/my plugin/build/forge-pack-fixtures/web')

        when:
        List<String> command = ForgePackTestTask.wrapperCommand(application, false, ['assemble', 'test'], '/Users/a b/.gradle', false, ['--stacktrace'])

        then:
        command == [new File(application, 'gradlew').absolutePath, 'assemble', 'test', '--console=plain', '--gradle-user-home', '/Users/a b/.gradle',
                    '--stacktrace']
    }

    void "on Windows the batch file is the command, not a line for cmd that would have to quote it"() {
        given:
        File application = new File('C:\\work\\my plugin\\build\\forge-pack-fixtures\\web')

        when:
        List<String> command = ForgePackTestTask.wrapperCommand(application, true, ['assemble'], 'C:\\Users\\a b\\.gradle', true, ['-Pname=a value'])

        then: 'the process is given its arguments one by one, and quotes those with spaces itself'
        command.size() == 7
        command[0] == new File(application, 'gradlew.bat').absolutePath
        !command.any { it.equalsIgnoreCase('cmd') || it == '/c' }
        command.drop(1) == ['assemble', '--console=plain', '--gradle-user-home', 'C:\\Users\\a b\\.gradle', '--offline', '-Pname=a value']
    }

    @Unroll
    void "a line is shown without the user and the password of an address: #line"() {
        expect:
        ForgePackTestTask.withoutUserInfo(line) == shown

        where:
        line                                                         || shown
        'https://alice:hunter2@host.example/maven'                   || 'https://host.example/maven'
        "Could not GET 'https://alice:hunter2@host.example/a.pom'."  || "Could not GET 'https://host.example/a.pom'."
        'https://token@host.example/maven and sftp://u:p@other/x'    || 'https://host.example/maven and sftp://other/x'
        'https://host.example/maven'                                 || 'https://host.example/maven'
        'mail alice@host.example about https://host.example/a@b'     || 'mail alice@host.example about https://host.example/a@b'
    }

    void "the repositories stand for themselves as an input of the task by a digest, which tells them apart and does not hold them"() {
        expect:
        ForgePackFixtureRepositories.digest(['https://alice:hunter2@host.example/maven']) ==~ /[0-9a-f]{64}/
        ForgePackFixtureRepositories.digest(['a', 'b']) != ForgePackFixtureRepositories.digest(['ab'])
        ForgePackFixtureRepositories.digest(['a', 'b']) != ForgePackFixtureRepositories.digest(['b', 'a'])
        ForgePackFixtureRepositories.digest([]) == ForgePackFixtureRepositories.digest([])
    }

    void "a repository at a file address is given to the applications as its path, whatever the case of the scheme"() {
        given:
        File repository = new File(directory, 'repository')
        Project project = ProjectBuilder.builder().withProjectDir(new File(directory, 'project')).build()
        project.repositories.maven { MavenArtifactRepository each -> each.url = repository.toURI() }
        project.repositories.maven { MavenArtifactRepository each -> each.url = URI.create('FILE:' + repository.toURI().rawPath + 'upper') }

        when:
        ForgePackFixtureRepositories of = ForgePackFixtureRepositories.of(project.repositories.withType(MavenArtifactRepository))

        then:
        of.used == [repository.absolutePath, new File(directory, 'repositoryupper').absolutePath]
        of.leftOut == []
    }

    @Unroll
    void "the repository of the build at #address is #given"() {
        given:
        Project project = ProjectBuilder.builder().withProjectDir(new File(directory, 'project')).build()
        project.repositories.maven { MavenArtifactRepository each -> each.url = URI.create(address) }

        when:
        ForgePackFixtureRepositories of = ForgePackFixtureRepositories.of(project.repositories.withType(MavenArtifactRepository))

        then:
        of.used == used
        of.leftOut == leftOut

        where:
        address                                             || used                                                 | leftOut
        'https://repo.maven.apache.org/maven2/'             || ['mavenCentral()']                                   | []
        'https://repo.maven.apache.org/maven2'              || ['mavenCentral()']                                   | []
        'HTTPS://Repo.Maven.Apache.Org/maven2/'             || ['mavenCentral()']                                   | []
        'https://repo.maven.apache.org:8443/maven2/'        || ['https://repo.maven.apache.org:8443/maven2/']       | []
        'https://repo.maven.apache.org/maven2/?mirror=true' || ['https://repo.maven.apache.org/maven2/?mirror=true'] | []
        'https://repo.maven.apache.org/central/'            || ['https://repo.maven.apache.org/central/']           | []
        'https://repo.maven.apache.org'                     || ['https://repo.maven.apache.org']                    | []
        'https://mirror.example.org/maven2/'                || ['https://mirror.example.org/maven2/']               | []
        'https://token@repo.maven.apache.org/maven2/'       || []                                                   | [userInfo('repo.maven.apache.org')]
        'https://a@b@host.example/maven'                    || []                                                   | [userInfo('a host that cannot be read')]
        'sftp://host.example/maven'                         || []                                                   | ['The repository of the build at sftp://host.example/maven is not one a generated application can be given, which are those with an https address and directories, and the applications of forgePackTest do not get it']

        given = used ? "given to the applications as ${used[0]}" : 'left out'
    }

    void "a repository of the build without an address is left out, and said by its name"() {
        given:
        Project project = ProjectBuilder.builder().withProjectDir(new File(directory, 'project')).build()
        project.repositories.maven { MavenArtifactRepository each -> each.name = 'Unfinished' }
        project.repositories.maven { MavenArtifactRepository each -> each.url = URI.create('https://repo.example.org/maven') }

        when:
        ForgePackFixtureRepositories of = ForgePackFixtureRepositories.of(project.repositories.withType(MavenArtifactRepository))

        then:
        of.used == ['https://repo.example.org/maven']
        of.leftOut == ['The repository Unfinished of the build has no address, and the applications of forgePackTest do not get it']
    }

    @IgnoreIf({ os.windows })
    void "a file address with a host, a share of Windows, is left out with the reason on another system, and fails nothing"() {
        given:
        Project project = ProjectBuilder.builder().withProjectDir(new File(directory, 'project')).build()
        project.repositories.maven { MavenArtifactRepository each -> each.url = URI.create('file://server/share/repository') }

        when:
        ForgePackFixtureRepositories of = ForgePackFixtureRepositories.of(project.repositories.withType(MavenArtifactRepository))

        then:
        of.used == []
        of.leftOut == ['The repository of the build at file://server/share/repository is a file address that is no path of this computer, ' +
                               'and the applications of forgePackTest do not get it']
    }

    @Requires({ os.windows })
    void "on Windows a file address with a host is the path of the share"() {
        given:
        Project project = ProjectBuilder.builder().withProjectDir(new File(directory, 'project')).build()
        project.repositories.maven { MavenArtifactRepository each -> each.url = URI.create('file://server/share/repository') }

        when:
        ForgePackFixtureRepositories of = ForgePackFixtureRepositories.of(project.repositories.withType(MavenArtifactRepository))

        then:
        of.used == ['\\\\server\\share\\repository']
        of.leftOut == []
    }

    void "the files of the Maven publications are laid out by their coordinates, with the classifier and the extension each artifact has"() {
        given: 'a publication of the component, with one more artifact, and one of an artifact without an extension'
        Project project = ProjectBuilder.builder().withProjectDir(new File(directory, 'project')).build()
        project.pluginManager.apply('java')
        project.pluginManager.apply('maven-publish')
        project.group = 'org.example'
        project.version = '1.0.0'
        File docs = new File(directory, 'docs.zip')
        File notes = new File(directory, 'NOTES')
        PublishingExtension publishing = project.extensions.getByType(PublishingExtension)
        publishing.publications.create('plugin', MavenPublication) { MavenPublication publication ->
            publication.artifactId = 'shop'
            publication.from(project.components.getByName('java'))
            publication.artifact(docs) { MavenArtifact artifact ->
                artifact.classifier = 'docs'
                artifact.extension = 'zip'
            }
        }
        publishing.publications.create('extra', MavenPublication) { MavenPublication publication ->
            publication.artifactId = 'shop-notes'
            publication.artifact(notes) { MavenArtifact artifact ->
                artifact.extension = ''
            }
        }

        when:
        Map<String, String> layout = ForgePackPublications.layout(publishing, project.tasks)

        then: 'each file goes where a Maven repository has it, the publications by name'
        layout.keySet().toList() == ['org/example/shop-notes/1.0.0/shop-notes-1.0.0',
                                     'org/example/shop-notes/1.0.0/shop-notes-1.0.0.module',
                                     'org/example/shop-notes/1.0.0/shop-notes-1.0.0.pom',
                                     'org/example/shop/1.0.0/shop-1.0.0-docs.zip',
                                     'org/example/shop/1.0.0/shop-1.0.0.jar',
                                     'org/example/shop/1.0.0/shop-1.0.0.module',
                                     'org/example/shop/1.0.0/shop-1.0.0.pom']
        layout['org/example/shop/1.0.0/shop-1.0.0-docs.zip'] == docs.absolutePath
        layout['org/example/shop-notes/1.0.0/shop-notes-1.0.0'] == notes.absolutePath
        layout['org/example/shop/1.0.0/shop-1.0.0.pom'] == project.tasks.named('generatePomFileForPluginPublication', GenerateMavenPom).get().destination.absolutePath

        when:
        Set<String> builtBy = project.files(ForgePackPublications.builtBy(publishing, project.tasks)).buildDependencies.getDependencies(null)*.name as Set

        then: 'they are built by the tasks that write them'
        builtBy.containsAll(['jar', 'generatePomFileForPluginPublication', 'generateMetadataFileForPluginPublication',
                             'generatePomFileForExtraPublication'])
    }

    void "a fixture that is given no time to be built in, or no task to run, fails the task before anything is generated: #problem"() {
        given:
        ForgePackTestTask task = forgePackTest(['solo web'])
        configure.call(task)

        when:
        task.test()

        then:
        GradleException e = thrown()
        e.message == "The feature pack in src/main/forge could not be tested: ${said}"
        !new File(directory, 'project/build/forge-pack-fixtures/solo').exists()

        where:
        problem         | configure                                                                         || said
        'no time'       | { ForgePackTestTask tested -> tested.fixtureTimeout.set(Duration.ZERO) }          || 'the time a fixture has to be built in is not a time'
        'a time before' | { ForgePackTestTask tested -> tested.fixtureTimeout.set(Duration.ofSeconds(-1)) } || 'the time a fixture has to be built in is not a time'
        'no task'       | { ForgePackTestTask tested -> tested.buildTasks.set([]) }                         || 'there is no task to run in the applications'
    }

    void "one application that is built is written down as built"() {
        given:
        ForgePackTestTask task = forgePackTest(['solo web'])

        when:
        task.test()

        then:
        new File(directory, 'project/build/forge-pack-test/report.txt').getText('UTF-8') == 'solo: built\n'

        and: 'with the Java of the environment of the build, where the task has no toolchain'
        new File(directory, 'project/build/forge-pack-test/solo/build.log').getText('UTF-8').readLines()
                .contains("stand-in wrapper JAVA_HOME: ${System.getenv('JAVA_HOME') ?: ''}".toString())
    }

    @IgnoreIf({ os.windows })
    void "one application that cannot be built fails the task, which says why: #why"() {
        given:
        ForgePackTestTask task = forgePackTest(["${name} web".toString()])
        task.fixtureTimeout.set(Duration.ofSeconds(1))

        when:
        task.test()

        then:
        GradleException e = thrown()
        e.message.startsWith('The feature pack in src/main/forge was generated into 1 application, of which 1 could not be built with assemble:\n' +
                "  - ${name}: ${failure}")
        e.message.contains(shown)
        new File(directory, 'project/build/forge-pack-test/report.txt').getText('UTF-8').startsWith("${name}: failed: ${failure}")

        where:
        why                                | name               || failure                                                                                  | shown
        'its task failed'                  | 'broken-solo'      || 'task :compileGroovy failed (Gradle ended with 1)'                                       | '      BUILD FAILED in 1s'
        'more tasks failed than are named' | 'many-solo'        || 'tasks :a, :b, :c, :d, :e failed (Gradle ended with 1)'                                  | '      went wrong 28'
        'it named no task'                 | 'silent-solo'      || 'Gradle ended with 1 and named no task that failed'                                      | '      BUILD FAILED in 1s'
        'it took longer than it was given' | 'slow-solo'        || 'the build was not done after 1 second and was stopped, with everything it had started' | '      stand-in wrapper does not end'
        'its wrapper could not be started' | 'unstartable-solo' || 'its gradlew could not be started: '                                                     | '    the whole log is in '
    }

    @IgnoreIf({ os.windows })
    void "what Gradle says went wrong is shown in bounds"() {
        given:
        ForgePackTestTask task = forgePackTest(['many-solo web'])

        when:
        task.test()

        then:
        GradleException e = thrown()
        List<String> shown = e.message.readLines().findAll { String line -> line.startsWith('      ') }*.trim()
        shown.size() == 30
        shown.first() == '* What went wrong:'
        shown.last() == 'went wrong 28'
    }

    void "a file a publication names that the build did not write is not given to the applications, and no repository is where none was written"() {
        given:
        ForgePackTestTask task = forgePackTest(['solo web'])
        File jar = new File(directory, 'project/build/libs/shop-1.0.jar')
        jar.parentFile.mkdirs()
        new ZipOutputStream(new FileOutputStream(jar)).withCloseable { ZipOutputStream zip ->
            zip.putNextEntry(new ZipEntry('marker.txt'))
            zip.write('shop'.bytes)
            zip.closeEntry()
        }
        String notWritten = new File(directory, 'project/build/publications/module.json').absolutePath
        File repository = new File(directory, 'project/build/forge-pack-repository')

        when: 'the module metadata of the publication was not written'
        task.publicationLayout.set(['org/example/shop/1.0/shop-1.0.jar': jar.absolutePath, 'org/example/shop/1.0/shop-1.0.module': notWritten])
        task.test()

        then: 'the repository has the jar alone, and is given to the applications'
        repositoryFiles(repository) == ['org/example/shop/1.0/shop-1.0.jar']
        new File(directory, 'project/build/forge-pack-fixtures/solo/repositories.txt').getText('UTF-8') == repository.absolutePath

        when: 'none of the files of the publication was written'
        task.publicationLayout.set(['org/example/shop/1.0/shop-1.0.module': notWritten])
        task.test()

        then: 'the applications have no repository of the publications'
        repositoryFiles(repository) == []
        new File(directory, 'project/build/forge-pack-fixtures/solo/repositories.txt').getText('UTF-8') == 'null'
    }

    void "a Forge whose lines do not add up fails the task, and is not taken for one that generated the applications: #what"() {
        given:
        ForgePackTestTask task = sayingForge(out, exit)

        when:
        task.test()

        then:
        GradleException e = thrown()
        e.message.startsWith("The feature pack in src/main/forge could not be tested (Forge ended with ${exit}). ")
        e.message.contains(said)
        !new File(directory, 'project/build/forge-pack-test/solo').exists()

        where:
        what                                | out                                                                                 | exit || said
        'it said twice that it was done'    | 'generated solo\n' + 'feature pack fixtures: generated=1 refused=0\n' * 2          | 0    || 'without saying that it had got to its end'
        'it ended as done, and refused one' | 'generated solo\nrefused other: no\nfeature pack fixtures: generated=1 refused=1\n' | 0    || "so it cannot be told what was generated: 'generated solo', 'refused other: no'"
        'it named a problem, and generated' | 'pack: bad\ngenerated solo\nfeature pack fixtures: generated=1 refused=0\n'         | 1    || "so it cannot be told what was generated: 'pack: bad', 'generated solo'"
    }

    void "a Forge that ends without a word is said to have ended with its number alone"() {
        given:
        ForgePackTestTask task = sayingForge('', 2)

        when:
        task.test()

        then:
        GradleException e = thrown()
        e.message == 'The feature pack in src/main/forge could not be tested (Forge ended with 2)'
    }

    // forgePackTest of a project with a pack, run with the stand-in for Forge and the fixtures given, built with assemble
    private ForgePackTestTask forgePackTest(List<String> fixtures) {
        File projectDir = new File(directory, 'project')
        File pack = new File(projectDir, 'src/main/forge')
        pack.mkdirs()
        new File(pack, 'feature.yml').text = 'name: acme-audit\n'
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        File forge = standIn()
        project.tasks.register('forgePackTest', ForgePackTestTask) { ForgePackTestTask task ->
            task.packDirectory.set(pack)
            task.toolingClasspath.from(forge)
            task.fixtures.set(fixtures)
            task.buildTasks.set(['assemble'])
            task.buildArguments.set([])
            task.repositories.set([])
            task.repositoriesLeftOut.set([])
            task.fixtureTimeout.set(Duration.ofMinutes(1))
            task.offline.set(false)
            task.gradleUserHome.set(new File(directory, 'gradle-user-home').absolutePath)
            task.fixturesDirectory.set(new File(projectDir, 'build/forge-pack-fixtures'))
            task.reportDirectory.set(new File(projectDir, 'build/forge-pack-test'))
            task.publicationRepository.set(new File(projectDir, 'build/forge-pack-repository'))
            task.publicationLayout.set([:])
        }.get()
    }

    // the classes of the stand-in for Forge of the functional specs, compiled from its source
    private File standIn() {
        File classes = new File(directory, 'stand-in')
        classes.mkdirs()
        File source = new File('src/test/resources/test-projects/plugin-forge-pack/forge-stub/src/main/java/org/apache/grails/forge/core/pack/PackFixtures.java')
        JavaCompiler compiler = ToolProvider.systemJavaCompiler
        assert compiler.run(null, null, null, '-encoding', 'UTF-8', '-d', classes.absolutePath, source.absolutePath) == 0
        classes
    }

    // forgePackTest with a stand-in for Forge that writes this to its standard output, nothing to the other, and ends with this number
    private ForgePackTestTask sayingForge(String out, int exit) {
        ForgePackTestTask task = forgePackTest(['solo web'])
        File pack = new File(directory, 'project/src/main/forge')
        new File(pack, 'out.txt').text = out
        new File(pack, 'err.txt').text = ''
        new File(pack, 'exit.txt').text = String.valueOf(exit)
        File classes = new File(directory, 'saying-forge')
        classes.mkdirs()
        File source = new File(directory, 'PackFixtures.java')
        source.text = '''
            package org.apache.grails.forge.core.pack;

            import java.nio.file.Files;
            import java.nio.file.Path;

            public class PackFixtures {
                public static void main(String[] args) throws Exception {
                    Path pack = Path.of(args[0]);
                    System.out.write(Files.readAllBytes(pack.resolve("out.txt")));
                    System.out.flush();
                    System.err.write(Files.readAllBytes(pack.resolve("err.txt")));
                    System.err.flush();
                    System.exit(Integer.parseInt(Files.readString(pack.resolve("exit.txt")).trim()));
                }
            }
        '''.stripIndent()
        assert ToolProvider.systemJavaCompiler.run(null, null, null, '-d', classes.absolutePath, source.absolutePath) == 0
        task.toolingClasspath.setFrom(classes)
        task
    }

    private static List<String> repositoryFiles(File repository) {
        List<String> files = []
        if (repository.isDirectory()) {
            repository.eachFileRecurse(FileType.FILES) { File file -> files << repository.toPath().relativize(file.toPath()).join('/') }
        }
        files.sort()
    }

    // what is said of a repository whose address has a user or a password
    private static String userInfo(String host) {
        "The repository of the build at ${host} has a user or a password in its address, and the applications of forgePackTest do not get it: " +
                'an address is written into their build files as it is. To use it all the same, name it in grails { forgePackTest { repositories = [...] } }'
    }
}
