package com.daniel.jsoneditor.model.commands.impl;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

import com.daniel.jsoneditor.model.WritableModelInternal;
import com.daniel.jsoneditor.model.changes.ModelChange;
import com.daniel.jsoneditor.model.commands.CommandCategory;
import com.fasterxml.jackson.databind.JsonNode;

public class RemoveNodesCommand extends BaseCommand
{
    private final List<String> paths;
    
    public RemoveNodesCommand(final WritableModelInternal model, final List<String> paths)
    {
        super(model);
        this.paths = paths == null ? List.of() : paths.stream().sorted(removalOrder()).collect(Collectors.toList());
    }
    
    @Override
    public CommandCategory getCategory() { return CommandCategory.STRUCTURE; }
    
    @Override
    public String getLabel()
    {
        if (paths.size() == 1)
        {
            return "Remove 1 Node";
        }
        return "Remove " + paths.size() + " Nodes";
    }
    
    /** Returns and applies removals in the same shift-safe path order. */
    @Override
    public List<ModelChange> execute()
    {
        if (paths.isEmpty())
        {
            return noChanges();
        }
        final List<ModelChange> changes = new ArrayList<>();
        for (final String path : paths)
        {
            final JsonNode oldNode = model.getNodeForPath(path).getNode();
            if (!oldNode.isMissingNode())
            {
                changes.add(ModelChange.remove(path, oldNode));
                model.removeNodes(List.of(path));
            }
        }
        return changes;
    }

    private static Comparator<String> removalOrder()
    {
        return Comparator.comparingInt(RemoveNodesCommand::pathDepth).reversed()
                .thenComparing(RemoveNodesCommand::comparePathsForRemoval);
    }

    private static int pathDepth(final String path)
    {
        return (int) path.chars().filter(character -> character == '/').count();
    }

    private static int comparePathsForRemoval(final String first, final String second)
    {
        final String[] firstSegments = first.split("/");
        final String[] secondSegments = second.split("/");
        for (int i = 0; i < Math.min(firstSegments.length, secondSegments.length); i++)
        {
            final int comparison = compareSegmentsDescending(firstSegments[i], secondSegments[i]);
            if (comparison != 0)
            {
                return comparison;
            }
        }
        return 0;
    }

    private static int compareSegmentsDescending(final String first, final String second)
    {
        try
        {
            return Integer.compare(Integer.parseInt(second), Integer.parseInt(first));
        }
        catch (NumberFormatException ignored)
        {
            return second.compareTo(first);
        }
    }
}

