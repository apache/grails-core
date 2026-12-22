/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  "License"); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */
package grails.gorm.tests

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import org.hibernate.EmptyInterceptor
import org.hibernate.Hibernate
import org.hibernate.proxy.HibernateProxy
import org.hibernate.resource.jdbc.spi.StatementInspector
import spock.lang.AutoCleanup
import spock.lang.IgnoreIf
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Merge of a new, a detached and a managed instance, for each kind of id, with and without an interceptor that calls
 * no instance transient (the subclass): the number of inserts and updates the merge writes.
 */
@Issue('https://github.com/apache/grails-core/issues/14354')
class MergeStatementMatrixSpec extends Specification {

    @Shared boolean neverTransient = false

    @Shared List<String> kinds = ['generated', 'assigned']

    @Shared List<String> statements = Collections.synchronizedList(new ArrayList<String>())

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(
            DatastoreUtils.createPropertyResolver(settings()),
            MxGenerated, MxAssignedNoVersion, MxAssignedVersioned
    )

    protected Map<String, Object> settings() {
        [(Settings.SETTING_DB_CREATE): 'create-drop',
         'hibernate.session_factory.statement_inspector': new MxSqlCapture(statements)]
    }

    static Object fresh(String kind, String key) {
        switch (kind) {
            case 'generated': return new MxGenerated(title: key)
            case 'assigned': return new MxAssignedNoVersion(id: key, title: key)
            case 'versioned': return new MxAssignedVersioned(id: key, title: key)
            default: throw new IllegalArgumentException(kind)
        }
    }

    static Object stored(String kind, String key) {
        Object instance = fresh(kind, key)
        instance.merge(flush: true)
    }

    long count(String kind, String prefix) {
        statements.count { it.toLowerCase().startsWith(prefix) && it.toLowerCase().contains(table(kind)) }
    }

    static String table(String kind) {
        [generated: 'mx_generated', assigned: 'mx_assigned_no_version', versioned: 'mx_assigned_versioned'][kind]
    }

    static Class entityClass(String kind) {
        [generated: MxGenerated, assigned: MxAssignedNoVersion, versioned: MxAssignedVersioned][kind]
    }

    @Unroll
    void "merge of a new #kind instance writes one insert"() {
        given:
        String key = "new-${kind}"

        when:
        statements.clear()
        MxGenerated.withNewTransaction { fresh(kind, key).merge(flush: true) }

        then: 'an assigned id without a version is also updated after its insert (#17045)'
        count(kind, 'insert') == 1
        count(kind, 'update') == (kind == 'assigned' ? 1 : 0)

        where:
        kind << kinds
    }

    @Unroll
    void "merge of a detached #kind instance #changeText"() {
        given:
        String key = "det-${kind}-${change}"
        Object detached = MxGenerated.withNewTransaction { stored(kind, key) }

        when:
        if (change) {
            detached.title = key + '-changed'
        }
        statements.clear()
        MxGenerated.withNewTransaction { detached.merge(flush: true) }
        String title = MxGenerated.withNewTransaction { entityClass(kind).list()*.title.find { it == key + '-changed' } }

        then:
        count(kind, 'insert') == 0
        count(kind, 'update') == (change ? 1 : 0)
        title == (change ? key + '-changed' : null)

        where:
        [kind, change] << [kinds, [true, false]].combinations()
        changeText = change ? 'writes one update' : 'writes nothing'
    }

    @IgnoreIf({ instance.neverTransient })
    @Unroll
    void "a second merge of a new #kind instance before the first insert runs stores the newer values (#form)"() {
        given:
        String key = "twice-${kind}-${form}"

        when:
        statements.clear()
        MxGenerated.withNewTransaction {
            Object first = fresh(kind, key)
            first.merge()
            if (form == 'same instance') {
                first.title = 'newer'
                first.merge(flush: true)
            } else {
                Object second = fresh(kind, key)
                second.title = 'newer'
                second.merge(flush: true)
            }
        }
        List<String> titles = MxGenerated.withNewTransaction { entityClass(kind).list()*.title }

        then:
        titles.contains('newer')
        !titles.contains(key)

        where:
        [kind, form] << [kinds - 'generated', ['same instance', 'another instance with the same id']].combinations()
    }

    @IgnoreIf({ instance.neverTransient })
    @Unroll
    void "a #kind instance merged and then changed and merged as #form, flushed first: #flushFirst, ends as one row with the newer title"() {
        given:
        String key = "again-${kind}-${form}-${flushFirst}"

        when:
        MxGenerated.withNewTransaction {
            Object first = fresh(kind, key)
            Object merged = first.merge(flush: flushFirst)
            switch (form) {
                case 'the same instance':
                    first.title = key + '-newer'
                    first.merge(flush: true)
                    break
                case 'the instance merge returned':
                    merged.title = key + '-newer'
                    merged.merge(flush: true)
                    break
                case 'a second instance with the same id':
                    Object second = fresh(kind, key)
                    second.title = key + '-newer'
                    second.merge(flush: true)
                    break
                default:
                    first.title = key + '-newer'
                    first.merge(flush: false)
                    first.title = key + '-newest'
                    first.merge(flush: true)
            }
        }
        List<String> titles = MxGenerated.withNewTransaction { entityClass(kind).list()*.title.findAll { it.startsWith(key) } }

        then:
        titles == [key + (form == 'the same instance, changed twice' ? '-newest' : '-newer')]

        where:
        [kind, flushFirst, form] << [
                ['assigned', 'versioned'],
                [false, true],
                ['the same instance', 'the instance merge returned', 'a second instance with the same id', 'the same instance, changed twice']
        ].combinations().findAll { kind, flushFirst, form ->
            // a versioned instance is flushed, then merged again without its version: 7.0.x refuses it, and so does this
            !(kind == 'versioned' && flushFirst && form != 'the instance merge returned')
        }
    }

    @IgnoreIf({ instance.neverTransient })
    void "merge of a new versioned instance with the id of a committed row is refused whether or not the session loaded the row, and the row is kept"() {
        given:
        String key = 'committed-versioned'
        MxGenerated.withNewTransaction { fresh('versioned', key).merge(flush: true) }

        when:
        Throwable unloaded = null
        try {
            MxGenerated.withNewTransaction { new MxAssignedVersioned(id: key, title: 'overwritten').merge(flush: true) }
        }
        catch (Throwable e) {
            unloaded = e
        }
        Throwable loaded = null
        try {
            MxGenerated.withNewTransaction {
                MxAssignedVersioned.get(key)
                new MxAssignedVersioned(id: key, title: 'overwritten').merge(flush: true)
            }
        }
        catch (Throwable e) {
            loaded = e
        }
        String title = MxGenerated.withNewTransaction { MxAssignedVersioned.get(key).title }

        then: 'the load of the row does not turn the refusal into an overwrite'
        unloaded != null
        loaded != null
        refusedAsDuplicate(unloaded)
        refusedAsDuplicate(loaded)
        title == key
    }

    void "merge of a new instance with the id of a committed row overwrites it when the class has no version"() {
        given:
        String key = 'committed-unversioned'
        MxGenerated.withNewTransaction { new MxAssignedNoVersion(id: key, title: 'stored').merge(flush: true) }

        when:
        MxGenerated.withNewTransaction { new MxAssignedNoVersion(id: key, title: 'overwritten').merge(flush: true) }
        String title = MxGenerated.withNewTransaction { MxAssignedNoVersion.get(key).title }

        then:
        title == 'overwritten'
    }

    @IgnoreIf({ instance.neverTransient })
    void "merge of a new versioned instance with the id of a row that the session inserted, cleared and loaded again is refused as for a committed row"() {
        given:
        String key = 'cleared-versioned'

        when:
        Throwable unloaded = null
        MxGenerated.withNewTransaction { fresh('versioned', key + '-ref').merge(flush: true) }
        try {
            MxGenerated.withNewTransaction { new MxAssignedVersioned(id: key + '-ref', title: 'overwritten').merge(flush: true) }
        }
        catch (Throwable e) {
            unloaded = e
        }
        Throwable cleared = null
        try {
            MxGenerated.withNewTransaction {
                fresh('versioned', key).merge(flush: true)
                MxAssignedVersioned.withSession { it.clear() }
                MxAssignedVersioned.get(key)
                new MxAssignedVersioned(id: key, title: 'overwritten').merge(flush: true)
            }
        }
        catch (Throwable e) {
            cleared = e
        }

        then: 'the row that the session inserted is not the instance that is loaded after the clear, so the workaround does not apply'
        unloaded != null
        cleared != null
        refusedAsDuplicate(unloaded)
        refusedAsDuplicate(cleared)
    }

    @IgnoreIf({ instance.neverTransient })
    @Unroll
    void "merge of a new versioned instance with the id of a row that an earlier transaction of the same session inserted by #firstWay is refused, and the row is kept"() {
        given:
        String key = 'earlier-transaction-' + firstWay.replace(' ', '-')
        Throwable refused = null

        when:
        MxGenerated.withNewSession {
            MxGenerated.withTransaction {
                if (firstWay == 'merge') {
                    fresh('versioned', key).merge(flush: true)
                }
                else {
                    fresh('versioned', key).save(flush: true, failOnError: true)
                }
            }
            try {
                MxGenerated.withTransaction {
                    new MxAssignedVersioned(id: key, title: 'overwritten').merge(flush: true)
                }
            }
            catch (Throwable e) {
                refused = e
            }
        }
        String title = MxGenerated.withNewTransaction { MxAssignedVersioned.get(key).title }

        then: 'the insert of the first transaction is done, so the second instance is not a detached instance of that row'
        refused != null
        refusedAsDuplicate(refused)
        title == key

        where:
        firstWay << ['merge', 'save']
    }

    /**
     * The merge was refused and did not overwrite the row: the insert of a second row broke the primary key of the table of the
     * entity, or, when the session had loaded the row, the update of the row that the instance without a version stood for
     * matched no row.
     */
    private static boolean refusedAsDuplicate(Throwable throwable) {
        for (Throwable cause = throwable; cause != null; cause = cause.cause == cause ? null : cause.cause) {
            if (cause.message?.toUpperCase()?.contains('MX_ASSIGNED_VERSIONED(ID)') ||
                    cause.getClass().simpleName.contains('OptimisticLockingFailure') ||
                    cause.getClass().simpleName.contains('StaleObjectState') ||
                    cause.getClass().simpleName.contains('StaleState')) {
                return true
            }
        }
        false
    }

    private static Throwable rootCause(Throwable throwable) {
        Throwable cause = throwable
        while (cause.cause != null && !cause.cause.is(cause)) {
            cause = cause.cause
        }
        cause
    }

    @IgnoreIf({ instance.neverTransient })
    @Unroll
    void "a generated instance merged and then its merged copy changed and merged again, flushed first: #flushFirst, ends as one row"() {
        given:
        String key = "again-generated-${flushFirst}"

        when:
        MxGenerated.withNewTransaction {
            MxGenerated merged = new MxGenerated(title: key).merge(flush: flushFirst)
            merged.title = key + '-newer'
            merged.merge(flush: true)
        }
        List<String> titles = MxGenerated.withNewTransaction { MxGenerated.list()*.title.findAll { it.startsWith(key) } }

        then:
        titles == [key + '-newer']

        where:
        flushFirst << [false, true]
    }

    @Unroll
    void "merge of a managed #kind instance writes its change"() {
        given:
        String key = "man-${kind}"

        when:
        statements.clear()
        MxGenerated.withNewTransaction {
            Object instance = stored(kind, key)
            instance.title = key + '-changed'
            instance.merge(flush: true)
        }

        then: 'an assigned id without a version has the update that follows its insert as well (#17045)'
        count(kind, 'insert') == 1
        count(kind, 'update') == (kind == 'assigned' ? 2 : 1)

        where:
        kind << kinds
    }

    @Unroll
    void "merge of an initialized proxy of a #kind instance, handed to the instance api, merges the entity and writes one update"() {
        given:
        String key = "proxy-${kind}"
        Object id = MxGenerated.withNewTransaction { stored(kind, key).id }
        Object api = datastore.gormEnhancer.findInstanceApi(entityClass(kind))

        when:
        statements.clear()
        Object merged = MxGenerated.withNewTransaction {
            Object proxy = entityClass(kind).load(id)
            assert proxy instanceof HibernateProxy
            Hibernate.initialize(proxy)
            assert Hibernate.isInitialized(proxy)
            proxy.title = key + '-changed'
            api.merge(proxy, [flush: true])
        }

        then:
        !(merged instanceof HibernateProxy)
        merged.title == key + '-changed'
        count(kind, 'insert') == 0
        count(kind, 'update') == 1

        where:
        kind << kinds
    }

    static class MxNeverTransient extends EmptyInterceptor {
        @Override
        Boolean isTransient(Object entity) {
            Boolean.FALSE
        }
    }

    static class MxSqlCapture implements StatementInspector {
        private final List<String> statements

        MxSqlCapture(List<String> statements) {
            this.statements = statements
        }

        @Override
        String inspect(String sql) {
            statements.add(sql)
            return sql
        }
    }
}

@Entity
class MxGenerated {
    Long id
    Long version
    String title
}

@Entity
class MxAssignedVersioned {
    String id
    Long version
    String title

    static mapping = {
        id generator: 'assigned'
    }
}

@Entity
class MxAssignedNoVersion {
    String id
    String title

    static mapping = {
        id generator: 'assigned'
        version false
    }
}

/**
 * An interceptor that calls nothing transient cannot work with a generated id, which has no value to look up, so the
 * kinds with an id that the application assigns run here.
 */
class MergeStatementMatrixNeverTransientSpec extends MergeStatementMatrixSpec {

    void setupSpec() {
        kinds = ['assigned']
        neverTransient = true
    }

    @Override
    protected Map<String, Object> settings() {
        Map<String, Object> settings = super.settings()
        settings['hibernate.session_factory.interceptor'] = new MxNeverTransient()
        settings
    }
}
