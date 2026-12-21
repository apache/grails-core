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

## grails-docs-core

The engine that renders a user guide from AsciiDoc sources: the `PublishGuideTask` and `ConvertAsciidocTask`
Gradle tasks, the release dropdown (`CreateReleaseDropDownTask`, `FetchTagsTask`) and the Groovydoc link audit.

The engine carries no template of its own. A build that publishes a guide supplies one through the `template` input
of `PublishGuideTask`: a directory holding the `css`, `fonts`, `img`, `js` and `style` directories, with the page
templates `guideItem.html`, `section.html`, `referenceItem.html` and `layout.html` under `style`. The Grails guide is
laid out with the template of the `grails-doc-template` project of the core build.
