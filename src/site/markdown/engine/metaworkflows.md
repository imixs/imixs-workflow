# Meta Workflows

A **Meta Workflow** combines several independent core processes into one high-level business process. It provides a strategic, end-to-end view of how an organization creates value and aligns the participating processes along process boundaries, start/end points, and major stages — without going into detailed tasks or decision logic.

Meta Workflows let a process owner define the end-to-end business flow across core processes, while the process modeler continues to design the core processes and their technical implementation in Open-BPMN.

**Example:** A company runs the core processes _Inquiry_, _Offer_, _Order_, and _Invoice_. The process owner creates a Meta Workflow _Project Order_ that combines them in exactly this sequence:

    Project Order: Inquiry → Offer → Order → Invoice

The two levels remain decoupled: core processes do not need to know which Meta Workflows use them, and a Meta Workflow does not need to know the task or event IDs of its core processes.

## The Concept

A meta workflow consists of two levels:

- **The meta workflow instance** is a high-level business process instance based on a meta model. It holds the business-level status, project-wide data and its own ACL.
- **The core workflow instances** are independent technical process instances. They run independently in the system with their own forms, events, ACLs and plugins.

The relation between both levels is stored in the core instance by the item `$metaprocessRef` holding the `$uniqueID`s of the meta instances.

The two levels communicate in two directions:

| Direction   | Mechanism                                                                |
| ----------- | ------------------------------------------------------------------------ |
| Meta → Core | The meta instance **starts** core processes or **selects** existing ones |
| Core → Meta | A core process sends **messages** to all meta instances referencing it   |

A core process model publishes messages, similar to the public methods of an API. The meta model decides which messages it reacts to. If the meta model does not define a reaction, a message is ignored and the meta instance remains unchanged.

### Meta Models and Core Models

The type of a model is defined by its plugin list (item `txtplugins` of the model definitions):

- A **meta model** registers the plugin `org.imixs.workflow.engine.plugins.MetaWorkflowPlugin`.
- A **core model** registers the plugin `org.imixs.workflow.engine.plugins.CoreWorkflowPlugin`.

A model without one of these plugins is a regular workflow model. It is neither a meta model nor a core model and can not be started or selected by a meta model. If a meta model refers to a message of such a model, the `MetaWorkflowPlugin` throws a `PluginException` (`INVALID_MODEL`), because the process would never answer.

The plugins are identified by their exact class names and are not intended to be extended. Additional logic, e.g. a data mapping between a meta instance and a new core process, belongs into a separate plugin or a CDI observer of the processing events.

```xml
<bpmn2:definitions ...>
  <bpmn2:extensionElements>
    <imixs:item name="txtplugins" type="xs:string">
      <imixs:value><![CDATA[org.imixs.workflow.engine.plugins.CoreWorkflowPlugin]]></imixs:value>
    </imixs:item>
  </bpmn2:extensionElements>
```

The `ModelService` provides the methods `isMetaModel(version)`, `isCoreModel(version)`, the static methods `isMetaModel(BPMNModel)` and `isCoreModel(BPMNModel)` for models not registered in the model store (e.g. a model posted by a modeler), `getMetaModelVersions()`, `findAllCoreWorkflowGroups()` and `findAllMetaWorkflowGroups()`. The type of a workflow group is defined by its latest model version.

Meta models are exclusive: a meta model is not used as a core process of another meta model. So the workflow groups of meta models are never offered as core processes.

### The Plugins

On the model level, the connector components between these two model types are the `MetaWorkflowPlugin` and the `CoreWorkflowPlugin`:

| Model      | Plugin               | The plugin is used to...                        |
| ---------- | -------------------- | ----------------------------------------------- |
| Meta model | `MetaWorkflowPlugin` | start core processes (by a message of an event) |
| Core model | `CoreWorkflowPlugin` | publish messages (by events and end tasks)      |

The messages are delivered by the `MetaWorkflowHandler` called by the `AsyncEventScheduler`.

### Roles and Responsibilities

| Who                                 | Does                                                                          | Knows about the meta workflow            |
| ----------------------------------- | ----------------------------------------------------------------------------- | ---------------------------------------- |
| Process modeler (core model)        | Models end tasks and, if needed, start, select and published messages         | nothing                                  |
| User working on a core process      | Processes the core process with his own access rights                         | nothing - not even read access is needed |
| `CoreWorkflowPlugin`                | Writes an EventLog entry with the `$uniqueID`s of the meta instances          | nothing                                  |
| Process owner (meta model)          | Starts core processes and defines message events for relevant messages        | everything                               |
| `MetaWorkflowHandler` (system user) | Loads the receiving meta instances and processes their events                 | everything                               |

This design keeps both levels strictly decoupled:

- **No access rights needed.** The plugin neither reads nor processes a meta instance. It only copies the `$uniqueID`s of the item `$metaprocessRef` of the core process into the EventLog entry. The meta instances are loaded later by the `MetaWorkflowHandler` running as a system user. So a message is sent even if the user is not allowed to see the meta instance.
- **Transactional consistency.** The EventLog entry created by the `CoreWorkflowPlugin` is created in the same transaction as the processing of the core process. If the processing fails, no message is sent. So a message never refers to a step that did not happen.
- **The meta model decides.** Whether a message has any effect is defined in the meta model only. Without a matching message event the meta instance remains unchanged.

## Starting a new Core Process

A meta instance starts a new core process by a BPMN **Message**. The message is attached to a regular Imixs event of the meta model by a `messageEventDefinition`. When the event is processed - for example when the process owner clicks on _Create Offer_ - the `MetaWorkflowPlugin` starts the core process.

### Message Names

A message in the meta model always has the form:

    <workflow group>:<message>

The first part is the workflow group of the core process, the second part is the name of the message in the core model. For example, the message `Offer:create` refers to the message `create` of the core process _Offer_.

### The Message Start Event

A core model defines how it can be started by a **Message Start Event** - a BPMN Start Event with a `messageEventDefinition`. The Message Start Event is followed by the init event and the start task of the core process, like any other start event.

```
(✉ Start "create") → (Init Event "Create") → [Open]
```

Similar to the constructor of a class, the Message Start Event is part of the public interface of a core model. A core model can define several Message Start Events, for example `create` and `createFromTemplate`, each leading to its own init event.

**BPMN 2.0 Definition - Core Model _Offer_**

```xml
<bpmn2:message id="Message_1" name="create"/>
...
<bpmn2:startEvent id="StartEvent_1" name="create">
  <bpmn2:outgoing>SequenceFlow_1</bpmn2:outgoing>
  <bpmn2:messageEventDefinition id="MessageEventDefinition_1" messageRef="Message_1"/>
</bpmn2:startEvent>
```

**BPMN 2.0 Definition - Meta Model _Project Order_**

```xml
<bpmn2:message id="Message_7" name="Offer:create"/>
...
<bpmn2:intermediateCatchEvent id="CatchEvent_1" name="Create Offer">
  <bpmn2:messageEventDefinition id="MessageEventDefinition_7" messageRef="Message_7"/>
</bpmn2:intermediateCatchEvent>
```

### Processing

When the meta instance is processed by an event with such a message, the plugin:

1. splits the message name into the workflow group and the message,
2. resolves the latest model version of the workflow group,
3. resolves the Message Start Event with the matching message, and the init event and start task following it,
4. creates and processes the new core process,
5. appends the `$uniqueID` of the meta instance to the item `$metaprocessRef` of the core process.

The core process is created in the same transaction and with the access rights of the user processing the meta instance. So this user needs the right to create a process instance of the core model.

If the core model defines no matching Message Start Event, the message is not a start message but a select message or a message to be received from a running core process (see [Starting, Selecting and Receiving](#starting-selecting-and-receiving)). The plugin ignores such messages. If the workflow group does not exist at all, the processing of the meta instance fails.

Events without a message (e.g. a _Save_ event) do not start a core process. An event can be processed several times, so a meta instance can hold any number of core processes of the same workflow group, for example a second offer or a list of requirements collected for a project.

## Referencing Existing Processes

A meta instance can also reference a process it did not start - for example an existing contract a new project belongs to. Such a process is the **context** of the meta instance. The `$uniqueID` of the meta instance is appended to the item `$metaprocessRef` of the context, like for a started core process. From then on, the meta instance receives its messages in the same way. A process can be the context of any number of meta instances. Its messages are delivered to all of them.

### Declaring a Selectable Task

The core model declares in which tasks an instance can be selected as a context. The process modeler connects an **Intermediate Message Catch Event** to the task. The event refers to a BPMN **Message**, whose name is the name of the select message:

```
(✉ "Select contract") → [Active]
```

**BPMN 2.0 Definition - Core Model _Contract_**

```xml
<bpmn2:message id="Message_9" name="Select contract"/>
...
<bpmn2:intermediateCatchEvent id="CatchEvent_9" name="Select contract">
  <bpmn2:outgoing>SequenceFlow_12</bpmn2:outgoing>
  <bpmn2:messageEventDefinition id="MessageEventDefinition_9" messageRef="Message_9"/>
</bpmn2:intermediateCatchEvent>
<bpmn2:sequenceFlow id="SequenceFlow_12" sourceRef="CatchEvent_9" targetRef="Task_3"/>
```

A select event is recognized by its structure, not by its name: it is an Intermediate Message Catch Event **without** an `imixs:activityid`, leading to a task. So it is never processed as an Imixs event. Like any other message, the name is free and should describe the business meaning. The documentation of the BPMN Message remains free for other data.

A core model can declare several select messages, for example _Select contract_ for active contracts and _Select for renewal_ for expiring ones.

### Selecting a Context

In the meta model, an event refers to the select message in the form `<workflow group>:<message>`, for example `Contract:Select contract`. The meta modeler offers these messages to the process owner like any other message of a core model.

The selection itself is done by the application. For an event with a select message, the form of the meta instance offers the instances of the workflow group in the task the select event leads to. The `$uniqueID` of the meta instance is appended to the item `$metaprocessRef` of the selected process.

**Note:**

- An application must always append to `$metaprocessRef` and never replace it. Otherwise the references to other meta instances are lost.
- The task of the context is verified only at the time of selection. If the context moves on later, it remains referenced. The meta instance reacts to such changes by message events, for example `Contract:Cancelled`.
- A context sends messages only if the `CoreWorkflowPlugin` is registered in its model.

## Core Process Messages

Also a core process communicates with its meta instance by messages. A message has a name and is sent by the `CoreWorkflowPlugin` in two cases: when the core process processes an event publishing a message, and when it reaches an end task.

A message is delivered to all meta instances referred by the item `$metaprocessRef`. Typically this is exactly one meta instance - the one that started the core process. If no meta instance references the core process, no message is sent.

### Published Messages

The process modeler can publish a message on any Imixs event of a core model by attaching a BPMN **Message** to the event (a `messageEventDefinition` of the Intermediate Catch Event). The name of the BPMN Message is the name of the published message.

```
[Check offer] → (release ✉ Message:"released") → [Offer released]
```

Each time a core process processes the event, the message is sent - also if an event leads back into the same task (e.g. a _Save_ event). Whether a message is relevant is decided by the meta model alone.

**BPMN 2.0 Definition**

```xml
<bpmn2:message id="Message_2" name="released"/>
...
<bpmn2:intermediateCatchEvent id="Event_1" imixs:activityid="20" name="Release">
  <bpmn2:messageEventDefinition id="messageEventDefinition_Eygofw" messageRef="Message_2"/>
</bpmn2:intermediateCatchEvent>
```

In contrast to a select event, the event has an `imixs:activityid`. It is a regular Imixs event processed by the user, which in addition publishes the message.

Published messages allow a meta instance to react while the core process is still running. For example, a customer may request an initial sampling for an offer. The offer is not accepted yet, but from the business point of view the project moves on into the initial sampling phase.

The process modeler does not need to know which meta workflows are using a message. The published messages are the public interface of a core model, similar to the public methods of an API. A message name should therefore be stable and should describe the business meaning.

The BPMN Message element can also hold additional data (`itemRef`), which can be used for detailed configurations in future scenarios.

### Completion Messages

A core process is completed when it reaches an **end task** of its workflow group. An end task is a task directly followed by a BPMN End Event. When a core process reaches an end task, the name of the end task is sent as a message. For example, the core process _Offer_ may define the end tasks _Accepted_ and _Rejected_.

End tasks always send a message. No further configuration is needed, so a core process never ends without notice. An event leading back into the same end task (e.g. a _Save_ event) does not send the completion message again. If a completed core process is reopened and reaches an end task later again, a new completion message is sent.

### Delivery

Each message is stored as an EventLog entry with the topic `metaworkflow.message` and the `$uniqueID` of the sending core process as reference. The entry holds the `$uniqueID`s of the receiving meta instances, copied from the item `$metaprocessRef` of the core process. The `MetaWorkflowHandler` loads each of these meta instances and delivers the message. The messages are processed asynchronously in the order they were sent.

## Message Events

The reaction of a meta instance to a message is defined by _Message Events_ in the meta model. In BPMN terms, a message event is an _Intermediate Message Catch Event_: it is not triggered by a user but waits for a message of a core process.

A message event is a regular Imixs event with a `messageEventDefinition` referring to a BPMN Message in the form `<workflow group>:<message>`. For example, the message `Offer:Accepted` reacts to the message `Accepted` sent by a core process of the workflow group _Offer_.

**BPMN 2.0 Definition**

```xml
<bpmn2:message id="Message_8" name="Offer:Accepted"/>
...
<bpmn2:intermediateCatchEvent id="CatchEvent_2" name="Offer accepted">
  <bpmn2:messageEventDefinition id="MessageEventDefinition_8" messageRef="Message_8"/>
</bpmn2:intermediateCatchEvent>
```

The message name must match exactly - there is no wildcard. Messages are matched by name, not by their BPMN id.

Messages are processed asynchronously by the `AsyncEventScheduler`, running as a system user. This is necessary because the user who processed the core process may not have write access to the meta instance.

For each message, the `MetaWorkflowHandler` looks for a message event **in the current task** of the meta instance that refers to the matching message. If a matching event is found, the meta instance is processed by this event. Otherwise the message is ignored.

Message events should be modeled as non-public events (`workflow.public=false`), so they are not shown to the user.

**Note:** A message only takes effect if the meta instance is in a task with a matching message event at the time the message is processed. If the meta instance has moved on to another task, the process owner must define the message event in that task as well. The status of a core process can still be read from the core process itself at any time.

### Starting, Selecting and Receiving

In the meta model, starting a core process, selecting a context and receiving a message use the same construct: an event with a message `<workflow group>:<message>`. The difference is defined by the core model:

- If the core model defines a **Message Start Event** with this message, the event starts a new core process.
- If the core model defines an **Intermediate Message Catch Event** (without `imixs:activityid`, leading to a task) with this message, the event selects an existing process as context.
- Otherwise the event is a **message event** and waits for this message from a running core process.

For this reason, the names of the start messages, select messages, published messages and end tasks of a core model must be unique. For example, a start message _Accepted_ and an end task _Accepted_ would make the message `Offer:Accepted` ambiguous.

An event can refer to several messages. Each message is evaluated on its own: a start message starts a new core process, a select message lets the user select a context, a receive message makes the event a message event. This allows to receive a message and start a new core process in one step:

```
[Offer] → (Offer accepted: "Offer:Accepted", "Order:create") → [Order]
```

The event _Offer accepted_ is triggered by the message `Accepted` of the core process _Offer_. When the event is processed, the message `Order:create` starts a new core process _Order_ and the meta instance moves on to the task _Order_.

Step by step, the event _Offer accepted_ works like this:

1. **Waiting** - The event is a non-public event, so the user does not see it. The meta instance is in the task _Offer_ and waits for the message `Offer:Accepted`.
2. **Triggering** - The core process _Offer_ reaches its end task _Accepted_ and sends the message `Accepted`. The `MetaWorkflowHandler` finds the event _Offer accepted_ in the current task of the meta instance and processes it as a system user.
3. **Starting** - During this processing, the `MetaWorkflowPlugin` evaluates the second message `Order:create`. As the core model _Order_ defines a Message Start Event `create`, the plugin starts a new core process _Order_.
4. **Moving on** - The meta instance moves on to the task _Order_.

In BPMN terms, the meta instance sends the message `Order:create` to the Message Start Event of the core model, which creates a new process instance. A meta instance never changes a **running** core process - the communication from the meta level down to the core level consists of starting core processes and selecting existing ones. A select message only declares which tasks can be selected. The selected process is referenced by the meta instance, but it is not processed and remains unchanged.

**Note:** The setting `workflow.public=false` hides an event in the user interface. A user with write access could still trigger the event through the API. For the regular user, however, a message event is an event that is triggered by the engine only.

### Available Messages

A meta modeler can offer the process owner the list of available messages for each core workflow group (`ModelService.findAllCoreWorkflowGroups()`). The method `ModelManager.findMessageInterfaceByGroup(model, group)` returns this message interface of a core process, in this order:

1. **Start messages:** the messages of all Message Start Events of the core model,
2. **Select messages:** the messages of all Intermediate Message Catch Events without `imixs:activityid` leading to a task,
3. **Published messages:** the messages of all Imixs events (with `imixs:activityid`),
4. **Completion messages:** the names of all end tasks of the core model.

Each message is returned as an `ItemCollection` with the items `name`, `type` (`start`, `select`, `published` or `completion`) and `documentation` (the documentation of the event or end task defining the message). Each part is sorted by name.

A workflow group without any start message or select message has an empty message interface: no meta instance can reference such a process, so none of its messages will ever arrive.

## Example: Project Order

The core process _Offer_ defines the Message Start Event `create`, publishes the message _Initial sampling requested_ on its event _Request initial sampling_ and defines the end tasks _Accepted_ and _Rejected_. The core processes _Inquiry_, _Order_ and _Invoice_ also define a Message Start Event `create`, and _Inquiry_ and _Order_ define an end task named _Completed_.

The meta model _Project Order_ could define the following tasks and events:

| Task             | Event                      | Type                 | BPMN Messages                       | Next Task        |
| ---------------- | -------------------------- | -------------------- | ----------------------------------- | ---------------- |
| (Start)          | Create                     | public               | `Inquiry:create`                    | Inquiry          |
| Inquiry          | Inquiry completed          | message (not public) | `Inquiry:Completed`                 | Offer            |
| Offer            | Create Offer               | public               | `Offer:create`                      | Offer            |
| Offer            | Initial sampling requested | message (not public) | `Offer:Initial sampling requested`  | Initial Sampling |
| Offer            | Offer accepted             | message (not public) | `Offer:Accepted`, `Order:create`    | Order            |
| Initial Sampling | Offer accepted             | message (not public) | `Offer:Accepted`, `Order:create`    | Order            |
| Order            | Order completed            | message (not public) | `Order:Completed`, `Invoice:create` | Invoice          |

When the customer requests an initial sampling, the meta instance moves from _Offer_ to _Initial Sampling_, although the offer is still running. When the offer is accepted later, the message event _Offer accepted_ in _Initial Sampling_ starts a new order and moves the meta instance on to _Order_.

The event _Create Offer_ can be triggered by the process owner several times, for example to create a second offer. A rejected offer does not change the meta instance, because there is no message event for the message `Offer:Rejected`.

## Configuration

Messages are processed by the `AsyncEventScheduler`. The scheduler must be enabled:

    ASYNCEVENT_PROCESSOR_ENABLED - must be set to true (default=false)
    ASYNCEVENT_PROCESSOR_INTERVAL - timeout period in milliseconds
    ASYNCEVENT_PROCESSOR_DEADLOCK - deadlock in milliseconds (default 1 minute)

See the section [Async Events](./asyncevents.html) for details.

## Reference

Meta workflows use BPMN elements only. The type of a model is defined by its plugin list.

**BPMN elements**

| Element                                                            | Model      | Description                                                                                                                                                 |
| ------------------------------------------------------------------ | ---------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Message Start Event                                                | Core model | The core process can be started by this message                                                                                                             |
| Message Catch Event without `imixs:activityid` (leading to a task) | Core model | The task allows to select the process as the context of a meta instance by this message                                                                     |
| Imixs event with a message (with `imixs:activityid`)               | Core model | The event sends the referred message each time it is processed                                                                                              |
| End Event (following a task)                                       | Core model | The task sends its own name as completion message                                                                                                           |
| Event with message `<group>:<message>`                             | Meta model | Starts a core process (start message), selects a context (select message) or reacts to a message of a core process - an event can refer to several messages |

**Model items**

| Item         | Stored in              | Description                                                                      |
| ------------ | ---------------------- | -------------------------------------------------------------------------------- |
| `txtplugins` | Definitions of a model | `MetaWorkflowPlugin` marks a meta model, `CoreWorkflowPlugin` marks a core model |

**Workitem items**

| Item              | Stored in    | Description                                            |
| ----------------- | ------------ | ------------------------------------------------------ |
| `$metaprocessRef` | Core process | List of `$uniqueID`s of all referencing meta instances |

**EventLog entry** (topic `metaworkflow.message`, reference = `$uniqueID` of the sending core process):

| Item                   | Description                                  |
| ---------------------- | -------------------------------------------- |
| `$metaprocess.group`   | Workflow group of the sending core process   |
| `$metaprocess.message` | Name of the message                          |
| `$metaprocessref`      | `$uniqueID`s of the receiving meta instances |
