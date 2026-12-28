package com.cad.engine;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Command-pattern Undo/Redo stack so every edit (single line, property update,
 * delete, annotation, DXF import, sketch reconstruction, stress batch) is reversible.
 */
public class CommandStack {
    public interface CadCommand {
        String label();
        void execute();
        void undo();
    }

    private static final int MAX_HISTORY = 100;
    private final Deque<CadCommand> undoStack = new ArrayDeque<>();
    private final Deque<CadCommand> redoStack = new ArrayDeque<>();

    public synchronized void execute(CadCommand cmd) {
        cmd.execute();
        undoStack.push(cmd);
        while (undoStack.size() > MAX_HISTORY) {
            undoStack.removeLast();
        }
        redoStack.clear();
    }

    public synchronized String undo() {
        if (undoStack.isEmpty()) return null;
        CadCommand cmd = undoStack.pop();
        cmd.undo();
        redoStack.push(cmd);
        return cmd.label();
    }

    public synchronized String redo() {
        if (redoStack.isEmpty()) return null;
        CadCommand cmd = redoStack.pop();
        cmd.execute();
        undoStack.push(cmd);
        return cmd.label();
    }

    public synchronized boolean canUndo() {
        return !undoStack.isEmpty();
    }

    public synchronized boolean canRedo() {
        return !redoStack.isEmpty();
    }

    public synchronized int undoDepth() {
        return undoStack.size();
    }

    public synchronized int redoDepth() {
        return redoStack.size();
    }

    public synchronized String lastAction() {
        return undoStack.isEmpty() ? null : undoStack.peek().label();
    }

    public synchronized void clear() {
        undoStack.clear();
        redoStack.clear();
    }
}
