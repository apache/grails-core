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

# Agent Guide for grails-core

> **IMPORTANT**: This is the Grails Framework source repository (60+ modules), NOT a Grails application.
> For building Grails apps, see `.agents/skills/grails-developer/SKILL.md`.

## Quick Reference

```bash
# Build (no tests)
./gradlew build -PskipTests

# Build single module
./gradlew :grails-core:build

# Run tests
./gradlew :<module>:test
./gradlew :<module>:test --tests "com.example.SomeSpec"

# Style check
./gradlew codeStyle

# Dependency health (duplicate classes on a classpath fail the build)
./gradlew buildHealth

# Repository conventions
./gradlew validateRepositoryConventions

# Out of memory? Raise the daemon heap (a bare -Xmx in GRADLE_OPTS is ignored):
export GRADLE_OPTS="-Dorg.gradle.jvmargs=-Xmx4G"
```

## Critical Rules

1. **Use `jakarta.*` NOT `javax.*`** - All packages migrated to Jakarta EE 10
2. **Use `@GrailsCompileStatic`** - Not plain `@CompileStatic` in Grails artefact classes
3. **Use `GrailsWebRequest.lookup()`** - For thread-safe request context in tests
4. **No wildcard imports** - Use explicit imports
5. **4 spaces, no tabs** - See `.editorconfig`
6. **Apache license header** - Required on all new source files
7. **New features require docs** - Any user-facing change must include or update documentation in `grails-doc`; do not merge features without corresponding doc coverage
8. **No internal APIs in docs** - Only document public APIs; never reference internal or package-private classes and methods in user-facing documentation
9. **Test via public APIs** - Tests must exercise behavior through the same APIs an end user calls; never invoke internal implementations, package-private methods, or bypass the public surface directly
10. **Always review and extend tests** - Review existing unit and functional tests before making changes; every code change must include new or enhanced tests that cover the affected behavior
11. **Every code touch must update all tests for the changed class** - When a class is modified, find and update every test that covers it — unit, integration, and TCK. Do not leave any existing test out of sync with the new code.
12. **Scoped, cache-enabled commit checks** - A local commit does not require a clean build or a repository-wide test run. Run the checks relevant to the change from the owning build, using module-qualified tasks and keeping Gradle's build cache and up-to-date checks enabled. Accept `UP-TO-DATE` and `FROM-CACHE` for unchanged task inputs. Do not routinely add `clean`, `cleanViolationReports`, `--rerun-tasks`, `--no-build-cache`, or `DO_NOT_CACHE_TESTS=1`; use them only for an explicit fresh-run request or a specific stale-output, cache, or flaky-test investigation, scoped to the affected tasks. `:grails-test-report:check` depends on the repository's unit and integration test tasks: it is not a report-only check and is not a local commit gate. Reserve full-repository verification for CI, an explicit request, or a demonstrated cross-cutting need; explain the scope before starting it. Review the relevant test, style and enabled analysis results and fix failures in the changed behavior. A documentation-only instruction edit needs a diff/consistency check, not a framework build. See [Local Verification](#local-verification).
13. **Test the affected behavior** - Add or update regression coverage for code changes and run the tests that exercise that behavior through public APIs. Start with the affected specifications and relevant unit, CLI, integration or TCK tasks; broaden to full module suites when shared behavior or unresolved failures warrant it. Do not rerun unrelated modules merely because their commits arrived in an upstream merge. Reuse completed verification where the tested code and inputs still apply; let Gradle's input checks determine cache validity. After integrating already-tested branches, focus on conflict resolutions and interactions between the changes rather than automatically repeating every prior suite. Report exactly what ran, what was cached, and what remains unverified.
14. **The BOM must manage the latest version** - `validateDependencyVersions` enforces that the BOM (`dependencies.gradle`) manages a version `>=` every transitively-resolved version. When it fails, **bump the version in `dependencies.gradle`** so the BOM wins — never silence it with `allowedBomOverrides` or an exclusion unless there is an explicit, documented conflict or an agreed-upon workaround. See [Dependency Management](#dependency-management).
15. **GitHub Actions must use ASF-approved references** - Every third-party action SHA must appear in the ASF allowlist; `actions/*` use the full tag of their latest release and `apache/*` use version or branch references, never SHAs. See [GitHub Actions](#github-actions).
16. **Workflows cache Gradle through one policy** - Every `setup-gradle` step takes `cache-read-only` from `.github/actions/gradle-cache-policy`; never write `true` or `false` there, never cache `~/.gradle` with `actions/cache`, and never pass `cache-writer` outside the core build. See [Gradle caching](#gradle-caching).
17. **Workflows run tests through one policy** - Every workflow that runs tests calls `.github/workflows/ci-policy.yml` as its first job, `policy`, and gates its test jobs on `needs.policy.outputs.run-tests`; never test `github.event.head_commit.message` in a workflow. Every job of every workflow that reacts to a pull request is skipped by the `no ci` label, and on a draft pull request unless it carries the `run ci` label; the one exception is `cancel-unneeded-pr-runs.yml`, which the `no ci` label runs. See [CI policy](#ci-policy).
18. **A bug fix keeps to its own scope** - A pull request that fixes, or sets out to fix, a bug or an issue is approved on the bug it claims to fix, the regressions it causes against its base branch, and its own new code. A review finding that behaves the same on the base branch without the pull request is pre-existing: a reviewer can suggest taking it on, but that is optional and never a condition of approval, and by default it goes to an issue or a separate pull request. Contributors are volunteers who set their own priorities ([Committers' FAQ](https://infra.apache.org/committers.html)), and a veto needs "a technical justification showing why the change is bad" ([Apache Voting Process](https://www.apache.org/foundation/voting.html)), so a review, including one written by an agent, labels such a suggestion as optional and never presents it as required. This does not apply to a pull request that adds a feature or other new functionality. See [Bug-fix scope](#bug-fix-scope).

## Available Skills

> **AI AGENTS - CONDITIONAL SKILL LOADING PROTOCOL**:
> To conserve context window and maintain sharp focus, do **NOT** preload all skills.
> Before proposing, writing, or modifying any code, inspect your target file paths and task intent against the trigger conditions below.
> You **MUST** load only the matched skill file(s) using your file reading capability:
> - **Hibernate or persistence work** (`grails-data-hibernate*/**`, `*Hibernate*`, `*Query*`, session/transaction lifecycle, domain binding) → Read `.agents/skills/hibernate-developer/SKILL.md`
> - **Gradle build or dependency changes** (`*.gradle`, `build-logic/**`, `gradle/**`, `dependencies.gradle`, BOMs, convention plugins) → Read `.agents/skills/gradle-developer/SKILL.md`
> - **Groovy code and Spock specifications** (`**/*.groovy`, AST transforms, closures, DSLs) → Read `.agents/skills/groovy-developer/SKILL.md`
> - **Java sources and interop** (`**/*.java`, Java 21 baseline, records, sealed types) → Read `.agents/skills/java-developer/SKILL.md`
> - **Style, CodeNarc, Checkstyle, PMD, SpotBugs violations** (`codeStyle`, `aggregateViolations`, linting) → Read `.agents/skills/violation-fixer/SKILL.md`
> - **Fixing test failures or flaky tests** (test debugging, parallel test isolation, thread-local resets) → Read `.agents/skills/test-fixer/SKILL.md`
> - **GORM for MongoDB work** (`grails-data-mongodb/**`, `*Mongo*`, BSON codecs, GeoJSON, Mongo indexes, Testcontainers Mongo tests) → Read `.agents/skills/mongodb-developer/SKILL.md`
> - **Merging standalone plugin repositories into monorepo** → Read `.agents/skills/mono-repo-integration/SKILL.md`
> - **Grails application upgrade guidance** (9.x to 10 breaking changes, changes between 10.x releases) → Read `.agents/skills/grails-upgrade/SKILL.md`
> - **Using AI models from a Grails application** (`grails-spring-ai`, Spring AI providers, `ChatClient`, streaming, scripted models in tests) → Read `.agents/skills/grails-ai-developer/SKILL.md`
> - **Grails web application development** (controllers, views, GORM models, taglibs, services, web MVC, the `grails` command line of an application: `create-app`, `run-app`, `test-app`, `feature add`) → Read `.agents/skills/grails-developer/SKILL.md`
>
> Use your file reading capability to load the skill content before proceeding with any code changes.

| Skill | Trigger / File Pattern | Path | Key Focus Areas |
|-------|------------------------|------|-----------------|
| **hibernate-developer** | `grails-data-hibernate*/**`, `*Hibernate*`, `*Query*`, session/tx lifecycle, domain mapping | `.agents/skills/hibernate-developer/SKILL.md` | Domain binding, session & transaction lifecycle, criteria/SQM correlation, patch-line API minimalism |
| **gradle-developer** | `*.gradle`, `build-logic/**`, `gradle/**`, `dependencies.gradle`, BOM platforms | `.agents/skills/gradle-developer/SKILL.md` | Gradle 9 builds, convention plugins, BOM dependency rules, build health |
| **groovy-developer** | `**/*.groovy`, Spock specs, DSLs, metaClass | `.agents/skills/groovy-developer/SKILL.md` | Groovy 5/6 syntax, `@GrailsCompileStatic`, AST transforms, closures |
| **java-developer** | `**/*.java`, Java interop | `.agents/skills/java-developer/SKILL.md` | Java 21 baseline features, Groovy interop, records, sealed types |
| **violation-fixer** | CodeNarc, Checkstyle, PMD, SpotBugs violations, `codeStyle`, conventions | `.agents/skills/violation-fixer/SKILL.md` | Code quality, static analysis tools, repo conventions |
| **test-fixer** | Broken or flaky tests, test isolation, fork pollution | `.agents/skills/test-fixer/SKILL.md` | Test failure debugging, report analysis, thread-safe request context |
| **mongodb-developer** | `grails-data-mongodb/**`, `*Mongo*`, BSON codecs, GeoJSON, indexes, Mongo multi-tenancy | `.agents/skills/mongodb-developer/SKILL.md` | GORM for MongoDB: codec-based mapping, GeoJSON, indexes, multi-tenancy, Testcontainers tests |
| **mono-repo-integration** | Merging standalone Grails plugin repos | `.agents/skills/mono-repo-integration/SKILL.md` | Monorepo integration, subproject wiring, BOM registration |
| **grails-upgrade** | Upgrading applications from Grails 9.x to 10, and between 10.x releases | `.agents/skills/grails-upgrade/SKILL.md` | Application upgrade guide, changes of each release, defaults announced in Grails 9 |
| **grails-ai-developer** | `grails-spring-ai`, Spring AI providers, `ChatClient`, streamed answers | `.agents/skills/grails-ai-developer/SKILL.md` | Using AI models from an application: providers, chat client, streaming, testing |
| **grails-developer** | Controllers, views, GORM models, taglibs, services, web MVC, `grails`/`grailsw` commands | `.agents/skills/grails-developer/SKILL.md` | Web applications, REST APIs, GORM, controllers, views, plugins, the command line of an application |

## Repository Conventions

Run `./gradlew validateRepositoryConventions` to check canonical skill front matter, including string `name`, `description`, and `license` values, directory and name matching, unique names, and dangling skill paths referenced by `AGENTS.md`. It does not require `AGENTS.md` to contain a complete skill index. It also checks external GitHub Action pins in workflows and local composite actions (a `./...` reference must resolve to an `action.yml` or `action.yaml`), immutable Docker and container-image digests, and duplicate message keys across `grails-app/i18n/**/*.properties`. The task writes `build/reports/violations/REPOSITORY_CONVENTIONS.md` and is included by `aggregateViolations`. RAT license provenance is checked by the separate `rat` task, which `aggregateViolations` also runs; `validateRepositoryConventions` is only ordered after it and does not pull it in on its own.

Third-party GitHub Actions must use lowercase 40-hex immutable references. The `actions/*` namespace must use the full tag of a release (`vX.Y.Z`), and the `apache/*` namespace must use a version or branch reference; both are rejected when pinned to a 40-hex SHA. A 40-hex reference can identify either a commit or an annotated-tag object, and both are accepted as immutable. Docker `uses`, Docker action `runs.image`, and workflow job or service container images must use literal `name@sha256:<digest>` values; expressions cannot be verified as immutable and are rejected.

### Agent and Tooling Worktrees

Use `.worktrees/` as the standard location for agent and tooling Git worktrees. Each worktree is a complete checkout, so `.worktrees/` is gitignored and excluded from the repository-conventions scans, RAT, and the release source ZIP. Claude Code's default location, `.claude/worktrees/`, is treated the same way. A worktree nested anywhere else in the checkout is swept by the repository-conventions scans and by the RAT run that `aggregateViolations` triggers locally.

Review-only checklist:

These human-review concerns are intentionally not mechanized; `validateRepositoryConventions` enforces everything that can be checked mechanically.

- **Semantic documentation**: Confirm public-facing behavior and documentation describe the actual change, including any required `grails-doc` updates under Critical Rule 7.
- **Quote and type preference**: Check Groovy code follows the concrete examples and prohibitions in [Groovy Style](#groovy-style), including string quoting, static compilation, and import choices.
- **Test sufficiency**: Verify tests exercise public APIs and cover changed behavior as required by Critical Rules 9, 10, and 13.
- **Compatibility**: Assess compatibility with the versions in [Technology Stack](#technology-stack) and follow the repository's deprecation and upgrade expectations in Available Skills and Common Issues.
- **Architecture**: Confirm the change preserves established module boundaries, public API intent, and dependency direction rather than merely satisfying a local implementation need.

## Technology Stack

| Component | Version |
|-----------|---------|
| JDK | 21+ (baseline 21) |
| Groovy | 6.0.x |
| Spring Boot | 4.2.x |
| Spring Framework | 7.1.x |
| Spock | 2.5-groovy-6.0 |
| Gradle | 9.9.x |
| Jakarta EE | 10 |

## Project Structure

This repository contains multiple independent Gradle projects:

| Project | Description | Build Command |
|---------|-------------|---------------|
| **grails-core** (root) | Main framework with 60+ modules | `./gradlew build` |
| **build-logic/** | Gradle convention plugins for the build; see [`build-logic/AGENTS.md`](build-logic/AGENTS.md) | `cd build-logic && ./gradlew build` |
| **grails-gradle/** | Grails Gradle plugins; see [`grails-gradle/AGENTS.md`](grails-gradle/AGENTS.md) | `cd grails-gradle && ./gradlew build` |
| **grails-forge/** | Application generator (like Spring Initializr): a Grails plugin (`grails-forge-core`) hosted by a Grails web application (`grails-forge-web`) and a non-web Grails application (`grails-forge-cli`), consuming the framework by coordinates | `cd grails-forge && ./gradlew build` |
| **end-to-end/** | End-to-end tests consuming published Grails artifacts (see `end-to-end/README.md` for required setup) | `cd end-to-end && ./gradlew check` |

Each project has its own `settings.gradle` and independent build. When working on a specific project, run Gradle commands from that project's directory.

## Dependency Management

All managed dependency versions live in `dependencies.gradle` (the single source of truth for the BOM projects). The `validateDependencyVersions` task — run automatically in CI — enforces the rules below.

- **The BOM must manage the latest (winning) version.** Validation fails when a transitive dependency resolves to a version *newer* than the BOM manages. The fix is to **bump the version in `dependencies.gradle`** so the BOM's version is `>=` everything on the classpath and stays authoritative. This is the *purpose* of the check — keeping the BOM ahead of its transitives.
- **Do not suppress validation to work around a bump.** `allowedBomOverrides` (per-project ext) and dependency exclusions are reserved for an explicit, documented conflict or an agreed-upon workaround — never as a shortcut to silence a version the BOM should simply manage. Comment the reason when you must use one.
- **A dependency managed in more than one BOM must use the *same* version everywhere.** Versions appear in `gradleBomDependencyVersions` (build tooling / `grails-gradle-bom`), `bomDependencyVersions` (`grails-bom`), and per-BOM `customBomVersions` blocks (e.g. `grails-hibernate7-bom`). `grails-bom` re-declares the gradle-BOM constraints, and the Hibernate BOMs are consumed via `enforcedPlatform`. Declaring one coordinate (e.g. `org.ow2.asm:asm`) at two different versions across these maps produces irreconcilable strict constraints and breaks `enforcedPlatform` resolution. Pin it once, consistently.
- **Only libraries the Grails project also works on may use a snapshot version.** Between releases, `dependencies.gradle` often points at a `-SNAPSHOT` or release-candidate version of one of our own libraries, such as the Asset Pipeline (`cloud.wondrify`), SiteMesh 3 (`org.sitemesh`), or the Grails Publish plugin (`org.apache.grails.gradle:grails-publish`). These are switched to their published version before a Grails release (see `RELEASE.md`). Do not suggest replacing them with a released version, and do not flag them in reviews. Never use a snapshot of any other library, such as Jackson or Spring. The snapshot repositories in `GrailsRepoSettingsPlugin` only serve the `org.apache.grails*`, `org.apache.groovy*`, `cloud.wondrify*`, and `org.sitemesh*` groups, so a snapshot of any other library will not resolve (unless `GRAILS_INCLUDE_MAVEN_LOCAL` is set for a local build). Do not widen those content filters to get one.
- **No dynamic versions in any BOM-bearing configuration.** The same task fails when any dependency of a BOM-bearing configuration is requested with a version range, a `+` prefix, or a `latest.*` selector, even when a BOM constraint overrides it (Gradle's own `failOnDynamicVersions()` misses that case). A dynamic version makes every resolution list the module's versions in the repository once the listing cache expires, which is every CI build, so the build depends on the repository answering even when every artifact is cached. Fix it where the range enters the graph: a build script of this repository pins the version or uses the BOM-managed coordinate; for a published module, exclude the module from that dependency and declare the BOM-managed coordinate next to it (see the `ehcache` declaration in `grails-spring-security`); a dependency *constraint* with a range (marked `(constraint)`, as Hibernate publishes for `log4j-core`) is not removed by an exclusion and needs a component metadata rule. `allowedDynamicVersions` (per-project ext, `group:name` keys) is the last resort, with a commented reason.
- **`groovy-callsite` is never a framework dependency.** Grails 9 compiles with invokedynamic, the Groovy 6 compiler's default, and does not ship `org.apache.groovy:groovy-callsite`; an application that opts out with `grails { indy = false }` declares the module itself, at the version the BOM manages. Do not add it to `grails-common` or any other module's `api` or `implementation`: every application would ship it. CI's `-PgrailsIndy=false` lanes get it from `CompilePlugin`, on every source set. A module whose tests load a library compiled with classic call sites, such as `testcontainers-spock`, declares it as `testRuntimeOnly` next to that library.
- **Prefer inheriting from the Spring Boot BOM.** Do not re-pin a coordinate that `spring-boot-dependencies` already manages unless you are intentionally overriding it to a newer version (e.g. a security fix); note the reason inline.
- **An override of a Spring Boot managed version must use Spring Boot's property name, and must change the version.** `validateBomProperties` (plugin `org.apache.grails.buildsrc.bom-property-validator`, run in its own CI job) checks the POM each Grails BOM publishes against `spring-boot-dependencies` (`parentBoms` in `dependencies.gradle`). It fails when a pin is declared under a different property than the one Boot controls it with - for a module Boot manages through an imported BOM, that is the import's property (`jackson-bom.version`, not `jackson3.version`) - and when a pin repeats Boot's version. Rename the version key (and the dependency keys that must prefix it) or drop the pin.
- **Every version key must be used.** The same task (opt out with `-PskipBomPropertyValidation`, not `skipDependencyValidation`) fails when a version property a BOM owns (`bomVersionProperties` in each BOM's build script) is used by no entry of its published POM - a key no dependency references, or one whose dependency keys do not reduce to it. Delete the key or add the dependency that should use it. The few deliberate exceptions to these rules live, each with its reason, in `bomUnusedVersionExemptions` / `bomPropertyNameExemptions` / `bomRedundantVersionExemptions` in `dependencies.gradle`.
- **No two dependencies may provide the same class.** The `buildHealth` task (the `com.autonomousapps.build-health` settings plugin, configured in `gradle/dependency-analysis.settings.gradle`, which applies it to a build only when one of its tasks is requested by full name, so a plain build never pays for it) fails when two dependencies on a classpath provide the same fully qualified class name that the module's own code references, because compile and runtime behavior then depend on classpath order. The Build Health workflow runs it on every push and pull request, alongside the code style checks. Resolve a report by removing or excluding the redundant dependency; its other categories (unused or transitive dependencies, wrong configurations) are advice only.

## Key Modules

**Core**: `grails-core`, `grails-bootstrap`, `grails-spring`, `grails-common`

**Web**: `grails-web-core`, `grails-web-mvc`, `grails-controllers`, `grails-url-mappings`, `grails-interceptors`

**GORM**: `grails-datastore-core`, `grails-datamapping-core`, `grails-domain-class`, `grails-validation`, `grails-databinding`

**Views**: `grails-views-core`, `grails-views-gson`, `grails-views-markup`

**Testing**: `grails-testing-support-core`, `grails-testing-support-web`, `grails-geb`

**Other**: `grails-bom` (dependency management), `grails-doc`, `grails-forge` (the `grails` command line is `grails-forge/grails-forge-cli`, its launcher `grails-forge/grails-cli`)

## Artefact Types

| Type | Pattern | Handler |
|------|---------|---------|
| Domain | `**/domain/**/*.groovy` | `DomainClassArtefactHandler` |
| Controller | `**/*Controller.groovy` | `ControllerArtefactHandler` |
| Service | `**/*Service.groovy` | `ServiceArtefactHandler` |
| TagLib | `**/*TagLib.groovy` | `TagLibArtefactHandler` |
| Interceptor | `**/*Interceptor.groovy` | `InterceptorArtefactHandler` |

## Code Patterns

### Spock Test Structure
```groovy
class MyServiceSpec extends Specification implements ServiceUnitTest<MyService> {
    def "feature description"() {
        given: "preconditions"
        def input = "test"

        when: "action"
        def result = service.process(input)

        then: "assertions"
        result != null
        result.status == "OK"
    }
}
```

### Mocking
```groovy
def repo = Mock(BookRepository)
1 * repo.save(_) >> savedBook  // expect 1 call, return savedBook
```

### Data-Driven Tests
```groovy
@Unroll
def "#a + #b == #c"() {
    expect: a + b == c
    where:
    a | b || c
    1 | 2 || 3
    4 | 5 || 9
}
```

### Framework Access
```groovy
// Thread-safe request context
GrailsWebRequest webRequest = GrailsWebRequest.lookup()

// Artefact registry
grailsApplication.getArtefacts(DomainClassArtefactHandler.TYPE)
```

## Groovy Style

```groovy
// DO: Safe navigation
book?.author?.name

// DO: Elvis operator
name ?: 'Unknown'

// DO: GStrings
"Hello ${user.name}"

// DO: Spread operator
books*.title

// DO: Static compilation
@GrailsCompileStatic  // or @CompileStatic for non-artefact classes
class MyService { }

// DON'T: Wildcard imports
// import java.util.*  ❌

// DON'T: javax packages
// import javax.servlet.*  ❌ → use jakarta.servlet.*

// DON'T: Section separator or grouping comments
// // --- Domain classes ---  ❌
// // ===== Helpers =====     ❌
```

## Test Isolation

> **WARNING**: Tests run in parallel (`maxParallelForks > 1`). Static state that is not properly reset in test cleanup can cause flaky tests in subsequent tests within the same fork.

- Use `GrailsWebRequest.lookup()` for thread-local context
- Clear artefacts: `grailsApplication.artefactInfo.clear()`
- Use `@Shared` for fields that should be reused by multiple feature methods in a Spec

## Local Verification

Use the smallest set of checks that covers the change. For example, from the owning build:

```bash
./gradlew :module:test --tests 'pkg.AffectedSpec' :module:codeStyle --continue
```

Include the relevant CLI, integration, TCK or enabled analysis tasks when the change affects them. Run `validateRepositoryConventions` when changing files it validates, such as workflow references or skill metadata. Preserve task outputs and the shared local build cache across worktrees so Gradle can reuse results for identical inputs. Tests are cached at the task level, not selected automatically by individual changed methods; a changed runtime classpath can legitimately invalidate an entire test task.

Once the relevant checks pass, proceed to the commit. Repeating them needs a new change, a failure or an unresolved concern. Cache bypasses used for a targeted regression or reproducibility experiment must not become flags on every subsequent verification command.

For an explicitly requested full-repository check, `./gradlew clean aggregateViolations :grails-test-report:check --continue` remains available. `clean` removes outputs and analyzer reports; with caching enabled, eligible tasks can restore matching results. This is a broad verification run, not the default pre-commit command. Checkstyle, CodeNarc and repository-conventions reports must be clean, as must PMD and SpotBugs for projects where they are enabled; a disabled tool is not a clean result. Use `--continue` so aggregate reports are written even when an analyzer fails. A scoped analyzer run writes its own XML report and intentionally does not refresh the authoritative aggregate Markdown reports; inspect the scoped result rather than treating an old aggregate report as evidence of the current run.

## Build Commands

PMD and SpotBugs are enabled per project. Opt the clean module in from its `build.gradle`:

```groovy
grailsCodeAnalysis {
    enablePmd()
}
```

Call `enableSpotbugs()` in the same extension to opt that module into SpotBugs. Each call configures the tool immediately, so the rest of the build script can customize its tasks directly, for example `tasks.named('pmdMain') { ... }`. The `-Pgrails.code-analysis.enabled.pmd[.projects]` and `-Pgrails.code-analysis.enabled.spotbugs[.projects]` properties remain available for baseline runs. The `.projects` form also enables the listed project paths. The all-project property, when set to `true` or `false`, wins over both the `.projects` form and every module's opt-in.

| Task | Command |
|------|---------|
| Build (no tests) | `./gradlew build -PskipTests` |
| Build module | `./gradlew :grails-core:build` |
| Test module | `./gradlew :grails-core:test` |
| Single test | `./gradlew :module:test --tests "pkg.MySpec"` |
| Single feature | `./gradlew :module:test --tests "pkg.MySpec.feature name"` |
| Force rerun | `./gradlew :module:test --rerun-tasks` |
| Style check | `./gradlew codeStyle` |
| Dependency health | `./gradlew buildHealth` |
| Build docs | `./gradlew :grails-doc:publishGuide -x aggregateGroovydoc` |
| Debug | `./gradlew bootRun --debug-jvm` |

## GitHub Actions

Apache GitHub Actions policy blocks third-party actions unless they are on the organization allowlist. A workflow that uses an unlisted `uses:` SHA fails at **startup** before any job runs.

The allowlist source of truth is:

https://github.com/apache/infrastructure-actions/blob/main/approved_patterns.yml

Rules:

- Pin every third-party action, including `github/*`, to a **full commit SHA** that appears in that file, with a trailing `# version` comment.
- `actions/*` and `apache/*` (including our own `apache/grails-github-actions`) are allowed by namespace, so every version is approved. Reference `actions/*` by the full tag of the latest release (for example `actions/checkout@v7.0.1`, not `@v7`), and our own actions by branch (for example `apache/grails-github-actions/pre-release@asf`). Never pin either by SHA; `validateRepositoryConventions` rejects SHA pins for these namespaces and `actions/*` references that are not a full `vX.Y.Z` tag.
- Do not use a newer third-party SHA, tag, or major version until it is on the allowlist. If you need a new pin, open a PR against `apache/infrastructure-actions` (`actions.yml`, not the generated `approved_patterns.yml`).
- Before adding or bumping a third-party `uses:` line, search `approved_patterns.yml` for that action and copy an approved SHA.

### CI policy

GitHub-hosted runner time is shared with every other Apache project, so the workflows run tests only where the result is worth the runner time:

- A draft pull request runs nothing unless it carries the `run ci` label, and a pull request labelled `no ci` runs nothing at all: every workflow that reacts to a pull request skips all of its jobs, except `cancel-unneeded-pr-runs.yml`, described below. The Release Drafter (`release-notes.yml`) does not react to pull requests: the action it pins cannot label them, and it builds the draft from merged pull requests, so it runs on pushes to a release branch. Marking a draft ready for review starts CI (the workflows list the `ready_for_review` trigger type, which is not a default). Labels and the draft flag are read when a run starts, so set them before pushing; adding `run ci` or removing `no ci` takes effect on the next push, or when the draft is marked ready, while adding `no ci` cancels the runs in flight (see below). A push to a draft, or to a `no ci` pull request, still cancels the run in flight for that pull request, as every push to a pull request or a branch does through the concurrency groups of the test workflows; the run that replaces it does nothing. A new workflow with a `pull_request` trigger lists the same `types` as its siblings and gates its jobs the same way.
- Merging a pull request, or labelling it `no ci`, cancels its runs in flight: `cancel-unneeded-pr-runs.yml` cancels the queued, pending and in-progress `pull_request` runs of every open pull request labelled `no ci`, and on a push to a release branch also those of each pull request the pushed commit merged that were created before the merge. A run is kept while an open pull request not labelled `no ci` has the same head commit, and the runs of a merged pull request labelled `run ci` are kept too: on a release branch below the default, the push after the merge builds without the tests, so the tests the label asked for on the pull request are the only ones the change gets there, and a late failure still calls for a follow-up fix. The workflow runs on every push to a release branch and when a pull request is labelled `no ci`, but a `pull_request` run from a fork gets a read-only token that cannot cancel runs, so labelling a fork's pull request skips the job, and that pull request's runs are cancelled by the next push to a release branch. For the same reason merges are found from the push rather than from the pull request being closed. It lists the unfinished `pull_request` runs of the repository once per sweep, not once per pull request, to spare the `GITHUB_TOKEN` rate limit.
- A push that changes a pull request dismisses the approvals given before it: `dismiss-stale-reviews.yml` dismisses every approval that was given to another commit than the head of the pull request. GitHub itself moves an approval to the new head after a push that leaves the diff of the pull request as it was, such as a rebase or a merge of the base branch, so those approvals are kept. The release branches do not require pull requests, so GitHub's own stale-review setting, which is part of that requirement, is not available. The workflow reacts to the Code Style workflow being requested for a pull request (`workflow_run`), not to the pull request, because a `pull_request` run from a fork gets a read-only token that cannot dismiss a review; it therefore runs from the default branch, also for a draft or a pull request labelled `no ci`, and it never checks out the pull request. Renaming the Code Style workflow, or dropping its `pull_request` trigger, stops it. One approval GitHub has not moved is still kept: one that only update merges separate from the head. GitHub does not move an approval over a merge of the base branch that had conflicts, because resolving them changes the diff of the pull request, so the workflow repeats each merge (`git merge-tree` in a bare repository, on the history of the head and of the base branch, fetched without trees or file contents, so that git picks the merge bases as a merge of its own would, also when there are more than one, with the attributes of the pull request's side; nothing of the pull request is checked out or run, and no merge driver is configured) and keeps the approval when every commit after the approved one has two parents, the second a commit of the base branch, and differs from the merge git makes by itself only inside the conflicts git could not merge: every file it changes is a conflicted one, with its mode and every line outside the conflict markers as git wrote them, and each conflict is resolved as a whole, the way git offers to: the pull request's side, the base branch's side, or both sides one after the other. A merge that changes any other line, that leaves conflict markers in a file, that resolves a conflict any other way (a renumbered heading, lines picked from both sides, a line repeated or written by hand), that leaves a conflict git writes without markers (a binary file, a file deleted on one side, a submodule) as anything but one side's exactly, that merges another branch, or that follows an ordinary commit pushed after the approval dismisses it. A conflict of a type that ties several paths together (a file renamed two ways, a rename and a deletion, a file moved with a directory) cannot be judged file by file, so git's conflict messages are read and such a merge leaves the commits unchecked. A kept approval and the files whose conflicts were resolved go to the step summary, and the pull request gets one comment per merge naming them, since nobody reviewed the resolution; the comment's last line is a hidden marker with the merge, so the hourly run does not repeat it, and every run that comments on a pull request takes away all comments of a merge but its oldest, which two runs at once, or a run stopped after writing, can leave. The comments are written after the dismissals, and every request after the checks has until a minute before the job's timeout, so they cannot take the time the dismissals need. All the checks of a run come first, each approval with one deadline for them, then the dismissals, then the comments. Before dismissing an approval the workflow reads the review, the head and the base branch of the pull request again, the review at the very commit checked and the base branch at the very commit checked, and before each comment the head and the base branch, and leaves a pull request that moved while it was checked to the next run. A comment that fails leaves the others to be written, and one with more names than a comment holds names the rest in the step summary. The walk over the merges goes back to the approved commit however many merges there are; only time bounds it, two minutes for one approval and seven for all of a run, so that the job always gets to the dismissals after it. A failed fetch is tried once more after a pause. A walk that runs out of time, whose fetch fails again, or whose git commands fail, dismisses the approval with a message saying the commits could not be checked, not that the pull request changed; within a run its answer is reused for every approval given to the same commit. For any other push the workflow compares no diff: an approval GitHub has not moved is dismissed unless its commit has the very tree of the head and the same merge bases with the base branch, as after a reworded commit or a rebase onto the same commit, so a push that only changes a space, moves an edit to another method, or changes the mode of a file dismisses it. The same files on top of newer commits of the base branch, taken in by a merge or a rebase, undo what those commits changed, so such an approval goes through the check of the merges like any other. GitHub starts no `pull_request` workflow for a commit whose message asks to skip them (`[skip ci]` and its variants) or for a pull request that conflicts with its base branch, so the workflow also looks at every open pull request once an hour (`schedule`); an approval can outlive such a push by at most that long. A manual run looks at every open pull request too and only reports, unless its `dry-run` input is cleared. The workflow itself only runs from the default branch, so its step is tested by `dismiss-stale-reviews-test.yml`, which runs `.github/scripts/test-dismiss-stale-reviews.sh` on a change of either, under the CI policy like every test (so on a pull request into a release branch below the default only with the `run ci` label): the script takes the step's script from the workflow file and runs it against small repositories, with a stand-in for `gh`. A change of the checks comes with a case there, one that fails without it.
- Every workflow that runs tests calls `.github/workflows/ci-policy.yml` as its first job, `policy`, and gates its test jobs (and the test steps of its build jobs) on `needs.policy.outputs.run-tests`. Never test `github.event.head_commit.message` in a workflow: a `pull_request` payload has no such field, so that test silently ran the tests on every pull request. The policy reads the head commit of the push, of the pull request, or of the dispatched branch, and matches the marker against the start of the message's first line. The read is retried with a growing pause; when it still fails, the tests run, as they did before the policy existed, and a warning annotation and the step summary say so, so an API outage costs runner time rather than a test result.
- The tests run by default only on the default branch and the release branches above it, and there a commit message starting with `[skip tests]` skips them. Everywhere else, that is on a release branch below the default (7.0.x, 7.1.x and 7.2.x while 8.0.x is the default) and on a pull request whose base is a side branch rather than a release branch, the tests run only on request: when the commit message starts with `[run tests]`, when the pull request carries the `run ci` label, or when a manual run (`workflow_dispatch`) in `apache/grails-core` has its `run-tests` input ticked. Otherwise the run builds, and on a push publishes snapshots, without tests, exactly like a `[skip tests]` commit; a `[skip tests]` commit also wins over the label and the input. The label is the way to test a backport pull request without rewriting its head commit, and the input is how the commit a release is cut from gets tested (see RELEASE.md); both are read when the run starts. A marker anywhere but at the start of the first line is ignored. The rule follows the default branch: when a new one is promoted, the branches below it stop running tests by default without an edit. The older release branches are kept quiet on purpose: a backport lands as one push to the oldest branch and a merge-up to each branch above it, and its tests belong on the pull request, labelled `run ci`, not on every push after it. Side branches are unreviewed development work (see the review process in CONTRIBUTING.md); their tests run when the branch is proposed to a release branch. In a fork, where the runner time is the fork owner's and not the ASF's, a manual run runs the tests unless the commit message starts with `[skip tests]`.
- The jobs that run no tests (dependency validation, the build-without-tests steps, code style and build health) still run on every push to a release branch and on every non-draft pull request; RAT and CodeQL run on every push to a release branch and on every non-draft pull request into one, since their `pull_request` triggers list only release-branch bases. Only the `no ci` label, or a draft without `run ci`, stops them. The snapshot publish runs on every push to a release branch and on a manual run (the docs publish only on a push), never on a pull request. Only the default branch publishes its docs, to https://grails.apache.org/docs/snapshot; on every other release branch the `docs` job builds them and publishes nothing. The version folders, such as `docs/8.0.x`, are written only by releases. Each publish replaces the whole folder, so the branches would overwrite each other, and a publish that overlaps another fails. The rule follows the default branch, as it does for the tests.
- The publish jobs in `gradle.yml` (`publishGradle`, `publish`, `publishForge`, `verifyWrapper`, `docs`) run on `always()` and check the result of each job they need explicitly. The explicit checks are needed because the implicit `success()` check covers every job upstream, so a skipped test job would skip them although their own needs succeeded, which is what silently skipped the Forge and docs publish on every `[skip tests]` push. `always()` rather than `!cancelled()` because a newer push to the same branch cancels the run in flight: GitHub stops only the jobs whose `if` turns false, so the build and test jobs stop but a publish that has started completes, since an interrupted upload leaves the snapshot repository with modules from two commits. `publishGradle` waits for every build job (`buildGradle`, `buildForge` and `validateDependencies`), so a cancel that arrives before the builds have finished publishes nothing of that commit. A later cancel lets the publish jobs whose needs have already succeeded or been skipped run: on a run without tests that is the whole chain, and on a run whose tests are still running only `publishGradle`, because a cancelled test job fails the explicit checks of `publish` and of everything after it; a cancel after every test has passed lets the whole chain run as well. The replacing run is pending until the cancelled run has finished every job, so two publishes of the same branch never overlap, and it then publishes the newer commit over whatever the cancelled run published. A normal cancel (the Cancel button or `gh run cancel`) does not stop a running `always()` job either, so a publish stuck on a slow or failing upload, which the retry step around it lets run for hours, holds the run and the branch's concurrency group until it ends; force-cancel the run to stop it: `gh api -X POST repos/apache/grails-core/actions/runs/<run id>/force-cancel`. A job added after the tests follows the same pattern.
- A workflow that gains a test job gets `needs: [ policy ]` and `if: ${{ needs.policy.outputs.run-tests == 'true' }}` on that job; a workflow that gains a non-test job copies the label-and-draft `if` from its sibling jobs. In `gradle.yml`, a new test job also goes into the `needs` of `publish`, with a `success` or `skipped` check, and a new job that builds or validates without tests into those of `publishGradle`, with a `success` check; a job left out is not waited for, so a commit whose job failed or was cancelled is published anyway.

### Gradle caching

GitHub keeps about 10 GB of Actions cache per repository and evicts the least recently used entries. A run can restore entries only from its own branch and the default branch, and a pull request also from its base branch. The workflows are arranged around those two limits:

- The Gradle User Home is cached only by `gradle/actions/setup-gradle`, with its default provider. Do not add an `actions/cache` step for `~/.gradle`, `cache-disabled`, or `cache-provider: basic`; release verification is the one job left uncached on purpose.
- Every `setup-gradle` step is preceded by the local action `.github/actions/gradle-cache-policy` and takes `cache-read-only` from its `read-only` output. A job that fetches this repository with a sparse checkout must list `.github/actions` in it, or the action is not there to run. Do not write `true` or `false` there: the policy lives in that action, so changing it means editing one file on the oldest release branch and merging up.
- Only the core build job (`build` in `gradle.yml`) passes `cache-writer`, from the one matrix entry per OS flagged `cache_writer: true`. A new job or workflow never passes it.
- The action lets a writer save only on a push or dispatch, only on a branch whose major version is at least the default branch's, and, for Windows and macOS, only on that major's first branch (`x.0.x`). With 8.0.x as the default branch, 7.x never writes, Linux writes on every 8.x and 9.x branch, and Windows and macOS write on 8.0.x and 9.0.x. The rule follows the default branch: when a new one is promoted, older majors stop writing without an edit.
- A cache whose content is the same on every branch, such as the mongod download the embedded MongoDB tests run, is restored everywhere but saved only by a push to the default branch, whose entries every branch can read. Use separate `actions/cache/restore` and `actions/cache/save` steps for it, never the combined `actions/cache` step, which saves on every branch and pull request.

Why it is this way:

- When every job saved on every push (about 25 entries and 3.5 GiB per push on 8.x), the cache stayed over its limit and evicted entries within hours. Jobs then started with an empty Gradle User Home and downloaded everything, and a single transient "Could not find" from Maven Central or the Gradle plugin portal failed them. Gradle does not retry a "not found".
- Minor branches cannot read their major's entries, only the default branch's, so an older major's entries serve only the branch that wrote them. Writing them took space the active lines needed.
- `setup-gradle` restores the newest entry whose key starts with the job's id before it falls back to the newest entry for the OS. With many writers, the core `build` job restored the `buildForge` job's entry and lacked artifacts only the core build uses. One writer per OS leaves one candidate.
- A writer saves about 0.9 GiB per OS and branch, so the rule keeps the cache near 7 GiB.

## Branch Naming (Auto-Labels PRs)

| Prefix | Label |
|--------|-------|
| `fix/` | bug |
| `feat/`, `feature/` | feature |
| `docs/` | documentation |
| `chore/`, `refactor/`, `test/`, `ci/`, `perf/`, `build/` | maintenance |
| `deps/` | deps |

## Pull Request Guidelines

1. **Fork & branch** from the target release branch (e.g., `7.0.x`)
2. **Run relevant tests** before submitting, with caching enabled and without a routine clean or forced rerun; follow [Local Verification](#local-verification).
3. **Run affected code style checks**: use `:module:codeStyle` from the owning build.
4. **Check dependency health when relevant**: use `buildHealth` for dependency or classpath changes, or when requested, rather than for every commit.
5. **Review relevant reports**: fix failures in the scoped test, style and enabled analysis results. Run repository-conventions validation when applicable. A full aggregate run is not a prerequisite for every local commit.
6. **Verify regression coverage**: cover changed behavior and integration points. Expand the test scope when evidence warrants it, not merely to repeat completed verification.
7. **Squash commits** into a single meaningful commit message
8. **Reference issues** in PR description (e.g., "Fixes #1234")

### Review Process

| Change Type | Review Policy | Reviewers | Wait Period |
|-------------|---------------|-----------|-------------|
| Build/CI changes | Commit then Review | - | - |
| Documentation | Commit then Review (obvious fixes) | 1 minimum | - |
| Groovy/Spring dependency changes | Review then Commit | 2-3 required | 3 days (weekend) / 1 day (weekday) |
| Fixes that change a result on a maintenance or the next minor branch | Review then Commit | 2 required | - |
| All other changes | Review then Commit | 1 required | - |

See `CONTRIBUTING.md` for full details.

### Bug-fix scope

This section applies to a pull request that fixes, or sets out to fix, a bug or an issue. It does not apply to a pull request that adds a feature or other new functionality.

A fix for an issue that needs fixing soon, such as a regression in a release, should not wait on bugs that were already there. Contributors to an Apache project are volunteers: "All participants in ASF projects are volunteers" ([How the ASF works](https://www.apache.org/foundation/how-it-works.html)), and each has "the right to set your own priorities and do the work that scratches your own itch" ([Committers' FAQ](https://infra.apache.org/committers.html)). A review can suggest more work, but it cannot require it. A veto of a change needs "a technical justification showing why the change is bad" ([Apache Voting Process](https://www.apache.org/foundation/voting.html)), and a bug that was already there does not show that. The Incubator advises the same: "encourage developers by suggesting new related work they may like to volunteer to work on" ([Guide to Successful Community Building](https://incubator.apache.org/guides/community.html)). A bug fix that grows to cover every related case found in review collects new findings against the code added for those cases, and does not merge. Keep each fix to its own scope (see [Keeping a Bug Fix to Its Scope](CONTRIBUTING.md#keeping-a-bug-fix-to-its-scope)):

- **In scope:** the behavior the pull request claims to fix (its description and linked issue), any behavior that differs from the base branch because of the pull request (a regression), defects in the code the pull request adds, and the tests, documentation and upgrade notes for those.
- **Pre-existing:** anything that behaves the same on the base branch: the same bug through another argument, setting, query form, datastore or Hibernate version; a parity gap the base branch already has; a refactor or a "while you are there" fix.
- **Measure before you classify.** Run the reviewer's case on the base branch, not on an earlier commit of the pull request, and put the result in the reply. A finding is a regression only when the base branch behaves differently.
- **Only an in-scope finding or a regression is a condition of approval.** Reviewers label each finding as a regression, in scope, or pre-existing.
- **Expanding the scope is optional.** A reviewer can suggest that the pull request also takes on a pre-existing finding, but the suggestion never blocks approval and is never a reason to request changes. The author decides; by default the finding goes to an issue or to a separate pull request. Once a pre-existing finding has been answered with the base-branch result, it is not raised again as a blocker; a variant of it belongs in its issue.
- **Fixing an in-scope finding** should narrow or remove a mechanism the pull request added, not add a new one on top of it. When it would need new machinery, say so in the pull request and wait for the reviewers.
- **Exception:** a security fix covers the whole vulnerability it claims, including the other request paths to the same flaw.
- **Agents** sort every review finding into in scope, owned by another pull request, pre-existing, or not reproduced, before changing code. They implement the in-scope findings and list the others for the human with the base-branch result; they take on a pre-existing finding only when the human asks for it.
- **Agents that review a pull request** present a pre-existing finding as an optional suggestion and label it so. They never present it as a required change, a reason to request changes, or a condition of approval.

## Common Issues

| Problem | Solution |
|---------|----------|
| Out of memory | `export GRADLE_OPTS="-Dorg.gradle.jvmargs=-Xmx4G"` (a bare `-Xmx` there is ignored; `org.gradle.jvmargs` sizes the daemon) |
| Container missing | Use `-PskipTests` or install Docker/Podman |
| Flaky tests | Check static state pollution, ensure proper cleanup in tests |
| Cache issues | `./gradlew --rerun-tasks` |
| Deprecation details | `./gradlew <task> --warning-mode all` |


### Reporting Vulnerabilities

Please see the page of the [ASF Security Team](https://www.apache.org/security/) for further information and contact information.

Security model: [SECURITY.md](./SECURITY.md) → [THREAT_MODEL.md](./THREAT_MODEL.md). Agents that
scan this repository should consult `SECURITY.md` and the linked `THREAT_MODEL.md` for the project's
threat model — in-scope / out-of-scope declarations, the security properties claimed and disclaimed,
and known non-findings — before reporting issues.

## Resources

- **Grails Guide**: https://grails.apache.org/docs/latest/guide/single.html
- **Groovy 5 Docs**: https://groovy-lang.org/documentation.html#all-versions (select latest 5.1.x)
- **Spock 2.4 Docs**: https://spockframework.org/spock/docs/2.4/all_in_one.html
- **GORM Docs**: https://grails.apache.org/docs/latest/grails-data/
- **Issues**: https://github.com/apache/grails-core/issues
- **Slack**: https://grails.slack.com
