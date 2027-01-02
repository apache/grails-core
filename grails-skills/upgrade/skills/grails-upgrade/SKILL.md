---
name: grails-upgrade
description: "Upgrades a Grails application to Grails 7.0 (releases 7.0.0 to 7.0.19). Base version: Grails 6; use it for an application on Grails 6 or on an earlier Grails 7.0 release. An application on Grails 5 or earlier first upgrades to the last Grails 6 release. Covers Java 17, Groovy 4, Spring Boot 3, Spring Framework 6, Jakarta EE packages, Apache coordinates, the Grails BOM, Gradle plugin changes, Micronaut, Spring Security, Quartz, layouts, JSON rendering, data binding, interceptors, multi-tenancy and the encoding of GSP tag attributes."
license: Apache-2.0
---

<!--
SPDX-License-Identifier: Apache-2.0

Licensed to the Apache Software Foundation (ASF) under one or more contributor license agreements; and to You under the Apache License, Version 2.0.
-->

## What I Do

- Guide upgrades of Grails applications from Grails 6 to Grails 7.
- Guide upgrades between releases of the Grails 7 line, with one part per release that changed something an application can notice.
- Turn the "Upgrading from Grails 6 to Grails 7" chapter of the Grails user guide into ordered steps for an agent working in an application's source tree.
- Keep migration work focused on public application behavior, not internal Grails framework implementation details.

## When to Use Me

Activate this skill when:

- Updating an application from Grails 6 to Grails 7.
- Updating an application from one Grails 7 release to a newer one.
- Reviewing a Grails 7 upgrade branch or pull request.
- Fixing build failures, test failures, runtime failures, or behavior changes after either kind of upgrade.

## Which Parts Apply

The base version of this skill is Grails 6. After this section the skill has one part per release, in ascending order, each under a heading such as "Grails 7.0.0", and a last part, "After the Upgrade". A change sits in the part of the first release that carried it, as in the upgrade guide. A change that adds a configuration setting names the setting and its default.

1. Read the application's current Grails version from `grailsVersion` in `gradle.properties`.
2. Establish the target version. This skill covers targets up to Grails 7.0.19.
3. Apply the part of every release after the application's current version, up to and including the target version, in ascending order.
4. An application on Grails 6 starts at "Grails 7.0.0" and applies every part from there up to and including the target version. An application on Grails 5 or earlier first upgrades to the last Grails 6 release.
5. Finish with "After the Upgrade".

These releases have no upgrade notes and therefore no part: 7.0.1, 7.0.3, 7.0.4, 7.0.5, 7.0.7, 7.0.8, 7.0.9, 7.0.10, 7.0.12 and 7.0.15.

If an application that is already on Grails 7 shows a behavior described under "Grails 7.0.0", treat that part as applying to it too.

The upgrade guide chapter of the target version is the source of truth. Where this skill writes `<groovyVersion>` or `<gradleVersion>`, take the value from that chapter.

# Grails 7.0.0

## Upgrading from Grails 6 to Grails 7

Apply the steps in order. Build file and coordinate changes come first so that later compile errors point at application code.

### 1. Platform baseline

- Java 17 is the baseline. Configure the build, CI and the runtime to use Java 17 before anything else.
- Groovy 4 is the baseline. See "Groovy 4 changes" below.
- Grails 6 used Spring Boot 2.7.x. Grails 7 uses Spring Boot 3. Review the Spring Boot release notes for 3.0, 3.1, 3.2, 3.3, 3.4 and 3.5 at `https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-3.<minor>-Release-Notes`.
- Grails 7 is built on Spring Framework 6. If the application uses Spring-specific features, review https://github.com/spring-projects/spring-framework/wiki/Upgrading-to-Spring-Framework-6.x.
- Spring switched from `javax` to `jakarta` packages. See "javax to jakarta".

### 2. Groovy 4 changes

Review the Groovy 4 release notes (https://groovy-lang.org/releasenotes/groovy-4.0.html). Search the application for code affected by these changes:

- GROOVY-10621: a primitive `boolean` property no longer generates both `isProperty` and `getProperty`. Only `isProperty()` is generated. Grails sometimes generates these properties for domain objects. Switch callers of `getX()` on primitive booleans to `isX()`.
- GROOVY-5169 and GROOVY-10449: fields with a `public` modifier are now returned by `MetaClassImpl#getProperties()`. They were not in Groovy 3.
- Closures using the `DELEGATE_FIRST` strategy resolve differently. Groovy 3 order: delegate's `invokeMethod`, owner's `invokeMethod`, delegate's `invokeMissingMethod`, owner's `invokeMissingMethod`. Groovy 4 order: delegate's `invokeMethod`, delegate's `invokeMissingMethod`, owner's `invokeMethod`, owner's `invokeMissingMethod`.
- GROOVY-11568: closures defined in a parent class that reference its private properties or methods may no longer have access to them in subclasses.
- Some older libraries bring in an older version of Groovy but are still compatible with Groovy 4. GPars is one example. Force the dependency upgrade in `build.gradle`:

```groovy
configurations.configureEach {
    resolutionStrategy.eachDependency { DependencyResolveDetails details ->
        if (details.requested.group == 'org.codehaus.groovy') {
            details.useTarget(group: 'org.apache.groovy', name: details.requested.name, version: '<groovyVersion>')
        }
    }
}
```

- Groovy 4 uses invokedynamic by default instead of callsite optimizations. This can cause performance regressions compared to Grails 6. To disable it for Groovy 4, add to `build.gradle`:

```groovy
tasks.withType(GroovyCompile).configureEach {
    groovyOptions.optimizationOptions.indy = false
}
```

### 3. Set the unified project version

Grails 7 moved to a mono repository. All projects of a Grails release share one version.

- Set `grailsVersion` in `gradle.properties` to the target version.
- Remove older properties such as `gormVersion` and `grailsGradlePluginVersion`. Use `grailsVersion` only.
- Rename `groovyVersion` to `groovy.version` in `gradle.properties` if the application defines it to override the Groovy version and uses the Spring Dependency Management plugin. The new name matches the Spring BOM property names.

### 4. Grails BOM

Grails 6 had no single Bill of Materials; a `micronaut-bom` and a `spring-bom` existed side by side. Grails 7 publishes `org.apache.grails:grails-bom`, which inherits from the `spring-bom`. The `micronaut-bom` is not included by default.

- The BOM is applied automatically, through the Spring Dependency Management plugin, when a Grails Gradle plugin is applied. Remove dependency versions that the BOM now manages.
- For a project that does not use a Grails Gradle plugin, apply the BOM as a Gradle platform:

```groovy
dependencies {
    implementation platform("org.apache.grails:grails-bom:$grailsVersion")
}
```

- Override a BOM version by setting the associated Gradle property. The properties are listed in the "Grails BOM" reference of the target version's documentation. Variant BOMs exist for Hibernate 5 and for Micronaut, each with its own reference page.
- The Spring Dependency Management plugin is still used by default. It can be disabled with the `springDependencyManagement` property of the `grails` extension.

BOM property names changed during the Grails 7 line. See "Grails 7.0.6".

### 5. Coordinate changes

Grails moved to the Apache Software Foundation. The group ID of Grails artifacts is now `org.apache.grails`. This applies to all Grails packages maintained by the Grails team, including core plugins and core dependencies.

- The mapping from old to new coordinates is in `RENAME.md`: https://github.com/apache/grails-core/blob/7.0.x/RENAME.md.
- A script in `etc/bin` of the grails-core repository (https://github.com/apache/grails-core/tree/7.0.x/etc/bin) scans Gradle files and updates dependencies and exclusions to the new coordinates. It also updates the Spring Security and Quartz artifacts:

```shell
./rename_gradle_artifacts.sh -l my/project/location
```

- Search every Gradle file for `org.grails` and `org.grails.plugins` after running the script, and check each remaining match against `RENAME.md`.

Also check for:

- `org.apache.grails:grails-i18n` and `org.grails:grails-plugin-i18n`. Remove both. The plugin is now `org.apache.grails.i18n:grails-i18n` and is provided transitively.
- The asset pipeline. It has a new home (https://github.com/wondrify/asset-pipeline). Version 5.0.12 and later is compatible with Grails 7.x. The coordinates are `cloud.wondrify:asset-pipeline-gradle` and `cloud.wondrify:asset-pipeline-grails`. The Gradle plugin ID is `cloud.wondrify.asset-pipeline`:

```groovy
plugins {
    id "cloud.wondrify.asset-pipeline"
}
```

or

```groovy
apply plugin: "cloud.wondrify.asset-pipeline"
```

### 6. Gradle

Update the wrapper to the Gradle version the upgrade guide of the target version recommends, or higher:

```console
./gradlew wrapper --gradle-version <gradleVersion>
```

Then check `gradle/wrapper/gradle-wrapper.properties`. The `distributionUrl` must point to that version:

```
distributionUrl=https\://services.gradle.org/distributions/gradle-<gradleVersion>-bin.zip
```

The Grails build is now parallel and lazy, and most tasks are cacheable. Task inputs changed to support lazy configuration, so custom configuration of tasks that Grails distributes may need updates.

Gradle plugin changes to check for:

- `FindMainTask` now fails when no `Application` class is found and the project has a Grails Gradle plugin applied. It is also cacheable: restarting with `bootRun` does not force a recompile when nothing changed.
- Configuration tasks were added to customize the `compileGroovy` tasks. They pass metadata to the Groovy compiler so that AST transformations know whether code is a Grails plugin or a Grails application. If these tasks do not run or are cached incorrectly, URL mappings may resolve incorrectly. Report such a case to the Grails project.
- The `grails-doc` Gradle plugin was removed. Grails no longer provides documentation generation. Remove the plugin from the build.
- A project cannot be both a plugin and an application. Search `build.gradle` for a project that applies both the `grails-plugin` and the `grails-web` Gradle plugin. Grails 7 raises a validation error when a Grails application Gradle plugin and a Grails plugin Gradle plugin are configured for the same Gradle project. Split the project.
- Jar artifacts produced by Grails plugins no longer have the suffix `-plain`. Search build scripts and deployment scripts for `-plain`.
- Test dependencies are no longer on the production classpath. If production code needs one, add it to the `implementation` configuration.
- `Test` and `JavaExec` tasks no longer get default JVM arguments. To restore the old behavior:

```groovy
tasks.withType(Test).configureEach {
   jvmArgs('-XX:+TieredCompilation', '-XX:TieredStopAtLevel=1', '-XX:CICompilerCount=3')
}
tasks.withType(JavaExec).configureEach {
   jvmArgs('-XX:+TieredCompilation', '-XX:TieredStopAtLevel=1', '-XX:CICompilerCount=3')
}
```

- The Database Migration plugin finds changelogs in `grails-app/migrations` without build configuration. The `org.apache.grails.gradle.grails-plugin` Gradle plugin adds the directory. Remove this block from `build.gradle`:

```groovy
sourceSets {
    main {
        resources {
            srcDir 'grails-app/migrations'
        }
    }
}
```

The `exploded` setup for multi-project reloading is simplified. Earlier versions required the property `grails.run.active`, the property `exploded` set to `true` on the plugin project before the `grails-plugin` Gradle plugin was applied, and `exploded` set on the `grails` extension of the application. Replace that setup with:

1. In the plugin project, apply the Gradle plugin `org.apache.grails.gradle.grails-exploded`.
2. In the application project, define plugins inside the `plugins` block of the `grails` extension, not in the `dependencies` block:

```groovy
grails {
   plugins {
        implementation project(":my-plugin")
   }
}
```

Class files and resource files are used instead of the jar only if the plugin applies `org.apache.grails.gradle.grails-exploded` and is a subproject of the same Gradle build.

Reproducible builds: Grails applications can now be built reproducibly.

- Set the environment variable `SOURCE_DATE_EPOCH` to a fixed date. Grails itself uses the last commit: `SOURCE_DATE_EPOCH=$(git log -1 --pretty=%ct)`.
- Generated build metadata properties files, including `META-INF/grails.build.info`, `META-INF/grails.factories` and `gsp/views.properties`, no longer contain the timestamp comment written by Java's `Properties.store`. No `SOURCE_DATE_EPOCH` comment replaces it. Descriptive comments and property values are preserved. Check tooling that reads the timestamp comment.

### 7. Compare with a generated application

Generate a new Grails 7 application with https://start.grails.org/ and compare it with the application. Apply the differences to the Gradle files and the configuration.

- Several Gradle configurations that were previously required are now defaults of the Grails Gradle plugins. Remove them from the application where the generated application does not have them.
- Generated configuration files changed during the Grails 7 line. See "Grails 7.0.11" before removing properties from `application.yml`.
- The generated `Bootstrap` class no longer includes `servletContext`. If `init` needs it, inject it:

```groovy
ServletContext servletContext
```

- Generated applications use Spring Boot Developer Tools for development reloading, as in Grails 4 and 5 and in shell-generated Grails 6 applications.
- Both the legacy `grails-shell-cli` and `grails-forge-cli` are included with Grails 7. See the "Downloading & Installing" section of the guide for how to use the CLI commands.

Then build:

```console
./gradlew build
```

### 8. javax to jakarta

- Search the application for `javax.` imports and references covered by the Jakarta EE move, and change them to `jakarta.`. Consult the Spring upgrade guides for the impact.
- For older dependencies that still use `javax.`, a Gradle migration plugin can apply transforms and dependency substitutions until the dependency is updated or replaced. To configure the `gradle-jakartaee-migration-plugin` in `build.gradle`:

```groovy
plugins {
    id 'com.netflix.nebula.jakartaee-migration'  version '1.0.0'
}

jakartaeeMigration {
    // Exclude Grails dependencies since AST and jakartaeeMigration are not compatible
    excludeTransform('org.apache.grails:**')
    excludeTransform('org.apache.grails.**:**')

    // Exclude logback-core to avoid extra logback debug messages
    excludeTransform('ch.qos.logback:logback-core')

    // enable automatic migration from EE 8 (javax) or earlier to EE 10 (jakarta) or later
    migrate()
}
```

### 9. Plugins

All Grails plugins written for earlier versions need an update to work with Grails 7.

- List the application's plugins and find a Grails 7 release of each.
- Plugins in the Grails Plugins GitHub organization (https://github.com/grails-plugins/) are updated by the Grails core team as time permits and on request. Ask through a ticket at https://github.com/apache/grails-core/issues.

### 10. Removed libraries, classes and APIs

Search the application for each name below.

- `grails-web-fileupload` and its only class `ContentLengthAwareCommonsMultipartResolver` are removed, because Spring 6 removed `CommonsMultipartResolver`. Remove the dependency and any bean that uses the class. Use the multipart support of the servlet container, as the Spring Boot documentation describes (https://docs.spring.io/spring-boot/how-to/spring-mvc.html#howto.spring-mvc.multipart-file-uploads).

Removed deprecations:

| Removed | Replacement |
|---------|-------------|
| `org.grails.spring.beans.factory.OptimizedAutowireCapableBeanFactory` | none given |
| `GrailsPlugin#checkForChangesExpected` | none given |
| `GrailsClassUtils#isGetter(String, Class[])` | `isGetter(String, Class, Class[])` |
| `GrailsClassUtils#getPropertyForGetter(String)` | `getPropertyForGetter(String, Class)` |
| `AbstractGrailsClass#getPropertyDescriptors` | `getMetaProperties` |
| `org.grails.core.metaclass.BaseApiProvider` | traits |
| Several static variables on `ClosureEventTriggeringInterceptor` | the variables on `AbstractPersistentEvent` |
| `grails.testing.gorm.DataTest#dataStore` | `DataTest#datastore` |

Removed classes and their replacements:

| Removed class | Replacement |
|---------------|-------------|
| `grails.core.GrailsTagLibClass` | `grails.core.gsp.GrailsTagLibClass` |
| `org.grails.core.artefact.TagLibArtefactHandler` | `org.grails.core.artefact.gsp.TagLibArtefactHandler` |
| `org.grails.core.DefaultGrailsTagLibClass` | `org.grails.core.gsp.DefaultGrailsTagLibClass` |
| `org.grails.plugins.CodecsGrailsPlugin` | `org.grails.plugins.codecs.CodecsGrailsPlugin` |
| `grails.artefact.AsyncController` | `grails.async.web.AsyncController` |
| `grails.beans.util.LazyBeanMap` | `grails.beans.util.LazyMetaPropertyMap` |
| `org.grails.plugins.databinding.DataBindingGrailsPlugin` | `DataBindingConfiguration` |

Renamed API:

- `GrailsClassUtils#isMatchBetweenPrimativeAndWrapperTypes` is now `GrailsClassUtils#isMatchBetweenPrimitiveAndWrapperTypes`.

### 11. Micronaut

In Grails 4 to 6, Micronaut was the parent context of the Grails application. In Grails 7, Micronaut is set up through the `micronaut-spring-starter` by the `grails-micronaut` plugin. An application that does not use Micronaut needs no change here and keeps using `grails-bom`.

For an application that uses Micronaut:

- Apply `grails-micronaut-bom` as `enforcedPlatform` and add the `grails-micronaut` library:

```groovy
dependencies {
    // enforcedPlatform on grails-micronaut-bom is required when using grails-micronaut
    implementation enforcedPlatform("org.apache.grails:grails-micronaut-bom:$grailsVersion")

    implementation 'org.apache.grails:grails-micronaut'
}
```

- Only Micronaut 4.9.2 or higher is supported.
- Remove the `micronautPlatformVersion` Gradle property. `grails-micronaut-bom` pins the Micronaut platform version.
- Groovy classes annotated with `@Singleton`, `@Factory`, `@ConfigurationProperties` and similar are processed automatically. The Grails Gradle Plugin configures `micronaut-inject-groovy` on `compileOnlyApi`.
- Search for Java source files with Micronaut annotations such as `@Singleton` or `@Factory`. For those, add the annotation processor by hand. It is not configured automatically because it is incompatible with Groovy incremental compilation. For projects that mix Java and Groovy Micronaut beans, consider separate source sets or modules:

```groovy
dependencies {
    annotationProcessor enforcedPlatform("org.apache.grails:grails-micronaut-bom:$grailsVersion")
    annotationProcessor 'io.micronaut:micronaut-inject-java'
    annotationProcessor 'jakarta.annotation:jakarta.annotation-api'
}
```

- The Grails Gradle Plugin sets the `bootJar` and `bootWar` tasks to the `CLASSIC` loader implementation when `grails-micronaut` is detected. `java -jar` execution needs it. Remove an explicit `loaderImplementation` setting from `build.gradle`.
- Spring Boot DevTools does not work with the Micronaut integration (https://github.com/micronaut-projects/micronaut-spring/issues/769).

As of Grails 7.0.11 the build fails when `grails-micronaut-bom` is not applied as `enforcedPlatform`. See "Grails 7.0.11".

### 12. Hibernate, Ehcache and H2

`org.hibernate:hibernate-ehcache` is no longer provided by the `org.apache.grails:grails-hibernate5` plugin.

Search `application.yml` and `application.groovy` for `org.hibernate.cache.ehcache.SingletonEhCacheRegionFactory`. It is deprecated in Hibernate 5.6 and is not compatible with `org.hibernate:hibernate-core-jakarta`, which Grails 7 uses. Setting `hibernate.cache.region.factory_class` to it adds the non-jakarta `hibernate-core` to the classpath, which causes `NoClassDefFoundError` and `ClassNotFoundException`.

Preferred fix: change the region factory to `jcache` and add the Ehcache dependency.

```yaml
hibernate:
    allow_update_outside_transaction: true
    cache:
        queries: false
        use_second_level_cache: true
        use_query_cache: false
        region:
            factory_class: 'jcache'
```

The `cache` block belongs under `hibernate`, since the setting is `hibernate.cache.region.factory_class`. Change `factory_class` where the application already has it and keep its other cache settings.

```groovy
    implementation 'org.ehcache:ehcache', {
        capabilities {
            requireCapability('org.ehcache:ehcache-jakarta')
        }
    }
```

Alternative: declare `hibernate-ehcache` explicitly. It brings in a conflicting `javax` version of `org.hibernate:hibernate-core`, so exclude that:

```groovy
dependencies {
    implementation 'org.hibernate:hibernate-ehcache:5.6.15.Final', {
        // exclude javax variant of hibernate-core
        exclude group: 'org.hibernate', module: 'hibernate-core'
    }
    runtimeOnly 'org.jboss.spec.javax.transaction:jboss-transaction-api_1.3_spec:2.0.0.Final', {
        // required for hibernate-ehcache to work with javax variant of hibernate-core excluded
    }
}
```

H2 is stricter about reserved keywords. If the application uses H2, check domain class, property, table and column names when H2 reports errors. Examples of the new restrictions are in https://github.com/grails/grails-data-hibernate5/pull/910/commits/c8de45df204966ccc228b46b94beeb2142ae0f59.

### 13. Layouts

Grails 7 has two layout engines: SiteMesh 2.6.x in the `grails-layout` plugin and SiteMesh 3.x in the `grails-sitemesh3` plugin. `grails-layout` is what traditionally shipped with Grails. `grails-sitemesh3` is functional but has some known issues.

To use `grails-layout`, add the dependency:

```groovy
implementation "org.apache.grails:grails-layout"
```

Then search the application for the old names:

| Kind | Old | New |
|------|-----|-----|
| Package | `grails.web.sitemesh` | `org.apache.grails.web.layout` |
| Package | `org.grails.web.sitemesh` | `org.apache.grails.views.gsp.layout` |
| Class | `org.grails.web.servlet.view.GrailsLayoutViewResolver` | `org.apache.grails.web.layout.EmbeddedGrailsLayoutViewResolver` |
| Class | `org.grails.web.servlet.view.SitemeshLayoutViewResolver` | `org.apache.grails.web.layout.GrailsLayoutViewResolver` |
| Class | `org.grails.web.sitemesh.GrailsLayoutView` | `org.apache.grails.web.layout.EmbeddedGrailsLayoutView` |
| Class | `org.grails.web.sitemesh.SitemeshLayoutView` | `org.apache.grails.web.layout.GrailsLayoutView` |
| Class | `org.grails.web.sitemesh.GSPSitemeshPage` | `org.apache.grails.web.layout.GSPGrailsLayoutPage` |
| Property | `grails.sitemesh.default.layout` | `grails.views.layout.default` |
| Property | `grails.sitemesh.enable.nongsp` | `grails.views.layout.enable.nongsp` |
| Constant | `org.grails.web.sitemesh.GrailsLayoutView.GSP_SITEMESH_PAGE` | `org.apache.grails.web.layout.EmbeddedGrailsLayoutView.GSP_GRAILS_LAYOUT_PAGE` |
| Tag namespace | `sitemesh` | `grailsLayout` |

### 14. Multipart limits in Tomcat

Tomcat 10.1.42 introduced limits for the part count and the part header size of `multipart/form-data` requests.

| Property | Default |
|----------|---------|
| `server.tomcat.max-part-count` | 10 |
| `server.tomcat.max-part-header-size` | 512B |

Search the application for forms and API clients that post more than 10 parts in one request. Raise the limits in the configuration where needed.

### 15. Date and time output

Java 20 and later format dates differently, following Unicode CLDR 42:

- The space before the period (AM or PM) is a narrow non-breaking space (` `) instead of a standard space.
- With the `LONG` or `FULL` time style together with a date style, the separator between date and time is `, ` instead of ` at `. Example: `January 5, 1941, 8:00:00 AM UTC` instead of `January 5, 1941 at 8:00:00 AM UTC`.

Search tests and parsing code for formatted date strings that contain ` AM`, ` PM` or ` at `.

JSON rendering of date and time types changed. It is now the same in the standard JSON converters (`render ... as JSON`, the `grails-converters` module) and in JSON views (`.gson` files, the `grails-views-gson` module), and matches Spring Boot's Jackson serialization:

| Type | Before | After |
|------|--------|-------|
| `java.util.Calendar` | object with all properties: `{"time": 1759869218602, "timeZone": {...}, "firstDayOfWeek": 1, ...}` | `"2025-10-07T21:14:31Z"` |
| `java.time.Instant` | standard converters: `1759869218602`; JSON views: `{"epochSecond": 1759869218, "nano": 602000000}` | `"2025-10-07T21:14:31.602Z"` |
| `java.time.LocalDate` | `{"year": 2025, "month": "OCTOBER", "dayOfMonth": 8, ...}` | `"2025-10-08"` |
| `java.time.LocalDateTime` | JSON views: `{"year": 2025, "month": "OCTOBER", "dayOfMonth": 7, ...}` | `"2025-10-07T21:14:31"` |
| `java.time.OffsetDateTime` | `{"offset": {...}, "year": 2025, "month": "OCTOBER", ...}` | `"2025-10-08T00:48:46.407254-07:00"` |
| `java.time.ZonedDateTime` | `"2025-10-08T00:48:46.407254-07:00[America/Los_Angeles]"` | `"2025-10-08T00:48:46.407254-07:00"` |
| `java.util.Date` | `"2025-10-07T21:14:31Z"` | `"2025-10-07T21:14:31.407Z"` |

Rules of the new output:

- `Date`, `Calendar` and `Instant` render in ISO-8601 with the `Z` suffix (UTC).
- `LocalDate` renders as `YYYY-MM-DD`. `LocalDateTime` renders without the `Z` suffix. Neither carries timezone information.
- `OffsetDateTime` and `ZonedDateTime` render with their timezone offset, such as `-07:00`. The zone ID, such as `[America/Los_Angeles]`, is no longer in the output.
- `Date` and `Calendar` have millisecond precision (`.SSS`). `Instant`, `OffsetDateTime` and `ZonedDateTime` have nanosecond precision, up to 9 decimal places with trailing zeros dropped.

Search the application for domain classes, command objects and JSON views that render these types, and for tests and API clients that read them. Clients that parsed epoch milliseconds or object structures must parse the ISO-8601 string, for example with `Instant.parse()`, `LocalDate.parse()`, `LocalDateTime.parse()`, `OffsetDateTime.parse()` or `ZonedDateTime.parse()`.

Enum rendering in JSON and XML has an opt-in simple format. See "Grails 7.0.2".

### 16. GORM for MongoDB

`Instant` persistence switched from epoch milliseconds (BSON int64) to BSON DateTime, the same BSON type as `java.util.Date`. `LocalDateTime` is still converted to BSON DateTime using the configured zone.

- Search the domain classes for properties of type `Instant`.
- Convert the stored values before upgrading. For a collection `Example` with a property `created`:

```javascript
db.Example.updateMany(
  { created: { $type: "long" } },
  [ { $set: { created: { $toDate: "$created" } } } ]
);
```

### 17. Functional tests with Geb

The Grails Geb plugin now provides test fixtures for containerized browser testing. This is the recommended way to write functional tests in Grails 7, and it requires a container runtime.

- To adopt it, extend `ContainerGebSpec` instead of `GebSpec`. A container with a browser that can reach the application under test is started automatically when the integration tests run. It is provided by Testcontainers. No further configuration is needed.
- Supported container runtimes include Docker Desktop, OrbStack (macOS only), Rancher Desktop, Podman Desktop, and Colima (macOS and Linux).
- The previous method with WebDriver binaries remains supported for backward compatibility. Matching driver and browser versions can be difficult.

Also update tests for the changes listed in other steps: `DataTest#dataStore` is now `DataTest#datastore`, test dependencies are no longer on the production classpath, `Test` tasks have no default JVM arguments, and H2 is stricter about reserved keywords.

# Grails 7.0.2

## Enum JSON and XML serialization

Enum JSON and XML serialization can use a simple format.

- New settings: `grails.converters.json.enum.format` and `grails.converters.xml.enum.format`. Set them to `simple` to opt in. The default remains the legacy format.
- The legacy marshallers `org.grails.web.converters.marshaller.json.EnumMarshaller` and `org.grails.web.converters.marshaller.xml.EnumMarshaller` are deprecated for removal since 7.0.2. Search the application for references to them.
- Deprecation timeline: in 7.0.2 the legacy `EnumMarshaller` is deprecated and remains the default, and `SimpleEnumMarshaller` is available through the settings. In Grails 8.0 `SimpleEnumMarshaller` becomes the default and the legacy `EnumMarshaller` classes are removed. Clients that read the legacy structure have to change before an upgrade to Grails 8.0.

Legacy output, still the default:

```json
{
  "stage": {
    "enumType": "com.example.ChallengeStage",
    "name": "SUBMIT"
  }
}
```

```xml
<stage enumType="com.example.ChallengeStage">SUBMIT</stage>
```

Simple output, produced by `SimpleEnumMarshaller`:

```json
{
  "stage": "SUBMIT"
}
```

```xml
<stage>SUBMIT</stage>
```

The legacy format is asymmetric: a client posts `"stage":"SUBMIT"` and receives the object structure. The simple format returns what was posted. To opt in:

```yaml
grails:
  converters:
    json:
      enum:
        format: simple
    xml:
      enum:
        format: simple
```

Leave the settings out to keep the previous output. Check API clients and tests that read enum values before opting in.

# Grails 7.0.6

## BOM property changes

BOM version properties restored.

- The initial 7.0.0 release did not populate the version properties of the Grails BOM correctly. The 7.0.4 release restored them, with inconsistent and duplicated names.
- Later Grails 7 versions renamed and consolidated the properties. The guide lists the renames under Grails 7.0.6. They follow below.
- Search `gradle.properties` and the build files for properties ending in `.version` that override a BOM version, and check each name against the BOM reference of the target version.

BOM property names changed during the Grails 7 line. When the application overrides BOM versions, search `gradle.properties` and the build files for the old names below.

Dotted duplicates of third-party properties were removed. Only the hyphenated form is kept:

| Removed | Kept |
|---------|------|
| `asset.pipeline.gradle.version` | `asset-pipeline-gradle.version` |
| `byte.buddy.version` | `byte-buddy.version` |
| `commons.text.version` | `commons-text.version` |
| `directory.watcher.version` | `directory-watcher.version` |
| `grails.publish.version` | `grails-publish-plugin.version` |
| `javaparser.core.version` | `javaparser-core.version` |
| `bootstrap.icons.version` | `bootstrap-icons.version` |
| `commons.codec.version` | `commons-codec.version` |
| `geb.spock.version` | `geb-spock.version` |
| `asset.pipeline.bom.version` | `asset-pipeline-bom.version` |

The guide also lists these pairs as duplicates with slightly different names and equal values: `spock.version` / `spock.bom.version`, `jackson.version` / `jackson.bom.version`, `groovy.version` / `groovy.bom.version`, `selenium.version` / `selenium.bom.version`. All dotted variants were removed. Check the BOM reference for the name that remains.

Grails-specific properties use hyphens instead of dots. For example, `grails.async.version` became `grails-async.version` and `grails.data.hibernate5.version` became `grails-data-hibernate5.version`.

Profile properties gained the `grails-profile` prefix:

| Old property | New property |
|--------------|--------------|
| `base.version` | `grails-profile-base.version` |
| `plugin.version` | `grails-profile-plugin.version` |
| `profile.version` | `grails-profile-profile.version` |
| `rest.api.version` | `grails-profile-rest-api.version` |
| `rest.api.plugin.version` | `grails-profile-rest-api-plugin.version` |
| `web.version` | `grails-profile-web.version` |
| `web.plugin.version` | `grails-profile-web-plugin.version` |

Groups of related properties were consolidated or renamed:

| Old properties | Property to use |
|----------------|-----------------|
| `liquibase.version`, `liquibase.cdi.version`, `liquibase.core.version`, `liquibase5.hibernate.version`, `liquibase.hibernate5.version` | `liquibase-hibernate5.version` |
| `bson.version`, `mongodb.driver.core.version`, `mongodb.driver.sync.version`, `bson.record.codec.version` | `mongodb.version` |
| `spring.boot.starter.sitemesh.version` | `starter-sitemesh.version` |
| `ant.junit.version` | `ant.version` |
| `spring.boot.cli.version`, `spring.boot.gradle.plugin.version`, `spring.boot.dependencies.version` | `spring-boot.version` |
| `asciidoctor.gradle.jvm.version` | `asciidoctor-gradle-jvm.version` |

The `spring-boot-dependencies` BOM import now uses `${spring-boot.version}`. Other imported BOMs also use a single property name each.

The RxJava property values were wrong and are fixed:

| Property | Group | Was | Is |
|----------|-------|-----|----|
| `rxjava.version` | `io.reactivex` (RxJava 1.x) | 3.1.11 | 1.3.8 |
| `rxjava2.version` | `io.reactivex.rxjava2` (RxJava 2.x) | 3.1.11 | 2.2.21 |
| `rxjava3.version` | `io.reactivex.rxjava3` (RxJava 3.x) | 3.1.11 | 3.1.11 |

The rework also removed properties of non-published projects and fixed invalid versions for properties used by asciidoctor.

- All published Grails projects keep separate properties, so their versions can be overridden individually.

# Grails 7.0.11

## Generated configuration files

Generated `application.yml` files no longer contain several properties.

From 7.0.11 onwards, `grails-shell-cli`, `grails-forge-cli` and the Grails Forge website (https://start.grails.org) leave these properties out of a generated `application.yml`:

```yaml
grails:
  controllers:
    defaultScope: singleton # already framework default
  converters:
    encoding: UTF-8 # already framework default
  mime:
    disable:
      accept:
        header:
          userAgents: # already framework default
            - Gecko
            - WebKit
            - Presto
            - Trident
  urlmapping:
    cache:
      maxsize: 1000 # already framework default
  views:
    default:
      codec: html # redundant because GSP expressions already default to html encoding
    gsp:
      codecs:
        expression: html # already framework default
        taglib: none # already framework default
        staticparts: none # already framework default
```

- An existing application is not changed by this. The entries matter when comparing the application with a freshly generated one.
- The entries restate framework defaults or are redundant. Removing them does not change behavior.
- `grails.urlmapping.cache.maxsize` was generated as `1000`, which is also the framework default.
- Search `application.yml` for these keys. Keep any that the application sets to a custom value.

## Micronaut needs grails-micronaut-bom as an enforced platform

For an application that uses Micronaut, as set up in step 11 of "Grails 7.0.0":

- The Grails Gradle Plugin fails at configuration time if `grails-micronaut` is detected and `grails-micronaut-bom` is not applied as `enforcedPlatform`. The reason: the Micronaut platform manages its own versions of libraries such as `javaparser-core`, and without an enforced BOM Gradle's highest-version-wins resolution lets them override `grails-bom` versions, which leads to binary incompatibilities at runtime.
- Do not apply `enforcedPlatform` to a project without Micronaut. It would force `grails-bom` versions over Spring's managed defaults.
- The Micronaut auto-setup, which performs this validation and other Micronaut-specific configuration, is on by default. It can be disabled when a project deliberately deviates from the recommended setup. This is not recommended:

```groovy
grails {
    micronautAutoSetup = false // not recommended
}
```

# Grails 7.0.13

## The stop-app command

The interactive CLI `stop-app` command no longer stops an application through JMX or the Spring Boot Actuator `/actuator/shutdown` endpoint. `run-app` records the application's process id in `build/run-app.pid`, and `stop-app` reads that file and stops the process.

- Search scripts for `stop-app --host` and `stop-app --port`. The `--host` and `--port` options are removed. Drop them.
- `stop-app` only stops an application that was started with `run-app` for the same project. It can be invoked from interactive mode or from a separate terminal.
- On Linux and macOS the application is shut down gracefully, the equivalent of `SIGTERM`, so JVM shutdown hooks and Spring's orderly shutdown run. On Windows the application is terminated on a best-effort basis and a graceful shutdown is not guaranteed.
- Every `bootRun` invocation, including a direct `./gradlew bootRun`, writes `build/run-app.pid` while the application runs and removes it when the application stops.
- `stop-app` always looks for the PID file under the conventional `build` directory. A customized Gradle build directory (`layout.buildDirectory`) is not supported by `stop-app`.

# Grails 7.0.14

## Spring Security plugins

The Spring Security plugins (Core, ACL, CAS, LDAP, OAuth2, REST and UI) are part of Grails core as of Grails 7. This section covers an application coming from plugin versions 5.x or 6.x with Spring Security 5.8.x, moving to Spring Security 6.x.

Update the dependencies in `build.gradle`. Remove the version; the Grails BOM manages it.

| Old dependency | New dependency |
|----------------|----------------|
| `org.grails.plugins:spring-security-core` | `org.apache.grails:grails-spring-security` |
| `org.grails.plugins:spring-security-acl` | `org.apache.grails:grails-spring-security-acl` |
| `org.grails.plugins:spring-security-cas` | `org.apache.grails:grails-spring-security-cas` |
| `org.grails.plugins:spring-security-ldap` | `org.apache.grails:grails-spring-security-ldap` |
| `org.grails.plugins:spring-security-oauth2` | `org.apache.grails:grails-spring-security-oauth2` |
| `org.grails.plugins:spring-security-rest` | `org.apache.grails:grails-spring-security-rest` |
| `org.grails.plugins:spring-security-rest-gorm` | `org.apache.grails:grails-spring-security-rest-datamapping` |
| `org.grails.plugins:spring-security-rest-grailscache` | `org.apache.grails:grails-spring-security-rest-grails-cache` |
| `org.grails.plugins:spring-security-rest-memcached` | `org.apache.grails:grails-spring-security-rest-memcached` |
| `org.grails.plugins:spring-security-rest-redis` | `org.apache.grails:grails-spring-security-rest-redis` |
| `org.grails.plugins:spring-security-ui` | `org.apache.grails:grails-spring-security-ui` |

```groovy
// Before (Grails 6)
implementation 'org.grails.plugins:spring-security-core:6.1.1'

// After (Grails 7)
implementation 'org.apache.grails:grails-spring-security'
```

Note that `spring-security-core` lost its `-core` suffix.

Also check for:

- `javax.servlet` in security code. Spring Security 6 uses `jakarta.servlet`. See the Spring Security migration guide: https://docs.spring.io/spring-security/reference/migration/index.html.
- Classes that extend `WebSecurityConfigurerAdapter`. It is removed in Spring Security 6. Migrate them to the component-based approach. The plugin handles the core filter chain configuration itself, but custom Spring Security beans may need updating.
- Reliance on default behaviors that changed in Spring Security 6, such as CSRF protection and session management.

The `grails.plugin.springsecurity.*` configuration namespace is unchanged. Existing security configuration in `application.groovy` or `application.yml` should work without modification after the dependency update.

# Grails 7.0.16

## Quartz plugin

The Quartz plugin is part of Grails core as of Grails 7.

- Change the coordinate from `org.grails.plugins:quartz` to `org.apache.grails:grails-quartz` and remove the version. The Grails BOM manages it:

```groovy
dependencies {
    // Grails 6
    // implementation 'org.grails.plugins:quartz:2.0.13'

    // Grails 7
    implementation 'org.apache.grails:grails-quartz'
}
```

- Search `build.gradle` for `org.springframework:spring-context-support`. If it was added only as a workaround for `java.lang.NoClassDefFoundError: org/springframework/scheduling/quartz/AdaptableJobFactory`, remove it. The plugin now declares the dependency, and it comes in transitively. Plugin version 4.0.x did not declare it.
- Search the job classes for the configuration properties `concurrent`, `sessionRequired`, `description` and `group` declared with `def`. They must be `static`. This changed in plugin version 2.0.13, so it affects applications coming from an older release:

```groovy
class MyJob {

    // Grails 6 and earlier
    // def concurrent = false

    static concurrent = false

    static triggers = {
        simple repeatInterval: 5000L
    }

    void execute() {
        // ...
    }
}
```

# Grails 7.0.17

## GORM for MongoDB: Map criterion values with `$` keys

`Map` criterion values that contain `$` keys are rejected. `findWhere`, `findAllWhere`, criteria queries, the `where` DSL and dynamic finders throw `InvalidDataAccessResourceUsageException` when a `Map` passed as a criterion value contains a key starting with `$` at any level, on any property type including enums. MongoDB interprets such a value document as an operator expression, not as a value.

- Maps without such keys are still sent as literal subdocument comparisons. Exact matches on `Map` properties, dotted paths and array elements are unchanged. Geospatial criteria are exempt.
- Search for code that passes an operator document through a criteria value on purpose. Change it to the native `find(Bson)` API.

# Grails 7.0.18

## Interceptor URI matching

Interceptors that match on `uri`, with `match(uri: ...)` or `excludes(uri: ...)`, now match the path that URL mappings route on: percent escapes are decoded, matrix parameters (`;name=value`) are removed, and the context path is stripped before the pattern is applied. Previously the raw request URI was matched, so an encoded (`/%61dmin/users`) or matrix-parameter (`/admin;x=1/users`) request could reach a controller without triggering an interceptor declared for `/admin/**`. Interceptors matched by controller, action or namespace are unaffected.

Search the interceptors for `uri:` and review each match for these changes:

- An interceptor that combines `match(uri:)` with an exclusion (`excludes(uri:)`, `excludes(controller:)`, `excludes(action:)` or a closure) now runs under a non-root context path such as `server.servlet.context-path=/app`. Earlier, that shape never matched there, because the exclusion check required the pattern to match both the context-prefixed and the context-relative request URI, which a pattern such as `/api/**` cannot do. `matchAll()` with exclusions, `match(controller:)` and other name-based matchers, `match(uri:)` without an exclusion, and patterns that match both forms such as `/**` were not affected. Expect such an interceptor to start executing.
- Patterns are matched against the path within the application only. `match(uri: '/*/*')` no longer matches `/app/save` under the context path `/app`. Patterns that begin with the context path, such as `match(uri: '/app/admin/**')`, are still accepted for backwards compatibility.
- During a `<g:include>` or a `RequestDispatcher` include, `uri` matchers see the included path, not the URI of the outer request. This is consistent with `match(controller:)` matchers, which already matched the included controller.
- Custom `grails.interceptors.Matcher` implementations receive the canonical path. The `uri` argument of `doesMatch` is the decoded, application-relative path without matrix parameters.

The Spring Security plugin applies the same canonicalization when it matches `ipRestrictions` patterns. An encoded or matrix-parameter variant of a restricted path is subject to the same restriction as the plain path.

Details of the canonical form:

- Path parameters are removed from each segment before percent-decoding, so an encoded semicolon (`%3B`) is a literal character and not a parameter delimiter.
- Percent-encoded unreserved characters such as `%61` are decoded. The path is decoded exactly once.
- The context path is compared case-insensitively.

## Multi-tenancy with DISCRIMINATOR mode

Only `Tenants.withoutId` and `@WithoutTenant` run without a tenant. A tenant id of `DEFAULT` is a tenant id like any other, whether a `TenantResolver` returns it or it is passed to `Tenants.withId`. Queries return the instances of the tenant `DEFAULT`, and a saved instance gets the tenant id `DEFAULT`.

Search the application for `TenantResolver` implementations, `SubDomainTenantResolver`, `FixedTenantResolver`, `Tenants.` calls, and the `@CurrentTenant` and `@WithoutTenant` annotations. Then check:

- Code that relied on a resolver returning `DEFAULT` to work with every tenant must run inside `Tenants.withoutId` or in a method annotated with `@WithoutTenant`. Examples are `SubDomainTenantResolver` on `localhost` during development, and `new FixedTenantResolver()`.
- With GORM for MongoDB and GORM's in-memory datastore, queries inside `Tenants.withoutId` still return only the instances of the tenant `DEFAULT`. There, `Tenants.withoutId` only lets a saved instance keep the tenant id that is set on it.
- With a tenant id property that is not a `String`, such as a `Long`, a tenant id of `DEFAULT` now fails. A save throws a `TenantException`, and a query with GORM for Hibernate throws an `IllegalArgumentException`. Have the resolver return a tenant id of the property's type.
- Inside `Tenants.withoutId`, `Tenants.currentId()` returns `DEFAULT`, and `Tenants.withCurrent` and `@CurrentTenant` keep running without a tenant. `Tenants.isWithoutId()` tells whether the current code runs without a tenant id.
- A `TenantResolver` that returns `null` now causes a `TenantNotFoundException`, as a resolver that finds no tenant does. This applies in every multi-tenancy mode.
- The `DATABASE` and `SCHEMA` modes are otherwise unchanged.

GORM for Hibernate, additional changes:

- A collection of a multi-tenant entity is restricted to the current tenant when it is loaded lazily or fetched by join, also when it is a many-to-many collection or a query fetches it by join through another association.
- `load` and `proxy` of a multi-tenant entity run a query, as `get` does. Like `get`, they return `null` when no instance is found, instead of a proxy that fails when it is used. Search for `load(` and `proxy(` calls on multi-tenant entities and handle `null`.
- A collection of a multi-tenant entity that is mapped with `fetch: 'join'` is loaded eagerly with a select of its own.
- Loading such a collection lazily without a current tenant, outside `Tenants.withoutId`, throws `TenantNotFoundException`.
- Before a query on an entity that is not multi-tenant but has a collection of a multi-tenant entity, directly or through its associations, GORM calls the `TenantResolver` and activates the filter for the current tenant, so that a collection the query fetches by join is restricted. When there is no current tenant, because the resolver throws a `TenantNotFoundException` or returns `null`, such a query runs as before. Any other exception from the resolver fails the query.
- A query that the resolver itself runs on an entity that is not multi-tenant does not call the resolver again. A query on a multi-tenant entity does, so a resolver must not run one.

GORM for MongoDB and GORM's in-memory datastore used by unit tests, lookups by id:

- `get`, `read`, `exists`, `getAll`, `load` and `proxy` are now restricted to the current tenant, as queries and dynamic finders already were. Previously they looked an instance up by its id alone and returned an instance of another tenant. GORM for Hibernate already restricted `get`, `read`, `exists` and `getAll`.
- The id of another tenant's instance is treated like an id that does not exist: `get` and `read` return `null`, `exists` returns `false`, `getAll` returns `null` in its place, and the proxy returned by `load` or `proxy` throws when it is initialized.
- Without a current tenant, these methods throw `TenantNotFoundException`, as a query does. `getAll` without ids still returns an empty list.
- Inside `Tenants.withoutId { }` a lookup by id is not restricted to a tenant, and neither is a proxy returned by `load` or `proxy` that is initialized there. A tenant id of `DEFAULT` restricts a lookup by id to that tenant.
- A lookup by id still finds an instance that the session holds for the current tenant, including one that has been saved but not flushed, and it does not flush the session.

Unit tests that look up instances across tenants need the same changes as application code.

## GORM for Hibernate: a sort uses a requested left join

A where query, a detached criteria or a dynamic finder that requests a left join of an association, with `join('owner', JoinType.LEFT)` or `fetch: [owner: JoinType.LEFT]`, and sorts by a property of that association, as with `sort: 'owner.lastName'`, sorted with an inner join and left out the instances without the association. As of 7.0.18 the sort uses the requested left join, so those instances are returned, and the `totalCount` of a paged list counts them.

- Search for `JoinType.LEFT` in calls to `join` and in `fetch` arguments of queries that also sort by a property of the same association.
- To leave out the instances without the association, as before, request `JoinType.INNER`, or add a criterion such as `owner != null`.

## Data binding white lists

Data binding white lists apply wherever a class is compiled.

Grails generates a list of bindable properties for a class at compile time, from its statically typed properties, its `bindable` constraints, its `transients` list and its `transient` fields. As of 7.0.18 the list is generated for every class that implements `grails.validation.Validateable` or declares `constraints` or `transients`, and for every class that extends one, wherever the class is compiled with the data binding library, `grails-web-databinding`, on the compilation's classpath, as it is in an application or a plugin. A library module that compiles against GORM alone generates no list and gets no warning. Previously only domain classes and the parameter types of controller actions compiled with their controller got the list, and a class without one was bound without restriction.

Search the application, its plugins and its shared modules for:

- Command objects compiled apart from the controller that binds them (in a plugin or a shared module), `Validateable` objects bound as a nested property, and command objects declared inside another class. They are now bound by their `bindable` constraints and their `transients`. Their dynamically typed properties, declared with `def` or as `Object`, are no longer bound by default. Declare a type for such a property, or mark it `bindable: true`.
- GORM entities compiled outside `grails-app/domain`, such as an `@Entity` class in `src/main/groovy` or in a shared module. They now get the list a domain class in `grails-app/domain` gets and are bound by the same rules. `bindData` no longer binds their `id`, `version`, `dateCreated` and `lastUpdated`. Previously such a class was bound without restriction, its `id` and `version` included.
- `bindData` calls with an `exclude` list and no `include` list, including the `bindData(target, source, List excludes)` overloads. The generated list now stays in effect and the excluded properties are removed from it. Previously the generated list was set aside, so that only the excluded properties were kept out. An empty `include` list still binds every property that is not excluded.
- Binding into a lazily loaded association, as `book.properties = params` binds nested `author` parameters into the book's author. The data is now bound by the list generated for the association's class. Previously an association that was still a proxy was bound without restriction.
- Properties of type `org.springframework.validation.Errors`, such as the `errors` property of a domain class or of a `Validateable` object. They are never bound from request data, whatever a generated list names.
- Classes that get the list and implement `Serializable` without declaring a `serialVersionUID`, such as a `Validateable` object kept in a persisted HTTP session or in a distributed cache. The list is carried as a new `public static final` field, so the class gets a new default `serialVersionUID`, and instances serialized before the upgrade do not deserialize after it. Declare a `serialVersionUID` on such a class.

Check the compiler output for two warnings:

- A class compiled against an already compiled parent takes the parent's bindable properties from the compiled parent. When the parent was compiled by an earlier version of Grails, or without the data binding library on its compile classpath, the compiler warns that the list of the subclass is derived from the parent's bytecode and asks for the parent to be recompiled. Recompile the plugin or module that holds the parent with Grails 7.0.18 or later.
- A controller compiled against a command object that was compiled without the list, by an earlier version of Grails or without the data binding library, warns that the command object is bound without restriction and should be recompiled.

The guide gives no setting that restores the previous behavior. Use typed properties, `bindable: true`, and explicit `include` lists.

## OAuth `callback` parameter of the Spring Security REST plugin

The OAuth `callback` parameter of the Spring Security REST plugin needs allowed origins.

- New setting: `grails.plugin.springsecurity.rest.oauth.allowedCallbackOrigins`, a list of origins. An origin is the scheme, host and port of a URL. When the setting is missing, every `callback` URL is ignored.
- The plugin redirects to the URL in the `callback` parameter of `/oauth/authenticate/<provider>`, with the token appended, only when the URL's origin is listed in the setting and the URL has a path, a query or a fragment after the host. For any other `callback` URL it redirects to the `frontendCallbackUrl`, as it does without the parameter.
- The URL is checked when the login starts and again when it completes. A new login drops the `callback` URL of an earlier login that was not completed.
- Since the plugin became part of Grails, the `callback` parameter failed with a `MissingMethodException`. It works again within these limits.

Search frontend code and API clients for requests to `/oauth/authenticate/` that pass a `callback` parameter. If the application uses the parameter, list the origins of its frontend:

```groovy
grails.plugin.springsecurity.rest.oauth.allowedCallbackOrigins = ['https://my.frontend-app.com']
```

## Encrypted JWTs of the Spring Security REST plugin

Encrypted JWTs of the Spring Security REST plugin are signed.

As of 7.0.18, with `grails.plugin.springsecurity.rest.token.storage.jwt.useEncryptedJwt` enabled, the plugin signs the claims with the RSA private key, using RS256, before it encrypts them with the RSA public key. It accepts an encrypted JWT only when the JWT inside carries a valid signature made with the private key.

Search the configuration for `useEncryptedJwt`. If it is enabled, check each point:

- Access and refresh tokens issued before the upgrade are no longer accepted, so users have to log in again. When several instances of an application share the keys, upgrade them together: an instance that was not upgraded rejects the tokens of an upgraded one, and the other way round.
- An application that generates or validates encrypted JWTs needs both keys, also when a custom `RSAKeyProvider` provides them. Search for `RSAKeyProvider` implementations and confirm that each provides the private key and the public key.
- The private key must be at least 2048 bits long. A shorter key fails with an `IllegalArgumentException` when a token is generated.
- Use the key pair for these tokens only. The plugin accepts any JWT that is signed with the private key and encrypted with the public key, whatever issued it.
- Search for `JwtService.parse`, `accessTokenJwt` and `com.nimbusds.jwt.EncryptedJWT`. For an encrypted JWT, `JwtService.parse` and the `accessTokenJwt` property of an `AccessToken` now return a `grails.plugin.springsecurity.rest.token.generation.jwt.NestedJwt` instead of a `com.nimbusds.jwt.EncryptedJWT`. Its claims are those of the signed JWT inside, its header is that of the encrypted JWT, and it serializes to the token.
- With encrypted JWTs enabled, a signed JWT is rejected as an invalid token, and with signed JWTs, an encrypted JWT is. Previously such a token failed with a `NullPointerException`.
- An encrypted JWT whose content encryption key is encrypted with `RSA1_5` is rejected unless `grails.plugin.springsecurity.rest.token.generation.jwt.jweAlgorithm` is `RSA1_5`. The plugin passes that setting to the new `jweAlgorithm` property of `JwtService`. A `jwtService` bean that an application defines itself accepts `RSA1_5` as before, unless the application sets that property too.

The guide gives no setting that restores encrypted JWTs without a signature.

## GORM for Hibernate: `list` sorts by every property of a sort map

`list` with a `Map` of sort properties, such as `Book.list(sort: [title: 'asc', 'author.name': 'desc'])`, sorted by the last entry of the map only. As of 7.0.18 it sorts by every entry, in the order of the map. The same applies to a default sort that the mapping declares for more than one property, as in `sort author: 'asc', title: 'desc'`.

- Search for `sort: [` in calls to `list`, and for a `sort` with more than one property in a `static mapping` block. The results of these calls are now sorted by every property, so the rows selected by `max` and `offset` can change.
- To sort by one property, as before, pass that property alone.
- An association is joined once for all the entries that sort by it. `find` and `findAll` with an example, `findWhere` and `findAllWhere` failed with `duplicate association path` for such a sort and now work.
- Sorting by two properties of the same collection returns fewer duplicate rows. A book with three chapters occurs three times for `Book.list(sort: ['chapters.title': 'asc', 'chapters.id': 'asc'])`, rather than nine times. Update assertions that relied on the repeated joins. No compatibility setting restores them.

## GSP tag attributes

More GSP tags HTML-encode the attribute values they write.

As of 7.0.18, these tags HTML-encode the values they write into attributes, as `<g:link>` and `<g:textField>` already did:

- `<g:form>`, `<g:uploadForm>` and `<g:formActionSubmit>`: the URL in `action` and `formaction`, and the hidden fields that a `RequestDataValueProcessor` adds to a form.
- `<g:checkBox>`: `name`, `value`, `form`, and the `id` taken from the name, on the checkbox and on its hidden field.
- `<g:actionSubmit>` and `<g:actionSubmitImage>`: `value`, the `action` in the button's name, and `src`.
- `<g:datePicker>`: `name`, `id` and `selectDateClass`.
- `<g:radio>` and `<g:radioGroup>`: `name`, and on `<g:radio>` the `id` taken from it.
- `<g:select>`: the key of `noSelection`.
- `<g:field>`: `type`.
- `<g:withTag>`: the values of `attrs` that are not closures.
- `<g:external>`: `uri`, and `<g:javascript>`: `src`.
- `<g:paginate>`: `class`, on the current step.
- `<g:sortableColumn>`: `title`, which it writes as the text of the column's link. A text from `titleKey` is written as the message source returns it.
- `<g:renderException>`: `detailsClass`, `stackClass`, `filenameClass`, `snippetClass`, `lineClass`, `lineNumberClass` and `lineErrorClass`.

The browser decodes the attribute, so a value without a character reference reaches it unchanged. A value encoded with `encodeAsHTML()` before it reaches the tag is written once, and so are a value captured from a GSP body with `<g:set>` and the output of `fieldValue()`, also when a `RequestDataValueProcessor` returns the value unchanged.

Search the GSP views, layouts and tag libraries for these tags. Then check:

- A character reference written in the page, as in `name="a&amp;b"`, is now encoded as well. Write the character itself.
- `<g:form>` and `<g:formActionSubmit>` build their URL from `uri`, `base`, `controller` and their other link attributes and only then encode it, so a value encoded beforehand is encoded twice there, as it already was in the `href` of `<g:link>`. Pass those values unencoded. A `url` attribute that the tag writes as it is given is written once.
- When a `RequestDataValueProcessor` changes a value, the tag encodes what the processor returns, so a value encoded beforehand is encoded twice, as `<g:textField>` already did.
- A `title` of `<g:sortableColumn>` that holds markup must be marked with `raw()`.
- A value marked with `raw()`, and the text and `default` of `message()`, which comes back marked raw, are still written as given by the tags that wrote them so before. Do not pass request data through `raw()` or as the `default` of `message()`.
- Tests that compare rendered markup: an `&` in the URL of a form is now written as `&amp;`, as `<g:link>` writes it in an `href`.

These bugs are fixed, which changes what the browser submits or what the page contains:

- `<g:radio>` encodes its `value` once. It encoded it twice, so a value with `&`, `<`, `>`, `"` or `'` was submitted with character references in it, such as `R&amp;D` for `R&D`. Remove any code that decoded the submitted value to undo this.
- A value encoded beforehand is no longer encoded twice in the `value` of `<g:textField>`, `<g:hiddenField>` and the other field tags when a `RequestDataValueProcessor` returns it unchanged, nor in an option of `<g:select>`.
- `<g:paginate>` and `<g:sortableColumn>` write a `class` that was encoded beforehand once next to the classes they add, such as `step` and `sortable`. They encoded it twice.
- `<g:select>` writes a space between the `data-*` attributes that `dataAttrs` adds to an option, and between the last of them and `selected` or `disabled`. They ran together, as in `data-name="Foo"data-id="1"`, which browsers read but an XML parser rejects. An option with a single data attribute and neither `selected` nor `disabled` is written as before. Update tests that compare the rendered markup of the other options.

## GSP error lines

As of 7.0.18, an error in a GSP names the line of the page it is on. The line was wrong for many pages: line 1 for an error on the last line of a page without a trailing line break and for a tag that is never closed, an earlier line after a `<%-- --%>` or `%{-- --}%` comment, a later line after an expression, a scriptlet or a tag attribute of several lines, the line a scriptlet or an expression of several lines starts on for an error inside it, the line the text in front of an unclosed `${` starts on, and, in a page whose generated class has more than 1,000 lines, a line that is not its own. `${a]}` failed with an `EmptyStackException` and is now a compile error that names its line.

- This is the line in the message of a `GroovyPagesException` and of a `GrailsTagException` (`on line [12]`, `[/book/show.gsp:12]`), what their `getLineNumber()` returns, and the line of the page that a runtime error in a view is mapped to. What a page renders does not change.
- Search the tests for assertions on the line of a GSP error, such as `lineNumber` or `on line [`, and assert the line of the page instead.
- In a `%{ }%` scriptlet, a line break of the page still ends no statement. After a `/` or the word `assert` in its code, also in a string or a quoted name such as `m.'assert'`, an error on a later line of the scriptlet is reported on the line of that `/` or `assert`, up to the end of the scriptlet or a `<br>` in it. After code that ends with a backslash, an error on the next line is reported on the line of the backslash.
- A page that has carriage returns and no line feeds is one line, so every error in it is on line 1.
- Precompiled pages carry these lines in their classes, so they differ from those of earlier versions for the same source. They are compiled again when the application is built.
- No setting restores the previous lines.

## GORM for Hibernate: setting for a sort by an association

A sort by a property of an association, such as `Book.list(sort: 'author.name')`, joins the association with an inner join, so it leaves out the instances whose association is `null`, and `count` and the `totalCount` of a paged list do not count them. That is unchanged by default. 7.0.18 adds the `grails.gorm.leftJoinAssociationSort` setting, default `false`. Set to `true`, the association is joined with a left join and the sort keeps those instances.

- Nothing needs to change to keep the previous results.
- Search for `sort:` arguments and `.sort(` calls whose property contains a `.`, such as `sort: 'author.name'`. If the application expects every instance from such a query, set `grails.gorm.leftJoinAssociationSort: true` in `application.yml`.
- With the setting, the instances without the association come first or last, depending on how the database sorts nulls. To leave them out of one query, add a criterion that the association is not `null`.
- Without the setting, a sort by a property of a collection, such as `sort: 'books.title'`, joins the collection with an inner join, as before.
- With the setting, a collection sort keeps instances with empty collections and respects a requested collection fetch. On a page of a query other than a static `list`, with `max` or `offset`, a `'join'` fetch of the sorted collection then holds only the elements on that page, where the same page without the setting leaves the collection to load completely when first accessed. Omit the fetch or request `JoinType.LEFT` in its place, as in `fetch: [books: JoinType.LEFT]`, to keep the whole collection. A static `list` is the exception, with and without the setting, and a left join does not change what it returns. With `max`, as in `Author.list(max: 10, sort: 'books.title', fetch: [books: 'join'])`, it pages through the authors and fetches all of their books, unless the books are a bag and the sort also names another collection (see below). Without the setting, a sort through an association of the books, such as `books.publisher.name`, joins that association with an inner join, so the list leaves out the books that have no publisher and the authors that have no books. With an `offset` and no `max`, it counts rows of the join, not authors, so it can skip some of the books of an author and return the rest.
- A query other than `list` (a where query, a detached criteria, a dynamic finder, a criteria query or an example query) fetches an otherwise unfetched sorted collection alongside another fetched collection only when their element types match. On a page, with `max` or `offset`, it loads the other collection after the query instead, with a query of its own for each instance. This also applies with the setting off when the query requests a left join for the sorted collection.
- A collection sort that would multiply a fetched bag defers the affected fetch and initializes the complete collection after the query, with the setting off as well as on, including static `list`. This can issue one query per instance and deferred collection. The `scroll` of a criteria query runs the same query as its `list`: it returns the same rows, and a deferred collection is loaded completely when it is first read. Sorting an unfetched bag alongside a fetched set of another class needs no extra fetch. The restriction on fetching two bags without a collection sort is unchanged.
- When a static `list` loads a fetched bag after the query because it sorts by another collection, its query fetches no collection: `max` and `offset` page through the rows of the join of the sort, and `totalCount` counts those rows, as for the same `list` without the fetch and for a where query sorted by a collection. An instance with three sorted elements is on three one-row pages, and a two-row page can hold one instance. The bag is complete. To page through instances, sort by a property of the queried class.
- Explicitly setting it to `false` logs a startup warning naming Grails 9, which removes the setting. The planned default in Grails 8.1 is `true`; check the target release's compatibility settings before upgrading.

## GORM for Hibernate: `order` in a criteria query sorts by a property of an association

`order` in a criteria query, as in `Book.createCriteria().list { order('author.name') }`, can sort by a property of an association as of 7.0.18, also by a path through more than one association. It failed before, except when it was passed a `Query.Order`, which sorted by a property of the queried class instead. The association is joined with an inner join, or with a left join when `grails.gorm.leftJoinAssociationSort` is enabled.

- An explicit `JoinType.LEFT` for a collection is kept by `order` and the `sort` argument, including a sort map, in both setting modes. A sort by `books.title` with `fetch: [books: JoinType.LEFT]` now retains authors without books. The sort still returns a row per element and pages those joined rows, but a paged query loads the complete collection separately; an unpaged query fetches it.
- Nested LEFT requests keep intermediate joins made only for criteria sorting outer too: requesting LEFT for `books.publisher` preserves an author without books when ordering by `books.publisher.name` or `books.title`, with `order` or a string or map `sort` argument. Explicit intermediate types, replacement fetch modes and association criteria retain precedence. Paged collections stay complete.
- Bare loading modes (`select`, `join`, `lazy`, `eager`) and their criteria DSL equivalents do not override the implied left join. A fetch mode retains replacement precedence only after replacing a requested join type. A sibling sort such as `books.author.name` with a LEFT request for `books.publisher` keeps the shared `books` join outer; `author` still follows its explicit type or the sort compatibility setting.

- Search for `order(Query.Order.` and `order(Order.` in criteria queries. Inside the criteria of an association, as in `author { order(Query.Order.asc('name')) }`, such an `order` now sorts by the property of that association. It sorted by the property of the queried class that has the same name. To sort by the property of the queried class, move the `order` out of the criteria of the association.
- The `sort` argument of the `list` of a criteria query can start with an alias that the criteria give an association, as in `Book.createCriteria().list(sort: 'a.name', max: 10) { createAlias('author', 'a') }`. Such a sort was ignored, and failed with a `ClassCastException` when it was an entry of a `Map` of sort properties. Remove the sort to get the results unsorted, as before.
- A path continuing through another association, such as `a.publisher.name`, now joins that association and can leave out books whose author has no publisher. Remove the sort to retain the former unsorted rows, or enable `grails.gorm.leftJoinAssociationSort` to retain them while sorting. An explicitly requested left join for that path also preserves them.

## GORM for Hibernate: a sort can start with the alias of the queried class

A sort that starts with the alias that a detached criteria gives the queried class, as in `new DetachedCriteria(Book, 'b').list(sort: 'b.title')`, was ignored, and the query returned its results unsorted. So was a sort that starts with `this`, the alias that Hibernate gives the queried class of a query that declares none, in a where query, `list`, a dynamic finder, `find` and `findAll` with an example, and the `sort` argument of a criteria query. As of 7.0.18 such a sort sorts by the rest of its path.

- Search for `new DetachedCriteria(` with an alias argument, and for the sorts of those queries, and for sorts that start with `this.`. To get the results without a sort, as before, remove the sort.
- A remaining association path, such as `b.author.name`, can now exclude roots without that association from the results, count and totalCount. Enable `grails.gorm.leftJoinAssociationSort` or request LEFT to retain them while sorting. An invalid remaining property now fails instead of being ignored.
- If an alias is also an association name, a valid association path keeps its existing meaning. The root alias is stripped once only when the full path does not resolve through the association.
- A join type requested through the root alias, with `join`, `select` or the `fetch` argument, as in `new DetachedCriteria(Book, 'b').join('b.author', JoinType.INNER)` or `Book.where { ... }.join('this.author', JoinType.INNER)`, was ignored. It is now applied as the same request without the alias: INNER leaves out the books without an author, also from count, totalCount, `updateAll` and `deleteAll`. Search for `join('<alias>.`, `select('<alias>.` and `fetch: ['<alias>.`, and remove the request to keep the former results. Request each association once, either with or without the alias.

## GORM for Hibernate: a join type requested for an association is always applied

With GORM for Hibernate, a where query, a detached criteria, a dynamic finder or a criteria query can request the type of the join of an association, with the `fetch` argument, as in `Book.where { ... }.list(fetch: [author: JoinType.INNER])`, with `join('author', JoinType.INNER)`, or, on a data service method that queries by its parameters, such as `Book find(String title)`, with `@Join(value = 'author', type = JoinType.INNER)`. In a where query, a detached criteria and a dynamic finder, the requested join type was only used when the query also had criteria on the association, and a criteria query never used it. The association was otherwise fetched with an outer join, whatever join type was requested, so the query also returned the instances whose association is `null`. As of Grails 7.0.18, a requested join type other than `JoinType.LEFT` is applied whether or not anything else in the query uses the association.

- Search for `JoinType.` in `fetch:` arguments, in `join(` calls and in `@Join` annotations on data service methods that query by their parameters. Methods named as dynamic finders, such as `findByTitle` or `findAllByTitleLike`, still treat `@Join` as a fetch mode and ignore its join type.
- With `JoinType.INNER`, the instances whose association is `null`, or whose collection is empty, are no longer returned by `list`, `get` and `find`, and no longer counted by `count` or by the `totalCount` of a paged list. The association is still fetched. This also applies to a collection of a basic type, such as `static hasMany = [tags: String]`, for which the requested join type was ignored. To return these instances as before, request `JoinType.LEFT` or `'join'`.
- `JoinType.RIGHT` is applied as well. For a to-one association, `list` returning entities keeps one `null` for each associated instance that no queried instance refers to, unless the criteria exclude that row; `count` and `totalCount` count each. A property projection still returns repeated values, including `null`, once when the query joins, so its result size can differ from the count. For a collection, a right join returns the same instances as an inner join, including when criteria use the collection.
- A query that is used as a subquery applies the join type that it requests as well, so a subquery with `join('author', JoinType.INNER)` no longer selects the instances without an author.
- `updateAll` and `deleteAll` apply the join type that the where query or the detached criteria requests too, so they leave out the instances that the join type leaves out of `list`: `Book.where { title ==~ 'Draft%' }.join('author', JoinType.INNER).deleteAll()` no longer deletes the drafts without an author. To update or delete those as well, as before, do not request a join type for the association, or request `JoinType.LEFT`. A sort is not applied to an update or a delete: while `grails.gorm.leftJoinAssociationSort` is off, a sort by a property of an association leaves the instances whose association is `null` out of `list`, and `updateAll` and `deleteAll` still change them. MySQL, and MariaDB before version 10.3, do not allow an update or a delete to select from the table that it modifies. With a MySQL dialect, or a MariaDB dialect older than `MariaDB103Dialect`, `updateAll` and `deleteAll` therefore select the identifiers of the instances first, and then update or delete the instances with those identifiers, when the join type is requested for a path that leads back to the queried class, such as the `parent` of a category, or that starts with a collection of a basic type.
- A join type requested for a path through more than one association, such as `fetch: ['author.publisher': JoinType.INNER]`, was ignored unless the query had criteria on the path. Every association on the path is now joined and fetched, with the requested join type for the last one, so `JoinType.INNER` leaves out the instances without an author as well as those whose author has no publisher. When the path passes through a collection, such as `books` in `fetch: ['books.publisher': JoinType.INNER]`, the query is restricted to the instances for which the join returns a row, and counts each of them once. The collection and the other associations on the path are fetched as well, with outer joins, so the collection holds all of its elements, also the books without a publisher: a join type decides which instances a query returns, and never leaves elements out of a fetched collection. A where query, a dynamic finder and a query by example with a typed collection fetch return each author once. An unpaged criteria query returns an author once for each fetched book. A `JoinType.LEFT` requested for such a path, as in `fetch: ['books.publisher': JoinType.LEFT]`, now fetches the associations on the path as well: it fetched none of them.
- `list`, `findWhere`, `findAllWhere`, and `find` and `findAll` with an example, now apply a join type in their `fetch` argument, as in `Book.list(fetch: [author: JoinType.INNER])`. They ignored it and returned the books without an author, and `list` did not fetch the association. `list` now fetches it with the requested join type, and returns each instance once when it fetches a collection, as in `Author.list(fetch: [books: JoinType.INNER])`. Hibernate does not support right joins in the criteria queries that `list` runs, so `list` applies `JoinType.RIGHT` like `JoinType.INNER`.
- `findWhere`, `findAllWhere`, and `find` and `findAll` with an example keep an explicitly requested left collection join when sorting by it, also with the sort compatibility setting off. An otherwise matching author without books now stays with `fetch: [books: JoinType.LEFT], sort: 'books.title'`. A nested LEFT request, such as `fetch: ['books.publisher': JoinType.LEFT]` sorted by `books.publisher.name`, also preserves missing intermediate collections and nested associations. An explicit intermediate INNER still restricts the results. Limited queries, including single-result finders, load the complete collection separately. Example `findAll` returns distinct roots when a `JoinType` fetch path resolves through a collection, with or without pagination and in both setting modes, as `findAllWhere` does. Collection sorts still page joined rows before deduplicating each page. Plain `'join'` and `'eager'` collection fetches retain their legacy repeated roots; a typed to-one fetch alone does not change that.
- Bulk updates and deletes also honor requested join types inside subqueries, including subqueries in junctions. They select matching root identifiers first, with the join restrictions and tenant filters, then modify those identifiers in batches. Existing unsupported association criteria in bulk operations remain unsupported.
- A query with a property projection applies the requested join type too.
- A nested `JoinType.LEFT` request also keeps intermediate joins used only for sorting outer in where queries, detached criteria and dynamic finders. A sort through `books.publisher` with a LEFT request for that path keeps authors without books and books without a publisher, in both sort-setting modes. Explicit intermediate join types, replacement fetch modes and association criteria retain precedence. Paged collection sorts load complete collections separately.
- A paged where query, detached criteria, dynamic finder or criteria-builder query loads collections on a requested join path separately when accessed, so the limited SQL rows cannot initialize an incomplete collection. The join type still restricts the root instances and their count.
- Static `list` with pagination and a collection fetch loads all matching SQL rows and pages in memory, logging `HHH000104`. If a collection sort defers that fetch, the list pages through the rows of the join of the sort instead, as described above. Avoid a collection fetch in paged static `list` for large result sets, or use a paged where query and load the collection separately.
- In a static `list`, a sort by an association fetched with `'join'` or `'eager'` reuses its left join, even with the sort compatibility setting off, and now keeps roots without the association. Request INNER to retain the old roots.
- Static `list` applies RIGHT as INNER with Hibernate 5, while Hibernate 7 keeps a `null` row for every unmatched associated instance. Request INNER for the same result in both modules.
- In a where query, detached criteria, dynamic finder or criteria-builder query, pagination now applies to root instances rather than joined collection rows when the collection is joined only by the typed fetch request. A page can contain more distinct instances than before, up to `max`. In these APIs the fetch mode `'join'`, including `join('books')` without a type, still pages joined rows and can load an incomplete collection, as before. Do not treat `JoinType.LEFT` and `'join'` as interchangeable when preserving a page: they keep the same unrestricted root selection but can return different pages.
- Check `select('author')` or `join('author')` after a requested left join, in a criteria query, a where query or a detached criteria: the left join is kept for the criteria, which can now return a book without an author. A fetch mode that replaces an inner join also applies to property projections, which can now include `null`.
- A join type that the `fetch` argument requests is now also used for an association that the where query or the detached criteria itself has criteria or a projection on. Such an association was joined before the argument was read: with an inner join for criteria and with a left join for a projection, whatever the argument requested. `Book.where { author.name == 'Stephen King' || title == 'Anonymous' }.list(fetch: [author: JoinType.LEFT])` now also returns the book without an author that matches the title, as it already did when the join type was requested with `join('author', JoinType.LEFT)`.
- A join type for a nested association is requested by its path. `join('author.publisher', JoinType.LEFT)` is now used for the join that criteria on `author.publisher` make, which was an inner join whatever was requested. A join type requested for an association of the queried class, such as `publisher`, is no longer used for a nested association of the same name.
- A where query or a detached criteria that has criteria on a collection and requests `JoinType.LEFT` for it, as in `Author.where { books { title ==~ 'The%' } }.join('books', JoinType.LEFT)`, no longer fetches the collection through the join of those criteria. That join only has the elements that the criteria match, so the collection was initialized with those elements and lacked the others. The collection is now loaded when it is read, with all of its elements. To work with the matching elements only, query for them, as in `Book.where { author == author && title ==~ 'The%' }`. When such a query also fetches another collection, as in `Author.where { books { title ==~ 'The%' } }.join('books', JoinType.LEFT).join('awards')`, the other collection is now loaded right after the query, with a query of its own for each instance, whatever class its elements are: Hibernate would otherwise fill it with the elements of the collection that the criteria join when both hold elements of the same class. The query returns the same instances as before.
- `list` with `'join'` or `'eager'` in its `fetch` argument, as in `Book.list(fetch: [author: 'join'])`, now fetches the association with an outer join and returns every instance, as a where query and a dynamic finder do. It joined the association with an inner join and did not fetch it, so it left out the instances whose association is `null` or whose collection is empty, and returned an instance once for each element of a collection. `list` now returns each instance once, and the `totalCount` of a paged list counts each instance once. To leave out those instances, as before, request `JoinType.INNER` in the `fetch` argument, which fetches the association as well.
- In a criteria query the requested join type also applies to a block or alias, whether `join` appears before or after it. A requested LEFT join preserves a missing association when an alternative `or` criterion matches the root, and when a sort uses the association. A paged query loads its collections separately to keep their elements complete.
- The requested type replaces even an explicit type on `createAlias`: `createAlias('author', 'a', CriteriaSpecification.LEFT_JOIN)` followed by `join('author', JoinType.INNER)` now leaves out books without an author, where the alias's left join kept them.
- A paged criteria query with `join('books', JoinType.LEFT)` now pages root instances when the collection is joined only for fetching, so a page that previously repeated one author can now contain two authors. Plain `join('books')` and `fetch: [books: 'join']` still page joined rows and can repeat a root on the page, as before.
- An unpaged criteria query whose `fetch` argument now fetches a collection can return an instance once per element, where the join type previously fetched nothing and did not repeat rows. Check assertions that compare those rows with a root-instance `totalCount`.
- To keep the previous result of a query, remove the join type that it requests, or request `JoinType.LEFT`.
- Check queries that store a sort with `sort()` before passing a `fetch` argument to `list` or `find`. `Book.where { ... }.sort('author.name').list(fetch: [author: JoinType.LEFT])` now also returns books without an author. Request `JoinType.INNER` to keep leaving them out; nested paths follow the same rule.

## GORM for Hibernate 5: query arguments reach where queries and dynamic finders

- `readOnly`, `fetchSize`, `timeout` and `flushMode` were ignored by `where` queries, dynamic finders and `findAll(Map, Closure)`. They are applied now, so `Person.where { age > 18 }.list(readOnly: true)` loads read-only entities. Search for these four arguments on those calls. To keep the earlier result, remove the argument from the call.

## GORM: a dynamic finder refuses text after its operator

- Text after a recognized comparison operator such as `GreaterThan` or `InList`, as in `findAllByAgeGreaterThanOrderByName(18)`, ran as if the text were absent, unsorted and with no error. It now throws `IllegalArgumentException` naming the `sort` and `order` arguments, for `findBy`, `findAllBy`, `countBy`, `findOrCreateBy` and `findOrSaveBy`. Search for finders with `OrderBy` or other trailing text. For `findBy` and `findAllBy`, move the sort into the arguments, as in `findAllByAgeGreaterThan(18, [sort: 'name'])`; for `countBy`, which does not sort, remove the text. MongoDB ignores `sort` and `order` for `findBy` (#17567); there, `findAllBy...` with `sort`, `order` and `max: 1` applies them, and its first element is the match. `findOrCreateBy` and `findOrSaveBy` create an instance only from equality values, so a comparison or `InList` that finds no match throws `MissingMethodException` on 7.x, and Grails 8 refuses a comparison also when there is a match; with a comparison such as `GreaterThan`, or to choose among several matches, look the instance up with `findAllBy...` and `sort`, `order` and `max: 1`, take its first element, and create or save an instance with concrete values yourself when there is none. That works on 7.x and 8.x, on every datastore. A single `InRange` expression rejects an additional arguments map: for an inclusive range such as `18..30`, use `findAllByAgeBetween(18, 30, [sort: 'name'])` instead. Text after `Equal`, or after a property with no operator, is not checked: it stays part of the property name, and the datastore may then fail to resolve that property or may return no matches. Check equality finders separately.
- A name that ends with the operator the finder joins its expressions with, such as `findAllByNameAndAgeInListAnd`, ran as if that last operator were absent. It is refused now, whatever the entity has, and no longer matches a finder in a data service interface. Remove the operator. A name that ends with the other operator is the next case.
- A name whose last expression ends with the other operator, such as `findAllByNameAndAgeOr`, searched a property named `ageOr`, and so did a finder that joins with one operator and has the other inside an expression, such as `findAllByNameAndAgeOrTitle` (`ageOrTitle`). Both are refused now, unless the entity has a property of that name, such as `ageOr` or `bitwiseOr`: then the finder still searches that property, as in `findAllByNameAndBitwiseOr`. A property whose name ends in `And` or `Or` cannot be the last expression of a finder that joins with that same operator: `findAllByNameOrBitwiseOr` is refused as ending with the operator. A final property of a single character after the other operator, as in `findAllByNameAndAgeOrY`, is not detected: the finder is not refused for mixing operators, and the datastore then resolves `ageOrY` as one property, which is absent unless the entity declares it, so it may fail there with an error about that property. Audit mixed operators even when no mixed-operator error appears. Where the entity has no such property, use only `And` or only `Or`, or a `where` query.
- A finder name without trailing text or a second operator is unchanged, unless a property name itself holds an operator word: in `findAllByStarLikeCount(1)` the `Like` is read as the operator and `Count` as text after it, and the finder is refused. Use a `where` query or `findAllWhere(starLikeCount: 1)`.

## GORM for Hibernate 5: enum columns take the length of maxSize

- Search for string-backed enum properties with `maxSize`, `size` or `inList` constraints and check their explicit column mappings. An enum stored as a string (the default, or `enumType: 'string'`; an `ordinal` or `identity` enum is unchanged) ignored these constraints, so its column was `VARCHAR(255)`. The length now comes from `maxSize` or the upper bound of `size`, and from the longest constant name of an `inList` of enum constants when neither is given; `maxSize` or `size` wins over `inList` when both are declared, and an empty `inList` leaves 255. Whichever constraint sets it, the column is never narrower than the longest constant name of the whole enum, including constants that an `inList` leaves out: with `enum Kind { ONE, THREE }`, both `inList: [Kind.ONE]` and `size: 1..2` give width 5. `maxSize` and `size` do not validate an enum value, but `inList` still rejects an unlisted constant such as `Kind.THREE` when the property is validated. An explicit column `length` or `sqlType` in the mapping is applied last and overrides the length that is inferred, so it must hold the longest name that the application stores. A collection of enums is not affected, and a property of a subclass in the table of its parent is sized like any other. Only a schema that Hibernate creates changes: an application that manages its schema by hand or by migration keeps its columns, and `hbm2ddl.auto: update` does not change an existing one.

## GORM for Hibernate 5: a finder with `lock: false` no longer locks

- A finder with `lock: false` took a write lock, as with `true`. It takes none now, so `[lock: params.boolean('lock')]` locks only when the parameter is true. An application that relied on `lock: false` to lock must pass `lock: true`.

## Enums, interfaces, traits and nested classes under `grails-app/domain`

An enum, an interface, a trait or a nested class is no longer a domain class at compile time because its source file is under `grails-app/domain`. While such a type was compiled together with a domain class that has a property of its type, the domain class got an association id getter for the property, such as `getStatusId()` for a `status` property. Compiled against the already compiled type, as in an incremental build or when the type comes from another module, it did not. As of 7.0.18 the getter is not generated in either case.

- Search for calls to `get<Property>Id()` on domain classes where the property's type is an enum, an interface, a trait or a nested class declared under `grails-app/domain`. Such a call no longer compiles when it is statically compiled, and fails at runtime otherwise. Read the property itself instead.
- A nested class that implements `GormEntity` or carries an entity annotation such as `jakarta.persistence.Entity`, and an interface or a trait that extends `GormEntity`, are still domain classes. Nothing changes for them.
- No setting restores the getter.

## Log4j 2.25.6: a new serialized form of log events and messages

Grails 7.0.18 manages Log4j 2.25.6, which changes the Java serialized form of `Log4jLogEvent`, `ParameterizedMessage` and some other log event and message classes. A log event or message serialized by Log4j 2.25.5 or earlier cannot be deserialized by 2.25.6, and the other way around. Logging with the default setup of a Grails application, through Logback, `log4j-api` and `log4j-to-slf4j`, serializes nothing and is not affected.

- Check whether `log4j-core` is on the application's runtime classpath, for example through `spring-boot-starter-log4j2`. Without it, nothing changes.
- With `log4j-core`, search the Log4j configuration files, such as `log4j2.xml` or `log4j2-spring.xml`, for `SerializedLayout`, and the code for an `ObjectOutputStream` or `ObjectInputStream` that writes or reads a `LogEvent` or a `Message`, for example to a file, a database, a cache or a message queue, or over a socket to another JVM.
- Upgrade every application that serializes such events or messages together with every application that deserializes them.
- Before the upgrade, let the applications that deserialize them process the events and messages still queued, or delete those. Read stored ones that are still needed with Log4j 2.25.5 or earlier, for example to write them out with a text or JSON layout.
- No Grails setting keeps the previous form.

## `@info.app.*@` tokens in the integration test resources

`processIntegrationTestResources` now replaces the `@info.app.name@`, `@info.app.version@` and `@info.app.grailsVersion@` tokens in the integration test resources, as `processResources` does in the main resources. Before, the integration tests read the `application.yml` of `grails-app/conf` with the tokens: `info.app.name`, `info.app.version` and `info.app.grailsVersion`, and the name, version and Grails version of `grailsApplication.metadata`, were the tokens, and every plugin was logged as possibly not compatible with the Grails version `@info.app.grailsVersion@`. As of 7.0.18 they are the values of the application.

- Search the integration tests for `@info.app.` and for assertions on the name, version or Grails version of `grailsApplication.metadata`, and expect the values of the application instead of the tokens.
- Only the `*.groovy`, `*.yml` and `*.xml` files that contain a token are filtered; the other files are copied unchanged. `grails-app/conf` stays a resource directory of the integration tests, so they still get the `spring/resources.groovy` of a plugin.
- `processResources` and `processIntegrationTestResources` run again when the name or version of the project or the Grails version changes. Before, `processResources` could stay up to date and keep the old values.
- No setting keeps the tokens.

## `@info.app.*@` tokens read when the resources are processed

`processResources` read the name and version of the project for the `@info.app.*@` tokens when the task was configured. A build script that realized the task before it set `version`, as with `tasks.withType(ProcessResources) { ... }` or `tasks.named('processResources').get()` above `version = '1.2.3'`, got `unspecified` as `info.app.version` in `application.yml` and as the version of `grailsApplication.metadata`. As of 7.0.18 `processResources` reads the tokens when it runs, so it gets the version that the build script sets. `processIntegrationTestResources`, which replaces the tokens as of 7.0.18, reads them in the same way.

- Search `build.gradle` for a `ProcessResources` task that is realized above the line that sets `version`, such as `tasks.withType(ProcessResources) { ... }` without `configureEach`, `tasks.named('processResources').get()` or `tasks.getByName('processResources')`. Such a build now gets the version it sets instead of `unspecified`; check the tests and the tooling that expected `unspecified`.
- A build that sets `version` in `gradle.properties`, as a generated application does, or before it realizes `processResources`, is not affected.
- No setting keeps the old value.

## Database cleanup settings given to Gradle

`-Dgrails.testing.cleanup.validate=true` and `-Dgrails.testing.cleanup.debug=true` given to Gradle, as in `./gradlew integrationTest -Dgrails.testing.cleanup.validate=true`, now reach the database cleanup of `@DatabaseCleanup`. The Grails Gradle plugin passes them to the tests without the `grails.` prefix, and the cleanup read only the full names, so the command checked nothing and printed no report. As of 7.0.18 the cleanup also reads the names without the prefix, when the tests do not get the property under its full name.

- Search build scripts, CI workflows and scripts for `-Dgrails.testing.cleanup.validate` and `-Dgrails.testing.cleanup.debug` on Gradle command lines.
- With `validate`, a specification that has `@DatabaseCleanup` on a method that is not a feature method, such as `setup()` or `cleanupSpec()`, and not on its class, now fails with an `IllegalStateException` that names the method. The annotation had no effect there. Move it to the feature methods that need the cleanup, or to the class.
- With `debug`, the tests now print the cleanup report after each cleanup.
- A property the tests get under its full name still decides, whatever is given to Gradle: one set on the test task, as in `systemProperty('grails.testing.cleanup.validate', 'false')`, or given to an IDE's test runner as a JVM option. To keep the earlier result, leave the property out of the Gradle command, or set it to `false` on the test task.
- With validation on, feature methods annotated with `@DatabaseCleanup` are now accepted. The check rejected all of them before, also when it was turned on under the full name.
- No setting is needed to keep the earlier result: the two properties already turn the check and the report on and off.

# Grails 7.0.19

## A sort direction that is not asc or desc is refused

A sort direction is `asc` or `desc`, in any case. GORM sorted ascending for anything else; with Hibernate 5, and for `list`, `findWhere`, `findAllWhere`, finders, where queries, detached criteria and criteria builders on other datastores, it now throws `IllegalArgumentException`. `createCriteria` `order(property, 'DESC')` now sorts descending instead of ascending. A `sort` set in a domain class's `mapping` block is read as before.
A missing, `null` or empty direction is still ascending.

- Search controllers and services for query calls that receive request parameters, such as `list(params)`, or an `order` value that comes from a variable. Check the value against `asc` and `desc` before the query.
- Search for `order(` and `sort(` calls and `sort:` maps with a misspelled or differently cased direction.

## GORM for Hibernate 5: formula properties of joined and union subclasses, and enum properties with a formula

A formula property of a joined or union subclass was mapped to a column of its table and read from it, so it was `null` unless something had stored a value. An enum property with a formula was mapped to a column in every class. As of 7.0.19 both are read from the formula and have no column.

- Search domain classes for `formula` on a property of a class with `tablePerHierarchy false` or `tablePerConcreteClass true` and its subclasses, and on every enum property.
- A value that the application stored is no longer read. Check the column before upgrading.
- Hibernate `update` leaves the column in place. If it is `NOT NULL` without a default, remove it or drop the constraint, or inserts fail.
- To keep the earlier result, remove the `formula` from the mapping. There is no setting.
- An association with a formula in a joined or union subclass, a collection of enums, an enum of an embedded object, a formula property of an embedded joined or union subclass, and a property that a unique group or a natural id names, keep their column as before.
- Where the application embeds such a subclass, a new object of the subclass itself still needs a value for the property, or `nullable: true`.

## GORM for Hibernate 5: `merge(flush: true)` of a detached instance writes its changes

`merge` with arguments, such as `merge(flush: true)`, copies a detached instance onto the instance that the session manages. The copied changes are now written to the row. Before, only the returned instance had them, and the row kept its old values. `merge()` without arguments is not affected: it saves the instance itself, as `save()` does.

An instance built by hand with the id and version of a row, one restored from a serialized copy, and one marked dirty as a whole have all of their properties written.

Search the application for `merge` calls with arguments, and check these:

- A call that only attaches an instance again, such as one kept in the HTTP session. If the instance was changed before, the changes are now written. Call `discard()` on it, or load it again, to keep the row as it is.
- A call on a new instance with the id of a stored row. Where the class has `version false`, the row is now overwritten. With a version, the call is refused as before, unless the insert of that row is still pending in the session: then the newer values are written.
- Changes of associated instances, such as the children of a detached parent, are still not written. `save(flush: true)` of the parent writes them.
- An instance that the session already manages is returned as it is.

GORM for Hibernate 5 only. No setting restores the old result.

## A detached MongoDB instance with an assigned id is updated

- With `id generator: 'assigned'`, `save()` and `merge()` of an instance that the session does not hold now update it when it has a `version` and its row is stored. Both used to insert it and fail with a duplicate key error. An entity with `version false` or an unacknowledged write concern behaves as before.
- A versioned instance whose row was changed throws `OptimisticLockingException`. Setting `version` in application code is not supported.
- A multi-tenant entity with `DISCRIMINATOR` multi-tenancy is inserted, as before.
- A detached instance saved inside `withDatabase` / `withCollection`, or after `useDatabase` / `useCollection`, is inserted, as before. Under another tenant with a database per tenant, it updates the row there, or is inserted where there is none.
- With a `version` and `id generator: 'assigned'`, an instance that the session holds also behaves differently after a failed write:
  - An instance whose insert was rejected as a duplicate, saved again in the same session, updated the stored row with the same identifier. It is now inserted again, and rejected again.
  - An instance whose update failed with an `OptimisticLockingException`, saved again, wrote over the other change. It now fails again.
  - When a flush fails, an instance whose update was not confirmed gets its old `version` back, also one whose row was written, as when another instance of its class was stale. Saving that instance again throws an `OptimisticLockingException` until it is read again. It used to save.

## Hibernate 5: discriminator tenant identifiers must map to one column

Before 7.0.19, an application using `DISCRIMINATOR` multi-tenancy could start and save instances even if a tenant identifier mapped to multiple columns (for example, through a custom Hibernate `UserType`). Tenant-scoped queries for those instances failed with an SQL error, but reads and updates inside `Tenants.withoutId` worked.

In 7.0.19, the datastore rejects the mapping at startup with a `MappingException` that names the domain class and property. No setting restores the previous behavior. Before upgrading, migrate the tenant identifier and its data to a single column with the default column name for the property (for example, `firm_id` for `firmId`).

## In-memory datastore: a block on an association that is mapped under another key

An association block in a criteria query on the in-memory datastore, such as `Owner.createCriteria().list { holder { eq('name', 'h1') } }`, read the association under its property name, so it found no owner when the mapping stored it under another key, as in `static mapping = { holder key: 'stored_holder' }`. As of 7.0.19 it reads it under the key of its mapping, and returns the owners the block matches.

- Before and after, with two owners whose holders are named `h1` and `h2`: `Owner.createCriteria().list { holder { eq('name', 'h1') } }*.label` was `[]` and is `['o1']`.
- Search the unit tests for association blocks on an association that has a `key` in its mapping. A test that expected no owners, and passed for that reason, now finds them.
- A query on associations without a `key` in their mapping, and an owner without a holder, give the same results as before. No setting restores the earlier results.
- In a block on any association, `ilike` no longer throws when the property of the associated entity is null or not a string.
- A negated block, such as `holder { not { eq('name', 'h1') } }`, on an association with a `key` returned every owner. It now leaves out the matching ones, so a test on such a block may get fewer owners.
- On the other side of a `hasOne` whose child maps the property under a `key`, a child linked or moved to another parent only by saving the parent may keep its old stored key. An association block now answers from that key, as `findAllBy` does.
- Inside a block, `eq` and `ne` on another entity, such as `holder { ne('town', townA) }`, do not compare correctly: `eq` matches nothing and `ne` matches owners it should exclude. An association without a `key` already did this. Through an association with a `key`, `ne` returned no owners before and now returns them.
- A block that holds another association block behaves as before. Do not rely on its result through an association with a `key` in its mapping.

## GORM for Hibernate 5: setting for an association block inside `or`

An association block inside `or { }`, and a where query with `||` over an association, join the association with an inner join, so an entity without the association is left out before the other branch can match it. That is unchanged by default. 7.0.19 adds the `grails.gorm.leftJoinAssociationInOr` setting, default `false`.

- Nothing needs to change to keep the previous results of such queries.
- Search the criteria closures for an association block inside `or`, and where queries for `||` over an association. If the application expects the entities without the association from them, set `grails.gorm.leftJoinAssociationInOr: true` in `application.yml`. With it, a block in a `not` still requires the association unless an `or` is between the block and the `not`, and a criteria block on an association of the entity's own class keeps its results. Only a block on an association to one entity changes: a block on a collection stays an inner join, with or without the setting. An association that a query gives an alias, or requests a join type for, is joined as before: a block that names its alias, as in `club('c') { }` of a detached criteria, requires the association of the whole query, also when an unnamed block in an `or` made the join first.
- Explicitly setting it to `false` logs a startup warning naming Grails 9, which removes the setting. Grails 8.2.0 is planned to turn it on by default.

## GORM: a query inside the `@Where` of a data service no longer filters the enclosing query

In the `@Where` of a data service, the criteria of a query built inside the closure were also applied to the enclosing query, so a method listed, counted or deleted the wrong rows, without an error. As of 7.0.19 they apply to the inner query only, as they do in `Item.where { .. }` with the same closure.

- Before and after, with items whose `qty` is 1, 2, 3, 4 and 10: `@Where({ qty < (Item.where { qty > 1 }.count() as Integer) }) List<Item> list()` returned 2, 3 and 4, and returns 1, 2 and 3.
- Search data services for a `@Where` that builds another query inside its closure, and check those that delete first. A method that relied on the inner criteria to filter its own rows has to repeat them outside the inner query. That alone does not restore the earlier results: the inner query is filtered as well now, so its count can differ. In the example, `@Where({ qty > 1; qty < Item.count() })` gives 2, 3 and 4 again.
- A closure that is stored in a variable first, or passed to a method of your own that builds the query, still filters the enclosing query. Write the closure directly in the call to `where`, `count` or another query method.
- In a `@Where`, the projections `max`, `min`, `sum`, `avg`, `property`, `distinct` with a property, `id` and `count` of a `projections { .. }` block are applied now, also in the outermost query. They could be lost before, so the query selected the entities. In such a block, a projection such as `count()` is called and not a method of the service with the same name. Write the block directly in the call to `projections`, with one projection per statement, and do not store a projection in a variable: a method that stores one, as in `def p = max('qty'); p.min('qty')`, returned the entities before and throws a `GroovyCastException` now.
- Comparisons with an aggregate function, such as `qty == max(qty)` and `qty == max(qty).of { qty < 4 }`, can be used in a `@Where` now. They could fail before.
- A `@Where` with no such query, projections or aggregate function, also one with blocks such as `or { .. }`, gives the same results as before. No setting restores the earlier results.

## `length` on the id in `MappingBuilder.orm`

With GORM for Hibernate 5, `id generator: 'assigned', length: 20` in `MappingBuilder.orm` was ignored, so the id column was created with the default length of 255. As of 7.0.19 the length sizes the id column, as it does in a `mapping` closure, and the foreign key columns that refer to the entity get it too.

- Search for `MappingBuilder.orm` and `MappingBuilder.define` mappings, including statically imported `orm` and `define` calls, whose `id` has a `length`.
- Check the effective generated identifier and foreign key column lengths for each affected entity. If a column becomes shorter, compare its new length with the longest identifier the application stores.
- Compare the schema Grails generates with the production schema before deploying, for each such entity.
- To keep the previous column, remove `length` from the identifier. No setting does it.

## Subqueries in MongoDB where queries

- `where { age > avg(age) }` and the other aggregate subqueries returned no rows on MongoDB, because the subquery was compared as an object. MongoDB runs the subquery first now: `==`, `!=`, `>`, `>=`, `<`, `<=` against `avg`, `max`, `min` and `sum`, and `inList` / `notIn` against a subquery that selects a property. A `!=` against an empty subquery returned every row, and `notIn` threw; both give the SQL result now. Search the application for `where` queries with an aggregate on the right of a comparison and review what each returns.
- A comparison against a subquery that returns more than one row, and the `exists`, `notExists`, `all`, `some`, `count`, `countDistinct` and `groupProperty` forms, and a subquery that selects more than one value per row, throw an `InvalidDataAccessResourceUsageException` that names the form, and so do `inList` and `notIn` against a subquery for an embedded property, which returned the wrong rows, and a comparison other than `==` of an embedded property with a subquery. `inList` and `notIn` against a subquery leave out a row that has no value for the property, as SQL does, and so does a comparison against a subquery, also under `not`: `where { age != max(age) }` leaves out a row with no `age`, where the literal `where { age != 40 }` lists it. A subquery over a sum compares with the sum MongoDB returns, `0` when no row has a value. A subquery runs on the connection of its own criteria, so for a query on another connection build the subquery with `withConnection`.
- `deleteAll()` and `updateAll()` of such a query run the subquery too, so they select the rows a `list()` of the same query finds. `where { age != max(age) }.deleteAll()` deleted every row.

## `unique` constraint and a save that names a connection

For a domain class mapped to several data sources, a `save()` that names a connection (`book.second.save()`, `Book.second.save(book)`, `Book.second.insert(book)`) checked the `unique` constraint against the default data source, whichever connection it named. As of 7.0.19 the check runs on the connection the save names, and on the default connection for a save that names none.

- A value that existed only on the default data source is no longer reported as a duplicate while saving to the second, and one that existed only on the second is now found, where the save used to fail at the unique index or, with MongoDB, store a second copy.
- Unqualified calls inside a connection block, such as `Book.second.withTransaction { }`, still go to the default connection on 7.0.x, so their check does too.
- Search for code that relied on one value being unique across every data source and enforce that yourself, for example with a check in a service that queries each connection.
- An instance is validated again when Hibernate flushes it, on the connection of the session that flushes it: also one saved without a flush, a change never passed to `save()`, and a subclass or child saved through a cascade. A rename on the second connection to a value that exists only on the default connection is persisted with or without `flush: true`, and a duplicate on the second connection is refused at the flush.
- A `MultiTenant` class is checked for the current tenant, as before, and `SCHEMA` multi-tenancy is unchanged.

## GORM for Hibernate 5: a tenant schema that cannot map an association fails with a message that names it

With `SCHEMA` multi-tenancy, a tenant schema whose `SessionFactory` Hibernate cannot build because an association of a `MultiTenant` entity refers to an entity that the schema does not map fails, as of 7.0.19, with a message that names the schema: `Multi-tenancy mode SCHEMA could not map the tenant schema [t1]: An association from the table ... refers to an unmapped class: ...`, followed by the ways out. Before, the message named the table and the class only. It happens at startup for a schema that the `AllTenantsResolver` returns and from `addTenantForSchema` for a schema added later.

- No code has to change: the exception is still Hibernate's `MappingException`, with the original as its cause. No application that started stops starting and none that failed starts. No setting is involved.
- A `hasOne` keeps the message of Hibernate, `persistent class not known`.
- Make the target entity `MultiTenant`, map it on every tenant schema with `datasource 'ALL'` or by naming each schema, or use the `DISCRIMINATOR` mode.

## GORM: a cascadeValidate that names no mode is refused when the mapping is read

`cascadeValidate` is one of `default`, `none`, `owned` or `dirty`, in any letter case. As of 7.0.19, a value that names none of them, such as `true`, `false`, an empty string or a misspelling, is refused when the mapping is read, and the application fails to start with `cascadeValidate must be one of default, none, owned or dirty, but was 'true'`. This holds in a `mapping` block, in `MappingBuilder.define` and in the global default, `grails.gorm.default.mapping`.

- Search domain classes, `grails.gorm.default.mapping` and shared mapping blocks for `cascadeValidate`.
- On an association, `validate()` used to fail with `No enum constant ...CascadeValidateType.TRUE` when validation reached it. Such an application now fails at startup instead.
- Where validation never reached the value, the application ran and now fails to start: a to-one that was null at every validation, an entity never validated or validated with `deepValidate: false`, and the `id` or a property that is not an association in a `mapping` block. `MappingBuilder.define` still reads the `id` entry without checking it.
- A GString that names no mode was ignored in `MappingBuilder.define` and in the `mapping` block of the other GORM datastores, such as MongoDB, and is refused now. In a Hibernate `mapping` block it was stored like a String.
- Name one of the four modes, or remove the option to get the default. A value that names a mode is read as before, however it is written.

## Spring Security REST: unknown tokens

- With Redis or Grails cache, check clients and tests that expect 200 from logout (`/api/logout` by default) for an unknown, expired or already removed token. Logout now returns 404, as documented and as it already does with GORM and memcached. Treat 404 from logout as already logged out.
- Search for direct calls to `removeToken` and handle `TokenNotFoundException` when the token may be missing. To keep returning 200, provide a `tokenStorageService` bean that catches this exception when delegating `removeToken`. There is no compatibility setting.
- With memcached, update tests for tokens longer than 250 bytes: instead of 500, expect 404 on logout and 401 by default on validation. With bearer tokens disabled, check `grails.plugin.springsecurity.rest.login.failureStatusCode` for the validation status. An empty or absent token still gives 400 on logout.

## Spring Security Core: a request without a certificate reaches the login form with X.509

- **With `useX509` and the default `x509.continueFilterChainOnUnsuccessfulAuthentication` of `true`, a request that needs authentication and has no usable certificate is answered with a 302 to `/login/auth` (`/login/authAjax` for Ajax), not a 403.** The same holds for a certificate that maps to no user. A certificate that maps to a user, a certificate on a URL that needs a role the user lacks, and `continueFilterChainOnUnsuccessfulAuthentication: false` are unchanged.
  - Search for tests and clients that expect a 403 for a request without a certificate, and for `useX509` in the configuration.
  - To keep the 403, define `authenticationEntryPoint(Http403ForbiddenEntryPoint)` in `grails-app/conf/spring/resources.groovy`. Do not set `x509.continueFilterChainOnUnsuccessfulAuthentication` to `false` for it: a certificate that fails authentication then ends in a server error on every URL, public ones included.
  - `authenticationEntryPointBeanClass` applies to the entry point that X.509 keeps when the entry point can be built for the login form. The plugin builds it once at startup, as the default definition does: `auth.loginFormUrl` as the constructor argument, then `ajaxLoginFormUrl`, `forceHttps`, `useForward`, `portMapper`, `portResolver` and `redirectStrategy`, then its initialization. A class with no login-URL constructor or without those properties, such as `Http403ForbiddenEntryPoint`, or one whose constructor, setter or initialization throws for the configured values (a blank or relative `auth.loginFormUrl` for the default class), gives the bare 403 built with no arguments, as before, and the application still starts. A warning in the log names the class and the cause.
  - With `interceptUrlMap` or `Requestmap`, add a rule that permits `/login/**`.

## GORM for Hibernate: the total of a grouped paged criteria counts the groups

With Hibernate 5, the `totalCount` of a paged criteria result that uses a `groupProperty` projection, as in `Item.createCriteria().list(max: 10) { projections { groupProperty('city') } }`, was the number of rows before grouping, so a page of 3 groups from 6 rows reported a total of 6. As of 7.0.19 the total is the number of groups, as the page it belongs to is. Criteria without a grouping projection count rows as before, and so does a grouping that is set on the criteria of an association (a nested `createCriteria`) or a criteria whose root is an interface that one mapped class implements. A criteria whose root is an interface that several unrelated mapped classes implement keeps the count that 7.0.x gave: Hibernate runs one count for each implementing class, so reading `totalCount` can return the count of one of them, or fail with an exception, as it did before.

- Search for `groupProperty` in criteria that are paged with `max` or `offset` and whose `totalCount` is read, in a controller, a view or a pagination tag.
- Code that paged through the result by `totalCount` now stops after the last group, and code that worked around the larger number needs no workaround for a criteria. A page of a `where` query or a `DetachedCriteria` still counts the rows, so keep a workaround there.
- Code that needs the old ungrouped row count has to obtain it separately, with a second criteria that has the same restrictions and `projections { rowCount() }` instead of the grouping projection.

## A `where` query that compares a property of an alias the query cannot write

A comparison that names an alias of a class (`def t = Team`) is written inside an `exists(...)` subquery when a path of the alias that follows an association to its identifier is on the right, as in `exists(Club.where { id == t.club.id })`. With the alias on the left (`t.name == name`, `t.club.id == id`) the query reads as in 7.0.x, which leaves the comparison out, so write the alias on the right. The path on the right is not written in `notExists`, `inList`, `notIn` or aggregate subqueries, including one nested in `exists`, for another property of the association (`name == t.club.name`), through a collection (`t.players.id`), or through an alias spelled like a generated subquery root (`Team_alias`): there the query fails with a `MissingPropertyException`, as in 7.0.x. A path through a collection that ends in `id` fails when the query runs, with a `QueryException`. A path on the right compared with a local variable or a literal now stops compilation with `Cannot write the comparison`; a local variable named like a property (`def id = 2L`) is no longer taken for the property. An alias of a property (`def c = club`) is written on the association as it always was. Dynamic finders now use the declared outer alias, so the same `exists` comparison also works with `findAllByNameLike`.

- Search the `where` queries that declare an alias for a comparison of an alias path with a local variable, and compare with a property of the queried class or move the condition into a subquery.

## GORM for Hibernate 5: composite id sorts, a sorted hasMany and a criteria builder of its own

- Sorting a domain class with a composite id by a property of the id threw a `NullPointerException` and now sorts (issue #14451). A default `sort` of a `hasMany` that names a property the associated entity lacks failed at startup with a `NullPointerException` and now fails with a message that names the association and the sort. A sort by a property of an association on a criteria builder constructed with a session factory, `new HibernateCriteriaBuilder(Book, sessionFactory).list(sort: 'author.name') { }`, threw `Unexpected: class is not a domain class` and now gives what the criteria builder of the class gives for the same call (the datastore of the class is looked up when a sort needs it, so `grails.gorm.leftJoinAssociationSort` and the join type of the `fetch` argument apply). A class that GORM does not know, and the session factory of a tenant with `SCHEMA` multi-tenancy, still throw.
- No call that worked before changes its result, so there is nothing to search for or to keep.

## GORM for Hibernate: deleteAll and updateAll reject max and offset

With Hibernate 5, `deleteAll()` and `updateAll(Map)` on a where query or a detached criteria run one `delete` or `update` statement that has no row limit. A query that carried `max` or an `offset` other than 0 wrote to every matching row, so `Person.where { age > 18 }.max(2).deleteAll()` deleted all of them. As of 7.0.19 `deleteAll()` and `updateAll(Map)` throw an `InvalidDataAccessResourceUsageException` that names the `max` or `offset` value, and write nothing. An `offset(0)` skips no rows, so a query that has only that still writes its matching rows, as before.

- Search for `deleteAll` and `updateAll` on queries that also call `max` or `offset`, in where queries, detached criteria and dynamic finders that build one.
- To write every matching row, as before, call `deleteAll()` or `updateAll(Map)` on the query before `max` or `offset` is applied to it.
- To limit the rows written, select the ids first with the limit on that query, then write by id: `def ids = Person.where { age > 18 }.max(2).property('id').list()` and `Person.where { id in ids }.deleteAll()`.

## JAXB 4.0.10: DOCTYPE declarations and numbers that do not fit their type

Grails 7.0.19 manages JAXB 4.0.10, which rejects a `<!DOCTYPE>` in a document that it parses itself, and leaves a number that does not fit its type unset without an exception. Grails reads XML requests with `XmlSlurper`, and Hibernate 5 reads its mapping and configuration files with a parser of its own, so neither is affected.

- Search the code for `JAXBContext`, `Unmarshaller`, `JAXB.unmarshal` and `DatatypeConverter`, and the dependencies for libraries that unmarshal XML with JAXB, such as SOAP clients. Without any, nothing changes.
- A document with a `<!DOCTYPE>` unmarshalled from an `InputStream`, a `Reader`, a `File` or a `StreamSource` now fails with an `UnmarshalException` whose cause reports `DOCTYPE is disallowed`, which `JAXB.unmarshal` wraps in a `DataBindingException`. For documents the application trusts, parse them with a parser of its own, a `DocumentBuilder`, an `XMLStreamReader` or an `XMLReader` in a `SAXSource`, and unmarshal the result. Creating the `JAXBContext` with `org.glassfish.jaxb.disableXmlSecurity` set to `true`, or setting the system property of the same name, also reads them, but turns off all the XML security of JAXB, including the protection from external entities.
- A decimal with an exponent, such as `1E3`, bound to a `BigDecimal`, and an integer outside the range of an `int`, bound to an `int` or an `Integer`, are left unset and only reported to the `ValidationEventHandler`. JAXB 4.0.9 read `1E3` and wrapped the integer around. A value in an attribute that JAXB cannot convert, for which JAXB 4.0.9 threw an exception out of `unmarshal`, is left unset too: a value that JAXB rejects for a number, such as `abc`, or `1.0` for an `Integer`, and a value that is not a date for a `Calendar` or a duration for a `Duration`. An exception that the setter of a property throws for a value in an attribute, which JAXB 4.0.9 also threw, is reported too, and the property keeps what the setter assigned before it threw, as for an element. JAXB reads some malformed integers, such as `1-2` as `-12` and an empty value as `0`, as 4.0.9 did, so no handler fails on them. The property keeps its value, `null` or `0` unless the class initializes it; an `int` bound to an element is set to `0`; in a list, JAXB adds `null` for such a value in an element, and keeps only the values before it in an `@XmlList` attribute. To fail on such a value, set a handler that returns `false`, which makes `unmarshal` throw an `UnmarshalException`. An application that relied on the exception for an attribute needs such a handler. It also fails on a value that JAXB rejects in an element, which JAXB 4.0.9 already left unset. JAXB does not report a value it leaves unset in the `@XmlValue` property of the class given to `unmarshal(source, Amount.class)` as the declared type, as 4.0.9 did not for `abc`; to fail on it, unmarshal without the declared type, which needs `@XmlRootElement` on the class.
- `jakarta.xml.bind-api` 4.0.6, which Grails 7.0.19 manages with JAXB 4.0.10, makes `DatatypeConverter` reject an integer, a decimal, a date or a time of more than 10,000 characters, also without any unmarshalling: `parseInteger` and `parseDecimal` throw a `NumberFormatException`, and `parseDateTime`, `parseDate` and `parseTime` an `IllegalArgumentException`. `jakarta.xml.bind-api` 4.0.5 read them. The system property `jakarta.xml.bind.DatatypeConverter.maxLexicalLength` sets the limit, and `0` turns it off. Unmarshalling does not apply it.

## Jackson 2.23: overlong UTF-8 in JSON

- Jackson 2.23.1 fails with a `JsonParseException` on JSON bytes that encode a character in more bytes than UTF-8 allows, such as `C0 AF` for `/`, or a code point above `U+10FFFF`. Jackson 2.22.4 read them. When an `ObjectMapper` reads a string with such bytes into a property of a bean, it wraps the `JsonParseException` in a `JsonMappingException`, as it already did for other invalid UTF-8; `JsonProcessingException` covers both. Only JSON that the application reads with Jackson, with an `ObjectMapper` of its own or through a library, is affected. Grails binds JSON requests with a parser of its own.

## Selenium and JUnit versions with the Spring dependency management plugin

- In 7.0.18, an application with the Spring dependency management plugin, which the Grails Gradle plugin applies unless `springDependencyManagement` is `false` in the `grails` block, got Spring Boot 3.5.16's Selenium 4.31.0 and JUnit 5.12.2 (Platform 1.12.2) for the Selenium and JUnit modules that both BOMs manage and the Grails BOM does not list itself, such as `selenium-api`, `selenium-remote-driver`, `selenium-support` and `junit-platform-reporting`, instead of the Grails BOM's 4.38.0 and 5.13.4 (Platform 1.13.4). From 7.0.19 they get the Grails BOM's versions, as a 7.0.18 build without the plugin did; a Maven build that imports the Grails BOM gets them too. From an earlier release, compare the application's own dependencies, as both BOMs managed other versions there.
- If browser or JUnit Platform tests behave differently after the upgrade, compare `./gradlew dependencies` before and after for the configuration they run with: `--configuration integrationTestRuntimeClasspath` for integration tests, among them the Geb browser tests of a generated application, and `--configuration testRuntimeClasspath` for unit tests.

## Spring Security: a remember-me login is redirected only for a GET page request

- A request that logs in through the remember-me cookie was handed to the authentication success handler, which redirected it and stopped the filter chain, so a POST, PUT, PATCH, DELETE, HEAD or Ajax request became a GET or the Ajax success URL and its action never ran. The request for the login form (`auth.loginFormUrl`, compared by its path) was redirected as well, which bounced a remembered user between it and the page that needed a full login.
- Now only a GET that is not an Ajax call and not the request for the login form is redirected. Any other request goes on down the filter chain as the remembered user, so it reaches its action if the access rules allow that user, and the filter saves nothing in the request cache for it.
- The success handler is still called after `onSuccessfulAuthentication`, once, for the requests that are redirected, so a subclass of `GrailsRememberMeAuthenticationFilter` that overrides `onSuccessfulAuthentication` behaves as it did, with or without `super`.
- Search for a custom `authenticationSuccessHandler` that relied on a remember-me login of a non-GET or Ajax request: it is not called for such a request now. Override `onSuccessfulAuthentication` in a subclass of the filter, calling `super`, for logic that such a login needs.

## GORM for Hibernate 5: the query cache follows the `cache` option of a criteria

- A query is put in the query cache when the mapping of its entity caches, or when `cache: true` or `cache(true)` asks for it; an explicit `false` keeps it out. `hibernate.cache.queries` also caches every query except a criteria query, of which it caches only the count query of a page, and with it a static `list(cache: false)` and the count query of a paged list are still cached, as before. With Hibernate 5, some queries were cached against `cache: false` or `cache(false)`, and some were cached only because of the mapping of an entity they sort through.
- Search for `cache(false)`, `cache: false` and a `sort:` through an association (`sort: 'author.name'`) next to a cached entity. A criteria list with `cache(false)` in the closure, a `list`, `findAllWhere`, `findWhere`, `find(example, args)` or `findAll(example, args)` with `cache: false`, and a sort through a cached association on an entity that does not cache, are not cached now.
- The closure speaks last: `cache(false)` in the closure wins over `cache: true`, so `list(max: 2, cache: true) { cache(false) }` stays out of the cache and `cache: true` does not restore the old result; remove the `cache(false)` call. `cache(true)` in the closure wins over `cache: false`, so `list(max: 2, cache: false) { cache(true) }` is cached now.
- To cache a query again, ask for it on that query with `cache: true` or `cache(true)`, and leave out `cache: false` and `cache(false)`. A criteria query with `lock: true` is not put in the query cache, whatever `cache` says.

## Negated conditions on an embedded value in MongoDB

- A negated condition on an embedded value (`address { ne('city', x) }`, `not { address { eq('city', x) } }`, `where { address.city != x }`) also matches an owner with no embedded value on MongoDB (issue #17187). This is unchanged by default.
- `grails.mongodb.requireEmbeddedValueForNegation: true` leaves that owner out, as Hibernate does; `false` is the default in Grails 7 and 8 and keeps the previous result; Grails 9 turns it on and Grails 10 removes it. Search for `ne`, `not`, `notIn` and `!=` on embedded properties before turning it on. An owner whose embedded value exists with the property unset still matches.
- With or without the setting: a `not` or an `or` inside an embedded block now returns the owners that satisfy it instead of none, a subquery inside an association block is run, and `eqProperty` and the other property comparisons inside an embedded block now throw `UnsupportedOperationException` where they matched no owner.

## GORM for Hibernate 5: dynamic finders on a `DetachedCriteria` use its alias

- `findBy`, `findAllBy`, `countBy`, `findOrCreateBy` and `findOrSaveBy` called on a `DetachedCriteria` that declares an alias, as in `new DetachedCriteria(Team, 't')` or `Team.where { def t = Team; … }`, now use the declared alias.
- A join type requested through the alias, as in `join('t.club', JoinType.INNER)`, was ignored and now applies. `findBy` can return `null`, `findAllBy` can return fewer instances and `countBy` can report a lower count. `findOrCreateBy` returns a new instance where it found one, and `findOrSaveBy` saves a new one. To keep the earlier results, request `JoinType.LEFT` or remove the request.
- `join('t.club')` without an explicit join type now fetches the club with the team. This is a fetch request, not an inner join: teams without a club are retained. With `max` or a positive `offset`, a requested collection such as `t.players` is loaded separately on access so it contains all its elements. Previously the finder ignored the alias-qualified fetch request. Remove the `join('t.club')` call to keep the original fetch behavior.
- A sort through the alias, as in `order('t.name')` or `sort: 't.name'`, was ignored and now sorts. When `sort: 't.club.name'` creates an inner join (the default), both the list and the count exclude teams without a club. With `grails.gorm.leftJoinAssociationSort` enabled or an explicit `join('t.club', JoinType.LEFT)`, both retain those teams. To keep the earlier results, remove the sort.
- `this.` named the queried class in these finders and no longer does, as in `list()`. A join or a sort through `this.` is ignored, and a criterion or a subquery that uses `this.` throws. Use the declared alias for outer references: in a subquery on `u`, `eqProperty('t.id', 'u.id')` compares the outer and inner teams. Omit the prefix only for properties of the current query: `eqProperty('id', 'u.id')` compares the inner team with itself.
- In a projection, replace `property('this.name')` with `property('t.name')`. The former returned team names but now throws.
- If the root alias matches an association name, a criterion can silently select different rows. With `new DetachedCriteria(Team, 'club')`, `eq('club.id', 2L)` used to match teams in club 2; it now matches the team whose own id is 2, just as `list()` does. To keep filtering by the club id, rename the root alias to `t` and keep `eq('club.id', 2L)`.
- A criterion can now reference a direct property of the root, such as `eq('t.name', 'United')`. This does not enable deeper paths in criteria: `eq('t.club.name', 'Arsenal')` still throws.

The following changes affect `list()`, `count()`, `find()` and the dynamic finders alike:

- Inside a subquery with its own alias `u`, `join('this.club', JoinType.INNER)` now excludes teams without a club, just like `join('club', JoinType.INNER)` and `join('u.club', JoinType.INNER)`. Previously the `this.` join was ignored in `exists` and `notExists`; remove it if no club is required. This does not change the meaning of `this.` on the enclosing aliased criteria.
- An unnamed `exists`, `notExists`, `inList`, `notIn` or aggregate subquery that compares a property with the enclosing query's alias now compares with the enclosing row. For example, `id == max('id').of { club == t.club }` now selects the highest team id in each club. Previously it selected only the highest team id among teams with a club. To request that earlier result explicitly, use `id == max('id').of { club != null }`. For other subqueries, express the intended filter rather than relying on the old comparison with the wrong row.
- A root alias such as `club_alias0` no longer causes a duplicate-alias exception when the query joins `club`. There is no earlier result to preserve; use a distinct root alias if the query must also run on the earlier release.

Search for `new DetachedCriteria(` with a second argument and for `where` closures that declare an alias, such as `Team.where { def t = Team; … }`. Check their `list`, `count`, `find` and dynamic finder calls.

# After the Upgrade

## Verification Checklist

Run verification through public application behavior, not only compilation.

- `gradle/wrapper/gradle-wrapper.properties` points to the intended Gradle version, and the build runs on Java 17 or later.
- `gradle.properties` sets `grailsVersion` and no longer sets `gormVersion`, `grailsGradlePluginVersion` or `groovyVersion`.
- No Gradle file contains a coordinate that `RENAME.md` lists as renamed, and no dependency that the Grails BOM manages carries an explicit version without a reason.
- `./gradlew build` succeeds, including the tests. A failure of `FindMainTask` means no `Application` class was found.
- The compiler output contains no data binding warning that asks for a parent class or a command object to be recompiled.
- No application source imports a `javax.` package that moved to `jakarta.`.
- The application starts without `NoClassDefFoundError` or `ClassNotFoundException`. For the Hibernate second-level cache and for Quartz, see step 12 of "Grails 7.0.0" and "Grails 7.0.16".
- URL mappings resolve as before. Incorrect resolution can mean that the compile configuration tasks did not run or were cached incorrectly.
- Exercise pages that use layouts, multipart uploads with many parts, and JSON and XML endpoints that render dates, times and enums. Compare the output with what API clients expect.
- Exercise requests that interceptors with `uri` matching should and should not intercept, with the deployed context path, including encoded and matrix-parameter variants of a protected path.
- With multi-tenancy, exercise code that runs without a tenant, lookups by id across tenants, and the tenant resolver in development.
- Exercise binding of command objects, nested `Validateable` objects and entities compiled outside `grails-app/domain`, with both allowed and protected properties.
- Run the functional tests with a container runtime available when they extend `ContainerGebSpec`.
- With the Spring Security REST plugin, exercise an OAuth login that passes a `callback` parameter, and with encrypted JWTs a login, a token refresh and a request with a token issued before the upgrade, which must be rejected.
- With Micronaut, confirm that the build applies `grails-micronaut-bom` as `enforcedPlatform` and that `java -jar` starts the packaged application.

