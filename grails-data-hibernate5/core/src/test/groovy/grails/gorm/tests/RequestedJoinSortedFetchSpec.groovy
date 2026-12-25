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

import grails.gorm.DetachedCriteria
import grails.gorm.PagedResultList
import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.hibernate.Hibernate

import jakarta.persistence.criteria.JoinType
import java.util.regex.Pattern

/**
 * What a list returns, with what it fetched and the total of a page, when it fetches a collection and sorts by
 * another collection, by the fetched collection or by an association of its elements, and when it is given an entity
 * graph. Each row was measured on 8.0.x as well: a row that differs there says so in the feature that holds it.
 * <p>
 * The Hibernate 5 port of the Hibernate 7 specification of the same name, with the same entities, data, calls,
 * features and rows. Each expected value is the value that Hibernate 5 returns on this branch, and a row or a
 * condition whose value differs on Hibernate 7 gives the Hibernate 7 value in a comment. On Hibernate 5, a collection
 * that only the sort joins is joined with a left join, which keeps the teams without one in the list and in its total;
 * Hibernate 7, and Hibernate 5 on 8.0.x, join it with an inner join, which leaves them out.
 * <p>
 * Adaptations to Hibernate 5:
 * <ul>
 * <li>the base class is {@code GrailsDataTckSpec} with the Hibernate 5 TCK manager, which is given the default
 *     mapping {@code id generator: 'identity'} that the Hibernate 7 TCK manager configures; the
 *     {@code ByteBuddyGroovyProxyFactory} proxy factory of the Hibernate 7 TCK manager does not exist for Hibernate 5.</li>
 * </ul>
 */
class RequestedJoinSortedFetchSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    private final Map<String, Closure> calls = [:]

    private static final Map<String, Object> EXPECTED = [
            '1 static list max2 sort trophies.name fetch=[members:join]': 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false] T=3', // Hibernate 7: 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false] T=2'
            '1 static list max2 offset2 sort trophies.name fetch=[members:join]': 't2[m:m3|p:lazy|sp:false] T=3', // Hibernate 7: ' T=2'
            // The page of a row with a pattern holds the row of t3 and one of the two rows of t1 that tie on the name 'a', the one of m1 or the one of m2, so t1 holds [m1] or [null, m2]
            '1 criteria list max2 sort trophies.name fetchArg=[members:join]': ~/t3\[m:\|p:lazy\|sp:false\]\+t1\[m:(m1|null,m2)\|p:lazy\|sp:false\] T=4/, // Hibernate 7: 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false] T=2'
            '1 static list max2 sort trophies.name fetch=[members:LEFT]': 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false] T=3', // Hibernate 7: 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false] T=2'
            '1 static list max2 offset2 sort trophies.name fetch=[members:LEFT]': 't2[m:m3|p:lazy|sp:false] T=3', // Hibernate 7: ' T=2'
            '1 criteria list max2 sort trophies.name fetchArg=[members:LEFT]': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false] T=2'
            '1 static list max2 sort trophies.name fetch=[:]': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false] T=3'
            '1 static list max2 offset2 sort trophies.name fetch=[:]': 't1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't2[m:lazy|p:lazy|sp:false] T=3'
            '1 criteria list max2 sort trophies.name fetchArg=[:]': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false] T=3'
            '1b static list max2 sort cups.name fetch=[members:join]': 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false] T=3', // Hibernate 7: 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false] T=2'
            '1b static list max2 offset2 sort cups.name fetch=[members:join]': 't2[m:m3|p:lazy|sp:false] T=3', // Hibernate 7: ' T=2'
            '1b criteria list max2 sort cups.name fetchArg=[members:join]': ~/t3\[m:\|p:lazy\|sp:false\]\+t1\[m:(m1|null,m2)\|p:lazy\|sp:false\] T=4/, // Hibernate 7: 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false] T=2'
            '1b static list max2 sort cups.name fetch=[members:LEFT]': 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false] T=3', // Hibernate 7: 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false] T=2'
            '1b static list max2 offset2 sort cups.name fetch=[members:LEFT]': 't2[m:m3|p:lazy|sp:false] T=3', // Hibernate 7: ' T=2'
            '1b criteria list max2 sort cups.name fetchArg=[members:LEFT]': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false] T=2'
            '1b static list max2 sort cups.name fetch=[:]': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false] T=3'
            '1b static list max2 offset2 sort cups.name fetch=[:]': 't1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't2[m:lazy|p:lazy|sp:false] T=3'
            '1b criteria list max2 sort cups.name fetchArg=[:]': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false] T=3'
            '1b criteria list max2 sort cups.name join(members)': ~/t3\[m:\|p:lazy\|sp:false\]\+t1\[m:(m1|null,m2)\|p:lazy\|sp:false\] T=4/, // Hibernate 7: 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false] T=2'
            '1 criteria list max2 sort trophies.name join(members)': ~/t3\[m:\|p:lazy\|sp:false\]\+t1\[m:(m1|null,m2)\|p:lazy\|sp:false\] T=4/, // Hibernate 7: 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false] T=2'
            '1 detached list max2 sort trophies.name join(members)': ~/t3\[m:\|p:lazy\|sp:false\]\+t1\[m:(m1|null,m2)\|p:lazy\|sp:false\] T=4/, // Hibernate 7: 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false] T=2'
            '2 criteria list {join players LEFT; order players.name}': 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]', // Hibernate 7: 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]'
            '2 criteria count {join players LEFT; order players.name}': 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException:Column "PLAYERS_AL1_.NAME" must be in the GROUP BY list; SQL statement:\nselect count(*) as', // Hibernate 7: '3'
            '2 criteria count {join players LEFT}': '3',
            '2 criteria page10 {join players LEFT; order players.name}': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false] T=3'
            '2 criteria page10 sort arg {join players LEFT}': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false] T=3'
            '2 criteria list sort arg {join players LEFT}': 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false] T=4', // Hibernate 7: 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false] T=3'
            '2 criteria page10 {join players LEFT}': 't1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]+t3[m:lazy|p:lazy|sp:false] T=3', // Hibernate 7: 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false] T=3'
            '2 static page10 fetch players LEFT sort players.name': 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false] T=3',
            '2 static list fetch players LEFT sort players.name': 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]',
            '2 static page10 fetch players join sort players.name': 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false] T=3',
            '2 static list fetch players join sort players.name': 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]',
            '2 static page10 sort players.name': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false] T=3'
            '2 detached list join players LEFT sort players.name': 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]',
            '2 detached count join players LEFT sort players.name': '4', // Hibernate 7: '3'
            '2 detached page10 join players LEFT sort players.name': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false] T=3'
            '2 where list join players LEFT sort players.name': 't3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]',
            '2 where count join players LEFT sort players.name': '4', // Hibernate 7: '3'
            '2 criteria list {join members LEFT; order members.name}': 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]', // Hibernate 7: 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]'
            '2 criteria count {join members LEFT; order members.name}': 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException:Column "MEMBERS_AL1_.NAME" must be in the GROUP BY list; SQL statement:\nselect count(*) as', // Hibernate 7: '3'
            '2 criteria page10 {join members LEFT; order members.name}': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false] T=3'
            '3 static list sort players.contract.name fetch=[players:join]': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false]',
            '3 static page10 sort players.contract.name fetch=[players:join]': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false] T=3',
            '3 criteria list sort players.contract.name fetchArg=[players:join]': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false] T=4', // Hibernate 7: 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false] T=3'
            '3 static list sort players.contract.name fetch=[players:LEFT]': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false]',
            '3 static page10 sort players.contract.name fetch=[players:LEFT]': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false] T=3',
            '3 criteria list sort players.contract.name fetchArg=[players:LEFT]': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false] T=4', // Hibernate 7: 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false] T=3'
            '3 static list sort players.contract.name fetch=[players:INNER]': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]',
            '3 static page10 sort players.contract.name fetch=[players:INNER]': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false] T=2',
            '3 criteria list sort players.contract.name fetchArg=[players:INNER]': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t1[m:lazy|p:p1,p2|sp:false] T=3', // Hibernate 7: 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false] T=2'
            '3 static list sort players.contract.name fetch=[:]': 't1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]+t3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]', // Hibernate 7: 't1[m:lazy|p:lazy|sp:false]'
            '3 static page10 sort players.contract.name fetch=[:]': 't1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]+t3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't1[m:lazy|p:lazy|sp:false] T=1'
            '3 criteria list sort players.contract.name fetchArg=[:]': 't1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]+t3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false] T=4', // Hibernate 7: 't1[m:lazy|p:lazy|sp:false] T=1'
            '3 criteria list {join players; order players.contract.name}': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false]', // Hibernate 7: 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false]'
            '3 criteria list sort arg {join players}': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false] T=4', // Hibernate 7: 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false] T=3'
            '3 criteria list sort arg {join players LEFT}': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false]+t1[m:lazy|p:p1,p2|sp:false] T=4', // Hibernate 7: 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false] T=3'
            '3 detached list join players sort players.contract.name': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false]',
            '3 where list join players sort players.contract.name': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false]',
            '3 findAllByNameLike fetch players sort players.contract.name': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false]',
            '3 static list sort players.contract.name fetch players+players.contract': 't1[m:lazy|p:p1,p2|sp:false]+t2[m:lazy|p:p3|sp:false]+t3[m:lazy|p:|sp:false]',
            '5 static list loadgraph fetch=[members:join] [:]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
            '5 static list loadgraph fetch=[members:join] [sort:name]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
            '5 static list loadgraph fetch=[members:join] [max:10]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false] T=3',
            '5 static list loadgraph fetch=[members:join] [sort:members.name]': 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]',
            '5 static list loadgraph fetch=[members:LEFT] [:]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
            '5 static list loadgraph fetch=[members:LEFT] [sort:name]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
            '5 static list loadgraph fetch=[members:LEFT] [max:10]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false] T=3',
            '5 static list loadgraph fetch=[members:LEFT] [sort:members.name]': 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]',
            '5 static list loadgraph fetch=[members:eager] [:]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
            '5 static list loadgraph fetch=[members:eager] [sort:name]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
            '5 static list loadgraph fetch=[members:eager] [max:10]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false] T=3',
            '5 static list loadgraph fetch=[members:eager] [sort:members.name]': 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]',
            '5 static list loadgraph fetch=[:] [:]': 't1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]+t3[m:lazy|p:lazy|sp:false]',
            '5 static list loadgraph fetch=[:] [sort:name]': 't1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]+t3[m:lazy|p:lazy|sp:false]',
            '5 static list loadgraph fetch=[:] [max:10]': 't1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]+t3[m:lazy|p:lazy|sp:false] T=3',
            '5 static list loadgraph fetch=[:] [sort:members.name]': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]', // Hibernate 7: 't1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]'
            '5 static list fetchgraph fetch=[members:join] [:]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
            '5 static list fetchgraph fetch=[members:join] [sort:name]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
            '5 static list fetchgraph fetch=[members:join] [max:10]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false] T=3',
            '5 static list fetchgraph fetch=[members:join] [sort:members.name]': 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]',
            '5 static list fetchgraph fetch=[members:LEFT] [:]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
            '5 static list fetchgraph fetch=[members:LEFT] [sort:name]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
            '5 static list fetchgraph fetch=[members:LEFT] [max:10]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false] T=3',
            '5 static list fetchgraph fetch=[members:LEFT] [sort:members.name]': 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]',
            '5 static list fetchgraph fetch=[members:eager] [:]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
            '5 static list fetchgraph fetch=[members:eager] [sort:name]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
            '5 static list fetchgraph fetch=[members:eager] [max:10]': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false] T=3',
            '5 static list fetchgraph fetch=[members:eager] [sort:members.name]': 't3[m:|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]',
            '5 static list fetchgraph fetch=[:] [:]': 't1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]+t3[m:lazy|p:lazy|sp:false]',
            '5 static list fetchgraph fetch=[:] [sort:name]': 't1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]+t3[m:lazy|p:lazy|sp:false]',
            '5 static list fetchgraph fetch=[:] [max:10]': 't1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]+t3[m:lazy|p:lazy|sp:false] T=3',
            '5 static list fetchgraph fetch=[:] [sort:members.name]': 't3[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]', // Hibernate 7: 't1[m:lazy|p:lazy|sp:false]+t1[m:lazy|p:lazy|sp:false]+t2[m:lazy|p:lazy|sp:false]'
            '5 criteria list fetchArg members join + loadgraph': 't1[m:m1,m2|p:lazy|sp:false]+t1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false] T=3', // Hibernate 7: 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false] T=3'
            '5 findAll fetch members join + loadgraph': 't1[m:m1,m2|p:lazy|sp:false]+t2[m:m3|p:lazy|sp:false]+t3[m:|p:lazy|sp:false]',
    ]

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = {
            id generator: 'identity'
        }
        manager.registerDomainClasses(RequestedJoinSortedFetchCup, RequestedJoinSortedFetchTeam, RequestedJoinSortedFetchMember, RequestedJoinSortedFetchTrophy, RequestedJoinSortedFetchPlayer, RequestedJoinSortedFetchContract, RequestedJoinSortedFetchSponsor)
    }

    void setup() {
        RequestedJoinSortedFetchSponsor sp = new RequestedJoinSortedFetchSponsor(name: 'sp').save(failOnError: true)
        RequestedJoinSortedFetchContract k = new RequestedJoinSortedFetchContract(name: 'k1').save(failOnError: true)
        new RequestedJoinSortedFetchTeam(name: 't1', sponsor: sp).addToMembers(name: 'm1').addToMembers(name: 'm2')
                .addToTrophies(name: 'a').addToTrophies(name: 'b').addToCups(name: 'a').addToCups(name: 'b')
                .addToPlayers(name: 'p1', contract: k).addToPlayers(name: 'p2').save(failOnError: true)
        new RequestedJoinSortedFetchTeam(name: 't2', sponsor: sp).addToMembers(name: 'm3').addToTrophies(name: 'c').addToCups(name: 'c').addToPlayers(name: 'p3').save(failOnError: true)
        new RequestedJoinSortedFetchTeam(name: 't3', sponsor: sp).save(failOnError: true, flush: true)
        manager.session.clear()
    }

    private static String show(Object result) {
        result.collect { it == null ? 'null' : "${it.name}[m:${Hibernate.isInitialized(it.members) ? it.members.collect { m -> m?.name }.join(',') : 'lazy'}|p:${Hibernate.isInitialized(it.players) ? it.players.collect { p -> p?.name }.sort().join(',') : 'lazy'}|sp:${Hibernate.isInitialized(it.sponsor)}]" }.join('+') +
                (result instanceof PagedResultList ? " T=${result.totalCount}" : '')
    }

    private static String error(Throwable e) {
        Throwable root = e
        while (root.cause != null && root.cause != root) {
            root = root.cause
        }
        "ERR:${e.class.simpleName}/${root.class.simpleName}:${root.message?.take(90)}"
    }

    private String attempt(Closure body) {
        String result
        try {
            result = String.valueOf(body.call())
        }
        catch (Throwable e) {
            result = error(e)
        }
        manager.session.clear()
        result
    }

    private void record(String key, Closure body) {
        calls[key] = body
    }

    private static List<String> keysOf(String... prefixes) {
        EXPECTED.keySet().findAll { String key -> prefixes.any { String prefix -> key.startsWith(prefix) } }.toList()
    }

    void 'every measured call is a row'() {
        when:
        calls1()
        calls2()
        calls3()
        calls4()

        then:
        calls.keySet() == EXPECTED.keySet()
        calls.size() == 94
    }

    private void calls1() {
        [[members: 'join'], [members: JoinType.LEFT], [:]].each { Map f ->
            Map fa = f ? [fetch: f] : [:]
            record("1 static list max2 sort trophies.name fetch=${f}") { show(RequestedJoinSortedFetchTeam.list([max: 2, sort: 'trophies.name'] + fa)) }
            record("1 static list max2 offset2 sort trophies.name fetch=${f}") { show(RequestedJoinSortedFetchTeam.list([max: 2, offset: 2, sort: 'trophies.name'] + fa)) }
            record("1 criteria list max2 sort trophies.name fetchArg=${f}") { show(RequestedJoinSortedFetchTeam.createCriteria().list([max: 2, sort: 'trophies.name'] + fa) { }) }
        }
        [[members: 'join'], [members: JoinType.LEFT], [:]].each { Map f ->
            Map fa = f ? [fetch: f] : [:]
            record("1b static list max2 sort cups.name fetch=${f}") { show(RequestedJoinSortedFetchTeam.list([max: 2, sort: 'cups.name'] + fa)) }
            record("1b static list max2 offset2 sort cups.name fetch=${f}") { show(RequestedJoinSortedFetchTeam.list([max: 2, offset: 2, sort: 'cups.name'] + fa)) }
            record("1b criteria list max2 sort cups.name fetchArg=${f}") { show(RequestedJoinSortedFetchTeam.createCriteria().list([max: 2, sort: 'cups.name'] + fa) { }) }
        }
        record('1b criteria list max2 sort cups.name join(members)') { show(RequestedJoinSortedFetchTeam.createCriteria().list([max: 2, sort: 'cups.name']) { join('members') }) }
        record('1 criteria list max2 sort trophies.name join(members)') { show(RequestedJoinSortedFetchTeam.createCriteria().list([max: 2, sort: 'trophies.name']) { join('members') }) }
        record('1 detached list max2 sort trophies.name join(members)') { show(new DetachedCriteria(RequestedJoinSortedFetchTeam).join('members').list(max: 2, sort: 'trophies.name')) }
    }

    void 'a page of a list that fetches a bag and sorts by another collection holds teams: #key'() {
        given:
        calls1()

        expect: '8.0.x ignored a join type in the fetch argument of a static list and the fetch argument of a criteria list, so it paged through the rows of the sort there'
        EXPECTED[key] instanceof Pattern ? attempt(calls[key]) ==~ EXPECTED[key] : attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('1 ', '1b ')
    }

    private void calls2() {
        record('2 criteria list {join players LEFT; order players.name}') { show(RequestedJoinSortedFetchTeam.createCriteria().list { join('players', JoinType.LEFT); order('players.name') }) }
        record('2 criteria count {join players LEFT; order players.name}') { RequestedJoinSortedFetchTeam.createCriteria().count { join('players', JoinType.LEFT); order('players.name') } }
        record('2 criteria count {join players LEFT}') { RequestedJoinSortedFetchTeam.createCriteria().count { join('players', JoinType.LEFT) } }
        record('2 criteria page10 {join players LEFT; order players.name}') { show(RequestedJoinSortedFetchTeam.createCriteria().list(max: 10) { join('players', JoinType.LEFT); order('players.name') }) }
        record('2 criteria page10 sort arg {join players LEFT}') { show(RequestedJoinSortedFetchTeam.createCriteria().list(max: 10, sort: 'players.name') { join('players', JoinType.LEFT) }) }
        record('2 criteria list sort arg {join players LEFT}') { show(RequestedJoinSortedFetchTeam.createCriteria().list(sort: 'players.name') { join('players', JoinType.LEFT) }) }
        record('2 criteria page10 {join players LEFT}') { show(RequestedJoinSortedFetchTeam.createCriteria().list(max: 10) { join('players', JoinType.LEFT) }) }
        record('2 static page10 fetch players LEFT sort players.name') { show(RequestedJoinSortedFetchTeam.list(max: 10, sort: 'players.name', fetch: [players: JoinType.LEFT])) }
        record('2 static list fetch players LEFT sort players.name') { show(RequestedJoinSortedFetchTeam.list(sort: 'players.name', fetch: [players: JoinType.LEFT])) }
        record('2 static page10 fetch players join sort players.name') { show(RequestedJoinSortedFetchTeam.list(max: 10, sort: 'players.name', fetch: [players: 'join'])) }
        record('2 static list fetch players join sort players.name') { show(RequestedJoinSortedFetchTeam.list(sort: 'players.name', fetch: [players: 'join'])) }
        record('2 static page10 sort players.name') { show(RequestedJoinSortedFetchTeam.list(max: 10, sort: 'players.name')) }
        record('2 detached list join players LEFT sort players.name') { show(new DetachedCriteria(RequestedJoinSortedFetchTeam).join('players', JoinType.LEFT).sort('players.name').list()) }
        record('2 detached count join players LEFT sort players.name') { new DetachedCriteria(RequestedJoinSortedFetchTeam).join('players', JoinType.LEFT).sort('players.name').count() }
        record('2 detached page10 join players LEFT sort players.name') { show(new DetachedCriteria(RequestedJoinSortedFetchTeam).join('players', JoinType.LEFT).sort('players.name').list(max: 10)) }
        record('2 where list join players LEFT sort players.name') { show(RequestedJoinSortedFetchTeam.where { }.join('players', JoinType.LEFT).sort('players.name').list()) }
        record('2 where count join players LEFT sort players.name') { RequestedJoinSortedFetchTeam.where { }.join('players', JoinType.LEFT).sort('players.name').count() }
        record('2 criteria list {join members LEFT; order members.name}') { show(RequestedJoinSortedFetchTeam.createCriteria().list { join('members', JoinType.LEFT); order('members.name') }) }
        record('2 criteria count {join members LEFT; order members.name}') { RequestedJoinSortedFetchTeam.createCriteria().count { join('members', JoinType.LEFT); order('members.name') } }
        record('2 criteria page10 {join members LEFT; order members.name}') { show(RequestedJoinSortedFetchTeam.createCriteria().list(max: 10) { join('members', JoinType.LEFT); order('members.name') }) }
    }

    void 'the count and the total of a list that joins a collection and sorts by it are the teams that it lists: #key'() {
        given:
        calls2()

        expect: '8.0.x ignored a join type in the fetch argument of a static list, and listed a team once for each player there'
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('2 ')
    }

    private void calls3() {
        [[players: 'join'], [players: JoinType.LEFT], [players: JoinType.INNER], [:]].each { Map f ->
            Map fa = f ? [fetch: f] : [:]
            record("3 static list sort players.contract.name fetch=${f}") { show(RequestedJoinSortedFetchTeam.list([sort: 'players.contract.name'] + fa)) }
            record("3 static page10 sort players.contract.name fetch=${f}") { show(RequestedJoinSortedFetchTeam.list([max: 10, sort: 'players.contract.name'] + fa)) }
            record("3 criteria list sort players.contract.name fetchArg=${f}") { show(RequestedJoinSortedFetchTeam.createCriteria().list([sort: 'players.contract.name'] + fa) { }) }
        }
        record('3 criteria list {join players; order players.contract.name}') { show(RequestedJoinSortedFetchTeam.createCriteria().list { join('players'); order('players.contract.name') }) }
        record('3 criteria list sort arg {join players}') { show(RequestedJoinSortedFetchTeam.createCriteria().list(sort: 'players.contract.name') { join('players') }) }
        record('3 criteria list sort arg {join players LEFT}') { show(RequestedJoinSortedFetchTeam.createCriteria().list(sort: 'players.contract.name') { join('players', JoinType.LEFT) }) }
        record('3 detached list join players sort players.contract.name') { show(new DetachedCriteria(RequestedJoinSortedFetchTeam).join('players').sort('players.contract.name').list()) }
        record('3 where list join players sort players.contract.name') { show(RequestedJoinSortedFetchTeam.where { }.join('players').sort('players.contract.name').list()) }
        record('3 findAllByNameLike fetch players sort players.contract.name') { show(RequestedJoinSortedFetchTeam.findAllByNameLike('t%', [fetch: [players: 'join'], sort: 'players.contract.name'])) }
        record('3 static list sort players.contract.name fetch players+players.contract') { show(RequestedJoinSortedFetchTeam.list(sort: 'players.contract.name', fetch: [players: 'join', 'players.contract': 'join'])) }
    }

    void 'a fetched collection keeps its elements when the list sorts by an association of the elements: #key'() {
        given:
        calls3()

        expect: 'a list that fetches the players joins their contract for the sort with a left join, which keeps the players without a contract, and the teams without players unless the players are joined with an inner join; on 8.0.x, where the sort joined the contract with an inner join, the lists that fetch held only the player with a contract'
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('3 ')
    }

    private void calls4() {
        ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph'].each { String hint ->
            [[members: 'join'], [members: JoinType.LEFT], [members: 'eager'], [:]].each { Map f ->
                [[:], [sort: 'name'], [max: 10], [sort: 'members.name']].each { Map extra ->
                    record("5 static list ${hint.split('\\.')[2]} fetch=${f} ${extra}") {
                        def graph = manager.hibernateSession.createEntityGraph(RequestedJoinSortedFetchTeam)
                        graph.addAttributeNodes('sponsor')
                        show(RequestedJoinSortedFetchTeam.list((f ? [fetch: f] : [:]) + extra + [(hint): graph]))
                    }
                }
            }
        }
        record('5 criteria list fetchArg members join + loadgraph') {
            def graph = manager.hibernateSession.createEntityGraph(RequestedJoinSortedFetchTeam)
            graph.addAttributeNodes('sponsor')
            show(RequestedJoinSortedFetchTeam.createCriteria().list([fetch: [members: 'join'], 'jakarta.persistence.loadgraph': graph]) { })
        }
        record('5 findAll fetch members join + loadgraph') {
            def graph = manager.hibernateSession.createEntityGraph(RequestedJoinSortedFetchTeam)
            graph.addAttributeNodes('sponsor')
            show(RequestedJoinSortedFetchTeam.findAllByNameLike('t%', [fetch: [members: 'join'], 'jakarta.persistence.loadgraph': graph]))
        }
    }

    void 'a static list hands no entity graph to Hibernate: #key'() {
        given:
        calls4()

        expect: 'as on 8.0.x, which also ignored a join type in the fetch argument'
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('5 ')
    }
}

@Entity
class RequestedJoinSortedFetchTeam {
    String name
    RequestedJoinSortedFetchSponsor sponsor
    List<RequestedJoinSortedFetchMember> members
    List<RequestedJoinSortedFetchCup> cups
    static hasMany = [members: RequestedJoinSortedFetchMember, trophies: RequestedJoinSortedFetchTrophy, players: RequestedJoinSortedFetchPlayer, cups: RequestedJoinSortedFetchCup]
    static mapping = {
        sponsor lazy: true
    }
    static constraints = {
        sponsor nullable: true
    }
}

@Entity
class RequestedJoinSortedFetchSponsor {
    String name
}

@Entity
class RequestedJoinSortedFetchMember {
    String name
    static belongsTo = [team: RequestedJoinSortedFetchTeam]
}

@Entity
class RequestedJoinSortedFetchTrophy {
    String name
    static belongsTo = [team: RequestedJoinSortedFetchTeam]
}

@Entity
class RequestedJoinSortedFetchPlayer {
    String name
    RequestedJoinSortedFetchContract contract
    static belongsTo = [team: RequestedJoinSortedFetchTeam]
    static constraints = {
        contract nullable: true
    }
}

@Entity
class RequestedJoinSortedFetchContract {
    String name
}

@Entity
class RequestedJoinSortedFetchCup {
    String name
    static belongsTo = [team: RequestedJoinSortedFetchTeam]
}
