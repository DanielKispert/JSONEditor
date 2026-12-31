package com.daniel.jsoneditor.controller.commands;

import com.daniel.jsoneditor.controller.impl.commands.CommandManager;
import com.daniel.jsoneditor.controller.impl.commands.CommandManagerImpl;
import com.daniel.jsoneditor.model.impl.ModelFactory;
import com.daniel.jsoneditor.model.impl.ModelImpl;
import com.daniel.jsoneditor.model.commands.CommandFactory;
import com.daniel.jsoneditor.model.changes.ChangeType;
import com.daniel.jsoneditor.model.changes.ModelChange;
import com.daniel.jsoneditor.model.statemachine.impl.EventSenderImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;


/**
 * Tests CommandManager with simple add/undo/redo scenarios.
 */
public class CommandManagerTest
{
    private static final ObjectMapper M = new ObjectMapper();
    
    private ModelImpl createModel() throws Exception
    {
        ObjectNode root = M.createObjectNode();
        root.set("arr", M.createArrayNode());
        ObjectNode schemaRoot = M.createObjectNode();
        schemaRoot.put("type", "object");
        ObjectNode properties = M.createObjectNode();
        ObjectNode arrSchema = M.createObjectNode();
        arrSchema.put("type", "array");
        ObjectNode items = M.createObjectNode();
        items.put("type", "object");
        items.set("properties", M.createObjectNode());
        arrSchema.set("items", items);
        properties.set("arr", arrSchema);
        schemaRoot.set("properties", properties);
        JsonSchema schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(schemaRoot);
        ModelImpl model = ModelFactory.createEmpty();
        model.jsonAndSchemaSuccessfullyValidated(new File("dummy.json"), new File("dummy_schema.json"), root, schema);
        return model;
    }
    
    @Test
    void testExecuteUndoRedoSingleAdd() throws Exception
    {
        ModelImpl model = createModel();
        CommandManager mgr = new CommandManagerImpl(model);
        CommandFactory factory = model.getCommandFactory();
        
        List<ModelChange> changes = mgr.executeCommand(factory.addNodeToArrayCommand("/arr"));
        assertEquals(1, changes.size());
        ModelChange c = changes.get(0);
        assertEquals(ChangeType.ADD, c.getType());
        assertEquals("/arr/0", c.getPath());
        assertNotNull(c.getNewValue());
        ArrayNode arr = (ArrayNode) model.getNodeForPath("/arr").getNode();
        assertEquals(1, arr.size());
        
        List<ModelChange> undo = mgr.undo();
        assertEquals(1, undo.size());
        ModelChange u = undo.get(0);
        assertEquals(ChangeType.REMOVE, u.getType());
        assertEquals("/arr/0", u.getPath());
        assertEquals(0, arr.size());
        
        List<ModelChange> redo = mgr.redo();
        assertEquals(1, redo.size());
        ModelChange r = redo.get(0);
        assertEquals(ChangeType.ADD, r.getType());
        assertEquals(1, arr.size());
    }
    
    @Test
    void testRemoveArrayElementUndoRedoRestoresOrder() throws Exception
    {
        final ModelImpl model = createModel();
        final CommandManager mgr = new CommandManagerImpl(model);
        final CommandFactory factory = model.getCommandFactory();
        final ArrayNode arr = (ArrayNode) model.getNodeForPath("/arr").getNode();
        arr.addObject().put("id", "first");
        arr.addObject().put("id", "middle");
        arr.addObject().put("id", "last");

        mgr.executeCommand(factory.removeNodesCommand(List.of("/arr/1")));
        mgr.undo();

        assertEquals(3, arr.size());
        assertEquals(List.of("first", "middle", "last"), ids(arr));

        mgr.redo();
        assertEquals(2, arr.size());
        assertEquals(List.of("first", "last"), ids(arr));

        mgr.undo();
        mgr.executeCommand(factory.removeNodesCommand(List.of("/arr/0")));
        mgr.undo();
        assertEquals(3, arr.size());
        assertEquals(List.of("first", "middle", "last"), ids(arr));

        final ArrayNode replay = arr.deepCopy();
        final List<ModelChange> multiRemoval = mgr.executeCommand(
                factory.removeNodesCommand(List.of("/arr/0", "/arr/1")));
        for (final ModelChange change : multiRemoval)
        {
            replay.remove(Integer.parseInt(change.getPath().substring(change.getPath().lastIndexOf('/') + 1)));
        }
        assertEquals(arr, replay);

        mgr.undo();
        assertEquals(3, arr.size());
        assertEquals(List.of("first", "middle", "last"), ids(arr));

        mgr.redo();
        assertEquals(1, arr.size());
        assertEquals(List.of("last"), ids(arr));
    }

    private List<String> ids(ArrayNode arr)
    {
        final List<String> ids = new ArrayList<>();
        for (int i = 0; i < arr.size(); i++)
        {
            ids.add(arr.get(i).get("id").asText());
        }
        return ids;
    }

    @Test
    void testUndoEmptyStack() throws Exception
    {
        ModelImpl model = createModel();
        CommandManager mgr = new CommandManagerImpl(model);
        assertTrue(mgr.undo().isEmpty());
        assertTrue(mgr.redo().isEmpty());
    }
    
    @Test
    void testMultipleAddsUndoRedoOrder() throws Exception
    {
        ModelImpl model = createModel();
        CommandManager mgr = new CommandManagerImpl(model);
        CommandFactory factory = model.getCommandFactory();
        mgr.executeCommand(factory.addNodeToArrayCommand("/arr"));
        mgr.executeCommand(factory.addNodeToArrayCommand("/arr"));
        mgr.executeCommand(factory.addNodeToArrayCommand("/arr"));
        ArrayNode arr = (ArrayNode) model.getNodeForPath("/arr").getNode();
        assertEquals(3, arr.size());
        mgr.undo(); // remove third
        assertEquals(2, arr.size());
        mgr.undo(); // remove second
        assertEquals(1, arr.size());
        mgr.redo(); // add second back
        assertEquals(2, arr.size());
        mgr.redo(); // add third back
        assertEquals(3, arr.size());
    }
}
