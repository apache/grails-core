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

<!-- omit in toc -->
# Contributing to Grails

First off, thanks for taking the time to contribute! ❤️

Grails is an open source project with an active community and we rely heavily on that community to help make Grails better. As such, there are various ways in which people can contribute to Grails. One of these is by [writing useful plugins](https://grails.apache.org/docs/latest/guide/plugins.html) and making them publicly available.

All types of contributions are encouraged and valued. See the [Table of Contents](#table-of-contents) for different ways to help and details about how this project handles them. Please make sure to read the relevant section before making your contribution. It will make it a lot easier for us maintainers and smooth out the experience for all involved. The community looks forward to your contributions. 🎉

> And if you like the project, but just don't have time to contribute, that's fine. There are other easy ways to support the project and show your appreciation, which we would also be very happy about:
> - Star the project
> - Talk about it on Social Media
> - Refer to this project in your project's readme
> - Mention the project at local meetups and tell your friends/colleagues
> - As an independent initiative, community members have set up an open collective for Apache Grails - https://opencollective.com/friends-of-grails. This initiative is designed to complement the Apache project and the many contributions we get from our great community and supporters.

<!-- omit in toc -->
## Table of Contents

- [I Have a Question](#i-have-a-question)
- [I Want to Write a Grails Plugin](#i-want-to-write-a-grails-plugin)
- [I Want To Contribute](#i-want-to-contribute)
  - [Reporting Bugs](#reporting-bugs)
- [Suggesting Enhancements](#suggesting-enhancements)
- [Your First Code Contribution](#your-first-code-contribution)
- [Contributions Using Generative AI Tooling](#contributions-using-generative-ai-tooling)
- [Improving The Documentation](#improving-the-documentation)
- [Code Style](#code-style)
- [Commit Messages](#commit-messages)
- [Choosing the Branch](#choosing-the-branch)
- [Change Review Process](#change-review-process)
- [Join The Project Team](#join-the-project-team)



## I Have a Question

> If you want to ask a question, we assume that you have read the available [Documentation](https://grails.apache.org/docs/latest/).

Before you ask a question, it is best to search for existing [Issues](https://github.com/apache/grails-core/issues) that might help you. In case you have found a suitable issue and still need clarification, you can write your question in this issue. It is also advisable to search the internet for answers first.

If you then still feel the need to ask a question and need clarification, we recommend the following:

- Ask a question on [Stack Overflow](https://stackoverflow.com/questions/tagged/grails).
- Chat with us on [Slack](https://grails.slack.com).
- If your question is due to a bug, open an [Issue](https://github.com/apache/grails-core/issues/new).
  - Provide as much context as you can about what you're running into.
  - Provide project and platform versions (nodejs, npm, etc), depending on what seems relevant.

## I Want to Write a Grails Plugin

[Grails Plugins](https://grails.apache.org/docs/latest/guide/plugins.html) are similar to a Grails Application project, but they include a plugin descriptor and package shared functionality for other Grails Applications to use.  More information can be found [here](https://grails.apache.org/docs/latest/guide/plugins.html#creatingAndInstallingPlugins).

## I Want to Contribute

> ### Legal Notice <!-- omit in toc -->
> When contributing to this project, you must agree that you have authored 100% of the content, that you have the
> necessary rights to the content and that the content you contribute may be provided under the project license.

### Reporting Bugs

<!-- omit in toc -->
#### Before Submitting a Bug Report

A good bug report shouldn't leave others needing to chase you up for more information. Therefore, we ask you to investigate carefully, collect information and describe the issue in detail in your report. Please complete the following steps in advance to help us fix any potential bug as fast as possible.

- Make sure that you are using the latest version.
- Determine if your bug is really a bug and not an error on your side e.g. using incompatible environment components/versions (Make sure that you have read the [documentation](https://grails.apache.org/docs/latest/). If you are looking for support, you might want to check [this section](#i-have-a-question)).
- To see if other users have experienced (and potentially already solved) the same issue you are having, check if there is not already a bug report existing for your bug or error in the [bug tracker](https://github.com/apache/grails-coreissues?q=label%3Abug).
- Also make sure to search the internet (including Stack Overflow) to see if users outside of the GitHub community have discussed the issue.
- Collect information about the bug:
- Stack trace (Traceback)
- OS, Platform and Version (Windows, Linux, macOS, x86, ARM)
- Version of the interpreter, compiler, SDK, runtime environment, package manager, depending on what seems relevant.
- Possibly your input and the output
- Can you reliably reproduce the issue? And can you also reproduce it with older versions?  Sample projects always are the best at investigating bugs.

<!-- omit in toc -->
#### How Do I Submit a Good Bug Report?

> You must never report security related issues, vulnerabilities or bugs including sensitive information to the issue tracker, or elsewhere in public. Instead, sensitive bugs must be sent by email to security@grails.org.

Grails uses GitHub to track issues in the [core framework](https://github.com/apache/grails-core/issues) and documentation.  If you run into an issue with the project:

- Open an [Issue](https://github.com/apache/grails-core/issues/new).
- Explain the behavior you would expect and the actual behavior.
- Please provide as much context as possible and describe the *reproduction steps* that someone else can follow to recreate the issue on their own. This usually includes your code. For good bug reports you should isolate the problem and create a reduced test case.
- Provide the information you collected in the previous section.

Once it's filed:

- The project team will label the issue accordingly.
- A team member will try to reproduce the issue with your provided steps. If there are no reproduction steps or no obvious way to reproduce the issue, the team will ask you for those steps and mark the issue as `info: need review`. Bugs with the `info: need review` tag will not be addressed until they are reproduced.
- If the team is able to reproduce the issue, it will be marked `status: acknowledged`, as well as possibly other tags (such as `type: critical`), and the issue will be left to be [implemented by someone](#your-first-code-contribution).


### Suggesting Enhancements

This section guides you through submitting an enhancement suggestion for Grails, **including completely new features and minor improvements to existing functionality**. Following these guidelines will help maintainers and the community to understand your suggestion and find related suggestions.

<!-- omit in toc -->
#### Before Submitting an Enhancement

- Make sure that you are using the latest version.
- Read the [documentation](https://grails.apache.org/docs/latest/) carefully and find out if the functionality is already covered, maybe by an individual configuration.
- Perform a [search](https://github.com/apache/grails-core/issues) to see if the enhancement has already been suggested. If it has, add a comment to the existing issue instead of opening a new one.
- Find out whether your idea fits with the scope and aims of the project. It's up to you to make a strong case to convince the project's developers of the merits of this feature. Keep in mind that we want features that will be useful to the majority of our users and not just a small subset. If you're just targeting a minority of users, consider writing an add-on/plugin library.

<!-- omit in toc -->
#### How Do I Submit a Good Enhancement Suggestion?

Enhancement suggestions are tracked as [GitHub issues](https://github.com/apache/grails-core/issues).

- Use a **clear and descriptive title** for the issue to identify the suggestion.
- Provide a **step-by-step description of the suggested enhancement** in as many details as possible.
- **Describe the current behavior** and **explain which behavior you expected to see instead** and why. At this point you can also tell which alternatives do not work for you.
- **Explain why this enhancement would be useful** to most Grails users. You may also want to point out the other projects that solved it better and which could serve as inspiration.

### Your First Code Contribution

<!-- omit in toc -->
#### Environment Setup

##### 1. Forking the Code
One of the benefits of [GitHub](https://github.com) is the way that you can easily contribute to a project by [forking the repository](https://help.github.com/articles/fork-a-repo/) and [sending pull requests](https://help.github.com/articles/creating-a-pull-request/) with your changes.  Please see GitHub's guides on how to create a fork and submit that fork.  For easier illustration, the remainder of this document will use the `grails` repositories, but when working locally you should use your own fork.

##### 2. Tool Setup

If you're interested in contributing fixes and features to any part of grails, you will have to learn how to get hold of the project's source, build it and test it with your own applications. Before you start, make sure you have:

* A git client
* An Editor such as [IntelliJ](https://www.jetbrains.com/idea/)
* A JDK (17 or higher)
* A container runtime

Once you have the pre-requisite packages installed, the next step is to download the Apache Grails source code, which is
hosted at [GitHub](https://github.com/apache/grails-core). This is a simple case of cloning the repository you're
interested in. For example, to get the core framework run:

    git clone https://github.com/apache/grails-core.git

This will create a `grails-core` directory in your current working directory containing all the project source files.
The next step is setting up the JDK to use. Grails makes use of [SDKMAN!](https://sdkman.io/) for easy JDK setup. Each
Grails project should have a `.sdkmanrc` in it's root directory. Change to the `grails-core` directory and install the
preferred JDK by issuing the command:

    sdk env .

##### 3. Building the Code

To build the code, without tests, simply run:

    ./gradlew build -PskipTests

If you encounter out of memory errors when trying to run the build, try adjusting Gradle build settings. For example:

    export GRADLE_OPTS="-Xms2G -Xmx5G"

Please note that a valid container runtime is required to run Grails Tests. The example above omits the tests so the
build will pass.

<!-- omit in toc -->
#### Testing Your Change

Grails has test coverage in the form of `unit`, `integration`, and `functional` tests.

To force a full run of the full suite of tests in `grails-core` execute:

    ./gradlew build --rerun-tasks

Check the test results & verify that the build completes successfully.

##### Advanced Troubleshooting
Sometimes it's useful to debug your local application to see what's going wrong.  Instead of using `./gradlew bootRun` use:

    ./gradlew bootRun --debug-jvm

By default, Grails forks a JVM to run the application. The `-debug-jvm` argument causes the debugger to be associated with the forked JVM.  You can then attach your debugger as proceed as normal.

## Contributions Using Generative AI Tooling

Contributions prepared with the help of generative AI tools are permitted, but the same quality, completeness, and attribution standards apply as for any other contribution. The submitter is fully responsible for the content of the pull request regardless of whether AI tooling was used.

Before submitting an AI-assisted contribution:

- **Comply with the [Apache Software Foundation's policy on generative tooling](https://www.apache.org/legal/generative-tooling.html).** Ensure that generated content is free of licensing or attribution issues and that you have the right to contribute it under the Apache License 2.0.
- **Attribute AI usage.** Indicate in the pull request description if generative AI tooling was used and how, so reviewers have the context they need.
- **Use a capable model.** Generated contributions must meet the project's quality bar. Low-effort output from weaker models that requires reviewers to finish the work is not acceptable.
- **Read, understand, and verify the output.** Do not submit code, tests, or documentation that you have not reviewed yourself. You are accountable for every line.

Pull requests prepared with AI tooling must also meet the following expectations — these are the most common reasons AI-assisted contributions are rejected:

- **Linked to an approved issue.** The PR must reference an existing issue that has been acknowledged or approved by the project team. Speculative or unsolicited AI-generated work without an approved issue will be closed.
- **Complete scope.** The PR must fully address the linked issue. Partial implementations, scaffolding without working behavior, or "starter" PRs expecting maintainers to finish the work will be closed.
- **Focused change.** Submit a single, focused change per PR. Do not include unrelated refactors, mass reformatting, or style-only churn generated as a side effect of the AI's output.
- **Tests included.** Behavior introduced or modified must be covered by new or updated tests that exercise the change through public APIs. See [Testing Your Change](#testing-your-change).
- **Documentation included.** User-facing changes must include matching updates to the Grails Guide, including the *What's New* and *Upgrade Notes* sections where applicable. See [Improving The Documentation](#improving-the-documentation).
- **Code style compliance.** Run `./gradlew codeStyle` locally and resolve violations before opening the PR.
- **Targets the correct branch.** Respect the branch policy in [Choosing the Branch](#choosing-the-branch) (maintenance branches accept bug fixes only; the next minor branch accepts features without breaking APIs; the next major branch accepts breaking changes), including the rules for [fixes that change a result](#fixes-that-change-a-result).

Pull requests that appear to be auto-generated, incomplete, unrelated to an approved issue, or otherwise inconsistent with the project's standards may be closed without review so maintainers can focus on reviewed and planned work. See the [Pull Request Template](.github/PULL_REQUEST_TEMPLATE.md) for the full contributor checklist.

### Improving The Documentation

There are many aspects to [Grail's documentation](https://grails.apache.org/docs/)
- [API](https://grails.apache.org/docs/latest/api/) documentation in the code itself via javadoc & groovydoc.
- [The Grails User Guide](https://grails.apache.org/docs/latest/guide/single.html) from the `grails-doc` project in this
  repository.
- Various how-to [Guides](https://guides.grails.org/index.html) from
  the [grails-guides](https://github.com/grails-guides) Organization.

<!-- omit in toc -->
#### <u>Improving the User Guide</u>
The user guide is written using [Asciidoctor](https://asciidoctor.org/docs/user-manual/). The simplest way to contribute fixes is to simply click on the "Improve this doc" link that is to the right of each section of the documentation.

This will link to the GitHub edit screen where you can make changes, preview them and create a pull request.

<!-- omit in toc -->
#### <u>Building the Guide</u>

If you want to make significant changes, such as changing the structure of the table of contents etc. then we recommend
you build the user guide. The source files can be found in the `grails-doc/src/en/guide` directory. Whilst the Table of
Contents (TOC) is defined in the `grails-doc/src/en/guide/toc.yml` file.

Each YAML key points to a Asciidoc template. For example consider the following YAML:

    introduction:
    title: Introduction
    whatsNew:
    title: What's new in Grails 3.2?
    ...

The `introduction` key points to `grails-doc/src/en/guide/introduction.adoc`. The `title` key defines the title that is
dislayed in the TOC. Because `whatsNew` key is nested underneath the `introduction` key it points to
`grails-doc/src/en/guide/introduction/whatsNew.adoc`, which is nested in a directory called `introduction`.

Essentially, using the `toc.yml` file and the directory structure you can manipulate the structure of the user guide.

To generate the documentation run the `publishGuide` in the `grails-doc` task:

    ./gradlew :grails-doc:publishGuide -x aggregateGroovydoc

NOTE: In the above example we skip the `aggregateGroovydoc` task to speed up building of the guide, otherwise all
Groovydoc documentation will be built too!

Once the guide is built simply open the `grails-doc/build/original-guide/index.html` file in a browser to review your
changes.

## Code Style

Grails has a limited set of code styles enforced by Checkstyle (for Java) and CodeNarc (for Groovy).
To check compliance with the code styles, run the `codeStyle` Gradle task.

### Commit Messages

Grails makes use of [Release Drafter](https://github.com/release-drafter/release-drafter) to draft its release notes so
commit messages are important. They should follow the project's rules. While a change can be incrementally made under
many commits, pull requests should be squashed into a single, meaningful commit message.

### Continuous Integration

Every push and pull request runs the GitHub Actions workflows, and runner time is shared with every other Apache
project, so two controls limit what runs:

* A draft pull request runs no workflow unless it carries the `run ci` label; marking it ready for review starts CI.
  A pull request labelled `no ci` runs no workflow at all, draft or not. Labels are read when a push arrives, so add
  `run ci` (or remove `no ci`) and then push, or mark the draft ready, to get a run. Pushing to a draft still cancels
  the run in flight for it, as every push to a pull request does.
* Adding `no ci` to a pull request cancels the runs it has in flight, and merging a pull request into a release branch
  cancels the runs started before the merge, unless the pull request is labelled `run ci`: on an older release branch
  the push after the merge does not run the tests, so the tests the label asked for are left to finish. A pull request
  from a fork gets a read-only token, so its runs are cancelled by the next push to a release branch instead of at
  once when it is labelled.
* The tests run by default only on the default branch and the release branches above it. Elsewhere, that is on an
  older release branch such as `7.0.x` while `8.0.x` is the default, and on a pull request whose base is a side
  branch rather than a release branch, a push or pull request builds without running the tests unless asked: a
  commit message starting with `[run tests]`, or the `run ci` label on the pull request, runs them. On the default
  branch and above, a commit message starting with `[skip tests]` skips them, and it does so even with the label.
  The marker is read from the first line of the head commit's message. A manual run (`workflow_dispatch`) of a
  workflow in `apache/grails-core` follows the same rule unless its `run-tests` input is ticked; in your own fork
  it runs the tests unless the commit message starts with `[skip tests]`.
* When the tests run, the pull request gets a comment, updated as the workflows finish, with the memory of the test
  JVMs of every `Test` task and of the Groovy and Java compilers of every build in every CI job, compared with the
  latest run on the target branch: the heap left after garbage collection against the heap limit (`maxHeapSize` of a
  test task, the 2 GiB of a compiler daemon), the peak, the metaspace and the footprint, the largest increase first. 🔴
  marks a row at 90 % of its heap limit or more, 📈 one that grew notably; these limits are what test suites and
  compilations keep outgrowing, so check those rows before asking for a review. The step summary of each run's Test Memory Report job
  has the same tables, with every task. To measure on your machine, run a test or compile task with `-PtestMemoryReport` (and
  `--rerun`), then `.github/scripts/test-memory-report.sh collect local build/test-memory.json` and
  `.github/scripts/test-memory-report.sh render build/test-memory.json`. The "Test memory report" section of
  `AGENTS.md` explains every column.

### Choosing the Branch

Each release branch is named after the minor version it releases, such as `7.0.x`, `8.0.x` or `8.1.x`.

* A **maintenance branch** is a release branch whose minor version has been released, such as `7.0.x`, `7.2.x` and
  `8.0.x` once 7.0.0, 7.2.0 and 8.0.0 are out, as long as patch releases are made from it. It takes bug fixes only,
  with no new features and no API changes, and each release from it is the next patch version, such as 7.0.18 or
  8.0.1.
* The **next minor branch**, such as `8.1.x` until 8.1.0 is released, also takes features, as long as existing APIs
  keep working.
* The **next major branch**, such as `9.0.x` until 9.0.0 is released, can take breaking changes.

A release branch takes changes only while releases are still made from it. A change goes to the oldest release branch
it belongs on, and is merged up from there into every newer branch: a bug fix to the oldest release branch that has
the bug, a feature to the next minor branch, and a breaking change to the next major branch.

#### Fixes That Change a Result

The result of a call is what an application gets from it: the data a GORM call returns, counts, stores or deletes,
with any datastore, the output a view or a renderer produces, the values data binding sets, the action a URL maps to,
and the like.

A fix that makes a failing call work, or makes a call do what it asks for without changing its result, is a bug fix
like any other. So is a requested sort order that was ignored, unless the call returns only some of the rows it
matches, as with `max` or `offset`, `first` or `last`, `find` and the `findBy*` finders, or `maxResults` and
`firstResult` in a criteria query: then the sort decides which rows come back, and the fix changes a result.

Other fixes change the result of a call that works today, such as the rows a query returns, the rows an `updateAll`
changes or the JSON a domain class renders to, or make such a call throw. Applications may have been built on the
old result, and a patch release is often taken without reading its notes, so these fixes follow their own rules:

* **A regression.** A fix that restores the result of an earlier release goes to the oldest release branch that has
  the regression, and is merged up. That includes a Hibernate 7 result that differs from what Hibernate 5 returns for
  the same call.
* **A wrong result.** A fix that changes a long-standing result goes to the oldest release branch that has the bug
  when the old result contradicts what the call asks for, or what the same request returns through another API of the
  framework, and the documentation does not ask for it.
* **A wrong result that many applications get.** If such a fix changes the result of a kind of call that many
  applications run, and no other API of the framework returns the new result yet, it goes to the oldest release
  branch that has the bug behind a setting. The setting keeps the old result by default on the maintenance branches,
  is on by default from the next minor release, and is removed in the next major release. For example, a setting added
  while `8.1.x` is the next minor branch is off by default on `7.0.x`, `7.1.x`, `7.2.x` and `8.0.x`, and on by default
  from 8.1.0. When no minor release comes before the next major release, the next major release turns the setting on
  and the major release after it removes it. Each fix has a setting of its own, not a switch it shares with other
  fixes, so that an application that turns it on for one fix gets no other result changed in a later patch release. A
  fix that exists in more than one module, such as the same query in Hibernate 5 and Hibernate 7, reads the same key
  in each. When an application sets the setting to keep the old result, it logs a warning at startup that names the
  major release that removes the setting. An application that leaves the setting at its default gets no warning.
* **A result that can be defended.** When the old result can be defended, or it is unclear whether it can, the fix
  goes to the next major release. It can also go behind a setting as above, except that the setting keeps the old
  result by default until the next major release, which turns it on, and the major release after it removes it.
* **A security fix** follows the [ASF security process](https://www.apache.org/security/) and goes to the earliest
  supported version, whether or not it changes a result, and is reviewed under that process. The rest of these rules
  do not apply to it, except that a security fix that changes a result still adds the notes and the skill entry that
  the list below asks for.

A fix that changes a result on a maintenance branch or the next minor branch:

* has two reviewers (see [Change Review Process](#change-review-process)),
* says in its pull request description which results change, how an application gets the old ones, and whether the
  fix needs a setting, and why,
* adds a note to the release notes and to the upgrade guide section of the release that carries it, patch releases
  included, and the same entry to the upgrade skill, `grails-skills/upgrade/skills/grails-upgrade/SKILL.md`, as
  [its README](grails-skills/upgrade/README.md#keeping-it-current) describes,
* and, when it adds a setting, adds the setting to the one page of the guide that lists them all, Compatibility
  Settings (`grails-doc/src/en/guide/upgrading/compatibilitySettings.adoc`): what it changes, the release that added
  it, its default on each release line, the release that turns it on and the release that removes it. The upgrade
  notes link to that page. Merging the fix up neither turns the setting on nor removes it, so its author also opens
  an issue for each of those two steps, on the milestone of the release that makes the step. Each step adds its own
  note and updates the row.

A fix that goes only to the next major branch is a breaking change like any other there. It has one reviewer, and
its description, its note in the upgrade guide and its entry in the upgrade skill say which results change.

When the reviewers disagree about where a fix belongs, it goes to the dev@grails.apache.org mailing list, and to a
vote if that does not settle it.

When it is unclear whether a behaviour is a result, raise it on the dev@grails.apache.org mailing list before the
fix goes to a maintenance branch.

### Change Review Process

The Apache Grails project uses different review processes based on the change being made. We use both a
`Review then Commit` policy and a `Commit then Review` policy. These policies only apply to what we consider `protected`
branches - where a `protected` branch is a branch that will result in published code or tracks an Apache Grails release
version (i.e. 7.0.x is for the Apache Grails 7 release). Development will often occur in side branches without review
and the review will be performed at the time of merging those changes into a `protected` branch.

Concerning when a review is required for a `protected` branch:
* Build Related Changes - `Commit then Review`
   * Due to the build changes being related to GitHub workflows and not being able to test locally.
* Documentation Changes - obvious fixes should be allowed without review, otherwise only minimum 1 reviewer with `Commit then Review`
* Groovy or Spring Dependency Changes - `Review then Commit` and mandated waiting period
   * Reasoning: due to the impact of past Spring & Groovy upgrades, it often breaks the entire development chain.  These changes should not be merged without significant review.
   * Minimum # of Reviewers:  2 reviewers, preferred 3
   * Mandated Waiting Period: 3 days if over a weekend, 1 day if during the week.
* Fixes That Change a Result on a maintenance branch or the next minor branch - `Review then Commit` with 2 reviewers. See [Fixes That Change a Result](#fixes-that-change-a-result).
* Otherwise - `Review then Commit` with only 1 reviewer required. 

An approval covers the changes that were reviewed. When a later push changes a pull request, the approvals given
before it are dismissed automatically and the pull request has to be approved again; a rebase, or a merge of the base
branch, that leaves the changes of the pull request as they were keeps them. A merge of the base branch that had
conflicts keeps them too, as long as each conflict is resolved by keeping one side, the other, or both one after the
other, also with one empty line between them, and nothing outside the conflicts changes. Any other resolution, such as
a renumbered heading, lines picked from both sides or a line written by hand, dismisses them like any other change;
made in a commit of its own after the merge, it is at least easy to review again.
The pull request then gets a comment naming the files whose conflicts were resolved, for the reviewers to look at. A
dismissed approval does not block the merge button, so check the review state of a pull request before merging it.

#### Keeping a Bug Fix to Its Scope

This section applies to a pull request that fixes, or sets out to fix, a bug or an issue. It does not apply to a pull
request that adds a feature or other new functionality.

A fix for an issue that needs fixing soon, such as a regression in a release, should not wait on bugs that were
already there. Contributors to an Apache project are volunteers: "All participants in ASF projects are volunteers"
([How the ASF works](https://www.apache.org/foundation/how-it-works.html)), and each has "the right to set your own
priorities and do the work that scratches your own itch" ([Committers'
FAQ](https://infra.apache.org/committers.html)). A review can suggest more work, but it cannot require it. A veto of a
change needs "a technical justification showing why the change is bad" ([Apache Voting
Process](https://www.apache.org/foundation/voting.html)), and a bug that was already there does not show that. The
Incubator advises the same: "encourage developers by suggesting new related work they may like to volunteer to work
on" ([Guide to Successful Community Building](https://incubator.apache.org/guides/community.html)). A bug fix is
approved on the behaviour it claims to fix. A fix that takes on every related case a review finds collects new
findings against the code added for those cases, and does not merge.

* **In scope** are the behaviour the pull request claims to fix, in its description and its linked issue; any
  behaviour that differs from the base branch because of the pull request, which is a regression; defects in the code
  the pull request adds; and the tests, documentation and upgrade notes for those.
* **Pre-existing** is anything that behaves the same on the base branch without the pull request: the same bug
  through another argument, setting, query form, datastore or Hibernate version, a difference the base branch already
  has, a refactoring, or a fix made "while we are there".
* Before calling a finding a regression, run its case on the base branch, not on an earlier commit of the pull
  request, and put the result in the reply.
* Only an in-scope finding or a regression is a condition of approval.
* Expanding the scope is optional. A reviewer can suggest that the pull request also takes on a pre-existing finding,
  but the suggestion never blocks an approval and is never a reason to request changes. A review labels such a
  suggestion as optional, also when a tool or an agent helped write it. The author decides; by default
  the finding gets an issue or a separate pull request. Once it has been answered with the result on the base branch,
  it is not raised again as a blocker; a variant of it goes to its issue.
* A fix for an in-scope finding narrows or removes what the pull request added, rather than adding a new mechanism on
  top of it. When it would need new machinery, the author says so in the pull request and waits for the reviewers.
* A security fix covers the whole vulnerability it fixes, including other paths to the same flaw.

## Join The Project Team
For people willing to contribute more than an occasional pull request, consider joining our core team.  Inquire in the `questions` channel in slack to learn more.
