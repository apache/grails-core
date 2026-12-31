---
name: grails-upgrade
description: Guide for upgrading Grails applications from Grails 9.x to Grails 10 and from one Grails 10 release to a later one, covering the changes of each Grails 10 release, the unified @GrailsPluginDescriptor plugin contract (plugin.json, capabilities, SemVer 2.0, @ConditionalOnGrailsEnv, @ConditionalOnPlugin, BeanRegistrar), Grails formats resolved with Spring MVC content negotiation, and the defaults that Grails 9 announced for Grails 10 for Spring JSON rendering, the JSON converter, Jackson request binding, Spring MVC exception handlers, response bodies, and the grails-xml module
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
- Migrating a Grails 9 plugin to the Grails 10 `@GrailsPluginDescriptor` contract.
- Reviewing a Grails 10 upgrade branch or pull request.
- Fixing tests, build failures, runtime failures, or behavior changes after moving from Grails 9.x to Grails 10.
- Fixing a request answered `406 Not Acceptable`, or in another format than on Grails 9, now that `grails.mime.negotiation.spring` resolves Grails formats with Spring MVC's content negotiation by default.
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
3. Migrate every plugin class (including an application's own) to `@GrailsPluginDescriptor` and upgrade third-party plugins to Grails 10 releases.
4. Run `./gradlew clean`, then compile and run the test suite.
5. Review the published upgrade guide section by section, confirming every item either does not apply or has been handled.

## Defaults Grails 9 Announced for Grails 10

The Grails 9 upgrade guide announces these defaults for Grails 10. The Grails 10 guide of the target version says which of them have changed; until it lists a setting, its default is the Grails 9 one. `grails.mime.negotiation.spring` has changed: see [Grails Formats Resolved with Spring MVC Content Negotiation](#grails-formats-resolved-with-spring-mvc-content-negotiation).

| Setting | What it governs | Grails 9 default | Announced for Grails 10 |
|---------|-----------------|------------------|-------------------------|
| `grails.web.rendering.json.spring` | JSON that `respond` writes, including validation errors as problems | `false` | `true` |
| `grails.converters.json.legacy` | `grails.converters.JSON`: `render ... as JSON`, `JSON.parse`, `request.JSON`, and `respond` while `grails.web.rendering.json.spring` is `false` | `true` | `false` |
| `grails.databinding.json.jackson` | JSON request bodies bound to command objects and domain classes | `false` | `true` |
| `grails.exceptionresolver.springHandlers` | Exceptions actions throw, resolved by Spring MVC `@ExceptionHandler` methods | `false` | `true` |
| `grails.controllers.responseBody` | The values of actions annotated `@ResponseBody`, written by Spring MVC as the body | `false` | `true` |
| `grails.mime.negotiation.spring` | `request.format`, `response.format`, `withFormat` and the format `respond` writes in, resolved with Spring MVC's content negotiation manager | `false` | `true`, changed in Grails 10 |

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

## One Plugin Contract

Every plugin, an application's own included, has to be changed: a Grails 9 plugin is not discovered by Grails 10.

- A plugin is a concrete `grails.plugins.Plugin` subclass annotated with `@grails.plugins.metadata.GrailsPluginDescriptor`. A `*GrailsPlugin` class without the annotation is not a plugin; a class that does not extend `Plugin` cannot be one.
- Move the metadata properties into the annotation as constants: `after` (was `loadAfter`), `before` (was `loadBefore`), `provides`, `requires`, `autoConfigurations`, `basePackages`, `observe`, `evict`, `watchedResources`, `providedArtefacts`, `pluginExcludes`, `grailsVersion` (defaults to the major line, e.g. `>=10.0.0-0`, enforced with SemVer 2.0 ranges), `name`. Move `environments` gating onto `@grails.compiler.beans.ConditionalOnGrailsEnv` on the `Plugin` class (`@ConditionalOnGrailsEnv(['development', 'test'])` or `@ConditionalOnGrailsEnv(exclude = 'production')`), and use `@ConditionalOnPlugin` / `@ConditionalOnMissingPlugin` for conditional plugin activation. `dependsOn` becomes a list of `'name'` or `'name:range'` SemVer 2.0 strings: `def dependsOn = [core: version]` is `dependsOn = ['core:${plugin.version}']`.
- Delete an `enabled` property: a plugin cannot be declared disabled (the annotation has no `enabled`); use Spring `@Conditional*` annotations on the `Plugin` class or leave it out with `grails.plugin.excludes`.
- An unmet `dependsOn`, unmet `requires` capability, or incompatible `grailsVersion` stops the application with one `PluginException` naming every plugin and missing, wrong-version, failed, excluded or other-environment dependency (Grails 9 logged at ERROR and ran without the plugin). A version range on a plugin without a version (compiled outside a build, e.g. in a test source set) is unmet too: depend on it by name alone. `grails.plugin.excludes` no longer drops the dependents of an excluded plugin: list them too. `grails.plugin.includes` still pulls in dependencies; a dependent of an evicted plugin still loads. `PluginDiscovery.hasFailedPlugin`/`getFailedPlugin`/`getFailedPlugins` and `GrailsPluginManager.getFailedPlugin`/`getFailedLoadPlugins` are removed.
- `doWithDynamicMethods` is removed (from `Plugin`, `GrailsApplicationLifeCycle`, `GrailsAutoConfiguration`, `GrailsPlugin` and the manager's `doDynamicMethods`): move its code into `doWithApplicationContext`, which runs plugin by plugin in plugin order, so declare `after`/`dependsOn` on a plugin whose dynamic methods you call there.
- `Plugin.artefacts` and `doArtefactConfiguration()` are removed: the compiler registers Groovy `ArtefactHandler`s in `META-INF/grails.factories`; register a Java one in `src/main/resources/META-INF/grails.factories` (`grails.core.ArtefactHandler=...`).
- `getTypeFilters()` (on `Plugin`, `GrailsPlugin` and the manager), `GrailsPlugin.getPropertySource()`, `GrailsPlugin.getPluginExcludes()` (read `PluginInfo.getDefinition().getPluginExcludes()`), `GrailsPluginManager.informOfClassChange(Class)`, `ProfilingGrailsPluginManager` and `PluginManagerLoader` are removed.
- `pluginExcludes` are artefact class-name patterns (`'com/example/demo/**'`); source-path patterns such as `'grails-app/views/error.gsp'` are compilation errors - delete them and exclude files from the `jar` task instead.
- `grails.plugins.metadata.GrailsPlugin`, `GrailsVersionUtils.getPluginName(Class)` and `getPluginVersion(Class)` are removed; use `pluginManager.getPluginForClass(type)`, which finds the plugin whose descriptor lists the class.
- Delete `version` (the project version is used), `title`, `author`, `authorEmail`, `description`, `documentation`, `license`, `organization`, `developers`, `issueManagement`, `scm` and `profiles` (nothing reads them; the POM from `grailsPublish` carries them).
- Replace closure-valued hooks (`def onChange = { event -> }`) and untyped `Map<String, Object>` plugin lifecycle methods (`onChange(Map)`, `onConfigChange(Map)`, `onStartup(Map)`, `onShutdown(Map)`) with the strongly-typed `Plugin` methods (`onChange(ResourceChangeEvent)`, `onConfigChange(ConfigChangeEvent)`, `onStartup(PluginStartupEvent)`, `onShutdown(PluginShutdownEvent)`). `Plugin` no longer implements `GrailsApplicationLifeCycle`.
- `doWithSpring` is removed from plugins, both `Closure doWithSpring()` and `doWithSpring(BeanBuilder)`; a plugin declaring either fails to compile. Move its beans: a class with a supplier, scope, `primary` or `lazy` goes to `beanRegistrar()` (`registry.registerBean(name, Type) { spec -> spec.supplier { ... } }`); an abstract parent (`bean.parent`), alias (`springConfig.addAlias`), `bean.autowire = 'byName'`, `ref(...)` property values, factory bean/method, destroy method or inner bean goes to a `BeanDefinitionRegistryPostProcessor, PriorityOrdered` (`Ordered.HIGHEST_PRECEDENCE`) that `beanRegistrar()` registers (`registry.registerBean(name, Type) { it.infrastructure().supplier { ... } }`), using `GenericBeanDefinition` (`setParentName`, `setAbstract`, `setAutowireMode`, `setFactoryBeanName`/`setFactoryMethodName`, `setDestroyMethodName`), `RuntimeBeanReference`, `ManagedList`/`ManagedMap` and `registry.registerAlias`; compile-time beans go to a `beans` block or declared `autoConfigurations`.
- Plugin beans still register before Spring Boot auto-configuration (`@ConditionalOnMissingBean` backs off), in plugin order: a later plugin replaces an earlier plugin's bean of the same name however either registers it. Declare `after`/`dependsOn` on the plugin whose bean you replace. A registrar bean also replaces a bean of the same name another plugin's `beans` block declares. Application `resources.groovy`/`doWithSpring` beans still win.
- Applications keep `doWithSpring` (moved from `GrailsApplicationLifeCycle` to `GrailsApplicationClass`); `GrailsApplicationLifeCycleAdapter` no longer has it. `GrailsPlugin.doWithRuntimeConfiguration`, `GrailsPluginManager.doRuntimeConfiguration` (both), `DefaultGrailsPluginManager.reloadPlugin`/`setParentApplicationContext` are removed. Tests apply a plugin's beans with `defineBeans(plugin)` (registrar plus its post-processors), `getIncludePlugins()`, or `GrailsPluginTestRunner`.
- The compiler writes `META-INF/grails/plugins.imports` and `META-INF/grails/plugins/<name>/plugin.json` (JSON Schema at `META-INF/grails/plugin-descriptor.schema.json`) beside the classes, and copies `grails-app/conf/plugin.yml` (or `plugin.groovy`) to `META-INF/grails/plugins/<name>/`. Precompiled plugin GSP views list themselves in `META-INF/grails/plugins/<name>/views.properties`. Update shadow/fat-jar rules or resource lookups that assumed `META-INF/grails-plugin.xml`, a root `plugin.yml` or `gsp/views.properties`; merge `plugins.imports` lines when combining jars.
- `META-INF/grails-plugin.xml` is not written, published or read. A broken descriptor, or one naming a missing or non-`Plugin` class, stops the application from starting. So does a jar with a `META-INF/grails-plugin.xml` and no `META-INF/grails/plugins.imports` (a plugin built for Grails 9 or earlier): the error names the jar; replace it with the plugin's Grails 10 build or drop it.
- A Java plugin adds `grails-core` to `annotationProcessor` so its descriptor is written.
- One plugin order: a plugin comes after its `dependsOn`, `requires` capability providers, and `after` plugins and before its `before` plugins; ties go by plugin name, never class path order; a circular order stops startup with a `PluginException` naming the circle. `PluginDiscovery.getPluginsInLoadOrder()` is removed (use `getPluginsInTopologicalOrder()`), and `GrailsPlugin.getLoadAfterNames()`/`getLoadBeforeNames()` are `getAfterNames()`/`getBeforeNames()`.
- Where two plugins provide the same config, message, view (precompiled, source or served by `GroovyPagesServlet`), static resource or URL mapping, the later plugin wins; the application still wins.
- `dependsOn` must be provided by a dependency of the project; move an ordering-only `dependsOn` to `after`. `verifyGrailsPlugins` (run by `check` in every application and plugin build) runs plugin discovery for development, test and production and fails the build on an earlier-Grails plugin jar, an unmet `dependsOn`/`requires`, an incompatible `grailsVersion`, or a circular order.
- The compiler orders a `beans` block's or declared `autoConfigurations` class by the plugin order and records them in `plugin.json` (and registers declared `autoConfigurations` in `AutoConfiguration.imports`); `@AutoConfigureAfter`/`@AutoConfigureBefore`/`@AutoConfiguration(after/before/afterName/beforeName)` naming another Grails plugin's auto-configuration is a compile error (use `after`/`before`); ordering against non-Grails Boot auto-configurations is kept.
- `GrailsPlugin.EVENT_ON_*` int constants, `getPluginPathCamelCase()`, and untyped `Map`-based event dispatch (`Plugin.on*(Map)`, `GrailsPlugin.notifyOfEvent(Map)`, `GrailsPluginManager.informObservers(String, Map)`) are removed: use `grails.plugins.event.PluginEventType` and typed lifecycle hooks (`onStartup(PluginStartupEvent)`, `onShutdown(PluginShutdownEvent)`, `onChange(ResourceChangeEvent)`, `onConfigChange(ConfigChangeEvent)`). Use `GrailsPluginTestRunner` (in `grails-testing-support-core`) for isolated plugin testing.
- Every loaded plugin is an `org.grails.plugins.DefaultGrailsPlugin`, whether found on the class path or registered directly; `BinaryGrailsPlugin` and `AbstractGrailsPlugin` are removed, so replace `instanceof BinaryGrailsPlugin` with `instanceof DefaultGrailsPlugin`.
- `PluginDescriptor` and `PluginMetadata` are removed: `org.apache.grails.core.plugins.PluginInfo` holds the `PluginDefinition`, plugin class, descriptor resource and configuration.
- `GrailsPlugin.getInstance()` is removed (use `getPluginInstance()`, typed `Plugin`), as are `refresh()`, `getProperties()`, `getDescriptor()`, `getPluginDir()`, `setDescriptor`, `setBasePlugin`, `addExclude`, `getEvictionNames()`, `Comparable` and `GrailsPluginInfo`; the public `Plugin.enabled` field, `GrailsPlugin.isEnabled()` and `PluginInfo.isEnabled()` are removed.
- Plugin sources are no longer compiled at run time: `PluginDiscovery.setPluginResources`/`getPluginResources`/`getDynamicPlugins`, the resource-taking `DefaultPluginDiscovery` constructors, `GrailsPluginManager.refreshPlugin` and `getUserPlugins` are removed; register compiled classes with `setPluginClasses` or `new DefaultPluginDiscovery(Class[])`.

## Grails Formats Resolved with Spring MVC Content Negotiation

`grails.mime.negotiation.spring` is `true` by default from Grails 10. `request.format`, `response.format`, `withFormat` and the format `respond` writes in are resolved with Spring MVC's content negotiation manager, so the `spring.mvc.contentnegotiation.*` settings apply to them, and the `format` parameter, URL extensions and the `grails.mime` settings of the `Accept` header decide what Spring MVC writes for an action too, such as a `ResponseEntity`. A Spring MVC endpoint, and Spring Security's filters before a URL mapping has matched a request, negotiate as before.

- Search `application.yml` and `application.groovy` for `grails.mime.negotiation.spring`. An application that set it to `true` on Grails 9 answers as it did; remove the setting. One that set it to `false` keeps the Grails rules.
- Where it is not set, check these answers, which change:
  - `Accept: */*, application/json` is the `json` format, where it was `all`: Spring MVC takes a more specific type ahead of a less specific one of equal quality, so `withFormat` runs the `json` block rather than its first.
  - A request that accepts no configured type, such as `Accept: image/png`, or whose `Accept` header Spring cannot read, such as `application/json;q=abc`, has no format: `response.format` and `response.mimeType` are `null`, and `respond` answers `406`. Code that reads either must allow for `null`.
  - A `format` parameter or URL extension no type is configured for is not acceptable, where Grails 9 answered in the first configured format.
  - A type with the `+json` or `+xml` suffix no configured type names, such as `application/merge-patch+json`, is the `json` or `xml` format, in `Accept` and in `Content-Type`, so data binding reads such a body as JSON.
  - The URL extension decides what Spring MVC writes for an action: `/book/show/1.json` of an action that returns a `ResponseEntity` is JSON whatever the `Accept` header asks for, and `/book/show/1.html` of one that returns a map is `406`.
- To keep the Grails 9 answers, set the setting to `false`:

  ```yaml
  grails:
      mime:
          negotiation:
              spring: false
  ```

The section "Opt Into Spring MVC Content Negotiation for Grails Formats" of the Grails 9 upgrade guide lists every kind of answer that changes.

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
- [ ] Every plugin class, the application's own included, is a `Plugin` subclass annotated with `@GrailsPluginDescriptor`, declares no metadata properties, and every plugin dependency is a Grails 10 build; no custom publishing, shadow jar or resource-lookup code references `META-INF/grails-plugin.xml` or a plugin's root `plugin.yml` / `gsp/views.properties`.
- [ ] Requests answered `406` or in another format than on Grails 9 have been checked against Spring MVC content negotiation, or `grails.mime.negotiation.spring: false` keeps the Grails rules.
- [ ] The test suite passes on the target Grails 10 version.
- [ ] The upgrade guide of the target version has been read section by section.

## Pitfalls to Avoid

- Do not skip a major version. An application on Grails 8 upgrades to the last Grails 9 release first, with the skill of that release.
- Do not leave an announced setting unset on the assumption that its default has not changed; check the upgrade guide of the target version.
- Do not use `javax.*` imports. Grails 10 continues the Jakarta baseline.
