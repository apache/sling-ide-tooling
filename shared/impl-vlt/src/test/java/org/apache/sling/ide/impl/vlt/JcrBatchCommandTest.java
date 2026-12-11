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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.jcr.Binary;
import javax.jcr.Credentials;
import javax.jcr.LoginException;
import javax.jcr.Node;
import javax.jcr.NodeIterator;
import javax.jcr.Repository;
import javax.jcr.RepositoryException;
import javax.jcr.Session;

import org.apache.http.entity.mime.content.InputStreamBody;
import org.apache.jackrabbit.commons.cnd.CndImporter;
import org.apache.jackrabbit.server.remoting.davex.JcrRemotingServlet;
import org.apache.jackrabbit.spi.QValue;
import org.apache.jackrabbit.vault.davex.DAVExRepositoryFactory;
import org.apache.jackrabbit.vault.fs.api.RepositoryAddress;
import org.apache.sling.ide.filter.FilterResult;
import org.apache.sling.ide.transport.Command;
import org.apache.sling.ide.transport.CommandBatches;
import org.apache.sling.ide.transport.CommandContext;
import org.apache.sling.ide.transport.RepositoryPath;
import org.apache.sling.ide.transport.ResourceProxy;
import org.apache.sling.ide.transport.Result;
import org.easymock.EasyMock;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.servlet.ServletContextHandler;
import org.eclipse.jetty.servlet.ServletHolder;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Tests for {@link JcrBatchCommand} publication boundaries using a second repository session.
 */
public class JcrBatchCommandTest {

    private static final String ASSET = "/asset";
    private static final String RENDITIONS = ASSET + "/jcr:content/renditions";
    private static final String ORIGINAL = RENDITIONS + "/original/jcr:content";
    private static final String WEB = RENDITIONS + "/web";

    @Rule
    public final RepositoryManager repositoryManager = new RepositoryManager();

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    private Session observer;
    private Credentials credentials;

    /**
     * Starts each test with an independent, in-memory asset and an old original.
     */
    @Before
    public void setUp() throws Exception {
        observer = repositoryManager.getAdminSession();
        credentials = repositoryManager.getAdminCredentials();
        Node asset = observer.getRootNode().addNode("asset", "nt:unstructured");
        Node renditions = asset.addNode("jcr:content", "nt:unstructured")
                .addNode("renditions", "nt:unstructured");
        Node original = renditions.addNode("original", "nt:file").addNode("jcr:content", "nt:resource");
        writeBinary(original, "old original");
        observer.save();
    }

    /**
     * Simulates the competing workflow before the atomic commit, then observes both binaries after it.
     */
    @Test
    public void workflowCannotCreateRenditionBetweenAssetWrites() throws Exception {
        AtomicReference<String> observedOriginal = new AtomicReference<>();
        AtomicBoolean observedRendition = new AtomicBoolean();
        Command<Void> original = newCommand(ORIGINAL,
                session -> writeBinary(session.getNode(ORIGINAL), "new original"));
        Command<Void> rendition = newCommand(WEB, session -> {
            Node content = session.getNode(RENDITIONS).addNode("web", "nt:file")
                    .addNode("jcr:content", "nt:resource");
            writeBinary(content, "new rendition");
            observer.refresh(false);
            observedOriginal.set(readOriginal());
            observedRendition.set(observer.nodeExists(WEB));
            if ("new original".equals(observedOriginal.get())) {
                Node competing = observer.getNode(RENDITIONS).addNode("web", "nt:file")
                        .addNode("jcr:content", "nt:resource");
                writeBinary(competing, "workflow rendition");
                observer.save();
            }
        });

        executePublication(List.of(original, rendition)).get();

        Assert.assertEquals("old original", observedOriginal.get());
        Assert.assertFalse(observedRendition.get());
        observer.refresh(false);
        Assert.assertEquals("new original", readOriginal());
        Assert.assertEquals("new rendition", readBinary(observer.getNode(WEB + "/jcr:content")));
    }

    /**
     * Discards earlier writes when a later command cannot read its input.
     */
    @Test
    public void failedCommandDoesNotPersistAnyAssetChanges() throws Exception {
        AtomicReference<Session> publication = new AtomicReference<>();
        AtomicBoolean executedAfterFailure = new AtomicBoolean();
        Command<Void> original = newCommand(ORIGINAL,
                session -> writeBinary(session.getNode(ORIGINAL), "new original"));
        Command<Void> failing = newCommand(WEB, session -> {
            publication.set(session);
            session.getNode(RENDITIONS).addNode("web", "nt:unstructured");
            throw new IOException("Unable to read rendition");
        });
        Command<Void> later = newCommand(ASSET, session -> executedAfterFailure.set(true));

        Result<Void> result = executePublication(List.of(original, failing, later));
        Assert.assertFalse("The publication must report the input failure", result.isSuccess());
        Assert.assertTrue(result.toString().contains("Unable to read rendition"));
        Assert.assertTrue(result.toString().contains(WEB));

        observer.refresh(false);
        Assert.assertEquals("old original", readOriginal());
        Assert.assertFalse(observer.nodeExists(WEB));
        Assert.assertFalse(publication.get().isLive());
        Assert.assertFalse(executedAfterFailure.get());
    }

    /**
     * Changes to a type with a mandatory property without publishing an intermediate state.
     */
    @Test
    public void primaryTypeChangeDoesNotSaveBeforePublicationCompletes() throws Exception {
        observer.getNode(ASSET).addNode("metadata", "nt:unstructured");
        observer.save();
        ResourceProxy metadata = new ResourceProxy(new RepositoryPath(ASSET + "/metadata"));
        metadata.addProperty("jcr:primaryType", "custom");
        metadata.addProperty("attribute", "required value");
        Command<Void> update = new AddOrUpdateNodeCommand(repositoryManager.getRepository(), credentials,
                new CommandContext(null), null, metadata, new Slf4jLogger());
        Command<Void> checkpoint = newCommand(ASSET, session -> {
            observer.refresh(false);
            Assert.assertEquals("nt:unstructured", observer.getNode(ASSET + "/metadata").getPrimaryNodeType().getName());
            Assert.assertFalse(observer.getNode(ASSET + "/metadata").hasProperty("attribute"));
            Assert.assertEquals("custom", session.getNode(ASSET + "/metadata").getPrimaryNodeType().getName());
        });

        executePublication(List.of(update, checkpoint)).get();

        observer.refresh(false);
        Assert.assertEquals("custom", observer.getNode(ASSET + "/metadata").getPrimaryNodeType().getName());
        Assert.assertEquals("required value", observer.getNode(ASSET + "/metadata").getProperty("attribute").getString());
    }

    /**
     * Exercises primary type validation and child ordering through the same DAVEx client as publication.
     */
    @Test
    public void davExStagesTypeDependentPropertiesAndOrdering() throws Exception {
        CndImporter.registerNodeTypes(new StringReader("<review='urn:review'>\n"
                + "[review:metadata] > nt:unstructured\n"
                + "- review:managed (string) = 'server' autocreated protected\n"
                + "- title (string) = 'default' autocreated\n"
                + "+ review:details (nt:unstructured) = nt:unstructured autocreated\n"
                + "[review:mixin] mixin\n"
                + "+ review:optional (nt:unstructured) = nt:unstructured autocreated\n"
                + "[review:typed] > nt:unstructured\n"
                + "+ review:omitted (nt:unstructured) = nt:unstructured autocreated\n"
                + "+ review:protected (nt:unstructured) = nt:unstructured autocreated protected\n"
                + "+ review:metadata (review:metadata) = review:metadata autocreated\n"), observer);
        Node existing = observer.getRootNode().addNode("target", "nt:unstructured");
        existing.addMixin("review:mixin");
        existing.getNode("review:optional").remove();
        existing.addNode("obsolete", "nt:unstructured");
        observer.getRootNode().addNode("newFolderType", "nt:unstructured");
        Node folder = observer.getRootNode().addNode("folder", "nt:folder");
        folder.addNode("a", "nt:folder");
        folder.addNode("b", "nt:folder");
        observer.save();

        Repository backingRepository = repositoryManager.getRepository();
        Server server = new Server();
        ServerConnector connector = new ServerConnector(server);
        connector.setHost("127.0.0.1");
        server.addConnector(connector);
        ServletContextHandler context = new ServletContextHandler();
        ServletHolder servlet = new ServletHolder(new JcrRemotingServlet() {
            @Override
            protected Repository getRepository() {
                return backingRepository;
            }
        });
        servlet.setInitParameter(JcrRemotingServlet.INIT_PARAM_RESOURCE_PATH_PREFIX, "/server");
        servlet.setInitParameter(JcrRemotingServlet.INIT_PARAM_HOME, temporaryFolder.newFolder().getAbsolutePath());
        context.addServlet(servlet, "/server/*");
        server.setHandler(context);
        try {
            server.start();
            Repository client = new DAVExRepositoryFactory().createRepository(new RepositoryAddress(
                    "http://127.0.0.1:" + connector.getLocalPort() + "/server/default/jcr:root"));
            ResourceProxy resource = new ResourceProxy(new RepositoryPath("/folder"));
            resource.addProperty("jcr:primaryType", "sling:OrderedFolder");
            resource.addProperty("jcr:title", "new title");
            resource.addChild(new ResourceProxy(new RepositoryPath("/folder/b")));
            resource.addChild(new ResourceProxy(new RepositoryPath("/folder/a")));
            Command<Void> update = new AddOrUpdateNodeCommand(client, credentials, new CommandContext(null), null,
                    resource, new Slf4jLogger());
            Command<Void> reorder = new ReorderChildNodesCommand(client, credentials, resource, new Slf4jLogger());
            String data = "new original".repeat(8_000);
            Command<Void> binary = new JcrCommand<Void>(client, credentials, new RepositoryPath(ORIGINAL), new Slf4jLogger()) {
                @Override
                protected Void stage(Execution execution) throws RepositoryException, IOException {
                    try (InputStream input = new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8))) {
                        DavExWrites.setBinary(execution.session.getNode(ORIGINAL), "jcr:data", input, execution.binaries);
                    }
                    return null;
                }
            };
            Command<Void> invalid = new JcrCommand<Void>(client, credentials, new RepositoryPath("/invalid"), new Slf4jLogger()) {
                @Override
                protected Void execute0(Session session) throws RepositoryException {
                    session.getRootNode().addNode("invalid", "custom");
                    return null;
                }
            };
            Result<Void> rejected = new JcrBatchCommand(client, credentials, List.of(update, reorder, binary, invalid),
                    new Slf4jLogger()).execute();
            Assert.assertFalse(rejected.isSuccess());
            Assert.assertTrue(rejected.toString(), rejected.toString().contains("attribute"));
            observer.refresh(false);
            Assert.assertEquals("nt:folder", observer.getNode("/folder").getPrimaryNodeType().getName());
            Assert.assertEquals("old original", readOriginal());
            Assert.assertFalse(observer.nodeExists("/invalid"));

            new JcrBatchCommand(client, credentials, List.of(update, reorder, binary), new Slf4jLogger()).execute().get();

            observer.refresh(false);
            folder = observer.getNode("/folder");
            Assert.assertEquals("sling:OrderedFolder", folder.getPrimaryNodeType().getName());
            Assert.assertEquals("new title", folder.getProperty("jcr:title").getString());
            NodeIterator children = folder.getNodes();
            Assert.assertEquals("b", children.nextNode().getName());
            Assert.assertEquals("a", children.nextNode().getName());
            Assert.assertEquals(data, readOriginal());

            RepositoryPath targetPath = new RepositoryPath("/target");
            ResourceProxy target = new ResourceProxy(targetPath);
            target.addProperty("jcr:primaryType", "review:typed");
            ResourceProxy metadata = new ResourceProxy(targetPath.addChild("review:metadata"));
            metadata.addProperty("jcr:primaryType", "review:metadata");
            metadata.addProperty("title", "updated");
            metadata.addProperty("review:managed", "workspace");
            ResourceProxy details = new ResourceProxy(metadata.getPath().addChild("review:details"));
            details.addProperty("description", "nested");
            metadata.addChild(details);
            target.addChild(metadata);
            Command<Void> updateTarget = new AddOrUpdateNodeCommand(client, credentials, new CommandContext(null),
                    null, target, new Slf4jLogger());
            Command<Void> checkOmittedChildren = new JcrCommand<Void>(client, credentials,
                    targetPath.addChild("review:optional"), new Slf4jLogger()) {
                @Override
                protected Void execute0(Session session) throws RepositoryException {
                    Assert.assertFalse(session.nodeExists("/target/review:optional"));
                    Assert.assertFalse(session.nodeExists("/target/review:omitted"));
                    Assert.assertTrue(session.nodeExists("/target/review:protected"));
                    return null;
                }
            };
            rejected = new JcrBatchCommand(client, credentials, List.of(updateTarget, invalid),
                    new Slf4jLogger()).execute();
            Assert.assertFalse(rejected.isSuccess());
            Assert.assertTrue(rejected.toString(), rejected.toString().contains("attribute"));
            observer.refresh(false);
            Assert.assertEquals("nt:unstructured", observer.getNode("/target").getPrimaryNodeType().getName());
            Assert.assertFalse(observer.nodeExists("/target/review:metadata"));
            Assert.assertFalse(observer.nodeExists("/target/review:optional"));
            Assert.assertTrue(observer.nodeExists("/target/obsolete"));

            new JcrBatchCommand(client, credentials, List.of(updateTarget, checkOmittedChildren),
                    new Slf4jLogger()).execute().get();
            observer.refresh(false);
            Node updated = observer.getNode("/target");
            Assert.assertEquals("review:typed", updated.getPrimaryNodeType().getName());
            Assert.assertEquals("updated", updated.getProperty("review:metadata/title").getString());
            Assert.assertEquals("server", updated.getProperty("review:metadata/review:managed").getString());
            Assert.assertEquals("nested", updated.getProperty("review:metadata/review:details/description").getString());
            Assert.assertTrue(updated.hasNode("review:protected"));
            Assert.assertFalse(updated.hasNode("review:omitted"));
            Assert.assertFalse(updated.hasNode("review:optional"));
            Assert.assertFalse(updated.hasNode("obsolete"));

            ResourceProxy retypedFolder = new ResourceProxy(new RepositoryPath("/newFolderType"));
            retypedFolder.addProperty("jcr:primaryType", "sling:Folder");
            Calendar localCreated = Calendar.getInstance();
            localCreated.setTimeInMillis(0);
            retypedFolder.addProperty("jcr:created", localCreated);
            retypedFolder.addProperty("jcr:createdBy", "workspace");
            new AddOrUpdateNodeCommand(client, credentials, new CommandContext(null), null,
                    retypedFolder, new Slf4jLogger()).execute().get();
            observer.refresh(false);
            Node newFolder = observer.getNode("/newFolderType");
            Assert.assertEquals("sling:Folder", newFolder.getPrimaryNodeType().getName());
            Assert.assertNotEquals(0, newFolder.getProperty("jcr:created").getDate().getTimeInMillis());
            Assert.assertNotEquals("workspace", newFolder.getProperty("jcr:createdBy").getString());

        } finally {
            server.stop();
        }
    }

    /**
     * Opens only the part being written and closes it even if the request body cannot be sent.
     */
    @Test
    public void davExDoesNotOpenUnwrittenMultipartStreams() throws Exception {
        QValue binary = EasyMock.createMock(QValue.class);
        AtomicBoolean closed = new AtomicBoolean();
        EasyMock.expect(binary.getStream()).andReturn(new ByteArrayInputStream(new byte[] { 1 }) {
            @Override
            public void close() {
                closed.set(true);
            }
        });
        EasyMock.replay(binary);
        DavExWrites.UploadValue value = new DavExWrites.UploadValue(binary);
        InputStreamBody first = new InputStreamBody(value.getStream(), "first");
        for (int i = 0; i < 64; i++) {
            new InputStreamBody(value.getStream(), "unwritten");
        }
        OutputStream failedRequest = new OutputStream() {
            @Override
            public void write(int data) throws IOException {
                throw new IOException("Request write failed");
            }
        };

        Assert.assertThrows(IOException.class, () -> first.writeTo(failedRequest));
        Assert.assertTrue(closed.get());
        EasyMock.verify(binary);
    }

    /**
     * Includes a singleton's actual target even when the repository refuses login.
     */
    @Test
    public void loginFailureReportsSingletonTarget() throws Exception {
        Repository unavailable = EasyMock.createMock(Repository.class);
        EasyMock.expect(unavailable.login(credentials)).andThrow(new LoginException("Login refused"));
        EasyMock.replay(unavailable);
        Command<?> command = new DeleteNodeCommand(unavailable, credentials, new RepositoryPath(WEB),
                new Slf4jLogger());

        JcrBatchCommand batch = new JcrBatchCommand(unavailable, credentials, List.of(command), new Slf4jLogger());
        Result<Void> result = batch.execute();

        Assert.assertEquals(new RepositoryPath(WEB), batch.getPath());
        Assert.assertFalse(result.isSuccess());
        Assert.assertTrue(result.toString().contains(WEB));
        Assert.assertTrue(result.toString().contains("Login refused"));
        EasyMock.verify(unavailable);
    }

    /**
     * Keeps an earlier asset committed if a separate asset's group fails.
     */
    @Test
    public void separateAssetsCommitIndependently() throws Exception {
        Node assets = observer.getRootNode().addNode("assets", "nt:unstructured");
        assets.addNode("other", "nt:unstructured").addNode("jcr:content", "nt:unstructured")
                .setProperty("title", "old title");
        observer.move(ASSET, "/assets" + ASSET);
        observer.save();
        RepositoryPath root = new RepositoryPath("/assets");
        ResourceProxy folder = new ResourceProxy(root);
        ResourceProxy folderContent = new ResourceProxy(root.addChild("jcr:content"));
        folderContent.addProperty("jcr:primaryType", "nt:unstructured");
        folder.addChild(folderContent);
        folder.addChild(new ResourceProxy(root.addChild("asset")));
        ResourceProxy excluded = new ResourceProxy(root.addChild("other"));
        excluded.addProperty("jcr:primaryType", "nt:unstructured");
        folder.addChild(excluded);
        Command<Void> metadata = new AddOrUpdateNodeCommand(repositoryManager.getRepository(), credentials,
                new CommandContext(path -> path.equals(excluded.getPath()) ? FilterResult.DENY : FilterResult.ALLOW),
                null, folder, new Slf4jLogger());
        String originalPath = "/assets" + ORIGINAL;
        String otherContentPath = "/assets/other/jcr:content";
        Command<Void> original = newCommand(originalPath,
                session -> writeBinary(session.getNode(originalPath), "new original"));
        Command<Void> failing = newCommand(otherContentPath, session -> {
            session.getNode(otherContentPath).setProperty("title", "new title");
            throw new IOException("Unable to read the other asset");
        });
        List<List<Command<?>>> groups = CommandBatches.group(List.of(metadata, original, failing));
        Assert.assertEquals(List.of(List.of(metadata), List.of(original), List.of(failing)), groups);

        executePublication(groups.get(0)).get();
        executePublication(groups.get(1)).get();
        Assert.assertFalse(executePublication(groups.get(2)).isSuccess());

        observer.refresh(false);
        Assert.assertEquals("new original", readBinary(observer.getNode(originalPath)));
        Assert.assertEquals("old title", observer.getNode(otherContentPath).getProperty("title").getString());
    }

    /**
     * Accounts for content embedded in an ancestor's serialized aggregate.
     */
    @Test
    public void coveredContentAndItsSeparateBinariesShareACommit() throws Exception {
        ResourceProxy aggregate = new ResourceProxy(new RepositoryPath(ASSET));
        aggregate.addProperty("jcr:primaryType", "nt:unstructured");
        ResourceProxy content = new ResourceProxy(new RepositoryPath(ASSET + "/jcr:content"));
        content.addProperty("jcr:primaryType", "nt:unstructured");
        aggregate.addChild(content);
        Command<Void> update = new AddOrUpdateNodeCommand(repositoryManager.getRepository(), credentials,
                new CommandContext(null), null, aggregate, new Slf4jLogger());
        Command<Void> binary = newCommand(ORIGINAL,
                session -> writeBinary(session.getNode(ORIGINAL), "new original"));

        Assert.assertEquals(new RepositoryPath(ASSET), update.getBatchRoot());
        Assert.assertEquals(List.of(List.of(update, binary)), CommandBatches.group(List.of(update, binary)));
    }

    /**
     * Does not treat uncovered child references as writes to another aggregate.
     */
    @Test
    public void uncoveredContentDoesNotExpandTheBatchRoot() throws Exception {
        ResourceProxy aggregate = new ResourceProxy(new RepositoryPath(ASSET));
        aggregate.addChild(new ResourceProxy(new RepositoryPath(ASSET + "/jcr:content")));
        Command<Void> update = new AddOrUpdateNodeCommand(repositoryManager.getRepository(), credentials,
                new CommandContext(null), null, aggregate, new Slf4jLogger());

        Assert.assertNull(update.getBatchRoot());
        Assert.assertNull(newCommand("/asset/jcr:content-extra", session -> { }).getBatchRoot());
        Assert.assertEquals(new RepositoryPath(ASSET),
                newCommand("/asset/jcr:content", session -> { }).getBatchRoot());
        Assert.assertEquals(new RepositoryPath(ASSET),
                newCommand("/asset/jcr:content/component/jcr:content", session -> { }).getBatchRoot());
        Assert.assertEquals(new RepositoryPath("/"),
                newCommand("/jcr:content", session -> { }).getBatchRoot());
        Assert.assertNull(new NoOpCommand<Void>(repositoryManager.getRepository(), credentials, new Slf4jLogger())
                .getBatchRoot());
    }

    /**
     * Rejects mixed authentication contexts and malformed batches before performing any writes.
     */
    @Test
    public void rejectsCommandsFromAnotherExecutionContext() throws Exception {
        Command<Void> original = newCommand(ORIGINAL,
                session -> writeBinary(session.getNode(ORIGINAL), "new original"));
        Repository other = EasyMock.createMock(Repository.class);

        Assert.assertThrows(IllegalArgumentException.class,
                () -> new JcrBatchCommand(other, credentials, List.of(original), new Slf4jLogger()));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> new JcrBatchCommand(repositoryManager.getRepository(), repositoryManager.getAdminCredentials(),
                        List.of(original), new Slf4jLogger()));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> new JcrBatchCommand(repositoryManager.getRepository(), credentials,
                        Collections.singletonList(null), new Slf4jLogger()));
        Assert.assertThrows(NullPointerException.class,
                () -> new JcrBatchCommand(repositoryManager.getRepository(), credentials, null, new Slf4jLogger()));
        observer.refresh(false);
        Assert.assertEquals("old original", readOriginal());
    }

    private Result<Void> executePublication(List<Command<?>> commands) throws Exception {
        return new JcrBatchCommand(repositoryManager.getRepository(), credentials, commands, new Slf4jLogger()).execute();
    }

    private Command<Void> newCommand(String path, SessionOperation operation) throws Exception {
        return new JcrCommand<Void>(repositoryManager.getRepository(), credentials,
                new RepositoryPath(path), new Slf4jLogger()) {
            @Override
            protected Void execute0(Session session) throws RepositoryException, IOException {
                operation.execute(session);
                return null;
            }
        };
    }

    private void writeBinary(Node node, String contents) throws RepositoryException {
        Binary binary = node.getSession().getValueFactory()
                .createBinary(new ByteArrayInputStream(contents.getBytes(StandardCharsets.UTF_8)));
        try {
            node.setProperty("jcr:data", binary);
        } finally {
            binary.dispose();
        }
    }

    private String readOriginal() throws RepositoryException, IOException {
        return readBinary(observer.getNode(ORIGINAL));
    }

    private String readBinary(Node node) throws RepositoryException, IOException {
        Binary binary = node.getProperty("jcr:data").getBinary();
        try (InputStream stream = binary.getStream()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            binary.dispose();
        }
    }

    @FunctionalInterface
    private interface SessionOperation {
        void execute(Session session) throws RepositoryException, IOException;
    }
}
