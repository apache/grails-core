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
package org.apache.grails.gradle.testselection.plugin

import org.apache.grails.gradle.testselection.index.TestIndex
import org.apache.grails.gradle.testselection.layout.BuildLayout
import org.apache.grails.gradle.testselection.selection.TestSelection
import org.gradle.testkit.runner.BuildResult

/**
 * {@code selectTests} against a hand-written index, in a project laid out like a Grails application (artefact,
 * views and assets directories) with a browser test task that declares {@code grails-geb} and an advisory task, which
 * applies the Grails aggregate plugin, or the generic one where a feature says so. Nothing is compiled or run but the
 * selection.
 */
class SelectTestsFunctionalSpec extends TestSelectionFunctionalSpec {

    static final String SELECT_WITH_INDEX = '-Pgrails.test.index.file=build/test-index.json'

    void setup() {
        write('settings.gradle', "rootProject.name = 'grailsish'\n")
        write('build.gradle', '''\
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.grails-test-selection-aggregate'
            }
            sourceSets {
                main {
                    groovy {
                        srcDir 'grails-app/controllers'
                    }
                    resources {
                        srcDir 'grails-app/views'
                        srcDir 'grails-app/conf'
                    }
                }
                gebTest {
                    groovy {
                        srcDirs = ['src/geb-test/groovy']
                    }
                }
                nightlyTest {
                    groovy {
                        srcDirs = ['src/nightly-test/groovy']
                    }
                }
            }
            dependencies {
                // declared, never resolved: selectTests only reads what is declared
                gebTestImplementation 'org.apache.grails:grails-geb:8.0.0'
            }
            ['gebTest', 'nightlyTest'].each { String name ->
                tasks.register(name, Test) {
                    testClassesDirs = sourceSets[name].output.classesDirs
                    classpath = sourceSets[name].runtimeClasspath
                }
            }
            testSelection {
                advisoryTaskNames = ['nightlyTest']
                fullRunPaths = ['test-support/**']
                ignorablePaths = ['etc/**']
                candidateBaseRefs = ['refs/remotes/origin/release']
                alwaysFullBranches = ['release/**', 'hotfix/**']
            }
            ''')
        groovyClass('grails-app/controllers', 'com.example.PageController')
        groovyClass('grails-app/controllers', 'com.example.UrlMappings')
        write('grails-app/views/page/show.gsp', '<p>page</p>\n')
        write('grails-app/assets/javascripts/app.js', 'var app = 1;\n')
        groovyClass('src/main/groovy', 'com.example.Service')
        groovyClass('src/main/groovy', 'com.example.Other')
        groovyClass('src/test/groovy', 'com.example.ServiceSpec')
        groovyClass('src/test/groovy', 'com.example.OtherSpec')
        groovyClass('src/geb-test/groovy', 'com.example.PageGebSpec')
        groovyClass('src/nightly-test/groovy', 'com.example.ReportNightlySpec')
        initRepository()
        writeIndex(head())
    }

    void writeIndex(String commit) {
        TestIndex index = new TestIndex(commit: commit, built: '2026-12-01T00:00:00Z')
        index.tests.putAll([
                'com.example.ServiceSpec': [':test'] as Set,
                'com.example.OtherSpec': [':test'] as Set,
                'com.example.PageGebSpec': [':gebTest'] as Set,
                'com.example.ReportNightlySpec': [':nightlyTest'] as Set,
        ])
        index.classes.putAll([
                'com.example.Service': ['com.example.ServiceSpec', 'com.example.ReportNightlySpec'] as Set,
                'com.example.Other': ['com.example.OtherSpec'] as Set,
                'com.example.PageController': ['com.example.PageGebSpec'] as Set,
        ])
        file('build/test-index.json').text = index.toJson()
    }

    void change(String relativePath) {
        file(relativePath) << '\n// changed\n'
    }

    void 'an asset or a view selects the browser tests, detected from their grails-geb dependency'() {
        when:
        change('grails-app/assets/javascripts/app.js')
        run('selectTests', SELECT_WITH_INDEX)

        then:
        selection().selective
        selection().tasks == [':gebTest': ['com.example.PageGebSpec'] as Set]
        selection().selectedBy['com.example.PageGebSpec'] == ['browser-visible change grails-app/assets/javascripts/app.js'] as Set

        when:
        git('checkout', '--', '.')
        change('grails-app/views/page/show.gsp')
        run('selectTests', SELECT_WITH_INDEX)

        then:
        selection().tasks == [':gebTest': ['com.example.PageGebSpec'] as Set]
        selection().selectedBy['com.example.PageGebSpec'] == ['view of PageController'] as Set
    }

    void 'the Grails plugin adds the Grails directories to the layout of a project with a grails-app directory'() {
        when:
        change('src/main/groovy/com/example/Service.groovy')
        run('selectTests', SELECT_WITH_INDEX)
        BuildLayout layout = BuildLayout.load(file('build/test-selection-layout.json'))

        then:
        layout.project(':').viewsDirs == ['grails-app/views']
        layout.project(':').assetsDirs == ['grails-app/assets', 'src/main/webapp']
        layout.project(':').i18nDirs == ['grails-app/i18n']
        layout.project(':').configDirs == ['grails-app/conf', 'grails-app/init', 'grails-app/migrations']
    }

    void 'a change to the URL mappings, read once while the application starts, runs everything'() {
        when:
        change('grails-app/controllers/com/example/UrlMappings.groovy')
        run('selectTests', SELECT_WITH_INDEX)

        then:
        !selection().selective
        selection().reason == 'build, configuration or resources changed: grails-app/controllers/com/example/UrlMappings.groovy'
    }

    void 'an interceptor added under grails-app runs everything, any other added class selects what it reaches'() {
        when:
        groovyClass('grails-app/controllers', 'com.example.AuditInterceptor')
        change('src/main/groovy/com/example/Service.groovy')
        run('selectTests', SELECT_WITH_INDEX)

        then:
        !selection().selective
        selection().reason == 'an added interceptor matches requests by convention, without any other file changing: ' +
                'grails-app/controllers/com/example/AuditInterceptor.groovy'

        when:
        assert file('grails-app/controllers/com/example/AuditInterceptor.groovy').delete()
        groovyClass('src/main/groovy', 'com.example.ServiceAudit')
        run('selectTests', SELECT_WITH_INDEX)

        then:
        selection().selective
        selection().tasks == [':test': ['com.example.ServiceSpec'] as Set]
    }

    void 'with the generic plugin alone no Grails convention applies'() {
        given: 'the generic aggregate plugin, on a commit the index is built from'
        file('build.gradle').text = file('build.gradle').text.replace(GRAILS_AGGREGATE_PLUGIN, AGGREGATE_PLUGIN)
        commitAll('the generic plugin')
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        writeIndex(head())

        when: 'a view changes'
        change('grails-app/views/page/show.gsp')
        run('selectTests', SELECT_WITH_INDEX)

        then: 'it is a resource like any other, and the layout has no Grails directories'
        !selection().selective
        selection().reason == 'build, configuration or resources changed: grails-app/views/page/show.gsp'
        BuildLayout.load(file('build/test-selection-layout.json')).project(':').viewsDirs.isEmpty()
        BuildLayout.load(file('build/test-selection-layout.json')).project(':').configDirs.isEmpty()

        when: 'an asset changes'
        git('checkout', '--', '.')
        change('grails-app/assets/javascripts/app.js')
        run('selectTests', SELECT_WITH_INDEX)

        then: 'no rule maps it, and the test task with grails-geb is no browser task'
        !selection().selective
        selection().reason == 'no rule maps 1 changed files: grails-app/assets/javascripts/app.js'

        when: 'the URL mappings change'
        git('checkout', '--', '.')
        change('grails-app/controllers/com/example/UrlMappings.groovy')
        run('selectTests', SELECT_WITH_INDEX)

        then: 'they are a class no test executed'
        selection().selective
        selection().tasks.isEmpty()
        selection().unindexedClasses == ['com.example.UrlMappings'] as Set

        when: 'an artefact is added'
        git('checkout', '--', '.')
        groovyClass('grails-app/controllers', 'com.example.AuditInterceptor')
        run('selectTests', SELECT_WITH_INDEX)

        then: 'it is an added class like any other'
        !selection().selective
        selection().reason == 'the change adds classes no test is known to reach, and selects no test: com.example.AuditInterceptor'
    }

    void 'a change reaching an advisory task only recommends it, and the GitHub Actions outputs and summary are written'() {
        given:
        File outputs = file('gh/output')
        File summary = file('gh/summary.md')
        change('src/main/groovy/com/example/Service.groovy')

        when:
        BuildResult result = runner('selectTests', SELECT_WITH_INDEX)
                .withEnvironment(System.getenv() + [GITHUB_OUTPUT: outputs.absolutePath, GITHUB_STEP_SUMMARY: summary.absolutePath])
                .build()

        then:
        selection().tasks == [':test': ['com.example.ServiceSpec'] as Set]
        selection().advisoryTasks == [':nightlyTest': ['executes com.example.Service'] as Set]
        outputs.text == 'mode=selected\nselected=1\nadvisory=:nightlyTest\n'
        summary.text.startsWith('# Test selection')
        result.output.contains('Advisory task recommended: **:nightlyTest**')
    }

    void 'the GitHub Actions outputs and summary are written unless they are turned off: #how'() {
        given:
        File outputs = file('gh/output')
        File summary = file('gh/summary.md')
        change('src/main/groovy/com/example/Service.groovy')
        if (dsl != null) {
            file('build.gradle') << "\ntestSelection {\n    githubActions = ${dsl}\n}\n"
        }

        when:
        runner(*(['selectTests', SELECT_WITH_INDEX] + arguments))
                .withEnvironment(System.getenv() + [GITHUB_OUTPUT: outputs.absolutePath, GITHUB_STEP_SUMMARY: summary.absolutePath])
                .build()

        then:
        outputs.exists() == written
        summary.exists() == written

        where:
        how                                        | arguments                              | dsl     || written
        'on by default'                            | []                                     | null    || true
        'off with the property'                    | ['-Pgrails.test.githubActions=false']  | null    || false
        'on with the property'                     | ['-Pgrails.test.githubActions=true']   | null    || true
        'off in the build script'                  | []                                     | 'false' || false
        'off in the build script, over a property' | ['-Pgrails.test.githubActions=true']   | 'false' || false
    }

    void 'a directory of the indexes of the shards of one indexing run selects like one index: #what'() {
        given: 'the index, split in two shards'
        TestIndex whole = TestIndex.load(file('build/test-index.json'))
        TestIndex unit = new TestIndex(commit: whole.commit, built: whole.built)
        unit.tests.putAll(whole.tests.findAll { String test, Set<String> taskPaths -> taskPaths == [':test'] as Set })
        unit.classes.putAll(['com.example.Service': ['com.example.ServiceSpec'] as Set, 'com.example.Other': ['com.example.OtherSpec'] as Set])
        TestIndex other = new TestIndex(commit: secondCommit ?: whole.commit, built: whole.built)
        other.tests.putAll(whole.tests.findAll { String test, Set<String> taskPaths -> taskPaths != [':test'] as Set })
        other.classes.putAll(['com.example.Service': ['com.example.ReportNightlySpec'] as Set,
                              'com.example.PageController': ['com.example.PageGebSpec'] as Set])
        file('build/shards/test-index-1.json').text = unit.toJson()
        file('build/shards/test-index-2.json').text = other.toJson()
        file('build/shards/notes.txt').text = 'not an index'
        change('src/main/groovy/com/example/Service.groovy')

        when:
        run('selectTests', '-Pgrails.test.index.file=build/shards')

        then:
        selection().selective == !secondCommit
        selection().reason == (secondCommit ? "selection failed: the test indexes to merge are of different commits: ${head()}, ${secondCommit}".toString()
                : 'selected from the test index')
        selection().tasks == tasks
        selection().advisoryTasks.keySet() == [':nightlyTest'] as Set

        where:
        what          | secondCommit || tasks
        'one commit'  | null         || [':test': ['com.example.ServiceSpec'] as Set]
        'two commits' | 'other'      || [:]
    }

    void 'with unit selection off the unit tests are left out of the selection and run whole'() {
        given:
        change('src/main/groovy/com/example/Service.groovy')

        when:
        run('selectTests', SELECT_WITH_INDEX, '-Pgrails.test.selection.units=false')

        then:
        selection().selective
        !selection().units
        selection().tasks.isEmpty()
        !selection().narrows(':test')
        selection().narrows(':gebTest')
    }

    void 'paths added to the ignorable and full-run patterns extend the defaults'() {
        when: 'an ignorable file beside a production class'
        change('src/main/groovy/com/example/Other.groovy')
        write('etc/deploy.sh', 'echo deploy\n')
        run('selectTests', SELECT_WITH_INDEX)

        then:
        selection().tasks == [':test': ['com.example.OtherSpec'] as Set]

        when: 'a full-run path'
        write('test-support/Fixtures.groovy', 'class Fixtures {}\n')
        run('selectTests', SELECT_WITH_INDEX)

        then:
        !selection().selective
        selection().reason == 'build, configuration or resources changed: test-support/Fixtures.groovy'
    }

    void 'without -Pgrails.test.index.file, or with no value, the index in the build directory of the aggregator is used'() {
        given:
        change('src/main/groovy/com/example/Service.groovy')

        when:
        run('selectTests')

        then:
        selection().selective
        selection().tasks == [':test': ['com.example.ServiceSpec'] as Set]

        when:
        run('selectTests', '-Pgrails.test.index.file')

        then:
        selection().selective
        selection().tasks == [':test': ['com.example.ServiceSpec'] as Set]
    }

    void 'without an index everything runs and every advisory task is recommended'() {
        given: 'no index where selectTests looks by default'
        assert file('build/test-index.json').delete()
        change('src/main/groovy/com/example/Service.groovy')

        when:
        run('selectTests')

        then:
        !selection().selective
        selection().reason == "test index ${new File(projectDir, 'build/test-index.json')} not found"
        selection().head == head()
        selection().advisoryTasks.keySet() == [':nightlyTest'] as Set

        when:
        run('selectTests', '-Pgrails.test.index.file=build/missing.json')

        then:
        !selection().selective
        selection().reason.startsWith('test index ')
        selection().reason.endsWith('missing.json not found')

        when: 'the index is turned off, although there is one'
        writeIndex(head())
        run('selectTests', '-Pgrails.test.index.file=false')

        then:
        !selection().selective
        selection().reason == 'no test index given (testSelection.indexFile or -Pgrails.test.index.file)'
    }

    void 'an index built from a commit outside the history of the checkout runs everything'() {
        given:
        writeIndex('0123456789abcdef0123456789abcdef01234567')
        change('src/main/groovy/com/example/Service.groovy')

        when:
        run('selectTests', SELECT_WITH_INDEX)

        then:
        !selection().selective
        selection().reason == "index commit 0123456789abcdef0123456789abcdef01234567 is not an ancestor of the merge base ${head()}; rebuild the index or rebase"
    }

    void 'an unmapped file runs everything, unless unmapped files are left for review'() {
        given:
        change('src/main/groovy/com/example/Service.groovy')
        write('scripts/deploy.sh', 'echo deploy\n')

        when:
        run('selectTests', SELECT_WITH_INDEX)

        then:
        !selection().selective
        selection().reason == 'no rule maps 1 changed files: scripts/deploy.sh'

        when: 'the build is configured to leave unmapped files for review, on a commit the index is built from'
        file('build.gradle') << '''
            testSelection {
                unmappedFiles = REPORT
            }
            '''.stripIndent()
        git('add', 'build.gradle')
        git('commit', '-q', '-m', 'report unmapped files')
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        writeIndex(head())
        run('selectTests', SELECT_WITH_INDEX)

        then:
        selection().selective
        selection().tasks == [':test': ['com.example.ServiceSpec'] as Set]
        selection().unmappedFiles == ['scripts/deploy.sh'] as Set
        selection().reason.endsWith('1 changed files no rule maps are left for review: scripts/deploy.sh')
    }

    void 'an always-full branch runs everything, named by the property or checked out'() {
        given:
        change('src/main/groovy/com/example/Service.groovy')

        when:
        run('selectTests', SELECT_WITH_INDEX, '-Pgrails.test.branch=release/2.0')

        then:
        !selection().selective
        selection().reason == 'branch release/2.0 always runs everything (release/**, hotfix/**)'

        when:
        git('checkout', '-q', '-b', 'hotfix/2.0.1')
        run('selectTests', SELECT_WITH_INDEX)

        then:
        !selection().selective
        selection().reason.startsWith('branch hotfix/2.0.1 always runs everything')
    }

    void 'a branch cut from a release head is diffed from there'() {
        given: 'a release branch with a fix, a feature branch cut from it, and the base branch moved on'
        String indexCommit = head()
        git('checkout', '-q', '-b', 'release/1.0')
        change('src/main/groovy/com/example/Other.groovy')
        commitAll('release fix')
        git('update-ref', 'refs/remotes/origin/release/1.0', 'HEAD')
        String releaseHead = head()
        git('checkout', '-q', '-b', 'feature/x')
        change('src/main/groovy/com/example/Service.groovy')
        commitAll('feature')

        when:
        run('selectTests', SELECT_WITH_INDEX, '-Pgrails.test.branch=feature/x')

        then: 'the release fix is not part of the change'
        selection().selective
        selection().tasks == [':test': ['com.example.ServiceSpec'] as Set]
        selection().base == releaseHead
        selection().reason.endsWith("; merge base ${releaseHead.take(11)} is on origin/release/1.0, selected with the index from ${indexCommit.take(11)}")
    }

    void 'a list of changed files replaces git'() {
        given: 'no git repository at all'
        new File(projectDir, '.git').deleteDir()
        write('changes.txt', '''\
            # from another tool
            M\tsrc/main/groovy/com/example/Service.groovy
            grails-app/assets/javascripts/app.js
            ''')

        when:
        run('selectTests', SELECT_WITH_INDEX, '-Pgrails.test.changedFiles=changes.txt')
        TestSelection selection = selection()

        then:
        selection.selective
        selection.tasks == [':test': ['com.example.ServiceSpec'] as Set, ':gebTest': ['com.example.PageGebSpec'] as Set]
        selection.base == null
        selection.head == null
        selection.reason.endsWith("changes listed in ${new File(projectDir, 'changes.txt')}")
    }

    void 'a selection failure runs everything without failing the build'() {
        given:
        file('build/test-index.json').text = '{ not json'

        when:
        BuildResult result = run('selectTests', SELECT_WITH_INDEX)

        then:
        !selection().selective
        selection().reason.startsWith('selection failed: ')
        result.output.contains('Test selection failed, running everything')
    }

    void 'testIndex fails clearly when no test task recorded anything'() {
        when:
        BuildResult result = runAndFail('testIndex')

        then:
        result.output.contains('No per-test coverage was recorded: run the test tasks with -Pgrails.test.index first')
    }
}
