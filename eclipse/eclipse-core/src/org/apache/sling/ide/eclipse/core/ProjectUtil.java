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
package org.apache.sling.ide.eclipse.core;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.Predicate;

import org.apache.sling.ide.eclipse.core.internal.Activator;
import org.apache.sling.ide.eclipse.core.internal.ProjectHelper;
import org.apache.sling.ide.filter.Filter;
import org.apache.sling.ide.filter.FilterLocator;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ProjectScope;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.QualifiedName;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.IScopeContext;
import org.osgi.service.prefs.BackingStoreException;

public abstract class ProjectUtil {

    private static final String PROPERTY_SYNC_ROOT = Activator.PLUGIN_ID + ".content_sync_root";
    private static final String PROPERTY_GENERATED_PACKAGE_DIRECTORY = Activator.PLUGIN_ID + ".generated_package_directory";
    private static final String PROPERTY_PROVISIONING_MODEL_DIR = Activator.PLUGIN_ID + ".provisioning_model_dir";
    private static final String PROPERTY_FEATURE_MODEL_DIR = Activator.PLUGIN_ID + ".feature_model_dir";
    
    private static final String PROPERTY_SYNC_ROOT_DEFAULT_VALUE = "jcr_root";
    
    private static final QualifiedName PROPERTY_SYNC_ROOT_OLD = new QualifiedName(Activator.PLUGIN_ID, "sync_root");

    public static IFolder getSyncDirectory(IProject project) {
    	if (project==null) {
    		return null;
    	}
		if (!project.isOpen()) {
			return null;
		} else if (!ProjectHelper.isContentProject(project)) {
			return null;
		}
		IPath syncDirectoryValue = ProjectUtil.getSyncDirectoryValue(project);
		if (syncDirectoryValue==null || syncDirectoryValue.isEmpty()) {
			return null;
		}
		IResource syncDir = project.findMember(syncDirectoryValue);
		if (syncDir==null || !(syncDir instanceof IFolder)) {
			return null;
		}
		return (IFolder) syncDir;
    }
    
    /**
     * Returns the value of the sync directory configured for a project.
     * 
     * <p>
     * The value is returned as a relative path to the project's location. If the property value is not set, it defaults
     * to {@value #PROPERTY_SYNC_ROOT_DEFAULT_VALUE}.
     * </p>
     * 
     * @param project the project, must not be null
     * @return the value of the sync directory
     */
    public static IPath getSyncDirectoryValue(IProject project) {
        
        // for compatibility reasons, read the old value first
        String oldValue = null;
        try {
            oldValue = project.getPersistentProperty(PROPERTY_SYNC_ROOT_OLD);
        } catch (CoreException e) {
            Activator.getDefault().getPluginLogger().trace("Failed retrieving old values for content sync root for project " + project.getName(), e);
        }


        // read a value from the new store, returning a default if none is found 
        IScopeContext projectScope = new ProjectScope(project);
        IEclipsePreferences projectNode = projectScope.getNode(Activator.PLUGIN_ID);
        if ( projectNode == null ) {
            String value;
            // try to read from old values
            if ( oldValue != null ) {
                value = oldValue;
            } else {
                value = PROPERTY_SYNC_ROOT_DEFAULT_VALUE;
            }
            return Path.fromOSString(value);
        }
        
        // if no new value if found and an old value exists, use the old value and save it in the new store
        String value = projectNode.get(PROPERTY_SYNC_ROOT, null);
        if ( value == null && oldValue != null ) {
            value = oldValue;
            setSyncDirectoryPath(project, Path.fromPortableString(value));
        }
        
        // it is now safe to delete the value from the old store
        if ( oldValue != null ) {
            try {
                project.setPersistentProperty(PROPERTY_SYNC_ROOT_OLD, null);
            } catch (CoreException e) {
                Activator.getDefault().getPluginLogger().error(e.getMessage(), e);
            }
        }

        // convert and return
        // TODO central place for defaults
        if (value == null) {
            return Path.fromOSString(PROPERTY_SYNC_ROOT_DEFAULT_VALUE);
        } else {
            return Path.fromPortableString(value);
        }
    }
    
    public static File getSyncDirectoryFile(IProject project) {
        return new File(project.getLocation().toFile(), getSyncDirectoryValue(project).toString());
    }

    public static IPath getSyncDirectoryFullPath(IProject project) {

        return project.getFolder(getSyncDirectoryValue(project)).getFullPath();
    }

    /**
     * Sets the value of the sync directory configured for a project
     * 
     * <p>
     * The value must be a path relative to the project's location.
     * </p>
     * 
     * @param project the project, must not be null
     * @param path the value
     */
    public static void setSyncDirectoryPath(IProject project, IPath path) {
        
        setPathPersistentProperty(project, path, PROPERTY_SYNC_ROOT);
    }

	private static void setPathPersistentProperty(IProject project, IPath path, String propertyName) {
		
        IScopeContext projectScope = new ProjectScope(project);
        IEclipsePreferences projectNode = projectScope.getNode(Activator.PLUGIN_ID);
        if ( projectNode != null ) {
            if (path == null) {
                projectNode.remove(propertyName);
            } else {
                projectNode.put(propertyName, path.toPortableString());
            }
            try {
                projectNode.flush();
            } catch (BackingStoreException e) {
                Activator.getDefault().getPluginLogger().error(e.getMessage(), e);
            }
        }
	}

	public static IPath getProvisioningModelPath(IProject project) {
	    
	    return getProjectPath(project, ProjectHelper::isLaunchpadProject, PROPERTY_PROVISIONING_MODEL_DIR);

	}
	
    private static IPath getProjectPath(IProject project, Predicate<IProject> requiredTest, String key) {
        
        if ( project == null || !project.isOpen() || !requiredTest.test(project)) {
            return null;
        }
        
        IScopeContext projectScope = new ProjectScope(project);
        IEclipsePreferences projectNode = projectScope.getNode(Activator.PLUGIN_ID);
        if ( projectNode == null ) {
            return null;
        }
        
        String propertyValue = projectNode.get(key, null);
        if ( propertyValue == null ) {
            return null;
        }
        
        return Path.fromPortableString(propertyValue);
    }
	
	public static void setProvisioningModelPath(IProject project, IPath modelPath) {
		
		setPathPersistentProperty(project, modelPath, PROPERTY_PROVISIONING_MODEL_DIR);
		
	}
	
    public static IPath getFeatureModelPath(IProject project) {
        
        return getProjectPath(project, ProjectHelper::isFeatureProject, PROPERTY_FEATURE_MODEL_DIR);
    }
    
    public static void setFeatureModelPath(IProject project, IPath modelPath) {

        setPathPersistentProperty(project, modelPath, PROPERTY_FEATURE_MODEL_DIR);

    }

    /**
     * Sets the project-relative directory containing the generated package metadata.
     * A null path clears the setting and restores conventional source lookup.
     */
    public static void setGeneratedPackageDirectory(IProject project, IPath path) {
        setPathPersistentProperty(project, path, PROPERTY_GENERATED_PACKAGE_DIRECTORY);
    }

    private static IPath getGeneratedPackageDirectory(IProject project) {
        return getProjectPath(project, ProjectHelper::isContentProject, PROPERTY_GENERATED_PACKAGE_DIRECTORY);
    }

    /**
     * Loads a filter for the specified project
     * 
     * @param project the project to find a filter for
     * @return the found filter or null
     * @throws CoreException if the filter cannot be read, including when a configured generated filter is missing
     */
    public static Filter loadFilter(final IProject project) throws CoreException {

        IFolder syncFolder = getSyncDirectory(project);
        if (syncFolder == null) {
            return null;
        }

        IPath generatedDirectory = getGeneratedPackageDirectory(project);
        FilterLocator locator = Activator.getDefault().getFilterLocator();
        IFile filterFile = findFilterFile(syncFolder, generatedDirectory, locator);
        if (filterFile != null && filterFile.exists()) {
            try (InputStream contents = filterFile.getContents()) {
                return locator.loadFilter(contents);
            } catch (CoreException | IOException e) {
                String message = "Failed loading filter for project " + project.getName()
                        + " from " + filterFile.getProjectRelativePath().makeAbsolute() + ".";
                throw filterError(message, generatedDirectory != null, e);
            }
        }
        if (generatedDirectory != null) {
            IPath location = filterFile == null ? generatedDirectory : filterFile.getProjectRelativePath();
            throw filterError("No generated filter for project " + project.getName()
                    + " at " + location.makeAbsolute() + ".", true, null);
        }
        return null;
    }

    private static CoreException filterError(String message, boolean generated, Throwable cause) {
        if (generated) {
            message += " Run a full build in Eclipse to regenerate the FileVault filter.";
        }
        return new CoreException(new Status(IStatus.ERROR, Activator.PLUGIN_ID, message, cause));
    }

    /**
     * Finds the path to a filter defined for the project
     * 
     * @param project the project
     * @return the path to the filter defined in the project, or null if no filter is found
     */
    public static IPath findFilterPath(final IProject project) {

        IFolder syncFolder = ProjectUtil.getSyncDirectory(project);
        if (syncFolder == null) {
            return null;
        }

        IFile filterFile = findFilterFile(syncFolder, getGeneratedPackageDirectory(project),
                Activator.getDefault().getFilterLocator());
        return filterFile != null && filterFile.exists() ? filterFile.getLocation() : null;
    }

    private static IFile findFilterFile(IFolder syncFolder, IPath generatedDirectory, FilterLocator locator) {
        IProject project = syncFolder.getProject();
        IPath syncLocation = syncFolder.getLocation();
        if (syncLocation == null) {
            return null;
        }
        IPath generatedLocation = null;
        if (generatedDirectory != null) {
            generatedLocation = generatedDirectory.isEmpty() ? project.getLocation()
                    : project.getFolder(generatedDirectory).getLocation();
            if (generatedLocation == null) {
                return null;
            }
        }
        File filter = locator.findFilterLocation(syncLocation.toFile(),
                generatedLocation == null ? null : generatedLocation.toFile());
        if (filter == null) {
            return null;
        }
        IPath filterLocation = Path.fromOSString(filter.getAbsolutePath());
        if (generatedLocation != null) {
            IPath relativeFilter = filterLocation.makeRelativeTo(generatedLocation);
            return generatedLocation.isPrefixOf(filterLocation) && !relativeFilter.isEmpty()
                    ? project.getFile(generatedDirectory.append(relativeFilter)) : null;
        }
        return project.getWorkspace().getRoot().getFileForLocation(filterLocation);
    }

    /**
     * Verifies if a resource is inside the content sync root for its defined project
     * 
     * @param resource
     * @return true if the resource is inside the content sync root
     */
    public static boolean isInsideContentSyncRoot(IResource resource) {

        if (resource == null) {
            return false;
        }

        IFolder syncRoot = getSyncDirectory(resource.getProject());
        if (syncRoot == null) {
            return false;
        }

        return syncRoot.getFullPath().isPrefixOf(resource.getFullPath());
    }

    private ProjectUtil() {

    }
}
