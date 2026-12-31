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
package grails.plugin.springsecurity

import groovy.transform.EqualsAndHashCode

import spock.lang.Issue
import spock.lang.Unroll

import org.springframework.security.access.hierarchicalroles.RoleHierarchy
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority

@Issue('https://github.com/apache/grails-core/issues/14498')
class SpringSecurityServiceRoleHierarchySpec extends AbstractUnitSpec {

    void setupSpec() {
        defineBeans {
            roleHierarchy(MutableRoleHierarchy)
        }
    }

    void setup() {
        ConfigObject config = new ConfigObject()
        config.roleHierarchyEntryClassName = RoleHierarchyEntryStub.name
        SpringSecurityUtils.securityConfig = config
    }

    void cleanup() {
        RoleHierarchyEntryStub.stored = []
    }

    private Set<String> reachable(RoleHierarchy hierarchy, String role) {
        hierarchy.getReachableGrantedAuthorities([new SimpleGrantedAuthority(role)])*.authority as Set<String>
    }

    private static MutableRoleHierarchy emptyHierarchy(String state) {
        MutableRoleHierarchy hierarchy = new MutableRoleHierarchy()
        if (state != 'first use') {
            hierarchy.hierarchy = 'ROLE_ADMIN > ROLE_USER'
            assert hierarchy.getReachableGrantedAuthorities([new SimpleGrantedAuthority('ROLE_ADMIN')]).size() == 2
            hierarchy.hierarchy = ['cleared to null': null, 'cleared to empty': '', 'cleared to blank': '  '][state]
        }
        hierarchy
    }

    @Unroll
    void 'an empty hierarchy (#state) returns what Spring Security returns for #roles'() {
        given:
        def hierarchy = emptyHierarchy(state)
        def authorities = roles.collect { String role -> new SimpleGrantedAuthority(role) }

        when:
        def reachable = hierarchy.getReachableGrantedAuthorities(authorities)

        then:
        reachable*.authority == expected
        reachable*.authority.sort() == RoleHierarchyImpl.fromHierarchy('').getReachableGrantedAuthorities(authorities)*.authority.sort()

        where:
        [state, [roles, expected]] << [
                ['first use', 'cleared to null', 'cleared to empty', 'cleared to blank'],
                [
                        [[], []],
                        [['ROLE_USER'], ['ROLE_USER']],
                        [['ROLE_USER', 'ROLE_ADMIN'], ['ROLE_USER', 'ROLE_ADMIN']],
                        [['ROLE_USER', 'ROLE_USER'], ['ROLE_USER']],
                        [['ROLE_USER', 'ROLE_ADMIN', 'ROLE_USER'], ['ROLE_USER', 'ROLE_ADMIN']]
                ]
        ].combinations()
    }

    @Unroll
    void 'an empty hierarchy (#state) keeps the first of different authorities with the same name'() {
        given:
        def first = new NamedAuthority('ROLE_USER')
        def second = new NamedAuthority('ROLE_USER')

        when:
        def reachable = emptyHierarchy(state).getReachableGrantedAuthorities([first, second])

        then:
        reachable.size() == 1
        reachable[0].is(first)

        where:
        state << ['first use', 'cleared to empty']
    }

    @Unroll
    void 'an empty hierarchy processes names before comparing authorities by ID for ADMIN IDs #adminIds'() {
        given:
        def authorities = [new PersistentAuthority(id: 1, authority: 'USER')]
        adminIds.each { id -> authorities.add(new PersistentAuthority(id: id, authority: 'ADMIN')) }

        when:
        def reachable = new MutableRoleHierarchy().getReachableGrantedAuthorities(authorities)

        then:
        reachable*.authority == ['USER']
        reachable*.authority == RoleHierarchyImpl.fromHierarchy('').getReachableGrantedAuthorities(authorities)*.authority

        where:
        adminIds << [[1], [1, 2]]
    }

    @Unroll
    void 'the authorities returned for the hierarchy "#definition" are detached from the #roles passed in'() {
        given:
        def hierarchy = new MutableRoleHierarchy(hierarchy: definition)
        def authorities = roles.collect { String role -> new SimpleGrantedAuthority(role) }
        def added = new SimpleGrantedAuthority('ROLE_ADDED')

        when:
        def reachable = hierarchy.getReachableGrantedAuthorities(authorities)
        authorities.clear()

        then:
        reachable*.authority as Set == roles as Set

        when:
        reachable.add(added)

        then:
        authorities.empty
        reachable.contains(added)

        where:
        [definition, roles] << [
                ['', 'ROLE_ADMIN > ROLE_USER'],
                [['ROLE_USER'], ['ROLE_USER', 'ROLE_GUEST']]
        ].combinations()
    }

    @Unroll
    void 'absent authorities reach nothing with the hierarchy "#definition"'() {
        given:
        def hierarchy = new MutableRoleHierarchy(hierarchy: definition)

        expect:
        hierarchy.getReachableGrantedAuthorities(null).empty
        hierarchy.getReachableGrantedAuthorities([]).empty

        where:
        definition << ['', 'ROLE_ADMIN > ROLE_USER']
    }

    @Unroll
    void 'authorities without a name and null entries are treated alike with the hierarchy "#definition"'() {
        given:
        def hierarchy = new MutableRoleHierarchy(hierarchy: definition)
        def unnamed = new NamedAuthority(null)
        def otherUnnamed = new NamedAuthority(null)

        expect:
        hierarchy.getReachableGrantedAuthorities([unnamed]) == [unnamed]
        hierarchy.getReachableGrantedAuthorities([unnamed, otherUnnamed, unnamed]) as Set == [unnamed, otherUnnamed] as Set
        hierarchy.getReachableGrantedAuthorities([unnamed, otherUnnamed, unnamed]).size() == 2

        when:
        hierarchy.getReachableGrantedAuthorities(withNull)

        then:
        thrown(NullPointerException)

        where:
        [definition, withNull] << [
                ['', 'ROLE_ADMIN > ROLE_USER'],
                [[null], [new SimpleGrantedAuthority('ROLE_USER'), null]]
        ].combinations()
    }

    void 'repeated names reach each role once with a hierarchy'() {
        given:
        def hierarchy = new MutableRoleHierarchy(hierarchy: 'ROLE_ADMIN > ROLE_USER')
        def authorities = ['ROLE_ADMIN', 'ROLE_USER', 'ROLE_ADMIN'].collect { String role -> new SimpleGrantedAuthority(role) }

        expect:
        hierarchy.getReachableGrantedAuthorities(authorities)*.authority.sort() == ['ROLE_ADMIN', 'ROLE_USER']
    }

    @Unroll
    void 'the hierarchy reloaded from #stored is read as it is at startup'() {
        given:
        SpringSecurityService service = new SpringSecurityService()
        service.grailsApplication = grailsApplication
        RoleHierarchyEntryStub.stored = stored.collect { String line -> new RoleHierarchyEntryStub(entry: line) }
        RoleHierarchyImpl atStartup = RoleHierarchyImpl.fromHierarchy(RoleHierarchyNormalizer.normalize(stored.join('\n')))

        when:
        service.reloadDBRoleHierarchy()
        MutableRoleHierarchy reloaded = grailsApplication.mainContext.getBean('roleHierarchy', MutableRoleHierarchy)

        then:
        reachable(reloaded, 'ROLE_ADMIN') == reachable(atStartup, 'ROLE_ADMIN')
        reachable(reloaded, 'ROLE_ADMIN') == expected as Set

        where:
        stored                                          || expected
        ['ROLE_ADMIN>ROLE_USER']                        || ['ROLE_ADMIN', 'ROLE_USER']
        ['ROLE_ADMIN > ROLE_USER']                      || ['ROLE_ADMIN', 'ROLE_USER']
        ['ROLE_ADMIN > ROLE_REPORTS>READ']              || ['ROLE_ADMIN', 'ROLE_REPORTS>READ']
        ['ROLE_ADMIN>ROLE_USER>ROLE_GUEST']             || ['ROLE_ADMIN', 'ROLE_USER', 'ROLE_GUEST']
        ['ROLE_ADMIN>ROLE_USER', 'ROLE_USER>ROLE_GUEST'] || ['ROLE_ADMIN', 'ROLE_USER', 'ROLE_GUEST']
        ['ROLE_ADMIN>>>ROLE_USER']                      || ['ROLE_ADMIN']
        ['>ROLE_USER']                                  || ['ROLE_ADMIN']
        []                                              || ['ROLE_ADMIN']
    }
}

@EqualsAndHashCode(includes = 'id')
class PersistentAuthority implements GrantedAuthority {
    Long id
    String authority
}

class NamedAuthority implements GrantedAuthority {

    private final String name

    NamedAuthority(String name) {
        this.name = name
    }

    @Override
    String getAuthority() {
        name
    }
}

class RoleHierarchyEntryStub {

    static List<RoleHierarchyEntryStub> stored = []

    String entry

    static List<RoleHierarchyEntryStub> list() {
        stored
    }

    static withTransaction(Closure work) {
        work.call()
    }
}
