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

# End-to-end tests

Tests that exercise Grails from the outside, where doing so needs something the core build
cannot provide — a different JDK, a different Grails major, or a real published artifact.

This is its own Gradle build, so the core build never reaches these projects and `./gradlew build`
at the repository root is unaffected by anything here.

It resolves Grails from the artifacts the core build **publishes**, not by project substitution.
That is what makes these tests end-to-end: they consume grails-core the way an application does,
through real poms and Gradle module metadata, including the CLI companion artifacts. The repository
is `<repository root>/build/local-maven` — the same one `grails-forge` points its generated
applications at via `GRAILS_REPO_URL`.

## Projects

| Project | What it is |
|---|---|
| `agent-skills` | An example Grails 8 application that gets the published agent skills the way the user guide shows: extracted by the SkillsJars Gradle plugin, declared without a version and resolved through the Grails BOM. Its test checks what it and `agent-skills-plain-build` extract. |
| `agent-skills-plain-build` | The same from a build without the Grails Gradle plugin, which names the Grails BOM on the `skill` configuration itself. |
| `legacy-g7-command-plugin` | A **standalone build**, not part of this one. Compiles against published Grails 7 / Groovy 4 to produce a genuine precompiled `grails.dev.commands.ApplicationCommand` binary. |
| `legacy-commands-plugin` | A Grails 8 plugin whose legacy commands are recompiled under Groovy 5. |
| `legacy-commands` | A Grails 8 application that consumes both and runs their commands through the registry. |
| `native-i18n` | An application that resolves messages from three kinds of bundle, on a JVM always and inside a GraalVM binary when asked. |
| `native-i18n-plugin` | A plugin shipping a namespaced message bundle (`native-messages.properties`) and a `plugin.yml`, with a multi-word plugin name, and a class that calls itself dynamically. |
| `spring-dependency-management` | A Grails 8 application that manages its versions with the legacy `io.spring.dependency-management` plugin instead of the Grails Gradle plugin's native `platform(grails-bom)`, as an upgraded Grails 7 application does. |
| `taglib-index-incremental` | Builds a Grails 8 application **twice, without a clean**, to prove a renamed or deleted tag library cannot survive in the published tag library index. Incremental behaviour is the whole point, so it cannot be expressed by a project the core build builds once for itself. |

`legacy-g7-command-plugin` is deliberately excluded from `settings.gradle`. An included build would
substitute `org.apache.grails:grails-core` for this repository's Groovy 5 project, which is exactly
the substitution the fixture exists to avoid — it must be compiled by a real Grails 7 toolchain for
its trait-woven bytecode to prove anything.

`spring-dependency-management` is here because Spring DM imports a BOM as a **Maven** BOM, resolving
it in its own detached configuration. That bypasses any project substitution, so the import can only
ever be satisfied by a published `org.apache.grails:grails-bom:<projectVersion>` — which is precisely
what this build already provides. In the core build it had to be excluded whenever nothing had been
published yet (a reproducible release build, or a fresh release branch whose version has never been
published), and otherwise silently fell back to whatever the Apache snapshot repository happened to
hold rather than the working tree.

## Native image verification

`native-i18n` exists because AOT processing on a JVM cannot falsify a resource hint. Every bundle on
a JVM classpath is readable whether it was registered or not, so a missing hint shows up only in a
compiled image — as a code resolving to itself, for a message that resolved perfectly in every test.

The application resolves one code from each way a bundle reaches the message source, and only the
first is covered by Spring Boot's own hints, which register the two hardcoded patterns
`messages.properties` and `messages_*.properties` and derive nothing from the configured base names:

| Bundle | Base name | Why it is here |
|---|---|---|
| the application's own | `messages` | The case Boot already covers, as a control. |
| the plugin's | `native-messages` | Namespaced, so Boot's patterns never reach it. Its file is at the root of the classpath, where Grails registers every properties file, so in an image this proves the plugin is found and its base name reaches the message source. The plugin name is multi-word, so this also covers the descriptor's hyphenated spelling being matched against the plugin's camel-case one. |
| one the application configured | `config.i18n.custom` | Outside `grails-app/i18n` and the root, so the only one carried into an image by the hints derived from the base names alone, and written dotted, so it also proves the base name is converted to `config/i18n/custom` before being registered. |

Each is resolved in English and in a locale variant. The locale half is the assertion that would
fail if the hints registered *bundles* rather than resource *patterns* and the image were built with
a narrower locale set than the bundles cover — the open question recorded in
https://github.com/apache/grails-core/issues/16176.

It also reads a value from the plugin's `plugin.yml`, because the image is built anyway and nothing
else checks that a plugin's configuration reaches one. On a JVM the file is found beside the plugin's
classes, in its JAR; an image has no JARs, so there it is found only through the copy the build makes
of it under the plugin's name.

The plugin also calls one of its own methods from code that is not statically compiled. Such a call is resolved
reflectively, and the application compiled neither the caller nor the method, so in an image it works only if the
classes in the plugin's JAR were registered while the code was generated.

And it calls a method of a JDK class that nothing but its `src/native/resources/META-INF/native-image/reachability-metadata.json`
registers, which is the file `traceNativeMetadata` merges what it records into. Nothing else checks that what a trace
recorded reaches an image, and an image built without it starts and fails only on the requests that needed it. The class is
named by a property, because GraalVM resolves a reflective lookup of a constant name while it builds the image, which needs no
metadata and would pass whatever this file held.

```bash
cd end-to-end
./gradlew :native-i18n:check                 # the JVM half, part of `check`
./gradlew :native-i18n:check -PnativeTests   # adds the native half
```

The JVM half runs in `check` and needs nothing special. It cannot falsify a hint; its value is as a
fixture guard, keeping the bundles and the assertions from drifting apart. It starts the packaged
application twice: in production, the environment the image starts in, and in development, the
environment `grails run-app` starts in, with reloading on, where bundles stopped resolving until
#16179. Every run is told which environment to expect and fails in any other, since the Grails Gradle
plugin starts every application task in development unless told otherwise.

The native half is opt-in because it needs a GraalVM toolchain and minutes of CPU. CI runs it at the
end of the End to End job, against the framework that job publishes. It starts the image twice: once
as the JVM half starts the jar, and once, in `startupSettingsCheckOnNative`, with the faster startup
settings of the framework that the application can act on turned on, each of which must back off in an
image with the line it logs at info level, while the image still starts and resolves its bundles.

The native half needs no recorded metadata. Nothing traced by an agent is checked in or generated: the
image is built from what the framework registers while the code is generated -- finding the plugins,
creating their beans and artefacts, what Groovy does reflectively -- and from the hints derived from the
configured base names. So a failure here is a gap in the framework, not in this fixture.

### Why this runs here and not on 8.0.x

Dynamic Groovy in a native image needs two things this branch has and 8.0.x deliberately does not:

| | 8.0.x | here |
|---|---|---|
| Groovy | 5, which has no AOT link mode | 6.0.0, which carries [GROOVY-12234](https://issues.apache.org/jira/browse/GROOVY-12234)'s AOT link mode for indy dispatch and ships its own native-image configuration |
| framework invokedynamic | off by default in `CompilePlugin`, because Groovy 5's indy default is a large runtime regression for dynamic Groovy (#15293) | on: Groovy 6's default, which `CompilePlugin` and the Grails Gradle plugin keep unless a build turns it off |

Without the AOT link mode, indy-compiled Groovy cannot link in an image: the runtime invokes
`IndyInterface`'s bootstrap method without its `<clinit>` having run, so a `static final` handle is
still null and it fails as `BootstrapMethodError: NullPointerException` at
`IndyInterface.makeBootHandle`. Without invokedynamic at all, Groovy classes carry a `CallSiteArray`
and define call-site classes as they run, which an image forbids: `UnsupportedFeatureError: Tried to
define class`, naming a class nobody wrote. Either one on its own is fatal, which is why native
image is not a Grails 8 capability and this module is not on that branch.

### What it needs

**A GraalVM JDK, and not necessarily the one that published the framework.** `GRAALVM_HOME` and
`JAVA_HOME` must point at a GraalVM before the image is built; `toolchainDetection = false` makes the
plugin honour it rather than resolving a toolchain, so the publish JDK and the image JDK do not have
to agree. Use GraalVM 25.2 or later. GraalVM 21, and GraalVM 25 up to CE 25.0.2, fail `nativeCompile`
during "Initializing" with `Could not find target method: ...IndyInterface.invalidateSwitchPoints()`,
because their bundled Groovy substitution targets a method Groovy 4+ removed
([oracle/graal#10200](https://github.com/oracle/graal/issues/10200)); 25.2.4 builds the image. GraalVM
releases after CE 25.0.2 are numbered by GraalVM version rather than JDK version, so ask for the
GraalVM release itself: `25.2.4-graalce` with SDKMAN, or `version: '25.2'` with `setup-graalvm`. What must
not happen is publishing on a JDK *newer* than the one the image is built with: `GroovyCompile` has
no `release` option, so the Groovy sources in `grails-gradle` are compiled for the running JDK, and a
newer class file version makes the image fail at *configuration* time, naming a framework class as
though the framework had regressed.

## JDKs

The Grails 7 half declares the JDK it needs in a `.sdkmanrc`, rather than a Gradle toolchain, so that
neither the core build nor a contributor's default environment inherits a second JDK requirement:

| Where | JDK | Why |
|---|---|---|
| `legacy-g7-command-plugin/.sdkmanrc` | 17, Gradle 8.14.9 | What Grails 7 pins, so the fixture is built the way a Grails 7 plugin actually was. `gradle-bootstrap` generates this wrapper from that file via its `legacyG7Wrapper` task, rather than copying the shared one. |
| the repository's root `.sdkmanrc` | 21 | The Grails 8 baseline. This build consumes artifacts from the core build, so it runs on whatever the core build runs on — it deliberately does not re-pin that. |

## Running locally

Three steps, in order. Each fails with an actionable message if a prior one was skipped.

Publish Grails to the repository this build resolves from. Both builds publish into the same
directory and both are needed — the BOM constrains `org.apache.grails.gradle` artifacts too:

```shell
(cd grails-gradle && ./gradlew publishAllPublicationsToTestCaseMavenRepoRepository)
./gradlew publishAllPublicationsToTestCaseMavenRepoRepository
```

Build the Grails 7 fixture — it is consumed as a prebuilt jar:

```shell
cd end-to-end/legacy-g7-command-plugin
sdk env
./gradlew jar
```

Run the suite, on the root JDK:

```shell
sdk env            # from the repository root
cd end-to-end
./gradlew check
```

Re-run the publish whenever you change something in the core build that these tests exercise;
nothing here can detect that for you, because the whole point is that the build boundary is real.
For the same reason a re-run against freshly published artifacts often comes back `UP-TO-DATE` —
nothing Gradle can see about these projects changed. `DO_NOT_CACHE_TESTS` (honoured here exactly as
in the core build, see `DEVELOPMENT.md`) forces the test tasks to run anyway:

```shell
DO_NOT_CACHE_TESTS=1 ./gradlew check
```

CI does the same three steps, reading both JDK majors out of the `.sdkmanrc` files. Only the major
is honoured there: `sdk env` gives a developer the exact Liberica patch, but these are test builds
outside the reproducible-build surface, so CI deliberately takes the runner's current release of
each major. See `.github/workflows/end-to-end.yml`.

## Style and analysis checks

These projects are deliberately outside the violation gate — no `grails-code-style` or
`grails-code-analysis` plugin is applied here, matching every other test-example application in the
repository (none of the `grails-test-examples/*` projects apply them either, and the root
`aggregateViolations` reports only collect from projects that do). They are fixtures: the
application and plugin sources exist to exercise the command registry, and the Grails 7 fixture
must stay compilable by a real Grails 7 toolchain, which the current convention plugins do not
target.

## Why not `includeBuild('..')`

Composite substitution would win over the local repository and put us back to resolving projects
instead of artifacts, which is the thing these tests exist not to do. It also cannot express the CLI
companions: `grails-core-cli` is a secondary capability of `:grails-core` rather than a project, so
substituting it hits a capability self-conflict.

Published metadata has that solved already — the companion is a first-class module with its own
publication, and `CliPublishingSupport` rewrites capability requests out of what gets published so
that external consumers resolve the plain coordinate. Resolving from the repository gets that for
free; `settings.gradle` uses `exclusiveContent` so every `org.apache.grails` artifact must come from
the local build and a remote snapshot cannot quietly satisfy the request instead.
