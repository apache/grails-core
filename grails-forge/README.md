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

# Grails Application Forge

[![Maven Central](https://img.shields.io/maven-central/v/org.apache.grails.forge/grails-forge-core.svg?label=Maven%20Central)](https://search.maven.org/artifact/org.apache.grails.forge/grails-forge-core)

Generates Grails applications.

Forge is itself built with Grails: `grails-forge-core` is a Grails plugin holding the feature catalogue, the
project generator and the templates, `grails-forge-web` is the Grails web application serving the hosted
generator's HTTP API, and `grails-forge-cli` is a Grails application without a web server that runs the
same generator from the command line. Both applications consume the framework the way a generated
application does, by Maven coordinates, so building Forge is also the first use of the Grails that was just
built. The `grails` launcher (`grails-cli`) assembles the CLI with the Grails shell CLI into one distribution.

The files the generator writes are rendered from GSPs under `grails-app/views/forge` of `grails-forge-core`
(and, for the CLI's code generation commands, of `grails-forge-cli`). Each page declares the model it is
rendered with and is compiled with its module, so a page that does not type check fails the build. The pages
are rendered by the GSP engine alone, without a web request, and declare `trimLogicLines="true"`: a line
holding only a scriptlet, a directive or a comment writes nothing, so the line breaks of a generated file are
the ones its page shows as text. A feature renders a page through `GspView.of(uri, model)`, written as a file
of the generated project by `GspTemplate`.

## Building

Forge is a separate Gradle build next to the framework build, run with its own wrapper from this directory:

```bash
$ ./gradlew build
```

The framework it consumes is substituted from the root build (`includeBuild('..')`), so a change to the
framework is visible here without publishing. Specs that build generated applications publish the framework to
`build/local-maven` first, which is why a first `test` run takes a while. To start the hosted generator locally
run `./gradlew :grails-forge-web:bootRun`; to run the CLI from this build, `./gradlew :grails-cli:installDist`
and use `grails-cli/build/install/apache-grails-bin/bin/grails-forge-cli`.

Use `-PskipForgeTests` to skip Forge tests and their local-Maven publication prerequisites.

## Installation

The CLI is a Java application distributed with Grails for Windows, Linux and macOS. Download it from the [releases page](https://github.com/apache/grails-core/releases). For installation see the [Grails documentation](https://grails.apache.org/docs/latest/guide/index.html#buildCLI).

The Forge CLI defaults to classpath application configuration (`spring.config.location=classpath:/`), so local `application.yml` and `config/` files are not loaded into the generator's context.

If you prefer not to install an application to create Grails applications you can do so with `curl` directly from the API:

```bash
$ curl 'https://latest.grails.org/demo.zip' -o demo.zip
$ unzip demo.zip -d demo
$ cd demo
$ ./gradlew run
```

Run `curl https://latest.grails.org/` for more information on how to use the API.

## UI

If you prefer a browser based user interface you can visit [Grails Forge](https://start.grails.org).

The user interface is [written in React](https://github.com/apache/grails-forge-ui/tree/main/app/launch) and is a static single page application. It lives at https://grails.apache.org/start/ (with `https://start.grails.org` redirecting there) and calls the Forge APIs at `latest.grails.org`, `apple.grails.org`, `pear.grails.org`, `banana.grails.org`, `cherry.grails.org`, `grape.grails.org`, `orange.grails.org`, `peach.grails.org`, `mango.grails.org`, `lemon.grails.org`, `lime.grails.org`, and `plum.grails.org`.

## API

The hosted generator answers `GET /` with a plain-text usage summary. Its OpenAPI description is derived from the application itself by the `grails-openapi` module, from the URL mappings and the controllers of `grails-forge-web` and the OpenAPI annotations they carry, and is served by springdoc with Swagger UI beside it.

API documentation for the production instance:

* [Swagger UI](https://latest.grails.org/swagger-ui/index.html)
* [OpenAPI document](https://latest.grails.org/v3/api-docs)
* [Plain-text usage](https://latest.grails.org/)

API documentation for the snapshot / development instance:

* [Swagger UI](https://snapshot.grails.org/swagger-ui/index.html)
* [OpenAPI document](https://snapshot.grails.org/v3/api-docs)
* [Plain-text usage](https://snapshot.grails.org/)

## Snapshots and Releases

Releases are published to SDKMan via the Release action on [Github Actions](https://github.com/apache/grails-core/actions).

A release is performed with the following steps:

* [Publish the draft release](https://github.com/apache/grails-core/releases). There should be already a draft release created, edit and publish it. The Git Tag should start with `v`. For example `v1.0.0`.
* [Monitor the Workflow](https://github.com/apache/grails-core/actions?query=workflow%3ARelease) to check it passed successfully.
* Celebrate!

## Distribution to AWS Elastic Beanstalk

The twelve Forge API slots run on AWS Elastic Beanstalk behind one shared application load balancer. The UI lives at `https://grails.apache.org/start/` (`https://start.grails.org` redirects there).

The API hosts are `latest.grails.org` plus eleven fruit hosts (`apple`, `pear`, `banana`, `cherry`, `grape`, `orange`, `peach`, `mango`, `lemon`, `lime`, and `plum` under `.grails.org`); the six legacy hostnames (`snapshot`, `next`, `next-snapshot`, `prev`, `prev-snapshot`, and `older`) also remain routed for compatibility. GitHub Actions authenticates to AWS through OIDC using the repository variable `AWS_FORGE_DEPLOY_ROLE_ARN`; it does not use static AWS access keys.

Deployments package the Grails 8 `grails-forge-web` Tomcat `bootJar` as `app.jar` in the `grails-forge-web-aws.zip` source bundle. The bundle also contains `Procfile` and `start.sh`. Analytics is not deployed.

For deployment, rollback, monitoring, and GCP decommissioning, see [AWS Elastic Beanstalk Deployment Runbook](docs/aws-elastic-beanstalk.md).
