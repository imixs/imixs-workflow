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

package org.imixs.workflow.kernel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.imixs.workflow.ItemCollection;
import org.imixs.workflow.MockWorkflowContext;
import org.imixs.workflow.bpmn.BPMNUtil;
import org.imixs.workflow.exceptions.ModelException;
import org.imixs.workflow.exceptions.PluginException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openbpmn.bpmn.BPMNModel;

/**
 * Test class for an Imixs Catch Event directly connected to a plain Throw
 * Event (no Imixs Event, no Link Event, no outgoing flows). In this case the
 * workitem stays in the current task - same as if the event points back to
 * the current task.
 *
 * @author rsoika
 */
public class TestWorkflowKernelThrowEvent {

	MockWorkflowContext workflowEngine;

	@BeforeEach
	public void setup() {
		try {
			workflowEngine = new MockWorkflowContext();
			workflowEngine.loadBPMNModelFromFile("/bpmn/throw_event_terminate.bpmn");
			BPMNModel model = workflowEngine.fetchModel("1.0.0");
			assertNotNull(model);
		} catch (PluginException | ModelException e) {
			fail(e.getMessage());
		}
	}

	/**
	 * Event 20 points to a plain Throw Event - eval must return the current task
	 */
	@Test
	public void testEvalThrowEvent() {
		ItemCollection workitem = new ItemCollection();
		workitem.model("1.0.0").task(100).event(20);
		try {
			ItemCollection targetTask = workflowEngine.getWorkflowKernel().eval(workitem);
			assertNotNull(targetTask);
			assertEquals(100, targetTask.getItemValueInteger(BPMNUtil.TASK_ITEM_TASKID));
			assertEquals("Task 1", targetTask.getItemValueString("name"));
		} catch (ModelException | PluginException e) {
			e.printStackTrace();
			fail();
		}
	}

	/**
	 * Event 20 points to a plain Throw Event - process must keep the current task
	 */
	@Test
	public void testProcessThrowEvent() {
		ItemCollection workitem = new ItemCollection();
		workitem.model("1.0.0").task(100).event(20);
		try {
			workitem = workflowEngine.getWorkflowKernel().process(workitem);
			assertEquals(100, workitem.getTaskID());
			assertEquals(0, workitem.getEventID());
		} catch (ModelException | PluginException e) {
			e.printStackTrace();
			fail();
		}
	}

	/**
	 * Event 30 runs through an exclusive gateway. With _budget <= 100 the
	 * condition leads to a plain Throw Event - the workitem stays in Task 1
	 */
	@Test
	public void testGatewayToThrowEvent() {
		ItemCollection workitem = new ItemCollection();
		workitem.model("1.0.0").task(100).event(30);
		workitem.setItemValue("_budget", 50.0);
		try {
			ItemCollection targetTask = workflowEngine.getWorkflowKernel().eval(workitem);
			assertNotNull(targetTask);
			assertEquals(100, targetTask.getItemValueInteger(BPMNUtil.TASK_ITEM_TASKID));

			workitem = workflowEngine.getWorkflowKernel().process(workitem);
			assertEquals(100, workitem.getTaskID());
			assertEquals(0, workitem.getEventID());
		} catch (ModelException | PluginException e) {
			e.printStackTrace();
			fail();
		}
	}

	/**
	 * Event 30 runs through an exclusive gateway. With _budget > 100 the
	 * condition leads to Task 2
	 */
	@Test
	public void testGatewayToTask() {
		ItemCollection workitem = new ItemCollection();
		workitem.model("1.0.0").task(100).event(30);
		workitem.setItemValue("_budget", 500.0);
		try {
			ItemCollection targetTask = workflowEngine.getWorkflowKernel().eval(workitem);
			assertNotNull(targetTask);
			assertEquals(200, targetTask.getItemValueInteger(BPMNUtil.TASK_ITEM_TASKID));

			workitem = workflowEngine.getWorkflowKernel().process(workitem);
			assertEquals(200, workitem.getTaskID());
		} catch (ModelException | PluginException e) {
			e.printStackTrace();
			fail();
		}
	}

	/**
	 * Event 40 flows to a plain Throw Event and to Task 2 at the same time. This
	 * is an ambiguous sequence flow and must be rejected.
	 */
	@Test
	public void testAmbiguousThrowEvent() {
		ItemCollection workitem = new ItemCollection();
		workitem.model("1.0.0").task(100).event(40);
		ModelException e = assertThrows(ModelException.class,
				() -> workflowEngine.getWorkflowKernel().process(workitem));
		assertTrue(e.getMessage().contains("ambiguous sequence flow"), e.getMessage());
	}

	/**
	 * Event 10 is a normal flow to Task 2 - must not be affected
	 */
	@Test
	public void testProcessNormalFlow() {
		ItemCollection workitem = new ItemCollection();
		workitem.model("1.0.0").task(100).event(10);
		try {
			workitem = workflowEngine.getWorkflowKernel().process(workitem);
			assertEquals(200, workitem.getTaskID());
		} catch (ModelException | PluginException e) {
			e.printStackTrace();
			fail();
		}
	}
}
