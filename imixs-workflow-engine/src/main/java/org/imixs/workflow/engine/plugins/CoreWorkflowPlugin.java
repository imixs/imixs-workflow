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

import java.util.List;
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
 * The CoreWorkflowPlugin controls the communication between a core process and
 * its meta workflow. The communication is based on BPMN Messages only - no
 * Imixs extension items are needed. The plugin is registered in the core
 * models.
 * <p>
 * The relation between a core process and its meta instances is stored in the
 * core process by the item {@code $metaprocessRef} holding the $uniqueIDs of
 * the meta instances. The item is set by the {@link MetaWorkflowPlugin} when a
 * meta instance starts the core process, or by the application when a meta
 * instance selects the core process. A core process without this item sends no
 * messages.
 * <p>
 * <strong>Core → Meta: sending messages</strong>
 * <p>
 * A core process sends messages in two cases:
 * <ul>
 * <li><strong>Published messages:</strong> The processed event refers to BPMN
 * Messages (a messageEventDefinition of the Imixs event). The name of each
 * referred BPMN Message is sent - each time the event is processed, also if the
 * event leads back into the same task.
 * <li><strong>Completion message:</strong> The event leads into an end task (a
 * task followed by a BPMN End Event). The name of the end task is sent. If the
 * process already is in this end task (e.g. a 'Save' event), no completion
 * message is sent again.
 * </ul>
 * Each message is stored as an EventLog entry with the topic
 * {@code metaworkflow.message} and the $uniqueID of the sending process as
 * reference. The entry holds the $uniqueIDs of the receiving meta instances, so
 * the sender needs no access to any meta instance. The
 * {@link MetaWorkflowHandler} delivers the message asynchronously.
 *
 * @author rsoika
 * @version 1.0
 * @see MetaWorkflowPlugin
 * @see MetaWorkflowHandler
 */
public class CoreWorkflowPlugin extends AbstractPlugin {

    public static final String INVALID_MODEL = "INVALID_MODEL";

    private static final Logger logger = Logger.getLogger(CoreWorkflowPlugin.class.getName());

    @Inject
    EventLogService eventLogService;

    @Override
    public ItemCollection run(ItemCollection workitem, ItemCollection event) throws PluginException {
        List<String> metaProcessRefs = workitem.getItemValueList(MetaWorkflowHandler.ITEM_METAPROCESSREF,
                String.class);
        if (metaProcessRefs.isEmpty()) {
            // no meta instance refers to this process - nothing to send
            return workitem;
        }
        ModelManager modelManager = new ModelManager(getWorkflowService());
        try {
            BPMNModel model = modelManager.getModelByWorkitem(workitem);
            publishMessages(workitem, event, model, modelManager);
            publishCompletionMessage(workitem, event, model, modelManager);
        } catch (ModelException e) {
            throw new PluginException(CoreWorkflowPlugin.class.getSimpleName(), INVALID_MODEL,
                    "Failed to resolve core workflow model: " + e.getMessage(), e);
        }
        return workitem;
    }

    /**
     * Sends the published messages of the current event: the names of all BPMN
     * Messages referred by the event.
     */
    private void publishMessages(ItemCollection workitem, ItemCollection event, BPMNModel model,
            ModelManager modelManager) {
        for (String message : modelManager.findMessagesByEvent(model, event)) {
            sendMessage(workitem, message);
        }
    }

    /**
     * Sends the completion message of a core process. If the target task of the
     * current event is an end task, its name is sent as the completion message -
     * unless the process already is in this end task.
     * <p>
     * As plugins run before the kernel updates $taskID, the target task is
     * resolved from the model.
     */
    private void publishCompletionMessage(ItemCollection workitem, ItemCollection event, BPMNModel model,
            ModelManager modelManager) throws ModelException {
        ItemCollection nextElement = modelManager.nextModelElement(model, event, workitem);
        if (nextElement == null || !BPMNTypes.BPMN_TASKS.contains(nextElement.getType())) {
            // a follow-up event - the target task is verified by the next event
            return;
        }
        int nextTaskID = nextElement.getItemValueInteger(BPMNUtil.TASK_ITEM_TASKID);
        // completion message - not sent again by a loop within the end task
        if (workitem.getTaskID() != nextTaskID && modelManager.isEndTask(model, nextTaskID)) {
            sendMessage(workitem, nextElement.getItemValueString(BPMNUtil.TASK_ITEM_NAME));
        }
    }

    /**
     * Sends a message by creating a new EventLog entry with the topic
     * {@code metaworkflow.message}. The reference of the entry is the $uniqueID of
     * the sending process. The entry holds the workflow group, the message and the
     * $uniqueIDs of the receiving meta instances (item {@code $metaprocessRef}).
     *
     * @param workitem - the process instance sending the message
     * @param message  - name of the message
     */
    protected void sendMessage(ItemCollection workitem, String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        ItemCollection data = new ItemCollection();
        data.replaceItemValue(MetaWorkflowHandler.ITEM_EVENTLOG_GROUP, workitem.getWorkflowGroup());
        data.replaceItemValue(MetaWorkflowHandler.ITEM_EVENTLOG_MESSAGE, message.trim());
        data.replaceItemValue(MetaWorkflowHandler.ITEM_METAPROCESSREF,
                workitem.getItemValue(MetaWorkflowHandler.ITEM_METAPROCESSREF));
        eventLogService.createEvent(MetaWorkflowHandler.EVENTLOG_TOPIC_MESSAGE, workitem.getUniqueID(), data);

        logger.log(Level.INFO, "├── core process {0} publishes message ✉ ''{1}''",
                new Object[] { workitem.getUniqueID(), message.trim() });
    }

}
