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
import org.hibernate.FetchMode
import org.hibernate.Hibernate

import jakarta.persistence.criteria.JoinType
import java.util.regex.Pattern

/**
 * What a list returns, with what it fetched and the total of a page, for the lists of a review of the requested join
 * types: a page that fetches a collection and sorts by another one, the pages and the total of a list that fetches a
 * collection and sorts by an association of its elements, a fetch of a path through a collection next to such a sort,
 * a fetch mode inside an association block next to an inner join inside {@code and}, a direction of the sort given as
 * a GString, and a join type for a property of an association or for a path with an empty name next to a sort through
 * the association, and without it. A team has its members as a bag or as a list.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the specification runs on the Hibernate 5 TCK manager, given the identity generator that the Hibernate 7
 *     TCK manager configures for every entity</li>
 * </ul>
 */
class RequestedJoinSortedPageSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    private static final Map<String, Object> EXPECTED = [
            '1 BagTeam static list max2 offset0 sort trophies.name fetch=[members:join]': 'C[]+A[a1,a2] T=4', // Hibernate 7: A[a1,a2] T=3
            '1 BagTeam criteria list max2 offset0 sort trophies.name fetchArg=[members:join]': 'C[]+A[a1,a2] T=4', // Hibernate 7: A[a1,a2]+A[a1,a2] T=3
            '1 BagTeam static list max2 offset2 sort trophies.name fetch=[members:join]': 'A[a1,a2]+B[b1] T=4', // Hibernate 7: B[b1] T=3
            '1 BagTeam criteria list max2 offset2 sort trophies.name fetchArg=[members:join]': 'A[a1,a2]+B[b1] T=4', // Hibernate 7: B[b1] T=3
            '1 BagTeam static list sort trophies.name fetch=[members:join]': 'C[]+A[a1,a2]+B[b1]', // Hibernate 7: A[a1,a2]+B[b1]
            '1 BagTeam static list max2 offset0 sort trophies.name fetch=[members:LEFT]': 'C[]+A[a1,a2] T=4', // Hibernate 7: A[a1,a2] T=3
            '1 BagTeam criteria list max2 offset0 sort trophies.name fetchArg=[members:LEFT]': 'C[lazy]+A[lazy] T=4', // Hibernate 7: A[a1,a2]+A[a1,a2] T=3
            '1 BagTeam static list max2 offset2 sort trophies.name fetch=[members:LEFT]': 'A[a1,a2]+B[b1] T=4', // Hibernate 7: B[b1] T=3
            '1 BagTeam criteria list max2 offset2 sort trophies.name fetchArg=[members:LEFT]': 'A[lazy]+B[lazy] T=4', // Hibernate 7: B[b1] T=3
            '1 BagTeam static list sort trophies.name fetch=[members:LEFT]': 'C[]+A[a1,a2]+B[b1]', // Hibernate 7: A[a1,a2]+B[b1]
            '1 BagTeam static list max2 offset0 sort trophies.name fetch=[:]': 'C[lazy]+A[lazy] T=4', // Hibernate 7: A[lazy]+A[lazy] T=3
            '1 BagTeam criteria list max2 offset0 sort trophies.name fetchArg=[:]': 'C[lazy]+A[lazy] T=4', // Hibernate 7: A[lazy]+A[lazy] T=3
            '1 BagTeam static list max2 offset2 sort trophies.name fetch=[:]': 'A[lazy]+B[lazy] T=4', // Hibernate 7: B[lazy] T=3
            '1 BagTeam criteria list max2 offset2 sort trophies.name fetchArg=[:]': 'A[lazy]+B[lazy] T=4', // Hibernate 7: B[lazy] T=3
            '1 BagTeam static list sort trophies.name fetch=[:]': 'C[lazy]+A[lazy]+A[lazy]+B[lazy]', // Hibernate 7: A[lazy]+A[lazy]+B[lazy]
            '1 BagTeam criteria list max2 sort trophies.name join(members)': 'C[]+A[a1,a2] T=4', // Hibernate 7: A[a1,a2]+A[a1,a2] T=3
            '1 ListTeam static list max2 offset0 sort trophies.name fetch=[members:join]': 'C[]+A[a1,a2] T=3', // Hibernate 7: A[a1,a2]+B[b1] T=2
            // The rows with a pattern join the members of ListTeam on a page: A has a row for a1 and one for a2 for each trophy, which tie on the name of the trophy, and which of them the page takes varies from run to run, so A holds [a1], [null, a2] or [a1, a2]
            '1 ListTeam criteria list max2 offset0 sort trophies.name fetchArg=[members:join]': ~/C\[\]\+A\[(a1|null,a2)\] T=4/, // Hibernate 7: A[a1,a2]+B[b1] T=2
            '1 ListTeam static list max2 offset2 sort trophies.name fetch=[members:join]': 'B[b1] T=3', // Hibernate 7:  T=2
            '1 ListTeam criteria list max2 offset2 sort trophies.name fetchArg=[members:join]': ~/A\[(a1|null,a2|a1,a2)\]\+A\[\1\] T=4/, // Hibernate 7:  T=2
            '1 ListTeam static list sort trophies.name fetch=[members:join]': 'C[]+A[a1,a2]+B[b1]', // Hibernate 7: A[a1,a2]+B[b1]
            '1 ListTeam static list max2 offset0 sort trophies.name fetch=[members:LEFT]': 'C[]+A[a1,a2] T=3', // Hibernate 7: A[a1,a2]+B[b1] T=2
            '1 ListTeam criteria list max2 offset0 sort trophies.name fetchArg=[members:LEFT]': 'C[lazy]+A[lazy] T=4', // Hibernate 7: A[a1,a2]+B[b1] T=2
            '1 ListTeam static list max2 offset2 sort trophies.name fetch=[members:LEFT]': 'B[b1] T=3', // Hibernate 7:  T=2
            '1 ListTeam criteria list max2 offset2 sort trophies.name fetchArg=[members:LEFT]': 'A[lazy]+B[lazy] T=4', // Hibernate 7:  T=2
            '1 ListTeam static list sort trophies.name fetch=[members:LEFT]': 'C[]+A[a1,a2]+B[b1]', // Hibernate 7: A[a1,a2]+B[b1]
            '1 ListTeam static list max2 offset0 sort trophies.name fetch=[:]': 'C[lazy]+A[lazy] T=4', // Hibernate 7: A[lazy]+A[lazy] T=3
            '1 ListTeam criteria list max2 offset0 sort trophies.name fetchArg=[:]': 'C[lazy]+A[lazy] T=4', // Hibernate 7: A[lazy]+A[lazy] T=3
            '1 ListTeam static list max2 offset2 sort trophies.name fetch=[:]': 'A[lazy]+B[lazy] T=4', // Hibernate 7: B[lazy] T=3
            '1 ListTeam criteria list max2 offset2 sort trophies.name fetchArg=[:]': 'A[lazy]+B[lazy] T=4', // Hibernate 7: B[lazy] T=3
            '1 ListTeam static list sort trophies.name fetch=[:]': 'C[lazy]+A[lazy]+A[lazy]+B[lazy]', // Hibernate 7: A[lazy]+A[lazy]+B[lazy]
            '1 ListTeam criteria list max2 sort trophies.name join(members)': ~/C\[\]\+A\[(a1|null,a2)\] T=4/, // Hibernate 7: A[a1,a2]+B[b1] T=2
            '2 BagTeam static list max1 offset0 sort members.badge.name fetch=[members:LEFT]': 'C[] T=3',
            '2 BagTeam criteria list max1 offset0 sort members.badge.name fetchArg=[members:LEFT]': 'C[lazy] T=4', // Hibernate 7: C[] T=3
            '2 BagTeam static list max1 offset0 sort members.name fetch=[members:LEFT]': 'C[] T=3',
            '2 BagTeam static list max1 offset1 sort members.badge.name fetch=[members:LEFT]': 'A[a1,a2] T=3',
            '2 BagTeam criteria list max1 offset1 sort members.badge.name fetchArg=[members:LEFT]': 'A[lazy] T=4', // Hibernate 7: A[a1,a2] T=3
            '2 BagTeam static list max1 offset1 sort members.name fetch=[members:LEFT]': 'A[a1,a2] T=3',
            '2 BagTeam static list max1 offset2 sort members.badge.name fetch=[members:LEFT]': 'B[b1] T=3',
            '2 BagTeam criteria list max1 offset2 sort members.badge.name fetchArg=[members:LEFT]': 'A[lazy] T=4', // Hibernate 7: B[b1] T=3
            '2 BagTeam static list max1 offset2 sort members.name fetch=[members:LEFT]': 'B[b1] T=3',
            '2 BagTeam static list sort members.badge.name fetch=[members:LEFT]': 'C[]+A[a1,a2]+B[b1]',
            '2 BagTeam static list max1 offset0 sort members.badge.name fetch=[members:INNER]': 'A[a1,a2] T=2',
            '2 BagTeam criteria list max1 offset0 sort members.badge.name fetchArg=[members:INNER]': 'A[lazy] T=3', // Hibernate 7: A[a1,a2] T=2
            '2 BagTeam static list max1 offset0 sort members.name fetch=[members:INNER]': 'A[a1,a2] T=2',
            '2 BagTeam static list max1 offset1 sort members.badge.name fetch=[members:INNER]': 'B[b1] T=2',
            '2 BagTeam criteria list max1 offset1 sort members.badge.name fetchArg=[members:INNER]': 'A[lazy] T=3', // Hibernate 7: B[b1] T=2
            '2 BagTeam static list max1 offset1 sort members.name fetch=[members:INNER]': 'B[b1] T=2',
            '2 BagTeam static list max1 offset2 sort members.badge.name fetch=[members:INNER]': ' T=2',
            '2 BagTeam criteria list max1 offset2 sort members.badge.name fetchArg=[members:INNER]': 'B[lazy] T=3', // Hibernate 7:  T=2
            '2 BagTeam static list max1 offset2 sort members.name fetch=[members:INNER]': ' T=2',
            '2 BagTeam static list sort members.badge.name fetch=[members:INNER]': 'A[a1,a2]+B[b1]',
            '2 BagTeam static list max1 offset0 sort members.badge.name fetch=[members:join]': 'C[] T=3',
            '2 BagTeam criteria list max1 offset0 sort members.badge.name fetchArg=[members:join]': 'C[] T=4', // Hibernate 7: C[] T=3
            '2 BagTeam static list max1 offset0 sort members.name fetch=[members:join]': 'C[] T=3',
            '2 BagTeam static list max1 offset1 sort members.badge.name fetch=[members:join]': 'A[a1,a2] T=3',
            '2 BagTeam criteria list max1 offset1 sort members.badge.name fetchArg=[members:join]': 'A[a1] T=4', // Hibernate 7: A[a1,a2] T=3
            '2 BagTeam static list max1 offset1 sort members.name fetch=[members:join]': 'A[a1,a2] T=3',
            '2 BagTeam static list max1 offset2 sort members.badge.name fetch=[members:join]': 'B[b1] T=3',
            '2 BagTeam criteria list max1 offset2 sort members.badge.name fetchArg=[members:join]': 'A[a2] T=4', // Hibernate 7: B[b1] T=3
            '2 BagTeam static list max1 offset2 sort members.name fetch=[members:join]': 'B[b1] T=3',
            '2 BagTeam static list sort members.badge.name fetch=[members:join]': 'C[]+A[a1,a2]+B[b1]',
            '2 BagTeam static list max1 offset0 sort members.badge.name fetch=[:]': 'C[lazy] T=4', // Hibernate 7: A[lazy] T=3
            '2 BagTeam criteria list max1 offset0 sort members.badge.name fetchArg=[:]': 'C[lazy] T=4', // Hibernate 7: A[lazy] T=3
            '2 BagTeam static list max1 offset0 sort members.name fetch=[:]': 'C[lazy] T=4', // Hibernate 7: A[lazy] T=3
            '2 BagTeam static list max1 offset1 sort members.badge.name fetch=[:]': 'A[lazy] T=4', // Hibernate 7: A[lazy] T=3
            '2 BagTeam criteria list max1 offset1 sort members.badge.name fetchArg=[:]': 'A[lazy] T=4', // Hibernate 7: A[lazy] T=3
            '2 BagTeam static list max1 offset1 sort members.name fetch=[:]': 'A[lazy] T=4', // Hibernate 7: A[lazy] T=3
            '2 BagTeam static list max1 offset2 sort members.badge.name fetch=[:]': 'A[lazy] T=4', // Hibernate 7: B[lazy] T=3
            '2 BagTeam criteria list max1 offset2 sort members.badge.name fetchArg=[:]': 'A[lazy] T=4', // Hibernate 7: B[lazy] T=3
            '2 BagTeam static list max1 offset2 sort members.name fetch=[:]': 'A[lazy] T=4', // Hibernate 7: B[lazy] T=3
            '2 BagTeam static list sort members.badge.name fetch=[:]': 'C[lazy]+A[lazy]+A[lazy]+B[lazy]', // Hibernate 7: A[lazy]+A[lazy]+B[lazy]
            '2 BagTeam criteria list max1 offset0 {join members LEFT; order members.badge.name}': 'C[lazy] T=4', // Hibernate 7: C[] T=3
            '2 BagTeam criteria list max1 offset1 {join members LEFT; order members.badge.name}': 'A[lazy] T=4', // Hibernate 7: A[a1,a2] T=3
            '2 BagTeam criteria list max1 offset2 {join members LEFT; order members.badge.name}': 'A[lazy] T=4', // Hibernate 7: B[b1] T=3
            '2 BagTeam criteria count {join members LEFT; order members.badge.name}': 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException', // Hibernate 7: 3; Hibernate 5 message: Column "BADGE_ALIA2_.NAME" must be in the GROUP BY list
            '2 ListTeam static list max1 offset0 sort members.badge.name fetch=[members:LEFT]': 'C[] T=3',
            '2 ListTeam criteria list max1 offset0 sort members.badge.name fetchArg=[members:LEFT]': 'C[lazy] T=4', // Hibernate 7: C[] T=3
            '2 ListTeam static list max1 offset0 sort members.name fetch=[members:LEFT]': 'C[] T=3',
            '2 ListTeam static list max1 offset1 sort members.badge.name fetch=[members:LEFT]': 'A[a1,a2] T=3',
            '2 ListTeam criteria list max1 offset1 sort members.badge.name fetchArg=[members:LEFT]': 'A[lazy] T=4', // Hibernate 7: A[a1,a2] T=3
            '2 ListTeam static list max1 offset1 sort members.name fetch=[members:LEFT]': 'A[a1,a2] T=3',
            '2 ListTeam static list max1 offset2 sort members.badge.name fetch=[members:LEFT]': 'B[b1] T=3',
            '2 ListTeam criteria list max1 offset2 sort members.badge.name fetchArg=[members:LEFT]': 'A[lazy] T=4', // Hibernate 7: B[b1] T=3
            '2 ListTeam static list max1 offset2 sort members.name fetch=[members:LEFT]': 'B[b1] T=3',
            '2 ListTeam static list sort members.badge.name fetch=[members:LEFT]': 'C[]+A[a1,a2]+B[b1]',
            '2 ListTeam static list max1 offset0 sort members.badge.name fetch=[members:INNER]': 'A[a1,a2] T=2',
            '2 ListTeam criteria list max1 offset0 sort members.badge.name fetchArg=[members:INNER]': 'A[lazy] T=3', // Hibernate 7: A[a1,a2] T=2
            '2 ListTeam static list max1 offset0 sort members.name fetch=[members:INNER]': 'A[a1,a2] T=2',
            '2 ListTeam static list max1 offset1 sort members.badge.name fetch=[members:INNER]': 'B[b1] T=2',
            '2 ListTeam criteria list max1 offset1 sort members.badge.name fetchArg=[members:INNER]': 'A[lazy] T=3', // Hibernate 7: B[b1] T=2
            '2 ListTeam static list max1 offset1 sort members.name fetch=[members:INNER]': 'B[b1] T=2',
            '2 ListTeam static list max1 offset2 sort members.badge.name fetch=[members:INNER]': ' T=2',
            '2 ListTeam criteria list max1 offset2 sort members.badge.name fetchArg=[members:INNER]': 'B[lazy] T=3', // Hibernate 7:  T=2
            '2 ListTeam static list max1 offset2 sort members.name fetch=[members:INNER]': ' T=2',
            '2 ListTeam static list sort members.badge.name fetch=[members:INNER]': 'A[a1,a2]+B[b1]',
            '2 ListTeam static list max1 offset0 sort members.badge.name fetch=[members:join]': 'C[] T=3',
            '2 ListTeam criteria list max1 offset0 sort members.badge.name fetchArg=[members:join]': 'C[] T=4', // Hibernate 7: C[] T=3
            '2 ListTeam static list max1 offset0 sort members.name fetch=[members:join]': 'C[] T=3',
            '2 ListTeam static list max1 offset1 sort members.badge.name fetch=[members:join]': 'A[a1,a2] T=3',
            '2 ListTeam criteria list max1 offset1 sort members.badge.name fetchArg=[members:join]': 'A[a1] T=4', // Hibernate 7: A[a1,a2] T=3
            '2 ListTeam static list max1 offset1 sort members.name fetch=[members:join]': 'A[a1,a2] T=3',
            '2 ListTeam static list max1 offset2 sort members.badge.name fetch=[members:join]': 'B[b1] T=3',
            '2 ListTeam criteria list max1 offset2 sort members.badge.name fetchArg=[members:join]': 'A[null,a2] T=4', // Hibernate 7: B[b1] T=3
            '2 ListTeam static list max1 offset2 sort members.name fetch=[members:join]': 'B[b1] T=3',
            '2 ListTeam static list sort members.badge.name fetch=[members:join]': 'C[]+A[a1,a2]+B[b1]',
            '2 ListTeam static list max1 offset0 sort members.badge.name fetch=[:]': 'C[lazy] T=4', // Hibernate 7: A[lazy] T=3
            '2 ListTeam criteria list max1 offset0 sort members.badge.name fetchArg=[:]': 'C[lazy] T=4', // Hibernate 7: A[lazy] T=3
            '2 ListTeam static list max1 offset0 sort members.name fetch=[:]': 'C[lazy] T=4', // Hibernate 7: A[lazy] T=3
            '2 ListTeam static list max1 offset1 sort members.badge.name fetch=[:]': 'A[lazy] T=4', // Hibernate 7: A[lazy] T=3
            '2 ListTeam criteria list max1 offset1 sort members.badge.name fetchArg=[:]': 'A[lazy] T=4', // Hibernate 7: A[lazy] T=3
            '2 ListTeam static list max1 offset1 sort members.name fetch=[:]': 'A[lazy] T=4', // Hibernate 7: A[lazy] T=3
            '2 ListTeam static list max1 offset2 sort members.badge.name fetch=[:]': 'A[lazy] T=4', // Hibernate 7: B[lazy] T=3
            '2 ListTeam criteria list max1 offset2 sort members.badge.name fetchArg=[:]': 'A[lazy] T=4', // Hibernate 7: B[lazy] T=3
            '2 ListTeam static list max1 offset2 sort members.name fetch=[:]': 'A[lazy] T=4', // Hibernate 7: B[lazy] T=3
            '2 ListTeam static list sort members.badge.name fetch=[:]': 'C[lazy]+A[lazy]+A[lazy]+B[lazy]', // Hibernate 7: A[lazy]+A[lazy]+B[lazy]
            '2 ListTeam criteria list max1 offset0 {join members LEFT; order members.badge.name}': 'C[lazy] T=4', // Hibernate 7: C[] T=3
            '2 ListTeam criteria list max1 offset1 {join members LEFT; order members.badge.name}': 'A[lazy] T=4', // Hibernate 7: A[a1,a2] T=3
            '2 ListTeam criteria list max1 offset2 {join members LEFT; order members.badge.name}': 'A[lazy] T=4', // Hibernate 7: B[b1] T=3
            '2 ListTeam criteria count {join members LEFT; order members.badge.name}': 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException', // Hibernate 7: 3; Hibernate 5 message: Column "BADGE_ALIA2_.NAME" must be in the GROUP BY list
            '3 BagTeam static list sort members.contract.name fetch=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static page10 sort members.contract.name fetch=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 BagTeam criteria list sort members.contract.name fetchArg=[members.badge:LEFT]': 'A[a1,a2]+C[]+A[a1,a2]+B[b1] T=4', // Hibernate 7: A[a1,a2]+C[]+B[b1] T=3
            '3 BagTeam finder sort members.contract.name fetch=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static list sort members.contract.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1]',
            '3 BagTeam static page10 sort members.contract.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1] T=2',
            '3 BagTeam criteria list sort members.contract.name fetchArg=[members.badge:INNER]': 'A[a1,a2]+A[a1,a2]+B[b1] T=3', // Hibernate 7: A[a1,a2]+B[b1] T=2
            '3 BagTeam finder sort members.contract.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1]',
            '3 BagTeam static list sort members.contract.name fetch=[members.badge:join]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static page10 sort members.contract.name fetch=[members.badge:join]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 BagTeam criteria list sort members.contract.name fetchArg=[members.badge:join]': 'A[lazy]+C[lazy]+A[lazy]+B[lazy] T=4', // Hibernate 7: A[a1,a2]+C[]+B[b1] T=3
            '3 BagTeam finder sort members.contract.name fetch=[members.badge:join]': 'A[lazy]+C[lazy]+B[lazy]', // Hibernate 7: A[a1,a2]+C[]+B[b1]
            '3 BagTeam static list sort members.contract.name fetch=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static page10 sort members.contract.name fetch=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 BagTeam criteria list sort members.contract.name fetchArg=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+A[a1,a2]+B[b1] T=4', // Hibernate 7: A[a1,a2]+C[]+B[b1] T=3
            '3 BagTeam finder sort members.contract.name fetch=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static list sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static page10 sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 BagTeam criteria list sort members.contract.name fetchArg=[members:LEFT]': 'A[a1,a2]+C[]+A[a1,a2]+B[b1] T=4', // Hibernate 7: A[a1,a2]+C[]+B[b1] T=3
            '3 BagTeam finder sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static list sort members.contract.name fetch=[:]': 'A[lazy]+C[lazy]+A[lazy]+B[lazy]', // Hibernate 7: A[lazy]+B[lazy]
            '3 BagTeam static page10 sort members.contract.name fetch=[:]': 'A[lazy]+C[lazy]+A[lazy]+B[lazy] T=4', // Hibernate 7: A[lazy]+B[lazy] T=2
            '3 BagTeam criteria list sort members.contract.name fetchArg=[:]': 'A[lazy]+C[lazy]+A[lazy]+B[lazy] T=4', // Hibernate 7: A[lazy]+B[lazy] T=2
            '3 BagTeam finder sort members.contract.name fetch=[:]': 'A[lazy]+C[lazy]+B[lazy]', // Hibernate 7: A[lazy]+B[lazy]
            '3 BagTeam criteria {join members.badge LEFT; order members.contract.name}': 'A[a1,a2]+C[]+A[a1,a2]+B[b1]', // Hibernate 7: A[a1,a2]+C[]+B[b1]
            '3 BagTeam criteria {join members.badge; order members.contract.name}': 'A[lazy]+C[lazy]+A[lazy]+B[lazy]', // Hibernate 7: A[a1,a2]+C[]+B[b1]
            '3 BagTeam detached join members.badge LEFT sort members.contract.name': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static list sort name fetch=[members.badge:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '3 ListTeam static list sort members.contract.name fetch=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static page10 sort members.contract.name fetch=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 ListTeam criteria list sort members.contract.name fetchArg=[members.badge:LEFT]': 'A[a1,a2]+C[]+A[a1,a2]+B[b1] T=4', // Hibernate 7: A[a1,a2]+C[]+B[b1] T=3
            '3 ListTeam finder sort members.contract.name fetch=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static list sort members.contract.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1]',
            '3 ListTeam static page10 sort members.contract.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1] T=2',
            '3 ListTeam criteria list sort members.contract.name fetchArg=[members.badge:INNER]': 'A[a1,a2]+A[a1,a2]+B[b1] T=3', // Hibernate 7: A[a1,a2]+B[b1] T=2
            '3 ListTeam finder sort members.contract.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1]',
            '3 ListTeam static list sort members.contract.name fetch=[members.badge:join]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static page10 sort members.contract.name fetch=[members.badge:join]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 ListTeam criteria list sort members.contract.name fetchArg=[members.badge:join]': 'A[lazy]+C[lazy]+A[lazy]+B[lazy] T=4', // Hibernate 7: A[a1,a2]+C[]+B[b1] T=3
            '3 ListTeam finder sort members.contract.name fetch=[members.badge:join]': 'A[lazy]+C[lazy]+B[lazy]', // Hibernate 7: A[a1,a2]+C[]+B[b1]
            '3 ListTeam static list sort members.contract.name fetch=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static page10 sort members.contract.name fetch=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 ListTeam criteria list sort members.contract.name fetchArg=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+A[a1,a2]+B[b1] T=4', // Hibernate 7: A[a1,a2]+C[]+B[b1] T=3
            '3 ListTeam finder sort members.contract.name fetch=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static list sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static page10 sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 ListTeam criteria list sort members.contract.name fetchArg=[members:LEFT]': 'A[a1,a2]+C[]+A[a1,a2]+B[b1] T=4', // Hibernate 7: A[a1,a2]+C[]+B[b1] T=3
            '3 ListTeam finder sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static list sort members.contract.name fetch=[:]': 'A[lazy]+C[lazy]+A[lazy]+B[lazy]', // Hibernate 7: A[lazy]+B[lazy]
            '3 ListTeam static page10 sort members.contract.name fetch=[:]': 'A[lazy]+C[lazy]+A[lazy]+B[lazy] T=4', // Hibernate 7: A[lazy]+B[lazy] T=2
            '3 ListTeam criteria list sort members.contract.name fetchArg=[:]': 'A[lazy]+C[lazy]+A[lazy]+B[lazy] T=4', // Hibernate 7: A[lazy]+B[lazy] T=2
            '3 ListTeam finder sort members.contract.name fetch=[:]': 'A[lazy]+C[lazy]+B[lazy]', // Hibernate 7: A[lazy]+B[lazy]
            '3 ListTeam criteria {join members.badge LEFT; order members.contract.name}': 'A[a1,a2]+C[]+A[a1,a2]+B[b1]', // Hibernate 7: A[a1,a2]+C[]+B[b1]
            '3 ListTeam criteria {join members.badge; order members.contract.name}': 'A[lazy]+C[lazy]+A[lazy]+B[lazy]', // Hibernate 7: A[a1,a2]+C[]+B[b1]
            '3 ListTeam detached join members.badge LEFT sort members.contract.name': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static list sort name fetch=[members.badge:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '5 {and {join club INNER; eq active}}': 'p1[club:fetched]+p5[club:fetched]', // Hibernate 7: p1[club:lazy]+p5[club:lazy]
            '5 {and {join club INNER; eq active}; team {fetchMode club SELECT}}': 'p1[club:lazy]+p2[club:none]+p5[club:lazy]', // Hibernate 7: p1[club:lazy]+p5[club:lazy]
            '5 {and {join club INNER; eq active}; team {fetchMode club JOIN}}': 'p1[club:fetched]+p2[club:none]+p5[club:fetched]', // Hibernate 7: p1[club:fetched]+p5[club:fetched]
            '5 {and {join club INNER; eq active}; team {select club}}': 'p1[club:fetched]+p5[club:fetched]', // Hibernate 7: ERR:MissingPropertyException/MissingPropertyException
            '5 {and {join club INNER; eq active}; team {join club}}': 'p1[club:fetched]+p5[club:fetched]',
            '5 {and {join club INNER; eq active}; team {join club LEFT}}': 'p1[club:fetched]+p5[club:fetched]',
            '5 {and {join club INNER; eq active}; team {like name}}': 'p1[club:fetched]+p5[club:fetched]', // Hibernate 7: p1[club:lazy]+p5[club:lazy]
            '5 {team {fetchMode club SELECT}; and {join club INNER; eq active}}': 'p1[club:fetched]+p5[club:fetched]', // Hibernate 7: p1[club:lazy]+p5[club:lazy]
            '5 {and {join club INNER; eq active}; fetchMode club SELECT}': 'p1[club:lazy]+p2[club:none]+p3[club:none]+p5[club:lazy]',
            '5 {and {join club INNER; eq active}; fetchMode team.club SELECT}': 'p1[club:fetched]+p5[club:fetched]', // Hibernate 7: p1[club:lazy]+p5[club:lazy]
            '5 count {and {join club INNER; eq active}; team {fetchMode club SELECT}}': '3', // Hibernate 7: 2
            '5 {team {and {join club INNER; like name}}}': 'p1[club:fetched]+p2[club:none]', // Hibernate 7: p1[club:lazy]+p2[club:none]+p4[club:lazy]+p5[club:lazy]
            '5 {team {and {join club INNER; like name}}; fetchMode club SELECT}': 'p1[club:fetched]+p2[club:none]', // Hibernate 7: p1[club:lazy]+p2[club:none]+p4[club:lazy]+p5[club:lazy]
            '5 {and {join club INNER; eq active}; team {and {join club LEFT; like name}}}': 'p1[club:fetched]+p5[club:fetched]', // Hibernate 7: p1[club:lazy]+p5[club:lazy]
            '5 {and {join club INNER; eq active}; team {or {fetchMode club SELECT; like name}}}': 'p1[club:lazy]+p2[club:none]+p5[club:lazy]', // Hibernate 7: p1[club:lazy]+p5[club:lazy]
            '5 {and {join club INNER; eq active}; team {and {join club; like name}}}': 'p1[club:fetched]+p5[club:fetched]', // Hibernate 7: p1[club:lazy]+p5[club:lazy]
            '3 nested sort members.badge.name fetch=[members.badge:LEFT]': 'C[]+A[a1,a2]+B[b1]',
            '3 nested sort members.badge.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1]',
            '3 nested List sort members.badge.name fetch=[members.badge:LEFT]': 'C[]+A[a1,a2]+B[b1]',
            '3 nested criteria {join members.badge LEFT; order members.badge.name}': 'C[]+A[a1,a2]+A[a1,a2]+B[b1]', // Hibernate 7: C[]+A[a1,a2]+B[b1]
            '5 {eq active}': 'p1[club:lazy]+p2[club:none]+p3[club:none]+p5[club:lazy]',
            '7 BagTeam static list sort name order GString desc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order String desc fetch=[members:join]': 'C[]+B[b1]+A[a1,a2]',
            '7 BagTeam static page2 sort name order GString desc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order GString desc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order String desc fetch=[members:LEFT]': 'C[]+B[b1]+A[a1,a2]',
            '7 BagTeam static page2 sort name order GString desc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order GString desc fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy]+C[lazy]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order String desc fetch=[:]': 'C[lazy]+B[lazy]+A[lazy]',
            '7 BagTeam static page2 sort name order GString desc fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam criteria list sort name order GString desc': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam finder sort name order GString desc': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam findAllWhere sort name order GString desc fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam static list sort name order GString asc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order String asc fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 BagTeam static page2 sort name order GString asc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order GString asc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order String asc fetch=[members:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '7 BagTeam static page2 sort name order GString asc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order GString asc fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy]+C[lazy]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order String asc fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '7 BagTeam static page2 sort name order GString asc fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam criteria list sort name order GString asc': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam finder sort name order GString asc': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam findAllWhere sort name order GString asc fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam static list sort name order GString DESC fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order String DESC fetch=[members:join]': 'C[]+B[b1]+A[a1,a2]',
            '7 BagTeam static page2 sort name order GString DESC fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order GString DESC fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order String DESC fetch=[members:LEFT]': 'C[]+B[b1]+A[a1,a2]',
            '7 BagTeam static page2 sort name order GString DESC fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order GString DESC fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy]+C[lazy]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order String DESC fetch=[:]': 'C[lazy]+B[lazy]+A[lazy]',
            '7 BagTeam static page2 sort name order GString DESC fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam criteria list sort name order GString DESC': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam finder sort name order GString DESC': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam findAllWhere sort name order GString DESC fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam static list sort name order GString other fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order String other fetch=[members:join]': 'ERR:IllegalArgumentException/IllegalArgumentException',
            '7 BagTeam static page2 sort name order GString other fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order GString other fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order String other fetch=[members:LEFT]': 'ERR:IllegalArgumentException/IllegalArgumentException',
            '7 BagTeam static page2 sort name order GString other fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order GString other fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy]+C[lazy]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam static list sort name order String other fetch=[:]': 'ERR:IllegalArgumentException/IllegalArgumentException',
            '7 BagTeam static page2 sort name order GString other fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 BagTeam criteria list sort name order GString other': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam finder sort name order GString other': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam findAllWhere sort name order GString other fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam static list sort GString name fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order GString desc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order String desc fetch=[members:join]': 'C[]+B[b1]+A[a1,a2]',
            '7 ListTeam static page2 sort name order GString desc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order GString desc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order String desc fetch=[members:LEFT]': 'C[]+B[b1]+A[a1,a2]',
            '7 ListTeam static page2 sort name order GString desc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order GString desc fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy]+C[lazy]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order String desc fetch=[:]': 'C[lazy]+B[lazy]+A[lazy]',
            '7 ListTeam static page2 sort name order GString desc fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam criteria list sort name order GString desc': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam finder sort name order GString desc': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam findAllWhere sort name order GString desc fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam static list sort name order GString asc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order String asc fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static page2 sort name order GString asc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order GString asc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order String asc fetch=[members:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static page2 sort name order GString asc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order GString asc fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy]+C[lazy]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order String asc fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '7 ListTeam static page2 sort name order GString asc fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam criteria list sort name order GString asc': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam finder sort name order GString asc': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam findAllWhere sort name order GString asc fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam static list sort name order GString DESC fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order String DESC fetch=[members:join]': 'C[]+B[b1]+A[a1,a2]',
            '7 ListTeam static page2 sort name order GString DESC fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order GString DESC fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order String DESC fetch=[members:LEFT]': 'C[]+B[b1]+A[a1,a2]',
            '7 ListTeam static page2 sort name order GString DESC fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order GString DESC fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy]+C[lazy]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order String DESC fetch=[:]': 'C[lazy]+B[lazy]+A[lazy]',
            '7 ListTeam static page2 sort name order GString DESC fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam criteria list sort name order GString DESC': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam finder sort name order GString DESC': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam findAllWhere sort name order GString DESC fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam static list sort name order GString other fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order String other fetch=[members:join]': 'ERR:IllegalArgumentException/IllegalArgumentException',
            '7 ListTeam static page2 sort name order GString other fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order GString other fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order String other fetch=[members:LEFT]': 'ERR:IllegalArgumentException/IllegalArgumentException',
            '7 ListTeam static page2 sort name order GString other fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order GString other fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy]+C[lazy]; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam static list sort name order String other fetch=[:]': 'ERR:IllegalArgumentException/IllegalArgumentException',
            '7 ListTeam static page2 sort name order GString other fetch=[:]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[lazy]+B[lazy] T=3; Hibernate 5 message: GStringImpl cannot be cast to String
            '7 ListTeam criteria list sort name order GString other': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam finder sort name order GString other': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam findAllWhere sort name order GString other fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam static list sort GString name fetch=[members:join]': 'ERR:ClassCastException/ClassCastException', // Hibernate 7: A[a1,a2]+B[b1]+C[]; Hibernate 5 message: GStringImpl cannot be cast to String
    ]

    private final Map<String, Closure> calls = [:]

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = { id generator: 'identity' }
        manager.registerDomainClasses(RequestedJoinSortedPageBagTeam, RequestedJoinSortedPageBagMember, RequestedJoinSortedPageBagTrophy, RequestedJoinSortedPageListTeam, RequestedJoinSortedPageListMember, RequestedJoinSortedPageListTrophy, RequestedJoinSortedPageBadge, RequestedJoinSortedPageContract,
                RequestedJoinSortedPagePlayer, RequestedJoinSortedPageSide, RequestedJoinSortedPageClub, RequestedJoinSortedPageBook, RequestedJoinSortedPageAuthor)
    }

    void setup() {
        RequestedJoinSortedPageBadge a = new RequestedJoinSortedPageBadge(name: 'a').save(failOnError: true)
        RequestedJoinSortedPageBadge b = new RequestedJoinSortedPageBadge(name: 'b').save(failOnError: true)
        RequestedJoinSortedPageBadge c = new RequestedJoinSortedPageBadge(name: 'c').save(failOnError: true)
        RequestedJoinSortedPageContract k1 = new RequestedJoinSortedPageContract(name: 'k1').save(failOnError: true)
        RequestedJoinSortedPageContract k2 = new RequestedJoinSortedPageContract(name: 'k2').save(failOnError: true)
        [RequestedJoinSortedPageBagTeam, RequestedJoinSortedPageListTeam].each { Class d ->
            d.newInstance(name: 'A').addToMembers(name: 'a1', badge: a, contract: k1).addToMembers(name: 'a2', badge: b)
                    .addToTrophies(name: 'a').addToTrophies(name: 'b').save(failOnError: true)
            d.newInstance(name: 'B').addToMembers(name: 'b1', badge: c, contract: k2).addToTrophies(name: 'c').save(failOnError: true)
            d.newInstance(name: 'C').save(failOnError: true)
        }
        RequestedJoinSortedPageClub c1 = new RequestedJoinSortedPageClub(name: 'c1').save(failOnError: true)
        RequestedJoinSortedPageSide t1 = new RequestedJoinSortedPageSide(name: 't1', club: c1).save(failOnError: true)
        RequestedJoinSortedPageSide t2 = new RequestedJoinSortedPageSide(name: 't2').save(failOnError: true)
        new RequestedJoinSortedPagePlayer(name: 'p1', active: true, club: c1, team: t1).save(failOnError: true)
        new RequestedJoinSortedPagePlayer(name: 'p2', active: true, team: t1).save(failOnError: true)
        new RequestedJoinSortedPagePlayer(name: 'p3', active: true).save(failOnError: true)
        new RequestedJoinSortedPagePlayer(name: 'p4', active: false, club: c1, team: t2).save(failOnError: true)
        new RequestedJoinSortedPagePlayer(name: 'p5', active: true, club: c1, team: t2).save(failOnError: true)
        RequestedJoinSortedPageAuthor austen = new RequestedJoinSortedPageAuthor(name: 'Austen').save(failOnError: true)
        RequestedJoinSortedPageAuthor king = new RequestedJoinSortedPageAuthor(name: 'King').save(failOnError: true)
        new RequestedJoinSortedPageAuthor(name: 'Orphan').save(failOnError: true)
        new RequestedJoinSortedPageBook(title: 'It', author: king).save(failOnError: true)
        new RequestedJoinSortedPageBook(title: 'Emma', author: austen).save(failOnError: true)
        new RequestedJoinSortedPageBook(title: 'Anonymous').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    private static String show(Object result) {
        result.collect { it == null ? 'null' : "${it.name}[${Hibernate.isInitialized(it.members) ? it.members.collect { m -> m?.name }.sort().join(',') : 'lazy'}]" }.join('+') +
                (result instanceof PagedResultList ? " T=${result.totalCount}" : '')
    }

    private static String books(Object result) {
        result.collect { it == null ? 'null' : "${it.title}[${it.author == null ? 'none' : Hibernate.isInitialized(it.author) ? it.author.name : 'lazy'}]" }.join('+')
    }

    private static String players(Object result) {
        result.collect { "${it.name}[club:${it.club == null ? 'none' : Hibernate.isInitialized(it.club) ? 'fetched' : 'lazy'}]" }.sort().join('+')
    }

    private String attempt(Closure body) {
        String result
        try {
            result = String.valueOf(body.call())
        }
        catch (Throwable e) {
            Throwable root = e
            while (root.cause != null && root.cause != root) {
                root = root.cause
            }
            result = "ERR:${e.class.simpleName}/${root.class.simpleName}"
        }
        manager.session.clear()
        result
    }

    private void record(String key, Closure body) {
        calls[key] = body
    }

    private void calls1() {
        [RequestedJoinSortedPageBagTeam, RequestedJoinSortedPageListTeam].each { Class d ->
            String n = d.simpleName - 'RequestedJoinSortedPage'
            [[members: 'join'], [members: JoinType.LEFT], [:]].each { Map f ->
                Map fa = f ? [fetch: f] : [:]
                [0, 2].each { int offset ->
                    record("1 $n static list max2 offset$offset sort trophies.name fetch=${f}") { show(d.list([max: 2, offset: offset, sort: 'trophies.name'] + fa)) }
                    record("1 $n criteria list max2 offset$offset sort trophies.name fetchArg=${f}") { show(d.createCriteria().list([max: 2, offset: offset, sort: 'trophies.name'] + fa) { }) }
                }
                record("1 $n static list sort trophies.name fetch=${f}") { show(d.list([sort: 'trophies.name'] + fa)) }
            }
            record("1 $n criteria list max2 sort trophies.name join(members)") { show(d.createCriteria().list([max: 2, sort: 'trophies.name']) { join('members') }) }
        }
    }

    private void calls2() {
        [RequestedJoinSortedPageBagTeam, RequestedJoinSortedPageListTeam].each { Class d ->
            String n = d.simpleName - 'RequestedJoinSortedPage'
            [[members: JoinType.LEFT], [members: JoinType.INNER], [members: 'join'], [:]].each { Map f ->
                Map fa = f ? [fetch: f] : [:]
                [0, 1, 2].each { int offset ->
                    record("2 $n static list max1 offset$offset sort members.badge.name fetch=${f}") { show(d.list([max: 1, offset: offset, sort: 'members.badge.name'] + fa)) }
                    record("2 $n criteria list max1 offset$offset sort members.badge.name fetchArg=${f}") { show(d.createCriteria().list([max: 1, offset: offset, sort: 'members.badge.name'] + fa) { }) }
                    record("2 $n static list max1 offset$offset sort members.name fetch=${f}") { show(d.list([max: 1, offset: offset, sort: 'members.name'] + fa)) }
                }
                record("2 $n static list sort members.badge.name fetch=${f}") { show(d.list([sort: 'members.badge.name'] + fa)) }
            }
            [0, 1, 2].each { int offset ->
                record("2 $n criteria list max1 offset$offset {join members LEFT; order members.badge.name}") { show(d.createCriteria().list(max: 1, offset: offset) { join('members', JoinType.LEFT); order('members.badge.name') }) }
            }
            record("2 $n criteria count {join members LEFT; order members.badge.name}") { d.createCriteria().count { join('members', JoinType.LEFT); order('members.badge.name') } }
        }
    }

    private void calls3() {
        [RequestedJoinSortedPageBagTeam, RequestedJoinSortedPageListTeam].each { Class d ->
            String n = d.simpleName - 'RequestedJoinSortedPage'
            [['members.badge': JoinType.LEFT], ['members.badge': JoinType.INNER], ['members.badge': 'join'], [members: JoinType.LEFT, 'members.badge': JoinType.LEFT], [members: JoinType.LEFT], [:]].each { Map f ->
                Map fa = f ? [fetch: f] : [:]
                record("3 $n static list sort members.contract.name fetch=${f}") { show(d.list([sort: 'members.contract.name'] + fa)) }
                record("3 $n static page10 sort members.contract.name fetch=${f}") { show(d.list([max: 10, sort: 'members.contract.name'] + fa)) }
                record("3 $n criteria list sort members.contract.name fetchArg=${f}") { show(d.createCriteria().list([sort: 'members.contract.name'] + fa) { }) }
                record("3 $n finder sort members.contract.name fetch=${f}") { show(d.findAllByNameLike('%', [sort: 'members.contract.name'] + fa)) }
            }
            record("3 $n criteria {join members.badge LEFT; order members.contract.name}") { show(d.createCriteria().list { join('members.badge', JoinType.LEFT); order('members.contract.name') }) }
            record("3 $n criteria {join members.badge; order members.contract.name}") { show(d.createCriteria().list { join('members.badge'); order('members.contract.name') }) }
            record("3 $n detached join members.badge LEFT sort members.contract.name") { show(new DetachedCriteria(d).join('members.badge', JoinType.LEFT).sort('members.contract.name').list()) }
            record("3 $n static list sort name fetch=[members.badge:LEFT]") { show(d.list(sort: 'name', fetch: ['members.badge': JoinType.LEFT])) }
        }
    }

    private void calls5() {
        record('5 {and {join club INNER; eq active}}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { and { join('club', JoinType.INNER); eq('active', true) } }) }
        record('5 {and {join club INNER; eq active}; team {fetchMode club SELECT}}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { and { join('club', JoinType.INNER); eq('active', true) }; team { fetchMode('club', FetchMode.SELECT) } }) }
        record('5 {and {join club INNER; eq active}; team {fetchMode club JOIN}}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { and { join('club', JoinType.INNER); eq('active', true) }; team { fetchMode('club', FetchMode.JOIN) } }) }
        record('5 {and {join club INNER; eq active}; team {select club}}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { and { join('club', JoinType.INNER); eq('active', true) }; team { select('club') } }) }
        record('5 {and {join club INNER; eq active}; team {join club}}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { and { join('club', JoinType.INNER); eq('active', true) }; team { join('club') } }) }
        record('5 {and {join club INNER; eq active}; team {join club LEFT}}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { and { join('club', JoinType.INNER); eq('active', true) }; team { join('club', JoinType.LEFT) } }) }
        record('5 {and {join club INNER; eq active}; team {like name}}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { and { join('club', JoinType.INNER); eq('active', true) }; team { like('name', '%') } }) }
        record('5 {team {fetchMode club SELECT}; and {join club INNER; eq active}}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { team { fetchMode('club', FetchMode.SELECT) }; and { join('club', JoinType.INNER); eq('active', true) } }) }
        record('5 {and {join club INNER; eq active}; fetchMode club SELECT}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { and { join('club', JoinType.INNER); eq('active', true) }; fetchMode('club', FetchMode.SELECT) }) }
        record('5 {and {join club INNER; eq active}; fetchMode team.club SELECT}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { and { join('club', JoinType.INNER); eq('active', true) }; fetchMode('team.club', FetchMode.SELECT) }) }
        record('5 count {and {join club INNER; eq active}; team {fetchMode club SELECT}}') { RequestedJoinSortedPagePlayer.createCriteria().count { and { join('club', JoinType.INNER); eq('active', true) }; team { fetchMode('club', FetchMode.SELECT) } } }
        record('5 {team {and {join club INNER; like name}}}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { team { and { join('club', JoinType.INNER); like('name', '%') } } }) }
        record('5 {team {and {join club INNER; like name}}; fetchMode club SELECT}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { team { and { join('club', JoinType.INNER); like('name', '%') } }; fetchMode('club', FetchMode.SELECT) }) }
        record('5 {and {join club INNER; eq active}; team {and {join club LEFT; like name}}}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { and { join('club', JoinType.INNER); eq('active', true) }; team { and { join('club', JoinType.LEFT); like('name', '%') } } }) }
        record('5 {and {join club INNER; eq active}; team {or {fetchMode club SELECT; like name}}}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { and { join('club', JoinType.INNER); eq('active', true) }; team { or { fetchMode('club', FetchMode.SELECT); like('name', '%') } } }) }
        record('5 {and {join club INNER; eq active}; team {and {join club; like name}}}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { and { join('club', JoinType.INNER); eq('active', true) }; team { and { join('club'); like('name', '%') } } }) }
        record('3 nested sort members.badge.name fetch=[members.badge:LEFT]') { show(RequestedJoinSortedPageBagTeam.list(sort: 'members.badge.name', fetch: ['members.badge': JoinType.LEFT])) }
        record('3 nested sort members.badge.name fetch=[members.badge:INNER]') { show(RequestedJoinSortedPageBagTeam.list(sort: 'members.badge.name', fetch: ['members.badge': JoinType.INNER])) }
        record('3 nested List sort members.badge.name fetch=[members.badge:LEFT]') { show(RequestedJoinSortedPageListTeam.list(sort: 'members.badge.name', fetch: ['members.badge': JoinType.LEFT])) }
        record('3 nested criteria {join members.badge LEFT; order members.badge.name}') { show(RequestedJoinSortedPageBagTeam.createCriteria().list { join('members.badge', JoinType.LEFT); order('members.badge.name') }) }
        record('5 {eq active}') { players(RequestedJoinSortedPagePlayer.createCriteria().list { eq('active', true) }) }
    }

    private void calls7() {
        [RequestedJoinSortedPageBagTeam, RequestedJoinSortedPageListTeam].each { Class d ->
            String n = d.simpleName - 'RequestedJoinSortedPage'
            ['desc', 'asc', 'DESC', 'other'].each { String direction ->
                [[members: 'join'], [members: JoinType.LEFT], [:]].each { Map f ->
                    Map fa = f ? [fetch: f] : [:]
                    record("7 $n static list sort name order GString $direction fetch=${f}") { show(d.list([sort: 'name', order: "${direction}"] + fa)) }
                    record("7 $n static list sort name order String $direction fetch=${f}") { show(d.list([sort: 'name', order: direction] + fa)) }
                    record("7 $n static page2 sort name order GString $direction fetch=${f}") { show(d.list([max: 2, sort: 'name', order: "${direction}"] + fa)) }
                }
                record("7 $n criteria list sort name order GString $direction") { show(d.createCriteria().list([sort: 'name', order: "${direction}"]) { }) }
                record("7 $n finder sort name order GString $direction") { show(d.findAllByNameLike('%', [sort: 'name', order: "${direction}"])) }
                record("7 $n findAllWhere sort name order GString $direction fetch LEFT") { show(d.findAllWhere([name: 'A'], [sort: 'name', order: "${direction}", fetch: [members: JoinType.LEFT]])) }
            }
            record("7 $n static list sort GString name fetch=[members:join]") { String p = 'name'; show(d.list(sort: "${p}", fetch: [members: 'join'])) }
        }
    }

    private static List<String> keysOf(String prefix) {
        EXPECTED.keySet().findAll { String key -> key.startsWith(prefix) }.toList()
    }

    void 'every measured call is a row'() {
        when:
        calls1()
        calls2()
        calls3()
        calls5()
        calls7()

        then:
        calls.keySet() == EXPECTED.keySet()
        calls.size() == 295
    }

    void 'a page that fetches the members and sorts by the trophies: #key'() {
        given:
        calls1()

        expect: 'a page, with max or offset, that fetches the members with the join fetch mode fills them from the rows of the page only'
        EXPECTED[key] instanceof Pattern ? attempt(calls[key]) ==~ EXPECTED[key] : attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('1 ')
    }

    /**
     * The static {@code list} of the review, without an offset: team A has two trophies, team B one and team C none.
     * The sort joins the trophies with a left join, which keeps team C, so the first page of two rows of the sort by
     * the names of the trophies holds team C and team A, with both of its members, and the total counts the four rows,
     * as the rows of the same list with {@code offset: 0} above. Hibernate 7 joins a collection that a sort goes
     * through with an inner join, which leaves team C out, as the comments of the rows say.
     *
     * <p>A join type for a path that names something else than associations, as {@code members.bogus} or
     * {@code members.name}, fetches nothing, and the list is the list without it.
     */
    void 'the static list #arguments of the teams with the members as a bag reads #expected'() {
        expect:
        attempt { show(RequestedJoinSortedPageBagTeam.list(arguments)) } == expected

        where:
        arguments                                                           || expected
        [max: 2, sort: 'trophies.name', fetch: [members: JoinType.LEFT]]   || 'C[]+A[a1,a2] T=4' // Hibernate 7: A[a1,a2] T=3
        [max: 2, sort: 'trophies.name', fetch: [members: 'join']]          || 'C[]+A[a1,a2] T=4' // Hibernate 7: A[a1,a2] T=3
        [max: 2, sort: 'trophies.name', fetch: ['members.bogus': JoinType.LEFT]]            || 'C[lazy]+A[lazy] T=4' // Hibernate 7: A[lazy]+A[lazy] T=3
        [max: 2, offset: 2, sort: 'trophies.name', fetch: ['members.bogus': JoinType.LEFT]] || 'A[lazy]+B[lazy] T=4' // Hibernate 7: B[lazy] T=3
        [sort: 'trophies.name', fetch: ['members.bogus': JoinType.LEFT]]                    || 'C[lazy]+A[lazy]+A[lazy]+B[lazy]' // Hibernate 7: A[lazy]+A[lazy]+B[lazy]
        [max: 2, sort: 'trophies.name', fetch: ['members.name': JoinType.LEFT]]             || 'C[lazy]+A[lazy] T=4' // Hibernate 7: A[lazy]+A[lazy] T=3
        [max: 2, offset: 2, sort: 'trophies.name', fetch: ['members.name': JoinType.LEFT]]  || 'A[lazy]+B[lazy] T=4' // Hibernate 7: B[lazy] T=3
        [sort: 'trophies.name', fetch: ['members.name': JoinType.LEFT]]                     || 'C[lazy]+A[lazy]+A[lazy]+B[lazy]' // Hibernate 7: A[lazy]+A[lazy]+B[lazy]
        [max: 2, sort: 'trophies.name']                                                     || 'C[lazy]+A[lazy] T=4' // Hibernate 7: A[lazy]+A[lazy] T=3
        [max: 2, offset: 2, sort: 'trophies.name']                                          || 'A[lazy]+B[lazy] T=4' // Hibernate 7: B[lazy] T=3
        [sort: 'trophies.name']                                                             || 'C[lazy]+A[lazy]+A[lazy]+B[lazy]' // Hibernate 7: A[lazy]+A[lazy]+B[lazy]
        [max: 2, sort: 'members.name', fetch: ['members.bogus': JoinType.LEFT]]             || 'C[lazy]+A[lazy] T=4' // Hibernate 7: A[lazy]+A[lazy] T=3
        [max: 2, offset: 2, sort: 'members.name', fetch: ['members.bogus': JoinType.LEFT]]  || 'A[lazy]+B[lazy] T=4' // Hibernate 7: B[lazy] T=3
        [sort: 'members.name', fetch: ['members.bogus': JoinType.LEFT]]                     || 'C[lazy]+A[lazy]+A[lazy]+B[lazy]' // Hibernate 7: A[lazy]+A[lazy]+B[lazy]
        [max: 2, sort: 'members.name']                                                      || 'C[lazy]+A[lazy] T=4' // Hibernate 7: A[lazy]+A[lazy] T=3
        [max: 2, offset: 2, sort: 'members.name']                                           || 'A[lazy]+B[lazy] T=4' // Hibernate 7: B[lazy] T=3
        [sort: 'members.name']                                                              || 'C[lazy]+A[lazy]+A[lazy]+B[lazy]' // Hibernate 7: A[lazy]+A[lazy]+B[lazy]
    }

    /**
     * A join type for {@code author.name}, a property of the author and no association, next to a sort by the name of
     * the author. The book It has the author King, Emma the author Austen, and Anonymous none; the author Orphan has no
     * book. A detached criteria, a where query and a criteria query list the books of the list without the join type,
     * for each join type: an association that only the sort joins is joined with a left join, which keeps Anonymous,
     * and a join type for a property of the author changes nothing. The rows of {@code join('author', ...)} join the
     * association itself, which the sort uses: a left join keeps Anonymous, an inner join leaves it out, and a right
     * join lists {@code null} for Orphan. The join of the sort loads the author in every row.
     */
    void 'the books of #call read #expected'() {
        expect:
        attempt { books(query.call()) } == expected

        where:
        call                                                                          | query                                                                                                                  || expected
        'new DetachedCriteria(Book).join(author.name, LEFT).sort(author.name)'        | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.name', JoinType.LEFT).sort('author.name').list() }    || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { }.join(author.name, LEFT).sort(author.name)'                    | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.name', JoinType.LEFT).sort('author.name').list() }  || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(author.name, LEFT); order(author.name) }'  | { RequestedJoinSortedPageBook.createCriteria().list { join('author.name', JoinType.LEFT); order('author.name') } }     || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).join(author.name, INNER).sort(author.name)'       | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.name', JoinType.INNER).sort('author.name').list() }   || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { }.join(author.name, INNER).sort(author.name)'                   | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.name', JoinType.INNER).sort('author.name').list() } || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(author.name, INNER); order(author.name) }' | { RequestedJoinSortedPageBook.createCriteria().list { join('author.name', JoinType.INNER); order('author.name') } }    || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).join(author.name, RIGHT).sort(author.name)'       | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.name', JoinType.RIGHT).sort('author.name').list() }   || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { }.join(author.name, RIGHT).sort(author.name)'                   | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.name', JoinType.RIGHT).sort('author.name').list() } || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(author.name, RIGHT); order(author.name) }' | { RequestedJoinSortedPageBook.createCriteria().list { join('author.name', JoinType.RIGHT); order('author.name') } }    || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).sort(author.name)'                                | { new DetachedCriteria(RequestedJoinSortedPageBook).sort('author.name').list() }                                       || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { }.sort(author.name)'                                            | { RequestedJoinSortedPageBook.where { title ==~ '%' }.sort('author.name').list() }                                     || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { order(author.name) }'                           | { RequestedJoinSortedPageBook.createCriteria().list { order('author.name') } }                                         || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).join(author, LEFT).sort(author.name)'             | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author', JoinType.LEFT).sort('author.name').list() }         || 'Anonymous[none]+Emma[Austen]+It[King]'
        'new DetachedCriteria(Book).join(author, INNER).sort(author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author', JoinType.INNER).sort('author.name').list() }        || 'Emma[Austen]+It[King]'
        'new DetachedCriteria(Book).join(author, RIGHT).sort(author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author', JoinType.RIGHT).sort('author.name').list() }        || 'Emma[Austen]+It[King]+null'
    }

    /**
     * A join type for {@code author.name} in the {@code fetch} argument of a list, next to a sort by the name of the
     * author, with the books and the authors of the feature above. A detached criteria, a where query, a dynamic
     * finder, {@code findAllWhere} and the {@code list} of a criteria query list the books of the list without the join
     * type, for each join type: an association that only the sort joins is joined with a left join, which keeps
     * Anonymous, and a right join adds no row for Orphan. The criterion of {@code findAllWhere([author: null])} keeps
     * Anonymous alone, so the list holds Anonymous, and it would show a join type that decided the join of the sort: an
     * inner join would list nothing, and a right join {@code null} for the row of Orphan, whose book columns are empty
     * and so match the criterion, in place of Anonymous. The join of the sort loads the author in every row.
     */
    void 'the books of the list #call read #expected'() {
        expect:
        attempt { books(query.call()) } == expected

        where:
        call                                                                                  | query                                                                                                                       || expected
        'new DetachedCriteria(Book).list(fetch: [author.name: LEFT], sort: author.name)'      | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.name': JoinType.LEFT], sort: 'author.name') }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { }.list(fetch: [author.name: LEFT], sort: author.name)'                  | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.name': JoinType.LEFT], sort: 'author.name') }    || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [author.name: LEFT], sort: author.name])'         | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.name': JoinType.LEFT], sort: 'author.name']) }       || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [author.name: LEFT], sort: author.name])'  | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.name': JoinType.LEFT], sort: 'author.name']) }  || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author.name: LEFT], sort: author.name) { }'       | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.name': JoinType.LEFT], sort: 'author.name') { } }       || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).list(fetch: [author.name: INNER], sort: author.name)'     | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.name': JoinType.INNER], sort: 'author.name') }     || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { }.list(fetch: [author.name: INNER], sort: author.name)'                 | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.name': JoinType.INNER], sort: 'author.name') }   || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [author.name: INNER], sort: author.name])'        | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.name': JoinType.INNER], sort: 'author.name']) }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [author.name: INNER], sort: author.name])' | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.name': JoinType.INNER], sort: 'author.name']) } || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author.name: INNER], sort: author.name) { }'      | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.name': JoinType.INNER], sort: 'author.name') { } }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).list(fetch: [author.name: RIGHT], sort: author.name)'     | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.name': JoinType.RIGHT], sort: 'author.name') }     || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { }.list(fetch: [author.name: RIGHT], sort: author.name)'                 | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.name': JoinType.RIGHT], sort: 'author.name') }   || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [author.name: RIGHT], sort: author.name])'        | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.name': JoinType.RIGHT], sort: 'author.name']) }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [author.name: RIGHT], sort: author.name])' | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.name': JoinType.RIGHT], sort: 'author.name']) } || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author.name: RIGHT], sort: author.name) { }'      | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.name': JoinType.RIGHT], sort: 'author.name') { } }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).list(sort: author.name)'                                  | { new DetachedCriteria(RequestedJoinSortedPageBook).list(sort: 'author.name') }                                             || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { }.list(sort: author.name)'                                              | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(sort: 'author.name') }                                           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [sort: author.name])'                                     | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [sort: 'author.name']) }                                              || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [sort: author.name])'                              | { RequestedJoinSortedPageBook.findAllWhere([author: null], [sort: 'author.name']) }                                         || 'Anonymous[none]'
        'Book.createCriteria().list(sort: author.name) { }'                                   | { RequestedJoinSortedPageBook.createCriteria().list(sort: 'author.name') { } }                                              || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
    }

    /**
     * A join type for a path with an empty name, {@code author.}, {@code .author} or {@code author..name}, next to a
     * sort by the name of the author, with the books and the authors of the features above, in a detached criteria, a
     * where query with and without a criterion and a criteria query, next to the same calls with
     * {@code join('author', ...)} and without a join type that those features do not have. For {@code author.}, the
     * detached criteria and the where queries keep Anonymous for each join type: they join the author for such a path,
     * look the join type up under the name of the author, which has none, and so join the author with a left join,
     * which the sort uses. The criteria query joins the author with the join type: a left join keeps Anonymous, an inner
     * join leaves it out, and a right join lists {@code null} for Orphan. {@code .author} and {@code author..name} name
     * no association, so each form lists the books of the sort alone for each join type, which joins the author with a
     * left join and so keeps Anonymous. {@code join('author', ...)} joins and fetches the author itself. The join of the
     * sort loads the author in every row. Hibernate 7 joins the author with the join type for {@code author.} in the
     * detached criteria and the where queries as well, as on 8.0.x, so an inner join leaves Anonymous out there and a
     * right join lists {@code null} for Orphan, except in the where query with a criterion on the title.
     */
    void 'the books of the join #call read #expected'() {
        expect:
        attempt { books(query.call()) } == expected

        where:
        call                                                                           | query                                                                                                                   || expected
        'new DetachedCriteria(Book).join(author., LEFT).sort(author.name)'             | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.', JoinType.LEFT).sort('author.name').list() }         || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.join(author., LEFT).sort(author.name)'             | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.', JoinType.LEFT).sort('author.name').list() }       || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where {}.join(author., LEFT).sort(author.name)'                          | { RequestedJoinSortedPageBook.where {}.join('author.', JoinType.LEFT).sort('author.name').list() }                      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(author., LEFT); order(author.name) }'       | { RequestedJoinSortedPageBook.createCriteria().list { join('author.', JoinType.LEFT); order('author.name') } }          || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).join(author., INNER).sort(author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.', JoinType.INNER).sort('author.name').list() }        || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.join(author., INNER).sort(author.name)'            | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.', JoinType.INNER).sort('author.name').list() }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]
        'Book.where {}.join(author., INNER).sort(author.name)'                         | { RequestedJoinSortedPageBook.where {}.join('author.', JoinType.INNER).sort('author.name').list() }                     || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(author., INNER); order(author.name) }'      | { RequestedJoinSortedPageBook.createCriteria().list { join('author.', JoinType.INNER); order('author.name') } }         || 'Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).join(author., RIGHT).sort(author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.', JoinType.RIGHT).sort('author.name').list() }        || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]+null
        'Book.where { title ==~ % }.join(author., RIGHT).sort(author.name)'            | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.', JoinType.RIGHT).sort('author.name').list() }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]
        'Book.where {}.join(author., RIGHT).sort(author.name)'                         | { RequestedJoinSortedPageBook.where {}.join('author.', JoinType.RIGHT).sort('author.name').list() }                     || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]+null
        'Book.createCriteria().list { join(author., RIGHT); order(author.name) }'      | { RequestedJoinSortedPageBook.createCriteria().list { join('author.', JoinType.RIGHT); order('author.name') } }         || 'Emma[Austen]+It[King]+null' // Hibernate 7: Emma[lazy]+It[lazy]+null
        'new DetachedCriteria(Book).join(.author, LEFT).sort(author.name)'             | { new DetachedCriteria(RequestedJoinSortedPageBook).join('.author', JoinType.LEFT).sort('author.name').list() }         || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.join(.author, LEFT).sort(author.name)'             | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('.author', JoinType.LEFT).sort('author.name').list() }       || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where {}.join(.author, LEFT).sort(author.name)'                          | { RequestedJoinSortedPageBook.where {}.join('.author', JoinType.LEFT).sort('author.name').list() }                      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(.author, LEFT); order(author.name) }'       | { RequestedJoinSortedPageBook.createCriteria().list { join('.author', JoinType.LEFT); order('author.name') } }          || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).join(.author, INNER).sort(author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).join('.author', JoinType.INNER).sort('author.name').list() }        || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.join(.author, INNER).sort(author.name)'            | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('.author', JoinType.INNER).sort('author.name').list() }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where {}.join(.author, INNER).sort(author.name)'                         | { RequestedJoinSortedPageBook.where {}.join('.author', JoinType.INNER).sort('author.name').list() }                     || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(.author, INNER); order(author.name) }'      | { RequestedJoinSortedPageBook.createCriteria().list { join('.author', JoinType.INNER); order('author.name') } }         || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).join(.author, RIGHT).sort(author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).join('.author', JoinType.RIGHT).sort('author.name').list() }        || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.join(.author, RIGHT).sort(author.name)'            | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('.author', JoinType.RIGHT).sort('author.name').list() }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where {}.join(.author, RIGHT).sort(author.name)'                         | { RequestedJoinSortedPageBook.where {}.join('.author', JoinType.RIGHT).sort('author.name').list() }                     || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(.author, RIGHT); order(author.name) }'      | { RequestedJoinSortedPageBook.createCriteria().list { join('.author', JoinType.RIGHT); order('author.name') } }         || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).join(author..name, LEFT).sort(author.name)'        | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author..name', JoinType.LEFT).sort('author.name').list() }    || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.join(author..name, LEFT).sort(author.name)'        | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author..name', JoinType.LEFT).sort('author.name').list() }  || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where {}.join(author..name, LEFT).sort(author.name)'                     | { RequestedJoinSortedPageBook.where {}.join('author..name', JoinType.LEFT).sort('author.name').list() }                 || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(author..name, LEFT); order(author.name) }'  | { RequestedJoinSortedPageBook.createCriteria().list { join('author..name', JoinType.LEFT); order('author.name') } }     || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).join(author..name, INNER).sort(author.name)'       | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author..name', JoinType.INNER).sort('author.name').list() }   || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.join(author..name, INNER).sort(author.name)'       | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author..name', JoinType.INNER).sort('author.name').list() } || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where {}.join(author..name, INNER).sort(author.name)'                    | { RequestedJoinSortedPageBook.where {}.join('author..name', JoinType.INNER).sort('author.name').list() }                || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(author..name, INNER); order(author.name) }' | { RequestedJoinSortedPageBook.createCriteria().list { join('author..name', JoinType.INNER); order('author.name') } }    || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).join(author..name, RIGHT).sort(author.name)'       | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author..name', JoinType.RIGHT).sort('author.name').list() }   || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.join(author..name, RIGHT).sort(author.name)'       | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author..name', JoinType.RIGHT).sort('author.name').list() } || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where {}.join(author..name, RIGHT).sort(author.name)'                    | { RequestedJoinSortedPageBook.where {}.join('author..name', JoinType.RIGHT).sort('author.name').list() }                || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(author..name, RIGHT); order(author.name) }' | { RequestedJoinSortedPageBook.createCriteria().list { join('author..name', JoinType.RIGHT); order('author.name') } }    || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.join(author, LEFT).sort(author.name)'              | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author', JoinType.LEFT).sort('author.name').list() }        || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.where {}.join(author, LEFT).sort(author.name)'                           | { RequestedJoinSortedPageBook.where {}.join('author', JoinType.LEFT).sort('author.name').list() }                       || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.createCriteria().list { join(author, LEFT); order(author.name) }'        | { RequestedJoinSortedPageBook.createCriteria().list { join('author', JoinType.LEFT); order('author.name') } }           || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.where { title ==~ % }.join(author, INNER).sort(author.name)'             | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author', JoinType.INNER).sort('author.name').list() }       || 'Emma[Austen]+It[King]'
        'Book.where {}.join(author, INNER).sort(author.name)'                          | { RequestedJoinSortedPageBook.where {}.join('author', JoinType.INNER).sort('author.name').list() }                      || 'Emma[Austen]+It[King]'
        'Book.createCriteria().list { join(author, INNER); order(author.name) }'       | { RequestedJoinSortedPageBook.createCriteria().list { join('author', JoinType.INNER); order('author.name') } }          || 'Emma[Austen]+It[King]'
        'Book.where { title ==~ % }.join(author, RIGHT).sort(author.name)'             | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author', JoinType.RIGHT).sort('author.name').list() }       || 'Emma[Austen]+It[King]'
        'Book.where {}.join(author, RIGHT).sort(author.name)'                          | { RequestedJoinSortedPageBook.where {}.join('author', JoinType.RIGHT).sort('author.name').list() }                      || 'Emma[Austen]+It[King]+null'
        'Book.createCriteria().list { join(author, RIGHT); order(author.name) }'       | { RequestedJoinSortedPageBook.createCriteria().list { join('author', JoinType.RIGHT); order('author.name') } }          || 'Emma[Austen]+It[King]+null'
        'Book.where {}.sort(author.name)'                                              | { RequestedJoinSortedPageBook.where {}.sort('author.name').list() }                                                     || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
    }

    /**
     * A join type for a path with an empty name in the {@code fetch} argument of a list, next to a sort by the name of
     * the author, with the books and the authors of the features above, next to the same lists with {@code author} and
     * without a join type that those features do not have. For {@code author.}, a detached criteria, a where query and a
     * dynamic finder keep Anonymous for each join type, as they join the author with a left join there, see the feature
     * above. {@code findAllWhere}, the {@code list} of a criteria query and the static {@code list} join the author with
     * the join type: {@code findAllWhere([author: null])} lists Anonymous for a left join, nothing for an inner join and
     * {@code null} for the row of Orphan, whose book columns are empty, for a right join, the list of a criteria query
     * keeps Anonymous for a left join, leaves it out for an inner join and lists {@code null} for Orphan for a right
     * join, and the static {@code list} keeps Anonymous for a left join and lists Emma and It for an inner and a right
     * join. {@code findWhere} returns the first book of the same query: Anonymous for {@code [author: null]} and a left
     * join, {@code null} for an inner and a right join, Emma with its author for {@code [title: 'Emma']} and an inner
     * join, and {@code null} for {@code [title: 'Anonymous']} and an inner or a right join; Hibernate 7 leaves the
     * author of Emma to be read. {@code .author} and {@code author..name} name no association: each form lists the
     * books of the list without the join type, whose sort joins the author with a left join and so keeps Anonymous.
     * With {@code author}, a right join lists {@code null} for Orphan in the detached criteria and the list of a
     * criteria query, and for the row of Orphan in {@code findAllWhere}, and the static {@code list} lists Emma and It.
     * The join of the sort loads the author in every row. Hibernate 7 joins the author with the join type for
     * {@code author.} in the detached criteria, the where query and the dynamic finder as well, as on 8.0.x, so an inner
     * join leaves Anonymous out there and a right join lists {@code null} for Orphan in the detached criteria.
     */
    void 'the books of the fetch argument #call read #expected'() {
        expect:
        attempt { books(query.call()) } == expected

        where:
        call                                                                                   | query                                                                                                                        || expected
        'new DetachedCriteria(Book).list(fetch: [author.: LEFT], sort: author.name)'           | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.': JoinType.LEFT], sort: 'author.name') }           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.list(fetch: [author.: LEFT], sort: author.name)'           | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.': JoinType.LEFT], sort: 'author.name') }         || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [author.: LEFT], sort: author.name])'              | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.': JoinType.LEFT], sort: 'author.name']) }            || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [author.: LEFT], sort: author.name])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.': JoinType.LEFT], sort: 'author.name']) }       || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author.: LEFT], sort: author.name) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.': JoinType.LEFT], sort: 'author.name') { } }            || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.list(fetch: [author.: LEFT], sort: author.name)'                                 | { RequestedJoinSortedPageBook.list(fetch: ['author.': JoinType.LEFT], sort: 'author.name') }                                 || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).list(fetch: [author.: INNER], sort: author.name)'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.': JoinType.INNER], sort: 'author.name') }          || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.list(fetch: [author.: INNER], sort: author.name)'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.': JoinType.INNER], sort: 'author.name') }        || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [author.: INNER], sort: author.name])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.': JoinType.INNER], sort: 'author.name']) }           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [author.: INNER], sort: author.name])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.': JoinType.INNER], sort: 'author.name']) }      || ''
        'Book.createCriteria().list(fetch: [author.: INNER], sort: author.name) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.': JoinType.INNER], sort: 'author.name') { } }           || 'Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]
        'Book.list(fetch: [author.: INNER], sort: author.name)'                                | { RequestedJoinSortedPageBook.list(fetch: ['author.': JoinType.INNER], sort: 'author.name') }                                || 'Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).list(fetch: [author.: RIGHT], sort: author.name)'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.': JoinType.RIGHT], sort: 'author.name') }          || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]+null
        'Book.where { title ==~ % }.list(fetch: [author.: RIGHT], sort: author.name)'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.': JoinType.RIGHT], sort: 'author.name') }        || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [author.: RIGHT], sort: author.name])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.': JoinType.RIGHT], sort: 'author.name']) }           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [author.: RIGHT], sort: author.name])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.': JoinType.RIGHT], sort: 'author.name']) }      || 'null'
        'Book.createCriteria().list(fetch: [author.: RIGHT], sort: author.name) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.': JoinType.RIGHT], sort: 'author.name') { } }           || 'Emma[Austen]+It[King]+null' // Hibernate 7: Emma[lazy]+It[lazy]+null
        'Book.list(fetch: [author.: RIGHT], sort: author.name)'                                | { RequestedJoinSortedPageBook.list(fetch: ['author.': JoinType.RIGHT], sort: 'author.name') }                                || 'Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findWhere([author: null], [fetch: [author.: LEFT], sort: author.name])' | { [RequestedJoinSortedPageBook.findWhere([author: null], [fetch: ['author.': JoinType.LEFT], sort: 'author.name'])] } || 'Anonymous[none]'
        'Book.findWhere([author: null], [fetch: [author.: INNER], sort: author.name])' | { [RequestedJoinSortedPageBook.findWhere([author: null], [fetch: ['author.': JoinType.INNER], sort: 'author.name'])] } || 'null'
        'Book.findWhere([author: null], [fetch: [author.: RIGHT], sort: author.name])' | { [RequestedJoinSortedPageBook.findWhere([author: null], [fetch: ['author.': JoinType.RIGHT], sort: 'author.name'])] } || 'null'
        'Book.findWhere([title: Emma], [fetch: [author.: INNER], sort: author.name])' | { [RequestedJoinSortedPageBook.findWhere([title: 'Emma'], [fetch: ['author.': JoinType.INNER], sort: 'author.name'])] } || 'Emma[Austen]' // Hibernate 7: Emma[lazy]
        'Book.findWhere([title: Anonymous], [fetch: [author.: INNER], sort: author.name])' | { [RequestedJoinSortedPageBook.findWhere([title: 'Anonymous'], [fetch: ['author.': JoinType.INNER], sort: 'author.name'])] } || 'null'
        'Book.findWhere([title: Anonymous], [fetch: [author.: RIGHT], sort: author.name])' | { [RequestedJoinSortedPageBook.findWhere([title: 'Anonymous'], [fetch: ['author.': JoinType.RIGHT], sort: 'author.name'])] } || 'null'
        'new DetachedCriteria(Book).list(fetch: [.author: LEFT], sort: author.name)'           | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['.author': JoinType.LEFT], sort: 'author.name') }           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.list(fetch: [.author: LEFT], sort: author.name)'           | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['.author': JoinType.LEFT], sort: 'author.name') }         || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [.author: LEFT], sort: author.name])'              | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['.author': JoinType.LEFT], sort: 'author.name']) }            || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [.author: LEFT], sort: author.name])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['.author': JoinType.LEFT], sort: 'author.name']) }       || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [.author: LEFT], sort: author.name) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['.author': JoinType.LEFT], sort: 'author.name') { } }            || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.list(fetch: [.author: LEFT], sort: author.name)'                                 | { RequestedJoinSortedPageBook.list(fetch: ['.author': JoinType.LEFT], sort: 'author.name') }                                 || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [.author: INNER], sort: author.name)'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['.author': JoinType.INNER], sort: 'author.name') }          || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.list(fetch: [.author: INNER], sort: author.name)'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['.author': JoinType.INNER], sort: 'author.name') }        || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [.author: INNER], sort: author.name])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['.author': JoinType.INNER], sort: 'author.name']) }           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [.author: INNER], sort: author.name])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['.author': JoinType.INNER], sort: 'author.name']) }      || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [.author: INNER], sort: author.name) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['.author': JoinType.INNER], sort: 'author.name') { } }           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.list(fetch: [.author: INNER], sort: author.name)'                                | { RequestedJoinSortedPageBook.list(fetch: ['.author': JoinType.INNER], sort: 'author.name') }                                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [.author: RIGHT], sort: author.name)'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['.author': JoinType.RIGHT], sort: 'author.name') }          || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.list(fetch: [.author: RIGHT], sort: author.name)'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['.author': JoinType.RIGHT], sort: 'author.name') }        || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [.author: RIGHT], sort: author.name])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['.author': JoinType.RIGHT], sort: 'author.name']) }           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [.author: RIGHT], sort: author.name])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['.author': JoinType.RIGHT], sort: 'author.name']) }      || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [.author: RIGHT], sort: author.name) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['.author': JoinType.RIGHT], sort: 'author.name') { } }           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.list(fetch: [.author: RIGHT], sort: author.name)'                                | { RequestedJoinSortedPageBook.list(fetch: ['.author': JoinType.RIGHT], sort: 'author.name') }                                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author..name: LEFT], sort: author.name)'      | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author..name': JoinType.LEFT], sort: 'author.name') }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.list(fetch: [author..name: LEFT], sort: author.name)'      | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author..name': JoinType.LEFT], sort: 'author.name') }    || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [author..name: LEFT], sort: author.name])'         | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author..name': JoinType.LEFT], sort: 'author.name']) }       || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [author..name: LEFT], sort: author.name])'  | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author..name': JoinType.LEFT], sort: 'author.name']) }  || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author..name: LEFT], sort: author.name) { }'       | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author..name': JoinType.LEFT], sort: 'author.name') { } }       || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.list(fetch: [author..name: LEFT], sort: author.name)'                            | { RequestedJoinSortedPageBook.list(fetch: ['author..name': JoinType.LEFT], sort: 'author.name') }                            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author..name: INNER], sort: author.name)'     | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author..name': JoinType.INNER], sort: 'author.name') }     || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.list(fetch: [author..name: INNER], sort: author.name)'     | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author..name': JoinType.INNER], sort: 'author.name') }   || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [author..name: INNER], sort: author.name])'        | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author..name': JoinType.INNER], sort: 'author.name']) }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [author..name: INNER], sort: author.name])' | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author..name': JoinType.INNER], sort: 'author.name']) } || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author..name: INNER], sort: author.name) { }'      | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author..name': JoinType.INNER], sort: 'author.name') { } }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.list(fetch: [author..name: INNER], sort: author.name)'                           | { RequestedJoinSortedPageBook.list(fetch: ['author..name': JoinType.INNER], sort: 'author.name') }                           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author..name: RIGHT], sort: author.name)'     | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author..name': JoinType.RIGHT], sort: 'author.name') }     || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.list(fetch: [author..name: RIGHT], sort: author.name)'     | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author..name': JoinType.RIGHT], sort: 'author.name') }   || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [author..name: RIGHT], sort: author.name])'        | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author..name': JoinType.RIGHT], sort: 'author.name']) }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [author..name: RIGHT], sort: author.name])' | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author..name': JoinType.RIGHT], sort: 'author.name']) } || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author..name: RIGHT], sort: author.name) { }'      | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author..name': JoinType.RIGHT], sort: 'author.name') { } }      || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.list(fetch: [author..name: RIGHT], sort: author.name)'                           | { RequestedJoinSortedPageBook.list(fetch: ['author..name': JoinType.RIGHT], sort: 'author.name') }                           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author: LEFT], sort: author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author': JoinType.LEFT], sort: 'author.name') }            || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.where { title ==~ % }.list(fetch: [author: LEFT], sort: author.name)'            | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author': JoinType.LEFT], sort: 'author.name') }          || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.findAllByTitleLike(%, [fetch: [author: LEFT], sort: author.name])'               | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author': JoinType.LEFT], sort: 'author.name']) }             || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.findAllWhere([author: null], [fetch: [author: LEFT], sort: author.name])'        | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author': JoinType.LEFT], sort: 'author.name']) }        || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author: LEFT], sort: author.name) { }'             | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author': JoinType.LEFT], sort: 'author.name') { } }             || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.list(fetch: [author: LEFT], sort: author.name)'                                  | { RequestedJoinSortedPageBook.list(fetch: ['author': JoinType.LEFT], sort: 'author.name') }                                  || 'Anonymous[none]+Emma[Austen]+It[King]'
        'new DetachedCriteria(Book).list(fetch: [author: INNER], sort: author.name)'           | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author': JoinType.INNER], sort: 'author.name') }           || 'Emma[Austen]+It[King]'
        'Book.where { title ==~ % }.list(fetch: [author: INNER], sort: author.name)'           | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author': JoinType.INNER], sort: 'author.name') }         || 'Emma[Austen]+It[King]'
        'Book.findAllByTitleLike(%, [fetch: [author: INNER], sort: author.name])'              | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author': JoinType.INNER], sort: 'author.name']) }            || 'Emma[Austen]+It[King]'
        'Book.findAllWhere([author: null], [fetch: [author: INNER], sort: author.name])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author': JoinType.INNER], sort: 'author.name']) }       || ''
        'Book.createCriteria().list(fetch: [author: INNER], sort: author.name) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author': JoinType.INNER], sort: 'author.name') { } }            || 'Emma[Austen]+It[King]'
        'Book.list(fetch: [author: INNER], sort: author.name)'                                 | { RequestedJoinSortedPageBook.list(fetch: ['author': JoinType.INNER], sort: 'author.name') }                                 || 'Emma[Austen]+It[King]'
        'new DetachedCriteria(Book).list(fetch: [author: RIGHT], sort: author.name)'           | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author': JoinType.RIGHT], sort: 'author.name') }           || 'Emma[Austen]+It[King]+null'
        'Book.where { title ==~ % }.list(fetch: [author: RIGHT], sort: author.name)'           | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author': JoinType.RIGHT], sort: 'author.name') }         || 'Emma[Austen]+It[King]'
        'Book.findAllByTitleLike(%, [fetch: [author: RIGHT], sort: author.name])'              | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author': JoinType.RIGHT], sort: 'author.name']) }            || 'Emma[Austen]+It[King]'
        'Book.findAllWhere([author: null], [fetch: [author: RIGHT], sort: author.name])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author': JoinType.RIGHT], sort: 'author.name']) }       || 'null' // Hibernate 7: ''
        'Book.createCriteria().list(fetch: [author: RIGHT], sort: author.name) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author': JoinType.RIGHT], sort: 'author.name') { } }            || 'Emma[Austen]+It[King]+null'
        'Book.list(fetch: [author: RIGHT], sort: author.name)'                                 | { RequestedJoinSortedPageBook.list(fetch: ['author': JoinType.RIGHT], sort: 'author.name') }                                 || 'Emma[Austen]+It[King]' // Hibernate 7: Emma[Austen]+It[King]+null
        'Book.list(sort: author.name)'                                                         | { RequestedJoinSortedPageBook.list(sort: 'author.name') }                                                                    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
    }

    /**
     * The calls of the two features above without the sort, listed by title: only a join type that a call applies
     * joins the author. {@code .author} and {@code author..name} name no association, so each form lists every book and
     * leaves the author to be read. {@code author.} is read as the author, which each form fetches: with a left join in
     * a detached criteria, a where query and a dynamic finder, which keeps every book, and with the join type in a
     * criteria query, the {@code list} of a criteria query, a static {@code list} and {@code findAllWhere}, where an
     * inner join leaves Anonymous out, a right join lists {@code null} for Orphan in the criteria query, the list of a
     * criteria query and {@code findAllWhere}, and the static {@code list} lists Emma and It for a right join.
     * {@code join('author', ...)} fetches the author with the join type: a left join keeps every book, an inner join
     * leaves Anonymous out, and a right join lists {@code null} for Orphan, except where the criterion on the title of a
     * where query or a dynamic finder leaves that row out, and in the static {@code list}, which lists Emma and It.
     * With {@code findAllWhere([author: null])} an inner join lists nothing, and a right join {@code null} for the row
     * of Orphan. {@code findWhere} with {@code author.} returns the first book of the same query: Anonymous for
     * {@code [author: null]} and a left join, {@code null} for {@code [author: null]} and {@code [title: 'Anonymous']}
     * with an inner and a right join, and Emma with its author. Hibernate 7 leaves the author to be read for
     * {@code author.}, as on 8.0.x, so it returns Anonymous for each of these calls and leaves the author of Emma to be
     * read, as the comments of the rows say.
     */
    void 'the books of #call without a sort read #expected'() {
        expect:
        attempt { books(query.call()).tokenize('+').sort().join('+') } == expected

        where:
        call                                                                | query                                                                                                   || expected
        'new DetachedCriteria(Book).join(author., LEFT)'                    | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.', JoinType.LEFT).list() }             || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.join(author., LEFT)'                    | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.', JoinType.LEFT).list() }           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where {}.join(author., LEFT)'                                 | { RequestedJoinSortedPageBook.where {}.join('author.', JoinType.LEFT).list() }                          || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(author., LEFT) }'                | { RequestedJoinSortedPageBook.createCriteria().list { join('author.', JoinType.LEFT) } }                || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).list(fetch: [author.: LEFT])'           | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.': JoinType.LEFT]) }           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.list(fetch: [author.: LEFT])'           | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.': JoinType.LEFT]) }         || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [author.: LEFT]])'              | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.': JoinType.LEFT]]) }            || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [author.: LEFT]])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.': JoinType.LEFT]]) }       || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author.: LEFT]) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.': JoinType.LEFT]) { } }            || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.list(fetch: [author.: LEFT])'                                 | { RequestedJoinSortedPageBook.list(fetch: ['author.': JoinType.LEFT]) }                                 || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).join(author., INNER)'                   | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.', JoinType.INNER).list() }            || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.join(author., INNER)'                   | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.', JoinType.INNER).list() }          || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where {}.join(author., INNER)'                                | { RequestedJoinSortedPageBook.where {}.join('author.', JoinType.INNER).list() }                         || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(author., INNER) }'               | { RequestedJoinSortedPageBook.createCriteria().list { join('author.', JoinType.INNER) } }               || 'Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).list(fetch: [author.: INNER])'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.': JoinType.INNER]) }          || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.list(fetch: [author.: INNER])'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.': JoinType.INNER]) }        || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [author.: INNER]])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.': JoinType.INNER]]) }           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [author.: INNER]])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.': JoinType.INNER]]) }      || '' // Hibernate 7: Anonymous[none]
        'Book.createCriteria().list(fetch: [author.: INNER]) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.': JoinType.INNER]) { } }           || 'Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.list(fetch: [author.: INNER])'                                | { RequestedJoinSortedPageBook.list(fetch: ['author.': JoinType.INNER]) }                                || 'Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).join(author., RIGHT)'                   | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.', JoinType.RIGHT).list() }            || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.join(author., RIGHT)'                   | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.', JoinType.RIGHT).list() }          || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where {}.join(author., RIGHT)'                                | { RequestedJoinSortedPageBook.where {}.join('author.', JoinType.RIGHT).list() }                         || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.createCriteria().list { join(author., RIGHT) }'               | { RequestedJoinSortedPageBook.createCriteria().list { join('author.', JoinType.RIGHT) } }               || 'Emma[Austen]+It[King]+null' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'new DetachedCriteria(Book).list(fetch: [author.: RIGHT])'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.': JoinType.RIGHT]) }          || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.where { title ==~ % }.list(fetch: [author.: RIGHT])'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.': JoinType.RIGHT]) }        || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllByTitleLike(%, [fetch: [author.: RIGHT]])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.': JoinType.RIGHT]]) }           || 'Anonymous[none]+Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findAllWhere([author: null], [fetch: [author.: RIGHT]])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.': JoinType.RIGHT]]) }      || 'null' // Hibernate 7: Anonymous[none]
        'Book.createCriteria().list(fetch: [author.: RIGHT]) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.': JoinType.RIGHT]) { } }           || 'Emma[Austen]+It[King]+null' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.list(fetch: [author.: RIGHT])'                                | { RequestedJoinSortedPageBook.list(fetch: ['author.': JoinType.RIGHT]) }                                || 'Emma[Austen]+It[King]' // Hibernate 7: Anonymous[none]+Emma[lazy]+It[lazy]
        'Book.findWhere([author: null], [fetch: [author.: LEFT]])' | { [RequestedJoinSortedPageBook.findWhere([author: null], [fetch: ['author.': JoinType.LEFT]])] } || 'Anonymous[none]'
        'Book.findWhere([author: null], [fetch: [author.: INNER]])' | { [RequestedJoinSortedPageBook.findWhere([author: null], [fetch: ['author.': JoinType.INNER]])] } || 'null' // Hibernate 7: Anonymous[none]
        'Book.findWhere([author: null], [fetch: [author.: RIGHT]])' | { [RequestedJoinSortedPageBook.findWhere([author: null], [fetch: ['author.': JoinType.RIGHT]])] } || 'null' // Hibernate 7: Anonymous[none]
        'Book.findWhere([title: Emma], [fetch: [author.: INNER]])' | { [RequestedJoinSortedPageBook.findWhere([title: 'Emma'], [fetch: ['author.': JoinType.INNER]])] } || 'Emma[Austen]' // Hibernate 7: Emma[lazy]
        'Book.findWhere([title: Anonymous], [fetch: [author.: INNER]])' | { [RequestedJoinSortedPageBook.findWhere([title: 'Anonymous'], [fetch: ['author.': JoinType.INNER]])] } || 'null' // Hibernate 7: Anonymous[none]
        'Book.findWhere([title: Anonymous], [fetch: [author.: RIGHT]])' | { [RequestedJoinSortedPageBook.findWhere([title: 'Anonymous'], [fetch: ['author.': JoinType.RIGHT]])] } || 'null' // Hibernate 7: Anonymous[none]
        'new DetachedCriteria(Book).join(.author, LEFT)'                    | { new DetachedCriteria(RequestedJoinSortedPageBook).join('.author', JoinType.LEFT).list() }             || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(.author, LEFT)'                    | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('.author', JoinType.LEFT).list() }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(.author, LEFT)'                                 | { RequestedJoinSortedPageBook.where {}.join('.author', JoinType.LEFT).list() }                          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(.author, LEFT) }'                | { RequestedJoinSortedPageBook.createCriteria().list { join('.author', JoinType.LEFT) } }                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [.author: LEFT])'           | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['.author': JoinType.LEFT]) }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [.author: LEFT])'           | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['.author': JoinType.LEFT]) }         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [.author: LEFT]])'              | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['.author': JoinType.LEFT]]) }            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [.author: LEFT]])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['.author': JoinType.LEFT]]) }       || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [.author: LEFT]) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['.author': JoinType.LEFT]) { } }            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [.author: LEFT])'                                 | { RequestedJoinSortedPageBook.list(fetch: ['.author': JoinType.LEFT]) }                                 || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(.author, INNER)'                   | { new DetachedCriteria(RequestedJoinSortedPageBook).join('.author', JoinType.INNER).list() }            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(.author, INNER)'                   | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('.author', JoinType.INNER).list() }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(.author, INNER)'                                | { RequestedJoinSortedPageBook.where {}.join('.author', JoinType.INNER).list() }                         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(.author, INNER) }'               | { RequestedJoinSortedPageBook.createCriteria().list { join('.author', JoinType.INNER) } }               || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [.author: INNER])'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['.author': JoinType.INNER]) }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [.author: INNER])'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['.author': JoinType.INNER]) }        || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [.author: INNER]])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['.author': JoinType.INNER]]) }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [.author: INNER]])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['.author': JoinType.INNER]]) }      || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [.author: INNER]) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['.author': JoinType.INNER]) { } }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [.author: INNER])'                                | { RequestedJoinSortedPageBook.list(fetch: ['.author': JoinType.INNER]) }                                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(.author, RIGHT)'                   | { new DetachedCriteria(RequestedJoinSortedPageBook).join('.author', JoinType.RIGHT).list() }            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(.author, RIGHT)'                   | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('.author', JoinType.RIGHT).list() }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(.author, RIGHT)'                                | { RequestedJoinSortedPageBook.where {}.join('.author', JoinType.RIGHT).list() }                         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(.author, RIGHT) }'               | { RequestedJoinSortedPageBook.createCriteria().list { join('.author', JoinType.RIGHT) } }               || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [.author: RIGHT])'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['.author': JoinType.RIGHT]) }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [.author: RIGHT])'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['.author': JoinType.RIGHT]) }        || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [.author: RIGHT]])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['.author': JoinType.RIGHT]]) }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [.author: RIGHT]])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['.author': JoinType.RIGHT]]) }      || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [.author: RIGHT]) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['.author': JoinType.RIGHT]) { } }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [.author: RIGHT])'                                | { RequestedJoinSortedPageBook.list(fetch: ['.author': JoinType.RIGHT]) }                                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author..name, LEFT)'               | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author..name', JoinType.LEFT).list() }        || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(author..name, LEFT)'               | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author..name', JoinType.LEFT).list() }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(author..name, LEFT)'                            | { RequestedJoinSortedPageBook.where {}.join('author..name', JoinType.LEFT).list() }                     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author..name, LEFT) }'           | { RequestedJoinSortedPageBook.createCriteria().list { join('author..name', JoinType.LEFT) } }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author..name: LEFT])'      | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author..name': JoinType.LEFT]) }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [author..name: LEFT])'      | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author..name': JoinType.LEFT]) }    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author..name: LEFT]])'         | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author..name': JoinType.LEFT]]) }       || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author..name: LEFT]])'  | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author..name': JoinType.LEFT]]) }  || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author..name: LEFT]) { }'       | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author..name': JoinType.LEFT]) { } }       || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [author..name: LEFT])'                            | { RequestedJoinSortedPageBook.list(fetch: ['author..name': JoinType.LEFT]) }                            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author..name, INNER)'              | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author..name', JoinType.INNER).list() }       || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(author..name, INNER)'              | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author..name', JoinType.INNER).list() }     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(author..name, INNER)'                           | { RequestedJoinSortedPageBook.where {}.join('author..name', JoinType.INNER).list() }                    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author..name, INNER) }'          | { RequestedJoinSortedPageBook.createCriteria().list { join('author..name', JoinType.INNER) } }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author..name: INNER])'     | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author..name': JoinType.INNER]) }     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [author..name: INNER])'     | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author..name': JoinType.INNER]) }   || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author..name: INNER]])'        | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author..name': JoinType.INNER]]) }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author..name: INNER]])' | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author..name': JoinType.INNER]]) } || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author..name: INNER]) { }'      | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author..name': JoinType.INNER]) { } }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [author..name: INNER])'                           | { RequestedJoinSortedPageBook.list(fetch: ['author..name': JoinType.INNER]) }                           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author..name, RIGHT)'              | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author..name', JoinType.RIGHT).list() }       || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(author..name, RIGHT)'              | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author..name', JoinType.RIGHT).list() }     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(author..name, RIGHT)'                           | { RequestedJoinSortedPageBook.where {}.join('author..name', JoinType.RIGHT).list() }                    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author..name, RIGHT) }'          | { RequestedJoinSortedPageBook.createCriteria().list { join('author..name', JoinType.RIGHT) } }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author..name: RIGHT])'     | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author..name': JoinType.RIGHT]) }     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [author..name: RIGHT])'     | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author..name': JoinType.RIGHT]) }   || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author..name: RIGHT]])'        | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author..name': JoinType.RIGHT]]) }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author..name: RIGHT]])' | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author..name': JoinType.RIGHT]]) } || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author..name: RIGHT]) { }'      | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author..name': JoinType.RIGHT]) { } }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [author..name: RIGHT])'                           | { RequestedJoinSortedPageBook.list(fetch: ['author..name': JoinType.RIGHT]) }                           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author, LEFT)'                     | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author', JoinType.LEFT).list() }              || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.where { title ==~ % }.join(author, LEFT)'                     | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author', JoinType.LEFT).list() }            || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.where {}.join(author, LEFT)'                                  | { RequestedJoinSortedPageBook.where {}.join('author', JoinType.LEFT).list() }                           || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.createCriteria().list { join(author, LEFT) }'                 | { RequestedJoinSortedPageBook.createCriteria().list { join('author', JoinType.LEFT) } }                 || 'Anonymous[none]+Emma[Austen]+It[King]'
        'new DetachedCriteria(Book).list(fetch: [author: LEFT])'            | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author': JoinType.LEFT]) }            || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.where { title ==~ % }.list(fetch: [author: LEFT])'            | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author': JoinType.LEFT]) }          || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.findAllByTitleLike(%, [fetch: [author: LEFT]])'               | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author': JoinType.LEFT]]) }             || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.findAllWhere([author: null], [fetch: [author: LEFT]])'        | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author': JoinType.LEFT]]) }        || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author: LEFT]) { }'             | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author': JoinType.LEFT]) { } }             || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.list(fetch: [author: LEFT])'                                  | { RequestedJoinSortedPageBook.list(fetch: ['author': JoinType.LEFT]) }                                  || 'Anonymous[none]+Emma[Austen]+It[King]'
        'new DetachedCriteria(Book).join(author, INNER)'                    | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author', JoinType.INNER).list() }             || 'Emma[Austen]+It[King]'
        'Book.where { title ==~ % }.join(author, INNER)'                    | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author', JoinType.INNER).list() }           || 'Emma[Austen]+It[King]'
        'Book.where {}.join(author, INNER)'                                 | { RequestedJoinSortedPageBook.where {}.join('author', JoinType.INNER).list() }                          || 'Emma[Austen]+It[King]'
        'Book.createCriteria().list { join(author, INNER) }'                | { RequestedJoinSortedPageBook.createCriteria().list { join('author', JoinType.INNER) } }                || 'Emma[Austen]+It[King]'
        'new DetachedCriteria(Book).list(fetch: [author: INNER])'           | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author': JoinType.INNER]) }           || 'Emma[Austen]+It[King]'
        'Book.where { title ==~ % }.list(fetch: [author: INNER])'           | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author': JoinType.INNER]) }         || 'Emma[Austen]+It[King]'
        'Book.findAllByTitleLike(%, [fetch: [author: INNER]])'              | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author': JoinType.INNER]]) }            || 'Emma[Austen]+It[King]'
        'Book.findAllWhere([author: null], [fetch: [author: INNER]])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author': JoinType.INNER]]) }       || ''
        'Book.createCriteria().list(fetch: [author: INNER]) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author': JoinType.INNER]) { } }            || 'Emma[Austen]+It[King]'
        'Book.list(fetch: [author: INNER])'                                 | { RequestedJoinSortedPageBook.list(fetch: ['author': JoinType.INNER]) }                                 || 'Emma[Austen]+It[King]'
        'new DetachedCriteria(Book).join(author, RIGHT)'                    | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author', JoinType.RIGHT).list() }             || 'Emma[Austen]+It[King]+null'
        'Book.where { title ==~ % }.join(author, RIGHT)'                    | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author', JoinType.RIGHT).list() }           || 'Emma[Austen]+It[King]'
        'Book.where {}.join(author, RIGHT)'                                 | { RequestedJoinSortedPageBook.where {}.join('author', JoinType.RIGHT).list() }                          || 'Emma[Austen]+It[King]+null'
        'Book.createCriteria().list { join(author, RIGHT) }'                | { RequestedJoinSortedPageBook.createCriteria().list { join('author', JoinType.RIGHT) } }                || 'Emma[Austen]+It[King]+null'
        'new DetachedCriteria(Book).list(fetch: [author: RIGHT])'           | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author': JoinType.RIGHT]) }           || 'Emma[Austen]+It[King]+null'
        'Book.where { title ==~ % }.list(fetch: [author: RIGHT])'           | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author': JoinType.RIGHT]) }         || 'Emma[Austen]+It[King]'
        'Book.findAllByTitleLike(%, [fetch: [author: RIGHT]])'              | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author': JoinType.RIGHT]]) }            || 'Emma[Austen]+It[King]'
        'Book.findAllWhere([author: null], [fetch: [author: RIGHT]])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author': JoinType.RIGHT]]) }       || 'null' // Hibernate 7: ''
        'Book.createCriteria().list(fetch: [author: RIGHT]) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author': JoinType.RIGHT]) { } }            || 'Emma[Austen]+It[King]+null'
        'Book.list(fetch: [author: RIGHT])'                                 | { RequestedJoinSortedPageBook.list(fetch: ['author': JoinType.RIGHT]) }                                 || 'Emma[Austen]+It[King]' // Hibernate 7: Emma[Austen]+It[King]+null
        'new DetachedCriteria(Book).list()'                                 | { new DetachedCriteria(RequestedJoinSortedPageBook).list() }                                            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list()'                                 | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list() }                                          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.list()'                                              | { RequestedJoinSortedPageBook.where {}.list() }                                                         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { }'                                    | { RequestedJoinSortedPageBook.createCriteria().list { } }                                               || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%)'                                        | { RequestedJoinSortedPageBook.findAllByTitleLike('%') }                                                 || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null])'                                 | { RequestedJoinSortedPageBook.findAllWhere([author: null]) }                                            || 'Anonymous[none]'
        'Book.list()'                                                       | { RequestedJoinSortedPageBook.list() }                                                                  || 'Anonymous[none]+Emma[lazy]+It[lazy]'
    }

    /**
     * The call of a review, {@code Player.where {}.join('team.', JoinType.INNER).sort('team.name')}, with each join type,
     * next to {@code join('team', ...)} and the sort alone. The player p3 has no team, and each team has a player.
     * With {@code team.} every player is listed for each join type, as the where query joins the team with a left join
     * for such a path, see 'the books of the join #call read #expected'. An inner join of the team and a right join of
     * the team, which adds no row, leave p3 out; a left join of the team keeps it, and so does the sort alone, which
     * joins the team with a left join. Hibernate 7 joins the team with the join type for {@code team.}, as on 8.0.x, so
     * an inner and a right join leave p3 out there.
     */
    void 'the players of #call read #expected'() {
        expect:
        attempt { players(query.call()) } == expected

        where:
        call                                                 | query                                                                                             || expected
        'Player.where {}.join(team., LEFT).sort(team.name)'  | { RequestedJoinSortedPagePlayer.where {}.join('team.', JoinType.LEFT).sort('team.name').list() }  || 'p1[club:lazy]+p2[club:none]+p3[club:none]+p4[club:lazy]+p5[club:lazy]'
        'Player.where {}.join(team., INNER).sort(team.name)' | { RequestedJoinSortedPagePlayer.where {}.join('team.', JoinType.INNER).sort('team.name').list() } || 'p1[club:lazy]+p2[club:none]+p3[club:none]+p4[club:lazy]+p5[club:lazy]' // Hibernate 7: p1[club:lazy]+p2[club:none]+p4[club:lazy]+p5[club:lazy]
        'Player.where {}.join(team., RIGHT).sort(team.name)' | { RequestedJoinSortedPagePlayer.where {}.join('team.', JoinType.RIGHT).sort('team.name').list() } || 'p1[club:lazy]+p2[club:none]+p3[club:none]+p4[club:lazy]+p5[club:lazy]' // Hibernate 7: p1[club:lazy]+p2[club:none]+p4[club:lazy]+p5[club:lazy]
        'Player.where {}.join(team, LEFT).sort(team.name)'   | { RequestedJoinSortedPagePlayer.where {}.join('team', JoinType.LEFT).sort('team.name').list() }   || 'p1[club:lazy]+p2[club:none]+p3[club:none]+p4[club:lazy]+p5[club:lazy]'
        'Player.where {}.join(team, INNER).sort(team.name)'  | { RequestedJoinSortedPagePlayer.where {}.join('team', JoinType.INNER).sort('team.name').list() }  || 'p1[club:lazy]+p2[club:none]+p4[club:lazy]+p5[club:lazy]'
        'Player.where {}.join(team, RIGHT).sort(team.name)'  | { RequestedJoinSortedPagePlayer.where {}.join('team', JoinType.RIGHT).sort('team.name').list() }  || 'p1[club:lazy]+p2[club:none]+p4[club:lazy]+p5[club:lazy]'
        'Player.where {}.sort(team.name)'                    | { RequestedJoinSortedPagePlayer.where {}.sort('team.name').list() }                               || 'p1[club:lazy]+p2[club:none]+p3[club:none]+p4[club:lazy]+p5[club:lazy]'
    }

    /**
     * {@code join('author')} without a join type, with the books and the authors of the features above, in a criteria
     * query, a detached criteria and a where query, listed by title: it sets the fetch mode {@code JOIN}, so it fetches
     * the author with a left join and keeps Anonymous, the book without an author, in the list, the page, its total,
     * {@code count} and {@code get}, as with Hibernate 7. {@code join('author', JoinType.INNER)} leaves Anonymous out,
     * and the criteria query without {@code join} leaves the author to be read.
     */
    void 'the books of #call with join of the author without a join type read #expected'() {
        expect:
        attempt { query.call() } == expected

        where:
        call                                                                 | query                                                                                                               || expected
        'Book.createCriteria().list { join(author) }'                        | { booksByTitle(RequestedJoinSortedPageBook.createCriteria().list { join('author') }) }                              || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.createCriteria().list(max: 2) { join(author) }'                | { sizeAndTotal(RequestedJoinSortedPageBook.createCriteria().list(max: 2) { join('author') }) }                      || 'size=2 T=3'
        'Book.createCriteria().list(max: 10) { join(author) }'               | { bookPage(RequestedJoinSortedPageBook.createCriteria().list(max: 10) { join('author') }) }                         || 'Anonymous[none]+Emma[Austen]+It[King] T=3'
        'Book.createCriteria().count { join(author) }'                       | { String.valueOf(RequestedJoinSortedPageBook.createCriteria().count { join('author') }) }                           || '3'
        'Book.createCriteria().get { eq(title, Anonymous); join(author) }'   | { booksByTitle([RequestedJoinSortedPageBook.createCriteria().get { eq('title', 'Anonymous'); join('author') }]) }   || 'Anonymous[none]'
        'Book.createCriteria().get { eq(title, Emma); join(author) }'        | { booksByTitle([RequestedJoinSortedPageBook.createCriteria().get { eq('title', 'Emma'); join('author') }]) }        || 'Emma[Austen]'
        'Book.withCriteria { join(author) }'                                 | { booksByTitle(RequestedJoinSortedPageBook.withCriteria { join('author') }) }                                       || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.createCriteria().list { join(author, INNER) }'                 | { booksByTitle(RequestedJoinSortedPageBook.createCriteria().list { join('author', JoinType.INNER) }) }              || 'Emma[Austen]+It[King]'
        'Book.createCriteria().list(max: 10) { join(author, INNER) }'        | { bookPage(RequestedJoinSortedPageBook.createCriteria().list(max: 10) { join('author', JoinType.INNER) }) }         || 'Emma[Austen]+It[King] T=2'
        'Book.createCriteria().count { join(author, INNER) }'                | { String.valueOf(RequestedJoinSortedPageBook.createCriteria().count { join('author', JoinType.INNER) }) }           || '2'
        'Book.createCriteria().list { }'                                     | { booksByTitle(RequestedJoinSortedPageBook.createCriteria().list { }) }                                             || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author).list()'                     | { booksByTitle(new DetachedCriteria(RequestedJoinSortedPageBook).join('author').list()) }                           || 'Anonymous[none]+Emma[Austen]+It[King]'
        'new DetachedCriteria(Book).join(author).list(max: 2)'               | { sizeAndTotal(new DetachedCriteria(RequestedJoinSortedPageBook).join('author').list(max: 2)) }                     || 'size=2 T=3'
        'new DetachedCriteria(Book).join(author).list(max: 10)'              | { bookPage(new DetachedCriteria(RequestedJoinSortedPageBook).join('author').list(max: 10)) }                        || 'Anonymous[none]+Emma[Austen]+It[King] T=3'
        'new DetachedCriteria(Book).join(author).count()'                    | { String.valueOf(new DetachedCriteria(RequestedJoinSortedPageBook).join('author').count()) }                        || '3'
        'new DetachedCriteria(Book).eq(title, Anonymous).join(author).get()' | { booksByTitle([new DetachedCriteria(RequestedJoinSortedPageBook).eq('title', 'Anonymous').join('author').get()]) } || 'Anonymous[none]'
        'Book.where { title ==~ % }.join(author).list()'                     | { booksByTitle(RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author').list()) }                         || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.where { title ==~ % }.join(author).list(max: 2)'               | { sizeAndTotal(RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author').list(max: 2)) }                   || 'size=2 T=3'
        'Book.where { title ==~ % }.join(author).list(max: 10)'              | { bookPage(RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author').list(max: 10)) }                      || 'Anonymous[none]+Emma[Austen]+It[King] T=3'
        'Book.where { title ==~ % }.join(author).count()'                    | { String.valueOf(RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author').count()) }                      || '3'
        'Book.where { title == Anonymous }.join(author).get()'               | { booksByTitle([RequestedJoinSortedPageBook.where { title == 'Anonymous' }.join('author').get()]) }                 || 'Anonymous[none]'
    }

    private static String booksByTitle(Collection result) {
        books(result).tokenize('+').sort().join('+')
    }

    private static String bookPage(Collection result) {
        "${booksByTitle(result)} T=${result.totalCount}"
    }

    private static String sizeAndTotal(Collection result) {
        "size=${result.size()} T=${result.totalCount}"
    }

    void 'the pages and the total of a list that fetches the members and sorts by their badge name the same teams: #key'() {
        given:
        calls2()

        expect: 'a page, with max or offset, that fetches the members with the join fetch mode fills them from the rows of the page only'
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('2 ')
    }

    void 'the fetch of the badge of the members keeps the members without the contract that the list sorts by: #key'() {
        given:
        calls3()
        calls5()

        expect:
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('3 ')
    }

    void 'a fetch mode or a join inside an association block leaves an inner join inside and of the queried class alone: #key'() {
        given:
        calls5()

        expect:
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('5 ')
    }

    void 'a direction of the sort given as a GString sorts in ascending order: #key'() {
        given:
        calls7()

        expect:
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('7 ')
    }
}

@Entity
class RequestedJoinSortedPageBadge {
    String name
}

@Entity
class RequestedJoinSortedPageContract {
    String name
}

@Entity
class RequestedJoinSortedPageBagTeam {
    String name
    Collection<RequestedJoinSortedPageBagMember> members
    static hasMany = [members: RequestedJoinSortedPageBagMember, trophies: RequestedJoinSortedPageBagTrophy]
}

@Entity
class RequestedJoinSortedPageBagMember {
    String name
    RequestedJoinSortedPageBadge badge
    RequestedJoinSortedPageContract contract
    static belongsTo = [team: RequestedJoinSortedPageBagTeam]
    static constraints = {
        badge nullable: true
        contract nullable: true
    }
}

@Entity
class RequestedJoinSortedPageBagTrophy {
    String name
    static belongsTo = [team: RequestedJoinSortedPageBagTeam]
}

@Entity
class RequestedJoinSortedPageListTeam {
    String name
    List<RequestedJoinSortedPageListMember> members
    static hasMany = [members: RequestedJoinSortedPageListMember, trophies: RequestedJoinSortedPageListTrophy]
}

@Entity
class RequestedJoinSortedPageListMember {
    String name
    RequestedJoinSortedPageBadge badge
    RequestedJoinSortedPageContract contract
    static belongsTo = [team: RequestedJoinSortedPageListTeam]
    static constraints = {
        badge nullable: true
        contract nullable: true
    }
}

@Entity
class RequestedJoinSortedPageListTrophy {
    String name
    static belongsTo = [team: RequestedJoinSortedPageListTeam]
}

@Entity
class RequestedJoinSortedPageClub {
    String name
}

@Entity
class RequestedJoinSortedPageSide {
    String name
    RequestedJoinSortedPageClub club
    static constraints = {
        club nullable: true
    }
}

@Entity
class RequestedJoinSortedPagePlayer {
    String name
    boolean active
    RequestedJoinSortedPageClub club
    RequestedJoinSortedPageSide team
    static constraints = {
        club nullable: true
        team nullable: true
    }
}

@Entity
class RequestedJoinSortedPageAuthor {
    String name
}

@Entity
class RequestedJoinSortedPageBook {
    String title
    RequestedJoinSortedPageAuthor author
    static constraints = {
        author nullable: true
    }
}
