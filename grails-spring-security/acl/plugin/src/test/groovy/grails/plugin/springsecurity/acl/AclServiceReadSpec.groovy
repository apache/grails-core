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
package grails.plugin.springsecurity.acl

import org.springframework.security.acls.domain.ObjectIdentityImpl
import org.springframework.security.acls.domain.PrincipalSid
import org.springframework.security.acls.jdbc.LookupStrategy
import org.springframework.security.acls.model.Acl
import org.springframework.security.acls.model.NotFoundException
import org.springframework.security.acls.model.ObjectIdentity
import org.springframework.security.acls.model.Sid

import spock.lang.Specification

import grails.testing.gorm.DataTest
import grails.testing.services.ServiceUnitTest

class AclServiceReadSpec extends Specification implements ServiceUnitTest<AclService>, DataTest {

    private final ObjectIdentity oid = new ObjectIdentityImpl('com.testacl.Report', 1L)
    private final ObjectIdentity otherOid = new ObjectIdentityImpl('com.testacl.Report', 2L)
    private final List<Sid> sids = [new PrincipalSid('ben')]
    private final Acl acl = Stub()
    private final LookupStrategy lookupStrategy = Mock()

    @Override
    Class[] getDomainClassesToMock() {
        [AclClass, AclEntry, AclObjectIdentity, AclSid]
    }

    void setup() {
        service.aclLookupStrategy = lookupStrategy
    }

    void 'a single ACL is read through the lookup strategy'() {
        when:
        def withSids = service.readAclById(oid, sids)
        def withoutSids = service.readAclById(oid)

        then:
        withSids.is(acl)
        withoutSids.is(acl)
        1 * lookupStrategy.readAclsById([oid], sids) >> [(oid): acl]
        1 * lookupStrategy.readAclsById([oid], null) >> [(oid): acl]
        0 * lookupStrategy._
    }

    void 'a lookup strategy can consume the list of requested identities for a single ACL'() {
        given:
        service.aclLookupStrategy = { List<ObjectIdentity> objects, List<Sid> requestedSids ->
            [(objects.remove(0)): acl]
        } as LookupStrategy

        expect:
        service.readAclById(oid).is(acl)
    }

    void 'a missing ACL is reported with its identity'() {
        given:
        lookupStrategy.readAclsById(_, _) >> [(oid): acl]

        when:
        service.readAclById(otherOid, sids)

        then:
        def e = thrown(NotFoundException)
        e.message == "Unable to find ACL information for object identity '$otherOid'"

        when:
        service.readAclsById([oid, otherOid], sids)

        then:
        thrown(NotFoundException)
    }
}
