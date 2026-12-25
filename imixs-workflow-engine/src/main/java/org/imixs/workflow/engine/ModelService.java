/****************************************************************************
 * Copyright (c) 2022-2025 Imixs Software Solutions GmbH and others.
 * https://www.imixs.com
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * This Source Code may also be made available under the terms of the
 * GNU General Public License, version 2 or later (GPL-2.0-or-later),
 * which is available at https://www.gnu.org/licenses/old-licenses/gpl-2.0.html
 *
 * SPDX-License-Identifier: EPL-2.0 OR GPL-2.0-or-later
 ****************************************************************************/

package org.imixs.workflow.engine;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import javax.xml.transform.TransformerException;

import org.imixs.workflow.FileData;
import org.imixs.workflow.ItemCollection;
import org.imixs.workflow.Plugin;
import org.imixs.workflow.WorkflowKernel;
import org.imixs.workflow.bpmn.BPMNUtil;
import org.imixs.workflow.engine.plugins.CoreWorkflowPlugin;
import org.imixs.workflow.engine.plugins.MetaWorkflowPlugin;
import org.imixs.workflow.exceptions.AccessDeniedException;
import org.imixs.workflow.exceptions.ModelException;
import org.openbpmn.bpmn.BPMNModel;
import org.openbpmn.bpmn.elements.BPMNProcess;
import org.openbpmn.bpmn.exceptions.BPMNModelException;
import org.openbpmn.bpmn.util.BPMNModelFactory;

import jakarta.annotation.Resource;
import jakarta.annotation.security.DeclareRoles;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Singleton;
import jakarta.inject.Inject;

/**
 * The ModelService provides methods to load and save BPMNModel data form the
 * Database and methods to find model versions based on meta information.
 * <p>
 * Note: BPMModel instances are not Thread save. For this reason the service the
 * method getBPMNModel returns an exclusive version of a BPMNModel object.
 * 
 * 
 * @see org.imixs.workflow.ModelManager
 * @see org.imixs.workflow.jee.ejb.ModelManager
 * @author rsoika
 * 
 */
@DeclareRoles({ "org.imixs.ACCESSLEVEL.NOACCESS", "org.imixs.ACCESSLEVEL.READERACCESS",
        "org.imixs.ACCESSLEVEL.AUTHORACCESS", "org.imixs.ACCESSLEVEL.EDITORACCESS",
        "org.imixs.ACCESSLEVEL.MANAGERACCESS" })
@RolesAllowed({ "org.imixs.ACCESSLEVEL.NOACCESS", "org.imixs.ACCESSLEVEL.READERACCESS",
        "org.imixs.ACCESSLEVEL.AUTHORACCESS", "org.imixs.ACCESSLEVEL.EDITORACCESS",
        "org.imixs.ACCESSLEVEL.MANAGERACCESS" })
@Singleton
public class ModelService {

    private static final Logger logger = Logger.getLogger(ModelService.class.getName());

    // item of the model definitions holding the plugin list
    public static final String ITEM_PLUGINS = "txtplugins";

    // BPMNModel store
    private final ConcurrentHashMap<String, BPMNModelData> modelDataStore = new ConcurrentHashMap<>();

    @Inject
    protected DocumentService documentService;

    @Resource
    protected SessionContext ctx;

    public ModelService() {
        super();
    }

    /**
     * This method loads all existing Model Entities from the database and adds the
     * BPMNModel objects into the ModelManager.
     * <p>
     * The method also checks the stored models for duplicates and removes
     * deprecated duplicated model entities from the database.
     * 
     * @throws AccessDeniedException
     */
    public void initModels() throws AccessDeniedException {
        boolean debug = logger.isLoggable(Level.FINE);
        logger.info("├── initializing models...");
        // cleard all old versions
        modelDataStore.clear();

        // first remove existing model entities
        Collection<ItemCollection> col = documentService.getDocumentsByType("model");
        logger.finest("...found " + col.size() + " model entities");
        List<ItemCollection> deprecatedModelEntities = new ArrayList<>();
        for (ItemCollection modelEntity : col) {
            logger.finest(".. " + modelEntity.getItemValueString("name") + " created -> "
                    + modelEntity.getItemValueDate("$created"));
            List<FileData> files = modelEntity.getFileData();
            for (FileData file : files) {
                if (debug) {
                    logger.log(Level.FINEST, "......loading file:{0}", file.getName());
                }
                byte[] rawData = file.getContent();
                InputStream bpmnInputStream = new ByteArrayInputStream(rawData);
                try {
                    BPMNModel model = BPMNModelFactory.read(bpmnInputStream);
                    String version = BPMNUtil.getVersion(model);
                    // test if model is a deprecated duplicate entry!
                    if (this.hasModelVersion(version)) {
                        logger.warning("│   ├── duplicated Model Entity found (" + modelEntity.getUniqueID()
                                + ") for model version '" + version
                                + "' - entity will be removed!");
                        deprecatedModelEntities.add(modelEntity);
                    } else {
                        logger.log(Level.INFO, "│   ├── loaded model: {0} ▶ {1}  ({2})", new Object[] { file.getName(),
                                BPMNUtil.getVersion(model), modelEntity.getUniqueID() });
                        // Add the model into the ModelService
                        this.addModelData(version, model, modelEntity);
                    }
                } catch (BPMNModelException e) {
                    logger.log(Level.WARNING, "Failed to load model ''{0}'' : {1}",
                            new Object[] { file.getName(), e.getMessage() });
                }
            }
        }

        // remove duplicated entries (this should not happen!)
        if (deprecatedModelEntities.size() > 0) {
            for (ItemCollection deprecatedEntry : deprecatedModelEntities) {
                documentService.remove(deprecatedEntry);
            }
        }
    }

    /**
     * Adds a BPMNModel with its metadata into the local model store.
     * <p>
     * If no metadata is provided, the method creates a metadata object holding the
     * BPMN raw data as a FileData object. The raw data is needed to create a new
     * instance of the model in {@link #getBPMNModel(String)}.
     * <p>
     * The Method does not store the data in the database. To store new model data
     * call {@code saveModel}
     *
     */
    public void addModelData(String version, BPMNModel model, ItemCollection metadata) {

        // if metaData not provided create one on the fly...
        if (metadata == null) {
            metadata = new ItemCollection();
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            try {
                model.writeToOutputStream(model.getDoc(), outputStream);
                metadata.addFileData(new FileData("model.bpmn", outputStream.toByteArray(), "application/xml", null));
            } catch (TransformerException e) {
                logger.warning("Failed to convert model '" + version + "' to byte[]: " + e.getMessage());
            }
        }

        modelDataStore.put(version, new BPMNModelData(version, model, metadata));
    }

    /**
     * returns a sorted String list of all stored model versions
     * 
     * @return
     */
    public List<String> getVersions() {
        List<String> versions = new ArrayList<>(modelDataStore.keySet());
        Collections.sort(versions);
        return versions;
    }

    /**
     * This method loads a Model metadata form the internal model store.
     * <p>
     * To access a BPMNModel object directly use the method
     * {@code getModel(version)}
     * 
     * @return the ItemCollection with the model meta data
     * @throws ModelException
     */
    public ItemCollection loadModelMetaData(String version) throws ModelException {
        if (version == null || version.isBlank()) {
            throw new ModelException(ModelException.INVALID_ID,
                    "Failed to load model - model version is empty!");
        }
        BPMNModelData modelData = modelDataStore.get(version);
        ItemCollection result = modelData.metadata;
        if (result == null) {
            logger.severe("invalid model version!");
            throw new ModelException(ModelException.INVALID_ID,
                    "Failed to load model - invalid model version: '" + version + "'");
        }
        return result;
    }

    /**
     * This method should return a thread save version of a stored BPMN Model
     * 
     * @param version
     * @return
     * @throws ModelException
     */
    public BPMNModel getBPMNModel(String version) throws ModelException {
        if (version == null || version.isBlank()) {
            throw new ModelException(ModelException.INVALID_ID,
                    "Failed to get model - version is empty!");
        }
        BPMNModelData modelData = modelDataStore.get(version);
        if (modelData == null) {
            throw new ModelException(ModelException.INVALID_ID,
                    "Failed to get model, not found in modelDataStore: '" + version + "'");
        }
        if (modelData.metadata.getFileData().size() == 0) {
            throw new ModelException(ModelException.INVALID_ID,
                    "Failed to get model, BPMN raw data for model version: '" + version + "'' is empty");
        }
        // get raw data from metadata
        FileData fileData = modelData.metadata.getFileData().get(0);
        InputStream inputStream = new ByteArrayInputStream(fileData.getContent());
        BPMNModel modelClone;
        try {
            // create a new instance of BPMNModel
            modelClone = BPMNModelFactory.read(inputStream);
        } catch (BPMNModelException e) {
            throw new ModelException(ModelException.INVALID_ID,
                    "Failed to get model, BPMN raw data invalid for model version: '" + version + "'", e);
        }
        return modelClone;

    }

    /**
     * Removes a BPMNModel form the local model store
     */
    public void removeModelData(String version) {
        modelDataStore.remove(version);
    }

    /**
     * Returns true if the given Model Version exists in the local store
     * <p>
     * 
     * @param group
     * @return
     */
    public boolean hasModelVersion(String version) {
        return modelDataStore.containsKey(version);

    }

    /**
     * This method returns a sorted list of all model groups over all models.
     * <p>
     * Note: A workflow group may exist in different models by the same name!
     * 
     * @param group
     * @return
     */
    public List<String> findAllWorkflowGroups() {
        List<String> result = new ArrayList<String>();
        for (Map.Entry<String, BPMNModelData> entry : modelDataStore.entrySet()) {
            BPMNModelData modelData = entry.getValue();
            BPMNModel model = modelData.bpmnModel;
            List<BPMNProcess> processList = model.getBpmnProcessList();
            for (BPMNProcess _process : processList) {
                String name = _process.getName();
                if (!result.contains(name)) {
                    result.add(name);
                }
            }
        }
        // sort result
        Collections.sort(result);
        return result;
    }

    /**
     * Returns true if the model with the given version is a meta model. A meta
     * model registers the {@link MetaWorkflowPlugin} in its plugin list (item
     * {@code txtplugins} of the definitions).
     *
     * @param version - model version
     * @return true if the model exists and is a meta model
     */
    public boolean isMetaModel(String version) {
        return hasPlugin(version, MetaWorkflowPlugin.class);
    }

    /**
     * Returns true if the given BPMN model is a meta model, e.g. a model posted by
     * a modeler that is not registered in the model store.
     * <p>
     * The method is static and needs no container, so it can be used by any
     * class working on a BPMN model.
     *
     * @param model - BPMN model
     * @return true if the model is a meta model
     */
    public static boolean isMetaModel(BPMNModel model) {
        return hasPlugin(model, MetaWorkflowPlugin.class);
    }

    /**
     * Returns true if the model with the given version is a core model. A core
     * model registers the {@link CoreWorkflowPlugin} in its plugin list (item
     * {@code txtplugins} of the definitions). Only core models can be started or
     * selected by a meta model.
     *
     * @param version - model version
     * @return true if the model exists and is a core model
     */
    public boolean isCoreModel(String version) {
        return hasPlugin(version, CoreWorkflowPlugin.class);
    }

    /**
     * Returns true if the given BPMN model is a core model, e.g. a model posted by
     * a modeler that is not registered in the model store.
     * <p>
     * The method is static and needs no container, so it can be used by any
     * class working on a BPMN model.
     *
     * @param model - BPMN model
     * @return true if the model is a core model
     */
    public static boolean isCoreModel(BPMNModel model) {
        return hasPlugin(model, CoreWorkflowPlugin.class);
    }

    /**
     * Returns true if the registered model with the given version registers the
     * plugin class. The definition was resolved once when the model was added.
     * 
     * @param version     - model version
     * @param pluginClass - plugin class
     * @return true if the model exists and registers the plugin
     */
    private boolean hasPlugin(String version, Class<? extends Plugin> pluginClass) {
        BPMNModelData data = version == null ? null : modelDataStore.get(version);
        return data != null && hasPlugin(data.definition, pluginClass);
    }

    /**
     * Returns true if the given BPMN model registers the plugin class. The
     * definition is resolved on each call.
     */
    private static boolean hasPlugin(BPMNModel model, Class<? extends Plugin> pluginClass) {
        return model != null
                && hasPlugin(BPMNUtil.getExtensionItems(model, model.getDefinitions()), pluginClass);
    }

    /**
     * Returns true if the plugin list (item {@code txtplugins}) of the given model
     * definition contains the plugin class.
     */
    private static boolean hasPlugin(ItemCollection definition, Class<? extends Plugin> pluginClass) {
        String pluginName = pluginClass.getName();
        return definition.getItemValueList(ITEM_PLUGINS, String.class).stream()
                .anyMatch(plugin -> plugin != null && pluginName.equals(plugin.trim()));
    }

    /**
     * Returns a sorted list of all meta model versions.
     *
     * @return list of meta model versions - can be empty
     */
    public List<String> getMetaModelVersions() {
        List<String> result = new ArrayList<>();
        for (String version : getVersions()) {
            if (isMetaModel(version)) {
                result.add(version);
            }
        }
        return result;
    }

    /**
     * Returns a sorted list of all workflow groups of core models. A group belongs
     * to a core model if its latest model version is a core model (see
     * {@link #isCoreModel(String)}). Only these groups can be started or selected
     * by a meta model.
     *
     * @return sorted list of core workflow groups - can be empty
     */
    public List<String> findAllCoreWorkflowGroups() {
        return findAllWorkflowGroupsByPlugin(CoreWorkflowPlugin.class);
    }

    /**
     * Returns a sorted list of all workflow groups of meta models. A group belongs
     * to a meta model if its latest model version is a meta model (see
     * {@link #isMetaModel(String)}).
     *
     * @return sorted list of meta workflow groups - can be empty
     */
    public List<String> findAllMetaWorkflowGroups() {
        return findAllWorkflowGroupsByPlugin(MetaWorkflowPlugin.class);
    }

    /**
     * Returns all workflow groups whose latest model version registers the given
     * plugin class.
     */
    private List<String> findAllWorkflowGroupsByPlugin(Class<? extends Plugin> pluginClass) {
        List<String> result = new ArrayList<>();
        for (String group : findAllWorkflowGroups()) {
            if (group == null || group.isBlank()) {
                continue;
            }
            try {
                if (hasPlugin(findVersionByGroup(group), pluginClass)) {
                    result.add(group);
                }
            } catch (ModelException e) {
                // can not happen - the group was resolved from the model store
                logger.warning("Failed to resolve version of workflow group '" + group + "': " + e.getMessage());
            }
        }
        return result;
    }

    /**
     * Returns a version by Group. The method computes a sorted list of all model
     * versions containing the requested workflow group. The result is sorted in
     * reverse order, so the highest version number is the first in the result list.
     * 
     * @param group - name of the workflow group
     * @return list of matching model versions
     * @throws ModelException
     */
    // @Override
    public String findVersionByGroup(String group) throws ModelException {
        boolean debug = logger.isLoggable(Level.FINE);
        // Sorted in reverse order
        Set<String> result = new TreeSet<>(String.CASE_INSENSITIVE_ORDER.reversed());
        if (debug) {
            logger.log(Level.FINEST, "......searching model versions for workflowgroup ''{0}''...", group);
        }
        // try to find matching model version by group
        for (Map.Entry<String, BPMNModelData> entry : modelDataStore.entrySet()) {
            BPMNModelData modelData = entry.getValue();
            BPMNModel model = modelData.bpmnModel;
            List<BPMNProcess> processList = model.getBpmnProcessList();
            for (BPMNProcess _process : processList) {
                String name = _process.getName();
                if (group.equals(name)) {
                    result.add(entry.getKey());
                }
            }
        }

        if (result.size() > 0) {
            // return first match
            return result.iterator().next();
        }

        // not found
        throw new ModelException(ModelException.INVALID_ID,
                "Failed to find version for group '" + group + "', no matching model available.");

    }

    /**
     * This method returns a sorted list of model versions matching a given regex
     * for a model version. The result is sorted in reverse order, so the highest
     * version number is the first in the result list.
     * 
     * @param group
     * @return
     */
    public List<String> findVersionsByRegEx(String modelRegex) {
        boolean debug = logger.isLoggable(Level.FINE);
        List<String> result = new ArrayList<String>();
        if (debug) {
            logger.log(Level.FINEST, "......searching model versions for regex ''{0}''...", modelRegex);
        }
        // try to find matching model version by regex
        List<String> versions = getVersions();

        for (String _version : versions) {
            if (Pattern.compile(modelRegex).matcher(_version).find()) {
                result.add(_version);
            }
        }
        // sort result
        Collections.sort(result, Collections.reverseOrder());
        return result;
    }

    /**
     * This method saves a BPMNModel into the database and adds the model into the
     * internal model store.
     * <p>
     * If a model with the same model version exists in the database the old version
     * will be deleted form the database first.
     * 
     * @param model
     * @throws ModelException
     */
    public void saveModel(BPMNModel model) throws ModelException {
        saveModel(model, null);
    }

    /**
     * This method saves a BPMNModel with its meta data into the database and adds
     * the model into the internal model store. In the database entry the BPMNmodel
     * is attached as an embedded XML file with the given filename.
     * <p>
     * If a model with the same model version exists in the database the old version
     * will be deleted form the database first.
     * <p>
     * The param 'filename' is used to store the bpmn file in the corresponding
     * model document.
     * 
     * @param model
     * @throws ModelException
     */
    public void saveModel(BPMNModel model, String _filename) throws ModelException {
        if (model != null) {
            String version = BPMNUtil.getVersion(model);

            // first delete existing model entities
            this.deleteModelData(version);
            // this.removeModelData(version);
            // store model into internal cache

            ItemCollection modelItemCol = new ItemCollection();
            modelItemCol.replaceItemValue("type", "model");
            modelItemCol.replaceItemValue("$snapshot.history", 1);
            modelItemCol.replaceItemValue(WorkflowKernel.CREATOR, ctx.getCallerPrincipal().getName());
            modelItemCol.replaceItemValue("name", version);

            // deprecated item names
            modelItemCol.replaceItemValue("namcreator", ctx.getCallerPrincipal().getName());
            modelItemCol.replaceItemValue("txtname", version);

            String filename = _filename;
            if (filename == null || filename.isEmpty()) {
                // default filename
                filename = version + ".bpmn";
            }
            logger.log(Level.INFO, "├── Import bpmn-model: {0} ▶ {1}", new Object[] { filename,
                    BPMNUtil.getVersion(model) });
            // Write the model XML object into a byte array and store it into the
            // modelItemCol as a FileData object
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try {
                model.writeToOutputStream(model.getDoc(), baos);
                FileData fileData = new FileData(filename, baos.toByteArray(), "application/xml", null);
                modelItemCol.addFileData(fileData);
                // store model in database
                modelItemCol.replaceItemValue(DocumentService.NOINDEX, true);
                documentService.save(modelItemCol);
            } catch (TransformerException e) {
                throw new ModelException(ModelException.INVALID_MODEL, "Failed to write model: " + e.getMessage());
            }
            // store model locally
            this.addModelData(version, model, modelItemCol);
        }
    }

    /**
     * This method deletes an existing Model from the database and removes the model
     * data form the internal ModelStore.
     * <p>
     * A model entity is identified by the type='model' and its name (model
     * version). After the model entity was deleted form the database, the method
     * will also remove the model from the ModelManager
     * 
     * @param bpmnModel
     * @throws ModelException
     */
    public void deleteModelData(String version) throws ModelException {
        if (version != null && !version.isEmpty()) {

            Collection<ItemCollection> col = documentService.getDocumentsByType("model");
            for (ItemCollection modelEntity : col) {
                // test version...
                String oldVersion = modelEntity.getItemValueString("name");
                if (version.equals(oldVersion)) {
                    logger.log(Level.INFO, "├── Delete bpmn-model " + version + " (" + modelEntity.getUniqueID() + ")");
                    documentService.remove(modelEntity);
                }
            }
            this.removeModelData(version);
        } else {
            logger.severe("Failed to delete Model - invalid model version!");
            throw new ModelException(ModelException.INVALID_ID, "deleteModel - invalid model version!");
        }
    }

    /**
     * Internal storage object holing the BPMN Model together with the
     * ItemCollection
     * <p>
     * The item 'definition' holds the imixs extension items of the BPMN definitions
     * element. The items are resolved once when the model is added.
     */
    class BPMNModelData {
        ItemCollection metadata;
        ItemCollection definition;
        BPMNModel bpmnModel;
        String version;

        public BPMNModelData(String version, BPMNModel model, ItemCollection metadata) {
            this.metadata = metadata;
            this.bpmnModel = model;
            this.version = version;
            this.definition = BPMNUtil.getExtensionItems(model, model.getDefinitions());
        }

    }
}
