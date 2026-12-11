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
package org.apache.sling.ide.sync.content.impl;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import org.apache.sling.ide.filter.Filter;
import org.apache.sling.ide.filter.FilterResult;
import org.apache.sling.ide.log.Logger;
import org.apache.sling.ide.serialization.SerializationKind;
import org.apache.sling.ide.serialization.SerializationKindManager;
import org.apache.sling.ide.serialization.SerializationManager;
import org.apache.sling.ide.serialization.SerializationStructure;
import org.apache.sling.ide.sync.content.SyncBatchPlanner;
import org.apache.sling.ide.sync.content.SyncCommandFactory;
import org.apache.sling.ide.sync.content.WorkspaceDirectory;
import org.apache.sling.ide.sync.content.WorkspaceFile;
import org.apache.sling.ide.sync.content.WorkspacePath;
import org.apache.sling.ide.sync.content.WorkspaceProject;
import org.apache.sling.ide.sync.content.WorkspaceResource;
import org.apache.sling.ide.transport.Command;
import org.apache.sling.ide.transport.CommandBatches;
import org.apache.sling.ide.transport.CommandBatches.Descriptor;
import org.apache.sling.ide.transport.CommandBatches.PlannedBatch;
import org.apache.sling.ide.transport.CommandContext;
import org.apache.sling.ide.transport.Repository;
import org.apache.sling.ide.transport.RepositoryException;
import org.apache.sling.ide.transport.RepositoryPath;
import org.apache.sling.ide.transport.ResourceAndInfo;
import org.apache.sling.ide.transport.ResourceProxy;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

@Component(service = {SyncCommandFactory.class, SyncBatchPlanner.class})
public class DefaultSyncCommandFactory implements SyncCommandFactory, SyncBatchPlanner {
    
    private final SerializationManager serializationManager;
    
    private final Logger logger;

    /**
     * Constructor to create this instance outside of an OSGi Container
     *
     * @param serializationManager Serialization Manager to be used which must not be null
     * @param logger Sling IDE Logger which must not be null
     */
    @Activate
    public DefaultSyncCommandFactory(@Reference SerializationManager serializationManager, @Reference Logger logger) {
        this.serializationManager = serializationManager;
        this.logger = logger;
    }

    @Override
    public Command<?> newCommandForRemovedResource(Repository repository, WorkspaceResource resource) throws IOException {
        
        if (resource.isIgnored()) {
            logger.trace("Skipping ignored resource {0}", resource);
            return null;
        }
        
        WorkspacePath resourceLocalPath = resource.getPathRelativeToSyncDir().absolute();
        RepositoryPath repositoryPath = serializationManager.getRepositoryPath(resourceLocalPath);

        FilterResult filterResult = resource.getProject().getFilter().filter(repositoryPath);
        
        logger.trace("Filter result for {0} is {1}", repositoryPath, filterResult);
        
        if (filterResult == null || filterResult == FilterResult.DENY || filterResult == FilterResult.PREREQUISITE) {
            return null;
        }
        
        // TODO - we send different parametrs to findSerializationDataFromCoveringParent 
        // for added vs removed resources
        
        // verify whether a resource being deleted does not signal that the content structure
        // was rearranged under a covering parent aggregate
        WorkspaceFile serializationFile = serializationManager.getSerializationFile(resource,
                SerializationKind.FOLDER);
        
        NodeData coveringParentData = findSerializationDataFromCoveringParent(resource, resourceLocalPath,
                serializationFile.getLocalPath(), this::readContent);
        if (coveringParentData != null) {
            logger.trace("Found covering resource data ( repository path = {0} ) for resource at {1},  skipping deletion and performing an update instead",
                            coveringParentData.path(), resource.getLocalPath());
            WorkspaceFile info = (resource instanceof WorkspaceFile) ? (WorkspaceFile) resource : null;
            return repository.newAddOrUpdateNodeCommand(new CommandContext(resource.getProject().getFilter()), info,
                    coveringParentData.content);
        }
        
        return repository.newDeleteNodeCommand(serializationManager.getRepositoryPath(resourceLocalPath));
    }
    
    @Override
    public Command<?> newCommandForAddedOrUpdatedResource(Repository repository, WorkspaceResource resource)
            throws IOException {
        return newUpdateCommand(repository, resource, buildResourceAndInfo(resource, repository, true));
    }

    /** {@inheritDoc} */
    @Override
    public <S> List<PlannedBatch> plan(Repository repository, List<S> sources,
            Function<? super S, ? extends WorkspaceResource> adapt)
            throws IOException {
        Objects.requireNonNull(repository, "repository");
        Objects.requireNonNull(adapt, "adapt");
        return CommandBatches.plan(sources, source -> describeAddOrUpdate(adapt.apply(source)),
                source -> newCommandForAddedOrUpdatedResource(repository, adapt.apply(source)));
    }

    private Descriptor describeAddOrUpdate(WorkspaceResource resource) throws IOException {
        Selection selected = select(resource, true,
                this::readStructure,
                (path, type) -> new NodeData(new SerializationStructure(path, type, List.of())));
        if (selected == null) {
            return null;
        }
        RepositoryPath path = selected.node.path();
        Set<RepositoryPath> coverage = new HashSet<>();
        if (!selected.createOnly) {
            Filter filter = resource.getProject().getFilter();
            for (SerializationStructure child : selected.node.structure.getCoveredChildren()) {
                collectInlineWrites(child, filter, coverage);
            }
        }
        return Descriptor.forContentUpdate(path, coverage);
    }

    private boolean collectInlineWrites(SerializationStructure node, Filter filter, Set<RepositoryPath> coverage) {
        boolean written = filter.filter(node.getPath()) == FilterResult.ALLOW;
        for (SerializationStructure child : node.getCoveredChildren()) {
            written |= collectInlineWrites(child, filter, coverage);
        }
        if (written) {
            coverage.add(node.getPath());
        }
        return written;
    }

    private Command<?> newUpdateCommand(Repository repository, WorkspaceResource resource, ResourceAndInfo rai)
            throws IOException {
        
        if (rai == null) {
            return null;
        }
        
        CommandContext context = new CommandContext(resource.getProject().getFilter());

        if (rai.isOnlyWhenMissing()) {
            return repository.newAddOrUpdateNodeCommand(context, rai.getInfo(), rai.getResource(),
                    Repository.CommandExecutionFlag.CREATE_ONLY_WHEN_MISSING);
        }

        return repository.newAddOrUpdateNodeCommand(context, rai.getInfo(), rai.getResource());
    }

   private NodeData findSerializationDataFromCoveringParent(WorkspaceResource localFile,
           WorkspacePath resourceLocalPath, WorkspacePath serializationFilePath, SerializationReader reader)
           throws IOException {

       logger.trace("Found plain nt:folder candidate at {0}, trying to find a covering resource for it",
localFile);
       

       WorkspacePath syncDirPath = localFile.getProject().getSyncDirectory().getLocalPath();
       WorkspacePath projectPath = localFile.getProject().getLocalPath();
       
       while (!syncDirPath.equals(serializationFilePath)) {
           serializationFilePath = serializationFilePath.getParent();
           // TODO - better check for path going outside the sync directory
           if ( serializationFilePath.asPortableString().lastIndexOf('/') == 0 ) {
               break;
           }
           
           WorkspacePath projectRelativePath = projectPath.relativize(serializationFilePath);
           WorkspaceDirectory folderWithPossibleSerializationFile = localFile.getProject().getDirectory(projectRelativePath);
           
           if (!folderWithPossibleSerializationFile.exists()) {
               logger.trace("No folder found at {0}, moving up to the next level", serializationFilePath);
               continue;
           }

           // it's safe to use a specific SerializationKind since this scenario is only valid for METADATA_PARTIAL
           // coverage
           WorkspaceFile possibleSerializationFile = serializationManager.getSerializationFile(
                   folderWithPossibleSerializationFile,
                   SerializationKind.METADATA_PARTIAL);

           logger.trace("Looking for serialization data in {0}", possibleSerializationFile);
           if (serializationManager.isSerializationFile(possibleSerializationFile)) {
               
               if (!possibleSerializationFile.exists()) {
                   logger.trace("Potential serialization data file {0} does not exist, moving up to the next level",
                           possibleSerializationFile.getLocalPath());
                   continue;
               }
               
               NodeData serializationData = reader.read(possibleSerializationFile);

               RepositoryPath repositoryPath = serializationManager.getRepositoryPath(resourceLocalPath);
               RepositoryPath potentialPath = serializationData.path();
               NodeData descendant = serializationData.coveredDescendant(repositoryPath);

               logger.trace(
                       "Found possible serialization data at {0}. Resource :{1} ; our resource: {2}. Covered: {3}",
                       possibleSerializationFile, potentialPath, repositoryPath, descendant != null);
               return descendant;
           }
       }

       return null;
   }

   @Override
   public ResourceAndInfo buildResourceAndInfo(WorkspaceResource resource, Repository repository) throws IOException {
       return buildResourceAndInfo(resource, repository, false);
   }

   private ResourceAndInfo buildResourceAndInfo(WorkspaceResource resource, Repository repository,
           boolean publishIncludedDescendants) throws IOException {
       Selection selected = select(resource, publishIncludedDescendants,
               this::readContent,
               (path, type) -> new NodeData(new ResourceProxy(path, Collections.singletonMap(
                       Repository.JCR_PRIMARY_TYPE, (Object) type))));
       if (selected == null) {
           return null;
       }
       if (selected.createOnly) {
           return new ResourceAndInfo(new ResourceProxy(selected.node.path()), null, true);
       }
       if (selected.serializationFile != null) {
           normaliseResourceChildren(selected.serializationFile, selected.node.content, repository);
       }
       return new ResourceAndInfo(selected.node.content, selected.info);
   }

   private NodeData readContent(WorkspaceFile file) throws IOException {
       return new NodeData(requireSerialization(file, serializationManager.readSerializationData(file)));
   }

   private NodeData readStructure(WorkspaceFile file) throws IOException {
       return new NodeData(requireSerialization(file, serializationManager.readSerializationStructure(file)));
   }

   private static <T> T requireSerialization(WorkspaceFile file, T data) throws IOException {
       if (data == null) {
           throw new IOException("Serialization file is no longer available: " + file.getPathRelativeToSyncDir());
       }
       return data;
   }

   private Selection select(WorkspaceResource resource, boolean publishIncludedDescendants,
           SerializationReader reader, PlainNodeFactory plainNodeFactory) throws IOException {

       if ( !resource.exists() ) {
           return null;
       }

       if ( resource.isIgnored()) {
           logger.trace("Skipping team-private resource {0}", resource);
           return null;
       }

       Long modificationTimestamp = (Long) resource.getTransientProperty(PN_IMPORT_MODIFICATION_TIMESTAMP);

       if (modificationTimestamp != null && modificationTimestamp >= resource.getLastModified()) {
           logger.trace("Change for resource {0} ignored as the import timestamp {1} >= modification timestamp {2}",
                           resource, modificationTimestamp, resource.getLastModified());
           return null;
       }

       WorkspaceFile info = (resource instanceof WorkspaceFile) ? (WorkspaceFile) resource : null;
       logger.trace("For {0} built fileInfo {1}", resource, info);

       NodeData node;
       WorkspaceFile serializationFile = null;

       if (info != null && serializationManager.isSerializationFile((WorkspaceFile) resource)) {
           serializationFile = info;
           node = reader.read(info);

           // Extended FileVault aggregates store the binary beside the .dir metadata directory.
           String primaryType = node.primaryType();
           if (Repository.NT_FILE.equals(primaryType)) {
               WorkspaceDirectory metadataDirectory = info.getParent();
               String directoryName = metadataDirectory.getName();
               info = null;
               if (directoryName.endsWith(".dir")) {
                   WorkspaceProject project = resource.getProject();
                   WorkspacePath parentPath = project.getLocalPath()
                           .relativize(metadataDirectory.getLocalPath().getParent());
                   String binaryName = directoryName.substring(0, directoryName.length() - ".dir".length());
                   WorkspaceFile binary = project.getDirectory(parentPath).getFile(new WorkspacePath(binaryName));
                   if (binary.exists()) {
                       info = binary;
                   }
               }
           }
       } else {

           // TODO - move logic to serializationManager
           // possible .dir serialization holder
           if (resource instanceof WorkspaceDirectory && resource.getName().endsWith(".dir")) {
               WorkspaceDirectory folder = (WorkspaceDirectory) resource;
               WorkspaceResource contentXml = folder.getFile(new WorkspacePath(".content.xml"));
               // .dir serialization holder ; nothing to process here, the .content.xml will trigger the actual work
               if (contentXml.exists() && (contentXml instanceof WorkspaceFile)
                       && serializationManager.isSerializationFile((WorkspaceFile) contentXml)) {
                   return null;
               }
           }

           SerializationKind kind = info == null ? SerializationKind.FOLDER : SerializationKind.FILE;
           String type = info == null ? Repository.NT_FOLDER : Repository.NT_FILE;
           WorkspacePath location = resource.getPathRelativeToSyncDir();
           WorkspaceFile candidate = serializationManager.getSerializationFile(resource, kind);
           if (candidate.exists()) {
               serializationFile = candidate;
               node = reader.read(candidate);
           } else {
               node = info == null ? findSerializationDataFromCoveringParent(resource, location,
                       candidate.getLocalPath(), reader) : null;
               if (node == null) {
                   node = plainNodeFactory.create(serializationManager.getRepositoryPath(location), type);
               }
           }
       }

       Filter filter = resource.getProject().getFilter();
       FilterResult filterResult = filter.filter(node.path());
       if (filterResult == FilterResult.ALLOW) {
           return new Selection(node, serializationFile, info, false);
       }
       if (publishIncludedDescendants && node.hasIncludedDescendant(filter)) {
           // Keep the aggregate so the transport can publish the included descendants and create missing ancestors.
           return new Selection(node, serializationFile, null, false);
       }
       if (filterResult == FilterResult.PREREQUISITE && !"/".equals(node.path().asString())) {
           // Let the repository choose the primary type for a prerequisite without included inline content.
           return new Selection(node, null, null, true);
       }
       return null;
   }

   private static <T> boolean hasIncludedDescendant(T resource, Filter filter, Function<T, RepositoryPath> path,
           Function<T, List<T>> children) {
       for (T child : children.apply(resource)) {
           if (filter.filter(path.apply(child)) == FilterResult.ALLOW
                   || hasIncludedDescendant(child, filter, path, children)) {
               return true;
           }
       }
       return false;
   }
   
   private static final class NodeData {
       private final ResourceProxy content;
       private final SerializationStructure structure;

       private NodeData(ResourceProxy content) {
           this.content = Objects.requireNonNull(content, "content");
           this.structure = null;
       }

       private NodeData(SerializationStructure structure) {
           this.content = null;
           this.structure = Objects.requireNonNull(structure, "structure");
       }

       private RepositoryPath path() {
           return content != null ? content.getPath() : structure.getPath();
       }

       private String primaryType() {
           return content != null ? (String) content.getProperties().get(Repository.JCR_PRIMARY_TYPE)
                   : structure.getPrimaryType();
       }

       private boolean hasIncludedDescendant(Filter filter) {
           return content != null
                   ? DefaultSyncCommandFactory.hasIncludedDescendant(content, filter, ResourceProxy::getPath,
                           ResourceProxy::getCoveredChildren)
                   : DefaultSyncCommandFactory.hasIncludedDescendant(structure, filter, SerializationStructure::getPath,
                           SerializationStructure::getCoveredChildren);
       }

       private NodeData coveredDescendant(RepositoryPath path) {
           if (content != null) {
               return content.covers(path) ? new NodeData(content.getChild(path)) : null;
           }
           SerializationStructure descendant = structure.getCoveredDescendant(path);
           return descendant == null ? null : new NodeData(descendant);
       }
   }

   private static final class Selection {
       private final NodeData node;
       private final WorkspaceFile serializationFile;
       private final WorkspaceFile info;
       private final boolean createOnly;

       private Selection(NodeData node, WorkspaceFile serializationFile, WorkspaceFile info, boolean createOnly) {
           this.node = node;
           this.serializationFile = serializationFile;
           this.info = info;
           this.createOnly = createOnly;
       }
   }

   @FunctionalInterface
   private interface PlainNodeFactory {
       NodeData create(RepositoryPath path, String type);
   }

   @FunctionalInterface
   private interface SerializationReader {
       NodeData read(WorkspaceFile file) throws IOException;
   }
   
   /**
    * Normalises the of the specified <tt>resourceProxy</tt> by comparing the serialization data and the filesystem
    * data
    * 
    * @param serializationFile the file which contains the serialization data
    * @param resourceProxy the resource proxy
    * @param syncDirectory the sync directory
    * @param repository TODO
    * @throws CoreException
    */
   private void normaliseResourceChildren(WorkspaceFile serializationFile, ResourceProxy resourceProxy,
           Repository repository) {
       // TODO - this logic should be moved to the serializationManager
       try {
           SerializationKindManager skm = new SerializationKindManager();
           skm.init(repository);

           String primaryType = (String) resourceProxy.getProperties().get(Repository.JCR_PRIMARY_TYPE);
           List<String> mixinTypesList = getMixinTypes(resourceProxy);
           SerializationKind serializationKind = skm.getSerializationKind(primaryType, mixinTypesList);

           if (serializationKind == SerializationKind.METADATA_FULL) {
               return;
           }
       } catch (RepositoryException e) {
           // TODO proper exception handling
           throw new RuntimeException(e);
       }

       WorkspacePath serializationDirectoryPath = serializationFile.getLocalPath().getParent();

       Iterator<ResourceProxy> childIterator = resourceProxy.getChildren().iterator();
       Map<String, WorkspaceResource> extraChildResources = new HashMap<>();
       for (WorkspaceResource member : serializationFile.getParent().getChildren()) {
           if (member.equals(serializationFile)) {
               continue;
           }
           extraChildResources.put(member.getName(), member);
       }

       while (childIterator.hasNext()) {
           ResourceProxy child = childIterator.next();
           String childName = child.getPath().getName();
           String osChildName = serializationManager.getLocalName(childName);

           // covered children might have a FS representation, depending on their child nodes, so
           // accept a directory which maps to their name
           extraChildResources.remove(osChildName);

           // covered children do not need a filesystem representation
           if (resourceProxy.covers(child.getPath())) {
               continue;
           }

           WorkspacePath childPath = serializationDirectoryPath.append(osChildName);

           WorkspaceResource childResource = serializationFile.getParent().getDirectory(new WorkspacePath(osChildName));
           if (!childResource.exists()) {
               logger.trace("For resource at with serialization data {0} the serialized child resource at {1} does not exist in the filesystem and will be ignored",
                               serializationFile, childPath);
               childIterator.remove();
           }
       }

       for ( WorkspaceResource extraChildResource : extraChildResources.values()) {
           WorkspacePath extraChildResourcePath = extraChildResource.getPathRelativeToSyncDir();
           resourceProxy.addChild(new ResourceProxy(serializationManager
                   .getRepositoryPath(extraChildResourcePath)));
           
           logger.trace("For resource at with serialization data {0} the found a child resource at {1} which is not listed in the serialized child resources and will be added",
                           serializationFile, extraChildResource);
       }
   }
   
   private List<String> getMixinTypes(ResourceProxy resourceProxy) {

       Object mixinTypesProp = resourceProxy.getProperties().get(Repository.JCR_MIXIN_TYPES);

       if (mixinTypesProp == null) {
           return Collections.emptyList();
       }

       if (mixinTypesProp instanceof String) {
           return Collections.singletonList((String) mixinTypesProp);
       }

       return Arrays.asList((String[]) mixinTypesProp);
   }
   
    @Override
    public Command<Void> newReorderChildNodesCommand(Repository repository, WorkspaceResource resource) throws IOException {
        ResourceAndInfo rai = buildResourceAndInfo(resource, repository);

        if (rai == null || rai.isOnlyWhenMissing()) {
            return null;
        }

        return repository.newReorderChildNodesCommand(rai.getResource());
    }
}
