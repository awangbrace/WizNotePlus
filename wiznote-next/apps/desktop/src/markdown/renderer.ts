import MarkdownIt from "markdown-it";

export interface RenderOptions {
  /** Single newline -> <br>. False = strict CommonMark/GFM, True = WYSIWYG-style line breaks. */
  breaks: boolean;
}

export function createMarkdownRenderer(options: RenderOptions): MarkdownIt {
  return new MarkdownIt({
    html: false,
    linkify: true,
    typographer: false,
    breaks: options.breaks,
  });
}

export function renderMarkdown(src: string, options: RenderOptions): string {
  const md = createMarkdownRenderer(options);
  return md.render(src);
}

/**
 * Strips dangerous executable tags, inline event handlers, and javascript: URLs
 * before rendering legacy read-only HTML notes inside the preview pane.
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
