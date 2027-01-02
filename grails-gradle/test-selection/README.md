<!--
SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
-->

Test Selection Plugins
========

> **Status: not published, and deliberately undocumented elsewhere.** The plugins
> (`org.apache.grails.gradle.test-selection`, `org.apache.grails.gradle.test-selection-aggregate`,
> `org.apache.grails.gradle.grails-test-selection` and `org.apache.grails.gradle.grails-test-selection-aggregate`, all
> in project `:grails-gradle-test-selection`) and their recorder (`grails-testing-support-test-index`) are built and
> tested on the 8.0.x line as tooling only. They are not in the published artifacts or the BOM, and the DSL, the `-P`
> properties and the file formats may still change before a release.
>
> **This README is the documentation.** It is written to become the user guide chapter for test selection, and covers
> both unpublished projects. Until they are published it is intentionally the only place test selection is described: it
> is left out of the user guide (`grails-doc`), the what's new and upgrade notes, and the agent skills under
> `grails-skills` (the upgrade and developer skills), because those describe what a released Grails version ships. See
> [When this is published](#when-this-is-published).

Test selection records which test classes execute which classes, and later runs only the tests a change can affect.

- An **indexing run** runs the test tasks under the JaCoCo agent with a recorder that writes the execution data of
  each test class separately. The aggregator's `testIndex` task folds the recordings into a **test index**,
  `build/test-index.json`: for every class, the test classes that executed it, and the commit the run was made from.
- A **selection** compares the checkout with a base branch, maps each changed file to tests with the index and a few
  rules for files coverage cannot see (build logic, configuration, resources, and with the Grails plugins views,
  templates, assets and message bundles), and writes `build/test-selection.json`. Whenever it cannot tell, it selects
  everything.
- A **later Gradle invocation** applies the selection: each test task runs only its selected test classes, and a task
  with none is skipped.

The aggregator is the project that applies an aggregate plugin, generic or Grails: the root project when the whole
build is one group of related projects, or one project per group when a build holds projects that are unrelated to each
other (see [One group or several](#one-group-or-several)).

It works with any Gradle JVM build that runs its tests on the JUnit Platform (Spock 2, JUnit Jupiter). There are two
sets of plugins (see [Generic and Grails plugins](#generic-and-grails-plugins)): the **generic plugins** know no
framework, and the **Grails plugins** apply them and add the Grails conventions: the `grails-app` directories, the rules
for views, assets and message bundles, and the detection of browser tests. Another framework adds its own conventions
the same way (see [Adding a framework's conventions](#adding-a-frameworks-conventions)).

```
index job (on push to the base branch)          change build (pull request, branch)
--------------------------------------          -----------------------------------
test tasks -Pgrails.test.index                  restore the newest index of the base branch
  recorder writes                               selectTests -Pgrails.test.index.file=build/test-index.json
  build/test-index/<task>/<test class>.exec                 -Pgrails.test.base=origin/<base>
testIndex (finalizes the test tasks)              |- git diff <index commit>, plus untracked files
  build/test-index.json --- cache/artifact --->   |- rules: index, naming, configuration, conventions
                                                  '- build/test-selection.json (+ .md, layout)
                                                test tasks -Pgrails.test.selection=build/test-selection.json
                                                  (a separate Gradle invocation)
```

Contents
--------

- [Quick start](#quick-start)
- [Generic and Grails plugins](#generic-and-grails-plugins)
- [One group or several](#one-group-or-several)
- [Tasks](#tasks)
- [Properties](#properties)
- [The testSelection extension](#the-testselection-extension)
- [Turning the defaults off](#turning-the-defaults-off)
- [How a selection is made](#how-a-selection-is-made)
- [The Grails conventions](#the-grails-conventions)
- [Adding a framework's conventions](#adding-a-frameworks-conventions)
- [When everything runs](#when-everything-runs)
- [Applying a selection](#applying-a-selection)
- [Browser tasks and advisory tasks](#browser-tasks-and-advisory-tasks)
- [Shadow mode](#shadow-mode)
- [Reporting hooks and CI integration](#reporting-hooks-and-ci-integration)
- [Reviewing or rewriting a selection](#reviewing-or-rewriting-a-selection)
- [GitHub Actions](#github-actions)
- [The recorder](#the-recorder)
- [Known limitations](#known-limitations)
- [In this repository](#in-this-repository)
- [When this is published](#when-this-is-published)

Quick start
-----------

The plugins are not published, so they cannot be resolved from a plugin repository yet. To try it, use it from this
repository (see [In this repository](#in-this-repository)) or include `grails-gradle` in a composite build
(`pluginManagement { includeBuild('<grails-core>/grails-gradle') }`) and point `testSelection.recorder` at a recorder
jar or project, because the recorder's default coordinates do not resolve either.

There are two kinds of plugin, each in a generic and a Grails variant (see
[Generic and Grails plugins](#generic-and-grails-plugins)):

- the **per-project plugin** (`org.apache.grails.gradle.test-selection`, or
  `org.apache.grails.gradle.grails-test-selection` for a Grails project): records with `-Pgrails.test.index`, applies a
  selection, and publishes what the project knows to its aggregator. Apply it to every project with tests.
- the **aggregate plugin** (`org.apache.grails.gradle.test-selection-aggregate`, or
  `org.apache.grails.gradle.grails-test-selection-aggregate` for a group of Grails projects): applies the per-project
  plugin too, and registers `testIndex`, `selectTests` and `testSelectionShadowReport` in the project it is applied to,
  which write to that project's `build` directory. Apply it to the project that aggregates a group of projects.

### A single-project build

```groovy
plugins {
    // a Grails application; any other JVM project applies org.apache.grails.gradle.test-selection-aggregate
    id 'org.apache.grails.gradle.grails-test-selection-aggregate'
}
```

```bash
# index: run the tests under JaCoCo; testIndex runs after them and writes build/test-index.json
./gradlew test integrationTest -Pgrails.test.index

# select: compare the checkout with the base branch, with the index in build/test-index.json
./gradlew selectTests -Pgrails.test.base=origin/main
cat build/test-selection.md

# apply, in a separate invocation
./gradlew test integrationTest -Pgrails.test.selection=build/test-selection.json
```

### A multi-project build

Apply the aggregate plugin to the root project, which owns the aggregate tasks, and the per-project plugin to every
project with tests:

```groovy
// build.gradle of the root project
plugins {
    id 'org.apache.grails.gradle.grails-test-selection-aggregate'
}

// each project with tests, or once for all of them
subprojects {
    apply plugin: 'org.apache.grails.gradle.grails-test-selection'
}
```

The selection policy, the frameworks' conventions included, is read from the aggregator, so a build of Grails
projects applies the Grails aggregate plugin to the aggregator; its other projects may apply either per-project
plugin.

Each project publishes its layout, its recordings and its shadow results as variants of its own configurations
(usage `grails-test-selection-*`, category `grails-test-selection`), which carry the path of its aggregator. The
aggregator resolves them from every project of the build without their dependencies, and leniently, so a project that
does not apply the plugin is left out, and keeps those of its group. No project changes another project's model; a
project reads whether its aggregator applies the aggregate plugin and where its build directory is, and an aggregator
reads the directories of the build's projects. The commands are the same as for a single project, run from the root.

The whole build is then one group: one index and one selection for every project, as in a single-project build.

A test task of a project that applies the per-project plugin while its aggregator applies no aggregate plugin (by
default: no project at or above it does) still records with `-Pgrails.test.index` and applies a selection, but
nothing aggregates it: no `testIndex` indexes its tests and no `selectTests` selects them.

Generic and Grails plugins
--------------------------

The **generic plugins**, `org.apache.grails.gradle.test-selection` and `org.apache.grails.gradle.test-selection-aggregate`,
know no framework. They record, index, select with the [generic rules](#the-rules), apply a selection and run shadow
mode, for any Gradle JVM build. A project's layout, as they read it, is the source and resource directories of its main
source set and of the source sets its test tasks run; a change to a main or test resource runs everything.

A framework adds what it knows through two extension points of the `testSelection` extension (see
[Adding a framework's conventions](#adding-a-frameworks-conventions)):

- `conventions`, read from the aggregator: path patterns, rules, and a way to widen the change before the rules run;
- `layoutContribution { }`, run for each project: directories of the kinds the generic layout leaves empty (views,
  assets, message bundles, configuration), and the project's browser tasks.

The **Grails plugins**, `org.apache.grails.gradle.grails-test-selection` and
`org.apache.grails.gradle.grails-test-selection-aggregate`, are the generic plugins with the Grails conventions: each
applies its generic counterpart (the Grails aggregate plugin also applies the Grails per-project plugin) and contributes
what [The Grails conventions](#the-grails-conventions) describes. A project with the Grails aggregate plugin is an
aggregator like one with the generic aggregate plugin, and the two can be mixed in one build. A Grails project selects
without the Grails plugins too, more coarsely: a change to a view, a message bundle or the configuration is a change to
a main resource, which runs everything, and an asset is a file no rule maps.

One group or several
--------------------

Which projects of a build are related is something only the build's authors know. Test selection supports both
answers:

- **Related projects** share one index and one selection: a change to a library selects the tests of the applications
  that use it. Apply the aggregate plugin to the root project only; the whole build is one group.
- **Unrelated projects** each have their own index and their own selection: a change in one of them never selects, or
  forces, the tests of another. Apply the aggregate plugin to the project that aggregates each group, and leave it off
  the root project, or keep it there for the projects that belong to no other group.

A project with the aggregate plugin is an **aggregator**; the projects that name it are its **group**. A project names
its aggregator with `testSelection.aggregator`, a project path. By default it is the nearest project at or above the
project (itself, its parent, ... the root project) that applies the aggregate plugin, or the root project when none
does. So:

- the aggregate plugin on the root project only makes the whole build one group;
- the aggregate plugin on a project below the root makes that project and the projects under it a group of their own,
  which drops out of the group above;
- in a flat build, where every project is a child of the root, siblings form a group with the property:

```groovy
// build.gradle of :web, the aggregator
plugins {
    id 'org.apache.grails.gradle.test-selection-aggregate'
}

// build.gradle of :core, which belongs to the group of :web
plugins {
    id 'org.apache.grails.gradle.test-selection'
}
testSelection {
    aggregator = ':web'
}
```

The order of the plugins in a `plugins {}` block does not matter: the default is looked up when it is used.

Each aggregator writes its own files to its own `build` directory: `testIndex` folds only its group's recordings,
`testSelectionShadowReport` only its group's shadow results, and `selectTests` selects for its group with its own index.
With several groups, let every project find its own group's files:

```bash
./gradlew test integrationTest -Pgrails.test.index          # each group's testIndex writes <aggregator>/build/test-index.json
./gradlew selectTests -Pgrails.test.base=origin/main         # each group selects with its own index
./gradlew test integrationTest -Pgrails.test.selection      # no value: each project applies its own aggregator's selection
```

`-Pgrails.test.index.file=<file>` and `-Pgrails.test.selection=<file>` still name one file for every project. A test
task that file's selection does not cover runs every test class:
`Test selection: :admin:test runs every test class (the task is outside the selection, which was made for the group of :web)`.

What a group's selection does with the change of the whole checkout:

- A changed file belongs to the project with the most deeply nested directory that holds it. When that project names
  another aggregator, the file is **outside the group**: it is left out before any rule runs, and listed in the
  selection (`outsideGroupFiles`, and a line of the Markdown summary). A project nested in a member's directory may be
  of another group; a member nested in another group's project directory is a member.
- When every relevant change is outside the group, nothing of the group is selected; the reason says so.
- Every other file goes through the rules as in a build with one group: the files of the group's projects, of projects
  that do not apply the plugin or are in no group (which the group's layout does not know, so they are unmapped and
  select everything by default), and every file of the root project's own directory, so `gradle/**`, the root build
  scripts and `settings.gradle` still run every test of every group.
- A build script inside another group's project, `tools/build.gradle` say, is outside too: it is that group's
  business, also when it configures projects of this group from there.

Tasks
-----

| Task | Project | What it does |
|---|---|---|
| `testIndex` | aggregator | Folds `build/test-index/<task>/<test class>.exec` of every project of its group into `build/test-index.json`, with the commit of the checkout (`git rev-parse HEAD`), and files each class under the source file its class file names (see [Matching a file to its classes](#matching-a-file-to-its-classes)), and reads the build's own class files for the classes whose use coverage cannot record (see [Classes coverage cannot record](#classes-coverage-cannot-record)). In an indexing run every test task of the group is finalized by it, so it also runs after failing tests. Fails when nothing was recorded. |
| `selectTests` | aggregator | Writes `build/test-selection.json`, its Markdown summary `build/test-selection.md`, and the group's layout `build/test-selection-layout.json`. Logs the summary. Never fails the build over the selection: whatever goes wrong, it selects everything and says why. |
| `testSelectionShadowReport` | aggregator | Writes `build/test-selection-shadow.json` and `.md` from what the test tasks of its group recorded in shadow mode. In shadow mode every test task of the group is finalized by it. |
| `testSelectionLayout` | each | Writes the project's source and test directories, and its group, to `build/test-selection/project-layout.json` for `selectTests`. |

`selectTests`, `testIndex` and `testSelectionShadowReport` are untracked: they always run. A test task is finalized
only by the tasks of its own aggregator, and only when that project applies an aggregate plugin.

Properties
----------

`grails.test.index` is read by every project directly; each of the others sets the convention of the matching
extension setting in every project. All of them apply build-wide. Paths are relative to the root directory of the
build; absolute paths work too.

| Property | Effect |
|---|---|
| `-Pgrails.test.index` | Indexing run. Present, and not `false`, to enable. |
| `-Pgrails.test.index.file=<file>` | The test index `selectTests` uses: a file, or a directory whose index files (`*.json`) are the shards of one indexing run, which are merged (see [Indexes built in shards](#indexes-built-in-shards)). Without it, with no value or with `true`: `build/test-index.json` of the aggregator. With `false`: none. Without an index, or when the file does not exist, everything is selected. |
| `-Pgrails.test.base=<ref>` | The ref a change is compared with. Default: the target of `origin/HEAD`, else `origin/main`. |
| `-Pgrails.test.branch=<name>` | The name of the branch being built, for `alwaysFullBranches`. Default: the checkout's current branch (none for a detached HEAD). A `refs/heads/` prefix is removed. |
| `-Pgrails.test.changedFiles=<file>` | A list of changed files that replaces git; see [Without git](#without-git). |
| `-Pgrails.test.selection=<file>` | The selection the test tasks apply. With no value, or with `true`: `build/test-selection.json` of each project's own aggregator, which is what a build with several groups needs. Without it, or with `false`: none. |
| `-Pgrails.test.selection.units=false` | Unit test tasks are left out of the selection and run whole. |
| `-Pgrails.test.selection.shadow` | Shadow mode: with `-Pgrails.test.selection`, every test runs and the selection is only recorded. Present, and not `false`, to enable. |
| `-Pgrails.test.githubActions=false` | Nothing is written to the GitHub Actions job summary and step outputs, for a tool that runs `selectTests` or `testSelectionShadowReport` more than once in a job. |

The testSelection extension
---------------------------

The selection policy (the frameworks' `conventions` included) and the `onSelection`, `onIndex` and `onShadowReport`
hooks are read from the **aggregator's** extension (the root project's in a build that is one group). Membership,
recording and applying (`aggregator`, `includes`, `recorder`, `selectionFile`, `shadow`), the `onTestTask` hooks and
the `layoutContribution { }` actions are read from **each project's** own extension; set them in a `subprojects` block
or a convention plugin to apply them everywhere.

```groovy
testSelection {
    // policy, read from the aggregator
    baseRef = 'origin/main'
    candidateBaseRefs = ['refs/remotes/origin/release']
    alwaysFullBranches = ['release/**']
    ignorablePaths = ['etc/**']
    fullRunPaths = ['test-support/**']
    defaultsOff = ['test-resource-directories']
    advisoryTaskNames = ['nightlyTest']
    unmappedFiles = REPORT

    // recording, read from each project
    includes = ['com.example.*']
}
```

| Setting | Default | Read from | Meaning |
|---|---|---|---|
| `indexFile` | `-Pgrails.test.index.file`, else `build/test-index.json` of the aggregator | aggregator | The test index `selectTests` selects with, or a directory of the indexes of the shards of one indexing run. |
| `baseRef` | `-Pgrails.test.base`, else the target of `origin/HEAD`, else `origin/main` | aggregator | The ref a change is compared with. |
| `candidateBaseRefs` | `[]` | aggregator | `git for-each-ref` patterns of further refs a branch may have been cut from, such as `refs/remotes/origin/release`. See [Finding the base](#finding-the-base). |
| `branch` | `-Pgrails.test.branch`, else the current branch | aggregator | The branch being built. |
| `alwaysFullBranches` | `[]` | aggregator | Branch name patterns (as for paths, so `release/*` or `release/**`) that always select everything. |
| `changedFiles` | `-Pgrails.test.changedFiles` | aggregator | A list of changes that replaces git. |
| `ignorablePaths` | `[]` | aggregator | Path patterns added after the default ignorable paths and the conventions' ones; a `!` pattern takes a path out of those again. |
| `fullRunPaths` | `[]` | aggregator | Path patterns added after the default full-run paths and the conventions' ones; a `!` pattern takes a path out of those again. |
| `defaultsOff` | `[]` | aggregator | The names of the defaults the build turns off; see [Turning the defaults off](#turning-the-defaults-off). A name that is no default fails the build. |
| `conventions` | `[]`; the Grails plugins add the Grails conventions | aggregator | What the frameworks the build uses contribute to a selection; see [Adding a framework's conventions](#adding-a-frameworks-conventions). Setting it replaces them as a whole: `conventions = []` drops them. |
| `selectUnitTests` | `true`, or `-Pgrails.test.selection.units=false` | aggregator | Whether unit test tasks are narrowed too. |
| `unitTaskNames` | `['test']` | aggregator | The names of the unit test tasks. |
| `browserTaskNames` | `[]` | aggregator | Names of test tasks whose tests drive a browser. |
| `detectBrowserTasks` | `true` | aggregator | Also count the tasks the projects' layouts report as browser tasks (with the Grails plugins, the test tasks with a `grails-geb` dependency). |
| `advisoryTaskNames` | `[]` | aggregator | Names of test tasks that are never selected, only recommended. |
| `unindexedLimit` | `10` | aggregator | How many modified source files may have no class in the index before everything runs. The class each one's path names is listed in the selection (`unindexedClasses`). A file with a class whose use coverage cannot record does not count: it runs everything by itself. `Integer.MAX_VALUE` never runs everything for this reason. |
| `testClassSuffixes` | `['Spec', 'Test', 'Tests']` | aggregator | Simple-name suffixes of a runnable test class. |
| `nonRunnablePrefixes` | `['Abstract', 'Base']` | aggregator | Simple-name prefixes of a test base class. |
| `sourceExtensions` | `['groovy', 'java']` | aggregator | Extensions of the source files the rules match to the classes compiled from them. |
| `unmappedFiles` | `FULL_RUN` | aggregator | `FULL_RUN`: a file no rule maps selects everything. `REPORT`: the selection stays selective and lists the file for a later step. |
| `githubActions` | `true`, or `-Pgrails.test.githubActions=false` | aggregator | Write the job summary and step outputs when running in GitHub Actions. |
| `aggregator` | the nearest project at or above this one that applies an aggregate plugin, else the root project | each | The path of the aggregator of the project's group; see [One group or several](#one-group-or-several). A project whose aggregator applies no aggregate plugin is in no group. |
| `includes` | `[]`: derived, see below | each | JaCoCo include patterns of an indexing run: the classes whose execution the index records. `['*']` is every class. |
| `recorder` | `org.apache.grails.testing:grails-testing-support-test-index:<plugin version>` | each | The recorder put on the test runtime classpath of an indexing run; any dependency notation. |
| `selectionFile` | `-Pgrails.test.selection`, with no value `build/test-selection.json` of the project's aggregator | each | The selection the test tasks apply. |
| `shadow` | `false`, or `-Pgrails.test.selection.shadow` | each | Shadow mode. |

Besides the settings, the extension has the reporting hooks (see [Reporting hooks and CI integration](#reporting-hooks-and-ci-integration))
and `layoutContribution { ProjectLayoutCapture capture -> }`, which adds to the project's layout (see
[Adding a framework's conventions](#adding-a-frameworks-conventions)).

When `includes` is empty, the package roots of the project's source directories are used, cut to two segments:
`com/acme/store/Book.groovy` gives `com.acme.*`. A one-segment package gives itself (`app.*`), a class in the default
package its own name, and a project without sources every class. When a test task runs, the roots of the build's own
classes on its classpath are added, cut the same way: the class directories and jars below the build's root directory,
which are those of the projects the tests depend on. So a test of an application records the classes of a library of
the build whose packages share no root with the application's. Set `includes` when the tests execute classes of other
builds that should be indexed (framework classes, other organisations' packages), or to keep third-party classes that
share a root out.

Path patterns are Ant-style globs relative to the root directory: `*` within one path segment, `?` one character,
`**` any number of segments, `{a,b}` either alternative. A pattern without `**` or a directory matches files at the
root only (`*.gradle` is a root build script). Patterns apply in order and the last match decides; a pattern that
starts with `!` takes a path out again.

Turning the defaults off
------------------------

The plugins decide some things for a build without being asked: which files select nothing and which run everything,
and when a change runs everything because the index cannot speak for it. These defaults are there so that a selection
does not miss a failure, and they pay for it by running more than a change needs. A build that knows its own code
better turns a default off by its name in `defaultsOff` (read from the aggregator) and puts its own decision in its
place: its own `ignorablePaths` and `fullRunPaths`, its own rule (see
[Adding a framework's conventions](#adding-a-frameworks-conventions)), or a review step with `unmappedFiles = REPORT`.
A build that turns a default off owns that decision: the failures the default was there to catch are then the build's
to catch.

```groovy
testSelection {
    // grails-app/init is code that runs while the application starts: select the tests that start it, not every test
    defaultsOff = ['configuration-directories']
    fullRunPaths = ['!**/grails-app/init/**']
}
```

A change a default that is off would have decided for goes on to the next rule (see [The rules](#the-rules)), so the
build's own patterns and rules decide; a file no rule maps is unmapped, which runs everything unless `unmappedFiles =
REPORT`. Each default is turned off by itself, and `ignorablePaths` and `fullRunPaths` mean the same with a default on
or off: the build's own patterns, matched after the defaults'. A name that is no default fails the build, listing the
names there are. The last column is the kind of failure the default is there to catch, which the build's own decision
in its place has to catch instead; a file a default that is off leaves unmapped still runs everything while
`unmappedFiles` is `FULL_RUN`.

| Name | What it decides | With it off | What turning it off gives up |
|---|---|---|---|
| `ignorable-paths` | The default ignorable paths select nothing: `docs/**`, `.github/**`, `.idea/**`, `.vscode/**`, `**/*.{md,adoc,txt,png,jpg,jpeg,gif,svg,ico,pdf}`, and every file at the root but `*.gradle`, `*.kts`, `*.properties` and `*.groovy`. | They go through the other rules; most are unmapped. | Nothing a test can observe; the selection only runs more. |
| `full-run-paths` | Build logic runs everything: `**/*.gradle`, `**/*.gradle.kts`, `**/gradle.properties`, `gradle/**`, `buildSrc/**`, `build-logic/**`. | A build script is unmapped. | A change to the build that fails tests: a dependency version, a compiler option, a test task setting, a plugin. |
| `configuration-directories` | A file under a configuration directory of the layout runs everything (with the Grails plugins `grails-app/conf`, `grails-app/init` and `grails-app/migrations`). | The file goes on: a full-run pattern decides for it, a class under it is a production class, any other file is unmapped. | Configuration every test depends on, read while the application starts, so that coverage credits it to the first test class of each JVM only. |
| `resource-directories` | A file under a main resource directory runs everything, but one in the views, message bundle, assets or configuration directories inside it. | The file is unmapped. | A resource read at run time (a configuration file, a template, data), which coverage cannot attribute to a class. |
| `test-resource-directories` | A file under a resource directory of a test task runs everything. | The file is unmapped. | A fixture or a test configuration (`logback-test.xml`, `junit-platform.properties`, `SpockConfig.groovy`) that any test of the task may read. |
| `named-tests` | A changed production class also selects the tests named after it (`BookServiceSpec` and `BookServiceIntegrationSpec` for `BookService`), and with the Grails plugins a view those named after its controller. | Only the tests the index saw execute the class. | A test that depends on the class without executing it, such as one that mocks it. |
| `startup-classes` | A class only startup tests executed (the first test class of a test JVM, see [The recorder](#the-recorder)) selects every indexed test of the tasks they ran in. | It selects the startup tests that executed it. | A later test of the same JVM that depends on what the class did while the JVM started, such as the application context it built. |
| `unrecordable-classes` | A modified source file no recorded test reaches runs everything when it holds a class whose use coverage cannot record (see [Classes coverage cannot record](#classes-coverage-cannot-record)). | It counts towards `unindexedLimit` like any other file no test reaches. | A test that depends on an annotation's values or on a constant a compiler copied into its code. |
| `added-classes` | A change that adds production classes, but selects no test and recommends no advisory task, runs everything. | It selects nothing. | A class that takes effect by being there: found by classpath scanning, a service loader or a framework's naming convention, with no other file of the change referring to it. |
| `irrelevant-changes` | A change none of whose files is relevant, every file ignorable or no file at all, runs everything. | It selects nothing: "no relevant changes against the base, nothing selected". | A change the diff does not show: a base ref that is not the branch's base, or a checkout that does not have the change. |
| `index-ancestry` | An index whose commit is not an ancestor of the merge base with the base ref runs everything (see [Finding the base](#finding-the-base)). | The change is diffed from the index commit whatever the history of the two; an index commit the checkout does not have still runs everything ("selection failed: ..."). | What any index older than the checkout can miss (see "Index staleness" under [Known limitations](#known-limitations)), the more so the less history the index shares with the checkout, whose changes are all selected. |
| `changes-since-index` | The change is diffed from the index commit, so what the base branch changed between the index commit and the merge base is selected too. | The change is diffed from the merge base: the branch's own change. | A test that reaches the branch's change through code the base branch changed after the index was built, which the index does not know. |
| `grails-full-run-paths` | The Grails full-run paths run everything: `**/grails-app/conf/**`, `**/grails-app/init/**`, `**/grails-app/migrations/**` and `**/grails-app/**/*UrlMappings.groovy`. | The URL mappings are a production class; the other three are configuration directories of the layout too, which `configuration-directories` decides for. | The URL mappings, which are read once while the application starts and so are credited to the first test class of each JVM only. |
| `grails-added-interceptors` | An interceptor added under `grails-app` runs everything. | It is an added class like any other (`added-classes`). | A controller whose requests an added interceptor matches by convention, without any other file of the change referring to it. |
| `grails-views` | A view selects the tests of its controller; another file under the views directory the browser tests. | The file is unmapped. | What a page that renders the view shows. |
| `grails-browser-resources` | An asset or a message bundle selects the browser tests. | The file is unmapped. | What a page shows or runs in the browser. |
| `grails-templates` | A changed GSP template also changes the views, controllers and tag libraries that render it by its absolute path (see [The Grails conventions](#the-grails-conventions)). | The template selects what the view rule selects for its own directory. | A page of another controller that renders the template. |

The `grails-*` defaults are those of the Grails plugins; a framework's plugin names its own (see
[Adding a framework's conventions](#adding-a-frameworks-conventions)). Some defaults have a setting of their own:

- `unmappedFiles = REPORT`: a file no rule maps no longer runs everything, it is listed for a review step;
- `unindexedLimit`: how many modified classes may be missing from the index; `Integer.MAX_VALUE` never runs
  everything for this reason;
- `detectBrowserTasks = false`: the tasks the layouts report as browser tasks (with the Grails plugins, those with a
  `grails-geb` dependency) no longer count; `browserTaskNames` lists them instead;
- `includes`: an explicit list replaces the package roots derived from the sources and the classpath;
- `conventions`: setting it replaces the frameworks' conventions as a whole, and `conventions = []` drops them. The
  layout the framework's plugin contributes stays, so with the Grails plugins a view, an asset or a message bundle is
  then unmapped, and the configuration directories still run everything unless `configuration-directories` is off.
- `baseRef` and `changedFiles` decide where the change is measured from and what it is.

What cannot be turned off runs everything because there is nothing to select with: no index, an index file that does
not exist, an index that records no commit (with git), and a selection that fails. When a selection is applied, a test
task it does not cover, and one that filters its tests by name in its build script, run every test class: the
selection says nothing about the first, and could only widen the second. A changed test that selects itself, and a
changed class that selects the tests the index saw execute it, are what the index is for.

How a selection is made
-----------------------

### Finding the base

1. A branch matching `alwaysFullBranches` selects everything.
2. The cut is the merge base of `HEAD` with `baseRef`, or with a ref that `candidateBaseRefs` lists, whichever is
   fewest commits behind `HEAD`.
3. When the cut is the base ref's merge base, or the base ref is not in the checkout, the index must describe the
   code: when the index commit is not an ancestor of the merge base (of `HEAD`, without the base ref), everything runs
   ("index commit ... is not an ancestor of the merge base ...; rebuild the index or rebase"), unless `index-ancestry`
   is off (see [Turning the defaults off](#turning-the-defaults-off)).
4. Then the change is diffed from the **index commit**, not from the merge base: everything that changed since the
   index was built is selected, including what the base branch changed between the index commit and the merge base.
   The index cannot know what those commits changed about which tests reach which classes, so their changes are
   selected too, on purpose. With the index built from the merge base, that is the branch's own change; on the base
   branch itself (the merge base is `HEAD`), the change since the index. The older the index, the more is selected, and
   a full-run file the base branch changed after the index was built, such as a build script, runs everything in every
   change build until the next index is built. The reason says where the diff started: "diffed from the index commit
   ..., which is older than the merge base ...", "HEAD is on ..., diffed from the index commit", or "... is not in this
   checkout, diffed from the index commit". With `changes-since-index` off, the change is diffed from the merge base
   when the base ref is in the checkout: "diffed from the merge base ..., not from the index commit ...".
5. When the cut is a candidate ref's (a branch cut from a release branch, which never contains the index's commit),
   the change is diffed from that merge base, and the index selects without the ancestry check. On a tie, the base ref
   wins when the check passes there.
6. The changes are `git diff --name-status -M --relative <base>`, which includes uncommitted changes in the working
   tree, plus untracked files as additions. A rename is a deletion of the old path and an addition of the new one.
   Paths are relative to the build's root directory, also when it is below the root of the git repository.

### Matching a file to its classes

A source file is matched to the classes compiled from it as JaCoCo's reports match them: every class file names its
source file in its `SourceFile` attribute, and the source of a class is that file in the directory of the class's
package. In an indexing run each test task writes its classpath to its recording directory
(`build/test-index/<task>/classpath.txt`), and `testIndex` reads the class file of every class the task's tests
executed from it, the first on the classpath as in the test JVM, and files the class under its source file (the
index's `sources`). So `com/example/Tax.groovy` holds `com.example.Tax` and the `com.example.Rounding` the file also
declares, and `WriterFilteringMap.groovy` holds the `WriteFilteringMap` it declares.

A changed file's classes are the ones the index files under it, and the class its path names by the source-set
convention (`com/example/Tax.groovy` is `com.example.Tax`). The second is all there is to go on for a file none of
whose classes a test executed, for an added file, and for a class whose class file the indexing run did not find (one
generated at run time).

### Classes coverage cannot record

JaCoCo records a class only when code of it runs. Some classes can be used without running any, so no test is ever
recorded executing them although tests depend on them:

- **A class with no code**: no method with a body and no initializer, unless a class nested in it has code. An
  annotation is one: a class that reads it at run time gets its default values without running any of its code. So is
  an interface with only abstract methods and constants. An interface with a default or static method, or with a field
  its initializer sets, has code, and so has a Groovy trait, whose code is in a helper class nested in it.
- **A class that declares a constant**: a static field that is not private and has a constant value in its class file
  (the `ConstantValue` attribute). javac copies such a value into every class that uses it, so the declaring class is
  not even loaded for it, and reading the field of a Java class whose fields are all constants runs none of its code,
  whoever reads it. javac gives the attribute to a `static final` primitive or `String` field set to a constant
  expression; groovyc gives it to a `static final` primitive field only, and a Groovy class is recorded when Groovy
  code reads its constants (groovyc copies none, and the class's static initializer runs), but not when javac copies
  them into a Java class. A private constant is left out: only its own class can read it. So is a Groovy property,
  which is a private field read through a getter.

In an indexing run `testIndex` reads every class file the build itself produced that is on the classpath of an indexed
test task, in a directory or a jar below the build's root directory, and lists those classes that no test executed
under their source files (the index's `unrecordable`). A modified source file that no recorded test reaches and that
holds such a class runs everything: "coverage cannot record what depends on these files: their classes have no code,
or declare constants that compilers copy into the classes that use them: ...". A modified file whose classes have code
that no test ran is different: a full run does not run that code either, so no test can fail for it, and the file
counts towards `unindexedLimit` as before.

### Without git

With `-Pgrails.test.changedFiles=<file>` (or `testSelection.changedFiles`), git is not used at all: the listed changes
are selected against the index as they are, and the index commit is not checked. One change per line: a line of
`git diff --name-status` (status, tab, path) or a bare path, which counts as modified. Blank lines and lines starting
with `#` are skipped. A list that does not exist selects everything.

### The rules

The changes are those of the whole checkout. In a build with several groups, the changes of the projects of other
groups are left out before any rule runs and listed as outside the group; see
[One group or several](#one-group-or-several).

The `conventions` first widen the change: a framework adds the files whose behaviour a changed file changes in a way
coverage cannot see, each as a change of its own with the changed file as the reason (with the Grails plugins, the
views that render a changed template; see [The Grails conventions](#the-grails-conventions)).

Then each changed file goes through these rules, and the first that applies decides:

1. **Ignorable** files select nothing: the conventions' ignorable paths, then the defaults (`docs/**`, `.github/**`,
   `.idea/**`, `.vscode/**`, `**/*.{md,adoc,txt,png,jpg,jpeg,gif,svg,ico,pdf}`, and every file at the root but
   `*.gradle`, `*.kts`, `*.properties` and `*.groovy`; `ignorable-paths`), then `ignorablePaths`. Ignorable paths are
   checked first, so a Markdown file in a configuration directory is ignored.
2. **Full-run** files select everything: the conventions' full-run paths, then the defaults (`**/*.gradle`,
   `**/*.gradle.kts`, `**/gradle.properties`, `gradle/**`, `buildSrc/**`, `build-logic/**`; `full-run-paths`), then
   `fullRunPaths`. And, from the layout, any file under a project's configuration directories
   (`configuration-directories`), its main resource directories other than the views, message bundle, assets and
   configuration directories inside them (`resource-directories`), or a test task's resource directories
   (`test-resource-directories`), whatever the patterns say. The reason is "build, configuration or resources changed:
   ...".
3. **A test source** (under a test task's source directory), for each of its classes: a test the index ran selects
   itself in every task that runs that directory, so a unit and an integration test of the same name are told apart.
   Test support the index saw tests execute (a helper, an abstract base) selects those tests. When the index knows none
   of its classes, the class its path names selects itself by name when the file was added or the class looks like a
   test (a `testClassSuffixes` suffix and no `nonRunnablePrefixes` prefix), and the file is otherwise unmapped. A
   deleted test source selects nothing.
4. **The rules of the `conventions`**, in the order of the conventions (with the Grails plugins: an interceptor added
   under `grails-app`, a view, an asset or a message bundle).
5. **A production source** (any main source directory), for each of its classes, selects every test that executed the
   class and every test named after it (`BookServiceSpec` and `BookServiceIntegrationSpec` are named after
   `BookService`). When every test that executed a class was a startup test, the first test class of a test JVM (see
   [The recorder](#the-recorder)), the class is code that runs while a JVM starts, which every later test of the JVM
   depends on without executing it: it selects every indexed test of the tasks those tests ran in ("only startup
   executes ..."; `startup-classes`). A deleted file selects the tests that executed its classes. A modified file none
   of whose classes a test executed runs everything when one of its classes is one whose use coverage cannot record
   (see [Classes coverage cannot record](#classes-coverage-cannot-record); `unrecordable-classes`); otherwise its code
   ran in no test, it counts towards `unindexedLimit`, and the class its path names is listed in `unindexedClasses`. An
   added file selects the tests named after the class its path names: it takes effect through a class that references
   it, which is part of the change too. The tests named after a class are `named-tests`.
6. **Anything else is unmapped**: with `unmappedFiles = FULL_RUN` it selects everything, with `REPORT` it is listed in
   the selection for a later step.

A change that adds a production class, but selects no test and recommends no advisory task, runs everything rather
than skipping every task: "the change adds classes no test is known to reach, and selects no test: ..."
(`added-classes`).

The names in parentheses are the defaults a build can turn off; see
[Turning the defaults off](#turning-the-defaults-off).

"The project's browser tests", which a framework's rules select for files only a browser sees, are the indexed tests
of the project's browser tasks. A project with no browser tests of its own (a plugin, a shared module) selects every
browser test of the group, since its views and assets show in every application that uses it. With no browser test at
all, nothing can observe the change and the file is unmapped.

Unit test tasks (`unitTaskNames`) are narrowed like the others unless `selectUnitTests` is off; then they never appear
in a selection and run whole.

The Grails conventions
----------------------

The Grails plugins add these conventions to the generic ones. The per-project plugin contributes the layout and the
browser tasks of its project; the conventions of a selection are those of the aggregator, so they take effect when the
aggregator applies the Grails aggregate plugin.

**Layout.** A project with a `grails-app` directory gets the conventional Grails directories: the views
`grails-app/views`; the assets `grails-app/assets` and `src/main/webapp`; the message bundles `grails-app/i18n`; and the
configuration `grails-app/conf`, `grails-app/init` and `grails-app/migrations`. The artefact directories
(`grails-app/controllers`, `grails-app/services`, ...) are main source directories already, as the Grails Gradle plugin
sets them.

**Browser tasks.** A test task whose source set's runtime classpath declares a dependency whose name starts with
`grails-geb` is a browser task (read as declared, nothing is resolved). With `detectBrowserTasks`, the tasks are
matched by task name across the group: when `:app:integrationTest` declares `grails-geb`, every project's
`integrationTest` counts as a browser task.

**Full-run paths** (`grails-full-run-paths`). `**/grails-app/conf/**`, `**/grails-app/init/**`,
`**/grails-app/migrations/**`, and the URL mappings, `**/grails-app/**/*UrlMappings.groovy`: the mappings are
evaluated once, while the application starts, so coverage credits them to the first test class of each JVM only, while
every later test depends on them. These come from the conventions, not from `fullRunPaths`, so setting `fullRunPaths`
keeps them. A `!` pattern in `fullRunPaths` takes the URL mappings out; `grails-app/conf`, `grails-app/init` and
`grails-app/migrations` are configuration directories of the layout too, which run everything whatever the patterns
say, so a `!` pattern takes a file of them out only with `configuration-directories` off.

Each of the Grails conventions is a default of its own, turned off by the name in parentheses (see
[Turning the defaults off](#turning-the-defaults-off)); `conventions = []` in the aggregator drops them all.

**Rules**, tried after the test-source rule and before the production-class rule:

1. **An interceptor added under `grails-app`** (`grails-added-interceptors`; a class named `*Interceptor` in a source
   directory below a `grails-app` directory) runs everything: Grails applies an interceptor to the requests it matches
   by convention, so it changes what existing controllers do without any other file of the change referring to it. The
   reason is "an added interceptor matches requests by convention, without any other file changing: ...". An
   interceptor renamed or moved there counts as added. Any other added artefact (a controller, a service, a tag library,
   a domain class) only takes effect through code that uses it, so it is left to the production-class rule like a class
   added anywhere else, as is a modified or deleted interceptor.
2. **A view** (`grails-views`) under `grails-app/views/<controller>/` (`.gsp`, `.gson`, `.gml`) selects the tests
   that executed `<Controller>Controller` and the tests named after it. Layouts, shared directories (`views/layouts`, a
   directory starting with `_`), views at the top of the views directory, other files there, and views of a controller
   the index does not know select the project's browser tests.
3. **An asset or a message bundle** (`grails-browser-resources`; `grails-app/assets`, `src/main/webapp`,
   `grails-app/i18n`) selects the project's browser tests.

**Templates** (`grails-templates`). A changed GSP template is followed to the views, controllers and tag libraries,
in every project of the group, that render it by its absolute path (`template="/book/summary"`,
`render(template: '/book/summary')`), transitively; each of those is added as a change of its own, with the template as
the reason. A relative reference stays in its own views directory, which the view rule already covers; a reference
built at runtime cannot be followed.

The view rule maps `views/<controller>/` to `<Controller>Controller` by name; a view rendered by another controller,
or a template referenced by a path built at runtime, is only found through coverage of the browser tests.

Adding a framework's conventions
--------------------------------

A plugin for another framework applies the generic per-project plugin and adds its conventions through the two
extension points of the `testSelection` extension, as the Grails plugins do. The types are in the plugin's jar:
`org.apache.grails.gradle.testselection.selection` (pure, no Gradle API), `.layout` and `.plugin`.

**`conventions`**, a list of `SelectionConventions`, read from the aggregator. A subclass overrides what its framework
needs; every method contributes nothing by default:

- `getIgnorablePaths()` and `getFullRunPaths()`: path patterns, matched after the defaults and before the build's own
  `ignorablePaths` and `fullRunPaths`, so that the build can take a convention's pattern out with `!`;
- `getRules()`: `SelectionRule`s, tried after the ignorable, full-run and test-source rules and before the
  production-class rule;
- `expandChanges(rootDir, layout, changes)`: returns the changes with the files a change also affects added, before
  any rule runs; an added change carries the file it came from in `via`;
- `getName()`: the name a build turns the conventions off with in `defaultsOff` (see
  [Turning the defaults off](#turning-the-defaults-off)); without one, only replacing `conventions` drops them;
- `getParts()`: conventions of their own, each with a name, for a framework whose contributions a build should be able
  to turn off one by one, as the Grails conventions are. The selection uses the parts that are on in place of the
  conventions' own hooks, which default to those of the parts together.

A `SelectionRule` decides for one changed file, `boolean apply(ChangedFile change, SelectionContext context)`, and
returns false to leave it to the next rule. The context has the `index`, the group's `layout` (`layout.find(path,
DirKind.VIEWS)` matches a file to a directory of a kind), the `settings` and the `selection`, and records the decision:
`select(test, why)` in every task the index ran the test in, `select(test, taskPath, why)`, `classesOf(match)` (the
classes compiled from the matched source file, see [Matching a file to its classes](#matching-a-file-to-its-classes)),
`testsNamedAfter(className)`, `selectBrowserTests(project, path, why)`, `unmapped(path)`, and
`runEverything(path, why)`, which makes the selection run everything with the reason `<why>: <paths>`. The settings are an input of `selectTests` and are stored in the
configuration cache, so conventions and rules must be serializable and should hold no state.

**`layoutContribution { ProjectLayoutCapture capture -> }`**, run for each project that applies the plugin, while the
task graph is built. The capture has the `project`, its `layout` as the generic plugin read it, its `testTasks` and
`sourceSetOf(test)`. The action adds directories of the kinds the generic layout leaves empty, relative to the project
directory (`capture.layout.addDirs(DirKind.VIEWS, 'templates')`; the kinds are `VIEWS`, `ASSETS`, `I18N`, `CONFIG`,
and `SOURCE` and `RESOURCE` for directories outside the source sets), and reports browser tasks
(`capture.browserTask(test)`).

For example, a framework whose templates live in `templates/` and whose routes are read once at startup:

```groovy
class TemplatesConventions extends SelectionConventions {

    @Override
    List<String> getFullRunPaths() {
        ['**/src/main/resources/routes.conf']
    }

    @Override
    List<SelectionRule> getRules() {
        [new TemplateRule()] as List<SelectionRule>
    }
}

class TemplateRule implements SelectionRule {

    @Override
    boolean apply(ChangedFile change, SelectionContext context) {
        DirMatch match = context.layout.find(change.path, DirKind.VIEWS)
        if (match == null) {
            return false
        }
        context.selectBrowserTests(match.project, change.path, "template ${change.path}".toString())
        true
    }
}

class TemplatesTestSelectionPlugin implements Plugin<Project> {

    @Override
    void apply(Project project) {
        project.pluginManager.apply('org.apache.grails.gradle.test-selection')
        TestSelectionExtension testSelection = project.extensions.getByType(TestSelectionExtension)
        testSelection.conventions.add(new TemplatesConventions())
        testSelection.layoutContribution { ProjectLayoutCapture capture ->
            if (new File(capture.project.projectDir, 'templates').directory) {
                capture.layout.addDirs(DirKind.VIEWS, 'templates')
            }
            capture.testTasks.findAll { Test test -> test.name == 'uiTest' }.each { Test test -> capture.browserTask(test) }
        }
    }
}
```

A build script can add a layout contribution itself, with a closure in a project's `testSelection` block. Conventions
belong in a plugin, or in `buildSrc` or an included build, whose classes are on the build's classpath when a stored
`selectTests` is restored from the configuration cache.

When everything runs
--------------------

`selectTests` writes `"mode": "full"` and the reason when:

- the branch matches `alwaysFullBranches`;
- no index is given, the index file does not exist, or (with git) the index records no commit;
- the index commit is not an ancestor of the merge base (or of `HEAD` when the base ref is not in the checkout);
- every change is ignorable, including an empty change: "no relevant changes against the base, running everything";
- any change is a full-run file, a default one, one of the conventions' (with the Grails plugins the configuration and
  the URL mappings) or one of `fullRunPaths`: "build, configuration or resources changed: ...";
- a rule of the conventions makes everything run: with the Grails plugins, an interceptor added under `grails-app`;
- a modified source file that no recorded test reaches holds a class whose use coverage cannot record: "coverage
  cannot record what depends on these files: ...";
- more modified classes than `unindexedLimit` are missing from the index;
- a change is unmapped and `unmappedFiles` is `FULL_RUN`;
- the change adds a production class but selects no test and recommends no advisory task: "the change adds classes no
  test is known to reach, and selects no test: ...";
- anything fails while selecting (no git, an unreadable index or layout, a missing list of changes):
  "selection failed: ...". The build does not fail.

All but the missing index, the index without a commit and a failure have a setting or a default a build can turn off;
see [Turning the defaults off](#turning-the-defaults-off).

With several groups these are decided per group: the first three before the changes are known, so a group without an
index runs everything whatever changed; the others with the group's own changes. When the only relevant changes are in
other groups' projects, the selection is selective and selects nothing of the group: "no change in the projects of this
group; ...".

When applying a selection, a test task also runs whole when the selection file does not exist or cannot be read (with
a warning), when the selection does not cover the task (a task of another group), when the selection leaves unit tests
whole, and when the task already filters its tests by name in its build script, which a selection could only widen.

Applying a selection
--------------------

The selection is read while the build is configured, so it must exist before the Gradle invocation that applies it:
select and run in separate invocations. With the configuration cache, a changed selection file invalidates the cache
entry.

A selection records the test tasks it covers (`scope`): the test tasks of its group's projects. A task outside it,
such as a task of another group given one file with `-Pgrails.test.selection=<file>`, runs every test class instead of
being skipped. With `-Pgrails.test.selection` and no value, each project applies its own aggregator's selection.

For every test task, the plugin decides one outcome and logs it, in a stable form a CI log parser may rely on:

```
Test selection: :app:test narrowed to 3 selected test classes
Test selection: :app:test has no selected test classes, skipping
Test selection: :app:test runs every test class (<reason>)
Test selection: :tools:test runs every test class (the task is outside the selection, which was made for the group of :app)
Test selection: :app:test runs every test class in shadow mode; the selection would run 3
Test selection: :app:test drops 2 selected test classes with no source on this branch: a.BSpec, a.CSpec
```

A narrowed task runs its selected outermost test classes (with their nested classes) through
`filter.includeTestsMatching`, and does not fail when a pattern matches nothing. A selected test whose source file is
no longer in the task's source directories is dropped, so a test deleted on the branch does not leave a task that
runs nothing. A task with nothing selected is skipped. The line is logged, and the `onTestTask` hooks run, also when
the task is up to date or the configuration cache is reused.

Browser tasks and advisory tasks
--------------------------------

**Browser tasks** drive a browser, so their tests observe views, assets and message bundles that coverage cannot
attribute to a class. They are the tasks named in `browserTaskNames` plus, with `detectBrowserTasks`, every task the
projects' layouts report as a browser task (a layout contribution reports them; with the Grails plugins, every test task
whose source set's runtime classpath declares a dependency whose name starts with `grails-geb`). Both are matched by
task name across the group: when `:app:integrationTest` is reported, every project's `integrationTest` counts as a
browser task. Only a framework's rules select browser tests; the generic rules do not.

**Advisory tasks** (`advisoryTaskNames`) are never selected. A slow suite you only run on demand or on a schedule is a
good candidate. A change that reaches one of their tests only recommends the task, with the reasons, under
`advisoryTasks` in the selection; every full run recommends every advisory task. In GitHub Actions the recommended task
paths are the `advisory` step output.

Shadow mode
-----------

Before letting selections narrow a build, measure what they would miss. In shadow mode every test still runs, and
each test task records which test classes ran, which failed, and which the selection would have run:

```bash
./gradlew selectTests -Pgrails.test.index.file=build/test-index.json -Pgrails.test.base=origin/main
./gradlew test integrationTest -Pgrails.test.selection=build/test-selection.json -Pgrails.test.selection.shadow
```

Each task writes `build/test-selection-shadow/<task>.json`, and the aggregator's `testSelectionShadowReport` (which
finalizes the test tasks of its group, so it runs after failures too) writes `build/test-selection-shadow.json` and
`.md`:

```
# Test selection shadow report

- Test classes run: 8 in 2 tasks, 41.2 s
- Outside the selection: 6 (75.0% would not have run), 29.6 s (71.8% of the time)
- The selection would have run: 2, 11.6 s
- Escapes, failed outside the selection: 1, 0.8 s
- Failed inside the selection: 0

Times are the test classes' own, in the test JVMs: without Gradle, compilation or the start of a JVM, and added up over parallel forks.

## Escapes

- :app:test com.example.PricingServiceSpec (0.8 s)

## Tasks

| Task | Narrowed | Ran | Would run | Outside | Escapes | Time | Would run, time |
|---|---|---|---|---|---|---|---|
| :app:integrationTest | yes | 3 | 1 | 2 | 0 | 36.9 s | 10.4 s |
| :app:test | yes | 5 | 1 | 4 | 1 | 4.3 s | 1.2 s |
```

- **Outside the selection**: test classes that ran but would not have run. Their share, of the classes and of their
  time, is the saving.
- **Escapes**: test classes outside the selection that failed, failures the selection would have hidden. Each one
  points at a rule that is missing or a dependency coverage cannot see; the changed files of that build are the input
  for a new full-run pattern or another fix.
- **Failed inside the selection**: failures the selection would have caught too.
- **Narrowed** `no`: the selection would have run the whole task anyway (a full selection, or unit tests left whole).

A test class counts as failed when one of its tests fails or the class fails as a whole. Nested classes count as
their outermost class. A test class's time is that of its run in the test JVM, from its start to its end, its setup
and nested classes included; Gradle, compilation and the start of the JVM are not in it, and the times of parallel
forks add up, so the total is not the build's wall-clock time. The JSON keys are `version` (1), `executed`, `outside`,
`escapes`, `failedInside`, `executedMillis`, `wouldRunMillis`, `outsideMillis`, `escapesMillis` and `tasks`, each task
with `taskPath`, `narrowed`, `selected`, `executed`, `failed`, `outside`, `escapes` and `durations` (test class to
milliseconds; a result written before it existed has none, and its classes count as no time).

Reporting hooks and CI integration
----------------------------------

The hooks run inside the task that produced the result, the moment it is known, also when the configuration cache is
reused. Each gets a copy it cannot change the result through, and a hook that throws is logged as a warning; reporting
never fails the build.

| Hook | Runs with | Read from |
|---|---|---|
| `onSelection { TestSelection selection -> }` | the selection, after `selectTests` wrote it | aggregator |
| `onIndex { TestIndex index -> }` | the index, after `testIndex` wrote it | aggregator |
| `onTestTask { TestTaskSelection task -> }` | what the selection does to a test task (`taskPath`, `outcome`: `NARROWED`, `SKIPPED`, `FULL` or `SHADOW`, `tests`, `dropped`, `reason`, `describe()`) | the task's project |
| `onShadowReport { ShadowReport report -> }` | the shadow report (`executedCount()`, `outsideCount()`, `escapeCount()`, `caughtCount()`, `savings()`, `escapes()`, and the times in milliseconds `executedMillis()`, `wouldRunMillis()`, `outsideMillis()`, `escapesMillis()`, `timeSavings()`) | aggregator |

A hook is serialized into the configuration cache, so it must not call methods or read properties of the build script
around it; define what it needs inside it. For example, TeamCity service messages:

```groovy
testSelection {
    onSelection { selection ->
        Closure<String> escape = { String s -> s.replace('|', '||').replace("'", "|'").replace('[', '|[').replace(']', '|]').replace('\n', '|n') }
        println "##teamcity[setParameter name='test.selection.mode' value='${selection.mode}']"
        println "##teamcity[buildStatisticValue key='testSelectionTestClasses' value='${selection.selective ? selection.selectedCount() : -1}']"
        println "##teamcity[message text='${escape("Test selection: ${selection.mode} - ${selection.reason}")}']"
    }
    onIndex { index ->
        println "##teamcity[buildStatisticValue key='testIndexTestClasses' value='${index.tests.size()}']"
        println "##teamcity[buildStatisticValue key='testIndexClasses' value='${index.classes.size()}']"
    }
}
subprojects {
    // the generic per-project plugin, which the Grails one applies too
    pluginManager.withPlugin('org.apache.grails.gradle.test-selection') {
        testSelection {
            onTestTask { task ->
                Closure<String> escape = { String s -> s.replace('|', '||').replace("'", "|'").replace('[', '|[').replace(']', '|]').replace('\n', '|n') }
                println "##teamcity[message text='${escape(task.describe())}']"
            }
        }
    }
}
```

**GitHub Actions** needs no hook. When the job provides them (`githubActions`, on by default; off with
`-Pgrails.test.githubActions=false`, for a tool that selects many times in one job), `selectTests` appends its Markdown
summary to the job summary (`GITHUB_STEP_SUMMARY`) and writes the step outputs (`GITHUB_OUTPUT`):

| Output | Value |
|---|---|
| `mode` | `full` or `selected` |
| `selected` | the number of selected test classes over every task (a class selected in two tasks counts twice), `-1` for a full run |
| `advisory` | the paths of the recommended advisory tasks, separated by spaces, empty when none is |

`testSelectionShadowReport` appends its Markdown to the job summary too.

Reviewing or rewriting a selection
----------------------------------

Because selecting and applying are separate Gradle invocations, a step in between can review the selection and change
it: a script, a person, or a tool that looks at the diff. Two settings make that useful:

- `unmappedFiles = REPORT` keeps a selection selective when a changed file matches no rule and lists the file in
  `unmappedFiles`, for the review step to decide on. A build that sets this and has no such step under-tests every
  change to an unmapped file.
- The files are stable formats with a `version` (1 for all of them); a version change marks an incompatible change,
  and keys may be added.

| File | Keys |
|---|---|
| `build/test-selection.json` | `version`, `mode` (`full`/`selected`), `reason`, `base`, `head`, `indexCommit`, `units`, `unitTaskNames`, `tasks` (task path to test classes), `selectedBy` (test class to reasons), `advisoryTasks` (task path to reasons), `unmappedFiles`, `aggregator` (the path of the project whose group it is for), `scope` (the test task paths it covers; a file without it covers every task), `outsideGroupFiles` (changed files left to other groups), `unindexedClasses` (modified classes no indexed test executes), `selectedCount` (written for readers, ignored when read) |
| `build/test-index.json` | `version`, `commit`, `built`, `tests` (test class to the task paths that ran it), `classes` (class to the test classes that executed it), `startupTests` (the test classes that were the first of a test JVM; an index without the key has none), `sources` (source file, relative to its source directory, to the classes of the index compiled from it; an index without the key has none), `unrecordable` (source file to the classes compiled from it whose use coverage cannot record and that no test executed; an index without the key has none, and a file of it counts towards `unindexedLimit`) |
| `build/test-selection-layout.json` | `version`, `projects` (those of the group), each with `path`, `dir`, `sourceDirs`, `resourceDirs`, `viewsDirs`, `assetsDirs`, `i18nDirs`, `configDirs` (the last four as the layout contributions filled them, empty without a framework's plugin), `testTasks` (`path`, `sourceDirs`, `resourceDirs`); every directory relative to the root directory |

A review step may add tests or run everything; removing tests is possible but defeats the point. For example with
`jq`:

```bash
# add a test the rules missed
jq '.tasks[":app:integrationTest"] += ["com.example.CheckoutSpec"]
    | .selectedBy["com.example.CheckoutSpec"] = ["review: the change reaches the checkout page"]' \
    build/test-selection.json > build/reviewed.json

# or run everything
jq '.mode = "full" | .reason = "review: the change reaches every page"' build/test-selection.json > build/reviewed.json

./gradlew test integrationTest -Pgrails.test.selection=build/reviewed.json
```

Code running on the plugin's classpath can do the same with `TestSelection.load(file)`, `select(taskPath, testClass,
reason)`, `full(reason)` and `toJson()`. Selecting a test in a task outside the `scope` adds the task to it; with `jq`,
add the task path to `.scope` as well, or the task runs every test class.

GitHub Actions
--------------

A sketch of one way to use it: an index job runs on every push to the base branch and stores the index in the Actions
cache, keyed by branch and commit; a pull request job restores the newest index of its base branch, selects, and runs
the selection. Adjust the test tasks, JDK and Gradle setup to the build.

```yaml
# .github/workflows/test-index.yml
name: Test index
on:
  push:
    branches: [ main ]
jobs:
  index:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7.0.1
      - uses: actions/setup-java@v6.1.0
        with:
          distribution: liberica
          java-version: 21
      - uses: gradle/actions/setup-gradle@3f5f9adaf7d9fecd50b5935e54106014257a94e6 # v6.4.0
      - name: Run every test and build the index
        run: ./gradlew test integrationTest -Pgrails.test.index --continue
      # an index of a run with failing tests still says which tests executed which classes
      - if: ${{ !cancelled() && hashFiles('build/test-index.json') != '' }}
        uses: actions/cache/save@v6.1.0
        with:
          path: build/test-index.json
          key: test-index-${{ github.ref_name }}-${{ github.sha }}
```

```yaml
# .github/workflows/pull-request.yml
name: Pull request tests
on:
  pull_request:
jobs:
  test:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7.0.1
        with:
          fetch-depth: 0 # the merge base and the index commit must be in the history
      - uses: actions/setup-java@v6.1.0
        with:
          distribution: liberica
          java-version: 21
      - uses: gradle/actions/setup-gradle@3f5f9adaf7d9fecd50b5935e54106014257a94e6 # v6.4.0
      - uses: actions/cache/restore@v6.1.0
        with:
          path: build/test-index.json
          key: test-index-${{ github.base_ref }}-${{ github.event.pull_request.base.sha }}
          restore-keys: test-index-${{ github.base_ref }}-
      - id: select
        name: Select tests
        run: >
          ./gradlew selectTests
          -Pgrails.test.index.file=build/test-index.json
          -Pgrails.test.base=origin/${{ github.base_ref }}
          -Pgrails.test.branch=${{ github.head_ref }}
      - name: Run the selected tests
        run: ./gradlew test integrationTest -Pgrails.test.selection=build/test-selection.json
```

How the pieces fit:

- The pull request checkout is GitHub's merge of the pull request into the current head of the base branch, so the
  merge base with `origin/<base>` is that head. Any index built from an earlier commit of the base branch is an
  ancestor of it and selects, diffed from the index commit (see [Finding the base](#finding-the-base)): the change is
  the pull request's own diff plus whatever the base branch changed since the index was built. Checking out the pull
  request's head commit instead makes the merge base the commit the branch was cut from, and an index built after it
  fails the ancestry check and runs everything until the branch is rebased.
- `restore-keys` picks the most recently saved index of the base branch when there is none for its exact head. With no
  index at all (a new branch, an evicted cache entry) the file does not exist and everything runs.
- Indexing on every push keeps the base branch's share of the change small. Until the index job of a push has saved
  its index, the pull requests select with the previous one, so a push that changes a build script or another full-run
  file runs everything in every pull request until its own index is saved.
- The selection's step outputs (`steps.select.outputs.mode`, `selected`, `advisory`) can gate later steps, such as
  running an advisory task when `advisory` is not empty.
- Alternatively, upload `build/test-index.json` as an artifact of the index workflow and download the latest one in
  the pull request job; the selection does not care where the file came from.

**Matrix builds** can share one selection: select once in a job of its own, upload `build/test-selection.json` as an
artifact, and pass it with `-Pgrails.test.selection` to every matrix job. Each job applies it to the tasks it runs, and
a task with nothing selected is skipped. The selection is not checked against git when it is applied, so every job
must check out the same commit.

### Indexes built in shards

A build that indexes its tests in several jobs, each running some of the test tasks, gets one index per job: each job's
`testIndex` folds what that job recorded. Keep each job's `build/test-index.json` under its own name in one directory,
and give `selectTests` the directory: it merges the index files in it (`*.json`) before it selects.

```yaml
      # index job, one per shard: matrix.tasks are the test tasks of the shard
      - run: ./gradlew ${{ matrix.tasks }} -Pgrails.test.index --continue
      - if: ${{ !cancelled() && hashFiles('build/test-index.json') != '' }}
        run: mv build/test-index.json build/test-index-${{ matrix.shard }}.json
      - if: ${{ !cancelled() && hashFiles('build/test-index-*.json') != '' }}
        uses: actions/upload-artifact@v7.0.1
        with:
          name: test-index-${{ matrix.shard }}
          path: build/test-index-${{ matrix.shard }}.json

      # selection job
      - uses: actions/download-artifact@v8.0.1
        with:
          pattern: test-index-*
          path: build/test-indexes
          merge-multiple: true
      - run: ./gradlew selectTests -Pgrails.test.index.file=build/test-indexes -Pgrails.test.base=origin/${{ github.base_ref }}
```

The merge keeps every test, class, startup test and source file of every shard, and drops from a shard's
`unrecordable` the classes another shard's tests executed, as `testIndex` does for its own tests. A merge of shards
that do not share a commit fails, and the selection runs everything ("selection failed: the test indexes to merge are
of different commits: ..."). Code on the plugin's classpath can merge index files itself with `TestIndex.merge`.

A shard cannot give its recordings (`build/test-index/<task>/`) to one `testIndex` in another job instead: `testIndex`
reads the class files the recordings name from the classpath of each test task, which are in the shard's build
directories.

**Several groups** keep one index and one selection per aggregator, in `<aggregator>/build`: cache or upload each
group's `test-index.json`, restore each to where its aggregator looks for it, run `selectTests` without
`-Pgrails.test.index.file`, and the tests with `-Pgrails.test.selection` and no value. Every `selectTests` appends its
summary to the job summary, but the step outputs are those of one selection; run each group's `selectTests`
(`./gradlew :tools:selectTests`) in a step of its own to use them.

The recorder
------------

The recorder is the second unpublished project, `grails-testing-support-test-index`
(`org.apache.grails.testing:grails-testing-support-test-index`). It is a JUnit Platform `TestExecutionListener` that
the launcher finds by itself once the jar is on the test runtime classpath. You do not add it to a build: in an
indexing run the per-project plugin applies the `jacoco` plugin, puts the recorder (`testSelection.recorder`) on the
classpath of every test task, and tells it where to write.

It does nothing unless the JaCoCo agent is loaded in the test JVM and the system property `grails.test.index.dir` names
a directory, so it is inert in every run that is not an indexing run. When an outermost test class starts, and again
when it finishes, the recorder reads the agent's execution data, resets it, and appends what it read to
`<directory>/<test class>.exec`:

- A nested class, such as a JUnit Jupiter `@Nested` class, is credited to its outermost test class.
- What ran between two test classes is credited to the one that starts. That is where Spock creates the shared
  instance and runs `@Shared` initializers.
- The first outermost test class to start in a JVM also gets an empty marker, `<directory>/<test class>.startup`:
  everything the JVM ran before it, and what it ran itself, such as the start of an application context the later test
  classes reuse, is credited to it alone. `testIndex` records the marked classes as the index's `startupTests`. Several
  JVMs of a task write to the same directory; a class that is first in more than one of them leaves one marker.
- Reading resets the agent, so every chunk is also appended to the test task's own JaCoCo file
  (`grails.test.index.passthrough`). A coverage report built from that file still sees everything the tests ran.
- If the agent is not loaded, or the files cannot be written, the recorder writes a warning to standard error and
  records nothing. The tests run normally.

| System property | Meaning |
|---|---|
| `grails.test.index.dir` | The directory to write one `<test class>.exec` file per outermost test class, and the `.startup` marker of the first, to. Unset or blank: the recorder is inactive. The plugin sets it to `build/test-index/<task>`, empties that directory before the task runs and writes the task's classpath there (`classpath.txt`). |
| `grails.test.index.passthrough` | A file every chunk is also appended to. The plugin sets it to the task's own JaCoCo file. |

Known limitations
-----------------

- **The first test class in each test JVM** is credited with everything that ran before it and with what it ran
  itself: test discovery and, for a Grails integration test, the application's startup, because the application
  context is created once and reused by the later test classes. The index records it as a startup test, and a changed
  class only startup tests executed selects every test of their tasks, since every later test of the JVM may depend on
  what it did at startup. That over-selects for a class whose only test happened to be the first test class of its
  JVM: a change to it runs its whole task. A class other tests execute too is selected as usual, which costs one extra
  test class per JVM for its startup part; what stays invisible is a test that depends on what such a class did at
  startup without executing the class itself. Configuration, and with the Grails plugins the URL mappings, run
  everything for that reason; add other files of that kind to `fullRunPaths`.
- **Heavily mocked unit tests** execute little production code, so the index can underestimate what they depend on.
  Spock creates a mock or stub of a class as a subclass in the class's package (`BookService$SpockMock$...`), which
  the index folds into the mocked class, so a test that stubs `BookService` is selected when `BookService` changes; it
  is not selected when a class the real `BookService` calls changes. If the escape rate of unit tests is too high, leave
  them whole with `-Pgrails.test.selection.units=false`.
- **Compile-time code is invisible to coverage**: AST transformations, Groovy extension modules applied at compile
  time, annotation processors, GSP and JSON view compilation, code generation. Their effect is compiled into other
  classes, so the tests that depend on it never execute the transformation itself, and a transformation's own tests
  that run it in the test JVM are the only ones the index knows. Add the sources of such code to `fullRunPaths`, as
  this repository does (see [In this repository](#in-this-repository)).
- **Code that runs in another process** is invisible too: a server started outside the test JVM, a Gradle TestKit
  build, a forked tool. Treat the files such tests depend on as full-run paths, or make the task advisory.
- **Files read at runtime** (resources outside the conventional directories, data files, scripts) are not attributed to
  tests unless a rule covers them; unmapped ones select everything by default.
- **Test classes running in parallel inside one JVM** (JUnit Jupiter or Spock parallel execution) cannot be told apart:
  each is credited with what the others ran at the same time, which selects more tests than needed. The plugin warns
  when a task enables it through a system property, `junit-platform.properties` or `SpockConfig.groovy`. Run test
  classes one after another in each JVM, and use parallel forks instead.
- **The `includes` heuristic** cuts package roots to two segments, of the project's sources and of the build's own
  classes a test task has on its classpath. When the tests execute classes of another build (framework classes,
  another organisation's packages) they are not indexed, so a change to them is "missing from the index"; when
  third-party classes share a root (`org.apache.*` for a build whose packages start with `org.apache.grails`), they are
  indexed needlessly, which slows the indexing run down. Set `includes` explicitly when either matters.
- **A project's own JaCoCo coverage** keeps working during an indexing run: the recorder drains the agent per test
  class and appends every chunk to the task's own JaCoCo file as well, so a report built from it is complete. During
  an indexing run, however, the agent uses the index's `includes`, which replace the project's own JaCoCo include
  patterns; build coverage reports from a normal run if they must use the project's own patterns.
- **Index staleness**: an index older than the merge base is diffed from its own commit, so everything the base branch
  changed since the index was built is selected with the change: tests added since are added test sources and select
  themselves, and a class changed since selects the tests that executed it then. A selection therefore grows with the
  age of the index, and a full-run file changed on the base branch after the index was built (a build script, say)
  runs everything in every change build until the next index is built. What the index says about a class is still as
  of its commit; only the number of modified classes missing from it (`unindexedLimit`) forces a full run.
- **Constants of a class tests execute**: a change to a file whose classes coverage cannot record runs everything
  only while no recorded test reaches the file (see [Classes coverage cannot record](#classes-coverage-cannot-record)).
  A class that tests do execute and that also declares constants selects the tests that executed it, not the tests of
  the classes its constants were copied into. Add such a file to `fullRunPaths` when tests depend on its values.
- **Class files the index does not read**: only the build's own classes on the classpath of an indexed test task are
  read for the classes coverage cannot record. An annotation or a constant in a project whose classes no indexed test
  task has on its classpath, or in another build, counts towards `unindexedLimit` like any other file no test reaches.
  What the index says about them is as of its commit.
- **An added source file** is matched only by the class its path names, because the index has not seen its classes:
  one it declares under another name selects no test named after it, and, with the Grails plugins, an interceptor added
  in a file not named after it is not recognised as one. A source file that is not in the directory of its package
  (Groovy allows it) is matched by that name too.
- **Grails conventions**: the view rule maps `views/<controller>/` to `<Controller>Controller` by name; a view rendered
  by another controller, or a template referenced by a path built at runtime, is only found through coverage of the
  browser tests.
- **Documentation-only changes** select everything (every change is ignorable, so nothing is "relevant"). The same
  rule makes an empty change set select everything. With `irrelevant-changes` off, both select nothing.
- **Runtime-generated classes** in the included packages, such as proxies a test framework creates, appear in the
  index under a name derived from theirs (`BookController_` for a `BookController_$$_jvst...` proxy). They never match
  a changed file and do no harm.
- **Group boundaries** are taken on trust: a change in another group's project never reaches this group's selection,
  so a group that does depend on it (a library of another group, a template another group's project provides, a
  `subprojects {}` block in another group's build script) is not tested for it. Put projects that depend on each other
  in one group.
- **The root project's own directory** belongs to every group: a change there (the root build scripts,
  `settings.gradle`, `gradle/**`) goes through every group's rules, and so do the root project's own sources; in a
  group the root project is not part of, they are unmapped and select everything by default.
- **A project in no group** (it names an aggregator that applies no aggregate plugin) is never indexed and
  never narrowed: its test tasks run whole, and a change to it is unmapped in every group, which selects everything by
  default.
- **An explicit index or selection file** (`-Pgrails.test.index.file=<file>`, `-Pgrails.test.selection=<file>`) is
  the same file for every project: with several groups, one group's index would select for the others. Use the forms
  without a value.
- **An aggregator that moves its build directory** may be read where it had it before: a project reads the default
  selection file from its aggregator's build directory as configured when the project itself is configured, so a
  sibling aggregator configured later (in a flat build) still has its default `build` directory then.

In this repository
------------------

The root build applies the Grails aggregate plugin (it is inert without the `-P` properties: no JaCoCo agent, no
recorder, and only the tasks and configurations listed above), so the whole build is one group with the Grails
conventions. `gradle/test-selection.settings.gradle`, which `settings.gradle` applies, adds the rest only when the
build is asked for an index or a selection: with `-Pgrails.test.index` or `-Pgrails.test.selection`, or when
`selectTests`, `testIndex` or `testSelectionShadowReport` is requested by its full name. Then every JVM project applies
the Grails per-project plugin (but `:grails-testing-support-test-index`, whose tests stand in for the JaCoCo agent),
records with the `:grails-testing-support-test-index` project, whose published coordinates do not resolve here, and
indexes the same packages in every project's tests: `grails.*`, `org.grails.*` and `org.apache.grails.*`, the
framework's own packages, and every other package that holds a source of one of the build's projects, at its full
depth (`functionaltests.*`, `com.example.*`, `org.springframework.security.web.access.channel.*`,
`org.hibernate.proxy.*`, ...). So a class of the build is recorded whichever project's test executes it: the test
applications' classes, and the classes the build puts into other organisations' packages. A source in the default
package, or in a package that is the root of reverse-domain names (`com`, `org`, `net`, `io`), gives its own class and
its nested classes, since `<package>.*` would be every library under it. Another library's classes are recorded only
where they share the package subtree of one of the build's sources. That is all of Spring Data MongoDB and of Spring
Security's web module, whose root packages hold classes of the build, and less elsewhere, such as Hibernate's
`org.hibernate.proxy`. Only an indexing run walks the sources for this.

The compile-time code of this build is added to `fullRunPaths`, so a change to it runs everything, with the reason
every full-run path gives ("build, configuration or resources changed: ..."; see "Compile-time code" under
[Known limitations](#known-limitations)): the sources of the production source sets (`main`, `ast`, `cli`)
in a `compiler`, `transform` or `ast` package, and those named `*Transformation`, `*Transform`, `*Injector` or
`*Compiler`. That takes in the AST transformations, the artefact and trait injectors and what they use, the type
checking extensions, and the GSP and view compilers. The annotations that apply a transformation have no code, so a
change to one runs everything already when no test executes it (see
[Classes coverage cannot record](#classes-coverage-cannot-record)). The shell CLI's transformations are left out: the
CLI applies them when it compiles a script, inside the test JVM, where coverage records them. A build asked for neither
an index nor a selection applies nothing more. The example application
[`grails-test-examples/test-selection`](../../grails-test-examples/test-selection) applies the per-project plugin
itself and indexes its own package as well. From the repository root:

```bash
# index two modules: their tests run under the JaCoCo agent, and testIndex writes build/test-index.json
./gradlew :grails-bootstrap:test :grails-core:test -Pgrails.test.index

# the checkout's own uncommitted work would otherwise be part of the change, so list the change explicitly
echo grails-core/src/main/groovy/grails/config/external/WriterFilteringMap.groovy > build/changed.txt
./gradlew selectTests -Pgrails.test.index.file=build/test-index.json -Pgrails.test.changedFiles=build/changed.txt

./gradlew :grails-bootstrap:test :grails-core:test -Pgrails.test.selection=build/test-selection.json
```

Selecting with git in a local clone needs an explicit base: `origin/HEAD` of a clone keeps pointing at whatever the
default branch was when it was cloned. Use `-Pgrails.test.base=origin/8.0.x` (or the branch the work is based on), or
`-Pgrails.test.base=HEAD` to select what changed since the index commit, which is only the uncommitted changes of the
working tree when the index was built from `HEAD`.

The plugin's own tests (`./gradlew :grails-gradle-test-selection:test` in `grails-gradle`) run fixture builds with
Gradle TestKit and the configuration cache. Several of them plant bugs in small fixtures, one at a time, and check in
shadow mode that every test class a bug makes fail is inside the selection made for it. Grails' own CI does not use test
selection yet.

When this is published
----------------------

Nothing below is done yet, on purpose. Publishing it in a later Grails version, which is when it becomes a feature of Grails, means:

- adding `grails-gradle-test-selection` and `grails-testing-support-test-index` to the `publishedProjects` lists
  (`grails-gradle/gradle/publish-root-config.gradle`, `gradle/publish-root-config.gradle`) and to the BOMs, and
  pinning the JaCoCo agent version the recorder is tested with;
- moving this document into the user guide as a section of the Testing chapter (`grails-doc/src/en/guide/testing`,
  with its entry in `toc.yml`), dropping the status note, this section and [In this repository](#in-this-repository),
  and folding in what [`grails-testing-support-test-index/README.md`](../../grails-testing-support-test-index/README.md)
  says about the recorder;
- announcing it in the what's new notes of that version;
- describing it in the agent skills under `grails-skills` where it applies. It is a new, opt-in tool, so the upgrade
  skills need an entry only if adopting it becomes part of an upgrade.
