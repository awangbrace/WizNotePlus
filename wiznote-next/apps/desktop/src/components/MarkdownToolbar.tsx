import { useRef } from "react";

interface MarkdownToolbarProps {
  onInsertSnippet: (before: string, after?: string, placeholder?: string) => void;
  onUploadImage: (file: File) => void;
  onUploadAttachment: (file: File) => void;
}

export function MarkdownToolbar({
  onInsertSnippet,
  onUploadImage,
  onUploadAttachment,
}: MarkdownToolbarProps) {
  const imgInputRef = useRef<HTMLInputElement | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  return (
    <div className="md-toolbar" role="toolbar" aria-label="Markdown 快捷工具栏">
      <button type="button" title="一级标题" onClick={() => onInsertSnippet("\n# ", "", "标题")}>H1</button>
      <button type="button" title="二级标题" onClick={() => onInsertSnippet("\n## ", "", "标题")}>H2</button>
      <button type="button" title="三级标题" onClick={() => onInsertSnippet("\n### ", "", "标题")}>H3</button>
      <span className="md-toolbar-sep" />
      <button type="button" title="加粗" onClick={() => onInsertSnippet("**", "**", "加粗文本")}><strong>B</strong></button>
      <button type="button" title="斜体" onClick={() => onInsertSnippet("*", "*", "斜体文本")}><em>I</em></button>
      <button type="button" title="删除线" onClick={() => onInsertSnippet("~~", "~~", "删除线")}><s>S</s></button>
      <button type="button" title="行内代码" onClick={() => onInsertSnippet("`", "`", "code")}>`</button>
      <span className="md-toolbar-sep" />
      <button type="button" title="引用" onClick={() => onInsertSnippet("\n> ", "", "引用内容")}>❝</button>
      <button type="button" title="无序列表" onClick={() => onInsertSnippet("\n- ", "", "列表项")}>•</button>
      <button type="button" title="有序列表" onClick={() => onInsertSnippet("\n1. ", "", "列表项")}>1.</button>
      <button type="button" title="任务清单" onClick={() => onInsertSnippet("\n- [ ] ", "", "待办事项")}>☐</button>
      <span className="md-toolbar-sep" />
      <button type="button" title="代码块" onClick={() => onInsertSnippet("\n```\n", "\n```\n", "// code")}>{"</>"}</button>
      <button type="button" title="表格" onClick={() => onInsertSnippet("\n| 列1 | 列2 |\n| --- | --- |\n| 值1 | 值2 |\n")}>表</button>
      <button type="button" title="链接" onClick={() => onInsertSnippet("[", "](https://)", "链接文字")}>链</button>
      <button type="button" title="双链笔记" onClick={() => onInsertSnippet("[[", "]]", "笔记标题")}>[[ ]]</button>
      <button type="button" title="数学公式块" onClick={() => onInsertSnippet("\n$$\n", "\n$$\n", "E = mc^2")}>$$</button>
      <span className="md-toolbar-sep" />
      <button type="button" title="上传图片" onClick={() => imgInputRef.current?.click()}>图</button>
      <button type="button" title="上传附件" onClick={() => fileInputRef.current?.click()}>附</button>
      <input
        ref={imgInputRef}
        type="file"
        accept="image/*"
        style={{ display: "none" }}
        onChange={(e) => {
          const f = e.target.files?.[0];
          if (f) onUploadImage(f);
          e.target.value = "";
        }}
      />
      <input
        ref={fileInputRef}
        type="file"
        style={{ display: "none" }}
        onChange={(e) => {
          const f = e.target.files?.[0];
          if (f) onUploadAttachment(f);
          e.target.value = "";
        }}
      />
    </div>
  );
}
