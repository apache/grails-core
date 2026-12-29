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

import java.nio.file.Path

import org.gradle.testkit.runner.GradleRunner
import spock.lang.Specification
import spock.lang.TempDir

class GrailsCodeAnalysisPluginSpec extends Specification {

    @TempDir
    Path testProjectDir

    def "PMD enablement (global: #global, projects: '#projects', enablePmd() on :selected: #extension)"() {
        given:
        writeMultiProjectBuild('pmd', global, projects, extension)

        when:
        def result = run('tasks', '--all', '--configuration-cache')

        then:
        result.output.contains('selected:pmdMain') == selectedEnabled
        result.output.contains('excluded:pmdMain') == excludedEnabled

        where:
        global | projects    | extension || selectedEnabled | excludedEnabled
        null   | ''          | false     || false           | false
        true   | ''          | false     || true            | true
        null   | ':selected' | false     || true            | false
        null   | ''          | true      || true            | false
        null   | ':excluded' | true      || true            | true
        true   | ':selected' | true      || true            | true
        false  | ''          | true      || false           | false
        false  | ':selected' | false     || false           | false
        false  | ':selected' | true      || false           | false
    }

    def "SpotBugs enablement (global: #global, projects: '#projects', enableSpotbugs() on :selected: #extension)"() {
        given:
        writeMultiProjectBuild('spotbugs', global, projects, extension)

        when:
        def result = run('tasks', '--all', '--configuration-cache')

        then:
        result.output.contains('selected:spotbugsMain') == selectedEnabled
        result.output.contains('excluded:spotbugsMain') == excludedEnabled

        where:
        global | projects    | extension || selectedEnabled | excludedEnabled
        null   | ''          | false     || false           | false
        null   | ':selected' | false     || true            | false
        null   | ''          | true      || true            | false
        true   | ''          | true      || true            | true
        false  | ':selected' | true      || false           | false
    }

    def "PITest enablement (global: #global, projects: '#projects', enablePitest() on :selected: #extension)"() {
        given:
        writeMultiProjectBuild('pitest', global, projects, extension)

        when:
        def result = run('tasks', '--all', '--configuration-cache')

        then:
        result.output.contains('selected:pitest') == selectedEnabled
        result.output.contains('excluded:pitest') == excludedEnabled

        where:
        global | projects    | extension || selectedEnabled | excludedEnabled
        null   | ''          | false     || false           | false
        null   | ':selected' | false     || true            | false
        null   | ''          | true      || true            | false
        true   | ''          | true      || true            | true
        false  | ':selected' | true      || false           | false
    }

    def "enablePitest configures Groovy synthetic exclusions and targetClasses/targetTests properties"() {
        given:
        testProjectDir.resolve('gradle.properties').toFile().text = '''
            grails.code-analysis.pitest.targetClasses=org.grails.example.Foo,org.grails.example.Bar
            grails.code-analysis.pitest.targetTests=org.grails.example.FooSpec
        '''
        testProjectDir.resolve('build.gradle').toFile().text = '''
            plugins {
                id 'java'
                id 'org.apache.grails.gradle.grails-code-analysis'
            }
            grailsCodeAnalysis {
                enablePitest()
            }
            tasks.register('assertPitestConfigured') {
                Set<String> targetClasses = project.extensions.getByName('pitest').targetClasses.get()
                Set<String> targetTests = project.extensions.getByName('pitest').targetTests.get()
                Set<String> excludedMethods = project.extensions.getByName('pitest').excludedMethods.get()
                Set<String> excludedClasses = project.extensions.getByName('pitest').excludedClasses.get()
                doLast {
                    assert targetClasses == ['org.grails.example.Foo', 'org.grails.example.Bar'] as Set
                    assert targetTests == ['org.grails.example.FooSpec'] as Set
                    assert excludedMethods.contains('$getStaticMetaClass')
                    assert !excludedMethods.contains('invokeMethod')
                    assert !excludedMethods.contains('getProperty')
                    assert excludedClasses.contains('*$_closure*')
                }
            }
        '''

        when:
        def result = run('assertPitestConfigured', '--configuration-cache')

        then:
        result.output.contains('BUILD SUCCESSFUL')
    }

    def "PITest auto-enables on requested task, evaluates late group in targetClasses, defaults targetTests to *, and kills mutants in Spock with configuration cache"() {
        given:
        testProjectDir.resolve('gradle.properties').toFile().text = """
            pitestVersion=${System.getProperty('grails.test.pitestVersion')}
            pitestJunit5PluginVersion=${System.getProperty('grails.test.pitestJunit5PluginVersion')}
        """
        testProjectDir.resolve('settings.gradle').toFile().text = "include 'selected'"
        def selectedDir = testProjectDir.resolve('selected')
        selectedDir.toFile().mkdirs()
        selectedDir.resolve('build.gradle').toFile().text = '''
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.grails-code-analysis'
            }
            group = 'custom.group'
            repositories {
                mavenCentral()
            }
            dependencies {
                implementation localGroovy()
                testImplementation platform('org.spockframework:spock-bom:2.4-M6-groovy-4.0')
                testImplementation 'org.spockframework:spock-core'
                testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
            }
            tasks.withType(Test).configureEach {
                useJUnitPlatform()
            }
            tasks.register('assertLazyDefaults') {
                def targetClassesProvider = project.extensions.getByName('pitest').targetClasses
                def targetTestsProvider = project.extensions.getByName('pitest').targetTests
                doLast {
                    Set<String> classes = targetClassesProvider.get()
                    assert classes.containsAll(['org.apache.grails.*', 'org.grails.*', 'grails.*', 'custom.group.*'])
                    assert targetTestsProvider.get() == ['*'] as Set
                }
            }
        '''
        def javaFile = selectedDir.resolve('src/main/java/org/grails/example/Calculator.java').toFile()
        javaFile.parentFile.mkdirs()
        javaFile.text = '''
            package org.grails.example;

            public class Calculator {
                public static int add(int a, int b) {
                    return a + b;
                }

                public Object getProperty(String name) {
                    return "val:" + name;
                }
            }
        '''
        def mainFile = selectedDir.resolve('src/main/groovy/org/grails/example/GroovyCalculator.groovy').toFile()
        mainFile.parentFile.mkdirs()
        mainFile.text = '''
            package org.grails.example

            import groovy.transform.CompileStatic

            @CompileStatic
            class GroovyCalculator {
                static int multiply(int a, int b) {
                    return a * b
                }
            }
        '''
        def specFile = selectedDir.resolve('src/test/groovy/org/grails/example/CalculatorSpec.groovy').toFile()
        specFile.parentFile.mkdirs()
        specFile.text = '''
            package org.grails.example

            import spock.lang.Specification

            class CalculatorSpec extends Specification {
                def "kills mutants in add, multiply, and handwritten getProperty"() {
                    expect:
                    Calculator.add(2, 3) == 5
                    new Calculator().getProperty('foo') == 'val:foo'
                    GroovyCalculator.multiply(2, 3) == 6
                }
            }
        '''

        when:
        def defaultsRun = run(
                ':selected:assertLazyDefaults',
                '-Pgrails.code-analysis.enabled.pitest.projects=:selected',
                '--configuration-cache'
        )
        def firstRun = run(
                ':selected:pitest',
                '-Pgrails.code-analysis.pitest.targetClasses=org.grails.example.*',
                '--configuration-cache'
        )
        File mutationsXml = testProjectDir.resolve('build/reports/code-analysis/pitest/selected/mutations.xml').toFile()

        then:
        defaultsRun.output.contains('BUILD SUCCESSFUL')
        firstRun.output.contains('BUILD SUCCESSFUL')
        mutationsXml.exists()
        mutationsXml.text.contains("status='KILLED'")
        mutationsXml.text.contains('<mutatedMethod>add</mutatedMethod>')
        mutationsXml.text.contains('<mutatedMethod>getProperty</mutatedMethod>')
        mutationsXml.text.contains('<mutatedMethod>multiply</mutatedMethod>')

        when:
        def secondRun = run(
                ':selected:pitest',
                '-Pgrails.code-analysis.pitest.targetClasses=org.grails.example.*',
                '--configuration-cache'
        )

        then:
        secondRun.output.contains('Configuration cache entry reused')
    }

    def "PITest mutates classes of the projects named in mutableProjects, and only those, with the specs of the module it runs in"() {
        given:
        testProjectDir.resolve('gradle.properties').toFile().text = """
            pitestVersion=${System.getProperty('grails.test.pitestVersion')}
            pitestJunit5PluginVersion=${System.getProperty('grails.test.pitestJunit5PluginVersion')}
        """
        testProjectDir.resolve('settings.gradle').toFile().text = "include 'lib', 'selected'"
        def libDir = testProjectDir.resolve('lib')
        libDir.toFile().mkdirs()
        libDir.resolve('build.gradle').toFile().text = "plugins { id 'java-library' }"
        def javaFile = libDir.resolve('src/main/java/org/grails/example/Calculator.java').toFile()
        javaFile.parentFile.mkdirs()
        javaFile.text = '''
            package org.grails.example;

            public class Calculator {
                public static int add(int a, int b) {
                    return a + b;
                }
            }
        '''
        def selectedDir = testProjectDir.resolve('selected')
        selectedDir.toFile().mkdirs()
        selectedDir.resolve('build.gradle').toFile().text = '''
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.grails-code-analysis'
            }
            repositories {
                mavenCentral()
            }
            dependencies {
                implementation project(':lib')
                implementation localGroovy()
                testImplementation platform('org.spockframework:spock-bom:2.4-M6-groovy-4.0')
                testImplementation 'org.spockframework:spock-core'
                testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
            }
            tasks.withType(Test).configureEach {
                useJUnitPlatform()
            }
        '''
        def specFile = selectedDir.resolve('src/test/groovy/org/grails/example/CalculatorSpec.groovy').toFile()
        specFile.parentFile.mkdirs()
        specFile.text = '''
            package org.grails.example

            import spock.lang.Specification

            class CalculatorSpec extends Specification {
                def "adds"() {
                    expect:
                    Calculator.add(2, 3) == 5
                }
            }
        '''
        File mutationsXml = testProjectDir.resolve('build/reports/code-analysis/pitest/selected/mutations.xml').toFile()

        when: "the other project is not named"
        def withoutProperty = run(
                ':selected:pitest',
                '-Pgrails.code-analysis.pitest.targetClasses=org.grails.example.*'
        )

        then: "its classes are not mutated"
        withoutProperty.output.contains('BUILD SUCCESSFUL')
        !mutationsXml.exists() || !mutationsXml.text.contains('<mutatedMethod>add</mutatedMethod>')

        when: "the other project is named"
        def withProperty = run(
                ':selected:pitest',
                '-Pgrails.code-analysis.pitest.targetClasses=org.grails.example.*',
                '-Pgrails.code-analysis.pitest.mutableProjects=:lib',
                '--configuration-cache'
        )

        then: "its classes are mutated and the specs of this module kill the mutants"
        withProperty.output.contains('BUILD SUCCESSFUL')
        mutationsXml.exists()
        mutationsXml.text.contains('<mutatedClass>org.grails.example.Calculator</mutatedClass>')
        mutationsXml.text.contains("status='KILLED'")
        mutationsXml.text.contains('<mutatedMethod>add</mutatedMethod>')

        when: "the named project does not exist"
        def missing = runAndFail(
                ':selected:pitest',
                '-Pgrails.code-analysis.pitest.mutableProjects=:nowhere'
        )

        then:
        missing.output.contains('names a project that does not exist: :nowhere')
    }

    def "PITest sees the specs that a module extracts from its tck jar, which no test directory of the module holds"() {
        given: 'a module that runs the specs of a shared tck project, as the data modules do'
        testProjectDir.resolve('gradle.properties').toFile().text = """
            pitestVersion=${System.getProperty('grails.test.pitestVersion')}
            pitestJunit5PluginVersion=${System.getProperty('grails.test.pitestJunit5PluginVersion')}
        """
        testProjectDir.resolve('settings.gradle').toFile().text = "include 'tckjar', 'selected'"
        def tckDir = testProjectDir.resolve('tckjar')
        tckDir.toFile().mkdirs()
        tckDir.resolve('build.gradle').toFile().text = '''
            plugins { id 'groovy' }
            repositories { mavenCentral() }
            dependencies {
                implementation localGroovy()
                implementation platform('org.spockframework:spock-bom:2.4-M6-groovy-4.0')
                implementation 'org.spockframework:spock-core'
            }
        '''
        def tckSpec = tckDir.resolve('src/main/groovy/org/grails/example/TckCalculatorSpec.groovy').toFile()
        tckSpec.parentFile.mkdirs()
        tckSpec.text = '''
            package org.grails.example

            import spock.lang.Specification

            import spock.lang.IgnoreIf
            import spock.lang.Requires

            class TckCalculatorSpec extends Specification {
                def "adds"() {
                    expect: 'the class under test belongs to the module that extracts this spec, so it is looked up by name'
                    Class.forName('org.grails.example.Calculator').getMethod('add', int, int).invoke(null, 2, 3) == 5
                }

                @Requires({ System.getProperty('example.gorm.suite') == 'true' })
                def "multiplies on the suite that supports it"() {
                    expect: 'a mutant of multiply is killed only when this feature runs, which the suite flag of the module decides'
                    Class.forName('org.grails.example.Calculator').getMethod('multiply', int, int).invoke(null, 2, 3) == 6
                }

                @IgnoreIf({ System.getProperty('example.gorm.suite') == 'true' })
                def "is left out on the suite that does not support it"() {
                    expect: 'it fails when it runs, so the unmutated baseline of the mutation run fails when the flag is lost'
                    false
                }
            }
        '''
        def selectedDir = testProjectDir.resolve('selected')
        selectedDir.toFile().mkdirs()
        selectedDir.resolve('build.gradle').toFile().text = '''
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.grails-code-analysis'
            }
            repositories { mavenCentral() }
            configurations {
                tck { transitive = false }
                testImplementation.extendsFrom(tck)
            }
            dependencies {
                tck project(':tckjar')
                implementation localGroovy()
                testImplementation platform('org.spockframework:spock-bom:2.4-M6-groovy-4.0')
                testImplementation 'org.spockframework:spock-core'
                testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
            }
            tasks.withType(Test).configureEach {
                useJUnitPlatform()
                systemProperty('example.gorm.suite', 'true')
            }
        '''
        def javaFile = selectedDir.resolve('src/main/java/org/grails/example/Calculator.java').toFile()
        javaFile.parentFile.mkdirs()
        javaFile.text = '''
            package org.grails.example;

            public class Calculator {
                public static int add(int a, int b) {
                    return a + b;
                }

                public static int multiply(int a, int b) {
                    return a * b;
                }
            }
        '''
        File mutationsXml = testProjectDir.resolve('build/reports/code-analysis/pitest/selected/mutations.xml').toFile()

        when: 'the spec of the tck jar is the one that runs'
        def result = run(
                ':selected:pitest',
                '-Pgrails.code-analysis.pitest.targetClasses=org.grails.example.*',
                '-Pgrails.code-analysis.pitest.targetTests=org.grails.example.TckCalculatorSpec',
                '--configuration-cache'
        )

        then: 'it kills the mutants, instead of every mutant having no coverage'
        result.output.contains('BUILD SUCCESSFUL')
        mutationsXml.text.contains("status='KILLED'")
        !mutationsXml.text.contains("status='NO_COVERAGE'")

        and: 'the feature that needs the suite flag ran in the JVM of the mutation run and killed a mutant of multiply, and the feature that the flag excludes did not run, or the baseline would have failed'
        mutationsXml.text =~ /(?s)<mutation [^>]*status='KILLED'[^>]*>(?:(?!<\/mutation>).)*<mutatedMethod>multiply<\/mutatedMethod>/

        when: 'the same run is repeated with the configuration cache'
        def second = run(
                ':selected:pitest',
                '-Pgrails.code-analysis.pitest.targetClasses=org.grails.example.*',
                '-Pgrails.code-analysis.pitest.targetTests=org.grails.example.TckCalculatorSpec',
                '--configuration-cache'
        )

        then: 'the cached configuration holds the flag as well'
        second.output.contains('BUILD SUCCESSFUL')
        second.output.contains('Configuration cache entry reused')
        mutationsXml.text =~ /(?s)<mutation [^>]*status='KILLED'[^>]*>(?:(?!<\/mutation>).)*<mutatedMethod>multiply<\/mutatedMethod>/
    }

    def "a module without a tck configuration gets no extraction task for PITest"() {
        given:
        writeMultiProjectBuild('pitest', null, ':selected', false)

        when:
        def result = run('tasks', '--all', '--configuration-cache')

        then:
        result.output.contains('selected:pitest')
        !result.output.contains('extractTckForPitest')
    }

    def "enablePmd configures PMD immediately, so the build script customizes pmdMain and the reports directory afterwards"() {
        given:
        testProjectDir.resolve('build.gradle').toFile().text = '''
            plugins {
                id 'java'
                id 'org.apache.grails.gradle.grails-code-analysis'
            }
            grailsCodeAnalysis {
                enablePmd()
                enablePmd()
                reportsDirectory.set(layout.buildDirectory.dir('custom-analysis'))
            }
            tasks.named('pmdMain') {
                reports.xml.outputLocation.set(layout.buildDirectory.file('custom/pmd.xml'))
            }
            tasks.register('assertPmdCustomized') {
                File mainLocation = tasks.named('pmdMain').get().reports.xml.outputLocation.get().asFile
                File testLocation = tasks.named('pmdTest').get().reports.xml.outputLocation.get().asFile
                File expectedMain = file('build/custom/pmd.xml')
                File expectedTestDirectory = file('build/custom-analysis/pmd')
                doLast {
                    assert mainLocation == expectedMain
                    assert testLocation.parentFile == expectedTestDirectory
                }
            }
        '''

        when:
        def result = run('assertPmdCustomized', '--configuration-cache')

        then:
        result.output.contains('BUILD SUCCESSFUL')
    }

    def "the plugin can be applied and opted into after every project is evaluated"() {
        given:
        testProjectDir.resolve('build.gradle').toFile().text = '''
            plugins {
                id 'java'
                id 'org.apache.grails.gradle.grails-code-analysis' apply false
            }
            gradle.projectsEvaluated {
                pluginManager.apply('org.apache.grails.gradle.grails-code-analysis')
                grailsCodeAnalysis.enablePmd()
            }
        '''

        when:
        def result = run('tasks', '--all')

        then:
        result.output.contains('pmdMain')
    }

    def "PMD excludes generated build sources"() {
        given:
        testProjectDir.resolve('gradle.properties').toFile().text = 'grails.code-analysis.enabled.pmd=true\n'
        testProjectDir.resolve('build.gradle').toFile().text = """
            plugins {
                id 'java'
                id 'org.apache.grails.gradle.grails-code-analysis'
            }
            layout.buildDirectory.set(layout.projectDirectory.dir('generated-build'))
            sourceSets.main.java.srcDir('generated-build/generated/sources')
            tasks.register('assertPmdSources') {
                doLast {
                    assert !tasks.named('pmdMain').get().source.files.any { it.name == 'Generated.java' }
                }
            }
        """
        def generated = testProjectDir.resolve('generated-build/generated/sources/Generated.java').toFile()
        generated.parentFile.mkdirs()
        generated.text = 'class Generated {}'

        when:
        def result = run('assertPmdSources')

        then:
        result.output.contains('BUILD SUCCESSFUL')
    }

    def "PMD includes normal sources when the checkout has a build ancestor"() {
        given:
        Path projectDirectory = testProjectDir.resolve('build/checkouts/project')
        writePmdBuild(projectDirectory, '''
            tasks.register('assertPmdSources') {
                doLast {
                    assert tasks.named('pmdMain').get().source.files.any { it.name == 'Source.java' }
                }
            }
        ''')
        def source = projectDirectory.resolve('src/main/java/Source.java').toFile()
        source.parentFile.mkdirs()
        source.text = 'class Source {}'

        when:
        def result = run(projectDirectory, 'assertPmdSources')

        then:
        result.output.contains('BUILD SUCCESSFUL')
    }

    private void writePmdBuild(Path projectDirectory, String additionalConfiguration) {
        projectDirectory.toFile().mkdirs()
        projectDirectory.resolve('gradle.properties').toFile().text = 'grails.code-analysis.enabled.pmd=true\n'
        projectDirectory.resolve('build.gradle').toFile().text = """
            plugins {
                id 'java'
                id 'org.apache.grails.gradle.grails-code-analysis'
            }
            ${additionalConfiguration}
        """
    }

    private void writeMultiProjectBuild(String tool, Boolean global, String projects, boolean extension) {
        String optIn = tool == 'pmd' ? 'enablePmd()' : (tool == 'spotbugs' ? 'enableSpotbugs()' : 'enablePitest()')
        testProjectDir.resolve('gradle.properties').toFile().text = """${global == null ? '' : "grails.code-analysis.enabled.${tool}=${global}"}
${projects ? "grails.code-analysis.enabled.${tool}.projects=${projects}" : ''}
"""
        testProjectDir.resolve('settings.gradle').toFile().text = "include 'selected', 'excluded'"
        testProjectDir.resolve('selected').toFile().mkdirs()
        testProjectDir.resolve('excluded').toFile().mkdirs()
        ['selected', 'excluded'].each { projectName ->
            testProjectDir.resolve("${projectName}/build.gradle").toFile().text = """
                plugins {
                    id 'java'
                    id 'org.apache.grails.gradle.grails-code-analysis'
                }
                ${extension && projectName == 'selected' ? "grailsCodeAnalysis { ${optIn} }" : ''}
            """
        }
    }

    private def run(String... arguments) {
        run(testProjectDir, arguments)
    }

    private def runAndFail(String... arguments) {
        GradleRunner.create()
                .withProjectDir(testProjectDir.toFile())
                .withArguments(arguments + ['--stacktrace'])
                .withPluginClasspath()
                .buildAndFail()
    }

    private def run(Path projectDirectory, String... arguments) {
        GradleRunner.create()
                .withProjectDir(projectDirectory.toFile())
                .withArguments(arguments + ['--stacktrace'])
                .withPluginClasspath()
                .build()
    }
}
