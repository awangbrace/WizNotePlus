import { forwardRef, useEffect, useImperativeHandle, useRef } from "react";
import { Annotation, EditorState } from "@codemirror/state";
import { EditorView, keymap, lineNumbers } from "@codemirror/view";
import { markdown } from "@codemirror/lang-markdown";

const externalSyncAnnotation = Annotation.define<boolean>();
const MAX_HISTORY = 100;

export interface CodeMirrorEditorHandle {
  /** Wraps the current selection or inserts placeholder at cursor. */
  insertSnippet: (before: string, after?: string, placeholder?: string) => void;
  /** Inserts plain text at the current cursor position (replacing selection). */
  insertTextAtCursor: (text: string) => void;
  /** Scrolls the editor proportionally (0.0 .. 1.0) for split-pane sync. */
  scrollToRatio: (ratio: number) => void;
  undo: () => void;
  redo: () => void;
}

interface CodeMirrorEditorProps {
  noteKey?: string;
  value: string;
  readOnly: boolean;
  onChange: (next: string) => void;
  onUploadImage?: (file: File) => void;
  onScrollRatio?: (ratio: number) => void;
}

export const CodeMirrorEditor = forwardRef<CodeMirrorEditorHandle, CodeMirrorEditorProps>(
  function CodeMirrorEditor(
    { noteKey, value, readOnly, onChange, onUploadImage, onScrollRatio },
    ref
  ) {
    const containerRef = useRef<HTMLDivElement | null>(null);
    const viewRef = useRef<EditorView | null>(null);
    const onChangeRef = useRef(onChange);
    const onUploadImageRef = useRef(onUploadImage);
    const onScrollRatioRef = useRef(onScrollRatio);
    const undoStackRef = useRef<string[]>([]);
    const redoStackRef = useRef<string[]>([]);
    const lastPushAtRef = useRef<number>(0);
    const ignoreScrollRef = useRef(false);

    onChangeRef.current = onChange;
    onUploadImageRef.current = onUploadImage;
    onScrollRatioRef.current = onScrollRatio;

    const applySnapshot = (nextDoc: string) => {
      const view = viewRef.current;
      if (!view) return;
      const cur = view.state.doc.toString();
      if (cur === nextDoc) return;
      view.dispatch({
        changes: { from: 0, to: cur.length, insert: nextDoc },
        annotations: externalSyncAnnotation.of(true),
      });
      onChangeRef.current(nextDoc);
    };

    const doUndo = (): boolean => {
      const view = viewRef.current;
      if (!view || readOnly || undoStackRef.current.length === 0) return false;
      const prev = undoStackRef.current.pop()!;
      redoStackRef.current.push(view.state.doc.toString());
      if (redoStackRef.current.length > MAX_HISTORY) redoStackRef.current.shift();
      applySnapshot(prev);
      return true;
    };

    const doRedo = (): boolean => {
      const view = viewRef.current;
      if (!view || readOnly || redoStackRef.current.length === 0) return false;
      const next = redoStackRef.current.pop()!;
      undoStackRef.current.push(view.state.doc.toString());
      if (undoStackRef.current.length > MAX_HISTORY) undoStackRef.current.shift();
      applySnapshot(next);
      return true;
    };

    useImperativeHandle(ref, () => ({
      insertSnippet(before: string, after = "", placeholder = "") {
        const view = viewRef.current;
        if (!view || readOnly) return;
        const { from, to } = view.state.selection.main;
        const selected = view.state.sliceDoc(from, to);
        const middle = selected || placeholder;
        const insert = `${before}${middle}${after}`;
        view.dispatch({
          changes: { from, to, insert },
          selection: {
            anchor: from + before.length,
            head: from + before.length + middle.length,
          },
          scrollIntoView: true,
        });
        view.focus();
      },
      insertTextAtCursor(text: string) {
        const view = viewRef.current;
        if (!view || readOnly) return;
        const { from, to } = view.state.selection.main;
        view.dispatch({
          changes: { from, to, insert: text },
          selection: { anchor: from + text.length },
          scrollIntoView: true,
        });
        view.focus();
      },
      scrollToRatio(ratio: number) {
        const scroller = viewRef.current?.scrollDOM;
        if (!scroller) return;
        const max = scroller.scrollHeight - scroller.clientHeight;
        if (max <= 0) return;
        ignoreScrollRef.current = true;
        scroller.scrollTop = Math.max(0, Math.min(1, ratio)) * max;
        window.requestAnimationFrame(() => {
          ignoreScrollRef.current = false;
        });
      },
      undo() {
        doUndo();
      },
      redo() {
        doRedo();
      },
    }));

    useEffect(() => {
      if (!containerRef.current) return;
      const state = EditorState.create({
        doc: value,
        extensions: [
          lineNumbers(),
          markdown(),
          EditorView.lineWrapping,
          EditorState.readOnly.of(readOnly),
          keymap.of([
            { key: "Mod-z", run: () => doUndo() },
            { key: "Mod-Shift-z", run: () => doRedo() },
            { key: "Mod-y", run: () => doRedo() },
          ]),
          EditorView.domEventHandlers({
            scroll(_event, view) {
              if (ignoreScrollRef.current || !onScrollRatioRef.current) return false;
              const scroller = view.scrollDOM;
              const max = scroller.scrollHeight - scroller.clientHeight;
              if (max > 0) {
                onScrollRatioRef.current(scroller.scrollTop / max);
              }
              return false;
            },
            paste(event) {
              if (readOnly || !onUploadImageRef.current) return false;
              const items = event.clipboardData?.items;
              if (!items) return false;
              for (const item of Array.from(items)) {
                if (item.type.startsWith("image/")) {
                  const file = item.getAsFile();
                  if (file) {
                    event.preventDefault();
                    onUploadImageRef.current(file);
                    return true;
                  }
                }
              }
              return false;
            },
            drop(event) {
              if (readOnly || !onUploadImageRef.current) return false;
              const files = event.dataTransfer?.files;
              if (!files || files.length === 0) return false;
              let handled = false;
              for (const file of Array.from(files)) {
                if (file.type.startsWith("image/")) {
                  onUploadImageRef.current(file);
                  handled = true;
                }
              }
              if (handled) {
                event.preventDefault();
                return true;
              }
              return false;
            },
          }),
          EditorView.updateListener.of((update) => {
            if (
              update.docChanged &&
              !update.transactions.some((tr) => tr.annotation(externalSyncAnnotation))
            ) {
              const prevDoc = update.startState.doc.toString();
              const stack = undoStackRef.current;
              const now = Date.now();
              if (
                stack.length === 0 ||
                (now - lastPushAtRef.current >= 400 && stack[stack.length - 1] !== prevDoc)
              ) {
                stack.push(prevDoc);
                if (stack.length > MAX_HISTORY) stack.shift();
                lastPushAtRef.current = now;
              }
              redoStackRef.current = [];
              onChangeRef.current(update.state.doc.toString());
            }
          }),
          EditorView.theme({
            "&": {
              height: "100%",
              fontSize: "14px",
              fontFamily:
                'ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, "PingFang SC", monospace',
            },
            ".cm-content": {
              padding: "16px 12px",
              lineHeight: "1.6",
            },
            ".cm-line": {
              padding: "0",
            },
          }),
        ],
      });
      const view = new EditorView({ state, parent: containerRef.current });
      viewRef.current = view;
      return () => {
        view.destroy();
        viewRef.current = null;
      };
    }, [readOnly]);

    useEffect(() => {
      undoStackRef.current = [];
      redoStackRef.current = [];
      lastPushAtRef.current = 0;
    }, [noteKey]);

    useEffect(() => {
      const view = viewRef.current;
      if (!view) return;
      const current = view.state.doc.toString();
      if (current !== value) {
        view.dispatch({
          changes: { from: 0, to: current.length, insert: value },
          annotations: externalSyncAnnotation.of(true),
        });
      }
    }, [value]);

    return <div ref={containerRef} className="editor-cm-host" />;
  }
);
