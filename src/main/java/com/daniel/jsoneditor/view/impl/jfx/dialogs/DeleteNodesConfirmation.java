package com.daniel.jsoneditor.view.impl.jfx.dialogs;

import java.util.List;
import java.util.function.BooleanSupplier;

import com.daniel.jsoneditor.controller.Controller;
import javafx.scene.control.ButtonType;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;


public final class DeleteNodesConfirmation
{
    public static final KeyCodeCombination DELETE_SHORTCUT =
            new KeyCodeCombination(KeyCode.D, KeyCombination.SHORTCUT_DOWN);

    private static volatile BooleanSupplier confirmationOverride;

    private DeleteNodesConfirmation()
    {
    }

    /**
     * Prompts before deleting a non-root node through the controller.
     */
    public static void confirmAndDelete(Controller controller, String path)
    {
        if (path == null || path.isEmpty())
        {
            return;
        }
        final BooleanSupplier confirmation = confirmationOverride == null ? DeleteNodesConfirmation::showConfirmation
                : confirmationOverride;
        if (confirmation.getAsBoolean())
        {
            controller.removeNodes(List.of(path));
        }
    }

    /**
     * Test hook; pass null to restore the dialog.
     */
    public static void setConfirmationForTesting(BooleanSupplier confirmation)
    {
        confirmationOverride = confirmation;
    }

    private static boolean showConfirmation()
    {
        final AreYouSureDialog dialog = new AreYouSureDialog("Delete Node", "Are you sure you want to delete this node?",
                "This will delete the node and all its children.");
        return dialog.showAndWait().filter(response -> response == ButtonType.YES).isPresent();
    }
}
