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
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.sling.ide.transport.Command.Kind;
import org.apache.sling.ide.transport.Repository.CommandExecutionFlag;
import org.junit.Assert;
import org.junit.Test;

/**
 * Tests for {@link CommandBatches}.
 */
public class CommandBatchesTest {

    /**
     * Keeps each asset's updates, deletions and reordering in one independent group.
     */
    @Test
    public void groupsInterleavedAssetCommandsWithoutChangingTheirOrder() {
        Command<Void> delete = command("/assets/a/old", "/assets/a", Kind.DELETE);
        Command<Void> first = command("/assets/a/original", "/assets/a", Kind.ADD_OR_UPDATE);
        Command<Void> second = command("/assets/b/original", "/assets/b", Kind.ADD_OR_UPDATE);
        Command<Void> rendition = command("/assets/a/rendition", "/assets/a", Kind.ADD_OR_UPDATE);
        Command<Void> root = command("/assets/a", null, Kind.REORDER_CHILDREN);
        List<Command<?>> commands = new ArrayList<>(List.of(delete, first, second, rendition, root));

        List<List<Command<?>>> groups = CommandBatches.group(commands);

        Assert.assertEquals(List.of(List.of(delete, first, rendition, root), List.of(second)), groups);
        Assert.assertEquals(List.of(delete, first, second, rendition, root), commands);
    }

    /**
     * Does not move an asset's deletion ahead of the creation of its missing ancestors.
     */
    @Test
    public void createsAncestorsBeforeAssetGroupsAndReordersThemAfterwards() {
        Command<Void> delete = command("/assets/a/old", "/assets/a", Kind.DELETE);
        Command<Void> parent = command("/assets", null, Kind.ADD_OR_UPDATE);
        Command<Void> update = command("/assets/a/original", "/assets/a", Kind.ADD_OR_UPDATE);
        Command<Void> reorder = command("/assets", null, Kind.REORDER_CHILDREN);

        Assert.assertEquals(List.of(List.of(parent), List.of(delete, update), List.of(reorder)),
                CommandBatches.group(List.of(delete, parent, update, reorder)));
    }

    /**
     * Merges an actual inline overlap while keeping a parent reorder behind separate children.
     */
    @Test
    public void joinsCoveredRootAndDefersFolderReorderPastSeparateChildren() {
        Command<Void> parent = new TestCommand(new RepositoryPath("/assets"), new RepositoryPath("/assets"),
                Kind.ADD_OR_UPDATE, Set.of(new RepositoryPath("/assets/a"), new RepositoryPath("/assets/jcr:content")));
        Command<Void> first = command("/assets/a/jcr:content/original", "/assets/a", Kind.ADD_OR_UPDATE);
        Command<Void> second = command("/assets/b/jcr:content/original", "/assets/b", Kind.ADD_OR_UPDATE);
        Command<Void> reorder = command("/assets", null, Kind.REORDER_CHILDREN);

        Assert.assertEquals(List.of(List.of(parent, first), List.of(second), List.of(reorder)),
                CommandBatches.group(List.of(parent, reorder, first, second)));
    }

    /**
     * Promotes only the ancestor needed by the current asset, not a later sibling's ancestor.
     */
    @Test
    public void keepsUnrelatedWritesBehindEarlierAsset() {
        Command<Void> first = command("/assets/a/jcr:content/original", "/assets/a", Kind.ADD_OR_UPDATE);
        Command<Void> second = command("/assets-copy/b/jcr:content/original", "/assets-copy/b", Kind.ADD_OR_UPDATE);
        Command<Void> parent = command("/assets-copy", null, Kind.ADD_OR_UPDATE);

        Assert.assertEquals(List.of(List.of(first), List.of(parent), List.of(second)),
                CommandBatches.group(List.of(first, second, parent)));
    }

    /**
     * Leaves non-content writes independent and non-writing commands at the end.
     */
    @Test
    public void preservesIndependentCommandsAndCommandsWithoutPaths() {
        Command<Void> first = command("/one", null, Kind.DELETE);
        Command<Void> second = command("/two", null, Kind.ADD_OR_UPDATE);
        Command<Void> other = command(null, null, null);

        Assert.assertEquals(List.of(List.of(first), List.of(second), List.of(other)),
                CommandBatches.group(List.of(first, second, other)));
        Assert.assertTrue(CommandBatches.group(Collections.emptyList()).isEmpty());
    }

    /**
     * Refuses invalid grouping hints instead of silently publishing outside the requested boundary.
     */
    @Test
    public void rejectsRootWhichDoesNotContainCommand() {
        Command<Void> invalid = command("/one", "/two", Kind.ADD_OR_UPDATE);
        Assert.assertThrows(IllegalArgumentException.class, () -> CommandBatches.group(List.of(invalid)));
        Command<Void> missingPath = command(null, "/two", Kind.ADD_OR_UPDATE);
        Assert.assertThrows(IllegalArgumentException.class, () -> CommandBatches.group(List.of(missingPath)));
    }

    /**
     * Keeps sibling assets independent even in a large export.
     */
    @Test
    public void keepsThousandsOfSiblingAssetsIndependent() {
        List<Command<?>> commands = new ArrayList<>();
        AtomicInteger containmentChecks = new AtomicInteger();
        for (int i = 0; i < 5_000; i++) {
            String root = "/assets/asset" + i;
            RepositoryPath countedRoot = new RepositoryPath(root) {
                @Override
                public boolean isAncestor(RepositoryPath other) {
                    containmentChecks.incrementAndGet();
                    return super.isAncestor(other);
                }
            };
            commands.add(new TestCommand(new RepositoryPath(root + "/original"), countedRoot, Kind.ADD_OR_UPDATE));
        }

        List<List<Command<?>>> batches = CommandBatches.group(commands);

        Assert.assertEquals(commands.size(), batches.size());
        Assert.assertTrue("Containment checks must not scan sibling roots", containmentChecks.get() <= commands.size());
        for (int i = 0; i < commands.size(); i++) {
            Assert.assertEquals(List.of(commands.get(i)), batches.get(i));
        }
    }

    /**
     * Revisits only the sources in the batch currently being prepared.
     */
    @Test
    public void preparesOnlyTheRequestedBatchAfterPlanning() throws IOException {
        List<String> prepared = new ArrayList<>();
        CommandBatches.CommandFactory<String> factory = source ->
                command("/" + source, source.startsWith("a/") ? "/a" : "/b", Kind.ADD_OR_UPDATE);
        List<CommandBatches.PlannedBatch> batches = CommandBatches.plan(
                List.of("a/original", "ignored", "b/original", "a/rendition"),
                source -> source.equals("ignored") ? null : new CommandBatches.Descriptor(factory.create(source)),
                source -> {
                    prepared.add(source);
                    return factory.create(source);
                });

        Assert.assertTrue(prepared.isEmpty());
        Assert.assertEquals(2, batches.size());
        List<Command<?>> first = batches.get(0).prepare();
        Assert.assertEquals(List.of("a/original", "a/rendition"), prepared);
        Assert.assertEquals(new RepositoryPath("/a/rendition"), first.get(1).getPath());
        Assert.assertEquals(new RepositoryPath("/b/original"), batches.get(1).prepare().get(0).getPath());
        Assert.assertEquals(List.of("a/original", "a/rendition", "b/original"), prepared);
    }

    /**
     * Does not publish under stale grouping information if the source changes after planning.
     */
    @Test
    public void rejectsChangedBatchBoundaryDuringPreparation() throws IOException {
        CommandBatches.PlannedBatch batch = CommandBatches.plan(List.of("/a/original"),
                path -> new CommandBatches.Descriptor(command(path, "/a", Kind.ADD_OR_UPDATE)),
                path -> command(path, "/", Kind.ADD_OR_UPDATE)).get(0);

        IOException error = Assert.assertThrows(IOException.class, batch::prepare);
        Assert.assertTrue(error.getMessage().contains("/a/original"));
        Assert.assertTrue(error.getMessage(), error.getMessage().contains("batch root"));
        Assert.assertFalse(error.getMessage(), error.getMessage().contains("retry"));
    }

    private Command<Void> command(String path, String root, Kind kind) {
        return new TestCommand(path == null ? null : new RepositoryPath(path),
                root == null ? null : new RepositoryPath(root), kind);
    }

    private static final class TestCommand implements Command<Void> {

        private final RepositoryPath path;
        private final RepositoryPath root;
        private final Kind kind;
        private final Set<RepositoryPath> coverage;

        private TestCommand(RepositoryPath path, RepositoryPath root, Kind kind) {
            this(path, root, kind, Set.of());
        }

        private TestCommand(RepositoryPath path, RepositoryPath root, Kind kind, Set<RepositoryPath> coverage) {
            this.path = path;
            this.root = root;
            this.kind = kind;
            this.coverage = coverage;
        }

        /** {@inheritDoc} */
        @Override
        public Result<Void> execute() {
            throw new UnsupportedOperationException("Grouping must not execute commands");
        }

        /** {@inheritDoc} */
        @Override
        public RepositoryPath getPath() {
            return path;
        }

        /** {@inheritDoc} */
        @Override
        public Set<CommandExecutionFlag> getFlags() {
            return Collections.emptySet();
        }

        /** {@inheritDoc} */
        @Override
        public Kind getKind() {
            return kind;
        }

        /** {@inheritDoc} */
        @Override
        public RepositoryPath getBatchRoot() {
            return root;
        }

        /** {@inheritDoc} */
        @Override
        public Set<RepositoryPath> getInlineWritePaths() {
            return coverage;
        }
    }
}
