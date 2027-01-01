---
name: grails-datastore-developer
description: Guide for changing the Grails Data layer (grails-datastore-core, grails-datamapping-core and the datastore modules), covering what a pull request holds, module layering, database variance, stateful builders such as DetachedCriteria, internal API, cross-datastore and cross-version parity, and how to test and review such changes
license: Apache-2.0
---
<!--
SPDX-License-Identifier: Apache-2.0

Licensed to the Apache Software Foundation (ASF) under one or more contributor license agreements; and to You under the Apache License, Version 2.0.
-->

## What I Do

- Keep a pull request to the issue it fixes, and check the surface the change touches so that it breaks nothing.
- Keep the layering: `grails-datastore-core` and `grails-datamapping-core` hold logic that every datastore needs, and each datastore module holds what only its engine knows.
- Keep the differences between databases and between Hibernate versions in one declaration per module.
- Guide changes to stateful builders and caches, where a fix to one way in leaves the others behind.
- Say how such a change is tested and how a review comment about it is answered.

## When to Use Me

Activate this skill for changes under:

- `grails-datastore-core` and `grails-datamapping-core`: criteria, queries, validation, the `Datastore` and `Session` contracts.
- `grails-data-hibernate5`, `grails-data-hibernate7`, `grails-data-mongodb`, `grails-data-neo4j`, `grails-data-simple` and any future datastore module.
- A review comment or a bug report that shows a symptom in one of them. Use the protocol below before the fix, not after it.

Use `hibernate-developer` as well for Hibernate 7 binding and SQM work, and `test-fixer` to run and read the results.

## Scope: What a Pull Request Holds

A pull request that fixes a bug is judged on the behavior it claims to fix, on any regression it causes against its base branch, and on defects in the code it adds, also when that code is behind a setting the pull request adds. It is not judged on a case that behaves the same on the base branch. Before you call a finding a regression, from a reviewer, from a review agent or from your own reading, run it on the target branch without your change and put the result in the reply:

| What the run shows | What happens |
|---|---|
| It behaves the same without the change | Optional: a new issue and a reply. It never holds the pull request. |
| The change breaks it, with any setting | Fix it in the pull request |
| It is a defect in the code the pull request adds, also behind a setting | Fix it in the pull request |
| The example in the issue still fails | Fix it in the pull request |

- The reply says what the run showed and names the new issue. The description lists that issue under "Not in this pull request".
- A fix for an in-scope finding narrows or removes what the pull request added, rather than adding a new mechanism on top of it. When it would need new machinery, the author says so and waits for the reviewers.
- While part of its own issue is left unfixed, the pull request says "Part of" that issue, not "Fixes".
- A reviewer, or an agent that helps review, writes a pre-existing finding as an optional suggestion, never as a required change. An agent takes on a pre-existing finding only when the human asks for it.
- A security fix still covers the whole vulnerability it fixes. A feature or other new functionality is not covered by this rule.
- This section governs the rest of the skill. The lists below are for fixing the issue and for finding what the change breaks, not for widening the fix.

## Layering

- **Core is universal.** A type in `grails-datastore-core` or `grails-datamapping-core` must make sense to a datastore that is not SQL. It never names a database, a dialect, a driver or a JDBC URL. A fact that differs by store reaches core as a question on `Datastore` (for example `isSchemaless()`), and each module answers it.
- **A SQL module owns its databases.** A SQL module declares the supported databases once, keyed by its own Hibernate dialect classes, and everything that depends on the database asks that one declaration: the regular expression pattern, the native SQL syntax, how a unique index treats a `null`, how H2 modes change that. Hibernate 5 and 7 render different SQL, so each module has its own table. Each Hibernate module has that declaration in `SupportedDatabase`; extend it and do not add another list of databases, dialects or modes next to it.
- **A store that is not SQL owns its own.** MongoDB, Neo4j, the in-memory datastore and a future module answer the same questions in their own module and import nothing from a SQL module.
- **Public in core is API.** Java cannot narrow visibility between artifacts, so a type that two modules share but applications must not use is public and goes in an `internal` package, with Javadoc that says it is internal, that it carries no compatibility promise and that it can change in a patch release (the generic, database-free `ClassKeyed` lookup is the example). Never put it in a docs page.
- **The DSL is the contract.** Applications meet this layer through constraints, mapping, criteria, `where` and finders. A change that alters what the DSL returns is a behavior change: state it in the docs and the upgrade notes.

## The Whole-Surface Protocol

Run it before changing a type that holds state or hides a decision: a builder, a cache, a lazy value, a lookup table, a translator. It shows what the change can break. A failure it finds that also happens without the change gets its own issue.

1. **Inventory the state.** List every field, including the ones a subclass or an inner class reaches, and the way each is copied (`clone`, `newInstance`, a shared reference).
2. **Inventory the ways in.** List every method that writes it, every method that reads it, and every caller in other modules. Do not trust a search for one name. `DetachedCriteria` is written by `add`, the criterion DSL, `order`, `sort`, `join`, `select`, `setAlias`, `createAlias`, the projection methods and the clone-and-modify methods, and read by `getCriteria`, `getProjections`, `getOrders` and by translators in the H5 builder, the H7 handlers, `JpaQueryBuilder`, `DynamicFinder`, MongoDB, Neo4j and the in-memory datastore.
3. **State the invariant in one sentence** and put it in the class Javadoc. For a deferred criteria, the invariant that #16820 proposes is: the pending closure runs once, under a lock, before any read, write or copy, and a query reads a copy. `DetachedCriteria` on 8.0.x does not have it yet: `applyLazyCriteria()` runs the closure on the criteria itself, with no lock, so do not rely on it.
4. **Enforce it at a chokepoint**, not at each call site: one method that every way in calls first. A rule that depends on each author remembering it fails at the next method someone adds.
5. **Test the invariant the change relies on.** Write a table with one row for each way in that the change touches, and assert the invariant for each (`DetachedCriteriaDeferredQuerySpec`, in review with the deferred-criteria fix, is the model). A new method then has an obvious place to go and an obvious failure if it is missed.
6. **Check what the type is shared with.** Mutable lists handed out by a getter, a shallow `clone`, a projection list shared between two objects and a reader that bypasses the accessor are the usual leaks.
7. **Remember Groovy does not enforce `private` or `protected`.** Dynamic code, `.@field` and in-class names reach the field directly, so a field being private proves nothing about who reads it.

## Before You Push

Check that the change fixes the example in the issue and breaks nothing. [Scope](#scope-what-a-pull-request-holds) says what to do with a case that fails.

1. **Name the dimensions of the change.** For a criteria translator, a `where` or finder rewrite, a validator or a constraint, go through these and pick the rows that the issue's example uses or that the change can break:
   - **The criterion**: comparison, range (`between`, `gt`), `in`/`inList`, `like`/`ilike`/`rlike`, `isNull`/`isNotNull`, `isEmpty`/`isNotEmpty`, size, property-to-property, subquery.
   - **The scope the property resolves in**: the root entity; a nested association block; a block on a relationship entity (Neo4j); an embedded component; a self-referential association; an inherited or abstract target; a composite or named id; an owner and a target that have a property of the same name.
   - **The context**: top level; inside `or`; inside `not`; an `or` nested in an `and` nested in an `or`; inside a subquery; with a projection, an order, `max`/`offset` or a join that is already there.
   - **The connection**: the default; a named one; several that all map the entity; each multi-tenancy mode.
   - **The data**: `null`; an empty collection; an owner with no row in the association; a row that matches only one branch; a row that matches none.
   - **The entry point**: every API that reaches the changed code, found by search and not from memory. `createCriteria().list`, a `DetachedCriteria` (`build`, `list`), a `where` query and a dynamic finder reach different classes (`AbstractHibernateCriteriaBuilder`, `AbstractHibernateQuery`) that build their joins in different ways, and a mapping is read by the common binder and by the module's own builder. One table runs through each of them.
2. **List the entry points and the sibling copies by search.** For each method you change: `grep` its callers, and `grep` for the sibling implementations of the same rule (the other Hibernate module, the common class and the module's own override, every `new DataBinder(` or other copy of the pattern). Each hit that the change can break, or that the issue's example goes through, is a row of the table; one that already fails the same way without the change gets its own issue. A list written from memory of the code misses the copy that has its own static method.
3. **Run the documented examples of what you change.** Find them in the reference docs of each module (`grails-data-hibernate5/docs`, `grails-data-hibernate7/docs`, `grails-data-mongodb/docs`, `grails-data-neo4j/docs`). Write each one in every place code can hold it: a class that is not a domain class, a domain class (the queried one and another), a method, a constructor, an initializer block, a field, a static field or property, a nested or anonymous class, dynamic and statically compiled. Run them on the base branch and on yours and compare. Fix what the change breaks with default settings, and explain every other difference in the PR. A test built from the reported case does not find what a change breaks elsewhere: a fix for where queries passed the module suites while a documented subquery, `firstName in where { ... }.firstName`, silently lost its restriction inside a query on another class.
4. **Write the table first.** One data-driven spec: the cases of the issue, and the controls that show existing behavior holds, each asserting the rows a known fixture returns. The fixture holds the row that only each branch matches and a row that matches nothing, because the bug in a disjunction is the row that is silently dropped. Pin it in the module that owns the fix, and in the TCK or a shared module only when the fix is for every datastore that runs it.
5. **Make the rule one decision.** If the cases in the table need the same "where does this resolve" answer in several places, move it to one method and test that method with the table.
6. **Test what a fail-fast check must accept.** Before a startup validator rejects a configuration, list every valid layout it can see (single datasource, named, several that all map the same entity, a tenant owner that points at a non-tenant entity) and assert each starts.
7. **Check every sentence that describes behavior.** A line in the docs or an upgrade note is a claim: read the generated schema, the SQL or the Cypher and compare it to the sentence. Do not describe the mapping block when the behavior follows the declaration order.
8. **Say what you covered.** The PR description lists the rows of the table, and names the issue filed for each failing case that is not in the pull request.

## Reviews

- A review comment that shows a bug is first run on the target branch without your change. [Scope](#scope-what-a-pull-request-holds) then says whether it is fixed here or gets its own issue.
- A review that cites a file and a line tells you which entry point to test. Before you reply that a case does not reproduce, make a test reach that line: follow the callers from the public API to it, or run the case with a log line there. If your test never reaches it, you have not tried the case; ask which API the reviewer called, and do not answer that it passes.
- When a reviewer's fix and an earlier reviewer's fix pull in different directions, say so and pick one in the reply. Do not satisfy each in turn.
- Reply on the thread with the commit that fixes it. Never resolve a thread.
- A decision about behavior that a reviewer can reasonably question goes in the Javadoc and in the PR description, not only in a reply.

## Parity

- **Across datastores.** A change to shared criteria, query or validation code must run the suites of the other datastores that use it: `grails-datamapping-core-test` (the shared in-memory TCK suite), `grails-data-simple`, `grails-data-mongodb` (core and bson), `grails-data-neo4j` (core), and both Hibernate modules.
- **Across Hibernate versions.** Hibernate 5 is the reference for behavior. When Hibernate 7 differs, match Hibernate 5. When Hibernate 5 was wrong and was never documented, fix it and make the reference docs state the behavior, for both versions. When a difference is deliberate, document it where users look for it. A difference that a pull request meets, and that is there without its change, gets its own issue.
- **Across branches.** A fix lands on the oldest branch it applies to and merges up. A change that rewrites code already merged to an older branch will conflict on the merge-up: say so in the PR.

## Testing

- Test a dialect-dependent behavior against the real database with Testcontainers, not only with a table of pattern strings: PostgreSQL, MySQL, MariaDB and Oracle are available in the Hibernate 7 module, and Db2 where the machine allows. A string table is a cheap addition, not the proof.
- Pin user-visible behavior with integration scenarios in `grails-test-examples` for both `hibernate5` and `hibernate7`, and with unit specs in the owning module. Probe Hibernate 5 first, and read the reference docs, before deciding what the right answer is.
- Reproduce a bug as a failing unit spec in the module that owns it before fixing it, not through a downstream functional failure.
- Use `HibernateGormDatastoreSpec` for anything that needs real Hibernate wiring, and read the schema it produces when the bug is about the schema.
- Run Gradle one task at a time on a laptop. Use `cleanTest` and `--no-build-cache`, and judge the result from the XML under `build/test-results`, not from a piped exit code. A `--tests` filter on a module that has a suite class reports an `initializationError` for the suite, because the filter leaves the suite nothing to discover (the message is `NoTestsDiscoveredException: Suite [...] did not discover any tests`). The same message also comes from a suite whose package selector is stale, so the message does not tell the two apart. Run the module once without the filter: if the suite reports the same failure there, it is not the filter, it is a failure of the suite to report, and no spec result excuses it. Set the entry aside only when the unfiltered run has no such failure and the XML of every requested spec shows the tests you expect, none skipped and none missing. Any other initialization failure is a failure, and a run in which a requested spec has no XML did not run it.
- Run `codeStyle` and CodeNarc before committing. PMD and SpotBugs run only where a module enables them.

## Pitfalls to Avoid

- Do not grow a pull request beyond its issue. A case that already failed before the change gets its own issue.
- Do not add a second list of databases, dialects or modes. Extend the one declaration.
- Do not put database names, SQL, or JDBC knowledge in a core type.
- Do not hand out a mutable list that a translator may change. Hand out a copy, or an unmodifiable view.
- Do not make a copy shallow when the thing it holds is a node that can be changed later: copy junctions, associations and projections too.
- Do not cache a derived value next to the state it derives from. The two will diverge the first time something changes the state directly.
- Do not publish an internal type without the internal-API Javadoc, and do not document it for users.

## Is this change dialect-dependent?

Look it up in `dialect-capabilities.md` (generated from the Hibernate `Dialect` classes; regenerate with `dialect-capabilities/regen.sh` beside it). List the capabilities the change relies on; if every dialect has the same reported value for each, the change is dialect-independent and needs no container run. A row marked **not reported** (every cell `n/a`) means that the Hibernate version has no such method, not that the databases agree: look it up in the other Hibernate table, and if none reports it, treat it as dialect-dependent (null ordering is the example). Where they differ, the differing dialects need a Testcontainers run, or the PR states why the difference cannot matter. A change that only builds JPA predicates and never renders SQL relies on nothing in the table; say so in the PR.
