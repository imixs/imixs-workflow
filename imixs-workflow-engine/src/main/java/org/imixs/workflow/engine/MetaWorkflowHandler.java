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

import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.imixs.workflow.ItemCollection;
import org.imixs.workflow.ModelManager;
import org.imixs.workflow.bpmn.BPMNUtil;
import org.imixs.workflow.engine.jpa.EventLog;
import org.imixs.workflow.engine.plugins.CoreWorkflowPlugin;
import org.imixs.workflow.engine.plugins.MetaWorkflowPlugin;
import org.imixs.workflow.exceptions.InvalidAccessException;
import org.imixs.workflow.exceptions.ModelException;
import org.imixs.workflow.exceptions.WorkflowException;
import org.openbpmn.bpmn.BPMNModel;

import jakarta.annotation.security.DeclareRoles;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.EJBException;
import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import jakarta.persistence.OptimisticLockException;

/**
 * The MetaWorkflowHandler delivers the messages sent by core processes to their
 * meta instances.
 * <p>
 * Messages are created by the {@link CoreWorkflowPlugin} as EventLog entries
 * with the topic {@code metaworkflow.message}. The EventLog refID is the
 * $uniqueID of the sending process. The data of the EventLog entry contains:
 * <ul>
 * <li>{@code $metaprocess.group} - workflow group of the sending process
 * <li>{@code $metaprocess.message} - name of the message
 * <li>{@code $metaprocessref} - $uniqueIDs of the receiving meta instances
 * </ul>
 * <p>
 * The receivers are all meta instances referred by the item
 * {@code $metaprocessref} of the EventLog entry. A message without receivers is
 * discarded.
 * <p>
 * The method {@link #processEventLog()} is called by the
 * {@link AsyncEventScheduler} running as a system user, because the user who
 * processed the sending process may not have access to the meta instances. For
 * each receiver the handler looks for a message event in the current task of
 * the meta instance. A message event refers to a BPMN Message in the form
 * {@code <workflow group>:<message>} (e.g. 'Offer:Accepted'). If a matching
 * message event is found, the meta instance is processed by this event.
 * Otherwise the message is ignored and the meta instance remains unchanged.
 * Message events should be modeled with {@code workflow.public=false}, so they
 * are not shown to the user.
 * <p>
 *
 * @author rsoika
 * @version 2.0
 * @see CoreWorkflowPlugin
 * @see AsyncEventScheduler
 */
@DeclareRoles({ "org.imixs.ACCESSLEVEL.NOACCESS", "org.imixs.ACCESSLEVEL.READERACCESS",
        "org.imixs.ACCESSLEVEL.AUTHORACCESS", "org.imixs.ACCESSLEVEL.EDITORACCESS",
        "org.imixs.ACCESSLEVEL.MANAGERACCESS" })
@RolesAllowed({ "org.imixs.ACCESSLEVEL.NOACCESS", "org.imixs.ACCESSLEVEL.READERACCESS",
        "org.imixs.ACCESSLEVEL.AUTHORACCESS", "org.imixs.ACCESSLEVEL.EDITORACCESS",
        "org.imixs.ACCESSLEVEL.MANAGERACCESS" })
@Stateless
public class MetaWorkflowHandler {

    public static final String EVENTLOG_TOPIC_MESSAGE = "metaworkflow.message";

    public static final String ITEM_METAPROCESSREF = "$metaprocessref";
    // EventLog data items
    public static final String ITEM_EVENTLOG_GROUP = "$metaprocess.group";
    public static final String ITEM_EVENTLOG_MESSAGE = "$metaprocess.message";

    private static final Logger logger = Logger.getLogger(MetaWorkflowHandler.class.getName());

    @Inject
    EventLogService eventLogService;

    @Inject
    DocumentService documentService;

    @Inject
    WorkflowService workflowService;

    /**
     * Processes all open EventLog entries with the topic
     * {@code metaworkflow.message} in the order of their creation. This method is
     * expected to be called by the {@link AsyncEventScheduler} running as a system
     * user.
     * <p>
     * Each EventLog entry is removed after processing - also if no receiver exists,
     * no matching message event exists or the processing failed.
     */
    public void processEventLog() {
        List<EventLog> eventLogEntries = eventLogService.findEventsByTopic(100, EVENTLOG_TOPIC_MESSAGE);

        if (eventLogEntries.size() == 0) {
            return;
        }
        logger.log(Level.INFO,
                "├── found " + eventLogEntries.size() + " " + EVENTLOG_TOPIC_MESSAGE + " event log entries");
        for (EventLog eventLogEntry : eventLogEntries) {
            try {
                if (!eventLogService.lock(eventLogEntry)) {
                    continue;
                }
                String senderID = eventLogEntry.getRef();
                ItemCollection data = new ItemCollection(eventLogEntry.getData());
                List<String> metaReferences = data.getItemValueList(MetaWorkflowHandler.ITEM_METAPROCESSREF,
                        String.class);

                if (metaReferences.size() == 0) {
                    logger.log(Level.WARNING, "├── ⚠️ No meta instances found for sender id: " + senderID);
                } else {
                    for (String ref : metaReferences) {
                        ItemCollection metaWorkitem = documentService.load(ref);
                        if (metaWorkitem == null) {
                            logger.log(Level.WARNING, "├── ⚠️ Meta instance '" + ref + "' not found!");
                            continue;
                        }
                        processMessage(metaWorkitem, senderID, data);
                    }
                }
                eventLogService.removeEvent(eventLogEntry.getId());

            } catch (OptimisticLockException e) {
                // lock was not possible - continue....
                logger.log(Level.INFO, "├── unable to lock metaworkflow message: {0}", e.getMessage());
            }
        }
    }

    /**
     * Processes the meta instance by the message event matching the given message.
     * If no message event matches, the meta instance remains unchanged.
     *
     * @param metaWorkitem - the meta instance
     * @param senderID     - $uniqueID of the sending process
     * @param data         - EventLog data of the message
     */
    private void processMessage(ItemCollection metaWorkitem, String senderID, ItemCollection data) {
        String group = data.getItemValueString(ITEM_EVENTLOG_GROUP);
        String message = data.getItemValueString(ITEM_EVENTLOG_MESSAGE);
        try {
            ItemCollection messageEvent = findMessageEvent(metaWorkitem, group, message);
            if (messageEvent == null) {
                logger.log(Level.INFO,
                        "│   ├── message event ''{0}:{1}'' not defined in metaworkflow {2} - message ignored",
                        new Object[] { group, message, metaWorkitem.getUniqueID() });
                return;
            }
            logger.log(Level.INFO, "│   ├── metaworkflow {0} triggered by process {1} (''{2}:{3}'')",
                    new Object[] { metaWorkitem.getUniqueID(), senderID, group, message });
            metaWorkitem.event(messageEvent.getItemValueInteger(BPMNUtil.EVENT_ITEM_EVENTID));
            workflowService.processWorkItemByNewTransaction(metaWorkitem);
            logger.log(Level.INFO, "│   ├── metaworkflow {0} triggered by process {1} (''{2}:{3}'')",
                    new Object[] { metaWorkitem.getUniqueID(), senderID, group, message });

        } catch (WorkflowException | InvalidAccessException | EJBException e) {
            // we also catch EJBExceptions here because we do not want to cancel the timer
            logger.log(Level.SEVERE, "├── metaworkflow {0} processing failed: {1}",
                    new Object[] { metaWorkitem.getUniqueID(), e.getMessage() });
        }
    }

    /**
     * Returns the first event of the current task of the meta instance matching the
     * given workflow group and message. The event must refer to a BPMN Message with
     * the name {@code <workflow group>:<message>}. There is no wildcard - the
     * message name must match exactly.
     *
     * @return matching event or null if no event matches
     */
    private ItemCollection findMessageEvent(ItemCollection metaWorkitem, String group, String message)
            throws ModelException {
        ModelManager modelManager = new ModelManager(workflowService);
        BPMNModel model = modelManager.getModelByWorkitem(metaWorkitem);
        List<ItemCollection> events = modelManager.findEventsByTask(model, metaWorkitem.getTaskID());
        String metaMessage = group + MetaWorkflowPlugin.MESSAGE_SEPARATOR + message;
        for (ItemCollection event : events) {
            if (modelManager.findMessagesByEvent(model, event).contains(metaMessage)) {
                return event;
            }
        }
        return null;
    }

}