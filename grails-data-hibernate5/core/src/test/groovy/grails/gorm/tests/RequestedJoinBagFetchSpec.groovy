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
import org.hibernate.graph.RootGraph

import jakarta.persistence.criteria.JoinType
import java.util.regex.Pattern

/**
 * What a list returns, with what it fetched and the total of a page, when it fetches a collection and sorts by an
 * association of its elements, and when an entity graph hint names a collection next to a join type of another. The
 * squad has bags, and the team sets.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the specification runs on the Hibernate 5 TCK manager, given the identity generator that the Hibernate 7
 *     TCK manager configures for every entity</li>
 * </ul>
 */
class RequestedJoinBagFetchSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    private final Map<String, Closure> calls = [:]

    private static final Map<String, Object> EXPECTED = [
            '1 RequestedJoinBagFetchSquad criteria {join members; order members.badge.name}': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]
            '1 RequestedJoinBagFetchSquad criteria {join members; order members.badge.name desc}': 's2[m:m3|c:lazy]+s1[m:m1,m2|c:lazy]+s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]', // Hibernate 7: s2[m:m3|c:lazy]+s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]
            '1 RequestedJoinBagFetchSquad criteria sort arg {join members LEFT}': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy] T=4', // Hibernate 7: s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy] T=3
            '1 RequestedJoinBagFetchSquad criteria sort arg {join members}': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy] T=4', // Hibernate 7: s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy] T=3
            '1 RequestedJoinBagFetchSquad criteria page10 {join members; order members.badge.name}': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy] T=4', // Hibernate 7: s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy] T=3
            '1 RequestedJoinBagFetchSquad criteria count {join members; order members.badge.name}': 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException', // Hibernate 7: 3; Hibernate 5 message: Column "BADGE_ALIA2_.NAME" must be in the GROUP BY list
            '1 RequestedJoinBagFetchSquad detached join members sort': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchSquad where join members sort': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchSquad finder fetch join sort': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchSquad finder fetch LEFT sort': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchSquad static list sort fetch=[members:join]': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchSquad static list sort desc fetch=[members:join]': 's2[m:m3|c:lazy]+s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]',
            '1 RequestedJoinBagFetchSquad static page10 sort fetch=[members:join]': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy] T=3',
            '1 RequestedJoinBagFetchSquad static page1 sort fetch=[members:join]': 's1[m:m1,m2|c:lazy] T=3',
            '1 RequestedJoinBagFetchSquad static page1 offset1 sort fetch=[members:join]': 's3[m:|c:lazy] T=3',
            '1 RequestedJoinBagFetchSquad findAllWhere sort fetch=[members:join]': 'null',
            '1 RequestedJoinBagFetchSquad static list sort fetch=[members:eager]': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchSquad static list sort desc fetch=[members:eager]': 's2[m:m3|c:lazy]+s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]',
            '1 RequestedJoinBagFetchSquad static page10 sort fetch=[members:eager]': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy] T=3',
            '1 RequestedJoinBagFetchSquad static page1 sort fetch=[members:eager]': 's1[m:m1,m2|c:lazy] T=3',
            '1 RequestedJoinBagFetchSquad static page1 offset1 sort fetch=[members:eager]': 's3[m:|c:lazy] T=3',
            '1 RequestedJoinBagFetchSquad findAllWhere sort fetch=[members:eager]': 'null',
            '1 RequestedJoinBagFetchSquad static list sort fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchSquad static list sort desc fetch=[members:LEFT]': 's2[m:m3|c:lazy]+s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]',
            '1 RequestedJoinBagFetchSquad static page10 sort fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy] T=3',
            '1 RequestedJoinBagFetchSquad static page1 sort fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy] T=3',
            '1 RequestedJoinBagFetchSquad static page1 offset1 sort fetch=[members:LEFT]': 's3[m:|c:lazy] T=3',
            '1 RequestedJoinBagFetchSquad findAllWhere sort fetch=[members:LEFT]': 'null',
            '1 RequestedJoinBagFetchSquad static list sort fetch=[members:INNER]': 's1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchSquad static list sort desc fetch=[members:INNER]': 's2[m:m3|c:lazy]+s1[m:m1,m2|c:lazy]',
            '1 RequestedJoinBagFetchSquad static page10 sort fetch=[members:INNER]': 's1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy] T=2',
            '1 RequestedJoinBagFetchSquad static page1 sort fetch=[members:INNER]': 's1[m:m1,m2|c:lazy] T=2',
            '1 RequestedJoinBagFetchSquad static page1 offset1 sort fetch=[members:INNER]': 's2[m:m3|c:lazy] T=2',
            '1 RequestedJoinBagFetchSquad findAllWhere sort fetch=[members:INNER]': 'null',
            '1 RequestedJoinBagFetchSquad static list sort fetch=[:]': 's1[m:lazy|c:lazy]+s3[m:lazy|c:lazy]+s1[m:lazy|c:lazy]+s2[m:lazy|c:lazy]', // Hibernate 7: s1[m:lazy|c:lazy]+s2[m:lazy|c:lazy]
            '1 RequestedJoinBagFetchSquad static list sort desc fetch=[:]': 's2[m:lazy|c:lazy]+s1[m:lazy|c:lazy]+s1[m:lazy|c:lazy]+s3[m:lazy|c:lazy]', // Hibernate 7: s2[m:lazy|c:lazy]+s1[m:lazy|c:lazy]
            '1 RequestedJoinBagFetchSquad static page10 sort fetch=[:]': 's1[m:lazy|c:lazy]+s3[m:lazy|c:lazy]+s1[m:lazy|c:lazy]+s2[m:lazy|c:lazy] T=4', // Hibernate 7: s1[m:lazy|c:lazy]+s2[m:lazy|c:lazy] T=2
            '1 RequestedJoinBagFetchSquad static page1 sort fetch=[:]': 's1[m:lazy|c:lazy] T=4', // Hibernate 7: s1[m:lazy|c:lazy] T=2
            // A row with a pattern is a second page of one row: the row of m2 of s1, which has no badge, and the row of s3 both sort by a null badge name, and H2 takes a page after the first from a partial sort with a random pivot, so the page holds s1 or s3
            '1 RequestedJoinBagFetchSquad static page1 offset1 sort fetch=[:]': ~/s[13]\[m:lazy\|c:lazy\] T=4/, // Hibernate 7: s2[m:lazy|c:lazy] T=2
            '1 RequestedJoinBagFetchSquad findAllWhere sort fetch=[:]': 'null',
            '1 RequestedJoinBagFetchSquad static list sort members.name fetch join': 's3[m:|c:lazy]+s1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchSquad static list sort name fetch join': 's1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy]+s3[m:|c:lazy]',
            '1 RequestedJoinBagFetchTeam criteria {join members; order members.badge.name}': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]
            '1 RequestedJoinBagFetchTeam criteria {join members; order members.badge.name desc}': 's2[m:m3|c:lazy]+s1[m:m1,m2|c:lazy]+s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]', // Hibernate 7: s2[m:m3|c:lazy]+s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]
            '1 RequestedJoinBagFetchTeam criteria sort arg {join members LEFT}': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy] T=4', // Hibernate 7: s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy] T=3
            '1 RequestedJoinBagFetchTeam criteria sort arg {join members}': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy] T=4', // Hibernate 7: s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy] T=3
            '1 RequestedJoinBagFetchTeam criteria page10 {join members; order members.badge.name}': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy] T=4', // Hibernate 7: s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy] T=3
            '1 RequestedJoinBagFetchTeam criteria count {join members; order members.badge.name}': 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException', // Hibernate 7: 3; Hibernate 5 message: Column "BADGE_ALIA2_.NAME" must be in the GROUP BY list
            '1 RequestedJoinBagFetchTeam detached join members sort': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchTeam where join members sort': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchTeam finder fetch join sort': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchTeam finder fetch LEFT sort': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchTeam static list sort fetch=[members:join]': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchTeam static list sort desc fetch=[members:join]': 's2[m:m3|c:lazy]+s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]',
            '1 RequestedJoinBagFetchTeam static page10 sort fetch=[members:join]': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy] T=3',
            '1 RequestedJoinBagFetchTeam static page1 sort fetch=[members:join]': 's1[m:m1,m2|c:lazy] T=3',
            '1 RequestedJoinBagFetchTeam static page1 offset1 sort fetch=[members:join]': 's3[m:|c:lazy] T=3',
            '1 RequestedJoinBagFetchTeam findAllWhere sort fetch=[members:join]': 'null',
            '1 RequestedJoinBagFetchTeam static list sort fetch=[members:eager]': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchTeam static list sort desc fetch=[members:eager]': 's2[m:m3|c:lazy]+s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]',
            '1 RequestedJoinBagFetchTeam static page10 sort fetch=[members:eager]': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy] T=3',
            '1 RequestedJoinBagFetchTeam static page1 sort fetch=[members:eager]': 's1[m:m1,m2|c:lazy] T=3',
            '1 RequestedJoinBagFetchTeam static page1 offset1 sort fetch=[members:eager]': 's3[m:|c:lazy] T=3',
            '1 RequestedJoinBagFetchTeam findAllWhere sort fetch=[members:eager]': 'null',
            '1 RequestedJoinBagFetchTeam static list sort fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchTeam static list sort desc fetch=[members:LEFT]': 's2[m:m3|c:lazy]+s1[m:m1,m2|c:lazy]+s3[m:|c:lazy]',
            '1 RequestedJoinBagFetchTeam static page10 sort fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy]+s3[m:|c:lazy]+s2[m:m3|c:lazy] T=3',
            '1 RequestedJoinBagFetchTeam static page1 sort fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy] T=3',
            '1 RequestedJoinBagFetchTeam static page1 offset1 sort fetch=[members:LEFT]': 's3[m:|c:lazy] T=3',
            '1 RequestedJoinBagFetchTeam findAllWhere sort fetch=[members:LEFT]': 'null',
            '1 RequestedJoinBagFetchTeam static list sort fetch=[members:INNER]': 's1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchTeam static list sort desc fetch=[members:INNER]': 's2[m:m3|c:lazy]+s1[m:m1,m2|c:lazy]',
            '1 RequestedJoinBagFetchTeam static page10 sort fetch=[members:INNER]': 's1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy] T=2',
            '1 RequestedJoinBagFetchTeam static page1 sort fetch=[members:INNER]': 's1[m:m1,m2|c:lazy] T=2',
            '1 RequestedJoinBagFetchTeam static page1 offset1 sort fetch=[members:INNER]': 's2[m:m3|c:lazy] T=2',
            '1 RequestedJoinBagFetchTeam findAllWhere sort fetch=[members:INNER]': 'null',
            '1 RequestedJoinBagFetchTeam static list sort fetch=[:]': 's1[m:lazy|c:lazy]+s3[m:lazy|c:lazy]+s1[m:lazy|c:lazy]+s2[m:lazy|c:lazy]', // Hibernate 7: s1[m:lazy|c:lazy]+s2[m:lazy|c:lazy]
            '1 RequestedJoinBagFetchTeam static list sort desc fetch=[:]': 's2[m:lazy|c:lazy]+s1[m:lazy|c:lazy]+s1[m:lazy|c:lazy]+s3[m:lazy|c:lazy]', // Hibernate 7: s2[m:lazy|c:lazy]+s1[m:lazy|c:lazy]
            '1 RequestedJoinBagFetchTeam static page10 sort fetch=[:]': 's1[m:lazy|c:lazy]+s3[m:lazy|c:lazy]+s1[m:lazy|c:lazy]+s2[m:lazy|c:lazy] T=4', // Hibernate 7: s1[m:lazy|c:lazy]+s2[m:lazy|c:lazy] T=2
            '1 RequestedJoinBagFetchTeam static page1 sort fetch=[:]': 's1[m:lazy|c:lazy] T=4', // Hibernate 7: s1[m:lazy|c:lazy] T=2
            '1 RequestedJoinBagFetchTeam static page1 offset1 sort fetch=[:]': ~/s[13]\[m:lazy\|c:lazy\] T=4/, // Hibernate 7: s2[m:lazy|c:lazy] T=2
            '1 RequestedJoinBagFetchTeam findAllWhere sort fetch=[:]': 'null',
            '1 RequestedJoinBagFetchTeam static list sort members.name fetch join': 's3[m:|c:lazy]+s1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy]',
            '1 RequestedJoinBagFetchTeam static list sort name fetch join': 's1[m:m1,m2|c:lazy]+s2[m:m3|c:lazy]+s3[m:|c:lazy]',
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(members) fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findWhere loadgraph(members) fetch=[coaches:LEFT]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findAllWhere max loadgraph(members) fetch=[coaches:LEFT]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findAllWhere all loadgraph(members) fetch=[coaches:LEFT]': 'null',
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(members,coaches) fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(coaches) fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2]',
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(members) fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findWhere loadgraph(members) fetch=[coaches:INNER]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findAllWhere max loadgraph(members) fetch=[coaches:INNER]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findAllWhere all loadgraph(members) fetch=[coaches:INNER]': 'null',
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(members,coaches) fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(coaches) fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2]',
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(members) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchSquad findWhere loadgraph(members) fetch=[coaches:join]': 's1[m:lazy|c:c1]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchSquad findAllWhere max loadgraph(members) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchSquad findAllWhere all loadgraph(members) fetch=[coaches:join]': 'null',
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(members,coaches) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(coaches) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]',
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(members) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchSquad findWhere loadgraph(members) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchSquad findAllWhere max loadgraph(members) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchSquad findAllWhere all loadgraph(members) fetch=[:]': 'null',
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(members,coaches) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(coaches) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findAllWhere loadgraph(members) fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy]',
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(members) fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findWhere fetchgraph(members) fetch=[coaches:LEFT]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findAllWhere max fetchgraph(members) fetch=[coaches:LEFT]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findAllWhere all fetchgraph(members) fetch=[coaches:LEFT]': 'null',
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(members,coaches) fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(coaches) fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2]',
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(members) fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findWhere fetchgraph(members) fetch=[coaches:INNER]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findAllWhere max fetchgraph(members) fetch=[coaches:INNER]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findAllWhere all fetchgraph(members) fetch=[coaches:INNER]': 'null',
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(members,coaches) fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(coaches) fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2]',
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(members) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchSquad findWhere fetchgraph(members) fetch=[coaches:join]': 's1[m:lazy|c:c1]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchSquad findAllWhere max fetchgraph(members) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchSquad findAllWhere all fetchgraph(members) fetch=[coaches:join]': 'null',
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(members,coaches) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(coaches) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]',
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(members) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchSquad findWhere fetchgraph(members) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchSquad findAllWhere max fetchgraph(members) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchSquad findAllWhere all fetchgraph(members) fetch=[:]': 'null',
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(members,coaches) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(coaches) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2]
            '2 RequestedJoinBagFetchSquad findAllWhere fetchgraph(members) fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy]',
            '2 RequestedJoinBagFetchSquad findAllWhere fetch both LEFT': 'ERR:HibernateSystemException/MultipleBagFetchException', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException; Hibernate 5 message: cannot simultaneously fetch multiple bags
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(members) fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findWhere loadgraph(members) fetch=[coaches:LEFT]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere max loadgraph(members) fetch=[coaches:LEFT]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere all loadgraph(members) fetch=[coaches:LEFT]': 'null',
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(members,coaches) fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(coaches) fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2]',
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(members) fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findWhere loadgraph(members) fetch=[coaches:INNER]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere max loadgraph(members) fetch=[coaches:INNER]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere all loadgraph(members) fetch=[coaches:INNER]': 'null',
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(members,coaches) fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(coaches) fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2]',
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(members) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchTeam findWhere loadgraph(members) fetch=[coaches:join]': 's1[m:lazy|c:c1]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchTeam findAllWhere max loadgraph(members) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchTeam findAllWhere all loadgraph(members) fetch=[coaches:join]': 'null',
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(members,coaches) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(coaches) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]',
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(members) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchTeam findWhere loadgraph(members) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchTeam findAllWhere max loadgraph(members) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchTeam findAllWhere all loadgraph(members) fetch=[:]': 'null',
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(members,coaches) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(coaches) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere loadgraph(members) fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy]',
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(members) fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findWhere fetchgraph(members) fetch=[coaches:LEFT]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere max fetchgraph(members) fetch=[coaches:LEFT]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere all fetchgraph(members) fetch=[coaches:LEFT]': 'null',
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(members,coaches) fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(coaches) fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2]',
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(members) fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findWhere fetchgraph(members) fetch=[coaches:INNER]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere max fetchgraph(members) fetch=[coaches:INNER]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere all fetchgraph(members) fetch=[coaches:INNER]': 'null',
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(members,coaches) fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(coaches) fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2]',
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(members) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchTeam findWhere fetchgraph(members) fetch=[coaches:join]': 's1[m:lazy|c:c1]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchTeam findAllWhere max fetchgraph(members) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchTeam findAllWhere all fetchgraph(members) fetch=[coaches:join]': 'null',
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(members,coaches) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(coaches) fetch=[coaches:join]': 's1[m:lazy|c:c1,c2]',
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(members) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchTeam findWhere fetchgraph(members) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchTeam findAllWhere max fetchgraph(members) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy]
            '2 RequestedJoinBagFetchTeam findAllWhere all fetchgraph(members) fetch=[:]': 'null',
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(members,coaches) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:m1,m2|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(coaches) fetch=[:]': 's1[m:lazy|c:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2]
            '2 RequestedJoinBagFetchTeam findAllWhere fetchgraph(members) fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy]',
            '2 RequestedJoinBagFetchTeam findAllWhere fetch both LEFT': 's1[m:m1,m2|c:c1,c2]',
    ]

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = { id generator: 'identity' }
        manager.registerDomainClasses(RequestedJoinBagFetchSquad, RequestedJoinBagFetchMember, RequestedJoinBagFetchBadge, RequestedJoinBagFetchCoach, RequestedJoinBagFetchTeam)
    }

    void setup() {
        RequestedJoinBagFetchBadge b1 = new RequestedJoinBagFetchBadge(name: 'b1').save(failOnError: true)
        RequestedJoinBagFetchBadge b3 = new RequestedJoinBagFetchBadge(name: 'b3').save(failOnError: true)
        new RequestedJoinBagFetchSquad(name: 's1').addToMembers(name: 'm1', badge: b1).addToMembers(name: 'm2').addToCoaches(name: 'c1').addToCoaches(name: 'c2').save(failOnError: true)
        new RequestedJoinBagFetchSquad(name: 's2').addToMembers(name: 'm3', badge: b3).addToCoaches(name: 'c3').save(failOnError: true)
        new RequestedJoinBagFetchSquad(name: 's3').save(failOnError: true)
        new RequestedJoinBagFetchTeam(name: 's1').addToMembers(name: 'm1', badge: b1).addToMembers(name: 'm2').addToCoaches(name: 'c1').addToCoaches(name: 'c2').save(failOnError: true)
        new RequestedJoinBagFetchTeam(name: 's2').addToMembers(name: 'm3', badge: b3).addToCoaches(name: 'c3').save(failOnError: true)
        new RequestedJoinBagFetchTeam(name: 's3').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    private static String show(Object result) {
        (result instanceof Collection ? result : [result]).collect { it == null ? 'null' : "${it.name}[m:${Hibernate.isInitialized(it.members) ? it.members.collect { m -> m?.name }.sort().join(',') : 'lazy'}|c:${Hibernate.isInitialized(it.coaches) ? it.coaches.collect { p -> p?.name }.sort().join(',') : 'lazy'}]" }.join('+') +
                (result instanceof PagedResultList ? " T=${result.totalCount}" : '')
    }

    private static String error(Throwable e) {
        Throwable root = e
        while (root.cause != null && root.cause != root) {
            root = root.cause
        }
        "ERR:${e.class.simpleName}/${root.class.simpleName}"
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

        then:
        calls.keySet() == EXPECTED.keySet()
        calls.size() == 186
    }

    private Map graphOf(Class type, String hint, List<String> names) {
        RootGraph graph = manager.hibernateSession.createEntityGraph(type)
        names.each { graph.addAttributeNodes(it) }
        [(hint): graph]
    }

    private void calls1() {
        [RequestedJoinBagFetchSquad, RequestedJoinBagFetchTeam].each { Class d ->
            String n = d.simpleName
            record("1 $n criteria {join members; order members.badge.name}") { show(d.createCriteria().list { join('members'); order('members.badge.name') }) }
            record("1 $n criteria {join members; order members.badge.name desc}") { show(d.createCriteria().list { join('members'); order('members.badge.name', 'desc') }) }
            record("1 $n criteria sort arg {join members LEFT}") { show(d.createCriteria().list(sort: 'members.badge.name') { join('members', JoinType.LEFT) }) }
            record("1 $n criteria sort arg {join members}") { show(d.createCriteria().list(sort: 'members.badge.name') { join('members') }) }
            record("1 $n criteria page10 {join members; order members.badge.name}") { show(d.createCriteria().list(max: 10) { join('members'); order('members.badge.name') }) }
            record("1 $n criteria count {join members; order members.badge.name}") { d.createCriteria().count { join('members'); order('members.badge.name') } }
            record("1 $n detached join members sort") { show(new DetachedCriteria(d).join('members').sort('members.badge.name').list()) }
            record("1 $n where join members sort") { show(d.where { }.join('members').sort('members.badge.name').list()) }
            record("1 $n finder fetch join sort") { show(d.findAllByNameLike('s%', [fetch: [members: 'join'], sort: 'members.badge.name'])) }
            record("1 $n finder fetch LEFT sort") { show(d.findAllByNameLike('s%', [fetch: [members: JoinType.LEFT], sort: 'members.badge.name'])) }
            [[members: 'join'], [members: 'eager'], [members: JoinType.LEFT], [members: JoinType.INNER], [:]].each { Map f ->
                Map fa = f ? [fetch: f] : [:]
                record("1 $n static list sort fetch=${f}") { show(d.list([sort: 'members.badge.name'] + fa)) }
                record("1 $n static list sort desc fetch=${f}") { show(d.list([sort: 'members.badge.name', order: 'desc'] + fa)) }
                record("1 $n static page10 sort fetch=${f}") { show(d.list([max: 10, sort: 'members.badge.name'] + fa)) }
                record("1 $n static page1 sort fetch=${f}") { show(d.list([max: 1, sort: 'members.badge.name'] + fa)) }
                record("1 $n static page1 offset1 sort fetch=${f}") { show(d.list([max: 1, offset: 1, sort: 'members.badge.name'] + fa)) }
                record("1 $n findAllWhere sort fetch=${f}") { show(d.findAllWhere([:], [sort: 'members.badge.name'] + fa)) }
            }
            record("1 $n static list sort members.name fetch join") { show(d.list(sort: 'members.name', fetch: [members: 'join'])) }
            record("1 $n static list sort name fetch join") { show(d.list(sort: 'name', fetch: [members: 'join'])) }
        }
    }

    void 'a fetched collection keeps its elements when the list sorts by an association of the elements: #key'() {
        given:
        calls1()

        expect:
        EXPECTED[key] instanceof Pattern ? attempt(calls[key]) ==~ EXPECTED[key] : attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('1 ')
    }

    private void calls2() {
        [RequestedJoinBagFetchSquad, RequestedJoinBagFetchTeam].each { Class d ->
            String n = d.simpleName
            ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph'].each { String hint ->
                String h = hint.substring(hint.lastIndexOf('.') + 1)
                [[coaches: JoinType.LEFT], [coaches: JoinType.INNER], [coaches: 'join'], [:]].each { Map f ->
                    Map fa = f ? [fetch: f] : [:]
                    record("2 $n findAllWhere $h(members) fetch=${f}") { show(d.findAllWhere([name: 's1'], fa + graphOf(d, hint, ['members']))) }
                    record("2 $n findWhere $h(members) fetch=${f}") { show(d.findWhere([name: 's1'], fa + graphOf(d, hint, ['members']))) }
                    record("2 $n findAllWhere max $h(members) fetch=${f}") { show(d.findAllWhere([name: 's1'], [max: 5] + fa + graphOf(d, hint, ['members']))) }
                    record("2 $n findAllWhere all $h(members) fetch=${f}") { show(d.findAllWhere([:], fa + graphOf(d, hint, ['members']))) }
                    record("2 $n findAllWhere $h(members,coaches) fetch=${f}") { show(d.findAllWhere([name: 's1'], fa + graphOf(d, hint, ['members', 'coaches']))) }
                    record("2 $n findAllWhere $h(coaches) fetch=${f}") { show(d.findAllWhere([name: 's1'], fa + graphOf(d, hint, ['coaches']))) }
                }
                record("2 $n findAllWhere $h(members) fetch=[members:LEFT]") { show(d.findAllWhere([name: 's1'], [fetch: [members: JoinType.LEFT]] + graphOf(d, hint, ['members']))) }
            }
            record("2 $n findAllWhere fetch both LEFT") { show(d.findAllWhere([name: 's1'], [fetch: [members: JoinType.LEFT, coaches: JoinType.LEFT]])) }
        }
    }

    void 'a collection that an entity graph names is loaded next to a join type of another collection: #key'() {
        given:
        calls2()

        expect:
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('2 ')
    }
}

@Entity
class RequestedJoinBagFetchBadge {
    String name
}

@Entity
class RequestedJoinBagFetchSquad {
    String name
    Collection<RequestedJoinBagFetchMember> members
    Collection<RequestedJoinBagFetchCoach> coaches
    static hasMany = [members: RequestedJoinBagFetchMember, coaches: RequestedJoinBagFetchCoach]
}

@Entity
class RequestedJoinBagFetchMember {
    String name
    RequestedJoinBagFetchBadge badge
    static belongsTo = [squad: RequestedJoinBagFetchSquad]
    static constraints = {
        badge nullable: true
        squad nullable: true
        team nullable: true
    }
    RequestedJoinBagFetchTeam team
}

@Entity
class RequestedJoinBagFetchCoach {
    String name
    RequestedJoinBagFetchSquad squad
    RequestedJoinBagFetchTeam team
    static constraints = {
        squad nullable: true
        team nullable: true
    }
}

@Entity
class RequestedJoinBagFetchTeam {
    String name
    static hasMany = [members: RequestedJoinBagFetchMember, coaches: RequestedJoinBagFetchCoach]
}
