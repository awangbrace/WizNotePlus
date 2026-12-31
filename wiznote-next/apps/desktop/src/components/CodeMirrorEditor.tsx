import { useEffect, useRef } from "react";
import { Annotation, EditorState } from "@codemirror/state";
import { EditorView, keymap, lineNumbers } from "@codemirror/view";
import { markdown } from "@codemirror/lang-markdown";

const externalSyncAnnotation = Annotation.define<boolean>();

interface CodeMirrorEditorProps {
  value: string;
  readOnly: boolean;
  onChange: (next: string) => void;
  onUploadImage?: (file: File) => void;
}

export function CodeMirrorEditor({
  value,
  readOnly,
  onChange,
  onUploadImage,
}: CodeMirrorEditorProps) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const viewRef = useRef<EditorView | null>(null);
  const onChangeRef = useRef(onChange);
  const onUploadImageRef = useRef(onUploadImage);
  onChangeRef.current = onChange;
  onUploadImageRef.current = onUploadImage;

  useEffect(() => {
    if (!containerRef.current) return;
    const state = EditorState.create({
      doc: value,
      extensions: [
        lineNumbers(),
        markdown(),
        EditorView.lineWrapping,
        EditorState.readOnly.of(readOnly),
        keymap.of([]),
        EditorView.domEventHandlers({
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
