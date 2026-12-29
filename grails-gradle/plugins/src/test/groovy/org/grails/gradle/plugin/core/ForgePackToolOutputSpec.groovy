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

import java.nio.charset.StandardCharsets

import javax.tools.JavaCompiler
import javax.tools.ToolProvider

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.jvm.toolchain.JavaToolchainSpec
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.IgnoreIf
import spock.lang.Specification
import spock.lang.TempDir

/**
 * What a tool of a feature pack reads of what the JVM that runs Forge writes: both of its outputs as
 * UTF-8, also where the platform writes its output in another encoding.
 */
class ForgePackToolOutputSpec extends Specification {

    static final String SAID = 'Paquet « crème brûlée » ✓'

    @TempDir
    File directory

    // a locale whose encoding is US-ASCII stands for a console of Windows in another code page
    @IgnoreIf({ os.windows })
    void "what Forge writes on either output is read with its letters, in a JVM whose platform encoding is US-ASCII"() {
        given: 'a class that writes a line with letters outside ASCII on each output'
        File classes = new File(directory, 'classes')
        classes.mkdirs()
        File source = new File(directory, 'Writes.java')
        // the line is in the class, as escapes: an argument would be read in the encoding of the platform
        source.setText('''
            public class Writes {
                public static void main(String[] args) {
                    String line = "Paquet \\u00ab cr\\u00e8me br\\u00fbl\\u00e9e \\u00bb \\u2713";
                    System.out.println(line);
                    System.err.println(line);
                }
            }
        '''.stripIndent(), StandardCharsets.UTF_8.name())
        JavaCompiler compiler = ToolProvider.systemJavaCompiler
        assert compiler.run(null, null, null, '-encoding', 'UTF-8', '-d', classes.absolutePath, source.absolutePath) == 0

        and: 'a task of a pack tool that runs it'
        Project project = ProjectBuilder.builder().withProjectDir(new File(directory, 'project')).build()
        CheckForgePackTask task = project.tasks.register('checkForgePack', CheckForgePackTask).get()
        task.toolingClasspath.from(classes)

        when:
        ForgePackToolTask.Launched launched = task.launch('Writes', [], [LC_ALL: 'C', LANG: 'C'])

        then:
        launched.exitValue == 0
        launched.written == [SAID]
        launched.said == [SAID]
    }

    void "what Forge writes to the standard output is read up to #most lines of at most 2000 characters each"() {
        given: 'a Forge that names more problems than are read, one of them longer than a line is read'
        List<String> problems = (1..65).collect { int i -> "problem ${i}".toString() }
        problems[1] = 'x' * 2100
        CheckForgePackTask task = checkForgePack(problems.join('\n') + '\n', '', 1)

        when:
        task.check()

        then:
        GradleException e = thrown()
        List<String> shown = e.message.readLines()
        shown.first() == 'The feature pack in src/main/forge cannot be used:'
        shown.size() == most + 2
        shown[1] == '  - problem 1'
        shown[2] == '  - ' + 'x' * 2000 + '...'
        shown[most] == '  - problem 60'
        shown.last() == '  - and 5 more lines'

        where:
        most = ForgePackToolTask.MAX_LINES
    }

    void "what SLF4J says of a missing provider is not shown, and what else a Forge that could not check says is: #what"() {
        given:
        CheckForgePackTask task = checkForgePack('', errors, exit)

        when:
        task.check()

        then:
        GradleException e = thrown()
        e.message == said

        where:
        what                                  | errors                                    | exit || said
        'what it said'                        | slf4j() + 'Forge could not start: boom\n' | 2    || 'The feature pack in src/main/forge could not be checked (Forge ended with 2):\n  Forge could not start: boom'
        'nothing, where it said nothing else' | slf4j()                                   | 3    || 'The feature pack in src/main/forge could not be checked (Forge ended with 3)'
    }

    void "a line written beside the line of a pack that was checked is quoted, and cut at 200 characters"() {
        given:
        CheckForgePackTask task = checkForgePack('feature pack checked: templates=1 applications=1\n' + 'y' * 250 + '\n', '', 0)

        when:
        task.check()

        then:
        GradleException e = thrown()
        e.message.endsWith("so it cannot be told that the check was not ended early: '${'y' * 200}...'")
    }

    void "a Forge compiled for a later Java is said to need it, with the Java #used"() {
        given: 'a JVM that says what the launcher of Java says of a class compiled for Java 55'
        CheckForgePackTask task = checkForgePack('', 'Error: LinkageError occurred while loading main class org.apache.grails.forge.core.pack.PackCheck\n' +
                '\tjava.lang.UnsupportedClassVersionError: org/apache/grails/forge/core/pack/PackCheck has been compiled by a more recent version of ' +
                'the Java Runtime (class file version 99.0), this version of the Java Runtime only recognizes class file versions up to 61.0\n', 1)
        if (toolchain) {
            task.project.pluginManager.apply('java')
            task.javaLauncher.set(task.project.extensions.getByType(JavaToolchainService).launcherFor { JavaToolchainSpec spec ->
                spec.languageVersion.set(JavaLanguageVersion.current())
            })
        }

        when:
        task.check()

        then:
        GradleException e = thrown()
        e.message.startsWith('The feature pack in src/main/forge could not be checked (Forge ended with 1). This Forge needs Java 55 or later, ' +
                "and the toolchain of the project runs it with ${used}:")

        where:
        toolchain || used
        false     || 'the Java of the build'
        true      || "Java ${JavaLanguageVersion.current().asInt()}"
    }

    void "a Forge that could not be had in whole is not started, and the build is told what is missing: #what"() {
        given:
        CheckForgePackTask task = checkForgePack('feature pack checked: templates=1 applications=1\n', '', 0)
        task.toolingProblems.set(problems)

        when:
        task.check()

        then:
        GradleException e = thrown()
        e.message.contains(said)
        !task.markerFile.get().asFile.exists()

        where:
        what                                  | problems                                                                                                || said
        'more Forges than are listed'         | new ForgeToolingProblems((1..11).collect { "org.example:forge-${it}:1.0".toString() }, [], [])           || '  - org.example:forge-10:1.0\n  and 1 more\nA pack is checked with the Forge of the Grails version'
        'a module it needs'                   | new ForgeToolingProblems([], ['org.example:needed:1.0'], [])                                            || 'Forge, which checks it, was found, and 1 module it needs was not: org.example:needed:1.0. '
        'modules it needs'                    | new ForgeToolingProblems([], ['org.example:one:1.0', 'org.example:two:1.0'], [])                       || 'Forge, which checks it, was found, and 2 modules it needs were not: org.example:one:1.0, org.example:two:1.0. '
        'a file of a module'                  | new ForgeToolingProblems([], [], ['one-1.0.jar of org.example:one:1.0'])                                || 'could not be checked: one-1.0.jar of org.example:one:1.0 could not be fetched from the repositories of the build, which have its module.'
        'files of modules'                    | new ForgeToolingProblems([], [], ['one-1.0.jar of org.example:one:1.0', 'two-1.0.jar of org.example:two:1.0']) || 'which have their modules.'
    }

    void "a configuration of Forge that has nothing is said to have nothing to check with"() {
        given:
        CheckForgePackTask task = checkForgePack('', '', 0)
        task.toolingClasspath.setFrom()

        when:
        task.check()

        then:
        GradleException e = thrown()
        e.message == 'The feature pack in src/main/forge could not be checked: the grailsForgePackTooling configuration has nothing to check it with'
    }

    // checkForgePack of a project with a pack, run with a stand-in for Forge that writes what it is given and ends with the number given
    private CheckForgePackTask checkForgePack(String out, String err, int exit) {
        File projectDir = new File(directory, 'project')
        File pack = new File(projectDir, 'src/main/forge')
        pack.mkdirs()
        new File(pack, 'feature.yml').text = 'name: acme-audit\n'
        new File(pack, 'out.txt').setText(out, StandardCharsets.UTF_8.name())
        new File(pack, 'err.txt').setText(err, StandardCharsets.UTF_8.name())
        new File(pack, 'exit.txt').text = String.valueOf(exit)
        File classes = new File(directory, 'says')
        classes.mkdirs()
        File source = new File(directory, 'PackCheck.java')
        source.setText('''
            package org.apache.grails.forge.core.pack;

            import java.nio.file.Files;
            import java.nio.file.Path;

            public class PackCheck {
                public static void main(String[] args) throws Exception {
                    Path pack = Path.of(args[0]);
                    System.out.write(Files.readAllBytes(pack.resolve("out.txt")));
                    System.out.flush();
                    System.err.write(Files.readAllBytes(pack.resolve("err.txt")));
                    System.err.flush();
                    System.exit(Integer.parseInt(Files.readString(pack.resolve("exit.txt")).trim()));
                }
            }
        '''.stripIndent(), StandardCharsets.UTF_8.name())
        assert ToolProvider.systemJavaCompiler.run(null, null, null, '-d', classes.absolutePath, source.absolutePath) == 0
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        project.tasks.register('checkForgePack', CheckForgePackTask) { CheckForgePackTask task ->
            task.packDirectory.set(pack)
            task.packState.set('state')
            task.toolingClasspath.from(classes)
            task.markerFile.set(new File(projectDir, 'build/grails/forge-pack-check/checked'))
        }.get()
    }

    // what an SLF4J that does not know the property says when it has no provider
    private static String slf4j() {
        'SLF4J(W): No SLF4J providers were found.\n' +
                'SLF4J(W): Defaulting to no-operation (NOP) logger implementation\n' +
                'SLF4J(W): See https://www.slf4j.org/codes.html#noProviders for further details.\n'
    }
}
