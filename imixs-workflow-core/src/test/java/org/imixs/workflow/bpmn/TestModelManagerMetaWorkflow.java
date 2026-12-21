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

package org.imixs.workflow.bpmn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;

import org.imixs.workflow.ItemCollection;
import org.imixs.workflow.MockWorkflowContext;
import org.imixs.workflow.ModelManager;
import org.imixs.workflow.exceptions.ModelException;
import org.imixs.workflow.exceptions.PluginException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openbpmn.bpmn.BPMNModel;

/**
 * Tests the meta workflow support of the ModelManager: the model type
 * 'workflow.type' and the message interface of a core process.
 */
public class TestModelManagerMetaWorkflow {

    ModelManager modelManager;
    BPMNModel coreModel;
    BPMNModel metaModel;

    @BeforeEach
    public void setup() throws PluginException, ModelException {
        MockWorkflowContext workflowContext = new MockWorkflowContext();
        modelManager = new ModelManager(workflowContext);
        workflowContext.loadBPMNModelFromFile("/bpmn/metaworkflow_core.bpmn");
        workflowContext.loadBPMNModelFromFile("/bpmn/metaworkflow_meta.bpmn");
        coreModel = workflowContext.fetchModel("offer-1.0.0");
        metaModel = workflowContext.fetchModel("project-1.0.0");
        assertNotNull(coreModel);
        assertNotNull(metaModel);
    }

    /**
     * The model type is defined by the item 'workflow.type' only - not by the
     * exporter.
     */
    @Test
    public void testIsMetaModel() {
        assertTrue(BPMNUtil.isMetaModel(metaModel));
        assertFalse(BPMNUtil.isMetaModel(coreModel));
        assertFalse(BPMNUtil.isMetaModel(null));
    }

    /**
     * The message interface lists start, select, published and completion messages
     * in this order. A message of an Imixs event is not part of the interface.
     */
    @Test
    public void testFindMessageInterfaceByGroup() throws ModelException {
        List<ItemCollection> messages = modelManager.findMessageInterfaceByGroup(coreModel, "Offer");

        List<String> names = messages.stream()
                .map(message -> message.getItemValueString(ModelManager.MESSAGE_ITEM_NAME))
                .collect(Collectors.toList());
        List<String> types = messages.stream()
                .map(message -> message.getItemValueString(ModelManager.MESSAGE_ITEM_TYPE))
                .collect(Collectors.toList());

        assertEquals(List.of("create", "Select offer", "Offer released", "Accepted"), names);
        assertEquals(List.of(ModelManager.MESSAGE_TYPE_START, ModelManager.MESSAGE_TYPE_SELECT,
                ModelManager.MESSAGE_TYPE_PUBLISHED, ModelManager.MESSAGE_TYPE_COMPLETION), types);

        assertEquals("Creates a new offer", messages.get(0).getItemValueString(ModelManager.MESSAGE_ITEM_DOCUMENTATION));
        assertEquals("The offer was sent to the customer",
                messages.get(2).getItemValueString(ModelManager.MESSAGE_ITEM_DOCUMENTATION));
        assertEquals("The customer accepted the offer",
                messages.get(3).getItemValueString(ModelManager.MESSAGE_ITEM_DOCUMENTATION));
    }

    /**
     * A group without a start or select message can not be referenced by a meta
     * instance, so its interface is empty. An unknown group has no interface.
     */
    @Test
    public void testFindMessageInterfaceWithoutStartMessage() throws ModelException {
        // the meta model defines no Message Start Event and no select event
        assertTrue(modelManager.findMessageInterfaceByGroup(metaModel, "Project Order").isEmpty());
        assertTrue(modelManager.findMessageInterfaceByGroup(coreModel, "Unknown").isEmpty());
    }

    /**
     * The messages used by the MetaWorkflowPlugin are based on the same rules.
     */
    @Test
    public void testFindMessagesByTask() {
        assertEquals(List.of("Offer released"), modelManager.findMessagesByTask(coreModel, 1100));
        assertTrue(modelManager.findMessagesByTask(coreModel, 1000).isEmpty());
    }
}
