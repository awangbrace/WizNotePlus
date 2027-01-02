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

function escapeHtml(text: string): string {
  return text
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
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

/** Lightweight offline syntax tokenizer for common languages (zero external deps). */
function highlightCode(raw: string, lang: string): string {
  if (!lang || /^(text|txt|plain)$/i.test(lang)) return escapeHtml(raw);
  const hashCommentLang = /^(py|python|sh|bash|zsh|shell|yaml|yml|toml|ruby|rb|perl|r)$/i.test(lang);
  const tokenRe = hashCommentLang
    ? /(\/\/[^\n]*|#[^\n]*|\/\*[\s\S]*?\*\/|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\b(?:const|let|var|function|return|if|else|for|while|switch|case|break|continue|import|export|from|default|class|interface|type|extends|implements|new|try|catch|finally|throw|async|await|fn|pub|struct|enum|impl|match|mut|ref|use|mod|crate|where|def|elif|pass|with|as|lambda|yield|True|False|None|true|false|null|undefined|SELECT|FROM|WHERE|INSERT|UPDATE|DELETE|JOIN|ON|GROUP|ORDER|BY|LIMIT|AND|OR|NOT)\b|\b\d+(?:\.\d+)?\b)/g
    : /(\/\/[^\n]*|\/\*[\s\S]*?\*\/|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\b(?:const|let|var|function|return|if|else|for|while|switch|case|break|continue|import|export|from|default|class|interface|type|extends|implements|new|try|catch|finally|throw|async|await|fn|pub|struct|enum|impl|match|mut|ref|use|mod|crate|where|def|elif|pass|with|as|lambda|yield|True|False|None|true|false|null|undefined|SELECT|FROM|WHERE|INSERT|UPDATE|DELETE|JOIN|ON|GROUP|ORDER|BY|LIMIT|AND|OR|NOT)\b|\b\d+(?:\.\d+)?\b)/g;

  let out = "";
  let lastIndex = 0;
  let m: RegExpExecArray | null;
  while ((m = tokenRe.exec(raw)) !== null) {
    if (m.index > lastIndex) {
      out += escapeHtml(raw.slice(lastIndex, m.index));
    }
    const tok = m[0];
    const safeTok = escapeHtml(tok);
    if (tok.startsWith("//") || tok.startsWith("/*") || (hashCommentLang && tok.startsWith("#"))) {
      out += `<span class="tok-comment">${safeTok}</span>`;
    } else if (tok.startsWith('"') || tok.startsWith("'")) {
      out += `<span class="tok-str">${safeTok}</span>`;
    } else if (/^\d/.test(tok)) {
      out += `<span class="tok-num">${safeTok}</span>`;
    } else {
      out += `<span class="tok-kw">${safeTok}</span>`;
    }
    lastIndex = m.index + tok.length;
  }
  if (lastIndex < raw.length) {
    out += escapeHtml(raw.slice(lastIndex));
  }
  return out;
}

export function createMarkdownRenderer(options: RenderOptions): MarkdownIt {
  const md = new MarkdownIt({
    html: false,
    linkify: true,
    typographer: false,
    breaks: options.breaks,
  });

  // Enhanced fence rendering: language badge + lightweight offline highlight + mermaid card.
  md.renderer.rules.fence = (tokens, idx) => {
    const token = tokens[idx];
    const info = token.info ? token.info.trim().split(/\s+/)[0] : "";
    const lang = info.toLowerCase();
    const content = token.content.replace(/\n$/, "");
    if (lang === "mermaid") {
      return `<div class="mermaid-card"><div class="code-card-head"><span>MERMAID 图表</span></div><pre class="mermaid-src"><code>${escapeHtml(content)}</code></pre></div>\n`;
    }
    const label = info ? escapeHtml(info) : "text";
    const highlighted = highlightCode(content, lang);
    return `<div class="code-card"><div class="code-card-head"><span>${label}</span></div><pre><code class="language-${label}">${highlighted}</code></pre></div>\n`;
  };

  // Interactive GFM task list rule with stable sequential index for write-back.
  md.core.ruler.after("inline", "gfm_task_lists", (state) => {
    const tokens = state.tokens;
    let taskIdx = 0;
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
        const currentIdx = taskIdx++;
        inline.content = inline.content.slice(m[0].length);
        if (inline.children && inline.children.length > 0 && inline.children[0].type === "text") {
          inline.children[0].content = inline.children[0].content.replace(/^\[( |x|X)\]\s+/, "");
        }
        const checkbox = new state.Token("html_inline", "", 0);
        checkbox.content = `<input type="checkbox" class="task-list-checkbox" data-task-index="${currentIdx}"${checked ? " checked" : ""} /> `;
        inline.children?.unshift(checkbox);
        tokens[i - 2].attrJoin("class", checked ? "task-list-item task-done" : "task-list-item");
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

/** Toggles the N-th `- [ ]` / `- [x]` checkbox outside code fences. */
export function toggleTaskCheckboxAtIndex(src: string, targetIndex: number): string {
  const lines = src.replace(/\r\n/g, "\n").split("\n");
  let inFence = false;
  let seen = 0;
  for (let i = 0; i < lines.length; i++) {
    const trimmed = lines[i].trim();
    if (/^(```|~~~)/.test(trimmed)) {
      inFence = !inFence;
      continue;
    }
    if (inFence) continue;
    const m = /^(\s*[-*+]\s+)\[([ xX])](\s+.*)$/.exec(lines[i]);
    if (!m) continue;
    if (seen === targetIndex) {
      const nextMark = m[2].toLowerCase() === "x" ? " " : "x";
      lines[i] = `${m[1]}[${nextMark}]${m[3]}`;
      return lines.join("\n");
    }
    seen += 1;
  }
  return src;
}

function decodeHtmlEntities(input: string): string {
  return input
    .replace(/&#x([0-9a-fA-F]+);/g, (_m, hex) => {
      const code = parseInt(hex, 16);
      return Number.isFinite(code) ? String.fromCodePoint(code) : _m;
    })
    .replace(/&#(\d+);/g, (_m, dec) => {
      const code = parseInt(dec, 10);
      return Number.isFinite(code) ? String.fromCodePoint(code) : _m;
    })
    .replace(/&nbsp;/g, " ")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&apos;/g, "'")
    .replace(/&amp;/g, "&");
}

/**
 * Safety-net unwrapper for Markdown notes that still carry a WizNote HTML shell
 * (e.g. `<!doctype html><head><style id="wiz_custom_css">...</style></head><body>...</body>`).
 */
export function extractWizMarkdownIfHtml(raw: string): string {
  const trimmed = raw.replace(/^\uFEFF/, "").trimStart();
  const lower = trimmed.toLowerCase();
  const blockShell = /^<(div|p)(\s|>|\/)/i.test(trimmed) && /<\/(div|p)>/i.test(lower);
  const looksHtml =
    lower.startsWith("<!doctype html") ||
    lower.startsWith("<html") ||
    lower.includes("<body") ||
    (/^<pre[\s>]/i.test(trimmed) && lower.includes("</pre>")) ||
    blockShell;
  if (!looksHtml) return raw;

  const bodyMatch = /<body\b[^>]*>([\s\S]*?)(?:<\/body>|$)/i.exec(trimmed);
  let content = bodyMatch ? bodyMatch[1] : trimmed;
  content = content
    .replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, "")
    .replace(/<style\b[^>]*>[\s\S]*?<\/style>/gi, "")
    .replace(/<head\b[^>]*>[\s\S]*?<\/head>/gi, "");

  const preMatch = /^\s*<pre\b[^>]*>([\s\S]*?)<\/pre>\s*$/i.exec(content);
  if (preMatch) {
    const inner = decodeHtmlEntities(preMatch[1]).replace(/\r\n/g, "\n");
    const innerTrim = inner.trimStart();
    const innerShell = /^<(div|p)(\s|>|\/)/i.test(innerTrim) && /<\/(div|p)>/i.test(inner);
    if (!innerShell) return inner;
    content = inner;
  }

  if (/<(div|p)[\s>]/i.test(content)) {
    content = content.replace(/\r?\n/g, "");
  }
  content = content
    .replace(/<(div|p)\b[^>]*>\s*<br\s*\/?>\s*<\/\1>/gi, "\n")
    .replace(/<br\s*\/?>/gi, "\n")
    .replace(/<\/(div|p|li|h[1-6]|tr|blockquote)>/gi, "\n")
    .replace(/<[^>]+>/g, "");

  return decodeHtmlEntities(content).replace(/\r\n/g, "\n").replace(/\n$/, "");
}

function preprocessRichMarkdown(src: string): string {
  // Replace display math blocks $$...$$ and wikilinks [[Title]] outside fenced code blocks.
  const lines = src.replace(/\r\n/g, "\n").split("\n");
  let inFence = false;
  let inMath = false;
  const out: string[] = [];
  let mathBuf: string[] = [];

  for (const line of lines) {
    const trimmed = line.trim();
    if (!inMath && /^(```|~~~)/.test(trimmed)) {
      inFence = !inFence;
      out.push(line);
      continue;
    }
    if (inFence) {
      out.push(line);
      continue;
    }
    if (trimmed === "$$") {
      if (!inMath) {
        inMath = true;
        mathBuf = [];
      } else {
        out.push(`<div class="math-block">${escapeHtml(mathBuf.join("\n"))}</div>`);
        inMath = false;
      }
      continue;
    }
    if (inMath) {
      mathBuf.push(line);
      continue;
    }
    const withLinks = line.replace(/\[\[([^\]\n]+)]]/g, (_m, target) => {
      const clean = String(target).trim();
      if (!clean) return _m;
      return `[${clean}](#wiz-wikilink:${encodeURIComponent(clean)})`;
    });
    out.push(withLinks);
  }
  if (inMath) {
    out.push(`<div class="math-block">${escapeHtml(mathBuf.join("\n"))}</div>`);
  }
  return out.join("\n");
}

export function renderMarkdown(src: string, options: RenderOptions): string {
  const md = createMarkdownRenderer(options);
  const unwrapped = extractWizMarkdownIfHtml(src);
  const preprocessed = preprocessRichMarkdown(unwrapped);
  let html = md.render(preprocessed);
  // Restore trusted math blocks produced above (since markdown-it has html: false).
  html = html.replace(
    /&lt;div class=&quot;math-block&quot;&gt;([\s\S]*?)&lt;\/div&gt;/g,
    '<div class="math-block">$1</div>'
  );
  // Highlight inline $...$ formulas strictly outside <pre>, <code>, and HTML tags.
  html = html
    .split(/(<pre\b[\s\S]*?<\/pre>|<code\b[\s\S]*?<\/code>|<[^>]+>)/gi)
    .map((segment, idx) => {
      if (idx % 2 === 1) return segment;
      return segment.replace(
        /(?<!\$)\$(?!\s)([^$\n<]{1,120}?)(?<!\s)\$(?!\$)/g,
        (full, inner: string) => {
          // Avoid false positives on currency ranges like "$10 到 $20" or "$10 and $20".
          if (/^\d+(?:\.\d+)?\s+/.test(inner)) return full;
          return `<span class="math-inline">${inner}</span>`;
        }
      );
    })
    .join("");
  // Tag wikilink anchors cleanly for click interception.
  html = html.replace(
    /href="#wiz-wikilink:([^"]+)"/g,
    (_m, enc) => `href="#wiz-wikilink:${enc}" data-wikilink="${enc}" class="wikilink"`
  );
  return html;
}

/**
 * Extracts body content and strips dangerous executable tags, document wrappers,
 * inline event handlers, and javascript: URLs before rendering legacy HTML notes
 * inside a sandboxed iframe.
 */
export function sanitizeLegacyHtml(rawHtml: string): string {
  const cleaned = rawHtml.replace(/^\uFEFF/, "");
  const bodyMatch = /<body\b[^>]*>([\s\S]*?)(?:<\/body>|$)/i.exec(cleaned);
  const inner = bodyMatch ? bodyMatch[1] : cleaned;
  return inner
    .replace(/<!doctype\b[^>]*>/gi, "")
    .replace(/<head\b[^>]*>[\s\S]*?<\/head>/gi, "")
    .replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, "")
    .replace(/<style\b[^>]*>[\s\S]*?<\/style>/gi, "")
    .replace(/<(iframe|object|embed|applet|meta|link|title)\b[^>]*>[\s\S]*?<\/\1>/gi, "")
    .replace(/<(iframe|object|embed|applet|meta|link|title)\b[^>]*\/?>/gi, "")
    .replace(/<\/?(html|body)\b[^>]*>/gi, "")
    .replace(/\s+on[a-z]+\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)/gi, "")
    .replace(/(href|src)\s*=\s*(["']?)\s*javascript:[^"'>\s]*\2/gi, '$1="#"');
}
