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
package org.apache.grails.gradle.testselection.plugin

import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.index.TestIndex
import org.apache.grails.gradle.testselection.layout.BuildLayout
import org.apache.grails.gradle.testselection.selection.ChangedFile
import org.apache.grails.gradle.testselection.selection.PathPatterns
import org.apache.grails.gradle.testselection.selection.ProjectGroups
import org.apache.grails.gradle.testselection.selection.SelectionSettings
import org.apache.grails.gradle.testselection.selection.TestSelection
import org.apache.grails.gradle.testselection.selection.TestSelector
import org.apache.grails.gradle.testselection.selection.ViewTemplates

/**
 * Decides what a checkout should run: finds the commit the change is measured from, lists the changed files with git,
 * and hands them to {@link TestSelector}, or runs everything when the index cannot speak for the checkout.
 *
 * <ul>
 *   <li>A branch matching {@link #alwaysFullBranches} runs everything.</li>
 *   <li>The base is the merge base of HEAD with {@link #baseRef} or with a ref {@link #candidateBaseRefs} lists,
 *   whichever is fewest commits behind HEAD. When it is a candidate's (a branch cut from a release branch, which never
 *   contains the index's commit), the index selects without the ancestry check below; on a tie the base ref wins when
 *   the check passes there.</li>
 *   <li>Otherwise an index built from a commit that is not an ancestor of the base describes other code, and
 *   everything runs.</li>
 *   <li>Without the base ref in the checkout the index's commit is the base; on the base branch itself (the merge base
 *   is HEAD) the change since the index's commit is selected.</li>
 *   <li>The changes are {@code git diff --name-status -M --relative} against the base, which includes the working tree,
 *   plus the untracked files as additions. Paths are relative to the build's root directory, also when it is not the
 *   root of the git repository.</li>
 * </ul>
 *
 * <p>With {@link #changes} set, git is not used at all: the listed changes are selected against the index as they
 * are.</p>
 *
 * <p>The changes are those of the whole checkout; {@link TestSelector} leaves out the ones in the projects of other
 * groups ({@link #groups}). The decisions taken before the changes are known (an always-full branch, no index, an
 * index that does not describe the checkout) run every test of the group.</p>
 */
@CompileStatic
class SelectionPlanner {

    /** The base ref when none is given and the checkout has no {@code origin/HEAD}. */
    static final String FALLBACK_BASE_REF = 'origin/main'

    private static final List<String> NO_PATH_QUOTING = ['-c', 'core.quotePath=false'].asImmutable()
    private static final String HEADS = 'refs/heads/'
    private static final int SHORT_COMMIT = 11

    final GitCommands git
    final File rootDir
    final BuildLayout layout
    final SelectionSettings settings

    /** The ref a change is measured against; null for the target of {@code origin/HEAD}, else {@value #FALLBACK_BASE_REF}. */
    String baseRef
    /** {@code git for-each-ref} patterns of further refs a branch may have been cut from, such as {@code refs/remotes/origin/release}. */
    List<String> candidateBaseRefs = []
    /** The branch being built; null for the checkout's current branch. */
    String branch
    /** Patterns of the branch names that always run everything, matched like {@link PathPatterns}. */
    List<String> alwaysFullBranches = []
    /** The test index; null when there is none. */
    TestIndex index
    /** Why there is no index, the reason of the full run then. */
    String missingIndexReason = 'no test index given'
    /** Changes listed by hand or by another tool; when set, git is not used. */
    List<ChangedFile> changes
    /** Where {@link #changes} came from, for the report. */
    String changesSource
    /** The group the selection is for, and the projects of the other groups, whose changes are left out. */
    ProjectGroups groups = new ProjectGroups()

    SelectionPlanner(GitCommands git, File rootDir, BuildLayout layout, SelectionSettings settings) {
        this.git = git
        this.rootDir = rootDir
        this.layout = layout
        this.settings = settings
    }

    TestSelection plan() {
        changes == null ? planFromGit() : planListed()
    }

    private TestSelection planListed() {
        String branchName = normalizeBranch(branch)
        if (branchName && alwaysFull(branchName)) {
            return full(alwaysFullReason(branchName), null, null)
        }
        if (index == null) {
            return full(missingIndexReason, null, null)
        }
        TestSelection selection = select(changes, null, null)
        selection.reason = "${selection.reason}; changes listed in ${changesSource}".toString()
        selection
    }

    private TestSelection planFromGit() {
        String head = git.run(['rev-parse', 'HEAD']).trim()
        String branchName = normalizeBranch(branch) ?: currentBranch()
        if (branchName && alwaysFull(branchName)) {
            return full(alwaysFullReason(branchName), head, head)
        }
        String ref = baseRef ?: defaultBaseRef()
        List<CutPoint> nearest = cutPoints(ref)
        CutPoint onBase = nearest.find { CutPoint point -> point.ref == ref }
        CutPoint onCandidate = nearest.find { CutPoint point -> point.ref != ref }
        if (index == null) {
            return full(missingIndexReason, (onBase ?: onCandidate)?.commit ?: head, head)
        }
        if (!index.commit) {
            return full('the test index records no commit, so it cannot be matched to this checkout', (onBase ?: onCandidate)?.commit ?: head, head)
        }
        // A branch cut from a release branch never contains the index's commit; the release is the base branch as of its
        // cut plus its fixes, close enough for the index: a class the index lacks still counts, a selected test the branch
        // lacks is dropped when the selection is applied. On a tie (the release was merged back after the branch was cut)
        // the base ref wins when the index check passes there.
        boolean candidateCut = onCandidate != null && !(onBase != null && isAncestor(index.commit, onBase.commit))
        CutPoint cut = candidateCut ? onCandidate : (onBase ?: onCandidate)
        String base = cut?.commit
        String note = cut ? '' : "; ${ref} is not in this checkout, diffed from the index commit".toString()
        if (candidateCut) {
            note = "; merge base ${abbreviate(base)} is on ${cut.ref}, selected with the index from ${abbreviate(index.commit)}".toString()
        } else if (!isAncestor(index.commit, base ?: 'HEAD')) {
            String of = base ? "the merge base ${base}" : "HEAD, and ${ref} is not in this checkout"
            return full("index commit ${index.commit} is not an ancestor of ${of}; rebuild the index or rebase".toString(), base ?: head, head)
        }
        // on the base branch itself the merge base is HEAD and the diff would be empty: what matters there is what
        // changed since the index was built
        if (!candidateCut && base == head && index.commit != head) {
            note = "; HEAD is on ${ref}, diffed from the index commit".toString()
            base = null
        }
        base = base ?: index.commit

        List<ChangedFile> found = ChangedFile.parseAll(git.run(NO_PATH_QUOTING + ['diff', '--name-status', '-M', '--relative', '--no-color', base]))
        // a local run may have new files that are not committed yet, which git diff does not list
        git.run(NO_PATH_QUOTING + ['ls-files', '--others', '--exclude-standard']).readLines().each { String line ->
            if (line.trim()) {
                found.add(new ChangedFile(status: ChangedFile.ADDED, path: line.trim()))
            }
        }
        TestSelection selection = select(found, base, head)
        selection.reason = "${selection.reason}${note}".toString()
        selection
    }

    private TestSelection select(List<ChangedFile> listed, String base, String head) {
        // a changed template also changes every screen that renders it
        List<ChangedFile> expanded = ViewTemplates.expand(rootDir, layout, listed)
        new TestSelector(index, layout, settings, groups).select(expanded, base, head)
    }

    private TestSelection full(String reason, String base, String head) {
        TestSelection selection = TestSelector.fullRun(reason, layout, settings, groups.aggregator)
        selection.base = base
        selection.head = head
        selection.indexCommit = index?.commit
        selection
    }

    /** Of the base ref and the candidate refs in the checkout, those whose merge base with HEAD is fewest commits behind it. */
    private List<CutPoint> cutPoints(String ref) {
        List<String> refs = [ref]
        if (candidateBaseRefs) {
            git.run(['for-each-ref', '--format=%(refname:short)'] + candidateBaseRefs).readLines().each { String line ->
                if (line.trim()) {
                    refs.add(line.trim())
                }
            }
        }
        List<CutPoint> points = []
        for (String candidate : refs.unique()) {
            if (!git.succeeds(['rev-parse', '--verify', '--quiet', "${candidate}^{commit}".toString()])) {
                continue
            }
            String commit
            try {
                commit = git.run(['merge-base', candidate, 'HEAD']).trim()
            } catch (IllegalStateException ignored) {
                // no common history with HEAD
                continue
            }
            int behind = git.run(['rev-list', '--count', "${commit}..HEAD".toString()]).trim() as int
            points.add(new CutPoint(candidate, commit, behind))
        }
        if (points.isEmpty()) {
            return points
        }
        int fewest = points.collect { CutPoint point -> point.behind }.min()
        points.findAll { CutPoint point -> point.behind == fewest }
    }

    private boolean isAncestor(String commit, String of) {
        git.succeeds(['merge-base', '--is-ancestor', commit, of])
    }

    private String defaultBaseRef() {
        try {
            String target = git.run(['symbolic-ref', '--short', '-q', 'refs/remotes/origin/HEAD']).trim()
            return target ?: FALLBACK_BASE_REF
        } catch (IllegalStateException ignored) {
            return FALLBACK_BASE_REF
        }
    }

    private String currentBranch() {
        try {
            String current = git.run(['symbolic-ref', '--short', '-q', 'HEAD']).trim()
            return current ?: null
        } catch (IllegalStateException ignored) {
            // a detached HEAD, as a CI checkout often is
            return null
        }
    }

    private boolean alwaysFull(String branchName) {
        PathPatterns.matches(alwaysFullBranches, branchName)
    }

    private String alwaysFullReason(String branchName) {
        "branch ${branchName} always runs everything (${alwaysFullBranches.join(', ')})".toString()
    }

    private static String normalizeBranch(String name) {
        String trimmed = name?.trim()
        if (!trimmed) {
            return null
        }
        trimmed.startsWith(HEADS) ? trimmed.substring(HEADS.length()) : trimmed
    }

    private static String abbreviate(String commit) {
        commit.length() > SHORT_COMMIT ? commit.substring(0, SHORT_COMMIT) : commit
    }

    private static class CutPoint {

        final String ref
        final String commit
        final int behind

        CutPoint(String ref, String commit, int behind) {
            this.ref = ref
            this.commit = commit
            this.behind = behind
        }
    }
}
