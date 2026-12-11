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
package org.apache.sling.ide.impl.vlt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.function.Function;

import javax.jcr.Credentials;
import javax.jcr.Node;
import javax.jcr.Repository;
import javax.jcr.Session;

import org.apache.sling.ide.content.sync.fs.impl.FSWorkspaceProject;
import org.apache.sling.ide.impl.vlt.filter.VltFilterLocator;
import org.apache.sling.ide.impl.vlt.serialization.VltSerializationManager;
import org.apache.sling.ide.serialization.SerializationStructure;
import org.apache.sling.ide.sync.content.WorkspaceFile;
import org.apache.sling.ide.sync.content.WorkspacePath;
import org.apache.sling.ide.sync.content.impl.DefaultSyncCommandFactory;
import org.apache.sling.ide.transport.Command;
import org.apache.sling.ide.transport.CommandBatches;
import org.apache.sling.ide.transport.CommandContext;
import org.apache.sling.ide.transport.FallbackNodeTypeRegistry;
import org.apache.sling.ide.transport.NodeTypeRegistry;
import org.apache.sling.ide.transport.ResourceProxy;
import org.apache.sling.ide.transport.impl.DefaultBatcher;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class FilteredContentDeploymentIT {

    @Rule
    public final RepositoryManager repositoryManager = new RepositoryManager();

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    private Session session;
    private DefaultSyncCommandFactory factory;
    private FSWorkspaceProject project;
    private VltRepository repository;
    private Path projectRoot;
    private int fullReads;
    private boolean missingOnRead;

    @Before
    public void setUp() throws Exception {
        projectRoot = temporaryFolder.newFolder().toPath();
        copyFixture("filtered-content/filter.xml", projectRoot.resolve("META-INF/vault/filter.xml"));
        String contentPath = "jcr_root/content/example/.content.xml";
        copyFixture("filtered-content/" + contentPath, projectRoot.resolve(contentPath));

        Slf4jLogger logger = new Slf4jLogger();
        VaultFsLocator locator = new VaultFsLocatorImpl();
        project = new FSWorkspaceProject(projectRoot.toFile(), projectRoot.toFile(), new VltFilterLocator(locator));
        factory = new DefaultSyncCommandFactory(new VltSerializationManager(logger, locator) {
            @Override
            public SerializationStructure readSerializationStructure(WorkspaceFile file) throws IOException {
                return missingOnRead ? null : super.readSerializationStructure(file);
            }

            @Override
            public ResourceProxy readSerializationData(WorkspaceFile file) throws IOException {
                fullReads++;
                return missingOnRead ? null : super.readSerializationData(file);
            }
        }, logger);

        Repository jcrRepository = repositoryManager.getRepository();
        Credentials credentials = repositoryManager.getAdminCredentials();
        repository = new VltRepository(null, logger) {
            @Override
            public NodeTypeRegistry getNodeTypeRegistry() {
                return FallbackNodeTypeRegistry.createRegistryWithDefaultNodeTypes();
            }

            @Override
            public Command<Void> newAddOrUpdateNodeCommand(CommandContext context, WorkspaceFile file,
                    ResourceProxy resource, CommandExecutionFlag... flags) {
                return new AddOrUpdateNodeCommand(jcrRepository, credentials, context, file, resource, logger, flags);
            }

            @Override
            public Command<Void> newBatchCommand(List<Command<?>> commands) {
                return new JcrBatchCommand(jcrRepository, credentials, commands, logger);
            }
        };

        session = repositoryManager.getAdminSession();
        session.getRootNode().addNode("content", "sling:Folder");
        session.save();
    }

    /** Reports the selected file even if it disappears before parsing begins. */
    @Test
    public void reportsSerializationFileThatDisappearsDuringDiscovery() throws Exception {
        WorkspaceFile file = project.getSyncDirectory().getDirectory(new WorkspacePath("content/example"))
                .getFile(new WorkspacePath(".content.xml"));
        List<CommandBatches.PlannedBatch> planned = factory.plan(repository, List.of(file), Function.identity());
        missingOnRead = true;

        IOException discoveryError = Assert.assertThrows(IOException.class,
                () -> factory.plan(repository, List.of(file), Function.identity()));
        IOException preparationError = Assert.assertThrows(IOException.class, planned.get(0)::prepare);
        Assert.assertTrue(discoveryError.getMessage(), discoveryError.getMessage().contains("content/example/.content.xml"));
        assertEquals(discoveryError.getMessage(), preparationError.getMessage());
    }

    private void copyFixture(String fixturePath, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        try (InputStream source = getClass().getResourceAsStream(fixturePath)) {
            if (source == null) {
                throw new IOException("Missing test fixture: " + fixturePath);
            }
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Test
    public void publishesInlineChildAndCreatesMissingParent() throws Exception {
        publish(true);

        Node parent = session.getNode("/content/example");
        assertEquals("sling:OrderedFolder", parent.getPrimaryNodeType().getName());
        assertEquals("Local parent", parent.getProperty("jcr:title").getString());
        assertEquals("sling:Folder", parent.getNode("jcr:content").getPrimaryNodeType().getName());
        assertEquals("Published", parent.getNode("jcr:content").getProperty("jcr:title").getString());
        assertFalse(parent.hasNode("sibling"));
    }

    @Test
    public void updatesInlineChildWithoutChangingExistingParentOrSibling() throws Exception {
        Node parent = session.getNode("/content").addNode("example", "sling:Folder");
        parent.setProperty("jcr:title", "Server parent");
        parent.addNode("jcr:content", "sling:Folder").setProperty("jcr:title", "Before publishing");
        parent.addNode("sibling", "sling:Folder").setProperty("jcr:title", "Server sibling");
        session.save();

        WorkspaceFile contentXml = project.getSyncDirectory().getDirectory(new WorkspacePath("content/example"))
                .getFile(new WorkspacePath(".content.xml"));
        List<CommandBatches.PlannedBatch> groups = factory.plan(repository, List.of(contentXml), Function.identity());
        assertEquals(1, groups.size());
        assertEquals(0, fullReads);
        List<Command<?>> commands = groups.get(0).prepare();
        assertEquals(1, commands.size());
        assertEquals(1, fullReads);
        commands.get(0).execute().get();
        session.refresh(false);

        assertEquals("sling:Folder", parent.getPrimaryNodeType().getName());
        assertEquals("Server parent", parent.getProperty("jcr:title").getString());
        assertEquals("Published", parent.getNode("jcr:content").getProperty("jcr:title").getString());
        assertEquals("Server sibling", parent.getNode("sibling").getProperty("jcr:title").getString());
    }

    @Test
    public void publishesExtendedFileFromMetadataWithItsBinary() throws Exception {
        Path folder = projectRoot.resolve("jcr_root/content/example");
        copyFixture("extended-file/filter.xml", projectRoot.resolve("META-INF/vault/filter.xml"));
        Files.writeString(folder.resolve("file"), "primary file");
        copyFixture("extended-file/file.content.xml", folder.resolve("file.dir/.content.xml"));
        session.getNode("/content").addNode("example", "sling:Folder");
        session.save();

        var localFolder = project.getSyncDirectory().getDirectory(new WorkspacePath("content/example"));
        WorkspaceFile binary = localFolder.getFile(new WorkspacePath("file"));
        WorkspaceFile contentXml = localFolder.getFile(new WorkspacePath("file.dir/.content.xml"));
        // A manual export visits the primary file before it descends into the sidecar.
        List<CommandBatches.PlannedBatch> batches = factory.plan(repository, List.of(binary, contentXml),
                Function.identity());
        assertEquals(0, fullReads);
        for (CommandBatches.PlannedBatch batch : batches) {
            repository.newBatchCommand(batch.prepare()).execute().get();
        }
        session.refresh(false);

        Node content = session.getNode("/content/example/file/jcr:content");
        assertEquals("text/plain", content.getProperty("jcr:mimeType").getString());
        try (InputStream data = content.getProperty("jcr:data").getBinary().getStream()) {
            assertEquals("primary file", new String(data.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /**
     * Publishes serialized metadata and separate original/rendition files in one asset group.
     */
    @Test
    public void publishesAssetMetadataAndBinariesInOneGroup() throws Exception {
        copyFixture("extended-file/filter.xml", projectRoot.resolve("META-INF/vault/filter.xml"));
        Path assetRoot = projectRoot.resolve("jcr_root/content/example/asset");
        copyFixture("asset.content.xml", assetRoot.resolve(".content.xml"));
        Path renditions = Files.createDirectories(assetRoot.resolve("_jcr_content/renditions"));
        Files.writeString(renditions.resolve("original"), "original binary");
        Files.writeString(renditions.resolve("web"), "rendition binary");
        session.getNode("/content").addNode("example", "sling:Folder");
        session.save();

        var asset = project.getSyncDirectory().getDirectory(new WorkspacePath("content/example/asset"));
        List<WorkspaceFile> files = List.of(asset.getFile(new WorkspacePath(".content.xml")),
                asset.getFile(new WorkspacePath("_jcr_content/renditions/original")),
                asset.getFile(new WorkspacePath("_jcr_content/renditions/web")));
        List<CommandBatches.PlannedBatch> groups = factory.plan(repository, files, Function.identity());
        assertEquals(1, groups.size());
        assertEquals(0, fullReads);

        // Preparation also verifies that discovery agrees with the full parser about inline coverage.
        repository.newBatchCommand(groups.get(0).prepare()).execute().get();
        assertEquals(1, fullReads);

        session.refresh(false);
        Node assetContent = session.getNode("/content/example/asset/jcr:content");
        assertEquals("Asset metadata", assetContent.getProperty("jcr:title").getString());
        assertFalse(assetContent.hasNode("invalidDate"));
        for (String name : List.of("original", "web")) {
            Node content = session.getNode("/content/example/asset/jcr:content/renditions/" + name + "/jcr:content");
            try (InputStream data = content.getProperty("jcr:data").getBinary().getStream()) {
                assertEquals(name.equals("original") ? "original binary" : "rendition binary",
                        new String(data.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
    }

    private void publish(boolean includeFolder) throws Exception {
        var folder = project.getSyncDirectory().getDirectory(new WorkspacePath("content/example"));
        DefaultBatcher batch = new DefaultBatcher();
        if (includeFolder) {
            batch.add(factory.newCommandForAddedOrUpdatedResource(repository, folder));
        }
        WorkspaceFile contentXml = folder.getFile(new WorkspacePath(".content.xml"));
        batch.add(factory.newCommandForAddedOrUpdatedResource(repository, contentXml));
        assertNull(factory.newReorderChildNodesCommand(repository, contentXml));
        for (Command<?> command : batch.get()) {
            command.execute().get();
        }
        session.refresh(false);
    }
}
