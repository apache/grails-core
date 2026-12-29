---
name: grails-upgrade
description: Guide for upgrading Grails applications from Grails 9.x to Grails 10 and from one Grails 10 release to a later one, covering the changes of each Grails 10 release and the defaults that Grails 9 announced for Grails 10 for Spring JSON rendering, the JSON converter, Jackson request binding, Spring MVC exception handlers, response bodies, and the grails-xml module
license: Apache-2.0
---

<!--
SPDX-License-Identifier: Apache-2.0

Licensed to the Apache Software Foundation (ASF) under one or more contributor license agreements; and to You under the Apache License, Version 2.0.
-->

## What I Do

- Guide upgrades of Grails applications from Grails 9.x to Grails 10.
- Guide upgrades from one Grails 10 release to a later one, with the changes of each release listed under that release.
- Turn the Grails 10 upgrade guide into a practical migration checklist.
- Check an application against the defaults that Grails 9 announced for Grails 10, before the upgrade changes them.
- Keep migration work focused on public application behavior, not internal Grails framework implementation details.

## When to Use Me

Activate this skill when:

- Updating an application to Grails 10.
- Updating a Grails 10 application to a later Grails 10 release.
- Reviewing a Grails 10 upgrade branch or pull request.
- Fixing tests, build failures, runtime failures, or behavior changes after moving from Grails 9.x to Grails 10.
- Setting `grails.web.rendering.json.spring`, `grails.converters.json.legacy`, `grails.databinding.json.jackson`, `grails.exceptionresolver.springHandlers` or `grails.controllers.responseBody` explicitly ahead of the upgrade.
- Deciding whether an application declares `grails-xml` itself.

## Which Parts Apply

Find the Grails version the application is on, the `grailsVersion` in its `gradle.properties`, and the version it is going to.

- From Grails 9.x: apply everything from [Upgrade Baseline](#upgrade-baseline) on, then every section of [Changes Within Grails 10 Releases](#changes-within-grails-10-releases) up to the target version.
- From an earlier Grails 10 release: apply the sections of [Changes Within Grails 10 Releases](#changes-within-grails-10-releases) for every release after the current version, up to and including the target version. The rest of this skill has already been applied.
- From Grails 8 or earlier: upgrade to the last Grails 9 release first, with the `grails-upgrade` skill of that release.

## Changes Within Grails 10 Releases

Each change is listed under the release that first carried it. A change that adds a configuration setting names the setting and its default. Where there is a way to keep the previous result, the entry gives it.

No Grails 10 release has changed anything after 10.0.0 yet.

## Primary Sources

Use the published Grails documentation as the source of truth before changing an application. The URLs below use `<version>`, which stands for the Grails 10 version the application is upgrading to, such as the `grailsVersion` in its `gradle.properties`; use `snapshot` for a snapshot version.

| URL | Use for |
|-----|---------|
| `https://grails.apache.org/docs/<version>/guide/upgrading.html#upgrading100x` | Main Grails 9 to Grails 10 upgrade guide |
| `https://grails.apache.org/docs/<version>/guide/upgrading.html#upgrading90x` | Grails 8 to Grails 9 upgrade guide, which announces the defaults Grails 10 changes |
| `https://grails.apache.org/docs/<version>/guide/upgrading.html#upgrading91x` | Grails 9.0 to Grails 9.1 upgrade guide, for an application that is not on the last Grails 9 release yet |
| `https://grails.apache.org/docs/<version>/guide/introduction.html#whatsNew` | Feature and platform overview |
| `https://grails.apache.org/docs/<version>/guide/introduction.html#dependencyUpgrades` | Platform dependency baseline |
| `https://grails.apache.org/docs/<version>/ref/Versions/Grails%20BOM.html` | Dependency versions of the Grails BOM |

Do not assume `https://grails.apache.org/docs/latest/` points at Grails 10. Check the version printed on the documentation.

## Upgrade Baseline

Grails 10 is in development. Read the guide of the target version for the changes that apply to the application.

With Hibernate 7 and Open Session in View enabled, Grails 10 adds the optional `hibernate.osiv.lazy` setting. Its default of `false` keeps eager session opening. Set it to `true` to open a session only when the request first needs that datasource. Check that the application can handle session setup failures on first use and that views can still load associations.

Verify these before touching application code:

- The application is on the last Grails 9 release, builds, and passes its tests there.
- The application starts on Grails 9 without `[DEPRECATED]` or `deprecated` warnings from Grails that it has not looked at.
- Every setting under [Defaults Grails 9 Announced for Grails 10](#defaults-grails-9-announced-for-grails-10) that the application depends on is set explicitly.

## Migration Workflow

1. Set the announced defaults explicitly on Grails 9, one at a time, and run the tests after each. Change the three JSON settings together.
2. Update `grailsVersion` in `gradle.properties`; let the Grails BOM manage dependency versions.
3. Run `./gradlew clean`, then compile and run the test suite.
4. Review the published upgrade guide section by section, confirming every item either does not apply or has been handled.

## Defaults Grails 9 Announced for Grails 10

The Grails 9 upgrade guide announces these defaults for Grails 10. The Grails 10 guide of the target version says which of them have changed; until it lists a setting, its default is the Grails 9 one.

| Setting | What it governs | Grails 9 default | Announced for Grails 10 |
|---------|-----------------|------------------|-------------------------|
| `grails.web.rendering.json.spring` | JSON that `respond` writes, including validation errors as problems | `false` | `true` |
| `grails.converters.json.legacy` | `grails.converters.JSON`: `render ... as JSON`, `JSON.parse`, `request.JSON`, and `respond` while `grails.web.rendering.json.spring` is `false` | `true` | `false` |
| `grails.databinding.json.jackson` | JSON request bodies bound to command objects and domain classes | `false` | `true` |
| `grails.exceptionresolver.springHandlers` | Exceptions actions throw, resolved by Spring MVC `@ExceptionHandler` methods | `false` | `true` |
| `grails.controllers.responseBody` | The values of actions annotated `@ResponseBody`, written by Spring MVC as the body | `false` | `true` |

- Search `application.yml` and `application.groovy` for each setting. One that is set keeps its value through the upgrade. One that is missing takes the new default once Grails 10 changes it.
- The three JSON settings change together, so that `respond`, `render ... as JSON`, `request.JSON` and data binding write and read JSON with the same mapper. Test them together.
- To keep the Grails 9 result, set the Grails 9 default explicitly.
- The Grails 9 guide also announces that the web starter and `grails-web-boot` stop bringing `org.apache.grails:grails-xml`, and that `@Resource` then defaults to JSON only. An application that serves XML, or uses `grails.converters.XML`, XML marshallers, XML data binding, `request.XML`, or the XML and Atom renderers, declares the module itself:

  ```groovy
  dependencies {
      implementation 'org.apache.grails:grails-xml'
  }
  ```

The `grails-upgrade` skill of the last Grails 9 release describes what each setting changes and how to check an application with it.

## HikariCP Is the Default Connection Pool

Without `dataSource.type`, Grails 10 selects HikariCP ahead of Tomcat JDBC Pool, where Grails 9 selected Tomcat JDBC Pool first.

- An application is affected when both are on the runtime classpath. HikariCP often arrives transitively, such as through `spring-boot-starter-jdbc`, so check with `./gradlew dependencies --configuration runtimeClasspath` rather than by reading `build.gradle`.
- Tomcat pool settings under `dataSource.properties` (and under each `dataSources.<name>.properties`), such as `maxActive`, `minIdle`, `maxWait`, `validationQuery` or `jdbcInterceptors`, are ignored by HikariCP without a warning.
- To keep Tomcat JDBC Pool, set `dataSource.type` (and the `type` of each additional data source) to `org.apache.tomcat.jdbc.pool.DataSource`.
- To move to HikariCP, remove `org.apache.tomcat:tomcat-jdbc` and set `maximumPoolSize`, whose default is 10 where Tomcat's `maxActive` is 100. Use `minimumIdle`, `connectionTimeout`, `maxLifetime` and `registerMbeans` (instead of `dataSource.jmxExport`).
- Search for `org.apache.tomcat.jdbc` in code and tests: a cast to the Tomcat data source fails on HikariCP.

## Hibernate 7 Load Events Are Published Only When Something Receives Them

`PreLoadEvent` and `PostLoadEvent` are published only when the domain class has a load callback or a listener would receive them. Grails defines the `applicationEventMulticaster` bean to know that.

- Ordinary listeners, including `@EventListener` methods and listeners added at runtime, need no change.
- An application that defines its own `applicationEventMulticaster` bean keeps it, and every load event is published.
- Check any `SmartApplicationListener` whose `supportsEventType` or `supportsSourceType` answer changes at runtime, and any application context class that overrides `publishEvent` to record every event.

## MongoDB Subqueries Carried Forward from Grails 9

Grails 10 includes the MongoDB subquery correction carried by Grails 9.0.0. An application that has already applied those upgrade notes needs no further change for it.

- `where { age > avg(age) }` and other comparisons against aggregate subqueries now run the subquery and compare its result; `inList` and `notIn` use the values it selects. Review queries that previously returned no rows or, for `!=` against an empty subquery, every row.
- Comparisons and membership follow SQL null semantics, including under negation. Unsupported forms fail with `InvalidDataAccessResourceUsageException`. A subquery runs on its own connection; use `withConnection` when it should use a named connection.
- `updateAll()` and `deleteAll()` run the subquery too and select the rows the corresponding read finds. In particular, `where { age != max(age) }.deleteAll()` previously deleted every row. See the `where` reference and the Grails 9 upgrade skill for the supported forms and limitations.

## Spring Security Core X.509 Entry Point Carried Forward from Grails 9

Grails 10 includes the Spring Security Core X.509 entry-point change carried by Grails 9.0.0. An application that has already applied those upgrade notes needs no further change for it.

- With `useX509` and the default `x509.continueFilterChainOnUnsuccessfulAuthentication` of `true`, a request that needs authentication and has no usable certificate (or a certificate that maps to no user) now receives a 302 redirect to `/login/auth` (`/login/authAjax` for Ajax) instead of a bare 403.
- To keep the 403 response, define `authenticationEntryPoint(Http403ForbiddenEntryPoint)` in `grails-app/conf/spring/resources.groovy` rather than setting `continueFilterChainOnUnsuccessfulAuthentication` to `false`. With `interceptUrlMap` or `Requestmap`, permit `/login/**`.

## Verification Checklist

- [ ] The application was on the last Grails 9 release, with its tests passing, before the upgrade.
- [ ] Every announced setting the application depends on is set explicitly.
- [ ] `grails-xml` is declared if the application serves or reads XML.
- [ ] Each data source uses the connection pool the application expects, with settings that pool has.
- [ ] The test suite passes on the target Grails 10 version.
- [ ] The upgrade guide of the target version has been read section by section.

## Pitfalls to Avoid

- Do not skip a major version. An application on Grails 8 upgrades to the last Grails 9 release first, with the skill of that release.
- Do not leave an announced setting unset on the assumption that its default has not changed; check the upgrade guide of the target version.
- Do not use `javax.*` imports. Grails 10 continues the Jakarta baseline.
