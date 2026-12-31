package com.daniel.jsoneditor.controller.impl.commands;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;

import com.daniel.jsoneditor.model.WritableModel;
import com.daniel.jsoneditor.model.changes.ChangeType;
import com.daniel.jsoneditor.model.changes.ModelChange;
import com.daniel.jsoneditor.model.json.JsonNodeWithPath;
import com.daniel.jsoneditor.model.commands.Command;
import com.daniel.jsoneditor.model.statemachine.impl.Event;
import com.daniel.jsoneditor.model.statemachine.impl.EventEnum;
import com.daniel.jsoneditor.model.validation.ModelValidationException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


/**
 * Implementation of CommandManager that manages command execution history and performs undo/redo
 * based on immutable ModelChange entries. Applies changes through the public WritableModel API
 * (no internal shortcuts) to keep semantics consistent.
 */
public class CommandManagerImpl implements CommandManager
{
    private static final Logger logger = LoggerFactory.getLogger(CommandManagerImpl.class);
    
    private final Deque<HistoryEntry> undoStack = new ArrayDeque<>();
    
    private final Deque<HistoryEntry> redoStack = new ArrayDeque<>();
    
    private final WritableModel model;
    
    private int savedStateIndex = 0; // Index in undo stack where the last save occurred
    
    private UnsavedChangesCallback unsavedChangesCallback;
    
    /**
     * @param model
     *         writable model used to apply and revert changes
     */
    public CommandManagerImpl(WritableModel model)
    {
        this.model = model;
    }
    
    @Override
    public void setUnsavedChangesCallback(final UnsavedChangesCallback callback)
    {
        this.unsavedChangesCallback = callback;
    }
    
    /**
     * Notifies the callback about unsaved changes count if callback is set.
     */
    private void notifyUnsavedChangesCount()
    {
        if (unsavedChangesCallback != null)
        {
            unsavedChangesCallback.onUnsavedChangesCountChanged(getUnsavedChangesCount());
        }
    }
    
    @Override
    public List<ModelChange> executeCommand(final Command cmd)
    {
        if (logger.isDebugEnabled())
        {
            final StackTraceElement caller = Thread.currentThread().getStackTrace()[3];
            logger.debug("Executing command: {} (called from {}.{}:{})",
                cmd.getLabel(),
                caller.getClassName().substring(caller.getClassName().lastIndexOf('.') + 1),
                caller.getMethodName(),
                caller.getLineNumber());
        }
        final List<ModelChange> changes = safeList(cmd.execute());
        for (final ModelChange change : changes)
        {
            logger.debug("Model Change executed: {}", change);
        }
        if (!changes.isEmpty() && cmd.isUndoable())
        {
            undoStack.push(new HistoryEntry(cmd, changes));
            redoStack.clear();
            notifyUnsavedChangesCount(); // Notify about changes count update
        }
        // notify UI regardless of undoability when something happened
        if (!changes.isEmpty())
        {
            model.sendEvent(new Event(EventEnum.COMMAND_APPLIED, cmd, "EXECUTE", changes));
        }
        return changes;
    }
    
    @Override
    public List<ModelChange> undo()
    {
        if (undoStack.isEmpty())
        {
            return List.of();
        }
        final HistoryEntry entry = undoStack.pop();
        final List<ModelChange> inverted = invert(entry.getChanges());
        apply(inverted);
        redoStack.push(entry);
        notifyUnsavedChangesCount(); // Notify about changes count update
        if (!inverted.isEmpty())
        {
            model.sendEvent(new Event(EventEnum.COMMAND_APPLIED, entry.getCommand(), "UNDO", inverted));
        }
        return inverted; // return inverse (REMOVE for previous ADD)
    }
    
    @Override
    public List<ModelChange> redo()
    {
        if (redoStack.isEmpty())
        {
            return List.of();
        }
        final HistoryEntry entry = redoStack.pop();
        apply(entry.getChanges());
        undoStack.push(entry);
        notifyUnsavedChangesCount(); // Notify about changes count update
        if (!entry.getChanges().isEmpty())
        {
            model.sendEvent(new Event(EventEnum.COMMAND_APPLIED, entry.getCommand(), "REDO", entry.getChanges()));
        }
        return entry.getChanges();
    }
    
    private void apply(List<ModelChange> changes)
    {
        for (int i = 0; i < changes.size(); i++)
        {
            final ModelChange c = changes.get(i);
            try
            {
                if (c.getType() == ChangeType.REMOVE)
                {
                    final List<String> paths = new ArrayList<>();
                    while (i < changes.size() && changes.get(i).getType() == ChangeType.REMOVE)
                    {
                        paths.add(changes.get(i++).getPath());
                    }
                    i--;
                    model.removeNodes(paths);
                    continue;
                }
                switch (c.getType())
                {
                    case ADD:
                        if (c.isInsert())
                        {
                            model.insertNode(c.getPath(), c.getNewValue());
                        }
                        else
                        {
                            model.setNode(c.getPath(), c.getNewValue());
                        }
                        break;
                    case REPLACE:
                        model.setNode(c.getPath(), c.getNewValue());
                        break;
                    case REMOVE:
                        model.removeNodes(List.of(c.getPath()));
                        break;
                    case MOVE:
                        applyMove(c);
                        break;
                    case SORT:
                        applySort(c);
                        break;
                }
            }
            catch (ModelValidationException e)
            {
                // Undo/redo restores a previously valid state — validation should never block this.
                // If it does, the model state is inconsistent. Log and continue to avoid data loss.
                logger.error("Unexpected validation error during undo/redo at {}: {}", c.getPath(), e.getMessage());
            }
        }
    }
    
    private void applyMove(ModelChange c)
    {
        // path points to parent array
        JsonNode parent = model.getNodeForPath(c.getPath()).getNode();
        if (parent != null && parent.isArray())
        {
            ArrayNode array = (ArrayNode) parent;
            int from = c.getFromIndex();
            int to = c.getToIndex();
            if (from >= 0 && from < array.size() && to >= 0 && to < array.size())
            {
                JsonNode node = array.remove(from);
                if (to > from)
                {
                    to = to - 1; // adjust after removal
                }
                array.insert(to, node);
            }
        }
    }
    
    private void applySort(ModelChange c)
    {
        JsonNode parent = model.getNodeForPath(c.getPath()).getNode();
        if (parent != null && parent.isArray())
        {
            ArrayNode array = (ArrayNode) parent;
            array.removeAll();
            ArrayNode newOrder = (ArrayNode) c.getNewValue();
            // copy elements
            for (JsonNode n : newOrder)
            {
                array.add(n.deepCopy());
            }
        }
    }
    
    private List<ModelChange> invert(List<ModelChange> original)
    {
        final List<ModelChange> out = new ArrayList<>(original.size());
        for (int i = original.size() - 1; i >= 0; i--)
        {
            final ModelChange c = original.get(i);
            switch (c.getType())
            {
                case ADD:
                    out.add(ModelChange.remove(c.getPath(), c.getNewValue()));
                    break;
                case REMOVE:
                    if (isArrayElementPath(c.getPath()))
                    {
                        out.add(ModelChange.insert(c.getPath(), c.getOldValue()));
                    }
                    else
                    {
                        out.add(ModelChange.add(c.getPath(), c.getOldValue()));
                    }
                    break;
                case REPLACE:
                    out.add(ModelChange.replace(c.getPath(), c.getNewValue(), c.getOldValue()));
                    break;
                case MOVE:
                    out.add(ModelChange.move(c.getPath(), c.getToIndex(), c.getFromIndex()));
                    break;
                case SORT:
                    out.add(ModelChange.sort(c.getPath(), c.getNewValue(), c.getOldValue()));
                    break;
            }
        }
        final List<ModelChange> inserts = out.stream().filter(ModelChange::isInsert).sorted(
                Comparator.comparing(ModelChange::getPath, this::compareArrayPaths)).toList();
        int insertIndex = 0;
        for (int i = 0; i < out.size(); i++)
        {
            if (out.get(i).isInsert())
            {
                out.set(i, inserts.get(insertIndex++));
            }
        }
        return out;
    }
    
    private int compareArrayPaths(String first, String second)
    {
        final String firstParent = first.substring(0, first.lastIndexOf('/'));
        final String secondParent = second.substring(0, second.lastIndexOf('/'));
        final int parentComparison = firstParent.compareTo(secondParent);
        if (parentComparison != 0)
        {
            return parentComparison;
        }
        return Integer.compare(Integer.parseInt(first.substring(first.lastIndexOf('/') + 1)),
                Integer.parseInt(second.substring(second.lastIndexOf('/') + 1)));
    }
    
    private boolean isArrayElementPath(String path)
    {
        final int separator = path.lastIndexOf('/');
        if (separator < 0 || separator == path.length() - 1)
        {
            return false;
        }
        try
        {
            Integer.parseInt(path.substring(separator + 1));
            final JsonNodeWithPath parent = model.getNodeForPath(path.substring(0, separator));
            return parent != null && parent.isArray();
        }
        catch (NumberFormatException e)
        {
            return false;
        }
    }
    
    private List<ModelChange> safeList(List<ModelChange> list)
    {
        return list == null ? List.of() : list;
    }
    
    @Override
    public void clearHistory()
    {
        undoStack.clear();
        redoStack.clear();
        savedStateIndex = 0; // Reset saved state when clearing history
        notifyUnsavedChangesCount(); // Notify about changes count update
    }
    
    @Override
    public void markAsSaved()
    {
        savedStateIndex = undoStack.size();
        notifyUnsavedChangesCount();
    }
    
    @Override
    public List<CommandManager.HistoryEntry> getUndoHistory()
    {
        return new ArrayList<>(undoStack);
    }
    
    @Override
    public List<ModelChange> revertToHistoryEntry(CommandManager.HistoryEntry targetEntry)
    {
        final List<ModelChange> allChanges = new ArrayList<>();
        
        // Find the target entry in undo stack
        final List<HistoryEntry> undoList = new ArrayList<>(undoStack);
        int targetIndex = -1;
        for (int i = 0; i < undoList.size(); i++)
        {
            if (undoList.get(i) == targetEntry)
            {
                targetIndex = i;
                break;
            }
        }
        
        if (targetIndex == -1)
        {
            return allChanges; // Entry not found
        }
        
        // Undo commands until we reach the target (inclusive)
        for (int i = 0; i <= targetIndex; i++)
        {
            final List<ModelChange> changes = undo();
            allChanges.addAll(changes);
        }
        
        return allChanges;
    }
    
    private int getUnsavedChangesCount()
    {
        return Math.abs(undoStack.size() - savedStateIndex);
    }
    
    private static final class HistoryEntry implements CommandManager.HistoryEntry
    {
        private final Command command;
        
        private final List<ModelChange> changes;
        
        private final long timestamp;
        
        private boolean bookmarked = false;
        
        HistoryEntry(Command command, List<ModelChange> changes)
        {
            this.command = command;
            this.changes = changes;
            this.timestamp = System.currentTimeMillis();
        }
        
        @Override
        public Command getCommand()
        {
            return command;
        }
        
        @Override
        public List<ModelChange> getChanges()
        {
            return changes;
        }
        
        @Override
        public long getTimestamp()
        {
            return timestamp;
        }
        
        @Override
        public boolean isBookmarked()
        {
            return bookmarked;
        }
        
        @Override
        public void setBookmarked(boolean bookmarked)
        {
            this.bookmarked = bookmarked;
        }
    }
}
