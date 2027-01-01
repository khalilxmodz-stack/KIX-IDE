package com.kixide.app;

import android.content.Context;
import android.util.AttributeSet;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

/** EditText that reports caret changes so the editor can update bracket matching and status. */
final class CodeEditorEditText extends EditText {
    interface SelectionListener {
        void onSelectionChanged(int start, int end);
    }
    private SelectionListener listener;

    CodeEditorEditText(Context context) { super(context); }
    CodeEditorEditText(Context context, AttributeSet attrs) { super(context, attrs); }

    void setSelectionListener(SelectionListener value) { listener = value; }

    @Override protected void onSelectionChanged(int start, int end) {
        super.onSelectionChanged(start, end);
        if (listener != null) listener.onSelectionChanged(start, end);
    }
}
