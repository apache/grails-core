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

# grails-testing-support-test-index

> **Status:** not published. This module is built and tested with the 8.0.x line but is deliberately left out of
> the published artifacts, the BOM, the user guide and the agent skills until the test selection feature is released.
> The documentation of the feature, which will become its user guide chapter, is
> [`grails-gradle/test-selection/README.md`](../grails-gradle/test-selection/README.md); this file only describes the
> recorder's internals.

The recorder half of test selection. It is a JUnit Platform `TestExecutionListener` that records, for each test
class, the JaCoCo execution data of the code that ran while that class ran. The Gradle plugin
`org.apache.grails.gradle.grails-test-selection` (see
[`grails-gradle/test-selection/README.md`](../grails-gradle/test-selection/README.md)) puts this jar on the test
runtime classpath of an indexing run and folds what it writes into a test index. You do not normally add it to a
build yourself.

## How it works

The JUnit Platform launcher finds the listener through `META-INF/services`. It does nothing unless both of these hold:

- the system property `grails.test.index.dir` names a directory, and
- the JaCoCo runtime agent is loaded in the JVM (`-javaagent`). The listener reaches it by reflection
  (`org.jacoco.agent.rt.RT`), so it has no compile dependency on JaCoCo.

When an outermost test class starts and again when it finishes, the listener drains the agent (reads its execution
data and resets it) and appends what it read to `<dir>/<test class name>.exec`. A class therefore gets what ran while
it ran, plus what ran between the previous class finishing and it starting (where Spock creates the shared instance
and runs `@Shared` initializers).

- A nested class, such as a JUnit Jupiter `@Nested` class, gets no file of its own: what it runs is credited to its
  outermost test class.
- Files are appended to, never replaced, so a class that runs twice, or in several JVMs of one task, accumulates.
  The Gradle plugin empties the directory before each test task runs.
- What runs after the last test class of a JVM stays in the agent, which writes it to its own file at JVM exit.

### Keeping the task's own coverage complete

Draining resets the agent, so the agent's own execution-data file would hold only the remainder. When the system
property `grails.test.index.passthrough` names a file, every drained chunk is also appended to it once. The Gradle
plugin points it at the test task's own JaCoCo file (`build/jacoco/<task>.exec`), so a JaCoCo report built from that
file still sees everything the tests ran. Both the agent and the listener lock the file while they write.

## What it cannot tell apart

- **The first test class in each JVM** is credited with everything that ran before it: test discovery and, for a
  Grails integration test, the application's startup. The index is class level, so this costs one extra test class
  per JVM in a selection, not a missed one.
- **Test classes running in parallel inside one JVM** (JUnit Jupiter or Spock parallel execution) cannot be
  separated. Each drained chunk is credited to every class running at the time, which makes a selection larger, never
  smaller, and the listener writes one warning to standard error. Run the classes of a JVM one after another, and use
  parallel forks instead, for an exact index.

## System properties

| Property | Meaning |
|---|---|
| `grails.test.index.dir` | Directory to write one `<test class>.exec` file per outermost test class to. Unset or blank: the listener is inactive. |
| `grails.test.index.passthrough` | Optional file every drained chunk is also appended to. |

If the directory is set but the agent is not loaded, or the files cannot be written, the listener writes a warning to
standard error and records nothing; the tests run normally.
