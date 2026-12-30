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

# Test selection example

A small Grails application that applies the unpublished test selection plugin
(`org.apache.grails.gradle.grails-test-selection`, see
[`grails-gradle/test-selection/README.md`](../../grails-gradle/test-selection/README.md)) in the root build of this
repository. The root project applies the aggregate plugin (`org.apache.grails.gradle.grails-test-selection-aggregate`),
which gives it the `testIndex`, `selectTests` and `testSelectionShadowReport` tasks. The whole build is one group, so
the index and the selection are in the root project's `build` directory.

Different changes select different tests:

| Change | Selects |
|---|---|
| `BookService` | the tests that execute it, unit and integration |
| `views/book/index.gsp` | the tests that execute `BookController` |
| `views/book/_summary.gsp` | the `BookController` tests, and through `author/show.gsp`, which renders it by absolute path, the `AuthorController` tests |
| `PriceFormatter` | `PriceFormatterTest` (a JUnit Jupiter test with a `@Nested` class) and `PricingServiceSpec` |
| a test class | that test class |
| a class only the first test class of a test JVM executes, such as code that runs while the application starts | every test of that test task |
| `grails-app/conf/**`, `UrlMappings` | everything |
| a new artefact under `grails-app`, such as a service or an interceptor | everything |
| this README alone | everything: a change of only ignorable files selects everything |

From the repository root:

```bash
# build the index from both test tasks
./gradlew :grails-test-examples-test-selection:test :grails-test-examples-test-selection:integrationTest -Pgrails.test.index

# select for a list of changed files (the checkout's own uncommitted work would otherwise be part of the change)
echo grails-test-examples/test-selection/grails-app/services/testselection/example/BookService.groovy > build/changed.txt
./gradlew selectTests -Pgrails.test.index.file=build/test-index.json -Pgrails.test.changedFiles=build/changed.txt

# run only what was selected
./gradlew :grails-test-examples-test-selection:test :grails-test-examples-test-selection:integrationTest \
    -Pgrails.test.selection=build/test-selection.json
```
