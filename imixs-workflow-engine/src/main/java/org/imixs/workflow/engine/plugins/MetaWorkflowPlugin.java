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

package org.imixs.workflow.engine.plugins;

import java.util.logging.Level;
import java.util.logging.Logger;

import org.imixs.workflow.ItemCollection;
import org.imixs.workflow.ModelManager;
import org.imixs.workflow.bpmn.BPMNUtil;
import org.imixs.workflow.engine.EventLogService;
import org.imixs.workflow.engine.MetaWorkflowHandler;
import org.imixs.workflow.exceptions.InvalidAccessException;
import org.imixs.workflow.exceptions.ModelException;
import org.imixs.workflow.exceptions.PluginException;
import org.openbpmn.bpmn.BPMNModel;
import org.openbpmn.bpmn.BPMNTypes;

import jakarta.inject.Inject;

/**
 * The MetaWorkflowPlugin controls the communication between a meta workflow and
 * its core processes. The communication is based on BPMN Messages only - no
 * Imixs extension items are needed. The plugin is registered in the meta model
 * and in the core models.
 * <p>
 * The relation between a meta instance and its core processes is stored in the
 * core instance by the item {@code $metaprocessRef} holding the $uniqueID of
 * the meta worklfow instance.
 * <p>
 * <strong>Meta → Core: starting a core process</strong>
 * <p>
 * An event of a meta model can refer to BPMN Messages in the form
 * {@code <workflow group>:<message>} (e.g. 'Offer:create'). If the core model
 * of the workflow group defines a Message Start Event with this message, the
 * plugin starts a new core process and appends its $uniqueID to the item
 * {@code $metaprocessRef}. The init event following the Message Start Event and
 * its start task are resolved from the latest model version of the workflow
 * group.
 * <p>
 * If the core model defines no matching Message Start Event, the message is a
 * message to be received from a core process (select, published or completion
 * message) and is ignored by the plugin (see {@link MetaWorkflowHandler}). A
 * message not defined by the message interface of the core model is an error of
 * the meta model and causes a PluginException.
 * <p>
 * <strong>Core → Meta: sending messages</strong>
 * <p>
 * A process instance sends messages in two cases:
 * <ul>
 * <li>The event leads into a task followed by a BPMN Message Throw Event. The
 * name of the referred BPMN Message is sent - each time the task is reached,
 * also if the event leads back into the same task.
 * <li>The event leads into an end task (a task followed by a BPMN End Event).
 * The name of the end task is sent as a completion message. If the instance
 * already is in this end task (e.g. a 'Save' event), no completion message is
 * sent again.
 * </ul>
 * The sender does not know its receivers. Each message is stored as an EventLog
 * entry with the topic {@code metaworkflow.message} and the $uniqueID of the
 * sending process as reference. The {@link MetaWorkflowHandler} delivers the
 * message asynchronously to all meta instances referring to the sender.
 *
 * @author rsoika
 * @version 2.0
 * @see MetaWorkflowHandler
 */
public class MetaWorkflowPlugin extends AbstractPlugin {

    // Separator between workflow group and message name in a meta model
    public static final String MESSAGE_SEPARATOR = ":";

    // Item stored in the meta instance holding the $uniqueIDs of all referenced
    // core processes
    public static final String ITEM_METAPROCESSREF = "$metaprocessRef";

    public static final String INVALID_MODEL = "INVALID_MODEL";
    public static final String CORE_PROCESS_FAILED = "CORE_PROCESS_FAILED";

    private static final Logger logger = Logger.getLogger(MetaWorkflowPlugin.class.getName());

    @Inject
    EventLogService eventLogService;

    @Override
    public ItemCollection run(ItemCollection workitem, ItemCollection event) throws PluginException {
        ModelManager modelManager = new ModelManager(getWorkflowService());
        try {
            BPMNModel model = modelManager.getModelByWorkitem(workitem);

            // Meta → Core: start a core process for each start message
            for (String message : modelManager.findMessagesByEvent(model, event)) {
                int pos = message.indexOf(MESSAGE_SEPARATOR);
                if (pos <= 0 || pos == message.length() - 1) {
                    continue; // not a meta workflow message
                }
                String workflowGroup = message.substring(0, pos).trim();
                String messageName = message.substring(pos + 1).trim();
                String version = getWorkflowService().findModelVersionByGroup(workflowGroup);
                BPMNModel coreModel = modelManager.getModel(version);

                String type = findMessageType(coreModel, workflowGroup, messageName, modelManager);
                if (type == null) {
                    throw new PluginException(MetaWorkflowPlugin.class.getSimpleName(), INVALID_MODEL,
                            "Meta Workflow Message '" + message + "' is not defined by the core model '"
                                    + version + "' - verify the meta model");
                }
                // Start a new core process?
                if (ModelManager.MESSAGE_TYPE_START.equals(type)) {
                    ItemCollection initEvent = modelManager.findInitEventByStartMessage(coreModel, workflowGroup,
                            messageName);
                    if (initEvent != null) {
                        startCoreProcess(workitem, initEvent, coreModel, version, modelManager);
                    } else {
                        // a Message Start Event without init event is an error of the core model
                        throw new PluginException(MetaWorkflowPlugin.class.getSimpleName(), INVALID_MODEL,
                                workflowGroup + " in model '" + version
                                        + "' does not define an init event for Meta Workflow Start Message '"
                                        + messageName
                                        + "' - verify the core model");
                    }
                }
                // select / published / completion: received from a core process - nothing to do
            }

            // Core → Meta - the receivers are resolved by the MetaWorkflowHandler
            sendMessages(workitem, event, model, modelManager);

        } catch (ModelException e) {
            throw new PluginException(MetaWorkflowPlugin.class.getSimpleName(), INVALID_MODEL,
                    "Failed to resolve meta workflow model: " + e.getMessage(), e);
        }
        return workitem;
    }

    /**
     * Returns the type of a message in the message interface of a core process
     * (start, select, published or completion), or null if the core process does
     * not define the message. A start message wins if a name is defined twice.
     */
    private String findMessageType(BPMNModel coreModel, String workflowGroup, String messageName,
            ModelManager modelManager) throws ModelException {
        String type = null;
        for (ItemCollection m : modelManager.findMessageInterfaceByGroup(coreModel, workflowGroup)) {
            if (m.getItemValueString(ModelManager.MESSAGE_ITEM_NAME).equals(messageName)) {
                type = m.getItemValueString(ModelManager.MESSAGE_ITEM_TYPE);
                if (ModelManager.MESSAGE_TYPE_START.equals(type)) {
                    break;
                }
            }
        }
        return type;
    }

    /**
     * Starts and processes a new core workflow by processing the given init event.
     *
     * @param metaWorkitem - the meta instance
     * @param initEvent    - the init event following the Message Start Event
     * @param coreModel    - the core model
     * @param version      - the model version of the core model
     * @param modelManager - model manager instance
     * @return the processed core process
     */
    protected ItemCollection startCoreProcess(ItemCollection metaWorkitem, ItemCollection initEvent,
            BPMNModel coreModel, String version, ModelManager modelManager)
            throws PluginException, ModelException {

        // resolve the start task following the init event
        ItemCollection startTask = modelManager.nextModelElement(coreModel, initEvent, new ItemCollection());
        if (startTask == null || !BPMNTypes.BPMN_TASKS.contains(startTask.getType())) {
            throw new PluginException(MetaWorkflowPlugin.class.getSimpleName(), INVALID_MODEL,
                    "Init event '" + initEvent.getItemValueString(BPMNUtil.EVENT_ITEM_NAME) + "' (" + version
                            + ") must be followed by a start task");
        }

        ItemCollection coreProcess = new ItemCollection()
                .model(version)
                .task(startTask.getItemValueInteger(BPMNUtil.TASK_ITEM_TASKID))
                .event(initEvent.getItemValueInteger(BPMNUtil.EVENT_ITEM_EVENTID));
        coreProcess.appendItemValueUnique(ITEM_METAPROCESSREF, metaWorkitem.getUniqueID());

        // hook for future data mapping between meta instance and core process
        prepareCoreProcess(metaWorkitem, coreProcess);
        try {
            coreProcess = getWorkflowService().processWorkItem(coreProcess);
            logger.log(Level.INFO, "├── metaworkflow {0} started core process {1}",
                    new Object[] { metaWorkitem.getUniqueID(), coreProcess.getUniqueID() });
            return coreProcess;
        } catch (InvalidAccessException e) {
            // AccessDeniedException and ProcessingErrorException
            throw new PluginException(MetaWorkflowPlugin.class.getSimpleName(), CORE_PROCESS_FAILED,
                    "Failed to create core process (" + version + "): " + e.getMessage(), e);
        }
    }

    /**
     * Hook method called before a new core process is processed the first time. Can
     * be overwritten to copy data from the meta instance into the core process. The
     * default implementation does nothing.
     *
     * @param metaWorkitem - the meta instance
     * @param coreProcess  - the new core process (not yet processed)
     */
    protected void prepareCoreProcess(ItemCollection metaWorkitem, ItemCollection coreProcess) {
        // no op
    }

    /**
     * Sends the messages of the target task of the current event. As plugins run
     * before the kernel updates $taskID, the target task is resolved from the
     * model.
     * <ul>
     * <li>For each BPMN Message Throw Event following the target task, the name of
     * the referred BPMN Message is sent.
     * <li>If the target task is an end task, its name is sent as the completion
     * message - unless the process already is in this end task.
     * </ul>
     */
    private void sendMessages(ItemCollection workitem, ItemCollection event, BPMNModel model,
            ModelManager modelManager) throws ModelException {
        ItemCollection nextElement = modelManager.nextModelElement(model, event, workitem);
        if (nextElement == null || !BPMNTypes.BPMN_TASKS.contains(nextElement.getType())) {
            // a follow-up event - the target task is verified by the next event
            return;
        }
        int nextTaskID = nextElement.getItemValueInteger(BPMNUtil.TASK_ITEM_TASKID);

        // messages thrown by the target task
        for (String message : modelManager.findMessagesByTask(model, nextTaskID)) {
            sendMessage(workitem, message, modelManager);
        }

        // completion message - not sent again by a loop within the end task
        if (workitem.getTaskID() != nextTaskID && modelManager.isEndTask(model, nextTaskID)) {
            sendMessage(workitem, nextElement.getItemValueString(BPMNUtil.TASK_ITEM_NAME), modelManager);
        }
    }

    /**
     * Sends a message by creating a new EventLog entry with the topic
     * {@code metaworkflow.message}. The reference of the entry is the $uniqueID of
     * the sending process. The receivers are resolved later by the
     * {@link MetaWorkflowHandler}, so the sender needs no access to any meta
     * instance.
     *
     * @param workitem     - the process instance sending the message
     * @param message      - name of the message
     * @param modelManager - model manager instance
     */
    protected void sendMessage(ItemCollection workitem, String message, ModelManager modelManager)
            throws ModelException {
        if (message == null || message.isBlank()) {
            return;
        }
        ItemCollection data = new ItemCollection();
        data.replaceItemValue(MetaWorkflowHandler.ITEM_EVENTLOG_GROUP, resolveWorkflowGroup(workitem, modelManager));
        data.replaceItemValue(MetaWorkflowHandler.ITEM_EVENTLOG_MESSAGE, message.trim());
        eventLogService.createEvent(MetaWorkflowHandler.EVENTLOG_TOPIC_MESSAGE, workitem.getUniqueID(), data);

        logger.log(Level.FINE, "├── process {0} sent message ''{1}''",
                new Object[] { workitem.getUniqueID(), message.trim() });
    }

    /**
     * Returns the workflow group of a workitem. A new workitem gets its
     * $workflowgroup only at the end of the first processing step, so in this case
     * the group is resolved from the model.
     */
    private String resolveWorkflowGroup(ItemCollection workitem, ModelManager modelManager)
            throws ModelException {
        String group = workitem.getWorkflowGroup();
        if (group.isEmpty()) {
            BPMNModel model = modelManager.getModelByWorkitem(workitem);
            group = modelManager.loadProcess(workitem, model).getItemValueString("name");
        }
        return group;
    }
}