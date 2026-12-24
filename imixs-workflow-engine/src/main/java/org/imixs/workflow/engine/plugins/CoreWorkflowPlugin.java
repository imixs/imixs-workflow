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
import org.imixs.workflow.exceptions.ModelException;
import org.imixs.workflow.exceptions.PluginException;
import org.openbpmn.bpmn.BPMNModel;
import org.openbpmn.bpmn.BPMNTypes;

import jakarta.inject.Inject;

/**
 * The CoreWorkflowPlugin controls the communication between a core workflow and
 * its meta meta workflow. The communication is based on BPMN Messages only - no
 * Imixs extension items are needed. The plugin is registered in the core
 * models.
 * <p>
 * The relation between a meta instance and its core processes is stored in the
 * core instance by the item {@code $metaprocessRef} holding the $uniqueID of
 * the core worklfow instance.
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
 *
 * @author rsoika
 * @version 2.0
 * @see MetaWorkflowHandler
 */
public class CoreWorkflowPlugin extends AbstractPlugin {

    // Separator between workflow group and message name in a meta model
    public static final String MESSAGE_SEPARATOR = ":";

    public static final String INVALID_MODEL = "INVALID_MODEL";
    public static final String CORE_PROCESS_FAILED = "CORE_PROCESS_FAILED";

    private static final Logger logger = Logger.getLogger(CoreWorkflowPlugin.class.getName());

    @Inject
    EventLogService eventLogService;

    @Override
    public ItemCollection run(ItemCollection workitem, ItemCollection event) throws PluginException {
        ModelManager modelManager = new ModelManager(getWorkflowService());
        try {
            BPMNModel model = modelManager.getModelByWorkitem(workitem);

            // Core → Meta - the receivers are resolved by the MetaWorkflowHandler
            publishPublicMessages(workitem, event, model, modelManager);
            publishCompletionMessages(workitem, event, model, modelManager);

        } catch (ModelException e) {
            throw new PluginException(CoreWorkflowPlugin.class.getSimpleName(), INVALID_MODEL,
                    "Failed to resolve meta workflow model: " + e.getMessage(), e);
        }
        return workitem;
    }

    /**
     * Sends the public core messages of the current event.
     * <p>
     * For each BPMN Message Cath Event, the name of the referred BPMN Message is
     * sent.
     * 
     */
    private void publishPublicMessages(ItemCollection workitem, ItemCollection event, BPMNModel model,
            ModelManager modelManager) throws ModelException {
        String metaProcessRef = workitem.getItemValueString("$metaprocessref");
        if (metaProcessRef.isBlank()) {
            return;
        }
        for (String message : modelManager.findMessagesByEvent(model, event)) {
            logger.log(Level.INFO, "├── metaworkflow found public message ✉ '" + message + "'");
            sendMessage(workitem, message, modelManager);
        }

    }

    /**
     * Sends the completion messages of a core process.
     * <p>
     * If the target task is an end task, its name is sent as the completion message
     * - unless the process already is in this end task.
     */
    private void publishCompletionMessages(ItemCollection workitem, ItemCollection event, BPMNModel model,
            ModelManager modelManager) throws ModelException {
        ItemCollection nextElement = modelManager.nextModelElement(model, event, workitem);
        if (nextElement == null || !BPMNTypes.BPMN_TASKS.contains(nextElement.getType())) {
            // a follow-up event - the target task is verified by the next event
            return;
        }
        int nextTaskID = nextElement.getItemValueInteger(BPMNUtil.TASK_ITEM_TASKID);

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
        data.replaceItemValue(MetaWorkflowHandler.ITEM_EVENTLOG_GROUP, workitem.getWorkflowGroup());
        data.replaceItemValue(MetaWorkflowHandler.ITEM_EVENTLOG_MESSAGE, message.trim());
        data.replaceItemValue(MetaWorkflowHandler.ITEM_METAPROCESSREF,
                workitem.getItemValue(MetaWorkflowHandler.ITEM_METAPROCESSREF));
        eventLogService.createEvent(MetaWorkflowHandler.EVENTLOG_TOPIC_MESSAGE, workitem.getUniqueID(), data);

        logger.log(Level.INFO, "├── publish message '" + message.trim() + " '" + workitem.getUniqueID() + "'");
    }

}