---
name: grails-upgrade
description: Guide for upgrading Grails applications from Grails 9.x to Grails 10 and from one Grails 10 release to a later one, covering the changes of each Grails 10 release, Grails formats resolved with Spring MVC content negotiation, circular references between beans disallowed by default, and the defaults that Grails 9 announced for Grails 10 for Spring JSON rendering, the JSON converter, Jackson request binding, Spring MVC exception handlers, response bodies, and the grails-xml module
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
- Fixing a request answered `406 Not Acceptable`, or in another format than on Grails 9, now that `grails.mime.negotiation.spring` resolves Grails formats with Spring MVC's content negotiation by default.
- Setting `grails.web.rendering.json.spring`, `grails.converters.json.legacy`, `grails.databinding.json.jackson`, `grails.exceptionresolver.springHandlers` or `grails.controllers.responseBody` explicitly ahead of the upgrade.
- Deciding whether an application declares `grails-xml` itself.
- Fixing an application that fails to start, or a bean that cannot be created, because its beans depend on one another in a cycle, now that circular references are disallowed by default.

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

With Hibernate 5 or Hibernate 7, the optional `grails.gorm.hibernate.asyncBootstrap` setting, off by default, maps the domain classes on a thread of their own from when the Hibernate plugin registers its beans and builds each session factory on another thread. Before turning it on, check that no `mapping` or `constraints` block of a domain class, and neither `grails.gorm.default.mapping` nor `grails.gorm.default.constraints`, looks up a bean of the application context: with the setting they run before the beans exist.

The optional `grails.groovy.metaClassWarmup` setting, off by default, creates the Groovy metaclasses of the artefact classes on a few threads of their own while the application starts. The threads do not initialize the artefact classes, but reading their annotations, and those of the public methods of the services, controllers, tag libraries and other classes named as artefacts, initializes the enums named in the annotations' values. Before turning it on, check that no such enum has a static initializer that needs a class of the application whose own static initializer needs the enum, and that the `Application` class does not override `classes()`, `packageNames()` or `packages()` with code that needs a plugin to have been loaded: with the setting they are called before the plugins are loaded.

With the database migration plugin, the optional `grails.plugin.databasemigration.parseChangeLogsInBackground` setting, off by default, parses the change logs of a data source updated on start on a thread of their own from when the data source is created. Before turning it on, check that no Groovy change log looks up a bean of the application context or reads, other than as a change log parameter, what the application changes while it starts, and that no migration callback sets change log parameters for the change logs to be parsed with: with the setting the change logs are parsed while the beans are created, and before the callbacks run.

The optional `grails.spring.eventListeners.preCheck` setting, off by default, leaves out of Spring's search for `@EventListener` methods the beans whose classes declare none, and by default does not register the listeners of controllers, logging a warning for each. Before turning it on, move any `@EventListener` method of a controller to a service, or set `grails.spring.eventListeners.excludedArtefactTypes: []` to keep it registered.

The optional `grails.classScan.parallel` setting, off by default, reads the class files of the application's packages, and loads its artefact classes, on a few threads of their own while the application loads its plugins; the application registers the same artefacts in the same order. The threads do not initialize the classes, but reading their annotations initializes the enums named in the annotations' values, and the `Application` class is asked for its `packageNames()`, `packages()` and `limitScanningToApplication()` before the plugins are loaded. Before turning it on, check that no such enum has a static initializer that needs a class of the application whose own static initializer needs the enum, and that none of those methods of the `Application` class needs a plugin to have been loaded.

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

## GORM Beans From Auto-Configurations

GORM for Hibernate 5 and 7, GORM for MongoDB and GORM for Neo4j register their beans (such as `hibernateDatastore`, `sessionFactory`, `transactionManager`, `proxyHandler`, `mongoDatastore`, `mongo`, `mongoTransactionManager`, `neo4jDatastore`, `neo4jTransactionManager`, the beans of each additional Hibernate data source and of each data service) from an auto-configuration read only while their plugin (`hibernate`, `mongodb` or `neo4j`) is loaded, each only when the context has no bean of its name. GORM for Hibernate's is read first, so with GORM for MongoDB or GORM for Neo4j beside it, `transactionManager`, `grailsDatastoreEventPublisher` and `grailsDomainClassMappingContext` stay GORM for Hibernate's, as on Grails 9. The default `dataSource` bean is registered as before.

- Search the `Application` class and other configuration classes for an `@Bean` method, or a `beans` block bean, under one of these names. It is now the bean the application gets; on Grails 9 GORM's replaced it. Remove it where the application relied on GORM's.
- `resources.groovy` and the application's `doWithSpring` still replace GORM's beans, and still need bean definition overriding.
- A configuration class condition on one of these beans, by name or by type, such as `@ConditionalOnBean(name = 'sessionFactory')`, no longer sees them; test `@ConditionalOnGrailsPlugin('hibernate')` (or `'mongodb'`, `'neo4j'`) instead. A plugin's `beanRegistrar()` no longer sees them either; test `manager.hasGrailsPlugin('hibernate')` there. A `BeanDefinitionRegistryPostProcessor` that looks for them implements `Ordered`, not `PriorityOrdered`. The conditions of every other auto-configuration still see them.
- A unit test that includes a GORM plugin with `getIncludePlugins()` gets its beans from that auto-configuration: a unit test now reads the auto-configurations after the included plugins' beans, in the order Spring Boot reads them in an application.

## Auto-Timestamp Listener Factories and Bean Names

The datastores of GORM for Hibernate, MongoDB and Neo4j are given a factory bean that creates the `AutoTimestampEventListener` of each of their data sources and tenants: `hibernateAutoTimestampEventListenerFactory`, `mongoAutoTimestampEventListenerFactory` and `neo4jAutoTimestampEventListenerFactory`, each a `DefaultAutoTimestampEventListenerFactory` unless the application registers its own. The listener of the default Hibernate data source is the `hibernateAutoTimestampEventListener` bean, and `autoTimestampEventListener` is a name of it. GORM for Hibernate publishes `DatastoreInitializedEvent` once every singleton of the context exists, no longer while the datastore bean is created, so the datastores start with circular references disallowed, the Grails 10 default (see [Circular References Disallowed by Default](#circular-references-disallowed-by-default)).

- Search `application.yml` and `application.groovy` for a `beans` block that sets a property of `autoTimestampEventListener`, such as its `timestampProvider`. A property override names a bean, not an alias, so it no longer applies: set it on `hibernateAutoTimestampEventListener`, or give the provider to every data source with a `hibernateAutoTimestampEventListenerFactory` bean:

  ```groovy
  // grails-app/conf/spring/resources.groovy
  beans = {
      hibernateAutoTimestampEventListenerFactory(org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory) {
          timestampProvider = new MyTimestampProvider()
      }
  }
  ```

- Code that looks up or injects `autoTimestampEventListener` needs no change. A bean of the application named `autoTimestampEventListener` is kept, as before; to have the datastore use a listener class of the application's own, register a factory that creates it under the datastore's factory name.
- A listener of `DatastoreInitializedEvent` hears it once every singleton exists. A datastore that the application creates and gives the context itself, rather than registering it as a bean, publishes no such event.

## Circular References Disallowed by Default

Grails no longer sets `spring.main.allow-circular-references` to `true`; it is `false` unless the application sets it, as in Spring Boot, in the application and in its unit tests. The framework's and the shipped plugins' beans form no cycle, so only a cycle among the application's own beans, or those of a third-party plugin, is affected.

- Run the application and its tests. A cycle stops startup with Spring Boot's `APPLICATION FAILED TO START` report, `The dependencies of some of the beans in the application context form a cycle:`, followed by the bean names. Services and controllers are created when first needed, so a cycle between them can instead surface on first use as a `BeanCurrentlyInCreationException`: `Requested bean is currently in creation: Is there an unresolvable circular reference or an asynchronous initialization dependency?`.
- Search `beans` blocks, the application's, the plugins' and the unit tests', for beans declared with `.autowireByName()` that refer to each other: they are given each other once created, which needs circular references allowed.
- Search the services for pairs (or rings) that each declare the other as a property. Break the cycle by having one bean look the other up when it first needs it, through an `ObjectProvider`:

  ```groovy
  import org.springframework.beans.factory.ObjectProvider
  import org.springframework.beans.factory.annotation.Autowired

  class InvoiceService {

      @Autowired
      ObjectProvider<OrderService> orderServiceProvider

      void invoice(Order order) {
          orderServiceProvider.getObject().markInvoiced(order)
      }
  }
  ```

- Where the cycle cannot be removed yet, allow circular references again; this also applies to the unit tests:

  ```yaml
  spring:
      main:
          allow-circular-references: true
  ```

  `setAllowCircularReferences(true)` on the `GrailsApp`, or `allowCircularReferences(true)` on a `GrailsAppBuilder`, does the same in code; the property wins when both are set.
- An application that already sets the property keeps its setting; `allow-circular-references: false` can be removed.

## Unit Test Traits Keep the Test's Beans

Grails 9 registers the stand-ins of a unit test's context (`messageSource` and the others) only under a name nothing has registered. The web and domain class test traits now do the same with their own beans: the URL mappings holder, link generator, URL converter, locale resolver, GSP and view resolver beans of `ControllerUnitTest`, `TagLibUnitTest`, `InterceptorUnitTest`, `UrlMappingsUnitTest` and `JsonViewUnitTest`, and the datastore, `grailsDomainClassMappingContext`, constraints evaluator, `constraintRegistry` and `transactionManager` of `DataTest`. A bean the test registers under one of these names, however it registers it, is the one it gets. The URL mappings plugin's holder and link generator, the framework's GSP beans and the domain class plugin's mapping context and constraints evaluator are still replaced, now by removing them first. A mocked controller, service, interceptor or domain class is still the mock, and is registered once, or in place of the earlier one, when mocked again, so these tests start with `spring.main.allow-bean-definition-overriding: false`.

- Search unit tests for beans registered under one of these names, in a `beans` block, a configuration class, a class the test imports, `doWithSpring` or `beanRegistrar()`, that relied on the trait's bean replacing them. Remove the test's bean, or register it under another name, to get the trait's.
- A test that set `spring.main.allow-bean-definition-overriding: true` only for these traits can remove the setting.

## Custom Metaclasses

Each time Groovy creates a metaclass, it first looks for a custom one named `groovy.runtime.metaclass.<class name>MetaClass`; each lookup that finds nothing searches the whole class path, and an application creates thousands of metaclasses as it starts. Grails 10 turns the lookup off while an application runs, unless the class path has a `groovy.runtime.metaclass` package.

- Search the application, its plugins and its jars for classes in a `groovy.runtime.metaclass` package. Those in the application's sources, or in a jar with directory entries, as Gradle and Maven build them, keep working.
- One in a jar stored without directory entries is not seen: set `grails.groovy.customMetaClassLookup: true` to keep the lookup on.

## Artefact Maps Cannot Be Changed

`DefaultArtefactInfo` no longer copies the maps of an artefact type each time an artefact is registered, so registering the artefacts takes time in proportion to their number. The maps `getGrailsClassesByName()` and `getClassesByName()` return cannot be changed, as `ArtefactInfo` describes them, also right after an artefact is added and before `updateComplete()` is called.

- Search the application and its plugins for code that changes one of these maps. Register an artefact with `GrailsApplication.addArtefact` instead.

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
- [ ] Requests answered `406` or in another format than on Grails 9 have been checked against Spring MVC content negotiation, or `grails.mime.negotiation.spring: false` keeps the Grails rules.
- [ ] An `@Bean` method or `beans` block bean named like a bean of GORM for Hibernate, MongoDB or Neo4j is meant to replace it.
- [ ] No `beans` block of the configuration sets a property of `autoTimestampEventListener`; it names `hibernateAutoTimestampEventListener` or the factory bean instead.
- [ ] No unit test relies on a testing trait replacing a bean the test registers under the name of one of the trait's beans.
- [ ] The application and its tests start with circular references disallowed, or the application sets `spring.main.allow-circular-references: true` for a cycle it cannot remove yet.
- [ ] A custom metaclass in a jar stored without directory entries has `grails.groovy.customMetaClassLookup: true` to keep it.
- [ ] The test suite passes on the target Grails 10 version.
- [ ] The upgrade guide of the target version has been read section by section.

## Pitfalls to Avoid

- Do not skip a major version. An application on Grails 8 upgrades to the last Grails 9 release first, with the skill of that release.
- Do not leave an announced setting unset on the assumption that its default has not changed; check the upgrade guide of the target version.
- Do not use `javax.*` imports. Grails 10 continues the Jakarta baseline.
