package com.freerdp.freerdpcore.presentation;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.Selection;
import android.text.SpannableStringBuilder;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import com.freerdp.freerdpcore.utils.ImeTailDiff;

/** Local IME context for text authored here, NOT a mirror of the remote document. */
final class RemoteInputConnection extends BaseInputConnection {
    interface Sink {
        boolean edit(int backspaces, String append);
        boolean key(KeyEvent event);
    }
    private final View target;
    private final Sink sink;
    // Expose a real, connection-local Editable. BaseInputConnection treats its own
    // internal Editable as a dummy and reports an unknown surrounding-text offset.
    private final Editable authored = new SpannableStringBuilder();
    private String emitted = "";
    private String pending;
    private final Handler output = new Handler(Looper.getMainLooper());
    private final Runnable sendPending = () -> drainCommittedText();
    // Fixed window from the first queued edit, not a trailing debounce. The
    // ordinary one-code-point typing path is immediate on an empty queue.
    static final long EDIT_WINDOW_MS = 16;
    private int batches, operations;
    private boolean notifySelection, closed;
    private static final int MAX_CONTEXT = 4096, RETAIN_CONTEXT = 1024;

    RemoteInputConnection(View target, Sink sink) {
        super(target, true); // Real local Editable: do not erase context on every commit.
        this.target = target;
        this.sink = sink;
        Selection.setSelection(authored, 0);
    }

    @Override public Editable getEditable() { return authored; }

    static void configureEditor(EditorInfo attrs) {
        attrs.actionLabel = null;
        attrs.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE |
            InputType.TYPE_TEXT_FLAG_AUTO_CORRECT;
        attrs.imeOptions = EditorInfo.IME_ACTION_NONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI |
            EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
        attrs.initialSelStart = attrs.initialSelEnd = 0;
        if (android.os.Build.VERSION.SDK_INT >= 30) attrs.setInitialSurroundingText("");
    }

    void discardContext() {
        cancelPending();
        emitted = "";
        Editable text = getEditable();
        removeComposingSpans(text);
        text.clear();
        Selection.setSelection(text, 0);
        batches = 0;
        notifySelection = true;
        publishSelection();
    }

    @Override public void closeConnection() {
        // Closing/focus changes must never commit an old candidate into a new field.
        closed = true;
        discardContext();
    }

    @Override public boolean beginBatchEdit() {
        if (closed) return false;
        batches++;
        return true;
    }

    @Override public boolean endBatchEdit() {
        if (batches == 0 || closed) return false;
        batches--;
        if (batches == 0 && operations == 0) flush();
        return batches > 0;
    }

    @Override public boolean setComposingText(CharSequence text, int cursor) {
        if (closed || text == null) return false;
        operations++;
        boolean ok = super.setComposingText(text, cursor);
        notifySelection = true;
        operations--;
        return complete(ok);
    }

    @Override public boolean setComposingRegion(int start, int end) {
        if (closed || start < 0 || end < 0 || start > getEditable().length() ||
            end > getEditable().length()) return false;
        operations++;
        boolean ok = super.setComposingRegion(start, end);
        operations--;
        // Changing only the composing range does not request a selection update.
        return ok;
    }

    @Override public boolean commitText(CharSequence text, int cursor) {
        if (closed || text == null) return false;
        operations++;
        boolean ok = super.commitText(text, cursor);
        notifySelection = true;
        operations--;
        return complete(ok);
    }

    @Override public boolean finishComposingText() {
        if (closed) return false;
        operations++;
        boolean ok = super.finishComposingText();
        notifySelection = true;
        operations--;
        return complete(ok);
    }

    @Override public boolean setSelection(int start, int end) {
        if (closed) return false;
        Editable text = getEditable();
        // A keyboard may select its last committed word before committing an
        // alternative. This is a local selection only; do not move the remote caret.
        if (start < 0 || end < 0 || start > text.length() || end > text.length() ||
            (getComposingSpanStart(text) < 0 && (start != text.length() || end != start) &&
             !selectsLastWord(text, Math.min(start, end), Math.max(start, end))))
            return false;
        boolean ok = super.setSelection(start, end);
        notifySelection = true;
        publishSelection();
        return ok;
    }

    private static boolean selectsLastWord(CharSequence s, int start, int end) {
        int wordEnd = s.length();
        // Some keyboards already sent the space, others keep it pending.
        if (wordEnd > 0 && s.charAt(wordEnd - 1) == ' ') wordEnd--;
        if (start >= end || (end != wordEnd && end != s.length())) return false;
        int first = wordEnd;
        while (first > 0 && isWordPart(Character.codePointBefore(s, first)))
            first -= Character.charCount(Character.codePointBefore(s, first));
        return first == start && first < wordEnd;
    }

    private static boolean isWordPart(int cp) {
        int type = Character.getType(cp);
        return Character.isLetterOrDigit(cp) || cp == '\'' || cp == '’' || cp == '-' ||
            type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK;
    }

    @Override public boolean deleteSurroundingText(int before, int after) {
        return delete(before, after, false);
    }
    @Override public boolean deleteSurroundingTextInCodePoints(int before, int after) {
        return delete(before, after, true);
    }
    private boolean delete(int before, int after, boolean codePoints) {
        if (closed || before < 0 || after < 0) return false;
        if (getEditable().length() == 0) {
            // Explicit ordinary deletion remains usable without assuming a remote
            // word length. Never synthesize a bulk deletion outside known text.
            if (before > 1 || after > 1) return false;
            boolean ok = true;
            if (before == 1) ok = keyPair(KeyEvent.KEYCODE_DEL);
            if (after == 1) ok = keyPair(KeyEvent.KEYCODE_FORWARD_DEL) && ok;
            return ok;
        }
        boolean ordinaryBackspace = before == 1 && after == 0 &&
            getComposingSpanStart(getEditable()) < 0 &&
            Selection.getSelectionStart(getEditable()) == getEditable().length() &&
            Selection.getSelectionEnd(getEditable()) == getEditable().length();
        operations++;
        // Stock Android semantics exclude the composing range. In particular,
        // deleting the separator before a candidate must not eat its last letter.
        boolean ok = codePoints ? super.deleteSurroundingTextInCodePoints(before, after) :
                                  super.deleteSurroundingText(before, after);
        notifySelection = true;
        operations--;
        String previous = pending != null ? pending : emitted;
        if (ordinaryBackspace && ImeTailDiff.between(previous, getEditable().toString()) == null) {
            // This is an explicit single Backspace, not a guessed bulk correction.
            boolean sent = drainCommittedText() && keyPair(KeyEvent.KEYCODE_DEL);
            discardContext();
            return sent;
        }
        return complete(ok);
    }

    @Override public boolean replaceText(int start, int end, CharSequence text, int cursor,
                                         android.view.inputmethod.TextAttribute attributes) {
        if (closed || text == null || start < 0 || end < start || end > getEditable().length()) return false;
        operations++;
        boolean ok = super.replaceText(start, end, text, cursor, attributes);
        notifySelection = true;
        operations--;
        return complete(ok);
    }

    @Override public boolean sendKeyEvent(KeyEvent event) {
        if (closed) return false;
        if (event.getKeyCode() == KeyEvent.KEYCODE_SPACE && !event.isCtrlPressed() && !event.isAltPressed()) {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return true;
            return finishComposingText() && commitText(" ", 1);
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_DEL && getEditable().length() > 0) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                finishComposingText();
                return deleteSurroundingTextInCodePoints(1, 0);
            }
            return true;
        }
        // Arrow/Enter/shortcuts may move the remote caret or switch fields.
        finishComposingText();
        drainCommittedText();
        discardContext();
        return sink.key(event);
    }

    private boolean keyPair(int code) {
        boolean down = sink.key(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        boolean up = sink.key(new KeyEvent(KeyEvent.ACTION_UP, code));
        return down && up;
    }
    private boolean complete(boolean ok) {
        if (operations == 0 && batches == 0) return flush() && ok;
        return ok;
    }
    private boolean flush() {
        if (closed) return false;
        Editable text = getEditable();
        if (getComposingSpanStart(text) < 0) {
            String next = text.toString();
            ImeTailDiff diff = ImeTailDiff.between(emitted, next);
            if (diff == null) {
                // Do not attach a guessed delete to a correction we cannot represent.
                discardContext();
                return false;
            }
            boolean tail = Selection.getSelectionStart(text) == text.length() &&
                           Selection.getSelectionEnd(text) == text.length();
            boolean hadPending = pending != null;
            if (!tail && next.equals(hadPending ? pending : emitted)) {
                // A selection-only batch prepares a candidate replacement; there
                // is no remote change to send and nothing to invalidate here.
                publishSelection();
                return true;
            }
            pending = next;
            if (!tail || next.length() > MAX_CONTEXT ||
                (!hadPending && diff.backspaces == 0 &&
                 diff.append.codePointCount(0, diff.append.length()) <= 1)) {
                if (!drainCommittedText()) return false;
                // The remote caret is unobservable and RDP output ends at the tail.
                if (!tail) discardContext();
            } else if (!hadPending && !output.postDelayed(sendPending, EDIT_WINDOW_MS)) {
                return drainCommittedText();
            }
        }
        publishSelection();
        return true;
    }
    private void cancelPending() {
        if (pending != null) {
            pending = null;
            output.removeCallbacks(sendPending);
        }
    }

    /** Same main-thread barrier as key/touch dispatch. Never flush on focus loss. */
    boolean drainCommittedText() {
        if (closed) return false;
        if (pending == null) return true;
        String next = pending;
        cancelPending();
        ImeTailDiff diff = ImeTailDiff.between(emitted, next);
        if (diff == null || !hasPairedSurrogates(diff.append) ||
            ((diff.backspaces != 0 || !diff.append.isEmpty()) &&
                            !sink.edit(diff.backspaces, diff.append))) {
            // The sink may have sent part of the edit. Do not replay it or guess.
            discardContext();
            return false;
        }
        emitted = next;

        Editable text = getEditable();
        if (text.length() > MAX_CONTEXT && getComposingSpanStart(text) < 0 &&
            next.contentEquals(text) && Selection.getSelectionStart(text) == text.length() &&
            Selection.getSelectionEnd(text) == text.length()) {
            int start = text.length() - RETAIN_CONTEXT;
            if (Character.isLowSurrogate(text.charAt(start))) start++;
            text.delete(0, start);
            emitted = text.toString();
            Selection.setSelection(text, text.length());
            notifySelection = true;
        }
        publishSelection();
        return true;
    }

    private static boolean hasPairedSurrogates(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLowSurrogate(c)) return false;
            if (Character.isHighSurrogate(c) &&
                (++i == text.length() || !Character.isLowSurrogate(text.charAt(i)))) return false;
        }
        return true;
    }

    private void publishSelection() {
        if (!notifySelection || operations != 0 || batches != 0) return;
        notifySelection = false;
        Editable text = getEditable();
        InputMethodManager imm = (InputMethodManager)target.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.updateSelection(target, Selection.getSelectionStart(text),
            Selection.getSelectionEnd(text), getComposingSpanStart(text), getComposingSpanEnd(text));
    }
}
