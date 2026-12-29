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
import org.apache.grails.data.hibernate7.core.GrailsDataHibernate7TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.hibernate.FetchMode
import org.hibernate.Hibernate

import jakarta.persistence.criteria.JoinType

/**
 * What a list returns, with what it fetched and the total of a page, for the lists of a review of the requested join
 * types: a page that fetches a collection and sorts by another one, the pages and the total of a list that fetches a
 * collection and sorts by an association of its elements, a fetch of a path through a collection next to such a sort,
 * a fetch mode inside an association block next to an inner join inside {@code and}, a direction of the sort given as
 * a GString, and a join type for a property of an association or for a path with an empty name next to a sort through
 * the association, and without it. A team has its members as a bag or as a list. Each row was measured on 8.0.x as
 * well: a feature says where its rows differ there.
 */
class RequestedJoinSortedPageSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    private static final Map<String, String> EXPECTED = [
            '1 BagTeam static list max2 offset0 sort trophies.name fetch=[members:join]': 'A[a1,a2] T=3',
            '1 BagTeam criteria list max2 offset0 sort trophies.name fetchArg=[members:join]': 'A[a1,a2]+A[a1,a2] T=3',
            '1 BagTeam static list max2 offset2 sort trophies.name fetch=[members:join]': 'B[b1] T=3',
            '1 BagTeam criteria list max2 offset2 sort trophies.name fetchArg=[members:join]': 'B[b1] T=3',
            '1 BagTeam static list sort trophies.name fetch=[members:join]': 'A[a1,a2]+B[b1]',
            '1 BagTeam static list max2 offset0 sort trophies.name fetch=[members:LEFT]': 'A[a1,a2] T=3',
            '1 BagTeam criteria list max2 offset0 sort trophies.name fetchArg=[members:LEFT]': 'A[a1,a2]+A[a1,a2] T=3',
            '1 BagTeam static list max2 offset2 sort trophies.name fetch=[members:LEFT]': 'B[b1] T=3',
            '1 BagTeam criteria list max2 offset2 sort trophies.name fetchArg=[members:LEFT]': 'B[b1] T=3',
            '1 BagTeam static list sort trophies.name fetch=[members:LEFT]': 'A[a1,a2]+B[b1]',
            '1 BagTeam static list max2 offset0 sort trophies.name fetch=[:]': 'A[lazy]+A[lazy] T=3',
            '1 BagTeam criteria list max2 offset0 sort trophies.name fetchArg=[:]': 'A[lazy]+A[lazy] T=3',
            '1 BagTeam static list max2 offset2 sort trophies.name fetch=[:]': 'B[lazy] T=3',
            '1 BagTeam criteria list max2 offset2 sort trophies.name fetchArg=[:]': 'B[lazy] T=3',
            '1 BagTeam static list sort trophies.name fetch=[:]': 'A[lazy]+A[lazy]+B[lazy]',
            '1 BagTeam criteria list max2 sort trophies.name join(members)': 'A[a1,a2]+A[a1,a2] T=3',
            '1 ListTeam static list max2 offset0 sort trophies.name fetch=[members:join]': 'A[a1,a2]+B[b1] T=2',
            '1 ListTeam criteria list max2 offset0 sort trophies.name fetchArg=[members:join]': 'A[a1,a2]+B[b1] T=2',
            '1 ListTeam static list max2 offset2 sort trophies.name fetch=[members:join]': ' T=2',
            '1 ListTeam criteria list max2 offset2 sort trophies.name fetchArg=[members:join]': ' T=2',
            '1 ListTeam static list sort trophies.name fetch=[members:join]': 'A[a1,a2]+B[b1]',
            '1 ListTeam static list max2 offset0 sort trophies.name fetch=[members:LEFT]': 'A[a1,a2]+B[b1] T=2',
            '1 ListTeam criteria list max2 offset0 sort trophies.name fetchArg=[members:LEFT]': 'A[a1,a2]+B[b1] T=2',
            '1 ListTeam static list max2 offset2 sort trophies.name fetch=[members:LEFT]': ' T=2',
            '1 ListTeam criteria list max2 offset2 sort trophies.name fetchArg=[members:LEFT]': ' T=2',
            '1 ListTeam static list sort trophies.name fetch=[members:LEFT]': 'A[a1,a2]+B[b1]',
            '1 ListTeam static list max2 offset0 sort trophies.name fetch=[:]': 'A[lazy]+A[lazy] T=3',
            '1 ListTeam criteria list max2 offset0 sort trophies.name fetchArg=[:]': 'A[lazy]+A[lazy] T=3',
            '1 ListTeam static list max2 offset2 sort trophies.name fetch=[:]': 'B[lazy] T=3',
            '1 ListTeam criteria list max2 offset2 sort trophies.name fetchArg=[:]': 'B[lazy] T=3',
            '1 ListTeam static list sort trophies.name fetch=[:]': 'A[lazy]+A[lazy]+B[lazy]',
            '1 ListTeam criteria list max2 sort trophies.name join(members)': 'A[a1,a2]+B[b1] T=2',
            '2 BagTeam static list max1 offset0 sort members.badge.name fetch=[members:LEFT]': 'C[] T=3',
            '2 BagTeam criteria list max1 offset0 sort members.badge.name fetchArg=[members:LEFT]': 'C[] T=3',
            '2 BagTeam static list max1 offset0 sort members.name fetch=[members:LEFT]': 'C[] T=3',
            '2 BagTeam static list max1 offset1 sort members.badge.name fetch=[members:LEFT]': 'A[a1,a2] T=3',
            '2 BagTeam criteria list max1 offset1 sort members.badge.name fetchArg=[members:LEFT]': 'A[a1,a2] T=3',
            '2 BagTeam static list max1 offset1 sort members.name fetch=[members:LEFT]': 'A[a1,a2] T=3',
            '2 BagTeam static list max1 offset2 sort members.badge.name fetch=[members:LEFT]': 'B[b1] T=3',
            '2 BagTeam criteria list max1 offset2 sort members.badge.name fetchArg=[members:LEFT]': 'B[b1] T=3',
            '2 BagTeam static list max1 offset2 sort members.name fetch=[members:LEFT]': 'B[b1] T=3',
            '2 BagTeam static list sort members.badge.name fetch=[members:LEFT]': 'C[]+A[a1,a2]+B[b1]',
            '2 BagTeam static list max1 offset0 sort members.badge.name fetch=[members:INNER]': 'A[a1,a2] T=2',
            '2 BagTeam criteria list max1 offset0 sort members.badge.name fetchArg=[members:INNER]': 'A[a1,a2] T=2',
            '2 BagTeam static list max1 offset0 sort members.name fetch=[members:INNER]': 'A[a1,a2] T=2',
            '2 BagTeam static list max1 offset1 sort members.badge.name fetch=[members:INNER]': 'B[b1] T=2',
            '2 BagTeam criteria list max1 offset1 sort members.badge.name fetchArg=[members:INNER]': 'B[b1] T=2',
            '2 BagTeam static list max1 offset1 sort members.name fetch=[members:INNER]': 'B[b1] T=2',
            '2 BagTeam static list max1 offset2 sort members.badge.name fetch=[members:INNER]': ' T=2',
            '2 BagTeam criteria list max1 offset2 sort members.badge.name fetchArg=[members:INNER]': ' T=2',
            '2 BagTeam static list max1 offset2 sort members.name fetch=[members:INNER]': ' T=2',
            '2 BagTeam static list sort members.badge.name fetch=[members:INNER]': 'A[a1,a2]+B[b1]',
            '2 BagTeam static list max1 offset0 sort members.badge.name fetch=[members:join]': 'C[] T=3',
            '2 BagTeam criteria list max1 offset0 sort members.badge.name fetchArg=[members:join]': 'C[] T=3',
            '2 BagTeam static list max1 offset0 sort members.name fetch=[members:join]': 'C[] T=3',
            '2 BagTeam static list max1 offset1 sort members.badge.name fetch=[members:join]': 'A[a1,a2] T=3',
            '2 BagTeam criteria list max1 offset1 sort members.badge.name fetchArg=[members:join]': 'A[a1,a2] T=3',
            '2 BagTeam static list max1 offset1 sort members.name fetch=[members:join]': 'A[a1,a2] T=3',
            '2 BagTeam static list max1 offset2 sort members.badge.name fetch=[members:join]': 'B[b1] T=3',
            '2 BagTeam criteria list max1 offset2 sort members.badge.name fetchArg=[members:join]': 'B[b1] T=3',
            '2 BagTeam static list max1 offset2 sort members.name fetch=[members:join]': 'B[b1] T=3',
            '2 BagTeam static list sort members.badge.name fetch=[members:join]': 'C[]+A[a1,a2]+B[b1]',
            '2 BagTeam static list max1 offset0 sort members.badge.name fetch=[:]': 'A[lazy] T=3',
            '2 BagTeam criteria list max1 offset0 sort members.badge.name fetchArg=[:]': 'A[lazy] T=3',
            '2 BagTeam static list max1 offset0 sort members.name fetch=[:]': 'A[lazy] T=3',
            '2 BagTeam static list max1 offset1 sort members.badge.name fetch=[:]': 'A[lazy] T=3',
            '2 BagTeam criteria list max1 offset1 sort members.badge.name fetchArg=[:]': 'A[lazy] T=3',
            '2 BagTeam static list max1 offset1 sort members.name fetch=[:]': 'A[lazy] T=3',
            '2 BagTeam static list max1 offset2 sort members.badge.name fetch=[:]': 'B[lazy] T=3',
            '2 BagTeam criteria list max1 offset2 sort members.badge.name fetchArg=[:]': 'B[lazy] T=3',
            '2 BagTeam static list max1 offset2 sort members.name fetch=[:]': 'B[lazy] T=3',
            '2 BagTeam static list sort members.badge.name fetch=[:]': 'A[lazy]+A[lazy]+B[lazy]',
            '2 BagTeam criteria list max1 offset0 {join members LEFT; order members.badge.name}': 'C[] T=3',
            '2 BagTeam criteria list max1 offset1 {join members LEFT; order members.badge.name}': 'A[a1,a2] T=3',
            '2 BagTeam criteria list max1 offset2 {join members LEFT; order members.badge.name}': 'B[b1] T=3',
            '2 BagTeam criteria count {join members LEFT; order members.badge.name}': '3',
            '2 ListTeam static list max1 offset0 sort members.badge.name fetch=[members:LEFT]': 'C[] T=3',
            '2 ListTeam criteria list max1 offset0 sort members.badge.name fetchArg=[members:LEFT]': 'C[] T=3',
            '2 ListTeam static list max1 offset0 sort members.name fetch=[members:LEFT]': 'C[] T=3',
            '2 ListTeam static list max1 offset1 sort members.badge.name fetch=[members:LEFT]': 'A[a1,a2] T=3',
            '2 ListTeam criteria list max1 offset1 sort members.badge.name fetchArg=[members:LEFT]': 'A[a1,a2] T=3',
            '2 ListTeam static list max1 offset1 sort members.name fetch=[members:LEFT]': 'A[a1,a2] T=3',
            '2 ListTeam static list max1 offset2 sort members.badge.name fetch=[members:LEFT]': 'B[b1] T=3',
            '2 ListTeam criteria list max1 offset2 sort members.badge.name fetchArg=[members:LEFT]': 'B[b1] T=3',
            '2 ListTeam static list max1 offset2 sort members.name fetch=[members:LEFT]': 'B[b1] T=3',
            '2 ListTeam static list sort members.badge.name fetch=[members:LEFT]': 'C[]+A[a1,a2]+B[b1]',
            '2 ListTeam static list max1 offset0 sort members.badge.name fetch=[members:INNER]': 'A[a1,a2] T=2',
            '2 ListTeam criteria list max1 offset0 sort members.badge.name fetchArg=[members:INNER]': 'A[a1,a2] T=2',
            '2 ListTeam static list max1 offset0 sort members.name fetch=[members:INNER]': 'A[a1,a2] T=2',
            '2 ListTeam static list max1 offset1 sort members.badge.name fetch=[members:INNER]': 'B[b1] T=2',
            '2 ListTeam criteria list max1 offset1 sort members.badge.name fetchArg=[members:INNER]': 'B[b1] T=2',
            '2 ListTeam static list max1 offset1 sort members.name fetch=[members:INNER]': 'B[b1] T=2',
            '2 ListTeam static list max1 offset2 sort members.badge.name fetch=[members:INNER]': ' T=2',
            '2 ListTeam criteria list max1 offset2 sort members.badge.name fetchArg=[members:INNER]': ' T=2',
            '2 ListTeam static list max1 offset2 sort members.name fetch=[members:INNER]': ' T=2',
            '2 ListTeam static list sort members.badge.name fetch=[members:INNER]': 'A[a1,a2]+B[b1]',
            '2 ListTeam static list max1 offset0 sort members.badge.name fetch=[members:join]': 'C[] T=3',
            '2 ListTeam criteria list max1 offset0 sort members.badge.name fetchArg=[members:join]': 'C[] T=3',
            '2 ListTeam static list max1 offset0 sort members.name fetch=[members:join]': 'C[] T=3',
            '2 ListTeam static list max1 offset1 sort members.badge.name fetch=[members:join]': 'A[a1,a2] T=3',
            '2 ListTeam criteria list max1 offset1 sort members.badge.name fetchArg=[members:join]': 'A[a1,a2] T=3',
            '2 ListTeam static list max1 offset1 sort members.name fetch=[members:join]': 'A[a1,a2] T=3',
            '2 ListTeam static list max1 offset2 sort members.badge.name fetch=[members:join]': 'B[b1] T=3',
            '2 ListTeam criteria list max1 offset2 sort members.badge.name fetchArg=[members:join]': 'B[b1] T=3',
            '2 ListTeam static list max1 offset2 sort members.name fetch=[members:join]': 'B[b1] T=3',
            '2 ListTeam static list sort members.badge.name fetch=[members:join]': 'C[]+A[a1,a2]+B[b1]',
            '2 ListTeam static list max1 offset0 sort members.badge.name fetch=[:]': 'A[lazy] T=3',
            '2 ListTeam criteria list max1 offset0 sort members.badge.name fetchArg=[:]': 'A[lazy] T=3',
            '2 ListTeam static list max1 offset0 sort members.name fetch=[:]': 'A[lazy] T=3',
            '2 ListTeam static list max1 offset1 sort members.badge.name fetch=[:]': 'A[lazy] T=3',
            '2 ListTeam criteria list max1 offset1 sort members.badge.name fetchArg=[:]': 'A[lazy] T=3',
            '2 ListTeam static list max1 offset1 sort members.name fetch=[:]': 'A[lazy] T=3',
            '2 ListTeam static list max1 offset2 sort members.badge.name fetch=[:]': 'B[lazy] T=3',
            '2 ListTeam criteria list max1 offset2 sort members.badge.name fetchArg=[:]': 'B[lazy] T=3',
            '2 ListTeam static list max1 offset2 sort members.name fetch=[:]': 'B[lazy] T=3',
            '2 ListTeam static list sort members.badge.name fetch=[:]': 'A[lazy]+A[lazy]+B[lazy]',
            '2 ListTeam criteria list max1 offset0 {join members LEFT; order members.badge.name}': 'C[] T=3',
            '2 ListTeam criteria list max1 offset1 {join members LEFT; order members.badge.name}': 'A[a1,a2] T=3',
            '2 ListTeam criteria list max1 offset2 {join members LEFT; order members.badge.name}': 'B[b1] T=3',
            '2 ListTeam criteria count {join members LEFT; order members.badge.name}': '3',
            '3 BagTeam static list sort members.contract.name fetch=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static page10 sort members.contract.name fetch=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 BagTeam criteria list sort members.contract.name fetchArg=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 BagTeam finder sort members.contract.name fetch=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static list sort members.contract.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1]',
            '3 BagTeam static page10 sort members.contract.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1] T=2',
            '3 BagTeam criteria list sort members.contract.name fetchArg=[members.badge:INNER]': 'A[a1,a2]+B[b1] T=2',
            '3 BagTeam finder sort members.contract.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1]',
            '3 BagTeam static list sort members.contract.name fetch=[members.badge:join]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static page10 sort members.contract.name fetch=[members.badge:join]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 BagTeam criteria list sort members.contract.name fetchArg=[members.badge:join]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 BagTeam finder sort members.contract.name fetch=[members.badge:join]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static list sort members.contract.name fetch=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static page10 sort members.contract.name fetch=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 BagTeam criteria list sort members.contract.name fetchArg=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 BagTeam finder sort members.contract.name fetch=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static list sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static page10 sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 BagTeam criteria list sort members.contract.name fetchArg=[members:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 BagTeam finder sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static list sort members.contract.name fetch=[:]': 'A[lazy]+B[lazy]',
            '3 BagTeam static page10 sort members.contract.name fetch=[:]': 'A[lazy]+B[lazy] T=2',
            '3 BagTeam criteria list sort members.contract.name fetchArg=[:]': 'A[lazy]+B[lazy] T=2',
            '3 BagTeam finder sort members.contract.name fetch=[:]': 'A[lazy]+B[lazy]',
            '3 BagTeam criteria {join members.badge LEFT; order members.contract.name}': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam criteria {join members.badge; order members.contract.name}': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam detached join members.badge LEFT sort members.contract.name': 'A[a1,a2]+C[]+B[b1]',
            '3 BagTeam static list sort name fetch=[members.badge:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '3 ListTeam static list sort members.contract.name fetch=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static page10 sort members.contract.name fetch=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 ListTeam criteria list sort members.contract.name fetchArg=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 ListTeam finder sort members.contract.name fetch=[members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static list sort members.contract.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1]',
            '3 ListTeam static page10 sort members.contract.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1] T=2',
            '3 ListTeam criteria list sort members.contract.name fetchArg=[members.badge:INNER]': 'A[a1,a2]+B[b1] T=2',
            '3 ListTeam finder sort members.contract.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1]',
            '3 ListTeam static list sort members.contract.name fetch=[members.badge:join]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static page10 sort members.contract.name fetch=[members.badge:join]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 ListTeam criteria list sort members.contract.name fetchArg=[members.badge:join]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 ListTeam finder sort members.contract.name fetch=[members.badge:join]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static list sort members.contract.name fetch=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static page10 sort members.contract.name fetch=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 ListTeam criteria list sort members.contract.name fetchArg=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 ListTeam finder sort members.contract.name fetch=[members:LEFT, members.badge:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static list sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static page10 sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 ListTeam criteria list sort members.contract.name fetchArg=[members:LEFT]': 'A[a1,a2]+C[]+B[b1] T=3',
            '3 ListTeam finder sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static list sort members.contract.name fetch=[:]': 'A[lazy]+B[lazy]',
            '3 ListTeam static page10 sort members.contract.name fetch=[:]': 'A[lazy]+B[lazy] T=2',
            '3 ListTeam criteria list sort members.contract.name fetchArg=[:]': 'A[lazy]+B[lazy] T=2',
            '3 ListTeam finder sort members.contract.name fetch=[:]': 'A[lazy]+B[lazy]',
            '3 ListTeam criteria {join members.badge LEFT; order members.contract.name}': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam criteria {join members.badge; order members.contract.name}': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam detached join members.badge LEFT sort members.contract.name': 'A[a1,a2]+C[]+B[b1]',
            '3 ListTeam static list sort name fetch=[members.badge:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '5 {and {join club INNER; eq active}}': 'p1[club:lazy]+p5[club:lazy]',
            '5 {and {join club INNER; eq active}; team {fetchMode club SELECT}}': 'p1[club:lazy]+p5[club:lazy]',
            '5 {and {join club INNER; eq active}; team {fetchMode club JOIN}}': 'p1[club:fetched]+p5[club:fetched]',
            '5 {and {join club INNER; eq active}; team {select club}}': 'ERR:MissingPropertyException/MissingPropertyException',
            '5 {and {join club INNER; eq active}; team {join club}}': 'p1[club:fetched]+p5[club:fetched]',
            '5 {and {join club INNER; eq active}; team {join club LEFT}}': 'p1[club:fetched]+p5[club:fetched]',
            '5 {and {join club INNER; eq active}; team {like name}}': 'p1[club:lazy]+p5[club:lazy]',
            '5 {team {fetchMode club SELECT}; and {join club INNER; eq active}}': 'p1[club:lazy]+p5[club:lazy]',
            '5 {and {join club INNER; eq active}; fetchMode club SELECT}': 'p1[club:lazy]+p2[club:none]+p3[club:none]+p5[club:lazy]',
            '5 {and {join club INNER; eq active}; fetchMode team.club SELECT}': 'p1[club:lazy]+p5[club:lazy]',
            '5 count {and {join club INNER; eq active}; team {fetchMode club SELECT}}': '2',
            '5 {team {and {join club INNER; like name}}}': 'p1[club:lazy]+p2[club:none]+p4[club:lazy]+p5[club:lazy]',
            '5 {team {and {join club INNER; like name}}; fetchMode club SELECT}': 'p1[club:lazy]+p2[club:none]+p4[club:lazy]+p5[club:lazy]',
            '5 {and {join club INNER; eq active}; team {and {join club LEFT; like name}}}': 'p1[club:lazy]+p5[club:lazy]',
            '5 {and {join club INNER; eq active}; team {or {fetchMode club SELECT; like name}}}': 'p1[club:lazy]+p5[club:lazy]',
            '5 {and {join club INNER; eq active}; team {and {join club; like name}}}': 'p1[club:lazy]+p5[club:lazy]',
            '3 nested sort members.badge.name fetch=[members.badge:LEFT]': 'C[]+A[a1,a2]+B[b1]',
            '3 nested sort members.badge.name fetch=[members.badge:INNER]': 'A[a1,a2]+B[b1]',
            '3 nested List sort members.badge.name fetch=[members.badge:LEFT]': 'C[]+A[a1,a2]+B[b1]',
            '3 nested criteria {join members.badge LEFT; order members.badge.name}': 'C[]+A[a1,a2]+B[b1]',
            '5 {eq active}': 'p1[club:lazy]+p2[club:none]+p3[club:none]+p5[club:lazy]',
            '7 BagTeam static list sort name order GString desc fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 BagTeam static list sort name order String desc fetch=[members:join]': 'C[]+B[b1]+A[a1,a2]',
            '7 BagTeam static page2 sort name order GString desc fetch=[members:join]': 'A[a1,a2]+B[b1] T=3',
            '7 BagTeam static list sort name order GString desc fetch=[members:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '7 BagTeam static list sort name order String desc fetch=[members:LEFT]': 'C[]+B[b1]+A[a1,a2]',
            '7 BagTeam static page2 sort name order GString desc fetch=[members:LEFT]': 'A[a1,a2]+B[b1] T=3',
            '7 BagTeam static list sort name order GString desc fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '7 BagTeam static list sort name order String desc fetch=[:]': 'C[lazy]+B[lazy]+A[lazy]',
            '7 BagTeam static page2 sort name order GString desc fetch=[:]': 'A[lazy]+B[lazy] T=3',
            '7 BagTeam criteria list sort name order GString desc': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam finder sort name order GString desc': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam findAllWhere sort name order GString desc fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam static list sort name order GString asc fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 BagTeam static list sort name order String asc fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 BagTeam static page2 sort name order GString asc fetch=[members:join]': 'A[a1,a2]+B[b1] T=3',
            '7 BagTeam static list sort name order GString asc fetch=[members:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '7 BagTeam static list sort name order String asc fetch=[members:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '7 BagTeam static page2 sort name order GString asc fetch=[members:LEFT]': 'A[a1,a2]+B[b1] T=3',
            '7 BagTeam static list sort name order GString asc fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '7 BagTeam static list sort name order String asc fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '7 BagTeam static page2 sort name order GString asc fetch=[:]': 'A[lazy]+B[lazy] T=3',
            '7 BagTeam criteria list sort name order GString asc': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam finder sort name order GString asc': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam findAllWhere sort name order GString asc fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam static list sort name order GString DESC fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 BagTeam static list sort name order String DESC fetch=[members:join]': 'C[]+B[b1]+A[a1,a2]',
            '7 BagTeam static page2 sort name order GString DESC fetch=[members:join]': 'A[a1,a2]+B[b1] T=3',
            '7 BagTeam static list sort name order GString DESC fetch=[members:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '7 BagTeam static list sort name order String DESC fetch=[members:LEFT]': 'C[]+B[b1]+A[a1,a2]',
            '7 BagTeam static page2 sort name order GString DESC fetch=[members:LEFT]': 'A[a1,a2]+B[b1] T=3',
            '7 BagTeam static list sort name order GString DESC fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '7 BagTeam static list sort name order String DESC fetch=[:]': 'C[lazy]+B[lazy]+A[lazy]',
            '7 BagTeam static page2 sort name order GString DESC fetch=[:]': 'A[lazy]+B[lazy] T=3',
            '7 BagTeam criteria list sort name order GString DESC': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam finder sort name order GString DESC': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam findAllWhere sort name order GString DESC fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam static list sort name order GString other fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 BagTeam static list sort name order String other fetch=[members:join]': 'ERR:IllegalArgumentException/IllegalArgumentException',
            '7 BagTeam static page2 sort name order GString other fetch=[members:join]': 'A[a1,a2]+B[b1] T=3',
            '7 BagTeam static list sort name order GString other fetch=[members:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '7 BagTeam static list sort name order String other fetch=[members:LEFT]': 'ERR:IllegalArgumentException/IllegalArgumentException',
            '7 BagTeam static page2 sort name order GString other fetch=[members:LEFT]': 'A[a1,a2]+B[b1] T=3',
            '7 BagTeam static list sort name order GString other fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '7 BagTeam static list sort name order String other fetch=[:]': 'ERR:IllegalArgumentException/IllegalArgumentException',
            '7 BagTeam static page2 sort name order GString other fetch=[:]': 'A[lazy]+B[lazy] T=3',
            '7 BagTeam criteria list sort name order GString other': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam finder sort name order GString other': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam findAllWhere sort name order GString other fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 BagTeam static list sort GString name fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static list sort name order GString desc fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static list sort name order String desc fetch=[members:join]': 'C[]+B[b1]+A[a1,a2]',
            '7 ListTeam static page2 sort name order GString desc fetch=[members:join]': 'A[a1,a2]+B[b1] T=3',
            '7 ListTeam static list sort name order GString desc fetch=[members:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static list sort name order String desc fetch=[members:LEFT]': 'C[]+B[b1]+A[a1,a2]',
            '7 ListTeam static page2 sort name order GString desc fetch=[members:LEFT]': 'A[a1,a2]+B[b1] T=3',
            '7 ListTeam static list sort name order GString desc fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '7 ListTeam static list sort name order String desc fetch=[:]': 'C[lazy]+B[lazy]+A[lazy]',
            '7 ListTeam static page2 sort name order GString desc fetch=[:]': 'A[lazy]+B[lazy] T=3',
            '7 ListTeam criteria list sort name order GString desc': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam finder sort name order GString desc': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam findAllWhere sort name order GString desc fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam static list sort name order GString asc fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static list sort name order String asc fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static page2 sort name order GString asc fetch=[members:join]': 'A[a1,a2]+B[b1] T=3',
            '7 ListTeam static list sort name order GString asc fetch=[members:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static list sort name order String asc fetch=[members:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static page2 sort name order GString asc fetch=[members:LEFT]': 'A[a1,a2]+B[b1] T=3',
            '7 ListTeam static list sort name order GString asc fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '7 ListTeam static list sort name order String asc fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '7 ListTeam static page2 sort name order GString asc fetch=[:]': 'A[lazy]+B[lazy] T=3',
            '7 ListTeam criteria list sort name order GString asc': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam finder sort name order GString asc': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam findAllWhere sort name order GString asc fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam static list sort name order GString DESC fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static list sort name order String DESC fetch=[members:join]': 'C[]+B[b1]+A[a1,a2]',
            '7 ListTeam static page2 sort name order GString DESC fetch=[members:join]': 'A[a1,a2]+B[b1] T=3',
            '7 ListTeam static list sort name order GString DESC fetch=[members:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static list sort name order String DESC fetch=[members:LEFT]': 'C[]+B[b1]+A[a1,a2]',
            '7 ListTeam static page2 sort name order GString DESC fetch=[members:LEFT]': 'A[a1,a2]+B[b1] T=3',
            '7 ListTeam static list sort name order GString DESC fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '7 ListTeam static list sort name order String DESC fetch=[:]': 'C[lazy]+B[lazy]+A[lazy]',
            '7 ListTeam static page2 sort name order GString DESC fetch=[:]': 'A[lazy]+B[lazy] T=3',
            '7 ListTeam criteria list sort name order GString DESC': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam finder sort name order GString DESC': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam findAllWhere sort name order GString DESC fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam static list sort name order GString other fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static list sort name order String other fetch=[members:join]': 'ERR:IllegalArgumentException/IllegalArgumentException',
            '7 ListTeam static page2 sort name order GString other fetch=[members:join]': 'A[a1,a2]+B[b1] T=3',
            '7 ListTeam static list sort name order GString other fetch=[members:LEFT]': 'A[a1,a2]+B[b1]+C[]',
            '7 ListTeam static list sort name order String other fetch=[members:LEFT]': 'ERR:IllegalArgumentException/IllegalArgumentException',
            '7 ListTeam static page2 sort name order GString other fetch=[members:LEFT]': 'A[a1,a2]+B[b1] T=3',
            '7 ListTeam static list sort name order GString other fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '7 ListTeam static list sort name order String other fetch=[:]': 'ERR:IllegalArgumentException/IllegalArgumentException',
            '7 ListTeam static page2 sort name order GString other fetch=[:]': 'A[lazy]+B[lazy] T=3',
            '7 ListTeam criteria list sort name order GString other': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam finder sort name order GString other': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam findAllWhere sort name order GString other fetch LEFT': 'ERR:ClassCastException/ClassCastException',
            '7 ListTeam static list sort GString name fetch=[members:join]': 'A[a1,a2]+B[b1]+C[]',
    ]

    private final Map<String, Closure> calls = [:]

    void setupSpec() {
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

    /**
     * A bag is loaded after the query, so a page goes through the rows of the trophies and the total counts them. A
     * static {@code list} that fetches a collection lists each team once, as with Hibernate 5 on 7.0.x (f3e134d2445),
     * which takes the teams of a page from those rows: the first page of two rows holds team A once, the next one
     * team B. A criteria list keeps a team for each row, as with Hibernate 5. 8.0.x (847e06d5f92) listed the teams of
     * the static list with each member once for each trophy, {@code A[a1,a1,a2,a2]+B[b1] T=2}, and with a join type
     * in the fetch argument fetched nothing, {@code A[lazy]+A[lazy] T=3}.
     */
    void 'a page that fetches the members and sorts by the trophies: #key'() {
        given:
        calls1()

        expect: 'on 8.0.x a join type and the fetch argument of a criteria list fetched nothing; a bag is loaded after the query, so its page goes through the rows of the trophies and the total counts them, and a static list lists each team of those rows once'
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('1 ')
    }

    /**
     * The static {@code list} of the review, without an offset: team A has two trophies and team B one, so the first
     * page of two rows of the sort by the names of the trophies holds team A once, with both of its members, and the
     * total counts the three rows, as the rows of the same list with {@code offset: 0} above. GORM for Hibernate 5 lists
     * each team of those rows once as well (the specification of the same name of its module), but its sort joins the
     * trophies with a left join, which keeps team C, a team without trophies, so its first page holds team C and team
     * A, and its total counts four rows. 8.0.x (847e06d5f92) listed team A once for each row and left its members to be
     * read for the join type, {@code A[lazy]+A[lazy] T=3}, and held each member once for each trophy for the fetch
     * mode, {@code A[a1,a1,a2,a2]+B[b1] T=2}.
     *
     * <p>A join type for a path that names something else than associations, as {@code members.bogus} or
     * {@code members.name}, fetches nothing, and the list is the list without it: the pages go through the rows of the
     * sort, A and A, then B, with a total of 3, and the list without {@code max} holds A, A and B, with the members left
     * to be read, also when the list sorts by the names of the members, whose inner join leaves team C out. That is the
     * list of 8.0.x (847e06d5f92). GORM for Hibernate 5 joins the trophies or the members of such a sort with a left
     * join, which keeps team C, so its pages count 4 and its list without {@code max} holds C, A, A and B. At
     * 8019e003ff0 such a path counted as a fetch of the members, so that the list held each team once, A, then B, and
     * with the sort by the names of the members its join type made the join of the sort a left join, which listed team
     * C and counted 4.
     */
    void 'the static list #arguments of the teams with the members as a bag reads #expected'() {
        expect:
        attempt { show(RequestedJoinSortedPageBagTeam.list(arguments)) } == expected

        where:
        arguments                                                           || expected
        [max: 2, sort: 'trophies.name', fetch: [members: JoinType.LEFT]]   || 'A[a1,a2] T=3'
        [max: 2, sort: 'trophies.name', fetch: [members: 'join']]          || 'A[a1,a2] T=3'
        [max: 2, sort: 'trophies.name', fetch: ['members.bogus': JoinType.LEFT]]            || 'A[lazy]+A[lazy] T=3'
        [max: 2, offset: 2, sort: 'trophies.name', fetch: ['members.bogus': JoinType.LEFT]] || 'B[lazy] T=3'
        [sort: 'trophies.name', fetch: ['members.bogus': JoinType.LEFT]]                    || 'A[lazy]+A[lazy]+B[lazy]'
        [max: 2, sort: 'trophies.name', fetch: ['members.name': JoinType.LEFT]]             || 'A[lazy]+A[lazy] T=3'
        [max: 2, offset: 2, sort: 'trophies.name', fetch: ['members.name': JoinType.LEFT]]  || 'B[lazy] T=3'
        [sort: 'trophies.name', fetch: ['members.name': JoinType.LEFT]]                     || 'A[lazy]+A[lazy]+B[lazy]'
        [max: 2, sort: 'trophies.name']                                                     || 'A[lazy]+A[lazy] T=3'
        [max: 2, offset: 2, sort: 'trophies.name']                                          || 'B[lazy] T=3'
        [sort: 'trophies.name']                                                             || 'A[lazy]+A[lazy]+B[lazy]'
        [max: 2, sort: 'members.name', fetch: ['members.bogus': JoinType.LEFT]]             || 'A[lazy]+A[lazy] T=3'
        [max: 2, offset: 2, sort: 'members.name', fetch: ['members.bogus': JoinType.LEFT]]  || 'B[lazy] T=3'
        [sort: 'members.name', fetch: ['members.bogus': JoinType.LEFT]]                     || 'A[lazy]+A[lazy]+B[lazy]'
        [max: 2, sort: 'members.name']                                                      || 'A[lazy]+A[lazy] T=3'
        [max: 2, offset: 2, sort: 'members.name']                                           || 'B[lazy] T=3'
        [sort: 'members.name']                                                              || 'A[lazy]+A[lazy]+B[lazy]'
    }

    /**
     * A join type for {@code author.name}, a property of the author and no association, next to a sort by the name of
     * the author. The book It has the author King, Emma the author Austen, and Anonymous none; the author Orphan has no
     * book. A detached criteria, a where query and a criteria query list the books of the list without the join type,
     * for each join type, as GORM for Hibernate 5 does: an association that only the sort joins is joined with a left
     * join, which keeps Anonymous, and a join type for a property of the author changes nothing. The rows of
     * {@code join('author', ...)} join the association itself, which the sort uses, and fetch the author: a left join
     * keeps Anonymous, an inner join leaves it out, and a right join lists {@code null} for Orphan, as on 8.0.x and with
     * Hibernate 5.
     *
     * <p>8.0.x (847e06d5f92) failed each call with {@code join('author.name', ...)} with a {@code SemanticException},
     * as the name of the author is not joinable. At 1bc7c2f1068 the join type of the path decided the join of the sort
     * in each form: a left join kept Anonymous, and a right join listed {@code null} for Orphan, except in the where
     * query, whose criterion on the title leaves that row out. The author is left to be read in every row without
     * {@code join('author', ...)}, as by the list without a join type on 8.0.x; Hibernate 5 loads it through the join of
     * the sort.</p>
     */
    void 'the books of #call read #expected'() {
        expect:
        attempt { books(query.call()) } == expected

        where:
        call                                                                          | query                                                                                                                  || expected
        'new DetachedCriteria(Book).join(author.name, LEFT).sort(author.name)'        | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.name', JoinType.LEFT).sort('author.name').list() }    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { }.join(author.name, LEFT).sort(author.name)'                    | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.name', JoinType.LEFT).sort('author.name').list() }  || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author.name, LEFT); order(author.name) }'  | { RequestedJoinSortedPageBook.createCriteria().list { join('author.name', JoinType.LEFT); order('author.name') } }     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author.name, INNER).sort(author.name)'       | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.name', JoinType.INNER).sort('author.name').list() }   || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { }.join(author.name, INNER).sort(author.name)'                   | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.name', JoinType.INNER).sort('author.name').list() } || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author.name, INNER); order(author.name) }' | { RequestedJoinSortedPageBook.createCriteria().list { join('author.name', JoinType.INNER); order('author.name') } }    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author.name, RIGHT).sort(author.name)'       | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.name', JoinType.RIGHT).sort('author.name').list() }   || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { }.join(author.name, RIGHT).sort(author.name)'                   | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.name', JoinType.RIGHT).sort('author.name').list() } || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author.name, RIGHT); order(author.name) }' | { RequestedJoinSortedPageBook.createCriteria().list { join('author.name', JoinType.RIGHT); order('author.name') } }    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).sort(author.name)'                                | { new DetachedCriteria(RequestedJoinSortedPageBook).sort('author.name').list() }                                       || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { }.sort(author.name)'                                            | { RequestedJoinSortedPageBook.where { title ==~ '%' }.sort('author.name').list() }                                     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { order(author.name) }'                           | { RequestedJoinSortedPageBook.createCriteria().list { order('author.name') } }                                         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author, LEFT).sort(author.name)'             | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author', JoinType.LEFT).sort('author.name').list() }         || 'Anonymous[none]+Emma[Austen]+It[King]'
        'new DetachedCriteria(Book).join(author, INNER).sort(author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author', JoinType.INNER).sort('author.name').list() }        || 'Emma[Austen]+It[King]'
        'new DetachedCriteria(Book).join(author, RIGHT).sort(author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author', JoinType.RIGHT).sort('author.name').list() }        || 'Emma[Austen]+It[King]+null'
    }

    /**
     * A join type for {@code author.name} in the {@code fetch} argument of a list, next to a sort by the name of the
     * author, with the books and the authors of the feature above. A detached criteria, a where query, a dynamic
     * finder, {@code findAllWhere} and the {@code list} of a criteria query list the books of the list without the join
     * type, for each join type, as GORM for Hibernate 5 does: an association that only the sort joins is joined with a
     * left join, which keeps Anonymous, and a right join adds no row for Orphan. The criterion of
     * {@code findAllWhere([author: null])} keeps Anonymous alone, so the list holds Anonymous, and it would show a join
     * type that decided the join of the sort: an inner join would list nothing, and a right join {@code null} for the
     * row of Orphan, whose book columns are empty and so match the criterion, in place of Anonymous.
     *
     * <p>8.0.x (847e06d5f92) failed each call with a join type with a {@code SemanticException}, as the name of the
     * author is not joinable, except the {@code list} of a criteria query, which ignored its {@code fetch} argument and
     * listed Emma and It for each join type. At 1bc7c2f1068 the join type decided the join of the sort: a left join
     * kept Anonymous in each form, and a right join listed {@code null} for Orphan in the detached criteria, the
     * criteria query and {@code findAllWhere}; the criterion on the title of the where query and of the dynamic finder
     * leaves that row out. The author is left to be read, as by the list without a join type on 8.0.x; Hibernate 5
     * loads it through the join of the sort.</p>
     */
    void 'the books of the list #call read #expected'() {
        expect:
        attempt { books(query.call()) } == expected

        where:
        call                                                                                  | query                                                                                                                       || expected
        'new DetachedCriteria(Book).list(fetch: [author.name: LEFT], sort: author.name)'      | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.name': JoinType.LEFT], sort: 'author.name') }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { }.list(fetch: [author.name: LEFT], sort: author.name)'                  | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.name': JoinType.LEFT], sort: 'author.name') }    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author.name: LEFT], sort: author.name])'         | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.name': JoinType.LEFT], sort: 'author.name']) }       || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author.name: LEFT], sort: author.name])'  | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.name': JoinType.LEFT], sort: 'author.name']) }  || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author.name: LEFT], sort: author.name) { }'       | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.name': JoinType.LEFT], sort: 'author.name') { } }       || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author.name: INNER], sort: author.name)'     | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.name': JoinType.INNER], sort: 'author.name') }     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { }.list(fetch: [author.name: INNER], sort: author.name)'                 | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.name': JoinType.INNER], sort: 'author.name') }   || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author.name: INNER], sort: author.name])'        | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.name': JoinType.INNER], sort: 'author.name']) }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author.name: INNER], sort: author.name])' | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.name': JoinType.INNER], sort: 'author.name']) } || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author.name: INNER], sort: author.name) { }'      | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.name': JoinType.INNER], sort: 'author.name') { } }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author.name: RIGHT], sort: author.name)'     | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.name': JoinType.RIGHT], sort: 'author.name') }     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { }.list(fetch: [author.name: RIGHT], sort: author.name)'                 | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.name': JoinType.RIGHT], sort: 'author.name') }   || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author.name: RIGHT], sort: author.name])'        | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.name': JoinType.RIGHT], sort: 'author.name']) }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author.name: RIGHT], sort: author.name])' | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.name': JoinType.RIGHT], sort: 'author.name']) } || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author.name: RIGHT], sort: author.name) { }'      | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.name': JoinType.RIGHT], sort: 'author.name') { } }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(sort: author.name)'                                  | { new DetachedCriteria(RequestedJoinSortedPageBook).list(sort: 'author.name') }                                             || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { }.list(sort: author.name)'                                              | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(sort: 'author.name') }                                           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [sort: author.name])'                                     | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [sort: 'author.name']) }                                              || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [sort: author.name])'                              | { RequestedJoinSortedPageBook.findAllWhere([author: null], [sort: 'author.name']) }                                         || 'Anonymous[none]'
        'Book.createCriteria().list(sort: author.name) { }'                                   | { RequestedJoinSortedPageBook.createCriteria().list(sort: 'author.name') { } }                                              || 'Anonymous[none]+Emma[lazy]+It[lazy]'
    }

    /**
     * A join type for a path with an empty name, {@code author.}, {@code .author} or {@code author..name}, next to a
     * sort by the name of the author, with the books and the authors of the features above, in a detached criteria, a
     * where query with and without a criterion and a criteria query, next to the same calls with
     * {@code join('author', ...)} and without a join type that those features do not have. For {@code author.}, the
     * join type decides the join of the sort in each form, as on 8.0.x (847e06d5f92), which this change leaves as it
     * is: a left join keeps Anonymous, an inner join leaves it out, and a right join lists {@code null} for Orphan,
     * except in the where query whose criterion on the title leaves that row out. GORM for Hibernate 5 differs from
     * these values, as it does from 8.0.x, in the detached criteria and the where queries: they keep Anonymous for each
     * join type, as it joins the author for such a path, looks the join type up under the name of the author, which has
     * none, and so joins the author with a left join, which the sort uses. Its criteria query joins the author with the
     * join type, as here. {@code .author} and {@code author..name} name no association, so each form lists the books of
     * the sort alone for each join type, as with Hibernate 5, which joins the author with a left join and so keeps
     * Anonymous. {@code join('author', ...)} joins and fetches the author itself.
     *
     * <p>8.0.x read {@code author..name} as the author: a left join kept Anonymous in each form, and a right join
     * listed {@code null} for Orphan except in the where query with a criterion on the title. The author is left to be
     * read in every row without {@code join('author', ...)}; Hibernate 5 loads it through the join of the sort.</p>
     */
    void 'the books of the join #call read #expected'() {
        expect:
        attempt { books(query.call()) } == expected

        where:
        call                                                                           | query                                                                                                                   || expected
        'new DetachedCriteria(Book).join(author., LEFT).sort(author.name)'             | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.', JoinType.LEFT).sort('author.name').list() }         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(author., LEFT).sort(author.name)'             | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.', JoinType.LEFT).sort('author.name').list() }       || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(author., LEFT).sort(author.name)'                          | { RequestedJoinSortedPageBook.where {}.join('author.', JoinType.LEFT).sort('author.name').list() }                      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author., LEFT); order(author.name) }'       | { RequestedJoinSortedPageBook.createCriteria().list { join('author.', JoinType.LEFT); order('author.name') } }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author., INNER).sort(author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.', JoinType.INNER).sort('author.name').list() }        || 'Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(author., INNER).sort(author.name)'            | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.', JoinType.INNER).sort('author.name').list() }      || 'Emma[lazy]+It[lazy]'
        'Book.where {}.join(author., INNER).sort(author.name)'                         | { RequestedJoinSortedPageBook.where {}.join('author.', JoinType.INNER).sort('author.name').list() }                     || 'Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author., INNER); order(author.name) }'      | { RequestedJoinSortedPageBook.createCriteria().list { join('author.', JoinType.INNER); order('author.name') } }         || 'Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author., RIGHT).sort(author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.', JoinType.RIGHT).sort('author.name').list() }        || 'Emma[lazy]+It[lazy]+null'
        'Book.where { title ==~ % }.join(author., RIGHT).sort(author.name)'            | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.', JoinType.RIGHT).sort('author.name').list() }      || 'Emma[lazy]+It[lazy]'
        'Book.where {}.join(author., RIGHT).sort(author.name)'                         | { RequestedJoinSortedPageBook.where {}.join('author.', JoinType.RIGHT).sort('author.name').list() }                     || 'Emma[lazy]+It[lazy]+null'
        'Book.createCriteria().list { join(author., RIGHT); order(author.name) }'      | { RequestedJoinSortedPageBook.createCriteria().list { join('author.', JoinType.RIGHT); order('author.name') } }         || 'Emma[lazy]+It[lazy]+null'
        'new DetachedCriteria(Book).join(.author, LEFT).sort(author.name)'             | { new DetachedCriteria(RequestedJoinSortedPageBook).join('.author', JoinType.LEFT).sort('author.name').list() }         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(.author, LEFT).sort(author.name)'             | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('.author', JoinType.LEFT).sort('author.name').list() }       || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(.author, LEFT).sort(author.name)'                          | { RequestedJoinSortedPageBook.where {}.join('.author', JoinType.LEFT).sort('author.name').list() }                      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(.author, LEFT); order(author.name) }'       | { RequestedJoinSortedPageBook.createCriteria().list { join('.author', JoinType.LEFT); order('author.name') } }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(.author, INNER).sort(author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).join('.author', JoinType.INNER).sort('author.name').list() }        || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(.author, INNER).sort(author.name)'            | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('.author', JoinType.INNER).sort('author.name').list() }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(.author, INNER).sort(author.name)'                         | { RequestedJoinSortedPageBook.where {}.join('.author', JoinType.INNER).sort('author.name').list() }                     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(.author, INNER); order(author.name) }'      | { RequestedJoinSortedPageBook.createCriteria().list { join('.author', JoinType.INNER); order('author.name') } }         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(.author, RIGHT).sort(author.name)'            | { new DetachedCriteria(RequestedJoinSortedPageBook).join('.author', JoinType.RIGHT).sort('author.name').list() }        || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(.author, RIGHT).sort(author.name)'            | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('.author', JoinType.RIGHT).sort('author.name').list() }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(.author, RIGHT).sort(author.name)'                         | { RequestedJoinSortedPageBook.where {}.join('.author', JoinType.RIGHT).sort('author.name').list() }                     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(.author, RIGHT); order(author.name) }'      | { RequestedJoinSortedPageBook.createCriteria().list { join('.author', JoinType.RIGHT); order('author.name') } }         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author..name, LEFT).sort(author.name)'        | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author..name', JoinType.LEFT).sort('author.name').list() }    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(author..name, LEFT).sort(author.name)'        | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author..name', JoinType.LEFT).sort('author.name').list() }  || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(author..name, LEFT).sort(author.name)'                     | { RequestedJoinSortedPageBook.where {}.join('author..name', JoinType.LEFT).sort('author.name').list() }                 || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author..name, LEFT); order(author.name) }'  | { RequestedJoinSortedPageBook.createCriteria().list { join('author..name', JoinType.LEFT); order('author.name') } }     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author..name, INNER).sort(author.name)'       | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author..name', JoinType.INNER).sort('author.name').list() }   || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(author..name, INNER).sort(author.name)'       | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author..name', JoinType.INNER).sort('author.name').list() } || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(author..name, INNER).sort(author.name)'                    | { RequestedJoinSortedPageBook.where {}.join('author..name', JoinType.INNER).sort('author.name').list() }                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author..name, INNER); order(author.name) }' | { RequestedJoinSortedPageBook.createCriteria().list { join('author..name', JoinType.INNER); order('author.name') } }    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author..name, RIGHT).sort(author.name)'       | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author..name', JoinType.RIGHT).sort('author.name').list() }   || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(author..name, RIGHT).sort(author.name)'       | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author..name', JoinType.RIGHT).sort('author.name').list() } || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(author..name, RIGHT).sort(author.name)'                    | { RequestedJoinSortedPageBook.where {}.join('author..name', JoinType.RIGHT).sort('author.name').list() }                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author..name, RIGHT); order(author.name) }' | { RequestedJoinSortedPageBook.createCriteria().list { join('author..name', JoinType.RIGHT); order('author.name') } }    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(author, LEFT).sort(author.name)'              | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author', JoinType.LEFT).sort('author.name').list() }        || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.where {}.join(author, LEFT).sort(author.name)'                           | { RequestedJoinSortedPageBook.where {}.join('author', JoinType.LEFT).sort('author.name').list() }                       || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.createCriteria().list { join(author, LEFT); order(author.name) }'        | { RequestedJoinSortedPageBook.createCriteria().list { join('author', JoinType.LEFT); order('author.name') } }           || 'Anonymous[none]+Emma[Austen]+It[King]'
        'Book.where { title ==~ % }.join(author, INNER).sort(author.name)'             | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author', JoinType.INNER).sort('author.name').list() }       || 'Emma[Austen]+It[King]'
        'Book.where {}.join(author, INNER).sort(author.name)'                          | { RequestedJoinSortedPageBook.where {}.join('author', JoinType.INNER).sort('author.name').list() }                      || 'Emma[Austen]+It[King]'
        'Book.createCriteria().list { join(author, INNER); order(author.name) }'       | { RequestedJoinSortedPageBook.createCriteria().list { join('author', JoinType.INNER); order('author.name') } }          || 'Emma[Austen]+It[King]'
        'Book.where { title ==~ % }.join(author, RIGHT).sort(author.name)'             | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author', JoinType.RIGHT).sort('author.name').list() }       || 'Emma[Austen]+It[King]'
        'Book.where {}.join(author, RIGHT).sort(author.name)'                          | { RequestedJoinSortedPageBook.where {}.join('author', JoinType.RIGHT).sort('author.name').list() }                      || 'Emma[Austen]+It[King]+null'
        'Book.createCriteria().list { join(author, RIGHT); order(author.name) }'       | { RequestedJoinSortedPageBook.createCriteria().list { join('author', JoinType.RIGHT); order('author.name') } }          || 'Emma[Austen]+It[King]+null'
        'Book.where {}.sort(author.name)'                                              | { RequestedJoinSortedPageBook.where {}.sort('author.name').list() }                                                     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
    }

    /**
     * A join type for a path with an empty name in the {@code fetch} argument of a list, next to a sort by the name of
     * the author, with the books and the authors of the features above, next to the same lists with {@code author} and
     * without a join type that those features do not have. For {@code author.}, the join type decides the join of the
     * sort in a detached criteria, a where query and a dynamic finder, as on 8.0.x, which this change leaves as it is:
     * an inner join leaves Anonymous out, and a right join lists {@code null} for Orphan in the detached criteria. GORM
     * for Hibernate 5 differs from these values, as it does from 8.0.x: it keeps Anonymous for each join type, as it
     * joins the author with a left join there, see the feature above. {@code findAllWhere} and the {@code list} of a
     * criteria query join the author with the join type, as with Hibernate 5: {@code findAllWhere([author: null])}
     * lists Anonymous for a left join, nothing for an inner join and {@code null} for the row of Orphan, whose book
     * columns are empty, for a right join, and the list of a criteria query keeps Anonymous for a left join, leaves it
     * out for an inner join and lists {@code null} for Orphan for a right join. {@code findWhere} returns the first
     * book of that query, as on 8.0.x and with Hibernate 5: Anonymous for {@code [author: null]} and a left join, and
     * {@code null} for an inner and a right join, Emma for {@code [title: 'Emma']} and an inner join, with the author
     * left to be read, where Hibernate 5 fetches it, and {@code null} for {@code [title: 'Anonymous']} and an inner or
     * a right join. A static {@code list} leaves a path that ends with a dot out, as a path that names no association,
     * and lists the books of the list without the join type, Anonymous, Emma and It, for each join type; Hibernate 5
     * joins the author with the join type there, so it leaves Anonymous out for an inner and a right join.
     * {@code .author} and {@code author..name} name no association: each form lists the books of the list without the
     * join type, as with Hibernate 5, whose sort joins the author with a left join and so keeps Anonymous. With
     * {@code author}, a right join lists {@code null} for Orphan in the detached criteria, the list of a criteria query
     * and the static {@code list}, where the static {@code list} of Hibernate 5 lists Emma and It, as in
     * {@code RequestedJoinPageTotalSpec}, and {@code findAllWhere} lists nothing, where Hibernate 5 lists {@code null}
     * for the row of Orphan.
     *
     * <p>8.0.x (847e06d5f92) read {@code author..name} as the author: a left join kept Anonymous in the detached
     * criteria, the where query and the dynamic finder, and {@code findAllWhere} listed it, and a right join listed
     * {@code null} for Orphan in the detached criteria and {@code findAllWhere}. The list of a criteria query and the
     * static {@code list} ignored the join type of their {@code fetch} argument there, also for {@code author}, and
     * listed Emma and It.</p>
     */
    void 'the books of the fetch argument #call read #expected'() {
        expect:
        attempt { books(query.call()) } == expected

        where:
        call                                                                                   | query                                                                                                                        || expected
        'new DetachedCriteria(Book).list(fetch: [author.: LEFT], sort: author.name)'           | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.': JoinType.LEFT], sort: 'author.name') }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [author.: LEFT], sort: author.name)'           | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.': JoinType.LEFT], sort: 'author.name') }         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author.: LEFT], sort: author.name])'              | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.': JoinType.LEFT], sort: 'author.name']) }            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author.: LEFT], sort: author.name])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.': JoinType.LEFT], sort: 'author.name']) }       || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author.: LEFT], sort: author.name) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.': JoinType.LEFT], sort: 'author.name') { } }            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [author.: LEFT], sort: author.name)'                                 | { RequestedJoinSortedPageBook.list(fetch: ['author.': JoinType.LEFT], sort: 'author.name') }                                 || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author.: INNER], sort: author.name)'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.': JoinType.INNER], sort: 'author.name') }          || 'Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [author.: INNER], sort: author.name)'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.': JoinType.INNER], sort: 'author.name') }        || 'Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author.: INNER], sort: author.name])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.': JoinType.INNER], sort: 'author.name']) }           || 'Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author.: INNER], sort: author.name])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.': JoinType.INNER], sort: 'author.name']) }      || ''
        'Book.createCriteria().list(fetch: [author.: INNER], sort: author.name) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.': JoinType.INNER], sort: 'author.name') { } }           || 'Emma[lazy]+It[lazy]'
        'Book.list(fetch: [author.: INNER], sort: author.name)'                                | { RequestedJoinSortedPageBook.list(fetch: ['author.': JoinType.INNER], sort: 'author.name') }                                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author.: RIGHT], sort: author.name)'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.': JoinType.RIGHT], sort: 'author.name') }          || 'Emma[lazy]+It[lazy]+null'
        'Book.where { title ==~ % }.list(fetch: [author.: RIGHT], sort: author.name)'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.': JoinType.RIGHT], sort: 'author.name') }        || 'Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author.: RIGHT], sort: author.name])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.': JoinType.RIGHT], sort: 'author.name']) }           || 'Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author.: RIGHT], sort: author.name])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.': JoinType.RIGHT], sort: 'author.name']) }      || 'null'
        'Book.createCriteria().list(fetch: [author.: RIGHT], sort: author.name) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.': JoinType.RIGHT], sort: 'author.name') { } }           || 'Emma[lazy]+It[lazy]+null'
        'Book.list(fetch: [author.: RIGHT], sort: author.name)'                                | { RequestedJoinSortedPageBook.list(fetch: ['author.': JoinType.RIGHT], sort: 'author.name') }                                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findWhere([author: null], [fetch: [author.: LEFT], sort: author.name])' | { [RequestedJoinSortedPageBook.findWhere([author: null], [fetch: ['author.': JoinType.LEFT], sort: 'author.name'])] } || 'Anonymous[none]'
        'Book.findWhere([author: null], [fetch: [author.: INNER], sort: author.name])' | { [RequestedJoinSortedPageBook.findWhere([author: null], [fetch: ['author.': JoinType.INNER], sort: 'author.name'])] } || 'null'
        'Book.findWhere([author: null], [fetch: [author.: RIGHT], sort: author.name])' | { [RequestedJoinSortedPageBook.findWhere([author: null], [fetch: ['author.': JoinType.RIGHT], sort: 'author.name'])] } || 'null'
        'Book.findWhere([title: Emma], [fetch: [author.: INNER], sort: author.name])' | { [RequestedJoinSortedPageBook.findWhere([title: 'Emma'], [fetch: ['author.': JoinType.INNER], sort: 'author.name'])] } || 'Emma[lazy]'
        'Book.findWhere([title: Anonymous], [fetch: [author.: INNER], sort: author.name])' | { [RequestedJoinSortedPageBook.findWhere([title: 'Anonymous'], [fetch: ['author.': JoinType.INNER], sort: 'author.name'])] } || 'null'
        'Book.findWhere([title: Anonymous], [fetch: [author.: RIGHT], sort: author.name])' | { [RequestedJoinSortedPageBook.findWhere([title: 'Anonymous'], [fetch: ['author.': JoinType.RIGHT], sort: 'author.name'])] } || 'null'
        'new DetachedCriteria(Book).list(fetch: [.author: LEFT], sort: author.name)'           | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['.author': JoinType.LEFT], sort: 'author.name') }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [.author: LEFT], sort: author.name)'           | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['.author': JoinType.LEFT], sort: 'author.name') }         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [.author: LEFT], sort: author.name])'              | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['.author': JoinType.LEFT], sort: 'author.name']) }            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [.author: LEFT], sort: author.name])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['.author': JoinType.LEFT], sort: 'author.name']) }       || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [.author: LEFT], sort: author.name) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['.author': JoinType.LEFT], sort: 'author.name') { } }            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [.author: LEFT], sort: author.name)'                                 | { RequestedJoinSortedPageBook.list(fetch: ['.author': JoinType.LEFT], sort: 'author.name') }                                 || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [.author: INNER], sort: author.name)'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['.author': JoinType.INNER], sort: 'author.name') }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [.author: INNER], sort: author.name)'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['.author': JoinType.INNER], sort: 'author.name') }        || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [.author: INNER], sort: author.name])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['.author': JoinType.INNER], sort: 'author.name']) }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [.author: INNER], sort: author.name])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['.author': JoinType.INNER], sort: 'author.name']) }      || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [.author: INNER], sort: author.name) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['.author': JoinType.INNER], sort: 'author.name') { } }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [.author: INNER], sort: author.name)'                                | { RequestedJoinSortedPageBook.list(fetch: ['.author': JoinType.INNER], sort: 'author.name') }                                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [.author: RIGHT], sort: author.name)'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['.author': JoinType.RIGHT], sort: 'author.name') }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [.author: RIGHT], sort: author.name)'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['.author': JoinType.RIGHT], sort: 'author.name') }        || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [.author: RIGHT], sort: author.name])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['.author': JoinType.RIGHT], sort: 'author.name']) }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [.author: RIGHT], sort: author.name])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['.author': JoinType.RIGHT], sort: 'author.name']) }      || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [.author: RIGHT], sort: author.name) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['.author': JoinType.RIGHT], sort: 'author.name') { } }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [.author: RIGHT], sort: author.name)'                                | { RequestedJoinSortedPageBook.list(fetch: ['.author': JoinType.RIGHT], sort: 'author.name') }                                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author..name: LEFT], sort: author.name)'      | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author..name': JoinType.LEFT], sort: 'author.name') }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [author..name: LEFT], sort: author.name)'      | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author..name': JoinType.LEFT], sort: 'author.name') }    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author..name: LEFT], sort: author.name])'         | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author..name': JoinType.LEFT], sort: 'author.name']) }       || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author..name: LEFT], sort: author.name])'  | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author..name': JoinType.LEFT], sort: 'author.name']) }  || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author..name: LEFT], sort: author.name) { }'       | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author..name': JoinType.LEFT], sort: 'author.name') { } }       || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [author..name: LEFT], sort: author.name)'                            | { RequestedJoinSortedPageBook.list(fetch: ['author..name': JoinType.LEFT], sort: 'author.name') }                            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author..name: INNER], sort: author.name)'     | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author..name': JoinType.INNER], sort: 'author.name') }     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [author..name: INNER], sort: author.name)'     | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author..name': JoinType.INNER], sort: 'author.name') }   || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author..name: INNER], sort: author.name])'        | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author..name': JoinType.INNER], sort: 'author.name']) }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author..name: INNER], sort: author.name])' | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author..name': JoinType.INNER], sort: 'author.name']) } || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author..name: INNER], sort: author.name) { }'      | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author..name': JoinType.INNER], sort: 'author.name') { } }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [author..name: INNER], sort: author.name)'                           | { RequestedJoinSortedPageBook.list(fetch: ['author..name': JoinType.INNER], sort: 'author.name') }                           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author..name: RIGHT], sort: author.name)'     | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author..name': JoinType.RIGHT], sort: 'author.name') }     || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [author..name: RIGHT], sort: author.name)'     | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author..name': JoinType.RIGHT], sort: 'author.name') }   || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author..name: RIGHT], sort: author.name])'        | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author..name': JoinType.RIGHT], sort: 'author.name']) }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author..name: RIGHT], sort: author.name])' | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author..name': JoinType.RIGHT], sort: 'author.name']) } || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author..name: RIGHT], sort: author.name) { }'      | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author..name': JoinType.RIGHT], sort: 'author.name') { } }      || 'Anonymous[none]+Emma[lazy]+It[lazy]'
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
        'Book.findAllWhere([author: null], [fetch: [author: RIGHT], sort: author.name])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author': JoinType.RIGHT], sort: 'author.name']) }       || ''
        'Book.createCriteria().list(fetch: [author: RIGHT], sort: author.name) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author': JoinType.RIGHT], sort: 'author.name') { } }            || 'Emma[Austen]+It[King]+null'
        'Book.list(fetch: [author: RIGHT], sort: author.name)'                                 | { RequestedJoinSortedPageBook.list(fetch: ['author': JoinType.RIGHT], sort: 'author.name') }                                 || 'Emma[Austen]+It[King]+null'
        'Book.list(sort: author.name)'                                                         | { RequestedJoinSortedPageBook.list(sort: 'author.name') }                                                                    || 'Anonymous[none]+Emma[lazy]+It[lazy]'
    }

    /**
     * The calls of the two features above without the sort, listed by title: only a join type that a call applies
     * joins the author. A path with an empty name lists every book in each form and leaves the author to be read, as on
     * 8.0.x: a path that ends with a dot names no association, and neither does {@code .author} or
     * {@code author..name}. GORM for Hibernate 5 lists the same books for {@code .author} and {@code author..name}. It
     * reads {@code author.} as the author and fetches the author in each form: with a left join in a detached criteria,
     * a where query and a dynamic finder, which keeps every book, and with the join type in a criteria query, the
     * {@code list} of a criteria query, a static {@code list} and {@code findAllWhere}, where an inner join leaves
     * Anonymous out, a right join lists {@code null} for Orphan in the criteria query, the list of a criteria query and
     * {@code findAllWhere}, and the static {@code list} lists Emma and It for a right join. {@code join('author', ...)}
     * fetches the author with the join type: a left join keeps every book, an inner join leaves Anonymous out, and a
     * right join lists {@code null} for Orphan, except where the criterion on the title of a where query or a dynamic
     * finder leaves that row out, as with Hibernate 5. With {@code findAllWhere([author: null])} an inner and a right
     * join list nothing, where Hibernate 5 lists {@code null} for the row of Orphan for a right join, and the static
     * {@code list} lists {@code null} for Orphan for a right join, where Hibernate 5 lists Emma and It, as in
     * {@code RequestedJoinPageTotalSpec}. {@code findWhere} with {@code author.} returns the first book of the same
     * query, as on 8.0.x: Anonymous for {@code [author: null]} and {@code [title: 'Anonymous']} with each join type,
     * and Emma with the author left to be read; Hibernate 5 joins the author with the join type there, so it returns
     * {@code null} for an inner and a right join, and fetches the author of Emma.
     *
     * <p>8.0.x (847e06d5f92) listed the same books, except that the list of a criteria query and the static
     * {@code list} ignored the join type of their {@code fetch} argument for {@code author} as well, and listed every
     * book without the author, and that {@code findAllWhere([author: null])} listed Anonymous for each join type for
     * {@code author}.</p>
     */
    void 'the books of #call without a sort read #expected'() {
        expect:
        attempt { books(query.call()).tokenize('+').sort().join('+') } == expected

        where:
        call                                                                | query                                                                                                   || expected
        'new DetachedCriteria(Book).join(author., LEFT)'                    | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.', JoinType.LEFT).list() }             || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(author., LEFT)'                    | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.', JoinType.LEFT).list() }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(author., LEFT)'                                 | { RequestedJoinSortedPageBook.where {}.join('author.', JoinType.LEFT).list() }                          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author., LEFT) }'                | { RequestedJoinSortedPageBook.createCriteria().list { join('author.', JoinType.LEFT) } }                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author.: LEFT])'           | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.': JoinType.LEFT]) }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [author.: LEFT])'           | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.': JoinType.LEFT]) }         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author.: LEFT]])'              | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.': JoinType.LEFT]]) }            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author.: LEFT]])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.': JoinType.LEFT]]) }       || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author.: LEFT]) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.': JoinType.LEFT]) { } }            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [author.: LEFT])'                                 | { RequestedJoinSortedPageBook.list(fetch: ['author.': JoinType.LEFT]) }                                 || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author., INNER)'                   | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.', JoinType.INNER).list() }            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(author., INNER)'                   | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.', JoinType.INNER).list() }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(author., INNER)'                                | { RequestedJoinSortedPageBook.where {}.join('author.', JoinType.INNER).list() }                         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author., INNER) }'               | { RequestedJoinSortedPageBook.createCriteria().list { join('author.', JoinType.INNER) } }               || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author.: INNER])'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.': JoinType.INNER]) }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [author.: INNER])'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.': JoinType.INNER]) }        || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author.: INNER]])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.': JoinType.INNER]]) }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author.: INNER]])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.': JoinType.INNER]]) }      || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author.: INNER]) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.': JoinType.INNER]) { } }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [author.: INNER])'                                | { RequestedJoinSortedPageBook.list(fetch: ['author.': JoinType.INNER]) }                                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).join(author., RIGHT)'                   | { new DetachedCriteria(RequestedJoinSortedPageBook).join('author.', JoinType.RIGHT).list() }            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.join(author., RIGHT)'                   | { RequestedJoinSortedPageBook.where { title ==~ '%' }.join('author.', JoinType.RIGHT).list() }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.join(author., RIGHT)'                                | { RequestedJoinSortedPageBook.where {}.join('author.', JoinType.RIGHT).list() }                         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { join(author., RIGHT) }'               | { RequestedJoinSortedPageBook.createCriteria().list { join('author.', JoinType.RIGHT) } }               || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'new DetachedCriteria(Book).list(fetch: [author.: RIGHT])'          | { new DetachedCriteria(RequestedJoinSortedPageBook).list(fetch: ['author.': JoinType.RIGHT]) }          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list(fetch: [author.: RIGHT])'          | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list(fetch: ['author.': JoinType.RIGHT]) }        || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%, [fetch: [author.: RIGHT]])'             | { RequestedJoinSortedPageBook.findAllByTitleLike('%', [fetch: ['author.': JoinType.RIGHT]]) }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null], [fetch: [author.: RIGHT]])'      | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author.': JoinType.RIGHT]]) }      || 'Anonymous[none]'
        'Book.createCriteria().list(fetch: [author.: RIGHT]) { }'           | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author.': JoinType.RIGHT]) { } }           || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.list(fetch: [author.: RIGHT])'                                | { RequestedJoinSortedPageBook.list(fetch: ['author.': JoinType.RIGHT]) }                                || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findWhere([author: null], [fetch: [author.: LEFT]])' | { [RequestedJoinSortedPageBook.findWhere([author: null], [fetch: ['author.': JoinType.LEFT]])] } || 'Anonymous[none]'
        'Book.findWhere([author: null], [fetch: [author.: INNER]])' | { [RequestedJoinSortedPageBook.findWhere([author: null], [fetch: ['author.': JoinType.INNER]])] } || 'Anonymous[none]'
        'Book.findWhere([author: null], [fetch: [author.: RIGHT]])' | { [RequestedJoinSortedPageBook.findWhere([author: null], [fetch: ['author.': JoinType.RIGHT]])] } || 'Anonymous[none]'
        'Book.findWhere([title: Emma], [fetch: [author.: INNER]])' | { [RequestedJoinSortedPageBook.findWhere([title: 'Emma'], [fetch: ['author.': JoinType.INNER]])] } || 'Emma[lazy]'
        'Book.findWhere([title: Anonymous], [fetch: [author.: INNER]])' | { [RequestedJoinSortedPageBook.findWhere([title: 'Anonymous'], [fetch: ['author.': JoinType.INNER]])] } || 'Anonymous[none]'
        'Book.findWhere([title: Anonymous], [fetch: [author.: RIGHT]])' | { [RequestedJoinSortedPageBook.findWhere([title: 'Anonymous'], [fetch: ['author.': JoinType.RIGHT]])] } || 'Anonymous[none]'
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
        'Book.findAllWhere([author: null], [fetch: [author: RIGHT]])'       | { RequestedJoinSortedPageBook.findAllWhere([author: null], [fetch: ['author': JoinType.RIGHT]]) }       || ''
        'Book.createCriteria().list(fetch: [author: RIGHT]) { }'            | { RequestedJoinSortedPageBook.createCriteria().list(fetch: ['author': JoinType.RIGHT]) { } }            || 'Emma[Austen]+It[King]+null'
        'Book.list(fetch: [author: RIGHT])'                                 | { RequestedJoinSortedPageBook.list(fetch: ['author': JoinType.RIGHT]) }                                 || 'Emma[Austen]+It[King]+null'
        'new DetachedCriteria(Book).list()'                                 | { new DetachedCriteria(RequestedJoinSortedPageBook).list() }                                            || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where { title ==~ % }.list()'                                 | { RequestedJoinSortedPageBook.where { title ==~ '%' }.list() }                                          || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.where {}.list()'                                              | { RequestedJoinSortedPageBook.where {}.list() }                                                         || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.createCriteria().list { }'                                    | { RequestedJoinSortedPageBook.createCriteria().list { } }                                               || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllByTitleLike(%)'                                        | { RequestedJoinSortedPageBook.findAllByTitleLike('%') }                                                 || 'Anonymous[none]+Emma[lazy]+It[lazy]'
        'Book.findAllWhere([author: null])'                                 | { RequestedJoinSortedPageBook.findAllWhere([author: null]) }                                            || 'Anonymous[none]'
        'Book.list()'                                                       | { RequestedJoinSortedPageBook.list() }                                                                  || 'Anonymous[none]+Emma[lazy]+It[lazy]'
    }

    /**
     * The call of a review, {@code Player.where {}.join('team.', JoinType.INNER).sort('team.name')}, with each join
     * type, next to {@code join('team', ...)} and the sort alone. The player p3 has no team, and each team has a
     * player. With {@code team.} the join type decides the join of the sort, as on 8.0.x (847e06d5f92), which this
     * change leaves as it is: an inner and a right join leave p3 out, and a left join keeps it. GORM for Hibernate 5
     * differs from these values, as it does from 8.0.x: it lists every player for each join type, as it joins the team
     * with a left join for such a path, see 'the books of the join #call read #expected'. An inner join of the team and
     * a right join of the team, which adds no row, leave p3 out; a left join of the team keeps it, and so does the sort
     * alone, which joins the team with a left join, as with Hibernate 5.
     */
    void 'the players of #call read #expected'() {
        expect:
        attempt { players(query.call()) } == expected

        where:
        call                                                 | query                                                                                             || expected
        'Player.where {}.join(team., LEFT).sort(team.name)'  | { RequestedJoinSortedPagePlayer.where {}.join('team.', JoinType.LEFT).sort('team.name').list() }  || 'p1[club:lazy]+p2[club:none]+p3[club:none]+p4[club:lazy]+p5[club:lazy]'
        'Player.where {}.join(team., INNER).sort(team.name)' | { RequestedJoinSortedPagePlayer.where {}.join('team.', JoinType.INNER).sort('team.name').list() } || 'p1[club:lazy]+p2[club:none]+p4[club:lazy]+p5[club:lazy]'
        'Player.where {}.join(team., RIGHT).sort(team.name)' | { RequestedJoinSortedPagePlayer.where {}.join('team.', JoinType.RIGHT).sort('team.name').list() } || 'p1[club:lazy]+p2[club:none]+p4[club:lazy]+p5[club:lazy]'
        'Player.where {}.join(team, LEFT).sort(team.name)'   | { RequestedJoinSortedPagePlayer.where {}.join('team', JoinType.LEFT).sort('team.name').list() }   || 'p1[club:lazy]+p2[club:none]+p3[club:none]+p4[club:lazy]+p5[club:lazy]'
        'Player.where {}.join(team, INNER).sort(team.name)'  | { RequestedJoinSortedPagePlayer.where {}.join('team', JoinType.INNER).sort('team.name').list() }  || 'p1[club:lazy]+p2[club:none]+p4[club:lazy]+p5[club:lazy]'
        'Player.where {}.join(team, RIGHT).sort(team.name)'  | { RequestedJoinSortedPagePlayer.where {}.join('team', JoinType.RIGHT).sort('team.name').list() }  || 'p1[club:lazy]+p2[club:none]+p4[club:lazy]+p5[club:lazy]'
        'Player.where {}.sort(team.name)'                    | { RequestedJoinSortedPagePlayer.where {}.sort('team.name').list() }                               || 'p1[club:lazy]+p2[club:none]+p3[club:none]+p4[club:lazy]+p5[club:lazy]'
    }

    /**
     * {@code join('author')} without a join type, with the books and the authors of the features above, in a criteria
     * query, a detached criteria and a where query, listed by title: it is a fetch mode in each of them, so it fetches
     * the author with a left join and keeps Anonymous, the book without an author, in the list, the page, its total,
     * {@code count} and {@code get}, as GORM for Hibernate 5 does on 7.0.x, whose {@code join} of a criteria query sets
     * the fetch mode {@code JOIN}. {@code join('author', JoinType.INNER)} leaves Anonymous out, and the criteria query
     * without {@code join} leaves the author to be read.
     *
     * <p>8.0.x (847e06d5f92) joined the author with an inner join for {@code join('author')} of a criteria query: the
     * list listed Emma and It, the page of two had a total of 2, {@code count} counted 2 and {@code get} of Anonymous
     * returned {@code null}. The upgrade note of Grails 8.0.1 says so, and names {@code join('author', JoinType.INNER)}
     * for the former result. The detached criteria and the where query listed the same books as here.</p>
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

        expect: 'as on 8.0.x for a fetch mode and for join, except that the sort by the names of the badges left team C, which has no members, out; a join type and the fetch argument of a criteria list fetched nothing there, so its pages went through the members'
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('2 ')
    }

    void 'the fetch of the badge of the members keeps the members without the contract that the list sorts by: #key'() {
        given:
        calls3()
        calls5()

        expect: 'on 8.0.x the sort by the names of the contracts left team C, which has no members, out, and a join type and the fetch argument of a criteria list fetched nothing, so the members were read complete'
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('3 ')
    }

    void 'a fetch mode or a join inside an association block leaves an inner join inside and of the queried class alone: #key'() {
        given:
        calls5()

        expect: 'as on 8.0.x'
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('5 ')
    }

    void 'a direction of the sort given as a GString sorts in ascending order: #key'() {
        given:
        calls7()

        expect: 'as on 8.0.x, where a join type fetched nothing'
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
