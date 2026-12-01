package com.freerdp.freerdpcore.utils;

/** Edits only the locally authored suffix; never infers text from the remote screen. */
public final class ImeTailDiff {
    public final int backspaces;
    public final String append;
    private ImeTailDiff(int backspaces, String append) {
        this.backspaces = backspaces;
        this.append = append;
    }
    public static ImeTailDiff between(String before, String after) {
        int prefix = 0;
        while (prefix < before.length() && prefix < after.length() &&
               before.charAt(prefix) == after.charAt(prefix)) prefix++;
        // A remote Backspace is not a UTF-16 code-unit delete. Do not synthesize
        // corrections across surrogate pairs, combining sequences or control
        // characters: target applications disagree on their deletion boundaries.
        for (int i = prefix; i < before.length(); i++) {
            char ch = before.charAt(i);
            int type = Character.getType(ch);
            if (Character.isSurrogate(ch) || Character.isISOControl(ch) ||
                type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK ||
                type == Character.ENCLOSING_MARK || type == Character.FORMAT) return null;
        }
        return new ImeTailDiff(before.length() - prefix, after.substring(prefix));
    }
}
