/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.sling.ide.transport;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.sling.ide.util.PathUtil;

/**
 * Groups publication commands without splitting a logical content root across commits.
 */
public final class CommandBatches {

    private static final String CONTENT = "/jcr:content";

    private CommandBatches() {
    }

    /**
     * Finds the node that owns the outermost content subtree containing a write.
     *
     * @param path the write path, or null for a command without a path
     * @return the aggregate root, or null for paths outside a content subtree
     */
    public static RepositoryPath enclosingContentRoot(RepositoryPath path) {
        if (path == null) {
            return null;
        }
        String value = path.asString();
        int content = value.indexOf(CONTENT + "/");
        if (content < 0 && value.endsWith(CONTENT)) {
            content = value.length() - CONTENT.length();
        }
        return content < 0 ? null : new RepositoryPath(content == 0 ? "/" : value.substring(0, content));
    }

    /**
     * Finds the content root for an update, taking its inline writes into account.
     *
     * @param path the update's repository path
     * @param coverage additional paths written inline
     * @return the aggregate root, or null for an update outside a content aggregate
     */
    public static RepositoryPath contentRootForUpdate(RepositoryPath path, Set<RepositoryPath> coverage) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(coverage, "coverage");
        RepositoryPath root = enclosingContentRoot(path);
        return root != null ? root : coverage.contains(path.addChild("jcr:content")) ? path : null;
    }

    /**
     * Groups commands into atomic publication units and orders them by dependency.
     *
     * <p>A root claims its own node and its {@code jcr:content} subtree, not
     * unrelated descendants. Inline writes can join groups they actually touch.</p>
     *
     * @param commands publication commands in preferred execution order, must not be null or contain nulls
     * @return independently committable groups, with an empty list for an empty publication
     * @throws IllegalArgumentException if a batch root does not contain its command or dependencies cycle
     */
    public static List<List<Command<?>>> group(List<Command<?>> commands) {
        Objects.requireNonNull(commands, "commands");
        List<Entry<Command<?>>> entries = new ArrayList<>(commands.size());
        for (Command<?> command : commands) {
            entries.add(new Entry<>(Objects.requireNonNull(command, "command"), new Descriptor(command)));
        }
        return groupEntries(entries).stream()
                .map(batch -> batch.stream().<Command<?>>map(entry -> entry.source).collect(Collectors.toList()))
                .collect(Collectors.toList());
    }

    /**
     * Plans the same groups as {@link #group(List)} without retaining the prepared commands.
     * Discovery reads grouping information; only preparation loads full command payloads.
     *
     * @param sources resource handles in preferred execution order, must not be null or contain nulls
     * @param discovery describes a source, or returns null for a source excluded from publication
     * @param factory creates a full command when its batch is prepared
     * @param <S> source handle type
     * @return batches that each prepare only their own commands on demand
     * @throws IOException if discovery fails
     * @throws IllegalArgumentException if a batch root does not contain its command or dependencies cycle
     */
    public static <S> List<PlannedBatch> plan(List<S> sources, DescriptorFactory<S> discovery, CommandFactory<S> factory)
            throws IOException {
        Objects.requireNonNull(sources, "sources");
        Objects.requireNonNull(discovery, "discovery");
        Objects.requireNonNull(factory, "factory");
        List<Entry<S>> entries = new ArrayList<>(sources.size());
        for (S source : sources) {
            Descriptor descriptor = discovery.describe(Objects.requireNonNull(source, "source"));
            if (descriptor != null) {
                entries.add(new Entry<>(source, descriptor));
            }
        }
        List<PlannedBatch> batches = new ArrayList<>();
        for (List<Entry<S>> group : groupEntries(entries)) {
            batches.add(() -> prepare(group, factory));
        }
        return batches;
    }

    private static <S> List<Command<?>> prepare(List<Entry<S>> entries, CommandFactory<S> factory) throws IOException {
        List<Command<?>> commands = new ArrayList<>(entries.size());
        for (Entry<S> entry : entries) {
            Command<?> command = factory.create(entry.source);
            // A workspace edit can change which writes must commit together after planning.
            if (command == null) {
                throw new IOException("Publication plan changed for " + entry.path + ": no command was prepared");
            }
            verifyPlannedValue(entry.path, "target path", entry.path, command.getPath());
            verifyPlannedValue(entry.path, "batch root", entry.root, command.getBatchRoot());
            verifyPlannedValue(entry.path, "command kind", entry.kind, command.getKind());
            verifyPlannedValue(entry.path, "inline write paths", entry.coverage, command.getInlineWritePaths());
            commands.add(command);
        }
        return commands;
    }

    private static <T> void verifyPlannedValue(RepositoryPath path, String field, T expected, T actual)
            throws IOException {
        if (!Objects.equals(expected, actual)) {
            throw new IOException("Publication plan changed for " + path + ": " + field
                    + " was " + expected + " during planning but is " + actual + " during preparation");
        }
    }

    private static <S> List<List<Entry<S>>> groupEntries(List<Entry<S>> entries) {
        Map<String, Group<S>> roots = new HashMap<>();
        Map<String, Group<S>> covered = new HashMap<>();
        for (Entry<S> entry : entries) {
            if (entry.root != null) {
                if (entry.path == null || !(entry.root.equals(entry.path) || entry.root.isAncestor(entry.path))) {
                    throw new IllegalArgumentException("Batch root " + entry.root + " does not contain " + entry.path);
                }
                roots.computeIfAbsent(entry.root.asString(), ignored -> new Group<>());
            }
        }

        for (Entry<S> entry : entries) {
            Group<S> implicit = owningGroup(roots, entry.path);
            entry.group = entry.root != null ? roots.get(entry.root.asString())
                    : implicit != null ? implicit : new Group<>();
            entry.group.join(implicit);
            // Inline writes can cross a batch boundary even when the command's own path does not.
            for (RepositoryPath path : entry.coverage) {
                entry.group.join(owningGroup(roots, path));
                entry.group.join(covered.putIfAbsent(path.asString(), entry.group));
            }
        }

        Set<Group<S>> ordered = new LinkedHashSet<>();
        Map<String, List<Entry<S>>> reorderEntries = new HashMap<>();
        for (Entry<S> entry : entries) {
            if (entry.path != null) {
                entry.group.join(covered.get(entry.path.asString()));
                if (entry.kind == Command.Kind.REORDER_CHILDREN) {
                    reorderEntries.computeIfAbsent(entry.path.asString(), ignored -> new ArrayList<>()).add(entry);
                }
            }
        }
        // A parent write and a parent reorder may need to run on opposite sides of another group's writes.
        Set<Entry<S>> splitReorders = new HashSet<>();
        for (Entry<S> entry : entries) {
            if (entry.path == null || (entry.kind != Command.Kind.ADD_OR_UPDATE && entry.kind != Command.Kind.DELETE)) {
                continue;
            }
            Group<S> group = entry.group.root();
            for (String ancestor = entry.path.asString(); ancestor != null; ancestor = PathUtil.getParent(ancestor)) {
                for (Entry<S> reorder : reorderEntries.getOrDefault(ancestor, List.of())) {
                    if (reorder.group.root() != group) {
                        splitReorders.add(reorder);
                    }
                }
            }
        }
        Map<String, List<Group<S>>> writes = new HashMap<>();
        Map<String, List<Group<S>>> reorders = new HashMap<>();
        for (Entry<S> entry : entries) {
            Group<S> group = splitReorders.contains(entry) ? new Group<>() : entry.group.root();
            entry.group = group;
            ordered.add(group);
            group.entries.add(entry);
            if (entry.path != null) {
                String path = entry.path.asString();
                if (entry.kind == Command.Kind.ADD_OR_UPDATE) {
                    writes.computeIfAbsent(path, ignored -> new ArrayList<>()).add(group);
                } else if (entry.kind == Command.Kind.REORDER_CHILDREN) {
                    reorders.computeIfAbsent(path, ignored -> new ArrayList<>()).add(group);
                }
            }
        }
        for (Entry<S> entry : entries) {
            if (entry.path == null) {
                continue;
            }
            Group<S> group = entry.group;
            String path = entry.path.asString();
            for (String ancestor = path; ancestor != null; ancestor = PathUtil.getParent(ancestor)) {
                if ((entry.kind == Command.Kind.ADD_OR_UPDATE && !ancestor.equals(path))
                        || entry.kind == Command.Kind.REORDER_CHILDREN) {
                    group.requires(writes.get(ancestor));
                }
                if (entry.kind == Command.Kind.ADD_OR_UPDATE || entry.kind == Command.Kind.DELETE) {
                    List<Group<S>> ancestors = reorders.get(ancestor);
                    if (ancestors != null) {
                        for (Group<S> reorder : ancestors) {
                            if (reorder != group) {
                                reorder.dependencies.add(group);
                            }
                        }
                    }
                }
            }
        }

        List<List<Entry<S>>> result = new ArrayList<>();
        Set<Group<S>> visiting = new HashSet<>();
        Set<Group<S>> finished = new HashSet<>();
        // Keep first-seen order, pulling forward only a group's unmet dependencies.
        for (Group<S> group : ordered) {
            appendInDependencyOrder(group, visiting, finished, result);
        }
        return result;
    }

    private static <S> Group<S> owningGroup(Map<String, Group<S>> roots, RepositoryPath path) {
        if (path == null || roots.isEmpty()) {
            return null;
        }
        String value = path.asString();
        Group<S> group = roots.get(value);
        int content = value.indexOf("/jcr:content");
        while (content >= 0) {
            int end = content + "/jcr:content".length();
            if (end == value.length() || value.charAt(end) == '/') {
                Group<S> owner = roots.get(content == 0 ? "/" : value.substring(0, content));
                if (owner != null) {
                    return owner;
                }
            }
            content = value.indexOf("/jcr:content", end);
        }
        return group;
    }

    private static <S> void appendInDependencyOrder(Group<S> group, Set<Group<S>> visiting, Set<Group<S>> finished,
            List<List<Entry<S>>> result) {
        if (finished.contains(group)) {
            return;
        }
        if (!visiting.add(group)) {
            throw new IllegalArgumentException("Cyclic publication dependencies at " + group.entries.get(0).path);
        }
        for (Group<S> dependency : group.dependencies) {
            appendInDependencyOrder(dependency, visiting, finished, result);
        }
        visiting.remove(group);
        finished.add(group);
        result.add(group.entries);
    }

    /**
     * Creates commands from publication source handles.
     *
     * @param <S> source handle type
     */
    @FunctionalInterface
    public interface CommandFactory<S> {
        /**
         * Prepares a command for publication.
         *
         * @param source the resource to prepare
         * @return the prepared command, or null if it should be skipped
         * @throws IOException if the resource cannot be read
         */
        Command<?> create(S source) throws IOException;
    }

    /**
     * Reads the command metadata needed to plan an export.
     *
     * @param <S> source handle type
     */
    @FunctionalInterface
    public interface DescriptorFactory<S> {
        /**
         * Inspects a source without publishing it.
         *
         * @param source the resource to inspect
         * @return its grouping metadata, or null if it should be skipped
         * @throws IOException if the resource cannot be inspected
         */
        Descriptor describe(S source) throws IOException;
    }

    /** Snapshots grouping metadata without retaining a command. */
    public static final class Descriptor {
        private final RepositoryPath path;
        private final RepositoryPath root;
        private final Command.Kind kind;
        private final Set<RepositoryPath> coverage;

        /**
         * Captures the command's grouping hints without retaining its payload.
         *
         * @param command the command to describe, must not be null
         */
        public Descriptor(Command<?> command) {
            Objects.requireNonNull(command, "command");
            path = command.getPath();
            root = command.getBatchRoot();
            kind = command.getKind();
            coverage = Set.copyOf(command.getInlineWritePaths());
        }

        private Descriptor(RepositoryPath path, Set<RepositoryPath> coverage) {
            this.path = path;
            this.root = contentRootForUpdate(path, coverage);
            this.kind = Command.Kind.ADD_OR_UPDATE;
            this.coverage = Set.copyOf(coverage);
        }

        /**
         * Describes a content update before the command and its payload have been prepared.
         *
         * @param path the update's repository path
         * @param coverage additional paths written inline
         * @return the grouping metadata for the update
         */
        public static Descriptor forContentUpdate(RepositoryPath path, Set<RepositoryPath> coverage) {
            return new Descriptor(path, coverage);
        }
    }

    /** Holds lightweight source handles for one publication group. */
    @FunctionalInterface
    public interface PlannedBatch {
        /**
         * Recreates the commands without retaining their payloads in the plan.
         *
         * @return this group's commands in execution order
         * @throws IOException if preparation fails or the grouping information changed
         */
        List<Command<?>> prepare() throws IOException;
    }

    private static final class Entry<S> {
        private final S source;
        private final RepositoryPath path;
        private final RepositoryPath root;
        private final Command.Kind kind;
        private final Set<RepositoryPath> coverage;
        private Group<S> group;

        private Entry(S source, Descriptor descriptor) {
            this.source = source;
            this.path = descriptor.path;
            this.root = descriptor.root;
            this.kind = descriptor.kind;
            this.coverage = descriptor.coverage;
        }
    }

    private static final class Group<S> {
        private final List<Entry<S>> entries = new ArrayList<>();
        private final Set<Group<S>> dependencies = new LinkedHashSet<>();
        private Group<S> parent = this;

        private Group<S> root() {
            Group<S> root = this;
            while (root.parent != root) {
                root = root.parent;
            }
            Group<S> group = this;
            while (group.parent != root) {
                Group<S> next = group.parent;
                group.parent = root;
                group = next;
            }
            return root;
        }

        private void join(Group<S> other) {
            if (other != null) {
                other.root().parent = root();
            }
        }

        private void requires(List<Group<S>> groups) {
            if (groups != null) {
                for (Group<S> group : groups) {
                    if (group != this) {
                        dependencies.add(group);
                    }
                }
            }
        }
    }
}
