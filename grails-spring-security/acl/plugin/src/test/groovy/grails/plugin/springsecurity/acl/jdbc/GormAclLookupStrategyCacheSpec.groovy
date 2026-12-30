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
package grails.plugin.springsecurity.acl.jdbc

import org.springframework.security.acls.domain.AclAuthorizationStrategy
import org.springframework.security.acls.domain.AclImpl
import org.springframework.security.acls.domain.ObjectIdentityImpl
import org.springframework.security.acls.domain.PrincipalSid
import org.springframework.security.acls.model.Acl
import org.springframework.security.acls.model.AclCache
import org.springframework.security.acls.model.ObjectIdentity
import org.springframework.security.acls.model.PermissionGrantingStrategy
import org.springframework.security.acls.model.Sid

import spock.lang.Specification

/**
 * Which ACLs are read from the cache and which from the database. The integration tests cover the queries.
 */
class GormAclLookupStrategyCacheSpec extends Specification {

    private final List<Sid> sids = [new PrincipalSid('ben')]
    private final AclCache aclCache = Mock()
    private final RecordingLookupStrategy strategy = new RecordingLookupStrategy(aclCache: aclCache)

    void 'a single cached ACL is returned without a query'() {
        given:
        def cached = acl(1)

        when:
        def result = strategy.readAclsById([oid(1)], sids)

        then:
        1 * aclCache.getFromCache(oid(1)) >> cached
        0 * aclCache._
        strategy.batches == []
        result.size() == 1
        result[oid(1)].is(cached)
        result.containsKey(oid(1))

        when: 'the caller changes the map, as it can do with the one of any other lookup'
        result.remove(oid(1))

        then:
        result.isEmpty()
    }

    void 'a single ACL that is not cached is loaded and cached with its parents'() {
        given:
        def child = acl(1)
        def parent = acl(2)
        strategy.database = [(oid(1)): [child, parent]]

        when:
        def result = strategy.readAclsById([oid(1)], sids)

        then:
        1 * aclCache.getFromCache(oid(1)) >> null
        1 * aclCache.putInCache(child)
        1 * aclCache.putInCache(parent)
        0 * aclCache._
        strategy.batches == [[oid(1)]]
        strategy.requestedSids == [sids]
        result == [(oid(1)): child, (oid(2)): parent]
    }

    void 'a lookup override can remove a single uncached identity from its batch'() {
        given:
        def filtering = new RecordingLookupStrategy() {
            @Override
            protected Map<ObjectIdentity, Acl> lookupObjectIdentities(Collection<ObjectIdentity> objectIdentities, List<Sid> sids) {
                objectIdentities.removeIf { it.identifier == 1L }
                super.lookupObjectIdentities(objectIdentities, sids)
            }
        }
        filtering.aclCache = aclCache
        filtering.database = [(oid(1)): [acl(1)]]

        when:
        def result = filtering.readAclsById([oid(1)], sids)

        then:
        1 * aclCache.getFromCache(oid(1)) >> null
        0 * aclCache._
        filtering.batches == [[]]
        result == [:]
    }

    void 'the result does not contain an ACL that does not exist: #count requested'() {
        given:
        aclCache.getFromCache(_ as ObjectIdentity) >> null

        expect:
        strategy.readAclsById((1..count).collect { oid(it) }, null) == [:]
        strategy.batches.size() == 1

        where:
        count << [1, 3]
    }

    void 'only the ACLs that are not cached are loaded, in one batch'() {
        given:
        def acls = (1..4).collect { acl(it) }
        strategy.database = [(oid(1)): [acls[0]], (oid(3)): [acls[2]]]

        when: 'the last one is cached'
        def result = strategy.readAclsById((1..4).collect { oid(it) }, sids)

        then:
        1 * aclCache.getFromCache(oid(1)) >> null
        1 * aclCache.getFromCache(oid(2)) >> acls[1]
        1 * aclCache.getFromCache(oid(3)) >> null
        1 * aclCache.getFromCache(oid(4)) >> acls[3]
        1 * aclCache.putInCache(acls[0])
        1 * aclCache.putInCache(acls[2])
        0 * aclCache._
        strategy.batches == [[oid(1), oid(3)]]
        result == (1..4).collectEntries { [oid(it), acls[it - 1]] }
    }

    void 'several cached ACLs are returned without a query'() {
        given:
        def acls = (1..3).collect { acl(it) }

        when:
        def result = strategy.readAclsById((1..3).collect { oid(it) }, sids)

        then:
        3 * aclCache.getFromCache(_ as ObjectIdentity) >>> acls
        0 * aclCache._
        strategy.batches == []
        result.keySet() as List == [oid(1), oid(2), oid(3)]
        result.values() as List == acls
    }

    void 'the ACLs are loaded in batches of the configured size'() {
        given:
        aclCache.getFromCache(_ as ObjectIdentity) >> null
        strategy.batchSize = 2
        strategy.database = (1..5).collectEntries { [oid(it), [acl(it)]] }

        expect:
        strategy.readAclsById((1..5).collect { oid(it) }, sids).keySet() as List == (1..5).collect { oid(it) }
        strategy.batches == [[oid(1), oid(2)], [oid(3), oid(4)], [oid(5)]]
    }

    void 'an ACL that is already part of the result is not looked up again'() {
        given:
        def cached = acl(1)

        when:
        def result = strategy.readAclsById([oid(1), oid(1)], sids)

        then:
        1 * aclCache.getFromCache(oid(1)) >> cached
        0 * aclCache._
        strategy.batches == []
        result == [(oid(1)): cached]
    }

    void 'nothing is looked up for an empty list'() {
        when:
        def result = strategy.readAclsById([], sids)

        then:
        result == [:]
        0 * aclCache._
        strategy.batches == []
    }

    void 'a cached ACL that was loaded for other SIDs is rejected: #count requested'() {
        given:
        aclCache.getFromCache(_ as ObjectIdentity) >> acl(1, [new PrincipalSid('other')])

        when:
        strategy.readAclsById((1..count).collect { oid(it) }, sids)

        then:
        def e = thrown(IllegalStateException)
        e.message.startsWith('Error: SID-filtered element detected')

        where:
        count << [1, 2]
    }

    private static ObjectIdentity oid(long id) {
        new ObjectIdentityImpl('com.testacl.Report', id)
    }

    private AclImpl acl(long id, List<Sid> loadedSids = null) {
        new AclImpl(oid(id), id, Stub(AclAuthorizationStrategy), Stub(PermissionGrantingStrategy), null, loadedSids,
                true, new PrincipalSid('owner'))
    }

    /**
     * Records the lookups and answers them without a database.
     */
    static class RecordingLookupStrategy extends GormAclLookupStrategy {

        Map<ObjectIdentity, List<Acl>> database = [:]
        List<List<ObjectIdentity>> batches = []
        List<List<Sid>> requestedSids = []

        @Override
        protected Map<ObjectIdentity, Acl> lookupObjectIdentities(Collection<ObjectIdentity> objectIdentities, List<Sid> sids) {
            batches << (objectIdentities as List)
            requestedSids << sids
            objectIdentities.collectMany { database[it] ?: [] }.collectEntries { Acl acl -> [acl.objectIdentity, acl] }
        }
    }
}
