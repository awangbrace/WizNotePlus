import MarkdownIt from "markdown-it";

export interface RenderOptions {
  /** Single newline -> <br>. False = strict CommonMark/GFM, True = WYSIWYG-style line breaks. */
  breaks: boolean;
}

export interface TocItem {
  level: number;
  text: string;
  id: string;
}

function slugifyHeading(text: string, index: number): string {
  const base = text
    .trim()
    .toLowerCase()
    .replace(/[^\w\u4e00-\u9fff\s-]/g, "")
    .replace(/\s+/g, "-");
  return base ? `${base}-${index}` : `heading-${index}`;
}

export function extractToc(src: string): TocItem[] {
  const items: TocItem[] = [];
  let inFence = false;
  let idx = 0;
  for (const line of src.split(/\r?\n/)) {
    if (/^\s*(```|~~~)/.test(line)) {
      inFence = !inFence;
      continue;
    }
    if (inFence) continue;
    const m = /^(#{1,6})\s+(.+?)\s*#*$/.exec(line);
    if (!m) continue;
    const level = m[1].length;
    const text = m[2].trim();
    if (!text) continue;
    idx += 1;
    items.push({ level, text, id: slugifyHeading(text, idx) });
  }
  return items;
}

export function createMarkdownRenderer(options: RenderOptions): MarkdownIt {
  const md = new MarkdownIt({
    html: false,
    linkify: true,
    typographer: false,
    breaks: options.breaks,
  });

  // Zero-dependency GFM task list rule: converts leading `[ ] ` / `[x] ` in list items.
  md.core.ruler.after("inline", "gfm_task_lists", (state) => {
    const tokens = state.tokens;
    for (let i = 2; i < tokens.length; i++) {
      if (
        tokens[i].type === "inline" &&
        tokens[i - 1].type === "paragraph_open" &&
        tokens[i - 2].type === "list_item_open"
      ) {
        const inline = tokens[i];
        const m = /^\[( |x|X)\]\s+/.exec(inline.content);
        if (!m) continue;
        const checked = m[1].toLowerCase() === "x";
        inline.content = inline.content.slice(m[0].length);
        if (inline.children && inline.children.length > 0 && inline.children[0].type === "text") {
          inline.children[0].content = inline.children[0].content.replace(/^\[( |x|X)\]\s+/, "");
        }
        const checkbox = new state.Token("html_inline", "", 0);
        checkbox.content = `<input type="checkbox" class="task-list-checkbox" disabled${checked ? " checked" : ""} /> `;
        inline.children?.unshift(checkbox);
        tokens[i - 2].attrJoin("class", "task-list-item");
      }
    }
  });

  // Attach stable heading IDs matching extractToc().
  md.core.ruler.after("gfm_task_lists", "heading_ids", (state) => {
    const tokens = state.tokens;
    let idx = 0;
    for (let i = 0; i < tokens.length - 1; i++) {
      if (tokens[i].type === "heading_open" && tokens[i + 1].type === "inline") {
        idx += 1;
        const text = tokens[i + 1].content.trim();
        tokens[i].attrSet("id", slugifyHeading(text, idx));
      }
    }
  });

  return md;
}

export function renderMarkdown(src: string, options: RenderOptions): string {
  const md = createMarkdownRenderer(options);
  return md.render(src);
}

/**
 * Strips dangerous executable tags, inline event handlers, and javascript: URLs
 * before rendering legacy read-only HTML notes inside a sandboxed iframe.
 */
export function sanitizeLegacyHtml(rawHtml: string): string {
  return rawHtml
    .replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, "")
    .replace(/<style\b[^>]*>[\s\S]*?<\/style>/gi, "")
    .replace(/<(iframe|object|embed|applet|meta|link)\b[^>]*>[\s\S]*?<\/\1>/gi, "")
    .replace(/<(iframe|object|embed|applet|meta|link)\b[^>]*\/?>/gi, "")
    .replace(/\s+on[a-z]+\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)/gi, "")
    .replace(/(href|src)\s*=\s*(["']?)\s*javascript:[^"'>\s]*\2/gi, '$1="#"');
}
