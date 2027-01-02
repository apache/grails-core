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
import org.apache.grails.gradle.testselection.layout.ProjectLayout
import org.apache.grails.gradle.testselection.layout.TestTaskLayout
import org.apache.grails.gradle.testselection.selection.ChangedFile
import org.apache.grails.gradle.testselection.selection.SelectionConventions
import org.apache.grails.gradle.testselection.selection.SelectionSettings
import org.apache.grails.gradle.testselection.selection.TestSelection
import spock.lang.Specification
import spock.lang.TempDir

/**
 * The base and change logic of {@link SelectionPlanner} against real git repositories.
 */
class SelectionPlannerSpec extends Specification {

    static final String FOO = 'src/main/groovy/com/example/Foo.groovy'
    static final String BAR = 'src/main/groovy/com/example/Bar.groovy'

    @TempDir
    File tempDir

    File repo

    BuildLayout layout = new BuildLayout(projects: [new ProjectLayout(path: ':', dir: '', sourceDirs: ['src/main/groovy'],
            testTasks: [new TestTaskLayout(path: ':test', sourceDirs: ['src/test/groovy'])])])

    TestIndex index = new TestIndex(
            tests: ['com.example.FooSpec': [':test'] as Set, 'com.example.BarSpec': [':test'] as Set],
            classes: ['com.example.Foo': ['com.example.FooSpec'] as Set, 'com.example.Bar': ['com.example.BarSpec'] as Set])

    void setup() {
        repo = new File(tempDir, 'repo').canonicalFile
        repo.mkdirs()
        git('init', '-q')
        writeSources(repo)
        commitAll('initial')
        index.commit = head()
    }

    void 'on the base branch itself, what changed since the index commit is selected'() {
        given:
        String indexCommit = head()
        change(FOO)
        commitAll('change Foo')
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')

        when:
        TestSelection selection = planner().plan()

        then:
        selection.tasks == [':test': ['com.example.FooSpec'] as Set]
        selection.base == indexCommit
        selection.head == head()
        selection.reason == 'selected from the test index; HEAD is on origin/main, diffed from the index commit'
    }

    void 'a branch is diffed from its merge base with the base ref, and untracked files count as added'() {
        given:
        String mergeBase = head()
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        git('checkout', '-q', '-b', 'feature/x')
        change(BAR)
        commitAll('change Bar')
        write('src/test/groovy/com/example/NewSpec.groovy', 'class NewSpec {}')

        when:
        TestSelection selection = planner().plan()

        then:
        selection.tasks == [':test': ['com.example.BarSpec', 'com.example.NewSpec'] as Set]
        selection.base == mergeBase
        selection.reason == 'selected from the test index'
        selection.selectedBy['com.example.NewSpec'] == ['added on the branch'] as Set
    }

    void 'an index older than the merge base is diffed from, so what the base branch changed since the index is selected too'() {
        given: 'the base branch changes Bar after the index was built, and a branch cut after that changes Foo'
        String indexCommit = head()
        change(BAR)
        commitAll('change Bar on the base branch')
        String mergeBase = head()
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        git('checkout', '-q', '-b', 'feature/x')
        change(FOO)
        commitAll('change Foo')

        when:
        TestSelection selection = planner().plan()

        then:
        selection.tasks == [':test': ['com.example.BarSpec', 'com.example.FooSpec'] as Set]
        selection.base == indexCommit
        selection.reason == "selected from the test index; diffed from the index commit ${indexCommit.take(11)}, which is older than the merge base ${mergeBase.take(11)}"
    }

    void 'with changes-since-index off, a branch is diffed from its merge base, not from an older index commit'() {
        given: 'the base branch changes Bar after the index was built, and a branch cut after that changes Foo'
        String indexCommit = head()
        change(BAR)
        commitAll('change Bar on the base branch')
        String mergeBase = head()
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        git('checkout', '-q', '-b', 'feature/x')
        change(FOO)
        commitAll('change Foo')

        when:
        TestSelection selection = planner(repo) { SelectionPlanner planner -> planner.settings.defaultsOff.add(SelectionSettings.CHANGES_SINCE_INDEX) }.plan()

        then: 'what the base branch changed since the index is not selected'
        selection.tasks == [':test': ['com.example.FooSpec'] as Set]
        selection.base == mergeBase
        selection.reason == "selected from the test index; diffed from the merge base ${mergeBase.take(11)}, not from the index commit ${indexCommit.take(11)}"
    }

    void 'with index-ancestry off, an index of a commit that is not an ancestor selects with the change since its commit'() {
        given: 'the index is built from a side branch, which changed Bar, and the base branch changes Foo'
        String start = head()
        git('checkout', '-q', '-b', 'side')
        change(BAR)
        commitAll('change Bar on the side')
        index.commit = head()
        git('checkout', '-q', start)
        change(FOO)
        commitAll('change Foo')
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')

        when:
        TestSelection checked = planner().plan()

        then:
        !checked.selective
        checked.reason == "index commit ${index.commit} is not an ancestor of the merge base ${head()}; rebuild the index or rebase"

        when:
        TestSelection unchecked = planner(repo) { SelectionPlanner planner -> planner.settings.defaultsOff.add(SelectionSettings.INDEX_ANCESTRY) }.plan()

        then: 'every file that differs from the index commit is selected, the side branch\'s change undone included'
        unchecked.selective
        unchecked.tasks == [':test': ['com.example.BarSpec', 'com.example.FooSpec'] as Set]
        unchecked.base == index.commit
    }

    void 'a build script the base branch changed after the index was built runs everything until the next index'() {
        given:
        String indexCommit = head()
        write('build.gradle', '// configured\n')
        commitAll('change the build on the base branch')
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        git('checkout', '-q', '-b', 'feature/x')
        change(FOO)
        commitAll('change Foo')

        when:
        TestSelection stale = planner().plan()

        then:
        !stale.selective
        stale.reason.startsWith('build, configuration or resources changed: build.gradle; ')
        stale.base == indexCommit

        when: 'the next index is built from the base branch'
        index.commit = git('rev-parse', 'origin/main').trim()
        TestSelection fresh = planner().plan()

        then:
        fresh.selective
        fresh.tasks == [':test': ['com.example.FooSpec'] as Set]
        fresh.reason == 'selected from the test index'
    }

    void 'the conventions widen the change before the rules run'() {
        given:
        File plain = new File(tempDir, 'plain')
        writeSources(plain)
        SelectionPlanner planner = new SelectionPlanner(new ProcessGit(plain, tempDir), plain, layout,
                new SelectionSettings(conventions: [new CompanionConventions()]))
        planner.index = index
        planner.changes = [new ChangedFile(status: 'M', path: FOO)]
        planner.changesSource = 'changes.txt'

        when:
        TestSelection selection = planner.plan()

        then:
        selection.tasks == [':test': ['com.example.BarSpec', 'com.example.FooSpec'] as Set]
        selection.selectedBy['com.example.BarSpec'] == ['executes com.example.Bar (renders src/main/groovy/com/example/Foo.groovy)', 'named after Bar'] as Set
    }

    void 'without the base ref in the checkout the index commit is the base'() {
        given:
        String indexCommit = head()
        change(FOO)
        commitAll('change Foo')

        when:
        TestSelection selection = planner().plan()

        then:
        selection.tasks == [':test': ['com.example.FooSpec'] as Set]
        selection.base == indexCommit
        selection.reason.endsWith('; origin/main is not in this checkout, diffed from the index commit')
    }

    void 'without a base ref given, the target of origin/HEAD is the base'() {
        given:
        String mergeBase = head()
        git('update-ref', 'refs/remotes/origin/develop', 'HEAD')
        git('symbolic-ref', 'refs/remotes/origin/HEAD', 'refs/remotes/origin/develop')
        git('checkout', '-q', '-b', 'feature/x')
        change(FOO)
        commitAll('change Foo')

        when:
        TestSelection selection = planner().plan()

        then:
        selection.base == mergeBase
        selection.reason == 'selected from the test index'
    }

    void 'on a tie the base ref wins when the index is in its history, otherwise the candidate selects without that check'() {
        given: 'a release cut where the branch was cut, so both merge bases are the same commit'
        String mergeBase = head()
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        git('update-ref', 'refs/remotes/origin/release/1.0', 'HEAD')
        git('checkout', '-q', '-b', 'feature/x')
        change(FOO)
        commitAll('change Foo')

        when:
        TestSelection onBase = planner { it.candidateBaseRefs = ['refs/remotes/origin/release'] }.plan()

        then:
        onBase.selective
        onBase.base == mergeBase
        onBase.reason == 'selected from the test index'

        when: 'the index is from a commit the base branch does not contain'
        index.commit = git('commit-tree', 'HEAD^{tree}', '-m', 'elsewhere').trim()
        TestSelection onCandidate = planner { it.candidateBaseRefs = ['refs/remotes/origin/release'] }.plan()

        then:
        onCandidate.selective
        onCandidate.tasks == [':test': ['com.example.FooSpec'] as Set]
        onCandidate.base == mergeBase
        onCandidate.reason.endsWith("; merge base ${mergeBase.take(11)} is on origin/release/1.0, selected with the index from ${index.commit.take(11)}")

        when: 'without the candidates, such an index runs everything'
        TestSelection stale = planner().plan()

        then:
        !stale.selective
        stale.reason == "index commit ${index.commit} is not an ancestor of the merge base ${mergeBase}; rebuild the index or rebase"
        stale.indexCommit == index.commit
    }

    void 'a candidate ref without history in common with HEAD is ignored'() {
        given:
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        String emptyTree = git('hash-object', '-t', 'tree', '-w', '--stdin').trim()
        git('update-ref', 'refs/remotes/origin/release/orphan', git('commit-tree', emptyTree, '-m', 'orphan').trim())
        git('checkout', '-q', '-b', 'feature/x')
        change(FOO)
        commitAll('change Foo')

        when:
        TestSelection selection = planner { it.candidateBaseRefs = ['refs/remotes/origin/release'] }.plan()

        then:
        selection.tasks == [':test': ['com.example.FooSpec'] as Set]
        selection.reason == 'selected from the test index'
    }

    void 'a build root below the git root sees only its own changes, with paths relative to itself'() {
        given:
        File buildRoot = new File(repo, 'build-root')
        writeSources(buildRoot)
        write('other/script.sh', 'echo 1\n')
        commitAll('nested build')
        index.commit = head()
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        git('checkout', '-q', '-b', 'feature/x')
        change("build-root/${FOO}")
        change('other/script.sh')
        write('other/new.sh', 'echo 2\n')
        write('build-root/src/test/groovy/com/example/NewSpec.groovy', 'class NewSpec {}')

        when:
        TestSelection selection = planner(buildRoot).plan()

        then:
        selection.selective
        selection.tasks == [':test': ['com.example.FooSpec', 'com.example.NewSpec'] as Set]
        selection.unmappedFiles.isEmpty()
    }

    void 'an always-full branch runs everything, also when CI names it with refs/heads/'() {
        given:
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        change(FOO)

        when:
        TestSelection selection = planner {
            it.branch = 'refs/heads/release/1.0'
            it.alwaysFullBranches = ['release/*']
        }.plan()

        then:
        !selection.selective
        selection.reason == 'branch release/1.0 always runs everything (release/*)'
        selection.base == head()
        selection.head == head()
    }

    void 'without an index everything runs, for the given reason'() {
        given:
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')

        when:
        TestSelection selection = planner {
            it.index = null
            it.missingIndexReason = 'test index build/test-index.json not found'
        }.plan()

        then:
        !selection.selective
        selection.reason == 'test index build/test-index.json not found'
        selection.base == head()
    }

    void 'outside a git repository planning fails, and a list of changes needs no git'() {
        given:
        File plain = new File(tempDir, 'plain')
        writeSources(plain)

        when:
        planner(plain).plan()

        then:
        thrown(IllegalStateException)

        when:
        TestSelection selection = planner(plain) {
            it.changes = [new ChangedFile(status: 'M', path: FOO)]
            it.changesSource = 'changes.txt'
        }.plan()

        then:
        selection.tasks == [':test': ['com.example.FooSpec'] as Set]
        selection.base == null
        selection.reason == 'selected from the test index; changes listed in changes.txt'
    }

    /** A framework in which a change to {@code Foo} changes what {@code Bar} does. */
    static class CompanionConventions extends SelectionConventions {

        @Override
        List<ChangedFile> expandChanges(File rootDir, BuildLayout layout, List<ChangedFile> changes) {
            assert rootDir.directory && layout != null
            changes.any { ChangedFile change -> change.path == FOO } ?
                    changes + [new ChangedFile(status: ChangedFile.MODIFIED, path: BAR, via: FOO)] : changes
        }
    }

    SelectionPlanner planner(File root = repo, Closure configure = {}) {
        SelectionPlanner planner = new SelectionPlanner(new ProcessGit(root, tempDir), root, layout, new SelectionSettings())
        planner.index = index
        configure(planner)
        planner
    }

    SelectionPlanner planner(Closure configure) {
        planner(repo, configure)
    }

    void writeSources(File root) {
        write(root, FOO, 'package com.example\nclass Foo {}\n')
        write(root, BAR, 'package com.example\nclass Bar {}\n')
        write(root, 'src/test/groovy/com/example/FooSpec.groovy', 'package com.example\nclass FooSpec {}\n')
        write(root, 'src/test/groovy/com/example/BarSpec.groovy', 'package com.example\nclass BarSpec {}\n')
    }

    void write(String path, String text) {
        write(repo, path, text)
    }

    static void write(File root, String path, String text) {
        File file = new File(root, path)
        file.parentFile.mkdirs()
        file.text = text
    }

    void change(String path) {
        new File(repo, path) << '// changed\n'
    }

    void commitAll(String message) {
        git('add', '-A')
        git('commit', '-q', '-m', message)
    }

    String head() {
        git('rev-parse', 'HEAD').trim()
    }

    String git(String... args) {
        new ProcessGit(repo, tempDir).run(args.toList())
    }

    /** {@link GitCommands} through a plain process, isolated from the user's and the system's git configuration. */
    static class ProcessGit implements GitCommands {

        final File dir
        final File home

        ProcessGit(File dir, File home) {
            this.dir = dir
            this.home = home
        }

        @Override
        String run(List<String> args) {
            Process process = start(args)
            String output = process.inputStream.getText('UTF-8')
            String error = process.errorStream.getText('UTF-8')
            if (process.waitFor() != 0) {
                throw new IllegalStateException("git ${args.join(' ')} failed: ${error}")
            }
            output
        }

        @Override
        boolean succeeds(List<String> args) {
            Process process = start(args)
            process.inputStream.text
            process.errorStream.text
            process.waitFor() == 0
        }

        private Process start(List<String> args) {
            List<String> command = ['git', '-c', 'user.name=Test', '-c', 'user.email=test@example.com', '-c', 'commit.gpgsign=false',
                                    '-c', 'init.defaultBranch=main']
            command.addAll(args)
            ProcessBuilder builder = new ProcessBuilder(command).directory(dir)
            builder.environment().put('GIT_CONFIG_NOSYSTEM', '1')
            builder.environment().put('GIT_CONFIG_GLOBAL', new File(home, 'gitconfig').absolutePath)
            builder.environment().put('GIT_CEILING_DIRECTORIES', home.absolutePath)
            Process process = builder.start()
            process.outputStream.close()
            process
        }
    }
}
